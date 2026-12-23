//! Operative interpolation of authorized conventional motion key windows.
//! Ordinary sample math is native; exact rational request clocks are compared
//! to the original binary32 (dyadic) seconds before numerical evaluation.
use super::{finite,portable};
use crate::{owned_inference::Budget,operative::contracts::Rational,Result};
use num_bigint::BigUint;
use serde_json::Value;
use std::{cmp::Ordering,sync::atomic::AtomicBool};

fn request_clock(value:&Value)->Result<Rational>{
    let r=Rational::new(value["numerator"].as_i64().ok_or("E_CLOCK: exact source sample time numerator")?,
        value["denominator"].as_u64().ok_or("E_CLOCK: exact source sample time denominator")?)?;
    if r.numerator<0||value["numerator"].as_i64()!=Some(r.numerator)||value["denominator"].as_u64()!=Some(r.denominator){
        return Err("E_CLOCK: requested original phase time must be nonnegative and reduced".into());
    }
    Ok(r)
}
fn cmp(a:Rational,z:Rational)->Ordering{
    (i128::from(a.numerator)*i128::from(z.denominator)).cmp(&(i128::from(z.numerator)*i128::from(a.denominator)))
}
pub(super) fn requested(value:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Rational>>{
    if value.is_null(){return Ok(Vec::new());}
    let times=value.as_array().filter(|v|!v.is_empty()&&v.len()<=maximum).ok_or("E_LIMIT: actual requested source motion clock")?;
    b.reserve(u64::try_from(times.len())?.checked_mul(128).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: exact prepared sample clock roster")?)?;
    let mut list=Vec::with_capacity(times.len());let mut prior=None;
    for phase in times{
        b.charge(16,c)?;
        let r=request_clock(phase)?;
        if prior.is_some_and(|before|cmp(before,r)!=Ordering::Less){
            return Err("E_CLOCK: exact temporal sample request must be strictly increasing".into());
        }
        prior=Some(r);list.push(r);
    }
    Ok(list)
}
fn dyadic_clock(t:f32,r:Rational)->Result<Ordering>{
    if !t.is_finite()||t<0.{return Err("E_CLOCK: finite actual conventional key seconds".into());}
    let bits=t.to_bits();let exponent=((bits>>23)&255)as i32;
    let mantissa=bits&0x7fffff|if exponent==0{0}else{1<<23};
    let power=if exponent==0{-149}else{exponent-150};
    let left=BigUint::from(mantissa)*BigUint::from(r.denominator);
    let right=BigUint::from(u64::try_from(r.numerator)?);
    Ok(if power>=0{(left<<(power as usize)).cmp(&right)}
       else{left.cmp(&(right<<((-power)as usize)))})
}
fn key_value<'a>(values:&'a[Value],i:usize,scheme:i64,which:usize,width:usize)->Result<&'a[Value]>{
    let ordinal=if scheme==2{i.checked_mul(3).and_then(|k|k.checked_add(which)).ok_or("E_LIMIT: original cubic tangent ordinal")?}else{i};
    values.get(ordinal).and_then(Value::as_array).filter(|v|v.len()==width).map(Vec::as_slice)
        .ok_or_else(||"E_SHAPE: actual source timeline sample width".into())
}
fn normalize(value:&mut[f64],rate:&mut[f64])->Result<()>{
    let magnitude=value.iter().fold(0f64,|a,&x|a.hypot(x));
    if !magnitude.is_finite()||magnitude<=1.0e-12{return Err("E_EVIDENCE: original quaternion is unresolved at the requested time".into());}
    for x in value.iter_mut(){*x/=magnitude;}
    let radial=value.iter().zip(rate.iter()).map(|(x,y)|x*y).sum::<f64>();
    for (i,x) in rate.iter_mut().enumerate(){*x=(*x-value[i]*radial)/magnitude;}
    Ok(())
}
fn segment(times:&[Value],values:&[Value],i:usize,u:f64,width:usize,scheme:i64,rotation:bool,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<f64>,Vec<f64>)>{
    b.charge(u64::try_from(width)?.saturating_mul(256).saturating_add(104),c)?;
    let h=finite(&times[i+1])?-finite(&times[i])?;
    if h<=0.||!h.is_finite()||!u.is_finite()||!(0. ..=1.).contains(&u){return Err("E_CLOCK: actual original positive key interval".into());}
    let a=key_value(values,i,scheme,1,width)?;
    let z=key_value(values,i+1,scheme,1,width)?;
    let mut out=vec![0.;width];let mut rate=vec![0.;width];
    if scheme==0{
        for (x,value) in out.iter_mut().zip(a){*x=finite(value)?;}
    }else if scheme==2{
        let outgoing=key_value(values,i,scheme,2,width)?;let incoming=key_value(values,i+1,scheme,0,width)?;
        let v=u*u;let w=v*u;
        for j in 0..width{
            let (a,z,x,y)=(finite(&a[j])?,finite(&z[j])?,finite(&outgoing[j])?,finite(&incoming[j])?);
            out[j]=(2.*w-3.*v+1.)*a+(w-2.*v+u)*h*x+(-2.*w+3.*v)*z+(w-v)*h*y;
            rate[j]=(6.*v-6.*u)*(a-z)/h+(3.*v-4.*u+1.)*x+(3.*v-2.*u)*y;
        }
    }else if rotation{
        let mut first=a.iter().map(finite).collect::<Result<Vec<_>>>()?;
        let mut second=z.iter().map(finite).collect::<Result<Vec<_>>>()?;
        normalize(&mut first,&mut rate)?;normalize(&mut second,&mut rate)?;
        let dot=first.iter().zip(&second).map(|(a,z)|a*z).sum::<f64>().clamp(-1.,1.);
        let angle=libm::acos(dot.abs());let sine=libm::sin(angle);let sign=if dot<0.{-1.}else{1.};
        for j in 0..width{
            let (a,z)=(first[j],second[j]*sign);
            if sine>1.0e-6{
                out[j]=(libm::sin((1.-u)*angle)*a+libm::sin(u*angle)*z)/sine;
                rate[j]=angle*(-libm::cos((1.-u)*angle)*a+libm::cos(u*angle)*z)/(sine*h);
            }else{
                out[j]=(1.-u)*a+u*z;rate[j]=(z-a)/h;
            }
        }
    }else{
        for j in 0..width{
            let (a,z)=(finite(&a[j])?,finite(&z[j])?);
            out[j]=(1.-u)*a+u*z;rate[j]=(z-a)/h;
        }
    }
    if rotation{normalize(&mut out,&mut rate)?;}
    Ok((out,rate))
}
pub(super) struct Phase{pub value:Vec<f64>,pub incoming:Option<Vec<f64>>,pub outgoing:Option<Vec<f64>>}
fn align_quaternion(value:&[f64],phase:Vec<f64>,mut rate:Vec<f64>)->Vec<f64>{
    if value.iter().zip(phase).map(|(a,z)|*a*z).sum::<f64>()<0.{for x in &mut rate{*x= -*x;}}
    rate
}
pub(super) fn sample(times:&[Value],values:&[Value],from:usize,end:usize,t:Rational,width:usize,scheme:i64,rotation:bool,
                     b:&mut Budget,c:&AtomicBool)->Result<Option<Phase>>{
    let key=|index:usize|->Result<f32>{portable(finite(&times[index])?)};
    let(mut lo,mut hi)=(from,end);
    while lo<hi{
        b.charge(256,c)?;
        let mid=lo+(hi-lo)/2;
        if dyadic_clock(key(mid)?,t)?==Ordering::Less{lo=mid+1;}else{hi=mid;}
    }
    if lo==end{return Ok(None);}
    if dyadic_clock(key(lo)?,t)?==Ordering::Equal{
        let raw=key_value(values,lo,scheme,1,width)?;
        let mut value=raw.iter().map(finite).collect::<Result<Vec<_>>>()?;
        let mut scratch=vec![0.;width];
        if rotation{normalize(&mut value,&mut scratch)?;}
        let mut incoming=None;let mut outgoing=None;
        if lo>from{
            let prior=key_value(values,lo-1,scheme,1,width)?;
            if scheme!=0||prior==raw{
                let (phase,rate)=segment(times,values,lo-1,1.,width,scheme,rotation,b,c)?;
                incoming=Some(if rotation{align_quaternion(&value,phase,rate)}else{rate});
            }
        }
        if lo+1<end{
            let (phase,rate)=segment(times,values,lo,0.,width,scheme,rotation,b,c)?;
            outgoing=Some(if rotation{align_quaternion(&value,phase,rate)}else{rate});
        }
        return Ok(Some(Phase{value,incoming,outgoing}));
    }
    if lo==from{return Ok(None);}
    // Exact comparison proved strict enclosure. Reject arithmetic collapse
    // rather than confusing an interior sample with a discontinuity.
    let represent=t.numerator as f64/t.denominator as f64;
    let a=finite(&times[lo-1])?;let z=finite(&times[lo])?;
    let fraction=(represent-a)/(z-a);
    if !(0.<fraction&&fraction<1.){return Err("E_UNIDENTIFIED: rational sample projection collapses against an original key".into());}
    let (value,rate)=segment(times,values,lo-1,fraction,width,scheme,rotation,b,c)?;
    Ok(Some(Phase{value,incoming:Some(rate.clone()),outgoing:Some(rate)}))
}
