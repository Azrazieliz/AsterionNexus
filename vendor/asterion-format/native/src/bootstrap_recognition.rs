//! E08 private Genesis: exactly trained perception and interpretation
//! graphs. Original evidence and held-out verification are separate. No
//! uncalibrated score here can authorize a Character identity or a write.
use super::super::{parse, storage};
use super::finish::{contract, symbolically_bind};
use super::super::recognition_supervision as supervision;
use super::*;

#[path = "bootstrap_recognition_evidence.rs"]
mod evidence;
#[path = "bootstrap_recognition_graphs.rs"]
mod graphs;
#[path = "bootstrap_recognition_routing.rs"]
mod routing;

pub(super) fn source_bound(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<bool> {
    if request["profile"] != "E08"
        || request["proposal"]["architecture"]["source"]["ownedAssets"]
            .get("initialRecognition")
            .is_none()
    {
        return Ok(false);
    }
    evidence::observe(request, work, b)?;
    Ok(true)
}

fn extent(v: &Value) -> Result<u64> {
    v.as_u64()
        .filter(|v| (1..=1 << 20).contains(v))
        .ok_or_else(|| "E_MODEL: bounded E08 extent".into())
}

fn heads(em: &mut Emitter<'_>, arch: &Value, lex: &Value, b: &mut Budget<'_>) -> Result<Value> {
    let profile = &arch["source"]["recognitionProfile"];
    let label = nonempty(profile, "id")?;
    if label.len() > 64
        || !label
            .bytes()
            .all(|v| v.is_ascii_alphanumeric() || matches!(v, b'-' | b'_'))
    {
        return Err("E_MODEL: bounded E08 resource identifier".into());
    }
    let mut refs = json!({});
    let mut declarations=json!({});
    for (key, g) in graphs::recover(arch, b)? {
        let name = format!("owned/{label}/{key}");
        let graph = em.fill(arch, g)?;
        let ports = |k: &str| -> Result<Vec<&str>> {
            Ok(object(&graph, k)?.keys().map(String::as_str).collect())
        };
        let mut boundary = contract("e08", &name, &ports("inputs")?, &ports("outputs")?);
        let declared=routing::declarations(&graph)?;
        if !declared.is_empty(){
            routing::routed_boundary(&mut boundary,&ports("inputs")?);
            declarations[key]=json!(declared);
        }
        refs[key] = json!(em.mechanism(&name, graph, "tensor.program", boundary, true, b)?);
    }
    refs["specialistDeclarations"]=declarations;
    if em.primary.len() != 5 {
        return Err("E_MODEL: E08 all acquired heads required".into());
    }
    let name = format!("owned/{label}/lexical");
    // Sentinels belong to sequence encoding. The controller checks the
    // complete encoded length then removes BOS/EOS for literal brief ports.
    let capacity = extent(&profile["context_capacity"])? + 2;
    let encode = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","encode_only":true,
       "token_capacity":capacity,"context_encode":{"input":"text","textOnly":true},"tokenizer":lex});
    refs["lexical"] = json!(em.mechanism(
        &name,
        encode,
        "sequence.encode",
        contract("e08", &name, &["text"], &["tokens", "mask", "tokenCount"]),
        false,
        b
    )?);
    Ok(refs)
}

/// A 2D edition has no learned uncertainty/depth head. Fixed zero slots
/// only preserve the existing typed decoder's input layout; every consumer
/// receives their explicit unobserved meaning alongside the observation.
fn restrict_2d(program: &mut Value) -> Result<()> {
    let rows = program.pointer_mut("/body/value/bindings").and_then(Value::as_array_mut)
        .ok_or("E_MODEL: E08 production bindings")?;
    let typed = rows.iter_mut().find(|row| row["name"] == "typedInput")
        .ok_or("E_MODEL: E08 typed construction input")?;
    let uncertainty = typed.pointer_mut("/value/fields/fields/fields/values/value/body/then/args/1")
        .ok_or("E_MODEL: E08 typed uncertainty coordinates")?;
    if uncertainty["op"] != "map" || uncertainty.pointer("/body/value/path") != Some(&json!("/variance/values")) {
        return Err("E_MODEL: unexpected E08 uncertainty projection".into());
    }
    *uncertainty = json!({"op":"const","value":[0,0,0,0]});
    for path in [
        "/body/value/body/body/fields/objects/items/0/fields/payload/args/0/fields",
        "/body/value/body/body/fields/objects/items/1/fields/payload/fields",
    ] {
        let fields = program.pointer_mut(path).and_then(Value::as_object_mut)
            .ok_or("E_MODEL: E08 result supervision fields")?;
        fields.insert("supervision".into(), json!({"op":"const","value":supervision::OBSERVED_2D}));
        fields.insert("unobservedFields".into(), json!({"op":"const","value":supervision::UNOBSERVED}));
        fields.insert("constructionFieldStatus".into(), json!({"op":"const","value":{
            "reservedIndices":[4,5,6,7],"status":"unobserved","placeholder":0,"uncertaintyEstimate":false}}));
    }
    Ok(())
}

