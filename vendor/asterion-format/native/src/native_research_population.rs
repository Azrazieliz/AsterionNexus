//! Bounded E09 coordinator for actual canonical series investigation.
//! Each child remains the ordinary independent native research journal.
//! Transport, review, K07 admission and K01 construction keep their grants.
use super::*;

const PROTOCOL:&str="asterion.native-research-population/1";

fn child_request(state:&Value,op:&str,sequence:Option<u64>)->Value{
    let active=&state["active"];
    let mut q=json!({"method":"nativeResearch","operation":op,"run":active["run"],
        "namespace":state["owner"],"consumerRevision":state["baseline"]});
    if op=="start"{
        q["mode"]=json!("update-characters");q["series"]=active["series"].clone();
        q["reference"]=active["series"].clone();q["locale"]=state["locale"].clone();
    }
    if let Some(sequence)=sequence{q["expectedSequence"]=json!(sequence);}
    q
}

fn review_pending(actual:&Value)->bool{
    actual["phase"]=="review"&&(actual["proposalDigest"].as_str().is_none()||actual["recoveryRequiresReplan"]==true||
        actual["sourceRecovery"].as_array().is_some_and(|rows|!rows.is_empty()))
}

fn transport_blocked(actual:&Value)->bool{
    if actual["decisions"].as_object().is_some_and(|rows|rows.values().any(|decision|matches!(decision.as_str(),Some("include"|"exclude")))){
        return false;
    }
    match actual["phase"].as_str(){
        Some("awaiting-host")=>actual["pending"]["digest"].as_str().is_some_and(|digest|!digest.is_empty()),
        Some("investigating")=>actual["sourceRecovery"].as_array().is_some_and(|rows|!rows.is_empty()),
        _=>false,
    }
}

// Only the signed parent's active exact child can be put aside. Keep a live
// recovery reference, not an accepted roster or a statement of absent media.
fn defer_child(state:&mut Value,actual:&Value,reason:&str,b:&mut Budget<'_>)->Result<()>{
    if state["active"]["run"]!=actual["run"]||actual["sequence"].as_u64().is_none(){
        return Err("E_INTEGRITY: exact population child deferral".into());
    }
    let mut entry=state["active"].clone();
    entry["phase"]=actual["phase"].clone();
    entry["sequence"]=actual["sequence"].clone();
    entry["reason"]=json!(reason);
    entry["retryable"]=json!(actual["phase"]!="cancelled");
    if state["deferred"].is_null(){state["deferred"]=json!([]);}
    let prior=array(state,"deferred",65_536)?;
    b.charge(u64::try_from(prior.len())?,0)?;
    if prior.iter().any(|row|row["run"]==entry["run"]){
        return Err("E_INTEGRITY: duplicate deferred population child".into());
    }
    append(state,"deferred",entry)?;
    state["active"]=Value::Null;
    Ok(())
}

impl NativeSession{
    fn population_child_report(&mut self,c:&Value,state:&Value,allow_start:bool,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let run=label(&state["active"],"run",128)?;
        let root=std::path::Path::new(operative::field(c,"journal")?).join(&run).join("CURRENT");
        let operation=if allow_start&&!root.try_exists()?{"start"}else{"inspect"};
        let actual=self.research(&child_request(state,operation,None),b,cancel.clone())?;
        if actual["protocol"]!="asterion.native-research/1"||actual["run"]!=run||
            actual["producerRevision"]!=state["baseline"]||actual["objective"]["seriesScope"]!=state["active"]["series"]||
            actual["objective"]["mode"]!="update-characters"||actual["objective"]["locale"]!=state["locale"]{
            return Err("E_INTEGRITY: exact population child report".into());
        }
        Ok(actual)
    }

