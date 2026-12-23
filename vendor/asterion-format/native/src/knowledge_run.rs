//! Data-only opening for ordinary Create. The host chooses local descriptors.
//! A selected file cannot grant machine authority, select an account, name a
//! host path, or import arbitrary code into another Executable.
use crate::{
    native_session::{decode_projection, native_value},
    neutral::{
        cbor, container::{ReadLimits, Reader, Writer},
        identity::{AuthorityScope, Export, Genesis, Profile, RevisionManifest, SignedManifest, TrustedKeys},
        merkle::MerkleMap, ChunkKind, ChunkRead, ChunkWrite, Digest, SemanticId,
    },
    Result,
};
use ed25519_dalek::SigningKey;
use serde_json::{json, Value};
use sha2::{Digest as Hash, Sha256};
use std::{
    collections::BTreeSet,
    fs::File,
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::atomic::AtomicBool,
};

const FORMAT: &str = "asterion.knowledge-run/1";
const OPERATION: &str = "knowledge.compose";
const PROFILE: &str = "asterion.profile";
const MEMORY: u64 = 128 << 20;

fn open(path: &Path) -> Result<Reader> {
    let source = Reader::inspect(path, ReadLimits::default())?;
    if source.recovery().ignored_tail_bytes != 0 {
        return Err("Incomplete Knowledge revision. Restore the exact file.".into());
    }
    let signed = source.manifest();
    crate::native_construct::deny_clinical_publication(&signed.manifest)?;
    match signed.manifest.profile {
        Some(Profile::Knowledge(1..=6) | Profile::Executable(1..=9)) => (),
        _ => return Err("Choose ordinary Knowledge or a saved Executable".into()),
    }
    // Inspection authenticates an origin, without admitting it to the trust
    // store. Only a scoped publication matching this file's genesis is read.
    let origin = source.get(signed.manifest.genesis)?;
    if origin.kind != ChunkKind::AUTHORITY {
        return Err("Missing publication origin".into());
    }
    let genesis = Genesis::from_bytes(&origin.bytes)?;
    let mut keys = TrustedKeys::default();
    keys.keys.insert(genesis.namespace, BTreeSet::from([genesis.key]));
    keys.authorize(signed)?;
    Ok(source)
}

fn record(source: &Reader, table: &str, id: SemanticId, kind: ChunkKind) -> Result<Value> {
    let manifest = &source.manifest().manifest;
    if id.namespace != manifest.namespace { return Err("Foreign profile object".into()); }
    let cancel = AtomicBool::new(false);
    source.verify_semantic_index(table, source, ReadLimits::default().directory_entries,
                                 MEMORY as usize, &cancel)?;
    let map = MerkleMap { root: manifest.semantic_roots.get(table).copied() };
    let hash = map.get(source, &id.key())?.ok_or("Missing signed profile object")?;
    let chunk = source.get_bounded(hash, MEMORY, &cancel)?;
    if chunk.kind != kind { return Err("Profile record type mismatch".into()); }
    let row = decode_projection(&chunk.bytes, MEMORY)?;
    if row["id"] != id.to_string() { return Err("Profile record identity mismatch".into()); }
    Ok(row)
}

fn fields(source: &Reader) -> Result<Value> {
    let manifest = &source.manifest().manifest;
    let export = manifest.exports.get(PROFILE).ok_or("Missing derivative profile")?;
    let row = record(source, "objects", export.object, ChunkKind::OBJECT)?;
    if row["type"] != "asterion:profile" { return Err("Invalid derivative profile".into()); }
    let data = &row["payload"]["data"];
    let mut fields = data.get("knowledgeRun").or_else(|| data.get("production"))
        .or_else(|| data.get("instructions").filter(|v| v.is_object())).unwrap_or(data).clone();
    if !fields.is_object() { return Err("Missing Knowledge instructions".into()); }
    if fields.get("text").is_none() {
        if let Some(text) = data.get("text").or_else(||row["payload"].get("content")).and_then(Value::as_str) {
            fields["text"] = json!(text);
        }
    }
    if fields.get("originals").is_none() && data["originals"].is_array() {
        fields["originals"] = data["originals"].clone();
    }
    if let Some(study) = data.get("visualStudy") {
        if study["model"].is_object() && !fields["conditions"].is_array() {
            let mut rule = study.clone();
            rule["strength"] = json!(1);
            fields["conditions"] = json!([rule]);
        }
    }
    Ok(fields)
}

