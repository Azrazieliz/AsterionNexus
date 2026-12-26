//! E09 source-partitioned native construction. Each decoder receives one
//! complete group of actual source observations and the same owner objective.
//! Only disjoint or exactly agreeing proposal content is composed. A conflict,
//! ambiguous decode or incomplete coverage never creates a silent candidate.
use crate::{owned_inference::Budget,owned_decode::{self,creator_tree},Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
use crate::knowledge_native::written_rules;

fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: Creator composition rows".into())}
fn root(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()).ok_or_else(||"E_EVIDENCE: exact Creator source root".into())}
fn token_count(value:&Value,tokenizer:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let extent=crate::native_program::value_bytes(value,b.max_bytes,0)?;
        b.reserve(extent.checked_mul(8).ok_or("E_LIMIT: Creator context tokenization")?)?;
        b.charge(extent.div_ceil(8)+1,c)?;
        let raw=serde_json::to_vec(value)?;
        Ok(owned_decode::literal_observed_tokens(&raw,tokenizer,b,c)?.len())
    })
}

// Source row offsets in exactly the serialization read by the acquired
// tokenizer. Counting output rather than constructing each serialized row
// again keeps this phase linear in original context bytes. The exact full
// BPE token spans can then be reused for every source instead of rebuilding
// and revalidating the whole tokenizer/merge table for each observation.
#[derive(Default)]struct CountBytes(usize);
impl std::io::Write for CountBytes{
    fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
        self.0=self.0.checked_add(bytes.len()).ok_or_else(||std::io::Error::other("Creator serialized extent overflow"))?;Ok(bytes.len())
    }
    fn flush(&mut self)->std::io::Result<()>{Ok(())}
}
fn serialized_len(value:&Value)->Result<usize>{let mut count=CountBytes::default();serde_json::to_writer(&mut count,value)?;Ok(count.0)}
fn field_offset(value:&Value,target:&str)->Result<usize>{
    let mut at=1usize;let fields=value.as_object().ok_or("E_TYPE: Creator context object")?;
    for (i,(key,value)) in fields.iter().enumerate(){
        let mut count=CountBytes::default();serde_json::to_writer(&mut count,key)?;
        at=at.checked_add(usize::from(i>0)).and_then(|v|v.checked_add(count.0)).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: Creator serialized field offset")?;
        if key==target{return Ok(at);}
        at=at.checked_add(serialized_len(value)?).ok_or("E_LIMIT: Creator serialized context length")?;
    }Err("E_EVIDENCE: missing exact Creator context field".into())
}
fn full_measure(context:&Value,evidence:&[Value],tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,Vec<usize>)>{
    b.with_live_scope(|b|{
        let extent=crate::native_program::value_bytes(context,b.max_bytes,0)?;
        b.reserve(extent.checked_mul(8).ok_or("E_LIMIT: Creator full tokenization workspace")?)?;
        b.charge(extent.div_ceil(4)+1,c)?;
        let raw=serde_json::to_vec(context)?;
        let tokens=owned_decode::literal_observed_tokens(&raw,tokenizer,b,c)?;
        if tokens.len()<=trained{return Ok((tokens.len(),Vec::new()));}
        b.reserve((tokens.len()as u64).checked_mul(16).ok_or("E_LIMIT: Creator token-span index")?)?;
        let start=field_offset(context,"task")?.checked_add(field_offset(&context["task"],"evidence")?).ok_or("E_LIMIT: Creator evidence byte offset")?;
        if raw.get(start)!=Some(&b'['){return Err("E_INTEGRITY: Creator evidence serialization".into());}
        let mut ranges=Vec::with_capacity(evidence.len());let mut at=start+1;
        for (i,row) in evidence.iter().enumerate(){
            at=at.checked_add(usize::from(i>0)).ok_or("E_LIMIT: Creator observation offset")?;
            let end=at.checked_add(serialized_len(row)?).ok_or("E_LIMIT: Creator observation extent")?;
            ranges.push((at,end));at=end;
        }
        if raw.get(at)!=Some(&b']'){return Err("E_INTEGRITY: complete Creator source byte ranges".into());}
        b.charge(raw.len()as u64+tokens.len()as u64,c)?;
        let bos=tokenizer["bos"].as_u64().ok_or("E_MODEL: Creator tokenizer BOS")?;
        let eos=tokenizer["eos"].as_u64().ok_or("E_MODEL: Creator tokenizer EOS")?;
        if tokens.len()<2||tokens.first().copied()!=Some(usize::try_from(bos)?)||tokens.last().copied()!=Some(usize::try_from(eos)?){
            return Err("E_MODEL: exact Creator tokenizer boundary".into());}
        let pieces=tokenizer["pieces"].as_object().ok_or("E_MODEL: Creator tokenizer pieces")?;
        let mut lengths=BTreeMap::new();let mut counts=vec![0usize;ranges.len()];let mut cursor=0usize;let mut row=0usize;
        for token in &tokens[1..tokens.len()-1]{
            b.charge(1,c)?;
            let length=match lengths.entry(*token){std::collections::btree_map::Entry::Occupied(entry)=>*entry.get(),
                std::collections::btree_map::Entry::Vacant(entry)=>*entry.insert(pieces.get(&token.to_string()).and_then(Value::as_array)
                    .filter(|bytes|!bytes.is_empty()).ok_or("E_MODEL: exact Creator token bytes")?.len())};
            let end=cursor.checked_add(length).filter(|n|*n<=raw.len()).ok_or("E_INTEGRITY: Creator tokenizer byte extent")?;
            while row<ranges.len()&&ranges[row].1<=cursor{row+=1;}
            let mut k=row;
            // A merge may cross punctuation between rows. Charge the exact
            // token to every source it intersects (conservative for packing).
            while k<ranges.len()&&ranges[k].0<end{b.charge(1,c)?;counts[k]+=1;k+=1;}
            cursor=end;
        }
        if cursor!=raw.len()||counts.iter().any(|count|*count==0){return Err("E_INTEGRITY: complete Creator token-to-source coverage".into());}
        Ok((tokens.len(),counts))
    })
}

