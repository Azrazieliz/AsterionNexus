//! Typed binary spans and sandboxed operational components. Payload bytes never
//! pass through JSON, and a component receives only explicitly bound immutable
//! spans, not package handles, paths, or ambient resource lookup capabilities.
use crate::{canonical,component::{check,Sandbox},execution_budget::ExecutionBudget,
    executor::Environment,persistence::{hash,ident,Delta},session::{string,Session},Package,Result};
use serde_json::{json,Map,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeMap,io::{Read,Write},sync::atomic::AtomicBool};
use wasmi::Val;

pub const ABI:&str="wasm/buffers-v1";
const MAX_PORTS:usize=256;
const MAX_CONTRACT:usize=65_536;
const WINDOW:usize=1<<20;

fn interface(value:&Value)->Result<&str> {
    value.as_str().filter(|s|!s.is_empty()&&s.len()<=180).ok_or_else(||"E_TYPE: binary interface".into())
}
fn contract(value:&Value)->Result<()> {
    if !value.is_object()||canonical(value)?.len()>MAX_CONTRACT{return Err("E_TYPE: binary contract".into());}
    Ok(())
}

/// A recognized layout has exact byte semantics. Other structured contracts
/// remain opaque and are not represented as a validated numerical encoding.
fn layout(value:&Value)->Result<Option<(u64,u64)>> {
    contract(value)?;
    if value["schema"]!="array/1"{return Ok(None);}
    if value["layout"]!="row-major"{return Err("E_CAPABILITY: array layout".into());}
    let bytes=match value["dtype"].as_str(){
        Some("u8"|"i8")=>1,Some("u16le"|"i16le"|"f16le"|"bf16le")=>2,
        Some("u32le"|"i32le"|"f32le")=>4,Some("u64le"|"i64le"|"f64le")=>8,
        _=>return Err("E_CAPABILITY: array encoding".into()),
    };
    let shape=value["shape"].as_array().filter(|a|a.len()<=32).ok_or("E_TYPE: binary array rank")?;
    let mut count=1u64;
    for dim in shape {
        let dim=dim.as_u64().filter(|n|*n<=9_007_199_254_740_991).ok_or("E_TYPE: binary array dimension")?;
        count=count.checked_mul(dim).filter(|n|*n<=9_007_199_254_740_991).ok_or("E_LIMIT: binary array extent")?;
    }
    let length=count.checked_mul(bytes).filter(|n|*n<=9_007_199_254_740_991).ok_or("E_LIMIT: binary array byte extent")?;
    Ok(Some((length,bytes)))
}
fn validate_extent(value:&Value,offset:u64,length:u64)->Result<()> {
    if let Some((required,alignment))=layout(value)? {
        if required!=length||offset%alignment!=0{return Err("E_TYPE: binary array byte extent or alignment".into());}
    }
    Ok(())
}

