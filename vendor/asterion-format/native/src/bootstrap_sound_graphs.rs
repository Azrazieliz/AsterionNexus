//! Recover the inference graphs from the *visited* E05 teaching graphs.
//! Inverse of bootstrap_sound._Join.apply. Only rename local wires and
//! expose real intermediate ports; no synthesis from parameter names.
use super::{json, nonempty, object, value_bytes, BTreeMap, Budget, Result, Value};

fn edge(i: usize) -> String {
    format!("value/{i:08}")
}

fn key(node: &Value, i: usize) -> Result<&str> {
    node["inputs"][i]
        .as_str()
        .ok_or_else(|| "E_MODEL: missing Sound edge".into())
}
fn at(nodes: &[Value], operation: &str, parameter: &str) -> Result<usize> {
    nodes
        .iter()
        .position(|v| v["op"] == operation && v["inputs"][1] == parameter)
        .ok_or_else(|| format!("E_MODEL: missing Sound cut {parameter}").into())
}
fn producer(nodes: &[Value], name: &str) -> Result<usize> {
    let i = name
        .strip_prefix("value/")
        .and_then(|v| v.parse::<usize>().ok())
        .filter(|&i| i < nodes.len())
        .ok_or("E_MODEL: Sound wire outside graph")?;
    if nodes[i]["id"] != name || name != edge(i) {
        return Err("E_MODEL: noncanonical Sound wire".into());
    }
    Ok(i)
}

