//! Rebind each original and each independently enrolled teacher signal.
//! No external latent, pre-tokenized replacement or unvisited example can
//! become production evidence. The first, bounded profile has one complete
//! observed lesson per stage. Compressed-media decoding is not implied.
use super::super::super::{roots, storage, NoParents, Numeric};
use super::*;

#[path="bootstrap_creator_scoped.rs"]mod scoped;
pub(super) struct Original {
    pub role: &'static str,
    pub mime: &'static str,
    pub bytes: Vec<u8>,
    pub shape: Value,
}

fn tensor<'a>(fields: &'a Value, k: &str, shape: &Value, dtype: &str) -> Result<&'a [Value]> {
    let t = &fields[k];
    exact(t, &["dtype", "shape", "values"])?;
    if t["dtype"] != dtype || &t["shape"] != shape {
        return Err("E_EVIDENCE: wrong Creator tensor format".into());
    }
    let n = shape
        .as_array()
        .ok_or("E_MODEL: expected Creator shape")?
        .iter()
        .try_fold(1u64, |m, d| -> Result<u64> {
            Ok(m.checked_mul(dimension(d)?)
                .filter(|n| *n <= 1 << 20)
                .ok_or("E_LIMIT: Creator tensor")?)
        })?;
    Ok(t["values"]
        .as_array()
        .filter(|a| a.len() as u64 == n)
        .ok_or("E_EVIDENCE: wrong Creator tensor length")?)
}

fn tokens(lex: &Value, raw: &str, capacity: u64, b: &mut Budget<'_>) -> Result<Vec<i64>> {
    let available = b
        .limits
        .memory_bytes
        .checked_sub(16 << 20)
        .ok_or("E_RESOURCE_EXHAUSTED: Creator tokenization")?;
    let program = json!({"version":1,"origin":"asterion-developed","encode_only":true,"token_capacity":capacity,
        "context_encode":{"input":"text","textOnly":true},"tokenizer":lex});
    let mut numeric = Numeric::new(available, b.limits.work.saturating_sub(b.work));
    let out = crate::owned_decode::encode(
        &program,
        &json!({"text":raw}),
        &NoParents,
        &mut numeric,
        b.cancellation(),
    );
    b.record_observed(numeric.work, 0, false)?;
    let out = out?;
    let n = dimension(&out["tokenCount"])?;
    let result = out["tokens"]["values"]
        .as_array()
        .filter(|a| a.len() as u64 == capacity && n <= capacity)
        .ok_or("E_EVIDENCE: Creator tokenizer capacity")?;
    result[..n as usize]
        .iter()
        .map(|x| x.as_i64().ok_or_else(|| "E_EVIDENCE: Creator token".into()))
        .collect()
}

