//! Private initial E03 lowering. The caller must hold both signed leases.
//! A finite, rigged, learned strip window is not a qualified reconstruction.
use super::super::{parse, storage};
use super::finish::{contract, symbolically_bind};
use super::*;

#[path = "bootstrap_geometry_evidence.rs"]
mod evidence;
#[path = "bootstrap_geometry_graphs.rs"]
mod graphs;
#[path = "bootstrap_geometry_specialist.rs"]
mod specialist;
#[path = "bootstrap_geometry_visual_references.rs"]
mod visual_references;
#[path="bootstrap_geometry_hierarchy.rs"]mod hierarchy;

pub(super) fn source_bound(request: &Value, work: &Work, b: &mut Budget<'_>) -> Result<bool> {
    if request["profile"] != "E03"
        || request["proposal"]["architecture"]["source"]["ownedAssets"]
            .get("initialGeometry")
            .is_none()
    {
        return Ok(false);
    }
    evidence::observe(request, work, b)?;
    Ok(true)
}

fn heads(em: &mut Emitter<'_>, arch: &Value, lex: &Value, b: &mut Budget<'_>) -> Result<Value> {
    let profile = &arch["source"]["geometryProfile"];
    let label = nonempty(profile, "id")?;
    if label.len() > 128
        || !label
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'-' | b'_'))
    {
        return Err("E_MODEL: bounded E03 identifier".into());
    }
    let tex = &profile["texture"];
    let maximum = tex["maximum_steps"]
        .as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_MODEL: texture budget")?;
    let steps = tex["steps"]
        .as_u64()
        .filter(|n| (1..=maximum).contains(n))
        .ok_or("E_MODEL: texture steps")?;
    let mut refs = json!({});
    for (key, g) in graphs::recover(arch, b)? {
        let name = format!("owned/{label}/{key}");
        let graph = em.fill(arch, g)?;
        let ports = |k: &str| -> Result<Vec<&str>> {
            Ok(object(&graph, k)?.keys().map(String::as_str).collect())
        };
        let (p, kernel, boundary) = match key {
            "context" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":lex});
                p["encoder"] = graph;
                (
                    p,
                    "sequence.encode",
                    contract("e03", &name, &["text"], &["context", "mask", "tokenCount"]),
                )
            }
            "texture-flow" => {
                let mut p = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "owned_architecture":graph["owned_architecture"],"integration":{"state":"state","time":"time","timeShape":[1],
                    "velocity":"velocity","output":"state","steps":steps,"maximumSteps":maximum,"method":"heun"}});
                let c = contract("e03", &name, &ports("inputs")?, &["state"]);
                p["field"] = graph;
                (p, "tensor.flow", c)
            }
            _ => {
                let c = contract("e03", &name, &ports("inputs")?, &ports("outputs")?);
                (graph, "tensor.program", c)
            }
        };
        refs[key] = json!(em.mechanism(&name, p, kernel, boundary, true, b)?);
    }
    let name = format!("owned/{label}/construction-tokens");
    let encode = json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","encode_only":true,
       "token_capacity":profile["token_capacity"],"context_encode":{"input":"text","textOnly":true},"tokenizer":lex});
    refs["construction-tokens"] = json!(em.mechanism(
        &name,
        encode,
        "sequence.encode",
        contract("e03", &name, &["text"], &["tokens", "mask", "tokenCount"]),
        false,
        b
    )?);
    let name = format!("owned/{label}/glb");
    let codec = json!({"schema":"asterion.codec/1","format":"glb","input":"mesh"});
    refs["glb"] = json!(em.mechanism(
        &name,
        codec,
        "media.encode",
        contract(
            "e03",
            &name,
            &["mesh"],
            &["bytes", "mime", "sha256", "format"]
        ),
        false,
        b
    )?);
    Ok(refs)
}