/// Use the actual acquired tokenizer and context extent for routing, never
/// truncate an observation. A single oversized source still takes the existing
/// adaptive decoder window. Shared owner context is retained in every group.
/// No partitioning of same-root evidence, and no new external acquisition.
pub(crate) fn partition(context:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if trained==0{return Err("E_MODEL: actual acquired Creator context extent".into());}
    let ordinary=||json!({"groups":[],"sourceRoots":[],"partitioned":false});
    // The exported decoder has historically accepted arbitrary captured
    // context. Only an actual source roster triggers the optional routing;
    // non-structured input keeps the existing whole-context behavior.
    let Some(evidence)=context["task"]["evidence"].as_array()else{return Ok(ordinary());};
    let mut roots=BTreeSet::new();let mut ordered=Vec::new();let mut distinct=true;
    for row in evidence{let Some(pin)=row["root"].as_str().filter(|s|!s.is_empty())else{return Ok(ordinary());};
        b.charge(pin.len()as u64+1,c)?;distinct&=roots.insert(pin);ordered.push(pin);}
    // Repeated occurrences or single-source construction retain the original
    // exact whole-context path instead of interpreting them as distinct facts.
    let whole=||json!({"groups":[],"sourceRoots":ordered,"partitioned":false});
    if evidence.len()<2||!distinct{return Ok(whole());}
    let (full,source_tokens)=full_measure(context,evidence,tokenizer,trained,b,c)?;
    if full<=trained{return Ok(whole());}
    let extent=crate::native_program::value_bytes(context,b.max_bytes,0)?;
    b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: retained Creator source partition")?)?;
    let mut base=context.as_object().ok_or("E_TYPE: captured Creator context")?.iter()
        .filter(|(key,_)|key.as_str()!="task").map(|(key,value)|(key.clone(),value.clone())).collect::<serde_json::Map<_,_>>();
    let mut task=context["task"].as_object().ok_or("E_TYPE: captured Creator task")?.iter()
        .filter(|(key,_)|key.as_str()!="evidence").map(|(key,value)|(key.clone(),value.clone())).collect::<serde_json::Map<_,_>>();
    task.insert("evidence".into(),json!([]));base.insert("task".into(),Value::Object(task));let base=Value::Object(base);
    let common=token_count(&base,tokenizer,b,c)?;
    // If shared objective/catalog alone exceeds training extent, splitting
    // sources would duplicate almost all the work without solving the cause.
    if common>=trained{return Ok(whole());}
    let available=trained-common;let mut groups=Vec::new();let mut current=Vec::new();
    let mut used=0usize;
    let flush=|group:&mut Vec<&Value>,output:&mut Vec<Value>|{
        if !group.is_empty(){output.push(json!({"roots":group.iter().map(|v|v["root"].clone()).collect::<Vec<_>>(),"evidence":group}));group.clear();}
    };
    for (row,measured) in evidence.iter().zip(source_tokens){
        // Separators and BOS/EOS can differ when a source moves to a new
        // group. Reserve small framing slack; actual learned encoding still
        // admits every byte and may expand an individual oversized group.
        let need=measured.saturating_add(2);
        if !current.is_empty()&&used.saturating_add(need)>available{flush(&mut current,&mut groups);used=0;}
        current.push(row);used=used.saturating_add(need);
    }
    flush(&mut current,&mut groups);
    if groups.len()<2{return Ok(whole());}
    Ok(json!({"groups":groups,"sourceRoots":ordered,"partitioned":true,"fullTokenCount":full,
        "trainedContextSlots":trained,"commonTokenCount":common,"exactObservationsPreserved":true}))
}

