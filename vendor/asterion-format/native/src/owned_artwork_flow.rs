//! Detached, actual acquired image codec coordinates shared by private first
//! acquisition and the full signed E01 corpus. No caller-supplied latents.
use crate::{Result,owned_inference::{self,Budget as Numeric,ParameterSource,Tensor},owned_training::{self,CheckpointStorage}};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

/// A parameter's Adam clock and acquired evidence are cumulative across
/// ordinary incremental courses, whereas checkpoint.step is local to the
/// current approved curriculum. Comparing the two wrongly made an acquired
/// encoder unusable after the first short successor update.
fn acquired_clock(row:&Value)->bool{
    let Some(step)=row["step"].as_u64()else{return false};
    let Some(updates)=row["acquisition"]["updates"].as_u64()else{return false};
    updates>0&&step<=updates&&row["acquisition"]["evidence"].as_array().is_some_and(|v|!v.is_empty())&&
        row["acquisition"]["objectives"].as_array().is_some_and(|v|!v.is_empty())
}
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
            || !acquired_clock(row)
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
            !acquired_clock(row)||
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
            !acquired_clock(row)||tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty){return Err("E_INTEGRITY: no acquired Sound encoder slot at this signed step".into());}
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
            !acquired_clock(row)||tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty){return Err("E_INTEGRITY: no learned Voice encoder slot at this signed step".into());}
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
    {
        return Err("E_MODEL: acquired visual codec is not the selected flow encoder".into());
    }
    let inputs=graph["inputs"].as_object().ok_or("E_MODEL: actual codec input roster")?;
    let media=inputs.get("media").ok_or("E_MODEL: actual acquired original codec input")?;
    let radiance=crate::owned_artwork_corpus::radiance::EXTENT;
    for (name,descriptor) in inputs{
        if name=="media"{continue;}
        if name=="texture_source"&&descriptor==media{continue;}
        // Radiance's source-derived support enters only the verified
        // detached teacher tail. It is never an encoder input. Other
        // codecs retain their exact historical input roster.
        if prefix=="parameter/codec."&&name==radiance{
            let dims=media["shape"].as_array().filter(|v|v.len()==4&&v[0]==1).ok_or("E_MODEL: actual codec radiance source extent")?;
            let mut expected=media.clone();expected["shape"]=json!([1,1,dims[2],dims[3]]);
            if descriptor==&expected&&graph["outputs"].as_object().is_some_and(|m|m.keys().any(|k|k.starts_with("observed_radiance_"))){continue;}
        }
        if prefix=="parameter/codec."&&crate::owned_artwork_corpus::stochastic_detail::teacher_input(graph,name,descriptor)?{continue;}
        return Err("E_MODEL: unrelated acquired codec input".into());
    }
    let parameter_prefix=format!("{prefix}encoder.");
    // Prove the extracted actual latent is exclusively source-bound.
    // The additional authorized teacher cannot introduce a hidden
    // dependency, nor can a caller smuggle a decoded target into it.
    let mut produced=std::collections::BTreeSet::new();
    for (i,node) in rows[..split].iter().enumerate(){
        let id=node["id"].as_str().ok_or("E_MODEL: actual acquired encoder edge")?;
        if id!=format!("value/{i:08}"){return Err("E_MODEL: canonical acquired encoder edge".into());}
        for wire in node["inputs"].as_array().ok_or("E_MODEL: actual acquired encoder operands")?{
            let key=wire.as_str().ok_or("E_MODEL: actual acquired encoder operand")?;
            if key!="media"&&!produced.contains(key)&&!(key.starts_with(&parameter_prefix)&&graph["parameters"].get(key).is_some()){
                return Err("E_MODEL: detached acquired encoder cannot consume teacher/support or unrelated slots".into());
            }
        }
        produced.insert(id);
    }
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

