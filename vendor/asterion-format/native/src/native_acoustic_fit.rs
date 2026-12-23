//! Bounded acoustic system identification from actual sample-domain evidence.
//! The file supplies source topology, physical parameter domains and the held-out
//! admission policy. This code contains no instrument, musical style or voice.
//! Normal equations are accumulated in sample order; no corpus-sized design
//! matrix is materialized. Nonlinear coordinates use bounded variable projection.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

fn number(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite acoustic quantity".into())}
fn size(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact acoustic extent")?)?)}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()).ok_or_else(||"E_TYPE: actual acoustic source identity".into())}
fn list(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: native acoustic sequence".into())}
fn bytes(n:usize,w:usize)->Result<u64>{Ok(u64::try_from(n.checked_mul(w).ok_or("E_LIMIT: acoustic workspace")?)?)}

struct Signal<'a>{values:&'a [Value],samples:usize,channels:usize,planar:bool}
impl<'a> Signal<'a>{
    fn read(value:&'a Value)->Result<Self>{
        let shape=list(&value["shape"])?;
        let (samples,channels,planar)=if shape.len()==3&&shape[0]==1{(size(&shape[2])?,size(&shape[1])?,true)}
            else if shape.len()==2&&value["layout"]=="TC"{(size(&shape[0])?,size(&shape[1])?,false)}
            else{return Err("E_TYPE: acoustic source requires explicit NCT or TC sample layout".into())};
        let values=list(&value["values"])?;
        if samples==0||channels==0||samples.checked_mul(channels)!=Some(values.len()){
            return Err("E_TYPE: actual acoustic sample extent".into());
        }
        Ok(Self{values,samples,channels,planar})
    }
    fn at(&self,sample:usize,channel:usize)->Result<f64>{number(&self.values[if self.planar{channel*self.samples+sample}else{sample*self.channels+channel}])}
}
struct Observation<'a>{id:&'a str,work:&'a str,partition:&'a str,value:&'a Value,signal:Signal<'a>,rate:f64,onset:usize,gate:usize,frequency:f64,velocity:f64,sigma:f64}
#[derive(Clone)]struct Partial{frequency:f64,decay:f64,rise:f64}
struct Variable{partial:usize,field:&'static str,minimum:f64,maximum:f64,step:f64,tolerance:f64}
fn parameter(p:&Partial,field:&str)->f64{match field{"frequency"=>p.frequency,"decayPerSecond"=>p.decay,_=>p.rise}}
fn set(p:&mut Partial,field:&str,value:f64){match field{"frequency"=>p.frequency=value,"decayPerSecond"=>p.decay=value,_=>p.rise=value}}
fn curve(points:&Value,x:f64,after:&str)->Result<f64>{
    let rows=list(points)?;if rows.is_empty(){return Err("E_TYPE: actual acoustic control curve".into());}
    let mut previous=None;let mut result=None;
    for row in rows{let t=number(&row["time"])?;let y=number(&row["gain"])?;
        if t<0.||y<0.||previous.is_some_and(|(last,_)|t<=last){return Err("E_RANGE: acoustic control curve order/gain".into());}
        if let Some((a,b))=previous{if x>=a&&x<t{result=Some(b+(y-b)*(x-a)/(t-a));}}
        previous=Some((t,y));
    }
    let(last,gain)=previous.ok_or("E_TYPE: acoustic curve")?;
    if x>=last{Ok(if after=="hold"{gain}else{0.})}else{Ok(result.unwrap_or(0.))}
}
fn basis(model:&Value,partials:&[Partial],row:&Observation<'_>,sample:usize,channel:usize,out:&mut[f64])->Result<()>{
    let channels=list(&model["channels"])?;let state=&channels[channel];
    let delay=number(&state["delaySeconds"])?;let gain=number(&state["gain"])?;let tail=number(&model["tailSeconds"])?;
    if delay<0.||gain<0.||tail<0.{return Err("E_RANGE: actual passive acoustic source clock and gain".into());}
    let t=(sample as f64-row.onset as f64)/row.rate-delay;let duration=row.gate as f64/row.rate;
    let relative=if model["envelope"]["domain"]=="note-normalized"{t/duration}else{t};
    let envelope=if t>=0.&&t<duration+tail{curve(&model["envelope"]["knots"],relative,text(&model["envelope"]["after"])?)?}else{0.};
    let velocity=curve(&model["velocityCurve"],row.velocity,"hold")?;
    for (i,p) in partials.iter().enumerate(){
        let f=if model["frequencyPolicy"]=="note-ratio"{p.frequency*row.frequency}else{p.frequency};
        if f<=0.||f>=row.rate/2.||p.decay<0.||p.rise<0.{return Err("E_RANGE: acoustic candidate exceeds its sampled/physical domain".into());}
        let positive=t.max(0.);let rise=if p.rise==0.{1.}else{-(-p.rise*positive).exp_m1()};
        let a=envelope*velocity*gain*(-p.decay*positive).exp()*rise;
        let phase=std::f64::consts::TAU*f*t;
        out[2*i]=a*phase.sin();out[2*i+1]=a*phase.cos();
        if !out[2*i].is_finite()||!out[2*i+1].is_finite(){return Err("E_NUMERIC: acoustic basis overflow".into());}
    }Ok(())
}
/// Solve an identified, unregularized positive definite normal system. A
/// stabilizing ridge must never disguise an unobserved acoustic degree of freedom.
fn solve(matrix:&[f64],right:&[f64],tolerance:f64,budget:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<f64>,f64)>>{
    let n=right.len();let mut lower=vec![0.;n*n];let scale=(0..n).map(|i|matrix[i*n+i]).fold(0.,f64::max);
    if scale<=0.||!scale.is_finite(){return Ok(None);}
    let mut smallest=f64::INFINITY;
    for i in 0..n{for j in 0..=i{budget.charge(j as u64+1,c)?;let mut x=matrix[i*n+j];
        for k in 0..j{x-=lower[i*n+k]*lower[j*n+k];}
        if i==j{if !x.is_finite()||x<=tolerance*scale{return Ok(None);}smallest=smallest.min(x/scale);lower[i*n+j]=x.sqrt();}
        else{lower[i*n+j]=x/lower[j*n+j];}
    }}
    let mut result=right.to_vec();
    for i in 0..n{budget.charge(i as u64+1,c)?;for j in 0..i{result[i]-=lower[i*n+j]*result[j];}result[i]/=lower[i*n+i];}
    for i in (0..n).rev(){budget.charge((n-i)as u64,c)?;for j in i+1..n{result[i]-=lower[j*n+i]*result[j];}result[i]/=lower[i*n+i];}
    if result.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: finite identified acoustic coefficients".into());}Ok(Some((result,smallest)))
}
struct Projection{loss:f64,energy:f64,coefficients:Vec<Vec<f64>>,rank:f64,observed:usize}
fn project(model:&Value,partials:&[Partial],rows:&[&Observation<'_>],rank:f64,phase_independent:bool,
    coefficients:Option<&[Vec<f64>]>,budget:&mut Budget,c:&AtomicBool)->Result<Option<Projection>>{
    let n=partials.len()*2;let groups=if phase_independent{rows.len()}else{1};
    let basis_work=list(&model["envelope"]["knots"])?.len().checked_add(list(&model["velocityCurve"])?.len())
        .and_then(|v|v.checked_mul(32)).and_then(|v|v.checked_add(n*32)).ok_or("E_LIMIT: acoustic basis work")?;
    let mut weights=BTreeMap::new();for row in rows{*weights.entry(row.work).or_insert(0usize)+=1;}
    let mut all=Vec::new();let mut witness=f64::INFINITY;
    let mut b=vec![0.;n];
    for group in 0..groups{
        if let Some(given)=coefficients{all.push(given.get(group).ok_or("E_TYPE: acoustic coefficient groups")?.clone());continue;}
        let mut matrix=vec![0.;n*n];let mut right=vec![0.;n];
        for (index,row) in rows.iter().enumerate(){if phase_independent&&index!=group{continue;}
            let weight=1./(row.sigma*row.sigma*weights[row.work]as f64*row.signal.samples as f64*row.signal.channels as f64);
            if !weight.is_finite(){return Err("E_NUMERIC: actual acoustic observation weight".into());}
            for sample in 0..row.signal.samples{for channel in 0..row.signal.channels{
                budget.charge((n.checked_mul(n+1).and_then(|v|v.checked_add(basis_work)).ok_or("E_LIMIT: acoustic fit work")?)as u64,c)?;
                basis(model,partials,row,sample,channel,&mut b)?;let y=row.signal.at(sample,channel)?;
                for i in 0..n{right[i]+=weight*b[i]*y;for j in 0..=i{matrix[i*n+j]+=weight*b[i]*b[j];}}
            }}
        }
        for i in 0..n{for j in 0..i{matrix[j*n+i]=matrix[i*n+j];}}
        let Some((solution,pivot))=solve(&matrix,&right,rank,budget,c)?else{return Ok(None)};
        witness=witness.min(pivot);all.push(solution);
    }
    let(mut loss,mut energy,mut observed)=(0.,0.,0usize);
    for(index,row)in rows.iter().enumerate(){let beta=&all[if phase_independent{index}else{0}];
        let weight=1./(row.sigma*row.sigma*weights[row.work]as f64*row.signal.samples as f64*row.signal.channels as f64);
        for sample in 0..row.signal.samples{for channel in 0..row.signal.channels{
            budget.charge(n as u64+basis_work as u64+1,c)?;basis(model,partials,row,sample,channel,&mut b)?;
            let y=row.signal.at(sample,channel)?;let predicted=b.iter().zip(beta).map(|(x,a)|x*a).sum::<f64>();
            loss+=weight*(predicted-y).powi(2);energy+=weight*y*y;observed=observed.checked_add(1).ok_or("E_LIMIT: actual acoustic sample count")?;
        }}
    }
    if !loss.is_finite()||!energy.is_finite(){return Err("E_NUMERIC: finite acoustic residual".into());}
    Ok(Some(Projection{loss,energy,coefficients:all,rank:witness,observed}))
}

pub fn fit(model:&Value,observations:&Value,policy:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=list(observations)?;let modes=list(&model["partials"])?;let channels=list(&model["channels"])?;
    let maximum_rows=size(&policy["maximumObservations"])?;let maximum_modes=size(&policy["maximumPartials"])?;
    let iterations=size(&policy["maximumIterations"])?;let max_samples=size(&policy["maximumSamples"])?;
    let rank=number(&policy["rankTolerance"])?;let loss_tolerance=number(&policy["lossTolerance"])?;
    let admission=number(&policy["maximumSelectionRms"])?;
    let fit_works=size(&policy["minimumFitWorks"])?;let selection_works=size(&policy["minimumSelectionWorks"])?;
    if rows.is_empty()||rows.len()>maximum_rows||modes.is_empty()||modes.len()>maximum_modes||channels.is_empty()||iterations==0||
        fit_works==0||selection_works==0||!(0.<rank&&rank<1.)||loss_tolerance<=0.||admission<=0.||!matches!(model["phasePolicy"].as_str(),Some("fixed"|"seeded-uniform"))||
        !matches!(model["frequencyPolicy"].as_str(),Some("note-ratio"|"absolute-hz"))||
        !matches!(model["envelope"]["domain"].as_str(),Some("note-normalized"|"seconds"))||
        !matches!(model["envelope"]["after"].as_str(),Some("hold"|"zero")){
        return Err("E_TYPE: bounded declared acoustic identification profile".into());
    }
    let n=modes.len().checked_mul(2).ok_or("E_LIMIT: acoustic modal extent")?;
    let vectors=n.checked_mul(rows.len()).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: acoustic coefficient groups")?;
    let records=rows.len().checked_mul(128).ok_or("E_LIMIT: acoustic observation groups")?;
    let memory=bytes(n.checked_mul(n).and_then(|v|v.checked_mul(4)).and_then(|v|v.checked_add(vectors))
        .and_then(|v|v.checked_add(records)).ok_or("E_LIMIT: acoustic fitting workspace")?,8)?
        .checked_add(crate::native_program::value_bytes(model,budget.max_bytes,0)?.checked_mul(4).ok_or("E_LIMIT: acoustic output model")?)
        .ok_or("E_LIMIT: acoustic output workspace")?;
    budget.reserve(memory)?;
    let mut identities=BTreeSet::new();let mut works=BTreeMap::new();let mut sources=BTreeMap::new();let mut actual=Vec::new();
    for row in rows{
        budget.charge(1,c)?;let id=text(&row["id"])?;let work=text(&row["sourceWork"])?;let partition=text(&row["partition"])?;
        if !identities.insert(id)||!matches!(partition,"fit"|"selection")||works.insert(work,partition).is_some_and(|previous|previous!=partition){
            return Err("E_SCOPE: acoustic evidence identity or independent work partition".into());
        }
        let roots=list(&row["sourceRoots"])?;if roots.is_empty(){return Err("E_SCOPE: actual acoustic original evidence roots".into());}
        for root in roots{let root=text(root)?;if sources.insert(root,partition).is_some_and(|previous|previous!=partition){return Err("E_SCOPE: acoustic original bytes cross evidence partitions".into());}}
        let signal=Signal::read(&row["signal"])?;let rate=size(&row["sampleRate"])?;let onset=size(&row["onsetSample"])?;let gate=size(&row["gateSamples"])?;
        let frequency=number(&row["frequencyHz"])?;let velocity=number(&row["velocity"])?;let sigma=number(&row["sigma"])?;
        if signal.samples>max_samples||signal.channels!=channels.len()||rate==0||gate==0||onset.checked_add(gate).is_none_or(|v|v>signal.samples)||
            frequency<=0.||frequency>=rate as f64/2.||!(0.<=velocity&&velocity<=1.)||sigma<=0.{return Err("E_RANGE: observed acoustic clock and physical values".into());}
        actual.push(Observation{id,work,partition,value:row,signal,rate:rate as f64,onset,gate,frequency,velocity,sigma});
    }
    if works.values().filter(|&&p|p=="fit").count()<fit_works||works.values().filter(|&&p|p=="selection").count()<selection_works{
        return Err("E_SCOPE: independent acoustic fit and selection works are required".into());
    }
    let mut partials=modes.iter().map(|p|Ok(Partial{frequency:number(&p["frequency"])?,decay:number(&p["decayPerSecond"])?,rise:number(&p["risePerSecond"])?})).collect::<Result<Vec<_>>>()?;
    let mut variables=Vec::new();let mut unique=BTreeSet::new();
    for value in list(&model["fitVariables"])?{
        let partial=size(&value["partial"])?;let field=match text(&value["field"])?{"frequency"=>"frequency","decayPerSecond"=>"decayPerSecond","risePerSecond"=>"risePerSecond",_=>return Err("E_TYPE: actual acoustic parameter coordinate".into())};
        let minimum=number(&value["minimum"])?;let maximum=number(&value["maximum"])?;let step=number(&value["step"])?;let tolerance=number(&value["tolerance"])?;
        if partial>=partials.len()||!unique.insert((partial,field))||minimum>maximum||step<=0.||tolerance<=0.||minimum<0.||
            parameter(&partials[partial],field)<minimum||parameter(&partials[partial],field)>maximum{return Err("E_RANGE: acoustic parameter domain or initialization".into());}
        variables.push(Variable{partial,field,minimum,maximum,step,tolerance});
    }
    let fit=actual.iter().filter(|row|row.partition=="fit").collect::<Vec<_>>();let selection=actual.iter().filter(|row|row.partition=="selection").collect::<Vec<_>>();
    let phase_independent=model["phasePolicy"]=="seeded-uniform";
    let Some(mut best)=project(model,&partials,&fit,rank,phase_independent,None,budget,c)?else{return Ok(json!({"state":"unresolved","reason":"underidentified-modal-basis","independentlyAccepted":false}));};
    let mut steps=variables.iter().map(|v|v.step).collect::<Vec<_>>();let mut trace=Vec::new();let mut converged=variables.is_empty();
    for iteration in 0..iterations{
        if converged{break;}let before=best.loss;let mut changed=false;
        for(index,v)in variables.iter().enumerate(){budget.charge(1,c)?;let origin=parameter(&partials[v.partial],v.field);
            let mut choice=None;
            for sign in [-1.,1.]{let proposed=(origin+sign*steps[index]).clamp(v.minimum,v.maximum);if proposed==origin{continue;}
                let mut candidate=partials.clone();set(&mut candidate[v.partial],v.field,proposed);
                if let Some(value)=project(model,&candidate,&fit,rank,phase_independent,None,budget,c)?{
                    if value.loss<best.loss&&choice.as_ref().is_none_or(|(_,old):&(Vec<Partial>,Projection)|value.loss<old.loss){choice=Some((candidate,value));}
                }
            }
            if let Some((candidate,value))=choice{partials=candidate;best=value;changed=true;}else{steps[index]*=0.5;}
        }
        converged=steps.iter().zip(&variables).all(|(step,v)|*step<=v.tolerance)&&before-best.loss<=loss_tolerance*before.max(1.);
        trace.push(json!({"iteration":iteration,"loss":best.loss,"improvement":before-best.loss,"changed":changed,"maximumStep":steps.iter().copied().fold(0.,f64::max),"converged":converged}));
        budget.reserve(1024)?;
    }
    if !converged{return Ok(json!({"state":"unresolved","reason":"bounded-acoustic-coordinate-search-needs-more-work","trace":trace,"independentlyAccepted":false}));}
    let mut next=model.clone();
    for(index,p)in partials.iter().enumerate(){let target=&mut next["partials"][index];target["frequency"]=json!(p.frequency);target["decayPerSecond"]=json!(p.decay);target["risePerSecond"]=json!(p.rise);
        let mut amplitude=0.;let mut phases=Vec::new();
        for(group,beta)in best.coefficients.iter().enumerate(){amplitude+=beta[2*index].hypot(beta[2*index+1]);
            phases.push(json!({"phaseRadians":beta[2*index+1].atan2(beta[2*index]),"amplitude":beta[2*index].hypot(beta[2*index+1]),"observation":if phase_independent{json!(fit[group].id)}else{Value::Null}}));}
        target["amplitude"]=json!(amplitude/best.coefficients.len()as f64);
        if phase_independent{target["phaseObservations"]=json!(phases);}else{target["phaseRadians"]=phases[0]["phaseRadians"].clone();}
    }
    // Independent-phase recordings need a nuisance phase estimate. The
    // acceptance residual below additionally checks held-out amplitude against
    // the frozen fit amplitude; selection never updates the published model.
    let checked=if phase_independent{project(model,&partials,&selection,rank,true,None,budget,c)?}
        else{project(model,&partials,&selection,rank,false,Some(&best.coefficients),budget,c)?};
    let Some(checked)=checked else{return Ok(json!({"state":"unresolved","reason":"underidentified-independent-acoustic-selection","independentlyAccepted":false}));};
    let mut amplitude_error=0.;
    if phase_independent{for beta in &checked.coefficients{for index in 0..partials.len(){let expected=number(&next["partials"][index]["amplitude"])?;
        amplitude_error+=(beta[2*index].hypot(beta[2*index+1])-expected).powi(2);}}
        amplitude_error=(amplitude_error/(checked.coefficients.len()*partials.len())as f64).sqrt();}
    let rms=(checked.loss/selection.iter().map(|r|r.work).collect::<BTreeSet<_>>().len()as f64).sqrt();
    let accepted=rms<=admission&&(!phase_independent||amplitude_error<=number(&policy["maximumSelectionAmplitudeRms"])?);
    let report=json!({"method":"native-bounded-variable-projection","normalMatrix":"streamed-sample-order","fitLoss":best.loss,"fitSignalEnergy":best.energy,
        "observedScalars":best.observed,"minimumRelativeCholeskyPivot":best.rank,"selectionRms":rms,"selectionAmplitudeRms":amplitude_error,
        "selectionAccepted":accepted,"independentSelectionDoesNotUpdateParameters":true,"sourceWorks":works,"trace":trace,
        "independentPerceptualAndOriginalityAcceptance":"required"});
    next["fit"]=report.clone();next["evidence"]=json!(actual.iter().map(|r|r.value["sourceRoots"].clone()).collect::<Vec<_>>());
    next["uncertainty"]=json!({"observations":actual.iter().map(|r|r.value["uncertainty"].clone()).collect::<Vec<_>>(),"fit":report});
    Ok(json!({"state":if accepted{"fitted"}else{"unresolved"},"reason":if accepted{Value::Null}else{json!("independent-acoustic-selection-failed")},
        "model":next,"measurement":report,"independentlyAccepted":false,"canonicalWrite":false}))
}

#[cfg(test)]
mod future_acceptance {
    use super::*;
    fn case()->(Value,Value,Value){
        let model=json!({"partials":[{"frequency":37.,"decayPerSecond":0.4,"risePerSecond":0.,"amplitude":0.,"phaseRadians":0.}],
            "fitVariables":[{"partial":0,"field":"frequency","minimum":35.,"maximum":45.,"step":1.,"tolerance":0.001}],
            "channels":[{"gain":1.,"delaySeconds":0.}],"tailSeconds":0.,"phasePolicy":"fixed","frequencyPolicy":"absolute-hz",
            "velocityCurve":[{"time":0.,"gain":1.},{"time":1.,"gain":1.}],"envelope":{"domain":"seconds","after":"hold","knots":[{"time":0.,"gain":1.},{"time":1.,"gain":1.}]}});
        let values=(0..1000).map(|i|{let t=i as f64/1000.;0.3*(-0.4*t).exp()*(std::f64::consts::TAU*40.*t+0.2).sin()}).collect::<Vec<_>>();
        let rows=json!([{"id":"fit-recording","sourceWork":"fit-work","sourceRoots":["fit-original"],"partition":"fit","sampleRate":1000,"onsetSample":0,"gateSamples":1000,
            "frequencyHz":40.,"velocity":1.,"sigma":1.,"signal":{"shape":[1,1,1000],"values":values},"uncertainty":[]},
            {"id":"selection-recording","sourceWork":"selection-work","sourceRoots":["selection-original"],"partition":"selection","sampleRate":1000,"onsetSample":0,"gateSamples":1000,
            "frequencyHz":40.,"velocity":1.,"sigma":1.,"signal":{"shape":[1,1,1000],"values":values},"uncertainty":[]}]);
        let policy=json!({"maximumObservations":2,"maximumPartials":8,"maximumIterations":50,"maximumSamples":1000,"minimumFitWorks":1,"minimumSelectionWorks":1,
            "rankTolerance":1e-10,"lossTolerance":1e-10,"maximumSelectionRms":1e-5,"maximumSelectionAmplitudeRms":1e-5});(model,rows,policy)
    }
    #[test]fn acquires_measured_frequency_amplitude_phase_on_disjoint_recordings(){
        let(model,rows,policy)=case();let result=fit(&model,&rows,&policy,&mut Budget::new(64<<20,100_000_000),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["state"],"fitted");let p=&result["model"]["partials"][0];
        assert!((p["frequency"].as_f64().unwrap()-40.).abs()<0.01);
        assert!((p["amplitude"].as_f64().unwrap()-0.3).abs()<0.001);
        assert!((p["phaseRadians"].as_f64().unwrap()-0.2).abs()<0.001);
        assert_eq!(result["independentlyAccepted"],false);
    }
    #[test]fn same_original_cannot_be_both_fit_and_selection(){
        let(model,mut rows,policy)=case();rows[1]["sourceRoots"]=rows[0]["sourceRoots"].clone();
        assert!(fit(&model,&rows,&policy,&mut Budget::new(64<<20,100_000_000),&AtomicBool::new(false)).is_err());
    }
    #[test]fn unsupported_heldout_signal_is_not_published_as_a_fit(){
        let(model,mut rows,policy)=case();rows[1]["signal"]["values"]=json!(vec![0.;1000]);
        let result=fit(&model,&rows,&policy,&mut Budget::new(64<<20,100_000_000),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["state"],"unresolved");assert_eq!(result["canonicalWrite"],false);
    }
}
