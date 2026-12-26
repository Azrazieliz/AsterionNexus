//! E08 recognition graph recovery. Acquisition-only branches (teacher
//! targets and the split landmark losses) must never become input ports.
use super::finish::{at, edge, extract, key, producer};
use super::*;
type Heads = BTreeMap<&'static str, Value>;

// A shallow decoder can use fewer pyramid levels than the dense mask head.
// Compare the *reachable* query DAG, not raw row numbers or a shared prefix.
// A conditioning or correction study must learn the same visual transformer.
fn same_queries(full: &Value, selected: &Value, b: &mut Budget<'_>) -> Result<()> {
    let nodes = |g: &Value| -> Result<usize> {
        Ok(g["nodes"].as_array().ok_or("E_MODEL: E08 query DAG")?.len())
    };
    if full["inputs"] != selected["inputs"]
        || full["owned_architecture"] != selected["owned_architecture"]
        || nodes(selected)? > nodes(full)?
    {
        return Err("E_MODEL: E08 different perception source".into());
    }
    let left = full["nodes"]
        .as_array()
        .ok_or("E_MODEL: E08 perception DAG")?;
    let right = selected["nodes"]
        .as_array()
        .ok_or("E_MODEL: E08 feature DAG")?;
    let mut pairs = vec![(
        nonempty(&full["outputs"], "features")?,
        nonempty(&selected["outputs"], "features")?,
    )];
    let mut seen = BTreeMap::new();
    let mut inverse = BTreeSet::new();
    while let Some((a, z)) = pairs.pop() {
        b.charge(1, 0)?;
        if !a.starts_with("value/") {
            if a != z || full["parameters"].get(a) != selected["parameters"].get(z) {
                return Err("E_MODEL: E08 changed visual operand".into());
            }
            continue;
        }
        if let Some(old) = seen.insert(a, z) {
            if old != z {
                return Err("E_MODEL: E08 duplicated visual node".into());
            }
            continue;
        }
        let x = &left[producer(left, a)?];
        let y = &right[producer(right, z)?];
        let args = x["inputs"]
            .as_array()
            .ok_or("E_MODEL: E08 visual operands")?;
        if !inverse.insert(z)
            || x["op"] != y["op"]
            || x["shape"] != y["shape"]
            || x["attrs"] != y["attrs"]
            || y["inputs"].as_array().is_none_or(|v| v.len() != args.len())
        {
            return Err("E_MODEL: E08 different visual computation".into());
        }
        for i in 0..args.len() {
            pairs.push((key(x, i)?, key(y, i)?));
        }
    }
    if inverse.len() != right.len() {
        return Err("E_MODEL: E08 extraneous visual computation".into());
    }
    Ok(())
}