/// Native learned encoder's deterministic result reuse. The input is still
/// the current independently admitted original, never a reusable access
/// lease. Cache scope binds the exact signed source, computed graph and
/// every acquired master digest plus every actual input float bit.
pub(crate) fn cached_encoder(program:&Value,media:&Tensor,source:&dyn ParameterSource,checkpoint:&Value,store:&dyn CheckpointStorage,
    b:&mut Numeric,c:&AtomicBool)->Result<Tensor>{
    use sha2::{Digest,Sha256};
    use std::{collections::BTreeMap,sync::{Arc,Mutex,OnceLock}};
    struct Row{tensor:Arc<Tensor>,bytes:u64,clock:u64}
    #[derive(Default)]struct Cache{rows:BTreeMap<[u8;32],Row>,bytes:u64,clock:u64}
    impl Cache{
        fn trim(&mut self,maximum:u64){
            while self.bytes>maximum{
                let Some(key)=self.rows.iter().min_by_key(|(_,row)|row.clock).map(|(key,_)|*key)else{self.bytes=0;break;};
                if let Some(row)=self.rows.remove(&key){self.bytes=self.bytes.saturating_sub(row.bytes);}
            }
        }
    }
    static CACHE:OnceLock<Mutex<Cache>>=OnceLock::new();
    let cache=CACHE.get_or_init(||Mutex::new(Cache::default()));
    let maximum=b.max_bytes/16;
    let params=program["parameters"].as_object().ok_or("E_MODEL: actual acquired encoder parameter map")?;
    let compute=|b:&mut Numeric|->Result<Tensor>{
        owned_inference::execute(program,&BTreeMap::from([("media".to_owned(),media.clone())]),source,b,c)?
            .remove("latent").ok_or_else(||"E_INTEGRITY: actual acquired native encoder output".into())
    };
    let Some(revision)=checkpoint["sourceRevision"].as_str()else{return compute(b)};
    let meta=crate::native_program::value_bytes(program,b.max_bytes,0)?;
    let needed=meta.checked_mul(4).ok_or("E_LIMIT: exact learned encoder graph fingerprint")?;
    if maximum==0||needed>b.max_bytes.saturating_sub(b.live_bytes)/2{return compute(b)}
    let key=b.with_live_scope(|b|->Result<[u8;32]>{
        b.reserve(needed)?;b.charge(needed,c)?;
        let mut hash=Sha256::new();hash.update(b"asterion.detached-acquired-native-encoder/1");hash.update(revision.as_bytes());
        let graph=crate::operative::digest("native-acquired-encoder-cache-graph",program)?;hash.update(graph.as_bytes());
        for(name,descriptor)in params{
            b.charge(1,c)?;let row=&checkpoint["parameters"][name];let tensor=&row["tensor"];
            if descriptor["acquisitionKey"]!=*name||descriptor["shape"]!=tensor["shape"]||tensor["dtype"]!="f32le"||
                !acquired_clock(row)||tensor["nativeSpans"].as_array().is_none_or(Vec::is_empty){
                return Err("E_INTEGRITY: actual acquired encoder cache operand".into());
            }
            let digest=tensor["sha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|n|n.is_ascii_hexdigit()))
                .ok_or("E_INTEGRITY: exact acquired encoder tensor digest")?;
            hash.update(name.as_bytes());hash.update(digest.as_bytes());
        }
        for axis in &media.shape{hash.update((*axis as u64).to_le_bytes());}
        for block in media.values.chunks(4096){
            b.charge(block.len()as u64,c)?;
            for value in block{hash.update(value.to_le_bytes());}
        }
        Ok(hash.finalize().into())
    })?;
    let hit=if let Ok(mut memo)=cache.lock(){
        memo.trim(maximum);memo.clock=memo.clock.saturating_add(1);let tick=memo.clock;
        memo.rows.get_mut(&key).map(|row|{row.clock=tick;row.tensor.clone()})
    }else{None};
    if let Some(hit)=hit{
        // A digest lookup cannot grant parameter access. Revalidate each
        // actual checkpoint slot through its current private storage
        // capability; changed physical bytes fail, and immutable verified
        // spans use the existing exact verification memo.
        for name in params.keys(){store.validate_record(&checkpoint["parameters"][name]["tensor"],false,b,c)?;}
        let value=b.with_live_scope(|b|{b.reserve(hit.bytes()?)?;b.charge(hit.values.len()as u64,c)?;Ok((*hit).clone())})?;
        b.acceleration.record_paged("immutable-acquired-encoder","projection-cache-hit");
        return Ok(value);
    }
    let value=compute(b)?;
    let bytes=value.bytes()?.checked_add(512).ok_or("E_LIMIT: detached encoder cache extent")?;
    if bytes<=maximum&&bytes<=b.max_bytes.saturating_sub(b.live_bytes)/2{
        b.with_live_scope(|b|->Result<()>{
            b.reserve(bytes)?;b.charge(value.values.len()as u64,c)?;
            if let Ok(mut memo)=cache.lock(){
                memo.trim(maximum.saturating_sub(bytes));
                if !memo.rows.contains_key(&key){
                    memo.clock=memo.clock.saturating_add(1);let clock=memo.clock;
                    memo.bytes=memo.bytes.checked_add(bytes).ok_or("E_LIMIT: actual detached encoder cache bytes")?;
                    memo.rows.insert(key,Row{tensor:Arc::new(value.clone()),bytes,clock});
                }
            }Ok(())
        })?;
    }
    Ok(value)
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


#[cfg(test)]
mod cumulative_clock_tests{
    use super::*;
    #[test]fn inherited_acquired_encoder_is_not_course_local(){
        let mut row=json!({"step":1200,"acquisition":{"updates":1200,"evidence":["original"],"objectives":["codec"]}});
        assert!(acquired_clock(&row));
        // A permitted separate optimizer restart does not discard actual
        // learned weight evidence; a clean initializer never passes.
        row["step"]=json!(0);assert!(acquired_clock(&row));
        row["acquisition"]["updates"]=json!(0);assert!(!acquired_clock(&row));
        row["step"]=json!(1);assert!(!acquired_clock(&row));
        row["acquisition"]["updates"]=json!(1);row["acquisition"]["evidence"]=json!([]);assert!(!acquired_clock(&row));
    }
}

#[cfg(test)]mod codec_radiance_cut_tests{
    use super::*;
    #[test]fn shared_codec_radiance_does_not_become_a_flow_encoder_operand()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=crate::operative::Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        use crate::owned_artwork_corpus as lesson;
        for id in ["E01","E02"]{
            let mut seed=lesson::growth::seed_fixture(id)?;
            seed["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01"});
            let seed=lesson::interior::construct(&seed,&mut b)?.unwrap();
            let learned=lesson::codec_radiance::construct(&seed,&mut b)?.unwrap();
            let old=&seed["architecture"]["programs"]["codec"];let actual=&learned["architecture"]["programs"]["codec"];
            let role=if id=="E01"{"image-flow"}else{"realistic-image-flow"};
            let shape=&seed["architecture"]["programs"][role]["inputs"]["state"]["shape"];
            assert_eq!(encoder(old,shape)?,encoder(actual,shape)?);
            let mut tampered=actual.clone();tampered["nodes"][0]["inputs"][0]=json!(lesson::radiance::EXTENT);
            assert!(encoder(&tampered,shape).is_err());
        }Ok(())
    }
}
