//! Controlled E07 consequence propagation. Truth is authored independently
//! of the producer and interpreter. No semantic representation generated
//! by the model is used for the verdict. This assesses explicit assertions
//! and their dependencies, not the truth of unrestricted prose.
use super::*;
use unicode_normalization::UnicodeNormalization;

pub(crate) const CONDITION:&str="carried-consequences";
pub(crate) const CHECK:&str="protect-distinct-dependent-claims-and-retained-clauses";

fn normalized(value:&str)->String{
    value.nfc().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase()
}
fn key(value:&str)->String{
    value.nfc().filter(|c|!c.is_whitespace()).collect::<String>().to_lowercase()
}
fn subject(value:&str)->Result<String>{
    let (who,state)=value.split_once(" = ").ok_or("E_EVIDENCE: use subject = value for each consequence")?;
    if [who,state].into_iter().any(|s|s.trim().is_empty()||s.contains(['=','<','>','|','\r','\n'])){
        return Err("E_EVIDENCE: invalid independent consequence".into())
    }
    Ok(key(who))
}
/// Fail before exposure if Studio's ordinary public control lowering ever
/// differs. No literal derived from the hidden states is passed to Writing.
pub(crate) fn direction(plan:&Value,index:usize,at:usize,b:&mut Budget<'_>)->Result<String>{
    let original=plan["directions"][index].as_str().ok_or("E_TYPE: Writing direction")?;
    let request=operative::field(&plan["edit"],"instruction")?;
    let bytes=(request.len()as u64).checked_add(original.len()as u64).and_then(|n|n.checked_add(256))
        .filter(|n|*n<=b.limits.memory_bytes/32).ok_or("E_RESOURCE_EXHAUSTED: complete revision direction")?;
    b.charge(bytes.checked_mul(16).ok_or("E_LIMIT: consequence context")?,0)?;
    let text=format!("Carry the reviewed change forward where it affects this section. Keep unrelated wording and facts. Requested change: {request}\nOriginal section direction: {original}");
    let hash=format!("{:x}",Sha256::digest(text.as_bytes()));
    if plan["carryDigests"][at]!=hash{return Err("E_BINDING: Studio revision direction changed".into())}
    Ok(text)
}

pub(crate) fn validate(row:&Value,b:&mut Budget<'_>)->Result<()>{
    let plan=&row["writing"];
    let truth=&row["writingTruth"];
    if plan.get("carryDigests").is_none()&&truth.get("consequences").is_none(){return Ok(())}
    let controls=plan["carryDigests"].as_array().ok_or("E_SCOPE: prospective propagation controls")?;
    let facts=truth["consequences"].as_array().ok_or("E_EVIDENCE: independent consequence pairs")?;
    let start=usize::try_from(plan["edit"]["index"].as_u64().ok_or("E_TYPE: consequence source")?)?;
    let directions=plan["directions"].as_array().ok_or("E_TYPE: section directions")?;
    if facts.len()<2||facts.len()!=controls.len()||start.checked_add(facts.len())!=Some(directions.len()){
        return Err("E_SCOPE: at least two affected sections through the conclusion".into())
    }
    if truth["events"].as_array().is_none_or(|events|events.iter().any(|v|
        v.as_str().is_none_or(|s|s.contains(['=','|','\r','\n']))))||
        operative::field(truth,"added")?.contains(['=','|','\r','\n']){
        return Err("E_TYPE: a cause cannot be another statement".into())
    }
    let size=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
    if size>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: independent consequence labels".into())}
    b.charge(size.checked_mul(64).ok_or("E_LIMIT: observation labels")?,0)?;
    let mut public=vec![key(operative::field(&row["case"],"brief")?),key(operative::field(&row["case"],"utterance")?),
        key(operative::field(&plan["edit"],"instruction")?)];
    for item in directions{public.push(key(item.as_str().ok_or("E_TYPE: Writing direction")?));}
    let mut names=BTreeSet::new();let mut retained=BTreeSet::new();
    for (i,fact) in facts.iter().enumerate(){
        direction(plan,start+i,i,b)?;
        let before=operative::field(fact,"before")?;
        let after=operative::field(fact,"after")?;
        let keep=operative::field(fact,"keep")?;
        let who=subject(before)?;
        let old=key(before);let new=key(after);
        if who!=subject(after)?||!names.insert(who)||old==new||keep.trim().chars().count()<8||
            keep.contains(['|','=','<','>','\r','\n'])||!retained.insert(key(keep)){
            return Err("E_EVIDENCE: distinct changed consequences with separate protected passages".into())
        }
        for text in &public{
            b.charge((text.len()as u64+old.len()as u64+new.len()as u64)*4,0)?;
            if text.contains(old.as_str())||text.contains(new.as_str()){
                return Err("E_EVIDENCE: withheld answers cannot enter the producer request".into())
            }
        }
    }
    Ok(())
}

