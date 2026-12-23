//! Explicit debit before canonical traversal and cryptographic verification.
//! This has no ambient/thread-local meter: nested readers and authorization
//! callbacks receive the same caller-owned function and cancellation checks.
use super::*;

/// The same conservative Ed25519 operation tariff as native key/input/review
/// admission. It is a deterministic work unit, not a measured wall-clock time.
pub const SIGNATURE_WORK:u64=6_400_000;
type Work<'a>=dyn Fn(u64)->Result<()>+'a;

fn bytes(length:usize,charge:&Work<'_>)->Result<()>{
    charge((length as u64).checked_mul(32).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: canonical verification work")?)
}
fn debit_value(value:&Value,charge:&Work<'_>,depth:usize)->Result<()>{
    charge(64)?;if depth>128{return Err("E_LIMIT: canonical verification depth".into());}
    match value{
        Value::Bytes(data)=>bytes(data.len(),charge)?,Value::Text(text)=>bytes(text.len(),charge)?,
        Value::Array(rows)=>{for row in rows{debit_value(row,charge,depth+1)?;}},
        Value::Map(rows)=>{
            // Reserve canonical key ordering in addition to every retained
            // key/value traversal. A denied node is never cloned or encoded.
            charge((rows.len()as u64).checked_mul(u64::from(usize::BITS-rows.len().max(1).leading_zeros())+1)
                .and_then(|n|n.checked_mul(64)).ok_or("E_LIMIT: canonical map ordering work")?)?;
            for(key,row)in rows{debit_value(key,charge,depth+1)?;debit_value(row,charge,depth+1)?;}
        },Value::Tag(_,inner)=>debit_value(inner,charge,depth+1)?,_=>{}
    }Ok(())
}
impl RevisionManifest{
    fn debit_canonical(&self,charge:&Work<'_>)->Result<()>{
        charge(4096)?;
        for _ in &self.parents{charge(256)?;}
        for(name,_)in &self.semantic_roots{bytes(name.len(),charge)?;charge(256)?;}
        for roots in [&self.owned_roots,&self.evidence_roots,&self.validation_receipts]{for _ in roots{charge(256)?;}}
        for dependency in &self.dependencies{charge(1024)?;debit_value(&dependency.policy,charge,0)?;}
        for(name,export)in &self.exports{bytes(name.len(),charge)?;charge(1024)?;debit_value(&export.policy,charge,0)?;}
        debit_value(&self.discovery,charge,0)
    }
    pub fn digest_metered(&self,charge:&Work<'_>)->Result<Digest>{self.debit_canonical(charge)?;self.digest()}
    /// Conservative live envelope and canonical policy projection size.
    /// This borrows all signed fields before any encode/clone can allocate.
    pub fn workspace_bytes(&self,maximum:u64,charge:&Work<'_>)->Result<u64>{
        self.debit_canonical(charge)?;
        let mut total=8192u64;
        let mut add=|bytes:u64|->Result<()>{total=total.checked_add(bytes).filter(|n|*n<=maximum)
            .ok_or("E_RESOURCE_EXHAUSTED: revision manifest workspace")?;Ok(())};
        add((self.parents.len()as u64).checked_mul(128).ok_or("E_LIMIT: manifest parents")?)?;
        for(name,_)in &self.semantic_roots{add(name.len()as u64+512)?;}
        for roots in [&self.owned_roots,&self.evidence_roots,&self.validation_receipts]{
            add((roots.len()as u64).checked_mul(256).ok_or("E_LIMIT: manifest roots")?)?;
        }
        for dependency in &self.dependencies{add(1024)?;add(cbor::value_bytes(&dependency.policy,maximum)?)?;}
        for(name,export)in &self.exports{add(name.len()as u64+1024)?;add(cbor::value_bytes(&export.policy,maximum)?)?;}
        add(cbor::value_bytes(&self.discovery,maximum)?)?;drop(add);Ok(total)
    }

}
impl ScopedSignature{
    pub fn sign_metered(digest:Digest,scope:AuthorityScope,key:&SigningKey,charge:&Work<'_>)->Result<Self>{
        charge(512)?;bytes(scope.purpose.len(),charge)?;
        for _ in &scope.propositions{charge(256)?;}
        debit_value(&scope.applicability,charge,0)?;
        charge(SIGNATURE_WORK)?;Self::sign(digest,scope,key)
    }
    pub fn verify_metered(&self,digest:Digest,charge:&Work<'_>)->Result<()>{
        charge(512)?;bytes(self.scope.purpose.len(),charge)?;
        for _ in &self.scope.propositions{charge(256)?;}
        debit_value(&self.scope.applicability,charge,0)?;
        charge(SIGNATURE_WORK)?;self.verify(digest)
    }
}
impl Genesis{
    pub fn bind_metered(namespace:NamespaceId,owner:&str,key:&SigningKey,charge:&Work<'_>)->Result<Self>{
        namespace.validate()?;
        if owner.is_empty()||owner.len()>4096{return Err("E_AUTHORITY: owner identity extent".into());}
        bytes(owner.len(),charge)?;charge(SIGNATURE_WORK)?;Self::bind(namespace,owner,key)
    }
    pub fn bytes_metered(&self,charge:&Work<'_>)->Result<Vec<u8>>{
        self.verify_metered(charge)?;bytes(self.owner.len()+256,charge)?;
        cbor::encode(&Value::Array(vec![self.body(),Value::Bytes(self.signature.to_vec())]),Limits::default())
    }
    pub fn verify_metered(&self,charge:&Work<'_>)->Result<()>{
        self.namespace.validate()?;
        if self.owner.is_empty()||self.owner.len()>4096{return Err("E_AUTHORITY: owner identity extent".into());}
        bytes(self.owner.len(),charge)?;charge(SIGNATURE_WORK)?;self.verify()
    }
    pub fn from_bytes_metered(raw:&[u8],charge:&Work<'_>)->Result<Self>{
        bytes(raw.len(),charge)?;
        let decoded=cbor::decode(raw,Limits{bytes:16<<10,items:64,depth:8})?;let a=decoded.array()?;
        if a.len()!=2{return Err("E_AUTHORITY: genesis envelope".into());}
        a[0].exact_fields(&[0,1,2,3])?;
        if a[0].field(0)?.string()?!="asterion.genesis/1"{return Err("E_AUTHORITY: genesis version".into());}
        let genesis=Self{namespace:NamespaceId::from_value(a[0].field(1)?)?,owner:a[0].field(2)?.string()?.into(),
            key:a[0].field(3)?.bytes()?.try_into()?,signature:a[1].bytes()?.try_into()?};
        genesis.verify_metered(charge)?;Ok(genesis)
    }
}
impl SignedManifest{
    /// Bound live typed state before creating the canonical encoding copies.
    /// The traversal borrows policy/discovery values and cannot allocate an
    /// unbounded manifest just to find out how large that manifest was.
    pub fn workspace_bytes(&self,maximum:u64,charge:&Work<'_>)->Result<u64>{
        let mut total=self.manifest.workspace_bytes(maximum,charge)?;
        let mut add=|bytes:u64|->Result<()>{total=total.checked_add(bytes).filter(|n|*n<=maximum)
            .ok_or("E_RESOURCE_EXHAUSTED: signed manifest workspace")?;Ok(())};
        for proof in &self.signatures{charge(1024)?;add(1024+proof.scope.purpose.len()as u64)?;
            add((proof.scope.propositions.len()as u64).checked_mul(256).ok_or("E_LIMIT: publication signature scope")?)?;
            add(cbor::value_bytes(&proof.scope.applicability,maximum)?)?;
        }
        drop(add);Ok(total)
    }
    pub fn sign_metered(manifest:RevisionManifest,scope:AuthorityScope,key:&SigningKey,charge:&Work<'_>)->Result<Self>{
        if scope.namespace!=manifest.namespace||scope.purpose!="revision.publish"||!scope.propositions.is_empty(){
            return Err("E_AUTHORITY: revision publication scope".into());}
        let signature=ScopedSignature::sign_metered(manifest.digest_metered(charge)?,scope,key,charge)?;
        Ok(Self{manifest,signatures:vec![signature]})
    }
    pub fn bytes_metered(&self,charge:&Work<'_>)->Result<Vec<u8>>{
        self.verify_origin_metered(charge)?;self.manifest.debit_canonical(charge)?;
        for proof in &self.signatures{charge(1024)?;bytes(proof.scope.purpose.len(),charge)?;
            for _ in &proof.scope.propositions{charge(256)?;}
            debit_value(&proof.scope.applicability,charge,0)?;
        }
        let mut signatures=self.signatures.iter().collect::<Vec<_>>();signatures.sort_by_key(|proof|proof.key);
        cbor::encode(&Value::map([(0,Value::text("asterion.signed-revision/1")),(1,self.manifest.value()?),
            (2,Value::Array(signatures.into_iter().map(ScopedSignature::value).collect::<Result<_>>()?))]),Limits::default())
    }
    pub fn chunk_digest_metered(&self,charge:&Work<'_>)->Result<Digest>{
        let encoded=self.bytes_metered(charge)?;bytes(encoded.len(),charge)?;Ok(Digest::chunk(ChunkKind::MANIFEST,&encoded))
    }
    pub fn verify_origin_metered(&self,charge:&Work<'_>)->Result<()>{
        if self.signatures.is_empty()||self.signatures.len()>64{return Err("E_AUTHORITY: revision signature count".into());}
        let digest=self.manifest.digest_metered(charge)?;let mut seen=BTreeSet::new();
        for proof in &self.signatures{charge(128)?;
            if !seen.insert(proof.key)||proof.scope.namespace!=self.manifest.namespace||proof.scope.purpose!="revision.publish"||!proof.scope.propositions.is_empty(){
                return Err("E_AUTHORITY: revision signature scope".into());}
            proof.verify_metered(digest,charge)?;
        }Ok(())
    }
    pub fn from_bytes_metered(raw:&[u8],memory:u64,charge:&Work<'_>)->Result<Self>{
        if raw.len()as u64>memory/4{return Err("E_LIMIT: signed manifest working set".into());}
        bytes(raw.len(),charge)?;
        let decoded=cbor::decode_bounded(raw,Limits::default(),usize::try_from(memory/16)?)?;
        decoded.exact_fields(&[0,1,2])?;
        if decoded.field(0)?.string()?!="asterion.signed-revision/1"{return Err("E_MANIFEST: signed revision schema".into());}
        let signatures=decoded.field(2)?.array()?;
        if signatures.is_empty()||signatures.len()>64{return Err("E_AUTHORITY: revision signature count".into());}
        let manifest=Self{manifest:RevisionManifest::from_value(decoded.field(1)?)?,
            signatures:signatures.iter().map(ScopedSignature::from_value).collect::<Result<_>>()?};
        manifest.verify_origin_metered(charge)?;
        if manifest.signatures.windows(2).any(|pair|pair[0].key>=pair[1].key){return Err("E_MANIFEST: signature order".into());}
        Ok(manifest)
    }
}
impl TrustedKeys{
    pub fn authorize_metered(&self,manifest:&SignedManifest,charge:&Work<'_>)->Result<()>{
        manifest.verify_origin_metered(charge)?;
        let accepted=self.keys.get(&manifest.manifest.namespace).ok_or("E_AUTHORITY: namespace is not trusted")?;
        let epoch=self.minimum_epoch.get(&manifest.manifest.namespace).copied().unwrap_or(0);
        for proof in &manifest.signatures{charge(128)?;
            if accepted.contains(&proof.key)&&!self.revoked.contains(&proof.key)&&proof.scope.epoch>=epoch&&proof.scope.applicability==Value::Null{return Ok(());}}
        Err("E_AUTHORITY: no trusted in-scope publication signature".into())
    }
}
