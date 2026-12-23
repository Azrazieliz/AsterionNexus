//! Directional viscous material law acquired from signed quantitative
//! slip/force rows. Fit only construction observations in the actual
//! body material chart; independently reject mixed-direction holdouts
//! that contradict the fitted passive tensor. No corpus acquisition.
use super::*;
use sha2::{Digest,Sha256};
use std::collections::BTreeSet;

pub(super) const SCHEMA:&str="asterion.native-directional-wet-drag-calibration/1";
#[derive(Clone,Copy)]
pub(super) struct Calibration{
    coeff:V,chart:[f64;3],source:[u8;64],roster:[u8;32],rows:[usize;2],worst:f64,allowed:f64,slip_limit:f64,
}
type Matrix=[[Range;2];2];
fn hexadecimal(source:&Value)->Result<[u8;64]>{
    let s=source.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v)))
        .ok_or("E_BINDING: actual canonical directional calibration SHA-256")?;
    let mut out=[0;64];out.copy_from_slice(s.as_bytes());Ok(out)
}
fn digest(a:[u8;32])->String{
    use std::fmt::Write;
    let mut out=String::with_capacity(64);
    for v in a{let _=write!(out,"{v:02x}");}
    out
}
impl Calibration{
    pub(super) fn read(v:&Value,grant:&Value,upper:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if v.is_null(){return Ok(None);}
        if v["schema"]!=SCHEMA||grant["schema"]!=SCHEMA||v.as_object().is_none_or(|r|r.len()!=7){
            return Err("E_SCOPE: actual signed original directional material drag schema".into());
        }
        b.with_live_scope(|b|->Result<_>{
            let source=hexadecimal(&v["calibrationEvidenceSha256"])?;
            let chart=triplet(&v["bodyPrincipalAxisQuaternionChart"])?;
            let rows=array(&v["observations"])?;
            let allowed=real(&v["maximumHeldOutForceErrorNewtons"])?;
            let slip_limit=real(&v["maximumOperationalSlipMetresPerSecond"])?;
            let minimum=real(&grant["minimumPrincipalWetDragKgPerSecond"])?;
            let excitation=real(&grant["minimumSquaredCalibrationSlipMetresSquaredPerSecondSquared"])?;
            if hexadecimal(&grant["calibrationEvidenceSha256"])?!=source||
                rows.len()<4||rows.len()>size(&grant["maximumCalibrationObservations"])?||
                allowed<=0.||allowed>real(&grant["maximumHeldOutForceErrorNewtons"])?||
                slip_limit<=0.||slip_limit>real(&grant["maximumOperationalSlipMetresPerSecond"])?||
                minimum<=0.||minimum>=upper||excitation<=0.{
                return Err("E_SCOPE: signed quantitative directional wet drag evidence, holdout and excitation grants".into());
            }
            b.reserve(bytes(rows.len(),240)?)?;
            let mut holdouts=Vec::new();holdouts.try_reserve_exact(rows.len())?;
            let mut seen=BTreeSet::new();let mut distinct_stimulus=BTreeSet::new();let mut sums=zeros();let mut weights=zeros();let mut cases=[0usize;2];
            let mut sha=Sha256::new();
            sha.update(b"ASTERION original directional wet drag at full immersion v1\0");
            sha.update(source);
            sha.update((rows.len()as u64).to_le_bytes());
            for v in chart{sha.update(v.to_bits().to_le_bytes());}
            for raw in rows{
                b.charge(342,c)?;
                if raw.as_object().is_none_or(|r|r.len()!=4){
                    return Err("E_BINDING: measured directional drag row needs exact evidence identity, split, slip and resisting force".into());
                }
                let id=hexadecimal(&raw["observationSha256"])?;
                if !seen.insert(id){return Err("E_EVIDENCE: independent directional drag holdout cannot reuse one measurement identity".into());}
                let split=match raw["partition"].as_str(){
                    Some("construction")=>0u8,Some("held-out")=>1u8,
                    _=>return Err("E_SCOPE: separately allocated directional viscous calibration and held-out observations".into()),
                };
                let slip=triplet(&raw["principalFrameSlipMetresPerSecond"])?;
                let observed=triplet(&raw["principalFrameResistingForceNewtons"])?;
                if !distinct_stimulus.insert(slip.map(|v|if v==0.{0}else{v.to_bits()})){
                    return Err("E_EVIDENCE: directional qualification must not split the same original slip stimulus into fit and validation".into());
                }
                sha.update(id);sha.update([split]);
                for x in slip.into_iter().chain(observed){sha.update(x.to_bits().to_le_bytes());}
                let v=slip.map(e);let f=observed.map(e);
                if split==0{
                    sums=add(sums,std::array::from_fn(|k|v[k].mul(f[k])));
                    weights=add(weights,v.map(Range::square));
                }else{holdouts.push((slip,observed));}
                cases[split as usize]=cases[split as usize].checked_add(1).ok_or("E_LIMIT: actual directional observation count")?;
            }
            let roster:[u8;32]=sha.finalize().into();
            let expected=digest(roster);
            if v["observationRosterSha256"].as_str()!=Some(expected.as_str())||grant["observationRosterSha256"].as_str()!=Some(expected.as_str()){
                return Err("E_AUTHORITY: actual directional material orientation and measured fit/holdout rows were not signed together".into());
            }
            let coeff=std::array::from_fn::<_,3,_>(|k|sums[k].div(weights[k]));
            if cases[0]<2||cases[1]<2||(0..3).any(|k|!coeff[k].defined||coeff[k].low<minimum||
                coeff[k].high>upper||!weights[k].defined||weights[k].low<excitation){
                return Err("E_EVIDENCE: actual passive principal coefficients cannot be inferred from sufficiently excited original observations".into());
            }
            let mut independent=zeros();let mut mixed=false;let mut worst=0f64;let mut extent=[0f64;3];
            for (slip,f) in holdouts{
                b.charge(285,c)?;
                let v=slip.map(e);
                mixed|=slip.iter().filter(|s|**s!=0.).count()>1;
                independent=add(independent,v.map(Range::square));
                for k in 0..3{extent[k]=extent[k].max(slip[k].abs());}
                let err=std::array::from_fn::<_,3,_>(|k|e(f[k]).sub(coeff[k].mul(v[k])));
                let norm=interval::sqrt_range(err.into_iter().fold(e(0.),|r,v|r.add(v.square())),b,c)?;
                if !norm.defined||norm.high>allowed{
                    return Err("E_EVIDENCE: actual independent held-out measured directional force rejects the fitted drag tensor".into());
                }
                worst=worst.max(norm.high);
            }
            if !mixed||independent.iter().any(|x|!x.defined||x.low<excitation)||extent.iter().any(|&v|v<slip_limit){
                return Err("E_EVIDENCE: original independent measured mixed-direction population does not qualify all principal axes".into());
            }
            Ok(Some(Self{coeff,chart,source,roster,rows:cases,worst,allowed,slip_limit}))
        })
    }
    pub(super) fn project(self,pose:occupancy::RigidPose,axes:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Matrix>{
        b.charge(980,c)?;
        let mut m=[[e(0.);2];2];
        for k in 0..3{
            let mut unit=zeros();unit[k]=e(1.);
            let q=rotate(rotate(unit,self.chart),pose.chart);
            for i in 0..2{for j in i..2{m[i][j]=m[i][j].add(self.coeff[k].mul(q[axes[i]]).mul(q[axes[j]]));}}
        }
        m[1][0]=m[0][1];
        let determinant=m[0][0].mul(m[1][1]).sub(m[0][1].square());
        if m.iter().flatten().any(|p|!p.defined)||!determinant.defined||determinant.low<=0.||
            m[0][0].low<=0.||m[1][1].low<=0.{
            return Err("E_EVIDENCE: pose-rotated submerged material tensor cannot independently establish positive horizontal dissipation".into());
        }
        Ok(m)
    }
    pub(super) fn check_operating_slip(self,base:[Range;2],omega:V,radius:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let norm=|v:&[Range],b:&mut Budget|interval::sqrt_range(v.iter().fold(e(0.),|r,v|r.add(v.square())),b,c);
        let combined=norm(&base,b)?.add(e(radius).mul(norm(&omega,b)?));
        if !combined.defined||combined.high>self.slip_limit{
            return Err("E_EVIDENCE: original wet material point may leave the validated directional slip domain".into());
        }
        Ok(())
    }
    pub(super) fn evidence(self)->Value{
        json!({"schema":SCHEMA,"calibrationEvidenceSha256":std::str::from_utf8(&self.source).unwrap_or(""),
            "observationRosterSha256":digest(self.roster),"constructionAndHeldOutObservations":self.rows,
            "bodyPrincipalAxisQuaternionChart":self.chart,"fittedPrincipalDragCoefficientsKgPerSecond":self.coeff.map(row),
            "maximumObservedHeldOutForceErrorNewtons":self.worst,"maximumHeldOutForceErrorNewtons":self.allowed,
            "heldOutMixedDirectionRequired":true,"maximumOperationalSlipMetresPerSecond":self.slip_limit,
            "verticalFluidMomentumIntroduced":false})
    }
}

#[cfg(test)]
pub(in super::super::super::super) mod fixtures{
    use super::*;
    pub(in super::super::super::super::super) fn observation_rows()->(Value,Value){
        let source="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        let chart:[f64;3]=[0.,0.25,0.];
        let positions:[[f64;3];4]=[[1.,1.,0.],[0.,1.,-1.],[0.5,0.5,0.5],[-0.75,0.75,-0.75]];
        let gamma=[0.0005,0.001,0.002];
        let mut sha=Sha256::new();
        sha.update(b"ASTERION original directional wet drag at full immersion v1\0");
        sha.update(source.as_bytes());sha.update(4u64.to_le_bytes());
        for x in chart{sha.update(x.to_bits().to_le_bytes());}
        let observations=positions.into_iter().enumerate().map(|(i,s)|{
            let id=format!("{:064x}",i+1);
            let split=u8::from(i>=2);let force=std::array::from_fn::<_,3,_>(|k|s[k]*gamma[k]);
            sha.update(id.as_bytes());sha.update([split]);
            for x in s.into_iter().chain(force){sha.update(x.to_bits().to_le_bytes());}
            json!({"observationSha256":id,"partition":if split==0{"construction"}else{"held-out"},
                "principalFrameSlipMetresPerSecond":s,"principalFrameResistingForceNewtons":force})
        }).collect::<Vec<_>>();
        let roster=digest(sha.finalize().into());
        (json!({"schema":SCHEMA,"calibrationEvidenceSha256":source,"observationRosterSha256":roster,
                "bodyPrincipalAxisQuaternionChart":chart,"maximumHeldOutForceErrorNewtons":1e-10,
                "maximumOperationalSlipMetresPerSecond":0.5,"observations":observations}),
            json!({"schema":SCHEMA,"calibrationEvidenceSha256":source,"observationRosterSha256":roster,
                "maximumHeldOutForceErrorNewtons":1e-9,"maximumCalibrationObservations":16,"maximumOperationalSlipMetresPerSecond":1.,
                "minimumPrincipalWetDragKgPerSecond":1e-5,"minimumSquaredCalibrationSlipMetresSquaredPerSecondSquared":0.001}))
    }
    #[test]
    fn independent_signed_calibration_observes_nonzero_cross_direction_after_material_rotation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let (v,grant)=observation_rows();
        let q=Calibration::read(&v,&grant,0.004,&mut b,&c).unwrap().unwrap();
        let pose=occupancy::RigidPose{centre:[0.;3],chart:[0.;3],shift:[0.;3]};
        let m=q.project(pose,[0,2],&mut b,&c).unwrap();
        let theoretical=(0.002-0.0005)*(15./17.)*(8./17.);
        assert!(m[0][1].low<=theoretical&&m[0][1].high>=theoretical&&m[0][1].low>0.);
        assert_ne!([m[0][0].low,m[0][0].high],[m[1][1].low,m[1][1].high]);
        assert!(q.check_operating_slip([e(0.125),e(0.1)],[e(0.);3],1.,&mut b,&c).is_ok());
        assert!(q.check_operating_slip([e(0.8),e(0.)],[e(0.);3],1.,&mut b,&c).is_err());
        let mut changed=v;
        changed["observations"][2]["principalFrameResistingForceNewtons"][1]=json!(0.002);
        assert!(Calibration::read(&changed,&grant,0.004,&mut b,&c).is_err());
        // Authorize the altered roster hash too, so the independent
        // measured holdout, not the malformed signature, rejects it.
        let mut sha=Sha256::new();
        sha.update(b"ASTERION original directional wet drag at full immersion v1\0");
        sha.update(changed["calibrationEvidenceSha256"].as_str().unwrap().as_bytes());sha.update(4u64.to_le_bytes());
        for x in triplet(&changed["bodyPrincipalAxisQuaternionChart"]).unwrap(){sha.update(x.to_bits().to_le_bytes());}
        for row in array(&changed["observations"]).unwrap(){
            sha.update(row["observationSha256"].as_str().unwrap().as_bytes());
            sha.update([u8::from(row["partition"]=="held-out")]);
            for x in triplet(&row["principalFrameSlipMetresPerSecond"]).unwrap().into_iter()
                .chain(triplet(&row["principalFrameResistingForceNewtons"]).unwrap()){sha.update(x.to_bits().to_le_bytes());}
        }
        let proof=digest(sha.finalize().into());let mut permit=grant;
        permit["observationRosterSha256"]=json!(proof);changed["observationRosterSha256"]=json!(proof);
        let failed=Calibration::read(&changed,&permit,0.004,&mut b,&c).err().expect("held-out should reject");
        assert!(failed.to_string().contains("independent held-out"));
    }
}