pub(crate) fn read_fields(path: &Path) -> Result<Value> {
    let source = open(path)?;
    let mut result = fields(&source)?;
    if let Some(Profile::Executable(n)) = source.manifest().manifest.profile {
        result["tool"] = json!(format!("E{n:02}"));
    }
    Ok(result)
}

pub(crate) fn inspect(path: &Path) -> Result<Value> {
    let source = open(path)?;
    let m = &source.manifest().manifest;
    let profile = m.profile.ok_or("Missing derivative")?;
    let data = fields(&source)?;
    let executable = matches!(profile, Profile::Executable(_));
    if executable && (data["schema"] != FORMAT || !m.exports.contains_key(OPERATION)) {
        return Err("This edition belongs to the existing signed workspace".into());
    }
    Ok(json!({"namespace":m.namespace.to_string(),"revision":source.revision().to_string(),
        "profile":profile.to_string(),"fields":data,"executable":executable}))
}

// Stream every referenced chunk in order, even when the original exceeds
// the size of one neutral record. No preview or URL fallback is permitted.
pub(crate) fn extract(path: &Path, index: usize, target: &Path) -> Result<()> {
    let source = open(path)?;
    let data = fields(&source)?;
    let original = &data["originals"][index];
    let refs = original["chunks"].as_array().ok_or("Missing embedded original")?;
    let mut output = File::create_new(target)?;
    let mut hash = Sha256::new();
    let mut length = 0u64;
    let cancel = AtomicBool::new(false);
    for entry in refs {
        let digest: Digest = entry["chunk"].as_str().ok_or("Missing input digest")?.parse()?;
        let reference = source.reference(digest)?;
        if reference.kind != ChunkKind::NATIVE || entry["kind"] != 6 ||
            entry["bytes"].as_u64() != Some(reference.raw_bytes) {
            return Err("Original chunk descriptor changed".into());
        }
        source.visit_native_metered(digest,MEMORY,&cancel,&|_,_|Ok(()),&mut |bytes|{
            output.write_all(bytes)?;
            hash.update(bytes);
            length = length.checked_add(bytes.len() as u64).ok_or("Invalid input size")?;
            Ok(())
        })?;
    }
    if length == 0 || original["bytes"].as_u64() != Some(length) ||
        original["sha256"] != format!("{:x}",hash.finalize()) {
        return Err("Embedded original does not match the Knowledge file".into());
    }
    output.sync_all()?;
    Ok(())
}

fn embed(writer: &mut Writer, originals: &[PathBuf]) -> Result<Value> {
    let mut block = vec![0u8; 1 << 20];
    let mut items = Vec::new();
    for path in originals {
        let mut input = File::open(path)?;
        let mut hash = Sha256::new();
        let mut chunks = Vec::new();
        let mut bytes = 0u64;
        loop {
            let n = input.read(&mut block)?;
            if n==0 {break;}
            hash.update(&block[..n]);
            let digest = writer.put(ChunkKind::NATIVE, &block[..n])?;
            chunks.push(json!({"chunk":digest.to_string(),"kind":6,"bytes":n}));
            bytes = bytes.checked_add(n as u64).ok_or("Original extent overflow")?;
        }
        if bytes==0 || bytes!=input.metadata()?.len() {return Err("Incomplete original".into());}
        items.push(json!({"sha256":format!("{:x}",hash.finalize()),"bytes":bytes,"chunks":chunks}));
    }
    Ok(Value::Array(items))
}

fn encoded(value: &Value) -> Result<Vec<u8>> {
    cbor::encode(&native_value(value)?, Default::default())
}

