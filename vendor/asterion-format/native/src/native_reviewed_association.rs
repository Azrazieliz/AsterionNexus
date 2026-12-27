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

// Directed cross-cue relationships are acquired only from explicitly reviewed
// co-observations. They remain sparse: no Cartesian product of K07 vocabulary,
// and no new numerical model is needed for a new active canonical tag.
#[derive(Default)]
struct CueAperture<'a>{
    group:&'a str, terms:BTreeMap<&'a str,bool>, conflicts:BTreeSet<&'a str>,
}
#[derive(Default)]
struct CueRelation<'a>{
    fit_positive:BTreeSet<&'a str>,fit_control:BTreeSet<&'a str>,
    held_positive:BTreeSet<&'a str>,held_control:BTreeSet<&'a str>,
    exact_sources:BTreeSet<&'a str>,contradiction:bool,
}
pub(super) fn fit_attributes(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    fit_attributes_scoped(rows,"subject",b,c)
}
pub(super) fn fit_image_attributes(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    fit_attributes_scoped(rows,"image",b,c)
}
fn fit_attributes_scoped(rows:&[Value],scope:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut apertures=BTreeMap::<(&str,&str),CueAperture>::new();
    let mut source_groups=BTreeMap::<&str,BTreeSet<&str>>::new();
    for row in rows{
        b.charge(1,c)?;
        if row["scope"]!=scope{continue;}
        // Whole-image reviews concern exactly the same original scene;
        // sole-observation is unambiguous here, unlike a multi-subject
        // source where explicit region binding is indispensable.
        let aperture=if scope=="image"{"whole-image"}else{
            let Some(a)=row["aperture"].as_str().filter(|s|!s.is_empty()&&*s!="sole-observation")else{continue;};a};
        let source=super::sha(&row["source"])?;let group=qualification_group(row)?;
        b.reserve(256)?;source_groups.entry(group).or_default().insert(source);
        let term=super::text(&row["term"])?;if identity_metric::identity(term){continue;}
        let positive=row["positive"].as_bool().ok_or("E_EVIDENCE: reviewed attribute polarity")?;
        let entry=apertures.entry((source,aperture)).or_default();
        entry.group=group;
        if entry.terms.insert(term,positive).is_some_and(|old|old!=positive){entry.conflicts.insert(term);}
    }
    // Discover only actual positive co-occurrences in fit sources. Absent
    // terms are never treated as negative labels, and controls need both
    // reviewed negatives in the same exact aperture.
    let mut relations=BTreeMap::<(&str,&str),CueRelation>::new();
    for a in apertures.values().filter(|a|!held(a.group)){
        for (&cue,&positive) in &a.terms{
            if !positive||a.conflicts.contains(cue){continue;}
            for (&target,&target_positive) in &a.terms{
                b.charge(1,c)?;
                if cue==target||!target_positive||a.conflicts.contains(target){continue;}
                if !relations.contains_key(&(cue,target)){b.reserve(512)?;}
                b.reserve(64)?;relations.entry((cue,target)).or_default().fit_positive.insert(a.group);
            }
        }
    }
    relations.retain(|_,r|r.fit_positive.len()>=2);
    for (&(source,_),a) in &apertures{
        // Traverse this aperture's actual reviewed pairs, not every possible
        // K07 term, nor every discovered global relationship.
        for (&cue,&positive) in &a.terms{
            for (&target,&target_positive) in &a.terms{
                b.charge(1,c)?;
                let Some(r)=relations.get_mut(&(cue,target))else{continue;};
                b.reserve(128)?;r.exact_sources.insert(source);
                if a.conflicts.contains(cue)||a.conflicts.contains(target)||(positive&&!target_positive){
                    r.contradiction=true;continue;
                }
                if held(a.group){
                    if positive&&target_positive{r.held_positive.insert(a.group);}
                    else if !positive&&!target_positive{r.held_control.insert(a.group);}
                }else if !positive&&!target_positive{r.fit_control.insert(a.group);}
            }
        }
    }
    let mut result=serde_json::Map::new();
    for ((cue,target),mut r) in relations{
        if r.contradiction||r.fit_control.len()<2||r.held_positive.is_empty()||r.held_control.is_empty()
            ||!r.fit_positive.is_disjoint(&r.fit_control)||!r.held_positive.is_disjoint(&r.held_control){continue;}
        for group in r.fit_positive.iter().chain(&r.fit_control).chain(&r.held_positive).chain(&r.held_control){
            for source in source_groups.get(group).into_iter().flatten(){b.charge(1,c)?;b.reserve(64)?;r.exact_sources.insert(source);}
        }
        result.entry(cue.to_string()).or_insert_with(||json!({}))[target]=json!({
            "fitPositiveGroups":r.fit_positive.len(),"fitControlGroups":r.fit_control.len(),
            "heldPositiveGroups":r.held_positive.len(),"heldControlGroups":r.held_control.len(),
            "reviewedExactSources":r.exact_sources,"canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false});
    }
    Ok(Value::Object(result))
}
pub(super) fn attribute_priorities(model:&Value,proposals:&[Value],source:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    attribute_priorities_scoped(model,proposals,source,"subject","reviewedAttributeAssociations",b,c)
}
pub(super) fn image_attribute_priorities(model:&Value,proposals:&[Value],source:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    attribute_priorities_scoped(model,proposals,source,"image","reviewedImageAttributeAssociations",b,c)
}
fn attribute_priorities_scoped(model:&Value,proposals:&[Value],source:&str,scope:&str,relation_key:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut result=Vec::new();
    let mut already=BTreeSet::new();
    for p in proposals{b.charge(1,c)?;if let Some(t)=p["term"].as_str(){already.insert(t);}}
    for proposal in proposals{
        b.charge(1,c)?;
        if proposal["scope"]!=scope||proposal["calibrated"]!=false||proposal["exclusionAuthority"]!=false||
            proposal["competingNegativeEvidence"]==true{continue;}
        let Some(cue)=proposal["term"].as_str().filter(|t|!identity_metric::identity(t))else{continue;};
        let qualified=proposal["attributeProjectionMargin"].as_f64().is_some_and(|v|v>0.)||
            (proposal["attributeApertureEvidence"]["support"]=="two-independent-reviewed-source-groups"&&
            proposal["attributeApertureEvidence"]["margin"].as_f64().is_some_and(|v|v>0.));
        if !qualified{continue;}
        for (target,evidence) in model[relation_key][cue].as_object().into_iter().flatten(){
            b.charge(1,c)?;
            if already.contains(target.as_str())||identity_metric::identity(target)||
                evidence["canonicalWrite"]!=false||evidence["confidenceCalibrated"]!=false||evidence["exclusionAuthority"]!=false||
                evidence["reviewedExactSources"].as_array().is_none_or(|v|v.iter().any(|s|s.as_str()==Some(source))){continue;}
            b.reserve((cue.len()+target.len())as u64+512)?;
            result.push(json!({"term":target,"scope":scope,"status":"learned-positive-retrieval","calibrated":false,
                "exclusionAuthority":false,"retrievalBasis":"held-reviewed-attribute-association","associationCue":cue}));
        }
    }
    Ok(result)
}

#[cfg(test)]
mod attribute_association_tests{
    use super::*;
    fn pair(rows:&mut Vec<Value>,source:char,aperture:&str,cue:bool,target:bool){
        for (term,positive) in [("SPelf",cue),("ETpointed",target)]{
            rows.push(json!({"source":source.to_string().repeat(64),"aperture":aperture,"term":term,
                "positive":positive,"scope":"subject","embedding":[1.,0.]}));
        }
    }
    #[test]fn independently_reviewed_scene_relationship_never_becomes_subject_evidence(){
        let mut rows=Vec::new();
        for (source,positive) in [('1',true),('2',true),('3',false),('5',false),('4',true),('8',false)]{
            for term in ["BGwater","LTreflection"]{
                rows.push(json!({"source":source.to_string().repeat(64),"aperture":"sole-observation","term":term,
                    "positive":positive,"scope":"image","embedding":[1.,0.]}));
            }
        }
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let model=json!({"reviewedImageAttributeAssociations":fit_image_attributes(&rows,&mut b,&c).unwrap()});
        let cue=json!({"scope":"image","term":"BGwater","calibrated":false,"exclusionAuthority":false,"attributeProjectionMargin":0.3});
        let proposed=image_attribute_priorities(&model,&[cue.clone()],&"6".repeat(64),&mut b,&c).unwrap();
        assert_eq!(proposed[0]["term"],"LTreflection");assert_eq!(proposed[0]["scope"],"image");
        assert_eq!(proposed[0]["calibrated"],false);assert!(attribute_priorities(&model,&[cue],&"6".repeat(64),&mut b,&c).unwrap().is_empty());
        rows.push(json!({"source":"7".repeat(64),"aperture":"sole-observation","term":"BGwater","positive":true,"scope":"image","embedding":[1.,0.]}));
        rows.push(json!({"source":"7".repeat(64),"aperture":"sole-observation","term":"LTreflection","positive":false,"scope":"image","embedding":[1.,0.]}));
        assert!(fit_image_attributes(&rows,&mut b,&c).unwrap()["BGwater"]["LTreflection"].is_null());
    }
    #[test]fn exact_held_cross_attribute_relation_is_retrieval_only_and_revocable(){
        let mut rows=Vec::new();
        for (source,cue,target) in [('1',true,true),('2',true,true),('3',false,false),('5',false,false),('4',true,true),('8',false,false)]{
            pair(&mut rows,source,"exact-region",cue,target);
        }
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let associations=fit_attributes(&rows,&mut b,&c).unwrap();
        let edge=&associations["SPelf"]["ETpointed"];
        assert_eq!(edge["heldPositiveGroups"],1);
        assert_eq!(edge["heldControlGroups"],1);
        assert_eq!(edge["confidenceCalibrated"],false);
        let model=json!({"reviewedAttributeAssociations":associations});
        let cue=json!({"term":"SPelf","scope":"subject","calibrated":false,"exclusionAuthority":false,
            "attributeProjectionMargin":0.2});
        assert_eq!(attribute_priorities(&model,&[cue.clone()],&"6".repeat(64),&mut b,&c).unwrap()[0]["term"],"ETpointed");
        assert!(attribute_priorities(&model,&[cue.clone()],&"4".repeat(64),&mut b,&c).unwrap().is_empty());
        let direct=json!({"term":"ETpointed","scope":"subject","competingNegativeEvidence":true});
        assert!(attribute_priorities(&model,&[cue,direct],&"6".repeat(64),&mut b,&c).unwrap().is_empty());
        pair(&mut rows,'6',"exact-region",true,false);
        assert!(fit_attributes(&rows,&mut b,&c).unwrap()["SPelf"]["ETpointed"].is_null());
    }
    #[test]fn independent_held_control_and_exact_aperture_are_not_optional(){
        let mut rows=Vec::new();
        for (source,cue,target) in [('1',true,true),('2',true,true),('3',false,false),('5',false,false),('4',true,true),('8',false,false)]{
            pair(&mut rows,source,"exact-region",cue,target);
        }
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        rows[9]["aperture"]=json!("different-person");
        assert_eq!(fit_attributes(&rows,&mut b,&c).unwrap(),json!({}));
        rows[9]["aperture"]=json!("exact-region");
        for row in &mut rows[2..4]{row["qualificationGroup"]=json!("1".repeat(64));}
        assert_eq!(fit_attributes(&rows,&mut b,&c).unwrap(),json!({}));
    }
}
