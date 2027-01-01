//! Host-only ordinary tasks. Trust in a Knowledge publisher authorizes opening
//! the package, not running an instruction on another tool. Both an independent
//! issuer and the actual current receiver owner must sign the exact statement.
use super::*;
use neutral::closure::Closure;

const DOMAIN: &str = "nexus-signed-task/1";
const RECEIVER_DOMAIN: &str = "nexus-receiver-task-approval/1";
const SCHEMA: &str = "nexus.signed-task/1";
const CONTRACT: &str = "nexus.signed-task-export/1";
const PIN: &[&str] = &["profile", "namespace", "revision", "sha256", "bytes", "manifestChunk"];

fn exact(value: &Value, fields: &[&str]) -> Result<()> {
    if !value.as_object().is_some_and(|v| v.len() == fields.len() &&
        fields.iter().all(|field| v.contains_key(*field))) {
        return Err("E_TYPE: exact signed task fields required".into());
    }
    Ok(())
}
fn digest(value: &Value, key: &str) -> Result<Digest> {
    let v = operative::field(value, key)?;
    let parsed = Digest::from_str(v)?;
    if parsed.to_string() != v { return Err("E_TYPE: canonical signed task digest".into()); }
    Ok(parsed)
}
fn neutral_equal(a:&Value,b:&Value)->bool{
    match (a,b){
        (Value::Array(a),Value::Array(b))=>a.len()==b.len()&&a.iter().zip(b).all(|(a,b)|neutral_equal(a,b)),
        (Value::Object(a),Value::Object(b))=>a.len()==b.len()&&a.iter().all(|(k,a)|b.get(k).is_some_and(|b|neutral_equal(a,b))),
        (Value::Number(a),Value::Number(b))=>a==b||match (a.as_i64(),b.as_i64()){
            (Some(i),None) if i.unsigned_abs()<=1<<53=>b.is_f64()&&b.as_f64()==Some(i as f64),
            (None,Some(i)) if i.unsigned_abs()<=1<<53=>a.is_f64()&&a.as_f64()==Some(i as f64),
            _=>false,
        },
        _=>a==b,
    }
}
fn namespace(value: &Value, key: &str) -> Result<NamespaceId> {
    let v = operative::field(value, key)?;
    let parsed = NamespaceId::from_str(v)?;
    if parsed.to_string() != v { return Err("E_TYPE: canonical signed task namespace".into()); }
    Ok(parsed)
}
fn uuid_shape(s:&str)->bool{
    s.len()==36&&s.bytes().enumerate().all(|(i,c)|
        if matches!(i,8|13|18|23){c==b'-'}else{c.is_ascii_digit()||matches!(c,b'a'..=b'f')})
}
fn project(value: &Value) -> Result<&str> {
    let s = value.as_str().ok_or("E_TYPE: exact signed task project")?;
    if !s.is_empty()&&!uuid_shape(s){return Err("E_TYPE: canonical signed task project".into());}
    Ok(s)
}
fn compatible(n: u8, role: &str) -> bool {
    match n {
        1|2|7=>matches!(role,"K01"|"K02"|"K03"|"K04"),
        3=>matches!(role,"K02"|"K03"|"K04"),
        4=>matches!(role,"K01"|"K02"|"K03"|"K04"|"K06"),
        5=>role=="K05",
        6|8=>role=="K01",
        9=>matches!(role,"K01"|"K02"|"K03"|"K04"|"K05"|"K06"),
        _=>false,
    }
}
fn source(v: &Value,n:u8)->Result<NamespaceId> {
    if !compatible(n,operative::field(v,"profile")?)||!v["bytes"].as_u64().is_some_and(|n|n>0){
        return Err("E_SCOPE: exact compatible Knowledge source required".into());
    }
    for field in ["revision","sha256","manifestChunk"]{digest(v,field)?;}
    namespace(v,"namespace")
}
fn text(v:&Value,max:usize)->Result<()> {
    let s=v.as_str().ok_or("E_TYPE: authored signed text required")?;
    if s.trim().is_empty()||s.len()>max||s.contains('\0'){return Err("E_TYPE: bounded authored task text required".into());}
    Ok(())
}
fn line(v:&Value,max:usize)->Result<()> {
    text(v,max)?;
    let s=v.as_str().ok_or("E_TYPE: exact signed line")?;
    if s.trim()!=s||s.chars().any(|c|c.is_control()||matches!(c,'\u{2028}'|'\u{2029}')){
        return Err("E_TYPE: signed line cannot be trimmed or split".into());
    }
    Ok(())
}
fn integer(v:&Value,min:u64,max:u64)->Result<()> {
    if !v.as_u64().is_some_and(|n|(min..=max).contains(&n)){
        return Err("E_SHAPE: whole signed audio clock required".into());
    }
    Ok(())
}
fn creator_originals(q:&Value,sources:&[Value],carrier:NamespaceId)->Result<()>{
    if !sources.is_empty(){
        return Err("E_SCOPE: File Creator task must use only signed embedded originals".into());
    }
    let derivative=operative::field(q,"derivative")?;
    let (minimum,paired)=match derivative{
        "K02"=>{exact(q,&["derivative","instruction","originals"])?;(6,true)},
        "K03"|"K04"=>{exact(q,&["derivative","instruction","originals"])?;(3,false)},
        "K05"=>{
            exact(q,&["derivative","instruction","originals","artist"])?;
            line(&q["artist"],1024)?;
            if operative::field(q,"artist")?.encode_utf16().count()>256{
                return Err("E_LIMIT: exact Artist attribution".into());
            }
            (6,true)
        },
        "K06"=>{
            exact(q,&["derivative","instruction","originals","fps"])?;
            integer(&q["fps"],1,240)?;
            (4,false)
        },
        _=>return Err("E_SCOPE: first Character and canonical issuance require their own approval".into()),
    };
    // The full signed instruction is retained and studied in actual
    // context windows. Native opening/read/work/memory grants constrain its
    // extent; neither UTF-16 character count nor an arbitrary demo limit
    // may discard a signed part of the task.
    let instruction=operative::field(q,"instruction")?;
    if instruction.is_empty()||instruction.trim()!=instruction||instruction.contains('\0'){
        return Err("E_TYPE: exact compatible Creator instruction required".into());
    }
    let originals=q["originals"].as_array().filter(|a|a.len()>=minimum&&(!paired||a.len()%2==0))
        .ok_or("E_SHAPE: incomplete signed Creator evidence sequence")?;
    let mut ids=BTreeSet::new();
    let mut fingerprints=BTreeSet::new();
    for original in originals{
        exact(original,&["object","sha256","bytes","mime"])?;
        let name=operative::field(original,"object")?;
        let id=SemanticId::from_str(name)?;
        let hash=digest(original,"sha256")?;
        let mime=operative::field(original,"mime")?;
        let expected=if derivative=="K05"{mime=="audio/wav"}else{
            matches!(mime,"image/png"|"image/jpeg"|"image/webp")
        };
        if id.namespace!=carrier||id.to_string()!=name||!expected||
            !original["bytes"].as_u64().is_some_and(|n|(1..=i64::MAX as u64).contains(&n))||
            !ids.insert(name)||!fingerprints.insert(hash){
            return Err("E_SCOPE: distinct exact compatible Creator originals must be embedded in the task carrier".into());
        }
    }
    Ok(())
}
fn check_resource(record:&Value,expected:&Value)->Result<()>{
    let data=&record["payload"];
    if record["kind"]!="Object"||record["type"]!="native:resource"||
        data["sha256"]!=expected["sha256"]||data["mime"]!=expected["mime"]||
        data["size"]!=expected["bytes"]||data["chunks"].as_array().is_none_or(Vec::is_empty){
        return Err("E_INTEGRITY: signed embedded original has changed".into());
    }
    Ok(())
}
fn typed(n:u8,q:&Value,sources:&[Value],carrier:NamespaceId)->Result<()> {
    match n{
        1|2=>{
            exact(q,&["instruction","width","height","seed"])?;
            text(&q["instruction"],16<<10)?;text(&q["seed"],256)?;
            let dimension=|key:&str|q[key].as_u64().filter(|n|*n>=16).ok_or("E_SHAPE: image task dimensions");
            if dimension("width")?.checked_mul(dimension("height")?).is_none_or(|n|n>i32::MAX as u64/4){
                return Err("E_SHAPE: image task exceeds RGBA addressing".into());
            }
        },
        3=>{
            exact(q,&["instruction","construction"])?;
            text(&q["instruction"],16<<10)?;text(&q["construction"],16<<10)?;
            if sources.len()>3||sources.iter().map(|row|row["profile"].as_str()).collect::<BTreeSet<_>>().len()!=sources.len(){
                return Err("E_SCOPE: one signed Geometry conditioning edition per role".into());
            }
        },
        // Animation's managed adapter validates the exact existing take shape.
        4=>{if !q.is_object(){return Err("E_TYPE: authored Animation task record".into());}},
        5=>{
            exact(q,&["instruction","score","bpm","beats","bars","seed"])?;
            text(&q["instruction"],16<<10)?;line(&q["seed"],256)?;
            if sources.len()>1||sources.first().is_some_and(|s|s["role"]!="conditioning"||s["profile"]!="K05"){
                return Err("E_SCOPE: one explicit exact independently retained Artist condition is allowed for Sound".into());
            }
            let score=q["score"].as_array().filter(|a|!a.is_empty())
                .ok_or("E_SHAPE: signed Sound score sections")?;
            for section in score{
                line(section,16<<10)?;
                if section.as_str().is_some_and(|s|s.contains('|')){
                    return Err("E_TYPE: exact fixed Sound section, not alternate notation".into());
                }
            }
            integer(&q["bpm"],1,i32::MAX as u64)?;integer(&q["beats"],1,i32::MAX as u64)?;integer(&q["bars"],1,i32::MAX as u64)?;
            if (score.len() as u64).checked_mul(q["bars"].as_u64().unwrap()).is_none_or(|n|n>i32::MAX as u64){return Err("E_SHAPE: signed score clock addressing".into());}
        },
        6=>{
            exact(q,&["phrases","pauseMs","seed"])?;
            integer(&q["pauseMs"],0,5000)?;line(&q["seed"],256)?;
            if sources.len()!=1||sources[0]["role"]!="voice-evidence"{
                return Err("E_SCOPE: one explicit exact independently retained Voice evidence file required".into());
            }
            let phrases=q["phrases"].as_array().filter(|a|!a.is_empty())
                .ok_or("E_SHAPE: explicit signed Voice phrase order")?;
            let mut extent=phrases.len()-1;
            for phrase in phrases{
                line(phrase,131072)?;
                extent=extent.checked_add(phrase.as_str().ok_or("E_TYPE: exact Voice phrase")?.len()).ok_or("E_LIMIT: signed Voice text extent")?;
                if extent>i32::MAX as usize{return Err("E_SHAPE: signed Voice text addressing".into());}
            }
        },
        7=>{
            if q.get("revisionOf").is_some()||q.get("section").is_some(){
                // The verified request can name only the exact saved E07
                // output locator and one passage, never a path or a draft.
                exact(q,&["instruction","revisionOf","section"])?;
                text(&q["instruction"],16<<10)?;
                let prior=&q["revisionOf"];
                exact(prior,&["id","file","bytes","sha256"])?;
                if !uuid_shape(operative::field(prior,"id")?)||prior["file"]!="output-0.txt"||
                    !prior["bytes"].as_u64().is_some_and(|n|(1..=i64::MAX as u64).contains(&n))||
                    !q["section"].as_u64().is_some_and(|n|(1..=i32::MAX as u64).contains(&n)){
                    return Err("E_SCOPE: exact retained Writing output and one section are required".into());
                }
                digest(prior,"sha256")?;
            }else{
                exact(q,&["instruction","continuations"])?;
                text(&q["instruction"],16<<10)?;
                for item in q["continuations"].as_array().ok_or("E_TYPE: exact continuation order")?{text(item,16<<10)?;}
            }
        },
        8=>{
            exact(q,&["instruction","original"])?;text(&q["instruction"],16<<10)?;
            let original=&q["original"];
            exact(original,&["object","sha256","bytes","mime"])?;
            let name=operative::field(original,"object")?;
            let id=SemanticId::from_str(name)?;
            digest(original,"sha256")?;
            if !sources.is_empty()||id.namespace!=carrier||id.to_string()!=name||
                !original["bytes"].as_u64().is_some_and(|n|n>0)||
                !matches!(original["mime"].as_str(),Some("image/png"|"image/jpeg"|"image/webp")){
                return Err("E_SCOPE: signed Identification requires one exact image embedded in its K01 carrier".into());
            }
        },
        9=>creator_originals(q,sources,carrier)?,
        _=>return Err("E_SCOPE: no ordinary task contract for this tool".into()),
    }
    Ok(())
}
fn authorizations(s:&NativeSession,carrier:&PackageSnapshot,body:&Value,payload:&Value,b:&mut Budget<'_>)->Result<String>{
    let issuer=namespace(body,"issuer")?;
    let publisher=carrier.reader.manifest().manifest.namespace;
    let receiver=s.source.reader.manifest().manifest.namespace;
    let proof=&payload["proof"];
    let receiver_proof=&payload["receiverApproval"];
    for proof in [proof,receiver_proof]{exact(proof,&["publicKey","signature"])?;}
    let key=decode_hex::<32>(operative::field(proof,"publicKey")?)?;
    let owner_key=decode_hex::<32>(operative::field(receiver_proof,"publicKey")?)?;
    let epoch=body["epoch"].as_u64().ok_or("E_TYPE: signed task issuer epoch")?;
    let start=body["notBefore"].as_u64().ok_or("E_TYPE: task validity start")?;
    let end=body["expiresAt"].as_u64().ok_or("E_TYPE: task validity end")?;
    let receiver_signatures=&s.source.reader.manifest().signatures;
    if issuer==publisher||issuer==receiver||key==owner_key||
        s.trust.keys.get(&publisher).is_some_and(|keys|keys.contains(&key))||
        s.trust.keys.get(&receiver).is_some_and(|keys|keys.contains(&key))||
        receiver_signatures.iter().any(|signer|signer.key==key)||
        carrier.reader.manifest().signatures.iter().any(|signer|signer.key==key)||
        epoch<s.trust.minimum_epoch.get(&issuer).copied().unwrap_or_default()||!(start<=s.now&&s.now<end){
        return Err("E_AUTHORITY: independent current task issuer required".into());
    }
    if !receiver_signatures.iter().any(|signer|signer.key==owner_key){
        return Err("E_AUTHORITY: exact task lacks its receiver owner's countersignature".into());
    }
    b.charge(6_400_000,0)?;
    let statement=verify_statement(&s.trust,&issuer.to_string(),DOMAIN,body,proof)?;
    b.charge(6_400_000,0)?;
    verify_statement(&s.trust,s.source.namespace(),RECEIVER_DOMAIN,body,receiver_proof)?;
    Ok(statement)
}
struct Admitted {
    carrier:PackageSnapshot,
    response:Value,
}
impl NativeSession {
    pub(super) fn nexus_signed_task(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.admit_signed_task(q,b).map(|admitted|admitted.response)
    }

