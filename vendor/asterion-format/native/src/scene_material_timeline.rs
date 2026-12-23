//! Typed authored E04 material factors. Native rendering applies sampled
//! state to its disposable materials, never replacing an original catalog row.
use super::*;
use crate::owned_inference::Budget;
#[path="scene_material_harmonic.rs"]mod harmonic;

/// Sample the actual native law on separately admitted exact portable
/// timestamps. The chord error uses a directed curvature envelope over
/// every point between keys, not observations at selected interior times.
pub(crate) fn portable_harmonic_keys(raw:&Value,duration:&Value,times:&[f32],b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<Value>,f64)>{
    use crate::owned_mechanics::interval::Range;
    let property=Property::parse(&raw["property"])?;
    let result=b.with_live_scope(|b|->Result<_>{
        b.reserve(u64::try_from(harmonic::Law::retained_size(harmonic::Law::len(raw)?)?)?)?;
        b.reserve(u64::try_from(times.len())?.checked_mul(384).ok_or("E_LIMIT: exact-clock harmonic factor projections")?)?;
        let law=harmonic::Law::read(raw,property,|work|b.charge(work,c))?;
        let closed=law.closes(duration)?;
        let curvature=law.second_derivative_bound(b,c)?;
        let mut keys=Vec::new();keys.try_reserve_exact(times.len())?;
        let mut numeric_error=0f64;let mut max_chord=0f64;
        for (i,key) in times.iter().copied().enumerate(){
            let time=f64::from(key);
            let terminal=closed&&i+1==times.len();
            b.charge(u64::try_from(harmonic::Law::len(raw)?)?.checked_mul(128).ok_or("E_LIMIT: native harmonic sample work")?,c)?;
            let produced=law.evaluate(time,terminal,&|_|{
                if c.load(std::sync::atomic::Ordering::Relaxed){Err("E_CANCELLED: native harmonic portability sampling".into())}
                else{Ok(())}
            })?;
            let (exact,_)=law.independently_observe(time,terminal,b,c)?;
            let mut row=Vec::new();
            for k in 0..property.width(){
                let defect=exact[k].sub(Range::exact(produced[k]));
                if !defect.defined{return Err("E_EVIDENCE: actual harmonic source key cannot be independently enclosed".into());}
                numeric_error=numeric_error.max(defect.low.abs()).max(defect.high.abs());
                row.push(produced[k]);
            }
            if i!=0{
                let step=Range::exact(time).sub(Range::exact(f64::from(times[i-1])));
                let error=step.square().mul(Range::exact(curvature)).div(Range::exact(8.));
                if !error.defined||step.low<=0.{return Err("E_CLOCK: nonpositive actual portable harmonic clock cell".into());}
                max_chord=max_chord.max(error.high);
            }
            keys.push(json!(row));
        }
        let bound=Range::exact(numeric_error).add(Range::exact(max_chord));
        if !bound.defined{return Err("E_EVIDENCE: finite actual portable harmonic chord bound".into());}
        Ok((keys,bound.high))
    })?;
    b.reserve(u64::try_from(times.len())?.checked_mul(384).ok_or("E_LIMIT: retained harmonic factor projections")?)?;
    Ok(result)
}
#[derive(Clone,Copy,PartialEq,Eq,PartialOrd,Ord)]
enum Property{Color,Emissive,Opacity,Visibility,Metallic,Roughness,Ior,SpecularStrength,SpecularColor,CoatWeight,CoatRoughness,BaseUvOffset,NormalMapScale,OcclusionMapStrength,VolumeDensity}
impl Property{
    const ALL:[Self;15]=[Self::Color,Self::Emissive,Self::Opacity,Self::Visibility,Self::Metallic,Self::Roughness,Self::Ior,Self::SpecularStrength,Self::SpecularColor,Self::CoatWeight,Self::CoatRoughness,Self::BaseUvOffset,
        Self::NormalMapScale,Self::OcclusionMapStrength,Self::VolumeDensity];
    fn parse(value:&Value)->Result<Self>{match value.as_str(){
        Some("base-color-linear-rgb")=>Ok(Self::Color),Some("emissive-linear-rgb")=>Ok(Self::Emissive),
        Some("blend-opacity")=>Ok(Self::Opacity),Some("surface-visibility")=>Ok(Self::Visibility),Some("metallic-factor")=>Ok(Self::Metallic),
        Some("roughness-factor")=>Ok(Self::Roughness),Some("dielectric-ior")=>Ok(Self::Ior),Some("base-color-uv-offset")=>Ok(Self::BaseUvOffset),
        Some("specular-strength")=>Ok(Self::SpecularStrength),Some("specular-linear-rgb")=>Ok(Self::SpecularColor),
        Some("clearcoat-strength")=>Ok(Self::CoatWeight),Some("clearcoat-roughness")=>Ok(Self::CoatRoughness),
        Some("normal-map-scale")=>Ok(Self::NormalMapScale),Some("occlusion-map-strength")=>Ok(Self::OcclusionMapStrength),
        Some("volume-density-scale")=>Ok(Self::VolumeDensity),
        _=>Err("E_UNSUPPORTED: typed native material property".into()),
    }}
    fn width(self)->usize{match self{
        Self::Color|Self::Emissive|Self::SpecularColor=>3,Self::BaseUvOffset=>2,_=>1,
    }}
    fn admitted(self,material:&Material)->bool{
        if material.dielectric_slab.is_some(){return false;}
        match self{
        Self::Opacity=>material.blend&&material.mask.is_none()&&material.volume_absorption.is_none(),
        Self::Visibility=>!material.blend&&material.mask.is_some_and(|cut|cut.is_finite()&&cut>=0.),
        Self::Emissive|Self::Metallic|Self::Roughness=>!material.unlit,
        Self::SpecularStrength|Self::SpecularColor=>!material.unlit&&material.specular.is_some(),
        Self::CoatWeight|Self::CoatRoughness=>!material.unlit&&material.clearcoat.is_some(),
        Self::Ior=>!material.unlit&&material.dielectric_ior>=1.&&material.diffuse_reflectance.is_none()&&
            material.mirror_reflectance.is_none()&&material.rough_conductor.is_none()&&material.volume_absorption.is_none(),
        Self::Color=>true,Self::BaseUvOffset=>material.base_texture.is_some(),
        Self::NormalMapScale=>!material.unlit&&material.normal_texture.is_some(),
        Self::OcclusionMapStrength=>!material.unlit&&material.occlusion_texture.is_some(),
        Self::VolumeDensity=>material.volume_absorption.is_some(),
    }}
    fn value(self,material:&Material,k:usize)->Option<f32>{Some(match self{
        Self::Color=>material.base[k],Self::Emissive=>material.emissive[k],Self::Opacity=>material.base[3],Self::Visibility=>material.mask?,
        Self::Metallic=>material.metallic,Self::Roughness=>material.roughness,Self::Ior=>material.dielectric_ior,
        Self::SpecularStrength=>material.specular.as_ref()?.strength,Self::SpecularColor=>material.specular.as_ref()?.color[k],
        Self::CoatWeight=>material.clearcoat.as_ref()?.weight,Self::CoatRoughness=>material.clearcoat.as_ref()?.roughness,
        Self::BaseUvOffset=>material.base_texture.as_ref()?.transform[k][2],
        Self::NormalMapScale=>material.normal_texture.as_ref()?.1,
        Self::OcclusionMapStrength=>material.occlusion_texture.as_ref()?.1,
        Self::VolumeDensity=>material.volume_density,
    })}
    fn write(self,material:&mut Material,k:usize,value:f32)->Result<()>{match self{
        Self::Color=>material.base[k]=value,Self::Emissive=>material.emissive[k]=value,Self::Opacity=>material.base[3]=value,
        Self::Visibility=>if value==0.{material.mask=Some(2.);},
        Self::Metallic=>material.metallic=value,Self::Roughness=>material.roughness=value,
        Self::SpecularStrength=>material.specular.as_mut().ok_or("E_BINDING: native timed specular weight")?.strength=value,
        Self::SpecularColor=>material.specular.as_mut().ok_or("E_BINDING: native timed specular color")?.color[k]=value,
        Self::CoatWeight=>material.clearcoat.as_mut().ok_or("E_BINDING: native timed clearcoat layer weight")?.weight=value,
        Self::CoatRoughness=>material.clearcoat.as_mut().ok_or("E_BINDING: native timed clearcoat roughness")?.roughness=value,
        Self::Ior=>{
            if value<1.{return Err("E_RANGE: static legacy Fresnel mode cannot occur on a timed dielectric lane".into());}
            material.dielectric_f0=super::dielectric_fresnel(value)?;material.dielectric_ior=value;
        },
        Self::BaseUvOffset=>material.base_texture.as_mut().ok_or("E_BINDING: sampled base texture absent")?.transform[k][2]=value,
        Self::NormalMapScale=>material.normal_texture.as_mut().ok_or("E_BINDING: actual animated native normal map")?.1=value,
        Self::OcclusionMapStrength=>material.occlusion_texture.as_mut().ok_or("E_BINDING: actual animated native occlusion map")?.1=value,
        Self::VolumeDensity=>{
            if value<0.||material.volume_absorption.is_none(){return Err("E_EVIDENCE: animated volume density requires an actual passive material law".into());}
            material.volume_density=value;
        },
    }Ok(())}
    fn renderer_path(self)->&'static str{match self{
        Self::Color=>"base-linear-factor-before-texture-and-lighting",
        Self::Emissive=>"lit-emissive-radiance-before-texture-and-exposure",
        Self::Opacity=>"base-alpha-factor-in-blend-path",
        Self::Visibility=>"exact-step-mask-gate-preserving-authored-visible-alpha",
        Self::Metallic=>"GGX-metallic-factor-before-blue-texture-channel",
        Self::Roughness=>"GGX-roughness-factor-before-green-texture-channel-and-renderer-floor",
        Self::Ior=>"ordinary-dielectric-index-before-Fresnel-normal-incidence-and-metallic-mixing",
        Self::SpecularStrength=>"ordinary-dielectric-F0-and-grazing-weight-before-linear-alpha-map",
        Self::SpecularColor=>"ordinary-dielectric-F0-tint-before-srgb-RGB-map-and-Fresnel-diffuse-conservation",
        Self::CoatWeight=>"actual-independent-layer-weight-before-red-texture-and-coat-Fresnel",
        Self::CoatRoughness=>"actual-independent-microfacet-width-before-green-texture-and-coat-normal",
        Self::BaseUvOffset=>"base-sampler-absolute-UV-offset-before-wrap-and-filter",
        Self::NormalMapScale=>"actual-normal-map-tangent-space-axis-scale-before-normalization",
        Self::OcclusionMapStrength=>"actual-occlusion-map-strength-on-ambient-and-hemisphere-light",
        Self::VolumeDensity=>"actual-homogeneous-or-affine-volume-density-before-surface-camera-and-light-ray-Beer-Lambert",
    }}
}
fn sampler_preserved(a:Option<&Texture>,z:Option<&Texture>,animated_offset:bool)->bool{
    let columns=if animated_offset{2}else{3};
    match (a,z){
        (None,None)=>true,
        (Some(a),Some(z))=>a.image==z.image&&a.texcoord==z.texcoord
            &&std::mem::discriminant(&a.wrap_s)==std::mem::discriminant(&z.wrap_s)
            &&std::mem::discriminant(&a.wrap_t)==std::mem::discriminant(&z.wrap_t)
            &&std::mem::discriminant(&a.mag)==std::mem::discriminant(&z.mag)
            &&std::mem::discriminant(&a.min)==std::mem::discriminant(&z.min)
            &&(0..2).all(|row|(0..columns).all(|col|a.transform[row][col].to_bits()==z.transform[row][col].to_bits())),
        _=>false,
    }
}
#[derive(Clone)]
struct Channel{material:usize,property:Property,smooth:bool,values:Vec<[f64;3]>,harmonic:Option<(harmonic::Law,bool)>,dye:Option<Dye>}
#[derive(Clone)]
struct Dye{clear:[f64;3],full:[f64;3],amounts:Vec<[f64;2]>}
pub(crate) const CONSERVED_DYE_INTERPOLATION:&str="conserved-volume-linear";
const CONSERVED_DYE:&str="asterion.conserved-liquid-material-projection/1";
#[derive(Clone)]
pub(super) struct Track{times:Vec<f64>,step_times:Vec<(u128,u128)>,channels:Vec<Channel>}
fn keys(value:&Value,expected:&[&str])->bool{
    value.as_object().is_some_and(|o|o.len()==expected.len()&&expected.iter().all(|k|o.contains_key(*k)))
}
fn rows(value:&Value)->Result<&[Value]>{
    if !keys(value,&["schema","times","channels"])||value["schema"]!="asterion.native-material-timeline/1"{
        return Err("E_TYPE: typed native material timeline".into());
    }
    value["channels"].as_array().filter(|v|!v.is_empty()).map(Vec::as_slice).ok_or_else(||"E_TYPE: nonempty native material channels".into())
}
fn channel(row:&Value)->Result<(Property,bool,&[Value])>{
    let extensive=row["interpolation"]==CONSERVED_DYE_INTERPOLATION;
    if !(if extensive{keys(row,&["component","material","property","interpolation","values","conservedTracer"])}
        else{keys(row,&["component","material","property","interpolation","values"])}){
        return Err("E_TYPE: exact native material channel fields".into());
    }
    let kind=Property::parse(&row["property"])?;
    let smooth=match (kind,row["interpolation"].as_str()){
        (Property::Visibility,Some("step"))=>false,
        (Property::Visibility,_)=>return Err("E_TYPE: authored visibility uses exact discrete steps".into()),
        (Property::Color,Some(CONSERVED_DYE_INTERPOLATION))=>false,
        (_,Some("linear"))=>false,(_,Some("smooth-c1"))=>true,_=>return Err("E_UNSUPPORTED: native material interpolation".into()),
    };
    Ok((kind,smooth,row["values"].as_array().map(Vec::as_slice).ok_or("E_TYPE: explicit material keys")?))
}
fn real(value:&Value,property:Property)->Result<f64>{
    let wide=f64::from(f32::MAX);
    let bounds=match property{Property::Emissive|Property::SpecularColor|Property::VolumeDensity=>0.0..=wide,Property::Ior=>1.0..=wide,Property::BaseUvOffset|Property::NormalMapScale=>-wide..=wide,_=>0.0..=1.};
    value.as_f64().filter(|v|v.is_finite()&&bounds.contains(v))
        .ok_or_else(||"E_RANGE: native authored material factor or texture coordinate".into())
}
fn parsed(value:&Value,property:Property)->Result<[f64;3]>{
    let values=value.as_array().filter(|v|v.len()==property.width()).ok_or("E_SHAPE: typed material key extent")?;
    let mut result=[0.;3];for (i,v) in values.iter().enumerate(){result[i]=real(v,property)?;}
    if property==Property::Visibility&&result[0]!=0.&&result[0]!=1.{return Err("E_TYPE: authored visibility state must be binary".into());}
    Ok(result)
}
pub(crate) fn dye_amount(row:&Value)->Result<[f64;2]>{
    let values=row.as_array().filter(|r|r.len()==2).ok_or("E_BINDING: exact original water depth and tracer depth")?;
    let a=values[0].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_RANGE: actual nonnegative water depth")?;
    let z=values[1].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=a).ok_or("E_RANGE: actual tracer cannot exceed its water depth")?;
    Ok([a,z])
}
pub(crate) fn dye_fields(row:&Value,count:usize)->Result<([f64;3],[f64;3],&[Value])>{
    let native=&row["conservedTracer"];
    if !keys(native,&["schema","cell","clearLinearRGB","fullLinearRGB","waterAndDyeMetres"])||native["schema"]!=CONSERVED_DYE||
        row["property"]!="base-color-linear-rgb"||native["cell"].as_u64().is_none(){
        return Err("E_BINDING: exact original conserved liquid material projection".into());
    }
    let amounts=native["waterAndDyeMetres"].as_array().filter(|v|v.len()==count).ok_or("E_CLOCK: complete conserved liquid material key extent")?;
    Ok((parsed(&native["clearLinearRGB"],Property::Color)?,parsed(&native["fullLinearRGB"],Property::Color)?,amounts))
}
fn dye_rgb(clear:[f64;3],full:[f64;3],fraction:f64)->[f64;3]{
    std::array::from_fn(|i|(clear[i]*(1.-fraction)+full[i]*fraction).clamp(clear[i].min(full[i]),clear[i].max(full[i])))
}
fn dye_sample(a:[f64;2],z:[f64;2],u:f64)->[f64;2]{
    // Both registers use the same nonnegative affine basis. Normalize
    // by the local maximum depth before computing the concentration so
    // near-dry but representable source states do not underflow together.
    let scale=a[0].max(z[0]);
    if scale==0.{return [0.;2];}
    std::array::from_fn(|k|(1.-u)*(a[k]/scale)+u*(z[k]/scale))
}
fn concentration(p:[f64;2])->f64{if p[0]==0.{0.}else{(p[1]/p[0]).clamp(0.,1.)}}