// The production controller accepts a typed value tree, not free JSON or a
// derivative tag alone. Require the exact preorder emitted by the owned
// encode_native_candidate teacher. This checks structure, not semantics,
// adjudication, qualification or a right to publish a Knowledge file.
fn construction(brief: &str, tree: &Value, complete: bool, b: &mut Budget<'_>) -> Result<()> {
    exact(tree, &["derivative", "root", "nodes"])?;
    let derivative = nonempty(tree, "derivative")?;
    let rest = brief
        .strip_prefix(derivative)
        .and_then(|v| v.strip_prefix(':'));
    let nodes = tree["nodes"]
        .as_array()
        .filter(|v| if complete { (12..=65_536).contains(&v.len()) } else { (3..=1024).contains(&v.len()) })
        .ok_or("E_EVIDENCE: bounded Creator construction tree")?;
    if tree["root"].as_u64() != Some(0)
        || (!complete && rest.is_none_or(|v| v.trim().is_empty()))
        || !matches!(
            derivative,
            "K01" | "K02" | "K03" | "K04" | "K05" | "K06" | "K07"
        )
    {
        return Err("E_EVIDENCE: exact Knowledge type and brief required".into());
    }
    b.charge(nodes.len() as u64 * 64, 0)?;
    let mut stack = vec![(0u64, 0usize)];
    let mut verified = false;
    for (i, node) in nodes.iter().enumerate() {
        let (expected, depth) = stack.pop().ok_or("E_EVIDENCE: orphan Creator node")?;
        if expected != i as u64 || node["id"].as_u64() != Some(expected) || depth > 256 {
            return Err("E_EVIDENCE: disordered or invalid Creator node identity".into());
        }
        let kind = nonempty(node, "kind")?;
        if i == 0 && kind != "object" {
            return Err("E_EVIDENCE: Creator root object required".into());
        }
        match kind {
            "null" => exact(node, &["id", "kind"])?,
            "array" | "object" => {
                let name = if kind == "array" { "items" } else { "entries" };
                exact(node, &["id", "kind", name])?;
                let rows = node[name]
                    .as_array()
                    .filter(|v| {
                        v.len() + stack.len() <= nodes.len() - i - 1 && (i != 0 || v.len() >= 2)
                    })
                    .ok_or("E_EVIDENCE: impossible Creator child count")?;
                if i == 0 && complete {
                    let keys=rows.iter().filter_map(|row|row["key"].as_str()).collect::<BTreeSet<_>>();
                    for key in ["assertions","content","data","derivative","discovery","exports","mechanisms","objects","operations","relations","uncertainty"] {
                        if !keys.contains(key) { return Err("E_EVIDENCE: missing complete Creator root field".into()); }
                    }
                }
                let mut next = None;
                for child in rows.iter().rev() {
                    let reference = if name == "entries" {
                        exact(child, &["key", "value"])?;
                        let key = child["key"]
                            .as_str()
                            .filter(|s| s.len() <= 65536 && next.is_none_or(|later| *s < later))
                            .ok_or("E_EVIDENCE: non-canonical or duplicate Creator object key")?;
                        next = Some(key);
                        if i == 0 && key == "derivative" {
                            let index = child["value"]
                                .as_u64()
                                .filter(|x| *x < nodes.len() as u64)
                                .ok_or("E_EVIDENCE: Creator derivative reference")?;
                            let v = &nodes[index as usize];
                            verified = v["kind"] == "string" && v["value"] == derivative;
                        }
                        &child["value"]
                    } else {
                        child
                    };
                    stack.push((
                        reference
                            .as_u64()
                            .ok_or("E_EVIDENCE: numeric child reference")?,
                        depth + 1,
                    ));
                }
            }
            _ => {
                exact(node, &["id", "kind", "value"])?;
                let v = &node["value"];
                if !match kind {
                    "boolean" => v.is_boolean(),
                    "integer" => v.is_i64() || v.is_u64(),
                    "number" => v.is_f64() && v.as_f64().is_some_and(f64::is_finite),
                    "string" => v.as_str().is_some_and(|s| s.len() <= 65536),
                    _ => false,
                } {
                    return Err("E_EVIDENCE: Creator scalar differs from native type".into());
                }
            }
        }
    }
    if !verified || !stack.is_empty() {
        return Err("E_EVIDENCE: missing or mismatched Creator derivative".into());
    }
    Ok(())
}

