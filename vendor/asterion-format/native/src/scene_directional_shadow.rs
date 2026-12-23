//! Native directional visibility on actual posed renderer triangles.
//! The same admitted posed geometry also supports sampled environmental
//! diffuse irradiance, posed area emission and explicitly bounded
//! reflection paths, without claiming viewer equivalence.
use super::{cross,dielectric_slab,dot,norm,position,sample,vector3,volume_absorption,Asset,Coord,NativeLighting,NativeMode,NativeView,RoughAxes,V3};
use crate::{native_geometry::{orientation_2d,orientation_3d,Bvh,Interval,Ray},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

#[derive(Clone,Copy,Debug)]
struct Environment{up:V3,sky:V3,ground:V3,samples:usize}
impl Environment{
    fn read(v:&Value)->Result<Self>{
        if v["schema"]!="asterion.native-cosine-sampled-diffuse-environment/1"||
            v.as_object().is_none_or(|m|m.len()!=5){
            return Err("E_SCOPE: typed native diffuse environment radiance and sample authority".into());
        }
        let up=vector3(&v["worldUp"])?;
        let sky=vector3(&v["skyRadiance"])?;let ground=vector3(&v["groundRadiance"])?;
        let samples=usize::try_from(v["samples"].as_u64().filter(|v|(4..=128).contains(v)).ok_or("E_LIMIT: explicit native environment sample grant")?)?;
        if (dot(up,up)-1.).abs()>2e-6||sky.iter().chain(&ground).any(|v|*v<0.||*v>1e6){
            return Err("E_RANGE: unit world environment orientation and nonnegative finite linear radiance".into());
        }
        Ok(Self{up,sky,ground,samples})
    }
    fn value(self)->Value{json!({"schema":"asterion.native-cosine-sampled-diffuse-environment/1","worldUp":self.up,
        "skyRadiance":self.sky,"groundRadiance":self.ground,"samples":self.samples})}
}

#[derive(Clone,Copy,Debug)]
pub(super) struct Policy{maximum_rays:u64,maximum_hits:usize,bias:f64,angular_radius:f64,angular_samples:usize,alpha_transmission:bool,
    environment:Option<Environment>,rgb_transmission:bool,emissive_area:bool,reflection_samples:usize,reflection_depth:usize,ideal_mirror:bool,mirror_depth:usize,rough_samples:usize,
    volume:Option<volume_absorption::Policy>,camera_background_absorption:bool,dielectric_slabs:bool}
impl Policy{
    pub(super) fn read(v:&Value)->Result<Self>{
        if v["schema"]!="asterion.native-directional-hard-shadow/1"
            ||v.as_object().is_none_or(|fields|fields.keys().any(|k|!matches!(k.as_str(),
                "schema"|"maximumRays"|"maximumIntersectionsPerRay"|"surfaceBiasMetres"|"angularRadiusDegrees"|"angularSamples"|
                "allowScalarAlphaTransmission"|"diffuseEnvironment"|"allowRGBSurfaceTransmission"|"includeEmissiveSurfaces"|"diffuseReflectionSamples"|"maximumDiffuseBounces"|"allowIdealMirrorTransport"|"maximumMirrorBounces"|"roughReflectionSamples"|"volumeAbsorption"|"attenuateCameraBackground"|"allowDielectricSlabTransmission"))){
            return Err("E_TYPE: exact signed directional shadow sampling profile".into());
        }
        let maximum_rays=v["maximumRays"].as_u64().filter(|n|(1..=8_000_000).contains(n)).ok_or("E_LIMIT: native shadow ray grant")?;
        let maximum_hits=usize::try_from(v["maximumIntersectionsPerRay"].as_u64().filter(|n|(1..=64).contains(n))
            .ok_or("E_LIMIT: retained occluder hypotheses per shadow ray")?)?;
        let bias=v["surfaceBiasMetres"].as_f64().filter(|v|v.is_finite()&&(0. ..=0.001).contains(v))
            .ok_or("E_SCOPE: bounded explicit directional shadow ray bias in metres")?;
        let angular_radius=v.get("angularRadiusDegrees").map(|value|value.as_f64().filter(|v|v.is_finite()&&(0. ..=12.).contains(v))
            .ok_or("E_SCOPE: admitted directional emitter angular radius")).transpose()?.unwrap_or(0.);
        let angular_samples=v.get("angularSamples").map(|value|value.as_u64().filter(|n|matches!(*n,1|4|8|16))
            .ok_or("E_SCOPE: explicitly bounded individual emitter visibility samples")).transpose()?.unwrap_or(1) as usize;
        if (angular_radius==0.)!=(angular_samples==1){return Err("E_SCOPE: a nonzero angular emitter needs independently sampled directions".into());}
        let alpha_transmission=v.get("allowScalarAlphaTransmission").map(|value|value.as_bool()
            .ok_or("E_TYPE: explicit native surface alpha transmission policy")).transpose()?.unwrap_or(false);
        let environment=v.get("diffuseEnvironment").map(Environment::read).transpose()?;
        let rgb_transmission=v.get("allowRGBSurfaceTransmission").map(|v|v.as_bool()
            .ok_or("E_TYPE: explicitly authorized native primary-color light transmission")).transpose()?.unwrap_or(false);
        let emissive_area=v.get("includeEmissiveSurfaces").map(|v|v.as_bool()
            .ok_or("E_TYPE: explicit native emissive area transport policy")).transpose()?.unwrap_or(false);
        if emissive_area&&environment.is_none(){return Err("E_SCOPE: area emitters require an explicit native hemisphere sample grant".into());}
        let reflection_samples=v.get("diffuseReflectionSamples").map(|v|v.as_u64().filter(|n|matches!(*n,4|8|16))
            .ok_or("E_LIMIT: explicit native reflected diffuse sampling grant")).transpose()?.unwrap_or(0)as usize;
        if reflection_samples!=0&&environment.is_none(){return Err("E_SCOPE: reflected diffuse irradiance requires an admitted native hemisphere".into());}
        let reflection_depth=if let Some(depth)=v.get("maximumDiffuseBounces"){
            if reflection_samples==0{return Err("E_SCOPE: diffuse path depth alone cannot admit native reflection rays".into());}
            usize::try_from(depth.as_u64().filter(|value|*value>0&&*value<=maximum_rays)
                .ok_or("E_LIMIT: actual diffuse path depth must fit its total signed ray grant")?)?
        }else{usize::from(reflection_samples!=0)};
        let ideal_mirror=v.get("allowIdealMirrorTransport").map(|value|value.as_bool()
            .ok_or("E_TYPE: explicitly authorized ideal native mirror transport")).transpose()?.unwrap_or(false);
        let mirror_depth=if let Some(depth)=v.get("maximumMirrorBounces"){
            if !ideal_mirror{return Err("E_SCOPE: a mirror depth limit alone cannot admit native mirror transport".into());}
            usize::try_from(depth.as_u64().filter(|v|*v>0&&*v<=maximum_rays).ok_or("E_LIMIT: native mirror depth must fit the signed ray grant")?)?
        }else{usize::from(ideal_mirror)};
        let rough_samples=v.get("roughReflectionSamples").map(|v|v.as_u64().filter(|n|*n>0&&*n<=maximum_rays)
            .ok_or("E_LIMIT: actual signed rough-reflection sampling within the ray grant")).transpose()?.unwrap_or(0);
        let dielectric_slabs=v.get("allowDielectricSlabTransmission").map(|v|v.as_bool()
            .ok_or("E_TYPE: explicit native parallel dielectric slab transport")).transpose()?.unwrap_or(false);
        let volume=v.get("volumeAbsorption").map(volume_absorption::Policy::read).transpose()?;
        if volume.and_then(volume_absorption::Policy::multiple).is_some_and(|p|p.orders as u64>maximum_rays){
            return Err("E_LIMIT: physical scattering orders must fit the actual signed ray allowance".into());
        }
        let camera_background_absorption=v.get("attenuateCameraBackground").map(|x|x.as_bool()
            .ok_or("E_TYPE: explicit native camera background absorption grant")).transpose()?.unwrap_or(false);
        if camera_background_absorption&&volume.is_none(){
            return Err("E_SCOPE: native camera background attenuation requires signed volume transport".into());
        }
        Ok(Self{maximum_rays,maximum_hits,bias,angular_radius,angular_samples,alpha_transmission,environment,rgb_transmission,emissive_area,
            reflection_samples,reflection_depth,ideal_mirror,mirror_depth,rough_samples:usize::try_from(rough_samples)?,volume,camera_background_absorption,dielectric_slabs})
    }
    pub(super) fn value(self)->Value{
        let mut value=json!({"schema":"asterion.native-directional-hard-shadow/1","maximumRays":self.maximum_rays,
            "maximumIntersectionsPerRay":self.maximum_hits,"surfaceBiasMetres":self.bias});
        if self.angular_samples>1{
            value["angularRadiusDegrees"]=json!(self.angular_radius);value["angularSamples"]=json!(self.angular_samples);
        }
        if self.alpha_transmission{value["allowScalarAlphaTransmission"]=json!(true);}
        if let Some(environment)=self.environment{value["diffuseEnvironment"]=environment.value();}
        if self.rgb_transmission{value["allowRGBSurfaceTransmission"]=json!(true);}
        if self.dielectric_slabs{value["allowDielectricSlabTransmission"]=json!(true);}
        if self.emissive_area{value["includeEmissiveSurfaces"]=json!(true);}
        if self.reflection_samples!=0{value["diffuseReflectionSamples"]=json!(self.reflection_samples);}
        if self.reflection_depth>1{value["maximumDiffuseBounces"]=json!(self.reflection_depth);}
        if self.ideal_mirror{value["allowIdealMirrorTransport"]=json!(true);}
        if self.mirror_depth>1{value["maximumMirrorBounces"]=json!(self.mirror_depth);}
        if self.rough_samples!=0{value["roughReflectionSamples"]=json!(self.rough_samples);}
        if let Some(volume)=self.volume{value["volumeAbsorption"]=volume.value();}
        if self.camera_background_absorption{value["attenuateCameraBackground"]=json!(true);}
        value
    }
    pub(super) fn describe(self)->Value{json!({"source":self.value(),"actualPosedScene":true,
        "maskSampling":"actual level-zero transformed UV and vertex alpha",
        "angularVisibility":if self.angular_samples>1{"deterministic solid-angle emitter samples"}else{"point direction"},
        "scalarPerSurfaceAlphaTransmission":self.alpha_transmission,
        "authoredRGBSurfaceTransmission":self.rgb_transmission,
        "parallelDielectricSlabTransmission":self.dielectric_slabs.then_some("Snell-angle two-interface Fresnel, Beer-Lambert and linear Stokes composition on actual sheet axes; no parallax offset or reflected image"),
        "sampledPosedAreaEmission":self.emissive_area,
        "diffuseEnvironment":self.environment.map(|env|json!({"worldFrame":true,"samples":env.samples,
            "scope":"native cosine quadrature against actual posed obstruction; no specular environment integration"})),
        "singleReflectedDiffuseBounceSamples":(self.reflection_depth==1).then_some(self.reflection_samples),
        "diffuseReflectionDepthLimit":self.reflection_depth,"reflectionSamplesPerSurface":self.reflection_samples,
        "nativeGeometricMirrorRaysAdmitted":self.ideal_mirror,"nativeMirrorBounceDepthLimit":self.mirror_depth,
        "roughConductorSamplesPerVisibleFragment":self.rough_samples,
        "homogeneousSecondaryLightAbsorption":self.volume.is_some_and(|policy|!policy.includes_affine()),
        "spatiallyAffineSecondaryLightAbsorptionAdmitted":self.volume.is_some_and(volume_absorption::Policy::includes_affine),
        "nativePrimaryCameraSurfaceVolumeAbsorption":self.volume.is_some(),
        "nativeSingleScatteringSamplesPerChord":self.volume.map_or(0,volume_absorption::Policy::scatter_samples),
        "nativeParticipatingScope":self.volume.filter(|p|p.scatter_samples()!=0).map(|p|if p.multiple().is_some(){
            "finite higher-order Henyey-Greenstein paths through actual posed media and surfaces; no unrestricted global illumination or infinite tail"
        }else{"single scattering with Henyey-Greenstein phase, actual posed media, emitter visibility and camera throughput"}),
        "nativeCameraBackgroundVolumeAbsorption":self.camera_background_absorption,
        "unrestrictedGlobalIllumination":false})}
    pub(super) fn has_environment(self)->bool{self.environment.is_some()}
    fn directions(self,direction:V3)->([V3;16],usize){
        let mut values=[direction;16];
        if self.angular_samples==1{return (values,1);}
        let tangent=norm(cross(if direction[1].abs()<0.9{[0.,1.,0.]}else{[1.,0.,0.]},direction));
        let bitangent=cross(direction,tangent);
        let cosine_extent=1.-libm::cos(self.angular_radius.to_radians());
        for (i,out) in values.iter_mut().take(self.angular_samples).enumerate(){
            let cosine=1.-cosine_extent*((i as f64+0.5)/self.angular_samples as f64);
            let sine=libm::sqrt((1.-cosine*cosine).max(0.));
            let phase=i as f64*2.399_963_229_728_653;
            let a=libm::cos(phase)*sine;let z=libm::sin(phase)*sine;
            *out=norm(std::array::from_fn(|k|(f64::from(direction[k])*cosine+f64::from(tangent[k])*a+f64::from(bitangent[k])*z)as f32));
        }
        (values,self.angular_samples)
    }
}
struct Face{
    instance:usize, triangle:usize, mirrored:bool,transmission_mates:[usize;3],
}
// Only an exact two-vertex hit can identify the same interface by its authored
// topology. A rounded zero or similar depth is not proof of a shared edge.
#[derive(Clone,Copy)]
struct SheetFace{law:dielectric_slab::Law,normal:V3}
struct Slabs{faces:Vec<Option<SheetFace>>,eligible:Vec<bool>}
fn interior_ray_edge(hit:&crate::native_geometry::Hit)->Option<usize>{
    let bounds=hit.barycentric_bounds;
    (0..3).find(|&i|bounds[i]==[0.;2] && bounds[(i+1)%3][0]>0. && bounds[(i+2)%3][0]>0.)
}

// Bind exact seams once per posed transmitting instance. Nontransmitting
// facets still contribute incidence, so a third facet cannot be ignored.
fn bind_transmission_mates(instance:&super::Instance,asset:&Asset,faces:&mut [Face],first:usize,
    meter:&mut Budget,c:&AtomicBool)->Result<()>{
    meter.with_live_scope(|meter|{
        let mut incidences=BTreeMap::<[u32;2],(usize,[(usize,usize);2])>::new();
        let geometry=&instance.geometry;
        let entries=geometry.triangles.len().checked_mul(3).ok_or("E_LIMIT: transmitting surface edge count")?;
        let comparisons=u64::from(usize::BITS-entries.leading_zeros())*32;
        let key=|row:[u32;3],opposite:usize|{
            let a=row[(opposite+1)%3];let b=row[(opposite+2)%3];
            [a.min(b),a.max(b)]
        };
        for (i,&row) in geometry.triangles.iter().enumerate(){
            meter.charge(48,c)?;
            let material=&asset.materials[instance.face_material(i)];
            if !(material.blend||material.ray_transmission.is_some()){continue;}
            for opposite in 0..3{
                meter.charge(comparisons,c)?;
                let edge=key(row,opposite);
                if let std::collections::btree_map::Entry::Vacant(entry)=incidences.entry(edge){
                    meter.reserve(128)?;
                    entry.insert((0,[(0,0);2]));
                }
            }
        }
        if incidences.is_empty(){return Ok(());}
        for (i,&row) in geometry.triangles.iter().enumerate(){
            meter.charge(96,c)?;
            for opposite in 0..3{
                meter.charge(comparisons,c)?;
                if let Some((count,owners))=incidences.get_mut(&key(row,opposite)){
                    if *count<2{owners[*count]=(i,opposite);}
                    *count=(*count).saturating_add(1).min(3);
                }
            }
        }
        for (count,[(a,ia),(b,ib)]) in incidences.into_values(){
            meter.charge(48,c)?;
            if count!=2||a==b||instance.face_material(a)!=instance.face_material(b){continue;}
            let u=geometry.triangles[a];let v=geometry.triangles[b];
            if u[(ia+1)%3]!=v[(ib+2)%3]||u[(ia+2)%3]!=v[(ib+1)%3]{continue;}
            let world=|i:u32|position(instance.world,geometry.positions[i as usize]).map(f64::from);
            let p=world(u[(ia+1)%3]);let q=world(u[(ia+2)%3]);
            let r=world(u[ia]);let s=world(v[ib]);
            if !orientation_3d([p,q,r,s],meter,c)?.is_eq(){continue;}
            let mut opposite_sides=false;
            for axis in 0..3{
                let project=|point:[f64;3]|[point[(axis+1)%3],point[(axis+2)%3]];
                let a=orientation_2d([p,q,r].map(project),meter,c)?;
                if a.is_eq(){continue;}
                let b=orientation_2d([p,q,s].map(project),meter,c)?;
                opposite_sides=b==a.reverse();break;
            }
            if opposite_sides{
                faces[a].transmission_mates[ia]=first+b;
                faces[b].transmission_mates[ib]=first+a;
            }
        }
        Ok(())
    })
}

#[derive(Clone,Copy)]
struct SurfaceBounce{face:u32,point:[f64;3],normal:V3,throughput:V3,mirror:bool}
#[derive(Clone,Copy)]
pub(super) struct Observation{triangles:usize,rays:u64,hits:u64,emitters:u64,reflections:u64,background_rays:u64,depth:usize,mirror_depth:usize,slab_crossings:u64,scatter_nodes:u64,
    higher_scatter_rays:u64,higher_scatter_nodes:u64,max_scatter_order:usize,max_higher_scatter_radiance:f64,
    work:u64,peak_bytes:u64}
impl Observation{
    pub(super) fn value(self)->Value{json!({"posedTriangles":self.triangles,"tracedRays":self.rays,
        "actualRayTriangleHits":self.hits,"emissiveHitEvents":self.emitters,"reflectedHitEvents":self.reflections,
        "actualCameraBackgroundRays":self.background_rays,"actualParallelDielectricSlabCrossings":self.slab_crossings,
        "evaluatedNativeSingleScatterSites":self.scatter_nodes,
        "evaluatedNativeInterVolumeRays":self.higher_scatter_rays,"evaluatedNativeHigherScatterSites":self.higher_scatter_nodes,
        "maximumActualScatteringOrder":self.max_scatter_order,"maximumHigherOrderSceneLinearRadiance":self.max_higher_scatter_radiance,
        "maximumActualDiffuseBounceDepth":self.depth,"maximumActualMirrorBounceDepth":self.mirror_depth,
        "observedRayKernelWork":self.work,"rayKernelPeakBytes":self.peak_bytes,
        "scope":"actual native sampled transport counts, not an artistic or external-viewer verdict"})}
}
pub(super) struct Shadow{faces:Vec<Face>,tree:Bvh,meter:Budget,policy:Policy,rays:u64,hits:u64,emitters:u64,reflections:u64,background_rays:u64,
    local_environment:Vec<[f64;3]>,local_reflection:Vec<[f64;3]>,reflection_lamps:Vec<(V3,V3)>,depth:usize,mirror_depth:usize,
    volumes:Option<volume_absorption::Volumes>,surface_eligible:Option<Vec<bool>>,slabs:Option<Slabs>,slab_crossings:u64,scatter_nodes:u64,
    secondary_surface:bool,higher_scatter_rays:u64,higher_scatter_nodes:u64,max_scatter_order:usize,max_higher_scatter_radiance:f64}
#[derive(Clone,Copy)]
struct ScatterNode{point:[f64;3],outgoing:[f64;3],anisotropy:f64,weight:[f64;3],order:usize,next:usize}
enum ScatterFrame{
    Node(ScatterNode),
    Leg{ray:Ray,axis:V3,path:volume_absorption::Path,throughput:[f64;3],order:usize,
        remaining:ScatterMass,chord:usize,sample:usize},
}
/// For every chord, event weights cannot exceed actual extinction loss.
/// This catches unresolved overlapping boundary quadrature rather than
/// introducing a gain factor or silently rescaling independent scatter.
struct ScatterMass{loss:[f64;3],used:[f64;3],samples:u64}
impl ScatterMass{
    fn new(loss:[f64;3])->Self{Self{loss,used:[0.;3],samples:0}}
    fn consume(&mut self,weight:[f64;3])->Result<()>{
        self.samples=self.samples.checked_add(1).ok_or("E_LIMIT: native volume event integration samples")?;
        for (used,(loss,weight)) in self.used.iter_mut().zip(self.loss.into_iter().zip(weight)){
            *used+=weight;
            let rounding=128.*f64::EPSILON*(self.samples as f64+1.);
            if !used.is_finite()||weight<0.||*used>loss+rounding{
                return Err("E_UNIDENTIFIED: actual scattering chord quadrature exceeds passive extinction loss; refine the signed integration grant".into());
            }
        }
        Ok(())
    }
}
#[derive(Clone,Copy)]
struct BounceFrame{surface:SurfaceBounce,throughput:[f64;3],next:usize,depth:usize,lit:bool}

fn push_bounce<T>(stack:&mut Vec<T>,frame:T,limit:usize,meter:&mut Budget)->Result<()>{
    if stack.len()==stack.capacity(){
        let target=stack.capacity().saturating_mul(2).max(1).min(limit);
        let additional=target.checked_sub(stack.len()).filter(|v|*v>0).ok_or("E_LIMIT: actual diffuse path stack depth")?;
        let unit=u64::try_from(std::mem::size_of::<T>())?;
        meter.reserve(u64::try_from(additional)?.checked_mul(unit).ok_or("E_LIMIT: actual native path stack memory")?)?;
        let old=u64::try_from(stack.capacity())?.checked_mul(unit).ok_or("E_LIMIT: concurrent native path stack growth")?;
        meter.reserve(old)?;
        let grown=stack.try_reserve_exact(additional);
        meter.release(old);
        grown?;
        meter.reserve(u64::try_from(stack.capacity().saturating_sub(target))?.checked_mul(unit).ok_or("E_LIMIT: actual native path extra capacity")?)?;
    }
    stack.push(frame);Ok(())
}
pub(super) fn wide_surface_normal(e:[f64;3],f:[f64;3],front:bool)->Result<V3>{
    let raw:[f64;3]=std::array::from_fn(|i|{
        let j=(i+1)%3;let k=(i+2)%3;e[j]*f[k]-e[k]*f[j]
    });
    let magnitude=raw[0].hypot(raw[1]).hypot(raw[2]);
    if !magnitude.is_finite()||magnitude==0.{
        return Err("E_UNIDENTIFIED: actual diffuse reflection cannot recover a finite posed surface frame".into());
    }
    Ok(raw.map(|v|(if front{v/magnitude}else{-v/magnitude})as f32))
}
/// Deterministic equal-probability quadrature of the normalized HG phase.
/// Ambient radiance is then averaged, not multiplied by an under-sampled
/// near-delta peak. `axis` points toward the incident source direction for
/// forward propagation into the camera ray.
fn phase_direction(axis:[f64;3],g:f64,index:usize,count:usize)->V3{
    let q=2.*(index as f64+0.5)/count as f64-1.;
    let den=1.+g*q;
    let cosine=if g.abs()>0.5{
        let r=(1.-g)*(1.+g)/den;
        (1.+g*g-r*r)/(2.*g)
    }else{
        // Cancellation-free limit at isotropy: mu(0,q)=q.
        (2.*q+g*(q*q+3.)+2.*g*g*q+g*g*g*(q*q-1.))/(2.*den*den)
    }.clamp(-1.,1.);
    let r=libm::sqrt((1.-cosine*cosine).max(0.));
    let phi=index as f64*2.399_963_229_728_653;
    let seed=if axis[0].abs()<0.8{[1.,0.,0.]}else{[0.,1.,0.]};
    let product=|a:[f64;3],b:[f64;3]|[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]];
    let tangent=product(axis,seed);
    let extent=tangent[0].hypot(tangent[1]).hypot(tangent[2]);
    let tangent=tangent.map(|v|v/extent);
    let bitangent=product(axis,tangent);
    let x=r*libm::cos(phi);let y=r*libm::sin(phi);
    std::array::from_fn(|k|(axis[k]*cosine+tangent[k]*x+bitangent[k]*y)as f32)
}
fn cosine_samples(samples:usize,meter:&mut Budget,c:&AtomicBool)->Result<Vec<[f64;3]>>{
    let mut result=Vec::new();
    meter.reserve(u64::try_from(samples)?.checked_mul(32).ok_or("E_LIMIT: actual native cosine direction storage")?)?;
    result.try_reserve_exact(samples)?;
    for i in 0..samples{
        meter.charge(256,c)?;
        let r2=(i as f64+0.5)/samples as f64;
        let angle=i as f64*2.399_963_229_728_653;
        let r=libm::sqrt(r2);
        result.push([r*libm::cos(angle),r*libm::sin(angle),libm::sqrt(1.-r2)]);
    }
    Ok(result)
}
impl Shadow{
    pub(super) fn new(asset:&Asset,view:&NativeView,policy:Policy,available_bytes:usize,work:&mut u64,limit:u64,c:&AtomicBool)->Result<Self>{
        if view.mode!=NativeMode::Surface||(view.lighting.directional.is_empty()&&!policy.has_environment()&&!policy.ideal_mirror&&policy.rough_samples==0&&policy.volume.is_none()&&!policy.dielectric_slabs){
            return Err("E_SCOPE: directional shadows require an actual lit native surface view".into());
        }
        let allowance=limit.checked_sub(*work).ok_or("E_RESOURCE_EXHAUSTED: shadow preparation outer work extent")?;
        let mut meter=Budget::new(u64::try_from(available_bytes)?,allowance);
        let prepared=(||->Result<_>{
        if let Some(measured)=asset.description.get("measuredNativeAffineShell"){
            if policy.volume.is_none_or(|p|p.value()!=measured["nativeVolumePolicy"])||!policy.camera_background_absorption{
                return Err("E_SCOPE: preserve the exact calibrated world-affine volume transport and camera attenuation in the retained scene".into());
            }
        }
        if let Some(retained)=asset.description.get("measuredNativeConductorFrame"){
            // This measured anisotropy has a world-tangent contract. A new
            // camera or independent actor is allowed; do not silently pivot
            // the measured coupon while keeping its old world tangent.
            meter.charge(u64::try_from(asset.instances.len())?.checked_mul(16).ok_or("E_LIMIT: measured conductor target lookup")?,c)?;
            let mut matching=asset.instances.iter().filter(|part|view.includes(part)&&
                retained["node"].as_u64()==Some(part.node as u64)&&retained["primitive"].as_u64()==Some(part.primitive as u64));
            let part=matching.next().ok_or("E_SCOPE: native playback must admit the actual measured world-UV surface")?;
            meter.charge((part.geometry.positions.len()as u64).checked_add(part.geometry.triangles.len()as u64)
                .and_then(|n|n.checked_mul(112)).ok_or("E_LIMIT: exact posed world-UV conductor surface")?,c)?;
            let boundary=volume_absorption::posed_boundary_digest(part,c)?;
            let tangent=vector3(&retained["worldTangent"])?;let fresnel=vector3(&retained["normalFresnelLinearRgb"])?;
            let alpha=serde_json::from_value::<[f32;2]>(retained["alpha"].clone())?;
            if matching.next().is_some()||retained["boundarySha256"]!=boundary.as_str()||
                part.geometry.triangles.iter().enumerate().any(|(face,_)|{
                    let material=&asset.materials[part.face_material(face)];
                    material.rough_conductor!=Some(fresnel)||material.rough_axes.is_none_or(|p|p.world!=tangent||p.alpha!=alpha)
                }){
                return Err("E_SCOPE: original world-UV conductor cannot silently follow unmeasured moving geometry or a different material law".into());
            }
        }
        let extent=asset.instances.iter().filter(|i|view.includes(i)).try_fold(0usize,|sum,instance|{
            sum.checked_add(instance.geometry.triangles.len()).ok_or("E_LIMIT: all actual posed shadow triangles")
        })?;
        meter.reserve(u64::try_from(extent)?.checked_mul(64).and_then(|v|v.checked_add(2048))
            .ok_or("E_LIMIT: retained posed shadow primitive references")?)?;
        let mut faces=Vec::new();faces.try_reserve_exact(extent)?;
        for (i,instance) in asset.instances.iter().enumerate().filter(|(_,i)|view.includes(i)){
            let first=faces.len();
            let mirrored=if policy.emissive_area||policy.reflection_samples!=0||policy.ideal_mirror||policy.rough_samples!=0{
                let w=instance.world;
                let column=|i:usize|[w[i][0],w[i][1],w[i][2]].map(f64::from);
                let orientation=orientation_3d([[0.;3],column(0),column(1),column(2)],&mut meter,c)?;
                if orientation.is_eq(){return Err("E_UNIDENTIFIED: singular actual light transport instance".into());}
                orientation.is_lt()
            }else{false};
            for triangle in 0..instance.geometry.triangles.len(){
                meter.charge(16,c)?;
                let material=&asset.materials[instance.face_material(triangle)];
                if material.mirror_reflectance.is_some()&&!policy.ideal_mirror{
                    return Err("E_SCOPE: admitted native surface view must explicitly authorize its authored ideal mirrors".into());
                }
                if material.rough_conductor.is_some()&&policy.rough_samples==0{
                    return Err("E_SCOPE: actual rough conductor needs separately admitted native view-dependent rays".into());
                }
                if material.dielectric_slab.is_some()&&!policy.dielectric_slabs{
                    return Err("E_SCOPE: actual angular dielectric slab requires its explicitly admitted light and camera law".into());
                }
                if material.ray_transmission.is_some()&&!policy.rgb_transmission{
                    return Err("E_SCOPE: an actual authored RGB transmitting surface requires its separately admitted native ray law".into());
                }
                if material.volume_absorption.is_some()&&policy.volume.is_none(){
                    return Err("E_SCOPE: actual absorption boundary needs a signed native volume view".into());
                }
                if material.blend&&!policy.alpha_transmission&&material.ray_transmission.is_none()&&material.volume_absorption.is_none()&&material.dielectric_slab.is_none(){
                    return Err("E_SCOPE: blended shadow surfaces need an actual typed transmission law".into());
                }
                faces.push(Face{instance:i,triangle,mirrored,transmission_mates:[usize::MAX;3]});
            }
            if policy.alpha_transmission||policy.rgb_transmission||policy.dielectric_slabs{
                bind_transmission_mates(instance,asset,&mut faces[first..],first,&mut meter,c)?;
            }
        }
        let tree=Bvh::build(faces.len(),8,|i|{
            let face=&faces[i];let instance=&asset.instances[face.instance];
            let g=&instance.geometry;
            Ok(g.triangles[face.triangle].map(|index|position(instance.world,g.positions[index as usize]).map(f64::from)))
        },&mut meter,c)?;
        let slabs=if policy.dielectric_slabs&&asset.materials.iter().any(|m|m.dielectric_slab.is_some()){
            let bytes=(faces.len()as u64).checked_mul((std::mem::size_of::<Option<SheetFace>>()+1)as u64)
                .ok_or("E_LIMIT: actual native angular material incidence")?;
            meter.reserve(bytes)?;
            let mut geometry=Vec::new();geometry.try_reserve_exact(faces.len())?;
            let mut eligible=Vec::new();eligible.try_reserve_exact(faces.len())?;
            for face in &faces{
                meter.charge(96,c)?;
                let instance=&asset.instances[face.instance];
                let material=&asset.materials[instance.face_material(face.triangle)];
                let sheet=material.dielectric_slab.map(|law|->Result<_>{
                    let [a,z,q]=instance.geometry.triangles[face.triangle]
                        .map(|j|position(instance.world,instance.geometry.positions[j as usize]).map(f64::from));
                    let normal=wide_surface_normal(std::array::from_fn(|k|z[k]-a[k]),std::array::from_fn(|k|q[k]-a[k]),true)?;
                    Ok(SheetFace{law,normal})
                }).transpose()?;
                eligible.push(sheet.is_some());geometry.push(sheet);
            }
            if eligible.iter().any(|v|*v){Some(Slabs{faces:geometry,eligible})}else{None}
        }else{None};
        let volumes=if policy.volume.is_some(){volume_absorption::Volumes::prepare(asset,view,policy.volume,&mut meter,c)?}else{None};
        let surface_eligible=if volumes.is_some(){
            meter.reserve(u64::try_from(faces.len())?.checked_add(64).ok_or("E_LIMIT: actual optical and geometric ray eligibility")?)?;
            let mut eligible=Vec::new();eligible.try_reserve_exact(faces.len())?;
            for face in &faces{
                meter.charge(16,c)?;
                eligible.push(asset.materials[asset.instances[face.instance].face_material(face.triangle)].volume_absorption.is_none());
            }
            Some(eligible)
        }else{None};
        let local_environment=cosine_samples(policy.environment.filter(|env|policy.emissive_area||
            policy.reflection_samples!=0||env.sky!=[0.;3]||env.ground!=[0.;3]).map_or(0,|env|env.samples),&mut meter,c)?;
        let local_reflection=cosine_samples(policy.reflection_samples,&mut meter,c)?;
        let reflection_lamps=if policy.reflection_samples==0&&policy.rough_samples==0{Vec::new()}else{
            let width=u64::try_from(view.lighting.directional.len())?;
            meter.charge(width.checked_mul(64).ok_or("E_LIMIT: actual reflected emitter catalog work")?,c)?;
            meter.reserve(width.checked_mul(64).ok_or("E_LIMIT: actual reflected emitter catalog")?)?;
            view.lighting.directional.clone()
        };
        Ok((faces,tree,local_environment,local_reflection,reflection_lamps,volumes,surface_eligible,slabs))
        })();
        *work=work.checked_add(meter.work).filter(|n|*n<=limit).ok_or("E_LIMIT: consumed directional shadow preparation work")?;
        let(faces,tree,local_environment,local_reflection,reflection_lamps,volumes,surface_eligible,slabs)=prepared?;
        let secondary_surface=surface_eligible.as_ref().is_some_and(|v|v.iter().any(|e|*e));
        Ok(Self{faces,tree,meter,policy,rays:0,hits:0,emitters:0,reflections:0,background_rays:0,local_environment,local_reflection,reflection_lamps,depth:0,mirror_depth:0,volumes,surface_eligible,slabs,slab_crossings:0,scatter_nodes:0,
            secondary_surface,higher_scatter_rays:0,higher_scatter_nodes:0,max_scatter_order:0,max_higher_scatter_radiance:0.})
    }
    pub(super) fn observation(&self)->Observation{
        Observation{triangles:self.faces.len(),rays:self.rays,hits:self.hits,emitters:self.emitters,reflections:self.reflections,background_rays:self.background_rays,depth:self.depth,mirror_depth:self.mirror_depth,
            slab_crossings:self.slab_crossings,scatter_nodes:self.scatter_nodes,
            higher_scatter_rays:self.higher_scatter_rays,higher_scatter_nodes:self.higher_scatter_nodes,
            max_scatter_order:self.max_scatter_order,max_higher_scatter_radiance:self.max_higher_scatter_radiance,
            work:self.meter.work,peak_bytes:self.meter.peak_bytes}
    }
    pub(super) fn camera_transmission(&mut self,point:V3,direction:[f64;3],parameter:f64,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        self.camera_transmission_world(point.map(f64::from),direction,parameter,true,work,limit,c)
    }
    pub(super) fn has_camera_scattering(&self)->bool{
        self.volumes.as_ref().is_some_and(volume_absorption::Volumes::has_scattering)
    }
    pub(super) fn has_camera_background_absorption(&self)->bool{
        self.policy.camera_background_absorption&&self.volumes.is_some()||self.slabs.is_some()||self.has_camera_scattering()
    }
    pub(super) fn background_transmission(&mut self,origin:[f64;3],direction:[f64;3],parameter:f64,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        if !self.has_camera_background_absorption(){return Err("E_SCOPE: independently enrolled actual camera background ray".into());}
        let value=self.camera_transmission_world(origin,direction,parameter,self.policy.camera_background_absorption||self.has_camera_scattering(),work,limit,c)?;
        self.background_rays=self.background_rays.checked_add(1).ok_or("E_LIMIT: actual camera background sample receipt")?;
        Ok(value)
    }
    fn camera_transmission_world(&mut self,point:[f64;3],direction:[f64;3],parameter:f64,include_volumes:bool,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        if (!include_volumes||self.volumes.is_none())&&self.slabs.is_none(){return Ok([1.;3]);}
        if !parameter.is_finite()||parameter<=0.{return Err("E_BINDING: actual finite camera optical segment".into());}
        let before=self.meter.work;
        self.meter.max_work=before.checked_add(limit.checked_sub(*work).ok_or("E_RESOURCE_EXHAUSTED: camera optical work")?)
            .ok_or("E_LIMIT: aggregate native camera optical work")?;
        self.rays=self.rays.checked_add(1).filter(|v|*v<=self.policy.maximum_rays)
            .ok_or("E_RESOURCE_EXHAUSTED: signed actual camera and light ray count")?;
        let ray=Ray{origin:point,direction};
        let mut crossings=0u64;
        let tree=&self.tree;let faces=&self.faces;let slabs=self.slabs.as_ref();let volumes=self.volumes.as_ref().filter(|_|include_volumes);let policy=self.policy;
        let value=self.meter.with_live_scope(|meter|{
            let volume=if let Some(volumes)=volumes{
                let path=volumes.trace(ray,meter,c)?;
                path.at(Some([parameter;2]),meter,c)?
            }else{[1.;3]};
            let Some(slabs)=slabs else{return Ok(volume);};
            let mut beam=dielectric_slab::Beam::new(direction)?;
            let delivered=|beam:&dielectric_slab::Beam|{
                let slab=beam.intensity();std::array::from_fn(|k|volume[k]*slab[k])
            };
            let mut excluded=[usize::MAX;64];let mut used=0usize;
            let extent=Interval::open(0.,parameter);
            for _ in 0..policy.maximum_hits{
                let Some(hit)=tree.closest_filtered(ray,extent,&excluded[..used],Some(&slabs.eligible),meter,c)?
                    else{return Ok(delivered(&beam));};
                meter.charge(1120,c)?;
                let duplicate=interior_ray_edge(&hit).is_some_and(|opposite|{
                    let mate=faces[hit.index].transmission_mates[opposite];
                    mate!=usize::MAX&&excluded[..used].binary_search(&mate).is_ok()
                });
                let insert=excluded[..used].binary_search(&hit.index).err().ok_or("E_INTEGRITY: duplicate actual slab hit")?;
                excluded.copy_within(insert..used,insert+1);excluded[insert]=hit.index;used+=1;
                if duplicate{continue;}
                let slab=slabs.faces[hit.index].ok_or("E_BINDING: actual posed camera dielectric face")?;
                beam.pass(slab.law,slab.normal)?;
                crossings=crossings.checked_add(1).ok_or("E_LIMIT: actual camera dielectric crossing count")?;
                if beam.intensity()==[0.;3]{return Ok([0.;3]);}
            }
            if tree.closest_filtered(ray,extent,&excluded[..used],Some(&slabs.eligible),meter,c)?.is_some(){
                return Err("E_RESOURCE_EXHAUSTED: actual camera dielectric surface chain exceeds signed hit grant".into());
            }
            Ok(delivered(&beam))
        });
        *work=work.checked_add(self.meter.work-before).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual camera optical work")?;
        self.slab_crossings=self.slab_crossings.checked_add(crossings).ok_or("E_LIMIT: actual dielectric ray crossings")?;
        value
    }
    fn camera_work<T>(&mut self,work:&mut u64,limit:u64,run:impl FnOnce(&mut Self)->Result<T>)->Result<T>{
        let before=self.meter.work;
        self.meter.max_work=before.checked_add(limit.checked_sub(*work).ok_or("E_RESOURCE_EXHAUSTED: native camera scattering work")?)
            .ok_or("E_LIMIT: aggregate native camera scattering work")?;
        let result=run(self);
        *work=work.checked_add(self.meter.work-before).filter(|v|*v<=limit)
            .ok_or("E_RESOURCE_EXHAUSTED: actual native camera scattering work")?;
        result
    }
    /// Integrate admitted orders of source radiance along the actual forward
    /// camera path. Surface and light transport use the same signed
    /// extinction, ray allowance, native poses and closed-shell crossings.
    pub(super) fn camera_participating(&mut self,asset:&Asset,lighting:&NativeLighting,origin:[f64;3],direction:[f64;3],maximum:f64,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<(V3,[f64;3])>{
        let samples=self.policy.volume.map_or(0,volume_absorption::Policy::scatter_samples);
        let multiple=self.policy.volume.and_then(volume_absorption::Policy::multiple);
        if samples==0||!self.has_camera_scattering(){
            return Err("E_INVARIANT: actual native participating material camera path".into());
        }
        let length=direction[0].hypot(direction[1]).hypot(direction[2]);
        if !maximum.is_finite()||maximum<=0.||!length.is_finite()||length==0.{
            return Err("E_BINDING: bounded finite actual native scattering camera segment".into());
        }
        let outgoing=direction.map(|v|-v/length);
        let baseline=self.meter.live_bytes;
        let result=(||->Result<_>{
            let path=self.camera_work(work,limit,|shadow|{
                shadow.meter.charge(96,c)?;
                shadow.rays=shadow.rays.checked_add(1).filter(|v|*v<=shadow.policy.maximum_rays)
                    .ok_or("E_RESOURCE_EXHAUSTED: signed actual light and camera ray count")?;
                shadow.volumes.as_ref().ok_or("E_INVARIANT: actual native scattering scene volumes")?
                    .trace(Ray{origin,direction},&mut shadow.meter,c)
            })?;
            let direct=self.camera_work(work,limit,|shadow|path.at(Some([maximum;2]),&mut shadow.meter,c))?;
            let slab=self.camera_transmission_world(origin,direction,maximum,false,work,limit,c)?;
            let transmittance=std::array::from_fn(|k|direct[k]*slab[k]);
            let mut event_mass=if multiple.is_some(){
                Some(ScatterMass::new(self.camera_work(work,limit,|shadow|
                    path.event_probability(Some(maximum),&mut shadow.meter,c))?))
            }else{None};
            let mut result=[0.;3];
            let mut indirect=[0.;3];
            for chord in 0..path.segment_count(){
                for index in 0..samples{
                    let Some(site)=self.camera_work(work,limit,|shadow|
                        path.scatter_site(chord,index,samples,maximum,&mut shadow.meter,c))?else{break;};
                    self.scatter_nodes=self.scatter_nodes.checked_add(1)
                        .ok_or("E_LIMIT: actual native scattering observation count")?;
                    let slab=if self.slabs.is_some()&&site.parameter>0.{
                        self.camera_transmission_world(origin,direction,site.parameter,false,work,limit,c)?
                    }else{[1.;3]};
                    let geometric=std::array::from_fn(|k|site.weighted_scattering[k]*site.view_transmission[k]);
                    if let Some(mass)=&mut event_mass{mass.consume(geometric)?;}
                    let weight=std::array::from_fn(|k|geometric[k]*f64::from(slab[k]));
                    if weight==[0.;3]{continue;}
                    self.max_scatter_order=self.max_scatter_order.max(1);
                    let in_scatter=self.scattering_illumination(asset,lighting,site.point,outgoing,site.anisotropy,work,limit,c)?;
                    for k in 0..3{result[k]+=in_scatter[k]*weight[k];}
                    if let Some(policy)=multiple{
                        let higher=self.scattering_higher_orders(asset,lighting,policy,
                            ScatterNode{point:site.point,outgoing,anisotropy:site.anisotropy,weight,order:1,next:0},work,limit,c)?;
                        for k in 0..3{indirect[k]+=higher[k];}
                    }
                }
            }
            let higher=indirect.into_iter().fold(0f64,f64::max);
            for k in 0..3{result[k]+=indirect[k];}
            if result.iter().any(|v|!v.is_finite()||*v<0.){return Err("E_NUMERIC: finite passive native camera in-scatter radiance".into());}
            self.max_higher_scatter_radiance=self.max_higher_scatter_radiance.max(higher);
            Ok((transmittance,result))
        })();
        self.meter.release(self.meter.live_bytes.saturating_sub(baseline));
        result
    }
    /// Trace successive physical scattering interactions in actual metric
    /// media. Each node elects HG-distributed directions. Each next chord
    /// owns density, wavelength-wise extinction, surfaces and its own
    /// independently metered emitter segment. Only the certified finite
    /// scattering orders are summed, never a repeated screen-space glow.
    fn scattering_higher_orders(&mut self,asset:&Asset,lighting:&NativeLighting,policy:volume_absorption::MultipleScattering,
        first:ScatterNode,work:&mut u64,limit:u64,c:&AtomicBool)->Result<[f64;3]>{
        let cap=policy.orders.checked_mul(2).and_then(|v|v.checked_add(1))
            .ok_or("E_LIMIT: explicit higher scattering depth-first continuation")?;
        let baseline=self.meter.live_bytes;
        let result=(||->Result<_>{
            let mut stack=Vec::new();
            push_bounce(&mut stack,ScatterFrame::Node(first),cap,&mut self.meter)?;
            let mut result=[0.;3];
            while let Some(next)=stack.last_mut(){
                self.camera_work(work,limit,|shadow|shadow.meter.charge(96,c))?;
                match next{
                    ScatterFrame::Node(node)=>{
                        if node.next==policy.directions{stack.pop();continue;}
                        let incoming=*node;
                        node.next+=1;
                        let axis=phase_direction(incoming.outgoing.map(|v|-v),incoming.anisotropy,incoming.next,policy.directions);
                        let ray=Ray{origin:incoming.point,direction:axis.map(f64::from)};
                        let (path,remaining)=self.camera_work(work,limit,|shadow|{
                            shadow.meter.charge(384,c)?;
                            shadow.rays=shadow.rays.checked_add(1).filter(|v|*v<=shadow.policy.maximum_rays)
                                .ok_or("E_RESOURCE_EXHAUSTED: signed actual inter-volume rays")?;
                            shadow.higher_scatter_rays=shadow.higher_scatter_rays.checked_add(1)
                                .ok_or("E_LIMIT: actual retained inter-volume ray receipts")?;
                            let path=shadow.volumes.as_ref().ok_or("E_INVARIANT: actual native multiple scattering scene volumes")?
                                .trace(ray,&mut shadow.meter,c)?;
                            let events=path.event_probability(None,&mut shadow.meter,c)?;
                            Ok((path,ScatterMass::new(events)))
                        })?;
                        let order=incoming.order.checked_add(1).ok_or("E_LIMIT: actual native scattering order")?;
                        let throughput=incoming.weight.map(|v|v/policy.directions as f64);
                        push_bounce(&mut stack,ScatterFrame::Leg{ray,axis,path,throughput,order,remaining,chord:0,sample:0},cap,&mut self.meter)?;
                    },
                    ScatterFrame::Leg{ray,axis,path,throughput,order,remaining,chord,sample}=>{
                        if *chord==path.segment_count(){
                            let bytes=path.retained_bytes()?;
                            stack.pop();
                            self.meter.release(bytes);
                            continue;
                        }
                        let i=*sample;
                        let lane=*chord;
                        *sample+=1;
                        if *sample==policy.chord_samples{*sample=0;*chord+=1;}
                        let Some(site)=self.camera_work(work,limit,|shadow|path.scatter_site(lane,i,policy.chord_samples,f64::INFINITY,&mut shadow.meter,c))?
                            else{*sample=0;*chord=lane+1;continue;};
                        let geometric=std::array::from_fn(|k|site.weighted_scattering[k]*site.view_transmission[k]);
                        remaining.consume(geometric)?;
                        let filtering=if self.secondary_surface{
                            self.transport_segment_impl(asset,None,ray.origin,*axis,false,false,false,Some(site.parameter),false,work,limit,c)?.0
                        }else{[1.;3]};
                        let weight=std::array::from_fn(|k|throughput[k]*geometric[k]*f64::from(filtering[k]));
                        if weight==[0.;3]{continue;}
                        let length=ray.direction[0].hypot(ray.direction[1]).hypot(ray.direction[2]);
                        if !length.is_finite()||length==0.{return Err("E_NUMERIC: actual finite inter-volume path direction".into());}
                        let outgoing=ray.direction.map(|v|-v/length);
                        let order=*order;
                        self.higher_scatter_nodes=self.higher_scatter_nodes.checked_add(1)
                            .ok_or("E_LIMIT: retained higher-order scattering interactions")?;
                        self.max_scatter_order=self.max_scatter_order.max(order);
                        let source=self.scattering_illumination(asset,lighting,site.point,outgoing,site.anisotropy,work,limit,c)?;
                        for k in 0..3{result[k]+=source[k]*weight[k];}
                        if order<policy.orders{
                            push_bounce(&mut stack,ScatterFrame::Node(ScatterNode{point:site.point,outgoing,
                                anisotropy:site.anisotropy,weight,order,next:0}),cap,&mut self.meter)?;
                        }
                    },
                }
            }
            if result.iter().any(|v|!v.is_finite()||*v<0.){return Err("E_NUMERIC: finite passive summed higher scattering source radiance".into());}
            Ok(result)
        })();
        self.meter.release(self.meter.live_bytes.saturating_sub(baseline));
        result
    }
    /// Absolute radiometer probe through the actual selected medium, not
    /// through a foreground solid or behind a material that is not in the
    /// isolated calibration law. Light-leg occluders remain operational.
    pub(super) fn probe_scattering(&mut self,asset:&Asset,lighting:&NativeLighting,origin:[f64;3],direction:[f64;3],maximum:f64,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<[f64;3]>{
        let clear=self.camera_work(work,limit,|shadow|{
            shadow.meter.charge(96,c)?;
            shadow.rays=shadow.rays.checked_add(1).filter(|v|*v<=shadow.policy.maximum_rays)
                .ok_or("E_RESOURCE_EXHAUSTED: signed actual light and calibration ray count")?;
            Ok(shadow.tree.closest_filtered(Ray{origin,direction},Interval::open(0.,maximum),&[],
                shadow.surface_eligible.as_deref(),&mut shadow.meter,c)?.is_none())
        })?;
        if !clear{return Err("E_EVIDENCE: independently observed scatter ray contains an unmodelled foreground interface".into());}
        let before=self.scatter_nodes;
        let (_,radiance)=self.camera_participating(asset,lighting,origin,direction,maximum,work,limit,c)?;
        if self.scatter_nodes==before{return Err("E_EVIDENCE: independently observed scatter ray misses the actual selected closed medium".into());}
        Ok(radiance)
    }
    pub(super) fn participating_background(&mut self,asset:&Asset,lighting:&NativeLighting,origin:[f64;3],direction:[f64;3],maximum:f64,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<(V3,[f64;3])>{
        let result=self.camera_participating(asset,lighting,origin,direction,maximum,work,limit,c)?;
        self.background_rays=self.background_rays.checked_add(1).ok_or("E_LIMIT: actual participating camera background ray receipt")?;
        Ok(result)
    }
    fn scattering_illumination(&mut self,asset:&Asset,lighting:&NativeLighting,point:[f64;3],outgoing:[f64;3],g:f64,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<[f64;3]>{
        let phase=|to_light:V3|{
            // Incoming propagation is source→site, opposite the visibility
            // ray. Stable denominator at g≈±1 and cosine≈±1.
            let norm=f64::from(to_light[0]).hypot(f64::from(to_light[1])).hypot(f64::from(to_light[2]));
            let cosine=(-outgoing.into_iter().zip(to_light).map(|(z,l)|z*f64::from(l)).sum::<f64>()/norm).clamp(-1.,1.);
            let a=g.abs();
            let d=(1.-a)*(1.-a)+2.*a*(1.-if g<0.{-cosine}else{cosine});
            (1.-a)*(1.+a)/(4.*std::f64::consts::PI*d*libm::sqrt(d))
        };
        let mut result=[0.;3];
        let policy=self.policy;
        for &(axis,radiance) in &lighting.directional{
            *work=work.checked_add(384*(policy.angular_samples as u64)).filter(|n|*n<=limit)
                .ok_or("E_RESOURCE_EXHAUSTED: native scattered directional emitter quadrature")?;
            crate::component::check(c)?;
            if radiance==[0.;3]{continue;}
            let (directions,count)=policy.directions(axis);
            for direction in directions.into_iter().take(count){
                let clear=self.transport_segment(asset,None,point,direction,false,false,false,None,work,limit,c)?.0;
                let weight=phase(direction)/count as f64;
                for k in 0..3{result[k]+=weight*f64::from(radiance[k])*f64::from(clear[k]);}
            }
        }
        let point_f32=point.map(|v|v as f32);
        if point_f32.iter().any(|v|!v.is_finite()){
            return Err("E_NUMERIC: actual scattering sample outside native positional optical range".into());
        }
        for emitter in &lighting.positional{
            *work=work.checked_add(384).filter(|n|*n<=limit)
                .ok_or("E_RESOURCE_EXHAUSTED: native scattered positional emitter work")?;
            crate::component::check(c)?;
            let Some((direction,radiance,distance))=emitter.incident(point_f32)?else{continue;};
            // Use the same rounded renderer origin from which the actual
            // finite emitter direction and distance were constructed.
            let clear=self.transport_segment(asset,None,point_f32.map(f64::from),direction,false,false,false,Some(distance),work,limit,c)?.0;
            let weight=phase(direction);
            for k in 0..3{result[k]+=weight*radiance[k]*f64::from(clear[k]);}
        }
        if let Some(environment)=policy.environment{
            for i in 0..environment.samples{
                *work=work.checked_add(384).filter(|n|*n<=limit)
                    .ok_or("E_RESOURCE_EXHAUSTED: native scattered environment quadrature")?;
                crate::component::check(c)?;
                let direction=phase_direction(outgoing.map(|v|-v),g,i,environment.samples);
                let sky=if dot(environment.up,direction)>=0.{environment.sky}else{environment.ground};
                if sky==[0.;3]&&!policy.emissive_area{continue;}
                let (clear,emitted,_)=self.transport_segment(asset,None,point,direction,policy.emissive_area,false,false,None,work,limit,c)?;
                let weight=1./environment.samples as f64;
                for k in 0..3{result[k]+=weight*(f64::from(sky[k])*f64::from(clear[k])+emitted[k]);}
            }
        }
        Ok(result)
    }
    pub(super) fn visibility(&mut self,asset:&Asset,face:u32,point:V3,direction:V3,work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        let policy=self.policy;
        let prep=u64::try_from(policy.angular_samples)?.checked_mul(384).ok_or("E_LIMIT: native shadow angular sampling work")?;
        *work=work.checked_add(prep).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: native shadow angular sampling work")?;
        let (directions,count)=policy.directions(direction);
        let mut transmitted=[0f32;3];
        for sample in directions.into_iter().take(count){
            let observed=self.ray(asset,face,point,sample,work,limit,c)?;
            for k in 0..3{transmitted[k]+=observed[k];}
        }
        Ok(transmitted.map(|v|v/count as f32))
    }
    pub(super) fn positional_visibility(&mut self,asset:&Asset,face:u32,point:V3,direction:V3,distance:f64,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        if !distance.is_finite()||distance<=0.{return Err("E_BINDING: actual finite segment to positional illuminator".into());}
        if distance<=self.policy.bias{
            return self.camera_transmission(point,direction.map(f64::from),distance,work,limit,c);
        }
        Ok(self.transport_to(asset,face,point.map(f64::from),direction,false,false,false,Some(distance),work,limit,c)?.0)
    }
    fn one_reflection(&mut self,asset:&Asset,hit:SurfaceBounce,env:Environment,work:&mut u64,limit:u64,c:&AtomicBool)->Result<[f64;3]>{
        self.depth=self.depth.max(1);
        let mut incoming=[0f64;3];
        let normal=hit.normal;
        let count=self.local_reflection.len();
        let measure=u64::try_from(count.checked_add(self.reflection_lamps.len()).ok_or("E_LIMIT: native reflected illumination extent")?)?;
        *work=work.checked_add(measure.checked_mul(384).ok_or("E_LIMIT: native reflected illumination work")?)
            .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual one-bounce sampling work")?;
        if env.sky!=[0.;3]||env.ground!=[0.;3]||self.policy.emissive_area{
            let tangent=norm(cross(if normal[1].abs()<0.9{[0.,1.,0.]}else{[1.,0.,0.]},normal));
            let bitangent=cross(normal,tangent);
            for i in 0..count{
                let [u,v,z]=self.local_reflection[i];
                let l=norm(std::array::from_fn(|k|(u*f64::from(tangent[k])+v*f64::from(bitangent[k])+z*f64::from(normal[k]))as f32));
                if dot(normal,l)<=0.{continue;}
                let sky=if dot(env.up,l)>=0.{env.sky}else{env.ground};
                if sky==[0.;3]&&!self.policy.emissive_area{continue;}
                // Never recurse: the second ray sees primary emitters and
                // obstruction only, never another reflected surface.
                let (seen,emitted,_)=self.transport(asset,hit.face,hit.point,l,self.policy.emissive_area,false,work,limit,c)?;
                for k in 0..3{incoming[k]+=(f64::from(sky[k])*f64::from(seen[k])+emitted[k])/count as f64;}
            }
        }
        for i in 0..self.reflection_lamps.len(){
            let (direction,emitted)=self.reflection_lamps[i];
            if emitted==[0.;3]{continue;}
            let (samples,total)=self.policy.directions(direction);
            *work=work.checked_add(u64::try_from(total)?.checked_mul(384).ok_or("E_LIMIT: reflected angular emitter work")?)
                .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual reflected angular emitter work")?;
            for direction in samples.into_iter().take(total){
                let cosine=f64::from(dot(normal,direction).clamp(0.,1.));
                if cosine==0.{continue;}
                let seen=self.transport(asset,hit.face,hit.point,direction,false,false,work,limit,c)?.0;
                for k in 0..3{incoming[k]+=f64::from(emitted[k])*f64::from(seen[k])*cosine/(std::f64::consts::PI*total as f64);}
            }
        }
        Ok(std::array::from_fn(|k|incoming[k]*f64::from(hit.throughput[k])))
    }

    fn multiple_reflections(&mut self,asset:&Asset,hit:SurfaceBounce,env:Environment,work:&mut u64,limit:u64,c:&AtomicBool)->Result<[f64;3]>{
        let baseline=self.meter.live_bytes;
        let result=(||->Result<_>{
            let mut stack=Vec::new();
            let depth_limit=self.policy.reflection_depth;
            push_bounce(&mut stack,BounceFrame{surface:hit,throughput:hit.throughput.map(f64::from),next:0,depth:1,lit:false},
                depth_limit,&mut self.meter)?;
            let samples=self.local_reflection.len();
            let mut output=[0f64;3];
            while let Some(frame)=stack.last_mut(){
                *work=work.checked_add(128).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual native reflection path traversal")?;
                let actual=*frame;
                let surface=actual.surface;
                let normal=surface.normal;
                self.depth=self.depth.max(actual.depth);
                if !actual.lit{
                    frame.lit=true;
                    for i in 0..self.reflection_lamps.len(){
                        let (direction,radiance)=self.reflection_lamps[i];
                        if radiance==[0.;3]{continue;}
                        let (directions,n)=self.policy.directions(direction);
                        *work=work.checked_add(u64::try_from(n)?.checked_mul(384).ok_or("E_LIMIT: reflected directional quadrature")?)
                            .filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual native reflected area-light sample work")?;
                        for l in directions.into_iter().take(n){
                            let cosine=f64::from(dot(normal,l).clamp(0.,1.));
                            if cosine==0.{continue;}
                            let visible=self.transport(asset,surface.face,surface.point,l,false,false,work,limit,c)?.0;
                            for k in 0..3{
                                output[k]+=actual.throughput[k]*f64::from(radiance[k])*f64::from(visible[k])*cosine/
                                    (std::f64::consts::PI*n as f64);
                            }
                        }
                    }
                    continue;
                }
                if actual.next==samples{stack.pop();continue;}
                frame.next+=1;
                let [u,v,z]=self.local_reflection[actual.next];
                let tangent=norm(cross(if normal[1].abs()<0.9{[0.,1.,0.]}else{[1.,0.,0.]},normal));
                let bitangent=cross(normal,tangent);
                let l=norm(std::array::from_fn(|k|(u*f64::from(tangent[k])+v*f64::from(bitangent[k])+z*f64::from(normal[k]))as f32));
                if dot(normal,l)<=0.{continue;}
                let sky=if dot(env.up,l)>=0.{env.sky}else{env.ground};
                let more=actual.depth<depth_limit;
                if sky==[0.;3]&&!self.policy.emissive_area&&!more{continue;}
                let (seen,emitted,next)=self.transport(asset,surface.face,surface.point,l,self.policy.emissive_area,more,work,limit,c)?;
                let path_weight=actual.throughput.map(|weight|weight/samples as f64);
                for k in 0..3{output[k]+=path_weight[k]*(f64::from(sky[k])*f64::from(seen[k])+emitted[k]);}
                if let Some(surface)=next{
                    let throughput=std::array::from_fn(|k|path_weight[k]*f64::from(surface.throughput[k]));
                    if throughput!=[0.;3]{
                        push_bounce(&mut stack,BounceFrame{surface,throughput,next:0,depth:actual.depth+1,lit:false},
                            depth_limit,&mut self.meter)?;
                    }
                }
            }
            if output.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual native multi-path radiance accumulation".into());}
            Ok(output)
        })();
        self.meter.live_bytes=baseline;result
    }

    /// E[incident radiance * visibility] under cosine importance
    /// sampling. The Lambertian π cancels in the consuming diffuse BRDF.
    /// We do not claim a continuous integral from finitely many samples.
    pub(super) fn diffuse_environment(&mut self,asset:&Asset,face:u32,point:V3,shading:V3,geometric:V3,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        let Some(env)=self.policy.environment else{return Ok([0.;3]);};
        if env.sky==[0.;3]&&env.ground==[0.;3]&&!self.policy.emissive_area&&self.policy.reflection_samples==0{return Ok([0.;3]);}
        if shading.iter().chain(&geometric).any(|v|!v.is_finite())||dot(shading,shading)<0.5||dot(geometric,geometric)<0.5{
            return Err("E_SCOPE: actual oriented nondegenerate environment receiving facet".into());
        }
        let prep=u64::try_from(self.local_environment.len())?.checked_mul(256).ok_or("E_LIMIT: native cosine diffuse integration work")?;
        *work=work.checked_add(prep).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual native environmental sampling work")?;
        let tangent=norm(cross(if shading[1].abs()<0.9{[0.,1.,0.]}else{[1.,0.,0.]},shading));
        let bitangent=cross(shading,tangent);
        let mut sum=[0f64;3];
        for i in 0..self.local_environment.len(){
            let [u,v,z]=self.local_environment[i];
            let l=norm(std::array::from_fn(|k|(u*f64::from(tangent[k])+v*f64::from(bitangent[k])+z*f64::from(shading[k]))as f32));
            // Do not trace through the back of the actual geometric
            // receiving triangle when a normal map tilts the lobe.
            if dot(geometric,l)<=0.{continue;}
            let radiance=if dot(env.up,l)>=0.{env.sky}else{env.ground};
            let emissive=self.policy.emissive_area;
            let reflection=self.policy.reflection_samples!=0;
            if radiance==[0.;3]&&!emissive&&!reflection{continue;}
            let (visible,emitted,bounce)=self.transport(asset,face,point.map(f64::from),l,emissive,reflection,work,limit,c)?;
            let indirect=if let Some(hit)=bounce{
                if self.policy.reflection_depth==1{self.one_reflection(asset,hit,env,work,limit,c)?}
                else{self.multiple_reflections(asset,hit,env,work,limit,c)?}
            }else{[0.;3]};
            for k in 0..3{sum[k]+=f64::from(radiance[k])*f64::from(visible[k])+emitted[k]+indirect[k];}
        }
        let value=sum.map(|accum|(accum/env.samples as f64)as f32);
        if value.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: finite native sampled emitter radiance".into());}
        Ok(value)
    }
    pub(super) fn mirror(&mut self,asset:&Asset,face:u32,point:V3,outgoing:V3,normal:V3,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        self.mirror_from(asset,face,point.map(f64::from),outgoing,normal,work,limit,c)
    }
    fn mirror_from(&mut self,asset:&Asset,face:u32,point:[f64;3],outgoing:V3,normal:V3,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        if !self.policy.ideal_mirror{return Err("E_SCOPE: actual native ideal mirror transport is not enrolled".into());}
        let reflected=|normal:V3,outgoing:V3|->Result<V3>{
            let cosine=dot(normal,outgoing);
            if !cosine.is_finite()||cosine<=0.||dot(normal,normal)<0.5||dot(outgoing,outgoing)<0.5{
                return Err("E_UNIDENTIFIED: actual camera and geometric mirror normal give no finite front reflection".into());
            }
            Ok(norm(std::array::from_fn(|k|2.*cosine*normal[k]-outgoing[k])))
        };
        let mut direction=reflected(normal,outgoing)?;
        let mut origin=point;let mut excluded=face;
        let mut throughput=[1f64;3];let mut radiance=[0f64;3];
        let env=self.policy.environment;
        for depth in 1..=self.policy.mirror_depth{
            *work=work.checked_add(256).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual camera mirror path work")?;
            self.mirror_depth=self.mirror_depth.max(depth);
            let (visible,emitted,hit)=self.transport_path(asset,excluded,origin,direction,true,
                self.policy.reflection_depth>0,depth<self.policy.mirror_depth,work,limit,c)?;
            let source=env.map_or([0.;3],|sample|if dot(sample.up,direction)>=0.{sample.sky}else{sample.ground});
            for i in 0..3{radiance[i]+=throughput[i]*(f64::from(source[i])*f64::from(visible[i])+emitted[i]);}
            let Some(surface)=hit else{break;};
            if surface.mirror{
                for i in 0..3{throughput[i]*=f64::from(surface.throughput[i]);}
                if throughput==[0.;3]{break;}
                direction=reflected(surface.normal,direction.map(|v|-v))?;
                excluded=surface.face;origin=surface.point;continue;
            }
            if let Some(env)=env{
                let indirect=if self.policy.reflection_depth==1{self.one_reflection(asset,surface,env,work,limit,c)?}
                    else{self.multiple_reflections(asset,surface,env,work,limit,c)?};
                for i in 0..3{radiance[i]+=throughput[i]*indirect[i];}
            }
            break;
        }
        let value=radiance.map(|v|v as f32);
        if value.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual native ideal reflected scene radiance".into());}
        Ok(value)
    }
    pub(super) fn rough_conductor(&mut self,asset:&Asset,face:u32,point:V3,outgoing:V3,normal:V3,f0:V3,roughness:f32,
        axes:Option<RoughAxes>,work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        let samples=self.policy.rough_samples;
        if samples==0{return Err("E_SCOPE: actual native rough-conductor path law is not enrolled".into());}
        let nv=f64::from(dot(normal,outgoing));
        let isotropic=f64::from(roughness).powi(2);
        let (alpha_x,alpha_y,tangent)=if let Some(axes)=axes{
            let size=axes.world.iter().map(|v|v.abs()).fold(0f32,f32::max);
            if !size.is_finite()||size<=0.{return Err("E_SCOPE: actual native anisotropy world tangent reference".into());}
            let direction=norm(axes.world.map(|v|v/size));
            let in_plane=std::array::from_fn(|i|direction[i]-dot(direction,normal)*normal[i]);
            if dot(in_plane,in_plane)<=64.*f32::EPSILON*f32::EPSILON{
                return Err("E_UNIDENTIFIED: actual rough surface cannot resolve the signed anisotropy tangent".into());
            }
            (f64::from(axes.alpha[0]),f64::from(axes.alpha[1]),norm(in_plane))
        }else{(isotropic,isotropic,norm(cross(if normal[1].abs()<0.9{[0.,1.,0.]}else{[1.,0.,0.]},normal)))};
        if !nv.is_finite()||nv<=0.||[alpha_x,alpha_y].iter().any(|a|!a.is_finite()||*a<=0.||*a>1.){
            return Err("E_UNIDENTIFIED: actual geometric rough conductor has invalid viewing or distribution state".into());
        }
        let bitangent=cross(normal,tangent);
        let geometry=|vector:V3,cosine:f64|{
            let x=alpha_x*f64::from(dot(tangent,vector));let y=alpha_y*f64::from(dot(bitangent,vector));
            2.*cosine/(cosine+x.hypot(y).hypot(cosine))
        };
        let gv=geometry(outgoing,nv);
        let fresnel=|vh:f64|f0.map(|f|f64::from(f)+(1.-f64::from(f))*(1.-vh).powi(5));
        let mut radiance=[0f64;3];
        let local_budget=u64::try_from(samples)?.checked_mul(640).ok_or("E_LIMIT: GGX native sample work")?;
        *work=work.checked_add(local_budget).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual native GGX sample work")?;
        for i in 0..samples{
            if c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED: actual native rough conductor paths".into());}
            let t=(i as f64+0.5)/samples as f64;
            let slope=(t/(1.-t)).sqrt();
            let phase=i as f64*2.399_963_229_728_653;
            let (x,y)=(alpha_x*slope*libm::cos(phase),alpha_y*slope*libm::sin(phase));
            let normalization=x.hypot(y).hypot(1.);
            let h=norm(std::array::from_fn(|k|((x*f64::from(tangent[k])+y*f64::from(bitangent[k])+f64::from(normal[k]))/normalization)as f32));
            let vh=dot(outgoing,h);
            if vh<=0.{continue;}
            let l=norm(std::array::from_fn(|k|2.*vh*h[k]-outgoing[k]));
            let nl=f64::from(dot(normal,l));
            let nh=f64::from(dot(normal,h));
            if nl<=0.||nh<=0.{continue;}
            let (visible,emission,hit)=self.transport_path(asset,face,point.map(f64::from),l,true,
                self.policy.reflection_depth>0,self.policy.ideal_mirror,work,limit,c)?;
            let environment=self.policy.environment.map_or([0.;3],|env|if dot(env.up,l)>=0.{env.sky}else{env.ground});
            let mut secondary=[0f64;3];
            if let Some(surface)=hit{
                if surface.mirror{
                    let incoming=self.mirror_from(asset,surface.face,surface.point,l.map(|v|-v),surface.normal,work,limit,c)?;
                    secondary=std::array::from_fn(|k|f64::from(incoming[k])*f64::from(surface.throughput[k]));
                }else if let Some(env)=self.policy.environment{
                    secondary=if self.policy.reflection_depth==1{self.one_reflection(asset,surface,env,work,limit,c)?}
                        else{self.multiple_reflections(asset,surface,env,work,limit,c)?};
                }
            }
            // Primary GGX half-vector density D(h)*(n·h), transformed
            // through specular reflection. D cancels against the BRDF.
            let weight=gv*geometry(l,nl)*f64::from(vh)/(nv*nh*samples as f64);
            let specular=fresnel(f64::from(vh).clamp(0.,1.));
            for k in 0..3{
                radiance[k]+=weight*specular[k]*(f64::from(environment[k])*f64::from(visible[k])+emission[k]+secondary[k]);
            }
        }
        for i in 0..self.reflection_lamps.len(){
            let (direction,source)=self.reflection_lamps[i];
            if source==[0.;3]{continue;}
            let (directions,total)=self.policy.directions(direction);
            *work=work.checked_add(u64::try_from(total)?.checked_mul(640).ok_or("E_LIMIT: GGX directional emitter work")?)
                .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual rough conductor emitter samples")?;
            for l in directions.into_iter().take(total){
                let nl=f64::from(dot(normal,l));
                if nl<=0.{continue;}
                let h=norm(std::array::from_fn(|k|outgoing[k]+l[k]));
                let nh=f64::from(dot(normal,h)).clamp(0.,1.);
                let vh=f64::from(dot(outgoing,h)).clamp(0.,1.);
                let hx=f64::from(dot(tangent,h))/alpha_x;
                let hy=f64::from(dot(bitangent,h))/alpha_y;
                let denominator=hx*hx+hy*hy+nh*nh;
                let distribution=1./(std::f64::consts::PI*alpha_x*alpha_y*denominator*denominator);
                let weight=distribution*gv*geometry(l,nl)/(4.*nv*total as f64);
                let seen=self.transport(asset,face,point.map(f64::from),l,false,false,work,limit,c)?.0;
                let reflectance=fresnel(vh);
                for k in 0..3{radiance[k]+=weight*reflectance[k]*f64::from(source[k])*f64::from(seen[k]);}
            }
        }
        let result=radiance.map(|v|v as f32);
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual native rough reflection radiance".into());}
        Ok(result)
    }
    fn ray(&mut self,asset:&Asset,face:u32,point:V3,direction:V3,work:&mut u64,limit:u64,c:&AtomicBool)->Result<V3>{
        Ok(self.transport(asset,face,point.map(f64::from),direction,false,false,work,limit,c)?.0)
    }
    fn transport(&mut self,asset:&Asset,face:u32,origin:[f64;3],direction:V3,emissive:bool,reflection:bool,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<(V3,[f64;3],Option<SurfaceBounce>)>{
        self.transport_path(asset,face,origin,direction,emissive,reflection,false,work,limit,c)
    }
    fn transport_path(&mut self,asset:&Asset,face:u32,origin:[f64;3],direction:V3,emissive:bool,reflection:bool,mirror:bool,
        work:&mut u64,limit:u64,c:&AtomicBool)->Result<(V3,[f64;3],Option<SurfaceBounce>)>{
        self.transport_to(asset,face,origin,direction,emissive,reflection,mirror,None,work,limit,c)
    }
    fn transport_to(&mut self,asset:&Asset,face:u32,origin:[f64;3],direction:V3,emissive:bool,reflection:bool,mirror:bool,
        distance:Option<f64>,work:&mut u64,limit:u64,c:&AtomicBool)->Result<(V3,[f64;3],Option<SurfaceBounce>)>{
        let receiver=usize::try_from(face)?;
        if receiver>=self.faces.len(){return Err("E_BINDING: actual rendered receiver is not in the posed shadow universe".into());}
        self.transport_segment(asset,Some(receiver),origin,direction,emissive,reflection,mirror,distance,work,limit,c)
    }
    fn transport_segment(&mut self,asset:&Asset,receiver:Option<usize>,origin:[f64;3],direction:V3,
        emissive:bool,reflection:bool,mirror:bool,distance:Option<f64>,work:&mut u64,limit:u64,c:&AtomicBool)
        ->Result<(V3,[f64;3],Option<SurfaceBounce>)>{
        self.transport_segment_impl(asset,receiver,origin,direction,emissive,reflection,mirror,distance,true,work,limit,c)
    }
    fn transport_segment_impl(&mut self,asset:&Asset,receiver:Option<usize>,origin:[f64;3],direction:V3,
        emissive:bool,reflection:bool,mirror:bool,distance:Option<f64>,include_volumes:bool,work:&mut u64,limit:u64,c:&AtomicBool)
        ->Result<(V3,[f64;3],Option<SurfaceBounce>)>{
        let direction=direction.map(f64::from);
        let interval=Interval::open(if receiver.is_some(){self.policy.bias}else{0.},distance.unwrap_or(f64::INFINITY));
        let before=self.meter.work;
        self.meter.max_work=before.checked_add(limit.checked_sub(*work).ok_or("E_RESOURCE_EXHAUSTED: directional shadow fragment work")?)
            .ok_or("E_LIMIT: aggregate directional shadow work")?;
        let baseline=self.meter.live_bytes;
        let result=(||->Result<(V3,[f64;3],Option<SurfaceBounce>)>{
            self.meter.charge(32,c)?;
            self.rays=self.rays.checked_add(1).filter(|n|*n<=self.policy.maximum_rays)
                .ok_or("E_RESOURCE_EXHAUSTED: actual native directional shadow ray count")?;
            let path=if let Some(volumes)=self.volumes.as_ref().filter(|_|include_volumes){
                Some(volumes.trace(Ray{origin,direction},&mut self.meter,c)?)
            }else{None};
            let mut excluded=[usize::MAX;65];let mut used=usize::from(receiver.is_some());
            if let Some(receiver)=receiver{excluded[0]=receiver;}
            let mut transmittance=[1f32;3];
            let mut polarization:Option<dielectric_slab::Beam>=None;
            let delivered=|scalar:V3,volume:V3,beam:&Option<dielectric_slab::Beam>|{
                let slab=beam.as_ref().map_or([1.;3],dielectric_slab::Beam::intensity);
                std::array::from_fn(|k|scalar[k]*volume[k]*slab[k])
            };
            let mut emission=[0f64;3];
            let mut bounce=None;
            for _ in 0..self.policy.maximum_hits{
                let hit=self.tree.closest_filtered(Ray{origin,direction},interval,&excluded[..used],
                    self.surface_eligible.as_deref(),&mut self.meter,c)?;
                let Some(hit)=hit else{
                    let volume=path.as_ref().map(|path|path.at(distance.map(|d|[d;2]),&mut self.meter,c)).transpose()?.unwrap_or([1.;3]);
                    return Ok((delivered(transmittance,volume,&polarization),emission,bounce));
                };
                self.meter.charge(160,c)?;
                self.hits=self.hits.checked_add(1).ok_or("E_LIMIT: retained actual transport hit count")?;
                let source=&self.faces[hit.index];let instance=&asset.instances[source.instance];
                let material=&asset.materials[instance.face_material(source.triangle)];
                let duplicate=if material.blend||material.ray_transmission.is_some(){
                    interior_ray_edge(&hit).is_some_and(|opposite|{
                        let mate=source.transmission_mates[opposite];
                        mate!=usize::MAX&&Some(mate)!=receiver&&excluded[..used].binary_search(&mate).is_ok()
                    })
                }else{false};
                let at=excluded[..used].binary_search(&hit.index).err().ok_or("E_INVARIANT: duplicate actual shadow exclusion")?;
                excluded.copy_within(at..used,at+1);excluded[at]=hit.index;used+=1;
                if duplicate||material.volume_absorption.is_some(){continue;}
                if material.dielectric_slab.is_some(){
                    self.meter.charge(1056,c)?;
                    let sheet=self.slabs.as_ref().and_then(|v|v.faces[hit.index]).ok_or("E_BINDING: actual light ray dielectric surface")?;
                    if polarization.is_none(){polarization=Some(dielectric_slab::Beam::new(direction)?);}
                    let beam=polarization.as_mut().ok_or("E_INTEGRITY: actual light ray polarization frame")?;
                    beam.pass(sheet.law,sheet.normal)?;
                    self.slab_crossings=self.slab_crossings.checked_add(1).ok_or("E_LIMIT: actual dielectric ray crossings")?;
                    if beam.intensity()==[0.;3]{return Ok(([0.;3],emission,bounce));}
                    continue;
                }
                let g=&instance.geometry;
                let vertices=g.triangles[source.triangle].map(|i|i as usize);
                let weights=hit.barycentric.map(|w|w as f32);
                let tex=|texture:&super::Texture|->Result<[f32;4]>{
                    let uv=g.uvs.get(&texture.texcoord).ok_or("E_BINDING: actual posed transport texture UV set")?;
                    let keyed=std::array::from_fn(|k|vertices.into_iter().zip(weights).map(|(i,w)|uv[i][k]*w).sum::<f32>());
                    Ok(sample(&asset.images[texture.image],texture,Coord{uv:keyed,dx:[0.;2],dy:[0.;2]},true))
                };
                let coverage=if material.mask.is_some()||material.blend{
                    let mut opacity=material.base[3];
                    if let Some(colors)=&g.colors{
                        opacity*=vertices.into_iter().zip(weights).map(|(i,w)|colors[i][3]*w).sum::<f32>();
                    }
                    if let Some(texture)=&material.base_texture{opacity*=tex(texture)?[3];}
                    if let Some(cutoff)=material.mask{
                        if opacity>=cutoff{1.}else{0.}
                    }else{opacity.clamp(0.,1.)}
                }else{1.};
                let native_bounce=(reflection&&material.diffuse_reflectance.is_some())||(mirror&&material.mirror_reflectance.is_some());
                let illuminated=if (emissive&&coverage>0.&&material.emissive!=[0.;3])||(native_bounce&&bounce.is_none()){
                    let volume=path.as_ref().map(|path|path.at(Some(hit.parameter_bounds),&mut self.meter,c)).transpose()?.unwrap_or([1.;3]);
                    delivered(transmittance,volume,&polarization)
                }else{delivered(transmittance,[1.;3],&polarization)};
                if emissive&&coverage>0.&&material.emissive!=[0.;3]{
                    self.meter.charge(384,c)?;
                    if material.double_sided||(hit.front_facing^source.mirrored){
                        let modulation=material.emissive_texture.as_ref().map(tex).transpose()?.unwrap_or([1.;4]);
                        if (0..3).any(|k|illuminated[k]>0.&&material.emissive[k]>0.&&modulation[k]>0.){
                            self.emitters=self.emitters.checked_add(1).ok_or("E_LIMIT: retained actual emissive hit count")?;
                        }
                        for k in 0..3{emission[k]+=f64::from(illuminated[k])*f64::from(coverage)*
                            f64::from(material.emissive[k])*f64::from(modulation[k]);}
                    }
                }
                if (reflection||mirror)&&bounce.is_none(){
                    let native_mirror=if mirror{material.mirror_reflectance.map(|value|(value,true))}else{None};
                    let native_diffuse=if reflection{
                        if let Some(law)=&material.diffuse_reflectance{
                            self.meter.charge(law.sample_work(),c)?;
                            Some((law.sample(hit.barycentric)?,false))
                        }else{None}
                    }else{None};
                    if let Some((albedo,ideal))=native_mirror.or(native_diffuse).filter(|(v,_)|*v!=[0.;3]){
                        self.meter.charge(384,c)?;
                        let front=hit.front_facing^source.mirrored;
                        if material.double_sided||front{
                            let [a,z,q]=vertices.map(|i|position(instance.world,g.positions[i]).map(f64::from));
                            let e:[f64;3]=std::array::from_fn(|i|z[i]-a[i]);
                            let f:[f64;3]=std::array::from_fn(|i|q[i]-a[i]);
                            let normal=wide_surface_normal(e,f,hit.front_facing)?;
                            if hit.position.iter().any(|v|!v.is_finite()){
                                return Err("E_UNIDENTIFIED: actual diffuse reflection cannot recover a finite posed hit".into());
                            }
                            let throughput=std::array::from_fn(|k|illuminated[k]*albedo[k]);
                            if throughput!=[0.;3]{
                                self.reflections=self.reflections.checked_add(1).ok_or("E_LIMIT: retained actual reflected hit count")?;
                                bounce=Some(SurfaceBounce{face:u32::try_from(hit.index)?,point:hit.position,normal,throughput,mirror:ideal});
                            }
                        }
                    }
                }
                let pigment=material.ray_transmission.unwrap_or([0.;3]);
                // A cutout contributes either no interface or one full
                // interface. Blend coverage combines uncovered area with the
                // explicitly authored spectral-neutral or RGB layer response.
                for k in 0..3{transmittance[k]*=(1.-coverage)+coverage*pigment[k];}
                if transmittance==[0.;3]{return Ok(([0.;3],emission,bounce));}
            }
            // Inspect the path after the last admitted transparent candidate
            // before declaring it clear. An additional hit remains unknown.
            let more=self.tree.closest_filtered(Ray{origin,direction},interval,&excluded[..used],
                    self.surface_eligible.as_deref(),&mut self.meter,c)?;
            if more.is_some(){return Err("E_RESOURCE_EXHAUSTED: actual transparent occluder chain exceeds shadow grant".into());}
            let volume=path.as_ref().map(|path|path.at(distance.map(|d|[d;2]),&mut self.meter,c)).transpose()?.unwrap_or([1.;3]);
            Ok((delivered(transmittance,volume,&polarization),emission,bounce))
        })();
        self.meter.release(self.meter.live_bytes.saturating_sub(baseline));
        *work=work.checked_add(self.meter.work-before).filter(|v|*v<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual native shadow comparisons")?;
        result
    }
}

#[cfg(test)]
mod future_directional_shadow_source{
    use super::*;
    use crate::scene_asset::{NativeAsset,RenderBudget};
    #[test]
    fn participating_shell_renders_analytic_single_scatter_and_actual_off_camera_occlusion(){
        let c=AtomicBool::new(false);
        let budget=RenderBudget::default();
        let mut mesh=json!({"components":[{
            "id":"metered-volume","material":0,
            "vertices":[[-1.,-1.,1.],[1.,-1.,1.],[1.,1.,1.],[-1.,1.,1.],
                [-1.,-1.,3.],[1.,-1.,3.],[1.,1.,3.],[-1.,1.,3.]],
            "triangles":[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],[1,2,6],[1,6,5],
                [2,3,7],[2,7,6],[3,0,4],[3,4,7]]}],
            "materials":[{"base_color":[1.,1.,1.,0.],"nativeVolumeAbsorption":{
                "schema":"asterion.native-homogeneous-participating-medium/1","inverseMetresLinearRGB":[0.1,0.8,0.],
                "scatteringInverseMetresLinearRGB":[0.4,0.2,0.],"phaseAnisotropy":0.}},{}]});
        let mut view_json=json!({"camera":{"position":[0.25,0.125,0.],"target":[0.25,0.125,1.],"up":[0.,1.,0.],
                "projection":"perspective","verticalFovDegrees":45.,"near":0.01,"far":4.},
            "background":[0,0,0,255],"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[1.,0.,0.],"radiance":[1.,1.,1.]}],
                "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":1024,
                    "maximumIntersectionsPerRay":16,"surfaceBiasMetres":0.,"volumeAbsorption":{
                        "schema":"asterion.native-posed-homogeneous-absorption/1","maximumIndependentShellPairs":256,
                        "maximumCrossingsPerRay":16,"maximumPathLengthUncertaintyMetres":1e-8,
                        "singleScatteringSamplesPerChord":12}}}});
        let scene=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let rendered=scene.render(1,1,&NativeView::from_value(&view_json).unwrap(),&budget,&c).unwrap();
        // Independent homogeneous closed form: every camera-chord point
        // is exactly 3/4 m from the +X side. The two-metre camera chord
        // therefore has a constant light term and exponential visibility.
        let reference=|s:f64,extinction:f64|{
            let radiance=s*libm::exp(-0.75*extinction)*(1.-libm::exp(-2.*extinction))/
                (extinction*4.*std::f64::consts::PI);
            ((1.055*libm::pow(radiance,1./2.4)-0.055)*255.).round() as u8
        };
        assert_eq!(rendered.rgba(),&[reference(0.4,0.5),reference(0.2,1.),0,255]);
        assert_eq!(rendered.face_ids(),&[u32::MAX]);
        assert_eq!(rendered.rendered.light_transport.unwrap().value()["evaluatedNativeSingleScatterSites"],12);
        // Sheet only lies on point-to-light rays; nothing intersects the
        // original camera ray, so a screen-space tint cannot pass this.
        mesh["components"].as_array_mut().unwrap().push(json!({
            "id":"off-camera-blocker","material":1,"vertices":[[1.5,-1.,0.5],[1.5,1.,0.5],[1.5,1.,3.5],[1.5,-1.,3.5]],
            "triangles":[[0,1,2],[0,2,3]]}));
        let shadowed=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let rendered=shadowed.render(1,1,&NativeView::from_value(&view_json).unwrap(),&budget,&c).unwrap();
        assert_eq!(rendered.rgba(),&[0,0,0,255]);
        assert_eq!(rendered.face_ids(),&[u32::MAX]);
        view_json["lighting"]["directionalShadow"]["volumeAbsorption"].as_object_mut().unwrap()
            .remove("singleScatteringSamplesPerChord");
        assert!(scene.render(1,1,&NativeView::from_value(&view_json).unwrap(),&budget,&c).is_err());
    }
    #[test]
    fn higher_scattering_observes_distinct_posed_interactions_and_independent_box_integral(){
        let c=AtomicBool::new(false);
        let budget=RenderBudget::default();
        let geometry=json!({"components":[{
            "id":"optically-thick-test-volume","material":0,
            "vertices":[[-1.,-1.,1.],[1.,-1.,1.],[1.,1.,1.],[-1.,1.,1.],
                [-1.,-1.,3.],[1.,-1.,3.],[1.,1.,3.],[-1.,1.,3.]],
            "triangles":[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],[1,2,6],[1,6,5],
                [2,3,7],[2,7,6],[3,0,4],[3,4,7]]}],
            "materials":[{"base_color":[1.,1.,1.,0.],"nativeVolumeAbsorption":{
                "schema":"asterion.native-homogeneous-participating-medium/1","inverseMetresLinearRGB":[0.1,0.2,0.],
                "scatteringInverseMetresLinearRGB":[0.55,0.,0.],"phaseAnisotropy":0.}}]});
        let mut setup=json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[1.,0.,0.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":50000,
                "maximumIntersectionsPerRay":16,"surfaceBiasMetres":0.,"volumeAbsorption":{
                    "schema":"asterion.native-posed-homogeneous-absorption/1","maximumIndependentShellPairs":256,
                    "maximumCrossingsPerRay":16,"maximumPathLengthUncertaintyMetres":1e-8,"singleScatteringSamplesPerChord":16}}}});
        let scene=NativeAsset::from_mesh(&geometry,Value::Null,&budget,&c).unwrap();
        let camera=|view:&NativeView,shadow:&mut Shadow,work:&mut u64|
            shadow.camera_participating(&scene.asset,&view.lighting,[0.25,0.125,0.],[0.,0.,1.],4.,work,1<<35,&c);
        let open=|view:&NativeView,work:&mut u64|
            Shadow::new(&scene.asset,view,view.directional_shadow.unwrap(),1<<27,work,1<<35,&c).unwrap();
        let single=NativeView::from_value(&setup).unwrap();
        let mut work=0;
        let mut one=open(&single,&mut work);
        let (first_pass,first)=camera(&single,&mut one,&mut work).unwrap();
        assert_eq!(one.observation().value()["maximumActualScatteringOrder"],1);
        setup["lighting"]["directionalShadow"]["volumeAbsorption"]["multipleScattering"]=json!({
            "schema":"asterion.native-bounded-volume-scattering-orders/1",
            "maximumScatteringOrders":2,"directionsPerInteraction":8,"samplesPerInterVolumeChord":12});
        let double=NativeView::from_value(&setup).unwrap();
        let mut work=0;
        let mut two=open(&double,&mut work);
        let (same_pass,both)=camera(&double,&mut two,&mut work).unwrap();
        assert_eq!(first_pass,same_pass);
        assert!(both[0]>first[0]&&both[1]==0.&&both[2]==0.);
        let measured=two.observation().value();
        assert_eq!(measured["maximumActualScatteringOrder"],2);
        assert_eq!(measured["evaluatedNativeInterVolumeRays"],128);
        assert_eq!(measured["evaluatedNativeHigherScatterSites"],1536);
        let extinction=0.65f64;let scatter=0.55;
        let direct=libm::exp(-0.75*extinction)/(4.*std::f64::consts::PI);
        // Independent box slab intersection, analytic integration of the
        // secondary chord integrand, and a denser quadrature for camera z.
        // No native BVH, path or source-radiance computation forms this.
        let mut reference=0.;
        let partitions=512;
        for i in 0..partitions{
            let z=1.+2.*(i as f64+0.5)/partitions as f64;
            let position=[0.25,0.125,z];
            let mut angular=0.;
            for lane in 0..8{
                let cosine=-1.+(lane as f64+0.5)/4.;
                let radius=(1.-cosine*cosine).sqrt();
                let azimuth=lane as f64*2.399_963_229_728_653;
                let ray=[-radius*azimuth.sin(),radius*azimuth.cos(),cosine];
                let lo=[-1.,-1.,1.];let hi=[1.,1.,3.];
                let extent=(0..3).filter(|k|ray[*k]!=0.).map(|k|
                    ((if ray[k]>0.{hi[k]}else{lo[k]})-position[k])/ray[k]).fold(f64::INFINITY,f64::min);
                let rate=extinction*(1.-ray[0]);
                angular+=direct*scatter*-libm::expm1(-rate*extent)/(rate*8.);
            }
            reference+=angular*scatter*libm::exp(-extinction*(z-1.))*2./partitions as f64;
        }
        let observed=both[0]-first[0];
        assert!((observed-reference).abs()<2e-4);
        assert!((measured["maximumHigherOrderSceneLinearRadiance"].as_f64().unwrap()-observed).abs()<1e-12);
        // A signed ray grant cannot quietly fall back to a lone order.
        setup["lighting"]["directionalShadow"]["maximumRays"]=json!(64);
        let insufficient=NativeView::from_value(&setup).unwrap();
        let mut work=0;
        let mut limited=open(&insufficient,&mut work);
        assert!(camera(&insufficient,&mut limited,&mut work).is_err());
        assert!(work>0);
    }
    #[test]
    fn actual_native_closed_medium_absorbs_by_inside_metric_length_not_surface_count(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut work=0;
        let mesh=json!({"components":[{"id":"receiver","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],"material":0},
            {"id":"clear-absorber","material":1,"vertices":[[-1.,-1.,1.],[1.,-1.,1.],[1.,1.,1.],[-1.,1.,1.],
                [-1.,-1.,3.],[1.,-1.,3.],[1.,1.,3.],[-1.,1.,3.]],
                "triangles":[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],[1,2,6],[1,6,5],
                    [2,3,7],[2,7,6],[3,0,4],[3,4,7]]}],
            "materials":[{},{"base_color":[1.,1.,1.,0.],"nativeVolumeAbsorption":{
                "schema":"asterion.native-homogeneous-absorption-coefficient/1","inverseMetresLinearRGB":[0.5,1.,0.]}}]});
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":8,
                "maximumIntersectionsPerRay":8,"surfaceBiasMetres":0.,
                "volumeAbsorption":{"schema":"asterion.native-posed-homogeneous-absorption/1","maximumIndependentShellPairs":256,
                    "maximumCrossingsPerRay":12,"maximumPathLengthUncertaintyMetres":1e-8}}}})).unwrap();
        let scene=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let mut shadow=Shadow::new(&scene.asset,&view,view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
        let light=shadow.visibility(&scene.asset,0,[0.25,0.125,0.],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
        assert!((light[0]-libm::exp(-1.) as f32).abs()<1e-6);
        assert!((light[1]-libm::exp(-2.) as f32).abs()<1e-6);
        assert_eq!(light[2],1.);
        let seam=shadow.visibility(&scene.asset,0,[0.,0.,0.],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
        assert!(seam.into_iter().zip(light).all(|(a,z)|(a-z).abs()<1e-6));
        // This vertex-to-vertex ray crosses two five-face fans (ten
        // exact triangle incidences). The original twelve-face shell
        // bounds their enumeration before distinct crossings are merged.
        let mut constrained_view=view.value();
        constrained_view["lighting"]["directionalShadow"]["volumeAbsorption"]["maximumCrossingsPerRay"]=json!(8);
        let constrained_view=NativeView::from_value(&constrained_view).unwrap();
        let mut constrained_work=0;
        let mut constrained=Shadow::new(&scene.asset,&constrained_view,constrained_view.directional_shadow.unwrap(),
            1<<25,&mut constrained_work,1<<29,&c).unwrap();
        assert!(constrained.camera_transmission([-2.,-2.,0.],[1.,1.,1.],4.,&mut constrained_work,1<<29,&c)
            .unwrap_err().to_string().contains("exact ordered ray crossing grant"));
        let vertex=shadow.camera_transmission([-2.,-2.,0.],[1.,1.,1.],4.,&mut work,1<<29,&c).unwrap();
        assert!((vertex[0]-libm::exp(-libm::sqrt(3.))as f32).abs()<1e-6);
        assert!((vertex[1]-libm::exp(-2.*libm::sqrt(3.))as f32).abs()<1e-6);
        let tangent=shadow.camera_transmission([-2.,0.,2.],[1.,1.,-1.],4.,&mut work,1<<29,&c).unwrap();
        assert_eq!(tangent,[1.;3]);
        assert!(shadow.camera_transmission([-2.,-1.,0.],[1.,0.,1.],4.,&mut work,1<<29,&c).is_err());
        let cam=shadow.camera_transmission([0.25,0.125,0.],[0.,0.,2.],1.,&mut work,1<<29,&c).unwrap();
        assert!((cam[0]-libm::exp(-0.5) as f32).abs()<1e-6);
        let inside=shadow.camera_transmission([0.25,0.125,2.],[0.,0.,1.],4.,&mut work,1<<29,&c).unwrap();
        assert!(inside.into_iter().zip(cam).all(|(a,z)|(a-z).abs()<1e-6));
        let mut dynamic=mesh.clone();
        let start=json!({"numerator":0,"denominator":1});
        let end=json!({"numerator":1,"denominator":1});
        dynamic["timeline"]=json!({"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
            "times":[start,end],"duration":end,"channels":[],"materialChannels":{
            "schema":"asterion.native-material-timeline/1","times":[start,end],"channels":[{
                "component":"clear-absorber","material":1,"property":"volume-density-scale",
                "interpolation":"linear","values":[[0.5],[2.0]]}]}});
        let timed=NativeAsset::from_mesh(&dynamic,Value::Null,&budget,&c).unwrap();
        let mut camera=view.value();
        camera["camera"]=json!({"position":[0.25,0.125,0.],"target":[0.25,0.125,1.],"up":[0.,1.,0.],
            "projection":"perspective","verticalFovDegrees":45.,"near":0.01,"far":4.});
        camera["background"]=json!([255,255,255,255]);
        camera["lighting"]["directionalShadow"]["attenuateCameraBackground"]=json!(true);
        camera["animation"]=json!(0);camera["loopAnimation"]=json!(false);
        let srgb=|depth:f64|((1.055*libm::pow(libm::exp(-depth),1./2.4)-0.055)*255.).round()as u8;
        for (seconds,ratio,density) in [(0.,start,0.5),(0.5,json!({"numerator":1,"denominator":2}),1.25),(1.,end,2.)]{
            camera["time"]=json!(seconds);camera["cameraSourceTime"]=ratio;
            let rendered=timed.render(1,1,&NativeView::from_value(&camera).unwrap(),&budget,&c).unwrap();
            assert_eq!(rendered.rgba(),&[srgb(density),srgb(2.*density),255,255]);
        }
        dynamic["timeline"]["materialChannels"]["channels"][0]["values"][1][0]=json!(-1.0);
        assert!(NativeAsset::from_mesh(&dynamic,Value::Null,&budget,&c).is_err());
        let mut affine=mesh.clone();
        affine["materials"][1]["nativeVolumeAbsorption"]=json!({
            "schema":"asterion.native-world-affine-absorption-coefficient/1","inverseMetresLinearRGB":[-1.,1.5,0.],
            "originWorldMetres":[0.,0.,0.],"gradientInverseSquareMetresLinearRGB":[[0.,0.,1.],[0.,0.,-0.5],[0.,0.,0.]]});
        let scene_affine=NativeAsset::from_mesh(&affine,Value::Null,&budget,&c).unwrap();
        assert!(Shadow::new(&scene_affine.asset,&view,view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).is_err());
        let affine_view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":8,
                "maximumIntersectionsPerRay":1,"surfaceBiasMetres":0.,
                "volumeAbsorption":{"schema":"asterion.native-posed-affine-absorption/1","maximumIndependentShellPairs":256,
                    "maximumCrossingsPerRay":8,"maximumPathLengthUncertaintyMetres":1e-8,"maximumOpticalDepthUncertainty":1e-8}}}})).unwrap();
        let mut affine_ray=Shadow::new(&scene_affine.asset,&affine_view,affine_view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
        let light=affine_ray.visibility(&scene_affine.asset,0,[0.25,0.125,0.],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
        // On the actual [1,3] path, integrals of z-1 and 1.5-z/2 are two and one.
        assert!((light[0]-libm::exp(-2.)as f32).abs()<1e-6);
        assert!((light[1]-libm::exp(-1.)as f32).abs()<1e-6);
        let behind=affine_ray.camera_transmission([0.25,0.125,0.],[0.,0.,2.],1.,&mut work,1<<29,&c).unwrap();
        assert!((behind[0]-libm::exp(-0.5)as f32).abs()<1e-6);
        assert!((behind[1]-libm::exp(-0.75)as f32).abs()<1e-6);
        let not_reached=affine_ray.camera_transmission([0.25,0.125,0.],[0.,0.,1.],0.5,&mut work,1<<29,&c).unwrap();
        assert_eq!(not_reached,[1.;3]);
        let mut abyss=affine_view.value();
        abyss["camera"]=json!({"position":[0.25,0.125,0.],"target":[0.25,0.125,1.],"up":[0.,1.,0.],
            "projection":"perspective","verticalFovDegrees":45.,"near":0.01,"far":4.});
        abyss["background"]=json!([255,255,255,255]);
        abyss["lighting"]["directionalShadow"]["attenuateCameraBackground"]=json!(true);
        let view_actual=NativeView::from_value(&abyss).unwrap();
        let image=scene_affine.render(1,1,&view_actual,&budget,&c).unwrap();
        let independent_srgb=|depth:f64|((1.055*libm::pow(libm::exp(-depth),1./2.4)-0.055)*255.).round()as u8;
        assert_eq!(image.rgba(),&[independent_srgb(2.),independent_srgb(1.),255,255]);
        abyss["background"]=json!([255,255,255,0]);
        let transparent=scene_affine.render(1,1,&NativeView::from_value(&abyss).unwrap(),&budget,&c).unwrap();
        assert_eq!(transparent.rgba(),&[255,255,255,0]);
        affine["materials"][1]["nativeVolumeAbsorption"]["inverseMetresLinearRGB"][0]=json!(-1.25);
        let invalid=NativeAsset::from_mesh(&affine,Value::Null,&budget,&c).unwrap();
        assert!(Shadow::new(&invalid.asset,&affine_view,affine_view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).is_err());
        let mut open=mesh;open["components"][1]["triangles"].as_array_mut().unwrap().pop();
        let invalid=NativeAsset::from_mesh(&open,Value::Null,&budget,&c).unwrap();
        assert!(Shadow::new(&invalid.asset,&view,view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).is_err());
    }

    #[test]
    fn actual_angular_dielectric_slab_filters_lights_camera_surfaces_and_background_per_band(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let receiver=json!({"id":"receiver","vertices":[[-2,-2,0],[2,-2,0],[0,2,0]],"triangles":[[0,1,2]],"material":0});
        let sheet_at=|id:&str,z:f64|json!({"id":id,"material":1,"vertices":[[-2,-2,z],[2,-2,z],[2,2,z],[-2,2,z]],
            "triangles":[[0,1,2],[0,2,3]]});
        let sheet=json!({"base_color":[1,1,1,0],"alphaMode":"BLEND","nativeDielectricSlabTransmission":{
            "schema":"asterion.native-parallel-dielectric-slab-transmission/1","relativeRefractiveIndexLinearRGB":[1.,1.5,2.],
            "inverseMetresLinearRGB":[0.,0.7,1.3],"normalThicknessMetres":0.4}});
        let scene=json!({"components":[receiver,sheet_at("slab",1.)],"materials":[{},sheet]});
        let assembled=NativeAsset::from_mesh(&scene,Value::Null,&budget,&c).unwrap();
        let policy=json!({"schema":"asterion.native-directional-hard-shadow/1","maximumRays":1000,
            "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.,"allowDielectricSlabTransmission":true});
        let settings=json!({"lighting":{"ambient":[0,0,0],"directional":[],"exposure":1,"toneMap":"linear",
            "directionalShadow":policy}});
        let view=NativeView::from_value(&settings).unwrap();
        let mut work=0;
        let mut native=Shadow::new(&assembled.asset,&view,view.directional_shadow.unwrap(),64<<20,&mut work,1<<29,&c).unwrap();
        let normal=native.visibility(&assembled.asset,0,[0.,0.,0.],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
        let oblique=native.visibility(&assembled.asset,0,[0.12,0.19,0.],[0.6,0.,0.8],&mut work,1<<29,&c).unwrap();
        // Compare an explicit independent sum of polarized traversals,
        // not native sheet coefficients or a scalar alpha approximation.
        let expected=|cosine:f64|std::array::from_fn::<_,3,_>(|k|{
            let eta=[1.,1.5,2.][k];let sigma=[0.,0.7,1.3][k];
            let angle=libm::asin(libm::sqrt(1.-cosine*cosine)/eta);
            let transmitted_cosine=libm::cos(angle);
            let one=libm::exp(-sigma*0.4/transmitted_cosine);
            let rs=((cosine-eta*transmitted_cosine)/(cosine+eta*transmitted_cosine)).powi(2);
            let rp=((eta*cosine-transmitted_cosine)/(eta*cosine+transmitted_cosine)).powi(2);
            0.5*[rs,rp].into_iter().map(|r|(0..128).map(|bounce|
                (1.-r).powi(2)*one.powi(1+2*bounce)*r.powi(2*bounce)).sum::<f64>()).sum::<f64>()
        });
        let close=|measured:V3,c:f64|assert!(measured.into_iter().zip(expected(c)).all(|(a,z)|(f64::from(a)-z).abs()<2e-6));
        close(normal,1.);close(oblique,0.8);
        assert!(normal[1]-oblique[1]>0.01&&normal[1]>normal[2]&&normal[0]==1.);
        close(native.camera_transmission([0.12,0.19,0.],[0.6,0.,0.8],2.,&mut work,1<<29,&c).unwrap(),0.8);
        assert_eq!(native.camera_transmission([0.12,0.19,0.],[0.6,0.,0.8],1.,&mut work,1<<29,&c).unwrap(),[1.;3]);
        assert_eq!(native.observation().value()["actualParallelDielectricSlabCrossings"],3);
        let mut view=NativeView::from_value(&settings).unwrap().value();
        view["lighting"]["directionalShadow"]["allowDielectricSlabTransmission"]=json!(false);
        let no_law=NativeView::from_value(&view).unwrap();
        assert!(assembled.render(4,4,&no_law,&budget,&c).is_err());
        let mut pane=scene.clone();pane["components"]=json!([sheet_at("slab",1.)]);
        let pane_only=NativeAsset::from_mesh(&pane,Value::Null,&budget,&c).unwrap();
        view["lighting"]["directionalShadow"]["allowDielectricSlabTransmission"]=json!(true);
        view["camera"]=json!({"position":[0.12,0.19,0],"target":[0.12,0.19,1],"up":[0,1,0],
            "projection":"perspective","verticalFovDegrees":45,"near":0.01,"far":4.});
        view["background"]=json!([255,255,255,255]);
        let actual=pane_only.render(1,1,&NativeView::from_value(&view).unwrap(),&budget,&c).unwrap();
        let rgb=expected(1.).map(|v|((1.055*libm::pow(v,1./2.4)-0.055)*255.).round() as u8);
        assert_eq!(actual.rgba(),&[rgb[0],rgb[1],rgb[2],255]);
        let reported=actual.material_at(0,0,0).unwrap();
        assert_eq!(reported["activeLaw"],"native-parallel-dielectric-slab-transmission");
        assert_eq!(reported["opacityMode"],"native-optical");
        assert!(reported["dielectricIor"].is_null()&&reported["roughness"].is_null());
        let shown=vector3(&reported["nativeDielectricSlabTransmission"]["normalIncidenceTransmissionLinearRGB"]).unwrap();
        close(shown,1.);
        pane["components"].as_array_mut().unwrap().push(sheet_at("separate slab",1.5));
        let multilayer=NativeAsset::from_mesh(&pane,Value::Null,&budget,&c).unwrap();
        view["lighting"]["directionalShadow"]["maximumIntersectionsPerRay"]=json!(1);
        let shallow=NativeView::from_value(&view).unwrap();
        assert!(multilayer.render(1,1,&shallow,&budget,&c).is_err());
        pane["materials"][1]["nativeRayTransmission"]=json!({"schema":"asterion.native-rgb-surface-light-transmission/1",
            "linearRGB":[1,1,1]});
        assert!(NativeAsset::from_mesh(&pane,Value::Null,&budget,&c).is_err());
    }

    #[test]
    fn actual_layered_camera_and_light_paths_compose_parallel_crossed_and_rotated_polarization(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let receiver=json!({"id":"receiver","vertices":[[-2,-2,0],[2,-2,0],[0,2,0]],"triangles":[[0,1,2]],"material":0});
        let tilt=2.6f64;
        let pane=|ordinal:usize,azimuth:f64|{
            let centre=(ordinal+1)as f64*2.;
            let surface=[[-0.33,-0.41],[0.44,-0.38],[0.07,0.65]].map(|[u,v]|[
                u*libm::cos(azimuth)-v*libm::sin(azimuth),u*libm::sin(azimuth)+v*libm::cos(azimuth),centre-tilt*u]);
            json!({"id":format!("sheet-{ordinal}"),"vertices":surface,"triangles":[[0,1,2]],"material":1})
        };
        let index=2.1f64;
        let sheet=json!({"base_color":[1,1,1,0],"alphaMode":"BLEND","nativeDielectricSlabTransmission":{
            "schema":"asterion.native-parallel-dielectric-slab-transmission/1","relativeRefractiveIndexLinearRGB":[index,index,index],
            "inverseMetresLinearRGB":[0,0,0],"normalThicknessMetres":0.012}});
        let settings=json!({"lighting":{"ambient":[0,0,0],"directional":[],"exposure":1,"toneMap":"linear",
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":1000,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.,"allowDielectricSlabTransmission":true}}});
        let view=NativeView::from_value(&settings).unwrap();
        let measure=|orientations:&[f64]|{
            let parts=std::iter::once(receiver.clone()).chain(orientations.iter().enumerate().map(|(i,a)|pane(i,*a))).collect::<Vec<_>>();
            let assembled=NativeAsset::from_mesh(&json!({"components":parts,"materials":[{},sheet]}),Value::Null,&budget,&c).unwrap();
            let mut work=0;
            let mut native=Shadow::new(&assembled.asset,&view,view.directional_shadow.unwrap(),64<<20,&mut work,1<<29,&c).unwrap();
            let camera=native.camera_transmission([0.;3],[0.,0.,1.],8.,&mut work,1<<29,&c).unwrap();
            let light=native.visibility(&assembled.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
            let reverse=native.camera_transmission([0.,0.,8.],[0.,0.,-1.],8.,&mut work,1<<29,&c).unwrap();
            assert!(camera.into_iter().zip(light).zip(reverse).all(|((a,b),c)|(a-b).abs()<2e-6&&(a-c).abs()<2e-6));
            assert_eq!(native.observation().value()["actualParallelDielectricSlabCrossings"],3*orientations.len());
            f64::from(camera[0])
        };
        // Independent explicit incoherent Jones path amplitudes. Preserve
        // cross terms only inside the same round trip, never between paths.
        let cosine=1./1f64.hypot(tilt);
        let ct=libm::cos(libm::asin(libm::sqrt(1.-cosine*cosine)/index));
        let rs=((cosine-index*ct)/(cosine+index*ct)).powi(2);
        let rp=((index*cosine-ct)/(index*cosine+ct)).powi(2);
        let (ts,tp,cross)=(0..128).fold((0.,0.,0.),|(s,p,c),round|{
            let a=(1.-rs)*rs.powi(round);
            let z=(1.-rp)*rp.powi(round);
            (s+a*a,p+z*z,c+a*z)
        });
        let (a,b)=((ts+tp)*0.5,(ts-tp)*0.5);
        let parallel=measure(&[0.,0.]);let crossed=measure(&[0.,std::f64::consts::FRAC_PI_2]);
        assert!((parallel-(ts*ts+tp*tp)*0.5).abs()<3e-6);
        assert!((crossed-ts*tp).abs()<3e-6);
        assert!(parallel-crossed>0.02);
        let middle=measure(&[0.,std::f64::consts::FRAC_PI_4,0.]);
        assert!((middle-(a*a*a+b*b*cross)).abs()<3e-6);
        assert!(middle-a*a*a>0.01);
    }

    #[test]
    fn actual_indexed_transmission_seam_counts_once_but_distinct_layers_each_count(){
        let c=AtomicBool::new(false);let mut work=0;
        let receiver=json!({"id":"receiver","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],
            "triangles":[[0,1,2]],"material":0});
        let layer=|id:&str,z|json!({"id":id,"vertices":[[-1.,-1.,z],[1.,-1.,z],[1.,1.,z],[-1.,1.,z]],
            "triangles":[[0,1,2],[0,2,3]],"material":1});
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":3,
                "maximumIntersectionsPerRay":6,"surfaceBiasMetres":0.,"allowRGBSurfaceTransmission":true}}})).unwrap();
        let asset=NativeAsset::from_mesh(&json!({"components":[receiver,layer("first",1.),layer("independent",1.000001)],
            "materials":[{},{"nativeRayTransmission":{"schema":"asterion.native-rgb-surface-light-transmission/1",
                "linearRGB":[0.5,0.25,1.]}}]}),Value::Null,&RenderBudget::default(),&c).unwrap();
        let mut shadow=Shadow::new(&asset.asset,&view,view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
        let at_seam=shadow.visibility(&asset.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
        let beside=shadow.visibility(&asset.asset,0,[0.125,0.,0.],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
        assert_eq!(at_seam,[0.25,0.0625,1.]);
        assert_eq!(beside,at_seam);
        assert_eq!(shadow.observation().hits,6);
    }

    #[test]
    fn overlapping_or_nonmanifold_original_surfaces_do_not_receive_a_planar_seam_mate(){
        let c=AtomicBool::new(false);let mut work=0;
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":3,
                "maximumIntersectionsPerRay":6,"surfaceBiasMetres":0.,"allowRGBSurfaceTransmission":true}}})).unwrap();
        for (vertices,triangles) in [
            (json!([[0.,0.,1.],[1.,0.,1.],[0.,1.,1.],[0.25,0.25,1.]]),json!([[0,1,2],[1,0,3]])),
            (json!([[0.,0.,1.],[1.,0.,1.],[0.,1.,1.],[0.,-1.,1.],[0.,1.,2.]]),json!([[0,1,2],[1,0,3],[1,0,4]])),
        ]{
            let mesh=json!({"components":[{"id":"transmitting-original","vertices":vertices,"triangles":triangles,"material":0}],
                "materials":[{"nativeRayTransmission":{"schema":"asterion.native-rgb-surface-light-transmission/1",
                    "linearRGB":[0.5,0.25,1.]}}]});
            let asset=NativeAsset::from_mesh(&mesh,Value::Null,&RenderBudget::default(),&c).unwrap();
            let shadow=Shadow::new(&asset.asset,&view,view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
            assert!(shadow.faces.iter().all(|f|f.transmission_mates==[usize::MAX;3]));
        }
    }

    #[test]
    fn extended_light_visibility_and_scalar_transmission_follow_actual_layered_pose(){
        let c=AtomicBool::new(false);let mut work=0;
        let budget=RenderBudget::default();
        let receiver=json!({"id":"receiver","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],"material":0});
        let cover=|id:&str,z:f64,half:bool|json!({"id":id,"triangles":[[0,1,2]],"material":1,
            "vertices":if half{[[0.,-2.,z],[2.,-2.,z],[0.,2.,z]]}else{[[-2.,-2.,z],[2.,-2.,z],[0.,2.,z]]}});
        let view=|degrees,samples,alpha|NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":32,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"angularRadiusDegrees":degrees,"angularSamples":samples,
                "allowScalarAlphaTransmission":alpha}}})).unwrap();
        let mesh=json!({"components":[receiver,cover("edge",1.,true)],"materials":[{"id":"body"},{"id":"opaque"}]});
        let asset=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let lamp=view(8.,8,false);
        let mut shadow=Shadow::new(&asset.asset,&lamp,lamp.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
        let mixed=shadow.visibility(&asset.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<29,&c).unwrap();
        assert!(mixed.iter().all(|v|*v>0.&&*v<1.));
        let mesh=json!({"components":[receiver,cover("one",1.,false),cover("two",2.,false)],
            "materials":[{"id":"body"},{"id":"translucent","base_color":[1.,1.,1.,0.5],"gltf":{"alphaMode":"BLEND"}}]});
        let asset=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let lamp=view(0.,1,true);
        let mut shadow=Shadow::new(&asset.asset,&lamp,lamp.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
        assert_eq!(shadow.visibility(&asset.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<29,&c).unwrap(),[0.25;3]);
        let unsupported=view(0.,1,false);
        assert!(Shadow::new(&asset.asset,&unsupported,unsupported.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).is_err());
    }

    #[test]
    fn actual_foreground_shadow_is_blocked_and_a_measured_mask_hole_transmits(){
        let c=AtomicBool::new(false);
        let mut mesh=json!({"components":[
            {"id":"receiver","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],"material":0},
            {"id":"cover","vertices":[[-1.,-1.,1.],[1.,-1.,1.],[0.,1.,1.]],"triangles":[[0,1,2]],"material":1}],
            "materials":[{"id":"receiver","base_color":[1.,1.,1.,1.]},{"id":"cover","base_color":[1.,1.,1.,1.],
                "gltf":{"alphaMode":"MASK","alphaCutoff":0.5}}]});
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":1,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001}}})).unwrap();
        let retained=NativeView::from_value(&view.value()).unwrap();
        assert_eq!(retained.directional_shadow.unwrap().value(),view.directional_shadow.unwrap().value());
        let budget=RenderBudget::default();
        let mut work=0;
        let asset=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let mut shadow=Shadow::new(&asset.asset,&view,view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
        assert_eq!(shadow.visibility(&asset.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<29,&c).unwrap(),[0.;3]);
        assert!(shadow.visibility(&asset.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<29,&c).is_err());
        mesh["materials"][1]["base_color"][3]=json!(0.);
        let open=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let mut shadow=Shadow::new(&open.asset,&view,view.directional_shadow.unwrap(),1<<25,&mut work,1<<29,&c).unwrap();
        assert_eq!(shadow.visibility(&open.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<29,&c).unwrap(),[1.;3]);
    }
    #[test]
    fn native_environment_quadrature_reflects_original_world_blockers_and_spectral_radiance(){
        let c=AtomicBool::new(false);let mut work=0;
        let receiver=json!({"id":"receiver","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],"material":0});
        let blocker=json!({"id":"roof","vertices":[[-8.,-8.,0.125],[8.,-8.,0.125],[0.,8.,0.125]],"triangles":[[0,1,2]],"material":0});
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear","directional":[],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":16,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,
                "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1","worldUp":[0.,0.,1.],
                    "skyRadiance":[0.25,0.5,1.],"groundRadiance":[0.125,0.25,0.5],"samples":16}}}})).unwrap();
        let reopened=NativeView::from_value(&view.value()).unwrap();
        let policy=reopened.directional_shadow.unwrap();
        assert_eq!(view.directional_shadow.unwrap().value(),policy.value());
        let make=|components|NativeAsset::from_mesh(&json!({"components":components,"materials":[{"id":"opaque"}]}),
            Value::Null,&RenderBudget::default(),&c).unwrap();
        let clear=make(vec![receiver.clone()]);
        let zenith=[0.,0.,1.];let nadir=[0.,0.,-1.];
        let mut trace=Shadow::new(&clear.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        assert_eq!(trace.diffuse_environment(&clear.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap(),[0.25,0.5,1.]);
        assert!(trace.diffuse_environment(&clear.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).is_err());
        let mut trace=Shadow::new(&clear.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        assert_eq!(trace.diffuse_environment(&clear.asset,0,[0.;3],nadir,nadir,&mut work,1<<30,&c).unwrap(),[0.125,0.25,0.5]);
        let roof=make(vec![receiver,blocker]);
        let mut trace=Shadow::new(&roof.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        assert_eq!(trace.diffuse_environment(&roof.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap(),[0.;3]);
    }

    #[test]
    fn dark_environment_receives_actual_posed_area_emission_only_from_an_admitted_face(){
        let c=AtomicBool::new(false);let mut work=0;
        let receiver=json!({"id":"receiver","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],"material":0});
        let emitter=|front:bool|json!({"id":"emitter","vertices":[[-8.,-8.,0.125],[8.,-8.,0.125],[0.,8.,0.125]],
            "triangles":[if front{[0,2,1]}else{[0,1,2]}],"material":1});
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear","directional":[],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":16,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"includeEmissiveSurfaces":true,"allowRGBSurfaceTransmission":true,
                "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1","worldUp":[0.,0.,1.],
                    "skyRadiance":[0.,0.,0.],"groundRadiance":[0.,0.,0.],"samples":16}}}})).unwrap();
        let reopened=NativeView::from_value(&view.value()).unwrap();
        let policy=reopened.directional_shadow.unwrap();
        let make=|front|NativeAsset::from_mesh(&json!({"components":[receiver,emitter(front)],"materials":[{"id":"opaque"},
            {"id":"emitting","emissive":[0.25,0.5,0.125]}]}),Value::Null,&RenderBudget::default(),&c).unwrap();
        let zenith=[0.,0.,1.];
        let facing=make(true);
        let mut trace=Shadow::new(&facing.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        assert_eq!(trace.diffuse_environment(&facing.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap(),[0.25,0.5,0.125]);
        let reversed=make(false);
        let mut trace=Shadow::new(&reversed.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        assert_eq!(trace.diffuse_environment(&reversed.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap(),[0.;3]);
        let cover=json!({"id":"pane","vertices":[[-8.,-8.,0.0625],[8.,-8.,0.0625],[0.,8.,0.0625]],
            "triangles":[[0,1,2]],"material":2});
        let filtered=NativeAsset::from_mesh(&json!({"components":[receiver,emitter(true),cover],"materials":[{"id":"opaque"},
            {"id":"emitting","emissive":[0.25,0.5,0.125]},{"id":"filter","nativeRayTransmission":{
                "schema":"asterion.native-rgb-surface-light-transmission/1","linearRGB":[0.5,0.25,1.]}}]}),
            Value::Null,&RenderBudget::default(),&c).unwrap();
        let mut trace=Shadow::new(&filtered.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        assert_eq!(trace.diffuse_environment(&filtered.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap(),[0.125,0.125,0.125]);
    }

    #[test]
    fn actual_reflection_frame_does_not_fall_back_to_a_spurious_axis_for_tiny_faces(){
        assert_eq!(wide_surface_normal([0.,1e-30,0.],[0.,0.,1e-30],true).unwrap(),[1.,0.,0.]);
        assert_eq!(wide_surface_normal([0.,1e30,0.],[0.,0.,1e30],false).unwrap(),[-1.,0.,0.]);
        assert!(wide_surface_normal([0.,0.,1.],[0.,0.,1.],true).is_err());
    }

    #[test]
    fn visible_lambertian_boundary_uses_the_same_signed_albedo_as_secondary_rays(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let albedo=json!({"schema":"asterion.native-lambertian-reflectance/1","linearRGB":[0.5,0.25,0.125]});
        let mesh=json!({"components":[{"id":"surface","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],
            "triangles":[[0,1,2]],"material":0}],"materials":[{"nativeDiffuseReflectance":albedo,
                "metallic":1.,"baseColor":[0.,1.,0.,1.]}]});
        let asset=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let half_pi=std::f64::consts::FRAC_PI_2;
        let profile=NativeView::from_value(&json!({"camera":{"position":[0.,0.,1.],"target":[0.,0.,0.],"up":[0.,1.,0.],
            "projection":"orthographic","height":2.,"near":0.01,"far":4.},
            "lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[0.,0.,1.],"radiance":[half_pi,half_pi,half_pi]}]}})).unwrap();
        let frame=asset.render(32,32,&profile,&budget,&c).unwrap();
        let index=16*32+16;
        assert_eq!(frame.rendered.ids[index],0);
        // Independent n·L=1, L=π/2 reference, then IEC sRGB bytes at [1/4,1/8,1/16].
        assert_eq!(&frame.rendered.rgba[index*4..index*4+4],&[137,99,71,255]);
    }

    #[test]
    fn actual_opaque_reflector_bounces_a_signed_directional_emitter_with_measurable_radiance(){
        let c=AtomicBool::new(false);let mut work=0;
        let receiver=json!({"id":"receiver","vertices":[[-0.001,-0.001,0.],[0.001,-0.001,0.],[0.,0.001,0.]],
            "triangles":[[0,1,2]],"material":0});
        let reflector=|facing|json!({"id":"reflector","vertices":[[-256.,-256.,1.],[256.,-256.,1.],[0.,256.,1.]],
            "triangles":[if facing{[0,2,1]}else{[0,1,2]}],"material":1});
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,-1.],"radiance":[1.,2.,4.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":64,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"diffuseReflectionSamples":4,
                "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1","worldUp":[0.,0.,1.],
                    "skyRadiance":[0.,0.,0.],"groundRadiance":[0.,0.,0.],"samples":16}}}})).unwrap();
        let reopened=NativeView::from_value(&view.value()).unwrap();
        let policy=reopened.directional_shadow.unwrap();
        let scene=|facing|NativeAsset::from_mesh(&json!({"components":[receiver,reflector(facing)],"materials":[{},
            {"nativeDiffuseReflectance":{"schema":"asterion.native-lambertian-reflectance/1","linearRGB":[0.5,0.25,0.125]}}]}),
            Value::Null,&RenderBudget::default(),&c).unwrap();
        let zenith=[0.,0.,1.];
        let lit=scene(true);
        let mut trace=Shadow::new(&lit.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        let reflected=trace.diffuse_environment(&lit.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap();
        assert!(reflected.into_iter().all(|value|(value-0.5/std::f32::consts::PI).abs()<1e-6));
        let receipt=trace.observation().value();
        assert_eq!(receipt["tracedRays"],32);
        assert_eq!(receipt["reflectedHitEvents"],16);
        assert_eq!(receipt["emissiveHitEvents"],0);
        let wrong_side=scene(false);
        let mut trace=Shadow::new(&wrong_side.asset,&reopened,policy,1<<25,&mut work,1<<30,&c).unwrap();
        assert_eq!(trace.diffuse_environment(&wrong_side.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap(),[0.;3]);
    }

    #[test]
    fn actual_posed_enclosure_adds_the_second_diffuse_reflection_without_inventing_light(){
        let c=AtomicBool::new(false);let mut work=0;
        let plate=|id:&str,z,indices,material|json!({"id":id,
            "vertices":[[-256.,-256.,z],[256.,-256.,z],[0.,256.,z]],"triangles":[indices],"material":material});
        let receiver=json!({"id":"receiver","vertices":[[-0.001,-0.001,0.],[0.001,-0.001,0.],[0.,0.001,0.]],
            "triangles":[[0,1,2]],"material":0});
        let asset=NativeAsset::from_mesh(&json!({"components":[receiver,plate("ceiling",1.,[0,2,1],1),plate("floor",-1.,[0,1,2],1)],
            "materials":[{"id":"receiver"},{"id":"radiating-lambertian","emissive":[0.25,0.25,0.25],
                "nativeDiffuseReflectance":{"schema":"asterion.native-lambertian-reflectance/1","linearRGB":[0.5,0.5,0.5]}}]}),
            Value::Null,&RenderBudget::default(),&c).unwrap();
        let setting=|depth|json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear","directional":[],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":128,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"includeEmissiveSurfaces":true,
                "diffuseReflectionSamples":4,"maximumDiffuseBounces":depth,
                "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1","worldUp":[0.,0.,1.],
                    "skyRadiance":[0.,0.,0.],"groundRadiance":[0.,0.,0.],"samples":4}}}});
        let zenith=[0.,0.,1.];
        // Under the retained four-sample lattice, (primary 0, reflection 0)
        // retraces to the opaque receiver at the origin. The other 15 paths
        // reach the floor; all four continuations from each reach the ceiling.
        // Each emitting plate supplies 1/4 and each reflection multiplies by 1/2.
        let direct=1.0f32/4.;
        let first=15./16.*direct/2.;
        let second=60./64.*direct/4.;
        for (depth,expected,rays,emissive,reflected) in [
            (1,direct+first,20,19,4),
            (2,direct+first+second,80,79,19),
        ]{
            let view=NativeView::from_value(&setting(depth)).unwrap();
            let retained=NativeView::from_value(&view.value()).unwrap();
            let mut trace=Shadow::new(&asset.asset,&retained,retained.directional_shadow.unwrap(),1<<25,&mut work,1<<30,&c).unwrap();
            let actual=trace.diffuse_environment(&asset.asset,0,[0.;3],zenith,zenith,&mut work,1<<30,&c).unwrap();
            assert_eq!(actual,[expected;3]);
            let receipt=trace.observation().value();
            assert_eq!(receipt["maximumActualDiffuseBounceDepth"],depth);
            assert_eq!(receipt["tracedRays"],rays);
            assert_eq!(receipt["emissiveHitEvents"],emissive);
            assert_eq!(receipt["reflectedHitEvents"],reflected);
        }
        assert!(NativeView::from_value(&setting(129)).is_err());
    }

    #[test]
    fn ideal_camera_reflection_reads_real_off_camera_emissive_surface_in_orthographic_view(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let mesh=json!({"components":[
            {"id":"mirror","vertices":[[-0.5,-0.5,0.],[0.5,-0.5,0.],[0.,0.5,0.]],"triangles":[[0,1,2]],"material":0},
            {"id":"off-camera-emitter","vertices":[[-1.,-1.,1.],[1.,-1.,1.],[0.,1.,1.]],"triangles":[[0,2,1]],"material":1}],
            "materials":[{"id":"mirror","nativeMirrorReflectance":{"schema":"asterion.native-ideal-mirror-reflectance/1",
                "linearRGB":[0.5,0.5,1.]}},{"id":"emitter","emissive":[0.5,0.25,0.125]}]});
        let asset=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let setting=|allowed|json!({"camera":{"position":[0.,0.,0.5],"target":[0.,0.,0.],"up":[0.,1.,0.],
            "projection":"orthographic","height":2.,"near":0.01,"far":5.},
            "lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear","directional":[],
                "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":4096,
                    "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"allowIdealMirrorTransport":allowed}}});
        let profile=NativeView::from_value(&setting(true)).unwrap();
        let frame=asset.render(32,32,&profile,&budget,&c).unwrap();
        let index=16*32+16;
        assert_eq!(frame.rendered.ids[index],0);
        assert_eq!(&frame.rendered.rgba[index*4..index*4+4],&[137,99,99,255]);
        let forbidden=NativeView::from_value(&setting(false)).unwrap();
        assert!(asset.render(32,32,&forbidden,&budget,&c).is_err());
    }
    #[test]
    fn two_original_geometric_mirrors_relay_actual_camera_ray_around_a_corner(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();
        let mesh=json!({"components":[
            {"id":"first","vertices":[[-0.5,-0.5,0.],[0.5,-0.5,0.],[0.,0.5,0.]],"triangles":[[0,1,2]],"material":0},
            {"id":"angled","vertices":[[-2.,-2.,-1.],[0.,2.,1.],[2.,-2.,3.]],"triangles":[[0,1,2]],"material":0},
            {"id":"around-corner","vertices":[[2.,-1.,0.],[2.,0.,2.],[2.,1.,0.]],"triangles":[[0,1,2]],"material":1}],
            "materials":[{"id":"mirror","nativeMirrorReflectance":{"schema":"asterion.native-ideal-mirror-reflectance/1",
                "linearRGB":[0.5,0.5,1.]}},{"id":"emitter","emissive":[0.5,0.5,0.125]}]});
        let asset=NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let setting=|depth|json!({"camera":{"position":[0.,0.,0.5],"target":[0.,0.,0.],"up":[0.,1.,0.],
            "projection":"orthographic","height":2.,"near":0.01,"far":5.},
            "lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear","directional":[],
                "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":4096,
                    "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"allowIdealMirrorTransport":true,"maximumMirrorBounces":depth}}});
        for (depth,expected) in [(1,[0,0,0,255]),(2,[99,99,99,255])]{
            let profile=NativeView::from_value(&setting(depth)).unwrap();
            let frame=asset.render(32,32,&profile,&budget,&c).unwrap();
            let index=16*32+16;
            assert_eq!(frame.rendered.ids[index],0);
            assert_eq!(&frame.rendered.rgba[index*4..index*4+4],&expected);
        }
    }
    #[test]
    fn authored_rough_conductor_integrates_actual_environment_with_bounded_ggx_weights(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut work=0;
        let asset=NativeAsset::from_mesh(&json!({"components":[
            {"id":"brushed","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],"material":0}],
            "materials":[{"id":"conducting","roughness":0.5,"nativeRoughConductorReflectance":{
                "schema":"asterion.native-ggx-conductor-reflectance/1","linearNormalFresnelRGB":[1.,1.,1.]}}]}),
            Value::Null,&budget,&c).unwrap();
        let view=NativeView::from_value(&json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear","directional":[],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":128,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"roughReflectionSamples":64,
                "diffuseEnvironment":{"schema":"asterion.native-cosine-sampled-diffuse-environment/1","worldUp":[0.,0.,1.],
                    "skyRadiance":[0.5,1.,0.25],"groundRadiance":[0.,0.,0.],"samples":8}}}})).unwrap();
        let mut shadow=Shadow::new(&asset.asset,&view,view.directional_shadow.unwrap(),1<<24,&mut work,1<<31,&c).unwrap();
        let normal=[0.,0.,1.];
        let actual=shadow.rough_conductor(&asset.asset,0,[0.;3],normal,normal,[1.;3],0.5,None,&mut work,1<<31,&c).unwrap();
        assert!(actual[1]>0.&&actual[1]<1.);
        assert!((actual[0]-0.5*actual[1]).abs()<1e-6&&(actual[2]-0.25*actual[1]).abs()<1e-6);
        assert!(shadow.observation().value()["tracedRays"].as_u64().unwrap()>0);
    }

    #[test]
    fn signed_world_tangent_rotates_actual_anisotropic_conductor_directional_response(){
        let c=AtomicBool::new(false);let budget=RenderBudget::default();let mut work=0;
        let asset=NativeAsset::from_mesh(&json!({"components":[
            {"id":"anisotropic","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],"material":0}],
            "materials":[{"id":"brushed","roughness":0.5,"nativeRoughConductorReflectance":{
                "schema":"asterion.native-ggx-conductor-reflectance/1","linearNormalFresnelRGB":[1.,1.,1.],
                "anisotropy":{"schema":"asterion.native-world-tangent-ggx-axes/1","worldTangentReference":[1.,0.,0.],"alpha":[0.1,0.5]}}}]}),
            Value::Null,&budget,&c).unwrap();
        let setting=|direction|json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":direction,"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":128,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001,"roughReflectionSamples":8}}});
        let normal=[0.,0.,1.];let mut actual=Vec::new();
        let axes=asset.asset.materials[0].rough_axes.unwrap();
        for direction in [[0.6,0.,0.8],[0.,0.6,0.8]]{
            let profile=NativeView::from_value(&setting(direction)).unwrap();
            let mut shadow=Shadow::new(&asset.asset,&profile,profile.directional_shadow.unwrap(),1<<24,&mut work,1<<30,&c).unwrap();
            actual.push(shadow.rough_conductor(&asset.asset,0,[0.;3],normal,normal,[1.;3],0.5,Some(axes),&mut work,1<<30,&c).unwrap()[0]);
        }
        assert!(actual[0]>0.&&actual[1]>actual[0]*4.);
    }
    #[test]
    fn actual_two_colored_interfaces_combine_full_rgb_and_explicit_coverage(){
        let c=AtomicBool::new(false);let mut work=0;
        let plane=|id:&str,z,material|json!({"id":id,"vertices":[[-2.,-2.,z],[2.,-2.,z],[0.,2.,z]],
            "triangles":[[0,1,2]],"material":material});
        let mesh=json!({"components":[plane("receiver",0.,0),plane("film-a",1.,1),plane("film-b",2.,1)],
            "materials":[{"id":"body"},{"id":"film","base_color":[1.,1.,1.,0.5],"alphaMode":"BLEND",
                "nativeRayTransmission":{"schema":"asterion.native-rgb-surface-light-transmission/1","linearRGB":[0.25,1.,0.]}}]});
        let a=NativeAsset::from_mesh(&mesh,Value::Null,&RenderBudget::default(),&c).unwrap();
        let mut settings=json!({"lighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
            "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}],
            "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":16,
                "maximumIntersectionsPerRay":4,"surfaceBiasMetres":0.00001}}});
        let refused=NativeView::from_value(&settings).unwrap();
        assert!(Shadow::new(&a.asset,&refused,refused.directional_shadow.unwrap(),1<<24,&mut work,1<<28,&c).is_err());
        settings["lighting"]["directionalShadow"]["allowRGBSurfaceTransmission"]=json!(true);
        let view=NativeView::from_value(&settings).unwrap();
        let mut shadow=Shadow::new(&a.asset,&view,view.directional_shadow.unwrap(),1<<24,&mut work,1<<28,&c).unwrap();
        assert_eq!(shadow.visibility(&a.asset,0,[0.;3],[0.,0.,1.],&mut work,1<<28,&c).unwrap(),[0.390625,1.,0.25]);
    }

}
