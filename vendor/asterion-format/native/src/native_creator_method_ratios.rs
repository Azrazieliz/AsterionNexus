//! Construct exact proportional allocations from actual authored rules,
//! using nonnegative integer monotone propagation. Equality jumps directly
//! to the next integral reduced fraction, not a floating approximation.
//! Resource exhaustion, unsupported signed states, or a failed construction
//! leave the policy unresolved; only the original evaluator accepts a state.
use super::*;
type Address=(String,String);
#[derive(Clone)]
struct Relation{left:Address,right:Address,n:i128,d:i128,op:String,unit:Option<String>,ratio:bool}
fn address(v:&Value)->Option<Address>{Some((v["from"].as_str().filter(|s|matches!(*s,"case"|"native"))?.into(),v["path"].as_str().filter(|s|s.starts_with('/'))?.into()))}
fn gcd(mut a:i128,mut z:i128)->i128{while z!=0{let r=a%z;a=z;z=r;}a}
fn ceil(n:i128,d:i128)->i128{n/d+i128::from(n%d!=0)}
fn collect(condition:&Value,rules:&mut Vec<Relation>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(1,c)?;
    if let Some(a)=condition["all"].as_array(){for node in a{collect(node,rules,b,c)?}return Ok(())}
    let (row,ratio)=if let Some(row)=condition.get("ratio"){(row,true)}else if let Some(row)=condition.get("compare").filter(|r|r.get("type").is_none()||r["type"]=="integer"){(row,false)}else{return Ok(())};
    let(Some(left),Some(right),Some(op))=(address(&row["left"]),address(&row["right"]),row["op"].as_str().filter(|s|matches!(*s,"eq"|"le"|"lt"|"ge"|"gt")))else{return Ok(())};
    let (n,d)=if ratio{let(Some(n),Some(d))=(row["numerator"].as_i64().filter(|n|*n>0),row["denominator"].as_i64().filter(|n|*n>0))else{return Ok(())};let g=gcd(n as i128,d as i128);(n as i128/g,d as i128/g)}else{(1,1)};
    b.reserve(512+(left.1.len()+right.1.len())as u64)?;
    rules.push(Relation{left,right,n,d,op:op.into(),unit:row["unit"].as_str().map(str::to_owned),ratio});Ok(())
}
fn set_slot(root:&mut Value,path:&str,v:Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if let Some(slot)=root.pointer_mut(path){
        if slot.is_object()&&v.is_number()||slot.is_array(){return Ok(false)}
        *slot=v;return Ok(true)
    }
    insert(root,path,v,b,c)
}
pub(super) fn construct(candidate:&Value,positive:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let policy=&candidate["data"]["methodology"]["writtenPolicy"];
    let Some(rules)=policy["rules"].as_array()else{return Ok(None)};
    let mut relations=Vec::new();let mut scalar=Groups::new();
    for rule in rules{
        b.charge(1,c)?;
        if rule["kind"]=="constraint"&&rule.get("exceptions").is_none(){
            collect(&rule["condition"],&mut relations,b,c)?;
            super::collect(&rule["condition"],rule,&mut scalar,b,c)?;
        }
    }
    let mut adjacent=BTreeMap::<Address,Vec<usize>>::new();
    let mut members=BTreeSet::new();let mut pending=Vec::new();
    for(i,r)in relations.iter().enumerate(){
        b.charge(1,c)?;adjacent.entry(r.left.clone()).or_default().push(i);adjacent.entry(r.right.clone()).or_default().push(i);
        if r.ratio{pending.push(r.left.clone());pending.push(r.right.clone());}
    }
    if pending.is_empty(){return Ok(None)}
    let mut chosen=BTreeSet::new();
    while let Some(addr)=pending.pop(){
        b.charge(1,c)?;
        if !members.insert(addr.clone()){continue}
        for i in &adjacent[&addr]{if chosen.insert(*i){pending.push(relations[*i].left.clone());pending.push(relations[*i].right.clone());}}
    }
    let mut units=BTreeMap::<Address,Option<String>>::new();
    let mut positive_denominator=BTreeSet::new();
    for i in &chosen{
        let r=&relations[*i];
        if r.ratio{positive_denominator.insert(r.right.clone());}
        for addr in [&r.left,&r.right]{
            if units.get(addr).is_some_and(|u|u!=&r.unit){return Ok(None)}
            units.insert(addr.clone(),r.unit.clone());
        }
    }
    let mut values=BTreeMap::new();let mut upper=BTreeMap::new();let mut exclude=BTreeMap::<Address,BTreeSet<i128>>::new();
    // Nonnegative constructive schedule only. An authored mixed signed
    // comparison that needs negative integers remains unresolved, not false.
    for addr in &members{
        b.charge(1,c)?;
        let mut lo=i128::from(positive_denominator.contains(addr));let mut hi=i64::MAX as i128;
        for row in scalar.get(addr).into_iter().flatten(){
            b.charge(1,c)?;
            let Requirement::Scalar{value,op,unit}=&row.value else{return Ok(None)};
            let Some(value)=value.as_i64().filter(|_|unit==&units[addr]).map(i128::from)else{return Ok(None)};
            match op.as_str(){
                "eq"=>{lo=lo.max(value);hi=hi.min(value)},"lt"=>hi=hi.min(value-1),"le"=>hi=hi.min(value),
                "gt"=>lo=lo.max(value+1),"ge"=>lo=lo.max(value),"ne"=>{exclude.entry(addr.clone()).or_default().insert(value);},_=>return Ok(None)
            }
        }
        if lo>hi{return Ok(None)}
        values.insert(addr.clone(),lo);upper.insert(addr.clone(),hi);
    }
    let memory=(members.len()as u64).checked_mul(512).and_then(|v|v.checked_add((chosen.len()as u64).checked_mul(256)?)).ok_or("E_LIMIT: proportional graph workspace")?;
    b.reserve(memory)?;
    let mut queue=chosen.iter().copied().collect::<Vec<_>>();let mut queued=chosen.clone();let mut updates=0u64;
    let mut cursor=0;
    // Worklist propagation never decreases any variable, and only affected
    // edges are retried. Queue entries are compacted after a complete pass.
    loop{
        for addr in &members{
            b.charge(1,c)?;
            let mut n=values[addr];
            if let Some(excluded)=exclude.get(addr){while excluded.contains(&n){b.charge(1,c)?;n+=1;}}
            if n>upper[addr]{return Ok(None)}
            if n!=values[addr]{values.insert(addr.clone(),n);for i in &adjacent[addr]{if queued.insert(*i){queue.push(*i);}}}
        }
        if cursor==queue.len(){break}
        let wave=queue.len();
        while cursor<wave{
            b.charge(1,c)?;
            let i=queue[cursor];cursor+=1;queued.remove(&i);
            let r=&relations[i];let(l,z)=(values[&r.left],values[&r.right]);
            let mut targets=Vec::new();
            match r.op.as_str(){
                "eq"=>{
                    let k=ceil(l,r.n).max(ceil(z,r.d));
                    targets.push((&r.left,k*r.n));targets.push((&r.right,k*r.d));
                },
                "le"|"lt"=>{let product=l*r.d;let minimum=if r.op=="lt"{product/r.n+1}else{ceil(product,r.n)};targets.push((&r.right,minimum));},
                "ge"|"gt"=>{let product=z*r.n;let minimum=if r.op=="gt"{product/r.d+1}else{ceil(product,r.d)};targets.push((&r.left,minimum));},
                _=>return Ok(None)
            }
            for(addr,target)in targets{
                if target<=values[addr]{continue}
                if target>upper[addr]{return Ok(None)}
                values.insert(addr.clone(),target);updates=updates.checked_add(1).ok_or("E_LIMIT: proportional allocations")?;
                for i in &adjacent[addr]{if queued.insert(*i){queue.push(*i);}}
            }
            // Keep resident queue bounded by the actual active constraint
            // graph, not the number of propagation rounds.
        }
        queue.drain(..cursor);cursor=0;
    }
    let bytes=crate::native_program::value_bytes(positive,b.max_bytes,0)?;
    b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: proportional witness clone")?)?;
    let mut case=positive["case"].clone();let mut native=positive["native"].clone();
    if !case.is_object(){case=json!({})}if !native.is_object(){native=json!({})}
    for((side,path),n)in &values{
        b.charge(1,c)?;
        let number=i64::try_from(*n).map_err(|_|"E_INTEGRITY: proportional witness integer")?;
        let addr=(side.clone(),path.clone());
        let value=if let Some(unit)=&units[&addr]{json!({"unit":unit,"value":number})}else{json!(number)};
        if !set_slot(if side=="case"{&mut case}else{&mut native},path,value,b,c)?{return Ok(None)}
    }
    let actual=evaluate(policy,&case,&native,b,c)?;
    if actual["constraintsSatisfied"]!=true{return Ok(None)}
    Ok(Some(json!({"positiveSyntheticWitness":{"case":case,"native":native,"actualEvaluatorResult":actual},
        "jointProportionalAddresses":members,"proportionalRelations":chosen.iter().filter(|i|relations[**i].ratio).count(),
        "integerPropagationUpdates":updates,"originalPolicyUnmodified":true,"syntheticWitnessNotTrainingLabel":true})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn integral_fraction_allocations_satisfy_original_policy()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,1_000_000);
        let source="Set width to two thirds of height and preserve the lower bound and exact third portion.";
        let rule=|id:&str,condition:Value|json!({"id":id,"kind":"constraint","span":{"startByte":0,"endByte":source.len()},"condition":condition});
        let ratio=|l:&str,z:&str,n:i64,d:i64|json!({"ratio":{"left":{"from":"native","path":l},"right":{"from":"native","path":z},
            "numerator":n,"denominator":d,"op":"eq","unit":"mm"}});
        let mut q=json!({"derivative":"K02","data":{"methodology":{"writtenPolicy":{"schema":"asterion.written-method-rules/6","source":source,
            "rules":[rule("width",ratio("/width","/height",2,3)),rule("third",ratio("/third","/width",1,2)),
                rule("lower",json!({"from":"native","path":"/height","op":"ge","value":5,"unit":"mm"}))]}}}});
        let report=diagnose_proportional_budgeted(&q,&mut b,&c)?.unwrap();
        assert_eq!(report["state"],"supported");
        let state=&report["observations"][0]["actual"]["positiveSyntheticWitness"];
        assert_eq!(state["native"]["height"]["value"],6);assert_eq!(state["native"]["width"]["value"],4);assert_eq!(state["native"]["third"]["value"],2);
        assert_eq!(state["actualEvaluatorResult"]["constraintsSatisfied"],true);
        q["data"]["methodology"]["writtenPolicy"]["rules"].as_array_mut().unwrap().push(rule("ceiling",json!({"from":"native","path":"/width","op":"le","value":3,"unit":"mm"})));
        let impossible=diagnose_proportional_budgeted(&q,&mut b,&c)?.unwrap();
        assert_eq!(impossible["state"],"unresolved");assert_eq!(impossible["exactSourceContradiction"],false);Ok(())
    }
}
