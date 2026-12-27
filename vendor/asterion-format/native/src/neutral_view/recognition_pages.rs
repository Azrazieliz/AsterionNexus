//! Bounded inspection of the actual E08 evidence resources. The result owns
//! their index; neither an arbitrary resource handle nor a caller-supplied
//! candidate list can become recognition evidence through this interface.
use super::*;
use sha2::{Digest as HashDigest,Sha256};

fn exact_index(part:&str)->Result<usize>{let index=part.parse::<usize>()?;
    if index.to_string()!=part{return Err("E_TYPE: canonical evidence page index".into());}Ok(index)}
fn descriptor<'a>(native:&'a Value,path:&str)->Result<(&'a Value,usize,&'static str)>{
    let parts=path.split('/').collect::<Vec<_>>();
    let(reading,kind)=match parts.as_slice(){
        ["","interpretations",reading,"partitions","alternativePages",page]=>{exact_index(page)?;(exact_index(reading)?,"subject-partitions")},
        ["","interpretations",reading,"identifications",subject,"candidatePages",page]=>{exact_index(subject)?;exact_index(page)?;(exact_index(reading)?,"candidate-comparisons")},
        _=>return Err("E_SCOPE: exact result-owned recognition evidence page required".into()),
    };
    let page=native.pointer(path).ok_or("E_REFERENT: retained recognition page")?;
    if page["kind"]!=kind||page["selection"]["reading"].as_u64()!=Some(reading as u64)||page["mime"]!="application/json"{
        return Err("E_INTEGRITY: recognition page index scope".into());}
    if kind=="candidate-comparisons"{let subject=exact_index(parts[4])?;
        if page["selection"]["subject"]!=native["interpretations"][reading]["identifications"][subject]["subject"]{
            return Err("E_INTEGRITY: comparison page belongs to another observed subject".into());}}
    Ok((page,reading,kind))
}
fn validate(native:&Value,page:&Value,value:&Value,kind:&str)->Result<()>{
    if value["schema"]!="asterion.recognition-evidence-page/1"||value["kind"]!=kind||value["scope"]!=page["scope"]||
        value["selection"]!=page["selection"]||value["source"]!=native["source"]{
        return Err("E_INTEGRITY: actual recognition page differs from its result-owned source and scope".into());}
    if crate::operative::digest("owned-recognition-page-content/1",value)?!=page["contentDigest"]{
        return Err("E_INTEGRITY: actual native recognition evidence content digest".into());}
    let field=if kind=="candidate-comparisons"{"candidates"}else{"alternatives"};
    let count=value["content"][field].as_array().ok_or("E_TYPE: actual complete recognition page rows")?.len()as u64;
    if page["selection"]["count"].as_u64()!=Some(count){return Err("E_INTEGRITY: actual recognition page coverage count".into());}Ok(())
}
pub(super) fn load(native:&Value,path:&str,grant:&media::Grant<'_>,c:&AtomicBool)->Result<Value>{
    let(page,_,kind)=descriptor(native,path)?;let resource=page["resource"].as_str().ok_or("E_TYPE: retained evidence resource identity")?;
    let info=grant.info(resource)?;let size=info["size"].as_u64().ok_or("E_TYPE: actual recognition page byte extent")?;
    if info["sha256"]!=page["sha256"]||info["mime"]!=page["mime"]{return Err("E_INTEGRITY: retained recognition page resource metadata".into());}
    let workspace=size.checked_mul(200).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: decoded recognition page memory")?;
    if workspace>grant.memory(){return Err("E_RESOURCE_EXHAUSTED: the active recognition evidence page exceeds the native view grant".into());}
    let bytes=grant.all(resource,usize::try_from(size)?,c)?;let _bytes=grant.hold(size+256)?;
    let _tree=grant.hold(size.checked_mul(192).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: evidence page tree")?)?;
    let mut hash=Sha256::new();for chunk in bytes.chunks(65536){check(c)?;grant.charge(chunk.len()as u64*4+1)?;hash.update(chunk);}
    if format!("{:x}",hash.finalize())!=page["sha256"]{return Err("E_INTEGRITY: recognition page actual byte hash".into());}
    struct Reader<'a,'b,'c>{bytes:&'a[u8],offset:usize,grant:&'b media::Grant<'c>,cancel:&'a AtomicBool}
    impl std::io::Read for Reader<'_, '_, '_>{fn read(&mut self,out:&mut[u8])->std::io::Result<usize>{
        check(self.cancel).map_err(|error|std::io::Error::other(error.to_string()))?;let n=out.len().min(4096).min(self.bytes.len()-self.offset);
        self.grant.charge(n as u64+1).map_err(|error|std::io::Error::other(error.to_string()))?;
        out[..n].copy_from_slice(&self.bytes[self.offset..self.offset+n]);self.offset+=n;Ok(n)
    }}
    let value:crate::owned_json::StrictValue=serde_json::from_reader(Reader{bytes:&bytes,offset:0,grant,cancel:c})?;
    grant.charge(size.checked_mul(8).ok_or("E_LIMIT: recognition page integrity work")?)?;validate(native,page,&value.0,kind)?;Ok(value.0)
}
fn pointer<'a>(page:&'a Value,path:&str)->Result<&'a Value>{
    if path!="/content"&&!path.starts_with("/content/"){return Err("E_SCOPE: exact retained recognition content selector".into());}
    page.pointer(path).ok_or_else(||"E_REFERENT: exact retained recognition content path".into())
}
pub(super) fn open(snapshot:&Value,id:&str,path:&str)->Value{
    let mut q=action(snapshot,"viewRecognitionEvidence");q["object"]=json!(id);q["pagePath"]=json!(path);q["pointer"]=json!("/content");q
}
/// Preserve only exact source groups present in *every* complete reading and
/// partition. No equivalence based solely on a shared character label: two
/// instances of one character may have different regions and masks.
fn paired_groups<'a>(alternative:&'a Value,source:&Value)->Result<std::collections::BTreeMap<&'a str,(&'a Value,&'a Value)>>{
    use std::collections::{BTreeMap,BTreeSet};
    let subjects=alternative["subjects"].as_array().ok_or("E_TYPE: actual partition subjects")?;
    let decisions=alternative["identifications"].as_array().ok_or("E_TYPE: actual partition decisions")?;
    if subjects.len()!=decisions.len(){return Err("E_INTEGRITY: incomplete partition decisions".into());}
    let mut by_subject=BTreeMap::new();
    for row in decisions{
        let id=row["subject"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: partition decision subject")?;
        if row["canonical_write"]!=false||by_subject.insert(id,row).is_some(){
            return Err("E_INTEGRITY: duplicate or writing partition decision".into());
        }
    }
    let mut used=BTreeSet::new();let mut regions=BTreeSet::new();
    let mut out=BTreeMap::new();
    for group in subjects{
        let id=group["identity"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual group identity")?;
        let members=group["regions"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual group regions")?;
        let mask=group["mask"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual group mask")?;
        if group["source"]!=*source||group["canonicalWrite"]!=false||!used.insert(id)||
            !mask.iter().all(Value::is_boolean){return Err("E_INTEGRITY: partition group scope or mask".into());}
        for region in members{if !regions.insert(region.as_u64().ok_or("E_TYPE: observed region index")?){
            return Err("E_INTEGRITY: overlapping or repeated partition regions".into());
        }}
        let decision=by_subject.get(id).ok_or("E_INTEGRITY: absent matching partition decision")?;
        out.insert(id,(group,*decision));
    }
    Ok(out)
}

fn agree(group:&Value,decision:&Value,pairs:&std::collections::BTreeMap<&str,(&Value,&Value)>)->bool{
    group["identity"].as_str().and_then(|id|pairs.get(id)).is_some_and(|(g,d)|*g==group&&*d==decision)
}

/// Read-only reduction of already-authenticated retained pages. Do not rank
/// the alternatives, drop unresolved members, or invent an identity score.
/// The common group remains a local observation, never authority to file the
/// whole original. A resource interruption produces no partial consensus.
fn partition_consensus(native:&Value,id:&str,snapshot:&Value,grant:&media::Grant<'_>,c:&AtomicBool)->Result<Value>{
    use std::collections::{BTreeMap,BTreeSet};
    if native["canonical_write"]!=false||native["traversalComplete"]!=true||
        native["correction"]["decoderComplete"]!=true{
        return Err("E_INCOMPLETE: complete decoded E08 interpretation required".into());
    }
    let source=&native["source"];
    let readings=native["interpretations"].as_array().filter(|r|!r.is_empty()).ok_or("E_INCOMPLETE: actual E08 readings")?;
    let mut stable=BTreeMap::<String,(Value,Value,media::MemoryScope<'_>)>::new();
    let mut reviewed=0u64;
    let mut absorb=|alternative:&Value,expected:&BTreeSet<u64>|->Result<()>{
        check(c)?;let footprint=value_memory(&[alternative])?;
        // Account for validation, exact-value agreement and retention under
        // the existing work and memory admission rather than a new cap.
        grant.charge(footprint.checked_mul(2).ok_or("E_LIMIT: consensus validation")?.div_ceil(16)+1)?;
        let groups=alternative["subjects"].as_array().ok_or("E_TYPE: actual partition subjects")?;
        let count=groups.iter().try_fold(0u64,|sum,g|{
            sum.checked_add(g["regions"].as_array().ok_or("E_TYPE: actual group regions")?.len()as u64)
                .ok_or("E_LIMIT: consensus region count")
        })?;
        let index_bytes=(groups.len()as u64).checked_mul(384).and_then(|n|n.checked_add(count.checked_mul(96)?))
            .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: consensus indexing")?;
        let _scratch=grant.hold(index_bytes)?;
        let pairs=paired_groups(alternative,source)?;
        let actual=pairs.values().flat_map(|(group,_)|group["regions"].as_array().into_iter().flatten().filter_map(Value::as_u64))
            .collect::<BTreeSet<_>>();
        if &actual!=expected{return Err("E_INTEGRITY: partition does not cover every observed region".into());}
        if reviewed==0{
            for (key,(group,decision)) in pairs {
                let memory=value_memory(&[group,decision])?.checked_add(key.len()as u64+256).ok_or("E_LIMIT: stable group evidence")?;
                let hold=grant.hold(memory)?;
                stable.insert(key.to_owned(),(group.clone(),decision.clone(),hold));
            }
        }else{
            stable.retain(|_,(group,decision,_)|agree(group,decision,&pairs));
        }
        reviewed=reviewed.checked_add(1).ok_or("E_LIMIT: consensus alternatives")?;
        Ok(())
    };
    for (reading,row) in readings.iter().enumerate(){
        check(c)?;let partition=&row["partitions"];
        let observed=row["subjects"].as_array().ok_or("E_TYPE: actual reading subjects")?;
        let _regions=grant.hold((observed.len()as u64).checked_mul(64).ok_or("E_LIMIT: reading region index")?)?;
        let expected=observed.iter().map(|subject|subject["region"].as_u64().ok_or("E_TYPE: actual region subject")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        if expected.len()!=observed.len(){return Err("E_INTEGRITY: duplicate observed region".into());}
        if partition["complete"]!=true||partition["canonicalWrite"]!=false{return Err("E_INCOMPLETE: all actual partitions required".into());}
        if partition["alternativeStorage"]=="actual-native-evidence-pages/1"{
            let count=partition["alternativeCount"].as_u64().filter(|v|*v>0).ok_or("E_INCOMPLETE: retained partition count")?;
            let pages=partition["alternativePages"].as_array().filter(|v|!v.is_empty()).ok_or("E_INCOMPLETE: retained partition pages")?;
            let mut cursor=0u64;
            for (page_index,descriptor) in pages.iter().enumerate(){
                check(c)?;
                let selection=&descriptor["selection"];
                let rows=selection["count"].as_u64().filter(|v|*v>0).ok_or("E_INTEGRITY: retained partition page count")?;
                if selection["ordinal"].as_u64()!=Some(page_index as u64)||selection["start"].as_u64()!=Some(cursor){
                    return Err("E_INTEGRITY: missing or repeated partition page".into());
                }
                let path=format!("/interpretations/{reading}/partitions/alternativePages/{page_index}");
                let page=load(native,&path,grant,c)?;let _hold=grant.hold(value_memory(&[&page])?)?;
                let alternatives=page["content"]["alternatives"].as_array().ok_or("E_TYPE: actual partition alternatives")?;
                // load already validates descriptor identity, source, digest and actual row count.
                if alternatives.len() as u64!=rows||page["content"]["canonicalWrite"]!=false||
                    page["content"]["calibration"]!=partition["calibration"]{
                    return Err("E_INTEGRITY: actual partition count or calibration scope".into());
                }
                for alternative in alternatives{absorb(alternative,&expected)?;}
                cursor=cursor.checked_add(rows).filter(|v|*v<=count).ok_or("E_INTEGRITY: retained partition extent")?;
            }
            if cursor!=count{return Err("E_INCOMPLETE: missing actual partition alternatives".into());}
        }else{
            let alternatives=partition["alternatives"].as_array().filter(|v|!v.is_empty()).ok_or("E_INCOMPLETE: complete inline partitions")?;
            for alternative in alternatives{absorb(alternative,&expected)?;}
        }
    }
    drop(absorb);
    let mut groups=Vec::with_capacity(stable.len());let mut decisions=Vec::with_capacity(stable.len());
    let mut retained=Vec::with_capacity(stable.len());
    // Order by actual region coordinates (not opaque digest ordering).
    let mut rows=stable.into_values().collect::<Vec<_>>();
    rows.sort_by_key(|(group,_,_)|group["regions"][0].as_u64().unwrap_or(u64::MAX));
    for (group,decision,hold) in rows{groups.push(group);decisions.push(decision);retained.push(hold);}
    let mut result=json!({"schema":"asterion.recognition-partition-consensus/1","selection":{"object":id,
        "namespace":snapshot["namespace"],"revision":snapshot["revision"]},"source":source,
        "complete":true,"readings":readings.len(),"alternatives":reviewed,
        "canonicalWrite":false,"wholeImageAuthority":false});
    result["groups"]=Value::Array(groups);result["identifications"]=Value::Array(decisions);
    drop(retained);Ok(result)
}

pub(super) fn request(_s:&NativeSession,snapshot:&Value,q:&Value,grant:&media::Grant<'_>,_held:u64,state:&mut Value,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().ok_or("E_TYPE: actual recognition result")?;let native=body(object(snapshot,id)?);
    if !identification::applicable(native){return Err("E_TYPE: retained identification result required".into());}
    if q["operation"]=="close"{state["recognitionPage"]=Value::Null;return Ok(json!({"object":id,"closed":true,"revision":snapshot["revision"]}));}
    if q["operation"]=="partitionConsensus"{return partition_consensus(native,id,snapshot,grant,c);}
    let path=q["pagePath"].as_str().ok_or("E_TYPE: actual result-owned evidence page")?;
    let page=load(native,path,grant,c)?;let _page=grant.hold(value_memory(&[&page])?)?;
    let at=q["pointer"].as_str().unwrap_or("/content");let selected=pointer(&page,at)?;let offset=q["offset"].as_u64().unwrap_or(0);
    let count=match selected{Value::Array(v)=>v.len()as u64,Value::Object(v)=>v.len()as u64,Value::String(v)=>v.chars().count()as u64,_=>1};
    if offset>count{return Err("E_RANGE: actual evidence value page offset".into());}
    let descriptor=descriptor(native,path)?.0;
    let selection=json!({"object":id,"namespace":snapshot["namespace"],"revision":snapshot["revision"],"nativePath":path,
        "evidenceResource":{"object":descriptor["resource"],"sha256":descriptor["sha256"],"pointer":at}});
    if q["operation"]=="read"{let _output=grant.hold(value_memory(&[selected])?.checked_mul(2).ok_or("E_LIMIT: recognition page read reply")?)?;
        return Ok(json!({"schema":"asterion.recognition-evidence-read/1","selection":selection,"page":descriptor,"value":selected,
            "readOnly":true,"independentAcceptance":"not conferred by inspection"}));}
    if q.get("operation").is_some_and(|v|!v.is_null()&&v!="open"){return Err("E_TYPE: explicit open, read or close evidence page operation".into());}
    state["recognitionPage"]=json!({"object":id,"revision":snapshot["revision"],"pagePath":path,"pointer":at,"offset":offset});
    state["selected"]=selection.clone();state["detailPane"]=json!("representation");state["detailScroll"]=json!(0);
    Ok(json!({"selection":selection,"page":descriptor,"entries":count,"readOnly":true}))
}
fn short(value:&Value)->String{match value{
    Value::Array(values)=>format!("{} actual entries",values.len()),Value::Object(values)=>format!("{} recorded fields",values.len()),
    Value::String(value)=>{let mut result=value.chars().take(80).collect::<String>();if result.len()<value.len(){result.push('…');}result},
    _=>value.to_string(),
}}
// Result-owned paths, not a reconstruction of another subject assignment.
// The raw fields remain inspectable below these direct Laboratory controls.
#[derive(Copy,Clone,Debug,PartialEq,Eq)]
enum PartitionPath { All, Alternative(usize), Subjects(usize), Subject(usize,usize), Decisions, Decision(usize,usize) }
fn partition_path(kind:&Value,at:&str)->Option<PartitionPath>{
    if kind!="subject-partitions"{return None;}
    let parts=at.strip_prefix("/content/alternatives")?;
    if parts.is_empty(){return Some(PartitionPath::All);}
    let mut parts=parts.strip_prefix('/')?.split('/');
    let alternative=exact_index(parts.next()?).ok()?;
    match (parts.next(),parts.next(),parts.next()) {
        (None,None,None)=>Some(PartitionPath::Alternative(alternative)),
        (Some("subjects"),None,None)=>Some(PartitionPath::Subjects(alternative)),
        (Some("subjects"),Some(subject),None)=>Some(PartitionPath::Subject(alternative,exact_index(subject).ok()?)),
        (Some("identifications"),None,None)=>Some(PartitionPath::Decisions),
        (Some("identifications"),Some(decision),None)=>Some(PartitionPath::Decision(alternative,exact_index(decision).ok()?)),
        _=>None,
    }
}
fn partition_row_label(page:&Value,at:&str,key:&str,value:&Value)->Result<Option<String>>{
    let label=match partition_path(&page["kind"],at){
        Some(PartitionPath::All)=>{
            let start=page["selection"]["start"].as_u64().ok_or("E_INTEGRITY: actual partition page start")?;
            let number=start.checked_add(u64::try_from(exact_index(key)?)?).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: actual partition ordinal")?;
            let subjects=value["subjects"].as_array().ok_or("E_INTEGRITY: actual partition subjects")?.len();
            format!("Partition {number} · {subjects} observed subjects")
        },
        Some(PartitionPath::Subjects(_))=>{
            let members=value["regions"].as_array().ok_or("E_INTEGRITY: actual subject source regions")?.len();
            let number=exact_index(key)?.checked_add(1).ok_or("E_LIMIT: actual subject ordinal")?;
            format!("Inspect subject {number} · {members} source regions")
        },
        Some(PartitionPath::Decisions)=>{
            let index=exact_index(key)?.checked_add(1).ok_or("E_LIMIT: observed decision ordinal")?;
            let identity=value["identity"].as_str().map(|text|text.chars().take(80).collect::<String>());
            format!("Identity evidence {index} · {}",identity.as_deref().unwrap_or("Unresolved"))
        },
        _=>return Ok(None),
    };
    Ok(Some(label))
}
fn partition_peer(page:&Value,at:&str,value:&Value,grant:&media::Grant<'_>,c:&AtomicBool)->Result<Option<(&'static str,String)>>{
    let (a,identity,field,key,label)=match partition_path(&page["kind"],at){
        Some(PartitionPath::Subject(a,_))=>(a,&value["identity"],"identifications","subject","Open matching identity evidence"),
        Some(PartitionPath::Decision(a,_))=>(a,&value["subject"],"subjects","identity","Open matching source overlay"),
        _=>return Ok(None),
    };
    if identity.as_str().is_none_or(str::is_empty){return Err("E_INTEGRITY: absent retained subject identity".into());}
    let rows=page["content"]["alternatives"].get(a).and_then(|partition|partition[field].as_array()).ok_or("E_INTEGRITY: actual partition peer rows")?;
    let mut found=None;
    for (i,row) in rows.iter().enumerate(){check(c)?;grant.charge(1)?;
        if &row[key]==identity{
            if found.replace(i).is_some(){return Err("E_INTEGRITY: ambiguous partition subject identity".into());}
        }
    }
    Ok(found.map(|i|(label,format!("/content/alternatives/{a}/{field}/{i}"))))
}
fn candidate_root(kind:&Value,at:&str)->bool{
    kind=="candidate-comparisons"&&at.strip_prefix("/content/candidates/").is_some_and(|row|exact_index(row).is_ok())
}
fn retained_candidate_label(candidate:&Value)->Result<String>{
    let id=candidate["identity"].as_str().filter(|id|!id.is_empty()).ok_or("E_INTEGRITY: retained comparison identity")?;
    let id=id.chars().take(80).collect::<String>();
    let status=match candidate["status"].as_str(){
        Some("compared-inferred")=>"Inferred comparison",
        Some("comparison-knowledge-unavailable")=>"Character comparison unavailable",
        Some("insufficient-comparable-evidence")=>"Insufficient comparable evidence",
        Some("partial-graph-comparison")=>"Partial graph comparison",
        Some("unresolved-articulated-projection")=>"Unresolved projection",
        Some("excluded")=>"Excluded by retained evidence",
        _=>"Retained candidate",
    };
    Ok(format!("{id} · {status}"))
}
// This is an inspection of the retained record. Neither the identifier nor the
// graph establishes canonical identity or authorizes opening the external file.
fn candidate_inspection_fields(candidate:&Value)->Vec<(&'static str,&'static str)>{
    let mut fields=Vec::with_capacity(2);
    if candidate["graph"].is_object(){fields.push(("graph","Inspect actual graph correspondence"));}
    if ["namespace","revision","object"].into_iter().all(|field|candidate["character"][field].as_str().is_some_and(|v|!v.is_empty())){
        fields.push(("character","Inspect exact Character file reference"));
    }
    fields
}
fn child_path(parent:&str,key:&str)->String{format!("{parent}/{}",key.replace('~',"~0").replace('/',"~1"))}
pub(super) fn draw(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<bool>{
    let id=card["id"].as_str().ok_or("E_TYPE: actual recognition result")?;let choice=&s.view_state["recognitionPage"];
    if choice["object"]!=id||choice["revision"]!=snapshot["revision"]{return Ok(false);}
    let live=held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: retained recognition viewport")?;let _cap=grant.cap(available(s,live)?)?;
    let native=&card["native"];let path=choice["pagePath"].as_str().ok_or("E_TYPE: actual evidence page selection")?;
    let page=load(native,path,grant,c)?;let page_bytes=value_memory(&[&page])?;let _page=grant.hold(page_bytes)?;
    let ui=Ui{session:s,grant,held:live.checked_add(page_bytes).ok_or("E_LIMIT: retained recognition page")?,cancel:c};
    let at=choice["pointer"].as_str().ok_or("E_TYPE: actual evidence value selection")?;let value=pointer(&page,at)?;
    let offset=usize::try_from(choice["offset"].as_u64().unwrap_or(0))?;let mut q=open(snapshot,id,path);q["pointer"]=json!(at);
    let mut close=q.clone();close["operation"]=json!("close");ui.button(f,[r[0],r[1],r[2],28.],"Return to source observations",close,false)?;
    let title=format!("{} · {}",page["kind"].as_str().unwrap_or("Evidence"),at);ui.text(f,r[0],r[1]+50.,13.,&title,MUTED,r[2],Face::Sans)?;
    let mut y=r[1]+62.;if at!="/content"{let mut up=q.clone();up["pointer"]=json!(at.rsplit_once('/').ok_or("E_TYPE: evidence parent")?.0);
        ui.button(f,[r[0],y,r[2],28.],"Parent field",up,false)?;y+=36.;}
    let mut quick=None;
    if page["kind"]=="subject-partitions"{
        if at=="/content"{quick=Some(("Browse retained subject partitions","/content/alternatives".to_owned()));}
        else if let Some(PartitionPath::Alternative(_))=partition_path(&page["kind"],at){
            quick=Some(("Inspect actual source regions",child_path(at,"subjects")));
            if r[1]+r[3]-y>155.{
                let mut control=q.clone();control["pointer"]=json!(child_path(at,"identifications"));control["offset"]=json!(0);
                ui.button(f,[r[0],y,r[2],28.],"Inspect recognized and unresolved identities",control,false)?;y+=34.;
            }
        }else{quick=partition_peer(&page,at,value,grant,c)?;}
    }else if page["kind"]=="candidate-comparisons"{
        if at=="/content"{
            quick=Some(("Browse retained comparison candidates","/content/candidates".to_owned()));
        }else if candidate_root(&page["kind"],at)&&r[1]+r[3]-y>100.{
            grant.charge(81)?;
            let label=retained_candidate_label(value)?;
            ui.text(f,r[0],y+12.,13.,&label,MUTED,r[2],Face::Sans)?;y+=24.;
            for (field,label) in candidate_inspection_fields(value){
                if r[1]+r[3]-y<=100.{break;}
                let mut control=q.clone();control["pointer"]=json!(child_path(at,field));control["offset"]=json!(0);
                ui.button(f,[r[0],y,r[2],28.],label,control,false)?;y+=34.;
            }
        }
    }
    if let Some((label,path))=quick.filter(|_|r[1]+r[3]-y>100.){
        let mut control=q.clone();control["pointer"]=json!(path);control["offset"]=json!(0);
        ui.button(f,[r[0],y,r[2],28.],label,control,false)?;y+=34.;
    }
    // A selected actual subject still has a direct visual source mask.
    if value["mask"].is_array()&&value["regions"].is_array()&&r[3]>300.{
        let height=((r[1]+r[3]-y)*0.45).max(64.);
        identification::draw_retained_subject(s,snapshot,native,value,f,[r[0],y,r[2],height],grant,ui.held,c)?;y+=height+12.;
    }
    let available=((r[1]+r[3]-y-40.)/34.).floor().max(1.)as usize;
    let text_lines=((r[1]+r[3]-y-40.)/20.).floor().max(1.)as usize;
    let mut rows:Vec<(String,&Value)>=Vec::new();let total=match value{
        Value::Array(values)=>{rows.extend(values.iter().enumerate().skip(offset).take(available).map(|(i,v)|(i.to_string(),v)));values.len()},
        Value::Object(values)=>{rows.extend(values.iter().skip(offset).take(available).map(|(k,v)|(k.clone(),v)));values.len()},
        Value::String(text)=>{let mut lines=0usize;let _shape=grant.hold(2<<20)?;
            typography::visit_native_lines(text,13.,r[2],Face::Sans,c,&|work|grant.charge(work),&mut|line|{
                if lines>=offset&&lines-offset<text_lines{ui.text(f,r[0],y+(lines-offset)as f32*20.+14.,13.,line,INK,r[2],Face::Sans)?;}
                lines=lines.checked_add(1).ok_or("E_LIMIT: actual evidence text layout")?;Ok(())
            })?;lines},
        _=>{ui.paragraph(f,[r[0],y,r[2],(r[1]+r[3]-y-40.).max(1.)],&value.to_string(),14.,INK)?;1},
    };
    for(key,value)in &rows{grant.charge(key.len()as u64+81)?;let mut child=q.clone();child["pointer"]=json!(child_path(at,key));child["offset"]=json!(0);
        let label=if page["kind"]=="candidate-comparisons"&&at=="/content/candidates"{
            retained_candidate_label(value)?
        }else{partition_row_label(&page,at,key,value)?.unwrap_or_else(||format!("{key}: {}",short(value)))};

        ui.button(f,[r[0],y,r[2],28.],&label,child,false)?;y+=34.;}
    let step=if value.is_string(){text_lines}else{available};let next=offset.saturating_add(step);let width=(r[2]-10.)/2.;let y=r[1]+r[3]-30.;
    if offset>0{let mut previous=q.clone();previous["offset"]=json!(offset.saturating_sub(step));ui.button(f,[r[0],y,width,28.],"Previous values",previous,false)?;}
    if next<total{q["offset"]=json!(next);ui.button(f,[r[0]+width+10.,y,width,28.],"Next values",q,false)?;}Ok(true)
}

#[cfg(test)]mod future_page_integrity{
    use super::*;
    #[test]fn retained_candidate_controls_do_not_equate_a_pinned_character_link_with_a_comparison(){
        let kind=json!("candidate-comparisons");
        let unavailable=json!({"identity":"CH000001","status":"comparison-knowledge-unavailable",
            "character":{"namespace":"Character","revision":"exact","object":"K01"},"graph":null});
        assert_eq!(retained_candidate_label(&unavailable).unwrap(),"CH000001 · Character comparison unavailable");
        assert_eq!(candidate_inspection_fields(&unavailable),vec![("character","Inspect exact Character file reference")]);
        let actual=json!({"identity":"CH000001","status":"compared-inferred","graph":{"assignments":[]}});
        assert_eq!(candidate_inspection_fields(&actual),vec![("graph","Inspect actual graph correspondence")]);
        assert!(candidate_root(&kind,"/content/candidates/2"));
        assert!(!candidate_root(&kind,"/content/candidates/02"));
        assert!(!candidate_root(&kind,"/content/candidates/2/graph"));
        assert!(candidate_inspection_fields(&json!({"character":{"namespace":"Character","object":"K01"}})).is_empty());
    }
    #[test]fn offloaded_alternatives_and_regions_have_exact_typed_controls(){
        let page=json!({"kind":"subject-partitions","selection":{"start":24}});
        let alternative=json!({"subjects":[{"regions":[3,7]}]});
        assert_eq!(partition_row_label(&page,"/content/alternatives","0",&alternative).unwrap().as_deref(),Some("Partition 25 · 1 observed subjects"));
        assert_eq!(partition_row_label(&page,"/content/alternatives/0/subjects","0",&alternative["subjects"][0]).unwrap().as_deref(),
            Some("Inspect subject 1 · 2 source regions"));
        assert_eq!(partition_path(&page["kind"],"/content/alternatives/1/subjects/2"),Some(PartitionPath::Subject(1,2)));
        assert_eq!(partition_path(&page["kind"],"/content/alternatives/01/subjects/2"),None);
        assert_eq!(partition_path(&page["kind"],"/content/alternatives/1/subjects/2/mask"),None);
        assert_eq!(partition_row_label(&page,"/content/alternatives/0/identifications","2",&Value::Null).unwrap().as_deref(),
            Some("Identity evidence 3 · Unresolved"));
        assert!(partition_row_label(&page,"/content/alternatives/0/subjects","0",&Value::Null).is_err());
    }
    #[test]fn actual_page_source_count_and_content_are_bound(){
        let native=json!({"source":{"sha256":"source","object":"actual-original"}});
        let value=json!({"schema":"asterion.recognition-evidence-page/1","kind":"candidate-comparisons","scope":"actual-scope",
            "source":native["source"],"selection":{"reading":0,"subject":"actual-subject","count":1},"content":{"candidates":[{"identity":"CH1","probability":0.7}],"trace":[]}});
        let page=json!({"kind":value["kind"],"scope":value["scope"],"selection":value["selection"],"contentDigest":crate::operative::digest("owned-recognition-page-content/1",&value).unwrap()});
        assert!(validate(&native,&page,&value,"candidate-comparisons").is_ok());let mut altered=value.clone();altered["content"]["candidates"][0]["probability"]=json!(0.9);
        assert!(validate(&native,&page,&altered,"candidate-comparisons").is_err());let mut altered=page.clone();altered["selection"]["count"]=json!(2);
        assert!(validate(&native,&altered,&value,"candidate-comparisons").is_err());
    }
}


#[cfg(test)]
mod invariant_group_tests{
    use super::*;
    fn original()->Value{json!({"sha256":"exact-original"})}
    fn group(identity:&str,regions:&[u64],mask:&[bool])->Value{
        json!({"identity":identity,"regions":regions,"mask":mask,"source":original(),"canonicalWrite":false})
    }
    fn decision(group:&str,identity:&str)->Value{
        json!({"subject":group,"identity":identity,"status":"identified-inferred","canonical_write":false})
    }
    #[test]
    fn unrelated_ambiguous_subject_partition_keeps_only_invariant_exact_observation()->Result<()>{
        let a=group("A",&[0],&[true,false,false]);let da=decision("A","CH1");
        let first=json!({"subjects":[a,group("B",&[1],&[false,true,false]),group("C",&[2],&[false,false,true])],
            "identifications":[da,decision("B","CH2"),decision("C","CH3")]});
        let second=json!({"subjects":[a,group("BC",&[1,2],&[false,true,true])],
            "identifications":[da,decision("BC","CH2")]});
        let one=paired_groups(&first,&original())?;let two=paired_groups(&second,&original())?;
        let shared=one.values().filter(|(g,d)|agree(g,d,&two)).collect::<Vec<_>>();
        assert_eq!(shared.len(),1);assert_eq!(shared[0].0["identity"],"A");
        // Even a common canonical character is not agreement if a source
        // mask or decision differs between admissible alternatives.
        let wrong=json!({"subjects":[group("A",&[0],&[true,true,false])],"identifications":[da]});
        assert!(!agree(&a,&da,&paired_groups(&wrong,&original())?));
        let conflict=json!({"subjects":[a],"identifications":[decision("A","CH9")]});
        assert!(!agree(&a,&da,&paired_groups(&conflict,&original())?));
        Ok(())
    }
    #[test]
    fn incomplete_mismatched_or_duplicate_observations_cannot_enter_consensus(){
        let a=group("A",&[0],&[true,false]);let da=decision("A","CH1");
        let missing=json!({"subjects":[a],"identifications":[]});
        assert!(paired_groups(&missing,&original()).is_err());
        let overlap=json!({"subjects":[a,group("B",&[0],&[true,false])],"identifications":[da,decision("B","CH2")]});
        assert!(paired_groups(&overlap,&original()).is_err());
        let foreign=json!({"subjects":[a],"identifications":[da]});
        assert!(paired_groups(&foreign,&json!({"sha256":"another-original"})).is_err());
    }
}
