//! E01 and E02 structural binding above the generic graph checker. A raw
//! edit head, a second identity reconstruction, or shuffled camera evidence
//! cannot certify the governed learned visual endpoint.
use super::{json, numbers, positive, text, Budget, Graph, Model, Path, Result, Value};
use std::collections::BTreeMap;

fn texture_curriculum(profile:&Value)->Result<Option<&Value>>{
    let Some(value)=profile.get("artworkTextureCurriculum")else{return Ok(None)};
    let extent=profile["extent"].as_array().filter(|v|v.len()==2).ok_or("E_MODEL: Artwork texture raster")?;
    let min=extent.iter().map(|v|v.as_u64().unwrap_or(0)).min().unwrap_or(0);
    let max=extent.iter().map(|v|v.as_u64().unwrap_or(0)).max().unwrap_or(0);
    if value.as_object().is_none_or(|m|m.len()!=4)||value["scale"].as_u64().is_none_or(|n|n<2||n>min)||
        ["reconstructionWeight","residualWeight"].iter().any(|key|value[*key].as_f64().is_none_or(|v|!v.is_finite()||v<=0.)){
        return Err("E_MODEL: actual Artwork texture scale and supervision weights".into());
    }
    let mut previous=0u64;
    for row in value["gradients"].as_array().ok_or("E_MODEL: Artwork texture gradient curriculum")?{
        let d=row["distance"].as_u64().filter(|v|*v>previous&&*v<max).ok_or("E_MODEL: Artwork texture distance")?;
        if row.as_object().is_none_or(|v|v.len()!=2)||row["weight"].as_f64().is_none_or(|v|!v.is_finite()||v<=0.){
            return Err("E_MODEL: Artwork texture gradient weight".into());
        }
        previous=d;
    }
    Ok(Some(value))
}

