//! Sparse exact-aperture reviewed co-occurrence, not a canonical attribute
//! or identity posterior. Fit/holdout is separated by durable source group.
use super::{Budget,Result,Value,json,qualification_group,vector,normalize,identity_metric};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;
#[derive(Default)]
struct Aperture<'a>{
    identities:BTreeSet<&'a str>, denied:BTreeSet<&'a str>,
    cues:BTreeMap<&'a str,bool>, conflicts:BTreeSet<&'a str>,
    feature:Option<&'a Value>, group:&'a str,
}
fn held(s:&str)->bool{s.as_bytes().first().is_some_and(|b|matches!(*b,b'0'|b'4'|b'8'|b'c'))}
#[derive(Default)]
struct Evidence<'a>{positive:BTreeSet<&'a str>,control:BTreeSet<&'a str>,gain:BTreeSet<&'a str>,
    exact:BTreeSet<&'a str>,conflict:bool}
pub(super) fn fit(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut apertures=BTreeMap::<(&str,&str),Aperture>::new();
    for row in rows{
        b.charge(1,c)?;
        if row["scope"]!="subject"{continue;}
        // Legacy rows without exact aperture cannot join independently
        // reviewed observations of an image containing multiple subjects.
        let Some(ap)=row["aperture"].as_str().filter(|s|!s.is_empty()&&*s!="sole-observation")else{continue;};
        let source=super::sha(&row["source"])?;let group=qualification_group(row)?;
        let term=super::text(&row["term"])?;
        let positive=row["positive"].as_bool().ok_or("E_EVIDENCE: reviewed polarity")?;
        b.reserve(256)?;
        let entry=apertures.entry((source,ap)).or_default();
        entry.group=group;
        if identity_metric::identity(term){
            if positive{entry.identities.insert(term);entry.feature=Some(&row["embedding"]);}
            else{entry.denied.insert(term);}
        }else if entry.cues.insert(term,positive).is_some_and(|old|old!=positive){entry.conflicts.insert(term);}
    }
    // Emit sparse term -> candidate only where independent fit positives
    // establish a unique association, with explicitly absent contrast.
    let mut fit_pos=BTreeMap::<&str,BTreeMap<&str,BTreeSet<&str>>>::new();
    let mut fit_neg=BTreeMap::<&str,BTreeSet<(&str,&str)>>::new();
    for a in apertures.values(){
        if held(a.group)||a.identities.len()!=1{continue;}
        let id=*a.identities.first().unwrap();if a.denied.contains(id){continue;}
        for (&term,&positive) in &a.cues{
            b.charge(1,c)?;b.reserve(128)?;
            if a.conflicts.contains(term){continue;}
            if positive{fit_pos.entry(term).or_default().entry(id).or_default().insert(a.group);}
            else{fit_neg.entry(term).or_default().insert((id,a.group));}
        }
    }
    let candidates=fit_pos.iter().filter_map(|(&term,ids)|{
        if ids.len()!=1{return None;}let (&id,groups)=ids.first_key_value()?;
        let controls=fit_neg.get(term)?;
        (groups.len()>=2&&controls.iter().filter(|(other,g)|*other!=id&&!groups.contains(g)).map(|(_,g)|*g).collect::<BTreeSet<_>>().len()>=2).then_some((term,id))
    }).collect::<BTreeMap<_,_>>();
    if candidates.is_empty(){return Ok(json!({}));}
    // Fit-only raw identity centroids are the baseline. Each independently
    // linked original contributes once to a class, not once per aperture.
    let mut source_features=BTreeMap::<(&str,&str),(Vec<f64>,usize)>::new();
    for a in apertures.values(){
        if held(a.group)||a.identities.len()!=1{continue;}
        let id=*a.identities.first().unwrap();if a.denied.contains(id){continue;}
        let Some(feature)=a.feature else{continue;};
        let mut v=vector(feature)?;if !normalize(&mut v){continue;}
        b.charge(v.len() as u64,c)?;
        let key=(id,a.group);
        if !source_features.contains_key(&key){b.reserve((v.len()as u64).checked_mul(8).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: association vectors")?)?;}
        let(sum,n)=source_features.entry(key).or_insert_with(||(vec![0.;v.len()],0));
        if sum.len()!=v.len(){return Err("E_SHAPE: association source features".into());}
        for (x,y) in sum.iter_mut().zip(v){*x+=y;}*n+=1;
    }
    let mut centroids=BTreeMap::<&str,Vec<f64>>::new();
    for((id,_),(mut v,_))in source_features{
        if !normalize(&mut v){continue;}
        b.charge(v.len()as u64,c)?;
        let sum=centroids.entry(id).or_insert_with(||vec![0.;v.len()]);
        for(x,y)in sum.iter_mut().zip(v){*x+=y;}
    }
    centroids.retain(|_,v|normalize(v));
    let mut evidence=BTreeMap::<&str,Evidence>::new();
    for (&(source,_),a) in &apertures{
        if a.identities.len()!=1||!a.cues.keys().any(|term|candidates.contains_key(term)){continue;}
        let id=*a.identities.first().unwrap();if a.denied.contains(id){continue;}
        // Evaluate raw identity against the same held original once, not
        // every cue/candidate pair. Ties are not counted as baseline hits.
        let baseline=if held(a.group){
            let mut v=vector(a.feature.ok_or("E_EVIDENCE: held identity feature")?)?;
            let mut best=None;let mut tied=false;
            if normalize(&mut v){for (&label,x)in &centroids{
                b.charge(v.len()as u64,c)?;
                let score=v.iter().zip(x).map(|(x,y)|x*y).sum::<f64>();
                if best.is_none_or(|(_,prior)|score>prior){best=Some((label,score));tied=false;}
                else if best.is_some_and(|(_,prior)|score==prior){tied=true;}
            }}
            best.filter(|_|!tied).map(|(label,_)|label)
        }else{None};
        for (&term,&positive) in &a.cues{
            let Some(&target)=candidates.get(term)else{continue;};
            b.charge(1,c)?;b.reserve(128)?;
            let e=evidence.entry(term).or_default();e.exact.insert(source);
            if a.conflicts.contains(term){e.conflict=true;continue;}
            if held(a.group){
                if positive && id==target{
                    e.positive.insert(a.group);
                    if baseline!=Some(target){e.gain.insert(a.group);}
                }else if positive{e.conflict=true;}
                else if id!=target{e.control.insert(a.group);}
            }
        }
    }
    let mut group_sources=BTreeMap::<&str,BTreeSet<&str>>::new();
    for (&(source,_),a) in &apertures{b.charge(1,c)?;b.reserve(128)?;group_sources.entry(a.group).or_default().insert(source);}
    let mut result=serde_json::Map::new();
    for(term,mut e)in evidence{
        if e.conflict||e.positive.is_empty()||e.gain.is_empty()||!e.positive.is_disjoint(&e.control)||e.control.is_empty(){continue;}
        let target=candidates[term];
        for group in fit_pos[term][target].iter().chain(e.positive.iter()).chain(e.control.iter()){
            for source in group_sources.get(group).into_iter().flatten(){b.charge(1,c)?;b.reserve(128)?;e.exact.insert(source);}
        }
        for (_,group) in &fit_neg[term]{
            for source in group_sources.get(group).into_iter().flatten(){b.charge(1,c)?;b.reserve(128)?;e.exact.insert(source);}
        }
        result.insert(term.to_owned(),json!({"identity":target,"fitPositiveGroups":fit_pos[term][target].len(),
            "heldPositiveGroups":e.positive.len(),"heldControlGroups":e.control.len(),"heldRawPriorityMisses":e.gain.len(),
            "reviewedExactSources":e.exact,"canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}));
    }
    Ok(Value::Object(result))
}
pub(super) fn priorities(model:&Value,proposals:&[Value],source:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut result=Vec::new();
    for proposal in proposals{
        b.charge(1,c)?;
        if proposal["scope"]!="subject"||proposal["calibrated"]!=false||proposal["exclusionAuthority"]!=false||
            proposal["competingNegativeEvidence"]==true{continue;}
        let Some(term)=proposal["term"].as_str()else{continue;};
        let a=&model["reviewedAssociations"][term];
        if a["canonicalWrite"]!=false||a["confidenceCalibrated"]!=false||a["exclusionAuthority"]!=false{continue;}
        let qualified=proposal["attributeProjectionMargin"].as_f64().is_some_and(|v|v>0.)||
            (proposal["attributeApertureEvidence"]["support"]=="two-independent-reviewed-source-groups"&&
            proposal["attributeApertureEvidence"]["margin"].as_f64().is_some_and(|v|v>0.));
        if !qualified||a["reviewedExactSources"].as_array().is_none_or(|s|s.iter().any(|s|s.as_str()==Some(source))){continue;}
        let Some(identity)=a["identity"].as_str().filter(|id|identity_metric::identity(id))else{continue;};
        result.push(json!({"term":identity,"scope":"subject","status":"learned-positive-retrieval","calibrated":false,
            "exclusionAuthority":false,"retrievalBasis":"held-reviewed-cue-association","associationCue":term}));
    }
    Ok(result)
}
#[cfg(test)]
mod tests{
    use super::*;
    fn rows(group:char,identity:&str,cue:bool,embedding:[f64;2],out:&mut Vec<Value>){
        let source=group.to_string().repeat(64);
        for(term,positive)in[(identity,true),("SP9999",cue)]{out.push(json!({"source":source,"aperture":"region-one",
            "scope":"subject","term":term,"positive":positive,"embedding":embedding}));}
    }
    #[test]fn association_recovers_held_variant_but_retracts_on_conflicting_review(){
        let mut r=vec![];
        rows('1',"CH10",true,[1.,0.],&mut r);rows('2',"CH10",true,[1.,0.],&mut r);
        rows('3',"CH20",false,[0.,1.],&mut r);rows('5',"CH20",false,[0.,1.],&mut r);
        rows('4',"CH10",true,[0.,1.],&mut r);rows('8',"CH20",false,[0.,1.],&mut r);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let association=fit(&r,&mut b,&c).unwrap();
        assert_eq!(association["SP9999"]["identity"],"CH10");
        assert_eq!(association["SP9999"]["heldRawPriorityMisses"],1);
        let model=json!({"reviewedAssociations":association});
        let p=json!({"scope":"subject","term":"SP9999","calibrated":false,"exclusionAuthority":false,"attributeProjectionMargin":0.2});
        assert_eq!(priorities(&model,&[p.clone()],&"6".repeat(64),&mut b,&c).unwrap()[0]["term"],"CH10");
        assert!(priorities(&model,&[p],&"4".repeat(64),&mut b,&c).unwrap().is_empty());
        // A newly reviewed other identity with the same cue revokes the
        // unique learned association, without altering the canonical K07.
        rows('6',"CH20",true,[0.,1.],&mut r);
        assert_eq!(fit(&r,&mut b,&c).unwrap(),json!({}));
    }
    #[test]fn separate_apertures_and_linked_groups_cannot_create_an_association(){
        let mut r=vec![];
        rows('1',"CH10",true,[1.,0.],&mut r);rows('2',"CH10",true,[1.,0.],&mut r);
        rows('3',"CH20",false,[0.,1.],&mut r);rows('5',"CH20",false,[0.,1.],&mut r);
        rows('4',"CH10",true,[0.,1.],&mut r);rows('8',"CH20",false,[0.,1.],&mut r);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        r[3]["aperture"]=json!("another-subject");
        assert_eq!(fit(&r,&mut b,&c).unwrap(),json!({}));
        r[3]["aperture"]=json!("region-one");
        for row in &mut r[2..4]{row["qualificationGroup"]=json!("1".repeat(64));}
        assert_eq!(fit(&r,&mut b,&c).unwrap(),json!({}));
    }
}
