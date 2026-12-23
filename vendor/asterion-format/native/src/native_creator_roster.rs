//! Construction source admissions. Only references live in these indices.
//! The signed grant, current source, independent cohorts and actual retained
//! observations are still checked separately by each consuming operation.
use super::*;

pub(super) fn capacity(b:&Budget<'_>)->usize{
    // Source reference, alias and exact-root maps, reservation slots and
    // ordered output. Two traversals precede observation: capacity does not
    // promise the underlying media and observer will fit.
    usize::try_from((b.limits.memory_bytes/32/1024).min(b.limits.branches/2)).unwrap_or(usize::MAX)
}
pub(super) fn granted<'a>(names:&'a[Value],b:&mut Budget<'_>)->Result<BTreeSet<&'a str>>{
    if names.len()>capacity(b)||names.len()as u64>b.limits.branches.saturating_sub(b.branches)/2{
        return Err("E_RESOURCE_EXHAUSTED: whole construction source index and grant rechecks".into())
    }
    let mut ids=BTreeSet::new();
    for id in names{
        let key=id.as_str().filter(|key|!key.is_empty()).ok_or("E_TYPE: exact construction evidence selector")?;
        b.charge(1+(key.len()as u64).div_ceil(16),0)?;
        if !ids.insert(key){return Err("E_EVIDENCE: duplicated construction source selector".into())}
    }
    Ok(ids)
}
pub(super) fn protected<'a>(groups:&'a[Value],b:&mut Budget<'_>)->Result<BTreeSet<&'a str>>{
    if (groups.len()as u64).saturating_mul(192)>b.limits.memory_bytes/32{
        return Err("E_RESOURCE_EXHAUSTED: protected work group index".into())
    }
    let mut index=BTreeSet::new();
    for group in groups{
        let key=group.as_str().filter(|key|!key.is_empty()).ok_or("E_EVIDENCE: protected source group identity")?;
        b.charge(1+(key.len()as u64).div_ceil(16),0)?;
        index.insert(key);
    }
    Ok(index)
}

// Preserve the previous deterministic depth-first augmentation exactly,
// including narrow roles submitted after broad roles. No stack recursion
// proportional to the number of selected originals and no N-by-N graph.
// One iterator per *role* is sufficient: every candidate already scanned
// in this augmentation is marked visited for all of that role's slots.
pub(super) fn matching<'a>(slots:&[usize],pools:&[BTreeMap<&'a str,&'a str>],b:&mut Budget<'_>)
        ->Result<BTreeMap<&'a str,usize>>{
    let Some(&first)=slots.first()else{return Ok(BTreeMap::new())};
    let prefix=slots.iter().take_while(|&&role|role==first).count();
    let mut used=BTreeMap::new();
    // The repeated same-role prefix is the first K ordered roots, in
    // reverse assignment order, by induction over the old augmentations.
    for (i,&root)in pools[first].keys().take(prefix).enumerate(){
        b.branch()?;
        used.insert(root,prefix-1-i);
    }
    if used.len()!=prefix{return Err("E_EVIDENCE: insufficient distinct granted originals for initial role".into())}
    let mut path=Vec::new();let mut visited=BTreeSet::new();
    for slot in prefix..slots.len(){
        path.clear();visited.clear();
        b.charge(1+pools.len()as u64,0)?;
        let mut next=pools.iter().map(|pool|pool.keys()).collect::<Vec<_>>();
        let mut current=slot;
        loop{
            let mut edge=None;
            for &root in next[slots[current]].by_ref(){
                b.branch()?;
                if visited.insert(root){edge=Some(root);break}
            }
            if let Some(root)=edge{
                if let Some(&previous)=used.get(root){
                    path.push((current,root));current=previous;
                }else{
                    used.insert(root,current);
                    for &(index,key)in path.iter().rev(){
                        b.charge(1,0)?;
                        used.insert(key,index);
                    }
                    break
                }
            }else if let Some((prior,_))=path.pop(){
                current=prior;
            }else{
                return Err("E_EVIDENCE: automatic evidence roles cannot be filled with nonduplicated exact originals".into())
            }
        }
    }
    Ok(used)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn large_role_and_narrow_overlap_keep_order_and_distinct_roots()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let names=(0..516).map(|i|format!("source-{i:04}")).collect::<Vec<_>>();
        let refs=names.iter().map(|key|(key.as_str(),key.as_str())).collect::<BTreeMap<_,_>>();
        let mut slots=vec![0;513];slots.push(1);
        let pools=[refs,BTreeMap::from([("source-0000","narrow")])];
        let matched=matching(&slots,&pools,&mut b)?;
        assert_eq!(matched.len(),514);
        assert_eq!(matched["source-0000"],513);
        assert_eq!(matched["source-0001"],512);
        assert_eq!(matched["source-0513"],0);
        let keys=names.iter().map(|key|json!(key)).collect::<Vec<_>>();
        assert_eq!(granted(&keys,&mut b)?.len(),516);
        assert!(granted(&[json!("x"),json!("x")],&mut b).is_err());
        let mut small=Budget::new(Limits{memory_bytes:8<<20,..Default::default()},&cancel);
        assert!(granted(&keys,&mut small).is_err());
        Ok(())
    }
}