const BUNDLE:&str="asterion.creator-full-construction-bundle/3";
const PROFILES:[&str;6]=["K01","K02","K03","K04","K05","K06"];
pub(super) fn is_bundle(lesson:&Value)->bool {lesson["schema"]==BUNDLE}
pub(super) fn construction_lesson<'a>(request:&'a Value)->Result<&'a str>{
    nonempty(&request["proposal"]["architecture"]["source"]["ownedAssets"]["initialCreator"]["lessons"],"native-construction")
}
/// Validate the actual roster and its disjoint source/work identities. The
/// containing lesson is the immutable authorized original; each page names
/// its one ordinal in that lesson, never a caller-provided token target.
fn bundle_rows<'a>(lesson:&'a Value,b:&mut Budget<'_>)->Result<&'a Vec<Value>>{
    exact(lesson,&["schema","role","pairs"])?;
    if !is_bundle(lesson)||lesson["role"]!="native-construction"{return Err("E_EVIDENCE: exact Creator construction bundle".into());}
    let rows=lesson["pairs"].as_array().filter(|a|a.len()==PROFILES.len()).ok_or("E_EVIDENCE: six distinct Creator domain studies")?;
    let(mut profiles,mut sources,mut works,mut contents)=(BTreeSet::new(),BTreeSet::new(),BTreeSet::new(),BTreeSet::new());
    for row in rows{
        exact(row,&["brief","answer","sourceSha256","workSha256","receiptSha256"])?;
        for key in ["sourceSha256","workSha256","receiptSha256"]{
            let d:Digest=nonempty(row,key)?.parse()?;
            if d==Digest::default(){return Err("E_EVIDENCE: actual pair digest".into());}
        }
        let brief=nonempty(row,"brief")?;let answer=nonempty(row,"answer")?;
        let limit=b.limits.memory_bytes;
        let kind=b.with_memory_cap(limit,|b|{
            let value=parse(answer.as_bytes(),b)?;
            Ok(nonempty(&value,"derivative")?.to_owned())
        })?;
        let content=hash(&serde_json::to_vec(&json!([brief,answer]))?);
        if !PROFILES.contains(&kind.as_str())||!profiles.insert(kind)||!sources.insert(nonempty(row,"sourceSha256")?)||
            !works.insert(nonempty(row,"workSha256")?)||!contents.insert(content){
            return Err("E_EVIDENCE: distinct domain, source, work and construction pair required".into());
        }
    }
    Ok(rows)
}
pub(super) fn bundle_count(request:&Value,b:&mut Budget<'_>)->Result<usize>{
    let lesson=parse(construction_lesson(request)?.as_bytes(),b)?;
    if is_bundle(&lesson){Ok(bundle_rows(&lesson,b)?.len())}else{Ok(1)}
}
pub(super) fn bundle_identities(request:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let lesson=parse(construction_lesson(request)?.as_bytes(),b)?;
    let mut ids=BTreeSet::new();
    if is_bundle(&lesson){
        for row in bundle_rows(&lesson,b)?{
            for key in ["sourceSha256","workSha256"]{ids.insert(nonempty(row,key)?.to_owned());}
            ids.insert(hash(&serde_json::to_vec(&json!([row["brief"],row["answer"]]))?));
        }
    }else if matches!(lesson["schema"].as_str(),Some("asterion.creator-full-construction-lesson/1"|"asterion.creator-full-construction-lesson/2"|"asterion.creator-scoped-construction-lesson/1")){
        ids.insert(hash(&serde_json::to_vec(&json!([lesson["brief"],lesson["answer"]]))?));
        if lesson["schema"]=="asterion.creator-scoped-construction-lesson/1"{
            let scope=parse(nonempty(&lesson,"scope")?.as_bytes(),b)?;
            for key in ["fileSha256","workSha256"]{ids.insert(nonempty(&scope["independentTest"],key)?.to_owned());}
        }
    }
    Ok(ids)
}
pub(super) fn bundle_fields(request:&Value,lesson:&Value,page:&Value,b:&mut Budget<'_>)->Result<Value>{
    exact(&page["fields"],&["constructorOrdinal"])?;
    let ordinal=page["fields"]["constructorOrdinal"].as_u64().and_then(|n|usize::try_from(n).ok()).ok_or("E_EVIDENCE: constructor ordinal")?;
    let rows=bundle_rows(lesson,b)?;
    let row=rows.get(ordinal).ok_or("E_EVIDENCE: unknown signed constructor ordinal")?;
    let projected=json!({"schema":"asterion.creator-full-construction-lesson/2","role":"native-construction",
        "brief":row["brief"],"answer":row["answer"]});
    full_pair_fields(request,&projected,b)
}