fn source_instance<'a>(row:&Value,parts:&[&'a Value],admit:&dyn Fn(u64)->Result<()>)->Result<(usize,&'a Value,usize)>{
    let name=row["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: native material component ID")?;
    let material=usize::try_from(row["material"].as_u64().ok_or("E_BINDING: owned material catalog index")?)?;
    let mut found=None;
    for (index,part) in parts.iter().copied().enumerate(){
        admit((name.len()as u64).saturating_add(32))?;
        if part["id"]==name&&found.replace((index,part,material)).is_some(){
            return Err("E_BINDING: ambiguous native material component ID".into());
        }
    }
    found.ok_or_else(||"E_BINDING: native material component is not an actual instance".into())
}

impl Track{
    pub(super) fn load(value:&Value,times:&[f64],exact_times:&Value,exact_end:&Value,end:f64,scene:&Value,parts:&[&Value],instances:&[Instance],materials:&[Material],
        bytes:&mut usize,limit:usize,admit:&dyn Fn(u64)->Result<()>)->Result<Self>{
        if times.len()<2||times.last().copied()!=Some(end){return Err("E_CLOCK: continuous material state needs complete native timeline clock".into());}
        let definitions=rows(value)?;
        let authored=value["times"].as_array().filter(|v|v.len()==times.len()).ok_or("E_CLOCK: exact material key clock length")?;
        let timeline=exact_times.as_array().filter(|v|v.len()==times.len()).ok_or("E_CLOCK: exact native clip clock length")?;
        admit(128)?;
        let (last_n,last_d)=ratio(&timeline[times.len()-1])?;let (end_n,end_d)=ratio(exact_end)?;
        if last_n*end_d!=end_n*last_d{return Err("E_CLOCK: terminal material key differs from the exact native duration".into());}
        for (supplied,retained) in authored.iter().zip(timeline){
            admit(128)?;
            let (a,b)=ratio(supplied)?;let (n,d)=ratio(retained)?;
            if a*d!=b*n{return Err("E_CLOCK: authored material clock disagrees with actual native retained key".into());}
        }
        let retained=times.len().checked_mul(8).and_then(|n|n.checked_add(192)).and_then(|n|n.checked_add(definitions.len()
            .checked_mul(times.len().checked_mul(std::mem::size_of::<[f64;3]>())?.checked_add(192)?)?)).ok_or("E_LIMIT: retained material timeline memory")?;
        *bytes=bytes.checked_add(retained).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: complete material timeline allocation")?;
        admit((times.len()as u64).checked_mul(8).ok_or("E_LIMIT: material clock copy work")?)?;
        let mut clock=Vec::new();clock.try_reserve_exact(times.len())?;clock.extend_from_slice(times);
        let mut step_times=Vec::new();
        admit(u64::try_from(definitions.len())?.checked_mul(16).ok_or("E_LIMIT: exact visibility channel discovery")?)?;
        if definitions.iter().any(|row|row["property"]=="surface-visibility"){
            let memory=timeline.len().checked_mul(std::mem::size_of::<(u128,u128)>()).ok_or("E_LIMIT: exact visibility clock extent")?;
            *bytes=bytes.checked_add(memory).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: exact retained material visibility clock")?;
            step_times.try_reserve_exact(timeline.len())?;
            for key in timeline{admit(64)?;step_times.push(ratio(key)?);}
        }
        let mut channels=Vec::new();channels.try_reserve_exact(definitions.len())?;
        let mut uses=BTreeSet::new();
        for row in definitions{
            let (property,smooth,values,harmonic)=if row["interpolation"]=="harmonic-periodic"{
                let count=harmonic::Law::len(row)?;
                let memory=harmonic::Law::retained_size(count)?;
                *bytes=bytes.checked_add(memory).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: actual harmonic material spectrum")?;
                let property=Property::parse(&row["property"])?;
                let law=harmonic::Law::read(row,property,admit)?;
                let closed=law.closes(exact_end)?;
                (property,false,&[][..],Some((law,closed)))
            }else{
                let (property,smooth,values)=channel(row)?;
                (property,smooth,values,None)
            };
            let (index,part,wanted)=source_instance(row,parts,admit)?;
            let instance=instances.get(index).ok_or("E_BINDING: actual native material instance")?;
            let mut slot=None;
            let source_faces=part["faceMaterials"].as_array();
            let default_slot=if source_faces.is_none(){native::material_slot(scene,&part["material"],admit)?}else{None};
            for face in 0..instance.geometry.triangles.len(){
                admit(20)?;
                let catalog=source_faces.map_or(default_slot,|v|v.get(face).and_then(Value::as_u64).and_then(|i|usize::try_from(i).ok()));
                if catalog!=Some(wanted){continue;}
                let actual=instance.face_material(face);
                if slot.replace(actual).is_some_and(|prior|prior!=actual){return Err("E_BINDING: source material incidence has divergent actual slots".into());}
            }
            let material=slot.ok_or("E_BINDING: native material track must target an active, indexed material on its own component")?;
            if !materials.get(material).is_some_and(|base|property.admitted(base)){
                return Err("E_UNSUPPORTED: material factor needs its actual lit, blend or base-texture renderer path".into());
            }
            if !uses.insert((material,property)){return Err("E_CONFLICT: more than one owned material track controls a factor".into());}
            if harmonic.is_none()&&values.len()!=times.len(){return Err("E_CLOCK: material keys must fill the actual shared timeline exactly".into());}
            let mut decoded=Vec::new();decoded.try_reserve_exact(values.len())?;
            for key in values{admit(80)?;decoded.push(parsed(key,property)?);}
            let dye=if row["interpolation"]==CONSERVED_DYE_INTERPOLATION{
                let (clear,full,amounts)=dye_fields(row,times.len())?;
                let memory=amounts.len().checked_mul(16).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: retained extensive dye lane")?;
                *bytes=bytes.checked_add(memory).filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: retained original water and dye keys")?;
                let mut collected=Vec::new();collected.try_reserve_exact(amounts.len())?;
                for (raw,color) in amounts.iter().zip(&decoded){
                    admit(136)?;
                    let phase=dye_amount(raw)?;
                    if dye_rgb(clear,full,concentration(phase)).iter().zip(color).any(|(&expected,&actual)|(actual-expected).abs()>8.*f64::EPSILON){
                        return Err("E_EVIDENCE: presented dye color key disagrees with its actual extensive registers".into());
                    }
                    collected.push(phase);
                }
                Some(Dye{clear,full,amounts:collected})
            }else{None};
            channels.push(Channel{material,property,smooth,values:decoded,harmonic,dye});
        }
        Ok(Self{times:clock,step_times,channels})
    }
    pub(super) fn len(&self)->usize{self.channels.len()}
    pub(super) fn resident(&self,memory:&mut RetainedScene)->Result<()>{
        memory.vec(&self.times)?;memory.vec(&self.step_times)?;memory.vec(&self.channels)?;
        for channel in &self.channels{
            memory.vec(&channel.values)?;
            if let Some(dye)=&channel.dye{memory.vec(&dye.amounts)?;}
            if let Some((law,_))=&channel.harmonic{law.resident(memory)?;}
        }Ok(())
    }
    pub(super) fn apply(&self,time:f64,exact_step:Option<[u64;2]>,material:&mut [Material],admit:&dyn Fn(u64)->Result<()>)->Result<()>{
        admit(u64::from(usize::BITS-self.times.len().leading_zeros())*16)?;
        let index=self.times.partition_point(|key|*key<=time).saturating_sub(1);
        let step_index=if let Some([n,d])=exact_step.filter(|_|!self.step_times.is_empty()){
            admit(u64::from(usize::BITS-self.step_times.len().leading_zeros())*32)?;
            self.step_times.partition_point(|&(a,z)|a*u128::from(d)<=u128::from(n)*z).saturating_sub(1)
        }else{index};
        let later=(index+1).min(self.times.len()-1);
        let u=if later==index{0.}else{((time-self.times[index])/(self.times[later]-self.times[index])).clamp(0.,1.)};
        for ch in &self.channels{
            admit(128)?;
            let slot=material.get_mut(ch.material).ok_or("E_BINDING: sampled material slot")?;
            if ch.property==Property::Visibility{
                let key=ch.values.get(step_index).ok_or("E_CLOCK: exact native visibility key is absent")?;
                ch.property.write(slot,0,key[0] as f32)?;
                continue;
            }
            if let Some((law,closed))=&ch.harmonic{
                let terminal=*closed&&self.times.last().copied()==Some(time);
                let actual=law.evaluate(time,terminal,admit)?;
                for (k,value) in actual.into_iter().enumerate().take(ch.property.width()){
                    ch.property.write(slot,k,value as f32)?;
                }
                continue;
            }
            if let Some(dye)=&ch.dye{
                admit(96)?;
                let rgb=if index==later||u==0.{ch.values[index]}else if u==1.{ch.values[later]}else{
                    dye_rgb(dye.clear,dye.full,concentration(dye_sample(dye.amounts[index],dye.amounts[later],u)))
                };
                for (k,v) in rgb.into_iter().enumerate(){ch.property.write(slot,k,v as f32)?;}
                continue;
            }
            let v=1.-u;
            let to=if ch.smooth{u*u*(3.-2.*u)}else{u};
            let from=if ch.smooth{v*v*(3.-2.*v)}else{v};
            for k in 0..ch.property.width(){
                let a=ch.values[index][k];let z=ch.values[later][k];
                let value=if u==0.{a}else if u==1.{z}else{(from*a+to*z).clamp(a.min(z),a.max(z))};
                ch.property.write(slot,k,value as f32)?;
            }
        }
        Ok(())
    }
}

