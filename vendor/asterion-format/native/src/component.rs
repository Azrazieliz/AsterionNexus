//! No WASI, filesystem, network or host function imports. Fuel is granted in cancellable slices.
use crate::{canonical, execution_budget::ComponentBudget, persistence::hash, Package, Result};
use serde_json::{json, Value};
use std::sync::atomic::{AtomicBool, Ordering};
use wasmi::{Config, EnforcedLimits, Engine, Instance, Linker, Module, ResumableCall,
    Store, StoreLimits, StoreLimitsBuilder, Val};
pub const BACKEND: &str = "wasmi/0.46.0";

pub(crate) fn check(cancel:&AtomicBool)->Result<()> {
    if cancel.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}

/// Resource requirements may be inspected without loading or executing code.
pub fn describe(p:&Package,rev:&str,d:&Value,budget:&ComponentBudget)->Result<Value> {
    let m=p.manifest(rev)?;
    let name=d["resource"].as_str().ok_or("E_DEP: component resource")?;
    let size=m["resources"][name]["size"].as_u64().ok_or("E_DEP: component resource extent")?;
    let memory=d["memory"].as_u64().ok_or("E_TYPE: component memory")?;
    let fuel=d["fuel"].as_u64().ok_or("E_TYPE: component fuel")?;
    let mut exceeded=vec![];
    for (metric,required,limit) in [("moduleBytes",size,budget.module_bytes as u64),
        ("memoryBytes",memory,budget.memory_bytes as u64),("fuel",fuel,budget.fuel)] {
        if required>limit{exceeded.push(json!({"metric":metric,"required":required,"limit":limit}));}
    }
    let compatible=d["backend"]==BACKEND||d["compatibleBackends"].as_array().is_some_and(|a|a.iter().any(|v|v==BACKEND));
    let abi=matches!(d["abi"].as_str(),Some("wasm/i32-v1"|"wasm/packed-json-v1"|"wasm/buffers-v1"));
    Ok(json!({"backend":BACKEND,"abi":d["abi"],"compatibleBackend":compatible,"supportedAbi":abi,
        "required":{"moduleBytes":size,"memoryBytes":memory,"fuel":fuel},"executionBudget":budget.describe(),
        "exceeded":exceeded,"withinBudgets":exceeded.is_empty()&&fuel>0,
        "inspectionOnly":true,"codeIntegrityVerified":false,"requiredGrant":"compute.wasm"}))
}

