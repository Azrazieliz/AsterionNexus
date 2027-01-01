//! Connected molecular interpretations of one immutable authored atom set.
//! Signed Methodology relation declarations bind actual atom fragment
//! predicates, and specify typed causal/spatial orders. Search explores
//! different relation structures, never shuffles labels, scores or atoms.
use super::{Budget,Result,Value,json,operative,map};
use std::collections::{BTreeMap,BTreeSet};

#[path="knowledge_theme_operational.rs"]mod operational;
pub(super) const OPERATIONAL_POLICY:&str=operational::POLICY;

const SCHEMA:&str="asterion.theme-interpretation/1";

struct Instance{
    declaration:String,
    semantic:String,
    kind:String,
    ports:BTreeMap<String,String>,
    orders:Vec<(String,String,String)>,
    signature:String,
    scene_effect:Option<Value>,
}
impl Instance{
    fn row(&self)->Value{
        let mut row=json!({"declaration":self.declaration,"semantic":self.semantic,"type":self.kind,"ports":self.ports,
            "orders":self.orders.iter().map(|(axis,from,to)|json!({"axis":axis,"before":from,"after":to})).collect::<Vec<_>>()});
        if let Some(effect)=&self.scene_effect{row["sceneEffect"]=effect.clone();}
        row
    }
}
fn matching(atom:&Value,requirements:&Value,b:&mut Budget<'_>)->Result<bool>{
    let predicates=requirements.as_object().filter(|v|!v.is_empty()).ok_or("E_TYPE: owned atom affordance predicates")?;
    for (pointer,value) in predicates{
        b.charge(pointer.len()as u64+1,0)?;
        if !pointer.starts_with('/')||pointer=="/"{return Err("E_TYPE: authored native atom affordance pointer".into());}
        if super::affordance::actual(atom,pointer)!=Some(value){return Ok(false);}
    }
    Ok(true)
}
/// Relation compatibility is authored on actual port attributes and the
/// selected construction circumstances. It never changes the roulette or
/// makes missing evidence into a match. Partial checks prune only when all
/// involved role bindings are known (or a known operand is absent).
enum Operand<'a>{Port(&'a str,&'a str),Context(&'a str,&'a str),Literal(&'a Value)}
struct Condition<'a>{left:Operand<'a>,right:Operand<'a>,operation:&'a str}
fn operand<'a>(v:&'a Value,ports:&serde_json::Map<String,Value>)->Result<Operand<'a>>{
    let row=v.as_object().ok_or("E_TYPE: Theme relation comparison operand")?;
    if let Some(value)=row.get("literal"){
        if row.len()!=1{return Err("E_TYPE: distinct Theme literal operand".into());}
        return Ok(Operand::Literal(value));
    }
    let path=operative::field(v,"path")?;
    if !path.starts_with('/')||path=="/"||row.len()!=2{return Err("E_TYPE: exact Theme relation comparison path".into());}
    if let Some(role)=row.get("port"){
        let role=role.as_str().filter(|v|ports.contains_key(*v)).ok_or("E_REFERENT: authored comparison port")?;
        Ok(Operand::Port(role,path))
    }else{
        let context=operative::field(v,"context")?;
        if !matches!(context,"scores"|"constraints"){return Err("E_SCOPE: authored comparison construction context".into());}
        Ok(Operand::Context(context,path))
    }
}
enum Observed<'a>{Pending,Missing,Value(&'a Value)}
impl<'s> Operand<'s>{
    fn observed<'a>(&'a self,bound:&BTreeMap<String,String>,atoms:&BTreeMap<&str,&'a Value>,context:&'a Value)->Observed<'a>{
        let v=match self{
            Operand::Literal(v)=>Some(*v),
            Operand::Context(key,path)=>context[*key].pointer(path),
            Operand::Port(role,path)=>{
                let Some(id)=bound.get(*role)else{return Observed::Pending;};
                let atom=*atoms.get(id.as_str()).unwrap();super::affordance::actual(atom,path)
            }
        };
        v.filter(|v|!v.is_null()).map_or(Observed::Missing,Observed::Value)
    }
}
fn conditions<'a>(rule:&'a Value,ports:&serde_json::Map<String,Value>,b:&mut Budget<'_>)->Result<Vec<Condition<'a>>>{
    let Some(rows)=rule.get("when")else{return Ok(Vec::new());};
    let rows=rows.as_array().ok_or("E_TYPE: authored relation applicability comparisons")?;
    let mut result=Vec::new();
    for row in rows{
        b.branch()?;
        let op=operative::field(row,"op")?;
        if !matches!(op,"eq"|"ne"|"lt"|"le"|"gt"|"ge"|"contains"|"overlaps"){return Err("E_TYPE: typed Theme relation comparison".into());}
        result.push(Condition{left:operand(&row["left"],ports)?,right:operand(&row["right"],ports)?,operation:op});
    }
    Ok(result)
}
fn applicable(conditions:&[Condition<'_>],bound:&BTreeMap<String,String>,atoms:&BTreeMap<&str,&Value>,context:&Value,b:&mut Budget<'_>)->Result<bool>{
    for row in conditions{
        b.branch()?;
        let x=row.left.observed(bound,atoms,context);let y=row.right.observed(bound,atoms,context);
        let (x,y)=match (x,y){
            (Observed::Missing,_)|(_,Observed::Missing)=>return Ok(false),
            (Observed::Pending,_)|(_,Observed::Pending)=>continue,
            (Observed::Value(x),Observed::Value(y))=>(x,y),
        };
        let ok=match row.operation{
            "eq"|"ne"=>{
                let amount=crate::native_program::value_bytes(x,b.limits.memory_bytes,0)?.checked_add(
                    crate::native_program::value_bytes(y,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: relation value comparison")?;
                b.charge(amount.div_ceil(16)+1,0)?;
                if row.operation=="eq"{x==y}else{x!=y}
            },
            "lt"|"le"|"gt"|"ge"=>x.as_f64().zip(y.as_f64()).filter(|(x,y)|x.is_finite()&&y.is_finite()).is_some_and(|(x,y)|
                match row.operation{"lt"=>x<y,"le"=>x<=y,"gt"=>x>y,_=>x>=y}),
            "contains"=>{
                let Some(v)=x.as_array()else{return Ok(false);};
                let mut matched=false;
                for child in v{b.charge(crate::native_program::value_bytes(child,b.limits.memory_bytes,0)?.div_ceil(16)+1,0)?;
                    if child==y{matched=true;break;}}
                matched
            },
            "overlaps"=>{
                let Some(a)=x.as_array()else{return Ok(false);};let Some(z)=y.as_array()else{return Ok(false);};
                let mut matched=false;
                'cross:for p in a{for q in z{
                    b.charge(crate::native_program::value_bytes(p,b.limits.memory_bytes,0)?.max(crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?).div_ceil(16)+1,0)?;
                    if p==q{matched=true;break 'cross;}
                }}matched
            },
            _=>false,
        };
        if !ok{return Ok(false);}
    }Ok(true)
}
fn enumerate(
    declaration:&str,semantic:&str,kind:&str,options:&[(String,Vec<String>)],orders:&[(String,String,String)],
    rule:&Value,conditions:&[Condition<'_>],context:&Value,atoms:&BTreeMap<&str,&Value>,i:usize,bound:&mut BTreeMap<String,String>,used:&mut BTreeSet<String>,instances:&mut Vec<Instance>,
    seen:&mut BTreeSet<String>,held:&mut u64,b:&mut Budget<'_>
)->Result<()>{
    b.branch()?;
    if !applicable(conditions,bound,atoms,context,b)?{return Ok(());}
    if i==options.len(){
        let directed=orders.iter().map(|(axis,from,to)|Ok((axis.clone(),bound.get(from).ok_or("E_REFERENT: relation order source")?.clone(),
            bound.get(to).ok_or("E_REFERENT: relation order target")?.clone()))).collect::<Result<Vec<_>>>()?;
        let scene_effect=super::scene::effect(rule,bound,atoms)?;
        if !rule["sceneEffect"].is_null()&&scene_effect.is_none(){return Ok(());}
        let mut shape=json!({"semantic":semantic,"type":kind,"ports":bound,"orders":directed});
        if let Some(effect)=&scene_effect{shape["sceneEffect"]=effect.clone();}
        let signature=operative::digest_metered("theme-native-relation-instance/1",&shape,&mut|n|b.charge(n,0))?;
        if seen.insert(signature.clone()){
            let bytes=crate::native_program::value_bytes(&shape,b.limits.memory_bytes,0)?;
            *held=held.checked_add(bytes+512).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: Theme relation instances")?;
            instances.push(Instance{declaration:declaration.into(),semantic:semantic.into(),kind:kind.into(),ports:bound.clone(),orders:directed,signature,scene_effect});
        }
        return Ok(());
    }
    let (role,candidates)=&options[i];
    for atom in candidates{
        b.check()?;
        if !used.insert(atom.clone()){continue;}
        bound.insert(role.clone(),atom.clone());
        enumerate(declaration,semantic,kind,options,orders,rule,conditions,context,atoms,i+1,bound,used,instances,seen,held,b)?;
        bound.remove(role);used.remove(atom);
    }
    Ok(())
}
fn instances(authority:&Value,atoms:&BTreeMap<&str,&Value>,context:&Value,b:&mut Budget<'_>)->Result<Vec<Instance>>{
    let declarations=map(&authority["relations"],b)?;
    let mut result=Vec::new();let mut seen=BTreeSet::new();let mut held=0;
    for (id,rule) in declarations{
        b.branch()?;
        let semantic=operative::field(rule,"semantic")?;
        let kind=operative::field(rule,"type")?;
        let ports=rule["ports"].as_object().filter(|rows|rows.len()>=2).ok_or("E_TYPE: typed Theme relation roles")?;
        let applicability=conditions(rule,ports,b)?;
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
        if options.iter().any(|(_,v)|v.is_empty())||!applicable(&applicability,&BTreeMap::new(),atoms,context,b)?{continue;}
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
        // Some exact spatial relations are symmetry, enclosure, scale or
        // interpolation, not directional strict order. Their *authored*
        // geometric effect is the actual spatial constraint; adding a fake
        // order would contradict mirrored or aligned roles. The effect
        // must still be fully bound and validated by scene::effect.
        let geometric=matches!(rule["sceneEffect"]["kind"].as_str(),
            Some("left"|"above"|"separate-x"|"separate-y"|"inside-bounds"|"larger"|"touch"|
                "align-x"|"align-y"|"mirror-x"|"mirror-y"|"interpolate-x"|"interpolate-y"));
        if semantic=="spatial"&&!geometric&&!orders.iter().any(|(axis,_,_)|axis!="time"){
            return Err("E_TYPE: spatial interpretation needs an authored spatial axis or geometric effect".into());
        }
        orders.sort();orders.dedup();
        enumerate(id,semantic,kind,&options,&orders,rule,&applicability,context,atoms,0,&mut BTreeMap::new(),&mut BTreeSet::new(),&mut result,&mut seen,&mut held,b)?;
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
    // Authored directional scene effects imply executable orders even
    // when the source has no separate "orders" declaration. A pair of
    // reciprocal clearances is impossible for nondegenerate regions;
    // a directional contact likewise requires positive center distance.
    // Zero-margin alignment/ordering can coexist, so only reject cycles
    // with an actual strict edge. Preserve the authored role and effect
    // unchanged rather than synthesizing an additional signed relation.
    let mut spatial:BTreeMap<&str,Vec<(&str,&str,u64)>>=BTreeMap::new();
    for edge in edges{
        for(axis,from,to)in &edge.orders{
            if matches!(axis.as_str(),"horizontal"|"vertical"){
                spatial.entry(axis).or_default().push((from,to,1));
            }
        }
        let Some(effect)=&edge.scene_effect else{continue};
        let minimum=effect["minimum"].as_f64().unwrap_or(0.);
        let ordered=match effect["kind"].as_str(){
            Some("left")=>Some(("horizontal",u64::from(minimum>0.))),
            Some("above")=>Some(("vertical",u64::from(minimum>0.))),
            Some("separate-x")=>Some(("horizontal",1)),
            Some("separate-y")=>Some(("vertical",1)),
            Some("touch")=>match effect["touchAxis"].as_str(){Some("horizontal")=>Some(("horizontal",1)),Some("vertical")=>Some(("vertical",1)),_=>None},
            _=>None,
        };
        if let Some((axis,strict))=ordered{
            b.branch()?;
            spatial.entry(axis).or_default().push((operative::field(&effect["from"],"atom")?,operative::field(&effect["to"],"atom")?,strict));
        }
    }
    for orders in spatial.values(){
        let mut rank=orders.iter().flat_map(|(a,z,_)|[(*a,0u64),(*z,0u64)]).collect::<BTreeMap<_,_>>();
        for step in 0..rank.len(){
            let mut changed=false;
            for &(a,z,strict)in orders{
                b.charge(1,0)?;
                let need=rank[a].checked_add(strict).ok_or("E_LIMIT: authored geometric order")?;
                if need>rank[z]{*rank.get_mut(z).unwrap()=need;changed=true;}
            }
            if !changed{break;}
            if step+1==rank.len(){return Ok(false);}
        }
    }
    // Relative visual area is a quantitative relationship, not an
    // extra arbitrary spatial order. A ratio product greater than one around a cycle
    // would require a region to be strictly larger than itself. Detect
    // this before optional relation enrichment, preserving valid reciprocal
    // and sub-unit ratios, without changing signed authored relation rows.
    let mut ratios=Vec::new();let mut area=BTreeMap::<&str,f64>::new();
    for edge in edges{
        let Some(effect)=&edge.scene_effect else{continue};
        if effect["kind"]!="larger"{continue;}
        let minimum=effect["minimum"].as_f64().unwrap_or(0.);
        if minimum<=0.{continue;}
        let a=operative::field(&effect["from"],"atom")?;let z=operative::field(&effect["to"],"atom")?;
        ratios.push((z,a,minimum.ln()));area.entry(a).or_default();area.entry(z).or_default();
    }
    for step in 0..area.len(){
        let mut changed=false;
        for &(z,a,delta) in &ratios{
            b.charge(1,0)?;
            let need=area[z]+delta;
            if need>area[a]+1e-12{*area.get_mut(a).unwrap()=need;changed=true;}
        }
        if !changed{break;}
        if step+1==area.len(){return Ok(false);}
    }
    Ok(true)
}

/// Compute actual executable meaning before spending an E09 construction
/// operation on a graph. An equivalent transitive restatement does not
/// consume one of the requested creative alternatives.
fn effective_key(all:&[Instance],atoms:&[&str],edges:&[usize],b:&mut Budget<'_>)->Result<Option<String>>{
    let relations=edges.iter().map(|&i|all[i].row()).collect::<Vec<_>>();
    let members=atoms.iter().map(|id|(id.to_string(),BTreeSet::from([id.to_string()]))).collect::<BTreeMap<_,_>>();
    let scene=super::scene::manifest(&relations,b)?;
    let mut actual=json!({});if let Some(scene)=scene{actual["sceneRealization"]=scene;}
    let expected=json!({"state":"authored-relational-construction","relations":relations});
    let observed=operational::observe(&actual,&expected,&relations,&members,b)?;
    if observed["operationalCoherent"]!=true||observed["strictOrderClosureComplete"]!=true{return Ok(None)}
    Ok(observed["effectiveMeaningDigest"].as_str().map(str::to_owned))
}
/// Rank genuinely different operative interpretations, not presentation
/// metadata. The underlying relation closure/effect facts are already
/// independently derived; this never declares artistic merit.
fn effective_facts(row:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let relations=row["relations"].as_array().ok_or("E_TYPE: planned Theme relationships")?;
    let atoms=row["components"].as_array().ok_or("E_TYPE: planned Theme components")?;
    let members=atoms.iter().map(|id|{let id=id.as_str().ok_or("E_TYPE: planned Theme atom")?;
        Ok((id.to_owned(),BTreeSet::from([id.to_owned()])))
    }).collect::<Result<BTreeMap<_,_>>>()?;
    let mut expected=row.clone();expected["operationalClosurePolicy"]=json!(operational::POLICY);
    let observed=operational::observe(row,&expected,relations,&members,b)?;
    if observed["effectiveMeaningDigest"]!=row["plannedEffectiveMeaningDigest"]||observed["operationalCoherent"]!=true||
        observed["strictOrderClosureComplete"]!=true{return Err("E_INTEGRITY: planned Theme effective facts changed".into())}
    Ok(observed["effectiveFacts"].as_object().ok_or("E_TYPE: explained Theme operative facts")?.keys().cloned().collect())
}
fn distance(a:&BTreeSet<String>,z:&BTreeSet<String>,b:&mut Budget<'_>)->Result<(usize,usize)>{
    b.charge((a.len()+z.len())as u64+1,0)?;
    let intersection=a.intersection(z).count();let union=a.len()+z.len()-intersection;
    Ok((union-intersection,union.max(1)))
}
fn further(a:(usize,usize),z:(usize,usize))->bool{(a.0 as u128)*(z.1 as u128)>(z.0 as u128)*(a.1 as u128)}
fn diverse_indices(facts:&[BTreeSet<String>],count:usize,b:&mut Budget<'_>)->Result<Vec<usize>>{
    if facts.is_empty()||count==0{return Ok(vec![])}
    let mut picked=vec![0];let mut remaining=(1..facts.len()).map(|i|Ok((i,distance(&facts[0],&facts[i],b)?)))
        .collect::<Result<BTreeMap<_,_>>>()?;
    while picked.len()<count&&!remaining.is_empty(){
        let mut best=None;
        for(&i,&gap)in &remaining{
            b.branch()?;if best.is_none_or(|(_,prior)|further(gap,prior)){best=Some((i,gap));}
        }
        let(index,_)=best.unwrap();remaining.remove(&index);picked.push(index);
        // Incremental nearest-selected distance: no repeated pair matrix.
        for(&i,nearest)in remaining.iter_mut(){let gap=distance(&facts[index],&facts[i],b)?;if further(*nearest,gap){*nearest=gap;}}
    }Ok(picked)
}
fn skeletons<'a>(
    all:&'a [Instance],atoms:&[&str],required:&BTreeSet<String>,start:usize,chosen:&mut Vec<usize>,
    desired:usize,results:&mut Vec<Vec<usize>>,held:&mut u64,mut meanings:Option<&mut BTreeSet<String>>,b:&mut Budget<'_>
)->Result<()>{
    b.branch()?;
    if results.len()>=desired{return Ok(());}
    let edges=chosen.iter().map(|&i|&all[i]).collect::<Vec<_>>();
    let present=edges.iter().map(|r|r.declaration.as_str()).collect::<BTreeSet<_>>();
    let missing=required.iter().any(|id|!present.contains(id.as_str()));
    let parts=components(atoms,&edges,b)?;
    if parts==1&&!missing{
        // A relation may have connected components earlier in the search
        // but become redundant once a required relation is later bound.
        // Retain a true minimal skeleton; the removed edge is available to
        // expressive refinement instead of masquerading as a base meaning.
        let mut minimal=chosen.clone();
        for at in (0..minimal.len()).rev(){
            b.branch()?;let mut trial=minimal.clone();trial.remove(at);
            let edges=trial.iter().map(|&i|&all[i]).collect::<Vec<_>>();
            let present=edges.iter().map(|edge|edge.declaration.as_str()).collect::<BTreeSet<_>>();
            if required.iter().all(|id|present.contains(id.as_str()))&&components(atoms,&edges,b)?==1{minimal=trial;}
        }
        if !results.contains(&minimal){
            if let Some(seen)=meanings.as_deref_mut(){
                let Some(key)=effective_key(all,atoms,&minimal,b)?else{return Ok(())};
                if !seen.insert(key){return Ok(())}
                *held=held.checked_add(128).ok_or("E_LIMIT: Theme effective skeleton keys")?;
            }
            *held=held.checked_add(minimal.len()as u64*8+128).filter(|n|*n<=b.limits.memory_bytes/4)
                .ok_or("E_RESOURCE_EXHAUSTED: Theme connected skeletons")?;
            results.push(minimal);
        }
        return Ok(());
    }
    if chosen.len()as u32>=b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: Theme interpretation search depth".into());}
    for i in start..all.len(){
        b.check()?;chosen.push(i);
        let next=chosen.iter().map(|&i|&all[i]).collect::<Vec<_>>();
        // First find coherent minimal connected meanings. Optional edges
        // that are not needed for connectivity are explored separately,
        // rather than being incorrectly discarded as mere permutations.
        let connects=components(atoms,&next,b)?<parts;
        let obligation=required.contains(&all[i].declaration)&&!present.contains(all[i].declaration.as_str());
        if (connects||obligation)&&coherent(&next,b)?{
            skeletons(all,atoms,required,i+1,chosen,desired,results,held,meanings.as_deref_mut(),b)?;
        }
        chosen.pop();if results.len()>=desired{break;}
    }
    Ok(())
}
fn emit_graph(authority:&Value,all:&[Instance],atoms:&[&str],edges:&[usize],depth:usize,results:&mut Vec<Value>,held:&mut u64,b:&mut Budget<'_>)->Result<()> {
    let relations=edges.iter().map(|&i|all[i].row()).collect::<Vec<_>>();
    let signature=operative::digest_metered("theme-interpretation-graph/1",&json!(relations),&mut |n|b.charge(n,0))?;
    let scene=super::scene::manifest(&relations,b)?;
    let mut row=json!({"schema":SCHEMA,"state":"authored-relational-construction","relationshipDigest":signature,
        "components":atoms,"relations":relations,"strictOrdersConsistent":true,"connected":true,
        "expressiveRefinementDepth":depth,"artisticQualityVerified":false});
    if let Some(scene)=scene{row["sceneRealization"]=scene;}
    if let Some(hierarchy)=super::heavy::plan(authority,atoms,&relations,b)?{row["molecularConstruction"]=hierarchy;}
    *held=held.checked_add(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?+512)
        .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: Theme interpretation graphs")?;
    results.push(row);Ok(())
}
/// Explore actual coherent additional relations after connectivity. Every
/// relation set is canonically ordered, and every expansion adds a genuinely
/// different signed relation instance, not a local object name or a shuffle.
/// Interleave connected skeletons and their refinements so a dense first
/// skeleton cannot consume all requested interpretations.
fn refine(authority:&Value,all:&[Instance],atoms:&[&str],seeds:Vec<Vec<usize>>,desired:usize,effective:bool,b:&mut Budget<'_>)->Result<Vec<Value>>{
    use std::collections::VecDeque;
    let mut results=Vec::new();let mut seen=BTreeSet::<Vec<usize>>::new();let mut pending=VecDeque::<(Vec<usize>,usize,usize)>::new();
    let mut held=0u64;let mut frontier=0u64;let mut meanings=BTreeSet::new();
    let mut seed_iter=seeds.into_iter();
    // Depth-first expansion of one skeleton used to stop at connectivity;
    // breadth-first single-step refinements preserve distinct meanings.
    while results.len()<desired{
        b.check()?;
        let mut advanced=false;
        if let Some(seed)=seed_iter.next(){
            if seen.insert(seed.clone()){
                let size=seed.len()as u64*8+192;
                frontier=frontier.checked_add(size*2).filter(|n|*n<=b.limits.memory_bytes/4)
                    .ok_or("E_RESOURCE_EXHAUSTED: Theme interpretation frontier")?;
                if !effective{
                    emit_graph(authority,all,atoms,&seed,0,&mut results,&mut held,b)?;
                }else if let Some(key)=effective_key(all,atoms,&seed,b)?{
                    if meanings.insert(key.clone()){
                        emit_graph(authority,all,atoms,&seed,0,&mut results,&mut held,b)?;
                        let row=results.last_mut().unwrap();row["plannedEffectiveMeaningDigest"]=json!(key);
                        if row["sceneRealization"].is_object(){row["sceneRealization"]["layoutPolicy"]=json!("least-source-displacement/1");}
                    }
                }
                pending.push_back((seed,0,0));advanced=true;
            }
        }
        if results.len()>=desired{break;}
        // Each live frontier state yields at most one new graph in this
        // round. Requeue the cursor to explore other meaningful additions.
        if let Some((graph,depth,mut at))=pending.pop_front(){
            frontier=frontier.saturating_sub(graph.len()as u64*8+192);
            while at<all.len()&&(graph.len()as u32)<b.limits.depth{
                b.branch()?;
                let index=at;at+=1;
                let Err(position)=graph.binary_search(&index)else{continue;};
                let mut next=graph.clone();next.insert(position,index);
                if seen.contains(&next){continue;}
                let edges=next.iter().map(|&i|&all[i]).collect::<Vec<_>>();
                if !coherent(&edges,b)?{continue;}
                let size=next.len()as u64*8+192;
                frontier=frontier.checked_add(size*2).filter(|n|*n<=b.limits.memory_bytes/4)
                    .ok_or("E_RESOURCE_EXHAUSTED: Theme expressive relation frontier")?;
                seen.insert(next.clone());
                if !effective{
                    emit_graph(authority,all,atoms,&next,depth+1,&mut results,&mut held,b)?;
                }else if let Some(key)=effective_key(all,atoms,&next,b)?{
                    if meanings.insert(key.clone()){
                        emit_graph(authority,all,atoms,&next,depth+1,&mut results,&mut held,b)?;
                        let row=results.last_mut().unwrap();row["plannedEffectiveMeaningDigest"]=json!(key);
                        if row["sceneRealization"].is_object(){row["sceneRealization"]["layoutPolicy"]=json!("least-source-displacement/1");}
                    }
                }
                // Equivalent raw graphs may still have unvisited authored
                // additions. Keep their frontier but never bill them as
                // distinct realized interpretations.
                pending.push_back((next,depth+1,0));advanced=true;break;
            }
            if at<all.len()&&(graph.len()as u32)<b.limits.depth{
                frontier=frontier.checked_add(graph.len()as u64*8+192).filter(|n|*n<=b.limits.memory_bytes/4)
                    .ok_or("E_RESOURCE_EXHAUSTED: Theme refinement cursor")?;
                pending.push_back((graph,depth,at));advanced=true;
            }
        }
        if !advanced&&pending.is_empty()&&seed_iter.len()==0{break;}
    }
    Ok(results)
}
#[cfg(test)]
pub(super) fn interpretations(method:&Value,selection:&Value,count:usize,b:&mut Budget<'_>)->Result<Option<Vec<Value>>>{
    contextual_interpretations(method,selection,&Value::Null,count,b)
}
pub(super) fn contextual_interpretations(method:&Value,selection:&Value,context:&Value,count:usize,b:&mut Budget<'_>)->Result<Option<Vec<Value>>>{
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
    let instances=instances(authority,&atoms,context,b)?;
    let atoms=atoms.keys().copied().collect::<Vec<_>>();
    let mut seeds=Vec::new();let mut held=0;
    let diverse=matches!(context["interpretationSearchPolicy"].as_str(),Some("operative-diverse-frontier/2"|"operative-diverse-frontier/3"));
    let effective=diverse||context["interpretationSearchPolicy"]=="effective-distinct-frontier/1";
    let mut meanings=BTreeSet::new();
    skeletons(&instances,&atoms,&required,0,&mut Vec::new(),count,&mut seeds,&mut held,effective.then_some(&mut meanings),b)?;
    let baseline=refine(authority,&instances,&atoms,seeds,count,effective,b)?;
    if !diverse||baseline.len()<2||count<2{return Ok(Some(baseline))}
    // Baseline interpretations are already feasible. Explore additional
    // authored branches only within an optional share of actual remaining
    // resources, retaining the baseline on exhaustion. No extra Creator
    // generation, no additional media decode.
    let old_work=b.limits.work;let old_memory=b.limits.memory_bytes;
    let baseline_bytes=crate::native_program::value_bytes(&json!(baseline),old_memory,0)?;
    if baseline_bytes>=old_memory/2{return Ok(Some(baseline))}
    b.limits.work=b.work.saturating_add(old_work.saturating_sub(b.work)/3);
    let trial=b.with_memory_cap((old_memory-baseline_bytes)/2,|b|->Result<Vec<Value>>{
        let roster=count.checked_add(instances.len()).ok_or("E_LIMIT: authored relation search extent")?;
        let mut seeds=vec![];let mut held=0;let mut meanings=BTreeSet::new();
        skeletons(&instances,&atoms,&required,0,&mut Vec::new(),roster,&mut seeds,&mut held,Some(&mut meanings),b)?;
        let mut candidates=refine(authority,&instances,&atoms,seeds,roster,true,b)?;
        // Existing feasible baseline is always part of the comparison. Its
        // first result anchors the requested set independent of search order.
        let mut seen=BTreeSet::new();let mut pool=Vec::new();
        for row in baseline.iter().cloned().chain(candidates.drain(..)){
            let key=row["plannedEffectiveMeaningDigest"].as_str().ok_or("E_TYPE: effective interpretation key")?;
            if seen.insert(key.to_owned()){pool.push(row)}
        }
        let mut used=0u64;let mut facts=Vec::new();
        for row in &pool{
            let fact=effective_facts(row,b)?;
            used=used.checked_add(crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?)
                .and_then(|n|n.checked_add(fact.iter().map(|s|s.len()as u64+96).sum::<u64>()))
                .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: Theme diversity pool")?;
            facts.push(fact);
        }
        let selected=diverse_indices(&facts,count,b)?;
        Ok(selected.into_iter().map(|i|std::mem::take(&mut pool[i])).collect())
    });b.limits.work=old_work;
    match trial{
        Ok(rows)=>Ok(Some(rows)),
        Err(e)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>{b.check()?;Ok(Some(baseline))},
        Err(e)=>Err(e),
    }
}

// Resolve molecule ports to their exact frozen atoms. Local heavy-atom
// names, relation IDs and presentation titles are not creative evidence.
pub(super) fn component_atoms(value:&Value,b:&mut Budget<'_>)->Result<BTreeMap<String,BTreeSet<String>>>{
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
    let hierarchy=super::heavy::expanded(value,b)?;
    let planned_hierarchy=expected.get("molecularConstruction");
    if let Some(planned)=planned_hierarchy{
        // Reconstruct rather than compare local component identifiers. The
        // exact semantic group and internal atom roles must be preserved.
        let planned_value=json!({"atoms":value["atoms"],"heavyAtoms":planned["heavyAtoms"],"molecule":planned["molecule"]});
        let planned=super::heavy::expanded(&planned_value,b)?.ok_or("E_INTEGRITY: planned molecular hierarchy")?;
        if hierarchy.as_ref().is_none_or(|actual|actual.groups!=planned.groups){
            return Err("E_INCOMPLETE: Theme realization lost its exact authored heavy atom construction".into());
        }
    }
    let members=if hierarchy.is_some(){map(&value["atoms"],b)?.keys().map(|id|((*id).to_owned(),BTreeSet::from([(*id).to_owned()]))).collect()}
        else{component_atoms(value,b)?};
    let rows=if let Some(h)=&hierarchy{h.rows.as_slice()}else{value["molecule"]["relations"].as_array().map(Vec::as_slice).unwrap_or(&[])};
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
    let mut witnessed_typed=BTreeSet::<String>::new();
    if typed{
        if expected["schema"]!=SCHEMA||expected["connected"]!=true||expected["strictOrdersConsistent"]!=true||
            expected["relationshipDigest"]!=operative::digest_metered("theme-interpretation-graph/1",&expected["relations"],&mut |n|b.charge(n,0))?{
            return Err("E_INTEGRITY: exact planned Theme relation graph".into());
        }
        let planned=expected["relations"].as_array().ok_or("E_TYPE: planned Theme relationships")?;
        if let Some(mut scene)=super::scene::manifest(planned,b)?{
            if expected["sceneRealization"]["layoutPolicy"]=="least-source-displacement/1"{scene["layoutPolicy"]=json!("least-source-displacement/1");}
            if expected["sceneRealization"]!=scene||value["sceneRealization"]!=scene{
                return Err("E_INCOMPLETE: Theme realization lost its exact authored scene effects".into());}
            super::scene::validate(value,b)?;
        }
        for relation in planned{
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
            // Type is evidence only when the exact signed planned meaning
            // and endpoint roles were actually realized. Local IDs and the
            // declaration's local name never create novelty.
            let meaning=json!({"semantic":relation["semantic"],"type":relation["type"],"ports":relation["ports"],"orders":relation["orders"]});
            witnessed_typed.insert(operative::digest_metered("theme-authored-realized-relation/1",&meaning,&mut|n|b.charge(n,0))?);
        }
    }
    if !value["learnedSceneRealization"].is_null(){super::scene::validate(value,b)?;}
    if typed&&!connected{return Err("E_INCOMPLETE: planned Theme relationships did not connect all frozen atoms".into());}
    semantic.sort_by(|a,z|a.to_string().cmp(&z.to_string()));
    let operational=if matches!(expected["operationalClosurePolicy"].as_str(),Some(OPERATIONAL_POLICY|operational::LEGACY_POLICY)){Some(operational::observe(value,expected,rows,&members,b)?)}else{None};
    let mut result=json!({"schema":"asterion.theme-realized-interpretation/1","structuralDigest":operative::digest_metered(
        "theme-structural-meaning/1",&json!(structural),&mut |n|b.charge(n,0))?,"relationFacts":semantic,
        "distinctInterAtomRelations":structural.len(),"distinctAuthoredTypedRelations":witnessed_typed.len(),
        "authoredTypedDigest":if typed{json!(operative::digest_metered("theme-authored-typed-meaning/1",&json!(witnessed_typed),&mut|n|b.charge(n,0))?)}else{Value::Null},"connected":connected,"authoredInterpretationPreserved":typed,
        "authoredRelationshipDigest":if typed{expected["relationshipDigest"].clone()}else{Value::Null},
        "authoredSceneEffectsPreserved":typed&&expected["sceneRealization"].is_object()&&expected["sceneRealization"]==value["sceneRealization"],
        "authoredMolecularConstructionPreserved":planned_hierarchy.is_some()&&hierarchy.is_some(),
        "heavyAtomMeanings":hierarchy.as_ref().map(|actual|&actual.groups),
        "sceneExecutionVerified":false,"artisticQualityVerified":false});
    if let Some(witness)=operational{result["operationalInterpretation"]=witness;}
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn effective_planning_skips_transitive_restatements_before_creator_work()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let relation=|a:&str,z:&str,kind:&str,semantic:&str,roles:(&str,&str),axis:&str|Instance{
            declaration:kind.into(),semantic:semantic.into(),kind:kind.into(),ports:BTreeMap::from([(roles.0.into(),a.into()),(roles.1.into(),z.into())]),
            orders:vec![(axis.into(),a.into(),z.into())],signature:format!("{kind}-{a}-{z}"),scene_effect:None};
        let all=vec![relation("a","b","left-of","spatial",("left","right"),"horizontal"),
            relation("b","c","left-of","spatial",("left","right"),"horizontal"),
            relation("a","c","left-of","spatial",("left","right"),"horizontal"),
            relation("a","c","causes","causal",("cause","effect"),"time")];
        let atoms=["a","b","c"];
        assert_eq!(effective_key(&all,&atoms,&[0,1],&mut b)?,effective_key(&all,&atoms,&[0,1,2],&mut b)?);
        assert_ne!(effective_key(&all,&atoms,&[0,1],&mut b)?,effective_key(&all,&atoms,&[0,1,3],&mut b)?);
        let results=refine(&json!({}),&all,&atoms,vec![vec![0,1]],3,true,&mut b)?;
        assert_eq!(results.len(),2);
        let keys=results.iter().map(|r|r["plannedEffectiveMeaningDigest"].as_str().unwrap()).collect::<BTreeSet<_>>();
        assert_eq!(keys.len(),2);Ok(())
    }
    #[test]fn effective_diversity_prefers_distinct_causal_mechanism_over_nearby_restatement()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let relation=|a:&str,z:&str,kind:&str,semantic:&str,roles:(&str,&str),axis:&str|Instance{
            declaration:kind.into(),semantic:semantic.into(),kind:kind.into(),
            ports:BTreeMap::from([(roles.0.into(),a.into()),(roles.1.into(),z.into())]),
            orders:vec![(axis.into(),a.into(),z.into())],signature:format!("{kind}-{a}-{z}"),scene_effect:None};
        let all=vec![relation("a","b","left-of","spatial",("left","right"),"horizontal"),
            relation("b","c","left-of","spatial",("left","right"),"horizontal"),
            relation("a","c","causes","causal",("cause","effect"),"time"),
            relation("a","b","enables","causal",("cause","effect"),"time"),
            relation("b","c","enables","causal",("cause","effect"),"time")];
        let atoms=["a","b","c"];let mut rows=vec![];let mut held=0;
        for graph in [vec![0,1],vec![0,1,2],vec![3,4]]{
            emit_graph(&json!({}),&all,&atoms,&graph,0,&mut rows,&mut held,&mut b)?;
            rows.last_mut().unwrap()["plannedEffectiveMeaningDigest"]=json!(effective_key(&all,&atoms,&graph,&mut b)?.unwrap());
        }
        let facts=rows.iter().map(|row|effective_facts(row,&mut b)).collect::<Result<Vec<_>>>()?;
        assert_eq!(diverse_indices(&facts,2,&mut b)?,vec![0,2]);
        assert_eq!(diverse_indices(&facts,3,&mut b)?.len(),3);Ok(())
    }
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
    #[test]fn coherent_reflection_refines_an_already_connected_lighting_skeleton(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let selection=json!({"atoms":{"lantern":atom("lantern","light"),"wall":atom("wall","surface"),"water":atom("water","liquid")},
            "scores":{"BAD":4,"DYN":6}});
        let relation=|kind:&str,a:&str,z:&str|json!({"semantic":"causal","type":kind,
            "ports":{"source":{"requires":{"/fragment/role":a}},"target":{"requires":{"/fragment/role":z}}},
            "orders":[{"axis":"time","before":"source","after":"target"}]});
        let reflected=relation("reflects","light","liquid");
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","requiredRelations":["lighting","spill"],
            "relations":{"lighting":relation("illuminates","light","surface"),"spill":relation("illumination-spill","surface","liquid"),
                "reflection":reflected.clone(),"renamed-duplicate":reflected,"contradictory-return":relation("return","liquid","light")}}});
        let alternatives=interpretations(&method,&selection,8,&mut b).unwrap().unwrap();
        assert_eq!(alternatives.len(),2);
        assert_eq!(alternatives[0]["relations"].as_array().unwrap().len(),2);
        assert_eq!(alternatives[1]["relations"].as_array().unwrap().len(),3);
        assert_eq!(alternatives[1]["expressiveRefinementDepth"],1);
        assert!(alternatives[1]["relations"].as_array().unwrap().iter().any(|r|r["type"]=="reflects"));
        let realize=|graph:&Value|json!({"atoms":selection["atoms"],"scores":selection["scores"],"heavyAtoms":{},
            "molecule":{"components":["lantern","wall","water"],"relations":graph["relations"]}});
        let skeleton=realize(&alternatives[0]);let mut refined=realize(&alternatives[1]);
        assert_eq!(skeleton["atoms"],refined["atoms"]);assert_eq!(skeleton["scores"],refined["scores"]);
        let base=witness(&skeleton,&alternatives[0],&mut b).unwrap();let next=witness(&refined,&alternatives[1],&mut b).unwrap();
        assert_ne!(base["structuralDigest"],next["structuralDigest"]);
        assert_eq!(next["distinctAuthoredTypedRelations"],3);
        for (i,row) in refined["molecule"]["relations"].as_array_mut().unwrap().iter_mut().enumerate(){row["id"]=json!(format!("renamed-{i}"));}
        let renamed=witness(&refined,&alternatives[1],&mut b).unwrap();
        assert_eq!(renamed["structuralDigest"],next["structuralDigest"]);assert_eq!(renamed["authoredTypedDigest"],next["authoredTypedDigest"]);
        refined["molecule"]["relations"].as_array_mut().unwrap().retain(|row|row["type"]!="reflects");
        assert!(witness(&refined,&alternatives[1],&mut b).is_err());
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
    #[test]fn effective_strict_order_closure_distinguishes_meaning_not_transitive_restatement()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let relation=|a:&str,z:&str,kind:&str|json!({"type":kind,"ports":{"above":a,"below":z}});
        let mut composition=json!({"atoms":{"a":atom("a","event"),"b":atom("b","event"),"c":atom("c","event")},"heavyAtoms":{},
            "molecule":{"components":["a","b","c"],"relations":[relation("a","b","above"),relation("b","c","above")]}});
        let expected=json!({"state":"requires-owned-learned-construction","operationalClosurePolicy":OPERATIONAL_POLICY});
        let base=witness(&composition,&expected,&mut b)?;
        let legacy=witness(&composition,&Value::Null,&mut b)?;assert!(legacy.get("operationalInterpretation").is_none());
        composition["molecule"]["relations"].as_array_mut().unwrap().push(relation("a","c","new-synonym"));
        let redundant=witness(&composition,&expected,&mut b)?;
        assert_ne!(base["structuralDigest"],redundant["structuralDigest"]);
        assert_eq!(base["operationalInterpretation"]["effectiveMeaningDigest"],redundant["operationalInterpretation"]["effectiveMeaningDigest"]);
        assert_eq!(redundant["operationalInterpretation"]["strictRelationClosureCount"],3);
        composition["molecule"]["relations"].as_array_mut().unwrap().push(relation("c","a","cycle"));
        let impossible=witness(&composition,&expected,&mut b)?;
        assert_eq!(impossible["operationalInterpretation"]["strictOrdersConsistent"],false);
        assert_eq!(impossible["operationalInterpretation"]["strictOrderCycles"].as_array().unwrap().len(),3);
        assert_eq!(impossible["operationalInterpretation"]["artisticQualityVerified"],false);
        Ok(())
    }
    #[test]fn actual_scene_effect_bindings_observe_infeasible_regional_area_cycle()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let mut a=atom("a","prop");let mut z=atom("z","prop");
        a["native"]["sceneBinding"]=json!({"regionId":"ra","boundsPath":"/a","scope":"image-plane","layout":"fixed"});
        z["native"]["sceneBinding"]=json!({"regionId":"rz","boundsPath":"/z","scope":"image-plane","layout":"fixed"});
        let atoms=BTreeMap::from([("a",&a),("z",&z)]);
        let ports=BTreeMap::from([("source".to_owned(),"a".to_owned()),("target".to_owned(),"z".to_owned())]);
        let relation=|kind:&str,min:f64|->Result<Value>{let source=json!({"type":kind,"sceneEffect":{"schema":"asterion.theme-scene-effect/1","kind":kind,"from":"source","to":"target","minimum":min}});
            let effect=super::super::scene::effect(&source,&ports,&atoms)?.unwrap();Ok(json!({"type":kind,"ports":ports,"sceneEffect":effect}))};
        let rows=vec![relation("inside-bounds",0.)?,relation("larger",2.)?];
        let manifest=super::super::scene::manifest(&rows,&mut b)?.unwrap();
        let composition=json!({"atoms":{"a":a,"z":z},"heavyAtoms":{},"molecule":{"components":["a","z"],"relations":rows},"sceneRealization":manifest});
        super::super::scene::validate(&composition,&mut b)?;
        let expected=json!({"state":"requires-owned-learned-construction","operationalClosurePolicy":OPERATIONAL_POLICY});
        let witness=witness(&composition,&expected,&mut b)?;
        assert_eq!(witness["operationalInterpretation"]["sceneAreaRatiosConsistent"],false);
        let cycle=witness["operationalInterpretation"]["sceneAreaRatioCycle"].as_array().unwrap();assert_eq!(cycle.len(),2);
        assert!(cycle.iter().any(|r|r["kind"]=="inside-bounds")&&cycle.iter().any(|r|r["kind"]=="larger"&&r["minimum"]==2));
        Ok(())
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
