//! Host-selected resource grants. These are execution limits, never storage limits.
use crate::Result;
use serde_json::{json, Value};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ComponentBudget {
    pub memory_bytes: usize,
    pub module_bytes: usize,
    pub fuel: u64,
    pub metadata_bytes: usize,
    pub input_bytes: usize,
    pub output_bytes: usize,
}
impl Default for ComponentBudget {
    fn default() -> Self {
        Self { memory_bytes:64<<20,module_bytes:4<<20,fuel:10_000_000,
            metadata_bytes:1<<20,input_bytes:32<<20,output_bytes:32<<20 }
    }
}
impl ComponentBudget {
    pub fn describe(&self)->Value {
        json!({"memoryBytes":self.memory_bytes,"moduleBytes":self.module_bytes,"fuel":self.fuel,
            "metadataBytes":self.metadata_bytes,"inputBytes":self.input_bytes,"outputBytes":self.output_bytes})
    }
    fn parse(value:Option<&Value>)->Result<Self> {
        let mut budget=Self::default();
        if let Some(value)=value {
            for (key,value) in value.as_object().ok_or("E_TYPE: wasm execution budget")? {
                let n=value.as_u64().ok_or("E_TYPE: wasm execution budget integer")?;
                match key.as_str() {
                    "memoryBytes" if (65_536..=256<<20).contains(&n)=>budget.memory_bytes=n as usize,
                    "moduleBytes" if (1..=64<<20).contains(&n)=>budget.module_bytes=n as usize,
                    "fuel" if (1..=1_000_000_000).contains(&n)=>budget.fuel=n,
                    "metadataBytes" if (1..=32<<20).contains(&n)=>budget.metadata_bytes=n as usize,
                    "inputBytes" if n<=256<<20=>budget.input_bytes=n as usize,
                    "outputBytes" if n<=256<<20=>budget.output_bytes=n as usize,
                    _=>return Err("E_LIMIT: unknown or out-of-range wasm execution budget".into()),
                }
            }
        }
        Ok(budget)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ExecutionBudget {
    pub max_steps:u32,
    pub max_value_bytes:usize,
    pub max_depth:usize,
    pub wasm:ComponentBudget,
}
impl Default for ExecutionBudget {
    fn default()->Self {
        Self {max_steps:10_000,max_value_bytes:8<<20,max_depth:96,wasm:ComponentBudget::default()}
    }
}
impl ExecutionBudget {
    pub fn from_request(value:Option<&Value>)->Result<Self> {
        let mut budget=Self::default();
        if let Some(value)=value {
            for (key,value) in value.as_object().ok_or("E_TYPE: execution budget")? {
                if key=="wasm" { budget.wasm=ComponentBudget::parse(Some(value))?;continue; }
                let n=value.as_u64().ok_or("E_TYPE: execution budget integer")?;
                match key.as_str() {
                    "maxSteps" if (1..=10_000_000).contains(&n)=>budget.max_steps=n as u32,
                    "maxValueBytes" if (1..=256<<20).contains(&n)=>budget.max_value_bytes=n as usize,
                    "maxDepth" if (1..=192).contains(&n)=>budget.max_depth=n as usize,
                    _=>return Err("E_LIMIT: unknown or out-of-range execution budget".into()),
                }
            }
        }
        Ok(budget)
    }
    pub fn describe(&self)->Value {
        json!({"maxSteps":self.max_steps,"maxValueBytes":self.max_value_bytes,"maxDepth":self.max_depth,"wasm":self.wasm.describe()})
    }
}
