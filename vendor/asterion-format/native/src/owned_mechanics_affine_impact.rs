//! Scoped automatic event clock for constant-velocity and signed exact
//! constant-force Cartesian segments.
//! The exact normal equation proposes a clock, not a contact witness. Both
//! finite geometry cells and the impulse are checked by the ordinary native
//! verifier before a split can become an actual visible timeline.
use super::{bytes,copy,cycle,integration,optional,real,size,Budget,Result,Value};
use num_bigint::{BigInt,Sign};
use serde_json::json;
use std::sync::atomic::AtomicBool;

pub(super) fn dyadic_scaled(value:f64)->BigInt{
    let bits=value.to_bits();
    let exponent=((bits>>52)&2047) as usize;
    let mantissa=(bits&((1u64<<52)-1))|if exponent==0{0}else{1u64<<52};
    let magnitude=BigInt::from(mantissa)<<exponent.saturating_sub(1);
    if bits>>63==0{magnitude}else{-magnitude}
}
#[path="owned_mechanics_bounded_event.rs"]mod bounded_event;
#[path="owned_mechanics_auto_finite_features.rs"]mod auto_features;
#[path="owned_mechanics_rational_flight.rs"]mod rational_flight;
fn variable_divisor(error:&dyn std::error::Error)->bool{
    error.to_string()=="E_SCOPE: automatic contact requires a nonzero fixed divisor"
}
pub(super) use auto_features::{corners as original_signed_finite_corners,rebound as rebind_signed_finite_corner};

pub(super) use bounded_event::verify_cycle as verify_bounded_cycle;
pub(super) fn admits_bounded_event_policy(program:&Value)->Result<bool>{
    Ok(bounded_event::Policy::read(&program["continuous"])?.is_some())
}
pub(super) use bounded_event::observe_finite_bracket;
type Quadratic=[BigInt;3];
type Polynomial=[BigInt;7];
fn degree<const N:usize>(p:&[BigInt;N])->usize{p.iter().rposition(|v|v.sign()!=Sign::NoSign).unwrap_or(0)}
fn constant_polynomial(p:&Polynomial)->bool{degree(p)==0}

// One positive denominator for the exact native gap polynomial. A
// non-dyadic original cadence or a signed constant unit conversion may
// contribute real rational coefficients without choosing a rounded key.
#[derive(Clone)]
struct RationalGap{numerators:Polynomial,denominator:BigInt}
impl RationalGap{
    fn new(numerators:Polynomial,denominator:BigInt)->Self{Self{numerators,denominator}}
    fn sparse(entries:impl IntoIterator<Item=(usize,BigInt)>,denominator:BigInt)->Self{
        let mut numerators=std::array::from_fn(|_|BigInt::from(0));
        for (i,v) in entries{numerators[i]=v;}
        Self::new(numerators,denominator)
    }
    fn retained_bytes(&self)->Result<u64>{
        self.numerators.iter().chain(std::iter::once(&self.denominator)).try_fold(1024u64,|total,value|{
            total.checked_add(value.bits().div_ceil(8).checked_mul(2).ok_or("E_LIMIT: live exact gap coefficient payload")?)
                .ok_or_else(||"E_LIMIT: retained exact gap coefficient bank".into())
        })
    }
    fn normalize(&mut self,b:&mut Budget,c:&AtomicBool)->Result<()> {
        if self.denominator.sign()==Sign::NoSign{return Err("E_SCOPE: automatic contact gap divides by zero".into());}
        if self.denominator.sign()==Sign::Minus{
            self.denominator=-std::mem::take(&mut self.denominator);
            for value in &mut self.numerators{*value=-std::mem::take(value);}
        }
        let mut shared=self.denominator.clone();
        if shared!=BigInt::from(1){
            for term in &self.numerators{
                if term.sign()==Sign::NoSign{continue;}
                shared=coefficient_gcd(shared,term.clone(),b,c)?;
                if shared==BigInt::from(1){break;}
            }
            if shared!=BigInt::from(1){
                b.charge(384,c)?;
                for term in &mut self.numerators{*term/=&shared;}
                self.denominator/=shared;
            }
        }
        if self.denominator.bits()>4096||self.numerators.iter().any(|v|v.bits()>4096){
            return Err("E_LIMIT: exact rational source contact coefficient extent".into());
        }
        Ok(())
    }
    fn add(&mut self,other:Self,subtract:bool,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let common=if self.denominator==other.denominator{self.denominator.clone()}
            else{coefficient_gcd(self.denominator.clone(),other.denominator.clone(),b,c)?};
        let src_factor=&self.denominator/&common;
        let current_factor=&other.denominator/&common;
        for (lead,v) in self.numerators.iter_mut().zip(other.numerators){
            b.charge(168,c)?;
            *lead= &*lead*&current_factor+if subtract{-v*&src_factor}else{v*&src_factor};
        }
        self.denominator*=current_factor;
        self.normalize(b,c)
    }
    fn multiply(&mut self,other:Self,limit:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let a=degree(&self.numerators);let z=degree(&other.numerators);
        if a>0&&z>0&&(limit<=2||a+z>limit||a+z>6){
            return Err("E_SCOPE: nonlinear material gap beyond the admitted polynomial degree".into());
        }
        let mut result:Polynomial=std::array::from_fn(|_|BigInt::from(0));
        for i in 0..=a{for j in 0..=z{
            b.charge(512,c)?;
            result[i+j]+=&self.numerators[i]*&other.numerators[j];
        }}
        self.numerators=result;
        self.denominator*=other.denominator;
        self.normalize(b,c)
    }
    fn divide(&mut self,other:Self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if !constant_polynomial(&other.numerators)||other.numerators[0].sign()==Sign::NoSign{
            return Err("E_SCOPE: automatic contact requires a nonzero fixed divisor".into());
        }
        self.denominator*=&other.numerators[0];
        for value in &mut self.numerators{b.charge(152,c)?;*value*=&other.denominator;}
        self.normalize(b,c)
    }
    fn sqrt(&mut self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if !constant_polynomial(&self.numerators)||self.numerators[0].sign()!=Sign::Plus{
            return Err("E_SCOPE: actual source contact normal length must be a positive rational constant".into());
        }
        let top=exact_nonnegative_sqrt(&self.numerators[0],b,c)?;
        let bottom=exact_nonnegative_sqrt(&self.denominator,b,c)?;
        if &top*&top!=self.numerators[0]||&bottom*&bottom!=self.denominator{
            return Err("E_SCOPE: irrational normal length in admitted contact clock".into());
        }
        self.numerators[0]=top;self.denominator=bottom;
        Ok(())
    }
}
/// Independently compare a nominated binary64 vertex to its exact actual
/// source expression at an impact clock. Geometry may deform continuously;
/// the snapshot must not silently round into a different finite triangle.
pub(super) fn prove_exact_impact_vertex(expr:&Value,coordinates:&[f64],time:Option<f64>,nominal:f64,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    fn node(expr:&Value,q:&[f64],time:Option<f64>,limits:[usize;2],depth:usize,visited:&mut usize,b:&mut Budget,c:&AtomicBool)
        ->Result<RationalGap>{
        *visited=visited.checked_add(1).ok_or("E_LIMIT: exact finite impact vertex extent")?;
        if depth>limits[0]||*visited>limits[1]{return Err("E_LIMIT: bounded original impact vertex expression".into());}
        b.charge(320,c)?;b.reserve(12288)?;
        let value=if expr.is_number(){Some(real(expr)?)}else{match expr["op"].as_str(){
            Some("constant")=>Some(real(&expr["value"])?),
            Some("coordinate")=>Some(*q.get(size(&expr["index"])?).ok_or("E_BINDING: exact finite impact coordinate")?),
            Some("time")=>Some(time.ok_or("E_CLOCK: exact finite impact time")?),
            _=>None,
        }};
        if let Some(value)=value{
            let mut out=RationalGap::sparse([(0,dyadic_scaled(value))],BigInt::from(1u8)<<1074usize);
            out.normalize(b,c)?;return Ok(out);
        }
        let args=expr["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact finite impact vertex operation")?;
        let mut read=|source:&Value,b:&mut Budget|node(source,q,time,limits,depth+1,visited,b,c);
        let mut out=read(&args[0],b)?;
        let op=expr["op"].as_str().ok_or("E_SCOPE: exact finite impact vertex opcode")?;
        match op{
            "add"|"mul"=>for source in &args[1..]{
                b.with_live_scope(|b|{
                    let rhs=read(source,b)?;
                    if op=="add"{out.add(rhs,false,b,c)}else{out.multiply(rhs,2,b,c)}
                })?;
            },
            "sub"|"div"|"min"|"max" if args.len()==2=>b.with_live_scope(|b|{
                let rhs=read(&args[1],b)?;
                match op{
                    "sub"=>out.add(rhs,true,b,c),
                    "div"=>out.divide(rhs,b,c),
                    _=>{
                        let a=&out.numerators[0]*&rhs.denominator;let z=&rhs.numerators[0]*&out.denominator;
                        if (op=="min"&&a>z)||(op=="max"&&a<z){out=rhs;}
                        Ok(())
                    },
                }
            })?,
            "neg" if args.len()==1=>out.numerators[0]=-std::mem::take(&mut out.numerators[0]),
            "sqrt" if args.len()==1&&out.numerators[0].sign()==Sign::NoSign=>{},
            "sqrt" if args.len()==1=>out.sqrt(b,c)?,
            "sin"|"cos"|"exp"|"sinc-sqrt"|"cos-sqrt" if args.len()==1&&out.numerators[0].sign()==Sign::NoSign=>{
                if op!="sin"{out.numerators[0]=BigInt::from(1u8);out.denominator=BigInt::from(1u8);}
            },
            "log" if args.len()==1&&out.numerators[0]==out.denominator=>out.numerators[0]=BigInt::from(0u8),
            _=>return Err("E_UNIDENTIFIED: source vertex has no supported exact binary64 evaluation at this impact".into()),
        }
        Ok(out)
    }
    let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
    b.with_live_scope(|b|{
        let mut visited=0;
        let actual=node(expr,coordinates,time,limits,0,&mut visited,b,c)?;
        b.charge(8192,c)?;
        if !nominal.is_finite()||dyadic_scaled(nominal)*actual.denominator!=(&actual.numerators[0]<<1074usize){
            return Err("E_UNIDENTIFIED: rounded impact vertex differs from its original exact finite geometry".into());
        }
        Ok(())
    })
}

fn coefficient_gcd(a:BigInt,z:BigInt,b:&mut Budget,c:&AtomicBool)->Result<BigInt>{
    let (mut a,mut z)=(if a.sign()==Sign::Minus{-a}else{a},if z.sign()==Sign::Minus{-z}else{z});
    while z.sign()!=Sign::NoSign{
        if z==BigInt::from(1){return Ok(z);}
        if a==BigInt::from(1){return Ok(a);}
        b.charge(32+(a.bits()+z.bits()).div_ceil(8),c)?;
        let r=&a%&z;a=z;z=r;
    }
    Ok(a)
}

