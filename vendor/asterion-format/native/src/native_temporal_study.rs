//! E08 temporal self-supervision on ordinary exact authenticated frame
//! witnesses retained by Core. Learn only an unseen midpoint's numerical
//! feature interpolation residual, never a subject/class/personality label.
//! Distinct exact source SHA groups form the held cohort; near-copy/content
//! independence and semantic calibration are deliberately not asserted.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

const D:usize=3;
const SCHEMA:&str="asterion.e08-temporal-residual-moments/1";
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: temporal study".into())}
fn digest(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))).ok_or_else(||"E_BINDING: exact temporal source digest".into())}
fn seconds(v:&Value)->Result<f64>{
    let n=v["numerator"].as_i64().ok_or("E_CLOCK: temporal presentation numerator")?;
    let d=v["denominator"].as_u64().filter(|d|*d>0).ok_or("E_CLOCK: temporal presentation denominator")?;
    Ok(n as f64/d as f64)
}
fn witness(v:&Value)->Result<&Value>{
    let w=&v["frameWitness"];
    if w["schema"]!="asterion.authenticated-video-frame/1"||w["completeSelectedFrameCoverage"]!=true||
        w["completeOriginalClockObserved"]!=true||w["wholeVideoCoverage"]!=false||
        w["identityClaim"]!=false||w["deletionAuthority"]!=false||v["semanticSceneAcceptance"]!=false||
        v["featureProjection"]!="mean-of-actual-uncalibrated-region-features/1"{
        return Err("E_EVIDENCE: exact scoped uncalibrated frame required".into());
    }
    digest(&w["originalSha256"])?;digest(&w["frameClockDigest"])?;digest(&w["frameRasterSha256"])?;
    if w["ordinal"].as_u64().zip(w["frameCount"].as_u64()).is_none_or(|(n,count)|n>=count){
        return Err("E_CLOCK: actual displayed frame ordinal".into());
    }
    Ok(w)
}
fn vector(v:&Value)->Result<&Vec<Value>>{v["pooledFeatureMean"].as_array().filter(|a|!a.is_empty()).ok_or_else(||"E_SHAPE: temporal feature vector".into())}
fn relative(a:f64,z:f64,delta:&mut f64,norm:&mut f64){
    let scale=a.abs().max(z.abs()).max(1e-12);
    let(x,y)=(a/scale,z/scale);*delta+=(x-y)*(x-y);*norm+=x*x+y*y;
}
fn distance(delta:f64,norm:f64)->f64{(delta/norm.max(1e-12)).sqrt().clamp(0.,2.)/2.}
fn array<const N:usize>(v:&Value)->Result<[f64;N]>{
    let a=v.as_array().filter(|a|a.len()==N).ok_or("E_SHAPE: temporal sufficient moments")?;
    let mut result=[0.;N];for(i,x)in a.iter().enumerate(){result[i]=number(x)?;}Ok(result)
}
#[derive(Clone,Default)]
struct Moments{n:u64,gram:[f64;9],cross:[f64;3],yy:f64,baseline:f64}
impl Moments{
    fn read(v:&Value)->Result<Self>{
        if v["schema"]!=SCHEMA{return Err("E_EVIDENCE: temporal residual moment schema".into());}
        let n=v["n"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: actual temporal observation count")?;
        let m=Self{n,gram:array(&v["gram"])?,cross:array(&v["cross"])?,yy:number(&v["yy"])?,baseline:number(&v["baselineSquared"])?};
        let epsilon=(n as f64).max(1.)*1e-9;
        if (m.gram[0]-n as f64).abs()>epsilon||m.yy<0.||m.baseline<0.||m.yy>n as f64+epsilon||
            m.baseline>n as f64+epsilon||m.gram.iter().chain(m.cross.iter()).any(|x|*x<0.||*x>n as f64+epsilon){
            return Err("E_NUMERIC: invalid temporal sufficient moments".into());
        }
        for i in 0..D{for j in 0..D{if (m.gram[i*D+j]-m.gram[j*D+i]).abs()>epsilon{return Err("E_NUMERIC: nonsymmetric temporal moments".into());}}}
        Ok(m)
    }
    fn add(&mut self,x:[f64;D],y:f64)->Result<()>{
        self.n=self.n.checked_add(1).ok_or("E_LIMIT: temporal sample count")?;
        for i in 0..D{self.cross[i]+=x[i]*y;for j in 0..D{self.gram[i*D+j]+=x[i]*x[j];}}
        self.yy+=y*y;self.baseline+=(x[2]-y)*(x[2]-y);
        Ok(())
    }
    fn mse(&self,beta:[f64;D])->Result<f64>{
        let mut err=self.yy;
        for i in 0..D{err-=2.*beta[i]*self.cross[i];for j in 0..D{err+=beta[i]*self.gram[i*D+j]*beta[j];}}
        if !err.is_finite()||err< -(self.n as f64)*1e-8{return Err("E_NUMERIC: invalid held residual objective".into());}
        Ok(err.max(0.)/self.n as f64)
    }
}
/// One observed interior frame predicts the *numerical* residual of
/// time-linear interpolation of its actual endpoint latents. Relative
/// channel scaling is identical to the existing endpoint-change measure.
pub(crate) fn observe(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let producer=digest(&q["edition"])?;
    let (a,m,z)=(&q["left"],&q["middle"],&q["right"]);
    let (aw,mw,zw)=(witness(a)?,witness(m)?,witness(z)?);
    for key in ["originalSha256","originalBytes","track","frameCount","frameClockDigest","extent","decoder"]{
        if aw[key]!=mw[key]||aw[key]!=zw[key]{return Err("E_BINDING: one exact native video clock per temporal triple".into());}
    }
    let sha=digest(&aw["originalSha256"])?;
    let (i,j,k)=(aw["ordinal"].as_u64().unwrap(),mw["ordinal"].as_u64().unwrap(),zw["ordinal"].as_u64().unwrap());
    let (ta,tm,tz)=(seconds(&aw["presentationTime"])?,seconds(&mw["presentationTime"])?,seconds(&zw["presentationTime"])?);
    if !(i<j&&j<k&&ta<tm&&tm<tz){return Err("E_CLOCK: actual interior temporal observation".into());}
    let span=tz-ta;let alpha=(tm-ta)/span;
    let (av,mv,zv)=(vector(a)?,vector(m)?,vector(z)?);
    if av.len()!=mv.len()||mv.len()!=zv.len(){return Err("E_SHAPE: same acquired temporal feature topology".into());}
    b.charge((av.len()as u64).checked_mul(48).ok_or("E_LIMIT: temporal study work")?,c)?;
    let(mut d,mut n,mut r,mut rn)=(0.,0.,0.,0.);
    for ((a,m),z) in av.iter().zip(mv).zip(zv){
        let(a,m,z)=(number(a)?,number(m)?,number(z)?);
        relative(a,z,&mut d,&mut n);
        // Form interpolation without overflowing on valid finite f64.
        relative(a*(1.-alpha)+z*alpha,m,&mut r,&mut rn);
    }
    let endpoint=if aw["frameRasterSha256"]==zw["frameRasterSha256"]{0.}else{distance(d,n)};
    let residual=distance(r,rn);
    let duration=span.ln_1p();let x=[1.,duration/(1.+duration),endpoint];
    let mut moments=if q["prior"].is_null(){Moments::default()}else{
        let prior=&q["prior"];
        if prior["originalSha256"]!=sha||prior["edition"]!=producer||prior["frameClockDigest"]!=aw["frameClockDigest"]||
            prior["track"]!=aw["track"]||prior["dimension"]!=av.len(){
            return Err("E_STALE: exact temporal study moments".into());
        }Moments::read(prior)?
    };
    moments.add(x,residual)?;
    Ok(json!({"schema":SCHEMA,"edition":producer,"originalSha256":sha,"frameClockDigest":aw["frameClockDigest"],
        "track":aw["track"],"dimension":av.len(),"n":moments.n,"gram":moments.gram,"cross":moments.cross,"yy":moments.yy,
        "baselineSquared":moments.baseline,"semanticCalibration":false,"canonicalWrite":false}))
}
fn solve(mut a:[[f64;D+1];D])->Result<[f64;D]>{
    for i in 0..D{
        let pivot=(i..D).max_by(|&x,&y|a[x][i].abs().total_cmp(&a[y][i].abs())).unwrap();
        a.swap(i,pivot);let v=a[i][i];if !v.is_finite()||v.abs()<1e-12{return Err("E_NUMERIC: temporal residual fit".into());}
        for j in i..=D{a[i][j]/=v;}
        for k in 0..D{if k==i{continue;}let z=a[k][i];for j in i..=D{let value=a[i][j];a[k][j]-=z*value;}}
    }
    let beta:[f64;D]=std::array::from_fn(|i|a[i][D]);
    if beta.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: temporal residual coefficients".into());}Ok(beta)
}
/// Family pins are retained verified publication/source provenance, not
/// model features. Connect transitive overlaps before assigning study or
/// held roles, and keep only a deterministic independently observed source
/// per family. Unknown re-encodings are still explicitly unqualified.
fn family_pins(v:&Value,sha:&str,b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<String>>{
    let mut pins=BTreeSet::from([sha.to_owned()]);b.reserve(128)?;
    if !v.is_null(){
        let rows=v.as_array().ok_or("E_BINDING: known temporal source family pins")?;
        for row in rows{
            b.charge(1,c)?;let pin=digest(row)?;
            if pins.insert(pin.to_owned()){b.reserve(128)?;}
        }
    }
    Ok(pins)
}
fn root(parent:&mut [usize],mut i:usize)->usize{
    while parent[i]!=i{let next=parent[i];parent[i]=parent[next];i=next;}i
}
fn connect(parent:&mut [usize],a:usize,z:usize){
    let(a,z)=(root(parent,a),root(parent,z));if a!=z{parent[a.max(z)]=a.min(z);}
}
/// Fit on distinct known publication/source families, including exact SHA
/// groups where the authenticated catalogue provides no further relation.
pub(crate) fn fit(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let producer=digest(&q["edition"])?;
    let target=digest(&q["targetOriginalSha256"])?;
    let rows=q["sources"].as_array().ok_or("E_TYPE: actual temporal source moments")?;
    b.reserve((rows.len()as u64).checked_mul(512).ok_or("E_LIMIT: temporal source cohort")?)?;
    let family_pins_provided=q["targetSourceFamilyPins"].is_array()&&rows.iter().all(|row|row["sourceFamilyPins"].is_array());
    let target_pins=family_pins(&q["targetSourceFamilyPins"],target,b,c)?;
    let mut seen=BTreeSet::new();let mut width=None;
    let mut records=Vec::new();let mut parent=(0..=rows.len()).collect::<Vec<_>>();
    let mut incidence=BTreeMap::<String,usize>::new();
    for pin in &target_pins{incidence.insert(pin.clone(),rows.len());}
    for (i,row) in rows.iter().enumerate(){
        b.charge(96,c)?;
        let sha=digest(&row["originalSha256"])?;
        if sha==target||!seen.insert(sha)||row["edition"]!=producer||row["semanticCalibration"]!=false||row["canonicalWrite"]!=false{
            return Err("E_BINDING: distinct exact source temporal cohort".into());
        }
        let d=row["dimension"].as_u64().filter(|d|*d>0).ok_or("E_SHAPE: actual temporal feature width")?;
        if width.replace(d).is_some_and(|old|old!=d){return Err("E_SHAPE: same temporal feature topology".into());}
        let m=Moments::read(row)?;
        let pins=family_pins(&row["sourceFamilyPins"],sha,b,c)?;
        for pin in &pins{
            b.charge(8,c)?;
            if let Some(old)=incidence.get(pin){connect(&mut parent,i,*old);}
            else{b.reserve(128)?;incidence.insert(pin.clone(),i);}
        }
        records.push((sha,m,pins));
    }
    let target_root=root(&mut parent,rows.len());
    let mut families=BTreeMap::<usize,(String,usize)>::new();let mut excluded=0usize;
    for (i,(sha,_,pins)) in records.iter().enumerate(){
        b.charge(pins.len()as u64+4,c)?;let group=root(&mut parent,i);
        if group==target_root{excluded+=1;continue;}
        let key=pins.first().ok_or("E_EVIDENCE: temporal group without exact source")?;
        if let Some((group_key,rep))=families.get_mut(&group){
            if key.as_str()<group_key.as_str(){group_key.clone_from(key);}
            if *sha<records[*rep].0{*rep=i;}
        }else{b.reserve(192)?;families.insert(group,(key.clone(),i));}
    }
    let alias_excluded=records.len().saturating_sub(excluded).saturating_sub(families.len());
    let mut fitted=Vec::new();let mut held=Vec::new();
    for (key,i) in families.into_values(){
        let m=&records[i].1;
        let slot=u8::from_str_radix(&key[..2],16)?%4;
        if slot==0{held.push(m);}else{fitted.push(m);}
    }
    // A real held population, not a single lucky in-sample observation.
    if fitted.len()<2||held.len()<2{return Ok(json!({"schema":"asterion.e08-temporal-residual-fit/1","edition":producer,
        "state":"insufficient-distinct-source-cohorts","fitSources":fitted.len(),"heldSources":held.len(),"acceptedForSampling":false,
        "knownPublicationFamilySeparate":family_pins_provided,"knownAliasSourcesExcluded":alias_excluded,"targetFamilySourcesExcluded":excluded,
        "semanticCalibration":false,"nearAliasIndependenceEstablished":false,"canonicalWrite":false}));}
    let mut a=[[0.;D+1];D];
    for m in &fitted{b.charge(32,c)?;let w=1./(m.n as f64*fitted.len()as f64);
        for i in 0..D{for j in 0..D{a[i][j]+=w*m.gram[i*D+j];}a[i][D]+=w*m.cross[i];}}
    // Stabilize nearly collinear duration/change axes, preserving intercept.
    for i in 1..D{a[i][i]+=1e-4;}
    let beta=solve(a)?;
    let(mut error,mut baseline,mut improved,mut regressed)=(0.,0.,0usize,0usize);
    for m in &held{b.charge(32,c)?;let e=m.mse(beta)?;let old=m.baseline/m.n as f64;error+=e;baseline+=old;
        if e+1e-9<old{improved+=1;}else if e>old+1e-9{regressed+=1;}}
    error/=held.len()as f64;baseline/=held.len()as f64;
    let accepted=error+1e-9<baseline&&improved>0&&regressed==0;
    Ok(json!({"schema":"asterion.e08-temporal-residual-fit/1","edition":producer,"targetOriginalSha256":target,
        "state":if accepted{"held-exact-source-residual-improvement"}else{"held-exact-source-no-improvement"},
        "coefficients":if accepted{json!(beta)}else{Value::Null},"fitSources":fitted.len(),"heldSources":held.len(),
        "heldImprovedSources":improved,"heldRegressedSources":regressed,"heldResidualMse":error,"heldEndpointBaselineMse":baseline,
        "knownPublicationFamilySeparate":family_pins_provided,"knownAliasSourcesExcluded":alias_excluded,"targetFamilySourcesExcluded":excluded,
        "acceptedForSampling":accepted,"semanticCalibration":false,"nearAliasIndependenceEstablished":false,"canonicalWrite":false}))
}

// Whole-original explicit owner Junk labels are never copied to individual
// frames. This is a source-held experiment over authenticated *visual
// studies*, not an audio/semantic whole-video classifier.
const JUNK_N:usize=8;
const JUNK_AUDIO_N:usize=26;
const JUNK_MOTION_N:usize=12;
const JUNK_AUDIO_MOTION_N:usize=30;
fn junk_audio<const N:usize>()->bool{N==JUNK_AUDIO_N||N==JUNK_AUDIO_MOTION_N}
fn junk_motion<const N:usize>()->bool{N==JUNK_MOTION_N||N==JUNK_AUDIO_MOTION_N}
fn junk_features<const N:usize>(row:&Value,edition:&str,b:&mut Budget,c:&AtomicBool)->Result<([f64;N],Vec<String>)>{
    let sha=digest(&row["originalSha256"])?;
        let summary=&row["summary"];let identity=&summary["identity"];let physical=&summary["physicalObservations"];
        let scope=&identity["trackScope"];
        if scope["schema"]!="nexus.exact-video-track-census/1"||scope["originalSha256"]!=sha||
            scope["audioTracks"]!=(if junk_audio::<N>(){1}else{0})||scope["videoTracks"]!=1||scope["otherTracks"]!=0||scope["selectedTrack"]!=identity["track"]||
            identity["samplingPolicy"]!="adaptive-presentation-clock-latent-change/2"{
            return Err("E_EVIDENCE: exact compatible video/audio track scope required".into());
        }
        if identity["producer"]!=edition||identity["originalSha256"]!=sha||summary["completeSamplePolicy"]!=true||
            summary["wholeVideoClassification"]!=false||physical["audioObserved"]!=false||physical["junkClassification"]!=false{
            return Err("E_EVIDENCE: compatible completed visual study only".into());
        }
        let count=identity["frameCount"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: source frame count")?;
        let n=summary["observedFrameCount"].as_u64().filter(|n|*n>=count.min(3)&&*n<=count).ok_or("E_CLOCK: sampled coverage")?;
        if physical["observedFrameCount"]!=n||physical["physicallyMeasuredFrameCount"]!=n{return Err("E_EVIDENCE: all sampled frames require physical observations".into());}
        let fraction=|name:&str|->Result<f64>{Ok(physical[name].as_u64().filter(|v|*v<=n).ok_or("E_EVIDENCE: physical counts")? as f64/n as f64)};
        let a=&row["first"];let z=&row["last"];let aw=witness(a)?;let zw=witness(z)?;
        for w in [aw,zw]{if w["originalSha256"]!=sha||w["frameClockDigest"]!=identity["frameClockDigest"]||
            w["track"]!=identity["track"]||w["frameCount"]!=count{return Err("E_BINDING: exact source endpoints".into());}}
        if aw["ordinal"]!=0||zw["ordinal"]!=count-1{return Err("E_CLOCK: actual source endpoint coverage".into());}
        let av=vector(a)?;let zv=vector(z)?;if av.len()!=zv.len(){return Err("E_SHAPE: video study endpoint features".into());}
        b.charge((av.len()as u64).checked_mul(16).ok_or("E_LIMIT: endpoint work")?,c)?;
        let(mut d,mut norm)=(0.,0.);for (u,v) in av.iter().zip(zv){relative(number(u)?,number(v)?,&mut d,&mut norm);}
        let span=(seconds(&zw["presentationTime"])?-seconds(&aw["presentationTime"])?).max(0.).ln_1p();
        let gap=number(&summary["largestObservedEndpointGapSeconds"])?;if gap<0.||gap>12.0{return Err("E_CLOCK: endpoint gap".into());}
        let span_gap=gap.ln_1p();
        let mut x=[0.;N];
        x[..JUNK_N].copy_from_slice(&[1.,fraction("uniformObservedFrameCount")?,fraction("nearBlackObservedFrameCount")?,
            fraction("distinctObservedRasterCount")?,distance(d,norm),span/(1.+span),n as f64/count as f64,span_gap/(1.+span_gap)]);
        if junk_audio::<N>(){
            let audio=&identity["audioStudy"];
            if audio["schema"]!="nexus.exact-video-acoustic-study/1"||audio["originalSha256"]!=sha||
                audio["originalBytes"]!=identity["originalBytes"]||audio["track"]!=scope["selectedAudioTrack"]||
                audio["continuousDecodedClock"]!=true||audio["inputAndOutputEos"]!=true||
                audio["declaredDurationAgreement"]!=true||audio["coversObservedVideoClock"]!=true||
                audio["waveformRetained"]!=false||audio["semanticSpeechClaim"]!=false||audio["junkClassification"]!=false{
                return Err("E_EVIDENCE: complete compatible audio clock and physical aggregate required".into());
            }
            if audio["frames"].as_u64().is_none_or(|n|n==0)||audio["sampleRate"].as_u64().is_none_or(|n|n==0)||
                audio["decodedEndPtsUs"].as_i64().zip(audio["decodedStartPtsUs"].as_i64()).is_none_or(|(z,a)|z<=a){
                return Err("E_CLOCK: nonempty exact decoded sound extent".into());
            }
            for (i,key) in ["rms","peak","zeroCrossingFraction"].iter().enumerate(){x[JUNK_N+i]=number(&audio[*key])?;}
            let texture:[f64;15]=array(&audio["texture"])?;
            x[JUNK_N+3..JUNK_AUDIO_N].copy_from_slice(&texture);
            if x[JUNK_N..JUNK_AUDIO_N].iter().any(|v|!v.is_finite()||*v<0.||*v>1.){
                return Err("E_NUMERIC: compact acoustic summary".into());
            }
        }
        if junk_motion::<N>(){
            // Every value describes change only between actual observed
            // frame pairs. No attempt is made to invent the unseen path.
            let m=&summary["observedMotion"];
            if m["schema"]!="nexus.e08-observed-temporal-change/1"||m["study"]!=row["study"]||
                m["originalSha256"]!=sha||m["frameClockDigest"]!=identity["frameClockDigest"]||
                m["track"]!=identity["track"]||m["observedFrameCount"]!=n||n<2||
                m["observedIntervalCount"]!=n-1||m["allSampleIntervalsRepresented"]!=true||
                m["unobservedInteriorInferred"]!=false||m["wholeVideoClassification"]!=false||m["canonicalWrite"]!=false{
                return Err("E_EVIDENCE: complete observed temporal interval evidence".into());
            }
            let actual_span=seconds(&zw["presentationTime"])?-seconds(&aw["presentationTime"])?;
            let measured=number(&m["observedSpanSeconds"])?;
            if actual_span<=0.||measured<=0.||(actual_span-measured).abs()>1e-6f64.max(actual_span*1e-8){
                return Err("E_CLOCK: observed temporal interval span".into());
            }
            let extra:[f64;4]=[number(&m["weightedMeanChange"])?,number(&m["weightedRmsChange"])?,
                number(&m["maximumChange"])?,number(&m["boundedObservedChangeRate"])?];
            if extra.iter().any(|v|!v.is_finite()||*v<0.||*v>1.)||
                extra[0]>extra[1]+1e-8||extra[1]>extra[2]+1e-8{
                return Err("E_NUMERIC: observed temporal change aggregate".into());
            }
            x[N-4..].copy_from_slice(&extra);
        }
    let mut anchors=Vec::new();
    for w in [aw,zw]{if w["physicalObservations"]["uniformRgba"]==false{anchors.push(digest(&w["frameRasterSha256"])?.to_owned());}}
    Ok((x,anchors))
}
fn wilson_lower(success:usize,total:usize)->f64{
    if total==0{return 0.;}
    let n=total as f64;let p=success as f64/n;let z=1.96;let z2=z*z;
    (p+z2/(2.*n)-z*((p*(1.-p)+z2/(4.*n))/n).sqrt())/(1.+z2/n)
}
pub(crate) fn junk_fit(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let audio=match q["profile"].as_str(){
        Some("audio-visual")=>true,Some("silent")|None=>false,
        _=>return Err("E_TYPE: separate video Junk study profile".into()),
    };
    let mut baseline=if audio{junk_fit_profile::<JUNK_AUDIO_N>(q,false,b,c)?}else{junk_fit_profile::<JUNK_N>(q,false,b,c)?};
    if q["observedMotionAblation"]!=true{return Ok(baseline);}
    baseline["observedMotionAblation"]=json!({"state":"not-admitted-on-common-cohort","selected":false});
    let rows=q["sources"].as_array().ok_or("E_EVIDENCE: video Junk source studies")?;
    let compatible=rows.iter().filter(|row|has_motion(row)).count();
    if compatible==0{return Ok(baseline);}
    // If a source has no physical interval (e.g. a single presented frame),
    // keep the original valid baseline available for that source class.
    // Compare candidate and endpoint model only on the same exact subset.
    let reduced=compatible!=rows.len();
    let experiment=(||->Result<(Option<Value>,Value)>{
        let endpoint=if reduced {
            Some(if audio{junk_fit_profile::<JUNK_AUDIO_N>(q,true,b,c)?}else{junk_fit_profile::<JUNK_N>(q,true,b,c)?})
        }else{None};
        let candidate=if audio{junk_fit_profile::<JUNK_AUDIO_MOTION_N>(q,true,b,c)?}else{junk_fit_profile::<JUNK_MOTION_N>(q,true,b,c)?};
        Ok((endpoint,candidate))
    })();
    let (restricted_endpoint,mut candidate)=match experiment{
        Ok(pair)=>pair,
        Err(err)=>{
            if c.load(std::sync::atomic::Ordering::Relaxed)||err.to_string().contains("E_CANCELLED"){return Err(err);}
            baseline["observedMotionAblation"]=json!({"state":"motion-experiment-deferred","selected":false});
            return Ok(baseline);
        }
    };
    let endpoint=restricted_endpoint.as_ref().unwrap_or(&baseline);
    let same_cohort=candidate["fitSourceEvents"]==endpoint["fitSourceEvents"]&&
        candidate["heldSourceEvents"]==endpoint["heldSourceEvents"]&&
        candidate["fitClassCounts"]==endpoint["fitClassCounts"]&&candidate["heldClassCounts"]==endpoint["heldClassCounts"];
    let old_mse=endpoint["balancedHeldMse"].as_f64();let new_mse=candidate["balancedHeldMse"].as_f64();
    let old_correct=endpoint["heldCorrectClassCounts"].as_array();
    let new_correct=candidate["heldCorrectClassCounts"].as_array();
    let no_class_regression=old_correct.zip(new_correct).is_some_and(|(a,z)|
        a.len()==2&&z.len()==2&&a.iter().zip(z).all(|(x,y)|x.as_u64().zip(y.as_u64()).is_some_and(|(x,y)|y>=x)));
    let old_precision=endpoint["heldSuggestionPrecisionLower95"].as_f64().unwrap_or(0.);
    let new_precision=candidate["heldSuggestionPrecisionLower95"].as_f64().unwrap_or(0.);
    let old_tp=endpoint["heldSuggestionTruePositive"].as_u64().unwrap_or(0);
    let new_tp=candidate["heldSuggestionTruePositive"].as_u64().unwrap_or(0);
    let admitted=same_cohort&&baseline["excludedSourceDigests"].is_array()&&baseline["excludedVisibleEndpointDigests"].is_array()&&
        candidate["qualifiedScopedSampleSuggestion"]==true&&no_class_regression&&
        old_mse.zip(new_mse).is_some_and(|(x,y)|y+1e-9<x)&&new_precision>=old_precision&&new_tp>=old_tp;
    let comparison=json!({"state":if admitted{"held-motion-improvement"}else{"retain-endpoint-baseline"},
        "selected":admitted,"sameExactFitHeldCohorts":same_cohort,"baselineHeldMse":old_mse,"motionHeldMse":new_mse,
        "baselinePrecisionLower95":old_precision,"motionPrecisionLower95":new_precision,
        "baselineHeldSuggestionsTruePositive":old_tp,"motionHeldSuggestionsTruePositive":new_tp,
        "motionEligibleSources":compatible,"totalLabelledSources":rows.len(),
        "wholeVideoCalibration":false,"unobservedInteriorInferred":false});
    if admitted{
        candidate["observedMotionAblation"]=comparison;
        // A query must be independent of all owner-labelled originals,
        // not just the sources eligible for the chosen motion feature set.
        candidate["excludedSourceDigests"]=baseline["excludedSourceDigests"].clone();
        candidate["excludedVisibleEndpointDigests"]=baseline["excludedVisibleEndpointDigests"].clone();
        if reduced && baseline["qualifiedScopedSampleSuggestion"]==true{candidate["incompatibleMotionEndpointFallback"]=baseline;}
        Ok(candidate)
    }else{baseline["observedMotionAblation"]=comparison;Ok(baseline)}
}
fn has_motion(row:&Value)->bool{row["summary"]["observedMotion"]["schema"]=="nexus.e08-observed-temporal-change/1"}
/// A known same-publication family can contain different owner judgments
/// or repeated encodings; neither may act as independent label evidence.
/// Exclude the *entire* connected family instead of choosing its label.
fn junk_family_custody(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<(BTreeSet<String>,BTreeSet<String>,bool)>{
    let mut parent=(0..rows.len()).collect::<Vec<_>>();
    b.reserve((rows.len()as u64).saturating_mul(96))?;
    let(mut incidence,mut all_pins)=(BTreeMap::<String,usize>::new(),BTreeSet::<String>::new());
    let provided=rows.iter().all(|row|row["sourceFamilyPins"].is_array());
    for (i,row) in rows.iter().enumerate(){
        let sha=digest(&row["originalSha256"])?;
        for pin in family_pins(&row["sourceFamilyPins"],sha,b,c)?{
            b.charge(8,c)?;
            if let Some(old)=incidence.get(&pin){connect(&mut parent,i,*old);}
            else{b.reserve(128)?;incidence.insert(pin.clone(),i);}
            if all_pins.insert(pin){b.reserve(128)?;}
        }
    }
    let mut counts=BTreeMap::<usize,usize>::new();
    for i in 0..rows.len(){*counts.entry(root(&mut parent,i)).or_default()+=1;}
    let mut excluded=BTreeSet::new();
    for (i,row) in rows.iter().enumerate(){
        b.charge(4,c)?;
        if counts[&root(&mut parent,i)]>1{excluded.insert(digest(&row["originalSha256"])?.to_owned());b.reserve(128)?;}
    }
    Ok((excluded,all_pins,provided))
}
fn junk_family_excluded(model:&Value,row:&Value,sha:&str,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if model["knownPublicationFamilySeparate"]!=true{return Ok(false);}
    // Current family provenance is required for a held-family-qualified
    // suggestion. Missing custody isn't independent evidence.
    if !row["sourceFamilyPins"].is_array(){return Ok(true);}
    let candidate=family_pins(&row["sourceFamilyPins"],sha,b,c)?;
    let fitted=model["excludedKnownSourceFamilyPins"].as_array().ok_or("E_EVIDENCE: fitted known source family lineage")?;
    for pin in fitted{
        b.charge(1,c)?;if candidate.contains(digest(pin)?){return Ok(true);}
    }
    Ok(false)
}
fn junk_fit_profile<const N:usize>(q:&Value,motion_cohort_only:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use std::collections::{BTreeMap,BTreeSet};
    let profile=if junk_audio::<N>(){"audio-visual"}else{"silent"};
    let edition=digest(&q["edition"])?;
    let rows=q["sources"].as_array().ok_or("E_EVIDENCE: video Junk source studies")?;
    // Include all actual labelled sources before motion-profile filtering;
    // a source lacking motion still cannot lend an alias to another cohort.
    let(known_aliases,known_pins,known_custody)=junk_family_custody(rows,b,c)?;
    let mut sha_counts=BTreeMap::new();let mut rasters:BTreeMap<String,BTreeSet<String>>=BTreeMap::new();
    let mut data=Vec::new();
    for row in rows{
        b.charge(128,c)?;
        if motion_cohort_only&&!has_motion(row){continue;}

        let sha=digest(&row["originalSha256"])?;digest(&row["study"])?;
        let event=row["event"].as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: explicit owner judgement")?;
        let y=match row["judgement"].as_str(){Some("junk")=>1.,Some("not-junk")=>0.,_=>return Err("E_EVIDENCE: explicit current owner Junk judgement".into())};
        let (x,anchors)=junk_features::<N>(row,edition,b,c)?;
        *sha_counts.entry(sha.to_owned()).or_insert(0usize)+=1;
        // Exact visible endpoint overlap is a conservative alias warning,
        // not proof of near-copy independence. Uniform frames are common.
        for raster in anchors{rasters.entry(raster).or_default().insert(sha.to_owned());}
        data.push((sha.to_owned(),event.to_owned(),x,y));
    }
    let overlap:BTreeSet<_>=rasters.values().filter(|g|g.len()>1).flat_map(|g|g.iter().cloned()).collect();
    let mut fit=Vec::new();let mut held=Vec::new();
    for (sha,event,x,y) in data{
        if sha_counts[&sha]!=1||overlap.contains(&sha)||known_aliases.contains(&sha){continue;}
        // Fixed exact-source partition, independent of the label. Never tune
        // thresholds or partition on held outcomes.
        if u8::from_str_radix(&sha[..2],16).map_err(|_|"E_BINDING: source partition")?%4==0{held.push((sha,event,x,y));}
        else{fit.push((sha,event,x,y));}
    }
    let classes=|xs:&Vec<(String,String,[f64;N],f64)>|[xs.iter().filter(|r|r.3==0.).count(),xs.iter().filter(|r|r.3==1.).count()];
    let fc=classes(&fit);let hc=classes(&held);
    let mut result=json!({"schema":"asterion.e08-video-junk-visual-study/1","edition":edition,
        "profile":profile,"featureProfile":if junk_motion::<N>(){"observed-temporal-change/1"}else{"endpoint-study/1"},
        "state":"insufficient-independent-label-cohorts","fitClassCounts":fc,"heldClassCounts":hc,
        "exactAliasExcludedSources":sha_counts.values().filter(|n|**n>1).count()+overlap.len(),
        "knownPublicationFamilySeparate":known_custody,"knownAliasExcludedSources":known_aliases.len(),
        "audioObserved":junk_audio::<N>(),"nearAliasIndependenceEstablished":false,"wholeVideoCalibration":false,
        "suggestedJunk":false,"deletionAuthority":false,"canonicalWrite":false});
    if fc.iter().chain(hc.iter()).any(|n|*n<2){return Ok(result);}
    // Class-balanced ridge regression, trained only on fit sources.
    let mut a=vec![vec![0.;N+1];N];
    for (_,_,x,y) in &fit{
        b.charge((N*N)as u64,c)?;let w=0.5/fc[*y as usize]as f64;
        for i in 0..N{for j in 0..N{a[i][j]+=w*x[i]*x[j];}a[i][N]+=w*x[i]*(*y);}
    }
    for i in 1..N{a[i][i]+=0.01;}
    for i in 0..N{
        b.charge((N*N)as u64,c)?;
        let pivot=(i..N).max_by(|&j,&k|a[j][i].abs().total_cmp(&a[k][i].abs())).unwrap();
        a.swap(i,pivot);let v=a[i][i];if !v.is_finite()||v.abs()<1e-12{return Err("E_NUMERIC: Junk visual experiment fit".into());}
        for j in i..=N{a[i][j]/=v;}
        for k in 0..N{if k!=i{let v=a[k][i];for j in i..=N{let p=a[i][j];a[k][j]-=v*p;}}}
    }
    let beta:[f64;N]=std::array::from_fn(|i|a[i][N]);if beta.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: Junk experiment coefficients".into());}
    let(mut errors,mut correct)=([0.;2],[0usize;2]);
    let mut lower:[f64;N]=[f64::INFINITY;N];let mut upper:[f64;N]=[f64::NEG_INFINITY;N];
    for (_,_,x,_) in &fit{for i in 0..N{lower[i]=lower[i].min(x[i]);upper[i]=upper[i].max(x[i]);}}
    let(mut true_positive,mut false_positive)=(0usize,0usize);
    for (_,_,x,y) in &held{
        b.charge(N as u64,c)?;
        let estimate=beta.iter().zip(x).map(|(a,z)|(*a)*(*z)).sum::<f64>().clamp(0.,1.);
        errors[*y as usize]+=(estimate-*y).powi(2);if (estimate>=0.5)==(*y==1.){correct[*y as usize]+=1;}
        if estimate>=0.85&&x.iter().enumerate().all(|(i,v)|*v>=lower[i]&&*v<=upper[i]){
            if *y==1.{true_positive+=1;}else{false_positive+=1;}
        }
    }
    let mse=(errors[0]/hc[0]as f64+errors[1]/hc[1]as f64)/2.;
    result["state"]=json!(if mse<0.25&&correct.iter().zip(hc).all(|(yes,n)|*yes*2>n){"held-visual-study-improvement"}else{"held-visual-study-no-improvement"});
    result["balancedHeldMse"]=json!(mse);result["neutralBaselineMse"]=json!(0.25);result["heldCorrectClassCounts"]=json!(correct);
    let precision_lower=wilson_lower(true_positive,true_positive+false_positive);
    let qualified=mse<0.25&&correct.iter().zip(hc).all(|(yes,n)|*yes*2>n)&&precision_lower>=0.70;
    result["qualifiedSilentSampleSuggestion"]=json!(qualified&&!junk_audio::<N>());
    result["qualifiedScopedSampleSuggestion"]=json!(qualified);
    result["heldSuggestionTruePositive"]=json!(true_positive);result["heldSuggestionFalsePositive"]=json!(false_positive);
    result["heldSuggestionPrecisionLower95"]=json!(precision_lower);
    result["fitLower"]=json!(lower.to_vec());result["fitUpper"]=json!(upper.to_vec());
    result["excludedSourceDigests"]=json!(sha_counts.keys().collect::<Vec<_>>());
    result["excludedVisibleEndpointDigests"]=json!(rasters.keys().collect::<Vec<_>>());
    result["excludedKnownSourceFamilyPins"]=json!(known_pins);
    result["fitCoefficients"]=json!(beta.to_vec());
    result["fitSourceEvents"]=json!(fit.iter().map(|(sha,event,_,_)|json!({"source":sha,"event":event})).collect::<Vec<_>>());
    result["heldSourceEvents"]=json!(held.iter().map(|(sha,event,_,_)|json!({"source":sha,"event":event})).collect::<Vec<_>>());
    Ok(result)
}

/// A conservative suggestion about an independent silent source, never
/// a semantic acceptance or authority to delete. Same policy/support and
/// fixed held-qualified score threshold; no threshold tuning on held data.
pub(crate) fn junk_suggest(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let primary=&q["model"];
    let model=if primary["featureProfile"]=="observed-temporal-change/1"&&!has_motion(&q["source"])&&
        primary["incompatibleMotionEndpointFallback"]["featureProfile"]=="endpoint-study/1"{
        &primary["incompatibleMotionEndpointFallback"]
    }else{primary};
    let motion=match model["featureProfile"].as_str(){
        Some("observed-temporal-change/1")=>true,
        Some("endpoint-study/1")|None=>false,
        _=>return Err("E_TYPE: video Junk feature profile".into())
    };
    match (q["profile"].as_str(),motion){
        (Some("audio-visual"),true)=>junk_suggest_profile::<JUNK_AUDIO_MOTION_N>(q,model,b,c),
        (Some("audio-visual"),false)=>junk_suggest_profile::<JUNK_AUDIO_N>(q,model,b,c),
        (Some("silent")|None,true)=>junk_suggest_profile::<JUNK_MOTION_N>(q,model,b,c),
        (Some("silent")|None,false)=>junk_suggest_profile::<JUNK_N>(q,model,b,c),
        _=>Err("E_TYPE: separate video Junk suggestion profile".into())
    }
}
fn junk_suggest_profile<const N:usize>(q:&Value,model:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let edition=digest(&q["edition"])?;let row=&q["source"];
    let profile=if junk_audio::<N>(){"audio-visual"}else{"silent"};
    let mut result=json!({"schema":"asterion.e08-silent-video-junk-suggestion/1","edition":edition,
        "profile":profile,"suggestedJunk":false,"deletionAuthority":false,"semanticAcceptance":false,"wholeVideoClassification":false});
    if model["schema"]!="asterion.e08-video-junk-visual-study/1"||model["edition"]!=edition||
        model["profile"]!=profile||model["qualifiedScopedSampleSuggestion"]!=true||number(&model["heldSuggestionPrecisionLower95"])?<0.70{return Ok(result);}
    let sha=digest(&row["originalSha256"])?;
    if junk_family_excluded(model,row,sha,b,c)?{return Ok(result);}
    if junk_motion::<N>()&&row["summary"]["observedMotion"]["schema"]!="nexus.e08-observed-temporal-change/1"{return Ok(result);}
    let (x,anchors)=junk_features::<N>(row,edition,b,c)?;
    let excluded=model["excludedSourceDigests"].as_array().ok_or("E_EVIDENCE: fitted source lineage")?;
    let raster=model["excludedVisibleEndpointDigests"].as_array().ok_or("E_EVIDENCE: fitted visible endpoint lineage")?;
    b.charge((excluded.len()as u64).saturating_add(raster.len()as u64),c)?;
    if excluded.iter().any(|d|d==sha)||anchors.iter().any(|a|raster.iter().any(|d|d==a.as_str())){return Ok(result);}
    let lower:[f64;N]=array(&model["fitLower"])?;let upper:[f64;N]=array(&model["fitUpper"])?;
    if x.iter().enumerate().any(|(i,v)|*v<lower[i]||*v>upper[i]){return Ok(result);}
    let beta:[f64;N]=array(&model["fitCoefficients"])?;
    let score=beta.iter().zip(x).map(|(a,z)|*a*z).sum::<f64>().clamp(0.,1.);
    if score>=0.85{
        result["suggestedJunk"]=json!(true);result["originalSha256"]=json!(sha);
        result["study"]=row["study"].clone();result["studyScore"]=json!(score);
        result["heldPrecisionLower95"]=model["heldSuggestionPrecisionLower95"].clone();
        result["observedFraction"]=row["summary"]["observedFraction"].clone();
        result["silentSingleTrackScope"]=json!(!junk_audio::<N>());result["audioVisualScope"]=json!(junk_audio::<N>());
        result["observedTemporalChangeUsed"]=json!(junk_motion::<N>());result["nearAliasIndependenceEstablished"]=json!(false);
        result["knownPublicationFamilySeparate"]=model["knownPublicationFamilySeparate"].clone();
    }
    Ok(result)
}

#[cfg(test)]
mod temporal_family_tests {
    use super::*;
    fn sha(byte:u8)->String{format!("{byte:02x}").repeat(32)}
    fn row(id:u8,pins:&[u8],endpoint:f64,residual:f64)->Value{
        let mut moments=Moments::default();
        for duration in [0.2,0.5,0.8]{moments.add([1.,duration,endpoint],residual).unwrap();}
        json!({"schema":SCHEMA,"originalSha256":sha(id),"edition":sha(0xaa),"dimension":4,"semanticCalibration":false,
            "canonicalWrite":false,"n":moments.n,"gram":moments.gram,"cross":moments.cross,"yy":moments.yy,
            "baselineSquared":moments.baseline,"sourceFamilyPins":pins.iter().map(|p|sha(*p)).collect::<Vec<_>>()})
    }
    fn fit_rows(rows:Vec<Value>,target_pins:&[u8])->Value{
        let mut b=Budget::new(1<<20,100_000);
        fit(&json!({"edition":sha(0xaa),"targetOriginalSha256":sha(0xff),
            "targetSourceFamilyPins":target_pins.iter().map(|p|sha(*p)).collect::<Vec<_>>(),"sources":rows}),
            &mut b,&AtomicBool::new(false)).unwrap()
    }
    #[test]fn known_publication_aliases_never_split_study_and_held_or_leak_target_family(){
        let result=fit_rows(vec![row(0x00,&[0xe1],0.8,0.1),row(0x01,&[0xe1,0xe2],0.8,0.1),
            row(0x06,&[0xe2],0.8,0.1),row(0x02,&[],0.8,0.1),row(0x03,&[],0.8,0.1),
            row(0x04,&[],0.8,0.1),row(0x08,&[],0.8,0.1),
            row(0x0c,&[0xf1,0xf2],0.8,0.1),row(0x0d,&[0xf2],0.8,0.1)],&[0xf1]);
        assert_eq!(result["fitSources"],2);assert_eq!(result["heldSources"],3);
        assert_eq!(result["knownAliasSourcesExcluded"],2);assert_eq!(result["targetFamilySourcesExcluded"],2);
        assert_eq!(result["knownPublicationFamilySeparate"],true);
        assert_eq!(result["nearAliasIndependenceEstablished"],false);
        assert_eq!(result["acceptedForSampling"],true);
    }
    #[test]fn aggregate_gain_cannot_hide_held_family_regression(){
        let result=fit_rows(vec![row(0x01,&[],0.8,0.1),row(0x02,&[],0.8,0.1),
            row(0x00,&[],0.9,0.1),row(0x04,&[],0.8,0.7)],&[]);
        assert!(result["heldResidualMse"].as_f64().unwrap()<result["heldEndpointBaselineMse"].as_f64().unwrap());
        assert_eq!(result["heldImprovedSources"],1);assert_eq!(result["heldRegressedSources"],1);
        assert_eq!(result["acceptedForSampling"],false);assert!(result["coefficients"].is_null());
    }
    #[test]fn known_repeat_junk_families_remove_all_label_votes_and_block_serving_alias(){
        let rows=vec![row(0x01,&[0xe1],0.8,0.1),row(0x04,&[0xe1,0xe2],0.8,0.1),
            row(0x05,&[0xe2],0.8,0.1),row(0x08,&[],0.8,0.1)];
        let mut b=Budget::new(1<<20,100_000);let c=AtomicBool::new(false);
        let(excluded,pins,provided)=junk_family_custody(&rows,&mut b,&c).unwrap();
        assert!(provided);assert_eq!(excluded.len(),3);assert!(!excluded.contains(&sha(0x08)));
        let model=json!({"schema":"asterion.e08-video-junk-visual-study/1","edition":sha(0xaa),"profile":"silent",
            "qualifiedScopedSampleSuggestion":true,"heldSuggestionPrecisionLower95":0.9,
            "knownPublicationFamilySeparate":true,"excludedKnownSourceFamilyPins":pins});
        let alias=json!({"originalSha256":sha(0x09),"sourceFamilyPins":[sha(0xe2)]});
        let result=junk_suggest(&json!({"edition":sha(0xaa),"profile":"silent","model":model,"source":alias}),&mut b,&c).unwrap();
        assert_eq!(result["suggestedJunk"],false);assert_eq!(result["deletionAuthority"],false);
        let missing=json!({"originalSha256":sha(0x0a)});
        assert!(junk_family_excluded(&model,&missing,&sha(0x0a),&mut b,&c).unwrap());
        let distinct=json!({"originalSha256":sha(0x0a),"sourceFamilyPins":[sha(0xf1)]});
        assert!(!junk_family_excluded(&model,&distinct,&sha(0x0a),&mut b,&c).unwrap());
    }

}
