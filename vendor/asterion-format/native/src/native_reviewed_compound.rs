//! Sparse conjunctions of independently reviewed subject cues. This learns
//! retrieval priorities only when both individual cues are demonstrably
//! insufficient, but their co-occurrence transfers to a held original.
use super::{Budget,Result,Value,json,sha,text,qualification_group,identity_metric};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;
#[derive(Default)]
struct Aperture<'a>{group:&'a str,ids:BTreeSet<&'a str>,denied:BTreeSet<&'a str>,cues:BTreeMap<&'a str,bool>,conflicts:BTreeSet<&'a str>}
#[derive(Default)]
struct Counts<'a>{
    // positive conjunction; first cue alone; second cue alone
    fit:[BTreeSet<&'a str>;3],held:[BTreeSet<&'a str>;3],
    sources:BTreeSet<&'a str>,conflict:bool,
}
fn held(s:&str)->bool{s.as_bytes().first().is_some_and(|b|matches!(*b,b'0'|b'4'|b'8'|b'c'))}
fn family(s:&str)->&str{let len=s.bytes().take_while(u8::is_ascii_alphabetic).count();&s[..len]}
fn disjoint(rows:&[BTreeSet<&str>;3])->bool{rows[0].is_disjoint(&rows[1])&&rows[0].is_disjoint(&rows[2])&&rows[1].is_disjoint(&rows[2])}
pub(super) fn fit(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut apertures=BTreeMap::<(&str,&str),Aperture>::new();
    let mut groups=BTreeMap::<&str,BTreeSet<&str>>::new();
    for row in rows{
        b.charge(1,c)?;if row["scope"]!="subject"{continue;}
        let Some(ap)=row["aperture"].as_str().filter(|s|!s.is_empty()&&*s!="sole-observation")else{continue;};
        let source=sha(&row["source"])?;let group=qualification_group(row)?;let term=text(&row["term"])?;
        let positive=row["positive"].as_bool().ok_or("E_EVIDENCE: explicit conjunction polarity")?;
        b.reserve(256)?;groups.entry(group).or_default().insert(source);
        let a=apertures.entry((source,ap)).or_default();a.group=group;
        if identity_metric::identity(term){if positive{a.ids.insert(term);}else{a.denied.insert(term);}}
        else if a.cues.insert(term,positive).is_some_and(|old|old!=positive){a.conflicts.insert(term);}
    }
    let mut candidates=BTreeMap::<(&str,&str),BTreeSet<&str>>::new();
    // Only actual reviewed co-occurrences; never enumerate the whole K07.
    for a in apertures.values().filter(|a|!held(a.group)&&a.ids.len()==1){
        let id=*a.ids.first().unwrap();if a.denied.contains(id){continue;}
        for (&first,&p) in &a.cues{if !p||a.conflicts.contains(first){continue;}
            for (&second,&q) in &a.cues{
                b.charge(1,c)?;if first>=second||!q||family(first)==family(second)||a.conflicts.contains(second){continue;}
                if !candidates.contains_key(&(first,second)){b.reserve(192)?;}
                let ids=candidates.entry((first,second)).or_default();if ids.insert(id){b.reserve(64)?;}
            }
        }
    }
    let unique=candidates.into_iter().filter_map(|(key,ids)|(ids.len()==1).then(||(key,*ids.first().unwrap()))).collect::<BTreeMap<_,_>>();
    let mut evidence=BTreeMap::<(&str,&str),Counts>::new();
    for (&(source,_),a) in &apertures{
        if a.ids.len()!=1{continue;}
        let id=*a.ids.first().unwrap();if a.denied.contains(id){continue;}
        for (&first,&p) in &a.cues{for (&second,&q) in &a.cues{
            b.charge(1,c)?;if first>=second{continue;}
            let Some(&target)=unique.get(&(first,second))else{continue;};
            b.reserve(128)?;let e=evidence.entry((first,second)).or_default();e.sources.insert(source);
            if a.conflicts.contains(first)||a.conflicts.contains(second)||(p&&q&&id!=target)||(p&&q&&a.denied.contains(target)){
                e.conflict=true;continue;
            }
            let class=if p&&q&&id==target{Some(0)}else if p&&!q&&id!=target{Some(1)}
                else if !p&&q&&id!=target{Some(2)}else{None};
            if let Some(k)=class{if held(a.group){e.held[k].insert(a.group);}else{e.fit[k].insert(a.group);}}
        }}
    }
    let mut result=serde_json::Map::new();
    for ((first,second),mut e) in evidence{
        if e.conflict||e.fit[0].len()<2||e.fit[1].is_empty()||e.fit[2].is_empty()||
            e.held.iter().any(BTreeSet::is_empty)||!disjoint(&e.fit)||!disjoint(&e.held){continue;}
        for group in e.fit.iter().chain(&e.held).flatten(){for source in groups.get(group).into_iter().flatten(){
            b.charge(1,c)?;b.reserve(64)?;e.sources.insert(source);
        }}
        result.entry(first.to_owned()).or_insert_with(||json!({}))[second]=json!({
            "identity":unique[&(first,second)],"fitPositiveGroups":e.fit[0].len(),
            "fitSingleCueControls":[e.fit[1].len(),e.fit[2].len()],"heldPositiveGroups":e.held[0].len(),
            "heldSingleCueControls":[e.held[1].len(),e.held[2].len()],
            "reviewedExactSources":e.sources,"canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false});
    }
    Ok(Value::Object(result))
}
pub(super) fn priorities(model:&Value,proposals:&[Value],source:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut qualified=BTreeSet::new();let mut competing=BTreeSet::new();let mut denied_identity=BTreeSet::new();
    for row in proposals{
        b.charge(1,c)?;if row["scope"]!="subject"{continue;}
        let Some(term)=row["term"].as_str()else{continue;};
        if identity_metric::identity(term){
            if row["competingNegativeEvidence"]==true||row["identityContrastEvidence"]["margin"].as_f64().is_some_and(|m|m<0.){
                denied_identity.insert(term);
            }
            continue;
        }
        if row["competingNegativeEvidence"]==true{competing.insert(term);continue;}
        if row["calibrated"]!=false||row["exclusionAuthority"]!=false{continue;}
        if row["attributeProjectionMargin"].as_f64().is_some_and(|v|v>0.)||
            (row["attributeApertureEvidence"]["support"]=="two-independent-reviewed-source-groups"&&
             row["attributeApertureEvidence"]["confidenceCalibrated"]==false&&
             row["attributeApertureEvidence"]["margin"].as_f64().is_some_and(|v|v>0.)){
            qualified.insert(term);
        }
    }
    qualified.retain(|t|!competing.contains(t));
    let aliases=&model["reviewSourceGroupAliases"];let group=aliases[source].as_str().unwrap_or(source);
    let mut result=Vec::new();
    for first in &qualified{
        for (second,e) in model["reviewedCompoundIdentityAssociations"][*first].as_object().into_iter().flatten(){
            b.charge(1,c)?;
            if !qualified.contains(second.as_str())||family(first)==family(second)||e["canonicalWrite"]!=false||
                e["confidenceCalibrated"]!=false||e["exclusionAuthority"]!=false{continue;}
            if e["reviewedExactSources"].as_array().is_none_or(|sources|sources.iter().filter_map(Value::as_str).any(|s|
                s==source||aliases[s].as_str().unwrap_or(s)==group)){continue;}
            let Some(id)=e["identity"].as_str().filter(|t|identity_metric::identity(t)&&!denied_identity.contains(*t))else{continue;};
            b.reserve(512+first.len()as u64+second.len()as u64+id.len()as u64)?;
            result.push(json!({"term":id,"scope":"subject","status":"learned-positive-retrieval","calibrated":false,
                "exclusionAuthority":false,"retrievalBasis":"held-reviewed-compound-cue-association","associationCues":[first,second]}));
        }
    }
    Ok(result)
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn conjunction_distinguishes_independent_controls_that_each_single_cue_confuses(){
        let mut rows=Vec::new();
        for (source,id,a,z) in [('1',"CH1",true,true),('2',"CH1",true,true),('3',"CH2",true,false),
            ('5',"CH3",false,true),('4',"CH1",true,true),('8',"CH2",true,false),('c',"CH3",false,true)]{
            for(term,positive)in [(id,true),("HC001",a),("SP001",z)]{
                rows.push(json!({"source":source.to_string().repeat(64),"aperture":"actual-region","term":term,
                    "positive":positive,"scope":"subject","embedding":[1.,0.]}));
            }
        }
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let learned=fit(&rows,&mut b,&c).unwrap();
        assert_eq!(learned["HC001"]["SP001"]["identity"],"CH1");
        let model=json!({"reviewedCompoundIdentityAssociations":learned});
        let p=|term:&str|json!({"term":term,"scope":"subject","calibrated":false,"exclusionAuthority":false,"attributeProjectionMargin":0.2});
        assert!(priorities(&model,&[p("HC001")],&"6".repeat(64),&mut b,&c).unwrap().is_empty());
        assert_eq!(priorities(&model,&[p("HC001"),p("SP001")],&"6".repeat(64),&mut b,&c).unwrap()[0]["term"],"CH1");
        assert!(priorities(&model,&[p("HC001"),p("SP001")],&"4".repeat(64),&mut b,&c).unwrap().is_empty());
        rows[7]["positive"]=json!(true); // unchanged HC cue
        rows[8]["positive"]=json!(true); // CH2 now also has both cues
        assert!(fit(&rows,&mut b,&c).unwrap()["HC001"]["SP001"].is_null());
    }
}