#[cfg(test)]
fn observed(stage:&Value,name:&str)->Result<()>{ observed_with_curriculum(stage,name,&Value::Null) }
fn observed_with_curriculum(stage: &Value, name: &str, profile:&Value) -> Result<()> {
    if text(stage, "graph")? != name {
        return Err("E_MODEL: changed visual role binding".into());
    }
    for (input, field) in stage["inputs"]
        .as_object()
        .ok_or("E_MODEL: visual input map")?
    {
        if field.as_str().and_then(|v| v.strip_prefix('/')) != Some(input.as_str()) {
            return Err("E_EVIDENCE: rebound visual observation".into());
        }
    }
    let expected: &[(&str, &str, &str, Option<&str>)] = match name {
        "codec" => &[
            ("l1", "reconstruction", "/media", None),
            ("l1", "row_delta", "/row_delta", None),
            ("l1", "column_delta", "/column_delta", None),
        ],
        "image-flow" | "realistic-image-flow" => &[("mse", "velocity", "/target_velocity", None)],
        "native-conditioning" => &[
            ("mse", "velocity", "/target_velocity", None),
            ("l1", "protected_endpoint", "/media", Some("/protected")),
        ],
        "edit-localization" => &[(
            "binary_cross_entropy",
            "logits",
            "/editable",
            Some("/editable_valid"),
        )],
        _ => &[("cross_entropy", "logits", "/targets", None)],
    };
    let losses = stage["objectives"]
        .as_array()
        .ok_or("E_MODEL: missing visual objectives")?;
    let gradient=if name=="codec"{profile.get("artworkGradientCurriculum")}else{None};
    let mut additional=0usize;
    if let Some(selected)=gradient{
        let rows=selected.as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual Artwork spatial curriculum")?;
        let extent=profile["extent"].as_array().filter(|v|v.len()==2).ok_or("E_MODEL: Artwork gradient raster")?;
        let maximum=extent.iter().map(|v|v.as_u64().unwrap_or(0)).max().unwrap_or(0);
        let mut previous=0u64;
        for row in rows{
            let distance=row["distance"].as_u64().filter(|d|*d>previous&&*d<maximum).ok_or("E_MODEL: Artwork gradient distance")?;
            let weight=row["weight"].as_f64().filter(|x|x.is_finite()&&*x>0.).ok_or("E_MODEL: Artwork gradient weight")?;
            if row.as_object().is_none_or(|m|m.len()!=2)||losses.iter().filter(|o|o["kind"]=="spatial_gradient"&&o["output"]=="reconstruction"&&
                o["target"]=="/media"&&o["validity"].is_null()&&o["distance"].as_u64()==Some(distance)&&o["weight"].as_f64()==Some(weight)).count()!=1{
                return Err("E_EVIDENCE: spatial gradient not bound to the exact observed artwork reconstruction".into());
            }
            previous=distance;
        }
        additional=rows.len();
    }
    if name=="codec"{if let Some(texture)=texture_curriculum(profile)?{
        for(output,target,weight)in [("texture_reconstruction","/media","reconstructionWeight"),("texture_residual","/texture_residual","residualWeight")]{
            let expected_weight=texture[weight].as_f64();
            if losses.iter().filter(|o|o["kind"]=="l1"&&o["output"]==output&&o["target"]==target&&
                o["validity"]=="/texture_valid"&&o["weight"].as_f64()==expected_weight).count()!=1{
                return Err("E_EVIDENCE: detached actual Artwork texture supervision".into());
            }
            additional+=1;
        }
        for row in texture["gradients"].as_array().ok_or("E_MODEL: Artwork texture gradients")?{
            if losses.iter().filter(|o|o["kind"]=="spatial_gradient"&&o["output"]=="texture_reconstruction"&&o["target"]=="/media"&&
                o["validity"]=="/texture_valid"&&o["distance"]==row["distance"]&&o["weight"].as_f64()==row["weight"].as_f64()).count()!=1{
                return Err("E_EVIDENCE: unbound Artwork texture gradient".into());
            }
            additional+=1;
        }
    }}
    if losses.len() != expected.len()+additional
        || !expected.iter().all(|&(kind, out, target, valid)| {
            losses.iter().any(|o| {
                o["kind"] == kind
                    && o["output"] == out
                    && o["target"] == target
                    && o["validity"].as_str() == valid
                    && (valid.is_some() || o["validity"].is_null())
            })
        })
    {
        return Err("E_EVIDENCE: incomplete or aliased visual supervision".into());
    }
    Ok(())
}

fn decoded_neighbours(g: &Value, shape: &[u64], b: &mut Budget<'_>) -> Result<()> {
    let rows = g["nodes"].as_array().ok_or("E_MODEL: visual codec edges")?;
    let outputs = &g["outputs"];
    let mut node = |id: &Value| -> Result<&Value> {
        b.charge(rows.len() as u64 + 1, 0)?;
        rows.iter()
            .find(|r| r["id"] == *id)
            .ok_or_else(|| "E_MODEL: visual neighbour is not computed".into())
    };
    for (axis, name) in [(2, "row_delta"), (3, "column_delta")] {
        let sub = node(&outputs[name])?;
        if sub["op"] != "sub" || sub["inputs"].as_array().is_none_or(|s| s.len() != 2) {
            return Err("E_MODEL: missing visual subtraction".into());
        }
        let mut size = shape.to_vec();
        size[axis] = size[axis]
            .checked_sub(1)
            .ok_or("E_MODEL: empty visual extent")?;
        for (port, offset) in [(0, 1), (1, 0)] {
            let crop = node(&sub["inputs"][port])?;
            let mut start = [0; 4];
            start[axis] = offset;
            if crop["op"] != "slice"
                || crop["inputs"][0] != outputs["reconstruction"]
                || crop["attrs"]["shape"] != json!(size)
                || crop["attrs"]["start"] != json!(start)
            {
                return Err("E_MODEL: gradient not derived from the exact decoded image".into());
            }
        }
    }
    Ok(())
}

