//! Indexed collection work inside the existing bounded task journal. These
//! rows contain frozen source references and scheduler decisions; K07 remains
//! the sole canonical identity/association authority. No original media lives
//! in these tables, and an enumeration cursor commits with its complete page.
use super::*;

#[cfg(test)]
#[path="tasks_collection_tests.rs"]mod tests;

pub(crate) const HOST_COLLECTION_PROTOCOL:&str="asterion.host-collection-continuation/1";
pub(crate) struct CollectionLock{_file:File}
impl Drop for CollectionLock{fn drop(&mut self){let _=FileExt::unlock(&self._file);}}

pub(super) fn live(db:&Connection,spec:&TaskSpec)->Result<()>{
    if spec.continuation_protocol.as_deref()!=Some(HOST_COLLECTION_PROTOCOL){return Ok(());}
    let run=super::super::field(&spec.context["collection"],"run")?;
    let row:Option<(String,String)>=db.query_row("SELECT scope,status FROM collection_runs WHERE id=?1",[run],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
    if row.is_none_or(|(scope,status)|spec.context["collection"]["scope"]!=scope||status!="active"){
        return Err("E_CANCELLED: the exact collection continuation authority is not active".into());
    }
    let identity=super::super::field(&spec.context["collection"],"identity")?;
    let bound:Option<(Option<String>,String,String)>=db.query_row("SELECT task,source,status FROM collection_entries WHERE run=?1 AND identity=?2",
        params![run,identity],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?))).optional()?;
    if bound.is_none_or(|(task,source,status)|task.as_deref()!=Some(spec.id.as_str())||spec.context["collection"]["sourceDigest"]!=source||status!="active"){
        return Err("E_PENDING: collection task has no current exact entry binding".into());
    }
    Ok(())
}
fn entry(db:&Connection,run:&str,identity:&str,policy:&Policy,b:&mut Budget<'_>)->Result<Value>{
    b.charge(1,0)?;
    let row:(u64,String,String,Option<String>,Option<String>,u64,u64,u64,Option<String>)=db.query_row(
        "SELECT ordinal,source,status,task,result,attempt,workspace,published_reservation,audit FROM collection_entries WHERE run=?1 AND identity=?2",
        params![run,identity],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?,r.get(3)?,r.get(4)?,r.get(5)?,r.get(6)?,r.get(7)?,r.get(8)?)))?;
    let task_status=if let Some(task)=row.3.as_deref(){b.charge(1,0)?;Some(required_state(db,task)?.status)}else{None};
    Ok(json!({"run":run,"identity":identity,"ordinal":row.0,"sourceDigest":row.1,"source":read_record(db,&row.1,policy,b)?,"status":row.2,"task":row.3,"taskStatus":task_status,
        "result":row.4.as_deref().map(|id|read_record(db,id,policy,b)).transpose()?,"attempt":row.5,"workspace":row.6,"publishedReservation":row.7,
        "audit":row.8.as_deref().map(|id|read_record(db,id,policy,b)).transpose()?}))
}
fn run(db:&Connection,id:&str,policy:&Policy,b:&mut Budget<'_>)->Result<Value>{
    identifier(id)?;b.charge(1,0)?;
    let row:(String,String,String,Option<String>,bool,u64,Option<u64>,Option<String>,Option<u64>,u64)=db.query_row(
        "SELECT scope,status,record,cursor,enumerated,entries,expected,sweep_revision,sweep_after,sweep_verified FROM collection_runs WHERE id=?1",[id],
        |r|Ok((r.get(0)?,r.get(1)?,r.get(2)?,r.get(3)?,r.get(4)?,r.get(5)?,r.get(6)?,r.get(7)?,r.get(8)?,r.get(9)?)))?;
    Ok(json!({"id":id,"scope":row.0,"status":row.1,"authorization":read_record(db,&row.2,policy,b)?,
        "cursor":row.3.as_deref().map(|id|read_record(db,id,policy,b)).transpose()?,"enumerated":row.4,"entries":row.5,"expected":row.6,
        "sweepRevision":row.7,"sweepAfter":row.8,"sweepVerified":row.9}))
}
fn charge_row(db:&Connection,bytes:u64,policy:&Policy,b:&mut Budget<'_>)->Result<()>{
    space(db,bytes,policy)?;retain_output(bytes,b)?;db.execute("UPDATE statistics SET value=value+?1 WHERE key='bytes'",[bytes])?;Ok(())
}
fn counts(db:&Connection,run:&str,old:Option<&str>,new:&str,number:u64,policy:&Policy,b:&mut Budget<'_>)->Result<()>{
    if old==Some(new){return Ok(());}
    if let Some(old)=old{if db.execute("UPDATE collection_counts SET count=count-?3 WHERE run=?1 AND status=?2 AND count>=?3",params![run,old,number])?!=1{return Err("E_INTEGRITY: exact collection status count underflow".into());}}
    let exists:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM collection_counts WHERE run=?1 AND status=?2)",params![run,new],|r|r.get(0))?;
    if !exists{charge_row(db,512,policy,b)?;}
    db.execute("INSERT INTO collection_counts(run,status,count) VALUES(?1,?2,?3) ON CONFLICT(run,status) DO UPDATE SET count=count+excluded.count",params![run,new,number])?;Ok(())
}

