//! Disposable, scoped preparation projections. The signed acquisition Work
//! checkpoint admits exact slot digests; the sidecar is never source authority.
use super::*;
use sha2::{Digest as HashDigest,Sha256};
use std::io::{BufWriter,Read,Write};

const DEFAULT_SLOTS:usize=32;
const CACHE_SCHEMA:&str="asterion.scoped-preparation-cache/1";

/// Keep the existing raw SHA-256 slot digest while emitting one bounded
/// canonical projection. Never hold the encoded observation in a second Vec.
struct SlotWriter<W>{output:W,hash:Sha256,left:u64}
impl<W:Write> Write for SlotWriter<W>{
    fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
        let left=self.left.checked_sub(bytes.len()as u64)
            .ok_or_else(||std::io::Error::other("E_LIMIT: prepared cache slot exceeded measured extent"))?;
        self.output.write_all(bytes)?;
        self.hash.update(bytes);self.left=left;Ok(bytes.len())
    }
    fn flush(&mut self)->std::io::Result<()>{self.output.flush()}
}
fn write_slot<W:Write>(output:W,body:&Value,extent:u64,b:&mut Budget<'_>)->Result<String>{
    let mut writer=SlotWriter{output,hash:Sha256::new(),left:extent};
    operative::canonical_write_metered(body,&mut writer,&mut |work|b.charge(work,0))?;
    if writer.left!=0{return Err("E_INTEGRITY: prepared cache slot did not match its measured extent".into());}
    writer.flush()?;
    Ok(format!("{:x}",writer.hash.finalize()))
}

// The prepared fields and stripped receipts already have caller-owned
// reservations. Move them through the canonical tree without changing the
// cache schema or acquiring a second resident copy. Restore on both success
// and every coherent I/O, budget, cancellation or integrity error.
fn with_slot_projection<T>(key:&str,fields:&mut serde_json::Map<String,Value>,receipts:&mut Vec<Value>,
    run:impl FnOnce(&Value)->Result<T>)->Result<T>{
    let mut body=json!({"schema":CACHE_SCHEMA,"key":key});
    body["fields"]=Value::Object(std::mem::take(fields));
    body["preparation"]=Value::Array(std::mem::take(receipts));
    let outcome=run(&body);
    let Value::Object(restored_fields)=body["fields"].take() else{unreachable!()};
    let Value::Array(restored_receipts)=body["preparation"].take() else{unreachable!()};
    *fields=restored_fields;*receipts=restored_receipts;
    outcome
}

use super::super::learning_cycle::WorkFootprint;

fn slot_extent(path:&Path)->Result<Option<u64>>{
    match std::fs::symlink_metadata(path){
        Ok(meta) if !meta.file_type().is_file()=>Err("E_PERMISSION: private preparation slot must be a regular file".into()),
        Ok(meta)=>Ok(Some(meta.len())),
        Err(e) if e.kind()==std::io::ErrorKind::NotFound=>Ok(None),
        Err(e)=>Err(e.into()),
    }
}
fn account_discard(footprint:WorkFootprint,discarded:u64)->Result<WorkFootprint>{
    Ok(WorkFootprint{
        bytes:footprint.bytes.checked_sub(discarded).ok_or("E_INTEGRITY: discarded preparation bytes absent from work inventory")?,
        files:footprint.files.checked_sub(1).ok_or("E_INTEGRITY: discarded preparation slot absent from work inventory")?,
    })
}
fn account_stage(footprint:WorkFootprint,old:Option<u64>,length:u64,limit:u64)->Result<Option<WorkFootprint>>{
    // A replacement admits both received payloads at once. Only after a
    // successful atomic replace can the old accounted file be released.
    let Some(staged)=footprint.bytes.checked_add(length).filter(|n|*n<=limit)else{return Ok(None)};
    // The pending slot coexists with the old slot until atomic replace.
    let staged_files=footprint.files.checked_add(1).filter(|n|*n<=100_000)
        .ok_or("E_RESOURCE_EXHAUSTED: learning work directory entries")?;
    let files=if old.is_some(){footprint.files}else{staged_files};
    let old=old.unwrap_or(0);
    if old>footprint.bytes{return Err("E_INTEGRITY: replaced preparation bytes absent from work inventory".into());}
    Ok(Some(WorkFootprint{bytes:staged-old,files}))
}

