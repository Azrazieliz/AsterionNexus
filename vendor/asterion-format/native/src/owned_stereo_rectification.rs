//! Work in an explicitly calibrated ideal raster without changing the saved
//! original, pretending the undistorted raster was original, or extrapolating
//! geometry beyond the independently witnessed distortion support.
use super::{cap,dot,finite_row,real,scale,sub,Budget,Camera,Result};
use image::{Rgba,RgbaImage};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use std::sync::atomic::AtomicBool;

pub(super) struct Map{raw:[f64;4],ideal:[f64;4],radial:[f64;3],tangent:[f64;2],radius:f64}
impl Map{
    pub(super) fn distorted(&self,p:[f64;2])->Option<[f64;2]>{
        let x=(p[0]-self.ideal[2])/self.ideal[0];let y=(p[1]-self.ideal[3])/self.ideal[1];
        let r=x*x+y*y;
        if !r.is_finite()||r>self.radius*self.radius{return None;}
        let alpha=1.+r*(self.radial[0]+r*(self.radial[1]+r*self.radial[2]));
        let d0=x*alpha+2.*self.tangent[0]*x*y+self.tangent[1]*(r+2.*x*x);
        let d1=y*alpha+self.tangent[0]*(r+2.*y*y)+2.*self.tangent[1]*x*y;
        let uv=[self.raw[0]*d0+self.raw[2],self.raw[1]*d1+self.raw[3]];
        uv.iter().all(|v|v.is_finite()).then_some(uv)
    }
}
fn rgb(image:&RgbaImage,[x,y]:[f64;2],minimum_alpha:u8)->Option<Rgba<u8>>{
    if x<0.||y<0.||x>=f64::from(image.width().saturating_sub(1))||y>=f64::from(image.height().saturating_sub(1)){return None;}
    let (a,z)=(x as u32,y as u32);let(u,v)=(x-f64::from(a),y-f64::from(z));
    let samples=[image.get_pixel(a,z).0,image.get_pixel(a+1,z).0,image.get_pixel(a,z+1).0,image.get_pixel(a+1,z+1).0];
    if samples.iter().any(|rgba|rgba[3]<minimum_alpha){return None;}
    let weights=[(1.-u)*(1.-v),u*(1.-v),(1.-u)*v,u*v];
    Some(Rgba(std::array::from_fn(|i|samples.into_iter().zip(weights).map(|(value,w)|f64::from(value[i])*w)
        .sum::<f64>().round().clamp(0.,255.)as u8)))
}
pub(super) fn rectify(image:RgbaImage,sha:&str,frame:&Value,rules:&Value,evidence:&Value,alpha:u8,
    b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,Value,Option<Map>)>{
    if evidence.is_null(){return Ok((image,Value::Null,None));}
    let dims=[image.width(),image.height()];
    if rules.is_null()||evidence["schema"]!="asterion.stereo-original-measured-lens/1"||evidence["sourceSha256"]!=sha||
        evidence["frame"]!=*frame||evidence["rawExtent"]!=json!(dims)||evidence["idealExtent"]!=json!(dims)||
        evidence["coordinateConvention"]!="top-left-pixel-centers-fixed-upright-original"||
        evidence["calibrationAuthority"]!="separately-measured-original-lens" {
        return Err("E_EVIDENCE: exact separately measured distortion on the oriented original".into());
    }
    let map=Map{raw:finite_row::<4>(&evidence["rawIntrinsics"])?,ideal:finite_row::<4>(&evidence["idealIntrinsics"])?,
        radial:finite_row::<3>(&evidence["radial"])?,tangent:finite_row::<2>(&evidence["tangent"])?,
        radius:real(&evidence["maximumCalibratedNormalizedRadius"])?};
    let tolerance=real(&rules["maximumWithheldResidualPixels"])?;
    let min_det=real(&rules["minimumMappingDifferentialMargin"])?;
    let min_coverage=real(&rules["minimumValidRasterFraction"])?;
    if map.raw[..2].iter().chain(&map.ideal[..2]).any(|v|*v<=0.||!v.recip().is_finite())||
        map.radius<=0.||map.radius>real(&rules["maximumNormalizedRadius"])?||tolerance<=0.||
        !(0. ..1.).contains(&min_det)||min_det==0.||!(0. ..=1.).contains(&min_coverage)||min_coverage==0.{
        return Err("E_RANGE: signed bounded independently calibrated lens map".into());
    }
    // A conservative operator-norm enclosure of the distortion differential
    // minus identity establishes one-to-one transport on the entire convex
    // admitted disc. Checking only sampled points could miss a folded map.
    let r2=map.radius*map.radius;
    let variation=3.*map.radial[0].abs()*r2+5.*map.radial[1].abs()*r2*r2+
        7.*map.radial[2].abs()*r2*r2*r2+16.*map.radius*(map.tangent[0].abs()+map.tangent[1].abs());
    if !variation.is_finite()||variation>=1.-min_det{
        return Err("E_UNACCEPTED: calibrated rectification cannot establish a one-to-one usable differential".into());
    }
    let minimum=cap(rules,"minimumWithheldLandmarks")?;
    let maximum=cap(rules,"maximumWithheldLandmarks")?;
    let held=evidence["withheld"].as_array().filter(|v|v.len()>=minimum&&v.len()<=maximum)
        .ok_or("E_EVIDENCE: disjoint measured lens validation landmarks")?;
    let fitted=evidence["fittingLandmarkIds"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .ok_or("E_EVIDENCE: exact measured lens fitting partition IDs")?;
    let largest=b.with_live_scope(|b|->Result<f64>{
        b.reserve(u64::try_from(held.len().checked_add(fitted.len()).ok_or("E_LIMIT: lens evidence count")?)?
            .checked_mul(512).ok_or("E_LIMIT: calibrated lens observation census")?)?;
        let mut ids=BTreeSet::new();let mut points=BTreeSet::new();let mut largest=0.0f64;
        for id in fitted {
            b.charge(96,c)?;
            if !ids.insert(id.as_str().filter(|x|!x.is_empty()&&x.len()<=128).ok_or("E_EVIDENCE: exact lens fitting landmark identity")?){
                return Err("E_EVIDENCE: duplicate calibrated lens landmark identity".into());
            }
        }
        for row in held{
            b.charge(224,c)?;
            let id=row["id"].as_str().filter(|x|!x.is_empty()&&x.len()<=128).ok_or("E_EVIDENCE: measured withheld lens landmark identity")?;
            let ideal=finite_row::<2>(&row["idealPixel"])?;let original=finite_row::<2>(&row["actualOriginalPixel"])?;
            if !ids.insert(id)||!points.insert(ideal.map(|x|if x==0.{0}else{x.to_bits()}))||
                ideal.into_iter().zip(dims).any(|(x,n)|x<0.||x>=f64::from(n))||rgb(&image,original,alpha).is_none(){
                return Err("E_EVIDENCE: original lens holdout overlaps fit or leaves actual visible pixels".into());
            }
            let projected=map.distorted(ideal).ok_or("E_EVIDENCE: independently observed lens point outside calibrated disc")?;
            let error=(projected[0]-original[0]).hypot(projected[1]-original[1]);
            if error>tolerance{return Err("E_UNACCEPTED: actual original withheld lens calibration residual".into());}
            largest=largest.max(error);
        }
        Ok(largest)
    })?;
    let count=u64::from(dims[0]).checked_mul(u64::from(dims[1])).ok_or("E_LIMIT: ideal working raster")?;
    b.reserve(count.checked_mul(4).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: original and transformed raster coexistence")?)?;
    let mut output=RgbaImage::new(dims[0],dims[1]);
    let mut present=0u64;
    for y in 0..dims[1]{
        b.charge(u64::from(dims[0]).checked_mul(160).ok_or("E_LIMIT: calibrated lens row work")?,c)?;
        for x in 0..dims[0]{
            if let Some(value)=map.distorted([f64::from(x),f64::from(y)]).and_then(|q|rgb(&image,q,alpha)){
                output.put_pixel(x,y,value);present+=1;
            }
        }
    }
    if (present as f64)<count as f64*min_coverage{
        return Err("E_UNACCEPTED: calibrated light transport leaves insufficient actual original overlap".into());
    }
    drop(image);b.release(count.checked_mul(4).ok_or("E_LIMIT: released raw original raster")?);
    Ok((output,json!({"authority":"measured-original-distortion-rectification","sourceSha256":sha,
        "workingRasterCoordinates":"calibrated-ideal-pixel-centers","idealIntrinsics":map.ideal,"originalIsRawUnchanged":true,
        "withheldOriginalLandmarks":held.len(),"maximumHeldOutResidualPixels":largest,
        "strictDifferentialMargin":1.-variation,"validDerivedPixels":present,"unsupportedPixelsLeftInvisible":true}),Some(map)))
}


pub(super) fn camera_gauge(report:&Value,camera:Camera)->Result<()>{
    if report.is_null(){return Ok(());}
    let [fx,fy,cx,cy]=finite_row::<4>(&report["idealIntrinsics"])?;
    let forward=camera.left[2];
    let axes=[scale(sub(camera.left[0],scale(forward,cx)),fx.recip()),
        scale(sub(camera.left[1],scale(forward,cy)),fy.recip()),forward];
    let bound=(0..3).flat_map(|i|(0..3).map(move |j|(dot(axes[i],axes[j])-if i==j{1.}else{0.}).abs())).fold(0.,f64::max);
    if !bound.is_finite()||bound>1.0e-6{return Err("E_EVIDENCE: actual metric camera must use the exact calibrated ideal lens gauges".into());}
    Ok(())
}

#[cfg(test)]
mod future_original_lens{
    use super::*;
    #[test]
    fn original_raster_is_resampled_only_inside_an_independently_witnessed_lens_map(){
        let c=AtomicBool::new(false);
        let source=RgbaImage::from_fn(30,30,|x,y|Rgba([(8*x)as u8,(8*y)as u8,4,255]));
        let p=[21.,21.,15.,15.];
        let model=Map{raw:p,ideal:p,radial:[0.12,0.,0.],tangent:[0.002,0.001],radius:0.9};
        let sha="a".repeat(64);let frame=json!("registered-metric-source");
        let points=[[7.,7.],[21.,7.],[7.,21.],[21.,21.]];
        let hold=points.into_iter().enumerate().map(|(i,xy)|json!({"id":format!("official-holdout:{i}"),
            "idealPixel":xy,"actualOriginalPixel":model.distorted(xy).unwrap()})).collect::<Vec<_>>();
        let mut signed=json!({"schema":"asterion.stereo-original-measured-lens/1","sourceSha256":sha,"frame":frame,
            "rawExtent":[30,30],"idealExtent":[30,30],"coordinateConvention":"top-left-pixel-centers-fixed-upright-original",
            "calibrationAuthority":"separately-measured-original-lens","rawIntrinsics":p,"idealIntrinsics":p,
            "radial":model.radial,"tangent":model.tangent,"maximumCalibratedNormalizedRadius":0.9,
            "withheld":hold,"fittingLandmarkIds":["official-fit:0"]});
        let rules=json!({"maximumWithheldResidualPixels":0.25,"minimumMappingDifferentialMargin":0.3,
            "maximumNormalizedRadius":1.0,"minimumValidRasterFraction":0.4,
            "minimumWithheldLandmarks":4,"maximumWithheldLandmarks":30});
        let run=|e|rectify(source.clone(),&sha,&frame,&rules,e,255,&mut Budget::new(1<<24,1<<30),&c);
        let (actual,receipt,_)=run(&signed).unwrap();
        let uv=model.distorted([21.,21.]).unwrap();
        assert_eq!(*actual.get_pixel(21,21),rgb(&source,uv,255).unwrap());
        assert_eq!(*actual.get_pixel(0,0),Rgba([0,0,0,0]));
        assert!(camera_gauge(&receipt,Camera::new(&json!([[21.,0.,15.,0.],[0.,21.,15.,0.],[0.,0.,1.,0.]])).unwrap()).is_ok());
        assert!(camera_gauge(&receipt,Camera::new(&json!([[23.,0.,15.,0.],[0.,21.,15.,0.],[0.,0.,1.,0.]])).unwrap()).is_err());
        let mut wrong_landmark=signed.clone();
        wrong_landmark["withheld"][0]["actualOriginalPixel"][0]=json!(5.);
        assert!(run(&wrong_landmark).is_err());
        let mut wrong_lens=signed.clone();
        wrong_lens["radial"][0]=json!(-1.);
        assert!(run(&wrong_lens).is_err());
    }
}
