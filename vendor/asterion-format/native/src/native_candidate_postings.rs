//! Lossless disposable candidate postings over independently verified K07
//! attributes. Cache contents never supply a canonical fact or a proof.
use super::*;
use serde::{de::DeserializeOwned,Deserialize,Serialize};
use sha2::{Digest as HashDigest,Sha256};
use std::io::Write;
#[path="native_candidate_ranges.rs"] mod ranges;

#[derive(Clone,Debug,Serialize,Deserialize,PartialEq)]
struct Posting{
    values:BTreeMap<String,Vec<u64>>,
    unknown:Vec<u64>,
    not_exact:Vec<u64>,
    intervals:Vec<ranges::Interval>,
}
// Canonical positive/interval postings and uncertainty postings are two
// physical accelerators of the same signed roster. Neither is sufficient
// alone to exclude a candidate; a missing half takes the exact cold path.
#[derive(Serialize,Deserialize)]
struct KnownPosting{values:BTreeMap<String,Vec<u64>>,intervals:Vec<ranges::Interval>,index:ranges::Index}
#[derive(Serialize,Deserialize)]
struct UncertainPosting{unknown:Vec<u64>,not_exact:Vec<u64>}

fn set(words:&mut [u64],i:usize){words[i/64]|=1u64<<(i%64);}
fn has(words:&[u64],i:usize)->bool{words[i/64]&(1u64<<(i%64))!=0}
fn union(left:&mut [u64],right:&[u64],b:&mut Budget<'_>)->Result<()>{
    if left.len()!=right.len(){return Err("E_INTEGRITY: posting word extent".into());}
    b.charge(left.len()as u64,0)?;
    for (a,c) in left.iter_mut().zip(right){*a|=*c;}Ok(())
}
fn hex_id(id:&str)->bool{id.len()==64&&id.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))}
fn hash(bytes:&[u8])->String{format!("{:x}",Sha256::digest(bytes))}
fn add_bytes(held:&mut u64,n:u64,cap:u64)->Result<()>{
    *held=held.checked_add(n).filter(|v|*v<=cap).ok_or("E_RESOURCE_EXHAUSTED: exact candidate posting working set")?;Ok(())
}

const POSTINGS:&str="postings-";
const EMBEDDINGS:&str="embeddings-";
const RECOGNITION:&str="recognition-";
const PURPOSE:&str="purpose-";

