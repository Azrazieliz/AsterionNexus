//! Bounded identification of measured room decay from provenance-partitioned
//! impulse-response captures. The same complementary one-pole bands are used
//! in production; estimation and selection here do not execute the renderer.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::f64::consts::TAU;
use std::sync::atomic::AtomicBool;
#[path="native_specular_fit.rs"]mod specular;

fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact room decay extent")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite room decay value".into())}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|x|!x.is_empty()).ok_or_else(||"E_TYPE: actual room decay source identity".into())}
fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: measured room response rows".into())}
fn bytes(n:usize,w:usize)->Result<u64>{Ok(u64::try_from(n.checked_mul(w).ok_or("E_LIMIT: room decay fit storage")?)?)}

#[derive(Clone, Copy)]
struct Estimate { decay60: f64, energy: f64, r2: f64, points: usize }
#[derive(Default)]
struct Line { n: usize, mean_x: f64, mean_y: f64, xx: f64, xy: f64, yy: f64 }
impl Line {
    fn push(&mut self, x:f64, y:f64) {
        self.n+=1;
        let dx=x-self.mean_x;
        let dy=y-self.mean_y;
        self.mean_x+=dx/self.n as f64;
        self.mean_y+=dy/self.n as f64;
        self.xx+=dx*(x-self.mean_x);
        self.xy+=dx*(y-self.mean_y);
        self.yy+=dy*(y-self.mean_y);
    }
    fn estimate(&self, energy: f64, minimum: usize, r2_min: f64) -> Result<Estimate> {
        if self.n<minimum || self.xx<=0. || self.yy<=0. { return Err("E_INSUFFICIENT_EVIDENCE: room decay regression window".into()); }
        let slope=self.xy/self.xx;
        let r2=self.xy.powi(2)/(self.xx*self.yy);
        let decay60=-60./slope;
        if !decay60.is_finite() || decay60<=0. || !r2.is_finite() || r2<r2_min {
            return Err("E_INSUFFICIENT_EVIDENCE: measurable negative room decay slope and fit quality".into());
        }
        Ok(Estimate{decay60,energy,r2,points:self.n})
    }
}
struct Settings {
    rate: usize, start: usize, stop: usize, noise_start: usize, drop: [f64;2], minimum_points: usize, r2: f64,
}
fn fit_band(samples:&[Value], band:usize, poles:&[f64], s:&Settings, scratch:&mut[f64], b:&mut Budget,c:&AtomicBool)->Result<Estimate> {
    let(mut left,mut right,mut noise)=(0.,0.,0.);
    for (i,sample) in samples.iter().enumerate() {
        b.charge(13,c)?;
        let dry=finite(sample)?;
        let lo=if band==0 {0.} else {
            let pole=poles[band-1]; left=pole*left+(1.-pole)*dry; left
        };
        let hi=if band==poles.len() {dry} else {
            let pole=poles[band]; right=pole*right+(1.-pole)*dry; right
        };
        let square=(hi-lo)*(hi-lo);
        if !square.is_finite(){return Err("E_NUMERIC: room capture band energy".into());}
        if i>=s.start&&i<s.stop {scratch[i-s.start]=square;}
        if i>=s.noise_start {noise+=square;}
    }
    noise/=(samples.len()-s.noise_start) as f64;
    let(mut integral,mut correction)=(0.,0.);
    for square in scratch.iter_mut().rev() {
        b.charge(6,c)?;
        let adjusted=*square-noise-correction;
        let next=integral+adjusted;
        correction=(next-integral)-adjusted;
        integral=next;
        *square=integral;
    }
    let energy=scratch[0];
    if !energy.is_finite()||energy<=0. {return Err("E_INSUFFICIENT_EVIDENCE: room capture above independent noise gate".into());}
    let mut line=Line::default();
    let mut reached_low=false; let mut reached_high=false;
    for (i,&e) in scratch.iter().enumerate() {
        b.charge(16,c)?;
        if e<=0. { reached_high=true; break; }
        let drop=-10.*libm::log10(e/energy);
        if !drop.is_finite(){return Err("E_NUMERIC: room decay envelope".into());}
        if drop<=s.drop[0] { reached_low=true; }
        if drop>=s.drop[1] { reached_high=true;break; }
        if drop>=s.drop[0] { line.push(i as f64/s.rate as f64,-drop); }
    }
    if !reached_low||!reached_high {return Err("E_INSUFFICIENT_EVIDENCE: capture spans declared room decay range".into());}
    line.estimate(energy,s.minimum_points,s.r2)
}
struct Capture<'a>{id:&'a str,work:&'a str,role:&'a str,estimate:Vec<Estimate>}
pub(crate) fn fit(model:&Value, observations:&Value, policy:&Value, b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|fit_scoped(model,observations,policy,b,c))
}
fn fit_scoped(model:&Value, observations:&Value, policy:&Value, b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows_observations=rows(observations)?;
    let rate=count(&model["sampleRate"])?;
    let start=count(&model["startSample"])?;
    let stop=count(&model["endSample"])?;
    let noise_start=count(&model["noiseStartSample"])?;
    let drop=rows(&model["dropDb"])?;
    let split=rows(&model["splitHz"])?;
    let minimum_points=count(&policy["minimumRegressionPoints"])?;
    let r2=finite(&policy["minimumR2"])?;
    let select_time=finite(&policy["maximumSelectionDecayRatio"])?;
    let select_energy=finite(&policy["maximumSelectionEnergyRatio"])?;
    let min_fit=count(&policy["minimumFitWorks"])?;
    let min_selection=count(&policy["minimumSelectionWorks"])?;
    let max_captures=count(&policy["maximumCaptures"])?;
    let max_samples=count(&policy["maximumSamples"])?;
    let max_channels=count(&policy["maximumChannels"])?;
    if model["schema"]!="asterion.room-decay-fit/1"||rate==0||drop.len()!=2||minimum_points<3||start>=stop||stop>noise_start
        ||noise_start>=max_samples||!(0. ..=1.).contains(&r2)||r2==0.||select_time<1.||select_energy<1.
        ||min_fit==0||min_selection==0||rows_observations.len()>max_captures||rows_observations.is_empty()
        ||split.len().checked_add(1).ok_or("E_LIMIT: room decay bands")?>count(&policy["maximumBands"])?{
        return Err("E_SCOPE: admitted room-decay source, analysis and held-out selection limits".into());
    }
    let drop=[finite(&drop[0])?,finite(&drop[1])?];
    if drop[0]<=0.||drop[1]<=drop[0]||drop[1]>=60. {
        return Err("E_RANGE: identifiable room decay trough measurement range".into());
    }
    let room=text(&model["roomRevision"])?;
    let settings=Settings{rate,start,stop,noise_start,drop,minimum_points,r2};
    let identity_bytes=crate::native_program::value_bytes(observations,b.max_bytes,0)?;
    // JSON was admitted at the surrounding boundary; only allocate here
    // for the copied source pins, sort/reference workspace, and live results.
    b.charge(identity_bytes/16+1,c)?;
    let base=[bytes(split.len(),8)?,bytes(stop-start,8)?,bytes(rows_observations.len(),512)?].into_iter()
        .try_fold(0u64,|sum,n|sum.checked_add(n).ok_or("E_LIMIT: room decay fit scratch"))?;
    b.reserve(base)?;
    let mut poles=Vec::with_capacity(split.len());
    let mut previously=0.;
    for f in split {
        b.charge(12,c)?;
        let hz=finite(f)?;
        if hz<=previously||hz>=rate as f64/2. {return Err("E_RANGE: increasing measured room decay band edges".into());}
        let pole=libm::exp(-TAU*hz/rate as f64);
        if !(0. ..1.).contains(&pole)||pole==0. {return Err("E_NUMERIC: room decay crossover precision".into());}
        poles.push(pole);
        previously=hz;
    }
    let mut scratch=vec![0.;stop-start];
    let mut captures=Vec::with_capacity(rows_observations.len());
    let(mut fit_works,mut selection_works,mut ids,mut work_ids,mut pins)=(BTreeSet::new(),BTreeSet::new(),BTreeSet::new(),BTreeSet::new(),BTreeSet::new());
    let mut channels=0;
    for row in rows_observations {
        b.charge(20,c)?;
        let id=text(&row["id"])?;
        let work=text(&row["sourceWork"])?;
        let role=text(&row["partition"])?;
        let source=text(&row["sourceRevision"])?;
        if !ids.insert(id)||!work_ids.insert(work)||!pins.insert(source)||row["roomRevision"]!=room
            ||!matches!(role,"fit"|"selection")||count(&row["sampleRate"])?!=rate {
            return Err("E_SCOPE: unique measured room capture, role, source and sample clock".into());
        }
        let n=id.len().checked_add(work.len()).and_then(|n|n.checked_add(source.len())).ok_or("E_LIMIT: room capture identity metadata")?;
        b.reserve(bytes(n,2)?)?;
        if role=="fit" {fit_works.insert((work,source));}
        else {selection_works.insert((work,source));}
        let v=&row["signal"];
        let shape=rows(&v["shape"])?;
        if shape.len()!=3||shape[0]!=1 {return Err("E_SHAPE: measured room response NCT layout".into());}
        let ch=count(&shape[1])?;
        let n=count(&shape[2])?;
        let signal=rows(&v["values"])?;
        if ch==0||ch>max_channels||n<=noise_start||n>max_samples||ch.checked_mul(n)!=Some(signal.len())||(channels!=0&&ch!=channels){
            return Err("E_SHAPE: complete time-domain impulse and linked receiver map".into());
        }
        channels=ch;
        let size=channels.checked_mul(poles.len()+1).ok_or("E_LIMIT: room decay analysis extent")?;
        b.reserve(bytes(size,128)?)?;
        let mut estimate=Vec::with_capacity(size);
        for channel in signal.chunks_exact(n) {
            for band in 0..=poles.len() {
                estimate.push(fit_band(channel,band,&poles,&settings,&mut scratch,b,c)?);
            }
        }
        captures.push(Capture{id,work,role,estimate});
    }
    // Both work lineage and exact origin pins are globally unique above.
    // Re-versioning a fit work cannot turn it into selection or bias medians.
    if fit_works.len()<min_fit||selection_works.len()<min_selection {
        return Err("E_INSUFFICIENT_EVIDENCE: room decay needs independent fit and selection works".into());
    }
    let bands=poles.len()+1;
    b.reserve(bytes(channels.checked_mul(bands).ok_or("E_LIMIT: room fit output")?,256)?
        .checked_add(bytes(captures.len(),768)?).ok_or("E_LIMIT: room fit result")?)?;
    let mut times=vec![0.;bands];
    let mut energy=vec![vec![0.;bands];channels];
    let mut work_values=Vec::with_capacity(captures.len().checked_mul(channels).ok_or("E_LIMIT: room fit median size")?);
    let median=|v:&mut[f64], b:&mut Budget,c:&AtomicBool|->Result<f64>{
        b.charge(bytes(v.len(),2+usize::try_from(v.len().ilog2())?)?,c)?;
        v.sort_unstable_by(f64::total_cmp);
        let middle=v.len()/2;
        Ok(if v.len()%2==1 {v[middle]} else {v[middle-1]/2.+v[middle]/2.})
    };
    b.reserve(bytes(captures.len().checked_mul(channels).ok_or("E_LIMIT: room fit median bytes")?,8)?)?;
    for band in 0..bands {
        work_values.clear();
        for row in captures.iter().filter(|x|x.role=="fit") {
            for receiver in 0..channels {work_values.push(row.estimate[receiver*bands+band].decay60);}
        }
        times[band]=median(&mut work_values,b,c)?;
        for receiver in 0..channels {
            work_values.clear();
            for row in captures.iter().filter(|x|x.role=="fit") {work_values.push(row.estimate[receiver*bands+band].energy);}
            energy[receiver][band]=median(&mut work_values,b,c)?;
        }
    }
    let mut comparisons=Vec::with_capacity(captures.len());
    let ratio=|a:f64,b:f64|(a/b).max(b/a);
    let mut accepted=true;
    for row in captures {
        let(mut decay_ratio,mut energy_ratio,mut worst_r2,mut points)=(1f64,1f64,1f64,usize::MAX);
        for (i,estimate) in row.estimate.iter().enumerate(){
            b.charge(14,c)?;
            decay_ratio=decay_ratio.max(ratio(estimate.decay60,times[i%bands]));
            energy_ratio=energy_ratio.max(ratio(estimate.energy,energy[i/bands][i%bands]));
            worst_r2=worst_r2.min(estimate.r2);
            points=points.min(estimate.points);
        }
        if !decay_ratio.is_finite()||!energy_ratio.is_finite(){return Err("E_NUMERIC: room decay comparison ratio".into());}
        let selected=row.role=="selection";
        let agrees=decay_ratio<=select_time&&energy_ratio<=select_energy;
        accepted &= !selected||agrees;
        comparisons.push(json!({"id":row.id,"sourceWork":row.work,"partition":row.role,"maximumDecayRatio":decay_ratio,
            "maximumBandEnergyRatio":energy_ratio,"minimumRegressionR2":worst_r2,"minimumRegressionPoints":points,
            "withinSelectionTolerances":agrees}));
    }
    let reflection=if model["specularCalibration"].is_null(){Value::Null}else{
        specular::fit(&model["specularCalibration"],rows_observations,rate,channels,policy,b,c)?
    };
    Ok(json!({"schema":"asterion.room-decay-fit-result/1","state":if accepted{"fitted"}else{"selection-unresolved"},
        "roomRevision":room,"sampleRate":rate,"analysisStartSample":start,"analysisEndSample":stop,"splitHz":split,
        "decaySeconds":times,"receiverBandEnergy":energy,"comparisons":comparisons,"specularCalibration":reflection,
        "method":"noise-gated-schroeder-integration-and-independent-lineage-selection",
        "independentAcousticAcceptance":"required"}))
}

