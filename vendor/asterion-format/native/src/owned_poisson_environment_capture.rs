//! Reconstruct a bounded scene-linear two-hemisphere environment from
//! separately calibrated, unobstructed matte reference observations. Actual
//! received gain is then evaluated against each captured or reopened surface,
//! including geometric occlusion, not copied from the calibration card.
use super::{array,count,dot,positive,vector,Budget,Bvh,Interval,Point,Policy,Ray,Result,SceneFace,Value};
use crate::owned_mechanics::interval::Range;
use serde_json::json;
use std::{cell::Cell,collections::BTreeSet,sync::atomic::AtomicBool};
const SCALE:&str="registered-Lambertian-white-reference";

pub(super) struct Environment<'a>{
    pub(super) calibration:&'a str,pub(super) exposure:&'a str,
    up:Point,sky:[Range;3],ground:[Range;3],selected_sky:Point,selected_ground:Point,
    samples:usize,max_rays:u64,rays:Cell<u64>,quadrature_error:f64,
    radiance_error:&'a [Value],unclipped:&'a [Value],reference_fit:usize,reference_heldout:usize,
}
#[derive(Clone,Copy)]
struct Probe{w:Range,target:[Range;3],accept:[Range;3],heldout:bool}
fn unit(v:Point)->Result<Point>{
    let n=v[0].hypot(v[1]).hypot(v[2]);
    if !n.is_finite()||n<1e-8{return Err("E_EVIDENCE: finite directional environment support".into());}
    Ok(v.map(|v|v/n))
}
fn cross(a:Point,b:Point)->Point{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
impl<'a> Environment<'a>{
    pub(super) fn read(source:&'a Value,frame:&Value,n:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if source["schema"]!="asterion.registered-matte-environment-transfer/1"||source["reflectanceScale"]!=SCALE||
            &source["metricFrame"]!=frame||source["diffuseEnvironmentOnly"]!=true||
            source.as_object().is_none_or(|v|v.len()!=16){
            return Err("E_EVIDENCE: complete isolated environment observation in the actual shared metric frame".into());
        }
        let calibration=super::super::digest(&source["calibrationSha256"])?;
        let exposure=source["illuminationIdentity"].as_str().filter(|v|!v.is_empty()&&v.len()<=p.label_bytes)
            .ok_or("E_EVIDENCE: actual original environmental illumination identity")?;
        let up:Point=vector(&source["worldUp"])?;
        if (dot(up,up)-1.).abs()>1e-7{return Err("E_EVIDENCE: independently measured world environment axis".into());}
        let up=unit(up)?;
        let samples=count(&source["samples"])?;
        let max_rays=source["maximumRays"].as_u64().filter(|v|(1..=8_000_000).contains(v))
            .ok_or("E_LIMIT: native environment calibration ray grant")?;
        let sigma=positive(&source["maximumRadianceSigma"])?;
        let min_separation=positive(&source["minimumReferenceAxisCosineSeparation"])?;
        let max_width=positive(&source["maximumCompatibleRadianceWidth"])?;
        let quadrature_error=positive(&source["maximumQuadratureAbsoluteGainError"])?;
        if !(4..=128).contains(&samples)||u64::try_from(samples)?>max_rays||sigma>10.||min_separation>=2.||quadrature_error>1.{
            return Err("E_AUTHORITY: calibrated environmental radiometry and renderer sampling limits".into());
        }
        let radiance_error=array(&source["radianceSigma"])?;let unclipped=array(&source["unclipped"])?;
        if radiance_error.len()!=n||unclipped.len()!=n{return Err("E_EVIDENCE: exact co-registered environmental radiance lattice".into());}
        let (sky,ground,selected_sky,selected_ground,reference_fit,reference_heldout)=b.with_live_scope(|b|{
            let refs=array(&source["referencePatches"])?;
            if refs.len()<3{return Err("E_EVIDENCE: separate fitting and withheld matte reference orientations".into());}
            b.reserve(u64::try_from(refs.len())?.checked_mul(528).ok_or("E_LIMIT: actual environment reference measurements")?)?;
            let mut unique=BTreeSet::new();let mut probes=Vec::new();probes.try_reserve_exact(refs.len())?;
            for reference in refs{
                b.charge(448,c)?;
                if reference.as_object().is_none_or(|v|v.len()!=7)||reference["unobstructedMatteDiffuseOnly"]!=true{
                    return Err("E_EVIDENCE: isolated calibrated known-albedo reference plate".into());
                }
                let id=reference["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=p.label_bytes).ok_or("E_EVIDENCE: exact reference patch identity")?;
                if !unique.insert(id){return Err("E_EVIDENCE: reference patch repeated across calibration partitions".into());}
                let heldout=match reference["partition"].as_str(){Some("fit")=>false,Some("heldout")=>true,
                    _=>return Err("E_EVIDENCE: explicit environment reference fit and withheld partitions".into())};
                let normal=vector(&reference["normal"])?;
                if (dot(normal,normal)-1.).abs()>1e-7{return Err("E_EVIDENCE: registered reference patch normal".into());}
                let cosine=dot(up,unit(normal)?).clamp(-1.,1.);
                // Closed-form normalized cosine integral for the upper
                // hemisphere, on an unobstructed calibrated reference plane.
                let w=Range::exact(1.).add(Range::exact(cosine)).mul(Range::exact(0.5));
                let rho:Point=vector(&reference["knownLinearReflectance"])?;
                let measured:Point=vector(&reference["linearRadiance"])?;
                let errors:Point=vector(&reference["radianceSigma"])?;
                let mut target=[Range::exact(0.);3];let mut accept=target;
                for k in 0..3{
                    if !(0. ..=1.).contains(&rho[k])||rho[k]==0.||errors[k]<=0.||measured[k]<0.{
                        return Err("E_EVIDENCE: calibrated positive matte response and original channel uncertainty".into());
                    }
                    let d=Range::exact(errors[k]).mul(Range::exact(sigma));
                    let y=Range::exact(measured[k]);let a=Range::exact(rho[k]);
                    let lo=y.sub(d).div(a);let hi=y.add(d).div(a);
                    target[k]=Range::interval(lo.low.max(0.),hi.high);
                    accept[k]=Range::interval(lo.high.max(0.),hi.low);
                    if !target[k].defined||!accept[k].defined{return Err("E_EVIDENCE: finite original calibration support".into());}
                }
                probes.push(Probe{w,target,accept,heldout});
            }
            let fitting=probes.iter().filter(|v|!v.heldout);
            let lo=fitting.clone().min_by(|a,z|a.w.low.total_cmp(&z.w.low)).ok_or("E_EVIDENCE: environmental fitting reference")?;
            let hi=fitting.clone().max_by(|a,z|a.w.high.total_cmp(&z.w.high)).ok_or("E_EVIDENCE: environmental fitting reference")?;
            let separation=hi.w.sub(lo.w);
            if !separation.defined||separation.low<=0.5*min_separation{
                return Err("E_UNIDENTIFIED: measured reference planes cannot distinguish sky and ground radiance".into());
            }
            let one=Range::exact(1.);
            let mut sky=[Range::exact(0.);3];let mut ground=sky;
            for k in 0..3{
                let upper=hi.target[k].mul(one.sub(lo.w)).sub(lo.target[k].mul(one.sub(hi.w))).div(separation);
                let lower=lo.target[k].mul(hi.w).sub(hi.target[k].mul(lo.w)).div(separation);
                sky[k]=Range::interval(upper.low.max(0.),upper.high);
                ground[k]=Range::interval(lower.low.max(0.),lower.high);
                if [sky[k],ground[k]].into_iter().any(|x|!x.defined||x.high>1e6||x.high-x.low>max_width){
                    return Err("E_UNIDENTIFIED: absolute original sky and ground radiance intervals are not sufficiently resolved".into());
                }
            }
            let selected=|x:[Range;3]|x.map(|v|f64::from((v.low+(v.high-v.low)*0.5)as f32));
            let selected_sky=selected(sky);let selected_ground=selected(ground);
            let mut reference_heldout=0usize;let mut withheld_orientation=false;
            for reference in &probes{
                b.charge(128,c)?;
                if reference.heldout{
                    reference_heldout+=1;
                    withheld_orientation|=reference.w.low>lo.w.high+1e-6&&reference.w.high<hi.w.low-1e-6||
                        reference.w.high<lo.w.low-1e-6||reference.w.low>hi.w.high+1e-6;
                }
                for k in 0..3{
                    let replay=reference.w.mul(Range::exact(selected_sky[k])).add(one.sub(reference.w).mul(Range::exact(selected_ground[k])));
                    if !replay.defined||replay.low<reference.accept[k].low||replay.high>reference.accept[k].high{
                        return Err("E_UNACCEPTED: measured fit or withheld reference rejects the recovered editable environment".into());
                    }
                }
            }
            if reference_heldout==0||!withheld_orientation{
                return Err("E_EVIDENCE: no separate original matte reference at an independently oriented normal".into());
            }
            Ok((sky,ground,selected_sky,selected_ground,fitting.count(),reference_heldout))
        })?;
        Ok(Self{calibration,exposure,up,sky,ground,selected_sky,selected_ground,samples,max_rays,rays:Cell::new(0),
            quadrature_error,radiance_error,unclipped,reference_fit,reference_heldout})
    }
    pub(super) fn scale(&self)->&'static str{SCALE}
    pub(super) fn valid(&self,pixel:usize)->Result<bool>{
        self.unclipped[pixel].as_bool().ok_or_else(||"E_EVIDENCE: exact environmental clipping map".into())
    }
    pub(super) fn report(&self)->Value{
        json!({"calibrationSha256":self.calibration,"illuminationIdentity":self.exposure,
            "calibrationFitPatches":self.reference_fit,"independentCalibrationCheckPatches":self.reference_heldout,
            "skyRadianceEnclosure":self.sky.map(|v|[v.low,v.high]),"groundRadianceEnclosure":self.ground.map(|v|[v.low,v.high]),
            "renderLighting":{"ambient":[0,0,0],"hemisphere":[0,0,0],"directional":[],"exposure":1,"toneMap":"linear",
                "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":self.max_rays,
                    "maximumIntersectionsPerRay":1,"surfaceBiasMetres":0,
                    "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1",
                        "worldUp":self.up,"skyRadiance":self.selected_sky,"groundRadiance":self.selected_ground,"samples":self.samples}}},
            "scope":"calibrated diffuse sky/ground, exact observed geometry visibility and bounded cosine sampling; not recovered arbitrary interreflection"})
    }
    pub(super) fn response(&self,face:&SceneFace,face_index:usize,point:Point,weights:Point,pixel:usize,
        tree:&Bvh,b:&mut Budget,c:&AtomicBool)->Result<Option<(Point,Point,Point)>>{
        let geom=unit(cross(std::array::from_fn(|k|face.points[1][k]-face.points[0][k]),
            std::array::from_fn(|k|face.points[2][k]-face.points[0][k])))?;
        let normal=face.normals.map(|v|std::array::from_fn(|i|dot(weights,v.map(|n|n[i])))).unwrap_or(geom);
        let normal=unit(normal)?;
        if dot(normal,geom)<=0.{return Ok(None);}
        let axis=if normal[1].abs()<0.9{[0.,1.,0.]}else{[1.,0.,0.]};
        let tangent=unit(cross(axis,normal))?;let bitangent=cross(normal,tangent);
        let mut visible=[0usize;2];
        for i in 0..self.samples{
            b.charge(320,c)?;
            let r2=(i as f64+0.5)/self.samples as f64;
            let angle=i as f64*2.399_963_229_728_653;let r=libm::sqrt(r2);
            let (u,v,z)=(r*libm::cos(angle),r*libm::sin(angle),libm::sqrt(1.-r2));
            let direction=unit(std::array::from_fn(|j|u*tangent[j]+v*bitangent[j]+z*normal[j]))?;
            if dot(geom,direction)<=0.{continue;}
            let next=self.rays.get().checked_add(1).filter(|v|*v<=self.max_rays).ok_or("E_RESOURCE_EXHAUSTED: exact recovered environment transport ray grant")?;
            self.rays.set(next);
            if tree.closest(Ray{origin:point,direction},Interval::open(0.,f64::INFINITY),&[face_index],b,c)?.is_none(){
                visible[usize::from(dot(self.up,direction)<0.)]+=1;
            }
        }
        let fractions=visible.map(|v|v as f64/self.samples as f64);
        let mut center=[0.;3];let mut error=[0.;3];
        let radiance_error:Point=vector(&self.radiance_error[pixel])?;
        for k in 0..3{
            if radiance_error[k]<=0.{return Err("E_EVIDENCE: actual original matte radiance uncertainty".into());}
            center[k]=fractions[0]*self.selected_sky[k]+fractions[1]*self.selected_ground[k];
            let estimate=self.sky[k].mul(Range::exact(fractions[0])).add(self.ground[k].mul(Range::exact(fractions[1])));
            error[k]=(center[k]-estimate.low).abs().max((estimate.high-center[k]).abs())+self.quadrature_error;
            if !estimate.defined||!center[k].is_finite()||!error[k].is_finite()||center[k]<=error[k]+radiance_error[k]{
                return Ok(None);
            }
        }
        Ok(Some((center,error,radiance_error)))
    }
}
