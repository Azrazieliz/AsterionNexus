//! Reconstruct captured linear appearance on the actual editable E03 surface.
//! Unknown lighting stays radiance. Only calibrated independent original
//! Lambertian exposure measurements may support relightable diffuse color.
use super::{array,count,dot,finite,inverse,mul,positive,real,vector,Point,Policy};
use crate::{native_geometry::{Bvh,Hit,Interval,Ray},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};
#[path="owned_poisson_capture_gloss.rs"]mod gloss;
#[path="owned_poisson_capture_atlas.rs"]mod atlas;
#[path="owned_poisson_environment_capture.rs"]mod environment;

#[path="owned_poisson_gloss_reopened.rs"]mod gloss_reopened;

pub(crate) fn verify_reopened_directional(asset:&Value,decoded:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if asset["extras"]["asterionCapturedAppearance"].as_array().is_none_or(|views|views.iter().all(|v|v["directionalGloss"].is_null()&&v["uvTexture"].is_null()&&v["environmentViews"].as_array().is_none_or(Vec::is_empty))){
        return Ok(None);
    }
    if inputs.is_null(){return Ok(None);}
    gloss_reopened::observe(asset,decoded,inputs,None,b,c).map(Some)
}
pub(crate) fn verify_reopened_component(asset:&Value,decoded:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let component=inputs["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: named independent optical cohort")?;
    let receipts=array(&inputs["receipts"])?;
    if inputs["schema"]!="asterion.e03-depth-optical-component-replay/1"||inputs.as_object().map_or(0,|v|v.len())!=5||
        receipts.len()!=1||receipts[0]["component"]!=component{
        return Err("E_SCOPE: exactly one captured component for bounded optical replay".into());
    }
    super::digest(&decoded["sourceSha256"])?;
    gloss_reopened::observe(asset,decoded,inputs,Some(component),b,c)
}
struct SceneFace{owner:usize,local:[usize;3],points:[Point;3],normals:Option<[Point;3]>}
struct Sample{indices:[usize;3],weights:Point,color:Point,gain:Point,gain_error:Point,radiance_error:Point,hit:Hit,ray:Ray,pixel:usize}
struct Lamp<'a>{
    calibration:&'a str,exposure:&'a str,scale:&'a str,gain:&'a [Value],gain_error:&'a [Value],
    radiance_error:&'a [Value],unclipped:&'a [Value],
}
impl<'a> Lamp<'a>{
    fn read(value:&'a Value,p:&Policy,n:usize)->Result<Self>{
        if value["schema"]!="asterion.registered-lambertian-radiance-transfer/1"||value.as_object().is_none_or(|v|v.len()!=8){
            return Err("E_EVIDENCE: exact registered original diffuse transfer and uncertainty".into());
        }
        let label=|field|->Result<&'a str>{value[field].as_str().filter(|v|!v.is_empty()&&v.len()<=p.label_bytes)
            .ok_or_else(||"E_EVIDENCE: calibrated original radiometry identity".into())};
        let calibration=super::digest(&value["calibrationSha256"])?;
        let exposure=label("illuminantIdentity")?;let scale=label("reflectanceScale")?;
        let gain=array(&value["transfer"])?;let gain_error=array(&value["transferSigma"])?;
        let radiance_error=array(&value["radianceSigma"])?;let unclipped=array(&value["unclipped"])?;
        if [gain.len(),gain_error.len(),radiance_error.len(),unclipped.len()].into_iter().any(|len|len!=n){
            return Err("E_EVIDENCE: actual transfer measurement must address the complete original RGB-D lattice".into());
        }
        Ok(Self{calibration,exposure,scale,gain,gain_error,radiance_error,unclipped})
    }
    fn pixel(&self,i:usize)->Result<Option<(Point,Point,Point)>>{
        let unclipped=self.unclipped[i].as_bool().ok_or("E_EVIDENCE: original radiometry clipping mask")?;
        if !unclipped||self.gain[i].is_null(){return Ok(None);}
        let gain:Point=vector(&self.gain[i])?;
        let gain_error:Point=vector(&self.gain_error[i])?;
        let radiance_error:Point=vector(&self.radiance_error[i])?;
        if gain_error.into_iter().any(|e|e<=0.)||radiance_error.into_iter().any(|e|e<=0.){
            return Err("E_EVIDENCE: original radiometry must supply positive measured channel uncertainties".into());
        }
        if gain.into_iter().zip(gain_error).zip(radiance_error).any(|((g,e),r)|g<=e+r){return Ok(None);}
        Ok(Some((gain,gain_error,radiance_error)))
    }
}
struct Capture<'a>{width:usize,depth:&'a [Value],sigma:&'a [Value],valid:&'a [Value],confidence:&'a [Value],rgb:&'a [Value],
    origin:Point,intrinsics:[Point;3],heldout:bool,digest:&'a Value,lamp:Option<Lamp<'a>>,gloss:Option<gloss::Observation<'a>>,
    calibration_pixels:&'a [Value],maximum_linear_radiance:f64,environment:Option<environment::Environment<'a>>}

impl<'a> Capture<'a>{
    fn read(original:&'a Value,receipt:&'a Value,frame:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let record=&original["value"];let color=&record["registeredLinearRgb"];
        if color.is_null(){return Ok(None);}
        if color["schema"]!="asterion.calibrated-depth-linear-rgb/1"||color["observable"]!="captured-linear-radiance"||
            color["calibration"].as_object().is_none_or(|v|v.is_empty())||
            &receipt["frame"]!=frame||receipt["state"]!="source-asserted-measured"||receipt["explicitOriginalPartition"]!=true||
            receipt["resourcePin"]["sha256"]!=original["sha256"]||receipt["sha256"]!=original["sha256"]||
            receipt["handle"]!=original["handle"]{
            return Err("E_EVIDENCE: original color requires a co-registered, immutable calibrated depth capture and explicit fit/heldout authority".into());
        }
        let heldout=match receipt["partition"].as_str(){Some("fit")=>false,Some("heldout")=>true,
            _=>return Err("E_EVIDENCE: signed independent RGB-D partition".into())};
        let width=count(&record["width"])?;let height=count(&record["height"])?;
        let n=width.checked_mul(height).filter(|n|*n>0&&*n<=p.pixels).ok_or("E_LIMIT: calibrated RGB-D raster")?;
        let depth=array(&record["depth"])?;let sigma=array(&record["sigma"])?;let valid=array(&record["valid"])?;
        let confidence=array(&record["confidence"])?;let rgb=array(&color["pixels"])?;
        if [depth.len(),sigma.len(),valid.len(),confidence.len(),rgb.len()].into_iter().any(|len|len!=n){
            return Err("E_EVIDENCE: original RGB and depth samples must have the same complete calibrated lattice".into());
        }
        let camera=vector_camera(&receipt["camera"])?;
        let intrinsics=inverse(camera.map(|r|[r[0],r[1],r[2]]),p)?;
        let origin=mul(intrinsics,camera.map(|r|-r[3]));
        let lamp=color.get("registeredLampTransfer").filter(|v|!v.is_null()).map(|v|Lamp::read(v,p,n)).transpose()?;
        let directional=color.get("registeredDirectionalGloss").filter(|v|!v.is_null());
        let positional=color.get("registeredPositionalGloss").filter(|v|!v.is_null());
        let simultaneous=color.get("registeredSimultaneousGloss").filter(|v|!v.is_null());
        if [directional,positional,simultaneous].into_iter().flatten().count()>1{
            return Err("E_EVIDENCE: one controlled original must have exactly one calibrated gloss authority".into());
        }
        if directional.is_some_and(|v|v["schema"]!="asterion.registered-directional-linear-gloss/1")||
            positional.is_some_and(|v|v["schema"]!="asterion.registered-positional-linear-gloss/1")||
            simultaneous.is_some_and(|v|v["schema"]!="asterion.registered-simultaneous-light-gloss/1"){
            return Err("E_EVIDENCE: controlled original emitter kind disagrees with its calibrated source port".into());
        }
        let gloss=directional.or(positional).or(simultaneous).map(|v|gloss::Observation::read(v,original,receipt,p,n,b,c)).transpose()?;
        let environment=color.get("registeredEnvironmentTransfer").filter(|v|!v.is_null())
            .map(|v|environment::Environment::read(v,frame,n,p,b,c)).transpose()?;
        if (gloss.is_some()&&lamp.is_some())||environment.is_some()&&(gloss.is_some()||lamp.is_some()){
            return Err("E_EVIDENCE: one original exposure needs one actual controlled diffuse or glossy radiometric authority".into());
        }
        // Display color stays in the established normalized domain. A
        // metered gloss observation may instead have legitimate scene-
        // linear radiance above display white, within its sensor receipt.
        let maximum_linear_radiance=if gloss.is_some()||environment.is_some(){
            color["calibration"].get("maximumMeasuredLinearRadiance").map(positive).transpose()?.unwrap_or(1.)
        }else{1.};
        if maximum_linear_radiance>f64::from(f32::MAX){
            return Err("E_EVIDENCE: calibrated finite scene radiance sensor extent".into());
        }
        let calibration_pixels=if receipt["calibrationRegistration"].is_null(){&[][..]}else{
            array(&receipt["calibrationRegistration"]["actualCalibrationWorldLandmarks"])?.as_slice()
        };
        if calibration_pixels.len()>n{return Err("E_LIMIT: excluded original calibration pixels exceed the actual captured lattice".into());}
        Ok(Some(Self{width,depth,sigma,valid,confidence,rgb,origin,intrinsics,heldout,digest:&original["sha256"],lamp,gloss,calibration_pixels,maximum_linear_radiance,environment}))
    }
    fn diffuse_authority(&self)->Option<(&str,&str,&str)>{
        self.lamp.as_ref().map(|lamp|(lamp.exposure,lamp.calibration,lamp.scale))
            .or_else(||self.environment.as_ref().map(|env|(env.exposure,env.calibration,env.scale())))
    }
    fn observe(&self,faces:&[SceneFace],owner:usize,tree:&Bvh,p:&Policy,b:&mut Budget,c:&AtomicBool,
        mut use_sample:impl FnMut(Sample,&mut Budget)->Result<()>) -> Result<usize>{
        let (excluded,memory)=super::frame_registration::camera_aperture(self.calibration_pixels,
            Some([self.width,self.rgb.len()/self.width]),b,c)?;
        let result=(||{
            let mut accepted=0;
            for i in 0..self.rgb.len(){
                b.charge(96,c)?;
                if excluded.contains(&i)||self.rgb[i].is_null()||self.valid[i]!=true{continue;}
                if let Some(gloss)=&self.gloss{
                    if !gloss.clipped[i].as_bool().ok_or("E_EVIDENCE: independently calibrated unclipped angular pixel")?{continue;}
                }
                if let Some(environment)=&self.environment{if !environment.valid(i)?{continue;}}
                let origin=self.origin;let direction=mul(self.intrinsics,[(i%self.width) as f64,(i/self.width) as f64,1.]);
                let depth=positive(&self.depth[i])?;
                let confidence=real(&self.confidence[i])?;
                if depth<=p.min_depth||confidence<p.min_confidence{continue;}
                let sigma=positive(&self.sigma[i])?;let radius=p.closed_heldout_first_hit_sigma.ok_or("E_EVIDENCE: calibrated original RGB-D depth acceptance")?*sigma;
                let upper=depth+radius;let lower=depth-radius;
                if !upper.is_finite()||lower<=p.min_depth{continue;}
                let color:Point=vector(&self.rgb[i])?;
                if color.into_iter().any(|v|!(0. ..=self.maximum_linear_radiance).contains(&v)){
                    return Err("E_EVIDENCE: actual linear radiance outside its independently calibrated capture range".into());
                }
                let ray=Ray{origin,direction};
                let Some(hit)=tree.closest(ray,Interval::closed(p.min_depth,upper),&[],b,c)? else{continue};
                let face=&faces[hit.index];
                if face.owner!=owner||!hit.front_facing||hit.parameter_bounds[0]<lower||hit.parameter_bounds[1]>upper{continue;}
                let weights=hit.barycentric;
                if weights.iter().any(|w|!w.is_finite()||*w<0.){continue;}
                let (gain,gain_error,radiance_error)=if let Some(lamp)=&self.lamp{
                    let Some(triple)=lamp.pixel(i)? else{continue};
                    triple
                }else if let Some(environment)=&self.environment{
                    let Some(triple)=environment.response(face,hit.index,hit.position,weights,i,tree,b,c)?else{continue;};
                    triple
                }else{([1.;3],[0.;3],[1.;3])};
                use_sample(Sample{indices:face.local,weights,color,gain,gain_error,radiance_error,hit,ray,pixel:i},b)?;
                accepted+=1;
            }
            Ok(accepted)
        })();
        drop(excluded);
        b.release(memory);
        result
    }
}
fn vector_camera(camera:&Value)->Result<[[f64;4];3]>{
    let rows=array(camera)?;
    if rows.len()!=3{return Err("E_EVIDENCE: three observed calibrated projection rows".into());}
    Ok([vector(&rows[0])?,vector(&rows[1])?,vector(&rows[2])?])
}

