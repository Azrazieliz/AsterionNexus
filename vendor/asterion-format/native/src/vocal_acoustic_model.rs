//! Source-fitted phonetic acoustic observer. Learn only from actual decoded
//! samples with independently supplied phone intervals. No transcription,
//! phonology, identity, lyrics, or target text enters inference. The retained
//! model is a bank of derived cepstra, not audio or a waveform generator.
use crate::{neutral_view::AcousticSpectrum,owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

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
fn signal<'a>(input:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<(&'a Vec<Value>,usize,usize,usize,String)> {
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
fn evaluate(test:&[Example],train:&[Example],scale:&Feature,b:&mut Budget,c:&AtomicBool)->Result<Vec<(f64,bool)>>{
    let mut result=Vec::new();
    for row in test{if let Some((id,margin))=predict(&row.features,train,scale,b,c)?{result.push((margin,id==row.phone));}}
    // Unknown annotated phonemes are included: predicting any known class
    // is an error, never silently excluded from held-out precision/recall.
    Ok(result)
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
/// Genuine three-way source-family separation: fit, tune on calibration,
/// then qualify once against unseen labeled original intervals. An
/// unqualified candidate can be saved but cannot authorize observations.
pub(super) fn fit(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let precision=finite(&input["minimumPrecision"])?;
    if !(0.5..=1.).contains(&precision){return Err("E_RANGE: desired independent acoustic precision".into())}
    let mut groups=BTreeMap::<String,String>::new();let mut hashes=BTreeSet::new();let mut train=Vec::new();let mut calibration=Vec::new();let mut validation=Vec::new();let mut roots=BTreeMap::<String,BTreeSet<String>>::new();let mut pcm_roots=BTreeMap::<String,BTreeSet<String>>::new();let mut annotation_roots=BTreeMap::<String,BTreeSet<String>>::new();
    let mut totals=BTreeMap::<String,usize>::new();let mut validation_cohorts=BTreeMap::<String,Vec<Example>>::new();let mut cohort_totals=BTreeMap::<String,usize>::new();let mut cohort_families=BTreeMap::<String,String>::new();let mut cohort_roots=BTreeMap::<String,BTreeSet<String>>::new();
    let source_rows=rows(&input["sources"])?;let cohort_mode=source_rows.iter().any(|r|r.get("validationCohort").is_some());
    for row in source_rows{
        let partition=row["partition"].as_str().filter(|r|matches!(*r,"fit"|"calibration"|"validation")).ok_or("E_EVIDENCE: independent phone partitions")?;
        let (source,family,annotation,data,observed)=source(row,b,c)?;
        let total=totals.entry(partition.to_owned()).or_default();*total=total.checked_add(observed).ok_or("E_LIMIT: exact annotated acoustic regions")?;
        let cohort=if cohort_mode&&partition=="validation"{Some(sha(&row["validationCohort"])?.to_owned())}else{
            if row.get("validationCohort").is_some(){return Err("E_EVIDENCE: validation cohort cannot enter fit or calibration".into());}None};
        let (root,pcm)=source.split_once(':').ok_or("E_INTEGRITY: exact decoded source")?;
        if !hashes.insert(root.to_owned())||!hashes.insert(pcm.to_owned())||!hashes.insert(annotation.clone())||groups.get(&family).is_some_and(|p|p!=partition){return Err("E_EVIDENCE: repeated acoustic original or crossed source family".into())}
        groups.insert(family.clone(),partition.to_owned());roots.entry(partition.to_owned()).or_default().insert(root.to_owned());pcm_roots.entry(partition.to_owned()).or_default().insert(pcm.to_owned());annotation_roots.entry(partition.to_owned()).or_default().insert(annotation.clone());
        let out=match partition{"fit"=>&mut train,"calibration"=>&mut calibration,_=>&mut validation};
        if let Some(cohort)=cohort.as_ref(){
            if cohort_families.get(&family).is_some_and(|old|old!=cohort){return Err("E_EVIDENCE: crossed independent voice evaluation cohort family".into());}
            cohort_families.insert(family.clone(),cohort.clone());cohort_roots.entry(cohort.clone()).or_default().insert(root.to_owned());
            let n=cohort_totals.entry(cohort.clone()).or_default();*n=n.checked_add(observed).ok_or("E_LIMIT: acoustic cohort observations")?;
        }
        for(phone,features)in data{let example=Example{source:source.clone(),family:family.clone(),annotation:annotation.clone(),phone,features};
            if let Some(cohort)=cohort.as_ref(){b.reserve(512)?;validation_cohorts.entry(cohort.clone()).or_default().push(example.clone());}
            out.push(example);}

    }
    if train.is_empty()||calibration.is_empty()||validation.is_empty()||["fit","calibration","validation"].iter().any(|p|!roots.contains_key(*p)){return Err("E_EVIDENCE: actual distinct fit, calibration and validation sources".into())}
    let (_,scale)=statistics(&train);let mut scores=evaluate(&calibration,&train,&scale,b,c)?;
    // Prefer maximum coverage at the requested precision, including honest
    // abstentions; equal margins are inseparable. Calibration never sees the
    // third partition used for qualification.
    scores.sort_by(|a,z|z.0.total_cmp(&a.0));let mut count=0;let mut correct=0;let mut threshold=None;
    while count<scores.len(){let margin=scores[count].0;while count<scores.len()&&scores[count].0==margin{correct+=usize::from(scores[count].1);count+=1;}
        if margin>0.&&precision_lower(correct,count)>=precision{threshold=Some(margin);}}
    let applied=threshold.unwrap_or(f64::INFINITY);let tested=evaluate(&validation,&train,&scale,b,c)?;
    let fit_metrics=metrics(&scores,totals["calibration"],applied);let held=metrics(&tested,totals["validation"],applied);
    // One large or easy validation cohort must not hide a regression in a
    // separately registered unseen recording population. Threshold selection
    // sees only calibration, never any of these evaluation cohorts.
    let mut cohort_metrics=BTreeMap::<String,Value>::new();let mut cohorts_qualified=true;
    if cohort_mode{
        if cohort_roots.len()<2{return Err("E_EVIDENCE: declared multi-cohort acoustic evaluation needs independent cohorts".into());}
        for (id,roster) in &cohort_roots{
            let measured=validation_cohorts.get(id).map(|v|v.as_slice()).unwrap_or(&[]);
            let evaluated=evaluate(measured,&train,&scale,b,c)?;let metric=metrics(&evaluated,cohort_totals[id],applied);
            cohorts_qualified&=metric["precisionLower95"].as_f64().is_some_and(|p|p>=precision)&&metric["accepted"].as_u64().unwrap_or(0)>0;
            cohort_metrics.insert(id.clone(),json!({"roots":roster,"metrics":metric}));
        }
    }
    let qualified=cohorts_qualified&&held["precisionLower95"].as_f64().is_some_and(|p|p>=precision)&&held["accepted"].as_u64().unwrap_or(0)>0;
    let examples=train.iter().map(|e|json!({"source":e.source,"family":e.family,"annotation":e.annotation,"phone":e.phone,"features":e.features.as_slice()})).collect::<Vec<_>>();
    b.reserve(examples.len()as u64*4096)?;
    let mut model=json!({"policy":POLICY,"scale":scale.as_slice(),"examples":examples,"roots":roots,"pcmRoots":pcm_roots,"annotationRoots":annotation_roots,"minimumPrecision":precision,"threshold":threshold,
       "calibration":fit_metrics,"validation":held,"confidenceScope":"nominal-per-interval-with-source-family-separated-partitions","qualified":qualified,"claimsSpeakerIdentity":false,"claimsCanonicalPronunciation":false});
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

    if train.is_empty()||scale.iter().any(|x|*x<=0.){return Err("E_MODEL: actual acquired acoustic features".into())}
    let (raw,count,rate,strongest,actual_pcm)=signal(input,b,c)?;
    let at=strongest*count;let raw=&raw[at..at+count];
    let probe=sha(&input["sourceRoot"])?;let independent=!enrolled.contains(probe)&&!enrolled_pcm.contains(&actual_pcm);
    let mut end=0;let mut out=Vec::new();for span in rows(&input["intervals"])?{
        if span.as_object().is_none_or(|v|v.len()!=2){return Err("E_SCOPE: acoustic probe receives region clocks only, not target phones".into())}
        let a=uint(&span["startSample"])?;let z=uint(&span["endSample"])?;if a<end||a>=z||z>count{return Err("E_CLOCK: exact observed phone region".into())}end=z;
        let prediction=b.with_live_scope(|b|{b.reserve((z-a)as u64*8+128)?;let x=raw[a..z].iter().map(finite).collect::<Result<Vec<_>>>()?;if let Some(f)=project(&x,rate,b,c)?{predict(&f,&train,&scale,b,c)}else{Ok(None)}})?;
        let best=prediction.filter(|(_,margin)|*margin>=threshold);b.reserve(512)?;
        out.push(json!({"startSample":a,"endSample":z,"phone":best.map(|(id,_)|id),"margin":prediction.map(|(_,m)|m),"accepted":best.is_some()}));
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