fn miss(reason:&str,detail:Value)->Value{
    json!({"complete":false,"values":[],"decode_policy":"source-partitioned-composition/1",
        "bounded_search":{"composition":{"state":"unresolved","reason":reason,"detail":detail,
            "independentlyAccepted":false,"canonicalWrite":false}}})
}
fn escape(key:&str)->String{key.replace('~',"~0").replace('/',"~1")}
fn path_to(parent:&str,key:&str)->String{format!("{parent}/{}",escape(key))}
fn keyed(row:&Value)->Option<&str>{row.get("key").or_else(||row.get("id"))?.as_str().filter(|s|!s.is_empty())}
fn root_records(path:&str)->bool{matches!(path,"/objects"|"/relations"|"/assertions"|"/mechanisms")}
fn root_collection(path:&str)->bool{root_records(path)||path=="/uncertainty"}
const WRITTEN_POLICY:&str="/data/methodology/writtenPolicy";
fn same_written_source(path:&str,a:&serde_json::Map<String,Value>,z:&serde_json::Map<String,Value>)->bool{
    path==WRITTEN_POLICY&&a.get("source").and_then(Value::as_str).is_some_and(|source|!source.is_empty())&&
        a.get("source")==z.get("source")&&a.get("schema")==z.get("schema")
}
#[derive(Debug)]struct Conflict{path:String,left:usize,right:usize}
struct Merge<'a>{origins:BTreeMap<String,usize>,current:usize,b:&'a mut Budget,c:&'a AtomicBool}
impl Merge<'_>{
    fn origin(&self,path:&str)->usize{
        let mut at=path;loop{if let Some(source)=self.origins.get(at){return *source;}
            if let Some((parent,_))=at.rsplit_once('/') {at=parent;}else{return 0;}}
    }
    fn conflict(&self,path:&str)->Conflict{Conflict{path:path.to_owned(),left:self.origin(path),right:self.current}}
    fn record_origin(&mut self,path:String)->Result<()>{
        self.b.reserve(path.len()as u64+192)?;self.origins.insert(path,self.current);Ok(())
    }
    fn merge(&mut self,left:&mut Value,right:Value,path:&str,depth:usize,authored_rule_set:bool)->Result<Option<Conflict>>{
        self.b.charge(path.len()as u64+1,self.c)?;
        if depth>128{return Err("E_RESOURCE_EXHAUSTED: Creator composition structure".into());}
        // Charge actual inspected tree size before native equality. Exact
        // numeric JSON type, array order and string bytes remain significant.
        let size=crate::native_program::value_bytes(&right,self.b.max_bytes,0)?;
        self.b.charge(size.div_ceil(16)+1,self.c)?;
        if *left==right{return Ok(None);}
        match (left,right){
            (Value::Object(a),Value::Object(z))=>{
                let written=same_written_source(path,a,&z);
                for(key,v) in z{let next=path_to(path,&key);
                    if let Some(prior)=a.get_mut(&key){if let Some(conflict)=self.merge(prior,v,&next,depth+1,written&&key=="rules")?{return Ok(Some(conflict));}}
                    else{self.record_origin(next)?;a.insert(key,v);}}
                Ok(None)
            },
            (Value::Array(a),Value::Array(mut z))if root_collection(path)||authored_rule_set=>{
                // Root structural empties are codec defaults, never missing
                // substantive ordered data arrays. Preserve all exact rows.
                if z.is_empty(){return Ok(None);}
                if a.is_empty(){*a=z;self.record_origin(path.to_owned())?;return Ok(None);}
                if path=="/uncertainty"{
                    for row in z.drain(..){self.b.charge(a.len()as u64,self.c)?;if !a.contains(&row){a.push(row);}}return Ok(None);
                }
                let mut index=BTreeMap::new();
                for (i,row) in a.iter().enumerate(){let Some(id)=keyed(row)else{return Ok(Some(self.conflict(path)));};
                    if index.insert(id.to_owned(),i).is_some(){return Ok(Some(self.conflict(path)));}}
                let mut incoming=BTreeSet::new();
                for row in z{let Some(id)=keyed(&row).map(str::to_owned)else{return Ok(Some(self.conflict(path)));};
                    if !incoming.insert(id.clone()){return Ok(Some(self.conflict(path)));}
                    let next=path_to(path,&id);
                    if let Some(&i)=index.get(&id){if let Some(conflict)=self.merge(&mut a[i],row,&next,depth+1,false)?{return Ok(Some(conflict));}}
                    else{self.record_origin(next)?;index.insert(id,a.len());a.push(row);}}
                Ok(None)
            },
            // In particular, never concatenate motion samples or other
            // ordered nested arrays, reinterpret null, or choose a scalar.
            _=>Ok(Some(self.conflict(path))),
        }
    }
}

