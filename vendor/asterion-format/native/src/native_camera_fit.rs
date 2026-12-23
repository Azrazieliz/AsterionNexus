//! Bounded weighted projective camera estimation from actual 3D/2D pairs.
//! Semantic correspondence, pixel support and all admission thresholds belong
//! to the file-owned caller. Held-out pairs never enter the solve.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
type Matrix=[[f64;4];3];
#[derive(Clone,Copy)]struct Sample{point:[f64;3],image:[f64;2],sigma:[f64;2]}
fn real(value:&Value)->Result<f64>{value.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite camera scalar".into())}
fn positive(value:&Value)->Result<f64>{let x=real(value)?;if x<=0.{return Err("E_RANGE: positive camera policy".into());}Ok(x)}
fn count(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().filter(|n|*n>0).ok_or("E_TYPE: positive camera bound")?)?)}
fn vector<const N:usize>(value:&Value)->Result<[f64;N]>{let row=value.as_array().filter(|row|row.len()==N).ok_or("E_TYPE: camera vector")?;
    let mut result=[0.;N];for(index,item)in row.iter().enumerate(){result[index]=real(item)?;}Ok(result)}
fn sample(value:&Value)->Result<Sample>{let sigma=vector::<2>(&value["sigma"])?;if sigma.iter().any(|x|*x<=0.){return Err("E_RANGE: actual camera observation uncertainty".into());}
    Ok(Sample{point:vector(&value["point"])?,image:vector(&value["image"])?,sigma})}
fn unresolved(reason:&str)->Value{json!({"state":"unresolved","reason":reason,"calibrationEstablished":false})}
fn project(matrix:&Matrix,point:[f64;3],depth:f64)->Option<([f64;2],f64)>{
    let h:[f64;3]=std::array::from_fn(|row|matrix[row][3]+(0..3).map(|column|matrix[row][column]*point[column]).sum::<f64>());
    if h.iter().any(|x|!x.is_finite())||h[2]<=depth{return None;}
    let image=[h[0]/h[2],h[1]/h[2]];if image.iter().any(|x|!x.is_finite()){None}else{Some((image,h[2]))}
}
fn residual(matrix:&Matrix,values:&[Sample],depth:f64,budget:&mut Budget,cancel:&AtomicBool)->Result<Option<(f64,Vec<Value>)>>{
    let mut rows=Vec::with_capacity(values.len());let mut squared=0.;
    for row in values{budget.charge(48,cancel)?;let Some((predicted,_))=project(matrix,row.point,depth)else{return Ok(None)};
        let errors:[f64;2]=std::array::from_fn(|axis|(predicted[axis]-row.image[axis])/row.sigma[axis]);
        let sum=errors.iter().map(|x|x*x).sum::<f64>();if !sum.is_finite(){return Ok(None);}squared+=sum;
        rows.push(json!({"predicted":predicted,"normalizedErrors":errors,"squaredError":sum}));
    }
    let rms=(squared/(2.*values.len()as f64)).sqrt();Ok(if rms.is_finite(){Some((rms,rows))}else{None})
}
fn smallest_eigen(mut normal:[[f64;12];12],sweeps:usize,tolerance:f64,rank:f64,budget:&mut Budget,cancel:&AtomicBool)->Result<Option<[f64;12]>>{
    let mut vectors=[[0.;12];12];for(index,row)in vectors.iter_mut().enumerate(){row[index]=1.;}
    let mut converged=false;
    for _ in 0..sweeps{
        let mut largest=0f64;let mut diagonal=0f64;
        for i in 0..12{diagonal=diagonal.max(normal[i][i].abs());for j in i+1..12{largest=largest.max(normal[i][j].abs());}}
        budget.charge(156,cancel)?;
        if !diagonal.is_finite()||diagonal<=0.{return Ok(None);}
        if largest<=tolerance*diagonal{converged=true;break;}
        for p in 0..11{for q in p+1..12{
            budget.charge(192,cancel)?;let off=normal[p][q];if off.abs()<=tolerance*diagonal{continue;}
            let tau=(normal[q][q]-normal[p][p])/(2.*off);if !tau.is_finite(){return Ok(None);}
            let t=if tau>=0.{1./(tau+tau.hypot(1.))}else{-1./(-tau+tau.hypot(1.))};
            let c=1./t.hypot(1.);let s=t*c;
            let pp=normal[p][p]-t*off;let qq=normal[q][q]+t*off;
            for k in 0..12{if k!=p&&k!=q{let a=normal[k][p];let z=normal[k][q];
                normal[k][p]=c*a-s*z;normal[p][k]=normal[k][p];normal[k][q]=s*a+c*z;normal[q][k]=normal[k][q];}}
            normal[p][p]=pp;normal[q][q]=qq;normal[p][q]=0.;normal[q][p]=0.;
            for row in &mut vectors{let a=row[p];let z=row[q];row[p]=c*a-s*z;row[q]=s*a+c*z;}
        }}
    }
    if !converged{
        let mut largest=0f64;let mut diagonal=0f64;for i in 0..12{diagonal=diagonal.max(normal[i][i].abs());for j in i+1..12{largest=largest.max(normal[i][j].abs());}}
        converged=diagonal>0.&&largest<=tolerance*diagonal;
    }
    if !converged{return Ok(None);}
    let mut order:[usize;12]=std::array::from_fn(|i|i);order.sort_by(|a,b|normal[*a][*a].total_cmp(&normal[*b][*b]).then(a.cmp(b)));
    let scale=normal[order[11]][order[11]];
    if !scale.is_finite()||scale<=0.||normal[order[0]][order[0]]< -rank*scale||normal[order[1]][order[1]]<=rank*scale{return Ok(None);}
    Ok(Some(std::array::from_fn(|i|vectors[i][order[0]])))
}