    pub(super) fn research_population(&mut self,c:&Value,q:&Value,id:&str,op:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if c["populationResearchGrant"]!=true||!id.starts_with("research-population-")||
            id=="research-population-"||!matches!(op,"populationStart"|"populationInspect"|"populationReviewList"|
                "populationAdvance"|"populationPause"|"populationResume"|"populationCancel"|
                "populationDefer"|"populationDeferredList"|"populationRequeue"){
            return Err("E_PERMISSION: independently scoped native series population grant required".into());
        }
        let max=positive(c,"maximumPopulationSeries",65_536)?;
        let read_only=matches!(op,"populationInspect"|"populationReviewList"|"populationDeferredList");
        let work=Work::open(c,id,!read_only)?;
        let pin=scope(self,c)?;
        let mut state=if let Some(saved)=work.load(self.source.namespace(),&self.trust,b)?{
            if saved["protocol"]!=PROTOCOL||saved["scope"]!=pin||saved["baseline"]!=self.source.revision()||saved["id"]!=id{
                return Err("E_REBASE_REQUIRED: exact E09 population scope changed".into());
            }
            saved
        }else{
            if op!="populationStart"{return Err("E_UNAVAILABLE: actual signed population checkpoint".into());}
            let locale=label(q,"locale",64)?;
            let maximum=positive(q,"maximumSeries",max)?;
            json!({"protocol":PROTOCOL,"id":id,"owner":self.source.namespace(),"baseline":self.source.revision(),"scope":pin,
                "sequence":0,"locale":locale,"maximumSeries":maximum,"phase":"active","after":null,"noMorePages":false,
                "catalogCount":null,"enumerated":0,"retiredSkipped":0,"pendingSeries":[],"active":null,"reviewReady":[],"deferred":[]})
        };
        let sequence=state["sequence"].as_u64().ok_or("E_INTEGRITY: population sequence")?;
        if !read_only&&op!="populationStart"&&q["expectedSequence"].as_u64()!=Some(sequence){
            return Err("E_CONFLICT: inspect the latest native population checkpoint".into());
        }
        let live=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
        let overhead=live.checked_mul(2).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: retained population checkpoint")?;
        let _held=self.reserve_external(overhead)?;
        let remaining=b.limits.memory_bytes.checked_sub(overhead).ok_or("E_RESOURCE_EXHAUSTED: population checkpoint and child workspace")?;
        let mut next_host=Value::Null;
        let mut changed=false;
        match op{
            "populationStart"=>{
                if q["locale"]!=state["locale"]||q["maximumSeries"]!=state["maximumSeries"]{
                    return Err("E_CONFLICT: this population run retains a different objective".into());
                }
                changed=sequence==0;
            },
            "populationPause"=>if state["phase"]=="active"{state["phase"]=json!("paused");changed=true;},
            "populationResume"=>if state["phase"]=="paused"{state["phase"]=json!("active");changed=true;},
            "populationCancel"=>if matches!(state["phase"].as_str(),Some("active"|"paused")){
                state["phase"]=json!("cancelled");changed=true;
            },
            "populationDefer"=>{
                if !matches!(state["phase"].as_str(),Some("active"|"paused"))||state["active"].is_null()||
                    q["childRun"]!=state["active"]["run"]{
                    return Err("E_SCOPE: deferral must select the exact active series child".into());
                }
                let actual=b.with_memory_cap(remaining,|b|self.population_child_report(c,&state,false,b,cancel))?;
                if q["expectedChildSequence"].as_u64().is_none()||q["expectedChildSequence"]!=actual["sequence"]{
                    return Err("E_CONFLICT: inspect the latest native child before deferral".into());
                }
                let reason=match q.get("deferReason"){
                    None=>{
                        if !matches!(actual["phase"].as_str(),Some("investigating"|"awaiting-host"|"cancelled"))&&!review_pending(&actual){
                            return Err("E_STATE: owner review or admission cannot be deferred as a transport failure".into());
                        }
                        "explicit-defer"
                    },
                    Some(reason) if reason=="transport-blocked"=>{
                        if state["phase"]!="active"||!transport_blocked(&actual){
                            return Err("E_STATE: only an unreviewed exact blocked source may be set aside by the transport driver".into());
                        }
                        "transport-blocked"
                    },
                    _=>return Err("E_TYPE: exact population deferral reason".into()),
                };
                defer_child(&mut state,&actual,reason,b)?;
                changed=true;
            },
            "populationRequeue"=>{
                if !matches!(state["phase"].as_str(),Some("active"|"catalog-frontier-exhausted"|"bounded-frontier"))||!state["active"].is_null(){
                    return Err("E_STATE: requeue needs an idle authorized population frontier".into());
                }
                let run=label(q,"childRun",128)?;
                let saved=state["deferred"].as_array_mut().ok_or("E_UNAVAILABLE: no unresolved population child")?;
                b.charge(u64::try_from(saved.len())?,0)?;
                let index=saved.iter().position(|row|row["run"]==run).ok_or("E_SCOPE: exact deferred child is not in this run")?;
                if saved[index]["retryable"]!=true{return Err("E_STATE: cancelled child cannot be restarted by the parent".into());}
                let entry=saved.remove(index);
                // Reopen the same signed child, with the original immutable
                // series selection. This transition has no host side effect.
                state["active"]=json!({"run":entry["run"],"series":entry["series"],"entryDigest":entry["entryDigest"]});
                state["phase"]=json!("active");changed=true;
            },
            "populationAdvance"=>{
                if state["phase"]!="active"{return Err("E_STATE: inactive population cannot advance".into());}
                if state["active"].is_null(){
                    let enumerated=state["enumerated"].as_u64().ok_or("E_INTEGRITY: population enumeration count")?;
                    let maximum=state["maximumSeries"].as_u64().ok_or("E_INTEGRITY: population scope bound")?;
                    if array(&state,"pendingSeries",32)?.is_empty()&&state["noMorePages"]==false&&enumerated<maximum{
                        let page=b.with_memory_cap(remaining,|b|{
                            let (taxonomy,_memory)=self.collection_taxonomy(c,c["taxonomy"]["revision"].as_str(),false,b)?;
                            crate::canonical_series::population_page(&taxonomy.source.reader,state["after"].as_str(),
                                (maximum-enumerated).min(32),&taxonomy.lease(),taxonomy.now,b)
                        })?;
                        if page["namespace"]!=c["taxonomy"]["namespace"]||page["revision"]!=c["taxonomy"]["revision"]||
                            page["canonicalAuthority"]!="pinned-signed-K07"||page["order"]!="canonical-code-lexical"||
                            (!state["catalogCount"].is_null()&&page["count"]!=state["catalogCount"]){
                            return Err("E_INTEGRITY: population page differs from exact K07 series snapshot".into());
                        }
                        let entries=array(&page,"entries",32)?;
                        let count=enumerated.checked_add(entries.len() as u64).filter(|n|*n<=maximum)
                            .ok_or("E_LIMIT: population enumeration")?;
                        let mut pending=Vec::new();
                        let mut skipped=state["retiredSkipped"].as_u64().ok_or("E_INTEGRITY: retired series count")?;
                        for row in entries{
                            b.branch()?;let series=label(row,"canonicalId",128)?;
                            if row["lifecycle"]=="retired"{skipped=skipped.checked_add(1).ok_or("E_LIMIT: retired series")?;continue;}
                            if row["lifecycle"]!="active"{return Err("E_INTEGRITY: unknown signed series lifecycle".into());}
                            pending.push(json!({"series":series,"entryDigest":label(row,"entryDigest",64)?}));
                        }
                        let exhausted=page["complete"].as_bool().ok_or("E_INTEGRITY: actual series page completion")?;
                        if exhausted!=page["next"].is_null()||(!exhausted&&entries.last().is_none_or(|row|row["canonicalId"]!=page["next"]["after"])){
                            return Err("E_INTEGRITY: K07 series cursor and final row disagree".into());
                        }
                        state["enumerated"]=json!(count);state["retiredSkipped"]=json!(skipped);
                        state["catalogCount"]=page["count"].clone();state["noMorePages"]=json!(exhausted);
                        state["after"]=page["next"]["after"].clone();state["pendingSeries"]=json!(pending);
                        changed=true;
                    }
                    if !array(&state,"pendingSeries",32)?.is_empty(){
                        let next=state["pendingSeries"].as_array_mut().ok_or("E_INTEGRITY: pending population page")?.remove(0);
                        let child=operative::digest("native-research-population-child",&json!({"scope":pin,"population":id,"series":next}))?;
                        state["active"]=json!({"series":next["series"],"entryDigest":next["entryDigest"],"run":format!("population-child-{child}")});
                        // Persist this intent before starting any child.
                        changed=true;
                    }else if state["noMorePages"]==true||state["enumerated"]==state["maximumSeries"]{
                        state["phase"]=json!(if state["noMorePages"]==true{"catalog-frontier-exhausted"}else{"bounded-frontier"});
                        changed=true;
                    }
                }else{
                    let actual=b.with_memory_cap(remaining,|b|self.population_child_report(c,&state,true,b,cancel))?;
                    let run=label(&actual,"run",128)?;
                    let child_sequence=actual["sequence"].as_u64().ok_or("E_INTEGRITY: actual research child sequence")?;
                    let phase=operative::field(&actual,"phase")?;
                    let recovering=actual["sourceRecovery"].as_array().is_some_and(|rows|!rows.is_empty());
                    if phase=="investigating"||phase=="awaiting-host"||phase=="review"&&recovering{
                        next_host=child_request(&state,"advance",Some(child_sequence));
                    }else if phase=="cancelled"||review_pending(&actual){
                        // Cancelled ends only this child. A stale proposal is
                        // never review-ready; its separate exact recovery or
                        // continueResearch path remains available.
                        defer_child(&mut state,&actual,if phase=="cancelled"{"child-cancelled"}else{"source-replan-required"},b)?;
                        changed=true;
                    }else if matches!(phase,"review"|"submitted"|"approved"|"admitting"|"admitted"){
                        let ready=json!({"run":run,"series":state["active"]["series"],"entryDigest":state["active"]["entryDigest"],
                            "phase":phase,"proposalDigest":actual["proposalDigest"],"sequence":child_sequence,
                            "researchFrontierExhausted":actual["boundedFrontierExhausted"],"boundedStop":actual["boundedStop"]});
                        append(&mut state,"reviewReady",ready)?;
                        state["active"]=Value::Null;
                        changed=true;
                    }else{return Err("E_STATE: unsupported population child phase".into());}
                }
            },
            _=>{},
        }
        if changed{work.save(&mut state,self.signing.as_ref().ok_or("E_AUTHORITY: signed E09 population state")?,c,b)?;}
        let ready=array(&state,"reviewReady",65_536)?;
        let deferred=if state["deferred"].is_null(){&[][..]}else{array(&state,"deferred",65_536)?.as_slice()};
        let mut result=json!({"protocol":PROTOCOL,"run":id,"sequence":state["sequence"],"phase":state["phase"],
            "producer":state["owner"],"producerRevision":state["baseline"],"taxonomy":c["taxonomy"]["revision"],
            "active":state["active"],"enumeratedSeries":state["enumerated"],"catalogCount":state["catalogCount"],
            "retiredSkipped":state["retiredSkipped"],"readyCount":ready.len(),"deferredCount":deferred.len(),"nextHostStep":next_host,
            "populationComplete":false,"canonicalWrite":false,"knowledgeOperationallyAdmitted":false});
        if op=="populationReviewList"{
            let after=usize::try_from(q["after"].as_u64().unwrap_or(0))?;
            let limit=usize::try_from(q["limit"].as_u64().unwrap_or(16).clamp(1,64))?;
            if after>ready.len(){return Err("E_RANGE: exact retained population review page".into());}
            let end=after.saturating_add(limit).min(ready.len());
            result["reviews"]=json!(&ready[after..end]);
            result["next"]=if end<ready.len(){json!(end)}else{Value::Null};
        }
        if op=="populationDeferredList"{
            let after=usize::try_from(q["after"].as_u64().unwrap_or(0))?;
            if after>0&&q["expectedSequence"]!=state["sequence"]{
                return Err("E_CONFLICT: deferred population page changed; restart from the current signed checkpoint".into());
            }
            let limit=usize::try_from(q["limit"].as_u64().unwrap_or(16).clamp(1,64))?;
            if after>deferred.len(){return Err("E_RANGE: exact retained deferred population page".into());}
            let end=after.saturating_add(limit).min(deferred.len());
            result["deferred"]=json!(&deferred[after..end]);
            result["next"]=if end<deferred.len(){json!(end)}else{Value::Null};
        }
        b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]
mod future_population_disposition{
    use super::*;
    #[test]fn automated_unavailability_does_not_defer_owner_review_or_unrelated_work(){
        let pending=json!({"phase":"awaiting-host","pending":{"digest":"exact-source-effect"},"decisions":{}});
        assert!(transport_blocked(&pending));
        let recovery=json!({"phase":"investigating","sourceRecovery":["original-key"]});
        assert!(transport_blocked(&recovery));
        assert!(!transport_blocked(&json!({"phase":"investigating","sourceRecovery":[]})));
        let mut stale=json!({"phase":"review","sourceRecovery":["original-key"],"proposalDigest":"current","recoveryRequiresReplan":false});
        assert!(review_pending(&stale)); // explicit set-aside only; no automatic transport deferral
        assert!(!transport_blocked(&stale));
        stale["sourceRecovery"]=json!([]);assert!(!review_pending(&stale));
        let mut reviewed=pending;reviewed["decisions"]=json!({"candidate":"include"});
        assert!(!transport_blocked(&reviewed));
    }
    #[test]fn unresolved_series_releases_the_active_slot_without_entering_review(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let mut state=json!({"active":{"run":"child-a","series":"SE0012","entryDigest":"signed"},
            "reviewReady":[],"pendingSeries":[{"series":"SE0013"}]});
        let actual=json!({"run":"child-a","sequence":4,"phase":"review","proposalDigest":"old","recoveryRequiresReplan":true});
        assert!(review_pending(&actual));
        assert!(defer_child(&mut state,&json!({"run":"other-child","sequence":4}),"replacement",&mut b).is_err());
        defer_child(&mut state,&actual,"source-replan-required",&mut b).unwrap();
        assert!(state["active"].is_null());
        assert_eq!(state["deferred"][0]["sequence"],4);
        assert_eq!(state["deferred"][0]["retryable"],true);
        assert_eq!(state["pendingSeries"][0]["series"],"SE0013");
        assert!(state["reviewReady"].as_array().unwrap().is_empty());
    }
}