    fn admit_signed_task(&self,q:&Value,b:&mut Budget<'_>)->Result<Admitted>{
        let fields=q.as_object().ok_or("E_TYPE: signed task host request")?;
        if fields.keys().any(|k|!matches!(k.as_str(),"method"|"expected"|"project"|"carrier"|"budget"))||
            q["method"]!="nexusSignedTask"||!self.compute||self.edit||self.output_only||
            self.source.reader.authority()!=AuthorityState::Authorized||q["expected"]!=self.source.revision(){
            return Err("E_PERMISSION: current signed read-only receiver is required".into());
        }
        let receiver=&self.source.reader.manifest().manifest;
        let Some(Profile::Executable(n @ (1..=9)))=receiver.profile else {
            return Err("E_SCOPE: receiver has no ordinary signed task contract".into());
        };
        let receiver_sha=self.source.reader.preserved_sha256().ok_or("E_PERMISSION: preserved receiver required")?;
        let project_id=project(&q["project"])?;
        let carrier=&q["carrier"];
        exact(carrier,&["path","profile","namespace","revision","sha256","bytes","manifestChunk"])?;
        let carrier_ns=source(carrier,n)?;
        if carrier_ns==receiver.namespace{return Err("E_SCOPE: task Knowledge and receiver are distinct".into());}
        let carrier_role=operative::field(carrier,"profile")?;
        let path=Path::new(operative::field(carrier,"path")?);
        if !path.is_absolute()||path.canonicalize()?.as_path()!=path||!std::fs::symlink_metadata(path)?.is_file(){
            return Err("E_PATH: held private task Knowledge file required".into());
        }
        let memory=self.available_memory()?.min(b.limits.memory_bytes);
        let opening=memory/2;
        let revision=digest(carrier,"revision")?;let sha=digest(carrier,"sha256")?;
        let reader=b.with_memory_cap(opening,|b|
            crate::native_open::reader_preserved(path,edit::read_limits(opening)?,revision,sha,&self.trust,b))?;
        let manifest=&reader.manifest().manifest;
        if manifest.namespace!=carrier_ns||manifest.profile!=Some(Profile::parse(carrier_role)?)||
            reader.commit().manifest_digest!=digest(carrier,"manifestChunk")?||
            reader.recovery().physical_bytes!=carrier["bytes"].as_u64().ok_or("E_TYPE: carrier extent")?{
            return Err("E_BINDING: exact signed task Knowledge changed".into());
        }
        let role=format!("nexus.task.e{n:02}/1");
        let export=manifest.exports.get(&role).cloned().ok_or("E_UNAVAILABLE: no approved task export for this tool")?;
        let object=export.object.to_string();
        let contract=neutral::cbor::encode(&native_value(&json!({"schema":CONTRACT,"operation":role}))?,Default::default())?;
        if export.contract!=Digest::chunk(ChunkKind::NATIVE,&contract)||
            export.policy!=native_value(&json!({"method":"nexusSignedTask","purpose":"run"}))?{
            return Err("E_BINDING: signed task export contract changed".into());
        }
        let available=memory.checked_sub(reader.resident_bytes()?).filter(|m|*m>=65536)
            .ok_or("E_RESOURCE_EXHAUSTED: signed task residency")?;
        let snapshot=PackageSnapshot::new(Arc::new(reader));
        let response=b.with_memory_cap(available,|b|{
            let contract_ref=snapshot.reader.reference(export.contract)?;
            if contract_ref.kind!=ChunkKind::NATIVE||contract_ref.raw_bytes!=contract.len()as u64 {
                return Err("E_INTEGRITY: signed task contract bytes are unavailable".into());
            }
            b.charge(contract_ref.raw_bytes.saturating_mul(16),contract_ref.raw_bytes)?;
            let chunk=snapshot.reader.get_bounded(contract_ref.digest,available/2,b.cancellation())?;
            contract_ref.verify(&chunk)?;
            if chunk.bytes!=contract{return Err("E_INTEGRITY: signed task contract bytes changed".into());}
            let reference=snapshot.reader.reference(export.closure)?;
            let index=snapshot.index("objects");
            let hash={
                let cancel=b.cancellation();
                let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;
                let store=snapshot.reader.checked(|ref_|{
                    b.charge(ref_.raw_bytes.div_ceil(64)+1,ref_.raw_bytes)?;
                    Ok(available/2)
                },cancel);
                snapshot.reader.verify_semantic_index("objects",&store,maximum,usize::try_from(available/2)?,cancel)?;
                index.get(&store,&export.object.key())?.ok_or("E_INTEGRITY: task absent from committed semantic index")?
            };
            let record_reference=snapshot.reader.reference(hash)?;
            if reference.kind!=ChunkKind::CLOSURE||reference.raw_bytes>available/8||
                record_reference.kind!=ChunkKind::OBJECT||record_reference.raw_bytes>available/8{
                return Err("E_RESOURCE_EXHAUSTED: bounded signed task/closure".into());
            }
            b.charge(reference.raw_bytes.saturating_mul(16),reference.raw_bytes)?;
            let chunk=snapshot.reader.get_bounded(reference.digest,available/2,b.cancellation())?;
            reference.verify(&chunk)?;
            let closure=Closure::from_bytes_bounded(&chunk.bytes,available/2)?;
            if closure.operation!=role||!closure.roots.iter().any(|edge|edge.target.digest==hash&&
                edge.target.kind==ChunkKind::OBJECT&&edge.scope==role&&edge.class==neutral::identity::DependencyClass::Operative){
                return Err("E_INTEGRITY: exact task absent from signed operation closure".into());
            }
            let creator_roots=if n==9{
                closure.roots.iter().filter(|edge|edge.target.kind==ChunkKind::OBJECT&&
                    edge.scope==role&&edge.class==neutral::identity::DependencyClass::Operative)
                    .map(|edge|edge.target.digest).collect::<BTreeSet<_>>()
            }else{BTreeSet::new()};
            drop(closure);drop(chunk);
            let record=snapshot.decode_record(ChunkKind::OBJECT,&object,hash,b)?;
            if record["kind"]!="Object"||record["type"]!="nexus:signed-task"{
                return Err("E_TYPE: ordinary signed task object required".into());
            }
            let payload=&record["payload"];let body=&payload["body"];
            b.charge(crate::native_program::value_bytes(payload,available/8,0)?.saturating_mul(16),0)?;
            exact(payload,&["body","proof","receiverApproval"])?;
            exact(body,&["schema","purpose","issuer","epoch","notBefore","expiresAt","carrier","receiver","project","sources","request"])?;
            if body["schema"]!=SCHEMA||body["purpose"]!="run"||body["project"]!=project_id||
                body["carrier"]!=json!({"profile":carrier_role,"namespace":snapshot.namespace(),"object":object})||
                body["receiver"]!=json!({"profile":format!("E{n:02}"),"namespace":self.source.namespace(),
                    "revision":self.source.revision(),"sha256":receiver_sha.to_string()}){
                return Err("E_BINDING: signed task is not approved for this exact receiver, project and Knowledge".into());
            }
            let entries=body["sources"].as_array().filter(|a|a.len()<=256).ok_or("E_TYPE: exact source order")?;
            let mut seen=BTreeSet::from([carrier_ns,receiver.namespace]);
            for entry in entries {
                b.branch()?;
                exact(entry,&["role","profile","namespace","revision","sha256","bytes","manifestChunk"])?;
                let role=if n==6{"voice-evidence"}else{"conditioning"};
                if entry["role"]!=role||!seen.insert(source(entry,n)?){
                    return Err("E_SCOPE: incompatible or ambiguous signed task source".into());
                }
            }
            typed(n,&body["request"],entries,carrier_ns)?;
            let fingerprint=authorizations(self,&snapshot,body,payload,b)?;
            if n==8 {
                let original=&body["request"]["original"];
                let source=snapshot.record("objects",operative::field(original,"object")?,b)?
                    .ok_or("E_INTEGRITY: signed Identification original is unavailable")?;
                check_resource(&source,original)?;
            }else if n==9{
                // The selected Knowledge must commit each original to this
                // exact operation, not merely mention a loose resource ID.
                let originals=body["request"]["originals"].as_array().ok_or("E_TYPE: exact Creator originals")?;
                for original in originals{
                    b.branch()?;
                    let name=operative::field(original,"object")?;
                    let id=SemanticId::from_str(name)?;
                    let hash={
                        let cancel=b.cancellation();
                        let store=snapshot.reader.checked(|ref_|{
                            b.charge(ref_.raw_bytes.div_ceil(64)+1,ref_.raw_bytes)?;
                            Ok(available/2)
                        },cancel);
                        index.get(&store,&id.key())?.ok_or("E_INTEGRITY: signed Creator original absent")?
                    };
                    if !creator_roots.contains(&hash){
                        return Err("E_INTEGRITY: signed Creator original absent from the operation closure".into());
                    }
                    let source=snapshot.decode_record(ChunkKind::OBJECT,name,hash,b)?;
                    check_resource(&source,original)?;
                }
            }
            b.check()?;
            let pin=Value::Object(PIN.iter().map(|name|((*name).into(),carrier[*name].clone())).collect());
            let response=json!({"schema":"nexus.signed-task-readback/1","carrier":pin,
                "task":object,"taskDigest":fingerprint,"body":body});
            b.output(&response)?;
            Ok(response)
        })?;
        Ok(Admitted{carrier:snapshot,response})
    }

