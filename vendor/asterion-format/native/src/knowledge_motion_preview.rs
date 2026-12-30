//! One read-only evaluation of a signed local movement on an explicitly
//! selected target. No production, rig acquisition, file edit or contact
//! assertion: E04 still owns the animation and shot timeline.
use super::*;
use crate::operative::Budget;
use sha2::{Sha256,Digest};

#[path="knowledge_motion_surface.rs"]mod surface;

type XY=[f64;2];
fn xy(v:&Value)->Result<XY>{
    if v.as_array().is_none_or(|p|p.len()!=2){return Err("E_SHAPE: expected a screen position".into())}
    Ok([number(&v[0])?,number(&v[1])?])
}
struct Field{centre:XY,radius:f64,delta:XY}
impl Field{
    fn weight(&self,p:XY)->f64{
        let d=((p[0]-self.centre[0]).powi(2)+(p[1]-self.centre[1]).powi(2))/(self.radius*self.radius);
        (1.-d).max(0.).powi(2)
    }
    fn apply(&self,p:XY)->XY{
        let weight=self.weight(p);
        std::array::from_fn(|i|p[i]+weight*self.delta[i])
    }
    fn inverse(&self,y:XY)->XY{
        // Find the scalar influence whose forward map reaches the target.
        // The spatial Jacobian bound below makes the equation monotone.
        if self.weight(y)==0.||self.delta==[0.,0.]{return y}
        let point=|t:f64|std::array::from_fn(|i|y[i]-t*self.delta[i]);
        let mut lo=0.;let mut hi=1.;
        for _ in 0..30{
            let mid=(lo+hi)/2.;
            if self.weight(point(mid))>mid{lo=mid;}else{hi=mid;}
        }
        point((lo+hi)/2.)
    }
}
fn bounded(driver:&Value,q:&Value,b:&mut Budget<'_>)->Result<(Field,Value)>{
    let points=driver["controls"].as_array().ok_or("E_TYPE: observed controls")?;let slopes=driver["slopes"].as_array().ok_or("E_TYPE: observed slopes")?;
    let rate=driver["samplesPerSecond"].as_u64().filter(|v|(1..=240).contains(v)).ok_or("E_CLOCK: observed frame rate")?;
    if !matches!(driver["basis"].as_str(),Some("observed-periodic-hermite"|"observed-finite-hermite"))||
        driver["effect"]!="displacement"||driver["frame"]!="normalised-screen-xy-down"||
        driver["units"]!="frame-fraction"||points.len()!=slopes.len()||points.len()<4||
        xy(&points[0])?!=[0.,0.]{
        return Err("E_FRAME: compatible observed screen displacement required".into())
    }
    let centre=xy(&q["centre"])?;let radius=number(&q["radius"])?;
    let requested=number(&q["strength"])?;let phase=number(&q["phase"])?;
    if !(0.0..=1.).contains(&requested)||!(0.0..=1.).contains(&phase)||!(0.0..=0.5).contains(&radius)||
        radius<=0.||centre.iter().any(|&v|v<radius||1.-v<radius){
        return Err("E_RANGE: keep the complete affected area inside the target".into())
    }
    // Hermite segment control hull bounds the entire continuous trajectory,
    // including between source observations. Use one gain for the entire
    // path rather than shrinking individual poses by different amounts.
    let mut peak=0f64;
    for i in 0..points.len(){
        b.charge(192,0)?;
        let p=xy(&points[i])?;let m=xy(&slopes[i])?;
        if p.iter().chain(&m).any(|v|v.abs()>1.){return Err("E_RANGE: Motion control".into())}
        for direction in [-1.,0.,1.]{
            if i==0&&direction<0.||i+1==points.len()&&direction>0.{continue}
            peak=peak.max((p[0]+direction*m[0]/3.).hypot(p[1]+direction*m[1]/3.));
        }
    }
    let t=phase*(points.len()-1)as f64/rate as f64;
    let (d,v)=driver_at(driver,t)?;
    // ||grad w|| < 2/r. Limit displacement to 0.4r, hence the continuous
    // map stays injective and reaches identity with zero slope at its edge.
    let limit=if peak==0.{1.}else{(0.4*radius/peak).min(1.)};
    let gain=limit*requested;
    let delta=[gain*d[0],gain*d[1]];
    let field=Field{centre,radius,delta};
    let result=json!({"schema":"asterion.motion-inspection/1","scope":"read-only-preview",
        "driver":driver["target"],"phase":phase,"time":t,"gain":gain,"maximumGain":limit,
        "displacement":delta,"velocity":[gain*v[0],gain*v[1]],"centre":centre,"radius":radius,
        "periodic":driver["basis"]=="observed-periodic-hermite","peakBound":peak,
        "contactVerified":false,"independentQualification":false});
    Ok((field,result))
}

