//! Generic weighted 3D-to-2D affine estimation, with disjoint held-out points.
//! The caller owns point selection, semantic correspondence and calibration.
//! No domain-specific labels, evidence acquisition, or file authority lives here.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
struct Sample { point:[f64;3], image:[f64;2], sigma:[f64;2] }
#[derive(Clone,Copy)]
struct Axis { slope:[f64;3], offset:f64, determinant:f64 }
fn scalar(v:&Value)->Result<f64>{
    let x=v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: finite affine scalar")?;
    Ok(x)
}
fn vector<const N:usize>(v:&Value)->Result<[f64;N]>{
    let a=v.as_array().filter(|a|a.len()==N).ok_or("E_TYPE: affine vector extent")?;
    let mut out=[0.;N];for (i,x) in a.iter().enumerate(){out[i]=scalar(x)?;}Ok(out)
}
fn sample(v:&Value)->Result<Sample>{
    let point=vector(&v["point"])?;let image=vector(&v["image"])?;let sigma=vector::<2>(&v["sigma"])?;
    if sigma.iter().any(|s|*s<=0.){return Err("E_RANGE: positive observation uncertainty".into());}
    Ok(Sample{point,image,sigma})
}
fn dot(a:[f64;3],b:[f64;3])->f64{(0..3).map(|i|a[i]*b[i]).sum()}
fn cross(a:[f64;3],b:[f64;3])->[f64;3]{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn length(a:[f64;3])->f64{dot(a,a).sqrt()}
fn sub(a:[f64;3],b:[f64;3])->[f64;3]{std::array::from_fn(|i|a[i]-b[i])}
fn normalized(p:[f64;3],center:[f64;3],scale:f64)->[f64;3]{std::array::from_fn(|i|(p[i]-center[i])/scale)}
fn axis(samples:&[Sample],center:[f64;3],scale:f64,k:usize,minimum_det:f64,budget:&mut Budget,cancel:&AtomicBool)->Result<Option<Axis>>{
    let mut min_sigma=f64::INFINITY;for s in samples{budget.charge(1,cancel)?;min_sigma=min_sigma.min(s.sigma[k]);}
    let mut total=0.;let mut mean=[0.;3];let mut target=0.;
    for s in samples{
        budget.charge(24,cancel)?;
        let w=(min_sigma/s.sigma[k]).powi(2);let p=normalized(s.point,center,scale);
        total+=w;target+=w*s.image[k];for i in 0..3{mean[i]+=w*p[i];}
    }
    if !total.is_finite()||total<=0.{return Ok(None);}
    let mean=mean.map(|x|x/total);let target=target/total;
    let mut covariance=[[0.;3];3];let mut rhs=[0.;3];
    for s in samples{
        budget.charge(80,cancel)?;
        let w=(min_sigma/s.sigma[k]).powi(2)/total;
        let p=sub(normalized(s.point,center,scale),mean);let y=s.image[k]-target;
        for i in 0..3{rhs[i]+=w*p[i]*y;for j in 0..3{covariance[i][j]+=w*p[i]*p[j];}}
    }
    // Covariance is symmetric; the adjugate columns are also its rows.
    let adj=[cross(covariance[1],covariance[2]),cross(covariance[2],covariance[0]),cross(covariance[0],covariance[1])];
    let det=dot(covariance[0],adj[0]);
    if !det.is_finite()||det<minimum_det{return Ok(None);}
    let slope=adj.map(|r|dot(r,rhs)/det);
    let offset=target-dot(slope,mean);
    if slope.iter().any(|v|!v.is_finite())||!offset.is_finite(){return Ok(None);}
    Ok(Some(Axis{slope,offset,determinant:det}))
}
fn residual(s:Sample,center:[f64;3],scale:f64,axes:[Axis;2])->Result<([f64;2],[f64;2],f64)>{
    let p=normalized(s.point,center,scale);
    let predicted=axes.map(|a|dot(a.slope,p)+a.offset);
    let errors=std::array::from_fn(|i|(predicted[i]-s.image[i])/s.sigma[i]);
    let squared=errors.iter().map(|x|x*x).sum::<f64>();
    if predicted.iter().any(|v|!v.is_finite())||!squared.is_finite(){return Err("E_NUMERIC: affine residual outside finite domain".into());}
    Ok((predicted,errors,squared))
}
fn unavailable(reason:&str)->Value{json!({"state":"unresolved","reason":reason})}

pub fn fit(fitting:&Value,heldout:&Value,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let fit=fitting.as_array().ok_or("E_TYPE: fitting sample array")?;
    let heldout=heldout.as_array().ok_or("E_TYPE: held-out sample array")?;
    let minimum_det=scalar(&policy["minimum_covariance_determinant"])?;
    let maximum_fit=scalar(&policy["maximum_fit_rms"])?;
    let minimum_sep=scalar(&policy["minimum_axis_separation"])?;
    if minimum_det<=0.||maximum_fit<=0.||minimum_sep<=0.||minimum_sep>=1.{
        return Err("E_RANGE: affine calibration bounds".into());
    }
    let minimum_fit=usize::try_from(policy["minimum_fit_anchors"].as_u64().ok_or("E_TYPE: fitting support minimum")?)?;
    let minimum_heldout=usize::try_from(policy["minimum_heldout_anchors"].as_u64().ok_or("E_TYPE: held-out support minimum")?)?;
    if minimum_fit<4||minimum_heldout==0{return Err("E_RANGE: affine support minima".into());}
    if fit.len()<minimum_fit||heldout.len()<minimum_heldout{return Ok(unavailable("insufficient-independent-anchor-support"));}
    let count=fit.len().checked_add(heldout.len()).ok_or("E_LIMIT: affine sample count")?;
    let bytes=(count as u64).checked_mul(4096).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: affine sample and result memory")?;
    budget.reserve(bytes)?;
    let mut samples=Vec::new();samples.try_reserve_exact(fit.len())?;
    // Center relative to a real reference point to avoid summing large offsets.
    let origin=sample(&fit[0])?.point;let mut center=[0.;3];
    for row in fit{budget.charge(24,cancel)?;let s=sample(row)?;
        for i in 0..3{center[i]+=(s.point[i]-origin[i])/fit.len()as f64;}samples.push(s);}
    for i in 0..3{center[i]+=origin[i];}
    if center.iter().any(|x|!x.is_finite()){return Ok(unavailable("nonfinite-source-coordinate-span"));}
    let mut scale=0f64;for s in &samples{budget.charge(6,cancel)?;for d in sub(s.point,center){scale=scale.max(d.abs());}}
    if !scale.is_finite()||scale<=0.{return Ok(unavailable("degenerate-source-coordinate-span"));}
    let Some(x)=axis(&samples,center,scale,0,minimum_det,budget,cancel)? else{return Ok(unavailable("rank-deficient-horizontal-fit"));};
    let Some(y)=axis(&samples,center,scale,1,minimum_det,budget,cancel)? else{return Ok(unavailable("rank-deficient-vertical-fit"));};
    let lx=length(x.slope);let ly=length(y.slope);
    if lx<=0.||ly<=0.||!lx.is_finite()||!ly.is_finite(){return Ok(unavailable("degenerate-camera-axes"));}
    let separation=length(cross(x.slope.map(|v|v/lx),y.slope.map(|v|v/ly)));
    if !separation.is_finite()||separation<minimum_sep{return Ok(unavailable("parallel-camera-axes"));}
    let axes=[x,y];let mut fit_rows=Vec::new();fit_rows.try_reserve_exact(samples.len())?;
    let mut error=0.;
    for s in &samples{
        budget.charge(32,cancel)?;let (predicted,normalized_errors,squared)=residual(*s,center,scale,axes)?;
        error+=squared;fit_rows.push(json!({"predicted":predicted,"normalizedErrors":normalized_errors,"squaredError":squared}));
    }
    let rms=(error/(2.*samples.len()as f64)).sqrt();
    if !rms.is_finite()||rms>maximum_fit{return Ok(unavailable("fit-outside-calibrated-residual-domain"));}
    let mut predictions=Vec::new();predictions.try_reserve_exact(heldout.len())?;
    for row in heldout{
        budget.charge(32,cancel)?;let (predicted,normalized_errors,squared)=residual(sample(row)?,center,scale,axes)?;
        predictions.push(json!({"predicted":predicted,"normalizedErrors":normalized_errors,"squaredError":squared}));
    }
    Ok(json!({"state":"fitted","center":center,"scale":scale,"axes":axes.map(|a|json!({"slope":a.slope,"offset":a.offset,"determinant":a.determinant})),
        "axisSeparation":separation,"fitRms":rms,"fit":fit_rows,"heldout":predictions,
        "numericPolicy":"normalized-weighted-affine-covariance/v1"}))
}
