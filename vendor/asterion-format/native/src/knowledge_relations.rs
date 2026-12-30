//! Recurrent associations in independent written observations. Antecedents
//! are unordered. Two cues may imply a third term only when their joint
//! conditional frequency exceeds either cue alone. These are associations,
//! never canonical facts, instructions or a license to assert identity.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};
#[path="knowledge_observation_set.rs"]mod observations;
#[path="knowledge_scene_language.rs"]mod scene_language;
use observations::Mask;
/// Exact document reader. The visitor always receives complete UTF-8 lines
/// (including their original terminator) with absolute byte offsets. A
/// successful scan certifies the complete original before its results may
/// become source evidence. Text and physical-file routes use identical
/// lexical, scene, semantic and contextual mechanisms.
pub(crate) struct WrittenScan{pub(crate) root:String,pub(crate) bytes:u64}
pub(crate) trait WrittenReader{
    fn count(&self)->usize;
    fn scan(&mut self,i:usize,b:&mut Budget<'_>,visit:&mut dyn FnMut(&str,u64,&str,&mut Budget<'_>)->Result<()>)->Result<WrittenScan>;
}
pub(crate) struct InlineWritten<'a>(pub(crate) &'a [Value]);
impl WrittenReader for InlineWritten<'_>{
    fn count(&self)->usize{self.0.len()}
    fn scan(&mut self,i:usize,b:&mut Budget<'_>,visit:&mut dyn FnMut(&str,u64,&str,&mut Budget<'_>)->Result<()>)->Result<WrittenScan>{
        let row=self.0.get(i).ok_or("E_SCOPE: written source ordinal")?;
        let text=row["text"].as_str().filter(|s|!s.trim().is_empty()).ok_or("E_TYPE: exact written original")?;
        let sha=crate::operative::field(row,"sha256")?;
        let mut offset=0u64;let mut full=Sha256::new();
        for line in text.split_inclusive('\n'){
            b.check()?;full.update(line.as_bytes());visit(sha,offset,line,b)?;
            offset=offset.checked_add(line.len()as u64).ok_or("E_LIMIT: exact written offset")?;
        }
        if format!("{:x}",full.finalize())!=sha{return Err("E_INTEGRITY: exact written original changed".into())}
        Ok(WrittenScan{root:sha.to_owned(),bytes:offset})
    }
}

