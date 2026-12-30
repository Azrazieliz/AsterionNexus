//! Recover the inference graph from each signed teaching path. No labels,
//! masks, dummy supervision, sample pages or imported weights become code.
use super::finish::{at, edge, extract, key};
use super::*;
type Heads = BTreeMap<&'static str, Value>;

/// Original camera pages are taught in a view batch. The runtime projects a
/// single view per call. Only strictly batch-independent operators are allowed
/// in this cut. The spatial positional constant is already batch-broadcast.
fn camera(
    heads: &mut Heads,
    g: &Value,
    ns: &[Value],
    is_depth: bool,
    b: &mut Budget<'_>,
) -> Result<()> {
    let (name, stem, entry) = if is_depth {
        ("depth-fields", "depth", "geometry.depth-context")
    } else {
        (
            "reference-fields",
            "reference",
            "geometry.reference-context",
        )
    };
    let begin = at(ns, "conv", &format!("parameter/{stem}_stages.0.0.weight"))?;
    let projection = at(ns, "conv", &format!("parameter/{stem}_projection.weight"))?;
    let end = projection + 5;
    let last = ns.get(end - 1).ok_or("E_MODEL: E03 view positions")?;
    let wire = key(&ns[begin], 0)?;
    if last["op"] != "add"
        || ns[projection + 1]["op"] != "reshape"
        || ns[projection + 2]["op"] != "transpose"
        || ns[projection + 3]["op"] != "constant"
        || begin == 0
        || wire != edge(begin - 1)
        || ns[begin - 1]["op"] != "reshape"
        || ns[begin - 1]["inputs"] != json!([format!("{stem}_images")])
    {
        return Err("E_MODEL: E03 spatial camera graph".into());
    }
    let mut cut = Heads::new();
    extract(
        &mut cut,
        g,
        name,
        entry,
        begin,
        end,
        &[("media", wire)],
        &[("context", &edge(end - 1))],
        b,
    )?;
    let mut graph = cut.remove(name).ok_or("E_MODEL: E03 view cut")?;
    let count = graph["inputs"]["media"]["shape"][0]
        .as_u64()
        .filter(|n| *n > 0)
        .ok_or("E_MODEL: E03 views")?;
    graph["inputs"]["media"]["shape"][0] = json!(1);
    for n in graph["nodes"]
        .as_array_mut()
        .ok_or("E_MODEL: E03 camera nodes")?
    {
        if n["op"] == "constant" && n["shape"][0] == 1 {
            continue;
        }
        if n["shape"][0] != count {
            return Err("E_MODEL: coupled E03 view batch".into());
        }
        match n["op"].as_str() {
            Some("conv" | "group_norm" | "silu" | "add") => {}
            Some("reshape") if n["attrs"]["shape"] == n["shape"] => {
                n["attrs"]["shape"][0] = json!(1);
            }
            Some("transpose") if n["attrs"]["permutation"] == json!([0, 2, 1]) => {}
            _ => return Err("E_MODEL: coupled E03 view operation".into()),
        }
        n["shape"][0] = json!(1);
    }
    if heads
        .insert(name, graph.clone())
        .is_some_and(|prior| prior != graph)
    {
        return Err(
            "E_MODEL: E03 reconstruction and correspondence use different visual features".into(),
        );
    }
    Ok(())
}

