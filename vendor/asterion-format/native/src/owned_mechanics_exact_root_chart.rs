//! Exact first-order rational chart of the original finite-face equation
//! at jointly certified, representable body coordinates. Truncation here
//! is analytic differentiation at a point, never a finite-difference probe
//! or a replacement for the signed moving flight polynomial.
use super::*;

pub(super) fn jet(expr:&Value,q:&[f64],axis:Option<usize>,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<RationalGap>{
    fn node(expr:&Value,q:&[f64],axis:Option<usize>,limits:[usize;2],depth:usize,seen:&mut usize,b:&mut Budget,c:&AtomicBool)
        ->Result<RationalGap>{
        let result=b.with_live_scope(|b|{
            *seen=seen.checked_add(1).ok_or("E_LIMIT: exact impact derivative expression extent")?;
            if depth>limits[0]||*seen>limits[1]{return Err("E_LIMIT: exact impact derivative expression grant".into());}
            b.reserve(32768)?;b.charge(896,c)?;
            let scale=||BigInt::from(1u8)<<1074usize;
            if expr.is_number()||expr["op"]=="constant"{
                let value=real(if expr.is_number(){expr}else{&expr["value"]})?;
                let mut out=RationalGap::sparse([(0,dyadic_scaled(value))],scale());
                out.normalize(b,c)?;
                return Ok(out);
            }
            if expr["op"]=="coordinate"{
                let i=size(&expr["index"])?;
                let position=*q.get(i).ok_or("E_BINDING: physical root contact derivative coordinate")?;
                let one=if axis==Some(i){scale()}else{BigInt::from(0u8)};
                let mut out=RationalGap::sparse([(0,dyadic_scaled(position)),(1,one)],scale());
                out.normalize(b,c)?;
                return Ok(out);
            }
            let op=expr["op"].as_str().ok_or("E_TYPE: physical root original contact derivative")?;
            let args=expr["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: physical root contact operands")?;
            let mut read=|input:&Value,b:&mut Budget|node(input,q,axis,limits,depth+1,seen,b,c);
            let mut a=read(&args[0],b)?;
            match op{
                "neg" if args.len()==1=>a.numerators=a.numerators.map(|v|-v),
                "sqrt" if args.len()==1=>{
                    let mut r=RationalGap::sparse([(0,a.numerators[0].clone())],a.denominator.clone());
                    r.normalize(b,c)?;
                    r.sqrt(b,c)?;
                    let root=&r.numerators[0];
                    let denom=&a.denominator*2u8*root;
                    a=RationalGap::sparse([(0,root*&denom),(1,&a.numerators[1]*&r.denominator*&r.denominator)],
                        &r.denominator*&denom);
                    a.normalize(b,c)?;
                }
                "sub"|"div" if args.len()==2=>b.with_live_scope(|b|{
                    let z=read(&args[1],b)?;
                    if op=="sub"{return a.add(z,true,b,c);}
                    if z.numerators[0].sign()==Sign::NoSign{return Err("E_EVIDENCE: exact active-normal denominator vanishes".into());}
                    let a0=&a.numerators[0];let a1=&a.numerators[1];
                    let z0=&z.numerators[0];let z1=&z.numerators[1];
                    a=RationalGap::sparse([(0,a0*&z.denominator*z0),(1,(a1*z0-a0*z1)*&z.denominator)],&a.denominator*z0*z0);
                    a.normalize(b,c)
                })?,
                "add"|"mul"=>for source in &args[1..]{
                    b.with_live_scope(|b|{
                        let z=read(source,b)?;
                        if op=="add"{return a.add(z,false,b,c);}
                        let a0=&a.numerators[0];let a1=&a.numerators[1];
                        let z0=&z.numerators[0];let z1=&z.numerators[1];
                        a=RationalGap::sparse([(0,a0*z0),(1,a1*z0+a0*z1)],&a.denominator*&z.denominator);
                        a.normalize(b,c)
                    })?;
                },
                _=>return Err("E_SCOPE: original event expression has no exact first-order phase chart".into()),
            }
            Ok(a)
        })?;
        b.reserve(result.retained_bytes()?)?;
        Ok(result)
    }
    node(expr,q,axis,limits,0,&mut 0,b,c)
}

/// A bounded binary64 nomination has no authority of its own. Subtract the
/// proposed exact wire coordinate from the actual time polynomial and prove
/// that result vanishes at the unique independently isolated physical root.
/// This also accepts a nonminimal flight polynomial (e.g. a deformed face's
/// oriented numerator carrying extra geometric factors) without treating its
/// nonzero equational factors as part of the Cartesian coordinate.
pub(super) fn coordinate(position:f64,velocity:f64,accel:f64,jerk:f64,p:&Polynomial,
    bracket:&(Fraction,Fraction),origin:&Fraction,q:Range,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let exact=match exact_contact_coordinate(position,velocity,accel,jerk,p,b,c){
        Ok(value)=>return Ok(value),
        Err(error) if matches!(error.to_string().as_str(),
            "E_SCOPE: exact finite configuration needs an isolated linear, quadratic or cubic gap"|
            "E_UNIDENTIFIED: actual finite contact geometry retains nonconstant coordinate at the physical root")=>error,
        Err(error)=>return Err(error),
    };
    if !q.defined{return Err(exact);}
    b.with_live_scope(|b|{
        b.reserve(65536)?;
        let center=q.low+0.5*(q.high-q.low);
        let magnitude=q.low.abs().max(q.high.abs());
        let exponent=if magnitude>0.{libm::floor(libm::log2(magnitude)) as i32}else{0};
        let lower=exponent.saturating_sub(52).max(-1074);
        let mut tried=std::collections::BTreeSet::new();
        let base=RationalGap::sparse([(0,dyadic_scaled(position)*6u8),(1,dyadic_scaled(velocity)*6u8),
            (2,dyadic_scaled(accel)*3u8),(3,dyadic_scaled(jerk))],(BigInt::from(1u8)<<1074usize)*6u8);
        let mut prove=|candidate:f64,b:&mut Budget|->Result<bool>{
            b.charge(64,c)?;
            if !candidate.is_finite()||candidate<q.low||candidate>q.high||!tried.insert(candidate.to_bits()){
                return Ok(false);
            }
            let mut coordinate=base.numerators.clone();
            coordinate[0]-=dyadic_scaled(candidate)*6u8;
            // An identically constant coordinate has already been found by
            // direct reduction, but is also trivially valid for high degree.
            if coordinate.iter().all(|v|v.sign()==Sign::NoSign){return Ok(true);}
            same_physical_root(p,&coordinate,bracket,bracket,origin,b,c)
        };
        if prove(0.,b)?{return Ok(0.);}
        for e in (lower..=exponent.min(1023)).rev(){
            b.charge(32,c)?;
            let bits=if e< -1022{1u64<<((e+1074) as u32)}else{((e+1023) as u64)<<52};
            let grid=f64::from_bits(bits);
            for value in [center,q.low,q.high]{
                let candidate=(value/grid).round()*grid;
                if prove(candidate,b)?{return Ok(candidate);}
            }
        }
        Err(exact)
    })
}
