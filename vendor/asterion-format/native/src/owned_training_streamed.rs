//! Storage-backed acquisition. No global resident parameter, tape or optimizer
//! arrays. Each graph edge is an immutable f32 checkpoint or a bounded,
//! deterministic layout recomputation verified against the original bytes.
//! The existing host grant, content digests and evidence authority remain in force.
use super::*;
use super::{paged,paged_objective};
type Rows=serde_json::Map<String,Value>;
type Records=BTreeMap<String,Value>;
type Parse<'a>=dyn Fn(&Value,&Value)->Result<Tensor>+'a;

fn meta(v:&Value,b:&Budget)->Result<u64>{crate::native_program::value_bytes(v,b.max_bytes,0)?.checked_add(512).ok_or_else(||"E_LIMIT: streamed record metadata".into())}
fn put(map:&mut Records,name:String,v:Value,b:&mut Budget)->Result<()>{
    b.reserve(meta(&v,b)?)?;
    if let Some(old)=map.insert(name,v){b.release(meta(&old,b)?);}
    Ok(())
}
fn remove(map:&mut Records,name:&str,b:&mut Budget)->Result<Option<Value>>{
    let old=map.remove(name);if let Some(v)=&old{b.release(meta(v,b)?);}Ok(old)
}
fn load32(store:&dyn CheckpointStorage,record:&Value,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    let shape=integers(&record["shape"])?;
    b.reserve(bytes(extent(&shape)?,4)?.checked_add(256+8*shape.len()as u64).ok_or("E_LIMIT: loaded activation")?)?;
    let t=store.load_f32(record,b,c)?;if t.shape!=shape{return Err("E_INTEGRITY: streamed activation shape".into());}Ok(t)
}
fn load64(store:&dyn CheckpointStorage,record:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let shape=integers(&record["shape"])?;
    b.reserve(bytes(extent(&shape)?,8)?.checked_add(256).ok_or("E_LIMIT: loaded adjoint")?)?;
    store.load_f64(record,&shape,b,c)
}
fn record32(store:&dyn CheckpointStorage,t:&Tensor,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|store.save_f32(t,b,c))
}
fn record64(store:&dyn CheckpointStorage,v:&[f64],shape:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|store.save_f64(v,shape,b,c))
}
fn activation_digest(t:&Tensor,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.charge(t.bytes()?,c)?;let mut h=Sha256::new();
    for block in t.values.chunks(16384){b.charge(1,c)?;for v in block{h.update(v.to_le_bytes());}}Ok(format!("{:x}",h.finalize()))
}
// Record only exact values actually supplied to the training graph and
// objective. Reuse existing authenticated record digests wherever possible;
// never infer a paired observation from original SHA or a local ordinal.
fn view_record(record:&Value)->Result<Value>{
    let sha=field(record,"sha256")?;
    if sha.len()!=64||!sha.bytes().all(|n|n.is_ascii_hexdigit())||record["dtype"]!="f32le"{
        return Err("E_INTEGRITY: exact prepared view tensor record".into());
    }
    Ok(json!({"shape":record["shape"],"sha256":sha}))
}
fn view_tensor(t:&Tensor,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    Ok(json!({"shape":t.shape,"sha256":activation_digest(t,b,c)?}))
}
// Parse bounded windows without weakening the native dtype conversion.
fn evidence_record(store:&dyn CheckpointStorage,raw:&Value,signature:&Value,expected:&[usize],parse:&Parse<'_>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let shape=integers(&raw["shape"])?;if shape!=expected{return Err("E_TYPE: actual evidence shape".into());}
    let n=extent(&shape)?;
    if bytes(n,4)?.checked_mul(3).and_then(|v|v.checked_add(1<<20)).is_some_and(|v|v<=b.max_bytes.saturating_sub(b.live_bytes)/2){
        b.reserve(bytes(n,4)?.checked_add(1024).ok_or("E_LIMIT: evidence tensor")?)?;
        let t=parse(raw,signature)?;if t.shape!=shape{return Err("E_TYPE: actual evidence tensor shape".into());}return store.save_f32(&t,b,c);
    }
    let packed=raw.get("bytes").map(|v|v.get("nativeBytes").unwrap_or(v));
    if packed.is_some()&&raw.get("values").is_some(){return Err("E_TYPE: competing evidence scalar/byte representations".into());}
    let (source,width)=if let Some(packed)=packed{(packed.as_array().ok_or("E_TYPE: packed evidence bytes")?,4usize)}
        else{(raw["values"].as_array().ok_or("E_TYPE: actual evidence values")?,1usize)};
    if source.len()!=n.checked_mul(width).ok_or("E_LIMIT: evidence coverage")?{return Err("E_TYPE: evidence scalar/byte coverage".into());}
    store.write_f32_blocks(&shape,&mut |start,count,b,c|{
        let mut out=Vec::new();out.try_reserve_exact(count)?;
        for off in (0..count).step_by(4096){
            // The storage caller guards the total 65,536-value chunk. Poll
            // the same acquisition token before every JSON conversion tile.
            b.charge(1,c)?;
            let take=(count-off).min(4096);let lo=(start+off)*width;let hi=lo+take*width;
            let block=b.with_live_scope(|b|{
                b.reserve((take as u64).checked_mul(width as u64*128+16).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: bounded evidence conversion")?)?;
                let mut value=json!({"shape":[take]});
                if let Some(dtype)=raw.get("dtype"){value["dtype"]=dtype.clone();}
                if width==4{value["bytes"]=json!({"nativeBytes":source[lo..hi].to_vec()});}else{value["values"]=Value::Array(source[lo..hi].to_vec());}
                let t=parse(&value,signature)?;if t.shape!=vec![take]{return Err("E_TYPE: bounded evidence conversion shape".into());}Ok(t.values)
            })?;
            b.charge(1,c)?;
            out.extend(block);
        }Ok(out)
    },b,c)
}
fn numerical_meta<'a>(records:impl IntoIterator<Item=&'a Value>,b:&Budget)->Result<u64>{
    records.into_iter().try_fold(0u64,|size,record|
        size.checked_add(crate::native_program::value_bytes(record,b.max_bytes,0)?).ok_or_else(||"E_LIMIT: streamed optimizer metadata".into()))
}
fn lineage(row:&Value)->Result<()>{
    let a=&row["acquisition"];
    if row["step"].as_u64().is_none()||a["updates"].as_u64().is_none()||!a["evidence"].is_array()||!a["objectives"].is_array(){return Err("E_INTEGRITY: actual streamed acquisition lineage".into());}Ok(())
}
pub(super) struct Parameters<'a>{store:&'a dyn CheckpointStorage,rows:Rows,held:u64,protected:Option<&'a Rows>,transfer:Option<&'a Value>,deferred_optimizer:u64}
impl<'a> Parameters<'a>{
    pub(super) fn open(store:&'a dyn CheckpointStorage,transfer:Option<&'a Value>,needed:&BTreeSet<String>,trainable:&BTreeSet<String>,updates:&BTreeSet<String>,defer_inactive_optimizer:bool,catalog:&Rows,checkpoint:&Value,seed:&Value,source:&dyn ParameterSource,parse:&Parse<'_>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut rows=Rows::new();let mut held=0u64;let mut deferred_optimizer=0u64;
        for name in needed{
            b.charge(1,c)?;let d=catalog.get(name).ok_or("E_INCOMPLETE: actual selected parameter descriptor")?;
            let shape=integers(&d["shape"])?;let n=extent(&shape)?;
            if !trainable.contains(name){
                if !d["chunks"].is_array(){return Err("E_INCOMPLETE: unacquired parameter cannot be frozen as competence".into());}continue;
            }
            let prior=checkpoint["parameters"].get(name);
            if !checkpoint.is_null()&&prior.is_none(){return Err("E_INTEGRITY: acquisition checkpoint omitted an owned parameter".into());}
            let row=b.with_live_scope(|b|->Result<Value>{
                if let Some(prior)=prior{
                    lineage(prior)?;
                    for (key,width,dtype) in [("tensor",4,"f32le"),("first",8,"f64le"),("second",8,"f64le")]{
                        if integers(&prior[key]["shape"])?!=shape||prior[key]["dtype"]!=dtype{return Err("E_INTEGRITY: streamed parameter/slot topology".into());}
                        if prior[key]["nativeSpans"].is_array()&&prior[key]["bytes"].as_u64()!=Some(bytes(n,width)?){return Err("E_INTEGRITY: streamed parameter/slot extent".into());}
                    }
                    if ["tensor","first","second"].iter().all(|key|prior[*key]["nativeSpans"].is_array()){
                        store.validate_record(&prior["tensor"],false,b,c)?;
                        let defer=defer_inactive_optimizer&&!updates.contains(name)&&prior["step"].as_u64().unwrap_or(0)>0;
                        if defer{
                            if store.retain_inactive_optimizer_record(&prior["second"],true,b,c)?{
                                deferred_optimizer=deferred_optimizer.checked_add(1).ok_or("E_LIMIT: retained inactive optimizer descriptors")?;
                            }
                            if prior["first"]!=prior["second"]&&store.retain_inactive_optimizer_record(&prior["first"],false,b,c)?{
                                deferred_optimizer=deferred_optimizer.checked_add(1).ok_or("E_LIMIT: retained inactive optimizer descriptors")?;
                            }
                        }else{
                            store.validate_record(&prior["second"],true,b,c)?;
                            // Identical moments already passed the stricter
                            // variance check under the same capability.
                            if prior["first"]!=prior["second"]{store.validate_record(&prior["first"],false,b,c)?;}
                        }
                        let m=meta(prior,b)?;b.reserve(m)?;b.charge(m,c)?;return Ok(prior.clone());
                    }
                    // Read legacy inline checkpoint fields one at a time; no migration
                    // or canonical write. The returned private checkpoint uses spans.
                    let m=meta(&prior["acquisition"],b)?;b.reserve(m)?;b.charge(m,c)?;
                    let mut row=json!({"step":prior["step"],"acquisition":prior["acquisition"]});
                    row["tensor"]=b.with_live_scope(|b|{
                        if prior["tensor"]["nativeSpans"].is_array(){
                            store.validate_record(&prior["tensor"],false,b,c)?;
                            let m=meta(&prior["tensor"],b)?;b.reserve(m)?;b.charge(m,c)?;
                            return Ok(prior["tensor"].clone());
                        }
                        b.reserve(bytes(n,4)?)?;
                        let t=parse(&prior["tensor"],&Value::Null)?;
                        if t.shape!=shape{return Err("E_INTEGRITY: restored tensor shape".into());}store.save_f32(&t,b,c)
                    })?;
                    b.reserve(meta(&row["tensor"],b)?)?;
                    for key in ["first","second"]{
                        row[key]=b.with_live_scope(|b|{
                            if prior[key]["nativeSpans"].is_array(){
                                store.validate_record(&prior[key],key=="second",b,c)?;
                                let m=meta(&prior[key],b)?;b.reserve(m)?;b.charge(m,c)?;
                                return Ok(prior[key].clone());
                            }
                            b.reserve(bytes(n,8)?)?;
                            let v=slot(&prior[key],&shape)?;
                            if key=="second"&&v.iter().any(|x|*x<0.0){return Err("E_INTEGRITY: negative AdamW variance".into());}
                            store.save_f64(&v,&shape,b,c)
                        })?;
                        b.reserve(meta(&row[key],b)?)?;
                    }return Ok(row);
                }
                let tensor=b.with_live_scope(|b|{
                    if d["chunks"].is_array(){
                        store.import_parameter(source,name,d,b,c)
                    }else{
                        let init=Initializer::new(name,d,seed,b,c)?;
                        store.generate_f32(&shape,init.work(),&mut |i|init.value(i),b,c)
                    }
                })?;
                b.reserve(meta(&tensor,b)?)?;
                let zero=b.with_live_scope(|b|store.zero_f64(&shape,b,c))?;
                let slots=meta(&zero,b)?.checked_mul(2).ok_or("E_LIMIT: initialized slot descriptors")?;
                b.reserve(slots)?;b.charge(slots,c)?;
                let empty=json!({"updates":0,"evidence":[],"objectives":[]});
                let a=d.get("acquisition").unwrap_or(&empty);
                let m=meta(a,b)?;b.reserve(m)?;b.charge(m,c)?;
                let mut row=json!({"step":0});
                row["acquisition"]=a.clone();row["tensor"]=tensor;
                row["first"]=zero.clone();row["second"]=zero;
                lineage(&row)?;Ok(row)
            })?;
            let m=meta(&row,b)?;b.reserve(m)?;held=held.checked_add(m).ok_or("E_LIMIT: streamed checkpoint metadata")?;rows.insert(name.clone(),row);
        }
        Ok(Self{store,rows,held,protected:None,transfer,deferred_optimizer})
    }
    pub(super) fn deferred_optimizer_records(&self)->u64{self.deferred_optimizer}
    pub(super) fn step_count(&self,name:&str)->u64{self.rows.get(name).and_then(|v|v["step"].as_u64()).unwrap_or(0)}
    pub(super) fn into_rows(self)->Rows{self.rows}
    fn value(&self,edge:&str,values:&Records,locals:&Rows,catalog:&Rows,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
        if let Some(v)=values.get(edge){
            if v["recompute"]!=true{return load32(self.store,v,b,c);}
            let op=field(v,"op")?;
            if !matches!(op,"reshape"|"transpose"|"slice"|"pad"|"expand"){return Err("E_INTEGRITY: nonlayout recomputation".into());}
            let input=v["inputs"].as_array().filter(|x|x.len()==1).ok_or("E_INTEGRITY: bounded recomputation arity")?[0].as_str().ok_or("E_INTEGRITY: recomputation input")?;
            let saved=values.get(input).filter(|r|r["nativeSpans"].is_array()).ok_or("E_INTEGRITY: recomputation must retain its immutable direct input")?;
            let shape=integers(&v["shape"])?;
            let baseline=b.live_bytes;
            let t=b.with_live_scope(|b|{
                let x=load32(self.store,saved,b,c)?;
                b.reserve(bytes(extent(&shape)?,4)?.checked_add(1024).ok_or("E_LIMIT: layout recomputation")?)?;
                b.charge(bytes(extent(&shape)?,4)?,c)?;
                let t=forward::primitive_reference(op,&[&x],&v["attrs"],b,c)?;
                if t.shape!=shape||activation_digest(&t,b,c)?!=field(v,"sha256")?{return Err("E_INTEGRITY: recomputation changed forward bytes".into());}Ok(t)
            })?;
            debug_assert_eq!(b.live_bytes,baseline);admit_tensor(&t,b)?;return Ok(t);
        }
        let local=locals.get(edge).ok_or("E_MODEL: unresolved/forward streamed edge")?;
        let key=field(local,"acquisitionKey")?;let shape=integers(&local["shape"])?;
        let t=if let Some(row)=self.rows.get(key){load32(self.store,&row["tensor"],b,c)?}else{
            let d=catalog.get(key).ok_or("E_MODEL: frozen owned parameter")?;
            b.reserve(bytes(extent(&shape)?,4)?.checked_add(1024).ok_or("E_LIMIT: frozen parameter")?)?;
            source.load(key,d,b,c)?
        };
        if t.shape!=shape{return Err("E_INTEGRITY: streamed shared parameter shape".into());}Ok(t)
    }
    fn edge_shape(&self,edge:&str,values:&Records,locals:&Rows)->Result<Vec<usize>>{
        let record=values.get(edge).or_else(||locals.get(edge)).ok_or("E_MODEL: unresolved streamed edge topology")?;
        integers(&record["shape"])
    }
    fn resident_fits(&self,names:&[&str],output:&[usize],values:&Records,locals:&Rows,reverse:bool,b:&Budget)->Result<bool>{
        let mut need=bytes(extent(output)?,if reverse{32}else{16})?;
        for name in names{
            let n=extent(&self.edge_shape(name,values,locals)?)?;
            need=need.checked_add(bytes(n,if reverse{40}else{12})?).ok_or("E_LIMIT: resident primitive estimate")?;
        }
        Ok(need.checked_add(2<<20).is_some_and(|n|n<=b.max_bytes.saturating_sub(b.live_bytes)/2))
    }
    fn prepare_paged(&self,names:&[&str],values:&mut Records,locals:&Rows,catalog:&Rows,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<()>{
        for name in names{
            if values.get(*name).is_some_and(|v|v["nativeSpans"].is_array()){continue;}
            let record=if values.contains_key(*name){
                b.with_live_scope(|b|{let t=self.value(name,values,locals,catalog,source,b,c)?;self.store.save_f32(&t,b,c)})?
            }else{
                let local=locals.get(*name).ok_or("E_MODEL: unresolved paged parameter")?;let key=field(local,"acquisitionKey")?;
                if self.rows.contains_key(key){continue;}
                let descriptor=catalog.get(key).ok_or("E_MODEL: frozen owned parameter")?;
                b.with_live_scope(|b|self.store.import_parameter(source,key,descriptor,b,c))?
            };
            let expected=self.edge_shape(name,values,locals)?;
            if integers(&record["shape"])?!=expected{return Err("E_INTEGRITY: paged operand shape".into());}
            put(values,(*name).to_owned(),record,b)?;
        }
        Ok(())
    }
    fn paged_record<'v>(&'v self,edge:&str,values:&'v Records,locals:&Rows)->Result<&'v Value>{
        if let Some(record)=values.get(edge){if record["nativeSpans"].is_array(){return Ok(record);}}
        let key=field(locals.get(edge).ok_or("E_MODEL: missing paged operand")?,"acquisitionKey")?;
        let row=self.rows.get(key).ok_or("E_INVARIANT: frozen paged parameter not materialized")?;
        Ok(&row["tensor"])
    }
    fn paged_records(&self,names:&[&str],values:&Records,locals:&Rows,b:&mut Budget)->Result<Vec<Value>>{
        names.iter().map(|name|{let record=self.paged_record(name,values,locals)?;b.reserve(meta(record,b)?)?;Ok(record.clone())}).collect()
    }
    fn try_ready_wave(&self,indices:&[usize],nodes:&[Value],values:&Records,locals:&Rows,catalog:&Rows,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<(String,Value)>>>{
        if !cfg!(target_os="android")||b.acceleration.private_matrix_trial()||indices.len()<2||!indices.iter().any(|i|nodes[*i]["op"].as_str().is_some_and(|op|b.acceleration.has_device_route(op,"forward"))){return Ok(None);}
        let mut unique=BTreeSet::<&str>::new();let mut names=Vec::new();let mut need=0u64;
        for idx in indices{
            let node=&nodes[*idx];let ns=node["inputs"].as_array().ok_or("E_MODEL: ready edges")?.iter().map(|v|v.as_str().ok_or("E_MODEL: ready edge")).collect::<std::result::Result<Vec<_>,_>>()?;
            for n in &ns{if unique.insert(*n){need=need.checked_add(bytes(extent(&self.edge_shape(n,values,locals)?)?,12)?).ok_or("E_LIMIT: ready operands")?;}}
            let shape=integers(&node["shape"])?;need=need.checked_add(bytes(extent(&shape)?,16)?).ok_or("E_LIMIT: ready outputs")?;names.push(ns);
        }
        if need.checked_add(12<<20).is_none_or(|n|n>b.max_bytes.saturating_sub(b.live_bytes)/2){return Ok(None);}
        b.with_live_scope(|b|{
            let mut materialized=BTreeMap::new();for name in unique{materialized.insert(name,self.value(name,values,locals,catalog,source,b,c)?);}
            let mut jobs=Vec::new();
            for (idx,ns) in indices.iter().zip(names.iter()){
                let node=&nodes[*idx];let op=field(node,"op")?;
                let args=ns.iter().map(|n|materialized.get(n).ok_or("E_INVARIANT: ready input")).collect::<std::result::Result<Vec<_>,_>>()?;
                if forward::primitive_shape(op,&args,&node["attrs"])?!=integers(&node["shape"])?{return Err("E_MODEL: ready acquisition typed shape".into());}
                jobs.push(crate::native_acceleration::ForwardJob{op,args,attrs:&node["attrs"]});
            }
            let Some(outputs)=crate::native_acceleration::execute_ready_wave(&jobs,b,c)? else{return Ok(None);};
            if outputs.len()!=indices.len(){return Err("E_INVARIANT: acquisition wave coverage".into());}
            for t in &outputs{admit_tensor(t,b)?;}
            let mut records=Vec::new();
            for (idx,t) in indices.iter().zip(outputs.iter()){
                let node=&nodes[*idx];if t.shape!=integers(&node["shape"])?{return Err("E_MODEL: acquisition ready output shape".into());}
                let r=b.with_live_scope(|b|self.store.save_f32(t,b,c))?;b.reserve(meta(&r,b)?)?;records.push((field(node,"id")?.to_owned(),r));
            }
            Ok(Some(records))
        })
    }
    // A conservative reverse frontier: consecutive canonical reverse nodes
    // with disjoint edge sets are simultaneously ready. A shared destination
    // or an intra-wave dependency stays serial to preserve contribution order.
    fn try_reverse_wave(&self,indices:&[usize],nodes:&[Value],values:&Records,gradients:&Records,locals:&Rows,catalog:&Rows,source:&dyn ParameterSource,active:Option<&BTreeSet<&str>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<(String,Vec<(String,Value)>)>>>{
        if !cfg!(target_os="android")||indices.len()<2||!indices.iter().any(|i|nodes[*i]["op"].as_str().is_some_and(|op|b.acceleration.has_device_route(op,"backward"))){return Ok(None);}
        let mut all=BTreeSet::<&str>::new();let mut names=Vec::new();let mut need=0u64;
        for idx in indices{
            let node=&nodes[*idx];let id=field(node,"id")?;if gradients.get(id).is_none()||!all.insert(id){return Ok(None);}
            let op=field(node,"op")?;
            // Discrete and repeated edges use the canonical direct scatter.
            if matches!(op,"constant"|"position_grid"|"not_equal"|"threshold_mask"|"embedding"|"attention"){return Ok(None);}
            let ns=node["inputs"].as_array().ok_or("E_MODEL: reverse ready edges")?.iter().map(|v|v.as_str().ok_or("E_MODEL: reverse ready edge")).collect::<std::result::Result<Vec<_>,_>>()?;
            if ns.is_empty()||active.is_some_and(|paths|ns.iter().any(|name|!paths.contains(name))){return Ok(None);}
            for name in &ns{if !all.insert(*name){return Ok(None);}need=need.checked_add(bytes(extent(&self.edge_shape(name,values,locals)?)?,48)?).ok_or("E_LIMIT: reverse wave operands")?;}
            let shape=integers(&node["shape"])?;need=need.checked_add(bytes(extent(&shape)?,28)?).ok_or("E_LIMIT: reverse wave upstream")?;names.push(ns);
        }
        if need.checked_add(16<<20).is_none_or(|n|n>b.max_bytes.saturating_sub(b.live_bytes)/2){return Ok(None);}
        b.with_live_scope(|b|{
            let mut inputs=Vec::new();let mut upstream=Vec::new();let mut output=Vec::new();let mut prior=Vec::new();
            for(idx,ns)in indices.iter().zip(&names){
                let id=field(&nodes[*idx],"id")?;output.push(self.value(id,values,locals,catalog,source,b,c)?);upstream.push(load64(self.store,gradients.get(id).ok_or("E_INVARIANT: ready upstream")?,b,c)?);
                let mut tensors=Vec::new();let mut adjoints=Vec::new();
                for name in ns{
                    let t=self.value(name,values,locals,catalog,source,b,c)?;
                    let g=if let Some(r)=gradients.get(*name){load64(self.store,r,b,c)?}else{b.reserve(bytes(t.values.len(),8)?.checked_add(256).ok_or("E_LIMIT: ready prior")?)?;vec![0.0;t.values.len()]};
                    if g.len()!=t.values.len(){return Err("E_INTEGRITY: ready prior extent".into());}tensors.push(t);adjoints.push(g);
                }inputs.push(tensors);prior.push(adjoints);
            }
            let mut jobs=Vec::new();for(i,idx)in indices.iter().enumerate(){let node=&nodes[*idx];jobs.push(crate::native_acceleration::ReverseJob{op:field(node,"op")?,args:inputs[i].iter().collect(),out:&output[i],upstream:&upstream[i],attrs:&node["attrs"],prior:prior[i].iter().map(Vec::as_slice).collect()});}
            let Some(results)=crate::native_acceleration::execute_reverse_wave(&jobs,b,c)?else{return Ok(None);};
            if results.len()!=indices.len(){return Err("E_INVARIANT: reverse wave coverage".into());}
            for result in &results{for v in result{b.reserve(bytes(v.len(),8)?)?;}}
            let mut saved=Vec::new();for(i,result)in results.iter().enumerate(){
                if result.len()!=names[i].len(){return Err("E_INVARIANT: reverse wave result edges".into());}
                let mut records=Vec::new();for(j,gradient)in result.iter().enumerate(){
                    let record=record64(self.store,gradient,&inputs[i][j].shape,b,c)?;b.reserve(meta(&record,b)?)?;records.push((names[i][j].to_owned(),record));
                }saved.push((field(&nodes[indices[i]],"id")?.to_owned(),records));
            }Ok(Some(saved))
        })
    }
    fn prune(&self,values:&Records,gradients:&Records,merged:&Records,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let mut live=Vec::new();
        for row in self.rows.values().chain(self.protected.into_iter().flat_map(|r|r.values())){for key in ["tensor","first","second"]{live.push(&row[key]);}}
        live.extend(values.values().filter(|v|v["recompute"]!=true));live.extend(gradients.values());live.extend(merged.values());
        self.store.retain_live(&live,b,c)
    }
    #[allow(clippy::too_many_arguments)]
    pub(super) fn step(&mut self,graph:&Value,stage:&Value,sample:&Value,step:u64,ordinal:u64,trainable:&BTreeSet<String>,catalog:&Rows,source:&dyn ParameterSource,parse:&Parse<'_>,controls:[f64;6],attenuate:Option<&str>,changed:&mut BTreeSet<String>,lineage:&mut LineageBatch,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let base=b.live_bytes;let previous=self.held;let before=lineage.held;
        let result=(||->Result<Value>{
            let corrected=crate::owned_artwork_corpus::replay::active_stage(stage)?;
            let stage=corrected.as_ref().unwrap_or(stage);
            if graph["version"]!=1||graph["origin"]!="asterion-developed"{return Err("E_MODEL: owned typed graph required for streamed acquisition".into());}
            let signatures=graph["inputs"].as_object().ok_or("E_MODEL: acquisition graph inputs")?;
            let locals=graph["parameters"].as_object().ok_or("E_MODEL: acquisition graph parameters")?;
            let all_nodes=graph["nodes"].as_array().ok_or("E_MODEL: actual acquisition graph nodes")?;
            let objective_edges=if b.acceleration.selective_training()&&self.transfer.is_none(){
                Some(objective_ancestors(graph,stage,b,c)?)
            }else{None};
            let mut pruned_nodes=Vec::new();
            let nodes=if let Some(edges)=&objective_edges{
                let live=all_nodes.iter().filter(|node|node["id"].as_str().is_some_and(|id|edges.contains(id))).count();
                if live<all_nodes.len(){
                    // Copy only the live topology because the current native
                    // ready-wave planner requires contiguous typed nodes.
                    // Meter metadata before allocating, not the whole model.
                    for node in all_nodes.iter().filter(|node|node["id"].as_str().is_some_and(|id|edges.contains(id))){
                        let extent=crate::native_program::value_bytes(node,b.max_bytes,0)?;
                        b.reserve(extent.checked_add(64).ok_or("E_LIMIT: selective forward metadata")?)?;
                        b.charge(extent,c)?;pruned_nodes.push(node.clone());
                    }
                    b.acceleration.record_selective_forward(all_nodes.len()-live);
                    &pruned_nodes
                }else{all_nodes}
            }else{all_nodes};
            let mut values=Records::new();let mut gradients=Records::new();let mut merged=Records::new();
            let mut view=if b.acceleration.exact_view_observation()&&self.transfer.is_none()&&!trainable.is_empty(){
                let entries=stage["inputs"].as_object().map_or(0,|v|v.len())+stage["objectives"].as_array().map_or(0,|v|v.len());
                b.reserve((entries as u64).checked_mul(1024).ok_or("E_LIMIT: exact prepared view metadata")?)?;
                Some(json!({"schema":"asterion.actual-prepared-learning-view/1","inputs":{},"objectives":[]}))
            }else{None};
            for (input,location) in stage["inputs"].as_object().ok_or("E_MODEL: stage input bindings")?{
                if objective_edges.as_ref().is_some_and(|edges|!edges.contains(input.as_str())){continue;}
                let record=b.with_live_scope(|b|{
                    let d=signatures.get(input).ok_or("E_MODEL: unknown graph input")?;
                    let shape=integers(&d["shape"])?;
                    let raw=sample["fields"].pointer(location.as_str().ok_or("E_MODEL: actual sample input pointer")?).ok_or("E_EVIDENCE: required actual native sample field missing")?;
                    evidence_record(self.store,raw,d,&shape,parse,b,c)
                })?;
                if let Some(view)=&mut view{view["inputs"][input]=view_record(&record)?;}
                put(&mut values,input.clone(),record,b)?;
            }
            let mut ready=forward::ReadyGraph::new(nodes,signatures,locals,b,c)?;
            loop{
                let indices=ready.candidates();if indices.is_empty(){break;}
                let mut wave=None;for width in (2..=indices.len()).rev(){if let Some(records)=self.try_ready_wave(&indices[..width],nodes,&values,locals,catalog,source,b,c)?{wave=Some((width,records));break;}}
                if let Some((width,records))=wave{for(id,record)in records{put(&mut values,id,record,b)?;}for idx in &indices[..width]{ready.complete(*idx)?;}continue;}
                let idx=indices[0];let node=&nodes[idx];b.charge(1,c)?;let id=field(node,"id")?;
                if values.contains_key(id)||locals.contains_key(id)||signatures.contains_key(id){return Err("E_MODEL: duplicate acquisition edge identity".into());}
                let names=node["inputs"].as_array().ok_or("E_MODEL: actual acquisition edges")?;
                let input_names=names.iter().map(|name|name.as_str().ok_or("E_MODEL: edge identity")).collect::<std::result::Result<Vec<_>,_>>()?;
                let shape=integers(&node["shape"])?;let op=field(node,"op")?;
                let record=if !self.resident_fits(&input_names,&shape,&values,locals,false,b)?{
                    self.prepare_paged(&input_names,&mut values,locals,catalog,source,b,c)?;
                    b.with_live_scope(|b|{
                        let records=self.paged_records(&input_names,&values,locals,b)?;
                        let record=paged::run_forward(self.store,op,&records,&shape,&node["attrs"],b,c)?;
                        b.acceleration.record_paged(op,"forward");Ok(record)
                    })?
                }else{b.with_live_scope(|b|{
                    let args=input_names.iter().map(|name|self.value(name,&values,locals,catalog,source,b,c)).collect::<Result<Vec<_>>>()?;
                    let args=args.iter().collect::<Vec<_>>();
                    if forward::primitive_shape(op,&args,&node["attrs"])?!=shape{return Err("E_MODEL: acquisition primitive typed shape".into());}
                    b.reserve(bytes(extent(&shape)?,4)?.checked_add(256+8*shape.len()as u64).ok_or("E_LIMIT: streamed output")?)?;
                    let t=forward::primitive(op,&args,&node["attrs"],b,c)?;if t.shape!=shape{return Err("E_MODEL: actual acquisition activation shape".into());}
                    b.charge(bytes(t.values.len(),4)?,c)?;
                    // Keep the source edge, not a second copy, for small pure
                    // layout transforms. Never recompute approximate device
                    // output, or chain recomputation into an unbounded tape.
                    if matches!(op,"reshape"|"transpose"|"slice"|"pad"|"expand")&&names.len()==1&&
                        names[0].as_str().and_then(|n|values.get(n)).is_some_and(|r|r["nativeSpans"].is_array())&&
                        t.bytes()?.checked_add(args[0].bytes()?).is_some_and(|n|n<=(8<<20).min(b.max_bytes/16)){
                        Ok(json!({"recompute":true,"op":op,"inputs":names,"attrs":node["attrs"],"shape":shape,"sha256":activation_digest(&t,b,c)?}))
                    }else{self.store.save_f32(&t,b,c)}
                })?};
                put(&mut values,id.to_owned(),record,b)?;ready.complete(idx)?;
            }
            ready.finish()?;
            let mut loss=0.0;let mut artwork_reconstruction=None;let mut packed_reconstruction=None;
            for spec in stage["objectives"].as_array().ok_or("E_MODEL: stage objectives")?{
                let edge=graph["outputs"][field(spec,"output")?].as_str().ok_or("E_MODEL: objective output edge")?;
                let shape=self.edge_shape(edge,&values,locals)?;
                let target=sample["fields"].pointer(field(spec,"target")?).ok_or("E_EVIDENCE: actual objective target absent")?;
                let conversion=if matches!(spec["kind"].as_str(),Some("cross_entropy"|"ctc"))&&!matches!(target["dtype"].as_str(),None|Some("float32"|"f32"|"<f4"|"f32le")){json!({"conversion":{"to":"f32","from":["int8","int16","int32","int64","uint8","uint16","uint32","uint64"],"rounding":"exact","purpose":"lossless-integer-index"}})}else{Value::Null};
                let mask=spec["validity"].as_str().map(|p|sample["fields"].pointer(p).ok_or("E_EVIDENCE: validity evidence absent")).transpose()?;
                validate_image_protection_evidence(&shape,target,mask,spec)?;
                let use_paged=spec["kind"]!="ctc"&&bytes(extent(&shape)?,48)?.checked_add(2<<20).is_none_or(|v|v>b.max_bytes.saturating_sub(b.live_bytes)/2);
                let (v,record)=if use_paged{
                    self.prepare_paged(&[edge],&mut values,locals,catalog,source,b,c)?;
                    b.with_live_scope(|b|{
                        let prediction=self.paged_record(edge,&values,locals)?;
                        let target_shape=integers(&target["shape"])?;
                        let target_record=b.with_live_scope(|b|evidence_record(self.store,target,&conversion,&target_shape,parse,b,c))?;
                        b.reserve(meta(&target_record,b)?)?;
                        let validity=if let Some(mask)=mask{
                            let mask_shape=integers(&mask["shape"])?;
                            let v=b.with_live_scope(|b|evidence_record(self.store,mask,&Value::Null,&mask_shape,parse,b,c))?;
                            b.reserve(meta(&v,b)?)?;Some(v)
                        }else{None};
                        if let Some(view)=&mut view{
                            let mask=validity.as_ref().map(view_record).transpose()?;
                            view["objectives"].as_array_mut().ok_or("E_INVARIANT: prepared view objectives")?
                                .push(json!({"objective":spec,"target":view_record(&target_record)?,"validity":mask}));
                        }
                        let result=paged_objective::run(self.store,prediction,&target_record,validity.as_ref(),gradients.get(edge),spec,b,c)?;
                        b.acceleration.record_paged(field(spec,"kind")?,"objective");Ok(result)
                    })?
                }else{b.with_live_scope(|b|{
                    let prediction=self.value(edge,&values,locals,catalog,source,b,c)?;
                    b.reserve(bytes(prediction.values.len(),8)?.checked_add(4096).ok_or("E_LIMIT: targets and validity residency")?)?;
                    let target=parse(target,&conversion)?;
                    let validity=mask.map(|v|parse(v,&Value::Null)).transpose()?;
                    if let Some(view)=&mut view{
                        let target_view=view_tensor(&target,b,c)?;
                        let mask_view=validity.as_ref().map(|v|view_tensor(v,b,c)).transpose()?;
                        view["objectives"].as_array_mut().ok_or("E_INVARIANT: prepared view objectives")?
                            .push(json!({"objective":spec,"target":target_view,"validity":mask_view}));
                    }
                    let(v,mut g)=objective(&prediction,&target,validity.as_ref(),spec,b,c)?;
                    if let Some(prior)=gradients.get(edge){let mut old=load64(self.store,prior,b,c)?;if old.len()!=g.len(){return Err("E_INTEGRITY: objective adjoint shape".into());}
                        for(a,z)in old.iter_mut().zip(g){*a+=z;}g=old;}
                    Ok((v,self.store.save_f64(&g,&prediction.shape,b,c)?))
                })?};
                if stage["graph"]=="codec"&&spec["target"]=="/media"&&spec["kind"]=="l1"{
                    if spec["output"]=="reconstruction"{artwork_reconstruction=Some(v);}
                    if spec["output"]=="packed_texture_reconstruction"{packed_reconstruction=Some(v);}
                }
                loss+=v;put(&mut gradients,edge.to_owned(),record,b)?;
            }
            let response=if let Some(spec)=self.transfer.filter(|v|v["graph"]==stage["graph"]){
                let penalty=self.match_response(spec,nodes,&mut values,&mut gradients,locals,catalog,source,b,c)?;
                loss+=penalty;Some(penalty)
            }else{None};
            if !loss.is_finite(){return Err("E_NUMERIC: combined acquisition loss".into());}
            let prepared_view_digest=view.as_ref().map(|value|hash_value("native-exact-prepared-learning-view",value,b,c)).transpose()?;
            let packed_view=if packed_reconstruction.is_some(){if let Some(view)=&view{
                let target=view["objectives"].as_array().and_then(|rows|rows.iter().find(|row|row["objective"]["output"]=="packed_texture_reconstruction"))
                    .ok_or("E_INTEGRITY: exact packed prepared objective")?;
                let only=json!({"objectives":[target["objective"]]});
                let observed=objective_ancestors(graph,&only,b,c)?;
                let mut inputs=serde_json::Map::new();
                for name in graph["inputs"].as_object().ok_or("E_MODEL: packed input roster")?.keys(){
                    if observed.contains(name.as_str()){
                        inputs.insert(name.clone(),view["inputs"].get(name).ok_or("E_INTEGRITY: actual packed input descriptor")?.clone());
                    }
                }
                Some(hash_value("native-exact-packed-original-objective",&json!({"inputs":inputs,"objective":target}),b,c)?)
            }else{None}}else{None};
            if trainable.is_empty(){
                // Retain a forward observation, discard all scratch adjoints.
                let digest=hash_value("native-acquisition-objectives",&objective_identity(stage,self.transfer),b,c)?;
                for key in values.keys().cloned().collect::<Vec<_>>(){remove(&mut values,&key,b)?;}
                for key in gradients.keys().cloned().collect::<Vec<_>>(){remove(&mut gradients,&key,b)?;}
                self.prune(&values,&gradients,&merged,b,c)?;
                return Ok(json!({"step":step+1,"stage":field(stage,"name")?,"sample":ordinal,"evidence":sample["evidence"],
                    "loss":loss,"gradientNorm":0.0,"objective":digest,"optimizerSkipped":true}))
            }
            // Forward influence of admitted trainable parameters defines
            // the reverse computation closure. Inputs and frozen parameters
            // can still serve as forward operands, but do not need their
            // own adjoint unless an active parameter lies upstream.
            let active_path=if b.acceleration.selective_training(){
                let mut needed=BTreeSet::<&str>::new();
                for (local,d) in locals{
                    b.charge(1,c)?;
                    if trainable.contains(field(d,"acquisitionKey")?){
                        b.reserve(96+local.len()as u64)?;needed.insert(local.as_str());
                    }
                }
                for node in nodes{
                    b.charge(1,c)?;let op=field(node,"op")?;
                    let inputs=node["inputs"].as_array().ok_or("E_MODEL: selective reverse edges")?;
                    if inputs.iter().enumerate().any(|(i,input)|
                        !matches!(op,"constant"|"position_grid"|"not_equal"|"threshold_mask")&&
                        !(op=="embedding"&&i==0)&&!(op=="attention"&&i==3)&&input.as_str().is_some_and(|edge|needed.contains(edge))){
                        let id=field(node,"id")?;b.reserve(96+id.len()as u64)?;needed.insert(id);
                    }
                }
                Some(needed)
            }else{None};
            // Reverse traversal counts graph nodes, never sampled corpus rows.
            let mut reverse_index=0usize;
            while reverse_index<nodes.len(){
                let indices=(reverse_index..(reverse_index+3).min(nodes.len())).map(|i|nodes.len()-1-i).collect::<Vec<_>>();
                let mut wave=None;for width in (2..=indices.len()).rev(){if let Some(records)=self.try_reverse_wave(&indices[..width],nodes,&values,&gradients,locals,catalog,source,active_path.as_ref(),b,c)?{wave=Some((width,records));break;}}
                if let Some((width,records))=wave{
                    for(id,edges)in records{remove(&mut gradients,&id,b)?;for(name,record)in edges{put(&mut gradients,name,record,b)?;}remove(&mut values,&id,b)?;}
                    reverse_index+=width;self.prune(&values,&gradients,&merged,b,c)?;continue;
                }
                let node=&nodes[indices[0]];b.charge(1,c)?;let id=field(node,"id")?;
                if let Some(adjoint)=gradients.get(id).filter(|_|active_path.as_ref().is_none_or(|paths|paths.contains(id))){
                    let names=node["inputs"].as_array().ok_or("E_MODEL: reverse edges")?.iter().map(|v|v.as_str().ok_or("E_MODEL: reverse edge identity")).collect::<std::result::Result<Vec<_>,_>>()?;
                    let shape=integers(&node["shape"])?;let op=field(node,"op")?;
                    let differentiable=|i:usize|!matches!(op,"constant"|"position_grid"|"not_equal"|"threshold_mask")&&!(op=="embedding"&&i==0)&&!(op=="attention"&&i==3);
                    let needed=|i:usize|differentiable(i)&&active_path.as_ref().is_none_or(|paths|paths.contains(names[i]));
                    let omitted=(0..names.len()).filter(|i|differentiable(*i)&&!needed(*i)).count();
                    let partial=omitted>0;
                    if partial{b.acceleration.record_selective_reverse(omitted,false);}
                    let records=if !self.resident_fits(&names,&shape,&values,locals,true,b)?{
                        self.prepare_paged(&names,&mut values,locals,catalog,source,b,c)?;
                        b.with_live_scope(|b|{
                            let records=self.paged_records(&names,&values,locals,b)?;
                            let mut unique=Vec::<&str>::new();let mut mapping=Vec::new();let mut groups=Vec::new();
                            for(i,name)in names.iter().enumerate(){
                                if !needed(i){mapping.push(None);continue;}
                                if let Some(group)=unique.iter().position(|v|v==name){mapping.push(Some(group));continue;}
                                let group=unique.len();unique.push(name);mapping.push(Some(group));
                                groups.push((integers(&records[i]["shape"])?,gradients.get(*name)));
                            }
                            let out=paged::run_backward(self.store,op,&records,&shape,adjoint,&node["attrs"],&groups,&mapping,b,c)?;
                            if out.len()!=unique.len(){return Err("E_INVARIANT: paged adjoint group coverage".into());}
                            b.acceleration.record_paged(op,"backward");Ok(unique.into_iter().map(str::to_owned).zip(out).collect::<Vec<_>>())
                        })?
                    }else{b.with_live_scope(|b|{
                        let gradient=load64(self.store,adjoint,b,c)?;
                        let args=names.iter().map(|name|self.value(name,&values,locals,catalog,source,b,c)).collect::<Result<Vec<_>>>()?;
                        let refs=args.iter().collect::<Vec<_>>();let output=self.value(id,&values,locals,catalog,source,b,c)?;let op=field(node,"op")?;
                        let differentiable=|i:usize|!matches!(op,"constant"|"position_grid"|"not_equal"|"threshold_mask")&&!(op=="embedding"&&i==0)&&!(op=="attention"&&i==3);
                        let mut accum=BTreeMap::<&str,(usize,Vec<f64>)>::new();
                        for (i,name) in names.iter().enumerate(){
                            if !needed(i)||accum.contains_key(name){continue;}
                            let n=args[i].values.len();
                            let v=if let Some(record)=gradients.get(*name){load64(self.store,record,b,c)?}else{b.reserve(bytes(n,8)?.checked_add(256).ok_or("E_LIMIT: streamed adjoint")?)?;vec![0.0;n]};
                            if v.len()!=n{return Err("E_INTEGRITY: accumulated adjoint shape".into());}accum.insert(*name,(i,v));
                        }
                        let disjoint_bias=op=="linear"&&names.len()==3&&names[2]!=names[0]&&names[2]!=names[1];
                        if !partial&&op=="attention"&&names.len()>=3&&names[0]!=names[1]&&names[0]!=names[2]&&names[1]!=names[2]{
                            let mut q=accum.remove(names[0]).ok_or("E_INVARIANT: attention query edge")?;
                            let mut k=accum.remove(names[1]).ok_or("E_INVARIANT: attention key edge")?;
                            let mut v=accum.remove(names[2]).ok_or("E_INVARIANT: attention value edge")?;
                            crate::owned_backward::backward_attention_disjoint(&refs,&output,&gradient,&node["attrs"],b,c,
                                [&mut q.1,&mut k.1,&mut v.1])?;
                            accum.insert(names[0],q);accum.insert(names[1],k);accum.insert(names[2],v);
                        }else{
                            let mut add=|argument:usize,index:usize,value:f64|->Result<()>{
                                if !value.is_finite(){return Err("E_NUMERIC: nonfinite derivative".into());}
                                if !differentiable(argument){if value!=0.0{return Err("E_INVARIANT: discrete input derivative".into());}return Ok(());}
                                if !needed(argument){return Ok(())}
                                let target=accum.get_mut(names[argument]).ok_or("E_INVARIANT: admitted adjoint")?.1.get_mut(index).ok_or("E_INVARIANT: derivative index")?;
                                *target+=value;if !target.is_finite(){return Err("E_NUMERIC: accumulated derivative overflow".into());}Ok(())
                            };
                            if partial{
                                let selected=(0..names.len()).map(needed).collect::<Vec<_>>();
                                crate::owned_backward::backward_selected(op,&refs,&output,&gradient,&node["attrs"],&selected,b,c,&mut add)?;
                            }else{
                                crate::owned_backward::backward_with_disjoint_bias(op,&refs,&output,&gradient,&node["attrs"],disjoint_bias,b,c,&mut add)?;
                            }
                        }
                        let mut saved=Vec::new();for(name,(i,v))in accum{let r=record64(self.store,&v,&args[i].shape,b,c)?;b.reserve(meta(&r,b)?)?;saved.push((name.to_owned(),r));}Ok(saved)
                    })?};
                    remove(&mut gradients,id,b)?;
                    for (name,record) in records{put(&mut gradients,name,record,b)?;}
                }else if gradients.contains_key(id)&&active_path.as_ref().is_some_and(|paths|!paths.contains(id)){
                    b.acceleration.record_selective_reverse(0,true);
                }
                // An objective on a completely frozen branch still reports
                // its forward loss but its unused gradient is discarded.
                remove(&mut gradients,id,b)?;
                remove(&mut values,id,b)?;
                // Drop consumed graph edges, never an input-generation span.
                if reverse_index%16==15{self.prune(&values,&gradients,&merged,b,c)?;}reverse_index+=1;
            }
            for (local,d) in locals{
                let name=field(d,"acquisitionKey")?;if !trainable.contains(name){continue;}
                if let Some(record)=gradients.get(local){
                    let combined=b.with_live_scope(|b|{
                        if let Some(prior)=merged.get(name){
                            paged::merge(self.store,prior,record,b,c)
                        }else{b.reserve(meta(record,b)?)?;Ok(record.clone())}
                    })?;
                    put(&mut merged,name.to_owned(),combined,b)?;
                }
            }
            if merged.is_empty(){return Err("E_EVIDENCE: objective has no differentiable path to a selected owned parameter".into());}
            for key in values.keys().cloned().collect::<Vec<_>>(){remove(&mut values,&key,b)?;}
            for key in gradients.keys().cloned().collect::<Vec<_>>(){remove(&mut gradients,&key,b)?;}
            self.prune(&values,&gradients,&merged,b,c)?;
            let mut sum=0.0f64;for record in merged.values(){self.store.accumulate_squares(record,&mut sum,b,c)?;}
            let norm=libm::sqrt(sum);if !norm.is_finite(){return Err("E_NUMERIC: finite observed gradient norm required".into());}
            let [rate,decay,beta1,beta2,epsilon,clipping]=controls;
            let scale=(clipping/(norm+1e-6)).min(1.0);
            let digest=hash_value("native-acquisition-objectives",&objective_identity(stage,self.transfer),b,c)?;
            // All adjoints and the global clipping scale are now frozen. Each
            // update consumes the same pre-step parameter generation. No later
            // derivative can observe a partially updated parameter.
            if let Some(key)=attenuate{
                if merged.len()<2||!merged.contains_key(key)||rate<2e-10{
                    return Err("E_INTEGRITY: isolated learning-rate comparison changed its active gradient set".into())
                }
            }
            for name in merged.keys().cloned().collect::<Vec<_>>(){
                // Keep the full shared gradient norm, moments and every
                // optimizer clock identical to the declared-rate control.
                let rate=if attenuate==Some(name.as_str()){rate*0.5}else{rate};
                let record=merged.get(&name).ok_or("E_INVARIANT: exact staged gradient")?;
                let old=self.rows.get(&name).ok_or("E_INVARIANT: streamed selected parameter state")?;
                let next_step=old["step"].as_u64().ok_or("E_INTEGRITY: optimizer step")?.checked_add(1).ok_or("E_LIMIT: optimizer step")?;
                let old_m=numerical_meta([&old["tensor"],&old["first"],&old["second"]],b)?;
                let c1=1.0-libm::pow(beta1,next_step as f64);let c2=1.0-libm::pow(beta2,next_step as f64);
                let next=b.with_live_scope(|b|self.store.update_adamw(old,record,[rate,decay,beta1,beta2,epsilon,0.0,scale,c1,c2],b,c))?;
                let new_m=numerical_meta(next.iter(),b)?;b.reserve(new_m)?;
                let row=self.rows.get_mut(&name).ok_or("E_INVARIANT: streamed selected parameter state")?;
                lineage.record(&name,&mut row["acquisition"],&sample["evidence"],&digest,b,c)?;
                let [tensor,first,second]=next;
                row["step"]=json!(next_step);row["tensor"]=tensor;row["first"]=first;row["second"]=second;
                b.release(old_m);self.held=self.held.checked_sub(old_m).and_then(|v|v.checked_add(new_m)).ok_or("E_LIMIT: retained checkpoint metadata")?;
                changed.insert(name.clone());remove(&mut merged,&name,b)?;
            }
            self.prune(&values,&gradients,&merged,b,c)?;
            let mut observed=json!({"step":step+1,"stage":field(stage,"name")?,"sample":ordinal,"evidence":sample["evidence"],"loss":loss,"gradientNorm":norm,"objective":digest});
            let packed=packed_reconstruction.zip(packed_view.as_deref()).and_then(|(loss,local)|crate::owned_artwork_corpus::replay::packed_observation(sample,stage,graph,loss,prepared_view_digest.as_deref(),local));
            if let Some(value)=packed.or_else(||artwork_reconstruction.and_then(|loss|crate::owned_artwork_corpus::replay::observation(sample,stage,loss,prepared_view_digest.as_deref()))){observed["artworkLocalizedReconstruction"]=value;}
            if let Some(value)=prepared_view_digest{observed["preparedViewDigest"]=json!(value);}
            if let Some(value)=response{observed["responseLoss"]=json!(value);}
            Ok(observed)
        })();
        // On error the caller aborts the invocation; no output checkpoint is
        // published. The signed input generation remains intact.
        b.live_bytes=base;
        let result=result?;
        if self.held>=previous{b.reserve(self.held-previous)?;}else{b.release(previous-self.held);}
        b.reserve(lineage.held.checked_sub(before).ok_or("E_INVARIANT: retained lineage grew during update")?)?;
        Ok(result)
    }
}

#[path="owned_learning_experiment.rs"]
mod experiment;

#[path="owned_response_transfer.rs"]
mod response_transfer;