/// A revision-pinned immutable span. `range` verifies the underlying container
/// chunks; `verify` additionally checks the full declared span digest.
pub struct BinarySpan<'a> {
    package:&'a Package,
    pub address:String,
    pub revision:String,
    pub object_hash:String,
    pub resource:String,
    pub offset:u64,
    pub byte_length:u64,
    pub sha256:String,
    pub interface:String,
    pub contract:Value,
}
impl<'a> BinarySpan<'a> {
    pub fn open(env:&Environment<'a>,caller:&str,address:&str)->Result<Self> {
        let object=env.resolve(caller,address)?;
        if object["type"]!="core:binary"||object["value"]["version"]!=1{return Err("E_TYPE: binary descriptor version".into());}
        let (owner,id)=address.split_once('/').ok_or("E_SCOPE")?;
        let (package,revision,manifest)=env.snapshot(owner)?;
        let value=&object["value"];
        let resource=string(value,"resource")?;
        let offset=value.get("offset").map_or(Some(0),Value::as_u64).ok_or("E_TYPE: binary offset")?;
        let length=value["byteLength"].as_u64().ok_or("E_TYPE: binary byte length")?;
        let size=manifest["resources"][resource]["size"].as_u64().ok_or("E_DEP: binary resource")?;
        if !ident(resource)||offset.checked_add(length).is_none_or(|end|end>size){return Err("E_RANGE: binary resource extent".into());}
        if !crate::schema::digest(&value["sha256"]){return Err("E_TYPE: binary digest".into());}
        validate_extent(&value["contract"],offset,length)?;
        Ok(Self{package,address:address.into(),revision:revision.into(),
            object_hash:manifest["objects"][id].as_str().ok_or("E_INTEGRITY: binary object pin")?.into(),
            resource:resource.into(),offset,byte_length:length,sha256:string(value,"sha256")?.into(),
            interface:interface(&value["interface"])?.into(),contract:value["contract"].clone()})
    }
    pub fn describe(&self)->Value {
        json!({"address":self.address,"revision":self.revision,"objectHash":self.object_hash,
            "resource":self.resource,"offset":self.offset,"byteLength":self.byte_length,"sha256":self.sha256,
            "interface":self.interface,"contract":self.contract,"wholeSpanDigestVerified":false,
            "layoutValidation":if self.contract["schema"]=="array/1"{"exact array extent and alignment"}else{"opaque structured contract"},
            "qualification":"storage contract only; no reconstruction, generalization, or quality claim"})
    }
    pub fn range(&self,start:u64,end:u64,mut sink:impl Write,cancel:&AtomicBool)->Result<()> {
        if start>end||end>self.byte_length{return Err("E_RANGE: binary span".into());}
        let mut at=start;
        while at<end {
            check(cancel)?;let next=(at+WINDOW as u64).min(end);
            self.package.range(&self.revision,&self.resource,self.offset+at,self.offset+next,&mut sink)?;
            at=next;
        }
        check(cancel)
    }
    pub fn verify(&self,cancel:&AtomicBool)->Result<Value> {
        struct Hasher(Sha256);
        impl Write for Hasher {
            fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{self.0.update(bytes);Ok(bytes.len())}
            fn flush(&mut self)->std::io::Result<()>{Ok(())}
        }
        let mut h=Hasher(Sha256::new());self.range(0,self.byte_length,&mut h,cancel)?;
        if format!("{:x}",h.0.finalize())!=self.sha256{return Err("E_INTEGRITY: binary span digest".into());}
        let mut result=self.describe();result["wholeSpanDigestVerified"]=json!(true);Ok(result)
    }
    fn stage(&self,sandbox:&mut Sandbox,ptr:usize,cancel:&AtomicBool)->Result<()> {
        let mut h=Sha256::new();let mut at=0;
        while at<self.byte_length {
            check(cancel)?;let next=(at+WINDOW as u64).min(self.byte_length);
            let mut raw=Vec::with_capacity((next-at)as usize);
            self.range(at,next,&mut raw,cancel)?;
            sandbox.write(ptr+at as usize,&raw)?;h.update(&raw);at=next;
        }
        if format!("{:x}",h.finalize())!=self.sha256{return Err("E_INTEGRITY: binary input digest".into());}
        Ok(())
    }
}

fn ports<'a>(descriptor:&'a Value,key:&str)->Result<&'a Map<String,Value>> {
    let ports=descriptor[key].as_object().filter(|m|m.len()<=MAX_PORTS).ok_or("E_TYPE: binary ports")?;
    for (name,port) in ports {
        if !ident(name){return Err("E_TYPE: binary port name".into());}
        interface(&port["interface"])?;contract(&port["contract"])?;layout(&port["contract"])?;
        if port.get("maxBytes").is_some_and(|v|v.as_u64().is_none()){return Err("E_TYPE: binary port bound".into());}
    }
    Ok(ports)
}
fn matches_type(value:&Value,kind:&Value)->bool {
    match kind.as_str(){
        Some("int")=>value.as_i64().is_some_and(|n|n.unsigned_abs()<=9_007_199_254_740_991),
        Some("bool")=>value.is_boolean(),Some("string")=>value.is_string(),Some("record")=>value.is_object(),
        Some("list")=>value.is_array(),Some("json")=>true,_=>false,
    }
}
fn bound(port:&Value,length:u64)->Result<()> {
    if port.get("maxBytes").is_some_and(|max|max.as_u64().is_none_or(|n|length>n)){
        return Err("E_LIMIT: declared binary port extent".into());
    }
    validate_extent(&port["contract"],0,length)
}
fn region(offset:u64,length:u64,available:usize)->Result<(usize,usize)> {
    let end=offset.checked_add(length).filter(|n|*n<=available as u64).ok_or("E_RANGE: component memory span")?;
    Ok((usize::try_from(offset)?,usize::try_from(end)?))
}
fn overlaps(a:(usize,usize),b:(usize,usize))->bool{a.0<a.1&&b.0<b.1&&a.0<b.1&&b.0<a.1}
fn allocate(sandbox:&mut Sandbox,length:usize,allocated:&mut Vec<(usize,usize)>)->Result<usize> {
    let mut out=[Val::I32(0)];sandbox.call("asterion_alloc",&[Val::I32(i32::try_from(length)?)],&mut out)?;
    let ptr=match out[0]{Val::I32(ptr)=>ptr as u32 as u64,_=>return Err("E_TYPE: binary allocator result".into())};
    let span=region(ptr,length as u64,sandbox.memory_len()?)?;
    if allocated.iter().any(|r|overlaps(*r,span)){return Err("E_COMPONENT: overlapping input allocation".into());}
    allocated.push(span);Ok(span.0)
}