/// Reconstruct the actually visited paired-codec branch. It must use the
/// complete same encoder/decoder, changing only the authenticated low source
/// edge. A tiny unrelated sharpening graph or detached label cannot certify
/// acquired texture competence.
fn texture_correspondence(g:&Value,b:&mut Budget<'_>)->Result<()>{
    let rows=g["nodes"].as_array().ok_or("E_MODEL: Artwork texture graph")?;
    let finish=rows.iter().position(|v|v["id"]==g["outputs"]["reconstruction"]).ok_or("E_MODEL: Artwork original decoder")?;
    let texture_end=rows.iter().position(|v|v["id"]==g["outputs"]["texture_reconstruction"]).ok_or("E_MODEL: Artwork texture reconstruction")?;
    let length=finish+1;let start=(texture_end+1).checked_sub(length).filter(|n|*n>finish).ok_or("E_MODEL: detached Artwork texture branch")?;
    let base=&rows[..length];let detail=&rows[start..=texture_end];
    let mut mapped=BTreeMap::new();mapped.insert("media","texture_source");
    if (length as u64).checked_mul(256).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: Artwork texture graph correspondence".into());}
    for(a,z)in base.iter().zip(detail){
        let edges=a["inputs"].as_array().ok_or("E_MODEL: Artwork texture input edges")?;
        b.charge(edges.len()as u64+1,0)?;
        if a["op"]!=z["op"]||a["attrs"]!=z["attrs"]||a["shape"]!=z["shape"]||
            z["inputs"].as_array().is_none_or(|v|v.len()!=edges.len()){return Err("E_MODEL: Artwork texture operator differs from shared codec".into());}
        for(i,v)in edges.iter().enumerate(){
            let edge=v.as_str().ok_or("E_MODEL: Artwork texture edge")?;
            if z["inputs"][i]!=mapped.get(edge).copied().unwrap_or(edge){return Err("E_MODEL: Artwork texture samples do not reach shared codec".into());}
        }
        mapped.insert(text(a,"id")?,text(z,"id")?);
    }
    let residual=rows.get(texture_end+1).filter(|row|row["id"]==g["outputs"]["texture_residual"]).ok_or("E_MODEL: Artwork residual output")?;
    if g["outputs"].get("packed_texture_reconstruction").is_none()&&texture_end+2!=rows.len(){return Err("E_MODEL: detached trailing Artwork codec branch".into());}
    if residual["op"]!="sub"||residual["inputs"]!=json!([g["outputs"]["texture_reconstruction"],"texture_source"])||
        residual["shape"]!=g["inputs"]["texture_source"]["shape"]{
        return Err("E_MODEL: Artwork texture residual must compare actual reconstruction and its low source".into());
    }
    Ok(())
}