#[cfg(test)]
mod future_acceptance{
    use super::*;
    #[test]
    fn known_exponential_decay_is_identified_without_running_room_renderer()->Result<()>{
        let x=(0..6500).map(|i|json!(if i<6000 {10f64.powf(-3.*i as f64/1000.)} else {0.})).collect::<Vec<_>>();
        let mut source=json!({"id":"first","sourceWork":"fit","sourceRevision":"a","partition":"fit","roomRevision":"room",
            "sampleRate":1000,"signal":{"shape":[1,1,6500],"values":x}});
        let mut other=source.clone();
        other["id"]=json!("second"); other["sourceWork"]=json!("selection"); other["sourceRevision"]=json!("b"); other["partition"]=json!("selection");
        let p=json!({"minimumRegressionPoints":25,"minimumR2":0.999,"minimumFitWorks":1,"minimumSelectionWorks":1,"maximumCaptures":4,
            "maximumSamples":7000,"maximumChannels":4,"maximumBands":4,"maximumSelectionDecayRatio":1.02,"maximumSelectionEnergyRatio":1.02});
        let m=json!({"schema":"asterion.room-decay-fit/1","roomRevision":"room","sampleRate":1000,"startSample":0,"endSample":6000,
            "noiseStartSample":6200,"dropDb":[5.,35.],"splitHz":[]});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1_000_000_000,1_000_000_000);
        let fitted=fit(&m,&json!([source,other]),&p,&mut b,&cancel)?;
        assert_eq!(fitted["state"],"fitted");
        assert!((finite(&fitted["decaySeconds"][0])?-1.).abs()<1e-10);
        assert_eq!(b.live_bytes,0);
        source["partition"]=json!("selection");
        let mut duplicate=source.clone();
        duplicate["id"]=json!("different-id");
        duplicate["partition"]=json!("fit");
        assert!(fit(&m,&json!([source,duplicate]),&p,&mut b,&cancel).is_err());
        assert_eq!(b.live_bytes,0);
        Ok(())
    }
}