/// The full constructor uses exactly the JSON representation encoded in
/// creator/context-record, not the legacy short-text motion lesson. A
/// signed source pair is projected here; the host never supplies tokens,
/// a latent, a shortened context, or a manufactured optimizer target.
pub(super) fn full_pair_fields(request: &Value, lesson: &Value, b: &mut Budget<'_>) -> Result<Value> {
    let scoped=lesson["schema"]=="asterion.creator-scoped-construction-lesson/1";
    if scoped{exact(lesson,&["schema","role","brief","answer","scope"])?;}
    else{exact(lesson, &["schema","role","brief","answer"])?;}
    let blueprint=scoped||lesson["schema"]=="asterion.creator-full-construction-lesson/2";
    if (!blueprint&&lesson["schema"]!="asterion.creator-full-construction-lesson/1") || lesson["role"]!="native-construction" {
        return Err("E_EVIDENCE: exact full Creator pair required".into());
    }
    let source=&request["proposal"]["architecture"]["source"];
    let context=parse(nonempty(lesson,"brief")?.as_bytes(),b)?;
    let original_target=parse(nonempty(lesson,"answer")?.as_bytes(),b)?;
    let scope=if scoped{Some(parse(nonempty(lesson,"scope")?.as_bytes(),b)?)}else{None};
    let mut context_fields=vec!["availableAssets","availableResources","fittedKnowledge","fittedResources","nativeKernels","observedMechanisms",
        "retainedVocalKnowledge","semanticReferences","task"];
    if scoped&&context.get("ownerExportPolicy").is_some(){context_fields.push("ownerExportPolicy");}
    exact(&context,&context_fields)?;
    if context["task"]["objective"]["identity"].is_null() || !context["task"]["evidence"].is_array() ||
        !context["semanticReferences"].is_object() || !context["nativeKernels"].is_array() {
        return Err("E_EVIDENCE: actual complete constructor context".into());
    }
    construction("",&original_target,true,b)?;
    let (target,partial_paths)=if scope.as_ref().is_some_and(scoped::partial_scope){
        let (target,paths)=scoped::partial_target(&context,&original_target,scope.as_ref().unwrap(),b)?;
        construction("",&target,true,b)?;
        (target,Some(paths))
    }else{(original_target,None)};
    let brief=serde_json::to_string(&context)?;
    let compact=if blueprint{crate::owned_decode::creator_tree::compact_blueprint(&target)?}
        else{crate::owned_decode::creator_tree::compact(&target)?};
    let expanded=if blueprint{crate::owned_decode::creator_tree::expand_blueprint(&compact)?}
        else{crate::owned_decode::creator_tree::expand(&compact)?};
    if expanded!=target{return Err("E_INTEGRITY: Creator compact teaching tree is not lossless".into());}
    let answer=serde_json::to_string(&compact)?;
    let maximum=dimension(&request["proposal"]["acquisition"]["maximum_sample_bytes"])?;
    let lex=tokenizer(&source["ownedAssets"],dimension(&source["ownedArchitecture"]["vocabulary"])?,b)?.0;
    let ctx=tokens(&lex,&brief,u64::try_from(brief.len())?.checked_add(2).ok_or("E_LIMIT: pair context")?,b)?;
    let labels=tokens(&lex,&answer,u64::try_from(answer.len())?.checked_add(2).ok_or("E_LIMIT: pair target")?,b)?;
    let count=labels.len().checked_sub(1).ok_or("E_EVIDENCE: complete target EOS")?;
    let partial=partial_paths.is_some();
    let objectives=if let Some(paths)=partial_paths{
        scoped::masks_with_fields(&compact,&answer,&labels,&lex,&paths,
            scope.as_ref().is_some_and(|s|s["schema"]==scoped::PARTIAL_COMPLETION),b)?
    }else if let Some(scope)=scope{
        scoped::targets(&context,&target,&scope,&compact,&answer,&labels,&lex,b)?
    }else{labels[1..].to_vec()};
    // The graph is causal. In the new partial source course, trailing
    // uncredited model rows cannot affect any earlier supported target;
    // omit them from the expensive forward/backward pass, never from the
    // separately retained proposal. Historical projections stay identical.
    let live=if partial{objectives.iter().rposition(|v|*v!=-100).ok_or("E_EVIDENCE: empty partial Creator loss")?+1}else{count};
    let extent=ctx.len().checked_add(live.checked_mul(2).ok_or("E_LIMIT: pair extent")?)
        .and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: pair extent")?;
    if extent as u64>maximum { return Err("E_RESOURCE: Creator pair exceeds signed numerical sample grant".into()); }
    Ok(json!({
        "brief_tokens":{"dtype":"int32","shape":[1,ctx.len()],"values":ctx},
        "tokens":{"dtype":"int32","shape":[1,live],"values":&labels[..live]},
        "targets":{"dtype":"f32le","shape":[1,live],"values":&objectives[..live]}
    }))
}

