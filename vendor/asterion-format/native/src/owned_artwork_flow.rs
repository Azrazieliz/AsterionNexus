//! Detached, actual acquired image codec coordinates shared by private first
//! acquisition and the full signed E01 corpus. No caller-supplied latents.
use crate::{Result,owned_inference::{self,Budget as Numeric,ParameterSource,Tensor},owned_training::{self,CheckpointStorage}};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

pub(crate) struct Acquired<'a> {
    pub(crate) saved: &'a Value,
    pub(crate) store: &'a dyn CheckpointStorage,
}

impl ParameterSource for Acquired<'_> {
    fn inference_storage(&self)->Option<&dyn CheckpointStorage>{Some(self.store)}
    fn load(
        &self,
        name: &str,
        descriptor: &Value,
        b: &mut Numeric,
        c: &AtomicBool,
    ) -> Result<Tensor> {
        let tensor=self.descriptor(name,descriptor)?;
        self.store.load_f32(tensor, b, c)
    }
    fn visit_f32(&self,name:&str,descriptor:&Value,consume:&mut dyn FnMut(&[f32],&mut Numeric,&AtomicBool)->Result<()>,b:&mut Numeric,c:&AtomicBool)->Result<()>{
        let record=self.descriptor(name,descriptor)?;
        let n=owned_inference::extent(&owned_inference::integers(&record["shape"])?)?;
        for start in (0..n).step_by(16384){
            let count=(n-start).min(16384);let held=count as u64*4;
            b.reserve(held)?;
            let result=(||{let values=self.store.read_f32_range(record,start,count,b,c)?;
                if values.len()!=count{return Err("E_INTEGRITY: exact acquired encoder range".into());}
                consume(&values,b,c)
            })();
            b.release(held);result?;
        }
        Ok(())
    }
}
impl<'a> Acquired<'a>{
    fn descriptor(&self,name:&str,descriptor:&Value)->Result<&Value>{
        let row = &self.saved["parameters"][name];
        let tensor = &row["tensor"];
        if !name.starts_with("parameter/codec.encoder.")
            || descriptor["acquisitionKey"] != name
            || descriptor["dtype"] != "f32le"
            || tensor["dtype"] != "f32le"
            || tensor["shape"] != descriptor["shape"]
            || row["step"]
                .as_u64()
                .is_none_or(|n| n == 0 || n > self.saved["step"].as_u64().unwrap_or(0))
            || tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty)
        {
            return Err("E_INTEGRITY: no acquired visual encoder slot at this signed step".into());
        }
        Ok(tensor)
    }

}

/// Independent E03 surface texture codec has its own acquired parameter
/// namespace; it must not read the E01/E02 image encoder's parameter slots.
pub(crate) struct GeometryAcquired<'a>{pub(crate) saved:&'a Value,pub(crate) store:&'a dyn CheckpointStorage}
impl<'a> GeometryAcquired<'a>{
    fn descriptor(&self,name:&str,descriptor:&Value)->Result<&Value>{
        let row=&self.saved["parameters"][name];let tensor=&row["tensor"];
        if !name.starts_with("parameter/surface_texture.codec.encoder.")||descriptor["acquisitionKey"]!=name||
            descriptor["dtype"]!="f32le"||tensor["dtype"]!="f32le"||tensor["shape"]!=descriptor["shape"]||
            row["step"].as_u64().is_none_or(|n|n==0||n>self.saved["step"].as_u64().unwrap_or(0))||
            tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty){
            return Err("E_INTEGRITY: no acquired E03 surface texture encoder slot at this signed step".into());
        }Ok(tensor)
    }
}
impl ParameterSource for GeometryAcquired<'_>{
    fn inference_storage(&self)->Option<&dyn CheckpointStorage>{Some(self.store)}
    fn load(&self,name:&str,descriptor:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Tensor>{
        self.store.load_f32(self.descriptor(name,descriptor)?,b,c)
    }
    fn visit_f32(&self,name:&str,descriptor:&Value,consume:&mut dyn FnMut(&[f32],&mut Numeric,&AtomicBool)->Result<()>,b:&mut Numeric,c:&AtomicBool)->Result<()>{
        let record=self.descriptor(name,descriptor)?;let n=owned_inference::extent(&owned_inference::integers(&record["shape"])?)?;
        for start in (0..n).step_by(16384){let count=(n-start).min(16384);let held=count as u64*4;b.reserve(held)?;
            let result=(||{let values=self.store.read_f32_range(record,start,count,b,c)?;
                if values.len()!=count{return Err("E_INTEGRITY: exact acquired E03 texture encoder range".into());}consume(&values,b,c)})();
            b.release(held);result?;
        }Ok(())
    }
}

