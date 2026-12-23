//! Automatic measured-depth workspace. The fitting capture group determines
//! the domain and resolution; held-out originals cannot move the fitting grid.
use super::{admitted_depth_partitions,array,count,digest,finite,inverse,label,mul,norm,original_depth_label,
    positive,real,vector,Point,Policy};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

const TASK_PRESET:&str="asterion.e03-depth-task-preset-source-bank/1";

fn measured(source:&Value)->Result<()>{
    let original=&source["value"];let pin=digest(&source["sha256"])?;
    if source["resourcePin"]["sha256"]!=pin||source["resourcePin"]["revision"].as_str().is_none_or(|v|v.is_empty()||v=="self")||
        original["measurementState"]!="source-asserted-measured"||original["schema"]!="asterion.depth-observations/1"||
        original["depthConvention"]!="projective-denominator"||original["imageOrigin"]!="top-left-pixel-centers"||
        original["lengthUnit"]!="m"||original["calibration"].as_object().is_none_or(|o|o.is_empty())||
        !source["frameRegistration"].is_null()
    {
        return Err("E_EVIDENCE: exact pinned native original depth and calibrated measurement convention".into());
    }
    Ok(())
}

fn guard_row(source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(96,c)?;
    let v=&source["value"];let partition=&v["independentPartition"];
    let pin=&source["resourcePin"];
    for field in ["namespace","revision","object"]{
        if pin[field].as_str().is_none_or(str::is_empty){
            return Err("E_EVIDENCE: exact pinned depth source identity".into());
        }
    }
    let bytes=[&v["sourceGroup"],partition,pin].into_iter().try_fold(1024u64,|size,value|->Result<u64>{
        size.checked_add(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)
            .ok_or_else(||"E_LIMIT: compact original task source proof".into())
    })?;
    b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
    Ok(json!({"sha256":source["sha256"],"resourcePin":pin,"sourceGroup":v["sourceGroup"],
        "independentPartition":partition}))
}

fn auxiliary_segregation(auxiliary:&Value,registry:Option<&serde_json::Map<String,Value>>,primary:&[Value],
    p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let auxiliary=array(auxiliary)?;
    b.with_live_scope(|b|{
        let mut identities=BTreeMap::<String,u8>::new();
        let mut admit=|id:&str,role:u8,b:&mut Budget|->Result<()>{
            b.charge(32,c)?;
            if let Some(previous)=identities.get(id){
                if *previous!=role{return Err("E_EVIDENCE: original scene or calibration captures cross primary, camera-fit or camera-check roles".into());}
            }else{b.reserve(u64::try_from(id.len())?.checked_add(128).ok_or("E_LIMIT: auxiliary exact capture identity")?)?;
                identities.insert(id.to_owned(),role);}
            Ok(())
        };
        for source in primary{
            let part=&source["independentPartition"];
            admit(digest(&source["sha256"])?,0,b)?;
            for id in [&source["sourceGroup"],&part["sourceWork"]].into_iter().chain(array(&part["captureLineage"])?){
                admit(original_depth_label(id,p)?,0,b)?;
            }
        }
        let mut expected=BTreeSet::<(&str,&str,&str,u8)>::new();
        for (sha,plan) in registry.into_iter().flatten(){
            if plan["schema"]=="asterion.depth-rigid-original-feature-registration/1"{
                let worlds=plan["worldDepthOriginals"].as_object().ok_or("E_SCOPE: actual world-depth enrollment")?;
                for (root,source) in worlds{
                    let r=match source["role"].as_str(){Some("fit")=>1,Some("heldout")=>2,
                        _=>return Err("E_SCOPE: actual calibration original role".into())};
                    b.reserve(128)?;expected.insert((sha,root,digest(&source["sha256"])?,r));
                }
            }else{
                for mark in array(&plan["landmarks"])?{
                    let root=original_depth_label(&mark["evidence"],p)?;
                    let capture=plan["worldCaptures"].get(root).ok_or("E_SCOPE: exact signed original landmark capture")?;
                    let r=match mark["role"].as_str(){Some("fit")=>1,Some("heldout")=>2,
                        _=>return Err("E_SCOPE: actual camera landmark original role".into())};
                    b.reserve(128)?;expected.insert((sha,root,digest(&capture["sourceMediaSha256"])?,r));
                }
            }
        }
        let mut actual=BTreeSet::new();let mut unique=BTreeSet::new();
        for source in auxiliary{
            b.charge(64,c)?;
            let depth=digest(&source["depthSha256"])?;let sha=digest(&source["sha256"])?;
            let root=original_depth_label(&source["root"],p)?;
            let r=match source["role"].as_str(){Some("fit")=>1,Some("heldout")=>2,
                _=>return Err("E_SCOPE: reopened original calibration role".into())};
            let lineage=array(&source["captureLineage"])?;
            if !expected.contains(&(depth,root,sha,r))||lineage.is_empty(){
                return Err("E_EVIDENCE: calibrated original outside the complete signed measured scene auxiliary roster".into());
            }
            admit(sha,r,b)?;
            for id in [&source["root"],&source["sourceWork"]].into_iter()
                .chain(source.get("sourceGroup").filter(|v|!v.is_null())).chain(lineage.iter()){
                admit(original_depth_label(id,p)?,r,b)?;
            }
            b.reserve(256)?;actual.insert((depth,root,sha,r));unique.insert(sha);
        }
        if actual!=expected{
            return Err("E_EVIDENCE: missing actual independent calibrated original in the captured whole-scene roster".into());
        }
        Ok(unique.len())
    })
}

