//! Physical storage of Nexus index envelopes only. The pages array is
//! reconstructed before checking the unchanged logical envelope and owner
//! signature. Roster blocks are immutable copy-on-write storage, not evidence.
use super::*;
use sha2::{Digest as HashDigest,Sha256};

const BODY_SCHEMA:&str="asterion.nexus-acquisition-index-state/1";
const STORE_SCHEMA:&str="asterion.nexus-index-envelope-storage/1";
const NODE_SCHEMA:&str="asterion.nexus-index-page-roster-block/1";
const NODE_DOMAIN:&str="native-nexus-index-roster-block";
const PAGE_BLOCK:usize=128;
const NODE_BYTES:u64=16<<10;

pub(in crate::native_session) struct Roster{work:String,head:Option<String>,count:usize,commitment:[u8;32]}
struct Node{first:usize,previous:Option<String>,pins:Vec<Value>}

fn pin(value:&Value)->Result<&str>{
    let value=value.as_str().ok_or("E_INTEGRITY: exact Nexus roster digest")?;
    if Digest::from_str(value)?.to_string()!=value{return Err("E_INTEGRITY: exact Nexus roster digest spelling".into());}
    Ok(value)
}
fn optional_pin(value:&Value)->Result<Option<&str>>{
    if value.is_null(){Ok(None)}else{Ok(Some(pin(value)?))}
}
fn batch_digest(pages:&[Value],b:&mut Budget<'_>)->Result<[u8;32]>{
    let mut hash=Sha256::new();hash.update(b"ASTERION/nexus-index-roster-prefix/1\0");
    hash.update(u64::try_from(pages.len())?.to_le_bytes());
    for page in pages{b.charge(4,0)?;hash.update(pin(page)?.as_bytes());}
    Ok(hash.finalize().into())
}

