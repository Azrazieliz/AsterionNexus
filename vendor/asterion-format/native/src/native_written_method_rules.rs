//! Evaluate reviewed, source-anchored rules for authored K02. The host supplies
//! observations and constructed state, never the rule or its exception.
use crate::Result;
use serde_json::{json, Value};
use std::collections::BTreeSet;

fn shape(value: &Value, required: &[&str], optional: &[&str]) -> Result<()> {
    let fields = value.as_object().ok_or("E_TYPE: written Methodology record")?;
    if !required.iter().all(|key| fields.contains_key(*key))
        || fields.keys().any(|key| !required.contains(&key.as_str()) && !optional.contains(&key.as_str()))
    {
        return Err("E_TYPE: exact written Methodology fields required".into());
    }
    Ok(())
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Check { Pass, Fail, Unknown }

fn scalar(value: &Value) -> bool {
    value.is_boolean() || value.as_i64().is_some() ||
        value.as_str().is_some_and(|s| s.len() <= 4096 && !s.contains('\0'))
}

fn predicate(row: &Value, case: &Value, native: &Value) -> Result<Check> {
    shape(row, &["from", "path", "op", "value"], &["unit"])?;
    let root = match row["from"].as_str() {
        Some("case") => case,
        Some("native") => native,
        _ => return Err("E_SCOPE: written rule operand must address the case or produced state".into()),
    };
    let path = row["path"].as_str()
        .filter(|s| s.starts_with('/') && s.len() <= 2048)
        .ok_or("E_TYPE: exact written rule operand path")?;
    if path.as_bytes().iter().enumerate().any(|(i, x)| *x == b'~' &&
        !matches!(path.as_bytes().get(i+1), Some(b'0' | b'1'))) {
        return Err("E_TYPE: malformed written rule pointer escape".into());
    }
    let op = row["op"].as_str().ok_or("E_TYPE: written rule comparator")?;
    let expected = &row["value"];
    if !scalar(expected) || !matches!(op, "eq" | "ne" | "lt" | "le" | "gt" | "ge") ||
        (!matches!(op,"eq"|"ne") && expected.as_i64().is_none()) {
        return Err("E_TYPE: written rule comparator and operand disagree".into());
    }
    let observed = root.pointer(path);
    let actual = if let Some(unit)=row.get("unit"){
        let unit=unit.as_str().filter(|s|!s.trim().is_empty()&&s.len()<=64)
            .ok_or("E_TYPE: written rule quantity unit")?;
        if expected.as_i64().is_none(){return Err("E_TYPE: written quantity threshold is not an exact integer".into());}
        observed.filter(|v| v["unit"].as_str()==Some(unit)).and_then(|v|v.get("value"))
    }else{observed};
    let Some(actual) = actual.filter(|v| v.is_boolean() || v.as_i64().is_some() || v.is_string())
        else { return Ok(Check::Unknown); };
    if actual.is_boolean() != expected.is_boolean() || actual.is_string() != expected.is_string() {
        return Ok(Check::Unknown);
    }
    let pass = match op {
        "eq" => actual == expected,
        "ne" => actual != expected,
        "lt" => actual.as_i64() < expected.as_i64(),
        "le" => actual.as_i64() <= expected.as_i64(),
        "gt" => actual.as_i64() > expected.as_i64(),
        "ge" => actual.as_i64() >= expected.as_i64(),
        _ => unreachable!(),
    };
    Ok(if pass { Check::Pass } else { Check::Fail })
}

fn compare_observations(row: &Value, case: &Value, native: &Value, version:u8,
                        charge: &mut impl FnMut(u64) -> Result<()>) -> Result<Check> {
    shape(row, &["left","right","op"], if version>=6 {&["unit","type"]} else {&["unit"]})?;
    let op = row["op"].as_str().filter(|op| matches!(*op,"eq"|"ne"|"lt"|"le"|"gt"|"ge"))
        .ok_or("E_TYPE: relational written comparator")?;
    let unit = row.get("unit").map(|v| v.as_str().filter(|s| !s.trim().is_empty() && s.len() <= 64)
        .ok_or("E_TYPE: relational written common unit")).transpose()?;
    let kind=match row.get("type") {
        None=>"integer",
        Some(value)=>value.as_str().filter(|s|matches!(*s,"integer"|"boolean"|"string")).ok_or("E_TYPE: relational observation kind")?,
    };
    if kind!="integer" && (unit.is_some() || !matches!(op,"eq"|"ne")) {
        return Err("E_TYPE: categorical relation needs exact equality or inequality without unit".into());
    }
    let observed = |address: &Value| -> Result<Option<&Value>> {
        shape(address, &["from","path"], &[])?;
        let root = match address["from"].as_str() {
            Some("case") => case, Some("native") => native,
            _ => return Err("E_SCOPE: relational written observation scope".into()),
        };
        let path = address["path"].as_str().filter(|s| s.starts_with('/') && s.len() <= 2048)
            .ok_or("E_TYPE: relational written observation path")?;
        if path.as_bytes().iter().enumerate().any(|(i,x)| *x == b'~' &&
            !matches!(path.as_bytes().get(i+1), Some(b'0' | b'1'))) {
            return Err("E_TYPE: malformed written observation pointer escape".into());
        }
        let value = match unit {
            None => root.pointer(path),
            Some(unit) => root.pointer(path).filter(|v| v["unit"].as_str() == Some(unit)).and_then(|v| v.get("value")),
        };
        Ok(value.filter(|v|match kind {
            "integer"=>v.as_i64().is_some(), "boolean"=>v.is_boolean(),
            "string"=>v.is_string(), _=>false,
        }))
    };
    let (Some(left), Some(right)) = (observed(&row["left"])?, observed(&row["right"])?) else {
        return Ok(Check::Unknown);
    };
    if kind=="string" {
        charge((left.as_str().unwrap_or("").len() as u64).saturating_add(right.as_str().unwrap_or("").len() as u64))?;
    }
    let pass = match op {
        "eq" => left == right, "ne" => left != right,
        "lt" => left.as_i64() < right.as_i64(), "le" => left.as_i64() <= right.as_i64(),
        "gt" => left.as_i64() > right.as_i64(), "ge" => left.as_i64() >= right.as_i64(), _ => unreachable!(),
    };
    Ok(if pass { Check::Pass } else { Check::Fail })
}

fn ratio(row: &Value, case: &Value, native: &Value) -> Result<Check> {
    shape(row, &["left","right","op","numerator","denominator"], &["unit"])?;
    let factor = |key: &str| row[key].as_i64().filter(|x| *x > 0).ok_or("E_TYPE: positive exact ratio factor");
    let (n,d) = (factor("numerator")?, factor("denominator")?);
    let op = row["op"].as_str().filter(|op| matches!(*op,"eq"|"ne"|"lt"|"le"|"gt"|"ge"))
        .ok_or("E_TYPE: exact written proportion comparator")?;
    let unit = row.get("unit").map(|v| v.as_str().filter(|s| !s.trim().is_empty() && s.len() <= 64)
        .ok_or("E_TYPE: written proportion common unit")).transpose()?;
    let observed = |address: &Value| -> Result<Option<i64>> {
        shape(address, &["from","path"], &[])?;
        let root = match address["from"].as_str() {
            Some("case") => case, Some("native") => native,
            _ => return Err("E_TYPE: written proportion observation scope".into()),
        };
        let path = address["path"].as_str().filter(|s| s.starts_with('/') && s.len() <= 2048)
            .ok_or("E_TYPE: written proportion observation path")?;
        if path.as_bytes().iter().enumerate().any(|(i,x)| *x == b'~' &&
            !matches!(path.as_bytes().get(i+1), Some(b'0' | b'1'))) {
            return Err("E_TYPE: malformed written proportion pointer escape".into());
        }
        let value = root.pointer(path);
        let value = match unit {
            None => value,
            Some(unit) => value.filter(|v| v["unit"].as_str() == Some(unit)).and_then(|v| v.get("value")),
        };
        Ok(value.and_then(Value::as_i64))
    };
    let (Some(left), Some(right)) = (observed(&row["left"])?, observed(&row["right"])?) else {
        return Ok(Check::Unknown);
    };
    if left < 0 || right <= 0 { return Ok(Check::Unknown); }
    let left = i128::from(left) * i128::from(d);
    let right = i128::from(right) * i128::from(n);
    let pass = match op {
        "eq" => left == right, "ne" => left != right, "lt" => left < right, "le" => left <= right,
        "gt" => left > right, "ge" => left >= right, _ => unreachable!(),
    };
    Ok(if pass { Check::Pass } else { Check::Fail })
}

fn observed_event_order(graph:&Value,before:&str,after:&str,charge:&mut impl FnMut(u64)->Result<()>)->Result<Check>{
    use std::collections::{BTreeMap,BTreeSet,VecDeque};
    if graph["schema"]!="asterion.writing-observed-event-order/1"||graph["canonicalTruth"]!=false||
        graph["independentAcceptance"]!=false{return Ok(Check::Unknown)}
    let Some(edges)=graph["edges"].as_array()else{return Ok(Check::Unknown)};
    let mut links=BTreeMap::<&str,BTreeSet<&str>>::new();
    for row in edges{
        let(Some(a),Some(z))=(row["before"].as_str(),row["after"].as_str())else{return Ok(Check::Unknown)};
        if a.is_empty()||z.is_empty()||a==z{return Ok(Check::Unknown)}
        charge((a.len()+z.len())as u64+1)?;
        links.entry(a).or_default().insert(z);
    }
    let mut has_path=|start:&str,end:&str|->Result<bool>{
        let mut visited=BTreeSet::<String>::new();let mut queue=VecDeque::from([start.to_owned()]);
        while let Some(at)=queue.pop_front(){
            charge(at.len()as u64+1)?;
            if !visited.insert(at.clone()){continue}
            if at==end{return Ok(true)}
            for next in links.get(at.as_str()).into_iter().flatten(){if !visited.contains(*next){queue.push_back((*next).to_owned())}}
        }Ok(false)
    };
    let forward=has_path(before,after)?;let reverse=has_path(after,before)?;
    // No ordering from presentation position, no arbitrary topological
    // totalisation. A cycle or absent relation is unknown, not failure.
    Ok(match (forward,reverse){(true,false)=>Check::Pass,(false,true)=>Check::Fail,_=>Check::Unknown})
}

fn procedure(rule: &Value, case: &Value, native: &Value, version:u8,
             charge: &mut impl FnMut(u64) -> Result<()>) -> Result<Check> {
    shape(rule, &["trace", "before", "after"], &[])?;
    let step = |key: &str| rule[key].as_str().filter(|s| !s.trim().is_empty() &&
        s.len() <= 4096 && !s.contains('\0')).ok_or("E_TYPE: exact observed procedure step");
    let (before,after) = (step("before")?,step("after")?);
    if before == after { return Err("E_TYPE: procedural order needs distinct steps".into()); }
    let trace = &rule["trace"];
    shape(trace, &["from","path"], &[])?;
    let root = match trace["from"].as_str() {
        Some("case") => case, Some("native") => native,
        _ => return Err("E_SCOPE: procedure must address an observed case or produced trace".into()),
    };
    let path=trace["path"].as_str().filter(|s| s.starts_with('/') && s.len() <= 2048)
        .ok_or("E_TYPE: exact written procedure trace path")?;
    if path.as_bytes().iter().enumerate().any(|(i,x)| *x == b'~' &&
        !matches!(path.as_bytes().get(i+1), Some(b'0' | b'1'))) {
        return Err("E_TYPE: malformed written procedure pointer escape".into());
    }
    let Some(observation)=root.pointer(path)else{return Ok(Check::Unknown)};
    if version>=7&&trace["from"]=="native"&&path.starts_with("/writing/semantic/eventOrder/")&&observation.is_object(){
        return observed_event_order(observation,before,after,charge);
    }
    let Some(rows) = observation.as_array() else {return Ok(Check::Unknown);};
    let (mut first, mut second) = (None, None);
    for (index, row) in rows.iter().enumerate() {
        let Some(id) = row.as_str() else { return Ok(Check::Unknown); };
        charge((id.len() as u64).div_ceil(16)+1)?;
        let slot=if id==before {&mut first} else if id==after {&mut second} else {continue;};
        if slot.replace(index).is_some() {return Ok(Check::Unknown);}
    }
    Ok(match (first,second) {
        (Some(a),Some(b)) if a < b => Check::Pass,
        (Some(_),Some(_)) => Check::Fail,
        _ => Check::Unknown,
    })
}

/// A policy without every observation is not automatically false: it may
/// still be known by a decisive sibling. Otherwise the unknown propagates.
fn condition(row: &Value, case: &Value, native: &Value, version: u8, depth: u8,
             charge: &mut impl FnMut(u64) -> Result<()>) -> Result<Check> {
    if depth > 16 { return Err("E_RESOURCE: authored expression nesting exceeds the admitted depth".into()); }
    charge(2048)?;
    if version >= 2 {
        if let Some(fields) = row.as_object().filter(|fields| fields.len() == 1) {
            if version >= 5 {
                if let Some(row) = fields.get("compare") { return compare_observations(row, case, native, version, charge); }
            }
            if version >= 4 {
                if let Some(row) = fields.get("procedure") { return procedure(row, case, native, version, charge); }
            }
            if version >= 3 {
                if let Some(row) = fields.get("ratio") { return ratio(row, case, native); }
            }
            if let Some(child) = fields.get("not") {
                return Ok(match condition(child, case, native, version, depth + 1, charge)? {
                    Check::Pass => Check::Fail, Check::Fail => Check::Pass, Check::Unknown => Check::Unknown,
                });
            }
            if let Some(children) = fields.get("all").or_else(|| fields.get("any")) {
                let children = children.as_array().filter(|rows| !rows.is_empty())
                    .ok_or("E_TYPE: authored Boolean groups must have operands")?;
                let decisive = if fields.contains_key("all") { Check::Fail } else { Check::Pass };
                let (mut matched, mut unknown) = (false, false);
                for child in children {
                    let result = condition(child, case, native, version, depth + 1, charge)?;
                    matched |= result == decisive;
                    unknown |= result == Check::Unknown;
                }
                return Ok(if matched { decisive } else if unknown { Check::Unknown }
                    else if decisive == Check::Pass { Check::Fail } else { Check::Pass });
            }
        }
    }
    predicate(row, case, native)
}

/// A failed or unknown binding rule does not admit a construction. Preference
/// trace is independent. A quoted source span is evidence, not an instruction
/// to interpret prose in Laboratory or a claim that its review was correct.
pub(crate) fn evaluate(policy: &Value, case: &Value, native: &Value,
                        mut charge: impl FnMut(u64) -> Result<()>) -> Result<Value> {
    shape(policy, &["schema", "source", "rules"], &[])?;
    let version = match policy["schema"].as_str() {
        Some("asterion.written-method-rules/1") => 1,
        Some("asterion.written-method-rules/2") => 2,
        Some("asterion.written-method-rules/3") => 3,
        Some("asterion.written-method-rules/4") => 4,
        Some("asterion.written-method-rules/5") => 5,
        Some("asterion.written-method-rules/6") => 6,
        Some("asterion.written-method-rules/7") => 7,
        _ => return Err("E_TYPE: authored rule schema".into()),
    };
    let source = policy["source"].as_str().filter(|s| !s.trim().is_empty())
        .ok_or("E_EVIDENCE: exact written Methodology source")?;
    charge(source.len() as u64 + 1)?;
    let rules = policy["rules"].as_array().filter(|v| !v.is_empty() && v.len() <= 4096)
        .ok_or("E_RESOURCE: authored rule collection")?;
    let mut ids = BTreeSet::new();
    let mut trace = Vec::new();
    let mut admitted = true;
    for rule in rules {
        charge(1)?;
        shape(rule, &["id", "kind", "span", "condition"], &["exceptions"])?;
        let id = rule["id"].as_str().filter(|s| !s.is_empty() && s.len() <= 128 &&
            s.bytes().all(|x| x.is_ascii_alphanumeric() || matches!(x, b'-' | b'_' | b'.')))
            .ok_or("E_TYPE: written rule identifier")?;
        if !ids.insert(id) { return Err("E_IDENTITY: duplicate written rule identifier".into()); }
        let kind = match rule["kind"].as_str() {
            Some("constraint") => "constraint",
            Some("preference") => "preference",
            _ => return Err("E_TYPE: authored rule needs a constraint or preference class".into()),
        };
        let span = &rule["span"];
        shape(span, &["startByte", "endByte"], &[])?;
        let offset = |k: &str| span[k].as_u64().and_then(|n| usize::try_from(n).ok())
            .ok_or("E_EVIDENCE: invalid written rule byte offset");
        let (start, end) = (offset("startByte")?, offset("endByte")?);
        if !source.get(start..end).is_some_and(|s| !s.trim().is_empty()) {
            return Err("E_EVIDENCE: rule not anchored in the exact written source".into());
        }
        let primary = condition(&rule["condition"], case, native, version, 0, &mut charge)?;
        let mut exception_pass = None;
        let mut exception_unknown = false;
        if let Some(exceptions) = rule.get("exceptions") {
            let exceptions = exceptions.as_array().filter(|v| !v.is_empty() && v.len() <= 64)
                .ok_or("E_RESOURCE: authored rule exceptions")?;
            for (index, exception) in exceptions.iter().enumerate() {
                match condition(exception, case, native, version, 0, &mut charge)? {
                    Check::Pass if exception_pass.is_none() => exception_pass = Some(index),
                    Check::Unknown => exception_unknown = true,
                    _ => {}
                }
            }
        }
        let status = if exception_pass.is_some() { "exempt" }
            else if primary == Check::Pass { "satisfied" }
            else if primary == Check::Unknown || exception_unknown { "insufficient-observation" }
            else { "not-satisfied" };
        if kind == "constraint" && !matches!(status, "exempt" | "satisfied") { admitted = false; }
        trace.push(json!({"rule":id,"kind":kind,"span":span,"status":status,"matchedException":exception_pass}));
    }
    Ok(json!({"schema":"asterion.written-method-evaluation/1","constraintsSatisfied":admitted,"trace":trace}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn measured_event_partial_order_is_not_fabricated_total_order() -> Result<()> {
        let rule=json!({"procedure":{"trace":{"from":"native","path":"/writing/semantic/eventOrder/chapter"},"before":"A","after":"C"}});
        let run=|edges:Value,version|condition(&rule,&Value::Null,&json!({"writing":{"semantic":{"eventOrder":{"chapter":{
            "schema":"asterion.writing-observed-event-order/1","edges":edges,"canonicalTruth":false,"independentAcceptance":false}}}}}),version,0,&mut |_|Ok(()));
        assert!(run(json!([{"before":"A","after":"B"},{"before":"B","after":"C"}]),7)?==Check::Pass);
        assert!(run(json!([{"before":"C","after":"B"},{"before":"B","after":"A"}]),7)?==Check::Fail);
        assert!(run(json!([{"before":"A","after":"B"},{"before":"C","after":"B"}]),7)?==Check::Unknown);
        assert!(run(json!([{"before":"A","after":"C"},{"before":"C","after":"A"}]),7)?==Check::Unknown);
        assert!(run(json!([{"before":"A","after":"C"}]),6)?==Check::Unknown);
        Ok(())
    }
    #[test]
    fn actual_procedure_order_distinguishes_reverse_missing_and_repeated_events() -> Result<()> {
        let rule=json!({"procedure":{"trace":{"from":"native","path":"/steps"},
            "before":"sand","after":"finish"}});
        let run=|steps:Value| condition(&rule,&Value::Null,&json!({"steps":steps}),4,0,&mut |_|Ok(()));
        assert!(run(json!(["sand","clean","finish"]))? == Check::Pass);
        assert!(run(json!(["finish","sand"]))? == Check::Fail);
        assert!(run(json!(["sand","clean"]))? == Check::Unknown);
        assert!(run(json!(["sand","finish","sand"]))? == Check::Unknown);
        assert!(run(json!(["sand",13,"finish"]))? == Check::Unknown);
        assert!(run(Value::Null)? == Check::Unknown);
        assert!(condition(&rule,&Value::Null,&Value::Null,3,0,&mut |_|Ok(())).is_err());
        Ok(())
    }

    #[test]
    fn typed_reference_comparison_keeps_unknown_and_uses_actual_source() -> Result<()> {
        let rule=json!({"compare":{"left":{"from":"native","path":"/material"},
            "right":{"from":"case","path":"/material"},"op":"eq","type":"string"}});
        let case=json!({"material":"material.wood"});
        let run=|native:&Value,vers|condition(&rule,&case,native,vers,0,&mut |_|Ok(()));
        assert!(run(&json!({"material":"material.wood"}),6)?==Check::Pass);
        assert!(run(&json!({"material":"material.amber"}),6)?==Check::Fail);
        assert!(run(&json!({"material":true}),6)?==Check::Unknown);
        assert!(run(&json!({}),6)?==Check::Unknown);
        assert!(run(&json!({"material":"material.wood"}),5).is_err());
        let mut boolean=rule;
        boolean["compare"]["type"]=json!("boolean");
        assert!(condition(&boolean,&json!({"material":false}),&json!({"material":false}),6,0,&mut |_|Ok(()))?==Check::Pass);
        boolean["compare"]["op"]=json!("lt");
        assert!(condition(&boolean,&case,&Value::Null,6,0,&mut |_|Ok(())).is_err());
        Ok(())
    }

    #[test]
    fn exact_proportion_keeps_unknown_and_avoids_product_overflow() -> Result<()> {
        let condition_row = json!({"ratio":{
            "left":{"from":"native","path":"/width"},"right":{"from":"case","path":"/height"},
            "op":"ge","numerator":i64::MAX,"denominator":i64::MAX,"unit":"mm"}});
        let case = json!({"height":{"value":i64::MAX,"unit":"mm"}});
        let run = |width:i64, unit:&str, version| condition(&condition_row,&case,
            &json!({"width":{"value":width,"unit":unit}}),version,0,&mut |_| Ok(()));
        assert!(run(i64::MAX,"mm",3)? == Check::Pass);
        assert!(run(i64::MAX-1,"mm",3)? == Check::Fail);
        assert!(run(i64::MAX,"cm",3)? == Check::Unknown);
        assert!(run(i64::MAX,"mm",2).is_err());
        Ok(())
    }

    #[test]
    fn new_cases_separate_constraints_preferences_and_exceptions() -> Result<()> {
        let mut policy = json!({"schema":"asterion.written-method-rules/1","source":"Clearance ≥ 900 mm. Prefer oak.",
            "rules":[{"id":"clearance","kind":"constraint","span":{"startByte":0,"endByte":21},
                "condition":{"from":"native","path":"/clearance","op":"ge","value":900,"unit":"mm"},
                "exceptions":[{"from":"case","path":"/shallow","op":"eq","value":true}]},
                {"id":"material","kind":"preference","span":{"startByte":22,"endByte":33},
                "condition":{"from":"native","path":"/material","op":"eq","value":"oak"}}]});
        let case = json!({"shallow":false});
        let native = json!({"clearance":{"value":860,"unit":"mm"},"material":"birch"});
        assert_eq!(evaluate(&policy,&case,&native, |_| Ok(()))?["constraintsSatisfied"], false);
        assert_eq!(evaluate(&policy,&json!({}),&native, |_| Ok(()))?["trace"][0]["status"],"insufficient-observation");
        assert_eq!(evaluate(&policy,&json!({"shallow":true}),&native, |_| Ok(()))?["trace"][0]["status"],"exempt");
        policy["rules"][0]["condition"]["value"]=json!(850);
        let revised=evaluate(&policy,&case,&native, |_| Ok(()))?;
        assert_eq!(revised["constraintsSatisfied"],true);
        assert_eq!(revised["trace"][1]["status"],"not-satisfied");
        let wrong_unit=json!({"clearance":{"value":860,"unit":"cm"},"material":"birch"});
        assert_eq!(evaluate(&policy,&case,&wrong_unit, |_| Ok(()))?["constraintsSatisfied"],false);
        Ok(())
    }
    #[test]
    fn composed_applicability_never_assumes_a_missing_exception() -> Result<()> {
        let may_exempt = json!({"all":[
            {"from":"case","path":"/shallow","op":"eq","value":true},
            {"not":{"any":[{"from":"case","path":"/public","op":"eq","value":true},
                           {"from":"case","path":"/emergency","op":"eq","value":true}]}}
        ]});
        let run = |case:&Value| condition(&may_exempt, case, &Value::Null, 2, 0, &mut |_| Ok(()));
        assert!(run(&json!({"shallow":true,"public":false,"emergency":false}))? == Check::Pass);
        assert!(run(&json!({"shallow":true,"public":true}))? == Check::Fail);
        assert!(run(&json!({"shallow":false}))? == Check::Fail);
        assert!(run(&json!({"shallow":true,"public":false}))? == Check::Unknown);
        assert!(condition(&may_exempt, &Value::Null, &Value::Null, 1, 0, &mut |_| Ok(())).is_err());
        Ok(())
    }

}
