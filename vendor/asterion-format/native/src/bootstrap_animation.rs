//! Private digital E04 lowering over authenticated acquisition journals.
//! Independent release, G06, and any physical K06 qualification are elsewhere.
use super::super::parse;
use super::finish::{contract, symbolically_bind};
use super::*;

#[path = "bootstrap_animation_evidence.rs"]
mod evidence;
#[path = "bootstrap_animation_graphs.rs"]
mod graphs;
#[path="bootstrap_animation_spatial_seed.rs"]pub(super) mod spatial_seed;

/// Fresh signed E04 source semantics; old numerical graphs and source
/// identifiers remain reopenable. The exact profile family marks the
/// acquired production mechanism whose typed appearance inputs were taught.
pub(super) fn derive_appearance_memory_seed(definition:&mut Value,tier:&str,b:&mut Budget<'_>)->Result<()>{
    use crate::owned_animation_corpus::appearance_memory::{FAMILY_SUFFIX,MARKER};
    let base=tier.strip_suffix(FAMILY_SUFFIX).filter(|v|matches!(*v,"professional"|"large"|"studio")).ok_or("E_TYPE: actual E04 appearance source tier")?;
    if definition["profile"]!="E04"||definition["sourceTier"]["id"]!=base{return Err("E_INTEGRITY: exact prior E04 source tier".into());}
    let profile=&mut definition["animationProfile"];
    let family=nonempty(profile,"id")?.to_owned();
    if family.ends_with(FAMILY_SUFFIX)||profile.get("appearanceMemory").is_some(){return Err("E_INTEGRITY: appearance source already evolved".into());}
    profile["id"]=json!(format!("{family}{FAMILY_SUFFIX}"));profile["appearanceMemory"]=json!(MARKER);
    let architecture=nonempty(definition,"architecture")?.to_owned();
    let row=definition["programs"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["operation"]==architecture)).ok_or("E_MODEL: actual E04 source architecture provider")?;
    let source=row["program"]["body"]["bindings"].as_array_mut().and_then(|rows|rows.iter_mut().find(|r|r["name"]=="source")).and_then(|r|r.pointer_mut("/value/args/0/value")).ok_or("E_MODEL: exact owned E04 source profile")?;
    if source["animationProfile"]["id"]!=family||source["animationProfile"].get("appearanceMemory").is_some(){return Err("E_INTEGRITY: competing E04 source profile".into());}
    source["animationProfile"]["id"]=json!(format!("{family}{FAMILY_SUFFIX}"));
    source["animationProfile"]["appearanceMemory"]=json!(MARKER);
    definition["sourceTier"]["id"]=json!(tier);definition["sourceTier"]["derivedFromSourceTier"]=json!(base);
    definition["sourceTier"]["nativeAppearanceMemoryCurriculum"]=json!(MARKER);
    b.charge(4096,0)?;Ok(())
}

