//! Independent continuous reactions for rigid affine contact manifolds
//! and admitted nonlinear compliant metric gaps with independently
//! bounded kinetic metrics. No solver multiplier
//! is used, and this result cannot authorize a geometric contact pair.
use super::{bounds,residual,Status};
use super::super::{bytes,continuous::{bernstein_cell,Path},interval::{evaluate,evaluate_with_coordinate_partial,evaluate_with_rate,sqrt_range,Range,State},optional,real,size,Budget,Result,Value};
use crate::native_geometry::exact_affine_enclosure;
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[path="owned_mechanics_finite_load.rs"]mod finite_load;

fn exact(v:f64)->Range{Range::exact(v)}
fn zero(x:Range)->bool{x.defined&&x.low==0.&&x.high==0.}
fn unresolved(reason:&str,b:&mut Budget)->Result<Option<Value>>{
    b.reserve(1024)?;
    Ok(Some(json!({"state":"unresolved","reason":reason,
         "scope":"fixed rigid manifold, admitted compliant metric gaps and positive Cartesian kinetic metric"})))
}
fn literal(v:&Value)->Result<Option<f64>>{
    if v.is_number(){Ok(Some(real(v)?))}
    else if v["op"]=="constant"{Ok(Some(real(&v["value"])?))}else{Ok(None)}
}
fn exact_product(a:f64,z:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if a==0.||z==0.||a.abs()==1.||z.abs()==1.{return Ok(Some(a*z));}
    let [lo,hi]=exact_affine_enclosure(&[a],&[z],0.,b,c)?;
    Ok((lo==hi).then_some(lo))
}
fn exact_sum(a:f64,z:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if a==0.||z==0.||a== -z{return Ok(Some(a+z));}
    let [lo,hi]=exact_affine_enclosure(&[1.,1.],&[a,z],0.,b,c)?;
    Ok((lo==hi).then_some(lo))
}
// Prove a closed scalar obtained by cancelling identical affine source
// drivers before independently enclosing the contact equation. Only total
// linear operations on admitted coordinates/time participate: a singular
// or nonlinear expression is never eliminated just because it repeats.
fn closed_additive(value:&Value,n:usize,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    struct Sum{coefficients:BTreeMap<usize,f64>,constant:f64,n:usize,nodes:usize,limits:[usize;2]}
    impl Sum{
        fn visit(&mut self,v:&Value,factor:f64,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
            b.charge(8,c)?;
            self.nodes=self.nodes.checked_add(1).ok_or("E_LIMIT: exact additive normal source")?;
            if self.nodes>self.limits[0]||depth>self.limits[1]{return Ok(false);}
            if let Some(value)=literal(v)?{
                let Some(term)=exact_product(factor,value,b,c)?else{return Ok(false);};
                let Some(next)=exact_sum(self.constant,term,b,c)?else{return Ok(false);};
                self.constant=next;return Ok(true);
            }
            if matches!(v["op"].as_str(),Some("coordinate"|"time")){
                let index=if v["op"]=="time"{self.n}else{
                    let i=size(&v["index"])?;
                    if i>=self.n{return Err("E_BINDING: exact additive normal coordinate outside state".into());}i
                };
                if !self.coefficients.contains_key(&index){b.reserve(96)?;}
                let slot=self.coefficients.entry(index).or_default();
                let Some(next)=exact_sum(*slot,factor,b,c)?else{return Ok(false);};*slot=next;
                return Ok(true);
            }
            let Some(args)=v["args"].as_array()else{return Ok(false);};
            match v["op"].as_str(){
                Some("add") if !args.is_empty()=>{
                    for arg in args{if !self.visit(arg,factor,depth+1,b,c)?{return Ok(false);}}Ok(true)
                }
                Some("sub") if args.len()==2=>Ok(self.visit(&args[0],factor,depth+1,b,c)?&&self.visit(&args[1],-factor,depth+1,b,c)?),
                Some("neg") if args.len()==1=>self.visit(&args[0],-factor,depth+1,b,c),
                Some("mul") if args.len()==2=>{
                    let (scale,term)=if let Some(v)=literal(&args[0])?{(v,&args[1])}
                        else if let Some(v)=literal(&args[1])?{(v,&args[0])}else{return Ok(false);};
                    self.nodes=self.nodes.checked_add(1).ok_or("E_LIMIT: exact additive factor")?;
                    let Some(next)=exact_product(scale,factor,b,c)?else{return Ok(false);};
                    self.visit(term,next,depth+1,b,c)
                }
                _=>Ok(false)
            }
        }
    }
    b.with_live_scope(|b|{
        let mut sum=Sum{coefficients:BTreeMap::new(),constant:0.,n,nodes:0,limits};
        if !sum.visit(value,1.,0,b,c)?||sum.coefficients.values().any(|v|*v!=0.){return Ok(None);}
        Ok(Some(sum.constant))
    })
}
// A statically normalized geometry normal is usually expressed as
// cross/sqrt(cross·cross), not a literal. Fold only exactly representable
// closed scalars so a normal column comparison is algebraic, not sampled.
fn closed_exact(v:&Value,n:usize,limits:[usize;2],depth:usize,visited:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.charge(6,c)?;
    *visited=visited.checked_add(1).ok_or("E_LIMIT: exact normal constant nodes")?;
    if *visited>limits[0]||depth>limits[1]{return Ok(None);}
    if let Some(value)=literal(v)?{return Ok(Some(value));}
    let Some(args)=v["args"].as_array()else{return Ok(None);};
    let op=v["op"].as_str().unwrap_or("");
    if op=="sub"&&args.len()==2{
        if let Some(value)=closed_additive(v,n,[limits[0].saturating_sub(*visited).saturating_add(1),limits[1].saturating_sub(depth)],b,c)?{return Ok(Some(value));}
    }
    if op=="add"&&!args.is_empty(){
        let mut sum=0.;
        for arg in args{
            let Some(value)=closed_exact(arg,n,limits,depth+1,visited,b,c)?else{return Ok(None);};
            let Some(next)=exact_sum(sum,value,b,c)?else{return Ok(None);};sum=next;
        }
        return Ok(Some(sum));
    }
    if (op=="neg"||op=="sqrt")&&args.len()==1{
        let Some(value)=closed_exact(&args[0],n,limits,depth+1,visited,b,c)?else{return Ok(None);};
        if op=="neg"{return Ok(Some(-value));}
        let root=libm::sqrt(value);
        return Ok(if root.is_finite()&&exact_product(root,root,b,c)?==Some(value){Some(root)}else{None});
    }
    if matches!(op,"sub"|"mul"|"div")&&args.len()==2{
        let Some(x)=closed_exact(&args[0],n,limits,depth+1,visited,b,c)?else{return Ok(None);};
        let Some(z)=closed_exact(&args[1],n,limits,depth+1,visited,b,c)?else{return Ok(None);};
        return match op{
            "sub"=>exact_sum(x,-z,b,c),
            "mul"=>exact_product(x,z,b,c),
            _=>{let quotient=x/z;
                Ok(if z!=0.&&quotient.is_finite()&&exact_product(quotient,z,b,c)?==Some(x){Some(quotient)}else{None})}
        };
    }
    Ok(None)
}
struct Affine{coefficients:Vec<f64>,offset:f64,time_rate:f64}
impl Affine{
    fn read(value:&Value,n:usize,allow_prescribed_only:bool,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let limits=[size(&program["maximumExpressionNodes"])?,size(&program["maximumExpressionDepth"])?];
        b.reserve(bytes(n,9)?)?;
        let mut coefficients=vec![0.;n];let mut offset=0.;let mut time_rate=0.;
        struct Parse<'a>{limits:[usize;2],visited:usize,coefficients:&'a mut[f64],offset:&'a mut f64,time_rate:&'a mut f64}
        impl Parse<'_>{
            fn walk(&mut self,v:&Value,factor:f64,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
                b.charge(4,c)?;self.visited=self.visited.checked_add(1).ok_or("E_LIMIT: affine source node count")?;
                if self.visited>self.limits[0]||depth>self.limits[1]{return Err("E_BUDGET: admitted affine manifold source expression".into());}
                if let Some(constant)=literal(v)?{
                    let Some(term)=exact_product(factor,constant,b,c)?else{return Ok(false);};
                    let Some(next)=exact_sum(*self.offset,term,b,c)?else{return Ok(false);};
                    *self.offset=next;return Ok(true);
                }
                if v["op"]=="coordinate"||v["op"]=="time"{
                    let slot=if v["op"]=="time"{&mut *self.time_rate}else{
                        self.coefficients.get_mut(size(&v["index"])?).ok_or("E_BINDING: affine manifold coordinate outside actual state")?
                    };
                    let Some(value)=exact_sum(*slot,factor,b,c)?else{return Ok(false);};
                    *slot=value;return Ok(true);
                }
                let Some(args)=v["args"].as_array()else{return Ok(false);};
                match v["op"].as_str(){
                    Some("add") if !args.is_empty()=>{
                        for arg in args{if !self.walk(arg,factor,depth+1,b,c)?{return Ok(false);}}
                        Ok(true)
                    }
                    Some("sub") if args.len()==2=>Ok(self.walk(&args[0],factor,depth+1,b,c)?&&self.walk(&args[1],-factor,depth+1,b,c)?),
                    Some("neg") if args.len()==1=>self.walk(&args[0],-factor,depth+1,b,c),
                    Some("mul") if args.len()==2=>{
                        let mut constant_nodes=0;
                        let (literal,nonlinear)=if let Some(k)=closed_exact(&args[0],self.coefficients.len(),self.limits,depth+1,&mut constant_nodes,b,c)?{(k,&args[1])}
                            else if let Some(k)=closed_exact(&args[1],self.coefficients.len(),self.limits,depth+1,&mut constant_nodes,b,c)?{(k,&args[0])}
                            else{return Ok(false);};
                        self.visited=self.visited.checked_add(1).ok_or("E_LIMIT: actual affine factor node")?;
                        if self.visited>self.limits[0]||depth+1>self.limits[1]{return Err("E_BUDGET: admitted affine product coordinate".into());}
                        let Some(next)=exact_product(factor,literal,b,c)?else{return Ok(false);};
                        self.walk(nonlinear,next,depth+1,b,c)
                    }
                    Some("div"|"sqrt")=>{
                        let mut nodes=0;
                        let Some(value)=closed_exact(v,self.coefficients.len(),self.limits,depth,&mut nodes,b,c)?else{return Ok(false);};
                        let Some(term)=exact_product(factor,value,b,c)?else{return Ok(false);};
                        let Some(next)=exact_sum(*self.offset,term,b,c)?else{return Ok(false);};
                        *self.offset=next;Ok(true)
                    }
                    _=>Ok(false),
                }
            }
        }
        let mut parse=Parse{limits,visited:0,coefficients:&mut coefficients,offset:&mut offset,time_rate:&mut time_rate};
        if !parse.walk(value,1.,0,b,c)?||!allow_prescribed_only&&coefficients.iter().all(|v|*v==0.){return Ok(None);}
        // An unrepresentable coefficient/product is never rounded into a
        // new source constraint masquerading as exact semantics.
        Ok(Some(Self{coefficients,offset,time_rate}))
    }
    fn path(&self,path:&Path<'_>,start:f64,b:&mut Budget,c:&AtomicBool)->Result<AffinePath>{
        let baseline=b.live_bytes;
        let result=(||->Result<_>{
            let length=self.coefficients.len().checked_add(2).ok_or("E_LIMIT: actual time-affine endpoint domain")?;
            b.reserve(bytes(length,24)?)?;
            let mut augmented=Vec::new();augmented.try_reserve_exact(length)?;
            augmented.extend_from_slice(&self.coefficients);augmented.extend_from_slice(&[self.time_rate;2]);
            let mut state=Vec::new();state.try_reserve_exact(length)?;
            let mut at=|values:&[f64],t0:f64,t1:f64,offset:f64,b:&mut Budget|->Result<Range>{
                b.charge(u64::try_from(values.len())?,c)?;
                state.clear();state.extend_from_slice(values);state.extend_from_slice(&[t0,t1]);
                let [lo,hi]=exact_affine_enclosure(&augmented,&state,offset,b,c)?;
                Ok(Range::interval(lo,hi))
            };
            // Evaluate s + dt as separate exact binary64 atoms. A rounded
            // end timestamp could incorrectly turn a real gap into zero.
            let a=at(path.previous,start,0.,self.offset,b)?;
            let z=at(path.current,start,path.dt,self.offset,b)?;
            let displacement=if a.defined&&z.defined&&a.low==a.high&&z.low==z.high&&a.low==z.low{
                exact(0.)
            }else{z.sub(a)};
            if !path.cubic{return Ok(AffinePath::Linear([a,z],displacement.div(exact(path.dt))));}
            let u=at(path.previous_velocity,1.,0.,0.,b)?;let v=at(path.current_velocity,1.,0.,0.,b)?;
            let scale=exact(path.dt).div(exact(3.));
            let middle=displacement.mul(exact(3.)).div(exact(path.dt)).sub(u).sub(v);
            Ok(AffinePath::Cubic([a,a.add(u.mul(scale)),z.sub(v.mul(scale)),z],[u,middle,v]))
        })();
        b.live_bytes=baseline;result
    }
}
enum AffinePath{Linear([Range;2],Range),Cubic([Range;4],[Range;3])}
impl AffinePath{
    fn range(&self,u:Range)->Range{match self{Self::Linear(c,_)=>bernstein_cell(*c,u),Self::Cubic(c,_)=>bernstein_cell(*c,u)}}
    fn speed(&self,u:Range)->Range{match self{Self::Linear(_,v)=>*v,Self::Cubic(_,c)=>bernstein_cell(*c,u)}}
    fn always_zero(&self)->bool{match self{Self::Linear(c,_)=>c.iter().copied().all(zero),Self::Cubic(c,_)=>c.iter().copied().all(zero)}}
}
/// Same geometric-time equation as the nominal native solve, but rounded
/// after evaluating each affine endpoint. This removes spurious violations
/// caused by separately boxing two coordinates on one exact moving plane.
pub(in crate::owned_mechanics) fn predicate(value:&Value,path:&Path<'_>,start:f64,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<impl Fn(Range)->Range>>{
    let form=b.with_live_scope(|b|{
        let Some(affine)=Affine::read(value,path.previous.len(),true,program,b,c)?else{return Ok(None);};
        Ok(Some(affine.path(path,start,b,c)?))
    })?;
    Ok(form.map(|form|move|u|form.range(u)))
}
// Preserve correlation in a fixed geometric normal written as
// sum((cross[k] / common_norm) * displacement[k]) + 0. Simplify the exact
// affine numerator only after admitting the whole original expression, and
// divide once by an independently positive enclosure of that same norm.
fn normalized_plane_gap(value:&Value,path:&Path<'_>,start:f64,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(AffinePath,Range)>>{
    if value["op"]!="add"{return Ok(None);}
    let Some(outer)=value["args"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    if literal(&outer[1])?!=Some(0.)||outer[0]["op"]!="add"{return Ok(None);}
    let Some(terms)=outer[0]["args"].as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let product=|i:usize|terms.get(i).filter(|v|v["op"]=="mul").and_then(|v|v["args"].as_array()).filter(|v|v.len()==2);
    let fractions=[product(0),product(1),product(2)];
    let [Some(a),Some(z),Some(u)]=fractions else{return Ok(None);};
    if [a,z,u].iter().any(|pair|pair[0]["op"]!="div"||
        pair[0]["args"].as_array().is_none_or(|args|args.len()!=2)){return Ok(None);}
    b.with_live_scope(|b|{
        let n=path.previous.len();
        if position_support(value,n,program,b,c)?.is_none(){return Ok(None);}
        let denominator=&a[0]["args"][1];
        if denominator["op"]!="sqrt"{return Ok(None);}
        let Some(args)=denominator["args"].as_array().filter(|v|v.len()==1)else{return Ok(None);};
        let extent=crate::native_program::value_bytes(denominator,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(extent.checked_mul(3).ok_or("E_LIMIT: exact shared normal denominator comparison")?,c)?;
        if z[0]["args"][1]!=*denominator||u[0]["args"][1]!=*denominator{return Ok(None);}
        let limits=[size(&program["maximumExpressionNodes"])?,size(&program["maximumExpressionDepth"])?];
        let mut extent=0;
        let Some(square)=closed_exact(&args[0],n,limits,0,&mut extent,b,c)?else{return Ok(None);};
        if square<=0.{return Ok(None);}
        let normal=sqrt_range(exact(square),b,c)?;
        if !normal.defined||normal.low<=0.{return Ok(None);}
        let mut numerator=Vec::new();numerator.try_reserve_exact(3)?;
        for pair in [a,z,u]{
            let mut extent=0;
            let Some(coefficient)=closed_exact(&pair[0]["args"][0],n,limits,0,&mut extent,b,c)?else{return Ok(None);};
            let displacement=super::super::copy(&pair[1],b,c)?;
            b.reserve(1024)?;
            let mut factors=Vec::new();factors.try_reserve_exact(2)?;
            factors.push(json!(coefficient));factors.push(displacement);
            let mut term=serde_json::Map::new();
            term.insert("op".into(),json!("mul"));term.insert("args".into(),Value::Array(factors));
            numerator.push(Value::Object(term));
        }
        b.reserve(1024)?;
        let mut sum=serde_json::Map::new();
        sum.insert("op".into(),json!("add"));sum.insert("args".into(),Value::Array(numerator));
        let Some(affine)=Affine::read(&Value::Object(sum),n,true,program,b,c)?else{return Ok(None);};
        Ok(Some((affine.path(path,start,b,c)?,normal)))
    })
}
pub(in crate::owned_mechanics) fn normalized_plane_predicate(value:&Value,path:&Path<'_>,start:f64,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<impl Fn(Range)->Range>>{
    Ok(normalized_plane_gap(value,path,start,program,b,c)?.map(|(form,normal)|move |u|{
        let range=form.range(u);if zero(range){range}else{range.div(normal)}
    }))
}
struct Tangent{affine:[Affine;2],path:[AffinePath;2],coefficient:f64,basis_error:f64}
struct MovingTangent<'a>{frame:super::super::friction::MovingMaterialFrame<'a>,support:[Vec<usize>;2]}
enum Normal<'a>{Affine(Affine,AffinePath),Nonlinear{expression:&'a Value,coordinates:Vec<usize>,normalized_gap:Option<(AffinePath,Range)>}}
struct ForceLaw<'a>{id:&'a str,normal:Normal<'a>,compliance:f64,normal_damping:f64,prescribed_compliance:Option<super::super::metric::PrescribedCompliance<'a>>,unilateral:bool,tangent:Option<Tangent>,moving_tangent:Option<MovingTangent<'a>>}
impl ForceLaw<'_>{
    fn gap(&self,u:Range,state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        match &self.normal{
            Normal::Affine(_,path)=>Ok(path.range(u)),
            Normal::Nonlinear{normalized_gap:Some((path,normal)),..}=>{
                let range=path.range(u);Ok(if zero(range){range}else{range.div(*normal)})
            }
            Normal::Nonlinear{expression,..}=>evaluate(expression,state,program,b,c),
        }
    }
    fn rate(&self,u:Range,state:&State<'_>,path:&Path<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        match &self.normal{
            Normal::Affine(_,curve)=>Ok(curve.speed(u)),
            Normal::Nonlinear{expression,..}=>Ok(evaluate_with_rate(expression,state,&|i|path.acceleration(i,u),program,b,c)?.1),
        }
    }
    fn partial(&self,i:usize,state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        match &self.normal{Normal::Affine(affine,_)=>Ok(exact(affine.coefficients[i])),
            Normal::Nonlinear{expression,coordinates,..}=>{
                if coordinates.binary_search(&i).is_err(){Ok(exact(0.))}
                else{Ok(evaluate_with_coordinate_partial(expression,state,i,program,b,c)?.1)}
            }}
    }
}
/// A velocity-dependent XPBD position projection is not a continuous
/// metric elastic potential. Do not silently reinterpret its derivative.
fn position_support(e:&Value,n:usize,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<usize>>>{
    struct Read{nodes:usize,limits:[usize;2],present:Vec<bool>}
    impl Read{
        fn walk(&mut self,e:&Value,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
            b.charge(2,c)?;
            self.nodes=self.nodes.checked_add(1).ok_or("E_LIMIT: compliant source expression nodes")?;
            if depth>self.limits[0]||self.nodes>self.limits[1]{return Err("E_BUDGET: admitted compliant source expression".into());}
            match e["op"].as_str(){
                Some("velocity")=>return Ok(false),
                Some("coordinate")=>{
                    let i=size(&e["index"])?;
                    *self.present.get_mut(i).ok_or("E_BINDING: compliant partial outside actual coordinate domain")?=true;
                    return Ok(true);
                }
                _=>{}
            }
            if let Some(args)=e["args"].as_array(){
                for value in args{if !self.walk(value,depth+1,b,c)?{return Ok(false);}}
            }
            Ok(true)
        }
    }
    let bytes_flags=bytes(n,std::mem::size_of::<bool>())?;
    b.reserve(bytes_flags)?;
    let mut read=Read{nodes:0,limits:[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?],present:vec![false;n]};
    let accepted=read.walk(e,0,b,c)?;
    let support=if accepted{
        let extent=read.present.iter().filter(|v|**v).count();
        b.reserve(bytes(extent,std::mem::size_of::<usize>())?)?;
        let mut coordinates=Vec::new();coordinates.try_reserve_exact(extent)?;
        for (i,present) in read.present.iter().copied().enumerate(){b.charge(1,c)?;if present{coordinates.push(i);}}
        Some(coordinates)
    }else{None};
    drop(read);b.release(bytes_flags);Ok(support)
}
fn compliant_support(e:&Value,n:usize,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<usize>>>{
    // A purely prescribed rest value cannot exert a generalized contact force.
    Ok(position_support(e,n,program,b,c)?.filter(|v|!v.is_empty()))
}
#[derive(Clone,Copy)]struct Axis{law:usize,tangent:Option<usize>}
fn axis_coefficients<'a>(laws:&'a[ForceLaw<'_>],axis:Axis)->Result<&'a[f64]>{
    let law=&laws[axis.law];
    if let Some(i)=axis.tangent{Ok(&law.tangent.as_ref().ok_or("E_INVARIANT: actual friction channel has no tangent authority")?.affine[i].coefficients)}
    else if let Normal::Affine(affine,_)=&law.normal{Ok(&affine.coefficients)}
    else{Err("E_INVARIANT: nonlinear compliant normal cannot be an unconstrained rigid dual direction".into())}
}
struct Factor{n:usize,lower:Vec<Range>,diagonal:Vec<Range>}
impl Factor{
    fn read(matrix:&[Range],n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let extent=n.checked_mul(n).ok_or("E_LIMIT: actual manifold factor size")?;
        if extent!=matrix.len(){return Err("E_TYPE: actual square manifold proof matrix".into());}
        b.reserve(bytes(extent.checked_add(n).ok_or("E_LIMIT: manifold factor workspace")?,std::mem::size_of::<Range>())?)?;
        let mut lower=vec![exact(0.);extent];let mut diagonal=vec![exact(0.);n];
        for i in 0..n{
            lower[i*n+i]=exact(1.);
            for j in 0..i{
                let mut value=matrix[i*n+j];
                for k in 0..j{b.charge(6,c)?;value=value.sub(lower[i*n+k].mul(lower[j*n+k]).mul(diagonal[k]));}
                lower[i*n+j]=value.div(diagonal[j]);
                if !lower[i*n+j].defined{return Ok(None);}
            }
            let mut value=matrix[i*n+i];
            for j in 0..i{b.charge(6,c)?;value=value.sub(lower[i*n+j].square().mul(diagonal[j]));}
            if !value.defined||value.low<=0.{return Ok(None);}
            diagonal[i]=value;
        }
        Ok(Some(Self{n,lower,diagonal}))
    }
    fn solve(&self,right:&[Range],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Range>>>{
        if right.len()!=self.n{return Err("E_TYPE: actual dual load extent".into());}
        b.reserve(bytes(self.n,std::mem::size_of::<Range>())?)?;
        let mut x=right.to_vec();
        let n=self.n;
        for i in 0..n{for j in 0..i{b.charge(4,c)?;x[i]=x[i].sub(self.lower[i*n+j].mul(x[j]));}}
        for (i,d) in self.diagonal.iter().copied().enumerate(){b.charge(4,c)?;x[i]=x[i].div(d);}
        for i in (0..n).rev(){for j in i+1..n{b.charge(4,c)?;x[i]=x[i].sub(self.lower[j*n+i].mul(x[j]));}}
        if x.iter().any(|v|!v.defined){Ok(None)}else{Ok(Some(x))}
    }
}
enum Inverse{Diagonal(Vec<f64>),Dense(Factor)}
impl Inverse{
    fn mathematical_mass(&self,acceleration:&[Range],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Range>>>{
        match self{
            Self::Dense(metric)=>metric.solve(acceleration,b,c),
            Self::Diagonal(inverse)=>{
                b.reserve(bytes(inverse.len(),std::mem::size_of::<Range>())?)?;
                let mut force=Vec::new();force.try_reserve_exact(inverse.len())?;
                for (&inverse,&a) in inverse.iter().zip(acceleration){b.charge(4,c)?;force.push(a.div(exact(inverse)));}
                Ok(Some(force))
            }
        }
    }
    fn read(inputs:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if optional(inputs,"massMatrix").is_some(){return Ok(None);}
        let inverse=&inputs["inverseMass"];
        if let Some(diagonal)=inverse["diagonal"].as_array().filter(|v|v.len()==n){
            if optional(inverse,"matrix").is_some(){return Err("E_TYPE: unique fixed kinetic metric".into());}
            b.reserve(bytes(n,8)?)?;let mut values=Vec::new();values.try_reserve_exact(n)?;
            for v in diagonal{b.charge(2,c)?;let v=real(v)?;if v<=0.{return Ok(None);}values.push(v);}
            return Ok(Some(Self::Diagonal(values)));
        }
        let Some(matrix)=inverse["matrix"].as_array().filter(|v|v.len()==n)else{return Ok(None);};
        let extent=n.checked_mul(n).ok_or("E_LIMIT: fixed full inverse mass extent")?;
        b.reserve(bytes(extent,std::mem::size_of::<Range>())?)?;let mut stored=Vec::new();stored.try_reserve_exact(extent)?;
        for row in matrix{
            let cells=row.as_array().filter(|v|v.len()==n).ok_or("E_TYPE: actual square fixed inverse mass")?;
            for v in cells{b.charge(3,c)?;stored.push(exact(real(v)?));}
        }
        for i in 0..n{for j in 0..i{b.charge(2,c)?;if stored[i*n+j].low!=stored[j*n+i].low{return Ok(None);}}}
        let factor=Factor::read(&stored,n,b,c)?;
        let workspace=bytes(stored.capacity(),std::mem::size_of::<Range>())?;
        drop(stored);b.release(workspace);
        Ok(factor.map(Self::Dense))
    }
}
struct PositionLaw<'a>{expression:&'a Value,coordinates:Vec<usize>}
struct MetricEntry<'a>{i:usize,j:usize,law:PositionLaw<'a>}
enum Kinetic<'a>{Fixed(Inverse),Configuration(Vec<MetricEntry<'a>>),Mixed(super::super::viscous::Viscous)}
impl<'a> Kinetic<'a>{
    fn read(inputs:&'a Value,n:usize,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if optional(inputs,"viscousMetric").is_some(){
            let policy=&program["continuous"]["forceBalance"];
            if policy["allowMixedViscousFiniteManifold"]!=true||policy["requireFiniteLoadSupportWindows"]!=true{
                return Ok(None);
            }
            return Ok(super::super::viscous::Viscous::read(inputs,program,n,b,c)?.map(Self::Mixed));
        }
        let Some(metric)=optional(inputs,"massMatrix")else{
            return Ok(Inverse::read(inputs,n,b,c)?.map(Self::Fixed));
        };
        if optional(inputs,"inverseMass").is_some(){return Err("E_INCONSISTENT: competing native kinetic metric authorities".into());}
        let rows=metric["entries"].as_array().filter(|v|v.len()==n&&v.iter().all(|row|row.as_array().is_some_and(|r|r.len()==n)))
            .ok_or("E_TYPE: actual complete square kinetic expression matrix")?;
        let entries=n.checked_mul(n.checked_add(1).ok_or("E_LIMIT: actual kinetic metric extent")?)
            .ok_or("E_LIMIT: actual kinetic metric upper triangle")?/2;
        b.reserve(bytes(entries,128)?)?;
        let mut actual=Vec::new();actual.try_reserve_exact(entries)?;
        for i in 0..n{for j in 0..=i{
            b.charge(32,c)?;
            if i!=j{
                let extent=crate::native_program::value_bytes(&rows[i][j],b.max_bytes,0)?;
                let transpose=crate::native_program::value_bytes(&rows[j][i],b.max_bytes,0)?;
                b.charge(extent.checked_add(transpose).ok_or("E_LIMIT: signed symmetric kinetic law comparison")?,c)?;
                // Identical signed functions are a whole-domain symmetry
                // proof. Matching samples or overlapping enclosures aren't.
                if rows[i][j]!=rows[j][i]{return Ok(None);}
            }
            let expression=&rows[i][j];
            let Some(coordinates)=position_support(expression,n,program,b,c)?else{return Ok(None);};
            actual.push(MetricEntry{i,j,law:PositionLaw{expression,coordinates}});
        }}
        Ok(Some(Self::Configuration(actual)))
    }
    fn demand(&self,acceleration:&[Range],state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Range>>>{
        let Self::Configuration(entries)=self else{
            if let Self::Fixed(inverse)=self{return inverse.mathematical_mass(acceleration,b,c);}
            if let Self::Mixed(metric)=self{return metric.observed_demand(acceleration,state,b,c);}
            return Err("E_INVARIANT: actual kinetic metric dispatch".into());
        };
        let n=acceleration.len();let bytes_force=bytes(n,std::mem::size_of::<Range>())?;
        let result=b.with_live_scope(|b|->Result<Option<Vec<Range>>>{
            let extent=n.checked_mul(n).ok_or("E_LIMIT: actual dynamic metric enclosure")?;
            let live=extent.checked_add(n.checked_mul(2).ok_or("E_LIMIT: actual kinetic demand rows")?)
                .ok_or("E_LIMIT: native kinetic demand workspace")?;
            b.reserve(bytes(live,std::mem::size_of::<Range>())?)?;
            let mut metric=vec![exact(0.);extent];
            let mut demand=vec![exact(0.);n];
            let mut speed=Vec::new();speed.try_reserve_exact(n)?;
            for i in 0..n{b.charge(12,c)?;speed.push((state.velocity)(i)?);}
            for entry in entries{
                b.charge(96,c)?;
                let [i,j]=[entry.i,entry.j];let expression=entry.law.expression;
                let (value,rate)=evaluate_with_rate(expression,state,&|_|Ok(exact(0.)),program,b,c)?;
                if !value.defined||!rate.defined{return Ok(None);}
                metric[i*n+j]=value;metric[j*n+i]=value;
                demand[i]=demand[i].add(value.mul(acceleration[j])).add(rate.mul(speed[j]));
                if i!=j{demand[j]=demand[j].add(value.mul(acceleration[i])).add(rate.mul(speed[i]));}
                // Euler–Lagrange for L=1/2 v^T M(q,t)v - V:
                // M a + dM/dt v - (1/2) grad_q(v^T M v).
                // dM/dt above follows the actual retained q,v and time.
                let coefficient=speed[i].mul(speed[j]).mul(exact(if i==j{0.5}else{1.}));
                if zero(coefficient){continue;}
                for &k in &entry.law.coordinates{
                    let (_,partial)=evaluate_with_coordinate_partial(expression,state,k,program,b,c)?;
                    if !partial.defined{return Ok(None);}
                    demand[k]=demand[k].sub(coefficient.mul(partial));
                }
            }
            if demand.iter().any(|r|!r.defined){return Ok(None);}
            if Factor::read(&metric,n,b,c)?.is_none(){return Ok(None);}
            Ok(Some(demand))
        })?;
        if result.is_some(){b.reserve(bytes_force)?;}
        Ok(result)
    }
}
/// Re-observe the actual configuration-dependent kinetic law on the whole
/// retained affine drift, not just at the step endpoints. Exact directed
/// endpoint identities make the cubic Hermite path the same affine curve.
/// This intentionally does not certify a general accelerated flight.
pub(in crate::owned_mechanics) fn verify_configuration_drift(
    program:&Value,inputs:&Value,preview:&Value,frame:&Value,b:&mut Budget,c:&AtomicBool
)->Result<Value>{
    b.with_live_scope(|b|->Result<Value>{
        use super::super::{cycle,interval::rational_clock_key,vector};
        let n=preview["coordinates"].as_array().filter(|v|!v.is_empty())
            .ok_or("E_SHAPE: actual configuration flight coordinates")?.len();
        if inputs["trajectory"]["interpolation"]!="cubic-hermite"||
            inputs["clock"]["units"]!="s"||
            [("coordinateUnits","m"),("forceUnits","N")].into_iter().any(|(key,unit)|
                inputs[key].as_array().is_none_or(|rows|rows.len()!=n||rows.iter().any(|v|v!=unit))){
            return Err("E_SCOPE: configuration drift requires exact Cartesian source flight".into());
        }
        let q0=vector(&preview["coordinates"],n,b)?;
        let v0=vector(&preview["velocity"],n,b)?;
        let q1=vector(&frame["state"]["coordinates"],n,b)?;
        let v1=vector(&frame["state"]["velocity"],n,b)?;
        let start=rational_clock_key(cycle::rational(&inputs["clock"]["start"])?);
        let end=rational_clock_key(cycle::rational(&inputs["clock"]["end"])?);
        let duration=end.sub(start);
        let dt=real(&inputs["dt"])?;
        if !start.defined||start.low!=start.high||start.low!=real(&inputs["time"])?||
            !end.defined||end.low!=end.high||!duration.defined||
            duration.low!=dt||duration.high!=dt||dt<=0.||v0!=v1{
            return Err("E_EVIDENCE: configuration drift must retain the exact source clock and velocity".into());
        }
        for i in 0..n{
            b.charge(16,c)?;
            let bound=exact(q0[i]).add(duration.mul(exact(v0[i])));
            if !bound.defined||bound.low!=q1[i]||bound.high!=q1[i]{
                return Err("E_EVIDENCE: retained configuration drift differs from exact affine endpoint".into());
            }
        }
        let kinetic=Kinetic::read(inputs,n,program,b,c)?
            .ok_or("E_EVIDENCE: actual symmetric configuration kinetic law")?;
        if !matches!(&kinetic,Kinetic::Configuration(_)){
            return Err("E_SCOPE: actual direct configuration inertia required".into());
        }
        let forces=vector(&inputs["forces"],n,b)?;
        let expressions=optional(inputs,"forceExpressions").map(|v|v.as_array().filter(|a|a.len()==n)
            .ok_or("E_SHAPE: configuration drift force expression extent")).transpose()?;
        let continuous=&program["continuous"];
        let maximum=size(&continuous["maximumIntervals"])?;
        let max_depth=size(&continuous["maximumDepth"])?;
        let minimum=real(&continuous["minimumParameterWidth"])?;
        if maximum==0||max_depth>63||minimum<=0.||minimum>1.{
            return Err("E_LIMIT: configuration drift continuous cell grant".into());
        }
        b.reserve(bytes(n,std::mem::size_of::<Range>())?)?;
        let acceleration=vec![exact(0.);n];
        b.reserve(bytes(max_depth.checked_add(2).ok_or("E_LIMIT: configuration drift stack")?,32)?)?;
        let mut pending=Vec::with_capacity(max_depth+2);
        pending.push((0.,1.,0usize));
        let(mut visited,mut proved)=(0usize,0usize);
        while let Some((lo,hi,depth))=pending.pop(){
            b.charge(32,c)?;
            visited=visited.checked_add(1).ok_or("E_LIMIT: configuration drift cells")?;
            if visited>maximum{return Err("E_EVIDENCE: configuration drift cell grant exhausted".into());}
            let u=Range::interval(lo,hi);
            let elapsed=duration.mul(u);
            let coordinate=|i:usize|->Result<Range>{
                let q=*q0.get(i).ok_or("E_SHAPE: configuration drift coordinate index")?;
                let v=*v0.get(i).ok_or("E_SHAPE: configuration drift velocity index")?;
                Ok(exact(q).add(elapsed.mul(exact(v))))
            };
            let velocity=|i:usize|->Result<Range>{Ok(exact(*v0.get(i).ok_or("E_SHAPE: configuration drift velocity index")?))};
            let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(start.add(elapsed))};
            let complete=b.with_live_scope(|b|->Result<bool>{
                let Some(demand)=kinetic.demand(&acceleration,&state,program,b,c)?else{return Ok(false);};
                for i in 0..n{
                    b.charge(8,c)?;
                    let mut supplied=exact(forces[i]);
                    if let Some(rows)=expressions{supplied=supplied.add(evaluate(&rows[i],&state,program,b,c)?);}
                    if !zero(demand[i].sub(supplied)){return Ok(false);}
                }
                Ok(true)
            })?;
            if complete{proved+=1;continue;}
            if depth>=max_depth||hi-lo<=minimum{
                return Err("E_EVIDENCE: original configuration kinetic/force law does not prove reaction-free affine drift".into());
            }
            let mid=(lo+hi)*0.5;
            if !(lo<mid&&mid<hi){return Err("E_EVIDENCE: unresolved configuration drift interval".into());}
            pending.push((mid,hi,depth+1));pending.push((lo,mid,depth+1));
        }
        b.reserve(1024)?;
        Ok(json!({"state":"proved","scope":"exact-reaction-free-configuration-dependent-affine-flight",
            "wholeIntervalCovered":true,"positiveDefiniteThroughout":true,
            "exactEulerLagrangeBalance":true,"verifiedCells":proved,"visitedCells":visited}))
    })
}