fn terms(text:&str)->BTreeSet<String>{
    text.split(|c:char|!c.is_alphanumeric()).filter(|s|(2..=48).contains(&s.len()))
        .map(str::to_lowercase).filter(|s|s.len()<=48).collect()
}
pub(crate) fn discover(rows:&Value,brief:&str,b:&mut Budget<'_>)->Result<Value>{
    if rows.is_null(){return Ok(Value::Null)}
    let originals=rows.as_array().ok_or("E_TYPE: written originals")?;
    if originals.is_empty(){return Ok(Value::Null)}
    discover_loaded(brief,b,&mut InlineWritten(originals))
}
pub(crate) fn discover_loaded(brief:&str,b:&mut Budget<'_>,load:&mut impl WrittenReader)->Result<Value>{
    let document_count=load.count();
    if document_count==0{return Ok(Value::Null)}
    let (hashes,vocabulary,document_terms)=observations::index(brief,b,load)?;
    let n=document_count as u64;
    let rate=|premise:u64,outcome:u64|(outcome as f64+1.)/(premise as f64+2.);
    let sizes=vocabulary.iter().map(|(_,ids)|ids.len()as u64).collect::<Vec<_>>();
    // Sparse exact counts from reciprocal postings. Unobserved combinations
    // cannot satisfy the two-source support test, so there is no need to
    // traverse vocabulary cubed or restrict the admitted terms by frequency.
    let map_cost=u64::from(usize::BITS-vocabulary.len().max(1).leading_zeros()).checked_mul(64).ok_or("E_LIMIT: sparse relation count work")?;
    type Candidate=(f64,u64,usize,usize,usize);
    let mut best=BTreeMap::<(usize,bool),Candidate>::new();let mut count=0u64;
    for (i,(_,a)) in vocabulary.iter().enumerate(){
        b.check()?;
        let pairs=observed_counts(a,&document_terms,map_cost,b)?;
        for (&j,&matches) in pairs.range(i..){
            if matches<2{continue}
            let z=&vocabulary[j].1;
            let joint=if i==j{a.clone()}else{intersect(a,z,b)?};
            if joint.len()as u64!=matches{return Err("E_INVARIANT: reciprocal pair support".into());}
            let targets=observed_counts(&joint,&document_terms,map_cost,b)?;
            // Single-cue baselines are exact co-occurrences, including
            // counterexamples outside this narrower observed joint.
            for (k,support) in targets{
                if k==i||k==j||support<2{continue}
                let target=&vocabulary[k].1;
                let baseline=if i==j{rate(n,sizes[k])}else{
                    rate(sizes[i],*pairs.get(&k).unwrap_or(&0)).max(rate(sizes[j],intersection_count(z,target,b)?))
                };
                let lift=rate(matches,support)-baseline;
                if lift>0.{
                    count=count.checked_add(1).ok_or("E_LIMIT: examined association count")?;
                    let candidate=(lift,support,i,j,k);
                    let current=best.entry((k,i!=j)).or_insert(candidate);
                    if lift>current.0||lift==current.0&&support>current.1{*current=candidate;}
                }
            }
        }
    }
    let mut candidates=best.into_values().collect::<Vec<_>>();
    candidates.sort_by(|a,z|z.0.total_cmp(&a.0).then_with(||z.1.cmp(&a.1))
        .then_with(||(a.2,a.3,a.4).cmp(&(z.2,z.3,z.4))));
    let mut rules=Vec::new();
    // Retain every measured winning relation from the admitted vocabulary.
    // A response which cannot fit the actual memory grant is an explicit
    // resource failure, never an apparently complete 32-rule graph.
    let rule_count=candidates.len() as u64;
    let wire_workspace=rule_count.checked_mul(observations::blocks(document_count).checked_mul(96)
        .and_then(|n|n.checked_add(2048)).ok_or("E_LIMIT: relation wire size")?)
        .ok_or("E_LIMIT: relation graph size")?;
    if wire_workspace>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: full observed relation graph".into());}
    b.charge(wire_workspace,0)?;
    for (lift,_,i,j,k) in candidates{
        let joint=intersect(&vocabulary[i].1,&vocabulary[j].1,b)?;
        let mut support=Mask::new(document_count);let mut exceptions=Mask::new(document_count);
        b.charge((joint.len()as u64).checked_mul(map_cost).ok_or("E_LIMIT: evidence wire work")?,0)?;
        for source in joint{
            if vocabulary[k].1.binary_search(&source).is_ok(){support.set(source);}else{exceptions.set(source);}
        }
        let mut cues=vec![&vocabulary[i].0];
        if i!=j{cues.push(&vocabulary[j].0);}
        rules.push(json!({"when":cues,"associate":vocabulary[k].0,"conditionalGain":lift,
            "supportMask":support.wire(),"exceptionMask":exceptions.wire(),"recurrent":support.count(),"exceptions":exceptions.count()}));
    }
    let examined=vocabulary.len();
    drop(vocabulary);drop(document_terms);
    let geometry=spatial_loaded(b,load)?;
    let semantic=crate::native_program::semantic_memory::from_written_loaded(b,load)?;
    Ok(json!({"geometry":geometry,"schema":observations::schema(document_count),"originals":hashes,"rules":rules,
        "semanticMemory":semantic["memory"],"semanticReasoning":semantic,
        "searched":count,"searchedTerms":examined,"omittedTerms":0,"canonical":false,"causality":"unknown"}))
}