struct Cuts<'a> {
    profile: &'a Value,
    spec: &'a Value,
    heads: BTreeMap<&'static str, Value>,
}
impl Cuts<'_> {
    // All incoming edges must be explicit original graph inputs, parameters
    // or named cuts. In particular no teacher target becomes an input.
    fn extract(
        &mut self,
        g: &Value,
        name: &'static str,
        entry: &str,
        start: usize,
        end: usize,
        inputs: &[(&str, &str)],
        outputs: &[(&str, &str)],
        b: &mut Budget<'_>,
    ) -> Result<()> {
        let all = g["nodes"].as_array().ok_or("E_MODEL: Sound graph")?;
        let rows = all
            .get(start..end)
            .filter(|s| !s.is_empty())
            .ok_or("E_MODEL: empty sound cut")?;
        let mut aliases = BTreeMap::new();
        let mut graph = json!({"version":1,"origin":"asterion-developed","entry":entry,
            "owned_architecture":g["owned_architecture"],"numerical_policy":g["numerical_policy"],
            "inputs":{},"parameters":{},"outputs":{}});
        for &(port, wire) in inputs {
            if aliases.insert(wire.to_string(), port.to_string()).is_some() {
                return Err("E_MODEL: aliased Sound ports".into());
            }
            graph["inputs"][port] = if let Some(desc) = g["inputs"].get(wire) {
                desc.clone()
            } else {
                let i = producer(all, wire)?;
                if i >= start {
                    return Err("E_MODEL: internal Sound edge masquerades as an input".into());
                }
                json!({"shape":all[i]["shape"],"dtype":"f32le"})
            };
        }
        let mut nodes = Vec::with_capacity(rows.len());
        let mut used = std::collections::BTreeSet::new();
        for (i, row) in rows.iter().enumerate() {
            b.charge(
                value_bytes(row, b.limits.memory_bytes, 0)?.div_ceil(16) + 1,
                0,
            )?;
            let id = edge(start + i);
            if row["id"] != id {
                return Err("E_MODEL: unexpected Sound node identity".into());
            }
            let mut target = row.clone();
            target["id"] = json!(edge(i));
            for arg in target["inputs"]
                .as_array_mut()
                .ok_or("E_MODEL: Sound input")?
            {
                let input = arg.as_str().ok_or("E_MODEL: Sound operand")?;
                if let Some(desc) = g["parameters"].get(input) {
                    if input.strip_prefix("parameter/") != desc["owned_name"].as_str() {
                        return Err("E_MODEL: Sound parameter mapping differs".into());
                    }
                    graph["parameters"][input] = desc.clone();
                } else {
                    let mapped = aliases
                        .get(input)
                        .ok_or("E_MODEL: outside Sound cut dependency")?;
                    used.insert(mapped.clone());
                    *arg = json!(mapped);
                }
            }
            if aliases.insert(id, edge(i)).is_some() {
                return Err("E_MODEL: repeated Sound edge".into());
            }
            nodes.push(target);
        }
        for &(port, wire) in outputs {
            if !(start..end).contains(&producer(all, wire)?) {
                return Err("E_MODEL: Sound output not produced by its own graph".into());
            }
            let alias = aliases.get(wire).ok_or("E_MODEL: unbound Sound output")?;
            used.insert(alias.clone());
            graph["outputs"][port] = json!(alias);
        }
        if object(&graph, "inputs")?.keys().any(|k| !used.contains(k))
            || (0..nodes.len()).any(|i| !used.contains(&edge(i)))
            || !graph["parameters"].is_object()
            || graph["parameters"].as_object().is_none_or(|m| m.is_empty())
        {
            return Err("E_MODEL: disconnected Sound inference path".into());
        }
        graph["nodes"] = Value::Array(nodes);
        if let Some(old) = self.heads.get(name) {
            if old != &graph {
                return Err(
                    format!("E_MODEL: different {name} learned by different Sound stages").into(),
                );
            }
        } else {
            self.heads.insert(name, graph);
        }
        Ok(())
    }

    fn split(&mut self, role: &str, g: &Value, b: &mut Budget<'_>) -> Result<()> {
        let nodes = g["nodes"]
            .as_array()
            .filter(|n| !n.is_empty())
            .ok_or("E_MODEL: Sound nodes")?;
        if g["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1" {
            return Err("E_MODEL: Sound numeric policy".into());
        }
        if role == "audio-codec" {
            let dec = at(nodes, "conv", "parameter/audio.codec.decoder.0.weight")?;
            let latent = key(&nodes[dec], 0)?;
            self.extract(
                g,
                "source-audio-context",
                "codec.encode",
                0,
                dec,
                &[("media", "media")],
                &[("latent", latent)],
                b,
            )?;
            return self.extract(
                g,
                "decode",
                "codec.decode",
                dec,
                nodes.len(),
                &[("latent", latent)],
                &[("media", nonempty(&g["outputs"], "reconstruction")?)],
                b,
            );
        }
        let sequence = matches!(role, "sound-structure" | "long-form-sound");
        let arrangement = role == "long-form-sound";
        let score = at(
            nodes,
            "embedding",
            if arrangement {
                "parameter/long_form.tokens.weight"
            } else {
                "parameter/structure.tokens.weight"
            },
        )?;
        let [left, right] = nodes
            .get(score.saturating_sub(2)..score)
            .ok_or("E_MODEL: brief inputs")?
        else {
            return Err("E_MODEL: missing Sound condition".into());
        };
        let prompt = key(left, 0)?;
        let prompt_end = producer(nodes, prompt)? + 1;
        let mask = key(right, 0)?;
        let remaining = nodes
            .get(prompt_end..score)
            .ok_or("E_MODEL: Sound context boundary")?;
        if remaining.len() < 4
            || remaining[0]["op"] != "not_equal"
            || remaining[0]["inputs"] != json!(["brief_tokens"])
            || remaining[0]["attrs"]["scalar"] != 0
            || remaining[1]["op"] != "reshape"
            || key(&remaining[1], 0)? != edge(prompt_end)
            || mask != edge(prompt_end + 1)
        {
            return Err("E_MODEL: unbound Sound padding mask".into());
        }
        self.extract(
            g,
            "context",
            "intent",
            0,
            prompt_end,
            &[("tokens", "brief_tokens")],
            &[("context", prompt)],
            b,
        )?;
        if role == "native-conditioning" {
            if left["op"] != "concat"
                || right["op"] != "concat"
                || left["attrs"]["axis"] != 1
                || right["attrs"]["axis"] != 3
            {
                return Err("E_MODEL: Sound native context join".into());
            }
            self.extract(
                g,
                "native-construction",
                "native.construction",
                prompt_end + 2,
                score - 2,
                &[
                    ("labels", "labels"),
                    ("fields", "fields"),
                    ("adjacency", "adjacency"),
                    ("valid", "valid"),
                ],
                &[("context", key(left, 1)?), ("mask", key(right, 1)?)],
                b,
            )?;
        } else if remaining.len() != 4
            || left["op"] != "pad"
            || right["op"] != "pad"
            || left["attrs"]["start"] != json!([0, 0, 0])
            || right["attrs"]["start"] != json!([0, 0, 0, 0])
        {
            return Err("E_MODEL: off-origin Sound context".into());
        }
        let context = [
            ("native", nonempty(left, "id")?),
            ("native_mask", nonempty(right, "id")?),
            (
                "tokens",
                if arrangement {
                    "form"
                } else if sequence {
                    "tokens"
                } else {
                    "score_tokens"
                },
            ),
        ];
        if sequence {
            return self.extract(
                g,
                if arrangement {
                    "long-form"
                } else {
                    "structure"
                },
                "sequence",
                score,
                nodes.len(),
                &context,
                &[("logits", nonempty(&g["outputs"], "logits")?)],
                b,
            );
        }
        let flow = at(nodes, "conv", "parameter/audio.input.weight")?;
        let continuation = role == "audio-continuation";
        let after_score = if continuation {
            nodes
                .iter()
                .position(|v| v["op"] == "slice" && v["inputs"] == json!(["media"]))
                .ok_or("E_MODEL: missing Sound prefix")?
        } else {
            flow
        };
        let conditioned = nodes
            .get(
                after_score
                    .checked_sub(4)
                    .ok_or("E_MODEL: Sound score wiring")?..after_score,
            )
            .ok_or("E_MODEL: Sound score path")?;
        let (native, mask) = (
            nonempty(&conditioned[0], "id")?,
            nonempty(&conditioned[3], "id")?,
        );
        if conditioned[0]["op"] != "concat"
            || conditioned[3]["op"] != "concat"
            || conditioned[0]["attrs"]["axis"] != 1
            || conditioned[3]["attrs"]["axis"] != 3
        {
            return Err("E_MODEL: score is disconnected".into());
        }
        self.extract(
            g,
            "score-context",
            "sound.context",
            score,
            after_score,
            &context,
            &[("context", native), ("mask", mask)],
            b,
        )?;
        let velocity = nonempty(&g["outputs"], "velocity")?;
        let flow_end = producer(nodes, velocity)? + 1;
        let mut field = vec![
            ("state", "state"),
            ("time", "time"),
            ("native", native),
            ("native_mask", mask),
        ];
        if continuation {
            let p = &self.profile["long_form"]["prefixSamples"];
            let cut = nodes
                .get(after_score..flow)
                .filter(|s| s.len() > 2)
                .ok_or("E_MODEL: Sound continuation prefix")?;
            if cut[0]["attrs"]["start"] != json!([0, 0, 0])
                || cut[0]["shape"] != json!([1, self.spec["input_channels"], p])
                || cut[1]["op"] != "pad"
                || key(&cut[1], 0)? != edge(after_score)
                || cut[1]["attrs"]["start"] != json!([0, 0, 0])
            {
                return Err(
                    "E_MODEL: continuation must consume exactly the observed prefix".into(),
                );
            }
            let source = key(
                &nodes[at(nodes, "conv", "parameter/audio.source.weight")?],
                0,
            )?;
            // This encoded prefix is checked against the exact codec branch,
            // not inferred from a training target or supplied detached latent.
            if source != edge(flow - 1) {
                return Err("E_MODEL: unbound continuation latent".into());
            }
            let encoder = self
                .heads
                .get("source-audio-context")
                .ok_or("E_MODEL: Sound codec first")?;
            let original = encoder["nodes"]
                .as_array()
                .ok_or("E_MODEL: Sound codec nodes")?;
            if original.len() != cut.len() - 2 {
                return Err("E_MODEL: continuation codec differs".into());
            }
            for (i, row) in original.iter().enumerate() {
                let mut expected = row.clone();
                expected["id"] = json!(edge(after_score + 2 + i));
                for arg in expected["inputs"]
                    .as_array_mut()
                    .ok_or("E_MODEL: codec operand")?
                {
                    if *arg == "media" {
                        *arg = cut[1]["id"].clone()
                    } else if arg.as_str().is_some_and(|k| k.starts_with("value/")) {
                        *arg = json!(edge(
                            after_score + 2 + producer(original, arg.as_str().unwrap_or(""))?
                        ));
                    }
                }
                if cut[2 + i] != expected {
                    return Err("E_MODEL: continuation source codec changed".into());
                }
            }
            field.push(("source", source));
        } else if flow_end != nodes.len() {
            return Err("E_MODEL: unrelated Sound flow output".into());
        }
        self.extract(
            g,
            if continuation {
                "flow-continuation"
            } else {
                "flow"
            },
            "media.velocity",
            flow,
            flow_end,
            &field,
            &[("velocity", velocity)],
            b,
        )
    }
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<BTreeMap<&'static str, Value>> {
    let source = &arch["source"];
    let profile = &source["soundProfile"];
    let spec = &source["ownedArchitecture"];
    let mut cuts = Cuts {
        profile,
        spec,
        heads: BTreeMap::new(),
    };
    for role in [
        "audio-codec",
        "sound-structure",
        "long-form-sound",
        "audio-flow",
        "audio-continuation",
        "native-conditioning",
    ] {
        cuts.split(role, &arch["programs"][role], b)?;
    }
    let h = cuts.heads;
    let frames = profile["extent"][0]
        .as_u64()
        .ok_or("E_MODEL: Sound resource")?;
    let levels = spec["codec_widths"]
        .as_array()
        .filter(|a| !a.is_empty() && a.len() <= 16)
        .ok_or("E_MODEL: Sound levels")?
        .len();
    let layers = frames.div_ceil(1u64 << levels);
    let channels = &spec["input_channels"];
    let count = profile["context_capacity"]
        .as_u64()
        .filter(|v| (3..=1 << 20).contains(v))
        .ok_or("E_MODEL: Sound context")?;
    let nodes = profile["construction"]["nodes"]
        .as_u64()
        .filter(|v| (1..=1 << 20).contains(v))
        .ok_or("E_MODEL: Sound construction")?;
    let tokens = profile["token_capacity"]
        .as_u64()
        .filter(|v| (3..=1 << 20).contains(v))
        .ok_or("E_MODEL: Sound score tokens")?;
    let width = &spec["context_width"];
    let latent = json!([1, spec["latent_channels"], layers]);
    let context = count + nodes;
    let shape = |head: &str, port: &str| &h[head]["inputs"][port]["shape"];
    if h.len() != 9
        || *shape("context", "tokens") != json!([1, count])
        || *shape("source-audio-context", "media") != json!([1, channels, frames])
        || *shape("decode", "latent") != latent
        || *shape("native-construction", "labels")
            != json!([1, nodes, profile["construction"]["label_tokens"]])
        || *shape("long-form", "tokens") != json!([1, profile["long_form"]["formTokenCapacity"]])
        || *shape("structure", "tokens") != json!([1, tokens])
        || *shape("score-context", "tokens") != json!([1, tokens])
        || ["structure", "long-form", "score-context"].iter().any(|k| {
            *shape(k, "native") != json!([1, context, width])
                || *shape(k, "native_mask") != json!([1, 1, 1, context])
        })
        || ["flow", "flow-continuation"].iter().any(|k| {
            *shape(k, "native") != json!([1, context + tokens, width])
                || *shape(k, "native_mask") != json!([1, 1, 1, context + tokens])
                || *shape(k, "state") != latent
                || *shape(k, "time") != json!([1])
        })
        || *shape("flow-continuation", "source") != latent
    {
        return Err("E_MODEL: acquired Sound heads differ from selected resource profile".into());
    }
    Ok(h)
}