fn attest_preset(sources:&Value,preset:&Value,auxiliary:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let sources=array(sources)?;
    if sources.len()<2||sources.len()>p.sources||!p.explicit_depth_partition||p.closed_heldout_first_hit_sigma.is_none(){
        return Err("E_EVIDENCE: bounded exact original bank for the staged measured preset".into());
    }
    let (_,heldout)=admitted_depth_partitions(sources,p,b,c)?;
    let scope=&preset["scope"];
    if scope["schema"]!="asterion.direct-original-depth-construction/1"||!scope["measuredBearing"].is_null(){
        return Err("E_SCOPE: this measured task does not replace a bearing-producing reconstruction".into());
    }
    let frame=label(&scope["frame"],p)?;
    let requested=&preset["solidReconstruction"];
    let rows=array(&requested["components"])?;
    if requested.as_object().map_or(0,|v|v.len())!=1||rows.is_empty()||rows.len()>p.components{
        return Err("E_SCOPE: complete exact measured scene component preset".into());
    }
    let registry=scope["frameRegistrations"].as_object();
    if !scope["frameRegistrations"].is_null()&&registry.is_none(){
        return Err("E_EVIDENCE: exact registered source map for the staged measured aperture".into());
    }
    let mut consumed=BTreeSet::new();let mut component_ids=BTreeSet::new();let mut registrations=BTreeSet::new();
    let mut pixel_budget=p.pixels;
    let mut roster=Vec::new();let mut capture_plan=Vec::new();let mut required_frames=serde_json::Map::new();
    for row in rows{
        b.charge(96,c)?;
        let name=original_depth_label(&row["component"],p)?;
        if component_ids.contains(name){return Err("E_BINDING: duplicate staged measured component identity".into());}
        b.reserve(128)?;component_ids.insert(name);
        let mut fit=Vec::new();let mut check=Vec::new();
        let indices=array(&row["depthSources"])?;
        for idx in indices{
            b.charge(96,c)?;
            let index=count(idx)?;
            let source=sources.get(index).ok_or("E_BINDING: staged measured preset names an unavailable original slot")?;
            if consumed.contains(&index){return Err("E_EVIDENCE: staged measured components cannot share one reconstruction original".into());}
            b.reserve(320)?;consumed.insert(index);
            measured(source)?;
            let v=&source["value"];
            let pin=digest(&source["sha256"])?;
            let local=original_depth_label(&v["frame"],p)?;
            let w=count(&v["width"])?;let h=count(&v["height"])?;
            let extent=w.checked_mul(h).filter(|_|w>=3&&h>=3).ok_or("E_LIMIT: staged original depth raster extent")?;
            pixel_budget=pixel_budget.checked_sub(extent).ok_or("E_LIMIT: whole staged measured source aperture")?;
            match registry.and_then(|rows|rows.get(pin)){
                Some(registered)=>{
                    let automatic=registered["schema"]=="asterion.depth-rigid-original-feature-registration/1";
                    if (!automatic&&registered["schema"]!="asterion.depth-rigid-original-frame-registration/1")||
                        registered["depthOriginalSha256"]!=pin||registered["localFrame"]!=local||local==frame||
                        registered["targetFrame"]!=frame||registered["component"]!=name||(automatic&&heldout[index]){
                        return Err("E_EVIDENCE: exact authorized local original frame enrollment is scoped to its staged fitting component".into());
                    }
                    b.reserve(1024)?;
                    registrations.insert(pin);
                    required_frames.insert(pin.to_owned(),json!({"localFrame":local,"targetFrame":frame,
                        "component":name,"automaticFeatureFit":automatic}));
                }
                None if local==frame=>{},
                None=>return Err("E_FRAME: staged depth source has no enrollment connecting its local frame to this component".into()),
            }
            if heldout[index]{check.push(pin);}else{fit.push(pin);}
        }
        let topology=row.get("topologySource").filter(|v|!v.is_null());
        if fit.is_empty()||check.is_empty()||
            topology.is_some_and(|v|count(v).ok().is_none_or(|id|!indices.contains(v)||heldout.get(id)!=Some(&false))){
            return Err("E_EVIDENCE: every staged region needs distinct actual fit/check originals and any chosen topology from fitting".into());
        }
        let entry=json!({"component":name,"fittingCaptureSha256":fit,"heldoutCaptureSha256":check});
        b.reserve(crate::native_program::value_bytes(&entry,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        capture_plan.push(entry);
    }
    if consumed.len()!=sources.len()||registrations.len()!=registry.map_or(0,serde_json::Map::len){
        return Err("E_BINDING: staged measured preset must consume each exact selected original and each enrolled registration exactly once".into());
    }
    for source in sources{roster.push(guard_row(source,b,c)?);}
    let auxiliary_count=auxiliary_segregation(auxiliary,registry,&roster,p,b,c)?;
    let bytes=crate::native_program::value_bytes(requested,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
    let color=if scope["diagnosticLinearRgb"].is_null(){[0.5;3]}else{vector(&scope["diagnosticLinearRgb"])?};
    if color.iter().any(|v|!(0. ..=1.).contains(v)){
        return Err("E_EVIDENCE: exact normalized diagnostic depth material, not measured reflectance".into());
    }
    Ok(json!({"scope":{"schema":"asterion.direct-original-depth-construction/1","frame":frame,"diagnosticLinearRgb":color},
        "solidReconstruction":requested,
        "sourcePlan":{"components":capture_plan,"fittedGridFromHeldout":false,"canonicalFactsCreated":false,
            "stagedSignedPreset":true,"enrolledDepthRegistrations":registrations.len(),
            "separateCalibrationOriginalCount":auxiliary_count},
        "calibrationProtection":{"schema":"asterion.e03-depth-task-global-calibration-protection/1","sources":roster,
            "requiredRegisteredFrames":required_frames}
    }))
}

/// A staged subset must still protect every original in the captured whole
/// scene. This is reject-only and cannot add a source or observation.
pub(super) fn extra_protection(guard:&Value,local:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<(BTreeSet<String>,u64)>{
    if guard.is_null(){return Ok((BTreeSet::new(),0));}
    let sources=array(&guard["sources"])?;
    if guard["schema"]!="asterion.e03-depth-task-global-calibration-protection/1"||
        guard.as_object().map_or(0,|v|v.len())!=3||guard["requiredRegisteredFrames"].as_object().is_none()||
        sources.len()<local.len()||sources.len()>p.sources{
        return Err("E_EVIDENCE: complete compact staged scene calibration protection".into());
    }
    let kept=b.with_live_scope(|b|{
        let mut by_hash=BTreeMap::new();let mut identifiers=BTreeSet::new();
        for row in sources{
            b.charge(64,c)?;
            let sha=digest(&row["sha256"])?;
            let pin=&row["resourcePin"];let part=&row["independentPartition"];
            if row.as_object().map_or(0,|v|v.len())!=4||pin["sha256"]!=sha||by_hash.contains_key(sha)||
                part["schema"]!="asterion.depth-independent-partition/1"||
                !matches!(part["role"].as_str(),Some("fit"|"heldout"))||
                part["captureLineage"].as_array().is_none_or(Vec::is_empty){
                return Err("E_EVIDENCE: exact distinct protected staged source and its original capture scope".into());
            }
            b.reserve(112)?;by_hash.insert(sha,row);
            let identities=[&row["sourceGroup"],&part["sourceWork"]].into_iter().chain(array(&part["captureLineage"])?)
                .map(|v|original_depth_label(v,p));
            for id in std::iter::once(Ok(sha)).chain(identities){
                b.charge(48,c)?;
                let id=id?;
                if !identifiers.contains(id){b.reserve(u64::try_from(id.len())?.checked_add(128).ok_or("E_LIMIT: actual protected original identity")?)?;
                    identifiers.insert(id.to_owned());}
            }
        }
        for source in local{
            b.charge(128,c)?;
            let row=by_hash.get(digest(&source["sha256"])?).ok_or("E_BINDING: actual staged original missing from whole-scene protection")?;
            if row["resourcePin"]!=source["resourcePin"]||row["sourceGroup"]!=source["value"]["sourceGroup"]||
                row["independentPartition"]!=source["value"]["independentPartition"]{
                return Err("E_BINDING: staged original capture scope is no longer its exact whole-scene identity".into());
            }
        }
        Ok(identifiers)
    })?;
    let extent=kept.iter().try_fold(0u64,|bytes,id|->Result<u64>{
        b.charge(12,c)?;
        bytes.checked_add(u64::try_from(id.len())?.checked_add(128).ok_or("E_LIMIT: retained global depth source identity")?)
            .ok_or_else(||"E_LIMIT: retained whole-scene protection".into())
    })?;
    b.reserve(extent)?;
    Ok((kept,extent))
}

struct CaptureGroup<'a>{
    lo:Point,hi:Point,spacing:Vec<f64>,fit:Vec<&'a str>,check:Vec<&'a str>,indices:Vec<usize>,
    open:Option<Open<'a>>,
}
impl CaptureGroup<'_>{
    fn new()->Self{Self{lo:[f64::INFINITY;3],hi:[f64::NEG_INFINITY;3],spacing:Vec::new(),
        fit:Vec::new(),check:Vec::new(),indices:Vec::new(),open:None}}
}

struct Open<'a>{source:usize,pin:&'a str,components:usize,boundaries:usize,genus:usize,maximum_edge:f64}
impl<'a> Open<'a>{
    fn read(value:&Value,source:usize,pin:&'a str)->Result<Self>{
        if value["schema"]!="asterion.registered-original-open-surface/1"||value.as_object().is_none_or(|v|v.len()!=5){
            return Err("E_EVIDENCE: exact registered original open surface and boundary scope".into());
        }
        let components=count(&value["connectedComponents"])?;
        let boundaries=count(&value["boundaryLoops"])?;
        let genus=count(&value["genusSum"])?;
        if components==0||boundaries==0{return Err("E_EVIDENCE: identified open-surface components and boundaries".into());}
        Ok(Self{source,pin,components,boundaries,genus,maximum_edge:positive(&value["maximumPatchEdgeMetres"])?})
    }
}

pub(crate) fn plan(sources:&Value,limits:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        let p=Policy::read(limits)?;
        if sources["schema"]==TASK_PRESET{
            if sources.as_object().map_or(0,|v|v.len())!=4{return Err("E_SCOPE: exact staged preset and original source enclosure".into());}
            return attest_preset(&sources["sources"],&sources["preset"],&sources["calibrationOriginals"],&p,b,c);
        }
        let sources=array(sources)?;
        if sources.len()<2||sources.len()>p.sources||!p.explicit_depth_partition||p.closed_heldout_first_hit_sigma.is_none(){
            return Err("E_EVIDENCE: direct reconstruction needs bounded original fitting and independent check captures".into());
        }
        let (_,heldout)=admitted_depth_partitions(sources,&p,b,c)?;
        if heldout.iter().all(|v|*v)||heldout.iter().all(|v|!*v){return Err("E_EVIDENCE: original fit and heldout partitions both mandatory".into());}
        let frame=label(&sources[0]["value"]["frame"],&p)?;
        let mut groups=BTreeMap::<Option<String>,CaptureGroup>::new();
        let mut remaining=p.pixels;
        for (index,source) in sources.iter().enumerate(){
            b.charge(96,c)?;let original=&source["value"];let pin=digest(&source["sha256"])?;
            if source["resourcePin"]["sha256"]!=pin||source["resourcePin"]["revision"].as_str().is_none_or(|v|v.is_empty()||v=="self")||
                original["measurementState"]!="source-asserted-measured"||original["schema"]!="asterion.depth-observations/1"||
                original["depthConvention"]!="projective-denominator"||original["imageOrigin"]!="top-left-pixel-centers"||
                original["lengthUnit"]!="m"||original["frame"]!=frame||
                original["calibration"].as_object().is_none_or(|o|o.is_empty())||
                !source["frameRegistration"].is_null(){
                return Err("E_EVIDENCE: automatic reconstruction requires pinned measured captures already in one registered metric frame".into());
            }
            let group=original.get("reconstructionGroup").filter(|v|!v.is_null()).map(|value|label(value,&p)).transpose()?;
            if !groups.contains_key(&group){
                if groups.len()>=p.components{return Err("E_LIMIT: actual selected spatial group roster".into());}
                b.reserve(512)?;
            }
            b.reserve(192)?;
            let group=groups.entry(group).or_insert_with(CaptureGroup::new);
            group.indices.push(index);
            let width=count(&original["width"])?;let height=count(&original["height"])?;
            let n=width.checked_mul(height).filter(|_|width>=3&&height>=3).ok_or("E_LIMIT: actual RGB-D plan raster extent")?;
            remaining=remaining.checked_sub(n).ok_or("E_LIMIT: aggregate original fitting and heldout raster budget")?;
            let scope=original.get("registeredOpenSurfaceScope").filter(|v|!v.is_null());
            if heldout[index]{
                if scope.is_some(){return Err("E_EVIDENCE: held-out depth cannot select the original topology source".into());}
                group.check.push(pin);continue;
            }
            if let Some(scope)=scope{
                if group.open.is_some(){return Err("E_EVIDENCE: select one original owned topology source for each open measured component".into());}
                group.open=Some(Open::read(scope,index,pin)?);
            }
            let [depth,sigma,confidence,valid]=[array(&original["depth"])?,array(&original["sigma"])?,
                array(&original["confidence"])?,array(&original["valid"])?];
            if [depth.len(),sigma.len(),confidence.len(),valid.len()].into_iter().any(|k|k!=n){
                return Err("E_EVIDENCE: complete original fitting depth and uncertainty lattice".into());
            }
            let camera=array(&original["projection"])?;
            if camera.len()!=3{return Err("E_BINDING: original metric camera rows".into());}
            let rows:[[f64;4];3]=[vector(&camera[0])?,vector(&camera[1])?,vector(&camera[2])?];
            let matrix=inverse(rows.map(|r|[r[0],r[1],r[2]]),&p)?;
            let origin=mul(matrix,rows.map(|r|-r[3]));
            let pitch=norm(mul(matrix,[1.,0.,0.])).max(norm(mul(matrix,[0.,1.,0.])));
            let before=group.spacing.len();
            b.reserve(u64::try_from(n)?.checked_mul(16).ok_or("E_LIMIT: sampled raster calibration workspace")?)?;
            group.spacing.try_reserve(n)?;
            for i in 0..n{
                b.charge(96,c)?;
                if valid[i]!=true{continue;}
                let z=positive(&depth[i])?;
                if z<=p.min_depth||real(&confidence[i])?<p.min_confidence{continue;}
                let sigma=positive(&sigma[i])?;
                let ray=mul(matrix,[(i%width) as f64,(i/width) as f64,1.]);
                let position:Point=std::array::from_fn(|k|origin[k]+z*ray[k]);
                let error=finite(norm(ray)*sigma*p.resolution_sigma)?;
                let spatial_pitch=finite(z*pitch)?;
                if spatial_pitch<=0.||position.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: original RGB-D planning coordinate".into());}
                for k in 0..3{
                    group.lo[k]=group.lo[k].min(finite(position[k]-error)?);
                    group.hi[k]=group.hi[k].max(finite(position[k]+error)?);
                }
                group.spacing.push(spatial_pitch.max(error));
            }
            if before==group.spacing.len(){return Err("E_EVIDENCE: fitting original contributes no usable measured depth to the reconstruction".into());}
            group.fit.push(pin);
        }
        let mut components=Vec::new();let mut capture_plan=Vec::new();
        if groups.len()>1&&groups.contains_key(&None){
            return Err("E_EVIDENCE: distinguish all registered source groups before composing a multi-component scene".into());
        }
        for (group,record) in groups{
            let CaptureGroup{lo,hi,mut spacing,fit,check,indices,open}=record;
            if spacing.len()<p.minimum_fit||check.is_empty(){
                return Err("E_EVIDENCE: every measured scene component needs actual fitting coverage and independently held-out originals".into());
            }
            let len=u64::try_from(spacing.len())?;
            b.charge(len.checked_mul(1+u64::from(len.ilog2())).ok_or("E_LIMIT: measured resolution ordering")?,c)?;
            spacing.sort_unstable_by(f64::total_cmp);
            let representative=spacing[spacing.len()/2];
            let span=(0..3).map(|k|hi[k]-lo[k]).fold(0.,f64::max);
            if !span.is_finite()||span<=0.{return Err("E_EVIDENCE: original fitting depth has no resolved spatial extent".into());}
            // Keep fitting observations off the FEM boundary without declaring
            // hidden areas measured or changing the calibration.
            let margin=representative.max(span*0.125);
            let size=finite(span+2.*margin)?;
            let origin:Point=std::array::from_fn(|k|lo[k]-(size-(hi[k]-lo[k]))*0.5);
            let cell=representative.max(size/f64::from(1u32<<p.depth));
            if cell>=size||origin.iter().zip(lo).zip(hi).any(|((&o,l),h)|!o.is_finite()||o>=l||o+size<=h){
                return Err("E_NUMERIC: measurable source extent cannot fit an open metric source domain".into());
            }
            let component=match group{Some(name)=>name,None=>label(&json!("reconstructed-surface"),&p)?};
            let mut request=json!({"component":&component,"surfaceRole":"observed-subject","depthSources":indices,
                "domain":{"origin":origin,"size":size},"targetCellSize":cell,"targetEdgeLength":cell,
                "connectedComponents":null,"genusSum":null});
            let mut source_report=json!({"component":component,"fittingCaptureSha256":fit,"heldoutCaptureSha256":check,
                "fitSampleCount":spacing.len(),"measuredMedianRaySamplingOrUncertaintyMetres":representative});
            if let Some(scope)=open{
                request["mode"]=json!("open-depth-patch");request["topologySource"]=json!(scope.source);
                request["connectedComponents"]=json!(scope.components);request["boundaryLoops"]=json!(scope.boundaries);
                request["genusSum"]=json!(scope.genus);request["maximumPatchEdgeMetres"]=json!(scope.maximum_edge);
                request["maximumHeldoutRayErrorSigma"]=json!(p.closed_heldout_first_hit_sigma.ok_or("E_INVARIANT: measured original ray gate")?);
                source_report["originalOpenTopologySha256"]=json!(scope.pin);
            }
            components.push(request);
            capture_plan.push(source_report);
        }
        Ok(json!({
            "scope":{"schema":"asterion.direct-original-depth-construction/1","frame":frame},
            "solidReconstruction":{"components":components},
            "sourcePlan":{"components":capture_plan,"fittedGridFromHeldout":false,"canonicalFactsCreated":false}
        }))
    })?;
    let amount=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(amount)?;b.charge(amount.div_ceil(16)+1,c)?;
    Ok(out)
}