impl Journal{
    pub(crate) fn collection_schema(&mut self,b:&mut Budget<'_>)->Result<()>{
        self.write(b,|db,_,_,b|{b.charge(64,0)?;db.execute_batch(
            "CREATE TABLE IF NOT EXISTS collection_runs(id TEXT PRIMARY KEY,scope TEXT NOT NULL,record TEXT NOT NULL,status TEXT NOT NULL,
                cursor TEXT,enumerated INTEGER NOT NULL DEFAULT 0,entries INTEGER NOT NULL DEFAULT 0,expected INTEGER,sweep_revision TEXT,sweep_after INTEGER,sweep_verified INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID;
             CREATE TABLE IF NOT EXISTS collection_entries(run TEXT NOT NULL,identity TEXT NOT NULL,ordinal INTEGER NOT NULL,source TEXT NOT NULL,status TEXT NOT NULL,
                task TEXT,result TEXT,audit TEXT,attempt INTEGER NOT NULL DEFAULT 0,workspace INTEGER NOT NULL DEFAULT 0,published_reservation INTEGER NOT NULL DEFAULT 0,swept_revision TEXT,
                PRIMARY KEY(run,identity),UNIQUE(run,ordinal),UNIQUE(task)) WITHOUT ROWID;
             CREATE INDEX IF NOT EXISTS collection_frontier ON collection_entries(run,status,ordinal);
             CREATE INDEX IF NOT EXISTS collection_tasks ON collection_entries(run,task,ordinal);
             CREATE INDEX IF NOT EXISTS collection_active_space ON collection_entries(workspace,published_reservation);
             CREATE INDEX IF NOT EXISTS collection_sweep ON collection_entries(run,swept_revision);
             CREATE TABLE IF NOT EXISTS collection_counts(run TEXT NOT NULL,status TEXT NOT NULL,count INTEGER NOT NULL CHECK(count>=0),PRIMARY KEY(run,status)) WITHOUT ROWID;
             CREATE TABLE IF NOT EXISTS collection_pages(run TEXT NOT NULL,cursor TEXT NOT NULL,next TEXT,record TEXT NOT NULL,PRIMARY KEY(run,cursor)) WITHOUT ROWID;
             CREATE TABLE IF NOT EXISTS collection_targets(taxonomy TEXT NOT NULL,identity TEXT NOT NULL,namespace TEXT UNIQUE NOT NULL,record TEXT NOT NULL,bytes INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(taxonomy,identity)) WITHOUT ROWID;
             CREATE TABLE IF NOT EXISTS collection_evidence(owner TEXT NOT NULL,root TEXT NOT NULL,record TEXT NOT NULL,PRIMARY KEY(owner,root)) WITHOUT ROWID;
             CREATE TABLE IF NOT EXISTS collection_sweep_census(run TEXT NOT NULL PRIMARY KEY,revision TEXT NOT NULL,record TEXT NOT NULL) WITHOUT ROWID;
             CREATE TABLE IF NOT EXISTS collection_rebases(run TEXT NOT NULL,identity TEXT NOT NULL,previous_task TEXT NOT NULL,next_task TEXT UNIQUE NOT NULL,record TEXT NOT NULL,retained_workspace INTEGER NOT NULL,
                PRIMARY KEY(run,identity,previous_task)) WITHOUT ROWID;
             CREATE TABLE IF NOT EXISTS collection_association_rebases(task TEXT NOT NULL,checkpoint TEXT NOT NULL,record TEXT NOT NULL,
                PRIMARY KEY(task,checkpoint)) WITHOUT ROWID;
             CREATE INDEX IF NOT EXISTS collection_stage_fairness ON tasks(status,stage,ordinal);
             INSERT OR IGNORE INTO statistics(key,value) VALUES('collection_workspace',0),('collection_reserved_publication',0),('collection_target_bytes',0),('collection_active',0);")?;Ok(())})
    }
    pub(crate) fn collection_start(&mut self,id:&str,scope:&str,authorization:&Value,b:&mut Budget<'_>)->Result<Value>{
        identifier(id)?;hash(scope)?;
        self.write(b,|db,p,_,b|{
            let record=put_record(db,authorization,p,b)?;
            let old:Option<(String,String)>=db.query_row("SELECT scope,record FROM collection_runs WHERE id=?1",[id],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
            if let Some((old_scope,old_record))=old{if old_scope!=scope||old_record!=record{return Err("E_CONFLICT: collection identity already names another frozen source/policy".into());}}
            else{charge_row(db,2048,p,b)?;db.execute("INSERT INTO collection_runs(id,scope,record,status) VALUES(?1,?2,?3,'active')",params![id,scope,record])?;}
            run(db,id,p,b)
        })
    }
    pub(crate) fn collection_existing_run(&self,id:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        identifier(id)?;b.charge(1,0)?;
        let exists:bool=self.db.query_row("SELECT EXISTS(SELECT 1 FROM collection_runs WHERE id=?1)",[id],|row|row.get(0))?;
        if !exists{return Ok(None);}
        run(&self.db,id,&self.policy,b).map(Some)
    }
    pub(crate) fn collection_run(&self,id:&str,b:&mut Budget<'_>)->Result<Value>{run(&self.db,id,&self.policy,b)}
    pub(crate) fn collection_entry(&self,id:&str,identity:&str,b:&mut Budget<'_>)->Result<Value>{entry(&self.db,id,identity,&self.policy,b)}
    pub(crate) fn collection_lock(&self,id:&str,identity:&str)->Result<Option<CollectionLock>>{
        let name=format!("collection-{}",digest("collection-entry-lock",&json!([id,identity]))?);
        let file=lease_file(&self.root,&name)?;match FileExt::try_lock_exclusive(&file){Ok(())=>Ok(Some(CollectionLock{_file:file})),Err(error)if contended(&error)=>Ok(None),Err(error)=>Err(error.into())}
    }
    pub(crate) fn collection_page(&mut self,id:&str,scope:&str,cursor:&Value,page:&Value,receipt:&Value,b:&mut Budget<'_>)->Result<Value>{
        let values=page["entries"].as_array().filter(|values|values.len()<=self.policy.queue_scan as usize).ok_or("E_RESOURCE: actual bounded collection page")?;
        let next=page.get("next_cursor").ok_or("E_TYPE: actual canonical page continuation")?;
        let complete=page["complete"].as_bool().ok_or("E_TYPE: actual canonical page completeness")?;
        let count=page["count"].as_u64().filter(|count|*count<=self.policy.max_tasks).ok_or("E_RESOURCE: canonical collection exceeds its granted task capacity")?;
        if complete!=next.is_null()||(!complete&&next==cursor)||page["canonical_order"]!=true{return Err("E_INTEGRITY: canonical page is not a progressing exact ordered frontier".into());}
        self.write(b,|db,p,_,b|{
            let current=run(db,id,p,b)?;if current["scope"]!=scope||current["status"]!="active"{return Err("E_PERMISSION: canonical enumeration has no active frozen collection grant".into());}
            let cursor_key=put_record(db,cursor,p,b)?;let next_key=if next.is_null(){None}else{Some(put_record(db,next,p,b)?)};
            let page_record=put_record(db,&json!({"page":page,"receipt":receipt}),p,b)?;
            if let Some(prior)=db.query_row("SELECT record FROM collection_pages WHERE run=?1 AND cursor=?2",params![id,cursor_key],|r|r.get::<_,String>(0)).optional()?{
                if read_record(db,&prior,p,b)?["page"]!=*page{return Err("E_INTEGRITY: repeated canonical page changed its actual semantic observation".into());}return run(db,id,p,b);
            }
            if current["enumerated"]==true||current["cursor"]!=*cursor||current["expected"].as_u64().is_some_and(|expected|expected!=count){return Err("E_STALE: collection page cursor/count compare-and-swap failed".into());}
            let first=current["entries"].as_u64().ok_or("E_INTEGRITY: durable canonical frontier")?;
            let total=first.checked_add(values.len()as u64).filter(|total|*total<=count).ok_or("E_INTEGRITY: canonical enumeration exceeded its declared population")?;
            if complete&&total!=count{return Err("E_INCOMPLETE: canonical last page omitted or duplicated declared identities".into());}
            let mut ids=BTreeSet::new();for(index,value)in values.iter().enumerate(){
                b.charge(1,0)?;let identity=super::super::field(value,"identity")?;
                if identity.len()>1024||!ids.insert(identity)||value["object"].as_str().is_none()||value["revision"].as_str().is_none(){return Err("E_IDENTITY: unique canonical entries with actual object/revision required".into());}
                let record=put_record(db,value,p,b)?;charge_row(db,2048+identity.len()as u64,p,b)?;
                db.execute("INSERT INTO collection_entries(run,identity,ordinal,source,status) VALUES(?1,?2,?3,?4,'pending')",params![id,identity,first+index as u64,record])?;
            }
            if !values.is_empty(){counts(db,id,None,"pending",values.len()as u64,p,b)?;}
            charge_row(db,1024,p,b)?;db.execute("INSERT INTO collection_pages(run,cursor,next,record) VALUES(?1,?2,?3,?4)",params![id,cursor_key,next_key,page_record])?;
            db.execute("UPDATE collection_runs SET cursor=?2,enumerated=?3,entries=?4,expected=?5 WHERE id=?1",params![id,next_key,complete,total,count])?;
            run(db,id,p,b)
        })
    }
    pub(crate) fn collection_frontier(&self,id:&str,b:&mut Budget<'_>)->Result<Vec<String>>{
        b.charge(self.policy.queue_scan as u64,0)?;let mut q=self.db.prepare("SELECT identity FROM collection_entries WHERE run=?1 AND status='pending' ORDER BY ordinal LIMIT ?2")?;
        let rows=q.query_map(params![id,self.policy.queue_scan],|r|r.get::<_,String>(0))?;let mut result=Vec::new();let mut size=0u64;
        for value in rows{let value=value?;size=size.checked_add(value.len()as u64+64).filter(|size|*size<=b.limits.memory_bytes/32).ok_or("E_RESOURCE: collection frontier extent")?;result.push(value);}Ok(result)
    }
    pub(crate) fn collection_reserve(&mut self,id:&str,identity:&str,workspace:u64,published:u64,maximum_workspace:u64,maximum_published:u64,maximum_active:u64,b:&mut Budget<'_>)->Result<bool>{
        self.write(b,|db,p,_,b|{
            let item=entry(db,id,identity,p,b)?;if item["workspace"].as_u64().unwrap_or(0)>0{return Ok(true);}
            let(count,work,output,retained):(u64,u64,u64,u64)=db.query_row("SELECT (SELECT value FROM statistics WHERE key='collection_active'),(SELECT value FROM statistics WHERE key='collection_workspace'),(SELECT value FROM statistics WHERE key='collection_reserved_publication'),(SELECT value FROM statistics WHERE key='collection_target_bytes')",[],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?,r.get(3)?)))?;b.charge(5,0)?;
            if count>=maximum_active||work.checked_add(workspace).is_none_or(|sum|sum>maximum_workspace)||retained.checked_add(output).and_then(|sum|sum.checked_add(published)).is_none_or(|sum|sum>maximum_published){return Ok(false);}
            db.execute("UPDATE collection_entries SET workspace=?3,published_reservation=?4 WHERE run=?1 AND identity=?2",params![id,identity,workspace,published])?;
            db.execute("UPDATE statistics SET value=value+1 WHERE key='collection_active'",[])?;
            db.execute("UPDATE statistics SET value=value+?1 WHERE key='collection_workspace'",[workspace])?;
            db.execute("UPDATE statistics SET value=value+?1 WHERE key='collection_reserved_publication'",[published])?;Ok(true)
        })
    }
    pub(crate) fn collection_target(&self,taxonomy:&str,identity:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        b.charge(1,0)?;let record:Option<String>=self.db.query_row("SELECT record FROM collection_targets WHERE taxonomy=?1 AND identity=?2",params![taxonomy,identity],|r|r.get(0)).optional()?;
        record.as_deref().map(|id|read_record(&self.db,id,&self.policy,b)).transpose()
    }
    pub(crate) fn collection_retain_target(&mut self,taxonomy:&str,identity:&str,value:&Value,maximum:u64,b:&mut Budget<'_>)->Result<Value>{
        let namespace=super::super::field(&value["body"],"namespace")?;crate::neutral::NamespaceId::from_str(namespace)?;
        self.write(b,|db,p,_,b|{
            let current:Option<String>=db.query_row("SELECT record FROM collection_targets WHERE taxonomy=?1 AND identity=?2",params![taxonomy,identity],|r|r.get(0)).optional()?;
            if let Some(current)=current{return read_record(db,&current,p,b);}
            let bytes=value["body"]["retainedBytes"].as_u64().unwrap_or(80);
            let stored:u64=db.query_row("SELECT SUM(value) FROM statistics WHERE key IN ('collection_target_bytes','collection_reserved_publication')",[],|r|r.get(0))?;
            if stored.checked_add(bytes).is_none_or(|extent|extent>maximum){return Err("E_RESOURCE_EXHAUSTED: independent target/key retention exceeds the granted collection storage".into());}
            let record=put_record(db,value,p,b)?;charge_row(db,2048+identity.len()as u64,p,b)?;
            db.execute("INSERT INTO collection_targets(taxonomy,identity,namespace,record,bytes) VALUES(?1,?2,?3,?4,?5)",params![taxonomy,identity,namespace,record,bytes])?;
            db.execute("UPDATE statistics SET value=value+?1 WHERE key='collection_target_bytes'",[bytes])?;Ok(value.clone())
        })
    }
    pub(crate) fn collection_bind_task(&mut self,id:&str,identity:&str,source:&str,task:&str,b:&mut Budget<'_>)->Result<Value>{
        self.write(b,|db,p,_,b|{let current=entry(db,id,identity,p,b)?;
            if current["sourceDigest"]!=source||current["task"].as_str().is_some_and(|old|old!=task){return Err("E_STALE: collection source/task binding changed".into());}
            required_state(db,task)?;counts(db,id,current["status"].as_str(),"active",1,p,b)?;
            db.execute("UPDATE collection_entries SET task=?3,status='active' WHERE run=?1 AND identity=?2",params![id,identity,task])?;entry(db,id,identity,p,b)})
    }
    /// Atomically change the active immutable task binding only after the
    /// previous task has lost its promotion authority. Its workspace remains
    /// counted as retained history; only the new active reservation is later
    /// released by ordinary collection completion. Reopening the exact same
    /// signed rebase is idempotent.
    pub(crate) fn collection_bind_rebase(&mut self,id:&str,identity:&str,previous:&str,next:&str,
        authorization:&Value,maximum_workspace:u64,maximum_attempts:u64,b:&mut Budget<'_>)->Result<Value>{
        self.write(b,|db,p,_,b|{
            let item=entry(db,id,identity,p,b)?;
            let retained:Option<(String,String)>=db.query_row("SELECT next_task,record FROM collection_rebases WHERE run=?1 AND identity=?2 AND previous_task=?3",
                params![id,identity,previous],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
            if let Some((existing,record))=retained{
                if existing!=next||item["task"]!=next||read_record(db,&record,p,b)?!=*authorization{
                    return Err("E_CONFLICT: collection rebase already bound a different immutable continuation".into());
                }
                return Ok(item);
            }
            if run(db,id,p,b)?["status"]!="active"||item["task"]!=previous||
                item["attempt"].as_u64().unwrap_or(u64::MAX)>=maximum_attempts||
                !matches!(item["status"].as_str(),Some("active"|"paused"|"unavailable"|"cancelled")){
                return Err("E_STATE: exact stopped collection binding and remaining retry grant required".into());
            }
            let old=required_state(db,previous)?;let new=required_state(db,next)?;
            if old.status!="cancelled"||!matches!(new.status.as_str(),"queued"|"paused")||new.stage!=0{return Err("E_STATE: previous task must be fenced and replacement independently admitted".into());}
            let prior=spec(db,&old,p,b)?;let replacement=spec(db,&new,p,b)?;
            let rebase=replacement.rebase.as_ref().ok_or("E_REBASE: replacement task requires exact prior checkpoint")?;
            if rebase.task!=previous||rebase.spec!=old.spec||rebase.checkpoint!=old.checkpoint||rebase.authorization!=*authorization||
                prior.context["collection"]["identity"]!=identity||replacement.context["collection"]["identity"]!=identity||
                replacement.context["collection"]["run"]!=id||replacement.context["collection"]["sourceDigest"]!=item["sourceDigest"]{
                return Err("E_INTEGRITY: rebase binding cannot substitute a task or canonical source".into());
            }
            let workspace=item["workspace"].as_u64().filter(|n|*n>0).ok_or("E_RESOURCE: stopped collection work must retain its admitted workspace")?;
            let held:u64=db.query_row("SELECT value FROM statistics WHERE key='collection_workspace'",[],|r|r.get(0))?;
            if held.checked_add(workspace).is_none_or(|sum|sum>maximum_workspace){return Err("E_RESOURCE_EXHAUSTED: retain old collection history and reserve a new bounded workspace".into());}
            let record=put_record(db,authorization,p,b)?;charge_row(db,2048,p,b)?;
            db.execute("INSERT INTO collection_rebases(run,identity,previous_task,next_task,record,retained_workspace) VALUES(?1,?2,?3,?4,?5,?6)",
                params![id,identity,previous,next,record,workspace])?;
            counts(db,id,item["status"].as_str(),"active",1,p,b)?;
            db.execute("UPDATE statistics SET value=value+?1 WHERE key='collection_workspace'",[workspace])?;
            // An unbound stage-zero replacement may have been paused by a
            // concurrent queue scan. Make it runnable atomically with binding.
            if new.status=="paused"{
                event(db,next,"collection_rebase_bound",json!({"checkpoint":new.checkpoint,"previous":previous}),p,b)?;
                db.execute("UPDATE tasks SET status='queued',worker=NULL,claim=NULL,reason=NULL,work=0,memory=0,read_bytes=0,output_bytes=0,wall=0,cpu=0 WHERE id=?1",[next])?;
            }
            db.execute("UPDATE collection_entries SET task=?3,status='active',attempt=attempt+1,result=NULL,audit=NULL,swept_revision=NULL WHERE run=?1 AND identity=?2",params![id,identity,next])?;
            db.execute("UPDATE collection_runs SET sweep_revision=NULL,sweep_after=NULL,sweep_verified=0 WHERE id=?1",[id])?;
            entry(db,id,identity,p,b)
        })
    }
    /// A signed independently published candidate remains associated with
    /// its existing task and reservation. A conflict is a stopped association
    /// phase, not a failed constructor or an invitation to automatic retry.
    pub(crate) fn collection_hold_association(&mut self,id:&str,identity:&str,task:&str,expected:&str,reason:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.write(b,|db,p,_,b|{
            let item=entry(db,id,identity,p,b)?;let current=required_state(db,task)?;
            if item["task"]!=task||current.checkpoint!=expected{return Err("E_STALE: association checkpoint changed".into());}
            let prior=checkpoint(db,&current,p,b)?;
            if prior.phase!="association"||prior.native_state["associationRebaseRequired"]!=true{return Err("E_STATE: actual conflict checkpoint required".into());}
            if current.status!="paused"||item["status"]=="conflict"{return Ok(item);}
            if item["status"]!="active"{return Err("E_STATE: current collection entry cannot be stopped for association".into());}
            counts(db,id,Some("active"),"conflict",1,p,b)?;
            let record=put_record(db,reason,p,b)?;
            db.execute("UPDATE collection_entries SET status='conflict',result=?3 WHERE run=?1 AND identity=?2",params![id,identity,record])?;
            entry(db,id,identity,p,b)
        })
    }
    /// Activate the exact same immutable task only after the owner has
    /// durably signed the new association attempt. This transaction does not
    /// advance the computation, modify canonical data or reset task history.
    pub(crate) fn collection_resume_association(&mut self,id:&str,identity:&str,task:&str,expected:&str,successor:&Value,
        maximum_attempts:u64,b:&mut Budget<'_>)->Result<Value>{
        self.write(b,|db,p,_,b|{
            let item=entry(db,id,identity,p,b)?;let current=required_state(db,task)?;
            if run(db,id,p,b)?["status"]!="active"||item["task"]!=task||current.checkpoint!=expected{
                return Err("E_STALE: exact active collection and stopped association required".into());
            }
            let prior=checkpoint(db,&current,p,b)?;
            if prior.phase!="association"||prior.native_state["associationRebaseRequired"]!=true||
                successor["body"]["task"]!=task||successor["body"]["identity"]!=identity||successor["body"]["run"]!=id||
                successor["body"]["rebaseCheckpoint"]!=expected{
                return Err("E_INTEGRITY: successor is not bound to the exact stopped association".into());
            }
            let retained:Option<String>=db.query_row("SELECT record FROM collection_association_rebases WHERE task=?1 AND checkpoint=?2",
                params![task,expected],|r|r.get(0)).optional()?;
            if let Some(record)=retained.as_ref(){
                if read_record(db,record,p,b)?!=*successor{return Err("E_CONFLICT: different signed successor already activated".into());}
                if current.status=="queued"&&item["status"]=="active"{return Ok(item);}
            }
            if !matches!(current.status.as_str(),"queued"|"paused")||!matches!(item["status"].as_str(),Some("active"|"conflict"))||
                (retained.is_none()&&item["attempt"].as_u64().unwrap_or(u64::MAX)>=maximum_attempts)||item["workspace"].as_u64().unwrap_or(0)==0{
                return Err("E_STATE: stopped association has no remaining authorized attempt or workspace".into());
            }
            if dependency_health(db,task,p,b)?.is_some(){return Err("E_REBASE_REQUIRED: invalidated independent publication dependencies".into());}
            let first=retained.is_none();
            let record=put_record(db,successor,p,b)?;
            if first{
                charge_row(db,1024,p,b)?;
                db.execute("INSERT INTO collection_association_rebases(task,checkpoint,record) VALUES(?1,?2,?3)",params![task,expected,record])?;
            }
            event(db,task,if first{"collection_association_rebased"}else{"collection_association_recovered"},
                json!({"checkpoint":expected,"successor":record,"independentPublicationRetained":true}),p,b)?;
            counts(db,id,item["status"].as_str(),"active",1,p,b)?;
            db.execute("UPDATE tasks SET status='queued',worker=NULL,claim=NULL,reason=NULL,work=0,memory=0,read_bytes=0,output_bytes=0,wall=0,cpu=0 WHERE id=?1",[task])?;
            db.execute("UPDATE collection_entries SET status='active',attempt=attempt+?3,result=NULL,audit=NULL,swept_revision=NULL WHERE run=?1 AND identity=?2",params![id,identity,if first{1i64}else{0i64}])?;
            db.execute("UPDATE collection_runs SET sweep_revision=NULL,sweep_after=NULL,sweep_verified=0 WHERE id=?1",[id])?;
            entry(db,id,identity,p,b)
        })
    }
    pub(crate) fn collection_next_task(&self,id:&str,b:&mut Budget<'_>)->Result<Option<String>>{
        let active:u64=self.db.query_row("SELECT value FROM statistics WHERE key='collection_active'",[],|r|r.get(0))?;b.charge(active+1,0)?;
        Ok(self.db.query_row("SELECT e.task FROM collection_entries e INDEXED BY collection_frontier JOIN tasks t ON e.task=t.id WHERE e.run=?1 AND e.status='active' AND t.status='queued' ORDER BY t.stage,t.ordinal LIMIT 1",[id],|r|r.get(0)).optional()?)
    }
    pub(crate) fn collection_result(&mut self,id:&str,identity:&str,status:&str,result:&Value,release:bool,taxonomy:Option<(&str,u64)>,b:&mut Budget<'_>)->Result<Value>{
        if !matches!(status,"active"|"associated"|"unchanged"|"unavailable"|"conflict"|"rejected"|"cancelled"|"paused"|"pending"|"retired"){return Err("E_TYPE: explicit collection outcome state".into());}
        self.write(b,|db,p,_,b|{
            let current=entry(db,id,identity,p,b)?;counts(db,id,current["status"].as_str(),status,1,p,b)?;
            if release&&current["workspace"].as_u64().unwrap_or(0)>0{
                db.execute("UPDATE statistics SET value=value-1 WHERE key='collection_active'",[])?;
                db.execute("UPDATE statistics SET value=value-?1 WHERE key='collection_workspace'",[current["workspace"].as_u64().ok_or("E_INTEGRITY: exact active workspace reservation")?])?;
                db.execute("UPDATE statistics SET value=value-?1 WHERE key='collection_reserved_publication'",[current["publishedReservation"].as_u64().ok_or("E_INTEGRITY: exact active publication reservation")?])?;
            }
            let record=put_record(db,result,p,b)?;db.execute("UPDATE collection_entries SET status=?3,result=?4,workspace=CASE WHEN ?5 THEN 0 ELSE workspace END,published_reservation=CASE WHEN ?5 THEN 0 ELSE published_reservation END WHERE run=?1 AND identity=?2",params![id,identity,status,record,release])?;
            if let Some((taxonomy,size))=taxonomy{
                let prior:u64=db.query_row("SELECT bytes FROM collection_targets WHERE taxonomy=?1 AND identity=?2",params![taxonomy,identity],|r|r.get(0))?;
                if size>prior&&size-prior>current["publishedReservation"].as_u64().unwrap_or(0){return Err("E_RESOURCE_EXHAUSTED: actual published file exceeded its admitted retained-output reservation".into());}
                db.execute("UPDATE collection_targets SET bytes=?3 WHERE taxonomy=?1 AND identity=?2",params![taxonomy,identity,size])?;
                db.execute("UPDATE statistics SET value=value-?1+?2 WHERE key='collection_target_bytes'",params![prior,size])?;
            }
            entry(db,id,identity,p,b)
        })
    }
    pub(crate) fn collection_control(&mut self,id:&str,status:&str,b:&mut Budget<'_>)->Result<Value>{
        if !matches!(status,"active"|"paused"|"cancelled"){return Err("E_TYPE: collection control state".into());}
        self.write(b,|db,p,_,b|{let current=run(db,id,p,b)?;if current["status"]=="cancelled"&&status=="active"{return Err("E_REBASE_REQUIRED: a cancelled collection needs a new explicitly scoped run".into());}
            db.execute("UPDATE collection_runs SET status=?2 WHERE id=?1",params![id,status])?;run(db,id,p,b)})
    }
    pub(crate) fn collection_retry(&mut self,id:&str,identity:&str,b:&mut Budget<'_>)->Result<Value>{
        self.write(b,|db,p,_,b|{let current=entry(db,id,identity,p,b)?;
            if current["task"].is_string(){return Err("E_SCOPE: existing task retries must resume its exact durable task".into());}
            if !matches!(current["status"].as_str(),Some("unavailable"|"conflict"|"paused")){return Err("E_SCOPE: collection item does not need retry".into());}
            counts(db,id,current["status"].as_str(),"pending",1,p,b)?;db.execute("UPDATE collection_entries SET status='pending',attempt=attempt+1 WHERE run=?1 AND identity=?2",params![id,identity])?;entry(db,id,identity,p,b)})
    }
    pub(crate) fn collection_retry_task(&mut self,id:&str,identity:&str,maximum:u64,b:&mut Budget<'_>)->Result<bool>{
        self.write(b,|db,_,_,b|{b.charge(1,0)?;let changed=db.execute("UPDATE collection_entries SET attempt=attempt+1 WHERE run=?1 AND identity=?2 AND attempt<?3",params![id,identity,maximum])?;Ok(changed==1)})
    }
    pub(crate) fn collection_recovery_frontier(&self,id:&str,after:Option<u64>,limit:u32,b:&mut Budget<'_>)->Result<Value>{
        if limit==0||limit>self.policy.queue_scan{return Err("E_RESOURCE: bounded collection recovery frontier".into());}b.charge(limit as u64+1,0)?;
        let mut q=self.db.prepare("SELECT e.identity,e.ordinal FROM collection_entries e JOIN tasks t ON t.id=e.task WHERE e.run=?1 AND (e.status='active' OR (e.status='conflict' AND t.status='paused' AND e.workspace>0)) AND e.ordinal>?2 AND t.status IN ('running','paused','pause_requested','cancel_requested','invalidate_requested','completed','failed','cancelled','invalidated') ORDER BY e.ordinal LIMIT ?3")?;
        let rows=q.query_map(params![id,after.map(i64::try_from).transpose()?.unwrap_or(-1),limit+1],|r|Ok((r.get::<_,String>(0)?,r.get::<_,u64>(1)?)))?.collect::<std::result::Result<Vec<_>,_>>()?;
        let complete=rows.len()<=limit as usize;let mut entries=Vec::new();let mut cursor=after;let mut memory=0u64;
        for(identity,ordinal)in rows.into_iter().take(limit as usize){let value=entry(&self.db,id,&identity,&self.policy,b)?;memory=memory.checked_add(crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?).filter(|bytes|*bytes<=b.limits.memory_bytes/4).ok_or("E_RESOURCE: recovery frontier memory")?;entries.push(value);cursor=Some(ordinal);}
        Ok(json!({"entries":entries,"after":cursor,"complete":complete}))
    }
    pub(crate) fn collection_handoff(&mut self,owner:&str,root:&str,observation:&Value,b:&mut Budget<'_>)->Result<()>{
        if root.is_empty()||root.len()>1024{return Err("E_IDENTITY: actual source evidence root".into());}
        self.write(b,|db,p,_,b|{let record=put_record(db,observation,p,b)?;
            let exists:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM collection_evidence WHERE owner=?1 AND root=?2)",params![owner,root],|r|r.get(0))?;
            if !exists{charge_row(db,1024+root.len()as u64,p,b)?;}
            db.execute("INSERT INTO collection_evidence(owner,root,record) VALUES(?1,?2,?3) ON CONFLICT(owner,root) DO UPDATE SET record=excluded.record",params![owner,root,record])?;Ok(())})
    }
    pub(crate) fn collection_evidence(&self,owner:&str,root:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        b.charge(1,0)?;let record:Option<String>=self.db.query_row("SELECT record FROM collection_evidence WHERE owner=?1 AND root=?2",params![owner,root],|r|r.get(0)).optional()?;
        record.as_deref().map(|id|read_record(&self.db,id,&self.policy,b)).transpose()
    }
    /// Keep a current task fence through an actual canonical CAS. Interrupts
    /// serialize before or after this narrow effect, and a crash recovers from
    /// nativeCreator's exact published bytes instead of repeating new output.
    pub(crate) fn collection_effect<T>(&mut self,call:&StageCall,b:&mut Budget<'_>,effect:impl FnOnce(&mut Budget<'_>)->Result<T>)->Result<T>{
        self.validate_claim(call,b)?;
        self.write(b,|db,_,_,b|{live(db,&call.spec)?;let current=required_state(db,&call.spec.id)?;
            if current.status!="running"||current.claim.as_deref()!=Some(call.idempotence_key.as_str())||current.fence!=call.fence{return Err("E_CANCELLED: canonical collection effect lost its exact execution fence".into());}
            effect(b)})
    }
    pub(crate) fn collection_items(&self,id:&str,after:Option<u64>,limit:u32,b:&mut Budget<'_>)->Result<Value>{
        if limit==0||limit>self.policy.queue_scan{return Err("E_RESOURCE: bounded collection inspection page".into());}
        b.charge(limit as u64+1,0)?;let mut query=self.db.prepare("SELECT identity,ordinal FROM collection_entries WHERE run=?1 AND ordinal>?2 ORDER BY ordinal LIMIT ?3")?;
        let rows=query.query_map(params![id,after.map(i64::try_from).transpose()?.unwrap_or(-1),limit+1],|r|Ok((r.get::<_,String>(0)?,r.get::<_,u64>(1)?)))?.collect::<std::result::Result<Vec<_>,_>>()?;
        let complete=rows.len()<=limit as usize;let mut values=Vec::new();let mut last=None;let mut held=0u64;
        for(identity,ordinal)in rows.into_iter().take(limit as usize){let value=entry(&self.db,id,&identity,&self.policy,b)?;
            held=held.checked_add(crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?).filter(|held|*held<=b.limits.memory_bytes/4).ok_or("E_RESOURCE: bounded collection page memory")?;
            values.push(value);last=Some(ordinal);}
        Ok(json!({"entries":values,"after":last,"complete":complete}))
    }
    pub(crate) fn collection_counts(&self,id:&str,b:&mut Budget<'_>)->Result<Value>{
        let mut query=self.db.prepare("SELECT status,count FROM collection_counts WHERE run=?1 AND count>0")?;
        let rows=query.query_map([id],|r|Ok((r.get::<_,String>(0)?,r.get::<_,u64>(1)?)))?;let mut values=BTreeMap::new();
        for row in rows{b.charge(1,0)?;let(status,count)=row?;values.insert(status,count);}Ok(serde_json::to_value(values)?)
    }
    pub(crate) fn collection_census(&self,id:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        b.charge(1,0)?;
        let record:Option<String>=self.db.query_row("SELECT record FROM collection_sweep_census WHERE run=?1",[id],|r|r.get(0)).optional()?;
        record.as_deref().map(|record|read_record(&self.db,record,&self.policy,b)).transpose()
    }
    pub(crate) fn collection_bind_census(&mut self,id:&str,revision:&str,census:&Value,b:&mut Budget<'_>)->Result<Value>{
        hash(revision)?;
        self.write(b,|db,p,_,b|{
            let current=run(db,id,p,b)?;
            if current["enumerated"]!=true||census["body"]["run"]!=id||census["body"]["revision"]!=revision||
                census["body"]["frozenEntries"]!=current["entries"]||census["body"]["scope"]!=current["scope"]{
                return Err("E_INTEGRITY: current collection census must bind the exact enumerated scope".into());
            }
            let record=put_record(db,census,p,b)?;
            let previous:Option<(String,String)>=db.query_row("SELECT revision,record FROM collection_sweep_census WHERE run=?1",[id],|r|Ok((r.get(0)?,r.get(1)?))).optional()?;
            if previous.as_ref().is_some_and(|(pin,old)|pin==revision&&old==&record){return run(db,id,p,b);}
            if previous.is_none(){charge_row(db,1024,p,b)?;}
            db.execute("INSERT INTO collection_sweep_census(run,revision,record) VALUES(?1,?2,?3) ON CONFLICT(run) DO UPDATE SET revision=excluded.revision,record=excluded.record",params![id,revision,record])?;
            // This also invalidates old, pre-census sweeps for the same
            // revision. Historical signed audit records remain retained.
            db.execute("UPDATE collection_runs SET sweep_revision=?2,sweep_after=NULL,sweep_verified=0 WHERE id=?1",params![id,revision])?;
            run(db,id,p,b)
        })
    }
    pub(crate) fn collection_sweep_start(&mut self,id:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
        hash(revision)?;self.write(b,|db,p,_,b|{let current=run(db,id,p,b)?;if current["enumerated"]!=true{return Err("E_INCOMPLETE: canonical enumeration must finish before final association inspection".into());}
            if current["sweepRevision"]!=revision{db.execute("UPDATE collection_runs SET sweep_revision=?2,sweep_after=NULL,sweep_verified=0 WHERE id=?1",params![id,revision])?;}run(db,id,p,b)})
    }
    pub(crate) fn collection_sweep_item(&mut self,id:&str,revision:&str,ordinal:u64,verified:bool,observation:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.write(b,|db,p,_,b|{let current=run(db,id,p,b)?;let next=current["sweepAfter"].as_u64().map(|n|n+1).unwrap_or(0);
            if current["sweepRevision"]!=revision||next!=ordinal{return Err("E_STALE: exact collection sweep cursor changed".into());}
            let audit=put_record(db,observation,p,b)?;db.execute("UPDATE collection_entries SET swept_revision=?3,audit=?4 WHERE run=?1 AND ordinal=?2",params![id,ordinal,if verified{Some(revision)}else{None},audit])?;
            db.execute("UPDATE collection_runs SET sweep_after=?2,sweep_verified=sweep_verified+?3 WHERE id=?1",params![id,ordinal,if verified{1}else{0}])?;run(db,id,p,b)})
    }
    pub(crate) fn collection_swept(&self,id:&str,revision:&str,b:&mut Budget<'_>)->Result<u64>{b.charge(1,0)?;
        Ok(self.db.query_row("SELECT sweep_verified FROM collection_runs WHERE id=?1 AND sweep_revision=?2",params![id,revision],|r|r.get(0))?)}
}