#[cfg(test)]
mod corpus_tests {
    use super::*;
    use std::{io::Read,sync::atomic::AtomicBool};
    #[test]
    fn full_sound_source_recovers_actual_acoustic_heads()->Result<()> {
        // Use the real reproducible signed-source topology, not a toy
        // unrelated graph or a separately invented inference network.
        let mut bytes=Vec::new();flate2::read::GzDecoder::new(include_bytes!("sound_training_seed.json.gz").as_slice()).read_to_end(&mut bytes)?;
        let seed:Value=serde_json::from_slice(&bytes)?;
        let program=&seed["programs"].as_array().unwrap().iter().find(|row|row["operation"]==seed["architecture"]).unwrap()["program"];
        let bindings=program["body"]["bindings"].as_array().unwrap();
        let constant=|name:&str|bindings.iter().find(|row|row["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
        let mut architecture=constant("architecture");architecture["source"]=constant("source");
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:64<<20,output_bytes:64<<20,memory_bytes:512<<20,..Default::default()},&cancel);
        let heads=recover(&architecture,&mut b)?;
        assert_eq!(heads.len(),9);
        assert_eq!(heads["source-audio-context"]["inputs"]["media"]["shape"],json!([1,2,16384]));
        assert_eq!(heads["flow"]["inputs"]["state"]["shape"],json!([1,32,512]));
        assert_eq!(heads["flow-continuation"]["inputs"]["source"]["shape"],json!([1,32,512]));
        assert_eq!(heads["structure"]["parameters"]["parameter/structure.tokens.weight"]["shape"],json!([264,512]));
        assert_eq!(heads["long-form"]["parameters"]["parameter/long_form.tokens.weight"]["shape"],json!([264,768]));
        let total=architecture["parameters"].as_object().unwrap().values().map(|p|{
            p["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()
        }).sum::<u64>();
        assert!(total>=250_000_000);

        let enrolled=&seed["programs"].as_array().unwrap().iter().find(|r|r["kernel"]=="tensor.acquire").unwrap()["program"];
        let mut stages=program["body"]["body"]["fields"]["architectureProposal"]["fields"]["acquisition"]["fields"]["stages"]["value"]["value"].clone();
        for stage in stages.as_array_mut().ok_or("E_TEST: exact signed Sound stages")?{stage["corpus"]=json!("sound");}
        let opt=&enrolled["policy"]["optimizer"];
        let proposal=json!({"architecture":architecture,"acquisition":{"seed":1,"steps":24,"learning_rate":opt["learningRate"],"weight_decay":opt["weightDecay"],
            "gradient_clip":opt["gradientClip"],"checkpoint_every":1,"device":"native","stages":stages,"maximum_sample_bytes":512<<20}});
        let authority=json!({"architectureLimits":enrolled["architectureLimits"],"devices":["native"],"maximumSteps":24,"maximumSampleBytes":512<<20,"maximumStages":6,"maximumScheduleWeight":6,
            "learningRateRange":[opt["learningRate"],opt["learningRate"]],"weightDecayRange":[opt["weightDecay"],opt["weightDecay"]],"gradientClipRange":[opt["gradientClip"],opt["gradientClip"]]});
        let mut grant=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:64<<20,output_bytes:64<<20,memory_bytes:2<<30,..Default::default()},&cancel);
        let admitted=crate::owned_graph::admit(&proposal,enrolled,&authority,&json!({}),&mut grant)?;
        assert_eq!(admitted.recipe["stages"].as_array().unwrap().len(),6);
        assert_eq!(admitted.graphs["audio-continuation"]["inputs"]["media"]["shape"],json!([1,2,16384]));
        Ok(())
    }
    #[test]
    fn actual_deep_musical_specialists_reach_the_production_heads()->Result<()>{
        let mut bytes=Vec::new();
        flate2::read::GzDecoder::new(include_bytes!("sound_training_seed.json.gz").as_slice()).read_to_end(&mut bytes)?;
        let seed:Value=serde_json::from_slice(&bytes)?;
        let program=&seed["programs"].as_array().unwrap().iter().find(|r|r["operation"]==seed["architecture"]).unwrap()["program"];
        let bindings=program["body"]["bindings"].as_array().unwrap();
        let constant=|name:&str|bindings.iter().find(|r|r["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
        let mut a=constant("architecture");a["source"]=constant("source");
        let plans=[
            ("long_form",vec!["long-form-sound"],vec!["long-form"],8_920_832u64),
            ("structure",vec!["sound-structure","audio-flow","audio-continuation","native-conditioning"],vec!["structure","score-context"],8_396_288u64),
        ];
        for (root,roles,expected,count) in plans{
            let key=format!("parameter/{root}.norm.weight");
            let targets=roles.iter().map(|role|{
                let n=a["programs"][*role]["nodes"].as_array().unwrap().iter().find(|n|n["op"]=="rms_norm"&&n["inputs"][1]==key).unwrap();
                json!({"graph":role,"edge":n["id"]})
            }).collect::<Vec<_>>();
            let mut spec=targets[0].clone();
            for (field,v) in [("id",json!("audio-specialist")),("width",json!(1024)),("depth",json!(8)),
                ("attentionHeads",json!(8)),("causal",json!(true)),("deepResidual",json!(true)),
                ("optionalSpecialist",json!(true)),("mirrors",json!(&targets[1..]))]{spec[field]=v;}
            let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:512<<20,..Default::default()},&stop);
            let plan=json!({"schema":"asterion.native-component-expansion-plan/1","components":[spec]});
            let expanded=crate::native_session::initial_acquisition::construct_architecture(&json!({"architecture":a}),&plan,&mut b)?;
            let next=&expanded["architecture"];
            assert_eq!(next["source"]["nativeEvolution"]["newLearnedParameters"],count);
            for (name,row) in a["parameters"].as_object().unwrap(){assert_eq!(&next["parameters"][name],row)}
            let h=recover(next,&mut b)?;assert_eq!(h.len(),9);
            let added=next["source"]["nativeEvolution"]["newParameters"].as_array().unwrap();
            for name in expected{assert!(added.iter().all(|v|h[name]["parameters"].get(v.as_str().unwrap()).is_some()));}
            assert_eq!(next["parameters"]["parameter/evolution.audio-specialist.deep.project.weight"]["initializer"]["value"],0.0);
        }
        Ok(())
    }

    #[test]
    fn orchestral_source_recovers_nine_real_heads_without_changing_codec()->Result<()>{
        fn actual(raw:&[u8])->Result<Value>{
            let mut bytes=Vec::new();flate2::read::GzDecoder::new(raw).read_to_end(&mut bytes)?;
            let seed:Value=serde_json::from_slice(&bytes)?;
            let program=&seed["programs"].as_array().unwrap().iter().find(|row|row["operation"]==seed["architecture"]).unwrap()["program"];
            let bindings=program["body"]["bindings"].as_array().unwrap();
            let constant=|name:&str|bindings.iter().find(|row|row["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
            let mut a=constant("architecture");a["source"]=constant("source");Ok(a)
        }
        let a=actual(include_bytes!("sound_training_seed_orchestral_v7.json.gz"))?;
        let prior=actual(include_bytes!("sound_training_seed_symphonic_v7.json.gz"))?;
        assert_eq!(a["programs"]["audio-codec"],prior["programs"]["audio-codec"]);
        let total=a["parameters"].as_object().unwrap().values().map(|p|p["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()).sum::<u64>();
        assert_eq!(total,9_087_993_602);assert_eq!(a["source"]["specialistCapacityLedger"]["totalElements"],total);
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,memory_bytes:2<<30,..Default::default()},&stop);
        let h=recover(&a,&mut b)?;assert_eq!(h.len(),9);
        assert_eq!(h["structure"]["parameters"]["parameter/structure.tokens.weight"]["shape"],json!([264,3072]));
        assert_eq!(h["long-form"]["parameters"]["parameter/long_form.tokens.weight"]["shape"],json!([264,3072]));
        Ok(())
    }

}