#[cfg(test)] mod tests{
    use super::*;
    fn original(role:&str,id:char,depth:f64)->Value{
        let sha=id.to_string().repeat(64);
        json!({"sha256":sha,"resourcePin":{"sha256":sha,"revision":"original-r1"},
            "value":{"schema":"asterion.depth-observations/1","frame":"world","measurementState":"source-asserted-measured",
                "depthConvention":"projective-denominator","imageOrigin":"top-left-pixel-centers","lengthUnit":"m",
                "calibration":{"original":true},"sourceGroup":format!("camera-{id}"),
                "independentPartition":{"schema":"asterion.depth-independent-partition/1","role":role,
                    "sourceWork":format!("work-{id}"),"captureLineage":[format!("lineage-{id}")]},
                "width":5,"height":5,"projection":[[10,0,2,0],[0,10,2,0],[0,0,1,0]],
                "depth":vec![depth;25],"sigma":vec![0.0001;25],"confidence":vec![1.;25],"valid":vec![true;25]}})
    }
    #[test]
    fn staged_registration_cannot_borrow_the_other_regions_original_or_invalidate_its_guard()->Result<()>{
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);policy["minimumHeldoutSamples"]=json!(1);
        policy["requireExplicitDepthPartition"]=json!(true);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut sources=json!([original("fit",'a',2.),original("heldout",'b',2.),
            original("fit",'c',3.),original("heldout",'d',3.)]);
        for (i,source) in sources.as_array_mut().ok_or("actual original depth bank")?.iter_mut().enumerate(){
            source["resourcePin"]["namespace"]=json!("measure");
            source["resourcePin"]["object"]=json!(format!("measure:depth-{i}"));
        }
        let sha="a".repeat(64);let calibration_fit="e".repeat(64);let calibration_check="f".repeat(64);
        sources[0]["value"]["frame"]=json!("first-camera-local");
        let preset=json!({"scope":{"schema":"asterion.direct-original-depth-construction/1","frame":"world",
            "frameRegistrations":{(sha.as_str()):{"schema":"asterion.depth-rigid-original-feature-registration/1",
                "depthOriginalSha256":sha,"localFrame":"first-camera-local","targetFrame":"world","component":"first",
                "worldDepthOriginals":{"fit-world":{"sha256":calibration_fit,"role":"fit"},
                    "heldout-world":{"sha256":calibration_check,"role":"heldout"}}}}},
            "solidReconstruction":{"components":[{"component":"first","depthSources":[0,1]},
                {"component":"second","depthSources":[2,3]}]}});
        let mut request=json!({"schema":TASK_PRESET,"preset":preset,"sources":sources,"calibrationOriginals":[
            {"depthSha256":sha,"sha256":calibration_fit,"root":"fit-world","role":"fit","sourceWork":"fit-support-work",
                "sourceGroup":"fit-support-group","captureLineage":["fit-support-capture"]},
            {"depthSha256":sha,"sha256":calibration_check,"root":"heldout-world","role":"heldout","sourceWork":"camera-check-work",
                "sourceGroup":"camera-check-group","captureLineage":["camera-check-capture"]}]});
        let first=plan(&request,&policy,&mut b,&c)?;
        assert_eq!(first["sourcePlan"]["separateCalibrationOriginalCount"],2);
        let guard=&first["calibrationProtection"];
        assert_eq!(guard["requiredRegisteredFrames"][sha.as_str()]["targetFrame"],"world");
        let local=array(&request["sources"])?;
        let p=Policy::read(&policy)?;
        let (protected,_)=extra_protection(guard,&local[0..2],&p,&mut b,&c)?;
        assert!(protected.contains("lineage-d")&&protected.contains("camera-d"));
        let mut substituted=local[0..2].to_vec();substituted[1]["value"]["sourceGroup"]=json!("wrong-region");
        assert!(extra_protection(guard,&substituted,&p,&mut b,&c).is_err());
        request["calibrationOriginals"][0]["captureLineage"]=json!(["lineage-d"]);
        let error=plan(&request,&policy,&mut b,&c).err().ok_or("other region heldout cannot fit a camera")?;
        assert!(error.to_string().contains("cross primary"));
        request["calibrationOriginals"][0]["captureLineage"]=json!(["camera-check-capture"]);
        let error=plan(&request,&policy,&mut b,&c).err().ok_or("fit and camera check cannot share a capture")?;
        assert!(error.to_string().contains("camera-fit or camera-check"));
        Ok(())
    }
    #[test]
    fn selected_depth_reconstruction_plans_fit_and_check_without_evidence_leakage()->Result<()>{
        let mut policy=crate::owned_poisson::tests::policy();
        policy["maximumClosedHeldoutFirstHitSigma"]=json!(2.);
        policy["minimumHeldoutSamples"]=json!(1);policy["requireExplicitDepthPartition"]=json!(true);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let fitting=original("fit",'a',2.);
        let first=plan(&json!([&fitting,original("heldout",'b',2.)]),&policy,&mut b,&c)?;
        let other=plan(&json!([&fitting,original("heldout",'c',3.)]),&policy,&mut b,&c)?;
        assert_eq!(first["solidReconstruction"],other["solidReconstruction"]);
        assert_eq!(first["solidReconstruction"]["components"][0]["depthSources"],json!([0,1]));
        assert_eq!(first["sourcePlan"]["components"][0]["fitSampleCount"],25);
        assert_ne!(first["sourcePlan"]["components"][0]["heldoutCaptureSha256"],other["sourcePlan"]["components"][0]["heldoutCaptureSha256"]);
        let restored=plan(&json!([&fitting,original("fit",'d',2.)]),&policy,&mut b,&c);
        assert!(restored.is_err());
        let build=|role,id,depth,group:&str|{
            let mut view=original(role,id,depth);view["value"]["reconstructionGroup"]=json!(group);view
        };
        let scene=plan(&json!([build("fit",'a',2.,"first"),build("heldout",'b',2.,"first"),
            build("fit",'c',3.,"second"),build("heldout",'d',3.,"second")]),&policy,&mut b,&c)?;
        assert_eq!(scene["solidReconstruction"]["components"][1]["depthSources"],json!([2,3]));
        assert_ne!(scene["solidReconstruction"]["components"][0]["domain"],scene["solidReconstruction"]["components"][1]["domain"]);
        let scope=json!({"schema":"asterion.registered-original-open-surface/1","connectedComponents":1,
            "boundaryLoops":1,"genusSum":0,"maximumPatchEdgeMetres":0.5});
        let mut opened=fitting.clone();opened["value"]["registeredOpenSurfaceScope"]=scope.clone();
        let actual=plan(&json!([&opened,original("heldout",'b',2.)]),&policy,&mut b,&c)?;
        assert_eq!(actual["solidReconstruction"]["components"][0]["mode"],"open-depth-patch");
        assert_eq!(actual["solidReconstruction"]["components"][0]["topologySource"],0);
        let mut not_fit=original("heldout",'b',2.);not_fit["value"]["registeredOpenSurfaceScope"]=scope;
        assert!(plan(&json!([&fitting,not_fit]),&policy,&mut b,&c).is_err());
        Ok(())
    }
}