fn raster(raw:&Value,field:&Field,b:&mut Budget<'_>)->Result<(usize,Vec<u8>,Value)>{
    const SIDE:usize=64;
    let text=crate::operative::field(raw,"rgba")?;
    b.charge((SIDE*SIDE*1300)as u64,0)?;
    let pixels=crate::native_session::decode_hex::<{SIDE*SIDE*4}>(text)?;
    if raw["projectionSha256"]!=format!("{:x}",Sha256::digest(text.as_bytes()))||
        pixels.chunks_exact(4).any(|px|px[3]!=255){
        return Err("E_EVIDENCE: unchanged opaque Motion target projection required".into())
    }
    let mut out=pixels.to_vec();let mut affected=0;let mut changed=0;
    for (i,px) in out.chunks_exact_mut(4).enumerate(){
        if i%256==0{b.check()?}
        let target=[((i%SIDE)as f64+0.5)/SIDE as f64,((i/SIDE)as f64+0.5)/SIDE as f64];
        if field.weight(target)==0.{continue}
        affected+=1;
        let src=field.inverse(target);
        if field.apply(src).iter().zip(target).any(|(a,z)|(a-z).abs()>1e-7){
            return Err("E_NUMERIC: local Motion inverse did not converge".into())
        }
        let [x,y]=src.map(|v|(v*SIDE as f64-0.5).clamp(0.,(SIDE-1)as f64));
        let (u,v)=(x.fract(),y.fract());
        for c in 0..3{
            let line=|row:usize|{
                let k=4*(row*SIDE+x as usize)+c;
                pixels[k]as f64*(1.-u)+pixels[k+4*usize::from((x as usize)+1<SIDE)]as f64*u
            };
            let value=(1.-v)*line(y as usize)+v*line((y as usize+1).min(SIDE-1));
            px[c]=value.round()as u8;
        }
        if px[..]!=pixels[i*4..i*4+4]{changed+=1;}
    }
    Ok((SIDE,out,json!({"kind":"artwork","affectedPixels":affected,"changedPixels":changed})))
}

fn encode(pixels:&[u8],b:&mut Budget<'_>)->Result<String>{
    let mut encoded=String::new();encoded.try_reserve_exact(pixels.len()*2)?;
    let digits=b"0123456789abcdef";
    for block in pixels.chunks(4096){
        b.charge(block.len()as u64*8,0)?;
        for &v in block{encoded.push(digits[(v>>4)as usize]as char);encoded.push(digits[(v&15)as usize]as char);}
    }
    Ok(encoded)
}

