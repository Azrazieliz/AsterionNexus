//! E03 surface flow uses the actual acquired E03 UV texture codec and the
//! original embedded atlas, never a caller-authored latent or E01 weights.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,
    owned_artwork_flow::{GeometryAcquired,geometry_encoder,coordinates},owned_inference::{self,Budget as Numeric},
    owned_training::CheckpointStorage,native_kernels::tensor_for};
use serde_json::{json,Value};
use std::collections::BTreeMap;
use std::sync::Arc;
pub(crate) fn enabled(architecture:&Value)->bool{
    architecture["profile"]=="E03"&&architecture["source"]["purpose"]=="owned-geometry-corpus-acquisition"&&
        architecture["source"]["geometryCorpusPreparations"]["texture"].is_object()
}
pub(crate) fn slice_ceiling(architecture:&Value,recipe:&Value,checkpoint:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>)->Result<Option<u64>>{
    if !enabled(architecture){return Ok(None);}
    let stages=recipe["stages"].as_array().ok_or("E_MODEL: actual geometry schedule")?;
    let mut total=0u64;let mut ordered=Vec::new();
    for stage in stages{b.branch()?;total=total.checked_add(stage["weight"].as_u64().filter(|n|*n>0).ok_or("E_MODEL: geometry stage weight")?)
        .ok_or("E_LIMIT: geometry curriculum schedule")?;ordered.push((total,stage));}
    if total==0{return Err("E_MODEL: empty geometry curriculum".into());}
    let start=if checkpoint.is_null(){0}else{checkpoint["step"].as_u64().ok_or("E_INTEGRITY: geometry checkpoint step")?};
    let position=start%total;let (end,stage)=ordered.into_iter().find(|(end,_)|position<*end).ok_or("E_INVARIANT: actual geometry stage")?;
    let maximum=*counts.get(operative::field(stage,"name")?).filter(|n|**n>0).ok_or("E_EVIDENCE: geometry stage population")?;
    Ok(Some((end-position).min(maximum)))
}

fn record(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
pub(crate) fn derive(architecture:&Value,checked:&Checked,checkpoint:&Value,store:&dyn CheckpointStorage,
    rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,b:&mut Budget<'_>)->Result<u64>{
    if !enabled(architecture){return Ok(0);}
    let stages=checked.recipe["stages"].as_array().ok_or("E_MODEL: actual geometry curriculum")?;
    let name=rows.keys().next().ok_or("E_EVIDENCE: actual geometry sample")?.0.clone();
    if rows.keys().any(|(s,_)|s!=&name){return Err("E_INTEGRITY: geometry slice crossed an actual curriculum stage".into());}
    let stage=stages.iter().find(|s|s["name"]==name).ok_or("E_MODEL: actual geometry stage")?;
    if stage["graph"]!="surface-flow"{return Ok(0);}
    let codec=stages.iter().find(|s|s["graph"]=="surface-codec").ok_or("E_MODEL: actual E03 surface codec stage")?;
    let codec_name=operative::field(codec,"name")?;
    if checkpoint.is_null()||checkpoint["cursors"][codec_name].as_u64().unwrap_or(0)==0||checkpoint["step"].as_u64().unwrap_or(0)==0{
        return Err("E_INCOMPLETE: actual committed E03 surface texture codec required for surface-flow".into());
    }
    let graph=checked.graphs.get("surface-flow").ok_or("E_MODEL: actual E03 texture flow graph")?;
    let codec_graph=checked.graphs.get("surface-codec").ok_or("E_MODEL: actual E03 surface codec graph")?;
    let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
    let encoder=geometry_encoder(codec_graph,&graph["inputs"]["state"]["shape"])?;
    let mut held=0u64;
    for ((_,ordinal),shared) in rows.iter_mut(){
        b.check()?;
        let row=Arc::get_mut(shared).ok_or("E_INVARIANT: aliased geometry source sample")?;
        let matches=row["preparation"].as_array().ok_or("E_EVIDENCE: original geometry preparation receipts")?.iter().filter(|r|
            r["fields"]["media"]=="/media"&&r["sourceObservation"]["modality"]=="geometry"&&
            r["sourceObservation"]["spatialObservation"]["schema"]=="asterion.e03-original-embedded-texture/1").collect::<Vec<_>>();
        if matches.len()!=1{return Err("E_EVIDENCE: E03 flow requires the original embedded texture atlas".into());}
        let observation=&matches[0]["sourceObservation"]["spatialObservation"];
        let original=operative::field(observation,"originalSha256")?;let hash=operative::field(observation,"textureSha256")?;
        if matches[0]["sourceObservation"]["sha256"]!=original||row["evidence"].as_array().is_none_or(|r|!r.iter().any(|v|v==original)){
            return Err("E_INTEGRITY: actual embedded texture original binding".into());
        }
        let media=tensor_for(&row["fields"]["media"],&codec_graph["inputs"]["media"])?;
        if media.values.iter().any(|x|!x.is_finite()||!(-1.0..=1.0).contains(x)){return Err("E_EVIDENCE: actual normalized E03 texture atlas".into());}
        let remaining=b.limits.memory_bytes.checked_sub(held).and_then(|n|n.checked_sub((media.values.len()as u64).checked_mul(16)?))
            .ok_or("E_RESOURCE_EXHAUSTED: actual E03 texture latent workspace")?;
        let c=b.cancellation();let mut numeric=Numeric::new(remaining,b.limits.work.saturating_sub(b.work));
        let source=GeometryAcquired{saved:checkpoint,store};
        let outcome=(||{
            let latent=owned_inference::execute(&encoder,&BTreeMap::from([("media".to_owned(),media)]),&source,&mut numeric,c)?
                .remove("latent").ok_or("E_INTEGRITY: actual E03 acquired encoder output")?;
            if latent.shape!=shape{return Err("E_MODEL: acquired E03 texture latent extent".into());}
            let seed=json!({"schema":"asterion.e03-original-surface-flow-coordinate/1","checkpoint":checkpoint["step"],
                "source":checkpoint["sourceRevision"],"stage":name,"ordinal":ordinal,"original":original,"texture":hash,"seed":checked.recipe["seed"]});
            coordinates(latent,&seed,&mut numeric,c)
        })();b.record_observed(numeric.work,0,false)?;
        let(state,t,velocity)=outcome?;
        let fields=row["fields"].as_object_mut().ok_or("E_EVIDENCE: actual geometry texture fields")?;
        fields.remove("media");
        for (k,v) in [("state",record(&shape,state.values)),("time",record(&[1],vec![t])),("target_velocity",record(&shape,velocity.values))]{
            if fields.insert(k.into(),v).is_some(){return Err("E_EVIDENCE: actual E03 texture latent supervision cannot be caller supplied".into());}
        }
        let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
        if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual E03 texture flow sample extent".into());}
        held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: actual geometry flow sample batch")?;
    }Ok(held)
}
