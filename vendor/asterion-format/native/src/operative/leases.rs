use super::{digest, NativeHandle};
use crate::Result;
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

#[derive(Clone,Debug,Serialize,Deserialize,PartialEq,Eq)]
#[serde(deny_unknown_fields)]
pub struct Selector { pub object:String, pub path:String }
fn within(path:&str,parent:&str)->bool {
    parent.is_empty() || path==parent || path.strip_prefix(parent).is_some_and(|r|r.starts_with('/'))
}
#[derive(Clone,Debug,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Lease {
    pub id:String,pub namespace:String,pub revision:String,pub caller:String,
    pub purpose:String,pub operations:BTreeSet<String>,pub selectors:Vec<Selector>,
    pub effects:BTreeSet<String>,pub not_before:u64,pub expires:u64,
    pub cost:u64,pub retention:BTreeSet<String>,pub delegate:bool,
    pub epoch:u64,pub parent:Option<String>,pub issuer:String,
}
impl Lease {
    pub fn check(&self,namespace:&str,revision:&str,operation:&str,now:u64)->Result<()> {
        if self.namespace!=namespace || self.revision!=revision { return Err("E_PERMISSION: unpinned lease".into()); }
        if now<self.not_before || now>=self.expires { return Err("E_PERMISSION: expired or inactive lease".into()); }
        if !self.operations.contains(operation) { return Err("E_PERMISSION: operation outside lease".into()); }
        Ok(())
    }
    pub fn select(&self,object:&str,path:&str)->Result<()> {
        if self.selectors.iter().any(|s|(s.object==object || s.object=="*")&&within(path,&s.path)) { Ok(()) }
        else { Err("E_PERMISSION: native selector outside lease".into()) }
    }
    pub fn attenuate(&self,mut child:Lease)->Result<Lease> {
        if !self.delegate || child.namespace!=self.namespace || child.revision!=self.revision ||
            child.not_before<self.not_before || child.expires>self.expires || child.expires<=child.not_before ||
            child.cost>self.cost || !child.operations.is_subset(&self.operations) ||
            !child.effects.is_subset(&self.effects) || !child.retention.is_subset(&self.retention) ||
            child.issuer!=self.caller {
            return Err("E_PERMISSION: lease escalation".into());
        }
        for s in &child.selectors { self.select(&s.object,&s.path)?; }
        child.parent=Some(self.id.clone());
        child.epoch=self.epoch;
        Ok(child)
    }
    pub fn body(&self)->Result<Value> { Ok(serde_json::to_value(self)?) }
    pub fn fingerprint(&self)->Result<String>{digest("lease",&self.body()?)}
}