fn oriented_dot(coefficients:&[f64],values:&[Range],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let mut result=exact(0.);
    for (&g,&r) in coefficients.iter().zip(values){
        b.charge(4,c)?;if g!=0.{result=result.add(exact(g).mul(r));}
    }
    Ok(result)
}
/// A virtual-work covector is not dimensionally an all-Newton vector when
/// some coordinates are angles. Work-normalize every candidate column and
/// external demand in the same signed basis without rescaling real geometry,
/// source inertia, slip rates, or independently solved contact loads.
struct WorkBasis{rotation_levers:Vec<Option<f64>>,torque_tolerance:f64}
impl WorkBasis{
    fn read(policy:&Value,coordinates:&[Value],forces:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let any_rotation=coordinates.iter().any(|v|v=="rad");
        let Some(row)=optional(policy,"generalizedWorkNormalization")else{return Ok(None);};
        if !any_rotation||row["schema"]!="asterion.native-generalized-manifold-work-basis/1"||
            row.as_object().is_none_or(|v|v.len()!=3)||forces.len()!=coordinates.len(){
            return Err("E_BINDING: signed virtual-work normalization must bind actual matching rotational and translational coordinates".into());
        }
        let lengths=row["metresPerCoordinateUnit"].as_array().filter(|v|v.len()==coordinates.len())
            .ok_or("E_BINDING: one exact work scale per actual retained generalized coordinate")?;
        let torque_tolerance=real(&row["absoluteToleranceNewtonMetres"])?;
        if torque_tolerance<0.{return Err("E_BINDING: independently signed nonnegative generalized torque tolerance".into());}
        b.reserve(bytes(lengths.len(),std::mem::size_of::<Option<f64>>())?)?;
        let mut rotation_levers=Vec::new();rotation_levers.try_reserve_exact(lengths.len())?;
        for ((q,f),length) in coordinates.iter().zip(forces).zip(lengths){
            b.charge(32,c)?;
            let length=real(length)?;
            rotation_levers.push(match (q.as_str(),f.as_str()){
                (Some("m"),Some("N")) if length==1.=>None,
                (Some("rad"),Some("N*m")) if length>0.=>Some(length),
                _=>return Err("E_BINDING: native virtual work must pair metre/Newton or radian/Newton-metre with correctly signed scale".into()),
            });
        }
        Ok(Some(Self{rotation_levers,torque_tolerance}))
    }
    fn normalize(&self,i:usize,original:Range)->Range{
        self.rotation_levers[i].map_or(original,|lever|original.div(exact(lever)))
    }
    fn restore(&self,i:usize,normalized:Range)->Range{
        self.rotation_levers[i].map_or(normalized,|lever|normalized.mul(exact(lever)))
    }
    fn residual(&self,i:usize,normalized:Range,force_tolerance:f64)->Status{
        let proof=residual(normalized,force_tolerance);
        if self.rotation_levers[i].is_none(){proof}
        else{proof.merge(residual(self.restore(i,normalized),self.torque_tolerance))}
    }
}
fn work_column(basis:Option<&WorkBasis>,index:usize,value:Range)->Range{
    basis.map_or(value,|scale|scale.normalize(index,value))
}
fn gram(laws:&[ForceLaw<'_>],active:&[Axis],basis:Option<&WorkBasis>,b:&mut Budget,c:&AtomicBool)->Result<Option<Factor>>{
    let n=active.len();let extent=n.checked_mul(n).ok_or("E_LIMIT: actual contact Gram extent")?;
    b.reserve(bytes(extent,std::mem::size_of::<Range>())?)?;
    let mut matrix=vec![exact(0.);extent];
    for (i,&first) in active.iter().enumerate(){
        for (j,&last) in active[..=i].iter().enumerate(){
            let mut value=exact(0.);
            let a=axis_coefficients(laws,first)?;let z=axis_coefficients(laws,last)?;
            for (k,(&a,&z)) in a.iter().zip(z).enumerate(){
                b.charge(8,c)?;
                if a!=0.&&z!=0.{value=value.add(work_column(basis,k,exact(a)).mul(work_column(basis,k,exact(z))));}
            }
            matrix[i*n+j]=value;matrix[j*n+i]=value;
        }
    }
    Factor::read(&matrix,n,b,c)
}
struct CombinedNormal{rows:Vec<usize>,pairs:Vec<[usize;2]>}
struct Local{state:Status,gaps:Vec<Range>,loads:Option<Vec<Range>>,tangent:Option<Vec<Option<[Range;2]>>>,
    combined:Vec<CombinedNormal>,
    friction_state:Option<Vec<Option<&'static str>>>,friction_rates:Option<Vec<Option<[Range;2]>>>,residuals:Option<Vec<Range>>,dashpot_power:Option<Vec<Option<Range>>>,actuator_power:Option<Vec<Option<Range>>>}
impl Local{
    fn early(state:Status,gaps:Vec<Range>)->Self{Self{state,gaps,loads:None,tangent:None,combined:Vec::new(),friction_state:None,friction_rates:None,residuals:None,dashpot_power:None,actuator_power:None}}
}
struct Problem<'a,'p>{
    path:&'a Path<'p>,time:f64,metric:Kinetic<'a>,laws:Vec<ForceLaw<'a>>,active:Vec<usize>,directions:Vec<Axis>,dual:Option<Factor>,
    damping:f64,external:Option<&'a[Value]>,laws_external:Option<&'a[Value]>,potential:Option<PositionLaw<'a>>,tolerance:f64,
    original_clock:Option<[Range;2]>,finite:Option<finite_load::Support<'a>>,work_basis:Option<WorkBasis>,
}
/// On a signed one-dimensional slip direction, a zero endpoint need
/// not force division by speed. A kinetic cone-boundary reaction is also
/// an admissible static-cone reaction at a zero of a nonreversing slip.
fn nonreversing_direction(velocity:[Range;2])->Option<([Range;2],bool)>{
    for i in 0..2{
        if !zero(velocity[1-i]){continue;}
        let v=velocity[i];
        if !v.defined{continue;}
        let (sign,touches_zero)=if v.low>=0.&&v.high>0.{(1.,v.low==0.)}
            else if v.high<=0.&&v.low<0.{(-1.,v.high==0.)}else{continue;};
        let mut unit=[exact(0.);2];unit[i]=exact(sign);
        return Some((unit,touches_zero));
    }
    None
}
fn verify_coulomb(tangent:&Tangent,normal:Range,reaction:[Range;2],u:Range,tolerance:f64,
    b:&mut Budget,c:&AtomicBool)->Result<(Status,&'static str)>{
    b.charge(96,c)?;
    let [x,y]=tangent.path.each_ref().map(|p|p.speed(u));
    let raw=normal.mul(exact(tangent.coefficient));
    let radius=if raw.defined&&normal.low>=0.{Range::interval(raw.low.max(0.),raw.high.max(0.))}else{raw};
    if zero(radius)&&reaction.into_iter().all(zero){return Ok((Status::Bound,"zero-reaction"));}
    if !radius.defined||radius.low<0.{return Ok((Status::Unknown,"unresolved"));}
    if zero(x)&&zero(y){
        let required=reaction[0].square().add(reaction[1].square());
        let admissible=radius.square();
        return Ok(if required.defined&&admissible.defined&&required.high<=admissible.low{
            (Status::Bound,"stick")
        }else{(Status::Unknown,"unresolved")});
    }
    let (unit,touches_zero)=if let Some(value)=nonreversing_direction([x,y]){value}else{
        let speed=sqrt_range(x.square().add(y.square()),b,c)?;
        if !speed.defined||speed.low<=0.{return Ok((Status::Unknown,"unresolved-stick-slip-mode"));}
        ([x.div(speed),y.div(speed)],false)
    };
    let signed=[reaction[0].add(radius.mul(unit[0])),reaction[1].add(radius.mul(unit[1]))];
    if signed.into_iter().all(|v|residual(v,tolerance)==Status::Bound){
        Ok((Status::Bound,if touches_zero{"slide-or-boundary-stick-without-reversal"}else{"slide-opposes-actual-slip"}))
    }else{Ok((Status::Unknown,"unresolved"))}
}
enum MovingReaction{
    Slip{per_newton:[Range;2],columns:[Vec<Range>;2],velocities:[Range;2],regime:&'static str},
    Stick([Vec<Range>;2]),
}
fn moving_coulomb_chart(model:&MovingTangent<'_>,state:&State<'_>,n:usize,seat:Option<&finite_load::Seat<'_>>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<MovingReaction>>{
    let fixed_world_normal=seat.and_then(|value|value.fixed_world_normal_direction);
    let law_direction=model.frame.cartesian_face.and_then(|face|face.fixed_normal_direction());
    if fixed_world_normal!=law_direction{return Ok(None);}
    let rotating=seat.and_then(|value|value.rotating_scope);
    let rotor=seat.and_then(|value|value.body_local_rotor);
    if rotor!=model.frame.cartesian_face.and_then(|face|face.body_local_rotor())||
        seat.is_some_and(|value|value.configuration_rotor)!=model.frame.cartesian_face.is_some_and(|face|face.solved_rotor()){return Ok(None);}
    let independent_body=seat.and_then(|value|value.independent_body_rotation);
    if independent_body!=model.frame.cartesian_face.and_then(|face|face.independent_body_rotation())||
        seat.is_some_and(|value|value.solved_spatial_body)!=model.frame.cartesian_face.is_some_and(|face|face.solved_spatial_body()){return Ok(None);}
    if rotating!=model.frame.cartesian_face.and_then(|face|face.rotating_scope()){return Ok(None);}
    let mut basis=[[exact(0.);3];3];
    let dot=|a:[Range;3],z:[Range;3]|a.into_iter().zip(z).fold(exact(0.),|value,(x,y)|value.add(x.mul(y)));
    if rotating.is_none(){
    for (i,row) in model.frame.basis.iter().enumerate(){
        if i==2{
            if let Some(direction)=fixed_world_normal{
                // The collision proof has independently established exact
                // face orthogonality and directed orientation from original
                // coefficients. Use that same metric unit normal, not a
                // decorrelated interval of the source AST normalization.
                let norm=sqrt_range(direction.into_iter().fold(exact(0.),|sum,v|sum.add(exact(v).square())),b,c)?;
                if !norm.defined||norm.low<=0.{return Ok(None);}
                basis[2]=direction.map(|v|exact(v).div(norm));
                continue;
            }
        }
        for (j,e) in row.iter().enumerate(){basis[i][j]=evaluate(e,state,program,b,c)?;}
    }
    for i in 0..3{for j in 0..=i{
        b.charge(32,c)?;
        let reference=if i==j{1.}else{0.};
        let bound=dot(basis[i],basis[j]);
        let status=residual(bound.sub(exact(reference)),model.frame.basis_tolerance);
        if status==Status::Violating{return Ok(None);}
        if status==Status::Unknown{
            // The interval products may hide exact cancellation in the
            // original time-prescribed or signed holonomic frame. Recheck
            // the same Gram entry with its original source correlations.
            // Never replace an independently rebound geometry normal.
            if i==2&&fixed_world_normal.is_some(){return Ok(None);}
            let correlated=super::super::friction::correlated_frame_gram(
                model.frame.basis[i],model.frame.basis[j],state,program,b,c)?;
            if residual(correlated.sub(exact(reference)),model.frame.basis_tolerance)!=Status::Bound{return Ok(None);}
        }
    }}
    let [x,y,z]=basis;
    let cross=[x[1].mul(y[2]).sub(x[2].mul(y[1])),x[2].mul(y[0]).sub(x[0].mul(y[2])),x[0].mul(y[1]).sub(x[1].mul(y[0]))];
    if residual(dot(cross,z).sub(exact(1.)),model.frame.basis_tolerance)!=Status::Bound{return Ok(None);}
    }
    // A co-rotating chart is admitted only after the original two source
    // faces, analytic proper orthogonality, and the authored world tangent
    // fields independently rebind to the same carrier. At contact the
    // relative material point is coincident, so R'·(p−q)=0. The local
    // material rates and their exact virtual-work duals therefore remain
    // metric Cartesian, even with nonzero angular and translational speed.
    let mut velocities=[exact(0.);2];
    b.reserve(bytes(n,2*std::mem::size_of::<Range>())?)?;
    let mut columns=[vec![exact(0.);n],vec![exact(0.);n]];
    if let Some(face)=model.frame.cartesian_face{
        let Some(weights)=seat.and_then(|value|value.cartesian_face_weights) else{return Ok(None);};
        let Some((speeds,directions))=face.continuous(weights,state,n,program,b,c)?else{return Ok(None);};
        velocities=speeds;
        b.release(bytes(n,2*std::mem::size_of::<Range>())?);
        columns=directions;
    }else if let Some(edges)=model.frame.deforming_edges{
        let Some(weights)=seat.and_then(|entry|entry.deforming_edge_weights)else{return Ok(None);};
        let read=|row:&[Value],b:&mut Budget|->Result<[Range;3]>{
            Ok([evaluate(&row[0],state,program,b,c)?,evaluate(&row[1],state,program,b,c)?,
                evaluate(&row[2],state,program,b,c)?])
        };
        let basis=[read(model.frame.basis[0],b)?,read(model.frame.basis[1],b)?];
        let Some((speeds,directions))=edges.observe(weights,basis,state,n,program,b,c)?
            else{return Ok(None);};
        velocities=speeds;
        b.release(bytes(n,2*std::mem::size_of::<Range>())?);
        columns=directions;
    }else if let Some(displacement)=model.frame.world_anchor_increment{
        if rotating.is_some(){
            for (i,row) in model.frame.basis.iter().take(2).enumerate(){
                for (j,e) in row.iter().enumerate(){basis[i][j]=evaluate(e,state,program,b,c)?;}
            }
        }
        // The signed step law projects differences of world anchors. Its
        // continuous limit is T(t)·dr/dt, not d(T(t)·r(t))/dt. Test the same
        // virtual work, T(t)·∂r/∂q, without a fictitious frame-motion term.
        let mut world_rates=[exact(0.);3];
        for (rate,component) in world_rates.iter_mut().zip(displacement){
            *rate=evaluate_with_rate(component,state,&|_|Ok(exact(0.)),program,b,c)?.1;
        }
        velocities=[dot(basis[0],world_rates),dot(basis[1],world_rates)];
        for &slot in &model.support[0]{
            let mut work=[exact(0.);3];
            for (bound,component) in work.iter_mut().zip(displacement){
                b.charge(12,c)?;
                *bound=evaluate_with_coordinate_partial(component,state,slot,program,b,c)?.1;
            }
            columns[0][slot]=dot(basis[0],work);
            columns[1][slot]=dot(basis[1],work);
            if !columns[0][slot].defined||!columns[1][slot].defined{return Ok(None);}
        }
    }else{
        // A signed material-coordinate chart instead owns the whole
        // scalar, including basis motion in both slip and virtual work.
        for (i,row) in model.frame.displacement.iter().enumerate(){
            velocities[i]=evaluate_with_rate(row,state,&|_|Ok(exact(0.)),program,b,c)?.1;
        }
        for (i,support) in model.support.iter().enumerate(){for &slot in support{
            b.charge(12,c)?;
            let gradient=evaluate_with_coordinate_partial(model.frame.displacement[i],state,slot,program,b,c)?.1;
            if !gradient.defined{return Ok(None);}
            columns[i][slot]=gradient;
        }}
    }
    if velocities.iter().any(|v|!v.defined){return Ok(None);}
    if velocities.into_iter().all(zero){return Ok(Some(MovingReaction::Stick(columns)));}
    let (unit,touches_zero)=if let Some(value)=nonreversing_direction(velocities){value}else{
        let norm=sqrt_range(velocities[0].square().add(velocities[1].square()),b,c)?;
        if !norm.defined||norm.low<=0.{return Ok(None);}
        (velocities.map(|s|s.div(norm)),false)
    };
    let per_newton=unit.map(|s|exact(model.frame.coefficient).mul(s).neg());
    Ok(Some(MovingReaction::Slip{per_newton,columns,velocities,regime:if touches_zero{"moving-slide-or-boundary-stick-without-reversal"}
        else if rotor.is_some(){"slide-on-current-original-off-pivot-rotor-material-point"}
        else if independent_body.is_some(){"slide-on-current-original-independent-rotating-body-pivot"}
        else if rotating.is_some(){"slide-on-current-original-co-rotating-material-point"}
        else if model.frame.cartesian_face.is_some(){"slide-on-current-original-finite-body-material-point"}
        else if model.frame.deforming_edges.is_some(){"slide-on-current-original-deforming-edge-material-pair"}
        else if model.frame.world_anchor_increment.is_some(){"slide-in-prescribed-world-anchor-transport"}
        else if model.frame.configuration_dependent{"slide-in-signed-holonomic-material-chart"}
        else{"slide-in-prescribed-moving-material-frame"}}))
}
fn shared_edge_slip_ray(a:[Range;2],z:[Range;2],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if a.into_iter().any(|v|!v.defined)||z.into_iter().any(|v|!v.defined){return Ok(false);}
    if a.into_iter().all(zero)&&z.into_iter().all(zero){return Ok(true);}
    for axis in 0..2{
        if zero(a[1-axis])&&zero(z[1-axis])&&
            (a[axis].low>0.&&z[axis].low>0.||a[axis].high<0.&&z[axis].high<0.){return Ok(true);}
    }
    if a.into_iter().chain(z).any(|v|v.low!=v.high){return Ok(false);}
    // Each observed endpoint can have a different slip magnitude. The
    // direction may be any exactly identified common ray, not only an
    // authored coordinate axis. Outward bounds must prove it, not snap it.
    let a=a.map(|v|v.low);let z=z.map(|v|v.low);
    let zero_cross=crate::native_geometry::exact_affine_enclosure(&a,&[z[1],-z[0]],0.,b,c)?==[0.,0.];
    Ok(zero_cross&&crate::native_geometry::exact_affine_enclosure(&a,&z,0.,b,c)?[0]>0.)
}
fn same_edge_tangent_gauge(a:&MovingTangent<'_>,z:&MovingTangent<'_>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if a.frame.coefficient!=z.frame.coefficient{return Ok(false);}
    for (row,other) in a.frame.basis[..2].iter().zip(&z.frame.basis[..2]){
        for (one,two) in row.iter().zip(other.iter()){
            let cost=super::super::held(one,b,c)?.checked_add(super::super::held(two,b,c)?)
                .ok_or("E_LIMIT: actual common finite edge tangent gauge")?;
            b.charge(cost,c)?;
            if one!=two{return Ok(false);}
        }
    }
    Ok(true)
}
enum Column<'a>{Fixed(&'a [f64]),Moving(&'a[Range])}
impl Column<'_>{
    fn at(&self,index:usize)->Range{match self{Self::Fixed(values)=>exact(values[index]),Self::Moving(values)=>values[index]}}
}
fn stick_cone(coefficient:f64,load:Range,reaction:[Range;2])->Status{
    let capacity=load.mul(exact(coefficient)).square();
    let used=reaction[0].square().add(reaction[1].square());
    if capacity.defined&&used.defined&&used.high<=capacity.low{Status::Bound}else{Status::Unknown}
}
impl Problem<'_,'_>{
    fn work_residual(&self,index:usize,normalized:Range)->Status{
        self.work_basis.as_ref().map_or_else(||residual(normalized,self.tolerance),|basis|basis.residual(index,normalized,self.tolerance))
    }
    fn work_column(&self,index:usize,original:Range)->Range{
        work_column(self.work_basis.as_ref(),index,original)
    }
    fn combine_normal_columns(&self,u:Range,gaps:&[Range],b:&mut Budget,c:&AtomicBool)
        ->Result<(Vec<CombinedNormal>,Vec<bool>)>{
        let Some(support)=&self.finite else{return Ok((Vec::new(),Vec::new()));};
        b.reserve(bytes(self.laws.len(),128)?)?;
        let mut groups=Vec::<CombinedNormal>::new();groups.try_reserve_exact(self.laws.len())?;
        let mut alias=vec![false;self.laws.len()];
        for (i,law) in self.laws.iter().enumerate(){
            b.charge(8,c)?;
            if !law.unilateral||law.compliance!=0.||!zero(gaps[i])||law.tangent.is_some()||law.moving_tangent.is_some(){continue;}
            let Normal::Affine(column,_)=&law.normal else{continue;};
            let Some(seat)=support.seat(law.id,u,b,c)?else{continue;};
            let mut matching=None;
            for (j,group) in groups.iter().enumerate(){
                b.charge(u64::try_from(column.coefficients.len())?.checked_add(8).ok_or("E_LIMIT: exact normal column comparison")?,c)?;
                let Normal::Affine(rep,_)=&self.laws[group.rows[0]].normal else{
                    return Err("E_INVARIANT: actual combined contact representative has no exact normal column".into());
                };
                if column.coefficients==rep.coefficients{
                    if group.pairs.contains(&seat.pair){
                        return Err("E_INVARIANT: one finite pair cannot be counted twice in the same normal force group".into());
                    }
                    matching=Some(j);break;
                }
            }
            if let Some(j)=matching{
                let group=&mut groups[j];
                group.rows.try_reserve(1)?;group.pairs.try_reserve(1)?;
                group.rows.push(i);group.pairs.push(seat.pair);alias[i]=true;
            }else{
                groups.push(CombinedNormal{rows:vec![i],pairs:vec![seat.pair]});
            }
        }
        groups.retain(|group|group.rows.len()>1);Ok((groups,alias))
    }
    fn evaluate(&self,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Local>{
        let n=self.path.previous.len();
        b.reserve(bytes(n.checked_add(self.laws.len()).ok_or("E_LIMIT: local force vectors")?,192)?)?;
        let coordinate=|i|self.path.value(i,u,false);let velocity=|i|self.path.value(i,u,true);
        let state=State{coordinate:&coordinate,velocity:&velocity,time:Some(exact(self.time).add(u.mul(exact(self.path.dt))))};
        let mut gaps=Vec::new();gaps.try_reserve_exact(self.laws.len())?;
        let mut possible=true;
        for law in &self.laws{
            b.charge(8,c)?;
            if self.finite.as_ref().is_some_and(|s|s.outside_cell(law.id,u)){
                // The absent finite chart has no active infinite-plane
                // predicate or normal dual on this retained clock.
                gaps.push(Range::interval(f64::NAN,f64::NAN));continue;
            }
            let geometric_zero=if let Some(support)=&self.finite{
                support.seat(law.id,u,b,c)?.is_some_and(|seat|super::super::collision::uniform_patch_exact_zero_kind(seat.kind))
            }else{false};
            let range=if geometric_zero{exact(0.)}else{law.gap(u,&state,program,b,c)?};
            gaps.push(range);
            if law.compliance>0.{possible&=range.defined;continue;}
            if range.defined&&(range.high<0.||!law.unilateral&&range.low>0.){
                return Ok(Local::early(Status::Violating,gaps));
            }
            if !range.defined||range.low<0.||!law.unilateral&&!zero(range){possible=false;}
        }
        if !possible{return Ok(Local::early(Status::Unknown,gaps));}
        let mut acceleration=Vec::new();acceleration.try_reserve_exact(n)?;
        for i in 0..n{
            b.charge(12,c)?;
            acceleration.push(self.path.acceleration(i,u)?.add(exact(self.damping).mul(self.path.value(i,u,true)?)));
        }
        let Some(mut remaining)=self.metric.demand(&acceleration,&state,program,b,c)?else{return Ok(Local::early(Status::Unknown,gaps));};
        if let Some(potential)=&self.potential{
            if !evaluate(potential.expression,&state,program,b,c)?.defined{return Ok(Local::early(Status::Unknown,gaps));}
            for &i in &potential.coordinates{
                let gradient=evaluate_with_coordinate_partial(potential.expression,&state,i,program,b,c)?.1;
                if !gradient.defined{return Ok(Local::early(Status::Unknown,gaps));}
                remaining[i]=remaining[i].add(gradient);
            }
        }
        for (i,r) in remaining.iter_mut().enumerate(){
            b.charge(6,c)?;
            let ext=exact(self.external.map(|rows|real(&rows[i])).transpose()?.unwrap_or(0.));
            let ext=if let Some(source)=self.laws_external{ext.add(evaluate(&source[i],&state,program,b,c)?)}else{ext};
            *r=r.sub(ext);
        }
        let mut loads=vec![exact(0.);self.laws.len()];
        let mut dashpot_power=if self.laws.iter().any(|v|v.normal_damping>0.){
            b.reserve(bytes(self.laws.len(),std::mem::size_of::<Option<Range>>())?)?;
            Some(vec![None;self.laws.len()])
        }else{None};
        let mut actuator_power=if self.laws.iter().any(|v|v.prescribed_compliance.is_some()){
            b.reserve(bytes(self.laws.len(),std::mem::size_of::<Option<Range>>())?)?;
            Some(vec![None;self.laws.len()])
        }else{None};
        for (i,law) in self.laws.iter().enumerate().filter(|(_,v)|v.compliance>0.){
            b.charge(12,c)?;
            // XPBD equilibrium: C + alpha * lambda / dt^2 = 0;
            // the independent continuous dual is lambda/dt^2. The normal
            // law is a unique dimensional load, not a free least-squares
            // coefficient. Unilateral compression cannot pull a body.
            let gap=gaps[i];
            let numerator=gap.neg();
            let numerator=if law.unilateral{Range::interval(numerator.low.max(0.),numerator.high.max(0.))}
                else{numerator};
            let compliance=if let Some(source)=&law.prescribed_compliance{
                let authored_time=self.original_clock.map(|[start,end]|start.add(end.sub(start).mul(u))).or(state.time);
                let authored=State{coordinate:&coordinate,velocity:&velocity,time:authored_time};
                let value=evaluate(source.expression,&authored,program,b,c)?;
                if !value.defined||value.low<source.minimum||value.high>source.maximum{
                    return Ok(Local::early(Status::Unknown,gaps));
                }
                if let Some(rows)=&mut actuator_power{
                    let rate=evaluate_with_rate(source.expression,&authored,&|i|self.path.acceleration(i,u),program,b,c)?.1;
                    // At fixed material gap the spring's stored energy
                    // is g²/(2c). This term is work by the author-controlled
                    // stiffness, not body motion or passive dissipation.
                    let term=numerator.square().mul(rate.neg()).div(exact(2.).mul(value.square()));
                    if term.defined{rows[i]=Some(term);}
                    else if program["continuous"]["forceBalance"]["requireComplianceActuatorWork"]==true{
                        return Ok(Local::early(Status::Unknown,gaps));
                    }
                }
                value
            }else{exact(law.compliance)};
            let spring=numerator.div(compliance);
            let dashpot=if law.normal_damping==0.{exact(0.)}
                else if law.unilateral&&gap.low>0.{
                    if let Some(rows)=&mut dashpot_power{rows[i]=Some(exact(0.));}
                    exact(0.)
                }else{
                    // Independently differentiate the original signed
                    // material gap; no discrete XPBD multiplier is used.
                    let speed=law.rate(u,&state,self.path,program,b,c)?;
                    let force=speed.neg().mul(exact(law.normal_damping));
                    if !force.defined{return Ok(Local::early(Status::Unknown,gaps));}
                    let closing=speed.neg();
                    let speed_squared=if law.unilateral{
                        Range::interval(if gap.high>0.{0.}else{closing.low.max(0.)},closing.high.max(0.)).square()
                    }else{speed.square()};
                    let power=speed_squared.mul(exact(law.normal_damping));
                    if !power.defined{return Ok(Local::early(Status::Unknown,gaps));}
                    if let Some(rows)=&mut dashpot_power{rows[i]=Some(Range::interval(power.low.max(0.),power.high));}
                    if law.unilateral{Range::interval(if gap.high>0.{0.}else{force.low.max(0.)},force.high.max(0.))}
                    else{force}
                };
            let load=spring.add(dashpot);
            let load=if load.defined&&law.unilateral{Range::interval(load.low.max(0.),load.high.max(0.))}else{load};
            if !load.defined{return Ok(Local::early(Status::Unknown,gaps));}
            loads[i]=load;
            if zero(load){continue;}
            for (j,r) in remaining.iter_mut().enumerate(){
                b.charge(4,c)?;
                let direction=law.partial(j,&state,program,b,c)?;
                if !direction.defined{return Ok(Local::early(Status::Unknown,gaps));}
                *r=r.sub(load.mul(direction));
            }
        }
        let mut tangent=self.laws.iter().map(|v|(v.tangent.is_some()||v.moving_tangent.is_some()).then_some([exact(0.);2]))
            .collect::<Vec<_>>();
        let mut friction_state=self.laws.iter().map(|v|(v.tangent.is_some()||v.moving_tangent.is_some()).then_some("zero-reaction"))
            .collect::<Vec<_>>();
        b.reserve(bytes(self.laws.len(),std::mem::size_of::<Option<[Range;2]>>())?)?;
        let mut friction_rates=self.laws.iter().map(|law|law.tangent.as_ref().map(|tangent|
            tangent.path.each_ref().map(|curve|curve.speed(u)))).collect::<Vec<_>>();
        let mut moving_stick=Vec::new();
        let mut moving_rigid_slip=BTreeMap::new();
        let mut nonlinear_rigid=BTreeMap::new();
        let (combined,aliases)=self.combine_normal_columns(u,&gaps,b,c)?;
        let mut coupled_material_lanes=BTreeMap::<[usize;2],(usize,[Range;2],usize,usize)>::new();
        for (i,law) in self.laws.iter().enumerate(){
            if aliases.get(i)==Some(&true){continue;}
            let (finite,seat)=if let Some(support)=self.finite.as_ref().filter(|v|v.contains(law.id)){
                let seat=support.seat(law.id,u,b,c)?;
                (Some(seat.is_some()),seat)
            }else{(None,None)};
            if law.compliance==0.&&zero(gaps[i])
                &&finite.unwrap_or_else(||matches!(&law.normal,Normal::Nonlinear{..})){
                b.reserve(bytes(n,2*std::mem::size_of::<Range>())?.checked_add(192).ok_or("E_LIMIT: nonlinear rigid directional proof")?)?;
                let mut gradient=Vec::new();gradient.try_reserve_exact(n)?;
                for j in 0..n{
                    let focal=seat.map(|value|value.focal_gradient(j,n,b,c)).transpose()?.flatten();
                    let bound=if let Some(value)=focal{value}else{law.partial(j,&state,program,b,c)?};
                    if !bound.defined{return Ok(Local::early(Status::Unknown,gaps));}
                    gradient.push(bound);
                }
                nonlinear_rigid.insert(i,gradient);
            }
            if let Some(moving)=&law.moving_tangent{
                let active_rigid=law.compliance==0.&&(self.active.contains(&i)||nonlinear_rigid.contains_key(&i));
                if (!active_rigid&&zero(loads[i]))||moving.frame.coefficient==0.{continue;}
                let Some(observation)=moving_coulomb_chart(moving,&state,n,seat,program,b,c)?else{
                    return Ok(Local::early(Status::Unknown,gaps));
                };
                if let Some((seat,extent))=seat.and_then(|seat|
                    super::super::collision::coupled_kind(seat.kind).filter(|(_,traction)|*traction).map(|(n,_)|(seat,n))){
                    let widths=match &observation{
                        MovingReaction::Slip{velocities,..}=>*velocities,
                        MovingReaction::Stick(_)=>[exact(0.);2],
                    };
                    if let Some((old,rates,count,expected))=coupled_material_lanes.get_mut(&seat.pair){
                        let original=self.laws[*old].moving_tangent.as_ref().ok_or("E_INVARIANT: actual first finite edge material law")?;
                        if extent!=*expected||*count>=extent||!same_edge_tangent_gauge(original,moving,b,c)?||
                            !shared_edge_slip_ray(*rates,widths,b,c)?{
                            return Ok(Local::early(Status::Unknown,gaps));
                        }
                        // Affine material fields interpolate over the exact
                        // convex contact locus. Matching slip rays (or stick
                        // at all vertices) extends that regime across the
                        // locus; no distributed traction is inferred.
                        *count+=1;
                    }else{
                        b.reserve(192)?;
                        coupled_material_lanes.insert(seat.pair,(i,widths,1,extent));
                    }
                }
                match observation{
                    MovingReaction::Slip{per_newton,columns,velocities,regime}=>{
                        friction_rates[i]=Some(velocities);
                        if active_rigid{
                            // A sliding rigid contact has one unknown normal
                            // load, not independent unconstrained tangential
                            // forces. Solve the coupled wrench column.
                            b.reserve(bytes(n,std::mem::size_of::<Range>())?.checked_add(192).ok_or("E_LIMIT: rigid Coulomb wrench storage")?)?;
                            let mut wrench=Vec::new();wrench.try_reserve_exact(n)?;
                            for j in 0..n{
                                b.charge(32,c)?;
                                let normal=if let Some(gradient)=nonlinear_rigid.get(&i){gradient[j]}
                                    else{law.partial(j,&state,program,b,c)?};
                                wrench.push(normal.add(per_newton[0].mul(columns[0][j])).add(per_newton[1].mul(columns[1][j])));
                            }
                            moving_rigid_slip.insert(i,(wrench,per_newton,regime));
                        }else{
                            let reaction=per_newton.map(|scale|scale.mul(loads[i]));
                            for (j,force) in remaining.iter_mut().enumerate(){
                                b.charge(24,c)?;
                                *force=force.sub(reaction[0].mul(columns[0][j])).sub(reaction[1].mul(columns[1][j]));
                            }
                            tangent[i]=Some(reaction);friction_state[i]=Some(regime);
                        }
                    },
                    MovingReaction::Stick(columns)=>{friction_rates[i]=Some([exact(0.);2]);b.reserve(128)?;moving_stick.push((i,columns));friction_state[i]=Some("zero-slip-zero-tangential-load");}
                }
            }
        }
        if coupled_material_lanes.values().any(|entry|entry.2!=entry.3){return Ok(Local::early(Status::Unknown,gaps));}
        // Compliant forces and known slip contributions above are raw
        // physical covectors. Transform once, at the joint dual boundary.
        if self.work_basis.is_some(){
            for (i,value) in remaining.iter_mut().enumerate(){b.charge(12,c)?;*value=self.work_column(i,*value);}
        }
        if combined.is_empty()&&remaining.iter().enumerate().all(|(i,&v)|self.work_residual(i,v)==Status::Bound){
            let mut admissible=true;
            for (i,law) in self.laws.iter().enumerate(){
                if let Some(model)=&law.tangent{
                    let (status,name)=verify_coulomb(model,loads[i],[exact(0.);2],u,self.tolerance,b,c)?;
                    admissible&=status==Status::Bound;friction_state[i]=Some(name);
                }
            }
            if admissible{return Ok(Local{state:Status::Bound,gaps,loads:Some(loads),tangent:Some(tangent),combined,
                friction_state:Some(friction_state),friction_rates:Some(friction_rates),residuals:Some(remaining),dashpot_power,actuator_power});}
        }
        if !self.directions.is_empty()||!moving_stick.is_empty()||!nonlinear_rigid.is_empty(){
            let capacity=self.directions.len().checked_add(moving_stick.len().checked_mul(2).ok_or("E_LIMIT: moving friction dual axes")?)
                .and_then(|v|v.checked_add(nonlinear_rigid.len().checked_mul(3)?))
                .ok_or("E_LIMIT: coupled friction dual axes")?;
            b.reserve(bytes(capacity,192)?)?;
            let mut active=Vec::new();active.try_reserve_exact(capacity)?;
            for &axis in &self.directions{
                let column=if axis.tangent.is_none(){
                    if let Some((wrench,_,_))=moving_rigid_slip.get(&axis.law){Column::Moving(wrench)}
                    else{Column::Fixed(axis_coefficients(&self.laws,axis)?)}
                }else{Column::Fixed(axis_coefficients(&self.laws,axis)?)};
                active.push((axis,column));
            }
            for (&law,gradient) in &nonlinear_rigid{
                let extent=Axis{law,tangent:None};
                let column=moving_rigid_slip.get(&law).map_or(gradient,|(wrench,_,_)|wrench);
                active.push((extent,Column::Moving(column)));
                if self.laws[law].tangent.is_some(){
                    for k in 0..2{
                        let axis=Axis{law,tangent:Some(k)};
                        let fixed=axis_coefficients(&self.laws,axis)?;
                        b.charge(u64::try_from(fixed.len())?,c)?;
                        if fixed.iter().any(|v|*v!=0.){active.push((axis,Column::Fixed(fixed)));}
                    }
                }
            }
            for (index,vectors) in &moving_stick{for (k,column) in vectors.iter().enumerate(){
                // In a constrained coordinate space a physical tangent may
                // have identically zero generalized virtual work. Its zero
                // traction is an admissible witness, not a singular unknown.
                // Keep every column that is only numerically near zero or
                // unresolved. The actual Coulomb cone is still checked below.
                b.charge(u64::try_from(column.len())?,c)?;
                if !column.iter().all(|v|zero(*v)){
                    active.push((Axis{law:*index,tangent:Some(k)},Column::Moving(column)));
                }
            }}
            if active.is_empty(){
                return Ok(Local::early(Status::Unknown,gaps));
            }
            let rebuilt=if moving_stick.is_empty()&&moving_rigid_slip.is_empty()&&nonlinear_rigid.is_empty(){None}else{
                let count=active.len().checked_mul(active.len()).ok_or("E_LIMIT: coupled moving friction dual matrix")?;
                b.reserve(bytes(count,std::mem::size_of::<Range>())?)?;
                let mut matrix=vec![exact(0.);count];
                for (i,(_,x)) in active.iter().enumerate(){for (j,(_,z)) in active[..=i].iter().enumerate(){
                    let mut sum=exact(0.);
                    for k in 0..n{
                        b.charge(12,c)?;
                        let a=self.work_column(k,x.at(k));
                        sum=sum.add(if i==j{a.square()}else{a.mul(self.work_column(k,z.at(k)))});
                    }
                    matrix[i*active.len()+j]=sum;matrix[j*active.len()+i]=sum;
                }}
                let factor=Factor::read(&matrix,active.len(),b,c)?;
                drop(matrix);b.release(bytes(count,std::mem::size_of::<Range>())?);
                if factor.is_none(){return Ok(Local::early(Status::Unknown,gaps));}
                factor
            };
            let Some(dual)=rebuilt.as_ref().or(self.dual.as_ref()) else{return Ok(Local::early(Status::Unknown,gaps));};
            let mut rhs=Vec::new();rhs.try_reserve_exact(active.len())?;
            for (_,column) in &active{
                let value=if let (None,Column::Fixed(g))=(&self.work_basis,column){oriented_dot(g,&remaining,b,c)?}else{
                    let mut sum=exact(0.);
                    for (k,&r) in remaining.iter().enumerate(){b.charge(12,c)?;sum=sum.add(self.work_column(k,column.at(k)).mul(r));}
                    sum
                };
                rhs.push(value);
            }
            let Some(coefficients)=dual.solve(&rhs,b,c)?else{return Ok(Local::early(Status::Unknown,gaps));};
            let mut nonnegative=Status::Bound;
            for ((axis,_),&coefficient) in active.iter().zip(&coefficients){
                if let Some(i)=axis.tangent{
                    tangent[axis.law].as_mut().ok_or("E_INVARIANT: actual derived Coulomb reaction channel")?[i]=coefficient;
                }else{
                    // A least-squares negative normal alone is not a
                    // proof of impossibility within an authored tolerance.
                    if self.laws[axis.law].unilateral&&coefficient.low<0.{nonnegative=Status::Unknown;}
                    loads[axis.law]=coefficient;
                }
            }
            for (&i,(_,per_newton,regime)) in &moving_rigid_slip{
                tangent[i]=Some(per_newton.map(|scale|scale.mul(loads[i])));friction_state[i]=Some(*regime);
            }
            for (row,r) in remaining.iter_mut().enumerate(){
                let mut reaction=exact(0.);
                for ((_,column),&coefficient) in active.iter().zip(&coefficients){
                    b.charge(4,c)?;
                    reaction=reaction.add(self.work_column(row,column.at(row)).mul(coefficient));
                }
                *r=r.sub(reaction);
            }
            let mut balance=Status::Bound;
            for (i,&r) in remaining.iter().enumerate(){
                // Least-squares projection minimizes L2, not componentwise
                // max residual. Do not diagnose impossible contact on a
                // single failed component of a nonunique tolerance region.
                if self.work_residual(i,r)!=Status::Bound{balance=Status::Unknown;}
            }
            let mut friction=Status::Bound;
            for (i,law) in self.laws.iter().enumerate(){
                if let (Some(model),Some(reaction))=(&law.tangent,tangent[i]){
                    let (status,name)=verify_coulomb(model,loads[i],reaction,u,self.tolerance,b,c)?;
                    friction=friction.merge(status);friction_state[i]=Some(name);
                }
            }
            for (i,_) in &moving_stick{
                let model=self.laws[*i].moving_tangent.as_ref().ok_or("E_INVARIANT: actual prescribed stick chart")?;
                let reaction=tangent[*i].ok_or("E_INVARIANT: coupled actual unknown sticking traction")?;
                let admitted=stick_cone(model.frame.coefficient,loads[*i],reaction);
                friction=friction.merge(admitted);
                friction_state[*i]=Some(if admitted==Status::Bound{"stick-in-moving-material-frame"}else{"unresolved-moving-static-cone"});
            }
            return Ok(Local{state:balance.merge(nonnegative).merge(friction),gaps,loads:Some(loads),tangent:Some(tangent),combined,
                friction_state:Some(friction_state),friction_rates:Some(friction_rates),residuals:Some(remaining),dashpot_power,actuator_power});
        }
        let balance=remaining.iter().enumerate().fold(Status::Bound,|old,(i,&r)|old.merge(self.work_residual(i,r)));
        let mut friction=Status::Bound;
        for (i,law) in self.laws.iter().enumerate(){
            if let Some(model)=&law.tangent{
                let (status,name)=verify_coulomb(model,loads[i],[exact(0.);2],u,self.tolerance,b,c)?;
                friction=friction.merge(status);friction_state[i]=Some(name);
            }
        }
        Ok(Local{state:balance.merge(friction),gaps,loads:Some(loads),tangent:Some(tangent),combined,friction_state:Some(friction_state),friction_rates:Some(friction_rates),residuals:Some(remaining),dashpot_power,actuator_power})
    }
}
#[cfg(test)]
fn observe(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    observe_on_geometry(program,inputs,path,time,policy,None,b,c)
}
pub(super) fn observe_on_geometry(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,policy:&Value,
    geometry:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let tolerance=real(&policy["absoluteToleranceNewtons"])?;
    if tolerance<0.{return Err("E_TYPE: nonnegative manifold force balance tolerance".into());}
    let partition=&program["continuous"];
    let maximum=size(&partition["maximumIntervals"])?;let depth=size(&partition["maximumDepth"])?;let width=real(&partition["minimumParameterWidth"])?;
    let maximum_coordinates=size(&policy["maximumCoordinates"])?;let maximum_contacts=size(&policy["maximumConstraints"])?;
    if maximum==0||depth==0||depth>53||width<=0.||width>1.||maximum_coordinates==0||maximum_contacts==0{
        return Err("E_TYPE: file-owned positive affine manifold and proof interval bounds".into());
    }
    let n=path.previous.len();
    let constraints=inputs["constraints"].as_array().ok_or("E_TYPE: actual native manifold constraints")?;
    if n==0||n>maximum_coordinates||constraints.len()>maximum_contacts{
        return unresolved("actual-manifold-exceeds-its-signed-coordinate-or-constraint-grant",b);
    }
    let Some(coordinate_units)=inputs["coordinateUnits"].as_array().filter(|v|v.len()==n)else{
        return unresolved("complete-native-coordinate-units-required",b);
    };
    let Some(force_units)=inputs["forceUnits"].as_array().filter(|v|v.len()==n)else{
        return unresolved("complete-native-force-and-torque-units-required",b);
    };
    let all_cartesian=coordinate_units.iter().zip(force_units).all(|(q,f)|q=="m"&&f=="N");
    if !all_cartesian&&optional(policy,"generalizedWorkNormalization").is_none(){
        return unresolved("mixed-linear-angular-force-balance-needs-signed-virtual-work-basis",b);
    }
    let damping=real(&inputs["damping"])?;
    if damping<0.{return Err("E_TYPE: nonnegative actual mechanical damping rate".into());}
    let force_rows=|key:&str|->Result<Option<&[Value]>>{
        optional(inputs,key).map(|v|v.as_array().filter(|r|r.len()==n).map(Vec::as_slice)
            .ok_or_else(||"E_TYPE: complete actual manifold force input extent".into())).transpose()
    };
    let external=force_rows("forces")?;let laws_external=force_rows("forceExpressions")?;
    let declared_potential=optional(inputs,"potentialExpression");
    if external.is_none()&&laws_external.is_none()&&declared_potential.is_none(){return unresolved("missing-actual-force-authority",b);}
    let baseline=b.live_bytes;
    let result=(||->Result<Option<Value>>{
        let work_basis=WorkBasis::read(policy,coordinate_units,force_units,b,c)?;
        let finite=if policy["requireFiniteLoadSupportWindows"]==true{
            let Some(geometry)=geometry else{return unresolved("missing-actual-finite-support-collision-proof",b);};
            let Some(support)=finite_load::read(program,inputs,geometry,maximum,b,c)?else{
                return unresolved("finite-support-needs-proved-geometry-and-bounded-signed-windows",b);
            };
            Some(support)
        }else{None};
        let Some(metric)=Kinetic::read(inputs,n,program,b,c)?else{return unresolved("actual-kinetic-metric-needs-a-verified-symmetric-position-time-authority",b);};
        if matches!(&metric,Kinetic::Mixed(_))&&(finite.is_none()||!all_cartesian||damping!=0.){
            return unresolved("mixed-viscous-manifold-needs-finite-geometry-Cartesian-work-and-no-competing-damping",b);
        }
        let potential=if let Some(expression)=declared_potential{
            let Some(coordinates)=position_support(expression,n,program,b,c)?else{
                return unresolved("velocity-dependent-potential-requires-a-separate-generalized-force-law",b);
            };
            Some(PositionLaw{expression,coordinates})
        }else{None};
        b.reserve(bytes(constraints.len(),1024)?.checked_add(bytes(depth+2,64)?).ok_or("E_LIMIT: actual manifold proof storage")?)?;
        let mut laws=Vec::new();let mut active=Vec::new();let mut directions=Vec::new();let mut ids=BTreeSet::new();
        laws.try_reserve_exact(constraints.len())?;active.try_reserve_exact(constraints.len())?;
        directions.try_reserve_exact(constraints.len().checked_mul(3).ok_or("E_LIMIT: actual manifold load channels")?)?;
        for source in constraints{
            if super::super::cartesian_face_slide::impact_chart(&source["friction"])?.is_some(){continue;}
            let unilateral=match source["kind"].as_str(){Some("nonnegative")=>true,Some("equal")=>false,
                _=>return Err("E_TYPE: actual unilateral or bilateral manifold relation".into())};
            let compliance=real(&source["compliance"])?;
            let normal_damping=super::super::metric::declared_dashpot(source,program)?.unwrap_or(0.);
            let prescribed_compliance=super::super::metric::declared_prescribed_compliance(source,program,b,c)?;
            if source["unit"]!="m"||compliance<0.{
                return unresolved("unadmitted-compliant-or-nonmetric-load",b);
            }
            let id=source["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual manifold relation identity")?;
            if !ids.insert(id){return Err("E_SCOPE: distinct load-bearing constraint identities".into());}
            let normal=if let Some(affine)=Affine::read(&source["expression"],n,false,program,b,c)?{
                let gap=affine.path(path,time,b,c)?;Normal::Affine(affine,gap)
            }else{
                let Some(coordinates)=compliant_support(&source["expression"],n,program,b,c)?else{
                    return unresolved("normal-load-needs-actual-coordinate-support-without-velocity-dependence",b);
                };
                let normalized_gap=if finite.as_ref().is_some_and(|support|support.contains(id)){
                    normalized_plane_gap(&source["expression"],path,time,program,b,c)?
                }else{None};
                Normal::Nonlinear{expression:&source["expression"],coordinates,normalized_gap}
            };
            let (mut tangent,mut moving_tangent)=(None,None);
            let finite_row=finite.as_ref().is_some_and(|v|v.contains(id));
            if finite.is_some()&&!finite_row&&optional(&source["friction"],"geometryBinding").is_some(){
                return unresolved("geometry-bound-normal-row-missing-from-finite-support-roster",b);
            }
            let finite_mu=if finite_row{
                if !unilateral||compliance!=0.||optional(&source["friction"],"geometryBinding").is_none(){
                    return unresolved("finite-window-support-needs-an-actual-rigid-geometry-bound-law",b);
                }
                let coefficient=real(&source["friction"]["coefficient"])?;
                if coefficient<0.{return Err("E_TYPE: finite support has a negative friction coefficient".into());}
                Some(coefficient)
            }else{None};
            // For a positive coefficient, use the same independently
            // rebound basis, signed material velocities and virtual work
            // columns as ordinary non-windowed physical Coulomb contacts.
            if finite_mu!=Some(0.)&&optional(source,"friction").is_some(){
                if let Some(([first,second],coefficient,basis_error))=super::super::friction::fixed_affine_friction_frame(source,program,b,c)?{
                    let (Some(a),Some(z))=(Affine::read(first,n,true,program,b,c)?,Affine::read(second,n,true,program,b,c)?)else{
                        return unresolved("actual-friction-displacement-is-not-provably-affine",b);
                    };
                    let curves=[a.path(path,time,b,c)?,z.path(path,time,b,c)?];
                    tangent=Some(Tangent{affine:[a,z],path:curves,coefficient,basis_error});
                }else if let Some(frame)=super::super::friction::moving_tangent_frame(source,program,Some(&inputs["collisionGeometry"]),b,c)?{
                    let support=if let Some(displacement)=frame.world_anchor_increment{
                        let amount=bytes(n,std::mem::size_of::<bool>())?;
                        b.reserve(amount)?;
                        let mut union=vec![false;n];
                        for expression in displacement{
                            let Some(coordinates)=position_support(expression,n,program,b,c)?else{
                                return unresolved("world-anchor-friction-displacement-cannot-depend-on-velocity",b);
                            };
                            for index in &coordinates{b.charge(1,c)?;union[*index]=true;}
                            b.release(bytes(coordinates.len(),std::mem::size_of::<usize>())?);
                        }
                        let count=union.iter().filter(|v|**v).count();
                        if count==0{return unresolved("world-anchor-friction-needs-an-actual-generalized-work-direction",b);}
                        b.reserve(bytes(count,std::mem::size_of::<usize>())?)?;
                        let mut complete=Vec::new();complete.try_reserve_exact(count)?;
                        for (index,value) in union.into_iter().enumerate(){b.charge(1,c)?;if value{complete.push(index);}}
                        b.release(amount);
                        [complete,Vec::new()]
                    }else{
                        let (Some(a),Some(z))=(position_support(frame.displacement[0],n,program,b,c)?,
                            position_support(frame.displacement[1],n,program,b,c)?)else{
                            return unresolved("actual-moving-friction-displacement-needs-velocity-independent-coordinate-support",b);
                        };
                        if a.is_empty()&&z.is_empty(){return unresolved("actual-moving-friction-needs-an-owned-generalized-work-direction",b);}
                        [a,z]
                    };
                    moving_tangent=Some(MovingTangent{frame,support});
                }else{return unresolved("actual-friction-frame-not-independently-fixed-time-prescribed-or-signed-holonomic",b);}
            }
            let law=laws.len();
            let rigid_active=!finite_row&&compliance==0.&&matches!(&normal,Normal::Affine(_,gap) if gap.always_zero());
            if rigid_active{active.push(law);directions.push(Axis{law,tangent:None});}
            if rigid_active||compliance>0.{
                if let Some(model)=&tangent{
                    for axis in 0..2{
                        let coefficients=&model.affine[axis].coefficients;
                        b.charge(u64::try_from(coefficients.len())?,c)?;
                        if coefficients.iter().any(|v|*v!=0.){
                            directions.push(Axis{law,tangent:Some(axis)});
                        }
                    }
                }
            }
            laws.push(ForceLaw{id,normal,compliance,normal_damping,prescribed_compliance,unilateral,tangent,moving_tangent});
        }
        if finite.as_ref().is_some_and(|support|support.names().any(|id|!ids.contains(id))){
            return unresolved("finite-support-policy-names-no-actual-normal-row",b);
        }
        let dual=if directions.is_empty(){None}else{gram(&laws,&directions,work_basis.as_ref(),b,c)?};
        let original_clock=if inputs["clock"].is_null(){None}else{
            let values=["start","end"].map(|edge|super::super::cycle::rational(&inputs["clock"][edge])
                .map(super::super::interval::rational_clock_key));
            let [start,end]=values;Some([start?,end?])
        };
        let problem=Problem{path,time,metric,laws,active,directions,dual,damping,external,laws_external,potential,tolerance,original_clock,finite,work_basis};
        let mut queue=Vec::new();
        if let Some(support)=&problem.finite{
            let extent=support.cuts.len().checked_add(depth+2).ok_or("E_LIMIT: exact finite-load clock partition")?;
            b.reserve(bytes(extent,64)?)?;queue.try_reserve_exact(extent)?;
            for w in support.cuts.windows(2).rev(){b.charge(6,c)?;queue.push((w[0],w[1],0usize));}
        }else{queue.try_reserve_exact(depth+2)?;queue.push((0.,1.,0usize));}
        let mut rows=Vec::new();let mut visited=0usize;let mut edge=0.;
        let mut overall=Status::Bound;
        let identifiers=problem.laws.iter().map(|r|r.id).collect::<Vec<_>>();
        let translating_planes=problem.laws.iter().filter(|r|matches!(&r.normal,Normal::Affine(a,_) if a.time_rate!=0.))
            .map(|r|r.id).collect::<Vec<_>>();
        let nonlinear_rigid_laws=problem.laws.iter().filter(|r|r.compliance==0.&&matches!(&r.normal,Normal::Nonlinear{..})).map(|r|r.id).collect::<Vec<_>>();
        let compliant_rows=problem.laws.iter().filter(|r|r.compliance>0.).map(|r|
            json!({"constraint":r.id,"complianceMetresPerNewton":r.compliance,"normalDampingNewtonSecondsPerMetre":r.normal_damping,
                "mode":if r.unilateral{"compression-only"}else{"bilateral"},
                "timePrescribedComplianceBound":r.prescribed_compliance.as_ref().map(|v|[v.minimum,v.maximum]),
                "gapGradient":if matches!(&r.normal,Normal::Affine(..)){"exact-affine"}else{"independent-directed-coordinate-partials"}}))
            .collect::<Vec<_>>();
        let frames=problem.laws.iter().filter_map(|r|r.tangent.as_ref().map(|frame|
            json!({"constraint":r.id,"coefficient":frame.coefficient,"directedBasisErrorUpper":frame.basis_error}))).collect::<Vec<_>>();
        let moving_frames=|configuration|problem.laws.iter().filter_map(|r|r.moving_tangent.as_ref()
            .filter(|model|model.frame.configuration_dependent==configuration).map(|model|
            json!({"constraint":r.id,"coefficient":model.frame.coefficient,"basisTolerance":model.frame.basis_tolerance,
                 "slipAndVirtualWork":if model.frame.cartesian_face.is_some(){"current-original-finite-barycentric-point-without-chart-rate"}
                    else if model.frame.world_anchor_increment.is_some(){"project-directed-world-anchor-velocity-and-coordinate-derivatives"}
                    else{"differentiate-signed-material-coordinates"}})))
            .collect::<Vec<_>>();
        let prescribed_frames=moving_frames(false);let holonomic_frames=moving_frames(true);
        let has_dashpot=problem.laws.iter().any(|law|law.normal_damping>0.);
        let has_actuator=problem.laws.iter().any(|law|law.prescribed_compliance.is_some());
        let has_friction=!(frames.is_empty()&&prescribed_frames.is_empty()&&holonomic_frames.is_empty());
        let mut friction_work=exact(0.);
        let mut friction_work_complete=has_friction;
        let mut relative_dissipation=exact(0.);
        let mut stiffness_actuator_work=exact(0.);
        let mut actuator_coverage=has_actuator;
        let mut loaded_finite_coulomb=false;
        let duration=if (has_dashpot||has_actuator||has_friction)&&!inputs["clock"].is_null(){
            let time=|endpoint|->Result<Range>{Ok(super::super::interval::rational_clock_key(
                super::super::cycle::rational(&inputs["clock"][endpoint])?))};
            let duration=time("end")?.sub(time("start")?);
            if !duration.defined||duration.high<=0.{return Err("E_CLOCK: positive original clock for observed relative dissipation".into());}
            Range::interval(duration.low.max(0.),duration.high)
        }else{exact(path.dt)};
        while let Some((left,right,level))=queue.pop(){
            b.charge(12,c)?;
            let live=b.live_bytes;
            let evidence=if visited<maximum{
                visited+=1;problem.evaluate(Range::interval(left,right),program,b,c)?
            }else{Local::early(Status::Unknown,Vec::new())};
            if evidence.state==Status::Unknown&&visited<maximum&&level<depth&&right-left>width{
                let mid=left+(right-left)*0.5;
                if mid>left&&mid<right{
                    drop(evidence);b.live_bytes=live;
                    queue.push((mid,right,level+1));queue.push((left,mid,level+1));continue;
                }
            }
            if edge!=left||left>=right{return Err("E_INVARIANT: actual manifold interval partition coverage".into());}
            edge=right;overall=overall.merge(evidence.state);
            let mut relative_friction_power=Vec::new();
            if has_friction&&evidence.state==Status::Bound{
                b.reserve(bytes(problem.laws.len(),96)?)?;
                relative_friction_power.try_reserve_exact(problem.laws.len())?;
            }
            if evidence.state==Status::Bound{
                let duration=exact(right).sub(exact(left)).mul(duration);
                if has_friction{
                    let traction=evidence.tangent.as_ref().ok_or("E_INVARIANT: actual bounded friction traction roster")?;
                    let rates=evidence.friction_rates.as_ref().ok_or("E_INVARIANT: actual bounded material slip roster")?;
                    for (coefficients,rates) in traction.iter().zip(rates){
                        b.charge(32,c)?;
                        let power=(*coefficients).and_then(|traction|{
                            if traction.into_iter().all(zero){return Some(exact(0.));}
                            (*rates).map(|rates|traction[0].mul(rates[0]).add(traction[1].mul(rates[1])))
                                .filter(|value|value.defined)
                        });
                        if let Some(value)=power{
                            friction_work=friction_work.add(value.mul(duration));
                            friction_work_complete&=friction_work.defined;
                        }else if coefficients.is_some(){friction_work_complete=false;}
                        relative_friction_power.push(power.and_then(bounds));
                    }
                }
                if let Some(power)=&evidence.actuator_power{
                    for (law,measurement) in problem.laws.iter().zip(power){
                        if law.prescribed_compliance.is_none(){continue;}
                        b.charge(48,c)?;
                        if let Some(value)=measurement{stiffness_actuator_work=stiffness_actuator_work.add(value.mul(duration));}
                        else{actuator_coverage=false;}
                    }
                    if !stiffness_actuator_work.defined{return Err("E_NUMERIC: actual signed stiffness actuator work".into());}
                }else if has_actuator{actuator_coverage=false;}
                if let Some(power)=&evidence.dashpot_power{
                    for value in power.iter().flatten(){
                        b.charge(48,c)?;
                        relative_dissipation=relative_dissipation.add(value.mul(duration));
                        if !relative_dissipation.defined{return Err("E_NUMERIC: bounded native relative contact dissipation".into());}
                    }
                }
            }
            b.reserve(bytes(n.checked_add(problem.laws.len()).ok_or("E_LIMIT: actual dual observation extent")?,512)?
                .checked_add(4096).ok_or("E_LIMIT: actual manifold interval observation")?)?;
            let mut membership=vec![None;problem.laws.len()];
            let mut combined_receipts=Vec::new();combined_receipts.try_reserve_exact(evidence.combined.len())?;
            for (group_index,group) in evidence.combined.iter().enumerate(){
                b.charge(u64::try_from(group.rows.len())?,c)?;
                for &index in &group.rows{membership[index]=Some(group_index);}
                let total=evidence.loads.as_ref().and_then(|v|v.get(group.rows[0])).copied().and_then(bounds);
                b.reserve(bytes(group.rows.len(),256)?.checked_add(1024).ok_or("E_LIMIT: actual combined normal load receipt")?)?;
                combined_receipts.push(json!({"group":group_index,
                    "constraints":group.rows.iter().map(|&i|problem.laws[i].id).collect::<Vec<_>>(),
                    "actualTriangles":group.pairs,"totalNormalLoadNewtons":if evidence.state==Status::Bound{total}else{None},
                    "individualAllocation":"indeterminate","basis":"identical exact affine generalized normal columns"}));
            }
            let mut finite_cells=Vec::new();
            if let Some(support)=&problem.finite{
                finite_cells.try_reserve_exact(problem.laws.len())?;
                for (i,law) in problem.laws.iter().enumerate(){
                    if let Some(seat)=support.seat(law.id,Range::interval(left,right),b,c)?{
                        let load=if membership[i].is_none(){
                            evidence.loads.as_ref().and_then(|v|v.get(i)).copied().and_then(bounds)
                        }else{None};
                        let tangent=evidence.tangent.as_ref().and_then(|v|v.get(i)).copied().flatten()
                            .map(|each|each.map(bounds));
                        let friction=evidence.friction_state.as_ref().and_then(|v|v.get(i)).copied().flatten();
                        let proved=evidence.state==Status::Bound;
                        loaded_finite_coulomb|=proved&&tangent.is_some()&&load.is_some_and(|v|v[0]>0.);
                        let footprint_mean=if proved{
                            let resolved_load=if let Some(total)=membership[i].and_then(|group|evidence.combined.get(group))
                                .and_then(|group|evidence.loads.as_ref().and_then(|v|v.get(group.rows[0]))){
                                // Compressive aliases are nonnegative and
                                // share only the total. Any member can carry
                                // at most that total, never an equal split.
                                bounds(*total).and_then(|v|(v[0]>=0.).then_some([0.,v[1]]))
                            }else{load};
                            seat.bearing_area.zip(resolved_load).and_then(|(area,force)|{
                                let value=Range::interval(force[0],force[1]).div(Range::interval(area[0],area[1]));
                                if value.defined&&force[0]>=0.{Some([value.low.max(0.),value.high])}else{None}
                            })
                        }else{None};
                        b.reserve(1536)?;
                        finite_cells.push(json!({"constraint":law.id,"actualTriangles":seat.pair,
                            "sourceParameter":seat.range,"kind":seat.kind,
                            "actualReopenedFaceMaterialWeights":seat.cartesian_face_weights.map(|row|row.map(|v|[v.low,v.high])),
                            "actualFixedWorldNormalDirection":seat.fixed_world_normal_direction,
                            "actualCoRotatingMaterialAxes":seat.rotating_scope,"actualIndependentWorldBodyRotationAxis":seat.independent_body_rotation.flatten(),
                            "actualIndependentPrescribedProperSpatialBody":seat.independent_body_rotation==Some(None)&&!seat.solved_spatial_body,
                            "actualIndependentSolvedProperSpatialBody":seat.solved_spatial_body,"actualBodyLocalRotorAxis":seat.body_local_rotor,
                            "actualConfigurationDrivenLocalRotor":seat.configuration_rotor,
                            "uniformNormalCovectorAxis":seat.covector_axis,
                            "uniformNormalCovectorWorld":seat.covector_world,
                            "pressureDistributionIdentified":false,"centerOfPressureIdentified":false,
                            "wholeEdgeCompatibleCoulombProved":proved&&super::super::collision::coupled_kind(seat.kind)==Some((2,true)),
                            "wholeContactLocusCompatibleCoulombProved":proved&&super::super::collision::coupled_kind(seat.kind).is_some_and(|(_,traction)|traction),
                            "actualLoadedAreaIdentified":false,"combinedNormalReactionGroup":membership[i],
                            "certifiedGeometricOverlapAreaSquareMetres":seat.bearing_area,
                            "equivalentMeanNormalTractionPascals":footprint_mean,
                            "equivalentMeanNormalTractionScope":footprint_mean.map(|_|if membership[i].is_some(){
                                "conservative member bound from indistinguishable compressive group total over entire geometric overlap"
                            }else{"independent compressive resultant over entire geometric overlap, not local pressure"}),
                            "normalLoadNewtons":if proved{load}else{None},
                            "tangentLoadNewtons":if proved{tangent}else{None},
                            "frictionRegime":if proved{friction}else{None}}));
                    }
                }
            }
            let mut row=json!({"parameter":[left,right],"state":evidence.state.text(),"gapMetres":evidence.gaps.iter().copied().map(bounds).collect::<Vec<_>>(),
                "dualCoefficientsNewtons":if evidence.state==Status::Bound{evidence.loads.as_ref().map(|r|r.iter().copied().enumerate()
                    .map(|(i,value)|if membership[i].is_none(){bounds(value)}else{None}).collect::<Vec<_>>())}else{None},
                "combinedFiniteNormalReaction":combined_receipts,
                "tangentCoefficientsNewtons":if evidence.state==Status::Bound{evidence.tangent.as_ref().map(|r|r.iter().map(|v|v.map(|p|p.map(bounds))).collect::<Vec<_>>())}else{None},
                "frictionState":evidence.friction_state,"actualFiniteLoadSupport":finite_cells,
                "relativeTangentialFrictionPowerWatts":if has_friction&&evidence.state==Status::Bound{Some(relative_friction_power)}else{None},
                "stiffnessActuatorPowerWatts":if evidence.state==Status::Bound{evidence.actuator_power.as_ref()
                    .map(|rows|rows.iter().map(|v|(*v).and_then(bounds)).collect::<Vec<_>>())}else{None},
                "relativeDashpotPowerWatts":if evidence.state==Status::Bound{evidence.dashpot_power.as_ref()
                    .map(|rows|rows.iter().map(|v|(*v).and_then(bounds)).collect::<Vec<_>>())}else{None},
                "forceResidualNewtons":evidence.residuals.as_ref().map(|r|r.iter().copied().map(bounds).collect::<Vec<_>>())});
            if let Some(basis)=problem.work_basis.as_ref(){
                row.as_object_mut().ok_or("E_INVARIANT: actual generalized manifold evidence cell")?.remove("forceResidualNewtons");
                row["normalizedVirtualForceResidualNewtons"]=json!(evidence.residuals.as_ref().map(|r|r.iter().copied().map(bounds).collect::<Vec<_>>()));
                row["actualGeneralizedResidualByCoordinate"]=json!(evidence.residuals.as_ref().map(|r|r.iter().copied()
                    .enumerate().map(|(i,value)|json!({"unit":force_units[i],"enclosure":bounds(basis.restore(i,value))}))
                    .collect::<Vec<_>>()));
            }
            drop(evidence);b.live_bytes=live;
            let amount=super::super::held(&row,b,c)?;b.reserve(amount.checked_add(128).ok_or("E_LIMIT: retained manifold cells")?)?;
            rows.push(row);
        }
        if edge!=1.{return Err("E_INVARIANT: actual full manifold clock partition".into());}
        let mut receipt=json!({"state":overall.text(),"coverageComplete":true,"constraintIds":identifiers,"certifiedExactActiveRows":problem.active,
              "intervals":rows,"prescribedTranslatingPlaneRows":translating_planes,"independentNonlinearRigidSources":nonlinear_rigid_laws,
            "method":if matches!(&problem.metric,Kinetic::Mixed(_)){
                "directed original mixed inertia-plus-viscous demand with independently rebound finite normal and Coulomb duals"
            }else{"directed Euler-Lagrange demand with independently recovered rigid duals and gap-derived compliant loads"},
            "coordinateTimeKineticMetricIndependentlyBound":overall==Status::Bound&&matches!(&problem.metric,Kinetic::Configuration(_)),
            "mixedInertiaAndViscosityIndependentlyBound":overall==Status::Bound&&matches!(&problem.metric,Kinetic::Mixed(_)),
            "effectiveStepMassUsedAsPhysicalInertia":false,
            "independentPotentialGradientBound":overall==Status::Bound&&problem.potential.is_some(),
            "absoluteToleranceNewtons":tolerance,"solverMultipliersUsed":false,"geometryAuthority":false,
            "finiteSupportClockConstrained":problem.finite.is_some(),
            "scheduledFiniteSupportRows":problem.finite.as_ref().map(|v|v.names().collect::<Vec<_>>()),
            "loadedFiniteCoulombProved":overall==Status::Bound&&loaded_finite_coulomb,
            "finiteSupportScope":"normal and admitted Coulomb traction duals only on independently observed exact finite seats; no force at unloaded or uncovered cells",
            "frictionFrames":frames,"fixedAffineCoulombProved":overall==Status::Bound&&!frames.is_empty(),
            "timePrescribedFrictionFrames":prescribed_frames,
            "timePrescribedCoulombProved":overall==Status::Bound&&!prescribed_frames.is_empty(),
            "holonomicMaterialFrictionFrames":holonomic_frames,
            "holonomicMaterialCoulombProved":overall==Status::Bound&&!holonomic_frames.is_empty(),
            "compliantLoadProved":overall==Status::Bound&&!compliant_rows.is_empty(),"compliantRows":compliant_rows,
            "relativeDashpotDissipationJoules":(overall==Status::Bound&&has_dashpot).then(||
                [relative_dissipation.low.max(0.),relative_dissipation.high]),
            "dashpotEnergyScope":"relative dissipated work only; external work by a moving support is distinct",
            "relativeTangentialFrictionWorkJoules":if overall==Status::Bound&&friction_work_complete{bounds(friction_work)}else{None},
            "tangentialFrictionWorkScope":"signed traction dot actual material slip; distinct from work delivered by prescribed support motion",
            "stiffnessActuatorWorkJoules":if overall==Status::Bound&&actuator_coverage{bounds(stiffness_actuator_work)}else{None},
            "stiffnessActuatorWorkScope":"partial time derivative of stored elastic energy at the actual gap, distinct from body work"});
        if problem.work_basis.is_some(){
            receipt["generalizedWorkNormalization"]=super::super::copy(&policy["generalizedWorkNormalization"],b,c)?;
            receipt["actualGeneralizedForceUnits"]=json!(force_units);
            receipt["wholeBalanceChecksOriginalTorqueResidual"]=json!(overall==Status::Bound);
        }
        Ok(Some(receipt))
    })();
    b.live_bytes=baseline;
    if let Ok(Some(value))=&result{let amount=super::super::held(value,b,c)?;b.reserve(amount)?;}
    result
}

#[cfg(test)]
pub(in crate::owned_mechanics) mod tests{
    use super::*;
    fn data()->(Value,Value){
        let coord=|i|json!({"op":"coordinate","index":i});
        let gap=|a,z|json!({"op":"add","args":[coord(a),coord(z)]});
        (json!({"maximumExpressionNodes":128,"maximumExpressionDepth":32,"continuous":{"maximumIntervals":8,
            "maximumDepth":3,"minimumParameterWidth":0.001,"scaledTolerance":0.,
            "forceBalance":{"schema":"asterion.native-affine-manifold-force-balance-policy/1","maximumCoordinates":3,
                "maximumConstraints":2,"absoluteToleranceNewtons":1e-8}}}),
         json!({"dt":1.,"time":0.,"damping":0.,"coordinateUnits":["m","m","m"],"forceUnits":["N","N","N"],
            "inverseMass":{"matrix":[[2.,1.,0.],[1.,2.,0.],[0.,0.,0.5]]},"trajectory":{"interpolation":"linear"},
            "constraints":[{"id":"oblique-a","kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,"expression":gap(0,1)},
                {"id":"oblique-b","kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,"expression":gap(1,2)}],
            "forces":[-2.,-5.,-3.]}))
    }
    pub(in crate::owned_mechanics) fn finite_support_fixture(frictional:bool)->(Value,Value){
        finite_patch_fixture(frictional,false,false,false,0)
    }
    fn finite_patch_fixture(frictional:bool,sliding:bool,rocking:bool,sloping:bool,rotation:u8)->(Value,Value){
        let expr=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let constant=|v:f64|json!({"op":"constant","value":v});
        let q=|index|json!({"op":"coordinate","index":index});
        let mut a=[[0.,0.,0.],[0.,2.,0.],[2.,0.,0.]].map(|p|p.map(constant));
        for v in &mut a{
            v[2]=q(0);
            if frictional||sliding{
                for k in 0..2{v[k]=expr("add",vec![v[k].clone(),q(k+1)]);}
            }
        }
        if sloping{
            for v in &mut a{v[2]=expr("add",vec![v[0].clone(),q(0)]);}
        }
        if rocking{
            // The retained pose happens to be flat but the authored
            // normal virtual work varies by corner if the rocking DOF moves.
            a[2][2]=expr("add",vec![a[2][2].clone(),q(2)]);
        }
        let mut z=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]].map(|p|p.map(constant));
        if sloping{for v in &mut z{v[2]=v[0].clone();}}
        if frictional{
            // The independently anchored material support face actually
            // changes its span with a generalized coordinate. Its full
            // normalized normal remains part of the virtual-work chart.
            z[1][0]=expr("add",vec![constant(2.),q(1)]);
        }
        let rotation_frame=if rotation!=0{
            let time=json!({"op":"time"});
            let angle=if rotation==4{
                expr("mul",vec![constant(0.5),time.clone(),expr("sub",vec![constant(1.),time.clone()])])
            }else{expr("mul",vec![constant(0.25),time.clone()])};
            let make_matrix=|angle:Value|{
                let cosine=expr("cos",vec![angle.clone()]);let sine=expr("sin",vec![angle]);
                [[cosine.clone(),constant(0.),sine.clone()],[constant(0.),constant(1.),constant(0.)],
                    [expr("neg",vec![sine]),constant(0.),cosine]]
            };
            let matrix=make_matrix(angle.clone());
            let rocking_matrix=make_matrix(expr("add",vec![angle,q(0)]));
            for (translated,face) in [(true,&mut a),(false,&mut z)]{for (index,p) in face.iter_mut().enumerate(){
                let face_matrix=if translated&&rotation==2{&rocking_matrix}else{&matrix};
                let local=if rotation==4{
                    let expand=expr("mul",vec![constant(0.125),time.clone()]);
                    let x=if translated{expr("add",vec![p[0].clone(),q(1),if index==2{expand.clone()}else{constant(0.)}])}
                        else{p[0].clone()};
                    let y=if !translated&&index==2{expr("add",vec![p[1].clone(),expand])}else{p[1].clone()};
                    [x,y,if translated{q(0)}else{constant(0.)}]
                }else{[p[0].clone(),p[1].clone(),constant(0.)]};
                *p=std::array::from_fn(|axis|{
                    let mut terms=(0..3).map(|k|expr("mul",vec![face_matrix[axis][k].clone(),local[k].clone()])).collect::<Vec<_>>();
                    let offset=if rotation==3{
                        let mut local_shift=(0..3).map(|k|expr("mul",vec![face_matrix[axis][k].clone(),
                            if translated&&k==0{q(1)}else if translated&&k==2{q(0)}else{constant(0.)}])).collect::<Vec<_>>();
                        local_shift.push(constant(0.));
                        expr("add",local_shift)
                    }else if translated&&axis==2&&rotation!=4{q(0)}else{constant(0.)};
                    terms.push(offset);
                    expr("add",terms)
                });
            }}
            Some(matrix)
        }else{None};
        let first=json!({"component":"loaded","triangle":0});let second=json!({"component":"support","triangle":0});
        let edge=|i:usize,k:usize|expr("sub",vec![z[i][k].clone(),z[0][k].clone()]);
        let cross=(0..3).map(|k|{
            let (i,j)=((k+1)%3,(k+2)%3);
            expr("sub",vec![expr("mul",vec![edge(1,i),edge(2,j)]),expr("mul",vec![edge(1,j),edge(2,i)])])
        }).collect::<Vec<_>>();
        let norm=expr("sqrt",vec![expr("add",cross.iter().map(|n|expr("mul",vec![n.clone(),n.clone()])).collect())]);
        let normals=cross.iter().map(|n|expr("div",vec![n.clone(),norm.clone()])).collect::<Vec<_>>();
        let anchor=|face:&[[Value;3];3],w:[f64;3],k:usize|expr("add",(0..3).map(|i|
            expr("mul",vec![constant(w[i]),face[i][k].clone()])).collect());
        let dot=|x:&[Value],y:&[Value]|expr("add",(0..3).map(|k|
            expr("mul",vec![x[k].clone(),y[k].clone()])).collect());
        let scoped=|id:&str,wa:[f64;3],wz:[f64;3]|{
            let displacement=(0..3).map(|k|expr("sub",vec![anchor(&a,wa,k),anchor(&z,wz,k)])).collect::<Vec<_>>();
            let tangents=if let Some(matrix)=&rotation_frame{
                std::array::from_fn(|column|std::array::from_fn(|axis|matrix[axis][column].clone()))
            }else if sloping{
                // The authored support is z=x. Its in-plane x-directed
                // unit tangent rises with x; world X has a normal component.
                let diag=std::f64::consts::FRAC_1_SQRT_2;
                [[diag,0.,diag],[0.,1.,0.]].map(|p|p.map(constant))
            }else{[[1.,0.,0.],[0.,1.,0.]].map(|p|p.map(constant))};
            let friction=json!({"coefficient":if frictional{0.75}else{0.},
                "unit":"m","basis":"orthonormal-material-displacement","compliance":0.,
                "residualScale":1.,"multiplierScale":1.,
                "frame":{"schema":"asterion.native-material-virtual-work-frame/1",
                    "transport":"differentiate-signed-material-coordinates","id":id},
                "normalOffset":constant(0.),"normalVector":normals,
                "relativeDisplacement":displacement,"basisVectors":tangents,
                "expressions":tangents.iter().map(|t|dot(t,&displacement)).collect::<Vec<_>>(),
                "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":first,"second":second,
                    "anchors":{"first":{"component":"loaded","triangle":0,"barycentric":wa},
                        "second":{"component":"support","triangle":0,"barycentric":wz}}}});
            json!({"id":id,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
                "expression":expr("add",vec![dot(&normals,&displacement),constant(0.)]),"friction":friction})
        };
        let vertices=a.iter().chain(&z).enumerate().map(|(i,p)|json!({
            "id":i,"position":p,"source":{"component":if i<3{"loaded"}else{"support"}}})).collect::<Vec<_>>();
        let (mut program,mut inputs)=data();
        // The rotation-3 source has explicit full local translation
        // terms in all nine original position expressions. Its normal
        // law exceeds the smaller fixture's authored 4096-node grant.
        // The runtime's signed extent check remains unchanged.
        program["maximumExpressionNodes"]=json!(if rotation==3{8192}else{4096});
        program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]=json!(true);
        // This authored finite-contact fixture is also executed through
        // XPBD, which needs the complete explicit tangent solver policy.
        program["frictionSolve"]=json!({"basisTolerance":1e-8,"pivotTolerance":1e-9,
            "maximumIterations":24,"multiplierTolerance":1e-9});
        program["collision"]=json!({"maximumVertices":6,"maximumTriangles":2,"maximumPairs":1,
            "maximumCoverageCells":4,"leafTriangles":2,"maximumIntervals":8,"maximumDepth":4,
            "minimumParameterWidth":0.01,"allowBoundSurfaceContact":true,
            "contactLawWindows":[{"constraint":"early-contact","startParameter":0.,"endParameter":0.5},
                {"constraint":"late-contact","startParameter":0.5,"endParameter":1.}]});
        if frictional||sliding{
            inputs["inverseMass"]=json!({"diagonal":[1.,1.,1.]});
            inputs["forces"]=if frictional{json!([-2.,1.,0.])}else{json!([-2.,0.,0.])};
        }else{
            inputs["inverseMass"]=json!({"diagonal":[1.]});inputs["coordinateUnits"]=json!(["m"]);
            inputs["forceUnits"]=json!(["N"]);inputs["forces"]=json!([-2.]);
        }
        inputs["constraints"]=if rotation!=0{
            json!([scoped("early-contact",[1.,0.,0.],[0.,1.,0.]),
                scoped("late-contact",[0.,1.,0.],[0.,1.,0.])])
        }else{json!([scoped("early-contact",[1.,0.,0.],[1.,0.,0.]),
            scoped("late-contact",[0.,1.,0.],[0.,0.,1.])])};
        inputs["collisionGeometry"]=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":vertices,"surfacePhysics":{"loaded":{"domain":"surface"},"support":{"domain":"surface"}},
            "triangles":[{"id":"a","source":first,"vertices":[0,1,2],"thickness":0.},
                         {"id":"z","source":second,"vertices":[3,4,5],"thickness":0.}]});
        (program,inputs)
    }

    #[test]
    fn actual_finite_anchor_handoff_solves_independent_normal_load_in_each_clock_cell(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,inputs)=finite_support_fixture(false);
        let zero=[0.];
        let certificate=super::super::super::continuous::verify(&program,&inputs,&zero,&zero,&zero,&zero,&mut b,&c).unwrap();
        assert_eq!(certificate["state"],"proved");
        let witnessed=&certificate["continuousManifoldForceBalance"];
        assert_eq!(witnessed["finiteSupportClockConstrained"],true);
        assert_eq!(witnessed["certifiedExactActiveRows"],json!([]));
        assert_eq!(witnessed["intervals"][0]["parameter"],json!([0.,0.5]));
        assert_eq!(witnessed["intervals"][1]["parameter"],json!([0.5,1.]));
        for (i,id) in ["early-contact","late-contact"].into_iter().enumerate(){
            let row=&witnessed["intervals"][i];
            assert_eq!(row["actualFiniteLoadSupport"][0]["constraint"],id);
            assert_eq!(row["actualFiniteLoadSupport"][0]["actualTriangles"],json!([0,1]));
            assert_eq!(row["dualCoefficientsNewtons"][1-i],json!([0.,0.]));
            let load=&row["dualCoefficientsNewtons"][i];
            assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
        }
    }

    #[test]
    fn exact_finite_material_handoff_recovers_coupled_traction_and_checks_its_cone(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,mut inputs)=finite_support_fixture(true);
        let still=[0.;3];
        let run=|value:&Value,b:&mut Budget|super::super::super::continuous::verify(
            &program,value,&still,&still,&still,&still,b,&c).unwrap();
        let proved=run(&inputs,&mut b);
        assert_eq!(proved["state"],"proved");
        let witnessed=&proved["continuousManifoldForceBalance"];
        assert_eq!(witnessed["loadedFiniteCoulombProved"],true);
        for (i,id) in ["early-contact","late-contact"].into_iter().enumerate(){
            let row=&witnessed["intervals"][i]["actualFiniteLoadSupport"][0];
            assert_eq!(row["constraint"],id);
            assert_eq!(row["frictionRegime"],"stick-in-moving-material-frame");
            let tangent=&row["tangentLoadNewtons"][0];
            assert!(tangent[0].as_f64().unwrap()<=-1.&&tangent[1].as_f64().unwrap()>=-1.);
        }
        inputs["forces"][1]=json!(2.);
        let outside=run(&inputs,&mut b);
        assert_eq!(outside["geometry"]["state"],"proved");
        assert_ne!(outside["continuousManifoldForceBalance"]["state"],"proved");
        assert_eq!(outside["continuousManifoldForceBalance"]["loadedFiniteCoulombProved"],false);
    }

    #[test]
    fn actual_mixed_viscous_projection_independently_rebinds_finite_coulomb_seats()->Result<()>{
        let (mut program,mut inputs)=finite_support_fixture(true);
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step");
        program["maximumIterations"]=json!(32);
        program["residualTolerance"]=json!(1e-8);
        program["forceSolve"]=json!({"allowMixedInertialViscousMetric":true,"maximumIterations":64,
            "residualTolerance":1e-9,"relaxation":1.,"maximumForceIterationsPerStage":1});
        program["continuous"]["forceBalance"]["allowMixedViscousFiniteManifold"]=json!(true);
        program["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]=json!({"maximumSegments":2});
        let key=|numerator,denominator|json!({"numerator":numerator,"denominator":denominator});
        program["collision"]["contactLawWindows"]=json!([
            {"constraint":"early-contact","startClock":key(0,1),"endClock":key(1,2)},
            {"constraint":"late-contact","startClock":key(1,2),"endClock":key(1,1)}]);
        inputs.as_object_mut().ok_or("actual mixed source inputs")?.remove("inverseMass");
        inputs["viscousMetric"]=json!({"schema":"asterion.native-mixed-inertial-viscous-metric/1",
            "diagonalMassKg":[0.,2.,2.],"diagonalDragKgPerSecond":[4.,0.,0.]});
        inputs["state"]=json!({"coordinates":[0.,0.,0.],"velocity":[0.,0.,0.],"multipliers":[0.,0.],
            "frictionMultipliers":[[0.,0.],[0.,0.]]});
        inputs["clock"]=json!({"start":key(0,1),"end":key(1,1),"units":"s"});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let rejected=super::super::super::execute(&program,&inputs,&mut b,&c);
        assert!(rejected.err().is_some_and(|error| error.to_string().contains("actual phase-space scales")));
        // The signed mixed dynamics contract requires explicit physical
        // normalization. This metre/Newton fixture uses unit metre and
        // metre-per-second state scales and one Newton generalized scales.
        inputs["stateScale"]=json!([1.,1.,1.,1.,1.,1.]);
        inputs["forceScale"]=json!([1.,1.,1.]);
        let mut b=Budget::new(1<<28,1<<30);
        let output=super::super::super::execute(&program,&inputs,&mut b,&c)?;
        let children=output["segmentFrames"].as_array().ok_or("two actual mixed Coulomb children")?;
        assert_eq!(children.len(),2);
        for (index,child) in children.iter().enumerate(){
            let law=["early-contact","late-contact"][index];
            let proof=&child["continuousVerification"]["continuousManifoldForceBalance"];
            assert_eq!(proof["state"],"proved");
            assert_eq!(proof["mixedInertiaAndViscosityIndependentlyBound"],true);
            assert_eq!(proof["loadedFiniteCoulombProved"],true);
            assert_eq!(proof["solverMultipliersUsed"],false);
            assert!(proof["intervals"].as_array().unwrap().iter().all(|cell|
                cell["actualFiniteLoadSupport"].as_array().unwrap().iter().any(|row|row["constraint"]==law)));
        }
        Ok(())
    }

    fn sustained_sliding_edge_fixture(oblique:bool,deforming:bool,material:bool)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|v:f64|json!({"op":"constant","value":v});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let (a,z,normal,basis)=if oblique{
            // The orthogonal binary64 products cancel exactly even though
            // the normal's length rounds to one. The second material edge
            // translates along both nonzero projected world axes. Closure
            // needs source cancellation, not singleton world coordinates.
            let translate=|k:f64|e("mul",vec![c(k),q(1)]);
            ([[c(-0.8),c(0.),e("add",vec![q(0),c(0.6)])],
                [c(0.8),c(0.),e("sub",vec![q(0),c(0.6)])],[c(0.),c(0.),e("add",vec![q(0),c(1.)])]],
             [[translate(0.8),c(-0.5),translate(-0.6)],
                [translate(0.8),c(0.5),translate(-0.6)],
                [translate(0.8),c(0.),e("add",vec![c(-1.),translate(-0.6)])]],
             [c(0.6),c(0.),c(0.8)],[[c(0.8),c(0.),c(-0.6)],[c(0.),c(1.),c(0.)]])
        }else if material{
            let spin=|k:f64|e("mul",vec![c(k),json!({"op":"time"})]);
            let pose=|base:f64,k:f64|e("add",vec![q(1),c(base),spin(k)]);
            // A expands along x and slides. B turns about its crossing
            // center as its two ends move oppositely in x. The two actual
            // material point velocities are not interpolated at the
            // stale authored midpoint of the sliding body.
            ([[pose(-2.,-0.125),c(0.),q(0)],[pose(2.,0.125),c(0.),q(0)],
                [q(1),c(0.),e("add",vec![q(0),c(1.)])]],
             [[spin(0.0625),c(-0.5),c(0.)],[spin(-0.0625),c(0.5),c(0.)],[c(0.),c(0.),c(-1.)]],
             [c(0.),c(0.),c(1.)],[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]])
        }else if deforming{
            let pose=|a:f64,k:f64|e("add",vec![c(a),e("mul",vec![c(k),q(1)])]);
            // Both finite original edges change length, direction and
            // material velocity. Only their normal displacement is uniform.
            ([[c(-1.),pose(0.,-0.125),q(0)],[pose(1.,0.25),pose(0.,0.5),q(0)],
                [c(0.),c(0.),e("add",vec![q(0),c(1.)])]],
             [[q(1),c(-0.5),c(0.)],[pose(0.,0.75),pose(0.5,0.25),c(0.)],[q(1),c(0.),c(-1.)]],
             [c(0.),c(0.),c(1.)],[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]])
        }else{
            ([[c(-1.),c(0.),q(0)],[c(1.),c(0.),q(0)],[c(0.),c(0.),e("add",vec![q(0),c(1.)])]],
             [[q(1),c(-0.5),c(0.)],[q(1),c(0.5),c(0.)],[q(1),c(0.),c(-1.)]],
             [c(0.),c(0.),c(1.)],[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]])
        };
        let weights=[0.5,0.5,0.0];
        let anchor=|f:&[[Value;3];3],k:usize|e("add",(0..3).map(|i|
            e("mul",vec![c(weights[i]),f[i][k].clone()])).collect());
        let signed:Vec<_>=(0..3).map(|k|e("sub",vec![anchor(&a,k),anchor(&z,k)])).collect();
        let dot=|x:&[Value;3]|e("add",(0..3).map(|k|e("mul",vec![x[k].clone(),signed[k].clone()])).collect());
        let first=json!({"component":"loaded","triangle":0});let second=json!({"component":"support","triangle":0});
        let law=json!({"id":"sliding-edge","kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
            "expression":e("add",vec![dot(&normal),c(0.)]),
            "friction":{"coefficient":if material{0.5}else{0.},"unit":"m","basis":"orthonormal-material-displacement","compliance":0.,
                "residualScale":1.,"multiplierScale":1.,"frame":if material{json!({"schema":"asterion.native-deforming-finite-edge-coulomb/1",
                    "id":"measured-test-edge-law","transport":"reopen-current-crossed-material-edges",
                    "parameterEvidence":["authorized fixture material coefficient"]})}else{json!("source-edge-normal")},"normalOffset":c(0.),
                "normalVector":normal,"relativeDisplacement":signed,"basisVectors":basis,
                "expressions":[dot(&basis[0]),dot(&basis[1])],
                "geometryBinding":{"frame":"world","units":"m","normal":if deforming{"oriented-first-cross-second-deforming-edges"}else{"oriented-first-cross-second-edge"},
                    "first":first,"second":second,
                    "anchors":{"first":{"component":"loaded","triangle":0,"barycentric":weights},
                        "second":{"component":"support","triangle":0,"barycentric":weights}}}}});
        let vertices=a.iter().chain(&z).enumerate().map(|(i,p)|json!({
            "id":i,"position":p,"source":{"component":if i<3{"loaded"}else{"support"}}})).collect::<Vec<_>>();
        let mut output=data();
        output.0["maximumExpressionNodes"]=json!(4096);
        output.0["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]=json!(true);
        output.0["frictionSolve"]=json!({"basisTolerance":1e-8});
        output.0["collision"]=json!({"maximumVertices":6,"maximumTriangles":2,"maximumPairs":1,
            "maximumCoverageCells":4,"leafTriangles":2,"maximumIntervals":16,"maximumDepth":5,
            "minimumParameterWidth":0.001,"allowBoundSurfaceContact":true,"allowNormalOnlySlidingEdgeContact":true,
            "allowDeformingNormalOnlyEdgeContact":deforming,"allowCoulombSlidingEdgeContact":material,
            "allowDeformingCoulombEdgeContact":material,"contactLawWindows":[{"constraint":"sliding-edge","startParameter":0.,"endParameter":1.}]});
        output.1["inverseMass"]=json!({"diagonal":[1.,1.]});
        output.1["coordinateUnits"]=json!(["m","m"]);output.1["forceUnits"]=json!(["N","N"]);output.1["forces"]=json!([if oblique{-1.6}else{-2.},0.]);
        output.1["constraints"]=json!([law]);
        output.1["collisionGeometry"]=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":vertices,"surfacePhysics":{"loaded":{"domain":"surface"},"support":{"domain":"surface"}},
            "triangles":[{"id":"a","source":first,"vertices":[0,1,2],"thickness":0.},
                         {"id":"z","source":second,"vertices":[3,4,5],"thickness":0.}]});
        output
    }

    #[test]
    fn actual_sliding_edge_support_recovers_load_without_inventing_a_fixed_material_anchor()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,inputs)=sustained_sliding_edge_fixture(false,false,false);
        let origin=[0.,0.];let end=[0.,0.25];let velocity=[0.,0.25];
        let observed=super::super::super::continuous::verify(&program,&inputs,&origin,&velocity,&end,&velocity,&mut b,&cancel)?;
        assert_eq!(observed["state"],"proved");
        let cells=observed["continuousManifoldForceBalance"]["intervals"].as_array().unwrap();
        assert!(!cells.is_empty());
        for cell in cells{
            let seat=&cell["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],"exact-frictionless-crossed-sliding-edges-with-uniform-normal-covector");
            assert_eq!(seat["uniformNormalCovectorAxis"],2);
            let load=&seat["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
            assert!(seat["tangentLoadNewtons"].is_null());
        }
        let exit=[0.,1.25];let fast=[0.,1.25];
        let unsupported=super::super::super::continuous::verify(&program,&inputs,&origin,&fast,&exit,&fast,&mut b,&cancel)?;
        assert_ne!(unsupported["state"],"proved");
        let mut friction=inputs;
        friction["constraints"][0]["friction"]["coefficient"]=json!(0.1);
        assert!(super::super::super::continuous::verify(&program,&friction,&origin,&velocity,&end,&velocity,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn normal_only_deforming_finite_edges_carry_actual_load_in_direct_and_staged_motion()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (mut program,mut inputs)=sustained_sliding_edge_fixture(false,true,false);
        let key=|n|json!({"numerator":n,"denominator":1});
        program["schema"]=json!("asterion.mechanics/1");program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step");program["warmStart"]=json!(false);
        program["residualTolerance"]=json!(1e-8);program["maximumIterations"]=json!(8);
        program["frictionSolve"]=json!({"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":24,"multiplierTolerance":1e-9});
        program["collision"]["contactLawWindows"]=json!([{"constraint":"sliding-edge","startClock":key(0),"endClock":key(1)}]);
        inputs["clock"]=json!({"start":key(0),"end":key(1),"units":"s"});
        inputs["state"]=json!({"coordinates":[0.,0.125],"velocity":[0.,0.125]});
        let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        let proof=&direct["continuousVerification"];
        let mut proved_finite=false;
        for pair in proof["geometry"]["pairs"].as_array().unwrap(){
            for cell in pair["intervals"].as_array().unwrap(){
                let actual=&cell["normalOnlySlidingEdgeContact"];
                assert_eq!(actual["changingSourceEdgeDirectionsIndependentlyProved"],true);
                assert_eq!(actual["uniformMaterialTranslationForTangents"],false);
                assert_eq!(actual["allIntersectionParametersStrictlyInterior"],true);
                proved_finite=true;
            }
        }
        assert!(proved_finite);
        let cells=proof["continuousManifoldForceBalance"]["intervals"].as_array().unwrap();
        assert!(!cells.is_empty());
        for cell in cells{
            let seat=&cell["actualFiniteLoadSupport"][0];
            let load=&seat["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
            assert!(seat["tangentLoadNewtons"].is_null());
        }
        program["operation"]=json!("constrained-step-stage");
        program["forceSolve"]["maximumProjectionSweepsPerStage"]=json!(8);
        let staged=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],*proof);
        program["operation"]=json!("constrained-step");
        let mut unsigned=program.clone();
        unsigned["collision"]["allowDeformingNormalOnlyEdgeContact"]=json!(false);
        assert!(super::super::super::execute(&unsigned,&inputs,&mut b,&cancel).is_err());
        inputs["state"]["coordinates"][1]=json!(4.);
        let off_edge=super::super::super::execute(&program,&inputs,&mut b,&cancel);
        assert!(!off_edge.is_ok_and(|output|output["converged"]==true));
        Ok(())
    }

    #[test]
    fn independent_actual_crossed_edge_material_slip_transports_work_during_prescribed_deformation()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let (mut program,mut inputs)=sustained_sliding_edge_fixture(false,true,true);
        let key=|n|json!({"numerator":n,"denominator":1});
        program["schema"]=json!("asterion.mechanics/1");program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step");program["warmStart"]=json!(false);
        program["residualTolerance"]=json!(1e-8);program["maximumIterations"]=json!(8);
        program["frictionSolve"]=json!({"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":24,
            "multiplierTolerance":1e-9,"allowDeformingEdgeMaterialTransport":true});
        program["collision"]["contactLawWindows"]=json!([{"constraint":"sliding-edge","startClock":key(0),"endClock":key(1)}]);
        inputs["clock"]=json!({"start":key(0),"end":key(1),"units":"s"});
        inputs["state"]=json!({"coordinates":[0.,0.125],"velocity":[0.,0.125]});
        inputs["forces"]=json!([-2.,1.]);
        let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.,0.25]));
        assert_eq!(direct["state"]["frictionMultipliers"],json!([[-1.,0.]]));
        assert_eq!(direct["residuals"][0]["friction"]["basisScope"],
            "actual-current-crossed-original-edge-parameters-frozen-in-material-increment");
        let proof=&direct["continuousVerification"];
        let force=&proof["continuousManifoldForceBalance"];
        assert_eq!(force["loadedFiniteCoulombProved"],true);
        let cells=force["intervals"].as_array().unwrap();
        assert!(!cells.is_empty());
        for cell in cells{
            let seat=&cell["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],"exact-coulomb-deforming-crossed-edges-with-current-material-transport");
            assert_eq!(seat["frictionRegime"],"slide-on-current-original-deforming-edge-material-pair");
            let force=&seat["tangentLoadNewtons"][0];
            assert!(force[0].as_f64().unwrap()<= -1.&&force[1].as_f64().unwrap()>= -1.);
        }
        assert!(force["relativeTangentialFrictionWorkJoules"][1].as_f64().is_some_and(|work|work<0.));
        let original_cells=proof["geometry"]["pairs"][0]["intervals"].as_array().unwrap();
        let w=&original_cells.last().unwrap()["coulombSlidingEdgeContact"]["actualDeformingEdgeMaterialWeights"][0];
        // At t=1 the actual material world crossing is x=0, whereas the
        // authored normal-row midpoint has x=0.25 and is not the seat.
        let located=1.875/4.25;
        assert!(w[0].as_f64().unwrap()<=located&&w[1].as_f64().unwrap()>=located);
        let law=&inputs["constraints"][0]["friction"];
        let edges=super::super::super::deforming_edge_transport::EdgeMaterial::read(
            law,&inputs["collisionGeometry"],&mut b,&cancel)?.unwrap();
        let speed=[0.,0.125];let a=[0.,0.125];let z=[0.,0.25];
        let original=super::super::super::expression::State{coordinates:&a,velocity:&speed,time:Some(0.)};
        let terminal=super::super::super::expression::State{coordinates:&z,velocity:&speed,time:Some(1.)};
        let (material_delta,work)=edges.incremental(law["basisVectors"][0].as_array().unwrap(),terminal,original,true,&program,&mut b,&cancel)?;
        assert!((material_delta-(0.125+(2.*located-1.)*0.125)).abs()<1e-12);
        assert_eq!(work,vec![(1,1.)]);
        program["operation"]=json!("constrained-step-stage");
        program["forceSolve"]["maximumProjectionSweepsPerStage"]=json!(8);
        let staged=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],*proof);

        program["operation"]=json!("constrained-step");
        program["frictionSolve"]["allowDeformingEdgeMaterialTransport"]=json!(false);
        assert!(super::super::super::execute(&program,&inputs,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn signed_oblique_sliding_edges_recover_a_world_normal_load_and_reject_near_normals()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,inputs)=sustained_sliding_edge_fixture(true,false,false);
        let run=|value:&Value,normal_pose:f64,offset:f64,b:&mut Budget|super::super::super::continuous::verify(
            &program,value,&[normal_pose,0.],&[0.,offset],&[normal_pose,offset],&[0.,offset],b,&cancel);
        let result=run(&inputs,0.,0.125,&mut b)?;
        assert_eq!(result["state"],"proved");
        let geometry=result["geometry"]["pairs"][0]["intervals"].as_array().unwrap();
        assert!(!geometry.is_empty());
        for cell in geometry{
            assert_eq!(cell["normalOnlySlidingEdgeContact"]["normalClosureProof"],"reduced-source-bases-on-retained-clock");
        }
        let cells=result["continuousManifoldForceBalance"]["intervals"].as_array().unwrap();
        assert!(!cells.is_empty());
        for cell in cells{
            let seat=&cell["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],"exact-frictionless-crossed-sliding-edges-with-uniform-normal-covector");
            assert!(seat["uniformNormalCovectorAxis"].is_null());
            assert_eq!(seat["uniformNormalCovectorWorld"],json!([0.6,0.,0.8]));
            let load=&seat["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
        }
        let no_touch=run(&inputs,0.0625,0.125,&mut b)?;
        assert_ne!(no_touch["state"],"proved");
        let exit=run(&inputs,0.,1.25,&mut b)?;
        assert_ne!(exit["state"],"proved");

        let mut untimed=program.clone();
        untimed["collision"].as_object_mut().unwrap().remove("contactLawWindows");
        assert!(super::super::super::continuous::verify(&untimed,&inputs,&[0.,0.],&[0.,0.125],&[0.,0.125],
            &[0.,0.125],&mut b,&cancel).is_err());

        let direction=std::f64::consts::FRAC_1_SQRT_2;
        for bad in [[f64::from_bits(0.6f64.to_bits()+1),0.,0.8],[-0.6,0.,-0.8],[0.3,0.,0.4],
            [direction,0.,direction]]{
            let mut altered=inputs.clone();
            for (i,coefficient) in bad.into_iter().enumerate(){
                let e=json!({"op":"constant","value":coefficient});
                altered["constraints"][0]["friction"]["normalVector"][i]=e.clone();
                altered["constraints"][0]["expression"]["args"][0]["args"][i]["args"][0]=e;
            }
            assert!(run(&altered,0.,0.125,&mut b).is_err());
        }
        Ok(())
    }

    #[test]
    fn fixed_crossed_edges_carry_signed_incremental_coulomb_traction_and_measure_work()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (mut program,mut inputs)=sustained_sliding_edge_fixture(false,false,false);
        program["collision"]["allowCoulombSlidingEdgeContact"]=json!(true);
        program["collision"]["allowNormalOnlySlidingEdgeContact"]=json!(false);
        program["frictionSolve"]["allowPrescribedIncrementalTransport"]=json!(true);
        inputs["constraints"][0]["friction"]["coefficient"]=json!(0.5);
        inputs["constraints"][0]["friction"]["frame"]=json!({
            "schema":"asterion.native-prescribed-incremental-friction-frame/1",
            "transport":"project-actual-world-anchor-increment-into-prescribed-tangent",
            "id":"actual-edge-material-increment"});
        inputs["forces"][1]=json!(1.);
        let run=|p:&Value,v:&Value,a:f64,z:f64,b:&mut Budget|super::super::super::continuous::verify(
            p,v,&[0.,a],&[0.,z-a],&[0.,z],&[0.,z-a],b,&cancel);
        let encloses=|value:&Value,target:f64|value[0].as_f64().zip(value[1].as_f64())
            .is_some_and(|(lo,hi)|lo<=target&&target<=hi);
        let slip=run(&program,&inputs,0.,0.25,&mut b)?;
        let manifold=&slip["continuousManifoldForceBalance"];
        assert_eq!(slip["state"],"proved");
        assert_eq!(manifold["solverMultipliersUsed"],false);
        assert_eq!(manifold["loadedFiniteCoulombProved"],true);
        assert!(encloses(&manifold["relativeTangentialFrictionWorkJoules"],-0.25));
        assert!(manifold["relativeTangentialFrictionWorkJoules"][1].as_f64().unwrap()<0.);
        for cell in manifold["intervals"].as_array().unwrap(){
            let seat=&cell["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],"exact-coulomb-crossed-sliding-edges-with-uniform-material-translation");
            assert_eq!(seat["frictionRegime"],"slide-in-prescribed-world-anchor-transport");
            assert!(encloses(&seat["normalLoadNewtons"],2.));
            assert!(encloses(&seat["tangentLoadNewtons"][0],1.));
            assert!(encloses(&seat["tangentLoadNewtons"][1],0.));
        }
        let observed=&slip["geometry"]["pairs"][0]["intervals"][0]["coulombSlidingEdgeContact"];
        assert_eq!(observed["uniformMaterialTranslationForTangents"],true);
        assert_eq!(observed["continuousLoadTransferProved"],false);

        let mut stick_input=inputs.clone();
        stick_input["forces"][1]=json!(0.25);
        let stick=run(&program,&stick_input,0.125,0.125,&mut b)?;
        let manifold=&stick["continuousManifoldForceBalance"];
        assert_eq!(stick["state"],"proved");
        assert!(encloses(&manifold["relativeTangentialFrictionWorkJoules"],0.));
        let seat=&manifold["intervals"][0]["actualFiniteLoadSupport"][0];
        assert_eq!(seat["frictionRegime"],"stick-in-moving-material-frame");
        assert!(encloses(&seat["tangentLoadNewtons"][0],0.25));

        stick_input["forces"][1]=json!(1.25);
        let overloaded=run(&program,&stick_input,0.125,0.125,&mut b)?;
        assert_eq!(overloaded["geometry"]["state"],"proved");
        assert_ne!(overloaded["continuousManifoldForceBalance"]["state"],"proved");
        let exit=run(&program,&inputs,0.,1.25,&mut b)?;
        assert_ne!(exit["state"],"proved");
        let mut fabricated=inputs.clone();
        fabricated["constraints"][0]["friction"]["expressions"][0]=json!({"op":"constant","value":0.});
        assert!(run(&program,&fabricated,0.,0.25,&mut b).is_err());
        let mut unsigned=program.clone();
        unsigned["collision"]["allowCoulombSlidingEdgeContact"]=json!(false);
        assert!(run(&unsigned,&inputs,0.,0.25,&mut b).is_err());
        Ok(())
    }

    fn axial_crossed_edge_fixture(angle_scale:f64,reference_level:f64)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|v:f64|json!({"op":"constant","value":v});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let time=json!({"op":"time"});
        let make_matrix=|scale| {
            let angle=e("mul",vec![c(scale),time.clone()]);
            let a=e("cos",vec![angle.clone()]);
            let z=e("sin",vec![angle]);
            [[a.clone(),e("neg",vec![z.clone()]),c(0.)],[z,a,c(0.)],[c(0.),c(0.),c(1.)]]
        };
        let face=|basis:[[Value;3];3],local:[[f64;3];3],shift:[Value;3]|{
            local.map(|point|std::array::from_fn(|world|{
                let project=|v:[Value;3],offset:Value|{let mut items=Vec::new();
                    for j in 0..3{items.push(e("mul",vec![basis[world][j].clone(),v[j].clone()]));}
                    items.push(offset);e("add",items)};
                project(point.map(c),project(shift.clone(),c(0.)))
            }))
        };
        let a=face(make_matrix(0.125),[[-1.,0.,0.],[1.,0.,0.],[0.,0.,1.]],[c(0.),c(0.),q(0)]);
        let z=face(make_matrix(angle_scale),[[0.,-0.5,reference_level],[0.,0.5,reference_level],[0.,0.,-1.+reference_level]],
            [q(1),c(0.),c(0.)]);
        let weights=[0.5,0.5,0.0];
        let anchor=|f:&[[Value;3];3],k:usize|e("add",(0..3).map(|i|
            e("mul",vec![c(weights[i]),f[i][k].clone()])).collect());
        let signed:Vec<_>=(0..3).map(|k|e("sub",vec![anchor(&a,k),anchor(&z,k)])).collect();
        let dot=|x:&Value|e("add",(0..3).map(|k|e("mul",vec![x[k].clone(),signed[k].clone()])).collect());
        let (mut program,mut inputs)=sustained_sliding_edge_fixture(false,false,false);
        program["collision"]["allowPrescribedRotatingSlidingEdgeContact"]=json!(true);
        inputs["collisionGeometry"]["vertices"]=json!(a.iter().chain(&z).enumerate().map(|(i,p)|json!({
            "id":i,"position":p,"source":{"component":if i<3{"loaded"}else{"support"}}})).collect::<Vec<_>>());
        let law=&mut inputs["constraints"][0];
        law["expression"]=e("add",vec![dot(&law["friction"]["normalVector"]),c(0.)]);
        law["friction"]["expressions"]=json!([dot(&law["friction"]["basisVectors"][0]),dot(&law["friction"]["basisVectors"][1])]);
        law["friction"]["relativeDisplacement"]=json!(signed);
        law["friction"]["geometryBinding"]["normal"]=json!("oriented-first-cross-second-edge-in-prescribed-axial-frame");
        (program,inputs)
    }

    #[test]
    fn prescribed_axial_edges_rotate_in_world_slide_in_reference_and_carry_normal_reaction()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,inputs)=axial_crossed_edge_fixture(0.125,0.);
        let run=|p:&Value,v:&Value,normal:f64,endpoint:f64,b:&mut Budget|super::super::super::continuous::verify(
            p,v,&[normal,0.],&[0.,endpoint],&[normal,endpoint],&[0.,endpoint],b,&cancel);
        let result=run(&program,&inputs,0.,0.25,&mut b)?;
        assert_eq!(result["state"],"proved");
        for cell in result["geometry"]["pairs"][0]["intervals"].as_array().unwrap(){
            let support=&cell["normalOnlySlidingEdgeContact"];
            assert_eq!(support["normalClosureProof"],"shared-proper-axial-frame-on-retained-clock");
            assert_eq!(support["edgeIntervalReferenceFrame"],"proved-prescribed-orthogonal-rotation-axis");
        }
        let manifold=&result["continuousManifoldForceBalance"];
        assert_eq!(manifold["solverMultipliersUsed"],false);
        for cell in manifold["intervals"].as_array().unwrap(){
            let seat=&cell["actualFiniteLoadSupport"][0];
            let load=&seat["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
        }
        assert_ne!(run(&program,&inputs,0.,1.25,&mut b)?["state"],"proved");
        assert_ne!(run(&program,&inputs,0.0625,0.25,&mut b)?["state"],"proved");
        for (scale,height) in [(0.25,0.),(0.125,0.0625)]{
            let (p,v)=axial_crossed_edge_fixture(scale,height);
            assert!(run(&p,&v,0.,0.25,&mut b).is_err());
        }
        Ok(())
    }

    fn simultaneous_bearing_footprints(aliased:bool)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let mut vertices=Vec::new();let mut triangles=Vec::new();let mut constraints=Vec::new();
        let mut windows=Vec::new();let mut surface=serde_json::Map::new();
        let key=|numerator|json!({"numerator":numerator,"denominator":1});
        for lane in 0..2{
            let origin=10.*lane as f64;
            let span=if lane==0{1.}else{0.5};
            let a=[[0.5,0.5],[0.5,0.5+span],[1.5,0.5]].map(|[x,y]|[
                e("add",vec![c(origin+x),q(2)]),c(y),q(if aliased{0}else{lane})]);
            let z=[[origin,0.,0.],[origin+4.,0.,0.],[origin,4.,0.]].map(|p|p.map(c));
            let (first,second)=(format!("bearing-{lane}"),format!("base-{lane}"));
            surface.insert(first.clone(),json!({"domain":"surface"}));
            surface.insert(second.clone(),json!({"domain":"surface"}));
            for (id,p) in a.iter().chain(&z).enumerate(){
                vertices.push(json!({"id":lane*6+id,"position":p,
                    "source":{"component":if id<3{&first}else{&second}}}));
            }
            let first_face=json!({"component":first,"triangle":0});let second_face=json!({"component":second,"triangle":0});
            for (side,source) in [&first_face,&second_face].into_iter().enumerate(){
                let at=lane*6+side*3;
                triangles.push(json!({"id":lane*2+side,"source":source,"vertices":[at,at+1,at+2],"thickness":0.}));
            }
            let weights=[[1.,0.,0.],[0.75,0.125,0.125]];
            let anchor=|f:&[[Value;3];3],w:[f64;3],k:usize|e("add",(0..3).map(|i|
                e("mul",vec![c(w[i]),f[i][k].clone()])).collect());
            let displacement=(0..3).map(|k|e("sub",vec![anchor(&a,weights[0],k),anchor(&z,weights[1],k)])).collect::<Vec<_>>();
            let edge=|i:usize,k:usize|e("sub",vec![z[i][k].clone(),z[0][k].clone()]);
            let cross=(0..3).map(|k|{let (i,j)=((k+1)%3,(k+2)%3);
                e("sub",vec![e("mul",vec![edge(1,i),edge(2,j)]),e("mul",vec![edge(1,j),edge(2,i)])])
            }).collect::<Vec<_>>();
            let norm=e("sqrt",vec![e("add",cross.iter().map(|n|e("mul",vec![n.clone(),n.clone()])).collect())]);
            let normal=cross.into_iter().map(|n|e("div",vec![n,norm.clone()])).collect::<Vec<_>>();
            let basis=[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]];
            let dot=|x:&[Value]|e("add",(0..3).map(|k|e("mul",vec![x[k].clone(),displacement[k].clone()])).collect());
            let id=format!("patch-{lane}");
            constraints.push(json!({"id":id,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
                "expression":e("add",vec![dot(&normal),c(0.)]),
                "friction":{"coefficient":0.,"unit":"m","basis":"orthonormal-material-displacement","compliance":0.,
                    "residualScale":1.,"multiplierScale":1.,"frame":"original-bearing-contact","normalOffset":c(0.),
                    "normalVector":normal,"relativeDisplacement":displacement,"basisVectors":basis,
                    "expressions":[dot(&basis[0]),dot(&basis[1])],
                    "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":first_face,"second":second_face,
                        "anchors":{"first":{"component":first,"triangle":0,"barycentric":weights[0]},
                            "second":{"component":second,"triangle":0,"barycentric":weights[1]}}}}}));
            windows.push(json!({"constraint":id,"startClock":key(0),"endClock":key(1)}));
        }
        let (mut program,mut inputs)=data();
        program["schema"]=json!("asterion.mechanics/1");program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step");
        program["warmStart"]=json!(false);program["maximumIterations"]=json!(4);program["residualTolerance"]=json!(1e-8);
        program["maximumExpressionNodes"]=json!(4096);
        program["forceSolve"]=json!({"maximumForceIterationsPerStage":1});
        program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]=json!(true);
        program["frictionSolve"]=json!({"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":24,"multiplierTolerance":1e-9});
        program["collision"]=json!({"maximumVertices":12,"maximumTriangles":4,"maximumPairs":6,
            "maximumCoverageCells":16,"leafTriangles":2,"maximumIntervals":16,"maximumDepth":4,
            "minimumParameterWidth":0.001,"allowBoundSurfaceContact":true,"contactLawWindows":windows});
        inputs["inverseMass"]=json!({"diagonal":[1.,1.,1.]});
        inputs["clock"]=json!({"start":key(0),"end":key(1),"units":"s"});
        inputs["state"]=json!({"coordinates":[0.,0.,0.],"velocity":[0.,0.,0.03125]});
        inputs["forces"]=if aliased{json!([-5.,0.,0.])}else{json!([-2.,-3.,0.])};
        inputs["constraints"]=json!(constraints);
        inputs["collisionGeometry"]=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":vertices,"surfacePhysics":surface,"triangles":triangles});
        (program,inputs)
    }

    #[test]
    fn simultaneously_loaded_actual_footprints_preserve_mean_traction_and_indeterminate_allocation()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let covers=|value:&Value,target:f64|value[0].as_f64().zip(value[1].as_f64())
            .is_some_and(|(lo,hi)|lo<=target&&target<=hi);
        for aliased in [false,true]{
            let (mut program,inputs)=simultaneous_bearing_footprints(aliased);
            let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
            assert_eq!(direct["converged"],true);
            let force=&direct["continuousVerification"]["continuousManifoldForceBalance"];
            assert_eq!(force["solverMultipliersUsed"],false);
            for row in force["intervals"].as_array().unwrap(){
                let supports=row["actualFiniteLoadSupport"].as_array().unwrap();
                assert_eq!(supports.len(),2);
                for (i,(support,(area,load,mean))) in supports.iter().zip([(0.5,2.,4.),(0.25,3.,12.)]).enumerate(){
                    assert_eq!(support["constraint"],format!("patch-{i}"));
                    assert!(covers(&support["certifiedGeometricOverlapAreaSquareMetres"],area));
                    assert_eq!(support["pressureDistributionIdentified"],false);
                    assert_eq!(support["centerOfPressureIdentified"],false);
                    assert_eq!(support["actualLoadedAreaIdentified"],false);
                    let traction=&support["equivalentMeanNormalTractionPascals"];
                    if aliased{
                        assert!(support["normalLoadNewtons"].is_null());
                        assert_eq!(traction[0],0.);
                        assert!(covers(traction,5./area));
                    }else{
                        assert!(covers(&support["normalLoadNewtons"],load));
                        assert!(covers(traction,mean));
                        assert!(traction[0].as_f64().unwrap()>0.);
                    }
                }
                if aliased{
                    assert!(covers(&row["combinedFiniteNormalReaction"][0]["totalNormalLoadNewtons"],5.));
                }
            }
            program["operation"]=json!("constrained-step-stage");
            let staged=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
            assert_eq!(staged["state"],"completed");
            assert!(staged["frontier"].is_null());
            assert_eq!(staged["solution"]["converged"],true);
            assert_eq!(staged["solution"]["continuousVerification"],direct["continuousVerification"]);
        }
        Ok(())
    }

    #[test]
    fn actual_sliding_open_finite_patch_carries_normal_load_without_fixed_anchor_coincidence(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,inputs)=finite_patch_fixture(false,true,false,false,0);
        // Every original moving anchor is offset from its named support
        // anchor throughout the clock; the open overlap itself evolves.
        let from=[0.,0.125,0.];let to=[0.,0.25,0.];let velocity=[0.,0.125,0.];
        let result=super::super::super::continuous::verify(&program,&inputs,&from,&velocity,&to,&velocity,&mut b,&c).unwrap();
        assert_eq!(result["state"],"proved");
        let cells=result["continuousManifoldForceBalance"]["intervals"].as_array().unwrap();
        assert!(!cells.is_empty());
        for cell in cells{
            let seat=&cell["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],"exact-moving-open-patch-with-uniform-normal-covector");
            assert_eq!(seat["uniformNormalCovectorAxis"],2);
            assert_eq!(seat["pressureDistributionIdentified"],false);
            assert!(seat["normalLoadNewtons"][0].as_f64().unwrap()<=2.&&seat["normalLoadNewtons"][1].as_f64().unwrap()>=2.);
            assert!(seat["tangentLoadNewtons"].is_null());
        }
    }

    #[test]
    fn apparently_flat_slide_cannot_select_an_unproved_rocking_wrench_or_tangential_load(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let from=[0.,0.125,0.];let to=[0.,0.25,0.];let velocity=[0.,0.125,0.];
        for (frictional,rocking) in [(false,true),(true,false)]{
            let (program,mut inputs)=finite_patch_fixture(frictional,true,rocking,false,0);
            if frictional{inputs["forces"][1]=json!(1.5);} // balances an otherwise plausible kinetic friction demand
            let result=super::super::super::continuous::verify(&program,&inputs,&from,&velocity,&to,&velocity,&mut b,&c).unwrap();
            assert_ne!(result["state"],"proved");
            assert_ne!(result["continuousManifoldForceBalance"]["state"],"proved");
        }
    }

    #[test]
    fn exact_normalized_plane_gap_keeps_the_shared_denominator_and_affine_sign(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,inputs)=finite_patch_fixture(false,true,false,true,0);
        let source=&inputs["constraints"][0]["expression"];
        let rates=[0.,0.125,0.];
        let bound=|gap:&Value,height:f64,b:&mut Budget|{
            let first=[height,0.125,0.];let last=[height,0.25,0.];
            let path=Path{previous:&first,previous_velocity:&rates,current:&last,current_velocity:&rates,dt:1.,cubic:false};
            let u=Range::interval(0.125,0.875);
            normalized_plane_gap(gap,&path,0.,&program,b,&c).unwrap().map(|(curve,normal)|{
                let value=curve.range(u);if zero(value){value}else{value.div(normal)}
            })
        };
        assert!(zero(bound(source,0.,&mut b).unwrap()));
        assert!(bound(source,0.125,&mut b).unwrap().low>0.);
        assert!(bound(source,-0.125,&mut b).unwrap().high<0.);
        let mut distinct=source.clone();
        distinct["args"][0]["args"][0]["args"][0]["args"][1]=json!({"op":"sqrt","args":[1.]});
        assert!(bound(&distinct,0.,&mut b).is_none());
        let mut degenerate=source.clone();
        for row in degenerate["args"][0]["args"].as_array_mut().unwrap(){
            row["args"][0]["args"][1]=json!({"op":"sqrt","args":[0.]});
        }
        assert!(bound(&degenerate,0.,&mut b).is_none());
    }

    #[test]
    fn exact_slope_cancels_tangential_motion_but_keeps_actual_normal_virtual_work(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let from=[0.,0.125,0.];let to=[0.,0.25,0.];let velocity=[0.,0.125,0.];
        let run=|p:&Value,v:&Value,a:&[f64;3],z:&[f64;3],b:&mut Budget|
            super::super::super::continuous::verify(p,v,a,&velocity,z,&velocity,b,&c).unwrap();
        let (program,inputs)=finite_patch_fixture(false,true,false,true,0);
        let actual=run(&program,&inputs,&from,&to,&mut b);
        assert_eq!(actual["state"],"proved");
        let cells=actual["continuousManifoldForceBalance"]["intervals"].as_array().unwrap();
        for row in cells{
            let seat=&row["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],"exact-oblique-open-patch-with-uniform-normal-covector");
            let expected=2.*std::f64::consts::SQRT_2;let load=&seat["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=expected&&load[1].as_f64().unwrap()>=expected);
            assert!(seat["tangentLoadNewtons"].is_null());
        }
        assert_ne!(run(&program,&inputs,&[0.125,0.125,0.],&[0.125,0.25,0.],&mut b)["state"],"proved");
        let (program,rocking)=finite_patch_fixture(false,true,true,true,0);
        assert_ne!(run(&program,&rocking,&from,&to,&mut b)["state"],"proved");
    }

    #[test]
    fn actual_adjacent_finite_supports_report_a_determinate_total_without_inventing_a_split(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let expr=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let constant=|v:f64|json!({"op":"constant","value":v});
        let mut plate=[[-1.,0.25,0.],[0.,1.25,0.],[1.,0.25,0.]].map(|p|p.map(constant));
        for v in &mut plate{v[2]=json!({"op":"coordinate","index":0});}
        let floor=[[0.,0.,0.],[0.,2.,0.],[-2.,0.,0.],[2.,0.,0.]].map(|p|p.map(constant));
        let roster=[[0,1,2],[1,0,3]];
        let plate_scope=json!({"component":"loaded","triangle":0});
        let dot=|x:&[Value],y:&[Value]|expr("add",(0..3).map(|k|
            expr("mul",vec![x[k].clone(),y[k].clone()])).collect());
        let anchor=|face:&[[Value;3];3],w:[f64;3],k:usize|expr("add",(0..3).map(|i|
            expr("mul",vec![constant(w[i]),face[i][k].clone()])).collect());
        let constraints=roster.iter().enumerate().map(|(i,indices)|{
            let support=indices.map(|index|floor[index].clone());
            let second=json!({"component":"floor","triangle":i});
            let id=if i==0{"left-seat"}else{"right-seat"};
            let edge=|i:usize,k:usize|expr("sub",vec![support[i][k].clone(),support[0][k].clone()]);
            let n=(0..3).map(|k|{
                let (x,z)=((k+1)%3,(k+2)%3);
                expr("sub",vec![expr("mul",vec![edge(1,x),edge(2,z)]),expr("mul",vec![edge(1,z),edge(2,x)])])
            }).collect::<Vec<_>>();
            let norm=expr("sqrt",vec![dot(&n,&n)]);
            let normal=n.iter().map(|v|expr("div",vec![v.clone(),norm.clone()])).collect::<Vec<_>>();
            let wa=if i==0{[1.,0.,0.]}else{[0.,0.,1.]};
            let wz=[1.,0.,0.];
            let displacement=(0..3).map(|k|expr("sub",vec![anchor(&plate,wa,k),anchor(&support,wz,k)])).collect::<Vec<_>>();
            let tangent=[[1.,0.,0.],[0.,1.,0.]].map(|v|v.map(constant));
            json!({"id":id,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
                "expression":expr("add",vec![dot(&normal,&displacement),constant(0.)]),
                "friction":{"coefficient":0.,"normalOffset":constant(0.),"normalVector":normal,
                    "relativeDisplacement":displacement,"basisVectors":tangent,
                    "expressions":tangent.iter().map(|t|dot(t,&displacement)).collect::<Vec<_>>(),
                    "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face",
                        "first":plate_scope,"second":second,
                        "anchors":{"first":{"component":"loaded","triangle":0,"barycentric":wa},
                            "second":{"component":"floor","triangle":i,"barycentric":wz}}}}})
        }).collect::<Vec<_>>();
        let vertices=plate.iter().chain(&floor).enumerate().map(|(i,p)|json!({
            "id":i,"position":p,"source":{"component":if i<3{"loaded"}else{"floor"}}})).collect::<Vec<_>>();
        let (mut program,mut inputs)=finite_support_fixture(false);
        program["collision"]["maximumVertices"]=json!(7);
        program["collision"]["maximumTriangles"]=json!(3);
        program["collision"]["maximumPairs"]=json!(3);
        program["collision"]["maximumCoverageCells"]=json!(9);
        program["collision"]["contactLawWindows"]=json!([{"constraint":"left-seat","startParameter":0.,"endParameter":1.},
            {"constraint":"right-seat","startParameter":0.,"endParameter":1.}]);
        inputs["constraints"]=json!(constraints);
        inputs["collisionGeometry"]=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":vertices,"surfacePhysics":{"loaded":{"domain":"surface"},"floor":{"domain":"surface"}},
            "triangles":[{"id":"plate","source":plate_scope,"vertices":[0,1,2],"thickness":0.},
                         {"id":"left","source":{"component":"floor","triangle":0},"vertices":[3,4,5],"thickness":0.},
                         {"id":"right","source":{"component":"floor","triangle":1},"vertices":[4,3,6],"thickness":0.}]});
        let still=[0.];
        let run=|value:&Value,b:&mut Budget|super::super::super::continuous::verify(
            &program,value,&still,&still,&still,&still,b,&c).unwrap();
        let proved=run(&inputs,&mut b);
        assert_eq!(proved["state"],"proved");
        let witnessed=&proved["continuousManifoldForceBalance"]["intervals"][0];
        assert_eq!(witnessed["dualCoefficientsNewtons"],json!([null,null]));
        let combined=&witnessed["combinedFiniteNormalReaction"][0];
        assert_eq!(combined["constraints"],json!(["left-seat","right-seat"]));
        assert_eq!(combined["actualTriangles"],json!([[0,1],[0,2]]));
        assert_eq!(combined["individualAllocation"],"indeterminate");
        let load=&combined["totalNormalLoadNewtons"];
        assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
        assert!(witnessed["actualFiniteLoadSupport"].as_array().unwrap().iter().all(|seat|seat["normalLoadNewtons"].is_null()));
        inputs["forces"]=json!([2.]); // neither open support can pull the loaded plate
        assert_ne!(run(&inputs,&mut b)["state"],"proved");
    }

    #[test]
    fn actual_prescribed_rotation_recovers_time_varying_normal_demand_without_fixed_anchors(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<33);
        let prepare=|rotation|{
            let (mut program,inputs)=finite_patch_fixture(false,false,false,false,rotation);
            program["continuous"]["maximumIntervals"]=json!(512);
            program["continuous"]["maximumDepth"]=json!(10);
            program["continuous"]["minimumParameterWidth"]=json!(0.0005);
            program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.12);
            program["frictionSolve"]["basisTolerance"]=json!(0.04);
            (program,inputs)
        };
        let run=|p:&Value,v:&Value,q:&[f64;1],b:&mut Budget|
            super::super::super::continuous::verify(p,v,q,&[0.],q,&[0.],b,&c).unwrap();
        let (program,inputs)=prepare(1);
        let actual=run(&program,&inputs,&[0.],&mut b);
        assert_eq!(actual["state"],"proved");
        let cells=actual["continuousManifoldForceBalance"]["intervals"].as_array().unwrap();
        assert!(!cells.is_empty());
        for row in cells{
            let seat=&row["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],"exact-prescribed-rotating-open-patch-with-uniform-normal-covector");
            let low=2./libm::cos(0.25*row["parameter"][0].as_f64().unwrap());
            let high=2./libm::cos(0.25*row["parameter"][1].as_f64().unwrap());
            let load=&seat["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=low&&load[1].as_f64().unwrap()>=high);
        }
        assert_ne!(run(&program,&inputs,&[0.125],&mut b)["state"],"proved");
        let (program,unproved)=prepare(2);
        // Same posed plane at q=0, but its source orientation now depends
        // on a generalized coordinate and the pressure point can matter.
        assert_ne!(run(&program,&unproved,&[0.],&mut b)["state"],"proved");
    }

    #[test]
    fn proper_reversing_rotating_deforming_bearing_transfers_normal_work_across_real_open_area()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<33);
        let (mut program,mut inputs)=finite_patch_fixture(false,false,false,false,4);
        let key=|n|json!({"numerator":n,"denominator":1});
        program["schema"]=json!("asterion.mechanics/1");program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("constrained-step");program["warmStart"]=json!(false);
        program["residualTolerance"]=json!(1e-8);program["maximumIterations"]=json!(8);
        program["continuous"]["forceBalance"]["allowCoRotatingDeformingBearing"]=json!(true);
        program["collision"]["contactLawWindows"]=json!([{"constraint":"early-contact","startClock":key(0),"endClock":key(1)}]);
        program["collision"]["maximumIntervals"]=json!(128);program["collision"]["maximumDepth"]=json!(10);
        program["continuous"]["maximumIntervals"]=json!(128);program["continuous"]["maximumDepth"]=json!(10);
        inputs["clock"]=json!({"start":key(0),"end":key(1),"units":"s"});
        inputs["state"]=json!({"coordinates":[0.,0.125],"velocity":[0.,0.125]});
        inputs["inverseMass"]=json!({"diagonal":[1.,1.]});inputs["coordinateUnits"]=json!(["m","m"]);
        inputs["forceUnits"]=json!(["N","N"]);inputs["forces"]=json!([-2.,0.]);
        let mut law=inputs["constraints"][0].clone();
        law["friction"]["frame"]=json!({"schema":"asterion.native-co-rotating-deforming-bearing/1",
            "id":"actual-original-pair", "localNormalAxis":2,"localNormalSign":1,"worldRotationAxis":1,
            "parameterEvidence":["independent authorized rotating deforming bearing fixture"]});
        inputs["constraints"]=json!([law]);
        let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.,0.25]));
        let proof=&direct["continuousVerification"];
        let force=&proof["continuousManifoldForceBalance"];
        assert_eq!(force["solverMultipliersUsed"],false);
        let cells=force["intervals"].as_array().unwrap();
        assert!(!cells.is_empty());
        for cell in cells{
            let support=&cell["actualFiniteLoadSupport"][0];
            assert_eq!(support["kind"],"exact-co-rotating-deforming-finite-bearing-with-uniform-normal-work");
            let load=&support["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
            assert!(support["certifiedGeometricOverlapAreaSquareMetres"][0].as_f64().unwrap()>0.);
            assert_eq!(support["pressureDistributionIdentified"],false);
        }
        let observed=proof["geometry"]["pairs"][0]["intervals"].as_array().unwrap();
        assert!(observed.iter().any(|row|{
            let patch=&row["coplanarContactWitness"]["actualRotatingDeformingBearing"];
            let x=&patch["signedWorldNormalBounds"][0];let rate=&patch["prescribedRotationRateRadiansPerSecond"];
            x[1].as_f64().is_some_and(|v|v>=libm::sin(0.125))&&
                rate[0].as_f64().is_some_and(|v|v<=0.)&&rate[1].as_f64().is_some_and(|v|v>=0.)
        }));
        program["operation"]=json!("constrained-step-stage");
        program["forceSolve"]["maximumProjectionSweepsPerStage"]=json!(8);
        let stage=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],*proof);
        program["operation"]=json!("constrained-step");
        inputs["state"]["coordinates"][1]=json!(3.);
        let separate=super::super::super::execute(&program,&inputs,&mut b,&cancel);
        assert!(!separate.is_ok_and(|value|value["converged"]==true));
        program["continuous"]["forceBalance"]["allowCoRotatingDeformingBearing"]=json!(false);
        assert!(super::super::super::execute(&program,&inputs,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn actual_overlap_evolves_with_tangential_motion_in_the_prescribed_rotating_frame(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<33);
        let (mut program,mut inputs)=finite_patch_fixture(false,false,false,false,3);
        program["continuous"]["maximumIntervals"]=json!(512);
        program["continuous"]["maximumDepth"]=json!(10);
        program["continuous"]["minimumParameterWidth"]=json!(0.0005);
        program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.12);
        program["frictionSolve"]["basisTolerance"]=json!(0.04);
        inputs["inverseMass"]=json!({"diagonal":[1.,1.,1.]});
        inputs["coordinateUnits"]=json!(["m","m","m"]);inputs["forceUnits"]=json!(["N","N","N"]);
        inputs["forces"]=json!([-2.,0.,0.]);
        let run=|a:&[f64;3],z:&[f64;3],v:&[f64;3],b:&mut Budget|
            super::super::super::continuous::verify(&program,&inputs,a,v,z,v,b,&c).unwrap();
        // Preserve the smaller explicit admission rejection independently
        // of the valid complete fixture; only the full source AST grant
        // differs and no numerical or physical tolerance changes.
        let mut smaller=program.clone();
        smaller["maximumExpressionNodes"]=json!(4096);
        assert!(b.with_live_scope(|b|super::super::super::continuous::verify(&smaller,&inputs,
            &[0.,0.125,0.],&[0.,0.125,0.],&[0.,0.25,0.],&[0.,0.125,0.],b,&c)).is_err());
        b.with_live_scope(|b|->Result<()>{
        let actual=run(&[0.,0.125,0.],&[0.,0.25,0.],&[0.,0.125,0.],b);
        assert_eq!(actual["state"],"proved","{}",super::super::super::continuous::failure_location(&actual));
        let cells=actual["geometry"]["pairs"][0]["intervals"].as_array().unwrap();
        assert!(cells.iter().all(|cell|cell["exactFiniteLoadSupport"]["actualRotatingReferenceTangentialTranslationChecked"]==true));
        let loads=actual["continuousManifoldForceBalance"]["intervals"].as_array().unwrap();
        for row in loads{
            let seat=&row["actualFiniteLoadSupport"][0];let load=&seat["normalLoadNewtons"];
            assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
        }
        Ok(())
        }).unwrap();
        b.with_live_scope(|b|->Result<()>{assert_ne!(run(&[0.125,0.125,0.],&[0.125,0.25,0.],&[0.,0.125,0.],b)["state"],"proved");Ok(())}).unwrap();
        // Facing and local height alone cannot support a translated patch
        // after its current finite projected overlap disappears.
        b.with_live_scope(|b|->Result<()>{assert_ne!(run(&[0.,4.,0.],&[0.,4.125,0.],&[0.,0.125,0.],b)["state"],"proved");Ok(())}).unwrap();
    }

    #[test]
    fn actual_rotating_finite_support_projects_world_slip_and_resolves_coupled_friction_wrench(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<34);
        let (mut program,mut inputs)=finite_patch_fixture(false,false,false,false,3);
        program["continuous"]["maximumIntervals"]=json!(512);
        program["continuous"]["maximumDepth"]=json!(10);
        program["continuous"]["minimumParameterWidth"]=json!(0.0005);
        program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.12);
        program["frictionSolve"]["basisTolerance"]=json!(0.04);
        program["frictionSolve"]["allowPrescribedIncrementalTransport"]=json!(true);
        inputs["inverseMass"]=json!({"diagonal":[1.,1.,1.]});
        inputs["coordinateUnits"]=json!(["m","m","m"]);inputs["forceUnits"]=json!(["N","N","N"]);
        inputs["forces"]=json!([-2.,1.5,0.]);
        for row in inputs["constraints"].as_array_mut().unwrap(){
            let id=row["id"].clone();
            row["friction"]["frame"]=json!({"schema":"asterion.native-prescribed-incremental-friction-frame/1",
                "transport":"project-actual-world-anchor-increment-into-prescribed-tangent","id":id});
            row["friction"]["coefficient"]=json!(0.75);
        }
        let q0=[0.,0.125,0.];let v=[0.,0.125,0.];let q1=[0.,0.25,0.];
        b.with_live_scope(|b|->Result<()>{
        let certificate=super::super::super::continuous::verify(&program,&inputs,&q0,&v,&q1,&v,b,&c).unwrap();
        assert_eq!(certificate["state"],"proved","{}",super::super::super::continuous::failure_location(&certificate));
        let witnessed=&certificate["continuousManifoldForceBalance"];
        let rows=witnessed["intervals"].as_array().unwrap();
        assert!(!rows.is_empty());
        let work=&witnessed["relativeTangentialFrictionWorkJoules"];
        assert!(work[0].as_f64().unwrap()<= -0.1875&&work[1].as_f64().unwrap()>= -0.1875);
        assert!(work[1].as_f64().unwrap()<0.);
        for row in rows{
            let seat=&row["actualFiniteLoadSupport"][0];
            let normal=&seat["normalLoadNewtons"];let tangent=&seat["tangentLoadNewtons"][0];
            assert!(normal[0].as_f64().unwrap()<=2.&&normal[1].as_f64().unwrap()>=2.);
            assert!(tangent[0].as_f64().unwrap()<= -1.5&&tangent[1].as_f64().unwrap()>= -1.5);
        }
        Ok(())
        }).unwrap();
        inputs["forces"]=json!([-2.,-1.5,0.]);
        b.with_live_scope(|b|->Result<()>{
            let wrong=super::super::super::continuous::verify(&program,&inputs,&q0,&v,&q1,&v,b,&c).unwrap();
            assert_ne!(wrong["state"],"proved");
            Ok(())
        }).unwrap();
    }

    #[test]
    fn rotating_tangent_does_not_invent_slip_for_a_stationary_world_anchor(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let time=json!({"op":"time"});
        let sine=e("sin",vec![time.clone()]);let cosine=e("cos",vec![time]);
        let t1=[cosine.clone(),sine.clone(),json!(0)];
        let t2=[e("neg",vec![sine]),cosine,json!(0)];
        let normal=[json!(0),json!(0),json!(1)];
        let anchor=[json!({"op":"coordinate","index":0}),json!(0),json!(0)];
        let chart=|t:&[Value;3]|e("add",(0..3).map(|i|e("mul",vec![t[i].clone(),anchor[i].clone()])).collect());
        let points=[chart(&t1),chart(&t2)];
        let frame=super::super::super::friction::MovingMaterialFrame{
            basis:[&t1,&t2,&normal],displacement:[&points[0],&points[1]],coefficient:0.75,
            basis_tolerance:1e-8,configuration_dependent:false,world_anchor_increment:Some(&anchor),cartesian_face:None,deforming_edges:None,
        };
        let mut model=MovingTangent{frame,support:[vec![0],vec![]]};
        let state=State{coordinate:&|_|Ok(exact(2.)),velocity:&|_|Ok(exact(0.)),time:Some(exact(0.))};
        let policy=json!({"maximumExpressionNodes":128,"maximumExpressionDepth":32});
        let Some(MovingReaction::Stick(columns))=moving_coulomb_chart(&model,&state,1,None,&policy,&mut b,&c).unwrap() else{
            panic!("a rotating basis is not a moving world anchor");
        };
        assert_eq!(columns[0][0].low,1.);
        assert!(zero(columns[1][0]));
        model.frame.world_anchor_increment=None;model.support[1]=vec![0];
        let Some(MovingReaction::Slip{per_newton,..})=moving_coulomb_chart(&model,&state,1,None,&policy,&mut b,&c).unwrap() else{
            panic!("the distinct signed chart law differentiates its scalar");
        };
        assert!(per_newton[1].low>0.);
    }

    #[test]
    fn finite_windows_cannot_supply_force_under_separation_or_an_unsigned_clock_gap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (mut program,inputs)=finite_support_fixture(false);
        let run=|p:&Value,q:&[f64;1],b:&mut Budget|super::super::super::continuous::verify(
            p,&inputs,q,&[0.],q,&[0.],b,&c).unwrap();
        let separated=run(&program,&[1.],&mut b);
        assert_eq!(separated["geometry"]["state"],"proved");
        assert_ne!(separated["continuousManifoldForceBalance"]["state"],"proved");
        program["collision"]["contactLawWindows"][0]["endParameter"]=json!(0.25);
        assert_ne!(run(&program,&[0.],&mut b)["state"],"proved");
    }

    #[test]
    fn exact_moving_oblique_manifold_solves_coupled_native_reactions_without_multipliers(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);let (program,inputs)=data();
        let initial=[0.,0.,0.];let final_=[1.,-1.,1.];let v=[1.,-1.,1.];
        let certificate=super::super::super::continuous::verify(&program,&inputs,&initial,&v,&final_,&v,&mut b,&c).unwrap();
        assert_eq!(certificate["state"],"proved");
        let witnessed=&certificate["continuousManifoldForceBalance"];
        assert_eq!(witnessed["certifiedExactActiveRows"],json!([0,1]));
        assert_eq!(witnessed["intervals"][0]["gapMetres"],json!([[0.,0.],[0.,0.]]));
        assert_eq!(witnessed["geometryAuthority"],false);
        for (i,wanted) in [2.,3.].into_iter().enumerate(){
            let bounds=witnessed["intervals"][0]["dualCoefficientsNewtons"][i].as_array().unwrap();
            let [lo,hi]=[bounds[0].as_f64().unwrap(),bounds[1].as_f64().unwrap()];
            assert!(lo<=wanted&&hi>=wanted&&hi-lo<1e-8);
        }
    }
    #[test]
    fn retained_articulated_contact_reopens_force_and_torque_without_mixing_units()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let (mut program,mut input)=data();
        let q=|i|json!({"op":"coordinate","index":i});
        // A rack whose independently supplied pitch is 0.5 m/rad remains
        // seated while linear and angular channels both move. A positive
        // normal contact reaction supplies both generalized demands.
        input["constraints"]=json!([{"id":"seated-rack","kind":"nonnegative","unit":"m","compliance":0.,
            "residualScale":1.,"expression":{"op":"add","args":[q(0),{"op":"mul","args":[0.5,q(1)]}]}}]);
        input["coordinateUnits"]=json!(["m","rad","m"]);
        input["forceUnits"]=json!(["N","N*m","N"]);
        input["forces"]=json!([-4.,-2.,0.]);
        input["inverseMass"]=json!({"matrix":[[1.,0.125,0.],[0.125,2.,0.],[0.,0.,1.]]});
        program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.25);
        program["continuous"]["forceBalance"]["generalizedWorkNormalization"]=json!({
            "schema":"asterion.native-generalized-manifold-work-basis/1","metresPerCoordinateUnit":[1.,8.,1.],
            "absoluteToleranceNewtonMetres":1e-8});
        let run=|p:&Value,v:&Value,b:&mut Budget|super::super::super::continuous::verify(p,v,
            &[0.,0.,0.],&[-0.0625,0.125,0.5],&[-0.0625,0.125,0.5],&[-0.0625,0.125,0.5],b,&cancel);
        let certified=run(&program,&input,&mut b)?;
        let proof=&certified["continuousManifoldForceBalance"];
        assert_eq!(certified["state"],"proved");
        assert_eq!(proof["wholeBalanceChecksOriginalTorqueResidual"],true);
        let interval=&proof["intervals"][0];
        let load=&interval["dualCoefficientsNewtons"][0];
        assert!(real(&load[0])?<=4.&&real(&load[1])?>=4.);
        assert_eq!(interval["actualGeneralizedResidualByCoordinate"][1]["unit"],"N*m");
        assert!(interval["forceResidualNewtons"].is_null());
        let mut wrong=input.clone();wrong["forces"][1]=json!(-2.125);
        assert_ne!(run(&program,&wrong,&mut b)?["state"],"proved");
        wrong["forceUnits"][1]=json!("N");
        assert!(run(&program,&wrong,&mut b).is_err());
        let mut no_grant=program;
        no_grant["continuous"]["forceBalance"].as_object_mut().unwrap().remove("generalizedWorkNormalization");
        assert_ne!(run(&no_grant,&input,&mut b)?["state"],"proved");
        Ok(())
    }

    #[test]
    fn continuous_native_reactions_rederive_configuration_inertia_and_potential_gradient(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);let (program,mut inputs)=data();
        let q=json!({"op":"coordinate","index":0});
        inputs["inverseMass"]=Value::Null;
        inputs["massMatrix"]=json!({"entries":[[{"op":"add","args":[2.,q]},0.,0.],[0.,1.,0.],[0.,0.,1.]]});
        inputs["potentialExpression"]=json!({"op":"mul","args":[2.,q]});
        inputs["forces"]=json!([0.5,-5.,-3.]);
        let initial=[0.,0.,0.];let final_=[1.,-1.,1.];let speed=[1.,-1.,1.];
        let run=|received:&Value,b:&mut Budget|super::super::super::continuous::verify(&program,received,&initial,&speed,&final_,&speed,b,&c).unwrap();
        let valid=run(&inputs,&mut b);
        assert_eq!(valid["state"],"proved");
        let proof=&valid["continuousManifoldForceBalance"];
        assert_eq!(proof["independentPotentialGradientBound"],true);
        assert_eq!(proof["coordinateTimeKineticMetricIndependentlyBound"],true);
        let got=proof["intervals"][0]["dualCoefficientsNewtons"][0].as_array().unwrap();
        assert!(got[0].as_f64().unwrap()<=2.&&got[1].as_f64().unwrap()>=2.);
        let mut wrong=inputs.clone();wrong["forces"][0]=json!(1.);
        assert_ne!(run(&wrong,&mut b)["state"],"proved");
        let mut bad=inputs.clone();bad["massMatrix"]["entries"][0][0]=json!(-1.);
        assert_ne!(run(&bad,&mut b)["state"],"proved");
        inputs["potentialExpression"]=json!({"op":"velocity","index":0});
        assert_ne!(run(&inputs,&mut b)["state"],"proved");
    }

    #[test]
    fn observes_nonlinear_compression_from_actual_gap_and_gradient_without_solver_multipliers(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);let (program,mut inputs)=data();
        let x=json!({"op":"coordinate","index":0});
        inputs["constraints"]=json!([
            {"id":"nonlinear-compression","kind":"nonnegative","unit":"m","compliance":0.25,"residualScale":1.,
             "expression":{"op":"sub","args":[{"op":"mul","args":[x,x]},1.]}},
            {"id":"rigid-supported","kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
             "expression":{"op":"coordinate","index":1}}
        ]);
        inputs["forces"]=json!([-3.,-2.,0.]);
        inputs["state"]["multipliers"]=json!([999.,888.]);
        let at=[0.5,0.,0.];let still=[0.;3];
        let observe=|inputs:&Value,b:&mut Budget|super::super::super::continuous::verify(&program,inputs,&at,&still,&at,&still,b,&c);
        let receipt=observe(&inputs,&mut b).unwrap();
        let proof=&receipt["continuousManifoldForceBalance"];
        assert_eq!(receipt["state"],"proved");
        assert_eq!(proof["compliantLoadProved"],true);
        assert_eq!(proof["solverMultipliersUsed"],false);
        assert_eq!(proof["geometryAuthority"],false);
        assert_eq!(proof["certifiedExactActiveRows"],json!([1]));
        let measured=proof["intervals"][0]["dualCoefficientsNewtons"][0].as_array().unwrap();
        assert!(measured[0].as_f64().unwrap()<=3.&&measured[1].as_f64().unwrap()>=3.);
        inputs["forces"][0]=json!(-2.);
        assert_ne!(observe(&inputs,&mut b).unwrap()["state"],"proved");
        inputs["constraints"][0]["expression"]=json!({"op":"velocity","index":0});
        assert_ne!(observe(&inputs,&mut b).unwrap()["state"],"proved");
    }

    #[test]
    fn genuine_compliant_dashpot_load_needs_actual_closing_gap_rate(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<27);let (mut program,mut inputs)=data();
        program["continuous"]["forceBalance"]["allowCompliantDashpot"]=json!(true);
        program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.02);
        program["continuous"]["maximumIntervals"]=json!(1024);
        program["continuous"]["maximumDepth"]=json!(12);
        program["continuous"]["minimumParameterWidth"]=json!(0.0001);
        inputs["constraints"]=json!([{"id":"absorbing-contact","kind":"nonnegative","unit":"m","compliance":1.,
            "residualScale":1.,"normalDampingNewtonSecondsPerMetre":2.,"expression":{"op":"coordinate","index":0}}]);
        inputs["forces"]=json!([-3.,0.,0.]);
        inputs["forceExpressions"]=json!([{"op":"neg","args":[{"op":"time"}]},0.,0.]);
        let from=[-1.,0.,0.];let to=[-2.,0.,0.];let velocity=[-1.,0.,0.];
        let nominal=super::super::super::metric::forces(&inputs,super::super::super::expression::State{
            coordinates:&from,velocity:&velocity,time:Some(0.)},&program,&mut b,&c).unwrap();
        assert_eq!(nominal,vec![-1.,0.,0.]); // -3 external, +2 viscous, elastic via contact
        let path=Path{previous:&from,previous_velocity:&velocity,current:&to,current_velocity:&velocity,dt:1.,cubic:false};
        let observe_load=|inputs:&Value,b:&mut Budget|observe(&program,inputs,&path,0.,&program["continuous"]["forceBalance"],b,&c);
        let actual=observe_load(&inputs,&mut b).unwrap().unwrap();
        assert_eq!(actual["state"],"proved");
        let energy=actual["relativeDashpotDissipationJoules"].as_array().unwrap();
        assert!(energy[0].as_f64().unwrap()<=2.&&energy[1].as_f64().unwrap()>=2.);
        inputs["forces"][0]=json!(-1.);
        assert_ne!(observe_load(&inputs,&mut b).unwrap().unwrap()["state"],"proved");
    }

    #[test]
    fn prescribed_compliance_reopens_the_time_law_and_does_not_freeze_it_at_a_source_endpoint(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<27);let (mut program,mut inputs)=data();
        program["continuous"]["forceBalance"]["allowPrescribedComplianceTime"]=json!(true);
        program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.02);
        program["continuous"]["maximumIntervals"]=json!(1024);
        program["continuous"]["maximumDepth"]=json!(12);
        program["continuous"]["minimumParameterWidth"]=json!(0.0001);
        let law=json!({"op":"add","args":[1.,{"op":"time"}]});
        inputs["constraints"]=json!([{"id":"controlled-stiffness","kind":"nonnegative","unit":"m","compliance":1.,
            "residualScale":1.,"expression":{"op":"coordinate","index":0},"prescribedCompliance":{
                "schema":"asterion.native-prescribed-compliance/1","minimumMetresPerNewton":0.9,"maximumMetresPerNewton":2.1,
                "expression":law}}]);
        inputs["forces"]=json!([0.,0.,0.]);
        inputs["forceExpressions"]=json!([{"op":"div","args":[-1.,law]},0.,0.]);
        let still=[0.,0.,0.];let position=[-1.,0.,0.];
        let path=Path{previous:&position,previous_velocity:&still,current:&position,current_velocity:&still,dt:1.,cubic:false};
        let profile=super::super::super::metric::declared_prescribed_compliance(&inputs["constraints"][0],&program,&mut b,&c).unwrap().unwrap();
        assert_eq!(profile.at(Some(0.),&program,&mut b,&c).unwrap(),1.);
        assert_eq!(profile.at(Some(1.),&program,&mut b,&c).unwrap(),2.);
        let witness=|inputs:&Value,b:&mut Budget|observe(&program,inputs,&path,0.,&program["continuous"]["forceBalance"],b,&c);
        let verified=witness(&inputs,&mut b).unwrap().unwrap();
        assert_eq!(verified["state"],"proved");
        let work=verified["stiffnessActuatorWorkJoules"].as_array().unwrap();
        assert!(work[0].as_f64().unwrap()<=-0.25&&work[1].as_f64().unwrap()>=-0.25);
        inputs["constraints"][0]["prescribedCompliance"]["expression"]=json!(1.);
        assert_ne!(witness(&inputs,&mut b).unwrap().unwrap()["state"],"proved");
        inputs["constraints"][0]["prescribedCompliance"]["expression"]=json!({"op":"coordinate","index":0});
        assert!(witness(&inputs,&mut b).is_err());
    }

    #[test]
    fn unilateral_compliance_detaches_without_pulling_and_bilateral_keeps_the_rest_load(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);let (program,mut inputs)=data();
        inputs["constraints"]=json!([{"id":"signed-rest-gap","kind":"nonnegative","unit":"m","compliance":0.25,"residualScale":1.,
            "expression":{"op":"coordinate","index":0}}]);
        inputs["forces"]=json!([0.,0.,0.]);
        let at=[0.5,0.,0.];let v=[0.;3];
        let run=|inputs:&Value,b:&mut Budget|super::super::super::continuous::verify(&program,inputs,&at,&v,&at,&v,b,&c).unwrap();
        let detached=run(&inputs,&mut b);
        assert_eq!(detached["state"],"proved");
        assert_eq!(detached["continuousManifoldForceBalance"]["intervals"][0]["dualCoefficientsNewtons"],json!([[0.,0.]]));
        inputs["constraints"][0]["kind"]=json!("equal");
        assert_ne!(run(&inputs,&mut b)["state"],"proved");
        inputs["forces"][0]=json!(2.);
        assert_eq!(run(&inputs,&mut b)["state"],"proved");
    }

    #[test]
    fn actual_translating_oblique_support_uses_the_retained_clock_not_a_static_gap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);let (program,mut inputs)=data();
        let static_gap=inputs["constraints"][0]["expression"].clone();
        inputs["constraints"][0]["expression"]=json!({"op":"sub","args":[static_gap,{"op":"time"}]});
        let initial=[0.,0.,0.];let final_=[2.,-1.,1.];let v=[2.,-1.,1.];
        let certificate=super::super::super::continuous::verify(&program,&inputs,&initial,&v,&final_,&v,&mut b,&c).unwrap();
        assert_eq!(certificate["state"],"proved");
        let witnessed=&certificate["continuousManifoldForceBalance"];
        assert_eq!(witnessed["prescribedTranslatingPlaneRows"],json!(["oblique-a"]));
        assert_eq!(witnessed["intervals"][0]["gapMetres"],json!([[0.,0.],[0.,0.]]));
        inputs["time"]=json!(1.);
        let shifted=super::super::super::continuous::verify(&program,&inputs,&initial,&v,&final_,&v,&mut b,&c).unwrap();
        assert_eq!(shifted["state"],"violating");
    }

    #[test]
    fn rigid_nonlinear_normal_uses_the_actual_directed_constraint_jacobian(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);let (program,mut inputs)=data();
        let x=json!({"op":"coordinate","index":0});let y=json!({"op":"coordinate","index":1});
        inputs["constraints"]=json!([{"id":"nonlinear-signed-support","kind":"nonnegative","unit":"m","compliance":0.,
            "residualScale":1.,"expression":{"op":"mul","args":[x,{"op":"add","args":[1.,{"op":"mul","args":[y,y]}]}]}}]);
        inputs["forces"]=json!([-2.5,0.,0.]);
        let at=[0.,0.5,0.];let still=[0.;3];
        let run=|received:&Value,b:&mut Budget|super::super::super::continuous::verify(&program,received,&at,&still,&at,&still,b,&c).unwrap();
        let proof=run(&inputs,&mut b);
        assert_eq!(proof["state"],"proved");
        let witnessed=&proof["continuousManifoldForceBalance"];
        assert_eq!(witnessed["independentNonlinearRigidSources"],json!(["nonlinear-signed-support"]));
        let load=witnessed["intervals"][0]["dualCoefficientsNewtons"][0].as_array().unwrap();
        assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
        inputs["forces"][0]=json!(2.5);
        assert_ne!(run(&inputs,&mut b)["state"],"proved");
    }

    #[test]
    fn actual_time_prescribed_moving_material_frame_observes_compliant_sliding_traction(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);let (mut program,mut inputs)=data();
        program["frictionSolve"]=json!({"basisTolerance":1e-7});
        program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.0001);
        let co=json!({"op":"cos","args":[{"op":"time"}]});
        let si=json!({"op":"sin","args":[{"op":"time"}]});
        let basis=[[json!(0.),co.clone(),si.clone()],[json!(0.),json!({"op":"neg","args":[si]}),co]];
        let normal=[json!(1.),json!(0.),json!(0.)];
        let displacement=[0,1,2].map(|i|json!({"op":"coordinate","index":i}));
        let dot=|basis:&[Value;3]|json!({"op":"add","args":(0..3).map(|i|
            json!({"op":"mul","args":[basis[i],displacement[i]]})).collect::<Vec<_>>()});
        let offset=json!({"op":"constant","value":0.});
        inputs["constraints"]=json!([{"id":"time-prescribed-compliant-sliding","kind":"nonnegative","unit":"m","compliance":0.125,
            "residualScale":1.,"expression":{"op":"add","args":[dot(&normal),offset]},
            "friction":{"basis":"orthonormal-material-displacement","unit":"m","frame":"signed-time-prescribed-tangent",
                "basisVectors":basis,"normalVector":normal,"relativeDisplacement":displacement,"normalOffset":offset,
                "expressions":[dot(&basis[0]),dot(&basis[1])],"coefficient":0.5,"compliance":0.,
                "residualScale":1.,"multiplierScale":1.}}]);
        inputs["forces"]=json!([-2.,1.,0.]);inputs["dt"]=json!(1e-5);
        let start=[-0.25,0.,0.];let end=[-0.25,1e-5,0.];let velocity=[0.,1.,0.];
        let run=|inputs:&Value,b:&mut Budget|super::super::super::continuous::verify(&program,inputs,&start,&velocity,&end,&velocity,b,&c).unwrap();
        let proved=run(&inputs,&mut b);
        assert_eq!(proved["state"],"proved");
        let fact=&proved["continuousManifoldForceBalance"];
        assert_eq!(fact["timePrescribedCoulombProved"],true);
        assert_eq!(fact["geometryAuthority"],false);
        assert_eq!(fact["intervals"][0]["frictionState"],json!(["slide-in-prescribed-moving-material-frame"]));
        let mut rigid=inputs.clone();
        rigid["constraints"][0]["compliance"]=json!(0.);rigid["dt"]=json!(1e-7);
        let start_rigid=[0.;3];let end_rigid=[0.,1e-7,0.];
        let run_rigid=|inputs:&Value,b:&mut Budget|super::super::super::continuous::verify(&program,inputs,
            &start_rigid,&velocity,&end_rigid,&velocity,b,&c).unwrap();
        let coupled=run_rigid(&rigid,&mut b);
        assert_eq!(coupled["state"],"proved");
        let moving_wrench=&coupled["continuousManifoldForceBalance"]["intervals"][0];
        let tangent=moving_wrench["tangentCoefficientsNewtons"][0][0].as_array().unwrap();
        assert!(tangent[0].as_f64().unwrap()<=-1.&&tangent[1].as_f64().unwrap()>=-1.);
        rigid["forces"][1]=json!(0.);
        assert_ne!(run_rigid(&rigid,&mut b)["state"],"proved");
        inputs["forces"][1]=json!(-1.);
        assert_ne!(run(&inputs,&mut b)["state"],"proved");

        fn use_chart_coordinate(e:&mut Value){
            if e["op"]=="time"{*e=json!({"op":"coordinate","index":1});return;}
            if let Some(rows)=e.as_array_mut(){for v in rows{use_chart_coordinate(v);}}
            else if let Some(map)=e.as_object_mut(){for v in map.values_mut(){use_chart_coordinate(v);}}
        }
        inputs["forces"][1]=json!(1.);
        use_chart_coordinate(&mut inputs["constraints"][0]["friction"]);
        assert_ne!(run(&inputs,&mut b)["state"],"proved");
        inputs["constraints"][0]["friction"]["frame"]=json!({
            "schema":"asterion.native-material-virtual-work-frame/1","id":"signed-config-dependent-chart",
            "transport":"differentiate-signed-material-coordinates"});
        let chart=run(&inputs,&mut b);
        assert_eq!(chart["state"],"proved");
        let chart=&chart["continuousManifoldForceBalance"];
        assert_eq!(chart["holonomicMaterialCoulombProved"],true);
        assert_eq!(chart["timePrescribedCoulombProved"],false);
        assert_eq!(chart["intervals"][0]["frictionState"],json!(["slide-in-signed-holonomic-material-chart"]));
        inputs["forces"][1]=json!(0.5);
        let still=[0.;3];
        let parked=|inputs:&Value,b:&mut Budget|super::super::super::continuous::verify(&program,inputs,&start,&still,&start,&still,b,&c).unwrap();
        let static_proof=parked(&inputs,&mut b);
        assert_eq!(static_proof["state"],"proved");
        let witnessed=&static_proof["continuousManifoldForceBalance"]["intervals"][0];
        assert_eq!(witnessed["frictionState"],json!(["stick-in-moving-material-frame"]));
        let tangential=witnessed["tangentCoefficientsNewtons"][0][0].as_array().unwrap();
        assert!(tangential[0].as_f64().unwrap()<= -0.5&&tangential[1].as_f64().unwrap()>= -0.5);
        inputs["forces"][1]=json!(1.5);
        assert_ne!(parked(&inputs,&mut b)["state"],"proved");
    }

    #[test]
    fn independently_recovered_oblique_contact_sticks_or_slides_against_actual_velocity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);let (mut program,mut inputs)=data();
        program["frictionSolve"]=json!({"basisTolerance":1e-10});
        let constant=|v:f64|json!({"op":"constant","value":v});
        let displacement=[0,1,2].map(|i|json!({"op":"coordinate","index":i}));
        let tangent=[[-0.8,0.6,0.],[0.,0.,1.]].map(|row|row.map(constant));
        let normal=[0.6,0.8,0.].map(constant);
        let dot=|basis:&[Value;3]|json!({"op":"add","args":(0..3).map(|i|
            json!({"op":"mul","args":[basis[i],displacement[i]]})).collect::<Vec<_>>()});
        let offset=constant(0.);
        let friction=json!({"basis":"orthonormal-material-displacement","unit":"m","frame":"signed-fixed-oblique",
            "basisVectors":tangent,"normalVector":normal,"relativeDisplacement":displacement,"normalOffset":offset,
            "expressions":[dot(&tangent[0]),dot(&tangent[1])],"coefficient":0.5,"compliance":0.,
            "residualScale":1.,"multiplierScale":1.});
        inputs["constraints"]=json!([{"id":"signed-oblique-stick-or-slide","kind":"nonnegative","unit":"m","compliance":0.,
            "residualScale":1.,"expression":{"op":"add","args":[dot(&normal),offset]},"friction":friction}]);
        let origin=[0.,0.,0.];let still=[0.;3];
        inputs["forces"]=json!([-4.4,-9.2,-1.]);
        let stick=super::super::super::continuous::verify(&program,&inputs,&origin,&still,&origin,&still,&mut b,&c).unwrap();
        assert_eq!(stick["continuousManifoldForceBalance"]["state"],"proved");
        assert_eq!(stick["continuousManifoldForceBalance"]["intervals"][0]["frictionState"],json!(["stick"]));
        inputs["forces"]=json!([-6.,-8.,5.]);
        let travel=[0.,0.,1.];
        let slide=super::super::super::continuous::verify(&program,&inputs,&origin,&travel,&travel,&travel,&mut b,&c).unwrap();
        assert_eq!(slide["continuousManifoldForceBalance"]["state"],"proved");
        assert_eq!(slide["continuousManifoldForceBalance"]["intervals"][0]["frictionState"],json!(["slide-opposes-actual-slip"]));
        inputs["forces"][2]=json!(-5.);
        let reverse=super::super::super::continuous::verify(&program,&inputs,&origin,&travel,&travel,&travel,&mut b,&c).unwrap();
        assert_ne!(reverse["continuousManifoldForceBalance"]["state"],"proved");

        // A certified compressed normal retains its deterministic load,
        // while the actual tangential slip independently defines traction.
        inputs["constraints"][0]["compliance"]=json!(0.1);
        inputs["forces"]=json!([-6.,-8.,5.]);
        let start=[-0.6,-0.8,0.];let end=[-0.6,-0.8,1.];
        let compliant=super::super::super::continuous::verify(&program,&inputs,&start,&travel,&end,&travel,&mut b,&c).unwrap();
        let forces=&compliant["continuousManifoldForceBalance"];
        assert_eq!(forces["compliantLoadProved"],true);
        assert_eq!(forces["frictionFrames"].as_array().unwrap().len(),1);
        assert_eq!(forces["intervals"][0]["frictionState"],json!(["slide-opposes-actual-slip"]));
        assert_eq!(forces["geometryAuthority"],false);

        // The same finite traction is a legal static-cone boundary
        // reaction at zero speed and a kinetic reaction immediately
        // after a genuine retained nonreversing Hermite departure.
        inputs["trajectory"]["interpolation"]=json!("cubic-hermite");
        inputs["forces"][2]=json!(9.);
        let from=[0.;3];let to=[0.,0.,2.];
        let departing=super::super::super::continuous::verify(&program,&inputs,&start,&from,&end,&to,&mut b,&c).unwrap();
        let proved=&departing["continuousManifoldForceBalance"];
        assert_eq!(proved["state"],"proved");
        assert_eq!(proved["intervals"][0]["frictionState"],json!(["slide-or-boundary-stick-without-reversal"]));
        assert!(nonreversing_direction([Range::interval(-0.2,0.2),exact(0.)]).is_none());
    }

    #[test]
    fn constrained_planar_stick_does_not_invert_the_excluded_out_of_plane_virtual_work_axis(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);let (mut p,mut inputs)=data();
        p["frictionSolve"]=json!({"basisTolerance":1e-10});
        let x=json!({"op":"coordinate","index":0});let y=json!({"op":"coordinate","index":1});
        let displacement=[x,y,json!(0.)];
        let normal=[json!(1.),json!(0.),json!(0.)];
        let basis=[[json!(0.),json!(1.),json!(0.)],[json!(0.),json!(0.),json!(1.)]];
        let dot=|direction:&[Value;3]|json!({"op":"add","args":(0..3).map(|i|
            json!({"op":"mul","args":[direction[i],displacement[i]]})).collect::<Vec<_>>()});
        inputs["inverseMass"]=json!({"diagonal":[1.,1.]});
        inputs["coordinateUnits"]=json!(["m","m"]);inputs["forceUnits"]=json!(["N","N"]);
        inputs["forces"]=json!([-2.,1.]);
        inputs["constraints"]=json!([{"id":"signed-planar-stick","kind":"nonnegative","unit":"m","compliance":0.,
            "residualScale":1.,"expression":{"op":"add","args":[dot(&normal),0.]},
            "friction":{"basis":"orthonormal-material-displacement","unit":"m","frame":"orthogonal-planar-role",
                "basisVectors":basis,"normalVector":normal,"relativeDisplacement":displacement,"normalOffset":0.,
                "expressions":[dot(&basis[0]),dot(&basis[1])],"coefficient":0.75,"compliance":0.,
                "residualScale":1.,"multiplierScale":1.}}]);
        let at=[0.;2];
        let observe=|inputs:&Value,b:&mut Budget|super::super::super::continuous::verify(&p,inputs,&at,&at,&at,&at,b,&c).unwrap();
        let proved=observe(&inputs,&mut b);
        assert_eq!(proved["state"],"proved");
        let chart=&proved["continuousManifoldForceBalance"]["intervals"][0];
        let tangent=&chart["tangentCoefficientsNewtons"][0];
        assert_eq!(tangent[1],json!([0.,0.]));
        assert!(tangent[0][0].as_f64().unwrap()<= -1.&&tangent[0][1].as_f64().unwrap()>= -1.);
        inputs["forces"][1]=json!(2.);
        assert_ne!(observe(&inputs,&mut b)["state"],"proved");
    }

    #[test]
    fn outward_force_or_an_actual_geometric_gap_does_not_inherit_active_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);let (program,mut inputs)=data();
        let initial=[0.,0.,0.];let final_=[1.,-1.,1.];let v=[1.,-1.,1.];
        inputs["forces"]=json!([2.,-1.,-3.]);
        let proof=super::super::super::continuous::verify(&program,&inputs,&initial,&v,&final_,&v,&mut b,&c).unwrap();
        assert_ne!(proof["continuousManifoldForceBalance"]["state"],"proved");
        inputs["forces"]=json!([-2.,-5.,-3.]);
        let proof=super::super::super::continuous::verify(&program,&inputs,&[1.,0.,1.],&v,&[2.,-1.,2.],&v,&mut b,&c).unwrap();
        assert_eq!(proof["continuousManifoldForceBalance"]["state"],"violating");
    }
}
