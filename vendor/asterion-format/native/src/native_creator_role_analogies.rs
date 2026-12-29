//! Cross-original structural analogies from actual acquired Creator
//! relations. Two independently grouped originals may exhibit the same
//! open typed role linkage with entirely different literals. This is a
//! structural analogy, not a semantic synonym, identity, causal law or
//! authority. Keep all original addresses so a copied witness can be
//! independently reopened by ordinary native source grounding.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

const SCHEMA:&str="asterion.creator-cross-original-role-analogies/1";
const BASIS:&str="distinct-original-anchored-role-linkage-analogy";

fn digest(domain:&str,v:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{crate::operative::digest_metered(domain,v,&mut|n|b.charge(n,c))}
fn keep(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=crate::native_program::value_bytes(v,b.max_bytes,0)?;
    b.reserve(n.checked_add(256).ok_or("E_LIMIT: Creator analogy source record")?)?;
    b.charge(n.div_ceil(8)+1,c)
}
fn sha(s:&str)->bool{s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit())}
fn scope(row:&Value)->Option<BTreeSet<String>>{
    let root=row["root"].as_str().filter(|s|sha(s))?;
    if row["sha256"]!=root||row["rightsReceipt"].as_str().is_none_or(str::is_empty){return None}
    let mut groups=row["groups"].as_array()?.iter().map(|g|g.as_str().filter(|s|!s.is_empty()).map(str::to_owned)).collect::<Option<BTreeSet<_>>>()?;
    if groups.is_empty(){return None}
    for key in ["source_group","work_group","sourceWork"]{
        if let Some(v)=row["provenance"].get(key).filter(|v|!v.is_null()){groups.insert(v.as_str().filter(|s|!s.is_empty())?.to_owned());}
    }
    groups.insert(format!("native-measurement-root:{root}"));Some(groups)
}
fn span(v:&Value)->Option<(u64,u64)>{
    let a=v.as_array().filter(|a|a.len()==2)?;let l=a[0].as_u64()?;let r=a[1].as_u64()?;
    (l<r).then_some((l,r))
}
fn fields(record:&Value)->Option<Vec<(String,String)>>{
    Some(record["jointFields"].as_object()?.iter().map(|(key,value)|{
        let kind=if value.is_string(){"string"}else if value.is_boolean(){"boolean"}else if value.is_number(){"number"}else{return None};
        Some((key.clone(),kind.to_owned()))
    }).collect::<Option<Vec<_>>>()?)
}
struct ExactRecord{index:usize,window:usize,anchor_values:BTreeMap<String,String>,shape:Value,first:u64,last:u64}
fn agreed_records(row:&Value,incidence:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<ExactRecord>>{
    let report=&row["native"]["learnedInterpretation"];
    if report["schema"]!="nexus.creator-acquired-observation/1"||report["modality"]!="text"||
        report["sourceSha256"]!=row["root"]||report["independentlyAccepted"]!=false{return Ok(vec![])}
    let Some(windows)=report["windows"].as_array()else{return Ok(vec![])};
    let mut agreement=BTreeMap::<(usize,String),(usize,Value,BTreeSet<usize>)>::new();
    for(i,record)in incidence.as_array().into_iter().flatten().enumerate(){
        b.charge(1,c)?;
        let Some(window)=record["window"].as_str().and_then(|s|s.strip_prefix("w/")).and_then(|s|s.parse::<usize>().ok())else{continue};
        let Some(alternative)=record["alternative"].as_u64().and_then(|n|usize::try_from(n).ok())else{continue};
        let Some(source)=windows.get(window).filter(|r|r["complete"]==true)else{continue};
        let Some(alternatives)=source["alternatives"].as_array().filter(|a|!a.is_empty()&&a.iter().all(|r|r["searchComplete"]==true&&r["independentlyAccepted"]==false))else{continue};
        if alternative>=alternatives.len()||record["semanticTruthEstablished"]!=false{continue}
        let Some(path)=record["objectPointer"].as_str()else{continue};
        let Some(original)=alternatives[alternative]["value"].pointer(path).and_then(Value::as_object)else{continue};
        let Some(observed)=record["jointFields"].as_object()else{continue};
        if observed.iter().any(|(key,value)|original.get(key)!=Some(value)){continue}
        let exact=json!({"role":record["role"],"objectPointer":path,"jointFields":record["jointFields"],"exactRoleSpans":record["exactRoleSpans"]});
        let key=digest("creator-exact-role-record-agreement/1",&exact,b,c)?;
        let entry=agreement.entry((window,key)).or_insert_with(||(i,exact.clone(),BTreeSet::new()));
        if entry.1!=exact{return Err("E_INTEGRITY: Creator role-agreement identity".into())}
        if entry.2.is_empty(){keep(&exact,b,c)?;}
        b.reserve(64)?;
        if !entry.2.insert(alternative){return Err("E_INTEGRITY: duplicate source role record alternative".into())}
    }
    let mut out=Vec::new();
    for((window,_),(index,record,alternatives))in agreement{
        b.charge(1,c)?;
        // Not a single acquired alternative or a leaf marginal. One
        // complete joint record and its literal addresses must survive
        // every complete alternative of this actual original window.
        if windows[window]["alternatives"].as_array().map_or(0,Vec::len)!=alternatives.len(){continue}
        let Some(roles)=fields(&record)else{continue};
        let Some(positions)=record["exactRoleSpans"].as_object()else{continue};
        let mut anchors=BTreeMap::new();let(mut first,mut last)=(u64::MAX,0u64);
        for(field,spans)in positions{
            b.charge(1,c)?;
            let Some(literal)=record["jointFields"][field].as_str().filter(|s|!s.is_empty())else{continue};
            let Some(actual)=spans.as_array().and_then(|a|a.iter().map(span).collect::<Option<Vec<_>>>()).filter(|a|!a.is_empty())else{continue};
            for(a,z)in actual{b.charge(1,c)?;first=first.min(a);last=last.max(z);}
            anchors.insert(field.clone(),literal.to_owned());
        }
        // At least two distinct literally anchored field roles per joint
        // record, rather than a repeated label or a generated template.
        if anchors.len()<2||anchors.values().collect::<BTreeSet<_>>().len()<2||first>=last{continue}
        let shape=json!({"role":record["role"],"jointRoleTypes":roles,"anchoredRoleNames":anchors.keys().collect::<Vec<_>>()});
        keep(&shape,b,c)?;b.reserve(anchors.iter().map(|(k,v)|(k.len()+v.len())as u64+160).sum::<u64>()+128)?;
        out.push(ExactRecord{index,window,anchor_values:anchors,shape,first,last});
    }
    Ok(out)
}

struct Motif{root:String,groups:BTreeSet<String>,shape:Value,shape_digest:String,example:Value,literals:BTreeSet<String>}
fn motifs(row:&Value,incidence:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Motif>>{
    let Some(groups)=scope(row)else{return Ok(vec![])};
    let root=row["root"].as_str().unwrap();
    let records=agreed_records(row,incidence,b,c)?;
    let mut by_link=BTreeMap::<(usize,&str),Vec<(usize,&str)>>::new();
    for(i,r)in records.iter().enumerate(){for(field,literal)in &r.anchor_values{
        b.charge(1,c)?;b.reserve(80)?;by_link.entry((r.window,literal)).or_default().push((i,field));
    }}
    let mut result=Vec::new();let mut unique=BTreeSet::new();
    for((_,literal),mut members)in by_link{
        let n=members.len()as u64;b.charge(n.saturating_mul(n.checked_ilog2().unwrap_or(0)as u64+1),c)?;
        members.sort_by(|(a,af),(z,zf)|records[*a].first.cmp(&records[*z].first)
            .then(records[*a].last.cmp(&records[*z].last)).then(records[*a].index.cmp(&records[*z].index)).then(af.cmp(zf)));
        // Adjacent independent occurrence positions in this exact
        // window. No all-pairs expansion around a frequent label, no
        // identity merge through a text co-occurrence.
        for pair in members.windows(2){
            b.charge(1,c)?;
            let (a,af)=pair[0];let(z,zf)=pair[1];let (a,z)=(&records[a],&records[z]);
            if a.index==z.index||a.last>z.first{continue}
            // Both records share exactly this literal, with different
            // literal occurrences; require each side to introduce a
            // different other anchored value. Repeated copies of one
            // identical record are not a two-role linkage.
            let av=a.anchor_values.values().filter(|s|s.as_str()!=literal).collect::<BTreeSet<_>>();
            let zv=z.anchor_values.values().filter(|s|s.as_str()!=literal).collect::<BTreeSet<_>>();
            if av.is_empty()||zv.is_empty()||!av.is_disjoint(&zv){continue}
            let shape=json!({"precedingRole":a.shape,"followingRole":z.shape,"precedingJoinField":af,"followingJoinField":zf,
                "sameLiteralInDistinctLocalOccurrences":true});
            let shape_digest=digest("creator-anchored-role-linkage-shape/1",&shape,b,c)?;
            if !unique.insert((shape_digest.clone(),a.index,z.index,af.to_owned(),zf.to_owned())){continue}
            let mut example=json!({"sourceRoot":root,"shapeDigest":shape_digest,"localJoinLiteral":literal,
                "precedingRecord":{"recordIndex":a.index,"joinField":af,"actualAnchoredValues":a.anchor_values},
                "followingRecord":{"recordIndex":z.index,"joinField":zf,"actualAnchoredValues":z.anchor_values},
                "localOccurrenceExtents":[[a.first,a.last],[z.first,z.last]],
                "completeJointAlternativeAgreement":true,"sameEntityEstablished":false});
            example["exampleDigest"]=json!(digest("creator-anchored-local-role-example/1",&example,b,c)?);
            let mut literals=BTreeSet::new();literals.extend(a.anchor_values.values().cloned());literals.extend(z.anchor_values.values().cloned());
            keep(&example,b,c)?;keep(&shape,b,c)?;
            b.reserve(groups.iter().chain(&literals).map(|k|k.len()as u64+96).sum::<u64>()+256)?;
            result.push(Motif{root:root.into(),groups:groups.clone(),shape,shape_digest,example,literals});
        }
    }
    Ok(result)
}
/// The production interpreter uses actual source rows from its existing
/// signed custody admission. The verifier below re-derives incidence from
/// the raw original and acquired frontier, never accepts the cached graph.
pub(super) fn graph(rows:&[Value],reopen:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut roots=BTreeMap::<&str,usize>::new();
    for row in rows{if let Some(root)=row["root"].as_str(){*roots.entry(root).or_default()+=1;}}
    // Source-work groups are an authority, not merely pairwise label
    // disjointness. A source related to B only through C belongs to the
    // same evidence family. No such transitive lineage counts twice.
    let mut parents=(0..rows.len()).collect::<Vec<_>>();
    fn family(parents:&mut[usize],mut i:usize)->usize{
        while parents[i]!=i{let next=parents[i];parents[i]=parents[next];i=parents[i];}
        i
    }
    let mut lineage=BTreeMap::<String,usize>::new();
    for(i,row)in rows.iter().enumerate(){if let Some(groups)=scope(row){
        for group in groups{
            b.charge(1,c)?;b.reserve(group.len()as u64+64)?;
            if let Some(&j)=lineage.get(&group){
                let a=family(&mut parents,i);let z=family(&mut parents,j);
                if a!=z{parents[a.max(z)]=a.min(z);}
            }else{lineage.insert(group,i);}
        }
    }}
    let mut shapes=BTreeMap::<String,Vec<Motif>>::new();
    for(i,row)in rows.iter().enumerate(){
        b.charge(1,c)?;
        let Some(root)=row["root"].as_str().filter(|r|roots.get(*r)==Some(&1))else{continue};
        if scope(row).is_none()||row["native"]["learnedInterpretation"]["modality"]!="text"{continue}
        let measured=if reopen{super::cross_incidence(row,b,c)?}else{
            let record=&row["native"]["semanticRelations"];
            if record.is_null(){continue}
            if record["schema"]!="asterion.creator-source-relations/1"||record["sourceRoot"]!=root||record["independentlyAccepted"]!=false{return Err("E_INTEGRITY: actual Creator source relation context".into())}
            Some(record["textual"]["jointSourceIncidence"].clone())
        };
        let Some(incidence)=measured else{continue};
        let family=format!("creator-transitive-source-family:{}",family(&mut parents,i));
        for mut motif in motifs(row,&incidence,b,c)?{
            motif.groups.insert(family.clone());
            shapes.entry(motif.shape_digest.clone()).or_default().push(motif);
        }
    }
    let mut analogies=Vec::new();
    for(shape_digest,mut records)in shapes{
        b.charge(1,c)?;
        let n=records.len()as u64;b.charge(n.saturating_mul(n.checked_ilog2().unwrap_or(0)as u64+1),c)?;
        records.sort_by(|a,z|a.root.cmp(&z.root).then(a.example["exampleDigest"].as_str().cmp(&z.example["exampleDigest"].as_str())));
        let mut roots=BTreeSet::new();let mut groups=BTreeSet::<String>::new();let mut literals=BTreeSet::<String>::new();let mut examples=Vec::new();let mut common=None;
        for motif in records{
            b.charge(motif.groups.len()as u64+motif.literals.len()as u64+1,c)?;
            if roots.contains(&motif.root)||!groups.is_disjoint(&motif.groups)||!literals.is_disjoint(&motif.literals){continue}
            if common.as_ref().is_some_and(|s|s!=&motif.shape){return Err("E_INTEGRITY: Creator analogy shape digest".into())}
            if common.is_none(){common=Some(motif.shape);}
            roots.insert(motif.root);groups.extend(motif.groups);literals.extend(motif.literals);
            examples.push(motif.example);
        }
        // Distinct exact original/source-work group evidence and
        // disjoint observed anchor literals. This is a measured repeated
        // structure *not* demonstrated semantic transfer or a learned law.
        if examples.len()<2{continue}
        let item=json!({"shapeDigest":shape_digest,"shape":common,"examples":examples,
            "allExamplesDisjointSourceGroups":true,"transitiveDeclaredSourceLineageChecked":true,"allAnchorLiteralsDisjointAcrossExamples":true,
            "independentSourceAuthorshipEstablished":false,"semanticEquivalenceEstablished":false,"sameEntityEstablished":false,"universalRuleEstablished":false});
        keep(&item,b,c)?;analogies.push(item);
    }
    Ok(json!({"schema":SCHEMA,"analogyGroups":analogies,"basis":BASIS,
        "addresses":"sourceRoot -> actual acquired jointSourceIncidence[recordIndex]",
        "optionalWitness":{"basis":BASIS,"shapeDigest":"actual measured shapeDigest","exampleDigests":"at least two distinct actual exampleDigests from the same shape group"},
        "independentlyAccepted":false,"canonicalTruth":false}))
}
pub(super) fn augment(mut context:Value,admission:Option<(&Value,usize)>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(task)=context.get_mut("task").and_then(Value::as_object_mut)else{return Ok(context)};
    task.remove("crossOriginalAnalogicalHypotheses");
    if task.get("evidence").and_then(Value::as_array).is_none(){return Ok(context)}
    // Optional open analogy cannot discard incumbent exact construction.
    // Charge an actual limited phase so a huge source does not exhaust
    // the remaining construction grant while adding advisory evidence.
    let mut local=Budget::new(b.max_bytes.saturating_sub(b.live_bytes)/4,b.max_work.saturating_sub(b.work)/12);
    let resource=|error:&str|["E_LIMIT","E_RESOURCE_EXHAUSTED","E_BUDGET"].iter().any(|p|error.starts_with(p));
    let attempt=(||->Result<()>{
        let mut measured=graph(context["task"]["evidence"].as_array().unwrap(),false,&mut local,c)?;
        if measured["analogyGroups"].as_array().is_none_or(Vec::is_empty){return Ok(())}
        if let Some((tokenizer,trained))=admission{
            let baseline=crate::native_program::creator_composition::token_count(&context,tokenizer,&mut local,c)?;
            if baseline<=trained{
                // Preserve the incumbent complete context. Admit as many
                // measured analogy groups as fit the *actual* signed
                // encoder; do not force a full-source decode to partition
                // merely because optional representation was appended.
                let groups=match measured["analogyGroups"].take(){Value::Array(rows)=>rows,_=>Vec::new()};
                measured["analogyGroups"]=json!([]);
                context["task"]["crossOriginalAnalogicalHypotheses"]=measured;
                for group in groups{
                    local.charge(1,c)?;
                    context["task"]["crossOriginalAnalogicalHypotheses"]["analogyGroups"].as_array_mut().unwrap().push(group);
                    let count=crate::native_program::creator_composition::token_count(&context,tokenizer,&mut local,c);
                    match count{
                        Ok(n)if n<=trained=>{},
                        Ok(_)=>{context["task"]["crossOriginalAnalogicalHypotheses"]["analogyGroups"].as_array_mut().unwrap().pop();}
                        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&e.to_string())=>{
                            context["task"]["crossOriginalAnalogicalHypotheses"]["analogyGroups"].as_array_mut().unwrap().pop();break
                        },
                        Err(e)=>return Err(e)
                    }
                }
                if context["task"]["crossOriginalAnalogicalHypotheses"]["analogyGroups"].as_array().is_none_or(Vec::is_empty){
                    context["task"].as_object_mut().unwrap().remove("crossOriginalAnalogicalHypotheses");
                }
                return Ok(())
            }
        }
        // The incumbent already needs source partitioning. Actual
        // per-partition admission can retain locally useful groups.
        context["task"]["crossOriginalAnalogicalHypotheses"]=measured;
        Ok(())
    })();
    b.charge(local.work,c)?;b.reserve(local.peak_bytes)?;b.release(local.peak_bytes);
    match attempt{
        Ok(())=>{},
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&e.to_string())=>{
            context["task"].as_object_mut().unwrap().remove("crossOriginalAnalogicalHypotheses");
        },
        Err(e)=>return Err(e)
    }
    if let Some(v)=context["task"].get("crossOriginalAnalogicalHypotheses"){keep(v,b,c)?;}
    Ok(context)
}