struct Computed {
    value:Value,
    receipt:Value,
    buffers:BTreeMap<String,(Value,Vec<u8>)>,
}
fn execute(env:&Environment,address:&str,inputs:&Value,budget:&ExecutionBudget,cancel:&AtomicBool)->Result<Computed> {
    check(cancel)?;
    let object=env.resolve(env.root_id(),address)?;
    if object["type"]!="component:wasm"||object["value"]["abi"]!=ABI{return Err("E_COMPONENT: binary component required".into());}
    let owner=address.split_once('/').ok_or("E_SCOPE")?.0;
    let (package,revision,_)=env.snapshot(owner)?;let descriptor=&object["value"];
    let binary_inputs=ports(descriptor,"binaryInputs")?;let binary_outputs=ports(descriptor,"binaryOutputs")?;
    let types=descriptor["inputs"].as_object().filter(|m|m.len()<=MAX_PORTS).ok_or("E_TYPE: component inputs")?;
    let input=inputs.as_object().filter(|m|m.keys().eq(types.keys())).ok_or("E_TYPE: component input names")?;
    if !types.iter().all(|(k,t)|matches_type(&input[k],t))||binary_inputs.keys().any(|k|!types.contains_key(k)){
        return Err("E_TYPE: component input contract".into());
    }
    // Binary ABI pre/postconditions need an explicit evaluator; silently
    // ignoring expression contracts would weaken authored authority.
    if ["requires","ensures"].iter().any(|k|descriptor.get(k).is_some_and(|v|v.as_array().is_none_or(|a|!a.is_empty()))){
        return Err("E_CAPABILITY: binary component expression conditions require a declared evaluator".into());
    }
    let mut spans=BTreeMap::new();let mut total=0u64;let mut values=inputs.clone();
    for (name,port) in binary_inputs {
        let binding=input[name].as_object().filter(|m|m.len()==1).ok_or("E_TYPE: explicit binary binding")?;
        let source=binding.get("binary").and_then(Value::as_str).ok_or("E_TYPE: binary binding address")?;
        // The trusted caller explicitly passes this one root-visible span;
        // the component gains neither a package handle nor transitive access.
        let span=BinarySpan::open(env,env.root_id(),source)?;
        if span.interface!=interface(&port["interface"])?||span.contract!=port["contract"]{
            return Err("E_TYPE: binary conditioning interface or contract".into());
        }
        bound(port,span.byte_length)?;
        total=total.checked_add(span.byte_length).filter(|n|*n<=budget.wasm.input_bytes as u64)
            .ok_or("E_LIMIT: component binary input budget")?;
        spans.insert(name.clone(),span);values.as_object_mut().ok_or("E_TYPE")?.remove(name);
    }
    let mut sandbox=Sandbox::new(package,revision,descriptor,&budget.wasm,cancel)?;
    let mut allocated=vec![];let mut buffers=Map::new();let mut pins=Map::new();
    for (name,span) in spans {
        let ptr=allocate(&mut sandbox,usize::try_from(span.byte_length)?,&mut allocated)?;
        span.stage(&mut sandbox,ptr,cancel)?;
        buffers.insert(name.clone(),json!({"offset":ptr,"byteLength":span.byte_length,
            "interface":span.interface,"contract":span.contract}));
        let mut pin=span.describe();pin["wholeSpanDigestVerified"]=json!(true);pins.insert(name,pin);
    }
    let request=canonical(&json!({"version":1,"values":values,"buffers":buffers}))?.into_bytes();
    if request.len()>budget.wasm.metadata_bytes{return Err("E_LIMIT: component request metadata".into());}
    let ptr=allocate(&mut sandbox,request.len(),&mut allocated)?;sandbox.write(ptr,&request)?;
    let mut out=[Val::I64(0)];sandbox.call(string(descriptor,"export")?,
        &[Val::I32(i32::try_from(ptr)?),Val::I32(i32::try_from(request.len())?)],&mut out)?;
    let packed=match out[0]{Val::I64(bits)=>bits as u64,_=>return Err("E_TYPE: binary ABI return".into())};
    let metadata_len=(packed&0xffffffff)as usize;
    if metadata_len>budget.wasm.metadata_bytes{return Err("E_LIMIT: component response metadata".into());}
    let envelope=region(packed>>32,metadata_len as u64,sandbox.memory_len()?)?;
    let mut raw=vec![0;metadata_len];sandbox.read(envelope.0,&mut raw)?;
    let response:Value=serde_json::from_slice(&raw)?;
    if canonical(&response)?.as_bytes()!=raw{return Err("E_ENCODING: noncanonical binary component response".into());}
    if response["version"]!=1||response.as_object().is_none_or(|m|m.len()!=3)
        ||response.get("value").is_none()||!matches_type(&response["value"],&descriptor["output"]){
        return Err("E_TYPE: binary response envelope".into());
    }
    let output=response["buffers"].as_object().filter(|m|m.keys().eq(binary_outputs.keys())).ok_or("E_TYPE: binary output ports")?;
    let mut ranges=vec![envelope];let mut payloads=BTreeMap::new();let mut total_output=0u64;
    for (name,port) in binary_outputs {
        let value=&output[name];
        if value["interface"]!=port["interface"]||value["contract"]!=port["contract"]{
            return Err("E_TYPE: binary output interface or contract".into());
        }
        let length=value["byteLength"].as_u64().ok_or("E_TYPE: binary output extent")?;bound(port,length)?;
        total_output=total_output.checked_add(length).filter(|n|*n<=budget.wasm.output_bytes as u64)
            .ok_or("E_LIMIT: component binary output budget")?;
        let span=region(value["offset"].as_u64().ok_or("E_TYPE: binary output offset")?,length,sandbox.memory_len()?)?;
        if ranges.iter().any(|r|overlaps(*r,span)){return Err("E_COMPONENT: overlapping output or metadata spans".into());}
        ranges.push(span);
        let mut data=vec![0;usize::try_from(length)?];
        for (i,chunk) in data.chunks_mut(WINDOW).enumerate(){check(cancel)?;sandbox.read(span.0+i*WINDOW,chunk)?;}
        payloads.insert(name.clone(),(port.clone(),data));
    }
    let mut receipt=sandbox.receipt(descriptor,&budget.wasm)?;
    receipt["componentAddress"]=json!(address);receipt["componentRevision"]=json!(revision);
    receipt["componentObjectHash"]=json!(hash(canonical(&object)?.as_bytes()));
    receipt["inputs"]=Value::Object(pins);receipt["values"]=values;
    receipt["inputBytes"]=json!(total);receipt["outputBytes"]=json!(total_output);
    receipt["transport"]=json!(ABI);receipt["executionBudget"]=budget.describe();
    check(cancel)?;
    Ok(Computed{value:response["value"].clone(),receipt,buffers:payloads})
}