fn production(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    mut refs: Value,
    lex: &Value,
    mut program: Value,
    b: &mut Budget<'_>,
) -> Result<String> {
    let source = &arch["source"];
    let observed_2d = supervision::two_dimensional(source)?;
    let profile = &source["recognitionProfile"];
    let spec = &source["ownedArchitecture"];
    let c = extent(&profile["context_capacity"])?;
    let t = extent(&profile["token_capacity"])?;
    let n = extent(&profile["construction"]["nodes"])?;
    let l = extent(&profile["construction"]["label_tokens"])?;
    let q = extent(&spec["instances"])?;
    let w = extent(&spec["context_width"])?;
    let v = extent(&spec["vocabulary"])?;
    let channels = extent(&spec["input_channels"])?;
    let height = extent(&profile["extent"][0])?;
    let width = extent(&profile["extent"][1])?;
    let m = c + n + q;
    if c < 2
        || !matches!(channels, 3 | 4)
        || [n * n, n * l, t * v, m * w, height * width * channels]
            .iter()
            .any(|&x| x > 1 << 20)
    {
        return Err("E_MODEL: E08 resource dimensions".into());
    }
    let sample = &arch["programs"]["native-observation"]["inputs"];
    if sample["tokens"]["shape"] != json!([1, t])
        || sample["labels"]["shape"] != json!([1, n, l])
        || sample["fields"]["shape"] != json!([1, n, 16])
        || sample["valid"]["shape"] != json!([1, n])
        || sample["adjacency"]["shape"] != json!([1, n, n])
    {
        return Err("E_MODEL: E08 operational and acquired observation extents differ".into());
    }
    let pieces = object(lex, "pieces")?;
    let mut addresses = Vec::new();
    for i in 0..n {
        // Source-local query indices are labels, never canonical names.
        let index = i
            .to_string()
            .bytes()
            .map(|b| u64::from(b) + 8)
            .collect::<Vec<_>>();
        if index.len() as u64 > l {
            return Err("E_MODEL: E08 query address exceeds lexical extent".into());
        }
        addresses.push(index);
    }
    // The production route reads authenticated ranges of the selected original.
    // The much smaller hex-encoded supervision page has no bearing on the
    // native import or the reader. Pin matching read and decode grants into
    // the interface and mechanism. Invocation can still narrow either budget.
    let source_bytes = b.limits.read_bytes.min(i64::MAX as u64);
    let source_pixels = b.limits.work.min(1u64 << 52);
    if source_bytes == 0 || source_pixels == 0 {
        return Err("E_RESOURCE_EXHAUSTED: no E08 original reader grant".into());
    }
    refs["sourceByteGrant"] = json!(source_bytes);
    refs["sourcePixelGrant"] = json!(source_pixels);
    refs["owner"] = json!(namespace);
    refs["pieces"] = json!((0..pieces.len())
        .map(|i| &pieces[&(i + 8).to_string()])
        .collect::<Vec<_>>());
    refs["symbols"] = json!(pieces.len() + 8);
    refs["vocabulary"] = json!(v);
    refs["height"] = json!(height);
    refs["width"] = json!(width);
    refs["channels"] = json!(channels);
    refs["tokens"] = json!(t);
    refs["instances"] = json!(q);
    refs["nodes"] = json!(n);
    refs["labelSize"] = json!(l);
    refs["contextSize"] = json!(c);
    refs["left"] = json!(c - c / 2);
    refs["right"] = json!(c / 2);
    refs["queryLabels"] = json!(addresses);
    refs["valid"] = json!((0..n).map(|i| u8::from(i < q)).collect::<Vec<_>>());
    refs["typedShape"] = json!([1, c + n, w]);
    refs["maskShape"] = json!([1, 1, 1, m]);
    if observed_2d { restrict_2d(&mut program)?; }
    symbolically_bind(&mut program, &refs)?;
    // Keep the acquired sixteen field coordinates, labels, adjacency and
    // every learned invocation unchanged. Genesis has no acquired relation
    // calibration/feature contract. Retain independent geometric evidence
    // alongside its actual mask output; never relabel it learned conditioning.
    let variable=|name:&str|json!({"op":"var","name":name});
    let selected=|name:&str,path:&str|json!({"op":"get","value":variable(name),"path":path});
    let source_pin=json!({"op":"record","fields":{
        "namespace":selected("info","/namespace"),"revision":selected("info","/revision"),"object":selected("source","/object")}});
    let bindings=program.pointer_mut("/body/value/bindings").and_then(Value::as_array_mut)
        .ok_or("E_MODEL: actual recognition production bindings")?;
    let maximum_pixels=bindings.iter().find(|row|row["name"]=="projected")
        .and_then(|row|row.pointer("/value/value/body/request/args/1/fields/maximumPixels")).cloned()
        .ok_or("E_MODEL: actual recognition source pixel grant")?;
    let position=bindings.iter().position(|row|row["name"]=="perception").ok_or("E_MODEL: actual recognition perception binding")?;
    bindings.insert(position+1,json!({"name":"relational","value":{"op":"image.recognition-relations","request":{"op":"record","fields":{
        "schema":{"op":"const","value":"asterion.recognition-relational-observation/1"},
        "source":source_pin,"sourceSha256":selected("projected","/sourceSha256"),
        "sourceExtent":{"op":"array","items":[selected("projected","/native/height"),selected("projected","/native/width")]},
        "logits":selected("perception","/mask_logits"),"calibration":{"op":"const","value":null},
        "scorePolicy":{"op":"const","value":"unvalidated-logit-sigmoid"},"thresholdLogit":{"op":"const","value":0.0},
        "maximumPixels":maximum_pixels,"maximumRegions":{"op":"const","value":q}
    }}}}));
    let op = "produce/identification";
    let mut boundary = contract(
        "e08",
        op,
        &[
            "instruction",
            "nativeInputs",
            "seed",
            "revision",
            "condition",
            "prior",
        ],
        &["objects", "artifacts", "outputs", "construction", "state"],
    );
    // derivativeAction projects only *declared* inputs. Keep the two optional
    // prompts in the contract, without requiring direct operators to supply
    // empty strings. Mutually exclusive prompts are checked by the controller.
    boundary["preconditions"]
        .as_array_mut()
        .ok_or("E_INTERNAL: E08 prompt preconditions")?
        .truncate(4);
    boundary["inputs"]["visualKnowledge"]=contract("e08",op,&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone();
    let fields=program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields")
        .filter(|f|f.is_object()).ok_or("E_MODEL: recognition construction")?;
    fields["appearanceComparison"]=json!({"op":"appearance.compare",
        "tensor":{"op":"get","value":{"op":"var","name":"projected"},"path":"/pixels"},
        "models":{"op":"get","value":{"op":"input","path":""},"path":"/visualKnowledge","default":{"op":"const","value":[]}}});
    fields["pixels"]=json!({"op":"record","fields":{
        "shape":{"op":"array","items":[{"op":"const","value":1},{"op":"const","value":4},selected("projected","/native/height"),selected("projected","/native/width")]},
        "source":source_pin,"sourceSha256":selected("projected","/sourceSha256"),
        "sourceRasterRetained":{"op":"const","value":false},"originalResourcePreserved":{"op":"const","value":true}}});
    fields["measurements"]=json!({"op":"record","fields":{"relational":variable("relational")}});
    fields["calibrations"]=json!({"op":"const","value":{"mask_calibration":null}});
    fields["relationalConditioning"]=json!({"op":"const","value":"unavailable-until-compatible-acquired-feature-contract"});
    let routed=routing::route(&mut program,&refs,b)?;
    if routed{
        boundary["inputs"]["activeSpecialists"]=contract("e08",op,&["activeSpecialists"],&[])["inputs"]["activeSpecialists"].clone();
    }
    let id = em.mechanism(op, program, "native.program", boundary, true, b)?;
    em.records["mechanisms"][&id]["payload"]["mode"] = json!("creative");
    let roots = em.exports[op]["closureRoots"]
        .as_array_mut()
        .ok_or("E_INTERNAL: E08 closure")?;
    for k in [
        "lexical",
        "context",
        "perception",
        "native-construction",
        "evidence-context",
        "native-evidence",
    ] {
        roots.push(json!({"table":"mechanisms","id":refs[k]}));
    }
    let mut production_fields=json!({
        "title":"Identification","actions":{"produce":{"operation":op,"mode":"creative"}},
        "actionLabels":{"produce":"Inspect visual evidence"},"inputSlots":[
            {"id":"source","label":"Original image","acceptedMimeTypes":["image/png","image/jpeg","image/webp"],
             "extensions":[],"required":true,"multiple":false,"maxBytes":source_bytes,"nativeRoles":["source"]}],
        "parameterControls":[{"id":"instruction","label":"Observation brief","type":"text"},
          {"id":"condition","label":"Optional cue","type":"text"},{"id":"prior","label":"Or disputed reading","type":"text"}],
        "inputDefaults":{"condition":"","prior":""},"nativeStateRetained":true,"contextCapacity":c,"tokenCapacity":t,
        "queryCount":q,"constructionRows":n,"extent":[height,width],"mechanism":id,
        "identityAuthority":false,"calibration":"pending"});
    if observed_2d {
        production_fields["supervision"]=json!(supervision::OBSERVED_2D);
        production_fields["unobservedFields"]=json!(supervision::UNOBSERVED);
    }
    if routed {
        production_fields["specialistRouting"]=json!({"state":"explicit-route-unqualified","declaredByHead":refs["specialistDeclarations"],
            "default":"all-acquired","identityAuthority":false});
    }
    let production=em.object("production","owned:production-interface",production_fields,b)?;
    let mut catalog=json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":"Identification"}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            "produce/identification":{"input_schema":{"type":"object","properties":{
                "instruction":{"type":"string","minLength":1,"maxLength":c},
                "condition":{"type":"string","maxLength":c/2},
                "prior":{"type":"string","maxLength":c/2}},
                "required":["instruction"],"additionalProperties":false},"referents":[production]}}});
    if routed {
        let ids=refs["specialistDeclarations"].as_object().ok_or("E_MODEL: actual E08 specialist declarations")?.values()
            .filter_map(Value::as_array).flatten().filter_map(Value::as_str).collect::<BTreeSet<_>>();
        catalog["creative_operations"][op]["input_schema"]["properties"]["activeSpecialists"]=json!({"type":"array","items":{"enum":ids}});
    }
    em.object("catalog","owned:request-catalog",catalog,b)
}

