//! Original passive planar acoustic material element: specific resistance
//! (Pa/(m/s)) and added areal inertia (kg/m²), defined for full-face
//! superficial velocity, not unresolved pore velocities.
use super::{abs,array,bytes,e,inside,positive,real,size,Budget,Result,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

pub(super) const SCHEMA:&str="asterion.native-calibrated-acoustic-screen/1";
const DOMAIN:&[u8]=b"asterion.native-calibrated-acoustic-screen-observation-roster/1\0";

pub(super) struct Screen<'a>{
    pub component:&'a str,pub evidence:&'a str,pub roster:&'a str,
    pub resistance:f64,pub inertia:f64,pub error:f64,pub samples:usize,
}
fn hash(v:&Value)->Result<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b)))
        .ok_or_else(||"E_EVIDENCE: actual lowercase SHA-256 original acoustic material evidence pin".into())
}
pub(super) fn grant_pins<'a>(grant:&'a Value,maximum:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<BTreeSet<(&'a str,&'a str)>>{
    if grant["schema"]!=SCHEMA{return Err("E_PERMISSION: missing signed original acoustic screen authority".into());}
    let rows=array(&grant["authorizedEvidence"])?;
    if rows.is_empty()||rows.len()>maximum{return Err("E_SCOPE: bounded admitted acoustic material calibration roster".into());}
    b.reserve(bytes(rows.len(),128)?)?;
    let mut result=BTreeSet::new();
    for p in rows{
        b.charge(230,c)?;
        if p.as_object().is_none_or(|r|r.len()!=2)||
            !result.insert((hash(&p["calibrationEvidenceSha256"])?,hash(&p["observationRosterSha256"])?)){
            return Err("E_EVIDENCE: ambiguous signed acoustic material evidence authority".into());
        }
    }
    Ok(result)
}

pub(super) fn read<'a>(v:&'a Value,grant:&Value,pins:&BTreeSet<(&str,&str)>,b:&mut Budget,c:&AtomicBool)->Result<Screen<'a>>{
    if v["schema"]!=SCHEMA||v.as_object().is_none_or(|r|r.len()!=9){
        return Err("E_TYPE: original calibrated passive interior acoustic screen".into());
    }
    let component=v["component"].as_str().filter(|r|!r.is_empty()).ok_or("E_BINDING: original acoustic screen component")?;
    let evidence=hash(&v["calibrationEvidenceSha256"])?;let roster=hash(&v["observationRosterSha256"])?;
    let error_limit=positive(&grant["maximumPressureErrorPascals"])?;
    let resistance=positive(&v["resistancePascalSecondsPerMetre"])?;
    let inertia=positive(&v["addedMassKgPerSquareMetre"])?;
    let rows=array(&v["observations"])?;
    if !pins.contains(&(evidence,roster))||resistance>positive(&grant["maximumResistancePascalSecondsPerMetre"])?||
        inertia>positive(&grant["maximumAddedMassKgPerSquareMetre"])?||rows.len()<3||
        rows.len()>size(&grant["maximumCalibrationObservations"])?||
        !(4.*error_limit).is_finite(){
        return Err("E_PERMISSION: original acoustic material parameters or evidence exceed signed authority".into());
    }
    b.with_live_scope(|b|{
        b.reserve(bytes(rows.len(),192)?)?;
        let mut digest=Sha256::new();digest.update(DOMAIN);digest.update(evidence.as_bytes());
        let mut previous=None;let mut stimuli=BTreeSet::new();
        let mut first=None;let mut spans=false;let mut mixed=false;let mut max_error=0.0f64;
        for row in rows{
            b.charge(440,c)?;
            let id=hash(&row["sourceSha256"])?;
            let v=real(&row["normalVelocityMetresPerSecond"])?;
            let a=real(&row["normalAccelerationMetresPerSecondSquared"])?;
            let p=real(&row["pressureDropPascals"])?;
            let validation=match row["partition"].as_str(){
                Some("construction")=>false,Some("held-out")=>true,
                _=>return Err("E_EVIDENCE: separate acoustic material calibration and holdout".into()),
            };
            if row.as_object().is_none_or(|r|r.len()!=5)||previous.is_some_and(|last|last>=id)||
                !stimuli.insert((if v==0.{0}else{v.to_bits()},if a==0.{0}else{a.to_bits()})){
                return Err("E_EVIDENCE: distinct original acoustic observations and independently excited material stimuli".into());
            }
            previous=Some(id);
            digest.update(id.as_bytes());digest.update([u8::from(validation)]);
            for x in [v,a,p]{digest.update(x.to_le_bytes());}
            let drag=e(v).mul(e(resistance));let inertial=e(a).mul(e(inertia));
            let residual=drag.add(inertial).sub(e(p));
            if !inside(residual,error_limit){
                return Err("E_EVIDENCE: actual original acoustic pressure-drop observation disagrees with signed material coefficients".into());
            }
            max_error=max_error.max(abs(residual));
            if validation {
                mixed|=drag.defined&&inertial.defined&&
                    drag.low.abs().min(drag.high.abs())>4.*error_limit&&inertial.low.abs().min(inertial.high.abs())>4.*error_limit;
            }else if p.abs()>4.*error_limit {
                if let Some((first_v,first_a))=first{
                    let x=e(first_v).mul(e(a));let y=e(first_a).mul(e(v));let det=x.sub(y);
                    let scale=1e-6*abs(x).max(abs(y));
                    spans|=det.defined&&(det.low>scale||det.high< -scale);
                }else{first=Some((v,a));}
            }
        }
        let actual=digest.finalize();
        let matches=roster.as_bytes().chunks_exact(2).zip(actual.iter()).all(|(h,x)|{
            const HEX:&[u8]=b"0123456789abcdef";
            h[0]==HEX[(x>>4)as usize]&&h[1]==HEX[(x&15)as usize]
        });
        if !matches||!spans||!mixed{
            return Err("E_EVIDENCE: exact signed acoustic evidence roster, independent construction excitation and mixed held-out validation are required".into());
        }
        Ok(Screen{component,evidence,roster,resistance,inertia,error:max_error,samples:rows.len()})
    })
}