pub(crate) fn witnesses(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if context["task"]["crossOriginalAnalogicalHypotheses"]["schema"]!=SCHEMA{return Ok(vec![])}
    fn collect<'a>(v:&'a Value,path:&str,out:&mut Vec<(String,&'a Value)>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if v["basis"]==BASIS&&v["shapeDigest"].is_string()&&v["exampleDigests"].is_array(){b.reserve(path.len()as u64+64)?;out.push((path.to_owned(),v));return Ok(())}
        match v{Value::Object(m)=>for(k,v)in m{collect(v,&format!("{path}/{}",k.replace('~',"~0").replace('/',"~1")),out,b,c)?;},
                Value::Array(a)=>for(i,v)in a.iter().enumerate(){collect(v,&format!("{path}/{i}"),out,b,c)?;},_=>{}}
        Ok(())
    }
    let mut requested=Vec::new();collect(candidate,"",&mut requested,b,c)?;
    if requested.is_empty(){return Ok(vec![])}
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(vec![])};
    let mut local=Budget::new(b.max_bytes.saturating_sub(b.live_bytes)/4,b.max_work.saturating_sub(b.work)/12);
    let reopened=graph(rows,true,&mut local,c);
    b.charge(local.work,c)?;b.reserve(local.peak_bytes)?;b.release(local.peak_bytes);
    let actual=match reopened{
        Ok(v)=>{keep(&v,b,c)?;v},
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_LIMIT","E_RESOURCE_EXHAUSTED","E_BUDGET"].iter().any(|p|e.to_string().starts_with(p))=>Value::Null,
        Err(e)=>return Err(e)
    };
    let mut out=Vec::new();
    for(path,witness)in requested{
        b.charge(1,c)?;
        let digest=witness["shapeDigest"].as_str().filter(|s|sha(s));
        let examples=witness["exampleDigests"].as_array().unwrap().iter().map(|s|s.as_str().filter(|s|sha(s))).collect::<Option<BTreeSet<_>>>();
        let shape=digest.and_then(|id|actual["analogyGroups"].as_array().into_iter().flatten().find(|r|r["shapeDigest"]==id));
        let matching=shape.zip(examples.as_ref()).is_some_and(|(shape,examples)|
            examples.len()>=2&&examples.len()==witness["exampleDigests"].as_array().unwrap().len()&&
            examples.iter().all(|id|shape["examples"].as_array().into_iter().flatten().any(|r|r["exampleDigest"]==*id)));
        let present=matching&&context["task"]["crossOriginalAnalogicalHypotheses"]["analogyGroups"].as_array().into_iter().flatten()
            .any(|r|r["shapeDigest"].as_str()==digest&&examples.as_ref().unwrap().iter().all(|id|r["examples"].as_array().into_iter().flatten().any(|e|e["exampleDigest"]==*id)));
        // Representation readback only: a mismatch is unresolved
        // semantics, not an automatic correction, accepted fact or rule.
        let row=json!({"path":path,"sourceRoot":Value::Null,"left":witness["shapeDigest"],"right":"cross-original-role-analogy",
            "metric":Value::Null,"predicate":"reproduce-measured-cross-original-role-linkage","state":if present{"supported"}else{"unresolved"},
            "exactSourceContradiction":false,"observations":[{"association":"exact-acquired-structural-analogy-representation",
                "requestedExampleDigests":witness["exampleDigests"],"actualGroupReopened":shape.is_some(),"representationMatches":present,
                "semanticEquivalenceEstablished":false,"universalRuleEstablished":false,"independentlyAccepted":false}],"canonicalTruth":false});
        keep(&row,b,c)?;out.push(row);
    }
    Ok(out)
}

