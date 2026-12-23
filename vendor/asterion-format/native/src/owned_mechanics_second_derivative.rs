//! Analytic time derivatives of real, owned coordinate expressions. Values
//! and both derivatives are interval-enclosed on the same actual path cell;
//! an unresolved kink or unsupported derivative never becomes a valid zero.
use super::{atan2_range,bytes,real,sinc_squared_rate,squared_angle,size,unary,Budget,Range,Result,State,Value};
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
struct Jet{v:Range,d:Range,dd:Range}
fn constant(v:f64)->Range{Range::exact(v)}
impl Jet{
    fn with(v:Range)->Self{Self{v,d:constant(0.),dd:constant(0.)}}
    fn add(self,z:Self)->Self{Self{v:self.v.add(z.v),d:self.d.add(z.d),dd:self.dd.add(z.dd)}}
    fn neg(self)->Self{Self{v:self.v.neg(),d:self.d.neg(),dd:self.dd.neg()}}
    fn product(self,z:Self)->Self{
        Self{v:self.v.mul(z.v),d:self.d.mul(z.v).add(self.v.mul(z.d)),
            dd:self.dd.mul(z.v).add(constant(2.).mul(self.d).mul(z.d)).add(self.v.mul(z.dd))}
    }
    fn square(self)->Self{
        Self{v:self.v.square(),d:constant(2.).mul(self.v.mul(self.d)),
            dd:constant(2.).mul(self.d.square().add(self.v.mul(self.dd)))}
    }
    fn chain(self,v:Range,first:Range,second:Range)->Self{
        Self{v,d:first.mul(self.d),dd:second.mul(self.d.square()).add(first.mul(self.dd))}
    }
    fn unknown_derivatives(v:Range)->Self{Self{v,d:Range::unknown(),dd:Range::unknown()}}
}
fn sinc_squared_second(x:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !x.defined||x.low<0.||x.high>16.{return Ok(Range::unknown());}
    // d²/ds² sinc(sqrt(s)) = sum_{k>=2} (-1)^k k(k-1)s^(k-2)/(2k+1)!.
    // Once k>=25 the magnitude ratio over s<=16 is strictly below 1/2.
    let mut term=constant(1.).div(constant(60.));let mut total=term;
    let next=|term:Range,k:usize|term.mul(x).mul(constant((k+1)as f64))
        .div(constant(((k-1)*(2*k+2)*(2*k+3))as f64)).neg();
    for k in 2..25{b.charge(16,c)?;term=next(term,k);total=total.add(term);}
    let omitted=next(term,25);
    let tail=constant(2.).mul(constant(omitted.low.abs().max(omitted.high.abs()))).high;
    Ok(total.add(Range::interval(-tail,tail)))
}
type Derivative<'a>=&'a dyn Fn(usize)->Result<Range>;
struct Source<'a,'b>{
    state:&'a State<'b>,acceleration:Derivative<'a>,jerk:Option<Derivative<'a>>,limits:[usize;2],
}
fn walk(e:&Value,source:&Source<'_,'_>,depth:usize,nodes:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Jet>{
    b.charge(16,c)?;
    *nodes=nodes.checked_add(1).ok_or("E_LIMIT: true second derivative expression extent")?;
    if depth>source.limits[0]||*nodes>source.limits[1]{return Err("E_BUDGET: actual admitted second derivative expression extent".into());}
    let state=source.state;
    if e.is_number(){return Ok(Jet::with(constant(real(e)?)));}
    let op=e["op"].as_str().ok_or("E_TYPE: actual second derivative opcode")?;
    match op{
        "constant"=>return Ok(Jet::with(constant(real(&e["value"])?))),
        "coordinate"=>{
            b.charge(432,c)?;let i=size(&e["index"])?;
            return Ok(Jet{v:(state.coordinate)(i)?,d:(state.velocity)(i)?,dd:(source.acceleration)(i)?});
        }
        "velocity"=>{
            b.charge(432,c)?;let i=size(&e["index"])?;
            return Ok(Jet{v:(state.velocity)(i)?,d:(source.acceleration)(i)?,
                dd:if let Some(jerk)=source.jerk{jerk(i)?}else{Range::unknown()}});
        }
        "time"=>return Ok(Jet{v:state.time.ok_or("E_TYPE: actual second derivative needs its exact clock")?,
            d:constant(1.),dd:constant(0.)}),
        _=>{}
    }
    let expressions=e["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual second derivative operands")?;
    let storage=bytes(expressions.len(),std::mem::size_of::<Jet>()+32)?;
    b.reserve(storage)?;
    let result=(||->Result<Jet>{
        let mut rows=Vec::new();rows.try_reserve_exact(expressions.len())?;
        for child in expressions{rows.push(walk(child,source,depth+1,nodes,b,c)?);}
        let one=||->Result<Jet>{if let [value]=rows.as_slice(){Ok(*value)}else{Err("E_TYPE: unary second derivative arity".into())}};
        let two=||->Result<(Jet,Jet)>{if let [x,z]=rows.as_slice(){Ok((*x,*z))}else{Err("E_TYPE: binary second derivative arity".into())}};
        let one_value=constant(1.);let two_value=constant(2.);
        Ok(match op{
            "add"=>rows.iter().copied().fold(Jet::with(constant(0.)),Jet::add),
            "mul"=>{
                if rows.len()==2{b.charge(u64::try_from(*nodes)?,c)?;}
                if rows.len()==2&&expressions[0]==expressions[1]{rows[0].square()}
                else{rows.iter().copied().fold(Jet::with(one_value),Jet::product)}
            }
            "sub"=>{let(a,z)=two()?;b.charge(u64::try_from(*nodes)?,c)?;
                if expressions[0]==expressions[1]&&a.v.defined{Jet::with(constant(0.))}else{a.add(z.neg())}
            }
            "div"=>{
                let(a,z)=two()?;let inv=one_value.div(z.v);
                let inv2=inv.square();
                a.product(z.chain(inv,inv2.neg(),two_value.mul(inv2).mul(inv)))
            }
            "min"|"max"=>{
                let (a,z)=two()?;let lower=op=="min";
                b.charge(u64::try_from(*nodes)?,c)?;
                if expressions[0]==expressions[1]{a}
                else if a.v.defined&&z.v.defined&&a.v.high<z.v.low{if lower{a}else{z}}
                else if a.v.defined&&z.v.defined&&z.v.high<a.v.low{if lower{z}else{a}}
                else{Jet::unknown_derivatives(if lower{a.v.min(z.v)}else{a.v.max(z.v)})}
            }
            "atan2"=>{
                let(y,x)=two()?;let value=atan2_range(y.v,x.v,b,c)?;
                if !value.defined||(x.v.low<=0.&&y.v.low<=0.&&y.v.high>=0.){Jet::unknown_derivatives(value)}
                else{
                    let radius=x.v.square().add(y.v.square());
                    let radius_rate=two_value.mul(x.v.mul(x.d).add(y.v.mul(y.d)));
                    let rotated=x.v.mul(y.d).sub(y.v.mul(x.d));
                    let rate=x.v.mul(y.dd).sub(y.v.mul(x.dd));
                    Jet{v:value,d:rotated.div(radius),dd:rate.mul(radius).sub(rotated.mul(radius_rate)).div(radius.square())}
                }
            }
            _=>{
                let x=one()?;let value=unary(op,x.v,b,c)?;
                let (first,second)=match op{
                    "neg"=>(constant(-1.),constant(0.)),
                    "sqrt"=>(one_value.div(two_value.mul(value)),one_value.neg().div(constant(4.).mul(x.v).mul(value))),
                    "sin"=>(unary("cos",x.v,b,c)?,value.neg()),
                    "cos"=>(unary("sin",x.v,b,c)?.neg(),value.neg()),
                    "exp"=>(value,value),
                    "log"=>(one_value.div(x.v),one_value.neg().div(x.v.square())),
                    "cos-sqrt"=>(squared_angle(x.v,false,b,c)?.mul(constant(-0.5)),sinc_squared_rate(x.v,b,c)?.mul(constant(-0.5))),
                    "sinc-sqrt"=>(sinc_squared_rate(x.v,b,c)?,sinc_squared_second(x.v,b,c)?),
                    _=>(Range::unknown(),Range::unknown()),
                };
                x.chain(value,first,second)
            }
        })
    })();
    b.release(storage);result
}

pub(in crate::owned_mechanics) fn evaluate_with_second<'a,'b>(e:&Value,state:&'a State<'b>,
    acceleration:&'a dyn Fn(usize)->Result<Range>,jerk:Option<&'a dyn Fn(usize)->Result<Range>>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range,Range)>{
    let source=Source{state,acceleration,jerk,limits:[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?]};
    let mut nodes=0;
    let result=walk(e,&source,0,&mut nodes,b,c)?;
    Ok((result.v,result.d,result.dd))
}


#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn actual_squared_sinc_derivative_is_finite_at_origin_but_kinks_are_not(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let x=|_:usize|Ok(Range::exact(0.));let v=|_:usize|Ok(Range::exact(1.));
        let state=State{coordinate:&x,velocity:&v,time:Some(Range::exact(0.))};
        let program=serde_json::json!({"maximumExpressionNodes":32,"maximumExpressionDepth":8});
        let x=serde_json::json!({"op":"coordinate","index":0});
        let exact=serde_json::json!({"op":"sinc-sqrt","args":[x]});
        let (_,rate,accel)=evaluate_with_second(&exact,&state,&|_|Ok(Range::exact(0.)),None,&program,&mut b,&c).unwrap();
        assert!(rate.defined&&rate.low<=-1./6.&&rate.high>=-1./6.);
        assert!(accel.defined&&accel.low<=1./60.&&accel.high>=1./60.);
        let corner=serde_json::json!({"op":"max","args":[0.,x]});
        let (_,_,accel)=evaluate_with_second(&corner,&state,&|_|Ok(Range::exact(0.)),None,&program,&mut b,&c).unwrap();
        assert!(!accel.defined);
    }
}
