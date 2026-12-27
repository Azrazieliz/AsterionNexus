//! Private, bounded inference graphs. The external Tensor ABI is unchanged:
//! materialize only the requested final outputs, after admitting them. All
//! intermediate and immutable parameter pages remain inside a host capability.
use super::*;
use crate::owned_training::{CheckpointStorage,paged as primitive_pages,ordered::Stream};
use std::collections::BTreeSet;
type Rows=serde_json::Map<String,Value>;
type Records=BTreeMap<String,Value>;
fn field<'a>(v:&'a Value,k:&str)->Result<&'a str>{v[k].as_str().ok_or_else(||format!("E_MODEL: inference {k}").into())}
fn bytes(shape:&[usize],width:u64)->Result<u64>{(extent(shape)?as u64).checked_mul(width).ok_or_else(||"E_LIMIT: paged inference extent".into())}
fn metadata(v:&Value,b:&Budget)->Result<u64>{crate::native_program::value_bytes(v,b.max_bytes,0)?.checked_add(512).ok_or_else(||"E_LIMIT: inference record metadata".into())}
fn put(records:&mut Records,name:String,record:Value,b:&mut Budget)->Result<()>{
    b.reserve(metadata(&record,b)?)?;if let Some(old)=records.insert(name,record){b.release(metadata(&old,b)?);}Ok(())
}
fn remove(records:&mut Records,name:&str,b:&mut Budget)->Result<()>{
    if let Some(old)=records.remove(name){b.release(metadata(&old,b)?);}Ok(())
}
fn references(nodes:&[Value],outputs:&Rows)->Result<BTreeMap<String,usize>>{
    let mut result=BTreeMap::new();
    for node in nodes{for name in graph_inputs(node)?{let n=result.entry(name.to_owned()).or_insert(0usize);*n=n.checked_add(1).ok_or("E_LIMIT: graph references")?;}}
    for v in outputs.values(){let name=v.as_str().ok_or("E_MODEL: output edge")?;let n=result.entry(name.to_owned()).or_insert(0usize);*n=n.checked_add(1).ok_or("E_LIMIT: output references")?;}
    Ok(result)
}
fn topology(program:&Value)->Result<(&[Value],&Rows,&Rows,&Rows)>{
    if program["version"]!=1||program["origin"]!="asterion-developed"{return Err("E_MODEL: unowned or unsupported program".into());}
    Ok((program["nodes"].as_array().ok_or("E_MODEL: program nodes")?,
        program["inputs"].as_object().ok_or("E_MODEL: input signatures")?,
        program["parameters"].as_object().ok_or("E_MODEL: parameter descriptors")?,
        program["outputs"].as_object().ok_or("E_MODEL: output signatures")?))
}
/// Conservative last-use simulation, including a complete active operator's
/// arrays and the independent reference workspace. It does not sum every
/// parameter in a sequential graph as if all were simultaneously resident.
pub(super) struct RouteResources{pub resident_bytes:u64,pub record_peak_bytes:u64,pub one_field_write_bytes:u64}
pub(super) fn needed_bytes(program:&Value,b:&mut Budget,c:&AtomicBool)->Result<u64>{Ok(route_resources(program,b,c)?.resident_bytes)}
/// Same shape-only liveness traversal, with actual logical record storage
/// and one field's writes. Values omit pinned other-page records,
/// asynchronous workspace, physical cache overhead and Heun integration.
pub(super) fn route_resources(program:&Value,b:&mut Budget,c:&AtomicBool)->Result<RouteResources>{
    let(nodes,inputs,parameters,outputs)=topology(program)?;
    let base=b.live_bytes;
    b.with_live_scope(|b|{
        let mut ready=ReadyGraph::new(nodes,inputs,parameters,b,c)?;
        let mut refs=references(nodes,outputs)?;let mut live=BTreeMap::<String,u64>::new();let mut total=0u64;let mut peak=0u64;
        b.reserve(((nodes.len()+inputs.len()+parameters.len())as u64).checked_mul(192).ok_or("E_LIMIT: inference liveness index")?)?;
        for(name,v)in inputs{let n=bytes(&integers(&v["shape"])?,4)?;total=total.checked_add(n).ok_or("E_LIMIT: inference inputs")?;live.insert(name.clone(),n);}
        peak=peak.max(total);let mut record_peak=total;let mut written=total;
        while let Some(idx)=ready.candidates().first().copied(){
            let node=&nodes[idx];let id=field(node,"id")?;let ns=graph_inputs(node)?;let mut operands=0u64;
            for name in &ns{
                b.charge(1,c)?;
                if !live.contains_key(*name){
                    let d=parameters.get(*name).ok_or("E_MODEL: inference parameter edge")?;
                    let n=bytes(&integers(&d["shape"])?,4)?;total=total.checked_add(n).ok_or("E_LIMIT: inference parameter residency")?;
                    written=written.checked_add(n).ok_or("E_LIMIT: actual field parameter writes")?;live.insert((*name).to_owned(),n);
                }
                operands=operands.checked_add(live[*name]).ok_or("E_LIMIT: inference operand estimate")?;
            }
            let out=bytes(&integers(&node["shape"])?,4)?;
            peak=peak.max(total.checked_add(operands.checked_mul(3).ok_or("E_LIMIT: inference operand workspace")?).and_then(|n|n.checked_add(out.checked_mul(4)?)).ok_or("E_LIMIT: inference primitive peak")?);
            total=total.checked_add(out).ok_or("E_LIMIT: inference output residency")?;
            record_peak=record_peak.max(total);written=written.checked_add(out).ok_or("E_LIMIT: actual field node writes")?;live.insert(id.to_owned(),out);
            for name in ns{let n=refs.get_mut(name).ok_or("E_INVARIANT: graph reference")?;*n=n.checked_sub(1).ok_or("E_INVARIANT: graph reference underflow")?;
                if *n==0{total=total.checked_sub(live.remove(name).ok_or("E_INVARIANT: graph liveness")?).ok_or("E_INVARIANT: graph residency")?;}}
            if !refs.contains_key(id){total=total.checked_sub(live.remove(id).ok_or("E_INVARIANT: unused graph result")?).ok_or("E_INVARIANT: graph residency")?;}
            ready.complete(idx)?;
        }
        ready.finish()?;
        let resident_bytes=peak.checked_add(4<<20).and_then(|n|n.checked_add(b.live_bytes-base)).ok_or("E_LIMIT: inference resident requirement")?;
        Ok(RouteResources{resident_bytes,record_peak_bytes:record_peak,one_field_write_bytes:written})
    })
}
pub(super) fn needs_spill(program:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    Ok(needed_bytes(program,b,c)?>b.max_bytes.saturating_sub(b.live_bytes))
}
fn ensure(store:&dyn CheckpointStorage,name:&str,records:&mut Records,parameters:&Rows,source:&dyn ParameterSource,cached:&Records,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if records.contains_key(name){return Ok(());}
    let descriptor=parameters.get(name).ok_or("E_MODEL: unavailable paged edge")?;
    let record=if let Some(row)=cached.get(name){
        if row["sha256"]!=descriptor["sha256"]||row["bytes"]!=descriptor["bytes"]{return Err("E_INTEGRITY: retained Artwork parameter descriptor".into());}
        b.acceleration.record_paged("immutable-parameter","artwork-cache-hit");
        row.clone()
    }else{b.with_live_scope(|b|store.import_parameter(source,name,descriptor,b,c))?};
    if integers(&record["shape"])?!=integers(&descriptor["shape"])?{return Err("E_INTEGRITY: paged parameter shape".into());}
    put(records,name.to_owned(),record,b)
}
fn node_need(node:&Value,names:&[&str],records:&Records,parameters:&Rows)->Result<u64>{
    let mut amount=bytes(&integers(&node["shape"])?,16)?;
    for name in names{let v=records.get(*name).or_else(||parameters.get(*name)).ok_or("E_MODEL: paged operand descriptor")?;
        amount=amount.checked_add(bytes(&integers(&v["shape"])?,12)?).ok_or("E_LIMIT: resident inference operand grant")?;}
    amount.checked_add(2<<20).ok_or_else(||"E_LIMIT: resident inference workspace".into())
}
fn load(store:&dyn CheckpointStorage,r:&Value,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    let shape=integers(&r["shape"])?;b.reserve(bytes(&shape,4)?.checked_add(512).ok_or("E_LIMIT: resident paged edge")?)?;
    let t=store.load_f32(r,b,c)?;if t.shape!=shape{return Err("E_INTEGRITY: paged input shape".into());}Ok(t)
}
fn ready_wave(store:&dyn CheckpointStorage,indices:&[usize],nodes:&[Value],records:&mut Records,parameters:&Rows,source:&dyn ParameterSource,cached:&Records,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<(String,Value)>>>{
    if !cfg!(target_os="android")||indices.len()<2||!indices.iter().any(|i|nodes[*i]["op"].as_str().is_some_and(|op|b.acceleration.has_device_route(op,"forward"))){return Ok(None);}
    let mut names=Vec::new();let mut unique=BTreeSet::new();let mut need=0u64;
    for idx in indices{
        let ns=graph_inputs(&nodes[*idx])?;
        need=need.checked_add(node_need(&nodes[*idx],&ns,records,parameters)?).ok_or("E_LIMIT: paged graph wave admission")?;
        unique.extend(ns.iter().copied());names.push(ns);
    }
    if need.checked_add(12<<20).is_none_or(|n|n>b.max_bytes.saturating_sub(b.live_bytes)/2){return Ok(None);}
    for name in &unique{ensure(store,name,records,parameters,source,cached,b,c)?;}
    b.with_live_scope(|b|{
        let mut tensors=BTreeMap::new();for name in unique{tensors.insert(name,load(store,&records[name],b,c)?);}
        let mut jobs=Vec::new();for(idx,ns)in indices.iter().zip(&names){
            let node=&nodes[*idx];let op=field(node,"op")?;
            let args=ns.iter().map(|n|tensors.get(n).ok_or("E_INVARIANT: paged ready operand")).collect::<std::result::Result<Vec<_>,_>>()?;
            if primitive_shape(op,&args,&node["attrs"])?!=integers(&node["shape"])?{return Err("E_MODEL: paged ready topology".into());}
            jobs.push(crate::native_acceleration::ForwardJob{op,args,attrs:&node["attrs"]});
        }
        let Some(results)=crate::native_acceleration::execute_ready_wave(&jobs,b,c)?else{return Ok(None);};
        if results.len()!=indices.len(){return Err("E_INVARIANT: paged wave coverage".into());}
        for t in &results{b.reserve(t.bytes()?)?;}
        let mut output=Vec::new();for(idx,t)in indices.iter().zip(results.iter()){
            let record=b.with_live_scope(|b|store.save_f32(t,b,c))?;b.reserve(metadata(&record,b)?)?;
            output.push((field(&nodes[*idx],"id")?.to_owned(),record));
        }Ok(Some(output))
    })
}
fn retire(nodes:&[Value],indices:&[usize],records:&mut Records,refs:&mut BTreeMap<String,usize>,ready:&mut ReadyGraph,b:&mut Budget)->Result<()>{
    for idx in indices{
        let node=&nodes[*idx];for name in graph_inputs(node)?{
            let n=refs.get_mut(name).ok_or("E_INVARIANT: paged graph reference")?;*n=n.checked_sub(1).ok_or("E_INVARIANT: paged graph reference underflow")?;
            if *n==0{remove(records,name,b)?;}
        }
        let id=field(node,"id")?;if !refs.contains_key(id){remove(records,id,b)?;}ready.complete(*idx)?;
    }Ok(())
}
/// Record-to-record execution is also available to native composition inside
/// the same capability. All input spans stay private and are reauthenticated.
pub(crate) fn execute_records(store:&dyn CheckpointStorage,program:&Value,inputs:&Records,source:&dyn ParameterSource,pinned:&[&Value],cached:&Records,b:&mut Budget,c:&AtomicBool)->Result<Records>{
    let(nodes,signatures,parameters,outputs)=topology(program)?;
    if signatures.len()!=inputs.len(){return Err("E_MODEL: paged input set".into());}
    b.with_live_scope(|b|{
        let mut ready=ReadyGraph::new(nodes,signatures,parameters,b,c)?;let mut refs=references(nodes,outputs)?;
        let mut records=Records::new();for(name,record)in inputs{
            if record["dtype"]!="f32le"||integers(&signatures[name]["shape"])?!=integers(&record["shape"])?{return Err("E_MODEL: paged input topology".into());}
            store.validate_record(record,false,b,c)?;put(&mut records,name.clone(),record.clone(),b)?;
        }
        loop{
            let indices=ready.candidates();if indices.is_empty(){break;}
            b.charge(1,c)?;let mut wave=None;
            for width in (2..=indices.len()).rev(){if let Some(r)=ready_wave(store,&indices[..width],nodes,&mut records,parameters,source,cached,b,c)?{wave=Some((width,r));break;}}
            let width=if let Some((width,results))=wave{
                for(id,record)in results{put(&mut records,id,record,b)?;}width
            }else{
                let node=&nodes[indices[0]];let id=field(node,"id")?;let op=field(node,"op")?;let ns=graph_inputs(node)?;let shape=integers(&node["shape"])?;
                for name in &ns{ensure(store,name,&mut records,parameters,source,cached,b,c)?;}
                let record=b.with_live_scope(|b|{
                    if node_need(node,&ns,&records,parameters)?<=b.max_bytes.saturating_sub(b.live_bytes)/2{
                        let tensors=ns.iter().map(|name|load(store,&records[*name],b,c)).collect::<Result<Vec<_>>>()?;
                        let args=tensors.iter().collect::<Vec<_>>();if primitive_shape(op,&args,&node["attrs"])?!=shape{return Err("E_MODEL: stored inference typed shape".into());}
                        b.reserve(bytes(&shape,4)?)?;let result=primitive(op,&args,&node["attrs"],b,c)?;
                        if result.shape!=shape{return Err("E_MODEL: stored inference output shape".into());}store.save_f32(&result,b,c)
                    }else{
                        let mut args=Vec::new();for name in &ns{let record=&records[*name];b.reserve(metadata(record,b)?)?;args.push(record.clone());}
                        let r=primitive_pages::run_forward(store,op,&args,&shape,&node["attrs"],b,c)?;
                        b.acceleration.record_paged(op,"inference");Ok(r)
                    }
                })?;
                put(&mut records,id.to_owned(),record,b)?;1
            };
            retire(nodes,&indices[..width],&mut records,&mut refs,&mut ready,b)?;
            b.with_live_scope(|b|{
                let mut live=records.values().chain(pinned.iter().copied()).collect::<Vec<_>>();
                // Inputs are borrowed from the caller; never reclaim them
                // merely because this graph consumed its last local edge.
                live.extend(inputs.values());live.extend(cached.values());store.retain_live(&live,b,c)
            })?;
        }
        ready.finish()?;
        let mut results=Records::new();
        for(name,edge)in outputs{
            let edge=edge.as_str().ok_or("E_MODEL: output identity")?;ensure(store,edge,&mut records,parameters,source,cached,b,c)?;
            put(&mut results,name.clone(),records[edge].clone(),b)?;
        }
        b.charge(1,c)?;Ok(results)
    })
}
pub(super) fn execute(store:&dyn CheckpointStorage,program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,Tensor>>{
    b.with_live_scope(|b|{
        let mut records=Records::new();
        for(name,t)in inputs{let r=b.with_live_scope(|b|store.save_f32(t,b,c))?;put(&mut records,name.clone(),r,b)?;}
        let outputs=execute_records(store,program,&records,source,&[],&Records::new(),b,c)?;
        let mut result=BTreeMap::new();
        for(name,r)in outputs{b.reserve(metadata(&r,b)?)?;let t=load(store,&r,b,c)?;result.insert(name,t);}
        b.charge(1,c)?;store.retain_live(&[],b,c)?;
        Ok(result)
    })
}

/// Heun state, both velocity fields and the predictor live in authenticated
/// private records. Keep exactly the f32 operations and rounding of integrate().
pub(super) fn integrate(store:&dyn CheckpointStorage,program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,
    state_name:&str,time_name:&str,velocity_name:&str,time_shape:&[usize],steps:usize,contexts:&[(Tensor,Tensor)],scoped:Option<&[Option<Vec<f32>>]>,global:Option<(&Tensor,f32)>,frame:Option<&artwork_frame::ArtworkFieldFrame>,cache_parameters:bool,probe_time:Option<f32>,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    if state_name==time_name||probe_time.is_none()&&(steps==0||steps.checked_mul(2).is_none())||
        probe_time.is_some_and(|t|!t.is_finite()||!(0.0..=1.0).contains(&t)||global.is_some()||frame.is_some()){
        return Err("E_MODEL: invalid paged flow integration or exact velocity probe".into());}
    let original=inputs.get(state_name).ok_or("E_MODEL: initial flow state")?;
    let shape=&original.shape;let count=extent(shape)?;
    if let Some(weights)=scoped{
        if shape.len()!=4||shape[0]!=1||weights.len()!=contexts.len()||weights.iter().flatten().any(|v|shape[2].checked_mul(shape[3])!=Some(v.len())){
            return Err("E_SHAPE: actual scoped Artwork context weights".into());
        }
    }
    b.with_live_scope(|b|{
        let mut fixed=Records::new();for(name,t)in inputs{
            if name==state_name||name==time_name{continue;}
            let r=b.with_live_scope(|b|store.save_f32(t,b,c))?;put(&mut fixed,name.clone(),r,b)?;
        }
        // Every additional page represents parts of the SAME construction.
        // Persist its context/mask once for the complete Heun solve so all
        // pages see exactly the same state and integration time.
        let mut context_records=Vec::<(Value,Value)>::new();
        if !contexts.is_empty(){
            let native=inputs.get("native").ok_or("E_MODEL: Artwork native context")?;
            let mask=inputs.get("native_mask").ok_or("E_MODEL: Artwork context mask")?;
            for (page,page_mask) in contexts{
                b.charge(1,c)?;
                if page.shape!=native.shape||page_mask.shape!=mask.shape||page_mask.values.iter().any(|v|*v!=0.&&*v!=1.){
                    return Err("E_SHAPE: paged Artwork construction context".into());
                }
                let a=b.with_live_scope(|b|store.save_f32(page,b,c))?;
                let z=b.with_live_scope(|b|store.save_f32(page_mask,b,c))?;
                b.reserve(metadata(&a,b)?.checked_add(metadata(&z,b)?).ok_or("E_LIMIT: paged Artwork context metadata")?)?;
                context_records.push((a,z));
            }
        }
        let wider=if let Some((view,weight))=global{
            let local=inputs.get("source").ok_or("E_MODEL: Artwork local source")?;
            if view.shape!=local.shape||!weight.is_finite()||weight<=0.||weight>1.{return Err("E_SHAPE: Artwork wider source context".into());}
            let saved=b.with_live_scope(|b|store.save_f32(view,b,c))?;
            b.reserve(metadata(&saved,b)?)?;Some((saved,weight))
        }else{None};
        // A large specialist can exceed local scratch capacity without
        // forfeiting all reuse. Reserve a deterministic subset of its
        // actually used immutable descriptors under the real disk, write,
        // metadata and entry grants; stream every other weight at use.
        // Prefer the largest avoided transfers that fit. No signed topology
        // or numeric representation changes when a parameter is not cached.
        let mut cached=Records::new();
        if cache_parameters{
            let (nodes,_,parameters,outputs)=topology(program)?;
            let (disk,index,entries)=store.inference_cache_budget();
            if disk>0&&index>0&&entries>0{
                let planning=((parameters.len()+nodes.len()+outputs.len())as u64).checked_mul(192).ok_or("E_LIMIT: field cache planning metadata")?;
                if planning<=b.max_bytes.saturating_sub(b.live_bytes)/8{
                    b.reserve(planning)?;
                    let refs=references(nodes,outputs)?;
                    let mut candidates=Vec::new();candidates.try_reserve_exact(parameters.len())?;
                    let memory_limit=index.min(b.max_bytes.saturating_sub(b.live_bytes)/8);
                    for (name,row) in parameters{
                        b.charge(1,c)?;let n=bytes(&integers(&row["shape"])?,4)?;
                        if row["bytes"].as_u64()!=Some(n){return Err("E_INTEGRITY: field disk parameter extent".into());}
                        if !refs.contains_key(name){continue;}
                        let pages=n.div_ceil(1<<20);
                        let metadata_bytes=pages.checked_mul(4096).and_then(|v|v.checked_add(name.len()as u64+2048)).ok_or("E_LIMIT: field cache metadata")?;
                        if n<=disk&&pages<=entries&&metadata_bytes<=memory_limit{candidates.push((n,pages,metadata_bytes,name,row));}
                    }
                    candidates.sort_unstable_by(|a,z|z.0.cmp(&a.0).then_with(||a.3.cmp(z.3)));
                    let(mut total,mut spans,mut metadata_bytes)=(0u64,0u64,0u64);
                    for (n,pages,meta,name,row) in candidates{
                        b.charge(1,c)?;
                        let (Some(next),Some(next_spans),Some(next_meta))=(total.checked_add(n),spans.checked_add(pages),metadata_bytes.checked_add(meta))else{continue};
                        if next>disk||next_spans>entries||next_meta>memory_limit{continue;}
                        let record=b.with_live_scope(|b|store.import_parameter(source,name,row,b,c))?;
                        if record["sha256"]!=row["sha256"]||record["bytes"]!=row["bytes"]||record["shape"]!=row["shape"]{
                            return Err("E_INTEGRITY: field private cache source descriptor".into());
                        }
                        put(&mut cached,name.clone(),record,b)?;
                        (total,spans,metadata_bytes)=(next,next_spans,next_meta);
                        b.acceleration.record_paged("immutable-parameter","artwork-cache-import");
                    }
                    b.release(planning);
                }
            }
        }
        let fixed_live=||fixed.values().chain(context_records.iter().flat_map(|(a,z)|[a,z])).chain(cached.values()).chain(wider.iter().map(|(r,_)|r)).collect::<Vec<_>>();
        let mut state=b.with_live_scope(|b|store.save_f32(original,b,c))?;
        let mut state_bytes=metadata(&state,b)?;b.reserve(state_bytes)?;
        let eval=|current:&Value,time:f32,pinned:&[&Value],b:&mut Budget|->Result<Value>{
            b.with_live_scope(|b|{
                let mut args=Records::new();
                for(name,r)in &fixed{put(&mut args,name.clone(),r.clone(),b)?;}
                put(&mut args,state_name.to_owned(),current.clone(),b)?;
                let t=b.with_live_scope(|b|store.generate_f32(time_shape,1,&mut |_|Ok(time),b,c))?;
                put(&mut args,time_name.to_owned(),t,b)?;
                let mut held=fixed_live();held.extend_from_slice(pinned);
                let mut result=execute_records(store,program,&args,source,&held,&cached,b,c)?.remove(velocity_name)
                    .ok_or("E_MODEL: missing field velocity")?;
                if integers(&result["shape"])?!=*shape{return Err("E_MODEL: paged velocity shape".into());}
                if !context_records.is_empty(){
                    let mut retained=metadata(&result,b)?;b.reserve(retained)?;
                    for (i,(native,mask)) in context_records.iter().enumerate(){
                        put(&mut args,"native".into(),native.clone(),b)?;
                        put(&mut args,"native_mask".into(),mask.clone(),b)?;
                        let mut live=held.clone();live.push(&result);
                        let next=execute_records(store,program,&args,source,&live,&cached,b,c)?.remove(velocity_name)
                            .ok_or("E_MODEL: Artwork page velocity")?;
                        if integers(&next["shape"])?!=*shape{return Err("E_MODEL: paged Artwork velocity shape".into());}
                        let next_bytes=metadata(&next,b)?;b.reserve(next_bytes)?;
                        b.charge((count as u64).checked_mul(4).ok_or("E_LIMIT: Artwork velocity merge")?,c)?;
                        let merged=b.with_live_scope(|b|{
                            let mut a=Stream::open(store,&result,shape,"f32le",b,c)?;
                            let mut z=Stream::open(store,&next,shape,"f32le",b,c)?;
                            let n=(i+2) as f32;
                            let merged=store.write_f32_blocks(shape,&mut |start,length,b,c|{
                                b.reserve((length as u64).checked_mul(12).ok_or("E_LIMIT: Artwork velocity block")?)?;
                                let left=a.take32(start,length,b,c)?;let right=z.take32(start,length,b,c)?;
                                // Exactly the same recurrent f32 mean as the
                                // resident field path; never merge rendered pixels.
                                let weights=scoped.and_then(|v|v[i].as_ref());
                                Ok(left.into_iter().zip(right).enumerate().map(|(offset,(a,z))|{
                                    if let Some(weights)=weights{let weight=weights[(start+offset)%weights.len()];if weight==0.{a}else{a+(z-a)*weight}}
                                    else{a+(z-a)/n}
                                }).collect())
                            },b,c)?;
                            a.finish()?;z.finish()?;Ok(merged)
                        })?;
                        let merged_bytes=metadata(&merged,b)?;b.reserve(merged_bytes)?;
                        b.release(retained);b.release(next_bytes);result=merged;retained=merged_bytes;
                        let mut live=held.clone();live.extend(args.values());live.push(&result);
                        store.retain_live(&live,b,c)?;
                    }
                }
                if let Some((view,weight))=&wider{
                    put(&mut args,"native".into(),fixed.get("native").ok_or("E_MODEL: Artwork native context")?.clone(),b)?;
                    put(&mut args,"native_mask".into(),fixed.get("native_mask").ok_or("E_MODEL: Artwork native mask")?.clone(),b)?;
                    put(&mut args,"source".into(),view.clone(),b)?;
                    if let Some(frame)=frame{
                        let state=b.with_live_scope(|b|{
                            let local=load(store,current,b,c)?;let parent=load(store,view,b,c)?;
                            b.reserve(local.bytes()?)?;
                            let state=frame.wider_state(&local,&parent,time,b,c)?;
                            store.save_f32(&state,b,c)
                        })?;
                        put(&mut args,state_name.to_owned(),state,b)?;
                    }
                    let mut live=held.clone();live.push(&result);
                    let next=execute_records(store,program,&args,source,&live,&cached,b,c)?.remove(velocity_name)
                        .ok_or("E_MODEL: wider Artwork field velocity")?;
                    if integers(&next["shape"])?!=*shape{return Err("E_MODEL: wider Artwork velocity shape".into());}
                    b.charge((count as u64).checked_mul(4).ok_or("E_LIMIT: wider Artwork merge")?,c)?;
                    b.reserve(metadata(&result,b)?.checked_add(metadata(&next,b)?).ok_or("E_LIMIT: wider Artwork velocity records")?)?;
                    let merged=b.with_live_scope(|b|{
                        if let Some(frame)=frame{
                            let mut local=load(store,&result,b,c)?;let wider=load(store,&next,b,c)?;
                            frame.merge_velocity(&mut local,&wider,*weight,b,c)?;
                            return store.save_f32(&local,b,c);
                        }
                        let mut a=Stream::open(store,&result,shape,"f32le",b,c)?;
                        let mut z=Stream::open(store,&next,shape,"f32le",b,c)?;
                        let merged=store.write_f32_blocks(shape,&mut |start,length,b,c|{
                            b.reserve((length as u64).checked_mul(12).ok_or("E_LIMIT: wider Artwork velocity block")?)?;
                            let left=a.take32(start,length,b,c)?;let right=z.take32(start,length,b,c)?;
                            Ok(left.into_iter().zip(right).map(|(a,z)|a+(z-a)**weight).collect())
                        },b,c)?;
                        a.finish()?;z.finish()?;Ok(merged)
                    })?;
                    b.reserve(metadata(&merged,b)?)?;result=merged;
                    let mut live=held.clone();live.extend(args.values());live.push(&result);store.retain_live(&live,b,c)?;
                }
                Ok(result)
            })
        };
        // A shared Foundation lattice owns the integration outside this
        // window. Return the actual field at its one supplied state/time,
        // using the same private immutable parameter bank across all
        // context pages. Do NOT perform an extra local predictor/corrector
        // step or report a locally integrated state as a raw velocity.
        if let Some(time)=probe_time{
            let velocity=eval(&state,time,&[&state],b)?;
            b.reserve(metadata(&velocity,b)?)?;
            let result=load(store,&velocity,b,c)?;
            b.charge(1,c)?;store.retain_live(&[],b,c)?;
            b.acceleration.record_paged("artwork-shared-velocity","exact-single-state-time");
            return Ok(result);
        }
        for step in 0..steps{
            b.charge((count as u64).checked_mul(6).ok_or("E_LIMIT: paged flow integration work")?,c)?;
            let replacement=b.with_live_scope(|b|{
                let first=eval(&state,step as f32/steps as f32,&[&state],b)?;
                b.reserve(metadata(&first,b)?)?;
                let proposal=b.with_live_scope(|b|{
                    let mut xs=Stream::open(store,&state,shape,"f32le",b,c)?;
                    let mut vs=Stream::open(store,&first,shape,"f32le",b,c)?;
                    let proposal=store.write_f32_blocks(shape,&mut |start,n,b,c|{
                        b.reserve((n as u64).checked_mul(12).ok_or("E_LIMIT: predictor blocks")?)?;
                        let x=xs.take32(start,n,b,c)?;let v=vs.take32(start,n,b,c)?;
                        Ok(x.into_iter().zip(v).map(|(x,v)|x+v/steps as f32).collect())
                    },b,c)?;
                    xs.finish()?;vs.finish()?;Ok(proposal)
                })?;
                b.reserve(metadata(&proposal,b)?)?;
                let mut live=fixed_live();live.extend([&state,&first,&proposal]);
                store.retain_live(&live,b,c)?;
                let second=eval(&proposal,(step+1)as f32/steps as f32,&[&state,&first],b)?;
                b.reserve(metadata(&second,b)?)?;
                let result=b.with_live_scope(|b|{
                    let mut xs=Stream::open(store,&state,shape,"f32le",b,c)?;
                    let mut aa=Stream::open(store,&first,shape,"f32le",b,c)?;
                    let mut zz=Stream::open(store,&second,shape,"f32le",b,c)?;
                    let result=store.write_f32_blocks(shape,&mut |start,n,b,c|{
                        b.reserve((n as u64).checked_mul(16).ok_or("E_LIMIT: corrector blocks")?)?;
                        let x=xs.take32(start,n,b,c)?;
                        let a=aa.take32(start,n,b,c)?;
                        let z=zz.take32(start,n,b,c)?;
                        Ok(x.into_iter().zip(a.into_iter().zip(z)).map(|(x,(a,z))|x+(a+z)/(2*steps)as f32).collect())
                    },b,c)?;
                    xs.finish()?;aa.finish()?;zz.finish()?;Ok(result)
                })?;
                b.reserve(metadata(&result,b)?)?;
                let mut live=fixed_live();live.push(&result);store.retain_live(&live,b,c)?;Ok(result)
            })?;
            let next=metadata(&replacement,b)?;b.reserve(next)?;b.release(state_bytes);state=replacement;state_bytes=next;
        }
        let result=load(store,&state,b,c)?;b.charge(1,c)?;store.retain_live(&[],b,c)?;
        Ok(result)
    })
}
