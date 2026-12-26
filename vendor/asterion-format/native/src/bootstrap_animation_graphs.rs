//! Recover the actual twelve E04 inference interiors from the seven visited
//! V2 programs. No separately supplied inference graph or parameter table.
use super::super::finish::{at, edge, extract, key, producer};
use super::{json, nonempty, BTreeMap, Budget, Result, Value};

type Heads = BTreeMap<&'static str, Value>;

fn cut(heads: &mut Heads, g: &Value, role: &'static str, b: &mut Budget<'_>) -> Result<()> {
    let n = g["nodes"]
        .as_array()
        .filter(|n| !n.is_empty())
        .ok_or("E_MODEL: E04 nodes")?;
    if g["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1" {
        return Err("E_MODEL: E04 inference numeric policy".into());
    }
    if role == "temporal-codec" {
        let start = at(n, "conv", "parameter/codec.decoder.0.weight")?;
        let latent = key(&n[start], 0)?;
        let decoded = nonempty(&g["outputs"], "reconstruction")?;
        // Never expose the teaching clip or finite difference targets.
        if producer(n, latent)? + 1 != start || producer(n, decoded)? + 10 != n.len() {
            return Err("E_MODEL: E04 clip codec boundary".into());
        }
        extract(
            heads,
            g,
            "clip-encoder",
            "codec.encode",
            0,
            start,
            &[("media", "media")],
            &[("latent", latent)],
            b,
        )?;
        // A clip page may authorize conversion of its external float64
        // samples. An internal expanded f32 still never crosses that port.
        let media = heads
            .get_mut("clip-encoder")
            .ok_or("E_MODEL: E04 encoder")?["inputs"]["media"]
            .as_object_mut()
            .ok_or("E_MODEL: E04 encoder input")?;
        if let Some(policy) = media.remove("conversion") {
            if policy
                != json!({"from":["float64","<f8",">f8"], "to":"f32","rounding":"nearest-even","purpose":"derived-conditioning"})
            {
                return Err("E_MODEL: E04 clip input conversion".into());
            }
        }
        return extract(
            heads,
            g,
            "decode",
            "codec.decode",
            start,
            producer(n, decoded)? + 1,
            &[("latent", latent)],
            &[("media", decoded)],
            b,
        );
    }

    // The intent graph has its own internal attention mask. The *external*
    // one is the final not_equal(brief_tokens, 0) immediately after it.
    let stop = n
        .iter()
        .rposition(|v| v["op"] == "not_equal" && v["inputs"] == json!(["brief_tokens"]))
        .filter(|&i| i > 0 && i + 4 < n.len())
        .ok_or("E_MODEL: E04 brief mask")?;
    if n[stop]["attrs"]["scalar"] != 0
        || n[stop + 1]["op"] != "reshape"
        || key(&n[stop + 1], 0)? != edge(stop)
    {
        return Err("E_MODEL: altered E04 context mask".into());
    }
    extract(
        heads,
        g,
        "context",
        "intent",
        0,
        stop,
        &[("tokens", "brief_tokens")],
        &[("context", nonempty(&n[stop - 1], "id")?)],
        b,
    )?;
    let typed = matches!(role, "native-conditioning" | "spatial-motion");
    let join = if typed {
        n.iter()
            .position(|v| v["op"] == "concat" && v["inputs"][0] == edge(stop - 1))
            .filter(|&i| i > stop + 2 && i + 2 < n.len())
            .ok_or("E_MODEL: E04 construction join")?
    } else {
        stop + 2
    };
    let (a, m) = (&n[join], &n[join + 1]);
    if key(a, 0)? != edge(stop - 1) || key(m, 0)? != edge(stop + 1) {
        return Err("E_MODEL: E04 unbound context or mask".into());
    }
    if typed {
        if a["op"] != "concat"
            || m["op"] != "concat"
            || a["attrs"]["axis"] != 1
            || m["attrs"]["axis"] != 3
        {
            return Err("E_MODEL: E04 construction context axis".into());
        }
        extract(
            heads,
            g,
            "native-construction",
            "native.construction",
            stop + 2,
            join,
            &[
                ("labels", "labels"),
                ("fields", "fields"),
                ("adjacency", "adjacency"),
                ("valid", "valid"),
            ],
            &[("context", key(a, 1)?), ("mask", key(m, 1)?)],
            b,
        )?;
    } else if a["op"] != "pad"
        || m["op"] != "pad"
        || a["attrs"]["start"] != json!([0, 0, 0])
        || m["attrs"]["start"] != json!([0, 0, 0, 0])
    {
        return Err("E_MODEL: shifted E04 context".into());
    }
    let mut start = join + 2;
    let mut inputs = vec![
        ("native", nonempty(a, "id")?),
        ("native_mask", nonempty(m, "id")?),
    ];
    let (name, entry, output) = match role {
        "temporal-flow" | "native-conditioning" => {
            inputs.extend([("state", "state"), ("time", "time")]);
            let begin = at(n, "conv", "parameter/input.weight")?;
            if typed {
                let wire = key(&n[at(n, "conv", "parameter/source.weight")?], 0)?;
                let pair = g["inputs"].get("next_image").is_some();
                let bridge = if pair {4} else {2};
                if producer(n, wire)? + 1 != begin || begin <= start + bridge || n[start]["op"] != "reshape" || key(&n[start],0)?!="image" {
                    return Err("E_MODEL: E04 known opening source".into());
                }
                let source_ports:Vec<(&str,&str)>=if pair{
                    if n[start+1]["op"]!="reshape"||key(&n[start+1],0)?!="next_image"||n[start+2]["op"]!="expand"||key(&n[start+2],0)?!=edge(start+1)||
                        n[start+3]["op"]!="concat"||n[start+3]["attrs"]["axis"]!=2||n[start+3]["inputs"]!=json!([edge(start),edge(start+2)]){
                        return Err("E_MODEL: E04 two-frame prefix must retain known samples in order".into());
                    }
                    vec![("media","image"),("next","next_image")]
                }else{
                    if n[start+1]["op"]!="expand"||key(&n[start+1],0)?!=edge(start){return Err("E_MODEL: E04 repeated still source".into());}
                    vec![("media","image")]
                };
                extract(heads,g,"source-encode","source.animation",start,begin,&source_ports,&[("latent",wire)],b)?;
                // The exact acquired codec is shared. Only the parameter-free
                // prefix adapter differs; its known-frame hold is not a target.
                extract(heads,g,"clip-encoder","codec.encode",start+bridge,begin,&[("media",nonempty(&n[start+bridge-1],"id")?)],&[("latent",wire)],b)?;
                inputs.push(("source", wire));
                start = begin;
            } else if begin != start {
                return Err("E_MODEL: unexpected E04 unconditioned field".into());
            }
            (
                if typed { "flow-source" } else { "flow" },
                "media.velocity",
                "velocity",
            )
        }
        "edit-localization" => {
            inputs.push(("image", "image"));
            ("edit-localization", "visual.edit-localization", "logits")
        }
        "artwork-correspondence" => {
            let begin = at(n, "embedding", "parameter/artwork_plan.tokens.weight")?;
            if begin <= start + 3 {
                return Err("E_MODEL: missing E04 artwork projection".into());
            }
            let (left, ones, right) = (&n[begin - 3], &n[begin - 2], &n[begin - 1]);
            if left["op"] != "concat"
                || left["attrs"]["axis"] != 1
                || key(left, 0)? != inputs[0].1
                || right["op"] != "concat"
                || right["attrs"]["axis"] != 3
                || key(right, 0)? != inputs[1].1
                || key(right, 1)? != edge(begin - 2)
                || ones["op"] != "constant"
                || ones["attrs"]["values"]
                    .as_array()
                    .is_none_or(|v| v.is_empty() || v.iter().any(|x| *x != 1))
            {
                return Err("E_MODEL: E04 artwork attention must observe each still patch".into());
            }
            extract(
                heads,
                g,
                "artwork-source",
                "animation.source.context",
                start,
                begin - 3,
                &[("media", "media")],
                &[("context", key(left, 1)?)],
                b,
            )?;
            inputs = vec![
                ("native", nonempty(left, "id")?),
                ("native_mask", nonempty(right, "id")?),
                ("tokens", "tokens"),
            ];
            start = begin;
            (role, "sequence", "logits")
        }
        "spatial-motion" | "spatial-construction" => {
            inputs.push(("tokens", "tokens"));
            (
                if typed {
                    "spatial-motion"
                } else {
                    "spatial-scene"
                },
                "sequence",
                "logits",
            )
        }
        _ => return Err("E_MODEL: unknown E04 curriculum".into()),
    };
    extract(
        heads,
        g,
        name,
        entry,
        start,
        n.len(),
        &inputs,
        &[(output, nonempty(&g["outputs"], output)?)],
        b,
    )?;
    if name == "edit-localization" {
        // Training uses BCE-with-logits. Restore only the parameter-free
        // probability projection specified by portable.visual.edit-localization.
        let graph = heads.get_mut(name).ok_or("E_MODEL: E04 editing")?;
        let id = edge(n.len() - start);
        let probability = json!({"op":"sigmoid","attrs":{},"id":id,"inputs":[graph["outputs"]["logits"]],
                                 "shape":n[n.len()-1]["shape"]});
        graph["nodes"]
            .as_array_mut()
            .ok_or("E_MODEL: edit nodes")?
            .push(probability);
        graph["outputs"]["probability"] = json!(id);
    }
    Ok(())
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<Heads> {
    let mut heads = Heads::new();
    for role in [
        "temporal-codec",
        "temporal-flow",
        "native-conditioning",
        "spatial-motion",
        "spatial-construction",
        "artwork-correspondence",
        "edit-localization",
    ] {
        cut(&mut heads, &arch["programs"][role], role, b)?;
    }
    // The acquired temporal encoder is also needed to refine an actual
    // coarse moving-image window. It retains exactly the trained slots.
    let profile = &arch["source"]["animationProfile"];
    let spec = &arch["source"]["ownedArchitecture"];
    let dimension = |x: &Value| {
        x.as_u64()
            .filter(|n| (1..=1 << 20).contains(n))
            .ok_or("E_MODEL: E04 dimension")
    };
    let count = dimension(&profile["context_capacity"])?;
    let nodes = dimension(&profile["construction"]["nodes"])?;
    let width = dimension(&spec["context_width"])?;
    let shape = |head: &str, port: &str| &heads[head]["inputs"][port]["shape"];
    let latent = shape("flow", "state");
    if let Some(levels)=profile.get("temporal_downsample_levels"){
        let levels=levels.as_u64().ok_or("E_MODEL: temporal downsample levels")?;
        let codec_levels=spec["codec_widths"].as_array().ok_or("E_MODEL: codec topology")?.len()as u64;
        if levels>=codec_levels||dimension(&latent[2])?!=dimension(&profile["extent"][0])?.div_ceil(1u64.checked_shl(levels.try_into()?).ok_or("E_LIMIT: temporal axis")?)||dimension(&latent[2])?<2{
            return Err("E_MODEL: actual E04 temporal latent does not preserve distinct samples".into());
        }
        // Both actual training fields must exercise independent temporal
        // attention slots, not just carry unused names in a parameter table.
        for head in ["flow","flow-source"]{
            let parameters=heads[head]["parameters"].as_object().ok_or("E_MODEL: temporal attention parameters")?;
            for i in 0..dimension(&spec["depth"])?{for slot in ["temporal_norm.weight","temporal.q.weight","temporal.k.weight","temporal.v.weight","temporal.out.weight"]{
                let expected=format!("blocks.{i}.{slot}");
                if !parameters.values().any(|row|row["owned_name"]==expected){return Err("E_MODEL: missing acquired temporal-axis field".into());}
            }}
        }
    }
    let prefix=profile.get("motion_prefix_frames");
    let next=shape("source-encode","next");
    if prefix.is_some_and(|p|p!=2)||prefix.is_some()!=!next.is_null()||prefix.is_some()&&next!=shape("source-encode","media"){
        return Err("E_MODEL: signed two-frame source adapter differs from its profile".into());
    }
    let patches = dimension(&latent[3])? * dimension(&latent[4])?;
    if heads.len() != 12
        || spec["input_channels"] != 4
        || count < 3
        || *shape("context", "tokens") != json!([1, count])
        || *shape("native-construction", "labels")
            != json!([1, nodes, profile["construction"]["label_tokens"]])
        || shape("flow-source", "state") != latent
        || shape("flow-source", "source") != latent
        || shape("decode", "latent") != latent
        || *shape("clip-encoder", "media") != json!([1,4,profile["extent"][0],profile["extent"][1],profile["extent"][2]])
        || shape("source-encode", "media") != shape("artwork-source", "media")
        || [
            "flow",
            "flow-source",
            "spatial-motion",
            "spatial-scene",
            "edit-localization",
            "artwork-correspondence",
        ]
        .iter()
        .any(|k| {
            let length = count
                + nodes
                + if *k == "artwork-correspondence" {
                    patches
                } else {
                    0
                };
            *shape(k, "native") != json!([1, length, width])
                || *shape(k, "native_mask") != json!([1, 1, 1, length])
        })
    {
        return Err("E_MODEL: E04 production heads differ from selected grid".into());
    }
    Ok(heads)
}

#[cfg(test)]
mod temporal_detail_tests {
    use super::*;
    use std::{io::Read,sync::atomic::AtomicBool};
    #[test]
    fn full_animation_source_recovers_the_actual_trained_clip_encoder()->Result<()> {
        // Use the real reproducible signed-source topology, not a toy
        // unrelated graph or a separately invented inference network.
        let mut bytes=Vec::new();flate2::read::GzDecoder::new(include_bytes!("animation_training_seed.json.gz").as_slice()).read_to_end(&mut bytes)?;
        let seed:Value=serde_json::from_slice(&bytes)?;
        let program=&seed["programs"].as_array().unwrap().iter().find(|row|row["operation"]==seed["architecture"]).unwrap()["program"];
        let bindings=program["body"]["bindings"].as_array().unwrap();
        let constant=|name:&str|bindings.iter().find(|row|row["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
        let mut architecture=constant("architecture");architecture["source"]=constant("source");
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:64<<20,output_bytes:64<<20,memory_bytes:512<<20,..Default::default()},&cancel);
        let heads=recover(&architecture,&mut b)?;
        assert_eq!(heads.len(),12);let encoder=&heads["clip-encoder"];
        assert_eq!(encoder["inputs"]["media"]["shape"],json!([1,4,8,128,128]));
        assert_eq!(heads["flow"]["inputs"]["state"]["shape"],json!([1,8,4,16,16]));
        assert_eq!(heads["source-encode"]["inputs"]["next"]["shape"],json!([1,4,128,128]));
        assert_eq!(heads["source-encode"]["nodes"][3]["op"],"concat");
        assert!(heads["flow"]["parameters"].as_object().unwrap().values().any(|row|row["owned_name"]=="blocks.0.temporal.q.weight"));
        let slots=|graph:&Value|graph["parameters"].as_object().unwrap().values().map(|row|row["owned_name"].as_str().unwrap().to_owned()).collect::<std::collections::BTreeSet<_>>();
        let temporal=slots(encoder);let still=slots(&heads["source-encode"]);
        assert!(!temporal.is_empty());assert_eq!(temporal,still);
        assert!(temporal.is_subset(&slots(&architecture["programs"]["temporal-codec"])));
        // Admission exercises the actual source-defined seven training graphs,
        // including every new temporal parameter and the paired prefix input.
        // This is a topology grant, not a claim that optimization occurred.
        let enrolled=&seed["programs"].as_array().unwrap().iter().find(|r|r["kernel"]=="tensor.acquire").unwrap()["program"];
        let mut stages=program["body"]["body"]["fields"]["architectureProposal"]["fields"]["acquisition"]["fields"]["stages"]["value"]["value"].clone();
        for stage in stages.as_array_mut().ok_or("E_TEST: exact signed Animation stages")?{stage["corpus"]=json!("animation");}
        let opt=&enrolled["policy"]["optimizer"];
        let proposal=json!({"architecture":architecture,"acquisition":{"seed":1,"steps":28,"learning_rate":opt["learningRate"],"weight_decay":opt["weightDecay"],
            "gradient_clip":opt["gradientClip"],"checkpoint_every":1,"device":"native","stages":stages,"maximum_sample_bytes":512<<20}});
        let authority=json!({"architectureLimits":enrolled["architectureLimits"],"devices":["native"],"maximumSteps":28,"maximumSampleBytes":512<<20,"maximumStages":7,"maximumScheduleWeight":7,
            "learningRateRange":[opt["learningRate"],opt["learningRate"]],"weightDecayRange":[opt["weightDecay"],opt["weightDecay"]],"gradientClipRange":[opt["gradientClip"],opt["gradientClip"]]});
        let mut grant=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:64<<20,output_bytes:64<<20,memory_bytes:2<<30,..Default::default()},&cancel);
        let admitted=crate::owned_graph::admit(&proposal,enrolled,&authority,&json!({}),&mut grant)?;
        assert_eq!(admitted.recipe["stages"].as_array().unwrap().len(),7);
        assert!(admitted.graphs["native-conditioning"]["inputs"].get("next_image").is_some());
        Ok(())
    }
}

