//! Independent whole-utterance labels can teach acoustic order without
//! inventing phoneme timings. A bounded experimental native learner and
//! blind decoder, NOT an authority for regional labels, identity or speech synthesis.
use crate::{neutral_view::AcousticSpectrum,owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::{AtomicBool,Ordering};
#[path="vocal_ordered_context.rs"]mod context;
pub(super) const POLICY:&str="asterion.voice-weak-ordered-acoustic-sequence/1";
const D:usize=39;
const SUB:usize=2;
type Feature=[f64;D];
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: weak acoustic source sequence".into())}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_NUMERIC: valid weak acoustic coordinate".into())}
fn sha(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))).ok_or_else(||"E_EVIDENCE: exact weak acoustic source root".into())}
fn uint(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual acoustic extent")?)?)}
fn feature(v:&Value)->Result<Feature>{let r=rows(v)?;if r.len()!=D{return Err("E_SHAPE: 39 acoustic spectral/temporal coordinates".into())}let mut x=[0.;D];for(i,v)in r.iter().enumerate(){x[i]=finite(v)?;}Ok(x)}
fn logsum(a:f64,z:f64)->f64{let high=a.max(z);if high==f64::NEG_INFINITY{high}else{high+((a-high).exp()+(z-high).exp()).ln()}}
fn projected(root:&str,pcm:&str,rate:usize,hop:usize,window:usize,first:usize,frames:Vec<Feature>)->Result<Value>{
    let evidence=json!({"sourceRoot":root,"pcmRoot":pcm,"sampleRate":rate,"hopSamples":hop,"windowSamples":window,"firstFrame":first,"features":frames.iter().map(|x|x.as_slice()).collect::<Vec<_>>()});
    Ok(json!({"policy":POLICY,"mode":"source-projection","evidence":evidence,"projectionDigest":crate::operative::digest("weak-ordered-acoustic-projection",&evidence)?,"sourceTimingLabelsProvided":false}))
}
/// Mean-centred actual FFT windows, relative energy and temporal differences.
/// No target reading or timing enters projection; no synthetic pad or identity.
pub(super) fn project(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let root=sha(&input["sourceRoot"])?;let(raw,count,rate,channel,pcm)=super::acquired::signal(input,b,c)?;
    if rate<1000{return Err("E_CLOCK: weak acoustic source rate".into());}
    let desired=rate.checked_mul(32).ok_or("E_CLOCK: weak acoustic rate")?.div_euclid(1000).min(count);if desired<64{return Err("E_EVIDENCE: complete original spectral windows".into())}
    let window=1usize<<(usize::BITS-1-desired.leading_zeros());let hop=(rate/100).max(1);let n=1+(count-window)/hop;
    if n<3{return Err("E_EVIDENCE: actual temporal acoustic neighbours".into());}
    let scratch=AcousticSpectrum::workspace_bytes(window)?.checked_add((count as u64).checked_mul(8).ok_or("E_LIMIT: decoded weak source samples")?).and_then(|v|v.checked_add((n as u64).checked_mul(D as u64*16+256)?)).ok_or("E_LIMIT: weak source projection")?;
    b.with_live_scope(|b|{
        b.reserve(scratch)?;let at=channel*count;let samples=raw[at..at+count].iter().map(finite).collect::<Result<Vec<_>>>()?;
        let mut energy=Vec::with_capacity(n);for i in 0..n{b.charge(window as u64*4,c)?;energy.push(samples[i*hop..i*hop+window].iter().map(|x|x*x).sum::<f64>()/window as f64);}
        let peak=energy.iter().copied().fold(0.,f64::max);if peak<=1e-10{return Err("E_EVIDENCE: non-silent original voice".into())}
        let first=energy.iter().position(|v|*v>peak*0.001).ok_or("E_EVIDENCE: active original utterance")?.saturating_sub(1);
        let end=(energy.iter().rposition(|v|*v>peak*0.001).unwrap_or(first)+2).min(n);
        if end-first<3{return Err("E_EVIDENCE: active temporal acoustic source".into())}
        let used=std::cell::Cell::new(0u64);let remaining=b.max_work.saturating_sub(b.work);
        let charge=|x:u64|{if c.load(Ordering::Relaxed){return Err("E_CANCELLED".into())}let v=used.get().checked_add(x).filter(|v|*v<=remaining).ok_or("E_BUDGET: weak spectral projection")?;used.set(v);Ok(())};
        let result=(||->Result<Value>{
            let mut fft=AcousticSpectrum::new(window,&charge)?;let mel=|hz:f64|2595.*libm::log10(1.+hz/700.);
            let lo=mel(60.);let hi=mel((rate as f64*0.475).min(12000.));let edges:[f64;34]=std::array::from_fn(|i|700.*(10f64.powf((lo+(hi-lo)*i as f64/33.)/2595.)-1.));
            let mut centered=vec![0.;window];let mut coarse=Vec::<[f64;13]>::with_capacity(end-first);
            for i in first..end{
                let x=&samples[i*hop..i*hop+window];let mean=x.iter().sum::<f64>()/window as f64;
                for(k,v)in x.iter().enumerate(){centered[k]=v-mean;}charge(window as u64*4)?;
                let powers=fft.powers(&centered,u32::try_from(rate)?,&charge)?;let mut e=[0.;32];
                for(k,p)in powers.into_iter().enumerate(){let hz=k as f64*rate as f64/window as f64;let j=edges.partition_point(|v|*v<=hz);if j==0||j==edges.len(){continue}let t=(hz-edges[j-1])/(edges[j]-edges[j-1]);if j>=2{e[j-2]+=p*(1.-t)}if j<=32{e[j-1]+=p*t}charge(16)?;}
                let total=e.iter().sum::<f64>().max(1e-20);let log=e.map(|v|(v/total).max(1e-8).ln());let mut mf=[0.;13];
                for k in 1..=12{charge(32*12)?;mf[k-1]=0.25*log.iter().enumerate().map(|(i,x)|x*(std::f64::consts::PI*k as f64*(i as f64+0.5)/32.).cos()).sum::<f64>();}
                mf[12]=(energy[i]/peak+1e-8).ln();coarse.push(mf);
            }
            let gradient=|r:&[[f64;13]]|->Vec<[f64;13]>{(0..r.len()).map(|i|{let a=i.saturating_sub(1);let z=(i+1).min(r.len()-1);std::array::from_fn(|k|(r[z][k]-r[a][k])/(z-a)as f64)}).collect()};
            let delta=gradient(&coarse);let second=gradient(&delta);let mut frames=Vec::with_capacity(coarse.len());
            for i in 0..coarse.len(){charge(200)?;let mut row=[0.;D];row[..13].copy_from_slice(&coarse[i]);row[13..26].copy_from_slice(&delta[i]);row[26..].copy_from_slice(&second[i]);frames.push(row);}
            projected(root,&pcm,rate,hop,window,first,frames)
        })();b.charge(used.get(),c)?;result
    })
}
struct Source{root:String,pcm:String,family:String,annotation:String,units:Vec<u64>,frames:Vec<Feature>}
fn projection(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<(String,String,Vec<Feature>)>{
    let evidence=&v["evidence"];if v["policy"]!=POLICY||v["mode"]!="source-projection"||v["sourceTimingLabelsProvided"]!=false||
        v["projectionDigest"]!=crate::operative::digest("weak-ordered-acoustic-projection",evidence)?{return Err("E_INTEGRITY: exact original weak acoustic projection".into());}
    let root=sha(&evidence["sourceRoot"])?.to_owned();let pcm=sha(&evidence["pcmRoot"])?.to_owned();let frames=rows(&evidence["features"])?;
    if frames.len()<3||uint(&evidence["sampleRate"])?==0||uint(&evidence["hopSamples"])?==0||uint(&evidence["windowSamples"])?<64{return Err("E_CLOCK: actual projected utterance".into())}
    b.reserve((frames.len()as u64).checked_mul(D as u64*8+32).ok_or("E_LIMIT: weak acoustic frame population")?)?;
    let mut out=Vec::with_capacity(frames.len());for f in frames{b.charge(D as u64*4,c)?;out.push(feature(f)?);}
    Ok((root,pcm,out))
}
fn source(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<Source>{
    let(root,pcm,frames)=projection(&v["projection"],b,c)?;let family=sha(&v["familyRoot"])?.to_owned();let annotation=sha(&v["annotationRoot"])?;
    if annotation==root||v["annotationKind"]!="independent-source-unit-order"||v["orderedUnitsDigest"]!=crate::operative::digest("weak-ordered-acoustic-units",&v["orderedUnits"])?{return Err("E_EVIDENCE: exact independent original sequence label".into());}
    let units=rows(&v["orderedUnits"])?.iter().map(|v|v.as_u64().filter(|x|*x>0).ok_or("E_TYPE: actual original ordered unit ID")).collect::<std::result::Result<Vec<_>,_>>()?;
    if units.is_empty()||units.len().checked_mul(SUB).is_none_or(|n|n>frames.len()){return Err("E_EVIDENCE: original acoustic support does not cover ordered state population".into());}
    Ok(Source{root,pcm,family,annotation:annotation.to_owned(),units,frames})
}
#[derive(Clone)]struct Model{mean:Vec<Feature>,variance:Vec<Feature>}
fn emissions(x:&[Feature],states:&[usize],m:&Model,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let count=x.len().checked_mul(states.len()).ok_or("E_LIMIT: acoustic emission extent")?;b.reserve(count as u64*8)?;
    b.reserve(states.len()as u64*(D as u64*8+8))?;b.charge(states.len()as u64*D as u64*30,c)?;
    let inverse=states.iter().map(|&j|m.variance[j].map(|v|1./v)).collect::<Vec<_>>();let determinant=states.iter().map(|&j|m.variance[j].iter().map(|v|v.ln()).sum::<f64>()).collect::<Vec<_>>();
    let mut out=Vec::with_capacity(count);for row in x{b.charge(states.len()as u64*D as u64*12,c)?;for (i,&j) in states.iter().enumerate(){out.push(-0.5*(determinant[i]+(0..D).map(|k|(row[k]-m.mean[j][k]).powi(2)*inverse[i][k]).sum::<f64>()));}}Ok(out)
}
struct Totals{sum:Vec<Feature>,square:Vec<Feature>,mass:Vec<f64>}
impl Totals{
    fn new(n:usize)->Self{Self{sum:vec![[0.;D];n],square:vec![[0.;D];n],mass:vec![0.;n]}}
    fn add(&mut self,j:usize,x:&Feature,w:f64){self.mass[j]+=w;for k in 0..D{self.sum[j][k]+=x[k]*w;self.square[j][k]+=x[k]*x[k]*w;}}
    fn model(self)->Model{let mut mean=self.sum;let mut variance=self.square;for j in 0..mean.len(){let n=self.mass[j];for k in 0..D{mean[j][k]/=n.max(1e-10);variance[j][k]=((variance[j][k]-n*mean[j][k]*mean[j][k]+12.)/(n+12.)).max(0.12);}}Model{mean,variance}}
}
fn states(row:&Source,ids:&BTreeMap<u64,usize>)->Result<Vec<usize>>{let mut out=Vec::new();for unit in &row.units{let id=ids.get(unit).ok_or("E_EVIDENCE: fit label inventory")?;out.extend([id*SUB,id*SUB+1]);}Ok(out)}
fn reestimate(fit:&[Source],ids:&BTreeMap<u64,usize>,prior:Option<&Model>,b:&mut Budget,c:&AtomicBool)->Result<Model>{
    b.with_live_scope(|b|{b.reserve(ids.len()as u64*SUB as u64*(D as u64*16+8))?;let mut total=Totals::new(ids.len()*SUB);
        for row in fit{let labels=states(row,ids)?;let n=labels.len();let t=row.frames.len();b.with_live_scope(|b|{
            if let Some(model)=prior{
                let e=emissions(&row.frames,&labels,model,b,c)?;let cells=e.len();b.reserve(cells as u64*8+n as u64*16)?;let mut forward=vec![f64::NEG_INFINITY;cells];forward[0]=e[0];
                for i in 1..t{b.charge(n as u64*40,c)?;for j in 0..n{let same=forward[(i-1)*n+j];let advance=if j>0{forward[(i-1)*n+j-1]}else{f64::NEG_INFINITY};forward[i*n+j]=e[i*n+j]+logsum(same,advance);}}
                let complete=forward[cells-1];if !complete.is_finite(){return Err("E_EVIDENCE: no valid weak ordered path".into());}let mut backward=vec![f64::NEG_INFINITY;n];backward[n-1]=0.;let mut next=backward.clone();
                for i in (0..t).rev(){b.charge(n as u64*(D as u64*8+50),c)?;for j in 0..n{let weight=(forward[i*n+j]+backward[j]-complete).exp().clamp(0.,1.);total.add(labels[j],&row.frames[i],weight);}
                    if i>0{for j in 0..n{let same=e[i*n+j]+backward[j];let advance=if j+1<n{e[i*n+j+1]+backward[j+1]}else{f64::NEG_INFINITY};next[j]=logsum(same,advance);}std::mem::swap(&mut backward,&mut next);}}
            }else{for(i,x)in row.frames.iter().enumerate(){b.charge(D as u64*8,c)?;let state=(i as u128*n as u128/t as u128)as usize;total.add(labels[state],x,1.);}}Ok(())})?;
        }Ok(total.model())
    })
}
fn blind(x:&[Feature],m:&Model,classes:&[u64],penalty:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<u64>>{b.with_live_scope(|b|{let ids=(0..classes.len()*SUB).collect::<Vec<_>>();let e=emissions(x,&ids,m,b,c)?;blind_scores(&e,x.len(),classes,penalty,b,c)})}
fn blind_scores(e:&[f64],frames:usize,classes:&[u64],penalty:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<u64>>{
    b.with_live_scope(|b|{let n=classes.len()*SUB;b.reserve(e.len()as u64*8+n as u64*24)?;
        let mut prior=vec![f64::NEG_INFINITY;n];for j in (0..n).step_by(SUB){prior[j]=e[j];}let mut next=prior.clone();let mut path=vec![0usize;e.len()];
        for i in 1..frames{b.charge(n as u64*22,c)?;let best=(SUB-1..n).step_by(SUB).max_by(|a,z|prior[*a].total_cmp(&prior[*z])).ok_or("E_MODEL: weak acoustic classes")?;
            for j in 0..n{let(from,value)=if j%SUB==0{(best,prior[best]-penalty)}else{(j-1,prior[j-1])};let old=prior[j];let (at,v)=if value>old{(from,value)}else{(j,old)};path[i*n+j]=at;next[j]=v+e[i*n+j];}std::mem::swap(&mut prior,&mut next);}
        let mut j=(SUB-1..n).step_by(SUB).max_by(|a,z|prior[*a].total_cmp(&prior[*z])).ok_or("E_MODEL: weak acoustic classes")?;if !prior[j].is_finite(){return Err("E_EVIDENCE: no complete blind acoustic path".into())}
        let mut out=Vec::new();for i in (1..frames).rev(){b.charge(4,c)?;let prev=path[i*n+j];if j%SUB==0&&prev%SUB==SUB-1{out.push(classes[j/SUB]);}j=prev;}out.push(classes[j/SUB]);out.reverse();Ok(out)
    })
}
fn errors(expected:&[u64],observed:&[u64],b:&mut Budget,c:&AtomicBool)->Result<usize>{b.with_live_scope(|b|{b.reserve((observed.len()as u64+1)*16)?;let mut d=(0..=observed.len()).collect::<Vec<_>>();let mut next=d.clone();for(i,a)in expected.iter().enumerate(){next[0]=i+1;for(j,z)in observed.iter().enumerate(){b.charge(12,c)?;next[j+1]=(next[j]+1).min(d[j+1]+1).min(d[j]+usize::from(a!=z));}std::mem::swap(&mut d,&mut next);}Ok(d[observed.len()])})}
#[derive(Clone,Copy,Default)]struct Quality{errors:usize,units:usize,exact:usize,words:usize}
impl Quality{fn value(self)->Value{json!({"edits":self.errors,"units":self.units,"exactUtterances":self.exact,"utterances":self.words,"unitErrorRate":self.errors as f64/self.units.max(1)as f64})}}
fn quality(roster:&[Source],m:&Model,net:Option<&context::Net>,classes:&[u64],penalty:f64,b:&mut Budget,c:&AtomicBool)->Result<Quality>{let mut q=Quality::default();for row in roster{let out=if let Some(net)=net{b.with_live_scope(|b|{let e=net.scores(&row.frames,b,c)?;blind_scores(&e,row.frames.len(),classes,penalty,b,c)})?}else{blind(&row.frames,m,classes,penalty,b,c)?};q.errors+=errors(&row.units,&out,b,c)?;q.units+=row.units.len();q.exact+=usize::from(row.units==out);q.words+=1;}Ok(q)}
fn normalize(frames:&mut[Feature],mean:&Feature,scale:&Feature){for x in frames{for k in 0..D{x[k]=(x[k]-mean[k])/scale[k];}}}
fn select(roster:&[Source],m:&Model,net:Option<&context::Net>,classes:&[u64],penalties:&[f64],b:&mut Budget,c:&AtomicBool)->Result<(f64,Quality)>{b.with_live_scope(|b|{b.reserve(penalties.len()as u64*64)?;let mut metrics=vec![Quality::default();penalties.len()];let states=(0..classes.len()*SUB).collect::<Vec<_>>();
    for row in roster{b.with_live_scope(|b|{let e=if let Some(net)=net{net.scores(&row.frames,b,c)?}else{emissions(&row.frames,&states,m,b,c)?};for (i,p) in penalties.iter().enumerate(){let out=blind_scores(&e,row.frames.len(),classes,*p,b,c)?;let q=&mut metrics[i];q.errors+=errors(&row.units,&out,b,c)?;q.units+=row.units.len();q.exact+=usize::from(row.units==out);q.words+=1;}Ok(())})?;}
    penalties.iter().copied().zip(metrics).min_by(|(_,a),(_,z)|a.errors.cmp(&z.errors).then(z.exact.cmp(&a.exact))).ok_or_else(||"E_MODEL: independent calibration penalties".into())})}
fn read_model(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<Model>{let m=rows(&v["mean"])?;let r=rows(&v["variance"])?;if m.is_empty()||m.len()!=r.len(){return Err("E_SHAPE: actual weak acoustic model".into())}b.reserve(m.len()as u64*D as u64*16)?;let mean=m.iter().map(feature).collect::<Result<Vec<_>>>()?;let variance=r.iter().map(feature).collect::<Result<Vec<_>>>()?;b.charge(m.len()as u64*D as u64*4,c)?;if variance.iter().flatten().any(|x|*x<=0.){return Err("E_NUMERIC: positive learned variance".into())}Ok(Model{mean,variance})}
fn penalties(v:&Value)->Result<Vec<f64>>{let p=rows(v)?.iter().map(finite).collect::<Result<Vec<_>>>()?;if p.is_empty()||p.iter().any(|x|*x<0.){return Err("E_MODEL: nonnegative acoustic transition calibration".into())}Ok(p)}
/// Independent source families, PCM and annotations are disjoint across fit,
/// calibration and final comparison. Final validation never chooses a model.
pub(super) fn fit(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{b.with_live_scope(|b|{
    let mut source_roots=BTreeSet::new();let mut pcm_roots=BTreeSet::new();let mut annotation_roots=BTreeSet::new();let mut families=BTreeMap::new();let mut rosters=Vec::new();
    for role in ["fit","calibration","validation"]{let mut roster=Vec::new();for row in rows(&input[role])?{let x=source(row,b,c)?;if !source_roots.insert(x.root.clone())||!pcm_roots.insert(x.pcm.clone())||!annotation_roots.insert(x.annotation.clone())||families.insert(x.family.clone(),role).is_some_and(|prior|prior!=role){return Err("E_EVIDENCE: weak acoustic source or family partition leakage".into());}roster.push(x);}if roster.is_empty(){return Err("E_EVIDENCE: missing independent weak acoustic cohort".into())}rosters.push(roster);}
    let classes=rosters[0].iter().flat_map(|x|x.units.iter().copied()).collect::<BTreeSet<_>>().into_iter().collect::<Vec<_>>();let ids=classes.iter().enumerate().map(|(i,x)|(*x,i)).collect::<BTreeMap<_,_>>();
    let n=rosters[0].iter().map(|x|x.frames.len()).sum::<usize>();let mut mean=[0.;D];let mut scale=[0.;D];for row in &rosters[0]{for f in &row.frames{b.charge(D as u64*4,c)?;for k in 0..D{mean[k]+=f[k]/n as f64;}}}for row in &rosters[0]{for f in &row.frames{b.charge(D as u64*6,c)?;for k in 0..D{scale[k]+=(f[k]-mean[k]).powi(2)/n as f64;}}}for v in &mut scale{*v=v.sqrt()+0.001;}
    for roster in &mut rosters{for row in roster{b.charge(row.frames.len()as u64*D as u64*4,c)?;normalize(&mut row.frames,&mean,&scale);}}
    b.reserve((classes.len()as u64).checked_mul(SUB as u64*D as u64*8*8).ok_or("E_LIMIT: retained acoustic model candidates")?)?;
    let baseline=reestimate(&rosters[0],&ids,None,b,c)?;let mut current=baseline.clone();let iterations=uint(&input["iterations"])?;if iterations==0{return Err("E_MODEL: actual requested weak acoustic training iterations".into());}for _ in 0..iterations{current=reestimate(&rosters[0],&ids,Some(&current),b,c)?;}
    let p=penalties(&input["calibrationPenalties"])?;let(base_pen,base_cal)=select(&rosters[1],&baseline,None,&classes,&p,b,c)?;let(gaussian_pen,gaussian_cal)=select(&rosters[1],&current,None,&classes,&p,b,c)?;
    let net=input.get("contextualLearning").map(|cfg|context::train(&rosters[0],&ids,&current,cfg,b,c)).transpose()?;
    let contextual_cal=net.as_ref().map(|net|{let p=penalties(&input["contextualPenalties"])?;select(&rosters[1],&current,Some(net),&classes,&p,b,c)}).transpose()?;
    let selected=contextual_cal.is_some_and(|(_,q)|q.errors<gaussian_cal.errors||(q.errors==gaussian_cal.errors&&q.exact>gaussian_cal.exact));let(next_pen,next_cal)=if selected{contextual_cal.unwrap()}else{(gaussian_pen,gaussian_cal)};let selected_net=if selected{net.as_ref()}else{None};
    let base=quality(&rosters[2],&baseline,None,&classes,base_pen,b,c)?;let gaussian_held=quality(&rosters[2],&current,None,&classes,gaussian_pen,b,c)?;let after=if selected{quality(&rosters[2],&current,selected_net,&classes,next_pen,b,c)?}else{gaussian_held};
    let model=json!({"policy":POLICY,"classes":classes,"featureMean":mean.as_slice(),"featureScale":scale.as_slice(),"mean":current.mean.iter().map(|x|x.as_slice()).collect::<Vec<_>>(),"variance":current.variance.iter().map(|x|x.as_slice()).collect::<Vec<_>>(),"transitionPenalty":next_pen,"contextual":selected_net.map(context::Net::value)});
    Ok(json!({"policy":POLICY,"model":model,"modelDigest":crate::operative::digest("weak-ordered-acoustic-model",&model)?,"sourceCohorts":rosters.iter().map(Vec::len).collect::<Vec<_>>(),"iterations":iterations,"baselineCalibration":base_cal.value(),"candidateCalibration":next_cal.value(),"baselineValidation":base.value(),"candidateValidation":after.value(),"gaussianValidation":gaussian_held.value(),"gaussianCalibration":gaussian_cal.value(),"contextualCalibration":contextual_cal.map(|(_,q)|q.value()),"contextualSelectedFromCalibration":selected,"contextualHeldNonRegressionAgainstGaussian":if selected{Some(after.errors<=gaussian_held.errors&&after.exact>=gaussian_held.exact)}else{None},"observedHeldImprovement":after.errors<base.errors,"claimsRegionalGroundTruth":false,"newModelAdmitted":false,"voiceIdentityEstablished":false,"voiceSynthesisVerified":false}))
})}
pub(super) fn observe(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{b.with_live_scope(|b|{
    let model=&input["model"];if model["policy"]!=POLICY||input["modelDigest"]!=crate::operative::digest("weak-ordered-acoustic-model",model)?{return Err("E_INTEGRITY: exact experimental weak acoustic model".into())}
    let (_,_,mut frames)=projection(&input["projection"],b,c)?;let mean=feature(&model["featureMean"])?;let scale=feature(&model["featureScale"])?;if scale.iter().any(|v|*v<=0.){return Err("E_MODEL: positive fitted feature scale".into())}
    let classes=rows(&model["classes"])?.iter().map(|v|v.as_u64().filter(|x|*x>0).ok_or("E_TYPE: actual learned acoustic class")).collect::<std::result::Result<Vec<_>,_>>()?;if classes.is_empty()||classes.windows(2).any(|p|p[0]>=p[1]){return Err("E_MODEL: exact learned class inventory".into())}
    let m=read_model(model,b,c)?;if m.mean.len()!=classes.len()*SUB{return Err("E_SHAPE: weak acoustic classes".into())}let penalty=finite(&model["transitionPenalty"])?;if penalty<0.{return Err("E_RANGE: acoustic transition penalty".into());}
    b.charge(frames.len()as u64*D as u64*4,c)?;normalize(&mut frames,&mean,&scale);
    let out=if model.get("contextual").is_some_and(|v|!v.is_null()){let net=context::Net::read(&model["contextual"],b,c)?;if net.output()!=classes.len()*SUB{return Err("E_SHAPE: contextual acoustic class roster".into())}let e=net.scores(&frames,b,c)?;blind_scores(&e,frames.len(),&classes,penalty,b,c)?}else{blind(&frames,&m,&classes,penalty,b,c)?};
    Ok(json!({"policy":POLICY,"state":"experimental-weak-ordered-acoustic-observation","orderedUnits":out,"usesTargetSequence":false,"regionalGroundTruth":false,"newModelAdmitted":false}))
})}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn ordered_soft_posterior_uses_exact_sequence_without_observed_region_claim()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(16<<20,100_000_000);let unit=|x:f64|[x;D];let mut ids=BTreeMap::new();ids.insert(5,0);ids.insert(8,1);
        let make=|a:bool|Source{root:"a".repeat(64),pcm:"b".repeat(64),family:"c".repeat(64),annotation:"d".repeat(64),units:if a{vec![5,8]}else{vec![8,5]},frames:if a{vec![unit(-1.),unit(-0.8),unit(-1.1),unit(1.0),unit(0.9),unit(1.2),unit(1.1)]}else{vec![unit(1.),unit(1.1),unit(0.9),unit(-1.),unit(-0.9),unit(-1.2)]}};
        let fit=vec![make(true),make(false)];let first=reestimate(&fit,&ids,None,&mut b,&c)?;let learned=reestimate(&fit,&ids,Some(&first),&mut b,&c)?;assert_eq!(blind(&make(true).frames,&learned,&[5,8],10.,&mut b,&c)?,vec![5,8]);assert_eq!(blind(&make(false).frames,&learned,&[5,8],10.,&mut b,&c)?,vec![8,5]);
        let n=context::train(&fit,&ids,&learned,&json!({"hiddenWidth":8,"epochs":3,"learningRate":0.002,"seed":7}),&mut b,&c)?;let stored=n.value();let reopened=context::Net::read(&stored,&mut b,&c)?;let a=n.scores(&make(true).frames,&mut b,&c)?;assert_eq!(a,reopened.scores(&make(true).frames,&mut b,&c)?);assert!(a.iter().all(|v|v.is_finite()));Ok(())
    }
    #[test]fn projection_and_independent_source_fences_preserve_uncertainty()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(8<<20,100_000_000);let audio=(0..3200).map(|i|0.2*(i as f64*0.14).sin()).collect::<Vec<_>>();let q=json!({"sourceRoot":"a".repeat(64),"sampleRate":16000,"audio":{"shape":[1,1,audio.len()],"values":audio}});
        let p=project(&q,&mut b,&c)?;assert_eq!(p["sourceTimingLabelsProvided"],false);assert!(p["evidence"]["features"].as_array().unwrap().len()>3);let units=json!([5,8]);let row=json!({"projection":p,"familyRoot":"b".repeat(64),"annotationRoot":"c".repeat(64),"annotationKind":"independent-source-unit-order","orderedUnits":units,"orderedUnitsDigest":crate::operative::digest("weak-ordered-acoustic-units",&units)?});
        assert!(source(&row,&mut b,&c).is_ok());let mut tampered=row.clone();tampered["orderedUnits"]=json!([8,5]);assert!(source(&tampered,&mut b,&c).is_err());let request=json!({"fit":[row],"calibration":[row],"validation":[row],"iterations":1,"calibrationPenalties":[20]});assert!(fit(&request,&mut b,&c).is_err());let mut low=Budget::new(1024,100_000_000);assert!(project(&q,&mut low,&c).is_err());Ok(())
    }
    #[test]#[ignore="requires separately authorized local open original audio roster"]fn real_open_whole_reading_training_and_blind_fresh_observation()->Result<()>{
        let root=std::path::PathBuf::from(std::env::var("NEXUS_ORDINARY_OPEN_VOICE_ROOT")?);let roster:Value=serde_json::from_slice(&std::fs::read(root.join("native-roster.json"))?)?;
        let c=AtomicBool::new(false);let mut b=Budget::new(2<<30,800_000_000_000);let mut cohorts=[Vec::new(),Vec::new(),Vec::new()];let mut classes=BTreeMap::new();
        for row in rows(&roster)?{for unit in rows(&row["units"])?{let key=unit.as_str().ok_or("E_TYPE: actual author reading")?.to_owned();if !classes.contains_key(&key){let i=classes.len()as u64+1;classes.insert(key,i);}}}
        for (i,row)in rows(&roster)?.iter().enumerate(){let file=row["pcmFile"].as_str().ok_or("E_TYPE: decoded original")?;let bytes=std::fs::read(root.join("native").join(file))?;if let Some(pin)=row["decodedPcmSha256"].as_str(){use sha2::{Digest,Sha256};assert_eq!(format!("{:x}",Sha256::digest(&bytes)),pin);}let audio=bytes.chunks_exact(2).map(|p|i16::from_le_bytes([p[0],p[1]])as f64/32768.).collect::<Vec<_>>();let input=json!({"sourceRoot":row["sourceRoot"],"sampleRate":16000,"audio":{"shape":[1,1,audio.len()],"values":audio}});let projection=project(&input,&mut b,&c)?;let units=json!(rows(&row["units"])?.iter().map(|s|classes[s.as_str().unwrap()]).collect::<Vec<_>>());let sample=json!({"projection":projection,"familyRoot":row["familyRoot"],"annotationRoot":row["annotationRoot"],"annotationKind":"independent-source-unit-order","orderedUnits":units,"orderedUnitsDigest":crate::operative::digest("weak-ordered-acoustic-units",&units)?});let role=match row["role"].as_str(){Some("fit")=>0,Some("calibration")=>1,Some("validation")=>2,_=>return Err("E_SCOPE: exact source role".into())};cohorts[role].push(sample);if i%200==0{println!("projected actual original {i}");}}
        let mut request=json!({"fit":cohorts[0],"calibration":cohorts[1],"validation":cohorts[2],"iterations":7,"calibrationPenalties":[20,40,60,80,100]});if std::env::var("NEXUS_ORDINARY_OPEN_VOICE_CONTEXT").is_ok(){request["contextualLearning"]=json!({"hiddenWidth":96,"epochs":15,"learningRate":0.002,"seed":20270102});request["contextualPenalties"]=json!([4,8,12,16,20,24]);}
        let result=fit(&request,&mut b,&c)?;println!("native weak source fit result {}",json!({"cohorts":result["sourceCohorts"],"baseline":result["baselineValidation"],"candidate":result["candidateValidation"],"baselineCal":result["baselineCalibration"],"candidateCal":result["candidateCalibration"],"gaussianHeld":result["gaussianValidation"],"contextualCal":result["contextualCalibration"],"contextualSelected":result["contextualSelectedFromCalibration"],"improved":result["observedHeldImprovement"],"work":b.work,"peak":b.peak_bytes}));assert_eq!(result["newModelAdmitted"],false);assert_eq!(result["claimsRegionalGroundTruth"],false);assert_eq!(result["observedHeldImprovement"],true);
        if request.get("contextualLearning").is_some(){assert_eq!(result["contextualSelectedFromCalibration"],true);assert_eq!(result["contextualHeldNonRegressionAgainstGaussian"],true);}
        let mut errors_total=0;let mut exact=0;let mut units_total=0;for row in rows(&request["validation"])?{let query=json!({"projection":row["projection"],"model":result["model"],"modelDigest":result["modelDigest"]});let blind=observe(&query,&mut b,&c)?;let mut wrong=query.clone();wrong["orderedUnits"]=json!([999999]);assert_eq!(blind,observe(&wrong,&mut b,&c)?);let actual=rows(&row["orderedUnits"])?.iter().map(|v|v.as_u64().unwrap()).collect::<Vec<_>>();let got=rows(&blind["orderedUnits"])?.iter().map(|v|v.as_u64().unwrap()).collect::<Vec<_>>();units_total+=actual.len();exact+=usize::from(actual==got);errors_total+=errors(&actual,&got,&mut b,&c)?;}
        assert_eq!(errors_total as u64,result["candidateValidation"]["edits"].as_u64().unwrap());assert_eq!(exact as u64,result["candidateValidation"]["exactUtterances"].as_u64().unwrap());println!("blind reopen {errors_total}/{units_total}, exact={exact}, misleading labels invariant; work {}",b.work);Ok(())
    }
}
