//! Build source-grounded relational context for the acquired Creator.
//! This operates on actual source observations and native interpretation
//! alternatives, not a teacher answer, a semantic vocabulary, or authority.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn pointer(parent:&str,key:&str)->String{format!("{parent}/{}",key.replace('~',"~0").replace('/',"~1"))}
fn leaves(value:&Value,path:&str,out:&mut BTreeMap<String,Value>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(path.len()as u64+1,c)?;
    match value{
        Value::Object(m)=>for(key,v)in m{leaves(v,&pointer(path,key),out,b,c)?;},
        Value::Array(a)=>for(i,v)in a.iter().enumerate(){leaves(v,&format!("{path}/{i}"),out,b,c)?;},
        Value::Null=>{},
        _=>{let n=crate::native_program::value_bytes(value,b.max_bytes,0)?;
            b.reserve(n.checked_add(path.len()as u64+96).ok_or("E_LIMIT: source hypothesis")?)?;
            out.insert(path.into(),value.clone());}
    }Ok(())
}
/// Agreement over exact typed field paths, not bags of strings that could
/// confuse two different semantic roles. Incomplete alternatives establish
/// no consensus. They remain present in the untouched original report.
fn agreement(window:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,Value>>{
    if window["complete"]!=true{return Ok(BTreeMap::new())}
    let Some(rows)=window["alternatives"].as_array().filter(|a|!a.is_empty())else{return Ok(BTreeMap::new())};
    let mut result=None::<BTreeMap<String,Value>>;
    for row in rows{
        if row["searchComplete"]!=true||row["independentlyAccepted"]!=false{return Ok(BTreeMap::new())}
        let mut current=BTreeMap::new();leaves(&row["value"],"",&mut current,b,c)?;
        if let Some(known)=result.as_mut(){known.retain(|key,value|current.get(key)==Some(value));}
        else{result=Some(current);}
    }
    Ok(result.unwrap_or_default())
}
fn accepted_report<'a>(native:&'a Value,root:&str,modality:&str)->Option<&'a Value>{
    let report=&native["learnedInterpretation"];
    if report["schema"]=="nexus.creator-acquired-observation/1"&&report["sourceSha256"]==root&&
        report["modality"]==modality&&report["independentlyAccepted"]==false{Some(report)}else{None}
}
fn hypotheses(window:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    Ok(json!(agreement(window,b,c)?.into_iter().map(|(path,value)|json!({
        "path":path,"value":value,"epistemic":"provisional-acquired-alternative-agreement"
    })).collect::<Vec<_>>()))
}
#[derive(Clone)]
struct Region{id:String,parent:Option<String>,rect:[u64;4],source_pointer:String,hypotheses:Value}
fn rect(v:&Value)->Option<[u64;4]>{let a=v.as_array().filter(|a|a.len()==4)?;Some([a[0].as_u64()?,a[1].as_u64()?,a[2].as_u64()?,a[3].as_u64()?])}
fn contains(a:[u64;4],z:[u64;4])->bool{a[0]<=z[0]&&a[1]<=z[1]&&a[2]>=z[2]&&a[3]>=z[3]&&a!=z}
fn image(native:&Value,root:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(report)=accepted_report(native,root,"image")else{return Ok(None)};
    let Some(rows)=report["windows"].as_array()else{return Ok(None)};
    let mut regions=BTreeMap::<String,Region>::new();let mut duplicate=BTreeSet::new();
    for(i,row)in rows.iter().enumerate(){
        b.charge(1,c)?;let scope=&row["scope"];
        let(Some(id),Some(r),Some(w),Some(h))=(scope["regionId"].as_str(),rect(&scope["encodedRasterRect"]),
            scope["sourceWidth"].as_u64(),scope["sourceHeight"].as_u64())else{continue};
        if r[0]>=r[2]||r[1]>=r[3]||r[2]>w||r[3]>h{continue}
        if native["observations"].as_array().is_none_or(|a|!a.iter().any(|o|o["width"]==w&&o["height"]==h)){continue}
        if regions.contains_key(id){duplicate.insert(id.to_owned());continue}
        let parent=scope["parentRegionId"].as_str().map(str::to_owned);
        let source_pointer=format!("/learnedInterpretation/windows/{i}/scope/encodedRasterRect");
        b.reserve(id.len()as u64+source_pointer.len()as u64+256)?;
        regions.insert(id.into(),Region{id:id.into(),parent,rect:r,source_pointer,hypotheses:hypotheses(row,b,c)?});
    }
    regions.retain(|id,_|!duplicate.contains(id));
    if regions.is_empty(){return Ok(None)}
    let mut nodes=Vec::new();let mut edges=Vec::new();let mut sibling_groups=BTreeMap::<&str,Vec<&Region>>::new();
    for region in regions.values(){
        b.charge(1,c)?;
        nodes.push(json!({"region":region.id,"evidencePointer":region.source_pointer,"hypotheses":region.hypotheses}));
        if let Some(parent)=region.parent.as_deref().and_then(|id|regions.get(id)).filter(|p|contains(p.rect,region.rect)){
            edges.push(json!({"subject":parent.id,"predicate":"contains","object":region.id,"sourceRoot":root,
                "basis":"encoded-raster-interval"}));
            sibling_groups.entry(&parent.id).or_default().push(region);
        }
    }
    // A compact ordered sibling graph represents real interval relations.
    // Do not fabricate disjointness/semantic identity for overlapping crops,
    // or enumerate O(n²) arbitrary pair combinations in a large source.
    for siblings in sibling_groups.values(){
        for axis in 0..2{
            let mut ordered=siblings.clone();
            ordered.sort_by(|a,z|a.rect[axis].cmp(&z.rect[axis]).then(a.rect[axis+2].cmp(&z.rect[axis+2])).then(a.id.cmp(&z.id)));
            for pair in ordered.windows(2){
                b.charge(1,c)?;let(a,z)=(pair[0],pair[1]);
                if a.rect[axis+2]<=z.rect[axis]{
                    edges.push(json!({"subject":a.id,"predicate":if axis==0{"left-of"}else{"above"},"object":z.id,
                        "sourceRoot":root,"basis":"encoded-raster-interval"}));
                }
            }
        }
    }
    Ok(Some(json!({"regions":nodes,"relations":edges,"scope":"observed-hierarchy-and-ordered-siblings",
        "exhaustiveSemanticCoverage":false})))
}
fn finite_metric(value:&Value,lo:f64,hi:f64)->Option<f64>{value.as_f64().filter(|n|n.is_finite()&&*n>=lo&&*n<=hi)}
pub(crate) fn audio(native:&Value,root:&str,include_relations:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(observations)=native["observations"].as_array()else{return Ok(None)};
    let mut recordings=observations.iter().enumerate().filter(|(_,v)|v["schema"]=="asterion.creator-acoustic-observation/1");
    let Some((index,original))=recordings.next()else{return Ok(None)};
    if recordings.next().is_some(){return Ok(None)}

    let(Some(total),Some(rate),Some(channels),Some(intervals))=(original["frames"].as_u64(),original["sampleRate"].as_u64(),
        original["channels"].as_u64(),original["intervals"].as_array())else{return Ok(None)};
    if total==0||rate==0||channels==0||intervals.is_empty(){return Ok(None)}
    let mut nodes=Vec::new();let mut edges=Vec::new();let mut cursor=0u64;let mut previous=None::<(String,f64,f64)>;
    for(i,interval)in intervals.iter().enumerate(){
        b.charge(1,c)?;
        let(Some(count),Some(rms),Some(peak),Some(delta),Some(crossings))=(interval["frames"].as_u64(),
            finite_metric(&interval["rms"],0.0,1.0),finite_metric(&interval["peak"],0.0,1.0),
            finite_metric(&interval["meanAbsoluteDifference"],0.0,2.0),interval["zeroCrossings"].as_u64())else{return Ok(None)};
        let Some(end)=cursor.checked_add(count).filter(|e|*e<=total&&count>0&&crossings<=count)else{return Ok(None)};
        let id=format!("a/{i}");
        nodes.push(json!({"interval":id,"startFrame":cursor,"endFrame":end,"rms":rms,"peak":peak,
            "meanAbsoluteDifference":delta,"zeroCrossings":crossings,
            "evidencePointer":format!("/observations/{index}/intervals/{i}")}));
        if let Some((prior,prior_rms,prior_peak))=previous.take().filter(|_|include_relations){
            for(metric,a,z)in [("rms",prior_rms,rms),("peak",prior_peak,peak)]{
                edges.push(json!({"subject":prior,"predicate":if z>a{"less-than"}else if z<a{"greater-than"}else{"equal"},
                    "object":id,"metric":metric,"temporalOrder":"before",
                    "change":if z>a{"rises"}else if z<a{"falls"}else{"equal"},"sourceRoot":root,
                    "basis":"measured-decoded-recording-interval"}));
            }
        }
        previous=Some((id,rms,peak));cursor=end;
    }
    if cursor!=total{return Ok(None)}
    let mut windows=Vec::new();
    if let Some(rows)=accepted_report(native,root,"audio").and_then(|report|report["windows"].as_array()).filter(|_|include_relations){
        for(i,row)in rows.iter().enumerate(){
            b.charge(1,c)?;let scope=&row["scope"];
            let(Some(start),Some(frames))=(scope["startFrame"].as_u64(),scope["validFrames"].as_u64())else{continue};
            let Some(end)=start.checked_add(frames).filter(|end|*end<=total&&frames>0&&scope["sampleRate"]==rate)else{continue};
            let mut overlaps=Vec::new();
            for node in &nodes{
                b.charge(1,c)?;
                if node["startFrame"].as_u64().unwrap()<end&&node["endFrame"].as_u64().unwrap()>start{
                    overlaps.push(node["interval"].clone());
                }
            }
            windows.push(json!({"window":format!("w/{i}"),"startFrame":start,"endFrame":end,"overlapsMeasuredIntervals":overlaps,
                "scopePointer":format!("/learnedInterpretation/windows/{i}/scope"),"hypotheses":hypotheses(row,b,c)?}));
        }
    }
    Ok(Some(json!({"sampleRate":rate,"channels":channels,"frames":total,"measuredIntervals":nodes,"relations":edges,
        "learnedWindows":windows,"basis":"actual-original-decoded-acoustic-statistics","vocalIdentityEstablished":false})))
}
// A long source has one immutable exact original and many acquired local
// interpretations. Preserve their actual scopes and relationships without
// equating repeated literals with identity or merging unlike circumstances.
fn interval_coverage(mut ranges:Vec<(usize,usize)>,total:usize)->(usize,Vec<Value>){
    ranges.sort_unstable();let mut cursor=0usize;let mut covered=0usize;let mut gaps=Vec::new();
    for(a,z)in ranges{if a>cursor{gaps.push(json!([cursor,a]));cursor=a;}
        if z>cursor{covered+=z-cursor;cursor=z;}}
    if cursor<total{gaps.push(json!([cursor,total]));}(covered,gaps)
}
// A role is the actual typed object path, with array positions abstracted
// only where the decoded value really contains an array. Keep role bindings
// inside one acquired alternative; intersecting independent leaf marginals
// would fabricate combinations never proposed by the learned interpreter.
#[derive(Clone,Debug,PartialEq,Eq,PartialOrd,Ord)]
struct RelationKey{role:Vec<String>,anchor_field:String,start:usize,end:usize}
#[derive(Clone)]
struct RelationCandidate{window:usize,alternative:usize,complete:bool,object_path:String,fields:BTreeMap<String,Value>}
fn collect_relations(value:&Value,path:&str,role:&mut Vec<String>,window:usize,alternative:usize,complete:bool,
    literals:&BTreeMap<String,Vec<(usize,usize)>>,out:&mut BTreeMap<RelationKey,Vec<RelationCandidate>>,
    b:&mut Budget,c:&AtomicBool)->Result<()> {
    b.charge(path.len()as u64+1,c)?;
    match value{
        Value::Object(object)=>{
            let fields=object.iter().filter(|(_,v)|v.is_string()||v.is_number()||v.is_boolean())
                .map(|(k,v)|(k.clone(),v.clone())).collect::<BTreeMap<_,_>>();
            // Joint object bindings, not independent occurrence frequency.
            if fields.len()>1{for(field,v)in &fields{
                if !v.is_string(){continue}
                let anchor_path=pointer(path,field);
                for &(start,end) in literals.get(&anchor_path).into_iter().flatten(){
                    let extent=crate::native_program::value_bytes(&json!(fields),b.max_bytes,0)?;
                    b.reserve(extent.checked_add(path.len()as u64+field.len()as u64+role.iter().map(|p|p.len()as u64).sum::<u64>()+256).ok_or("E_LIMIT: source relation binding")?)?;
                    out.entry(RelationKey{role:role.clone(),anchor_field:field.clone(),start,end}).or_default()
                        .push(RelationCandidate{window,alternative,complete,object_path:path.to_owned(),fields:fields.clone()});
                }
            }}
            for(k,v)in object{role.push(format!("field:{k}"));collect_relations(v,&pointer(path,k),role,window,alternative,complete,literals,out,b,c)?;role.pop();}
        }
        Value::Array(values)=>for(i,v)in values.iter().enumerate(){role.push("array-item".into());
            collect_relations(v,&format!("{path}/{i}"),role,window,alternative,complete,literals,out,b,c)?;role.pop();},
        _=>{}
    }Ok(())
}
fn relational_context(index:BTreeMap<RelationKey,Vec<RelationCandidate>>,root:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut groups=Vec::new();
    // Abstract recurring relation shapes across different source literals.
    // Typed role signatures do not depend upon names or array positions;
    // retain actual separate supporting spans so a duplicate overlapping
    // crop cannot inflate the number of examples.
    let mut patterns=BTreeMap::<(Vec<String>,String,Vec<(String,&'static str)>),BTreeSet<(usize,usize)>>::new();
    for(key,bindings)in index{
        b.charge(bindings.len()as u64+1,c)?;
        let windows=bindings.iter().map(|r|r.window).collect::<BTreeSet<_>>();
        for binding in &bindings{
            if !binding.complete{continue}
            let shape=binding.fields.iter().map(|(field,value)|(field.clone(),if value.is_string(){"string"}else if value.is_boolean(){"boolean"}else{"number"})).collect::<Vec<_>>();
            b.charge(shape.len()as u64+1,c)?;
            b.reserve(key.role.iter().map(|p|p.len()as u64).sum::<u64>()+key.anchor_field.len()as u64+shape.iter().map(|(f,_)|f.len()as u64+32).sum::<u64>()+192)?;
            patterns.entry((key.role.clone(),key.anchor_field.clone(),shape)).or_default().insert((key.start,key.end));
        }
        // A shared original occurrence, not merely equal names elsewhere,
        // provides the join. Alternative IDs remain explicit. Do not select
        // a preferred binding or silently unify competing semantic facts.
        if windows.len()<2{continue}
        let mut variants=BTreeMap::<String,(BTreeMap<String,Value>,Vec<Value>)>::new();
        let mut field_values=BTreeMap::<String,BTreeMap<String,BTreeSet<usize>>>::new();
        for binding in bindings{
            let raw=json!(binding.fields);
            let digest=crate::operative::digest_metered("creator-source-joint-role/1",&raw,&mut|n|b.charge(n,c))?;
            let entry=variants.entry(digest).or_insert_with(||(binding.fields.clone(),Vec::new()));
            if entry.0!=binding.fields{return Err("E_INTEGRITY: Creator relational binding digest collision".into())}
            entry.1.push(json!({"window":format!("w/{}",binding.window),"alternative":binding.alternative,"searchComplete":binding.complete,"objectPointer":binding.object_path}));
            for(k,v)in &binding.fields{
                let digest=crate::operative::digest_metered("creator-source-joint-field/1",v,&mut|n|b.charge(n,c))?;
                field_values.entry(k.clone()).or_default().entry(digest).or_default().insert(binding.window);
            }
        }
        let differences=field_values.into_iter().filter_map(|(field,values)|{
            if values.len()<2{return None}
            // Scope disagreement can reflect alternative reading, not a
            // contradiction in the original text.
            Some(field)
        }).collect::<Vec<_>>();
        let item=json!({"role":key.role,"anchorField":key.anchor_field,"originalByteSpan":[key.start,key.end],"sourceRoot":root,
            "jointAlternatives":variants.into_iter().map(|(digest,(fields,observations))|json!({"bindingDigest":digest,"jointFields":fields,"observations":observations})).collect::<Vec<_>>(),
            "varyingRoles":differences,"basis":"same-original-anchor-occurrence-in-acquired-object-role",
            "bindingTruthEstablished":false,"identityEstablished":false});
        let extent=crate::native_program::value_bytes(&item,b.max_bytes,0)?;b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Creator relation abstraction")?)?;
        groups.push(item);
    }
    let mut templates=Vec::new();
    for((role,anchor,shape),spans)in patterns{
        // count only nonoverlapping original occurrences, not duplicated
        // substrings/sibling window projections of one occurrence.
        let mut spans=spans.into_iter().collect::<Vec<_>>();spans.sort_by_key(|(a,z)|(*z,*a));
        let mut independent=Vec::new();let mut end=0;
        for(a,z)in spans{b.charge(1,c)?;if a>=end{independent.push([a,z]);end=z;}}
        if independent.len()<2{continue}
        let item=json!({"role":role,"anchorField":anchor,"jointRoleTypes":shape,"independentOriginalAnchorSpans":independent,
            "sourceRoot":root,"basis":"recurrent-acquired-joint-role-shape","universalRuleEstablished":false,
            "semanticTruthEstablished":false});
        let extent=crate::native_program::value_bytes(&item,b.max_bytes,0)?;b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Creator relation template")?)?;templates.push(item);
    }
    Ok(json!({"sharedOccurrenceBindings":groups,"recurringTypedRoleTemplates":templates,
        "optionalJointBindingWitness":{"basis":"same-original-anchor-occurrence-in-acquired-object-role",
            "scopeFields":["sourceRoot","role","anchorField","originalByteSpan"],"copyOneAlternativeFields":["jointFields","bindingDigest"],
            "epistemic":"provisional-acquired-representation-not-semantic-truth"}}))
}
/// Preserve each actually acquired joint record as one hyperedge, but only
/// if at least two different field roles are anchored to distinct literal
/// spans in that exact source and alternative. This prevents leaf marginal
/// agreement from fabricating links, even when both leaves occur elsewhere.
fn joint_incidence(index:&BTreeMap<RelationKey,Vec<RelationCandidate>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut grouped=BTreeMap::<(usize,usize,String,Vec<String>),(BTreeMap<String,Value>,BTreeMap<String,BTreeSet<(usize,usize)>>)>::new();
    for(key,bindings)in index{for binding in bindings{
        b.charge(1,c)?;if !binding.complete{continue}
        let identity=(binding.window,binding.alternative,binding.object_path.clone(),key.role.clone());
        if !grouped.contains_key(&identity){
            let fields=crate::native_program::value_bytes(&json!(binding.fields),b.max_bytes,0)?;
            b.reserve(fields.checked_add(binding.object_path.len()as u64+key.role.iter().map(|p|p.len()as u64+32).sum::<u64>()+256)
                .ok_or("E_LIMIT: source joint incidence arena")?)?;
        }
        let entry=grouped.entry(identity).or_insert_with(||(binding.fields.clone(),BTreeMap::new()));
        if entry.0!=binding.fields{return Err("E_INTEGRITY: conflicting exact Creator source record".into())}
        b.reserve(key.anchor_field.len()as u64+64)?;
        entry.1.entry(key.anchor_field.clone()).or_default().insert((key.start,key.end));
    }}
    let mut records=Vec::new();
    for((window,alternative,path,role),(fields,positions))in grouped{
        b.charge(positions.len()as u64+1,c)?;
        if positions.len()<2{continue}
        // Different roles must have separate byte evidence. If a single
        // repeated name supports both roles, do not claim a linked record.
        let mut minima=Vec::new();let mut maxima=Vec::new();
        for(field,spans)in &positions{
            b.charge(spans.len()as u64+1,c)?;
            if let Some(end)=spans.iter().map(|(_,z)|*z).min(){minima.push((end,field.clone()));}
            if let Some(start)=spans.iter().map(|(a,_)|*a).max(){maxima.push((start,field.clone()));}
        }
        let width=positions.len()as u64;
        b.charge(width.saturating_mul(width.checked_ilog2().unwrap_or(0)as u64+1).saturating_mul(2),c)?;
        minima.sort_unstable();maxima.sort_unstable_by(|a,z|z.cmp(a));
        let positions=positions.into_iter().filter_map(|(field,spans)|{
            let end=minima.iter().find(|(_,f)|f!=&field).map(|(n,_)|*n);
            let start=maxima.iter().find(|(_,f)|f!=&field).map(|(n,_)|*n);
            let distinct=spans.into_iter().filter(|(a,z)|end.is_some_and(|n|n<=*a)||start.is_some_and(|n|*z<=n)).collect::<BTreeSet<_>>();
            (!distinct.is_empty()).then_some((field,distinct))
        }).collect::<BTreeMap<_,_>>();
        if positions.len()<2{continue}
        let item=json!({"window":format!("w/{window}"),"alternative":alternative,"objectPointer":path,"role":role,
            "jointFields":fields,"exactRoleSpans":positions,"semanticTruthEstablished":false});
        let extent=crate::native_program::value_bytes(&item,b.max_bytes,0)?;
        b.reserve(extent.checked_add(192).ok_or("E_LIMIT: source joint incidence record")?)?;
        records.push(item);
    }
    Ok(json!(records))
}
/// Compact cross-original relational incidence: each bridge names an exact
/// literal and source-local record addresses. It is an index over candidate
/// learned links, not a Cartesian product of speculative relations, not a
/// shared entity identity, and never an inferred transitive causal claim.
fn source_bridges(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut roots=BTreeMap::<&str,usize>::new();for row in rows{
        if let Some(root)=row["root"].as_str(){*roots.entry(root).or_default()+=1;}
    }
    let mut groups=BTreeMap::<String,(String,BTreeMap<String,Vec<Value>>)>::new();
    for row in rows{
        b.charge(1,c)?;let Some(root)=row["root"].as_str()else{continue};
        if roots.get(root)!=Some(&1){continue}
        let records=&row["native"]["semanticRelations"]["textual"]["jointSourceIncidence"];
        for(i,record)in records.as_array().into_iter().flatten().enumerate(){
            let Some(positions)=record["exactRoleSpans"].as_object()else{continue};
            for(field,spans)in positions{
                b.charge(1,c)?;let Some(literal)=record["jointFields"][field].as_str()else{continue};
                let digest=format!("{:x}",Sha256::digest(literal.as_bytes()));
                let address=json!({"sourceRoot":root,"recordIndex":i,"anchorField":field,"originalByteSpans":spans,
                    "role":record["role"],"window":record["window"],"alternative":record["alternative"],"objectPointer":record["objectPointer"],
                    "jointFields":record["jointFields"],"distinctlyAnchoredFields":record["exactRoleSpans"]});
                let extent=crate::native_program::value_bytes(&address,b.max_bytes,0)?;
                b.reserve(extent.checked_add(literal.len()as u64+192).ok_or("E_LIMIT: cross-original role bridge")?)?;
                let group=groups.entry(digest).or_insert_with(||(literal.to_owned(),BTreeMap::new()));
                if group.0!=literal{return Err("E_INTEGRITY: cross-original role literal digest collision".into())}
                group.1.entry(root.to_owned()).or_default().push(address);
            }
        }
    }
    let bridges=groups.into_iter().filter_map(|(digest,(literal,incidence))|{
        if incidence.len()<2{return None}
        Some(json!({"literal":literal,"literalSha256":digest,"originals":incidence,
            "basis":"same-exact-literal-in-separate-acquired-joint-records","sameEntityEstablished":false,"transitiveCausationEstablished":false}))
    }).collect::<Vec<_>>();
    let graph=json!({"schema":"asterion.creator-cross-original-relations/1","bridgeGroups":bridges,
        "addresses":"sourceRoot -> native.semanticRelations.textual.jointSourceIncidence[recordIndex]",
        "optionalBridgeWitness":{"basis":"same-exact-literal-in-separate-acquired-joint-records","leftRecord":["sourceRoot","recordIndex","anchorField"],"rightRecord":["sourceRoot","recordIndex","anchorField"],"literal":"exact shared source literal"},
        "independentlyAccepted":false,"canonicalTruth":false});
    let n=crate::native_program::value_bytes(&graph,b.max_bytes,0)?;
    b.reserve(n.checked_add(256).ok_or("E_LIMIT: cross-original relational representation")?)?;
    Ok(graph)
}
// Compare a typed acquired textual spatial hypothesis to independent
// acquired image labels and actual encoded-raster coordinates. These are
// conditional multimodal alternatives, never an assertion that two
// originals depict the same scene, identity, pose or physical depth.
#[derive(Clone)]
struct VisualLabel{region:String,rect:[u64;4],pointer:String,role_paths:BTreeSet<String>}
fn image_labels(native:&Value,graph:&Value,needed:&BTreeSet<String>,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,Vec<VisualLabel>>>{
    let mut labels=BTreeMap::<String,Vec<VisualLabel>>::new();
    for region in graph["regions"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let(Some(id),Some(path))=(region["region"].as_str(),region["evidencePointer"].as_str())else{continue};
        let Some(r)=native.pointer(path).and_then(rect)else{continue};
        let mut local=BTreeMap::<String,BTreeSet<String>>::new();
        for field in region["hypotheses"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            if let(Some(value),Some(role))=(field["value"].as_str(),field["path"].as_str()){
                if needed.contains(value){b.reserve(value.len()as u64+role.len()as u64+96)?;local.entry(value.into()).or_default().insert(role.into());}
            }
        }
        for(value,role_paths)in local{
            b.reserve(id.len()as u64+path.len()as u64+value.len()as u64+128)?;
            labels.entry(value).or_default().push(VisualLabel{region:id.into(),rect:r,pointer:path.into(),role_paths});
        }
    }Ok(labels)
}
fn distinct_label<'a>(candidates:&'a[VisualLabel],b:&mut Budget,c:&AtomicBool)->Result<Option<&'a VisualLabel>>{
    b.charge(candidates.len()as u64+1,c)?;
    let Some(narrow)=candidates.iter().min_by_key(|r|(r.rect[2]-r.rect[0])as u128*(r.rect[3]-r.rect[1])as u128)else{return Ok(None)};
    // A genuine hierarchy can localize a repeated nested hypothesis. Two
    // incomparable locations or identical boxes with independent IDs are
    // not resolved by a convenient first match.
    Ok(candidates.iter().all(|other|other.region==narrow.region||contains(other.rect,narrow.rect)).then_some(narrow))
}
fn projection_comparison(predicate:&str,a:[u64;4],z:[u64;4])->Option<bool>{
    let disjoint=|a:[u64;4],z:[u64;4]|a[2]<=z[0]||z[2]<=a[0]||a[3]<=z[1]||z[3]<=a[1];
    let area=|r:[u64;4]|(r[2]-r[0])as u128*(r[3]-r[1])as u128;
    match predicate{
        "left-of"=>if a[2]<=z[0]{Some(true)}else if z[2]<=a[0]{Some(false)}else{None},
        "right-of"=>if z[2]<=a[0]{Some(true)}else if a[2]<=z[0]{Some(false)}else{None},
        "above"=>if a[3]<=z[1]{Some(true)}else if z[3]<=a[1]{Some(false)}else{None},
        "below"=>if z[3]<=a[1]{Some(true)}else if a[3]<=z[1]{Some(false)}else{None},
        "inside"=>if contains(z,a){Some(true)}else if contains(a,z)||disjoint(a,z){Some(false)}else{None},
        "contains"=>if contains(a,z){Some(true)}else if contains(z,a)||disjoint(a,z){Some(false)}else{None},
        // These are projected acquired apertures, not physical object area
        // or a verified segmentation. Equal extents do not establish order.
        "larger-than"|"larger-in-frame-than"=>match area(a).cmp(&area(z)){std::cmp::Ordering::Greater=>Some(true),std::cmp::Ordering::Less=>Some(false),_=>None},
        "smaller-than"|"smaller-in-frame-than"=>match area(a).cmp(&area(z)){std::cmp::Ordering::Less=>Some(true),std::cmp::Ordering::Greater=>Some(false),_=>None},
        "disjoint"=>if disjoint(a,z){Some(true)}else{None},
        _=>None
    }
}
#[derive(Clone)]
struct TextualSpatial{root:String,index:usize,left_field:String,right_field:String,left:String,right:String,predicate:String,record:Value}
fn spatial_record(root:&str,index:usize,record:&Value)->Option<TextualSpatial>{
    let fields=record["jointFields"].as_object()?;let anchors=record["exactRoleSpans"].as_object()?;
    // Only the acquired recognizer's already-typed spatial relations are
    // compared. Unknown predicates, aliases and creative descriptions
    // remain in their exact original context, not lexical classifications.
    let p=["predicate","relationship","relation"].iter().find_map(|k|fields.get(*k).and_then(Value::as_str))?;
    if !matches!(p,"left-of"|"right-of"|"above"|"below"|"inside"|"contains"|"disjoint"|"larger-than"|"smaller-than"|"larger-in-frame-than"|"smaller-in-frame-than"){return None}
    let role=|keys:&[&str]|{
        let mut values=keys.iter().filter_map(|k|anchors.get(*k).and_then(Value::as_array).filter(|a|!a.is_empty())
            .and_then(|_|fields.get(*k).and_then(Value::as_str)).map(|v|((*k).to_owned(),v.to_owned())));
        let one=values.next()?;if values.next().is_some(){None}else{Some(one)}
    };
    let(left_field,left)=role(&["subject","from","source"])?;let(right_field,right)=role(&["object","to","target"])?;
    if left==right{return None}
    let extremes=|field:&str|->Option<(u64,u64)>{
        let spans=anchors.get(field)?.as_array()?;
        Some((spans.iter().filter_map(|s|s[1].as_u64()).min()?,spans.iter().filter_map(|s|s[0].as_u64()).max()?))
    };
    let(a,z)=(extremes(&left_field)?,extremes(&right_field)?);
    if a.0>z.1&&z.0>a.1{return None}
    Some(TextualSpatial{root:root.into(),index,left_field,right_field,left,right,predicate:p.into(),record:record.clone()})
}
fn matched_image(text:&TextualSpatial,root:&str,labels:&BTreeMap<String,Vec<VisualLabel>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let(Some(left),Some(right))=(labels.get(&text.left),labels.get(&text.right))else{return Ok(None)};
    let(a,z)=(distinct_label(left,b,c)?,distinct_label(right,b,c)?);
    let measure=match(a,z){(Some(a),Some(z))if a.region!=z.region=>projection_comparison(&text.predicate,a.rect,z.rect),_=>None};
    let read=|r:Option<&VisualLabel>|r.map(|r|json!({"region":r.region,"encodedRasterRect":r.rect,"scopePointer":r.pointer,"acquiredLabelRolePaths":r.role_paths}));
    let observation=json!({"imageSourceRoot":root,"leftRegion":read(a),"rightRegion":read(z),"leftRegionCandidates":left.len(),"rightRegionCandidates":right.len(),
        "comparison":match measure{Some(true)=>"compatible-projection",Some(false)=>"opposite-projection",None=>"unresolved-projection"},
        "basis":"conditional-acquired-label-association-and-measured-raster-geometry","sameSceneEstablished":false,"sameEntityEstablished":false});
    let extent=crate::native_program::value_bytes(&observation,b.max_bytes,0)?;
    b.reserve(extent.checked_add(192).ok_or("E_LIMIT: cross-modal projection evidence")?)?;
    Ok(Some(observation))
}
/// Source rows may either carry just-built local representations or require
/// a re-read of original observations. In the latter mode only explicitly
/// requested roots are considered, and no cached semantic graph is trusted.
pub(crate) fn multimodal_graph(rows:&[Value],recompute:bool,wanted:Option<&BTreeSet<&str>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut counts=BTreeMap::<&str,usize>::new();for row in rows{
        if let Some(root)=row["root"].as_str(){b.charge(1,c)?;*counts.entry(root).or_default()+=1;}
    }
    let eligible=|row:&Value|row["root"].as_str().is_some_and(|root|counts.get(root)==Some(&1)&&wanted.is_none_or(|roots|roots.contains(root)));
    let mut textual=Vec::new();let mut needed=BTreeSet::new();
    for row in rows.iter().filter(|row|eligible(row)){
        b.charge(1,c)?;let root=row["root"].as_str().unwrap();
        let reread;if recompute{reread=cross_incidence(row,b,c)?;}else{reread=None;}
        let records=if recompute{reread.as_ref()}else{Some(&row["native"]["semanticRelations"]["textual"]["jointSourceIncidence"])};
        for(i,record)in records.and_then(Value::as_array).into_iter().flatten().enumerate(){
            let n=crate::native_program::value_bytes(record,b.max_bytes,0)?;
            b.charge(n.div_ceil(8)+1,c)?;
            if let Some(item)=spatial_record(root,i,record){
                let n=crate::native_program::value_bytes(record,b.max_bytes,0)?;
                b.reserve(n.checked_add(item.left.len()as u64+item.right.len()as u64+root.len()as u64+384).ok_or("E_LIMIT: multimodal textual hypothesis")?)?;
                needed.insert(item.left.clone());needed.insert(item.right.clone());textual.push(item);
            }
        }
    }
    let mut visuals=BTreeMap::<String,BTreeMap<String,Vec<VisualLabel>>>::new();
    let mut visual_presence=BTreeMap::<String,BTreeSet<String>>::new();
    if !needed.is_empty(){for row in rows.iter().filter(|row|eligible(row)){
        let root=row["root"].as_str().unwrap();let native=&row["native"];
        let reread;if recompute{reread=image(native,root,b,c)?;}else{reread=None;}
        let graph=if recompute{reread.as_ref()}else{Some(&native["semanticRelations"]["spatial"])};
        if let Some(graph)=graph{
            let labels=image_labels(native,graph,&needed,b,c)?;
            if labels.is_empty(){continue}
            for label in labels.keys(){b.reserve(label.len()as u64+root.len()as u64+96)?;visual_presence.entry(label.clone()).or_default().insert(root.to_owned());}
            visuals.insert(root.to_owned(),labels);
        }
    }}
    let mut claims=Vec::new();
    for relation in textual{
        b.charge(1,c)?;let mut evidence=Vec::new();
        if let(Some(left),Some(right))=(visual_presence.get(&relation.left),visual_presence.get(&relation.right)){
            b.charge(left.len()as u64+right.len()as u64+1,c)?;
            for root in left.intersection(right){
                if root==&relation.root{continue}
                if let Some(obs)=matched_image(&relation,root,&visuals[root],b,c)?{evidence.push(obs);}
            }
        }
        if evidence.is_empty(){continue}
        let compatible=evidence.iter().any(|e|e["comparison"]=="compatible-projection");
        let opposite=evidence.iter().any(|e|e["comparison"]=="opposite-projection");
        let state=if compatible&&opposite{"conflicting-projections"}else if compatible{"some-compatible-projections"}else if opposite{"some-opposite-projections"}else{"unresolved-projections"};
        let item=json!({"textSourceRoot":relation.root,"textRecordIndex":relation.index,"subjectField":relation.left_field,"objectField":relation.right_field,
            "subjectLiteral":relation.left,"objectLiteral":relation.right,"predicate":relation.predicate,"textualJointRecord":relation.record,
            "imageComparisons":evidence,"state":state,"semanticAgreementEstablished":false,"canonicalTruth":false});
        let n=crate::native_program::value_bytes(&item,b.max_bytes,0)?;
        b.reserve(n.checked_add(256).ok_or("E_LIMIT: multimodal joint hypothesis")?)?;
        claims.push(item);
    }
    Ok(json!({"schema":"asterion.creator-multimodal-spatial-synthesis/1","relations":claims,"canonicalTruth":false,
        "optionalComparisonWitness":{"basis":"conditional-acquired-label-association-and-measured-raster-geometry","textSourceRoot":"exact source","textRecordIndex":"exact joint record","imageSourceRoot":"exact original",
            "comparison":"compatible-projection | opposite-projection | unresolved-projection"}}))
}
pub(crate) fn cross_incidence(row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(root)=row["root"].as_str()else{return Ok(None)};
    let Some(mut graph)=text_policy(&row["native"],row,root,true,b,c)?else{return Ok(None)};
    Ok(Some(graph["jointSourceIncidence"].take()))
}
pub(crate) fn text(native:&Value,row:&Value,root:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    text_policy(native,row,root,false,b,c)
}
fn text_policy(native:&Value,row:&Value,root:&str,cross_original:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(report)=accepted_report(native,root,"text")else{return Ok(None)};
    let Some(source)=native["observations"].as_array().and_then(|a|{
        let mut texts=a.iter().filter_map(|v|v["selection"]["text"].as_str());
        let first=texts.next()?;if texts.next().is_some(){None}else{Some(first)}
    })else{return Ok(None)};
    b.charge(source.len()as u64/8+1,c)?;
    if row["sha256"]!=root||row["bytes"].as_u64()!=Some(source.len()as u64)||format!("{:x}",Sha256::digest(source.as_bytes()))!=root{return Ok(None)}
    let Some(windows)=report["windows"].as_array()else{return Ok(None)};
    let mut literals=Vec::new();let mut local=Vec::new();let mut source_ranges=Vec::new();let mut complete_ranges=Vec::new();
    let mut role_values=BTreeMap::<String,BTreeMap<String,Vec<String>>>::new();
    let mut occurrence_index=BTreeMap::<(String,String,u64,u64),BTreeSet<String>>::new();let mut ordered=Vec::new();
    let mut relation_index=BTreeMap::<RelationKey,Vec<RelationCandidate>>::new();
    for(i,window)in windows.iter().enumerate(){
        b.charge(1,c)?;let scope=&window["scope"];
        let(Some(start),Some(end))=(scope["startByte"].as_u64().and_then(|n|usize::try_from(n).ok()),scope["endByte"].as_u64().and_then(|n|usize::try_from(n).ok()))else{continue};
        let Some(fragment)=source.get(start..end).filter(|v|!v.is_empty())else{continue};
        source_ranges.push((start,end));let id=format!("w/{i}");ordered.push((start,end,id.clone()));
        // A complete alternative agreement is more precise than an isolated
        // generated candidate. Neither establishes the truth of a claim.
        let (fields,occurrences,all_complete,local_relations)=b.with_live_scope(|b|{
            let mut local_relations=BTreeMap::new();
            let agreed=agreement(window,b,c)?;
            let alternatives=window["alternatives"].as_array().map(Vec::as_slice).unwrap_or_default();
            let all_complete=window["complete"]==true&&!alternatives.is_empty()&&alternatives.iter().all(|r|r["searchComplete"]==true&&r["independentlyAccepted"]==false);
            let mut candidates=BTreeMap::<(String,String),(Value,BTreeSet<usize>,BTreeMap<(usize,usize),BTreeSet<usize>>)>::new();
            for(j,alt)in alternatives.iter().enumerate(){
                b.charge(1,c)?;if alt["independentlyAccepted"]!=false{continue;}
                let mut typed=BTreeMap::new();leaves(&alt["value"],"",&mut typed,b,c)?;
                let mut exact_literals=BTreeMap::<String,Vec<(usize,usize)>>::new();
                for item in alt["literalSupport"].as_array().into_iter().flatten(){
                    b.charge(1,c)?;let Some(path)=item["path"].as_str()else{continue};
                    let Some(v)=typed.get(path).and_then(Value::as_str)else{continue};
                    let(Some(a),Some(z))=(item["startByte"].as_u64().and_then(|n|usize::try_from(n).ok()),item["endByte"].as_u64().and_then(|n|usize::try_from(n).ok()))else{continue};
                    if a>=z||fragment.get(a..z)!=Some(v){continue}
                    exact_literals.entry(path.to_owned()).or_default().push((start+a,start+z));
                }
                for spans in exact_literals.values_mut(){spans.sort_unstable();spans.dedup();}
                collect_relations(&alt["value"],"",&mut Vec::new(),i,j,window["complete"]==true&&alt["searchComplete"]==true,&exact_literals,&mut local_relations,b,c)?;
                for(path,value)in typed{
                    let digest=crate::operative::digest_metered("creator-source-typed-value/1",&value,&mut|n|b.charge(n,c))?;
                    let entry=candidates.entry((path.clone(),digest)).or_insert_with(||(value.clone(),BTreeSet::new(),BTreeMap::new()));
                    if entry.0!=value{return Err("E_INTEGRITY: exact source hypothesis digest collision".into())}entry.1.insert(j);
                    if let Some(value)=value.as_str(){for item in alt["literalSupport"].as_array().into_iter().flatten(){
                        b.charge(1,c)?;if item["path"]!=path{continue;}
                        let(Some(a),Some(z))=(item["startByte"].as_u64().and_then(|n|usize::try_from(n).ok()),item["endByte"].as_u64().and_then(|n|usize::try_from(n).ok()))else{continue};
                        if fragment.get(a..z)!=Some(value)||a>=z{continue;}
                        entry.2.entry((start+a,start+z)).or_default().insert(j);
                    }}
                }
            }
            let mut fields=Vec::new();let mut occurrences=Vec::new();
            for((path,digest),(value,alternatives_seen,spans))in candidates{
                let unanimous=all_complete&&agreed.get(&path)==Some(&value);
                let locations=spans.into_iter().map(|((a,z),support)|{
                    let exact=unanimous&&support.len()==alternatives.len();
                    if exact{occurrences.push(json!({"window":id,"hypothesisPath":path,"originalByteSpan":[a,z],
                        "literalSha256":format!("{:x}",Sha256::digest(source[a..z].as_bytes())),"basis":"exact-original-literal","semanticEntailmentEstablished":false}));}
                    json!({"originalByteSpan":[a,z],"supportingAlternatives":support.len(),"allAlternativesSupport":exact})
                }).collect::<Vec<_>>();
                fields.push(json!({"path":path,"value":value,"valueDigest":digest,"supportingAlternatives":alternatives_seen.len(),
                    "alternativesExamined":alternatives.len(),"unanimousCompleteFrontier":unanimous,"candidateLiteralLocations":locations,
                    "epistemic":"provisional-acquired-role-hypothesis"}));
            }
            Ok((fields,occurrences,all_complete,local_relations))
        })?;
        // The relation index survives the temporary alternatives arena. Account
        // retained per-window bindings after that arena is released.
        for (key,bindings) in local_relations{for binding in &bindings{
            b.charge(1,c)?;let extent=crate::native_program::value_bytes(&json!(binding.fields),b.max_bytes,0)?;
            b.reserve(extent.checked_add(binding.object_path.len()as u64+key.anchor_field.len()as u64+key.role.iter().map(|p|p.len()as u64).sum::<u64>()+256).ok_or("E_LIMIT: retained Creator relation binding")?)?;
        }relation_index.entry(key).or_default().extend(bindings);}
        if all_complete{complete_ranges.push((start,end));}
        for field in &fields{
            let path=field["path"].as_str().unwrap();let digest=field["valueDigest"].as_str().unwrap();
            // Same exact typed role/value may help the learned constructor
            // track a repeated concept. This is not a co-reference verdict.
            if field["unanimousCompleteFrontier"]==true||field["candidateLiteralLocations"].as_array().is_some_and(|v|!v.is_empty()){
                role_values.entry(path.to_owned()).or_default().entry(digest.to_owned()).or_default().push(id.clone());
            }
            for location in field["candidateLiteralLocations"].as_array().into_iter().flatten(){
                b.charge(1,c)?;
                let a=location["originalByteSpan"][0].as_u64().unwrap();let z=location["originalByteSpan"][1].as_u64().unwrap();
                b.reserve(path.len()as u64+digest.len()as u64+id.len()as u64+192)?;
                occurrence_index.entry((path.to_owned(),digest.to_owned(),a,z)).or_default().insert(id.clone());
            }
        }
        let item=json!({"window":id,"originalByteSpan":[start,end],"scopePointer":format!("/learnedInterpretation/windows/{i}/scope"),
            "sourceLiteralSha256":format!("{:x}",Sha256::digest(fragment.as_bytes())),"windowKind":scope["windowKind"],
            "crossesByteBoundary":scope["crossesByteBoundary"].as_u64().filter(|n|*n>start as u64&&*n<end as u64),"leftBoundaryCandidate":scope["leftBoundaryCandidate"],
            "rightBoundaryCandidate":scope["rightBoundaryCandidate"],"allAlternativesComplete":all_complete,"typedRoleHypotheses":fields,
            "localRolesAreNotGlobalFacts":true});
        let extent=crate::native_program::value_bytes(&item,b.max_bytes,0)?;b.reserve(extent.checked_add(512).ok_or("E_LIMIT: long source semantic local record")?)?;
        b.charge(extent.div_ceil(16)+1,c)?;local.push(item);literals.extend(occurrences);
    }
    if local.is_empty(){return Ok(None)}
    ordered.sort();let mut edges=Vec::new();
    for pair in ordered.windows(2){b.charge(1,c)?;let(a,z)=(&pair[0],&pair[1]);
        if a.1<=z.0{edges.push(json!({"subject":a.2,"predicate":"before","object":z.2,"sourceRoot":root,"unobservedBytesBetween":z.0-a.1,"basis":"exact-source-byte-order"}));}
        else{edges.push(json!({"subject":a.2,"predicate":"overlaps","object":z.2,"sourceRoot":root,"basis":"exact-source-byte-range"}));}
    }
    // Independently observed overlapping windows can agree on the very
    // same original literal occurrence and learned role. Unlike a repeat at
    // another location, these links share byte evidence exactly.
    let shared_occurrences=occurrence_index.into_iter().filter_map(|((path,digest,a,z),windows)|{
        if windows.len()<2{return None}
        Some(json!({"path":path,"valueDigest":digest,"originalByteSpan":[a,z],"windows":windows,
            "basis":"same-exact-original-literal-and-acquired-role","semanticEntailmentEstablished":false}))
    }).collect::<Vec<_>>();
    let continuity=role_values.into_iter().filter_map(|(path,values)|{
        let occurrence_count=values.values().map(Vec::len).sum::<usize>();
        if occurrence_count<2{return None}
        let multiple=values.len()>1;
        Some(json!({"path":path,"state":if multiple{"multiple-scoped-role-values"}else{"repeated-exact-role-value"},
            "valueOccurrences":values,"sameEntityEstablished":false,"contradictionEstablished":false}))
    }).collect::<Vec<_>>();
    let (observed,unobserved)=interval_coverage(source_ranges,source.len());let(complete,incomplete)=interval_coverage(complete_ranges,source.len());
    let incidence=if cross_original{Some(joint_incidence(&relation_index,b,c)?)}else{None};
    let mut result=json!({"literalEvidence":literals,"sourceBytes":source.len(),"localAcquiredRoleGraphs":local,"relations":edges,"roleContinuity":continuity,"sharedExactOccurrences":shared_occurrences,
        "jointRoleAbstractions":relational_context(relation_index,root,b,c)?,
        "coverage":{"observedBytes":observed,"completeFrontierBytes":complete,"unobservedByteRanges":unobserved,"incompleteFrontierByteRanges":incomplete},
        "allSourceBytesObserved":observed==source.len(),"semanticEntailmentEstablished":false,"crossWindowSemanticContinuityUnverified":true});
    if let Some(incidence)=incidence{result["jointSourceIncidence"]=incidence;}
    Ok(Some(result))
}
/// Augment the exact source rows once. Each fragment sees its own graph
/// alongside the original evidence; no global duplicate source catalog,
/// canonical field, answer key or source mutation is introduced.
#[path="native_creator_role_analogies.rs"]pub(crate) mod role_analogies;
#[path="native_creator_acoustic_relations.rs"]pub(crate) mod acoustic_relations;
pub(crate) fn structure_acoustic_relations(context:Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    acoustic_relations::augment(context,tokenizer,trained,b,c)
}
/// Explicit operation wrapper for future signed Creator derivatives. The
/// incumbent profile-specific semantics are constructed first; actual
/// independent structural analogies are an additional optional context.
pub(crate) fn structure_analogical(context:Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    role_analogies::augment(context,Some((tokenizer,trained)),b,c)
}
pub(crate) fn structure(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    structure_policy(context,false,b,c)
}
pub(crate) fn structure_cross_original(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    structure_policy(context,true,b,c)
}
pub(crate) fn structure_multimodal(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut context=structure_policy(context,true,b,c)?;
    if let Some(task)=context.get_mut("task").and_then(Value::as_object_mut){
        task.remove("multimodalSpatialHypotheses");
        if let Some(rows)=task.get("evidence").and_then(Value::as_array){
            let graph=multimodal_graph(rows,false,None,b,c)?;
            task.insert("multimodalSpatialHypotheses".into(),graph);
        }
    }
    Ok(context)
}
/// A Character reference group is an exact acquired whole-original
/// observation, not an identity assertion. Choose the held-out original
/// deterministically by source identity before inspecting its semantics. The
/// fit side and withheld side have no shared custody/evidence groups.
pub(crate) fn character_reference_synthesis(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];
    if goals["referenceConstruction"]!=true||!goals["selectedIdentity"].is_string()||
        context["task"]["objective"]["identity"]!=goals["selectedIdentity"]{return Ok(None)}
    let Some(roots)=goals["referenceRoots"].as_array()else{return Ok(None)};
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(None)};
    let mut allowed=BTreeSet::new();
    for root in roots{
        b.charge(1,c)?;let Some(root)=root.as_str().filter(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')))else{return Ok(None)};
        if !allowed.insert(root){return Ok(None)}
    }
    let mut reference=BTreeMap::new();
    for(row_i,row)in rows.iter().enumerate(){
        b.charge(1,c)?;
        let Some(root)=row["root"].as_str().filter(|r|allowed.contains(r))else{continue};
        if row["sha256"]!=root||!row["mime"].as_str().is_some_and(|s|s.starts_with("image/")){continue}
        let native=&row["native"];let custody=&native["referenceCustody"];
        if custody["schema"]!="asterion.creator-reference-custody/1"||custody["sha256"]!=root||
            custody["size"]!=row["bytes"]||custody["mime"]!=row["mime"]||row["bytes"].as_u64().unwrap_or(0)==0{continue}
        let Some(groups)=row["groups"].as_array()else{continue};
        let groups=groups.iter().map(Value::as_str).collect::<Option<BTreeSet<_>>>();
        let Some(groups)=groups.filter(|g|!g.is_empty()&&g.contains(root))else{continue};
        let Some(report)=accepted_report(native,root,"image")else{continue};
        if report["producerRevision"]!=row["provenance"]["receipt"]["revision"]||
            report["producerRevision"].as_str().is_none_or(str::is_empty){continue}
        if reference.insert(root,(row_i,groups,report,native)).is_some(){return Ok(None)}
    }
    let Some((&heldout,(_,heldout_groups,heldout_report,heldout_native)))=reference.last_key_value()else{return Ok(None)};
    if reference.len()<2{return Ok(None)}
    // Select a deterministic set of disjoint originals. Sharing sources or
    // acquisition-group aliases does not multiply the effective fit support.
    let mut used=heldout_groups.clone();let mut fit=Vec::new();
    for (&root,(i,groups,report,native)) in &reference{
        b.charge(groups.len()as u64+1,c)?;
        if root==heldout||!used.is_disjoint(groups){continue}
        used.extend(groups.iter().copied());fit.push((root,*i,*report,*native));
    }
    if fit.is_empty(){return Ok(None)}
    let whole=|report:&Value,native:&Value,b:&mut Budget,c:&AtomicBool|->Result<Option<(usize,BTreeMap<String,Value>)>>{
        let mut selected=None;
        for(i,row)in report["windows"].as_array().into_iter().flatten().enumerate(){
            b.charge(1,c)?;let scope=&row["scope"];
            let Some(rect)=rect(&scope["encodedRasterRect"])else{continue};
            if !scope["parentRegionId"].is_null()||rect[0]!=0||rect[1]!=0||scope["sourceWidth"]!=rect[2]||scope["sourceHeight"]!=rect[3]||
                rect[2]==0||rect[3]==0||native["observations"].as_array().is_none_or(|a|!a.iter().any(|o|o["width"]==rect[2]&&o["height"]==rect[3]))||row["operation"]!="interpret/image"||
                row["inputSha256"].as_str().is_none_or(|s|s.len()!=64)||row["outputSha256"].as_str().is_none_or(|s|s.len()!=64){continue}
            if selected.is_some(){return Ok(None)}
            let values=agreement(row,b,c)?;if values.is_empty(){return Ok(None)}selected=Some((i,values));
        }Ok(selected)
    };
    let mut observed_fit=Vec::new();
    for (root,index,report,native) in fit{
        if let Some((window,fields))=whole(report,native,b,c)?{observed_fit.push((root,index,window,fields));}
    }
    let Some((heldout_window,heldout_fields))=whole(heldout_report,heldout_native,b,c)?else{return Ok(Some(json!({
        "schema":"asterion.creator-character-reference-synthesis/1","state":"heldout-observation-unavailable","withheldOriginal":heldout,
        "sameIdentityEstablished":false,"independentLearnedConstructionVerified":false})))};
    if observed_fit.is_empty(){return Ok(None)}
    let mut role_index=BTreeMap::<String,BTreeMap<String,(Value,Vec<Value>)>>::new();
    for (root,index,window,fields) in &observed_fit{
        for (role,value) in fields{
            b.charge(1,c)?;
            let digest=crate::operative::digest_metered("creator-character-observed-role/1",value,&mut|n|b.charge(n,c))?;
            let proof=json!({"sourceRoot":root,"evidencePointer":format!("/task/evidence/{index}/native/learnedInterpretation/windows/{window}/alternatives"),"role":role});
            let extent=crate::native_program::value_bytes(&proof,b.max_bytes,0)?;
            b.reserve(extent.checked_add(role.len()as u64+512).ok_or("E_LIMIT: character role support")?)?;
            let entry=role_index.entry(role.clone()).or_default().entry(digest).or_insert_with(||(value.clone(),Vec::new()));entry.1.push(proof);
        }
    }
    let mut roles=Vec::new();let mut fit_variations=Vec::new();let(mut comparable,mut consistent,mut differing)=(0,0,0);
    for(role,alternatives)in role_index{
        b.charge(1,c)?;
        // The fit side is selected before viewing the held-out values.
        // Disagreement is informative variation, never an identity failure.
        if alternatives.len()!=1{
            let row=json!({"role":role,"fitAlternatives":alternatives.into_values().map(|(value,support)|json!({"value":value,"sourceSupport":support})).collect::<Vec<_>>(),
                "holdoutValue":heldout_fields.get(&role),"identityInvariantEstablished":false});
            let extent=crate::native_program::value_bytes(&row,b.max_bytes,0)?;
            b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Character fit variation")?)?;fit_variations.push(row);continue
        }
        let (_, (prediction,support))=alternatives.into_iter().next().unwrap();
        let held=heldout_fields.get(&role);
        let state=if let Some(value)=held{comparable+=1;if value==&prediction{consistent+=1;"agrees"}else{differing+=1;"differs"}}else{"unobserved"};
        let row=json!({"role":role,"fitPrediction":prediction,"fitSupport":support,"fitSupportCount":support.len(),
            "holdoutValue":held,"holdoutWindow":heldout_window,"state":state,"identityInvariantEstablished":false});
        let extent=crate::native_program::value_bytes(&row,b.max_bytes,0)?;b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Character heldout evidence")?)?;
        roles.push(row);
    }
    let origin=goals["referenceSelectionOrigin"].as_str().filter(|v|matches!(*v,
        "autonomous-signed-public-roster"|"autonomous-library-observation"|"autonomous-original-project"|"autonomous-unresolved-library-cohort"|"authored-methodology-derivative"));
    Ok(Some(json!({"schema":"asterion.creator-character-reference-synthesis/1","state":"conditional-acquired-role-holdout",
        "selectedIdentity":goals["selectedIdentity"],"selectionOrigin":origin.unwrap_or("owner-selected-reference"),
        "ownerSelectedIdentity":if origin.is_some(){Value::Null}else{goals["selectedIdentity"].clone()},"withheldOriginal":heldout,
        "fitOriginals":observed_fit.iter().map(|(root,_,_,_)|*root).collect::<Vec<_>>(),
        "roles":roles,"fitVariations":fit_variations,"comparableRoles":comparable,"agreementCount":consistent,"differenceCount":differing,
        "holdoutSelection":"lexicographically-last-original-root-before-role-inspection",
        "fitPredictionsExcludeHoldout":true,"sameIdentityEstablished":false,"canonicalTruth":false,
        "independentLearnedConstructionVerified":false})))
}
pub(crate) fn structure_character(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_multimodal(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("characterReferenceSynthesis");}
    let actual=b.with_live_scope(|b|character_reference_synthesis(&result,b,c));
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.creator-character-reference-synthesis/1","state":"resource-pending","sameIdentityEstablished":false,"independentLearnedConstructionVerified":false})),
        Err(error)=>return Err(error),
    };
    if let Some(report)=report{
        let size=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(size.checked_add(256).ok_or("E_LIMIT: retained Character synthesis")?).is_ok(){result["task"]["characterReferenceSynthesis"]=report;}
    }
    Ok(result)
}
#[path="native_creator_character_regions.rs"]mod character_regions;
pub(crate) fn structure_character_regions(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    structure_character_regions_policy(context,false,b,c)
}
pub(crate) fn character_region_set_reference(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    character_regions::summarize_keyed(context,b,c)
}
pub(crate) fn structure_character_region_sets(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    structure_character_regions_policy(context,true,b,c)
}
fn structure_character_regions_policy(context:Value,keyed:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_character(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("characterLocalAppearance");}
    let actual=b.with_live_scope(|b|if keyed{character_regions::summarize_keyed(&result,b,c)}else{character_regions::summarize(&result,b,c)});
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":if keyed{"asterion.creator-character-local-appearance/2"}else{"asterion.creator-character-local-appearance/1"},"state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error)
    };
    if let Some(report)=report{
        let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained Character local appearance")?).is_ok(){result["task"]["characterLocalAppearance"]=report;}
    }Ok(result)
}
pub(crate) fn structure_artist(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_multimodal(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("artistPulseEvidence");}
    let actual=b.with_live_scope(|b|crate::native_program::creator_artist_rhythm::summarize(&result,b,c));
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.creator-artist-acquired-temporal-synthesis/1","state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error),
    };
    if let Some(report)=report{
        let size=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(size.checked_add(256).ok_or("E_LIMIT: retained Artist temporal evidence")?).is_ok(){result["task"]["artistPulseEvidence"]=report;}
    }Ok(result)
}
#[path="native_creator_artist_dynamics.rs"]mod artist_dynamics;
pub(crate) fn structure_artist_dynamics(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_artist(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("artistDynamicsSynthesis");}
    let actual=b.with_live_scope(|b|artist_dynamics::summarize(&result,b,c));
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.creator-artist-dynamics-synthesis/1","state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error)
    };
    if let Some(report)=report{
        let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained Artist dynamics synthesis")?).is_ok(){result["task"]["artistDynamicsSynthesis"]=report;}
    }Ok(result)
}
#[path="native_creator_artist_semantics.rs"]mod artist_semantics;
pub(crate) fn structure_artist_descriptions(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_artist_dynamics(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("artistAcquiredDescriptions");}
    match b.with_live_scope(|b|artist_semantics::summarize(&result,b,c)){
        Ok(Some(report))=>{
            let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
            if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained Artist descriptions")?).is_ok(){result["task"]["artistAcquiredDescriptions"]=report;}
        },Ok(None)=>{},
        Err(e) if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>{},
        Err(e)=>return Err(e)
    }Ok(result)
}
#[path="native_creator_style_sources.rs"]mod style_sources;
pub(crate) fn structure_style(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_multimodal(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("styleReferenceSynthesis");}
    let actual=b.with_live_scope(|b|style_sources::summarize(&result,b,c));
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.creator-style-reference-synthesis/1","state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error),
    };
    if let Some(report)=report{
        let size=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(size.checked_add(256).ok_or("E_LIMIT: retained style reference synthesis")?).is_ok(){
            result["task"]["styleReferenceSynthesis"]=report;
        }
    }Ok(result)
}
pub(crate) fn structure_style_disjoint(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_multimodal(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("styleReferenceSynthesis");}
    let actual=b.with_live_scope(|b|style_sources::summarize_disjoint(&result,b,c));
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.creator-style-reference-synthesis/2","state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error)
    };
    if let Some(report)=report{
        let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained Artist style synthesis")?).is_ok(){result["task"]["styleReferenceSynthesis"]=report;}
    }Ok(result)
}
#[path="native_creator_style_structure.rs"]mod style_structure;
pub(crate) fn structure_style_directional(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_style_disjoint(context,b,c)?;
    if result["task"]["styleReferenceSynthesis"]["schema"]!="asterion.creator-style-reference-synthesis/2"{return Ok(result)}
    let computed=b.with_live_scope(|b|->Result<Value>{
        let old=&result["task"]["styleReferenceSynthesis"];
        let n=crate::native_program::value_bytes(old,b.max_bytes,0)?;
        b.reserve(n.checked_add(256).ok_or("E_LIMIT: style reference report clone")?)?;
        let mut report=old.clone();
        style_structure::extend(&result,&mut report,b,c)?;
        Ok(report)
    });
    match computed{
        Ok(report) if report["schema"]=="asterion.creator-style-reference-synthesis/3"=>{
            let size=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
            if b.reserve(size.checked_add(256).ok_or("E_LIMIT: directional style report")?).is_ok(){result["task"]["styleReferenceSynthesis"]=report;}
        },Ok(_)=>{},
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>{},
        Err(error)=>return Err(error)
    }Ok(result)
}
#[path="native_creator_theme_layout.rs"]mod theme_layout;
pub(crate) fn acquire_theme_layout(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<(String,String,String),Value>>{
    theme_layout::source_laws(context,b,c)
}
pub(crate) fn enact_theme_layout(candidate:&mut Value,laws:&BTreeMap<(String,String,String),Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    theme_layout::enact(candidate,laws,b,c)
}
pub(crate) fn apply_theme_layout(native:Value,layout:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    theme_layout::apply(native,layout,b,c)
}
#[path="native_creator_style_regional.rs"]mod style_regional;
pub(crate) fn structure_style_regional(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_style_directional(context,b,c)?;
    let computed=b.with_live_scope(|b|->Result<Value>{
        let old=&result["task"]["styleReferenceSynthesis"];
        let size=crate::native_program::value_bytes(old,b.max_bytes,0)?;
        b.reserve(size.checked_add(256).ok_or("E_LIMIT: Style regional report clone")?)?;
        let mut report=old.clone();style_regional::extend(&result,&mut report,b,c)?;Ok(report)
    });
    match computed{
        Ok(report)if report["schema"]=="asterion.creator-style-reference-synthesis/4"=>{
            let size=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
            if b.reserve(size.checked_add(256).ok_or("E_LIMIT: Style regional source report")?).is_ok(){result["task"]["styleReferenceSynthesis"]=report;}
        },Ok(_)=>{},Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>{},
        Err(e)=>return Err(e)
    }Ok(result)
}
#[path="native_creator_motion_clock.rs"]mod motion_clock;
#[path="native_creator_motion_construct.rs"]mod motion_construct;
pub(crate) fn enact_authored_motion(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    motion_construct::enact(candidate,context,b,c)
}
pub(crate) fn enact_composed_motion(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    motion_construct::enact_composed(candidate,context,b,c)
}
pub(crate) fn sample_authored_motion(drivers:&Value,times:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    motion_construct::sample(drivers,times,b,c)
}

pub(crate) fn structure_motion(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_multimodal(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("motionClockSynthesis");}
    let actual=b.with_live_scope(|b|motion_clock::summarize(&result,b,c));
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.creator-motion-clock-synthesis/1","state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error)
    };
    if let Some(report)=report{
        let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained motion clock synthesis")?).is_ok(){result["task"]["motionClockSynthesis"]=report;}
    }
    Ok(result)
}
pub(crate) fn structure_motion_phase(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_motion(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("motionPhaseSynthesis");}
    let actual=b.with_live_scope(|b|motion_clock::phase_synthesis(&result,b,c));
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.creator-motion-phase-synthesis/1","state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error)
    };
    if let Some(report)=report{
        let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained Motion phase synthesis")?).is_ok(){result["task"]["motionPhaseSynthesis"]=report;}
    }Ok(result)
}
#[path="native_creator_method_source.rs"]mod method_source;
pub(crate) fn enact_method_procedure(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    method_source::enact(candidate,context,b,c)
}
pub(crate) fn enact_method_transfer(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    method_source::enact_transfer(candidate,context,b,c)
}