#[cfg(test)]
mod specialist_growth_tests{
    use super::*;
    use std::{io::Read,sync::atomic::AtomicBool};
    #[test]
    fn actual_temporal_and_action_specialists_reach_the_production_heads()->Result<()> {
        let mut bytes=Vec::new();
        flate2::read::GzDecoder::new(include_bytes!("animation_training_seed.json.gz").as_slice()).read_to_end(&mut bytes)?;
        let seed:Value=serde_json::from_slice(&bytes)?;
        let program=&seed["programs"].as_array().unwrap().iter().find(|row|row["operation"]==seed["architecture"]).unwrap()["program"];
        let bindings=program["body"]["bindings"].as_array().unwrap();
        let constant=|name:&str|bindings.iter().find(|r|r["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
        let mut architecture=constant("architecture");architecture["source"]=constant("source");
        let plans=[
            ("temporal-specialist",vec!["temporal-flow","native-conditioning"],"parameter/blocks.",".temporal.out.weight",false,true,vec!["flow","flow-source"]),
            ("composition-specialist",vec!["temporal-flow","native-conditioning"],"parameter/blocks.",".ff.down.weight",false,false,vec!["flow","flow-source"]),
            ("decoder-specialist",vec!["temporal-codec"],"parameter/codec.decoder.1.second.weight","",true,false,vec!["decode"]),
            ("artwork-specialist",vec!["artwork-correspondence"],"parameter/artwork_plan.blocks.",".ff.down.weight",false,false,vec!["artwork-correspondence"]),
            ("action-specialist",vec!["spatial-motion"],"parameter/spatial_plan.blocks.",".ff.down.weight",false,false,vec!["spatial-motion"]),
            ("scene-specialist",vec!["spatial-construction"],"parameter/spatial_scene.blocks.",".ff.down.weight",false,false,vec!["spatial-scene"]),
            ("edit-specialist",vec!["edit-localization"],"parameter/edit.blocks.",".ff.down.weight",false,false,vec!["edit-localization"]),
        ];
        let cancel=AtomicBool::new(false);
        for (id,roles,prefix,suffix,spatial,temporal,heads_expected) in plans{
            let targets=roles.iter().map(|role|{
                let nodes=architecture["programs"][*role]["nodes"].as_array().unwrap();
                let i=nodes.iter().rposition(|n|n["inputs"][1].as_str().is_some_and(|p|p.starts_with(prefix)&&p.ends_with(suffix))).unwrap();
                json!({"graph":role,"edge":nodes[if temporal{i}else{i+1}]["id"]})
            }).collect::<Vec<_>>();
            let mut spec=targets[0].clone();
            for (field,v) in [("id",json!(id)),("width",json!(256)),("depth",json!(3)),("attentionHeads",json!(if temporal{8}else{0})),("causal",json!(false)),
                ("mirrors",json!(&targets[1..]))]{spec[field]=v;}
            if spatial{spec["spatialKernel"]=json!(3);}else{spec["deepResidual"]=json!(true);}
            spec["optionalSpecialist"]=json!(true);
            let p=json!({"architecture":architecture});
            let plan=json!({"schema":"asterion.native-component-expansion-plan/1","components":[spec]});
            let mut budget=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:512<<20,..Default::default()},&cancel);
            let expanded=crate::native_session::initial_acquisition::construct_architecture(&p,&plan,&mut budget)?;
            let next=&expanded["architecture"];
            for (name,row) in architecture["parameters"].as_object().unwrap(){
                assert_eq!(&next["parameters"][name],row);
            }
            let heads=recover(next,&mut budget)?;
            for k in heads_expected{
                let actual=heads[k]["parameters"].as_object().unwrap();
                let added=next["source"]["nativeEvolution"]["newParameters"].as_array().unwrap();
                assert!(added.iter().all(|v|actual.contains_key(v.as_str().unwrap())),"{id} not fully lowered into {k}");
                let mut numeric=crate::owned_inference::Budget::new(512<<20,10_000_000_000);
                let (inactive,receipt)=crate::owned_inference::route_specialists(&heads[k],&json!([]),&mut numeric,&cancel)?;
                assert!(added.iter().all(|v|!inactive["parameters"].as_object().unwrap().contains_key(v.as_str().unwrap())));
                assert!(receipt["omittedParameterElements"].as_u64().unwrap()>0);
                assert_eq!(inactive["inputs"],heads[k]["inputs"]);
                let (active,receipt)=crate::owned_inference::route_specialists(&heads[k],&json!([id]),&mut numeric,&cancel)?;
                assert!(added.iter().all(|v|active["parameters"].as_object().unwrap().contains_key(v.as_str().unwrap())));
                assert_eq!(receipt["active"],json!([id]));
            }
            assert!(next["source"]["nativeEvolution"]["newLearnedParameters"].as_u64().unwrap()>0);
        }
        Ok(())
    }