fn add_record(writer: &mut Writer, manifest: &mut RevisionManifest, id: SemanticId,
              mechanism: bool, ty: &str, payload: Value) -> Result<()> {
    let (table, name, kind) = if mechanism {("mechanisms","Mechanism",ChunkKind::MECHANISM)}
        else {("objects","Object",ChunkKind::OBJECT)};
    let row=json!({"id":id.to_string(),"kind":name,"type":ty,"payload":payload});
    let digest=writer.put(kind,&encoded(&row)?)?;
    let map=MerkleMap{root:manifest.semantic_roots.get(table).copied()};
    let next=map.insert(writer,&id.key(),digest)?;
    manifest.semantic_roots.insert(table.into(),next.root.ok_or("Absent record root")?);
    Ok(())
}

fn composition(defaults: &Value) -> Value {
    // A real, portable typed program. Call-time Knowledge takes precedence
    // over the edition's learned defaults. It has no effects or imports.
    json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
        "body":{"op":"record","fields":{"instructions":{"op":"merge","replace":true,
           "args":[{"op":"const","value":defaults},{"op":"input","path":"/knowledge"}]}}}})
}

fn evaluate(program:&Value, knowledge:&Value) -> Result<Value> {
    let cancel=AtomicBool::new(false);
    let mut budget=crate::operative::Budget::new(crate::operative::Limits::signed_construction(),&cancel);
    let input=json!({"knowledge":knowledge});
    let mut deny=|_:u32,_:&Value,_:u64,_:u64| -> Result<(Value,u64)> {
        Err("A composition cannot invoke an external operation".into())
    };
    let mut result=crate::native_program::execute(program,&input,&mut budget,&mut deny)?;
    if !result["instructions"].is_object() {return Err("Invalid Executable result".into());}
    Ok(result["instructions"].take())
}

pub(crate) fn apply(path:&Path, tool:&str, knowledge:&Value) -> Result<Value> {
    let source=open(path)?;
    let m=&source.manifest().manifest;
    if m.profile!=Some(Profile::parse(tool)?) || !matches!(m.profile,Some(Profile::Executable(_))) {
        return Err("Saved Executable belongs to another tool".into());
    }
    let export=m.exports.get(OPERATION).ok_or("Missing composition mechanism")?;
    let mechanism=record(&source,"mechanisms",export.object,ChunkKind::MECHANISM)?;
    let id=mechanism["payload"]["program"].as_str().ok_or("Missing composition")?.parse()?;
    let program=record(&source,"objects",id,ChunkKind::OBJECT)?;
    let defaults=fields(&source)?;
    if defaults["schema"]!=FORMAT || program["type"]!="owned:native-program" ||
        program["payload"]!=composition(&defaults) {
        return Err("The selected program does not implement this Knowledge format".into());
    }
    evaluate(&program["payload"],knowledge)
}

fn export(writer:&mut Writer, m:&mut RevisionManifest, name:&str, object:SemanticId, contract:&Value) -> Result<()> {
    let contract=writer.put(ChunkKind::NATIVE,&encoded(contract)?)?;
    // refresh_closures replaces this placeholder before a commit is possible.
    m.exports.insert(name.into(),Export{object,contract,closure:Digest::default(),
        policy:native_value(&json!({"scope":"private","publication":false}))?});
    Ok(())
}