fn rational_gap(expr:&Value,state:&Value,quadratic_jet:&[f64],cubic_jet:&[f64],divisors:[u8;2],
    clock_origin:Option<crate::operative::contracts::Rational>,limits:[usize;2],degree_limit:usize,depth:usize,
    visited:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<RationalGap>{
    let retain=b.with_live_scope(|b|rational_gap_node(expr,state,quadratic_jet,cubic_jet,divisors,
        clock_origin,limits,degree_limit,depth,visited,b,c))?;
    b.reserve(retain.retained_bytes()?)?;
    Ok(retain)
}

fn rational_gap_node(expr:&Value,state:&Value,quadratic_jet:&[f64],cubic_jet:&[f64],divisors:[u8;2],
    clock_origin:Option<crate::operative::contracts::Rational>,limits:[usize;2],degree_limit:usize,depth:usize,
    visited:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<RationalGap>{
    *visited=visited.checked_add(1).ok_or("E_LIMIT: automatic impact expression nodes")?;
    if depth>limits[0]||*visited>limits[1]{return Err("E_LIMIT: exact contact gap polynomial grant".into());}
    // Includes the simultaneously retained parent and operand and bounded
    // intermediate integer product/GCD storage at each original tree node.
    b.charge(320,c)?;b.reserve(if degree_limit>2{16384}else{12288})?;
    let value=|input:&Value|->Result<BigInt>{Ok(dyadic_scaled(real(input)?))};
    let denom=||BigInt::from(1)<<1074usize;
    if expr.is_number()||expr["op"]=="constant"{
        let mut p=RationalGap::sparse([(0,value(if expr.is_number(){expr}else{&expr["value"]})?)],denom());
        p.normalize(b,c)?;
        return Ok(p);
    }
    if expr["op"]=="time"{
        let origin=clock_origin.ok_or("E_SCOPE: explicit moving boundary requires a verified source clock")?;
        let d=BigInt::from(origin.denominator);
        return Ok(RationalGap::sparse([(0,BigInt::from(origin.numerator)),(1,d.clone())],d));
    }
    if expr["op"]=="coordinate"{
        let i=size(&expr["index"])?;
        if i>=quadratic_jet.len(){return Err("E_BINDING: sourced impact equation coordinate extent".into());}
        let square=quadratic_jet[i];let cube=cubic_jet.get(i).copied().unwrap_or(0.);
        if !square.is_finite()||!cube.is_finite()||divisors.contains(&0){
            return Err("E_NUMERIC: finite actual Cartesian contact jets and positive original Taylor divisors".into());
        }
        let weight=u16::from(divisors[0])*u16::from(divisors[1]);
        let mut p=RationalGap::sparse([(0,value(&state["coordinates"][i])?*weight),(1,value(&state["velocity"][i])?*weight),
            (2,dyadic_scaled(square)*divisors[1]),(3,dyadic_scaled(cube)*divisors[0])],denom()*weight);
        p.normalize(b,c)?;
        return Ok(p);
    }
    let op=expr["op"].as_str().ok_or("E_TYPE: actual affine contact equation")?;
    let args=expr["args"].as_array().filter(|v|!v.is_empty()&&v.len()<=limits[1]).ok_or("E_SHAPE: exact contact operands")?;
    let mut recurse=|arg:&Value,b:&mut Budget|rational_gap(arg,state,quadratic_jet,cubic_jet,divisors,clock_origin,limits,degree_limit,depth+1,visited,b,c);
    let mut a=recurse(&args[0],b)?;
    match op{
        "neg" if args.len()==1=>a.numerators=a.numerators.map(|v|-v),
        "sqrt" if args.len()==1=>a.sqrt(b,c)?,
        "sub" if args.len()==2=>b.with_live_scope(|b|a.add(recurse(&args[1],b)?,true,b,c))?,
        "div" if args.len()==2=>b.with_live_scope(|b|a.divide(recurse(&args[1],b)?,b,c))?,
        "add"|"mul"=>{
            for arg in &args[1..]{
                b.with_live_scope(|b|{
                    let z=recurse(arg,b)?;
                    if op=="add"{a.add(z,false,b,c)}else{a.multiply(z,degree_limit,b,c)}
                })?;
            }
        },
        _=>return Err("E_SCOPE: unsupported operation in an automatic contact cell".into()),
    }
    Ok(a)
}
fn along_jets(expr:&Value,state:&Value,quadratic_jet:&[f64],cubic_jet:&[f64],divisors:[u8;2],
    clock_origin:Option<crate::operative::contracts::Rational>,limits:[usize;2],degree_limit:usize,depth:usize,visited:&mut usize,b:&mut Budget,c:&AtomicBool)
    ->Result<Polynomial>{
    let gap=rational_gap(expr,state,quadratic_jet,cubic_jet,divisors,clock_origin,limits,degree_limit,depth,visited,b,c)?;
    // Positive common scaling is irrelevant to the independently checked
    // zero, trend, open-side sign and ranking of candidate source clocks.
    Ok(gap.numerators)
}
fn along(expr:&Value,state:&Value,half_acceleration:&[f64],cubic_displacement:&[f64],clock_origin:Option<crate::operative::contracts::Rational>,limits:[usize;2],degree_limit:usize,depth:usize,visited:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Polynomial>{
    along_jets(expr,state,half_acceleration,cubic_displacement,[1,1],clock_origin,limits,degree_limit,depth,visited,b,c)
}
fn exact_nonnegative_sqrt(target:&BigInt,b:&mut Budget,c:&AtomicBool)->Result<BigInt>{
    if target.sign()==Sign::Minus{return Err("E_NUMERIC: negative exact square root".into());}
    if target.sign()==Sign::NoSign{return Ok(BigInt::from(0));}
    let mut x=BigInt::from(1)<<usize::try_from((target.bits()+1)/2)?;
    loop{
        b.charge(2048,c)?;
        let next=(&x+target/&x)>>1usize;
        if next>=x{return Ok(x);}
        x=next;
    }
}
fn exact_clock_from_offset(start:crate::operative::contracts::Rational,end:crate::operative::contracts::Rational,
    time:BigInt,divisor:BigInt,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let (time,divisor)=if divisor.sign()==Sign::Minus{(-time,-divisor)}else{(time,divisor)};
    if time.sign()==Sign::Minus{return Ok(None);}
    if time.sign()==Sign::NoSign||divisor.sign()!=Sign::Plus{
        return Err("E_EVIDENCE: incoming actual contact already lies on the boundary".into());
    }
    let mut z=BigInt::from(start.denominator)*&divisor;
    let mut a=BigInt::from(start.numerator)*divisor+time*BigInt::from(start.denominator);
    if &a*BigInt::from(end.denominator)>BigInt::from(end.numerator)*&z{return Ok(None);}
    // Absolute contact time may be negative. Reduce using a positive GCD
    // so the same event has a positive canonical denominator on either
    // side of the authored time origin.
    let shared=coefficient_gcd(a.clone(),z.clone(),b,c)?;
    a/= &shared;z/=shared;
    let numerator=a.to_string().parse::<i64>().map_err(|_|"E_CLOCK: discovered impact numerator exceeds signed exact source range")?;
    let denominator=z.to_string().parse::<u64>().map_err(|_|"E_CLOCK: discovered impact denominator exceeds exact source range")?;
    let value=json!({"numerator":numerator,"denominator":denominator});
    cycle::rational(&value)?;
    Ok(Some(value))
}
fn quadratic_clock(start:&Value,end:&Value,coeff:Quadratic,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let [gap,rate,acceleration]=coeff;
    if acceleration.sign()==Sign::NoSign{return exact_interior_clock(start,end,gap,rate,b,c);}
    if gap.sign()==Sign::Minus{return Err("E_EVIDENCE: automatic ballistic contact begins penetrated".into());}
    if acceleration.sign()==Sign::Plus&&rate.sign()!=Sign::Minus{return Ok(None);}
    if gap.sign()==Sign::NoSign&&rate.sign()!=Sign::Plus{
        return Err("E_EVIDENCE: incoming or accelerated contact at a current boundary needs a separately supported law".into());
    }
    let start=cycle::rational(start)?;let end=cycle::rational(end)?;
    let width_num=BigInt::from(end.numerator)*BigInt::from(start.denominator)
        -BigInt::from(start.numerator)*BigInt::from(end.denominator);
    let width_den=BigInt::from(end.denominator)*BigInt::from(start.denominator);
    let discriminant=&rate*&rate-((&acceleration*&gap)<<2usize);
    if discriminant.sign()!=Sign::Plus{return Ok(None);}
    // Prove absence before attempting exact root representation. In an
    // upward parabola that passes its minimum, a positive discriminant and
    // approaching start already place an inward zero inside this window.
    let at_end=&gap*&width_den*&width_den+&rate*&width_num*&width_den+&acceleration*&width_num*&width_num;
    let derivative_at_end=&rate*&width_den+((&acceleration*&width_num)<<1usize);
    if at_end.sign()==Sign::Plus&&(acceleration.sign()==Sign::Minus||derivative_at_end.sign()!=Sign::Plus){return Ok(None);}
    if gap.sign()==Sign::NoSign&&rate.sign()==Sign::Plus&&at_end.sign()==Sign::Plus{return Ok(None);}
    let root=exact_nonnegative_sqrt(&discriminant,b,c)?;
    if &root*&root!=discriminant{
        return Err("E_UNIDENTIFIED: genuine ballistic impact clock is not exactly rational in this source profile".into());
    }
    // The minus derivative branch has p'(t)=-sqrt(discriminant)
    // regardless of whether the path curves upward or downward.
    exact_clock_from_offset(start,end,-rate-root,acceleration<<1usize,b,c)
}
// Cubic signed gaps can touch zero before their first inward crossing.
// Remove a grazing factor only after exact reconstruction, not by
// thresholding an approximate derivative near a suspected tangent.
fn genuine_cubic_grazing_factor(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<[BigInt;2]>>{
    b.charge(8192,c)?;
    let [d,linear,quadratic,cubic,..]=p;
    let mut denominator=(quadratic*quadratic-(cubic*linear)*3u8)<<1usize;
    if denominator.sign()==Sign::NoSign{return Ok(None);}
    let mut numerator=(cubic*d)*9u8-quadratic*linear;
    if denominator.sign()==Sign::Minus{denominator=-denominator;numerator=-numerator;}
    let a=cubic*&denominator;
    let z=quadratic*&denominator+(cubic*&numerator)*2u8;
    // D^3 p(t) = (D t - N)^2 (a t + z).  Check all coefficients
    // of that identity and require a genuinely different simple root.
    let ds=&denominator*&denominator;let ns=&numerator*&numerator;
    let cross=(&denominator*&numerator)<<1usize;
    let scale=&ds*&denominator;
    let rebuilt=[&ns*&z,&ns*&a-&cross*&z,&ds*&z-&cross*&a,&ds*&a];
    if rebuilt.into_iter().zip(p).all(|(found,original)|found==original*&scale)&&
        (&a*&numerator+&z*&denominator).sign()!=Sign::NoSign{
        return Ok(Some([z,a]));
    }
    Ok(None)
}

enum QuarticGrazing{OnlyEven,Remaining(Quadratic)}
fn polynomial_content(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<BigInt>{
    let mut whole=BigInt::from(0);
    for term in p{
        let mut term=if term.sign()==Sign::Minus{-term}else{term.clone()};
        while term.sign()!=Sign::NoSign{
            b.charge(512,c)?;
            let rest=&whole%&term;whole=term;term=rest;
        }
        if whole==BigInt::from(1){break;}
    }
    Ok(whole)
}
fn primitive_contact_polynomial(p:&mut Polynomial,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if p.iter().any(|v|v.bits()>8192){return Ok(false);}
    let divisor=polynomial_content(p,b,c)?;
    if divisor.sign()!=Sign::NoSign&&divisor!=BigInt::from(1){
        for term in p{b.charge(512,c)?;*term/=&divisor;}
    }
    Ok(true)
}
fn exact_polynomial_gcd(mut a:Polynomial,mut z:Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    if !primitive_contact_polynomial(&mut a,b,c)?||!primitive_contact_polynomial(&mut z,b,c)?{return Ok(None);}
    while degree(&z)>0{
        let dz=degree(&z);
        let mut remainder=a;
        while degree(&remainder)>=dz{
            b.charge(8192,c)?;
            let dr=degree(&remainder);let leading=remainder[dr].clone();let offset=dr-dz;
            for term in &mut remainder[..=dr]{*term*=&z[dz];}
            for j in 0..=dz{remainder[j+offset]-=&leading*&z[j];}
            if !primitive_contact_polynomial(&mut remainder,b,c)?{return Ok(None);}
        }
        a=z;z=remainder;
    }
    if z[0].sign()!=Sign::NoSign{
        return Ok(Some(std::array::from_fn(|k|BigInt::from(u8::from(k==0)))));
    }
    if a[degree(&a)].sign()==Sign::Minus{a=a.map(|value|-value);}
    Ok(Some(a))
}
fn repeated_contact_factors(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    let mut derivative=std::array::from_fn(|_|BigInt::from(0));
    for k in 1..=degree(p){derivative[k-1]=&p[k]*BigInt::from(k);}
    exact_polynomial_gcd(p.clone(),derivative,b,c)
}
fn candidate_rational_repeated_factor(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<(BigInt,BigInt)>>{
    let Some(a)=repeated_contact_factors(p,b,c)?else{return Ok(None);};
    if degree(&a)!=1{return Ok(None);}
    Ok(Some((-&a[0],a[1].clone())))
}

// A square factor may encode multiple irrational tangencies. Independently
// reconstruct the entire original signed polynomial and prove its exact
// quotient and factor share no zero before removing those grazing roots.
fn remove_exact_double_factor_set(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    let Some(factor)=repeated_contact_factors(p,b,c)?else{return Ok(None);};
    let k=degree(&factor);let n=degree(p);
    if k<2||2*k>=n{return Ok(None);}
    let mut square:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    for a in 0..=k{for z in 0..=k{
        b.charge(2048,c)?;
        square[a+z]+=&factor[a]*&factor[z];
    }}
    if !primitive_contact_polynomial(&mut square,b,c)?{return Ok(None);}
    let head=&square[2*k];
    if head.sign()!=Sign::Plus{return Ok(None);}
    let mut q:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    let mut rem=p.clone();let mut scale=BigInt::from(1);
    for index in (2*k..=n).rev(){
        if rem[index].sign()==Sign::NoSign{continue;}
        b.charge(8192,c)?;
        let top=rem[index].clone();let at=index-2*k;
        scale*=head;
        for coefficient in &mut q[..=n-2*k]{*coefficient*=head;}
        q[at]+=&top;
        for coefficient in &mut rem[..=index]{*coefficient*=head;}
        for j in 0..=2*k{rem[at+j]-=&square[j]*&top;}
        if q.iter().chain(&rem).any(|v|v.bits()>8192)||scale.bits()>8192{return Ok(None);}
    }
    if rem.iter().any(|v|v.sign()!=Sign::NoSign){return Ok(None);}
    for i in 0..=n{
        let mut rebuilt=BigInt::from(0);
        for j in 0..=i.min(2*k){
            b.charge(2048,c)?;
            rebuilt+=&square[j]*&q[i-j];
        }
        if rebuilt!=&p[i]*&scale{return Ok(None);}
    }
    if !primitive_contact_polynomial(&mut q,b,c)?{return Ok(None);}
    let Some(shared)=exact_polynomial_gcd(q.clone(),factor,b,c)?else{return Ok(None);};
    if degree(&shared)!=0||shared[0].sign()==Sign::NoSign{return Ok(None);}
    Ok(Some(q))
}
fn polynomial_product(a:&Polynomial,z:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    if degree(a)+degree(z)>6{return Ok(None);}
    let mut result=std::array::from_fn(|_|BigInt::from(0));
    for i in 0..=degree(a){for j in 0..=degree(z){
        b.charge(2048,c)?;
        result[i+j]+=&a[i]*&z[j];
    }}
    if !primitive_contact_polynomial(&mut result,b,c)?{return Ok(None);}
    Ok(Some(result))
}

// Decode an exact primitive quotient while keeping the sign of the
// source polynomial. Reconstruct the original before accepting it.
fn positive_divisor_quotient(a:&Polynomial,z:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    let n=degree(a);let k=degree(z);let lead=&z[k];
    if k>n||lead.sign()!=Sign::Plus{return Ok(None);}
    if k==0{
        let mut result=a.clone();
        if !primitive_contact_polynomial(&mut result,b,c)?{return Ok(None);}
        return Ok(Some(result));
    }
    let mut remainder=a.clone();let mut quotient:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    let mut scale=BigInt::from(1);
    for i in (k..=n).rev(){
        if remainder[i].sign()==Sign::NoSign{continue;}
        b.charge(8192,c)?;
        let at=i-k;let top=remainder[i].clone();
        scale*=lead;
        for v in &mut quotient[..=n-k]{*v*=lead;}
        quotient[at]+=&top;
        for v in &mut remainder[..=i]{*v*=lead;}
        for j in 0..=k{remainder[at+j]-=&z[j]*&top;}
        if scale.bits()>8192||remainder.iter().chain(&quotient).any(|v|v.bits()>8192){
            return Ok(None);
        }
    }
    if remainder.iter().any(|v|v.sign()!=Sign::NoSign){return Ok(None);}
    for i in 0..=n{
        let mut coefficient=BigInt::from(0);
        for j in 0..=i.min(k){b.charge(2048,c)?;coefficient+=&z[j]*&quotient[i-j];}
        if coefficient!=&a[i]*&scale{return Ok(None);}
    }
    if !primitive_contact_polynomial(&mut quotient,b,c)?{return Ok(None);}
    Ok(Some(quotient))
}

/// Recover every distinct multiplicity, including mixtures of rational
/// and irrational factors. Discard only even powers. Odd flat crossings
/// retain their full multiplicity for the original signed jump predicate.
fn remove_mixed_even_factor_sets(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    let Some(mut repeated)=repeated_contact_factors(p,b,c)?else{return Ok(None);};
    if degree(&repeated)==0{return Ok(None);}
    let n=degree(p);
    let mut canonical=p.clone();
    if !primitive_contact_polynomial(&mut canonical,b,c)?{return Ok(None);}
    let negative=canonical[n].sign()==Sign::Minus;
    if negative{canonical=canonical.map(|value|-value);}
    let Some(mut candidates)=positive_divisor_quotient(&canonical,&repeated,b,c)?else{return Ok(None);};
    let identity:Polynomial=std::array::from_fn(|i|BigInt::from(u8::from(i==0)));
    let mut reconstructed=identity.clone();
    let mut class_support=identity.clone();
    let mut remaining=identity;
    let mut discarded=false;
    for multiplicity in 1..=n{
        if degree(&candidates)==0{break;}
        let Some(shared)=exact_polynomial_gcd(candidates.clone(),repeated.clone(),b,c)?else{return Ok(None);};
        let Some(factor)=positive_divisor_quotient(&candidates,&shared,b,c)?else{return Ok(None);};
        let Some(next)=positive_divisor_quotient(&repeated,&shared,b,c)?else{return Ok(None);};
        if degree(&factor)>0{
            // The multiplicity class must have no repeated root itself,
            // regardless of the nominated Euclidean factor path.
            if repeated_contact_factors(&factor,b,c)?.is_none_or(|value|degree(&value)!=0)||
                exact_polynomial_gcd(class_support.clone(),factor.clone(),b,c)?.is_none_or(|value|degree(&value)!=0){
                return Ok(None);
            }
            let Some(seen)=polynomial_product(&class_support,&factor,b,c)?else{return Ok(None);};
            class_support=seen;
            for _ in 0..multiplicity{
                let Some(product)=polynomial_product(&reconstructed,&factor,b,c)?else{return Ok(None);};
                reconstructed=product;
                if multiplicity%2==1{
                    let Some(product)=polynomial_product(&remaining,&factor,b,c)?else{return Ok(None);};
                    remaining=product;
                }
            }
            discarded|=multiplicity%2==0;
        }
        candidates=shared;repeated=next;
    }
    if !discarded||degree(&candidates)!=0||degree(&repeated)!=0||reconstructed!=canonical{return Ok(None);}
    if negative{remaining=remaining.map(|value|-value);}
    Ok(Some(remaining))
}

/// Return q only when (D t - N) q = D^degree p on every coefficient.
fn remove_exact_linear(p:&Polynomial,numerator:&BigInt,denominator:&BigInt,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    let n=degree(p);
    if n==0||denominator.sign()!=Sign::Plus{return Ok(None);}
    let mut q:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    let mut carries=p[n].clone();
    q[n-1]=&carries*denominator.pow((n-1)as u32);
    let mut power=BigInt::from(1);
    for i in (1..n).rev(){
        b.charge(4096,c)?;
        power*=denominator;
        carries=&p[i]*&power+numerator*&carries;
        q[i-1]=&carries*denominator.pow((i-1)as u32);
    }
    let scale=denominator.pow(n as u32);
    for i in 0..=n{
        b.charge(4096,c)?;
        let coeff=if i>0{denominator*&q[i-1]}else{BigInt::from(0)}-numerator*&q[i];
        if coeff!=&p[i]*&scale{return Ok(None);}
    }
    if !primitive_contact_polynomial(&mut q,b,c)?{return Ok(None);}
    Ok(Some(q))
}
/// An isolated highest-multiplicity rational factor can encode a flat
/// even-order graze. Peel it only after proving every factorization,
/// and preserve all odd multiplicities for the original event verifier:
/// an odd flat crossing has zero normal speed and cannot be converted
/// to a simple impulse by algebraic simplification.
fn remove_even_rational_graze(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    let Some(mut factor)=repeated_contact_factors(p,b,c)?else{return Ok(None);};
    while degree(&factor)>1{
        let previous=degree(&factor);
        let Some(derived)=repeated_contact_factors(&factor,b,c)?else{return Ok(None);};
        if degree(&derived)>=previous{return Ok(None);}
        factor=derived;
    }
    if degree(&factor)!=1{return Ok(None);}
    let (numerator,denominator)=(-&factor[0],&factor[1]);
    let mut remainder=p.clone();
    let mut multiplicity=0;
    while degree(&remainder)>0{
        let order=degree(&remainder);
        let mut at=remainder[order].clone();let mut power=BigInt::from(1);
        for i in (0..order).rev(){
            b.charge(4096,c)?;
            power*=denominator;
            at=at*&numerator+&remainder[i]*&power;
        }
        if at.sign()!=Sign::NoSign{break;}
        let Some(quotient)=remove_exact_linear(&remainder,&numerator,denominator,b,c)?else{return Ok(None);};
        remainder=quotient;
        multiplicity+=1;
    }
    Ok((multiplicity>=2&&multiplicity%2==0).then_some(remainder))
}

fn quartic_grazing(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<Option<QuarticGrazing>>{
    let [_,linear,quadratic,cubic,quartic,..]=p;
    // Recover a possible complete square first. Both distinct even
    // roots can be irrational: they still cannot authorize an impulse.
    b.charge(8192,c)?;
    let q=[(quartic*quadratic)*4u8-(cubic*cubic),(quartic*cubic)*4u8,(quartic*quartic)*8u8];
    let test=[&q[0]*&q[0],(&q[0]*&q[1])*2u8,(&q[0]*&q[2])*2u8+&q[1]*&q[1],
        (&q[1]*&q[2])*2u8,&q[2]*&q[2]];
    let square_scale=&q[2]*&q[2];
    if test.into_iter().zip(p).all(|(found,original)|found*quartic==original*&square_scale){
        if quartic.sign()==Sign::Minus{return Err("E_EVIDENCE: signed quartic gap is negative except at its grazing roots".into());}
        return Ok(Some(QuarticGrazing::OnlyEven));
    }
    let Some((numerator,denominator))=candidate_rational_repeated_factor(p,b,c)?else{return Ok(None);};
    let dd=&denominator*&denominator;let nn=&numerator*&numerator;let dn=&denominator*&numerator;
    let aa=quartic*&dd;
    let bb=cubic*&dd+(quartic*&dn)*2u8;
    let cc=quadratic*&dd+(cubic*&dn)*2u8+(quartic*&nn)*3u8;
    let two_dn=&dn*2u8;
    let rebuilt=[&nn*&cc,&nn*&bb-&two_dn*&cc,&nn*&aa-&two_dn*&bb+&dd*&cc,&dd*&bb-&two_dn*&aa,&dd*&aa];
    let scale=&dd*&dd;
    if rebuilt.into_iter().zip(p).all(|(found,original)|found==original*&scale)&&
        (&aa*&nn+&bb*&dn+&cc*&dd).sign()!=Sign::NoSign{
        return Ok(Some(QuarticGrazing::Remaining([cc,bb,aa])));
    }
    Ok(None)
}

// Fit the top coefficients of a possible scaled cubic square, then
// prove the identity against all seven original signed coefficients.
fn sextic_square(p:&Polynomial,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let [x,y,z,l]=[&p[3],&p[4],&p[5],&p[6]];
    let ll=l*l;let zz=z*z;
    let q=[(&ll*x)*8u8-((l*z)*y)*4u8+(&zz*z),
        (&ll*y)*8u8-((l*&zz)*2u8),(&ll*z)*8u8,(&ll*l)*16u8];
    let square_scale=&q[3]*&q[3];
    for degree in 0usize..=6{
        let mut found=BigInt::from(0);
        for i in degree.saturating_sub(3)..=degree.min(3){
            b.charge(4096,c)?;
            found+=&q[i]*&q[degree-i];
        }
        if found*l!=&p[degree]*&square_scale{return Ok(false);}
    }
    if l.sign()==Sign::Minus{return Err("E_EVIDENCE: signed sextic gap is negative outside its grazing roots".into());}
    Ok(true)
}

fn binomial(n:usize,k:usize)->u32{
    if k>n{return 0;}
    (0..k).fold(1u32,|v,i|v*(n-i)as u32/(i+1)as u32)
}
/// Least-denominator positive clock fraction strictly inside this dyadic
/// partition cell. Accelerated Stern--Brocot steps skip a complete run of
/// mediants outside the cell without skipping a legal earlier denominator.
fn simplest_cell_fraction(slot:u64,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<(u128,u128)>{
    if depth>63||u128::from(slot)>=(1u128<<depth){return Err("E_CLOCK: exact contact partition address".into());}
    let unit=1u128<<depth;
    let low=u128::from(slot);
    let high=low+1;
    let (mut an,mut ad,mut zn,mut zd)=(0u128,1u128,1u128,1u128);
    loop{
        b.charge(192,c)?;
        let (num,den)=(an+zn,ad+zd);
        if num*unit<=low*den{
            // a + k z stays at or left of the exact open-cell boundary.
            let k=(low*ad-unit*an)/(unit*zn-low*zd);
            an+=k*zn;ad+=k*zd;
        }else if num*unit>=high*den{
            let k=(unit*zn-high*zd)/(high*ad-unit*an);
            zn+=k*an;zd+=k*ad;
        }else{
            return Ok((num,den));
        }
    }
}

/// Recover an exact rational root from the full isolating cell, not
/// just the convergents of its midpoint. Exact signed polynomial
/// substitution is authoritative for each proposed clock fraction.
fn rational_cell_root(p:&Polynomial,degree:usize,slot:u64,depth:usize,width_num:&BigInt,width_den:&BigInt,
    b:&mut Budget,c:&AtomicBool)->Result<Option<(u128,u128)>>{
    b.with_live_scope(|b|{
        b.reserve(8192)?;
        let cell_den=1u128<<depth;
        let evaluate=|numerator:u128,denominator:u128,b:&mut Budget|->Result<bool>{
            if denominator==0||u128::from(slot)*denominator>=numerator*cell_den
                ||numerator*cell_den>=u128::from(slot+1)*denominator{return Ok(false);}
            let offset=width_num*BigInt::from(numerator);
            let divisor=width_den*BigInt::from(denominator);
            let mut value=p[degree].clone();let mut scale=BigInt::from(1);
            for k in (0..degree).rev(){
                b.charge(1024,c)?;
                scale*=&divisor;
                value=value*&offset+&p[k]*&scale;
            }
            Ok(value.sign()==Sign::NoSign)
        };
        let (simple_num,simple_den)=simplest_cell_fraction(slot,depth,b,c)?;
        if evaluate(simple_num,simple_den,b)?{return Ok(Some((simple_num,simple_den)));}
        let (mut n,mut d)=(2*u128::from(slot)+1,2*cell_den);
        let (mut before_n,mut previous_n,mut before_d,mut previous_d)=(0u128,1u128,1u128,0u128);
        while d!=0{
            b.charge(512,c)?;
            let q=n/d;let remainder=n%d;
            let numerator=q.checked_mul(previous_n).and_then(|m|m.checked_add(before_n)).ok_or("E_LIMIT: polynomial rational convergent numerator")?;
            let denominator=q.checked_mul(previous_d).and_then(|m|m.checked_add(before_d)).ok_or("E_LIMIT: polynomial rational convergent denominator")?;
            if (numerator,denominator)!=(simple_num,simple_den)&&evaluate(numerator,denominator,b)?{
                return Ok(Some((numerator,denominator)));
            }
            (before_n,previous_n,before_d,previous_d)=(previous_n,numerator,previous_d,denominator);
            (n,d)=(d,remainder);
        }
        Ok(None)
    })
}

fn bernstein_controls(p:&Polynomial,width_num:&BigInt,width_den:&BigInt,b:&mut Budget,c:&AtomicBool)->Result<Polynomial>{
    let n=degree(p);
    // Common positive factor n! * denominator^n converts every
    // Bernstein control on [0,1] to an integer of identical scale.
    let mut power:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    for j in 0..=n{
        b.charge(1024,c)?;
        power[j]=&p[j]*width_num.pow(j as u32)*width_den.pow((n-j)as u32);
    }
    let factorial=(1..=n as u32).product::<u32>();
    let mut controls:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    for i in 0..=n{for j in 0..=i{
        b.charge(512,c)?;
        controls[i]+=&power[j]*BigInt::from(binomial(i,j)*(factorial/binomial(n,j)));
    }}
    Ok(controls)
}

fn split_controls(controls:Polynomial,n:usize,b:&mut Budget,c:&AtomicBool)->Result<(Polynomial,Polynomial)>{
    // de Casteljau midpoint subdivision; shift each level by its
    // missing powers of two, preserving both positive scales.
    let mut work=controls;
    let mut left:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    let mut right:Polynomial=std::array::from_fn(|_|BigInt::from(0));
    left[0]=&work[0]<<n;right[n]=&work[n]<<n;
    for i in 1..=n{
        for j in 0..=n-i{
            b.charge(384,c)?;
            let midpoint=&work[j]+&work[j+1];work[j]=midpoint;
        }
        left[i]=&work[0]<<(n-i);right[n-i]=&work[n-i]<<(n-i);
    }
    Ok((left,right))
}

// Remove a top-level scale only when its derived polynomial is proved
// to have one strict sign on the complete candidate flight. A sample,
// a declared normal bound, or contact-end positivity alone is insufficient.
fn strict_normalizer_sign(p:Polynomial,start:&Value,end:&Value,limit:(usize,usize,usize),
    b:&mut Budget,c:&AtomicBool)->Result<Sign>{
    let (maximum_cells,maximum_depth,maximum_degree)=limit;
    let n=degree(&p);
    if n>maximum_degree{return Err("E_LIMIT: actual moving normalizer polynomial extent".into());}
    let a=cycle::rational(start)?;let z=cycle::rational(end)?;
    let width_num=BigInt::from(z.numerator)*BigInt::from(a.denominator)-BigInt::from(a.numerator)*BigInt::from(z.denominator);
    let width_den=BigInt::from(a.denominator)*BigInt::from(z.denominator);
    if width_num.sign()!=Sign::Plus{return Err("E_CLOCK: positive moving normalizer flight interval".into());}
    let sign=p[0].sign();
    if sign==Sign::NoSign{return Err("E_UNIDENTIFIED: moving contact normalizer vanishes at flight entry".into());}
    b.with_live_scope(|b|{
        b.reserve(bytes(maximum_depth+4,8192)?)?;
        let controls=bernstein_controls(&p,&width_num,&width_den,b,c)?;
        let mut pending=Vec::new();pending.try_reserve_exact(maximum_depth+2)?;
        pending.push((0,controls));
        let mut cells=0;
        while let Some((depth,controls))=pending.pop(){
            b.charge(512,c)?;
            if cells>=maximum_cells{return Err("E_LIMIT: actual moving normalizer cells".into());}
            cells+=1;
            if controls[0].sign()!=sign||controls[n].sign()!=sign{
                return Err("E_UNIDENTIFIED: moving contact normalizer vanishes or changes sign within the original flight".into());
            }
            if controls[..=n].iter().all(|v|v.sign()==sign){continue;}
            if depth>=maximum_depth{
                return Err("E_UNIDENTIFIED: cannot prove strict moving contact normalizer sign over the admitted flight".into());
            }
            let (left,right)=split_controls(controls,n,b,c)?;
            pending.push((depth+1,right));pending.push((depth+1,left));
        }
        Ok(sign)
    })
}

// A signed native geometric gap is the displacement projected onto the
// oriented unit face normal, minus the physical thickness. Lower the exact
// common face normalization without replacing the original finite geometry.
// At zero thickness the orientated volume numerator has the same sign.
// At positive thickness, squaring is lawful only while that same numerator
// is independently strictly on the positive side of the actual face.
fn geometric_normalized_polynomial(expr:&Value,preview:&Value,accel:&[f64],jerk:&[f64],
    clock:[&Value;2],origin:crate::operative::contracts::Rational,limits:[usize;2],
    isolation:(usize,usize,usize),b:&mut Budget,c:&AtomicBool)->Result<Option<Polynomial>>{
    if expr["op"]!="add"{return Ok(None);}
    let Some(rows)=expr["args"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    let projection=&rows[0];let offset=&rows[1];
    if projection["op"]!="add"||!(offset.is_number()||offset["op"]=="constant"){return Ok(None);}
    let Some(terms)=projection["args"].as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let mut operands=[(&Value::Null,&Value::Null);3];let mut normalizer=None;
    // The distributed shape below is the original lowered contact law,
    // not a synthetic proxy chosen from mesh positions or candidate clocks.
    for (i,term) in terms.iter().enumerate(){
        if term["op"]!="mul"{return Ok(None);}
        let Some(factors)=term["args"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
        if factors[0]["op"]!="div"{return Ok(None);}
        let Some(fraction)=factors[0]["args"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
        if fraction[1]["op"]!="sqrt"{return Ok(None);}
        let Some(radical)=fraction[1]["args"].as_array().filter(|v|v.len()==1)else{return Ok(None);};
        let held=super::held(&radical[0],b,c)?;
        b.charge(held,c)?;
        if let Some(first)=normalizer{
            if first!=&radical[0]{
                return Err("E_EVIDENCE: inconsistent actual face normalizer axes".into());
            }
        }else{normalizer=Some(&radical[0]);}
        operands[i]=(&fraction[0],&factors[1]);
    }
    let offset=real(if offset.is_number(){offset}else{&offset["value"]})?;
    if offset>0.{return Err("E_SCOPE: actual finite contact needs a nonnegative thickness".into());}
    let radical=normalizer.ok_or("E_INVARIANT: original complete geometric normalizer")?;
    let result=b.with_live_scope(|b|->Result<Polynomial>{
        b.reserve(32768)?;
        let mut visited=9usize;
        let mut lower=|term:&Value,depth,b:&mut Budget|rational_gap(term,preview,accel,jerk,[2,6],Some(origin),
            limits,isolation.2,depth,&mut visited,b,c);
        let norm_square=lower(radical,6,b)?;
        if strict_normalizer_sign(norm_square.numerators.clone(),clock[0],clock[1],isolation,b,c)?!=Sign::Plus{
            return Err("E_EVIDENCE: independently posed face area is not strictly positive over the original flight".into());
        }
        let mut oriented=RationalGap::sparse([],BigInt::from(1u8));
        for (area,shift) in operands{
            b.with_live_scope(|b|{
                let mut product=lower(area,5,b)?;
                product.multiply(lower(shift,4,b)?,isolation.2,b,c)?;
                oriented.add(product,false,b,c)
            })?;
        }
        if offset==0.{return Ok(oriented.numerators);}
        if strict_normalizer_sign(oriented.numerators.clone(),clock[0],clock[1],isolation,b,c)?!=Sign::Plus{
            return Err("E_UNIDENTIFIED: thick swept contact cannot use a squared root while oriented separation may change hemisphere".into());
        }
        let squared=RationalGap::new(oriented.numerators.clone(),oriented.denominator.clone());
        oriented.multiply(squared,isolation.2,b,c)?;
        let weight=dyadic_scaled(offset);
        let scale=BigInt::from(1u8)<<2148usize;
        let mut correction=norm_square;
        correction.multiply(RationalGap::sparse([(0,&weight*&weight)],scale),isolation.2,b,c)?;
        oriented.add(correction,true,b,c)?;
        Ok(oriented.numerators)
    });
    let result=match result{
        Ok(value)=>value,
        Err(error) if variable_divisor(error.as_ref())=>{
            rational_flight::Flight{preview,acceleration:accel,jerk,clock,origin,limits,partition:isolation}
                .normalized_face(radical,operands,offset,b,c)?
        },
        Err(error)=>return Err(error),
    };
    b.reserve(bytes(result.len(),1024)?)?;
    Ok(Some(result))
}

// The full original expression remains authoritative to the independently
// reopened geometry/impulse verifier; this only proposes exact clocks.
fn normalized_contact_polynomial(expr:&Value,preview:&Value,accel:&[f64],jerk:&[f64],
    clock:[&Value;2],origin:crate::operative::contracts::Rational,limits:[usize;2],
    isolation:(usize,usize,usize),b:&mut Budget,c:&AtomicBool)->Result<Polynomial>{
    let mut visited=0;
    if expr["op"]!="div"{
        // Keep the existing exactly rational/static path, including a
        // physical later crossing behind the face that only the unsquared
        // original equation can order without a full-window hemisphere.
        return match along_jets(expr,preview,accel,jerk,[2,6],Some(origin),limits,isolation.2,0,&mut visited,b,c){
            Ok(polynomial)=>Ok(polynomial),
            Err(error) if matches!(error.to_string().as_str(),
                "E_SCOPE: actual source contact normal length must be a positive rational constant"|
                "E_SCOPE: irrational normal length in admitted contact clock"|
                "E_SCOPE: automatic contact requires a nonzero fixed divisor")=>{
                if let Some(polynomial)=geometric_normalized_polynomial(expr,preview,accel,jerk,clock,origin,limits,isolation,b,c)?{
                    Ok(polynomial)
                }else if variable_divisor(error.as_ref()){
                    rational_flight::Flight{preview,acceleration:accel,jerk,clock,origin,limits,partition:isolation}
                        .numerator(expr,b,c)
                }else{Err(error)}
            },
            Err(error)=>Err(error),
        };
    }
    let p={
        let rows=expr["args"].as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: actual moving normalizer division")?;
        visited+=1;
        let sqrt=rows[1]["op"]=="sqrt";
        let denominator=if sqrt{
            visited+=1;
            let input=rows[1]["args"].as_array().filter(|v|v.len()==1).ok_or("E_SHAPE: actual squared moving normal length")?;
            &input[0]
        }else{&rows[1]};
        let d=b.with_live_scope(|b|->Result<Sign>{
            let poly=match along_jets(denominator,preview,accel,jerk,[2,6],Some(origin),limits,isolation.2,
                1+usize::from(sqrt),&mut visited,b,c){
                Ok(poly)=>poly,
                Err(error) if variable_divisor(error.as_ref())=>rational_flight::Flight{
                    preview,acceleration:accel,jerk,clock,origin,limits,partition:isolation}.numerator(denominator,b,c)?,
                Err(error)=>return Err(error),
            };
            strict_normalizer_sign(poly,clock[0],clock[1],isolation,b,c)
        })?;
        if sqrt&&d!=Sign::Plus{return Err("E_EVIDENCE: real contact normal length must be strictly positive".into());}
        let p=match along_jets(&rows[0],preview,accel,jerk,[2,6],Some(origin),limits,isolation.2,1,&mut visited,b,c){
            Ok(poly)=>poly,
            Err(error) if variable_divisor(error.as_ref())=>rational_flight::Flight{
                preview,acceleration:accel,jerk,clock,origin,limits,partition:isolation}.numerator(&rows[0],b,c)?,
            Err(error)=>return Err(error),
        };
        if d==Sign::Minus{p.map(|v|-v)}else{p}
    };
    Ok(p)
}

/// Propose only an exact strictly descending polynomial root. Certification
/// of contact and the subsequent momentum change remain separate. Bernstein
/// signs prove no earlier inward zero; a scale-free dyadic time partition
/// cannot skip a narrow earlier negative pocket or assume a touching zero.
// This is an existence and order witness, not a fabricated event key.
// Both endpoints of the open cell have opposite strict signs, and the
// exact derivative controls prove a unique inward zero. Do not equate
// exhausted rational nomination with proof that the root is irrational.
#[derive(Debug)]
struct UnresolvedInwardClock{
    lower:(BigInt,BigInt),upper:(BigInt,BigInt),
    slot:u64,depth:usize,degree:usize,visited:usize,
}
impl std::fmt::Display for UnresolvedInwardClock{
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{
        write!(f,"E_UNIDENTIFIED: certified earliest inward polynomial root in open exact interval ({}/{}, {}/{}); no admitted exact event key",
            self.lower.0,self.lower.1,self.upper.0,self.upper.1)
    }
}
impl std::error::Error for UnresolvedInwardClock{}
impl UnresolvedInwardClock{
    fn read(start:crate::operative::contracts::Rational,end:crate::operative::contracts::Rational,
        slot:u64,depth:usize,degree:usize,visited:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.charge(2048,c)?;
        let unit=BigInt::from(1u8)<<depth;
        let width=BigInt::from(end.numerator)*BigInt::from(start.denominator)
            -BigInt::from(start.numerator)*BigInt::from(end.denominator);
        let denominator=BigInt::from(start.denominator)*BigInt::from(end.denominator)*&unit;
        let origin=BigInt::from(start.numerator)*BigInt::from(end.denominator)*&unit;
        let reduce=|step:u64,b:&mut Budget|->Result<(BigInt,BigInt)>{
            let numerator=&origin+&width*BigInt::from(step);
            let common=coefficient_gcd(numerator.clone(),denominator.clone(),b,c)?;
            Ok((numerator/&common,&denominator/&common))
        };
        let lower=reduce(slot,b)?;
        let upper=reduce(slot.checked_add(1).ok_or("E_LIMIT: exact inward cell upper index")?,b)?;
        b.reserve(1024)?;
        Ok(Self{lower,upper,slot,depth,degree,visited})
    }
    fn witness(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.charge(256,c)?;b.reserve(2048)?;
        Ok(json!({"state":"certified-open-inward-root-without-admitted-exact-key",
            "lower":{"numerator":self.lower.0.to_string(),"denominator":self.lower.1.to_string()},
            "upper":{"numerator":self.upper.0.to_string(),"denominator":self.upper.1.to_string()},
            "partitionSlot":self.slot,"partitionDepth":self.depth,"gapDegree":self.degree,
            "actualIsolationCellsVisited":self.visited,"strictOppositeEndpointSigns":true,
            "strictlyInwardInOpenCell":true,"earlierSearchedCellsNonnegative":true,
            "rationalityDecided":false,"eventKey":Value::Null}))
    }
}

fn polynomial_clock(start:&Value,end:&Value,p:Polynomial,maximum_cells:usize,maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let n=degree(&p);
    if n<=2{
        let [p0,p1,p2,..]=p;
        return quadratic_clock(start,end,[p0,p1,p2],b,c);
    }
    // Partition addresses are unsigned 64-bit, not binary64. At depth
    // 63 the midpoint and all comparison products still fit u128.
    if maximum_cells==0||maximum_depth==0||maximum_depth>63{return Err("E_LIMIT: bounded exact polynomial contact isolation authority".into());}
    if !cycle::rational(start)?.compare(&cycle::rational(end)?)?.is_lt(){
        return Err("E_CLOCK: actual positive polynomial contact window".into());
    }
    let observed=b.with_live_scope(|b|{
        b.reserve(if n==3{32768}else if n<=4{49152}else{65536})?;
        if n==3{
            if let Some([constant,slope])=genuine_cubic_grazing_factor(&p,b,c)?{
                return Ok(Some(exact_interior_clock(start,end,constant,slope,b,c)?));
            }
        }else if n==4{
            if let Some(kind)=quartic_grazing(&p,b,c)?{
                return match kind{
                    QuarticGrazing::OnlyEven=>Ok(Some(None)),
                    QuarticGrazing::Remaining(equation)=>Ok(Some(quadratic_clock(start,end,equation,b,c)?)),
                };
            }
        }else{
            if n==6&&sextic_square(&p,b,c)?{return Ok(Some(None));}
        }
        if let Some(quotient)=remove_even_rational_graze(&p,b,c)?{
            return Ok(Some(polynomial_clock(start,end,quotient,maximum_cells,maximum_depth,b,c)?));
        }
        if let Some(quotient)=remove_exact_double_factor_set(&p,b,c)?{
            return Ok(Some(polynomial_clock(start,end,quotient,maximum_cells,maximum_depth,b,c)?));
        }
        let mixed=b.with_live_scope(|b|{
            b.reserve(98304)?;
            remove_mixed_even_factor_sets(&p,b,c)
        })?;
        if let Some(quotient)=mixed{
            b.reserve(8192)?;
            return Ok(Some(polynomial_clock(start,end,quotient,maximum_cells,maximum_depth,b,c)?));
        }
        Ok(None)
    })?;
    if let Some(key)=observed{
        if key.is_some(){b.reserve(1024)?;}
        return Ok(key);
    }
    let start=cycle::rational(start)?;let end=cycle::rational(end)?;
    let width_num=BigInt::from(end.numerator)*BigInt::from(start.denominator)-BigInt::from(start.numerator)*BigInt::from(end.denominator);
    let width_den=BigInt::from(start.denominator)*BigInt::from(end.denominator);
    if width_num.sign()!=Sign::Plus{return Err("E_CLOCK: actual positive polynomial contact window".into());}
    let controls=bernstein_controls(&p,&width_num,&width_den,b,c)?;
    if controls[0].sign()==Sign::Minus{return Err("E_EVIDENCE: polynomial impact search starts penetrated".into());}
    if controls[0].sign()==Sign::NoSign&&controls[1].sign()==Sign::Minus{
        return Err("E_EVIDENCE: approaching initial polynomial contact needs its own signed boundary".into());
    }
    b.reserve(bytes(maximum_depth+4,8192)?)?;
    let mut pending=Vec::new();pending.try_reserve_exact(maximum_depth+2)?;
    pending.push((0u64,0usize,controls));
    let mut visited=0;
    while let Some((slot,depth,controls))=pending.pop(){
        b.charge(512,c)?;visited+=1;
        if visited>maximum_cells{return Err("E_UNIDENTIFIED: exact polynomial impact isolation exhausted its cell grant".into());}
        let root=if controls[0].sign()==Sign::NoSign&&controls[1].sign()==Sign::Minus{Some(slot)}
            else if controls[n].sign()==Sign::NoSign&&controls[n-1].sign()==Sign::Plus
                &&controls[..n].iter().all(|v|v.sign()!=Sign::Minus){Some(slot+1)}
            else{None};
        if let Some(key)=root{
            return exact_clock_from_offset(start,end,&width_num*BigInt::from(key),&width_den<<depth,b,c);
        }
        if controls[0].sign()==Sign::Minus{return Err("E_UNIDENTIFIED: exact earlier polynomial contact was not isolated".into());}
        if controls[..=n].iter().all(|v|v.sign()!=Sign::Minus){continue;}
        let strictly_descending_zero=controls[0].sign()==Sign::Plus&&controls[n].sign()==Sign::Minus
            &&controls[..=n].windows(2).all(|pair|pair[0]>=pair[1]);
        if strictly_descending_zero&&(depth==maximum_depth||depth>=4&&depth%4==0){
            if let Some((numerator,denominator))=rational_cell_root(&p,n,slot,depth,&width_num,&width_den,b,c)?{
                return exact_clock_from_offset(start,end,&width_num*BigInt::from(numerator),&width_den*BigInt::from(denominator),b,c);
            }
        }
        if depth==maximum_depth{
            if strictly_descending_zero{
                return Err(Box::new(UnresolvedInwardClock::read(start,end,slot,depth,n,visited,b,c)?));
            }
            // Mixed or flat cells have not established an inward root;
            // exhausted isolation is not a deferable event certificate.
            return Err("E_UNIDENTIFIED: earliest polynomial impact has no verified exact key in the admitted partition".into());
        }
        let (left,right)=split_controls(controls,n,b,c)?;
        pending.push((slot*2+1,depth+1,right));pending.push((slot*2,depth+1,left));
    }
    Ok(None)
}
fn exact_interior_clock(start:&Value,end:&Value,gap:BigInt,rate:BigInt,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if gap.sign()==Sign::Minus{return Err("E_EVIDENCE: automatic contact search begins penetrated".into());}
    if rate.sign()!=Sign::Minus{return Ok(None);}
    exact_clock_from_offset(cycle::rational(start)?,cycle::rational(end)?,gap,-rate,b,c)
}
fn first_clock<'a,'b>(candidates:&'a [(Value,&'b Value)],b:&mut Budget,c:&AtomicBool)->Result<Option<(&'a Value,Vec<&'b Value>)>>{
    let mut selection:Option<(&Value,crate::operative::contracts::Rational)>=None;
    let mut active=Vec::new();b.reserve(bytes(candidates.len(),16)?)?;active.try_reserve_exact(candidates.len())?;
    for (clock,request) in candidates{
        b.charge(64,c)?;
        let rational=cycle::rational(clock)?;
        let ordering=selection.map(|(_,old)|
            (i128::from(rational.numerator)*i128::from(old.denominator)).cmp(
                &(i128::from(old.numerator)*i128::from(rational.denominator))));
        use std::cmp::Ordering::*;
        match ordering{
            None|Some(Less)=>{selection=Some((clock,rational));active.clear();active.push(*request);},
            Some(Equal)=>active.push(*request),
            Some(Greater)=>{},
        }
    }
    Ok(selection.map(|(value,_)|(value,active)))
}

fn is_unrepresentable_contact_clock(error:&(dyn std::error::Error+'static))->bool{
    error.downcast_ref::<UnresolvedInwardClock>().is_some()||matches!(error.to_string().as_str(),
        "E_UNIDENTIFIED: genuine ballistic impact clock is not exactly rational in this source profile"|
        "E_CLOCK: discovered impact numerator exceeds signed exact source range"|
        "E_CLOCK: discovered impact denominator exceeds exact source range")
}

/// A later unrepresentable event is not evidence that an earlier exact
/// candidate is unsafe. Recheck the blocked law over the *entire* earlier
/// prefix, including the boundary so tied events are never dropped. This
/// is intentionally not a fallback for exhausted proof grants or malformed
/// authority. After applying a signed earlier impact, all laws run again
/// from the actual new state and exact event clock.
fn nominate_exact_boundaries<'a>(
    authored:&[(&'a Value,&'a Value)],end:&Value,
    mut observe:impl FnMut(&Value,&Value,&mut Budget)->Result<Option<Value>>,
    b:&mut Budget,c:&AtomicBool,
)->Result<(Vec<(Value,&'a Value)>,Vec<(&'a Value,Value)>)>{
    b.reserve(bytes(authored.len(),128)?)?;
    let mut candidates=Vec::new();candidates.try_reserve_exact(authored.len())?;
    let mut deferred=Vec::new();
    for &(request,equation) in authored{
        match observe(equation,end,b){
            Ok(Some(boundary))=>{b.reserve(512)?;candidates.push((boundary,request));},
            Ok(None)=>{},
            Err(error) if is_unrepresentable_contact_clock(error.as_ref())=>{
                // The observer's scoped scratch has already been
                // released; the typed interval error survives that scope.
                b.reserve(if error.downcast_ref::<UnresolvedInwardClock>().is_some(){2048}else{512})?;
                deferred.push((request,equation,error));
            },
            Err(error)=>return Err(error),
        }
    }
    let mut excluded=Vec::new();
    if deferred.is_empty(){return Ok((candidates,excluded));}
    let Some((limit,_))=first_clock(&candidates,b,c)?else{
        return Err(deferred.swap_remove(0).2);
    };
    if limit==end{return Err(deferred.swap_remove(0).2);}
    let limit=copy(limit,b,c)?;
    for (request,equation,original_error) in deferred{
        if let Some(boundary)=observe(equation,&limit,b)?{
            b.reserve(512)?;candidates.push((boundary,request));
        }else{
            b.reserve(128)?;
            let original=if let Some(cell)=original_error.downcast_ref::<UnresolvedInwardClock>(){
                cell.witness(b,c)?
            }else{json!({"state":"unrepresentable-exact-clock","originalFailure":original_error.to_string()})};
            excluded.push((request,original));
        }
    }
    Ok((candidates,excluded))
}

fn selected_law(law:&Value,active:&[&Value],single:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if single{return copy(law,b,c);}
    b.reserve(bytes(active.len(),2048)?)?;
    if active.len()==1{
        let schema=if super::initial_impact::contact_uses_coulomb(law,active[0])?{"asterion.native-initial-coulomb-contact-impact/1"}
            else{"asterion.native-initial-frictionless-contact-impact/1"};
        return Ok(json!({"schema":schema,"constraint":active[0]["constraint"],
            "restitution":active[0]["restitution"],"maximumMomentumResidualNewtonSeconds":law["maximumMomentumResidualNewtonSeconds"],
            "maximumNormalSpeedResidualMetresPerSecond":law["maximumNormalSpeedResidualMetresPerSecond"]}));
    }
    Ok(json!({"schema":law["schema"],"contacts":active,
        "maximumMomentumResidualNewtonSeconds":law["maximumMomentumResidualNewtonSeconds"],
        "maximumNormalSpeedResidualMetresPerSecond":law["maximumNormalSpeedResidualMetresPerSecond"]}))
}
/// Derive the sole free phase gauge of a constant-force elastic orbit
/// around an independently enrolled finite barrier. This is a candidate
/// for the actual exact hybrid replay, not an alternate closure authority.
pub(super) fn elastic_orbit_seed(program:&Value,step:&Value,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    b.with_live_scope(|b|{
        b.reserve(65536)?;b.charge(256,c)?;
        let law=&step["discoverContactImpact"];
        let constraints=step["constraints"].as_array().filter(|v|v.len()==1)
            .ok_or("E_SCOPE: elastic orbit needs exactly one actual signed contact constraint")?;
        let bound=&constraints[0];
        if law["schema"]!="asterion.native-initial-frictionless-contact-impact/1"||real(&law["restitution"])?!=1.
            ||law["constraint"]!=bound["id"]||bound["kind"]!="nonnegative"||real(&bound["compliance"])?!=0.
            ||real(&step["damping"])?!=0.||optional(step,"forceExpressions").is_some()
            ||optional(step,"potentialExpression").is_some()||optional(step,"massMatrix").is_some()
            ||!super::friction::independently_admits_boundary(bound,&step["collisionGeometry"],b,c)?
            ||program["continuous"]["allowConstantForceBallisticDiscovery"]!=true{
            return Err("E_SCOPE: actual source is not a constant-force elastic orbit with one independently enrolled finite barrier".into());
        }
        let time=&step["clock"];
        let (start,duration)=cycle::clock_projection(&time["start"],&time["end"])?;
        let equation=&bound["expression"];
        let limits=[size(&program["maximumExpressionDepth"])?.min(64),size(&program["maximumExpressionNodes"])?.min(16384)];
        let mut visited=0;
        let p=along(equation,&json!({"coordinates":[0.],"velocity":[1.]}),&[0.],&[],None,limits,2,0,&mut visited,b,c)?;
        if degree(&p)!=1{return Err("E_SCOPE: exact elastic orbit requires a nonconstant affine material gap".into());}
        let origin=super::expression::State{coordinates:&[0.],velocity:&[0.],time:Some(start)};
        let (offset,gradient)=super::expression::sparse(equation,origin,program,b,c)?;
        let k=gradient.coordinates.first().filter(|_|gradient.coordinates.len()==1)
            .filter(|row|row.0==0&&row.1!=0.).ok_or("E_BINDING: actual elastic orbit coordinate and gradient")?.1;
        let contact=-offset/k;
        if !contact.is_finite()||(p[1].sign()==Sign::Plus)!=(k>0.)||
            &p[0]*(BigInt::from(1)<<1074usize)+&p[1]*dyadic_scaled(contact)!=BigInt::from(0){
            return Err("E_UNIDENTIFIED: source elastic barrier zero is not independently represented by this native coordinate".into());
        }
        let metric=super::metric::Metric::parse(step,origin,program,b,c)?;
        let force=super::metric::forces(step,origin,program,b,c)?;
        let acceleration=metric.inverse(&force,b,c)?[0];
        let apex=contact-(duration*duration/8.)*acceleration;
        if !(k*acceleration<0.)||!apex.is_finite()||apex==contact{
            return Err("E_UNIDENTIFIED: signed constant force does not bring an actual finite apex back to its barrier".into());
        }
        Ok([apex,0.])
    })
}

fn isolation_policy(continuous:&Value)->Result<Option<(usize,usize,usize)>>{
    let key=["maximumContactPolynomialDegree","maximumContactIsolationDepth","maximumContactIsolationCells"];
    let supplied=key.map(|k|optional(continuous,k).map(size).transpose());
    let [degree,depth,cells]=supplied;
    let (degree,depth,cells)=(degree?,depth?,cells?);
    let enable=match optional(continuous,"allowPolynomialContactDiscovery"){
        Some(value)=>value.as_bool().ok_or("E_TYPE: signed polynomial contact authority")?,
        None=>false,
    };
    if !enable{
        if degree.is_some()||depth.is_some()||cells.is_some(){
            return Err("E_SCOPE: contact-isolation limits alone do not grant polynomial impact discovery".into());
        }
        return Ok(None);
    }
    let degree=degree.unwrap_or(4);
    let depth=match depth{Some(v)=>v,None=>size(&continuous["maximumDepth"])?};
    let cells=match cells{Some(v)=>v,None=>size(&continuous["maximumIntervals"])?};
    if !(3..=6).contains(&degree)||!(1..=63).contains(&depth)||cells==0{
        return Err("E_LIMIT: signed exact polynomial isolation degree, depth and cell grants".into());
    }
    Ok(Some((cells,depth,degree)))
}

const EVENT_FRONTIER:&str="asterion.native-affine-impact-frontier/1";

fn zero_vector(value:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(rows)=value.as_array().filter(|v|v.len()==n)else{return Ok(false);};
    for v in rows{b.charge(8,c)?;if real(v)?!=0.{return Ok(false);}}
    Ok(true)
}
/// Read actual previously retained free-flight state without invoking the
/// producer projection again. Reconstruct the physical source endpoint,
/// replay the real entering impulse, and re-observe the entire continuous
/// path, force balance and semantic observations. A journal is transport,
/// not independent authority for a successful trajectory.
#[allow(clippy::too_many_arguments)]
fn reopen_flight(program:&Value,interval:&Value,preview:&Value,frame:&Value,
    acceleration:&[f64],jerk:&[f64],terminal:Option<&[f64]>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    use super::{continuous,expression,metric,initial_impact};
    let n=acceleration.len();
    let q0=super::vector(&preview["coordinates"],n,b)?;
    let v0=super::vector(&preview["velocity"],n,b)?;
    let q1=super::vector(&frame["state"]["coordinates"],n,b)?;
    let v1=super::vector(&frame["state"]["velocity"],n,b)?;
    let incoming=super::vector(&interval["state"]["velocity"],n,b)?;
    let time=real(&interval["time"])?;let dt=real(&interval["dt"])?;
    if frame["converged"]!=true||frame["forceVerification"]["state"]!="converged"||
        frame["coordinateUnits"]!=interval["coordinateUnits"]||
        frame["integration"]["sourceClock"]!=interval["clock"]||
        real(&frame["integration"]["startTime"])?!=time||real(&frame["integration"]["dt"])?!=dt||
        real(&frame["integration"]["endTime"])?!=time+dt||
        !frame["segmentFrames"].is_null()||!frame["integration"]["terminalContactImpact"].is_null()||
        !zero_vector(&frame["constraintGeneralizedImpulse"],n,b,c)?||
        !zero_vector(&frame["constraintVelocityChange"],n,b,c)?{
        return Err("E_BINDING: retained affine flight clock, state and impulse-free extent".into());
    }
    let count=interval["constraints"].as_array().ok_or("E_SHAPE: retained flight relation roster")?.len();
    if !zero_vector(&frame["state"]["multipliers"],count,b,c)?{
        return Err("E_BINDING: retained impulse-free flight cannot carry a normal projection load".into());
    }
    let friction=frame["state"]["frictionMultipliers"].as_array().filter(|v|v.len()==count)
        .ok_or("E_BINDING: retained actual tangent multiplier roster")?;
    for row in friction{if !zero_vector(row,2,b,c)?{return Err("E_BINDING: retained impulse-free flight cannot carry tangent load".into());}}
    let observed_impact=initial_impact::apply(interval,program,&q0,&incoming,b,c)?;
    match observed_impact{
        Some((velocity,receipt))=>{
            if velocity!=v0||receipt!=frame["integration"]["initialContactImpact"]{
                return Err("E_BINDING: retained initial physical impulse does not reopen".into());
            }
        },
        None=>if incoming!=v0||!frame["integration"]["initialContactImpact"].is_null(){
            return Err("E_BINDING: retained flight fabricated a boundary impulse".into());
        }
    }
    let affine=super::affine_time::ForceLaw::read(interval,program,n,0.,b,c)?;
    if affine.is_some()!=!jerk.is_empty(){return Err("E_INTEGRITY: restored actual force law".into());}
    for i in 0..n{
        b.charge(96,c)?;
        let v=if let Some(j)=jerk.get(i){v0[i]+dt*(acceleration[i]+0.5*dt*j)}else{v0[i]+dt*acceleration[i]};
        let q=if let Some(terminal)=terminal{
            *terminal.get(i).ok_or("E_BINDING: complete bounded event terminal geometry")?
        }else if let Some(j)=jerk.get(i){
            q0[i]+dt*(v0[i]+dt*(0.5*acceleration[i]+dt/6.*j))
        }else if interval["signedBallisticFlight"]==true{
            q0[i]+dt*v0[i]+(0.5*dt*dt)*acceleration[i]
        }else{q0[i]+dt*v};
        if !q.is_finite()||!v.is_finite()||q1[i]!=q||v1[i]!=v{
            return Err("E_BINDING: retained flight endpoint differs from original impulse-free physical construction".into());
        }
    }
    let continuous=continuous::verify(program,interval,&q0,&v0,&q1,&v1,b,c)?;
    if continuous["state"]!="proved"||continuous!=frame["continuousVerification"]{
        return Err("E_BINDING: retained continuous flight geometry and constraint proof do not reobserve".into());
    }
    let observations=super::observation::step(program,interval,&q0,&v0,&q1,&v1,b,c)?;
    if observations!=frame["integration"]["observations"]{
        return Err("E_BINDING: retained semantic flight observations do not reobserve".into());
    }
    let path=continuous::Path{previous:&q0,previous_velocity:&v0,current:&q1,current_velocity:&v1,dt,cubic:true};
    let affine_observation=if let Some(law)=&affine{law.verify(program,&path,b,c)?}else{Value::Null};
    if affine_observation!=frame["integration"]["affineTimeForceObservation"]{
        return Err("E_BINDING: retained original affine-time force proof does not reobserve".into());
    }
    let state=expression::State{coordinates:&q1,velocity:&v1,time:Some(time+dt)};
    let inertia=metric::Metric::parse(interval,state,program,b,c)?;
    let forces=metric::forces(interval,state,program,b,c)?;
    let initial=if affine.is_some(){Some(metric::forces(interval,
        expression::State{coordinates:&q0,velocity:&v0,time:Some(time)},program,b,c)?)}else{None};
    let scale=if let Some(source)=optional(interval,"forceScale"){super::vector(source,n,b)?}else{vec![1.;n]};
    let numerical= v1.iter().zip(&v0).map(|(v,old)|(v-old)/dt).collect::<Vec<_>>();
    b.reserve(bytes(n,64)?)?;
    let momentum=inertia.momentum(&numerical,b,c)?;
    let mut residual=Vec::new();residual.try_reserve_exact(n)?;let mut maximum=0f64;
    for i in 0..n{
        b.charge(64,c)?;
        let applied=initial.as_ref().map_or(forces[i],|first|0.5*first[i]+0.5*forces[i]);
        let value=momentum[i]+inertia.inertial[i]-applied;
        if !value.is_finite()||scale[i]<=0.{return Err("E_NUMERIC: retained flight force residual".into());}
        if !inertia.fixed(i){maximum=maximum.max(value.abs()/scale[i]);}
        residual.push(value);
    }
    let proof=&frame["forceVerification"];
    if maximum>real(&program["residualTolerance"])?||
        proof["evaluatedForces"]!=json!(forces)||proof["discreteBalanceResidual"]!=json!(residual)||
        proof["residualScale"]!=json!(scale)||real(&proof["maximumScaledResidual"])?!=maximum{
        return Err("E_BINDING: retained discrete physical force balance does not reobserve".into());
    }
    Ok(())
}

pub(super) fn solve(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    solve_mode(program,inputs,false,b,c)
}
/// Publish at most one new independently verified event cell per native
/// stage. Previously committed cells are reopened from original equations
/// and exact clocks, not sent back through the producer projection.
pub(super) fn stage(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=solve_mode(program,inputs,true,b,c)?;
    if result["state"]=="yielded"{return Ok(result);}
    b.reserve(1024)?;
    Ok(json!({"state":"completed","frontier":null,"solution":result}))
}
/// Read-only observation through the same actual source admission and
/// original/reopened prefix. No candidate retained state, renderer cell,
/// impulse application or replacement frontier is exported by this route.
pub(super) fn observe_algebraic_coulomb_branches(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let mut authority=copy(program,b,c)?;
        authority["operation"]=json!("constrained-step-stage");
        let digest=integration::journal_digest(&authority,inputs,b,c)?;
        let key=&inputs["frontier"];
        match solve_mode(&authority,inputs,true,b,c){
            Ok(staged)=>{
                let event=staged["frontier"]["frames"].as_array().and_then(|v|v.last())
                    .map(|v|&v["integration"]["boundedInwardEvent"]["physicalRoot"]["globalOriginalCoulombBranchAuthority"])
                    .filter(|v|!v.is_null());
                Ok(json!({"schema":"asterion.native-algebraic-coulomb-branch-readback/1",
                    "state":if event.is_some(){"proved-unique-across-all-active-coulomb-regimes"}else{"no-executed-bounded-coulomb-at-next-source-boundary"},
                    "sourceEquationDigest":digest,"originalInputFrontierCursor":key["nextSegment"],
                    "operationAdvanced":false,"authorizedImpulse":false,"branchEvidence":event}))
            },
            Err(error)=>{
                let Some(blocked)=error.downcast_ref::<bounded_event::CoulombBranchBlocked>()else{return Err(error);};
                let mut report=copy(&blocked.observation,b,c)?;
                report["sourceEquationDigest"]=json!(digest);
                report["originalInputFrontierCursor"]=copy(&key["nextSegment"],b,c)?;
                report["originalInputFrontierUnchanged"]=json!(true);
                Ok(report)
            }
        }
    })
}
fn solve_mode(program:&Value,inputs:&Value,staged_mode:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if optional(inputs,"viscousMetric").is_some()&&optional(inputs,"discoverContactImpact").is_some(){
        return Err("E_SCOPE: a discrete viscous constraint metric cannot serve as physical impact inertia".into());
    }
    let Some(law)=optional(inputs,"discoverContactImpact")else{
        let mut output=integration::step(program,inputs,b,c)?;output["segmentFrames"]=Value::Null;return Ok(output);
    };
    let coulomb_single=law["schema"]=="asterion.native-initial-coulomb-contact-impact/1";
    let coulomb_manifold=law["schema"]=="asterion.native-initial-coulomb-impact-manifold/1";
    let mixed=law["schema"]==super::initial_impact::MIXED_MANIFOLD;
    let single=coulomb_single||law["schema"]=="asterion.native-initial-frictionless-contact-impact/1";
    let multi=coulomb_manifold||mixed||law["schema"]=="asterion.native-initial-frictionless-impact-manifold/1";
    if !(single||multi)||optional(inputs,"initialContactImpact").is_some()||optional(inputs,"contactImpactBoundary").is_some()||
        optional(inputs,"potentialExpression").is_some()||!staged_mode&&optional(inputs,"frontier").is_some()||
        inputs["controlReceipts"].as_array().is_some_and(|v|!v.is_empty())||real(&inputs["damping"])?!=0.||
        inputs["trajectory"]["interpolation"]!="cubic-hermite"||program["warmStart"]==true||
        program["continuous"].is_null()||program["collision"]["allowBoundSurfaceContact"]!=true{
        return Err("E_SCOPE: automatic impact needs an enrolled nonrepeating cubic flight segment with no other dynamic control sources".into());
    }
    cycle::validate_step_clock(inputs)?;
    let clock=&inputs["clock"];
    if cycle::rational(&clock["start"])?.numerator<0{return Err("E_CLOCK: nonnegative automatic impact clock".into());}
    let requests=if single{std::slice::from_ref(law)}else{
        law["contacts"].as_array().filter(|v|v.len()>=2).map(Vec::as_slice)
            .ok_or("E_SCOPE: actual finite signed contact discovery roster")?
    };
    let constraints=inputs["constraints"].as_array().filter(|v|v.len()==requests.len())
        .ok_or("E_SCOPE: exact enrolled rigid relation catalog for automatic affine impact")?;
    if law.as_object().is_none_or(|v|v.len()!=if single{5}else{4})||
        real(&law["maximumMomentumResidualNewtonSeconds"])?<=0.||real(&law["maximumNormalSpeedResidualMetresPerSecond"])?<=0.{
        return Err("E_BINDING: actual signed automatic impact law calibration".into());
    }
    let mut staged=Vec::new();let mut ids=std::collections::BTreeSet::new();
    b.reserve(bytes(requests.len(),512)?)?;
    let mut catalog=std::collections::BTreeMap::new();
    for row in constraints{
        b.charge(64,c)?;
        let key=row["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact signed finite barrier identity")?;
        if catalog.insert(key,row).is_some(){return Err("E_BINDING: repeated signed finite barrier identity".into());}
    }

    for request in requests{
        b.charge(64,c)?;
        let id=request["constraint"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_BINDING: exact automatic impact relation identity")?;
        if !ids.insert(id)||!(0.0..=1.0).contains(&real(&request["restitution"])?)||
            (multi&&request.as_object().is_none_or(|v|v.len()!=if mixed{3}else{2})){
            return Err("E_BINDING: unique automatic impact relation and actual material restitution".into());
        }
        let bound=*catalog.get(id).ok_or("E_BINDING: actual signed affine contact relation")?;
        let coefficient=real(&bound["friction"]["coefficient"])?;
        let coulomb=super::initial_impact::contact_uses_coulomb(law,request)?;
        if bound["kind"]!="nonnegative"||real(&bound["compliance"])?!=0.||
            (coulomb&&coefficient<=0.)||(!coulomb&&coefficient!=0.)||
            !super::friction::independently_admits_boundary(bound,&inputs["collisionGeometry"],b,c)?{
            return Err("E_SCOPE: affine event needs actual independently signed finite surface relations".into());
        }
        staged.push((request,&bound["expression"]));
    }
    let state=&inputs["state"];
    let n=state["coordinates"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: affine impact start coordinate extent")?.len();
    let _=state["velocity"].as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: affine impact velocity extent")?;
    let affine_time=super::affine_time::ForceLaw::read(inputs,program,n,0.,b,c)?;
    // A nonconstant original M(q,t) is not a frozen ballistic metric.
    // The opt-in permits an exact drift nomination only; every actual cell
    // must independently prove reaction-free Euler-Lagrange balance.
    let configuration_drift=affine_time.is_none()&&optional(inputs,"massMatrix").is_some()&&
        program["continuous"]["allowConfigurationDependentContactDiscovery"]==true;
    if configuration_drift&&(constraints.iter().any(|row|
        optional(row,super::metric::NORMAL_DASHPOT).is_some()||optional(row,"prescribedCompliance").is_some())||
        inputs["signedBallisticFlight"]==true){
        return Err("E_SCOPE: configuration drift cannot mix prescribed compliance, dashpot or ballistic authority".into());
    }
    if !configuration_drift&&(optional(inputs,"forceExpressions").is_some()||optional(inputs,"massMatrix").is_some())&&
        (affine_time.is_none()||program["continuous"]["allowPolynomialContactDiscovery"]!=true){
        return Err("E_SCOPE: variable-force impact needs an independently admitted affine-time source and signed polynomial clock authority".into());
    }
    let forces=inputs["forces"].as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: affine impact source force extent")?;
    let mut ballistic=false;
    for value in forces{b.charge(4,c)?;ballistic|=real(value)?!=0.;}
    if configuration_drift{ballistic=false;}
    if ballistic&&affine_time.is_none()&&(program["continuous"]["allowConstantForceBallisticDiscovery"]!=true||
        ["coordinateUnits","forceUnits"].iter().zip(["m","N"]).any(|(key,unit)|
            inputs[*key].as_array().is_none_or(|v|v.len()!=n||v.iter().any(|value|value!=unit)))){
        return Err("E_SCOPE: exact ballistic impact needs signed constant Newton force and Cartesian metre coordinates".into());
    }
    let acceleration=if ballistic&&affine_time.is_none(){
        b.with_live_scope(|b|->Result<_>{
            let coordinates=super::vector(&state["coordinates"],n,b)?;
            let velocity=super::vector(&state["velocity"],n,b)?;
            let context=super::expression::State{coordinates:&coordinates,velocity:&velocity,time:Some(real(&inputs["time"])? )};
            let metric=super::metric::Metric::parse(inputs,context,program,b,c)?;
            let force=super::metric::forces(inputs,context,program,b,c)?;
            metric.inverse(&force,b,c)
        })?
    }else{vec![0.;n]};
    b.reserve(bytes(n,16)?)?;
    for &value in &acceleration{
        b.charge(8,c)?;
        if !value.is_finite(){return Err("E_NUMERIC: finite original ballistic acceleration".into());}
    }
    let limits=[size(&program["maximumExpressionDepth"])?.min(64),size(&program["maximumExpressionNodes"])?.min(16384)];
    let polynomial_policy=isolation_policy(&program["continuous"])?;
    let automatic=auto_features::Policy::read(program)?;
    if automatic.is_some()&&polynomial_policy.is_none(){
        return Err("E_SCOPE: original geometric feature discovery requires exact plane root isolation".into());
    }
    let allow_normalizer=optional(&program["continuous"],"allowVariableContactNormalization")
        .map(|value|value.as_bool().ok_or("E_SCOPE: typed original moving contact normalization authority"))
        .transpose()?.unwrap_or(false);
    if allow_normalizer&&polynomial_policy.is_none(){
        return Err("E_SCOPE: variable contact normalization requires signed exact polynomial isolation".into());
    }
    let admitted_events=size(&program["continuous"]["maximumIntervals"])?;
    if admitted_events==0{return Err("E_LIMIT: admitted exact impact discovery event extent".into());}
    let digest=if staged_mode{Some(integration::journal_digest(program,inputs,b,c)?)}else{None};
    let retained_frames=if let Some(saved)=optional(inputs,"frontier"){
        if !staged_mode||saved["schema"]!=EVENT_FRONTIER||
            saved["equationDigest"].as_str()!=digest.as_deref()||saved.as_object().is_none_or(|v|v.len()!=4){
            return Err("E_BINDING: native impact continuation belongs to another original window or law".into());
        }
        let rows=saved["frames"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=admitted_events)
            .ok_or("E_SHAPE: actual completed native impact prefix")?;
        if size(&saved["nextSegment"])?!=rows.len(){return Err("E_BINDING: native impact cursor differs from actual prefix".into());}
        rows.as_slice()
    }else{&[][..]};
    let mut state=copy(state,b,c)?;
    let mut cursor=copy(&clock["start"],b,c)?;
    let mut pending=copy(&Value::Null,b,c)?;
    let mut pending_features=Vec::<Value>::new();
    let retained_values=|items:[&Value;3],b:&mut Budget|->Result<u64>{
        items.into_iter().try_fold(0u64,|total,value|{
            total.checked_add(super::held(value,b,c)?).ok_or_else(||"E_LIMIT: retained native affine discovery boundary state".into())
        })
    };
    let mut retained_boundary=retained_values([&state,&cursor,&pending],b)?;
    let mut retained_feature_bytes=0;
    let mut frames:Vec<Value>=Vec::new();
    loop{
        let reopened=retained_frames.get(frames.len());
        let (result,next_boundary,outgoing_features)=b.with_live_scope(|b|->Result<(Value,Option<(Value,Value)>,Vec<Value>)>{
            b.charge(128,c)?;
            let origin=cycle::rational(&cursor)?;
            let (time,remaining)=cycle::clock_projection(&cursor,&clock["end"])?;
            // A saved prefix is not part of any child physical equation.
            // Avoid copying it into every real flight and digest.
            let fields=inputs.as_object().ok_or("E_TYPE: actual affine event step")?;
            b.reserve(bytes(fields.len(),192)?)?;
            let mut child=serde_json::Map::new();
            for (name,value) in fields{
                if name=="discoverContactImpact"||name=="frontier"{continue;}
                b.reserve(u64::try_from(name.len())?)?;
                child.insert(name.clone(),copy(value,b,c)?);
            }
            let mut interval=Value::Object(child);
            interval["state"]=copy(&state,b,c)?;
            interval["time"]=json!(time);interval["dt"]=json!(remaining);
            interval["clock"]["start"]=cursor.clone();
            if ballistic&&affine_time.is_none(){interval["signedBallisticFlight"]=json!(true);}
            if automatic.is_some(){auto_features::install(&mut interval,&pending_features,&[],None,b,c)?;}
            let current_velocity=b.with_live_scope(|b|->Result<_>{
                let q=super::vector(&state["coordinates"],n,b)?;
                let v=super::vector(&state["velocity"],n,b)?;
                if pending.is_null(){return Ok(v);}
                let mut impulse_input=copy(&interval,b,c)?;
                impulse_input["initialContactImpact"]=copy(&pending,b,c)?;
                impulse_input["contactImpactBoundary"]=cursor.clone();
                let (after,_)=super::initial_impact::apply(&impulse_input,program,&q,&v,b,c)?
                    .ok_or("E_INVARIANT: admitted current boundary lost its actual frictionless or Coulomb impulse")?;
                Ok(after)
            })?;
            // The current signed law and postimpact velocity now each have a
            // real owning value. Re-evaluate every admitted relation from this
            // new state: an earlier event can create or eliminate a later one.
            b.reserve(bytes(n,96)?.checked_add(1024).ok_or("E_LIMIT: retained affine discovery postimpact state")?)?;
            if !pending.is_null(){
                interval["initialContactImpact"]=copy(&pending,b,c)?;
                interval["contactImpactBoundary"]=cursor.clone();
            }
            // Square and cube coefficients are recomputed at every
            // actual flight restart. A force law F(t) cannot retain the
            // acceleration from the beginning of the old source window.
            let time_coefficients=if let Some(law)=&affine_time{
                let actual=b.with_live_scope(|b|->Result<_>{
                    let coordinates=super::vector(&state["coordinates"],n,b)?;
                    let context=super::expression::State{coordinates:&coordinates,velocity:&current_velocity,time:Some(time)};
                    let metric=super::metric::Metric::parse(inputs,context,program,b,c)?;
                    let force=super::metric::forces(inputs,context,program,b,c)?;
                    Ok((metric.inverse(&force,b,c)?,metric.inverse(&law.slope,b,c)?))
                })?;
                b.reserve(bytes(n,32)?)?;
                let (a,j)=actual;
                for (&a,&j) in a.iter().zip(&j){
                    b.charge(16,c)?;
                    if !a.is_finite()||!j.is_finite(){
                        return Err("E_NUMERIC: finite original acceleration and jerk of signed affine-time flight".into());
                    }
                }
                Some((a,j))
            }else{None};
            let accel=time_coefficients.as_ref().map_or(acceleration.as_slice(),|value|value.0.as_slice());
            let jerk=time_coefficients.as_ref().map_or(&[][..],|value|value.1.as_slice());
            let preview=json!({"coordinates":state["coordinates"],"velocity":current_velocity});
            let features=if let Some(policy)=&automatic{
                auto_features::nominate(&staged,&catalog,&interval,program,&preview,accel,jerk,limits,
                    polynomial_policy.ok_or("E_INVARIANT: admitted original feature plane polynomial policy")?,policy,configuration_drift,b,c)?
            }else{Vec::new()};
            let exact_nomination=if automatic.is_some(){
                b.reserve(bytes(features.len(),1024)?)?;
                let mut candidates=Vec::new();candidates.try_reserve_exact(features.len())?;
                for feature in &features{candidates.push((copy(&feature.clock,b,c)?,feature.request));}
                Ok((candidates,Vec::new()))
            }else{nominate_exact_boundaries(&staged,&clock["end"],|equation,end,b|{
                b.with_live_scope(|b|->Result<_>{
                    b.reserve(bytes(48,1024)?)?;
                    let mut visited=0;
                    let permitted=polynomial_policy.map_or(2,|(_,_,degree)|degree);
                    let polynomial=if allow_normalizer{
                        normalized_contact_polynomial(equation,&preview,accel,jerk,[&cursor,end],
                            origin,limits,polynomial_policy.ok_or("E_SCOPE: exact moving contact normalizer grant")?,b,c)?
                    }else{along_jets(equation,&preview,accel,jerk,[2,6],Some(origin),limits,permitted,0,&mut visited,b,c)?};
                    if degree(&polynomial)>permitted{
                        return Err("E_SCOPE: actual free-flight gap exceeds the signed polynomial degree".into());
                    }
                    if let Some((cells,depth,_))=polynomial_policy{polynomial_clock(&cursor,end,polynomial,cells,depth,b,c)}
                    else{
                        let [p0,p1,p2,..]=polynomial;
                        quadratic_clock(&cursor,end,[p0,p1,p2],b,c)
                    }
                })
            },b,c)};
            let mut bounded=None;
            let (candidates,past_prefix)=match exact_nomination{
                Ok(value)=>value,
                Err(error) if !configuration_drift&&is_unrepresentable_contact_clock(error.as_ref())=>{
                    let Some(policy)=bounded_event::Policy::read(&program["continuous"])?else{return Err(error);};
                    let grant=polynomial_policy.ok_or("E_SCOPE: independently granted exact inward-root isolation")?;
                    let (active,order)=if single{(vec![0],None)}else{
                        let (active,order)=bounded_event::competing_manifold(&staged,&interval,&preview,accel,jerk,limits,grant,allow_normalizer,b,c)?;
                        (active,Some(order))
                    };
                    b.reserve(bytes(active.len(),1024)?)?;
                    let requests:Vec<_>=active.iter().map(|&i|staged[i].0).collect();
                    let equations:Vec<_>=active.iter().map(|&i|staged[i].1).collect();
                    let selected=selected_law(law,&requests,single,b,c)?;
                    let mut actual=bounded_event::Event::prepare(program,&interval,&selected,&equations,&preview,
                        accel,jerk,limits,grant,policy,b,c)?;
                    if let Some(order)=order{actual.receipt["competingPhysicalRootOrder"]=order;}
                    let mut candidates=Vec::new();candidates.try_reserve_exact(requests.len())?;
                    for request in requests{candidates.push((copy(&actual.clock,b,c)?,request));}
                    bounded=Some(actual);
                    (candidates,Vec::new())
                },
                Err(error)=>return Err(error),
            };
            let next=first_clock(&candidates,b,c)?;
            if next.is_none()&&reopened.is_some(){
                return Err("E_BINDING: retained impact prefix contains a terminal or invented event cell".into());
            }
            let outgoing_features=if automatic.is_some(){
                auto_features::install(&mut interval,&pending_features,&features,next.as_ref().map(|(key,_)|*key),b,c)?
            }else{Vec::new()};
            if next.is_none()&&frames.is_empty()&&!configuration_drift{
                let mut output=integration::step(program,&interval,b,c)?;
                if automatic.is_some()&&output["converged"]!=true{
                    return Err("E_EVIDENCE: original event-free candidate did not prove whole-scene collision clearance".into());
                }
                output["segmentFrames"]=Value::Null;return Ok((output,None,Vec::new()));
            }
            let mut next_law=Value::Null;
            if let Some((boundary,active))=next{
                if frames.len()>=admitted_events{return Err("E_LIMIT: aggregate authored affine contact event count".into());}
                let (_,dt)=cycle::clock_projection(&cursor,boundary)?;
                interval["dt"]=json!(dt);
                interval["clock"]["end"]=copy(boundary,b,c)?;
                next_law=selected_law(law,&active,single,b,c)?;
            }
            let mut result=if let Some(saved)=reopened{
                if bounded.is_none()&&!saved["integration"]["boundedInwardEvent"].is_null(){
                    return Err("E_BINDING: retained exact impact substituted a bounded event receipt".into());
                }
                reopen_flight(program,&interval,&preview,saved,accel,jerk,
                    bounded.as_ref().map(|event|event.terminal.as_slice()),b,c)?;
                copy(saved,b,c)?
            }else if let Some(event)=&bounded{
                integration::event_flight(program,&interval,&event.terminal,b,c)?
            }else{integration::step(program,&interval,b,c)?};
            if let Some(event)=&mut bounded{
                event.verify_flight(&interval,&preview,&result,accel,jerk,b,c)?;
                result["integration"]["boundedInwardEvent"]=copy(&event.receipt,b,c)?;
            }
            let observed=&result["integration"]["initialContactImpact"];
            let dt=real(&interval["dt"])?;
            let converged=result["converged"]==true;
            let impact_matches=pending.is_null()||observed["actualPostImpactVelocity"]==preview["velocity"];
            let velocity_matches=result["state"]["velocity"].as_array().is_some_and(|v|v.len()==n&&
                    v.iter().zip(&current_velocity).enumerate().all(|(i,(j,x))|{
                        let expected=if let Some((a,jerk))=&time_coefficients{
                            *x+dt*(a[i]+0.5*dt*jerk[i])
                        }else{*x+dt*acceleration[i]};
                        j.as_f64()==Some(expected)
                    }));
            let impulse_free=result["constraintGeneralizedImpulse"].as_array().is_some_and(|v|v.len()==n&&v.iter().all(|j|j.as_f64()==Some(0.)));
            if !(converged&&impact_matches&&velocity_matches&&impulse_free){
                return Err(format!("E_EVIDENCE: no independently admitted impulse-free affine flight cell after the actual signed jump (converged={}, impact={}, velocity={}, impulse-free={}; discrete-force={}, continuous={}, geometry={};{})",
                    converged,impact_matches,velocity_matches,impulse_free,result["forceVerification"]["state"],
                    result["continuousVerification"]["state"],result["continuousVerification"]["geometry"]["state"],
                    super::continuous::failure_location(&result["continuousVerification"])).into());
            }
            if configuration_drift{
                // No normal/tangent projection or hidden change of
                // derivative can be included in the certified free flight.
                // Discovery uses the whole roster; the child projects only
                // installed original features in this particular flight.
                let actual_constraints=interval["constraints"].as_array()
                    .ok_or("E_SHAPE: configuration drift selected constraint roster")?.len();
                if !zero_vector(&result["constraintVelocityChange"],n,b,c)?||
                    !zero_vector(&result["state"]["multipliers"],actual_constraints,b,c)?{
                    return Err("E_EVIDENCE: configuration drift cannot carry a projection load".into());
                }
                let tangents=result["state"]["frictionMultipliers"].as_array()
                    .filter(|v|v.len()==actual_constraints).ok_or("E_SHAPE: configuration drift tangent roster")?;
                for row in tangents{if !zero_vector(row,2,b,c)?{
                    return Err("E_EVIDENCE: configuration drift cannot carry a tangent load".into());
                }}
                let proof=super::reactions::manifold::verify_configuration_drift(
                    program,&interval,&preview,&result,b,c)?;
                if reopened.is_some()&&result["integration"]["configurationDependentFreeFlight"]!=proof{
                    return Err("E_BINDING: retained configuration-dependent flight proof does not reopen".into());
                }
                let held=super::held(&proof,b,c)?;b.reserve(held)?;
                result["integration"]["configurationDependentFreeFlight"]=proof;
            }
            result["integration"]["affineDiscoveryOriginalWindow"]=copy(clock,b,c)?;
            result["integration"]["constantForceBallisticDiscovery"]=json!(ballistic&&affine_time.is_none());
            result["integration"]["affineTimeForcePolynomialDiscovery"]=json!(affine_time.is_some());
            if !pending.is_null(){
                if let Some(receipt)=frames.last().and_then(|frame|optional(&frame["integration"],"boundedInwardEvent")){
                    if receipt["executionClock"]!=cursor||receipt["representativeImpulse"]!=result["integration"]["initialContactImpact"]{
                        return Err("E_EVIDENCE: actual next flight did not apply the certified representative impulse".into());
                    }
                    result["integration"]["discoveredImpactExecutionClock"]=copy(&cursor,b,c)?;
                    result["integration"]["incomingBoundedInwardEvent"]=copy(receipt,b,c)?;
                }else{result["integration"]["discoveredImpactClock"]=copy(&cursor,b,c)?;}
            }
            if next_law.is_null(){return Ok((result,None,Vec::new()));}
            if automatic.is_some(){
                b.reserve(bytes(features.len(),1024)?)?;
                let mut actual=Vec::new();actual.try_reserve_exact(features.len())?;
                for feature in &features{
                    if feature.clock==interval["clock"]["end"]{actual.push(copy(&feature.witness,b,c)?);}
                }
                result["integration"]["independentlyReboundFiniteContactFeatures"]=Value::Array(actual);
            }
            let boundary=copy(&interval["clock"]["end"],b,c)?;
            result["integration"]["discoveredImpactSourceClock"]=copy(&interval["clock"],b,c)?;
            b.reserve(bytes(candidates.len(),1024)?)?;
            if bounded.is_some(){
                result["integration"]["affineCandidateContactClocks"]=Value::Null;
            }else{
                result["integration"]["affineCandidateContactClocks"]=json!(candidates.iter().map(|(clock,request)|
                    json!({"clock":clock,"constraint":request["constraint"]})).collect::<Vec<_>>());
            }
            if !past_prefix.is_empty(){
                b.reserve(bytes(past_prefix.len(),768)?)?;
                let mut excluded=Vec::new();excluded.try_reserve_exact(past_prefix.len())?;
                for (request,original) in &past_prefix{
                    let constraint=copy(&request["constraint"],b,c)?;
                    let prefix=copy(&interval["clock"],b,c)?;
                    let original=copy(original,b,c)?;
                    excluded.push(json!({"constraint":constraint,"checkedClosedPrefix":prefix,
                        "originalUnresolvedEvent":original,"laterRelationRecomputedFromActualPostImpactFlight":true}));
                }
                result["integration"]["independentlyExcludedImpactBeforeExactBoundary"]=Value::Array(excluded);
            }
            if boundary==clock["end"]{
                if reopened.is_some(){return Err("E_BINDING: retained impact prefix already contains the terminal cell".into());}
                // The approaching interval must retain its incoming
                // derivative. Apply the independently verified impulse at
                // that very boundary, without fabricating a future cell.
                let contact=b.with_live_scope(|b|->Result<_>{
                    let mut boundary_input=copy(&interval,b,c)?;
                    boundary_input["clock"]["start"]=copy(&boundary,b,c)?;
                    boundary_input["contactImpactBoundary"]=copy(&boundary,b,c)?;
                    boundary_input["initialContactImpact"]=next_law;
                    let exact=cycle::rational(&boundary)?;
                    boundary_input["time"]=json!(exact.numerator as f64/exact.denominator as f64);
                    let q=super::vector(&result["state"]["coordinates"],n,b)?;
                    let v=super::vector(&result["state"]["velocity"],n,b)?;
                    let (_,mut receipt)=super::initial_impact::apply(&boundary_input,program,&q,&v,b,c)?
                        .ok_or("E_INVARIANT: authorized terminal boundary lost its exact material impulse")?;
                    receipt["trajectoryStartsWithPostImpactState"]=json!(false);
                    receipt["terminalFlightBoundary"]=json!(true);
                    Ok(receipt)
                })?;
                let retained=super::held(&contact,b,c)?;b.reserve(retained)?;
                result["integration"]["terminalContactImpact"]=contact;
                return Ok((result,None,Vec::new()));
            }
            if let Some(saved)=reopened{
                let reopened_bytes=super::held(saved,b,c)?;
                b.charge(reopened_bytes,c)?;
                if *saved!=result{
                    return Err("E_BINDING: original impact root selection or boundary receipt does not reobserve".into());
                }
            }
            Ok((result,Some((boundary,next_law)),outgoing_features))
        })?;
        let result_bytes=super::held(&result,b,c)?;
        b.reserve(result_bytes.checked_add(128).ok_or("E_LIMIT: retained independently advanced flight cell")?)?;
        if let Some((next_clock,next_law))=next_boundary{
            let next_state=copy(&result["state"],b,c)?;
            let clock_and_law=super::held(&next_clock,b,c)?.checked_add(super::held(&next_law,b,c)?)
                .ok_or("E_LIMIT: actual next affine contact boundary grant")?;
            b.reserve(clock_and_law)?;
            let next_bytes=retained_values([&next_state,&next_clock,&next_law],b)?;
            let bytes=outgoing_features.iter().try_fold(0u64,|size,value|->Result<u64>{
                size.checked_add(super::held(value,b,c)?).ok_or_else(||"E_LIMIT: retained original point features".into())})?;
            b.reserve(bytes)?;
            pending_features=outgoing_features;
            b.release(retained_feature_bytes);retained_feature_bytes=bytes;
            state=next_state;cursor=next_clock;pending=next_law;
            b.release(retained_boundary);retained_boundary=next_bytes;
            frames.push(result);
            if staged_mode&&frames.len()>retained_frames.len(){
                b.reserve(4096)?;
                return Ok(json!({"state":"yielded","frontier":{"schema":EVENT_FRONTIER,
                    "equationDigest":digest.as_deref().ok_or("E_INTEGRITY: native impact journal digest")?,
                    "nextSegment":frames.len(),"frames":frames},"solution":null}));
            }
        }else{
            let impact=&result["integration"]["terminalContactImpact"];
            if frames.is_empty()&&impact.is_null(){return Ok(result);}
            // Publish the committed postimpact velocity to the next native
            // step, while rendering the independently checked incoming cell.
            let mut terminal=copy(&result,b,c)?;
            if !impact.is_null(){
                terminal["state"]["velocity"]=copy(&impact["actualPostImpactVelocity"],b,c)?;
            }
            frames.push(result);terminal["segmentFrames"]=Value::Array(frames);
            return Ok(terminal);
        }
    }
}

#[cfg(test)]
mod source_fixtures{
    use super::*;
    #[test]
    fn exact_fourth_order_grazing_does_not_mask_a_later_real_impulse()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<29);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        // (2 x - 1)^4 * (3 - 4 x): touch at 1/2 with a flat
        // normal jet, then first genuine nonzero inward speed at 3/4.
        let fourth=[3,-28,104,-192,176,-64,0].map(BigInt::from);
        assert_eq!(polynomial_clock(&start,&end,fourth,16,2,&mut b,&c)?,
            Some(json!({"numerator":3,"denominator":4})));
        // (1 - 2 x)^3 * (3 - 4 x) * (1 + x): a flat inward
        // transition cannot be factored into a later simple impact.
        let odd=[3,-19,38,-12,-40,32,0].map(BigInt::from);
        assert!(remove_even_rational_graze(&odd,&mut b,&c)?.is_none());
        assert!(polynomial_clock(&start,&end,odd,16,4,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn exact_contact_recovery_does_not_depend_on_the_midpoint_convergents_or_clock_sign()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        // Unique inward root x=1/5 in the first 1/4 of the source
        // window. The midpoint 1/8 has no 1/5 convergent.
        let p=[1,-5,1,-5,0,0,0].map(BigInt::from);
        assert_eq!(rational_cell_root(&p,3,0,2,&1.into(),&1.into(),&mut b,&c)?,Some((1,5)));
        let start=json!({"numerator":-1,"denominator":1});let end=json!({"numerator":0,"denominator":1});
        assert_eq!(polynomial_clock(&start,&end,p,16,2,&mut b,&c)?,
            Some(json!({"numerator":-4,"denominator":5})));
        let irrational=[1,0,-2,-1,0,0,0].map(BigInt::from);
        assert_eq!(rational_cell_root(&irrational,3,0,2,&1.into(),&1.into(),&mut b,&c)?,None);
        // Both open interval boundaries, including clock depth 63, are
        // exclusions, not alternative impact roots or unsigned overflow.
        let unit=1u128<<63;
        assert_eq!(simplest_cell_fraction(0,63,&mut b,&c)?,(1,unit+1));
        assert_eq!(simplest_cell_fraction((unit-1)as u64,63,&mut b,&c)?,(unit,unit+1));
        Ok(())
    }

    #[test]
    fn independently_excluded_later_irrational_candidate_cannot_block_a_real_earlier_impact(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":2,"denominator":1});
        let irrational=json!([2.,0.,-1.]);let rational=json!([1.,-1.,0.]);let tied=json!([2.,-2.,0.]);
        let a=json!({"constraint":"unrepresentable-clock"});let z=json!({"constraint":"first"});
        let y=json!({"constraint":"first-tie"});
        let coeff=|e:&Value|std::array::from_fn(|i|dyadic_scaled(e[i].as_f64().unwrap()));
        let mut observe=|e:&Value,ceiling:&Value,b:&mut Budget|quadratic_clock(&start,ceiling,coeff(e),b,&c);
        for entries in [[(&a,&irrational),(&z,&rational),(&y,&tied)],[(&y,&tied),(&z,&rational),(&a,&irrational)]]{
            let (events,excluded)=nominate_exact_boundaries(&entries,&end,&mut observe,&mut b,&c).unwrap();
            let (time,active)=first_clock(&events,&mut b,&c).unwrap().unwrap();
            assert_eq!(time,&json!({"numerator":1,"denominator":1}));
            assert_eq!(active.len(),2);
            assert!(active.contains(&&z)&&active.contains(&&y));
            assert_eq!(excluded.len(),1);assert_eq!(excluded[0].0,&a);
            assert_eq!(excluded[0].1["state"],"unrepresentable-exact-clock");
        }
        let later=json!([3.,-2.,0.]);
        let err=nominate_exact_boundaries(&[(&z,&later),(&a,&irrational)],&end,&mut observe,&mut b,&c).unwrap_err();
        assert!(is_unrepresentable_contact_clock(err.as_ref()));
    }

    #[test]
    fn strictly_inward_nonrepresentable_cubic_cell_retains_exact_bracket_and_can_exclude_an_earlier_prefix(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        // 1 - 2 t^2 - t^3 has its unique inward root between 1/2
        // and 3/4. It has no simple rational root in that cell.
        let unresolved=json!([1,0,-2,-1,0,0,0]);
        let early=json!([1,-4,0,0,0,0,0]);
        let late=json!([1,-1,0,0,0,0,0]);
        let a=json!({"constraint":"certified-unresolved"});let z=json!({"constraint":"earlier-exact"});
        let y=json!({"constraint":"too-late"});
        let coeff=|e:&Value|std::array::from_fn(|i|BigInt::from(e[i].as_i64().unwrap()));
        let mut observe=|e:&Value,ceiling:&Value,b:&mut Budget|polynomial_clock(&start,ceiling,coeff(e),64,2,b,&c);
        let error=observe(&unresolved,&end,&mut b).unwrap_err();
        let bracket=error.downcast_ref::<UnresolvedInwardClock>().expect("certified strictly inward open cell");
        let witness=bracket.witness(&mut b,&c).unwrap();
        assert_eq!(witness["lower"],json!({"numerator":"1","denominator":"2"}));
        assert_eq!(witness["upper"],json!({"numerator":"3","denominator":"4"}));
        assert!(witness["eventKey"].is_null());
        let (events,excluded)=nominate_exact_boundaries(&[(&a,&unresolved),(&z,&early)],&end,&mut observe,&mut b,&c).unwrap();
        assert_eq!(first_clock(&events,&mut b,&c).unwrap().unwrap().0,&json!({"numerator":1,"denominator":4}));
        assert_eq!(excluded.len(),1);
        assert_eq!(excluded[0].0,&a);
        assert_eq!(excluded[0].1["state"],"certified-open-inward-root-without-admitted-exact-key");
        assert!(nominate_exact_boundaries(&[(&a,&unresolved),(&y,&late)],&end,&mut observe,&mut b,&c).is_err());
        let flat=json!([1,-6,12,-8,0,0,0]); // (1-2t)^3, zero normal speed at crossing
        let error=observe(&flat,&end,&mut b).unwrap_err();
        assert!(error.downcast_ref::<UnresolvedInwardClock>().is_none());
    }

    #[test]
    fn exact_contact_clock_isolation_has_separate_signed_limits_from_numeric_geometry(){
        let policy=json!({"allowPolynomialContactDiscovery":true,"maximumDepth":24,"maximumIntervals":512,
            "maximumContactIsolationDepth":63,"maximumContactIsolationCells":96,"maximumContactPolynomialDegree":6});
        assert_eq!(isolation_policy(&policy).unwrap(),Some((96,63,6)));
        assert!(isolation_policy(&json!({"maximumContactIsolationDepth":63})).is_err());
        assert!(isolation_policy(&json!({"allowPolynomialContactDiscovery":true,"maximumIntervals":96,
            "maximumContactIsolationDepth":64})).is_err());
    }

    #[test]
    fn whole_flight_normalizer_sign_preserves_exact_contact_keys_without_crossing_a_pole()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let origin=cycle::rational(&start)?;
        let preview=json!({"coordinates":[1.],"velocity":[-2.]});
        let difference=json!({"op":"sub","args":[{"op":"time"},0.5]});
        let square=json!({"op":"mul","args":[difference,difference]});
        let normal=json!({"op":"sqrt","args":[{"op":"add","args":[1.,square]}]});
        let numerator=json!({"op":"coordinate","index":0});
        let polynomial=normalized_contact_polynomial(&json!({"op":"div","args":[numerator,normal]}),
            &preview,&[0.],&[],[&start,&end],origin,[12,64],(72,20,4),&mut b,&c)?;
        assert_eq!(polynomial_clock(&start,&end,polynomial,72,20,&mut b,&c)?,Some(json!({"numerator":1,"denominator":2})));
        let pole=json!({"op":"sqrt","args":[square]});
        assert!(normalized_contact_polynomial(&json!({"op":"div","args":[numerator,pole]}),
            &preview,&[0.],&[],[&start,&end],origin,[12,64],(72,20,4),&mut b,&c).is_err());
        let negative=json!({"op":"neg","args":[{"op":"add","args":[1.,square]}]});
        let opposite=json!({"op":"neg","args":[numerator]});
        let polynomial=normalized_contact_polynomial(&json!({"op":"div","args":[opposite,negative]}),
            &preview,&[0.],&[],[&start,&end],origin,[12,64],(72,20,4),&mut b,&c)?;
        assert_eq!(polynomial_clock(&start,&end,polynomial,72,20,&mut b,&c)?,Some(json!({"numerator":1,"denominator":2})));
        Ok(())
    }

    #[test]
    fn original_deforming_finite_triangle_orders_thick_contact_and_refuses_a_false_squared_root()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<30);
        let expr=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let constant=|v:f64|json!({"op":"constant","value":v});
        let tilt=expr("sub",vec![json!({"op":"time"}),constant(0.5)]);
        let fixture=|third_y:Value,third_z:Value|{
            let first=[[constant(0.),constant(0.),json!({"op":"coordinate","index":0})],
                [constant(1.),constant(0.),json!({"op":"coordinate","index":0})],
                [constant(0.),constant(1.),json!({"op":"coordinate","index":0})]];
            let second=[[constant(0.),constant(0.),constant(0.)],[constant(1.),constant(0.),constant(0.)],
                [constant(0.),third_y,third_z]];
            let diff=|a:&Value,z:&Value|expr("sub",vec![a.clone(),z.clone()]);
            let edge=|i:usize,j:usize|diff(&second[i][j],&second[0][j]);
            let cross=(0..3).map(|k|{
                let i=(k+1)%3;let j=(k+2)%3;
                expr("sub",vec![expr("mul",vec![edge(1,i),edge(2,j)]),expr("mul",vec![edge(1,j),edge(2,i)])])
            }).collect::<Vec<_>>();
            let norm=expr("sqrt",vec![expr("add",cross.iter().map(|v|expr("mul",vec![v.clone(),v.clone()])).collect())]);
            let normals=cross.into_iter().map(|v|expr("div",vec![v,norm.clone()])).collect::<Vec<_>>();
            let point=|face:&[[Value;3];3],k:usize|expr("add",(0..3).map(|i|
                expr("mul",vec![constant(f64::from(u8::from(i==0))),face[i][k].clone()])).collect());
            let displacement=(0..3).map(|k|expr("sub",vec![point(&first,k),point(&second,k)])).collect::<Vec<_>>();
            let source_a=json!({"component":"loaded","triangle":0});
            let source_z=json!({"component":"deforming","triangle":0});
            let offset=constant(-2.);
            let gap=expr("add",vec![expr("add",(0..3).map(|k|
                expr("mul",vec![normals[k].clone(),displacement[k].clone()])).collect()),offset.clone()]);
            let constraint=json!({"id":"actual-deforming","kind":"nonnegative","unit":"m","compliance":0.,
                "expression":gap,"friction":{"normalOffset":offset,"normalVector":normals,"relativeDisplacement":displacement,
                    "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face",
                        "first":source_a,"second":source_z,"anchors":{
                            "first":{"component":"loaded","triangle":0,"barycentric":[1.,0.,0.]},
                            "second":{"component":"deforming","triangle":0,"barycentric":[1.,0.,0.]}}}}});
            let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
                "vertices":first.iter().chain(&second).map(|position|json!({"position":position})).collect::<Vec<_>>(),
                "triangles":[{"source":source_a,"vertices":[0,1,2],"thickness":0.5},
                    {"source":source_z,"vertices":[3,4,5],"thickness":1.5}]});
            (constraint,geometry)
        };
        let (source,geometry)=fixture(constant(1.),tilt.clone());
        assert!(super::super::friction::independently_admits_boundary(&source,&geometry,&mut b,&c)?);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let origin=cycle::rational(&start)?;
        let preview=json!({"coordinates":[2.5],"velocity":[-1.]});
        let policy=(512,26,6);
        let root=|equation:&Value,state:&Value,b:&mut Budget|->Result<Option<Value>>{
            let polynomial=normalized_contact_polynomial(equation,state,&[0.],&[],[&start,&end],origin,
                [48,1024],policy,b,&c)?;
            polynomial_clock(&start,&end,polynomial,policy.0,policy.1,b,&c)
        };
        assert_eq!(root(&source["expression"],&preview,&mut b)?,Some(json!({"numerator":1,"denominator":2})));
        let wrong=json!({"coordinates":[-2.5],"velocity":[1.]});
        assert!(root(&source["expression"],&wrong,&mut b).unwrap_err().to_string().contains("change hemisphere"));
        let (collapsed,_)=fixture(tilt,constant(0.));
        assert!(root(&collapsed["expression"],&preview,&mut b).is_err());
        let later=expr("sub",vec![constant(0.75),json!({"op":"time"})]);
        let request=json!({"constraint":"actual-deforming"});let competitor=json!({"constraint":"moving-later"});
        let interval=json!({"clock":{"start":start,"end":end,"units":"s"},"damping":0.,"forces":[0.],
            "inverseMass":{"diagonal":[1.]}});
        let (index,order)=bounded_event::competing_boundary(&[(&request,&source["expression"]),(&competitor,&later)],
            &interval,&preview,&[0.],&[],[48,1024],policy,true,&mut b,&c)?;
        assert_eq!(index,0);
        assert_eq!(order["physicalRootLowerAbsolute"],json!({"numerator":"1","denominator":"2"}));
        assert_eq!(order["otherRelation"]["lowerAbsolute"],json!({"numerator":"3","denominator":"4"}));
        Ok(())
    }

    #[test]
    fn exact_earliest_event_keeps_every_tied_original_and_no_later_contact(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let start=json!({"numerator":1,"denominator":4});
        let end=json!({"numerator":3,"denominator":2});
        let t=|gap:f64,rate:f64,b:&mut Budget|
            exact_interior_clock(&start,&end,dyadic_scaled(gap),dyadic_scaled(rate),b,&c).unwrap().unwrap();
        let late=json!({"constraint":"late"});let a=json!({"constraint":"first"});let z=json!({"constraint":"simultaneous"});
        let candidates=[(t(1.,-1.,&mut b),&late),(t(0.5,-2.,&mut b),&a),(t(0.25,-1.,&mut b),&z)];
        let (selected,law)=first_clock(&candidates,&mut b,&c).unwrap().unwrap();
        assert_eq!(*selected,json!({"numerator":1,"denominator":2}));
        assert_eq!(law,vec![&a,&z]);
    }
    #[test]
    fn newly_opened_contact_after_impulse_is_not_reused_from_an_old_clock_estimate(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let a=json!({"numerator":0,"denominator":1});let limit=json!({"numerator":2,"denominator":1});
        let floor=exact_interior_clock(&a,&limit,dyadic_scaled(1.),dyadic_scaled(-2.),&mut b,&c).unwrap().unwrap();
        let ceiling_before=exact_interior_clock(&a,&limit,dyadic_scaled(0.5),dyadic_scaled(2.),&mut b,&c).unwrap();
        assert!(ceiling_before.is_none());
        let ceiling_after=exact_interior_clock(&floor,&limit,dyadic_scaled(1.5),dyadic_scaled(-1.5),&mut b,&c).unwrap().unwrap();
        assert_eq!(ceiling_after,json!({"numerator":3,"denominator":2}));
        assert!(exact_interior_clock(&floor,&limit,dyadic_scaled(0.),dyadic_scaled(1.5),&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn actual_moving_gap_keeps_exact_contact_on_a_nondyadic_source_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let start=json!({"numerator":1,"denominator":3});
        let end=json!({"numerator":3,"denominator":4});
        let origin=cycle::rational(&start).unwrap();
        let time=json!({"op":"time"});
        let scope=json!({"op":"sub","args":[{"op":"add","args":[0.25,{"op":"div","args":[1.,3.]}]},time]});
        let state=json!({"coordinates":[0.],"velocity":[0.]});
        let mut work=0;
        let p=along(&scope,&state,&[0.],&[],Some(origin),[16,128],2,0,&mut work,&mut b,&c).unwrap();
        assert_eq!([p[0].clone(),p[1].clone()],[BigInt::from(1),BigInt::from(-4)]);
        assert_eq!(polynomial_clock(&start,&end,p,128,28,&mut b,&c).unwrap(),Some(json!({"numerator":7,"denominator":12})));
        let curved=json!({"op":"mul","args":[{"op":"sub","args":[0.5,time]},{"op":"add","args":[1.,time]}]});
        work=0;
        let p=along(&curved,&state,&[0.],&[],Some(origin),[16,128],4,0,&mut work,&mut b,&c).unwrap();
        assert_eq!(polynomial_clock(&start,&end,p,128,28,&mut b,&c).unwrap(),Some(json!({"numerator":1,"denominator":2})));
        let invalid=json!({"op":"div","args":[time,{"op":"sub","args":[time,time]}]});
        work=0;
        assert!(along(&invalid,&state,&[0.],&[],Some(origin),[16,128],4,0,&mut work,&mut b,&c).is_err());
    }

    #[test]
    fn many_real_gap_operands_do_not_accumulate_retired_exact_coefficient_workspaces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<17,1<<28);
        let root=json!({"op":"add","args":vec![json!({"op":"div","args":[1.,3.]});192]});
        let state=json!({"coordinates":[0.],"velocity":[0.]});
        let mut visited=0;let prior=b.live_bytes;
        let p=along(&root,&state,&[0.],&[],None,[24,1024],4,0,&mut visited,&mut b,&c).unwrap();
        assert_eq!(p[0],BigInt::from(64));
        assert!(visited>500);
        assert!(b.live_bytes-prior<2048);
    }

    #[test]
    fn exact_actual_jerk_divisor_does_not_round_a_cubic_material_event(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let gap=json!({"op":"sub","args":[{"op":"div","args":[1.,48.]},{"op":"coordinate","index":0}]});
        let state=json!({"coordinates":[0.],"velocity":[0.]});
        let mut work=0;
        let p=along_jets(&gap,&state,&[0.],&[1.],[2,6],Some(cycle::rational(&start).unwrap()),[16,128],4,0,&mut work,&mut b,&c).unwrap();
        assert_eq!([p[0].clone(),p[3].clone()],[BigInt::from(1),BigInt::from(-8)]);
        assert_eq!(polynomial_clock(&start,&end,p,128,24,&mut b,&c).unwrap(),Some(json!({"numerator":1,"denominator":2})));
    }

    #[test]
    fn exact_polynomial_contact_detects_the_first_inward_root_even_if_both_outer_gaps_are_positive(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let start=json!({"numerator":1,"denominator":3});
        let end=json!({"numerator":4,"denominator":3});
        let hit=json!({"numerator":7,"denominator":12});
        let term=json!({"op":"mul","args":[
            {"op":"sub","args":[0.25,{"op":"coordinate","index":0}]},
            {"op":"sub","args":[0.75,{"op":"coordinate","index":0}]},
            {"op":"add","args":[1.,{"op":"coordinate","index":0}]}]});
        let state=json!({"coordinates":[0.],"velocity":[1.]});
        let mut visited=0;let p=along(&term,&state,&[0.],&[],None,[16,128],4,0,&mut visited,&mut b,&c).unwrap();
        assert_eq!(polynomial_clock(&start,&end,p,128,28,&mut b,&c).unwrap(),Some(hit));
        let one_third=[1.,-3.,1.,-3.,0.,0.,0.].map(dyadic_scaled); // (1-3u)*(1+u^2)
        assert_eq!(polynomial_clock(&start,&end,one_third,128,28,&mut b,&c).unwrap(),
            Some(json!({"numerator":2,"denominator":3})));
        let only_terminal=[1.,-1.,0.,1.,-1.,0.,0.].map(dyadic_scaled); // (1-u)*(1+u^3)
        assert_eq!(polynomial_clock(&start,&end,only_terminal,128,28,&mut b,&c).unwrap(),Some(end.clone()));
        let positive=[1.,0.,0.,1.,0.,0.,0.].map(dyadic_scaled);
        assert_eq!(polynomial_clock(&start,&end,positive,128,28,&mut b,&c).unwrap(),None);
        let irrational=[0.125,0.125,-1.,-1.,0.,0.,0.].map(dyadic_scaled);
        assert!(polynomial_clock(&start,&end,irrational,128,20,&mut b,&c).is_err());
        let limited=[0.1875,-0.8125,0.,1.,0.,0.,0.].map(dyadic_scaled);
        assert!(polynomial_clock(&start,&end,limited,1,28,&mut b,&c).is_err());
    }

    #[test]
    fn certified_polynomial_search_distinguishes_an_earlier_graze_and_resolves_deep_exact_clocks(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        // (3t-1)^2 (3-4t): zero at 1/3 does not incur an impulse.
        let grazes_first=[3.,-22.,51.,-36.,0.,0.,0.].map(dyadic_scaled);
        assert_eq!(polynomial_clock(&start,&end,grazes_first,128,18,&mut b,&c).unwrap(),
            Some(json!({"numerator":3,"denominator":4})));
        // (1 - 2^60 t) (1 + t^2): the exact inward root is very
        // early, and the unrelated quadratic has no real zeros.
        let scale=(1u64<<60)as f64;
        let deeply_early=[1.,-scale,1.,-scale,0.,0.,0.].map(dyadic_scaled);
        assert!(polynomial_clock(&start,&end,deeply_early.clone(),128,52,&mut b,&c).is_err());
        assert_eq!(polynomial_clock(&start,&end,deeply_early,128,63,&mut b,&c).unwrap(),
            Some(json!({"numerator":1,"denominator":1u64<<60})));
    }

    #[test]
    fn quartic_gap_skips_verified_even_grazes_without_missing_the_first_simple_entry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        // (3t-1)^2 (3-4t)(1+t): the earlier double root is genuine.
        let first=[3.,-19.,29.,15.,-36.,0.,0.].map(dyadic_scaled);
        assert_eq!(polynomial_clock(&start,&end,first,128,18,&mut b,&c).unwrap(),
            Some(json!({"numerator":3,"denominator":4})));
        // (2t^2-1)^2 has an irrational grazing root, but no entry.
        let square=[1.,0.,-4.,0.,4.,0.,0.].map(dyadic_scaled);
        assert_eq!(polynomial_clock(&start,&end,square,128,18,&mut b,&c).unwrap(),None);
        let negative=[-1.,0.,4.,0.,-4.,0.,0.].map(dyadic_scaled);
        assert!(polynomial_clock(&start,&end,negative,128,18,&mut b,&c).is_err());
    }

    #[test]
    fn exact_sextic_rebinds_squared_cubic_flight_and_never_rounds_the_material_root(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<28);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let q=json!({"op":"coordinate","index":0});
        let equation=json!({"op":"sub","args":[0.015625,{"op":"mul","args":[q,q]}]});
        let state=json!({"coordinates":[0.],"velocity":[0.]});
        let mut visited=0;
        let signed=along(&equation,&state,&[0.],&[1.],None,[16,128],6,0,&mut visited,&mut b,&c).unwrap();
        assert_eq!(degree(&signed),6);
        assert_eq!(polynomial_clock(&start,&end,signed,128,28,&mut b,&c).unwrap(),
            Some(json!({"numerator":1,"denominator":2})));
        visited=0;
        assert!(along(&equation,&state,&[0.],&[1.],None,[16,128],4,0,&mut visited,&mut b,&c).is_err());
        let irrational=[0.5,0.,0.,0.,0.,0.,-1.].map(dyadic_scaled);
        assert!(polynomial_clock(&start,&end,irrational,128,24,&mut b,&c).is_err());
        // (3t-1)^2 (3-4t)(1+t^3) has an earlier rational non-dyadic graze.
        let two_events=[3.,-22.,51.,-33.,-22.,51.,-36.].map(dyadic_scaled);
        assert_eq!(polynomial_clock(&start,&end,two_events,128,28,&mut b,&c).unwrap(),
            Some(json!({"numerator":3,"denominator":4})));
        let square=[1.,2.,1.,-4.,-4.,0.,4.].map(dyadic_scaled); // (1+t-2t^3)^2
        assert_eq!(polynomial_clock(&start,&end,square,128,24,&mut b,&c).unwrap(),None);
        let negative=[-1.,-2.,-1.,4.,4.,0.,-4.].map(dyadic_scaled);
        assert!(polynomial_clock(&start,&end,negative,128,24,&mut b,&c).is_err());
    }

    #[test]
    fn mixed_exact_multiplicities_remove_grazes_but_never_turn_flat_crossings_into_impulses(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<29);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":1});
        let make=|inputs:&[(i64,i64)],b:&mut Budget|->Result<Polynomial>{
            let mut product=std::array::from_fn(|i|BigInt::from(u8::from(i==0)));
            for &(constant,slope) in inputs{
                let next=[constant,slope,0,0,0,0,0].map(BigInt::from);
                product=polynomial_product(&product,&next,b,&c)?.ok_or("fixture exact source polynomial")?;
            }
            Ok(product)
        };
        let triple=(3,-4);let graze=(1,-4);let simple=(1,-2);
        let original=make(&[graze,graze,simple,triple,triple,triple],&mut b).unwrap();
        let wanted=make(&[simple,triple,triple,triple],&mut b).unwrap();
        let reduced=remove_mixed_even_factor_sets(&original,&mut b,&c).unwrap().unwrap();
        assert_eq!(reduced,wanted);
        let first=polynomial_clock(&a,&z,original,1024,24,&mut b,&c).unwrap().unwrap();
        assert_eq!(first,json!({"numerator":1,"denominator":2}));
        let even=(1,-8);let flat=(1,-4);
        let blocked=make(&[even,even,flat,flat,flat,simple],&mut b).unwrap();
        let kept=remove_mixed_even_factor_sets(&blocked,&mut b,&c).unwrap().unwrap();
        assert_eq!(kept,make(&[flat,flat,flat,simple],&mut b).unwrap());
        assert!(polynomial_clock(&a,&z,blocked,1024,24,&mut b,&c).is_err());
    }

    #[test]
    fn independently_removes_multiple_irrational_grazes_without_skipping_simple_inward_contact(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<29);
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        // (2t² - 1)² (3 - 4t)(1 + t) touches at sqrt(1/2) before
        // the actual strictly inward 3/4 event.
        let p=[3.,-1.,-16.,4.,28.,-4.,-16.].map(dyadic_scaled);
        let quotient=remove_exact_double_factor_set(&p,&mut b,&c).unwrap().unwrap();
        assert_eq!(&quotient[..3],&[BigInt::from(3),BigInt::from(-1),BigInt::from(-4)]);
        assert_eq!(polynomial_clock(&start,&end,p,128,28,&mut b,&c).unwrap(),Some(json!({"numerator":3,"denominator":4})));
        // (2t² - 1)³ has genuine odd crossings with zero instantaneous
        // derivative. Do not turn them into simple impact candidates.
        let cubic_multiplicity=[-1.,0.,6.,0.,-12.,0.,8.].map(dyadic_scaled);
        assert!(remove_exact_double_factor_set(&cubic_multiplicity,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn actual_ballistic_quadratic_uses_the_descending_root_and_never_rounds_irrational_contact(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let start=json!({"numerator":0,"denominator":1});
        let end=json!({"numerator":1,"denominator":1});
        let root=json!({"numerator":1,"denominator":2});
        assert_eq!(quadratic_clock(&start,&end,[0.25,0.,-1.].map(dyadic_scaled),&mut b,&c).unwrap(),Some(root.clone()));
        assert_eq!(quadratic_clock(&start,&end,[0.75,-2.,1.].map(dyadic_scaled),&mut b,&c).unwrap(),Some(root));
        assert!(quadratic_clock(&start,&end,[0.5,0.,-1.].map(dyadic_scaled),&mut b,&c).is_err());
        assert!(quadratic_clock(&start,&end,[2.,0.,-1.].map(dyadic_scaled),&mut b,&c).unwrap().is_none());
    }

}