fn projected(
    fields: &Value,
    role: &str,
    lesson: &Value,
    source: &Value,
    b: &mut Budget<'_>,
) -> Result<()> {
    let profile = &source["creatorProfile"];
    let n = dimension(&profile["context_capacity"])?;
    let t = dimension(&profile["token_capacity"])?;
    if n < 7 || t < 2 {
        return Err("E_LIMIT: Creator dimensions".into());
    }
    let lex = tokenizer(
        &source["ownedAssets"],
        dimension(&source["ownedArchitecture"]["vocabulary"])?,
        b,
    )?
    .0;
    let brief = nonempty(lesson, "brief")?;
    let answer = nonempty(lesson, "answer")?;
    let structured = parse(answer.as_bytes(), b)?;
    if structured.as_object().is_none_or(|o| o.is_empty()) {
        return Err("E_EVIDENCE: nonempty Creator structured target required".into());
    }
    if role == "native-construction" {
        construction(brief, &structured, false, b)?;
    }
    let ctx = tokens(&lex, brief, n, b)?;
    if role != "source-text" {
        let name = if role == "architecture-synthesis" {
            "architecture_brief"
        } else {
            "brief_tokens"
        };
        let row = tensor(fields, name, &json!([1, n]), "int32")?;
        if row
            .iter()
            .enumerate()
            .any(|(i, x)| x.as_i64() != Some(*ctx.get(i).unwrap_or(&0)))
        {
            return Err("E_EVIDENCE: substituted Creator brief or padding".into());
        }
    }
    let target = tokens(&lex, answer, t + 1, b)?;
    let row = tensor(
        fields,
        if role == "operator-induction" {
            "terms"
        } else {
            "tokens"
        },
        &json!([1, t]),
        "int32",
    )?;
    let labels = tensor(fields, "targets", &json!([1, t]), "f32le")?;
    let end = target
        .len()
        .checked_sub(1)
        .ok_or("E_EVIDENCE: missing Creator EOS")?;
    if row
        .iter()
        .enumerate()
        .any(|(i, x)| x.as_i64() != Some(if i < end { target[i] } else { 0 }))
        || labels.iter().enumerate().any(|(i, x)| {
            x.as_f64()
                != Some(if i < end {
                    target[i + 1] as f64
                } else {
                    -100.0
                })
        })
    {
        return Err("E_EVIDENCE: substituted Creator target, shift or padding".into());
    }
    if role == "operator-induction" {
        let aux = &lesson["induction"];
        exact(
            aux,
            &["family", "obligations", "parameters", "resource_prediction"],
        )?;
        for (k, width) in [
            ("family", 0),
            (
                "obligations",
                profile.get("induction_obligation_width").map(dimension).transpose()?
                    .unwrap_or(dimension(&source["ownedArchitecture"]["context_width"])?),
            ),
            ("parameters", 8),
            ("resource_prediction", 3),
        ] {
            let shape = if width == 0 {
                json!([1, t])
            } else {
                json!([1, t, width])
            };
            let values = tensor(fields, k, &shape, "f32le")?;
            if fields[k]["values"] != aux[k]
                || values.iter().enumerate().any(|(i, x)| match k {
                    "family" => x.as_i64().is_none_or(|v| {
                        if i < end {
                            !(0..16).contains(&v)
                        } else {
                            v != -100
                        }
                    }),
                    "resource_prediction" => {
                        x.as_f64().is_none_or(|v| v < 0. || !(v as f32).is_finite())
                    }
                    _ => x.as_f64().is_none_or(|v| !(v as f32).is_finite()),
                })
            {
                return Err("E_EVIDENCE: substituted Creator induction supervision".into());
            }
        }
    }
    Ok(())
}

