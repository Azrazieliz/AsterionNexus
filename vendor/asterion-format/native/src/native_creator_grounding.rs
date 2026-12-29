//! Independently measured source-local spatial relationships. Learned labels
//! only associate a candidate entity with a measured region; the relation is
//! recomputed from actual encoded-raster coordinates, never a learned answer.
use crate::{owned_inference::Budget,owned_decode::creator_tree,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="native_creator_methodology.rs"]mod methodology;

#[derive(Clone,Debug)]
struct Region { source:String,id:String,path:String,rect:[u64;4],labels:BTreeSet<String> }
fn strings(v:&Value,out:&mut BTreeSet<String>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(1,c)?;
    match v{
        Value::String(s)=>{b.reserve(s.len() as u64+64)?;out.insert(s.clone());},
        Value::Object(m)=>for v in m.values(){strings(v,out,b,c)?;},
        Value::Array(a)=>for v in a{strings(v,out,b,c)?;},
        _=>{}
    }Ok(())
}
fn regions(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Region>>{
    let mut result=Vec::new();
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(result)};
    for(row_i,row)in rows.iter().enumerate(){
        let Some(source)=row["root"].as_str()else{continue};
        let native=&row["native"];let learned=&native["learnedInterpretation"];
        if learned["schema"]!="nexus.creator-acquired-observation/1"||learned["sourceSha256"]!=source||
            learned["modality"]!="image"||learned["independentlyAccepted"]!=false{continue}
        let Some(windows)=learned["windows"].as_array()else{continue};
        let mut ids=BTreeSet::new();let mut duplicates=BTreeSet::new();
        for(i,window)in windows.iter().enumerate(){
            b.charge(1,c)?;
            let s=&window["scope"];let Some(id)=s["regionId"].as_str()else{continue};
            let Some(rect)=s["encodedRasterRect"].as_array().filter(|a|a.len()==4)else{continue};
            let Some(r)=rect.iter().map(Value::as_u64).collect::<Option<Vec<_>>>()else{continue};
            let(Some(w),Some(h))=(s["sourceWidth"].as_u64(),s["sourceHeight"].as_u64())else{continue};
            if r[0]>=r[2]||r[1]>=r[3]||r[2]>w||r[3]>h{continue}
            if !ids.insert(id){duplicates.insert(id);continue}
            // Source coordinates must agree with the independent original
            // raster extent, not the acquired label or a decoder guess.
            let extent=native["observations"].as_array().and_then(|a|a.iter().find(|x|x["width"]==w&&x["height"]==h));
            if extent.is_none(){continue}
            let mut labels:BTreeSet<String>=BTreeSet::new();
            if window["complete"]==true{
                if let Some(alts)=window["alternatives"].as_array().filter(|a|!a.is_empty()){
                    let mut first=true;
                    for alt in alts{
                        let mut observed=BTreeSet::new();
                        if alt["searchComplete"]==true&&alt["independentlyAccepted"]==false{strings(&alt["value"],&mut observed,b,c)?;}
                        if first{labels=observed;first=false;}else{labels.retain(|v|observed.contains(v));}
                    }
                }
            }
            // Even an ambiguous interpretation has independently measured
            // coordinates, but no semantic label association.
            let path=format!("/task/evidence/{row_i}/native/learnedInterpretation/windows/{i}/scope/encodedRasterRect");
            b.reserve(source.len()as u64+id.len()as u64+path.len()as u64+192)?;
            result.push(Region{source:source.into(),id:id.into(),path,rect:[r[0],r[1],r[2],r[3]],labels});
        }
        result.retain(|r|r.source!=source||!duplicates.contains(r.id.as_str()));
    }Ok(result)
}
fn contains(a:[u64;4],z:[u64;4])->bool{a[0]<=z[0]&&a[1]<=z[1]&&a[2]>=z[2]&&a[3]>=z[3]}
fn disjoint(a:[u64;4],z:[u64;4])->bool{a[2]<=z[0]||z[2]<=a[0]||a[3]<=z[1]||z[3]<=a[1]}
fn spatial(p:&str,a:[u64;4],z:[u64;4])->Option<bool>{
    // Only interval-provable relations, never object centers, guessed
    // depth, equality of overlapping labels or speculative causal relations.
    match p{
        "left-of"=>if a[2]<=z[0]{Some(true)}else if z[2]<=a[0]{Some(false)}else{None},
        "right-of"=>if z[2]<=a[0]{Some(true)}else if a[2]<=z[0]{Some(false)}else{None},
        "above"=>if a[3]<=z[1]{Some(true)}else if z[3]<=a[1]{Some(false)}else{None},
        "below"=>if z[3]<=a[1]{Some(true)}else if a[3]<=z[1]{Some(false)}else{None},
        "inside"=>if contains(z,a){Some(true)}else if disjoint(a,z){Some(false)}else{None},
        "contains"=>if contains(a,z){Some(true)}else if disjoint(a,z){Some(false)}else{None},
        "disjoint"=>if disjoint(a,z){Some(true)}else{None},
        _=>None
    }
}
#[derive(Clone,Debug)]
struct Claim{path:String,left:String,predicate:String,right:String,source:Option<String>,metric:Option<String>}
fn claim(v:&Value,path:&str)->Option<Claim>{
    let p=v.get("predicate").or_else(||v.get("relationship")).or_else(||v.get("relation"))?.as_str()?;
    let metric=v.get("metric").and_then(Value::as_str);
    let numeric=matches!(p,"greater-than"|"less-than"|"equal")&&metric.is_some_and(|m|matches!(m,"rms"|"peak"|"meanAbsoluteDifference"|"zeroCrossings"));
    let text_order=matches!(p,"before"|"after"|"overlaps")&&v.get("sourceRoot").and_then(Value::as_str).is_some();
    if !numeric&&!text_order&&!matches!(p,"left-of"|"right-of"|"above"|"below"|"inside"|"contains"|"disjoint"){return None}
    let pair=if let Some(roles)=v["roles"].as_array().filter(|a|a.len()==2){(roles[0].as_str()?,roles[1].as_str()?)}else{
        (v.get("subject").or_else(||v.get("from")).or_else(||v.get("source"))?.as_str()?,
         v.get("object").or_else(||v.get("to")).or_else(||v.get("target"))?.as_str()?)};
    if pair.0==pair.1||text_order&&(!pair.0.starts_with("w/")||!pair.1.starts_with("w/")){return None}
    Some(Claim{path:path.into(),left:pair.0.into(),right:pair.1.into(),predicate:p.into(),
        source:v.get("sourceRoot").and_then(Value::as_str).map(str::to_owned),metric:if numeric{metric.map(str::to_owned)}else{None}})
}
fn scan(v:&Value,path:&str,out:&mut Vec<Claim>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(path.len()as u64+1,c)?;
    if let Some(found)=claim(v,path){b.reserve((found.path.len()+found.left.len()+found.right.len()+found.predicate.len())as u64+128)?;out.push(found);}
    match v{
        Value::Object(m)=>for(k,v)in m{scan(v,&format!("{path}/{}",k.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
        Value::Array(a)=>for(i,v)in a.iter().enumerate(){scan(v,&format!("{path}/{i}"),out,b,c)?;},
        _=>{}
    }Ok(())
}
/// A label that appears in multiple incomparable locations is ambiguous.
/// Parent/child repeats narrow to a measured descendant only while nested.
fn locate<'a>(regions:&'a[Region],source:&str,label:&str)->Option<(&'a Region,bool)>{
    let exact:Vec<_>=regions.iter().filter(|r|r.source==source&&r.id==label).collect();
    if exact.len()==1{return Some((exact[0],true))}
    if !exact.is_empty(){return None}
    let matching:Vec<_>=regions.iter().filter(|r|r.source==source&&r.labels.contains(label)).collect();
    let narrow=matching.iter().min_by_key(|r|(r.rect[2]-r.rect[0])as u128*(r.rect[3]-r.rect[1])as u128)?;
    if matching.iter().all(|other|contains(other.rect,narrow.rect)){Some((narrow,false))}else{None}
}
fn acoustic(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,Value>>{
    let mut result=BTreeMap::new();let mut duplicate=BTreeSet::new();
    if let Some(rows)=context["task"]["evidence"].as_array(){
        for row in rows{
            b.charge(1,c)?;
            let Some(root)=row["root"].as_str()else{continue};
            if let Some(graph)=crate::native_program::creator_semantics::audio(&row["native"],root,false,b,c)?{
                if result.insert(root.to_owned(),graph["measuredIntervals"].clone()).is_some(){duplicate.insert(root.to_owned());}
            }
        }
    }
    result.retain(|root,_|!duplicate.contains(root));Ok(result)
}
fn compare_acoustic(claim:&Claim,source:&str,rows:&Value)->Option<Value>{
    let metric=claim.metric.as_deref()?;
    let rows=rows.as_array()?;
    let a=rows.iter().find(|r|r["interval"]==claim.left)?;
    let z=rows.iter().find(|r|r["interval"]==claim.right)?;
    let av=a.get(metric)?;let zv=z.get(metric)?;
    // Frame counts are not converted to rounded floating values before
    // comparison; actual measured f64 acoustic statistics remain f64.
    let order=if metric=="zeroCrossings"{av.as_u64()?.cmp(&zv.as_u64()?)}
        else{av.as_f64()?.partial_cmp(&zv.as_f64()?)?};
    let matched=match claim.predicate.as_str(){"greater-than"=>order.is_gt(),"less-than"=>order.is_lt(),"equal"=>order.is_eq(),_=>return None};
    Some(json!({"source":source,"leftInterval":claim.left,"rightInterval":claim.right,"metric":metric,
        "leftValue":av,"rightValue":zv,"leftEvidencePointer":a["evidencePointer"],
        "rightEvidencePointer":z["evidencePointer"],"relationMatches":matched,"association":"exact-acoustic-interval-reference"}))
}
// Exact text relation witnesses. Unlike acquired semantic hypotheses,
// source byte intervals and literal equality are independently verifiable.
// A textual temporal relation refers to presentation/source order only;
// it cannot establish ordering of events in the story or real world.
fn text_sources<'a>(context:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,(&'a str,&'a Value)>>{
    use sha2::{Digest,Sha256};
    let mut result=BTreeMap::new();let mut duplicates=BTreeSet::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let Some(root)=row["root"].as_str()else{continue};
        let native=&row["native"];let report=&native["learnedInterpretation"];
        if report["schema"]!="nexus.creator-acquired-observation/1"||report["sourceSha256"]!=root||report["modality"]!="text"||report["independentlyAccepted"]!=false{continue}
        let mut originals=native["observations"].as_array().into_iter().flatten().filter_map(|v|v["selection"]["text"].as_str());
        let Some(raw)=originals.next()else{continue};
        b.charge(raw.len()as u64/8+1,c)?;
        if originals.next().is_some()||row["sha256"]!=root||row["bytes"].as_u64()!=Some(raw.len()as u64)||format!("{:x}",Sha256::digest(raw.as_bytes()))!=root{continue}
        if result.insert(root,(raw,report)).is_some(){duplicates.insert(root);}
    }result.retain(|root,_|!duplicates.contains(root));Ok(result)
}
fn window_span(raw:&str,report:&Value,id:&str)->Option<(usize,usize)>{
    let i=id.strip_prefix("w/")?.parse::<usize>().ok()?;
    if format!("w/{i}")!=id{return None}
    let scope=&report["windows"].as_array()?.get(i)?["scope"];
    let a=usize::try_from(scope["startByte"].as_u64()?).ok()?;let z=usize::try_from(scope["endByte"].as_u64()?).ok()?;
    raw.get(a..z).filter(|v|!v.is_empty())?;Some((a,z))
}
fn text_relation(claim:&Claim,source:&str,raw:&str,report:&Value)->Option<Value>{
    let a=window_span(raw,report,&claim.left)?;let z=window_span(raw,report,&claim.right)?;
    let matches=match claim.predicate.as_str(){"before"=>a.1<=z.0,"after"=>z.1<=a.0,"overlaps"=>a.0<z.1&&z.0<a.1,_=>return None};
    Some(json!({"source":source,"leftByteSpan":[a.0,a.1],"rightByteSpan":[z.0,z.1],"relationMatches":matches,
        "association":"exact-text-source-window-reference","basis":"original-presentation-order-not-event-order"}))
}
/// A partially useful ordinary construction can teach the actual relation
/// operation even when its complete Knowledge file fails. Only an explicitly
/// source-bound presentation/geometry predicate is corrected, not a guessed
/// identity, literary event, semantic label, material or causal assertion.
/// The target is independently recomputed from the original source scope.
pub(crate) fn partial_relation_targets(tree:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(Value,BTreeSet<String>)>>{
    let n=crate::native_program::value_bytes(tree,b.max_bytes,0)?;
    b.reserve(n.checked_mul(4).ok_or("E_LIMIT: partial source construction tree")?)?;
    let mut actual=creator_tree::materialize_proposal(tree)?;
    let mut claims=Vec::new();
    scan(&actual["data"],"/data",&mut claims,b,c)?;
    scan(&actual["relations"],"/relations",&mut claims,b,c)?;
    let texts=text_sources(context,b,c)?;
    let observed_regions=regions(context,b,c)?;
    // Bind only unique observed original source identities with actual
    // retained source rights. A conflicting duplicate is not an observation.
    let mut roots=BTreeMap::<&str,usize>::new();
    let mut admitted=BTreeSet::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        if let Some(root)=row["root"].as_str(){
            *roots.entry(root).or_default()+=1;
            if root.len()==64&&root.bytes().all(|v|v.is_ascii_hexdigit())&&row["sha256"]==root&&
                row["rightsReceipt"].as_str().is_some_and(|s|!s.is_empty()){
                admitted.insert(root);
            }
        }
    }
    let mut paths=BTreeSet::new();
    for item in claims{
        b.charge(1,c)?;
        let Some(root)=item.source.as_deref().filter(|s|roots.get(s)==Some(&1)&&admitted.contains(s))else{continue};
        let Some(record)=actual.pointer(&item.path).and_then(Value::as_object)else{continue};
        // Ambiguous parallel predicate fields cannot be safely repaired.
        let keys=["predicate","relationship","relation"].into_iter().filter(|k|record.contains_key(*k)).collect::<Vec<_>>();
        let [key]=keys.as_slice()else{continue};
        let left_count=["subject","from","source"].into_iter().filter(|k|record.contains_key(*k)).count();
        let right_count=["object","to","target"].into_iter().filter(|k|record.contains_key(*k)).count();
        if record.contains_key("roles"){
            if left_count!=0||right_count!=0||record["roles"].as_array().is_none_or(|v|v.len()!=2){continue}
        }else if left_count!=1||right_count!=1{continue}
        let mut basis=None;
        let predicate=match record.get("basis").and_then(Value::as_str){
            Some("exact-source-byte-order"|"exact-source-byte-range"|"original-presentation-order-not-event-order")
                if matches!(item.predicate.as_str(),"before"|"after"|"overlaps")=>{
                let Some((raw,report))=texts.get(root)else{continue};
                let (Some(a),Some(z))=(window_span(raw,report,&item.left),window_span(raw,report,&item.right))else{continue};
                if a==z{continue}
                let p=if a.1<=z.0{"before"}else if z.1<=a.0{"after"}else{"overlaps"};
                basis=Some(if p=="overlaps"{"exact-source-byte-range"}else{"exact-source-byte-order"});p
            },
            Some("encoded-raster-interval") if item.metric.is_none()=>{
                let (Some((a,true)),Some((z,true)))=(locate(&observed_regions,root,&item.left),locate(&observed_regions,root,&item.right))else{continue};
                if a.id==z.id||a.rect==z.rect{continue}
                // Repair only the measured relation within its selected axis.
                // Two unrelated correct axes need not imply the user's intent.
                if spatial(&item.predicate,a.rect,z.rect)==Some(true){item.predicate.as_str()}
                else{let inverse=match item.predicate.as_str(){"left-of"=>"right-of","right-of"=>"left-of","above"=>"below","below"=>"above","inside"=>"contains","contains"=>"inside",_=>continue};
                    if spatial(inverse,a.rect,z.rect)!=Some(true){continue}inverse}
            },
            _=>continue
        };
        let path=format!("{}/{}",item.path,key);
        *actual.pointer_mut(&path).ok_or("E_INTEGRITY: partial source relation target")?=json!(predicate);
        paths.insert(path);
        if let Some(value)=basis{
            let path=format!("{}/basis",item.path);
            *actual.pointer_mut(&path).ok_or("E_INTEGRITY: partial source relation basis")?=json!(value);
            paths.insert(path);
        }
    }
    if paths.is_empty(){return Ok(None)}
    Ok(Some((creator_tree::type_proposal(&actual)?,paths)))
}
/// Complete only an explicit cross-original representational witness from
/// independently reopened ordinary source bytes. The source pair carries
/// separate work groups; a shared literal does not establish common identity,
/// scene, authorship, event chronology or a semantic conclusion.
pub(crate) fn partial_bridge_targets(tree:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(Value,BTreeSet<String>)>>{
    if tree["derivative"]=="K05"{return Ok(None)}
    let n=crate::native_program::value_bytes(tree,b.max_bytes,0)?;
    b.reserve(n.checked_mul(4).ok_or("E_LIMIT: partial original bridge tree")?)?;
    let mut material=creator_tree::materialize_proposal(tree)?;
    fn collect(v:&Value,path:&str,out:&mut Vec<String>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if v["basis"]=="same-exact-literal-in-separate-acquired-joint-records"&&["leftRecord","rightRecord"].iter().all(|side|
            v[*side]["sourceRoot"].is_string()&&v[*side]["anchorField"].is_string()&&
            v[*side].get("recordIndex").is_none_or(|x|x.is_null()||x.is_u64())){
            b.reserve(path.len()as u64+64)?;out.push(path.into());return Ok(())
        }
        match v{Value::Object(m)=>for(k,z)in m{collect(z,&format!("{path}/{}",k.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
            Value::Array(a)=>for(i,z)in a.iter().enumerate(){collect(z,&format!("{path}/{i}"),out,b,c)?;},_=>{}}
        Ok(())
    }
    let mut requests=Vec::new();collect(&material["data"],"/data",&mut requests,b,c)?;collect(&material["relations"],"/relations",&mut requests,b,c)?;
    if requests.is_empty(){return Ok(None)}
    let roots=requests.iter().filter_map(|path|material.pointer(path)).flat_map(|v|
        ["leftRecord","rightRecord"].into_iter().filter_map(move |side|v[side]["sourceRoot"].as_str().map(str::to_owned))).collect::<BTreeSet<_>>();
    let texts=text_sources(context,b,c)?;
    let mut source_rows=BTreeMap::<&str,&Value>::new();let mut duplicates=BTreeSet::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let Some(root)=row["root"].as_str().filter(|s|roots.contains(*s))else{continue};
        if source_rows.insert(root,row).is_some(){duplicates.insert(root);}
    }
    source_rows.retain(|root,row|!duplicates.contains(root)&&texts.contains_key(root)&&row["rightsReceipt"].as_str().is_some_and(|s|!s.is_empty()));
    // Transitive related-work incidence across the entire currently observed
    // context. A third source can establish the same family even when two
    // requested sources expose disjoint direct group tags.
    let mut family=BTreeMap::<String,String>::new();
    let mut group_parent=BTreeMap::<String,String>::new();
    fn ancestor(parents:&BTreeMap<String,String>,mut root:String,b:&mut Budget,c:&AtomicBool)->Result<String>{
        while let Some(p)=parents.get(&root){b.charge(1,c)?;if *p==root{break}root=p.clone();}Ok(root)
    }
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let Some(root)=row["root"].as_str()else{continue};
        let Some(mut groups)=row["groups"].as_array().and_then(|a|a.iter().map(|v|v.as_str().filter(|s|!s.is_empty()).map(str::to_owned)).collect::<Option<BTreeSet<_>>>()).filter(|v|!v.is_empty())else{continue};
        for key in ["source_group","work_group","sourceWork"]{
            if let Some(value)=row["provenance"][key].as_str().filter(|v|!v.is_empty()){groups.insert(value.to_owned());}
        }
        b.reserve(groups.iter().map(|k|k.len()as u64+192).sum::<u64>()+128)?;
        let first=groups.iter().next().unwrap().clone();
        if let Some(prior)=family.insert(root.into(),first.clone()){groups.insert(prior);}
        for group in groups{
            let a=ancestor(&group_parent,first.clone(),b,c)?;let z=ancestor(&group_parent,group.clone(),b,c)?;
            if a!=z{let(lo,hi)=if a<z{(a,z)}else{(z,a)};group_parent.insert(hi,lo);}
        }
    }
    let mut incidence=BTreeMap::new();
    for (root,row) in &source_rows{if let Some(value)=crate::native_program::creator_semantics::cross_incidence(row,b,c)?{incidence.insert(*root,value);}}
    let find=|root:&str,field:&str,requested:Option<u64>,expected:Option<&str>,b:&mut Budget,c:&AtomicBool|->Result<Option<(usize,String)>>{
        let Some((raw,_))=texts.get(root)else{return Ok(None)};
        let Some(records)=incidence.get(root).and_then(Value::as_array)else{return Ok(None)};
        let mut answer=None;
        for (index,row) in records.iter().enumerate(){
            b.charge(1,c)?;if requested.is_some_and(|n|n!=index as u64){continue}
            let Some(literal)=row["jointFields"][field].as_str().filter(|v|!v.is_empty()&&expected.is_none_or(|e|e==*v))else{continue};
            let Some(spans)=row["exactRoleSpans"][field].as_array().filter(|v|!v.is_empty())else{continue};
            let mut exact=true;
            for span in spans{
                b.charge(1,c)?;
                let a=span[0].as_u64().and_then(|v|usize::try_from(v).ok());
                let z=span[1].as_u64().and_then(|v|usize::try_from(v).ok());
                if !matches!((a,z),(Some(a),Some(z))if a<z&&raw.get(a..z)==Some(literal)){exact=false;break}
            }
            if !exact{continue}
            if answer.is_some(){return Ok(None)} // incomplete address with multiple matches
            answer=Some((index,literal.to_owned()));
        }Ok(answer)
    };
    let mut paths=BTreeSet::new();
    for path in requests{
        b.charge(1,c)?;
        let v=material.pointer(&path).ok_or("E_INTEGRITY: partial original bridge path")?;
        let (a,z)=(&v["leftRecord"],&v["rightRecord"]);
        let (ar,zr)=(a["sourceRoot"].as_str().unwrap(),z["sourceRoot"].as_str().unwrap());
        if ar==zr{continue}
        let (Some(af),Some(zf))=(family.get(ar),family.get(zr))else{continue};
        if ancestor(&group_parent,af.clone(),b,c)?==ancestor(&group_parent,zf.clone(),b,c)?{continue}
        let (al,zl)=(a["anchorField"].as_str().unwrap(),z["anchorField"].as_str().unwrap());
        let (ai,zi)=(a["recordIndex"].as_u64(),z["recordIndex"].as_u64());
        let given=v["literal"].as_str().filter(|s|!s.is_empty());
        if v.get("literal").is_some_and(|s|!s.is_null()&&!s.is_string()){continue}
        // Exact selected record references are stronger than a proposed
        // literal. If only one is selected and the proposed literal conflicts,
        // however, the intended other record is unresolved rather than guessed.
        let left=if ai.is_some(){find(ar,al,ai,None,b,c)?}else{None};
        let right=if zi.is_some(){find(zr,zl,zi,None,b,c)?}else{None};
        if ai.is_some()&&left.is_none()||zi.is_some()&&right.is_none(){continue}
        let literal=match(&left,&right,given){
            (Some((_,a)),Some((_,z)),_)if a==z=>a.as_str(),
            (Some((_,a)),None,l)if l.is_none_or(|l|l==a.as_str())=>a.as_str(),
            (None,Some((_,z)),l)if l.is_none_or(|l|l==z.as_str())=>z.as_str(),
            (None,None,Some(l))=>l,
            _=>continue
        }.to_owned();
        if ai.is_some()&&zi.is_some()&&given==Some(literal.as_str()){continue}
        let left=if let Some(a)=left{Some(a)}else{find(ar,al,None,Some(&literal),b,c)?};
        let right=if let Some(z)=right{Some(z)}else{find(zr,zl,None,Some(&literal),b,c)?};
        let (Some((ali,a)),Some((zli,z)))=(left,right)else{continue};
        if a!=z{continue}
        // Only a missing or contradictory representation is targeted.
        // Never treat endpoints selected by the candidate as identity.
        let target=material.pointer_mut(&path).and_then(Value::as_object_mut).ok_or("E_INTEGRITY: actual Creator bridge target")?;
        target.insert("literal".into(),json!(a));paths.insert(format!("{path}/literal"));
        for(side,index,prior)in [("leftRecord",ali,ai),("rightRecord",zli,zi)]{
            if prior.is_none(){
                target.get_mut(side).and_then(Value::as_object_mut).ok_or("E_INTEGRITY: partial original bridge record")?.insert("recordIndex".into(),json!(index));
                paths.insert(format!("{path}/{side}/recordIndex"));
            }
        }
    }
    if paths.is_empty(){return Ok(None)}
    Ok(Some((creator_tree::type_proposal(&material)?,paths)))
}
// A generated candidate may copy a source-binding witness from its
// acquired input. This is a verification of the stated representation,
// never a verification of inferred truth. The candidate must explicitly
// identify the source, typed role and exact original anchor; ordinary
// generated/creative objects are not judged against the observer output.
fn joint_claims(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    fn collect<'a>(v:&'a Value,path:&str,out:&mut Vec<(String,&'a Value)>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if v["basis"]=="same-original-anchor-occurrence-in-acquired-object-role"&&v["sourceRoot"].is_string()&&v["role"].is_array()&&
            v["anchorField"].is_string()&&v["originalByteSpan"].as_array().is_some_and(|a|a.len()==2)&&v["jointFields"].is_object(){
            b.reserve(path.len()as u64+64)?;out.push((path.to_owned(),v));return Ok(())
        }
        match v{Value::Object(m)=>for(k,v)in m{collect(v,&format!("{path}/{}",k.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
            Value::Array(a)=>for(i,v)in a.iter().enumerate(){collect(v,&format!("{path}/{i}"),out,b,c)?;},_=>{}}
        Ok(())
    }
    let mut claims=Vec::new();collect(candidate,"",&mut claims,b,c)?;if claims.is_empty(){return Ok(Vec::new())}
    let mut graphs=BTreeMap::<String,Value>::new();let mut duplicate=BTreeSet::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let Some(root)=row["root"].as_str()else{continue};
        if !claims.iter().any(|(_,v)|v["sourceRoot"]==root){continue}
        if let Some(graph)=crate::native_program::creator_semantics::text(&row["native"],row,root,b,c)?{
            if graphs.insert(root.to_owned(),graph["jointRoleAbstractions"]["sharedOccurrenceBindings"].clone()).is_some(){duplicate.insert(root.to_owned());}
        }
    }
    graphs.retain(|root,_|!duplicate.contains(root));let mut result=Vec::new();
    for(path,v)in claims{
        let root=v["sourceRoot"].as_str().unwrap();
        let graph=graphs.get(root).and_then(Value::as_array);
        let found=graph.and_then(|rows|rows.iter().find(|r|r["role"]==v["role"]&&r["anchorField"]==v["anchorField"]&&r["originalByteSpan"]==v["originalByteSpan"]));
        b.charge(graph.map_or(0,Vec::len)as u64+1,c)?;
        let variants=found.and_then(|r|r["jointAlternatives"].as_array());
        let matching=variants.and_then(|rows|rows.iter().find(|r|r["jointFields"]==v["jointFields"]));
        let digest=crate::operative::digest_metered("creator-source-joint-role/1",&v["jointFields"],&mut|n|b.charge(n,c))?;
        let authentic_digest=v.get("bindingDigest").is_none_or(|d|d==&Value::String(digest.clone()));
        let state=if variants.is_none(){"unresolved"}else if matching.is_some()&&authentic_digest{"supported"}else{"contradicted"};
        // Correction matches the exact source/role/anchor identity, not
        // merely path or one chosen semantic value. A replacement cannot
        // escape by changing the source anchor or role under the same path.
        let scope=json!({"role":v["role"],"anchorField":v["anchorField"],"originalByteSpan":v["originalByteSpan"]});
        let scope_digest=crate::operative::digest_metered("creator-source-joint-scope/1",&scope,&mut|n|b.charge(n,c))?;
        let detail=json!({"association":"exact-acquired-joint-representation","requestedBindingDigest":digest,
            "scope":scope,"reportedDigestMatches":authentic_digest,"actualJointAlternatives":variants,
            "representationMatches":state=="supported","semanticTruthEstablished":false});
        let item=json!({"path":path,"sourceRoot":root,"left":scope_digest,"right":"joint-source-binding","predicate":"reproduce-acquired-joint-binding","metric":Value::Null,
            "state":state,"exactSourceContradiction":state=="contradicted","observations":[detail],"canonicalTruth":false});
        let size=crate::native_program::value_bytes(&item,b.max_bytes,0)?;b.reserve(size.checked_add(256).ok_or("E_LIMIT: Creator joint source diagnosis")?)?;result.push(item);
    }Ok(result)
}
/// Verify only explicitly reproduced acquired bridge witnesses. Re-derive
/// both exact source-local records from original observations, not the
/// supplied cross-source index or the decoder's copied representation.
fn cross_claims(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if context["task"]["crossOriginalRelationHypotheses"]["schema"]!="asterion.creator-cross-original-relations/1"{return Ok(Vec::new())}
    fn collect<'a>(v:&'a Value,path:&str,out:&mut Vec<(String,&'a Value)>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if v["basis"]=="same-exact-literal-in-separate-acquired-joint-records"&&v["literal"].is_string()&&
            ["leftRecord","rightRecord"].iter().all(|side|v[*side]["sourceRoot"].is_string()&&v[*side]["recordIndex"].is_u64()&&v[*side]["anchorField"].is_string()){
            b.reserve(path.len()as u64+64)?;out.push((path.to_owned(),v));return Ok(())
        }
        match v{Value::Object(m)=>for(k,v)in m{collect(v,&format!("{path}/{}",k.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
            Value::Array(a)=>for(i,v)in a.iter().enumerate(){collect(v,&format!("{path}/{i}"),out,b,c)?;},_=>{}}
        Ok(())
    }
    let mut claims=Vec::new();collect(candidate,"",&mut claims,b,c)?;if claims.is_empty(){return Ok(Vec::new())}
    let wanted=claims.iter().flat_map(|(_,v)|["leftRecord","rightRecord"].map(|side|v[side]["sourceRoot"].as_str().unwrap())).collect::<BTreeSet<_>>();
    let mut graphs=BTreeMap::new();let mut duplicates=BTreeSet::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let Some(root)=row["root"].as_str()else{continue};if !wanted.contains(root){continue}
        if graphs.contains_key(root){duplicates.insert(root);continue}
        graphs.insert(root,crate::native_program::creator_semantics::cross_incidence(row,b,c)?);
    }
    graphs.retain(|root,_|!duplicates.contains(root));
    let find=|address:&Value|->Option<&Value>{
        let graph=graphs.get(address["sourceRoot"].as_str()?)?.as_ref()?;
        let i=usize::try_from(address["recordIndex"].as_u64()?).ok()?;
        let field=address["anchorField"].as_str()?;
        let record=graph.get(i)?;
        if record["exactRoleSpans"][field].as_array().is_some_and(|v|!v.is_empty())&&record["jointFields"][field].is_string(){Some(&record["jointFields"][field])}else{None}
    };
    let mut results=Vec::new();
    for(path,claim)in claims{
        let(left,right)=(&claim["leftRecord"],&claim["rightRecord"]);let literal=&claim["literal"];
        let scope=|v:&Value|json!({"sourceRoot":v["sourceRoot"],"recordIndex":v["recordIndex"],"anchorField":v["anchorField"]});
        let (left_scope,right_scope)=(scope(left),scope(right));
        let (a,z)=(find(left),find(right));
        let distinct=left["sourceRoot"]!=right["sourceRoot"];
        let state=if !distinct{"unresolved"}else if let(Some(a),Some(z))=(a,z){if a==z&&a==literal{"supported"}else{"contradicted"}}else{"unresolved"};
        let digest=|v:&Value,b:&mut Budget|crate::operative::digest_metered("creator-cross-original-record-scope/1",v,&mut|n|b.charge(n,c));
        let row=json!({"path":path,"sourceRoot":left["sourceRoot"],"left":digest(&left_scope,b)?,"right":digest(&right_scope,b)?,
            "predicate":"reproduce-acquired-cross-original-bridge","state":state,"metric":Value::Null,
            "exactSourceContradiction":state=="contradicted","observations":[{"association":"exact-acquired-cross-original-representation",
                "requestedLiteral":literal,"leftScope":left_scope,"rightScope":right_scope,"leftActualLiteral":a,"rightActualLiteral":z,
                "representationMatches":state=="supported","semanticTruthEstablished":false,"sameEntityEstablished":false}],"canonicalTruth":false});
        let n=crate::native_program::value_bytes(&row,b.max_bytes,0)?;b.reserve(n.checked_add(256).ok_or("E_LIMIT: cross-original Creator grounding")?)?;results.push(row);
    }
    Ok(results)
}
/// A submitted multimodal witness reproduces a conditional image-vs-text
/// observation, not the underlying identity or semantic relation. Re-read
/// both exact originals and independently compute the same comparison.
fn multimodal_claims(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if context["task"]["multimodalSpatialHypotheses"]["schema"]!="asterion.creator-multimodal-spatial-synthesis/1"{return Ok(Vec::new())}
    fn collect<'a>(v:&'a Value,path:&str,out:&mut Vec<(String,&'a Value)>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if v["basis"]=="conditional-acquired-label-association-and-measured-raster-geometry"&&v["textSourceRoot"].is_string()&&
            v["textRecordIndex"].is_u64()&&v["imageSourceRoot"].is_string()&&v["comparison"].is_string(){
            b.reserve(path.len()as u64+64)?;out.push((path.to_owned(),v));return Ok(())
        }
        match v{Value::Object(m)=>for(k,v)in m{collect(v,&format!("{path}/{}",k.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
            Value::Array(a)=>for(i,v)in a.iter().enumerate(){collect(v,&format!("{path}/{i}"),out,b,c)?;},_=>{}}
        Ok(())
    }
    let mut claims=Vec::new();collect(candidate,"",&mut claims,b,c)?;if claims.is_empty(){return Ok(Vec::new())}
    let wanted=claims.iter().flat_map(|(_,v)|["textSourceRoot","imageSourceRoot"].map(|side|v[side].as_str().unwrap())).collect::<BTreeSet<_>>();
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(Vec::new())};
    let actual=crate::native_program::creator_semantics::multimodal_graph(rows,true,Some(&wanted),b,c)?;
    let mut index=BTreeMap::new();
    for relation in actual["relations"].as_array().into_iter().flatten(){
        for observation in relation["imageComparisons"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            let key=(relation["textSourceRoot"].as_str(),relation["textRecordIndex"].as_u64(),observation["imageSourceRoot"].as_str());
            if index.insert(key,observation).is_some(){return Err("E_INTEGRITY: duplicate multimodal Creator witnesses".into())}
        }
    }
    let mut result=Vec::new();
    for(path,claim)in claims{
        let key=(claim["textSourceRoot"].as_str(),claim["textRecordIndex"].as_u64(),claim["imageSourceRoot"].as_str());
        let observation=index.get(&key);
        let state=if let Some(obs)=observation{if (*obs)["comparison"]==claim["comparison"]{"supported"}else{"contradicted"}}else{"unresolved"};
        let row=json!({"path":path,"sourceRoot":claim["textSourceRoot"],"left":format!("text-record/{}",claim["textRecordIndex"]),"right":claim["imageSourceRoot"],
            "predicate":"reproduce-conditional-cross-modal-projection","metric":Value::Null,"state":state,"exactSourceContradiction":state=="contradicted",
            "observations":[{"association":"exact-acquired-cross-modal-projection-representation","requestedComparison":claim["comparison"],
                "actualComparison":observation,"representationMatches":state=="supported","semanticTruthEstablished":false,"sameSceneEstablished":false}],"canonicalTruth":false});
        let n=crate::native_program::value_bytes(&row,b.max_bytes,0)?;
        b.reserve(n.checked_add(256).ok_or("E_LIMIT: multimodal Creator grounding receipt")?)?;result.push(row);
    }Ok(result)
}
pub(crate) fn reopen_cross_source_claims(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut claims=cross_claims(candidate,context,b,c)?;claims.extend(multimodal_claims(candidate,context,b,c)?);Ok(claims)
}
fn assess(candidate:&Value,context:&Value,regions:&[Region],acoustic:&BTreeMap<String,Value>,texts:&BTreeMap<&str,(&str,&Value)>,cross_original:bool,multimodal:bool,methodology_witness:bool,relational_witness:bool,branch_witness:bool,proportional_witness:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut claims=Vec::new();scan(&candidate["data"],"/data",&mut claims,b,c)?;
    scan(&candidate["relations"],"/relations",&mut claims,b,c)?;
    let sources:BTreeSet<_>=regions.iter().map(|r|r.source.as_str()).collect();
    let mut rows=Vec::new();
    for claim in claims{
        let mut observed=Vec::new();
        if matches!(claim.predicate.as_str(),"before"|"after"|"overlaps"){
            if let Some((source,(raw,report)))=claim.source.as_deref().and_then(|pin|texts.get_key_value(pin)){
                b.charge(1,c)?;if let Some(row)=text_relation(&claim,source,raw,report){b.reserve(1024)?;observed.push(row);}
            }
        }else if claim.metric.is_some(){
            for(source,intervals)in acoustic{
                if claim.source.as_deref().is_some_and(|pin|pin!=source){continue}
                b.charge(intervals.as_array().map_or(0,Vec::len)as u64+1,c)?;
                if let Some(actual)=compare_acoustic(&claim,source,intervals){b.reserve(1024)?;observed.push(actual)}
            }
        }else{for source in &sources{
            if claim.source.as_deref().is_some_and(|pin|pin!=*source){continue}
            b.charge((regions.len()as u64).saturating_mul(2)+1,c)?;
            let(Some((a,hard_a)),Some((z,hard_z)))=(locate(regions,source,&claim.left),locate(regions,source,&claim.right))else{continue};
            if a.id==z.id{continue}
            if let Some(matches)=spatial(&claim.predicate,a.rect,z.rect){
                b.reserve(1024)?;
                observed.push(json!({"source":source,"leftRegion":a.id,"rightRegion":z.id,"leftRect":a.rect,"rightRect":z.rect,
                    "leftEvidencePointer":a.path,"rightEvidencePointer":z.path,"relationMatches":matches,
                    "association":if hard_a&&hard_z{"exact-region-reference"}else{"provisional-agreed-label"}}));
            }
        }
        }
        let consistent=observed.iter().any(|r|r["relationMatches"]==true);
        let contradictory=observed.iter().any(|r|r["relationMatches"]==false);
        let state=if consistent&&contradictory{"conflicting-sources"}else if contradictory{"contradicted"}else if consistent{"supported"}else{"unresolved"};
        // An explicitly source-bound pair of exact region references is
        // independently checkable. A guessed entity association is only a
        // conditional inconsistency and cannot silently rewrite creative content.
        let recoverable=claim.source.is_some()&&state=="contradicted"&&observed.iter().all(|r|matches!(r["association"].as_str(),Some("exact-region-reference"|"exact-acoustic-interval-reference"|"exact-text-source-window-reference")));
        rows.push(json!({"path":claim.path,"sourceRoot":claim.source,"left":claim.left,"predicate":claim.predicate,"right":claim.right,"metric":claim.metric,"state":state,
            "exactSourceContradiction":recoverable,"observations":observed,"canonicalTruth":false}));
    }
    rows.extend(joint_claims(candidate,context,b,c)?);
    if cross_original{rows.extend(cross_claims(candidate,context,b,c)?);}
    if multimodal{rows.extend(multimodal_claims(candidate,context,b,c)?);}
    if cross_original{
        rows.extend(crate::native_program::creator_semantics::role_analogies::witnesses(candidate,context,b,c)?);
        rows.extend(crate::native_program::creator_semantics::acoustic_relations::witnesses(candidate,context,b,c)?);
    }
    if methodology_witness{let observed=if proportional_witness{methodology::diagnose_proportional_budgeted(candidate,b,c)?}else if branch_witness{methodology::diagnose_branching_budgeted(candidate,b,c)?}else if relational_witness{methodology::diagnose_relational_budgeted(candidate,b,c)?}else{methodology::diagnose_budgeted(candidate,b,c)?};if let Some(witness)=observed{rows.push(witness);}}
    rows.extend(crate::native_program::creator_usability::diagnose(candidate,context,b,c)?);
    Ok(json!({"claims":rows,"supported":rows.iter().filter(|r|r["state"]=="supported").count(),
        "contradicted":rows.iter().filter(|r|r["state"]=="contradicted").count(),
        "recoverableContradicted":rows.iter().filter(|r|r["exactSourceContradiction"]==true).count(),
        "conflicting":rows.iter().filter(|r|r["state"]=="conflicting-sources").count(),
        "unresolved":rows.iter().filter(|r|r["state"]=="unresolved").count(),"independentlyAccepted":false}))
}
pub(crate) fn ground(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,false,false,false,false,false,false,false,false,b,c)
}
pub(crate) fn ground_cross_original(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,true,false,false,false,false,false,false,false,b,c)
}
pub(crate) fn ground_multimodal(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,true,true,false,false,false,false,false,false,b,c)
}
pub(crate) fn ground_methodology(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,true,true,true,false,false,false,false,false,b,c)
}
/// Re-read the original acquired source observations, then compare exactly
/// addressable learned Character fields. The normal complete decoder sees
/// all selected references; this is projection consistency evaluation, not
/// independent heldout model training or identity validation.
fn character_reference_evaluation(candidate:&Value,source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K01"||source["state"]!="conditional-acquired-role-holdout"{return Ok(Value::Null)}
    let character=&candidate["data"]["character"];
    let mut matched=Vec::new();let(mut fit_matches,mut holdout_matches,mut both_matches,mut unresolved)=(0,0,0,0);
    for role in source["roles"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let Some(pointer)=role["role"].as_str().filter(|v|v.starts_with('/'))else{continue};
        let paths=[format!("/data/character{pointer}"),format!("/data/character/identity{pointer}"),
            format!("/data/character/attributes{pointer}"),format!("/data/character/features{pointer}")];
        let found=paths.iter().filter_map(|path|candidate.pointer(path).map(|v|(path,v))).collect::<Vec<_>>();
        let Some((path,value))=found.first().filter(|_|found.len()==1)else{unresolved+=1;continue};
        if value.is_null()||!matches!(value,Value::String(_)|Value::Bool(_)|Value::Number(_)){unresolved+=1;continue}
        let fit=*value==&role["fitPrediction"];let held=if role["state"]=="unobserved"{None}else{Some(*value==&role["holdoutValue"])};
        fit_matches+=usize::from(fit);holdout_matches+=usize::from(held==Some(true));both_matches+=usize::from(fit&&held==Some(true));
        let row=json!({"candidatePath":path,"acquiredRole":pointer,"actualCandidateValue":value,"fitPredictionMatches":fit,
            "withheldProjectionMatches":held,"fitSupportCount":role["fitSupportCount"],"identityVerified":false});
        let extent=crate::native_program::value_bytes(&row,b.max_bytes,0)?;
        b.reserve(extent.checked_add(256).ok_or("E_LIMIT: Character candidate evidence receipt")?)?;
        matched.push(row);
    }
    Ok(json!({"schema":"asterion.creator-character-candidate-reference-evaluation/1","state":"measured-conditional-source-consistency",
        "ownerSelectedIdentity":source["ownerSelectedIdentity"],"selectedIdentity":source["selectedIdentity"],
        "selectionOrigin":source["selectionOrigin"],"withheldOriginal":source["withheldOriginal"],
        "fitOriginals":source["fitOriginals"],"sourceHoldoutAgreementCount":source["agreementCount"],"sourceHoldoutDifferenceCount":source["differenceCount"],
        "candidateRoleComparisons":matched,"fitPredictionMatches":fit_matches,"withheldProjectionMatches":holdout_matches,
        "bothMatches":both_matches,"unresolvedRoleMappings":unresolved,
        "fullDecoderHadAllOriginals":true,"independentLearnedConstructionVerified":false,"sameIdentityEstablished":false,"canonicalTruth":false}))
}
pub(crate) fn ground_character(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=ground_methodology(decoded,context,b,c)?;
    if context["task"]["characterReferenceSynthesis"].is_null(){return Ok(result)}
    let source=match b.with_live_scope(|b|crate::native_program::creator_semantics::character_reference_synthesis(context,b,c)){
        Ok(Some(source))=>source,Ok(None)=>return Ok(result),
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>return Ok(result),
        Err(error)=>return Err(error)
    };
    let extent=crate::native_program::value_bytes(&source,b.max_bytes,0)?;
    if b.reserve(extent).is_err(){return Ok(result)}
    let Some(rows)=result["values"].as_array_mut()else{return Ok(result)};
    for row in rows{
        if let Ok(candidate)=creator_tree::materialize_proposal(&row["value"]){
            let receipt=match b.with_live_scope(|b|character_reference_evaluation(&candidate,&source,b,c)){
                Ok(receipt)=>receipt,
                Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>continue,
                Err(error)=>return Err(error)
            };
            if receipt.is_object(){
                let size=crate::native_program::value_bytes(&receipt,b.max_bytes,0)?;
                if b.reserve(size.checked_add(256).ok_or("E_LIMIT: retained Character eval")?).is_ok(){row["sourceGrounding"]["characterReferenceEvaluation"]=receipt;}
            }
        }
    }
    Ok(result)
}
/// Conditional readback of the actual generated Character object. Distinct
/// source appearances are not canonical claims; retain matched alternatives
/// and withheld differences rather than forcing a generated feature to match.
fn local_character_evaluation(candidate:&Value,source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K01"||source["schema"]!="asterion.creator-character-local-appearance/2"{return Ok(Value::Null)}
    let Some(features)=candidate["data"]["character"]["features"].as_object()else{return Ok(Value::Null)};
    let mut named=BTreeMap::<&str,Vec<(&str,&Value)>>::new();
    for(id,feature)in features{b.charge(1,c)?;
        if let Some(label)=feature["canonicalLabel"].as_str().filter(|s|!s.is_empty()){named.entry(label).or_default().push((id,feature));}
    }
    let(mut compared,mut unresolved,mut fit_matches,mut held_matches)=(Vec::new(),0usize,0usize,0usize);
    for region in source["regions"].as_array().into_iter().flatten(){
        let Some(label)=region["regionLabel"].as_str()else{continue};
        for observation in region["observations"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            let Some(matches)=named.get(label).filter(|v|v.len()==1)else{unresolved+=1;continue};
            let (id,feature)=matches[0];
            let Some(role)=observation["role"].as_str()else{continue};
            let values=[feature.get(role),feature["properties"].get(role),feature["nativeProperties"].get(role)].into_iter().flatten()
                .filter(|v|matches!(v,Value::Bool(_)|Value::String(_)|Value::Number(_))).collect::<Vec<_>>();
            let Some(value)=values.first().copied().filter(|v|values.iter().all(|z|*z==*v))else{unresolved+=1;continue};
            let fit=observation["fitAlternatives"].as_array().is_some_and(|a|a.iter().any(|v|v["value"]==*value));
            let held=(!observation["heldValue"].is_null()).then(||observation["heldValue"]==*value);
            fit_matches+=usize::from(fit);held_matches+=usize::from(held==Some(true));
            let row=json!({"featureId":id,"regionLabel":label,"role":role,"candidateValue":value,
                "fitAlternativeMatch":fit,"withheldAppearanceMatch":held,"identityInvariantEstablished":false});
            b.reserve(crate::native_program::value_bytes(&row,b.max_bytes,0)?.checked_add(256).ok_or("E_LIMIT: actual local Character feature readback")?)?;
            compared.push(row);
        }
    }
    Ok(json!({"schema":"asterion.creator-character-local-appearance-readback/1","comparisons":compared,"unresolvedMappings":unresolved,
        "fitAlternativeMatches":fit_matches,"withheldAppearanceMatches":held_matches,"fullDecoderHadAllOriginals":true,
        "canonicalTruth":false,"independentLearnedConstructionVerified":false}))
}
pub(crate) fn ground_character_region_sets(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=ground_character(decoded,context,b,c)?;
    if context["task"]["characterLocalAppearance"].is_null(){return Ok(result)}
    let source=match b.with_live_scope(|b|crate::native_program::creator_semantics::character_region_set_reference(context,b,c)){
        Ok(Some(source))=>source,Ok(None)=>return Ok(result),
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p))=>return Ok(result),
        Err(error)=>return Err(error)
    };
    let extent=crate::native_program::value_bytes(&source,b.max_bytes,0)?;
    if b.reserve(extent).is_err(){return Ok(result)}
    let Some(rows)=result["values"].as_array_mut()else{return Ok(result)};
    for row in rows{
        if let Ok(candidate)=creator_tree::materialize_proposal(&row["value"]){
            let receipt=match b.with_live_scope(|b|local_character_evaluation(&candidate,&source,b,c)){
                Ok(receipt)=>receipt,
                Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p))=>continue,
                Err(error)=>return Err(error)
            };
            if receipt.is_object(){
                let size=crate::native_program::value_bytes(&receipt,b.max_bytes,0)?;
                if b.reserve(size.checked_add(256).ok_or("E_LIMIT: retained local Character eval")?).is_ok(){row["sourceGrounding"]["characterLocalAppearanceEvaluation"]=receipt;}
            }
        }
    }Ok(result)
}
pub(crate) fn ground_artist(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=ground_methodology(decoded,context,b,c)?;
    if context["task"]["artistPulseEvidence"].is_null(){return Ok(result)}
    let measured=match b.with_live_scope(|b|crate::native_program::creator_artist_rhythm::summarize(context,b,c)){
        Ok(Some(report))=>report,Ok(None)=>return Ok(result),
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>return Ok(result),
        Err(error)=>return Err(error)
    };
    let size=crate::native_program::value_bytes(&measured,b.max_bytes,0)?;
    if b.reserve(size).is_err(){return Ok(result)}
    let complete=result["complete"]==true;
    let Some(rows)=result["values"].as_array_mut()else{return Ok(result)};
    let one=rows.len()==1&&complete;
    let mut report_for_search=None;
    for row in rows{
        if let Ok(candidate)=creator_tree::materialize_proposal(&row["value"]){
            let actual=match b.with_live_scope(|b|crate::native_program::creator_artist_rhythm::claims(&candidate,&measured,b,c)){
                Ok(actual)=>actual,
                Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>continue,
                Err(error)=>return Err(error)
            };
            let Some(ground)=row["sourceGrounding"].as_object_mut()else{continue};
            let receipt=json!({"schema":"asterion.creator-artist-temporal-readback/1","originals":measured["originals"].as_array().map(|r|r.iter().map(|v|json!({
                "sourceRoot":v["sourceRoot"],"fitFrameRange":v["fitFrameRange"],"withheldFrameRange":v["withheldFrameRange"],
                "fitPreferredPulse":v["fitPreferredPulse"],"musicalTempoEstablished":false})).collect::<Vec<_>>()).unwrap_or_default(),
                "explicitClaimsExamined":actual.len(),"independentLearnedConstructionVerified":false});
            let extent=crate::native_program::value_bytes(&receipt,b.max_bytes,0)?;
            let claims=Value::Array(actual);let claim_bytes=crate::native_program::value_bytes(&claims,b.max_bytes,0)?;
            if b.reserve(extent.checked_add(claim_bytes.checked_mul(2).ok_or("E_LIMIT: Artist claims")?).ok_or("E_LIMIT: Artist readback")?).is_err(){continue}
            ground.insert("artistTemporalReadback".into(),receipt);
            let Some(all)=ground.get_mut("claims").and_then(Value::as_array_mut)else{continue};
            all.extend(claims.as_array().unwrap().iter().cloned());
            let (supported,contradicted,recoverable,conflict,unresolved)=(all.iter().filter(|r|r["state"]=="supported").count(),
                all.iter().filter(|r|r["state"]=="contradicted").count(),all.iter().filter(|r|r["exactSourceContradiction"]==true).count(),
                all.iter().filter(|r|r["state"]=="conflicting-sources").count(),all.iter().filter(|r|r["state"]=="unresolved").count());
            for(k,n)in [("supported",supported),("contradicted",contradicted),("recoverableContradicted",recoverable),("conflicting",conflict),("unresolved",unresolved)]{ground.insert(k.into(),json!(n));}
            if one{
                let extent=crate::native_program::value_bytes(&Value::Object(ground.clone()),b.max_bytes,0)?;
                if b.reserve(extent).is_ok(){report_for_search=Some(Value::Object(ground.clone()));}
            }
        }
    }
    if let Some(report)=report_for_search{result["bounded_search"]["sourceGrounding"]=report;}
    Ok(result)
}
pub(crate) fn ground_physical(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,true,true,true,true,false,false,false,false,b,c)
}
pub(crate) fn ground_theme_layout(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=ground_physical(decoded,context,b,c)?;
    theme_layout_post(out,context,b,c)
}
fn theme_layout_post(mut out:Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(values)=out["values"].as_array_mut()else{return Ok(out)};
    let laws=crate::native_program::creator_semantics::acquire_theme_layout(context,b,c)?;
    if laws.is_empty(){return Ok(out)}
    for row in values{
        let Ok(mut candidate)=creator_tree::materialize_proposal(&row["value"])else{continue};
        let receipt=crate::native_program::creator_semantics::enact_theme_layout(&mut candidate,&laws,b,c)?;
        if receipt["state"]=="source-derived-live-version-operation"{
            let raw=row["value"].take();let tree=creator_tree::type_proposal(&candidate)?;
            if row.get("preEnactmentTree").is_none(){row["preEnactmentTree"]=raw;}
            row["value"]=tree;row["authoredReferenceLayoutEnactment"]=receipt;
        }
    }Ok(out)
}
pub(crate) fn ground_relational_methodology(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,true,true,true,false,true,false,false,false,b,c)
}
pub(crate) fn ground_branching_methodology(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,true,true,true,false,true,true,false,false,b,c)
}
pub(crate) fn ground_proportional_methodology(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_policy(decoded,context,true,true,true,false,true,true,true,false,b,c)
}
pub(crate) fn ground_operational_methodology(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut out=ground_proportional_methodology(decoded,context,b,c)?;
    let Some(values)=out["values"].as_array_mut()else{return Ok(out)};
    for row in values{
        let Ok(mut candidate)=creator_tree::materialize_proposal(&row["value"])else{continue};
        let receipt=crate::native_program::creator_semantics::enact_method_procedure(&mut candidate,context,b,c)?;
        if receipt["state"]=="source-derived-owned-procedure-operation"{
            let raw=row["value"].take();let tree=creator_tree::type_proposal(&candidate)?;
            if row.get("preEnactmentTree").is_none(){row["preEnactmentTree"]=raw;}
            row["value"]=tree;row["authoredProcedureEnactment"]=receipt;
        }
    }Ok(out)
}
pub(crate) fn ground_methodology_transfer(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut out=ground_proportional_methodology(decoded,context,b,c)?;
    let Some(values)=out["values"].as_array_mut()else{return Ok(out)};
    for row in values{
        let Ok(mut candidate)=creator_tree::materialize_proposal(&row["value"])else{continue};
        let receipt=crate::native_program::creator_semantics::enact_method_transfer(&mut candidate,context,b,c)?;
        if matches!(receipt["state"].as_str(),Some("source-derived-owned-procedure-operation"|"source-derived-operational-methodology-interface")){
            let raw=row["value"].take();let tree=creator_tree::type_proposal(&candidate)?;
            if row.get("preEnactmentTree").is_none(){row["preEnactmentTree"]=raw;}
            row["value"]=tree;row["authoredProcedureEnactment"]=receipt;
        }
    }Ok(out)
}
pub(crate) fn ground_authored_motion(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_authored_motion_policy(decoded,context,false,b,c)
}
pub(crate) fn ground_composed_motion(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    ground_authored_motion_policy(decoded,context,true,b,c)
}
#[path="native_creator_motion_readback.rs"]mod motion_readback;
/// Independently exercise occupied learned drivers before retaining the
/// authored motion enactment. An overlapping target is no longer simply
/// skipped: the actual complete, source-scoped trajectory becomes correctable.
pub(crate) fn ground_motion_readback(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut out=ground_composed_motion(decoded,context,b,c)?;
    attach_operational_readback(&mut out,b,c,|candidate,row,b,c|{
        // Enactment has just independently reopened the complete original
        // law for this row. Reuse that verified measurement rather than
        // reread every source literal a second time for driver correction.
        motion_readback::claims(candidate,&row["authoredMotionEnactment"]["sourceLaw"],b,c)
    })?;
    Ok(out)
}
pub(crate) fn ground_theme_refinement(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut out=ground_theme_layout(decoded,context,b,c)?;
    attach_operational_readback(&mut out,b,c,|candidate,_row,b,c|crate::native_program::creator_usability::refinement_readback(candidate,context,b,c))?;
    Ok(out)
}
pub(crate) fn ground_theme_elaboration(decoded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=ground_policy(decoded,context,true,true,true,true,false,false,false,true,b,c)?;
    let mut out=theme_layout_post(out,context,b,c)?;
    attach_operational_readback(&mut out,b,c,|candidate,_row,b,c|crate::native_program::creator_usability::refinement_readback(candidate,context,b,c))?;
    Ok(out)
}
fn attach_operational_readback(out:&mut Value,b:&mut Budget,c:&AtomicBool,
    measure:impl Fn(&Value,&Value,&mut Budget,&AtomicBool)->Result<Vec<Value>>)->Result<()>{
    let complete=out["complete"]==true;
    let Some(rows)=out["values"].as_array_mut()else{return Ok(())};
    let one=complete&&rows.len()==1;
    let mut search=None;
    for row in rows{
        // Assess the actual learned tree, not a deterministically installed
        // source law: otherwise there would be no measured learner error.
        let raw=row.get("preEnactmentTree").unwrap_or(&row["value"]);
        let Ok(candidate)=creator_tree::materialize_proposal(raw)else{continue};
        let claims=match b.with_live_scope(|b|measure(&candidate,row,b,c)){
            Ok(v)=>v,Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>continue,Err(e)=>return Err(e)
        };
        let report=&mut row["sourceGrounding"];
        let Some(existing)=report["claims"].as_array_mut()else{continue};
        let claims=Value::Array(claims);
        let bytes=crate::native_program::value_bytes(&claims,b.max_bytes,0)?;
        if b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: retained Motion readback")?).is_err(){continue}
        existing.extend(claims.as_array().unwrap().iter().cloned());
        let(supported,contradicted,recoverable,conflict,unresolved)=(existing.iter().filter(|v|v["state"]=="supported").count(),
            existing.iter().filter(|v|v["state"]=="contradicted").count(),existing.iter().filter(|v|v["exactSourceContradiction"]==true).count(),
            existing.iter().filter(|v|v["state"]=="conflicting-sources").count(),existing.iter().filter(|v|v["state"]=="unresolved").count());
        for(k,n)in [("supported",supported),("contradicted",contradicted),("recoverableContradicted",recoverable),("conflicting",conflict),("unresolved",unresolved)]{report[k]=json!(n)}
        if one&&b.reserve(crate::native_program::value_bytes(report,b.max_bytes,0)?).is_ok(){search=Some(report.clone())}
    }
    if let Some(report)=search{out["bounded_search"]["sourceGrounding"]=report;}
    Ok(())
}
fn ground_authored_motion_policy(decoded:&Value,context:&Value,composed:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut out=ground_methodology(decoded,context,b,c)?;
    let Some(values)=out["values"].as_array_mut()else{return Ok(out)};
    for row in values{
        let Ok(mut candidate)=creator_tree::materialize_proposal(&row["value"])else{continue};
        let receipt=if composed{crate::native_program::creator_semantics::enact_composed_motion(&mut candidate,context,b,c)?}else{crate::native_program::creator_semantics::enact_authored_motion(&mut candidate,context,b,c)?};
        if matches!(receipt["state"].as_str(),Some("source-derived-owned-finite-operation"|"source-derived-owned-composed-operation")){
            let raw=row["value"].take();let tree=creator_tree::type_proposal(&candidate)?;
            // Preserve the actual earliest decode if an independently
            // source-derived bridge was already completed before motion
            // enactment. Do not retain native additions as model targets.
            if row.get("preEnactmentTree").is_none(){row["preEnactmentTree"]=raw;}
            row["value"]=tree;
        }
        if receipt.is_object(){row["authoredMotionEnactment"]=receipt;}
    }Ok(out)
}
fn ground_policy(decoded:&Value,context:&Value,cross_original:bool,multimodal:bool,methodology_witness:bool,physical_scene:bool,relational_witness:bool,branch_witness:bool,proportional_witness:bool,elaboration:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let locations=regions(context,b,c)?;
    let audio=acoustic(context,b,c)?;
    let extent=crate::native_program::value_bytes(decoded,b.max_bytes,0)?;
    // No original-region observations: keep legacy/ordinary unrelated
    // routes and avoid materializing a decoded Knowledge tree unnecessarily.
    let texts=text_sources(context,b,c)?;
    let captured=context["semanticReferences"].is_object()||context["task"]["objective"].is_object()||!texts.is_empty();
    if (locations.is_empty()&&audio.is_empty()&&!captured)||decoded["values"].as_array().is_none(){
        b.reserve(extent.checked_add(1024).ok_or("E_LIMIT: Creator grounding receipt")?)?;
        let mut out=decoded.clone();out["bounded_search"]["sourceGrounding"]=json!({"claims":[],"supported":0,"contradicted":0,"recoverableContradicted":0,"conflicting":0,"unresolved":0,"applicable":false});return Ok(out)
    }
    b.reserve(extent.checked_mul(4).ok_or("E_LIMIT: Creator grounding workspace")?)?;
    let values=decoded["values"].as_array().expect("checked Creator output values");
    let mut out=decoded.clone();
    let mut diagnoses=Vec::new();
    for(i,row)in values.iter().enumerate(){
        let Ok(mut candidate)=creator_tree::materialize_proposal(&row["value"])else{continue};
        // Complete strictly source-bound representation fields at production
        // too. The full acquired candidate is still provisional and the
        // original raw decode stays available for independent masked study.
        let mut bridge=if cross_original&&decoded["complete"]==true&&candidate["derivative"]!="K05"&&
            context["task"]["crossOriginalRelationHypotheses"]["schema"]=="asterion.creator-cross-original-relations/1"{
            match b.with_live_scope(|b|partial_bridge_targets(&row["value"],context,b,c)){
                Ok(Some((tree,paths)))=>{
                    let bytes=crate::native_program::value_bytes(&tree,b.max_bytes,0)?;
                    if b.reserve(bytes.checked_mul(3).ok_or("E_LIMIT: retained source bridge completion")?).is_ok(){
                        candidate=creator_tree::materialize_proposal(&tree)?;
                        json!({"schema":"asterion.creator-actual-source-bridge-completion/1","completedExactPaths":paths,
                            "sourceDerivedRepresentation":true,"independentlyAccepted":false,"sameEntityEstablished":false,"canonicalTruth":false})
                    }else{Value::Null}
                },
                Ok(None)=>Value::Null,
                Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.to_string().starts_with(prefix))=>Value::Null,
                Err(error)=>return Err(error)
            }
        }else{Value::Null};
        let mut learned=if elaboration{crate::native_program::creator_usability::materialize_theme_scene_elaboration(&mut candidate,context,b,c)?}else{Value::Null};
        let learned_applied=learned["versions"].as_array().is_some_and(|v|!v.is_empty());
        let mut enacted=if elaboration{crate::native_program::creator_usability::materialize_theme_molecules_elaboration(&mut candidate,context,b,c)?}
            else{crate::native_program::creator_usability::materialize_theme_molecules(&mut candidate,context,b,c)?};
        let mut physical=if physical_scene{
            // The final source law is independently re-read from originals,
            // not inferred authority from the earlier decoder context.
            crate::native_program::creator_physical::enact(&mut candidate,context,b,c)?
        }else{Value::Null};
        if enacted.is_object()||physical.is_object()||learned_applied||bridge.is_object(){
            let bytes=crate::native_program::value_bytes(&candidate,b.max_bytes,0)?;
            b.reserve(bytes.checked_mul(6).ok_or("E_LIMIT: materialized authored K03 molecular proposal")?)?;
            b.charge(bytes.div_ceil(8)+1,c)?;
            let raw=out["values"][i]["value"].take();
            let tree=creator_tree::type_proposal(&candidate)?;
            if learned.is_object(){
                learned["preEnactmentTreeDigest"]=json!(crate::operative::digest("creator-pre-learned-scene-tree/1",&raw)?);
                learned["enactedTreeDigest"]=json!(crate::operative::digest("creator-learned-scene-tree/1",&tree)?);
                learned["preEnactmentTreeOnlyTrainingPair"]=json!(true);
                out["values"][i]["learnedSceneElaborationEnactment"]=learned.clone();
            }
            if enacted.is_object(){
                enacted["preEnactmentTreeDigest"]=json!(crate::operative::digest("creator-pre-authored-molecular-tree/1",&raw)?);
                enacted["enactedTreeDigest"]=json!(crate::operative::digest("creator-authored-molecular-tree/1",&tree)?);
                enacted["preEnactmentTreeOnlyTrainingPair"]=json!(true);
                if physical.is_object(){enacted["jointEnactmentIncludedPhysicalScene"]=json!(true);}
                out["values"][i]["authoredMoleculeEnactment"]=enacted;
            }
            if physical.is_object(){
                physical["preEnactmentTreeDigest"]=json!(crate::operative::digest("creator-pre-authored-physical-scene-tree/1",&raw)?);
                physical["enactedTreeDigest"]=json!(crate::operative::digest("creator-authored-physical-scene-tree/1",&tree)?);
                physical["preEnactmentTreeOnlyTrainingPair"]=json!(true);
                out["values"][i]["authoredPhysicalEnactment"]=physical;
            }
            if bridge.is_object(){
                bridge["preEnactmentTreeDigest"]=json!(crate::operative::digest_metered("creator-source-bridge-precompletion/1",&raw,&mut|n|b.charge(n,c))?);
                bridge["preEnactmentTreeOnlyTrainingPair"]=json!(true);
            }
            if out["values"][i].get("preEnactmentTree").is_none(){out["values"][i]["preEnactmentTree"]=raw;}
            out["values"][i]["value"]=tree;
        }
        if learned.is_object()&&!learned_applied{out["values"][i]["learnedSceneElaborationEnactment"]=learned;}
        let mut report=assess(&candidate,context,&locations,&audio,&texts,cross_original,multimodal,methodology_witness,relational_witness,branch_witness,proportional_witness,b,c)?;
        if bridge.is_object(){report["sourceBridgeCompletion"]=bridge;}
        if out["values"][i]["composition"]["state"]=="compact-cross-source-learned-recovery"{
            if let Some(proof)=crate::native_program::creator_cross_source_teaching::acquire(&out["values"][i],&candidate,context,&report,b,c)?{
                out["values"][i]["compactCrossSourceTeaching"]["reopen"]=proof;
            }
        }
        out["values"][i]["sourceGrounding"]=report.clone();
        diagnoses.push(report);
    }
    let one=if decoded["complete"]==true&&diagnoses.len()==1&&values.len()==1{diagnoses.remove(0)}
        else{json!({"claims":[],"supported":0,"contradicted":0,"recoverableContradicted":0,"conflicting":0,"unresolved":0,"ambiguous":true})};
    out["bounded_search"]["sourceGrounding"]=one;
    Ok(out)
}
/// Select a corrective decode only when a previously contradicted exact claim
/// is actually supported, all prior supported claims survive with the same
/// predicates, and no new contradictions are introduced. Dropping claims or
/// merely producing valid/shorter material cannot count as improvement.
pub(crate) fn source_repair_count(a:&Value,z:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<u64>>{
    let(Some(first),Some(second))=(a["claims"].as_array(),z["claims"].as_array())else{return Ok(None)};
    let mut index=BTreeMap::new();
    for r in second{b.charge(1,c)?;let key=(r["path"].as_str(),r["sourceRoot"].as_str(),r["left"].as_str(),r["right"].as_str(),r["metric"].as_str());if index.insert(key,r).is_some(){return Ok(None)}}
    // A lower aggregate is insufficient if a corrective decoder introduces
    // a new contradiction/conflict at a different claim path.
    let mut prior_states=BTreeMap::new();
    for r in first{
        b.charge(1,c)?;
        let key=(r["path"].as_str(),r["sourceRoot"].as_str(),r["left"].as_str(),r["right"].as_str(),r["metric"].as_str());
        if prior_states.insert(key,&r["state"]).is_some(){return Ok(None)}
    }
    for (key,next)in &index{
        b.charge(1,c)?;
        if matches!(next["state"].as_str(),Some("contradicted"|"conflicting-sources"))&&
            prior_states.get(key).is_none_or(|state|**state!=next["state"]){return Ok(None)}
    }
    let mut repaired=0;
    for prior in first{
        b.charge(1,c)?;
        let key=(prior["path"].as_str(),prior["sourceRoot"].as_str(),prior["left"].as_str(),prior["right"].as_str(),prior["metric"].as_str());
        let Some(next)=index.get(&key)else{return Ok(None)};
        if prior["state"]=="supported"&&(next["state"]!="supported"||prior["predicate"]!=next["predicate"]){return Ok(None)}
        // An already useful independent K03 interpretation is not a
        // repair target for a different version. Preserve its actual effective
        // relation meaning when correcting a duplicated sibling.
        if prior["state"]=="supported"&&prior["observations"][0]["actual"]["effectiveAlternativeComparison"].is_object()&&
            prior["observations"][0]["actual"]["operationalInterpretation"]["effectiveMeaningDigest"]!=
                next["observations"][0]["actual"]["operationalInterpretation"]["effectiveMeaningDigest"]{return Ok(None)}
        if prior["state"]=="supported"&&prior["observations"][0]["association"]=="exact-native-theme-refinement-field"&&
            prior["observations"][0]["actual"]["sharedRuleDigest"]!=next["observations"][0]["actual"]["sharedRuleDigest"]{return Ok(None)}
        if prior["state"]=="supported"&&prior["observations"][0]["association"]=="exact-authored-motion-driver-readback"&&
            prior["observations"][0]["actual"]["sourceLawDigest"]!=next["observations"][0]["actual"]["sourceLawDigest"]{return Ok(None)}
        if prior["state"]=="supported"&&prior["observations"][0]["association"]=="exact-acquired-joint-representation"&&
            prior["observations"][0]["requestedBindingDigest"]!=next["observations"][0]["requestedBindingDigest"]{return Ok(None)}
        if prior["observations"][0]["association"]=="exact-native-written-methodology-witness"{
            let before=&prior["observations"][0]["actual"];let after=&next["observations"][0]["actual"];
            if prior["state"]=="supported"&&before["policyDigest"]!=after["policyDigest"]{return Ok(None)}
            if prior["state"]=="contradicted"&&before["protectedNonimplicatedRules"].as_object().is_some_and(|rules|
                rules.iter().any(|(id,digest)|after["ruleDigests"].get(id)!=Some(digest))){return Ok(None)}
        }
        if prior["state"]=="supported"&&prior["observations"][0]["association"]=="exact-acquired-cross-modal-projection-representation"&&
            prior["observations"][0]["requestedComparison"]!=next["observations"][0]["requestedComparison"]{return Ok(None)}
        if prior["state"]=="supported"&&prior["observations"][0]["association"]=="exact-acquired-cross-original-representation"&&
            prior["observations"][0]["requestedLiteral"]!=next["observations"][0]["requestedLiteral"]{return Ok(None)}
        if prior["state"]=="supported"&&prior["observations"][0]["association"]=="exact-acquired-conditional-acoustic-comparison"&&
            (prior["observations"][0]["requestedComparison"]!=next["observations"][0]["requestedComparison"]||prior["observations"][0]["actual"]!=next["observations"][0]["actual"]){return Ok(None)}
        if prior["state"]=="supported"&&prior["observations"][0]["association"]=="exact-acquired-structural-analogy-representation"&&
            prior["observations"][0]["requestedExampleDigests"]!=next["observations"][0]["requestedExampleDigests"]{return Ok(None)}
        if prior["state"]=="supported"&&matches!(prior["observations"][0]["association"].as_str(),Some("exact-catalog-binding"|"exact-catalog-program-contract"))&&
            (prior["observations"][0]["actual"]["requested"]!=next["observations"][0]["actual"]["requested"]||
                prior["observations"][0]["actual"]["expectedContractDigest"]!=next["observations"][0]["actual"]["expectedContractDigest"]){
            return Ok(None)
        }
        if prior["exactSourceContradiction"]==true&&next["state"]=="supported"&&
            next["observations"].as_array().is_some_and(|a|!a.is_empty()&&a.iter().all(|r|matches!(r["association"].as_str(),
                Some("exact-region-reference"|"exact-acoustic-interval-reference"|"exact-text-source-window-reference"|"exact-catalog-binding"|"exact-catalog-program-contract"|
                    "exact-frozen-theme-selection"|"native-theme-version-resolution"|"exact-acquired-joint-representation"|"exact-acquired-cross-original-representation"|"exact-acquired-cross-modal-projection-representation"|"exact-native-written-methodology-witness"|"exact-acquired-artist-pulse-representation"|"exact-authored-motion-driver-readback"|"exact-native-theme-refinement-field")))){repaired+=1}
        if prior["state"]!="contradicted"&&next["state"]=="contradicted"{return Ok(None)}
    }
    let first_bad=a["recoverableContradicted"].as_u64().unwrap_or(0);let second_bad=z["recoverableContradicted"].as_u64().unwrap_or(u64::MAX);
    if repaired==0||second_bad>=first_bad||z["conflicting"].as_u64().unwrap_or(u64::MAX)>a["conflicting"].as_u64().unwrap_or(0){
        return Ok(None)
    }
    Ok(Some(repaired))
}
pub(crate) fn choose(original:&Value,revised:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let a=&original["bounded_search"]["sourceGrounding"];let z=&revised["bounded_search"]["sourceGrounding"];
    if revised["complete"]!=true||revised["values"].as_array().is_none_or(|v|v.len()!=1){return Ok(original.clone())}
    let Some(repaired)=source_repair_count(a,z,b,c)?else{return Ok(original.clone())};
    let mut result=revised.clone();
    result["values"][0]["composition"]=json!({"state":"source-grounding-recovery","unresolvedAttempt":a,
        "repairedClaims":repaired,"priorComposition":original["values"][0]["composition"],"independentlyAccepted":false,"canonicalWrite":false});
    Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    fn context(ambiguous:bool)->Value{
        let root="original-pin";
        let region=|id:&str,rect:[u64;4],name:&str|json!({
            "complete":true,"scope":{"regionId":id,"encodedRasterRect":rect,"sourceWidth":100,"sourceHeight":80},
            "alternatives":[{"value":{"object":name},"searchComplete":true,"independentlyAccepted":false}]
        });
        let mut windows=vec![region("r/0",[0,0,40,40],"figure"),region("r/1",[60,0,100,40],"table")];
        if ambiguous{windows.push(region("r/2",[0,40,40,80],"figure"));}
        json!({"task":{"evidence":[{"root":root,"native":{"observations":[{"width":100,"height":80}],
            "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"image",
            "independentlyAccepted":false,"windows":windows}}}]}})
    }
    fn decoded(relation:Value)->Result<Value>{
        let candidate=json!({"assertions":[],"content":{},"data":{"theme":{"shared":relation}},
            "derivative":"K03","discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
        Ok(json!({"complete":true,"values":[{"value":creator_tree::type_proposal(&candidate)?}]}))
    }
    fn budget()->Budget{Budget::new(64*1024*1024,10_000_000)}
    #[test] fn exact_source_contradiction_can_be_corrected_without_answer_key()->Result<()>{
        let c=AtomicBool::new(false);let scene=context(false);
        let wrong=ground(&decoded(json!({"sourceRoot":"original-pin","relationship":"right-of","roles":["r/0","r/1"]}))?,&scene,&mut budget(),&c)?;
        let fixed=ground(&decoded(json!({"sourceRoot":"original-pin","relationship":"left-of","roles":["r/0","r/1"]}))?,&scene,&mut budget(),&c)?;
        assert_eq!(wrong["bounded_search"]["sourceGrounding"]["recoverableContradicted"],1);
        assert_eq!(fixed["bounded_search"]["sourceGrounding"]["supported"],1);
        let chosen=choose(&wrong,&fixed,&mut budget(),&c)?;
        assert_eq!(chosen["values"][0]["composition"]["repairedClaims"],1);
        assert_eq!(chosen["values"][0]["composition"]["canonicalWrite"],false);
        let dropped=ground(&decoded(json!({}))?,&scene,&mut budget(),&c)?;
        assert_eq!(choose(&wrong,&dropped,&mut budget(),&c)?,wrong);
        Ok(())
    }
    #[test] fn learned_label_relationship_is_conditional_not_canonical_or_recoverable()->Result<()>{
        let c=AtomicBool::new(false);
        let d=decoded(json!({"relationship":"right-of","roles":["figure","table"]}))?;
        let got=ground(&d,&context(false),&mut budget(),&c)?;
        assert_eq!(got["bounded_search"]["sourceGrounding"]["contradicted"],1);
        assert_eq!(got["bounded_search"]["sourceGrounding"]["recoverableContradicted"],0);
        assert_eq!(got["bounded_search"]["sourceGrounding"]["claims"][0]["observations"][0]["association"],"provisional-agreed-label");
        let ambiguous=ground(&d,&context(true),&mut budget(),&c)?;
        assert_eq!(ambiguous["bounded_search"]["sourceGrounding"]["unresolved"],1);
        Ok(())
    }
    #[test] fn mismatched_original_extent_cannot_support_a_relation()->Result<()>{
        let c=AtomicBool::new(false);let mut scene=context(false);
        scene["task"]["evidence"][0]["native"]["observations"][0]["width"]=json!(99);
        let got=ground(&decoded(json!({"sourceRoot":"original-pin","relationship":"left-of","roles":["r/0","r/1"]}))?,&scene,&mut budget(),&c)?;
        assert_eq!(got["bounded_search"]["sourceGrounding"]["supported"],0);
        assert_eq!(got["bounded_search"]["sourceGrounding"]["applicable"],false);
        Ok(())
    }
    #[test] fn partial_original_course_corrects_only_independently_observed_source_relation()->Result<()>{
        use sha2::{Digest,Sha256};
        let stop=AtomicBool::new(false);let raw="雪 then 岩";
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let mut source=json!({"task":{"evidence":[{"root":root,"sha256":root,"bytes":raw.len(),"rightsReceipt":"ordinary-original",
            "native":{"observations":[{"selection":{"text":raw}}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1",
            "sourceSha256":root,"modality":"text","independentlyAccepted":false,"windows":[
                {"complete":false,"scope":{"startByte":0,"endByte":3}},{"complete":false,"scope":{"startByte":9,"endByte":12}}]}}}]}});
        let candidate=json!({"assertions":[],"content":{},"data":{"theme":{"unknown":"unverified invention","sourceOrder":{
            "sourceRoot":root,"predicate":"after","roles":["w/0","w/1"],"basis":"exact-source-byte-order","claim":"not accepted"},
            "unscoped":{"sourceRoot":root,"predicate":"after","roles":["w/0","w/1"]}}},
            "derivative":"K03","discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
        let tree=creator_tree::type_proposal(&candidate)?;
        let (corrected,paths)=partial_relation_targets(&tree,&source,&mut budget(),&stop)?.unwrap();
        let material=creator_tree::materialize_proposal(&corrected)?;
        let mut expected=candidate.clone();expected["data"]["theme"]["sourceOrder"]["predicate"]=json!("before");
        assert_eq!(material,expected);
        assert_eq!(paths,BTreeSet::from(["/data/theme/sourceOrder/basis".to_owned(),"/data/theme/sourceOrder/predicate".to_owned()]));
        // A contradictory original, missing scope or duplicate observation
        // does not become an independently confirmed learning target.
        let original=source["task"]["evidence"][0].clone();
        source["task"]["evidence"].as_array_mut().unwrap().push(original);
        assert!(partial_relation_targets(&tree,&source,&mut budget(),&stop)?.is_none());
        source["task"]["evidence"].as_array_mut().unwrap().pop();
        source["task"]["evidence"][0]["native"]["observations"][0]["selection"]["text"]=json!("different");
        assert!(partial_relation_targets(&tree,&source,&mut budget(),&stop)?.is_none());
        Ok(())
    }
    #[test] fn text_window_relation_repairs_original_order_not_narrative_time()->Result<()>{
        use sha2::{Digest,Sha256};
        let c=AtomicBool::new(false);let raw="雪 then 岩";let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let source=json!({"task":{"evidence":[{"root":root,"sha256":root,"bytes":raw.len(),"native":{
            "observations":[{"selection":{"text":raw}}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
                "windows":[{"scope":{"startByte":0,"endByte":3}},{"scope":{"startByte":9,"endByte":12}}]}}}]}});
        let relation=|predicate:&str|json!({"sourceRoot":root,"predicate":predicate,"roles":["w/0","w/1"]});
        let wrong=ground(&decoded(relation("after"))?,&source,&mut budget(),&c)?;
        let correct=ground(&decoded(relation("before"))?,&source,&mut budget(),&c)?;
        assert_eq!(wrong["bounded_search"]["sourceGrounding"]["recoverableContradicted"],1);
        assert_eq!(correct["bounded_search"]["sourceGrounding"]["claims"][0]["observations"][0]["basis"],"original-presentation-order-not-event-order");
        assert_eq!(choose(&wrong,&correct,&mut budget(),&c)?["values"][0]["composition"]["repairedClaims"],1);
        let mut bad=source.clone();bad["task"]["evidence"][0]["native"]["observations"][0]["selection"]["text"]=json!("bad");
        let invalid=ground(&decoded(relation("before"))?,&bad,&mut budget(),&c)?;
        assert_eq!(invalid["bounded_search"]["sourceGrounding"]["supported"],0);
        Ok(())
    }
    #[test] fn exact_source_joint_binding_repair_cannot_invent_cross_alternative_combinations()->Result<()>{
        use sha2::{Digest,Sha256};
        let c=AtomicBool::new(false);let raw="雪 then 岩";let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let window=|activity:&str,direction:&str|json!({"complete":true,"scope":{"startByte":0,"endByte":raw.len()},
            "alternatives":[{"value":{"events":[{"entity":"雪","activity":activity,"direction":direction}]},"searchComplete":true,"independentlyAccepted":false,
                "literalSupport":[{"path":"/events/0/entity","startByte":0,"endByte":3}]}]});
        let source=json!({"task":{"evidence":[{"root":root,"sha256":root,"bytes":raw.len(),"native":{
            "observations":[{"selection":{"text":raw}}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
                "windows":[window("melts","down"),window("settles","across")]}}}]}});
        let proposal=|activity:&str,direction:&str|json!({"basis":"same-original-anchor-occurrence-in-acquired-object-role","role":["field:events","array-item"],"sourceRoot":root,
            "anchorField":"entity","originalByteSpan":[0,3],"jointFields":{"entity":"雪","activity":activity,"direction":direction}});
        let wrong=ground(&decoded(proposal("melts","across"))?,&source,&mut budget(),&c)?;
        let fixed=ground(&decoded(proposal("melts","down"))?,&source,&mut budget(),&c)?;
        assert_eq!(wrong["bounded_search"]["sourceGrounding"]["recoverableContradicted"],1);
        assert_eq!(fixed["bounded_search"]["sourceGrounding"]["supported"],1);
        assert_eq!(choose(&wrong,&fixed,&mut budget(),&c)?["values"][0]["composition"]["repairedClaims"],1);
        let mut shifted=proposal("melts","down");shifted["originalByteSpan"]=json!([9,12]);
        let other=ground(&decoded(shifted)?,&source,&mut budget(),&c)?;
        assert_eq!(choose(&wrong,&other,&mut budget(),&c)?,wrong);
        let plain=ground(&decoded(json!({"entity":"雪","activity":"melts","direction":"across"}))?,&source,&mut budget(),&c)?;
        assert_eq!(plain["bounded_search"]["sourceGrounding"]["recoverableContradicted"],0);
        Ok(())
    }
    #[test] fn exact_acoustic_claim_repair_preserves_the_measured_metric()->Result<()>{
        let c=AtomicBool::new(false);
        let source=json!({"task":{"evidence":[{"root":"audio-pin","native":{"observations":[{
            "schema":"asterion.creator-acoustic-observation/1","frames":60,"sampleRate":1000,"channels":1,
            "intervals":[{"frames":30,"rms":0.1,"peak":0.2,"meanAbsoluteDifference":0.01,"zeroCrossings":3},
                         {"frames":30,"rms":0.7,"peak":0.8,"meanAbsoluteDifference":0.2,"zeroCrossings":5}]
        }]}}]}});
        let relation=|predicate:&str,metric:&str|json!({"sourceRoot":"audio-pin","predicate":predicate,"metric":metric,"roles":["a/0","a/1"]});
        let wrong=ground(&decoded(relation("greater-than","rms"))?,&source,&mut budget(),&c)?;
        let fixed=ground(&decoded(relation("less-than","rms"))?,&source,&mut budget(),&c)?;
        assert_eq!(wrong["bounded_search"]["sourceGrounding"]["recoverableContradicted"],1);
        assert_eq!(fixed["bounded_search"]["sourceGrounding"]["supported"],1);
        assert_eq!(choose(&wrong,&fixed,&mut budget(),&c)?["values"][0]["composition"]["repairedClaims"],1);
        let other_metric=ground(&decoded(relation("less-than","peak"))?,&source,&mut budget(),&c)?;
        assert_eq!(choose(&wrong,&other_metric,&mut budget(),&c)?,wrong);
        Ok(())
    }

    #[test]fn incomplete_cross_original_bridge_completes_only_independent_literal_and_address()->Result<()>{
        use sha2::{Sha256,Digest};
        let stop=AtomicBool::new(false);
        let source=|text:&str,subject:&str,object:&str,group:&str|{
            let root=format!("{:x}",Sha256::digest(text.as_bytes()));
            let field=|key:&str,literal:&str|{let a=text.find(literal).unwrap();json!({"path":format!("/relation/{key}"),"startByte":a,"endByte":a+literal.len()})};
            json!({"root":root,"sha256":root,"bytes":text.len(),"groups":[group],"rightsReceipt":"ordinary-original",
                "native":{"observations":[{"selection":{"text":text}}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1",
                "sourceSha256":root,"modality":"text","independentlyAccepted":false,"windows":[{"complete":true,
                "scope":{"startByte":0,"endByte":text.len()},"alternatives":[{"value":{"relation":{"subject":subject,"object":object}},
                "literalSupport":[field("subject",subject),field("object",object)],"searchComplete":true,"independentlyAccepted":false}]}]}}})
        };
        let one=source("雪 feeds gate","雪","gate","first");let two=source("gate alters 🌸","gate","🌸","second");
        let (a,z)=(one["root"].clone(),two["root"].clone());
        let mut context=crate::native_program::creator_semantics::structure_cross_original(json!({"task":{"evidence":[one,two]}}),&mut budget(),&stop)?;
        let decoded=decoded(json!({"basis":"same-exact-literal-in-separate-acquired-joint-records","leftRecord":{"sourceRoot":a,"recordIndex":0,"anchorField":"object"},
            "rightRecord":{"sourceRoot":z,"anchorField":"subject"},"unverifiedIdentity":"unknown"}))?;
        let tree=&decoded["values"][0]["value"];
        let (fixed,paths)=partial_bridge_targets(tree,&context,&mut budget(),&stop)?.unwrap();
        let actual=creator_tree::materialize_proposal(&fixed)?;
        assert_eq!(actual["data"]["theme"]["shared"]["literal"],"gate");
        assert_eq!(actual["data"]["theme"]["shared"]["rightRecord"]["recordIndex"],0);
        assert_eq!(actual["data"]["theme"]["shared"]["unverifiedIdentity"],"unknown");
        assert_eq!(paths,BTreeSet::from(["/data/theme/shared/literal".to_owned(),"/data/theme/shared/rightRecord/recordIndex".to_owned()]));
        let result=ground_cross_original(&decoded,&context,&mut budget(),&stop)?;
        assert_eq!(result["values"][0]["preEnactmentTree"],*tree);
        assert_eq!(result["bounded_search"]["sourceGrounding"]["sourceBridgeCompletion"]["sameEntityEstablished"],false);
        // Same work lineage and changed original bytes are not additional
        // independent evidence. Missing address remains unresolved.
        context["task"]["evidence"][1]["groups"]=json!(["first"]);
        assert!(partial_bridge_targets(tree,&context,&mut budget(),&stop)?.is_none());
        context["task"]["evidence"][1]["groups"]=json!(["second"]);
        context["task"]["evidence"][1]["native"]["observations"][0]["selection"]["text"]=json!("unverified");
        assert!(partial_bridge_targets(tree,&context,&mut budget(),&stop)?.is_none());
        Ok(())
    }
    #[test]fn cross_original_witness_rederived_and_corrected_at_exact_source_addresses()->Result<()>{
        use sha2::{Sha256,Digest};
        let cancel=AtomicBool::new(false);
        let source=|text:&str,subject:&str,object:&str|{
            let root=format!("{:x}",Sha256::digest(text.as_bytes()));
            let field=|key:&str,literal:&str|{let a=text.find(literal).unwrap();json!({"path":format!("/relation/{key}"),"startByte":a,"endByte":a+literal.len()})};
            json!({"root":root,"sha256":root,"bytes":text.len(),"native":{"observations":[{"selection":{"text":text}}],
                "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
                    "windows":[{"complete":true,"scope":{"startByte":0,"endByte":text.len()},"alternatives":[
                        {"value":{"relation":{"subject":subject,"object":object}},"literalSupport":[field("subject",subject),field("object",object)],
                        "searchComplete":true,"independentlyAccepted":false}]}]}}})
        };
        let one=source("雪 feeds gate","雪","gate");let two=source("gate alters 🌸","gate","🌸");
        let left=json!({"sourceRoot":one["root"],"recordIndex":0,"anchorField":"object"});let right=json!({"sourceRoot":two["root"],"recordIndex":0,"anchorField":"subject"});
        let mut b=Budget::new(64*1024*1024,10_000_000);
        let mut context=crate::native_program::creator_semantics::structure_cross_original(json!({"task":{"evidence":[one,two]}}),&mut b,&cancel)?;
        let actual_context=context.clone();
        // A forged cached bridge graph cannot trick source readback.
        context["task"]["crossOriginalRelationHypotheses"]["bridgeGroups"]=json!([{"literal":"fiction"}]);
        let make=|literal:&str|json!({"data":{"witness":{"basis":"same-exact-literal-in-separate-acquired-joint-records","leftRecord":left,"rightRecord":right,"literal":literal}}});
        let wrong=cross_claims(&make("fiction"),&context,&mut b,&cancel)?;
        assert_eq!(wrong[0]["state"],"contradicted");assert_eq!(wrong[0]["exactSourceContradiction"],true);
        let right=cross_claims(&make("gate"),&context,&mut b,&cancel)?;
        assert_eq!(right[0]["state"],"supported");assert_eq!(right[0]["observations"][0]["sameEntityEstablished"],false);
        // Compact reconciliation learns only the independently measured
        // disputed literal. Unrelated learned fields remain unsupervised.
        let mut raw=json!({"assertions":[],"content":{},"data":make("gate")["data"],"derivative":"K03","discovery":{},
            "exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
        raw["data"]["unrelated"]=json!("unqualified model value");
        let mut final_value=raw.clone();final_value["data"]["unrelated"]=json!("retained owner value");
        let mut compact=actual_context.clone();
        for source in compact["task"]["evidence"].as_array_mut().unwrap(){source["native"]=json!({"projectionOnly":true});}
        let tree=creator_tree::type_proposal(&raw)?;
        let row=json!({"compactCrossSourceTeaching":{"tree":tree,"context":compact},
            "composition":{"state":"compact-cross-source-learned-recovery","coherentSourceContentPreserved":true,
                "fullOriginalGroundingRequired":true,"allDisputedGroupsCovered":true,"resolvedDisputedPaths":["/data/witness/literal"],
                "actualLearnedContextDigest":crate::operative::digest("creator-cross-view-context/1",&compact)?}});
        let mut budget=Budget::new(64<<20,30_000_000);
        let reopen=crate::native_program::creator_cross_source_teaching::acquire(&row,&final_value,&actual_context,&json!({"claims":right}),&mut budget,&cancel)?.unwrap();
        assert_eq!(reopen["confirmed"],json!({"/data/witness/literal":"gate"}));
        assert_eq!(reopen["originalRows"].as_array().unwrap().len(),2);
        let admitted=crate::native_program::creator_cross_source_teaching::verify(&tree,&compact,&reopen,&mut budget,&cancel)?;
        assert_eq!(admitted,BTreeSet::from(["/data/witness/literal".to_owned()]));
        let mut changed=reopen;changed["originalRows"][0]["native"]["observations"][0]["selection"]["text"]=json!("forged original");
        assert!(crate::native_program::creator_cross_source_teaching::verify(&tree,&compact,&changed,&mut budget,&cancel).is_err());
        let report=|claims:Vec<Value>,bad:u64|json!({"complete":true,"values":[{"value":{}}],"bounded_search":{"sourceGrounding":{"claims":claims,"recoverableContradicted":bad,"conflicting":0}}});
        assert_eq!(choose(&report(wrong,1),&report(right,0),&mut b,&cancel)?["values"][0]["composition"]["repairedClaims"],1);
        Ok(())
    }

    #[test]fn character_candidate_readback_measures_exact_field_match_not_identity_or_truth()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let source=json!({"state":"conditional-acquired-role-holdout","withheldOriginal":"new","fitOriginals":["a","b"],
            "roles":[{"role":"/equipment","fitPrediction":"pendant","holdoutValue":"pendant","fitSupportCount":2,"state":"agrees"},
                {"role":"/brooch","fitPrediction":"silver","holdoutValue":"gold","fitSupportCount":2,"state":"differs"},
                {"role":"/costume","fitPrediction":"coat","holdoutValue":"cape","fitSupportCount":1,"state":"differs"}]});
        let candidate=json!({"derivative":"K01","data":{"character":{"features":{"equipment":"pendant","brooch":"silver"},
            "identity":{"costume":"cloak"},"attributes":{"costume":"cape"}}}});
        let receipt=character_reference_evaluation(&candidate,&source,&mut b,&cancel)?;
        assert_eq!(receipt["fitPredictionMatches"],2);assert_eq!(receipt["withheldProjectionMatches"],1);
        assert_eq!(receipt["bothMatches"],1);assert_eq!(receipt["unresolvedRoleMappings"],1);
        assert_eq!(receipt["sameIdentityEstablished"],false);assert_eq!(receipt["fullDecoderHadAllOriginals"],true);
        Ok(())
    }
    #[test]fn correcting_a_duplicate_theme_cannot_replace_the_other_supported_interpretation()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let claim=|id:&str,state:&str,digest:&str|json!({"path":format!("/versions/{id}/composition"),"sourceRoot":"source",
            "left":id,"right":"selected-typed-role-graph","predicate":"realizes-selected-K02-interpretation","state":state,
            "exactSourceContradiction":state=="contradicted","observations":[{"association":"exact-frozen-theme-selection",
                "actual":{"effectiveAlternativeComparison":{},"operationalInterpretation":{"effectiveMeaningDigest":digest}}}]});
        let report=|claims:Vec<Value>,bad:u64|json!({"complete":true,"values":[{"value":{}}],"bounded_search":{"sourceGrounding":{"claims":claims,"recoverableContradicted":bad,"conflicting":0}}});
        let original=report(vec![claim("a","supported","x"),claim("b","contradicted","x")],1);
        let lost=report(vec![claim("a","supported","y"),claim("b","supported","z")],0);
        let kept=report(vec![claim("a","supported","x"),claim("b","supported","z")],0);
        assert_eq!(choose(&original,&lost,&mut b,&cancel)?,original);
        assert_eq!(choose(&original,&kept,&mut b,&cancel)?["values"][0]["composition"]["repairedClaims"],1);
        Ok(())
    }

    #[test]fn multimodal_actual_projection_conflict_and_repair_without_identity_assumption()->Result<()>{
        use sha2::{Sha256,Digest};
        let cancel=AtomicBool::new(false);let raw="雪 stands left of gate";
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let gate=raw.find("gate").unwrap();
        let text=json!({"root":root,"sha256":root,"bytes":raw.len(),"native":{"observations":[{"selection":{"text":raw}}],
            "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
                "windows":[{"complete":true,"scope":{"startByte":0,"endByte":raw.len()},"alternatives":[
                    {"value":{"subject":"雪","predicate":"left-of","object":"gate"},
                    "literalSupport":[{"path":"/subject","startByte":0,"endByte":3},{"path":"/object","startByte":gate,"endByte":gate+4}],
                    "searchComplete":true,"independentlyAccepted":false}]}]}}});
        let image=|root:&str,reverse:bool,ambiguous:bool|{
            let region=|id:&str,rect:[u64;4],label:&str|json!({"complete":true,"scope":{"regionId":id,"encodedRasterRect":rect,"sourceWidth":100,"sourceHeight":80},
                "alternatives":[{"value":{"entity":label},"searchComplete":true,"independentlyAccepted":false}]});
            let a=[0,5,20,20];let z=[70,5,90,20];
            let mut windows=vec![region("r/0",if reverse{z}else{a},"雪"),region("r/1",if reverse{a}else{z},"gate")];
            if ambiguous{windows.push(region("r/2",[30,40,44,55],"雪"));}
            json!({"root":root,"native":{"observations":[{"width":100,"height":80}],
                "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"image","independentlyAccepted":false,"windows":windows}}})
        };
        let mut b=Budget::new(64*1024*1024,10_000_000);
        let context=json!({"task":{"evidence":[text,image("view-a",false,false),image("view-b",true,false),image("view-c",false,true)]}});
        let old=crate::native_program::creator_semantics::structure_cross_original(context.clone(),&mut b,&cancel)?;
        assert!(old["task"].get("multimodalSpatialHypotheses").is_none());
        let mut new=crate::native_program::creator_semantics::structure_multimodal(context,&mut b,&cancel)?;
        let graph=&new["task"]["multimodalSpatialHypotheses"]["relations"];
        assert_eq!(graph.as_array().unwrap().len(),1);assert_eq!(graph[0]["state"],"conflicting-projections");
        let observations=graph[0]["imageComparisons"].as_array().unwrap();
        assert_eq!(observations.len(),3);
        assert_eq!(observations[0]["comparison"],"compatible-projection");
        assert_eq!(observations[1]["comparison"],"opposite-projection");
        assert_eq!(observations[2]["comparison"],"unresolved-projection");
        assert!(observations.iter().all(|o|o["sameSceneEstablished"]==false));
        // Forgery of the derived context cannot contaminate readback.
        new["task"]["multimodalSpatialHypotheses"]["relations"][0]["imageComparisons"][1]["comparison"]=json!("compatible-projection");
        let make=|comparison:&str|json!({"data":{"witness":{"basis":"conditional-acquired-label-association-and-measured-raster-geometry",
            "textSourceRoot":root,"textRecordIndex":0,"imageSourceRoot":"view-b","comparison":comparison}}});
        let wrong=multimodal_claims(&make("compatible-projection"),&new,&mut b,&cancel)?;
        assert_eq!(wrong[0]["state"],"contradicted");
        let right=multimodal_claims(&make("opposite-projection"),&new,&mut b,&cancel)?;
        assert_eq!(right[0]["state"],"supported");
        let report=|claims:Vec<Value>,bad:u64|json!({"complete":true,"values":[{"value":{}}],"bounded_search":{"sourceGrounding":{"claims":claims,"recoverableContradicted":bad,"conflicting":0}}});
        assert_eq!(choose(&report(wrong,1),&report(right,0),&mut b,&cancel)?["values"][0]["composition"]["repairedClaims"],1);
        Ok(())
    }

}