#[cfg(test)]mod tests{
    use super::*;
    use sha2::{Digest,Sha256};
    fn original(subject:&str,link:&str,target:&str,group:&str)->Value{
        let raw=format!("{subject} {link} {link} {target}");
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let start=subject.len()+1;let other=start+link.len()+1;let end=other+link.len()+1;
        let support=|path:&str,a:usize,z:usize|json!({"path":path,"startByte":a,"endByte":z});
        let value=json!({"relations":[{"new-from":subject,"new-to":link},{"new-from":link,"new-to":target}]});
        let alternative=json!({"value":value,"searchComplete":true,"independentlyAccepted":false,
            "literalSupport":[support("/relations/0/new-from",0,subject.len()),support("/relations/0/new-to",start,start+link.len()),
                support("/relations/1/new-from",other,other+link.len()),support("/relations/1/new-to",end,raw.len())]});
        json!({"root":root,"sha256":root,"bytes":raw.len(),"groups":[group],"rightsReceipt":"owner-authorized","native":{
            "observations":[{"selection":{"text":raw}}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1",
                "sourceSha256":root,"modality":"text","independentlyAccepted":false,
                "windows":[{"complete":true,"scope":{"startByte":0,"endByte":raw.len()},"alternatives":[alternative,alternative]}]}}})
    }
    #[test]fn repeat_structure_with_different_literals_reopens_but_shared_work_does_not_count()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let one=original("rain","river","sea","work-one");let two=original("spark","fire","ash","work-two");
        let context=super::super::structure_cross_original(json!({"task":{"evidence":[one.clone(),two]}}),&mut b,&stop)?;
        let context=augment(context,None,&mut b,&stop)?;
        let group=&context["task"]["crossOriginalAnalogicalHypotheses"]["analogyGroups"][0];
        let examples=group["examples"].as_array().unwrap().iter().map(|r|&r["exampleDigest"]).collect::<Vec<_>>();
        assert_eq!(examples.len(),2);assert_eq!(group["semanticEquivalenceEstablished"],false);
        let witness=json!({"basis":BASIS,"shapeDigest":group["shapeDigest"],"exampleDigests":examples});
        let proof=witnesses(&witness,&context,&mut b,&stop)?;
        assert_eq!(proof[0]["state"],"supported");
        let mut wrong=witness.clone();wrong["exampleDigests"][1]=json!("0".repeat(64));
        assert_eq!(witnesses(&wrong,&context,&mut b,&stop)?[0]["state"],"unresolved");
        let same=original("spark","fire","ash","work-one");
        let context=super::super::structure_cross_original(json!({"task":{"evidence":[one,same]}}),&mut b,&stop)?;
        assert!(augment(context,None,&mut b,&stop)?["task"]["crossOriginalAnalogicalHypotheses"].is_null());
        let a=original("rain","river","sea","first");let z=original("spark","fire","ash","second");
        let mut bridge=original("seed","root","leaf","first");
        bridge["groups"]=json!(["first","second"]);
        // The intermediate source need not present the same motif.
        bridge["native"]["learnedInterpretation"]["windows"]=json!([]);
        let context=super::super::structure_cross_original(json!({"task":{"evidence":[a,bridge,z]}}),&mut b,&stop)?;
        assert!(augment(context,None,&mut b,&stop)?["task"]["crossOriginalAnalogicalHypotheses"].is_null());
        Ok(())
    }
}