/// The exact fragments are outputs of the existing learned constructor on
/// source-disjoint groups; this is only their structural algebra. It accepts
/// no facts from an answer key and cannot mutate or approve any Knowledge.
pub(crate) fn compose(fragments:&Value,expected:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let fragments=rows(fragments)?;let expected=rows(expected)?;
    let mut slots=BTreeSet::new();for pin in expected{if !slots.insert(root(pin)?){return Err("E_EVIDENCE: repeated expected composition root".into());}}
    if slots.len()<2||fragments.len()<2{return Err("E_EVIDENCE: independent Creator fragments and originals required".into());}
    let mut covered=BTreeSet::new();let mut origins=Vec::new();
    for row in fragments{
        let claims=rows(&row["roots"])?;if claims.is_empty(){return Err("E_EVIDENCE: partition lacks original source roots".into());}
        for pin in claims{let name=root(pin)?;b.charge(name.len()as u64+1,c)?;
            if !slots.contains(name)||!covered.insert(name){return Err("E_EVIDENCE: duplicate or out-of-scope composition root".into());}}
        origins.push(claims);
    }
    if covered!=slots{return Err("E_EVIDENCE: incomplete exact original composition coverage".into());}
    let mut result=None;let mut derivative=None;let mut receipts=Vec::new();
    let mut merger=Merge{origins:BTreeMap::from([(String::new(),0)]),current:0,b,c};
    for(i,row)in fragments.iter().enumerate(){
        let decoded=&row["decoded"];
        let Some(values)=decoded["values"].as_array().filter(|a|decoded["complete"]==true&&a.len()==1)else{
            return Ok(miss("incomplete-or-ambiguous-fragment",json!({"roots":origins[i]})));};
        let tree=&values[0]["value"];
        let extent=crate::native_program::value_bytes(tree,merger.b.max_bytes,0)?;
        merger.b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: Creator fragment projection")?)?;
        let value=match creator_tree::materialize_proposal(tree){Ok(value)=>value,
            Err(_)=>return Ok(miss("invalid-fragment-native-structure",json!({"roots":origins[i]})))};
        let target=root(&value["derivative"])?;
        let domain=match target{"K01"=>"character","K02"=>"methodology","K03"=>"theme","K04"=>"style","K05"=>"artist","K06"=>"motion",
            _=>return Ok(miss("unsupported-fragment-derivative",json!({"roots":origins[i]})))};
        if derivative.as_deref().is_some_and(|expected|expected!=target)||!value["data"][domain].is_object(){
            return Ok(miss("incompatible-fragment-derivative-structure",json!({"roots":origins[i]})));}
        receipts.push(json!({"roots":origins[i],"typedProposalDigest":crate::operative::digest("creator-source-fragment/1",tree)?,
            "decodePolicy":decoded["decode_policy"]}));
        derivative=Some(target.to_owned());merger.current=i;
        if let Some(prior)=result.as_mut(){
            if let Some(conflict)=merger.merge(prior,value,"",0,false)?{
                return Ok(miss("conflicting-exact-proposal-content",json!({"path":conflict.path,
                    "leftRoots":origins[conflict.left],"rightRoots":origins[conflict.right]})));}
        }else{result=Some(value);}
    }
    let candidate=result.ok_or("E_INCOMPLETE: no Creator fragments")?;
    // Written rules are independently executable only against their exact
    // authored document. Check the existing native evaluator's representation
    // before handing a composed source-bound policy to the ordinary compiler.
    let policy=&candidate["data"]["methodology"]["writtenPolicy"];
    if candidate["derivative"]=="K02"&&policy["source"].is_string(){
        let mut metering_fault=false;
        if let Err(error)=written_rules::evaluate(policy,&Value::Null,&Value::Null,|cost|{
            let charge=merger.b.charge(cost,merger.c);metering_fault|=charge.is_err();charge}){
            // Resource/cancellation faults must propagate, not be interpreted
            // as wrong candidate semantics or hidden from actual accounting.
            if metering_fault||error.to_string().starts_with("E_RESOURCE"){return Err(error);}
            return Ok(miss("invalid-composed-written-policy",json!({"path":WRITTEN_POLICY,"sourceRoots":expected})));}
    }
    let extent=crate::native_program::value_bytes(&candidate,merger.b.max_bytes,0)?;
    merger.b.reserve(extent.checked_mul(6).ok_or("E_LIMIT: composed typed Creator proposal")?)?;
    let tree=creator_tree::type_proposal(&candidate)?;
    Ok(json!({"complete":true,"values":[{"value":tree,"composition":{"sourceRoots":expected,
        "fragments":fragments.len(),"fragmentReceipts":receipts,"independentlyAccepted":false,"canonicalWrite":false}}],
        "decode_policy":"source-partitioned-composition/1","bounded_search":{"composition":{"state":"exactly-composed",
            "sourceRoots":expected,"fragmentCount":fragments.len(),"independentlyAccepted":false,"canonicalWrite":false}}}))
}