pub(super) fn work_id(work:&Work)->Option<&str>{
    let id=work.root.file_name()?.to_str()?;
    let suffix=id.strip_prefix("nexus-")?;
    (suffix.len()==64&&suffix.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f'))).then_some(id)
}
fn roster_count(work:&Work,body:&Value)->Result<usize>{
    if body["schema"]!=BODY_SCHEMA||body["id"].as_str()!=work_id(work){
        return Err("E_PERMISSION: compact frontier must belong to this exact Nexus index".into());
    }
    let count=body["count"].as_u64().ok_or("E_INTEGRITY: signed Nexus corpus extent")?;
    let size=body["pageSize"].as_u64().filter(|n|*n>0).ok_or("E_INTEGRITY: signed Nexus page extent")?;
    let next=body["nextOrdinal"].as_u64().filter(|n|*n<=count).ok_or("E_INTEGRITY: signed Nexus committed ordinal")?;
    if (next!=count&&next%size!=0)||(body["complete"]==true&&next!=count){
        return Err("E_INTEGRITY: exact signed Nexus page frontier".into());
    }
    Ok(usize::try_from(next.div_ceil(size))?)
}
fn node_path(work:&Work,pin:&str)->PathBuf{work.root.join(format!("index-roster-{pin}.json"))}
fn checkpoint_path(work:&Work,pin:&str)->PathBuf{work.root.join(format!("index-state-{pin}.json"))}
fn require_regular(path:&Path,cap:u64)->Result<()>{
    let metadata=std::fs::symlink_metadata(path)?;
    if !metadata.file_type().is_file(){return Err("E_PERMISSION: Nexus roster storage requires its regular immutable file".into());}
    if metadata.len()==0||metadata.len()>cap{return Err("E_RESOURCE_EXHAUSTED: exact Nexus roster storage extent".into());}
    Ok(())
}

fn read_node(work:&Work,head:&str,end:usize,b:&mut Budget<'_>)->Result<Node>{
    let path=node_path(work,head);require_regular(&path,NODE_BYTES)?;
    let mut value=operative::transactions::read_pinned_json_bounded(&path,NODE_BYTES,NODE_DOMAIN,head,b)?;
    if value.as_object().is_none_or(|fields|fields.len()!=4||fields.keys().any(|key|!matches!(key.as_str(),"schema"|"first"|"previous"|"pins")))||value["schema"]!=NODE_SCHEMA{
        return Err("E_INTEGRITY: exact Nexus roster block schema".into());
    }
    let first=usize::try_from(value["first"].as_u64().ok_or("E_INTEGRITY: Nexus roster block ordinal")?)?;
    let previous=optional_pin(&value["previous"])?.map(str::to_owned);
    let Value::Array(pins)=value["pins"].take()else{return Err("E_INTEGRITY: exact Nexus roster block page pins".into());};
    if pins.is_empty()||pins.len()>PAGE_BLOCK||first%PAGE_BLOCK!=0||first.checked_add(pins.len())!=Some(end)||
        previous.is_some()!=(first!=0){
        return Err("E_INTEGRITY: exact Nexus roster block coverage".into());
    }
    for value in &pins{b.charge(1,0)?;pin(value)?;}
    Ok(Node{first,previous,pins})
}
fn write_node(work:&Work,first:usize,pages:&[Value],previous:Option<&str>,growth:&mut WorkGrowth<'_>,b:&mut Budget<'_>)->Result<String>{
    if pages.is_empty()||pages.len()>PAGE_BLOCK||first%PAGE_BLOCK!=0||previous.is_some()!=(first!=0){
        return Err("E_INVARIANT: bounded Nexus roster block".into());
    }
    let root=json!({"schema":NODE_SCHEMA,"first":first,"previous":previous,"pins":pages});
    let extent=operative::canonical_count_metered(&root,&mut |work|b.charge(work,0))?;
    if extent==0||extent>NODE_BYTES{return Err("E_LIMIT: exact Nexus roster block size".into());}
    growth.admit_stage(extent,2)?;input_store::retain_output(b,extent)?;
    let mut staged=tempfile::NamedTempFile::new_in(&work.root)?;
    let digest={
        let mut writer=BufWriter::with_capacity(8192,staged.as_file_mut());
        let hash=operative::digest_write_metered(NODE_DOMAIN,&root,extent,&mut writer,&mut |work|b.charge(work,0))?;
        writer.flush()?;hash
    };
    let created=persist_work_envelope(staged,&node_path(work,&digest),extent,b)?;
    growth.installed_page(extent,created)?;
    Ok(digest)
}

fn extend_roster(work:&Work,pages:&[Value],previous:Option<&Roster>,growth:&mut WorkGrowth<'_>,b:&mut Budget<'_>)->Result<Option<String>>{
    let Some(prior)=previous else{
        let mut head=None;
        for (index,block) in pages.chunks(PAGE_BLOCK).enumerate(){
            let first=index.checked_mul(PAGE_BLOCK).ok_or("E_LIMIT: legacy Nexus roster block ordinal")?;
            head=Some(write_node(work,first,block,head.as_deref(),growth,b)?);
        }
        return Ok(head);
    };
    if work_id(work)!=Some(prior.work.as_str())||pages.len()<prior.count||pages.len().saturating_sub(prior.count)>1||
        batch_digest(&pages[..prior.count],b)?!=prior.commitment{
        return Err("E_CONFLICT: signed Nexus roster must preserve the exact historical prefix".into());
    }
    if pages.len()==prior.count{return Ok(prior.head.clone());}
    let first=prior.count/PAGE_BLOCK*PAGE_BLOCK;
    let previous=if first==prior.count{prior.head.clone()}else{
        let previous=prior.head.as_deref().ok_or("E_INTEGRITY: incomplete Nexus roster root")?;
        let node=b.with_memory_cap(512<<10,|b|read_node(work,previous,prior.count,b))?;
        if node.first!=first||node.pins.as_slice()!=&pages[first..prior.count]{
            return Err("E_INTEGRITY: compact Nexus tail differs from the reopened prefix".into());
        }
        node.previous
    };
    Ok(Some(write_node(work,first,&pages[first..],previous.as_deref(),growth,b)?))
}

fn stored_checkpoint(work:&Work,logical_pin:&str,b:&mut Budget<'_>)->Result<(Value,Option<String>,usize,u64)>{
    let physical_cap=work.maximum.checked_add(8192).ok_or("E_LIMIT: compact Nexus checkpoint extent")?;
    let path=checkpoint_path(work,logical_pin);require_regular(&path,physical_cap)?;
    let mut stored=operative::transactions::read_json_bounded(&path,physical_cap,b)?;
    if stored.as_object().is_none_or(|fields|fields.len()!=5||fields.keys().any(|key|!matches!(key.as_str(),"schema"|"logicalDigest"|"logicalBytes"|"rosterHead"|"envelope")))||stored["schema"]!=STORE_SCHEMA||stored["logicalDigest"]!=logical_pin{
        return Err("E_INTEGRITY: compact Nexus checkpoint locator".into());
    }
    let logical_extent=stored["logicalBytes"].as_u64().filter(|n|*n>0&&*n<=work.maximum)
        .ok_or("E_RESOURCE_EXHAUSTED: exact logical Nexus checkpoint size")?;
    let head=optional_pin(&stored["rosterHead"])?.map(str::to_owned);
    let envelope=stored["envelope"].take();drop(stored);
    if envelope.as_object().is_none_or(|fields|fields.len()!=2)||!envelope["proof"].is_object()||envelope["body"].get("pages")!=Some(&Value::Null){
        return Err("E_INTEGRITY: compact Nexus checkpoint body placeholder".into());
    }
    let count=roster_count(work,&envelope["body"])?;
    if head.is_some()!=(count!=0)||
        u64::try_from(count)?.checked_mul(66).is_none_or(|minimum|minimum>logical_extent){
        return Err("E_INTEGRITY: compact Nexus roster and signed logical extent".into());
    }
    Ok((envelope,head,count,logical_extent))
}
pub(super) fn read(work:&Work,logical_pin:&str,b:&mut Budget<'_>)->Result<(Value,Roster)>{
    let(mut envelope,head,count,logical_extent)=stored_checkpoint(work,logical_pin,b)?;
    let held=crate::native_program::value_bytes(&envelope,b.limits.memory_bytes,0)?;
    let roster_room=u64::try_from(count)?.checked_mul(160).ok_or("E_LIMIT: compact Nexus roster reconstruction")?;
    let workspace=b.limits.memory_bytes.checked_sub(held).and_then(|n|n.checked_sub(roster_room))
        .ok_or("E_RESOURCE_EXHAUSTED: compact Nexus logical checkpoint workspace")?;
    let mut pages=Vec::new();pages.try_reserve_exact(count)?;
    let mut end=count;let mut next=head.clone();
    while let Some(pin)=next{
        b.branch()?;
        let node=b.with_memory_cap(workspace,|b|read_node(work,&pin,end,b))?;
        next=node.previous;end=node.first;
        pages.extend(node.pins.into_iter().rev());
    }
    if end!=0||pages.len()!=count{return Err("E_INTEGRITY: complete compact Nexus roster ancestry".into());}
    pages.reverse();
    let commitment=batch_digest(&pages,b)?;
    envelope["body"]["pages"]=Value::Array(pages);
    let resident=crate::native_program::value_bytes(&envelope,b.limits.memory_bytes,0)?;
    let scratch=operative::canonical_scratch(&envelope,&mut |work|b.charge(work,0))?;
    if resident.checked_add(scratch).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: canonical restored Nexus checkpoint workspace".into());
    }
    let observed=operative::digest_write_metered("learning-cycle-envelope",&envelope,logical_extent,std::io::sink(),&mut |work|b.charge(work,0))?;
    if observed!=logical_pin{return Err("E_INTEGRITY: compact Nexus checkpoint cannot reconstruct its exact signed envelope".into());}
    Ok((envelope,Roster{work:work_id(work).ok_or("E_PERMISSION: compact Nexus work identity")?.to_owned(),head,count,commitment}))
}