fn publish_program(writer:&mut Writer, m:&mut RevisionManifest, data:&Value) -> Result<()> {
    let profile=m.exports.get(PROFILE).map(|v|v.object).unwrap_or(SemanticId::mint(m.namespace)?);
    let mechanism=m.exports.get(OPERATION).map(|v|v.object).unwrap_or(SemanticId::mint(m.namespace)?);
    let program_id=SemanticId::mint(m.namespace)?;
    let template:Value=serde_json::from_slice(include_bytes!("bootstrap_emitter.json"))?;
    let mut wasm=Vec::new();
    for index in 0..2 {
        let half=template["native.program"][index].as_str().ok_or("Missing native emitter")?;
        for bytes in half.as_bytes().chunks_exact(2) {
            wasm.push(u8::from_str_radix(std::str::from_utf8(bytes)?,16)?);
        }
        if index==0 {wasm.extend_from_slice(program_id.to_string().as_bytes());}
    }
    let body=writer.put(ChunkKind::NATIVE,&wasm)?;
    m.owned_roots.insert(body);
    let port=|key:&str|json!({"semantic_id":format!("asterion:production/{key}"),
        "native_type":format!("production:{key}"),"schema_revision":"asterion.native/1",
        "shape":[],"unit":null,"frame":null,"orientation":null,
        "range":{"lower":null,"upper":null},"statuses":["known","unknown","conflicted","inapplicable"]});
    let contract=json!({"id":"asterion.production.compose/1","version":1,"owner_revision":"self",
        "inputs":{"knowledge":port("knowledge")},"outputs":{"instructions":port("instructions")},
        "effects":[],"preconditions":[{"op":"present","value":{"path":"/knowledge"}}],
        "postconditions":[],"numeric_policy":"strict-reference-v1","fidelity":{},"reference_checks":[],
        "applicability":"owned-knowledge-production"});
    add_record(writer,m,program_id,false,"owned:native-program",composition(data))?;
    add_record(writer,m,mechanism,true,"owned:program-closure",json!({
        "contract":contract,"entry":"run","body":{"chunk":body.to_string(),"bytes":wasm.len(),"kind":6},
        "bodySha256":format!("{:x}",Sha256::digest(&wasm)),"abi":"asterion.native/1",
        "imports":["length","read","allocate","write","request"],"program":program_id.to_string(),
        "numericalPolicy":"strict-reference-v1","mode":"deterministic","origin":"asterion-developed",
        "effects":[]}))?;
    add_record(writer,m,profile,false,"asterion:profile",json!({
        "content":{"title":data["title"]},"data":{"knowledgeRun":data},
        "operations":{(OPERATION):mechanism.to_string()}}))?;
    export(writer,m,PROFILE,profile,&template["profileContract"])?;
    export(writer,m,OPERATION,mechanism,&contract)?;
    crate::native_construct::refresh_closures(writer,m,&AtomicBool::new(false))
}

fn update(target:&mut Value, changes:&Value) -> Result<()> {
    let dst=target.as_object_mut().ok_or("Invalid revision target")?;
    for (name,value) in changes.as_object().ok_or("Missing revision instructions")? {
        if matches!(name.as_str(),"originals"|"schema"|"baseRevision"|"signingKeyFile"|"path") {continue;}
        if value.is_null() {dst.remove(name);}
        else if value.is_object() && dst.get(name).is_some_and(Value::is_object) {
            update(dst.get_mut(name).ok_or("Missing revision field")?,value)?;
        } else {dst.insert(name.clone(),value.clone());}
    }
    Ok(())
}

