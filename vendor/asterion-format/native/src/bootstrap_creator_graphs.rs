//! Reverse the training Join on actual retained edges. Do not copy the
//! teacher prefix, mask constants, targets or auxiliary labels into a file.
//! Before dropping a Join validate each removed edge and its exact shape.
use super::super::finish::{at, edge, extract, key, producer};
use super::*;

type Heads = BTreeMap<&'static str, Value>;

fn joined(row: &Value, a: &str, z: &str, axis: usize, shape: &Value) -> bool {
    row["op"] == "concat"
        && row["inputs"] == json!([a, z])
        && row["attrs"] == json!({"axis":axis})
        && row["shape"] == *shape
}

/// Compare the exact common decoder after removing only shape-preserving
/// residual specialist paths. A branch may depend on its attachment edge and
/// exclusively evolution-owned tensors; unrelated base parameters, foreign
/// context, orphan outputs, or changes to the common decoder remain errors.
fn common_decoder(graph:&Value,b:&mut Budget<'_>)->Result<Value>{
    use std::collections::{BTreeMap,BTreeSet};
    let mut result=graph.clone();let mut aliases=BTreeMap::<String,String>::new();
    let mut shapes=BTreeMap::<String,Value>::new();let mut branch=BTreeMap::<String,BTreeSet<String>>::new();
    for (name,row) in object(graph,"inputs")?{aliases.insert(name.clone(),name.clone());shapes.insert(name.clone(),row["shape"].clone());}
    for (name,row) in object(graph,"parameters")?{
        shapes.insert(name.clone(),row["shape"].clone());
        if name.starts_with("parameter/evolution."){branch.insert(name.clone(),BTreeSet::new());}
        else {aliases.insert(name.clone(),name.clone());}
    }
    let mut retained=Vec::new();
    for node in graph["nodes"].as_array().ok_or("E_MODEL: shared Creator decoder nodes")?{
        b.branch()?;let id=nonempty(node,"id")?.to_owned();
        let inputs=node["inputs"].as_array().ok_or("E_MODEL: Creator specialist operands")?.iter()
            .map(|v|v.as_str().ok_or("E_TYPE: Creator specialist edge")).collect::<std::result::Result<Vec<_>,_>>()?;
        let derived=inputs.iter().filter(|name|branch.contains_key(**name)).copied().collect::<Vec<_>>();
        let mut bases=BTreeSet::<String>::new();
        if !derived.is_empty(){
            for name in &inputs{
                if let Some(roots)=branch.get(*name){bases.extend(roots.iter().cloned());}
                else if !name.starts_with("parameter/"){bases.insert(aliases.get(*name).ok_or("E_MODEL: unknown Creator specialist base")?.clone());}
                else{return Err("E_MODEL: distinct Creator specialist depends on an old private weight".into());}
            }
            let optional=node["attrs"].as_object().is_some_and(|attrs|attrs.len()==1&&attrs.get("optionalSpecialist")
                .and_then(Value::as_str).is_some_and(|id|!id.is_empty()&&id.len()<=128&&
                    id.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-'))));
            if node["op"]=="add"&&inputs.len()==2&&derived.len()==1&&(node["attrs"]==json!({})||optional){
                let base=inputs.iter().find(|name|!branch.contains_key(**name)).ok_or("E_MODEL: Creator residual base")?;
                let anchor=aliases.get(*base).ok_or("E_MODEL: Creator residual anchor")?;
                if !base.starts_with("parameter/")&&bases==BTreeSet::from([anchor.clone()])&&
                    shapes.get(*base)==Some(&node["shape"])&&shapes.get(derived[0])==Some(&node["shape"]){
                    aliases.insert(id.clone(),anchor.clone());shapes.insert(id,node["shape"].clone());continue;
                }
            }
            branch.insert(id.clone(),bases);shapes.insert(id,node["shape"].clone());continue;
        }
        let mut preserved=node.clone();let canonical=edge(retained.len());
        preserved["id"]=json!(canonical);
        for operand in preserved["inputs"].as_array_mut().ok_or("E_MODEL: Creator decoder operands")?{
            let input=operand.as_str().ok_or("E_TYPE: Creator decoder operand")?;
            *operand=json!(aliases.get(input).ok_or("E_MODEL: unresolved common Creator decoder")?);
        }
        aliases.insert(id.clone(),canonical);shapes.insert(id,node["shape"].clone());retained.push(preserved);
    }
    result["nodes"]=json!(retained);
    result["parameters"].as_object_mut().ok_or("E_MODEL: common Creator parameter map")?.retain(|name,_|!name.starts_with("parameter/evolution."));
    for output in result["outputs"].as_object_mut().ok_or("E_MODEL: common Creator outputs")?.values_mut(){
        let id=output.as_str().ok_or("E_TYPE: Creator decoder output")?;
        *output=json!(aliases.get(id).ok_or("E_MODEL: isolated branch cannot replace Creator shared output")?);
    }
    Ok(result)
}
pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<Heads> {
    let spec = &arch["source"]["ownedArchitecture"];
    let profile = &arch["source"]["creatorProfile"];
    let n = dimension(&profile["context_capacity"])?;
    let t = dimension(&profile["token_capacity"])?;
    let w = dimension(&spec["context_width"])?;
    let obligation_width=profile.get("induction_obligation_width").map(dimension).transpose()?.unwrap_or(w);
    if obligation_width==0{return Err("E_MODEL: Creator induction label width".into());}
    let v = dimension(&spec["vocabulary"])?;
    let levels = spec["codec_widths"]
        .as_array()
        .filter(|a| (1..=16).contains(&a.len()))
        .ok_or("E_MODEL: Creator codec levels")?
        .len();
    let mut heads = Heads::new();
    if object(arch, "programs")?.len() != ROLES.len() {
        return Err("E_MODEL: expected all eight Creator studies".into());
    }
    for (role, name, _, _) in ROLES {
        let g = &arch["programs"][role];
        let nodes = g["nodes"]
            .as_array()
            .filter(|a| !a.is_empty())
            .ok_or("E_MODEL: E09 trained nodes")?;
        b.charge(nodes.len() as u64 * 8, 0)?;
        let brief = match role {
            "source-text" => "source_text",
            "architecture-synthesis" => "architecture_brief",
            _ => "brief_tokens",
        };
        let induction = role == "operator-induction";
        let terms = if induction { "terms" } else { "tokens" };
        let root = if role.starts_with("source-") {
            "observation"
        } else {
            "program"
        };
        let end = at(
            nodes,
            "embedding",
            &format!("parameter/{root}.tokens.weight"),
        )?;
        let mask = nodes[..end]
            .iter()
            .rposition(|r| r["op"] == "not_equal" && r["inputs"] == json!([brief]))
            .filter(|&i| i >= 1 && i + 2 <= end)
            .ok_or("E_MODEL: actual Creator brief support")?;
        let start = mask + 2;
        let intent = edge(mask - 1);
        let padding = edge(mask + 1);
        if nodes[mask]["attrs"] != json!({"scalar":0})
            || nodes[mask]["shape"] != json!([1, n])
            || nodes[mask + 1]["op"] != "reshape"
            || nodes[mask + 1]["inputs"] != json!([edge(mask)])
            || nodes[mask + 1]["attrs"] != json!({"shape":[1,1,1,n]})
            || nodes[mask + 1]["shape"] != json!([1, 1, 1, n])
            || nodes[mask - 1]["shape"] != json!([1, n, w])
            || nodes[end]["inputs"][0] != terms
            || nodes[0]["inputs"][0] != brief
            || nodes[0]["inputs"][1] != "parameter/intent.tokens.weight"
            || g["inputs"][brief]["shape"] != json!([1, n])
            || g["inputs"][terms]["shape"] != json!([1, t])
            || nodes[mask]["id"] != edge(mask)
            || nodes[mask + 1]["id"] != padding
        {
            return Err("E_MODEL: wrong Creator context, padding or prefix".into());
        }
        extract(
            &mut heads,
            g,
            "context",
            "intent",
            0,
            mask,
            &[("tokens", brief)],
            &[("context", &intent)],
            b,
        )?;
        let (ctx, valid, count) = match role {
            "source-image" | "source-audio" | "source-video" | "source-geometry" => {
                let scene = role == "source-geometry";
                let k = end
                    .checked_sub(if scene { 2 } else { 3 })
                    .filter(|&i| i > start)
                    .ok_or("E_MODEL: Creator source cut")?;
                let right = edge(k - 1);
                let support = key(&nodes[end - 1], 1)?;
                let width = dimension(&nodes[k - 1]["shape"][1])?;
                let count = n + width;
                if nodes[k - 1]["shape"] != json!([1, width, w])
                    || nodes[k]["id"] != edge(k)
                    || nodes[end - 1]["id"] != edge(end - 1)
                    || !joined(&nodes[k], &intent, &right, 1, &json!([1, count, w]))
                    || !joined(
                        &nodes[end - 1],
                        &padding,
                        support,
                        3,
                        &json!([1, 1, 1, count]),
                    )
                {
                    return Err("E_MODEL: wrong Creator source join".into());
                }
                let media = &profile["observation_profiles"][&role[7..]];
                if scene {
                    let p = &media["construction_profile"];
                    let labels = dimension(&p["label_tokens"])?;
                    let i = producer(nodes, support)?;
                    if width != dimension(&p["nodes"])?
                        || !(start..k).contains(&i)
                        || nodes[i]["shape"] != json!([1, 1, 1, width])
                        || nodes[i]["op"] != "reshape"
                        || nodes[i]["inputs"] != json!(["valid"])
                        || nodes[i]["attrs"] != json!({"shape":[1,1,1,width]})
                        || g["inputs"]["labels"]["shape"] != json!([1, width, labels])
                        || g["inputs"]["fields"]["shape"] != json!([1, width, 16])
                        || g["inputs"]["adjacency"]["shape"] != json!([1, width, width])
                        || g["inputs"]["valid"]["shape"] != json!([1, width])
                    {
                        return Err("E_MODEL: mismatched Creator scene mask or fields".into());
                    }
                    extract(
                        &mut heads,
                        g,
                        "observed-geometry-fields",
                        "native.construction",
                        start,
                        k,
                        &[
                            ("labels", "labels"),
                            ("fields", "fields"),
                            ("adjacency", "adjacency"),
                            ("valid", "valid"),
                        ],
                        &[("context", &right), ("mask", support)],
                        b,
                    )?;
                } else {
                    let (feature, entry, rank) = match role {
                        "source-image" => ("image-source-features", "creator.source.image", 2),
                        "source-audio" => ("audio-source-features", "creator.source.audio", 1),
                        _ => ("video-source-features", "creator.source.video", 3),
                    };
                    let shape = media["source_extent"]
                        .as_array()
                        .filter(|a| a.len() == rank + 1)
                        .ok_or("E_MODEL: Creator source extent")?
                        .iter()
                        .map(dimension)
                        .collect::<Result<Vec<_>>>()?;
                    let cells = shape[1..]
                        .iter()
                        .try_fold(1u64, |m, d| m.checked_mul(d.div_ceil(1u64 << levels)))
                        .ok_or("E_LIMIT: Creator spatial extent")?;
                    let ones = &nodes[k + 1];
                    if width != cells
                        || g["inputs"]["media"]["shape"] != json!([vec![1], shape].concat())
                        || ones["op"] != "constant"
                        || ones["inputs"] != json!([])
                        || ones["id"] != edge(k + 1)
                        || ones["shape"] != json!([1, 1, 1, width])
                        || ones["attrs"]["shape"] != ones["shape"]
                        || support != edge(k + 1)
                        || ones["attrs"]["values"]
                            .as_array()
                            .is_none_or(|a| a.len() != width as usize || a.iter().any(|e| *e != 1))
                    {
                        return Err("E_MODEL: partial or padded Creator source grid".into());
                    }
                    b.charge(cells, 0)?;
                    extract(
                        &mut heads,
                        g,
                        feature,
                        entry,
                        start,
                        k,
                        &[("media", "media")],
                        &[("context", &right)],
                        b,
                    )?;
                }
                (edge(k), edge(end - 1), count)
            }
            _ if start == end => (intent, padding, n),
            _ => return Err("E_MODEL: unregistered Creator observation path".into()),
        };
        let mut ports = vec![("logits", v)];
        if induction {
            ports.extend([
                ("family", 16),
                ("obligations", obligation_width),
                ("parameters", 8),
                ("resource_prediction", 3),
            ])
        }
        if object(g, "outputs")?.len() != ports.len() {
            return Err("E_MODEL: extra Creator head".into());
        }
        let mut outputs = vec![];
        for (port, columns) in ports {
            let wire = nonempty(&g["outputs"], port)?;
            let index = producer(nodes, wire)?;
            if nodes[index]["shape"] != json!([1, t, columns]) {
                return Err("E_MODEL: Creator output shape".into());
            }
            if port == "logits"
                && nodes[index]["inputs"][1] != format!("parameter/{root}.logits.weight")
            {
                return Err("E_MODEL: Creator logits".into());
            }
            outputs.push((port, wire));
        }
        extract(
            &mut heads,
            g,
            name,
            if induction { "creator" } else { "sequence" },
            end,
            nodes.len(),
            &[("tokens", terms), ("native", &ctx), ("native_mask", &valid)],
            &outputs,
            b,
        )?;
        let inputs = &heads[name]["inputs"];
        if inputs["native"]["shape"] != json!([1, count, w])
            || inputs["native_mask"]["shape"] != json!([1, 1, 1, count])
        {
            return Err("E_MODEL: Creator decoder capacity differs".into());
        }
    }
    // Retain the exact shared decoder but permit authenticated neutral
    // role-specialists to evolve independently. Their actual learned graph
    // is published, not the normalized comparison graph.
    if heads.len()!=13{return Err("E_MODEL: missing Creator production paths".into());}
    if heads["architecture-synthesis"]!=heads["native-construction"]{
        let record=&arch["source"]["nativeEvolution"];
        if record["schema"]!="asterion.native-component-expansion/1"||
            record["behaviorAtInitialization"]!="residual-identity-over-finite-operands"||
            common_decoder(&heads["architecture-synthesis"],b)?!=common_decoder(&heads["native-construction"],b)?{
            return Err("E_MODEL: divergent Creator shared decoder rather than an isolated residual specialist".into());
        }
    }
    let mut union = BTreeSet::new();
    for graph in heads.values() {
        union.extend(object(graph, "parameters")?.keys());
    }
    if union != object(arch, "parameters")?.keys().collect::<BTreeSet<_>>() {
        return Err("E_MODEL: incomplete Creator parameter closure".into());
    }
    Ok(heads)
}

#[cfg(test)]
mod shared_decoder_specialists{
    use crate::operative::Limits;
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn strip_only_actual_attachment_preserving_residual(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000,read_bytes:1_000_000,memory_bytes:16<<20,depth:64,output_bytes:1_000_000,branches:10_000},&cancel);
        let base=json!({"inputs":{"x":{"shape":[1,4,8]}},"parameters":{"parameter/base":{"shape":[8,8]}},
            "nodes":[{"id":"value/00000000","op":"linear","inputs":["x","parameter/base"],"shape":[1,4,8],"attrs":{}}],
            "outputs":{"logits":"value/00000000"}});
        let mut expanded=base.clone();
        expanded["parameters"]["parameter/evolution.detail.up"]=json!({"shape":[8,8]});
        expanded["nodes"].as_array_mut().unwrap().extend([
            json!({"id":"value/00000001","op":"linear","inputs":["value/00000000","parameter/evolution.detail.up"],"shape":[1,4,8],"attrs":{}}),
            json!({"id":"value/00000002","op":"add","inputs":["value/00000000","value/00000001"],"shape":[1,4,8],"attrs":{}})
        ]);
        expanded["outputs"]["logits"]=json!("value/00000002");
        assert_eq!(common_decoder(&expanded,&mut b).unwrap(),common_decoder(&base,&mut b).unwrap());
        expanded["nodes"][2]["attrs"]=json!({"optionalSpecialist":"creator-local"});
        assert_eq!(common_decoder(&expanded,&mut b).unwrap(),common_decoder(&base,&mut b).unwrap());
        expanded["nodes"][2]["attrs"]=json!({"scalar":2});
        assert!(common_decoder(&expanded,&mut b).is_err());
        expanded["nodes"][2]["attrs"]=json!({});
        expanded["nodes"][1]["inputs"][0]=json!("x");
        assert!(common_decoder(&expanded,&mut b).is_err());
    }
}
