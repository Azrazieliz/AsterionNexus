//! Generic checked kernels over the invoking file's immutable program graph.
//! Domain topology, contracts, adapters, codecs and all learned parameters
//! remain native objects/chunks owned by that file.
use crate::{native_session::PackageSnapshot,neutral::{ChunkKind,identity::Digest},
    operative::{self,Budget,Snapshot},owned_inference::{self,Tensor,ParameterSource},Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,str::FromStr,sync::atomic::{AtomicBool,Ordering}};
use sha2::{Digest as HashDigest,Sha256};
use std::cell::{RefCell,Cell};

fn shape(value:&Value)->Result<Vec<usize>>{
    value.as_array().ok_or("E_TYPE: tensor shape")?.iter().map(|n|Ok(usize::try_from(n.as_u64().ok_or("E_TYPE: tensor axis")?)?)).collect()
}
// Private acquisition transport: keep actual f32 bits without one JSON
// allocation per scalar. Public observation operations keep their schema.
const NATIVE_F32_HEX:&str="f32leHex";
const COMPACT_THRESHOLD:usize=4096;
fn encode_f32_hex(values:impl Iterator<Item=Result<f32>>,extent:usize)->Result<String>{
    let mut raw=Vec::new();raw.try_reserve_exact(extent.checked_mul(8).ok_or("E_LIMIT: compact f32 extent")?)?;
    const HEX:&[u8;16]=b"0123456789abcdef";let mut count=0usize;
    for value in values{let value=value?;if !value.is_finite()||count>=extent{return Err("E_TYPE: finite exact compact f32 scalar extent".into());}
        for byte in value.to_le_bytes(){raw.push(HEX[(byte>>4)as usize]);raw.push(HEX[(byte&15)as usize]);}count+=1;}
    if count!=extent{return Err("E_TYPE: exact compact f32 array extent".into());}Ok(String::from_utf8(raw)?)
}
pub(crate) fn compact_f32_record(dimensions:&[usize],values:Vec<f32>)->Result<Value>{
    let extent=owned_inference::extent(dimensions)?;if extent!=values.len(){return Err("E_SHAPE: actual compact f32 array extent".into());}
    if extent<COMPACT_THRESHOLD{return Ok(json!({"shape":dimensions,"dtype":"f32le","values":values}));}
    let packed=encode_f32_hex(values.into_iter().map(Ok),extent)?;
    let mut result=json!({"shape":dimensions,"dtype":"f32le"});result[NATIVE_F32_HEX]=Value::String(packed);Ok(result)
}
pub(crate) fn compact_f32_source_extent(value:&Value)->Result<Option<u64>>{
    if !matches!(value["dtype"].as_str(),Some("float32"|"f32"|"<f4"|"f32le")){return Ok(None);}
    let Some(raw)=value["values"].as_array().filter(|v|v.len()>=COMPACT_THRESHOLD)else{return Ok(None)};
    if value.as_object().is_none_or(|fields|fields.len()!=3){return Ok(None);}
    if value.get("bytes").is_some()||value.get(NATIVE_F32_HEX).is_some(){return Err("E_TYPE: competing actual f32 input representations".into());}
    let extent=owned_inference::extent(&shape(&value["shape"])?)?;
    if raw.len()!=extent{return Err("E_SHAPE: native source f32 tensor extent".into());}
    Ok(Some(u64::try_from(extent)?.checked_mul(8).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: compact source f32 allocation")?))
}
pub(crate) fn compact_f32_source(value:&Value)->Result<Value>{
    let raw=value["values"].as_array().ok_or("E_TYPE: compact source real scalars")?;
    let dimensions=shape(&value["shape"])?;let extent=owned_inference::extent(&dimensions)?;
    let packed=encode_f32_hex(raw.iter().map(|value|value.as_f64().filter(|n|n.is_finite()&&n.abs()<=f32::MAX as f64).map(|n|n as f32)
        .ok_or_else(||"E_TYPE: actual finite f32 source observation".into())),extent)?;
    let mut result=json!({"shape":dimensions,"dtype":value["dtype"]});result[NATIVE_F32_HEX]=Value::String(packed);Ok(result)
}
pub(crate) fn compact_f32_count(value:&Value)->Result<Option<u64>>{
    let Some(packed)=value.get(NATIVE_F32_HEX)else{return Ok(None)};
    if !matches!(value["dtype"].as_str(),Some("float32"|"f32"|"<f4"|"f32le"))||value.get("values").is_some()||value.get("bytes").is_some(){return Err("E_TYPE: competing or incompatible compact f32 representations".into());}
    let extent=owned_inference::extent(&shape(&value["shape"])?)?;
    let raw=packed.as_str().ok_or("E_TYPE: compact f32 byte string")?;
    if raw.len()!=extent.checked_mul(8).ok_or("E_LIMIT: compact f32 byte extent")?||!raw.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')){return Err("E_TYPE: actual compact f32 byte extent or encoding".into());}
    Ok(Some(u64::try_from(extent)?))
}
fn tensor(value:&Value)->Result<Tensor>{tensor_for(value,&Value::Null)}
pub(crate) fn tensor_for(value:&Value,signature:&Value)->Result<Tensor>{
    let dtype=value["dtype"].as_str().unwrap_or("float32");
    let direct=matches!(dtype,"float32"|"f32"|"<f4"|"f32le");
    let conversion=&signature["conversion"];
    let exact=conversion["rounding"]=="exact"&&conversion["purpose"]=="lossless-integer-index";
    if !direct&&!(conversion["to"]=="f32"&&conversion["from"].as_array().is_some_and(|types|types.iter().any(|source|source==dtype))&&
        (exact||(conversion["rounding"]=="nearest-even"&&conversion["purpose"]=="derived-conditioning"))){
        return Err("E_INCOMPATIBLE: f32 kernel needs an explicit owned conversion from the actual source dtype".into());
    }
    let scalar=|value:&Value|->Result<f32>{
        let integer=match dtype{
            "uint8"|"|u1"=>Some((0i128,u8::MAX as i128)),"uint16"|"<u2"=>Some((0,u16::MAX as i128)),
            "uint32"|"<u4"=>Some((0,u32::MAX as i128)),"uint64"|"<u8"=>Some((0,u64::MAX as i128)),
            "int8"|"|i1"=>Some((i8::MIN as i128,i8::MAX as i128)),"int16"|"<i2"=>Some((i16::MIN as i128,i16::MAX as i128)),
            "int32"|"<i4"=>Some((i32::MIN as i128,i32::MAX as i128)),"int64"|"<i8"=>Some((i64::MIN as i128,i64::MAX as i128)),_=>None};
        let actual=if let Some((minimum,maximum))=integer{
            let represented=value.as_i64().map(i128::from).or_else(||value.as_u64().map(i128::from)).ok_or("E_TYPE: actual integer tensor scalar")?;
            if represented<minimum||represented>maximum{return Err("E_TYPE: scalar exceeds its actual declared integer dtype".into());}
            represented as f32
        }else{
            if exact{return Err("E_INCOMPATIBLE: exact integer conversion requires an actual integer source representation".into());}
            if !matches!(dtype,"float32"|"f32"|"<f4"|"f32le"|"float64"|"<f8"|"f64"|"float16"|"<f2"|"bfloat16"){
                return Err("E_TYPE: unsupported source tensor representation for this owned f32 conversion".into());
            }
            value.as_f64().filter(|number|number.is_finite()&&number.abs()<=f32::MAX as f64).ok_or("E_TYPE: finite f32 conditioning domain")? as f32
        };
        if exact&&operative::contracts::exact_real_compare(value,&json!(actual as f64))?!=Some(std::cmp::Ordering::Equal){
            return Err("E_INCOMPATIBLE: lexical index cannot be represented losslessly in the selected f32 engine".into());
        }Ok(actual)
    };
    let dimensions=shape(&value["shape"])?;
    let extent=dimensions.iter().try_fold(1usize,|size,axis|size.checked_mul(*axis).ok_or("E_LIMIT: input tensor extent"))?;
    let values=if let Some(actual)=compact_f32_count(value)?{
        if !direct||actual!=extent as u64{return Err("E_TYPE: exact compact f32 shape and dtype".into());}
        let raw=value[NATIVE_F32_HEX].as_str().ok_or("E_TYPE: compact f32 bytes")?.as_bytes();
        fn nibble(v:u8)->u8{if v.is_ascii_digit(){v-b'0'}else{v-b'a'+10}}
        let mut values=Vec::new();values.try_reserve_exact(extent)?;
        for word in raw.chunks_exact(8){let mut bytes=[0u8;4];for(i,pair)in word.chunks_exact(2).enumerate(){bytes[i]=(nibble(pair[0])<<4)|nibble(pair[1]);}values.push(f32::from_le_bytes(bytes));}values
    }else if let Some(raw)=value.get("bytes"){
        if !direct{return Err("E_INCOMPATIBLE: packed source conversion needs the owned source's declared byte decoder before this numerical input".into());}
        if value.get("values").is_some(){return Err("E_TYPE: tensor has competing scalar and byte representations".into());}
        let raw=raw.get("nativeBytes").unwrap_or(raw).as_array().ok_or("E_TYPE: actual f32le native bytes")?;
        if raw.len()!=extent.checked_mul(4).ok_or("E_LIMIT: tensor byte extent")?{return Err("E_TYPE: actual f32le byte extent differs from shape".into());}
        let mut values=Vec::new();values.try_reserve_exact(extent).map_err(|_|"E_RESOURCE_EXHAUSTED: f32 input allocation")?;
        for bytes in raw.chunks_exact(4){let mut word=[0u8;4];for(index,value)in bytes.iter().enumerate(){word[index]=u8::try_from(value.as_u64().ok_or("E_TYPE: native octet")?)?;}
            values.push(f32::from_le_bytes(word));}values
    }else{
        let raw=value["values"].as_array().ok_or("E_TYPE: tensor values")?;
        if raw.len()!=extent{return Err("E_TYPE: actual tensor scalar extent differs from shape".into());}
        raw.iter().map(scalar).collect::<Result<Vec<_>>>()?
    };
    Tensor::new(dimensions,values)
}
struct NativeParameters<'a>{source:&'a PackageSnapshot,read_bytes:Cell<u64>,read_limit:Cell<u64>,reads:Option<std::sync::Arc<operative::ReadMeter>>,scratch:Option<&'a crate::native_session::acquisition_storage::InferenceScratch>,
    // Invocation-local authenticated weights. The exact immutable descriptor
    // (not a filename or weight name alone) owns every cached tensor. The
    // entire capacity is reserved outside per-step live-memory rollback.
    flow_cache:RefCell<BTreeMap<String,Tensor>>,cache_capacity:Cell<u64>,cache_used:Cell<u64>,cache_hits:Cell<u64>}
impl NativeParameters<'_>{
    fn clear_flow_cache(&self,b:&mut owned_inference::Budget){
        self.flow_cache.borrow_mut().clear();self.cache_used.set(0);b.release(self.cache_capacity.replace(0));
    }
    fn enable_flow_cache(&self,field:&Value,state:&Tensor,argument_bytes:u64,b:&mut owned_inference::Budget,c:&AtomicBool)->Result<()> {
        let descriptors=field["parameters"].as_object().ok_or("E_MODEL: native flow parameter inventory")?;
        let mut capacity=0u64;
        for (name,row) in descriptors{b.charge(1,c)?;
            let shape=shape(&row["shape"])?;let bytes=u64::try_from(owned_inference::extent(&shape)?)?.checked_mul(4).ok_or("E_LIMIT: cached Artwork parameter extent")?;
            if row["bytes"].as_u64()!=Some(bytes){return Err("E_INTEGRITY: native flow parameter descriptor bytes".into());}
            capacity=capacity.checked_add(bytes).and_then(|n|n.checked_add(name.len()as u64+512)).ok_or("E_LIMIT: Artwork parameter residency")?;
        }
        if capacity==0{return Ok(());}
        // A single liveness traversal measures the actual graph workspace.
        // Reserve only the remaining memory for persistent hot weights,
        // whether it admits the whole bank or just a useful subset.
        let requirement=owned_inference::flow_resident_requirement(field,state,b,c)?;
        let room=b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(requirement)
            .saturating_sub(argument_bytes).saturating_sub(1<<20);
        let candidate=capacity.min(room);
        if candidate>0{b.reserve(candidate)?;self.cache_capacity.set(candidate);}
        Ok(())
    }
}