/// There is exactly one dependent claim per affected passage, it names
/// its true immediate cause, and an unchanged non-claim phrase survives.
/// Repeating every possible answer, losing a link, copying the old state,
/// or naming a merely co-occurring event cannot satisfy the contract.
pub(crate) fn correct(truth:&Value,text:&str,start:usize,section:usize,changed:bool,b:&mut Budget<'_>)->Result<bool>{
    b.charge((text.len()as u64+1)*96,0)?;
    let mut claims=text.lines().filter(|s|s.contains(['=','|']));
    let actual=claims.next();
    if section<=start{return Ok(actual.is_none())}
    let at=section-start-1;
    let states=&truth["consequences"];
    let key=if changed{"after"}else{"before"};
    let fact=operative::field(&states[at],key)?;
    let previous=if at>0{operative::field(&states[at-1],key)?}
        else if changed{operative::field(truth,"added")?}
        else{truth["events"][start].as_str().ok_or("E_TYPE: original cause")?};
    let keep=operative::field(&states[at],"keep")?;
    b.charge((fact.len()as u64+previous.len()as u64+keep.len()as u64)*96,0)?;
    let Some(actual)=actual else{return Ok(false)};
    if claims.next().is_some()||normalized(actual)!=normalized(&format!("{fact} | because {previous}")){return Ok(false)}
    let retained=text.lines().filter(|s|!s.contains(['<','>','=','|'])).map(|s|s.matches(keep).count()).sum::<usize>();
    Ok(retained==1)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn withheld_controls_are_verified_before_any_observation()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let hashes=["trace","close"].map(|d|format!("{:x}",Sha256::digest(
            format!("Carry the reviewed change forward where it affects this section. Keep unrelated wording and facts. Requested change: open the gate\nOriginal section direction: {d}").as_bytes())));
        let mut row=json!({"case":{"brief":"Describe the river","utterance":"Describe the waterworks"},
            "writing":{"edit":{"index":0,"instruction":"open the gate"},"directions":["trace","close"],"carryDigests":hashes},
            "writingTruth":{"events":["shut","empty","halted"],"added":"open","consequences":[
                {"before":"flow = stopped","after":"flow = running","keep":"The old hinge"},
                {"before":"mill = idle","after":"mill = turning","keep":"Across the valley"}]}});
        validate(&row,&mut b)?;
        row["case"]["brief"]=json!("Copy flow = running");
        assert!(validate(&row,&mut b).is_err());
        row["case"]["brief"]=json!("Retell the events");
        row["writing"]["directions"][0]=json!("different instruction");
        assert!(validate(&row,&mut b).is_err());
        Ok(())
    }

    #[test]
    fn revised_chain_rejects_stale_facts_wrong_reasons_missing_invariants_and_duplicates()->Result<()>{
        let truth=json!({"events":["shut","empty","halted"],"added":"open","consequences":[
            {"before":"flow = stopped","after":"flow = running","keep":"The old hinge"},
            {"before":"mill = idle","after":"mill = turning","keep":"Across the valley"}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        assert!(correct(&truth,"The old hinge.\nflow = stopped | because shut",0,1,false,&mut b)?);
        assert!(correct(&truth,"The old hinge.\nflow = running | because open",0,1,true,&mut b)?);
        let verified="Across the valley.\nmill = turning | because flow = running";
        assert!(correct(&truth,verified,0,2,true,&mut b)?);
        assert!(!correct(&truth,verified,0,2,false,&mut b)?);
        for wrong in ["Across the valley.\nmill = idle | because flow = running",
            "Across the valley.\nmill = turning | because open",
            "mill = turning | because flow = running",
            "Across the valley.\nmill = turning | because flow = running\nmill = idle | because flow = stopped"]{
            assert!(!correct(&truth,wrong,0,2,true,&mut b)?);
        }
        Ok(())
    }
}

pub(crate) const RECALL_CONDITION:&str="earlier-continuity";
pub(crate) const RECALL_CHECK:&str="protect-earlier-excerpt-and-exact-recall";

/// Freeze a distinct middle section before either producer is opened.
pub(crate) fn recall(row:&Value,b:&mut Budget<'_>)->Result<Option<usize>>{
    let plan=&row["writing"];
    let truth=&row["writingTruth"];
    if plan.get("earlierSection").is_none()&&truth.get("recall").is_none(){return Ok(None)}
    let steps=plan["directions"].as_array().ok_or("E_TYPE: ordered Writing directions")?;
    let at=usize::try_from(plan["earlierSection"].as_u64().ok_or("E_TYPE: earlier section number")?)?;
    if at<2||at.checked_add(1)!=Some(steps.len())||plan.get("edit").is_some()||
        plan.get("carryDigests").is_some()||truth.get("consequences").is_some()||
        truth.get("keep").is_some()||truth.get("added").is_some(){
        return Err("E_SCOPE: recall only the third-to-last section, without a revision".into())
    }
    let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
    if bytes>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: earlier Writing controls".into())}
    b.charge(bytes.checked_mul(96).ok_or("E_LIMIT: earlier Writing evidence")?,0)?;
    let held=operative::field(truth,"recall")?;
    let secret=key(held);
    if secret.chars().count()<8||secret.starts_with("recall:")||held!=held.trim()||held.contains(['<','>','=','|','\t','\n','\r']){
        return Err("E_EVIDENCE: exact non-claim recall phrase required".into())
    }
    let labels=truth["events"].as_array().ok_or("E_EVIDENCE: missing chronology")?;
    for text in [&row["case"]["utterance"],&row["case"]["brief"],&row["relation"]["brief"],
        &row["relation"]["argument"],&row["relation"]["statement"]].into_iter().chain(steps).chain(labels){
        let s=text.as_str().ok_or("E_TYPE: literal recall control")?;
        b.charge((secret.len() as u64+s.len() as u64)*4,0)?;
        if key(s).contains(secret.as_str()){
            return Err("E_EVIDENCE: withheld phrase in a request, direction, event or relation".into())
        }
    }
    Ok(Some(at))
}