pub(crate) fn structure_method_source(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    structure_method_source_policy(context,false,false,b,c)
}
pub(crate) fn structure_method_branch(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    structure_method_source_policy(context,true,false,b,c)
}
pub(crate) fn structure_method_bound(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    structure_method_source_policy(context,true,true,b,c)
}
pub(crate) fn structure_method_transfer(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut out=structure_method_bound(context,b,c)?;
    // The acquired constructor receives the actual available operative
    // consumer contract, not an instruction to manufacture rules.
    let capability=json!({"consumer":"E07","authoredRuleSchema":"asterion.written-method-rules/7",
        "procedureTrace":{"from":"native","pathPrefix":"/writing/semantic/eventOrder/","pathTail":"exact acquired narrative scope (JSON pointer escaped)",
        "selection":"Only for explicitly authored chronology of named events; do not map generic creative steps or presentation order to event chronology.",
        "observation":"Same acquired parser, complete unanimous asserted before/after event relations; partial-order paths, no arbitrary ordering.",
        "unknownWhen":"Unobserved, ambiguous or conflicting event relations remain unknown."}});
    b.reserve(crate::native_program::value_bytes(&capability,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: exact Methodology consumer contract")?)?;
    out["task"]["availableMethodologyConsumerOperations"]=capability;
    Ok(out)
}
fn structure_method_source_policy(context:Value,branches:bool,bound:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=structure_multimodal(context,b,c)?;
    if let Some(task)=result.get_mut("task").and_then(Value::as_object_mut){task.remove("authoredProcedureSynthesis");}
    let actual=b.with_live_scope(|b|if bound{method_source::summarize_bound(&result,b,c)}else if branches{method_source::summarize_branching(&result,b,c)}else{method_source::summarize(&result,b,c)});
    let report=match actual{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":if bound{"asterion.creator-authored-procedure-synthesis/3"}else if branches{"asterion.creator-authored-procedure-synthesis/2"}else{"asterion.creator-authored-procedure-synthesis/1"},"state":"resource-pending","canonicalTruth":false})),
        Err(error)=>return Err(error)
    };
    if let Some(report)=report{
        let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained written procedure synthesis")?).is_ok(){result["task"]["authoredProcedureSynthesis"]=report;}
    }Ok(result)
}
pub(crate) fn structure_theme_elaboration(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut out=structure_physical(context,b,c)?;
    if out["task"]["objective"]["goals"]["referenceConstruction"]==true&&
        out["task"]["objective"]["goals"]["textualTheme"]==true{
        let contract=json!({"field":"relations","placement":"data.theme.versions/<version>/relations",
            "source":"actual multimodalSpatialHypotheses and exact original role windows",
            "roleRecord":{"subject":"exact acquired role","predicate":"left-of | right-of | above | below | inside | contains | larger-in-frame-than | smaller-in-frame-than","object":"exact acquired role"},
            "effect":"Conditional original-bound relative projection evidence can support center separation, containment and visual dominance. The achieved native scene must already support the source law. Never invent absent roles or treat a raster aperture as physical area."});
        b.reserve(crate::native_program::value_bytes(&contract,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: exact Theme source layout contract")?)?;
        out["task"]["availableAcquiredReferenceRelations"]=contract;
    }
    let draft=&out["task"]["objective"]["goals"]["themeCreation"];
    if draft["schema"]=="asterion.theme-creation-draft/1"&&draft["interpretationTask"]["objective"]=="distinct-coherent-inter-atom-relationships/2"{
        let contract=json!({"field":"learnedSceneEffects","placement":"on actual learned molecule relations",
            "schema":"asterion.theme-scene-effect/1",
            "roles":"from, to and optional at must address exact distinct named ports of that relation and uniquely bound frozen atoms",
            "operations":["left","above","separate-x","separate-y","inside-bounds","larger","touch","focus","light-ratio","align-x","align-y","mirror-x","mirror-y","interpolate-x","interpolate-y"],
            "parameters":{"minimum":"nonnegative exact compatible separation, area or focus","ratio":"actual authored-intent luminance interval [min,max]",
                "maximumOffset":"normalised positional tolerance","axisPosition":"normalised reflection centre","fraction":"normalised interpolation fraction",
                "touchAxis":"horizontal or vertical","strength":"normalised effect strength"},
            "sourceBinding":"Only actual frozen atom native sceneBinding roles; no invented object identities or bounds.",
            "authority":"Retain the exact source-owned sceneRealization, atoms, scores and heavy-group meaning. Additional explicit learned effects will be independently compiled and jointly solved with existing authored effects when used in Artwork."});
        b.reserve(crate::native_program::value_bytes(&contract,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: exact learned Theme effect contract")?)?;
        out["task"]["availableLearnedThemeSceneOperations"]=contract;
    }
    Ok(out)
}

pub(crate) fn structure_physical(context:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut context=structure_multimodal(context,b,c)?;
    if let Some(task)=context.get_mut("task").and_then(Value::as_object_mut){task.remove("physicalSceneAcquisition");}
    let acquired=b.with_live_scope(|b|crate::native_program::creator_physical::summarize(&context,b,c));
    let report=match acquired{
        Ok(report)=>report,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>
            Some(json!({"schema":"asterion.theme-source-spectral-acquisition/1","state":"resource-pending","independentlyAccepted":false,"canonicalTruth":false})),
        Err(error)=>return Err(error)
    };
    if let Some(report)=report{
        let n=crate::native_program::value_bytes(&report,b.max_bytes,0)?;
        b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained theme source spectral report")?)?;
        context["task"]["physicalSceneAcquisition"]=report;
    }
    Ok(context)
}
fn structure_policy(mut context:Value,cross_original:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if cross_original{if let Some(task)=context.get_mut("task").and_then(Value::as_object_mut){task.remove("crossOriginalRelationHypotheses");}}
    // The evaluator hands ownership of its context value to this operation.
    // Reuse it instead of cloning an entire long document/source roster.
    let Some(rows)=context.get_mut("task").and_then(|task|task.get_mut("evidence")).and_then(Value::as_array_mut)else{return Ok(context)};
    for row in rows.iter_mut(){
        b.charge(1,c)?;
        if let Some(fields)=row.get_mut("native").and_then(Value::as_object_mut){fields.remove("semanticRelations");}
        let Some(root)=row["root"].as_str().filter(|s|!s.is_empty())else{continue};
        let native=&row["native"];
        // No incoming unauthenticated relation-graph field is trusted.
        let mut evidence=json!({"schema":"asterion.creator-source-relations/1","sourceRoot":root,
            "independentlyAccepted":false,"canonicalTruth":false});
        if let Some(v)=image(native,root,b,c)?{evidence["spatial"]=v;}
        if let Some(v)=audio(native,root,true,b,c)?{evidence["acoustic"]=v;}
        if let Some(v)=text_policy(native,row,root,cross_original,b,c)?{evidence["textual"]=v;}
        if evidence.as_object().unwrap().len()>4{
            let bytes=crate::native_program::value_bytes(&evidence,b.max_bytes,0)?;
            b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: Creator source relation representation")?)?;
            row["native"]["semanticRelations"]=evidence;
        }
    }
    if cross_original{
        let graph=source_bridges(rows,b,c)?;
        context["task"]["crossOriginalRelationHypotheses"]=graph;
    }
    Ok(context)
}

#[cfg(test)]mod tests{
    use super::*;
    fn budget()->Budget{Budget::new(64*1024*1024,10_000_000)}
    #[test] fn character_reference_synthesis_keeps_distinct_originals_and_blind_fit_roles()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=budget();
        let source=|key:&str,costume:&str,held:bool|{
            let root=key.repeat(64);let value=json!({"equipment":"pendant","costume":costume,"brooch":if held{"gold"}else{"silver"}});
            json!({"root":root,"sha256":root,"mime":"image/png","bytes":42,"groups":[root],
                "provenance":{"receipt":{"revision":"signed-producer"}},
                "native":{"referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":root,"mime":"image/png","size":42},
                    "observations":[{"width":120,"height":80}],
                    "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"producerRevision":"signed-producer",
                        "modality":"image","independentlyAccepted":false,"windows":[{"complete":true,"operation":"interpret/image",
                            "inputSha256":"a".repeat(64),"outputSha256":"b".repeat(64),"scope":{"parentRegionId":null,"regionId":"whole","encodedRasterRect":[0,0,120,80],"sourceWidth":120,"sourceHeight":80},
                            "alternatives":[{"value":value,"searchComplete":true,"independentlyAccepted":false}]}]}}})
        };
        let(a,z,h)=(source("1","coat",false),source("2","jacket",false),source("3","cape",true));
        let context=json!({"task":{"objective":{"identity":"owner-ref","goals":{"referenceConstruction":true,"selectedIdentity":"owner-ref","referenceRoots":[a["root"],z["root"],h["root"]]}},
            "evidence":[a,z,h]}});
        let structured=structure_character(context.clone(),&mut b,&cancel)?;
        let witness=&structured["task"]["characterReferenceSynthesis"];
        assert_eq!(witness["fitOriginals"],json!(["1".repeat(64),"2".repeat(64)]));
        assert_eq!(witness["withheldOriginal"],"3".repeat(64));
        assert_eq!(witness["agreementCount"],1);assert_eq!(witness["differenceCount"],1);
        assert_eq!(witness["fitVariations"][0]["role"],"/costume");
        assert_eq!(witness["fitVariations"][0]["fitAlternatives"].as_array().unwrap().len(),2);
        assert_eq!(witness["sameIdentityEstablished"],false);
        assert_eq!(witness["ownerSelectedIdentity"],"owner-ref");
        let mut autonomous=context.clone();
        autonomous["task"]["objective"]["goals"]["referenceSelectionOrigin"]=json!("autonomous-signed-public-roster");
        let autonomous_witness=character_reference_synthesis(&autonomous,&mut b,&cancel)?.unwrap();
        assert_eq!(autonomous_witness["selectedIdentity"],"owner-ref");
        assert_eq!(autonomous_witness["selectionOrigin"],"autonomous-signed-public-roster");
        assert!(autonomous_witness["ownerSelectedIdentity"].is_null());
        assert_eq!(autonomous_witness["sameIdentityEstablished"],false);
        assert_eq!(structured["task"]["evidence"][0]["native"]["learnedInterpretation"],context["task"]["evidence"][0]["native"]["learnedInterpretation"]);
        let mut alias=context.clone();alias["task"]["evidence"][1]["groups"]=json!(["2".repeat(64),"3".repeat(64)]);
        let witness=character_reference_synthesis(&alias,&mut b,&cancel)?.unwrap();
        assert_eq!(witness["fitOriginals"],json!(["1".repeat(64)]));
        let mut failed=context.clone();failed["task"]["evidence"][2]["native"]["observations"][0]["width"]=json!(121);
        assert_eq!(character_reference_synthesis(&failed,&mut b,&cancel)?.unwrap()["state"],"heldout-observation-unavailable");
        Ok(())
    }
    #[test] fn unfamiliar_regions_contribute_typed_provisional_relations()->Result<()>{
        let cancel=AtomicBool::new(false);let root="new-source";
        let window=|id:&str,parent:Value,r:[u64;4],name:&str|json!({
            "complete":true,"scope":{"regionId":id,"parentRegionId":parent,"encodedRasterRect":r,"sourceWidth":90,"sourceHeight":50},
            "alternatives":[
                {"value":{"entity":name,"material":"wood"},"searchComplete":true,"independentlyAccepted":false},
                {"value":{"entity":name,"material":"metal"},"searchComplete":true,"independentlyAccepted":false}
            ]});
        let native=json!({"observations":[{"width":90,"height":50}],"learnedInterpretation":{
            "schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"image","independentlyAccepted":false,
            "windows":[window("r",Value::Null,[0,0,90,50],"scene"),window("r/0",json!("r"),[0,0,40,50],"novel-vessel"),
                window("r/1",json!("r"),[50,0,90,50],"unfamiliar-arch")]}});
        let context=json!({"task":{"evidence":[{"root":root,"native":native}]}});
        let out=structure(context,&mut budget(),&cancel)?;
        let graph=&out["task"]["evidence"][0]["native"]["semanticRelations"];
        assert_eq!(graph["canonicalTruth"],false);
        assert!(graph["spatial"]["relations"].as_array().unwrap().iter().any(|r|r["subject"]=="r/0"&&r["predicate"]=="left-of"&&r["object"]=="r/1"));
        let node=graph["spatial"]["regions"].as_array().unwrap().iter().find(|r|r["region"]=="r/0").unwrap();
        assert_eq!(node["hypotheses"],json!([{"path":"/entity","value":"novel-vessel","epistemic":"provisional-acquired-alternative-agreement"}]));
        assert_eq!(out["task"]["evidence"][0]["native"]["learnedInterpretation"],native["learnedInterpretation"]);
        Ok(())
    }
    #[test] fn full_recording_measurement_and_learned_window_alignment()->Result<()>{
        let cancel=AtomicBool::new(false);let root="own-audio";
        let native=json!({"observations":[{"schema":"asterion.creator-acoustic-observation/1","frames":100,"sampleRate":1000,"channels":2,
            "intervals":[{"frames":40,"rms":0.1,"peak":0.2,"meanAbsoluteDifference":0.03,"zeroCrossings":2},
                         {"frames":60,"rms":0.7,"peak":0.8,"meanAbsoluteDifference":0.2,"zeroCrossings":6}]}],
            "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"audio","independentlyAccepted":false,
                "windows":[{"complete":true,"scope":{"startFrame":30,"validFrames":40,"sampleRate":1000},
                    "alternatives":[{"value":{"quality":"growing"},"searchComplete":true,"independentlyAccepted":false}]}]}});
        let graph=audio(&native,root,true,&mut budget(),&cancel)?.unwrap();
        assert_eq!(graph["vocalIdentityEstablished"],false);
        assert_eq!(graph["learnedWindows"][0]["overlapsMeasuredIntervals"],json!(["a/0","a/1"]));
        assert!(graph["relations"].as_array().unwrap().iter().any(|r|r["metric"]=="rms"&&r["change"]=="rises"));
        let mut bad=native.clone();bad["observations"][0]["frames"]=json!(101);
        assert!(audio(&bad,root,true,&mut budget(),&cancel)?.is_none());
        Ok(())
    }
    #[test] fn literal_support_is_reverified_against_exact_unicode_original()->Result<()>{
        let cancel=AtomicBool::new(false);let raw="a雪 and 🌸";let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let native=json!({"observations":[{"selection":{"text":raw}}],"learnedInterpretation":{
            "schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
            "windows":[{"complete":true,"scope":{"startByte":1,"endByte":4},
                "alternatives":[{"value":{"entity":"雪","unsupported":"invented"},"searchComplete":true,"independentlyAccepted":false,
                    "literalSupport":[{"path":"/entity","startByte":0,"endByte":3},{"path":"/unsupported","startByte":0,"endByte":3}]}]}]}});
        let row=json!({"root":root,"sha256":root,"bytes":raw.len(),"native":native});
        let out=structure(json!({"task":{"evidence":[row]}}),&mut budget(),&cancel)?;
        let evidence=&out["task"]["evidence"][0]["native"]["semanticRelations"]["textual"]["literalEvidence"];
        assert_eq!(evidence.as_array().unwrap().len(),1);assert_eq!(evidence[0]["originalByteSpan"],json!([1,4]));
        assert_eq!(evidence[0]["semanticEntailmentEstablished"],false);
        Ok(())
    }
    #[test] fn unfamiliar_text_roles_retain_long_scope_order_and_uncertainty()->Result<()>{
        let c=AtomicBool::new(false);let raw="雪 is cold. 雪 later melts. Unseen end.";
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));let first="雪 is cold.";let second=" 雪 later melts.";
        let window=|a:usize,z:usize,location:usize,value:&str,complete:bool|json!({"complete":complete,"scope":{"startByte":a,"endByte":z},
            "alternatives":[{"value":{"entity":"雪","state":value},"searchComplete":complete,"independentlyAccepted":false,
            "literalSupport":[{"path":"/entity","startByte":location,"endByte":location+3}]}]});
        let native=json!({"observations":[{"selection":{"text":raw}}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1",
            "sourceSha256":root,"modality":"text","independentlyAccepted":false,"windows":[window(0,first.len(),0,"cold",true),
            window(first.len(),first.len()+second.len(),1,"melts",false),window(first.len()-1,first.len()+6,2,"melts",false)]}});
        let row=json!({"root":root,"sha256":root,"bytes":raw.len(),"native":native});
        let graph=text(&native,&row,&root,&mut budget(),&c)?.unwrap();
        assert_eq!(graph["coverage"]["observedBytes"],first.len()+second.len());
        assert_eq!(graph["coverage"]["completeFrontierBytes"],first.len());
        assert_eq!(graph["coverage"]["unobservedByteRanges"],json!([[first.len()+second.len(),raw.len()]]));
        assert!(graph["relations"].as_array().unwrap().iter().any(|r|r["predicate"]=="overlaps"));
        let shared=graph["sharedExactOccurrences"].as_array().unwrap().iter().find(|r|r["path"]=="/entity").unwrap();
        assert_eq!(shared["originalByteSpan"],json!([first.len()+1,first.len()+4]));assert_eq!(shared["semanticEntailmentEstablished"],false);
        let repeated=graph["roleContinuity"].as_array().unwrap().iter().find(|r|r["path"]=="/entity").unwrap();
        assert_eq!(repeated["state"],"repeated-exact-role-value");assert_eq!(repeated["sameEntityEstablished"],false);
        assert_eq!(graph["localAcquiredRoleGraphs"][1]["allAlternativesComplete"],false);
        assert_eq!(graph["literalEvidence"].as_array().unwrap().len(),1);
        Ok(())
    }
    #[test] fn joint_roles_survive_array_reordering_without_inventing_bindings()->Result<()>{
        let c=AtomicBool::new(false);let raw="雪; 岩; 火";let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let make=|values:Value,support:Value|json!({"value":{"events":values},"literalSupport":support,"searchComplete":true,"independentlyAccepted":false});
        let one=make(json!([{"entity":"雪","activity":"melts","direction":"down"},{"entity":"岩","activity":"rests","direction":"still"}]),json!([
            {"path":"/events/0/entity","startByte":0,"endByte":3},{"path":"/events/1/entity","startByte":5,"endByte":8}]));
        let two=make(json!([{"entity":"火","activity":"rises","direction":"up"},{"entity":"雪","activity":"settles","direction":"across"}]),json!([
            {"path":"/events/0/entity","startByte":10,"endByte":13},{"path":"/events/1/entity","startByte":0,"endByte":3}]));
        let native=json!({"observations":[{"selection":{"text":raw}}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
            "windows":[{"complete":true,"scope":{"startByte":0,"endByte":raw.len()},"alternatives":[one]},
                       {"complete":true,"scope":{"startByte":0,"endByte":raw.len()},"alternatives":[two]}]}});
        let row=json!({"root":root,"sha256":root,"bytes":raw.len(),"native":native});
        let graph=text(&native,&row,&root,&mut budget(),&c)?.unwrap();
        let abstractions=&graph["jointRoleAbstractions"];
        let bindings=abstractions["sharedOccurrenceBindings"].as_array().unwrap();assert_eq!(bindings.len(),1);
        assert_eq!(bindings[0]["role"],json!(["field:events","array-item"]));
        assert_eq!(bindings[0]["originalByteSpan"],json!([0,3]));
        assert_eq!(bindings[0]["varyingRoles"],json!(["activity","direction"]));
        let variants=bindings[0]["jointAlternatives"].as_array().unwrap();assert_eq!(variants.len(),2);
        assert!(variants.iter().all(|v|matches!((v["jointFields"]["activity"].as_str(),v["jointFields"]["direction"].as_str()),(Some("melts"),Some("down"))|(Some("settles"),Some("across")))));
        let templates=abstractions["recurringTypedRoleTemplates"].as_array().unwrap();assert_eq!(templates.len(),1);
        assert_eq!(templates[0]["independentOriginalAnchorSpans"],json!([[0,3],[5,8],[10,13]]));assert_eq!(templates[0]["universalRuleEstablished"],false);
        Ok(())
    }
    #[test] fn preexisting_unverified_graph_is_not_reused_as_observation()->Result<()>{
        let cancel=AtomicBool::new(false);
        let source=json!({"task":{"evidence":[{"root":"unfamiliar","native":{"semanticRelations":{"canonicalTruth":true},"observations":[]}}]}});
        let out=structure(source,&mut budget(),&cancel)?;
        assert!(out["task"]["evidence"][0]["native"].get("semanticRelations").is_none());
        let ordinary=json!({"captured":"legacy arbitrary context"});
        assert_eq!(structure(ordinary.clone(),&mut budget(),&cancel)?,ordinary);
        Ok(())
    }

    #[test] fn distinct_original_joint_roles_bridge_without_fabricated_causal_chain()->Result<()>{
        let cancel=AtomicBool::new(false);
        let source=|raw:&str,subject:&str,predicate:&str,object:&str,alternatives:bool| {
            let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
            let field=|key:&str,literal:&str|{let start=raw.find(literal).unwrap();json!({"path":format!("/relation/{key}"),"startByte":start,"endByte":start+literal.len()})};
            let make=|p:&str|json!({"value":{"relation":{"subject":subject,"predicate":p,"object":object}},
                "literalSupport":[field("subject",subject),field("object",object)],"searchComplete":true,"independentlyAccepted":false});
            let interpretations=if alternatives{vec![make(predicate),make("competes-with")]}else{vec![make(predicate)]};
            json!({"root":root,"sha256":root,"bytes":raw.len(),"native":{"observations":[{"selection":{"text":raw}}],
                "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
                    "windows":[{"complete":true,"scope":{"startByte":0,"endByte":raw.len()},"alternatives":interpretations}]}}})
        };
        let one=source("雪 feeds gate","雪","feeds","gate",true);
        let two=source("gate alters 🌸","gate","alters","🌸",false);
        // Same name without another separately anchored literal is not a
        // relational bridge. A repeated source root also cannot vote twice.
        let overlap=source("gate alone","gate","self","gate",false);
        let expected_one=one["root"].as_str().unwrap();
        let context=json!({"task":{"evidence":[one,two,overlap],"crossOriginalRelationHypotheses":{"forged":true}}});
        let previous=structure(context.clone(),&mut budget(),&cancel)?;
        assert!(previous["task"]["evidence"][0]["native"]["semanticRelations"]["textual"].get("jointSourceIncidence").is_none());
        let next=structure_cross_original(context.clone(),&mut budget(),&cancel)?;
        let graph=&next["task"]["crossOriginalRelationHypotheses"];
        assert!(graph.get("forged").is_none());
        let bridges=graph["bridgeGroups"].as_array().unwrap();assert_eq!(bridges.len(),1);
        assert_eq!(bridges[0]["literal"],"gate");assert_eq!(bridges[0]["transitiveCausationEstablished"],false);
        let groups=bridges[0]["originals"].as_object().unwrap();assert_eq!(groups.len(),2);
        let competing=groups[expected_one].as_array().unwrap();assert_eq!(competing.len(),2);
        assert!(competing.iter().all(|v|v["jointFields"]["subject"]=="雪"&&v["anchorField"]=="object"));
        assert_ne!(competing[0]["jointFields"]["predicate"],competing[1]["jointFields"]["predicate"]);
        assert_eq!(next["task"]["evidence"][2]["native"]["semanticRelations"]["textual"]["jointSourceIncidence"],json!([]));
        let mut duplicate=context.clone();
        let copied=duplicate["task"]["evidence"][0].clone();duplicate["task"]["evidence"].as_array_mut().unwrap().push(copied);
        assert_eq!(structure_cross_original(duplicate,&mut budget(),&cancel)?["task"]["crossOriginalRelationHypotheses"]["bridgeGroups"],json!([]));
        Ok(())
    }

}