/// The host may grant a private disposable directory. An in-process digest
/// attestation is installed only after exact derivation. A process restart,
/// missing file, or changed bytes is a miss, never an exclusion.
type Attestations=Arc<Mutex<BTreeMap<String,String>>>;
fn process_attestations(root:&Path)->Result<Attestations>{
    static ROOTS:std::sync::OnceLock<Mutex<BTreeMap<PathBuf,Attestations>>>=std::sync::OnceLock::new();
    let mut roots=ROOTS.get_or_init(||Mutex::new(BTreeMap::new())).lock().map_err(|_|"E_INTERNAL: projection cache roots")?;
    Ok(roots.entry(root.to_owned()).or_default().clone())
}
pub(super) struct ProjectionCache{
    root:PathBuf,maximum:u64,attested:Attestations,
}
impl ProjectionCache{
    pub(super) fn new(q:&Value)->Result<Self>{
        if q.as_object().is_none_or(|o|o.len()!=2||o.keys().any(|k|!matches!(k.as_str(),"directory"|"maximumBytes"))){
            return Err("E_TYPE: exact disposable projection cache grant".into());}
        let root=PathBuf::from(operative::field(q,"directory")?);
        if !root.is_absolute()||root.file_name().and_then(|v|v.to_str())!=Some("asterion-disposable-projections")||
            !std::fs::symlink_metadata(&root)?.file_type().is_dir()||root.canonicalize()?!=root{
            return Err("E_PERMISSION: dedicated canonical host projection cache directory".into());}
        let maximum=q["maximumBytes"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: projection cache storage grant")?;
        let attested=process_attestations(&root)?;
        Ok(Self{root,maximum,attested})
    }
    pub(super) fn resident_bytes(&self)->Result<u64>{
        let count=self.attested.lock().map_err(|_|"E_INTERNAL: projection cache attestations")?.len()as u64;
        Ok(count.checked_mul(512).and_then(|v|v.checked_add(self.root.as_os_str().len()as u64+1024)).ok_or("E_LIMIT: projection cache metadata")?)
    }
    fn lock(&self)->Result<std::fs::File>{
        let path=self.root.join("LOCK");
        match std::fs::symlink_metadata(&path){
            Ok(m) if m.file_type().is_file()=>{},
            Ok(_)=>return Err("E_PERMISSION: projection lock type".into()),
            Err(e) if e.kind()==std::io::ErrorKind::NotFound=>{},
            Err(e)=>return Err(e.into()),
        }
        let lock=std::fs::OpenOptions::new().read(true).write(true).create(true).truncate(false).open(path)?;
        fs2::FileExt::try_lock_exclusive(&lock).map_err(|_|"E_PENDING: disposable projection cache in use")?;Ok(lock)
    }
    fn files(&self,b:&mut Budget<'_>,class:Option<&str>,remove:bool)->Result<(u64,u64)>{
        let(mut bytes,mut files)=(0u64,0u64);
        let mut planned=Vec::new();
        let mut resident=0u64;
        for entry in std::fs::read_dir(&self.root)?{
            b.charge(1,0)?;let entry=entry?;let name=entry.file_name();
            let name=name.to_str().ok_or("E_TYPE: disposable projection name")?;
            if !entry.file_type()?.is_file(){return Err("E_PERMISSION: unexpected projection cache object".into());}
            if name=="LOCK"{continue;}
            let kind=[POSTINGS,EMBEDDINGS,RECOGNITION,PURPOSE].into_iter().find(|prefix|
                name.strip_prefix(*prefix).and_then(|s|s.strip_suffix(".json")).is_some_and(hex_id))
                .ok_or("E_PERMISSION: unknown object in disposable projection directory")?;
            if class.is_some_and(|wanted|wanted!=kind){continue;}
            bytes=bytes.checked_add(entry.metadata()?.len()).ok_or("E_LIMIT: disposable projection storage")?;
            files=files.checked_add(1).ok_or("E_LIMIT: disposable projection count")?;
            if remove{
                // Admit the complete exact deletion roster and charge all work
                // before changing any cache object under the private host lock.
                add_bytes(&mut resident,self.root.as_os_str().len() as u64+name.len() as u64+128,b.limits.memory_bytes/16)?;
                planned.try_reserve(1)?;
                planned.push(entry.path());
            }
        }
        if remove{
            b.charge(files,0)?;
            b.check()?;
            // A physical I/O error can still interrupt disposal. It never
            // produces a complete-deletion receipt; ordinary lookup tolerates
            // missing rows and a later independent inventory can be retried.
            for path in planned{std::fs::remove_file(path)?;}
        }
        Ok((bytes,files))
    }
    pub(super) fn state(&self,remove:bool,b:&mut Budget<'_>)->Result<Value>{
        let _lock=self.lock()?;let (bytes,files)=self.files(b,Some(POSTINGS),remove)?;
        if remove{self.clear_class(POSTINGS)?;}
        Ok(json!({"bitmapFiles":if remove{0}else{files},"bitmapBytes":if remove{0}else{bytes},
            "deletedBitmapFiles":if remove{files}else{0},"deletedBitmapBytes":if remove{bytes}else{0},
            "derivedOnly":true,"canonicalBytesDeleted":0}))
    }
    // Current-process attestations survive individual Core image sessions.
    // They never survive process restart or grant a canonical fact.
    fn known_page(&self,pin:&str)->Result<bool>{
        Ok(self.attested.lock().map_err(|_|"E_INTERNAL: projection cache attestations")?.contains_key(&format!("page-{pin}")))
    }
    fn remember(&self,label:String,digest:String,b:&mut Budget<'_>)->Result<()>{
        let mut attested=self.attested.lock().map_err(|_|"E_INTERNAL: projection cache attestations")?;
        let capacity=self.maximum.min(b.limits.memory_bytes/32)/512;
        if capacity==0{return Ok(())}
        while !attested.contains_key(&label)&&attested.len()as u64>=capacity{
            b.charge(1,0)?;
            let Some(old)=attested.keys().next().cloned()else{break};attested.remove(&old);
        }
        attested.insert(label,digest);Ok(())
    }
    fn clear_class(&self,class:&str)->Result<()>{
        self.attested.lock().map_err(|_|"E_INTERNAL: projection cache attestations")?.retain(|key,_|!key.starts_with(class)&&!(class==POSTINGS&&key.starts_with("page-")));Ok(())
    }
    pub(super) fn embedding_state(&self,remove:bool,b:&mut Budget<'_>)->Result<Value>{
        let _lock=self.lock()?;let (bytes,files)=self.files(b,Some(EMBEDDINGS),remove)?;
        if remove{self.clear_class(EMBEDDINGS)?;}
        Ok(json!({"embeddingFiles":if remove{0}else{files},"embeddingBytes":if remove{0}else{bytes},
            "deletedEmbeddingFiles":if remove{files}else{0},"deletedEmbeddingBytes":if remove{bytes}else{0},
            "derivedOnly":true,"canonicalBytesDeleted":0}))
    }
    pub(super) fn recognition_lookup(&self,key:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        self.lookup(RECOGNITION,key,b.limits.memory_bytes,b)
    }
    pub(super) fn recognition_retain(&self,key:&str,result:&Value,b:&mut Budget<'_>)->Result<()>{
        self.retain(RECOGNITION,key,result,b.limits.memory_bytes,b)
    }
    pub(super) fn purpose_lookup(&self,key:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        self.lookup(PURPOSE,key,b.limits.memory_bytes,b)
    }
    pub(super) fn purpose_retain(&self,key:&str,result:&Value,b:&mut Budget<'_>)->Result<()>{
        self.retain(PURPOSE,key,result,b.limits.memory_bytes,b)
    }
    fn path(&self,class:&str,key:&str)->Result<PathBuf>{
        if !hex_id(key){return Err("E_TYPE: projection key".into());}Ok(self.root.join(format!("{class}{key}.json")))
    }
    fn lookup<T:DeserializeOwned>(&self,class:&str,key:&str,cap:u64,b:&mut Budget<'_>)->Result<Option<T>>{
        let attestation=format!("{class}{key}");
        let expected=match self.attested.lock().map_err(|_|"E_INTERNAL: projection cache attestations")?.get(&attestation).cloned(){Some(v)=>v,None=>return Ok(None)};
        let _lock=match self.lock(){Ok(v)=>v,Err(_)=>return Ok(None)};
        let path=self.path(class,key)?;
        let metadata=match std::fs::symlink_metadata(&path){Ok(v)=>v,Err(_)=>return Ok(None)};
        if !metadata.file_type().is_file()||metadata.len()>cap/16||metadata.len()>self.maximum||
            metadata.len()>b.limits.read_bytes.saturating_sub(b.read_bytes){return Ok(None);}
        let file=match std::fs::File::open(&path){Ok(v)=>v,Err(_)=>return Ok(None)};
        let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(metadata.len())?)?;
        b.charge(metadata.len().div_ceil(16)+1,metadata.len())?;
        if file.take(metadata.len().saturating_add(1)).read_to_end(&mut bytes).is_err()||bytes.len()as u64!=metadata.len()||hash(&bytes)!=expected{return Ok(None);}
        Ok(serde_json::from_slice(&bytes).ok())
    }
    fn retain<T:Serialize>(&self,class:&str,key:&str,posting:&T,cap:u64,b:&mut Budget<'_>)->Result<()>{
        let _lock=match self.lock(){Ok(v)=>v,Err(_)=>return Ok(())};
        let (mut used,_)=match self.files(b,None,false){Ok(v)=>v,Err(_)=>{b.check()?;return Ok(())}};
        let value=serde_json::to_value(posting)?;
        let size=match crate::native_program::value_bytes(&value,cap,0){Ok(v)=>v,Err(_)=>return Ok(())};
        if size>cap/2{return Ok(());}
        drop(value);
        let bytes=serde_json::to_vec(posting)?;let size=bytes.len()as u64;
        if size>self.maximum||size>b.limits.output_bytes.saturating_sub(b.output_bytes){return Ok(());}
        let path=self.path(class,key)?;
        if path.exists(){
            let meta=std::fs::symlink_metadata(&path)?;
            if !meta.file_type().is_file(){return Ok(());}
            used=used.checked_sub(meta.len()).ok_or("E_INTEGRITY: projection occupied extent")?;
        }
        if used.checked_add(size).is_none_or(|v|v>self.maximum){
            // A living K07 should not exhaust a disposable cache forever
            // as its revisions evolve. Retire only old derived artifacts;
            // current canonical records and any learned model remain intact.
            let mut candidates=Vec::new();let mut held=0u64;
            for entry in std::fs::read_dir(&self.root)?{
                b.charge(1,0)?;let entry=entry?;let candidate=entry.path();
                if candidate==path{continue;}
                let name=entry.file_name();let Some(name)=name.to_str()else{continue};
                let Some(kind)=[POSTINGS,EMBEDDINGS,RECOGNITION,PURPOSE].into_iter().find(|prefix|
                    name.strip_prefix(*prefix).and_then(|s|s.strip_suffix(".json")).is_some_and(hex_id))else{continue;};
                // Per-original computations use only spare cache space.
                // They must never displace the living index/roster postings.
                if (class==RECOGNITION||class==PURPOSE)&&kind!=class{continue;}
                let meta=entry.metadata()?;
                if !meta.file_type().is_file(){return Ok(())}
                if add_bytes(&mut held,name.len()as u64+candidate.as_os_str().len()as u64+192,cap/4).is_err(){return Ok(())}
                candidates.push((kind!=RECOGNITION,meta.modified().unwrap_or(std::time::UNIX_EPOCH),candidate,meta.len(),name.trim_end_matches(".json").to_owned()));
            }
            candidates.sort_by(|a,z|a.0.cmp(&z.0).then_with(||a.1.cmp(&z.1)).then_with(||a.2.cmp(&z.2)));
            for (_,_,candidate,length,label) in candidates{
                if used.checked_add(size).is_some_and(|v|v<=self.maximum){break;}
                b.check()?;
                if std::fs::remove_file(candidate).is_err(){return Ok(())}
                used=used.checked_sub(length).ok_or("E_INTEGRITY: evicted projection extent")?;
                self.attested.lock().map_err(|_|"E_INTERNAL: projection cache attestations")?.remove(&label);
            }
            if used.checked_add(size).is_none_or(|v|v>self.maximum){return Ok(())}
        }
        if path.exists(){std::fs::remove_file(&path)?;}
        b.charge(size.div_ceil(16)+1,0)?;
        let mut file=match std::fs::OpenOptions::new().create_new(true).write(true).open(&path){Ok(v)=>v,Err(_)=>return Ok(())};
        b.output_bytes=b.output_bytes.checked_add(size).ok_or("E_LIMIT: projection write accounting")?;
        if file.write_all(&bytes).and_then(|_|file.sync_all()).is_err(){drop(file);let _=std::fs::remove_file(&path);return Ok(());}
        self.remember(format!("{class}{key}"),hash(&bytes),b)?;
        Ok(())
    }
}