fn window(
    em: &mut Emitter<'_>,
    arch: &Value,
    namespace: &str,
    mut refs: Value,
    b: &mut Budget<'_>,
) -> Result<String> {
    let profile = &arch["source"]["geometryProfile"];
    let bound = |v: &Value| {
        v.as_u64()
            .filter(|n| (1..=1 << 20).contains(n))
            .ok_or("E_MODEL: E03 bounded extent")
    };
    let width = bound(&arch["source"]["ownedArchitecture"]["context_width"])?;
    let count = bound(&profile["context_capacity"])?;
    let tokens = bound(&profile["token_capacity"])?;
    let append = bound(&profile["construction"]["nodes"])?;
    let v = bound(&profile["vertex_capacity"])?;
    let j = bound(&profile["joint_capacity"])?;
    if v < 3 || j < 2 || v.max(j) > 64 || v.max(j) > tokens || count < 3 {
        return Err("E_MODEL: E03 single-window extent".into());
    }
    let mut incidence = vec![Vec::<u64>::new(); v as usize];
    let mut strip = Vec::new();
    for f in 0..v - 2 {
        let slots = if f % 2 == 0 {
            [f, f + 1, f + 2]
        } else {
            [f + 1, f, f + 2]
        };
        for (i, s) in slots.iter().enumerate() {
            incidence[*s as usize].push(f * 3 + i as u64);
        }
        strip.push(slots);
    }
    refs["owner"] = json!(namespace);
    refs["contextShape"] = json!([1, count + append, width]);
    refs["contextPad"] = json!(append * width);
    refs["maskShape"] = json!([1, 1, 1, count + append]);
    refs["maskPad"] = json!(append);
    refs["textureMask"] = json!([1, 1, 1, count + append + 1]);
    refs["latentShape"] = arch["programs"]["surface-flow"]["inputs"]["state"]["shape"].clone();
    refs["textureShape"] = arch["programs"]["surface-codec"]["inputs"]["media"]["shape"].clone();
    refs["strip"] = json!(strip);
    refs["incidence"] = json!(incidence);
    refs["vertexCount"] = json!(v);
    refs["vertexShape"] = json!([1, v, 3]);
    refs["vertexSize"] = json!(v * 3);
    refs["jointCount"] = json!(j);
    refs["jointShape"] = json!([1, j, 3]);
    refs["jointSize"] = json!(j * 3);
    refs["jointNames"] = json!((0..j).map(|k| format!("pivot-{k}")).collect::<Vec<_>>());
    let mut program = parse(include_bytes!("bootstrap_geometry.json"), b)?;
    symbolically_bind(&mut program, &refs)?;
    let mut boundary = contract(
        "e03",
        "produce/geometry",
        &["instruction", "construction", "seed", "revision"],
        &["objects", "artifacts", "outputs", "construction", "state"],
    );
    crate::knowledge_media::bind(&mut program,&mut boundary,
        contract("e03","produce/geometry",&["visualKnowledge"],&[])["inputs"]["visualKnowledge"].clone(),
        "decoded","image.transfer")?;
    let proposal=program["body"]["value"]["bindings"].as_array_mut()
        .and_then(|v|v.iter_mut().find(|row|row["name"]=="proposal")).ok_or("E_MODEL: E03 rest proposal")?;
    let raw=proposal["value"].take();
    proposal["value"]=json!({"op":"geometry.proportions","vertices":v,"joints":j,"tensor":raw,"models":{"op":"get",
        "value":{"op":"input","path":""},"path":"/visualKnowledge","default":{"op":"const","value":[]}}});
    let id = em.mechanism(
        "produce/geometry",
        program,
        "native.program",
        boundary,
        true,
        b,
    )?;
    em.records["mechanisms"][&id]["payload"]["mode"] = json!("creative");
    let roots = em.exports["produce/geometry"]["closureRoots"]
        .as_array_mut()
        .ok_or("E_INTERNAL: geometry dependencies")?;
    for k in [
        "context",
        "construction-tokens",
        "geometry",
        "texture-material",
        "texture-flow",
        "texture-decode",
        "glb",
    ] {
        roots.push(json!({"table":"mechanisms","id":refs[k]}));
    }
    let production=em.object("production","owned:production-interface",json!({
        "title":"Geometry","actions":{"produce":{"operation":"produce/geometry","mode":"creative"}},
        "actionLabels":{"produce":"Build a rigged surface strip"},"inputSlots":[],
        "parameterControls":[{"id":"instruction","label":"Surface brief","type":"text"},{"id":"construction","label":"Construction sequence","type":"text"}],
        "nativeStateRetained":true,"tokenCapacity":tokens,"contextCapacity":count,
        "vertices":v,"joints":j,"mechanism":id}),b)?;
    em.object("catalog","owned:request-catalog",json!({
        "namespace":namespace,"records":{"objects":[{"id":production,"label":"Geometry"}],
            "assertions":[],"relations":[],"mechanisms":[]},"query_limit":32,
        "max_query_depth":1,"max_patch_changes":1,"query_pointers":["","/payload"],
        "traversal_roles":[],"editable_fields":{},"protected":{},"permitted_effects":[],
        "retention":"preserve","canonical_maintenance":false,"creative_operations":{
            "produce/geometry":{"input_schema":{"type":"object","properties":{
                "instruction":{"type":"string","minLength":1,"maxLength":count-2},
                "construction":{"type":"string","minLength":1,"maxLength":tokens-2}},
                "required":["instruction","construction"],"additionalProperties":false},"referents":[production]}}}),b)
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
    if target.registry["profile"] != "E03"
        || target.request["profile"] != "E03"
        || target.registry["productionSourceBound"] != true
        || maximum == 0
    {
        return Err("E_PERMISSION: E03 authenticated observations required".into());
    }
    let arch = &target.request["proposal"]["architecture"];
    let source = &arch["source"];
    let assets = &source["ownedAssets"];
    let observed = evidence::observe(target.request, target.work, b)?;
    let vocab = source["ownedArchitecture"]["vocabulary"]
        .as_u64()
        .filter(|&n| n >= 264)
        .ok_or("E_MODEL: E03 tokenizer")?;
    let (lex, token_pin) = tokenizer(assets, vocab, b)?;
    let mut em = new_emitter(namespace.parse()?, target.registry, maximum, sink, b)?;
    // Reuse only generic dispatch and contract templates; no E05 graph,
    // producing operation, observations or parameters enter Geometry.
    let mut shared = parse(include_bytes!("bootstrap_sound.json"), b)?;
    for k in [
        "sequence.encode",
        "media.encode",
        "tensor.flow",
        "profileContract",
    ] {
        em.templates[k] = shared[k].take();
    }
    em.acquired(target.request, target.proof, target.work, None, b)?;
    let refs = heads(&mut em, arch, &lex, b)?;
    let catalog = window(&mut em, arch, namespace, refs.clone(), b)?;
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
        let repr=em.object(&format!("artifact/{sha}"),"native:representation",json!({"title":"Construction source","mime":mime,"resource":res,"bytes":raw.len(),"sha256":sha,"evidence":[sha]}),b)?;
        artifacts.insert(sha, repr);
    }
    let mut studies = Vec::new();
    for (role, components, heads) in [
        (
            "reconstruction",
            &["reference-reconstruction", "solid-depth-construction"][..],
            &[
                "reference-fields",
                "reference-reconstruction",
                "depth-fields",
                "surface",
            ][..],
        ),
        (
            "topology",
            &["geometry", "native-surface"],
            &["geometry", "surface"],
        ),
        (
            "materials",
            &["surface-codec", "surface-flow"],
            &[
                "texture-encode",
                "texture-material",
                "texture-flow",
                "texture-decode",
            ],
        ),
        (
            "rigging",
            &["native-conditioning", "geometry"],
            &["native-construction", "rig-construction", "geometry"],
        ),
        (
            "correction",
            &["reference-correspondence"],
            &["reference-correspondence"],
        ),
    ] {
        let hashes = components
            .iter()
            .flat_map(|role| observed.stages[*role].iter())
            .collect::<BTreeSet<_>>();
        let examples = hashes
            .iter()
            .map(|&sha| json!({"object":artifacts[sha],"label":"Authorized original"}))
            .collect::<Vec<_>>();
        let mechanisms = heads
            .iter()
            .map(|&head| refs[head].clone())
            .collect::<Vec<_>>();
        studies.push(em.object(&format!("study/{role}"),"owned:mechanism-study",json!({
            "title":role,"competencies":[role],"mechanism":mechanisms,"evidence":hashes,"status":"construction-evidence","demonstrations":examples}),b)?);
    }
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
        &assets["initialGeometry"]["declaredBoundaries"],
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
        &assets["initialGeometry"]["declaredBoundaries"],
        b,
        c,
    )
    }
}