pub(super) fn page(
    request: &Value,
    role: &'static str,
    page: &Value,
    b: &mut Budget<'_>,
) -> Result<Vec<Original>> {
    let arch = &request["proposal"]["architecture"];
    let source = &arch["source"];
    let policy = &source["ownedAssets"]["initialCreator"];
    let lesson = nonempty(&policy["lessons"], role)?;
    // Full construction pairs are sized by the admitted journal and
    // numerical grant. Keep the historical short-lesson envelope intact.
    let pair=role=="native-construction" && lesson.len() as u64 <= b.limits.memory_bytes/8;
    if lesson.len() > 65536 && !pair {
        return Err("E_LIMIT: Creator lesson".into());
    }
    b.charge(lesson.len() as u64 * 8 + 1, 0)?;
    let mut originals = vec![Original {
        role,
        bytes: lesson.as_bytes().to_vec(),
        mime: "application/json",
        shape: Value::Null,
    }];
    let lesson = parse(lesson.as_bytes(), b)?;
    if role=="native-construction"&&is_bundle(&lesson){
        exact(page,&["stage","fields","evidence"])?;
        bundle_fields(request,&lesson,page,b)?;
        if page["evidence"]!=json!([hash(&originals[0].bytes)]){return Err("E_EVIDENCE: exact bundle digest required".into());}
        return Ok(originals);
    }
    let mut expected = vec!["schema", "role", "brief", "answer"];
    let fields = &page["fields"];
    let mut keys = vec!["targets"];
    let inputs = &arch["programs"][role]["inputs"];
    keys.extend(
        object(&arch["programs"][role], "inputs")?
            .keys()
            .map(String::as_str)
            .filter(|k| *k != "source_text"),
    );
    if role == "operator-induction" {
        expected.push("induction");
        keys.extend(["family", "obligations", "parameters", "resource_prediction"]);
    } else if role.starts_with("source-") && role != "source-text" {
        expected.push("source");
    }
    if role == "source-text" {
        exact(page, &["stage", "fields", "creatorText", "evidence"])?;
    } else {
        exact(page, &["stage", "fields", "evidence"])?;
    }
    if role=="native-construction"&&lesson["schema"]=="asterion.creator-scoped-construction-lesson/1"{expected.push("scope");}
    exact(&lesson, &expected)?;
    if matches!(lesson["schema"].as_str(),Some("asterion.creator-full-construction-lesson/1"|"asterion.creator-full-construction-lesson/2"|"asterion.creator-scoped-construction-lesson/1")) && role=="native-construction" {
        exact(fields,&[])?;
        // Validate the actual raw pair before it can enter any optimizer.
        full_pair_fields(request,&lesson,b)?;
    } else {
        exact(fields, &keys)?;
        if lesson["schema"] != "asterion.creator-lesson/1" || lesson["role"] != role || lesson.to_string().len()>65_536 {
            return Err("E_EVIDENCE: unrelated Creator observation".into());
        }
        projected(fields, role, &lesson, source, b)?;
    }
    match role {
        "source-image" | "source-video" | "source-audio" => {
            let shape = &inputs["media"]["shape"];
            let media = tensor(fields, "media", shape, "f32le")?;
            let spec = &lesson["source"];
            exact(spec, &["dtype", "shape", "sha256"])?;
            if spec["dtype"] != "f32le" || spec["shape"] != *shape {
                return Err("E_EVIDENCE: Creator media source extent".into());
            }
            let mut raw = Vec::new();
            b.charge(media.len() as u64 * 24, 0)?;
            raw.try_reserve_exact(media.len() * 4)?;
            for x in media {
                let v = x
                    .as_f64()
                    .filter(|v| (-1.0..=1.0).contains(v))
                    .ok_or("E_EVIDENCE: signed-unit Creator source")?;
                raw.extend_from_slice(&(v as f32).to_le_bytes());
            }
            if spec["sha256"] != hash(&raw) {
                return Err("E_INTEGRITY: Creator raw source SHA256 differs".into());
            }
            originals.push(Original {
                role,
                bytes: raw,
                mime: "application/octet-stream",
                shape: shape.clone(),
            });
        }
        "source-geometry" => {
            let original = nonempty(&lesson, "source")?;
            let scene = parse(original.as_bytes(), b)?;
            let names = ["labels", "fields", "adjacency", "valid"];
            exact(&scene, &names)?;
            let vocab = dimension(&source["ownedArchitecture"]["vocabulary"])?;
            for k in names {
                let v = tensor(
                    fields,
                    k,
                    &inputs[k]["shape"],
                    if k == "labels" { "int32" } else { "f32le" },
                )?;
                if fields[k]["values"] != scene[k]
                    || v.iter().any(|x| match k {
                        "labels" => x.as_u64().is_none_or(|n| n >= vocab),
                        "valid" => !matches!(x.as_f64(), Some(0.0 | 1.0)),
                        _ => x.as_f64().is_none_or(|n| !(n as f32).is_finite()),
                    })
                    || (k == "valid" && !v.iter().any(|x| x.as_f64() == Some(1.0)))
                {
                    return Err(
                        "E_EVIDENCE: Creator geometry differs from original typed scene".into(),
                    );
                }
            }
            originals.push(Original {
                role,
                bytes: original.as_bytes().to_vec(),
                mime: "application/json",
                shape: Value::Null,
            });
        }
        "source-text" => {
            if page["creatorText"] != lesson["brief"] {
                return Err("E_EVIDENCE: wrong literal E09 text".into());
            }
            originals.insert(
                0,
                Original {
                    role,
                    bytes: nonempty(page, "creatorText")?.as_bytes().to_vec(),
                    mime: "text/plain",
                    shape: Value::Null,
                },
            );
        }
        _ => {}
    }
    if page["evidence"] != json!(originals.iter().map(|o| hash(&o.bytes)).collect::<Vec<_>>()) {
        return Err("E_EVIDENCE: Creator source order or digest mismatch".into());
    }
    Ok(originals)
}