pub(super) fn recover(arch: &Value, b: &mut Budget<'_>) -> Result<Heads> {
    let mut h = Heads::new();
    let programs = object(arch, "programs")?;
    if programs.len() != 8 {
        return Err("E_MODEL: E03 complete curriculum".into());
    }
    for (role, g) in programs {
        if g["numerical_policy"] != "ordered-cpu-f64-accumulation-f32-storage/v1" {
            return Err("E_MODEL: E03 numeric policy".into());
        }
        let ns = g["nodes"]
            .as_array()
            .filter(|v| !v.is_empty())
            .ok_or("E_MODEL: E03 nodes")?;
        let outputs = object(g, "outputs")?
            .iter()
            .map(|(k, v)| Ok((k.as_str(), v.as_str().ok_or("E_MODEL: E03 output")?)))
            .collect::<Result<Vec<_>>>()?;
        if role == "surface-codec" {
            let dec = at(
                ns,
                "conv",
                "parameter/surface_texture.codec.decoder.0.weight",
            )?;
            let latent = key(&ns[dec], 0)?;
            extract(
                &mut h,
                g,
                "texture-encode",
                "codec.encode",
                0,
                dec,
                &[("media", "media")],
                &[("latent", latent)],
                b,
            )?;
            extract(
                &mut h,
                g,
                "texture-decode",
                "codec.decode",
                dec,
                ns.len(),
                &[("latent", latent)],
                &[("media", nonempty(&g["outputs"], "reconstruction")?)],
                b,
            )?;
            continue;
        }
        let prefix = ns
            .iter()
            .rposition(|n| n["op"] == "not_equal" && n["inputs"] == json!(["brief_tokens"]))
            .filter(|&i| i > 0)
            .ok_or("E_MODEL: E03 literal brief mask")?;
        extract(
            &mut h,
            g,
            "context",
            "intent",
            0,
            prefix,
            &[("tokens", "brief_tokens")],
            &[("context", &edge(prefix - 1))],
            b,
        )?;
        if role == "surface-flow" {
            let m = at(ns, "linear", "parameter/material_context.weight")?;
            let f = at(ns, "conv", "parameter/surface_texture.input.weight")?;
            if f != m + 4 || ns[m + 1]["op"] != "concat" || ns[m + 3]["op"] != "concat" {
                return Err("E_MODEL: E03 material and mask".into());
            }
            extract(
                &mut h,
                g,
                "texture-material",
                "geometry.material-context",
                m,
                m + 2,
                &[("native", key(&ns[m + 1], 0)?), ("material", "material")],
                &[("context", &edge(m + 1))],
                b,
            )?;
            extract(
                &mut h,
                g,
                "texture-flow",
                "media.velocity",
                f,
                ns.len(),
                &[
                    ("state", "state"),
                    ("time", "time"),
                    ("native", &edge(m + 1)),
                    ("native_mask", &edge(m + 3)),
                ],
                &outputs,
                b,
            )?;
            continue;
        }
        let (name, root) = match role.as_str() {
            "geometry" => ("geometry", "program"),
            "reference-reconstruction" => ("reference-reconstruction", "program"),
            "native-conditioning" => ("rig-construction", "native_structure"),
            "native-surface" | "solid-depth-construction" => ("surface", "native_structure"),
            "reference-correspondence" => ("reference-correspondence", "reference_observation"),
            _ => return Err("E_MODEL: unexpected E03 role".into()),
        };
        let start = at(ns, "embedding", &format!("parameter/{root}.tokens.weight"))?;
        if start < 2 {
            return Err("E_MODEL: E03 native condition".into());
        }
        if role == "native-conditioning" {
            if ns[start - 2]["op"] != "concat" || ns[start - 1]["op"] != "concat" {
                return Err("E_MODEL: E03 native fusion".into());
            }
            extract(
                &mut h,
                g,
                "native-construction",
                "native.construction",
                prefix + 2,
                start - 2,
                &[
                    ("labels", "labels"),
                    ("fields", "fields"),
                    ("adjacency", "adjacency"),
                    ("valid", "valid"),
                ],
                &[
                    ("context", key(&ns[start - 2], 1)?),
                    ("mask", key(&ns[start - 1], 1)?),
                ],
                b,
            )?;
        }
        if role.starts_with("reference-") || role == "solid-depth-construction" ||
            role == "native-surface" && g["inputs"].get("reference_images").is_some() {
            camera(&mut h, g, ns, role == "solid-depth-construction", b)?;
        }
        let context = edge(start - 2);
        let mask = edge(start - 1);
        let mut inputs = vec![
            ("tokens", "tokens"),
            ("native", context.as_str()),
            ("native_mask", mask.as_str()),
        ];
        let entry = if root == "program" {
            inputs.extend([("vertices", "vertices"), ("joints", "joints")]);
            "geometry"
        } else {
            "sequence"
        };
        extract(
            &mut h,
            g,
            name,
            entry,
            start,
            ns.len(),
            &inputs,
            &outputs,
            b,
        )?;
    }
    if h.len() != 13 {
        return Err("E_MODEL: E03 incomplete native heads".into());
    }
    Ok(h)
}

