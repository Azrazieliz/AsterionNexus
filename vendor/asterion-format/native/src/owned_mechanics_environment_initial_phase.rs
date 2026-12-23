//! Recover actual signed metered opening velocity on original pressure
//! geometry. Evidence is a signed decoded instrument reading, not an
//! assertion that raw original media were decoded by this pressure kernel.
use super::*;
const SCHEMA:&str="asterion.source-metered-pressure-boundary-velocity/1";

struct Meter<'a>{pin:&'a str,metres_per_second:f64,uncertainty:f64}
fn hash(v:&Value)->Result<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||(b'a'..=b'f').contains(&x)))
        .ok_or("E_EVIDENCE: exact original pressure boundary metering capture hash".into())
}
fn id(v:&Value)->Result<&str>{
    v.as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: named original pressure boundary velocity component".into())
}
fn roster<'a>(policy:&'a Value,selected:&[Value],b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,Meter<'a>>>{
    if policy["schema"]!=SCHEMA{return Err("E_PERMISSION: no signed original pressure boundary velocity meter authority".into());}
    let max=size(&policy["maximumObservations"])?;
    let error=positive(&policy["maximumUncertaintyMetresPerSecond"])?;
    let authorized=array(&policy["observations"])?;
    if selected.is_empty()||selected.len()>max||authorized.len()>max{
        return Err("E_LIMIT: actual signed initial pressure boundary reading roster".into());
    }
    let mut meters=BTreeMap::new();
    for item in authorized{
        b.charge(140,c)?;b.reserve(192)?;
        let component=id(&item["component"])?;let pin=hash(&item["captureSha256"])?;
        let observed=real(&item["observedOutwardNormalVelocityMetresPerSecond"])?;
        let uncertainty=real(&item["uncertaintyMetresPerSecond"])?;
        if item.as_object().is_none_or(|r|r.len()!=5)||
            cycle::rational(&item["time"])?!=Rational::new(0,1)?||
            uncertainty<0.||uncertainty>error||meters.insert(component,Meter{pin,metres_per_second:observed,uncertainty}).is_some(){
            return Err("E_EVIDENCE: exact uniquely signed reference-clock pressure boundary meter reading".into());
        }
    }
    Ok(meters)
}

pub(super) fn bind(channel:&Value,policy:&Value,panels:&[Panel<'_>],coordinate_velocity:&[f64],
    b:&mut Budget,c:&AtomicBool)->Result<(Vec<[f64;2]>,Value)>{
    b.reserve(bytes(panels.len(),16)?)?;
    let mut each=vec![[0.;2];panels.len()];
    let selected=channel.get("initialDiaphragmVelocityEvidence");
    if selected.is_none(){
        for speed in coordinate_velocity{
            b.charge(12,c)?;
            if *speed!=0.{return Err("E_PERMISSION: nonzero initial pressure diaphragm phase requires independently signed metering".into());}
        }
        return Ok((each,Value::Null));
    }
    let selected=array(selected.ok_or("E_EVIDENCE: original pressure boundary velocity source projection")?)?;
    let receipt=b.with_live_scope(|b|{
        let meters=roster(policy,selected,b,c)?;
        let mut enroll=BTreeMap::new();
        for item in selected{
            b.charge(78,c)?;b.reserve(120)?;
            let component=id(&item["component"])?;let pin=hash(&item["captureSha256"])?;
            if item.as_object().is_none_or(|r|r.len()!=2)||enroll.insert(component,pin).is_some(){
                return Err("E_BINDING: consumed initial pressure velocity evidence must be exact and unique".into());
            }
        }
        b.reserve(bytes(coordinate_velocity.len(),2)?)?;
        let mut owns=vec![false;coordinate_velocity.len()];
        let mut evidence=Vec::new();evidence.try_reserve_exact(selected.len())?;
        for (panel,phase) in panels.iter().zip(&mut each){
            b.charge(64,c)?;
            let admitted=if let Some(pin)=enroll.remove(panel.component){
                let m=meters.get(panel.component).filter(|m|m.pin==pin)
                    .ok_or("E_PERMISSION: actual source capture does not match the signed original boundary velocity reading")?;
                let lane=*panel.coords.first().ok_or("E_BINDING: actual original initial moving panel coordinate")?;
                let chosen=coordinate_velocity[lane]*panel.orientation;
                if chosen!=m.metres_per_second&&!inside(e(chosen).sub(e(m.metres_per_second)),m.uncertainty){
                    return Err("E_EVIDENCE: requested original boundary velocity is not supported by independently metered evidence".into());
                }
                let bytes=panel.component.len().checked_add(pin.len()).ok_or("E_LIMIT: original pressure metering provenance")?;
                b.reserve(super::bytes(bytes,1)?.checked_add(1024).ok_or("E_LIMIT: retained pressure meter observation")?)?;
                evidence.push(json!({"component":panel.component,"captureSha256":pin,"time":{"numerator":0,"denominator":1},
                    "signedWorldNormal":panel.orientation,"meteredOutwardNormalVelocityMetresPerSecond":m.metres_per_second,
                    "uncertaintyMetresPerSecond":m.uncertainty,"consumedOutwardNormalVelocityMetresPerSecond":chosen,
                    "evidenceAuthority":"signed-decoded-original-instrument-reading","rawMediaDecodedByPressureKernel":false}));
                chosen
            }else{0.};
            for &lane in &panel.coords{
                b.charge(32,c)?;
                if owns[lane]||coordinate_velocity[lane]!=admitted*panel.orientation{
                    return Err("E_BINDING: actual initial motion must preserve the whole authored pressure mode without unrelated deformation".into());
                }
                owns[lane]=true;
            }
            *phase=[0.,admitted];
        }
        if !enroll.is_empty(){
            return Err("E_BINDING: initial pressure evidence must belong to an actual consumed moving boundary".into());
        }
        for (&speed,owned) in coordinate_velocity.iter().zip(owns){
            b.charge(12,c)?;
            if !owned&&speed!=0.{return Err("E_BINDING: unowned coordinate cannot inject initial pressure motion".into());}
        }
        Ok(json!({"schema":SCHEMA,"observations":evidence}))
    })?;
    let retained=crate::owned_mechanics::held(&receipt,b,c)?;b.reserve(retained)?;
    Ok((each,receipt))
}