    /// Reopen the actual signed Knowledge revisions named by Geometry's
    /// task. A host supplies held paths, never model coefficients or operators.
    fn signed_geometry_rules(&self, entries:&[Value], locations:&Value, b:&mut Budget<'_>, cancel:&Arc<AtomicBool>)->Result<Value>{
        if entries.is_empty()&&locations.is_null(){return Ok(json!([]));}
        let locations=locations.as_array().filter(|v|v.len()==entries.len())
            .ok_or("E_SCOPE: every signed Geometry source needs one exact held file")?;
        let mut rules=BTreeMap::<String,Value>::new();
        let mut parents=Vec::new();
        let memory=self.available_memory()?.min(b.limits.memory_bytes);
        let mut retained=0u64;
        for (entry,location) in entries.iter().zip(locations){
            b.branch()?;
            exact(location,&["namespace","path"])?;
            if location["namespace"]!=entry["namespace"]{
                return Err("E_BINDING: signed Geometry source order changed".into());
            }
            let path=Path::new(operative::field(location,"path")?);
            if !path.is_absolute()||path.canonicalize()?.as_path()!=path||!std::fs::symlink_metadata(path)?.is_file(){
                return Err("E_PATH: held signed Geometry source file required".into());
            }
            let remaining=memory.checked_sub(retained).filter(|n|*n>=65536)
                .ok_or("E_RESOURCE_EXHAUSTED: signed Geometry sources")?;
            let opening=remaining/2;
            let source_ns=namespace(entry,"namespace")?;
            let revision=digest(entry,"revision")?;let sha=digest(entry,"sha256")?;
            let reader=b.with_memory_cap(opening,|b|crate::native_open::reader_preserved(
                path,edit::read_limits(opening)?,revision,sha,&self.trust,b))?;
            let profile=operative::field(entry,"profile")?;
            let model_kind=match profile{"K02"=>"Affine","K03"=>"Layout","K04"=>"Tone",
                _=>return Err("E_SCOPE: Geometry Knowledge kind".into())};
            let manifest=&reader.manifest().manifest;
            if manifest.namespace!=source_ns||manifest.profile!=Some(Profile::parse(profile)?)||
                reader.commit().manifest_digest!=digest(entry,"manifestChunk")?||
                reader.recovery().physical_bytes!=entry["bytes"].as_u64().ok_or("E_TYPE: signed Geometry source extent")?{
                return Err("E_BINDING: exact signed Geometry source changed".into());
            }
            let child_memory=remaining.checked_sub(reader.resident_bytes()?).filter(|n|*n>=65536)
                .ok_or("E_RESOURCE_EXHAUSTED: signed Geometry source residency")?;
            let mut child=self.retained_output_session(Arc::new(reader));
            child.path=path.to_path_buf();
            child.compute=true;
            child.output_only=false;
            let manifest=&child.source.reader.manifest().manifest;
            let root=manifest.exports.get("asterion.profile").ok_or("E_INTEGRITY: Geometry Knowledge root")?.object.to_string();
            let export=manifest.exports.get("visual.condition").ok_or("E_UNAVAILABLE: actual Geometry Knowledge condition")?.object.to_string();
            let (mut rule,dependencies)=b.with_memory_cap(child_memory,|b|{
                let profile=child.source.record("objects",&root,b)?.ok_or("E_INTEGRITY: signed visual Knowledge profile")?;
                let study=&profile["payload"]["data"]["visualStudy"];
                if profile["type"]!="asterion:profile"||study["schema"]!="asterion.visual-transfer/1"||
                    profile["payload"]["operations"]["visual.condition"]!=export{
                    return Err("E_INTEGRITY: signed Geometry source has no operative visual study".into());
                }
                let embedded=study["parents"].as_array().filter(|v|v.len()==manifest.dependencies.len())
                    .ok_or("E_DEPENDENCY: exact signed Geometry parent roster")?;
                for parent in embedded{
                    let n=namespace(parent,"namespace")?;let rev=digest(parent,"revision")?;let chunk=digest(parent,"manifestChunk")?;
                    let exact=entries.iter().find(|e|e["namespace"]==parent["namespace"]).ok_or("E_DEPENDENCY: sign every Geometry parent in the task")?;
                    let policy=native_value(&json!({"embeddedVisualRule":true,"sha256":parent["sha256"],"profile":parent["profile"]}))?;
                    if ["sha256","profile","revision","manifestChunk"].iter().any(|k|exact[*k]!=parent[*k])||
                        !manifest.dependencies.iter().any(|pin|pin.namespace==n&&pin.revision==rev&&pin.manifest_chunk==chunk&&
                            pin.class==neutral::identity::DependencyClass::Optional&&pin.policy==policy){
                        return Err("E_DEPENDENCY: signed Geometry parent pin changed".into());
                    }
                }
                if embedded.iter().map(|p|p["namespace"].as_str()).collect::<BTreeSet<_>>().len()!=embedded.len(){
                    return Err("E_DEPENDENCY: repeated signed Geometry parent".into());
                }
                let mut reply=child.invoke_metered(&json!({"operation":"visual.condition","revision":child.source.revision(),
                    "inputs":{"strength":1}}),b,cancel.clone())?;
                if reply["namespace"]!=child.source.namespace()||reply["revision"]!=child.source.revision()||
                    reply["mechanism"]!=export||reply["validatedPure"]!=true||
                    !reply["dependencies"].as_array().is_some_and(Vec::is_empty)||
                    !reply["productions"].as_array().is_some_and(Vec::is_empty){
                    return Err("E_INTEGRITY: exact signed Geometry source did not return a pure native condition".into());
                }
                let rule=std::mem::take(&mut reply["result"]["condition"]);
                Ok((rule,embedded.clone()))
            })?;
            let fields=rule.as_object_mut().ok_or("E_TYPE: actual signed Geometry condition")?;
            if fields.get("strength").and_then(Value::as_f64)!=Some(1.)||
                fields.get("model").and_then(|v|v["kind"].as_str())!=Some(model_kind){
                return Err("E_TYPE: compatible signed Geometry condition required".into());
            }
            for field in ["profile","namespace","revision","sha256","manifestChunk"]{
                fields.insert(field.into(),entry[field].clone());
            }
            drop(child);
            let children=Value::Array(dependencies);
            let held=crate::native_program::value_bytes(&rule,memory,0)?.checked_add(
                crate::native_program::value_bytes(&children,memory,0)?).ok_or("E_LIMIT: signed Geometry conditions")?;
            b.charge(held.div_ceil(16),0)?;
            retained=retained.checked_add(held.saturating_mul(4))
                .filter(|n|*n<=memory/2).ok_or("E_RESOURCE_EXHAUSTED: signed Geometry conditions")?;
            parents.push((profile.to_owned(),children));
            if rules.insert(profile.to_owned(),rule).is_some(){
                return Err("E_SCOPE: one resolved Knowledge revision per Geometry role".into());
            }
        }
        // Compare the embedded operator to the independently reopened
        // parent, not just its hash label. Lower roles follow the same stable
        // order as the existing Geometry context.
        let order=["K03","K04","K02"];
        for (owner,rows) in parents{
            let rank=order.iter().position(|p|*p==owner).ok_or("E_SCOPE: Geometry owner role")?;
            for parent in rows.as_array().ok_or("E_TYPE: signed Geometry dependencies")?{
                let profile=operative::field(parent,"profile")?;
                let earlier=order[..rank].contains(&profile);
                let actual=rules.get(profile).ok_or("E_DEPENDENCY: signed Geometry parent missing")?;
                if !earlier||["strength","model","structure","proportions","relations"].iter().any(|key|
                    !neutral_equal(&actual[*key],&parent[*key])){
                    return Err("E_DEPENDENCY: embedded Geometry condition differs from its reopened parent".into());
                }
            }
        }
        Ok(Value::Array(order.iter().filter_map(|role|rules.remove(*role)).collect()))
    }

