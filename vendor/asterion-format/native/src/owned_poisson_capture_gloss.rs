//! Learn an ordinary editable dielectric GGX roughness from independent
//! independently calibrated RGB-D originals, using the existing fitted diffuse field
//! and exact visible geometry. Never infer a speculative lobe from diffuse or
//! display radiance alone.
use super::{array,count,dot,positive,vector,Budget,Bvh,Capture,Interval,Point,Policy,Ray,Result,Sample,SceneFace,Value};
use crate::owned_mechanics::interval::{sqrt_range,Range};
use serde_json::json;
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
const MIN_NATIVE_ROUGHNESS:f64=0.04;
#[path="owned_poisson_colored_gloss.rs"]mod colored;

#[derive(Clone,Copy)]
enum Emitter{
    Directional{direction:Point,radiance:Point},
    Positional{position:Point,intensity:Point,range:Option<f64>,cone:Option<(Point,f64,f64)>},
}
pub(super) struct Incident{
    pub(super) direction:Point,pub(super) radiance:Point,pub(super) visibility_ray:Ray,pub(super) visibility_interval:Interval,
}
struct RegisteredEmitter<'a>{light:Emitter,identity:&'a str,calibration:&'a str}
pub(super) struct Observation<'a>{
    pub(super) calibration:&'a str,pub(super) illuminant:&'a str,emitters:Vec<RegisteredEmitter<'a>>,
    pub(super) clipped:&'a [Value],pub(super) sigma:&'a [Value],
}
fn unit(v:Point)->Result<Point>{
    let length=v[0].hypot(v[1]).hypot(v[2]);
    if !length.is_finite()||length<1e-8{return Err("E_EVIDENCE: independently observed nondegenerate optical direction".into());}
    Ok(v.map(|n|n/length))
}
impl<'a> Observation<'a>{
    pub(super) fn read(record:&'a Value,original:&Value,receipt:&Value,p:&Policy,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let (bank,positional)=match record["schema"].as_str(){
            Some("asterion.registered-directional-linear-gloss/1")=>(false,false),
            Some("asterion.registered-positional-linear-gloss/1")=>(false,true),
            Some("asterion.registered-simultaneous-light-gloss/1")=>(true,true),
            _=>return Err("E_EVIDENCE: original calibrated angular illumination".into()),
        };
        let convention=if positional{"absolute-radiant-intensity-per-steradian"}else{"absolute-directional-radiance-before-cosine"};
        if record.as_object().is_none_or(|fields|fields.len()!=if bank{8}else if positional{12}else{10})||
            (!bank&&record["irradianceConvention"]!=convention)||record["ambientAndUnmodeledLightAbsent"]!=true{
            return Err("E_EVIDENCE: original reflectance capture needs calibrated absolute illumination and controlled background".into());
        }
        let calibration=super::super::digest(&record["calibrationSha256"])?;
        let illuminant=record["illuminationIdentity"].as_str().filter(|v|!v.is_empty()&&v.len()<=p.label_bytes)
            .ok_or("E_EVIDENCE: exact original gloss illuminant identity")?;
        let light_frame=record["metricFrame"].as_str().filter(|v|!v.is_empty()&&v.len()<=p.label_bytes)
            .ok_or("E_FRAME: exact actual gloss lamp metric frame")?;
        let registration=if receipt["frame"]==light_frame{None}else{
            let transform=&receipt["calibrationRegistration"];
            if original["value"]["frame"]!=light_frame||transform["schema"]!="asterion.verified-depth-frame-registration/1"||
                transform["exactOriginalSha256"]!=original["sha256"]||transform["sourceFrame"]!=light_frame||
                transform["targetFrame"]!=receipt["frame"]||transform["registeredProjection"]!=receipt["camera"]{
                return Err("E_FRAME: local original light direction requires the same verified proper metric registration as its camera".into());
            }
            let rows=array(&transform["alignment"]["rotation"])?;
            if rows.len()!=3{return Err("E_FRAME: actual original directional frame rotation".into());}
            let rotation:[Point;3]=[vector(&rows[0])?,vector(&rows[1])?,vector(&rows[2])?];
            let det=rotation[0][0]*(rotation[1][1]*rotation[2][2]-rotation[1][2]*rotation[2][1])
                -rotation[0][1]*(rotation[1][0]*rotation[2][2]-rotation[1][2]*rotation[2][0])
                +rotation[0][2]*(rotation[1][0]*rotation[2][1]-rotation[1][1]*rotation[2][0]);
            if (det-1.).abs()>1e-5||(0..3).any(|i|(0..3).any(|j|(dot(rotation[i],rotation[j])-if i==j{1.}else{0.}).abs()>1e-5)){
                return Err("E_FRAME: actual registered directional optics requires a proper rigid rotation".into());
            }
            let translation=if positional{vector(&transform["alignment"]["translationMetres"])?}else{[0.;3]};
            Some((rotation,translation))
        };
        let direction=|source:Point|->Result<Point>{
            if (dot(source,source)-1.).abs()>1e-7{return Err("E_EVIDENCE: actual measured lamp axis unit norm".into());}
            unit(registration.map_or(source,|(rotation,_)|rotation.map(|axis|dot(axis,source))))
        };
        let parse=|record:&Value,positional:bool|->Result<Emitter>{
        let power:Point=vector(if positional{&record["linearRadiantIntensity"]}else{&record["linearRadiance"]})?;
        if power.iter().any(|v|*v<=0.){return Err("E_EVIDENCE: all controlled lamp channels must be independently measured and positive".into());}
        if positional{
            if record.get("rangeMetres").is_none()||record.get("spot").is_none(){
                return Err("E_EVIDENCE: independently calibrated positional range and cone or explicit nulls".into());
            }
            let source=vector(&record["positionMetres"])?;
            let position:Point=registration.map_or(source,|(rotation,translation)|
                std::array::from_fn(|i|dot(rotation[i],source)+translation[i]));
            if position.iter().any(|n|!n.is_finite()){return Err("E_FRAME: finite registered position of measured lamp".into());}
            let range=record.get("rangeMetres").filter(|v|!v.is_null()).map(positive).transpose()?;
            let cone=record.get("spot").filter(|v|!v.is_null()).map(|spot|->Result<_>{
                if spot.as_object().is_none_or(|v|v.len()!=3){return Err("E_EVIDENCE: complete original spot calibration".into());}
                let axis=direction(vector(&spot["directionFromLight"])?)?;
                let inner=spot["cosInner"].as_f64().filter(|v|(0. ..=1.).contains(v)).ok_or("E_RANGE: calibrated inner cone cosine")?;
                let outer=spot["cosOuter"].as_f64().filter(|v|(0. ..inner).contains(v)).ok_or("E_RANGE: calibrated outer cone cosine")?;
                Ok((axis,inner,outer))
            }).transpose()?;
            Ok(Emitter::Positional{position,intensity:power,range,cone})
        }else{Ok(Emitter::Directional{direction:direction(vector(&record["directionToLight"])?)?,radiance:power})}
        };
        let declared=if bank{
            let declared=array(&record["emitters"])?;
            if declared.len()<2{return Err("E_EVIDENCE: simultaneous original must carry multiple calibrated emitters".into());}
            declared.as_slice()
        }else{std::slice::from_ref(record)};
        b.reserve(u64::try_from(declared.len())?.checked_mul(256).ok_or("E_LIMIT: retained original calibrated illumination bank")?)?;
        let mut emitters=Vec::new();emitters.try_reserve_exact(declared.len())?;
        let mut identities=BTreeSet::new();
        for source in declared{
            b.charge(320,c)?;
            let (positional,identity,calibration)=if bank{
                let positional=match source["kind"].as_str(){
                    Some("directional")=>false,Some("point"|"spot")=>true,
                    _=>return Err("E_EVIDENCE: actual bank emitter is directional, point or spot".into()),
                };
                let fields=if positional{8}else{6};
                let convention=if positional{"absolute-radiant-intensity-per-steradian"}else{"absolute-directional-radiance-before-cosine"};
                if source.as_object().is_none_or(|v|v.len()!=fields)||source["irradianceConvention"]!=convention||
                    positional&&((source["kind"]=="spot")!=source["spot"].is_object()){
                    return Err("E_EVIDENCE: exact independently metered emitter kind and unit convention".into());
                }
                let identity=source["emitterIdentity"].as_str().filter(|v|!v.is_empty()&&v.len()<=p.label_bytes)
                    .ok_or("E_EVIDENCE: persistent exact bank emitter identity")?;
                (positional,identity,super::super::digest(&source["calibrationSha256"])?)
            }else{(positional,illuminant,calibration)};
            if !identities.insert(identity){return Err("E_EVIDENCE: duplicate emitter cannot increase bank support".into());}
            emitters.push(RegisteredEmitter{light:parse(source,positional)?,identity,calibration});
        }
        let clipped=array(&record["unclipped"])?;let sigma=array(&record["radianceSigma"])?;
        if clipped.len()!=n||sigma.len()!=n{return Err("E_EVIDENCE: complete original angular capture uncertainty lattice".into());}
        Ok(Self{calibration,illuminant,emitters,clipped,sigma})
    }
    pub(super) fn kind(&self)->&'static str{
        if self.emitters.len()>1{"simultaneous-calibrated-emitters"}else{self.emitters[0].light.kind()}
    }
    pub(super) fn emitter_count(&self)->usize{self.emitters.len()}
    pub(super) fn incidence(&self,id:usize,position:Point)->Result<Option<Incident>>{
        self.emitters.get(id).ok_or("E_INVARIANT: exact original emitter index")?.light.incident(position)
    }
    pub(super) fn signature(&self,id:usize,position:Point)->Result<(&'a str,Point)>{
        let emitter=self.emitters.get(id).ok_or("E_INVARIANT: exact original emitter signature")?;
        Ok((emitter.identity,emitter.light.direction_at(position)?))
    }
    pub(super) fn pins(&self)->Value{json!(self.emitters.iter().map(|e|json!({
        "identity":e.identity,"calibrationSha256":e.calibration,"kind":e.light.kind()})).collect::<Vec<_>>())}
}
impl Emitter{
    fn kind(self)->&'static str{match self{
        Emitter::Directional{..}=>"directional",Emitter::Positional{cone:None,..}=>"point",Emitter::Positional{cone:Some(_),..}=>"spot",
    }}
    fn direction_at(self,position:Point)->Result<Point>{
        match self{
            Emitter::Directional{direction,..}=>Ok(direction),
            Emitter::Positional{position:source,..}=>unit(std::array::from_fn(|i|source[i]-position[i])),
        }
    }
    fn incident(self,position:Point)->Result<Option<Incident>>{
        match self{
            Emitter::Directional{direction,radiance}=>Ok(Some(Incident{direction,radiance,
                visibility_ray:Ray{origin:position,direction},visibility_interval:Interval::open(0.,f64::INFINITY)})),
            Emitter::Positional{position:source,intensity,range,cone}=>{
                let segment:Point=std::array::from_fn(|i|source[i]-position[i]);
                let distance=segment[0].hypot(segment[1]).hypot(segment[2]);
                if !distance.is_finite()||distance<1e-8{return Err("E_EVIDENCE: measured point has undefined positional illuminance".into());}
                if range.is_some_and(|r|distance>=r){return Ok(None);}
                let direction=segment.map(|v|v/distance);
                let cone=cone.map_or(1.,|(axis,inner,outer)|(((-dot(axis,direction)-outer)/(inner-outer)).clamp(0.,1.)).powi(2));
                if cone==0.{return Ok(None);}
                let attenuation=range.map_or(1.,|r|1.-(distance/r).powi(4))*cone/distance.powi(2);
                let radiance=intensity.map(|v|v*attenuation);
                if radiance.iter().any(|n|!n.is_finite()||*n<=0.){
                    return Err("E_EVIDENCE: finite positive measured local lamp response".into());
                }
                Ok(Some(Incident{direction,radiance,visibility_ray:Ray{origin:position,direction:segment},visibility_interval:Interval::open(0.,1.)}))
            }
        }
    }
}
struct IorSettings{indices:[f64;2],fresnel:Range,width:f64}
struct Settings{
    samples:usize,boxes:usize,min_per_view:usize,min_views:usize,
    sigma:f64,width:f64,leaf:f64,cosine_span:f64,edge_margin:f64,independent_light_cosine:f64,ior:Option<IorSettings>,colored:Option<colored::Policy>,
}
impl Settings {
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!="asterion.e03-ordinary-dielectric-gloss-acquisition/1"{
            return Err("E_AUTHORITY: named original directional roughness acquisition contract".into());
        }
        let out=Self{
            samples:count(&value["maximumRetainedAngularSamples"])?,boxes:count(&value["maximumFitIntervals"])?,
            min_per_view:count(&value["minimumDepthMatchedPixelsPerView"])?,min_views:count(&value["minimumFitIlluminationViews"])?,
            sigma:positive(&value["maximumRadianceResidualSigma"])?,width:positive(&value["maximumCompatibleRoughnessWidth"])?,
            leaf:positive(&value["fitIntervalResolution"])?,cosine_span:positive(&value["minimumFitHalfAngleCosineSpan"])?,
            edge_margin:positive(&value["minimumInteriorBarycentricWeight"])?,
            independent_light_cosine:1.-positive(&value["minimumHeldoutLightDirectionCosineDeficit"])?,
            colored:value.get("fitColoredSpecular").filter(|v|!v.is_null()).map(colored::Policy::read).transpose()?,
            ior:value.get("fitDielectricIor").filter(|v|!v.is_null()).map(|v|->Result<IorSettings>{
                let indices=[positive(&v["minimum"])?,positive(&v["maximum"])?];
                let width=positive(&v["maximumCompatibleWidth"])?;
                if indices[0]<1.||indices[1]<=indices[0]||indices[1]>f64::from(f32::MAX)||width>=indices[1]-indices[0]{
                    return Err("E_AUTHORITY: signed finite dielectric-index domain and a stricter identification width".into());
                }
                let f0=Range::interval(fresnel_constant(indices[0]).low.max(0.),fresnel_constant(indices[1]).high);
                if !f0.defined||f0.high>=1.{return Err("E_AUTHORITY: identifiable finite dielectric Fresnel interval".into());}
                Ok(IorSettings{indices,fresnel:f0,width})
            }).transpose()?,
        };
        if out.ior.is_some()&&out.colored.is_some(){
            return Err("E_AUTHORITY: colored Fresnel fit requires a separately established ordinary dielectric IOR and roughness".into());
        }
        if out.samples<1||out.boxes<2||out.min_per_view<1||out.min_views<2||out.sigma>10.||out.width>0.5||
            out.leaf<2f64.powi(-28)||out.leaf>out.width*0.25||out.cosine_span>=1.||out.edge_margin>=1./3.||!(0. ..1.).contains(&out.independent_light_cosine){
            return Err("E_AUTHORITY: bounded roughness identification and independent angular evidence policy".into());
        }
        Ok(out)
    }
}
#[derive(Clone,Copy)]
struct Spectral{diffuse:Range,estimated:Range,certified:Range}
#[derive(Clone,Copy)]
struct Angular{emitter:usize,ndl:f64,ndv:f64,ndh:f64,grazing:Range,gain:[Range;3]}
struct Row{lights:Vec<Angular>,spectral:[Spectral;3]}
impl Row{
    fn charge(&self,per_light:u64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(u64::try_from(self.lights.len())?.checked_mul(per_light).ok_or("E_LIMIT: simultaneous angular equation work")?,c)
    }
}