fn ratio(value:&Value)->Result<(u128,u128)>{
    if !keys(value,&["numerator","denominator"]){return Err("E_CLOCK: exact material key requires rational fields".into());}
    let n=value["numerator"].as_u64().ok_or("E_CLOCK: raw material timeline numerator")?;
    let d=value["denominator"].as_u64().filter(|d|*d>0).ok_or("E_CLOCK: raw material timeline denominator")?;
    Ok((u128::from(n),u128::from(d)))
}
pub(super) fn retained_step_sample(value:&Value,display:f64)->Result<[u64;2]>{
    let (n,d)=ratio(value)?;
    if n as f64/d as f64!=display{return Err("E_CLOCK: native material visibility clock differs from the original render sample".into());}
    Ok([u64::try_from(n)?,u64::try_from(d)?])
}
fn seconds(value:&Value)->Result<f64>{
    let (n,d)=ratio(value)?;Ok(n as f64/d as f64)
}
/// Read actual posed renderer materials back against independent raw
/// Bernstein evaluation and complete active face incidence, including hidden
/// faces. This does not claim that a camera's final pixels expose each factor.
pub(super) fn observe(native:&Value,base:&Asset,posed:&Asset,view:&NativeView,b:&mut crate::owned_inference::Budget,c:&AtomicBool)->Result<Value>{
    let timeline=&native["timeline"];
    let definitions=rows(&timeline["materialChannels"])?;
    let times=timeline["times"].as_array().filter(|v|v.len()>=2).ok_or("E_CLOCK: actual material clocks")?;
    let authored=timeline["materialChannels"]["times"].as_array().filter(|v|v.len()==times.len()).ok_or("E_CLOCK: actual authored material clocks")?;
    if view.animation!=Some(0){return Err("E_BINDING: independent observation must name the actual native material clip".into());}
    b.charge(128,c)?;
    let (last_n,last_d)=ratio(&times[times.len()-1])?;let (end_n,end_d)=ratio(&timeline["duration"])?;
    if last_n*end_d!=end_n*last_d{return Err("E_CLOCK: material observation lost the exact terminal clock".into());}
    let first=seconds(&times[0])?;let final_time=seconds(&timeline["duration"])?;
    let time=if view.loop_animation{first+(view.time-first).rem_euclid(final_time-first)}else{view.time.clamp(first,final_time)};
    let(mut cell,mut hi)=(0,times.len());
    while cell+1<hi{
        let mid=cell+(hi-cell)/2;b.charge(32,c)?;
        if seconds(&times[mid])?<=time{cell=mid;}else{hi=mid;}
    }
    let end=(cell+1).min(times.len()-1);
    // Reread the signed rational knots independently of the prepared
    // renderer track. Binary64 time alone does not distinguish an exact
    // left-side sample whose rounded display time equals the cutoff.
    let mut step_cell=cell;
    if let Some([n,d])=view.exact_material_step_time{
        let(mut first,mut upper)=(0,times.len());
        while first<upper{
            let mid=first+(upper-first)/2;b.charge(96,c)?;
            let (n_key,d_key)=ratio(&authored[mid])?;
            let (n_base,d_base)=ratio(&times[mid])?;
            if n_key*d_base!=n_base*d_key{return Err("E_CLOCK: exact observed visibility key lost its retained clock".into());}
            if n_key*u128::from(d)<=u128::from(n)*d_key{first=mid+1;}else{upper=mid;}
        }
        step_cell=first.saturating_sub(1);
    }
    for i in [0,cell,end,times.len()-1]{
        let (a,b)=ratio(&authored[i])?;let (n,d)=ratio(&times[i])?;
        if a*d!=b*n{return Err("E_CLOCK: material observation lost its exact authored clock".into());}
    }
    let u=if end==cell{0.}else{((time-seconds(&times[cell])?)/(seconds(&times[end])?-seconds(&times[cell])?)).clamp(0.,1.)};
    let bindings=native["parts"].as_array().or_else(||native["components"].as_array()).ok_or("E_BINDING: actual material observation parts")?;
    b.reserve((definitions.len()as u64).checked_mul(2048).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: material observer receipt")?)?;
    let mut result=Vec::new();result.try_reserve_exact(definitions.len())?;
    let mut slots=BTreeMap::<(usize,Property),()>::new();
    let mut seam=true;
    for raw in definitions{
        let harmonic=raw["interpolation"]=="harmonic-periodic";
        let extensive=raw["interpolation"]==CONSERVED_DYE_INTERPOLATION;
        let (property,smooth,values)=if harmonic{(Property::parse(&raw["property"])?,false,&[][..])}
            else{channel(raw)?};
        if !harmonic&&values.len()!=times.len(){return Err("E_CLOCK: independent material key coverage".into());}
        let name=raw["component"].as_str().ok_or("E_BINDING: independent material component identity")?;
        let source=usize::try_from(raw["material"].as_u64().ok_or("E_BINDING: independent source material identity")?)?;
        let mut active=None;
        for (index,part) in bindings.iter().enumerate(){
            b.charge((name.len()as u64).saturating_add(32),c)?;
            if part["id"]==name&&active.replace((index,part)).is_some(){
                return Err("E_BINDING: independent material instance ambiguity".into());
            }
        }
        let (index,part)=active.ok_or("E_BINDING: independent material instance is absent")?;
        let old=base.instances.get(index).ok_or("E_BINDING: actual base instance")?;
        let new=posed.instances.get(index).filter(|v|v.node==old.node&&v.primitive==old.primitive)
            .ok_or("E_BINDING: actual posed material instance")?;
        let (a,z,expected,closed,harmonic_oracle)=if harmonic{
            let (bounds,magnitude,closed)=b.with_live_scope(|b|{
                b.reserve(u64::try_from(harmonic::Law::retained_size(harmonic::Law::len(raw)?)?)?)?;
                let law=harmonic::Law::read(raw,property,|work|b.charge(work,c))?;
                let closed=law.closes(&timeline["duration"])?;
                let (bounds,magnitude)=law.independently_observe(time,closed&&time==final_time,b,c)?;
                Ok((bounds,magnitude,closed))
            })?;
            let estimate=bounds.map(|r|r.low*0.5+r.high*0.5);
            (estimate,estimate,estimate,closed,Some((bounds,magnitude)))
        }else if extensive{
            b.charge(360,c)?;
            let (_clear,_full,records)=dye_fields(raw,times.len())?;
            let saved=&timeline["closure"]["conservation"];
            let frames=saved["frames"].as_array().filter(|v|v.len()+1==times.len()).ok_or("E_EVIDENCE: actual solved water field for material playback")?;
            let lane=usize::try_from(raw["conservedTracer"]["cell"].as_u64().ok_or("E_BINDING: original conserved dye cell")?)?;
            let read_key=|i:usize|->Result<[f64;2]>{
                let field=if i==0{&saved["initialState"]}else{
                    if frames[i-1]["time"]!=times[i]{return Err("E_CLOCK: actual solved water/dye frame clock differs from its rendered material key".into());}
                    &frames[i-1]["state"]
                };
                let original=field.get(lane).ok_or("E_BINDING: original solved material cell in trusted retained state")?;
                let raw=dye_amount(&records[i])?;
                if original[0].as_f64()!=Some(raw[0])||original[2].as_f64()!=Some(raw[1]){
                    return Err("E_EVIDENCE: conserved dye rendering key is not the actual retained water and tracer state".into());
                }
                Ok(raw)
            };
            let a=parsed(&values[cell],property)?;let z=parsed(&values[end],property)?;
            let l=read_key(cell)?;let r=read_key(end)?;
            // Independently mass-weight the two original endpoint
            // colors, not the production concentration's tracer ratio.
            let expected=if cell==end||u==0.{a}else if u==1.{z}else{
                let scale=l[0].max(r[0]);
                if scale==0.{a}else{
                    let left=(l[0]/scale)*(1.-u);let right=(r[0]/scale)*u;
                    let denom=left+right;
                    if !denom.is_finite()||denom<=0.{return Err("E_NUMERIC: actual wet material sample mass weighting".into());}
                    std::array::from_fn(|k|(a[k]*left+z[k]*right)/denom)
                }
            };
            let last=times.len()-1;
            let _=(read_key(0)?,read_key(1)?,read_key(last-1)?,read_key(last)?);
            let initial=parsed(&values[0],property)?;let terminal=parsed(&values[last],property)?;
            let closed=initial==terminal&&parsed(&values[1],property)?==initial&&parsed(&values[last-1],property)?==terminal;
            (a,z,expected,closed,None)
        }else{
            let last=values.len()-1;
            let (a,z)=(parsed(&values[if property==Property::Visibility{step_cell}else{cell}],property)?,
                parsed(&values[end],property)?);
            let (initial,terminal)=(parsed(&values[0],property)?,parsed(&values[last],property)?);
            // Cubics have repeated endpoint controls. For linear clips this
            // narrow independent C1 proof requires actual zero edge tangents.
            let closed=initial==terminal&&(
                if property==Property::Visibility{parsed(&values[last-1],property)?==terminal}
                else{smooth||(parsed(&values[1],property)?==initial&&parsed(&values[last-1],property)?==terminal)});
            let v=1.-u;
            let before=if smooth{v*v*v+3.*u*v*v}else{v};
            let after=if smooth{u*u*u+3.*v*u*u}else{u};
            let expected=std::array::from_fn(|k|if property==Property::Visibility||cell==end||u==0.{a[k]}else{before*a[k]+after*z[k]});
            (a,z,expected,closed,None)
        };
        seam&=closed;
        let mut actual=[0.;3];let mut matched=0usize;let mut target=None;
        let faces=part.get("faceMaterials").and_then(Value::as_array);
        let default_slot=if faces.is_none(){super::native::material_slot(native,&part["material"],|work|b.charge(work,c))?}else{None};
        for face in 0..old.geometry.triangles.len(){
            b.charge(160,c)?;
            if new.face_material(face)!=old.face_material(face){return Err("E_BINDING: posed material changed face assignment".into());}
            let catalog=faces.map_or(default_slot,|v|v.get(face).and_then(Value::as_u64).and_then(|i|usize::try_from(i).ok()));
            if catalog!=Some(source){continue;}
            let used=new.face_material(face);
            if target.replace(used).is_some_and(|first|first!=used){return Err("E_BINDING: independent material slot divergence".into());}
            let material=posed.materials.get(used).filter(|x|property.admitted(x)).ok_or("E_BINDING: actual shaded material slot")?;
            for k in 0..property.width(){
                let factor=property.value(material,k).ok_or("E_BINDING: no actual sampled renderer factor")?;actual[k]=factor;
                let actual_target=if property==Property::Visibility{
                    let original=base.materials.get(used).and_then(|material|material.mask)
                        .ok_or("E_BINDING: original scoped MASK cutoff")?;
                    if a[k]==0.{2.}else{f64::from(original)}
                }else{expected[k]};
                // Independent Bernstein and sampled smoothstep have different
                // arithmetic order. Signed UV offsets can cancel near zero.
                let tolerance=expected[k].abs()*f64::from(f32::EPSILON)*2.+f64::from(f32::from_bits(1))
                    +a[k].abs().max(z[k].abs())*f64::EPSILON*8.;
                if let Some((bounds,magnitude))=harmonic_oracle{
                    let bound=bounds[k];
                    let residual=(magnitude.max(bound.low.abs()).max(bound.high.abs())*f64::from(f32::EPSILON)*4.)
                        .max(f64::from(f32::from_bits(1)));
                    if !factor.is_finite()||f64::from(factor)<bound.low-residual||f64::from(factor)>bound.high+residual{
                        return Err("E_BINDING: sampled material differs from independently enclosed authored harmonic law".into());
                    }
                }else if !factor.is_finite()||(f64::from(factor)-actual_target).abs()>tolerance
                    ||((u==0.||property==Property::Visibility)&&factor.to_bits()!=(actual_target as f32).to_bits()){
                    return Err("E_BINDING: actual renderer material factor differs from independent authored curve".into());
                }
            }
            matched+=1;
        }
        let used=target.ok_or("E_BINDING: independent material observer has no actual shaded face incidence")?;
        if slots.insert((used,property),()).is_some(){return Err("E_BINDING: independent material observer duplicate target".into());}
        b.reserve((name.len()as u64).saturating_mul(2))?;
        result.push(json!({"component":name,"sourceMaterial":source,"property":raw["property"],"rendererPath":property.renderer_path(),
            "sampledActual":&actual[..property.width()],
            "discreteMaskVisibility":(property==Property::Visibility).then_some(a[0]==1.),
            "exactVisibilitySourceClock":if property==Property::Visibility{view.exact_material_step_time.map(|[n,d]|json!({"numerator":n,"denominator":d}))}else{None},
            "posedFaces":matched,"closedValueAndDerivative":closed,"actualHarmonicSourceLaw":harmonic,
            "actualConservedTracerProjection":extensive}));
    }
    for (i,(old,new)) in base.materials.iter().zip(&posed.materials).enumerate(){
        for property in Property::ALL{
            b.charge(32,c)?;
            if !slots.contains_key(&(i,property))&&(0..property.width()).any(|k|property.value(old,k).map(f32::to_bits)!=property.value(new,k).map(f32::to_bits)){
                return Err("E_BINDING: unaffected renderer material factor drifted".into());
            }
        }
        b.charge(256,c)?;
        if !sampler_preserved(old.base_texture.as_ref(),new.base_texture.as_ref(),slots.contains_key(&(i,Property::BaseUvOffset)))
            ||!sampler_preserved(old.metal_texture.as_ref(),new.metal_texture.as_ref(),false)
            ||!sampler_preserved(old.emissive_texture.as_ref(),new.emissive_texture.as_ref(),false)
            ||!sampler_preserved(old.normal_texture.as_ref().map(|(t,_)|t),new.normal_texture.as_ref().map(|(t,_)|t),false)
            ||!sampler_preserved(old.occlusion_texture.as_ref().map(|(t,_)|t),new.occlusion_texture.as_ref().map(|(t,_)|t),false)
            ||!sampler_preserved(old.specular.as_ref().and_then(|v|v.strength_map.as_ref()),new.specular.as_ref().and_then(|v|v.strength_map.as_ref()),false)
            ||!sampler_preserved(old.specular.as_ref().and_then(|v|v.color_map.as_ref()),new.specular.as_ref().and_then(|v|v.color_map.as_ref()),false)
            ||!sampler_preserved(old.clearcoat.as_ref().and_then(|v|v.weight_map.as_ref()),new.clearcoat.as_ref().and_then(|v|v.weight_map.as_ref()),false)
            ||!sampler_preserved(old.clearcoat.as_ref().and_then(|v|v.roughness_map.as_ref()),new.clearcoat.as_ref().and_then(|v|v.roughness_map.as_ref()),false)
            ||!sampler_preserved(old.clearcoat.as_ref().and_then(|v|v.normal.as_ref()).map(|(t,_)|t),
                new.clearcoat.as_ref().and_then(|v|v.normal.as_ref()).map(|(t,_)|t),false)
            ||old.clearcoat.as_ref().and_then(|v|v.normal.as_ref()).map(|(_,n)|n.to_bits())!=
                new.clearcoat.as_ref().and_then(|v|v.normal.as_ref()).map(|(_,n)|n.to_bits())
            ||(!slots.contains_key(&(i,Property::Visibility))&&old.mask.map(f32::to_bits)!=new.mask.map(f32::to_bits))
            ||(!slots.contains_key(&(i,Property::Ior))&&old.dielectric_f0.to_bits()!=new.dielectric_f0.to_bits())
            ||old.blend!=new.blend||old.unlit!=new.unlit||old.double_sided!=new.double_sided||old.volume_absorption!=new.volume_absorption
            ||old.dielectric_slab!=new.dielectric_slab{
            return Err("E_BINDING: native material animation changed an unaffected sampler or shader setting".into());
        }
    }
    if base.materials.len()!=posed.materials.len(){return Err("E_BINDING: posed material slot count changed".into());}
    let wet=&timeline["closure"]["conservation"]["wetTopology"];
    let topology=if wet.is_null(){Value::Null}else{
        let name=wet["component"].as_str().ok_or("E_BINDING: actual wet surface name")?;
        let mut selected=None;
        for (i,part) in bindings.iter().enumerate(){
            b.charge(32,c)?;
            if part["id"]==name&&selected.replace((i,part)).is_some(){return Err("E_BINDING: ambiguous wet surface instance".into());}
        }
        let (index,part)=selected.ok_or("E_BINDING: missing actual wet surface instance")?;
        let old=base.instances.get(index).ok_or("E_BINDING: actual base wet surface")?;
        let new=posed.instances.get(index).filter(|v|v.node==old.node&&v.primitive==old.primitive)
            .ok_or("E_BINDING: actual posed wet surface")?;
        let faces=&new.geometry.triangles;
        b.charge(u64::try_from(faces.len())?.checked_mul(64).ok_or("E_LIMIT: wet face incidence work")?,c)?;
        if &old.geometry.triangles!=faces{return Err("E_BINDING: actual wet index domain changed".into());}
        let source_faces=part["faceMaterials"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: actual wet source face catalog")?;
        b.reserve(u64::try_from(faces.len())?.checked_mul(64).ok_or("E_LIMIT: independent wet face mask scratch")?)?;
        let mut source_slots=Vec::new();let mut visible=Vec::new();
        for (i,face) in faces.iter().enumerate(){
            b.charge(128,c)?;
            let source=usize::try_from(source_faces[i].as_u64().ok_or("E_BINDING: source wet material index")?)?;
            let old_slot=old.face_material(i);let new_slot=new.face_material(i);
            let original=base.materials.get(old_slot).ok_or("E_BINDING: original wet material")?;
            let actual=posed.materials.get(new_slot).ok_or("E_BINDING: actual wet material")?;
            let cutoff=original.mask.filter(|v|v.is_finite()&&*v>0.&&*v<=1.).ok_or("E_SCOPE: wet faces require opaque admitted MASK cutoff")?;
            if old_slot!=new_slot||original.blend||actual.blend||original.base[3]!=1.||actual.base[3]!=1.||
                original.base_texture.is_some()||actual.base_texture.is_some()||
                !slots.contains_key(&(new_slot,Property::Visibility))||
                [old,new].iter().any(|instance|instance.geometry.colors.as_ref().is_some_and(|colors|
                    face.iter().any(|v|colors.get(*v as usize).is_none_or(|color|color[3]!=1.)))){
                return Err("E_SCOPE: wet subcomplex requires full-alpha faces with actual exclusive visibility controls".into());
            }
            if actual.mask!=Some(cutoff)&&actual.mask!=Some(2.){return Err("E_EVIDENCE: actual wet visibility is not binary".into());}
            source_slots.push(source);visible.push(actual.mask==Some(cutoff));
        }
        let mut topology=crate::owned_mechanics::wet_topology::observe(native,name,faces,&source_slots,&visible,cell,b,c)?;
        let actual_positions=crate::owned_mechanics::wet_topology::observe_sampled_positions(native,name,&new.geometry.positions,cell,end,u,b,c)?;
        if !actual_positions.is_null(){topology["sampledGeometry"]=actual_positions;}
        topology
    };
    Ok(json!({"state":"observed-agreement","wetTopology":topology,"sampleSeconds":time,"clockCell":[&times[cell],&times[end]],"channels":result,
        "closedValueAndDerivative":seam,"scope":"actual-posed-renderer-material-factors-and-unchanged-off-track-factors",
        "renderedVisibilityEveryFactorProved":false,"continuousRasterTrajectoryProved":false}))
}