fn observed_counts(documents:&[usize],document_terms:&[Vec<usize>],cost:u64,b:&mut Budget<'_>)->Result<BTreeMap<usize,u64>>{
    let mut counts=BTreeMap::<usize,u64>::new();
    for &source in documents{
        let terms=document_terms.get(source).ok_or("E_INVARIANT: sparse source ordinal")?;
        b.charge((terms.len()as u64).checked_mul(cost).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: sparse observation count")?,0)?;
        for &term in terms{
            let count=counts.entry(term).or_default();*count=count.checked_add(1).ok_or("E_LIMIT: sparse association support")?;
        }
    }
    Ok(counts)
}
fn shared(a:&[usize],z:&[usize],b:&mut Budget<'_>,mut accept:impl FnMut(usize))->Result<u64>{
    b.charge((a.len()as u64).checked_add(z.len()as u64).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: source intersection work")?,0)?;
    let mut i=0;let mut j=0;let mut count=0u64;
    while i<a.len()&&j<z.len(){match a[i].cmp(&z[j]){
        std::cmp::Ordering::Less=>i+=1,std::cmp::Ordering::Greater=>j+=1,
        std::cmp::Ordering::Equal=>{accept(a[i]);count+=1;i+=1;j+=1;}
    }}
    Ok(count)
}
fn intersect(a:&[usize],z:&[usize],b:&mut Budget<'_>)->Result<Vec<usize>>{
    let mut result=Vec::new();result.try_reserve_exact(a.len().min(z.len()))?;
    shared(a,z,b,|i|result.push(i))?;Ok(result)
}
fn intersection_count(a:&[usize],z:&[usize],b:&mut Budget<'_>)->Result<u64>{shared(a,z,b,|_|{})}

pub(crate) struct Guidance{
    targets:Vec<String>,
    // Actual dependency order (not a fixed-width state word). Each node
    // needs at most two preceding cue nodes; a topological sweep proves
    // their transitive presence without materializing dense closures.
    requirements:Vec<(usize,Vec<usize>)>,
    pins:Vec<Value>,
    paths:Vec<Value>,
    withheld:Vec<String>,
}
pub(crate) struct Frontier{eligible:Vec<bool>,present:usize}
struct Link{
    cues:Vec<String>,
    target:String,
    role:String,
    ambiguous:bool,
    sources:Mask,
    support:u64,
    exceptions:u64,
}
impl Guidance{
    pub(crate) fn bind(input:&Value,brief:&str,budget:&mut crate::owned_inference::Budget,
                       cancel:&std::sync::atomic::AtomicBool)->Result<Self>{
        let mut pins=Vec::new();
        if input.is_null(){return Ok(Self{targets:vec![],requirements:vec![],pins,paths:vec![],withheld:vec![]})}
        let rows=input.as_array().filter(|r|r.len()<=6).ok_or("E_TYPE: writing Knowledge roster")?;
        if rows.is_empty(){return Ok(Self{targets:vec![],requirements:vec![],pins,paths:vec![],withheld:vec![]})}
        let links_count=rows.iter().try_fold(0u64,|n,row|n.checked_add(row["relations"]["rules"].as_array().map_or(0,Vec::len)as u64)
            .ok_or("E_LIMIT: lexical mechanism inventory"))?;
        let roots=rows.iter().try_fold(0usize,|n,row|n.checked_add(row["relations"]["originals"].as_array().map_or(0,Vec::len))
            .ok_or("E_LIMIT: writing source population"))?;
        // Independent IDs are interned once across roles. Each link, path
        // or temporary union carries only words over that shared roster.
        let per_mask=observations::blocks(roots).checked_mul(4).ok_or("E_LIMIT: writing evidence words")?;
        let memory=links_count.checked_mul(2).and_then(|n|n.checked_add(16)).and_then(|n|per_mask.checked_mul(n))
            .and_then(|v|v.checked_add((roots as u64).checked_mul(512)?))
            .and_then(|v|v.checked_add((brief.len()as u64).checked_mul(96)?))
            .and_then(|v|v.checked_add(links_count.checked_mul(10240)?.checked_add(65536)?))
            .ok_or("E_LIMIT: writing association workspace")?;
        budget.reserve(memory)?;
        // Bounded by actual input and complete source-mask traversal, not a
        // fixed 96-link roster. Ambiguity checks below use indexed keys.
        let per_link=per_mask.checked_mul(128).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: association link work")?;
        budget.charge((roots as u64).checked_mul(2048).and_then(|n|n.checked_add(links_count.checked_mul(per_link)?.checked_mul(rows.len()as u64)?))
            .ok_or("E_LIMIT: writing association traversal")?,cancel)?;
        let mut registry=BTreeMap::new();
        let words=terms(brief);
        let mut roles=BTreeSet::new();
        let mut links=Vec::new();
        for row in rows{
            let graph=&row["relations"];
            let role=row["profile"].as_str().ok_or("E_TYPE: writing Knowledge role")?;
            if !matches!(role,"K02"|"K03"|"K01"|"K04"|"K05"|"K06")||!roles.insert(role)||
                graph["schema"]!=observations::schema(graph["originals"].as_array().map_or(0,Vec::len))||graph["canonical"]!=false{
                return Err("E_CONFLICT: incompatible narrative mechanism".into())
            }
            if graph["semanticOnly"]==true{
                if graph["semanticMemory"]["schema"]!="asterion.semantic-memory/1"||graph["rules"]!=json!([])||
                    graph["grounding"]["schema"]!="asterion.study-grounding/1"{
                    return Err("E_INTEGRITY: measured semantic source".into())
                }
                pins.push(json!({"namespace":row["namespace"],"revision":row["revision"],"sha256":row["sha256"],"profile":role}));
                continue
            }
            // Preserve the established three lexical-role authorities.
            if !matches!(role,"K01"|"K02"|"K03"){return Err("E_TYPE: unsupported lexical role".into())}
            let originals=graph["originals"].as_array().filter(|v|v.len()>=3).ok_or("E_EVIDENCE: writing sources")?;
            let mut ids=BTreeSet::new();let mut slots=Vec::with_capacity(originals.len());
            for (i,id) in originals.iter().enumerate(){
                if i%256==0{budget.charge(1,cancel)?;}
                let id=id.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_EVIDENCE: document digest")?;
                let next=registry.len();let slot=*registry.entry(id.to_ascii_lowercase()).or_insert(next);
                if !ids.insert(slot){return Err("E_EVIDENCE: duplicate document".into())}
                slots.push(slot);
            }
            let semantic=graph["semanticMemory"]["schema"]=="asterion.semantic-memory/1"&&
                graph["semanticMemory"]["signatures"].as_object().is_some_and(|s|!s.is_empty());
            let rules=graph["rules"].as_array().filter(|a|!a.is_empty()||semantic).ok_or("E_INCOMPLETE: no supported associations or retained semantic vocabulary")?;
            for rule in rules{
                let cues=rule["when"].as_array().filter(|a|(1..=2).contains(&a.len())).ok_or("E_TYPE: cue arity")?;
                let term=rule["associate"].as_str().filter(|t|!t.is_empty()&&t.len()<=48).ok_or("E_TYPE: observed term")?;
                let cues=cues.iter().map(|s|s.as_str().filter(|w|!w.is_empty()&&w.len()<=48&&*w!=term)
                    .map(str::to_owned).ok_or("E_TYPE: writing cue")).collect::<std::result::Result<Vec<_>,_>>()?;
                budget.charge(1,cancel)?;
                let positive=Mask::read(&rule["supportMask"],originals.len())?;
                let negative=Mask::read(&rule["exceptionMask"],originals.len())?;
                let support=positive.count();let exceptions=negative.count();
                if positive.overlap(&negative)||support<2||rule["recurrent"]!=support||rule["exceptions"]!=exceptions{
                    return Err("E_EVIDENCE: contradictory association counts".into())
                }
                let mut sources=Mask::new(roots);
                for (i,&slot) in slots.iter().enumerate(){
                    if positive.has(i)||negative.has(i){sources.set(slot);}
                }
                links.push(Link{cues,target:term.to_owned(),role:role.to_owned(),ambiguous:support<=exceptions,sources,support,exceptions});
            }
            pins.push(json!({"namespace":row["namespace"],"revision":row["revision"],"sha256":row["sha256"],"profile":role}));
        }
        // Only bridge distinct roles with disjoint original evidence. Never
        // close cycles by feeding a derived term back into the same file.
        // Each layer reads the preceding layer, independent of input order.
        links.sort_by(|l,r|(l.exceptions,std::cmp::Reverse(l.support),&l.role,&l.target,&l.cues)
            .cmp(&(r.exceptions,std::cmp::Reverse(r.support),&r.role,&r.target,&r.cues)));
        let ambiguous=links.iter().filter(|l|l.ambiguous).map(|l|(&l.target,&l.cues)).collect::<BTreeSet<_>>();
        let mut paths=Vec::new();
        let mut withheld=BTreeSet::new();
        let mut reached=BTreeMap::<String,(BTreeSet<String>,Mask)>::new();
        for step in 1..=roles.len(){
            let mut next=BTreeMap::new();
            for link in &links{
                if words.contains(&link.target)||reached.contains_key(&link.target)||next.contains_key(&link.target){continue}
                budget.charge(1,cancel)?;
                let mut used=BTreeSet::new();let mut sources=Mask::new(roots);
                let mut valid=true;
                for cue in &link.cues{
                    if words.contains(cue){continue}
                    let Some((r,s))=reached.get(cue)else{valid=false;break};
                    used.extend(r.iter().cloned());sources.union(s);
                }
                if !valid||used.contains(&link.role)||sources.overlap(&link.sources){continue}
                if ambiguous.contains(&(&link.target,&link.cues)){
                    withheld.insert(link.target.clone());continue
                }
                used.insert(link.role.clone());sources.union(&link.sources);
                paths.push(json!({"depth":step,"profile":link.role,"when":link.cues,"associate":link.target,
                    "support":link.support,"exceptions":link.exceptions}));
                next.insert(link.target.clone(),(used,sources));
            }
            if next.is_empty(){break}
            reached.extend(next);
        }
        withheld.retain(|term|!reached.contains_key(term));
        let targets=reached.into_keys().collect::<Vec<_>>();
        let mut requirements=Vec::with_capacity(targets.len());
        for path in &paths{
            let target=path["associate"].as_str().ok_or("E_TYPE: association target")?;
            let k=targets.binary_search_by(|s|s.as_str().cmp(target)).map_err(|_|"E_TYPE: unreachable term")?;
            let mut cues=Vec::new();
            for cue in path["when"].as_array().ok_or("E_TYPE: association cue")?{
                let cue=cue.as_str().ok_or("E_TYPE: cue")?;
                if let Ok(i)=targets.binary_search_by(|s|s.as_str().cmp(cue)){cues.push(i);}
            }
            requirements.push((k,cues));
        }
        Ok(Self{targets,requirements,pins,paths,withheld:withheld.into_iter().collect()})
    }
    pub(crate) fn active(&self)->bool{!self.targets.is_empty()}
    pub(crate) fn frontier_bytes(&self)->Result<u64>{
        (self.targets.len()as u64).checked_mul(3).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: lexical progress workspace".into())
    }
    pub(crate) fn frontier_work(&self,bytes:usize)->Result<u64>{
        (bytes as u64).checked_mul(128).and_then(|n|n.checked_add((self.targets.len()as u64).checked_mul(16)?.checked_add(1024)?)).ok_or("E_LIMIT: lexical progress work".into())
    }
    pub(crate) fn remaining_work(&self,bytes:usize)->Result<u64>{
        (self.targets.len()as u64).checked_mul(48).and_then(|n|n.checked_add(bytes as u64)).ok_or("E_LIMIT: lexical remaining work".into())
    }
    // Reserve only one structural-progress lane. Do not inject a token or
    // restrict model likelihood. Large graphs use actual bounded scratch.
    pub(crate) fn frontier(&self,raw:&[u8])->Frontier{
        let Some(colon)=raw.iter().position(|&x|x==b':')else{return Frontier{eligible:vec![false;self.targets.len()],present:0};};
        let mut present=vec![false;self.targets.len()];
        {
            let body=&raw[colon+1..];
            let end=body.iter().rposition(|x|x.is_ascii()&&!x.is_ascii_alphanumeric()).map_or(0,|i|i+1);
            if let Ok(text)=std::str::from_utf8(&body[..end]){
                for term in text.split(|c:char|!c.is_alphanumeric()).filter(|v|(2..=48).contains(&v.len())){
                    if let Ok(i)=self.targets.binary_search(&term.to_lowercase()){present[i]=true;}
                }
            }
        }
        let mut qualified=vec![false;self.targets.len()];
        let mut eligible=vec![false;self.targets.len()];
        for (i,cues) in &self.requirements{
            let ancestors=cues.iter().all(|&cue|qualified[cue]);
            qualified[*i]=ancestors&&present[*i];
            eligible[*i]=ancestors&&!present[*i];
        }
        Frontier{eligible,present:present.into_iter().filter(|&p|p).count()}
    }
    pub(crate) fn remaining(&self,raw:&[u8],frontier:&Frontier)->usize{
        let Some(colon)=raw.iter().position(|&x|x==b':')else{return 49};
        let suffix=raw[colon+1..].rsplit(|x|x.is_ascii()&&!x.is_ascii_alphanumeric()).next().unwrap_or_default();
        let base=(self.targets.len()-frontier.present).saturating_mul(50);
        if suffix.is_empty(){return base.saturating_add(49)}
        base.saturating_add(self.targets.iter().enumerate().filter(|(i,t)|frontier.eligible[*i]&&
            t.as_bytes().get(..suffix.len()).is_some_and(|v|v.eq_ignore_ascii_case(suffix)))
            .map(|(_,t)|t.len()-suffix.len()).min().unwrap_or(49))
    }
    pub(crate) fn annotation_budget(&self,results:usize,capacity:usize,budget:&mut crate::owned_inference::Budget,cancel:&std::sync::atomic::AtomicBool)->Result<()>{
        // All activated paths and evidence pins are retained in each result;
        // charge their actual extent instead of assuming 32 rules per role.
        let mut bytes=65536u64;
        for v in self.pins.iter().chain(self.paths.iter()){
            bytes=bytes.checked_add(crate::native_program::value_bytes(v,budget.max_bytes,0)?.checked_mul(4).ok_or("E_LIMIT: guidance annotation extent")?).ok_or("E_LIMIT: guidance annotation extent")?;
        }
        bytes=bytes.checked_add((self.targets.len()as u64).checked_add(self.withheld.len()as u64).and_then(|n|n.checked_mul(512)).ok_or("E_LIMIT: guidance annotations")?).ok_or("E_LIMIT: guidance annotations")?;
        budget.reserve(bytes.checked_mul(results as u64).ok_or("E_LIMIT: guidance result bytes")?)?;
        let per=(capacity as u64).checked_add(1024).and_then(|n|n.checked_mul(32)).and_then(|n|n.checked_add(bytes)).ok_or("E_LIMIT: guidance result work")?;
        budget.charge(per.checked_mul(results as u64).ok_or("E_LIMIT: guidance result work")?,cancel)
    }
    pub(crate) fn annotate(&self,results:&mut [Value]){
        if self.pins.is_empty(){return}
        for row in results{
            let words=terms(row["value"]["text"].as_str().unwrap_or_default());
            let used=self.targets.iter().filter(|t|words.contains(t.as_str())).collect::<Vec<_>>();
            let missing=self.paths.iter().filter(|path|{
                let present=|s:&Value|s.as_str().is_some_and(|v|words.contains(v));
                present(&path["associate"])&&path["when"].as_array().is_some_and(|cues|cues.iter().any(|cue|
                    cue.as_str().is_some_and(|s|self.targets.binary_search_by(|t|t.as_str().cmp(s)).is_ok())&&!present(cue)))
            }).collect::<Vec<_>>();
            row["knowledge"]=json!({"missingBridges":missing,"sources":self.pins,"matched":used,"activated":self.targets,"paths":self.paths,"withheld":self.withheld,"canonicalClaim":false});
        }
    }
}

// Written observations may also carry a typed, falsifiable picture of a
// scene. Infer conditional constraints only where all endpoints co-occur.
// Missing endpoints are unknown, not negative observations.
fn spatial(originals:&[Value],b:&mut Budget<'_>)->Result<Value>{
    spatial_loaded(b,&mut InlineWritten(originals))
}
fn spatial_loaded(b:&mut Budget<'_>,load:&mut impl WrittenReader)->Result<Value>{
    let count=load.count();
    type Edge=scene_language::Relation;
    let mut present=BTreeMap::<String,Mask>::new();
    let mut observations=BTreeMap::<Edge,Mask>::new();
    let mut dissent=BTreeMap::<Edge,Mask>::new();
    let extent=observations::blocks(count);
    let mut remember=|i:usize,edge:Edge,negative:bool,b:&mut Budget<'_>|->Result<()>{
        b.charge(16384,0)?;
        let cost=(observations.len()as u64+dissent.len()as u64+1).checked_mul(4096+extent*512)
            .ok_or("E_LIMIT: spatial observation graph")?;
        if cost>b.limits.memory_bytes/32{return Err("E_RESOURCE_EXHAUSTED: spatial support masks and records".into())}
        present.entry(edge.0.clone()).or_insert_with(||Mask::new(count)).set(i);
        present.entry(edge.2.clone()).or_insert_with(||Mask::new(count)).set(i);
        let table=if negative{&mut dissent}else{&mut observations};
        table.entry(edge).or_insert_with(||Mask::new(count)).set(i);
        Ok(())
    };
    for i in 0..count{
        load.scan(i,b,&mut |_,_,line,b|{
            let line=line.trim();
            if let Some(line)=line.strip_prefix("@scene "){
                let fields=line.split_whitespace().take(4).collect::<Vec<_>>();
                if fields.len()!=3||!matches!(fields[1],"above"|"left"|"touch"|"inside"|"larger"|"focus")||
                    [fields[0],fields[2]].iter().any(|w|w.len()>32||
                        !w.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'_'|b'-'))){
                    return Err("E_TYPE: expected @scene part relation other".into());
                }
                let (mut a,mut z)=(fields[0].to_ascii_lowercase(),fields[2].to_ascii_lowercase());
                if a==z{return Err("E_TYPE: identical spatial endpoints".into());}
                if fields[1]=="touch"&&a>z{std::mem::swap(&mut a,&mut z);}
                remember(i,(a,fields[1].into(),z),false,b)?;
            }else if !line.starts_with('@'){
                for sentence in line.split_inclusive(['.','!','?']){
                    b.charge((sentence.len()as u64).saturating_mul(16).saturating_add(32),0)?;
                    if let Some((edge,negative))=scene_language::caption(sentence){
                        remember(i,edge,negative,b)?;
                    }
                }
            }
            Ok(())
        })?;
    }
    let mut constraints=Vec::new();let mut unresolved=Vec::new();let absent=Mask::new(count);
    for ((a,op,z),mask) in &observations{
        b.charge(extent*256,0)?;
        let joint=present[a].intersection(&present[z]);
        let reverse=if op=="touch"{&absent}else{observations.get(&(z.clone(),op.clone(),a.clone())).unwrap_or(&absent)};
        let negated=dissent.get(&(a.clone(),op.clone(),z.clone())).unwrap_or(&absent);
        let mut contrary=reverse.clone();contrary.union(negated);
        let rule=json!({"terms":[a,op,z],"support":mask.wire(),"opposing":contrary.wire(),"unconfirmed":joint.without(mask).wire()});
        if mask.count()>=3&&contrary.count()==0&&mask.count()*4>=joint.count()*3{
            constraints.push(rule);
        }else{unresolved.push(rule);}
    }
    Ok(json!({"active":constraints,"unresolved":unresolved,"canonical":false}))
}