pub(super) fn read(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<Vec<Original>> {
    let policy = &request["proposal"]["architecture"]["source"]["ownedAssets"]["initialCreator"];
    exact(policy, &["lessons", "declaredBoundaries"])?;
    exact(&policy["lessons"], &ROLES.map(|r| r.0))?;
    if policy["declaredBoundaries"].as_array().is_none_or(|s| {
        s.is_empty()
            || s.len() > 64
            || s.iter().any(|x| {
                x.as_str()
                    .is_none_or(|v| v.trim().is_empty() || v.len() > 2048)
            })
    }) {
        return Err("E_EVIDENCE: explicit Creator scope boundaries required".into());
    }
    let stages = &request["proposal"]["acquisition"]["stages"];
    if stages.as_array().is_none_or(|s| s.len() != 8) {
        return Err("E_MODEL: eight Creator stages required".into());
    }
    let count=bundle_count(request,b)?;
    let samples = request["samples"].as_array().filter(|s|s.len()==7+count)
        .ok_or("E_EVIDENCE: complete Creator study roster required")?;
    let mut out=Vec::new();let mut offset=0;
    for (i,(role,_,_,_)) in ROLES.iter().copied().enumerate(){
        let observations=if i==0{count}else{1};
        if stages[i]["entry"]!=role||stages[i]["corpus"]!=role{return Err("E_EVIDENCE: wrong Creator study role".into());}
        for ordinal in 0..observations{
            let row=&samples[offset];offset+=1;
            if row["stage"]!=format!("stage-{i}"){return Err("E_EVIDENCE: wrong Creator study stage or ordering".into());}
            let raw=storage::read(work,row,b)?;
            let limit=b.limits.memory_bytes.checked_sub(raw.len()as u64*2+4096).ok_or("E_RESOURCE_EXHAUSTED: Creator study page")?;
            let items=b.with_memory_cap(limit,|b|{
                let value=parse(&raw,b)?;
                if row["stage"]!=value["stage"]||row["evidence"]!=value["evidence"]{
                    return Err("E_INTEGRITY: Creator study mismatch".into());
                }
                if i==0&&count>1&&value["fields"]["constructorOrdinal"].as_u64()!=Some(ordinal as u64){
                    return Err("E_EVIDENCE: exact signed constructor page ordering".into());
                }
                page(request,role,&value,b)
            })?;
            // One immutable bundle original, independently observed at each
            // of its distinct indexed teaching pages.
            if i==0&&ordinal>0{continue;}
            for original in items{
                b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(original.bytes.len()as u64+4096)
                    .ok_or("E_RESOURCE_EXHAUSTED: Creator originals")?;
                out.push(original);
            }
        }
    }
    let allowed = roots(&request["authority"]["originals"])?;
    if out.len() != 13
        || allowed.len() != out.len()
        || allowed
            != out
                .iter()
                .map(|x| hash(&x.bytes).parse::<Digest>())
                .collect::<Result<BTreeSet<_>>>()?
    {
        return Err("E_EVIDENCE: require distinct and exact Creator sources".into());
    }
    Ok(out)
}

#[cfg(test)]
mod pair_tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn signed_complete_pair_projects_actual_structured_context_and_compact_teacher()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let wire=json!({"derivative":"K02","nodes":[{"o":["assertions","content","data","derivative","discovery","exports","mechanisms","objects","operations","relations","uncertainty"]},
            {"a":0},{"o":[]},{"o":["field"]},{"s":"é"},{"s":"K02"},{"o":[]},{"o":[]},{"a":0},{"a":0},{"o":[]},{"a":0},{"a":0}]});
        let tree=crate::owned_decode::creator_tree::expand(&wire)?;
        let context=json!({"availableAssets":{},"availableResources":{},"fittedKnowledge":{},"fittedResources":{},"nativeKernels":[],
            "observedMechanisms":[],"retainedVocalKnowledge":{},"semanticReferences":{},"task":{"objective":{"identity":"é"},"evidence":[]}});
        let lesson=json!({"schema":"asterion.creator-full-construction-lesson/1","role":"native-construction",
            "brief":serde_json::to_string(&context)?,"answer":serde_json::to_string(&tree)?});
        let req=json!({"proposal":{"architecture":{"source":{"ownedArchitecture":{"vocabulary":264},"ownedAssets":{"tokenizer":{"merges":[]}}}},
            "acquisition":{"maximum_sample_bytes":1<<20}}});
        let fields=full_pair_fields(&req,&lesson,&mut b)?;
        let token=|value:&Value|value.as_i64().unwrap();
        let decode=|values:&Value|values.as_array().unwrap().iter().filter_map(|v|{
            let n=token(v);(8..264).contains(&n).then(||(n-8)as u8)
        }).collect::<Vec<_>>();
        assert_eq!(decode(&fields["brief_tokens"]["values"]),serde_json::to_vec(&context)?);
        assert_eq!(decode(&fields["tokens"]["values"]),serde_json::to_vec(&wire)?);
        assert_eq!(fields["targets"]["values"].as_array().unwrap().last().unwrap(),2);
        let mut wrong=lesson;wrong["brief"]=json!("{}");assert!(full_pair_fields(&req,&wrong,&mut b).is_err());
        Ok(())
    }
}
