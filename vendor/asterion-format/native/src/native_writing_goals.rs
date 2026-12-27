//! Track explicit protagonist and supporting-character intentions, attempts,
//! and recorded outcomes in the acquired parser's own exact scoped roles.
//! Presentation order is not chronology or a cause for declaring a goal
//! complete: absent outcome means merely not observed. Speaker-attributed
//! aspirations and narrator assertions are different evidence.
use super::*;
type Identity=(String,String,String,String);
#[derive(Default)]
struct Track{evidence:BTreeMap<String,(Value,Value)>}
#[derive(Clone)]
struct Goal{key:String,scope:String,character:String,goal:String,evidence:Value,dependencies:Value,latest:u64,active:bool,unresolved:bool}
fn actor(v:&Value)->Option<&str>{
    if !matches!(v["type"].as_str(),Some("character"|"person"|"agent")){return None}
    v["entity"].as_str().filter(|s|!s.is_empty())
}
fn objective(v:&Value)->Option<&str>{
    if !matches!(v["type"].as_str(),Some("goal"|"objective"|"event")){return None}
    v["entity"].as_str().filter(|s|!s.is_empty())
}
fn tracks(carriage:&Value,b:&mut Budget<'_>)->Result<Vec<Goal>>{
    if carriage["schema"]!="asterion.writing-narrative-carriage/1"||carriage["canonicalWrite"]!=false||carriage["independentAcceptance"]!=false{return Ok(Vec::new())}
    let mut goals=BTreeMap::<Identity,Track>::new();
    let mut dependencies=BTreeMap::<(String,String,String),BTreeMap<(String,String,String),Value>>::new();
    let mut active=BTreeSet::<(String,String,String)>::new();
    let mut newest=0u64;let mut memory=0u64;
    for source in carriage["sources"].as_array().into_iter().flatten(){
        let(Some(section),Some(parser))=(source["section"].as_u64(),source["parserProgramDigest"].as_str())else{continue};
        for claim in source["claims"].as_array().into_iter().flatten(){
            b.branch()?;
            if claim["commitment"]!="asserted"||!claim["speaker"].is_null(){continue}
            let atom=&claim["atom"];let Some(scope)=atom["scope"].as_str().filter(|s|!s.is_empty())else{continue};
            let Some(args)=atom["arguments"].as_array()else{continue};
            for id in args.iter().filter_map(actor){
                if section<newest{continue}
                if section>newest{active.clear();newest=section;}
                active.insert((parser.into(),scope.into(),id.into()));
            }
            if args.len()!=2{continue}
            if atom["negative"]==false{
                if let (Some(a),Some(z),Some(relation))=(objective(&args[0]),objective(&args[1]),
                    atom["predicate"].as_str().filter(|s|matches!(*s,"requires"|"enables"|"prevents"))){
                    if a!=z{
                        let edge=(a.to_owned(),relation.to_owned(),z.to_owned());
                        let anchor=json!({"section":section,"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
                        for id in [a,z]{
                            let links=dependencies.entry((parser.into(),scope.into(),id.into())).or_default();
                            if !links.contains_key(&edge){
                                memory=memory.checked_add((parser.len()+scope.len()+a.len()+z.len()+relation.len())as u64+640).ok_or("E_LIMIT: acquired objective dependency")?;
                                if memory>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: acquired objective dependency".into())}
                            }
                            links.insert(edge.clone(),anchor.clone());
                        }
                    }
                }
            }
            let (Some(character),Some(goal))=(actor(&args[0]),objective(&args[1]))else{continue};
            let Some(negative)=atom["negative"].as_bool()else{continue};
            let Some(predicate)=atom["predicate"].as_str().filter(|p|matches!(*p,"intends"|"pursues"|"attempts"|"achieves"|"abandons"|"fails-to-achieve"))else{continue};
            let key=(parser.into(),scope.into(),character.into(),goal.into());
            let state=if negative{format!("not {predicate}")}else{predicate.to_owned()};
            let anchor=json!({"section":section,"sourceLiteralSha256":source["literalSha256"],"span":claim["span"],"spanSha256":claim["spanSha256"]});
            let entry=goals.entry(key).or_default();
            if let Some((_,last))=entry.evidence.get_mut(&state){*last=anchor;}
            else{
                memory=memory.checked_add((parser.len()+scope.len()+character.len()+goal.len()+state.len())as u64+640).ok_or("E_LIMIT: acquired goal evidence")?;
                if memory>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: acquired goal evidence".into())}
                entry.evidence.insert(state,(anchor.clone(),anchor));
            }
        }
    }
    let mut rows=Vec::new();
    for ((parser,scope,character,goal),track)in goals{
        b.charge(track.evidence.len()as u64+1,0)?;
        if !["intends","pursues","attempts"].iter().any(|k|track.evidence.contains_key(*k)){continue}
        let outcome=track.evidence.contains_key("achieves")||track.evidence.contains_key("abandons");
        // Confirmed failure can coexist with further pursuit; absence of
        // outcome is not an inferred failure and source order is not time.
        let latest=track.evidence.values().filter_map(|(_,z)|z["section"].as_u64()).max().unwrap_or(0);
        let evidence=json!(track.evidence.iter().map(|(state,(a,z))|json!({"predicate":state,"firstAnchor":a,"lastAnchor":z})).collect::<Vec<_>>());
        let connected=dependencies.get(&(parser.clone(),scope.clone(),goal.clone()));
        let dependencies=json!(connected.into_iter().flat_map(|m|m.iter()).map(|((a,r,z),anchor)|json!({"from":a,"relation":r,"to":z,"sourceAnchor":anchor})).collect::<Vec<_>>());
        let key=operative::digest_metered("writing-acquired-character-goal/1",&json!({"parser":parser,"scope":scope,"character":character,"goal":goal,"evidence":evidence,"dependencies":dependencies}),&mut|n|b.charge(n,0))?;
        rows.push(Goal{key,active:active.contains(&(parser,scope.clone(),character.clone())),scope,character,goal,evidence,dependencies,latest,unresolved:!outcome});
    }
    rows.sort_by(|a,z|z.active.cmp(&a.active).then(z.unresolved.cmp(&a.unresolved)).then(z.latest.cmp(&a.latest)).then(a.key.cmp(&z.key)));
    Ok(rows)
}
pub(super) fn condition(mut capture:String,carriage:&Value,b:&mut Budget<'_>,
    mut fits:impl FnMut(&str,&mut Budget<'_>)->Result<bool>)->Result<(String,Value)>{
    let rows=tracks(carriage,b)?;
    let mut included=Vec::new();let mut pending=Vec::new();let mut links=Vec::new();
    let mut active=0u64;
    for row in rows{
        b.branch()?;
        let evidence=row.evidence.as_array().unwrap().iter().map(|r|json!({
            "relation":r["predicate"],"firstSourceSection":r["firstAnchor"]["section"],"lastSourceSection":r["lastAnchor"]["section"]
        })).collect::<Vec<_>>();
        let compact=json!({"scope":row.scope,"character":row.character,"objective":row.goal,"observations":evidence,
            "outcome":if row.unresolved{"no explicit achievement or abandonment observed"}else{"explicit outcome observation; see exact relations"}});
        let wire=compact.to_string();
        let header=if included.is_empty(){"\nEarlier acquired character objectives (source presentation order only; preserve or intentionally develop motivations as directed):\n"}else{"\n"};
        let extent=capture.len().checked_add(header.len()).and_then(|n|n.checked_add(wire.len())).ok_or("E_LIMIT: goal recall capture")?;
        if extent as u64<=b.limits.memory_bytes{
            let candidate=format!("{capture}{header}{wire}");
            if fits(&candidate,b)?{
                capture=candidate;included.push(row.key.clone());if row.active{active+=1;}
                // A broad objective with many dependencies still fits as a
                // compact row. Add each exact dependency separately.
                for dependency in row.dependencies.as_array().unwrap(){
                    b.branch()?;
                    let edge=json!({"scope":row.scope,"fromObjective":dependency["from"],"relation":dependency["relation"],
                        "toObjective":dependency["to"],"sourceSection":dependency["sourceAnchor"]["section"]}).to_string();
                    let size=capture.len().checked_add(edge.len()+1).ok_or("E_LIMIT: objective dependency context")?;
                    if size as u64<=b.limits.memory_bytes{
                        let candidate=format!("{capture}\n{edge}");
                        if fits(&candidate,b)?{
                            capture=candidate;
                            links.push(operative::digest_metered("writing-objective-dependency-recall/1",&json!({"objectiveEvidence":row.key,"dependency":dependency}),&mut|n|b.charge(n,0))?);
                        }
                    }
                }
                continue
            }
        }
        pending.push(row.key);
    }
    Ok((capture,json!({"policy":"source-character-objectives/1","conditionedObjectiveEvidence":included,"capacityPendingObjectiveEvidence":pending,
        "activeCharacterObjectivesConditioned":active,"conditionedObjectiveDependencyEdges":links,"chronologyInferred":false,"canonicalTruthInferred":false})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn goal_and_prerequisite_recalled_without_mixing_scope_or_speaker()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let claim=|p:&str,a:&str,t:&str,z:&str,scope:&str,commitment:&str|json!({"atom":{"predicate":p,"negative":false,"scope":scope,
            "arguments":[{"type":t,"entity":a},{"type":"goal","entity":z}]},"commitment":commitment,
            "speaker":if commitment=="quoted"{json!("Mira")}else{Value::Null},"span":[1,4],"spanSha256":"exact"});
        let src=|section:u64,claims:Vec<Value>|json!({"section":section,"parserProgramDigest":"parser","literalSha256":format!("src{section}"),"claims":claims});
        let carry=json!({"schema":"asterion.writing-narrative-carriage/1","canonicalWrite":false,"independentAcceptance":false,"sources":[
            src(1,vec![claim("intends","Mira","character","return home","expedition","asserted"),claim("requires","return home","goal","find map","expedition","asserted")]),
            src(2,vec![claim("achieves","Mira","character","return home","dream","asserted"),claim("achieves","Mira","character","return home","expedition","quoted")]),
            src(8,vec![claim("attempts","Mira","character","return home","expedition","asserted")])]});
        let rows=tracks(&carry,&mut b)?;assert_eq!(rows.len(),1);assert!(rows[0].active&&rows[0].unresolved);
        assert_eq!(rows[0].dependencies[0]["to"],"find map");
        let (capture,receipt)=condition("Owner direction".into(),&carry,&mut b,|_,_|Ok(true))?;
        assert!(capture.contains("find map"));assert!(capture.contains("no explicit achievement or abandonment observed"));
        assert!(!capture.contains("dream"));assert_eq!(receipt["activeCharacterObjectivesConditioned"],1);
        assert!(capture.starts_with("Owner direction"));Ok(())
    }
}
