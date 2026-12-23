//! Passive frequency-dependent specular reflection using a band interpolation
//! specified in normalized cosine frequency. The only phase supplied by this
//! mechanism is exact linear phase (plus a possible pressure sign inversion).
use super::{amount,number,size};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

const MAXIMUM_NUMERICAL_DEGREE:usize=24;

pub(super) struct Spectrum {
    pub delay:usize,
    degree:usize,
    width:usize,
    index:Vec<Option<usize>>,
    coefficients:Vec<f64>,
    a:Vec<f64>,
    b:Vec<f64>,
    bytes:u64,
}
fn width(degree:usize)->Result<usize>{degree.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or_else(||"E_LIMIT: spectral acoustic impulse extent".into())}
fn sum_bytes(parts:&[u64])->Result<u64>{parts.iter().try_fold(0u64,|sum,n|sum.checked_add(*n).ok_or_else(||"E_LIMIT: spectral room live workspace".into()))}

pub(crate) fn primary_basis(degree:usize,k:usize,a:&mut[f64],b:&mut[f64],budget:&mut Budget,c:&AtomicBool)->Result<()> {
    a.fill(0.);
    a[0]=1.;
    let mut weight=1u64;
    for i in 0..degree {
        let w=2*i+1;
        b[..w+2].fill(0.);
        let end=if i<k{-0.25}else{0.25};
        for j in 0..w {
            budget.charge(6,c)?;
            b[j]+=a[j]*end;
            b[j+1]+=a[j]*0.5;
            b[j+2]+=a[j]*end;
        }
        a[..w+2].copy_from_slice(&b[..w+2]);
        if i<k {weight=weight.checked_mul((degree-i) as u64).ok_or("E_LIMIT: spectral material binomial coefficient")?/((i+1) as u64);}
    }
    for x in a {budget.charge(2,c)?;*x*=weight as f64;}
    Ok(())
}
impl Spectrum {
    pub(super) fn read(room:&Value, facets:&[Value], diffuse_at:impl Fn(usize)->f64, order:usize, maximum_samples:usize,
        profile:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let degree_value=&room["spectralReflectionDegree"];
        let mut active=0usize;
        for facet in facets{
            budget.charge(2,c)?;
            if !facet["spectralSpecularPressure"].is_null(){active+=1;}
        }
        if degree_value.is_null()&&active==0{return Ok(None);}
        let degree=size(degree_value)?;
        let delay=degree.checked_mul(order).ok_or("E_LIMIT: accumulated specular material filter delay")?;
        if active==0||degree==0||degree>MAXIMUM_NUMERICAL_DEGREE||degree>size(&profile["maximumSpectralDegree"])?
            ||delay>=maximum_samples||delay>size(&profile["maximumSpectralDelaySamples"])?{
            return Err("E_SCOPE: admitted acoustic spectral profile and reflection frontier".into());
        }
        let width=width(degree)?;
        let path_width=width_for_path(delay)?;
        let coefficients=active.checked_mul(width).ok_or("E_LIMIT: spectral facet cache extent")?;
        let basis_count=(degree+1).checked_mul(width).ok_or("E_LIMIT: spectral partition basis")?;
        let bytes=sum_bytes(&[amount(facets.len(),std::mem::size_of::<Option<usize>>())?,amount(coefficients,8)?,amount(path_width,16)?])?;
        let scratch=sum_bytes(&[amount(width,16)?,amount(basis_count,8)?])?;
        budget.reserve(bytes)?;
        budget.reserve(scratch)?;
        let mut index=Vec::with_capacity(facets.len());
        let mut taps=vec![0.;coefficients];
        let mut basis=vec![0.;basis_count];
        let mut x=vec![0.;width];
        let mut y=vec![0.;width];
        for (k,row) in basis.chunks_exact_mut(width).enumerate(){
            primary_basis(degree,k,&mut x,&mut y,budget,c)?;
            row.copy_from_slice(&x);
        }
        let mut start=0;
        for (i,facet) in facets.iter().enumerate(){
            if facet["spectralSpecularPressure"].is_null(){index.push(None);continue;}
            if !facet["effectiveSpecularPressureReflection"].is_null(){
                return Err("E_SCOPE: scalar specular fit and spectral specular reflection cannot both control a facet".into());
            }
            let values=facet["spectralSpecularPressure"].as_array().filter(|v|v.len()==degree+1)
                .ok_or("E_SHAPE: spectral facet pressure controls on common Bernstein degree")?;
            index.push(Some(start));
            let dry=diffuse_at(i);
            let mut max_pressure=0f64;
            for (row,v) in basis.chunks_exact(width).zip(values){
                let pressure=number(v)?;
                if pressure.abs()>1.||pressure*pressure+dry>1.+16.*f64::EPSILON{
                    return Err("E_STABILITY: every spectral pressure control and retained diffuse response must be passive".into());
                }
                max_pressure=max_pressure.max(pressure.abs());
                for (ak,bk) in taps[start..start+width].iter_mut().zip(row){
                    budget.charge(3,c)?;
                    *ak+=pressure*bk;
                }
            }
            // Independent endpoint/phase checks of the materialization. At
            // DC/Nyquist only one Bernstein basis polynomial is nonzero.
            let row=&taps[start..start+width];
            let dc=row.iter().sum::<f64>();
            let nyquist=row.iter().enumerate().map(|(i,x)|if (i+degree)%2==0{*x}else{-*x}).sum::<f64>();
            let tol=256.*f64::EPSILON*(degree+1) as f64*max_pressure.max(f64::MIN_POSITIVE);
            budget.charge(amount(width,8)?,c)?;
            if (dc-number(&values[0])?).abs()>tol||(nyquist-number(&values[degree])?).abs()>tol
                ||row.iter().zip(row.iter().rev()).any(|(x,y)|(x-y).abs()>tol) {
                return Err("E_NUMERIC: materialized spectral FIR does not preserve independent phase or endpoint checks".into());
            }
            start+=width;
        }
        drop((x,y,basis));
        budget.release(scratch);
        Ok(Some(Self{delay,degree,width,index,coefficients:taps,a:vec![0.;path_width],b:vec![0.;path_width],bytes}))
    }

