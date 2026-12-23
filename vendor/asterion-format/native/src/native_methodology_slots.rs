//! Native diagnostic partner to the signed methodology.selection.eligible
//! closure. Feasibility is decided BEFORE sampling, never by rerolling a
//! troublesome result or withholding one of the requested candidates.
use crate::{operative::Budget,Result};
use std::collections::{BTreeMap,BTreeSet,VecDeque};

/// Find the identities consumed by **every** matching of the suffix. A
/// wildcard may draw any other available identity. Pools larger than k
/// (the suffix length) can always be completed greedily after the current
/// draw and k-1 other choices, so only tight pools require a matching.
pub(super) fn forced<'a>(suffix:&'a [Vec<String>],used:&BTreeSet<&'a str>,b:&mut Budget<'_>)
    ->Result<Option<BTreeSet<&'a str>>>{
    let mut pools=Vec::new();
    let mut held=0u64;
    for pool in suffix{
        b.charge(1,0)?;
        if pool.len()>suffix.len().saturating_add(used.len()){continue}
        let mut count=0;
        for item in pool{
            b.charge(1,0)?;
            if !used.contains(item.as_str()){count+=1;}
            if count>suffix.len(){break}
        }
        if count==0{return Ok(None)}
        if count>suffix.len(){continue}
        // Account the temporary matching, alternating edges and the queue.
        held=held.checked_add(512).and_then(|n|n.checked_add(count as u64*64))
            .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: distinct selection incidence")?;
        pools.push(pool.iter().map(String::as_str).filter(|s|!used.contains(s)).collect::<Vec<_>>());
    }
    let n=pools.len();
    let mut owners=BTreeMap::<&str,usize>::new();
    let mut matched=vec![None;n];
    for start in 0..n{
        b.charge(n as u64+1,0)?;
        let mut parent=vec![None;n];
        let mut queue=VecDeque::from([start]);
        parent[start]=Some(start);
        let mut found=false;
        'augment:while let Some(mut i)=queue.pop_front(){
            for &available in &pools[i]{
                b.charge(1,0)?;
                if let Some(&j)=owners.get(available){
                    if parent[j].is_none(){parent[j]=Some(i);queue.push_back(j);}
                    continue
                }
                let mut leaf=available;
                loop{
                    b.charge(1,0)?;
                    owners.insert(leaf,i);
                    let old=matched[i].replace(leaf);
                    if i==start{break}
                    leaf=old.ok_or("E_INTERNAL: missing previous Methodology assignment")?;
                    i=parent[i].ok_or("E_INTERNAL: missing Methodology augmenting path")?;
                }
                found=true;
                break 'augment
            }
        }
        if !found{return Ok(None)}
    }
    // Starting from any free identity, follow reverse alternating paths
    // to mark the matched leaves which some other completion can release.
    let mut reverse=vec![Vec::new();n];
    let mut queue=VecDeque::new();
    let mut movable=vec![false;n];
    for (i,slots) in pools.iter().enumerate(){
        for &leaf in slots{
            b.charge(1,0)?;
            if let Some(&j)=owners.get(leaf){
                if i!=j{reverse[j].push(i);}
            }else if !movable[i]{movable[i]=true;queue.push_back(i);}
        }
    }
    while let Some(j)=queue.pop_front(){
        for &i in &reverse[j]{
            b.charge(1,0)?;
            if !movable[i]{movable[i]=true;queue.push_back(i);}
        }
    }
    Ok(Some(owners.into_iter().filter_map(|(id,i)|(!movable[i]).then_some(id)).collect()))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn tight_overlapping_slots_reserve_exactly_the_necessary_leaves()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(Default::default(),&cancel);
        let pool=|v:&str|v.split_whitespace().map(str::to_owned).collect::<Vec<_>>();
        let pools=[pool("a b"),pool("a b"),pool("b c d"),pool("d e")];
        assert_eq!(forced(&pools,&BTreeSet::new(),&mut b)?,Some(BTreeSet::from(["a","b"])));
        assert_eq!(forced(&pools,&BTreeSet::from(["c"]),&mut b)?,Some(BTreeSet::from(["a","b","d","e"])));
        assert_eq!(forced(&pools,&BTreeSet::from(["a"]),&mut b)?,None);
        let chain=[pool("a b"),pool("b c"),pool("c d"),pool("d e")];
        assert_eq!(forced(&chain,&BTreeSet::new(),&mut b)?,Some(BTreeSet::new()));
        Ok(())
    }
}
