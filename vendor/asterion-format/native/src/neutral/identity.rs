//! Stable identities, immutable revision roots and proposition-scoped authority.
//! Keys authenticate statements; neither keys nor content hashes replace IDs.
use super::{cbor::{self, Limits, Value}, ChunkKind};
use crate::Result;
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use sha2::{Digest as HashDigest, Sha256};
use std::{collections::{BTreeMap, BTreeSet}, fmt, str::FromStr};
#[path="identity_accounting.rs"]mod accounting;
pub use accounting::SIGNATURE_WORK;

pub const SEMANTIC_ID_TAG: u64 = 60_000;
pub const DIGEST_TAG: u64 = 60_001;
pub const NAMESPACE_TAG: u64 = 60_002;

fn hex(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes { out.push(DIGITS[(byte >> 4) as usize] as char); out.push(DIGITS[(byte & 15) as usize] as char); }
    out
}
fn unhex<const N: usize>(text: &str) -> Result<[u8; N]> {
    if text.len() != N * 2 || !text.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)) {
        return Err("E_ID: canonical hexadecimal extent".into());
    }
    let mut out = [0; N];
    for (at, slot) in out.iter_mut().enumerate() { *slot = u8::from_str_radix(&text[at * 2..at * 2 + 2], 16)?; }
    Ok(out)
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct Digest(pub [u8; 32]);
impl Digest {
    pub fn domain(domain: &[u8], bytes: &[u8]) -> Self {
        let mut hash = Sha256::new();
        hash.update(b"ASTERION\0SHA256\0");
        hash.update((domain.len() as u64).to_le_bytes());
        hash.update(domain);
        hash.update((bytes.len() as u64).to_le_bytes());
        hash.update(bytes);
        Self(hash.finalize().into())
    }
    pub fn chunk(kind: ChunkKind, bytes: &[u8]) -> Self {
        let mut domain = b"chunk/v1/".to_vec();
        domain.extend_from_slice(&kind.0.to_le_bytes());
        Self::domain(&domain, bytes)
    }
    pub fn value(self) -> Value { Value::Tag(DIGEST_TAG, Box::new(Value::Bytes(self.0.to_vec()))) }
    pub fn from_value(value: &Value) -> Result<Self> {
        match value {
            Value::Tag(DIGEST_TAG, bytes) => Ok(Self(bytes.bytes()?.try_into()?)),
            _ => Err("E_ID: typed digest expected".into()),
        }
    }
}
impl fmt::Display for Digest { fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result { out.write_str(&hex(&self.0)) } }
impl FromStr for Digest { type Err = Box<dyn std::error::Error>; fn from_str(text: &str) -> Result<Self> { Ok(Self(unhex(text)?)) } }