/// Read-only consumers retain one immutable hash per block, not one JSON
/// allocation per original page. Historical writers keep their exact logical
/// array interface above and do not depend on this projection.
pub(in crate::native_session) struct Traversal{blocks:Vec<Digest>,count:usize}
impl Traversal{
    pub(in crate::native_session) fn memory(&self)->Result<u64>{
        u64::try_from(self.blocks.capacity())?.checked_mul(std::mem::size_of::<Digest>()as u64)
            .and_then(|n|n.checked_add(4096)).ok_or_else(||"E_LIMIT: compact Nexus traversal table".into())
    }
    fn node(&self,work:&Work,index:usize,b:&mut Budget<'_>)->Result<Node>{
        let digest=self.blocks.get(index).ok_or("E_INTEGRITY: compact Nexus block ordinal")?;
        let end=index.checked_add(1).and_then(|n|n.checked_mul(PAGE_BLOCK)).ok_or("E_LIMIT: compact Nexus block extent")?.min(self.count);
        b.branch()?;read_node(work,&digest.to_string(),end,b)
    }
    pub(in crate::native_session) fn page_pin(&self,work:&Work,ordinal:usize,b:&mut Budget<'_>)->Result<String>{
        if ordinal>=self.count{return Err("E_RANGE: exact compact Nexus page ordinal".into());}
        let node=self.node(work,ordinal/PAGE_BLOCK,b)?;
        let value=node.pins.get(ordinal.checked_sub(node.first).ok_or("E_INTEGRITY: compact Nexus page offset")?)
            .ok_or("E_INTEGRITY: compact Nexus page is absent")?;
        Ok(pin(value)?.to_owned())
    }
}