/// The corpus codec has observed validity on original supervision, unlike
/// the historical private full-frame fixture. Its optional texture branch
/// must nevertheless be exactly the same acquired shared encoder/decoder.
pub(crate) fn verify_artwork_corpus_texture(profile:&Value,graph:&Value,stage:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(texture)=texture_curriculum(profile)?else{
        if profile.get("artworkDetailPacking").is_some(){return Err("E_MODEL: packed Artwork detail needs its exact same-original texture curriculum".into());}
        return Ok(())
    };
    texture_correspondence(graph,b)?;
    let losses=stage["objectives"].as_array().ok_or("E_MODEL: actual Artwork texture objectives")?;
    for (out,target,weight) in [("texture_reconstruction","/media","reconstructionWeight"),("texture_residual","/texture_residual","residualWeight")]{
        if losses.iter().filter(|o|o["kind"]=="l1"&&o["output"]==out&&o["target"]==target&&
            o["validity"]=="/texture_valid"&&o["weight"].as_f64()==texture[weight].as_f64()).count()!=1{
            return Err("E_MODEL: actual acquired shared Artwork texture objectives".into());
        }
    }
    for row in texture["gradients"].as_array().ok_or("E_MODEL: actual texture distances")?{
        if losses.iter().filter(|o|o["kind"]=="spatial_gradient"&&o["output"]=="texture_reconstruction"&&o["target"]=="/media"&&
            o["validity"]=="/texture_valid"&&o["distance"]==row["distance"]&&o["weight"].as_f64()==row["weight"].as_f64()).count()!=1{
            return Err("E_MODEL: actual acquired shared Artwork texture gradient".into());
        }
    }
    if let Some(packing)=profile.get("artworkDetailPacking"){
        let extent=profile["extent"].as_array().filter(|v|v.len()==2).ok_or("E_MODEL: packed Artwork native extent")?;
        let min=extent.iter().map(|x|x.as_u64().unwrap_or(0)).min().unwrap_or(0);
        if packing["schema"]!="asterion.artwork-packed-detail/1"||packing.as_object().is_none_or(|m|!(4..=7).contains(&m.len())||m.keys().any(|k|!matches!(k.as_str(),"schema"|"levels"|"reconstructionWeight"|"residualWeight"|"structureWeight"|"deepSpecialists"|"interiorWeight"))){
            return Err("E_MODEL: explicitly selected packed Artwork detail profile".into());
        }
        let mut previous=min.checked_add(1).ok_or("E_LIMIT: packed Artwork levels")?;
        for level in packing["levels"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: packed Artwork detail level roster")?{
            let factor=level["factor"].as_u64().filter(|v|*v>=2&&*v<previous).ok_or("E_MODEL: progressively finer packed Artwork level")?;
            if level.as_object().is_none_or(|v|v.len()!=3)||level["width"].as_u64().is_none_or(|v|v==0)||level["depth"].as_u64().is_none_or(|v|v==0){return Err("E_MODEL: actual packed Artwork learned capacity".into());}
            previous=factor;b.branch()?;
        }
        let rows=graph["nodes"].as_array().ok_or("E_MODEL: packed Artwork detail graph")?;
        let end=rows.iter().position(|v|v["id"]==graph["outputs"]["packed_texture_residual"]).ok_or("E_MODEL: actual packed Artwork residual")?;
        let ending=&rows[end];
        if ending["op"]!="sub"||ending["inputs"]!=json!([graph["outputs"]["packed_texture_reconstruction"],"texture_source"])||ending["shape"]!=graph["inputs"]["texture_source"]["shape"]{
            return Err("E_MODEL: packed Artwork residual must compare learned reconstruction and the exact degraded original".into());
        }
        for(out,target,weight)in [("packed_texture_reconstruction","/media","reconstructionWeight"),("packed_texture_residual","/texture_residual","residualWeight")]{
            let expected=packing[weight].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_MODEL: actual packed Artwork objective weight")?;
            if losses.iter().filter(|o|o["kind"]=="l1"&&o["output"]==out&&o["target"]==target&&o["validity"]=="/texture_valid"&&o["weight"].as_f64()==Some(expected)).count()!=1{
                return Err("E_EVIDENCE: packed Artwork output requires its actual same-original residual and visible support".into());
            }
        }
        crate::owned_artwork_corpus::packed_growth::verify(packing,graph,b)?;
        crate::owned_artwork_corpus::structure::verify_suffix(profile,graph,end+1,b)?;
        if let Some(weight)=packing.get("structureWeight"){
            let levels=packing["levels"].as_array().ok_or("E_MODEL: actual Artwork structure scales")?;
            for level in levels{
                let port=crate::owned_artwork_corpus::structure::port(level["factor"].as_u64().ok_or("E_MODEL: Artwork structure scale")? as usize);
                if losses.iter().filter(|o|o["kind"]=="l1"&&o["output"]==port&&o["target"]==format!("/{port}")&&
                    o["validity"]==format!("/{port}_valid")&&o["weight"].as_f64()==weight.as_f64()).count()!=1{
                    return Err("E_EVIDENCE: exact observed Artwork orientation structure supervision".into());
                }
            }
        }
        if let Some(weight)=packing.get("interiorWeight"){
            let f=crate::owned_artwork_corpus::interior::factor(packing)?.ok_or("E_MODEL: actual packed interior source scale")?;
            let port=crate::owned_artwork_corpus::interior::port(f);
            if losses.iter().filter(|o|o["kind"]=="l1"&&o["output"]==port&&o["target"]==format!("/{port}")&&
                o["validity"]==format!("/{port}_valid")&&o["weight"].as_f64()==weight.as_f64()).count()!=1{
                return Err("E_EVIDENCE: exact observed whole-cell Artwork interior supervision".into());
            }
        }
    }else if graph["outputs"].get("packed_texture_reconstruction").is_some()||graph["outputs"].get("packed_texture_residual").is_some(){
        return Err("E_MODEL: undeclared packed Artwork detail learning branch".into());
    }
    Ok(())
}