#[cfg(test)]mod tests{
    use super::*;
    fn candidate(data:Value,objects:Value)->Result<Value>{
        creator_tree::type_proposal(&json!({"derivative":"K03","data":{"theme":data},"objects":objects,
            "assertions":[],"content":{},"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[]}))
    }
    fn fragment(pin:&str,tree:Value)->Value{
        json!({"roots":[pin],"decoded":{"complete":true,"values":[{"value":tree}]}})
    }
    #[test]fn composes_independent_knowledge_records_and_retains_cross_source_relationships()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let identity=json!({"name":"An unfamiliar authored spatial theme"});
        let a=candidate(json!({"identity":identity,"systems":{"arch":{"height":3,"anchor":{"nativeRef":"base"}}}}),
            json!([{"key":"arch","type":"spatial","payload":{"height":3}}]))?;
        let z=candidate(json!({"identity":identity,"systems":{"base":{"width":7},"arch":{"material":"stone"}},
            "relations":{"supports":{"from":"base","to":"arch"}}}),
            json!([{"key":"base","type":"spatial","payload":{"width":7}},{"key":"arch","type":"spatial","payload":{"material":"stone"}}]))?;
        let merged=compose(&json!([fragment("source-a",a),fragment("source-b",z)]),&json!(["source-a","source-b"]),&mut b,&cancel)?;
        assert_eq!(merged["complete"],true);let value=creator_tree::materialize_proposal(&merged["values"][0]["value"])?;
        // Independent expected consequence: width and height are both present,
        // the actual cross-reference can resolve, and no new field is invented.
        assert_eq!(value["data"]["theme"]["systems"]["arch"],json!({"height":3,"material":"stone","anchor":{"nativeRef":"base"}}));
        assert_eq!(value["data"]["theme"]["relations"]["supports"],json!({"from":"base","to":"arch"}));
        let objects=rows(&value["objects"])?;let base=objects.iter().find(|row|row["key"]=="base").unwrap();
        assert_eq!(base["payload"]["width"],7);
        let arch=objects.iter().find(|row|row["key"]=="arch").unwrap();
        assert_eq!(arch["payload"],json!({"height":3,"material":"stone"}));
        assert_eq!(merged["bounded_search"]["composition"]["canonicalWrite"],false);Ok(())
    }
    #[test]fn conflicting_facts_ordered_sequences_and_incomplete_sources_remain_unresolved()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let a=fragment("one",candidate(json!({"identity":{"name":"x"},"systems":{"motion":{"samples":[1,2]}}}),json!([]))?);
        let z=fragment("two",candidate(json!({"identity":{"name":"x"},"systems":{"motion":{"samples":[2,1]}}}),json!([]))?);
        let conflict=compose(&json!([a,z]),&json!(["one","two"]),&mut b,&cancel)?;
        assert_eq!(conflict["complete"],false);assert_eq!(conflict["values"],json!([]));
        assert_eq!(conflict["bounded_search"]["composition"]["detail"]["path"],"/data/theme/systems/motion/samples");
        assert_eq!(conflict["bounded_search"]["composition"]["detail"]["leftRoots"],json!(["one"]));
        let a=fragment("one",candidate(json!({"identity":{"name":"x"}}),json!([]))?);
        let z=json!({"roots":["two"],"decoded":{"complete":false,"values":[]}});
        let incomplete=compose(&json!([a,z]),&json!(["one","two"]),&mut b,&cancel)?;
        assert_eq!(incomplete["complete"],false);assert!(compose(&json!([a,z]),&json!(["one","three"]),&mut b,&cancel).is_err());Ok(())
    }
    #[test]fn partitions_by_actual_token_extent_without_shortening_any_original()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        let tokenizer=json!({"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]});
        let context=json!({"task":{"objective":{"identity":"Unfamiliar world"},"evidence":[
            {"root":"one","observation":"星".repeat(150)},{"root":"two","observation":"β".repeat(200)},
            {"root":"three","observation":"c".repeat(80)}]},"nativeKernels":["native.program"]});
        let split=partition(&context,&tokenizer,400,&mut b,&cancel)?;
        assert_eq!(split["partitioned"],true);
        let combined=rows(&split["groups"])?.iter().flat_map(|group|rows(&group["evidence"]).unwrap().iter().cloned()).collect::<Vec<_>>();
        assert_eq!(combined,*rows(&context["task"]["evidence"])?);
        assert!(rows(&split["groups"])?.iter().any(|g|g["roots"]==json!(["one"]))); // one original may itself exceed capacity
        let enough=partition(&context,&tokenizer,10000,&mut b,&cancel)?;
        assert_eq!(enough["partitioned"],false);
        assert_eq!(partition(&json!({"plain":"historical callable input"}),&tokenizer,400,&mut b,&cancel)?["partitioned"],false);
        assert_eq!(partition(&json!({"task":{"evidence":[{"root":"same"},{"root":"same"}]}}),&tokenizer,400,&mut b,&cancel)?["partitioned"],false);
        Ok(())
    }

    #[test]fn composed_methodology_improves_independent_native_lab_utility()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="At least three dialogue lines. Include two speakers.";
        let split=source.find(" Include").unwrap();
        let first=json!({"id":"lines","kind":"constraint","span":{"startByte":0,"endByte":split},
            "condition":{"from":"native","path":"/dialogueLines","op":"ge","value":3}});
        let second=json!({"id":"speakers","kind":"constraint","span":{"startByte":split+1,"endByte":source.len()},
            "condition":{"from":"native","path":"/speakerCount","op":"ge","value":2}});
        let policy=|rule:Value|json!({"schema":"asterion.written-method-rules/1","source":source,"rules":[rule]});
        let a=policy(first);let z=policy(second);
        let tree=|policy:&Value|creator_tree::type_proposal(&json!({"derivative":"K02","data":{"methodology":{"writtenPolicy":policy}},
            "objects":[],"assertions":[],"content":{},"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[]}));
        let composed=compose(&json!([fragment("one",tree(&a)?),fragment("two",tree(&z)?)]),&json!(["one","two"]),&mut b,&cancel)?;
        assert_eq!(composed["complete"],true);
        let native=creator_tree::materialize_proposal(&composed["values"][0]["value"])?;
        let full=&native["data"]["methodology"]["writtenPolicy"];
        // Independent expected outcomes, never fed to compose or the learned
        // decoder. The actual existing native written-policy evaluator runs
        // both baseline arms and the new composed rule set on each case.
        let cases=[(3,2,true),(2,2,false),(3,1,false),(2,1,false)];
        let mut accuracy=[0usize;3];
        for (lines,speakers,expected) in cases{
            let observed=json!({"dialogueLines":lines,"speakerCount":speakers});
            for (index,policy) in [&a,&z,full].iter().enumerate(){
                let actual=written_rules::evaluate(policy,&Value::Null,&observed,|_|Ok(()))?;
                accuracy[index]+=usize::from(actual["constraintsSatisfied"]==expected);
            }
        }
        assert_eq!(accuracy,[3,3,4]);
        let mut changed=z;changed["source"]=json!("At least four speakers.");
        let conflict=compose(&json!([fragment("one",tree(&a)?),fragment("two",tree(&changed)?)]),&json!(["one","two"]),&mut b,&cancel)?;
        assert_eq!(conflict["complete"],false);Ok(())
    }

    #[test]fn token_spans_cover_merges_across_source_boundaries_and_escaped_content()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let mut pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        pieces.insert("264".into(),json!([b'}',b',']));pieces.insert("265".into(),json!([b'}',b',',b'{']));
        let tokenizer=json!({"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,
            "merges":[[8+b'}' as usize,8+b',' as usize],[264,8+b'{' as usize]]});
        let context=json!({"available":{"evidence":"not the task roster"},"task":{"evidence":[
            {"root":"one","observation":"the string \"evidence\": [{}] is not a JSON boundary"},
            {"root":"two","observation":"other path \\ and 星"}],"objective":{"identity":"test"}}});
        let source=rows(&context["task"]["evidence"])?;
        let (count,per_source)=full_measure(&context,source,&tokenizer,1,&mut b,&cancel)?;
        assert_eq!(per_source,source.iter().map(serialized_len).collect::<Result<Vec<_>>>()?);
        assert!(count<serialized_len(&context)?+2);Ok(())
    }

}