#[cfg(test)]
mod specialist_growth_tests{
    use super::*;
    use std::{io::Read,sync::atomic::AtomicBool};
    #[test]
    fn actual_geometry_and_material_specialists_reach_the_production_heads()->Result<()>{
        let mut bytes=Vec::new();
        flate2::read::GzDecoder::new(include_bytes!("geometry_training_seed.json.gz").as_slice()).read_to_end(&mut bytes)?;
        let seed:Value=serde_json::from_slice(&bytes)?;
        let program=&seed["programs"].as_array().unwrap().iter().find(|row|row["operation"]==seed["architecture"]).unwrap()["program"];
        let bindings=program["body"]["bindings"].as_array().unwrap();
        let constant=|name:&str|bindings.iter().find(|r|r["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
        let mut architecture=constant("architecture");architecture["source"]=constant("source");
        let plans=[
            ("geometry-specialist",vec!["geometry","reference-reconstruction"],"parameter/program.blocks.",".ff.down.weight",false,false,vec!["geometry","reference-reconstruction"]),
            ("surface-specialist",vec!["native-conditioning","native-surface","solid-depth-construction"],"parameter/native_structure.blocks.",".ff.down.weight",false,false,vec!["rig-construction","surface"]),
            ("views-specialist",vec!["reference-correspondence","reference-reconstruction"],"parameter/reference_projection.weight","",true,true,vec!["reference-fields"]),
            ("depth-specialist",vec!["solid-depth-construction"],"parameter/depth_projection.weight","",true,true,vec!["depth-fields"]),
            ("material-specialist",vec!["surface-flow"],"parameter/surface_texture.blocks.",".ff.down.weight",false,false,vec!["texture-flow"]),
            ("texture-specialist",vec!["surface-codec"],"parameter/surface_texture.codec.decoder.1.second.weight","",true,false,vec!["texture-decode"]),
            ("correspondence-specialist",vec!["reference-correspondence"],"parameter/reference_observation.blocks.",".ff.down.weight",false,false,vec!["reference-correspondence"]),
        ];
        let cancel=AtomicBool::new(false);
        for (id,roles,prefix,suffix,spatial,before,heads_expected) in plans{
            let targets=roles.iter().map(|role|{
                let nodes=architecture["programs"][*role]["nodes"].as_array().unwrap();
                let i=nodes.iter().rposition(|n|n["inputs"][1].as_str().is_some_and(|p|p.starts_with(prefix)&&p.ends_with(suffix))).unwrap();
                json!({"graph":role,"edge":nodes[if before{i-1}else{i+1}]["id"]})
            }).collect::<Vec<_>>();
            let mut spec=targets[0].clone();
            for (field,v) in [("id",json!(id)),("width",json!(256)),("depth",json!(3)),("attentionHeads",json!(0)),("causal",json!(false)),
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
        for (tier,limit,expected,bytes) in [
            ("professional",16u64<<20,627367224u64,Some(include_bytes!("geometry_training_seed_professional.json.gz").as_slice())),
            ("large",32u64<<20,3864586808u64,Some(include_bytes!("geometry_training_seed_large.json.gz").as_slice())),
            ("professional-reference-v1",20u64<<20,627367224u64,None),
            ("large-reference-v1",32u64<<20,3864586808u64,None),
            ("studio-reference-v1",48u64<<20,10424962616u64,None),
        ]{
            let raw=if let Some(bytes)=bytes{
                let mut raw=Vec::new();flate2::read::GzDecoder::new(bytes).read_to_end(&mut raw)?;raw
            }else{
                let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:2<<30,..Default::default()},&cancel);
                super::super::super::geometry_seed_bundle::load(tier,limit,&mut b)?
            };
            let seed:Value=serde_json::from_slice(&raw)?;
            assert_eq!(seed["sourceTier"]["id"],tier);
            let program=&seed["programs"].as_array().unwrap().iter().find(|row|row["operation"]==seed["architecture"]).unwrap()["program"];
            let bindings=program["body"]["bindings"].as_array().unwrap();
            let constant=|name:&str|bindings.iter().find(|row|row["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
            let mut architecture=constant("architecture");architecture["source"]=constant("source");
            let count=architecture["parameters"].as_object().unwrap().values().filter(|row|row["trainable"]==true)
                .map(|r|r["shape"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap()).product::<u64>()).sum::<u64>();
            assert_eq!(count,expected);assert_eq!(seed["sourceTier"]["declaredTrainableParameters"],expected);
            let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:2<<30,..Default::default()},&cancel);
            let heads=recover(&architecture,&mut b)?;
            assert_eq!(heads.len(),13);
            let graph=&architecture["programs"]["native-surface"];
            if tier.ends_with("-reference-v1"){
                assert!(graph["inputs"].get("reference_images").is_some()&&graph["inputs"].get("reference_valid").is_some());
                let mut controller=architecture["source"]["geometryProduction"]["program"].clone();
                let mut boundary=json!({"inputs":{}});
                super::super::visual_references::wire(&mut controller,&heads["reference-fields"],graph,&architecture["source"]["geometryProfile"],&mut boundary)?;
                assert!(boundary["inputs"].get("canonicalReferences").is_some());
                super::super::visual_references::wire_correspondence(&mut controller,&heads["reference-fields"],&heads["reference-correspondence"],graph,&architecture["programs"]["reference-correspondence"],&architecture["source"]["geometryProfile"],&mut boundary)?;
                assert!(controller.to_string().contains("geometry-acquired:geometry-production/reference-correspondence"));
                assert!(controller.to_string().contains("geometry.refine-reference-correspondence"));
            }else{
                assert!(graph["inputs"].get("reference_images").is_none());
                assert!(architecture["source"].get("nativeReferenceSurfaceTraining").is_none());
            }
            assert_eq!(seed["sourceTier"]["learnedQualityEstablished"],false);
        }
        Ok(())
    }
    #[test]
    fn rigged_native_surface_v2_derivation_keeps_numerical_book_and_v1_identity()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,read_bytes:128<<20,output_bytes:128<<20,memory_bytes:2<<30,..Default::default()},&cancel);
        let raw=super::super::super::geometry_seed_bundle::load("professional-reference-v1",20<<20,&mut b)?;
        let mut definition:Value=serde_json::from_slice(&raw)?;
        let extract=|v:&Value,name:&str|v["programs"].as_array().unwrap().iter().find(|row|row["operation"]==v["architecture"]).unwrap()["program"]["body"]["bindings"].as_array().unwrap().iter().find(|row|row["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
        let graph=extract(&definition,"architecture");
        let before=definition["sourceTier"].clone();
        super::super::super::geometry_rig_seed::derive(&mut definition,"professional-rig-reference-v2",&mut b)?;
        assert_eq!(extract(&definition,"architecture"),graph);
        assert_eq!(definition["sourceTier"]["declaredTrainableParameters"],before["declaredTrainableParameters"]);
        assert_eq!(definition["sourceTier"]["physicalBytesForFullRetainedAndRollbackBanks"],before["physicalBytesForFullRetainedAndRollbackBanks"]);
        assert_eq!(definition["sourceTier"]["id"],"professional-rig-reference-v2");
        assert_eq!(definition["sourceTier"]["derivedFromSourceTier"],"professional-reference-v1");
        assert_eq!(definition["geometryRolePreparations"]["native-surface"][0]["selection"]["geometryViewStudy"]["role"],"surface-uv");
        let source=extract(&definition,"source");
        assert_eq!(source["nativeRiggedSurfaceTraining"],"actual-original-bind-palette/2");
        let required=source["geometryProduction"]["schema"]["properties"]["joints"]["items"]["required"].as_array().unwrap();
        assert!(!required.contains(&json!("axis"))&&!required.contains(&json!("limits")));
        assert!(required.contains(&json!("rotation"))&&required.contains(&json!("parent")));
        Ok(())
    }

}