// The owned lowering emits the same contiguous decoder twice. Compare the
// complete subprogram after alpha-renaming, not merely a final slot name.
fn decoder<'a>(g: &'a Value, slot: &str, port: &str) -> Result<(&'a [Value], &'a [Value])> {
    let rows = g["nodes"]
        .as_array()
        .ok_or("E_MODEL: visual decoder rows")?;
    let index = rows
        .iter()
        .position(|v| v["op"] == "conv" && v["inputs"][1] == slot)
        .ok_or("E_MODEL: absent visual decoder")?;
    if rows
        .last()
        .is_none_or(|row| row["id"] != g["outputs"][port])
    {
        return Err("E_MODEL: detached decoder result".into());
    }
    Ok(rows.split_at(index))
}

fn protected(codec: &Value, typed: &Value, slot: &str, b: &mut Budget<'_>) -> Result<()> {
    let rows = codec["nodes"]
        .as_array()
        .ok_or("E_MODEL: visual reconstruction rows")?;
    let n = typed["nodes"]
        .as_array()
        .ok_or("E_MODEL: typed visual decoder")?
        .len();
    b.charge((rows.len() + n) as u64 * 8 + 1, 0)?;
    let k = rows
        .iter()
        .position(|r| r["id"] == codec["outputs"]["reconstruction"])
        .ok_or("E_MODEL: absent reconstruction")?;
    let j = rows
        .iter()
        .take(k + 1)
        .position(|r| r["op"] == "conv" && r["inputs"][1] == slot)
        .ok_or("E_MODEL: missing shared decoder")?;
    let base = &rows[j..=k];
    let (leading, actual) = decoder(typed, slot, "protected_endpoint")?;
    if actual.len() != base.len() || leading.len() < 5 {
        return Err("E_MODEL: incomplete learned endpoint".into());
    }
    let [one, sub, reshape, mul, add] = &leading[leading.len() - 5..] else {
        return Err("E_MODEL: invalid endpoint arithmetic".into());
    };
    if one["op"] != "constant"
        || one["attrs"]["values"] != json!([1])
        || sub["op"] != "sub"
        || sub["inputs"][0] != one["id"]
        || sub["inputs"][1] != "time"
        || reshape["op"] != "reshape"
        || reshape["inputs"][0] != sub["id"]
        || reshape["shape"] != json!([1, 1, 1, 1])
        || mul["op"] != "mul"
        || mul["inputs"][0] != reshape["id"]
        || mul["inputs"][1] != typed["outputs"]["velocity"]
        || add["op"] != "add"
        || add["inputs"][0] != "state"
        || add["inputs"][1] != mul["id"]
        || actual[0]["inputs"][0] != add["id"]
    {
        return Err("E_MODEL: expected decode(state + (1-time) * predicted_velocity)".into());
    }
    if (actual.len() as u64).saturating_mul(256) > b.limits.memory_bytes {
        return Err("E_LIMIT: visual decoder correspondence".into());
    }
    let mut mapped = BTreeMap::new();
    for (i, (a, z)) in base.iter().zip(actual).enumerate() {
        let edges = a["inputs"]
            .as_array()
            .ok_or("E_MODEL: visual decoder inputs")?;
        b.charge(edges.len() as u64 + 1, 0)?;
        if a["op"] != z["op"]
            || a["attrs"] != z["attrs"]
            || a["shape"] != z["shape"]
            || z["inputs"]
                .as_array()
                .is_none_or(|v| v.len() != edges.len())
        {
            return Err("E_MODEL: visual decoder operators changed".into());
        }
        for (e, v) in edges.iter().enumerate() {
            if i == 0 && e == 0 {
                continue;
            }
            let edge = v.as_str().ok_or("E_MODEL: visual decoder edge")?;
            if z["inputs"][e] != mapped.get(edge).copied().unwrap_or(edge) {
                return Err("E_MODEL: protected image not decoded with the shared slots".into());
            }
        }
        mapped.insert(text(a, "id")?, text(z, "id")?);
    }
    Ok(())
}

