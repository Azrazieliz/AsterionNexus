//! Replay the original manifests inside a reverified V2 lease. Raw recording
//! pages have already passed storage::verify -> initial_voice::verify (actual
//! decoder, labels and clocks). Reopen the very same bytes for packing.
//! Detached controls are observations, not proof of acoustic identity.
use super::super::super::{parse, storage};
use super::*;

pub(super) struct Studies {
    originals: BTreeMap<String, (&'static str, Vec<u8>)>,
    by_role: BTreeMap<&'static str, BTreeSet<String>>,
}

impl Studies {
    fn retain(
        &mut self,
        role: &'static str,
        digest: &str,
        mime: &'static str,
        bytes: Vec<u8>,
        b: &mut Budget<'_>,
    ) -> Result<()> {
        b.charge(bytes.len() as u64 * 4 + 128, 0)?;
        if hash(&bytes) != digest {
            return Err("E_INTEGRITY: original Voice study digest changed".into());
        }
        if let Some((kind, raw)) = self.originals.get(digest) {
            if *kind != mime || *raw != bytes {
                return Err("E_INTEGRITY: conflicting Voice original".into());
            }
        } else {
            b.limits.memory_bytes = b
                .limits
                .memory_bytes
                .checked_sub(bytes.len() as u64 + 512)
                .ok_or("E_RESOURCE_EXHAUSTED: retained Voice observation bytes")?;
            self.originals.insert(digest.to_owned(), (mime, bytes));
        }
        self.by_role
            .entry(role)
            .or_default()
            .insert(digest.to_owned());
        Ok(())
    }

