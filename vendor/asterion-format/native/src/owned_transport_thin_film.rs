//! Coherent, transparent dielectric coating on an actual authored spectral
//! interface. Thickness and dispersion are source facts, never inferred.
use super::{real,spectrum,Budget,Result,AtomicBool,PI,conductor_fresnel,fresnel};
use serde_json::Value;
pub(super) struct Film{thickness_nm:f64,index:Vec<f64>}
#[derive(Clone,Copy)]pub(super) struct Sample{pub thickness_nm:f64,pub index:f64,pub wavelength_nm:f64}
impl Film{
    pub fn parse(material:&Value,kind:&str,enabled:bool,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if !enabled{return Ok(None);}
        let Some(row)=material.get("thinFilm")else{return Ok(None);};
        if !matches!(kind,"conductor"|"dielectric")||row.as_object().is_none_or(|v|v.len()!=2){return Err("E_TYPE: actual transparent thin-film optical source".into());}
        let thickness_nm=real(&row["thicknessNm"])?;
        if thickness_nm<0.{return Err("E_RANGE: actual film thickness".into());}
        let index=spectrum(&row["refractiveIndex"],n,None,b,c)?;
        if index.iter().any(|v|*v<=0.){return Err("E_TYPE: actual positive film refractive index".into());}
        Ok(Some(Self{thickness_nm,index}))
    }
    pub fn sample(&self,w:usize,wavelength_nm:f64)->Option<Sample>{
        (self.thickness_nm>0.).then(||Sample{thickness_nm:self.thickness_nm,index:self.index[w],wavelength_nm})
    }
}
#[derive(Clone,Copy)]struct C(f64,f64);
impl C{
    fn plus(self,z:Self)->Self{Self(self.0+z.0,self.1+z.1)}
    fn minus(self,z:Self)->Self{Self(self.0-z.0,self.1-z.1)}
    fn times(self,z:Self)->Self{Self(self.0*z.0-self.1*z.1,self.0*z.1+self.1*z.0)}
    fn scale(self,s:f64)->Self{Self(self.0*s,self.1*s)}
    fn minus_i(self,s:f64)->Self{Self(self.1*s,-self.0*s)}
    fn passive_sqrt(self)->Result<Self>{
        let magnitude=self.0.hypot(self.1);
        if !magnitude.is_finite()||self.1<0.{return Err("E_NUMERIC: actual passive substrate wavevector".into());}
        if self.0>=0.{
            let x=libm::sqrt(magnitude*0.5+self.0*0.5);
            Ok(Self(x,if x==0.{0.}else{self.1/(2.*x)}))
        }else{
            let y=libm::sqrt(magnitude*0.5-self.0*0.5);
            Ok(Self(self.1/(2.*y),y))
        }
    }
    fn ratio_power(self,denominator:Self)->Result<f64>{
        let scale=denominator.0.abs().max(denominator.1.abs());
        if scale==0.||!scale.is_finite(){return Err("E_NUMERIC: singular film optical admittance".into());}
        let a=self.scale(1./scale);let z=denominator.scale(1./scale);
        let power=(a.0*a.0+a.1*a.1)/(z.0*z.0+z.1*z.1);
        // Passive exact reflectance lies in [0,1]; admit only binary64
        // roundoff rather than substituting a different optical law.
        if !power.is_finite()||!(0. ..=1.+1e-12).contains(&power){return Err("E_NUMERIC: nonpassive thin-film reflectance".into());}Ok(power.min(1.))
    }
}
impl Sample{
    pub fn reflectance(self,cosine:f64,incident:f64,substrate:f64,extinction:f64,conductor:bool)->Result<f64>{
        let c=cosine.abs().min(1.);
        let bare=||if conductor{conductor_fresnel(c,substrate/incident,extinction/incident)}else{fresnel(c,incident,substrate)};
        if self.thickness_nm==0.||self.index==incident||(!conductor&&self.index==substrate){return bare();}
        if c==0.{return Ok(1.);}
        let transverse=incident*libm::sqrt((1.-c*c).max(0.));
        if !conductor&&transverse>=substrate{return Ok(1.);}
        let q0=incident*c;let n2=C(substrate,if conductor{extinction}else{0.});let n2_squared=n2.times(n2);
        let q2=n2_squared.minus(C(transverse*transverse,0.)).passive_sqrt()?;
        let film_q2=(self.index-transverse)*(self.index+transverse);
        let phase_scale=2.*PI*self.thickness_nm/self.wavelength_nm;
        if !phase_scale.is_finite(){return Err("E_NUMERIC: actual coherent film phase".into());}
        // Transfer matrix entries normalized by a common positive scale in
        // the evanescent case. sin(delta)/q has its actual critical-angle
        // limit, so no division by zero or growing complex exponential.
        let (cosine,sin_over_q,q_sin)=if film_q2==0.{(1.,phase_scale,0.)}
        else if film_q2>0.{
            let q=libm::sqrt(film_q2);let phase=phase_scale*q;
            if !phase.is_finite(){return Err("E_NUMERIC: actual coherent film phase angle".into());}
            let s=libm::sin(phase);
            (libm::cos(phase),if phase.abs()<1e-8{phase_scale*(1.-phase*phase/6.)}else{s/q},q*s)
        }else{
            let q=libm::sqrt(-film_q2);let t=libm::tanh(phase_scale*q);
            (1.,t/q,-q*t)
        };
        if ![cosine,sin_over_q,q_sin].iter().all(|v|v.is_finite()){return Err("E_NUMERIC: actual thin-film transfer matrix".into());}
        // s-polarization admittance is q; p-polarization is n^2/q.
        // Express p via the original numerator/denominator to remain valid
        // at the substrate's critical-angle wavevector.
        let ds=C(cosine,0.).plus(q2.minus_i(sin_over_q));
        let ns=q2.scale(cosine).plus(C(0.,-q_sin));
        let s=ds.scale(q0).minus(ns).ratio_power(ds.scale(q0).plus(ns))?;
        let index2=self.index*self.index;
        let dp=q2.scale(cosine).plus(n2_squared.minus_i(q_sin/index2));
        let np=n2_squared.scale(cosine).plus(q2.minus_i(index2*sin_over_q));
        let a=dp.scale(incident*incident);let z=np.scale(q0);
        let p=a.minus(z).ratio_power(a.plus(z))?;
        Ok((s+p)*0.5)
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_quarter_wave_antireflection_and_matched_interface_interference()->Result<()>{
        let index=libm::sqrt(1.5);let design=550.;
        let film=Sample{index,thickness_nm:design/(4.*index),wavelength_nm:design};
        let bare=fresnel(1.,1.,1.5)?;
        assert!(film.reflectance(1.,1.,1.5,0.,false)?<1e-12);
        let half=Sample{thickness_nm:2.*film.thickness_nm,..film};
        assert!((half.reflectance(1.,1.,1.5,0.,false)?-bare).abs()<1e-12);
        assert!(Sample{wavelength_nm:430.,..film}.reflectance(1.,1.,1.5,0.,false)?>1e-4);
        let matched=Sample{index:1.5,thickness_nm:design/(4.*1.5),wavelength_nm:design};
        let expected=((1.5f64.powi(2)-1.)/(1.5f64.powi(2)+1.)).powi(2);
        assert!((matched.reflectance(1.,1.,1.,0.,false)?-expected).abs()<1e-12);
        let bare_conductor=conductor_fresnel(0.7,0.3,2.5)?;
        assert_eq!(Sample{thickness_nm:0.,..film}.reflectance(0.7,1.,0.3,2.5,true)?,bare_conductor);
        let coated=film.reflectance(0.7,1.,0.3,2.5,true)?;
        assert!((coated-bare_conductor).abs()>1e-4&&coated>=0.&&coated<=1.);
        Ok(())
    }
    #[test]fn critical_and_evanescent_transparent_film_limits_stay_finite_and_passive()->Result<()>{
        let film=Sample{index:1.,thickness_nm:50.,wavelength_nm:550.};
        let critical=film.reflectance(0.6,1.25,1.5,0.,false)?;
        assert!((0. ..=1.).contains(&critical));
        let thin=film.reflectance(0.5,1.5,1.5,0.,false)?;
        let thick=Sample{thickness_nm:1e6,..film}.reflectance(0.5,1.5,1.5,0.,false)?;
        assert!(thin>=0.&&thin<1.&&(thick-1.).abs()<1e-12);
        assert_eq!(film.reflectance(0.5,1.5,1.,0.,false)?,1.);
        Ok(())
    }
    #[test]fn actual_coated_matched_dielectric_scatter_is_not_unconditionally_null()->Result<()>{
        let film=Sample{index:3.,wavelength_nm:600.,thickness_nm:50.};
        let n=super::super::V([0.,0.,1.]);
        let surface=super::super::Surface{kind:"dielectric",reflectance:0.9,eta:1.,k:0.,emission:0.,roughness:0.,
            normal:n,anisotropy:None,film:Some(film)};
        let reflectance=film.reflectance(1.,1.,1.,0.,false)?;
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(1<<20,100000);
        let mut rng=super::super::Rng{seed:[23;32],counter:0};let(mut reflected,mut transmitted)=(0,0);
        for _ in 0..32{
            let actual=super::super::scatter(&surface,n,1.,1.,&mut rng,&mut b,&cancel)?.unwrap();
            assert!(actual.delta);assert_eq!(actual.weight,0.9);
            if actual.transmission{
                transmitted+=1;assert_eq!(actual.pdf,1.-reflectance);assert_eq!(actual.direction.0,[0.,0.,-1.]);
            }else{reflected+=1;assert_eq!(actual.pdf,reflectance);assert_eq!(actual.direction.0,[0.,0.,1.]);}
        }
        assert!(reflected>0&&transmitted>0);Ok(())
    }
}