// A projected selection must be able to encode even one nonempty brief
// between BOS and EOS, and predict a structured token followed by EOS.
// Do this before registry selection, not only while creating a candidate.
fn production_windows(profile: &str, selected: &Value) -> Result<()> {
    if selected.get("originalProjection").is_some()
        && (positive(selected, "context_capacity")? < 3
            || positive(selected, "token_capacity")? < 2
            || (profile == "E02" && positive(&selected["inverse"], "tokenCapacity")? < 2))
    {
        return Err("E_MODEL: no room for a visual brief or complete proposal".into());
    }
    Ok(())
}

pub(super) fn profile(arch: &Value, m: &Model<'_>, b: &mut Budget<'_>) -> Result<()> {
    let selected = &arch["source"]["imageProfile"];
    production_windows(m.profile, selected)?;
    let realistic_corpus=m.profile=="E02"&&selected["corpusFlowProjection"]["schema"]=="asterion.e02-native-corpus-codec-flow/1";
    if let Some(limits)=selected.get("architectureLimits"){
        if m.profile!="E01"&&!realistic_corpus{return Err("E_MODEL: signed Artwork resource selection differs from the native graph grant".into());}
        crate::owned_artwork_corpus::packed_growth::verify_resource_selection(arch,limits,b)?;
    }
    if m.profile!="E01"&&!realistic_corpus&&(selected.get("artworkGradientCurriculum").is_some()||selected.get("artworkTextureCurriculum").is_some()){
        return Err("E_SCOPE: Artwork spatial and texture curricula belong to E01".into());
    }
    let texture=texture_curriculum(selected)?;
    let [h, w]: [u64; 2] = numbers(&selected["extent"])?
        .try_into()
        .map_err(|_| "E_MODEL: NCHW grid")?;
    let c = m.n("input_channels");
    if h < 2
        || w < 2
        || !matches!(c, 3 | 4)
        || selected["adjacentDifferences"] != "asterion.nchw-adjacent-differences/1"
        || positive(selected, "steps")? > positive(selected, "maximum_steps")?
    {
        return Err("E_MODEL: invalid visual grid or step count".into());
    }
    let factor = 1u64
        .checked_shl(numbers(&m.spec["codec_widths"])?.len().try_into()?)
        .ok_or("E_LIMIT: codec depth")?;
    let state = json!([
        1,
        m.n("latent_channels"),
        h.div_ceil(factor),
        w.div_ceil(factor)
    ]);
    let raster = json!([1, c, h, w]);
    let context = positive(selected, "context_capacity")?;
    let tokens = positive(selected, "token_capacity")?;
    let nodes = positive(&selected["construction"], "nodes")?;
    let labels = positive(&selected["construction"], "label_tokens")?;
    let programs = &arch["programs"];
    for name in super::required(m.profile)? {
        let inputs = &programs[*name]["inputs"];
        let (count, ok) = match *name {
            "codec" => (if texture.is_some(){2}else{1}, inputs["media"]["shape"] == raster&&
                (texture.is_none()||inputs["texture_source"]["shape"]==raster)),
            "image-flow" | "realistic-image-flow" => (
                3,
                inputs["state"]["shape"] == state && inputs["time"]["shape"] == json!([1]),
            ),
            "native-conditioning" => (
                8,
                inputs["state"]["shape"] == state
                    && inputs["time"]["shape"] == json!([1])
                    && inputs["source"]["shape"] == raster
                    && inputs["labels"]["shape"] == json!([1, nodes, labels]),
            ),
            "edit-localization" => (2, inputs["image"]["shape"] == raster),
            "analytic-drawing" => (2, inputs["tokens"]["shape"] == json!([1, tokens])),
            "radiometric-construction" => (
                3,
                inputs["tokens"]["shape"] == json!([1, tokens])
                    && inputs["media"]["shape"] == raster,
            ),
            "radiometric-inverse" => {
                let views = positive(&selected["inverse"], "maximumViews")?;
                let capacity = positive(&selected["inverse"], "tokenCapacity")?;
                (
                    4,
                    inputs["reference_images"]["shape"] == json!([1, views, c, h, w])
                        && inputs["reference_valid"]["shape"] == json!([1, views])
                        && inputs["tokens"]["shape"] == json!([1, capacity]),
                )
            }
            _ => return Err("E_MODEL: unknown visual role".into()),
        };
        if !ok
            || inputs.as_object().is_none_or(|v| v.len() != count)
            || (*name != "codec" && inputs["brief_tokens"]["shape"] != json!([1, context]))
        {
            return Err("E_MODEL: noncanonical visual inputs or substituted extent".into());
        }
    }
    protected(
        &programs["codec"],
        &programs["native-conditioning"],
        m.names
            .get("codec.decoder.0.weight")
            .ok_or("E_MODEL: missing visual decoder slot")?,
        b,
    )
}

