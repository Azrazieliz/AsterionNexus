//! Reverse the joins in bootstrap_image._template, not the earned weights.
//! Inference starts from the actual graphs visited during acquisition. The
//! padded text, native input, shared source encoder and protected endpoint
//! must agree across stages before any teacher-only edge can be dropped.
use super::finish::{at, edge, extract, key, producer};
use super::{json, nonempty, BTreeMap, Budget, Result, Value};

type Heads = BTreeMap<&'static str, Value>;

fn split(heads: &mut Heads, g: &Value, role: &str, foundation_typed:bool, b: &mut Budget<'_>) -> Result<()> {
    let nodes = g["nodes"]
        .as_array()
        .filter(|n| !n.is_empty())
        .ok_or("E_MODEL: empty visual graph")?;
    b.charge(nodes.len() as u64 * 8 + 1, 0)?;
    if g["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1" {
        return Err("E_MODEL: unsupported visual numerical policy".into());
    }
    let out = |port: &str| nonempty(&g["outputs"], port);
    if role == "codec" {
        let start = at(nodes, "conv", "parameter/codec.decoder.0.weight")?;
        let latent = key(&nodes[start], 0)?;
        let raster = out("reconstruction")?;
        extract(
            heads,
            g,
            "source-encode",
            "codec.encode",
            0,
            start,
            &[("media", "media")],
            &[("latent", latent)],
            b,
        )?;
        extract(
            heads,
            g,
            "decode",
            "codec.decode",
            start,
            producer(nodes, raster)? + 1,
            &[("latent", latent)],
            &[("media", raster)],
            b,
        )?;
        if g["outputs"].get(crate::owned_artwork_corpus::stochastic_detail::OUTPUT).is_some(){
            use crate::owned_artwork_corpus::stochastic_detail as detail;
            let(begin,end,latent,output)=detail::serving_cut(g)?;
            let mut inputs=vec![("latent",latent.as_str()),("state",detail::STATE),("time",detail::TIME)];
            if g["inputs"].get(detail::SEMANTIC).is_some(){inputs.push((detail::SEMANTIC,detail::SEMANTIC));inputs.push((detail::SEMANTIC_SUPPORT,detail::SEMANTIC_SUPPORT));}
            extract(heads,g,"detail-flow","codec.independent-detail-flow",begin,end,&inputs,&[("velocity",&output)],b)?;
        }
        if g["outputs"].get(crate::owned_artwork_corpus::latent_detail::OUTPUT).is_some(){
            let (begin,end,latent,base,output)=crate::owned_artwork_corpus::latent_detail::serving_cut(g)?;
            extract(heads,g,"latent-detail","codec.latent-detail",begin,end,&[("latent",&latent),("base",&base)],&[("media",&output)],b)?;
        }
        if g["outputs"].get("packed_texture_reconstruction").is_some(){
            let first=nodes.iter().position(|row|row["op"]=="conv"&&row["inputs"][1].as_str().is_some_and(|v|v.starts_with("parameter/codec.texture_detail.")&&v.ends_with(".in.weight")))
                .ok_or("E_MODEL: packed Artwork detail learned input")?;
            // Find the actual reversible packing chain back to texture_source;
            // the specialist never consumes a teacher target, shared codec
            // parameter, or an intermediate native flow state.
            let mut begin=first;let mut wire=key(&nodes[first],0)?;
            while wire!="texture_source"{
                let index=producer(nodes,wire)?;
                if index>=begin||!matches!(nodes[index]["op"].as_str(),Some("reshape"|"transpose"|"pad")){
                    return Err("E_MODEL: packed Artwork detail input is not a reversible source arrangement".into());
                }
                begin=index;wire=key(&nodes[index],0)?;
            }
            let media=out("packed_texture_reconstruction")?;let residual=out("packed_texture_residual")?;
            let end=producer(nodes,residual)?+1;
            // Any following source-bound teacher-only nodes are checked by
            // verify_artwork_corpus_texture. Never publish them as inference.
            extract(heads,g,"texture-detail","artwork.texture-detail",begin,end,&[("media","texture_source")],&[("media",media),("residual",residual)],b)?;
            if heads["texture-detail"]["parameters"].as_object().is_none_or(|m|m.is_empty()||m.keys().any(|k|!k.starts_with("parameter/codec.texture_detail."))){
                return Err("E_MODEL: packed Artwork detail must own its independent learned parameter slots".into());
            }
        }
        return Ok(());
    }

    let typed = role == "native-conditioning";
    let typed_context=typed||foundation_typed;
    let begin = if typed {
        // Odd extents have an extra pad before the first source convolution.
        nodes.iter().position(|v| v["inputs"][0] == "source")
    } else if role == "edit-localization" {
        nodes.iter().position(|v| v["inputs"][0] == "image")
    } else if role == "analytic-drawing" {
        Some(at(
            nodes,
            "embedding",
            "parameter/analytic_drawing.tokens.weight",
        )?)
    } else {
        Some(at(nodes, "conv", "parameter/input.weight")?)
    }
    .filter(|&i| i >= 4)
    .ok_or("E_MODEL: no visual conditioning boundary")?;
    let (left, right) = (&nodes[begin - 2], &nodes[begin - 1]);
    let prompt = key(left, 0)?;
    let cut = producer(nodes, prompt)? + 1;
    let mask = nodes
        .get(cut..begin - 2)
        .filter(|m| m.len() >= 2)
        .ok_or("E_MODEL: no intent mask")?;
    if mask[0]["op"] != "not_equal"
        || mask[0]["inputs"] != json!(["brief_tokens"])
        || mask[0]["attrs"]["scalar"] != 0
        || mask[1]["op"] != "reshape"
        || key(&mask[1], 0)? != edge(cut)
        || key(right, 0)? != edge(cut + 1)
    {
        return Err("E_MODEL: visual mask is not the selected non-padding tokens".into());
    }
    extract(
        heads,
        g,
        "context",
        "intent",
        0,
        cut,
        &[("tokens", "brief_tokens")],
        &[("context", prompt)],
        b,
    )?;
    if typed_context {
        if left["op"] != "concat"
            || right["op"] != "concat"
            || left["attrs"]["axis"] != 1
            || right["attrs"]["axis"] != 3
            || [left, right]
                .iter()
                .any(|r| r["inputs"].as_array().is_none_or(|a| a.len() != 2))
        {
            return Err("E_MODEL: incomplete visual construction join".into());
        }
        extract(
            heads,
            g,
            "native-construction",
            "native.construction",
            cut + 2,
            begin - 2,
            &[
                ("labels", "labels"),
                ("fields", "fields"),
                ("adjacency", "adjacency"),
                ("valid", "valid"),
            ],
            &[("context", key(left, 1)?), ("mask", key(right, 1)?)],
            b,
        )?;
    } else if mask.len() != 2
        || left["op"] != "pad"
        || right["op"] != "pad"
        || left["attrs"]["start"] != json!([0, 0, 0])
        || right["attrs"]["start"] != json!([0, 0, 0, 0])
    {
        return Err("E_MODEL: shifted or detached visual intent".into());
    }
    let mut inputs = vec![
        ("native", nonempty(left, "id")?),
        ("native_mask", nonempty(right, "id")?),
    ];
    if role == "analytic-drawing" {
        inputs.push(("tokens", "tokens"));
        return extract(
            heads,
            g,
            "analytic-drawing",
            "sequence",
            begin,
            nodes.len(),
            &inputs,
            &[("logits", out("logits")?)],
            b,
        );
    }
    if role == "edit-localization" {
        inputs.push(("image", "image"));
        extract(
            heads,
            g,
            "edit-localization",
            "visual.edit-localization",
            begin,
            nodes.len(),
            &inputs,
            &[("logits", out("logits")?)],
            b,
        )?;
        // BCE was trained on logits, not saturated probabilities. Reattach
        // precisely the parameter-free sigmoid used by the portable head.
        let edit = heads
            .get_mut("edit-localization")
            .ok_or("E_MODEL: edit head")?;
        let logit = nonempty(&edit["outputs"], "logits")?.to_owned();
        let rows = edit["nodes"]
            .as_array_mut()
            .ok_or("E_MODEL: visual logits")?;
        let shape = rows[producer(rows, &logit)?]["shape"].clone();
        let id = edge(rows.len());
        rows.push(json!({"id":id,"op":"sigmoid","attrs":{},"shape":shape,"inputs":[logit]}));
        edit["outputs"]["probability"] = json!(id);
        return Ok(());
    }
    inputs.extend([("state", "state"), ("time", "time")]);
    let velocity = out("velocity")?;
    let end = producer(nodes, velocity)? + 1;
    let flow = at(nodes, "conv", "parameter/input.weight")?;
    if typed {
        let source = key(&nodes[at(nodes, "conv", "parameter/source.weight")?], 0)?;
        extract(
            heads,
            g,
            "source-encode",
            "codec.encode",
            begin,
            flow,
            &[("media", "source")],
            &[("latent", source)],
            b,
        )?;
        inputs.push(("source", source));
        let dec = at(nodes, "conv", "parameter/codec.decoder.0.weight")?;
        // Bootstrap admission checked the full endpoint equation; recheck
        // the cut and require the decoder identical to the codec's graph.
        if dec != end + 5 || key(&nodes[dec], 0)? != edge(dec - 1) {
            return Err("E_MODEL: detached visual protected endpoint".into());
        }
        extract(
            heads,
            g,
            "decode",
            "codec.decode",
            dec,
            producer(nodes,out("protected_endpoint")?)?+1,
            &[("latent", key(&nodes[dec], 0)?)],
            &[("media", out("protected_endpoint")?)],
            b,
        )?;
    } else if begin != flow {
        return Err("E_MODEL: unrelated acquired flow output".into());
    }
    extract(
        heads,
        g,
        if typed { "flow-source" } else { "flow" },
        "media.velocity",
        flow,
        end,
        &inputs,
        &[("velocity", velocity)],
        b,
    )
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<Heads> {
    let profile = &arch["source"]["imageProfile"];
    let spec = &arch["source"]["ownedArchitecture"];
    let mut heads = Heads::new();
    let flow = match spec["profile"].as_str() {
        Some("E01") => "image-flow",
        Some("E02") => "realistic-image-flow",
        _ => return Err("E_MODEL: selected visual profile required".into()),
    };
    crate::owned_artwork_corpus::radiance::verify_graph(profile,&arch["programs"]["native-conditioning"],b)?;
    crate::owned_artwork_corpus::foundation::verify_graph(profile,&arch["programs"][flow],&arch["programs"]["codec"],b)?;
    crate::owned_artwork_corpus::codec_radiance::verify_graph(profile,&arch["programs"]["codec"],b)?;
    crate::owned_artwork_corpus::latent_detail::verify(arch)?;
    crate::owned_artwork_corpus::stochastic_detail::verify(arch)?;
    crate::owned_artwork_corpus::flow_detail::verify(arch,b)?;
    crate::owned_artwork_corpus::scene_grid::verify(arch,b)?;
    crate::owned_artwork_corpus::coarse_velocity::verify(arch,b)?;
    crate::owned_artwork_corpus::fine_velocity::verify(arch,b)?;
    for role in ["codec", flow, "native-conditioning", "edit-localization"] {
        split(&mut heads, &arch["programs"][role], role, role==flow&&crate::owned_artwork_corpus::foundation_context::enabled(profile), b)?;
    }
    if flow == "image-flow" {
        split(
            &mut heads,
            &arch["programs"]["analytic-drawing"],
            "analytic-drawing",
            false,
            b,
        )?;
    }
    let get = |v: &Value| {
        v.as_u64()
            .filter(|v| (1..=1 << 20).contains(v))
            .ok_or("E_MODEL: visual resource bound")
    };
    let (text, nodes) = (
        get(&profile["context_capacity"])?,
        get(&profile["construction"]["nodes"])?,
    );
    let extent = &profile["extent"];
    let (h, w) = (get(&extent[0])?, get(&extent[1])?);
    let width = get(&spec["context_width"])?;
    let n = spec["codec_widths"]
        .as_array()
        .filter(|n| !n.is_empty() && n.len() <= 16)
        .ok_or("E_MODEL: codec widths")?
        .len();
    let shape = json!([
        1,
        spec["latent_channels"],
        h.div_ceil(1 << n),
        w.div_ceil(1 << n)
    ]);
    let raster = json!([1, spec["input_channels"], h, w]);
    let input = |key: &str, name: &str| &heads[key]["inputs"][name]["shape"];
    if profile.get("artworkDetailPacking").is_some()!=heads.contains_key("texture-detail")||heads.get("texture-detail").is_some_and(|head|
        head["inputs"].as_object().is_none_or(|v|v.len()!=1)||head["outputs"].as_object().is_none_or(|v|v.len()!=2)||
        head["inputs"]["media"]["shape"]!=raster||head["outputs"]["media"].as_str().is_none()||head["outputs"]["residual"].as_str().is_none()){
        return Err("E_MODEL: exactly selected packed Artwork detail production head".into());
    }
    if crate::owned_artwork_corpus::latent_detail::enabled(profile)!=heads.contains_key("latent-detail")||heads.get("latent-detail").is_some_and(|g|g["inputs"]["latent"]["shape"]!=shape||g["inputs"]["base"]["shape"]!=raster||g["inputs"].as_object().is_none_or(|v|v.len()!=2)||g["outputs"].as_object().is_none_or(|v|v.len()!=1)){return Err("E_MODEL: actual latent detail production cut".into());}
    if crate::owned_artwork_corpus::stochastic_detail::enabled(profile)!=heads.contains_key("detail-flow")||heads.get("detail-flow").is_some_and(|g|
        g["inputs"]["latent"]["shape"]!=shape||g["inputs"]["time"]["shape"]!=json!([1])||g["inputs"].as_object().is_none_or(|m|m.len()!=if crate::owned_artwork_corpus::stochastic_detail::semantic(profile){5}else{3})||g["outputs"].as_object().is_none_or(|m|m.len()!=1)){
        return Err("E_MODEL: actual independent detail production field cut".into());
    }
    if text < 3
        || *input("context", "tokens") != json!([1, text])
        || *input("source-encode", "media") != raster
        || *input("decode", "latent") != shape
        || *input("edit-localization", "image") != raster
        || *input("flow-source", "source") != shape
        || ["flow", "flow-source"]
            .iter()
            .any(|k| *input(k, "state") != shape || *input(k, "time") != json!([1]))
        || [
            "flow",
            "flow-source",
            "edit-localization",
            "analytic-drawing",
        ]
        .iter()
        .any(|k| {
            heads.contains_key(*k)
                && (*input(k, "native") != json!([1, text + nodes, width])
                    || *input(k, "native_mask") != json!([1, 1, 1, text + nodes]))
        })
    {
        return Err("E_MODEL: inconsistent source, mask, codec or intent grid".into());
    }
    Ok(heads)
}
