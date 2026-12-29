//! E08 temporal self-supervision on ordinary exact authenticated frame
//! witnesses retained by Core. Learn only an unseen midpoint's numerical
//! feature interpolation residual, never a subject/class/personality label.
//! Distinct exact source SHA groups form the held cohort; near-copy/content
//! independence and semantic calibration are deliberately not asserted.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;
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
/// Fit on whole exact source SHA groups, then evaluate on disjoint source
/// SHA groups never used in coefficient fitting. Each source contributes
/// equal population weight so high-frame-count videos do not dominate.
pub(crate) fn fit(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let producer=digest(&q["edition"])?;
    let target=digest(&q["targetOriginalSha256"])?;
    let rows=q["sources"].as_array().ok_or("E_TYPE: actual temporal source moments")?;
    b.reserve((rows.len()as u64).checked_mul(512).ok_or("E_LIMIT: temporal source cohort")?)?;
    let mut seen=BTreeSet::new();let mut fitted=Vec::new();let mut held=Vec::new();let mut width=None;
    for row in rows{
        b.charge(96,c)?;
        let sha=digest(&row["originalSha256"])?;
        if sha==target||!seen.insert(sha)||row["edition"]!=producer||row["semanticCalibration"]!=false||row["canonicalWrite"]!=false{
            return Err("E_BINDING: distinct exact source temporal cohort".into());
        }
        let d=row["dimension"].as_u64().filter(|d|*d>0).ok_or("E_SHAPE: actual temporal feature width")?;
        if width.replace(d).is_some_and(|old|old!=d){return Err("E_SHAPE: same temporal feature topology".into());}
        let m=Moments::read(row)?;
        // Exact SHA group partition independent of fitted observations.
        let slot=u8::from_str_radix(&sha[..2],16)?%4;
        if slot==0{held.push(m);}else{fitted.push(m);}
    }
    // A real held population, not a single lucky in-sample observation.
    if fitted.len()<2||held.len()<2{return Ok(json!({"schema":"asterion.e08-temporal-residual-fit/1","edition":producer,
        "state":"insufficient-distinct-source-cohorts","fitSources":fitted.len(),"heldSources":held.len(),"acceptedForSampling":false,
        "semanticCalibration":false,"nearAliasIndependenceEstablished":false,"canonicalWrite":false}));}
    let mut a=[[0.;D+1];D];
    for m in &fitted{b.charge(32,c)?;let w=1./(m.n as f64*fitted.len()as f64);
        for i in 0..D{for j in 0..D{a[i][j]+=w*m.gram[i*D+j];}a[i][D]+=w*m.cross[i];}}
    // Stabilize nearly collinear duration/change axes, preserving intercept.
    for i in 1..D{a[i][i]+=1e-4;}
    let beta=solve(a)?;
    let(mut error,mut baseline,mut improved)=(0.,0.,0usize);
    for m in &held{b.charge(32,c)?;let e=m.mse(beta)?;let old=m.baseline/m.n as f64;error+=e;baseline+=old;if e<old{improved+=1;}}
    error/=held.len()as f64;baseline/=held.len()as f64;
    let accepted=error+1e-9<baseline&&improved*2>held.len();
    Ok(json!({"schema":"asterion.e08-temporal-residual-fit/1","edition":producer,"targetOriginalSha256":target,
        "state":if accepted{"held-exact-source-residual-improvement"}else{"held-exact-source-no-improvement"},
        "coefficients":if accepted{json!(beta)}else{Value::Null},"fitSources":fitted.len(),"heldSources":held.len(),
        "heldImprovedSources":improved,"heldResidualMse":error,"heldEndpointBaselineMse":baseline,
        "acceptedForSampling":accepted,"semanticCalibration":false,"nearAliasIndependenceEstablished":false,"canonicalWrite":false}))
}

