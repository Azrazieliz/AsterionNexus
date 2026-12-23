//! Bounded delta/ratio tracking of actual heterogeneous spectral coefficients.
//! The grid is a declared world-space trilinear field with vacuum outside its
//! bounds. Its conservative majorant is derived from all admitted coefficients,
//! not from an unverified caller promise. See PBRT 4e, Volume Scattering/Media
//! and Transmittance for the null-collision identities used here.
use super::{count,real,reserve,vec3,Budget,Medium,Ray,Result,Rng,V};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

pub(super) struct Grid{bounds:[V;2],dimensions:[usize;3],wavelengths:usize,absorption:Vec<f64>,scattering:Vec<f64>,anisotropy:Vec<f64>,emission:Option<Vec<f64>>,majorant:Vec<f64>}
pub(super) struct Collision{pub distance:f64,pub albedo:f64,pub anisotropy:f64}
pub(super) struct Segment{pub collision:Option<Collision>,pub emission:f64}
fn up(v:f64)->f64{if v==f64::INFINITY{return v;}if v==0.{return f64::from_bits(1);}f64::from_bits(if v>0.{v.to_bits()+1}else{v.to_bits()-1})}
fn down(v:f64)->f64{if v==f64::NEG_INFINITY{return v;}if v==0.{return -f64::from_bits(1);}f64::from_bits(if v>0.{v.to_bits()-1}else{v.to_bits()+1})}
fn ordered_divide(a:[f64;2],d:f64)->[f64;2]{if d>0.{[down(a[0]/d),up(a[1]/d)]}else{[down(a[1]/d),up(a[0]/d)]}}
pub(super) fn parse(medium:&Value,program:&Value,n:usize,total:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Grid>>{
    let Some(source)=medium.get("grid")else{return Ok(None);};
    if ["absorptionPerMeter","scatteringPerMeter","anisotropy","emissionRadiancePerMeter"].iter().any(|key|medium.get(*key).is_some()){return Err("E_INCONSISTENT: volume cannot silently replace a second homogeneous coefficient authority".into());}
    if source["interpolation"]!="trilinear"||source["outside"]!="vacuum"{return Err("E_TYPE: explicit heterogeneous field interpolation and outside policy".into());}
    if source.get("refractiveIndex").is_some(){return Err("E_UNSUPPORTED: gradient-index participating medium needs curved ray transport".into());}
    let rows=source["bounds"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual world-space volume bounds")?;let bounds=[vec3(&rows[0])?,vec3(&rows[1])?];
    for axis in 0..3{let extent=bounds[1].0[axis]-bounds[0].0[axis];if !extent.is_finite()||extent<=0.{return Err("E_TYPE: finite positive world-space volume extent".into());}}
    let rows=source["dimensions"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: complete three-dimensional coefficient lattice")?;let dimensions=[count(&rows[0])?,count(&rows[1])?,count(&rows[2])?];
    if dimensions.iter().any(|d|*d<2||*d>1usize<<30){return Err("E_TYPE: trilinear coefficient lattice dimensions".into());}
    let length=dimensions.iter().try_fold(n,|a,d|a.checked_mul(*d).ok_or("E_LIMIT: actual volume coefficient extent"))?;
    let emissive=source.get("emissionRadiancePerMeter");
    *total=total.checked_add(length.checked_mul(if emissive.is_some(){4}else{3}).ok_or("E_LIMIT: volume field admission")?).ok_or("E_LIMIT: volume field admission")?;
    if *total>count(&program["maximumVolumeValues"])?{return Err("E_BUDGET: actual heterogeneous coefficient values".into());}
    reserve(b,length,24)?;reserve(b,n,24)?;
    let mut absorption=Vec::new();let mut scattering=Vec::new();let mut anisotropy=Vec::new();let mut max_a=vec![0f64;n];let mut max_s=vec![0f64;n];
    for(field,target)in[("absorptionPerMeter",&mut absorption),("scatteringPerMeter",&mut scattering),("anisotropy",&mut anisotropy)]{
        let rows=source[field].as_array().filter(|v|v.len()==length).ok_or("E_TYPE: complete actual voxel-major spectral field")?;target.try_reserve_exact(length)?;
        for(index,v)in rows.iter().enumerate(){b.charge(1,c)?;let v=real(v)?;if field=="anisotropy"{if v.abs()>=1.{return Err("E_TYPE: nonsingular actual heterogeneous phase anisotropy".into());}}
            else if v<0.{return Err("E_TYPE: nonnegative actual volume coefficient".into());}
            if field=="absorptionPerMeter"{max_a[index%n]=max_a[index%n].max(v);}else if field=="scatteringPerMeter"{max_s[index%n]=max_s[index%n].max(v);}target.push(v);
        }
    }
    let emission=if let Some(source)=emissive{let rows=source.as_array().filter(|v|v.len()==length).ok_or("E_TYPE: complete actual volumetric emission field")?;reserve(b,length,8)?;
        let mut values=Vec::new();values.try_reserve_exact(length)?;for value in rows{b.charge(1,c)?;let value=real(value)?;if value<0.{return Err("E_TYPE: nonnegative actual volume emission".into());}values.push(value);}Some(values)}else{None};
    let mut majorant=Vec::new();majorant.try_reserve_exact(n)?;
    for(w,(a,s))in max_a.into_iter().zip(max_s).enumerate(){let sum=a+s;if !sum.is_finite(){return Err("E_NUMERIC: volume extinction majorant overflow".into());}let mut bound=if sum==0.{0.}else{up(sum)};
        if bound==0.{if let Some(emission)=&emission{b.charge((length/n)as u64,c)?;if emission.iter().skip(w).step_by(n).any(|e|*e>0.){
            let rates=program["emissionSamplingRatePerMeter"].as_array().filter(|v|v.len()==n).ok_or("E_TYPE: purely emissive grid needs its actual spectral numerical sampling rate")?;
            bound=real(&rates[w])?;if bound<=0.{return Err("E_TYPE: positive pure-emission tracking rate".into());}
        }}}
        if !bound.is_finite(){return Err("E_NUMERIC: no finite enclosing volume majorant".into());}majorant.push(bound);}
    b.release((n as u64)*16);
    Ok(Some(Grid{bounds,dimensions,wavelengths:n,absorption,scattering,anisotropy,emission,majorant}))
}
impl Grid{
    fn interval(&self,ray:Ray,maximum:f64)->Result<Option<[f64;2]>>{
        let mut low=0f64;let mut high=maximum;
        for axis in 0..3{let d=ray.direction.0[axis];let origin=ray.origin.0[axis];
            if d==0.{if origin<self.bounds[0].0[axis]||origin>self.bounds[1].0[axis]{return Ok(None);}continue;}
            let a=self.bounds[0].0[axis]-origin;let z=self.bounds[1].0[axis]-origin;
            let a=ordered_divide([down(a),up(a)],d);let z=ordered_divide([down(z),up(z)],d);
            low=low.max(a[0].min(z[0]));high=high.min(a[1].max(z[1]));if low>=high{
                if low==f64::INFINITY&&high==f64::INFINITY{return Err("E_NUMERIC: volume support lies outside finite ray parameters".into());}return Ok(None);}
        }if !low.is_finite()||!high.is_finite(){return Err("E_NUMERIC: finite physical volume interval cannot be represented".into());}Ok(Some([low,high]))
    }
    fn coefficients(&self,point:V,w:usize,b:&mut Budget,c:&AtomicBool)->Result<[f64;4]>{
        b.charge(128,c)?;if point.0.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: volume sample position overflow".into());}
        if(0..3).any(|axis|point.0[axis]<self.bounds[0].0[axis]||point.0[axis]>self.bounds[1].0[axis]){return Ok([0.;4]);}
        let mut lo=[0usize;3];let mut weight=[0.;3];for axis in 0..3{let t=(point.0[axis]-self.bounds[0].0[axis])/(self.bounds[1].0[axis]-self.bounds[0].0[axis])*(self.dimensions[axis]-1)as f64;
            lo[axis]=(libm::floor(t)as usize).min(self.dimensions[axis]-2);weight[axis]=(t-lo[axis]as f64).clamp(0.,1.);}
        // A rounded convex interpolation is kept inside its actual endpoint
        // interval. This guarantees the admitted majorant for the implemented
        // binary64 field without an arbitrary tolerance or negative null rate.
        let lerp=|a:f64,z:f64,t:f64|((1.-t)*a+t*z).clamp(a.min(z),a.max(z));
        let at=|data:&[f64],x:usize,y:usize,z:usize|data[(((lo[2]+z)*self.dimensions[1]+lo[1]+y)*self.dimensions[0]+lo[0]+x)*self.wavelengths+w];
        let sample=|data:&[f64]|{let mut plane=[0.;2];for z in 0..2{let a=lerp(at(data,0,0,z),at(data,1,0,z),weight[0]);let d=lerp(at(data,0,1,z),at(data,1,1,z),weight[0]);plane[z]=lerp(a,d,weight[1]);}lerp(plane[0],plane[1],weight[2])};
        let result=[sample(&self.absorption),sample(&self.scattering),sample(&self.anisotropy),self.emission.as_ref().map(|emission|sample(emission)).unwrap_or(0.)];
        if result.iter().any(|v|!v.is_finite())||result[0]+result[1]>self.majorant[w]{return Err("E_NUMERIC: actual volume field exceeded its admitted majorant".into());}Ok(result)
    }
}
impl Medium{
    /// Sample a real collision using an admitted Poisson majorant; rejected
    /// null events remain internal numerical work, not fake path bounces.
    pub(super) fn segment(&self,ray:Ray,maximum:f64,w:usize,steps:usize,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<Segment>{
        let empty=||Segment{collision:None,emission:0.};
        let Some(grid)=&self.grid else{let extinction=self.absorption[w]+self.scattering[w];if extinction==0.{let emission=if self.emission[w]==0.{0.}else{self.emission[w]*maximum};if !emission.is_finite(){return Err("E_NUMERIC: divergent or unrepresentable unabsorbed volume emission".into());}return Ok(Segment{collision:None,emission});}
            let distance=-libm::log(rng.next(b,c)?)/extinction;
            if !distance.is_finite()||distance<=0.{if distance==f64::INFINITY&&maximum.is_finite(){return Ok(empty());}return Err("E_NUMERIC: homogeneous free-flight resolution".into());}
            if distance>=maximum{return Ok(empty());}let emission=self.emission[w]/extinction;if !emission.is_finite(){return Err("E_NUMERIC: volumetric emission event weight".into());}
            return Ok(Segment{collision:Some(Collision{distance,albedo:self.scattering[w]/extinction,anisotropy:self.g[w]}),emission});};
        let rate=grid.majorant[w];if rate==0.{return Ok(empty());}let Some([mut position,end])=grid.interval(ray,maximum)?else{return Ok(empty());};let mut emission=0.;
        for _ in 0..steps{b.charge(1,c)?;let next=position-libm::log(rng.next(b,c)?)/rate;if next>=end{return Ok(Segment{collision:None,emission});}if !next.is_finite()||next<=position{return Err("E_NUMERIC: heterogeneous free-flight position cannot advance".into());}position=next;
            let [a,s,g,e]=grid.coefficients(ray.origin.add(ray.direction.scale(position)),w,b,c)?;let extinction=a+s;
            emission+=e/rate;if !emission.is_finite(){return Err("E_NUMERIC: actual null-event volume emission overflow".into());}
            if rng.next(b,c)?<extinction/rate{return Ok(Segment{collision:Some(Collision{distance:position,albedo:s/extinction,anisotropy:g}),emission});}
        }Err("E_BUDGET: heterogeneous collision tracking limit; no completed path was fabricated".into())
    }
    /// Independent ratio-tracking estimate of segment transmittance. This is
    /// not labeled an exact optical-depth integral or a measured certainty.
    pub(super) fn transmittance(&self,ray:Ray,maximum:f64,w:usize,steps:usize,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let Some(grid)=&self.grid else{let extinction=self.absorption[w]+self.scattering[w];return Ok(if extinction==0.{1.}else{libm::exp(-extinction*maximum)});};
        let rate=grid.majorant[w];if rate==0.{return Ok(1.);}let Some([mut position,end])=grid.interval(ray,maximum)?else{return Ok(1.);};let mut value=1.;
        for _ in 0..steps{b.charge(1,c)?;let next=position-libm::log(rng.next(b,c)?)/rate;if next>=end{return Ok(value);}if !next.is_finite()||next<=position{return Err("E_NUMERIC: ratio tracking position cannot advance".into());}position=next;
            let[a,s,_,_]=grid.coefficients(ray.origin.add(ray.direction.scale(position)),w,b,c)?;value*=1.-(a+s)/rate;
            if !value.is_finite()||value<0.{return Err("E_NUMERIC: actual volume transmittance estimate".into());}if value==0.{return Ok(0.);}
        }Err("E_BUDGET: volume transmittance tracking limit; estimate is unfinished".into())
    }
}

#[cfg(test)]
mod deferred_radiometric_tests{
    use super::*;
    use serde_json::json;
    fn medium(b:&mut Budget,c:&AtomicBool)->Medium{
        // sigma_a(z)=2z on [0,1]; its independent analytic optical depth is 1.
        let coefficients=(0..8).flat_map(|voxel|[if voxel>=4{2.}else{0.};2]).collect::<Vec<_>>();
        let source=json!({"grid":{"bounds":[[-1.,-1.,0.],[1.,1.,1.]],"dimensions":[2,2,2],"interpolation":"trilinear","outside":"vacuum",
            "absorptionPerMeter":coefficients,"scatteringPerMeter":vec![0.;16],"anisotropy":vec![0.;16]}});
        Medium{absorption:vec![],scattering:vec![],g:vec![],eta:vec![1.;2],emission:vec![],grid:parse(&source,&json!({"maximumVolumeValues":48}),2,&mut 0,b,c).unwrap()}
    }
    #[test]
    fn later_heterogeneous_tracking_matches_independent_beer_lambert_integral(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);let medium=medium(&mut b,&c);let ray=Ray{origin:V([0.,0.,0.]),direction:V([0.,0.,1.])};
        let n=16384usize;let mut mean=0.;let mut m2=0.;let mut survivors=0usize;
        for sample in 0..n{let mut seed=[0u8;32];seed[..8].copy_from_slice(&(sample as u64).to_le_bytes());let mut rng=Rng{seed,counter:0};
            let estimate=medium.transmittance(ray,1.,0,1024,&mut rng,&mut b,&c).unwrap();let difference=estimate-mean;mean+=difference/(sample+1)as f64;m2+=difference*(estimate-mean);
            if medium.segment(ray,1.,0,1024,&mut rng,&mut b,&c).unwrap().collision.is_none(){survivors+=1;}
        }
        let reference=libm::exp(-1.);let standard_error=libm::sqrt(m2/((n-1)*n)as f64);
        assert!((mean-reference).abs()<8.*standard_error+1e-4);
        assert!((survivors as f64/n as f64-reference).abs()<8.*libm::sqrt(reference*(1.-reference)/n as f64));
        assert_eq!(medium.transmittance(Ray{origin:V([2.,0.,0.]),direction:V([0.,0.,1.])},1.,0,1024,&mut Rng{seed:[3;32],counter:0},&mut b,&c).unwrap(),1.);
    }
    #[test]
    fn later_unfinished_volume_work_never_reports_a_completed_estimate(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);let medium=medium(&mut b,&c);let ray=Ray{origin:V([0.,0.,0.]),direction:V([0.,0.,1.])};
        assert!(medium.transmittance(ray,1.,0,0,&mut Rng{seed:[4;32],counter:0},&mut b,&c).is_err());
        assert!(medium.segment(ray,1.,0,1024,&mut Rng{seed:[4;32],counter:0},&mut b,&AtomicBool::new(true)).is_err());
    }
    #[test]
    fn later_pure_volume_emission_matches_independent_line_integral_without_absorption(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);let source=json!({"grid":{"bounds":[[-1.,-1.,0.],[1.,1.,1.]],"dimensions":[2,2,2],"interpolation":"trilinear","outside":"vacuum",
            "absorptionPerMeter":vec![0.;16],"scatteringPerMeter":vec![0.;16],"anisotropy":vec![0.;16],"emissionRadiancePerMeter":vec![3.;16]}});
        let mut total=0;let medium=Medium{absorption:vec![],scattering:vec![],g:vec![],eta:vec![1.;2],emission:vec![],
            grid:parse(&source,&json!({"maximumVolumeValues":64,"emissionSamplingRatePerMeter":[2.,2.]}),2,&mut total,&mut b,&c).unwrap()};
        let ray=Ray{origin:V([0.,0.,0.]),direction:V([0.,0.,1.])};let mut mean=0.;let mut m2=0.;let count=16384usize;
        for sample in 0..count{let mut seed=[0u8;32];seed[..8].copy_from_slice(&(sample as u64).to_le_bytes());let segment=medium.segment(ray,1.,0,1024,&mut Rng{seed,counter:0},&mut b,&c).unwrap();
            assert!(segment.collision.is_none());let delta=segment.emission-mean;mean+=delta/(sample+1)as f64;m2+=delta*(segment.emission-mean);}
        assert!((mean-3.).abs()<8.*libm::sqrt(m2/((count-1)*count)as f64)+1e-4);
        let homogeneous=Medium{absorption:vec![0.],scattering:vec![0.],g:vec![0.],eta:vec![1.],emission:vec![3.],grid:None};
        assert_eq!(homogeneous.segment(ray,2.,0,1,&mut Rng{seed:[5;32],counter:0},&mut b,&c).unwrap().emission,6.);
        assert!(homogeneous.segment(ray,f64::INFINITY,0,1,&mut Rng{seed:[5;32],counter:0},&mut b,&c).is_err());
    }
}