struct Entry { lease:Lease,spent:u64,reserved:u64,revoked:bool,signature_digest:String }
#[derive(Clone,Debug)]
pub struct Reservation {pub token:u64,pub lease:Lease,pub maximum:u64}
struct Pending {lineage:Vec<String>,maximum:u64}
#[derive(Default)]
pub struct LeaseBook { entries:BTreeMap<String,Entry>,generation:u64,next_reservation:u64,pending:BTreeMap<u64,Pending> }
impl LeaseBook {
    pub fn resident_bytes(&self)->Result<u64>{
        fn add(total:&mut u64,bytes:usize)->Result<()>{*total=total.checked_add(bytes as u64).ok_or("E_LIMIT: retained lease allocation")?;Ok(())}
        let mut total=std::mem::size_of::<Self>()as u64;
        for(id,entry)in &self.entries{
            add(&mut total,1024+id.capacity()+entry.signature_digest.capacity())?;
            let lease=&entry.lease;
            for value in [&lease.id,&lease.namespace,&lease.revision,&lease.caller,&lease.purpose,&lease.issuer]{add(&mut total,value.capacity())?;}
            if let Some(parent)=&lease.parent{add(&mut total,parent.capacity())?;}
            add(&mut total,lease.selectors.capacity().checked_mul(std::mem::size_of::<Selector>()).ok_or("E_LIMIT: retained selectors")?)?;
            for selector in &lease.selectors{add(&mut total,selector.object.capacity())?;add(&mut total,selector.path.capacity())?;}
            for set in [&lease.operations,&lease.effects,&lease.retention]{for value in set{add(&mut total,128+value.capacity())?;}}
        }
        for pending in self.pending.values(){
            add(&mut total,256)?;add(&mut total,pending.lineage.capacity().checked_mul(std::mem::size_of::<String>()).ok_or("E_LIMIT: retained lease ancestry")?)?;
            for id in &pending.lineage{add(&mut total,id.capacity())?;}
        }Ok(total)
    }
    /// Signature verification is performed by the host trust authority against
    /// this exact canonical body. A signature is never accepted as self-trust.
    pub fn admit(&mut self,lease:Lease,proof:&Value,
                 verify:impl FnOnce(&Value,&Value)->Result<String>)->Result<()> {
        if lease.expires<=lease.not_before || lease.id.is_empty() || lease.caller.is_empty() ||
            lease.operations.is_empty() || lease.selectors.is_empty() {return Err("E_PERMISSION: invalid lease".into());}
        let signature_digest=verify(&lease.body()?,proof)?;
        if let Some(old)=self.entries.get(&lease.id) {
            if old.lease.fingerprint()?!=lease.fingerprint()? || old.signature_digest!=signature_digest {
                return Err("E_CONFLICT: lease identity reused".into());
            }
            return Ok(());
        }
        if let Some(parent)=&lease.parent {
            let entry=self.entries.get(parent).ok_or("E_PERMISSION: missing parent lease")?;
            if entry.revoked {return Err("E_PERMISSION: revoked parent".into());}
            if entry.lease.attenuate(lease.clone())?.fingerprint()?!=lease.fingerprint()?{
                return Err("E_PERMISSION: child lease does not preserve parent epoch".into());
            }
        }
        self.entries.insert(lease.id.clone(),Entry{lease,spent:0,reserved:0,revoked:false,signature_digest});Ok(())
    }
    fn lineage(&self,id:&str)->Result<Vec<String>> {
        let mut result=Vec::new();let mut at=Some(id.to_owned());let mut seen=BTreeSet::new();
        while let Some(id)=at {
            if !seen.insert(id.clone()) || seen.len()>128 {return Err("E_PERMISSION: lease cycle or depth".into());}
            let e=self.entries.get(&id).ok_or("E_PERMISSION: lease unavailable")?;
            if e.revoked {return Err("E_PERMISSION: lease revoked".into());}
            result.push(id);at=e.lease.parent.clone();
        }
        Ok(result)
    }
    pub fn authorize(&self,id:&str,caller:&str,operation:&str,now:u64)->Result<Lease>{
        let line=self.lineage(id)?;
        let current=&self.entries.get(id).ok_or("E_PERMISSION: lease unavailable")?.lease;
        if current.caller!=caller {return Err("E_PERMISSION: lease caller".into());}
        for key in &line {
            let e=&self.entries[key];e.lease.check(&current.namespace,&current.revision,operation,now)?;
        }
        Ok(current.clone())
    }
    /// Reserve against every ancestor before work begins. Sibling delegations
    /// share this accounting, so concurrent calls cannot each spend the same
    /// parent allowance. The caller settles actual observed work exactly once.
    pub fn reserve_cost(&mut self,id:&str,caller:&str,operation:&str,now:u64,cost:u64)->Result<Reservation>{
        let lease=self.authorize(id,caller,operation,now)?;let line=self.lineage(id)?;
        for key in &line{
            let entry=&self.entries[key];
            if entry.spent.checked_add(entry.reserved).and_then(|n|n.checked_add(cost)).is_none_or(|n|n>entry.lease.cost){
                return Err("E_RESOURCE_EXHAUSTED: lease cost or concurrent reservation".into());
            }
        }
        let token=self.next_reservation.checked_add(1).ok_or("E_LIMIT: lease reservation identity")?;
        for key in &line{self.entries.get_mut(key).ok_or("E_INTERNAL: lease disappeared")?.reserved+=cost;}
        self.next_reservation=token;self.pending.insert(token,Pending{lineage:line,maximum:cost});
        Ok(Reservation{token,lease,maximum:cost})
    }
    pub fn settle(&mut self,token:u64,actual:u64)->Result<()> {
        let pending=self.pending.get(&token).ok_or("E_CONFLICT: unknown or already settled lease reservation")?;
        if actual>pending.maximum{return Err("E_RESOURCE_EXHAUSTED: actual work exceeds lease reservation".into());}
        for key in &pending.lineage{
            let entry=self.entries.get(key).ok_or("E_INTERNAL: reserved lease disappeared")?;
            if entry.reserved<pending.maximum||entry.spent.checked_add(actual).is_none_or(|n|n>entry.lease.cost){return Err("E_INTERNAL: lease accounting invariant".into());}
        }
        let pending=self.pending.remove(&token).ok_or("E_INTERNAL: reservation disappeared")?;
        for key in &pending.lineage{let entry=self.entries.get_mut(key).ok_or("E_INTERNAL: reserved lease disappeared")?;entry.reserved-=pending.maximum;entry.spent+=actual;}
        Ok(())
    }
    /// Immediate, fully observed work. Long operations use reserve_cost/settle.
    pub fn reserve(&mut self,id:&str,caller:&str,operation:&str,now:u64,cost:u64)->Result<Lease>{
        let reservation=self.reserve_cost(id,caller,operation,now,cost)?;
        self.settle(reservation.token,cost)?;Ok(reservation.lease)
    }
    pub fn usage(&self,id:&str)->Result<Value>{
        let entry=self.entries.get(id).ok_or("E_PERMISSION: unknown lease")?;
        Ok(json!({"lease":id,"spent":entry.spent,"reserved":entry.reserved,"maximum":entry.lease.cost,
            "available":entry.lease.cost.saturating_sub(entry.spent.saturating_add(entry.reserved)),"revoked":entry.revoked}))
    }
    pub fn validate_handle(&self,h:&NativeHandle,caller:&str,now:u64)->Result<()> {
        let lease=self.authorize(&h.lease,caller,"query",now)?;
        if h.lease_epoch!=lease.epoch || h.generation!=self.generation || lease.caller!=caller {
            return Err("E_PERMISSION: stale handle generation".into());
        }
        lease.check(&h.namespace,&h.revision,"query",now)?;lease.select(&h.object,&h.selector)
    }
    pub fn promote(&self,id:&str,caller:&str,now:u64,retention:&str)->Result<Value> {
        let lease=self.authorize(id,caller,"invoke",now)?;
        if lease.caller!=caller || !lease.retention.contains(retention) {return Err("E_PERMISSION: output retention".into());}
        Ok(json!({"lease":id,"epoch":lease.epoch,"retention":retention,"source":lease.revision}))
    }
    pub fn revoke(&mut self,id:&str,issuer:&str)->Result<()> {
        let e=self.entries.get_mut(id).ok_or("E_PERMISSION: unknown lease")?;
        if e.lease.issuer!=issuer {return Err("E_PERMISSION: revocation authority".into());}
        if !e.revoked{e.revoked=true;self.invalidate_handles()?;}Ok(())
    }
    pub fn generation(&self)->u64{self.generation}
    /// Discard a completed private source window after its clip policy and
    /// reader have been withdrawn. Pending reservations forbid retirement;
    /// long corpus acquisition must not retain one lease record per old image.
    pub fn retire_private_source(&mut self,namespace:&str,revision:&str)->Result<()> {
        let ids=self.entries.iter().filter(|(_,entry)|entry.lease.namespace==namespace&&entry.lease.revision==revision).map(|(id,_)|id.clone()).collect::<BTreeSet<_>>();
        if self.pending.values().any(|pending|pending.lineage.iter().any(|id|ids.contains(id))){return Err("E_PENDING: original source has an active resource reservation".into());}
        self.entries.retain(|id,_|!ids.contains(id));Ok(())
    }
    pub fn invalidate_handles(&mut self)->Result<()> {
        self.generation=self.generation.checked_add(1).ok_or("E_LIMIT: handle generation")?;Ok(())
    }
}