    #[test]
    fn actual_direct_source_tiers_extract_every_production_head()->Result<()>{
        let cancel=AtomicBool::new(false);
        for (bytes,expected) in [
            (include_bytes!("animation_training_seed_professional.json.gz").as_slice(),803216405u64),
            (include_bytes!("animation_training_seed_large.json.gz").as_slice(),4944963605u64),
        ]{
            let mut raw=Vec::new();flate2::read::GzDecoder::new(bytes).read_to_end(&mut raw)?;
            let seed:Value=serde_json::from_slice(&raw)?;
            let program=&seed["programs"].as_array().unwrap().iter().find(|row|row["operation"]==seed["architecture"]).unwrap()["program"];
            let bindings=program["body"]["bindings"].as_array().unwrap();
            let constant=|name:&str|bindings.iter().find(|row|row["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
            let mut architecture=constant("architecture");architecture["source"]=constant("source");
            let count=architecture["parameters"].as_object().unwrap().values().filter(|row|row["trainable"]==true)
                .map(|r|r["shape"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()).product::<u64>()).sum::<u64>();
            assert_eq!(count,expected);assert_eq!(seed["sourceTier"]["declaredTrainableParameters"],expected);
            let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:2<<30,..Default::default()},&cancel);
            let heads=recover(&architecture,&mut b)?;
            assert_eq!(heads.len(),12);
            assert_eq!(seed["sourceTier"]["learnedQualityEstablished"],false);
        }
        Ok(())
    }
}