fn uuid4() -> Result<[u8; 16]> {
    let mut bytes = [0; 16];
    getrandom::fill(&mut bytes).map_err(|e| format!("E_ENTROPY: {e}"))?;
    bytes[6] = (bytes[6] & 15) | 0x40;
    bytes[8] = (bytes[8] & 63) | 0x80;
    Ok(bytes)
}
fn valid_uuid(bytes: &[u8; 16]) -> bool { bytes[6] >> 4 == 4 && bytes[8] & 0xc0 == 0x80 }
fn uuid_text(bytes: &[u8; 16]) -> String {
    let text = hex(bytes);
    format!("{}-{}-{}-{}-{}", &text[..8], &text[8..12], &text[12..16], &text[16..20], &text[20..])
}
fn parse_uuid(text: &str) -> Result<[u8; 16]> {
    if text.len() != 36 || [8, 13, 18, 23].iter().any(|at| text.as_bytes()[*at] != b'-') {
        return Err("E_ID: UUID spelling".into());
    }
    let compact: String = text.chars().filter(|c| *c != '-').collect();
    let bytes = unhex(&compact)?;
    if !valid_uuid(&bytes) { return Err("E_ID: UUIDv4 expected".into()); }
    Ok(bytes)
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct NamespaceId(pub [u8; 16]);
impl NamespaceId {
    pub fn mint() -> Result<Self> { Ok(Self(uuid4()?)) }
    pub fn validate(self) -> Result<()> { if valid_uuid(&self.0) { Ok(()) } else { Err("E_ID: namespace UUIDv4".into()) } }
    pub fn value(self) -> Value { Value::Tag(NAMESPACE_TAG, Box::new(Value::Bytes(self.0.to_vec()))) }
    pub fn from_value(value: &Value) -> Result<Self> {
        let Value::Tag(NAMESPACE_TAG, bytes) = value else { return Err("E_ID: namespace tag".into()); };
        let id = Self(bytes.bytes()?.try_into()?); id.validate()?; Ok(id)
    }
}
impl fmt::Display for NamespaceId { fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result { out.write_str(&uuid_text(&self.0)) } }
impl FromStr for NamespaceId { type Err = Box<dyn std::error::Error>; fn from_str(text: &str) -> Result<Self> { Ok(Self(parse_uuid(text)?)) } }

#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct SemanticId { pub namespace: NamespaceId, pub local: [u8; 16] }
impl SemanticId {
    pub fn mint(namespace: NamespaceId) -> Result<Self> {
        namespace.validate()?;
        Ok(Self { namespace, local: uuid4()? })
    }
    pub fn validate(self) -> Result<()> {
        self.namespace.validate()?;
        if !valid_uuid(&self.local) { return Err("E_ID: local UUIDv4".into()); }
        Ok(())
    }
    pub fn key(self) -> [u8; 32] {
        let mut bytes = [0; 32]; bytes[..16].copy_from_slice(&self.namespace.0); bytes[16..].copy_from_slice(&self.local); bytes
    }
    pub fn value(self) -> Value { Value::Tag(SEMANTIC_ID_TAG, Box::new(Value::Bytes(self.key().to_vec()))) }
    pub fn from_value(value: &Value) -> Result<Self> {
        let Value::Tag(SEMANTIC_ID_TAG, bytes) = value else { return Err("E_ID: semantic ID tag".into()); };
        let raw: [u8; 32] = bytes.bytes()?.try_into()?;
        let id = Self { namespace: NamespaceId(raw[..16].try_into()?), local: raw[16..].try_into()? };
        id.validate()?; Ok(id)
    }
}
impl fmt::Display for SemanticId {
    fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result { write!(out, "{}:{}", self.namespace, uuid_text(&self.local)) }
}
impl FromStr for SemanticId {
    type Err = Box<dyn std::error::Error>;
    fn from_str(text: &str) -> Result<Self> {
        let (namespace, local) = text.split_once(':').ok_or("E_ID: qualified semantic ID")?;
        Ok(Self { namespace: namespace.parse()?, local: parse_uuid(local)? })
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Profile { Knowledge(u8), Executable(u8) }
impl Profile {
    pub fn validate(self) -> Result<()> {
        match self { Self::Knowledge(1..=7) | Self::Executable(1..=9) => Ok(()), _ => Err("E_PROFILE: unregistered derivative".into()) }
    }
    pub fn parse(text: &str) -> Result<Self> {
        let value = match text {
            "K01" => Self::Knowledge(1), "K02" => Self::Knowledge(2), "K03" => Self::Knowledge(3),
            "K04" => Self::Knowledge(4), "K05" => Self::Knowledge(5), "K06" => Self::Knowledge(6), "K07" => Self::Knowledge(7),
            "E01" => Self::Executable(1), "E02" => Self::Executable(2), "E03" => Self::Executable(3),
            "E04" => Self::Executable(4), "E05" => Self::Executable(5), "E06" => Self::Executable(6),
            "E07" => Self::Executable(7), "E08" => Self::Executable(8), "E09" => Self::Executable(9),
            _ => return Err("E_PROFILE: unregistered derivative".into()),
        }; Ok(value)
    }
}
impl fmt::Display for Profile {
    fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self { Self::Knowledge(n) => write!(out, "K{n:02}"), Self::Executable(n) => write!(out, "E{n:02}") }
    }
}

/// A statement's exact proposition/applicability scope is signed with its hash.
/// An empty proposition list denotes file-level authority only, never implied
/// authority over another owner's propositions.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AuthorityScope {
    pub namespace: NamespaceId,
    pub propositions: BTreeSet<SemanticId>,
    pub purpose: String,
    pub applicability: Value,
    pub epoch: u64,
}
impl AuthorityScope {
    pub fn publication(namespace: NamespaceId, epoch: u64) -> Self {
        Self { namespace, propositions: BTreeSet::new(), purpose: "revision.publish".into(), applicability: Value::Null, epoch }
    }
    pub fn value(&self) -> Result<Value> {
        self.namespace.validate()?;
        if self.purpose.is_empty() || self.purpose.len() > 256 { return Err("E_AUTHORITY: purpose extent".into()); }
        for id in &self.propositions { id.validate()?; if id.namespace != self.namespace { return Err("E_AUTHORITY: foreign proposition".into()); } }
        Ok(Value::map([
            (0, self.namespace.value()), (1, Value::Array(self.propositions.iter().map(|id| id.value()).collect())),
            (2, Value::Text(self.purpose.clone())), (3, self.applicability.clone()), (4, Value::Unsigned(self.epoch)),
        ]))
    }
    pub fn from_value(value: &Value) -> Result<Self> {
        value.exact_fields(&[0, 1, 2, 3, 4])?;
        let mut propositions = BTreeSet::new();
        let mut previous = None;
        for value in value.field(1)?.array()? {
            let id = SemanticId::from_value(value)?;
            if previous.is_some_and(|p| p >= id) || !propositions.insert(id) { return Err("E_AUTHORITY: unordered or duplicate proposition".into()); }
            previous = Some(id);
        }
        let scope = Self { namespace: NamespaceId::from_value(value.field(0)?)?, propositions,
            purpose: value.field(2)?.string()?.into(), applicability: value.field(3)?.clone(), epoch: value.field(4)?.unsigned()? };
        scope.value()?; Ok(scope)
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ScopedSignature { pub key: [u8; 32], pub scope: AuthorityScope, pub signature: [u8; 64] }
impl ScopedSignature {
    fn message(digest: Digest, scope: &AuthorityScope) -> Result<Vec<u8>> {
        cbor::encode(&Value::Array(vec![Value::text("asterion.authority/1"), digest.value(), scope.value()?]), Limits::default())
    }
    pub fn sign(digest: Digest, scope: AuthorityScope, key: &SigningKey) -> Result<Self> {
        let signature = key.sign(&Self::message(digest, &scope)?).to_bytes();
        Ok(Self { key: key.verifying_key().to_bytes(), scope, signature })
    }
    pub fn verify(&self, digest: Digest) -> Result<()> {
        VerifyingKey::from_bytes(&self.key)?.verify_strict(&Self::message(digest, &self.scope)?, &Signature::from_bytes(&self.signature))?;
        Ok(())
    }
    pub fn value(&self) -> Result<Value> {
        Ok(Value::map([(0, Value::Bytes(self.key.to_vec())), (1, self.scope.value()?), (2, Value::Bytes(self.signature.to_vec()))]))
    }
    pub fn from_value(value: &Value) -> Result<Self> {
        value.exact_fields(&[0, 1, 2])?;
        Ok(Self { key: value.field(0)?.bytes()?.try_into()?, scope: AuthorityScope::from_value(value.field(1)?)?, signature: value.field(2)?.bytes()?.try_into()? })
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Genesis { pub namespace: NamespaceId, pub owner: String, pub key: [u8; 32], pub signature: [u8; 64] }
impl Genesis {
    fn body(&self) -> Value {
        Value::map([(0, Value::text("asterion.genesis/1")), (1, self.namespace.value()),
            (2, Value::Text(self.owner.clone())), (3, Value::Bytes(self.key.to_vec()))])
    }
    pub fn new(owner: &str, key: &SigningKey) -> Result<Self> {
        Self::bind(NamespaceId::mint()?, owner, key)
    }
    pub fn bind(namespace: NamespaceId, owner: &str, key: &SigningKey) -> Result<Self> {
        namespace.validate()?;
        if owner.is_empty() || owner.len() > 4096 { return Err("E_AUTHORITY: owner identity extent".into()); }
        let mut genesis = Self { namespace, owner: owner.to_owned(), key: key.verifying_key().to_bytes(), signature: [0; 64] };
        let bytes = cbor::encode(&genesis.body(), Limits::default())?;
        genesis.signature = key.sign(&Digest::domain(b"genesis/v1", &bytes).0).to_bytes();
        Ok(genesis)
    }
    pub fn verify(&self) -> Result<()> {
        self.namespace.validate()?;
        if self.owner.is_empty() || self.owner.len() > 4096 { return Err("E_AUTHORITY: owner identity extent".into()); }
        let bytes = cbor::encode(&self.body(), Limits::default())?;
        VerifyingKey::from_bytes(&self.key)?.verify_strict(&Digest::domain(b"genesis/v1", &bytes).0, &Signature::from_bytes(&self.signature))?;
        Ok(())
    }
    pub fn bytes(&self) -> Result<Vec<u8>> {
        self.verify()?;
        cbor::encode(&Value::Array(vec![self.body(), Value::Bytes(self.signature.to_vec())]), Limits::default())
    }
    pub fn digest(&self) -> Result<Digest> { Ok(Digest::chunk(ChunkKind::AUTHORITY, &self.bytes()?)) }
    pub fn from_bytes(bytes: &[u8]) -> Result<Self> {
        Self::from_bytes_metered(bytes,&|_|Ok(()))
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DependencyClass { Operative, Replay, Evidence, Optional }
impl DependencyClass {
    pub fn code(self) -> u64 { match self { Self::Operative => 0, Self::Replay => 1, Self::Evidence => 2, Self::Optional => 3 } }
    pub fn from_code(code: u64) -> Result<Self> { match code { 0 => Ok(Self::Operative), 1 => Ok(Self::Replay), 2 => Ok(Self::Evidence), 3 => Ok(Self::Optional), _ => Err("E_CLOSURE: dependency class".into()) } }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DependencyPin {
    pub namespace: NamespaceId,
    pub revision: Digest,
    pub manifest_chunk: Digest,
    pub class: DependencyClass,
    pub policy: Value,
}
impl DependencyPin {
    fn value(&self) -> Value { Value::Array(vec![self.namespace.value(), self.revision.value(), self.manifest_chunk.value(), Value::Unsigned(self.class.code()), self.policy.clone()]) }
    fn from_value(value: &Value) -> Result<Self> {
        let a = value.array()?;
        if a.len() != 5 { return Err("E_MANIFEST: dependency extent".into()); }
        Ok(Self { namespace: NamespaceId::from_value(&a[0])?, revision: Digest::from_value(&a[1])?, manifest_chunk: Digest::from_value(&a[2])?, class: DependencyClass::from_code(a[3].unsigned()?)?, policy: a[4].clone() })
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Export {
    pub object: SemanticId,
    pub contract: Digest,
    pub closure: Digest,
    pub policy: Value,
}
impl Export {
    fn value(&self) -> Value { Value::Array(vec![self.object.value(), self.contract.value(), self.closure.value(), self.policy.clone()]) }
    fn from_value(value: &Value) -> Result<Self> {
        let a = value.array()?;
        if a.len() != 4 { return Err("E_MANIFEST: export extent".into()); }
        Ok(Self { object: SemanticId::from_value(&a[0])?, contract: Digest::from_value(&a[1])?, closure: Digest::from_value(&a[2])?, policy: a[3].clone() })
    }
}

fn digest_set(values: &BTreeSet<Digest>) -> Value { Value::Array(values.iter().map(|v| v.value()).collect()) }
fn read_digest_set(value: &Value) -> Result<BTreeSet<Digest>> {
    let mut set = BTreeSet::new(); let mut previous = None;
    for value in value.array()? {
        let digest = Digest::from_value(value)?;
        if previous.is_some_and(|p| p >= digest) { return Err("E_MANIFEST: unordered or duplicate root".into()); }
        set.insert(digest); previous = Some(digest);
    }
    Ok(set)
}
fn maybe_digest(value: &Value) -> Result<Option<Digest>> { if *value == Value::Null { Ok(None) } else { Ok(Some(Digest::from_value(value)?)) } }
fn optional_digest(value: Option<Digest>) -> Value { value.map_or(Value::Null, Digest::value) }

/// Offsets, compression, caches and approximation indexes are not members of
/// the logical root. Parents are logical revision digests, not locator offsets.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RevisionManifest {
    pub namespace: NamespaceId,
    pub genesis: Digest,
    pub parents: Vec<Digest>,
    pub profile: Option<Profile>,
    pub semantic_roots: BTreeMap<String, Digest>,
    pub type_root: Option<Digest>,
    pub contract_root: Option<Digest>,
    pub owned_roots: BTreeSet<Digest>,
    pub evidence_roots: BTreeSet<Digest>,
    pub dependencies: Vec<DependencyPin>,
    pub exports: BTreeMap<String, Export>,
    pub validation_receipts: BTreeSet<Digest>,
    pub discovery: Value,
}
impl RevisionManifest {
    pub fn new(namespace: NamespaceId, genesis: Digest, profile: Option<Profile>) -> Result<Self> {
        namespace.validate()?;
        if let Some(profile) = profile { profile.validate()?; }
        Ok(Self { namespace, genesis, parents: Vec::new(), profile, semantic_roots: BTreeMap::new(),
            type_root: None, contract_root: None, owned_roots: BTreeSet::new(), evidence_roots: BTreeSet::new(),
            dependencies: Vec::new(), exports: BTreeMap::new(), validation_receipts: BTreeSet::new(), discovery: Value::Map(Vec::new()) })
    }
    pub fn value(&self) -> Result<Value> {
        self.namespace.validate()?;
        if let Some(profile) = self.profile { profile.validate()?; }
        if self.parents.len() > 64 || self.parents.iter().collect::<BTreeSet<_>>().len() != self.parents.len() {
            return Err("E_MANIFEST: parent vector".into());
        }
        for name in self.semantic_roots.keys().chain(self.exports.keys()) {
            if name.is_empty() || name.len() > 4096 { return Err("E_MANIFEST: role name extent".into()); }
        }
        for export in self.exports.values() {
            export.object.validate()?;
            if export.object.namespace != self.namespace { return Err("E_MANIFEST: exported object authority".into()); }
        }
        Ok(Value::map([
            (0, Value::text("asterion.revision/1")), (1, self.namespace.value()), (2, self.genesis.value()),
            (3, Value::Array(self.parents.iter().map(|p| p.value()).collect())),
            (4, self.profile.map_or(Value::Null, |p| Value::text(p.to_string()))),
            (5, Value::Map(self.semantic_roots.iter().map(|(name, root)| (Value::Text(name.clone()), root.value())).collect())),
            (6, optional_digest(self.type_root)), (7, optional_digest(self.contract_root)),
            (8, digest_set(&self.owned_roots)), (9, digest_set(&self.evidence_roots)),
            (10, Value::Array(self.dependencies.iter().map(DependencyPin::value).collect())),
            (11, Value::Map(self.exports.iter().map(|(name, export)| (Value::Text(name.clone()), export.value())).collect())),
            (12, digest_set(&self.validation_receipts)), (13, self.discovery.clone()),
        ]))
    }
    pub fn from_value(value: &Value) -> Result<Self> {
        value.exact_fields(&[0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13])?;
        if value.field(0)?.string()? != "asterion.revision/1" { return Err("E_MANIFEST: revision schema".into()); }
        let profile = if *value.field(4)? == Value::Null { None } else { Some(Profile::parse(value.field(4)?.string()?)?) };
        let mut result = Self::new(NamespaceId::from_value(value.field(1)?)?, Digest::from_value(value.field(2)?)?, profile)?;
        result.parents = value.field(3)?.array()?.iter().map(Digest::from_value).collect::<Result<_>>()?;
        let Value::Map(roots) = value.field(5)? else { return Err("E_MANIFEST: semantic roots".into()); };
        for (role, root) in roots { if result.semantic_roots.insert(role.string()?.into(), Digest::from_value(root)?).is_some() { return Err("E_MANIFEST: duplicate role".into()); } }
        result.type_root = maybe_digest(value.field(6)?)?; result.contract_root = maybe_digest(value.field(7)?)?;
        result.owned_roots = read_digest_set(value.field(8)?)?; result.evidence_roots = read_digest_set(value.field(9)?)?;
        result.dependencies = value.field(10)?.array()?.iter().map(DependencyPin::from_value).collect::<Result<_>>()?;
        let Value::Map(exports) = value.field(11)? else { return Err("E_MANIFEST: exports".into()); };
        for (name, export) in exports { if result.exports.insert(name.string()?.into(), Export::from_value(export)?).is_some() { return Err("E_MANIFEST: duplicate export".into()); } }
        result.validation_receipts = read_digest_set(value.field(12)?)?; result.discovery = value.field(13)?.clone();
        result.value()?; Ok(result)
    }
    pub fn digest(&self) -> Result<Digest> {
        Ok(Digest::domain(b"revision/v1", &cbor::encode(&self.value()?, Limits::default())?))
    }
    /// Roots required for this file's current declared baseline capability.
    /// Historic parents do not imply a replay promise; explicit Replay edges do.
    pub fn required_roots(&self, include_replay: bool) -> BTreeSet<Digest> {
        let mut roots = self.owned_roots.clone();
        roots.insert(self.genesis);
        roots.extend(self.semantic_roots.values().copied());
        roots.extend(self.type_root); roots.extend(self.contract_root);
        roots.extend(self.evidence_roots.iter().copied());
        roots.extend(self.validation_receipts.iter().copied());
        for export in self.exports.values() { roots.insert(export.contract); roots.insert(export.closure); }
        for dependency in &self.dependencies {
            if dependency.class != DependencyClass::Optional && (include_replay || dependency.class != DependencyClass::Replay) {
                roots.insert(dependency.manifest_chunk);
            }
        }
        roots
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SignedManifest { pub manifest: RevisionManifest, pub signatures: Vec<ScopedSignature> }
impl SignedManifest {
    pub fn sign(manifest: RevisionManifest, scope: AuthorityScope, key: &SigningKey) -> Result<Self> {
        if scope.namespace != manifest.namespace || scope.purpose != "revision.publish" || !scope.propositions.is_empty() {
            return Err("E_AUTHORITY: revision publication scope".into());
        }
        let signature = ScopedSignature::sign(manifest.digest()?, scope, key)?;
        Ok(Self { manifest, signatures: vec![signature] })
    }
    pub fn verify_origin(&self) -> Result<()> {
        self.verify_origin_metered(&|_|Ok(()))
    }
    pub fn bytes(&self) -> Result<Vec<u8>> {
        self.verify_origin()?;
        let mut signatures = self.signatures.iter().collect::<Vec<_>>();
        signatures.sort_by_key(|s| s.key);
        cbor::encode(&Value::map([
            (0, Value::text("asterion.signed-revision/1")), (1, self.manifest.value()?),
            (2, Value::Array(signatures.into_iter().map(ScopedSignature::value).collect::<Result<_>>()?)),
        ]), Limits::default())
    }
    pub fn from_bytes(bytes: &[u8]) -> Result<Self> {
        Self::from_bytes_bounded(bytes,256<<20)
    }
    /// Signature verification reencodes the logical root. Reserve the decoded
    /// tree, typed collections and those simultaneous canonical copies before
    /// admitting attacker-controlled discovery or scope payloads.
    pub fn from_bytes_bounded(bytes:&[u8],memory:u64)->Result<Self>{
        Self::from_bytes_metered(bytes,memory,&|_|Ok(()))
    }
    pub fn chunk_digest(&self) -> Result<Digest> { Ok(Digest::chunk(ChunkKind::MANIFEST, &self.bytes()?)) }
}

/// Root-supplied trusted namespace keys. This trust decision is separate from
/// a file's self-signed genesis and from cryptographic origin inspection.
#[derive(Clone, Debug, Default)]
pub struct TrustedKeys {
    pub keys: BTreeMap<NamespaceId, BTreeSet<[u8; 32]>>,
    pub revoked: BTreeSet<[u8; 32]>,
    pub minimum_epoch: BTreeMap<NamespaceId, u64>,
}
impl TrustedKeys {
    pub fn authorize(&self, manifest: &SignedManifest) -> Result<()> {
        self.authorize_metered(manifest,&|_|Ok(()))
    }
}

/// Rotation attests both possession and prior namespace authority. A host pins
/// the accepted chain head; replay of an old key cannot reset its epoch.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct KeyRotation {
    pub namespace: NamespaceId,
    pub previous: Digest,
    pub epoch: u64,
    pub old_key: [u8; 32],
    pub new_key: [u8; 32],
    pub old_signature: [u8; 64],
    pub new_signature: [u8; 64],
}
impl KeyRotation {
    fn body(&self) -> Value { Value::Array(vec![Value::text("asterion.key-rotation/1"), self.namespace.value(), self.previous.value(),
        Value::Unsigned(self.epoch), Value::Bytes(self.old_key.to_vec()), Value::Bytes(self.new_key.to_vec())]) }
    fn message(&self) -> Result<Digest> { Ok(Digest::domain(b"key-rotation/v1", &cbor::encode(&self.body(), Limits::default())?)) }
    pub fn sign(namespace: NamespaceId, previous: Digest, epoch: u64, old: &SigningKey, new: &SigningKey) -> Result<Self> {
        namespace.validate()?;
        if epoch == 0 || old.verifying_key() == new.verifying_key() { return Err("E_AUTHORITY: key rotation epoch or keys".into()); }
        let mut rotation = Self { namespace, previous, epoch, old_key: old.verifying_key().to_bytes(), new_key: new.verifying_key().to_bytes(), old_signature: [0; 64], new_signature: [0; 64] };
        let digest = rotation.message()?;
        rotation.old_signature = old.sign(&digest.0).to_bytes(); rotation.new_signature = new.sign(&digest.0).to_bytes();
        Ok(rotation)
    }
    pub fn verify(&self, namespace: NamespaceId, previous: Digest, epoch: u64, old_key: [u8; 32]) -> Result<()> {
        if self.namespace != namespace || self.previous != previous || self.epoch != epoch.checked_add(1).ok_or("E_LIMIT: authority epoch")? || self.old_key != old_key || self.new_key == old_key {
            return Err("E_AUTHORITY: rotation does not extend accepted authority".into());
        }
        let digest = self.message()?;
        VerifyingKey::from_bytes(&self.old_key)?.verify_strict(&digest.0, &Signature::from_bytes(&self.old_signature))?;
        VerifyingKey::from_bytes(&self.new_key)?.verify_strict(&digest.0, &Signature::from_bytes(&self.new_signature))?;
        Ok(())
    }
    pub fn bytes(&self) -> Result<Vec<u8>> {
        cbor::encode(&Value::Array(vec![self.body(), Value::Bytes(self.old_signature.to_vec()), Value::Bytes(self.new_signature.to_vec())]), Limits::default())
    }
    pub fn digest(&self) -> Result<Digest> { Ok(Digest::chunk(ChunkKind::AUTHORITY, &self.bytes()?)) }
    pub fn from_bytes(bytes: &[u8]) -> Result<Self> {
        let value = cbor::decode(bytes, Limits::default())?; let envelope = value.array()?;
        if envelope.len() != 3 { return Err("E_AUTHORITY: rotation envelope".into()); }
        let body = envelope[0].array()?;
        if body.len() != 6 || body[0].string()? != "asterion.key-rotation/1" { return Err("E_AUTHORITY: rotation body".into()); }
        Ok(Self { namespace: NamespaceId::from_value(&body[1])?, previous: Digest::from_value(&body[2])?, epoch: body[3].unsigned()?,
            old_key: body[4].bytes()?.try_into()?, new_key: body[5].bytes()?.try_into()?, old_signature: envelope[1].bytes()?.try_into()?, new_signature: envelope[2].bytes()?.try_into()? })
    }
}