pub(super) fn observations(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<()> {
    evidence::read(request, work, b)?;
    Ok(())
}

fn bound(v: &Value) -> Result<u64> {
    v.as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or_else(|| "E_MODEL: bounded E04 resource".into())
}

fn optional_tensor_boundary(boundary:&mut Value,graph:&Value)->Result<()>{
    if !graph["nodes"].as_array().ok_or("E_MODEL: actual animation specialist graph")?.iter()
        .any(|node|node["attrs"].get("optionalSpecialist").is_some()){return Ok(());}
    let ports=graph["inputs"].as_object().ok_or("E_MODEL: animation specialist inputs")?;
    boundary["preconditions"]=json!(ports.keys().map(|name|json!({"op":"or","terms":[
        {"op":"present","value":{"path":format!("/{name}")}},
        {"op":"present","value":{"path":format!("/tensors/{name}")}}]})).collect::<Vec<_>>());
    Ok(())
}

fn add_heads(em: &mut Emitter<'_>, arch: &Value, lex: &Value, b: &mut Budget<'_>) -> Result<Value> {
    let profile = &arch["source"]["animationProfile"];
    let label = nonempty(profile, "id")?;
    let steps = bound(&profile["steps"])?;
    let maximum = bound(&profile["maximum_steps"])?;
    if steps > maximum
        || label.len() > 128
        || !label
            .bytes()
            .all(|v| v.is_ascii_alphanumeric() || matches!(v, b'.' | b'-' | b'_'))
    {
        return Err("E_MODEL: invalid E04 resource profile".into());
    }
    let mut refs = json!({});
    let heads = graphs::recover(arch, b)?;
    for (key, head) in heads {
        let name = format!("owned/{label}/{key}");
        let graph = em.fill(arch, head)?;
        let ports = |k: &str| -> Result<Vec<&str>> {
            Ok(object(&graph, k)?.keys().map(String::as_str).collect())
        };
        let (program, kernel, mut boundary) = match key {
            "context" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":lex});
                p["encoder"] = graph;
                (
                    p,
                    "sequence.encode",
                    contract("e04", &name, &["text"], &["context", "mask", "tokenCount"]),
                )
            }
            "flow" | "flow-source" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "owned_architecture":graph["owned_architecture"],"integration":{"state":"state","time":"time","timeShape":[1],
                    "velocity":"velocity","output":"state","steps":steps,"maximumSteps":maximum,"method":"heun"}});
                let boundary = contract("e04", &name, &ports("inputs")?, &["state"]);
                p["field"] = graph;
                (p, "tensor.flow", boundary)
            }
            _ => {
                let boundary = contract("e04", &name, &ports("inputs")?, &ports("outputs")?);
                (graph, "tensor.program", boundary)
            }
        };
        if kernel=="tensor.program"{optional_tensor_boundary(&mut boundary,&program)?;}
        if kernel=="tensor.flow"{optional_tensor_boundary(&mut boundary,&program["field"])?;}
        refs[key] = json!(em.mechanism(&name, program, kernel, boundary, true, b)?);
    }
    if em.primary.len() != 12 {
        return Err("E_MODEL: E04 has an unbound learned head".into());
    }
    let name = format!("owned/{label}/export");
    let encode = json!({"schema":"asterion.codec/1","format":"apng","layout":"NCTHW","sampleDomain":"signed-unit",
        "plays":1,"input":"media"});
    refs["export"] = json!(em.mechanism(
        &name,
        encode,
        "media.encode",
        contract(
            "e04",
            &name,
            &["media", "durations"],
            &["bytes", "mime", "sha256", "format", "metadata"]
        ),
        false,
        b
    )?);
    Ok(refs)
}

fn production(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    mut refs: Value,
    templates: &mut Value,
    b: &mut Budget<'_>,
) -> Result<String> {
    let source = &arch["source"];
    let profile = &source["animationProfile"];
    let count = bound(&profile["context_capacity"])?;
    let nodes = bound(&profile["construction"]["nodes"])?;
    let width = bound(&source["ownedArchitecture"]["context_width"])?;
    refs["owner"] = json!(namespace);
    for (i, key) in ["frames", "height", "width"].iter().enumerate() {
        refs[*key] = profile["extent"][i].clone();
    }
    refs["latent"] = arch["programs"]["temporal-flow"]["inputs"]["state"]["shape"].clone();
    refs["contextShape"] = json!([1, count + nodes, width]);
    refs["contextPad"] = json!(nodes * width);
    refs["maskShape"] = json!([1, 1, 1, count + nodes]);
    refs["maskPad"] = json!(nodes);
    let mut controller = templates["animation"].take();
    symbolically_bind(&mut controller, &refs)?;
    crate::knowledge_media::bind(&mut controller,&mut templates["productionContract"],
        super::finish::contract("e04","produce/animation",&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone(),
        "clip","animation.transfer")?;
    let id = em.mechanism(
        "produce/animation",
        controller,
        "native.program",
        templates["productionContract"].take(),
        true,
        b,
    )?;
    em.records["mechanisms"][&id]["payload"]["mode"] = json!("creative");
    let roots = em.exports["produce/animation"]["closureRoots"]
        .as_array_mut()
        .ok_or("E_INTERNAL: E04 dependencies")?;
    for key in ["context", "flow", "decode", "export"] {
        roots.push(json!({"table":"mechanisms","id":refs[key]}));
    }
    let production=em.object("production","owned:production-interface",json!({
        "title":"Animation","actions":{"produce":{"operation":"produce/animation","mode":"creative"}},
        "actionLabels":{"produce":"Create an animation clip"},"inputSlots":[],
        "parameterControls":[{"id":"instruction","label":"Motion brief","type":"text"},
            {"id":"frameRate","label":"Frames per second","type":"integer","minimum":1,"maximum":65535}],
        "nativeStateRetained":true,"contextCapacity":count,"extent":profile["extent"],
        "mechanism":id}),b)?;
    em.object("catalog","owned:request-catalog",json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":"Animation"}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            "produce/animation":{"input_schema":{"type":"object","properties":{
                "instruction":{"type":"string","minLength":1,"maxLength":count-2},
                "frameRate":{"type":"integer","minimum":1,"maximum":65535}},
                "required":["instruction","frameRate"],"additionalProperties":false},"referents":[production]}}}),b)
}