struct OutputReader<'a>{bytes:&'a [u8],position:usize,cancel:&'a AtomicBool}
impl Read for OutputReader<'_>{
    fn read(&mut self,out:&mut [u8])->std::io::Result<usize>{
        check(self.cancel).map_err(|e|std::io::Error::other(e.to_string()))?;
        let n=out.len().min(self.bytes.len()-self.position);out[..n].copy_from_slice(&self.bytes[self.position..self.position+n]);
        self.position+=n;Ok(n)
    }
}

/// One host-granted transaction; errors cannot publish partial binary results.
pub fn materialize(s:&mut Session,q:&Value,cancel:&AtomicBool)->Result<Value> {
    check(cancel)?;s.require_root_write()?;
    if !s.wasm{return Err("E_PERMISSION: compute.wasm requires explicit host grant".into());}
    if q["expected"]!=s.revision{return Err("E_CONFLICT: exact component materialization revision".into());}
    let id=string(q,"id")?;
    if !ident(id)||s.manifest["objects"].get(id).is_some(){return Err("E_COLLISION: component result identity".into());}
    let base=s.revision.clone();let owner=string(&s.manifest,"id")?.to_owned();
    let budget=ExecutionBudget::from_request(q.get("executionBudget"))?;
    let computed={
        let env=s.env()?;let object=env.resolve(env.root_id(),string(q,"address")?)?;
        for name in ports(&object["value"],"binaryOutputs")?.keys(){
            let output=format!("{id}.Output.{name}");
            if !ident(&output)||s.manifest["objects"].get(&output).is_some()||s.manifest["resources"].get(&output).is_some(){
                return Err("E_COLLISION: binary result identity".into());
            }
        }
        execute(&env,string(q,"address")?,&q["inputs"],&budget,cancel)?
    };
    let mut receipt=computed.receipt;let mut objects=vec![];let mut outputs=Map::new();let mut names=vec![];
    for (name,(port,data)) in &computed.buffers {
        check(cancel)?;let output=format!("{id}.Output.{name}");let digest=hash(data);
        objects.push(json!({"id":output,"type":"core:binary","authority":"fixed","refs":[],"value":{
            "version":1,"resource":output,"offset":0,"byteLength":data.len(),"sha256":digest,
            "interface":port["interface"],"contract":port["contract"]}}));
        outputs.insert(name.clone(),json!({"binary":format!("{owner}/{output}"),"sha256":digest,
            "byteLength":data.len(),"interface":port["interface"],"contract":port["contract"]}));
        names.push(output);
    }
    receipt["outputs"]=Value::Object(outputs);receipt["inputRevision"]=json!(base);
    receipt["value"]=computed.value;
    objects.push(json!({"id":id,"type":"component:result","authority":"fixed","refs":[],
        "value":{"version":1,"receipt":receipt}}));
    let mut streams=names.iter().zip(computed.buffers.values()).map(|(name,(_,bytes))|
        (name.as_str(),OutputReader{bytes,position:0,cancel})).collect::<Vec<_>>();
    let resources=streams.iter_mut().map(|(name,stream)|(*name,stream as &mut dyn Read)).collect();
    check(cancel)?;
    let revision=s.package.commit(&s.branch,&base,"binary-component-materialization",Delta{objects:&objects,resources,..Default::default()})?;
    s.root=revision.clone();s.switch(&revision)?;
    receipt["revision"]=json!(revision);receipt["result"]=json!(format!("{owner}/{id}"));receipt["committed"]=json!(true);
    Ok(receipt)
}

