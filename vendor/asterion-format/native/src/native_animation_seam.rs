//! A deliberate editorial overlap on an already rendered E04 shot. This
//! is not a new learned head, a motion estimator, or a quality judgment.
//! Consume one bounded pixel range in two exact simultaneous decoded RGBA
//! samples. Never take an external transform, a guessed rate, or a duration
//! inferred from the amount of data the host happened to send.
use super::*;
use sha2::Digest as _;

pub(super) fn bytes(q:&Value,w:usize,h:usize)->Result<usize>{
    let first=usize::try_from(q["first"].as_u64().ok_or("E_RANGE: repeat start")?)?;
    let pixels=positive(&q["pixels"])?;
    let area=product(&[w,h])?;
    if first>=area||pixels>area-first||q["width"]!=w||q["height"]!=h{
        return Err("E_SHAPE: repeat page outside learned grid".into())
    }
    product(&[pixels,4])
}
fn weight(n:usize,span:usize,at:usize)->Result<f64>{
    if n<7||n>i32::MAX as usize||span<3||span>(n-1)/2||at>=span{
        return Err("E_CLOCK: one untouched picture and at least three overlap samples required".into())
    }
    let t=at as f64/(span-1)as f64;
    // C² endpoints, even when the two appearances are far apart.
    Ok((t*t*t*(10.+t*(6.*t-15.))).clamp(0.,1.))
}
fn light(i:usize)->f64{
    let t=i as f64/255.;
    if t<=0.04045{t/12.92}else{libm::pow((t+0.055)/1.055,2.4)}
}
fn display(value:f64)->u8{
    let t=value.clamp(0.,1.);
    let y=if t<=0.0031308{12.92*t}else{1.055*libm::pow(t,1./2.4)-0.055};
    (y*255.).round().clamp(0.,255.) as u8
}
fn dissolve(tail:&mut [u8],head:&[u8],v:f64,decode:&[f64;256]){
    if v==0.{return}
    if v==1.{tail.copy_from_slice(head);return}
    for (a,b) in tail.chunks_exact_mut(4).zip(head.chunks_exact(4)){
        let old=(1.-v)*a[3]as f64;
        let new=v*b[3]as f64;
        let alpha=old+new;
        a[3]=alpha.round() as u8;
        for d in 0..3{
            a[d]=if a[3]==0{0}else{
                display((decode[a[d]as usize]*old+decode[b[d]as usize]*new)/alpha)
            }
        }
    }
}
pub(super) fn page(q:&Value,len:usize,mut result:Value,b:&mut Budget<'_>)->Result<Value>{
    let scope=operative::field(q,"binding")?;
    if scope.len()!=64||!scope.bytes().all(|c|c.is_ascii_hexdigit()&&!c.is_ascii_uppercase()){
        return Err("E_BINDING: E04 repeat source".into())
    }
    let at=usize::try_from(q["step"].as_u64().ok_or("E_CLOCK: overlap step")?)?;
    let v=weight(positive(&q["duration"])?,positive(&q["overlap"])?,at)?;
    b.charge((len as u64).checked_mul(192).and_then(|x|x.checked_add(65536))
        .ok_or("E_LIMIT: repeat page work")?,0)?;
    b.check()?;
    let decode:[f64;256]=std::array::from_fn(light);
    let mut tail=super::super::canvas::bytes(operative::field(q,"tail")?,len)?;
    let head=super::super::canvas::bytes(operative::field(q,"head")?,len)?;
    result["tail"]=json!(encode(&Sha256::digest(&tail)));
    result["head"]=json!(encode(&Sha256::digest(&head)));
    for (a,c) in tail.chunks_mut(16384).zip(head.chunks(16384)){
        b.check()?;
        dissolve(a,c,v,&decode);
    }
    result["binding"]=json!(scope);
    for key in ["duration","overlap","step","width","height","first","pixels"]{
        result[key]=q[key].clone();
    }
    result["sha256"]=json!(encode(&Sha256::digest(&tail)));
    result["rgba"]=json!(encode(&tail));
    b.output(&result)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn premultiplication_endpoints_and_phase(){
        let table:[f64;256]=std::array::from_fn(light);
        let a=[255u8,0,0,0,0,0,0,255];
        let z=[0u8,0,255,255,255,255,255,255];
        for (i,want) in [a,[0,0,255,128,188,188,188,255],z].into_iter().enumerate(){
            let mut out=a;
            dissolve(&mut out,&z,weight(7,3,i).unwrap(),&table);
            assert_eq!(out,want);
        }
        assert!(weight(6,3,0).is_err());
        assert!(weight(9,2,0).is_err());
        assert!(weight(10,4,4).is_err());
    }
}
