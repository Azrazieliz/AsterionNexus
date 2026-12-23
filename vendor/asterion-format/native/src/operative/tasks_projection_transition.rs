//! Host-only scoped live index transition in the existing native task store.
//! Actual affected rows and unaffected rows are compared inside one SQLite
//! transaction. Original execution records remain immutable and reopenable.
use super::*;

const LIMIT:usize=512;
type CachedRow=(String,String,String);
fn live_row(db:&Connection,key:&str)->Result<Option<CachedRow>>{
    Ok(db.query_row("SELECT owner_file,target,record FROM live_projection_calls WHERE key=?1",[key],
        |r|Ok((r.get(0)?,r.get(1)?,r.get(2)?))).optional()?)
}
fn unaffected_row(db:&Connection,owner_file:&str,targets:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Option<(String,CachedRow)>>{
    let mut statement=db.prepare("SELECT key,owner_file,target,record FROM live_projection_calls ORDER BY key LIMIT 513")?;
    let rows=statement.query_map([],|r|Ok((r.get::<_,String>(0)?,(r.get::<_,String>(1)?,r.get::<_,String>(2)?,r.get::<_,String>(3)?))))?;
    for (i,row) in rows.enumerate(){
        b.branch()?;if i==LIMIT{break;}
        let (key,scope)=row?;
        if scope.0!=owner_file||!targets.contains(&scope.1){return Ok(Some((key,scope)));}
    }
    Ok(None)
}
impl Journal{
    pub(crate) fn apply_live_projection_transition(&mut self,scope:&Value,targets:&BTreeSet<String>,
        successor_targets:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Value>{
        let owner_file=super::super::field(scope,"ownerFileKey")?;hash(owner_file)?;
        if targets.is_empty()||targets.len()>LIMIT||targets.len()!=successor_targets.len()||!targets.is_disjoint(successor_targets){
            return Err("E_LIMIT: exact changed live projection target roster".into());
        }
        let affected_set=targets.union(successor_targets).cloned().collect::<BTreeSet<_>>();
        for target in &affected_set{hash(target)?;}
        let transition=digest("native-live-projection-transition/v1",&json!({"scope":scope,"targets":targets,
            "successorTargets":successor_targets}))?;
        self.write(b,|db,policy,_,b|{
            if let Some(record)=db.query_row("SELECT record FROM live_projection_transitions WHERE transition=?1",[&transition],
                |r|r.get::<_,String>(0)).optional()?{
                let stored=read_record(db,&record,policy,b)?;
                if stored["transition"]!=transition||stored["scope"]!=*scope||stored["targets"]!=json!(targets)||
                    stored["successorTargets"]!=json!(successor_targets){
                    return Err("E_INTEGRITY: retained exact live projection transition".into());
                }
                return Ok(stored);
            }
            let mut candidates=Vec::new();
            for target in targets{
                let mut statement=db.prepare("SELECT key,record FROM live_projection_calls WHERE owner_file=?1 AND target=?2 ORDER BY key LIMIT 513")?;
                let rows=statement.query_map(params![owner_file,target],|r|Ok((r.get::<_,String>(0)?,r.get::<_,String>(1)?)))?;
                for row in rows{
                    b.branch()?;
                    if candidates.len()>=LIMIT||(candidates.len()as u64+1)*1024>b.limits.memory_bytes/8{
                        return Err("E_RESOURCE_EXHAUSTED: exact warm affected projection rows".into());
                    }
                    let (key,record)=row?;candidates.push((key,target.clone(),record));
                }
            }
            let unaffected=unaffected_row(db,owner_file,&affected_set,b)?;
            let unaffected_record=unaffected.as_ref().map(|(key,scope)|->Result<Value>{
                let original:Option<String>=db.query_row("SELECT record FROM live_projection_observations WHERE key=?1",
                    [key],|r|r.get(0)).optional()?;
                if original.as_deref()!=Some(scope.2.as_str()){
                    return Err("E_INTEGRITY: unaffected live projection lacks its actual immutable observation".into());
                }
                read_record(db,&scope.2,policy,b)
            }).transpose()?;
            let pure:Option<(String,String,String)>=if unaffected.is_none(){
                b.charge(4,0)?;
                db.query_row("SELECT key,scope,record FROM (SELECT key,scope,record FROM calls ORDER BY key LIMIT 512) AS observed WHERE EXISTS(SELECT 1 FROM call_observations o WHERE o.key=observed.key AND o.record=observed.record) AND NOT EXISTS(SELECT 1 FROM call_conflicts c WHERE c.key=observed.key) ORDER BY key LIMIT 1",
                    [],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?))).optional()?
            }else{None};
            let pure_record=pure.as_ref().map(|(_,scope,record)|->Result<Value>{
                let stored=read_record(db,record,policy,b)?;
                if stored["scope"]!=*scope{return Err("E_INTEGRITY: unaffected retained task call scope".into());}
                Ok(stored)
            }).transpose()?;
            let mut removed=Vec::new();
            for(key,target,record)in candidates{
                b.branch()?;
                let before=live_row(db,&key)?.ok_or("E_INTEGRITY: live projection vanished before exact removal")?;
                let actual=read_record(db,&record,policy,b)?;
                let historic:Option<String>=db.query_row("SELECT record FROM live_projection_observations WHERE key=?1",
                    [&key],|r|r.get(0)).optional()?;
                if before.0!=owner_file||before.1!=target||before.2!=record||historic.as_deref()!=Some(record.as_str())||
                    actual["scope"]["ownerFileKey"]!=owner_file||actual["scope"]["target"]!=target{
                    return Err("E_INTEGRITY: exact warm live affected projection and its immutable execution".into());
                }
                if db.execute("DELETE FROM live_projection_calls WHERE key=?1 AND owner_file=?2 AND target=?3 AND record=?4",
                    params![key,owner_file,target,record])?!=1||live_row(db,&key)?.is_some()||read_record(db,&record,policy,b)?!=actual{
                    return Err("E_INTEGRITY: live affected projection removal and historical retention".into());
                }
                removed.push(json!({"key":key,"target":target,"originalRecord":record,"removed":true,"historicalObservationRetained":true}));
            }
            let witness=if let Some((key,original))=unaffected{
                if live_row(db,&key)?.as_ref()!=Some(&original)||
                    unaffected_record.as_ref()!=Some(&read_record(db,&original.2,policy,b)?){
                    return Err("E_INTEGRITY: unrelated warm projection was not physically retained".into());
                }
                json!({"key":key,"kind":"live-affine","ownerFileKey":original.0,"target":original.1,"record":original.2,"retained":true})
            }else if let Some((key,scope,record))=pure{
                let after:Option<(String,String)>=db.query_row("SELECT scope,record FROM calls WHERE key=?1",
                    [&key],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
                if after.as_ref()!=Some(&(scope.clone(),record.clone()))||
                    pure_record.as_ref()!=Some(&read_record(db,&record,policy,b)?){
                    return Err("E_INTEGRITY: physically retained unaffected pure task call".into());
                }
                json!({"key":key,"kind":"retained-pure-call","scope":scope,"record":record,"retained":true})
            }else{Value::Null};
            let receipt=json!({"protocol":"asterion.native-live-projection-transition/1","transition":transition,
                "scope":scope,"targets":targets,"successorTargets":successor_targets,"evictionObserved":!removed.is_empty(),"affected":removed,
                "unaffected":witness,"selectiveRetentionObserved":!witness.is_null()});
            let record=put_record(db,&receipt,policy,b)?;
            db.execute("INSERT INTO live_projection_transitions(transition,record) VALUES(?1,?2)",params![transition,record])?;
            Ok(receipt)
        })
    }

    pub(crate) fn reopen_live_projection_transition(&self,transition:&str,b:&mut Budget<'_>)->Result<Value>{
        hash(transition)?;b.charge(4,0)?;
        let record:String=self.db.query_row("SELECT record FROM live_projection_transitions WHERE transition=?1",[transition],|r|r.get(0))?;
        let actual=read_record(&self.db,&record,&self.policy,b)?;
        if actual["transition"]!=transition{return Err("E_INTEGRITY: exact retained native live projection transition identity".into());}
        let affected=actual["affected"].as_array().ok_or("E_INTEGRITY: actual removed projection witnesses")?;
        for entry in affected{
            b.branch()?;
            let key=super::super::field(entry,"key")?;
            let pinned=super::super::field(entry,"originalRecord")?;
            let historic:Option<String>=self.db.query_row("SELECT record FROM live_projection_observations WHERE key=?1",[key],|r|r.get(0)).optional()?;
            if live_row(&self.db,key)?.is_some()||historic.as_deref()!=Some(pinned)||
                read_record(&self.db,pinned,&self.policy,b)?["scope"]["target"]!=entry["target"]{
                return Err("E_INTEGRITY: actual native historical execution was not retained across projection cutover".into());
            }
        }
        if let Some(unaffected)=actual.get("unaffected").filter(|row|row.is_object()){
            let record=super::super::field(unaffected,"record")?;
            let retained=read_record(&self.db,record,&self.policy,b)?;
            let matches=match unaffected["kind"].as_str(){
                Some("live-affine")=>retained["scope"]["target"]==unaffected["target"]&&
                    retained["scope"]["ownerFileKey"]==unaffected["ownerFileKey"],
                Some("retained-pure-call")=>retained["scope"]==unaffected["scope"],
                _=>false,
            };
            if !matches{return Err("E_INTEGRITY: exact native retained unaffected execution evidence".into());}
        }
        Ok(actual)
    }
}


#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_owner_cutover_retains_successor_unrelated_and_historical_rows()->Result<()>{
        let dir=tempfile::tempdir()?;let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,memory_bytes:128<<20,..Default::default()},&cancel);
        let mut journal=Journal::open(dir.path(),Policy::default(),true,&mut b)?;
        let(owner,other,old,next)=("a".repeat(64),"b".repeat(64),"c".repeat(64),"d".repeat(64));
        let(affected,successor,unrelated)=("0".repeat(64),"1".repeat(64),"2".repeat(64));
        journal.write(&mut b,|db,policy,_,b|{
            for (key,physical,target) in [(&affected,&owner,&old),(&successor,&owner,&next),(&unrelated,&other,&old)]{
                let value=json!({"scope":{"ownerFileKey":physical,"target":target},"actualFixtureObservation":key});
                let record=put_record(db,&value,policy,b)?;
                db.execute("INSERT INTO live_projection_calls(key,owner_file,target,record) VALUES(?1,?2,?3,?4)",
                    params![key,physical,target,record])?;
                db.execute("INSERT INTO live_projection_observations(key,record) VALUES(?1,?2)",params![key,record])?;
            }
            Ok(())
        })?;
        let scope=json!({"ownerFileKey":owner,"namespace":"test","fromRevision":"old","toRevision":"new","phase":"promotion"});
        let prior=BTreeSet::from([old]);let following=BTreeSet::from([next]);
        let observed=journal.apply_live_projection_transition(&scope,&prior,&following,&mut b)?;
        assert_eq!(observed["evictionObserved"],true);
        assert_eq!(observed["affected"][0]["key"],affected);
        assert_eq!(observed["unaffected"]["key"],unrelated);
        assert!(live_row(&journal.db,&affected)?.is_none());
        assert!(live_row(&journal.db,&successor)?.is_some());
        assert!(live_row(&journal.db,&unrelated)?.is_some());
        assert_eq!(observed,journal.reopen_live_projection_transition(super::super::super::field(&observed,"transition")?,&mut b)?);
        assert_eq!(observed,journal.apply_live_projection_transition(&scope,&prior,&following,&mut b)?);
        Ok(())
    }
}