pub fn fit(fitting:&Value,heldout:&Value,model:&str,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    solve(fitting,Some(heldout),model,policy,budget,cancel)
}

/// Fit-only numerical estimate for an owned outer pose/correspondence search.
/// There is deliberately no held-out input or independent acceptance decision.
/// The caller freezes its selected camera and pose before evaluating a separate
/// observation partition; duplicating fitting pairs as "heldout" is unnecessary.
pub fn estimate(fitting:&Value,model:&str,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    if model!="perspective"{return Err("E_TYPE: fit-only camera estimator requires perspective".into());}
    solve(fitting,None,model,policy,budget,cancel)
}

fn solve(fitting:&Value,heldout:Option<&Value>,model:&str,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let rows=fitting.as_array().ok_or("E_TYPE: camera fitting pairs")?;
    let check=match heldout{Some(value)=>value.as_array().ok_or("E_TYPE: camera held-out pairs")?.as_slice(),None=>&[]};
    let minimum=count(&policy["minimumFitAnchors"])?;
    let (held_minimum,fit_max,held_max)=if heldout.is_some(){
        (count(&policy["minimumHeldoutAnchors"])? ,positive(&policy["maximumFitRmsSigma"])? ,positive(&policy["maximumHeldoutRmsSigma"])? )
    }else{(0,0.,0.)};
    let depth=positive(&policy["minimumDepth"])?;
    if !matches!(model,"affine"|"perspective")||minimum<(if model=="affine"{4}else{6}){return Err("E_TYPE: supported camera model and independent anchor support".into());}
    if rows.len()<minimum||check.len()<held_minimum{return Ok(unresolved("insufficient-independent-camera-anchor-support"));}
    let memory=(rows.len()as u64).checked_add(check.len()as u64).and_then(|n|n.checked_mul(4096)).and_then(|n|n.checked_add(64<<10)).ok_or("E_LIMIT: camera workspace")?;
    budget.reserve(memory)?;let result=(||->Result<Value>{
        let mut samples=Vec::with_capacity(rows.len());let mut checks=Vec::with_capacity(check.len());
        for row in rows{budget.charge(12,cancel)?;samples.push(sample(row)?);}for row in check{budget.charge(12,cancel)?;checks.push(sample(row)?);}
        let(matrix,iterations)=if model=="affine"{
            let actual=super::affine::fit(fitting,heldout.ok_or("E_TYPE: independently checked affine camera")?,&policy["affine"],budget,cancel)?;
            if actual["state"]!="fitted"{return Ok(actual);}
            let center=vector::<3>(&actual["center"])?;let scale=positive(&actual["scale"])?;let mut matrix=[[0.;4];3];matrix[2][3]=1.;
            for axis in 0..2{let slopes=vector::<3>(&actual["axes"][axis]["slope"])?;
                for column in 0..3{matrix[axis][column]=slopes[column]/scale;}
                matrix[axis][3]=real(&actual["axes"][axis]["offset"])?-(0..3).map(|column|matrix[axis][column]*center[column]).sum::<f64>();
            }(matrix,1)
        }else{
            let sweeps=count(&policy["eigenSweeps"])?;let tolerance=positive(&policy["eigenTolerance"])?;let rank=positive(&policy["rankTolerance"])?;
            let maximum=count(&policy["iterations"])?;let huber=positive(&policy["huberSigma"])?;
            if tolerance>=1.||rank>=1.{return Err("E_RANGE: normalized camera numeric policy".into());}
            let origin=samples[0];let mut center=[0.;3];let mut image_center=[0.;2];
            for sample in &samples{budget.charge(16,cancel)?;for axis in 0..3{center[axis]+=(sample.point[axis]-origin.point[axis])/samples.len()as f64;}
                for axis in 0..2{image_center[axis]+=(sample.image[axis]-origin.image[axis])/samples.len()as f64;}}
            for axis in 0..3{center[axis]+=origin.point[axis];}for axis in 0..2{image_center[axis]+=origin.image[axis];}
            let mut world_scale=0f64;let mut image_scale=0f64;let mut sigma_min=f64::INFINITY;
            for sample in &samples{budget.charge(10,cancel)?;for axis in 0..3{world_scale=world_scale.max((sample.point[axis]-center[axis]).abs());}
                for axis in 0..2{image_scale=image_scale.max((sample.image[axis]-image_center[axis]).abs());sigma_min=sigma_min.min(sample.sigma[axis]);}}
            if !world_scale.is_finite()||!image_scale.is_finite()||world_scale<=0.||image_scale<=0.{return Ok(unresolved("degenerate-camera-coordinate-support"));}
            let mut weights=vec![[1.;2];samples.len()];let mut matrix=[[0.;4];3];
            for _ in 0..maximum{
                let mut normal=[[0.;12];12];
                for(index,sample)in samples.iter().enumerate(){
                    let point=[(sample.point[0]-center[0])/world_scale,(sample.point[1]-center[1])/world_scale,(sample.point[2]-center[2])/world_scale,1.];
                    for axis in 0..2{budget.charge(400,cancel)?;let coordinate=(sample.image[axis]-image_center[axis])/image_scale;
                        let mut row=[0.;12];for column in 0..4{row[axis*4+column]=point[column];row[8+column]=-coordinate*point[column];}
                        let weight=weights[index][axis]*(sigma_min/sample.sigma[axis]).powi(2);
                        for a in 0..12{for z in 0..12{normal[a][z]+=weight*row[a]*row[z];}}
                    }
                }
                let Some(projective)=smallest_eigen(normal,sweeps,tolerance,rank,budget,cancel)?else{return Ok(unresolved("rank-deficient-or-unresolved-projective-camera"));};
                for axis in 0..3{
                    let row:[f64;4]=std::array::from_fn(|column|if axis==2{projective[8+column]}else{image_scale*projective[axis*4+column]+image_center[axis]*projective[8+column]});
                    for column in 0..3{matrix[axis][column]=row[column]/world_scale;}
                    matrix[axis][3]=row[3]-(0..3).map(|column|matrix[axis][column]*center[column]).sum::<f64>();
                }
                let mut depths=Vec::with_capacity(samples.len());for sample in &samples{budget.charge(12,cancel)?;depths.push(matrix[2][3]+(0..3).map(|axis|matrix[2][axis]*sample.point[axis]).sum::<f64>());}
                budget.charge((depths.len()as u64).saturating_mul(usize::BITS as u64),cancel)?;depths.sort_by(f64::total_cmp);let gauge=depths[depths.len()/2];
                if !gauge.is_finite()||gauge==0.{return Ok(unresolved("unobservable-camera-depth-gauge"));}for row in &mut matrix{for x in row{*x/=gauge;}}
                for(index,sample)in samples.iter().enumerate(){budget.charge(48,cancel)?;let Some((predicted,z))=project(&matrix,sample.point,depth)else{return Ok(unresolved("camera-cheirality-conflict"));};
                    for axis in 0..2{let residual=((predicted[axis]-sample.image[axis])/sample.sigma[axis]).abs();weights[index][axis]=(if residual>huber{huber/residual}else{1.})/(z*z);}
                }
            }(matrix,maximum)
        };
        if matrix.iter().flatten().any(|x|!x.is_finite()){return Ok(unresolved("nonfinite-camera-solution"));}
        let Some((fit_rms,fit_rows))=residual(&matrix,&samples,depth,budget,cancel)?else{return Ok(unresolved("invalid-camera-fitting-projection"));};
        if heldout.is_none(){
            return Ok(json!({"state":"estimated","model":model,"matrix":matrix,"fitRmsSigma":fit_rms,"fit":fit_rows,
                "iterations":iterations,"evaluationScope":"fitting-only-no-independent-evidence","independentlyAccepted":false,
                "physicalIntrinsicsEstablished":false,"worldScaleEstablished":false,"calibrationEstablished":false,
                "numericPolicy":"normalized-weighted-projective-pairs/v1","canonicalWrite":false}));
        }
        let Some((held_rms,held_rows))=residual(&matrix,&checks,depth,budget,cancel)?else{return Ok(unresolved("invalid-camera-heldout-projection"));};
        if fit_rms>fit_max||held_rms>held_max{return Ok(json!({"state":"unresolved","reason":"independent-camera-reprojection-outside-policy",
            "fitRmsSigma":fit_rms,"heldoutRmsSigma":held_rms,"calibrationEstablished":false}));}
        Ok(json!({"state":"fitted","model":model,"matrix":matrix,"fitRmsSigma":fit_rms,"heldoutRmsSigma":held_rms,"fit":fit_rows,"heldout":held_rows,
            "iterations":iterations,"physicalIntrinsicsEstablished":false,"worldScaleEstablished":false,"calibrationEstablished":false,
            "numericPolicy":"normalized-weighted-projective-pairs/v1","canonicalWrite":false}))
    })();budget.release(memory);result
}