const SIGNATURE_WIDTH:usize=64;
const SIGNATURE_TERMS:usize=512;
const SIGNATURE_PAGE:usize=128;

fn add_signature_terms<'a>(target:&mut BTreeSet<(&'a str,&'a str)>,family:&'a str,record:&'a Value,b:&mut Budget<'_>)->Result<bool> {
    if family.is_empty()||family.len()>256{return Ok(false);}
    let Some(terms)=record["values"].as_array()else{return Ok(true);};
    for term in terms{
        b.branch()?;let Some(term)=term.as_str().filter(|v|!v.is_empty()&&v.len()<=256)else{continue;};
        target.insert((family,term));
        if target.len()>SIGNATURE_TERMS{return Ok(false);}
    }Ok(true)
}
fn feature_signature(terms:&BTreeSet<(&str,&str)>,b:&mut Budget<'_>)->Result<Vec<i16>> {
    let mut vector=vec![0i16;SIGNATURE_WIDTH];
    for (family,term) in terms{
        let size=u64::try_from(family.len()+term.len())?;b.charge(size.div_ceil(16)+1,0)?;
        let mut h=Sha256::new();h.update(b"asterion.e08-search-feature/1");
        h.update((family.len() as u16).to_be_bytes());h.update(family.as_bytes());h.update(term.as_bytes());
        let h=h.finalize();let index=usize::from(h[0])%SIGNATURE_WIDTH;
        vector[index]+=if h[1]&1==0{1}else{-1};
    }Ok(vector)
}