pub(super) struct Cache<'a>{
    work:&'a Work,scope:String,slots:usize,limit:u64,capacity:u64,clock:u64,entries:serde_json::Map<String,Value>,
    // An exact completed predecessor grants no new source rights. Its
    // signed cache index can only avoid repeating a verified transformation
    // when the current source, operation, selection and live rights agree.
    parent:Option<Work>,parent_entries:BTreeMap<String,(String,Value)>,
    // Only during the sequential preparation loop under Work's exclusive
    // lock. Never signed, reused at reopen, or used to authorize source data.
    footprint:Option<WorkFootprint>,
}
impl<'a> Cache<'a>{
    pub(super) fn open(work:&'a Work,configuration:&Value,state:&Value,b:&mut Budget<'_>)->Result<Self>{
        // Capacity is a real aggregate disk grant, not an equal slice
        // assigned to every hash slot. A large prepared original may reuse
        // available space left by smaller or inactive observations.
        let maximum=configuration["maximumStateBytes"].as_u64().ok_or("E_RESOURCE: current acquisition journal extent")?;
        let configured=configuration.get("preparedObservationCache");
        let (slots,capacity)=if let Some(option)=configured{
            if option.get("projectionIdentity").is_some_and(|mode|mode!="standalone-image-export-content/1"){
                return Err("E_TYPE: exact prepared original projection identity policy".into());
            }
            let count=option["maximumEntries"].as_u64().filter(|n|*n>0&&*n<=8192&&n.saturating_mul(512)<=maximum/4)
                .ok_or("E_RESOURCE: actual prepared observation slot grant exceeds journal metadata")?;
            let capacity=option["maximumBytes"].as_u64().filter(|n|*n<=work.storage/4)
                .ok_or("E_RESOURCE: actual prepared observation cache exceeds its private journal share")?;
            (usize::try_from(count)?,capacity)
        }else{(DEFAULT_SLOTS,work.storage/8)};
        // An individual entry must coexist with its atomic replacement
        // and fit the measured live parse/verification workspace. The
        // previous per-slot division by 32 prevented useful large samples
        // from being retained even when nearly the entire cache was free.
        let limit=(capacity/2).min(b.limits.memory_bytes/8);
        let raw=&state["preparedObservationCache"];
        let entries=if raw.is_null(){serde_json::Map::new()}else{
            if raw["schema"]!=CACHE_SCHEMA{return Err("E_INTEGRITY: unknown signed prepared observation cache scope".into());}
            let entries=raw["slots"].as_object().filter(|rows|rows.len()<=slots).ok_or("E_INTEGRITY: bounded signed preparation slot table")?;
            for(name,row)in entries{
                b.branch()?;
                if name!=&slot(operative::field(row,"key")?,slots)?||row["bytes"].as_u64().is_none_or(|n|n==0)||
                    row["sha256"].as_str().is_none_or(|v|Digest::from_str(v).is_err()){
                    return Err("E_INTEGRITY: signed prepared observation slot identity".into());
                }
            }
            entries.clone()
        };
        let scope=operative::digest("native-preparation-work-scope",&json!({
            "job":state["id"],"scope":state["scope"],"baseline":state["baseline"],"requestDigest":state["requestDigest"]
        }))?;
        let clock=entries.values().filter_map(|row|row["lastUse"].as_u64()).max().unwrap_or(0);
        let mut parent_entries=BTreeMap::new();let mut parent=None;
        let inherited=&state["preparedObservationParent"];
        if !inherited.is_null()&&limit>=1024{
            if inherited["schema"]!="asterion.prepared-observation-parent/1"||inherited["job"]!=state["incrementalLineage"]["parentJob"]||
                inherited["requestDigest"]!=state["incrementalLineage"]["parentRequestDigest"]{
                return Err("E_INTEGRITY: exact inherited preparation index".into());
            }
            // A missing/disposed cache never prevents the original route.
            if let Ok(locked)=Work::open(configuration,operative::field(inherited,"job")?,false){
                let rows=inherited["slots"].as_object().ok_or("E_INTEGRITY: inherited preparation slots")?;
                for (slot,row) in rows{
                    b.branch()?;let portable=operative::field(row,"portableKey")?;
                    if Digest::from_str(portable).is_err()||Digest::from_str(operative::field(row,"key")?).is_err()||
                        Digest::from_str(operative::field(row,"sha256")?).is_err()||row["bytes"].as_u64().is_none_or(|n|n==0)||
                        slot.is_empty()||slot.len()>16||!slot.bytes().all(|n|n.is_ascii_digit()){
                        return Err("E_INTEGRITY: inherited preparation slot identity".into());
                    }
                    parent_entries.insert(portable.to_owned(),(slot.clone(),row.clone()));
                }
                parent=Some(locked);
            }
        }
        Ok(Self{work,scope,slots,limit,capacity,clock,entries,parent,parent_entries,footprint:None})
    }
    /// Numerical projection may have created or removed files after the
    /// ordinary preparation loop. A subsequent compact observation save
    /// must count actual current footprint, never the older preparation-only census.
    pub(super) fn invalidate_footprint(&mut self){self.footprint=None;}
    pub(super) fn index(self)->Value{if self.entries.is_empty(){Value::Null}else{json!({"schema":CACHE_SCHEMA,"slots":self.entries})}}
    pub(super) fn key(&self,source:&Value,b:&mut Budget<'_>)->Result<String>{
        let extent=crate::native_program::value_bytes(source,b.limits.memory_bytes,0)?;
        b.charge(extent.checked_mul(4).ok_or("E_LIMIT: exact preparation key work")?,0)?;
        operative::digest("native-scoped-preparation-input",&json!({"scope":self.scope,"source":source,
            "runtime":[env!("CARGO_PKG_VERSION"),std::env::consts::ARCH,std::env::consts::OS],
            "numericCompiler":option_env!("ASTERION_NUMERIC_RUST_BUILD"),"numericFlags":option_env!("ASTERION_NUMERIC_RUST_FLAGS")}))
    }
    pub(super) fn maximum_entry(&self)->u64{self.limit.saturating_mul(3)}
    pub(super) fn load(&mut self,key:&str,portable:Option<&str>,session:&NativeSession,b:&mut Budget<'_>)->Result<Option<(Value,memory::Reservation,bool)>>{
        let name=slot(key,self.slots)?;
        if let Some(row)=self.entries.get(&name).filter(|r|r["key"]==key){
            if let Some(result)=self.load_entry(&self.work.root,&name,key,row,session,b)?{
                self.clock=self.clock.checked_add(1).ok_or("E_LIMIT: preparation cache recency")?;
                self.entries.get_mut(&name).ok_or("E_INTEGRITY: current preparation slot")?["lastUse"]=json!(self.clock);
                return Ok(Some((result.0,result.1,false)));
            }
        }
        // A media-only projection can be useful even when current metadata
        // is not transferable (for example provider snapshot identities).
        if let Some(portable)=portable{
            let portable_slot=slot(portable,self.slots)?;
            if let Some(row)=self.entries.get(&portable_slot).filter(|r|r["key"]==portable){
                if let Some(result)=self.load_entry(&self.work.root,&portable_slot,portable,row,session,b)?{
                    self.clock=self.clock.checked_add(1).ok_or("E_LIMIT: media preparation cache recency")?;
                    self.entries.get_mut(&portable_slot).ok_or("E_INTEGRITY: current media preparation slot")?["lastUse"]=json!(self.clock);
                    return Ok(Some((result.0,result.1,true)));
                }
            }
        }
        let Some((parent,(slot,row)))=self.parent.as_ref().zip(portable.and_then(|key|self.parent_entries.get(key)))else{return Ok(None)};
        Ok(self.load_entry(&parent.root,slot,operative::field(row,"key")?,row,session,b)?.map(|(value,resident)|(value,resident,true)))
    }
    fn load_entry(&self,root:&Path,name:&str,key:&str,row:&Value,session:&NativeSession,b:&mut Budget<'_>)->Result<Option<(Value,memory::Reservation)>>{
        let size=row["bytes"].as_u64().ok_or("E_INTEGRITY: exact signed prepared observation extent")?;
        if size>self.limit||size>b.limits.read_bytes.saturating_sub(b.read_bytes){return Ok(None);}
        let path=root.join(format!("prepared-observation-{name}.json"));
        let metadata=match std::fs::symlink_metadata(&path){
            Ok(m)=>m,
            Err(e) if e.kind()==std::io::ErrorKind::NotFound=>return Ok(None),
            Err(e)=>return Err(e.into())
        };
        if !metadata.file_type().is_file(){return Err("E_PERMISSION: private preparation slot must be a regular file".into());}
        // Recovery can find a complete but uncommitted replacement under
        // the same slot name. Neither it nor corrupt bytes are admitted.
        if metadata.len()!=size{return Ok(None);}
        let working=size.checked_mul(2).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: preparation cache input workspace")?;
        let _raw=session.reserve_external(working)?;
        let mut file=std::fs::File::open(&path)?;
        let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(size)?)?;
        let mut block=[0u8;8192];let mut digest=Sha256::new();
        while (bytes.len()as u64)<size{
            let part=usize::try_from(size-bytes.len()as u64)?.min(block.len());
            b.charge(part as u64,part as u64)?;
            file.read_exact(&mut block[..part])?;
            digest.update(&block[..part]);bytes.extend_from_slice(&block[..part]);
        }
        if file.metadata()?.len()!=size||format!("{:x}",digest.finalize())!=row["sha256"].as_str().unwrap_or_default(){return Ok(None);}
        // The verified signed digest binds the encoded bytes. Measure
        // their exact JSON shape before decoding and carry the admitted
        // reservation with the returned value until its consumer releases it.
        let extent=operative::transactions::json_extent(&bytes,b)?;
        let mut resident=session.reserve_external(extent)?;
        let parsed:Value=serde_json::from_slice(&bytes)?;
        resident.shrink(crate::native_program::value_bytes(&parsed,b.limits.memory_bytes,0)?)?;
        if parsed["schema"]!=CACHE_SCHEMA||parsed["key"]!=key{return Err("E_INTEGRITY: committed preparation payload scope".into());}
        Ok(Some((parsed,resident)))
    }
    pub(super) fn save(&mut self,key:&str,portable:Option<&str>,fields:&mut serde_json::Map<String,Value>,receipts:&mut Vec<Value>,session:&NativeSession,b:&mut Budget<'_>)->Result<()>{
        if self.limit<1024{return Ok(());}
        let name=slot(key,self.slots)?;
        let mut size=1024u64;
        for key in fields.keys(){
            b.branch()?;
            size=size.checked_add(key.len()as u64).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: exact prepared cache field roster")?;
            if size>self.maximum_entry()||size>b.limits.memory_bytes/4{return Ok(());}
        }
        for value in fields.values().chain(receipts.iter()){
            b.branch()?;
            size=size.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)
                .ok_or("E_LIMIT: exact prepared cache value size")?;
            if size>self.maximum_entry()||size>b.limits.memory_bytes/4{return Ok(());}
        }
        let _body=session.reserve_external(1024)?;
        with_slot_projection(key,fields,receipts,|body|{
            let scratch=operative::canonical_scratch(body,&mut |work|b.charge(work,0))?;
            let working=scratch.checked_add(8192+1024).ok_or("E_LIMIT: exact preparation cache encoding workspace")?;
            if working>b.limits.memory_bytes.saturating_sub(size.saturating_mul(2)){return Ok(());}
            let _encoding=session.reserve_external(working)?;
            let length=operative::canonical_count_metered(body,&mut |work|b.charge(work,0))?;
            if length==0||length>self.limit||length>b.limits.output_bytes.saturating_sub(b.output_bytes){return Ok(());}
            let label=format!("prepared-observation-{name}");
            let path=self.work.root.join(format!("{label}.json"));
            let scratch=self.work.root.join(format!("{label}.pending"));
            // Take the census out before touching files. Any failed or
            // uncertain mutation invalidates it and forces a fresh census.
            let cached=self.footprint.take();
            let prior=slot_extent(&path)?;
            let discarded=slot_extent(&scratch)?;
            if discarded.is_some(){std::fs::remove_file(&scratch)?;}
            let mut footprint=match (cached,discarded){
                (Some(footprint),Some(bytes))=>account_discard(footprint,bytes)?,
                (Some(footprint),None)=>footprint,
                (None,_)=>self.work.storage_footprint(b)?,
            };
            // Retain original-derived observations under their exact signed
            // digest. Evict least recently used disposable slots until the
            // actual aggregate cache grant admits the new atomic write.
            // A crash after eviction causes only a cache miss, not lost
            // optimizer state or a change to any source authorization.
            let mut occupied=self.entries.values().try_fold(0u64,|sum,row|
                sum.checked_add(row["bytes"].as_u64().ok_or("E_INTEGRITY: cache slot extent")?).ok_or("E_LIMIT: preparation cache occupancy"))?;
            while occupied.checked_add(length).is_none_or(|n|n>self.capacity)||
                footprint.bytes.checked_add(length).is_none_or(|n|n>self.work.storage){
                b.branch()?;
                let victim=self.entries.iter().filter(|(slot,_)|*slot!=&name)
                    .min_by_key(|(_,row)|row["lastUse"].as_u64().unwrap_or(0)).map(|(slot,_)|slot.clone());
                let Some(victim)=victim else{self.footprint=Some(footprint);return Ok(())};
                let row=self.entries.remove(&victim).ok_or("E_INTEGRITY: preparation cache victim")?;
                occupied=occupied.checked_sub(row["bytes"].as_u64().ok_or("E_INTEGRITY: cache victim extent")?).ok_or("E_INTEGRITY: cache occupation")?;
                for suffix in ["json","pending"]{
                    let orphan=self.work.root.join(format!("prepared-observation-{victim}.{suffix}"));
                    if let Some(size)=slot_extent(&orphan)?{std::fs::remove_file(orphan)?;footprint=account_discard(footprint,size)?;}
                }
            }
            let Some(committed)=account_stage(footprint,prior,length,self.work.storage)?else{
                self.footprint=Some(footprint);return Ok(())
            };
            input_store::retain_output(b,length)?;
            let result=(||->Result<String>{
                let mut file=std::fs::OpenOptions::new().write(true).create_new(true).open(&scratch)?;
                let digest=write_slot(BufWriter::with_capacity(8192,&mut file),body,length,b)?;
                if file.metadata()?.len()!=length{return Err("E_INTEGRITY: staged preparation slot physical extent changed".into());}
                file.sync_all()?;drop(file);b.check()?;
                operative::durable::replace(&scratch,&path)?;
                Ok(digest)
            })();
            if result.is_err(){let _=std::fs::remove_file(&scratch);}
            let digest=result?;
            self.footprint=Some(committed);
            self.clock=self.clock.checked_add(1).ok_or("E_LIMIT: preparation cache recency")?;
            let mut slot=json!({"key":key,"bytes":length,"sha256":digest,"lastUse":self.clock});
            if let Some(portable)=portable{slot["portableKey"]=json!(portable);}
            self.entries.insert(name,slot);
            Ok(())
        })
    }
}
fn slot(key:&str,slots:usize)->Result<String>{
    let raw=Digest::from_str(key)?.0;
    let prefix=u32::from_be_bytes(raw[..4].try_into()?);
    Ok(format!("{:04}",usize::try_from(prefix)?%slots))
}

