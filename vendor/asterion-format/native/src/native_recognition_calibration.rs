//! Small, phone-native probabilistic calibration over actual pinned inference
//! observations and independent reference records. FP64 Newton computation is
//! used for likelihood/curvature and stopping tests; no global model precision
//! is imposed. Fit, threshold selection and final evaluation are disjoint.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: calibration array".into())}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_TYPE: calibration identity".into())}
fn real(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: finite calibration number".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact calibration bound")?)?)}
fn sigmoid(x:f64)->f64{if x>=0.{1./(1.+(-x).exp())}else{let e=x.exp();e/(1.+e)}}
fn softplus(x:f64)->f64{if x>0.{x+(-x).exp().ln_1p()}else{x.exp().ln_1p()}}
struct Row<'a>{x:Vec<f64>,y:f64,weight:f64,work:&'a str,partition:&'a str,unit:usize}
fn root(parents:&mut [usize],mut i:usize)->usize{while parents[i]!=i{parents[i]=parents[parents[i]];i=parents[i];}i}
fn loss(rows:&[Row<'_>],coefficients:&[f64],ridge:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut value=0.;let mut weight=0.;
    for row in rows.iter().filter(|row|row.partition=="fit"){
        b.charge(coefficients.len()as u64*4+32,c)?;let z=row.x.iter().zip(coefficients).map(|(x,w)|x*w).sum::<f64>();
        value+=row.weight*(softplus(z)-row.y*z);weight+=row.weight;
    }
    value/=weight;value+=0.5*ridge*coefficients.iter().skip(1).map(|v|v*v).sum::<f64>();
    if !value.is_finite(){return Err("E_NUMERIC: calibration objective overflow".into());}Ok(value)
}
fn solve(mut h:Vec<f64>,mut g:Vec<f64>,n:usize,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let scale=h.iter().map(|x|x.abs()).fold(0.,f64::max);if scale==0.{return Ok(None);}
    for col in 0..n{
        b.charge((n*n)as u64+1,c)?;
        let pivot=(col..n).max_by(|a,z|h[*a*n+col].abs().total_cmp(&h[*z*n+col].abs())).ok_or("E_INVARIANT: calibration pivot")?;
        if h[pivot*n+col].abs()<=scale*tolerance{return Ok(None);}
        for k in col..n{h.swap(col*n+k,pivot*n+k);}g.swap(col,pivot);
        for row in col+1..n{let factor=h[row*n+col]/h[col*n+col];h[row*n+col]=0.;for k in col+1..n{h[row*n+k]-=factor*h[col*n+k];}g[row]-=factor*g[col];}
    }
    let mut result=vec![0.;n];for row in (0..n).rev(){let value=g[row]-(row+1..n).map(|k|h[row*n+k]*result[k]).sum::<f64>();result[row]=value/h[row*n+row];}
    if result.iter().any(|v|!v.is_finite()){return Ok(None);}Ok(Some(result))
}
fn wilson(errors:usize,total:usize,z:f64)->f64{
    if total==0{return 1.;}let n=total as f64;let p=errors as f64/n;let z2=z*z;
    ((p+z2/(2.*n)+z*(p*(1.-p)/n+z2/(4.*n*n)).sqrt())/(1.+z2/n)).min(1.)
}
fn assessment(rows:&[Row<'_>],scores:&[f64],partition:&str,threshold:f64,positive:bool,z:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut works=BTreeMap::<&str,bool>::new();let mut units=BTreeMap::<usize,bool>::new();let mut count=0usize;let mut error=0usize;
    for(row,p)in rows.iter().zip(scores).filter(|(row,_)|row.partition==partition){
        b.charge(1,c)?;if if positive{*p>=threshold}else{*p<=threshold}{
            let wrong=if positive{row.y==0.}else{row.y==1.};count+=1;error+=usize::from(wrong);
            *works.entry(row.work).or_default()|=wrong;
            *units.entry(row.unit).or_default()|=wrong;
        }
    }
    let work_errors=works.values().filter(|bad|**bad).count();
    let unit_errors=units.values().filter(|bad|**bad).count();
    Ok(json!({"threshold":threshold,"acceptedRows":count,"rowErrors":error,"acceptedWorks":works.len(),"workErrors":work_errors,
        "acceptedIndependentUnits":units.len(),"independentUnitErrors":unit_errors,
        "workErrorUpperBound":wilson(unit_errors,units.len(),z),"independentUnitErrorUpperBound":wilson(unit_errors,units.len(),z),
        "correlatedRowsCountedOnce":true,"unitPolicy":"connected components of original evidence roots, source groups and works",
        "confidenceNormalQuantile":z}))
}
fn select_disjoint_thresholds(rows:&[Row<'_>],scores:&[f64],z:f64,risk:f64,minimum:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<std::result::Result<[Value;2],Value>>{
    let mut thresholds=rows.iter().zip(scores).filter(|(row,_)|row.partition=="selection").map(|(_,p)|*p).collect::<Vec<_>>();
    let extent=thresholds.len()as u64;
    b.charge(extent.saturating_mul(u64::from(u64::BITS-extent.leading_zeros()).max(1)),c)?;
    thresholds.sort_by(f64::total_cmp);thresholds.dedup();
    let mut best_negative:Option<(usize,Value)>=None;
    let mut have_positive=false;let mut best_pair:Option<((usize,usize),[Value;2])>=None;
    for threshold in thresholds{
        let positive=assessment(rows,scores,"selection",threshold,true,z,b,c)?;
        let p=count(&positive["acceptedIndependentUnits"])?;
        if p>=minimum&&real(&positive["independentUnitErrorUpperBound"])?<=risk{
            have_positive=true;
            // Only strictly smaller negatives are enrolled so this pair
            // leaves an honest reject/uncertain gap. For a fixed positive
            // threshold the maximal prior negative support is sufficient.
            if let Some((n,negative))=&best_negative{
                let combined=n.checked_add(p).ok_or("E_LIMIT: calibration selective tail support")?;
                let rank=(combined,(*n).min(p));
                if best_pair.as_ref().is_none_or(|(current,_)|rank>*current){
                    best_pair=Some((rank,[negative.clone(),positive]));
                }
            }
        }
        let negative=assessment(rows,scores,"selection",threshold,false,z,b,c)?;
        let n=count(&negative["acceptedIndependentUnits"])?;
        if n>=minimum&&real(&negative["independentUnitErrorUpperBound"])?<=risk&&
            best_negative.as_ref().is_none_or(|(current,_)|n>*current){
            best_negative=Some((n,negative));
        }
    }
    if let Some((_,pair))=best_pair{return Ok(Ok(pair));}
    if best_negative.is_none()||!have_positive{
        return Ok(Err(json!({"state":"unresolved","reason":"no-source-work-supported-selective-threshold",
            "positive":best_negative.is_some(),"independent":false})));
    }
    Ok(Err(json!({"state":"unresolved","reason":"selective-thresholds-overlap","independent":false})))
}
pub fn fit(observations:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let input=array(observations)?;let maximum=count(&policy["maximumObservations"])?;let dimensions=count(&policy["dimensions"])?;
    let iterations=count(&policy["maximumIterations"])?;let line_steps=count(&policy["maximumLineSearch"])?;
    let tolerance=real(&policy["gradientTolerance"])?;let rank=real(&policy["rankTolerance"])?;let ridge=real(&policy["ridge"])?;
    if input.is_empty()||input.len()>maximum||dimensions==0||dimensions>count(&policy["maximumDimensions"])?||iterations==0||line_steps==0||tolerance<=0.||!(0. ..1.).contains(&rank)||ridge<0.{
        return Err("E_RANGE: bounded numerical calibration policy".into());
    }
    let n=dimensions.checked_add(1).ok_or("E_LIMIT: calibration features")?;
    let matrix=(n as u64).checked_mul(n as u64).and_then(|v|v.checked_mul(48)).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: calibration matrix workspace")?;
    let stride=(n as u64).checked_mul(24).and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: calibration row workspace")?;
    let reserved=(input.len()as u64).checked_mul(stride).and_then(|v|v.checked_add(matrix)).ok_or("E_LIMIT: calibration workspace")?;b.reserve(reserved)?;
    let mut rows=Vec::new();let mut identities=BTreeSet::new();let mut groups=BTreeMap::<String,String>::new();let mut roots=BTreeMap::<String,String>::new();
    let mut class_works=BTreeMap::<(String,u8),BTreeSet<usize>>::new();let mut evidence=BTreeSet::new();let mut source=None;
    let mut parents=(0..input.len()).collect::<Vec<_>>();let mut correlated=BTreeMap::<(u8,&str),usize>::new();
    for(index,value)in input.iter().enumerate(){
        b.charge(n as u64+1,c)?;let id=text(&value["id"])?;let work=text(&value["sourceWork"])?;let partition=text(&value["partition"])?;
        if !identities.insert(id)||!matches!(partition,"fit"|"selection"|"evaluation")||value["predictionSource"]==value["referenceSource"]{
            return Err("E_EVIDENCE: unique source-bound predictions and independent reference authority required".into());
        }
        let producer=&value["producer"];
        if !producer.is_object()||producer["namespace"].as_str().is_none_or(str::is_empty)||producer["revision"].as_str().is_none_or(str::is_empty)||producer["mechanism"].as_str().is_none_or(str::is_empty){return Err("E_EVIDENCE: exact operative prediction producer required".into());}
        if source.as_ref().is_some_and(|prior|prior!=producer){return Err("E_STALE: calibration may not mix learned mechanism revisions".into());}source=Some(producer.clone());
        let actual_groups=array(&value["sourceGroups"])?;let actual_roots=array(&value["sourceRoots"])?;
        if actual_groups.is_empty()||actual_roots.is_empty(){return Err("E_EVIDENCE: complete original source/work grouping".into());}
        for group in actual_groups.iter().chain(std::iter::once(&value["sourceWork"])){
            let group=text(group)?;if groups.insert(group.into(),partition.into()).is_some_and(|p|p!=partition){return Err("E_EVIDENCE: correlated identity/work source crosses calibration partitions".into());}
        }
        for root in actual_roots{let root=text(root)?;if roots.insert(root.into(),partition.into()).is_some_and(|p|p!=partition){return Err("E_EVIDENCE: original evidence reused across fit/selection/evaluation".into());}evidence.insert(root.to_owned());}
        // A single work can have many frames/subjects, and distinct works can
        // share an original or declared acquisition group. Count the entire
        // connected component once when bounding independent decision error.
        for(kind,identifier)in actual_groups.iter().map(|v|(0,v)).chain(actual_roots.iter().map(|v|(1,v))).chain(std::iter::once((0,&value["sourceWork"]))){
            b.charge(1,c)?;let identifier=text(identifier)?;
            if let Some(previous)=correlated.get(&(kind,identifier)){
                let a=root(&mut parents,index);let z=root(&mut parents,*previous);parents[a]=z;
            }else{b.reserve((identifier.len()as u64).checked_mul(4).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: calibration source grouping")?)?;correlated.insert((kind,identifier),index);}
        }
        let label=value["label"].as_bool().ok_or("E_TYPE: actual independent binary reference outcome")?;
        let features=array(&value["features"])?;if features.len()!=dimensions{return Err("E_SHAPE: actual calibration features".into());}
        let mut x=vec![1.];for v in features{x.push(real(v)?);}
        let weight=real(&value["weight"])?;if weight<=0.{return Err("E_RANGE: positive evidence weight".into());}
        rows.push(Row{x,y:if label{1.}else{0.},weight,work,partition,unit:index});
    }
    for(index,row)in rows.iter_mut().enumerate(){
        row.unit=root(&mut parents,index);
        class_works.entry((row.partition.into(),u8::from(row.y==1.))).or_default().insert(row.unit);
    }
    for phase in ["fit","selection","evaluation"]{
        let minimum=count(&policy["minimumClassWorks"][phase])?;
        if minimum==0||(0..=1).any(|label|class_works.get(&(phase.into(),label)).is_none_or(|works|works.len()<minimum)){
            return Err("E_EVIDENCE: positive and negative independent works required in every calibration phase".into());
        }
    }
    // Scale only using fit observations; held-out values do not influence any
    // fitted parameter, normalization, stopping test or threshold selection.
    let mut means=vec![0.;n];let mut scales=vec![1.;n];let weight=rows.iter().filter(|row|row.partition=="fit").map(|row|row.weight).sum::<f64>();
    if !weight.is_finite()||weight<=0.{return Err("E_NUMERIC: calibration total weight".into());}
    for j in 1..n{means[j]=rows.iter().filter(|r|r.partition=="fit").map(|r|r.weight*r.x[j]).sum::<f64>()/weight;
        let variance=rows.iter().filter(|r|r.partition=="fit").map(|r|r.weight*(r.x[j]-means[j]).powi(2)).sum::<f64>()/weight;
        if !variance.is_finite()||variance<=rank*rank{return Ok(json!({"state":"unresolved","reason":"rank-deficient-calibration-evidence","feature":j-1,"independent":false}));}scales[j]=variance.sqrt();}
    for row in &mut rows{for j in 1..n{row.x[j]=(row.x[j]-means[j])/scales[j];}}
    let bounds=array(&policy["coefficientBounds"])?;if bounds.len()!=n{return Err("E_SHAPE: calibration coefficient domains include the intercept".into());}
    let mut intervals=Vec::new();for bound in bounds{let low=real(&bound["minimum"])?;let high=real(&bound["maximum"])?;if low>high{return Err("E_RANGE: calibrated coefficient bounds".into());}intervals.push((low,high));}
    let original=|coefficients:&[f64]|{let mut result=coefficients.to_vec();
        for j in 1..n{result[j]=coefficients[j]/scales[j];result[0]-=result[j]*means[j];}result};
    let project=|coefficients:&mut [f64]|{
        // Policy domains belong to the actual consumer's feature units. Fit
        // normalization must not silently change the permitted intercept or
        // coefficient range when evidence has a different scale or origin.
        let mut native=original(coefficients);for(i,w)in native.iter_mut().enumerate(){*w=w.clamp(intervals[i].0,intervals[i].1);}
        coefficients[0]=native[0];for j in 1..n{coefficients[j]=native[j]*scales[j];coefficients[0]+=native[j]*means[j];}
    };
    let mut coefficients=vec![0.;n];project(&mut coefficients);let mut objective=loss(&rows,&coefficients,ridge,b,c)?;let mut converged=false;let mut used=0;let mut residual=f64::INFINITY;
    for iteration in 0..iterations{
        used=iteration+1;let mut gradient=vec![0.;n];let mut hessian=vec![0.;n*n];
        for row in rows.iter().filter(|r|r.partition=="fit"){
            b.charge(n as u64*n as u64*3+32,c)?;let p=sigmoid(row.x.iter().zip(&coefficients).map(|(x,w)|x*w).sum());let w=row.weight/weight;
            for j in 0..n{gradient[j]+=w*(p-row.y)*row.x[j];for k in 0..n{hessian[j*n+k]+=w*p*(1.-p)*row.x[j]*row.x[k];}}
        }
        for j in 1..n{gradient[j]+=ridge*coefficients[j];hessian[j*n+j]+=ridge;}
        let native=original(&coefficients);let mut native_gradient=gradient.clone();
        for j in 1..n{native_gradient[j]=gradient[j]*scales[j]+gradient[0]*means[j];}
        residual=native.iter().zip(&native_gradient).enumerate().map(|(j,(w,g))|
            ((w-g).clamp(intervals[j].0,intervals[j].1)-w).abs()).fold(0.,f64::max);
        if residual<=tolerance{converged=true;break;}
        let direction=solve(hessian,gradient.clone(),n,rank,b,c)?.unwrap_or(gradient);
        let mut step=1.;let mut accepted=None;
        for _ in 0..line_steps{let mut next=coefficients.iter().zip(&direction).map(|(w,d)|w-step*d).collect::<Vec<_>>();project(&mut next);
            let candidate=loss(&rows,&next,ridge,b,c)?;
            if candidate<objective{accepted=Some((next,candidate));break;}step*=0.5;}
        if let Some((next,value))=accepted{coefficients=next;objective=value;}else{break;}
    }
    if !converged{return Ok(json!({"state":"unresolved","reason":"calibration-fit-not-converged","iterations":used,"projectedGradient":residual,"independent":false}));}
    let scores=rows.iter().map(|row|sigmoid(row.x.iter().zip(&coefficients).map(|(x,w)|x*w).sum())).collect::<Vec<_>>();
    let z=real(&policy["confidenceNormalQuantile"])?;let risk=real(&policy["maximumAcceptedWorkError"])?;let minimum=count(&policy["minimumAcceptedWorks"])?;
    if z<=0.||!(0. ..1.).contains(&risk)||minimum==0{return Err("E_RANGE: independently specified selective calibration risk".into());}
    let selected=match select_disjoint_thresholds(&rows,&scores,z,risk,minimum,b,c)?{
        Ok(pair)=>pair,Err(unresolved)=>return Ok(unresolved),
    };
    let negative=real(&selected[0]["threshold"])?;let positive=real(&selected[1]["threshold"])?;
    let mut evaluations=Vec::new();let mut passed=true;
    for(index,threshold)in [negative,positive].iter().enumerate(){let actual=assessment(&rows,&scores,"evaluation",*threshold,index==1,z,b,c)?;
        passed&=count(&actual["acceptedIndependentUnits"])? >=minimum&&real(&actual["independentUnitErrorUpperBound"])?<=risk;evaluations.push(actual);}
    let native=original(&coefficients);
    let body=json!({"schema":"asterion.recognition-calibration-fit/1","producer":source,"logisticCoefficients":native,
        "positiveThreshold":positive,"negativeThreshold":negative,"selection":selected,"evaluation":evaluations,
        "fit":{"iterations":used,"loss":objective,"projectedGradient":residual,"ridge":ridge,"normalizationFitOnly":true,
            "coefficientBoundsInOriginalFeatureUnits":bounds,"stoppingPolicy":"projected original-coordinate KKT residual"},
        "evidence":evidence,"independenceScope":"source/work-disjoint reference observations; frozen coefficients and selected thresholds before evaluation",
        "canonicalWrite":false,"generalQualityAcceptance":false,"independent":passed});
    let revision=crate::operative::digest("recognition-calibration-fit",&body)?;
    Ok(json!({"state":if passed{"fitted"}else{"unresolved"},"reason":if passed{Value::Null}else{json!("independent-evaluation-risk-bound-failed")},"calibration":body,"revision":revision}))
}

#[cfg(test)]
mod future_calibration_tests{
    use super::*;
    #[test]fn exact_probability_bound_retains_small_sample_uncertainty(){assert!(wilson(0,2,1.96)>0.5);assert!(wilson(0,1000,1.96)<0.004);assert_eq!(wilson(0,0,1.96),1.);}
    #[test]fn stable_logistic_extremes_remain_finite(){for x in [-10000.,-700.,0.,700.,10000.]{assert!(softplus(x).is_finite());assert!((0. ..=1.).contains(&sigmoid(x)));}}
    #[test]fn rank_failure_cannot_create_confidence(){let cancel=AtomicBool::new(false);let mut budget=Budget::new(1_000_000,1<<20);assert!(solve(vec![1.,1.,1.,1.],vec![1.,1.],2,1e-10,&mut budget,&cancel).unwrap().is_none());}
    #[test]fn feasible_disjoint_calibration_tails_survive_overlapping_individual_optima(){
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(8<<20,1<<20);
        let rows=["a","b","c","d","held-out"].into_iter().enumerate().map(|(i,work)|Row{
            x:vec![],y:if i%2==0{0.}else{1.},weight:1.,work,partition:if i<4{"selection"}else{"evaluation"},unit:i,
        }).collect::<Vec<_>>();
        let scores=[0.1,0.3,0.6,0.9,0.99];
        let negative_alone=assessment(&rows,&scores,"selection",0.9,false,0.1,&mut budget,&cancel).unwrap();
        let positive_alone=assessment(&rows,&scores,"selection",0.1,true,0.1,&mut budget,&cancel).unwrap();
        for overlapping in [negative_alone,positive_alone]{
            assert_eq!(overlapping["acceptedIndependentUnits"],4);
            assert!(overlapping["independentUnitErrorUpperBound"].as_f64().unwrap()<=0.9);
        }
        let paired=select_disjoint_thresholds(&rows,&scores,0.1,0.9,1,&mut budget,&cancel).unwrap().unwrap();
        assert_eq!(paired[0]["threshold"],0.3);
        assert_eq!(paired[1]["threshold"],0.6);
        assert_eq!(paired[0]["acceptedIndependentUnits"],2);
        assert_eq!(paired[1]["acceptedIndependentUnits"],2);
        let without_holdout=select_disjoint_thresholds(&rows[..4],&scores[..4],0.1,0.9,1,&mut budget,&cancel).unwrap().unwrap();
        assert_eq!(paired,without_holdout);
        let tied=select_disjoint_thresholds(&rows,&[0.5;5],0.1,0.9,1,&mut budget,&cancel).unwrap().unwrap_err();
        assert_eq!(tied["reason"],"selective-thresholds-overlap");
    }
    #[test]fn repeated_correlated_sources_do_not_artificially_increase_independent_support(){
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(8<<20,1<<20);
        let rows=(0..1000).map(|_|Row{x:vec![1.,1.],y:1.,weight:1.,work:"one-recording",partition:"evaluation",unit:7}).collect::<Vec<_>>();
        let measured=assessment(&rows,&vec![0.99;1000],"evaluation",0.9,true,1.96,&mut budget,&cancel).unwrap();
        assert_eq!(measured["acceptedRows"],1000);assert_eq!(measured["acceptedIndependentUnits"],1);
        assert!(measured["independentUnitErrorUpperBound"].as_f64().unwrap()>0.79);
    }
}
