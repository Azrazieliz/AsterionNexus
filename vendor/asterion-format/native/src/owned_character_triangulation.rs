//! Local metric K01 landmark triangulation with independent held-out sources.
use super::{count,positive,projection,tuple,values,Matrix,Point};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use std::sync::atomic::AtomicBool;

struct View<'a>{camera:Matrix,source:&'a str,heldout:bool,observations:&'a serde_json::Map<String,Value>}
#[derive(Clone,Copy)]struct Sample{view:usize,image:[f64;2],sigma:[f64;2]}

fn solve(mut rows:[[f64;4];3],minimum:f64)->Option<(Point,f64)>{
    let mut smallest=f64::INFINITY;let mut largest=0f64;
    for k in 0..3{
        let pivot=(k..3).max_by(|a,z|rows[*a][k].abs().total_cmp(&rows[*z][k].abs()))?;
        rows.swap(k,pivot);
        let diagonal=rows[k][k].abs();if !diagonal.is_finite()||diagonal<=minimum{return None;}
        smallest=smallest.min(diagonal);largest=largest.max(diagonal);
        for i in k+1..3{
            let scale=rows[i][k]/rows[k][k];
            for j in k+1..4{let next=rows[i][j]-scale*rows[k][j];rows[i][j]=next;}
        }
    }
    let mut value=[0.;3];
    for i in (0..3).rev(){
        let next=rows[i][3]-(i+1..3).map(|k|rows[i][k]*value[k]).sum::<f64>();
        value[i]=next/rows[i][i];if !value[i].is_finite(){return None;}
    }
    (smallest/largest>=minimum).then_some((value,smallest/largest))
}
fn residual(point:Point,matrix:&Matrix,observed:Sample,near:f64)->Option<f64>{
    let p=projection(matrix,point);
    if p.iter().any(|v|!v.is_finite())||p[2]<=near{return None;}
    let x=(p[0]/p[2]-observed.image[0])/observed.sigma[0];
    let y=(p[1]/p[2]-observed.image[1])/observed.sigma[1];
    let error=x.hypot(y);error.is_finite().then_some(error)
}
// Use the existing weighted linear solve only as a geometric seed. The
// enrolled acquisition minimizes actual perspective reprojection with the
// analytic Jacobian. Holdout samples are not accepted by this functions' API.
struct Reprojection{
    iterations:usize,backtracks:usize,huber:f64,damping:f64,minimum_step:f64,
    maximum_step:f64,maximum_conditional_sigma:f64,
}
impl Reprojection{
    fn read(value:&Value)->Result<Self>{
        let result=Self{iterations:count(&value["maximumIterations"])?,backtracks:count(&value["maximumBacktracks"])?,
            huber:positive(&value["huberRadiusSigma"])?,damping:positive(&value["relativeDamping"])?,
            minimum_step:positive(&value["minimumStepMetres"])?,maximum_step:positive(&value["maximumStepMetres"])?,
            maximum_conditional_sigma:positive(&value["maximumConditionalStdMetres"])?};
        if result.iterations==0||result.backtracks==0||result.maximum_step<=result.minimum_step||result.damping>=1.{
            return Err("E_TYPE: actual bounded metric reprojection plan".into());
        }
        Ok(result)
    }
}
struct Linearization{loss:f64,normal:[[f64;3];3],gradient:Point}
fn linearize(point:Point,fit:&[Sample],views:&[View<'_>],near:f64,huber:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Linearization>>{
    let mut result=Linearization{loss:0.,normal:[[0.;3];3],gradient:[0.;3]};
    for &sample in fit{
        b.charge(192,c)?;
        let view=&views[sample.view];
        if view.heldout{return Err("E_INVARIANT: heldout landmark used in a fit objective".into());}
        let camera=&view.camera;
        let h=projection(camera,point);
        if h.iter().any(|v|!v.is_finite())||h[2]<=near{return Ok(None);}
        let pixel=[h[0]/h[2],h[1]/h[2]];
        let r=[(pixel[0]-sample.image[0])/sample.sigma[0],(pixel[1]-sample.image[1])/sample.sigma[1]];
        let radius=r[0].hypot(r[1]);
        if !radius.is_finite(){return Ok(None);}
        let weight=if radius<=huber{result.loss+=0.5*radius*radius;1.}else{
            result.loss+=huber*(radius-0.5*huber);huber/radius
        };
        let jacobian:[[f64;3];2]=std::array::from_fn(|k|std::array::from_fn(|j|
            ((camera[k][j]-pixel[k]*camera[2][j])/h[2])/sample.sigma[k]));
        if jacobian.iter().flatten().any(|v|!v.is_finite()){return Ok(None);}
        for k in 0..2{
            for i in 0..3{
                let weighted=weight*jacobian[k][i];
                result.gradient[i]+=weighted*r[k];
                for j in 0..3{result.normal[i][j]+=weighted*jacobian[k][j];}
            }
        }
    }
    Ok((result.loss.is_finite()&&result.gradient.iter().chain(result.normal.iter().flatten()).all(|v|v.is_finite())).then_some(result))
}
fn normal_trace(normal:[[f64;3];3])->Option<f64>{
    let scale=(0..3).map(|k|normal[k][k]).sum::<f64>();
    (scale.is_finite()&&scale>0.).then_some(scale)
}
fn local_metric_sensitivity(normal:[[f64;3];3],minimum:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<([[f64;3];3],Point,f64)>>{
    let Some(scale)=normal_trace(normal)else{return Ok(None);};
    let mut covariance=[[0.;3];3];let mut rank=1f64;
    for k in 0..3{
        b.charge(96,c)?;
        let rhs=std::array::from_fn::<_,3,_>(|j|if k==j{1.}else{0.});
        let rows=std::array::from_fn(|i|[normal[i][0]/scale,normal[i][1]/scale,normal[i][2]/scale,rhs[i]]);
        let Some((solution,pivot))=solve(rows,minimum)else{return Ok(None);};
        rank=rank.min(pivot);
        for i in 0..3{covariance[i][k]=solution[i]/scale;}
    }
    for i in 0..3{for j in 0..i{
        let symmetric=covariance[i][j]*0.5+covariance[j][i]*0.5;covariance[i][j]=symmetric;covariance[j][i]=symmetric;
    }}
    let standard_deviation=std::array::from_fn::<_,3,_>(|i|covariance[i][i].sqrt());
    Ok((standard_deviation.iter().all(|v|v.is_finite()&&*v>0.)&&covariance.iter().flatten().all(|v|v.is_finite()))
        .then_some((covariance,standard_deviation,rank)))
}
struct Refined{point:Point,rank:f64,diagnostics:Value}
fn refine(point:Point,fit:&[Sample],views:&[View<'_>],policy:&Reprojection,minimum:f64,near:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Refined>>{
    let Some(mut current)=linearize(point,fit,views,near,policy.huber,b,c)?else{return Ok(None);};
    let initial=current.loss;let mut point=point;let mut rounds=0usize;let mut status="iteration-grant-reached";
    for _ in 0..policy.iterations{
        b.charge(128,c)?;
        let Some(scale)=normal_trace(current.normal)else{return Ok(None);};
        let undamped=std::array::from_fn(|i|[current.normal[i][0]/scale,current.normal[i][1]/scale,current.normal[i][2]/scale,0.]);
        // Damping is allowed to stabilize a step, not to manufacture rank.
        if solve(undamped,minimum).is_none(){return Ok(None);}
        let mut rows=undamped;
        for i in 0..3{rows[i][i]+=policy.damping;rows[i][3]=-current.gradient[i]/scale;}
        let Some((mut step,_))=solve(rows,minimum)else{return Ok(None);};
        let length=step[0].hypot(step[1]).hypot(step[2]);
        if !length.is_finite(){return Ok(None);}
        if length<=policy.minimum_step{status="step-below-metric-resolution";break;}
        if length>policy.maximum_step{
            for value in &mut step{*value*=policy.maximum_step/length;}
        }
        let mut fraction=1.;let mut accepted=None;
        for _ in 0..policy.backtracks{
            b.charge(16,c)?;
            let trial=std::array::from_fn(|i|point[i]+fraction*step[i]);
            if trial!=point{
                if let Some(candidate)=linearize(trial,fit,views,near,policy.huber,b,c)?{
                    if candidate.loss<current.loss{accepted=Some((trial,candidate));break;}
                }
            }
            fraction*=0.5;
        }
        if let Some((trial,candidate))=accepted{point=trial;current=candidate;rounds+=1;}
        else{status="no-lower-finite-reprojection-loss-in-step-grant";break;}
    }
    let Some((covariance,stddev,rank))=local_metric_sensitivity(current.normal,minimum,b,c)?else{return Ok(None);};
    let usable=stddev.iter().all(|sigma|*sigma<=policy.maximum_conditional_sigma);
    b.reserve(2048)?;
    Ok(Some(Refined{point,rank,diagnostics:json!({"state":status,"objective":"fit-only 2D perspective Huber loss",
        "acceptedUpdates":rounds,"initialLoss":initial,"finalLoss":current.loss,
        "sensitivity":{"state":if usable{"within-metric-conditional-limit"}else{"underconstrained-at-requested-metric-resolution"},
            "covarianceSquareMetres":covariance,"conditionalStdMetres":stddev,
            "scope":"local fixed-camera robust weighted Jacobian sensitivity; not empirical calibration or global confidence"}})}))
}
pub(super) fn triangulate(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let min_pivot=positive(&policy["minimumRelativePivot"])?;
    if min_pivot>=1.{return Err("E_TYPE: actual metric triangulation rank tolerance".into());}
    let near=positive(&policy["minimumDepth"])?;
    let fit_limit=positive(&policy["maximumFitErrorSigma"])?;
    let heldout_limit=positive(&policy["maximumHeldoutErrorSigma"])?;
    let reprojection=policy.get("reprojection").filter(|v|!v.is_null()).map(Reprojection::read).transpose()?;
    let frame=request["frame"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual metric capture frame")?;
    let ids=request["landmarks"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual requested landmark identities")?;
    let raw=request["views"].as_array().filter(|v|v.len()>=3).ok_or("E_SCOPE: actual fit and heldout sources")?;
    if raw.len()>count(&policy["maximumViews"])?||ids.len()>count(&policy["maximumLandmarks"])?{
        return Err("E_LIMIT: admitted landmark and camera extent".into());
    }
    b.reserve(u64::try_from(raw.len())?.checked_mul(384).and_then(|v|v.checked_add(u64::try_from(ids.len()).ok()?.checked_mul(768)?))
        .and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: actual triangulation result scratch")?)?;
    let mut views=Vec::new();let mut hashes=BTreeSet::new();
    let mut fitted_captures=BTreeSet::new();let mut independent_captures=BTreeSet::new();
    let mut fitted_works=BTreeSet::new();let mut independent_works=BTreeSet::new();
    for row in raw{
        b.charge(32,c)?;
        if row["schema"]!="asterion.character-calibrated-landmark-observations/1"||row["frame"]!=frame||row["units"]!="m"{
            return Err("E_EVIDENCE: exact registered 2D landmark and metric camera authority".into());
        }
        let source=row["evidenceRoot"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: actual landmark capture pin")?;
        if !hashes.insert(source){return Err("E_EVIDENCE: duplicate geometric witness source root".into());}
        let heldout=match row["partition"].as_str(){Some("fit")=>false,Some("heldout")=>true,_=>return Err("E_EVIDENCE: explicit multi-view partition".into())};
        let (captures,works)=if heldout{(&mut independent_captures,&mut independent_works)}else{(&mut fitted_captures,&mut fitted_works)};
        let work=row["sourceWork"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: actual calibrated capture work")?;
        if works.insert(work){b.reserve(384)?;}
        let capture=row["captureLineage"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact observation lineage")?;
        for entry in capture{
            b.charge(32,c)?;
            let id=entry.as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: known original observation lineage")?;
            if captures.insert(id){b.reserve(384)?;}
        }
        let camera=values(&row["camera"],3)?;
        let camera=[tuple(&camera[0])?,tuple(&camera[1])?,tuple(&camera[2])?];
        let observations=row["observations"].as_object().ok_or("E_EVIDENCE: actual registered landmark map")?;
        views.push(View{camera,source,heldout,observations});
    }
    if fitted_works.is_empty()||independent_works.is_empty()||
        !fitted_captures.is_disjoint(&independent_captures)||!fitted_works.is_disjoint(&independent_works){
        return Err("E_EVIDENCE: heldout metric observation cannot reuse fitting work or original captures".into());
    }
    let mut seen=BTreeSet::new();let mut output=serde_json::Map::new();let mut resolved=0usize;
    for id in ids{
        b.charge(16,c)?;
        let id=id.as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_TYPE: stable actual landmark identity")?;
        if !seen.insert(id){return Err("E_IDENTITY: duplicate requested landmark identity".into());}
        let mut fit=Vec::new();let mut heldout=Vec::new();
        let scratch=u64::try_from(views.len())?.checked_mul(192).ok_or("E_LIMIT: actual landmark view scratch")?;
        b.reserve(scratch)?;
        for (i,view) in views.iter().enumerate(){
            b.charge(32,c)?;
            let Some(row)=view.observations.get(id).filter(|row|row["visibility"]=="observed")else{continue;};
            if row["vertex"]!=id{return Err("E_EVIDENCE: requested landmark and signed correspondence differ".into());}
            let sigma=tuple::<2>(&row["sigma"])?;
            if sigma.iter().any(|v|*v<=0.){return Err("E_EVIDENCE: actual positive landmark measurement uncertainty".into());}
            let sample=Sample{view:i,image:tuple(&row["image"])?,sigma};
            if view.heldout{heldout.push(sample);}else{fit.push(sample);}
        }
        if fit.len()<2||heldout.is_empty(){
            output.insert(id.into(),json!({"state":"insufficient-independent-visible-views","vertex":id,"position":null,
                "fitCount":fit.len(),"heldoutCount":heldout.len()}));
            drop(fit);drop(heldout);b.release(scratch);continue;
        }
        let mut normal=[[0f64;4];3];
        let mut weight_sum=0f64;
        for observed in &fit{
            let camera=views[observed.view].camera;
            for k in 0..2{
                b.charge(64,c)?;
                let row:[f64;4]=std::array::from_fn(|axis|camera[k][axis]-observed.image[k]*camera[2][axis]);
                let length=row[0].hypot(row[1]).hypot(row[2]);
                let divisor=length*observed.sigma[k];
                if !divisor.is_finite()||divisor<=0.{continue;}
                let normal_row=row.map(|value|value/divisor);
                weight_sum+=(0..3).map(|i|normal_row[i]*normal_row[i]).sum::<f64>();
                for i in 0..3{for j in 0..4{normal[i][j]+=normal_row[i]*normal_row[j]*if j==3{-1.}else{1.};}}
            }
        }
        if weight_sum.is_finite()&&weight_sum>0.{for row in &mut normal{for value in row{*value/=weight_sum;}}}
        let fitted=if let Some((seed,rank))=solve(normal,min_pivot){
            if let Some(policy)=&reprojection{refine(seed,&fit,&views,policy,min_pivot,near,b,c)?}
            else{Some(Refined{point:seed,rank,diagnostics:Value::Null})}
        }else{None};
        let result=if let Some(Refined{point,rank,diagnostics})=fitted{
            let mut max_fit=0f64;let mut max_check=0f64;let mut visible=true;
            for (samples,worst) in [(&fit,&mut max_fit),(&heldout,&mut max_check)]{
                for &sample in samples{
                    b.charge(48,c)?;
                    if let Some(error)=residual(point,&views[sample.view].camera,sample,near){*worst=(*worst).max(error);}
                    else{visible=false;}
                }
            }
            let conditional=reprojection.is_none()||diagnostics["sensitivity"]["state"]=="within-metric-conditional-limit";
            if visible&&conditional&&max_fit<=fit_limit&&max_check<=heldout_limit{
                resolved+=1;
                json!({"state":"independently-supported-metric-candidate","vertex":id,"position":point,"visibility":"observed",
                    "metricOrigin":"triangulated-from-pinned-observations","relativePivot":rank,"reprojection":diagnostics,
                    "maximumFitSigma":max_fit,"maximumHeldoutSigma":max_check,
                    "fitSources":fit.iter().map(|sample|views[sample.view].source).collect::<Vec<_>>(),
                    "heldoutSources":heldout.iter().map(|sample|views[sample.view].source).collect::<Vec<_>>()})
            }else{
                json!({"state":if conditional{"candidate-disagrees-with-independent-projection"}else{"underconstrained-at-requested-metric-resolution"},
                    "vertex":id,"position":null,"visible":visible,"reprojection":diagnostics,"maximumFitSigma":max_fit,"maximumHeldoutSigma":max_check})
            }
        }else{json!({"state":if reprojection.is_some(){"rank-deficient-or-invalid-metric-reprojection"}else{"rank-deficient-camera-geometry"},
            "vertex":id,"position":null})};
        output.insert(id.into(),result);
        drop(fit);drop(heldout);b.release(scratch);
    }
    Ok(json!({"state":if resolved==ids.len(){"all-requested-landmarks-supported"}else{"incomplete-landmark-evidence"},
        "frame":frame,"units":"m","landmarks":output,"resolved":resolved,"canonicalMutation":false,
        "method":if reprojection.is_some(){"bounded nonlinear robust metric reprojection after a calibrated linear seed; heldout never affects the candidate"}
            else{"weighted calibrated projection triangulation; heldout never affects the candidate"}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_metric_landmark_uses_distinct_fitting_cameras_and_never_uses_heldout_as_a_target(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let source=|pin:&str,camera:Value,image:[f64;2],partition:&str|json!({
            "schema":"asterion.character-calibrated-landmark-observations/1","frame":"part","units":"m","evidenceRoot":pin,
            "sourceWork":pin,"captureLineage":[pin],"partition":partition,"camera":camera,
            "observations":{"neck":{"vertex":"neck","image":image,"sigma":[1.,1.],"visibility":"observed"}}});
        let mut input=json!({"frame":"part","landmarks":["neck","unsupported"],"views":[
            source("xy",json!([[1,0,0,0],[0,1,0,0],[0,0,0,1]]),[1.,2.],"fit"),
            source("xz",json!([[1,0,0,0],[0,0,1,0],[0,0,0,1]]),[1.,3.],"fit"),
            source("yz",json!([[0,1,0,0],[0,0,1,0],[0,0,0,1]]),[2.,3.],"heldout")]});
        let policy=json!({"maximumViews":4,"maximumLandmarks":8,"minimumRelativePivot":1e-8,"minimumDepth":0.001,
            "maximumFitErrorSigma":0.1,"maximumHeldoutErrorSigma":0.1});
        let report=triangulate(&input,&policy,&mut b,&c).unwrap();
        assert_eq!(report["landmarks"]["neck"]["position"],json!([1.,2.,3.]));
        assert!(report["landmarks"]["unsupported"]["position"].is_null());
        input["views"][2]["observations"]["neck"]["image"]=json!([2.,4.]);
        let report=triangulate(&input,&policy,&mut b,&c).unwrap();
        assert!(report["landmarks"]["neck"]["position"].is_null());
        assert_eq!(report["landmarks"]["neck"]["maximumHeldoutSigma"],1.);
    }

    #[test]
    fn bounded_robust_geometric_fit_is_independent_of_heldout_and_reports_metric_resolution(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let source=|pin:&str,camera:Value,image:[f64;2],partition:&str|json!({
            "schema":"asterion.character-calibrated-landmark-observations/1","frame":"part","units":"m","evidenceRoot":pin,
            "sourceWork":pin,"captureLineage":[pin],"partition":partition,"camera":camera,
            "observations":{"neck":{"vertex":"neck","image":image,"sigma":[1.,1.],"visibility":"observed"}}});
        let mut input=json!({"frame":"part","landmarks":["neck"],"views":[
            source("front",json!([[600,0,0,0],[0,600,0,0],[0,0,1,0]]),[120.3,60.1],"fit"),
            source("side",json!([[600,0,0,-300],[0,600,0,0],[0,0,1,0]]),[59.6,60.2],"fit"),
            source("lower",json!([[600,0,0,0],[0,600,0,-240],[0,0,1,0]]),[120.2,11.8],"fit"),
            source("hold",json!([[600,0,0,120],[0,600,0,120],[0,0,1,0]]),[144.,84.],"heldout")]});
        let mut policy=json!({"maximumViews":4,"maximumLandmarks":8,"minimumRelativePivot":1e-8,"minimumDepth":0.001,
            "maximumFitErrorSigma":2.,"maximumHeldoutErrorSigma":2.,"reprojection":{"maximumIterations":12,"maximumBacktracks":8,
                "huberRadiusSigma":1.5,"relativeDamping":1e-9,"minimumStepMetres":1e-9,"maximumStepMetres":0.1,
                "maximumConditionalStdMetres":0.5}});
        let first=triangulate(&input,&policy,&mut b,&c).unwrap();
        let qualified=&first["landmarks"]["neck"];
        assert_eq!(qualified["state"],"independently-supported-metric-candidate");
        let fit=&qualified["reprojection"];
        assert!(fit["finalLoss"].as_f64().unwrap()<=fit["initialLoss"].as_f64().unwrap());
        assert_eq!(fit["sensitivity"]["conditionalStdMetres"].as_array().unwrap().len(),3);
        input["views"][3]["observations"]["neck"]["image"]=json!([144.4,84.2]);
        let second=triangulate(&input,&policy,&mut b,&c).unwrap();
        assert_eq!(second["landmarks"]["neck"]["position"],qualified["position"]);
        assert_eq!(second["landmarks"]["neck"]["reprojection"],*fit);
        input["views"][3]["observations"]["neck"]["image"]=json!([190.,84.]);
        let invalid=triangulate(&input,&policy,&mut b,&c).unwrap();
        assert!(invalid["landmarks"]["neck"]["position"].is_null());
        assert_eq!(invalid["landmarks"]["neck"]["reprojection"],*fit);
        input["views"][3]["observations"]["neck"]["image"]=json!([144.,84.]);
        policy["reprojection"]["maximumConditionalStdMetres"]=json!(0.000001);
        let limited=triangulate(&input,&policy,&mut b,&c).unwrap();
        assert_eq!(limited["landmarks"]["neck"]["state"],"underconstrained-at-requested-metric-resolution");
        assert!(limited["landmarks"]["neck"]["position"].is_null());
    }

}