/// Issue an immutable signed child. The app supplies an exact previously
/// saved file and the unlinked signer descriptor, never paths from a package.
pub(crate) fn issue(knowledge:&Value, originals:&[PathBuf], output:&Path, edition:&Value,
                    signer:&Path, base:Option<(&Path,&str)>) -> Result<String> {
    let mut seed=[0u8;32];
    let mut handle=File::open(signer)?;
    handle.read_exact(&mut seed)?;
    let key=SigningKey::from_bytes(&seed);
    seed.fill(0);
    if handle.read(&mut [0u8;1])?!=0 {return Err("Invalid publication identity".into());}
    let limits=ReadLimits::default();
    let mut keys=TrustedKeys::default();
    let name="edition.asterion";
    let target=output.join(name);
    let requested=knowledge["target"].as_str().or_else(||knowledge["derivative"].as_str());
    let (mut writer,mut manifest,mut data)=if let Some((parent,expected))=base {
        let previous=open(parent)?;
        let mut m=previous.manifest().manifest.clone();
        let data=fields(&previous)?;
        if previous.revision().to_string()!=expected || data["schema"]!=FORMAT ||
           requested.is_some_and(|s|Profile::parse(s).ok()!=m.profile) ||
           knowledge["baseRevision"].as_str().is_some_and(|id|id!=expected) {
            return Err("The revision instructions and the selected parent differ".into());
        }
        keys.keys.insert(m.namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
        keys.authorize(previous.manifest())?;
        let revision=previous.revision();
        m.parents=vec![revision];
        let mut copy=File::create_new(&target)?;
        std::io::copy(&mut File::open(parent)?,&mut copy)?;
        copy.sync_all()?;
        drop(copy);
        let writer=Writer::append(&target,limits,revision,|signed|keys.authorize(signed))?;
        (writer,m,data)
    } else {
        if knowledge["baseRevision"].is_string(){return Err("Choose the exact saved parent to revise".into());}
        let profile=Profile::parse(requested.or_else(||knowledge["sourceProfile"].as_str())
                                   .ok_or("Choose Knowledge that specifies the file type")?)?;
        if profile==Profile::Knowledge(7){return Err("Machine authority cannot be issued here".into());}
        let genesis=Genesis::new("Nexus File Creator",&key)?;
        keys.keys.insert(genesis.namespace,BTreeSet::from([genesis.key]));
        let mut writer=Writer::create(&target,limits)?;
        let root=writer.put(ChunkKind::AUTHORITY,&genesis.bytes()?)?;
        (writer,RevisionManifest::new(genesis.namespace,root,Some(profile))?,json!({}))
    };
    let before=data.clone();
    let profile=manifest.profile.ok_or("Missing profile")?;
    let changes=knowledge.get("changes").or_else(||knowledge.get("instructions")).filter(|v|v.is_object())
        .unwrap_or(knowledge);
    update(&mut data,changes)?;
    let map=data.as_object_mut().ok_or("Missing instructions")?;
    for key in ["target","derivative","sourceProfile","baseRevision","changes","schema","program"] {map.remove(key);}
    if let Profile::Executable(n)=profile {data["tool"]=json!(format!("E{n:02}"));}
    if let Some(tool)=data["tool"].as_str().map(str::to_owned) {
        if !matches!(Profile::parse(&tool)?,Profile::Executable(_)){return Err("Invalid tool binding".into());}
        // Learned values are used only for absent directives or earlier
        // learned defaults. Explicit values always remain under owner control.
        let mut learned=json!({});
        if let Some(defaults)=edition["defaults"][&tool].as_object(){
            for (key,value) in defaults {
                if value.is_number() && changes.get(key).is_none() &&
                    (data.get(key).is_none() || before["learnedDefaults"].get(key)==data.get(key)) {
                    data[key]=value.clone();
                    learned[key]=value.clone();
                }
            }
        }
        data["learnedDefaults"]=learned;
    }
    if !originals.is_empty(){data["originals"]=embed(&mut writer,originals)?;}
    if profile==Profile::Knowledge(6) {
        if !["frames","motion","keyframes","conditions","originals","tracks"].iter()
            .any(|k|data.get(*k).is_some_and(|v| v.as_array().is_some_and(|a|!a.is_empty()) || v.is_object())) {
            return Err("Motion Knowledge needs a digital sequence, trajectory or signed movement".into());
        }
        data["medium"]=json!("digital");
    }
    data["schema"]=json!(FORMAT);
    if data==before {return Err("No changed instructions or improved defaults for this edition".into());}
    publish_program(&mut writer,&mut manifest,&data)?;
    let namespace=manifest.namespace;
    let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key)?;
    let revision=signed.manifest.digest()?;
    writer.commit(signed,|s|keys.authorize(s),&AtomicBool::new(false))?;
    drop(writer);
    let reopened=open(&target)?;
    keys.authorize(reopened.manifest())?;
    if reopened.revision()!=revision || fields(&reopened)?!=data {
        return Err("Creator readback did not match the saved edition".into());
    }
    if let Profile::Executable(n)=profile {
        if apply(&target,&format!("E{n:02}"),&json!({}))?!=data {
            return Err("Executable readback did not reproduce its signed instructions".into());
        }
    }
    Ok(name.into())
}
