//! Effective molecular relation semantics for a newly requested K03
//! interpretation. Strict order closure and positive ratio cycles are
//! independently checked on the actual frozen endpoint identities. Local
//! names, graph ordering and transitive restatements cannot invent novelty.
//! This is an operative constraint witness, not artistic quality or truth.
use super::{Budget,Result,Value,json,operative,semantic_role};
use std::collections::{BTreeMap,BTreeSet,VecDeque};
type Endpoint=BTreeSet<String>;
type Axis=BTreeMap<Endpoint,BTreeSet<Endpoint>>;
const PAIRS:[(&str,&str,&str);4]=[("time","before","after"),("horizontal","left","right"),("vertical","above","below"),("depth","foreground","background")];
pub(super) const LEGACY_POLICY:&str="strict-ordered-effects/2";
pub(super) const POLICY:&str="strict-ordered-effects/3";
fn charge_memory(held:&mut u64,amount:u64,b:&Budget<'_>)->Result<()>{
    *held=held.checked_add(amount).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: effective Theme relation closure")?;Ok(())
}
struct Graph{axes:BTreeMap<String,Axis>,direct:BTreeSet<String>,authored:BTreeSet<String>,effects:BTreeSet<String>,facts:Option<BTreeMap<String,Value>>,unresolved:usize,held:u64}
impl Graph{
    fn new(explain:bool)->Self{Self{axes:BTreeMap::new(),direct:BTreeSet::new(),authored:BTreeSet::new(),effects:BTreeSet::new(),facts:explain.then(BTreeMap::new),unresolved:0,held:0}}
    fn order(&mut self,axis:&str,a:Endpoint,z:Endpoint,b:&mut Budget<'_>)->Result<()> {
        b.branch()?;
        if a.is_empty()||z.is_empty()||a!=z&&!a.is_disjoint(&z){self.unresolved+=1;return Ok(())}
        let size=a.iter().chain(&z).map(|id|id.len()as u64+64).sum::<u64>()+128;
        let nodes=self.axes.entry(axis.into()).or_default();
        if !nodes.get(&a).is_some_and(|targets|targets.contains(&z)){charge_memory(&mut self.held,size,b)?;nodes.entry(a).or_default().insert(z.clone());nodes.entry(z).or_default();}
        Ok(())
    }
    fn hashed(&mut self,kind:&str,value:&Value,b:&mut Budget<'_>)->Result<()> {
        let digest=operative::digest_metered("theme-operative-relation-fact/2",value,&mut|n|b.charge(n,0))?;
        let set=match kind{"direct"=>&mut self.direct,"authored"=>&mut self.authored,_=>&mut self.effects};
        if set.insert(digest.clone()){charge_memory(&mut self.held,128,b)?;self.fact(kind,digest,value,b)?;}Ok(())
    }
    fn fact(&mut self,kind:&str,digest:String,value:&Value,b:&mut Budget<'_>)->Result<()>{
        if let Some(facts)=&mut self.facts{
            let key=format!("{kind}:{digest}");
            if !facts.contains_key(&key){
                let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
                charge_memory(&mut self.held,extent.checked_add(1024).ok_or("E_LIMIT: operative Theme fact")?,b)?;
                facts.insert(key,value.clone());
            }
        }Ok(())
    }
}
fn endpoints(row:&Value,members:&BTreeMap<String,Endpoint>,b:&mut Budget<'_>)->Result<(Vec<Endpoint>,BTreeMap<String,Vec<Endpoint>>,BTreeMap<String,Endpoint>)>{
    let ports=row["ports"].as_object().ok_or("E_TYPE: actual operative relation ports")?;
    let mut groups=Vec::new();let mut typed=BTreeMap::<String,Vec<Endpoint>>::new();let mut by_role=BTreeMap::new();
    for (role,id)in ports{
        b.branch()?;let endpoint=members.get(id.as_str().ok_or("E_TYPE: actual operative relation endpoint")?).ok_or("E_REFERENT: exact frozen relation endpoint")?;
        groups.push(endpoint.clone());by_role.insert(role.clone(),endpoint.clone());
        if let Some(role)=semantic_role(role){typed.entry(role.into()).or_default().push(endpoint.clone());}
    }
    groups.sort();for group in typed.values_mut(){group.sort();group.dedup();}
    Ok((groups,typed,by_role))
}
fn direct_pairs(typed:&BTreeMap<String,Vec<Endpoint>>,graph:&mut Graph,b:&mut Budget<'_>)->Result<usize>{
    let mut matched=0;
    for (axis,from,to)in PAIRS{
        let(Some(a),Some(z))=(typed.get(from),typed.get(to))else{continue};
        if a.len()==1&&z.len()==1{graph.order(axis,a[0].clone(),z[0].clone(),b)?;matched+=1;}
        else{graph.unresolved+=1;}
    }Ok(matched)
}
fn order_endpoint(label:&str,by_role:&BTreeMap<String,Endpoint>,groups:&[Endpoint])->Option<Endpoint>{
    let role=by_role.get(label);
    let atom=groups.iter().any(|g|g.contains(label)).then(||BTreeSet::from([label.to_owned()]));
    match(role,atom){(Some(role),Some(atom)) if role!=&atom=>None,(Some(role),_)=>Some(role.clone()),(None,atom)=>atom}
}
fn explicit_orders(row:&Value,groups:&[Endpoint],by_role:&BTreeMap<String,Endpoint>,graph:&mut Graph,b:&mut Budget<'_>)->Result<()> {
    if row.get("orders").is_some()&&!row["orders"].is_array(){graph.unresolved+=1;return Ok(())}
    for order in row["orders"].as_array().into_iter().flatten(){
        b.branch()?;
        let Some(axis)=order["axis"].as_str().filter(|v|matches!(*v,"time"|"horizontal"|"vertical"|"depth"))else{graph.unresolved+=1;continue};
        let Some(a)=order["before"].as_str().and_then(|label|order_endpoint(label,by_role,groups))else{graph.unresolved+=1;continue};
        let Some(z)=order["after"].as_str().and_then(|label|order_endpoint(label,by_role,groups))else{graph.unresolved+=1;continue};
        graph.order(axis,a,z,b)?;
    }Ok(())
}
fn pure_order(row:&Value,groups:&[Endpoint],typed:&BTreeMap<String,Vec<Endpoint>>,matched:usize,authored:bool)->bool{
    if groups.len()!=2||typed.len()!=2||matched!=1||!row["sceneEffect"].is_null(){return false}
    if !authored{return true}
    // An authored illumination, contact or causal mechanism is real direct
    // semantic evidence even where its implied temporal order is redundant.
    matches!(row["type"].as_str(),Some("before"|"after"|"left"|"right"|"left-of"|"right-of"|"above"|"below"|"foreground"|"background"|"in-front-of"|"behind"))
        &&row["semantic"]!="causal"
}
fn closure(graph:&mut Graph,b:&mut Budget<'_>)->Result<(BTreeSet<String>,Vec<Value>)>{
    let mut edges=BTreeSet::new();let mut cycles=Vec::new();
    for (axis,nodes)in &graph.axes{
        for start in nodes.keys(){
            b.branch()?;let mut visited=BTreeSet::new();let mut pending=VecDeque::from([start]);
            while let Some(node)=pending.pop_front(){
                for target in &nodes[node]{
                    b.charge(1,0)?;if visited.insert(target){pending.push_back(target);}
                }
            }
            if visited.contains(start){let row=json!({"axis":axis,"endpoint":start,"reason":"strict-order-cycle"});
                let size=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;charge_memory(&mut graph.held,size+128,b)?;cycles.push(row);}
            for target in visited{
                let row=json!({"axis":axis,"before":start,"after":target});let digest=operative::digest_metered("theme-effective-strict-order/2",&row,&mut|n|b.charge(n,0))?;
                if edges.insert(digest.clone()){
                    charge_memory(&mut graph.held,128,b)?;
                    if let Some(facts)=&mut graph.facts{
                        let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
                        charge_memory(&mut graph.held,extent.checked_add(1024).ok_or("E_LIMIT: operative Theme closure fact")?,b)?;
                        facts.insert(format!("strict:{digest}"),row);
                    }
                }
            }
        }
    }Ok((edges,cycles))
}
/// Exact source scene bindings were independently validated upstream. This
/// checks feasibility of their positive area constraints without inventing
/// a raster, camera placement, physical object or measured source truth.
fn scene(composition:&Value,graph:&mut Graph,b:&mut Budget<'_>)->Result<(bool,Vec<Value>)>{
    let Some(manifest)=super::super::scene::effective_manifest(composition,b)?else{return Ok((true,Vec::new()))};
    let Some(effects)=manifest["effects"].as_object()else{return Ok((true,Vec::new()))};
    let mut area=BTreeMap::<String,f64>::new();let mut ratios=Vec::<(String,String,f64,Value)>::new();
    for row in effects.values(){
        b.branch()?;let kind=operative::field(row,"kind")?;let from=operative::field(&row["from"],"atom")?;let to=operative::field(&row["to"],"atom")?;
        let (geometric_from,geometric_to)=if matches!(kind,"align-x"|"align-y"|"mirror-x"|"mirror-y")&&from>to{(to,from)}else{(from,to)};
        let mut meaning=json!({"kind":kind,"from":geometric_from,"to":geometric_to});
        if matches!(kind,"interpolate-x"|"interpolate-y"){meaning["at"]=json!(operative::field(&row["at"],"atom")?);}
        for key in ["minimum","ratio","touchAxis","strength","maximumOffset","axisPosition","fraction"]{if let Some(value)=row.get(key){meaning[key]=value.clone();}}
        graph.hashed("effect",&meaning,b)?;
        match kind{
            "left"|"above" if row["minimum"].as_f64().is_some_and(|n|n>0.)=>graph.order(if kind=="left"{"horizontal"}else{"vertical"},BTreeSet::from([from.to_owned()]),BTreeSet::from([to.to_owned()]),b)?,
            "separate-x"|"separate-y"=>graph.order(if kind=="separate-x"{"horizontal"}else{"vertical"},BTreeSet::from([from.to_owned()]),BTreeSet::from([to.to_owned()]),b)?,
            "larger" if row["minimum"].as_f64().is_some_and(|n|n>0.)=>{ratios.push((to.into(),from.into(),row["minimum"].as_f64().unwrap().ln(),meaning));},
            "inside-bounds"=>{ratios.push((from.into(),to.into(),0.,meaning));},_=>{}
        }
    }
    for(a,z,_,_)in &ratios{area.entry(a.clone()).or_default();area.entry(z.clone()).or_default();}
    charge_memory(&mut graph.held,ratios.iter().map(|(a,z,_,_)|a.len()as u64+z.len()as u64+512).sum(),b)?;
    let mut predecessor=BTreeMap::<String,usize>::new();
    for step in 0..area.len(){let mut last=None;
        for(i,(a,z,delta,_))in ratios.iter().enumerate(){b.charge(1,0)?;let need=area[a]+delta;
            if need>area[z]+1e-12{*area.get_mut(z).unwrap()=need;predecessor.insert(z.clone(),i);last=Some(z.clone());}}
        let Some(mut at)=last else{return Ok((true,Vec::new()))};
        if step+1==area.len(){
            // Recover an actual positive-cycle witness from the exact
            // inequalities, not a guessed source example or raster claim.
            for _ in 0..area.len(){b.charge(1,0)?;let index=predecessor.get(&at).ok_or("E_INTEGRITY: Theme area cycle predecessor")?;at=ratios[*index].0.clone();}
            let start=at.clone();let mut cycle=Vec::new();let mut seen=BTreeSet::new();
            loop{b.branch()?;if !seen.insert(at.clone()){if at!=start{return Err("E_INTEGRITY: Theme area cycle readback".into())}break}
                let index=predecessor.get(&at).ok_or("E_INTEGRITY: Theme area cycle relation")?;let(a,_,_,relation)=&ratios[*index];cycle.push(relation.clone());at=a.clone();}
            cycle.reverse();return Ok((false,cycle))
        }
    }Ok((true,Vec::new()))
}
pub(super) fn observe(composition:&Value,expected:&Value,rows:&[Value],members:&BTreeMap<String,Endpoint>,b:&mut Budget<'_>)->Result<Value>{
    let explain=expected["operationalClosurePolicy"]==POLICY;
    let mut graph=Graph::new(explain);
    let authored=expected["state"]=="authored-relational-construction";
    for row in rows{
        let(groups,typed,by_role)=endpoints(row,members,b)?;
        let matched=direct_pairs(&typed,&mut graph,b)?;explicit_orders(row,&groups,&by_role,&mut graph,b)?;
        if !pure_order(row,&groups,&typed,matched,false)&&groups.iter().flatten().collect::<BTreeSet<_>>().len()>1{
            graph.hashed("direct",&json!({"endpoints":groups,"directionalRoles":typed}),b)?;
        }
    }
    // The existing authored witness has independently matched each exact
    // typed relation to the actual molecule. Keep its non-order meaning;
    // use its declared orders even when local representation IDs differ.
    if authored{for row in expected["relations"].as_array().into_iter().flatten(){
        let planned_members=row["ports"].as_object().ok_or("E_TYPE: planned operative relation ports")?.values().map(|v|{
            let id=v.as_str().ok_or("E_TYPE: exact frozen planned atom")?;Ok((id.to_owned(),BTreeSet::from([id.to_owned()])))
        }).collect::<Result<BTreeMap<_,_>>>()?;
        let(groups,typed,by_role)=endpoints(row,&planned_members,b)?;
        let matched=direct_pairs(&typed,&mut graph,b)?;explicit_orders(row,&groups,&by_role,&mut graph,b)?;
        if !pure_order(row,&groups,&typed,matched,true){graph.hashed("authored",&json!({"semantic":row["semantic"],"type":row["type"],"ports":row["ports"],"orders":row["orders"],"sceneEffect":row["sceneEffect"]}),b)?;}
    }}
    let (ratios,ratio_cycle)=scene(composition,&mut graph,b)?;let(strict,cycles)=closure(&mut graph,b)?;
    let digest=operative::digest_metered("theme-operative-interpretation/2",&json!({"strictClosure":strict,"directRelations":graph.direct,
        "authoredMeanings":graph.authored,"sceneEffects":graph.effects}),&mut|n|b.charge(n,0))?;
    let mut result=json!({"schema":if explain{"asterion.theme-operational-interpretation/3"}else{"asterion.theme-operational-interpretation/2"},"policy":if explain{POLICY}else{LEGACY_POLICY},"effectiveMeaningDigest":digest,
        "strictRelationClosureCount":strict.len(),"directTypedRelationCount":graph.direct.len(),"authoredMeaningCount":graph.authored.len(),"sceneEffectCount":graph.effects.len(),
        "strictOrdersConsistent":cycles.is_empty(),"strictOrderCycles":cycles,"sceneAreaRatiosConsistent":ratios,"sceneAreaRatioCycle":ratio_cycle,"unresolvedOrders":graph.unresolved,"strictOrderClosureComplete":graph.unresolved==0,
        "operationalCoherent":cycles.is_empty()&&ratios,"sceneExecutionVerified":false,"artisticQualityVerified":false});
    if let Some(facts)=graph.facts{result["effectiveFacts"]=json!(facts);}
    Ok(result)
}
