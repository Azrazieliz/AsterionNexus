//! Bounded scalar calculus for equations owned by a native file. Coordinate,
//! velocity and time leaves all read the same explicit mechanical state. No
//! bone, cloth, contact, force law or preferred material is hidden here.
use super::{bytes,real,size,Budget,Result};
use serde_json::Value;
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

#[derive(Clone,Copy)]pub(super) struct State<'a>{pub coordinates:&'a[f64],pub velocity:&'a[f64],pub time:Option<f64>}
#[derive(Clone,Copy,Eq,PartialEq,Ord,PartialOrd)]enum Variable{Coordinate(usize),Velocity(usize),Time}
struct Node{value:f64,parents:Vec<(usize,f64)>,variable:Option<Variable>}
pub(super) struct SparseGradient{pub coordinates:Vec<(usize,f64)>,pub velocity:Vec<(usize,f64)>,pub time:f64}
impl SparseGradient{pub fn bytes(&self)->Result<u64>{bytes(self.coordinates.capacity().checked_add(self.velocity.capacity()).ok_or("E_LIMIT: sparse mechanical derivative extent")?,std::mem::size_of::<(usize,f64)>())}}
struct Tape<'a,'b>{nodes:Vec<Node>,state:State<'a>,maximum_nodes:usize,maximum_depth:usize,budget:&'b mut Budget,cancel:&'b AtomicBool}
impl Tape<'_, '_>{
    fn node(&mut self,value:f64,parents:Vec<(usize,f64)>,variable:Option<Variable>)->Result<usize>{
        if !value.is_finite()||parents.iter().any(|(_,v)|!v.is_finite()){return Err("E_NUMERIC: actual mechanical expression or derivative is nonfinite".into());}
        if self.nodes.len()>=self.maximum_nodes{return Err("E_BUDGET: actual scalar derivative tape extent".into());}
        if self.nodes.len()==self.nodes.capacity(){let next=self.nodes.capacity().checked_mul(2).unwrap_or(self.maximum_nodes).max(8).min(self.maximum_nodes);
            self.budget.reserve(bytes(next,2*std::mem::size_of::<Node>())?)?;let old=self.nodes.capacity();self.nodes.try_reserve_exact(next-self.nodes.len())?;
            if self.nodes.capacity()>next.checked_mul(2).ok_or("E_LIMIT: mechanical tape allocator extent")?{return Err("E_RESOURCE: mechanical tape allocation exceeds admitted source policy".into());}
            self.budget.release(bytes(old,std::mem::size_of::<Node>())?);
        }
        self.budget.charge(1+parents.len()as u64,self.cancel)?;let id=self.nodes.len();self.nodes.push(Node{value,parents,variable});Ok(id)
    }
    fn evaluate(&mut self,e:&Value,depth:usize)->Result<usize>{
        self.budget.charge(1,self.cancel)?;if depth>self.maximum_depth{return Err("E_BUDGET: actual mechanical expression depth".into());}
        if e.is_number(){return self.node(real(e)?,vec![],None);}
        let op=e["op"].as_str().ok_or("E_TYPE: actual mechanical expression opcode")?;
        match op{
            "constant"=>return self.node(real(&e["value"])?,vec![],None),
            "coordinate"=>{let index=size(&e["index"])?;let value=*self.state.coordinates.get(index).ok_or("E_TYPE: mechanical coordinate leaf")?;return self.node(value,vec![],Some(Variable::Coordinate(index)));},
            "velocity"=>{let index=size(&e["index"])?;let value=*self.state.velocity.get(index).ok_or("E_TYPE: mechanical velocity leaf")?;return self.node(value,vec![],Some(Variable::Velocity(index)));},
            "time"=>return self.node(self.state.time.ok_or("E_TYPE: a time-dependent law needs its actual step time")?,vec![],Some(Variable::Time)),
            _=>{},
        }
        let source=e["args"].as_array().ok_or("E_TYPE: complete scalar equation operands")?;
        if source.is_empty()||source.len()>self.maximum_nodes{return Err("E_BUDGET: scalar equation operand extent".into());}
        let temporary=bytes(source.len(),8*6+std::mem::size_of::<usize>())?;self.budget.reserve(temporary)?;
        let mut ids=Vec::new();ids.try_reserve_exact(source.len())?;for argument in source{ids.push(self.evaluate(argument,depth+1)?);}
        let values=ids.iter().map(|id|self.nodes[*id].value).collect::<Vec<_>>();
        let one=||->Result<f64>{if values.len()!=1{return Err("E_TYPE: unary mechanical equation".into());}Ok(values[0])};
        let two=||->Result<(f64,f64)>{if values.len()!=2{return Err("E_TYPE: binary mechanical equation".into());}Ok((values[0],values[1]))};
        let(value,gradient)=match op{
            "add"=>{self.budget.charge(values.len()as u64,self.cancel)?;(values.iter().sum(),vec![1.;values.len()])},
            "sub"=>{let(a,z)=two()?;(a-z,vec![1.,-1.])},
            "mul"=>{let mut prefix=vec![1.;values.len()+1];let mut suffix=1.;let mut derivatives=vec![0.;values.len()];
                for(index,value)in values.iter().enumerate(){self.budget.charge(1,self.cancel)?;prefix[index+1]=prefix[index]*value;}
                for index in(0..values.len()).rev(){self.budget.charge(1,self.cancel)?;derivatives[index]=prefix[index]*suffix;suffix*=values[index];}
                (prefix[values.len()],derivatives)},
            "div"=>{let(a,z)=two()?;if z==0.{return Err("E_NUMERIC: zero mechanical divisor".into());}(a/z,vec![1./z,-(a/z)/z])},
            "neg"=>(-one()?,vec![-1.]),
            "sqrt"=>{let v=one()?;if v<=0.{return Err("E_NUMERIC: singular mechanical square-root derivative".into());}let root=libm::sqrt(v);(root,vec![0.5/root])},
            "sin"=>{let v=one()?;(libm::sin(v),vec![libm::cos(v)])},
            "cos"=>{let v=one()?;(libm::cos(v),vec![-libm::sin(v)])},
            "sinc-sqrt"|"cos-sqrt"=>{let v=one()?;self.budget.charge(super::rotation::WORK,self.cancel)?;let(value,derivative)=super::rotation::value_derivative(op,v)?;(value,vec![derivative])},
            "exp"=>{let v=libm::exp(one()?);(v,vec![v])},
            "log"=>{let v=one()?;if v<=0.{return Err("E_NUMERIC: mechanical logarithm domain".into());}(libm::log(v),vec![1./v])},
            "atan2"=>{let(y,x)=two()?;let scale=x.abs().max(y.abs());if scale==0.{return Err("E_NUMERIC: undefined mechanical angle".into());}let xx=x/scale;let yy=y/scale;let denominator=(xx*xx+yy*yy)*scale;(libm::atan2(y,x),vec![xx/denominator,-yy/denominator])},
            "min"|"max"=>{let(a,z)=two()?;if a==z&&e["tieDerivative"]!="left"{return Err("E_NUMERIC: nonsmooth mechanical law requires its declared subgradient policy".into());}
                let left=if op=="min"{a<=z}else{a>=z};(if left{a}else{z},if left{vec![1.,0.]}else{vec![0.,1.]})},
            _=>return Err("E_UNSUPPORTED: file-owned mechanical scalar opcode".into()),
        };
        let parent_bytes=bytes(ids.len(),std::mem::size_of::<(usize,f64)>())?;self.budget.reserve(parent_bytes)?;
        let parents=ids.into_iter().zip(gradient).collect();let result=self.node(value,parents,None);self.budget.release(temporary);result
    }
}
fn evaluate(e:&Value,state:State<'_>,program:&Value,gradient:bool,budget:&mut Budget,cancel:&AtomicBool)->Result<(f64,SparseGradient)>{
    let before=budget.live_bytes;
    let result=(||->Result<(f64,SparseGradient)>{
        let mut tape=Tape{nodes:Vec::new(),state,maximum_nodes:size(&program["maximumExpressionNodes"])?,maximum_depth:size(&program["maximumExpressionDepth"])?,budget,cancel};
        let root=tape.evaluate(e,0)?;let value=tape.nodes[root].value;if !gradient{return Ok((value,SparseGradient{coordinates:Vec::new(),velocity:Vec::new(),time:0.}));}
        tape.budget.reserve(bytes(tape.nodes.len(),8)?)?;
        let mut adjoints=vec![0.;tape.nodes.len()];let mut result=BTreeMap::<Variable,f64>::new();adjoints[root]=1.;
        for index in(0..tape.nodes.len()).rev(){tape.budget.charge(1+tape.nodes[index].parents.len()as u64,cancel)?;let derivative=adjoints[index];
            if let Some(variable)=tape.nodes[index].variable{tape.budget.charge((usize::BITS-result.len().leading_zeros())as u64+1,cancel)?;
                if !result.contains_key(&variable){tape.budget.reserve(128)?;result.insert(variable,0.);}
                let entry=result.get_mut(&variable).ok_or("E_INVARIANT: actual sparse derivative entry")?;*entry+=derivative;if !entry.is_finite(){return Err("E_NUMERIC: actual sparse derivative accumulation".into());}
            }
            for(parent,weight)in &tape.nodes[index].parents{adjoints[*parent]+=derivative*weight;if !adjoints[*parent].is_finite(){return Err("E_NUMERIC: mechanical reverse derivative overflow".into());}}
        }
        let mut coordinates=Vec::new();let mut velocity=Vec::new();let mut time=0.;
        let q_count=result.keys().filter(|key|matches!(key,Variable::Coordinate(_))).count();let v_count=result.keys().filter(|key|matches!(key,Variable::Velocity(_))).count();
        tape.budget.reserve(bytes(q_count.checked_add(v_count).ok_or("E_LIMIT: actual sparse derivative entries")?,std::mem::size_of::<(usize,f64)>())?)?;
        coordinates.try_reserve_exact(q_count)?;velocity.try_reserve_exact(v_count)?;
        for(variable,derivative)in result{tape.budget.charge(1,cancel)?;match variable{Variable::Coordinate(index)=>{if derivative!=0.{coordinates.push((index,derivative));}},Variable::Velocity(index)=>{if derivative!=0.{velocity.push((index,derivative));}},Variable::Time=>time=derivative}}
        Ok((value,SparseGradient{coordinates,velocity,time}))
    })();
    // Tape and operand workspaces have been dropped on both success and error.
    // Only the actual returned gradient remains retained; the measured source
    // peak/work accounting is preserved, rather than reset to hide allocation.
    budget.live_bytes=before;
    if let Ok((_,values))=&result{budget.reserve(values.bytes()?)?;}result
}
pub(super) fn scalar(e:&Value,state:State<'_>,program:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<f64>{Ok(evaluate(e,state,program,false,budget,cancel)?.0)}
pub(super) fn sparse(e:&Value,state:State<'_>,program:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<(f64,SparseGradient)>{evaluate(e,state,program,true,budget,cancel)}
pub(super) fn gradient(e:&Value,state:State<'_>,program:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<(f64,Vec<f64>)>{
    let(value,derivatives)=sparse(e,state,program,budget,cancel)?;budget.reserve(bytes(state.coordinates.len(),8)?)?;let mut result=vec![0.;state.coordinates.len()];
    for(index,derivative)in &derivatives.coordinates{result[*index]=*derivative;}let held=derivatives.bytes()?;drop(derivatives);budget.release(held);Ok((value,result))
}
/// Chain the exact local partials through v=(q-q_previous)/dt while retaining
/// sparse coordinate support. Time remains an independently fixed state leaf.
pub(super) fn position_gradient(e:&Value,state:State<'_>,velocity_scale:f64,program:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<(f64,Vec<(usize,f64)>)>{
    let(value,gradient)=sparse(e,state,program,budget,cancel)?;if !velocity_scale.is_finite(){return Err("E_NUMERIC: mechanical velocity chain factor".into());}
    let extent=gradient.coordinates.len().checked_add(gradient.velocity.len()).ok_or("E_LIMIT: sparse coordinate chain extent")?;
    budget.reserve(bytes(extent,std::mem::size_of::<(usize,f64)>())?)?;let mut result=Vec::new();result.try_reserve_exact(extent)?;let(mut q,mut v)=(0usize,0usize);
    while q<gradient.coordinates.len()||v<gradient.velocity.len(){budget.charge(3,cancel)?;
        let qi=gradient.coordinates.get(q).map(|p|p.0).unwrap_or(usize::MAX);let vi=gradient.velocity.get(v).map(|p|p.0).unwrap_or(usize::MAX);let index=qi.min(vi);let mut derivative=0.;
        if qi==index{derivative+=gradient.coordinates[q].1;q+=1;}if vi==index{derivative+=gradient.velocity[v].1*velocity_scale;v+=1;}
        if !derivative.is_finite(){return Err("E_NUMERIC: actual velocity-to-position chain overflow".into());}if derivative!=0.{result.push((index,derivative));}
    }
    let held=gradient.bytes()?;drop(gradient);budget.release(held);Ok((value,result))
}