pub(crate) fn motion_preview(data:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let key=text(q,"driver")?;
    let driver=data["motion"]["drivers"].get(key).ok_or("E_EVIDENCE: full tracked Motion path required")?;
    let study=&data["visualStudy"];
    let valid=match study["schema"].as_str(){
        Some("asterion.motion-phase/1")=>true,
        Some(crate::knowledge_media::MOTION_RASTER_TRANSPORT)=>{
            let witness=&study["evaluation"]["motion"]["correspondence"];
            witness["schema"]==crate::knowledge_media::MOTION_RASTER_TRANSPORT&&witness["previewUsedAsEvidence"]==false&&
                witness["sourceExtent"].as_array().is_some_and(|dims|dims.len()==2&&dims.iter().all(|n|
                    n.as_u64().is_some_and(|v|(12..=1<<20).contains(&v))))&&witness["sourceExtent"]==driver["extent"]
        }
        _=>false,
    };
    if !valid||driver["target"]!=key||study["evaluation"]["motion"]["drivers"].get(key)!=Some(driver){
        return Err("E_BINDING: selected driver differs from signed observations".into())
    }
    let target=&q["target"];
    let digest=text(target,"sha256")?;
    if digest.len()!=64||!digest.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){
        return Err("E_BINDING: target digest".into())
    }
    let (field,mut result)=bounded(driver,q,b)?;
    let (side,pixels,observation)=match target["kind"].as_str(){
        Some("artwork")=>raster(target,&field,b)?,
        Some("surface")=>{
            let envelope=number(&result["gain"])?*number(&result["peakBound"])?;
            let (side,before,after,report)=surface::pose(target,&field,envelope,b)?;
            result["beforeRgba"]=Value::String(encode(&before,b)?);
            (side,after,report)
        }
        _=>return Err("E_TYPE: Motion preview target".into())
    };
    result["targetSha256"]=json!(digest);
    result["observation"]=observation;
    result["side"]=json!(side);
    result["rgba"]=Value::String(encode(&pixels,b)?);
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    fn driver()->Value{
        json!({"basis":"observed-periodic-hermite","effect":"displacement","frame":"normalised-screen-xy-down",
            "units":"frame-fraction","controls":[[0,0],[0.5,0],[0,0],[0,0]],"slopes":[[0,0],[0,0],[0,0],[0,0]],
            "samplesPerSecond":24,"period":[3,24],"target":"screen/1/1"})
    }
    #[test]
    fn local_map_is_invertible_and_protected_outside_the_selected_area(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:32_000_000,..Limits::default()},&cancel);
        let q=json!({"centre":[0.5,0.5],"strength":1.,"phase":1./3.,"radius":0.25});
        let (field,r)=bounded(&driver(),&q,&mut b).unwrap();
        assert!(r["maximumGain"].as_f64().unwrap()<=0.2);
        assert_eq!(field.apply([0.75,0.5]),[0.75,0.5]);
        for i in 0..101{
            let p=[i as f64/100.,0.5];
            let restored=field.inverse(field.apply(p));
            assert!((restored[0]-p[0]).abs()<1e-8);
        }
    }
    #[test]
    fn wrong_source_or_untracked_path_is_not_a_preview(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:32_000_000,..Limits::default()},&cancel);
        let d=driver();
        let s=json!({"motion":{"drivers":{"screen/1/1":d}},"visualStudy":{"schema":"asterion.motion-phase/1",
            "evaluation":{"motion":{"drivers":{"screen/1/1":d}}}}});
        let raw="44aa77ff".repeat(4096);
        let mut q=json!({"driver":"screen/1/1","centre":[0.5,0.5],"strength":1.,"phase":0.4,"radius":0.25,
            "target":{"kind":"artwork","sha256":"a".repeat(64),"rgba":raw,"projectionSha256":format!("{:x}",Sha256::digest(raw.as_bytes()))}});
        let result=motion_preview(&s,&q,&mut b).unwrap();
        assert_eq!(result["observation"]["changedPixels"],0);
        q["target"]["projectionSha256"]=json!("a".repeat(64));
        assert!(motion_preview(&s,&q,&mut b).is_err());
        q["driver"]=json!("screen/3/1");
        assert!(motion_preview(&s,&q,&mut b).is_err());
    }
}