pub(super) fn compile(
    target: Acquired<'_>, resolver: Acquired<'_>, scope_sha256: &str, namespace: &str,
    epoch: u64, maximum: u64, sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>, c: &AtomicBool,
) -> Result<Vec<u8>> {
    compile_inner(target,Some((resolver,scope_sha256)),namespace,epoch,maximum,sink,b,c)
}
pub(super) fn compile_direct(
    target: Acquired<'_>, namespace: &str, epoch: u64, maximum: u64,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>, b: &mut Budget<'_>, c: &AtomicBool,
) -> Result<Vec<u8>> {
    compile_inner(target,None,namespace,epoch,maximum,sink,b,c)
}
fn compile_inner(
    target: Acquired<'_>, interpreter: Option<(Acquired<'_>,&str)>, namespace: &str,
    epoch: u64, maximum: u64, sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>, c: &AtomicBool,
) -> Result<Vec<u8>> {
    if target.registry["profile"] != "E08"
        || target.request["profile"] != "E08"
        || target.registry["productionSourceBound"] != true
        || maximum == 0
    {
        return Err("E_PERMISSION: E08 authenticated original observations required".into());
    }
    let arch = &target.request["proposal"]["architecture"];
    let source = &arch["source"];
    let observed_2d = supervision::two_dimensional(source)?;
    let observed = evidence::observe(target.request, target.work, b)?;
    let (lex, token_pin) = tokenizer(
        &source["ownedAssets"],
        extent(&source["ownedArchitecture"]["vocabulary"])?,
        b,
    )?;
    let mut em = new_emitter(namespace.parse()?, target.registry, maximum, sink, b)?;
    let mut templates = parse(include_bytes!("bootstrap_recognition.json"), b)?;
    for k in ["sequence.encode", "profileContract"] {
        em.templates[k] = templates[k].take();
    }
    em.acquired(target.request, target.proof, target.work, None, b)?;
    let refs = heads(&mut em, arch, &lex, b)?;
    let catalog = production(
        &mut em,
        arch,
        namespace,
        refs.clone(),
        &lex,
        templates["recognition"].take(),
        b,
    )?;
    let mut roots = BTreeSet::new();
    let mut artifacts = BTreeMap::new();
    for (sha, (mime, raw)) in observed.originals {
        let chunk = em.chunk(&raw, b)?;
        roots.insert(nonempty(&chunk, "chunk")?.to_owned());
        let res = em.object(
            &format!("artifact/{sha}/resource"),
            "native:resource",
            json!({"mime":mime,"size":raw.len(),"sha256":sha,"chunks":[chunk]}),
            b,
        )?;
        let repr=em.object(&format!("artifact/{sha}"),"native:representation",json!({
            "title":"Original observation","mime":mime,"resource":res,"bytes":raw.len(),"sha256":sha,"evidence":[sha]}),b)?;
        artifacts.insert(sha, repr);
    }
    let mut studies = Vec::new();
    for (role, stage, keys) in [
        ("segmentation", "perception", &["perception"][..]),
        (
            "recognition",
            "native-observation",
            &["context", "evidence-context", "native-evidence"],
        ),
        (
            "correspondence",
            "native-conditioning",
            &[
                "context",
                "native-construction",
                "evidence-context",
                "native-evidence",
            ],
        ),
        ("uncertainty", "perception", &["perception"]),
        (
            "correction",
            "observation-correction",
            &[
                "context",
                "native-construction",
                "evidence-context",
                "native-evidence",
            ],
        ),
    ] {
        if observed_2d && role == "uncertainty" { continue; }
        let pins = &observed.stages[stage];
        let examples = pins
            .iter()
            .map(|sha| json!({"object":artifacts[sha],"label":"Authorized original"}))
            .collect::<Vec<_>>();
        let mechanisms = keys
            .iter()
            .map(|&head| refs[head].clone())
            .collect::<Vec<_>>();
        studies.push(em.object(&format!("study/{role}"),"owned:mechanism-study",json!({
            "title":role,"competencies":[role],"mechanism":mechanisms,"evidence":pins,"status":"construction-evidence",
            "sourceStage":stage,"sampleSha256":observed.pages[stage],"demonstrations":examples}),b)?);
    }
    let mut boundaries=json!(["Uncalibrated spatial observations and bounded token proposals only.",
       "No canonical Character comparison, identity probability, approval or write. Independent calibration and evaluation pending."]);
    if observed_2d {
        boundaries.as_array_mut().ok_or("E_INTERNAL: E08 boundaries")?.push(json!(
            "Observed 2D regions, classes, knownness, boxes and visible points only. Depth and uncertainty are unobserved; no depth or variance prediction head is present."));
    }
    if let Some((resolver,scope_sha256))=interpreter{
        finish::paired(em,resolver,scope_sha256,epoch,&catalog,&token_pin,studies,roots,&boundaries,b,c)
    }else{
        finish::direct_recognition(em,epoch,&catalog,&token_pin,studies,roots,&boundaries,b,c)
    }
}

