//! Optional whole-proof retrieval for a finite Writing encoder. A producer
//! sees selected conclusions, including linked premises and disputed
//! variants together. Verification still consumes the complete memory.
use super::*;

fn words(value:&str)->BTreeSet<String>{
    value.split(|ch:char|!ch.is_alphanumeric()).filter(|s|!s.is_empty()&&s.len()<=128)
        .map(str::to_lowercase).collect()
}
fn family(atom:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut normalized=atom.clone();normalized["negative"]=json!(false);
    digest("writing-proposition-family/1",&normalized,b,c)
}
// A boundary merge may span a delimiter or two records. Count a complete
// tentative context with precisely the decoder's serialization and tokens.
fn token_count(context:&Value,tokenizer:&Value,pieces:&BTreeMap<usize,Vec<u8>>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let extent=crate::native_program::value_bytes(context,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(extent.checked_mul(8).ok_or("E_LIMIT: Writing context encoding")?)?;
        b.charge(extent.div_ceil(8)+1,c)?;
        let bytes=serde_json::to_vec(context)?;
        Ok(super::super::encode_bytes(&bytes,tokenizer,pieces,b,c)?.len())
    })
}
pub(super) fn select(program:&Value,brief:&Value,reasoning:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let port=program["context_encode"]["token_input"].as_str().ok_or("E_MODEL: Writing encoder port")?;
    let capacity=usize::try_from(program["encoder"]["inputs"][port]["shape"][1].as_u64().ok_or("E_MODEL: Writing encoder size")?)?;
    let rows=reasoning["conclusions"].as_array().ok_or("E_INTEGRITY: semantic closure")?;
    let terms=words(brief.as_str().ok_or("E_TYPE: complete Writing brief")?);
    let extent=crate::native_program::value_bytes(&reasoning["conclusions"],b.max_bytes,0)?;
    b.reserve(extent.checked_mul(4).and_then(|n|n.checked_add(rows.len()as u64*2048+8192)).ok_or("E_LIMIT: proof retrieval")?)?;
    b.charge(extent,c)?;
    let mut variants=BTreeMap::<String,Vec<usize>>::new();
    let mut by_key=BTreeMap::<&str,Vec<usize>>::new();
    let mut families=Vec::new();let mut ranks=Vec::new();
    let mut entity_rows=BTreeMap::<(&str,&str),Vec<usize>>::new();
    let mut mention=BTreeSet::new();
    for (i,row) in rows.iter().enumerate(){
        let atom=&row["atom"];let group=family(atom,b,c)?;
        variants.entry(group.clone()).or_default().push(i);families.push(group);
        by_key.entry(operative::field(row,"key")?).or_default().push(i);
        let mut matches=words(operative::field(atom,"predicate")?).intersection(&terms).count();
        let args=atom["arguments"].as_array().ok_or("E_TYPE: proposition terms")?;
        for term in args{
            let value=term["entity"].as_str().or_else(||term["literal"].as_str());
            if let Some(value)=value{
                let overlap=words(value).intersection(&terms).count();
                matches+=overlap;
                if term.get("entity").is_some(){
                    let entity=(operative::field(term,"type")?,value);
                    entity_rows.entry(entity).or_default().push(i);
                    if overlap>0{mention.insert(entity);}
                }
            }
        }
        ranks.push((matches,0usize,row["proof"]["kind"]=="rule"));
    }
    for id in mention{
        if let Some(linked)=entity_rows.get(&id){
            b.charge(linked.len()as u64+1,c)?;
            for i in linked{ranks[*i].1+=1;}
        }
    }
    let mut order=(0..rows.len()).collect::<Vec<_>>();
    b.charge(rows.len()as u64*64+1,c)?;
    order.sort_by_key(|i|(std::cmp::Reverse(ranks[*i]),*i));
    let mut context=json!({"brief":brief,"memory":reasoning["memory"]["revision"],
        "view":"selected proof closure","completeClosure":reasoning["complete"],
        "columns":["index","tier","atom","premises"],"records":[]});
    let tokenizer=&program["tokenizer"];
    let table=crate::native_program::value_bytes(tokenizer,b.max_bytes,0)?;
    b.reserve(table.checked_mul(4).ok_or("E_LIMIT: Writing tokenizer projection")?)?;
    b.charge(table.div_ceil(16)+1,c)?;
    let pieces=super::super::token_pieces(tokenizer)?;
    let merged=tokenizer["merges"].as_array().is_some_and(|v|!v.is_empty());
    let width=if merged{pieces.values().map(Vec::len).max().unwrap_or(1)}else{1};
    let byte_bound=capacity.saturating_sub(2).saturating_mul(width);
    let mut used=serde_json::to_vec(&context)?.len();
    if capacity<2||used>byte_bound{return Err("E_CAPACITY: focused Writing brief and memory reference exceed the encoder".into())}
    // Probe only a bounded number of over-byte-window groups. A fitting
    // byte bound already proves fit. No prefix or record is truncated.
    let mut probes=0usize;
    let mut limited=false;
    let mut measured=None;
    let mut chosen=BTreeSet::new();
    for seed in order{
        b.charge(1,c)?;
        if chosen.contains(&seed){continue}
        let mut pending=vec![seed];let mut queued=BTreeSet::from([seed]);
        let mut batch=BTreeMap::new();let mut cost=0usize;let mut fits=true;
        while let Some(i)=pending.pop(){
            b.charge(16,c)?;
            let row=&rows[i];
            let mut required=Vec::new();
            for key in row["proof"]["premises"].as_array().into_iter().flatten(){
                let key=key.as_str().ok_or("E_TYPE: semantic proof link")?;
                let ids=by_key.get(key).ok_or("E_INTEGRITY: missing premise in composed closure")?;
                required.extend(ids.iter().copied());
            }
            if let Some(terms)=row["atom"]["arguments"].as_array(){
                for term in terms{
                    if let Some(key)=term["claim"].as_str(){
                        if let Some(ids)=by_key.get(key){required.extend(ids.iter().copied());}
                    }
                }
            }
            required.sort_unstable();required.dedup();
            // The same claim may have independent, attributed and hypothetical
            // derivations. Never detach a denial from its positive counterpart.
            for j in required.iter().chain(variants[&families[i]].iter()){
                b.charge(1,c)?;
                if !chosen.contains(j)&&queued.insert(*j){pending.push(*j);}
            }
            let entry=json!([i,row["evidenceTier"],row["atom"],required]);
            let length=serde_json::to_vec(&entry)?.len();
            b.charge(length as u64,c)?;
            cost=cost.checked_add(length+usize::from(!chosen.is_empty()||!batch.is_empty())).ok_or("E_LIMIT: focus extent")?;
            if cost>byte_bound-used{fits=false;break}
            batch.insert(i,entry);
        }
        if !fits{continue}
        let trial=used.checked_add(cost).ok_or("E_LIMIT: Writing byte extent")?;
        let probe=trial>capacity-2;
        if probe&&probes>=8{limited=true;break}
        let before=chosen.len();
        let records=context["records"].as_array_mut().ok_or("E_TYPE: focused evidence")?;
        let mut added=Vec::new();
        for (i,entry) in batch{records.push(entry);added.push(i);}
        if probe{
            probes+=1;
            let count=token_count(&context,tokenizer,&pieces,b,c)?;
            if count>capacity{
                context["records"].as_array_mut().ok_or("E_TYPE: focused evidence")?.truncate(before);
                continue
            }
            measured=Some(count);
        }
        used=trial;
        chosen.extend(added);
    }
    let count=match measured{Some(count)=>count,None=>token_count(&context,tokenizer,&pieces,b,c)?};
    if count>capacity{return Err("E_CAPACITY: focused Writing context exceeds encoder".into())}
    if chosen.is_empty()&&!rows.is_empty(){return Err("E_CAPACITY: no intact proof group fits alongside the brief".into())}
    let report=json!({"schema":"asterion.writing-proof-focus/1","revision":reasoning["memory"]["revision"],
        "indices":chosen,"available":rows.len(),"included":chosen.len(),"omitted":rows.len()-chosen.len(),
        "capacity":capacity,"tokenUpperBound":used+2,"tokenCount":count,"mergeProbes":probes,
        "probeLimitReached":limited,"fullMemoryReadback":true,"independentAcceptance":false});
    Ok((context,report))
}