/// Fixed signed feature-hash projection of the acknowledged K07 candidate
/// page; this is a search embedding, not a bitset or candidate likelihood.
/// Missing/corrupt cache bytes recompute the identical complete work order.
pub(super) fn embedding_order(cache:Option<&ProjectionCache>,scope:&Value,comparison:&Value,subject:&Value,b:&mut Budget<'_>)->Result<Value>{
    let candidates=comparison["candidates"].as_array().ok_or("E_EVIDENCE: ordinary E08 candidate page")?;
    let ordinary=||json!((0..candidates.len()).collect::<Vec<_>>());
    let Some(cache)=cache.filter(|_|!candidates.is_empty()&&candidates.len()<=SIGNATURE_PAGE)else{return Ok(ordinary());};
    if comparison["subject"]!=subject["identity"]||!subject["identity"].is_string(){
        return Err("E_INTEGRITY: signed comparison and actual E08 subject differ".into());
    }
    let working=b.limits.memory_bytes/8;
    let maximum=(candidates.len() as u64+1).checked_mul((SIGNATURE_TERMS as u64+1)*128)
        .ok_or("E_LIMIT: E08 search signatures")?;
    if maximum>working{return Ok(ordinary());}
    let mut terms=BTreeSet::new();
    for(family,observation)in subject["observations"].as_object().ok_or("E_EVIDENCE: actual observed E08 cue families")?{
        b.branch()?;
        if observation["status"]=="accepted"&&observation["visibility"]=="visible"&&
            observation["applicability"]=="applicable"&&observation["subject"]==subject["identity"]&&
            !add_signature_terms(&mut terms,family,observation,b)?{return Ok(ordinary());}
    }
    let query=feature_signature(&terms,b)?;
    let mut features=Vec::with_capacity(candidates.len());let mut identities=BTreeSet::new();
    for row in candidates{
        b.branch()?;let identity=operative::field(row,"identity")?;
        if row["graphComparisonRequired"]!=true||identity.len()>128||!identities.insert(identity){
            return Err("E_INTEGRITY: unique actual E08 graph candidate frontier".into());
        }
        let mut terms=BTreeSet::new();
        let Some(cues)=row["evidence"].as_array().filter(|v|v.len()<=SIGNATURE_TERMS)else{return Ok(ordinary());};
        for cue in cues{
            b.branch()?;let canonical=&cue["canonical"];
            if canonical["status"]=="known"&&canonical["applicability"]=="applicable"&&canonical["evidence"].as_array().is_some_and(|v|!v.is_empty())&&
                !add_signature_terms(&mut terms,operative::field(cue,"family")?,canonical,b)?{return Ok(ordinary());}
        }
        features.push((identity,terms));
    }
    let key_shape=json!({"scope":scope,"rows":features});
    let key_extent=crate::native_program::value_bytes(&key_shape,working,0)?;
    b.charge(key_extent.checked_mul(4).ok_or("E_LIMIT: search signature key work")?,0)?;
    let key=operative::digest("native-e08-search-signature-page/1",&key_shape)?;drop(key_shape);
    let cached:Option<Vec<Vec<i16>>>=cache.lookup(EMBEDDINGS,&key,working,b)?;
    let vectors=if let Some(v)=cached.filter(|rows|rows.len()==candidates.len()&&rows.iter().all(|row|row.len()==SIGNATURE_WIDTH)){
        v
    }else{
        let rows=features.iter().map(|(_,terms)|feature_signature(terms,b)).collect::<Result<Vec<_>>>()?;
        cache.retain(EMBEDDINGS,&key,&rows,working,b)?;rows
    };
    let mut order=Vec::with_capacity(vectors.len());
    for (i,vector) in vectors.iter().enumerate(){
        b.charge(SIGNATURE_WIDTH as u64,0)?;
        let score=vector.iter().zip(&query).map(|(&left,&right)|i64::from(left)*i64::from(right)).sum::<i64>();
        order.push((std::cmp::Reverse(score),i));
    }
    b.charge((order.len() as u64).saturating_mul(8),0)?;
    order.sort_unstable();
    Ok(json!(order.into_iter().map(|(_,i)|i).collect::<Vec<_>>()))
}

