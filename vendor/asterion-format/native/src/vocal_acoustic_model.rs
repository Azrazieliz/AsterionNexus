//! Source-fitted phonetic acoustic observer. Learn only from actual decoded
//! samples with independently supplied phone intervals. No transcription,
//! phonology, identity, lyrics, or target text enters inference. The retained
//! model is a bank of derived cepstra, not audio or a waveform generator.
use crate::{neutral_view::AcousticSpectrum,owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

#[path="vocal_acoustic_metric.rs"]mod metric;
#[path="vocal_acoustic_coverage.rs"]mod coverage;
pub(super) const POLICY:&str="asterion.voice-acoustic-phone-observer/1";
const D:usize=36;
const FILTERS:usize=30;
// Class-conditioned neighbourhood, selected against an independent
// development partition; no class inventory or language is hardcoded.
const NEIGHBORS:usize=3;
type Feature=[f64;D];
#[derive(Clone)]struct Example{source:String,family:String,annotation:String,phone:u64,features:Feature}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_NUMERIC: valid observed acoustic feature".into())}
fn uint(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact observed acoustic interval")?)?)}
fn sha(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))).ok_or_else(||"E_EVIDENCE: exact observed source root".into())}
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual acoustic observation rows".into())}
fn extent(rate:usize,samples:usize)->Option<usize>{let n=samples.min(rate.saturating_mul(32)/1000);(n>=64).then(||1usize<<(usize::BITS-1-n.leading_zeros()))}
/// Three true windows centered at relative phonetic positions, never borrows
/// neighboring phones or pads source samples. Broad auditory filter spacing
/// and log-energy cepstra stabilize relative resonance and gain across
/// unfamiliar temporal positions; phases and source audio are discarded.
pub(super) fn project(samples:&[f64],rate:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Feature>>{
    if rate==0||samples.iter().any(|x|!x.is_finite()||x.abs()>1.){return Err("E_EVIDENCE: actual finite normalized acoustic samples".into())}
    let Some(n)=extent(rate,samples.len())else{return Ok(None)};
    if rate<1000{return Ok(None)}
    let memory=AcousticSpectrum::workspace_bytes(n)?.checked_add((n as u64).checked_mul(24).ok_or("E_LIMIT: acoustic phone scratch")?).and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: acoustic phone scratch")?;
    b.with_live_scope(|b|{
        b.reserve(memory)?;
        let metered=std::cell::Cell::new(0u64);let remaining=b.max_work.saturating_sub(b.work);
        let charge=|x:u64|{if c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED".into())}let next=metered.get().checked_add(x).filter(|n|*n<=remaining).ok_or("E_BUDGET: acoustic features")?;metered.set(next);Ok(())};
        let result=(||{
            let mut fft=AcousticSpectrum::new(n,&charge)?;
            let mel=|hz:f64|2595.*libm::log10(1.+hz/700.);
            let lo=mel(60.);let hi=mel((rate as f64/2.).min(12000.));
            let edges:[f64;FILTERS+2]=std::array::from_fn(|i|700.*(libm::pow(10.,(lo+(hi-lo)*i as f64/(FILTERS+1)as f64)/2595.)-1.));
            let mut out=[0.;D];let mut centered=vec![0.;n];
            for part in 0..3{
                let center=(samples.len()as u128*(2*part+1)as u128/6)as usize;
                let at=center.saturating_sub(n/2).min(samples.len()-n);
                let window=&samples[at..at+n];let mean=window.iter().sum::<f64>()/n as f64;
                for(i,v)in window.iter().enumerate(){centered[i]=v-mean;}charge(n as u64*4)?;
                let powers=fft.powers(&centered,u32::try_from(rate)?,&charge)?;
                let mut energies=[0.;FILTERS];
                // At most two triangular bands support each actual bin.
                for (i,p) in powers.into_iter().enumerate(){
                    let hz=i as f64*rate as f64/n as f64;
                    let j=edges.partition_point(|edge|*edge<=hz);
                    if j==0||j==edges.len(){continue}
                    let t=(hz-edges[j-1])/(edges[j]-edges[j-1]);
                    if j>=2{energies[j-2]+=p*(1.-t)}
                    if j<=FILTERS{energies[j-1]+=p*t}
                    charge(16)?;
                }
                let energy=energies.iter().sum::<f64>();
                if energy<=1e-20{return Ok(None)}
                let log=energies.map(|e|libm::log((e/energy).max(1e-8)));
                let scale=libm::sqrt(2./FILTERS as f64);
                for k in 1..=12{charge(FILTERS as u64*12)?;out[part*12+k-1]=scale*log.iter().enumerate().map(|(i,x)|x*libm::cos(std::f64::consts::PI*k as f64*(i as f64+0.5)/FILTERS as f64)).sum::<f64>();}
            }
            Ok(Some(out))
        })();
        b.charge(metered.get(),c)?;result
    })
}
pub(super) fn signal<'a>(input:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<(&'a Vec<Value>,usize,usize,usize,String)> {
    let rate=uint(&input["sampleRate"])?;let audio=&input["audio"];let count=uint(&audio["shape"][2])?;let channels=uint(&audio["shape"][1])?;
    if rate==0||count==0||channels==0||audio["shape"]!=json!([1,channels,count]){return Err("E_SHAPE: actual observed phonetic original".into())}
    let raw=rows(&audio["values"])?;if count.checked_mul(channels)!=Some(raw.len()){return Err("E_SHAPE: exact observed phonetic samples".into())}
    // Select a real source channel using only recorded energy, not its
    // agreement with a phonetic hypothesis. All channels bind the original
    // identity. Multiple simultaneously active voices remain unresolved.
    let mut digest=Sha256::new();digest.update((rate as u64).to_le_bytes());digest.update((channels as u64).to_le_bytes());
    let (mut strongest,mut power)=(0,0.);
    for (channel,values) in raw.chunks_exact(count).enumerate(){let mut energy=0.;for value in values{let x=finite(value)?;if x.abs()>1.{return Err("E_EVIDENCE: normalized original phone samples".into())}digest.update((if x==0.{0.}else{x}).to_le_bytes());energy+=x*x;b.charge(16,c)?;}if energy>power{strongest=channel;power=energy;}}
    Ok((raw,count,rate,strongest,format!("{:x}",digest.finalize())))
}
fn source(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<(String,String,String,Vec<(u64,Feature)>,usize)>{
    let root=sha(&input["sourceRoot"])?.to_owned();let family=sha(&input["familyRoot"])?.to_owned();
    let annotation=sha(&input["annotationRoot"])?.to_owned();
    if input["annotationKind"]!="independent-source-alignment"||annotation==root||
       input["annotationIntervalsDigest"]!=crate::operative::digest("voice-source-phonetic-intervals",&input["intervals"])?{
        return Err("E_EVIDENCE: exact independent original annotation, not a model-derived phone hypothesis".into())
    }
    let (raw,count,rate,strongest,pcm)=signal(input,b,c)?;
    let at=strongest*count;let raw=&raw[at..at+count];
    let mut data=Vec::new();let mut end=0;
    let intervals=rows(&input["intervals"])?;
    for span in intervals{
        if span.as_object().is_none_or(|v|v.len()!=3){return Err("E_EVIDENCE: exact source phone labels".into())}
        let a=uint(&span["startSample"])?;let z=uint(&span["endSample"])?;
        let phone=span["phone"].as_u64().filter(|x|*x>0).ok_or("E_EVIDENCE: independently observed phone ID")?;
        if a<end||a>=z||z>count{return Err("E_EVIDENCE: ordered exact original phone intervals".into())}end=z;
        let features=b.with_live_scope(|b|{
            b.reserve((z-a)as u64*8+128)?;
            let x=raw[a..z].iter().map(finite).collect::<Result<Vec<_>>>()?;
            project(&x,rate,b,c)
        })?;
        if let Some(features)=features{b.reserve(512)?;data.push((phone,features));}
    }
    Ok((format!("{root}:{pcm}"),family,annotation,data,intervals.len()))
}
fn parse_feature(v:&Value)->Result<Feature>{let a=rows(v)?;if a.len()!=D{return Err("E_SHAPE: fitted acoustic cepstral width".into())}let mut x=[0.;D];for(i,v)in a.iter().enumerate(){x[i]=finite(v)?;}Ok(x)}
fn model_examples(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Example>>{
    let mut out=Vec::new();for row in rows(v)?{b.charge(64,c)?;b.reserve(640)?;
        let source=row["source"].as_str().ok_or("E_EVIDENCE: exact cepstral source")?.to_owned();
        let family=sha(&row["family"])?.to_owned();
        out.push(Example{source,family,annotation:sha(&row["annotation"])?.to_owned(),phone:row["phone"].as_u64().filter(|x|*x>0).ok_or("E_TYPE: learned phone ID")?,features:parse_feature(&row["features"])?});
    }Ok(out)
}
fn statistics(train:&[Example])->(Feature,Feature){
    let mut mean=[0.;D];for row in train{for(i,v)in row.features.iter().enumerate(){mean[i]+=v/train.len()as f64}}
    let mut scale=[0.;D];for row in train{for(i,v)in row.features.iter().enumerate(){scale[i]+=(v-mean[i]).powi(2)/train.len()as f64}}
    (mean,scale.map(|v|libm::sqrt(v).max(1e-8)))
}
fn predict(x:&Feature,train:&[Example],scale:&Feature,b:&mut Budget,c:&AtomicBool)->Result<Option<(u64,f64)>>{
    b.with_live_scope(|b|{
        // A heavily repeated source is one family, not many independent
        // voting neighbors. Keep the closest observed region per family.
        let mut families=BTreeMap::<(u64,&str),f64>::new();
        for row in train{b.charge(D as u64*6+64,c)?;
            let d=libm::sqrt(row.features.iter().zip(x).zip(scale).map(|((a,z),s)|((a-z)/s).powi(2)).sum::<f64>()/D as f64);
            let key=(row.phone,row.family.as_str());
            if let Some(old)=families.get_mut(&key){*old=old.min(d)}else{b.reserve(96)?;families.insert(key,d);}
        }
        let mut scores=BTreeMap::<u64,Vec<f64>>::new();
        for ((phone,_),d) in families{b.charge(32,c)?;
            if !scores.contains_key(&phone){b.reserve(192)?;}
            let values=scores.entry(phone).or_default();let at=values.partition_point(|v|*v<=d);if at<NEIGHBORS{values.insert(at,d);if values.len()>NEIGHBORS{values.pop();}}
        }
        let mut ranking=scores.into_iter().map(|(id,v)|(id,v.iter().sum::<f64>()/v.len()as f64)).collect::<Vec<_>>();
        ranking.sort_by(|a,z|a.1.total_cmp(&z.1).then(a.0.cmp(&z.0)));
        Ok(if ranking.len()>=2{Some((ranking[0].0,(ranking[1].1-ranking[0].1)/(ranking[0].1+1e-8)))}else{None})
    })
}
fn prepare_metric(train:&[Example],scale:&Feature,selected:&metric::Metric,b:&mut Budget,c:&AtomicBool)->Result<Vec<Example>>{
    b.reserve(train.len()as u64*640)?;
    train.iter().map(|example|{let mut result=example.clone();result.features=selected.apply(&example.features,scale,&mut |w|b.charge(w,c))?;Ok(result)}).collect()
}
fn evaluate(test:&[Example],train:&[Example],scale:&Feature,metric:Option<&metric::Metric>,b:&mut Budget,c:&AtomicBool)->Result<Vec<(f64,bool)>>{
    let mut result=Vec::new();
    let unit=[1.;D];
    for row in test{
        let transformed;let (x,normalization)=if let Some(metric)=metric{transformed=metric.apply(&row.features,scale,&mut |w|b.charge(w,c))?;(&transformed,&unit)}else{(&row.features,scale)};
        if let Some((id,margin))=predict(x,train,normalization,b,c)?{result.push((margin,id==row.phone));}
    }
    // Unknown annotated phonemes are included: predicting any known class
    // is an error, never silently excluded from held-out precision/recall.
    Ok(result)
}
fn evaluate_agreement(test:&[Example],raw_train:&[Example],prepared:&[Example],scale:&Feature,selected:&metric::Metric,b:&mut Budget,c:&AtomicBool)->Result<Vec<coverage::Observation>>{
    b.reserve(test.len()as u64*40)?;
    let unit=[1.;D];let mut out=Vec::new();for row in test{
        let z=selected.apply(&row.features,scale,&mut |w|b.charge(w,c))?;
        let next=predict(&z,prepared,&unit,b,c)?;let prior=predict(&row.features,raw_train,scale,b,c)?;
        if let Some((phone,margin))=next{out.push(coverage::Observation{phone,margin,agrees:prior.is_some_and(|(p,_)|p==phone),correct:phone==row.phone});}
    }Ok(out)
}
fn coverage_scores(rows:&[coverage::Observation],rule:&coverage::Coverage,threshold:f64)->Vec<(f64,bool)>{
    rows.iter().map(|r|(if rule.accepts(r.phone,r.margin,r.agrees){r.margin.max(threshold)}else{r.margin},r.correct)).collect()
}
fn precision_lower(correct:usize,accepted:usize)->f64{
    if accepted==0{return 0.}
    // Wilson 95% one-sided lower bound. A handful of perfect examples
    // cannot establish persistent recognition competence by chance.
    let n=accepted as f64;let p=correct as f64/n;let z=1.6448536269514722f64;let zz=z*z;
    ((p+zz/(2.*n)-z*libm::sqrt((p*(1.-p)+zz/(4.*n))/n))/(1.+zz/n)).clamp(0.,1.)
}
fn metrics(rows:&[(f64,bool)],total:usize,threshold:f64)->Value{
    let mut accepted=0;let mut correct=0;for(m,ok)in rows{if *m>=threshold{accepted+=1;correct+=usize::from(*ok);}}
    json!({"annotatedRegions":total,"eligible":rows.len(),"unresolvedBeforeClassification":total.saturating_sub(rows.len()),"accepted":accepted,"correct":correct,
        "precision":if accepted>0{json!(correct as f64/accepted as f64)}else{Value::Null},"precisionLower95":precision_lower(correct,accepted),
        "recall":if total==0{Value::Null}else{json!(correct as f64/total as f64)},"eligibleRecall":if rows.is_empty(){Value::Null}else{json!(correct as f64/rows.len()as f64)}})
}
/// Equal-margin observations stay inseparable. A single operating point
/// must meet the requested measured precision on every calibration cohort.
fn calibration_threshold(groups:&[Vec<(f64,bool)>],precision:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if groups.is_empty(){return Ok(None)}
    let n=groups.iter().map(Vec::len).sum::<usize>();b.reserve(n as u64*40+groups.len()as u64*32)?;
    let mut events=groups.iter().enumerate().flat_map(|(group,rows)|rows.iter().map(move |(m,ok)|(*m,*ok,group))).collect::<Vec<_>>();
    events.sort_by(|a,z|z.0.total_cmp(&a.0));let mut count=vec![0usize;groups.len()];let mut correct=count.clone();let mut offset=0;let mut selected=None;
    while offset<events.len(){let margin=events[offset].0;while offset<events.len()&&events[offset].0==margin{let(_,ok,g)=events[offset];count[g]+=1;correct[g]+=usize::from(ok);offset+=1;b.charge(16,c)?;}
        b.charge(groups.len()as u64*32,c)?;
        if margin>0.&&count.iter().zip(&correct).all(|(&n,&c)|precision_lower(c,n)>=precision){selected=Some(margin);}}
    Ok(selected)
}
fn compared_calibration(groups:&[Vec<(f64,bool)>],threshold:Option<f64>)->Vec<usize>{
    let t=threshold.unwrap_or(f64::INFINITY);groups.iter().map(|rows|rows.iter().filter(|(m,ok)|*m>=t&&*ok).count()).collect()
}
/// Genuine three-way source-family separation: fit, tune on calibration,
/// then qualify once against unseen labeled original intervals. An
/// unqualified candidate can be saved but cannot authorize observations.
pub(super) fn fit(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let precision=finite(&input["minimumPrecision"])?;
    if !(0.5..=1.).contains(&precision){return Err("E_RANGE: desired independent acoustic precision".into())}
    let mut groups=BTreeMap::<String,String>::new();let mut hashes=BTreeSet::new();let mut train=Vec::new();let mut calibration=Vec::new();let mut validation=Vec::new();let mut roots=BTreeMap::<String,BTreeSet<String>>::new();let mut pcm_roots=BTreeMap::<String,BTreeSet<String>>::new();let mut annotation_roots=BTreeMap::<String,BTreeSet<String>>::new();
    let mut totals=BTreeMap::<String,usize>::new();let mut validation_cohorts=BTreeMap::<String,Vec<Example>>::new();let mut cohort_totals=BTreeMap::<String,usize>::new();let mut cohort_families=BTreeMap::<String,String>::new();let mut cohort_roots=BTreeMap::<String,BTreeSet<String>>::new();
    let mut calibration_cohorts=BTreeMap::<String,Vec<Example>>::new();let mut calibration_totals=BTreeMap::<String,usize>::new();let mut calibration_families=BTreeMap::<String,String>::new();let mut calibration_roots=BTreeMap::<String,BTreeSet<String>>::new();
    let source_rows=rows(&input["sources"])?;let calibration_mode=source_rows.iter().any(|r|r.get("calibrationCohort").is_some());let cohort_mode=source_rows.iter().any(|r|r.get("validationCohort").is_some());
    for row in source_rows{
        let partition=row["partition"].as_str().filter(|r|matches!(*r,"fit"|"calibration"|"validation")).ok_or("E_EVIDENCE: independent phone partitions")?;
        let (source,family,annotation,data,observed)=source(row,b,c)?;
        let total=totals.entry(partition.to_owned()).or_default();*total=total.checked_add(observed).ok_or("E_LIMIT: exact annotated acoustic regions")?;
        let cohort=if cohort_mode&&partition=="validation"{Some(sha(&row["validationCohort"])?.to_owned())}else{
            if row.get("validationCohort").is_some(){return Err("E_EVIDENCE: validation cohort cannot enter fit or calibration".into());}None};
        let calibration_cohort=if calibration_mode&&partition=="calibration"{Some(sha(&row["calibrationCohort"])?.to_owned())}else{
            if row.get("calibrationCohort").is_some(){return Err("E_EVIDENCE: acoustic calibration cohort cannot enter fit or validation".into());}None};
        let (root,pcm)=source.split_once(':').ok_or("E_INTEGRITY: exact decoded source")?;
        if !hashes.insert(root.to_owned())||!hashes.insert(pcm.to_owned())||!hashes.insert(annotation.clone())||groups.get(&family).is_some_and(|p|p!=partition){return Err("E_EVIDENCE: repeated acoustic original or crossed source family".into())}
        groups.insert(family.clone(),partition.to_owned());roots.entry(partition.to_owned()).or_default().insert(root.to_owned());pcm_roots.entry(partition.to_owned()).or_default().insert(pcm.to_owned());annotation_roots.entry(partition.to_owned()).or_default().insert(annotation.clone());
        let out=match partition{"fit"=>&mut train,"calibration"=>&mut calibration,_=>&mut validation};
        if let Some(cohort)=cohort.as_ref(){
            if cohort_families.get(&family).is_some_and(|old|old!=cohort){return Err("E_EVIDENCE: crossed independent voice evaluation cohort family".into());}
            cohort_families.insert(family.clone(),cohort.clone());cohort_roots.entry(cohort.clone()).or_default().insert(root.to_owned());
            let n=cohort_totals.entry(cohort.clone()).or_default();*n=n.checked_add(observed).ok_or("E_LIMIT: acoustic cohort observations")?;
        }
        if let Some(cohort)=calibration_cohort.as_ref(){
            if calibration_families.get(&family).is_some_and(|old|old!=cohort){return Err("E_EVIDENCE: crossed acoustic calibration cohort family".into());}
            calibration_families.insert(family.clone(),cohort.clone());calibration_roots.entry(cohort.clone()).or_default().insert(root.to_owned());
            let n=calibration_totals.entry(cohort.clone()).or_default();*n=n.checked_add(observed).ok_or("E_LIMIT: acoustic calibration observations")?;
        }
        for(phone,features)in data{let example=Example{source:source.clone(),family:family.clone(),annotation:annotation.clone(),phone,features};
            if let Some(cohort)=cohort.as_ref(){b.reserve(512)?;validation_cohorts.entry(cohort.clone()).or_default().push(example.clone());}
            if let Some(cohort)=calibration_cohort.as_ref(){b.reserve(512)?;calibration_cohorts.entry(cohort.clone()).or_default().push(example.clone());}
            out.push(example);}

    }
    if train.is_empty()||calibration.is_empty()||validation.is_empty()||["fit","calibration","validation"].iter().any(|p|!roots.contains_key(*p)){return Err("E_EVIDENCE: actual distinct fit, calibration and validation sources".into())}
    let (_,scale)=statistics(&train);
    // The existing diagonal law remains exact for legacy diagnostic fits.
    // If actual separate calibration populations exist, fit alternative
    // regularized covariance geometries using only original training labels.
    // Pick a candidate entirely by calibrated coverage, never held validation.
    let calibration_sets:Vec<&[Example]>=if calibration_mode{
        if calibration_roots.len()<2{return Err("E_EVIDENCE: independent acoustic calibration cohorts required".into());}
        calibration_roots.keys().map(|id|calibration_cohorts.get(id).map(|v|v.as_slice()).unwrap_or(&[])).collect()
    }else{vec![calibration.as_slice()]};
    let mut selected:Option<metric::Metric>=None;let mut trials=Vec::new();
    let calibration_start=b.work;
    let mut chosen=b.with_live_scope(|b|{
        let groups=calibration_sets.iter().map(|rows|evaluate(rows,&train,&scale,None,b,c)).collect::<Result<Vec<_>>>()?;
        let threshold=calibration_threshold(&groups,precision,b,c)?;Ok((threshold,compared_calibration(&groups,threshold),groups))
    })?;
    let baseline_work=b.work-calibration_start;let baseline_threshold=chosen.0;let baseline_counts=chosen.1.clone();trials.push(json!({"metric":"scaled-euclidean","threshold":chosen.0,"correctByCalibrationCohort":chosen.1}));
    if calibration_mode{
        let observations=train.iter().map(|r|(r.phone,r.features)).collect::<Vec<_>>();b.reserve(observations.len()as u64*320)?;
        // Keep enough actual grant headroom for the independent final and
        // same-roster baseline evaluations. Numerical alternatives are
        // optional; they never strand qualification of the retained law.
        let evaluation_work=(baseline_work as u128*validation.len()as u128).div_ceil(calibration.len().max(1)as u128).min(u64::MAX as u128)as u64;
        let projection_work=(train.len()as u64+validation.len()as u64+calibration.len()as u64).saturating_mul((D*D*8)as u64);
        let reserve_final=evaluation_work.saturating_mul(2).saturating_add(projection_work);
        let per_trial=baseline_work.saturating_add(projection_work.saturating_mul(2)).saturating_add(100_000);
        for regularization in [0.1,0.25,0.5,0.75]{
            if b.max_work.saturating_sub(b.work)<reserve_final.saturating_add(per_trial){break;}
            let trial=b.with_live_scope(|b|{
                b.reserve(64*1024)?;
                let m=metric::Metric::fit(&observations,&scale,regularization,&mut |w|b.charge(w,c))?;
                let prepared=prepare_metric(&train,&scale,&m,b,c)?;
                let groups=calibration_sets.iter().map(|rows|evaluate(rows,&prepared,&scale,Some(&m),b,c)).collect::<Result<Vec<_>>>()?;
                let threshold=calibration_threshold(&groups,precision,b,c)?;
                Ok((m,threshold,compared_calibration(&groups,threshold),groups))
            });
            // Actual resource grants govern experimental breadth. A bounded
            // interrupted numerical trial cannot erase the retained baseline.
            let (m,threshold,correct,groups)=match trial{Ok(v)=>v,Err(error)=>{
                if error.to_string().contains("E_BUDGET")||error.to_string().contains("E_RESOURCE"){break}else{return Err(error)}}};
            trials.push(json!({"metric":metric::POLICY,"shrinkage":regularization,"threshold":threshold,"correctByCalibrationCohort":correct}));
            if threshold.is_some()&&correct.iter().zip(&baseline_counts).all(|(a,z)|a>=z)&&correct.iter().sum::<usize>()>chosen.1.iter().sum::<usize>(){
                selected=Some(m);chosen=(threshold,correct,groups);
            }
        }
    }
    let threshold=chosen.0;let applied=threshold.unwrap_or(f64::INFINITY);let scores=chosen.2.iter().flat_map(|v|v.iter().copied()).collect::<Vec<_>>();
    let prepared;if let Some(m)=selected.as_ref(){prepared=prepare_metric(&train,&scale,m,b,c)?;}else{prepared=Vec::new();}
    let current_train=if selected.is_some(){prepared.as_slice()}else{train.as_slice()};
    let requested_coverage=input.get("agreementCoveragePolicy");
    if requested_coverage.is_some_and(|v|v!=coverage::POLICY){return Err("E_SCOPE: unknown acoustic coverage learning policy".into());}
    let coverage_candidate=if requested_coverage.is_some()&&calibration_mode&&cohort_mode&&threshold.is_some(){
        if let Some(m)=selected.as_ref(){
            // Two independent predictions per region. Do not spend the
            // actual held qualification grant on optional extra experiments.
            let required=baseline_work.saturating_mul(7).saturating_add((train.len()as u64+validation.len()as u64).saturating_mul((D*D*8)as u64));
            if b.max_work.saturating_sub(b.work)>=required{
                let agreement=calibration_sets.iter().map(|rows|evaluate_agreement(rows,&train,current_train,&scale,m,b,c)).collect::<Result<Vec<_>>>()?;
                coverage::Coverage::fit(&agreement,applied,precision,&mut |w|b.charge(w,c))?.map(|rule|(rule,agreement))
            }else{None}
        }else{None}
    }else{None};
    let mut validation_scores=BTreeMap::<String,Vec<(f64,bool)>>::new();let mut tested=if cohort_mode{
        if cohort_roots.len()<2{return Err("E_EVIDENCE: declared multi-cohort acoustic evaluation needs independent cohorts".into());}
        for id in cohort_roots.keys(){let measured=validation_cohorts.get(id).map(|v|v.as_slice()).unwrap_or(&[]);
            validation_scores.insert(id.clone(),evaluate(measured,current_train,&scale,selected.as_ref(),b,c)?);}
        validation_scores.values().flat_map(|v|v.iter().copied()).collect::<Vec<_>>()
    }else{evaluate(&validation,current_train,&scale,selected.as_ref(),b,c)?};
    let mut fit_metrics=metrics(&scores,totals["calibration"],applied);let mut held=metrics(&tested,totals["validation"],applied);
    let mut fitted_calibration_cohorts=BTreeMap::<String,Value>::new();if calibration_mode{
        for ((id,roster),rows) in calibration_roots.iter().zip(&chosen.2){fitted_calibration_cohorts.insert(id.clone(),json!({"roots":roster,"metrics":metrics(rows,calibration_totals[id],applied)}));}
    }
    // One large or easy validation cohort must not hide a regression in a
    // separately registered unseen recording population. Threshold selection
    // sees only calibration, never any of these evaluation cohorts.
    let mut cohort_metrics=BTreeMap::<String,Value>::new();let mut cohorts_qualified=true;
    if cohort_mode{for (id,roster) in &cohort_roots{
        let measured=metrics(&validation_scores[id],cohort_totals[id],applied);
        cohorts_qualified&=measured["precisionLower95"].as_f64().is_some_and(|p|p>=precision)&&measured["accepted"].as_u64().unwrap_or(0)>0;
        cohort_metrics.insert(id.clone(),json!({"roots":roster,"metrics":measured}));
    }}
    let mut admitted_coverage=None;let mut coverage_comparison=None;
    if let Some((rule,agreement))=coverage_candidate{
        let m=selected.as_ref().ok_or("E_MODEL: coverage needs calibrated metric")?;
        let mut candidate_calibration=BTreeMap::<String,Value>::new();let mut candidate_calibration_scores=Vec::new();
        for((id,roster),rows)in calibration_roots.iter().zip(&agreement){let scored=coverage_scores(rows,&rule,applied);let measured=metrics(&scored,calibration_totals[id],applied);
            candidate_calibration.insert(id.clone(),json!({"roots":roster,"metrics":measured}));candidate_calibration_scores.extend(scored);}
        let mut candidate_validation=BTreeMap::<String,Value>::new();let mut candidate_validation_scores=Vec::new();let mut accepted=true;
        for(id,roster)in &cohort_roots{
            let rows=validation_cohorts.get(id).map(|v|v.as_slice()).unwrap_or(&[]);
            let observed=evaluate_agreement(rows,&train,current_train,&scale,m,b,c)?;let scored=coverage_scores(&observed,&rule,applied);let measured=metrics(&scored,cohort_totals[id],applied);
            accepted&=measured["precisionLower95"].as_f64().is_some_and(|p|p>=precision)&&measured["correct"].as_u64().unwrap_or(0)>=cohort_metrics[id]["metrics"]["correct"].as_u64().unwrap_or(0);
            candidate_validation.insert(id.clone(),json!({"roots":roster,"metrics":measured}));candidate_validation_scores.extend(scored);
        }
        let before=cohort_metrics.values().map(|v|v["metrics"]["correct"].as_u64().unwrap_or(0)).sum::<u64>();
        let after=candidate_validation.values().map(|v|v["metrics"]["correct"].as_u64().unwrap_or(0)).sum::<u64>();accepted&=after>before;
        coverage_comparison=Some(json!({"policy":"matched-held-acoustic-coverage-comparison/1","candidate":rule.value(),
            "previousCalibration":fitted_calibration_cohorts,"previousValidation":cohort_metrics,"candidateCalibration":candidate_calibration,
            "candidateValidation":candidate_validation,"candidateAccepted":accepted,"preservesPreviouslyAcceptedRegions":true,"claimsUniversalImprovement":false,"replacesPreviouslySignedObserver":false}));
        if accepted{
            tested=candidate_validation_scores;held=metrics(&tested,totals["validation"],applied);fit_metrics=metrics(&candidate_calibration_scores,totals["calibration"],applied);
            cohorts_qualified=true;cohort_metrics=candidate_validation;fitted_calibration_cohorts=candidate_calibration;admitted_coverage=Some(rule);
        }
    }
    let compared=if selected.is_some()&&cohort_mode{
        // Evaluate the unchanged scaled-Euclidean geometry on exactly the
        // same fit examples and independent held originals. Neither held
        // score changes the already frozen metric or calibration threshold.
        let mut baseline=BTreeMap::<String,Value>::new();let mut no_coverage_regression=true;let mut baseline_qualified=true;
        let t=baseline_threshold.unwrap_or(f64::INFINITY);
        for (id,roster) in &cohort_roots{
            let measured=validation_cohorts.get(id).map(|v|v.as_slice()).unwrap_or(&[]);
            let observed=evaluate(measured,&train,&scale,None,b,c)?;let m=metrics(&observed,cohort_totals[id],t);
            no_coverage_regression&=cohort_metrics[id]["metrics"]["correct"].as_u64().unwrap_or(0)>=m["correct"].as_u64().unwrap_or(0);
            baseline_qualified&=m["precisionLower95"].as_f64().is_some_and(|p|p>=precision)&&m["accepted"].as_u64().unwrap_or(0)>0;
            baseline.insert(id.clone(),json!({"roots":roster,"metrics":m}));
        }
        Some(json!({"policy":"matched-held-cohort-acoustic-metric-comparison/1","baseline":"scaled-euclidean","baselineThreshold":baseline_threshold,
            "cohorts":baseline,"baselineQualified":baseline_qualified,"allCohortCoverageNonRegression":no_coverage_regression,
            "claimsUniversalImprovement":false,"replacesPreviouslySignedObserver":false}))
    }else{None};
    let qualified=cohorts_qualified&&held["precisionLower95"].as_f64().is_some_and(|p|p>=precision)&&held["accepted"].as_u64().unwrap_or(0)>0;
    let examples=train.iter().map(|e|json!({"source":e.source,"family":e.family,"annotation":e.annotation,"phone":e.phone,"features":e.features.as_slice()})).collect::<Vec<_>>();
    b.reserve(examples.len()as u64*4096)?;
    let mut model=json!({"policy":POLICY,"scale":scale.as_slice(),"examples":examples,"roots":roots,"pcmRoots":pcm_roots,"annotationRoots":annotation_roots,"minimumPrecision":precision,"threshold":threshold,
       "calibration":fit_metrics,"validation":held,"confidenceScope":"nominal-per-interval-with-source-family-separated-partitions","qualified":qualified,"claimsSpeakerIdentity":false,"claimsCanonicalPronunciation":false});
    if calibration_mode{model["calibrationCohorts"]=json!(fitted_calibration_cohorts);model["metricSelection"]=json!({"policy":"matched-independent-calibration-coverage/1","trials":trials,"selectedCorrectByCalibrationCohort":chosen.1,"usesValidationForSelection":false});}
    if let Some(m)=selected{model["acousticMetric"]=m.value();}
    if let Some(comparison)=compared{model["matchedBaselineValidation"]=comparison;}
    if let Some(comparison)=coverage_comparison{model["agreementCoverageComparison"]=comparison;}
    if let Some(rule)=admitted_coverage{model["agreementCoverage"]=rule.value();}
    model["mayAuthorizeNewSignedModel"]=json!(cohort_mode&&qualified);
    if cohort_mode{model["validationCohorts"]=json!(cohort_metrics);model["qualificationScope"]=json!("every-predeclared-independent-source-cohort");}
    else{model["qualificationScope"]=json!("single-cohort-limited-diagnostic");}
    let digest=crate::operative::digest("voice-source-fitted-acoustic-observer",&model)?;
    Ok(json!({"model":model,"modelDigest":digest,"state":if qualified{"qualified-region-observer"}else{"unqualified-region-observer"},"claimsIntelligibility":false}))
}
/// Acoustic observations on proposed intervals; no supplied phone label may
/// bias prediction. This independently compares the observed waveform to
/// derived fit examples and abstains when a source-fitted law is uncertain.
pub(super) fn observe(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let model=&input["model"];if model["policy"]!=POLICY||input["modelDigest"]!=crate::operative::digest("voice-source-fitted-acoustic-observer",model)?||model["qualified"]!=true||
       model["claimsSpeakerIdentity"]!=false||model["claimsCanonicalPronunciation"]!=false{return Err("E_EVIDENCE: qualified exact fitted acoustic observer only".into())}
    let threshold=finite(&model["threshold"])?;let precision=finite(&model["minimumPrecision"])?;
    if threshold<=0.||model["validation"]["precisionLower95"].as_f64().is_none_or(|p|p<precision)||model["calibration"]["precisionLower95"].as_f64().is_none_or(|p|p<precision){return Err("E_EVIDENCE: independent held acoustic qualification".into())}
    let validate_roots=|name:&str|->Result<BTreeSet<String>>{
        let groups=model[name].as_object().filter(|v|v.len()==3).ok_or("E_EVIDENCE: exact separated acoustic original roots")?;
        let mut all=BTreeSet::new();for p in ["fit","calibration","validation"]{let list=rows(groups.get(p).ok_or("E_EVIDENCE: acoustic partition")?)?;if list.is_empty(){return Err("E_EVIDENCE: empty acoustic partition".into())}for root in list{if !all.insert(sha(root)?.to_owned()){return Err("E_EVIDENCE: crossed acoustic original partitions".into())}}}Ok(all)
    };
    let enrolled=validate_roots("roots")?;let enrolled_pcm=validate_roots("pcmRoots")?;validate_roots("annotationRoots")?;
    if let Some(cohorts)=model.get("validationCohorts"){
        if model["qualificationScope"]!="every-predeclared-independent-source-cohort"||model["mayAuthorizeNewSignedModel"]!=true{return Err("E_EVIDENCE: exact multi-cohort Voice qualification authority".into());}
        let values=cohorts.as_object().filter(|v|v.len()>=2).ok_or("E_EVIDENCE: declared acoustic validation cohorts")?;
        let expected=rows(&model["roots"]["validation"])?.iter().map(sha).collect::<Result<BTreeSet<_>>>()?;
        let mut actual=BTreeSet::new();for(id,cohort)in values{
            sha(&json!(id))?;let metric=&cohort["metrics"];
            if metric["precisionLower95"].as_f64().is_none_or(|p|p<precision)||metric["accepted"].as_u64().unwrap_or(0)==0{return Err("E_EVIDENCE: independent Voice cohort regression".into());}
            for root in rows(&cohort["roots"])?{if !actual.insert(sha(root)?){return Err("E_EVIDENCE: overlapping Voice cohort roots".into());}}
        }
        if actual!=expected{return Err("E_EVIDENCE: full qualified Voice cohort roster required".into());}
    }
    let train=model_examples(&model["examples"],b,c)?;let scale=parse_feature(&model["scale"])?;
    let fit_roots=rows(&model["roots"]["fit"])?.iter().map(sha).collect::<Result<BTreeSet<_>>>()?;
    let fit_pcm=rows(&model["pcmRoots"]["fit"])?.iter().map(sha).collect::<Result<BTreeSet<_>>>()?;
    let fit_annotations=rows(&model["annotationRoots"]["fit"])?.iter().map(sha).collect::<Result<BTreeSet<_>>>()?;
    if train.iter().any(|r|!fit_annotations.contains(r.annotation.as_str())||r.source.split_once(':').is_none_or(|(root,pcm)|!fit_roots.contains(root)||!fit_pcm.contains(pcm))){return Err("E_EVIDENCE: fitted acoustic examples must remain in their exact source partition".into())}

    let selected=model.get("acousticMetric").map(metric::Metric::read).transpose()?;
    if selected.is_some(){
        if model["metricSelection"]["usesValidationForSelection"]!=false{return Err("E_EVIDENCE: acoustic metric must use independent calibration only".into());}
        let cohorts=model["calibrationCohorts"].as_object().filter(|v|v.len()>=2).ok_or("E_EVIDENCE: metric calibration cohorts")?;
        let expected=rows(&model["roots"]["calibration"])?.iter().map(sha).collect::<Result<BTreeSet<_>>>()?;let mut actual=BTreeSet::new();
        for(id,cohort)in cohorts{sha(&json!(id))?;if cohort["metrics"]["precisionLower95"].as_f64().is_none_or(|p|p<precision){return Err("E_EVIDENCE: learned acoustic metric calibration regression".into());}
            for root in rows(&cohort["roots"])?{if !actual.insert(sha(root)?){return Err("E_EVIDENCE: crossed acoustic metric calibration roots".into());}}}
        if actual!=expected{return Err("E_EVIDENCE: exact complete metric calibration roots".into());}
        let comparison=&model["matchedBaselineValidation"];
        let previous=comparison["cohorts"].as_object().ok_or("E_EVIDENCE: same-roster learned metric baseline")?;
        let current=model["validationCohorts"].as_object().ok_or("E_EVIDENCE: same-roster metric qualification")?;
        if comparison["policy"]!="matched-held-cohort-acoustic-metric-comparison/1"||comparison["baseline"]!="scaled-euclidean"||
            comparison["replacesPreviouslySignedObserver"]!=false||comparison["claimsUniversalImprovement"]!=false||previous.len()!=current.len(){return Err("E_EVIDENCE: exact independent metric comparison authority".into());}
        let(mut nonregression,mut baseline_qualified)=(true,true);
        for (id,new) in current{let old=previous.get(id).ok_or("E_EVIDENCE: baseline held cohort missing")?;
            if old["roots"]!=new["roots"]{return Err("E_EVIDENCE: changed baseline validation original roster".into());}
            nonregression&=new["metrics"]["correct"].as_u64().ok_or("E_EVIDENCE: metric held correct count")?>=old["metrics"]["correct"].as_u64().ok_or("E_EVIDENCE: baseline held correct count")?;
            baseline_qualified&=old["metrics"]["precisionLower95"].as_f64().is_some_and(|p|p>=precision)&&old["metrics"]["accepted"].as_u64().unwrap_or(0)>0;
        }
        if comparison["allCohortCoverageNonRegression"]!=nonregression||comparison["baselineQualified"]!=baseline_qualified{return Err("E_EVIDENCE: inconsistent acoustic metric comparison".into());}

    }
    if train.is_empty()||scale.iter().any(|x|*x<=0.){return Err("E_MODEL: actual acquired acoustic features".into())}
    let expanded=model.get("agreementCoverage").map(|v|coverage::Coverage::read(v,threshold)).transpose()?;
    if expanded.is_some(){
        if selected.is_none(){return Err("E_EVIDENCE: acoustic agreement needs learned geometry".into());}
        let proof=&model["agreementCoverageComparison"];
        if proof["policy"]!="matched-held-acoustic-coverage-comparison/1"||proof["candidateAccepted"]!=true||proof["candidate"]!=model["agreementCoverage"]||
            proof["preservesPreviouslyAcceptedRegions"]!=true||proof["claimsUniversalImprovement"]!=false||proof["replacesPreviouslySignedObserver"]!=false||
            proof["candidateCalibration"]!=model["calibrationCohorts"]||proof["candidateValidation"]!=model["validationCohorts"]{
            return Err("E_EVIDENCE: exact qualified agreement coverage comparison".into());}
        let before=proof["previousValidation"].as_object().ok_or("E_EVIDENCE: previous acoustic held coverage")?;
        let after=proof["candidateValidation"].as_object().ok_or("E_EVIDENCE: candidate acoustic held coverage")?;
        let mut improvement=false;if before.len()!=after.len(){return Err("E_EVIDENCE: matched acoustic coverage cohorts".into());}
        for(id,z)in after{let a=before.get(id).ok_or("E_EVIDENCE: previous acoustic held cohort")?;let old=a["metrics"]["correct"].as_u64().ok_or("E_EVIDENCE: previous acoustic count")?;let new=z["metrics"]["correct"].as_u64().ok_or("E_EVIDENCE: new acoustic count")?;
            if a["roots"]!=z["roots"]||new<old{return Err("E_EVIDENCE: acoustic coverage cohort lost previously retained recognition".into());}improvement|=new>old;}
        if !improvement{return Err("E_EVIDENCE: no qualified acoustic coverage gain".into());}
    }
    let transformed=if let Some(m)=selected.as_ref(){Some(prepare_metric(&train,&scale,m,b,c)?)}else{None};
    let current_train=transformed.as_ref().map(|v|v.as_slice()).unwrap_or(&train);
    let unit=[1.;D];
    let (raw,count,rate,strongest,actual_pcm)=signal(input,b,c)?;
    let at=strongest*count;let raw=&raw[at..at+count];
    let probe=sha(&input["sourceRoot"])?;let independent=!enrolled.contains(probe)&&!enrolled_pcm.contains(&actual_pcm);
    let mut end=0;let mut out=Vec::new();for span in rows(&input["intervals"])?{
        if span.as_object().is_none_or(|v|v.len()!=2){return Err("E_SCOPE: acoustic probe receives region clocks only, not target phones".into())}
        let a=uint(&span["startSample"])?;let z=uint(&span["endSample"])?;if a<end||a>=z||z>count{return Err("E_CLOCK: exact observed phone region".into())}end=z;
        let prediction=b.with_live_scope(|b|{b.reserve((z-a)as u64*8+128)?;let x=raw[a..z].iter().map(finite).collect::<Result<Vec<_>>>()?;
            if let Some(f)=project(&x,rate,b,c)?{
                if let Some(m)=selected.as_ref(){let z=m.apply(&f,&scale,&mut |w|b.charge(w,c))?;let proposed=predict(&z,current_train,&unit,b,c)?;
                    let extra=if let Some((id,margin))=proposed{if margin<threshold&&expanded.as_ref().is_some_and(|r|r.needs_agreement(id,margin)){
                        let prior=predict(&f,&train,&scale,b,c)?;expanded.as_ref().is_some_and(|r|r.accepts(id,margin,prior.is_some_and(|(p,_)|p==id)))
                    }else{false}}else{false};Ok((proposed,extra))
                }else{Ok((predict(&f,current_train,&scale,b,c)?,false))}
            }else{Ok((None,false))}})?;
        let (prediction,extra)=prediction;let best=prediction.filter(|(_,margin)|*margin>=threshold||extra);b.reserve(512)?;
        let mut row=json!({"startSample":a,"endSample":z,"phone":best.map(|(id,_)|id),"margin":prediction.map(|(_,m)|m),"accepted":best.is_some()});
        if expanded.is_some(){row["agreementCoverageApplied"]=json!(extra);}out.push(row);
    }
    Ok(json!({"policy":POLICY,"modelDigest":input["modelDigest"],"sampleRate":rate,"samples":count,"selectedChannel":strongest,"units":out,"sourceIndependent":independent,"usesLiteralText":false,"claimsIdentity":false,"claimsCanonicalPronunciation":false,"claimsIntelligibility":false}))
}

// Reproducible optional local evidence run: set NEXUS_JSUT_LOCAL to a
// directory containing BASIC5000_0001.wav/.lab through BASIC5000_0048.
// JSUT v1.1 recording terms: personal/non-commercial research; no corpus
// redistribution. Labels: Saruwatari lab JSUT-label, see its source license.
// Train 1–24, calibrate 25–36, validation 37–48. No audio, label files, or
// derived individual speaker model is committed or included in Nexus.
#[cfg(test)]mod real_jsut{
 use super::*;
 fn source(stem:&str,partition:&str,inventory:&mut BTreeMap<String,u64>)->Result<Value>{
    let raw=std::fs::read(format!("{stem}.wav"))?;let sha=format!("{:x}",Sha256::digest(&raw));let mut at=12;let mut rate=0;let mut values=Vec::new();
    while at+8<=raw.len(){let n=u32::from_le_bytes(raw[at+4..at+8].try_into()?)as usize;let end=at+8+n;assert!(end<=raw.len());match &raw[at..at+4]{b"fmt "=>{assert_eq!(u16::from_le_bytes(raw[at+8..at+10].try_into()?),1);assert_eq!(u16::from_le_bytes(raw[at+10..at+12].try_into()?),1);rate=u32::from_le_bytes(raw[at+12..at+16].try_into()?);assert_eq!(u16::from_le_bytes(raw[at+22..at+24].try_into()?),16);},b"data"=>{values=raw[at+8..end].chunks_exact(2).map(|p|i16::from_le_bytes(p.try_into().unwrap())as f64/32768.).collect();},_=>{}}at=end+n%2;}
    let mut intervals=Vec::new();for row in std::fs::read_to_string(format!("{stem}.lab"))?.lines(){let mut f=row.split_ascii_whitespace();let s=f.next().ok_or("start")?.parse::<u64>()?;let e=f.next().ok_or("end")?.parse::<u64>()?;let label=f.next().ok_or("label")?;let (_,label)=label.split_once('-').ok_or("prev")?;let(phone,_)=label.split_once('+').ok_or("next")?;if ["sil","pau"].contains(&phone){continue}let a=(s*rate as u64/10_000_000)as usize;let z=(e*rate as u64/10_000_000)as usize;if a>=z||z>values.len(){continue}let next=inventory.len()as u64+1;let id=*inventory.entry(phone.to_owned()).or_insert(next);intervals.push(json!({"startSample":a,"endSample":z,"phone":id}));}
    let labels=std::fs::read(format!("{stem}.lab"))?;let annotation=format!("{:x}",Sha256::digest(&labels));let intervals=json!(intervals);
    Ok(json!({"sourceRoot":sha,"familyRoot":sha,"annotationRoot":annotation,"annotationKind":"independent-source-alignment","annotationIntervalsDigest":crate::operative::digest("voice-source-phonetic-intervals",&intervals)?,"partition":partition,"sampleRate":rate,"audio":{"shape":[1,1,values.len()],"values":values},"intervals":intervals}))
 }
 #[test]#[ignore = "requires separately authorized local JSUT recordings and independent labels; never downloaded or bundled by test"]
 fn licensed_native_phone_training_and_blind_heldout_intervals()->Result<()>{
    let Some(path)=std::env::var_os("NEXUS_JSUT_LOCAL")else{return Err("local corpus path required".into())};let path=path.to_string_lossy();let mut inventory=BTreeMap::new();let mut sources=Vec::new();for i in 1..=48{let partition=if i<=24{"fit"}else if i<=36{"calibration"}else{"validation"};sources.push(source(&format!("{path}/BASIC5000_{i:04}"),partition,&mut inventory)?);}
    let input=json!({"policy":"asterion.voice-acoustic-phone-observer/1","mode":"fit","minimumPrecision":0.9,"sources":sources});
    let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=crate::owned_inference::Budget::new(1<<28,20_000_000_000);
    let r=super::super::observe(&input,&mut b,&cancel)?;println!("native real JSUT model state {} fit examples {} calibration {} validation {} work {} peak {}",r["state"],r["model"]["examples"].as_array().unwrap().len(),r["model"]["calibration"],r["model"]["validation"],b.work,b.peak_bytes);
    assert_eq!(r["model"]["qualified"],true);assert_eq!(r["model"]["mayAuthorizeNewSignedModel"],false);let mut accepted=0;let mut correct=0;for source in &input["sources"].as_array().unwrap()[36..]{let intervals=source["intervals"].as_array().unwrap().iter().map(|r|json!({"startSample":r["startSample"],"endSample":r["endSample"]})).collect::<Vec<_>>();let q=json!({"policy":"asterion.voice-acoustic-phone-observer/1","mode":"observe","sourceRoot":source["sourceRoot"],"sampleRate":source["sampleRate"],"audio":source["audio"],"intervals":intervals,"model":r["model"],"modelDigest":r["modelDigest"]});let o=super::super::observe(&q,&mut crate::owned_inference::Budget::new(1<<24,1_000_000_000),&cancel)?;assert_eq!(o["usesLiteralText"],false);assert_eq!(o["sourceIndependent"],false);for(a,z)in o["units"].as_array().unwrap().iter().zip(source["intervals"].as_array().unwrap()){if a["accepted"]==true{accepted+=1;correct+=usize::from(a["phone"]==z["phone"]);}}}
    println!("Actual blind held-out regions, accepted {accepted}; correct {correct}");assert!(accepted>0&&correct as f64/accepted as f64>=0.9);Ok(())
 }
 #[test]#[ignore = "requires independently licensed local JSUT originals and labels; no corpus redistribution"]
 fn independent_new_voice_cohort_cannot_be_hidden_by_pooled_validation()->Result<()>{
    let Some(path)=std::env::var_os("NEXUS_JSUT_LOCAL")else{return Err("local corpus path required".into())};let path=path.to_string_lossy();let mut inventory=BTreeMap::new();let mut sources=Vec::new();
    for i in 1..=60{let partition=if i<=24{"fit"}else if i<=36{"calibration"}else{"validation"};let mut row=source(&format!("{path}/BASIC5000_{i:04}"),partition,&mut inventory)?;
       if partition=="validation"{row["validationCohort"]=json!(if i<=48{"a".repeat(64)}else{"b".repeat(64)});}sources.push(row);}
    let cancel=AtomicBool::new(false);let mut b=crate::owned_inference::Budget::new(1<<28,20_000_000_000);
    let r=fit(&json!({"policy":POLICY,"mode":"fit","minimumPrecision":0.9,"sources":sources}),&mut b,&cancel)?;
    let cohorts=&r["model"]["validationCohorts"];println!("Independent actual speech cohorts A {}; B {}; state {}; work {}; peak {}",cohorts["a".repeat(64)]["metrics"],cohorts["b".repeat(64)]["metrics"],r["state"],b.work,b.peak_bytes);
    assert!(cohorts["a".repeat(64)]["metrics"]["precisionLower95"].as_f64().unwrap()>=0.9);
    assert!(cohorts["b".repeat(64)]["metrics"]["precisionLower95"].as_f64().unwrap()<0.9);
    assert_eq!(r["model"]["qualified"],false);assert_eq!(r["model"]["mayAuthorizeNewSignedModel"],false);Ok(())
 }

 #[test]#[ignore = "requires 84 separately authorized local JSUT originals and labels; no corpus redistribution"]
 fn learned_covariance_selected_by_matched_calibration_qualifies_fresh_actual_cohorts()->Result<()>{
    let Some(path)=std::env::var_os("NEXUS_JSUT_LOCAL")else{return Err("local corpus path required".into())};let path=path.to_string_lossy();let mut inventory=BTreeMap::new();let mut sources=Vec::new();
    for i in 1..=84{let partition=if i<=36{"fit"}else if i<=60{"calibration"}else{"validation"};let mut row=source(&format!("{path}/BASIC5000_{i:04}"),partition,&mut inventory)?;
        if partition=="calibration"{row["calibrationCohort"]=json!(if i<=48{"c".repeat(64)}else{"d".repeat(64)});}
        if partition=="validation"{row["validationCohort"]=json!(if i<=72{"e".repeat(64)}else{"f".repeat(64)});}sources.push(row);}
    let cancel=AtomicBool::new(false);let mut b=crate::owned_inference::Budget::new(1<<28,30_000_000_000);
    let r=fit(&json!({"policy":POLICY,"mode":"fit","minimumPrecision":0.9,"sources":sources}),&mut b,&cancel)?;
    println!("Actual learned acoustic covariance selected {} calibration {} validation {} state {} work {} peak {}",r["model"]["acousticMetric"]["shrinkage"],r["model"]["calibrationCohorts"],r["model"]["validationCohorts"],r["state"],b.work,b.peak_bytes);
    assert_eq!(r["model"]["metricSelection"]["usesValidationForSelection"],false);assert_eq!(r["model"]["mayAuthorizeNewSignedModel"],true);
    assert_eq!(r["model"]["acousticMetric"]["policy"],metric::POLICY);
    let comparison=&r["model"]["matchedBaselineValidation"];println!("Native same held roster unchanged baseline A {}; B {}; all coverage nonregression {}",comparison["cohorts"]["e".repeat(64)]["metrics"],comparison["cohorts"]["f".repeat(64)]["metrics"],comparison["allCohortCoverageNonRegression"]);
    assert_eq!(comparison["baselineQualified"],false);assert_eq!(comparison["allCohortCoverageNonRegression"],false);assert_eq!(comparison["replacesPreviouslySignedObserver"],false);
    let mut accepted=0;let mut correct=0;for source in &sources[60..]{let intervals=source["intervals"].as_array().unwrap().iter().map(|r|json!({"startSample":r["startSample"],"endSample":r["endSample"]})).collect::<Vec<_>>();
        let q=json!({"policy":POLICY,"mode":"observe","sourceRoot":source["sourceRoot"],"sampleRate":source["sampleRate"],"audio":source["audio"],"intervals":intervals,"model":r["model"],"modelDigest":r["modelDigest"]});let o=observe(&q,&mut crate::owned_inference::Budget::new(1<<24,1_000_000_000),&cancel)?;
        for(a,z)in o["units"].as_array().unwrap().iter().zip(source["intervals"].as_array().unwrap()){if a["accepted"]==true{accepted+=1;correct+=usize::from(a["phone"]==z["phone"]);}}}
    println!("Blind new held source regions: {correct}/{accepted} accepted correct");assert_eq!(correct,r["model"]["validation"]["correct"].as_u64().unwrap()as usize);assert_eq!(accepted,r["model"]["validation"]["accepted"].as_u64().unwrap()as usize);Ok(())
 }

 #[test]#[ignore = "requires 108 separately authorized local JSUT originals and labels; no corpus redistribution"]
 fn independent_agreement_coverage_improves_both_fresh_actual_cohorts()->Result<()>{
    let Some(path)=std::env::var_os("NEXUS_JSUT_LOCAL")else{return Err("local corpus path required".into())};let path=path.to_string_lossy();let mut inventory=BTreeMap::new();let mut sources=Vec::new();
    for i in 1..=108{let partition=if i<=48{"fit"}else if i<=84{"calibration"}else{"validation"};let mut row=source(&format!("{path}/BASIC5000_{i:04}"),partition,&mut inventory)?;
        if partition=="calibration"{row["calibrationCohort"]=json!(if i<=60{"a".repeat(64)}else if i<=72{"b".repeat(64)}else{"c".repeat(64)});}
        if partition=="validation"{row["validationCohort"]=json!(if i<=96{"d".repeat(64)}else{"e".repeat(64)});}sources.push(row);}
    let cancel=AtomicBool::new(false);let mut b=crate::owned_inference::Budget::new(1<<28,50_000_000_000);
    let r=fit(&json!({"policy":POLICY,"mode":"fit","minimumPrecision":0.9,"agreementCoveragePolicy":coverage::POLICY,"sources":sources}),&mut b,&cancel)?;
    let q=&r["model"]["agreementCoverageComparison"];println!("Actual learned coverage {:?} candidate accepted {}; prior A {}; prior B {}; new A {}; new B {}; state {}; work {}; peak {}",r["model"]["acousticMetric"]["shrinkage"],q["candidateAccepted"],q["previousValidation"]["d".repeat(64)]["metrics"],q["previousValidation"]["e".repeat(64)]["metrics"],q["candidateValidation"]["d".repeat(64)]["metrics"],q["candidateValidation"]["e".repeat(64)]["metrics"],r["state"],b.work,b.peak_bytes);
    assert_eq!(q["candidateAccepted"],true);assert_eq!(r["model"]["mayAuthorizeNewSignedModel"],true);
    let mut accepted=0;let mut correct=0;let mut expanded=0;for source in &sources[84..]{let intervals=source["intervals"].as_array().unwrap().iter().map(|r|json!({"startSample":r["startSample"],"endSample":r["endSample"]})).collect::<Vec<_>>();
        let request=json!({"policy":POLICY,"mode":"observe","sourceRoot":source["sourceRoot"],"sampleRate":source["sampleRate"],"audio":source["audio"],"intervals":intervals,"model":r["model"],"modelDigest":r["modelDigest"]});let o=observe(&request,&mut crate::owned_inference::Budget::new(1<<24,1_000_000_000),&cancel)?;
        for(a,z)in o["units"].as_array().unwrap().iter().zip(source["intervals"].as_array().unwrap()){if a["accepted"]==true{accepted+=1;correct+=usize::from(a["phone"]==z["phone"]);expanded+=usize::from(a["agreementCoverageApplied"]==true);}}}
    println!("Actual blind independent extended coverage {correct}/{accepted}, extra {expanded}");assert!(expanded>0);assert_eq!(correct,r["model"]["validation"]["correct"].as_u64().unwrap()as usize);assert_eq!(accepted,r["model"]["validation"]["accepted"].as_u64().unwrap()as usize);Ok(())
 }

}

#[cfg(test)]mod tests{
 use super::*;
 #[test]fn cepstral_gain_and_offset_invariance_never_fabricates_silent_structure()->Result<()>{
    let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000_000);
    let x=(0..4800).map(|i|0.2*libm::sin(std::f64::consts::TAU*720.*i as f64/48000.)+0.07*libm::sin(std::f64::consts::TAU*2100.*i as f64/48000.)).collect::<Vec<_>>();
    let scaled=x.iter().map(|v|0.27*v+0.08).collect::<Vec<_>>();
    let a=project(&x,48000,&mut b,&c)?.unwrap();let z=project(&scaled,48000,&mut b,&c)?.unwrap();
    assert!(a.iter().zip(z).all(|(a,z)|(a-z).abs()<1e-8));
    assert!(project(&vec![0.3;4000],48000,&mut b,&c)?.is_none());Ok(())
 }
 #[test]fn fit_rejects_repeated_decoded_audio_and_crossed_known_source_family()->Result<()>{
    let source=|root:&str,partition:&str|->Result<Value>{
      let wave=(0..1000).map(|i|0.2*libm::sin(i as f64/7.)).collect::<Vec<_>>();let spans=json!([{"phone":1,"startSample":0,"endSample":wave.len()}]);
      Ok(json!({"sourceRoot":root.repeat(64),"familyRoot":"f".repeat(64),"annotationRoot":if root=="a"{"1".repeat(64)}else{"2".repeat(64)},"annotationKind":"independent-source-alignment","annotationIntervalsDigest":crate::operative::digest("voice-source-phonetic-intervals",&spans)?,"partition":partition,"sampleRate":16000,"audio":{"shape":[1,1,wave.len()],"values":wave},"intervals":spans}))
    };
    let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000_000);
    let input=json!({"sources":[source("a","fit")?,source("b","validation")?],"minimumPrecision":0.9});assert!(fit(&input,&mut b,&c).is_err());
    assert!(precision_lower(3,3)<0.9);Ok(())
 }
}