    pub(super) fn emit(
        self,
        em: &mut Emitter<'_>,
        heads: &Value,
        b: &mut Budget<'_>,
    ) -> Result<(Vec<String>, BTreeSet<String>)> {
        let mut roots = BTreeSet::new();
        let mut demonstrated = BTreeMap::new();
        let mut studies = vec![];
        for (sha, (mime, raw)) in self.originals {
            let chunk = em.chunk(&raw, b)?;
            roots.insert(nonempty(&chunk, "chunk")?.to_owned());
            let resource = em.object(
                &format!("artifact/{sha}/resource"),
                "native:resource",
                json!({"mime":mime,"size":raw.len(),"sha256":sha,"chunks":[chunk]}),
                b,
            )?;
            let artifact = em.object(
                &format!("artifact/{sha}"),
                "native:representation",
                json!({
                "title":"Construction source","mime":mime,"bytes":raw.len(),"resource":resource,
                "sha256":sha,"evidence":[sha]}),
                b,
            )?;
            demonstrated.insert(sha, artifact);
        }
        for (role, competency, operations) in ROLES {
            let evidence = self
                .by_role
                .get(role)
                .ok_or("E_EVIDENCE: missing Voice role")?;
            let demos = evidence
                .iter()
                .map(|sha| json!({"object":demonstrated[sha],"label":"Authorized original"}))
                .collect::<Vec<_>>();
            let mechanisms = operations
                .iter()
                .map(|k| nonempty(heads, k))
                .collect::<Result<Vec<_>>>()?;
            studies.push(em.object(
                &format!("study/{role}"),
                "owned:mechanism-study",
                json!({
                "title":role,"competencies":[competency],"mechanism":mechanisms,"evidence":evidence,
                "status":"construction-evidence","demonstrations":demos}),
                b,
            )?);
        }
        Ok((studies, roots))
    }
}

pub(super) fn collect(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<Studies> {
    let arch = &request["proposal"]["architecture"];
    let source = &arch["source"];
    let assets = &source["ownedAssets"];
    let policy = &assets["initialVoice"];
    let spoken_performance=policy.get("spokenPerformance").is_some();
    if spoken_performance{
        exact(policy,&["observations","declaredBoundaries","spokenFlow","spokenPerformance"])?;
        storage::verify_spoken_performance(request,b)?.ok_or("E_EVIDENCE: spoken performance lowering source")?;
    }else if policy.get("spokenFlow").is_some(){
        exact(policy,&["observations","declaredBoundaries","spokenFlow"])?;
        storage::verify_spoken_flow(request,b)?.ok_or("E_EVIDENCE: spoken flow lowering source")?;
    }else{exact(policy, &["observations", "declaredBoundaries"])?;}
    if request["profile"] != "E06"
        || assets["tokenizer"] != json!({"merges":[]})
        || policy["declaredBoundaries"].as_array().is_none_or(|v| {
            v.is_empty()
                || v.len() > 64
                || v.iter().any(|s| {
                    s.as_str()
                        .is_none_or(|s| s.trim().is_empty() || s.len() > 2048)
                })
        })
    {
        return Err("E_EVIDENCE: literal Voice tokenizer and boundaries required".into());
    }
    let originals = object(policy, "observations")?;
    let mut open = Studies {
        originals: BTreeMap::new(),
        by_role: BTreeMap::new(),
    };
    let stages = request["proposal"]["acquisition"]["stages"]
        .as_array()
        .filter(|a| a.len() == ROLES.len()+usize::from(spoken_performance))
        .ok_or("E_MODEL: all Voice stages required")?;
    let mut observed = BTreeSet::new();
    let mut wave_bindings = BTreeSet::new();
    let mut visited = BTreeSet::new();
    for row in request["samples"]
        .as_array()
        .ok_or("E_MODEL: missing Voice samples")?
    {
        let stage = nonempty(row, "stage")?;
        let i = stage
            .strip_prefix("stage-")
            .and_then(|s| s.parse::<usize>().ok())
            .filter(|&v| v < ROLES.len()+usize::from(spoken_performance))
            .ok_or("E_MODEL: Voice stage index")?;
        let role = if i==ROLES.len(){"performance"}else{ROLES[i].0};
        if stage != format!("stage-{i}")
            || stages[i]["entry"] != role
            || stages[i]["corpus"] != role
        {
            return Err("E_MODEL: mismatched Voice stage".into());
        }
        let raw = storage::read(work, row, b)?;
        let limit = b
            .limits
            .memory_bytes
            .checked_sub(2 * raw.len() as u64)
            .ok_or("E_LIMIT: Voice page memory")?;
        let items=b.with_memory_cap(limit,|b|->Result<Vec<(&str,&'static str,Vec<u8>)>>{
            let page=parse(&raw,b)?;
            let ids=row["evidence"].as_array().ok_or("E_EVIDENCE: indexed Voice evidence")?;
            if row["stage"]!=page["stage"] || row["evidence"]!=page["evidence"]{
                return Err("E_INTEGRITY: Voice page differs from signed sample selection".into())
            }
            let id=|i:usize|ids.get(i).and_then(Value::as_str).ok_or("E_INTEGRITY: missing Voice evidence");
            if matches!(role,"speech-transcription"|"acoustic-alignment"|"waveform-codec"){
                let codec=role=="waveform-codec";
                if ids.len()!=if codec{1}else{2} {return Err("E_EVIDENCE: original Voice track and paired annotation required".into())}
                let text=operative::field(&page["voice"],"waveHex")?;
                if !text.is_ascii() || text.len()%2!=0 || text.is_empty() || text.len()>2<<20 {
                    return Err("E_INTEGRITY: Voice waveform extent".into())
                }
                let wave=(0..text.len()).step_by(2).map(|p|u8::from_str_radix(&text[p..p+2],16))
                    .collect::<std::result::Result<Vec<_>,_>>()?;
                let mut out=vec![(id(0)?,"audio/wav",wave)];
                if !codec{
                    let text=nonempty(&page["voice"],"annotationUtf8")?;
                    let annotation=parse(text.as_bytes(),b)?;
                    if annotation["waveSha256"]!=id(0)? || annotation["schema"]!="asterion.voice-observation/1" {
                        return Err("E_EVIDENCE: Voice label belongs to another original".into())
                    }
                    if policy.get("spokenFlow").is_some()&&matches!(role,"speech-transcription"|"acoustic-alignment"){
                        if originals.get(id(1)?).and_then(Value::as_str)!=Some(text){return Err("E_INTEGRITY: exact spoken flow paired readback".into())}
                        observed.insert(id(1)?);
                    }
                    out.push((id(1)?,"application/json",text.as_bytes().to_vec()));
                }
                return Ok(out);
            }
            if ids.len()!=1{return Err("E_EVIDENCE: exact paired Voice observation required".into())}
            exact(&page,&["stage","fields","evidence"])?;
            let digest=id(0)?;
            let (bytes,wave)=storage::voice_labels::verify(request,role,&page,b)?;
            if let Some(recording) = wave {
                wave_bindings.insert(recording);
            }
            observed.insert(digest);
            Ok(vec![(digest,"application/json",bytes.to_vec())])
        })?;
        for (digest, mime, bytes) in items {
            open.retain(role, digest, mime, bytes, b)?;
        }
        visited.insert(role);
    }
    let auth = super::super::super::roots(&request["authority"]["originals"])?;
    if visited.len() != ROLES.len()
        || observed.len() != originals.len()
        || open.originals.keys().cloned().collect::<BTreeSet<_>>()
            != auth.iter().map(ToString::to_string).collect()
        || !wave_bindings.is_subset(
            open.by_role
                .get("waveform-codec")
                .ok_or("E_EVIDENCE: missing recording")?,
        )
    {
        return Err(
            "E_EVIDENCE: incomplete Voice studies or controls reference an unobserved recording"
                .into(),
        );
    }
    Ok(open)
}
