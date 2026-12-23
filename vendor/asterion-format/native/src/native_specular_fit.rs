//! Identify passive specular pressure response from measurable isolated direct
//! and one-facet reflections, with held-out measured capture comparison.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::f64::consts::PI;
use std::sync::atomic::AtomicBool;
#[path="native_room_broadband_fit.rs"]mod broadband;

fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact reflection calibration count")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite reflection calibration number".into())}
fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: reflection calibration sequence".into())}
fn bytes(n:usize,w:usize)->Result<u64>{Ok(u64::try_from(n.checked_mul(w).ok_or("E_LIMIT: reflection calibration storage")?)?)}
type Path=(usize,usize,f64,f64);
struct Projection { pressure:f64, relative_error:f64 }

fn measure(signal:&[Value],clock:f64,support:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Projection>>{
    if clock<support as f64||clock+support as f64>=signal.len() as f64{return Ok(None);}
    let center=clock.floor() as usize;
    let(mut xx,mut xy,mut yy,mut window_sum)=(0.,0.,0.,0.);
    for (sample, v) in signal.iter().enumerate().take(center+support+1).skip(center-support) {
        b.charge(22,c)?;
        let phase=sample as f64-clock;
        let x=if phase.abs()>=support as f64 {0.}else{
            let u=PI*phase;
            let sinc=if phase.abs()<1e-14{1.}else{libm::sin(u)/u};
            sinc*(0.5+0.5*libm::cos(u/support as f64))
        };
        let y=finite(v)?;
        window_sum+=x;
        xx+=x*x;
        xy+=x*y;
        yy+=y*y;
    }
    if !xx.is_finite()||!xy.is_finite()||!yy.is_finite()||!window_sum.is_finite()
        ||xx<=0.||window_sum.abs()<1e-14{return Err("E_NUMERIC: valid isolated reflection regression".into());}
    // Projection is against the same normalized acoustic sample basis, but
    // computed from actual measured capture samples without running a renderer.
    let pressure=window_sum*xy/xx;
    let explained=xy*xy/xx;
    let relative_error=if yy>0.{((yy-explained).max(0.)/yy).sqrt()}else{0.};
    if !pressure.is_finite()||!relative_error.is_finite(){return Err("E_NUMERIC: isolated reflection estimate".into());}
    Ok(Some(Projection{pressure,relative_error}))
}
fn isolated(center:usize,paths:&[Path],support:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for (i,other) in paths.iter().enumerate(){
        b.charge(5,c)?;
        if i!=center&&(other.2-paths[center].2).abs()<=2.*support as f64 {return Ok(false);}
    }
    Ok(true)
}
fn median(values:&mut[f64], b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if values.is_empty(){return Err("E_INSUFFICIENT_EVIDENCE: unobserved facet coefficient".into());}
    b.charge(bytes(values.len(),2+usize::try_from(values.len().ilog2())?)?,c)?;
    values.sort_unstable_by(f64::total_cmp);
    let mid=values.len()/2;
    Ok(if values.len()%2==1{values[mid]}else{(values[mid-1]+values[mid])*0.5})
}
struct State { per_work:Vec<f64>, pooling:Vec<f64> }
pub(crate) fn fit(config:&Value, observations:&[Value], rate:usize, channels:usize, policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|fit_scoped(config,observations,rate,channels,policy,b,c))
}
fn fit_scoped(config:&Value, obs:&[Value], rate:usize, channels:usize, policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let bounds=&policy["specularCalibration"];
    let room=&config["room"];
    let max_faces=count(&bounds["maximumFacets"])?;
    let max_order=count(&bounds["maximumReflectionOrder"])?;
    let max_paths=count(&bounds["maximumPaths"])?;
    let support=count(&config["captureSupport"])?;
    let latency=count(&config["captureLatencySamples"])?;
    let error=finite(&bounds["maximumResidualFraction"])?;
    let tolerance=finite(&bounds["maximumHeldOutAbsolutePressureError"])?;
    let direct_min=finite(&bounds["minimumDirectPressure"])?;
    let required_fit=count(&policy["minimumFitWorks"])?;
    let required_selection=count(&policy["minimumSelectionWorks"])?;
    if room["schema"]!="asterion.acoustic-room-facets/1"||rows(&room["receivers"])?.len()!=channels
        ||support==0||support>count(&bounds["maximumCaptureSupport"])?
        ||latency>count(&policy["maximumSamples"])?||!(0. ..=1.).contains(&error)||!(0. ..=1.).contains(&tolerance)||direct_min<=0.
        ||required_fit==0||required_selection==0{return Err("E_SCOPE: admitted measured specular fitting policy".into());}
    let sizes=rows(&room["facets"])?.len();
    if sizes==0||sizes>max_faces{return Err("E_SCOPE: admitted measured specular facet set".into());}
    let paths=crate::owned_signal::room_mesh::calibration_paths(room,rate,max_faces,max_order,max_paths,b,c)?;
    if !config["spectralCalibrationDegree"].is_null(){
        return broadband::fit(config,obs,&paths,policy,b,c);
    }
    let work_matrix=sizes.checked_mul(obs.len()).ok_or("E_LIMIT: room coefficient observations")?;
    let scratch=[bytes(sizes,128)?,bytes(work_matrix,16)?,bytes(sizes.checked_mul(channels).ok_or("E_LIMIT: receiver fit frontier")?,16)?,
        bytes(obs.len(),16)?,bytes(channels,256)?].into_iter().try_fold(0u64,|sum,n|sum.checked_add(n).ok_or("E_LIMIT: acoustic inverse scratch"))?;
    b.reserve(scratch)?;
    let mut state=(0..sizes).map(|_|State{per_work:vec![f64::NAN;obs.len()],pooling:Vec::with_capacity(channels)}).collect::<Vec<_>>();
    // Determine the same geometric windows for every independent capture
    // of this pinned room/source/receiver arrangement.
    let mut channels_to_measure=Vec::with_capacity(channels);
    for events in &paths {
        b.reserve(bytes(events.len(),16)?)?;
        let mut valid=Vec::new();
        for (i,e) in events.iter().enumerate(){
            if e.0<=1&&isolated(i,events,support,b,c)?{valid.push(i);}
        }
        channels_to_measure.push(valid);
    }
    for (obs_index,row) in obs.iter().enumerate() {
        let signal=rows(&row["signal"]["values"])?;
        let n=count(&row["signal"]["shape"][2])?;
        // fit_room_decay has already checked these capture shapes and
        // independent work/source identity using the same actual originals.
        if channels.checked_mul(n)!=Some(signal.len()){return Err("E_SHAPE: impulse response receiver samples".into());}
        for s in &mut state{s.pooling.clear();}
        for (channel,input) in signal.chunks_exact(n).enumerate(){
            let events=&paths[channel];
            let windows=&channels_to_measure[channel];
            let Some(direct)=windows.iter().find(|&&i|events[i].0==0).copied() else{continue;};
            let Some(dry)=measure(input,events[direct].2+latency as f64,support,b,c)?else{continue;};
            if dry.relative_error>error||dry.pressure.abs()<direct_min{continue;}
            let gain=dry.pressure/events[direct].3;
            for &i in windows {
                let (order,face,clock,known_gain)=events[i];
                if order!=1{continue;}
                let Some(reflected)=measure(input,clock+latency as f64,support,b,c)?else{continue;};
                if reflected.relative_error>error||reflected.pressure.abs()<direct_min{continue;}
                let pressure=reflected.pressure/(gain*known_gain);
                if pressure.is_finite()&&pressure.abs()<=1.{state[face].pooling.push(pressure);}
            }
        }
        for state in &mut state{
            if !state.pooling.is_empty(){state.per_work[obs_index]=median(&mut state.pooling,b,c)?;}
        }
    }
    let mut results=Vec::with_capacity(sizes);
    let mut projected=Vec::with_capacity(obs.len());
    let mut validated=0usize;
    for (facet,state) in state.iter().enumerate(){
        if !room["facets"][facet]["spectralSpecularPressure"].is_null(){
            results.push(json!({"facet":facet,"state":"unresolved","reason":"scalar-measurement-does-not-identify-spectral-response"}));
            continue;
        }
        b.charge(bytes(obs.len(),9)?,c)?;
        projected.clear();
        for (value,row) in state.per_work.iter().zip(obs) {
            if value.is_finite()&&row["partition"]=="fit"{projected.push(*value);}
        }
        let fit_count=projected.len();
        if fit_count<required_fit{
            results.push(json!({"facet":facet,"state":"unresolved","reason":"insufficient-isolated-fit-captures","fitWorks":fit_count}));
            continue;
        }
        let fitted=median(&mut projected,b,c)?;
        let(mut heldout,mut max_error)=(0usize,0f64);
        for (value,row) in state.per_work.iter().zip(obs){
            if value.is_finite()&&row["partition"]=="selection"{
                heldout+=1;
                max_error=max_error.max((value-fitted).abs());
            }
        }
        let good=heldout>=required_selection&&max_error<=tolerance;
        if good{validated+=1;}
        results.push(json!({"facet":facet,"state":if good{"fitted"}else{"selection-unresolved"},"effectiveSpecularPressureReflection":fitted,
            "fitWorks":fit_count,"selectionWorks":heldout,"maximumObservedSelectionError":max_error,
            "separateScatteringAbsorptionIdentified":false}));
    }
    Ok(json!({"method":"isolated-measured-first-reflections-with-geometric-direct-pressure-normalization","facets":results,
        "validatedFacetCount":validated,"unresolvedFacetCount":sizes-validated,"higherOrderCollisionSearchLimit":room["reflectionOrder"],
        "note":"Only the observable signed specular product is identified. The original diffuse/absorption attribution is not replaced.",
        "independentAcousticAcceptance":"required"}))
}