#[cfg(test)]
mod population_tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn ordinary_captions_vote_for_geometry_and_withhold_negated_relations()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let text=[
            "Dawn. The lantern is above the arch.",
            "Cold dusk. The arch is below the lantern.",
            "Fog. The lantern hangs low. The lantern is above the arch.",
            "The lantern is not above the arch. The arch is inside the lantern?",
        ];
        let rows=text.map(|text|json!({"text":text,"sha256":format!("{:x}",Sha256::digest(text.as_bytes()))}));
        let supported=spatial(&rows[..3],&mut b)?;
        assert_eq!(supported["active"][0]["terms"],json!(["lantern","above","arch"]));
        assert_eq!(supported["active"][0]["support"],7);
        let contradicted=spatial(&rows,&mut b)?;
        assert_eq!(contradicted["active"],json!([]));
        assert_eq!(contradicted["unresolved"].as_array().unwrap().len(),1);
        assert_eq!(contradicted["unresolved"][0]["opposing"],8);
        Ok(())
    }

    #[test]
    fn later_contradictory_scene_evidence_and_lexical_links_are_retained()->Result<()>{
        let cancel=AtomicBool::new(false);
        let documents=(0..73).map(|i|{
            let cue=if i%2==0{"dawn river"}else{"night tower"};
            let scene=if i==72{"@scene arch above moon"}else{"@scene moon above arch"};
            let text=format!("{cue} note{i}\n{scene}");
            json!({"text":text,"sha256":format!("{:x}",Sha256::digest(text.as_bytes()))})
        }).collect::<Vec<_>>();
        let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let graph=discover(&Value::Array(documents),"dawn",&mut b)?;
        assert_eq!(graph["schema"],observations::EXTENDED);
        assert_eq!(graph["geometry"]["active"],json!([]));
        assert_eq!(graph["geometry"]["unresolved"].as_array().unwrap().len(),2);
        let mut input=json!([{"profile":"K02","relations":graph}]);
        let mut budget=crate::owned_inference::Budget::new(64<<20,100_000_000);
        let guide=Guidance::bind(&input,"dawn",&mut budget,&cancel)?;
        assert!(guide.targets.contains(&"river".to_string()));
        assert!(!guide.targets.contains(&"above".to_string()));
        input[0]["relations"]["rules"][0]["supportMask"][3]=json!(2);
        assert!(Guidance::bind(&input,"dawn",&mut budget,&cancel).is_err());
        Ok(())
    }
    #[test]
    fn two_files_cannot_bridge_through_shared_evidence_in_a_late_word()->Result<()>{
        let cancel=AtomicBool::new(false);
        let role=|profile:&str,cue:&str,associate:&str,first:usize|{
            let roots=(0..25).map(|i|format!("{:064x}",first+i)).collect::<Vec<_>>();
            json!({"profile":profile,"relations":{"schema":observations::EXTENDED,"canonical":false,
                "originals":roots,"rules":[{"when":[cue],"associate":associate,"recurrent":2,"exceptions":0,
                "supportMask":[1,1],"exceptionMask":[0,0]}]}})
        };
        let mut budget=crate::owned_inference::Budget::new(64<<20,100_000_000);
        let mut rows=json!([role("K02","dawn","river",1),role("K03","river","mist",25)]);
        let pinned=Guidance::bind(&rows,"dawn",&mut budget,&cancel)?;
        assert_eq!(pinned.targets,vec!["river".to_string()]);
        rows[1]=role("K03","river","mist",26);
        assert!(Guidance::bind(&rows,"dawn",&mut budget,&cancel)?.targets.contains(&"mist".to_string()));
        Ok(())
    }
    #[test]
    fn full_graph_progress_has_no_128_bit_boundary()->Result<()>{
        let cancel=AtomicBool::new(false);
        let rules=(0..180).map(|i|json!({"when":["dawn"],"associate":format!("term{i:03}"),
            "recurrent":2,"exceptions":0,"supportMask":3,"exceptionMask":0})).collect::<Vec<_>>();
        let roots=(1..=3).map(|i|format!("{:064x}",i)).collect::<Vec<_>>();
        let mut budget=crate::owned_inference::Budget::new(64<<20,100_000_000);
        let rows=json!([{"profile":"K02","relations":{"canonical":false,"schema":observations::LEGACY,
            "originals":roots,"rules":rules}}]);
        let guidance=Guidance::bind(&rows,"dawn",&mut budget,&cancel)?;
        assert_eq!(guidance.targets.len(),180);
        let frontier=guidance.frontier(b"{\"text\":\"term179 ");
        assert_eq!(frontier.present,1);
        assert!(frontier.eligible[178]);assert!(!frontier.eligible[179]);
        assert!(guidance.remaining(b"{\"text\":\"term179 term178",&frontier)<guidance.remaining(b"{\"text\":\"term179 xyz",&frontier));
        Ok(())
    }

}