    /// The signed task supplies both exact native Geometry instructions and
    /// all conditioning editions. No edit, interchange or seed is inferred.
    pub(super) fn run_nexus_signed_geometry(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(3))||
            !q.as_object().is_some_and(|p|p.keys().all(|k|matches!(k.as_str(),
                "method"|"expected"|"project"|"carrier"|"taskDigest"|"sourceFiles"|"budget"))){
            return Err("E_SCOPE: exact signed Geometry task".into());
        }
        let expected=digest(q,"taskDigest")?;
        let read=json!({"method":"nexusSignedTask","expected":q["expected"],"project":q["project"],"carrier":q["carrier"]});
        let Admitted{carrier,response}=self.admit_signed_task(&read,b)?;
        drop(carrier);
        if response["taskDigest"]!=expected.to_string(){
            return Err("E_SCOPE: signed Geometry task changed".into());
        }
        let entries=response["body"]["sources"].as_array().ok_or("E_TYPE: signed Geometry sources")?;
        let request=&response["body"]["request"];
        let identity=json!({"schema":"nexus.retained-signed-task/1","task":response["task"],
            "taskDigest":response["taskDigest"],"carrier":response["carrier"],"receiver":response["body"]["receiver"],
            "project":response["body"]["project"],"issuer":response["body"]["issuer"],"sources":response["body"]["sources"]});
        let copy=crate::native_program::value_bytes(&response,b.limits.memory_bytes,0)?;
        let working=b.limits.memory_bytes.checked_sub(copy.checked_mul(4).ok_or("E_LIMIT: retained Geometry task")?)
            .ok_or("E_RESOURCE_EXHAUSTED: signed Geometry instructions")?;
        let mut result=b.with_memory_cap(working,|b| -> Result<Value> {
            let rules=self.signed_geometry_rules(entries,&q["sourceFiles"],b,&cancel)?;
            let knowledge=operative::digest_metered("nexus-signed-geometry-knowledge/1",&rules,&mut |n|b.charge(n,0))?;
            let production=json!({"method":"nativeMeasuredGeometry","profile":"E03","expected":q["expected"],
                "producerSha256":response["body"]["receiver"]["sha256"],"namespace":self.source.namespace(),
                "rules":rules,"case":{"brief":request["instruction"],"argument":request["construction"]}});
            let mut output=self.measured_geometry(&production,b,cancel)?;
            output["signedKnowledgeDigest"]=json!(knowledge);
            Ok(output)
        })?;
        b.check()?;
        let now=if self.live_clock{std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()}else{self.now};
        if !response["body"]["expiresAt"].as_u64().is_some_and(|end|now<end){
            return Err("E_AUTHORITY: signed Geometry approval expired before output delivery".into());
        }
        b.output(&identity)?;
        result["signedTask"]=identity;
        Ok(result)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use neutral::{closure::Edge,identity::{DependencyClass,Export,Genesis,RevisionManifest}};
    use ed25519_dalek::{Signer,SigningKey};
    use sha2::{Digest as HashDigest,Sha256};

