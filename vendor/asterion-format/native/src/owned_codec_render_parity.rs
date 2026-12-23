//! Signed sampled equivalence of actual native and independently reopened
//! conventional animation rasterizations. This is not viewer certification:
//! neither a matching exporter declaration nor matching asset hashes suffice.
use super::{mechanical_glb,number,Budget,Result,Value};
use crate::{owned_mechanics::interval::Range,scene_asset::{NativeAsset,NativeView,RenderBudget,SceneRaster}};
use serde_json::json;
use std::{cell::Cell,collections::{BTreeMap,BTreeSet},cmp::Ordering,sync::atomic::AtomicBool};

#[path="owned_codec_surface_render_parity.rs"]mod surface;
#[path="owned_codec_production_camera_observation.rs"]mod camera_observation;
#[path="owned_codec_appearance_compositing.rs"]mod appearance;
#[path="owned_codec_surface_anchor_parity.rs"]mod anchors;
pub(crate) use surface::observe_surface;

struct Limits{
    width:u32,height:u32,maximum_color:u8,maximum_depth:f64,maximum_mismatch:usize,minimum_foreground:usize,
    require_all:bool,require_component:bool,maximum_front_opacity:Option<u8>,maximum_clock_shift:f64,budget:RenderBudget,
}
impl Limits{
    fn from(value:&Value)->Result<Self>{
        let whole=|key:&str|value[key].as_u64().ok_or("E_TYPE: actual signed conventional sampled parity bound");
        if value["schema"]!="asterion.native-conventional-scene-sample-parity/1"{return Err("E_TYPE: signed scene sample parity policy".into());}
        let width=u32::try_from(whole("width")?)?;let height=u32::try_from(whole("height")?)?;
        let maximum_color=u8::try_from(whole("maximumChannelError8Bit")?)?;
        let maximum_depth=number(&value["maximumDepthDisplacementMetres"])?;
        let maximum_mismatch=usize::try_from(whole("maximumCoverageMismatchPixels")?)?;
        let minimum_foreground=usize::try_from(whole("minimumJointForegroundPixels")?)?;
        let require_all=value["requireParityForAlternate"].as_bool().ok_or("E_TYPE: explicit policy on a rendered alternate disagreement")?;
        let require_component=value.get("requireForegroundComponentAgreement").map(|v|
            v.as_bool().ok_or("E_TYPE: explicit foreground component agreement policy")).transpose()?.unwrap_or(false);
        let maximum_front_opacity=value.get("maximumVisibleFragmentOpacityError8Bit").map(|v|->Result<u8>{
            Ok(u8::try_from(v.as_u64().ok_or("E_TYPE: bound on actual front fragment opacity")?)?)
        }).transpose()?;
        let maximum_clock_shift=value.get("maximumClockDisplacementSeconds").map(number).transpose()?.unwrap_or(0.);
        let budget=RenderBudget::from_value(value.get("renderBudget"))?;
        if !(8..=1024).contains(&width)||!(8..=1024).contains(&height)||maximum_depth<0.||maximum_depth>0.01||
            !(0. ..=0.001).contains(&maximum_clock_shift)||maximum_color>16||maximum_front_opacity.is_some_and(|v|v>16)||minimum_foreground==0||minimum_foreground>width as usize*height as usize
            ||maximum_mismatch>width as usize*height as usize/100{
            return Err("E_SCOPE: independently bounded visible parity resolution and error admission".into());
        }
        Ok(Self{width,height,maximum_color,maximum_depth,maximum_mismatch,minimum_foreground,require_all,require_component,maximum_front_opacity,maximum_clock_shift,budget})
    }
}
fn time(value:&Value)->Result<(u64,u64)>{
    let [n,d]=crate::scene_camera_dolly::exact_time(value)?;
    Ok((n,d))
}
fn lt(a:(u64,u64),z:(u64,u64))->bool{u128::from(a.0)*u128::from(z.1)<u128::from(z.0)*u128::from(a.1)}

