//! Exact weighted pronunciations from an owned, evidence-pinned grapheme/lexeme
//! lattice. No pronunciation vocabulary, linguistic claims or source weights
//! live in this runtime.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::AtomicBool;
#[path="native_phonology_fit.rs"]mod fit;
pub(super) use fit::fit as acquire;

fn text(value: &Value) -> Result<&str> {
    value.as_str().filter(|s| !s.is_empty()).ok_or_else(|| "E_TYPE: nonempty phonological identifier or literal".into())
}
fn extent(value: &Value) -> Result<usize> {
    Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: exact nonnegative pronunciation extent")?)?)
}
fn rows(value: &Value) -> Result<&[Value]> {
    value.as_array().map(Vec::as_slice).ok_or_else(|| "E_TYPE: ordered pronunciation records".into())
}
fn bytes(count: usize, slot: usize) -> Result<u64> {
    Ok((count as u64).checked_mul(slot as u64).ok_or("E_LIMIT: pronunciation memory")?)
}

#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
struct Unit<'a> {
    start: usize,
    end: usize,
    phone: u64,
    stress_milli: u64,
    boundary: &'a str,
}
#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
struct Silent<'a> { start: usize, end: usize, kind: &'a str }
struct LexicalEdge<'a> {
    id: &'a str,
    surface: Vec<char>,
    whole_word: bool,
    left: Vec<char>,
    right: Vec<char>,
    context: &'a [Value],
    units: Vec<Unit<'a>>,
    silent: Option<&'a str>,
    cost: u64,
}
struct Path<'a> {
    units: Vec<Unit<'a>>,
    silent: Vec<Silent<'a>>,
    derivation: Vec<&'a str>,
    cost: u64,
    reservation: u64,
}

fn edge<'a>(value: &'a Value, inventory: &BTreeSet<u64>) -> Result<LexicalEdge<'a>> {
    let literal = text(&value["surface"])?;
    let surface = literal.chars().collect::<Vec<_>>();
    let scope = text(&value["scope"])?;
    if !["word", "grapheme", "silent"].contains(&scope) {
        return Err("E_TYPE: file-owned word, grapheme or explicitly silent pronunciation edge".into());
    }
    let evidence = rows(&value["evidence"])?;
    if evidence.is_empty() || evidence.iter().any(|e| text(e).is_err()) {
        return Err("E_SCOPE: pronunciation edge requires its actual source evidence".into());
    }
    let rules = value.get("conditions").filter(|v| v.is_object());
    if value.get("conditions").is_some() && rules.is_none() {
        return Err("E_TYPE: contextual pronunciation conditions".into());
    }
    let literal_context = |key| -> Result<Vec<char>> { Ok(match rules.and_then(|v| v.get(key)) {
        Some(value) => text(value)?.chars().collect(),
        None => Vec::new(),
    }) };
    let context = rules.and_then(|v| v.get("tags")).map(rows).transpose()?.unwrap_or(&[]);
    if context.iter().any(|v| text(v).is_err()) {
        return Err("E_TYPE: pronunciation context tag".into());
    }
    let mut units = Vec::new();
    let mut previous_start = 0;
    let mut covered_end = 0;
    for unit in rows(&value["units"])? {
        let start = extent(&unit["start"])?;
        let end = extent(&unit["end"])?;
        let phone = unit["phone"].as_u64().ok_or("E_TYPE: inventory phone id")?;
        let stress_milli = unit["stressMilli"].as_u64().ok_or("E_TYPE: exact relative lexical stress")?;
        let boundary = text(&unit["boundary"])?;
        if previous_start > start || start >= end || end > surface.len() || !inventory.contains(&phone) ||
            stress_milli > 1000 || !["none", "syllable", "word", "phrase", "sentence"].contains(&boundary) {
            return Err("E_SCOPE: actual phone inventory, stress, ordering and literal surface anchors".into());
        }
        // Every nonspace grapheme within a sounding edge requires grounded
        // coverage. Multiple phones may intentionally share the same span.
        if covered_end < start && surface[covered_end..start].iter().any(|ch| !ch.is_whitespace()) {
            return Err("E_SCOPE: pronunciation edge leaves unsupported literal characters".into());
        }
        previous_start = start;
        covered_end = end.max(covered_end);
        units.push(Unit {start, end, phone, stress_milli, boundary});
    }
    let silent = if scope == "silent" {
        if !units.is_empty() { return Err("E_TYPE: silent alignment cannot emit phones".into()); }
        Some(text(&value["silenceKind"])?)
    } else {
        if units.is_empty() || surface[covered_end..].iter().any(|ch| !ch.is_whitespace()) {
            return Err("E_SCOPE: pronunciation edge has an incomplete sounding surface".into());
        }
        None
    };
    Ok(LexicalEdge {id: text(&value["id"])?, surface, whole_word: scope=="word", left: literal_context("left")?,
        right: literal_context("right")?, context, units, silent,
        cost: value["cost"].as_u64().ok_or("E_TYPE: nonnegative exact pronunciation path cost")?})
}