fn retain(
    em: &mut Emitter<'_>,
    observed: Vec<evidence::Observation>,
    refs: &Value,
    b: &mut Budget<'_>,
) -> Result<(Vec<String>, BTreeSet<String>)> {
    let mut roots = BTreeSet::new();
    let mut examples = Vec::new();
    let mut ids = Vec::new();
    for (i, study) in observed.iter().enumerate() {
        for (role, mime, raw) in [
            ("Digital animation", "image/apng", &study.clip),
            ("Original annotations", "application/json", &study.notes),
        ] {
            let sha = hash(raw);
            let chunk = em.chunk(raw, b)?;
            roots.insert(nonempty(&chunk, "chunk")?.to_owned());
            let name = format!("artifact/{i}/{role}");
            let resource = em.object(
                &format!("{name}/resource"),
                "native:resource",
                json!({"mime":mime,"size":raw.len(),"sha256":sha,"chunks":[chunk]}),
                b,
            )?;
            let artifact=em.object(&name,"native:representation",json!({
                "title":role,"mime":mime,"resource":resource,"bytes":raw.len(),"sha256":sha,"evidence":[sha]}),b)?;
            ids.push(sha);
            examples.push(json!({"object":artifact,"label":role}));
        }
    }
    let mut studies = Vec::new();
    // Construction material only. In particular a spatial planner's examples
    // are not contact, camera, tracking or temporal accuracy measurements.
    for (role, heads) in [
        ("movement", &["context", "flow", "decode"][..]),
        ("continuity", &["flow-source", "source-encode", "clip-encoder"][..]),
        ("contact", &["native-construction", "spatial-motion"][..]),
        (
            "camera",
            &["spatial-scene", "artwork-source", "artwork-correspondence"][..],
        ),
        ("correction", &["edit-localization"][..]),
    ] {
        let mechanisms = heads
            .iter()
            .map(|k| nonempty(refs, k))
            .collect::<Result<Vec<_>>>()?;
        studies.push(em.object(
            &format!("study/{role}"),
            "owned:mechanism-study",
            json!({
            "title":role,"competencies":[role],"mechanism":mechanisms,"evidence":ids,
            "status":"construction-evidence","demonstrations":examples}),
            b,
        )?);
    }
    Ok((studies, roots))
}

