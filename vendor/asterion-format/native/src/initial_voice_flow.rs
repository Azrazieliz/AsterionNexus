//! E06 fit-side rectified flow. A compact, signed original observation owns
//! the phonetic/timing conditions. The target is computed from the exact
//! recorded waveform using the previous *learned* native codec checkpoint.
//! No generated media, caller latents, arbitrary weights or audio export.
use super::super::{check_fields,json,Budget,Result,Value};
use crate::{native_kernels::tensor_for,native_program::value_bytes,owned_graph::Checked,
    owned_inference::{self,Budget as Numeric,Tensor},
    owned_artwork_flow::{VoiceAcquired,voice_encoder,coordinates},
    owned_training::{CheckpointStorage,SampleBatch}};
use std::{collections::BTreeMap,sync::Arc};

pub(in super::super) fn derive(request:&Value,checked:&Checked,saved:&Value,store:&dyn CheckpointStorage,
    samples:&mut SampleBatch,b:&mut Budget<'_>)->Result<()> {
    if request["profile"]!="E06" {return Ok(())}
    for ((stage,ordinal),page) in &mut samples.rows {
        if page["corpus"]!="waveform-flow"||page["fields"].get("media").is_none(){continue}
        // The extra media field can only have been introduced by storage's
        // verified compact-source path. The earlier codec stage must be
        // committed before a detached target is formed.
        if saved["step"].as_u64().unwrap_or(0)==0||saved["cursors"]["stage-7"].as_u64().unwrap_or(0)==0{
            return Err("E_INCOMPLETE: learned Voice codec checkpoint required before flow target derivation".into())
        }
        let row=Arc::get_mut(page).ok_or("E_INVARIANT: aliased Voice training source")?;
        let codec=checked.graphs.get("waveform-codec").ok_or("E_MODEL: actual Voice codec")?;
        let graph=checked.graphs.get("waveform-flow").ok_or("E_MODEL: actual Voice flow")?;
        let shape=&graph["inputs"]["state"]["shape"];
        if graph["inputs"]["source"]["shape"]!=*shape{return Err("E_MODEL: Voice source and flow state differ".into())}
        let dims=owned_inference::integers(shape)?;
        let n=owned_inference::extent(&dims)? as u64;
        let maximum=request["proposal"]["acquisition"]["maximum_sample_bytes"].as_u64().ok_or("E_MODEL: signed Voice sample extent")?;
        if n==0||n>maximum.saturating_sub(16384)/12{return Err("E_LIMIT: actual Voice flow coordinates".into())}
        let held=16384+n*3*(std::mem::size_of::<Value>() as u64+16);
        let scratch=value_bytes(codec,b.limits.memory_bytes,0)?.checked_add(maximum+65536).ok_or("E_LIMIT: Voice encoder workspace")?;
        let numeric=b.limits.memory_bytes.checked_sub(scratch+held).ok_or("E_RESOURCE_EXHAUSTED: Voice codec workspace")?;
        let program=voice_encoder(codec,shape)?;
        let input=tensor_for(&row["fields"]["media"],&program["inputs"]["media"])?;
        let cancel=b.cancellation();let mut budget=Numeric::new(numeric,b.limits.work.saturating_sub(b.work));
        let encoder=VoiceAcquired{saved,store};
        let mut encoded=owned_inference::execute(&program,&BTreeMap::from([("media".to_owned(),input)]),&encoder,&mut budget,cancel)?;
        let target=encoded.remove("latent").ok_or("E_MODEL: detached Voice codec output")?;
        if target.values.len() as u64!=n||target.shape!=dims{return Err("E_MODEL: detached Voice latent shape".into())}
        let seed=json!({"domain":"asterion.initial-owned-vocal-codec-flow/1","request":saved["sourceRevision"],
            "step":saved["step"],"stage":stage,"ordinal":ordinal,"seed":checked.recipe["seed"]});
        let (state,time,velocity)=coordinates(target,&seed,&mut budget,cancel)?;
        // Source-free fit uses no reference segment; the zero conditioning
        // tensor is internal and is never presented as observed audio.
        let source=Tensor::new(dims,vec![0.0;n as usize])?;
        b.record_observed(budget.work,0,false)?;
        b.limits.memory_bytes-=held;
        let fields=row["fields"].as_object_mut().ok_or("E_MODEL: Voice fields")?;
        fields.remove("media");
        for (name,t) in [("state",state),("source",source),("target_velocity",velocity)]{
            fields.insert(name.into(),json!({"shape":t.shape,"dtype":"f32le","values":t.values}));
        }
        fields.insert("time".into(),json!({"shape":[1],"dtype":"f32le","values":[time]}));
        check_fields(row,maximum,b)?;
    }
    Ok(())
}