fn path_bytes(units: usize, silent: usize, derivation: usize) -> Result<u64> {
    bytes(units, std::mem::size_of::<Unit<'_>>())?.checked_add(bytes(silent, std::mem::size_of::<Silent<'_>>())?)
        .and_then(|n| n.checked_add(bytes(derivation, std::mem::size_of::<&str>()).ok()?))
        .and_then(|n| n.checked_add(256)).ok_or_else(|| "E_LIMIT: pronunciation path memory".into())
}
fn insert<'a>(list: &mut Vec<Path<'a>>, path: Path<'a>, maximum: usize, extent_bounded:bool, budget: &mut Budget, cancel: &AtomicBool) -> Result<()> {
    let mut replaced=None;
    for (i,old) in list.iter().enumerate() {
        budget.charge(path.units.len().saturating_add(path.silent.len()).saturating_add(path.derivation.len()) as u64+1,cancel)?;
        if (old.units.as_slice(), old.silent.as_slice()) == (path.units.as_slice(), path.silent.as_slice()) {
            if (path.cost, path.derivation.as_slice()) < (old.cost, old.derivation.as_slice()) {
                replaced=Some(i);
                break;
            } else {
                budget.release(path.reservation);
                return Ok(());
            }
        }
    }
    if let Some(i)=replaced{let retired=list.remove(i);budget.release(retired.reservation);}
    let path_work = path.units.len().saturating_add(path.silent.len()) as u64;
    budget.charge((list.len() as u64+1).saturating_mul(path_work.saturating_add(1)),cancel)?;
    let position=list.partition_point(|old| (old.cost,old.units.as_slice(),old.silent.as_slice()) <=
        (path.cost,path.units.as_slice(),path.silent.as_slice()));
    let unit_count=path.units.len();list.insert(position,path);
    // Under an actual signed phone capacity, prefixes with different phone
    // counts cannot dominate each other: a low-cost long prefix may leave no
    // room for the rest of the utterance. Keep the existing ambiguity
    // frontier independently for each reachable phone extent.
    if extent_bounded{
        let count=list.iter().filter(|v|v.units.len()==unit_count).count();
        if count>maximum{if let Some(at)=list.iter().rposition(|v|v.units.len()==unit_count){budget.release(list.remove(at).reservation);}}
    }else if list.len()>maximum { if let Some(retired)=list.pop(){budget.release(retired.reservation);} }
    Ok(())
}