#[cfg(test)]
mod tests{
    // Authored numeric counterexamples only. Deferred until the owner permits
    // execution; these values are never installed as acquired calibration.
    use super::*;
    fn policy()->Value{json!({"minimumFitAnchors":6,"minimumHeldoutAnchors":2,"maximumFitRmsSigma":0.001,
        "maximumHeldoutRmsSigma":0.001,"minimumDepth":1e-8,"iterations":4,"huberSigma":3.,
        "eigenSweeps":96,"eigenTolerance":1e-13,"rankTolerance":1e-10})}
    fn samples()->(Value,Value){
        let mut fitting=Vec::new();let mut heldout=Vec::new();let mut ordinal=0;
        for x in[-1.,0.,1.]{for y in[-1.,0.,1.]{for z in[2.,3.,4.]{
            let denominator=0.05*x+0.08*y+z+1.;
            let row=json!({"point":[x,y,z],"image":[(2.*x+0.1*y+0.2*z+3.)/denominator,
                (0.2*x+2.*y+0.1*z+4.)/denominator],"sigma":[0.1,0.1]});
            if ordinal%4==0{heldout.push(row);}else{fitting.push(row);}ordinal+=1;
        }}}(json!(fitting),json!(heldout))
    }
    #[test]fn fit_only_camera_does_not_require_or_invent_independent_observations()->Result<()>{
        let(fitting,_)=samples();let mut owned=policy();owned.as_object_mut().unwrap().remove("minimumHeldoutAnchors");
        owned.as_object_mut().unwrap().remove("maximumHeldoutRmsSigma");owned.as_object_mut().unwrap().remove("maximumFitRmsSigma");
        let mut budget=Budget::new(16<<20,100_000_000);
        let result=estimate(&fitting,"perspective",&owned,&mut budget,&AtomicBool::new(false))?;
        assert_eq!(result["state"],"estimated");assert_eq!(result["evaluationScope"],"fitting-only-no-independent-evidence");
        assert_eq!(result["independentlyAccepted"],false);assert!(result.get("heldout").is_none());
        assert!(result["fitRmsSigma"].as_f64().unwrap()<0.001);assert!(budget.work>0&&budget.peak_bytes>0);Ok(())
    }
    #[test]fn heldout_rejection_cannot_change_the_fit_only_camera()->Result<()>{
        let(fitting,mut heldout)=samples();let cancel=AtomicBool::new(false);
        let before=estimate(&fitting,"perspective",&policy(),&mut Budget::new(16<<20,100_000_000),&cancel)?;
        heldout[0]["image"][0]=json!(heldout[0]["image"][0].as_f64().unwrap()+100.);
        let checked=fit(&fitting,&heldout,"perspective",&policy(),&mut Budget::new(16<<20,100_000_000),&cancel)?;
        let after=estimate(&fitting,"perspective",&policy(),&mut Budget::new(16<<20,100_000_000),&cancel)?;
        assert_eq!(checked["state"],"unresolved");assert_eq!(before,after);Ok(())
    }
    #[test]fn degenerate_and_exhausted_estimation_does_not_create_a_camera()->Result<()>{
        let rows=json!((0..12).map(|i|json!({"point":[i,0,2],"image":[i,1],"sigma":[0.1,0.1]})).collect::<Vec<_>>());
        let result=estimate(&rows,"perspective",&policy(),&mut Budget::new(16<<20,100_000_000),&AtomicBool::new(false))?;
        assert_eq!(result["state"],"unresolved");assert!(result.get("matrix").is_none());
        let(fitting,_)=samples();assert!(estimate(&fitting,"perspective",&policy(),&mut Budget::new(1,100_000_000),&AtomicBool::new(false)).is_err());
        assert!(estimate(&fitting,"perspective",&policy(),&mut Budget::new(16<<20,1),&AtomicBool::new(false)).is_err());
        assert!(estimate(&fitting,"perspective",&policy(),&mut Budget::new(16<<20,100_000_000),&AtomicBool::new(true)).is_err());Ok(())
    }
}