#[cfg(test)]
mod supervision_tests {
    use super::*;

    #[test]
    fn two_dimensional_production_excludes_uncertainty_reads_and_labels_reserved_coordinates() -> Result<()> {
        let mut template: Value = serde_json::from_slice(include_bytes!("bootstrap_recognition.json"))?;
        let program = &mut template["recognition"];
        restrict_2d(program)?;
        assert_eq!(program.pointer("/body/value/bindings/7/value/fields/fields/fields/values/value/body/then/args/1"),
            Some(&json!({"op":"const","value":[0,0,0,0]})));
        for path in [
            "/body/value/body/body/fields/objects/items/0/fields/payload/args/0/fields",
            "/body/value/body/body/fields/objects/items/1/fields/payload/fields",
        ] {
            let fields = program.pointer(path).ok_or("E_MODEL: E08 scoped test fields")?;
            assert_eq!(fields["supervision"]["value"], supervision::OBSERVED_2D);
            assert_eq!(fields["unobservedFields"]["value"], json!(supervision::UNOBSERVED));
            assert_eq!(fields["constructionFieldStatus"]["value"]["uncertaintyEstimate"], false);
        }
        // A changed program shape must fail closed instead of leaving a
        // hidden read of an untrained uncertainty head.
        assert!(restrict_2d(program).is_err());
        Ok(())
    }
}

/// Reuse the production head recovery before a proposed spatial growth.
pub(super) fn validate_growth(arch:&Value,b:&mut Budget<'_>)->Result<()>{graphs::recover(arch,b).map(|_|())}
/// Native exact role receipt for a capacity planner; it describes acquired
/// graph cuts, never a learned quality or calibration assertion.
#[allow(dead_code)]
pub(super) fn growth_roles(arch:&Value,b:&mut Budget<'_>)->Result<Value>{graphs::growth_roles(arch,b)}