    fn new_signer()->Result<SigningKey>{
        let mut bytes=[0u8;32];
        getrandom::fill(&mut bytes).map_err(|error|format!("fixture entropy: {error}"))?;
        Ok(SigningKey::from_bytes(&bytes))
    }
    fn hex(bytes:&[u8])->String{bytes.iter().map(|b|format!("{b:02x}")).collect()}
    fn sign(domain:&str,body:&Value,key:&SigningKey)->Result<Value>{
        let digest=operative::digest(domain,body)?;
        Ok(json!({"publicKey":hex(&key.verifying_key().to_bytes()),
            "signature":hex(&key.sign(digest.as_bytes()).to_bytes())}))
    }
    fn issue(path:&Path,role:Profile,namespace:NamespaceId,key:&SigningKey,trust:&TrustedKeys,
             task:Option<(&str,&SemanticId,Value)>,resource:Option<(&SemanticId,&[u8])>)->Result<Value>{
        let resources=resource.into_iter().map(|(id,bytes)|(id,bytes,"image/png",true)).collect::<Vec<_>>();
        issue_with_resources(path,role,namespace,key,trust,task,&resources)
    }
    fn issue_with_resources(path:&Path,role:Profile,namespace:NamespaceId,key:&SigningKey,trust:&TrustedKeys,
             task:Option<(&str,&SemanticId,Value)>,resources:&[(&SemanticId,&[u8],&str,bool)])->Result<Value>{
        let mut writer=Writer::create(path,ReadLimits::default())?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(namespace,"ephemeral native task test",key)?.bytes()?)?;
        let mut manifest=RevisionManifest::new(namespace,genesis,Some(role))?;
        if let Some((name,id,payload))=task {
            let record=json!({"id":id.to_string(),"kind":"Object","type":"nexus:signed-task","payload":payload});
            let bytes=neutral::cbor::encode(&native_value(&record)?,Default::default())?;
            let object=writer.put(ChunkKind::OBJECT,&bytes)?;
            let mut table=MerkleMap{root:None}.insert(&mut writer,&id.key(),object)?;
            let mut roots=vec![Edge{target:ChunkRef{digest:object,kind:ChunkKind::OBJECT,raw_bytes:bytes.len()as u64},
                class:DependencyClass::Operative,scope:name.into()}];
            for &(original,data,mime,rooted) in resources {
                let blob=writer.put(ChunkKind::NATIVE,data)?;
                let record=json!({"id":original.to_string(),"kind":"Object","type":"native:resource",
                    "payload":{"size":data.len(),"sha256":hex(&Sha256::digest(data)),"mime":mime,
                        "chunks":[{"chunk":blob.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":data.len()}]}});
                let raw=neutral::cbor::encode(&native_value(&record)?,Default::default())?;
                let record_hash=writer.put(ChunkKind::OBJECT,&raw)?;
                table=table.insert(&mut writer,&original.key(),record_hash)?;
                if rooted{
                    roots.push(Edge{target:ChunkRef{digest:record_hash,kind:ChunkKind::OBJECT,raw_bytes:raw.len()as u64},
                        class:DependencyClass::Operative,scope:name.into()});
                }
            }
            manifest.semantic_roots.insert("objects".into(),table.root.ok_or("fixture task index")?);
            let wire=neutral::cbor::encode(&native_value(&json!({"schema":CONTRACT,"operation":name}))?,Default::default())?;
            let contract=writer.put(ChunkKind::NATIVE,&wire)?;
            let closure=writer.put(ChunkKind::CLOSURE,&Closure{operation:name.into(),roots}.bytes()?)?;
            let policy=native_value(&json!({"method":"nexusSignedTask","purpose":"run"}))?;
            manifest.exports.insert(name.into(),Export{object:id.clone(),contract,closure,policy});
        }
        let rev=manifest.digest()?;
        let signed=SignedManifest::sign(manifest,AuthorityScope::publication(namespace,1),key)?;
        let commit=writer.commit(signed,|m|trust.authorize(m),&AtomicBool::new(false))?;
        drop(writer);
        let wire=std::fs::read(path)?;
        Ok(json!({"path":path,"profile":role.to_string(),"namespace":namespace.to_string(),"revision":rev.to_string(),
            "sha256":hex(&Sha256::digest(&wire)),"bytes":wire.len(),"manifestChunk":commit.manifest_digest.to_string()}))
    }

    #[test]
    fn e09_requires_current_dual_approval_for_exact_embedded_creator_originals()->Result<()>{
        let dir=tempfile::tempdir()?;
        let base=dir.path().canonicalize()?;
        let (receiver,carrier,issuer)=(NamespaceId::mint()?,NamespaceId::mint()?,NamespaceId::mint()?);
        let (runtime,author,reviewer)=(new_signer()?,new_signer()?,new_signer()?);
        let mut trust=TrustedKeys::default();
        for (ns,signer) in [(receiver,&runtime),(carrier,&author),(issuer,&reviewer)]{
            trust.keys.insert(ns,BTreeSet::from([signer.verifying_key().to_bytes()]));
        }
        let receiver_path=base.join("creator.asterion");
        let e=issue(&receiver_path,Profile::Executable(9),receiver,&runtime,&trust,None,None)?;
        let task=SemanticId::mint(carrier)?;
        let ids=[SemanticId::mint(carrier)?,SemanticId::mint(carrier)?,SemanticId::mint(carrier)?];
        let raw:[&[u8];3]=[b"test source one",b"test source two",b"test source three"];
        let originals=ids.iter().zip(raw).map(|(id,bytes)|json!({
            "object":id.to_string(),"bytes":bytes.len(),"mime":"image/png","sha256":hex(&Sha256::digest(bytes))
        })).collect::<Vec<_>>();
        let mut resources=ids.iter().zip(raw).map(|(id,bytes)|(id,bytes,"image/png",true)).collect::<Vec<_>>();
        let project="776a5d34-dd0f-46a1-a833-8c515f75573c";
        let auth=json!({"schema":SCHEMA,"purpose":"run","issuer":issuer.to_string(),"epoch":2,
            "notBefore":10,"expiresAt":20,"carrier":{"profile":"K03","namespace":carrier.to_string(),
                "object":task.to_string()},"receiver":{"profile":"E09","namespace":e["namespace"],
                "revision":e["revision"],"sha256":e["sha256"]},"project":project,"sources":[],
            "request":{"derivative":"K03","instruction":"Use these exact compositions","originals":originals}});
        let signed=|body:&Value|->Result<Value>{Ok(json!({"body":body,
            "proof":sign(DOMAIN,body,&reviewer)?,"receiverApproval":sign(RECEIVER_DOMAIN,body,&runtime)?}))};
        let operation="nexus.task.e09/1";
        let path=base.join("knowledge.asterion");
        let pin=issue_with_resources(&path,Profile::Knowledge(3),carrier,&author,&trust,
            Some((operation,&task,signed(&auth)?)),&resources)?;
        let options=json!({"trustedKeys":{receiver.to_string():[hex(&runtime.verifying_key().to_bytes())],
            carrier.to_string():[hex(&author.verifying_key().to_bytes())],
            issuer.to_string():[hex(&reviewer.verifying_key().to_bytes())]},
            "compute":true,"edit":false,"revision":e["revision"],"preservedBaselineSha256":e["sha256"],
            "observedTime":15,"minimumEpochs":{issuer.to_string():2}});
        let q=json!({"method":"nexusSignedTask","expected":e["revision"],"project":project,"carrier":pin});
        let mut session=NativeSession::open(&receiver_path,&options)?;
        let cancel=Arc::new(AtomicBool::new(false));
        let result=session.request(&q,cancel.clone())?;
        assert_eq!(result["body"],auth);
        assert!(result["carrier"].get("path").is_none());

        // Reissuing the carrier without an operative closure edge does not
        // change its namespace or approvals, but cannot supply that input.
        resources[1].3=false;
        let without_root=issue_with_resources(&base.join("unrooted.asterion"),Profile::Knowledge(3),
            carrier,&author,&trust,Some((operation,&task,signed(&auth)?)),&resources)?;
        let mut changed=q.clone();changed["carrier"]=without_root;
        assert!(session.request(&changed,cancel.clone()).unwrap_err().to_string().contains("operation closure"));
        resources[1].3=true;

        let mut payload=signed(&auth)?;
        payload["receiverApproval"]=sign(DOMAIN,&auth,&runtime)?;
        let wrong_approval=issue_with_resources(&base.join("incorrect-approval.asterion"),Profile::Knowledge(3),
            carrier,&author,&trust,Some((operation,&task,payload)),&resources)?;
        let mut changed=q.clone();changed["carrier"]=wrong_approval;
        assert!(session.request(&changed,cancel.clone()).is_err());
        let mut replaced=auth.clone();replaced["request"]["originals"][1]["sha256"]=json!("a".repeat(64));
        let wrong_body=issue_with_resources(&base.join("wrong-original.asterion"),Profile::Knowledge(3),
            carrier,&author,&trust,Some((operation,&task,signed(&replaced)?)),&resources)?;
        let mut changed=q.clone();changed["carrier"]=wrong_body;
        assert!(session.request(&changed,cancel.clone()).unwrap_err().to_string().contains("original has changed"));
        let mut expired=options.clone();expired["observedTime"]=json!(20);
        assert!(NativeSession::open(&receiver_path,&expired)?.request(&q,cancel.clone()).is_err());
        for derivative in ["K01","K07","E09"]{
            let mut r=auth["request"].clone();
            r["derivative"]=json!(derivative);
            assert!(typed(9,&r,&[],carrier).is_err());
        }
        Ok(())
    }

    #[test]
    fn exact_e07_revision_shape_rejects_missing_or_substituted_prior_passage()->Result<()>{
        let owner=NamespaceId::mint()?;
        let exact=json!({"instruction":"Correct one passage","section":2,
            "revisionOf":{"id":"a0000000-0000-3000-8000-000000000103","file":"output-0.txt",
                "bytes":9007199254740993u64,"sha256":"f".repeat(64)}});
        assert!(typed(7,&exact,&[],owner).is_ok());
        assert!(typed(7,&json!({"instruction":"Compose as before","continuations":[]}),&[],owner).is_ok());
        for (field,bad) in [("id",json!("../latest")),("file",json!("../output-0.txt")),
            ("file",json!("output-1.txt")),("bytes",json!(0)),("bytes",json!(i64::MAX as u64+1)),
            ("bytes",json!("9")),("sha256",json!("f".repeat(63)))]{
            let mut changed=exact.clone();changed["revisionOf"][field]=bad;
            assert!(typed(7,&changed,&[],owner).is_err());
        }
        for section in [json!(0),json!(2.5),json!(i32::MAX as u64+1),json!("2"),Value::Null]{
            let mut changed=exact.clone();changed["section"]=section;
            assert!(typed(7,&changed,&[],owner).is_err());
        }
        let mut missing=exact.clone();missing.as_object_mut().unwrap().remove("revisionOf");
        assert!(typed(7,&missing,&[],owner).is_err());
        let mut mixed=exact.clone();mixed["continuations"]=json!([]);
        assert!(typed(7,&mixed,&[],owner).is_err());
        Ok(())
    }

    #[test]
    fn exact_dual_approval_reopens_real_signed_carriers_and_original()->Result<()>{
        let dir=tempfile::tempdir()?;
        let base=dir.path().canonicalize()?;
        let (receiver,carrier,issuer)=(NamespaceId::mint()?,NamespaceId::mint()?,NamespaceId::mint()?);
        let (runtime,author,reviewer)=(new_signer()?,new_signer()?,new_signer()?);
        let mut trust=TrustedKeys::default();
        for (ns,signer) in [(receiver,&runtime),(carrier,&author),(issuer,&reviewer)]{
            trust.keys.insert(ns,BTreeSet::from([signer.verifying_key().to_bytes()]));
        }
        let original=SemanticId::mint(carrier)?;
        let png=decode_hex::<68>("89504e470d0a1a0a0000000d4948445200000001000000010804000000b51c0c020000000b4944415478da6364f80f00010501012718e3660000000049454e44ae426082")?;
        for (n,profile,wire) in [
            (1,Profile::Knowledge(2),json!({"instruction":"Anime façade","width":120,"height":80,"seed":"781"})),
            (2,Profile::Knowledge(2),json!({"instruction":"Daylight facade","width":120,"height":80,"seed":"781"})),
            (3,Profile::Knowledge(2),json!({"instruction":"Build the figure","construction":"One articulated surface"})),
            (4,Profile::Knowledge(6),json!({"project":"","sequence":"a0000000-0000-4000-8000-000000000101",
                "name":"Ephemeral exact signed take","fps":29,"seed":"fixture-7","knowledge":[],"recall":0.25,
                "shots":[{"id":"a0000000-0000-4000-8000-000000000102","instruction":"One held view","frames":7,
                    "from":[0,0,1,0,0,0,90],"to":[0,0,1,0,0,0,90],"ease":false}]})),
            (5,Profile::Knowledge(5),json!({"instruction":"Compose two wind phrases",
                "score":["One held low note","Rising response"],"bpm":84,"beats":3,"bars":2,"seed":"exact-5"})),
            (6,Profile::Knowledge(1),json!({"phrases":["North | east.","End here."],"pauseMs":180,"seed":"exact-6"})),
            (7,Profile::Knowledge(2),json!({"instruction":"Use literal words","continuations":[]})),
            (8,Profile::Knowledge(1),json!({"instruction":"Identify the visible original",
                "original":{"object":original.to_string(),"sha256":hex(&Sha256::digest(png)),
                    "bytes":png.len(),"mime":"image/png"}})),
        ] {
            let p=base.join(format!("receiving-{n}.asterion"));
            let e=issue(&p,Profile::Executable(n),receiver,&runtime,&trust,None,None)?;
            let task=SemanticId::mint(carrier)?;
            let voice=NamespaceId::mint()?;
            let scope=if n==6{json!([{"role":"voice-evidence","profile":"K01","namespace":voice.to_string(),
                "revision":"a".repeat(64),"sha256":"b".repeat(64),"bytes":4106,"manifestChunk":"c".repeat(64)}])}
                else{json!([])};
            let auth=json!({"schema":SCHEMA,"purpose":"run","issuer":issuer.to_string(),"epoch":2,
                "notBefore":10,"expiresAt":20,"carrier":{"profile":profile.to_string(),"namespace":carrier.to_string(),
                    "object":task.to_string()},"receiver":{"profile":e["profile"],"namespace":e["namespace"],
                    "revision":e["revision"],"sha256":e["sha256"]}, "project":"","sources":scope,"request":wire});
            let proof=sign(DOMAIN,&auth,&reviewer)?;
            let approval=sign(RECEIVER_DOMAIN,&auth,&runtime)?;
            let options=json!({"trustedKeys":{receiver.to_string():[hex(&runtime.verifying_key().to_bytes())],
                    carrier.to_string():[hex(&author.verifying_key().to_bytes())],
                    issuer.to_string():[hex(&reviewer.verifying_key().to_bytes())]},
                "compute":true,"edit":false,"revision":e["revision"],"preservedBaselineSha256":e["sha256"],
                "observedTime":15,"minimumEpochs":{issuer.to_string():2}});
            let path=base.join(format!("task-{n}.asterion"));
            let name=format!("nexus.task.e{n:02}/1");
            let resource=(n==8).then_some((&original,png.as_slice()));
            let pin=issue(&path,profile,carrier,&author,&trust,Some((&name,&task,
                json!({"body":auth,"proof":proof,"receiverApproval":approval}))),resource)?;
            let q=json!({"method":"nexusSignedTask","expected":e["revision"],"project":"","carrier":pin});
            let mut session=NativeSession::open(&p,&options)?;
            let cancel=Arc::new(AtomicBool::new(false));
            let approved=session.request(&q,cancel.clone())?;
            assert_eq!(approved["body"],auth);
            assert_eq!(approved["task"],task.to_string());
            assert_eq!(approved["taskDigest"],operative::digest(DOMAIN,&auth)?);
            assert_eq!(approved["carrier"]["sha256"],pin["sha256"]);
            assert!(approved["carrier"].get("path").is_none());
            if matches!(n,4..=6){println!("NEXUS_RECOVERED_E{n:02}_READBACK {approved}");}
            if n==7{
                let mut correction=auth.clone();
                correction["request"]=json!({"instruction":"Keep every other passage intact.","section":2,
                    "revisionOf":{"id":"a0000000-0000-3000-8000-000000000103","file":"output-0.txt",
                    "bytes":9007199254740993u64,"sha256":"f".repeat(64)}});
                let trial=base.join("task-7-revision.asterion");
                let proof=sign(DOMAIN,&correction,&reviewer)?;
                let approval=sign(RECEIVER_DOMAIN,&correction,&runtime)?;
                let grant=issue(&trial,profile,carrier,&author,&trust,Some((&name,&task,
                    json!({"body":correction,"proof":proof,"receiverApproval":approval}))),None)?;
                let request=json!({"method":"nexusSignedTask","expected":e["revision"],"project":"","carrier":grant});
                let revised=session.request(&request,cancel.clone())?;
                assert_eq!(revised["body"],correction);
                println!("NEXUS_E07_REVISION_READBACK {revised}");
                let mut illegal=correction.clone();
                illegal["request"]["continuations"]=json!(["No new continuation under a correction"]);
                let proof=sign(DOMAIN,&illegal,&reviewer)?;
                let approval=sign(RECEIVER_DOMAIN,&illegal,&runtime)?;
                let trial=base.join("task-7-mixed.asterion");
                let grant=issue(&trial,profile,carrier,&author,&trust,Some((&name,&task,
                    json!({"body":illegal,"proof":proof,"receiverApproval":approval}))),None)?;
                let request=json!({"method":"nexusSignedTask","expected":e["revision"],"project":"","carrier":grant});
                assert!(session.request(&request,cancel.clone()).is_err());
            }
            if matches!(n,5|6){
                let mut bad=wire.clone();
                bad.as_object_mut().unwrap().remove("seed");
                assert!(typed(n,&bad,auth["sources"].as_array().unwrap(),carrier).is_err());
                if n==5 {
                    let mut bad=wire.clone();bad["bpm"]=json!(84.5);
                    assert!(typed(n,&bad,&[],carrier).is_err());
                    let mut bad=wire.clone();bad["score"]=json!(["One | second"]);
                    assert!(typed(n,&bad,&[],carrier).is_err());
                }else {
                    assert!(typed(n,&wire,&[],carrier).is_err());
                    let mut bad=wire.clone();bad["phrases"]=json!(["One\nsecond"]);
                    assert!(typed(n,&bad,auth["sources"].as_array().unwrap(),carrier).is_err());
                }
            }

            for (negative,payload) in [
                ("no-owner",json!({"body":auth,"proof":proof})),
                ("wrong-owner",json!({"body":auth,"proof":proof,"receiverApproval":sign(RECEIVER_DOMAIN,&auth,&author)?})),
                ("wrong-domain",json!({"body":auth,"proof":proof,"receiverApproval":sign(DOMAIN,&auth,&runtime)?})),
            ] {
                let file=base.join(format!("{negative}-{n}.asterion"));
                let bad=issue(&file,profile,carrier,&author,&trust,Some((&name,&task,payload)),resource)?;
                let mut changed=q.clone();changed["carrier"]=bad;
                assert!(session.request(&changed,cancel.clone()).is_err());
            }
            let mut wrong=q.clone();wrong["carrier"]["manifestChunk"]=json!("0".repeat(64));
            assert!(session.request(&wrong,cancel.clone()).is_err());
            let mut wrong=q.clone();wrong["project"]=json!("776a5d34-dd0f-46a1-a833-8c515f75573c");
            assert!(session.request(&wrong,cancel.clone()).is_err());
            let mut overlaid=q.clone();overlaid["request"]=wire.clone();
            assert!(session.request(&overlaid,cancel.clone()).is_err());
            let mut revoked=options.clone();
            revoked["revokedKeys"]=json!([hex(&reviewer.verifying_key().to_bytes())]);
            assert!(NativeSession::open(&p,&revoked)?.request(&q,cancel.clone()).is_err());
            let mut epoch=options.clone();epoch["minimumEpochs"][issuer.to_string()]=json!(3);
            assert!(NativeSession::open(&p,&epoch)?.request(&q,cancel.clone()).is_err());
            let mut expired=options.clone();expired["observedTime"]=json!(20);
            assert!(NativeSession::open(&p,&expired)?.request(&q,cancel.clone()).is_err());
            let reference=base.join(format!("reference-{n}.asterion"));
            let bad=issue(&reference,profile,carrier,&author,&trust,None,None)?;
            let mut changed=q.clone();changed["carrier"]=bad;
            assert!(session.request(&changed,cancel.clone()).err().unwrap().to_string().contains("no approved task export"));

            if n==8 {
                let mut budget=Budget::new(Limits{work:100_000_000,..Limits::default()},cancel.as_ref());
                let held=session.admit_signed_task(&q,&mut budget)?;
                let obj=held.carrier.record("objects",&original.to_string(),&mut budget)?.ok_or("fixture original")?;
                let chunk=ChunkRef::from_value(&native_value(&obj["payload"]["chunks"][0])?)?;
                let original_bytes=held.carrier.reader.get(chunk.digest)?;
                chunk.verify(&original_bytes)?;
                assert_eq!(original_bytes.bytes,png);
                for (field,alternate,error) in [
                    ("object",json!(SemanticId::mint(issuer)?.to_string()),"one exact image"),
                    ("sha256",json!("0".repeat(64)),"original has changed"),
                ] {
                    let mut modified=auth.clone();modified["request"]["original"][field]=alternate;
                    let wrong=base.join(format!("wrong-original-{field}.asterion"));
                    let replacement=issue(&wrong,profile,carrier,&author,&trust,Some((&name,&task,json!({"body":modified,
                        "proof":sign(DOMAIN,&modified,&reviewer)?,"receiverApproval":sign(RECEIVER_DOMAIN,&modified,&runtime)?}))),resource)?;
                    let mut changed=q.clone();changed["carrier"]=replacement;
                    assert!(session.request(&changed,cancel.clone()).err().unwrap().to_string().contains(error));
                }
            }
            cancel.store(true,Ordering::Release);
            assert!(session.request(&q,cancel).is_err());
        }
        Ok(())
    }
}
