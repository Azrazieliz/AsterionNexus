//! Candidate-only semantic binding for actual unseeded visible components.
//! Source image connectivity alone cannot name a feature. Each match also
//! needs mutual uniquely supported overlap with exact independently authored
//! and registered native geometry; ambiguous edge coverage is carried as
//! an interval, not snapped to the most convenient assignment.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};

#[path="owned_character_visible_contour.rs"]mod visible_contour;
#[path="owned_character_plate_projective.rs"]mod projective;
const PPM:u128=1_000_000;
fn count(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: actual registered Character mask extent")?)?)}
fn rows(value:&Value)->Result<&[Value]>{Ok(value.as_array().ok_or("E_TYPE: actual registered Character rows")?.as_slice())}
#[derive(Clone,Copy)]struct Bound{lower:[u64;2],upper:[u64;2],admissible:bool,definite_intersection:u64,covered_quadrants:usize}
fn clears_minimum([n,d]:[u64;2],minimum:u128)->bool{u128::from(n)*PPM>=u128::from(d)*minimum}
fn clears_rival([n,d]:[u64;2],[r,s]:[u64;2],margin:u128)->bool{
    let a=u128::from(n)*u128::from(s);let z=u128::from(r)*u128::from(d);
    a.checked_sub(z).and_then(|v|v.checked_mul(PPM)).zip(u128::from(d).checked_mul(u128::from(s)).and_then(|v|v.checked_mul(margin)))
        .is_some_and(|(x,y)|x>y)
}
type Point=[f64;2];
fn coordinate(value:&Value)->Result<Point>{
    let [x,y]=rows(value)? else{return Err("E_TYPE: actual calibrated pixel landmark".into());};
    let finite=|v:&Value|v.as_f64().filter(|v|v.is_finite()&&v.abs()<=1e8).ok_or("E_RANGE: finite actual calibrated pixel landmark");
    Ok([finite(x)?,finite(y)?])
}
fn positive(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or_else(||"E_TYPE: actual positive calibration bound".into())}
fn strkey(v:&Value)->Result<&str>{v.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or_else(||"E_EVIDENCE: exact registration landmark or provenance identity".into())}
fn inside_extent(point:Point,extent:Point)->bool{(0..2).all(|k|point[k]>=0.&&point[k]<=extent[k])}
#[derive(Clone,Copy)]struct Landmark{prototype:Point,target:Point,error:f64}
struct Calibration{projective:Option<projective::Projective>,curve:Option<projective::CurvePolicy>,projective_verification:Value,scale:f64,linear:[Point;2],stretch:Point,mode:&'static str,rotation:Option<f64>,offset:Point,held_hull:Vec<Point>,pad:usize,holdout:f64,fit:f64,uncertainty:f64}
impl Calibration{
    fn payload(&self,catalog:&Value,registration:&Value)->Value{
        json!({"model":self.mode,"scale":self.scale,"principalStretches":self.stretch,
            "areaEquivalentScale":self.scale,"rotationRadians":self.rotation,"linearTransform":self.projective.is_none().then_some(self.linear),
            "linearSimilarity":(self.projective.is_none()&&!self.mode.starts_with("proper measured planar affine")).then_some(self.linear),
            "projectiveTransform":self.projective.map(|model|model.payload()),
            "projectiveCurveErrorBoundPixels":self.curve.map(|rule|rule.pixels),
            "independentJacobianVerification":self.projective_verification,
            "offsetPixels":self.projective.is_none().then_some(self.offset),"admittedHoldoutConvexHull":self.held_hull,"envelopePixels":self.uncertainty,
            "rasterUncertaintyPaddingPixels":self.pad,"maximumFittingResidualWithUncertainty":self.fit,
            "maximumHeldoutResidualWithUncertainty":self.holdout,"calibrationEvidence":registration["geometricRegistration"]["calibrationEvidence"],
            "calibrationSource":registration["calibrationHandle"],"prototypeFrame":registration["geometricRegistration"]["prototypeFrame"],"targetFrame":catalog["frame"]})
    }
}
fn transform(point:Point,linear:[Point;2],offset:Point)->Point{
    std::array::from_fn(|i|linear[i][0]*point[0]+linear[i][1]*point[1]+offset[i])
}
struct Fit{from:Point,to:Point,source:[f64;3],cross:[Point;2],spread:f64}
fn convex_hull(mut points:Vec<Point>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Point>>{
    points.sort_by(|a,z|a[0].total_cmp(&z[0]).then_with(||a[1].total_cmp(&z[1])));
    points.dedup();
    let mut lower=Vec::new();let mut upper=Vec::new();
    for (input,output) in [(points.clone(),&mut lower),(points.into_iter().rev().collect::<Vec<_>>(),&mut upper)]{
        for point in input{
            while output.len()>=2{
                let end=output.len();
                if crate::native_geometry::orientation_2d([output[end-2],output[end-1],point],b,c)?==Ordering::Greater{break;}
                output.pop();
            }
            output.push(point);
        }
    }
    lower.pop();upper.pop();lower.extend(upper);Ok(lower)
}
fn spread(rows:&[Landmark],weighted:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Fit>>{
    let weight=|row:&Landmark|if weighted{1./row.error.max(1e-6).powi(2)}else{1.};
    let mut proto=[0.;2];let mut target=[0.;2];let mut total=0.;
    for sample in rows{
        b.charge(32,c)?;let w=weight(sample);total+=w;
        for k in 0..2{proto[k]+=w*sample.prototype[k];target[k]+=w*sample.target[k];}
    }
    if !total.is_finite()||total<=0.{return Ok(None);}
    proto=proto.map(|v|v/total);target=target.map(|v|v/total);
    let(mut xx,mut xy,mut yy)=(0.,0.,0.);let mut covariance=[[0.;2];2];
    for s in rows{
        b.charge(32,c)?;let w=weight(s)/total;
        let x=s.prototype[0]-proto[0];let y=s.prototype[1]-proto[1];
        xx+=w*x*x;xy+=w*x*y;yy+=w*y*y;
        let x2=s.target[0]-target[0];let y2=s.target[1]-target[1];
        covariance[0][0]+=w*x*x2;covariance[0][1]+=w*x*y2;
        covariance[1][0]+=w*y*x2;covariance[1][1]+=w*y*y2;
    }
    let trace=xx+yy;
    if !trace.is_finite()||trace<=1e-10||covariance.iter().flatten().any(|v|!v.is_finite()){return Ok(None);}
    Ok(Some(Fit{from:proto,to:target,source:[xx,xy,yy],cross:covariance,spread:(xx*yy-xy*xy)/(trace*trace)}))
}
fn calibrate(catalog:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Calibration>>{
    calibrate_registration(catalog,catalog,b,c)
}
fn calibrate_registration(catalog:&Value,registration:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Calibration>>{
    let policy=&registration["geometricRegistration"];let witness=&registration["verifiedCalibration"];
    let is_affine=policy["mode"]=="bounded-proper-planar-affine";
    let is_projective=policy["mode"]=="bounded-proper-planar-projective";
    let anisotropy=if is_affine||is_projective{
        let ratio=positive(&policy["maximumPrincipalStretchRatio"])?;
        if ratio<1.{return Err("E_SCOPE: actual orientation-preserving affine stretch ratio".into());}
        Some(ratio)
    }else if !policy["maximumPrincipalStretchRatio"].is_null(){
        return Err("E_SCOPE: affine stretch admission is separate from similarity".into());
    }else{None};
    let rotation_bound=match policy["mode"].as_str(){
        Some("bounded-positive-scale-plus-translation") if policy["maximumRotationRadians"].is_null()=>None,
        Some("bounded-proper-planar-similarity"|"bounded-proper-planar-affine"|"bounded-proper-planar-projective")=>{
            let max=positive(&policy["maximumRotationRadians"])?;
            if max>std::f64::consts::PI{return Err("E_SCOPE: actual maximum principal planar rotation".into());}
            Some(max)
        },
        _=>return Err("E_SCOPE: independently signed Character plate transformation class".into()),
    };
    if witness["schema"]!="asterion.character-controlled-plate-landmarks/1"
        ||witness["measurementBasis"]!="independently-reviewed-visible-landmark-locations"
        ||witness["sampleConvention"]!="top-left-pixel-centres"
        ||policy["targetFrame"]!=catalog["frame"]||policy["targetExtent"]!=catalog["extent"]
        ||policy["form"]!=catalog["form"]||policy["prototypeDigest"]!=catalog["prototypeDigest"]
        ||witness["registration"]!=registration["registration"]||witness["observationSourceSha256"]!=catalog["source"]
        ||witness["prototypeEvidence"]!=catalog["prototypeEvidence"]||witness["evidenceRoot"]!=policy["calibrationEvidence"]{
        return Err("E_BINDING: exact independent original Character calibration object".into());
    }
    if let Some(feature)=registration.get("feature"){
        if !feature.is_string()||&witness["feature"]!=feature{
            return Err("E_BINDING: calibration must observe its exact original independently enrolled feature plane".into());
        }
    }
    for key in ["targetFrame","targetExtent","prototypeFrame","prototypeExtent","prototypeDigest","form"]{
        if witness[key]!=policy[key]{return Err("E_BINDING: calibration scope does not match enrolled frames".into());}
    }
    let proto=coordinate(&policy["prototypeExtent"])?;let target=coordinate(&policy["targetExtent"])?;
    if proto.iter().chain(&target).any(|v|*v<=0.){return Err("E_TYPE: actual two calibrated positive canvas extents".into());}
    let maximum=count(&policy["maximumLandmarks"])?;
    if !(6..=128).contains(&maximum){return Err("E_LIMIT: actual registration landmark grant".into());}
    let allowance=|partition:&str|->Result<BTreeSet<&str>>{
        let mut result=BTreeSet::new();
        for root in rows(&policy[partition])?{
            let root=strkey(root)?;
            if root==catalog["source"].as_str().unwrap_or("")||root==catalog["prototypeEvidence"].as_str().unwrap_or("")
                ||root==policy["calibrationEvidence"].as_str().unwrap_or("")||!result.insert(root){
                return Err("E_EVIDENCE: distinct exact independent landmark authorization roots".into());
            }
        }
        Ok(result)
    };
    let fit_scope=allowance("fitEvidence")?;let check_scope=allowance("heldoutEvidence")?;
    if fit_scope.is_empty()||check_scope.is_empty()||!fit_scope.is_disjoint(&check_scope){return Err("E_EVIDENCE: disjoint calibration evidence grants".into());}
    let mut used=BTreeSet::new();let mut coordinates=Vec::<Point>::new();
    let mut partitions=[Vec::<Landmark>::new(),Vec::new()];
    let mut work=[BTreeSet::new(),BTreeSet::new()];
    let mut lineages=[BTreeSet::new(),BTreeSet::new()];
    let mut total=0usize;
    for (i,key,scope) in [(0,"fit",&fit_scope),(1,"heldout",&check_scope)]{
        let actual=rows(&witness[key])?;
        total=total.checked_add(actual.len()).filter(|v|*v<=maximum).ok_or("E_LIMIT: actual total registration landmarks")?;
        for row in actual{
            b.charge(200,c)?;
            if row["state"]!="measured-visible"||!scope.contains(strkey(&row["evidenceRoot"])?)
                ||!used.insert(strkey(&row["landmark"])?){
                return Err("E_EVIDENCE: registration support is not distinct authorized visible landmarks".into());
            }
            let p=coordinate(&row["prototypePoint"])?;let q=coordinate(&row["observedPoint"])?;
            b.charge(u64::try_from(coordinates.len())?.checked_mul(4).ok_or("E_LIMIT: exact landmark coordinate replay")?,c)?;
            if !inside_extent(p,proto)||!inside_extent(q,target)||coordinates.contains(&p){
                return Err("E_EVIDENCE: measured calibration landmark outside its registered frame or repeated as holdout".into());
            }
            coordinates.push(p);
            let error=positive(&row["uncertaintyPixels"])?;
            if error>32.{return Err("E_EVIDENCE: landmark uncertainty exceeds the registered measurement domain".into());}
            let key=strkey(&row["sourceWork"])?;work[i].insert(key);
            let lineage=rows(&row["captureLineage"])?;
            if !(1..=16).contains(&lineage.len()){return Err("E_EVIDENCE: bounded exact calibration capture lineage".into());}
            for member in lineage{b.charge(16,c)?;lineages[i].insert(strkey(member)?);}
            partitions[i].push(Landmark{prototype:p,target:q,error});
        }
    }
    if !work[0].is_disjoint(&work[1])||!lineages[0].is_disjoint(&lineages[1])
        ||!work[0].is_disjoint(&lineages[1])||!work[1].is_disjoint(&lineages[0]){
        return Err("E_EVIDENCE: retained landmark work/capture reuse across fit and check".into());
    }
    if partitions.iter().any(|v|v.len()<3){return Ok(None);}
    let minimum_spread=positive(&policy["minimumNormalizedLandmarkSpread"])?;
    let Some(fit)=spread(&partitions[0],true,b,c)?else{return Ok(None);};
    let Some(check)=spread(&partitions[1],false,b,c)?else{return Ok(None);};
    if fit.spread<minimum_spread||check.spread<minimum_spread{return Ok(None);}
    if is_projective{
        let curve=projective::CurvePolicy::read(&policy["projectiveCurveApproximation"])?;
        let Some(model)=b.with_live_scope(|b|projective::fit(&partitions[0],fit.from,fit.to,proto[0].max(proto[1]),
            target[0].max(target[1]),policy,b,c))?else{return Ok(None);};
        let held_hull=convex_hull(partitions[1].iter().map(|x|x.prototype).collect(),b,c)?;
        if held_hull.len()<3{return Ok(None);}
        let Some(proof)=projective::prove(model,&held_hull,policy,b,c)?else{return Ok(None);};
        let worst=|samples:&[Landmark],b:&mut Budget|->Result<Option<f64>>{
            use crate::owned_mechanics::interval::Range;
            let mut worst=0f64;
            for point in samples{
                b.charge(144,c)?;
                let Some(actual)=model.projected(point.prototype)else{return Ok(None);};
                for (value,expected) in actual.into_iter().zip(point.target){
                    let delta=value.sub(Range::exact(expected));
                    let residual=Range::exact(delta.low.abs().max(delta.high.abs())).add(Range::exact(point.error));
                    if !delta.defined||!residual.defined{return Ok(None);}
                    worst=worst.max(residual.high);
                }
            }
            Ok(Some(worst))
        };
        let Some(fitting)=worst(&partitions[0],b)?else{return Ok(None);};
        let Some(heldout)=worst(&partitions[1],b)?else{return Ok(None);};
        if fitting>positive(&policy["maximumFitErrorPixels"])?||heldout>positive(&policy["maximumHeldoutErrorPixels"])?{return Ok(None);}
        let displacement=fitting.max(heldout);
        let padding=(displacement+curve.map_or(0.,|rule|rule.pixels)
            +(target[0]+target[1])*f64::from(f32::EPSILON)).ceil()as usize;
        let pad=padding.checked_add(1).ok_or("E_LIMIT: calibrated projective raster guard")?;
        if pad>count(&policy["maximumRasterPaddingPixels"])?{return Ok(None);}
        return Ok(Some(Calibration{projective:Some(model),curve,
            projective_verification:json!({"checkedHullCells":proof.checked_cells,"certifiedHullLeaves":proof.certified_leaves,
                "exactOutsideHullPrunedCells":proof.pruned_outside_hull,
                "minimumNormalizedDenominator":proof.minimum_denominator,"actualJacobianOrientationPreserved":true}),
            scale:proof.area_scale,linear:[[0.;2];2],offset:[0.;2],
            stretch:[proof.minimum_scale,proof.maximum_scale],mode:"proper measured planar projective; no hidden extrapolation",
            rotation:Some(proof.rotation),held_hull,pad,holdout:heldout,fit:fitting,uncertainty:displacement}));
    }
    let [xx,xy,yy]=fit.source;let cross=fit.cross;
    let (linear,mode)=if is_affine{
        let det=xx*yy-xy*xy;
        if !det.is_finite()||det<=0.{return Ok(None);}
        (std::array::from_fn(|k|[(yy*cross[0][k]-xy*cross[1][k])/det,
            (xx*cross[1][k]-xy*cross[0][k])/det]),"proper measured planar affine; no mirror or projective extrapolation")
    }else{
        let trace=xx+yy;
        let a=(cross[0][0]+cross[1][1])/trace;
        let v=if rotation_bound.is_some(){(cross[0][1]-cross[1][0])/trace}else{0.};
        if rotation_bound.is_none()&&a<=0.{return Ok(None);}
        ([[a,-v],[v,a]],if rotation_bound.is_some(){"proper planar similarity; no mirror, shear, perspective or hidden resolution"}
            else{"positive uniform-scale and translation; no mirror, rotation, perspective or hidden resolution"})
    };
    let [[a,b0],[c0,d]]=linear;
    let determinant=a*d-b0*c0;
    if !determinant.is_finite()||determinant<=0.{return Ok(None);}
    let largest=0.5*((a+d).hypot(c0-b0)+(a-d).hypot(c0+b0));
    let smallest=determinant/largest;
    let minimum=positive(&policy["minimumScale"])?;let maximum=positive(&policy["maximumScale"])?;
    if !smallest.is_finite()||!largest.is_finite()||smallest<minimum||largest>maximum{return Ok(None);}
    if let Some(limit)=anisotropy{
        use crate::owned_mechanics::interval::{Range,sqrt_range};
        let r=Range::exact;
        let [aa,bb,cc,dd]=[a,b0,c0,d].map(r);
        let determinant_bound=aa.mul(dd).sub(bb.mul(cc));
        let upper=sqrt_range(aa.add(dd).square().add(cc.sub(bb).square()),b,c)?
            .add(sqrt_range(aa.sub(dd).square().add(cc.add(bb).square()),b,c)?).mul(r(0.5));
        let lower=determinant_bound.div(upper);
        let ratio=upper.div(lower);
        if !determinant_bound.defined||determinant_bound.low<=0.||!ratio.defined||ratio.high>limit
            ||lower.low<minimum||upper.high>maximum{return Ok(None);}
    }
    let rotation=rotation_bound.map(|_|libm::atan2(c0-b0,a+d));
    if rotation.zip(rotation_bound).is_some_and(|(value,bound)|!value.is_finite()||value.abs()>bound){
        return Ok(None);
    }
    let scale=if is_affine{determinant.sqrt()}else{a.hypot(c0)};
    let rotated_origin=transform(fit.from,linear,[0.;2]);
    let offset=std::array::from_fn(|k|fit.to[k]-rotated_origin[k]);
    let worst=|landmarks:&[Landmark],b:&mut Budget|->Result<f64>{
        let mut worst=0f64;
        for s in landmarks{
            b.charge(32,c)?;
            let predicted=transform(s.prototype,linear,offset);
            let residual=(0..2).map(|k|(predicted[k]-s.target[k]).abs()).fold(0.,f64::max);
            worst=worst.max(residual+s.error+(1.+proto[0]+proto[1]+target[0]+target[1])*128.*f64::EPSILON);
        }
        Ok(worst)
    };
    let fit=worst(&partitions[0],b)?;let holdout=worst(&partitions[1],b)?;
    if fit>positive(&policy["maximumFitErrorPixels"])?||holdout>positive(&policy["maximumHeldoutErrorPixels"])?{return Ok(None);}
    let held_hull=convex_hull(partitions[1].iter().map(|x|x.prototype).collect(),b,c)?;
    if held_hull.len()<3{return Ok(None);}
    let displacement=fit.max(holdout);
    let padding=(displacement+(target[0]+target[1])*f64::from(f32::EPSILON)).ceil()as usize;
    let pad=padding.checked_add(1).ok_or("E_LIMIT: calibrated raster guard")?;
    if pad>count(&policy["maximumRasterPaddingPixels"])?{return Ok(None);}
    Ok(Some(Calibration{projective:None,curve:None,projective_verification:Value::Null,scale,linear,stretch:[smallest,largest],mode,rotation,offset,held_hull,pad,holdout,fit,uncertainty:displacement}))
}
fn position_registered(raw:&Value,model:&Calibration,canvas:Point,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let point=coordinate(raw)?;b.charge(32,c)?;
    for (&a,&z) in model.held_hull.iter().zip(model.held_hull.iter().cycle().skip(1)).take(model.held_hull.len()){
        if crate::native_geometry::orientation_2d([a,z,point],b,c)?==Ordering::Less{return Ok(None);}
    }
    let margin=model.pad as f64;
    if let Some(projective)=model.projective{
        let Some(q)=projective.projected(point)else{return Ok(None);};
        if q.iter().enumerate().any(|(k,v)|v.low-margin<0.||v.high+margin>canvas[k]){
            return Ok(None);
        }
        return Ok(Some(json!(q.map(|v|v.low*0.5+v.high*0.5))));
    }
    let q=transform(point,model.linear,model.offset);
    if q.iter().enumerate().any(|(k,&value)|!value.is_finite()||value-margin<0.||value+margin>canvas[k]){
        return Ok(None);
    }
    Ok(Some(json!(q)))
}
fn registered_path(path:&Value,model:&Calibration,canvas:Point,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let bytes=crate::native_program::value_bytes(path,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: calibrated native path conversion")?)?;
    let mut converted=path.clone();
    if let Some(commands)=converted.get_mut("commands"){
        if converted_path_points_also_supplied(path){return Err("E_SCOPE: competing prototype geometry path coordinates".into());}
        let commands=commands.as_array_mut().ok_or("E_TYPE: actual native line/curve command path")?;
        if let Some(perspective)=model.projective{
            let mut output=Vec::new();
            let mut previous=None;
            let mut opening=None;
            let mut used=0;
            for command in commands.iter(){
                b.charge(16,c)?;
                match command["op"].as_str(){
                    Some("move"|"M"|"line"|"L")=>{
                        let Some(point)=position_registered(&command["point"],model,canvas,b,c)?else{return Ok(None);};
                        let last=coordinate(&command["point"])?;
                        previous=Some(last);
                        if matches!(command["op"].as_str(),Some("move"|"M")){opening=Some(last);}
                        b.reserve(256)?;output.push(json!({"op":command["op"],"point":point}));
                    }
                    Some("close"|"Z")=>{
                        previous=opening;
                        b.reserve(128)?;output.push(json!({"op":command["op"]}));
                    }
                    Some("quadratic"|"Q"|"cubic"|"C")=>{
                        let Some(policy)=model.curve else{return Ok(None);};
                        let Some(last)=previous else{return Err("E_TYPE: actual observed projective path start".into());};
                        let mut control=vec![last];
                        let keys=if matches!(command["op"].as_str(),Some("quadratic"|"Q")){
                            &["control","point"][..]
                        }else{&["control1","control2","point"][..]};
                        for &key in keys{
                            if position_registered(&command[key],model,canvas,b,c)?.is_none(){return Ok(None);}
                            control.push(coordinate(&command[key])?);
                        }
                        let Some(points)=projective::flatten(perspective,&control,policy,&mut used,b,c)?else{return Ok(None);};
                        let retained=u64::try_from(points.capacity())?.checked_mul(16).ok_or("E_LIMIT: projected path transient vertices")?;
                        b.reserve(retained)?;
                        for point in points{
                            b.charge(12,c)?;b.reserve(256)?;
                            output.push(json!({"op":"line","point":point}));
                        }
                        b.release(retained);
                        previous=control.last().copied();
                    }
                    _=>return Err("E_CAPABILITY: actual registered projective path commands".into()),
                }
            }
            *commands=output;
            return Ok(Some(converted));
        }
        for command in commands{
            let keys:&[&str]=match command["op"].as_str(){
                Some("move"|"M"|"line"|"L")=>&["point"],Some("quadratic"|"Q")=>&["control","point"],
                Some("cubic"|"C")=>&["control1","control2","point"],Some("close"|"Z")=>&[],
                _=>return Err("E_CAPABILITY: this calibration only transports native path coordinates".into()),
            };
            for &key in keys{
                let Some(value)=position_registered(&command[key],model,canvas,b,c)?else{return Ok(None);};
                command[key]=value;
            }
        }
    }else{
        let field=if converted.get("points").is_some(){"points"}else{"polygon"};
        let coordinates=converted[field].as_array_mut().ok_or("E_TYPE: exact native path registration coordinates")?;
        for raw in coordinates{
            let Some(point)=position_registered(raw,model,canvas,b,c)?else{return Ok(None);};
            *raw=point;
        }
    }
    Ok(Some(converted))
}
fn converted_path_points_also_supplied(path:&Value)->bool{path.get("points").is_some()||path.get("polygon").is_some()}
fn raster(template:&Value,width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<(image::RgbaImage,u64)>{
    let size=crate::native_program::value_bytes(template,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let memory=size.checked_mul(2).and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: actual enrolled native plate path copy")?;
    b.reserve(memory)?;b.charge(size,c)?;
    let result=(||->Result<_>{
        let mut path=template.as_object().filter(|v|v.get("closed")==Some(&Value::Bool(true)))
            .ok_or("E_SCOPE: independently authored closed native feature outline")?.clone();
        for key in ["stroke","strokeWidth","widths","opacity","fill","paintResource"]{path.remove(key);}
        path.insert("fill".into(),json!("#ffffffff"));
        let scene=json!({"width":width,"height":height,"paths":[path]});
        let no_assets=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_PERMISSION: isolated exact enrolled path cannot resolve ambient raster resources".into())};
        let mut work=0;
        let result=crate::neutral_view::rasterize_illustration_observed(&scene,Some([width,height]),&no_assets,c,
            b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work),&mut work);
        b.charge(work,c)?;
        let (image,peak)=result?;
        let image_bytes=u64::try_from(image.as_raw().capacity())?;
        if image.dimensions()!=(width,height)||image_bytes>peak{return Err("E_INTEGRITY: isolated feature path retained the wrong canvas".into());}
        b.reserve(peak)?;b.release(peak-image_bytes);
        Ok((image,image_bytes))
    })();
    b.release(memory);result
}

// Each integral cell stores definite opaque support and possible nonzero
// support. Under the admitted global coordinate envelope erode the former
// and dilate the latter; partially covered pixels never force an identity.
struct AlphaSupport{counts:Vec<[u32;2]>,width:usize,height:usize,pitch:usize,pad:usize,bytes:u64}
impl AlphaSupport{
    fn new(image:&image::RgbaImage,pad:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let width=usize::try_from(image.width())?;let height=usize::try_from(image.height())?;
        let pitch=width.checked_add(1).ok_or("E_LIMIT: calibrated raster integral width")?;
        let size=pitch.checked_mul(height.checked_add(1).ok_or("E_LIMIT: calibrated raster integral height")?).ok_or("E_LIMIT: calibrated raster integral extent")?;
        let bytes=u64::try_from(size)?.checked_mul(8).ok_or("E_LIMIT: simultaneous registered alpha envelopes")?;
        b.reserve(bytes)?;
        let mut counts=vec![[0u32;2];size];
        for y in 0..height{
            b.charge(u64::try_from(width)?.checked_mul(16).ok_or("E_LIMIT: registered mask integral work")?,c)?;
            let mut row=[0u32;2];
            for x in 0..width{
                let alpha=image.get_pixel(x as u32,y as u32).0[3];
                row[0]+=if alpha==255{1}else{0};row[1]+=if alpha>0{1}else{0};
                let top=counts[y*pitch+x+1];let at=(y+1)*pitch+x+1;
                counts[at]=[top[0]+row[0],top[1]+row[1]];
            }
        }
        Ok(Self{counts,width,height,pitch,pad,bytes})
    }
    fn at(&self,x:usize,y:usize)->(bool,bool){
        let x0=x.saturating_sub(self.pad);let y0=y.saturating_sub(self.pad);
        let x1=(x+self.pad+1).min(self.width);let y1=(y+self.pad+1).min(self.height);
        let corner=|x:usize,y:usize|self.counts[y*self.pitch+x];
        let a=corner(x0,y0);let z=corner(x1,y1);let u=corner(x1,y0);let v=corner(x0,y1);
        let sums:[i64;2]=std::array::from_fn(|k|i64::from(a[k])+i64::from(z[k])-i64::from(u[k])-i64::from(v[k]));
        let span=self.pad*2+1;
        (x1-x0==span&&y1-y0==span&&sums[0]==(span*span)as i64,sums[1]>0)
    }
}

struct Occlusion{
    alpha:Vec<u8>,checked_components:usize,visible:u64,occluded:u64,unknown:u64,check_count:usize,
    minimum_intersection:u64,minimum_visible_prototype:u128,minimum_visible_region:u128,minimum_quadrants:usize,
}
impl Occlusion{
    fn payload(&self,catalog:&Value)->Value{
        json!({"foregroundEvidence":catalog["occlusionPolicy"]["foregroundEvidence"],
            "foregroundSource":catalog["foregroundHandle"],"originalMaskSha256":catalog["occlusionPolicy"]["maskSha256"],
            "originalMaskSource":catalog["maskHandle"],
            "actualIndependentlyObservedFrontDepthChecks":self.check_count,"independentlySupportedOccluderComponents":self.checked_components,
            "knownVisiblePixelDomain":self.visible,"verifiedForegroundCoveragePixels":self.occluded,
            "undeterminedBoundaryPixels":self.unknown,"hiddenOrUnknownShapeAuthority":null,
            "scope":"original foreground alpha and independently checked front/back depth on the exact target; hidden support is not an identity observation"})
    }
    fn read(catalog:&Value,canvas:(u32,u32),b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let policy=&catalog["occlusionPolicy"];let ordering=&catalog["verifiedForegroundOrder"];
        if ordering["schema"]!="asterion.character-plate-observed-foreground-order/1"
            ||ordering["state"]!="independent-visible-foreground-over-signed-plate"
            ||ordering["depthConvention"]!="registered-near-to-far-metric-intervals/1"
            ||ordering["backgroundScope"]!="all-registered-feature-candidates-in-the-same-plate-plane"
            ||ordering["coverageConvention"]!="whole-component-certified-foreground-order"
            ||ordering["sourceSha256"]!=catalog["source"]||ordering["prototypeDigest"]!=catalog["prototypeDigest"]
            ||ordering["registration"]!=catalog["registration"]||ordering["form"]!=catalog["form"]
            ||ordering["frame"]!=catalog["frame"]||ordering["extent"]!=catalog["extent"]
            ||ordering["evidenceRoot"]!=policy["foregroundEvidence"]||ordering["maskSha256"]!=policy["maskSha256"]{
            return Err("E_BINDING: exact independent foreground evidence does not match the authorized plate, prototype and mask".into());
        }
        let signed_hash=strkey(&policy["maskSha256"])?;
        if signed_hash.len()!=64||!signed_hash.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f'))
            ||policy["maskSha256"]==catalog["source"]||policy["foregroundEvidence"]==catalog["source"]
            ||policy["maskSha256"]==catalog["prototypeEvidence"]||policy["foregroundEvidence"]==catalog["prototypeEvidence"]
            ||policy["maskSha256"]==policy["foregroundEvidence"]{
            return Err("E_EVIDENCE: original occlusion mask and depth witness must be independent of the target".into());
        }
        let values=rows(&catalog["verifiedOcclusionImage"]["nativeBytes"])?;
        if values.is_empty()||values.len()!=count(&policy["encodedMaskBytes"])?{return Err("E_INTEGRITY: exact actual original occluder encoded extent".into());}
        let bytes_count=u64::try_from(values.len())?;b.reserve(bytes_count)?;
        let mut bytes=Vec::new();bytes.try_reserve_exact(values.len())?;let mut hasher=Sha256::new();
        for chunk in values.chunks(4096){
            b.charge(u64::try_from(chunk.len())?.checked_mul(8).ok_or("E_LIMIT: actual occluder original hash/read work")?,c)?;
            let start=bytes.len();
            for octet in chunk{bytes.push(u8::try_from(octet.as_u64().ok_or("E_TYPE: actual original occluder bytes")?)?);}
            hasher.update(&bytes[start..]);
        }
        if format!("{:x}",hasher.finalize())!=signed_hash{return Err("E_HASH: actual original occluder bytes do not match exact authority".into());}
        if bytes.get(..8)!=Some(&[137,80,78,71,13,10,26,10][..])||bytes.get(12..16)!=Some(b"IHDR".as_slice())
            ||bytes.get(24..26)!=Some(&[8,6][..]){
            return Err("E_CAPABILITY: admitted occlusion mask must be an original 8-bit RGBA still PNG".into());
        }
        let mut offset=8usize;
        while offset<bytes.len(){
            b.charge(1,c)?;
            let header=bytes.get(offset..offset.checked_add(8).ok_or("E_LIMIT: original occluder header")?)
                .ok_or("E_TRUNCATED: original occluder PNG chunk")?;
            if &header[4..8]==b"acTL"{return Err("E_CAPABILITY: animated occlusion masks are not one measured state".into());}
            let extent=usize::try_from(u32::from_be_bytes(header[..4].try_into()?))?;
            offset=offset.checked_add(extent).and_then(|v|v.checked_add(12)).filter(|n|*n<=bytes.len()).ok_or("E_TRUNCATED: original occluder PNG extent")?;
        }
        let width=usize::try_from(canvas.0)?;let height=usize::try_from(canvas.1)?;
        let count_=width.checked_mul(height).filter(|v|*v>0).ok_or("E_LIMIT: exact occluder canvas")?;
        let image=crate::owned_video::decode_image(&bytes,image::ImageFormat::Png,count_,count_,Some(canvas),b,c)?;
        drop(bytes);b.release(bytes_count);
        let workspace=u64::try_from(count_)?.checked_mul(24).ok_or("E_LIMIT: independent occluder connected-components workspaces")?;
        b.reserve(workspace)?;
        let mut alpha=Vec::new();alpha.try_reserve_exact(count_)?;
        let mut visible=0u64;let mut hidden=0u64;let mut unknown=0u64;
        for pixels in image.as_raw().chunks(4096){
            b.charge(u64::try_from(pixels.len())?,c)?;
            for pixel in pixels.chunks_exact(4){
                let a=pixel[3];alpha.push(a);match a{0=>visible+=1,255=>hidden+=1,_=>unknown+=1}
            }
        }
        drop(image);b.release(u64::try_from(count_)?.checked_mul(4).ok_or("E_LIMIT: decoded occluder raster release")?);
        if hidden==0||visible==0{return Err("E_EVIDENCE: actual partial occlusion needs both visible and demonstrably foreground pixels".into());}
        let max_components=count(&policy["maximumOccluderComponents"])?;
        if !(1..=256).contains(&max_components){return Err("E_LIMIT: actual occluder component count grant".into());}
        let mut components=vec![usize::MAX;count_];let mut component_count=0usize;let mut pending=Vec::new();
        pending.try_reserve_exact(count_)?;
        for index in 0..count_{
            if index%1024==0{b.charge(1024,c)?;}
            if alpha[index]!=255||components[index]!=usize::MAX{continue;}
            if component_count==max_components{return Err("E_LIMIT: actual independent occluder connected components".into());}
            components[index]=component_count;pending.push(index);
            while let Some(p)=pending.pop(){
                b.charge(16,c)?;
                for neighbor in [(p%width>0).then(||p-1),(p%width+1<width).then(||p+1),
                    (p>=width).then(||p-width),(p/width+1<height).then(||p+width)].into_iter().flatten(){
                    if alpha[neighbor]==255&&components[neighbor]==usize::MAX{components[neighbor]=component_count;pending.push(neighbor);}
                }
            }
            component_count+=1;
        }
        let max_checks=count(&policy["maximumDepthChecks"])?;let min_checks=count(&policy["minimumDepthChecksPerOccluder"])?;
        let checks=rows(&ordering["frontDepthChecks"])?;
        if !(2..=1024).contains(&max_checks)||min_checks<2||checks.len()>max_checks||checks.len()<min_checks{
            return Err("E_EVIDENCE: bounded independently observed front/back depth samples required".into());
        }
        let front_checks_bytes=u64::try_from(checks.len())?.checked_mul(112).and_then(|n|n.checked_add(4096))
            .ok_or("E_LIMIT: actual foreground sample uniqueness workspace")?;
        b.reserve(front_checks_bytes)?;
        let margin=positive(&policy["minimumFrontSeparationMetres"])?;
        let mut observed=BTreeSet::new();let mut support=vec![0usize;component_count];
        for report in checks{
            b.charge(128,c)?;
            let [x,y]=rows(&report["pixel"])?else{return Err("E_TYPE: actual exact foreground pixel".into());};
            let x=count(x)?;let y=count(y)?;
            if x>=width||y>=height||!observed.insert([x,y])||report["state"]!="measured-foreground-and-background-depth"
                ||report["evidenceRoot"]!=policy["foregroundEvidence"]{
                return Err("E_EVIDENCE: distinct measured foreground samples in the exact native target".into());
            }
            let at=y*width+x;
            if alpha[at]!=255{return Err("E_EVIDENCE: an actual front-depth sample does not land inside a certain occluder".into());}
            let a=coordinate(&report["foregroundMetres"])?;let z=coordinate(&report["backgroundMetres"])?;
            let guard=(1.+a[1].abs()+z[0].abs()+margin)*16.*f64::EPSILON;
            if a[0]<=0.||z[0]<=0.||a[0]>a[1]||z[0]>z[1]||a[1]+margin+guard>=z[0]{
                return Err("E_EVIDENCE: uncertain or reversed depth cannot establish foreground occlusion".into());
            }
            support[components[at]]+=1;
        }
        if support.iter().any(|v|*v<min_checks){return Err("E_EVIDENCE: an opaque mask component has insufficient independent front-order support".into());}
        let min_intersection=u64::try_from(count(&policy["minimumVisibleIntersectionPixels"])?)?;
        let minimum_visible_prototype=count(&policy["minimumVisiblePrototypeFractionPpm"])? as u128;
        let minimum_visible_region=count(&policy["minimumVisibleRegionFractionPpm"])? as u128;
        let minimum_quadrants=count(&policy["minimumSupportedQuadrants"])?;
        if min_intersection<4||!(1..=PPM).contains(&minimum_visible_prototype)||!(1..=PPM).contains(&minimum_visible_region)
            ||!(2..=4).contains(&minimum_quadrants){return Err("E_TYPE: conservative anti-fragment evidence minima must be explicitly enrolled".into());}
        drop(components);drop(pending);drop(support);drop(observed);
        b.release(workspace.checked_sub(u64::try_from(count_)?).and_then(|n|n.checked_add(front_checks_bytes))
            .ok_or("E_LIMIT: retained original occlusion alpha")?);
        Ok(Self{alpha,checked_components:component_count,visible,occluded:hidden,unknown,check_count:checks.len(),
            minimum_intersection:min_intersection,minimum_visible_prototype,minimum_visible_region,minimum_quadrants})
    }
}

#[cfg(test)]
fn observe(observation:&Value,catalog:&Value,canvas:(u32,u32),b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_with_image(observation,catalog,canvas,None,b,c)
}
pub(super) fn observe_with_image(observation:&Value,catalog:&Value,canvas:(u32,u32),image:Option<&image::RgbaImage>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if catalog["schema"]!="asterion.character-plate-feature-correspondence/1"||catalog["source"]!=observation["source"]||
        catalog["source"]==catalog["prototypeEvidence"]||catalog["extent"]!=json!([canvas.0,canvas.1]){
        return Err("E_BINDING: exact independent Character feature registration".into());
    }
    let minimum=count(&catalog["minimumOverlapPpm"])? as u128;
    let margin=count(&catalog["minimumSeparationPpm"])? as u128;
    if minimum==0||minimum>PPM||margin==0||margin>PPM{return Err("E_TYPE: owned feature overlap and distinction bounds".into());}
    let actual=rows(&observation["regions"])?;
    if actual.is_empty(){
        b.reserve(1024)?;
        return Ok(json!({"state":"unresolved-no-observed-components","assignments":[],"canonicalMutation":false}));
    }
    let prototypes=rows(&catalog["features"])?;
    if prototypes.is_empty(){return Err("E_TYPE: exact registered native feature catalog".into());}
    let (width,height)=(usize::try_from(canvas.0)?,usize::try_from(canvas.1)?);
    let extent=width.checked_mul(height).filter(|v|*v<=u32::MAX as usize).ok_or("E_LIMIT: actual registered feature raster")?;
    let pairs=actual.len().checked_mul(prototypes.len()).ok_or("E_LIMIT: independent Character match cells")?;
    let workspace=u64::try_from(extent)?.checked_mul(8).and_then(|v|v.checked_add((pairs as u64).checked_mul(384)?))
        .and_then(|v|v.checked_add(u64::try_from(actual.len()).ok()?.checked_mul(512)?))
        .ok_or("E_LIMIT: complete Character candidate overlap workspace")?;
    let baseline=b.live_bytes;
    b.reserve(workspace)?;
    let result=(||->Result<Value>{
        let mut owners=vec![usize::MAX;extent];
        let mut sizes=Vec::new();sizes.try_reserve_exact(actual.len())?;
        for (index,row) in actual.iter().enumerate(){
            let mut size=0usize;
            for span in rows(&row["spans"])?{
                let [y,l,r]=rows(span)? else{return Err("E_TYPE: exact actual source region span".into());};
                let row=count(y)?;let l=count(l)?;let r=count(r)?;
                if row>=height||l>=r||r>width{return Err("E_SCOPE: actual source region span outside its canvas".into());}
                b.charge(u64::try_from(r-l)?.checked_mul(8).ok_or("E_LIMIT: actual region overlap work")?,c)?;
                for owner in &mut owners[row*width+l..row*width+r]{
                    if *owner!=usize::MAX{return Err("E_INTEGRITY: unseeded source region spans are not mutually disjoint".into());}
                    *owner=index;size+=1;
                }
            }
            if size==0||size!=count(&row["visiblePixels"])?{return Err("E_INTEGRITY: actual unseeded component area".into());}
            sizes.push(u64::try_from(size)?);
        }
        let unavailable=|state:&str|json!({"state":state,"assignments":actual.iter().map(|row|
            json!({"component":row["localCandidate"],"feature":null,"state":"unresolved","possibleMatches":[]})).collect::<Vec<_>>(),
            "canonicalMutation":false,"hiddenOrUnseenFeaturesAssigned":false});
        let regional=catalog["featureRegistrations"].as_object();
        if !catalog["featureRegistrations"].is_null()&&regional.is_none_or(|v|v.len()!=prototypes.len()||!catalog["geometricRegistration"].is_null()){
            return Err("E_SCOPE: exactly one regional registration per actual competing feature and no global fallback".into());
        }
        let calibration=if !catalog["geometricRegistration"].is_null(){
            b.reserve(u64::try_from(count(&catalog["geometricRegistration"]["maximumLandmarks"])?)?.checked_mul(1024)
                .ok_or("E_LIMIT: actual retained calibration point workspaces")?)?;
            let Some(calibration)=calibrate(catalog,b,c)?else{return Ok(unavailable("unresolved-independent-geometric-registration"));};
            Some(calibration)
        }else{None};
        let occlusion=if catalog["occlusionPolicy"].is_null(){None}else{Some(Occlusion::read(catalog,canvas,b,c)?)};
        let mut visible_region_sizes=sizes.iter().map(|v|[*v,*v]).collect::<Vec<_>>();
        if let Some(occlusion)=&occlusion{
            visible_region_sizes.fill([0,0]);
            for (i,&owner) in owners.iter().enumerate(){
                if i%1024==0{b.charge(1024,c)?;}
                if owner==usize::MAX{continue;}
                match occlusion.alpha[i]{
                    0=>{visible_region_sizes[owner][0]+=1;visible_region_sizes[owner][1]+=1;},
                    255=>{},
                    _=>{visible_region_sizes[owner][1]+=1;},
                }
            }
        }
        let mut scores=Vec::<Vec<Bound>>::new();scores.try_reserve_exact(prototypes.len())?;
        let mut identities=std::collections::BTreeSet::new();
        let mut feature_proofs=serde_json::Map::new();
        for feature in prototypes{
            let id=feature["feature"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual enrolled feature")?;
            if !identities.insert(id){return Err("E_SCOPE: nonunique enrolled Character feature paths".into());}
            let regional_model=if let Some(registered)=regional{
                let scope=registered.get(id).filter(|v|v["feature"]==id).ok_or("E_BINDING: verified regional original feature identity")?;
                let Some(model)=b.with_live_scope(|b|{
                    b.reserve(u64::try_from(count(&scope["geometricRegistration"]["maximumLandmarks"])?)?.checked_mul(1024)
                        .ok_or("E_LIMIT: bounded regional measured calibration workspaces")?)?;
                    calibrate_registration(catalog,scope,b,c)
                })?else{return Ok(unavailable("unresolved-independent-regional-geometric-registration"));};
                let bytes=u64::try_from(model.held_hull.capacity())?.checked_mul(16).ok_or("E_LIMIT: actual regional hull")?;
                b.reserve(bytes)?;
                let receipt=model.payload(catalog,scope);
                let retained=crate::native_program::value_bytes(&receipt,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(retained.checked_add(512).ok_or("E_LIMIT: retained regional registration proof")?)?;
                feature_proofs.insert(id.to_string(),receipt);
                Some((model,bytes))
            }else{None};
            let active=regional_model.as_ref().map(|v|&v.0).or(calibration.as_ref());
            let baseline=b.live_bytes;
            let source=if let Some(model)=active{
                let Some(path)=registered_path(&feature["path"],model,[f64::from(canvas.0),f64::from(canvas.1)],b,c)?else{
                    // An unbounded competing feature cannot be ruled out by
                    // projecting its unsupported nominal location.
                    return Ok(unavailable("unresolved-feature-outside-heldout-registration-domain"));
                };
                Some(path)
            }else{None};
            let path_bytes=b.live_bytes.checked_sub(baseline).ok_or("E_LIMIT: native registered path accounting")?;
            let (mask,image_bytes)=raster(source.as_ref().unwrap_or(&feature["path"]),canvas.0,canvas.1,b,c)?;
            drop(source);b.release(path_bytes);
            let support=if let Some(model)=active{Some(AlphaSupport::new(&mask,model.pad,b,c)?)}else{None};
            let coverage=|x:usize,y:usize|if let Some(mask)=&support{mask.at(x,y)}else{
                let alpha=mask.get_pixel(x as u32,y as u32).0[3];(alpha==255,alpha>0)
            };
            let mut original_possible=0u64;
            let mut extent=[width,height,0,0];
            if occlusion.is_some(){
                for y in 0..height{
                    b.charge(u64::try_from(width)?.checked_mul(8).ok_or("E_LIMIT: complete registered prototype extent")?,c)?;
                    for x in 0..width{
                        if coverage(x,y).1{
                            original_possible+=1;
                            extent[0]=extent[0].min(x);extent[1]=extent[1].min(y);
                            extent[2]=extent[2].max(x);extent[3]=extent[3].max(y);
                        }
                    }
                }
            }
            let mut inside=0u64;let mut possible=0u64;
            let mut overlap=vec![[0u64;2];actual.len()];let mut spatial=vec![[0u64;4];actual.len()];
            for y in 0..height{
                b.charge(u64::try_from(width)?.checked_mul(16).ok_or("E_LIMIT: actual independent raster mask comparison")?,c)?;
                for x in 0..width{
                    let (certain,may)=coverage(x,y);
                    if !may{continue;}
                    let at=y*width+x;
                    let occluder=occlusion.as_ref().map_or(0,|mask|mask.alpha[at]);
                    // Unknown fringe cannot create positive evidence, but can
                    // still contribute to the maximum possible rival overlap.
                    if occluder==255{continue;}
                    possible+=1;
                    let positive=certain&&occluder==0;
                    if positive{inside+=1;}
                    let owner=owners[at];
                    if owner!=usize::MAX{
                        overlap[owner][1]+=1;
                        if positive{
                            overlap[owner][0]+=1;
                            if occlusion.is_some(){
                                let q=usize::from(x<=extent[0]+(extent[2]-extent[0])/2)
                                    +2*usize::from(y<=extent[1]+(extent[3]-extent[1])/2);
                                spatial[owner][q]+=1;
                            }
                        }
                    }
                }
            }
            if let Some(support)=support{let bytes=support.bytes;drop(support);b.release(bytes);}
            drop(mask);b.release(image_bytes);
            if let Some((model,bytes))=regional_model{drop(model);b.release(bytes);}
            let ranges=overlap.into_iter().zip(&sizes).zip(&visible_region_sizes).zip(spatial)
                .map(|((([lo,hi],original_region),[visible_region,possible_region]),quadrants)|{
                    let mut covered=0usize;
                    let admissible=if let Some(mask)=&occlusion{
                        let threshold=mask.minimum_intersection.div_ceil(mask.minimum_quadrants as u64);
                        covered=quadrants.iter().filter(|v|**v>=threshold).count();
                        lo>=mask.minimum_intersection&&covered>=mask.minimum_quadrants&&original_possible>0
                            &&u128::from(inside)*PPM>=u128::from(original_possible)*mask.minimum_visible_prototype
                            &&u128::from(*visible_region)*PPM>=u128::from(*original_region)*mask.minimum_visible_region
                    }else{true};
                    let upper_union=(*visible_region+inside-lo).max(1);
                    Bound{lower:[lo,(*possible_region+possible-lo).max(1)],upper:[hi.min(upper_union),upper_union],
                        admissible,definite_intersection:lo,covered_quadrants:covered}
                }).collect::<Vec<_>>();
            scores.push(ranges);
        }
        let mut assignments=Vec::new();assignments.try_reserve_exact(actual.len())?;
        for(i,row)in actual.iter().enumerate(){
            let mut unique=None;let mut count=0usize;let mut alternatives=Vec::new();
            for(j,column)in scores.iter().enumerate(){
                let own=column[i];
                let scan=actual.len().checked_add(prototypes.len()).ok_or("E_LIMIT: actual Character ambiguity comparison")?;
                b.charge(u64::try_from(scan)?.checked_mul(16).ok_or("E_LIMIT: actual Character ambiguity work")?,c)?;
                let across_features=scores.iter().enumerate().all(|(other,score)|other==j||clears_rival(own.lower,score[i].upper,margin));
                let across_components=column.iter().enumerate().all(|(other,score)|other==i||clears_rival(own.lower,score.upper,margin));
                if own.admissible&&clears_minimum(own.lower,minimum)&&across_features&&across_components{count+=1;unique=Some(j);}
                if own.upper[0]>0{
                    alternatives.push(json!({"feature":prototypes[j]["feature"],"overlapLower":own.lower,"overlapUpper":own.upper,
                        "certainVisibleIntersectionPixels":own.definite_intersection,
                        "occlusionAntiFragmentEvidence":occlusion.as_ref().map(|_|json!({"passes":own.admissible,"independentlySupportedQuadrants":own.covered_quadrants}))}));
                }
            }
            let selected=unique.filter(|_|count==1);
            assignments.push(json!({"component":row["localCandidate"],"feature":selected.map(|j|prototypes[j]["feature"].clone()),
                "state":if selected.is_some(){"candidate-registered-visible-feature"}else{"unresolved"},
                "possibleMatches":alternatives}));
        }
        if let Some(policy)=catalog.get("observedContourConstruction"){
            let raster=image.filter(|v|v.dimensions()==canvas)
                .ok_or("E_EVIDENCE: actual hash-verified target raster must be retained for editable feature construction")?;
            let observations=visible_contour::acquire(raster,&owners,occlusion.as_ref().map(|m|m.alpha.as_slice()),
                &assignments,&observation["source"],&catalog["frame"],policy,b,c)?;
            if observations.len()!=assignments.len(){return Err("E_INTEGRITY: exact native feature and observed anonymous component association".into());}
            for (record,candidate) in assignments.iter_mut().zip(observations){
                if let Some(candidate)=candidate{record["observedContourCandidate"]=candidate;}
            }
        }
        Ok(json!({"state":"independent-visible-candidates","source":catalog["source"],"prototypeEvidence":catalog["prototypeEvidence"],
            "registration":catalog["registration"],"form":catalog["form"],"representation":catalog["representation"],"prototypeDigest":catalog["prototypeDigest"],
            "scope":if regional.is_some(){"unique conservative overlap among independently checked out-of-sample same-form feature registrations"}
                else if calibration.is_some(){"unique conservative overlap after independently checked bounded out-of-sample same-form landmark registration"}
                else{"unique conservative raster overlap in independently enrolled same-form same-pixel frame"},
            "geometricRegistration":calibration.as_ref().map(|model|model.payload(catalog,catalog)),
            "featureRegistrationProofs":feature_proofs,"occlusionEvidence":occlusion.as_ref().map(|mask|mask.payload(catalog)),
            "visibleSupportOnly":occlusion.is_some(),"assignments":assignments,"canonicalMutation":false,"hiddenOrUnseenFeaturesAssigned":false}))
    })();
    b.live_bytes=baseline;
    let value=result?;
    let bytes=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(bytes.div_ceil(16)+1,c)?;b.reserve(bytes)?;Ok(value)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_unseeded_components_need_mutual_unique_observed_feature_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let observation=json!({"source":"actual-observation","regions":[
            {"localCandidate":"one","visiblePixels":4,"spans":[[1,1,3],[2,1,3]]},
            {"localCandidate":"two","visiblePixels":4,"spans":[[1,5,7],[2,5,7]]}]});
        let path=|x:usize|json!({"id":format!("feature-{x}"),"closed":true,"points":[[x,1],[x+2,1],[x+2,3],[x,3]]});
        let mut catalog=json!({"schema":"asterion.character-plate-feature-correspondence/1","source":"actual-observation",
            "prototypeEvidence":"original-independent","extent":[8,4],"minimumOverlapPpm":500000,"minimumSeparationPpm":100000,
            "features":[{"feature":"known-left","path":path(1)},{"feature":"known-right","path":path(5)}]});
        let good=observe(&observation,&catalog,(8,4),&mut b,&c).unwrap();
        assert_eq!(good["assignments"][0]["feature"],"known-left");
        assert_eq!(good["assignments"][1]["feature"],"known-right");
        catalog["features"][1]["path"]=path(1);
        let ambiguous=observe(&observation,&catalog,(8,4),&mut b,&c).unwrap();
        assert_eq!(ambiguous["assignments"][0]["state"],"unresolved");
        assert_eq!(ambiguous["assignments"][1]["state"],"unresolved");
        assert_eq!(ambiguous["canonicalMutation"],false);
    }
    #[test]
    fn exact_independent_registration_binds_offset_scaled_real_paths_and_abstains_outside_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source="actual-observation-pixel-source";
        let span_rows=|x:usize,y:usize|(y..y+20).map(|p|json!([p,x,x+20])).collect::<Vec<_>>();
        let observation=json!({"source":source,"regions":[
            {"localCandidate":"first","visiblePixels":400,"spans":span_rows(20,22)},
            {"localCandidate":"second","visiblePixels":400,"spans":span_rows(56,56)}]});
        let path=|x:usize,y:usize|json!({"id":format!("feature-{x}-{y}"),"closed":true,"points":[[x,y],[x+10,y],[x+10,y+10],[x,y+10]]});
        let landmarks=|group:&str,coordinates:[[usize;2];4]|coordinates.into_iter().enumerate().map(|(i,[x,y])|json!({
            "landmark":format!("{group}-{i}"),"prototypePoint":[x,y],"observedPoint":[2*x+4,2*y+6],
            "state":"measured-visible","uncertaintyPixels":0.02,"sourceWork":group,"evidenceRoot":format!("evidence-{group}"),
            "captureLineage":[format!("capture-{group}")] })).collect::<Vec<_>>();
        let mut catalog=json!({"schema":"asterion.character-plate-feature-correspondence/1","source":source,
            "prototypeEvidence":"signed-other-prototype","prototypeDigest":"exact-enrolled-prototype","form":"signed-form","registration":"real-registration",
            "frame":"observed-pixels","extent":[96,96],"minimumOverlapPpm":350000,"minimumSeparationPpm":20000,
            "calibrationHandle":{"namespace":"registered-namespace","revision":"exact-reg-revision","object":"registered-namespace:calibration"},
            "geometricRegistration":{"mode":"bounded-positive-scale-plus-translation","targetFrame":"observed-pixels","targetExtent":[96,96],
                "prototypeFrame":"native-pixels","prototypeExtent":[48,48],"prototypeDigest":"exact-enrolled-prototype","form":"signed-form",
                "calibrationEvidence":"enrolled-separate-registration","fitEvidence":["evidence-fit"],"heldoutEvidence":["evidence-heldout"],
                "maximumLandmarks":12,"minimumScale":1.8,"maximumScale":2.2,"maximumFitErrorPixels":0.1,"maximumHeldoutErrorPixels":0.1,
                "minimumNormalizedLandmarkSpread":0.05,"maximumRasterPaddingPixels":4},
            "verifiedCalibration":{"schema":"asterion.character-controlled-plate-landmarks/1","registration":"real-registration",
                "measurementBasis":"independently-reviewed-visible-landmark-locations","sampleConvention":"top-left-pixel-centres",
                "observationSourceSha256":source,"prototypeEvidence":"signed-other-prototype","evidenceRoot":"enrolled-separate-registration",
                "targetFrame":"observed-pixels","targetExtent":[96,96],"prototypeFrame":"native-pixels","prototypeExtent":[48,48],
                "prototypeDigest":"exact-enrolled-prototype","form":"signed-form",
                "fit":landmarks("fit",[[2,2],[44,2],[44,44],[2,44]]),"heldout":landmarks("heldout",[[4,4],[42,4],[42,42],[4,42]])},
            "features":[{"feature":"known-first","path":path(8,8)},{"feature":"known-second","path":path(26,25)}]});
        let good=observe(&observation,&catalog,(96,96),&mut b,&c).unwrap();
        assert_eq!(good["assignments"][0]["feature"],"known-first");
        assert_eq!(good["assignments"][1]["feature"],"known-second");
        // Actual different local projections on the same target plate;
        // one whole-image transform cannot represent both captures.
        let mut regional=catalog.clone();
        for key in ["geometricRegistration","verifiedCalibration","calibrationHandle"]{
            regional.as_object_mut().unwrap().remove(key);
        }
        let mut actual=observation.clone();
        actual["regions"][1]["spans"]=json!(span_rows(60,56));
        for (feature,shift) in [("known-first",0),("known-second",4)]{
            let name=format!("original-plane-{feature}");
            let mut witness=catalog["verifiedCalibration"].clone();
            witness["feature"]=json!(feature);
            witness["registration"]=json!(name);
            for role in ["fit","heldout"]{
                for row in witness[role].as_array_mut().unwrap(){
                    row["observedPoint"][0]=json!(row["observedPoint"][0].as_u64().unwrap()+shift);
                }
            }
            regional["featureRegistrations"][feature]=json!({"feature":feature,"registration":name,
                "calibrationHandle":catalog["calibrationHandle"],"geometricRegistration":catalog["geometricRegistration"],
                "verifiedCalibration":witness});
        }
        let local=observe(&actual,&regional,(96,96),&mut b,&c).unwrap();
        assert_eq!(local["assignments"][0]["feature"],"known-first");
        assert_eq!(local["assignments"][1]["feature"],"known-second");
        assert_eq!(local["featureRegistrationProofs"].as_object().unwrap().len(),2);
        regional["featureRegistrations"]["known-second"]["verifiedCalibration"]["feature"]=json!("known-first");
        assert!(observe(&actual,&regional,(96,96),&mut b,&c).is_err());

        let received=&good["geometricRegistration"];
        assert!((received["offsetPixels"][0].as_f64().unwrap()-4.).abs()<1e-10);
        assert!((received["offsetPixels"][1].as_f64().unwrap()-6.).abs()<1e-10);
        assert!((received["scale"].as_f64().unwrap()-2.).abs()<1e-10);
        assert_eq!(good["geometricRegistration"]["rasterUncertaintyPaddingPixels"],2);

        let mut rotated=catalog.clone();
        rotated["geometricRegistration"]["mode"]=json!("bounded-proper-planar-similarity");
        rotated["geometricRegistration"]["maximumRotationRadians"]=json!(2.);
        for part in ["fit","heldout"]{
            for row in rotated["verifiedCalibration"][part].as_array_mut().unwrap(){
                let [x,y]=coordinate(&row["prototypePoint"]).unwrap();
                row["observedPoint"]=json!([94.-2.*y,4.+2.*x]);
            }
        }
        let calibration=calibrate(&rotated,&mut b,&c).unwrap().unwrap();
        assert!((calibration.rotation.unwrap()-std::f64::consts::FRAC_PI_2).abs()<1e-10);
        let actual=position_registered(&json!([10.,20.]),&calibration,[96.,96.],&mut b,&c).unwrap().unwrap();
        let actual=coordinate(&actual).unwrap();
        assert!((actual[0]-54.).abs()<1e-8&&(actual[1]-24.).abs()<1e-8);
        rotated["geometricRegistration"]["maximumRotationRadians"]=json!(1.);
        assert!(calibrate(&rotated,&mut b,&c).unwrap().is_none());
        rotated["geometricRegistration"]["mode"]=json!("bounded-proper-planar-affine");
        rotated["geometricRegistration"]["maximumRotationRadians"]=json!(2.);
        rotated["geometricRegistration"]["maximumPrincipalStretchRatio"]=json!(2.);
        for part in ["fit","heldout"]{
            for row in rotated["verifiedCalibration"][part].as_array_mut().unwrap(){
                let [x,y]=coordinate(&row["prototypePoint"]).unwrap();
                row["observedPoint"]=json!([10.+1.5*x+0.25*y,10.-0.125*x+1.25*y]);
            }
        }
        // The similarity fixture's signed 1.8--2.2 stretch interval
        // does not admit this different affine original (both principal
        // stretches are below 1.8). Preserve the rejection, then grant
        // the intended separately authored affine study its own bounds.
        assert!(calibrate(&rotated,&mut b,&c).unwrap().is_none());
        rotated["geometricRegistration"]["minimumScale"]=json!(1.0);
        rotated["geometricRegistration"]["maximumScale"]=json!(2.0);
        let model=calibrate(&rotated,&mut b,&c).unwrap().unwrap();
        let actual=position_registered(&json!([10.,20.]),&model,[96.,96.],&mut b,&c).unwrap().unwrap();
        let actual=coordinate(&actual).unwrap();
        assert!((actual[0]-30.).abs()<1e-8&&(actual[1]-33.75).abs()<1e-8);
        rotated["geometricRegistration"]["maximumPrincipalStretchRatio"]=json!(1.);
        assert!(calibrate(&rotated,&mut b,&c).unwrap().is_none());


        let mut rejected=catalog.clone();
        rejected["verifiedCalibration"]["heldout"][0]["observedPoint"]=json!([15,20]);
        let weak=observe(&observation,&rejected,(96,96),&mut b,&c).unwrap();
        assert_eq!(weak["state"],"unresolved-independent-geometric-registration");
        assert!(weak["assignments"][0]["feature"].is_null());
        rejected["verifiedCalibration"]["heldout"][0]["sourceWork"]=json!("fit");
        assert!(observe(&observation,&rejected,(96,96),&mut b,&c).is_err());
        catalog["features"][0]["path"]=path(1,1);
        let extrapolated=observe(&observation,&catalog,(96,96),&mut b,&c).unwrap();
        assert_eq!(extrapolated["state"],"unresolved-feature-outside-heldout-registration-domain");
        assert!(extrapolated["assignments"].as_array().unwrap().iter().all(|v|v["feature"].is_null()));
    }

}

#[cfg(test)]
mod independent_occlusion_tests{
    use super::*;
    fn catalog_with_mask(fragment:bool)->Value{
        let width=24usize;let height=16usize;
        let mut pixels=vec![0u8;width*height*4];
        // Feature spans x=2..16 and y=3..13. A real foreground panel covers
        // either its right part or all but a small accidental fragment.
        let start=if fragment{4}else{10};
        for y in 2..14{for x in start..18{pixels[(y*width+x)*4+3]=255;}}
        pixels[(2*width+18)*4+3]=127;
        let bytes=crate::owned_codec::png(&pixels,width,height).unwrap();
        let hash=format!("{:x}",Sha256::digest(&bytes));
        let check=|x:usize,y:usize|json!({"pixel":[x,y],"foregroundMetres":[1.10,1.12],"backgroundMetres":[1.80,1.85],
            "state":"measured-foreground-and-background-depth","evidenceRoot":"exact-independent-foreground-depth"});
        json!({"schema":"asterion.character-plate-feature-correspondence/1","source":"actual-source",
            "prototypeEvidence":"signed-independent-native-shape","prototypeDigest":"exact-prototype-digest","registration":"signed-registration",
            "form":"known-form","frame":"target-px","extent":[width,height],"minimumOverlapPpm":500000,"minimumSeparationPpm":100000,
            "foregroundHandle":{"revision":"actual-foreground-revision"},"maskHandle":{"revision":"exact-alpha-original-revision"},
            "occlusionPolicy":{"foregroundEvidence":"exact-independent-foreground-depth","maskSha256":hash,"encodedMaskBytes":bytes.len(),
                "maximumDepthChecks":12,"minimumDepthChecksPerOccluder":2,"maximumOccluderComponents":2,"minimumVisibleIntersectionPixels":20,
                "minimumVisiblePrototypeFractionPpm":350000,"minimumVisibleRegionFractionPpm":600000,"minimumSupportedQuadrants":2,
                "minimumFrontSeparationMetres":0.1},
            "verifiedForegroundOrder":{"schema":"asterion.character-plate-observed-foreground-order/1",
                "state":"independent-visible-foreground-over-signed-plate","depthConvention":"registered-near-to-far-metric-intervals/1",
                "backgroundScope":"all-registered-feature-candidates-in-the-same-plate-plane","coverageConvention":"whole-component-certified-foreground-order",
                "sourceSha256":"actual-source","prototypeDigest":"exact-prototype-digest","registration":"signed-registration","form":"known-form",
                "frame":"target-px","extent":[width,height],"evidenceRoot":"exact-independent-foreground-depth","maskSha256":hash,
                "frontDepthChecks":[check(start+1,4),check(start+2,10)]},"verifiedOcclusionImage":{"nativeBytes":bytes},
            "features":[{"feature":"known-brick","path":{"id":"genuine-prototype","closed":true,"points":[[2,3],[16,3],[16,13],[2,13]]}}]})
    }
    fn visible_region(end:usize)->Value{
        json!({"source":"actual-source","regions":[{"localCandidate":"partially-visible","visiblePixels":(end-2)*10,
            "spans":(3..13).map(|p|json!([p,2,end])).collect::<Vec<_>>()}]})
    }
    #[test]
    fn exclusively_observed_visible_domain_matches_but_an_accidental_small_fragment_is_not_promoted(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let full=catalog_with_mask(false);
        let good=observe(&visible_region(10),&full,(24,16),&mut b,&cancel).unwrap();
        assert_eq!(good["assignments"][0]["feature"],"known-brick");
        assert_eq!(good["assignments"][0]["possibleMatches"][0]["certainVisibleIntersectionPixels"],80);
        assert!(good["occlusionEvidence"]["hiddenOrUnknownShapeAuthority"].is_null());
        assert_eq!(good["occlusionEvidence"]["undeterminedBoundaryPixels"],1);
        let small=observe(&visible_region(4),&catalog_with_mask(true),(24,16),&mut b,&cancel).unwrap();
        assert_eq!(small["assignments"][0]["state"],"unresolved");
        assert_eq!(small["assignments"][0]["possibleMatches"][0]["overlapUpper"],json!([20,20]));
        assert_eq!(small["assignments"][0]["possibleMatches"][0]["occlusionAntiFragmentEvidence"]["passes"],false);
        assert_eq!(small["canonicalMutation"],false);
    }
    #[test]
    fn caller_or_unobserved_occlusion_does_not_override_original_authority(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut reordered=catalog_with_mask(false);
        reordered["verifiedForegroundOrder"]["frontDepthChecks"][1]["backgroundMetres"]=json!([0.75,0.88]);
        assert!(observe(&visible_region(10),&reordered,(24,16),&mut b,&cancel).is_err());
        let mut tampered=catalog_with_mask(false);
        tampered["verifiedOcclusionImage"]["nativeBytes"][0]=json!(0);
        assert!(observe(&visible_region(10),&tampered,(24,16),&mut b,&cancel).is_err());
        let mut weak=catalog_with_mask(false);
        weak["occlusionPolicy"]["minimumDepthChecksPerOccluder"]=json!(3);
        assert!(observe(&visible_region(10),&weak,(24,16),&mut b,&cancel).is_err());
    }
}