// Whole-original explicit owner Junk labels are never copied to individual
// frames. This is a source-held experiment over authenticated *visual
// studies*, not an audio/semantic whole-video classifier.
pub(crate) fn junk_fit(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use std::collections::{BTreeMap,BTreeSet};
    const N:usize=8;
    let edition=digest(&q["edition"])?;
    let rows=q["sources"].as_array().ok_or("E_EVIDENCE: video Junk source studies")?;
    let mut sha_counts=BTreeMap::new();let mut rasters:BTreeMap<String,BTreeSet<String>>=BTreeMap::new();
    let mut data=Vec::new();
    for row in rows{
        b.charge(128,c)?;
        let sha=digest(&row["originalSha256"])?;digest(&row["study"])?;
        let event=row["event"].as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: explicit owner judgement")?;
        let y=match row["judgement"].as_str(){Some("junk")=>1.,Some("not-junk")=>0.,_=>return Err("E_EVIDENCE: explicit current owner Junk judgement".into())};
        let summary=&row["summary"];let identity=&summary["identity"];let physical=&summary["physicalObservations"];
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
        let gap=number(&summary["largestObservedEndpointGapSeconds"])?;if gap<0.{return Err("E_CLOCK: endpoint gap".into());}
        let span_gap=gap.ln_1p();
        let x=[1.,fraction("uniformObservedFrameCount")?,fraction("nearBlackObservedFrameCount")?,
            fraction("distinctObservedRasterCount")?,distance(d,norm),span/(1.+span),n as f64/count as f64,span_gap/(1.+span_gap)];
        *sha_counts.entry(sha.to_owned()).or_insert(0usize)+=1;
        // Exact visible endpoint overlap is a conservative alias warning,
        // not proof of near-copy independence. Uniform frames are common.
        for w in [aw,zw]{if w["physicalObservations"]["uniformRgba"]==false{
            rasters.entry(digest(&w["frameRasterSha256"])?.to_owned()).or_default().insert(sha.to_owned());
        }}
        data.push((sha.to_owned(),event.to_owned(),x,y));
    }
    let overlap:BTreeSet<_>=rasters.values().filter(|g|g.len()>1).flat_map(|g|g.iter().cloned()).collect();
    let mut fit=Vec::new();let mut held=Vec::new();
    for (sha,event,x,y) in data{
        if sha_counts[&sha]!=1||overlap.contains(&sha){continue;}
        // Fixed exact-source partition, independent of the label. Never tune
        // thresholds or partition on held outcomes.
        if u8::from_str_radix(&sha[..2],16).map_err(|_|"E_BINDING: source partition")?%4==0{held.push((sha,event,x,y));}
        else{fit.push((sha,event,x,y));}
    }
    let classes=|xs:&Vec<(String,String,[f64;N],f64)>|[xs.iter().filter(|r|r.3==0.).count(),xs.iter().filter(|r|r.3==1.).count()];
    let fc=classes(&fit);let hc=classes(&held);
    let mut result=json!({"schema":"asterion.e08-video-junk-visual-study/1","edition":edition,
        "state":"insufficient-independent-label-cohorts","fitClassCounts":fc,"heldClassCounts":hc,
        "exactAliasExcludedSources":sha_counts.values().filter(|n|**n>1).count()+overlap.len(),
        "audioObserved":false,"nearAliasIndependenceEstablished":false,"wholeVideoCalibration":false,
        "suggestedJunk":false,"deletionAuthority":false,"canonicalWrite":false});
    if fc.iter().chain(hc.iter()).any(|n|*n<2){return Ok(result);}
    // Class-balanced ridge regression, trained only on fit sources.
    let mut a=[[0.;N+1];N];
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
    for (_,_,x,y) in &held{
        b.charge(N as u64,c)?;
        let estimate=beta.iter().zip(x).map(|(a,z)|(*a)*(*z)).sum::<f64>().clamp(0.,1.);
        errors[*y as usize]+=(estimate-*y).powi(2);if (estimate>=0.5)==(*y==1.){correct[*y as usize]+=1;}
    }
    let mse=(errors[0]/hc[0]as f64+errors[1]/hc[1]as f64)/2.;
    result["state"]=json!(if mse<0.25&&correct.iter().zip(hc).all(|(yes,n)|*yes*2>n){"held-visual-study-improvement"}else{"held-visual-study-no-improvement"});
    result["balancedHeldMse"]=json!(mse);result["neutralBaselineMse"]=json!(0.25);result["heldCorrectClassCounts"]=json!(correct);
    result["fitCoefficients"]=json!(beta);
    result["fitSourceEvents"]=json!(fit.iter().map(|(sha,event,_,_)|json!({"source":sha,"event":event})).collect::<Vec<_>>());
    result["heldSourceEvents"]=json!(held.iter().map(|(sha,event,_,_)|json!({"source":sha,"event":event})).collect::<Vec<_>>());
    Ok(result)
}
