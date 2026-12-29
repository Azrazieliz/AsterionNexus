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