/// Actual acquired producer anchors for independent deeper capacity.
/// A mirror is identified by its named learned consumer/operand, not by a
/// coincidentally equal shape or an arbitrary available tensor. Reusing the
/// production recovery proves every retained teaching/serving cut first.
#[allow(dead_code)]
pub(super) fn growth_roles(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    if arch["profile"]!="E08"{return Err("E_SCOPE: actual E08 growth topology".into());}
    recover(arch,b)?;
    let programs=&arch["programs"];
    const ALL:[&str;4]=["perception","native-observation","native-conditioning","observation-correction"];
    const EVIDENCE:[&str;3]=["native-observation","native-conditioning","observation-correction"];
    let mut roles=Vec::new();
    let anchor=|graph:&str,wire:&str|->Result<Value>{
        let nodes=programs[graph]["nodes"].as_array().ok_or("E_MODEL: actual E08 graph nodes")?;
        let node=&nodes[producer(nodes,wire)?];
        if node["shape"].as_array().is_none_or(|shape|shape.len()!=3||shape.iter().any(|v|v.as_u64().is_none_or(|n|n==0))){
            return Err("E_SHAPE: E08 acquired sequence feature anchor".into());
        }
        Ok(json!({"graph":graph,"edge":wire,"shape":node["shape"]}))
    };
    let mut emit=|id:&str,anchors:Vec<Value>,causal:bool,scope:&str|->Result<()> {
        let first=anchors.first().ok_or("E_MODEL: E08 exact shared role")?;
        if anchors.iter().any(|row|row["shape"]!=first["shape"]){return Err("E_SHAPE: E08 shared specialist mirror extent".into());}
        roles.push(json!({"id":id,"primary":first,"mirrors":anchors[1..],"causal":causal,"scope":scope,
            "sourceBound":true,"confidenceCalibrated":false}));Ok(())
    };
    // Every actual multiscale context feeding the instance query blocks
    // is a separate useful location. Its token count comes from the real
    // graph, so higher-resolution roles need larger active-work grants.
    let mut contexts=BTreeMap::<&str,Vec<String>>::new();
    for graph in ALL{
        let nodes=programs[graph]["nodes"].as_array().ok_or("E_MODEL: E08 visual query nodes")?;
        let mut found=Vec::new();for node in nodes{b.branch()?;
            if node["op"]=="linear"&&node["inputs"][1]=="parameter/region_context.weight"{
                found.push(nonempty(node,"id")?.to_owned());}}
        contexts.insert(graph,found);
    }
    let count=contexts["perception"].len();
    if count==0||contexts.values().any(|v|v.len()!=count){return Err("E_MODEL: E08 shared visual pyramid context count".into());}
    for i in 0..count{
        emit(&format!("visual-grid-{i}"),ALL.iter().map(|&g|anchor(g,&contexts[g][i])).collect::<Result<Vec<_>>>()?,false,
            "source-grid evidence before instance attention")?;
    }
    let mut queries=Vec::new();for graph in ALL{
        let nodes=programs[graph]["nodes"].as_array().ok_or("E_MODEL: E08 query graph")?;
        let cut=at(nodes,"linear",if graph=="perception"{"parameter/classification.weight"}else{"parameter/evidence_context.weight"})?;
        queries.push(anchor(graph,key(&nodes[cut],0)?)?);
    }
    emit("subject-identity-attributes",queries,false,"shared actual region features: mask, class, knownness, landmarks and E08/K07 retrieval")?;
    let mut construction=Vec::new();let mut decoder=Vec::new();
    for graph in EVIDENCE{
        let program=&programs[graph];let nodes=program["nodes"].as_array().ok_or("E_MODEL: E08 native evidence graph")?;
        let fusion=at(nodes,"linear","parameter/evidence_context.weight")?;
        if fusion==0||nodes[fusion-1]["op"]!="concat"||nodes[fusion-1]["attrs"]!=json!({"axis":1}){
            return Err("E_MODEL: actual K07 native-construction operand".into());
        }
        construction.push(anchor(graph,key(&nodes[fusion-1],1)?)?);
        let logits=producer(nodes,nonempty(&program["outputs"],"logits")?)?;
        if nodes[logits]["op"]!="linear"||nodes[logits]["inputs"][1]!="parameter/knowledge.logits.weight"{
            return Err("E_MODEL: actual E08 interpretation decoder output".into());
        }
        decoder.push(anchor(graph,key(&nodes[logits],0)?)?);
    }
    emit("taxonomy-structure",construction,false,"K07 typed labels, attributes, relations and adjacency before evidence fusion")?;
    emit("identity-interpretation",decoder,true,"shared acquired native interpretation, condition and correction decoder")?;
    Ok(json!({"schema":"asterion.e08-specialist-growth-roles/1","roles":roles,"actualProductionCutsVerified":true,
        "identityAuthority":false,"qualityVerified":false}))
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<Heads> {
    let programs = &arch["programs"];
    exact(
        programs,
        &[
            "perception",
            "native-observation",
            "native-conditioning",
            "observation-correction",
        ],
    )?;
    let mut h = Heads::new();
    let base = &programs["perception"];
    let profile = &arch["source"]["recognitionProfile"];
    let observed_2d = super::super::super::recognition_supervision::two_dimensional(&arch["source"])?;
    let spec = &arch["source"]["ownedArchitecture"];
    let count = profile["context_capacity"]
        .as_u64()
        .filter(|n| (2..=1 << 20).contains(n))
        .ok_or("E_MODEL: context extent")?;
    let queries = spec["instances"]
        .as_u64()
        .filter(|n| (1..=1 << 20).contains(n))
        .ok_or("E_MODEL: query extent")?;
    for (role, prior) in [
        ("perception", None),
        ("native-observation", None),
        ("native-conditioning", Some("condition_tokens")),
        ("observation-correction", Some("prior_tokens")),
    ] {
        let g = &programs[role];
        if g["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1"
            || g["owned_architecture"] != base["owned_architecture"]
        {
            return Err("E_MODEL: E08 numeric policy or architecture".into());
        }
        let ns = g["nodes"]
            .as_array()
            .filter(|ns| !ns.is_empty())
            .ok_or("E_MODEL: E08 nodes")?;
        let image = at(ns, "conv", "parameter/stages.0.0.weight")?;
        let first = usize::from(prior.is_some());
        if image <= first
            || g["inputs"]["image"]["shape"]
                != json!([
                    1,
                    spec["input_channels"],
                    profile["extent"][0],
                    profile["extent"][1]
                ])
        {
            return Err("E_MODEL: E08 visual extent or brief".into());
        }
        let wire = if let Some(extra) = prior {
            let input = &g["inputs"];
            let split = &ns[0];
            if split["op"] != "concat"
                || split["id"] != edge(0)
                || split["attrs"] != json!({"axis":1})
                || split["inputs"] != json!(["brief_tokens", extra])
                || split["shape"] != json!([1, count])
                || input["brief_tokens"]["shape"] != json!([1, count - count / 2])
                || input[extra]["shape"] != json!([1, count / 2])
                || ["brief_tokens", extra].iter().any(|k| {
                    input[*k]["conversion"] != base["inputs"]["brief_tokens"]["conversion"]
                        || input[*k]["dtype"] != "f32le"
                })
            {
                return Err("E_MODEL: E08 lost condition or disputed prior".into());
            }
            edge(0)
        } else {
            "brief_tokens".to_owned()
        };
        let intent = edge(image - 1);
        let mut ctx = Heads::new();
        extract(
            &mut ctx,
            g,
            "context",
            "intent",
            first,
            image,
            &[("tokens", &wire)],
            &[("context", &intent)],
            b,
        )?;
        let mut graph = ctx.remove("context").ok_or("E_MODEL: E08 intent")?;
        if prior.is_some() {
            // The input of a concat cut inherits the checked, lossless
            // integer conversion of both original token halves.
            graph["inputs"]["tokens"]["conversion"] =
                base["inputs"]["brief_tokens"]["conversion"].clone();
        }
        if graph["inputs"]["tokens"]["shape"] != json!([1, count])
            || h.insert("context", graph.clone())
                .is_some_and(|p| p != graph)
        {
            return Err("E_MODEL: E08 distinct intent functions".into());
        }
        let visual = [("image", "image"), ("native", intent.as_str())];
        if role == "perception" {
            let mut ports = Vec::new();
            for name in [
                "class_logits",
                "mask_logits",
                "boxes",
                "landmarks",
                "relative_inverse_depth",
                "depth_variance",
                "knownness",
                "variance",
            ] {
                if observed_2d && matches!(name, "variance" | "relative_inverse_depth" | "depth_variance") {
                    if g["outputs"].get(name).is_some() {
                        return Err("E_MODEL: unmeasured E08 prediction cannot be exported".into());
                    }
                    continue;
                }
                ports.push((name, nonempty(&g["outputs"], name)?));
            }
            let classification = at(ns, "linear", "parameter/classification.weight")?;
            ports.push(("features", key(&ns[classification], 0)?));
            let end = ns
                .len()
                .checked_sub(2)
                .ok_or("E_MODEL: E08 no landmark supervision")?;
            if ns[end]["id"] != g["outputs"]["positions"]
                || ns[end + 1]["id"] != g["outputs"]["visibility"]
                || ns[end..].iter().any(|n| {
                    n["op"] != "slice" || n["inputs"] != json!([g["outputs"]["landmarks"]])
                })
            {
                return Err("E_MODEL: E08 landmark cuts".into());
            }
            extract(
                &mut h,
                g,
                "perception",
                "perception",
                image,
                end,
                &visual,
                &ports,
                b,
            )?;
            continue;
        }
        let fusion = at(ns, "linear", "parameter/evidence_context.weight")?;
        let decoder = at(ns, "embedding", "parameter/knowledge.tokens.weight")?;
        let features = key(&ns[fusion], 0)?;
        let construction = producer(ns, features)? + 1;
        if fusion <= construction + 1
            || decoder != fusion + 6
            || ns[fusion - 1]["op"] != "concat"
            || ns[fusion - 1]["attrs"] != json!({"axis":1})
            || key(&ns[fusion - 1], 0)? != intent
            || ns[fusion + 1]["op"] != "concat"
            || ns[fusion + 1]["attrs"] != json!({"axis":1})
            || ns[fusion + 1]["inputs"] != json!([edge(fusion - 1), edge(fusion)])
        {
            return Err("E_MODEL: E08 wrong observation fusion".into());
        }
        let mut q = Heads::new();
        extract(
            &mut q,
            g,
            "queries",
            "perception",
            image,
            construction,
            &visual,
            &[("features", features)],
            b,
        )?;
        same_queries(&h["perception"], &q["queries"], b)?;
        let mask = &ns[decoder - 1];
        let shape = json!([1, 1, 1, count]);
        let ones = &ns[decoder - 2];
        if ns[fusion + 2]["op"] != "not_equal"
            || ns[fusion + 2]["inputs"] != json!([wire])
            || ns[fusion + 2]["attrs"] != json!({"scalar":0})
            || ns[fusion + 3]["op"] != "reshape"
            || ns[fusion + 3]["inputs"] != json!([edge(fusion + 2)])
            || ns[fusion + 3]["attrs"]["shape"] != shape
            || ones["op"] != "constant"
            || ones["shape"] != json!([1, 1, 1, queries])
            || ones["attrs"]["values"]
                .as_array()
                .is_none_or(|a| a.len() as u64 != queries || a.iter().any(|v| *v != 1))
            || mask["op"] != "concat"
            || mask["attrs"] != json!({"axis":3})
            || mask["inputs"] != json!([edge(fusion + 3), key(mask, 1)?, edge(decoder - 2)])
        {
            return Err("E_MODEL: E08 learned evidence support mask".into());
        }
        extract(
            &mut h,
            g,
            "native-construction",
            "native.construction",
            construction,
            fusion - 1,
            &[
                ("labels", "labels"),
                ("fields", "fields"),
                ("adjacency", "adjacency"),
                ("valid", "valid"),
            ],
            &[
                ("context", key(&ns[fusion - 1], 1)?),
                ("mask", key(mask, 1)?),
            ],
            b,
        )?;
        extract(
            &mut h,
            g,
            "evidence-context",
            "perception.context",
            fusion,
            fusion + 2,
            &[("features", features), ("native", &edge(fusion - 1))],
            &[("context", &edge(fusion + 1))],
            b,
        )?;
        extract(
            &mut h,
            g,
            "native-evidence",
            "sequence",
            decoder,
            ns.len(),
            &[
                ("tokens", "tokens"),
                ("native", &edge(fusion + 1)),
                ("native_mask", &edge(decoder - 1)),
            ],
            &[("logits", nonempty(&g["outputs"], "logits")?)],
            b,
        )?;
    }
    Ok(h)
}