/// Encode only the small object skeleton with alternatives for the exact
/// top-level pages slot. A byte-for-byte suffix comparison proves the splice
/// point without scanning for a field name inside an unrelated JSON string.
struct SplitCanonical{encoded:Vec<u8>,at:usize}
impl SplitCanonical{
    fn suffix(&self)->&[u8]{&self.encoded[self.at+4..]}
    fn prefix(&self)->&[u8]{&self.encoded[..self.at]}
    fn extent(&self,array:u64)->Result<u64>{
        u64::try_from(self.encoded.len())?.checked_sub(4).and_then(|n|n.checked_add(array))
            .ok_or_else(||"E_LIMIT: streamed Nexus authority extent".into())
    }
    fn resident(&self)->Result<u64>{Ok(u64::try_from(self.encoded.capacity())?)}
}
fn canonical_without_roster(value:&mut Value,b:&mut Budget<'_>)->Result<SplitCanonical>{
    if value.get("pages")!=Some(&Value::Null){return Err("E_INTEGRITY: exact Nexus canonical roster splice".into());}
    let bytes=operative::canonical_count_metered(value,&mut |w|b.charge(w,0))?;
    let scratch=operative::canonical_scratch(value,&mut |w|b.charge(w,0))?;
    if bytes.checked_mul(2).and_then(|n|n.checked_add(scratch)).and_then(|n|n.checked_add(8192))
        .is_none_or(|n|n>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: bounded Nexus canonical skeletons".into());
    }
    let extent=usize::try_from(bytes)?;
    let mut encoded=Vec::new();encoded.try_reserve_exact(extent)?;
    operative::canonical_write_metered(value,&mut encoded,&mut |w|b.charge(w,0))?;
    value["pages"]=Value::Array(Vec::new());
    let mut other=Vec::new();
    let result=(||->Result<()>{
        other.try_reserve_exact(extent.checked_sub(2).ok_or("E_LIMIT: Nexus canonical roster skeleton")?)?;
        operative::canonical_write_metered(value,&mut other,&mut |w|b.charge(w,0))
    })();
    value["pages"]=Value::Null;result?;
    let at=encoded.iter().zip(&other).position(|(a,b)|a!=b).ok_or("E_INTEGRITY: canonical Nexus roster skeletons")?;
    if encoded.get(at..at+4)!=Some(&b"null"[..])||other.get(at..at+2)!=Some(&b"[]"[..])||
        encoded.get(at+4..)!=other.get(at+2..)||encoded.len()!=extent{
        return Err("E_INTEGRITY: canonical Nexus roster splice boundaries".into());
    }
    Ok(SplitCanonical{encoded,at})
}
fn walk_storage(work:&Work,mut head:Option<String>,count:usize,base:u64,b:&mut Budget<'_>)->Result<Traversal>{
    let number=count.div_ceil(PAGE_BLOCK);
    let extent=u64::try_from(number)?.checked_mul(std::mem::size_of::<Digest>()as u64)
        .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: compact Nexus traversal genesis")?;
    let available=b.limits.memory_bytes.checked_sub(base).and_then(|n|n.checked_sub(extent))
        .ok_or("E_RESOURCE_EXHAUSTED: compact Nexus traversal ancestry workspace")?;
    let mut blocks=Vec::new();blocks.try_reserve_exact(number)?;
    let mut end=count;
    while let Some(node)=head{
        if blocks.len()==number{return Err("E_INTEGRITY: excess compact Nexus traversal ancestry".into());}
        b.branch()?;
        let observed=b.with_memory_cap(available,|b|read_node(work,&node,end,b))?;
        blocks.push(Digest::from_str(&node)?);head=observed.previous;end=observed.first;
    }
    if end!=0||blocks.len()!=number{return Err("E_INTEGRITY: incomplete compact Nexus traversal ancestry".into());}
    blocks.reverse();Ok(Traversal{blocks,count})
}