fn scene(asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<SceneFace>>{
    let mut scene=Vec::new();
    for (owner,mesh) in array(&asset["components"])?.iter().enumerate(){
        let points=array(&mesh["vertices"])?;
        let normals=mesh.get("normals").filter(|n|!n.is_null()).map(array).transpose()?;
        if normals.is_some_and(|v|v.len()!=points.len()){return Err("E_BINDING: actual captured surface normals and vertices disagree".into());}
        let faces=array(&mesh["triangles"])?;
        b.reserve(u64::try_from(faces.len())?.checked_mul(240).ok_or("E_LIMIT: calibrated active scene triangles")?)?;
        scene.try_reserve(faces.len())?;
        for face in faces{
            b.charge(96,c)?;
            let row=array(face)?;
            if row.len()!=3{return Err("E_TYPE: actual RGB-D active scene triangle".into());}
            let local=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
            if local.into_iter().any(|v|v>=points.len()){return Err("E_EVIDENCE: actual RGB-D surface triangle incidence".into());}
            let triangle=[vector(&points[local[0]])?,vector(&points[local[1]])?,vector(&points[local[2]])?];
            let normals=normals.map(|n|->Result<_>{Ok([vector(&n[local[0]])?,vector(&n[local[1]])?,vector(&n[local[2]])?])}).transpose()?;
            scene.push(SceneFace{owner,local,points:triangle,normals});
        }
    }
    Ok(scene)
}

/// Pass one splats only original FIT first hits. Pass two re-traces held-out
/// originals and emits per-capture residual and coverage without fitting them.
pub(crate) fn apply(asset:&Value,reconstruction:&Value,sources:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let output=b.with_live_scope(|b|{
        let p=Policy::read(policy)?;
        let maximum_normalized=policy.get("maximumHeldoutReflectanceResidualSigma").map(positive).transpose()?;
        let texture_settings=policy.get("originalUvTexture").filter(|v|!v.is_null()).map(atlas::Settings::read).transpose()?;
        let reports=array(&reconstruction["components"])?;let originals=array(sources)?;
        let append=reconstruction["schema"]=="asterion.e03-depth-appearance-component/1";
        if append&&(reports.len()!=1||reconstruction.as_object().map_or(0,|v|v.len())!=2){
            return Err("E_SCOPE: the bounded appearance stage must use exactly one measured component cohort".into());
        }
        let charge=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(charge)?;b.charge(charge.div_ceil(16)+1,c)?;
        let faces=scene(asset,b,c)?;
        let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].points),b,c)?;
        let mut result=asset.clone();
        let meshes=result["components"].as_array_mut().ok_or("E_TYPE: actual editable RGB-D surface")?;
        let mut attachments=Vec::new();let mut diagnostics=Vec::new();
        for (owner,mesh) in meshes.iter_mut().enumerate(){
            b.charge(32,c)?;
            let Some(report)=reports.iter().find(|r|r["component"]==mesh["id"]) else{continue};
            let mut captures=Vec::new();
            for receipt in array(&report["sources"])?{
                b.charge(32,c)?;
                let original=originals.get(count(&receipt["source"])?).ok_or("E_EVIDENCE: original RGB-D source ordinal")?;
                if let Some(view)=Capture::read(original,receipt,&asset["frame"],&p,b,c)?{
                    b.reserve(512)?;captures.push(view);
                }
            }
            if captures.is_empty(){continue;}
            let has_gloss=captures.iter().any(|capture|capture.gloss.is_some());
            let diffuse=captures.iter().filter(|v|v.gloss.is_none());
            if !diffuse.clone().any(|v|!v.heldout)||!diffuse.clone().any(|v|v.heldout){
                return Err("E_EVIDENCE: color reconstruction requires both fitted and separate original held-out captures".into());
            }
            let relightable=diffuse.clone().any(|capture|capture.diffuse_authority().is_some());
            let has_environment=diffuse.clone().any(|capture|capture.environment.is_some());
            if has_environment&&(!asset["timeline"].is_null()||array(&asset["components"])?.iter().any(|part|
                !part["parentComponent"].is_null()||!part["nodeTransform"].is_null()||!part["transform"].is_null())){
                return Err("E_FRAME: calibrated environmental transport needs the actual static shared metric reconstruction".into());
            }
            if has_environment&&(mesh["normals"].as_array().is_none_or(|v|v.len()!=mesh["vertices"].as_array().map_or(0,Vec::len))||
                array(&asset["materials"])?.iter().any(|m|m["alphaMode"].as_str().is_some_and(|v|v!="OPAQUE")||
                    m["gltf"]["alphaMode"].as_str().is_some_and(|v|v!="OPAQUE")||!m["nativeRayTransmission"].is_null())){
                return Err("E_EVIDENCE: reconstructed environmental transfer needs actual authored receiving normals and an opaque geometric obstruction scene".into());
            }
            let mut environment_views=Vec::new();
            for capture in diffuse.clone(){
                if let Some(env)=&capture.environment{
                    b.reserve(2048)?;b.charge(384,c)?;
                    environment_views.push(json!({"originalSha256":capture.digest,"heldout":capture.heldout,"environment":env.report()}));
                }
            }
            let native_matte_environment=has_environment&&!has_gloss;
            if has_gloss&&!relightable{
                return Err("E_EVIDENCE: independent directional specular fitting requires calibrated separate diffuse evidence, not captured display color".into());
            }
            let mut reference_scale=None;
            if relightable{
                if maximum_normalized.is_none(){return Err("E_AUTHORITY: no signed held-out reflectance verification threshold".into());}
                let (mut fit,mut heldout)=(std::collections::BTreeSet::new(),std::collections::BTreeSet::new());
                for capture in diffuse.clone(){
                    b.charge(32,c)?;
                    let (exposure,_,scale)=capture.diffuse_authority().ok_or("E_EVIDENCE: measured-light and unknown-light originals may not share one diffuse fit")?;
                    if reference_scale.replace(scale).is_some_and(|p|p!=scale){
                        return Err("E_EVIDENCE: fitted material requires the same calibrated diffuse reference scale".into());
                    }
                    if capture.heldout{heldout.insert(exposure);}else{fit.insert(exposure);}
                }
                if !fit.is_disjoint(&heldout){return Err("E_EVIDENCE: held-out material must be independently measured under different illumination".into());}
            }
            let material=count(&mesh["material"])?;
            if asset["materials"].get(material).is_none_or(|v|v["id"]!="unmeasured-diagnostic-surface")||
                !mesh["colors"].is_null()||mesh["faceMaterials"].as_array().is_some_and(|rows|!rows.is_empty()){
                return Err("E_AUTHORITY: observed RGB-D appearance cannot overwrite the mesh's independent authored material".into());
            }
            let name=mesh["id"].as_str().ok_or("E_TYPE: native RGB-D component identity")?.to_owned();
            if let Some(settings)=&texture_settings{
                let face_base=faces.partition_point(|face|face.owner<owner);
                let (atlas,proof)=atlas::fit(mesh,owner,&captures,relightable,maximum_normalized,face_base,&faces,&tree,&p,settings,b,c)?;
                let signed=&policy["directionalGloss"];
                let (gloss,roughness_map)=if has_gloss&&signed.get("maximumMeasuredRoughnessCharts").is_some(){
                    spatial_gloss(&captures,asset,mesh,owner,&atlas,face_base,&faces,&tree,&p,signed,b,c)?
                }else if has_gloss{
                    let got=gloss::fit(&captures,asset,mesh,owner,&[],&[],Some((&atlas,face_base)),&faces,&tree,&p,signed,None,b,c)?;
                    b.reserve(crate::native_program::value_bytes(&got,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                    (got,Value::Null)
                }else{(Value::Null,Value::Null)};
                let roughness=gloss["roughness"].as_f64().unwrap_or(1.);
                let ior=gloss["dielectricIor"].as_f64();
                let mut material=json!({"id":format!("captured-appearance:{name}"),"base_color":[1.,1.,1.,1.],
                    "unlit":!relightable,"metallic":0.,"roughness":roughness,"baseTexture":atlas.texture(b,c)?});
                if let Some(ior)=ior{material["ior"]=json!(ior);}
                if !roughness_map.is_null(){material["metallicRoughnessTexture"]=roughness_map;}
                if !gloss["standardSpecular"].is_null(){material["extensions"]["KHR_materials_specular"]=gloss["standardSpecular"].clone();}
                if native_matte_environment{material["extensions"]["KHR_materials_specular"]=matte_environment_material();}
                diagnostics.push(json!({"component":&name,
                    "authority":if relightable{"original-calibrated-diffuse-texture-candidate"}else{"captured-linear-radiance-texture-not-intrinsic-reflectance"},
                    "uvTexture":proof,"directionalGloss":gloss,"environmentViews":environment_views,"nativeMatteEnvironment":native_matte_environment,"reflectanceScale":reference_scale,"maximumHeldoutReflectanceResidualSigma":if relightable{maximum_normalized}else{None},
                    "heldoutUsedForFit":false,"empiricalAcceptance":"pending"}));
                attachments.push((mesh["id"].clone(),material));continue;
            }
            if has_gloss&&policy["directionalGloss"].get("maximumMeasuredRoughnessCharts").is_some(){
                return Err("E_AUTHORITY: measured spatial roughness requires an admitted editable UV atlas".into());
            }
            let (colors,observed_vertices,checks,fit_iterations,fit_converged)=b.with_live_scope(|b|{
                let n=array(&mesh["vertices"])?.len();
                if n==0{return Err("E_EVIDENCE: captured appearance requires an actual editable vertex field".into());}
                b.reserve(u64::try_from(n)?.checked_mul(384).ok_or("E_LIMIT: calibrated appearance accumulation")?)?;
                let mut accum=vec![[[0.;3];2];n];
                let mut normal=vec![BTreeMap::<usize,Point>::new();n];
                for capture in diffuse.clone().filter(|v|!v.heldout){
                    capture.observe(&faces,owner,&tree,&p,b,c,|s,b|{
                        for (v,w) in s.indices.into_iter().zip(s.weights).filter(|(_,w)|*w>0.){
                            b.charge(32,c)?;
                            for k in 0..3{
                                let gain=s.gain[k];
                                accum[v][0][k]=finite(accum[v][0][k]+w*gain*s.color[k])?;
                                accum[v][1][k]=finite(accum[v][1][k]+w*gain*gain)?;
                            }
                            for (j,a) in s.indices.into_iter().zip(s.weights).filter(|(_,a)|*a>0.){
                                if !normal[v].contains_key(&j){b.reserve(160)?;}
                                let term=normal[v].entry(j).or_insert([0.;3]);
                                for (k,value) in term.iter_mut().enumerate(){*value=finite(*value+w*a*s.gain[k]*s.gain[k])?;}
                            }
                        }
                        Ok(())
                    })?;
                }
                let mut colors=Vec::with_capacity(n);let mut observed=Vec::new();
                for (i,[rhs,weights]) in accum.iter().copied().enumerate(){
                    b.charge(16,c)?;
                    if weights.iter().all(|w|*w>0.){
                        let [r,g,z]=std::array::from_fn(|k|(rhs[k]/weights[k]).clamp(0.,1.));
                        colors.push([r,g,z,1.]);observed.push(i);
                    }else{colors.push([0.5,0.5,0.5,1.]);}
                }
                if observed.is_empty(){return Err("E_EVIDENCE: no calibrated RGB-D first hits observe the editable surface".into());}
                // Solve the actual barycentric observation system in bounded
                // [0,1] linear colour. The area-weighted field is a numerical
                // stabilizer only; it never creates coverage for unknown rows.
                let ridge=f64::EPSILON.sqrt();
                let mut completed=0usize;let mut converged=false;
                for _ in 0..p.iterations{
                    let mut change=0f64;
                    for &i in &observed{
                        b.charge(48,c)?;
                        let diagonal=*normal[i].get(&i).ok_or("E_INVARIANT: captured appearance normal matrix diagonal")?;
                        let stabilize=diagonal.map(|d|ridge*d);
                        let mut rhs:[f64;3]=std::array::from_fn(|k|accum[i][0][k]+stabilize[k]*accum[i][0][k]/accum[i][1][k]);
                        for (&j,&term) in &normal[i]{
                            b.charge(12,c)?;
                            if j!=i{for k in 0..3{rhs[k]-=term[k]*colors[j][k];}}
                        }
                        for (k,term) in rhs.into_iter().enumerate(){
                            let next=finite(term/(diagonal[k]+stabilize[k]))?.clamp(0.,1.);
                            change=change.max((next-colors[i][k]).abs());
                            colors[i][k]=next;
                        }
                    }
                    completed+=1;
                    if change<=ridge{converged=true;break;}
                }
                if relightable&&!converged{return Err("E_INCOMPLETE: bounded diffuse reconstruction did not settle on an observed field".into());}
                let mut checks=Vec::new();let mut compared=0usize;
                for capture in diffuse.clone().filter(|v|v.heldout){
                    let(mut count,mut square,mut maximum,mut maximum_sigma)=(0usize,0f64,0f64,0f64);
                    let hits=capture.observe(&faces,owner,&tree,&p,b,c,|s,_|{
                        if s.indices.into_iter().zip(s.weights).any(|(v,w)|w>0.&&accum[v][1].contains(&0.)){return Ok(());}
                        let estimate:Point=std::array::from_fn(|k|dot(s.weights,s.indices.map(|v|colors[v][k])));
                        let error:Point=std::array::from_fn(|k|estimate[k]*s.gain[k]-s.color[k]);
                        if relightable{
                            for k in 0..3{
                                let envelope=finite(s.radiance_error[k]+estimate[k]*s.gain_error[k])?;
                                maximum_sigma=maximum_sigma.max(finite(error[k].abs()/envelope)?);
                            }
                        }
                        square=finite(square+dot(error,error))?;maximum=maximum.max(error.into_iter().fold(0f64,|m,v|m.max(v.abs())));count+=1;
                        Ok(())
                    })?;
                    if relightable&&(count==0||maximum_sigma>maximum_normalized.ok_or("E_INVARIANT: held-out reflectance tolerance")?){
                        return Err("E_UNACCEPTED: calibrated held-out illumination cannot confirm the fitted diffuse surface".into());
                    }
                    compared=compared.checked_add(count).ok_or("E_LIMIT: held-out appearance sample count")?;
                    checks.push(json!({"originalSha256":capture.digest,"visibleDepthMatchedSamples":hits,"comparedFitFieldSamples":count,
                        "maximumAbsoluteChannelResidual":if count==0{None}else{Some(maximum)},
                        "rmsChannelResidual":if count==0{None}else{Some((square/(3.*count as f64)).sqrt())},
                        "illumination":capture.diffuse_authority().map(|v|v.0),
                        "calibrationSha256":capture.diffuse_authority().map(|v|v.1),
                        "maximumRadianceResidualSigma":relightable.then_some(maximum_sigma)}));
                }
                if compared==0{return Err("E_EVIDENCE: no independent original covers the fitted RGB-D appearance".into());}
                Ok((colors,observed,checks,completed,converged))
            })?;
            let returned=u64::try_from(colors.len())?.checked_mul(264).and_then(|n|n.checked_add(u64::try_from(checks.len()).ok()?.checked_mul(768)?))
                .ok_or("E_LIMIT: simultaneously retained editable appearance and original checks")?;
            b.reserve(returned)?;
            let gloss=if has_gloss{
                let got=gloss::fit(&captures,asset,mesh,owner,&colors,&observed_vertices,None,&faces,&tree,&p,&policy["directionalGloss"],None,b,c)?;
                b.reserve(crate::native_program::value_bytes(&got,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;got
            }else{Value::Null};
            let roughness=gloss["roughness"].as_f64().unwrap_or(1.);
            let ior=gloss["dielectricIor"].as_f64();
            diagnostics.push(json!({"component":&name,"authority":if relightable{"original-calibrated-diffuse-reflectance-candidate"}else{"captured-linear-radiance-not-intrinsic-reflectance"},
                "initialFitObservedVertexIndices":observed_vertices,"initialFitUnobservedVertexCount":colors.len()-observed_vertices.len(),
                "unknownDisplayColor":[0.5,0.5,0.5,1.], "heldoutViews":checks,
                "displayLaw":if !gloss["standardSpecular"].is_null(){"calibrated-standard-colored-and-grazing-dielectric-Fresnel"}
                    else if ior.is_some(){"calibrated-ordinary-dielectric-GGX-with-observed-Fresnel"}
                    else if has_gloss{"calibrated-ordinary-dielectric-GGX-with-known-Fresnel"}
                    else if relightable{"glTF-diffuse-base-color-approximation-not-an-exact-native-scattering-law"}else{"unlit-captured-linear-radiance-not-relightable-material"},
                "directionalGloss":gloss,"environmentViews":environment_views,"nativeMatteEnvironment":native_matte_environment,
                "reflectanceScale":reference_scale,"maximumHeldoutReflectanceResidualSigma":if relightable{maximum_normalized}else{None},
                "fitMethod":"box-constrained-barycentric-original-view-least-squares","fitIterations":fit_iterations,"fitConverged":fit_converged,"heldoutUsedForFit":false,
                "originalFitSha256":diffuse.filter(|v|!v.heldout).map(|v|v.digest).collect::<Vec<_>>(),
                "empiricalAcceptance":"pending"}));
            mesh["colors"]=json!(colors);
            let mut material=json!({"id":format!("captured-appearance:{name}"),"base_color":[1.,1.,1.,1.],
                "unlit":!relightable,"metallic":0.,"roughness":roughness});
            if let Some(ior)=ior{material["ior"]=json!(ior);}
            let specular=&diagnostics.last().ok_or("E_INVARIANT: actual angular appearance diagnostic")?["directionalGloss"]["standardSpecular"];
            if !specular.is_null(){material["extensions"]["KHR_materials_specular"]=specular.clone();}
            if native_matte_environment{material["extensions"]["KHR_materials_specular"]=matte_environment_material();}
            attachments.push((mesh["id"].clone(),material));
        }
        for (name,material) in attachments{
            let materials=result["materials"].as_array_mut().ok_or("E_TYPE: calibrated native appearance material catalogue")?;
            let i=materials.len();materials.push(material);
            let mesh=result["components"].as_array_mut().and_then(|rows|rows.iter_mut().find(|v|v["id"]==name))
                .ok_or("E_INVARIANT: preserved native RGB-D component")?;
            mesh["material"]=json!(i);
        }
        if diagnostics.is_empty(){return Err("E_EVIDENCE: no selected reconstruction component owns the admitted original color views".into());}
        if append{
            let previous=&asset["extras"]["asterionCapturedAppearance"];
            let planned=&diagnostics[0]["component"];
            if diagnostics.len()!=1||&reports[0]["component"]!=planned{
                return Err("E_BINDING: bounded optical fit did not resolve exactly its staged target".into());
            }
            if !previous.is_null(){
                let old=array(previous)?;
                let components=array(&asset["components"])?;
                let mut owners=std::collections::BTreeSet::new();
                // Preserve authenticated, already fitted components exactly,
                // while ensuring none of them can substitute a new fit.
                for row in old{
                    b.charge(96,c)?;
                    let key=row["component"].as_str().ok_or("E_BINDING: prior stage captured component")?;
                    let mesh=components.iter().find(|m|m["id"]==key).ok_or("E_BINDING: staged appearance owner no longer exists")?;
                    b.reserve(128)?;
                    if row["component"]==*planned||!owners.insert(key)||
                        asset["materials"].get(count(&mesh["material"])?).is_none_or(|m|m["id"]!=format!("captured-appearance:{key}")){
                        return Err("E_BINDING: staged appearance cannot replace or duplicate an already captured material".into());
                    }
                }
                let bytes=crate::native_program::value_bytes(previous,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
                let mut combined=old.clone();combined.extend(diagnostics);diagnostics=combined;
            }
        }
        result["extras"]["asterionCapturedAppearance"]=json!(diagnostics);
        Ok(json!({"asset":result}))
    })?;
    let amount=crate::native_program::value_bytes(&output,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(amount)?;b.charge(amount.div_ceil(16)+1,c)?;
    Ok(output)
}


#[allow(clippy::too_many_arguments)]
fn spatial_gloss(captures:&[Capture<'_>],asset:&Value,mesh:&Value,owner:usize,atlas:&atlas::Atlas,base:usize,
    faces:&[SceneFace],tree:&Bvh,p:&Policy,signed:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    use std::collections::{BTreeMap,BTreeSet};
    let maximum=count(&signed["maximumMeasuredRoughnessCharts"])?;
    let mut ids=BTreeSet::new();
    for i in 0..array(&mesh["triangles"])?.len(){
        b.charge(16,c)?;let chart=atlas.domain.chart_for_face(i).ok_or("E_BINDING: measured roughness chart of actual face")?;
        if !ids.contains(&chart){b.reserve(128)?;ids.insert(chart);}
        if ids.len()>maximum{return Err("E_LIMIT: explicit measured roughness chart capacity".into());}
    }
    if ids.len()<2{return Err("E_EVIDENCE: spatial roughness requires two or more independently observed editable UV charts".into());}
    let mut fits=Vec::new();let mut values=BTreeMap::new();let mut low=f64::NEG_INFINITY;let mut high=f64::INFINITY;
    for chart in ids{
        let fit=gloss::fit(captures,asset,mesh,owner,&[],&[],Some((atlas,base)),faces,tree,p,signed,Some(chart),b,c)?;
        b.reserve(crate::native_program::value_bytes(&fit,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let range=vector::<2>(&fit["fitCompatibleEnclosure"])?;
        low=low.max(range[0]);high=high.min(range[1]);
        let code=u8::try_from(count(&fit["greenLinearRoughnessByte"])?)?;
        b.reserve(192)?;values.insert(chart,code);fits.push(fit);
    }
    if low<=high||values.values().all(|v|Some(v)==values.values().next()){
        return Err("E_UNIDENTIFIED: original chart evidence does not separate spatially different roughness".into());
    }
    b.reserve((atlas.pixels.len() as u64).checked_mul(40).ok_or("E_LIMIT: actual retained calibrated roughness byte texture")?)?;
    let mut map=Vec::new();map.try_reserve_exact(atlas.pixels.len())?;
    for i in 0..atlas.domain.chart_ids.len(){b.charge(16,c)?;map.extend([0,atlas.domain.chart_scalar(i,&values)?,0,255]);}
    Ok((json!({"schema":"asterion.e03-observed-spatial-chart-ggx/1","roughness":1,"dielectricIor":null,
        "chartFits":fits,"chartGreenBytes":values,"heldoutUsedForFit":false,"observedChartEnclosuresDisjoint":true,
        "scope":"separately calibrated piecewise-constant isotropic roughness on every retained actual chart, standard linear green atlas; no unknown subchart variation inferred"}),
        json!({"shape":[atlas.domain.height,atlas.domain.width,4],"values":map,"texCoord":0,
            "sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"clamp"}})))
}

fn matte_environment_material()->Value{json!({"specularFactor":0,"specularColorFactor":[1,1,1]})}
pub(crate) fn verify_reopened(asset:&Value,decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(report)=asset.pointer("/extras/asterionCapturedAppearance") else{return Ok(None)};
    if decoded.pointer("/document/extras/asterionCapturedAppearance")!=Some(report){
        return Err("E_EXPORT: conventional scene omitted original RGB-D sample authority and unknown regions".into());
    }
    let parts=array(&decoded["parts"])?;
    let document_nodes=array(&decoded["nodes"])?;
    let mut verified=0usize;let mut observed_gloss=0usize;let mut observed_atlas=0usize;
    for (i,component) in array(&asset["components"])?.iter().enumerate(){
        b.charge(32,c)?;
        let name=&component["id"];
        let Some(observation)=array(report)?.iter().find(|r|&r["component"]==name)else{continue;};
        let mut meshes=parts.iter().filter(|part|part["mesh"].as_u64()==Some(i as u64));
        let part=meshes.next().ok_or("E_EXPORT: missing original RGB-D mesh")?;
        // The conventional verifier already checks every material partition
        // has identical COLOR_0 and that each face keeps its intended material.
        if document_nodes.iter().filter(|node|node["mesh"].as_u64()==Some(i as u64)&& &node["name"]==name).count()!=1{
            return Err("E_EXPORT: captured appearance escaped its exact original editable component".into());
        }
        let material=count(&part["material"])?;
        let wanted_unlit=asset["materials"][material]["unlit"]==true;
        let reopened_unlit=decoded["document"]["materials"][material]["extensions"]["KHR_materials_unlit"].is_object();
        if wanted_unlit!=reopened_unlit{
            return Err("E_EXPORT: conventional reopening changed the admitted captured-radiance or diffuse material law".into());
        }
        if observation["nativeMatteEnvironment"]==true{
            let raw=&decoded["document"]["materials"][material];
            if wanted_unlit||raw["pbrMetallicRoughness"]["metallicFactor"].as_f64()!=Some(0.)||
                raw["extensions"]["KHR_materials_specular"]!=matte_environment_material(){
                return Err("E_EXPORT: actual standard matte diffuse environment material changed".into());
            }
        }
        if !observation["directionalGloss"].is_null(){
            let lobe=&observation["directionalGloss"];
            let optical=&decoded["document"]["materials"][material]["pbrMetallicRoughness"];
            let raw_ior=&decoded["document"]["materials"][material]["extensions"]["KHR_materials_ior"]["ior"];
            let expected_ior=lobe["dielectricIor"].as_f64();
            let matched_ior=if let Some(value)=expected_ior{
                raw_ior.as_f64()==Some(value)&&asset["materials"][material]["ior"].as_f64()==Some(value)
            }else{raw_ior.is_null()||raw_ior.as_f64()==Some(1.5)};
            let spatial=lobe["schema"]=="asterion.e03-observed-spatial-chart-ggx/1";
            if !spatial&&lobe["schema"]!="asterion.e03-observed-ordinary-dielectric-ggx/1"||wanted_unlit||!matched_ior||
                optical.get("metallicRoughnessTexture").is_some()!=spatial||
                optical["metallicFactor"].as_f64()!=Some(0.)||optical["roughnessFactor"].as_f64()!=lobe["roughness"].as_f64()||
                asset["materials"][material]["roughness"].as_f64()!=lobe["roughness"].as_f64()||
                decoded["document"]["materials"][material]["extensions"]["KHR_materials_specular"]!=lobe["standardSpecular"]||
                asset["materials"][material]["extensions"]["KHR_materials_specular"]!=lobe["standardSpecular"]{
                return Err("E_EXPORT: independently reopened ordinary angular-scattering parameters differ from the qualified fit".into());
            }
            observed_gloss+=1;
        }
        if !observation["uvTexture"].is_null(){
            if observation["uvTexture"]["schema"]!="asterion.e03-original-fused-uv-texture/1"||!component["colors"].is_null()||
                part["colors"].as_object().is_none_or(|colors|!colors.is_empty())||
                decoded["document"]["materials"][material]["pbrMetallicRoughness"]["baseColorTexture"].is_null(){
                return Err("E_EXPORT: actual editable RGB-D atlas must not disappear or be multiplied by an unowned vertex field".into());
            }
            observed_atlas+=1;
            verified=verified.checked_add(1).ok_or("E_LIMIT: decoded RGB-D components")?;
            continue;
        }
        let source=array(&component["colors"])?;let actual=array(&part["colors"]["0"])?;
        if source.len()!=actual.len(){return Err("E_EXPORT: captured appearance vertex count changed".into());}
        for (x,y) in source.iter().zip(actual){
            b.charge(16,c)?;
            if vector::<4>(x)?.map(|v|f64::from(v as f32))!=vector::<4>(y)?{
                return Err("E_EXPORT: independently parsed COLOR_0 disagrees with the original captured appearance".into());
            }
        }
        verified=verified.checked_add(1).ok_or("E_LIMIT: decoded RGB-D components")?;
    }
    if verified!=array(report)?.len(){return Err("E_EXPORT: missing or repeated captured appearance component".into());}
    let actual_maps=if observed_atlas>0{crate::owned_surface::verify_export_materials(asset,decoded,b,c)?}else{Value::Null};
    Ok(Some(json!({"actualDecodedColorComponents":verified,"actualDecodedDirectionalGlossComponents":observed_gloss,
        "actualDecodedFusedUvTextures":observed_atlas,"actualDecodedAtlasPayloadVerification":actual_maps,
        "nativeAppearanceProvenancePreserved":true})))
}

#[cfg(test)] mod tests{
    use super::*;
    fn original(sha:&str,color:Point)->Value{
        json!({"handle":{"namespace":"source","revision":sha,"object":"source:rgbd"},
            "resourcePin":{"sha256":sha,"revision":sha},"sha256":sha,"value":{"width":3,"height":3,
                "depth":vec![1.;9],"valid":vec![true;9],"confidence":vec![1.;9],"sigma":vec![0.01;9],
                "registeredLinearRgb":{"schema":"asterion.calibrated-depth-linear-rgb/1","observable":"captured-linear-radiance",
                    "calibration":{"original":true},"pixels":vec![color;9]}}})
    }
    fn receipt(index:usize,source:&Value,role:&str)->Value{
        json!({"source":index,"sha256":source["sha256"],"handle":source["handle"],"resourcePin":source["resourcePin"],
            "frame":"world","state":"source-asserted-measured","explicitOriginalPartition":true,"partition":role,
            "camera":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]]})
    }
    #[test]
    fn original_rgbd_optics_cannot_observe_a_neighbour_that_fit_its_metric_camera()->Result<()>{
        let mut original=original(&"a".repeat(64),[0.3;3]);
        // A 4x4 capture has seven non-calibration pixels. Every pixel
        // inside the retained 3x3 camera aperture is deliberately invalid
        // radiance; one reused neighbor would fail native sample decoding.
        let stencil=[0,1,2,4,5,6,8,9,10];
        for (field,values) in [("depth",json!(vec![1.;16])),("valid",json!(vec![true;16])),
            ("confidence",json!(vec![1.;16])),("sigma",json!(vec![0.01;16]))]{
            original["value"][field]=values;
        }
        original["value"]["width"]=json!(4);original["value"]["height"]=json!(4);
        original["value"]["registeredLinearRgb"]["pixels"]=json!((0..16).map(|p|{
            if stencil.contains(&p){[-1.;3]}else{[0.3;3]}
        }).collect::<Vec<_>>());
        let mut receipt=receipt(0,&original,"fit");
        receipt["calibrationRegistration"]=json!({"actualCalibrationWorldLandmarks":[
            {"pixel":5,"localCalibrationStencilPixels":stencil}]});
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);
        // Optical first-hit admission requires an explicit original partition
        // and a nonzero held-out sample obligation. This focused stencil test
        // uses the fit capture only; it is not a complete reconstruction.
        assert!(Policy::read(&policy).is_err());
        policy["requireExplicitDepthPartition"]=json!(true);
        assert!(Policy::read(&policy).is_err());
        policy["minimumHeldoutSamples"]=json!(1);
        let p=Policy::read(&policy)?;
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let faces=[SceneFace{owner:0,local:[0,1,2],points:[[-1.,-1.,1.],[-1.,9.,1.],[9.,-1.,1.]],normals:None}];
        let tree=Bvh::build(1,8,|i|Ok(faces[i].points),&mut b,&c)?;
        let capture=Capture::read(&original,&receipt,&json!("world"),&p,&mut b,&c)?
            .ok_or("actual original RGB-D capture")?;
        let mut observed=Vec::new();
        let hits=capture.observe(&faces,0,&tree,&p,&mut b,&c,|sample,_|{
            observed.push(sample.pixel);Ok(())
        })?;
        assert_eq!(hits,7);
        assert!(observed.iter().all(|pixel|!stencil.contains(pixel)));
        receipt["calibrationRegistration"]["actualCalibrationWorldLandmarks"][0]["localCalibrationStencilPixels"][0]=json!(15);
        let invalid=Capture::read(&original,&receipt,&json!("world"),&p,&mut b,&c)?
            .ok_or("actual original RGB-D capture")?;
        assert!(invalid.observe(&faces,0,&tree,&p,&mut b,&c,|_,_|Ok(())).is_err());
        Ok(())
    }
    #[test]
    fn separate_capture_lighting_recovers_editable_diffuse_instead_of_one_baked_exposure()->Result<()>{
        fn capture(source:&str,light:&str,gain:Point,diffuse:Point)->Value{
            let rgb=std::array::from_fn(|k|gain[k]*diffuse[k]);
            let mut item=original(source,rgb);
            item["value"]["registeredLinearRgb"]["registeredLampTransfer"]=json!({
                "schema":"asterion.registered-lambertian-radiance-transfer/1","illuminantIdentity":light,
                "calibrationSha256":if light=="first"{"a".repeat(64)}else{"b".repeat(64)},
                "reflectanceScale":"registered-Lambertian-white-reference", "transfer":vec![gain;9],
                "transferSigma":vec![[0.0001;3];9],"radianceSigma":vec![[0.0001;3];9],"unclipped":vec![true;9]});
            item
        }
        let diffuse=[0.35,0.28,0.41];
        let fit=capture("original-fit","first",[0.45,0.6,0.7],diffuse);
        let heldout=capture("original-heldout","independent",[0.95,0.8,0.4],diffuse);
        let report=json!({"components":[{"component":"sheet","sources":[receipt(0,&fit,"fit"),receipt(1,&heldout,"heldout")]}]});
        let asset=json!({"frame":"world","materials":[{"id":"unmeasured-diagnostic-surface"}],"components":[{
            "id":"sheet","material":0,"vertices":[[-1.,-1.,1.],[-1.,5.,1.],[5.,-1.,1.]],"triangles":[[0,1,2]]}]});
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);policy["maximumHeldoutReflectanceResidualSigma"]=json!(3.);
        policy["requireExplicitDepthPartition"]=json!(true);policy["minimumHeldoutSamples"]=json!(1);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<27);
        let material=apply(&asset,&report,&json!([&fit,&heldout]),&policy,&mut b,&c)?;
        assert_eq!(material["asset"]["materials"][1]["unlit"],false);
        for raw in array(&material["asset"]["components"][0]["colors"])?{
            let color=vector::<4>(raw)?;
            for k in 0..3{assert!((color[k]-diffuse[k]).abs()<1e-10);}
        }
        let mut mismatched=heldout.clone();
        mismatched["value"]["registeredLinearRgb"]["pixels"]=json!(vec![[0.1;3];9]);
        assert!(apply(&asset,&report,&json!([&fit,&mismatched]),&policy,&mut b,&c).is_err());
        let mut same=heldout;
        same["value"]["registeredLinearRgb"]["registeredLampTransfer"]["illuminantIdentity"]=json!("first");
        assert!(apply(&asset,&report,&json!([&fit,same]),&policy,&mut b,&c).is_err());
        Ok(())
    }
    #[test]
    fn bounded_component_color_keeps_full_scene_occlusion_and_exact_set_of_native_materials()->Result<()>{
        let front=[original(&"a".repeat(64),[0.2,0.3,0.4]),original(&"b".repeat(64),[0.2,0.3,0.4])];
        let back=[original(&"c".repeat(64),[0.7,0.1,0.2]),original(&"d".repeat(64),[0.7,0.1,0.2])].map(|mut view|{
            view["value"]["depth"]=json!(vec![2.;9]);view
        });
        let mut farther=[receipt(0,&back[0],"fit"),receipt(1,&back[1],"heldout")];
        for member in &mut farther{member["camera"][0][3]=json!(-12.);}
        let near=[receipt(0,&front[0],"fit"),receipt(1,&front[1],"heldout")];
        let mut farther_global=farther.clone();
        farther_global[0]["source"]=json!(2);farther_global[1]["source"]=json!(3);
        let all=json!({"components":[{"component":"near","sources":near},{"component":"far","sources":farther_global}]});
        let one=|part:&str,captures:&[Value]|json!({"schema":"asterion.e03-depth-appearance-component/1",
            "components":[{"component":part,"sources":captures}]});
        let asset=json!({"frame":"world","materials":[{"id":"unmeasured-diagnostic-surface"}],"components":[
            {"id":"near","material":0,"vertices":[[-1.,-1.,1.],[-1.,9.,1.],[9.,-1.,1.]],"triangles":[[0,1,2]]},
            {"id":"far","material":0,"vertices":[[11.,-1.,2.],[11.,10.,2.],[22.,-1.,2.]],"triangles":[[0,1,2]]}]});
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);
        policy["requireExplicitDepthPartition"]=json!(true);policy["minimumHeldoutSamples"]=json!(1);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let first=apply(&asset,&one("near",&near),&json!(front),&policy,&mut b,&c)?;
        let staged=apply(&first["asset"],&one("far",&farther),&json!(back),&policy,&mut b,&c)?;
        let direct=apply(&asset,&all,&json!([front[0],front[1],back[0],back[1]]),&policy,&mut b,&c)?;
        assert_eq!(staged["asset"],direct["asset"]);
        assert!(apply(&first["asset"],&one("near",&near),&json!(front),&policy,&mut b,&c).is_err());
        let mut occluded=asset.clone();
        occluded["components"][0]["vertices"]=json!([[8.,-10.,1.],[8.,20.,1.],[35.,-10.,1.]]);
        assert!(apply(&occluded,&one("far",&farther),&json!(back),&policy,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn actual_multiple_original_views_fuse_distinct_editable_uv_texels_and_reopen_against_heldout()->Result<()>{
        let mut originals=(1..=3).map(|id|{
            let mut item=original(&id.to_string().repeat(64),[0.;3]);
            item["value"]["registeredLinearRgb"]["pixels"]=json!((0..9).map(|i|{
                let level=|n|atlas::srgb_decode(n);
                [level(75+i*12),level(150-i*8),level(30+i*15)]
            }).collect::<Vec<_>>());
            item
        }).collect::<Vec<_>>();
        let source_report=json!({"components":[{"component":"sheet","sources":originals.iter().enumerate().map(|(i,source)|
            receipt(i,source,if i==2{"heldout"}else{"fit"})).collect::<Vec<_>>()}]});
        let asset=json!({"frame":"world","materials":[{"id":"unmeasured-diagnostic-surface"}],"components":[{
            "id":"sheet","material":0,"vertices":[[-1.,-1.,1.],[-1.,5.,1.],[5.,-1.,1.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,-1.],[0.,0.,-1.],[0.,0.,-1.]],"uv":[[0.,0.],[0.,1.],[1.,0.]],
            "uvCharts":[{"firstFace":0,"faceCount":1}]}]});
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);
        policy["requireExplicitDepthPartition"]=json!(true);policy["minimumHeldoutSamples"]=json!(1);
        policy["originalUvTexture"]=json!({"schema":"asterion.e03-original-rgbd-uv-atlas-fit/1","width":4,"height":4,
            "maximumChartTexelPairs":128,"minimumFitViewsPerTexel":2,"minimumSupportedTexels":4,
            "minimumHeldoutMatchedPixelsPerView":4,"minimumQualifiedAtlasCoverage":0.2,"maximumHeldoutAbsoluteLinearRgbError":0.0001});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let got=apply(&asset,&source_report,&json!(originals),&policy,&mut b,&c)?;
        let result=&got["asset"];
        assert!(result["components"][0]["colors"].is_null());
        let texture=&result["materials"][1]["baseTexture"];
        assert_eq!(texture["shape"],json!([4,4,4]));
        assert_eq!(&array(&texture["values"])?[..4],&[json!(75),json!(150),json!(30),json!(255)]);
        assert_eq!(&array(&texture["values"])?[4..8],&[json!(87),json!(142),json!(45),json!(255)]);
        let report=&result["extras"]["asterionCapturedAppearance"][0]["uvTexture"];
        assert_eq!(report["measuredSupportRanges"],json!([[0,2],[4,6]]));
        assert_eq!(report["heldoutUsedForFitting"],false);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":result}),&mut b,&c)?;
        let mut decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&c)?;
        assert_eq!(verify_reopened(result,&decoded,&mut b,&c)?.unwrap()["actualDecodedFusedUvTextures"],1);
        let witness=json!({"sources":originals,"receipts":source_report["components"],"policy":policy});
        let checks=verify_reopened_directional(result,&decoded,&witness,&mut b,&c)?.unwrap();
        assert_eq!(checks["heldoutAtlasObservations"][0]["actualComparedAtlasSamples"],4);
        let mut scoped_receipt=source_report["components"][0]["sources"][2].clone();
        scoped_receipt["source"]=json!(0);
        let scoped=json!({"schema":"asterion.e03-depth-optical-component-replay/1","component":"sheet",
            "sources":[originals[2]],"receipts":[{"component":"sheet","sources":[scoped_receipt]}],"policy":policy});
        let bounded=verify_reopened_component(result,&decoded,&scoped,&mut b,&c)?;
        assert_eq!(bounded,checks);
        decoded["document"]["samplers"][0]["magFilter"]=json!(9729);
        assert!(verify_reopened_component(result,&decoded,&scoped,&mut b,&c).is_err());
        assert!(verify_reopened_directional(result,&decoded,&witness,&mut b,&c).is_err());
        originals[2]["value"]["registeredLinearRgb"]["pixels"]=json!(vec![[1.;3];9]);
        assert!(apply(&asset,&source_report,&json!(originals),&policy,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn two_registered_charts_fit_distinct_standard_green_roughness_and_reopen_original_cohorts()->Result<()>{
        let diffuse=[atlas::srgb_decode(86),atlas::srgb_decode(133),atlas::srgb_decode(174)];
        let initial=|id:u8|{
            let mut out=original(&id.to_string().repeat(64),[0.;3]);
            out["value"]["width"]=json!(4);
            for (name,value) in [("depth",json!(vec![1.;12])),("sigma",json!(vec![0.01;12])),
                ("valid",json!(vec![true;12])),("confidence",json!(vec![1.;12]))]{
                out["value"][name]=value;
            }
            out
        };
        let diffuse_view=|id:u8,gain:f64|{
            let mut out=initial(id);
            let colors=diffuse.map(|c|c*gain);
            out["value"]["registeredLinearRgb"]["pixels"]=json!(vec![colors;12]);
            out["value"]["registeredLinearRgb"]["registeredLampTransfer"]=json!({
                "schema":"asterion.registered-lambertian-radiance-transfer/1","illuminantIdentity":format!("diffuse-{id}"),
                "calibrationSha256":"b".repeat(64),"reflectanceScale":"registered-Lambertian-white-reference",
                "transfer":vec![[gain;3];12],"transferSigma":vec![[1e-5;3];12],"radianceSigma":vec![[1e-5;3];12],"unclipped":vec![true;12]});
            out
        };
        let lobe=|id:u8,light:Point|{
            let mut out=initial(id);
            let rgb=(0..12).map(|pixel|{
                let x=(pixel%4)as f64;let y=(pixel/4)as f64;let eye=(x*x+y*y+1.).sqrt();
                let v=[-x/eye,-y/eye,-1./eye];
                let h:Point=std::array::from_fn(|k|v[k]+light[k]);
                let norm=h[0].hypot(h[1]).hypot(h[2]);
                let nh=-h[2]/norm;let vn=-v[2];let ln=-light[2];let vh=dot(v,h)/norm;
                let rough=f64::from((if x<2.{97f32}else{177f32})/255.);
                let r4=rough.powi(4);let k=(1.+rough).powi(2)/8.;
                let f=0.04+0.96*(1.-vh).powi(5);
                let ggx=r4/(std::f64::consts::PI*(1.+nh*nh*(r4-1.)).powi(2));
                let p=f*ggx/(4.*(ln*(1.-k)+k)*(vn*(1.-k)+k));
                diffuse.map(|d|0.6*ln*((1.-f)*d/std::f64::consts::PI+p))
            }).collect::<Vec<_>>();
            out["value"]["registeredLinearRgb"]["pixels"]=json!(rgb);
            out["value"]["registeredLinearRgb"]["registeredDirectionalGloss"]=json!({
                "schema":"asterion.registered-directional-linear-gloss/1","calibrationSha256":"a".repeat(64),
                "illuminationIdentity":format!("angular-{id}"),"irradianceConvention":"absolute-directional-radiance-before-cosine",
                "ambientAndUnmodeledLightAbsent":true,"metricFrame":"world","directionToLight":light,"linearRadiance":([0.6;3]),
                "radianceSigma":vec![[0.00006;3];12],"unclipped":vec![true;12]});
            out
        };
        let originals=[diffuse_view(1,0.4),diffuse_view(2,0.6),diffuse_view(3,0.8),lobe(4,[0.,0.,-1.]),lobe(5,[0.6,0.,-0.8]),lobe(6,[0.,0.6,-0.8])];
        let report=json!({"components":[{"component":"two-finishes","sources":originals.iter().enumerate().map(|(i,o)|
            receipt(i,o,if i==2||i==5{"heldout"}else{"fit"})).collect::<Vec<_>>()}]});
        let asset=json!({"frame":"world","lengthUnit":"m","materials":[{"id":"unmeasured-diagnostic-surface"}],"components":[{
            "id":"two-finishes","material":0,"vertices":[[-0.7,-0.8,1.],[-0.7,2.4,1.],[1.4,2.4,1.],[1.4,-0.8,1.],
                [1.6,-0.8,1.],[1.6,2.4,1.],[3.7,2.4,1.],[3.7,-0.8,1.]],
            "triangles":[[0,1,2],[0,2,3],[4,5,6],[4,6,7]],"normals":vec![[0.,0.,-1.];8],
            "uv":[[0.05,0.1],[0.05,0.9],[0.35,0.9],[0.35,0.1],[0.65,0.1],[0.65,0.9],[0.95,0.9],[0.95,0.1]],
            "uvCharts":[{"firstFace":0,"faceCount":2},{"firstFace":2,"faceCount":2}]}]});
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);policy["maximumHeldoutReflectanceResidualSigma"]=json!(3.);
        policy["requireExplicitDepthPartition"]=json!(true);policy["minimumHeldoutSamples"]=json!(1);
        policy["originalUvTexture"]=json!({"schema":"asterion.e03-original-rgbd-uv-atlas-fit/1","width":16,"height":16,
            "maximumChartTexelPairs":4096,"minimumFitViewsPerTexel":2,"minimumSupportedTexels":4,
            "minimumHeldoutMatchedPixelsPerView":4,"minimumQualifiedAtlasCoverage":0.02,"maximumHeldoutAbsoluteLinearRgbError":0.0001});
        policy["directionalGloss"]=json!({"schema":"asterion.e03-ordinary-dielectric-gloss-acquisition/1",
            "maximumRetainedAngularSamples":128,"maximumFitIntervals":32768,"minimumDepthMatchedPixelsPerView":2,
            "minimumFitIlluminationViews":2,"maximumRadianceResidualSigma":3.,"maximumCompatibleRoughnessWidth":0.1,
            "fitIntervalResolution":0.00002,"minimumFitHalfAngleCosineSpan":0.04,"minimumInteriorBarycentricWeight":0.005,
            "minimumHeldoutLightDirectionCosineDeficit":0.01,"maximumMeasuredRoughnessCharts":2});
        let c=AtomicBool::new(false);let mut budget=Budget::new(1<<28,1<<30);
        let result=apply(&asset,&report,&json!(originals),&policy,&mut budget,&c)?;
        let result=&result["asset"];
        let proof=&result["extras"]["asterionCapturedAppearance"][0]["directionalGloss"];
        assert_eq!(proof["schema"],"asterion.e03-observed-spatial-chart-ggx/1");
        assert_ne!(proof["chartGreenBytes"]["0"],proof["chartGreenBytes"]["1"]);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"scene"});
        let replay=json!({"sources":originals,"receipts":report["components"],"policy":policy});
        let bytes=crate::owned_codec::encode(&codec,&json!({"scene":result}),&mut budget,&c)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":bytes["bytes"]}),&mut budget,&c)?;
        let verified=verify_reopened_directional(result,&decoded,&replay,&mut budget,&c)?.ok_or("missing fresh optical observation")?;
        assert_eq!(array(&verified["heldoutObservations"])?.len(),2);
        let mut wrong=result.clone();let values=wrong["materials"][1]["metallicRoughnessTexture"]["values"].as_array_mut().unwrap();
        for pixel in values.chunks_exact_mut(4){if pixel[1]!=255{pixel[1]=json!(10);}}
        let bytes=crate::owned_codec::encode(&codec,&json!({"scene":wrong}),&mut budget,&c)?;
        let changed=crate::owned_codec::decode(&codec,&json!({"bytes":bytes["bytes"]}),&mut budget,&c)?;
        assert!(verify_reopened_directional(result,&changed,&replay,&mut budget,&c).is_err());
        Ok(())
    }

    #[test]
    fn original_angular_exposures_identify_editable_dielectric_roughness_and_reopen_its_actual_lobe()->Result<()>{
        let diffuse=[0.35,0.28,0.41];
        let exact=0.52f64;
        let diffuse_view=|hex:&str,light:&str,transfer:Point|{
            let mut item=original(hex,std::array::from_fn(|i|transfer[i]*diffuse[i]));
            item["value"]["registeredLinearRgb"]["registeredLampTransfer"]=json!({
                "schema":"asterion.registered-lambertian-radiance-transfer/1","illuminantIdentity":light,
                "calibrationSha256":"a".repeat(64),"reflectanceScale":"registered-Lambertian-white-reference",
                "transfer":vec![transfer;9],"transferSigma":vec![[1e-5;3];9],"radianceSigma":vec![[1e-5;3];9],"unclipped":vec![true;9]});
            item
        };
        // Closed-form fixture radiometry is authored independently of the
        // fitted interval code. Pixels face the view and a suite of actual
        // controlled directional illuminants at different half angles.
        let angular_pixels=|illumination:&dyn Fn(Point)->(Point,Point),roughness:f64,index:f64,colored:Option<(f64,Point)>|{
            (0..9).map(|p|{
                let x=(p%3)as f64;let y=(p/3)as f64;let d=(x*x+y*y+1.).sqrt();
                let (light,incident)=illumination([x,y,1.]);
                let view=[-x/d,-y/d,-1./d];let axial=view[2]+light[2];
                let half_length=((view[0]+light[0]).powi(2)+(view[1]+light[1]).powi(2)+axial.powi(2)).sqrt();
                let hn=-axial/half_length;
                let vh=(1.+dot(view,light))/half_length;
                let a=roughness.powi(4);let d=a/(std::f64::consts::PI*(1.+hn*hn*(a-1.)).powi(2));
                let l=-light[2];let v=-view[2];let k=(1.+roughness).powi(2)/8.;
                let normal_fresnel=((index-1.)/(index+1.)).powi(2);
                let grazing=(1.-vh).powi(5);
                let f=colored.map_or([normal_fresnel+(1.-normal_fresnel)*grazing;3],|(weight,tint)|
                    tint.map(|color|weight*((1.-grazing)*(normal_fresnel*color).min(1.)+grazing)));
                let max_f=f.into_iter().fold(0.,f64::max);
                let visible=d/(4.*(l*(1.-k)+k)*(v*(1.-k)+k));
                std::array::from_fn::<_,3,_>(|i|incident[i]*l*((1.-max_f)*diffuse[i]/std::f64::consts::PI+f[i]*visible))
            }).collect::<Vec<_>>()
        };
        let angular_view=|hex:&str,identity:&str,light:Point,roughness:f64,index:f64|{
            let mut item=original(hex,[0.;3]);
            let colors=angular_pixels(&|_|(light,[0.6;3]),roughness,index,None);
            item["value"]["registeredLinearRgb"]["pixels"]=json!(colors);
            item["value"]["registeredLinearRgb"]["registeredDirectionalGloss"]=json!({
                "schema":"asterion.registered-directional-linear-gloss/1","calibrationSha256":"b".repeat(64),
                "illuminationIdentity":identity,"irradianceConvention":"absolute-directional-radiance-before-cosine",
                "ambientAndUnmodeledLightAbsent":true,"metricFrame":"world","directionToLight":light,"linearRadiance":([0.6;3]),
                "radianceSigma":vec![[2e-5;3];9],"unclipped":vec![true;9]});
            item
        };
        let punctual_view=|hex:&str,identity:&str,position:Point,spot:Option<(Point,f64,f64)>|{
            let mut item=original(hex,[0.;3]);
            let intensity=[5.,4.,3.];let cutoff=9f64;
            let colors=angular_pixels(&|surface|{
                let delta=[position[0]-surface[0],position[1]-surface[1],position[2]-surface[2]];
                let squared=dot(delta,delta);let distance=squared.sqrt();
                let light=delta.map(|v|v/distance);
                let beam=spot.map_or(1.,|(direction,inner,outer)|{
                    let ratio=((-dot(direction,light)-outer)/(inner-outer)).clamp(0.,1.);ratio*ratio
                });
                let white=beam*(1.-(squared/(cutoff*cutoff)).powi(2))/squared;
                (light,intensity.map(|v|v*white))
            },exact,1.5,None);
            item["value"]["registeredLinearRgb"]["pixels"]=json!(colors);
            item["value"]["registeredLinearRgb"]["registeredPositionalGloss"]=json!({
                "schema":"asterion.registered-positional-linear-gloss/1","calibrationSha256":"c".repeat(64),
                "illuminationIdentity":identity,"irradianceConvention":"absolute-radiant-intensity-per-steradian",
                "ambientAndUnmodeledLightAbsent":true,"metricFrame":"world","positionMetres":position,"linearRadiantIntensity":intensity,
                "rangeMetres":cutoff,"spot":spot.map(|(direction,inner,outer)|json!({"directionFromLight":direction,"cosInner":inner,"cosOuter":outer})),
                "radianceSigma":vec![[2e-5;3];9],"unclipped":vec![true;9]});
            item
        };
        let simultaneous=|hex:&str,exposure:&str,originals:&[&Value]|->Result<Value>{
            let mut original=original(hex,[0.;3]);let mut pixels=[[0.;3];9];let mut lights=Vec::new();
            for measured in originals{
                let rgb=&measured["value"]["registeredLinearRgb"];
                for (output,observed) in pixels.iter_mut().zip(array(&rgb["pixels"])?){
                    let bands:Point=vector(observed)?;
                    for k in 0..3{output[k]+=bands[k];}
                }
                let (meter,kind)=if !rgb["registeredDirectionalGloss"].is_null(){(&rgb["registeredDirectionalGloss"],"directional")}
                    else{let one=&rgb["registeredPositionalGloss"];(one,if one["spot"].is_null(){"point"}else{"spot"})};
                let mut entry=json!({"kind":kind,"emitterIdentity":meter["illuminationIdentity"],
                    "calibrationSha256":meter["calibrationSha256"],"irradianceConvention":meter["irradianceConvention"]});
                for field in ["directionToLight","linearRadiance","positionMetres","linearRadiantIntensity","rangeMetres","spot"]{
                    if let Some(value)=meter.get(field){entry[field]=value.clone();}
                }
                lights.push(entry);
            }
            original["value"]["registeredLinearRgb"]["pixels"]=json!(pixels);
            original["value"]["registeredLinearRgb"]["registeredSimultaneousGloss"]=json!({
                "schema":"asterion.registered-simultaneous-light-gloss/1","illuminationIdentity":exposure,
                "calibrationSha256":"d".repeat(64),"metricFrame":"world","ambientAndUnmodeledLightAbsent":true,
                "unclipped":vec![true;9],"radianceSigma":vec![[2e-5;3];9],"emitters":lights});
            Ok(original)
        };
        let originals=vec![diffuse_view(&"1".repeat(64),"diffuse-A",[0.45,0.6,0.7]),
            diffuse_view(&"2".repeat(64),"diffuse-held",[0.8,0.7,0.6]),
            angular_view(&"3".repeat(64),"specular-axis",[0.,0.,-1.],exact,1.5),
            angular_view(&"4".repeat(64),"specular-oblique",[-0.6,0.,-0.8],exact,1.5),
            angular_view(&"5".repeat(64),"specular-held",[0.,-0.8,-0.6],exact,1.5)];
        let receipts=originals.iter().enumerate().map(|(i,source)|receipt(i,source,if i==1||i==4{"heldout"}else{"fit"})).collect::<Vec<_>>();
        let report=json!({"components":[{"component":"sheet","sources":receipts}]});
        let asset=json!({"frame":"world","materials":[{"id":"unmeasured-diagnostic-surface"}],"components":[{
            "id":"sheet","material":0,"vertices":[[-1.,-1.,1.],[-1.,8.,1.],[8.,-1.,1.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,-1.],[0.,0.,-1.],[0.,0.,-1.]]}]});
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);policy["maximumHeldoutReflectanceResidualSigma"]=json!(3.);
        policy["requireExplicitDepthPartition"]=json!(true);policy["minimumHeldoutSamples"]=json!(1);
        policy["directionalGloss"]=json!({"schema":"asterion.e03-ordinary-dielectric-gloss-acquisition/1",
            "maximumRetainedAngularSamples":32,"maximumFitIntervals":50000,"minimumDepthMatchedPixelsPerView":4,
            "minimumFitIlluminationViews":2,"maximumRadianceResidualSigma":3.,"maximumCompatibleRoughnessWidth":0.015,
            "fitIntervalResolution":0.00001,"minimumFitHalfAngleCosineSpan":0.08,"minimumInteriorBarycentricWeight":0.04,
            "minimumHeldoutLightDirectionCosineDeficit":0.01});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let got=apply(&asset,&report,&json!(originals),&policy,&mut b,&c)?;
        let material=&got["asset"]["materials"][1];let estimated=real(&material["roughness"])?;
        assert!((estimated-exact).abs()<0.003);
        let proof=&got["asset"]["extras"]["asterionCapturedAppearance"][0]["directionalGloss"];
        assert_eq!(proof["fitViews"].as_array().unwrap().len(),2);
        assert_eq!(proof["heldoutViews"][0]["originalSha256"],originals[4]["sha256"]);
        assert_eq!(proof["heldoutUsedForFit"],false);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let bytes=crate::owned_codec::encode(&codec,&json!({"actual":got["asset"]}),&mut b,&c)?;
        let mut decoded=crate::owned_codec::decode(&codec,&json!({"bytes":bytes["bytes"]}),&mut b,&c)?;
        assert_eq!(verify_reopened(&got["asset"],&decoded,&mut b,&c)?.unwrap()["actualDecodedDirectionalGlossComponents"],1);
        decoded["document"]["materials"][1]["pbrMetallicRoughness"]["roughnessFactor"]=json!(0.9);
        assert!(verify_reopened(&got["asset"],&decoded,&mut b,&c).is_err());
        let mut mismatched=originals.clone();
        mismatched[4]=angular_view(&"5".repeat(64),"specular-held",[0.,-0.8,-0.6],0.9,1.5);
        assert!(apply(&asset,&report,&json!(mismatched),&policy,&mut b,&c).is_err());

        let mut mixed=originals.clone();
        mixed[3]=punctual_view(&"4".repeat(64),"measured-point",[-1.5,0.,-1.],None);
        let axis=[1.,5.,2.].map(|v|v/30f64.sqrt());
        mixed[4]=punctual_view(&"5".repeat(64),"independent-measured-spot",[0.,-4.,-1.],Some((axis,0.97,0.6)));
        let mixed_fit=apply(&asset,&report,&json!(mixed),&policy,&mut b,&c)?;
        assert!((real(&mixed_fit["asset"]["materials"][1]["roughness"])?-exact).abs()<0.003);
        let glb=crate::owned_codec::encode(&codec,&json!({"actual":mixed_fit["asset"]}),&mut b,&c)?;
        let readback=crate::owned_codec::decode(&codec,&json!({"bytes":glb["bytes"]}),&mut b,&c)?;
        let mut mixed_witness=json!({"sources":mixed,"receipts":report["components"],"policy":policy});
        let measured=verify_reopened_directional(&mixed_fit["asset"],&readback,&mixed_witness,&mut b,&c)?.unwrap();
        assert_eq!(measured["heldoutObservations"][0]["illuminationKind"],"spot");
        mixed_witness["sources"][4]["value"]["registeredLinearRgb"]["registeredPositionalGloss"]["linearRadiantIntensity"]=json!([10.,8.,6.]);
        assert!(verify_reopened_directional(&mixed_fit["asset"],&readback,&mixed_witness,&mut b,&c).is_err());

        let point=punctual_view(&"4".repeat(64),"shared calibrated point",[-1.5,0.,-1.],None);
        let spot=punctual_view(&"5".repeat(64),"novel heldout spotlight",[0.,-4.,-1.],Some((axis,0.97,0.6)));
        let mut banks=originals.clone();
        banks[3]=simultaneous(&"4".repeat(64),"actual simultaneous fit exposure",&[&originals[2],&point])?;
        banks[4]=simultaneous(&"5".repeat(64),"actual simultaneous independent exposure",&[&originals[2],&spot])?;
        let bank_fit=apply(&asset,&report,&json!(banks),&policy,&mut b,&c)?;
        assert!((real(&bank_fit["asset"]["materials"][1]["roughness"])?-exact).abs()<0.003);
        let glb=crate::owned_codec::encode(&codec,&json!({"actual":bank_fit["asset"]}),&mut b,&c)?;
        let readback=crate::owned_codec::decode(&codec,&json!({"bytes":glb["bytes"]}),&mut b,&c)?;
        let mut witness=json!({"sources":banks,"receipts":report["components"],"policy":policy});
        let read=verify_reopened_directional(&bank_fit["asset"],&readback,&witness,&mut b,&c)?.unwrap();
        assert_eq!(read["heldoutObservations"][0]["actuallyVisibleEmitterIndices"],json!([0,1]));
        witness["sources"][4]["value"]["registeredLinearRgb"]["registeredSimultaneousGloss"]["emitters"][1]["linearRadiantIntensity"]=json!([10.,8.,6.]);
        assert!(verify_reopened_directional(&bank_fit["asset"],&readback,&witness,&mut b,&c).is_err());
        banks[4]=simultaneous(&"5".repeat(64),"renamed nonindependent measurements",&[&originals[2],&point])?;
        assert!(apply(&asset,&report,&json!(banks),&policy,&mut b,&c).is_err());

        let mut colored_originals=originals.clone();
        let fixtures=[
            ("3","tint frontal",[0.,0.,-1.]),
            ("4","tint fit grazing",[0.7,0.7,-0.02f64.sqrt()]),
            ("5","tint unseen lamp",[0.9,0.4,-0.03f64.sqrt()]),
        ];
        let actual_tint=[1.6,0.7,0.25];let actual_strength=0.76;
        for (i,(digest,tag,light)) in fixtures.into_iter().enumerate(){
            let mut item=angular_view(&digest.repeat(64),tag,light,exact,1.5);
            let actual_radiance=if i==0{12.}else{0.6};
            item["value"]["registeredLinearRgb"]["calibration"]["maximumMeasuredLinearRadiance"]=json!(16.);
            item["value"]["registeredLinearRgb"]["registeredDirectionalGloss"]["linearRadiance"]=json!(([actual_radiance;3]));
            item["value"]["registeredLinearRgb"]["pixels"]=json!(
                angular_pixels(&|_|(light,[actual_radiance;3]),exact,1.5,Some((actual_strength,actual_tint))));
            colored_originals[i+2]=item;
        }
        assert!(real(&colored_originals[2]["value"]["registeredLinearRgb"]["pixels"][0][0])?>1.);
        let mut colored_policy=policy.clone();
        colored_policy["directionalGloss"]["fitColoredSpecular"]=json!({"knownRoughness":exact,"knownDielectricIor":1.5,
            "minimumSpecularStrength":0.2,"maximumCompatibleFresnelCoefficientWidth":0.12});
        let colored_fit=apply(&asset,&report,&json!(colored_originals),&colored_policy,&mut b,&c)?;
        let spec=&colored_fit["asset"]["materials"][1]["extensions"]["KHR_materials_specular"];
        assert!((real(&spec["specularFactor"])?-actual_strength).abs()<0.04);
        let tint:Point=vector(&spec["specularColorFactor"])?;
        assert!(tint.iter().zip(actual_tint).all(|(a,z)|(a-z).abs()<0.08));
        let glb=crate::owned_codec::encode(&codec,&json!({"actual":colored_fit["asset"]}),&mut b,&c)?;
        let mut readback=crate::owned_codec::decode(&codec,&json!({"bytes":glb["bytes"]}),&mut b,&c)?;
        let witness=json!({"sources":colored_originals,"receipts":report["components"],"policy":colored_policy});
        assert!(verify_reopened_directional(&colored_fit["asset"],&readback,&witness,&mut b,&c)?.is_some());
        readback["document"]["materials"][1]["extensions"]["KHR_materials_specular"]["specularFactor"]=json!(1.);
        assert!(verify_reopened_directional(&colored_fit["asset"],&readback,&witness,&mut b,&c).is_err());

        let mut joint_originals=originals;
        let actual_index=1.8;
        joint_originals[2]=angular_view(&"3".repeat(64),"specular-axis",[0.,0.,-1.],exact,actual_index);
        joint_originals[3]=angular_view(&"4".repeat(64),"specular-oblique",[-0.6,0.,-0.8],exact,actual_index);
        joint_originals[4]=angular_view(&"5".repeat(64),"specular-held",[0.,-0.8,-0.6],exact,actual_index);
        assert!(apply(&asset,&report,&json!(joint_originals),&policy,&mut b,&c).is_err());
        policy["directionalGloss"]["fitDielectricIor"]=json!({"minimum":1.2,"maximum":2.2,"maximumCompatibleWidth":0.04});
        let completed=apply(&asset,&report,&json!(joint_originals),&policy,&mut b,&c)?;
        let material=&completed["asset"]["materials"][1];
        assert!((real(&material["ior"])?-actual_index).abs()<0.008);
        assert!((real(&material["roughness"])?-exact).abs()<0.005);
        let receipt=&completed["asset"]["extras"]["asterionCapturedAppearance"][0]["directionalGloss"];
        assert_eq!(receipt["fitsDielectricIndex"],true);
        assert_eq!(receipt["heldoutUsedForFit"],false);
        let glb=crate::owned_codec::encode(&codec,&json!({"actual":completed["asset"]}),&mut b,&c)?;
        let mut reopened=crate::owned_codec::decode(&codec,&json!({"bytes":glb["bytes"]}),&mut b,&c)?;
        assert_eq!(reopened["document"]["materials"][1]["extensions"]["KHR_materials_ior"]["ior"],material["ior"]);
        assert!(verify_reopened(&completed["asset"],&reopened,&mut b,&c)?.is_some());
        let witness=json!({"sources":joint_originals,"receipts":report["components"],"policy":policy});
        let independent=verify_reopened_directional(&completed["asset"],&reopened,&witness,&mut b,&c)?.unwrap();
        assert_eq!(independent["observedComponents"],1);
        assert!(real(&independent["heldoutObservations"][0]["maximumRadianceResidualSigma"])?<3.);
        let mut wrong_normals=reopened.clone();
        wrong_normals["parts"][0]["normals"]=json!(([[0.7,0.,-0.7141428];3]));
        assert!(verify_reopened_directional(&completed["asset"],&wrong_normals,&witness,&mut b,&c).is_err());
        let mut wrong_axis=witness;
        wrong_axis["sources"][4]["value"]["registeredLinearRgb"]["registeredDirectionalGloss"]["metricFrame"]=json!("unregistered");
        assert!(verify_reopened_directional(&completed["asset"],&reopened,&wrong_axis,&mut b,&c).is_err());
        reopened["document"]["materials"][1]["extensions"]["KHR_materials_ior"]["ior"]=json!(1.5);
        assert!(verify_reopened(&completed["asset"],&reopened,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn original_environment_reconstructs_matte_and_relights_the_actual_native_and_reopened_surface()->Result<()>{
        use crate::scene_asset::{NativeAsset,NativeView,RenderBudget};
        let albedo=[0.24,0.36,0.52];
        let capture=|sha:&str,exposure:&str,sky:Point,ground:Point|{
            let mut raw=original(sha,std::array::from_fn(|i|sky[i]*albedo[i]));
            let reference=|id:&str,partition:&str,normal:Point,response:Point|{
                json!({"id":id,"partition":partition,"normal":normal,"unobstructedMatteDiffuseOnly":true,
                    "knownLinearReflectance":[0.5,0.5,0.5],"linearRadiance":response.map(|v|v*0.5),
                    "radianceSigma":[1e-5,1e-5,1e-5]})
            };
            raw["value"]["registeredLinearRgb"]["registeredEnvironmentTransfer"]=json!({
                "schema":"asterion.registered-matte-environment-transfer/1","illuminationIdentity":exposure,
                "calibrationSha256":"c".repeat(64),"metricFrame":"world","reflectanceScale":"registered-Lambertian-white-reference",
                "diffuseEnvironmentOnly":true,"worldUp":[0,0,-1],"samples":16,"maximumRays":100000,
                "maximumRadianceSigma":3.,"minimumReferenceAxisCosineSeparation":0.5,"maximumCompatibleRadianceWidth":0.002,
                "maximumQuadratureAbsoluteGainError":0.002,"radianceSigma":vec![[2e-5;3];9],"unclipped":vec![true;9],
                "referencePatches":[reference("up","fit",[0.,0.,-1.],sky),reference("down","fit",[0.,0.,1.],ground),
                    reference("lateral","heldout",[1.,0.,0.],std::array::from_fn(|i|0.5*(sky[i]+ground[i])))]});
            raw
        };
        let fit=capture(&"1".repeat(64),"first metered sky",[0.45,0.58,0.62],[0.25,0.32,0.37]);
        let independent=capture(&"2".repeat(64),"unseen metered sky",[0.68,0.63,0.56],[0.30,0.42,0.29]);
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);
        policy["maximumHeldoutReflectanceResidualSigma"]=json!(3.);
        policy["requireExplicitDepthPartition"]=json!(true);policy["minimumHeldoutSamples"]=json!(1);
        let base=json!({"frame":"world","joints":[],"materials":[{"id":"unmeasured-diagnostic-surface"}],"components":[{
            "id":"sheet","material":0,"vertices":[[-1.,-1.,1.],[-1.,8.,1.],[8.,-1.,1.]],"triangles":[[0,1,2]],
            "normals":[[0.,0.,-1.],[0.,0.,-1.],[0.,0.,-1.]]}]});
        let report=json!({"components":[{"component":"sheet","sources":[receipt(0,&fit,"fit"),receipt(1,&independent,"heldout")]}]});
        let originals=json!([fit,independent]);let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let obtained=apply(&base,&report,&originals,&policy,&mut b,&c)?;
        let asset=&obtained["asset"];
        let diffuse: [f64;4]=vector(&asset["components"][0]["colors"][0])?;
        assert!(diffuse[..3].iter().zip(albedo).all(|(a,z)|(a-z).abs()<0.007));
        assert_eq!(asset["materials"][1]["extensions"]["KHR_materials_specular"]["specularFactor"],0);
        let evidence=&asset["extras"]["asterionCapturedAppearance"][0]["environmentViews"];
        let native_budget=RenderBudget::default();
        let photograph=NativeAsset::from_mesh(asset,json!({}),&native_budget,&c)?;
        let view=|which:usize|NativeView::from_value(&json!({"lighting":evidence[which]["environment"]["renderLighting"],
            "camera":{"projection":"orthographic","position":[1.,1.,0.],"target":[1.,1.,1.],"up":[0.,1.,0.],"height":1.0,"near":0.01,"far":8.},
            "background":[0,0,0,0]}));
        let first=photograph.render(32,32,&view(0)?,&native_budget,&c)?;
        let second=photograph.render(32,32,&view(1)?,&native_budget,&c)?;
        let center=16*32+16;
        assert_ne!(first.face_ids()[center],u32::MAX);
        assert!(second.rgba()[4*center]>first.rgba()[4*center]);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let bytes=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&c)?;
        let mut reopened=crate::owned_codec::decode(&codec,&json!({"bytes":bytes["bytes"]}),&mut b,&c)?;
        let witness=json!({"sources":originals,"receipts":report["components"],"policy":policy});
        let read=verify_reopened_directional(asset,&reopened,&witness,&mut b,&c)?.unwrap();
        assert_eq!(read["heldoutEnvironmentObservations"][0]["actualReceivedGainMeasuredAgainstReopenedGeometry"],true);
        reopened["parts"][0]["normals"]=json!(([[0.,0.,1.];3]));
        assert!(verify_reopened_directional(asset,&reopened,&witness,&mut b,&c).is_err());
        let mut degenerate=originals;
        degenerate[0]["value"]["registeredLinearRgb"]["registeredEnvironmentTransfer"]["referencePatches"][1]["normal"]=json!([0,0,-1]);
        assert!(apply(&base,&report,&degenerate,&policy,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn fit_rgbd_does_not_learn_or_report_color_from_heldout_or_occluded_sources()->Result<()>{
        let fit=original("fit",[0.2,0.3,0.4]);let hold=original("hold",[0.9,0.3,0.4]);
        let result=json!({"components":[{"component":"sheet","sources":[receipt(0,&fit,"fit"),receipt(1,&hold,"heldout")]}]});
        let originals=json!([fit,hold]);
        let mut policy=crate::owned_poisson::tests::policy();policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);
        policy["requireExplicitDepthPartition"]=json!(true);policy["minimumHeldoutSamples"]=json!(1);
        let asset=json!({"frame":"world","materials":[{"id":"unmeasured-diagnostic-surface"}],"components":[{
            "id":"sheet","material":0,"vertices":[[-1.,-1.,1.],[-1.,5.,1.],[5.,-1.,1.]],"triangles":[[0,1,2]]}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<27);
        let got=apply(&asset,&result,&originals,&policy,&mut b,&c)?;
        let material=&got["asset"]["components"][0];
        let field=array(&material["colors"])?;
        for row in field{
            assert!((real(&row[0])?-0.2).abs()<1e-12);
        }
        let proof=&got["asset"]["extras"]["asterionCapturedAppearance"][0];
        assert!((real(&proof["heldoutViews"][0]["maximumAbsoluteChannelResidual"])?-0.7).abs()<1e-12);
        assert_eq!(proof["heldoutUsedForFit"],false);
        let recovered=field.iter().map(|row|vector::<4>(row).map(|p|p.map(|v|f64::from(v as f32)))).collect::<Result<Vec<_>>>()?;
        let mut reopened=json!({"document":{"extras":got["asset"]["extras"],"materials":[{},{"extensions":{"KHR_materials_unlit":{}}}]},"nodes":[{"mesh":0,"name":"sheet"}],
            "parts":[{"mesh":0,"material":1,"colors":{"0":recovered}}]});
        assert!(verify_reopened(&got["asset"],&reopened,&mut b,&c)?.is_some());
        reopened["parts"][0]["colors"]["0"][1][0]=json!(0.7);
        assert!(verify_reopened(&got["asset"],&reopened,&mut b,&c).is_err());
        let mut covered=asset.clone();
        covered["components"].as_array_mut().ok_or("E_FIXTURE: editable active scene")?.push(json!({
            "id":"occluder","material":0,"vertices":[[-1.,-1.,0.5],[-1.,5.,0.5],[5.,-1.,0.5]],"triangles":[[0,1,2]]}));
        assert!(apply(&covered,&result,&originals,&policy,&mut b,&c).is_err());
        Ok(())
    }
}