impl ParameterSource for NativeParameters<'_>{
    fn inference_storage(&self)->Option<&dyn crate::owned_training::CheckpointStorage>{
        self.scratch.map(|v|&v.store as &dyn crate::owned_training::CheckpointStorage)
    }
    fn load(&self,name:&str,descriptor:&Value,budget:&mut owned_inference::Budget,cancelled:&AtomicBool)->Result<Tensor>{
        let dimensions=shape(&descriptor["shape"])?;let extent=owned_inference::extent(&dimensions)?;
        let bytes=extent.checked_mul(4).ok_or("E_LIMIT: parameter bytes")?;
        let cache_key=if self.cache_capacity.get()>0{Some(format!("{name}:{}",operative::digest("artwork-flow-exact-parameter/1",descriptor)?))}else{None};
        if let Some(key)=&cache_key{if let Some(value)=self.flow_cache.borrow().get(key){
            if value.shape!=dimensions{return Err("E_INTEGRITY: cached Artwork parameter topology".into());}
            budget.charge(bytes as u64,cancelled)?;self.cache_hits.set(self.cache_hits.get().saturating_add(1));return Ok(value.clone());
        }}
        if bytes as u64>budget.max_bytes{return Err("E_RESOURCE_EXHAUSTED: parameter allocation".into());}
        let mut values=Vec::new();values.try_reserve_exact(extent)?;
        self.visit_f32(name,descriptor,&mut |part,_,_|{values.extend_from_slice(part);Ok(())},budget,cancelled)?;
        let actual=Tensor::new(dimensions,values)?;
        if let Some(key)=cache_key{
            let charge=(bytes as u64).checked_add(name.len()as u64+512).ok_or("E_LIMIT: Artwork parameter cache accounting")?;
            if let Some(total)=self.cache_used.get().checked_add(charge).filter(|n|*n<=self.cache_capacity.get()){
                budget.charge(bytes as u64,cancelled)?;self.flow_cache.borrow_mut().insert(key,actual.clone());self.cache_used.set(total);
            }
        }
        Ok(actual)
    }
    fn visit_f32(&self,_name:&str,descriptor:&Value,consume:&mut dyn FnMut(&[f32],&mut owned_inference::Budget,&AtomicBool)->Result<()>,budget:&mut owned_inference::Budget,cancelled:&AtomicBool)->Result<()>{
        if cancelled.load(Ordering::Acquire){return Err("E_CANCELLED: parameter materialization".into());}
        if !matches!(descriptor["dtype"].as_str(),Some("float32"|"f32"|"<f4"|"f32le")){return Err("E_TYPE: parameter dtype".into());}
        let dimensions=shape(&descriptor["shape"])?;
        let bytes=owned_inference::extent(&dimensions)?.checked_mul(4).ok_or("E_LIMIT: parameter bytes")?;
        if dimensions.len()>16||dimensions.contains(&0)||descriptor["bytes"].as_u64()!=Some(bytes as u64){return Err("E_INTEGRITY: parameter descriptor extent".into());}
        budget.reserve(128<<10)?;
        let result=(||{
            let mut block=Vec::with_capacity(16384);
            let mut hash=Sha256::new();let mut carry=[0u8;4];let mut carry_len=0usize;let mut total=0usize;
            for reference in descriptor["chunks"].as_array().ok_or("E_INCOMPLETE: actual native parameter chunks")?{
                budget.charge(1,cancelled)?;
                let actual=self.source.reader.reference(Digest::from_str(operative::field(reference,"chunk")?)?)?;
                if actual.kind!=ChunkKind::NATIVE||reference["kind"].as_u64()!=Some(u64::from(actual.kind.0))||reference["bytes"].as_u64()!=Some(actual.raw_bytes){
                    return Err("E_INTEGRITY: parameter descriptor differs from actual bounded native chunk".into());
                }
                // The actual neutral record is streamed with an independent
                // digest and bounded decoder. No full raw/compressed chunk
                // or full parameter tensor is required by this path.
                let scratch=(budget.max_bytes.saturating_sub(budget.live_bytes)/2).min(40<<20);
                if scratch<256<<10{return Err("E_RESOURCE_EXHAUSTED: parameter decode workspace".into());}
                budget.reserve(scratch)?;
                let charged=RefCell::new(&mut *budget);
                let debit=|work:u64,read:u64|->Result<()>{
                    let mut budget=charged.borrow_mut();
                    let next_work=budget.work.checked_add(work).filter(|n|*n<=budget.max_work).ok_or("E_RESOURCE_EXHAUSTED: parameter read work")?;
                    let next_read=self.read_bytes.get().checked_add(read).filter(|n|*n<=self.read_limit.get()).ok_or("E_RESOURCE_EXHAUSTED: parameter read grant")?;
                    if let Some(reads)=&self.reads{reads.reserve(read)?;}
                    budget.work=next_work;self.read_bytes.set(next_read);Ok(())
                };
                let mut received=0u64;
                let result=self.source.reader.visit_native_metered(actual.digest,scratch,cancelled,&debit,&mut |part|{
                    let mut budget=charged.borrow_mut();
                    received=received.checked_add(part.len()as u64).filter(|n|*n<=actual.raw_bytes).ok_or("E_INTEGRITY: native parameter chunk overrun")?;
                    total=total.checked_add(part.len()).filter(|n|*n<=bytes).ok_or("E_INTEGRITY: parameter overrun")?;
                    budget.charge(part.len()as u64,cancelled)?;hash.update(part);
                    for octet in part{
                        carry[carry_len]=*octet;carry_len+=1;
                        if carry_len==4{
                            let v=f32::from_le_bytes(carry);if !v.is_finite(){return Err("E_NUMERIC: parameter finite representation".into());}
                            block.push(v);carry_len=0;
                            if block.len()==16384{budget.charge(1,cancelled)?;consume(&block,&mut **budget,cancelled)?;block.clear();}
                        }
                    }Ok(())
                });
                drop(charged);budget.release(scratch);result?;
                if received!=actual.raw_bytes{return Err("E_INTEGRITY: native parameter chunk extent".into());}
            }
            if carry_len!=0||total!=bytes||format!("{:x}",hash.finalize())!=operative::field(descriptor,"sha256")?{return Err("E_INTEGRITY: parameter extent/hash".into());}
            if !block.is_empty(){consume(&block,budget,cancelled)?;}Ok(())
        })();budget.release(128<<10);result
    }
}
pub(crate) fn request(q:&Value,source:&PackageSnapshot,mechanism_id:&str,budget:&mut Budget<'_>,acquisition_authorized:bool,
    acquisition_storage:Option<&dyn crate::owned_training::CheckpointStorage>,acquisition_context:Option<&crate::owned_training::AcquisitionContext>,
    task:Option<&operative::tasks::TaskReadBinding>,qualification:&Value,inference_scratch:Option<&crate::native_session::acquisition_storage::InferenceScratchGrant>,trust:&crate::neutral::identity::TrustedKeys,now:u64)->Result<Value>{
    budget.check()?;
    let mechanism=source.record("mechanisms",mechanism_id,budget)?.ok_or("E_INCOMPLETE: invoking mechanism")?;
    let body=mechanism.get("payload").ok_or("E_TYPE: mechanism payload")?;
    let program_id=operative::field(body,"program")?;
    if q["program"]!=program_id{return Err("E_PERMISSION: substitution of owned program".into());}
    let record=source.record("objects",program_id,budget)?.ok_or("E_INCOMPLETE: owned native program")?;
    let program=record.get("payload").ok_or("E_TYPE: owned program payload")?;
    let request_memory=crate::native_program::value_bytes(q,budget.limits.memory_bytes,0)?;
    let resident=crate::native_program::value_bytes(&mechanism,budget.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(&record,budget.limits.memory_bytes,0)?)
        .and_then(|bytes|bytes.checked_add(request_memory))
        .ok_or("E_RESOURCE_EXHAUSTED: owned program metadata memory")?;
    let compute_memory=budget.limits.memory_bytes.checked_sub(resident).filter(|bytes|*bytes>0).ok_or("E_RESOURCE_EXHAUSTED: owned kernel live memory")?;
    if q["kernel"]=="mechanics.program"&&program["operation"]=="conserved-liquid-channel-stage"{
        let task=task.ok_or("E_PERMISSION: a liquid replay frontier requires the authenticated native task journal")?;
        let memory=budget.limits.memory_bytes;
        budget.limits.memory_bytes=compute_memory;
        let result=task.require_spatial_liquid_input(&q["inputs"],source.namespace(),source.revision(),budget);
        budget.limits.memory_bytes=memory;
        result?;
    }
    let remaining=budget.limits.work.saturating_sub(budget.work);
    let mut numeric=owned_inference::Budget::new(compute_memory,remaining);
    let eligible=matches!(q["kernel"].as_str(),Some("tensor.program"|"tensor.flow"|"sequence.decode"|"sequence.encode"));
    let scratch=if eligible{
        if let Some(grant)=inference_scratch{
            let reads=budget.nested_read_meter(budget.limits.read_bytes.saturating_sub(budget.read_bytes));
            // Exact authenticated package identity, not a caller-supplied locator.
            let scope=matches!(source.reader.manifest().manifest.profile,Some(crate::neutral::identity::Profile::Executable(1|2)))
                .then(||operative::digest("retained-native-artwork-source/1",&json!({"namespace":source.namespace(),"revision":source.revision()}))).transpose()?;
            Some(grant.start(budget,&mut numeric,reads,scope)?)
        }else{None}
    }else{None};
    numeric.max_work=numeric.max_work.min(budget.limits.work.saturating_sub(budget.work));
    let parameters=NativeParameters{source,read_bytes:Cell::new(0),read_limit:Cell::new(budget.limits.read_bytes.saturating_sub(budget.read_bytes)),
        reads:scratch.as_ref().map(|s|s.reads()).or_else(||budget.read_meter()),scratch:scratch.as_ref(),flow_cache:RefCell::new(BTreeMap::new()),cache_capacity:Cell::new(0),cache_used:Cell::new(0),cache_hits:Cell::new(0)};
    let cancelled=budget.cancellation();
    let outcome=(||->Result<Value>{
    numeric.acceleration.configure(program)?;
    numeric.acceleration.bind_qualifications(qualification,trust,json!({"namespace":source.namespace(),"revision":source.revision(),"mechanism":mechanism_id,
        "mechanismDigest":operative::digest("native-acceleration-mechanism",&mechanism)?,"programDigest":operative::digest("native-acceleration-program",acquisition_context.map(|context|&context.program).unwrap_or(program))?}),now,acquisition_authorized)?;
    if q["kernel"]=="media.decode"&&program["layout"]=="animation-original-temporal-flow"{
        let value=crate::owned_animation_windows::observe_original_temporal_capture(program,&q["inputs"],&budget.limits,&mut numeric,cancelled)?;
        let output=json!({"observation":value});
        let retained=crate::native_program::value_bytes(&output,compute_memory,0)?;
        numeric.reserve(retained)?;
        return Ok(output);
    }
    if q["kernel"]=="media.encode"&&program["layout"]=="animation-window"{
        let task=task.ok_or("E_PERMISSION: retaining animation windows requires the captured authenticated task writer")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_animation_windows::retain(program,&q["inputs"],task,source.namespace(),source.revision(),budget);
        budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="media.encode"&&program["layout"]=="animation-window-frame"{
        let task=task.ok_or("E_PERMISSION: projected frames require the captured authenticated native window")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_animation_windows::project_retained_frame(program,&q["inputs"],task,source.namespace(),source.revision(),budget);
        budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="media.encode"&&program["layout"]=="animation-phase-bands"{
        task.ok_or("E_PERMISSION: phase cut comparison requires the captured authenticated animation task")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_animation_windows::phase_bands(program,&q["inputs"],budget);
        budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="media.encode"&&program["layout"]=="animation-phase-replay"{
        return crate::owned_animation_phase_replay::execute(program,&q["inputs"],&mut numeric,cancelled);
    }
    if q["kernel"]=="media.encode"&&program["schema"]=="asterion.planar-learned-subframe-kernel/1"
        &&program["layout"]=="animation-phase-high-rate-spool"{
        let task=task.ok_or("E_PERMISSION: denser phase PNG retention requires the authenticated materialization task")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_animation_subframe::spool(program,&q["inputs"],task,source.namespace(),source.revision(),budget);
        budget.limits.memory_bytes=memory;return result;
    }
    if q["kernel"]=="media.encode"&&program["schema"]=="asterion.planar-learned-subframe-kernel/1"
        &&program["layout"]=="animation-phase-high-rate-repeat-observer"{
        let task=task.ok_or("E_PERMISSION: learned repeat observation requires actual authenticated retained output frames")?;
        if !task.owned_by(source.namespace(),source.revision()){
            return Err("E_PERMISSION: repeat observation requires the actual producing task owner".into());
        }
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_animation_subframe::observe_repeat(program,&q["inputs"],task,&mut numeric,budget,cancelled);
        budget.limits.memory_bytes=memory;return result;
    }
    if q["kernel"]=="media.encode"&&program["layout"]=="animation-frames"{
        let task=task.ok_or("E_PERMISSION: streaming animation requires the captured authenticated task frames")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_animation_stream::encode(program,&q["inputs"],task,source.namespace(),source.revision(),budget);
        budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="media.encode"&&matches!(program["layout"].as_str(),Some("native-image-tile"|"image-tiles")){
        let task=task.ok_or("E_PERMISSION: native tiled image requires the captured authenticated task artifact capability")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=if program["layout"]=="native-image-tile"{crate::owned_image_stream::retain(program,&q["inputs"],task,source.namespace(),source.revision(),budget)}
            else{crate::owned_image_stream::encode(program,&q["inputs"],task,source.namespace(),source.revision(),budget)};budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="media.encode"&&program["format"]=="wav"&&program["sampleFormat"]=="float64"&&task.is_some(){
        let task=task.ok_or("E_PERMISSION: actual retained waveform task capability")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_signal::stream::retain_float(program,&q["inputs"],task,source.namespace(),source.revision(),budget);budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="signal.program"&&program["operation"]=="master-blocks"&&q["inputs"]["blocks"][0].get("retained").is_some(){
        let task=task.ok_or("E_PERMISSION: complete-stream mastering requires the live captured task artifact capability")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_signal::stream::master(program,&q["inputs"],task,budget);budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="signal.program"&&program["operation"]=="music-fingerprint-verify-stream"{
        let task=task.ok_or("E_PERMISSION: complete-stream fingerprinting requires the authenticated retained audio artifact capability")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_signal::stream::fingerprint(program,&q["inputs"],task,budget);budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="signal.program"&&program["operation"]=="read-retained-wave-window"{
        let task=task.ok_or("E_PERMISSION: vocal passage replay requires a captured authenticated task artifact capability")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_signal::stream::retained_wave_window(program,&q["inputs"],task,budget);
        budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="media.encode"&&program["layout"]=="audio-blocks"&&q["inputs"]["media"]["blocks"][0].get("retained").is_some(){
        let task=task.ok_or("E_PERMISSION: complete-stream encoding requires the live captured task artifact capability")?;
        let memory=budget.limits.memory_bytes;budget.limits.memory_bytes=compute_memory;
        let result=crate::owned_signal::stream::encode(program,&q["inputs"],task,source.namespace(),source.revision(),budget);budget.limits.memory_bytes=memory;
        return result;
    }
    if q["kernel"]=="tensor.acquire"{
        if !acquisition_authorized||acquisition_storage.is_none()||body["acquisitionGrantRequired"]!=true||program["schema"]!="asterion.native-acquisition/1"{
            return Err("E_PERMISSION: exact host-granted owned parameter acquisition required".into());
        }
        if program["source"]=="owned-architecture-corpus"{
            let context=acquisition_context.ok_or("E_PERMISSION: actual owned proposal and immutable corpus admission required")?;
            if context.enrollment!=operative::digest("native-acquisition-enrollment",program)?||context.recipe!=q["inputs"]["recipe"]||
                context.program["source"]!="owned-architecture-corpus"||context.program["architecture"]["source"]["revision"]!=source.revision(){
                return Err("E_INTEGRITY: actual native architecture admission changed before numerical execution".into());
            }
            let value=crate::owned_training::acquire_windowed(&context.program,&context.graphs,&q["inputs"],&parameters,&mut numeric,cancelled,&tensor_for,acquisition_storage,&context.batch,&context.slice,context.warm.as_ref())?;
            return Ok(value);
        }
        if acquisition_context.is_some()||program["source"]!="authenticated-operational-episodes"{return Err("E_PERMISSION: exact owned acquisition source mode".into());}
        let mut graphs=BTreeMap::new();
        let selected=q["inputs"]["recipe"]["stages"].as_array().ok_or("E_MODEL: actual selected acquisition stages")?.iter()
            .map(|stage|operative::field(stage,"graph").map(str::to_owned)).collect::<Result<std::collections::BTreeSet<_>>>()?;
        let catalog=program["graphs"].as_object().ok_or("E_MODEL: actual owned acquisition graphs")?;
        for name in selected{
            let reference=catalog.get(&name).ok_or("E_PERMISSION: requested acquisition graph is outside the actual owned catalog")?;
            let identity=operative::field(reference,"object")?;let pointer=operative::field(reference,"pointer")?;
            if !pointer.starts_with("/payload"){return Err("E_MODEL: acquisition graph must be actual owned operative state".into());}
            let record=source.record("objects",identity,budget)?.ok_or("E_INCOMPLETE: actual owned acquisition graph")?;
            let graph=record.pointer(pointer).ok_or("E_INCOMPLETE: native graph location")?;
            let memory=crate::native_program::value_bytes(&record,compute_memory,0)?.checked_mul(2).ok_or("E_LIMIT: acquisition graph working set")?;
            numeric.reserve(memory)?;let mut graph=graph.clone();
            let parameters=graph["parameters"].as_object_mut().ok_or("E_MODEL: native acquisition parameter edges")?;
            let mapping=reference["parameters"].as_object().ok_or("E_MODEL: actual acquisition parameter correspondence")?;
            if parameters.len()!=mapping.len(){return Err("E_INTEGRITY: acquisition mapping must cover every actual parameter edge".into());}
            for(local,descriptor)in parameters{
                let key=mapping.get(local).and_then(Value::as_str).ok_or("E_INTEGRITY: actual acquisition parameter identity")?;
                let global=program["parameters"].get(key).ok_or("E_INCOMPLETE: owned acquisition parameter catalog")?;
                for field in ["shape","dtype","bytes","chunks","sha256","initializer"]{
                    if descriptor.get(field)!=global.get(field){return Err("E_INTEGRITY: acquisition graph and actual parameter catalog differ".into());}
                }
                descriptor["acquisitionKey"]=json!(key);
            }
            graphs.insert(name,graph);
        }
        numeric.max_work=budget.limits.work.saturating_sub(budget.work);
        parameters.read_limit.set(budget.limits.read_bytes.saturating_sub(budget.read_bytes));
        let value=crate::owned_training::acquire(program,&graphs,&q["inputs"],&parameters,&mut numeric,cancelled,&tensor_for,acquisition_storage,None)?;
        return Ok(value);
    }
    if q["kernel"]=="media.render"&&program["schema"]=="asterion.native-artwork-raster-window/1"{
        return crate::owned_artwork_raster::render(program,&q["inputs"],&mut numeric,cancelled);
    }
    if q["kernel"]=="media.render"&&program["schema"]=="asterion.native-artwork-chart-candidate-window/1"{
        return crate::owned_artwork_raster::prepare_chart_candidates(program,&q["inputs"],&mut numeric,cancelled);
    }
    if q["kernel"]=="media.render"{
        if program["schema"]!="asterion.render/1"||program["layout"]!="native-scene"{return Err("E_UNSUPPORTED: owned native scene render program".into());}
        let scene=&q["inputs"][operative::field(program,"input")?];let view=&q["inputs"][operative::field(program,"viewInput")?];
        let extent: [u32;2]=serde_json::from_value(q["inputs"][operative::field(program,"extentInput")?].clone())?;
        let maximum:[u32;2]=serde_json::from_value(program["maximumExtent"].clone())?;
        if extent.contains(&0)||extent.iter().zip(maximum).any(|(actual,maximum)|*actual>maximum){return Err("E_RESOURCE_EXHAUSTED: declared scene render extent".into());}
        let outputs=program["outputs"].as_array().ok_or("E_TYPE: actual render buffer outputs")?;
        let mut selected=std::collections::BTreeSet::new();for name in outputs{
            let name=name.as_str().ok_or("E_TYPE: render buffer role")?;
            if !matches!(name,"rgba"|"depth"|"faceIds"|"frontFragmentOpacity")||!selected.insert(name){return Err("E_TYPE: unique supported scene render buffers".into());}
        }
        if selected.is_empty(){return Err("E_TYPE: a render requires an actual output buffer".into());}
        if selected.contains("frontFragmentOpacity")&&view.get("mode").is_some_and(|mode|mode!="surface"){
            return Err("E_SCOPE: front material opacity requires a surface raster, not an inspection overlay".into());
        }
        let pixels=u64::from(extent[0]).checked_mul(u64::from(extent[1])).ok_or("E_LIMIT: scene raster extent")?;
        let projection_work=pixels.checked_mul(16).filter(|work|*work<=remaining/4).ok_or("E_RESOURCE_EXHAUSTED: scene raster projection work")?;
        let output_channels=selected.iter().try_fold(0u64,|size,role|
            size.checked_add(if *role=="frontFragmentOpacity"{1}else{4}).ok_or("E_LIMIT: admitted raster output roles"))?;
        let output_memory=pixels.checked_mul(output_channels).and_then(|bytes|bytes.checked_mul(40))
            .and_then(|bytes|bytes.checked_add(64<<10)).filter(|bytes|*bytes<=compute_memory/2).ok_or("E_RESOURCE_EXHAUSTED: scene raster native buffer projection")?;
        let decode_memory=compute_memory-output_memory;
        let mut render=crate::scene_asset::RenderBudget::default();render.resource_bytes=render.resource_bytes.min(usize::try_from(decode_memory/8)?);
        render.decoded_bytes=usize::try_from(decode_memory/2)?;render.vertices=render.vertices.min(usize::try_from(decode_memory/1024)?);
        render.triangles=render.triangles.min(usize::try_from(decode_memory/512)?);render.texture_pixels=render.texture_pixels.min(usize::try_from(decode_memory/64)?);
        render.nodes=render.nodes.min(usize::try_from(decode_memory/4096)?);render.fragment_work=remaining/2;
        let mut read_limits=budget.limits.clone();read_limits.memory_bytes=decode_memory/4;read_limits.output_bytes=read_limits.output_bytes.min(decode_memory/8);
        read_limits.read_bytes=read_limits.read_bytes.saturating_sub(budget.read_bytes);read_limits.work=remaining/4;
        let reads=RefCell::new(if let Some(shared)=budget.read_meter(){Budget::with_reads(read_limits,cancelled,shared)}else{Budget::new(read_limits,cancelled)});
        let resolve=|id:&str,maximum:usize,live:&AtomicBool|->Result<Vec<u8>>{
            if live.load(Ordering::Acquire){return Err("E_CANCELLED: scoped native scene texture read".into());}
            let mut reads=reads.borrow_mut();let record=source.record("objects",id,&mut reads)?.ok_or("E_UNAVAILABLE: actual scene texture resource")?;
            let info=&record["payload"];let bytes=info["size"].as_u64().ok_or("E_TYPE: texture byte extent")?;
            if bytes>maximum as u64{return Err("E_RESOURCE_EXHAUSTED: scoped texture byte extent".into());}
            crate::native_session::read_resource(source,info,0,bytes,&mut reads)
        };
        let mut scene_work=0;
        let collision=program.get("collisionGeometryInput").map(|_|->Result<&Value>{
            let role=operative::field(program,"collisionGeometryInput")?;
            q["inputs"].get(role).filter(|v|v.is_object()).or_else(||scene.pointer("/timeline/retainedExpressionPoseGeometry")
                .filter(|v|v.is_object())).ok_or_else(||"E_BINDING: required rendered collision geometry is absent".into())
        }).transpose()?;
        let raster=crate::scene_asset::rasterize_native_scene_bound(scene,view,extent[0],extent[1],&render,&resolve,cancelled,&mut scene_work,collision.map(|geometry|(geometry,&program["collisionPositionPolicy"])));
        let read_receipt=reads.borrow();budget.record_observed(read_receipt.work,read_receipt.read_bytes,read_receipt.read_meter().is_some())?;drop(read_receipt);
        budget.record_observed(scene_work,0,true)?;
        let raster=raster?;budget.charge(projection_work,0)?;
        let mut result=json!({"width":raster.width,"height":raster.height,"metadata":raster.metadata,"work":raster.work,"alpha":"straight","colorSpace":"srgb"});
        if selected.contains("rgba"){result["rgba"]=json!({"nativeBytes":raster.rgba});}
        if selected.contains("frontFragmentOpacity"){
            result["frontFragmentOpacity"]=json!({"bytes":{"nativeBytes":raster.front_fragment_opacity},"dtype":"u8",
                "shape":[raster.height,raster.width],"authority":"nearest-contributing-mesh-fragment-before-compositing",
                "uncovered":0});
        }
        if selected.contains("depth"){
            let mut bytes=Vec::new();bytes.try_reserve_exact(raster.depth.len().checked_mul(4).ok_or("E_LIMIT: depth bytes")?)?;
            for block in raster.depth.chunks(65536){budget.check()?;for value in block{bytes.extend_from_slice(&value.to_le_bytes());}}
            result["depth"]=json!({"bytes":{"nativeBytes":bytes},"dtype":"f32le","shape":[raster.height,raster.width]});
        }
        if selected.contains("faceIds"){
            let mut bytes=Vec::new();bytes.try_reserve_exact(raster.face_ids.len().checked_mul(4).ok_or("E_LIMIT: face ID bytes")?)?;
            for block in raster.face_ids.chunks(65536){budget.check()?;for value in block{bytes.extend_from_slice(&value.to_le_bytes());}}
            result["faceIds"]=json!({"bytes":{"nativeBytes":bytes},"dtype":"u32le","shape":[raster.height,raster.width]});
        }
        return Ok(result);
    }
    if q["kernel"]=="signal.program"{
        let value=crate::owned_signal::execute(program,&q["inputs"],&mut numeric,cancelled)?;
        return Ok(value);
    }
    if q["kernel"]=="mechanics.program"{
        if program["operation"]=="periodic-cycle-stage"&&task.is_none(){
            return Err("E_PERMISSION: a period replay frontier requires the authenticated native task journal".into());
        }
        let value=crate::owned_mechanics::execute(program,&q["inputs"],&mut numeric,cancelled)?;
        return Ok(value);
    }
    if q["kernel"]=="media.transport"{
        let value=crate::owned_transport::execute(program,&q["inputs"],&mut numeric,cancelled)?;
        return Ok(value);
    }
    if q["kernel"]=="media.inverse-transport"{
        return crate::owned_inverse_transport::execute(program,&q["inputs"],&mut numeric,cancelled);
    }
    if q["kernel"]=="geometry.ray-query"{
        let value=crate::native_geometry::execute(program,&q["inputs"],&mut numeric,cancelled)?;
        return Ok(value);
    }
    if matches!(q["kernel"].as_str(),Some("sequence.decode"|"sequence.encode")){
        if q["ownerNarrativeRepresentation"]==true{
            if q["kernel"]!="sequence.encode"||source.reader.manifest().manifest.profile!=Some(crate::neutral::identity::Profile::Executable(7))||
                acquisition_authorized||q["inputs"].get("controls").is_some(){
                return Err("E_PERMISSION: isolated actual Writer representation".into())
            }
            let literal=q["inputs"]["literal"].as_str().ok_or("E_TYPE: exact manuscript literal")?;
            if literal.is_empty()||q["inputs"]["literalSha256"]!=format!("{:x}",Sha256::digest(literal.as_bytes())){
                return Err("E_INTEGRITY: exact manuscript literal changed".into())
            }
            return crate::owned_decode::narrative_representation(program,literal,&parameters,&mut numeric,cancelled)
        }
        if q["ownerLiteraryObservation"]==true{
            if q["kernel"]!="sequence.decode"||source.reader.manifest().manifest.profile!=Some(crate::neutral::identity::Profile::Executable(7))||
                acquisition_authorized||q["inputs"].get("controls").is_some(){
                return Err("E_PERMISSION: isolated current Writing source observer".into());
            }
            let literal=q["inputs"]["literal"].as_str().ok_or("E_TYPE: exact literary literal")?;
            if literal.is_empty()||q["inputs"]["literalSha256"]!=format!("{:x}",Sha256::digest(literal.as_bytes())){
                return Err("E_INTEGRITY: exact literary literal changed".into());
            }
            return crate::owned_decode::observe_owner_literary_source(program,literal,&parameters,&mut numeric,cancelled);
        }
        if let Some(route)=q["inputs"]["controls"].get("textSpecialistRoute"){
            if q["kernel"]!="sequence.decode"||q["inputs"]["controls"].get("activeSpecialists").is_some(){return Err("E_TYPE: coherent acquired Writing route controls".into());}
            let (selected,mut receipt)=crate::native_session::text_specialists::writing_program(program,route,&mut numeric,cancelled)?;
            let mut value=crate::owned_decode::decode(&selected,&q["inputs"],&parameters,&mut numeric,cancelled)?;
            crate::native_session::text_specialists::mark_writing_execution(&mut receipt,&value);
            value["textSpecialistRouting"]=receipt;return Ok(value);
        }
        let graph_key=if q["kernel"]=="sequence.decode"{"forward"}else{"encoder"};
        let mut routed=None;let mut report=None;
        if let Some(active)=q["inputs"]["controls"].get("activeSpecialists"){
            let (graph,receipt)=owned_inference::route_specialists(program.get(graph_key).ok_or("E_MODEL: signed sequence specialist graph")?,active,&mut numeric,cancelled)?;
            let mut selected=Value::Object(program.as_object().ok_or("E_MODEL: signed sequence program")?.iter()
                .filter(|(name,_)|name.as_str()!=graph_key).map(|(name,value)|(name.clone(),value.clone())).collect());
            selected[graph_key]=graph;routed=Some(selected);report=Some(receipt);
        }
        let selected=routed.as_ref().unwrap_or(program);
        let mut value=if q["kernel"]=="sequence.decode"{crate::owned_decode::decode(selected,&q["inputs"],&parameters,&mut numeric,cancelled)?}
            else{crate::owned_decode::encode(selected,&q["inputs"],&parameters,&mut numeric,cancelled)?};
        if let Some(receipt)=report{value["specialistRouting"]=receipt;}
        return Ok(value);
    }
    if matches!(q["kernel"].as_str(),Some("media.encode"|"media.decode")){
        if q["kernel"]=="media.encode"&&program["schema"]=="asterion.planar-phase-acquisition-kernel/1"{
            return match program["layout"].as_str(){
                Some("animation-phase-latent-moments")=>crate::owned_animation_phase_acquisition::summarize(
                    &q["inputs"]["latent"],program,&mut numeric,cancelled),
                Some("animation-phase-harmonic-fit")=>crate::owned_animation_phase_acquisition::fit(
                    &q["inputs"]["observations"],program,&mut numeric,cancelled),
                _=>Err("E_UNSUPPORTED: actual E04 phase acquisition operation".into()),
            };
        }
        if q["kernel"]=="media.encode"&&program["schema"]=="asterion.planar-phase-production-observer-kernel/1"
            &&program["layout"]=="animation-phase-production-ab"{
            return crate::owned_animation_phase_adjudication::compare(program,&q["inputs"],&mut numeric,cancelled);
        }
        if q["kernel"]=="media.encode"&&program["schema"]=="asterion.planar-learned-subframe-kernel/1"{
            return match program["layout"].as_str(){
                Some("animation-phase-subframe-noise")=>crate::owned_animation_subframe::interpolate_noise(
                    program,&q["inputs"],&mut numeric,cancelled),
                Some("animation-phase-subframe-frame")=>crate::owned_animation_subframe::render_frame(
                    program,&q["inputs"],&mut numeric,cancelled),
                Some("animation-phase-subframe-observe")=>crate::owned_animation_subframe::observe(
                    program,&q["inputs"],&mut numeric,cancelled),
                Some("animation-phase-subframe-anchors")=>crate::owned_animation_subframe::observe_boundary(
                    program,&q["inputs"],&mut numeric,cancelled),
                Some("animation-phase-subframe-interior")=>crate::owned_animation_subframe::observe_interior(
                    program,&q["inputs"],&mut numeric,cancelled),
                _=>Err("E_UNSUPPORTED: native learned subframe numerical instrument".into()),
            };
        }
        if q["kernel"]=="media.encode"&&program["layout"]=="animation-editable-vector"{
            return crate::owned_animation_vector::run(program,&q["inputs"],&mut numeric,cancelled);
        }
        if q["kernel"]=="media.encode"&&program["layout"]=="native-illustration"{
            if program["format"]!="png"{return Err("E_UNSUPPORTED: native illustration export format".into());}
            let port=program["input"].as_str().unwrap_or("illustration");let native=&q["inputs"][port];
            let extent=program.get("extent").filter(|v|!v.is_null()).map(|v|serde_json::from_value::<[u32;2]>(v.clone())).transpose()?;
            let mut read_limits=budget.limits.clone();read_limits.work=remaining/3;read_limits.read_bytes=read_limits.read_bytes.saturating_sub(budget.read_bytes);
            let reads=RefCell::new(if let Some(shared)=budget.read_meter(){Budget::with_reads(read_limits,cancelled,shared)}else{Budget::new(read_limits,cancelled)});
            let read=|id:&str,maximum:usize,c:&AtomicBool|->Result<Vec<u8>>{
                if c.load(Ordering::Acquire){return Err("E_CANCELLED: illustration input".into());}
                let mut reads=reads.borrow_mut();
                reads.with_memory_cap(maximum as u64,|reads|{
                    let record=source.record("objects",id,reads)?.ok_or("E_UNAVAILABLE: owned illustration layer")?;
                    let resource=&record["payload"];let size=resource["size"].as_u64().ok_or("E_TYPE: layer byte size")?;
                    // read_resource accounts for the payload itself. Keep
                    // the still-live enclosing record's other bytes separate.
                    let record_bytes=crate::native_program::value_bytes(&record,reads.limits.memory_bytes,0)?;
                    let payload_bytes=crate::native_program::value_bytes(resource,reads.limits.memory_bytes,0)?;
                    let available=reads.limits.memory_bytes.checked_sub(record_bytes.saturating_sub(payload_bytes))
                        .ok_or("E_RESOURCE_EXHAUSTED: illustration resource descriptor memory")?;
                    reads.with_memory_cap(available,|reads|crate::native_session::read_resource(source,resource,0,size,reads))
                })
            };
            let image_size=crate::native_program::value_bytes(native,budget.limits.memory_bytes,0)?;
            let available=compute_memory.checked_sub(image_size).ok_or("E_RESOURCE_EXHAUSTED: illustration source state")?;
            let mut work=0;
            let image=crate::neutral_view::rasterize_illustration_observed(native,extent,&read,cancelled,available,remaining/3,&mut work);
            let read_receipt=reads.borrow();budget.record_observed(read_receipt.work,read_receipt.read_bytes,read_receipt.read_meter().is_some())?;drop(read_receipt);
            budget.record_observed(work,0,true)?;
            let(image,_peak)=image?;
            let mut bytes=Vec::new();
            use image::ImageEncoder;
            struct Output<'a>{bytes:&'a mut Vec<u8>,maximum:usize,cancel:&'a AtomicBool}
            impl std::io::Write for Output<'_>{
                fn write(&mut self,chunk:&[u8])->std::io::Result<usize>{
                    if self.cancel.load(Ordering::Acquire){return Err(std::io::Error::other("E_CANCELLED: raster encoding"));}
                    if self.bytes.len().checked_add(chunk.len()).is_none_or(|length|length>self.maximum){return Err(std::io::Error::other("E_RESOURCE_EXHAUSTED: raster encoded output"));}
                    self.bytes.extend_from_slice(chunk);Ok(chunk.len())
                }
                fn flush(&mut self)->std::io::Result<()>{Ok(())}
            }
            let pixels=image.as_raw().len() as u64;let maximum=available.checked_sub(pixels.checked_mul(3).ok_or("E_LIMIT: PNG encoder scratch")?).ok_or("E_RESOURCE_EXHAUSTED: PNG encoder buffers")?;
            budget.charge(pixels.saturating_mul(8),0)?;
            image::codecs::png::PngEncoder::new(Output{bytes:&mut bytes,maximum:usize::try_from(maximum/64)?,cancel:cancelled})
                .write_image(image.as_raw(),image.width(),image.height(),image::ExtendedColorType::Rgba8)?;
            let value=json!({"sha256":format!("{:x}",Sha256::digest(&bytes)),"mime":"image/png","bytes":{"nativeBytes":bytes},"format":"png"});
            return Ok(value);
        }
        let value=if q["kernel"]=="media.encode"{crate::owned_codec::encode(program,&q["inputs"],&mut numeric,cancelled)?}
            else{crate::owned_codec::decode(program,&q["inputs"],&mut numeric,cancelled)?};
        return Ok(value);
    }
    let input=if q["inputs"]["tensors"].is_object(){&q["inputs"]["tensors"]}else{&q["inputs"]};
    let input=input.as_object().ok_or("E_TYPE: native tensor inputs")?;
    let input_bytes=input.values().try_fold(0u64,|sum,value|->Result<u64>{
        let dimensions=shape(&value["shape"])?;let extent=dimensions.into_iter().try_fold(1u64,|size,axis|size.checked_mul(axis as u64).ok_or("E_LIMIT: input tensor shape"))?;
        sum.checked_add(extent.checked_mul(4).ok_or("E_LIMIT: input tensor bytes")?).ok_or_else(||"E_LIMIT: input tensor allocation".into())
    })?;
    // The originals remain live while execute() makes its independently
    // accounted graph values. Admission precedes tensor allocation.
    numeric.reserve(input_bytes)?;
    let signatures=if q["kernel"]=="tensor.flow"{&program["field"]["inputs"]}else{&program["inputs"]};
    let inputs=input.iter().map(|(k,v)|Ok((k.clone(),tensor_for(v,&signatures[k])?))).collect::<Result<BTreeMap<_,_>>>()?;
    let mut specialist_routing=Value::Null;
    let result=match operative::field(q,"kernel")?{
        "tensor.program"=>{
            let routed=if let Some(active)=q["inputs"]["controls"].get("activeSpecialists"){
                let (graph,report)=owned_inference::route_specialists(program,active,&mut numeric,cancelled)?;
                specialist_routing=report;Some(graph)
            }else{None};
            owned_inference::execute(routed.as_ref().unwrap_or(program),&inputs,&parameters,&mut numeric,cancelled)?
        },
        "tensor.flow"=>{
            // The field's topology and names are bound in the owned object.
            // Heun is a generic numeric integrator, not a domain generator.
            let field=program.get("field").ok_or("E_TYPE: owned flow field")?;
            // Construct a single sparse route before warm-weight selection
            // and before Heun begins; every velocity call uses this exact
            // reduced topology. Inactive descriptors never reach a reader.
            let routed=if let Some(active)=q["inputs"]["controls"].get("activeSpecialists"){
                let (graph,report)=owned_inference::route_specialists(field,active,&mut numeric,cancelled)?;
                specialist_routing=report;Some(graph)
            }else{None};
            let field=routed.as_ref().unwrap_or(field);
            let plan=&program["integration"];
            let state_name=operative::field(plan,"state")?;let time_name=operative::field(plan,"time")?;
            let velocity_name=operative::field(plan,"velocity")?;
            let original=inputs.get(state_name).ok_or("E_TYPE: initial native state")?;
             let steps=usize::try_from(q["inputs"]["controls"]["steps"].as_u64().or_else(||plan["steps"].as_u64()).ok_or("E_TYPE: integration steps")?)?;
            if steps==0||steps as u64>plan["maximumSteps"].as_u64().ok_or("E_TYPE: integration limit")?{return Err("E_RESOURCE_EXHAUSTED: integration steps".into());}
            let time_shape=shape(&plan["timeShape"])?;let time_extent=time_shape.iter().try_fold(1usize,|a,n|a.checked_mul(*n).ok_or("E_LIMIT: time extent"))?;
            // Every page is an independently encoded portion of one native
            // scene. Combine velocities at the same latent/time, not pixels
            // from unrelated independent renders or oversized context tensors.
            let mut artwork_contexts=Vec::new();
            let animation_pages=q["inputs"]["controls"].get("animationContexts");
            let artwork_pages=q["inputs"]["controls"].get("artworkContexts");
            if animation_pages.is_some()&&artwork_pages.is_some(){return Err("E_TYPE: select one native visual page family".into());}
            if let Some(raw)=animation_pages.or(artwork_pages){
                let profile=source.reader.manifest().manifest.profile;
                if if animation_pages.is_some(){profile!=Some(crate::neutral::identity::Profile::Executable(4))}else{!matches!(profile,Some(crate::neutral::identity::Profile::Executable(1|2)))}{
                    return Err("E_SCOPE: paged artwork context requires a signed image executable".into());
                }
                let expected_native=inputs.get("native").ok_or("E_TYPE: artwork native context")?;
                let expected_mask=inputs.get("native_mask").ok_or("E_TYPE: artwork native mask")?;
                for page in raw.as_array().ok_or("E_TYPE: artwork context pages")?{
                    numeric.charge(1,cancelled)?;
                    if page.as_object().is_none_or(|v|v.len()!=2)||page["native"]["shape"]!=json!(expected_native.shape)||
                        page["native_mask"]["shape"]!=json!(expected_mask.shape){return Err("E_SHAPE: artwork context page".into())}
                    numeric.reserve(expected_native.bytes()?.checked_add(expected_mask.bytes()?).ok_or("E_LIMIT: artwork context memory")?)?;
                    let native=tensor_for(&page["native"],&signatures["native"])?;
                    let mask=tensor_for(&page["native_mask"],&signatures["native_mask"])?;
                    if mask.values.iter().any(|v|*v!=0.&&*v!=1.){return Err("E_NUMERIC: artwork context mask".into())}
                    artwork_contexts.push((native,mask));
                }
            }
            let scoped_blends=if let Some(raw)=q["inputs"]["controls"].get("artworkContextWeights"){
                if animation_pages.is_some()||artwork_pages.is_none()||!matches!(source.reader.manifest().manifest.profile,Some(crate::neutral::identity::Profile::Executable(1|2)))||original.shape.len()!=4||original.shape[0]!=1{
                    return Err("E_SCOPE: actual scoped Artwork context".into());
                }
                let plane=original.shape[2].checked_mul(original.shape[3]).filter(|v|*v>0).ok_or("E_LIMIT: actual scoped Artwork plane")?;
                let rows=raw["pages"].as_array().filter(|v|v.len()==artwork_contexts.len()).ok_or("E_SHAPE: actual scoped Artwork page roster")?;
                let masks=raw["masks"].as_array().ok_or("E_SHAPE: actual distinct Artwork appearance apertures")?;
                let bytes=(plane as u64).checked_mul(4).ok_or("E_LIMIT: actual scoped Artwork page weight memory")?;
                numeric.reserve(bytes)?;let mut mass=vec![1f32;plane];let mut result=Vec::<Option<Vec<f32>>>::new();let mut seen_scoped=false;
                for row in rows{
                    numeric.charge(plane as u64*8+1,cancelled)?;
                    if row.is_null(){
                        if seen_scoped{return Err("E_SCOPE: global Artwork pages precede local appearance pages".into());}
                        for value in &mut mass{*value+=1.;}result.push(None);
                    }else{
                        seen_scoped=true;
                        let index=usize::try_from(row.as_u64().ok_or("E_TYPE: actual scoped Artwork aperture index")?)?;
                        let actual=masks.get(index).and_then(Value::as_array).filter(|v|v.len()==plane).ok_or("E_SHAPE: actual scoped Artwork page weight")?;
                        numeric.reserve(bytes)?;let mut weights=Vec::with_capacity(plane);
                        for (i,v) in actual.iter().enumerate(){
                            let support=v.as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v)).ok_or("E_NUMERIC: actual scoped Artwork appearance support")? as f32;
                            mass[i]+=support;weights.push(support/mass[i]);
                        }
                        result.push(Some(weights));
                    }
                }
                numeric.release(bytes);Some(result)
            }else{None};
            let global_source=if let Some(row)=q["inputs"]["controls"].get("artworkGlobalSource"){
                if !matches!(source.reader.manifest().manifest.profile,Some(crate::neutral::identity::Profile::Executable(1|2))){
                    return Err("E_SCOPE: wider source context belongs to Artwork".into());
                }
                let local=inputs.get("source").ok_or("E_TYPE: wider Artwork context requires actual local source")?;
                let weight=q["inputs"]["controls"]["artworkGlobalWeight"].as_f64().filter(|v|*v>0.&&*v<=1.&&v.is_finite())
                    .ok_or("E_RANGE: Artwork global context weight")? as f32;
                numeric.reserve(local.bytes()?)?;
                let global=tensor_for(row,&signatures["source"])?;
                if global.shape!=local.shape{return Err("E_SHAPE: wider Artwork native source".into());}
                Some((global,weight))
            }else{
                if q["inputs"]["controls"].get("artworkGlobalWeight").is_some(){return Err("E_TYPE: Artwork global weight has no actual view".into());}
                None
            };
            let global_frame=q["inputs"]["controls"].get("artworkGlobalFrame").map(owned_inference::artwork_frame::ArtworkFieldFrame::parse).transpose()?;
            if global_frame.is_some()&&global_source.is_none(){return Err("E_TYPE: wider Artwork frame without a source view".into());}
            // Exact velocity observation for one global Artwork lattice
            // stage. The caller integrates all intersecting signed field
            // windows together; this is not a completed local flow result.
            let artwork_probe=q["inputs"]["controls"]["artworkVelocityProbe"]==true;
            let artwork_source_probe=q["inputs"]["controls"]["artworkSourceVelocityProbe"]==true;
            if q["inputs"]["controls"].get("artworkSourceVelocityProbe").is_some()&&(!artwork_source_probe||!artwork_probe||
                !inputs.contains_key("source")||global_source.is_some()){
                return Err("E_SCOPE: exact signed Artwork source-state probe".into());
            }
            let animation_probe=q["inputs"]["controls"]["animationVelocityProbe"]==true;
            if artwork_probe&&animation_probe{return Err("E_TYPE: separate field probe families".into());}
            if animation_probe&&(source.reader.manifest().manifest.profile!=Some(crate::neutral::identity::Profile::Executable(4))||inputs.contains_key("source")||global_source.is_some()){
                return Err("E_SCOPE: Animation detail velocity requires the signed unconditional temporal field".into());}
            let velocity_probe=artwork_probe||animation_probe;
            if !velocity_probe||artwork_probe&&!artwork_contexts.is_empty(){
                parameters.enable_flow_cache(field,original,input_bytes,&mut numeric,cancelled)?;
            }
            if artwork_probe&&(!matches!(source.reader.manifest().manifest.profile,Some(crate::neutral::identity::Profile::Executable(1|2)))||
                inputs.contains_key("source")!=artwork_source_probe||global_source.is_some()){
                return Err("E_SCOPE: shared Artwork velocity requires the exact signed conditional or unconditional field".into());
            }
            let calculate=|state:&Tensor,time:f32,b:&mut owned_inference::Budget|->Result<Tensor>{
                let scratch=input_bytes.checked_add(state.bytes()?).and_then(|bytes|bytes.checked_add((time_extent as u64).checked_mul(4)?)).ok_or("E_LIMIT: flow native argument scratch")?;
                b.reserve(scratch)?;
                let result=(||{
                    let mut arguments=inputs.clone();arguments.insert(state_name.into(),state.clone());
                    arguments.insert(time_name.into(),Tensor::new(time_shape.clone(),vec![time;time_extent])?);
                    let mut combined=owned_inference::execute(field,&arguments,&parameters,b,cancelled)?.remove(velocity_name).ok_or("E_TYPE: field velocity output")?;
                    if !artwork_contexts.is_empty(){
                        let amount=combined.bytes()?;
                        b.reserve(amount)?;
                        let result:Result<()>=(||{
                            for (index,(native,mask)) in artwork_contexts.iter().enumerate(){
                                arguments.insert("native".into(),native.clone());arguments.insert("native_mask".into(),mask.clone());
                                let next=owned_inference::execute(field,&arguments,&parameters,b,cancelled)?.remove(velocity_name).ok_or("E_TYPE: artwork page velocity")?;
                                if next.shape!=combined.shape{return Err("E_SHAPE: artwork page velocity".into());}
                                b.charge(combined.values.len()as u64*4,cancelled)?;
                                let count=(index+2) as f32;
                                let weights=scoped_blends.as_ref().and_then(|v|v[index].as_ref());
                                for (i,(a,z)) in combined.values.iter_mut().zip(next.values).enumerate(){
                                    if let Some(weights)=weights{let weight=weights[i%weights.len()];if weight!=0.{*a+=(z-*a)*weight;}}
                                    else{*a+=(z-*a)/count;}
                                }
                            }
                            Ok(())
                        })();b.release(amount);result?;
                    }
                    if let Some((global,weight))=&global_source{
                        let amount=combined.bytes()?;b.reserve(amount)?;
                        let evaluated=(||->Result<()>{
                            arguments.insert("native".into(),inputs.get("native").ok_or("E_TYPE: Artwork native context")?.clone());
                            arguments.insert("native_mask".into(),inputs.get("native_mask").ok_or("E_TYPE: Artwork native mask")?.clone());
                            arguments.insert("source".into(),global.clone());
                            if let Some(frame)=&global_frame{
                                // Replacing a retained argument briefly needs both arrays.
                                let bytes=state.bytes()?;b.reserve(bytes)?;
                                let projected=frame.wider_state(state,global,time,b,cancelled);
                                b.release(bytes);arguments.insert(state_name.into(),projected?);
                            }
                            let next=owned_inference::execute(field,&arguments,&parameters,b,cancelled)?.remove(velocity_name)
                                .ok_or("E_TYPE: wider Artwork velocity")?;
                            if next.shape!=combined.shape{return Err("E_SHAPE: wider Artwork velocity".into());}
                            b.charge(combined.values.len()as u64*4,cancelled)?;
                            if let Some(frame)=&global_frame{frame.merge_velocity(&mut combined,&next,*weight,b,cancelled)?;}
                            else{for (a,z) in combined.values.iter_mut().zip(next.values){*a+= (z-*a)**weight;}}
                            Ok(())
                        })();b.release(amount);evaluated?;
                    }
                    Ok(combined)
                })();b.release(scratch);result
            };
            let spill=if !velocity_probe||artwork_probe{
                if let Some(storage)=parameters.inference_storage(){if owned_inference::flow_needs_spill(field,original,&mut numeric,cancelled)?{Some(storage)}else{None}}else{None}
            }else{None};
            let output=if velocity_probe{
                let time=inputs.get(time_name).ok_or("E_TYPE: exact lattice integration time")?;
                let t=*time.values.first().filter(|v|v.is_finite()&&(0.0..=1.0).contains(*v)).ok_or("E_RANGE: lattice field time")?;
                if time.values.iter().any(|v|*v!=t){return Err("E_SHAPE: synchronous lattice field time".into());}
                if artwork_probe{
                    if let Some(storage)=spill{
                        // Keep the actual field inputs, authenticated weights
                        // and requested subject-page blend together throughout
                        // the one source-free lattice observation.
                        owned_inference::probe_paged_artwork_scoped(storage,field,&inputs,&parameters,state_name,time_name,velocity_name,&time_shape,t,&artwork_contexts,scoped_blends.as_deref(),&mut numeric,cancelled)?
                    }else{calculate(original,t,&mut numeric)?}
                }else{calculate(original,t,&mut numeric)?}
            }else if let Some(storage)=spill{
                if matches!(source.reader.manifest().manifest.profile,Some(crate::neutral::identity::Profile::Executable(1|2)))||!artwork_contexts.is_empty(){
                    owned_inference::integrate_paged_artwork_scoped(storage,field,&inputs,&parameters,state_name,time_name,velocity_name,&time_shape,steps,&artwork_contexts,scoped_blends.as_deref(),global_source.as_ref().map(|(v,g)|(v,*g)),global_frame.as_ref(),&mut numeric,cancelled)?
                }else{owned_inference::integrate_paged(storage,field,&inputs,&parameters,state_name,time_name,velocity_name,&time_shape,steps,&mut numeric,cancelled)?}
            }else{
                if numeric.live_bytes.checked_add(original.bytes()?).is_none_or(|bytes|bytes>numeric.max_bytes){return Err("E_RESOURCE_EXHAUSTED: initial flow state copy".into());}
                let state=original.clone();
                owned_inference::integrate(state,steps,&mut numeric,cancelled,calculate)?};
            parameters.clear_flow_cache(&mut numeric);
            BTreeMap::from([(operative::field(plan,"output")?.to_owned(),output)])
        }
        _=>return Err("E_UNSUPPORTED: generic native kernel".into()),
    };
    let result_bytes=result.values().try_fold(0u64,|sum,tensor|->Result<u64>{sum.checked_add(tensor.bytes()?).ok_or_else(||"E_LIMIT: owned result tensor memory".into())})?;
    numeric.reserve(result_bytes)?;
    let projected=result_bytes.checked_mul(16).and_then(|bytes|bytes.checked_add((result.len()as u64).checked_mul(8192)?)).ok_or("E_LIMIT: typed tensor output projection")?;
    numeric.reserve(projected)?;
    let outputs=result.into_iter().map(|(name,t)|(name,json!({"shape":t.shape,"values":t.values,"dtype":"float32"}))).collect::<serde_json::Map<_,_>>();
    let mut value=json!({"outputs":outputs,"program":program_id,"namespace":source.namespace(),"revision":source.revision(),
        "numericPolicy":program.get("numerical_policy").or_else(||program.get("numericalPolicy")),"work":numeric.work,"peakBytes":numeric.peak_bytes,"inferenceScratch":scratch.as_ref().map(|s|{let(hits,bytes)=s.retained_weight_hits();json!({"writtenBytes":s.written(),"private":true,"canonicalWrite":false,"sessionRetainedWeightHits":hits,"avoidedParameterImportBytes":bytes})}),"dispatch":numeric.acceleration.receipt()});
    if !specialist_routing.is_null(){value["specialistRouting"]=specialist_routing;}
    if q["kernel"]=="tensor.flow"&&matches!(source.reader.manifest().manifest.profile,Some(crate::neutral::identity::Profile::Executable(1|2))){
        value["artworkParameterCacheHits"]=json!(parameters.cache_hits.get());
        if q["inputs"]["controls"]["artworkVelocityProbe"]==true{value["artworkVelocityProbe"]=json!(true);}
        if q["inputs"]["controls"]["artworkSourceVelocityProbe"]==true{value["artworkSourceVelocityProbe"]=json!(true);}
    }
    if q["kernel"]=="tensor.flow"&&q["inputs"]["controls"].get("artworkContextWeights").is_some(){
        value["artworkScopedContextExecuted"]=json!("asterion.artwork-local-appearance-pages/1");
    }
    if q["kernel"]=="tensor.flow"&&q["inputs"]["controls"].get("artworkGlobalFrame").is_some(){
        value["artworkGlobalFrameExecuted"]=json!(true);
        if q["inputs"]["controls"]["artworkGlobalFrame"]["schema"]=="asterion.artwork-field-frame/2"{value["artworkGlobalBandExecuted"]=json!(owned_inference::artwork_frame::BAND);}
    }
    if q["kernel"]=="tensor.flow"&&source.reader.manifest().manifest.profile==Some(crate::neutral::identity::Profile::Executable(4))&&q["inputs"]["controls"]["animationVelocityProbe"]==true{value["animationVelocityProbe"]=json!(true);}
    Ok(value)
    })();
    // Revocation prevents publication, not accounting for a child that already executed.
    let observed_reads=if let Some(spill)=&scratch{spill.reads().used()}else{parameters.read_bytes.get()};
    budget.record_observed(numeric.work,observed_reads,parameters.reads.is_some())?;
    if let Some(spill)=&scratch{
        budget.output_bytes=budget.output_bytes.checked_add(spill.written()).filter(|n|*n<=budget.limits.output_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: cumulative inference scratch writes")?;
    }
    let output=outcome?;
    budget.output(&output)?;
    Ok(output)
}

#[cfg(test)]
mod boundary_tests{
    use super::*;
    #[test]fn compact_full_image_retains_every_native_f32_bit()->Result<()>{
        let values=(0..4*512*512).map(|i|if i==0{-0.0f32}else{(i%2049)as f32/1024.-1.}).collect::<Vec<_>>();
        let scalar=json!({"shape":[1,4,512,512],"dtype":"f32le","values":values});
        let packed=compact_f32_source(&scalar)?;
        assert!(crate::native_program::value_bytes(&packed,1<<30,0)?<crate::native_program::value_bytes(&scalar,1<<30,0)?/2);
        let old=tensor_for(&scalar,&Value::Null)?;let new=tensor_for(&packed,&Value::Null)?;
        assert_eq!(old.shape,new.shape);assert!(old.values.iter().zip(new.values).all(|(a,b)|a.to_bits()==b.to_bits()));
        let mut bad=packed;bad["values"]=json!([0]);assert!(tensor_for(&bad,&Value::Null).is_err());Ok(())
    }

    #[test]
    fn declared_native_types_cannot_silently_enter_f32_kernel()->Result<()>{
        assert!(tensor(&json!({"shape":[1],"values":[9_007_199_254_740_993u64],"dtype":"uint64"})).is_err());
        assert!(tensor(&json!({"shape":[1],"values":[1.0000000000000002f64],"dtype":"float64"})).is_err());
        let value=tensor(&json!({"shape":[1],"bytes":{"nativeBytes":1.25f32.to_le_bytes()},"dtype":"f32le"}))?;
        assert_eq!(value.values,vec![1.25]);
        assert!(tensor(&json!({"shape":[2],"bytes":{"nativeBytes":1.25f32.to_le_bytes()},"dtype":"f32le"})).is_err());
        let declared=json!({"conversion":{"from":["float64"],"to":"f32","rounding":"nearest-even","purpose":"derived-conditioning"}});
        let original=json!({"shape":[1],"values":[1.0000000000000002f64],"dtype":"float64"});
        assert_eq!(tensor_for(&original,&declared)?.values,vec![1.0]);assert_eq!(original["values"][0],1.0000000000000002f64);
        let lexical=json!({"conversion":{"from":["uint64"],"to":"f32","rounding":"exact","purpose":"lossless-integer-index"}});
        assert!(tensor_for(&json!({"shape":[1],"values":[16_777_217u64],"dtype":"uint64"}),&lexical).is_err());
        assert_eq!(tensor_for(&json!({"shape":[1],"values":[16_777_216u64],"dtype":"uint64"}),&lexical)?.values,vec![16_777_216.0]);
        Ok(())
    }
}