pub(crate) struct Sandbox<'a> {
    store:Store<StoreLimits>,
    instance:Instance,
    granted:u64,
    fuel:u64,
    memory:usize,
    cancel:&'a AtomicBool,
}
impl<'a> Sandbox<'a> {
    pub(crate) fn new(p:&Package,rev:&str,d:&Value,budget:&ComponentBudget,cancel:&'a AtomicBool)->Result<Self> {
        check(cancel)?;
        let info=describe(p,rev,d,budget)?;
        if info["compatibleBackend"]!=true{return Err("E_COMPONENT: incompatible backend pin".into());}
        if info["supportedAbi"]!=true{return Err("E_COMPONENT: unsupported ABI".into());}
        if d["capabilities"]!=json!(["compute.wasm"]){return Err("E_PERMISSION: unsupported capability grant".into());}
        if info["withinBudgets"]!=true{return Err("E_LIMIT: component exceeds host execution budget".into());}
        let size=d["memory"].as_u64().ok_or("E_TYPE: component memory")? as usize;
        let fuel=d["fuel"].as_u64().ok_or("E_TYPE: component fuel")?;
        let name=d["resource"].as_str().ok_or("E_DEP")?;
        let len=info["required"]["moduleBytes"].as_u64().ok_or("E_TYPE")?;
        let mut raw=Vec::with_capacity(len as usize);
        p.range(rev,name,0,len,&mut raw)?;
        if d["sha256"]!=hash(&raw){return Err("E_INTEGRITY: component hash".into());}
        check(cancel)?;
        let mut cfg=Config::default();
        cfg.consume_fuel(true).enforced_limits(EnforcedLimits::strict());
        let engine=Engine::new(&cfg);
        let module=Module::new(&engine,&raw[..])?;
        if module.imports().next().is_some(){return Err("E_PERMISSION: imports denied".into());}
        let limits=StoreLimitsBuilder::new().memory_size(size).table_elements(4096)
            .memories(1).tables(1).instances(1).build();
        let mut store=Store::new(&engine,limits);
        store.limiter(|s|s);
        let granted=fuel.min(16384);store.set_fuel(granted)?;
        let instance=Linker::new(&engine).instantiate(&mut store,&module)?.ensure_no_start(&mut store)?;
        check(cancel)?;
        Ok(Self{store,instance,granted,fuel,memory:size,cancel})
    }
    pub(crate) fn call(&mut self,name:&str,args:&[Val],output:&mut [Val])->Result<()> {
        check(self.cancel)?;
        let f=self.instance.get_func(&self.store,name).ok_or("E_COMPONENT: unknown export")?;
        let mut status=f.call_resumable(&mut self.store,args,output)?;
        loop {
            check(self.cancel)?;
            match status {
                ResumableCall::Finished=>return Ok(()),
                ResumableCall::HostTrap(_)=>return Err("E_COMPONENT: host trap".into()),
                ResumableCall::OutOfFuel(call)=>{
                    let left=self.store.get_fuel()?;
                    let inc=16384.max(call.required_fuel().saturating_sub(left)).min(self.fuel-self.granted);
                    if inc==0{return Err("E_LIMIT: component fuel".into());}
                    self.granted+=inc;self.store.set_fuel(left+inc)?;
                    status=call.resume(&mut self.store,output)?;
                }
            }
        }
    }
    fn memory(&self)->Result<wasmi::Memory> {
        self.instance.get_memory(&self.store,"memory").ok_or_else(||"E_COMPONENT: memory export".into())
    }
    pub(crate) fn memory_len(&self)->Result<usize>{Ok(self.memory()?.data(&self.store).len())}
    pub(crate) fn read(&self,offset:usize,bytes:&mut [u8])->Result<()> {
        check(self.cancel)?;self.memory()?.read(&self.store,offset,bytes)?;Ok(())
    }
    pub(crate) fn write(&mut self,offset:usize,bytes:&[u8])->Result<()> {
        check(self.cancel)?;self.memory()?.write(&mut self.store,offset,bytes)?;Ok(())
    }
    pub(crate) fn receipt(&self,d:&Value,budget:&ComponentBudget)->Result<Value> {
        let mut receipt=json!({"backend":BACKEND,"component":d["sha256"],"abi":d["abi"],
            "fuel":self.granted-self.store.get_fuel()?,"memoryLimit":self.memory,
            "capabilities":["compute.wasm"]});
        if *budget!=ComponentBudget::default(){receipt["executionBudget"]=budget.describe();}
        Ok(receipt)
    }
}

pub fn run(p:&Package,rev:&str,d:&Value,inputs:&Value,cancel:&AtomicBool)->Result<(Value,Value)> {
    run_budget(p,rev,d,inputs,cancel,&ComponentBudget::default())
}
pub fn run_budget(p:&Package,rev:&str,d:&Value,inputs:&Value,cancel:&AtomicBool,budget:&ComponentBudget)->Result<(Value,Value)> {
    let packed=match d["abi"].as_str(){
        Some("wasm/packed-json-v1")=>true,Some("wasm/i32-v1")=>false,
        Some("wasm/buffers-v1")=>return Err("E_COMPONENT: binary ABI requires componentMaterialize".into()),
        _=>return Err("E_COMPONENT: unsupported ABI".into()),
    };
    let mut sandbox=Sandbox::new(p,rev,d,budget,cancel)?;
    let names=d["parameters"].as_array().ok_or("E_TYPE: argument order")?;
    let mut seen=std::collections::BTreeSet::new();let mut args=vec![];
    for k in names {
        let k=k.as_str().ok_or("E_TYPE")?;
        if !seen.insert(k){return Err("E_TYPE: duplicate parameter".into());}
        args.push(Val::I32(i32::try_from(inputs[k].as_i64().ok_or("E_TYPE: i32")?)?));
    }
    if args.len()!=inputs.as_object().ok_or("E_TYPE")?.len(){return Err("E_TYPE: argument count".into());}
    let mut output=[if packed{Val::I64(0)}else{Val::I32(0)}];
    sandbox.call(d["export"].as_str().ok_or("E_COMPONENT")?,&args,&mut output)?;
    let value=match output[0] {
        Val::I32(x) if !packed=>json!(x),
        Val::I64(bits) if packed=>{
            let bits=bits as u64;let len=(bits&0xffffffff)as usize;
            if len>budget.metadata_bytes{return Err("E_LIMIT: component output".into());}
            let mut raw=vec![0;len];sandbox.read((bits>>32)as usize,&mut raw)?;
            let value:Value=serde_json::from_slice(&raw)?;
            if canonical(&value)?.as_bytes()!=raw{return Err("E_ENCODING: noncanonical component result".into());}
            value
        }
        _=>return Err("E_TYPE: ABI result".into()),
    };
    Ok((value,sandbox.receipt(d,budget)?))
}