fn proof(profile:&Value,snapshot:&PackageSnapshot,q:&Value,family:&str,observation:&Value,
    lease:&operative::leases::Lease,b:&mut Budget<'_>)->Result<Option<Value>>{
    let taxonomy=&profile["payload"]["data"]["taxonomy"];
    // An ordinary accepted calibrated observation is not an exact proof.
    if taxonomy["families"][family]["comparability"]["exactDiscreteDisjoint"]!=true{return Ok(None);}
    let Some(ids)=taxonomy["exactConstraintObjects"][family].as_array()else{return Ok(None);};
    let mut matched=None;
    for id in ids{
        b.branch()?;let id=id.as_str().ok_or("E_TYPE: exact constraint object identity")?;
        lease.select(id,"")?;
        let row=snapshot.record("objects",id,b)?.ok_or("E_INCOMPLETE: signed exact candidate constraint")?;
        let p=&row["payload"];
        if row["type"]!="taxonomy:exact-candidate-constraint"||row["authority"]!=profile["authority"]||
            p["family"]!=family||p["predicate"]!="exact-discrete-disjoint"||
            !p["evidence"].as_array().is_some_and(|v|!v.is_empty()){
            return Err("E_AUTHORITY: enrolled exact comparison predicate".into());}
        if p["subject"]==q["subject"]&&p["observation"]==*observation{
            if matched.is_some(){return Err("E_CONFLICT: more than one exact constraint for this observation".into());}
            matched=Some(json!({"object":id,"evidence":p["evidence"],"predicate":p["predicate"],"family":family}));
        }
    }Ok(matched)
}
fn sequential_intervals(rows:&[(String,Value)],family:&str,terms:&Value,cap:u64,b:&mut Budget<'_>)->Result<Vec<ranges::Interval>>{
    let mut held=0;let mut intervals=Vec::new();
    for(index,(_,attribute))in rows.iter().enumerate(){
        b.branch()?;
        if attribute["status"]=="known"&&attribute["evidence"].as_array().is_some_and(|v|!v.is_empty()){
            ranges::append(attribute,index,family,terms,&mut held,cap,&mut intervals,b)?;
        }
    }
    ranges::sort(&mut intervals,b)?;Ok(intervals)
}
fn derive(rows:&[(String,Value)],family:&str,terms:&Value,cap:u64,b:&mut Budget<'_>)->Result<Posting>{
    let words=rows.len().div_ceil(64);
    let mut held=(words as u64).checked_mul(16).ok_or("E_LIMIT: knownness bitmap")?;
    if held>cap{return Err("E_RESOURCE_EXHAUSTED: knownness bitmap".into());}
    let mut posting=Posting{values:BTreeMap::new(),unknown:vec![0;words],not_exact:vec![0;words],intervals:Vec::new()};
    for (index,(_,attribute)) in rows.iter().enumerate(){
        b.branch()?;
        let values=attribute["values"].as_array();
        let known=attribute["status"]=="known"&&attribute["evidence"].as_array().is_some_and(|v|!v.is_empty());
        if !known||values.is_none_or(Vec::is_empty){set(&mut posting.unknown,index);}
        // Exact full alternatives, applicable scope and evidence grade are
        // all required before a mismatch is allowed to exclude.
        if !known||attribute["complete"]!=true||attribute["applicability"]!="applicable"||
            attribute["evidenceGrade"]!="exact"||!attribute["range"].is_null()||values.is_none_or(Vec::is_empty){set(&mut posting.not_exact,index);}
        if known{
            if let Some(values)=values{
                for term in values{
                    b.charge(1,0)?;let term=term.as_str().ok_or("E_TYPE: canonical discrete term")?;
                    if terms[term]["family"]!=family||terms[term]["lifecycle"]=="retired"{
                        set(&mut posting.not_exact,index);set(&mut posting.unknown,index);continue;}
                    if !terms[term]["range"].is_null(){set(&mut posting.not_exact,index);}
                    if !posting.values.contains_key(term){
                        add_bytes(&mut held,(words as u64).checked_mul(8).and_then(|v|v.checked_add(term.len()as u64+512)).ok_or("E_LIMIT: discrete posting")?,cap)?;
                        posting.values.insert(term.into(),vec![0;words]);
                    }
                    set(posting.values.get_mut(term).ok_or("E_INTERNAL: derived posting")?,index);
                }
            }
            ranges::append(attribute,index,family,terms,&mut held,cap,&mut posting.intervals,b)?;
        }
    }
    ranges::sort(&mut posting.intervals,b)?;
    Ok(posting)
}

// Deliberately independent of the posting union. The exhaustive route
// decides viability directly from each signed record, retaining unknown or
// incompletely established alternatives. Its audit words are constructed
// only after the record-level decisions have been made.
fn sequential_words(rows:&[(String,Value)],family:&str,terms:&Value,ids:&BTreeSet<String>,b:&mut Budget<'_>)->Result<(Vec<u64>,Vec<u64>,Vec<u64>,Vec<u64>)>{
    let words=rows.len().div_ceil(64);
    let mut supported=vec![0;words];let mut unknown=vec![0;words];
    let mut incomplete=vec![0;words];let mut possible=vec![0;words];
    for (i,(_,a)) in rows.iter().enumerate(){
        b.branch()?;
        let values=a["values"].as_array();
        let established=a["status"]=="known"&&a["evidence"].as_array().is_some_and(|e|!e.is_empty());
        let missing=!established||values.is_none_or(Vec::is_empty);
        let mut uncertain=missing;
        let mut nonexact=missing||a["complete"]!=true||a["applicability"]!="applicable"||a["evidenceGrade"]!="exact"||!a["range"].is_null();
        let mut matches=false;
        if established{
            for t in values.into_iter().flatten(){
                b.charge(1,0)?;
                let id=t.as_str().ok_or("E_TYPE: canonical discrete term")?;
                if terms[id]["family"]!=family||terms[id]["lifecycle"]=="retired"{
                    uncertain=true;nonexact=true;
                }else{
                    if !terms[id]["range"].is_null(){nonexact=true;}
                    if ids.contains(id){matches=true;}
                }
            }
        }
        let viable=matches||uncertain||nonexact;
        if matches{set(&mut supported,i);}
        if uncertain{set(&mut unknown,i);}
        if nonexact{set(&mut incomplete,i);}
        if viable{set(&mut possible,i);}
    }
    Ok((supported,unknown,incomplete,possible))
}

