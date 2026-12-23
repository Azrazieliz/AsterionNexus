//! Signed calibrated original material mass sites and the physically
//! realizable body-frame inertia they imply. Independent point-site
//! work/momentum observation never consumes the reconstructed tensor.
use super::*;
use crate::native_geometry::exact_calibrated_mass_tensor;
use sha2::{Digest,Sha256};

pub(super) const SCHEMA:&str="asterion.native-spatial-hydrostatic-calibrated-tensor-body/1";
type Tensor=[[Range;3];3];
pub(super) type Site=([f64;3],f64);
#[derive(Clone,Copy)]
pub(super) struct Calibrated{
    tensor:Tensor,lower:f64,upper:f64,angular_work:f64,
    digest:[u8;32],evidence:[u8;64],sites:usize,
}
#[derive(Clone,Copy)]
pub(super) enum Inertia{Isotropic(f64),Calibrated(Calibrated)}
fn certificate_digest(sites:&[Site],centre:[f64;3],total:f64)->[u8;32]{
    let mut sha=Sha256::new();
    sha.update(b"ASTERION hydrostatic calibrated material mass sites v1\0");
    sha.update((sites.len()as u64).to_le_bytes());
    for x in centre.into_iter().chain([total]){sha.update(x.to_bits().to_le_bytes());}
    for &(p,m) in sites{for x in p.into_iter().chain([m]){sha.update(x.to_bits().to_le_bytes());}}
    sha.finalize().into()
}
fn digest_value(digest:[u8;32])->String{
    use std::fmt::Write;
    let mut out=String::with_capacity(64);
    for v in digest{let _=write!(out,"{v:02x}");}
    out
}
pub(super) fn sites(value:&Value,limits:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Site>>{
    let rows=value.as_array().filter(|v|(4..=limits).contains(&v.len()))
        .ok_or("E_LIMIT: signed finite calibrated material mass-site population")?;
    b.reserve(bytes(rows.len(),128)?)?;
    let mut samples=Vec::new();samples.try_reserve_exact(rows.len())?;
    for row in rows{
        b.charge(165,c)?;
        if row.as_object().is_none_or(|v|v.len()!=2){
            return Err("E_BINDING: original calibrated material mass-site coordinate and positive mass".into());
        }
        let p=triplet(&row["originalPositionMetres"])?;
        let m=real(&row["massKg"])?;
        if m<=0.{return Err("E_EVIDENCE: negative or absent calibrated mass would not describe a realizable body".into());}
        samples.push((p,m));
    }
    Ok(samples)
}
impl Calibrated{
    pub(super) fn read(value:&Value,grant:&Value,centre:[f64;3],total:f64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.with_live_scope(|b|{
            let samples=sites(&value["calibratedMassSites"],size(&grant["maximumCalibratedMassSites"])?,b,c)?;
            let evidence=value["calibrationEvidenceSha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b)))
                .ok_or("E_EVIDENCE: exact original calibration source digest")?;
            let digest=certificate_digest(&samples,centre,total);
            let derived=digest_value(digest);
            if grant["calibrationEvidenceSha256"].as_str()!=Some(evidence)||
                grant["calibratedMassSitesSha256"].as_str()!=Some(derived.as_str())||
                value["calibratedMassSitesSha256"].as_str()!=Some(derived.as_str()){
                return Err("E_AUTHORITY: exact original calibration evidence and material mass-site population are not signed together".into());
            }
            let lower=real(&value["minimumPrincipalInertiaKgMetresSquared"])?;
            let upper=real(&value["maximumPrincipalInertiaKgMetresSquared"])?;
            let angular_work=real(&value["maximumIndependentAngularWorkResidualJoules"])?;
            if lower<=0.||upper<=lower||lower<real(&grant["minimumPrincipalInertiaKgMetresSquared"])?||
                upper>real(&grant["maximumPrincipalInertiaKgMetresSquared"])?||angular_work<=0.||
                angular_work>real(&grant["maximumIndependentAngularWorkResidualJoules"])?{
                return Err("E_SCOPE: independently qualified calibrated tensor conditioning and angular work limits".into());
            }
            let tensor=exact_calibrated_mass_tensor(&samples,centre,total,b,c)?.map(|r|r.map(|p|Range::interval(p[0],p[1])));
            let bounded=|lower_side:bool,b:&mut Budget|->Result<bool>{
                let mut scratch=[e(0.);9];
                for i in 0..3{for j in 0..3{
                    let eye=if i==j{e(if lower_side{lower}else{upper})}else{e(0.)};
                    scratch[3*i+j]=if lower_side{tensor[i][j].sub(eye)}else{eye.sub(tensor[i][j])};
                }}
                interval::positive_definite_enclosure(&mut scratch,3,b,c)
            };
            if !bounded(true,b)?||!bounded(false,b)?{
                return Err("E_EVIDENCE: full exact calibrated inertia is not strictly positive with the signed principal-inertia bounds".into());
            }
            let mut reference=[0u8;64];reference.copy_from_slice(evidence.as_bytes());
            Ok(Self{tensor,lower,upper,angular_work,digest,evidence:reference,sites:samples.len()})
        })
    }
    pub(super) fn verify_sites(self,value:&Value,centre:[f64;3],total:f64,source:&[Triangle],b:&mut Budget,c:&AtomicBool)->Result<Vec<Site>>{
        let samples=sites(value,self.sites,b,c)?;
        if certificate_digest(&samples,centre,total)!=self.digest{
            return Err("E_AUTHORITY: original calibrated material point stream changed before runtime binding".into());
        }
        for &(point,_) in &samples{
            for tri in source{
                b.charge(50,c)?;
                if orientation_3d([tri[0],tri[1],tri[2],point],b,c)?==Ordering::Greater{
                    return Err("E_EVIDENCE: calibrated positive mass site is outside the actual original closed body".into());
                }
            }
        }
        Ok(samples)
    }
}
impl Inertia{
    pub(super) fn scalar(self)->Option<f64>{if let Self::Isotropic(q)=self{Some(q)}else{None}}
    pub(super) fn angular_work_limit(self)->Option<f64>{if let Self::Calibrated(q)=self{Some(q.angular_work)}else{None}}
    pub(super) fn evidence(self)->Value{
        let Self::Calibrated(q)=self else{return Value::Null;};
        json!({"method":"exact positive mass sites in body coordinates; independent point velocity and momentum observer",
            "calibratedMassSitesSha256":digest_value(q.digest),"calibrationEvidenceSha256":std::str::from_utf8(&q.evidence).unwrap_or(""),
            "siteCount":q.sites,"originalBodyInertiaTensorKgMetresSquared":q.tensor.map(|r|r.map(row)),
            "minimumPrincipalInertiaKgMetresSquared":q.lower,"maximumPrincipalInertiaKgMetresSquared":q.upper,
            "maximumIndependentAngularWorkResidualJoules":q.angular_work})
    }
    pub(super) fn momentum(self,phase:Phase)->V{
        let omega=phase.angular.map(e);
        match self{
            Self::Isotropic(i)=>omega.map(|v|v.mul(e(i))),
            Self::Calibrated(q)=>{
                let body=rotate(omega,phase.chart.map(|x|-x));
                rotate(q.tensor.map(|row|dot(row,body)),phase.chart)
            }
        }
    }
    pub(super) fn change(self,a:Phase,z:Phase)->V{
        if let Some(i)=self.scalar(){return std::array::from_fn(|k|e(i).mul(e(z.angular[k]).sub(e(a.angular[k]))));}
        add(self.momentum(z),self.momentum(a).map(Range::neg))
    }
    pub(super) fn kinetic_change(self,a:Phase,z:Phase)->Range{
        let middle=std::array::from_fn(|k|e(0.5).mul(e(a.angular[k]).add(e(z.angular[k]))));
        if self.scalar().is_some(){return dot(self.change(a,z),middle);}
        let energy=|p:Phase|e(0.5).mul(dot(p.angular.map(e),self.momentum(p)));
        energy(z).sub(energy(a))
    }
    pub(super) fn candidate(self,old:Phase,end:Phase,impulse:V,b:&mut Budget,c:&AtomicBool)->Result<[f64;3]>{
        let q=match self{
            Self::Isotropic(i)=>return Ok(std::array::from_fn(|k|old.angular[k]+mid(impulse[k])/i)),
            Self::Calibrated(q)=>q,
        };
        b.charge(428,c)?;
        let target=rotate(add(self.momentum(old),impulse),end.chart.map(|x|-x));
        // Directed three-by-three adjugate inverse in body coordinates.
        // Positivity was separately checked with interval Schur pivots.
        let [a,z,t]=q.tensor;
        let cof=[cross(z,t),cross(t,a),cross(a,z)];
        let determinant=dot(a,cof[0]);
        if !determinant.defined||determinant.low<=0.{
            return Err("E_EVIDENCE: independently observed original inertia inverse is not sufficiently resolved".into());
        }
        let body=std::array::from_fn(|k|dot(std::array::from_fn(|j|cof[j][k]),target).div(determinant));
        let candidate=rotate(body,end.chart);
        if candidate.iter().any(|q|!q.defined){return Err("E_NUMERIC: valid calibrated world angular-rate solve".into());}
        Ok(candidate.map(mid))
    }
}
pub(super) fn measure_points(sites:&[Site],centre:[f64;3],phase:Phase,b:&mut Budget,c:&AtomicBool)->Result<(V,Range)>{
    let w=phase.angular.map(e);
    let mut m=zeros();let mut kinetic=e(0.);
    for &(point,mass) in sites{
        b.charge(291,c)?;
        let exact=RationalVertex::rigid_chart_binary64(point,centre,phase.chart,b,c)?;
        let (_,bracket)=exact.presentation(b,c)?;
        let arm=std::array::from_fn(|k|Range::interval(bracket[k][0],bracket[k][1]).sub(e(centre[k])));
        let velocity=cross(w,arm);
        let impulse=velocity.map(|q|q.mul(e(mass)));
        m=add(m,cross(arm,impulse));
        kinetic=kinetic.add(e(0.5).mul(dot(velocity,impulse)));
    }
    if !kinetic.defined||m.iter().any(|p|!p.defined){return Err("E_EVIDENCE: actual calibrated point velocities cannot witness angular energy and momentum".into());}
    Ok((m,kinetic))
}

#[cfg(test)]
mod independent_fixtures{
    use super::*;
    #[test]
    fn exact_cross_inertia_rotates_world_momentum_and_recovers_independent_site_energy(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<26);
        let points=[([1.,2.,0.],1.),([-1.,-2.,0.],1.),([0.,0.,3.],1.),([0.,0.,-3.],1.),([1.,0.,0.],1.),([-1.,0.,0.],1.)];
        let tensor=exact_calibrated_mass_tensor(&points,[0.;3],6.,&mut b,&c).unwrap().map(|r|r.map(|p|Range::interval(p[0],p[1])));
        let contains=|r:Range,a:f64|r.low<=a&&r.high>=a;
        assert!(contains(tensor[0][0],26.)&&contains(tensor[1][1],22.)&&contains(tensor[2][2],12.));
        assert!(contains(tensor[0][1],-4.)&&contains(tensor[1][0],-4.));
        assert!(exact_calibrated_mass_tensor(&points,[0.25,0.,0.],6.,&mut b,&c).is_err());
        assert!(exact_calibrated_mass_tensor(&points,[0.;3],5.,&mut b,&c).is_err());
        let inertia=Inertia::Calibrated(Calibrated{tensor,lower:1.,upper:30.,angular_work:1e-10,
            digest:[0;32],evidence:[0;64],sites:6});
        let pose=Phase{vertical:0.,vertical_speed:0.,chart:[1.;3],angular:[0.,1.,0.]};
        let m=inertia.momentum(pose);
        assert!(contains(m[0],0.)&&contains(m[1],26.)&&contains(m[2],-4.));
        let (actual,energy)=measure_points(&points,[0.;3],pose,&mut b,&c).unwrap();
        assert!(contains(actual[0],0.)&&contains(actual[1],26.)&&contains(actual[2],-4.)&&contains(energy,13.));
        let solved=inertia.candidate(Phase::initial(),pose,[e(0.),e(26.),e(-4.)],&mut b,&c).unwrap();
        assert!(solved.iter().zip([0.,1.,0.]).all(|(a,z)|(*a-z).abs()<1e-12));
    }
}
