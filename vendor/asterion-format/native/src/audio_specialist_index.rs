//! An ordinary route can contain hundreds of independently acquired
//! specialties. Index the actual residual dependencies once instead of
//! cloning every entire head for every proposed prefix of the selection.
use super::*;

#[derive(Clone,Copy,Default)]
struct Delta{elements:u64,work:u64,largest:u64,activation:u64}
impl Delta{
    fn add(&mut self,other:Self)->Result<()>{
        self.elements=self.elements.checked_add(other.elements).ok_or("E_LIMIT: indexed specialist capacity")?;
        self.work=self.work.checked_add(other.work).ok_or("E_LIMIT: indexed specialist work")?;
        self.largest=self.largest.max(other.largest);self.activation=self.activation.max(other.activation);Ok(())
    }
    fn cost(self,multiplier:u64)->Result<Cost>{
        Ok(Cost{elements:self.elements,work:self.work.checked_mul(multiplier).ok_or("E_LIMIT: indexed repeated work")?,
            workspace:self.largest.checked_mul(8).and_then(|n|n.checked_add(self.activation.checked_mul(16)?)).ok_or("E_LIMIT: indexed workspace")?})
    }
}
pub(super) struct Index<'a>{
    deltas:BTreeMap<&'a str,Delta>,branches:BTreeMap<&'a str,BTreeSet<&'a str>>,
    included:BTreeSet<&'a str>,current:Delta,multiplier:u64,bytes:u64
}
fn op_work(row:&Value,shape:&BTreeMap<&str,&Value>)->Result<Delta>{
    let n=elements(&row["shape"])?;
    let args=row["inputs"].as_array().ok_or("E_MODEL: indexed operator arguments")?;
    let operand=|i:usize|args.get(i).and_then(Value::as_str).and_then(|v|shape.get(v)).copied().ok_or("E_MODEL: indexed operator operand shape");
    let work=match row["op"].as_str(){
        Some("linear")=>n.checked_mul(operand(1)?[1].as_u64().ok_or("E_SHAPE: indexed contraction")?).and_then(|v|v.checked_mul(2)),
        Some("attention")=>n.checked_mul(operand(0)?[1].as_u64().ok_or("E_SHAPE: indexed attention positions")?).and_then(|v|v.checked_mul(8)),
        Some("conv"|"conv_transpose")=>{
            let fan=operand(1)?.as_array().ok_or("E_SHAPE: indexed convolution rank")?.iter().skip(1)
                .try_fold(1u64,|a,v|a.checked_mul(v.as_u64().ok_or("E_SHAPE: indexed contraction")?).ok_or("E_LIMIT: indexed convolution fan"))?;
            n.checked_mul(fan).and_then(|v|v.checked_mul(2))
        },
        _=>n.checked_mul(12)
    }.ok_or("E_LIMIT: indexed operator work")?;
    Ok(Delta{work,activation:n,..Default::default()})
}
impl<'a> Index<'a>{
    pub(super) fn build(original:&'a Value,base:&Value,multiplier:u64,b:&mut Budget<'_>)->Result<Self>{
        let nodes=original["nodes"].as_array().ok_or("E_MODEL: indexed specialist graph nodes")?;
        let params=original["parameters"].as_object().ok_or("E_MODEL: indexed specialist graph parameters")?;
        let inputs=original["inputs"].as_object().ok_or("E_MODEL: indexed specialist graph inputs")?;
        let base_nodes=base["nodes"].as_array().ok_or("E_MODEL: indexed base nodes")?.iter().map(|n|operative::field(n,"id")).collect::<Result<BTreeSet<_>>>()?;
        let base_params=base["parameters"].as_object().ok_or("E_MODEL: indexed base parameters")?;
        let mut shape=BTreeMap::new();let mut by_id=BTreeMap::new();let mut roots=BTreeMap::<&str,Vec<&str>>::new();let mut aliases=BTreeMap::<&str,&str>::new();
        for (name,row) in inputs.iter().chain(params){shape.insert(name.as_str(),&row["shape"]);}
        for row in nodes{
            b.branch()?;let id=operative::field(row,"id")?;shape.insert(id,&row["shape"]);by_id.insert(id,row);
            if let Some(key)=row["attrs"]["optionalSpecialist"].as_str(){
                roots.entry(key).or_default().push(id);
                let first=row["inputs"][0].as_str().ok_or("E_MODEL: indexed bypass operand")?;
                aliases.insert(id,aliases.get(first).copied().unwrap_or(first));
            }
        }
        let transient=(nodes.len()as u64).checked_add(inputs.len()as u64).and_then(|n|n.checked_add(params.len()as u64))
            .and_then(|n|n.checked_mul(256)).ok_or("E_LIMIT: indexed specialist metadata")?;
        if transient>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: indexed specialist metadata".into());}
        let mut membership=0u64;let mut deltas=BTreeMap::new();let mut branches=BTreeMap::new();
        // Follow each actual optional branch only until its already reachable
        // base or an unrelated residual. The latter is exactly bypassed by
        // its first input, as in route_specialists.
        for (key,mut frontier) in roots{
            let mut seen=BTreeSet::new();let mut selected=BTreeSet::new();
            while let Some(edge)=frontier.pop(){
                b.branch()?;
                if !seen.insert(edge)||base_nodes.contains(edge)||base_params.contains_key(edge)||inputs.contains_key(edge){continue;}
                if let Some(row)=by_id.get(edge){
                    let args=row["inputs"].as_array().ok_or("E_MODEL: indexed branch arguments")?;
                    if row["attrs"]["optionalSpecialist"].as_str().is_some_and(|id|id!=key){
                        frontier.push(*aliases.get(edge).ok_or("E_MODEL: indexed compressed bypass")?);continue;
                    }
                    if !deltas.contains_key(edge){deltas.insert(edge,op_work(row,&shape)?);}
                    selected.insert(edge);
                    for arg in args{frontier.push(arg.as_str().ok_or("E_MODEL: indexed dependency")?);}
                }else if let Some(row)=params.get(edge){
                    let n=elements(&row["shape"])?;
                    deltas.entry(edge).or_insert(Delta{elements:n,largest:n,..Default::default()});selected.insert(edge);
                }else{return Err("E_MODEL: indexed optional dependency absent".into());}
            }
            membership=membership.checked_add(selected.len()as u64).ok_or("E_LIMIT: specialty edge membership")?;
            if transient.checked_add(membership.checked_mul(144).ok_or("E_LIMIT: indexed membership memory")?).is_none_or(|n|n>b.limits.memory_bytes){
                return Err("E_RESOURCE_EXHAUSTED: indexed specialty membership".into());
            }
            branches.insert(key,selected);
        }
        let bytes=membership.checked_mul(144).and_then(|n|n.checked_add((deltas.len()as u64).checked_mul(192)?)).ok_or("E_LIMIT: retained specialty index bytes")?;
        Ok(Self{deltas,branches,included:BTreeSet::new(),current:Delta::default(),multiplier,bytes})
    }
    pub(super) fn byte_extent(&self)->u64{self.bytes}
    pub(super) fn estimate(&self,id:&str,b:&mut Budget<'_>)->Result<Cost>{
        let mut current=self.current;
        if let Some(edges)=self.branches.get(id){for edge in edges.difference(&self.included){b.charge(1,0)?;current.add(self.deltas[edge])?;}}
        current.cost(self.multiplier)
    }
    pub(super) fn commit(&mut self,id:&str,b:&mut Budget<'_>)->Result<()>{
        if let Some(edges)=self.branches.get(id){for edge in edges{b.charge(1,0)?;if self.included.insert(edge){self.current.add(self.deltas[edge])?;}}}
        Ok(())
    }
    pub(super) fn retained(&self)->Result<Cost>{self.current.cost(self.multiplier)}
}