fn fresnel_constant(ior:f64)->Range{
    let i=Range::exact(ior);
    i.sub(Range::exact(1.)).div(i.add(Range::exact(1.))).square()
}
fn ior_bound(f0:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let s=sqrt_range(f0,b,c)?;
    let lo=Range::exact(s.low);let hi=Range::exact(s.high);
    let convert=|v:Range|Range::exact(1.).add(v).div(Range::exact(1.).sub(v));
    let out=Range::interval(convert(lo).low,convert(hi).high);
    if !out.defined{return Err("E_NUMERIC: identified Fresnel envelope cannot retain a finite dielectric index".into());}
    Ok(out)
}
fn lower_limit(v:Range,minimum:f64)->Range{
    if v.defined{Range::interval(v.low.max(minimum),v.high.max(minimum))}else{v}
}
fn profile(r:Range,row:Angular)->Range{
    let l=Range::exact(row.ndl);let v=Range::exact(row.ndv);
    let rough4=r.square().square();let ndh2=Range::exact(row.ndh).square();
    let distribution=rough4.div(lower_limit(Range::exact(std::f64::consts::PI)
        .mul(Range::exact(1.).sub(ndh2).add(ndh2.mul(rough4)).square()),1e-8));
    let k=r.add(Range::exact(1.)).square().mul(Range::exact(0.125));
    let smith=|a:Range|a.div(a.add(Range::exact(1.).sub(a).mul(k)));
    distribution.mul(smith(l)).mul(smith(v)).div(lower_limit(l.mul(v).mul(Range::exact(4.)),1e-8))
}
fn admits(predicted:Range,target:Range)->bool{
    predicted.defined&&predicted.low>=target.low&&predicted.high<=target.high
}
fn viable(predicted:Range,target:Range)->bool{
    !predicted.defined||predicted.low<=target.high&&target.low<=predicted.high
}
fn field_sample(sample:&Sample,obs:&Observation<'_>,normals:&[Point],colors:&[[f64;4]],observed:&[bool],
    atlas:Option<(&super::atlas::Atlas,usize)>,faces:&[SceneFace],tree:&Bvh,settings:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<Row>>{
    b.charge(220,c)?;
    if !obs.clipped[sample.pixel].as_bool().ok_or("E_EVIDENCE: independently measured radiance validity")?||
        sample.hit.barycentric_bounds.iter().any(|w|w[0]<settings.edge_margin){return Ok(None);}
    let base_color=if let Some((atlas,face_base))=atlas{
        let face=sample.hit.index.checked_sub(face_base).ok_or("E_BINDING: active original angular atlas face index")?;
        let Some(value)=atlas.color(sample,face)else{return Ok(None);};value
    }else{
        if sample.indices.iter().any(|i|!observed[*i]){return Ok(None);}
        std::array::from_fn(|k|dot(sample.weights,sample.indices.map(|i|colors[i][k])))
    };
    let [a,z,q]=faces[sample.hit.index].points;
    let sub=|p:Point,q:Point|->Point{std::array::from_fn(|i|p[i]-q[i])};
    let e=sub(z,a);let f=sub(q,a);
    let geometric=unit([e[1]*f[2]-e[2]*f[1],e[2]*f[0]-e[0]*f[2],e[0]*f[1]-e[1]*f[0]])?;
    let n=unit(std::array::from_fn(|k|dot(sample.weights,sample.indices.map(|v|normals[v][k]))))?;
    let v=unit(sample.ray.direction.map(|v|-v))?;
    let ndv=dot(n,v);if ndv<=0.{return Ok(None);}
    let extent=u64::try_from(obs.emitter_count())?.checked_mul(std::mem::size_of::<Angular>() as u64)
        .and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: retained simultaneous angular terms per observed pixel")?;
    b.reserve(extent)?;let mut lights=Vec::new();lights.try_reserve_exact(obs.emitter_count())?;
    for emitter in 0..obs.emitter_count(){
        b.charge(256,c)?;
        let Some(incident)=obs.incidence(emitter,sample.hit.position)?else{continue;};
        let direction=incident.direction;
        let ndl=dot(n,direction).clamp(0.,1.);
        if ndl<=0.||dot(geometric,direction)<=0.||
            tree.closest(incident.visibility_ray,incident.visibility_interval,&[sample.hit.index],b,c)?.is_some(){continue;}
        let h=unit(std::array::from_fn(|i|v[i]+direction[i]))?;
        let ndh=dot(n,h).clamp(0.,1.);let vdh=dot(v,h).clamp(0.,1.);
        let norm=Range::exact(1.).sub(Range::exact(vdh));let grazing=norm.square().square().mul(norm);
        let grazing=Range::interval(grazing.low.max(0.),grazing.high.min(1.));
        let gain=incident.radiance.map(|radiance|Range::exact(radiance).mul(Range::exact(ndl)));
        if gain.iter().any(|term|!term.defined){return Err("E_NUMERIC: undefined controlled per-emitter irradiance".into());}
        lights.push(Angular{emitter,ndl,ndv:ndv.clamp(0.0001,1.),ndh,grazing,gain});
    }
    if lights.is_empty(){b.release(extent);return Ok(None);}
    let error:Point=vector(&obs.sigma[sample.pixel])?;
    if error.into_iter().any(|sigma|sigma<=0.){return Err("E_EVIDENCE: positive independently calibrated angular radiance uncertainty per channel".into());}
    let zero=Range::exact(0.);let mut spectral=[Spectral{diffuse:zero,estimated:zero,certified:zero};3];
    for k in 0..3{
        let diffuse=Range::exact(base_color[k]).div(Range::exact(std::f64::consts::PI));
        let uncertainty=Range::exact(settings.sigma).mul(Range::exact(error[k]));
        let nominal=Range::exact(sample.color[k]);
        let low=nominal.sub(uncertainty);let high=nominal.add(uncertainty);
        spectral[k]=Spectral{diffuse,estimated:Range::interval(low.low,high.high),certified:Range::interval(low.high,high.low)};
        if !spectral[k].certified.defined||!spectral[k].estimated.defined{
            return Err("E_NUMERIC: unresolved measured total angular radiance".into());
        }
    }
    Ok(Some(Row{lights,spectral}))
}

fn isolate(fit:&[Row],settings:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,[f64;2],usize)>>{
    let mut stack=[(0.,0.);64];let mut len=1;stack[0]=(MIN_NATIVE_ROUGHNESS,1.);
    let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;let mut candidate=None;
    let mut visited=0usize;
    while len>0{
        if visited==settings.boxes{return Err("E_LIMIT: calibrated continuous roughness isolation budget".into());}
        visited+=1;b.charge(64,c)?;len-=1;
        let (a,z)=stack[len];
        let r=Range::interval(a,z);
        let mut possible=true;let mut all=true;
        for row in fit{
            row.charge(264,b,c)?;
            let prediction=angular_prediction(row,r,Range::exact(0.04));
            if !prediction.into_iter().zip(row.spectral).all(|(p,m)|viable(p,m.estimated)){possible=false;break;}
            all&=prediction.into_iter().zip(row.spectral).all(|(p,m)|admits(p,m.certified));
        }
        if !possible{continue;}
        let middle=(a+z)*0.5;
        if all||z-a<=settings.leaf{
            low=low.min(a);high=high.max(z);
            if all{candidate=Some(middle);}else if candidate.is_none(){
                let mut compatible=true;
                for row in fit{
                    row.charge(264,b,c)?;
                    if !admits_material(row,middle,1.5){compatible=false;break;}
                }
                if compatible{candidate=Some(middle);}
            }
        }else{
            if len+2>stack.len(){return Err("E_LIMIT: continuous roughness subdivision stack".into());}
            stack[len]=(middle,z);stack[len+1]=(a,middle);len+=2;
        }
    }
    if high-low>settings.width{return Ok(None);}
    Ok(candidate.map(|value|(value,[low,high],visited)))
}

/// Necessary interval restriction for an affine, nonnegative-F0-dependent
/// lower radiance bound. Outward endpoints are used for constraints; an
/// unresolved trial can never certify a candidate.
fn restrict(mut domain:Range,offset:Range,slope:Range,limit:f64)->Option<Range>{
    if !offset.defined||!slope.defined{return Some(domain);}
    let a=offset.low;let z=slope.low;
    if z==0.{return (a<=limit).then_some(domain);}
    let edge=Range::exact(limit).sub(Range::exact(a)).div(Range::exact(z));
    if edge.defined{
        if z>0.{domain.high=domain.high.min(edge.high);}else{domain.low=domain.low.max(edge.low);}
    }
    (domain.low<=domain.high).then_some(domain)
}
fn restrict_fresnel(scene:&[Row],roughness:Range,mut domain:Range,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    for row in scene{
        row.charge(384,b,c)?;
        let zero=Range::exact(0.);
        let mut offset=[zero;3];let mut slope=[zero;3];
        for &light in &row.lights{
            let specular=profile(roughness,light);
            for k in 0..3{
                let diffuse=row.spectral[k].diffuse;
                let contrast=specular.sub(diffuse);
                offset[k]=offset[k].add(light.gain[k].mul(diffuse.add(light.grazing.mul(contrast))));
                slope[k]=slope[k].add(light.gain[k].mul(Range::exact(1.).sub(light.grazing).mul(contrast)));
            }
        }
        for k in 0..3{
            let band=row.spectral[k];
            let Some(lo)=restrict(domain,offset[k],slope[k],band.estimated.high)else{return Ok(None);};
            let Some(hi)=restrict(lo,offset[k].neg(),slope[k].neg(),-band.estimated.low)else{return Ok(None);};
            domain=hi;
        }
    }
    Ok(Some(domain))
}
fn angular_prediction(row:&Row,roughness:Range,normal_fresnel:Range)->[Range;3]{
    let mut radiance=[Range::exact(0.);3];
    for &light in &row.lights{
        let reflection=profile(roughness,light);
        let fresnel=light.grazing.add(Range::exact(1.).sub(light.grazing).mul(normal_fresnel));
        for k in 0..3{
            let diffuse=row.spectral[k].diffuse;
            radiance[k]=radiance[k].add(light.gain[k].mul(diffuse.add(fresnel.mul(reflection.sub(diffuse)))));
        }
    }
    radiance
}
fn admits_material(row:&Row,roughness:f64,ior:f64)->bool{
    angular_prediction(row,Range::exact(roughness),fresnel_constant(ior)).into_iter().zip(row.spectral).all(|(got,band)|admits(got,band.certified))
}
fn fit_score(rows:&[Row],roughness:f64,ior:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let mut score=0.;
    for row in rows{
        row.charge(264,b,c)?;
        for (estimate,band) in angular_prediction(row,Range::exact(roughness),fresnel_constant(ior)).into_iter().zip(row.spectral){
            if !admits(estimate,band.certified){return Ok(None);}
            let middle=0.5*(estimate.low+estimate.high);
            let target=0.5*(band.certified.low+band.certified.high);
            let radius=0.5*(band.certified.high-band.certified.low);
            if radius<=0.||!radius.is_finite(){return Ok(None);}
            score+=((middle-target)/radius).powi(2);
        }
    }
    Ok(score.is_finite().then_some(score))
}
fn isolate_material(rows:&[Row],settings:&Settings,ior:&IorSettings,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(f64,f64,[f64;2],[f64;2],usize)>>{
    let mut stack=[(MIN_NATIVE_ROUGHNESS,1.,ior.fresnel);64];let mut len=1;
    let(mut low,mut high,mut minimum,mut maximum,mut boxes)=(f64::INFINITY,f64::NEG_INFINITY,f64::INFINITY,f64::NEG_INFINITY,0);
    let mut candidate=None;let mut best=f64::INFINITY;
    while len>0{
        if boxes==settings.boxes{return Err("E_LIMIT: joint dielectric roughness and Fresnel isolation budget".into());}
        boxes+=1;b.charge(64,c)?;len-=1;
        let(a,z,f0)=stack[len];
        let Some(f0)=restrict_fresnel(rows,Range::interval(a,z),f0,b,c)? else{continue;};
        let middle=(a+z)*0.5;
        if z-a>settings.leaf{
            if len+2>stack.len(){return Err("E_LIMIT: bounded joint inverse-dielectric uncertainty subdivision".into());}
            stack[len]=(middle,z,f0);stack[len+1]=(a,middle,f0);len+=2;
            continue;
        }
        low=low.min(a);high=high.max(z);minimum=minimum.min(f0.low);maximum=maximum.max(f0.high);
        let r=f64::from(middle as f32);
        if let Some(point)=restrict_fresnel(rows,Range::exact(r),f0,b,c)?{
            let q=0.5*(point.low+point.high);
            let root=q.sqrt();
            let n=f64::from(((1.+root)/(1.-root))as f32);
            if (ior.indices[0]..=ior.indices[1]).contains(&n){
                if let Some(score)=fit_score(rows,r,n,b,c)?{
                    if score<best{best=score;candidate=Some((r,n));}
                }
            }
        }
    }
    let Some((r,n))=candidate else{return Ok(None);};
    let index=ior_bound(Range::interval(minimum.max(0.),maximum),b,c)?;
    if high-low>settings.width||index.high-index.low>ior.width{return Ok(None);}
    Ok(Some((r,n,[low,high],[index.low.max(ior.indices[0]),index.high.min(ior.indices[1])],boxes)))
}

pub(super) fn fit(captures:&[Capture<'_>],asset:&Value,mesh:&Value,owner:usize,colors:&[[f64;4]],fitted_vertices:&[usize],
    atlas:Option<(&super::atlas::Atlas,usize)>,faces:&[SceneFace],tree:&Bvh,p:&Policy,policy:&Value,chart:Option<u32>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let settings=Settings::read(policy)?;
        if chart.is_some()&&(atlas.is_none()||settings.colored.is_some()||settings.ior.is_some()){
            return Err("E_SCOPE: spatial GGX charts need a diffuse UV field and common known dielectric Fresnel".into());
        }
        let normals=array(&mesh["normals"])?;
        if (if atlas.is_some(){normals.len()!=array(&mesh["vertices"])?.len()}else{normals.len()!=colors.len()})||
            !asset["timeline"].is_null()||!mesh["parentComponent"].is_null()||
            !mesh["nodeTransform"].is_null()||!mesh["transform"].is_null(){
            return Err("E_EVIDENCE: calibrated original angular fit needs an exact shared posed metric frame and its native shading normals".into());
        }
        b.reserve(u64::try_from(normals.len())?.checked_mul(40).ok_or("E_LIMIT: original directional normals")?)?;
        let normals=normals.iter().map(|n|{b.charge(24,c)?;unit(vector(n)?)}).collect::<Result<Vec<_>>>()?;
        let mut observed=vec![false;normals.len()];
        for &index in fitted_vertices{b.charge(4,c)?;observed[index]=true;}
        if atlas.is_none()&&observed.iter().any(|v|!*v){
            return Err("E_EVIDENCE: one transferable common gloss factor requires fitted diffuse support across this editable material component".into());
        }
        let mut fitted=BTreeSet::new();let mut independent=BTreeSet::new();let mut captures_seen=BTreeSet::new();
        let mut fit_face_support=BTreeSet::new();let mut heldout_face_support=BTreeSet::new();
        let mut fit_lamps=Vec::new();let mut independent_lamps=Vec::new();
        let anchor=faces.iter().enumerate().find(|(index,f)|f.owner==owner&&chart.is_none_or(|id|
            atlas.is_some_and(|(a,base)|index.checked_sub(base).and_then(|i|a.domain.chart_for_face(i))==Some(id))))
            .map(|(_,f)|f).ok_or("E_BINDING: actual editable angular support")?;
        let anchor:Point=std::array::from_fn(|i|anchor.points.iter().map(|p|p[i]/3.).sum());
        for capture in captures{
            b.reserve(96)?;b.charge(96,c)?;
            if !captures_seen.insert(super::super::digest(capture.digest)?){return Err("E_EVIDENCE: duplicate raw capture cannot cross diffuse or angular evidence partitions".into());}
        }
        let mut fit_rows=Vec::new();let mut heldout=Vec::new();let mut fit_captures=Vec::new();
        let mut total=0usize;let mut minimum=1f64;let mut maximum=0f64;
        for capture in captures.iter().filter(|sample|sample.gloss.is_some()){
            let obs=capture.gloss.as_ref().ok_or("E_INVARIANT: actual registered gloss view")?;
            b.reserve(1024)?;b.charge(48,c)?;
            let mut rows=Vec::new();
            let mut active_emitters=BTreeSet::new();
            capture.observe(faces,owner,tree,p,b,c,|s,b|{
                if let Some(id)=chart{
                    if !atlas.is_some_and(|(a,base)|s.hit.index.checked_sub(base).and_then(|i|a.domain.chart_for_sample(&s,i))==Some(id)){return Ok(());}
                }
                let Some(row)=field_sample(&s,obs,&normals,colors,&observed,atlas,faces,tree,&settings,b,c)? else{return Ok(());};
                if total>=settings.samples{return Err("E_LIMIT: retained original directional samples".into());}
                for term in &row.lights{
                    b.charge(16,c)?;
                    if active_emitters.insert(term.emitter){b.reserve(96)?;}
                }
                total+=1;b.reserve(576)?;rows.try_reserve(1)?;rows.push(row);
                let support=if capture.heldout{&mut heldout_face_support}else{&mut fit_face_support};
                if !support.contains(&s.hit.index){b.reserve(64)?;support.insert(s.hit.index);}
                Ok(())
            })?;
            if chart.is_some()&&rows.is_empty(){continue;}
            let pool=if capture.heldout{&mut independent}else{&mut fitted};
            if !pool.insert(obs.illuminant){return Err("E_EVIDENCE: repeated illumination exposure identity cannot add independent support".into());}
            if rows.len()<settings.min_per_view{
                return Err("E_EVIDENCE: controlled original gloss view lacks enough unclipped depth, shading and source unoccluded support".into());
            }
            let pin_work=u64::try_from(obs.emitter_count())?.checked_mul(u64::try_from(p.label_bytes)?.checked_add(512)
                .ok_or("E_LIMIT: persisted emitter calibration pin")?).ok_or("E_LIMIT: persisted emitter bank pins")?;
            b.reserve(pin_work)?;b.charge(pin_work,c)?;
            let mut signatures=Vec::new();signatures.try_reserve_exact(active_emitters.len())?;
            for &index in &active_emitters{b.charge(64,c)?;signatures.push(obs.signature(index,anchor)?);}
            let receipt=json!({"originalSha256":capture.digest,"calibrationSha256":obs.calibration,"illuminationIdentity":obs.illuminant,"illuminationKind":obs.kind(),
                "registeredEmitters":obs.pins(),"actuallyVisibleEmitterIndices":active_emitters,
                "matchedVisibleSamples":rows.len()});
            if capture.heldout{heldout.push((receipt,rows));independent_lamps.push(signatures);}else{
                fit_lamps.extend(signatures);
                for row in &rows{for term in &row.lights{
                    b.charge(8,c)?;minimum=minimum.min(term.ndh);maximum=maximum.max(term.ndh);
                }}
                // Budget retaining the original bank and the contiguous fitting
                // copy at the same time until this original buffer is dropped.
                let scratch=u64::try_from(rows.len())?.checked_mul(320).ok_or("E_LIMIT: original angular sample append")?;
                b.reserve(scratch)?;fit_rows.try_reserve(rows.len())?;fit_rows.extend(rows);b.release(scratch);fit_captures.push(receipt);
            }
        }
        if fitted.len()<settings.min_views||independent.is_empty()||!fitted.is_disjoint(&independent)||maximum-minimum<settings.cosine_span{
            return Err("E_EVIDENCE: directional gloss needs independent new lamp conditions and varying original fit half angles".into());
        }
        for cohort in &independent_lamps{
            let mut novel=false;
            for (identity,held) in cohort{
                let mut independent=true;
                for (prior,fit) in &fit_lamps{
                    b.charge(32,c)?;
                    if identity==prior||dot(*held,*fit)>=settings.independent_light_cosine{independent=false;break;}
                }
                novel|=independent;
            }
            if !novel{return Err("E_EVIDENCE: held-out original needs a genuinely new and visible lamp condition, not renamed or shadowed support".into());}
        }
        let colored_fit=if let Some(p)=settings.colored{
            let got=colored::fit(&fit_rows,p,settings.boxes,settings.leaf,b,c)?
                .ok_or("E_UNACCEPTED: independently metered fit lamps do not identify the four standard colored Fresnel coefficients")?;
            Some((p,got))
        }else{None};
        let (portable,compatible,portable_ior,ior_compatible,boxes)=if let Some((p,fit))=colored_fit{
            (p.roughness,[p.roughness;2],Some(p.ior),None,fit.boxes)
        }else if let Some(ior)=&settings.ior{
            let Some((r,n,r_range,n_range,boxes))=isolate_material(&fit_rows,&settings,ior,b,c)? else{
                return Err("E_UNACCEPTED: separate original angular evidence does not jointly identify dielectric index and roughness".into());
            };
            (r,r_range,Some(n),Some(n_range),boxes)
        }else{
            let Some((candidate,compatible,boxes))=isolate(&fit_rows,&settings,b,c)? else{
                return Err("E_UNACCEPTED: original fit views do not identify editable isotropic roughness within the authorized uncertainty".into());
            };
            (f64::from(candidate as f32),compatible,None,None,boxes)
        };
        let (portable,green)=if chart.is_some(){
            let mut selected=None;let mut distance=f64::INFINITY;
            for code in 11u8..=255{
                b.charge(32,c)?;
                let factor=f64::from(f32::from(code)/255.);
                if factor<compatible[0]||factor>compatible[1]||(factor-portable).abs()>=distance{continue;}
                let mut checked=true;
                for row in &fit_rows{
                    row.charge(320,b,c)?;
                    if !admits_material(row,factor,1.5){checked=false;break;}
                }
                if checked{selected=Some((factor,code));distance=(factor-portable).abs();}
            }
            let (factor,code)=selected.ok_or("E_UNIDENTIFIED: no actual standard green roughness texel is supported by the fit originals")?;
            (factor,Some(code))
        }else{(portable,None)};
        let observed_at=|row:&Row|if let Some((policy,fit))=colored_fit{colored::confirms(row,policy,fit)}
        else if let Some(ior)=portable_ior{admits_material(row,portable,ior)}else{
            admits_material(row,portable,1.5)
        };
        let mut heldout_receipts=Vec::new();
        for row in &fit_rows{
            row.charge(320,b,c)?;
            if !observed_at(row){return Err("E_UNACCEPTED: representable ordinary material is not supported by every original fit view".into());}
        }
        for (mut receipt,rows) in heldout{
            for row in &rows {
                row.charge(320,b,c)?;
                if !observed_at(row){
                    return Err("E_UNACCEPTED: separate original directional radiance cannot confirm the fitted editable roughness".into());
                }
            }
            receipt["validation"]=json!("separate-original-visible-lobe-within-registered-radiance-uncertainty");
            heldout_receipts.push(receipt);
        }
        let mut result=json!({"schema":"asterion.e03-observed-ordinary-dielectric-ggx/1","roughness":portable,"fitCompatibleEnclosure":compatible,
            "fitIntervalsVisited":boxes,"fitViews":fit_captures,"heldoutViews":heldout_receipts,"lastFitHalfAngleCosineRange":[minimum,maximum],
            "dielectricIor":portable_ior,"fitCompatibleDielectricIorEnclosure":ior_compatible,
            "dielectricNormalIncidenceFresnel":portable_ior.map(|n|((n-1.)/(n+1.)).powi(2)).unwrap_or(0.04),
            "fitsDielectricIndex":settings.ior.is_some(),
            "standardSpecular":colored_fit.map(|(_,fit)|json!({"specularFactor":fit.strength,"specularColorFactor":fit.color})),
            "compatibleSpecularFresnelCoefficients":colored_fit.map(|(_,fit)|fit.enclosure),
            "observedDiffuseDomain":if atlas.is_some(){"qualified-actual-texture-texels"}else{"qualified-actual-vertex-field"},
            "maximumRadianceResidualSigma":settings.sigma,"heldoutUsedForFit":false,
            "fitObservedSceneFaceOrdinals":fit_face_support,"heldoutObservedSceneFaceOrdinals":heldout_face_support,
            "explicitAssumption":"one shared isotropic lobe on this editable material component; recorded measured strata do not prove constant angular response on unobserved faces",
            "scope":"common isotropic dielectric material with pre-fitted linear diffuse and measured directional, point or spot illumination; optional identified standard colored Fresnel with independently pinned roughness/IOR; no anisotropy or empirical competence claim"});
        if let Some(chart)=chart{result["chart"]=json!(chart);result["greenLinearRoughnessByte"]=json!(green);}
        Ok(result)
    })
}