impl Graph<'_, '_> {
    pub(super) fn image(&self, name: &str, p: &Path<'_>, b: &mut Budget<'_>) -> Result<()> {
        let m = self.model;
        observed_with_curriculum(self.stage,name,if m.profile=="E01"{m.image_profile}else{&Value::Null})?;
        if name == "codec" {
            decoded_neighbours(self.program, &p.shape, b)?;
            if m.profile=="E01"&&texture_curriculum(m.image_profile)?.is_some(){texture_correspondence(self.program,b)?;}
            return Ok(());
        }
        p.need("brief_tokens")?;
        p.intent(m, b)?;
        match name {
            "image-flow" | "realistic-image-flow" | "native-conditioning" => {
                for i in 0..m.n("depth") {
                    b.charge(6, 0)?;
                    for key in ["local", "global_attention", "native"] {
                        p.slot(m, &format!("blocks.{i}.{key}.v.weight"))?;
                    }
                }
                if name == "native-conditioning" {
                    p.need("source")?;
                    p.slot(m, "source.weight")?;
                    p.slot(m, "codec.encoder.0.weight")?;
                    p.construction(m, self.program)?;
                    let endpoint = self.path("protected_endpoint", b)?;
                    endpoint.need(text(&self.program["outputs"], "velocity")?)?;
                    if endpoint.shape != numbers(&self.program["inputs"]["source"]["shape"])? {
                        return Err("E_MODEL: protected endpoint and source not aligned".into());
                    }
                }
            }
            "analytic-drawing" => p.need("tokens")?,
            "radiometric-construction" | "radiometric-inverse" => {
                p.need("tokens")?;
                if name == "radiometric-inverse" {
                    p.need("reference_images")?;
                    p.need("reference_valid")?;
                } else {
                    p.need("media")?;
                }
                p.slot(m, "codec.encoder.0.weight")?;
                p.tensor(
                    m,
                    "radiance_source_context.weight",
                    &[m.n("context_width"), m.n("latent_channels")],
                )?;
            }
            "edit-localization" => {
                let s = numbers(&self.program["inputs"]["image"]["shape"])?;
                if s.len() != 4 || p.shape != [s[0], 1, s[2], s[3]] {
                    return Err("E_MODEL: visual localization does not cover original grid".into());
                }
            }
            _ => return Err("E_MODEL: unknown visual objective".into()),
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn artwork_spatial_curriculum_binds_exact_oriented_reconstruction()->Result<()>{
        let profile=json!({"extent":[384,384],"artworkGradientCurriculum":[{"distance":2,"weight":0.25},{"distance":8,"weight":0.15}]});
        let mut stage=json!({"graph":"codec","inputs":{"media":"/media"},"objectives":[
            {"kind":"l1","output":"reconstruction","target":"/media"},{"kind":"l1","output":"row_delta","target":"/row_delta"},
            {"kind":"l1","output":"column_delta","target":"/column_delta"},
            {"kind":"spatial_gradient","output":"reconstruction","target":"/media","distance":2,"weight":0.25},
            {"kind":"spatial_gradient","output":"reconstruction","target":"/media","distance":8,"weight":0.15}]});
        observed_with_curriculum(&stage,"codec",&profile)?;
        stage["objectives"][4]["target"]=json!("/row_delta");assert!(observed_with_curriculum(&stage,"codec",&profile).is_err());
        Ok(())
    }
    #[test]
    fn projected_windows_fit_a_brief_and_complete_answer() -> Result<()> {
        let minimum = json!({"originalProjection":"asterion.initial-image-originals/1",
            "context_capacity":3,"token_capacity":2,"inverse":{"tokenCapacity":2}});
        for role in ["E01", "E02"] {
            production_windows(role, &minimum)?;
            for (field, n) in [
                ("context_capacity", 1),
                ("context_capacity", 2),
                ("token_capacity", 1),
            ] {
                let mut short = minimum.clone();
                short[field] = json!(n);
                assert!(production_windows(role, &short).is_err());
                short.as_object_mut().unwrap().remove("originalProjection");
                production_windows(role, &short)?;
            }
        }
        let mut inverse = minimum;
        inverse["inverse"]["tokenCapacity"] = json!(1);
        assert!(production_windows("E02", &inverse).is_err());
        Ok(())
    }

    #[test]
    fn protected_loss_requires_a_separate_paired_target() -> Result<()> {
        let mut stage = json!({"graph":"native-conditioning","inputs":{"source":"/source","state":"/state"},
             "objectives":[{"kind":"mse","output":"velocity","target":"/target_velocity"},
             {"kind":"l1","output":"protected_endpoint","target":"/media","validity":"/protected"}]});
        observed(&stage, "native-conditioning")?;
        stage["inputs"]["source"] = json!("/media");
        assert!(observed(&stage, "native-conditioning").is_err());
        stage["inputs"]["source"] = json!("/source");
        stage["objectives"][1]["validity"] = json!("/media");
        assert!(observed(&stage, "native-conditioning").is_err());
        stage["objectives"].as_array_mut().unwrap().pop();
        assert!(observed(&stage, "native-conditioning").is_err());
        Ok(())
    }

    #[test]
    fn reject_detached_velocity_and_swapped_decoder_despite_identical_shapes() -> Result<()> {
        let flag = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &flag);
        let codec = json!({"outputs":{"reconstruction":"r"},"nodes":[
            {"id":"d","op":"conv","inputs":["latent","codec/0"]},
            {"id":"r","op":"slice","inputs":["d"]}]});
        let typed = json!({"outputs":{"velocity":"velocity","protected_endpoint":"r2"},"nodes":[
            {"id":"one","op":"constant","attrs":{"values":[1]}},
            {"id":"dt","op":"sub","inputs":["one","time"]},
            {"id":"t","op":"reshape","inputs":["dt"],"shape":[1,1,1,1]},
            {"id":"dv","op":"mul","inputs":["t","velocity"]},
            {"id":"z","op":"add","inputs":["state","dv"]},
            {"id":"d2","op":"conv","inputs":["z","codec/0"]},
            {"id":"r2","op":"slice","inputs":["d2"]}]});
        protected(&codec, &typed, "codec/0", &mut b)?;
        for (row, edge, bad) in [
            (1, 1, "state"),
            (3, 1, "source"),
            (4, 0, "source"),
            (5, 0, "encoded"),
            (6, 0, "source"),
        ] {
            let mut altered = typed.clone();
            altered["nodes"][row]["inputs"][edge] = json!(bad);
            assert!(protected(&codec, &altered, "codec/0", &mut b).is_err());
        }
        let mut alternate = typed.clone();
        alternate["nodes"][6]["op"] = json!("reshape");
        assert!(protected(&codec, &alternate, "codec/0", &mut b).is_err());
        Ok(())
    }
}