pub(super) fn read_traversal(work:&Work,logical:&str,owner:&str,trust:&TrustedKeys,b:&mut Budget<'_>)
    ->Result<(Value,Traversal,String)>{
    let(mut envelope,head,count,logical_extent)=stored_checkpoint(work,logical,b)?;
    if envelope["body"]["owner"]!=owner{return Err("E_INTEGRITY: learning checkpoint owner changed".into());}
    let held=crate::native_program::value_bytes(&envelope,b.limits.memory_bytes,0)?;
    let traversal=walk_storage(work,head,count,held,b)?;
    let live=held.checked_add(traversal.memory()?).ok_or("E_LIMIT: compact Nexus traversal authority residency")?;
    let body_space=b.limits.memory_bytes.checked_sub(live).ok_or("E_RESOURCE_EXHAUSTED: compact Nexus traversal body workspace")?;
    let body=b.with_memory_cap(body_space,|b|canonical_without_roster(&mut envelope["body"],b))?;
    let live=live.checked_add(body.resident()?).ok_or("E_LIMIT: Nexus canonical body residency")?;
    let index_space=b.limits.memory_bytes.checked_sub(live).ok_or("E_RESOURCE_EXHAUSTED: compact Nexus public index workspace")?;
    let index=b.with_memory_cap(index_space,|b|{
        let state=&envelope["body"];
        if state.get("identity").is_none()||state["count"].as_u64().is_none()||state["pageSize"].as_u64().is_none()||
            !state["complete"].is_boolean(){
            return Err("E_INTEGRITY: signed Nexus index payload fields are incomplete".into());
        }
        let clone=crate::native_program::value_bytes(&state["identity"],b.limits.memory_bytes,0)?
            .checked_add(4096).ok_or("E_LIMIT: compact Nexus index projection residency")?;
        let scratch=b.limits.memory_bytes.checked_sub(clone).ok_or("E_RESOURCE_EXHAUSTED: compact Nexus index projection")?;
        let mut projection=json!({"schema":"asterion.nexus-acquisition-index/1","claimsCanonicalTruth":false,
            "identity":state["identity"],"count":state["count"],"pageSize":state["pageSize"],"complete":state["complete"],"pages":null});
        b.with_memory_cap(scratch,|b|canonical_without_roster(&mut projection,b))
    })?;
    let live=live.checked_add(index.resident()?).ok_or("E_LIMIT: compact Nexus projection residency")?;
    let available=b.limits.memory_bytes.checked_sub(live).ok_or("E_RESOURCE_EXHAUSTED: compact Nexus roster replay workspace")?;
    let proof=&envelope["proof"];
    let proof_size=operative::canonical_count_metered(proof,&mut |w|b.charge(w,0))?;
    let proof_scratch=operative::canonical_scratch(proof,&mut |w|b.charge(w,0))?;
    if proof_scratch.checked_add(8192).is_none_or(|n|n>available){return Err("E_RESOURCE_EXHAUSTED: compact Nexus signature projection".into());}
    let array=if count==0{2}else{u64::try_from(count)?.checked_mul(67).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: canonical Nexus page array")?};
    let body_size=body.extent(array)?;
    const BEGIN:&[u8]=b"{\"body\":";
    const PROOF:&[u8]=b",\"proof\":";
    let envelope_size=body_size.checked_add(proof_size).and_then(|n|n.checked_add((BEGIN.len()+PROOF.len()+1)as u64))
        .ok_or("E_LIMIT: streamed Nexus envelope extent")?;
    if envelope_size!=logical_extent{return Err("E_INTEGRITY: streamed Nexus logical extent changed".into());}
    let body_hash=operative::request_digest_prefix("learning-cycle-state",body_size);
    let envelope_hash=operative::request_digest_prefix("learning-cycle-envelope",envelope_size);
    let public_hash=operative::request_digest_prefix("native-nexus-corpus-index",index.extent(array)?);
    let mut hashes=[body_hash,envelope_hash,public_hash];
    fn feed(hash:&mut Sha256,bytes:&[u8],b:&mut Budget<'_>)->Result<()>{
        for block in bytes.chunks(8192){b.charge(u64::try_from(block.len())?,0)?;hash.update(block);}
        Ok(())
    }
    feed(&mut hashes[0],body.prefix(),b)?;hashes[1].update(BEGIN);
    feed(&mut hashes[1],body.prefix(),b)?;feed(&mut hashes[2],index.prefix(),b)?;
    for hash in &mut hashes{hash.update(b"[");}
    let mut printed=0usize;
    for block in 0..traversal.blocks.len(){
        let node=b.with_memory_cap(available,|b|traversal.node(work,block,b))?;
        if printed!=node.first{return Err("E_INTEGRITY: streamed Nexus roster sequence".into());}
        for item in &node.pins{
            b.charge(67*3,0)?;
            let digest=pin(item)?;
            for hash in &mut hashes{
                if printed!=0{hash.update(b",");}
                hash.update(b"\"");hash.update(digest.as_bytes());hash.update(b"\"");
            }
            printed+=1;
        }
    }
    if printed!=count{return Err("E_INTEGRITY: streamed Nexus roster count changed".into());}
    for hash in &mut hashes{hash.update(b"]");}
    feed(&mut hashes[0],body.suffix(),b)?;feed(&mut hashes[1],body.suffix(),b)?;feed(&mut hashes[2],index.suffix(),b)?;
    hashes[1].update(PROOF);
    struct HashSink<'a>(&'a mut Sha256);
    impl Write for HashSink<'_>{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{self.0.update(bytes);Ok(bytes.len())}
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    operative::canonical_write_metered(proof,HashSink(&mut hashes[1]),&mut |w|b.charge(w,0))?;
    hashes[1].update(b"}");
    let [body_hash,envelope_hash,index_hash]=hashes;
    if format!("{:x}",envelope_hash.finalize())!=logical{return Err("E_INTEGRITY: compact Nexus traversal cannot reconstruct exact signed envelope".into());}
    b.charge(6_400_000,0)?;
    verify_statement_with(trust,owner,proof,||Ok(format!("{:x}",body_hash.finalize())))?;
    Ok((envelope["body"].take(),traversal,format!("{:x}",index_hash.finalize())))
}

pub(super) fn publish(work:&Work,envelope:&mut Value,logical_extent:u64,sequence:u64,previous:Option<&Roster>,
    growth:Option<WorkGrowth<'_>>,b:&mut Budget<'_>)->Result<()>{
    let expected=roster_count(work,&envelope["body"])?;
    let pages=envelope["body"]["pages"].as_array().filter(|pages|pages.len()==expected)
        .ok_or("E_INTEGRITY: exact signed Nexus roster population")?;
    let mut growth=if let Some(current)=growth{current}else{work.observe_growth(b)?};
    // Validate all admitted page pins once; preserve the pre-existing body.
    batch_digest(pages,b)?;
    let logical=operative::digest_write_metered("learning-cycle-envelope",envelope,logical_extent,std::io::sink(),&mut |work|b.charge(work,0))?;
    let head=extend_roster(work,pages,previous,&mut growth,b)?;
    let mut stored=json!({"schema":STORE_SCHEMA,"logicalDigest":logical,"logicalBytes":logical_extent,"rosterHead":head});
    let pages=envelope["body"]["pages"].take();
    stored["envelope"]=envelope.take();
    let result=(||->Result<()>{
        let physical=operative::canonical_count_metered(&stored,&mut |work|b.charge(work,0))?;
        let cap=work.maximum.checked_add(8192).ok_or("E_LIMIT: compact Nexus checkpoint size")?;
        if physical==0||physical>cap{return Err("E_RESOURCE_EXHAUSTED: exact compact Nexus checkpoint bytes".into());}
        let pointer=operative::canonical(&json!({"state":logical}))?;
        let output=physical.checked_add(u64::try_from(pointer.len())?).ok_or("E_LIMIT: compact Nexus cursor staging")?;
        growth.admit_stage(output,3)?;
        input_store::retain_output(b,output)?;
        let mut staged=tempfile::NamedTempFile::new_in(&work.root)?;
        {
            let mut writer=BufWriter::with_capacity(8192,staged.as_file_mut());
            // The physical locator has no authority of its own. Its expanded
            // historic body and signature must match the logical name exactly.
            operative::canonical_write_metered(&stored,&mut writer,&mut |work|b.charge(work,0))?;
            writer.flush()?;
        }
        if staged.as_file().metadata()?.len()!=physical{return Err("E_INTEGRITY: exact compact Nexus checkpoint output extent".into());}
        persist_work_envelope(staged,&checkpoint_path(work,&logical),physical,b)?;
        b.check()?;
        let temporary=work.root.join(format!("pointer-{sequence}-{logical}.pending"));
        operative::durable::create_immutable(&temporary,&pointer)?;
        operative::durable::replace(&temporary,&work.root.join("CURRENT"))?;
        Ok(())
    })();
    *envelope=stored["envelope"].take();envelope["body"]["pages"]=pages;
    result
}