#[cfg(test)]
mod future_acceptance{
    use super::*;
    #[test]
    fn known_signed_reflection_and_direct_clock_are_observable()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1_000_000,1_000_000);
        let mut capture=vec![json!(0.);100];
        capture[28]=json!(-0.15);
        let inferred=measure(&capture,28.,4,&mut b,&cancel)?.unwrap();
        assert!((inferred.pressure+0.15).abs()<1e-12);
        assert!(inferred.relative_error<1e-6);
        let paths=[(0,usize::MAX,28.,1.),(1,0,31.,1.),(1,1,71.,1.)];
        assert!(!isolated(1,&paths,4,&mut b,&cancel)?);
        assert!(isolated(2,&paths,4,&mut b,&cancel)?);
        Ok(())
    }
    #[test]
    fn measured_oblique_free_space_reference_fits_only_independently_confirmed_pressure()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1_000_000,1_000_000);
        let policy=json!({"maximumSamples":64,"minimumFitWorks":1,"minimumSelectionWorks":1,"specularCalibration":{
            "maximumFacets":10,"maximumReflectionOrder":2,"maximumPaths":64,"maximumCaptureSupport":4,
            "maximumResidualFraction":0.001,"maximumHeldOutAbsolutePressureError":0.05,"minimumDirectPressure":1e-6}});
        let cfg=json!({"captureSupport":4,"captureLatencySamples":0,
            "room":{"schema":"asterion.acoustic-room-facets/1","soundSpeed":1000.,"airAbsorption":0.,
                "source":[10.,0.,0.],"receivers":[[30.,0.,0.]],"reflectionOrder":2,"geometricToleranceM":1e-8,
                "facets":[{"vertices":[[0.,-50.,-50.],[0.,50.,-50.],[0.,0.,50.]],"pressureReflection":0.2,"scatteringEnergy":0.3}]}});
        let sample=|pressure:f64,role:&str|{
            let mut values=[0.;64];
            values[20]=1./(4.*PI*20.);
            values[40]=pressure/(4.*PI*40.);
            json!({"signal":{"shape":[1,1,64],"values":values.as_slice()},"partition":role})
        };
        let measured=fit(&cfg,&[sample(-0.31,"fit"),sample(-0.32,"selection")],1000,1,&policy,&mut b,&c)?;
        assert_eq!(measured["facets"][0]["state"],"fitted");
        assert!((finite(&measured["facets"][0]["effectiveSpecularPressureReflection"])?+0.31).abs()<1e-12);
        assert_eq!(measured["facets"][0]["separateScatteringAbsorptionIdentified"],false);
        let mismatch=fit(&cfg,&[sample(-0.31,"fit"),sample(0.52,"selection")],1000,1,&policy,&mut b,&c)?;
        assert_eq!(mismatch["facets"][0]["state"],"selection-unresolved");
        Ok(())
    }
    #[test]
    fn broadband_fit_predicts_independent_excitation_without_reusing_its_original_samples()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1_000_000_000,1_000_000_000);
        let policy=json!({"maximumSamples":96,"minimumFitWorks":1,"minimumSelectionWorks":1,"specularCalibration":{
            "maximumFacets":10,"maximumReflectionOrder":2,"maximumPaths":64,"maximumCaptureSupport":4,
            "maximumResidualFraction":0.001,"maximumHeldOutAbsolutePressureError":0.05,"minimumDirectPressure":1e-6,
            "maximumSpectralDegree":4,"maximumSpectralDelaySamples":8,"minimumSpectralRelativePivot":1e-9,
            "maximumHeldOutWaveformResidual":0.001}});
        let cfg=json!({"captureSupport":4,"captureLatencySamples":0,"spectralCalibrationDegree":1,
            "room":{"schema":"asterion.acoustic-room-facets/1","soundSpeed":1000.,"airAbsorption":0.,
                "source":[20.,0.,0.],"receivers":[[40.,0.,0.]],"reflectionOrder":2,"geometricToleranceM":1e-8,
                "facets":[{"vertices":[[0.,-50.,-50.],[0.,50.,-50.],[0.,0.,50.]],"pressureReflection":0.2,"scatteringEnergy":0.3}]}});
        let capture=|wave:[f64;3], transfer:[f64;3], role:&str|{
            let mut values=[0.;96];
            // Analytic direct/reflected lengths 20 and 60. These samples
            // use hand-computed FIR taps, not the production basis helper.
            for (i,s) in wave.into_iter().enumerate(){
                values[19+i]=s/(4.*PI*20.);
                for (j,h) in transfer.into_iter().enumerate(){values[58+i+j]+=h*s/(4.*PI*60.);}
            }
            json!({"signal":{"shape":[1,1,96],"values":values.as_slice()},"partition":role})
        };
        let first=capture([0.6,1.,-0.2],[0.25,0.3,0.25],"fit");
        let heldout=capture([0.2,-0.5,0.3],[0.25,0.3,0.25],"selection");
        let approved=fit(&cfg,&[first.clone(),heldout],1000,1,&policy,&mut b,&c)?;
        assert_eq!(approved["facets"][0]["state"],"fitted");
        let coefficients=&approved["facets"][0]["spectralSpecularPressure"];
        assert!((finite(&coefficients[0])?-0.8).abs()<1e-9);
        assert!((finite(&coefficients[1])?+0.2).abs()<1e-9);
        let changed=capture([0.2,-0.5,0.3],[0.,0.3,0.],"selection");
        let rejected=fit(&cfg,&[first,changed],1000,1,&policy,&mut b,&c)?;
        assert_eq!(rejected["facets"][0]["state"],"unresolved");
        assert!(rejected["facets"][0]["spectralSpecularPressure"].is_null());
        Ok(())
    }
}