    pub(super) fn path(&mut self, sequence:&[usize],budget:&mut Budget,c:&AtomicBool)->Result<(&[f64],usize)>{
        let mut n=1usize;
        self.a[0]=1.;
        let mut delay=0usize;
        for &face in sequence {
            let Some(i)=self.index[face] else {continue;};
            let row=&self.coefficients[i..i+self.width];
            let after=n.checked_add(self.width-1).filter(|n|*n<=self.a.len()).ok_or("E_LIMIT: admitted spectral path")?;
            self.b[..after].fill(0.);
            for (i,x) in self.a[..n].iter().enumerate(){
                for (j,y) in row.iter().enumerate(){
                    budget.charge(3,c)?;
                    self.b[i+j]+=x*y;
                }
            }
            std::mem::swap(&mut self.a,&mut self.b);
            n=after;
            delay+=self.degree;
        }
        Ok((&self.a[..n],delay))
    }

    pub(super) fn receipt(&self)->Value{
        json!({"method":"passive-Bernstein-cosine-pressure-FIR",
            "materialCoordinate":"x=(1-cos(2*pi*f/sampleRate))/2",
            "phase":"symmetric-linear-phase-with-sign-inversion; dispersive phase is not identified",
            "commonMaterialCompensationDelaySamples":self.delay,"spectralDegree":self.degree,
            "frequencyDependentDiffuseResponse":false,"diffuseRayMixUsesBroadbandTracking":true,
            "pressureControlsAreDeclaredNotIndependentMeasurement":true})
    }

    pub(super) fn release(self,budget:&mut Budget){let bytes=self.bytes;drop(self);budget.release(bytes);}
}

fn width_for_path(delay:usize)->Result<usize>{width(delay)}

#[cfg(test)]
mod future_acceptance {
    use super::*;
    #[test]
    fn actual_frequency_response_matches_independently_evaluated_passive_polynomial()->Result<()>{
        let facets=json!([{"spectralSpecularPressure":[0.9,-0.4,0.2]}]);
        let room=json!({"spectralReflectionDegree":2});
        let policy=json!({"maximumSpectralDegree":8,"maximumSpectralDelaySamples":32});
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let mut s=Spectrum::read(&room,facets.as_array().unwrap(),|_|0.1,2,128,&policy,&mut b,&c)?.unwrap();
        let(h,delay)=s.path(&[0,0],&mut b,&c)?;
        assert_eq!(delay,4);
        for i in 0..129 {
            let w=std::f64::consts::PI*i as f64/128.;
            let x=(1.-w.cos())/2.;
            let expected=(0.9*(1.-x).powi(2)-0.8*x*(1.-x)+0.2*x*x).powi(2);
            let (re,im)=h.iter().enumerate().fold((0.,0.),|(re,im),(k,&a)|{
                let u=w*(k as f64-delay as f64);(re+a*u.cos(),im+a*u.sin())
            });
            assert!((re-expected).abs()<1e-12&&im.abs()<1e-12);
            assert!(re.abs()<=1.);
        }
        assert!(Spectrum::read(&room,facets.as_array().unwrap(),|_|0.8,2,128,&policy,&mut b,&c).is_err());
        Ok(())
    }
}
