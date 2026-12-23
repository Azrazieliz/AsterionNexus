//! Disposable live projection rows in the existing bounded native Task
//! Journal. These methods are host-only and require the actual running claim.
use super::*;

impl TaskReadBinding{
    fn live_projection_pin(&self,db:&Connection,scope:&Value,b:&mut Budget<'_>)->Result<()>{
        b.charge(8,0)?;
        let current=required_state(db,&self.task)?;
        if current.status!="running"||current.fence!=self.fence||current.claim.as_deref()!=Some(self.claim.as_str())||
            current.checkpoint!=self.checkpoint{
            return Err("E_CANCELLED: current projection task claim was withdrawn".into());
        }
        let namespace=super::super::field(scope,"namespace")?;
        let revision=super::super::field(scope,"revision")?;
        let manifest=super::super::field(scope,"manifestChunk")?;
        let pinned:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM pins WHERE task=?1 AND namespace=?2 AND revision=?3 AND manifest=?4)",
            params![self.task,namespace,revision,manifest],|r|r.get(0))?;
        let withdrawn:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM source_revocations WHERE namespace=?1 AND revision=?2)",
            params![namespace,revision],|r|r.get(0))?;
        if !pinned||withdrawn{return Err("E_PERMISSION: current projection source is not an active captured task pin".into());}
        Ok(())
    }

    pub(crate) fn retained_live_projection(&self,scope:&Value,input:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        hash(input)?;
        let key=digest("native-live-affine-task-projection/v1",&json!({"scope":scope,"input":input}))?;
        let journal=Journal::open(&self.root,self.policy.clone(),false,b)?;
        self.live_projection_pin(&journal.db,scope,b)?;
        let row:Option<(String,String,String)>=journal.db.query_row("SELECT owner_file,target,record FROM live_projection_calls WHERE key=?1 AND NOT EXISTS(SELECT 1 FROM live_projection_conflicts WHERE key=?1)",
            [&key],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?))).optional()?;
        let Some((owner_file,target,record))=row else{return Ok(None);};
        let historical:Option<String>=journal.db.query_row("SELECT record FROM live_projection_observations WHERE key=?1",
            [&key],|r|r.get(0)).optional()?;
        let mut actual=read_record(&journal.db,&record,&journal.policy,b)?;
        if historical.as_deref()!=Some(record.as_str())||owner_file!=super::super::field(scope,"ownerFileKey")?||
            target!=super::super::field(scope,"target")?||actual["scope"]!=*scope||actual["input"]!=input||
            actual["result"]["state"]!="solved"||actual["resultDigest"]!=digest("native-live-affine-task-result/v1",&actual["result"])?{
            return Err("E_INTEGRITY: retained exact live projector execution evidence".into());
        }
        self.live_projection_pin(&journal.db,scope,b)?;
        Ok(Some(actual["result"].take()))
    }

    pub(crate) fn retain_live_projection(&self,scope:&Value,input:&str,result:&Value,b:&mut Budget<'_>)->Result<()>{
        hash(input)?;
        let target=super::super::field(scope,"target")?;hash(target)?;
        let owner_file=super::super::field(scope,"ownerFileKey")?;hash(owner_file)?;
        if result["state"]!="solved"{return Err("E_EVIDENCE: successful affine result required".into());}
        let key=digest("native-live-affine-task-projection/v1",&json!({"scope":scope,"input":input}))?;
        let value=json!({"scope":scope,"input":input,"result":result,
            "resultDigest":digest("native-live-affine-task-result/v1",result)?,"source":"actual authorized settled native projection"});
        let mut journal=Journal::open(&self.root,self.policy.clone(),true,b)?;
        journal.write(b,|db,policy,_,b|{
            self.live_projection_pin(db,scope,b)?;
            let record=put_record(db,&value,policy,b)?;
            let prior:Option<String>=db.query_row("SELECT record FROM live_projection_observations WHERE key=?1",[&key],|r|r.get(0)).optional()?;
            if let Some(prior)=prior{
                if prior!=record{
                    db.execute("INSERT OR IGNORE INTO live_projection_conflicts(key,original,record) VALUES(?1,?2,?3)",params![key,prior,record])?;
                    db.execute("DELETE FROM live_projection_calls WHERE key=?1",[&key])?;
                    return Ok(());
                }
            }else{
                db.execute("INSERT INTO live_projection_observations(key,record) VALUES(?1,?2)",params![key,record])?;
            }
            db.execute("INSERT OR IGNORE INTO live_projection_calls(key,owner_file,target,record) SELECT ?1,?2,?3,?4 WHERE NOT EXISTS(SELECT 1 FROM live_projection_conflicts WHERE key=?1)",
                params![key,owner_file,target,record])?;
            Ok(())
        })
    }
}