pub fn request(s:&Session,q:&Value,cancel:&AtomicBool)->Result<Value> {
    check(cancel)?;let env=s.env()?;
    match string(q,"method")? {
        "binaryDescribe"=>Ok(BinarySpan::open(&env,env.root_id(),string(q,"address")?)?.describe()),
        "binaryVerify"=>BinarySpan::open(&env,env.root_id(),string(q,"address")?)?.verify(cancel),
        "componentDescribe"=>{
            let address=string(q,"address")?;let object=env.resolve(env.root_id(),address)?;
            if object["type"]!="component:wasm"{return Err("E_TYPE: component descriptor".into());}
            let owner=address.split_once('/').ok_or("E_SCOPE")?.0;let (p,rev,_)=env.snapshot(owner)?;
            let budget=ExecutionBudget::from_request(q.get("executionBudget"))?;
            let mut result=crate::component::describe(p,rev,&object["value"],&budget.wasm)?;
            result["address"]=json!(address);result["revision"]=json!(rev);result["grantAvailable"]=json!(s.wasm);
            if object["value"]["abi"]==ABI {
                result["binaryInputs"]=json!(ports(&object["value"],"binaryInputs")?);
                result["binaryOutputs"]=json!(ports(&object["value"],"binaryOutputs")?);
            }
            Ok(result)
        }
        _=>Err("E_CAPABILITY: binary request".into()),
    }
}