/// Recover the actual full E03 production head cuts from the optimizer's
/// graph, not the historical measured strip or an independently initialized
/// producer. Dynamic reference/rig schemas retain their actual input role.
pub(super) fn corpus_publication_heads(arch:&Value,learned_hierarchy:bool,learned_articulated:bool,b:&mut Budget<'_>)->Result<Value>{
    if arch["profile"]!="E03"||arch["source"]["purpose"]!="owned-geometry-corpus-acquisition"{
        return Err("E_SCOPE: actual full E03 corpus production heads".into());
    }
    let source=&arch["source"];let profile=&source["geometryProfile"];let production=&source["geometryProduction"];
    let label=nonempty(profile,"id")?;let prefix=format!("owned/{label}/");
    let vocabulary=source["ownedArchitecture"]["vocabulary"].as_u64().ok_or("E_MODEL: actual geometry tokenizer")?;
    let lex=super::tokenizer(&source["ownedAssets"],vocabulary,b)?.0;
    let mut result=serde_json::Map::new();
    for (role,graph) in graphs::recover(arch,b)?{
        b.branch()?;let name=format!("{prefix}{role}");
        let boundary=|inputs:&[&str],outputs:&[&str]|contract("e03",&name,inputs,outputs);
        let ports=|key:&str|->Result<Vec<&str>>{Ok(object(&graph,key)?.keys().map(String::as_str).collect())};
        let (program,kernel,mut c)=match role{
            "context"=>(json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                "context_encode":{"input":"text","token_input":"tokens","output":"context","textOnly":true},"tokenizer":lex,"encoder":graph}),
                "sequence.encode",boundary(&["text"],&["context","mask","tokenCount"])),
            "surface"|"rig-construction"|"reference-correspondence"=>{
                let mut policy=production["decoderPolicy"].clone();
                policy["plausibility_log_margin"]=json!(4.0);policy["structural_progress"]=json!(true);
                policy["revision"]=json!(hash(&serde_json::to_vec(&policy)?));
                let mut program=json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
                    "token_input":"tokens","logits_output":"logits","context_inputs":{"native":"context_tensor","native_mask":"context_mask"},
                    "tokenizer":lex,"policy":policy,"forward":graph,"schema":if role=="surface"{production["schema"].clone()}else{json!({"type":"null"})}});
                let mut input=vec!["context_tensor","context_mask"];
                if role!="surface"{program["schema_input"]=json!("value_schema");input.push("value_schema");}
                (program,"sequence.decode",boundary(&input,&["complete","values","decode_policy","bounded_search"]))
            }
            "texture-flow"=>{
                let texture=&profile["texture"];
                let steps=texture["steps"].as_u64().ok_or("E_MODEL: actual surface flow steps")?;
                let maximum=texture["maximum_steps"].as_u64().filter(|v|*v>=steps&&steps>0).ok_or("E_MODEL: actual surface flow capacity")?;
                (json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","owned_architecture":graph["owned_architecture"],
                    "integration":{"state":"state","time":"time","timeShape":[1],"velocity":"velocity","output":"state","steps":steps,"maximumSteps":maximum,"method":"heun"},
                    "field":graph}),"tensor.flow",boundary(&ports("inputs")?,&["state"]))
            }
            _=>(graph.clone(),"tensor.program",boundary(&ports("inputs")?,&ports("outputs")?)),
        };
        if matches!(kernel,"tensor.program"|"tensor.flow"){specialist::tensor_boundary(&mut c,&graph)?;}
        if role=="surface"&&learned_hierarchy&&source["nativeHierarchyTraining"]==crate::owned_geometry_hierarchy::MARKER{
            let (layout,page)=crate::owned_geometry_hierarchy::schemas(&production["schema"])?;
            for (tag,schema) in [("assembly-layout",layout),("assembly-page",page)]{
                let name=format!("{prefix}{tag}");let mut decoder=program.clone();decoder["schema"]=schema;
                let c=contract("e03",&name,&["context_tensor","context_mask"],&["complete","values","decode_policy","bounded_search"]);
                result.insert(tag.into(),json!({"graph":graph,"program":decoder,"kernel":kernel,"contract":c,"operation":name}));
            }
        }
        if role=="surface"&&learned_articulated&&source["nativeArticulatedHierarchyTraining"]==crate::owned_geometry_articulated_hierarchy::MARKER{
            let (layout,page)=crate::owned_geometry_articulated_hierarchy::schemas(&production["schema"])?;
            for (tag,schema)in [("articulated-layout",layout),("articulated-page",page)]{
                let name=format!("{prefix}{tag}");let mut decoder=program.clone();decoder["schema"]=schema;
                let c=contract("e03",&name,&["context_tensor","context_mask"],&["complete","values","decode_policy","bounded_search"]);
                result.insert(tag.into(),json!({"graph":graph,"program":decoder,"kernel":kernel,"contract":c,"operation":name}));
            }
        }
        result.insert(role.into(),json!({"graph":graph,"program":program,"kernel":kernel,"contract":c,"operation":name}));
    }
    Ok(Value::Object(result))
}
pub(super) fn corpus_auxiliary_operations(arch:&Value,learned_hierarchy:bool,learned_articulated:bool,learned_articulated_reference:bool,b:&mut Budget<'_>)->Result<Value>{
    let source=&arch["source"];let profile=&source["geometryProfile"];let production=&source["geometryProduction"];
    let label=nonempty(profile,"id")?;let name=format!("produce/{label}");let prefix=format!("owned/{label}/");
    let vocabulary=source["ownedArchitecture"]["vocabulary"].as_u64().ok_or("E_MODEL: geometry tokenizer")?;
    let lex=super::tokenizer(&source["ownedAssets"],vocabulary,b)?.0;
    let op=|name:&str,kernel:&str,program:Value,contract:Value,dependencies:Vec<String>,mode:&str|json!({
        "schema":"asterion.acquired-geometry-production-operation/1","operation":name,"kernel":kernel,"program":program,
        "contract":contract,"dependencies":dependencies,"mode":mode});
    let glb=format!("{prefix}glb");let inspect=format!("{prefix}inspect-glb");let labels=format!("{prefix}construction-labels");
    let mut deps=["context","construction-labels","native-construction","surface","glb","inspect-glb","texture-material","texture-flow","texture-decode"]
        .iter().map(|name|format!("geometry-acquired:geometry-production/{name}")).collect::<Vec<_>>();
    if production["program"]["schema"]!="asterion.program/1"{return Err("E_INTEGRITY: actual enrolled geometry production controller".into());}
    let mut controller=production["program"].clone();
    let mut controller_contract=contract("e03",&name,&["instruction","nativeConstruction","referenceCameras","nativeInputs","surfaceTexture","deterministic","seed","revision"],
        &["objects","artifacts","outputs","construction","state"]);
    let heads=graphs::recover(arch,b)?;
    if source["nativeReferenceSurfaceTraining"]=="actual-image-conditioned-native-surface/1"{
        if arch["programs"]["native-surface"]["inputs"].get("reference_images").is_none(){
            return Err("E_MODEL: native surface appearance curriculum absent".into());
        }
        visual_references::wire(&mut controller,heads.get("reference-fields").ok_or("E_MODEL: acquired E03 appearance context")?,&arch["programs"]["native-surface"],profile,&mut controller_contract)?;
        deps.push("geometry-acquired:geometry-production/reference-fields".into());
        visual_references::wire_correspondence(&mut controller,heads.get("reference-fields").ok_or("E_MODEL: actual correspondence view fields")?,
            heads.get("reference-correspondence").ok_or("E_MODEL: acquired reference geometry correspondence")?,
            &arch["programs"]["native-surface"],&arch["programs"]["reference-correspondence"],profile,&mut controller_contract)?;
        deps.push("geometry-acquired:geometry-production/reference-correspondence".into());
    }
    if learned_hierarchy&&source["nativeHierarchyTraining"]==crate::owned_geometry_hierarchy::MARKER{
        hierarchy::wire(&mut controller,heads.get("surface").ok_or("E_MODEL: actual acquired layout/page head")?,profile)?;
        deps.push("geometry-acquired:geometry-production/assembly-layout".into());
        deps.push("geometry-acquired:geometry-production/assembly-page".into());
    }
    if (learned_articulated||learned_articulated_reference)&&source["nativeArticulatedHierarchyTraining"]==crate::owned_geometry_articulated_hierarchy::MARKER{
        let visual=learned_articulated_reference&&source["nativeArticulatedReferenceTraining"]==crate::owned_geometry_articulated_hierarchy::REFERENCE_MARKER;
        hierarchy::wire_articulated(&mut controller,heads.get("surface").ok_or("E_MODEL: actual acquired articulated head")?,profile,learned_articulated,visual)?;
        deps.push("geometry-acquired:geometry-production/articulated-layout".into());deps.push("geometry-acquired:geometry-production/articulated-page".into());
    }
    // Only this ordinary newly decoded geometry controller proposes local
    // skin stress corrections. The same actual topology preparation then
    // verifies and interpolates the retained proposed influences.
    {
        let rows=controller["body"]["bindings"].as_array_mut().ok_or("E_MODEL: actual generated skin controller")?;
        let at=rows.iter().position(|v|v["name"]=="surface_requirements").ok_or("E_MODEL: generated rig before surface preparation")?;
        rows.insert(at,json!({"name":"generatedSkinRefinement","value":{"op":"geometry.refine-generated-skin","asset":{"op":"var","name":"proposed_asset"}}}));
        rows.insert(at+1,json!({"name":"proposed_asset","value":{"op":"get","value":{"op":"var","name":"generatedSkinRefinement"},"path":"/asset"}}));
        fn attach(v:&mut Value)->bool{
            if let Some(fields)=v.get_mut("fields").and_then(Value::as_object_mut){if fields.contains_key("surfaceProducer")&&fields.contains_key("surfacePreparation"){
                fields.insert("generatedSkinRefinement".into(),json!({"op":"get","value":{"op":"var","name":"generatedSkinRefinement"},"path":"/receipt"}));return true;}}
            match v{Value::Array(rows)=>rows.iter_mut().any(attach),Value::Object(fields)=>fields.values_mut().any(attach),_=>false}
        }
        if !attach(&mut controller){return Err("E_MODEL: actual generated skin construction receipt".into());}
    }
    // Source topology may assign a real material exclusively to individual
    // faces, not a component's default. Include that exact post-preparation
    // roster in the texture decoder binding. Do not falsely declare an
    // authored face material unused and abort otherwise editable geometry.
    {
        let rows=controller["body"]["bindings"].as_array_mut().ok_or("E_MODEL: actual texture controller")?;
        let textures=rows.iter_mut().find(|r|r["name"]=="generated_surfaces")
            .and_then(|r|r.pointer_mut("/value/then/bindings")).and_then(Value::as_array_mut)
            .ok_or("E_MODEL: actual generated surface material roster")?;
        let used=textures.iter_mut().find(|r|r["name"]=="used_indices").ok_or("E_MODEL: actual used material indices")?;
        let get=|path:&str|json!({"op":"get","value":{"op":"var","name":"part"},"path":path,"default":{"op":"const","value":null}});
        let not_null=|value:Value|json!({"op":"compare","operator":"ne","args":[value,{"op":"const","value":null}]});
        used["value"]=json!({"op":"fold","value":{"op":"get","value":{"op":"var","name":"asset"},"path":"/components"},
            "itemName":"part","initial":{"op":"const","value":[]},"body":{"op":"concat","args":[{"op":"var","name":"acc"},
                {"op":"if","condition":not_null(get("/material")),"then":{"op":"array","items":[get("/material")]},"else":{"op":"const","value":[]}},
                {"op":"if","condition":not_null(get("/faceMaterials")),"then":{"op":"filter","value":get("/faceMaterials"),"itemName":"faceMaterial","body":not_null(json!({"op":"var","name":"faceMaterial"}))},"else":{"op":"const","value":[]}}]}});
    }
    specialist::route(&mut controller,&heads,&mut controller_contract,b)?;
    Ok(json!({
        "construction-labels":op(&labels,"sequence.encode",json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
            "encode_only":true,"token_capacity":profile["construction"]["label_tokens"],"context_encode":{"input":"captured","textOnly":false},"tokenizer":lex}),
            contract("e03",&labels,&["captured"],&["tokens","mask","tokenCount"]),vec![],"deterministic"),
        "glb":op(&glb,"media.encode",json!({"schema":"asterion.codec/1","format":"glb","input":"media"}),
            contract("e03",&glb,&["media"],&["bytes","mime","sha256","format"]),vec![],"deterministic"),
        "inspect-glb":op(&inspect,"media.decode",json!({"schema":"asterion.codec/1","format":"glb","input":"bytes"}),
            contract("e03",&inspect,&["bytes"],&["parts","nodes","skins","animations","images","document","nativeBytes","sourceSha256"]),vec![],"deterministic"),
        "producer":op(&name,"native.program",controller,controller_contract,deps,"creative")
    }))
}

/// Reuse the production head recovery before a proposed spatial growth.
pub(super) fn validate_growth(arch:&Value,b:&mut Budget<'_>)->Result<()>{graphs::recover(arch,b).map(|_|())}