pub fn resolve(model: &Value, request: &Value, policy: &Value, budget: &mut Budget, cancel: &AtomicBool) -> Result<Value> {
    if model["schema"]!="asterion.pronunciation-lattice/1" || text(&request["locale"])?!=text(&model["locale"])? {
        return Err("E_SCOPE: exact source-owned pronunciation lattice locale".into());
    }
    let revision=text(&model["revision"])?;
    let maximum=extent(&policy["maximumAlternatives"])?;
    let keep=maximum.checked_add(1).ok_or("E_LIMIT: alternative frontier")?;
    let max_transitions=extent(&policy["maximumTransitions"])?;
    let maximum_units=policy.get("maximumUnits").map(extent).transpose()?;
    if maximum_units==Some(0){return Err("E_RANGE: actual pronunciation phone capacity".into())}
    let ambiguity=policy["ambiguityCost"].as_u64().ok_or("E_TYPE: exact material pronunciation margin")?;
    let text_value=text(&request["text"])?;
    let extent_bytes=crate::native_program::value_bytes(model,budget.max_bytes,0)?;
    let request_bytes=crate::native_program::value_bytes(request,budget.max_bytes,0)?;
    budget.reserve(extent_bytes.checked_add(request_bytes).and_then(|n| n.checked_mul(4)).ok_or("E_LIMIT: pronunciation model indexing")?)?;
    budget.charge(extent_bytes/8+request_bytes/8+1,cancel)?;
    let utterance=text_value.chars().collect::<Vec<_>>();
    let policy_rows=rows(&model["rows"])?;
    if maximum==0||max_transitions==0||utterance.len()>extent(&policy["maximumScalars"])?||
        policy_rows.is_empty()||policy_rows.len()>extent(&policy["maximumEdges"])? {
        return Err("E_BUDGET: complete captured pronunciation frontier".into());
    }
    // A selected language span keeps its real neighbors. Otherwise slicing
    // a word could fabricate a word boundary or discard an acquired rule's
    // original left/right context. Edges still emit only inside this span.
    let literal_scope=if let Some(scope)=request.get("literalScope").filter(|v|!v.is_null()){
        if scope.as_object().is_none_or(|fields|fields.len()!=3||
            !["text","startScalar","endScalar"].iter().all(|key|fields.contains_key(*key))){
            return Err("E_TYPE: exact original pronunciation literal scope".into());
        }
        let original=text(&scope["text"])?;
        budget.charge(u64::try_from(original.len())?.saturating_add(1),cancel)?;
        let original=original.chars().collect::<Vec<_>>();
        let start=extent(&scope["startScalar"])?;let end=extent(&scope["endScalar"])?;
        if original.len()>extent(&policy["maximumScalars"])?||start>=end||
            original.get(start..end)!=Some(utterance.as_slice()){
            return Err("E_SCOPE: pronunciation span differs from its complete original transcript".into());
        }
        Some((original,start))
    }else{None};
    let (literal,origin):(&[char],usize)=match &literal_scope{
        Some((original,start))=>(original.as_slice(),*start),None=>(utterance.as_slice(),0),
    };
    let mut tags=BTreeMap::<(usize,usize), BTreeSet<&str>>::new();
    if let Some(context)=request.get("context") {
        for source in rows(context)? {
            let start=extent(&source["start"])?;
            let end=extent(&source["end"])?;
            text(&source["provenance"])?;
            if start>=end||end>utterance.len(){return Err("E_SCOPE: actual linguistic context span".into());}
            let bucket=tags.entry((start,end)).or_default();
            for tag in rows(&source["tags"])? { budget.charge(1,cancel)?;bucket.insert(text(tag)?); }
        }
    }
    let mut inventory=BTreeSet::<u64>::new();
    for phone in rows(&model["phones"])? {
        let id=phone.as_u64().filter(|id|*id>0).ok_or("E_TYPE: actual phonetic inventory id")?;
        if !inventory.insert(id){return Err("E_SCOPE: repeated phone identity".into());}
    }
    let mut index=BTreeMap::<char,Vec<LexicalEdge<'_>>>::new();
    let mut ids=BTreeSet::new();
    for row in policy_rows {
        let candidate=edge(row,&inventory)?;
        if !ids.insert(candidate.id){return Err("E_SCOPE: duplicate lexical route identity".into());}
        index.entry(candidate.surface[0]).or_default().push(candidate);
    }

    let frontier_slots=utterance.len().checked_add(1).ok_or("E_LIMIT: exact scalar frontier")?;
    budget.reserve(bytes(frontier_slots,std::mem::size_of::<Vec<Path<'_>>>())?)?;
    let mut frontier=(0..frontier_slots).map(|_|Vec::<Path<'_>>::new()).collect::<Vec<_>>();
    let empty_reservation=path_bytes(0,0,0)?;
    budget.reserve(empty_reservation)?;
    frontier[0].push(Path{units:Vec::new(),silent:Vec::new(),derivation:Vec::new(),cost:0,reservation:empty_reservation});
    let mut transitions=0usize;
    for position in 0..utterance.len() {
        budget.charge(1,cancel)?;
        let previous=std::mem::take(&mut frontier[position]);
        if previous.is_empty() {continue;}
        let candidates=index.get(&utterance[position]).map(Vec::as_slice).unwrap_or(&[]);
        // Whitespace advances the literal cursor without manufacturing
        // pronounced phones, and source edges can specify other silences.
        let skip_space=utterance[position].is_whitespace();
        for candidate in candidates.iter().map(Some).chain(skip_space.then_some(None)){
            let (after, match_cost)=match candidate {
                Some(e)=>{
                    let end=position.checked_add(e.surface.len()).ok_or("E_LIMIT: pronunciation literal span")?;
                    let original_start=origin.checked_add(position).ok_or("E_LIMIT: pronunciation original scalar start")?;
                    let original_end=origin.checked_add(end).ok_or("E_LIMIT: pronunciation original scalar end")?;
                    let match_cost=e.surface.len().saturating_add(e.left.len()).saturating_add(e.right.len())
                        .saturating_add(e.context.len()).saturating_add(16);
                    budget.charge(match_cost as u64,cancel)?;
                    let word_break=|p:Option<&char>|!p.is_some_and(|c|c.is_alphanumeric());
                    if utterance.get(position..end)!=Some(e.surface.as_slice()) ||
                        (e.whole_word&&(!word_break(original_start.checked_sub(1).and_then(|i|literal.get(i)))||!word_break(literal.get(original_end)))) ||
                        original_start.checked_sub(e.left.len()).and_then(|i|literal.get(i..original_start))!=Some(e.left.as_slice()) ||
                        original_end.checked_add(e.right.len()).and_then(|i|literal.get(original_end..i))!=Some(e.right.as_slice()) ||
                        (!e.context.is_empty()&&!tags.get(&(position,end)).is_some_and(|set|e.context.iter().all(|v|v.as_str().is_some_and(|tag|set.contains(tag))))) {continue;}
                    (end, e.cost)
                },
                None=>(position+1, 0)
            };
            for old in &previous {
                transitions=transitions.checked_add(1).ok_or("E_LIMIT: pronunciation transitions")?;
                if transitions>max_transitions{return Err("E_BUDGET: complete pronunciation transitions exceed policy".into());}
                let more_units=candidate.map_or(0,|edge|edge.units.len());
                let silence=candidate.and_then(|edge|edge.silent);
                let unit_count=old.units.len().checked_add(more_units).ok_or("E_LIMIT: pronunciation units")?;
                if maximum_units.is_some_and(|n|unit_count>n){continue}
                let silence_count=old.silent.len().checked_add(silence.is_some() as usize).ok_or("E_LIMIT: silent alignments")?;
                let derivation_count=old.derivation.len().checked_add(candidate.is_some() as usize).ok_or("E_LIMIT: pronunciation route")?;
                let reservation=path_bytes(unit_count,silence_count,derivation_count)?;
                budget.charge(reservation/16+1,cancel)?;budget.reserve(reservation)?;
                let mut units=Vec::with_capacity(unit_count);units.extend_from_slice(&old.units);
                let mut silent=Vec::with_capacity(silence_count);silent.extend_from_slice(&old.silent);
                let mut derivation=Vec::with_capacity(derivation_count);derivation.extend_from_slice(&old.derivation);
                if let Some(edge)=candidate {
                    units.extend(edge.units.iter().map(|u|Unit{start:u.start+position,end:u.end+position,..(*u).clone()}));
                    if let Some(kind)=edge.silent{silent.push(Silent{start:position,end:after,kind});}
                    derivation.push(edge.id);
                }
                insert(&mut frontier[after],Path{units,silent,derivation,
                    cost:old.cost.checked_add(match_cost).ok_or("E_LIMIT: exact pronunciation cost")?,reservation},keep,maximum_units.is_some(),budget,cancel)?;
            }
        }
        for retired in previous{budget.release(retired.reservation);}
    }
    let alternatives=frontier.last().ok_or("E_INTEGRITY: pronunciation final frontier")?;
    if alternatives.is_empty(){
        return Ok(json!({"complete":true,"values":[],"state":"unresolved-literal-coverage","sourceRevision":revision}));
    }
    let best=alternatives[0].cost;
    let retained=alternatives.iter().take_while(|path|path.cost-best<=ambiguity).collect::<Vec<_>>();
    let complete=retained.len()<=maximum;
    let mut result=Vec::new();
    for path in retained.into_iter().take(maximum){
        if path.units.is_empty(){continue;}
        let slots=path.units.len().checked_add(path.silent.len()).and_then(|n|n.checked_add(path.derivation.len())).ok_or("E_LIMIT: typed pronunciation result")?;
        budget.reserve(bytes(slots,384)?)?;
        budget.charge(slots as u64*8+1,cancel)?;
        let units=path.units.iter().map(|p|json!({"phone":p.phone,"start":p.start,"end":p.end,"stress":p.stress_milli as f64/1000.,"boundary":p.boundary})).collect::<Vec<_>>();
        let skipped=path.silent.iter().map(|p|json!({"start":p.start,"end":p.end,"kind":p.kind})).collect::<Vec<_>>();
        result.push(json!({"value":{"units":units,"skipped":skipped,"language":request["locale"],
            "derivation":path.derivation,"sourceRevision":revision},"cost":path.cost}));
    }
    Ok(json!({"complete":complete,"values":result,"state":if complete{"grounded-owned-pronunciation"}else{"pronunciation-alternatives-truncated"},
        "sourceRevision":revision,"exactIntegerPathCosts":true}))
}

#[cfg(test)]
mod future_acceptance {
    use super::*;

    fn lexical(id:&str,surface:&str,phone:u64,cost:u64,scope:&str)->Value{
        json!({"id":id,"surface":surface,"scope":scope,"cost":cost,"evidence":["synthetic-fixture-only"],
            "units":[{"phone":phone,"start":0,"end":surface.chars().count(),"stressMilli":700,"boundary":"syllable"}]})
    }

    fn model()->Value{
        let mut tagged=lexical("A","lé",1,1,"word");
        tagged["conditions"]=json!({"tags":["lemma-test:verb"]});
        let mut explicit_context=lexical("B","lé",2,4,"word");
        explicit_context["conditions"]=json!({"right":" é!"});
        json!({"schema":"asterion.pronunciation-lattice/1","revision":"fixture:1","locale":"qaa",
            "phones":[1,2,3,4],"rows":[tagged,explicit_context,lexical("bare","lé",3,6,"word"),
                lexical("lit","é",4,1,"grapheme"),{"id":"silence","surface":"!","scope":"silent","silenceKind":"phrase-boundary",
                    "cost":2,"evidence":["synthetic-fixture-only"],"units":[]}]})
    }

    fn policy()->Value{
        json!({"maximumAlternatives":4,"maximumTransitions":100,"maximumEdges":20,"maximumScalars":100,"ambiguityCost":0})
    }

    #[test]
    fn covered_unicode_routes_compose_costs_and_source_pinned_local_tags(){
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1_000_000,1_000_000);
        let mut request=json!({"locale":"qaa","text":"lé é!"});
        let untagged=resolve(&model(),&request,&policy(),&mut budget,&cancel).unwrap();
        assert_eq!(untagged["values"][0]["cost"],7); // scoped word 4 + grapheme 1 + silence 2
        assert_eq!(untagged["values"][0]["value"]["units"][0]["phone"],2);
        request["context"]=json!([{"start":0,"end":2,"tags":["lemma-test:verb"],"provenance":"fixture:1"}]);
        let tagged=resolve(&model(),&request,&policy(),&mut budget,&cancel).unwrap();
        assert_eq!(tagged["values"][0]["cost"],4); // tag matches exact first word span
        assert_eq!(tagged["values"][0]["value"]["units"][0]["phone"],1);
        assert_eq!(tagged["values"][0]["value"]["units"][1]["start"],3); // scalar, not UTF-8 byte
        assert_eq!(tagged["values"][0]["value"]["skipped"][0]["start"],4);
    }

    #[test]
    fn phone_capacity_keeps_viable_longer_path_without_truncating_literal(){
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(8<<20,1_000_000);
        let mut routes=vec![lexical("a","a",1,2,"grapheme"),lexical("b","b",2,2,"grapheme"),lexical("c","c",3,1,"grapheme")];
        for id in 4..7{
            let mut long=lexical(&format!("cheap-{id}"),"ab",id,0,"grapheme");
            long["units"]=json!([{"phone":id,"start":0,"end":2,"stressMilli":500,"boundary":"none"},
                {"phone":1,"start":0,"end":2,"stressMilli":500,"boundary":"none"},{"phone":2,"start":0,"end":2,"stressMilli":500,"boundary":"none"}]);
            routes.push(long);
        }
        let lattice=json!({"schema":"asterion.pronunciation-lattice/1","revision":"fixture:cap","locale":"qaa","phones":[1,2,3,4,5,6],"rows":routes});
        let request=json!({"locale":"qaa","text":"abc"});let mut limits=policy();
        limits["maximumAlternatives"]=json!(1);limits["maximumUnits"]=json!(3);
        let solved=resolve(&lattice,&request,&limits,&mut budget,&cancel).unwrap();
        assert_eq!(solved["complete"],true);assert_eq!(solved["values"].as_array().unwrap().len(),1);
        assert_eq!(solved["values"][0]["value"]["units"].as_array().unwrap().iter().map(|r|r["phone"].as_u64().unwrap()).collect::<Vec<_>>(),vec![1,2,3]);
    }

    #[test]
    fn exact_tie_is_material_and_frontier_truncation_cannot_resolve_it(){
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1_000_000,1_000_000);
        let mut law=model();law["rows"][2]["cost"]=json!(4);
        let request=json!({"locale":"qaa","text":"lé é!"});
        let tied=resolve(&law,&request,&policy(),&mut budget,&cancel).unwrap();
        assert_eq!(tied["values"].as_array().unwrap().len(),2);
        let mut truncated=policy();truncated["maximumAlternatives"]=json!(1);
        let limited=resolve(&law,&request,&truncated,&mut budget,&cancel).unwrap();
        assert_eq!(limited["complete"],false);
        truncated["maximumTransitions"]=json!(1);
        assert!(resolve(&law,&request,&truncated,&mut budget,&cancel).is_err());
    }
}