fn rational(mut n:u128,mut d:u128)->Result<Value>{
    let (mut a,mut z)=(n,d);
    while z!=0{let r=a%z;a=z;z=r;}
    if a==0{return Err("E_CLOCK: positive sampled conventional clock denominator".into());}
    n/=a;d/=a;
    Ok(json!({"numerator":u64::try_from(n)?,"denominator":u64::try_from(d)?}))
}
fn base_sample_clock(native:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if let Some(explicit)=policy.get("samples"){
        let rows=explicit.as_array().filter(|v|(3..=16).contains(&v.len()))
            .ok_or("E_SCOPE: bounded exact native comparison clock with endpoint and interior samples")?;
        if policy.get("automaticSampleCount").is_some(){return Err("E_SCOPE: choose exactly one comparison sample authority".into());}
        let bytes=crate::native_program::value_bytes(explicit,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(bytes.div_ceil(16)+1,c)?;b.reserve(bytes)?;
        return Ok(rows.clone());
    }
    let count=usize::try_from(policy["automaticSampleCount"].as_u64().filter(|n|(3..=16).contains(n))
        .ok_or("E_SCOPE: exact signed finite automatically sampled raster extent")?)?;
    let (n,d)=time(&native["timeline"]["duration"])?;
    let keys=native["timeline"]["times"].as_array().filter(|v|v.len()>=2)
        .ok_or("E_BINDING: actual retained mechanical native key schedule for parity sampling")?;
    b.reserve(u64::try_from(count)?.checked_mul(768).ok_or("E_LIMIT: bounded synthesized comparison key schedule")?)?;
    let mut selected=Vec::new();selected.try_reserve_exact(count)?;
    for i in 0..count{
        b.charge(256,c)?;
        let clock=if i==0||i+1==count||i%2==1{
            rational(u128::from(n)*i as u128,u128::from(d)*(count-1) as u128)?
        }else{
            // Some actual original mechanical keys catch branch changes;
            // uniform exact probes supply the inter-key observations.
            let raw=(keys.len()-1).checked_mul(i).ok_or("E_LIMIT: actual source-key comparison ordinal")?/(count-1);
            keys[raw].clone()
        };
        selected.push((time(&clock)?,clock));
    }
    selected.sort_unstable_by(|(a,_),(z,_)|if lt(*a,*z){std::cmp::Ordering::Less}
        else if lt(*z,*a){std::cmp::Ordering::Greater}else{std::cmp::Ordering::Equal});
    selected.dedup_by(|(a,_),(z,_)|!lt(*a,*z)&&!lt(*z,*a));
    let output=selected.into_iter().map(|(_,clock)|clock).collect::<Vec<_>>();
    if output.len()<3{return Err("E_CLOCK: no positive actual comparison interval".into());}
    Ok(output)
}
#[derive(Clone,Copy,Eq)]
struct Clock((u64,u64));
impl PartialEq for Clock{fn eq(&self,other:&Self)->bool{self.cmp(other)==Ordering::Equal}}
impl PartialOrd for Clock{fn partial_cmp(&self,other:&Self)->Option<Ordering>{Some(self.cmp(other))}}
impl Ord for Clock{
    fn cmp(&self,other:&Self)->Ordering{
        let ((a,b),(z,d))=(self.0,other.0);
        (u128::from(a)*u128::from(d)).cmp(&(u128::from(z)*u128::from(b)))
    }
}

/// Freeze both sides of every authored step clock, including independently
/// clocked joints and production cameras/lights. The exact midpoint (or
/// mediant at the integer-width limit) lies strictly inside the previous
/// cell and uses no floating-point epsilon. If
/// original finite jumps exceed their signed sampling grant, no subset
/// masquerades as complete step coverage.
fn authored_step_schedule(native:&Value,limit:usize,b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<Clock>>{
    let timeline=&native["timeline"];
    let end=Clock(time(&timeline["duration"])?);
    let global=&timeline["times"];
    let mut events=BTreeSet::new();
    let mut admit=|keys:&Value,b:&mut Budget|->Result<()>{
        let rows=keys.as_array().filter(|v|!v.is_empty()).ok_or("E_CLOCK: nonempty exact authored step track")?;
        let mut old=time(&rows[0])?;
        if Clock(old)>end{return Err("E_CLOCK: authored step track starts after the source duration".into());}
        for key in &rows[1..]{
            b.charge(192,c)?;
            let next=time(key)?;
            if !lt(old,next)||Clock(next)>end{return Err("E_CLOCK: actual step events need ordered keys inside the retained duration".into());}
            let clock=Clock(next);
            if !events.contains(&clock){
                // Each nonzero distinct event needs at least its exact
                // key, regardless of how many tracks share that key.
                if events.len()>=limit{return Err("E_CAPABILITY: signed raster parity grant cannot cover both sides of every authored step".into());}
                b.reserve(160)?;events.insert(clock);
            }
            old=next;
        }
        Ok(())
    };
    for row in timeline["channels"].as_array().into_iter().flatten(){
        b.charge(16,c)?;
        if row["interpolation"]=="STEP"{admit(row.get("times").unwrap_or(global),b)?;}
    }
    for row in timeline["cloth"].as_array().into_iter().flatten(){
        b.charge(16,c)?;
        if row["interpolation"]=="STEP"{admit(global,b)?;}
    }
    let material=&timeline["materialChannels"];
    if let Some(rows)=material["channels"].as_array(){
        let mut stepped=false;
        for row in rows{
            b.charge(16,c)?;
            stepped|=row["interpolation"]=="step";
        }
        if stepped{admit(&material["times"],b)?;}
    }
    let dolly=&native["explicitNativeViewCamera"]["dolly"];
    if dolly["interpolation"]=="step"{admit(&dolly["times"],b)?;}
    let directional=&native["explicitNativeViewLighting"]["directional"];
    for row in directional.as_array().into_iter().flatten(){
        b.charge(32,c)?;
        for source in ["radianceTrack","orientationTrack"]{
            let track=&row[source];
            if track["interpolation"]=="step"{admit(&track["times"],b)?;}
        }
    }
    drop(admit);
    let event_map_bytes=u64::try_from(events.len())?.checked_mul(160).ok_or("E_LIMIT: actual authored step event map")?;
    let needed=events.len().checked_mul(2).ok_or("E_LIMIT: step event side coverage")?;
    if needed>limit{return Err("E_CAPABILITY: signed raster parity grant cannot cover both sides of every authored step".into());}
    let mut required=BTreeSet::new();
    let mut old=(0,1);
    for Clock(next) in events{
        b.charge(256,c)?;
        // The left observation lies after the preceding *global*
        // discrete boundary. Two independent tracks may jump close
        // together, and a local midpoint on one could predate the other.
        let middle=(u128::from(old.0)*u128::from(next.1)).checked_add(u128::from(next.0)*u128::from(old.1))
            .zip((u128::from(old.1)*u128::from(next.1)).checked_mul(2));
        let probe=if let Some((n,d))=middle{rational(n,d).ok()}else{None};
        let probe=match probe{
            Some(p)=>p,
            None=>rational(u128::from(old.0)+u128::from(next.0),u128::from(old.1)+u128::from(next.1))?,
        };
        b.reserve(320)?;
        let previous=Clock(time(&probe)?);
        if !(Clock(old)<previous&&previous<Clock(next)){
            return Err("E_INVARIANT: step probe escaped the original adjacent event interval".into());
        }
        required.insert(previous);
        required.insert(Clock(next));
        old=next;
    }
    b.release(event_map_bytes);
    Ok(required)
}

fn sample_clock(native:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let base=base_sample_clock(native,policy,b,c)?;
    let Some(maximum)=policy.get("maximumStepParitySamples")else{return Ok(base);};
    let limit=usize::try_from(maximum.as_u64().filter(|x|*x>0)
        .ok_or("E_SCOPE: positive signed complete-step raster sample grant")?)?;
    // Never silently fix a bad explicit clock when adding stronger probes.
    let mut previous=None;
    for key in &base{
        b.charge(32,c)?;
        let current=Clock(time(key)?);
        if previous.is_some_and(|prior|prior>=current){return Err("E_CLOCK: original parity keys are not ordered".into());}
        previous=Some(current);
    }
    let start=Clock(time(&base[0])?);
    if start!=Clock((0,1))||previous!=Some(Clock(time(&native["timeline"]["duration"])?)){
        return Err("E_CLOCK: original signed samples must already cover origin and duration".into());
    }
    let covered=authored_step_schedule(native,limit,b,c)?;
    b.reserve(u64::try_from(base.len())?.checked_mul(160).ok_or("E_LIMIT: existing parity clock set")?)?;
    let mut ordered=covered;
    for key in base{
        b.charge(64,c)?;
        ordered.insert(Clock(time(&key)?));
    }
    b.reserve(u64::try_from(ordered.len())?.checked_mul(512).ok_or("E_LIMIT: exact complete-step raster comparison clocks")?)?;
    ordered.into_iter().map(|Clock((n,d))|rational(u128::from(n),u128::from(d))).collect()
}

fn clock_shift(clock:&Value,exact:(u64,u64),projected:f32,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if !projected.is_finite(){return Ok(None);}
    if mechanical_glb::exact_conventional_clock(clock,projected,b,c)?{return Ok(Some(0.));}
    let integer=|x:u64|Range::exact(f64::from((x>>32) as u32)).mul(Range::exact(4294967296.))
        .add(Range::exact(f64::from(x as u32)));
    let distance=Range::exact(f64::from(projected)).sub(integer(exact.0).div(integer(exact.1)));
    Ok(distance.defined.then(||distance.low.abs().max(distance.high.abs())))
}

struct SurfaceOwners<'a>(Vec<(u32,u32,&'a str)>);
impl<'a> SurfaceOwners<'a>{
    fn read(count:usize,mut owner:impl FnMut(usize)->Result<(u32,usize,usize,&'a str)>,
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.reserve(u64::try_from(count)?.checked_mul(192).ok_or("E_LIMIT: sampled visible component index")?)?;
        let mut spans=Vec::new();spans.try_reserve_exact(count)?;
        let mut nodes=BTreeMap::new();let mut end=0;
        for i in 0..count{
            let (first,count,node,name)=owner(i)?;
            b.charge(u64::try_from(name.len())?.checked_add(96).ok_or("E_LIMIT: exact foreground component identity")?,c)?;
            if first!=end||count==0||name.is_empty()||nodes.insert(name,node).is_some_and(|prior|prior!=node){
                return Err("E_CAPABILITY: sampled face identity needs unambiguous active named component incidence".into());
            }
            end=first.checked_add(u32::try_from(count)?).ok_or("E_LIMIT: sampled foreground face range")?;
            spans.push((first,end,name));
        }
        Ok(Self(spans))
    }
    fn name(&self,id:u32,b:&mut Budget,c:&AtomicBool)->Result<&str>{
        b.charge(16+u64::from(usize::BITS-self.0.len().leading_zeros())*8,c)?;
        let i=self.0.partition_point(|(start,_,_)|*start<=id);
        let (_,end,name)=self.0.get(i.checked_sub(1).ok_or("E_BINDING: rendered foreground lacks active face incidence")?)
            .ok_or("E_BINDING: rendered foreground lacks active face incidence")?;
        if id>=*end{return Err("E_BINDING: rendered foreground identifies a face outside its active owner".into());}
        Ok(name)
    }
}
fn compare(first:&SceneRaster,rgba:&[u8],depth:&[f32],ids:&[u32],opacity:&[u8],profile:&Limits,owners:Option<(&SurfaceOwners<'_>,&SurfaceOwners<'_>)>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let n=profile.width as usize*profile.height as usize;
    if first.width!=profile.width||first.height!=profile.height||
        [depth.len(),ids.len(),opacity.len(),first.depth.len(),first.face_ids.len(),first.front_fragment_opacity.len()].into_iter().any(|count|count!=n)
        ||rgba.len()!=n*4||first.rgba.len()!=n*4{
        return Err("E_INTEGRITY: actual independently reopened raster extent".into());
    }
    let(mut coverage_mismatch,mut jointly_visible,mut color,mut metric)=(0usize,0usize,0u8,0.0f64);
    let(mut first_disagreement,mut component_mismatch,mut front_opacity_error)=(None,0usize,0u8);
    for i in 0..n{
        if i%1024==0{b.charge(u64::try_from((n-i).min(1024))?.checked_mul(24).ok_or("E_LIMIT: bounded raster comparison work")?,c)?;}
        let a=first.face_ids[i]!=u32::MAX;let z=ids[i]!=u32::MAX;
        if first.depth[i].is_finite()!=a||depth[i].is_finite()!=z||
            (first.front_fragment_opacity[i]!=0)!=a||(opacity[i]!=0)!=z{
            return Err("E_BINDING: reopened surface coverage and metric depth disagree".into());
        }
        if a!=z{coverage_mismatch+=1;}
        let mut owner_mismatch=false;
        let delta_opacity=if a&&z{first.front_fragment_opacity[i].abs_diff(opacity[i])}else{0};
        front_opacity_error=front_opacity_error.max(delta_opacity);
        if a&&z{
            jointly_visible+=1;
            if let Some((original,decoded))=owners{
                let p=original.name(first.face_ids[i],b,c)?;let q=decoded.name(ids[i],b,c)?;
                b.charge(u64::try_from(p.len().min(q.len()))?+8,c)?;
                owner_mismatch=p!=q;
                component_mismatch+=usize::from(owner_mismatch);
            }
        }
        let channel=first.rgba[i*4..i*4+4].iter().zip(&rgba[i*4..i*4+4]).map(|(&p,&q)|p.abs_diff(q)).max().unwrap_or(0);
        let displacement=if a&&z{(f64::from(first.depth[i])-f64::from(depth[i])).abs()}else{0.};
        color=color.max(channel);metric=metric.max(displacement);
        if first_disagreement.is_none()&&(a!=z||owner_mismatch||channel>profile.maximum_color||displacement>profile.maximum_depth||
            profile.maximum_front_opacity.is_some_and(|limit|delta_opacity>limit)){
            first_disagreement=Some([i%profile.width as usize,i/profile.width as usize]);
        }
    }
    let matched=jointly_visible>=profile.minimum_foreground&&coverage_mismatch<=profile.maximum_mismatch
        &&component_mismatch==0&&color<=profile.maximum_color&&metric<=profile.maximum_depth
        &&profile.maximum_front_opacity.is_none_or(|limit|front_opacity_error<=limit);
    Ok(json!({"matched":matched,"jointForegroundPixels":jointly_visible,"coverageMismatchPixels":coverage_mismatch,
        "foregroundComponentMismatchPixels":owners.map(|_|component_mismatch),
        "maximumFrontFragmentOpacityError8Bit":front_opacity_error,"maximumRgbaChannelError8Bit":color,"maximumForegroundDepthDisplacementMetres":metric,"firstDisagreeingPixel":first_disagreement}))
}

fn pair_frames(reference:&SceneRaster,reopened:&crate::scene_asset::NativeRendered,profile:&Limits,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let mut owners=None;
        if profile.require_component{
            let original=reference.metadata["faces"].as_array().ok_or("E_BINDING: actual native raster face catalog")?;
            let first=SurfaceOwners::read(original.len(),|i|{
                let row=&original[i];
                let integer=|key:&str|row[key].as_u64().ok_or("E_BINDING: actual native raster face range");
                Ok((u32::try_from(integer("first")?)?,usize::try_from(integer("count")?)?,
                    usize::try_from(integer("node")?)?,row["component"].as_str().ok_or("E_BINDING: actual rendered native component name")?))
            },b,c)?;
            let second=SurfaceOwners::read(reopened.rendered_surface_count(),|i|reopened.rendered_surface(i)
                .ok_or_else(||"E_BINDING: actual reopened raster face range".into()),b,c)?;
            owners=Some((first,second));
        }
        compare(reference,reopened.rgba(),reopened.depth(),reopened.face_ids(),reopened.front_fragment_opacity(),profile,
            owners.as_ref().map(|(a,z)|(a,z)),b,c)
    })
}
pub(super) fn observe(native:&Value,bytes:&[u8],policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let profile=Limits::from(policy)?;
    let cameras=&native["explicitNativeViewCamera"];
    let light=&native["explicitNativeViewLighting"];
    let dimension=|k:&str|cameras[k].as_u64().filter(|n|*n>0&&*n<=u64::from(u32::MAX));
    let valid_aspect=dimension("width").zip(dimension("height")).is_some_and(|(w,h)|w*u64::from(profile.height)==h*u64::from(profile.width));
    let zero=|lane:&Value|lane.as_array().is_some_and(|v|v.len()==3&&v.iter().all(|n|n.as_f64()==Some(0.)));
    if !valid_aspect||!cameras["camera"].is_object()||!cameras["background"].is_array()||!light["directionalShadow"].is_null()||
        !zero(&light["ambient"])||!light.get("hemisphere").is_none_or(zero)||light["toneMap"]!="linear"||
        light["exposure"].as_f64()!=Some(1.)||light["directional"].as_array().is_none_or(Vec::is_empty){
        return Ok(json!({"state":"not-portable-under-signed-sample-parity",
            "reason":"needs same-aspect authored camera, shared background and portable-only directional lighting",
            "requiredForAlternate":profile.require_all}));
    }
    let samples=match b.with_live_scope(|b|sample_clock(native,policy,b,c)){
        Ok(samples)=>samples,
        Err(error) if error.to_string().starts_with("E_CAPABILITY:")=>return Ok(json!({
            "state":"sampled-raster-parity-unavailable-under-current-source-domain",
            "reason":error.to_string(),"requiredForAlternate":profile.require_all})),
        Err(error)=>return Err(error),
    };
    let sampled_clock_bytes=samples.iter().try_fold(u64::try_from(samples.capacity())?
        .checked_mul(std::mem::size_of::<Value>()as u64).ok_or("E_LIMIT: retained parity clock slots")?,|total,key|->Result<u64>{
        b.charge(8,c)?;
        total.checked_add(crate::native_program::value_bytes(key,b.max_bytes.saturating_sub(b.live_bytes),0)?)
            .ok_or_else(||"E_LIMIT: retained exact parity clock payload".into())
    })?;
    b.reserve(sampled_clock_bytes)?;
    let duration=time(&native["timeline"]["duration"])?;
    let start=time(&samples[0])?;let last=time(&samples[samples.len()-1])?;
    if start!=(0,1)||last!=duration{return Err("E_CLOCK: signed native comparison samples must include exact origin and duration".into());}
    let comparison=b.with_live_scope(|b|->Result<_>{
        let mut camera_check=policy.get("productionCameraObservation").map(|raw|camera_observation::Observation::read(raw,b,c)).transpose()?;
        if camera_check.is_some()&&cameras["dolly"].is_null(){
            return Err("E_EVIDENCE: signed moving production camera check needs the actual authored camera track".into());
        }
        let compositing=policy.get("appearanceCompositingObservation").map(|raw|appearance::Observation::read(raw,&profile)).transpose()?;
        let anchors=policy.get("appearanceSurfaceObservation")
            .map(|raw|b.with_live_scope(|b|anchors::Observation::read(raw,&profile,b,c))).transpose()?;
        let anchor_bytes=anchors.as_ref().map_or(0,anchors::Observation::count).checked_mul(64*1024)
            .ok_or("E_LIMIT: retained source and reopened surface anchor receipts per pose")?;
        let ordinary_receipt_bytes=match (camera_check.is_some(),compositing.is_some()){(true,true)=>12288,(true,false)=>8192,(false,true)=>6144,(false,false)=>1024};
        let receipt_bytes=u64::try_from(anchor_bytes)?.checked_add(ordinary_receipt_bytes)
            .ok_or("E_LIMIT: retained complete signed appearance receipt")?;
        let bracket_bytes=u64::try_from(anchors.as_ref().map_or(0,anchors::Observation::brackets))?
            .checked_mul(4096).ok_or("E_LIMIT: retained cover/reveal bracket receipts")?;
        b.reserve(u64::try_from(samples.len())?.checked_mul(receipt_bytes).and_then(|n|n.checked_add(bracket_bytes))
            .ok_or("E_LIMIT: retained parity comparison receipts")?)?;
        let raw=u64::try_from(bytes.len())?;
        b.reserve(raw)?;
        let pool=u64::try_from(profile.budget.decoded_bytes)?.min(b.max_bytes.saturating_sub(b.live_bytes));
        let area=u64::from(profile.width)*u64::from(profile.height);
        let appearance_bytes=if compositing.is_some(){appearance::Observation::scratch(&profile)?}else{0};
        let scratch=area.checked_mul(16).and_then(|n|n.checked_add(16384)).and_then(|n|n.checked_add(appearance_bytes))
            .ok_or("E_LIMIT: held native comparison raster and receipt scratch")?;
        let half=pool.checked_sub(scratch).ok_or("E_RESOURCE_EXHAUSTED: simultaneous parity surfaces and receipts")?/2;
        if half==0{return Err("E_RESOURCE_EXHAUSTED: both main and reopened scene workspace".into());}
        b.reserve(pool)?;
        let refined=|b:&Budget|->Result<RenderBudget>{
            let mut out=profile.budget.clone();out.decoded_bytes=usize::try_from(half)?;
            out.fragment_work=out.fragment_work.min(b.max_work.saturating_sub(b.work));Ok(out)
        };
        let prepare=Cell::new(0);
        let asset=NativeAsset::load_observed(bytes,&Value::Null,json!({"source":"independently reopened conventional animation bytes"}),&refined(b)?,c,&prepare);
        b.charge(prepare.get(),c)?;let asset=asset?;
        if !asset.describe()["portableProductionCamera"].is_object()||!asset.describe()["portableDirectionalLighting"].is_object(){
            return Ok(json!({"state":"conventional-camera-or-lighting-reopen-missing","requiredForAlternate":profile.require_all}));
        }
        let mut records=Vec::new();records.try_reserve_exact(samples.len())?;
        let mut all=true;let mut previous=None;let mut previous_projected=None;
        for clock in &samples{
            b.charge(256,c)?;
            let exact=time(clock)?;
            if previous.is_some_and(|a|!lt(a,exact)){return Err("E_CLOCK: strictly ordered authored raster comparison clocks".into());}
            previous=Some(exact);
            let seconds=exact.0 as f64/exact.1 as f64;
            let projected=seconds as f32;
            if previous_projected.is_some_and(|prior|prior>=projected){
                return Ok(json!({"state":"distinct-native-comparison-clocks-collapse-in-portable-presentation",
                    "exactSourceSample":clock,"requiredForAlternate":profile.require_all}));
            }
            previous_projected=Some(projected);
            let displacement=clock_shift(clock,exact,projected,b,c)?;
            if displacement.is_none_or(|value|value>profile.maximum_clock_shift){
                return Ok(json!({"state":"conventional-clock-exceeds-signed-comparison-bound","exactSourceSample":clock,
                    "actualClockDisplacementUpperSeconds":displacement,"requiredForAlternate":profile.require_all}));
            }
            let render_pose=|background:&Value,include_anchors:bool,b:&mut Budget|->Result<(SceneRaster,crate::scene_asset::NativeRendered)>{
                let mut view=json!({"camera":cameras["camera"],"cameraDolly":cameras["dolly"],
                    "cameraSourceTime":clock,"lighting":light,"background":background,"animation":0,"loopAnimation":false,"time":seconds});
                if include_anchors{
                    if let Some(selected)=&anchors{
                        let bytes=crate::native_program::value_bytes(selected.points(),u64::try_from(anchor_bytes)?,0)?;
                        b.charge(bytes.div_ceil(8)+1,c)?;
                        view["nativeSurfacePointProbes"]=selected.points().clone();
                        view["includeActualMaterialCoordinates"]=json!(true);
                    }
                }
                let mut work=0;
                let reference=crate::scene_asset::rasterize_native_scene_observed(native,&view,profile.width,profile.height,&refined(b)?,
                    &|_,_,_|Err("E_DEPENDENCY: scene parity needs already admitted inline original texture bytes".into()),c,&mut work);
                b.charge(work,c)?;let reference=reference?;
                let conventional_settings=NativeView::from_value(&json!({"time":projected,"animation":0,"loopAnimation":false,"background":background}))?;
                let mut work=0;
                let reopened=asset.render_observed(profile.width,profile.height,&conventional_settings,&refined(b)?,c,512,&mut work);
                b.charge(work,c)?;Ok((reference,reopened?))
            };
            let (reference,reopened)=render_pose(&cameras["background"],true,b)?;
            let actual_view=reopened.view();
            if !actual_view["camera"].is_object()||actual_view["lightingAuthority"]!="viewer-override"
                ||actual_view["lighting"]["directional"].as_array().is_none_or(Vec::is_empty){
                return Err("E_BINDING: reopened raster did not actually select its portable authored camera and lights".into());
            }
            let mut receipt=pair_frames(&reference,&reopened,&profile,b,c)?;
            if let Some(observer)=&mut camera_check{
                if reference.metadata["cameraDollyObservation"]["state"]!="exact-authored-clock-camera-transform-sampled"||
                    asset.describe()["portableProductionCamera"]["cameraDolly"].is_null(){
                    return Err("E_EVIDENCE: both renderers must actually sample their authored and reopened camera tracks".into());
                }
                let camera=observer.compare(&reference.metadata["view"]["camera"],&actual_view["camera"],&profile,b,c)?;
                receipt["matched"]=json!(receipt["matched"]==true&&camera["matched"]==true);
                receipt["productionCameraObservation"]=camera;
            }
            if let Some(observer)=&anchors{
                let mut meter=Budget::new(u64::try_from(anchor_bytes)?,b.max_work.saturating_sub(b.work));
                let measured=observer.observe(&reference,&reopened,&profile,&mut meter,c);
                b.charge(meter.work,c)?;let measured=measured?;
                receipt["matched"]=json!(receipt["matched"]==true&&measured["matched"]==true);
                receipt["appearanceSurfaceObservation"]=measured;
            }
            if compositing.is_some()||anchors.is_some(){
                receipt["actualOriginalRasterSourceDigest"]=reference.metadata["source"].clone();
            }
            drop(reference);drop(reopened);
            if let Some(observer)=&compositing{
                let appearance=observer.observe(&profile,|backdrop,b|render_pose(&json!(backdrop),false,b),b,c)?;
                receipt["matched"]=json!(receipt["matched"]==true&&appearance["matched"]==true);
                receipt["appearanceCompositingObservation"]=appearance;
            }
            all&=receipt["matched"]==true;
            receipt["sourceClock"]=clock.clone();receipt["reopenedClockSecondsBinary32"]=json!(projected);
            receipt["clockDisplacementUpperSeconds"]=json!(displacement);records.push(receipt);
        }
        let camera_span=if let Some(camera)=&camera_check{
            camera.continuous(cameras,&asset.describe()["portableProductionCamera"],&profile,b,c)?
        }else{Value::Null};
        if !camera_span.is_null(){all&=camera_span["matched"]==true;}
        let persistent_anchors=anchors.as_ref().map(|observer|observer.persistent_draws(&records,b,c)).transpose()?;
        if let Some(persisted)=persistent_anchors{all&=persisted;}
        let visibility_brackets=if let Some(observer)=&anchors{observer.verify_brackets(&records,b,c)?}else{Value::Null};
        if !visibility_brackets.is_null(){all&=visibility_brackets["matched"]==true;}
        let camera_result=camera_check.as_ref().map(camera_observation::Observation::motion);
        if let Some((matched,_))=camera_result{all&=matched;}
        let mut report=json!({"state":if all{"sampled-native-and-reopened-conventional-raster-parity"}else{"observed-conventional-raster-disagreement"},
            "width":profile.width,"height":profile.height,"samples":records,"requiredForAlternate":profile.require_all,
            "actualOriginalCameraAndLightsReopened":true,"foregroundNamedComponentAgreementRequired":profile.require_component,"sharedInspectionBackground":cameras["background"],
            "allAuthoredStepBoundariesAndPrecedingCellsSampled":policy.get("maximumStepParitySamples").is_some(),
            "scope":"same owned raster comparison of independently decoded GLB and original native scene at signed source samples with independently bounded presentation clock displacement",
            "crossViewerEquivalence":false,"continuousPixelEquivalence":false,"shadowOrIlluminationEquivalence":false});
        if let Some((matched,motion))=camera_result{
            report["productionCameraCalibrationObservation"]=json!({"motionMatched":matched,
                "maximumJointCalibrationPointMotionPixels":motion,
                "scope":"independent metric calibration of the effective production cameras at the signed sample clocks"});
        }
        if !camera_span.is_null(){report["productionCameraContinuousProjection"]=camera_span;}
        if compositing.is_some(){
            report["actualBackdropCompositingObserved"]=json!(true);
            report["continuousCompositingEquivalence"]=json!(false);
        }
        if anchors.is_some(){
            report["actualPosedSurfaceAnchorsObserved"]=json!(true);
            report["sameReopenedSurfaceDrawsAcrossSamples"]=json!(persistent_anchors);
        }
        if !visibility_brackets.is_null(){report["surfaceVisibilityTransitions"]=visibility_brackets;}
        if compositing.is_some()||anchors.is_some(){
            report["actualPortableSha256"]=asset.describe()["binary"]["sha256"].clone();
        }
        Ok(report)
    });
    let comparison=match comparison{
        Ok(value)=>value,
        Err(error)=>{
            let detail=error.to_string();
            if ["E_DEPENDENCY:","E_CAPABILITY:","E_UNSUPPORTED:","E_UNAVAILABLE:"].iter().any(|prefix|detail.starts_with(*prefix)){
                json!({"state":"sampled-raster-parity-unavailable-under-current-source-domain",
                    "reason":detail,"requiredForAlternate":profile.require_all})
            }else{return Err(error);}
        }
    };
    let retained=crate::native_program::value_bytes(&comparison,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;Ok(comparison)
}

#[cfg(test)]
mod future_raster_parity_source{
    use super::*;
    #[test]
    fn identical_composited_rgba_cannot_hide_actual_front_opacity_change(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let mut policy=json!({"schema":"asterion.native-conventional-scene-sample-parity/1","width":8,"height":8,
            "maximumChannelError8Bit":0,"maximumDepthDisplacementMetres":0.,"maximumCoverageMismatchPixels":0,
            "minimumJointForegroundPixels":1,"requireParityForAlternate":true,"maximumVisibleFragmentOpacityError8Bit":0});
        let mut rgba=vec![0u8;256];rgba[3]=255;
        let mut depth=vec![f32::INFINITY;64];depth[0]=1.;
        let mut ids=vec![u32::MAX;64];ids[0]=0;
        let mut front=vec![0u8;64];front[0]=255;
        let raster=SceneRaster{width:8,height:8,rgba:rgba.clone(),depth:depth.clone(),face_ids:ids.clone(),
            front_fragment_opacity:front.clone(),metadata:Value::Null,work:0};
        front[0]=128;
        let mismatch=compare(&raster,&rgba,&depth,&ids,&front,&Limits::from(&policy).unwrap(),None,&mut b,&c).unwrap();
        assert_eq!(mismatch["maximumRgbaChannelError8Bit"],0);
        assert_eq!(mismatch["maximumFrontFragmentOpacityError8Bit"],127);
        assert_eq!(mismatch["matched"],false);
        policy.as_object_mut().unwrap().remove("maximumVisibleFragmentOpacityError8Bit");
        assert_eq!(compare(&raster,&rgba,&depth,&ids,&front,&Limits::from(&policy).unwrap(),None,&mut b,&c).unwrap()["matched"],true);
    }

    #[test]
    fn automatic_sample_clock_retains_endpoints_and_quantifies_nonbinary_source_ticks(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let t=|n,d|json!({"numerator":n,"denominator":d});
        let duration=t(1,5);
        let native=json!({"timeline":{"times":[t(0,1),t(1,30),t(1,20),t(7,60),duration],"duration":duration}});
        let selected=sample_clock(&native,&json!({"automaticSampleCount":5}),&mut b,&c).unwrap();
        assert_eq!(selected.first(),Some(&t(0,1)));assert_eq!(selected.last(),Some(&duration));
        assert!(selected.windows(2).all(|v|lt(time(&v[0]).unwrap(),time(&v[1]).unwrap())));
        assert!(selected.contains(&t(1,20)));
        let shift=clock_shift(&duration,(1,5),0.2f32,&mut b,&c).unwrap().unwrap();
        assert!(shift>0.&&shift<1e-7);
        assert_eq!(clock_shift(&t(1,2),(1,2),0.5f32,&mut b,&c).unwrap(),Some(0.));
    }

    #[test]
    fn complete_step_side_sampling_unions_distinct_authored_clocks_or_reports_insufficient_grant(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let t=|n,d|json!({"numerator":n,"denominator":d});
        let native=json!({"timeline":{"times":[t(0,1),t(1,1)],"duration":t(1,1),
            "channels":[{"interpolation":"STEP","times":[t(0,1),t(1,2),t(1,1)]}],
            "cloth":[{"interpolation":"STEP"}]},
            "explicitNativeViewCamera":{"dolly":{"interpolation":"step","times":[t(0,1),t(1,4),t(1,1)]}},
            "explicitNativeViewLighting":{"directional":[{"radianceTrack":{"interpolation":"step",
                "times":[t(0,1),t(1,2),t(1,1)]}}]}});
        let policy=json!({"samples":[t(0,1),t(7,8),t(1,1)],"maximumStepParitySamples":6});
        let selected=sample_clock(&native,&policy,&mut b,&c).unwrap();
        assert_eq!(selected,vec![t(0,1),t(1,8),t(1,4),t(3,8),t(1,2),t(3,4),t(7,8),t(1,1)]);
        let mut depleted=policy;
        depleted["maximumStepParitySamples"]=json!(5);
        assert!(sample_clock(&native,&depleted,&mut b,&c).unwrap_err().to_string().contains("both sides of every authored step"));
    }

    #[test]
    fn independently_reopened_render_binds_visible_depth_and_shading_at_source_interior_clock(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let a=json!({"numerator":0,"denominator":1});let m=json!({"numerator":1,"denominator":2});let z=json!({"numerator":1,"denominator":1});
        let bindings=(0..3).flat_map(|vertex|(0..3).map(move |axis|
            json!({"kind":"component","id":"panel","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>();
        let source=json!({
            "components":[{"id":"panel","vertices":[[-1.,-1.,0.],[1.,-1.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
                "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":0}],
            "joints":[],"matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind","componentCoordinates":"bind-world",
            "materials":[{"id":"solid","base_color":[0.2,0.6,0.4,1.],"metallic":0.,"roughness":0.8}],
            "explicitNativeViewLighting":{"ambient":[0.,0.,0.],"exposure":1.,"toneMap":"linear",
                "directional":[{"direction":[0.,0.,1.],"radiance":[1.,1.,1.]}]},
            "explicitNativeViewCamera":{"width":32,"height":32,"background":[0,0,0,0],
                "camera":{"projection":"perspective","position":[0.,0.,3.],"target":[0.,0.,0.],"up":[0.,1.,0.],
                    "near":0.01,"far":10.,"verticalFovDegrees":55.}},
            "timeline":{"units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},
                "channels":[],"cloth":[],"times":[a,z],"duration":z,"coordinatePath":{
                "schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"linear","bindings":bindings,
                "states":[{"coordinates":[-1,-1,0,1,-1,0,0,1,0],"velocity":[0,0,0,0,0,0,0,0,0]},
                    {"coordinates":[-1,-1,0.125,1,-1,0.125,0,1,0.125],"velocity":[0,0,0,0,0,0,0,0,0]}],
                "segments":[{"startTime":0.,"dt":1.,"sourceClock":{"start":a,"end":z,"units":"s"}}]
            }}});
        let policy=json!({"schema":"asterion.native-conventional-scene-sample-parity/1","width":32,"height":32,
            "maximumChannelError8Bit":3,"maximumDepthDisplacementMetres":0.0001,"maximumCoverageMismatchPixels":0,
            "minimumJointForegroundPixels":16,"requireParityForAlternate":true,"requireForegroundComponentAgreement":true,"maximumVisibleFragmentOpacityError8Bit":0,"samples":[a,m,z],
            "renderBudget":{"decodedBytes":67108864,"fragmentWork":50000000}});
        let mut failure_grant=Budget::new(1<<29,1<<31);failure_grant.reserve(4096).unwrap();
        let rejected=super::super::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"scene",
            "optionalMechanicalExport":true,"conventionalSampleParity":{"schema":"invalid-source-policy"}}),
            &json!({"scene":source}),&mut failure_grant,&c);
        assert!(rejected.is_err());assert_eq!(failure_grant.live_bytes,4096);assert!(failure_grant.work>0);
        let (portable,_)=super::super::glb(&source,&mut b,&c).unwrap();
        let report=observe(&source,&portable,&policy,&mut b,&c).unwrap();
        assert_eq!(report["state"],"sampled-native-and-reopened-conventional-raster-parity");
        assert_eq!(report["samples"][1]["sourceClock"],m);
        assert_eq!(report["crossViewerEquivalence"],false);
        assert_eq!(report["samples"][1]["foregroundComponentMismatchPixels"],0);
        let mut substituted=source.clone();
        substituted["components"][0]["id"]=json!("anonymous-replacement");
        for binding in substituted["timeline"]["coordinatePath"]["bindings"].as_array_mut().unwrap(){
            binding["id"]=json!("anonymous-replacement");
        }
        let (substituted_bytes,_)=super::super::glb(&substituted,&mut b,&c).unwrap();
        let mismatched_ownership=observe(&source,&substituted_bytes,&policy,&mut b,&c).unwrap();
        assert_eq!(mismatched_ownership["state"],"observed-conventional-raster-disagreement");
        assert_eq!(mismatched_ownership["samples"][1]["coverageMismatchPixels"],0);
        assert_eq!(mismatched_ownership["samples"][1]["maximumRgbaChannelError8Bit"],0);
        assert!(mismatched_ownership["samples"][1]["foregroundComponentMismatchPixels"].as_u64().unwrap()>0);
        let mut stepped=source.clone();
        stepped["explicitNativeViewCamera"]["dolly"]=json!({"schema":"asterion.native-fixed-basis-camera-dolly/1",
            "times":[a,z],"positions":[[0.,0.,3.],[0.125,0.,3.]],"interpolation":"step"});
        let mut step_policy=policy.clone();
        step_policy["samples"][1]=json!({"numerator":1,"denominator":4});
        step_policy["maximumStepParitySamples"]=json!(2);
        let (stepped_bytes,_)=super::super::glb(&stepped,&mut b,&c).unwrap();
        let stepped_observation=observe(&stepped,&stepped_bytes,&step_policy,&mut b,&c).unwrap();
        assert_eq!(stepped_observation["allAuthoredStepBoundariesAndPrecedingCellsSampled"],true);
        assert_eq!(stepped_observation["samples"][2]["sourceClock"],m);
        assert_eq!(stepped_observation["state"],"sampled-native-and-reopened-conventional-raster-parity");
        // Observe actual changing position, quaternion orientation and lens
        // through separate authored and binary GLB sampling paths. The
        // calibration anchors are independent fixed world-space references.
        let mut moving=source.clone();
        let delta=f64::from(0.043619387f32);let w=f64::from(0.99904823f32);
        moving["explicitNativeViewCamera"]["dolly"]=json!({"schema":"asterion.native-camera-transform-track/1",
            "times":[a,z],"positions":[[0.,0.,3.],[0.25,0.,3.]],"orientations":[[0.,0.,0.,1.],[0.,0.,delta,w]],
            "verticalFovDegrees":[55.,60.],"interpolation":"linear"});
        let mut camera_policy=policy.clone();
        camera_policy["productionCameraObservation"]=json!({"schema":"asterion.production-camera-projection-observation/1",
            "worldCalibrationPointsMetres":[[-0.5,-0.5,0.],[0.5,-0.5,0.],[0.,0.5,0.],[0.25,0.25,0.25],[0.,0.,3.01]],
            "maximumEyeDisplacementMetres":0.00001,"maximumAxisChordError":0.00001,"maximumClipPlaneDisplacementMetres":0.00001,
            "maximumVerticalFieldErrorDegrees":0.0001,"maximumOrthographicHeightDisplacementMetres":0.00001,
            "maximumAnchorDisplacementPixels":0.001,"maximumAnchorDepthDisplacementMetres":0.00001,
            "minimumObservedMotionPixels":0.25,"minimumJointVisibleAnchorPoints":4});
        let (moved_bytes,_)=super::super::glb(&moving,&mut b,&c).unwrap();
        let moving_checked=observe(&moving,&moved_bytes,&camera_policy,&mut b,&c).unwrap();
        assert_eq!(moving_checked["state"],"sampled-native-and-reopened-conventional-raster-parity");
        assert_eq!(moving_checked["productionCameraCalibrationObservation"]["motionMatched"],true);
        assert_eq!(moving_checked["samples"][1]["productionCameraObservation"]["sourceEffectiveCamera"]["verticalFovDegrees"],57.5);
        assert_eq!(moving_checked["samples"][1]["productionCameraObservation"]["jointVisibleCalibrationPoints"],4);
        let mut affine=moving.clone();
        let track=affine["explicitNativeViewCamera"]["dolly"].as_object_mut().unwrap();
        track.remove("orientations");
        track.insert("schema".into(),json!("asterion.native-fixed-basis-camera-dolly/1"));
        let mut interval_policy=camera_policy.clone();
        interval_policy["productionCameraObservation"]["maximumContinuousIntervalChecks"]=json!(32);
        let (affine_bytes,_)=super::super::glb(&affine,&mut b,&c).unwrap();
        let interval=observe(&affine,&affine_bytes,&interval_policy,&mut b,&c).unwrap();
        assert_eq!(interval["state"],"sampled-native-and-reopened-conventional-raster-parity");
        let span=&interval["productionCameraContinuousProjection"];
        assert_eq!(span["state"],"certified-continuous-affine-camera-projection");
        assert_eq!(span["sameVisibleCalibrationAnchorOrdinalsThroughout"],json!([0,1,2,3]));
        assert_eq!(span["continuousRasterEquivalence"],false);
        let rotation=observe(&moving,&moved_bytes,&interval_policy,&mut b,&c).unwrap();
        assert_eq!(rotation["state"],"sampled-native-and-reopened-conventional-raster-parity");
        let curved=&rotation["productionCameraContinuousProjection"];
        assert_eq!(curved["state"],"certified-continuous-shared-rotation-camera-projection");
        assert_eq!(curved["directedShortestArcCells"],1);
        assert_eq!(curved["sameVisibleCalibrationAnchorOrdinalsThroughout"],json!([0,1,2,3]));
        assert_eq!(curved["continuousRasterEquivalence"],false);

        // A genuine standard camera rotation makes an unsampled excursion
        // out of the calibration volume. Identical native and reopened
        // sampled pixels must not substitute for the whole-span witness.
        let mut excursion=moving.clone();
        let diagonal=f64::from(std::f32::consts::FRAC_1_SQRT_2);
        excursion["explicitNativeViewCamera"]["dolly"]=json!({"schema":"asterion.native-camera-transform-track/1",
            "times":[a,{"numerator":1,"denominator":4},m,z],
            "positions":[[0.,0.,3.],[0.0625,0.,3.],[0.125,0.,3.],[0.25,0.,3.]],
            "orientations":[[0.,0.,0.,1.],[0.,diagonal,0.,diagonal],[0.,0.,0.,1.],[0.,0.,delta,w]],
            "verticalFovDegrees":[55.,56.25,57.5,60.],"interpolation":"linear"});
        let (excursion_bytes,_)=super::super::glb(&excursion,&mut b,&c).unwrap();
        let discrete=observe(&excursion,&excursion_bytes,&camera_policy,&mut b,&c).unwrap();
        assert_eq!(discrete["state"],"sampled-native-and-reopened-conventional-raster-parity");
        let bounded=observe(&excursion,&excursion_bytes,&interval_policy,&mut b,&c).unwrap();
        assert_eq!(bounded["state"],"observed-conventional-raster-disagreement");
        assert_eq!(bounded["productionCameraContinuousProjection"]["matched"],false);
        let mut another_camera=moving.clone();
        another_camera["explicitNativeViewCamera"]["camera"]["far"]=json!(10.003);
        let (another_bytes,_)=super::super::glb(&another_camera,&mut b,&c).unwrap();
        let wrong_camera=observe(&moving,&another_bytes,&camera_policy,&mut b,&c).unwrap();
        assert_eq!(wrong_camera["state"],"observed-conventional-raster-disagreement");
        assert_eq!(wrong_camera["samples"][1]["coverageMismatchPixels"],0);
        assert_eq!(wrong_camera["samples"][1]["maximumRgbaChannelError8Bit"],0);
        assert!(wrong_camera["samples"][1]["productionCameraObservation"]["maximumClipPlaneDisplacementMetres"]
            .as_f64().is_some_and(|delta|delta>0.001));
        assert_eq!(wrong_camera["samples"][1]["productionCameraObservation"]["matched"],false);
        camera_policy["productionCameraObservation"]["worldCalibrationPointsMetres"][3][2]=json!(0.);
        let planar=observe(&moving,&moved_bytes,&camera_policy,&mut b,&c).unwrap();
        assert_eq!(planar["state"],"observed-conventional-raster-disagreement");
        assert_eq!(planar["samples"][0]["productionCameraObservation"]["containsNoncoplanarJointVisibleCalibrationPoints"],false);
        let mut anchored=moving.clone();
        anchored["components"][0]["uv"]=json!([[0.,0.],[1.,0.],[0.5,1.]]);
        anchored["components"][0]["faceLabels"]=json!(["editable-coating"]);
        anchored["materials"][0]["baseTexture"]=json!({"shape":[1,1,4],"values":[220,110,70,255],
            "uvSet":0,"offset":[0.125,0.25],"sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"clamp"}});
        anchored["timeline"]["materialChannels"]=json!({"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
            {"component":"panel","material":0,"property":"base-color-linear-rgb","interpolation":"linear",
                "values":[[0.2,0.6,0.4],[0.5,0.3,0.8]]}]});
        anchored["explicitNativeViewLighting"]["directional"][0]["radianceTrack"]=json!({
            "schema":"asterion.native-directional-radiance-track/1","times":[a,z],
            "radiances":[[1.,1.,1.],[0.5,0.5,0.5]],"interpolation":"linear"});
        let mut anchor_policy=policy.clone();
        anchor_policy["appearanceSurfaceObservation"]=json!({"schema":"asterion.native-conventional-semantic-surface-parity/1",
            "points":[{"schema":"asterion.native-semantic-surface-raster-probe/1","id":"panel-interior-coating",
                "component":"panel","role":"editable-coating","triangle":0,"barycentric":[0.2,0.3,0.5],"maximumPixelDepthErrorMetres":0.0001}],
            "minimumJointVisibleAnchorPoints":1,"maximumUnresolvedAnchorPoints":0,"maximumWorldDisplacementMetres":0.0001,
            "maximumTextureCoordinateError":0.0001,"maximumMaterialFactorError":0.0001,"maximumProjectedAnchorErrorPixels":0.});
        let (anchored_bytes,_)=super::super::glb(&anchored,&mut b,&c).unwrap();
        let observed_surface=observe(&anchored,&anchored_bytes,&anchor_policy,&mut b,&c).unwrap();
        assert_eq!(observed_surface["state"],"sampled-native-and-reopened-conventional-raster-parity");
        assert_eq!(observed_surface["actualPosedSurfaceAnchorsObserved"],true);
        let sample=&observed_surface["samples"][1]["appearanceSurfaceObservation"];
        assert_eq!(sample["jointObservedAnchorFragments"],1);
        assert!(sample["anchors"][0]["reopened"]["actualEvaluatedSamplerCoordinates"]["baseColor"].is_object());
        assert_ne!(observed_surface["samples"][0]["appearanceSurfaceObservation"]["anchors"][0]["reopened"]["actualEvaluatedMaterialFactors"],
            observed_surface["samples"][2]["appearanceSurfaceObservation"]["anchors"][0]["reopened"]["actualEvaluatedMaterialFactors"]);
        // This texture is deliberately uniform: a swapped chart changes the
        // true edit-coordinate correspondence without changing RGBA pixels.
        let mut wrong_uv=anchored.clone();
        wrong_uv["components"][0]["uv"][2][0]=json!(0.75);
        let (wrong_uv_bytes,_)=super::super::glb(&wrong_uv,&mut b,&c).unwrap();
        let wrong=observe(&anchored,&wrong_uv_bytes,&anchor_policy,&mut b,&c).unwrap();
        assert_eq!(wrong["state"],"observed-conventional-raster-disagreement");
        assert_eq!(wrong["samples"][1]["maximumRgbaChannelError8Bit"],0);
        let discrepancy=&wrong["samples"][1]["appearanceSurfaceObservation"]["anchors"][0];
        assert!(!discrepancy["matched"].as_bool().unwrap());
        assert!(discrepancy["transformedSamplerCoordinateError"].as_f64().unwrap()>0.1);
        // Conventional round-tripping can reindex vertex and primitive
        // arrays without changing any posed triangle or texture operation.
        let mut reindexed=anchored.clone();
        let panel=&mut reindexed["components"][0];
        for field in ["vertices","normals","uv"]{panel[field].as_array_mut().unwrap().swap(0,1);}
        panel["triangles"][0]=json!([1,0,2]);
        for binding in reindexed["timeline"]["coordinatePath"]["bindings"].as_array_mut().unwrap(){
            let v=binding["vertex"].as_u64().unwrap();
            if v<2{binding["vertex"]=json!(1-v);}
        }
        let(reindexed_bytes,_)=super::super::glb(&reindexed,&mut b,&c).unwrap();
        let strict=observe(&anchored,&reindexed_bytes,&anchor_policy,&mut b,&c).unwrap_err();
        assert!(strict.to_string().contains("omitted the exact oriented material point"));
        let mut geometric=anchor_policy.clone();
        geometric["appearanceSurfaceObservation"]["maximumCoordinateRebindingErrorMetres"]=json!(0.00001);
        let rebound=observe(&anchored,&reindexed_bytes,&geometric,&mut b,&c).unwrap();
        assert_eq!(rebound["state"],"sampled-native-and-reopened-conventional-raster-parity");
        assert_eq!(rebound["sameReopenedSurfaceDrawsAcrossSamples"],true);
        assert_eq!(rebound["samples"][1]["appearanceSurfaceObservation"]["anchors"][0]["reopened"]["correspondenceAuthority"],
            "unique-oriented-posed-world-triangle");
        let mut reveal=anchored.clone();
        let flap=[[-0.375,-0.3125,0.4375],[0.375,-0.3125,0.4375],[0.,0.4375,0.4375]];
        reveal["components"].as_array_mut().unwrap().push(json!({"id":"flap","vertices":flap,"triangles":[[0,1,2]],
            "normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"material":1,"faceLabels":["flap-panel"]}));
        reveal["materials"].as_array_mut().unwrap().push(json!({"id":"flap-matte","base_color":[0.3,0.4,0.7,1.],
            "metallic":0.,"roughness":0.8}));
        let coordinates=&mut reveal["timeline"]["coordinatePath"];
        let selected=coordinates["bindings"].as_array_mut().unwrap();
        selected.extend((0..3).flat_map(|vertex|(0..3).map(move|axis|
            json!({"kind":"component","id":"flap","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))));
        for (frame,state) in coordinates["states"].as_array_mut().unwrap().iter_mut().enumerate(){
            state["coordinates"].as_array_mut().unwrap().extend(flap.into_iter().flat_map(|[x,y,z]|
                [x+frame as f64*0.875,y,z].map(|v|json!(v))));
            state["velocity"].as_array_mut().unwrap().extend((0..9).map(|_|json!(0.)));
        }
        let mut transition_policy=anchor_policy.clone();
        transition_policy["appearanceSurfaceObservation"]["points"].as_array_mut().unwrap().push(json!({
            "schema":"asterion.native-semantic-surface-raster-probe/1","id":"flap-link",
            "component":"flap","role":"flap-panel","triangle":0,"barycentric":[0.3,0.3,0.4],"maximumPixelDepthErrorMetres":0.0001}));
        transition_policy["appearanceSurfaceObservation"]["visibilityTransitionBrackets"]=json!([{
            "targetPointId":"panel-interior-coating","blockerPointId":"flap-link","before":a,"after":m,
            "transition":"reveal","driver":"blocker-world-motion","minimumOperativeChange":0.3}]);
        let(reveal_bytes,_)=super::super::glb(&reveal,&mut b,&c).unwrap();
        let revealed=observe(&reveal,&reveal_bytes,&transition_policy,&mut b,&c).unwrap();
        assert_eq!(revealed["state"],"sampled-native-and-reopened-conventional-raster-parity");
        assert_eq!(revealed["surfaceVisibilityTransitions"]["matched"],true);
        assert_eq!(revealed["surfaceVisibilityTransitions"]["exactTransitionTimeProved"],false);
        assert_eq!(revealed["samples"][0]["appearanceSurfaceObservation"]["jointObservedOpaqueAnchorOcclusions"],1);
        transition_policy["appearanceSurfaceObservation"]["visibilityTransitionBrackets"][0]["minimumOperativeChange"]=json!(0.8);
        let overstated=observe(&reveal,&reveal_bytes,&transition_policy,&mut b,&c).unwrap();
        assert_eq!(overstated["state"],"observed-conventional-raster-disagreement");
        assert_eq!(overstated["surfaceVisibilityTransitions"]["matched"],false);
        assert!(overstated["samples"].as_array().unwrap().iter().all(|sample|sample["matched"]==true));
        let mut translucent=moving.clone();
        let mut rear=translucent["components"][0].clone();
        rear["id"]=json!("rear-pane");rear["material"]=json!(1);
        rear["vertices"]=json!([[-0.6,-0.5,-0.4],[0.6,-0.5,-0.4],[0.,0.6,-0.4]]);
        translucent["components"].as_array_mut().unwrap().push(rear);
        translucent["materials"][0]["gltf"]=json!({"alphaMode":"BLEND"});
        let mut rear_material=translucent["materials"][0].clone();
        rear_material["id"]=json!("rear-glass");
        translucent["materials"].as_array_mut().unwrap().push(rear_material);
        translucent["timeline"]["materialChannels"]=json!({"schema":"asterion.native-material-timeline/1","times":[a,z],"channels":[
            {"component":"panel","material":0,"property":"blend-opacity","interpolation":"linear","values":[[0.35],[0.65]]},
            {"component":"rear-pane","material":1,"property":"blend-opacity","interpolation":"linear","values":[[0.4],[0.6]]}]});
        let mut appearance_policy=policy.clone();
        appearance_policy["appearanceCompositingObservation"]=json!({"schema":"asterion.native-conventional-compositing-observation/1",
            "minimumJointTransmittingForegroundPixels":12,"minimumBackdropTransmission":0.04,"maximumBackdropTransmissionError":0.001});
        let (actual_blended,_)=super::super::glb(&translucent,&mut b,&c).unwrap();
        let report=observe(&translucent,&actual_blended,&appearance_policy,&mut b,&c).unwrap();
        assert_eq!(report["state"],"sampled-native-and-reopened-conventional-raster-parity");
        assert_eq!(report["actualBackdropCompositingObserved"],true);
        let receipt=&report["samples"][1]["appearanceCompositingObservation"];
        assert!(receipt["jointTransmittingForegroundPixels"].as_u64().unwrap()>=12);
        assert!(receipt["originalTwinBackdropSha256"].is_string());
        assert_ne!(receipt["originalTwinBackdropSha256"],receipt["reopenedTwinBackdropSha256"]);

        // Alter only a real rear-pane opacity key. At the overlap the
        // visible component and front-fragment opacity still belong to
        // the untouched pane, but the accumulated backdrop response changes.
        let mut altered_rear=translucent.clone();
        altered_rear["timeline"]["materialChannels"]["channels"][1]["values"][1][0]=json!(0.7);
        let (other_blend,_)=super::super::glb(&altered_rear,&mut b,&c).unwrap();
        let mismatched_rear=observe(&translucent,&other_blend,&appearance_policy,&mut b,&c).unwrap();
        assert_eq!(mismatched_rear["state"],"observed-conventional-raster-disagreement");
        assert_eq!(mismatched_rear["samples"][2]["foregroundComponentMismatchPixels"],0);
        assert!(mismatched_rear["samples"][2]["appearanceCompositingObservation"]["maximumObservedBackdropTransmissionMismatch"]
            .as_f64().unwrap()>0.001);
        assert_eq!(mismatched_rear["samples"][2]["appearanceCompositingObservation"]["matched"],false);
        let mut mismatched=source;
        mismatched["materials"][0]["base_color"]=json!([1.,0.,0.,1.]);
        let report=observe(&mismatched,&portable,&policy,&mut b,&c).unwrap();
        assert_eq!(report["state"],"observed-conventional-raster-disagreement");
    }
}
