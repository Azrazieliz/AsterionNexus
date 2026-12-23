//! Independent spatial and musical measurements of completed artifacts.
//! Correspondences, allowed transformations and tolerances are frozen by the
//! instrument. Missing/occluded observations stay unknown. Neither a requested
//! pose nor a planned score can substitute for observations of actual output.
use super::{count,list,number,positive,pointer,Measurement,measured_interval};
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

fn bound(side:&Value,actual:&Value,truth:&Value,spec:&Value)->Result<()>{
    super::component_actual_path(&spec["actual"])?;
    super::component_actual_path(&spec["artifactSha256Pointer"])?;
    if !operative::field(spec,"artifactSha256Pointer")?.ends_with("/sha256"){
        return Err("E_EVIDENCE: exact actual artifact digest field required".into())
    }
    let source=pointer(side,&spec["artifactSha256Pointer"])?.and_then(Value::as_str).ok_or("E_EVIDENCE: independently decoded artifact binding")?;
    let producer=operative::field(truth,"producerNamespace")?;
    let observer=&actual["observer"];
    let namespace=operative::field(spec,"observerNamespace")?;
    if source.len()!=64||!source.bytes().all(|v|v.is_ascii_hexdigit())||source.bytes().all(|v|v==b'0')||
        actual["artifactSha256"]!=source||producer==namespace||namespace.is_empty()||
        observer["namespace"]!=namespace||observer["revision"]!=spec["observerRevision"]||
        observer["mechanism"]!=spec["observerMechanism"]||
        operative::field(spec,"observerRevision")?.is_empty()||operative::field(spec,"observerMechanism")?.is_empty()||
        observer["receipt"].as_str().is_none_or(str::is_empty){
        return Err("E_EVIDENCE: completed artifact and exact separate observation authority required".into())
    }
    Ok(())
}
fn radius(v:&Value)->Result<f64>{let r=number(v)?;if r<0.{return Err("E_RANGE: nonnegative observed uncertainty radius".into())}Ok(r)}
fn norm(v:[f64;3])->Result<f64>{
    // Scaled Euclidean norm avoids squaring large finite coordinates first.
    let scale=v.iter().map(|x|x.abs()).fold(0.,f64::max);
    if !scale.is_finite(){return Err("E_NUMERIC: spatial difference overflow".into())}
    Ok(if scale==0.{0.}else{scale*libm::sqrt(v.iter().map(|x|(x/scale).powi(2)).sum())})
}
fn sub(a:[f64;3],z:[f64;3])->[f64;3]{std::array::from_fn(|i|a[i]-z[i])}
fn length(a:[f64;3],z:[f64;3],uncertainty:f64)->Result<[f64;2]>{let d=norm(sub(a,z))?;Ok([(d-uncertainty).max(0.),d+uncertainty])}
fn range(v:&Value)->Result<[f64;2]>{
    let v=list(v)?;if v.len()!=2{return Err("E_SHAPE: independently frozen interval".into())}
    let a=number(&v[0])?;let z=number(&v[1])?;
    if a>z{return Err("E_RANGE: ordered independent interval".into())}Ok([a,z])
}
fn residual(observed:[f64;2],allowed:[f64;2],scale:f64)->Result<[f64;2]>{
    let lower=(allowed[0]-observed[1]).max(observed[0]-allowed[1]).max(0.)/scale;
    let upper=(allowed[0]-observed[0]).max(observed[1]-allowed[1]).max(0.)/scale;
    if !lower.is_finite()||!upper.is_finite(){return Err("E_NUMERIC: independent structural interval overflow".into())}
    Ok([lower,upper])
}
struct Accumulator{lower:f64,upper:f64,count:usize,maximum:bool,details:Vec<Value>}
impl Accumulator{
    fn new(spec:&Value)->Result<Self>{
        let aggregation=operative::field(spec,"aggregation")?;
        if !matches!(aggregation,"mean"|"maximum"){return Err("E_TYPE: frozen structural loss aggregation".into())}
        Ok(Self{lower:0.,upper:0.,count:0,maximum:aggregation=="maximum",details:vec![]})
    }
    fn add(&mut self,loss:[f64;2],detail:Value){
        if self.maximum{self.lower=self.lower.max(loss[0]);self.upper=self.upper.max(loss[1]);}
        else{self.lower+=loss[0];self.upper+=loss[1];}
        self.count+=1;self.details.push(detail);
    }
    fn finish(mut self,mut detail:Value)->Result<Option<Measurement>>{
        if self.count==0{return Ok(None)}
        if !self.maximum{self.lower/=self.count as f64;self.upper/=self.count as f64;}
        detail["checks"]=json!(self.details);
        detail["observationIndependenceUnit"]=json!("completed artifact/source family, not individual samples");
        measured_interval(self.lower,self.upper,self.count,detail)
    }
}
#[derive(Clone,Copy)]struct Point{position:[f64;3],error:f64,time:f64}
fn point(reference:&Value,samples:&BTreeMap<&str,&Value>,b:&mut Budget<'_>)->Result<Option<Point>>{
    let sample=operative::field(reference,"sample")?;let id=operative::field(reference,"point")?;
    b.charge((sample.len()+id.len())as u64+1,0)?;
    let Some(row)=samples.get(sample)else{return Ok(None)};
    let Some(p)=row["points"].get(id)else{return Ok(None)};
    if p["status"]!="observed"{return Ok(None)}
    let coordinates=list(&p["position"])?;
    if coordinates.len()!=3{return Err("E_SHAPE: three observed spatial coordinates".into())}
    Ok(Some(Point{position:[number(&coordinates[0])?,number(&coordinates[1])?,number(&coordinates[2])?],
        error:radius(&p["radius"])?,time:number(&row["timeSeconds"])?}))
}
pub(super) fn kinematics(side:&Value,actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    bound(side,actual,truth,spec)?;
    if truth["coordinateFrame"].as_str().is_none_or(str::is_empty)||truth["units"].as_str().is_none_or(str::is_empty)||
        actual["coordinateFrame"]!=truth["coordinateFrame"]||actual["units"]!=truth["units"]{
        return Err("E_EVIDENCE: exact independent spatial frame and physical or stylized units".into())
    }
    let maximum=count(&spec["maximumElements"])?;let checks=count(&spec["maximumChecks"])?;
    let mut samples=BTreeMap::new();let mut points=0usize;
    for row in list(&actual["samples"])?{
        b.charge(1,0)?;let id=operative::field(row,"id")?;
        let n=row["points"].as_object().ok_or("E_TYPE: independent point observation map")?.len();
        points=points.checked_add(n+1).ok_or("E_LIMIT: spatial observation count")?;
        if points>maximum||id.is_empty()||!row["timeSeconds"].as_f64().is_some_and(f64::is_finite)||samples.insert(id,row).is_some(){
            return Err("E_LIMIT: unique bounded spatial observation samples".into())
        }
    }
    let requirements=list(&truth["checks"])?;
    if requirements.is_empty()||requirements.len()>checks{return Err("E_SCOPE: nonempty frozen spatial checks".into())}
    let quantity=operative::field(spec,"quantity")?;
    let mut result=Accumulator::new(spec)?;let mut identities=BTreeSet::new();
    for check in requirements{
        b.branch()?;let id=operative::field(check,"id")?;
        if id.is_empty()||!identities.insert(id){return Err("E_IDENTITY: distinct spatial check identities".into())}
        let refs=list(&check["points"])?;let arity=match quantity{
            "distance"|"speed"=>2,"joint-angle"=>3,"proportion"|"relative-displacement"=>4,"signed-plane-distance"=>1,
            _=>return Err("E_TYPE: independently frozen spatial quantity".into()),
        };
        if refs.len()!=arity{return Err("E_SHAPE: spatial relation arity".into())}
        let mut p=Vec::new();for reference in refs{let Some(observed)=point(reference,&samples,b)?else{return Ok(None)};p.push(observed);}
        let interval=match quantity{
            "distance"=>length(p[0].position,p[1].position,p[0].error+p[1].error)?,
            "speed"=>{let elapsed=p[1].time-p[0].time;
                if elapsed<=0.{return Err("E_RANGE: positive independently observed motion interval".into())}
                length(p[0].position,p[1].position,p[0].error+p[1].error)?.map(|v|v/elapsed)},
            "relative-displacement"=>{
                let a=sub(p[0].position,p[1].position);let z=sub(p[2].position,p[3].position);
                length(a,z,p.iter().map(|v|v.error).sum())?
            },
            "proportion"=>{
                let a=length(p[0].position,p[1].position,p[0].error+p[1].error)?;
                let z=length(p[2].position,p[3].position,p[2].error+p[3].error)?;
                if z[0]<=0.{return Ok(None)}[a[0]/z[1],a[1]/z[0]]
            },
            "joint-angle"=>{
                let a=sub(p[0].position,p[1].position);let z=sub(p[2].position,p[1].position);
                let an=norm(a)?;let zn=norm(z)?;let ae=p[0].error+p[1].error;let ze=p[2].error+p[1].error;
                if an<=ae||zn<=ze{[0.,std::f64::consts::PI]}else{
                    let cosine=(0..3).map(|i|(a[i]/an)*(z[i]/zn)).sum::<f64>().clamp(-1.,1.);
                    let angle=libm::acos(cosine);let error=libm::asin((ae/an).min(1.))+libm::asin((ze/zn).min(1.));
                    [(angle-error).max(0.),(angle+error).min(std::f64::consts::PI)]
                }
            },
            _=>{
                let normal=list(&check["planeNormal"])?;
                if normal.len()!=3{return Err("E_SHAPE: independently calibrated contact plane".into())}
                let n=[number(&normal[0])?,number(&normal[1])?,number(&normal[2])?];let scale=norm(n)?;
                if scale<=0.{return Err("E_RANGE: nonzero independently calibrated plane normal".into())}
                let distance=(0..3).map(|i|p[0].position[i]*(n[i]/scale)).sum::<f64>()-number(&check["planeOffset"])?/scale;
                [distance-p[0].error,distance+p[0].error]
            }
        };
        let allowed=range(&check["allowed"])?;let loss=residual(interval,allowed,positive(&check["normalization"])?)?;
        result.add(loss,json!({"id":id,"observedInterval":interval,"allowed":allowed,"lossBounds":loss}));
    }
    result.finish(json!({"quantity":quantity,"sampledGeometryOnly":true,"canonicalIdentityDecision":false,
        "characterSpecificConstraints":true,"continuousCollisionOrContactProof":false,"artifactSha256":actual["artifactSha256"]}))
}
#[derive(Clone,Copy)]struct Note{pitch:f64,onset:f64,duration:f64,pitch_error:f64,time_error:f64}
fn note(v:&Value)->Result<Option<Note>>{
    if v["status"]!="observed"{return Ok(None)}
    let onset=number(&v["onsetSeconds"])?;let duration=positive(&v["durationSeconds"])?;
    if onset<0.{return Err("E_RANGE: observed note onset".into())}
    Ok(Some(Note{pitch:number(&v["pitchCents"])?,onset,duration,
        pitch_error:radius(&v["pitchRadiusCents"])?,time_error:radius(&v["timeRadiusSeconds"])?}))
}
pub(super) fn motifs(side:&Value,actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    bound(side,actual,truth,spec)?;
    if actual["clock"]!="seconds"||actual["pitchUnit"]!="cents"{return Err("E_TYPE: independently observed musical coordinates".into())}
    let maximum=count(&spec["maximumElements"])?;let checks=count(&spec["maximumChecks"])?;
    let rows=list(&actual["notes"])?;
    if rows.len()>maximum{return Err("E_LIMIT: observed complete-work note extent".into())}
    let mut notes=BTreeMap::new();
    for row in rows{b.charge(1,0)?;let id=operative::field(row,"id")?;
        if id.is_empty()||notes.insert(id,note(row)?).is_some(){return Err("E_IDENTITY: distinct observed musical event identities".into())}}
    let pairs=list(&truth["motifs"])?;
    if pairs.is_empty()||pairs.len()>checks{return Err("E_SCOPE: independently fixed musical recurrence comparisons".into())}
    let quantity=operative::field(spec,"quantity")?;
    if !matches!(quantity,"pitch-contour"|"onset-rhythm"|"duration-rhythm"){return Err("E_TYPE: independent musical structural dimension".into())}
    let mut result=Accumulator::new(spec)?;let mut occurrences=0usize;let mut ids=BTreeSet::new();
    for pair in pairs{
        b.branch()?;let id=operative::field(pair,"id")?;
        if id.is_empty()||!ids.insert(id){return Err("E_IDENTITY: distinct motif comparison identities".into())}
        let first=list(&pair["first"])?;let second=list(&pair["second"])?;
        if first.len()!=second.len()||first.len()<2{return Err("E_SHAPE: at least two matched events per independently identified motif".into())}
        occurrences=occurrences.checked_add(first.len().checked_mul(2).ok_or("E_LIMIT: motif event extent")?).ok_or("E_LIMIT: musical correspondence count")?;
        if occurrences>maximum{return Err("E_LIMIT: musical correspondence scratch".into())}
        let mut a=Vec::new();let mut z=Vec::new();
        for (left,right)in first.iter().zip(second){
            let get=|v:&Value|->Result<Option<Note>>{let id=v.as_str().ok_or("E_TYPE: frozen musical event correspondence")?;Ok(notes.get(id).copied().flatten())};
            let (Some(left),Some(right))=(get(left)?,get(right)?)else{return Ok(None)};a.push(left);z.push(right);
        }
        if a.windows(2).chain(z.windows(2)).any(|w|w[1].onset<w[0].onset){return Err("E_EVIDENCE: motif correspondence must follow observed time".into())}
        let bounds=range(&pair["allowedTransform"])?;
        if quantity!="pitch-contour"&&bounds[0]<=0.{return Err("E_RANGE: positive admitted rhythmic dilation".into())}
        let scale=positive(&pair["normalization"])?;
        let mut basis=Vec::new();let mut target=Vec::new();let mut radii=Vec::new();
        if quantity=="pitch-contour"{
            for (x,y)in a.iter().zip(&z){basis.push(1.);target.push(y.pitch-x.pitch);radii.push(x.pitch_error+y.pitch_error);}
        }else if quantity=="onset-rhythm"{
            for (x,y)in a.windows(2).zip(z.windows(2)){
                basis.push(x[1].onset-x[0].onset);target.push(y[1].onset-y[0].onset);
                radii.push((x[1].time_error+x[0].time_error)*bounds[1]+y[1].time_error+y[0].time_error);
            }
        }else{
            for (x,y)in a.iter().zip(&z){basis.push(x.duration);target.push(y.duration);radii.push(x.time_error*bounds[1]+y.time_error);}
        }
        if basis.len()<2{return Ok(None)}
        b.charge(basis.len()as u64*64,0)?;
        let denominator=basis.iter().map(|v|v*v).sum::<f64>();
        if denominator<=0.||!denominator.is_finite(){return Ok(None)}
        // Fit only the independently allowed nuisance transformation. The
        // fit has no authority to alter event correspondences or truth.
        let transform=(basis.iter().zip(&target).map(|(x,y)|x*y).sum::<f64>()/denominator).clamp(bounds[0],bounds[1]);
        let mut low=0.;let mut high=0.;
        for ((x,y),r)in basis.iter().zip(&target).zip(&radii){
            let d=(y-transform*x).abs();
            // A lower bound must also allow the fitted transformation to
            // change within its frozen range. A midpoint-fit residual alone
            // is not a valid uncertainty lower bound on an optimum.
            let least=((y-bounds[1]*x)-r).max((bounds[0]*x-y)-r).max(0.);
            low+=least.powi(2);high+=(d+r).powi(2);
        }
        let loss=[libm::sqrt(low/basis.len()as f64)/scale,libm::sqrt(high/basis.len()as f64)/scale];
        result.add(loss,json!({"id":id,"transform":transform,"allowedTransform":bounds,"lossBounds":loss,
            "events":a.len(),"fittedNuisanceParameters":1,"qualityJudgment":false}));
    }
    result.finish(json!({"quantity":quantity,"artifactSha256":actual["artifactSha256"],
        "scope":"independently observed motif pitch or rhythm under frozen correspondences",
        "musicalExcellence":false,"acousticAndStructuralMeasurementsSeparate":true}))
}