/// A reusable projection has exactly the same signed preparation producer,
/// callable selections, source bytes/native records and numeric runtime.
/// The caller still rechecks the current original and export-retention
/// capability; a prior lease or corpus ordinal is never a cache authority.
pub(super) fn portable_key(signature:&Value,b:&mut Budget<'_>)->Result<String>{
    let extent=crate::native_program::value_bytes(signature,b.limits.memory_bytes,0)?;
    b.charge(extent.checked_mul(4).ok_or("E_LIMIT: portable preparation signature")?,0)?;
    operative::digest("native-portable-preparation-input/1",&json!({"input":signature,
        "runtime":[env!("CARGO_PKG_VERSION"),std::env::consts::ARCH,std::env::consts::OS],
        "numericCompiler":option_env!("ASTERION_NUMERIC_RUST_BUILD"),"numericFlags":option_env!("ASTERION_NUMERIC_RUST_FLAGS")}))
}
/// Copy only the previous verified signed metadata; bytes stay within the
/// previous Work in their unchanged immutable snapshot. The current state
/// signs this roster during its ordinary inheritance checkpoint.
pub(super) fn parent_index(prior:&Value,maximum:u64,b:&mut Budget<'_>)->Result<Option<Value>>{
    let Some(rows)=prior["preparedObservationCache"]["slots"].as_object()else{return Ok(None)};
    let mut retained=serde_json::Map::new();let mut size=0u64;
    for (name,row)in rows{
        b.branch()?;if row["portableKey"].as_str().is_none_or(|id|Digest::from_str(id).is_err()){continue;}
        size=size.checked_add(crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: inherited prepared roster")?;
        if size>maximum||size>b.limits.memory_bytes/16||size>b.limits.output_bytes.saturating_sub(b.output_bytes)/8{break;}
        retained.insert(name.clone(),row.clone());
    }
    Ok((!retained.is_empty()).then(||json!({"schema":"asterion.prepared-observation-parent/1","job":prior["id"],
        "requestDigest":prior["requestDigest"],"slots":retained})))
}
pub(super) fn resource_pin(handle:&Value)->Value{
    json!({"namespace":handle["namespace"],"revision":handle["revision"],"object":handle["object"],"selector":handle["selector"]})
}
/// Only a prepared original, not an independently clipped provider, may
/// contribute to a projection that is reused without a new invocation.
pub(super) fn original_only(dependencies:&Value,handle:&Value)->bool{
    dependencies.as_array().is_some_and(|rows|rows.iter().all(|row|
        row["leaseOperation"]=="query"&&row["consistency"]=="historically_verified"&&
        ["namespace","revision","object"].into_iter().all(|key|handle[key].is_string()&&row[key]==handle[key])))
}
pub(super) fn transferable(value:&Value,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;
    if depth>b.limits.depth{return Ok(false);}
    if let Some(fields)=value.as_object(){
        for (key,next) in fields{
            if matches!(key.as_str(),"lease"|"lease_epoch"|"generation"|"uri"|"assetToken"|"path")||
                !transferable(next,b,depth+1)?{return Ok(false);}
        }
    }else if let Some(rows)=value.as_array(){for next in rows{if !transferable(next,b,depth+1)?{return Ok(false);}}}
    Ok(true)
}

#[cfg(test)]mod source_fixtures{
    use super::*;
    #[test]fn streamed_slot_preserves_legacy_bytes_digest_and_admitted_extent()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits::default(),&cancel);
        let value=json!({"schema":CACHE_SCHEMA,"key":"fixture","fields":{"locale":"a\u{301}","sample":[-0.0,1.0,2.0]}});
        let expected=operative::canonical(&value)?;
        let extent=expected.len()as u64;
        let mut actual=Vec::new();
        let digest=write_slot(&mut actual,&value,extent,&mut budget)?;
        assert_eq!(digest,format!("{:x}",Sha256::digest(&expected)));
        assert_eq!(actual,expected);
        assert!(write_slot(std::io::sink(),&value,extent-1,&mut budget).is_err());
        assert!(write_slot(std::io::sink(),&value,extent+1,&mut budget).is_err());
        Ok(())
    }
    #[test]fn slot_projection_reuses_exact_tree_and_restores_inputs_after_failure()->Result<()>{
        let mut fields=serde_json::Map::new();
        fields.insert("image".into(),json!([0.25,-0.5,1.0]));
        let mut receipts=vec![json!({"operation":"signed-original","sourceObservation":{"sha256":"original"}})];
        let field_ptr=fields["image"].as_array().unwrap().as_ptr();
        let receipt_ptr=receipts.as_ptr();
        let expected=operative::canonical(&json!({"schema":CACHE_SCHEMA,"key":"fixture","fields":&fields,"preparation":&receipts}))?;
        let observed=with_slot_projection("fixture",&mut fields,&mut receipts,|body|{
            assert_eq!(body["fields"]["image"].as_array().unwrap().as_ptr(),field_ptr);
            assert_eq!(body["preparation"].as_array().unwrap().as_ptr(),receipt_ptr);
            operative::canonical(body)
        })?;
        assert_eq!(observed,expected);
        let failure=with_slot_projection("fixture",&mut fields,&mut receipts,|_|->Result<()>{
            Err("fixture: staged write failed".into())
        });
        assert!(failure.is_err());
        assert_eq!(fields["image"].as_array().unwrap().as_ptr(),field_ptr);
        assert_eq!(receipts.as_ptr(),receipt_ptr);
        assert_eq!(receipts[0]["operation"],"signed-original");
        Ok(())
    }
    #[test]fn staged_preparation_footprint_uses_physical_bytes_and_atomic_coexistence()->Result<()>{
        let at_open=WorkFootprint{bytes:190,files:5};
        let after_abandoned=account_discard(at_open,20)?;
        assert_eq!((after_abandoned.bytes,after_abandoned.files),(170,4));
        // A 60-byte retained slot cannot be replaced with 40 bytes unless
        // both coexist under the live grant. The 60 bytes are released only after replace.
        assert!(account_stage(after_abandoned,Some(60),40,209)?.is_none());
        let installed=account_stage(after_abandoned,Some(60),40,210)?.ok_or("expected exact staging admission")?;
        assert_eq!((installed.bytes,installed.files),(150,4));
        let next=account_stage(installed,None,11,161)?.ok_or("expected fresh slot")?;
        assert_eq!((next.bytes,next.files),(161,5));
        assert!(account_stage(next,Some(162),1,164).is_err());
        assert!(account_discard(WorkFootprint{bytes:0,files:0},1).is_err());
        assert!(account_stage(WorkFootprint{bytes:0,files:100_000},None,1,1).is_err());
        assert!(account_stage(WorkFootprint{bytes:1,files:100_000},Some(1),1,2).is_err());
        Ok(())
    }
    #[test]fn renewable_authority_is_never_the_content_pin_or_a_second_source(){
        let handle=json!({"namespace":"owner","revision":"exact","object":"source","lease":"old"});
        let mut renewed=handle.clone();renewed["lease"]=json!("new");
        assert_eq!(resource_pin(&handle),resource_pin(&renewed));
        let deps=json!([{"namespace":"owner","revision":"exact","object":"source","leaseOperation":"query","consistency":"historically_verified"}]);
        assert!(original_only(&deps,&renewed));
        renewed["object"]=json!("different-source");
        assert_ne!(resource_pin(&handle),resource_pin(&renewed));
        assert!(!original_only(&deps,&renewed));
    }
}