/// Independent E05's acquired codec owns a distinct audio parameter root.
pub(crate) struct SoundAcquired<'a>{pub(crate) saved:&'a Value,pub(crate) store:&'a dyn CheckpointStorage}
impl ParameterSource for SoundAcquired<'_>{
    fn inference_storage(&self)->Option<&dyn CheckpointStorage>{Some(self.store)}
    fn load(&self,name:&str,descriptor:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Tensor>{
        let row=&self.saved["parameters"][name];let tensor=&row["tensor"];
        if !name.starts_with("parameter/audio.codec.encoder.")||descriptor["acquisitionKey"]!=name||descriptor["dtype"]!="f32le"||tensor["dtype"]!="f32le"||tensor["shape"]!=descriptor["shape"]||
            row["step"].as_u64().is_none_or(|n|n==0||n>self.saved["step"].as_u64().unwrap_or(0))||tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty){return Err("E_INTEGRITY: no acquired Sound encoder slot at this signed step".into());}
        self.store.load_f32(tensor,b,c)
    }
}
pub(crate) fn sound_encoder(graph:&Value,shape:&Value)->Result<Value>{encoder_root(graph,shape,"parameter/audio.codec.")}

/// The E06 encoder is independently acquired; no Sound or Artwork slots
/// may be used for the observed vocal target.
pub(crate) struct VoiceAcquired<'a>{pub(crate) saved:&'a Value,pub(crate) store:&'a dyn CheckpointStorage}
impl ParameterSource for VoiceAcquired<'_>{
    fn inference_storage(&self)->Option<&dyn CheckpointStorage>{Some(self.store)}
    fn load(&self,name:&str,descriptor:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Tensor>{
        let row=&self.saved["parameters"][name];let tensor=&row["tensor"];
        if !name.starts_with("parameter/waveform.codec.encoder.")||descriptor["acquisitionKey"]!=name||descriptor["dtype"]!="f32le"||tensor["dtype"]!="f32le"||tensor["shape"]!=descriptor["shape"]||
            row["step"].as_u64().is_none_or(|n|n==0)||tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty){return Err("E_INTEGRITY: no learned Voice encoder slot at this signed step".into());}
        self.store.load_f32(tensor,b,c)
    }
}
pub(crate) fn voice_encoder(graph:&Value,shape:&Value)->Result<Value>{encoder_root(graph,shape,"parameter/waveform.codec.")}


// Stop at the actual first shared decoder edge; do not infer a latent
// shape from pixels, perform a second optimization or build another model.
pub(crate) fn encoder(graph: &Value, shape: &Value) -> Result<Value> {
    encoder_root(graph,shape,"parameter/codec.")
}
pub(crate) fn geometry_encoder(graph:&Value,shape:&Value)->Result<Value>{
    encoder_root(graph,shape,"parameter/surface_texture.codec.")
}
fn encoder_root(graph:&Value,shape:&Value,prefix:&str)->Result<Value>{
    let rows = graph["nodes"].as_array().ok_or("E_MODEL: codec nodes")?;
    let split = rows
        .iter()
        .position(|row| {
            row["op"] == "conv" && row["inputs"][1] == format!("{prefix}decoder.0.weight")
        })
        .filter(|&n| n > 0)
        .ok_or("E_MODEL: visual decoder boundary")?;
    let latent = &rows[split]["inputs"][0];
    if !latent.is_string()
        || &rows[split - 1]["id"] != latent
        || &rows[split - 1]["shape"] != shape
        || rows[0]["inputs"][0] != "media"
        || graph["inputs"].as_object().is_none_or(|m| !(m.len()==1||(m.len()==2&&m.get("texture_source")==m.get("media"))))
    {
        return Err("E_MODEL: acquired visual codec is not the selected flow encoder".into());
    }
    let parameter_prefix=format!("{prefix}encoder.");
    let mut prefix = graph.clone();
    prefix["nodes"]
        .as_array_mut()
        .ok_or("E_MODEL: codec nodes")?
        .truncate(split);
    prefix["outputs"] = json!({"latent":latent});
    prefix["inputs"].as_object_mut().ok_or("E_MODEL: codec input roles")?.retain(|name,_|name=="media");
    prefix["parameters"]
        .as_object_mut()
        .ok_or("E_MODEL: codec parameters")?
        .retain(|key, _| key.starts_with(&parameter_prefix));
    Ok(prefix)
}

pub(crate) fn coordinates(
    mut target: Tensor,
    seed: &Value,
    b: &mut Numeric,
    c: &AtomicBool,
) -> Result<(Tensor, f32, Tensor)> {
    let mut noise = owned_training::initialize(
        "visual.flow.noise",
        &json!({"shape":target.shape,"initializer":{"kind":"normal","mean":0,"standard_deviation":1}}),
        seed,
        b,
        c,
    )?;
    let t = owned_training::initialize(
        "visual.flow.time",
        &json!({"shape":[1],"initializer":{"kind":"uniform","low":0,"high":1}}),
        seed,
        b,
        c,
    )?
    .values[0];
    b.charge(target.values.len() as u64 * 8 + 1, c)?;
    for (i, (y, z)) in target.values.iter_mut().zip(&mut noise.values).enumerate() {
        if i % 1024 == 0 {
            b.charge(1, c)?;
        }
        let state = (1.0 - t) * *z + t * *y;
        let velocity = *y - *z;
        if !state.is_finite() || !velocity.is_finite() {
            return Err("E_NUMERIC: non-finite visual supervision".into());
        }
        *y = state;
        *z = velocity;
    }
    Ok((target, t, noise))
}