pub(super) fn compile(
    target: Acquired<'_>,
    resolver: Option<(Acquired<'_>, &str)>,
    namespace: &str,
    epoch: u64,
    maximum: u64,
    sink: &mut dyn FnMut(&[u8]) -> Result<()>,
    b: &mut Budget<'_>,
    c: &AtomicBool,
) -> Result<Vec<u8>> {
    if maximum == 0 || target.registry["profile"] != "E04" || target.request["profile"] != "E04" {
        return Err("E_PERMISSION: authorized E04 target required".into());
    }
    let arch = &target.request["proposal"]["architecture"];
    let source = &arch["source"];
    let assets = &source["ownedAssets"];
    let observed = evidence::read(target.request, target.work, b)?;
    let (lex, token_pin) = tokenizer(
        assets,
        bound(&source["ownedArchitecture"]["vocabulary"])?,
        b,
    )?;
    let mut em = new_emitter(namespace.parse()?, target.registry, maximum, sink, b)?;
    let mut templates = parse(include_bytes!("bootstrap_animation.json"), b)?;
    for key in [
        "sequence.encode",
        "media.encode",
        "tensor.flow",
        "profileContract",
    ] {
        em.templates[key] = templates[key].take();
    }
    em.acquired(target.request, target.proof, target.work, None, b)?;
    let refs = add_heads(&mut em, arch, &lex, b)?;
    let catalog = production(&mut em, arch, namespace, refs.clone(), &mut templates, b)?;
    let (studies, roots) = retain(&mut em, observed, &refs, b)?;
    // Explicit studio inputs use the target's own learned context encoder.
    // Preserve a previously paired edition only when the exact separate
    // interpreter was actually supplied under its authenticated lease.
    if let Some((writer, scope_sha256)) = resolver {
    finish::paired(
        em,
        writer,
        scope_sha256,
        epoch,
        &catalog,
        &token_pin,
        studies,
        roots,
        &assets["initialAnimation"]["declaredBoundaries"],
        b,
        c,
    )
    } else {
    finish::direct_specialist(
        em,
        epoch,
        &catalog,
        &token_pin,
        studies,
        roots,
        &assets["initialAnimation"]["declaredBoundaries"],
        b,
        c,
    )
    }
}

/// Exact inference cuts from the optimizer's seven owned training graphs.
pub(super) fn corpus_publication_heads(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    if !crate::owned_animation_corpus::enabled(arch){return Err("E_SCOPE: actual animation corpus heads".into());}
    let source=&arch["source"];let profile=&source["animationProfile"];
    let label=nonempty(profile,"id")?;let steps=bound(&profile["steps"])?;let maximum=bound(&profile["maximum_steps"])?;
    if steps>maximum{return Err("E_MODEL: animation flow step range".into());}
    let lex=super::tokenizer(&source["ownedAssets"],source["ownedArchitecture"]["vocabulary"].as_u64().ok_or("E_MODEL: animation vocabulary")?,b)?.0;
    let mut out=serde_json::Map::new();
    for (role,graph) in graphs::recover(arch,b)?{
        b.branch()?;let name=format!("owned/{label}/{role}");
        let boundary=|inputs:&[&str],outputs:&[&str]|contract("e04",&name,inputs,outputs);
        let ports=|k:&str|->Result<Vec<&str>>{Ok(object(&graph,k)?.keys().map(String::as_str).collect())};
        let (program,kernel,mut c)=match role{
            "context"=>(json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                "context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":lex,"encoder":graph}),
                "sequence.encode",boundary(&["text"],&["context","mask","tokenCount"])),
            "flow"|"flow-source"=>(json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","owned_architecture":graph["owned_architecture"],
                "integration":{"state":"state","time":"time","timeShape":[1],"velocity":"velocity","output":"state","steps":steps,"maximumSteps":maximum,"method":"heun"},"field":graph}),
                "tensor.flow",boundary(&ports("inputs")?,&["state"])),
            _=>(graph.clone(),"tensor.program",boundary(&ports("inputs")?,&ports("outputs")?)),
        };
        if matches!(kernel,"tensor.program"|"tensor.flow"){optional_tensor_boundary(&mut c,&graph)?;}
        if role=="spatial-motion"&&profile["nativeSpatialMotion"]==crate::owned_spatial_rotation::MARKER{
            let name=format!("owned/{label}/spatial-rotation");
            let samples=usize::try_from(profile["extent"][0].as_u64().ok_or("E_MODEL: actual spatial motion samples")?)?;
            let tokens=graph["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: actual spatial motion token capacity")?;
            let policy=json!({"beam_width":3,"max_tokens":tokens,"max_grammar_states":65536,"max_interpretations":3,
                "plausibility_log_margin":4.0,"structural_progress":true,"revision":hash(&serde_json::to_vec(&crate::owned_spatial_rotation::schema(samples))?)});
            let decoder=json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                "token_input":"tokens","logits_output":"logits","context_inputs":{"native":"context_tensor","native_mask":"context_mask"},
                "tokenizer":lex,"policy":policy,"forward":graph,"schema":crate::owned_spatial_rotation::schema(samples)});
            let c=contract("e04",&name,&["context_tensor","context_mask"],&["complete","values","decode_policy","bounded_search"]);
            if profile["nativeSpatialTranslation"]==crate::owned_spatial_translation::MARKER{
                let travel_name=format!("owned/{label}/spatial-translation");let mut travel=decoder.clone();
                travel["schema"]=crate::owned_spatial_translation::schema(samples);
                travel["policy"]["revision"]=json!(hash(&serde_json::to_vec(&travel["schema"])?));
                let c=contract("e04",&travel_name,&["context_tensor","context_mask"],&["complete","values","decode_policy","bounded_search"]);
                out.insert("spatial-translation".into(),json!({"operation":travel_name,"program":travel,"graph":graph,"kernel":"sequence.decode","contract":c}));
            }
            out.insert("spatial-rotation".into(),json!({"operation":name,"program":decoder,"graph":graph,"kernel":"sequence.decode","contract":c}));
        }
        out.insert(role.into(),json!({"operation":name,"program":program,"graph":graph,"kernel":kernel,"contract":c}));
    }Ok(Value::Object(out))
}
pub(super) fn corpus_auxiliary_operations(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    let source=&arch["source"];let profile=&source["animationProfile"];let label=nonempty(profile,"id")?;
    let namespace=nonempty(source,"namespace")?;let count=bound(&profile["context_capacity"])?;
    let nodes=bound(&profile["construction"]["nodes"])?;let width=bound(&source["ownedArchitecture"]["context_width"])?;
    let prefix="animation-acquired:animation-production/";
    let mut refs=json!({"owner":namespace,"latent":arch["programs"]["temporal-flow"]["inputs"]["state"]["shape"],
        "contextShape":[1,count+nodes,width],"contextPad":nodes*width,"maskShape":[1,1,1,count+nodes],"maskPad":nodes});
    for k in ["context","flow","decode","export"]{refs[k]=json!({"nativeRef":format!("{prefix}{k}")});}
    for(i,k)in["frames","height","width"].iter().enumerate(){refs[*k]=profile["extent"][i].clone();}
    let mut templates=parse(include_bytes!("bootstrap_animation.json"),b)?;
    let mut controller=templates["animation"].take();symbolically_bind(&mut controller,&refs)?;
    let mut boundary=templates["productionContract"].take();
    crate::knowledge_media::bind(&mut controller,&mut boundary,contract("e04","produce/animation",&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone(),"clip","animation.transfer")?;
    let name=format!("owned/{label}/export");
    let op=|name:&str,kernel:&str,program:Value,c:Value,deps:Vec<String>,mode:&str|json!({
        "schema":"asterion.acquired-animation-production-operation/1","operation":name,"kernel":kernel,"program":program,"contract":c,"dependencies":deps,"mode":mode});
    Ok(json!({
        "export":op(&name,"media.encode",json!({"schema":"asterion.codec/1","format":"apng","layout":"NCTHW","sampleDomain":"signed-unit","plays":1,"input":"media"}),
            contract("e04",&name,&["media","durations"],&["bytes","mime","sha256","format","metadata"]),vec![],"deterministic"),
        "producer":op("produce/animation","native.program",controller,boundary,["context","flow","decode","export"].iter().map(|k|format!("{prefix}{k}")).collect(),"creative")
    }))
}

/// Reuse the production head recovery before a proposed spatial growth.
pub(super) fn validate_growth(arch:&Value,b:&mut Budget<'_>)->Result<()>{graphs::recover(arch,b).map(|_|())}

#[cfg(test)]
mod appearance_source_tests{
    use super::*;
    use std::io::Read;
    #[test]fn appearance_source_editions_keep_exact_numerical_graphs_and_admission_contract()->Result<()>{
        use crate::owned_animation_corpus::appearance_memory::{FAMILY_SUFFIX,MARKER};
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:2<<30,..Default::default()},&c);
        for (base,bytes) in [("professional",include_bytes!("animation_training_seed_professional.json.gz").as_slice()),("large",include_bytes!("animation_training_seed_large.json.gz").as_slice()),("studio",include_bytes!("animation_training_seed_studio.json.gz").as_slice())]{
            let mut raw=Vec::new();flate2::read::GzDecoder::new(bytes).read_to_end(&mut raw)?;let mut d:Value=serde_json::from_slice(&raw)?;
            let extract=|v:&Value,name:&str|v["programs"].as_array().unwrap().iter().find(|row|row["operation"]==v["architecture"]).unwrap()["program"]["body"]["bindings"].as_array().unwrap().iter().find(|row|row["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
            let graph=extract(&d,"architecture");let source=extract(&d,"source");let params=d["sourceTier"]["declaredTrainableParameters"].clone();
            let physical=d["sourceTier"]["physicalBytesForFullRetainedAndRollbackBanks"].clone();let tier=format!("{base}{FAMILY_SUFFIX}");
            derive_appearance_memory_seed(&mut d,&tier,&mut b)?;
            assert_eq!(extract(&d,"architecture"),graph);assert_eq!(d["sourceTier"]["derivedFromSourceTier"],base);
            assert_eq!(d["sourceTier"]["declaredTrainableParameters"],params);assert_eq!(d["sourceTier"]["physicalBytesForFullRetainedAndRollbackBanks"],physical);
            let newer=extract(&d,"source");assert_eq!(newer["animationProfile"]["adjacentDifferences"],source["animationProfile"]["adjacentDifferences"]);
            assert_eq!(newer["animationProfile"]["appearanceMemory"],MARKER);assert!(newer["animationProfile"]["id"].as_str().unwrap().ends_with(FAMILY_SUFFIX));
        }Ok(())
    }
}