pub(super) fn project(snapshot:&PackageSnapshot,q:&Value,lease:&operative::leases::Lease,now:u64,
    cache:Option<&ProjectionCache>,b:&mut Budget<'_>)->Result<Value>{
    lease.check(snapshot.namespace(),snapshot.revision(),"query",now)?;
    if snapshot.reader.manifest().manifest.profile!=Some(Profile::Knowledge(7))||
        snapshot.reader.authority()!=AuthorityState::Authorized{return Err("E_AUTHORITY: candidate postings require signed K07".into());}
    let profile_id=snapshot.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: K07 profile export")?.object.to_string();
    lease.select(&profile_id,"")?;
    let profile=snapshot.record("objects",&profile_id,b)?.ok_or("E_INCOMPLETE: signed K07 profile")?;
    let taxonomy=&profile["payload"]["data"]["taxonomy"];let terms=&taxonomy["terms"];
    // The exhaustive route reads the same authoritative candidates without
    // opening, trusting or rebuilding any cached projection on disk.
    let sequential=q["mode"]=="sequential";
    let cache=match q.get("mode").and_then(Value::as_str){
        None|Some("indexed")=>cache,Some("sequential")=>None,
        _=>return Err("E_TYPE: candidate projection mode".into())};
    let candidates=q["candidates"].as_array().ok_or("E_TYPE: exact canonical candidate page")?;
    let observations=q["observations"].as_object().ok_or("E_TYPE: actual subject observations")?;
    if q["subject"].is_null(){return Err("E_TYPE: exact subject scope".into());}
    let cap=b.limits.memory_bytes;
    let input=crate::native_program::value_bytes(q,cap,0)?;
    let retained=crate::native_program::value_bytes(&profile,cap,0)?;
    let mut held=input.checked_add(retained).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: posting projection input")?;
    if held>cap/2{return Err("E_RESOURCE_EXHAUSTED: signed posting input and profile".into());}
    // A verified immutable K07 revision and exact canonical page may be
    // consumed repeatedly by new images. Still enforce each current
    // signed object selector and lease. Only identical process-attested
    // candidate fields avoid rereading their canonical rows.
    let page_pin=if cache.is_some(){
        let roster=operative::digest_metered("native-k07-attested-candidate-page",&q["candidates"],&mut |n|b.charge(n,0))?;
        Some(operative::digest("native-k07-attested-candidate-scope",&json!({
            "namespace":snapshot.namespace(),"revision":snapshot.revision(),"profile":profile_id,"roster":roster
        }))?)
    }else{None};
    let attested=match (cache,page_pin.as_deref()){(Some(cache),Some(pin))=>cache.known_page(pin)?,_=>false};
    let mut actual=Vec::new();actual.try_reserve_exact(candidates.len())?;
    let mut seen=BTreeSet::new();
    for candidate in candidates{
        b.branch()?;let object=operative::field(candidate,"object")?;lease.select(object,"")?;
        let row=if attested{None}else{Some(snapshot.record("objects",object,b)?.ok_or("E_UNAVAILABLE: actual candidate page object")?)};
        let p=if let Some(row)=&row{
            let p=&row["payload"];
            if row["type"]!="taxonomy:candidate"||p["lifecycle"]=="retired"||
                ["identity","revision","character","associationStatus","attributes"].into_iter().any(|key|p[key]!=candidate[key]){
                return Err("E_INTEGRITY: posting input differs from signed canonical candidate".into());
            }
            p
        }else{candidate};
        let id=operative::field(p,"identity")?.to_owned();
        if !seen.insert(id.clone()){return Err("E_IDENTITY: duplicate candidate in page".into());}
        let size=crate::native_program::value_bytes(&p["attributes"],cap,0)?;
        add_bytes(&mut held,size.checked_mul(2).and_then(|v|v.checked_add(id.len()as u64+1024)).ok_or("E_LIMIT: exact candidate attribute page")?,cap/2)?;
        // Independently admitted K07 attributes remain searchable without a
        // K01. A disputed link is not evidence; both paths retain it as unknown.
        actual.push((id,if p["associationStatus"]!="conflicted"{
            p["attributes"].clone()
        }else{Value::Null}));
    }
    if !attested{
        if let (Some(cache),Some(pin))=(cache,page_pin){cache.remember(format!("page-{pin}"),pin,b)?;}
    }
    let count=actual.len();let words=count.div_ceil(64);
    let mut live=vec![true;count];let mut excluded=Vec::new();let mut audit=Vec::new();let mut output_held=held;
    let mut range_support=BTreeMap::<String,Vec<String>>::new();
    for (id,_) in &actual{
        b.charge(1,0)?;add_bytes(&mut output_held,2*id.len()as u64+768,cap/2)?;
        range_support.insert(id.clone(),Vec::new());
    }
    let order=taxonomy["subjectOrder"].as_array().ok_or("E_TYPE: authoritative recognition family order")?;
    // Term lifecycle/comparability changes must invalidate the affected
    // projections. Include the actual family term definitions in each key.
    for family in order{
        b.branch()?;
        let family=family.as_str().ok_or("E_TYPE: canonical family identity")?;
        let Some(observation)=observations.get(family)else{continue;};
        if observation["status"]!="accepted"{continue;}
        if observation["subject"]!=q["subject"]||observation["family"]!=family||observation["visibility"]!="visible"||
            observation["applicability"]!="applicable"||observation["source"].is_null()||observation["support"].is_null()||
            taxonomy["families"][family]["scope"]!="subject"{return Err("E_AUTHORITY: subject-local observed posting request".into());}
        let alternatives=observation["values"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: observed viable alternatives")?;
        let mut ids=BTreeSet::new();
        for term in alternatives{
            let term=term.as_str().ok_or("E_TYPE: observed canonical term")?;
            if terms[term]["family"]!=family||terms[term]["lifecycle"]=="retired"||!ids.insert(term.to_owned()){
                return Err("E_TYPE: observed alternatives outside exact canonical family".into());}
        }
        let working=cap.checked_sub(output_held).ok_or("E_RESOURCE_EXHAUSTED: derived posting workspace")?/2;
        let mut rows=Vec::new();rows.try_reserve_exact(actual.len())?;
        let mut family_terms=BTreeMap::new();
        let mut local_held=0;
        for (id,attrs) in &actual{
            let attribute=&attrs[family];
            add_bytes(&mut local_held,crate::native_program::value_bytes(attribute,working,0)?+id.len()as u64+256,working/4)?;
            rows.push((id.clone(),attribute.clone()));
            for term in attribute["values"].as_array().into_iter().flatten(){
                let Some(term)=term.as_str()else{continue};
                if !family_terms.contains_key(term){
                    let definition=&terms[term];
                    add_bytes(&mut local_held,crate::native_program::value_bytes(definition,working,0)?+term.len()as u64+256,working/4)?;
                    family_terms.insert(term.to_owned(),definition.clone());
                }
            }
        }
        let key_value=json!({"schema":"asterion.disposable-k07-postings/1","namespace":snapshot.namespace(),
            "family":family,"definition":taxonomy["families"][family],"terms":family_terms,"rows":rows});
        let key_size=crate::native_program::value_bytes(&key_value,working,0)?;
        if key_size>working/2{return Err("E_RESOURCE_EXHAUSTED: canonical posting key projection".into());}
        b.charge(key_size.div_ceil(16)+1,0)?;
        let key=operative::digest("disposable-k07-postings/v1",&key_value)?;drop(key_value);
        let known_key=operative::digest("disposable-k07-known-bitmap/v1",&json!(key))?;
        let uncertain_key=operative::digest("disposable-k07-uncertainty-bitmap/v1",&json!(key))?;
        let queries=ranges::queries(&ids,terms,working/8,b)?;
        let (supported,unknown,incomplete,possible,intervals,range_hits)=if sequential{
            let audit_bytes=(words as u64).checked_mul(40).ok_or("E_LIMIT: exhaustive audit words")?;
            if audit_bytes>working/4{return Err("E_RESOURCE_EXHAUSTED: exhaustive audit words".into());}
            let(supported,unknown,incomplete,possible)=sequential_words(&rows,family,terms,&ids,b)?;
            let intervals=sequential_intervals(&rows,family,terms,working/4,b)?;
            let hits=ranges::exhaustive(&intervals,&queries,words,b)?;
            (supported,unknown,incomplete,possible,intervals,hits)
        }else{
            let cached=if let Some(cache)=cache{
                if let Some(known)=cache.lookup::<KnownPosting>(POSTINGS,&known_key,working/4,b)?{
                    cache.lookup::<UncertainPosting>(POSTINGS,&uncertain_key,working/4,b)?.map(|uncertain|(known,uncertain))
                }else{None}
            }else{None};
            let (known,uncertain)=if let Some(pair)=cached{pair}else{
                let Posting{values,unknown,not_exact,intervals}=derive(&rows,family,terms,working/2,b)?;
                let index=ranges::Index::build(&intervals,b)?;
                let known=KnownPosting{values,intervals,index};
                let uncertain=UncertainPosting{unknown,not_exact};
                if let Some(cache)=cache{
                    cache.retain(POSTINGS,&known_key,&known,working/4,b)?;
                    cache.retain(POSTINGS,&uncertain_key,&uncertain,working/4,b)?;
                }
                (known,uncertain)
            };
            let hits=known.index.overlaps(&known.intervals,&queries,words,b)?;
            let posting=Posting{values:known.values,intervals:known.intervals,unknown:uncertain.unknown,not_exact:uncertain.not_exact};
            if posting.unknown.len()!=words||posting.not_exact.len()!=words{return Err("E_INTEGRITY: attested posting word extent".into());}
            let mut supported=vec![0u64;words];for term in &ids{if let Some(values)=posting.values.get(term){union(&mut supported,values,b)?;}}
            let mut possible=supported.clone();union(&mut possible,&posting.unknown,b)?;union(&mut possible,&posting.not_exact,b)?;
            (supported,posting.unknown,posting.not_exact,possible,posting.intervals,hits)
        };
        drop(rows);
        for (word,&bits) in range_hits.iter().enumerate(){
            let mut pending=bits;
            while pending!=0{
                b.charge(1,0)?;
                let pos=word*64+pending.trailing_zeros()as usize;
                let id=&actual.get(pos).ok_or("E_INTEGRITY: canonical interval support index")?.0;
                add_bytes(&mut output_held,2*family.len()as u64+256,cap/2)?;
                range_support.get_mut(id).ok_or("E_INTEGRITY: canonical interval support identity")?.push(family.to_owned());
                pending&=pending-1;
            }
        }
        // The only enrolled exclusion predicate here is discrete disjointness.
        // An observed interval cannot inherit that exclusion authority.
        // Appearance may deliberately differ from a Character's canonical
        // form. In ordinary recognition an exact attribute disagreement is
        // still retained in the audit, but cannot veto an identity by itself.
        // Strict historical constraint replay remains explicitly available.
        let proof=if queries.is_empty() && q["appearanceVariant"]!=true{
            proof(&profile,snapshot,q,family,observation,lease,b)?
        }else{None};
        if let Some(proof)=&proof{
            for (index,(id,_)) in actual.iter().enumerate(){
                b.charge(1,0)?;
                if live[index]&&!has(&possible,index){
                    let entry=json!({"identity":id,"family":family,"predicate":proof,"observedAlternatives":alternatives,
                        "reason":"exact-enrolled-incompatibility"});
                    add_bytes(&mut output_held,crate::native_program::value_bytes(&entry,cap,0)?,cap/2)?;
                    excluded.push(entry);live[index]=false;
                }
            }
        }
        let row=json!({"family":family,"key":key,
            "bitmapKeys":{"known":known_key,"uncertain":uncertain_key},"alternatives":alternatives,"supportedWords":supported,
            "unknownWords":unknown,"incompleteOrUncertifiedWords":incomplete,"viableWords":possible,
            "intervalPostings":intervals,"intervalSupportedWords":range_hits,"wordOrder":"first-candidate-is-bit-zero",
            "hardExclusionAuthorized":proof.is_some(),
            "semanticSource":"signed-K07-canonical-attributes"});
        add_bytes(&mut output_held,crate::native_program::value_bytes(&row,cap,0)?.checked_mul(2).ok_or("E_LIMIT: retained posting audit")?,cap/2)?;
        audit.push(row);
    }
    let frontier=actual.iter().zip(&live).filter(|(_,alive)|**alive).map(|((id,_),_)|id.clone()).collect::<Vec<_>>();
    let order=actual.into_iter().map(|(id,_)|id).collect::<Vec<_>>();
    Ok(json!({"candidateOrder":order,"frontier":frontier,"eliminated":excluded,"families":audit,"rangeSupport":range_support,
        "revision":snapshot.revision(),"canonicalAuthority":"pinned-signed-K07",
        "unknownKnowledgeDoesNotEliminate":true,"graphComparisonRequired":true}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn eviction_preflights_every_physical_object_before_unlink(){
        let base=tempfile::tempdir().unwrap();
        let root=base.path().canonicalize().unwrap().join("asterion-disposable-projections");
        std::fs::create_dir(&root).unwrap();
        let cache=ProjectionCache::new(&json!({"directory":root,"maximumBytes":1024})).unwrap();
        let first=cache.path(POSTINGS,&"0".repeat(64)).unwrap();
        let second=cache.path(POSTINGS,&"f".repeat(64)).unwrap();
        let embedding=cache.path(EMBEDDINGS,&"e".repeat(64)).unwrap();
        let unexpected=root.join("foreign-object");
        for path in [&first,&second,&embedding,&unexpected]{std::fs::write(path,b"x").unwrap();}
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        assert!(cache.state(true,&mut b).is_err());
        assert!(first.is_file()&&second.is_file()&&unexpected.is_file());
        std::fs::remove_file(unexpected).unwrap();
        let result=cache.state(true,&mut b).unwrap();
        assert_eq!(result["deletedBitmapFiles"],2);
        assert_eq!(result["deletedBitmapBytes"],2);
        assert!(!first.exists()&&!second.exists());
        assert!(embedding.is_file());
        let vector_report=cache.embedding_state(true,&mut b).unwrap();
        assert_eq!(vector_report["deletedEmbeddingFiles"],1);
        assert_eq!(vector_report["deletedEmbeddingBytes"],1);
        assert!(!embedding.exists());
    }
    #[test]fn discrete_postings_retain_unknown_and_incomplete_candidates(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let known=|term:&str|json!({"status":"known","values":[term],"evidence":["signed"],"complete":true,
            "applicability":"applicable","evidenceGrade":"exact"});
        let rows=vec![("a".into(),known("ET-heterochromia")),("b".into(),known("ET-uniform")),
            ("c".into(),json!({"status":"unknown"})),("d".into(),known("ET-heterochromia"))];
        let terms=json!({"ET-heterochromia":{"family":"ET"},"ET-uniform":{"family":"ET"}});
        let posting=derive(&rows,"ET",&terms,1<<20,&mut b).unwrap();
        assert_eq!(posting.values["ET-heterochromia"],vec![0b1001]);
        assert_eq!(posting.unknown,vec![0b0100]);
        let mut possible=posting.values["ET-heterochromia"].clone();
        union(&mut possible,&posting.unknown,&mut b).unwrap();union(&mut possible,&posting.not_exact,&mut b).unwrap();
        assert_eq!((0..4).filter(|i|has(&possible,*i)).collect::<Vec<_>>(),vec![0,2,3]);
    }
    #[test]fn exhaustive_record_decisions_match_indexed_union_across_word_boundary(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let known=|values:Value,complete:bool|json!({"status":"known","values":values,"evidence":["signed"],"complete":complete,
            "applicability":"applicable","evidenceGrade":"exact"});
        let terms=json!({"H":{"family":"ET"},"U":{"family":"ET"},"R":{"family":"ET","lifecycle":"retired"}});
        let rows=(0..137).map(|i|(i.to_string(),match i%7{
            0=>known(json!(["H"]),true),1=>known(json!(["U"]),true),
            2=>json!({"status":"unknown"}),3=>known(json!(["U"]),false),
            4=>known(json!(["U","H"]),true),5=>known(json!(["R"]),true),
            _=>known(json!([]),true)
        })).collect::<Vec<_>>();
        let ids=BTreeSet::from(["H".to_owned()]);
        let p=derive(&rows,"ET",&terms,1<<20,&mut b).unwrap();
        let mut viable=p.values["H"].clone();union(&mut viable,&p.unknown,&mut b).unwrap();
        union(&mut viable,&p.not_exact,&mut b).unwrap();
        let independent=sequential_words(&rows,"ET",&terms,&ids,&mut b).unwrap();
        assert_eq!(independent,(p.values["H"].clone(),p.unknown,p.not_exact,viable));
        assert_eq!((0..rows.len()).filter(|i|!has(&independent.3,*i)).collect::<Vec<_>>(),
            (0..rows.len()).filter(|i|i%7==1).collect::<Vec<_>>());
    }
}
