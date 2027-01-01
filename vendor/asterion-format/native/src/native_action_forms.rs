//! Ordinary derivative actions use the same signed declarations and retained
//! native results as the web host. A form does not grant compute, foreign
//! access or canonical effects; those remain the opening host's capabilities.
use super::*;

fn retained_visual_correction_base(construction:&Value)->&Value{
    let path=if construction["schema"]=="asterion.retained-tiled-visual-construction/1"{
        "/globalNativeConditioning/nativeConstruction/nativeConstruction"
    }else{
        "/nativeConstruction/nativeConstruction"
    };
    construction.pointer(path).unwrap_or(&Value::Null)
}

fn retained_fixed_visual_construction(construction:&Value)->bool{
    construction["numericPolicy"]=="strict-reference-v1"&&
        construction["ownedOperations"]["edit_localization"].as_str().is_some_and(|id|!id.is_empty())&&
        construction["ownedOperations"]["exact_edit_export"].as_str().is_some_and(|id|!id.is_empty())
}

pub(super) fn retained_raster_construction(record:&Value,profile:&str,revision:&str)->bool{
    let construction=&record["payload"];
    if construction["profile"]!=profile||construction["revision"]!=revision{return false;}
    record["type"]==format!("owned:{profile}-construction")||
        record["type"]=="owned:visual-construction"&&retained_fixed_visual_construction(construction)
}

pub(super) fn refinement_uses_raw_baseline(raw:&Value,candidate:&Value,construction:&Value)->bool{
    if construction["schema"]!="asterion.retained-tiled-visual-construction/1"{
        // The ordinary fixed-canvas producer has an exact original-code PNG
        // encoder. Its output owns a separate signed construction, source
        // resource/hash and actual codec receipt, although it predates the
        // sparse task's extra rawBaseline record.
        let source=&construction["source"];
        let handle=&source["handle"];
        let receipt=&construction["exactCorrection"];
        let width=candidate["width"].as_u64();
        let height=candidate["height"].as_u64();
        let area=width.zip(height).and_then(|(w,h)|w.checked_mul(h));
        let covered=receipt["selectedPixels"].as_u64().zip(receipt["protectedOrUnaffectedPixels"].as_u64())
            .filter(|(editable,protected)|*editable>0&&*protected>0)
            .and_then(|(editable,protected)|editable.checked_add(protected));
        return retained_fixed_visual_construction(construction)&&construction["revision"]==raw["revision"]&&
            raw["replacement"]=="not-authorized"&&source["sourceSha256"]==raw["sha256"]&&
            handle["object"]==raw["resource"]&&handle["namespace"]==raw["namespace"]&&handle["revision"]==raw["revision"]&&
            receipt["sourceSha256"]==raw["sha256"]&&receipt["protectedSourceCodesWrittenDirectly"]==true&&
            receipt["independentOriginalComparison"]=="pending"&&
            width.is_some()&&height.is_some()&&receipt["extent"]==json!([width,height])&&
            area.is_some()&&covered==area;
    }
    let baseline=&candidate["rawBaseline"];
    let handle=&baseline["source"];
    // The artifact lineage is already retained by the actual production
    // task. Neither a request-supplied verdict nor an owner review is a
    // substitute for a technical evaluator over this exact pair.
    construction["schema"]=="asterion.retained-tiled-visual-construction/1"&&
        construction["revision"]==raw["revision"]&&
        construction["editSelection"]["schema"]=="asterion.image-region-correction/1"&&
        construction["editSelection"].get("localGrade")==construction["exportVerification"]["exactCorrection"].get("localGrade")&&
        construction["editSelection"].get("localGrade").is_none_or(|grade|
            crate::owned_image_stream::local_grade(grade).is_ok()&&
            construction["exportVerification"]["exactCorrection"]["gradeScope"]=="generated-paint-before-protected-compositing")&&
        baseline["replacement"]=="not-authorized"&&baseline["sha256"]==raw["sha256"]&&
        handle["object"]==raw["resource"]&&handle["namespace"]==raw["namespace"]&&handle["revision"]==raw["revision"]&&
        construction["source"]["handle"]==*handle&&construction["source"]["sha256"]==raw["sha256"]
}

// Ordinary one-step enlargement aims for 2x, or the largest strictly
// larger exact-aspect canvas fitting the signed producer below that.
// No arbitrary rounding, aspect stretch or increase in the resource grant.
fn retained_enlargement_target(source:[u64;2],limits:&Value)->Option<[u64;2]>{
    let [w,h]=source;
    if w==0||h==0||w>u64::from(u32::MAX)||h>u64::from(u32::MAX){return None;}
    let overlap=limits["overlap"].as_u64()?;
    let dx=limits["tileExtent"][0].as_u64()?.checked_sub(overlap)?;
    let dy=limits["tileExtent"][1].as_u64()?.checked_sub(overlap)?;
    let pixels=limits["maximumPixels"].as_u64()?;
    let tiles=limits["maximumTiles"].as_u64()?;
    if dx==0||dy==0{return None;}
    let(mut a,mut b)=(w,h);
    while b!=0{(a,b)=(b,a%b);}
    let mut lo=a;let mut hi=a*2;
    while lo<hi{
        let n=lo+(hi-lo).div_ceil(2);
        let x=(w/a)*n;let y=(h/a)*n;
        let cols=x.saturating_sub(overlap).max(1).div_ceil(dx);
        let rows=y.saturating_sub(overlap).max(1).div_ceil(dy);
        if x.max(y)<=u64::from(u32::MAX)&&x.checked_mul(y).is_some_and(|v|v<=pixels)&&
            cols.checked_mul(rows).is_some_and(|v|v<=tiles){lo=n;}else{hi=n-1;}
    }
    (lo>a).then_some([(w/a)*lo,(h/a)*lo])
}

pub(super) fn proportional_enlargement_grid(source:[u64;2],target:[u64;2])->Result<Value>{
    let [sw,sh]=source;let [tw,th]=target;
    if sw==0||sh==0||tw<=sw||th<=sh||tw>u64::from(u32::MAX)||th>u64::from(u32::MAX)||
        sw.checked_mul(th).zip(sh.checked_mul(tw)).is_none_or(|(a,z)|a!=z){
        return Err("E_SCOPE: independent enlargement requires one exact proportional oriented source and target canvas".into());
    }
    Ok(json!({"schema":"asterion.retained-raster-evaluation-grid/1","sourceExtent":source,"targetExtent":target,
        "rawProjection":"source-centre-nearest","candidateProjection":"identity-oriented-rgba16"}))
}

pub(super) fn retained_enlargement_uses_raw(raw:&Value,candidate:&Value,construction:&Value,grid:&Value)->bool{
    let source=&construction["source"];
    let handle=&source["handle"];
    let canvas=&construction["reconstructionCanvas"];
    let export=&construction["exportVerification"];
    // A different-sized creative reference or resaved arbitrary PNG is not
    // an enlargement of this exact independently retained source raster.
    construction["schema"]=="asterion.retained-tiled-visual-construction/1"&&
        construction["revision"]==raw["revision"]&&raw["replacement"]=="not-authorized"&&
        candidate["rawBaseline"].is_null()&&construction["editSelection"].is_null()&&
        construction["referenceMode"]=="reconstruction"&&source["sha256"]==raw["sha256"]&&
        handle["object"]==raw["resource"]&&handle["namespace"]==raw["namespace"]&&handle["revision"]==raw["revision"]&&
        source["native"]["presentationOrientationApplied"]==true&&source["native"]["width"]==grid["sourceExtent"][0]&&
        source["native"]["height"]==grid["sourceExtent"][1]&&canvas["originalOrientedExtent"]==grid["sourceExtent"]&&
        canvas["outputExtent"]==grid["targetExtent"]&&canvas["generatedDetailAuthority"]=="learned-reconstruction-not-observed-source-detail"&&
        export["completePixelCoverage"]==true&&export["extent"]==grid["targetExtent"]&&export["exactCorrection"].is_null()
}

fn retained_raster_preserve_alpha(request:&Value,supported:bool)->Result<bool>{
    let retain=match request.get("preserveSourceAlpha"){
        None=>supported,Some(value)=>value.as_bool().ok_or("E_TYPE: preserveSourceAlpha must be boolean")?,
    };
    if retain&&!supported{return Err("E_SCOPE: selected correction producer has no enrolled exact source-alpha preservation".into());}
    Ok(retain)
}

// Signed review envelopes are compact on the wire, but the live JSON
// tree includes map nodes, string capacity and simultaneous verification
// scratch. A fixed wire-sized allowance is not a valid residency estimate:
// an ordinary valid policy and review can exceed it before any signature
// check. Bound actual resident copies by the active host and query grants.
fn refinement_authority_workspace(values:&[&Value],limit:u64,overhead:u64)->Result<(u64,u64)>{
    let offered=values.iter().try_fold(0u64,|sum,value|->Result<u64>{
        let extent=crate::native_program::value_bytes(value,limit,0)?;
        sum.checked_add(extent).filter(|n|*n<=limit).ok_or_else(||
            "E_RESOURCE_EXHAUSTED: independent refinement authority residency".into())
    })?;
    let scratch=offered.checked_mul(4).and_then(|n|n.checked_add(overhead))
        .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: independent refinement authority verification workspace")?;
    Ok((offered,scratch))
}

const REFINEMENT_POLICY_DOMAIN: &str = "retained-raster-refinement-policy";
const REFINEMENT_REVIEW_DOMAIN: &str = "retained-raster-refinement-review";
const REFINEMENT_PAIR_DOMAIN: &str = "retained-raster-refinement-pair";

fn refinement_candidate_wins(
    measurement: &Value, area: u64, minimum: u64, exact_tie: bool,
) -> Result<bool> {
    let count = |key| measurement[key].as_u64().ok_or("E_EVIDENCE: exact restoration count");
    // No score, missing sample authority, and nonidentical protected codes are
    // all reasons to keep the raw output, not reasons to guess at improvement.
    if exact_tie || measurement["exactColorAuthority"] != true
        || measurement["preservesProtected"] != true || measurement["preservesAlpha"] != true {
        return Ok(false);
    }
    let editable = count("editablePixels")?;
    let samples = count("referenceSamples")?;
    let changed = count("changedEditablePixels")?;
    let protected = count("protectedPixels")?;
    let transparent=match (measurement.get("transparentEditablePixels"),measurement.get("preservesTransparentSourceCodes")){
        (None,None)=>0, // Retained legacy proof measured the entire editable region.
        (Some(_),Some(status))=>{
            let preserved=status.as_bool().ok_or("E_EVIDENCE: exact transparent source-code preservation result")?;
            if !preserved{return Ok(false);}
            count("transparentEditablePixels")?
        },
        _=>return Err("E_EVIDENCE: no transparent restoration exemption without exact preservation evidence".into()),
    };
    let visible=editable.checked_sub(transparent).ok_or("E_EVIDENCE: transparent editable pixels exceed the selected domain")?;
    if editable == 0 || protected == 0 || editable.checked_add(protected) != Some(area)
        || samples > visible || changed > visible {
        return Err("E_EVIDENCE: invalid restoration pixel accounting".into());
    }
    if samples != visible || changed == 0 || measurement["referenceAlphaMatches"] != true {
        return Ok(false);
    }
    let envelope = samples.checked_mul(3 * 65535).ok_or("E_LIMIT: exact restoration error envelope")?;
    let raw = count("rawError")?;
    let candidate = count("candidateError")?;
    if raw > envelope || candidate > envelope || minimum == 0 || minimum > envelope {
        return Err("E_EVIDENCE: restoration error or improvement floor outside its exact sample domain".into());
    }
    Ok(raw.checked_sub(candidate).is_some_and(|improvement| improvement >= minimum))
}

#[derive(Default)]
struct RefinementRanking {
    // All promoted alternatives must have measured the same immutable raw
    // image on the exact same independently frozen sample domain.
    baseline: Option<[u64; 3]>,
    best: Option<(u64, usize)>,
    tied: bool,
}

impl RefinementRanking {
    fn observe(&mut self, index: usize, measurement: &Value) -> Result<()> {
        let count = |key| measurement[key].as_u64().ok_or("E_EVIDENCE: exact reviewed refinement ranking");
        let baseline = [count("rawError")?, count("editablePixels")?, count("referenceSamples")?];
        if self.baseline.is_some_and(|previous| previous != baseline) {
            return Err("E_EVIDENCE: independent candidate reviews disagree on the immutable raw measurement".into());
        }
        self.baseline = Some(baseline);
        let score = count("candidateError")?;
        match self.best {
            None => self.best = Some((score, index)),
            Some((best, _)) if score < best => { self.best = Some((score, index)); self.tied = false; }
            Some((best, _)) if score == best => self.tied = true,
            _ => {}
        }
        Ok(())
    }

    fn winner(&self) -> Option<usize> {
        self.best.filter(|_| !self.tied).map(|(_, index)| index)
    }
}

fn visual_benchmark_baseline(offer:&Value,namespace:&str,current:&str,producer:&Value)->bool{
    offer["namespace"]==namespace&&offer["operation"]==*producer&&
        offer["revision"].as_str().is_some_and(|revision|revision!=current)
}

fn picked_editable_geometry(session:&NativeSession,source:&PackageSnapshot,q:&Value,b:&mut Budget<'_>)->Result<(Value,Value)>{
    if source.namespace()!=session.source.namespace()||source.revision()!=session.source.revision()||session.output_only{
        return Err("E_SCOPE: picked surface finish belongs to this exact local editable file".into());
    }
    let selection=&session.view_state["selected"];
    if q.get("selection").is_some_and(|value|value!=selection)||session.foreign_request(selection)||
        selection["revision"]!=session.source.revision()||selection["namespace"]!=session.source.namespace()||
        selection["outputView"]==true{
        return Err("E_SCOPE: select a surface in this exact opened model before changing its finish".into());
    }
    let id=operative::field(selection,"object")?;
    let node=selection["node"].as_u64().ok_or("E_SCOPE: pick a visible surface on the model")?;
    let primitive=selection["primitive"].as_u64().ok_or("E_SCOPE: pick actual geometry, not an empty preview")?;
    let retained=session.generated.get(id).ok_or("E_REFERENT: selected editable model is not retained")?;
    let asset=&retained["payload"];
    session.retained_output_right(id,asset,"local")?;
    if retained["type"]!="media:mesh"||asset["mime"]!="model/gltf-binary"||asset["originalRepresentationRetained"]!=true||
        asset["glbSurfaceFinishControl"]!=q["object"]{
        return Err("E_SCOPE: selected result does not own the requested contextual finish action".into());
    }
    let scene=asset["scene"].as_u64().ok_or("E_BINDING: editable result has no exact original scene selection")?;
    let resource=operative::field(asset,"resource")?;
    let document=session.generated.get(resource).ok_or("E_REFERENT: immutable edited scene resource")?;
    session.retained_output_right(resource,&document["payload"],"local")?;
    if document["payload"]["consumption"]!=asset["consumption"]{
        return Err("E_BINDING: selected model and artifact do not share the same retained authority".into());
    }
    let info=session.resource_info_bounded(resource,b)?;
    let sha=info["sha256"].as_str().filter(|s|s.len()==64).ok_or("E_BINDING: actual retained original mesh digest")?;
    if info["sha256"]!=asset["revisedScene"]||info["mime"]!=asset["mime"]{
        return Err("E_CONFLICT: selected surface's exact resource has changed".into());
    }
    b.charge(256+u64::try_from(id.len()+resource.len())?,0)?;
    Ok((json!({"namespace":source.namespace(),"revision":source.revision(),"object":resource}),
        json!({"node":node,"primitive":primitive,"scene":scene,"sourceSha256":sha})))
}

pub(super) fn cooperation_handle(offer:&Value)->Value{
    let mut value=serde_json::Map::new();
    for key in ["namespace","revision","operation","lease","lease_epoch","generation","selector","binding"]{
        if let Some(field)=offer.get(key){value.insert(key.into(),field.clone());}
    }Value::Object(value)
}
fn vocal_selection(voice:&Value,selection:&Value)->Result<Option<(u64,u64,Value)>>{
    let Some(window)=selection.get("vocalSampleWindow")else{return Ok(None);};
    let path=selection["nativePath"].as_str().filter(|path|path.strip_prefix("/performance/units/")
        .and_then(|index|index.parse::<usize>().ok()).is_some()).ok_or("E_SCOPE: selected exact retained phoneme")?;
    let unit=voice["payload"].pointer(path).ok_or("E_REFERENT: selected exact retained phoneme")?;
    let a=unit["startSample"].as_u64().ok_or("E_TYPE: exact retained phoneme start")?;
    let z=unit["endSample"].as_u64().filter(|z|*z>a).ok_or("E_TYPE: exact retained phoneme end")?;
    if window["start"]!=a||window["end"]!=z{return Err("E_CONFLICT: explicit timing differs from the selected exact phoneme".into());}
    Ok(Some((a,z,window["currentRequestedHz"].clone())))
}

fn motion_driver_role(role:&str)->bool{
    matches!(role,"asterion:motion/sample-times"|"asterion:motion/start")
}

fn period_pair(value:&Value)->Result<(u64,u64)>{
    let pair=value.as_array().filter(|row|row.len()==2).ok_or("E_TYPE: exact positive Motion period pair")?;
    let numerator=pair[0].as_u64().filter(|n|*n>0).ok_or("E_RANGE: Motion period numerator")?;
    let denominator=pair[1].as_u64().filter(|n|*n>0).ok_or("E_RANGE: Motion period denominator")?;
    Ok((numerator,denominator))
}
fn period_order(a:(u64,u64),b:(u64,u64))->std::cmp::Ordering{
    (u128::from(a.0)*u128::from(b.1)).cmp(&(u128::from(b.0)*u128::from(a.1)))
}
fn period_bounds(driver:&Value)->Result<Option<((u64,u64),(u64,u64))>>{
    let original=period_pair(&driver["period"])?;
    if driver["periodInterval"].is_null(){return Ok(None);}
    let interval=driver["periodInterval"].as_array().filter(|row|row.len()==2).ok_or("E_TYPE: actual Motion period interval")?;
    let lower=period_pair(&interval[0])?;let upper=period_pair(&interval[1])?;
    if period_order(lower,original).is_gt()||period_order(original,upper).is_gt(){
        return Err("E_INTEGRITY: authored Motion period outside its interval".into());
    }
    Ok(Some((lower,upper)))
}
// Generate exact rational choices rather than a floating-point approximation
// to the source-owned interval. The operation itself accepts any valid pair;
// the finite slider is a convenient view, not a new domain restriction.
fn motion_period_options(driver:&Value,b:&mut Budget<'_>)->Result<Value>{
    let Some((lower,upper))=period_bounds(driver)? else{return Ok(json!([]));};
    fn reduce(mut n:u128,mut d:u128)->Option<(u64,u64)>{
        if n==0||d==0{return None;}
        let (mut a,mut c)=(n,d);while c!=0{let r=a%c;a=c;c=r;}
        n/=a;d/=a;
        // Exact transport in both Java and browser JSON; no rounded period
        // is ever offered as though it were the authored rational.
        if n>9_007_199_254_740_991||d>9_007_199_254_740_991{return None;}
        Some((n as u64,d as u64))
    }
    let mut values=Vec::new();
    for pair in [lower,period_pair(&driver["period"])?,upper]{
        if let Some(value)=reduce(pair.0.into(),pair.1.into()){values.push(value);}
    }
    let lo=u128::from(lower.0)*u128::from(upper.1);
    let hi=u128::from(upper.0)*u128::from(lower.1);
    let common=u128::from(lower.1)*u128::from(upper.1);
    if let Some(d)=common.checked_mul(100){
        for i in 1..100u128{
            b.charge(1,0)?;
            if let Some(n)=lo.checked_mul(100-i).and_then(|a|hi.checked_mul(i).and_then(|c|a.checked_add(c))){
                if let Some(value)=reduce(n,d){values.push(value);}
            }
        }
    }
    values.sort_by(|a,b|period_order(*a,*b));values.dedup();
    let result=json!(values);b.output(&result)?;Ok(result)
}

// The producer, not the viewer, defines the selectable reference modes.
// A selective edit is presented only by the retained-result correction
// workflow, where the actual selected source and protected area are bound.
pub(super) fn contextual_parameter_controls(payload:&Value,contract:&operative::contracts::Contract,
        defaults:&serde_json::Map<String,Value>,fixed:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut controls=payload["parameterControls"].as_array().cloned().unwrap_or_default();
    if let Some(declaration)=payload.pointer("/contextualOperations/nativeReferenceMode"){
        let role=operative::field(declaration,"input")?;
        if role!="nativeReferenceMode"||!contract.inputs.contains_key(role){
            return Err("E_TYPE: reference mode is not a declared producer input".into());
        }
        let mut options=Vec::new();let mut seen=BTreeSet::new();
        for row in declaration["choices"].as_array().ok_or("E_TYPE: actual reference choices")?{
            b.charge(1,0)?;
            let id=operative::field(row,"id")?;let label=operative::field(row,"label")?;
            if !seen.insert(id)||!matches!(id,"reconstruction"|"creative-reference"|"selective-correction")||label.is_empty(){
                return Err("E_TYPE: invalid or repeated native reference choice".into());
            }
            if id!="selective-correction"{options.push(json!({"value":id,"label":label}));}
        }
        if fixed.get(role).is_none(){
            let default=defaults.get(role).unwrap_or(&declaration["default"]);
            if !options.iter().any(|row|row["value"]==*default){
                return Err("E_SCOPE: ordinary production default is not an admitted reference mode".into());
            }
            if controls.iter().any(|row|row["id"]==role){
                return Err("E_TYPE: repeated reference mode parameter declaration".into());
            }
            controls.push(json!({"id":role,"label":"Reference use","type":"choice","options":options,"default":default}));
        }
    }
    Ok(json!(controls))
}
pub(super) fn validate_contextual_parameter_choices(payload:&Value,inputs:&serde_json::Map<String,Value>,b:&mut Budget<'_>)->Result<()>{
    if let Some(declaration)=payload.pointer("/contextualOperations/nativeReferenceMode"){
        let role=operative::field(declaration,"input")?;
        if role!="nativeReferenceMode"{return Err("E_TYPE: actual native reference input".into());}
        let value=inputs.get(role).unwrap_or(&declaration["default"]);
        let mut admitted=false;
        for row in declaration["choices"].as_array().ok_or("E_TYPE: actual reference choices")?{
            b.charge(1,0)?;if &row["id"]==value{admitted=true;}
        }
        if !admitted{return Err("E_SCOPE: reference use is not admitted by this producer".into());}
        if value=="selective-correction"&&
            (inputs.get("nativeProtection").is_none_or(Value::is_null)&&inputs.get("nativeEdit").is_none_or(Value::is_null)){
            return Err("E_SCOPE: selective correction requires its actual protected source selection".into());
        }
    }
    Ok(())
}

fn vector_card_title(value:&Value,fallback:&str)->String{
    let title=value.as_str().unwrap_or("").trim();
    if title.is_empty(){fallback.into()}else{title.chars().take(96).collect()}
}

impl NativeSession{
    pub(super) fn retained_scene_options(&self,slot:&mut Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<()>{
        if slot["semanticRole"]!="asterion:spatial/retained-scene"||slot["multiple"]!=false||
            slot["requiresQuery"]!=true{return Err("E_BINDING: actual editable 3D scene selector".into());}
        let memory=b.limits.memory_bytes;let mut retained=0u64;
        let allow_measured=slot["nativeOnlyMeasuredOptics"]==true;
        for offer in slot["offers"].as_array_mut().ok_or("E_TYPE: saved editable 3D scene offers")?{
            let mut options=Vec::new();let mut unique=BTreeSet::new();
            let mut q=cooperation_handle(offer);
            q["operation"]=json!("scan");q["kind"]=json!("objects");q["limit"]=json!(8);
            q["filter"]=json!({"op":"eq","left":{"path":"/type"},"right":{"literal":"owned:E03-editable-scene-reference"}});
            for _ in 0..8{
                let available=memory.checked_sub(retained).ok_or("E_LIMIT: retained 3D result choices")?;
                let response=b.with_memory_cap(available,|b|self.query_metered_retained(&q,b,cancel.clone(),"local"))?;
                let extent=crate::native_program::value_bytes(&response,available,0)?;
                for row in response["records"].as_array().ok_or("E_TYPE: saved editable 3D results")?{
                    b.charge(1,0)?;
                    let item=&row["payload"];
                    let measured=allow_measured&&matches!(item["representation"].as_str(),Some("native-inspectable-metric-scene"|"native-inspectable-affine-optical-scene"|"native-inspectable-ideal-mirror"|"native-inspectable-uv-conductor"|"native-inspectable-dielectric-slab"|"native-inspectable-participating-medium"))&&
                        item["conventionalExportAvailable"]==false;
                    if item["representation"]!="editable-metric-scene"&&!measured{continue;}
                    let Some(id)=item["construction"].as_str().filter(|id|id.starts_with(&format!("{}:",offer["namespace"].as_str().unwrap_or(""))))
                        else{continue;};
                    if !unique.contains(id){
                        retained=retained.checked_add(2048+id.len()as u64).filter(|v|v.checked_add(extent).is_some_and(|n|n<=memory))
                            .ok_or("E_LIMIT: actual retained scene result options")?;
                        unique.insert(id.to_owned());
                        options.push(json!({"object":id,"title":vector_card_title(&item["title"],&format!("Saved editable scene {}",options.len()+1))}));
                    }
                }
                if response["complete"]==true{break;}
                q["cursor"]=response["next"].clone();
            }
            offer["retainedSceneOptions"]=json!(options);
        }
        Ok(())
    }

    pub(super) fn vector_result_options(&self,slot:&mut Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<()> {
        if slot["semanticRole"]!="asterion:artwork/planar-drawing-source"||slot["multiple"]!=false
            ||slot["requiresQuery"]!=true{return Err("E_BINDING: native editable-vector result selection".into());}
        let maximum=slot["maximumCanvasPixels"].as_u64().ok_or("E_LIMIT: editable vector canvas pixels")?;
        let offers=slot["offers"].as_array_mut().ok_or("E_TYPE: editable drawing source offers")?;
        let mut live=0u64;let memory=b.limits.memory_bytes;
        for offer in offers{
            let mut rows=Vec::new();let mut cursor=Value::Null;let mut complete=false;
            let mut query=cooperation_handle(offer);
            query["kind"]=json!("objects");query["operation"]=json!("scan");query["limit"]=json!(8);
            query["filter"]=json!({"op":"and","terms":[
                {"op":"eq","left":{"path":"/type"},"right":{"literal":"media:image"}},
                {"op":"eq","left":{"path":"/payload/analyticConstruction"},"right":{"literal":true}},
                {"op":"eq","left":{"path":"/payload/parts"},"right":{"literal":[]}}]});
            // Native query and its normal clipped lease settlement remain the
            // authority. Never insert a result by scanning under E01 self.
            for _ in 0..8{
                query["cursor"]=cursor;
                let available=memory.checked_sub(live).ok_or("E_LIMIT: retained vector result summaries")?;
                let response=b.with_memory_cap(available,|b|self.query_metered_retained(&query,b,cancel.clone(),"local"))?;
                let page=response["records"].as_array().ok_or("E_TYPE: actual editable-result page")?;
                let page_extent=crate::native_program::value_bytes(&response,available,0)?;
                for record in page{
                    b.charge(1,0)?;
                    let data=&record["payload"];
                    let Some(object)=data["construction"].as_str()else{continue;};
                    if data["nativeConstruction"]["schema"]!="asterion.analytic-drawing-state/1"||
                        data["width"].as_u64().zip(data["height"].as_u64()).and_then(|(w,h)|w.checked_mul(h))
                            .is_none_or(|pixels|pixels==0||pixels>maximum){continue;}
                    let Some(layers)=data["layers"].as_array()else{continue;};
                    let reserve=(layers.len()as u64).checked_mul(448).and_then(|n|n.checked_add(8192))
                        .ok_or("E_LIMIT: editable layer labels")?;
                    live=live.checked_add(reserve).filter(|n|n.checked_add(page_extent).is_some_and(|v|v<=memory))
                        .ok_or("E_RESOURCE_EXHAUSTED: editable layer choices")?;
                    let mut controls=Vec::new();
                    for (at,layer) in layers.iter().enumerate(){
                        b.charge(1,0)?;
                        if layer["independentPlanar"]!=true||layer.get("transform").is_some_and(|x|!x.is_null())
                            ||layer["layers"].as_array().is_some_and(|x|!x.is_empty()){continue;}
                        let label=layer["regions"].get(0).or_else(||layer["paths"].get(0))
                            .and_then(|path|path.get("role")).unwrap_or(&layer["id"]);
                        controls.push(json!({"value":at+1,"label":vector_card_title(label,&format!("Layer {}",at+1))}));
                    }
                    if !controls.is_empty(){
                        rows.push(json!({"object":object,"title":vector_card_title(&data["title"],&format!("Saved drawing {}",rows.len()+1)),
                            "layers":controls}));
                    }else{live=live.saturating_sub(reserve);}
                }
                complete=response["complete"]==true;
                if complete{break;}
                cursor=response["next"].clone();
            }
            offer["vectorDrawingOptions"]=json!(rows);
            offer["vectorDrawingRosterComplete"]=json!(complete);
        }Ok(())
    }

    pub(super) fn prior_vector_options(&self,operation:&str,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let mut options=vec![json!({"label":"Create a new animation","value":""})];
        let mut seen=BTreeSet::new();let mut cursor=Value::Null;let mut live=8192u64;
        let memory=b.limits.memory_bytes;
        let mut query=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),
            "operation":"scan","kind":"objects","limit":8,
            "filter":{"op":"and","terms":[{"op":"eq","left":{"path":"/type"},"right":{"literal":"media:animation"}},
                {"op":"eq","left":{"path":"/payload/vectorProducer"},"right":{"literal":operation}}]}});
        let mut accept=|record:&Value,b:&mut Budget<'_>|->Result<()>{
            b.charge(1,0)?;
            let data=&record["payload"];
            if record["type"]!="media:animation"||data["vectorProducer"]!=operation{return Ok(());}
            let id=operative::field(record,"id")?;let construction=operative::field(data,"construction")?;
            self.retained_output_right(id,data,"local")?;
            if !seen.contains(construction){
                live=live.checked_add(2048+construction.len()as u64).filter(|n|*n<=memory/8)
                    .ok_or("E_RESOURCE_EXHAUSTED: exact prior animation choices")?;
                seen.insert(construction.to_owned());
                options.push(json!({"label":vector_card_title(&data["title"],&format!("Retained animation {}",options.len())),
                    "value":construction}));
            }Ok(())
        };
        // Prefer currently retained ordinary results, then exact saved ones.
        for record in self.generated.values().take(512){accept(record,b)?;}
        for _ in 0..8{
            query["cursor"]=cursor;
            let response=b.with_memory_cap(memory.saturating_sub(memory/8),|b|self.query_metered(&query,b,cancel.clone()))?;
            for record in response["records"].as_array().ok_or("E_TYPE: actual saved vector animations")?{accept(record,b)?;}
            if response["complete"]==true{break;}
            cursor=response["next"].clone();
        }
        Ok(json!({"id":"previousVectorAnimation","label":"Reopen an animation","type":"choice","default":"","options":options}))
    }
}

impl NativeSession{
    // A clip's bound operation does not authorize unrelated profile reads.
    // Read the precise K06 root through the already admitted query capability.
    fn motion_driver_choices(&self,offer:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let namespace=operative::field(offer,"namespace")?;
        let revision=operative::field(offer,"revision")?;
        let source=PackageSnapshot::new(self.source_at(namespace,revision)?);
        let id=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Motion profile export")?.object.to_string();
        let record=self.action_record(&source,"objects",&id,offer,b,cancel)?;
        let extent=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
        let _retained=self.reserve_external(extent)?;
        let drivers=record.pointer("/payload/data/motion/drivers").and_then(Value::as_object).ok_or("E_INCOMPLETE: actual Motion drivers")?;
        if drivers.is_empty(){return Err("E_INCOMPLETE: Motion has no actual drivers".into());}
        let mut result=Vec::new();
        for(id,driver)in drivers{
            b.charge(1,0)?;
            if id.is_empty()||!driver.is_object(){return Err("E_TYPE: actual Motion driver declaration".into());}
            let dependencies=driver.get("dependencies").cloned().unwrap_or_else(||json!([]));
            if dependencies.as_array().is_none_or(|rows|rows.iter().any(|key|key.as_str().is_none_or(|key|!drivers.contains_key(key)))){
                return Err("E_REFERENT: Motion driver dependency does not resolve in its pinned profile".into());
            }
            let intensity=if offer.pointer("/contract/inputs/intensities").is_some()&&driver.get("intensityVariation").is_some(){
                let policy=&driver["intensityVariation"];
                let interval=policy["interval"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual Motion intensity interval")?;
                let lower=interval[0].as_f64().filter(|v|v.is_finite()&&*v>=0.0&&*v<=1.0).ok_or("E_RANGE: actual Motion intensity lower limit")?;
                let upper=interval[1].as_f64().filter(|v|v.is_finite()&&*v>=1.0).ok_or("E_RANGE: actual Motion intensity upper limit")?;
                if policy["mode"]!="harmonic-amplitude"||driver["basis"]!="harmonic"||
                    !matches!(driver["effect"].as_str(),Some("displacement"|"soft-trajectory"|"opacity"|"flow"|"pigment"))||
                    !driver["stateLaw"].is_null(){return Err("E_TYPE: actual source cannot vary this Motion law by harmonic intensity".into());}
                if lower<upper{json!({"minimum":lower,"maximum":upper,"default":1.0,"mode":"harmonic-amplitude"})}else{Value::Null}
            }else{Value::Null};
            let choice=json!({"id":id,"label":driver["title"].as_str().or_else(||driver["name"].as_str()).unwrap_or(id),
                "representation":driver["representation"],"target":driver["target"],"effect":driver["effect"],
                "period":driver["period"],"periodInterval":driver["periodInterval"],"dependencies":dependencies,
                "periodOptions":motion_period_options(driver,b)?,"intensityControl":intensity});
            b.output(&choice)?;result.push(choice);
        }
        Ok(json!(result))
    }
    fn visual_knowledge_choices(&self,offer:&Value,role:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let namespace=operative::field(offer,"namespace")?;let revision=operative::field(offer,"revision")?;
        let source=PackageSnapshot::new(self.source_at(namespace,revision)?);
        let id=offer["readableProfileObject"].as_str().ok_or("E_PERMISSION: actual scoped Knowledge profile selection")?;
        let record=self.action_record(&source,"objects",id,offer,b,cancel)?;
        let extent=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;
        let _retained=self.reserve_external(extent)?;
        let (profile,pointer)=match role{
            "asterion:character/feature"=>(Profile::Knowledge(1),"/payload/data/character/features"),
            "asterion:theme/version"=>(Profile::Knowledge(3),"/payload/data/theme/versions"),
            _=>return Err("E_TYPE: actual visual Knowledge selection role".into())
        };
        if source.reader.manifest().manifest.profile!=Some(profile){return Err("E_TYPE: selected visual Knowledge derivative".into());}
        let rows=record.pointer(pointer).and_then(Value::as_object).ok_or("E_INCOMPLETE: actual selectable visual Knowledge records")?;
        let mut choices=Vec::new();
        for (id,row) in rows{
            b.charge(1,0)?;
            if role=="asterion:character/feature"{
                if !row["native"].is_object()&&row["native"].is_null(){continue;}
                let label=row["title"].as_str().or_else(||row["canonicalLabel"].as_str()).or_else(||row["role"].as_str()).unwrap_or(id);
                let character=&record["payload"]["data"]["character"];
                let labels=character["identity"]["representations"].as_object();
                let mut representations=BTreeMap::new();
                for edge in character["correspondences"].as_array().into_iter().flatten(){
                    b.charge(1,0)?;if edge["feature"]!=*id{continue;}
                    let representation=operative::field(edge,"representation")?;
                    let label=labels.and_then(|rows|rows.iter().find(|(_,value)|*value==representation).map(|(name,_)|name.as_str())).unwrap_or(representation);
                    representations.entry(representation.to_owned()).or_insert_with(||label.to_owned());
                }
                let representations=representations.into_iter().map(|(id,label)|json!({"id":id,"label":label})).collect::<Vec<_>>();
                let choice=json!({"id":id,"label":label,"role":row["role"],"representations":representations});
                b.output(&choice)?;choices.push(choice);
            }else{
                let label=row.pointer("/identity/title").and_then(Value::as_str).unwrap_or(id);
                let choice=json!({"id":id,"label":label});
                b.output(&choice)?;choices.push(choice);
            }
        }
        Ok(json!(choices))
    }
    // Mirror the owned K04 protection traversal: only active depiction
    // records/anchors, never archived source copies or provenance fields.
    fn style_feature_ids(native:&Value,b:&mut Budget<'_>,depth:u32,out:&mut BTreeSet<String>)->Result<()>{
        if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: native Style layer depth".into());}
        for field in ["paths","regions","controlPoints","semanticAnchors","parts"]{
            for row in native[field].as_array().into_iter().flatten(){
                b.charge(1,0)?;
                if let Some(id)=row["feature"].as_str().filter(|id|!id.is_empty()){out.insert(id.to_owned());}
            }
        }
        for id in native["features"].as_object().into_iter().flat_map(|rows|rows.keys()){
            b.charge(1,0)?;out.insert(id.clone());
        }
        for layer in native["layers"].as_array().into_iter().flatten(){b.branch()?;Self::style_feature_ids(layer,b,depth+1,out)?;}
        Ok(())
    }
    fn retained_style_subject<'a>(&'a self,handle:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<&'a Value>{
        if self.output_only||self.foreign_request(handle)||handle["namespace"]!=self.source.namespace()||
            handle["revision"]!=self.source.revision()||handle.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"namespace"|"revision"|"object"))){
            return Err("E_SCOPE: exact local retained Style subject required".into());
        }
        let id=operative::field(handle,"object")?;
        let row=self.generated.get(id).ok_or("E_REFERENT: actual retained Style subject")?;
        if row["type"]!="media:image"||!["paths","regions","controlPoints","semanticAnchors","parts","layers","features"].iter()
            .any(|field|row["payload"][*field].as_array().is_some_and(|rows|!rows.is_empty())||row["payload"][*field].as_object().is_some_and(|rows|!rows.is_empty())){
            return Err("E_TYPE: actual Style subject needs native depiction, not only raster samples".into());
        }
        self.retained_output_right(id,&row["payload"],"local")?;
        self.check_output_retention(&row["payload"]["consumption"],"local",cancel)?;
        let bytes=crate::native_program::value_bytes(&row["payload"],b.limits.memory_bytes,0)?;
        if bytes>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete retained Style subject".into());}
        b.charge(bytes.div_ceil(16)+1,0)?;
        Ok(&row["payload"])
    }
    fn retained_style_choices(&self,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let mut choices=Vec::new();
        for (id,row) in self.generated.iter(){
            b.charge(1,0)?;if row["type"]!="media:image"{continue;}
            let handle=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id});
            let native=match self.retained_style_subject(&handle,b,cancel){
                Ok(native)=>native,Err(error)=>{if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_CANCEL"){return Err(error);}continue;}
            };
            let mut features=BTreeSet::new();Self::style_feature_ids(native,b,0,&mut features)?;
            let choice=json!({"handle":handle,"label":native["title"],"resource":native["resource"],"mime":native["mime"],
                "protectedFeatureChoices":features});
            if choices.len()>=64{return Err("E_RESOURCE_EXHAUSTED: bounded retained Style subject choices".into());}
            b.output(&choice)?;choices.push(choice);
        }
        Ok(json!(choices))
    }
    pub(super) fn materialize_style_subject(&self,payload:&Value,inputs:&mut serde_json::Map<String,Value>,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if payload["contextualOperations"]["styleSelection"].is_null(){return Ok(());}
        let Some(selection)=inputs.get_mut("styleSelection").filter(|row|!row.is_null())else{return Ok(());};
        if selection["subjectSource"].is_null(){return Ok(());}
        let native=self.retained_style_subject(&selection["subjectSource"],b,cancel)?;
        if !selection["subject"].is_null()&&selection["subject"]!=*native{return Err("E_CONFLICT: explicit Style subject differs from actual retained native depiction".into());}
        selection["subject"]=native.clone();Ok(())
    }
    pub(super) fn action_cooperation(&self,payload:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Vec<Value>,Vec<Value>)>{
        let declared=payload["cooperationSlots"].as_array();
        if !payload["producerRole"].is_string()&&declared.is_none_or(Vec::is_empty){return Ok((Vec::new(),Vec::new()));}
        let available=self.contextual_clips_metered(Some(Arc::clone(cancel)),b)?.into_iter().flat_map(|clip|clip["offers"].as_array().cloned().unwrap_or_default())
            .filter(|offer|offer["bindingStatus"]=="bound").collect::<Vec<_>>();
        let producers=available.iter().filter(|offer|payload["producerRole"].is_string()&&offer["semanticRole"]==payload["producerRole"]&&payload["producerProfile"].as_str().is_none_or(|profile|offer["profile"]==profile)&&payload["producerOperation"].as_str().is_none_or(|op|offer["operation"]==op)).cloned().collect();
        let mut slots=Vec::new();let mut ids=BTreeSet::new();
        for declaration in declared.into_iter().flatten(){
            b.charge(1,0)?;let id=operative::field(declaration,"id")?;let role=operative::field(declaration,"semanticRole")?;
            if id.is_empty()||role.is_empty()||!ids.insert(id.to_owned())||!declaration["multiple"].is_boolean(){return Err("E_TYPE: unique declared native cooperation slot".into());}
            let required=declaration.get("requiredContract").map(|value|serde_json::from_value::<operative::contracts::Contract>(value.clone())).transpose()?;
            let fingerprint=required.as_ref().map(operative::contracts::Contract::fingerprint).transpose()?;
            let mut slot=declaration.clone();slot["requiredFingerprint"]=json!(fingerprint);
            let related=declaration.get("requiredRelatedContracts").filter(|value|!value.is_null()).map(|value|value.as_object().ok_or("E_TYPE: related cooperation requirements")).transpose()?;
            let mut selected=Vec::new();
            for primary in available.iter().filter(|offer|offer["semanticRole"]==role&&
                declaration["requiredProfile"].as_str().is_none_or(|profile|offer["profile"]==profile)&&
                declaration["requiredAlternatives"].as_array().is_none_or(|alternatives|alternatives.iter().any(|pair|
                    pair["profile"]==offer["profile"]&&pair["operation"]==offer["operation"]))&&
                declaration["requiredOperation"].as_str().is_none_or(|operation|offer["operation"]==operation)&&
                (declaration["profileObject"]!=true||offer["readableProfileObject"].is_string())&&
                declaration["operation"].as_str().is_none_or(|operation|offer["operation"]==operation)&&
                fingerprint.as_ref().is_none_or(|required|offer["binding"]["requirement"]==*required)&&
                (declaration["requiresQuery"]!=true||offer["grantedOperations"].as_array().is_some_and(|operations|operations.iter().any(|operation|operation=="query")))){
                let mut offer=primary.clone();let mut complete=true;
                if declaration["profileObject"]==true{offer["object"]=primary["readableProfileObject"].clone();}
                if role=="asterion:character/spatialSceneSource"{
                    let operation=operative::field(primary,"operation")?;
                    let subtitle=if let Some(variant)=operation.strip_prefix("character.surface.measured-rig-variant-"){
                        format!("Measured rig {}",variant)
                    }else{match operation{
                        "character.surface.read-adjusted-reconstruction"=>"Adjusted anatomy",
                        "character.surface.read-editable-reconstruction"=>"Reconstructed anatomy",
                        "character.surface.read-reconstructed-rig"=>"Reconstructed rig",
                        "character.surface.read-composed-rig-appearance"=>"Composed rig and appearance",
                        _=>"Measured rig and appearance",
                    }.to_owned()};
                    let label=primary["title"].as_str().filter(|title|!title.is_empty()).unwrap_or("Character");
                    b.charge((label.len()+subtitle.len())as u64+1,0)?;
                    offer["title"]=json!(format!("{label} · {subtitle}"));
                }
                if role=="asterion:character/portableDiffuseView"{
                    let subtitle=match operative::field(primary,"operation")?{
                        "character.surface.export-adjusted-reconstruction"=>"Adjusted diffuse GLB",
                        "character.surface.export-editable-reconstruction"=>"Original diffuse GLB",
                        _=>continue,
                    };
                    let label=primary["title"].as_str().filter(|title|!title.is_empty()).unwrap_or("Character");
                    b.charge((label.len()+subtitle.len())as u64+1,0)?;
                    offer["title"]=json!(format!("{label} · {subtitle}"));
                }
                for(name,requirement)in related.into_iter().flatten(){
                    b.charge(1,0)?;
                    if name.is_empty()||offer.get(name).is_some()||name=="drivers"||name=="driverChoices"||name=="periods"||name=="intensities"||name=="related"{return Err("E_TYPE: related cooperation handle key collides with primary scope".into());}
                    let contract:operative::contracts::Contract=serde_json::from_value(requirement["requiredContract"].clone())?;
                    let wanted=contract.fingerprint()?;
                    let matches=available.iter().filter(|candidate|candidate["namespace"]==primary["namespace"]&&candidate["revision"]==primary["revision"]&&
                        candidate["semanticRole"]==requirement["semanticRole"]&&candidate["binding"]["requirement"]==wanted&&
                        requirement["operation"].as_str().is_none_or(|operation|candidate["operation"]==operation)).collect::<Vec<_>>();
                    // Ambiguous verifier choices need a narrower signed
                    // requirement; selection order is not authority.
                    if matches.len()!=1{complete=false;break;}
                    offer[name]=cooperation_handle(matches[0]);
                }
                if complete{
                    if motion_driver_role(role){
                        offer["driverChoices"]=self.motion_driver_choices(&offer,b,cancel)?;
                    }
                    let contextual=match role{
                        "asterion:character/feature"=>Some("characterSelections"),
                        "asterion:theme/version"=>Some("themeSelection"),
                        _=>None
                    };
                    // Methodology-authored feature locks project only the
                    // actual source's selectable native K01 feature IDs.
                    if let Some(roster)=declaration.get("lockRoster"){
                        if role!="asterion:character/feature"||!roster["input"].is_string()||
                            roster["states"].as_array().is_none_or(|rows|rows.is_empty()||
                                rows.iter().any(|row|!row["id"].is_string()||!row["label"].is_string())){
                            return Err("E_TYPE: signed source feature lock roster".into());
                        }
                        offer["knowledgeChoices"]=self.visual_knowledge_choices(&offer,role,b,cancel)?;
                    }
                    if let Some(selection)=contextual{
                        if payload["contextualOperations"][selection]["sourceSlot"]==id{
                            if !offer["readableProfileObject"].is_string(){continue;}
                            let choices=self.visual_knowledge_choices(&offer,role,b,cancel)?;
                            if choices.as_array().is_none_or(Vec::is_empty){continue;}
                            offer["knowledgeChoices"]=choices;
                            if selection=="themeSelection"{
                                // These are bounded caller search resources,
                                // not a claim that any solution already exists.
                                let branches=(b.limits.branches as u64).min(b.limits.work.saturating_sub(b.work)/1024).min(256);
                                let frontier=(b.limits.memory_bytes/65536).min(256);
                                if branches==0||frontier==0{continue;}
                                offer["themeSearch"]=json!({"maximumBranches":branches,"maximumSolutions":1,
                                    "maximumFrontierStates":frontier,"solutionIndex":0});
                            }
                        }
                    }
                    if role=="asterion:style/native"&&payload["contextualOperations"]["styleSelection"]["sourceSlot"]==id{
                        offer["retainedSubjectChoices"]=self.retained_style_choices(b,cancel)?;
                    }
                    selected.push(offer);
                }
            }
            slot["offers"]=json!(selected);
            b.output(&slot)?;slots.push(slot);
        }Ok((producers,slots))
    }
    /// Automation uses the same signed cooperation offers as the interactive
    /// task. It cannot supply an identity, fabricate a handle, or elevate a
    /// source into a clip. K07 remains responsible for narrowing candidates;
    /// E08 compares only the K01 revisions linked by that exact taxonomy.
    pub(super) fn automatic_recognition_inputs(&self,payload:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<serde_json::Map<String,Value>>{
        let (_,slots)=self.action_cooperation(payload,b,cancel)?;
        let mut inputs=serde_json::Map::new();
        for (id,profile,role,multiple,required) in [
            ("taxonomy","K07","asterion:taxonomy/revision",false,true),
            ("characters","K01","asterion:character/observed",true,false),
        ]{
            let matching=slots.iter().filter(|slot|slot["id"]==id).collect::<Vec<_>>();
            if matching.len()!=1{return Err("E_INCOMPLETE: signed E08 canonical recognition slot".into());}
            let slot=matching[0];
            if slot["requiredProfile"]!=profile||slot["semanticRole"]!=role||slot["multiple"]!=multiple||slot["profileObject"]!=true||slot["requiresQuery"]!=true{
                return Err("E_SCOPE: incompatible E08 canonical recognition slot".into());
            }
            let offers=slot["offers"].as_array().ok_or("E_INCOMPLETE: verified E08 cooperation offers")?;
            if !multiple&&offers.len()!=1{
                return Err("E_INCOMPLETE: one exact authorized K07 taxonomy required for automatic recognition".into());
            }
            if required&&offers.is_empty(){return Err("E_INCOMPLETE: automatic recognition knowledge unavailable".into());}
            let mut selected=Vec::new();
            for offer in offers{
                b.check()?;
                let mut handle=cooperation_handle(offer);
                handle["object"]=offer["object"].clone();
                if let Some(related)=slot["requiredRelatedContracts"].as_object(){
                    for name in related.keys(){
                        handle[name]=offer.get(name).ok_or("E_INCOMPLETE: required canonical cooperation binding")?.clone();
                    }
                }
                b.charge(1,0)?;
                selected.push(handle);
            }
            inputs.insert(id.into(),if multiple{Value::Array(selected)}else{selected.pop().ok_or("E_INCOMPLETE: taxonomy selection")?});
        }
        // An optional independently approved pregraph fit is not inferred
        // from an arbitrary installed E08. Preserve its signed default.
        Ok(inputs)
    }
    pub(super) fn validate_action_cooperation(&self,payload:&Value,inputs:&serde_json::Map<String,Value>,contract:&operative::contracts::Contract,
            b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if payload["cooperationSlots"].as_array().is_none_or(Vec::is_empty){return Ok(());}
        let(_,slots)=self.action_cooperation(payload,b,cancel)?;
        for slot in &slots{
            let id=operative::field(slot,"id")?;
            if !contract.inputs.contains_key(id){return Err("E_INCOMPLETE: native cooperation slot is not an actual mechanism input".into());}
            let value=inputs.get(id).unwrap_or(&Value::Null);let selected=if slot["multiple"]==true{
                if value.is_null(){Vec::new()}else{value.as_array().ok_or("E_TYPE: multiple native operation selections")?.iter().collect::<Vec<_>>()}
            }else if value.is_null(){Vec::new()}else{vec![value]};
            if slot["required"]==true&&selected.is_empty(){return Err("E_INCOMPLETE: required native cooperation is not selected".into());}
            let offered=slot["offers"].as_array().ok_or("E_INTERNAL: actual cooperation offers")?;
            if selected.len()>offered.len()||slot["maximumSelections"].as_u64().is_some_and(|maximum|selected.len()as u64>maximum){return Err("E_SCOPE: native cooperation selection extent".into());}
            // The signed offer roster is immutable for this validation.
            // Index actual tuple references, retaining any same-key offers
            // in source order so the full exact binding check is unchanged.
            let offer_index=if id=="characters"&&slot["requiredProfile"]=="K01"&&selected.len()>1&&
                (offered.len()as u64).checked_mul(192).is_some_and(|n|n<=b.limits.memory_bytes/4)&&
                (offered.len()as u64).checked_mul(128).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work)/4){
                let mut index=BTreeMap::<(&str,&str,&str),Vec<&Value>>::new();
                for offer in offered{
                    let key=(operative::field(offer,"namespace")?,operative::field(offer,"revision")?,operative::field(offer,"operation")?);
                    b.charge((key.0.len()+key.1.len()+key.2.len())as u64/8+1,0)?;
                    index.entry(key).or_default().push(offer);
                }
                Some(index)
            }else{None};
            let mut seen=BTreeSet::new();
            for selection in selected{
                let fields=selection.as_object().ok_or("E_TYPE: native cooperation handle")?;
                let related=slot["requiredRelatedContracts"].as_object();
                if fields.keys().any(|key|!matches!(key.as_str(),"namespace"|"revision"|"operation"|"lease"|"lease_epoch"|"generation"|"selector"|"binding"|"drivers"|"periods"|"intensities")&&!(key=="object"&&slot["profileObject"]==true)&&!related.is_some_and(|requirements|requirements.contains_key(key))){
                    return Err("E_PERMISSION: a cooperation choice cannot add producer inputs or host authority".into());
                }
                let key=(operative::field(selection,"namespace")?,operative::field(selection,"revision")?,operative::field(selection,"operation")?);
                if !seen.insert(key){return Err("E_IDENTITY: duplicate native cooperation selection".into());}
                let exact=|offer:&&Value|["namespace","revision","operation","lease","lease_epoch","generation","binding"].iter()
                    .all(|field|selection.get(*field).is_some()&&selection[*field]==offer[*field])&&
                    (slot["profileObject"]!=true||selection.get("object").is_some_and(|object|object==&offer["object"]))&&
                    selection.get("selector").is_none_or(|selector|selector.as_str().is_some_and(|value|value==offer["selector"].as_str().unwrap_or("")))&&
                    related.into_iter().flatten().all(|(name,_)|selection.get(name).is_some()&&selection[name]==offer[name]);
                let found=if let Some(index)=&offer_index{index.get(&key).into_iter().flatten().copied().find(exact)}
                    else{offered.iter().find(exact)};
                let found=found.ok_or("E_REVOKED: selected native cooperation is unavailable, stale or not exactly compatible")?;
                if let Some(drivers)=selection.get("drivers"){
                    if !motion_driver_role(operative::field(&slot,"semanticRole")?){
                        return Err("E_TYPE: driver selection requires a Motion operation".into());
                    }
                    let rows=drivers.as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: select at least one source-owned Motion driver")?;
                    let actual=found["driverChoices"].as_array().ok_or("E_INCOMPLETE: readable Motion driver selection")?;
                    let mut keys=BTreeSet::new();
                    for row in rows{
                        let key=row.as_str().filter(|key|!key.is_empty()).ok_or("E_TYPE: actual Motion driver identifier")?;
                        if !keys.insert(key)||!actual.iter().any(|driver|driver["id"]==key){
                            return Err("E_REFERENT: unknown or repeated Motion driver in selected revision".into());
                        }
                    }
                    for driver in actual.iter().filter(|driver|driver["id"].as_str().is_some_and(|id|keys.contains(id))){
                        for dependency in driver["dependencies"].as_array().into_iter().flatten(){
                            let id=dependency.as_str().ok_or("E_TYPE: Motion driver dependency identifier")?;
                            if !keys.contains(id){return Err(format!("E_INCOMPLETE: selected Motion driver requires {id}").into());}
                        }
                    }
                }
                if let Some(periods)=selection.get("periods"){
                    if !motion_driver_role(operative::field(&slot,"semanticRole")?){
                        return Err("E_TYPE: exact period selection requires a Motion operation".into());
                    }
                    let periods=periods.as_object().ok_or("E_TYPE: selected Motion period map")?;
                    let actual=found["driverChoices"].as_array().ok_or("E_INCOMPLETE: actual Motion period authority")?;
                    for(id,value)in periods{
                        b.charge(1,0)?;
                        if selection["drivers"].as_array().is_some_and(|rows|!rows.iter().any(|row|row==id)){
                            return Err("E_REFERENT: period selected for an omitted Motion driver".into());
                        }
                        let driver=actual.iter().find(|row|row["id"]==*id).ok_or("E_REFERENT: selected Motion period driver")?;
                        let period=period_pair(value)?;
                        let original=period_pair(&driver["period"])?;
                        let (lower,upper)=period_bounds(driver)?.unwrap_or((original,original));
                        if period_order(period,lower).is_lt()||period_order(period,upper).is_gt(){
                            return Err("E_RANGE: period outside the selected source's exact authored interval".into());
                        }
                    }
                }
                if let Some(intensities)=selection.get("intensities"){
                    if !motion_driver_role(operative::field(&slot,"semanticRole")?)||found.pointer("/contract/inputs/intensities").is_none(){
                        return Err("E_TYPE: intensity selection requires an admitted intensity-aware Motion contract".into());
                    }
                    let actual=found["driverChoices"].as_array().ok_or("E_INCOMPLETE: actual Motion intensity authority")?;
                    for(id,value)in intensities.as_object().ok_or("E_TYPE: selected Motion intensity map")?{
                        b.charge(1,0)?;
                        if selection["drivers"].as_array().is_some_and(|rows|!rows.iter().any(|row|row==id)){
                            return Err("E_REFERENT: intensity selected for an omitted Motion driver".into());
                        }
                        let driver=actual.iter().find(|row|row["id"]==*id).ok_or("E_REFERENT: selected Motion intensity driver")?;
                        let control=&driver["intensityControl"];
                        let factor=value.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite Motion intensity factor")?;
                        let lower=control["minimum"].as_f64().ok_or("E_PERMISSION: this Motion driver has no authored intensity variation")?;
                        let upper=control["maximum"].as_f64().ok_or("E_PERMISSION: this Motion driver has no authored intensity variation")?;
                        if factor<lower||factor>upper{return Err("E_RANGE: intensity outside actual source-owned envelope".into());}
                    }
                }
                b.charge(crate::native_program::value_bytes(selection,b.limits.memory_bytes,0)?.div_ceil(32)+1,0)?;
            }
        }
        self.validate_visual_knowledge_selections(payload,inputs,&slots,contract,b,cancel)?;
        Ok(())
    }
    fn validate_visual_knowledge_selections(&self,payload:&Value,inputs:&serde_json::Map<String,Value>,slots:&[Value],
        contract:&operative::contracts::Contract,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        for (role,slot_id) in [("characterSelections","characterSources"),("themeSelection","themeSource"),("styleSelection","styleKnowledgeSource")]{
            let declaration=&payload["contextualOperations"][role];
            if declaration.is_null(){continue;}
            if declaration["input"]!=role||declaration["sourceSlot"]!=slot_id||!contract.inputs.contains_key(role)||!contract.inputs.contains_key(slot_id){
                return Err("E_TYPE: visual Knowledge contextual declaration must bind actual producer roles".into());
            }
            let source=inputs.get(slot_id).unwrap_or(&Value::Null);
            let selection=inputs.get(role).unwrap_or(&Value::Null);
            let slot=slots.iter().find(|row|row["id"]==slot_id).ok_or("E_INCOMPLETE: actual visual Knowledge slot")?;
            let offers=slot["offers"].as_array().ok_or("E_TYPE: actual scoped visual offers")?;
            let offer_for=|handle:&Value|offers.iter().find(|offer|["namespace","revision","operation","lease","lease_epoch","generation","binding"].iter().all(|key|handle[*key]==offer[*key]));
            if role=="characterSelections"{
                let empty=Vec::new();
                let sources=source.as_array().unwrap_or(&empty);
                let selections=selection.as_array().ok_or("E_TYPE: selected Character feature list")?;
                let mut seen=BTreeSet::new();
                for chosen in selections{
                    b.charge(1,0)?;
                    if chosen.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"namespace"|"revision"|"feature"|"representation"|"conditioningPaths")))||
                        chosen["conditioningPaths"]!=json!([]){
                        return Err("E_SCOPE: this feature selector admits complete exact Character correspondences".into());
                    }
                    let handle=sources.iter().find(|handle|handle["namespace"]==chosen["namespace"]&&handle["revision"]==chosen["revision"]).ok_or("E_SCOPE: feature selection requires its exact chosen Character source")?;
                    let offer=offer_for(handle).ok_or("E_REVOKED: exact Character feature scope")?;
                    let feature=operative::field(chosen,"feature")?;
                    if !seen.insert((operative::field(chosen,"namespace")?,operative::field(chosen,"revision")?,feature)){
                        return Err("E_REFERENT: repeated actual Character feature".into());
                    }
                    let row=offer["knowledgeChoices"].as_array().and_then(|rows|rows.iter().find(|row|row["id"]==feature)).ok_or("E_REFERENT: actual Character feature")?;
                    if !chosen["representation"].is_null()&&row["representations"].as_array().is_none_or(|rows|!rows.iter().any(|r|r["id"]==chosen["representation"])){
                        return Err("E_REFERENT: selected representation has no actual feature correspondence".into());
                    }
                }
                if sources.iter().any(|handle|!selections.iter().any(|row|row["namespace"]==handle["namespace"]&&row["revision"]==handle["revision"])){
                    return Err("E_INCOMPLETE: choose actual features of each selected Character".into());
                }
            }else if source.is_null(){
                if !selection.is_null(){return Err("E_SCOPE: selected visual Knowledge has no actual source".into());}
            }else if role=="themeSelection"{
                let offer=offer_for(source).ok_or("E_REVOKED: exact Theme version scope")?;
                let version=operative::field(selection,"version")?;
                if offer["knowledgeChoices"].as_array().is_none_or(|rows|!rows.iter().any(|row|row["id"]==version)){
                    return Err("E_REFERENT: choose an actual Theme version".into());
                }
                if selection.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"version"|"context"|"maximumBranches"|"maximumSolutions"|"maximumFrontierStates"|"solutionIndex"|"conditioningPaths"|"directRealization")))||
                    selection["context"]!=json!({})||selection["conditioningPaths"]!=json!([])||selection["solutionIndex"]!=0||
                    selection["maximumSolutions"]!=1||selection["directRealization"]!="conditioning"{
                    return Err("E_SCOPE: this version selector requests its first verified feasible complete native state".into());
                }
                for name in ["maximumBranches","maximumFrontierStates"]{
                    let cap=offer["themeSearch"][name].as_u64().ok_or("E_RESOURCE: actual Theme search grant")?;
                    if selection[name].as_u64().is_none_or(|value|value==0||value>cap){
                        return Err("E_RANGE: Theme search exceeds actual current task resource allowance".into());
                    }
                }
            }else{
                let offer=offer_for(source).ok_or("E_REVOKED: exact Art Style scope")?;
                if selection.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"subject"|"subjectSource"|"subjectPath"|"protectedFeatures"|"conditioningPaths"|"directRealization")))||
                    selection["subjectPath"]!=""||selection["conditioningPaths"]!=json!([])||selection["directRealization"]!="conditioning"{
                    return Err("E_SCOPE: this Style selector uses the complete actual retained native subject or constructed Theme".into());
                }
                let protected=selection["protectedFeatures"].as_array().ok_or("E_TYPE: actual protected Style features")?;
                if let Some(handle)=selection.get("subjectSource").filter(|row|!row.is_null()){
                    let row=offer["retainedSubjectChoices"].as_array().and_then(|rows|rows.iter().find(|row|row["handle"]==*handle)).ok_or("E_SCOPE: choose an actual retained Style subject")?;
                    let actual=self.retained_style_subject(handle,b,cancel)?;
                    if !selection["subject"].is_null()&&selection["subject"]!=*actual{return Err("E_CONFLICT: supplied Style subject differs from its retained object".into());}
                    let mut seen=BTreeSet::new();
                    for feature in protected{
                        let id=feature.as_str().ok_or("E_TYPE: protected native Style feature")?;
                        if !seen.insert(id)||row["protectedFeatureChoices"].as_array().is_none_or(|rows|!rows.iter().any(|row|row==id)){
                            return Err("E_REFERENT: unknown or repeated protected native Style feature".into());
                        }
                    }
                }else if !selection["subject"].is_null()||!protected.is_empty()||
                    inputs.get("themeSource").is_none_or(Value::is_null)&&inputs.get("nativeConstruction").is_none_or(Value::is_null){
                    return Err("E_INCOMPLETE: choose an actual retained native subject or constructed Theme; no arbitrary subject records".into());
                }
            }
        }
        Ok(())
    }
    pub(super) fn bind_action_document(&self,q:&Value,inputs:&mut serde_json::Map<String,Value>,contract:&operative::contracts::Contract,
            b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()> {
        if !contract.inputs.contains_key("documentSource")||inputs.get("documentAction").and_then(Value::as_str)!=Some("revise-selected"){return Ok(());}
        let selection=q.get("selection").unwrap_or(&self.view_state["selected"]);
        let record=self.text_record(selection,b,cancel.clone())?;let(root,body)=operative::text::body(&record);
        let size=crate::native_program::value_bytes(&record,b.limits.memory_bytes,0)?;let _retained=self.reserve_external(size)?;
        if body["complete"]!=true||!body["text"].is_string()||!body["passages"].is_array()||!body["documentPlan"].is_object()||!body["narrativeMemory"].is_object(){
            return Err("E_SCOPE: select an actual complete retained document for structural revision".into());
        }
        let mut handle=serde_json::Map::new();
        for key in ["namespace","revision","object","lease","lease_epoch","generation","selector","binding","hostView","outputView"]{
            if let Some(value)=selection.get(key){handle.insert(key.into(),value.clone());}}
        handle.entry("namespace").or_insert_with(||json!(self.source.namespace()));
        handle.entry("revision").or_insert_with(||json!(self.source.revision()));
        let handle=Value::Object(handle);
        if inputs.get("documentSource").is_some_and(|value|!value.is_null()&&*value!=handle){return Err("E_CONFLICT: explicit document source differs from actual selected document".into());}
        let mut selected_units=Vec::new();
        // A selected literal range is a protected correction, not permission
        // to reconstruct the whole document. Bind the exact scalar interval
        // to the existing native document and its original structural plan.
        let mut selected_span=None;
        if let Some(range)=selection.get("textRange"){
            let range:operative::text::Selection=serde_json::from_value(range.clone())?;
            let(start,end,units)=operative::text::absolute_revision_range(&record,&range,b)?;
            selected_units=units;
            selected_span=Some((start,end));
            if contract.inputs.contains_key("revisionEditSpans"){
                let spans=json!([{"start":start,"end":end,"source":range.text}]);
                if inputs.get("revisionEditSpans").is_some_and(|value|!value.is_null()&&value.as_array().is_none_or(|rows|!rows.is_empty())&&*value!=spans){
                    return Err("E_CONFLICT: explicit edit ranges differ from the selected exact native text".into());
                }
                inputs.insert("revisionEditSpans".into(),spans);
            }
        }
        if inputs.get("documentRevisionUnits").is_some_and(|value|value.as_array().is_none_or(|rows|!rows.is_empty())&&*value!=json!(selected_units)){
            return Err("E_CONFLICT: explicit revision units differ from selected actual text".into());}
        if let Some((start,end))=selected_span{
            if !["protectedSpans","documentPlan","documentRevisionUnits","documentSourcePointer"].iter().all(|role|contract.inputs.contains_key(*role)){
                return Err("E_CAPABILITY: actual document producer lacks its protected structural revision contract".into());
            }
            if body["coordinateSystem"]!="unicode-scalar"{return Err("E_TYPE: actual document scalar coordinates".into());}
            let text=body["text"].as_str().ok_or("E_TYPE: retained document text")?;
            let mut extent=0u64;
            for _ in text.chars(){extent=extent.checked_add(1).ok_or("E_LIMIT: retained document scalar extent")?;if extent%4096==0{b.charge(4096,0)?;}}
            b.charge(extent%4096+1,0)?;
            if start>=end||end>extent{return Err("E_SCOPE: selected document correction exceeds its literal source".into());}
            let mut guards=match inputs.get("protectedSpans"){
                None|Some(Value::Null)=>Vec::new(),
                Some(Value::Array(rows))=>rows.clone(),
                _=>return Err("E_TYPE: protected document source spans".into()),
            };
            // Preserve any earlier source protection and add the complement of
            // the owner's exact selected interval using existing typed guards.
            for historical in [&body["protected"],&body["structuralRevision"]["protected"]]{
                if let Some(rows)=historical.as_array(){for row in rows{
                    b.charge(1,0)?;
                    let a=row["start"].as_u64().ok_or("E_INTEGRITY: previous protected scalar start")?;
                    let z=row["end"].as_u64().ok_or("E_INTEGRITY: previous protected scalar end")?;
                    if a>z||z>extent{return Err("E_INTEGRITY: previous protection exceeds the current source".into());}
                    // Historical piece identifiers and original offsets belong
                    // to the preceding revision. Retain its exact current
                    // protection and literal witness, not its obsolete IDs.
                    let mut guard=json!({"start":a,"end":z});
                    if let Some(source)=row.get("source"){guard["source"]=source.clone();}
                    if !guards.contains(&guard){guards.push(guard);}
                }}
            }
            for(a,z)in [(0,start),(end,extent)]{
                if a<z&&!guards.iter().any(|guard|guard["start"].as_u64()==Some(a)&&guard["end"].as_u64()==Some(z)){
                    guards.push(json!({"start":a,"end":z}));
                }
            }
            let mut plan=body["documentPlan"].clone();
            let units=plan["units"].as_array_mut().ok_or("E_INCOMPLETE: actual source document outline")?;
            let instruction=inputs.get("instruction").and_then(Value::as_str).unwrap_or("").trim();
            // The producer already accepts the actual document plan. Retain
            // every identity, order, dependency and evidence obligation. Only
            // selected unit instructions may change; dependency rechecks and
            // native literal guard validation still run in the producer.
            for unit in units{
                b.charge(1,0)?;
                if selected_units.iter().any(|id|*id==unit["id"])&&!instruction.is_empty(){
                    unit["instruction"]=json!(instruction);
                }
            }
            if inputs.get("documentPlan").is_some_and(|given|!given.is_null()&&*given!=plan){
                return Err("E_PERMISSION: localized document correction cannot replace the retained structural plan".into());
            }
            let guard_value=json!(guards);
            let derived=crate::native_program::value_bytes(&plan,b.limits.memory_bytes,0)?.checked_add(
                crate::native_program::value_bytes(&guard_value,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: protected document request")?;
            b.charge(derived.div_ceil(32)+1,0)?;
            inputs.insert("documentPlan".into(),plan);
            inputs.insert("protectedSpans".into(),guard_value);
        }
        inputs.insert("documentSource".into(),handle);inputs.insert("documentSourcePointer".into(),json!(root));
        inputs.insert("documentRevisionUnits".into(),json!(selected_units));
        // The entire retained document is read through its unchanged scope.
        // Selecting a passage creates neither canonical edit nor wider leases.
        Ok(())
    }
    fn action_record(&self,source:&PackageSnapshot,kind:&str,id:&str,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if source.namespace()==self.source.namespace()&&source.revision()==self.source.revision(){
            return source.record(kind,id,b)?.ok_or_else(||"E_REFERENT: native action declaration".into());
        }
        let mut request=json!({"namespace":source.namespace(),"revision":source.revision(),"operation":"get","kind":kind,"id":id});
        for key in ["lease","lease_epoch","generation"]{if let Some(value)=q.get(key){request[key]=value.clone();}}
        let result=self.query_metered(&request,b,cancel.clone())?;
        let records=result["records"].as_array().filter(|rows|rows.len()==1).ok_or("E_PERMISSION: native action declaration is not readable in this scope")?;
        Ok(records[0].clone())
    }
    pub(super) fn ordinary_action_binding(&self,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(PackageSnapshot,Value,Value,Value,String)>{
        let namespace=q["namespace"].as_str().unwrap_or(self.source.namespace());
        let revision=q["revision"].as_str().unwrap_or(self.source.revision());
        let source=PackageSnapshot::new(self.source_at(namespace,revision)?);
        let object=self.action_record(&source,"objects",operative::field(q,"object")?,q,b,cancel)?;
        let action=object["payload"]["actions"].get(operative::field(q,"action")?).ok_or("E_REFERENT: actual native action")?.clone();
        let operation=action["operation"].as_str().or_else(||action.as_str()).ok_or("E_TYPE: actual action operation")?.to_owned();
        let export=source.reader.manifest().manifest.exports.get(&operation).ok_or("E_CAPABILITY: derivative action needs its actual exported mechanism")?;
        let mechanism=self.action_record(&source,"mechanisms",&export.object.to_string(),q,b,cancel)?;
        if action["taskOperation"].is_string()||mechanism["payload"]["continuationProtocol"]=="asterion.continuation/1"{
            return Err("E_CAPABILITY: resumable action uses its authenticated task interface".into());
        }
        let extent=crate::native_program::value_bytes(&object,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(&mechanism,b.limits.memory_bytes,0)?)
            .filter(|value|*value<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: ordinary action declaration retention")?;
        b.charge(extent.div_ceil(32)+1,0)?;Ok((source,object,action,mechanism,operation))
    }
    // A matched visual study is a native operation over two actual producer
    // calls. Derive controls from the signed underlying production action;
    // nested request maps are never a free-form JSON or authority editor.
    pub(super) fn visual_study_form(&self,source:&PackageSnapshot,payload:&Value,operation:&str,b:&mut Budget<'_>)->Result<Value>{
        let Some(suffix)=operation.strip_prefix("study/visual/")else{return Ok(Value::Null);};
        if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision(){
            return Err("E_PERMISSION: open the study's actual producer before preparing its matched inputs".into());
        }
        let base_contract:operative::contracts::Contract=serde_json::from_value(payload["contextualOperations"]["baselineInputs"]["contract"].clone())?;
        let candidate_contract:operative::contracts::Contract=serde_json::from_value(payload["contextualOperations"]["candidateInputs"]["contract"].clone())?;
        let fingerprint=base_contract.fingerprint()?;
        if !base_contract.effects.is_empty()||candidate_contract.fingerprint()?!=fingerprint{
            return Err("E_TYPE: matched study requires the same read-only production contract".into());
        }
        let production=format!("produce/{suffix}");
        let export=source.reader.manifest().manifest.exports.get(&production).ok_or("E_INCOMPLETE: actual matched study producer")?;
        let mechanism=source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: matched producer mechanism")?;
        let durable=mechanism["payload"]["continuationProtocol"]=="asterion.continuation/1";
        let actual:operative::contracts::Contract=serde_json::from_value(if durable{mechanism["payload"]["requestContract"].clone()}else{mechanism["payload"]["contract"].clone()})?;
        if actual.fingerprint()?!=fingerprint{
            return Err("E_TYPE: matched study requires its exact independently exported production request contract".into());
        }
        if durable&&(payload["contextualOperations"]["baselineInputs"]["defaults"]!=mechanism["payload"]["requestDefaults"]||
            payload["contextualOperations"]["candidateInputs"]["defaults"]!=mechanism["payload"]["requestDefaults"]){
            return Err("E_INTEGRITY: durable study baseline and candidate defaults differ from actual producer".into());
        }
        let root=source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: study producer profile")?;
        let root=source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: study producer profile record")?;
        let mut found=None;
        for id in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.charge(1,0)?;
            let record=source.record("objects",id.as_str().ok_or("E_TYPE: native production object")?,b)?.ok_or("E_REFERENT: native production declaration")?;
            for action in record["payload"]["actions"].as_object().into_iter().flat_map(|actions|actions.values()){
                if if durable{action["taskOperation"]!=production}else{action["operation"]!=production}{continue;}
                if found.is_some(){return Err("E_AMBIGUOUS: matched producer has multiple production declarations".into());}
                found=Some((record["payload"].clone(),action["inputs"].clone()));
            }
        }
        let (producer,fixed)=found.ok_or("E_INCOMPLETE: actual production interface for matched study")?;
        let shared=payload["contextualOperations"]["sharedVisualKnowledge"]["roles"].clone();
        if !shared.is_null(){
            let roles=shared.as_array().ok_or("E_TYPE: actual shared visual Knowledge roles")?;
            let expected=["characterSelections","characterSources","styleKnowledgeSource","styleSelection","themeSelection","themeSource"];
            if !durable||!production.starts_with("produce/high-resolution-task/")||
                payload["cooperationSlots"]!=producer["cooperationSlots"]||
                roles.len()!=expected.len()||!expected.iter().all(|role|roles.iter().any(|entry|entry==*role)&&
                    actual.inputs.contains_key(*role)&&fixed.get(*role).is_none()){
                return Err("E_BINDING: matched-study Knowledge must be the same authorized inputs to its actual tiled producer".into());
            }
        }
        let mut defaults=serde_json::Map::new();
        for row in [&mechanism["payload"]["inputDefaults"],&producer["inputDefaults"],&mechanism["payload"]["requestDefaults"],&fixed]{
            if let Some(fields)=row.as_object(){for(name,value)in fields{
                if actual.inputs.contains_key(name){defaults.insert(name.clone(),value.clone());}
            }}
        }
        let declared=contextual_parameter_controls(&producer,&actual,&defaults,&fixed,b)?;
        let mut controls=Vec::new();let mut paired=Vec::new();let mut seen=BTreeSet::new();
        for control in declared.as_array().into_iter().flatten(){
            let role=operative::field(control,"id")?;
            if !actual.inputs.contains_key(role)||fixed.get(role).is_some()||matches!(role,"seed"|"revision"|"namespace"|"nativeInputs"|"nativeProtection"|"nativeEdit"|"instruction")||
                shared.as_array().is_some_and(|roles|roles.iter().any(|entry|entry==role))||
                payload["contextualOperations"]["changedInputRoles"]["choices"].as_array().is_none_or(|rows|!rows.iter().any(|row|row==role)){
                continue;
            }
            if !matches!(control["type"].as_str(),Some("number"|"integer"|"choice"|"boolean"|"text")){
                continue;
            }
            if !seen.insert(role.to_owned()){return Err("E_TYPE: duplicate actual matched-study control".into());}
            controls.push(control.clone());
        }
        // Production instruction is a legitimate producer input. It is not
        // a substitute for the separately available signed visual controls.
        if actual.inputs.contains_key("instruction")&&fixed.get("instruction").is_none()&&payload["contextualOperations"]["changedInputRoles"]["choices"].as_array().is_some_and(|rows|rows.iter().any(|row|row=="instruction")){
            controls.push(json!({"id":"instruction","type":"text","label":"Production direction","default":"","maximumCharacters":8192}));
        }
        for control in &controls{
            for side in ["Baseline","Candidate"]{
                let role=operative::field(control,"id")?;
                let mut field=control.clone();
                field["id"]=json!(format!("study.{side}.{role}"));
                field["label"]=json!(format!("{side}: {}",control["label"].as_str().unwrap_or(role)));
                if let Some(value)=defaults.get(role){field["default"]=value.clone();}
                paired.push(field);
            }
        }
        let slots=if actual.inputs.contains_key("nativeInputs") {producer["inputSlots"].clone()}else{json!([])};
        let result=json!({"producer":production,"contract":actual,"fingerprint":fingerprint,"defaults":defaults,
            "controls":controls,"pairedControls":paired,"inputSlots":slots,"fixed":fixed,"durable":durable,"sharedVisualKnowledge":shared});
        b.output(&result)?;Ok(result)
    }

    pub(super) fn bind_visual_study(&self,form:&Value,inputs:&mut serde_json::Map<String,Value>,namespace:&str,revision:&str,seed:&Value,b:&mut Budget<'_>)->Result<()>{
        if form.is_null(){return Ok(());}
        let contract:operative::contracts::Contract=serde_json::from_value(form["contract"].clone())?;
        let controls=form["controls"].as_array().ok_or("E_TYPE: actual study controls")?;
        // Compatible/current offers and selected Style subject authority
        // were validated by the ordinary action. No side can override them.
        let mut shared=Vec::new();let mut shared_bytes=0u64;
        for row in form["sharedVisualKnowledge"].as_array().into_iter().flatten(){
            let role=row.as_str().ok_or("E_TYPE: actual shared Knowledge input role")?;
            let value=inputs.get(role).ok_or("E_INCOMPLETE: shared matched-study Knowledge input")?;
            let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes/8,0)?;
            shared_bytes=shared_bytes.checked_add(extent).and_then(|n|n.checked_add(role.len()as u64+512))
                .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_LIMIT: matched-study shared Knowledge")?;
            b.charge(extent.div_ceil(16)+1,0)?;
            shared.push((role,value));
        }
        let _copy=if shared_bytes==0{None}else{Some(self.reserve_external(shared_bytes.checked_mul(3).ok_or("E_LIMIT: shared visual Knowledge copies")?)?)};
        let mut sides=Vec::new();
        for side in ["baselineInputs","candidateInputs"]{
            let selected=inputs.get(side).and_then(Value::as_object).ok_or("E_INCOMPLETE: prepare both sides of the actual study")?;
            let mut values=form["defaults"].as_object().cloned().ok_or("E_TYPE: signed production defaults")?;
            for (role,value) in selected{
                b.charge(1,0)?;
                // Independently frozen technical plans may retain exact host
                // pins. Echoing those pins cannot retarget the signed action.
                if matches!(role.as_str(),"namespace"|"revision"|"seed"){
                    let matches=match role.as_str(){
                        "namespace"=>value.as_str()==Some(namespace),"revision"=>value.as_str()==Some(revision),_=>value==seed,
                    };
                    if !matches{return Err("E_BINDING: matched-study side differs from its actual receiver or common seed".into());}
                    continue;
                }
                if role=="nativeInputs"&&contract.inputs.contains_key(role)&&form["fixed"].get(role).is_none(){
                    if !value.is_object(){return Err("E_TYPE: study originals must be actual named native input handles".into());}
                }else{
                    let control=controls.iter().find(|row|row["id"]==*role).ok_or("E_PERMISSION: study inputs must be chosen from its actual producer controls")?;
                    let valid=match control["type"].as_str(){
                        Some("number"|"integer")=>value.as_f64().is_some_and(|number|number.is_finite()&&
                            (control["type"]!="integer"||number.fract()==0.0)&&
                            control["minimum"].as_f64().is_none_or(|lower|number>=lower)&&
                            control["maximum"].as_f64().is_none_or(|upper|number<=upper)),
                        Some("choice")=>control["options"].as_array().is_some_and(|rows|rows.iter().any(|row|row["value"]==*value)),
                        Some("boolean")=>value.is_boolean(),
                        Some("text")=>value.as_str().is_some_and(|text|(text.chars().count()as u64)<=control["maximumCharacters"].as_u64().unwrap_or(8192)),
                        _=>false
                    };
                    if !valid&&!(value.is_null()&&control["nullable"]==true){return Err("E_RANGE: actual matched-study control outside its signed domain".into());}
                }
                values.insert(role.clone(),value.clone());
            }
            values.extend(shared.iter().map(|(role,value)|(role.to_string(),Value::clone(*value))));
            if contract.inputs.contains_key("seed"){values.insert("seed".into(),seed.clone());}
            if contract.inputs.contains_key("namespace"){values.insert("namespace".into(),json!(namespace));}
            if contract.inputs.contains_key("revision"){values.insert("revision".into(),json!(revision));}
            for role in contract.inputs.keys(){values.entry(role.clone()).or_insert(Value::Null);}
            let values=Value::Object(values);
            operative::contracts::require_all(&contract.preconditions,&values,b)?;
            sides.push(values);
        }
        if sides[0]["nativeInputs"]!=sides[1]["nativeInputs"]{
            return Err("E_SCOPE: matched study originals must be identical across both sides".into());
        }
        let changed=controls.iter().filter_map(|control|{
            let role=control["id"].as_str()?;
            (sides[0][role]!=sides[1][role]).then_some(role.to_owned())
        }).collect::<Vec<_>>();
        let historical=inputs.get("baselineSource").filter(|value|!value.is_null());
        if let Some(handle)=historical{
            if form["durable"]==true{return Err("E_SCOPE: this durable paired study uses its own exact current producer".into());}
            if !changed.is_empty()||handle["namespace"]!=namespace||handle["revision"]==revision||handle["operation"]!=form["producer"]{
                return Err("E_SCOPE: historical matched study requires the same producer and identical controls".into());
            }
        }else if changed.is_empty(){
            return Err("E_INCOMPLETE: choose a different actual production control for the matched candidate".into());
        }
        // The native producer re-executes both inputs and independently
        // retains the actual PNG and construction; no preview substitution.
        inputs.insert("baselineInputs".into(),sides.remove(0));
        inputs.insert("candidateInputs".into(),sides.remove(0));
        inputs.insert("changedInputRoles".into(),json!(changed));
        Ok(())
    }

    // Select a technical restoration without changing either retained raster or
    // publishing a file revision. The opened producer authorizes this exact raw
    // baseline and objective; a distinct trusted reviewer measures the actual
    // pair. Neither the edit producer nor an unsigned caller chooses the result.
    fn select_independent_refinement(&mut self, q: &Value, pair: &Value, b: &mut Budget<'_>) -> Result<Value> {
        let policy_envelope = &q["refinementPolicy"];
        let review_envelope = &q["refinementReview"];
        let policy = &policy_envelope["body"];
        let review = &review_envelope["body"];
        let limit=self.available_memory()?.min(b.limits.memory_bytes);
        let (offered,scratch)=refinement_authority_workspace(&[policy_envelope,review_envelope],limit,8192)?;
        let _scratch=self.reserve_external(scratch)?;
        let manifest = self.source.reader.manifest();
        let owner = self.source.namespace();
        let owner_ns = NamespaceId::from_str(owner)?;
        let owner_key = decode_hex::<32>(operative::field(&policy_envelope["proof"], "publicKey")?)?;
        if policy["schema"] != "asterion.retained-raster-refinement-policy/1" || policy["profile"] != pair["profile"]
            || policy["rawBaseline"] != pair["rawBaseline"] || policy["extent"] != pair["extent"]
            || policy.get("comparisonGrid") != pair.get("comparisonGrid")
            || !manifest.signatures.iter().any(|signature| {
                signature.key == owner_key && signature.scope.namespace == owner_ns
                    && signature.scope.purpose == "revision.publish"
                    && signature.scope.epoch >= self.trust.minimum_epoch.get(&owner_ns).copied().unwrap_or(0)
            }) {
            return Err("E_AUTHORITY: refinement policy must bind the actual signed producer and immutable raw raster".into());
        }
        let reviewer = operative::field(policy, "reviewerNamespace")?;
        let reviewer_ns = NamespaceId::from_str(reviewer)?;
        let review_key = decode_hex::<32>(operative::field(&review_envelope["proof"], "publicKey")?)?;
        let review_epoch = policy["reviewerEpoch"].as_u64().ok_or("E_AUTHORITY: authorized review epoch")?;
        if reviewer_ns == owner_ns || manifest.signatures.iter().any(|signature| signature.key == review_key)
            || self.trust.keys.get(&owner_ns).is_some_and(|keys| keys.contains(&review_key))
            || decode_hex::<32>(operative::field(policy, "reviewerKey")?)? != review_key
            || review_epoch < self.trust.minimum_epoch.get(&reviewer_ns).copied().unwrap_or(0) {
            return Err("E_AUTHORITY: a distinct current independent restoration reviewer is required".into());
        }
        let from = policy["validFrom"].as_u64().ok_or("E_AUTHORITY: refinement authority start")?;
        let until = policy["expiresAt"].as_u64().ok_or("E_AUTHORITY: refinement authority expiry")?;
        if from > self.now || self.now >= until {
            return Err("E_AUTHORITY: refinement review authority is not currently valid".into());
        }
        let reviewed = review["measuredAt"].as_u64().ok_or("E_EVIDENCE: time of independent measurement")?;
        let reference = operative::field(policy, "referenceSha256")?;
        decode_hex::<32>(reference)?;
        let truth = operative::field(policy, "truthDigest")?;
        decode_hex::<32>(truth)?;
        let minimum = policy["minimumCodeImprovement"].as_u64().filter(|n| *n > 0)
            .ok_or("E_EVIDENCE: independently authorized positive improvement floor")?;
        b.charge(offered.checked_mul(12).and_then(|n| n.checked_add(12_800_000))
            .ok_or("E_LIMIT: independent refinement verification work")?, 0)?;
        let policy_digest = verify_statement(&self.trust, owner, REFINEMENT_POLICY_DOMAIN, policy, &policy_envelope["proof"])?;
        let pair_digest = operative::digest(REFINEMENT_PAIR_DOMAIN, pair)?;
        let measurement = &review["measurement"];
        if review["schema"] != "asterion.retained-raster-refinement-review/1"
            || review["policyDigest"] != policy_digest || review["pairDigest"] != pair_digest
            || review.get("comparisonGrid") != pair.get("comparisonGrid")
            || review["truthDigest"] != truth || review["referenceSha256"] != reference
            || review["reviewerEpoch"].as_u64() != Some(review_epoch)
            || reviewed < from || reviewed > self.now || reviewed >= until || !measurement.is_object() {
            return Err("E_BINDING: independent restoration review does not bind this exact pair, policy and reference".into());
        }
        let assessment_digest = verify_statement(&self.trust, reviewer, REFINEMENT_REVIEW_DOMAIN, review, &review_envelope["proof"])?;
        let area = pair["extent"][0].as_u64().zip(pair["extent"][1].as_u64())
            .and_then(|(w,h)| w.checked_mul(h)).ok_or("E_LIMIT: retained restoration canvas area")?;
        let readback=review.get("referenceReadback");
        if let Some(readback)=readback{
            if !readback.as_object().is_some_and(|fields|fields.len()==5)
                || readback["sha256"]!=reference || readback["extent"]!=pair["extent"]
                || readback["sampleFormat"]!="rgba16-expanded"
                || !readback["sampleCount"].as_u64().is_some_and(|n|n>0&&n<=area)
                || readback["sampleCount"]!=measurement["referenceSamples"] {
                return Err("E_EVIDENCE: independent restoration review did not reopen its exact withheld reference samples".into());
            }
            decode_hex::<32>(operative::field(readback,"decodedRgbaSha256")?)?;
        }
        // Historical signed reviews remain readable, but a digest and
        // detached enrollment codes alone cannot promote a refinement.
        let wins = readback.is_some()
            && refinement_candidate_wins(measurement, area, minimum, pair["comparisonState"] == "exact-encoded-tie")?;
        let member = if wins {&pair["candidate"]} else {&pair["rawBaseline"]};
        let selection = json!({"namespace":member["namespace"],"revision":member["revision"],"object":member["object"]});
        let scope=if pair.get("comparisonGrid").is_some(){"frozen-proportional-enlargement-technical-restoration"}else{"frozen-same-canvas-technical-restoration"};
        let mut answer = json!({"schema":"asterion.retained-raster-refinement-selection/1",
            "selection":selection,"selected":member,"rawBaseline":pair["rawBaseline"],"candidate":pair["candidate"],
            "scope":scope,"candidateSelected":wins,
            "reason":if wins {"strict-measured-fidelity-improvement"} else {"immutable-raw-fallback"},
            "pairDigest":pair_digest,"policyDigest":policy_digest,"reviewDigest":assessment_digest,
            "canonicalPublication":false,"ownerAcceptance":"not-observed"});
        if let Some(grid)=pair.get("comparisonGrid"){answer["comparisonGrid"]=grid.clone();}
        b.output(&answer)?;
        b.check()?;
        // A visible host may need to await this independent verification
        // without changing a different view if the owner navigates meanwhile.
        if q["updateViewSelection"] != false {
            if self.view_state["selected"] != selection {
                for axis in ["detailScroll","imagePanX","imagePanY","palettePage","legendPage"] {
                    self.view_state[axis] = json!(0);
                }
            }
            self.view_state["selected"] = selection;
        }
        Ok(answer)
    }

    // Reopen and verify each alternative through the ordinary pair producer.
    // Reviewers must have used the one owner-signed immutable objective.
    // This never applies a candidate or changes selection during verification.
    fn select_independent_refinement_set(&mut self, q: &Value, b: &mut Budget<'_>, cancel: Arc<AtomicBool>) -> Result<Value> {
        let candidates = q["refinementCandidates"].as_array().filter(|items| (2..=6).contains(&items.len()))
            .ok_or("E_LIMIT: independently reviewed refinement alternatives must number from two through six")?;
        let limit=self.available_memory()?.min(b.limits.memory_bytes);
        let (offered,scratch)=refinement_authority_workspace(&[&q["refinementCandidates"],&q["refinementPolicy"]],limit,32768)?;
        let _scratch=self.reserve_external(scratch)?;
        b.charge(offered.div_ceil(16).checked_add(1).ok_or("E_LIMIT: independent refinement roster work")?,0)?;
        let mut seen = BTreeSet::new();
        let mut ranking = RefinementRanking::default();
        let mut baseline: Option<Value> = None;
        let mut reference_raster: Option<&Value> = None;
        let mut alternatives = Vec::with_capacity(candidates.len());
        let policy = &q["refinementPolicy"];
        let policy_digest = operative::digest(REFINEMENT_POLICY_DOMAIN, &policy["body"])?;
        for (index, item) in candidates.iter().enumerate() {
            if !item.as_object().is_some_and(|fields| fields.len() == 2) || !item["refinementReview"].is_object() {
                return Err("E_TYPE: exact refinement candidate and review envelope required".into());
            }
            let candidate = operative::field(item, "candidateObject")?;
            if !seen.insert(candidate) {
                return Err("E_SCOPE: refinement alternatives must be distinct retained outputs".into());
            }
            let request = json!({"method":"nativeResultCorrection","operation":"selectIndependentRefinement",
                "namespace":q["namespace"],"revision":q["revision"],"object":q["object"],
                "candidateObject":candidate,"refinementPolicy":policy,"refinementReview":item["refinementReview"],
                "updateViewSelection":false});
            let verified = self.result_correction(&request, b, cancel.clone())?;
            if verified["schema"] != "asterion.retained-raster-refinement-selection/1"
                || verified["policyDigest"] != policy_digest || verified["candidate"]["object"] != candidate {
                return Err("E_BINDING: refinement alternative did not yield an exact native verification".into());
            }
            match baseline.as_ref() {
                Some(first) if first != &verified["rawBaseline"] =>
                    return Err("E_BINDING: refinement alternatives do not share the exact retained raw image".into()),
                None => baseline = Some(verified["rawBaseline"].clone()),
                _ => {}
            }
            let admissible = verified["candidateSelected"] == true;
            if admissible {
                let review=&item["refinementReview"]["body"];
                let current=&review["referenceReadback"]["decodedRgbaSha256"];
                if reference_raster.is_some_and(|expected|expected!=current){
                    return Err("E_EVIDENCE: refined alternatives did not reopen the same withheld reference raster".into());
                }
                reference_raster=Some(current);
                ranking.observe(index, &review["measurement"])?;
            }
            alternatives.push(json!({"candidate":verified["candidate"],"individuallyAdmissible":admissible,
                "pairDigest":verified["pairDigest"],"reviewDigest":verified["reviewDigest"]}));
        }
        let raw = baseline.ok_or("E_INCOMPLETE: immutable raw ranking baseline")?;
        let winner = ranking.winner();
        let selected = match winner { Some(index) => &alternatives[index]["candidate"], None => &raw };
        let selection = json!({"namespace":selected["namespace"],"revision":selected["revision"],"object":selected["object"]});
        let grid=policy["body"].get("comparisonGrid");
        let scope=if grid.is_some(){"frozen-proportional-enlargement-technical-restoration"}else{"frozen-same-canvas-technical-restoration"};
        let mut answer = json!({"schema":"asterion.retained-raster-refinement-set-selection/1",
            "selection":selection,"selected":selected,"rawBaseline":raw,"alternatives":alternatives,
            "scope":scope,"candidateSelected":winner.is_some(),
            "policyDigest":policy_digest,"reason":if winner.is_some() {"unique-best-measured-fidelity"}
                else if ranking.tied {"tied-best-immutable-raw-fallback"} else {"immutable-raw-fallback"},
            "canonicalPublication":false,"ownerAcceptance":"not-observed"});
        if let Some(grid)=grid{answer["comparisonGrid"]=grid.clone();}
        b.output(&answer)?;
        b.check()?;
        if q["updateViewSelection"] != false && self.view_state["selected"] != selection {
            for axis in ["detailScroll","imagePanX","imagePanY","palettePage","legendPage"] {
                self.view_state[axis] = json!(0);
            }
            self.view_state["selected"] = selection;
        }
        Ok(answer)
    }

    // The host chooses only an existing retained raster and a spatial scope.
    // The file's enrolled visual localization and production operations still
    // decide the actual edit; the explicit mask can only reduce their scope.
    pub(super) fn result_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.foreign_request(q)||q["hostView"]==true||q["outputView"]==true||
            q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){
            return Err("E_PERMISSION: correction needs its exact locally owned producer view".into());
        }
        let profile=match self.source.reader.manifest().manifest.profile{
            Some(Profile::Executable(1))=>"E01",Some(Profile::Executable(2))=>"E02",
            _=>return Ok(json!({"available":false,"reason":"no-enrolled-raster-correction-contract"})),
        };
        if q["method"] == "nativeResultCorrection" && q["operation"] == "selectIndependentRefinementSet" {
            return self.select_independent_refinement_set(q, b, cancel);
        }
        let id=operative::field(q,"object")?;
        let Some(record)=self.generated.get(id)else{return Ok(json!({"available":false,"reason":"not-a-retained-result"}))};
        let native=&record["payload"];
        if record["type"]!="media:image"||native["role"]!="executable.results"||native["mime"]!="image/png"{
            return Ok(json!({"available":false,"reason":"not-a-retained-raster-result"}));
        }
        let resource=operative::field(native,"resource")?;
        let construction=operative::field(native,"construction")?;
        let actual=self.generated.get(construction).ok_or("E_INCOMPLETE: original retained construction")?;
        let retained=&actual["payload"];
        if !retained_raster_construction(actual,profile,self.source.revision()){
            return Ok(json!({"available":false,"reason":"this-construction-needs-its-own-structural-correction-contract"}));
        }
        let info=self.resource_info_bounded(resource,b)?;
        if !self.artifacts.contains_key(resource)||info["mime"]!="image/png"||info["construction"]!=construction{
            return Err("E_INTEGRITY: result does not bind its own actual retained raster".into());
        }
        for (identity,payload) in [(id,native),(construction,retained),(resource,&info)]{
            self.retained_output_right(identity,payload,"local")?;
            self.check_output_retention(&payload["consumption"],"local",&cancel)?;
        }
        let raw_digest=info["sha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit()))
            .ok_or("E_BINDING: exact retained original raster digest")?;
        let raw_baseline=json!({"object":id,"construction":construction,"resource":resource,
            "namespace":self.source.namespace(),"revision":self.source.revision(),"sha256":raw_digest,
            "replacement":"not-authorized"});
        let width=native["width"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual result width")?;
        let height=native["height"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual result height")?;
        // The qualification alias cannot enter the edit invocation branch,
        // even if the request supplies an unrelated operation.
        let select = q["method"] == "nativeResultCorrection" && q["operation"] == "selectIndependentRefinement";
        if q["method"]=="nativeRefinementComparison"||q["operation"]=="prepareIndependentComparison"||select{
            let candidate_id=operative::field(q,"candidateObject")?;
            if candidate_id==id{return Err("E_SCOPE: comparison needs a distinct retained correction candidate".into());}
            let candidate=self.generated.get(candidate_id).ok_or("E_REFERENT: actual retained correction candidate")?;
            let candidate_payload=&candidate["payload"];
            if candidate["type"]!="media:image"||candidate_payload["role"]!="executable.results"||candidate_payload["mime"]!="image/png"{
                return Err("E_SCOPE: refinement comparison needs exact retained raster results".into());
            }
            let target=[candidate_payload["width"].as_u64().ok_or("E_TYPE: actual candidate width")?,
                candidate_payload["height"].as_u64().ok_or("E_TYPE: actual candidate height")?];
            let grid=if target==[width,height]{None}else{Some(proportional_enlargement_grid([width,height],target)?)};
            let candidate_resource=operative::field(candidate_payload,"resource")?;
            let candidate_construction=operative::field(candidate_payload,"construction")?;
            if candidate_resource==resource||candidate_construction==construction{
                return Err("E_INTEGRITY: correction candidate must retain its own construction and artifact".into());
            }
            let child=self.generated.get(candidate_construction).ok_or("E_INCOMPLETE: retained correction candidate construction")?;
            let child_payload=&child["payload"];
            let lineage=match &grid{
                Some(grid)=>retained_enlargement_uses_raw(&raw_baseline,candidate_payload,child_payload,grid),
                None=>refinement_uses_raw_baseline(&raw_baseline,candidate_payload,child_payload),
            };
            if !retained_raster_construction(child,profile,self.source.revision())||!lineage{
                return Err("E_BINDING: retained correction or enlargement does not originate from this exact raw raster".into());
            }
            let candidate_info=self.resource_info_bounded(candidate_resource,b)?;
            if !self.artifacts.contains_key(candidate_resource)||candidate_info["mime"]!="image/png"||
                candidate_info["construction"]!=candidate_construction{
                return Err("E_INTEGRITY: actual correction candidate does not bind its retained artifact".into());
            }
            for(identity,payload)in [(candidate_id,candidate_payload),(candidate_construction,child_payload),(candidate_resource,&candidate_info)]{
                self.retained_output_right(identity,payload,"local")?;
                self.check_output_retention(&payload["consumption"],"local",&cancel)?;
            }
            let candidate_digest=operative::field(&candidate_info,"sha256")?;
            decode_hex::<32>(candidate_digest)?;
            let exact_tie=candidate_digest==raw_digest;
            let mut response=json!({"schema":"asterion.retained-raster-refinement-comparison/1","profile":profile,
                "extent":target,"rawBaseline":raw_baseline,
                "candidate":{"object":candidate_id,"construction":candidate_construction,"resource":candidate_resource,
                    "namespace":self.source.namespace(),"revision":self.source.revision(),"sha256":candidate_digest},
                "selected":{"object":id,"sha256":raw_digest},
                "comparisonState":if exact_tie{"exact-encoded-tie"}else{"requires-independent-measurement"},
                "requiredEvidence":{"actualDecodedSamples":true,"independentlyFrozenEditableRegion":true,
                    "exactProtectedAlphaAndColorPreservation":true,"strictReferenceImprovement":true},
                "candidatePromoted":false,"canonicalPublication":false});
            if let Some(grid)=grid{response["comparisonGrid"]=grid;}
            if select {
                return self.select_independent_refinement(q, &response, b);
            }
            b.output(&response)?;return Ok(response);
        }
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual producer profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual producer profile record")?;
        let mut choices=Vec::new();
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.charge(1,0)?;
            let object=object.as_str().ok_or("E_TYPE: actual production object")?;
            let declaration=self.source.record("objects",object,b)?.ok_or("E_REFERENT: production interface")?;
            let payload=&declaration["payload"];
            // The high-resolution producer owns sparse runs, source decoding,
            // source extent admission and independently checked final PNG.
            // A dense raster mask is neither required nor allowed here.
            let tiled=payload.pointer("/contextualOperations/nativeEdit").unwrap_or(&Value::Null);
            if tiled["schema"]=="asterion.image-region-correction/1"&&tiled["input"]=="nativeEdit"&&tiled["sourceRole"]=="source"&&
                tiled["requiresOriginalExtent"]==true&&tiled["coordinateFrame"]=="EXIF-oriented-original-pixels"&&
                self.task_runtime.as_ref().is_some_and(|host|host["taskGrant"]==true&&host["executionAuthorized"]==true&&host["directRetention"]!=true){
                for(action,signed)in payload["actions"].as_object().into_iter().flatten(){
                    if signed["continuationProtocol"]!="asterion.continuation/1"||!signed["taskOperation"].is_string(){continue;}
                    let binding=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action});
                    let(_,_,signed,mechanism,_)=self.action_task_binding(&binding,b)?;
                    let request=mechanism["payload"].get("requestContract").or_else(||signed.get("requestContract")).ok_or("E_INCOMPLETE: actual high-resolution request contract")?;
                    let contract:operative::contracts::Contract=serde_json::from_value(request.clone())?;
                    if !contract.effects.is_empty()||!["nativeInputs","nativeEdit","width","height","nativeReferenceMode","nativeProtection","nativeConstruction","instruction","seed"].iter().all(|role|contract.inputs.contains_key(*role))||
                        signed["inputs"].as_object().is_some_and(|fields|["nativeInputs","nativeEdit","width","height","nativeReferenceMode","nativeProtection","nativeConstruction","instruction","seed"].iter().any(|role|fields.contains_key(*role))){
                        continue;
                    }
                    let source_slot=payload["inputSlots"].as_array().and_then(|slots|slots.iter().find(|slot|slot["id"]=="source"));
                    if source_slot.and_then(|slot|slot["maxBytes"].as_u64()).is_none_or(|maximum|info["size"].as_u64().is_none_or(|size|size>maximum)){continue;}
                    choices.push(json!({"object":object,"action":action,"title":payload["title"],"execution":"task",
                        "scope":"native-sparse-image-region-correction","supportsPreserveSourceAlpha":tiled["preserveSourceAlpha"]==true,
                        "enlargementTarget":retained_enlargement_target([width,height],&tiled["retainedEnlargement"]),
                        "supportsLocalGrade":tiled["localGrade"]["schema"]==crate::owned_image_stream::LOCAL_GRADE,
                        "supportsAcquiredFeature":tiled["localization"]["choices"].as_array().is_some_and(|values|
                            values.iter().any(|mode|mode=="acquired-feature"))}));
                }
            }
            if retained["ownedOperations"]["edit_localization"].as_str().is_none(){continue;}
            let capability=&payload["localizedCorrection"];
            if capability["protocol"]!="asterion.native-raster-correction/1"||capability["width"].as_u64()!=Some(width)||
                capability["height"].as_u64()!=Some(height)||capability["sourceRole"]!="source"||capability["protectionRole"]!="nativeProtection"{continue;}
            let action=operative::field(capability,"action")?;
            let binding=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action});
            let(_,_,signed,mechanism,_)=self.ordinary_action_binding(&binding,b,&cancel)?;
            let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
            if !contract.effects.is_empty()||!["nativeInputs","nativeProtection","nativeConstruction","instruction","seed"].iter().all(|role|contract.inputs.contains_key(*role))||
                signed["inputs"].as_object().is_some_and(|fields|["nativeInputs","nativeProtection","nativeConstruction","instruction","seed"].iter().any(|role|fields.contains_key(*role))){
                continue;
            }
            choices.push(json!({"object":object,"action":action,"title":declaration["payload"]["title"],"execution":"single",
                "scope":"native-dense-raster-correction","supportsPreserveSourceAlpha":capability["preserveSourceAlpha"]==true&&
                    capability["alphaProtectionRole"]=="nativeProtection.preserveSourceAlpha"}));
        }
        if q["operation"]=="prepare"{
            let result=json!({"available":!choices.is_empty(),"object":id,"namespace":self.source.namespace(),"revision":self.source.revision(),
                "width":width,"height":height,"choices":choices,"scope":"spatial-raster-correction",
                "rawBaseline":raw_baseline,"nativeStructuralPreservation":"not-claimed"});
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: retained raster correction".into());}
        if !self.compute{return Err("E_PERMISSION: native compute grant".into());}
        let choice=choices.iter().find(|choice|choice["object"]==q["productionObject"]&&choice["action"]==q["action"])
            .ok_or("E_PERMISSION: correction action was not enrolled by the actual producer")?;
        if let Some(target)=q.get("enlargeTo"){
            if choice["execution"]!="task"||!target.is_array()||target!=&choice["enlargementTarget"]||
                ["point","radius","acquiredFeature","localGrade","preserveSourceAlpha","nativeEdit","nativeProtection"]
                    .iter().any(|key|q.get(*key).is_some()){
                return Err("E_SCOPE: whole-image reconstruction requires the enrolled enlargement without local edits".into());
            }
            let extent:[u64;2]=serde_json::from_value(target.clone())?;
            let grid=proportional_enlargement_grid([width,height],extent)?;
            let instruction=operative::field(q,"instruction")?.trim();
            if instruction.is_empty(){return Err("E_TYPE: specify the requested reconstruction".into());}
            let request=json!({"operation":"start","namespace":self.source.namespace(),"revision":self.source.revision(),
                "object":choice["object"],"action":choice["action"],
                "selection":{"object":id,"namespace":self.source.namespace(),"revision":self.source.revision(),"comparisonGrid":grid},
                "inputs":{"instruction":instruction,"width":extent[0],"height":extent[1],"nativeReferenceMode":"reconstruction",
                    "nativeInputs":{"source":[{"object":resource,"namespace":self.source.namespace(),"revision":self.source.revision()}]},
                    "nativeEdit":null,"nativeProtection":null,"nativeConstruction":retained_visual_correction_base(retained)}});
            let scope=json!({"source":id,"construction":construction,"resource":resource,
                "scope":"native-proportional-raster-reconstruction","comparisonGrid":grid,
                "rawBaseline":raw_baseline,"canonicalPublication":false});
            let mut result=self.action_task_with_raster_correction(&request,Some(&scope),b,cancel)?;
            result["correction"]=scope;b.output(&result)?;return Ok(result);
        }
        let point=q["point"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: select a point in the actual retained image")?;
        let x=point[0].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<width as f64).ok_or("E_RANGE: native image x")?;
        let y=point[1].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<height as f64).ok_or("E_RANGE: native image y")?;
        let radius=q["radius"].as_f64().filter(|v|v.is_finite()&&*v>=1.&&*v<=width.max(height)as f64).ok_or("E_RANGE: native correction radius")?;
        let instruction=operative::field(q,"instruction")?.trim();
        if instruction.is_empty(){return Err("E_TYPE: specify the requested precise correction".into());}
        // Tiled construction keeps the already resolved, typed Knowledge
        // contribution inside the actual global conditioning, not legacy
        // single-frame metadata. Carry its base into the new candidate.
        let retained_input=retained_visual_correction_base(retained);
        let preserve_alpha=retained_raster_preserve_alpha(q,choice["supportsPreserveSourceAlpha"]==true)?;
        let grade=q.get("localGrade");
        if let Some(value)=grade{
            if choice["execution"]!="task"||choice["supportsLocalGrade"]!=true{
                return Err("E_SCOPE: selected correction producer has no enrolled local adjustment".into());
            }
            crate::owned_image_stream::local_grade(value)?;
        }
        let feature_label=match q.get("acquiredFeature"){
            None=>None,
            Some(input)=>{
                if choice["execution"]!="task"||choice["supportsAcquiredFeature"]!=true{
                    return Err("E_SCOPE: selected correction producer has no enrolled acquired-feature localization".into());
                }
                let label=input.as_str().map(str::trim).filter(|label|!label.is_empty()&&label.len()<=128
                    &&!label.chars().any(char::is_control))
                    .ok_or("E_TYPE: optional acquired feature must be one bounded nonempty name")?;
                Some(label)
            },
        };
        if choice["execution"]=="task"{
            // The same disk selection is represented as sorted disjoint
            // half-open scanline runs. Memory scales with its height, not
            // full image area. All exterior samples remain protected.
            if width>i64::MAX as u64||height>i64::MAX as u64||width>9_007_199_254_740_991||height>9_007_199_254_740_991{
                return Err("E_RANGE: native image extent not exactly representable in selection coordinates".into());
            }
            let start=((y-radius-0.5).ceil().max(0.0)as u64).min(height);
            let stop=((y+radius-0.5).floor().max(-1.0)as i64+1).max(0)as u64;
            let stop=stop.min(height);
            let rows=stop.saturating_sub(start);
            let memory=rows.checked_mul(512).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: actual sparse correction extent")?;
            if memory>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: selected scanline runs".into());}
            let _runs=self.reserve_external(memory)?;
            let mut runs=Vec::new();runs.try_reserve_exact(usize::try_from(rows)?)?;
            let radius2=radius*radius;
            for row in start..stop{
                b.charge(1,0)?;b.check()?;
                let dy=row as f64+0.5-y;let remainder=radius2-dy*dy;
                if remainder<0.0{continue;}
                let half=remainder.sqrt();
                let mut left=((x-half-0.5).ceil().max(0.0)as u64).min(width);
                let mut right=((x+half-0.5).floor().max(-1.0)as i64+1).max(0)as u64;
                right=right.min(width);
                let inside=|column:u64|{let dx=column as f64+0.5-x;dx*dx+dy*dy<=radius2};
                while left<right&&!inside(left){left+=1;b.charge(1,0)?;}
                while right>left&&!inside(right-1){right-=1;b.charge(1,0)?;}
                if left<right{runs.push(json!([row,left,right-left]));}
            }
            if runs.is_empty(){return Err("E_RANGE: correction does not contain any native sample".into());}
            // The selected disk remains a hard source-coordinate boundary.
            // A feature hint only narrows it via the acquired localizer; it
            // never grants identity, visibility or editable pixels by name.
            let locality=if feature_label.is_some(){"acquired-feature"}else{"explicit"};
            let feature=feature_label.map(|label|json!({"label":label,"anchor":[x,y],"frame":"EXIF-oriented-original-pixels"}));
            let edit=json!({"schema":"asterion.image-region-correction/1","regions":[],"protected":[],"maskRuns":runs,
                "protectedRuns":[],"featherPixels":0,"localization":locality,"feature":feature});
            let mut edit=edit;
            if preserve_alpha{edit["preserveSourceAlpha"]=json!(true);}
            if let Some(value)=grade{edit["localGrade"]=value.clone();}
            let selection_digest=operative::digest("owned-native-image-selection/v1",&edit)?;
            let request=json!({"operation":"start","namespace":self.source.namespace(),"revision":self.source.revision(),
                "object":choice["object"],"action":choice["action"],"selection":{"object":id,"namespace":self.source.namespace(),"revision":self.source.revision(),"point":[x,y]},
                "inputs":{"instruction":instruction,"width":width,"height":height,"nativeReferenceMode":"reconstruction",
                    "nativeInputs":{"source":[{"object":resource,"namespace":self.source.namespace(),"revision":self.source.revision()}]},
                    "nativeEdit":edit,"nativeProtection":null,"nativeConstruction":retained_input}});
            let mut provenance=json!({"source":id,"construction":construction,"resource":resource,"point":[x,y],"radius":radius,
                "selectionDigest":selection_digest,"scope":"native-sparse-image-region-correction","outsideRegion":"protected-exact-source-samples",
                "preserveSourceAlphaRequested":preserve_alpha,"localization":locality,"acquiredFeature":feature_label,
                "rawBaseline":raw_baseline,"canonicalPublication":false});
            if let Some(value)=grade{provenance["localGrade"]=value.clone();}
            let mut result=self.action_task_with_raster_correction(&request,Some(&provenance),b,cancel)?;
            result["correction"]=provenance;b.output(&result)?;return Ok(result);
        }
        let count=width.checked_mul(height).ok_or("E_LIMIT: actual protection mask extent")?;
        let original_extent=crate::native_program::value_bytes(retained_input,b.limits.memory_bytes,0)?;
        let bytes=count.checked_mul((std::mem::size_of::<Value>()as u64).max(32)).and_then(|n|n.checked_add(original_extent))
            .and_then(|n|n.checked_mul(4)).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: native correction input extent")?;
        if bytes>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: complete native protection mask and original construction".into());}
        let _memory=self.reserve_external(bytes)?;
        let mut values=Vec::new();values.try_reserve_exact(usize::try_from(count)?)?;
        let radius2=radius*radius;
        for row in 0..height{b.charge(width,0)?;b.check()?;
            for column in 0..width{let dx=column as f64+0.5-x;let dy=row as f64+0.5-y;values.push(Value::Bool(dx*dx+dy*dy>radius2));}
        }
        if values.iter().all(|value|value==true){return Err("E_RANGE: correction does not contain any native sample".into());}
        let mut protection=json!({"shape":[height,width],"values":values});
        if preserve_alpha{protection["preserveSourceAlpha"]=json!(true);}
        let request=json!({"operation":"invoke","namespace":self.source.namespace(),"revision":self.source.revision(),
            "object":choice["object"],"action":choice["action"],"selection":{"object":id,"namespace":self.source.namespace(),"revision":self.source.revision(),"point":[x,y]},
            "inputs":{"instruction":instruction,"nativeInputs":{"source":[{"object":resource,"namespace":self.source.namespace(),"revision":self.source.revision()}]},
                "nativeProtection":protection,"nativeConstruction":retained_input}});
        let provenance=json!({"source":id,"construction":construction,"resource":resource,"point":[x,y],"radius":radius,
            "scope":"raster-samples","outsideRegion":"protected-decoded-source-samples","rawBaseline":raw_baseline,
            "preserveSourceAlphaRequested":preserve_alpha,"canonicalPublication":false});
        let mut result=self.action_form(&request,b,cancel)?;
        if preserve_alpha{
            let corrected=operative::field(&result,"construction")?;
            let produced=self.generated.get(corrected).ok_or("E_INTEGRITY: actual fixed correction construction")?;
            let receipt=&produced["payload"]["exactCorrection"];
            if receipt["preserveSourceAlphaRequested"]!=true||receipt["preservesSourceAlpha"]!=true||
                receipt["changedAlphaPixels"].as_u64()!=Some(0)||receipt["sourceSha256"]!=provenance["rawBaseline"]["sha256"]||
                receipt["extent"]!=json!([width,height]){
                return Err("E_INTEGRITY: the fixed correction did not retain the requested exact original alpha".into());
            }
        }
        result["correction"]=provenance;b.output(&result)?;Ok(result)
    }
    fn audio_revision_candidate(&self,id:&str,role:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        b.charge(1,0)?;
        let record=self.generated.get(id).ok_or("E_REFERENT: actual retained audio take")?;
        if record["type"]!="media:audio"{return Err("E_TYPE: actual retained audio take".into());}
        let native=&record["payload"];
        let construction=operative::field(native,"construction")?;
        let source=self.generated.get(construction).ok_or("E_REFERENT: retained audio native construction")?;
        if role=="mixSource"&&(source["type"]!="owned:E05-construction"||source["payload"]["schema"]!="asterion.retained-e05-stems/1"||!native["sourceRole"].is_string())||
            role=="voiceSource"&&(source["type"]!="owned:E06-construction"||!native["performance"].is_object()){
            return Err("E_TYPE: retained audio take has no compatible operative construction".into());
        }
        self.retained_output_right(id,native,"local")?;self.check_output_retention(&native["consumption"],"local",cancel)?;
        // Isolated exported stem rows do not carry the full mix sample
        // count. Resolve the exact pre-master signal and its compatibility
        // scope from the retained native Sound construction instead.
        let (samples,compatibility)=if role=="mixSource"{
            let body=&source["payload"];
            let stems=body["stems"].as_array().ok_or("E_TYPE: actual retained pre-master stems")?;
            let mut matching=None;
            for stem in stems{b.charge(1,0)?;if stem["id"]==native["sourceRole"]{
                if matching.replace(stem).is_some(){return Err("E_INTEGRITY: duplicate actual retained stem role".into());}
            }}
            let stem=matching.ok_or("E_INCOMPLETE: actual retained stem construction")?;
            let shape=stem["signal"]["shape"].as_array().filter(|shape|shape.len()==3&&shape[0]==1&&shape[1].as_u64().is_some_and(|v|v>0)).ok_or("E_TYPE: actual pre-master sample shape")?;
            let samples=shape[2].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual retained stem sample extent")?;
            let mut events=Vec::new();
            for event in body["score"]["events"].as_array().ok_or("E_TYPE: actual retained source events")?{
                b.charge(1,0)?;if event["source"]==native["sourceRole"]{events.push(event);}
            }
            // These are the owning splice mechanism's compatibility
            // conditions, not claims about its independent result witness.
            let scope=json!({"sections":body["score"]["sections"],"source":stem["source"],"effects":stem["effects"],
                "sourceBinding":stem["nativeSource"]["sourceBinding"],"physicalConstruction":stem["nativeSource"]["physicalConstruction"],
                "events":events,"channels":shape[1]});
            (samples,operative::digest("retained-sound-region-compatibility",&scope)?)
        }else{
            let samples=native["performance"]["sampleCount"].as_u64().or_else(||native["samples"].as_u64())
                .filter(|n|*n>0).ok_or("E_TYPE: actual retained audio sample extent")?;
            let identity=&native["identity"];
            let scope=if identity.is_null(){json!({"namespace":self.source.namespace(),"revision":self.source.revision()})}
                else{json!({"namespace":identity["namespace"],"revision":identity["revision"],"operation":identity["operation"]})};
            (samples,operative::digest("retained-vocal-region-identity",&scope)?)
        };
        let rate=native["sampleRate"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: actual retained audio sample rate")?;
        let handle=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id});
        let value=json!({"handle":handle,"construction":construction,"sourceRole":native["sourceRole"],"samples":samples,"rate":rate,
            "compatibility":compatibility,"title":native["title"],"resource":native["resource"],"mime":native["mime"]});
        b.output(&value)?;Ok(value)
    }

    fn audio_revision_alternatives(&self,base:&Value,role:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Vec<Value>>{
        let mut choices=Vec::new();
        for (id,record) in self.generated.iter(){
            b.charge(1,0)?;
            if record["type"]!="media:audio"||record["payload"]["construction"]==base["construction"]||
                record["payload"]["sourceRole"]!=base["sourceRole"]||record["payload"]["sampleRate"]!=base["rate"]{continue;}
            let alternate=match self.audio_revision_candidate(id,role,b,cancel){Ok(row)=>row,Err(error)=>{
                if error.to_string().contains("E_RESOURCE")||error.to_string().contains("E_CANCELLED"){return Err(error);}
                continue;
            }};
            if alternate["samples"]!=base["samples"]||alternate["compatibility"]!=base["compatibility"]{continue;}
            if choices.len()>=64{return Err("E_RESOURCE_EXHAUSTED: exact retained audio candidate choices".into());}
            let label=alternate["title"].as_str().filter(|title|!title.is_empty()).unwrap_or("Retained alternate take");
            let short=id.chars().rev().take(8).collect::<Vec<_>>().into_iter().rev().collect::<String>();
            let option=json!({"value":alternate["handle"],"label":format!("{label} · {short}"),"resource":alternate["resource"],"mime":alternate["mime"]});
            b.output(&option)?;choices.push(option);
        }
        Ok(choices)
    }

    fn prepare_audio_revision(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let id=operative::field(q,"object")?;
        let profile=self.source.reader.manifest().manifest.profile;
        let (role,flag)=match profile{
            Some(Profile::Executable(5))=>("mixSource","selectedRetainedSoundRegion"),
            Some(Profile::Executable(6))=>("voiceSource","selectedRetainedVocalRevision"),
            _=>return Ok(json!({"choices":[]}))
        };
        let base=match self.audio_revision_candidate(id,role,b,&cancel){Ok(row)=>row,Err(_)=>return Ok(json!({"choices":[],"reason":"no exact retained base take"}))};
        let candidates=self.audio_revision_alternatives(&base,role,b,&cancel)?;
        if candidates.is_empty(){return Ok(json!({"choices":[],"reason":"Retain a distinct compatible alternate take first."}));}
        let samples=base["samples"].as_u64().ok_or("E_TYPE: retained audio sample extent")?;
        let mut selection=base["handle"].clone();
        let mut fixed=serde_json::Map::new();fixed.insert(role.into(),base["handle"].clone());
        if let Some(unit)=q["unit"].as_u64(){
            if role!="voiceSource"{return Err("E_SCOPE: phoneme selection requires Voice".into());}
            let record=self.generated.get(id).ok_or("E_REFERENT: retained Voice take")?;
            let actual=record["payload"]["performance"]["units"].as_array().and_then(|rows|usize::try_from(unit).ok().and_then(|index|rows.get(index))).ok_or("E_REFERENT: actual selected phoneme")?;
            let start=actual["startSample"].as_u64().ok_or("E_TYPE: selected phoneme start")?;
            let end=actual["endSample"].as_u64().filter(|end|*end>start&&*end<=samples).ok_or("E_RANGE: selected phoneme end")?;
            selection["nativePath"]=json!(format!("/performance/units/{unit}"));
            selection["vocalSampleWindow"]=json!({"start":start,"end":end});
            fixed.insert("startSample".into(),json!(start));fixed.insert("endSample".into(),json!(end));
        }else if q["startSample"].is_number()||q["endSample"].is_number(){
            let start=q["startSample"].as_u64().ok_or("E_TYPE: actual selection start sample")?;
            let end=q["endSample"].as_u64().filter(|end|*end>start&&*end<=samples).ok_or("E_RANGE: actual selection end sample")?;
            selection["audioSampleWindow"]=json!({"start":start,"end":end});
            fixed.insert("startSample".into(),json!(start));fixed.insert("endSample".into(),json!(end));
        }
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual audio producer profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual audio producer profile")?;
        let mut enrolled=Vec::new();
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.charge(1,0)?;let object=object.as_str().ok_or("E_TYPE: actual retained audio correction declaration")?;
            let declaration=self.source.record("objects",object,b)?.ok_or("E_REFERENT: actual retained audio correction")?;
            for(action,entry)in declaration["payload"]["actions"].as_object().into_iter().flatten(){
                b.branch()?;if entry[flag]!=true{continue;}
                let binding=json!({"operation":"prepare","namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action,"selection":selection});
                let(_,_,signed,mechanism,_)=self.ordinary_action_binding(&binding,b,&cancel)?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
                if !contract.effects.is_empty()||![role,"revisionCandidate","startSample","endSample"].iter().all(|role|contract.inputs.contains_key(*role))||
                    fixed.keys().any(|key|signed["inputs"].get(key).is_some_and(|value|value!=&fixed[key])){continue;}
                if enrolled.len()>=32{return Err("E_RESOURCE_EXHAUSTED: actual audio correction choices".into());}
                enrolled.push(binding);
            }
        }
        let mut choices=Vec::new();
        for binding in enrolled{
            let previous=std::mem::replace(&mut self.view_state["selected"],selection.clone());
            let prepared=self.action_form(&binding,b,cancel.clone());self.view_state["selected"]=previous;
            let mut prompt=prepared?["actionPrompt"].clone();
            let mut pinned=prompt["fixedInputs"].as_object().cloned().unwrap_or_default();
            for(key,value)in &fixed{pinned.insert(key.clone(),value.clone());prompt["inputDefaults"][key]=value.clone();}
            prompt["fixedInputs"]=Value::Object(pinned);prompt["selection"]=selection.clone();prompt["hideInstruction"]=json!(true);
            let mut controls=prompt["parameterControls"].as_array().cloned().unwrap_or_default();
            controls.retain(|control|!matches!(control["id"].as_str(),Some("revisionCandidate"|"startSample"|"endSample")));
            if !fixed.contains_key("startSample"){
                controls.push(json!({"id":"startSample","label":"Selection start sample","type":"integer","minimum":0,"maximum":samples-1,"default":0}));
                controls.push(json!({"id":"endSample","label":"Selection end sample (exclusive)","type":"integer","minimum":1,"maximum":samples,"default":samples}));
                prompt["inputDefaults"]["startSample"]=json!(0);prompt["inputDefaults"]["endSample"]=json!(samples);
            }
            controls.insert(0,json!({"id":"revisionCandidate","label":"Actual alternate retained take","type":"choice",
                "options":candidates,"default":candidates[0]["value"]}));
            prompt["inputDefaults"]["revisionCandidate"]=candidates[0]["value"].clone();
            prompt["parameterControls"]=json!(controls);prompt["audioRevision"]=json!({"base":base,"scope":"selected samples only","alternates":candidates});
            choices.push(prompt);
        }
        let result=json!({"choices":choices,"selection":selection,"scope":"actual-enrolled-two-take-audio-correction","canonicalPublication":false});
        b.output(&result)?;Ok(result)
    }

    fn bind_audio_revision(&self,action:&Value,source:&PackageSnapshot,q:&Value,supplied:&mut serde_json::Map<String,Value>,
        b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let role=if action["selectedRetainedSoundRegion"]==true{"mixSource"}
            else if action["selectedRetainedVocalRevision"]==true{"voiceSource"}else{return Ok(());};
        if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision(){return Err("E_SCOPE: exact local audio correction".into());}
        let selected=q.get("selection").unwrap_or(&self.view_state["selected"]);
        if self.foreign_request(selected)||selected["hostView"]==true||selected["outputView"]==true{return Err("E_PERMISSION: local retained audio correction".into());}
        let id=operative::field(selected,"object")?;
        let base=self.audio_revision_candidate(id,role,b,cancel)?;
        if supplied.get(role).is_some_and(|value|!value.is_null()&&value!=&base["handle"]){return Err("E_CONFLICT: explicit original take differs from actual selection".into());}
        let candidate=supplied.get("revisionCandidate").ok_or("E_INCOMPLETE: choose an actual alternate take")?;
        let alternates=self.audio_revision_alternatives(&base,role,b,cancel)?;
        if !alternates.iter().any(|row|&row["value"]==candidate){return Err("E_PERMISSION: alternate take is not an actual compatible retained candidate".into());}
        let samples=base["samples"].as_u64().ok_or("E_TYPE: actual sample extent")?;
        let start=supplied.get("startSample").and_then(Value::as_u64).ok_or("E_TYPE: actual correction start sample")?;
        let end=supplied.get("endSample").and_then(Value::as_u64).filter(|end|*end>start&&*end<=samples).ok_or("E_RANGE: actual correction sample extent")?;
        let record=self.generated.get(id).ok_or("E_REFERENT: actual retained audio source")?;
        if let Some((a,z,_))=vocal_selection(record,selected)?{if start!=a||end!=z{return Err("E_CONFLICT: correction differs from actual retained vocal interval".into());}}
        if let Some(window)=selected.get("audioSampleWindow"){if window["start"]!=start||window["end"]!=end{return Err("E_CONFLICT: correction differs from actual retained sample window".into());}}
        supplied.insert(role.into(),base["handle"].clone());Ok(())
    }

    // Contextual admission of the producer's actual enrolled Sound/Voice
    // correction. This is a form-selection boundary, not a DSP mechanism.
    pub(super) fn retained_audio_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.foreign_request(q)||q["hostView"]==true||q["outputView"]==true||
            q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision()||!self.compute{
            return Ok(json!({"choices":[],"reason":"local-retained-audio-compute-authority-required"}));
        }
        if q["revisionMode"]==true{return self.prepare_audio_revision(q,b,cancel);}
        let profile=self.source.reader.manifest().manifest.profile;
        let id=operative::field(q,"object")?;
        let Some(record)=self.generated.get(id)else{return Ok(json!({"choices":[]}))};
        if record["type"]!="media:audio"{return Ok(json!({"choices":[]}));}
        let native=&record["payload"];
        let (flag,role,parameter)=match profile{
            Some(Profile::Executable(5)) if q["event"].as_u64().is_some()=>("selectedRetainedSoundEvent","mixSource","eventLevel"),
            Some(Profile::Executable(5)) if native["sourceRole"].is_string()=>("selectedRetainedSoundStem","mixSource","stemLevel"),
            Some(Profile::Executable(6)) if native["performance"].is_object()=>("selectedRetainedVocalTake","voiceSource","targetHz"),
            _=>return Ok(json!({"choices":[]})),
        };
        self.retained_output_right(id,native,"local")?;self.check_output_retention(&native["consumption"],"local",&cancel)?;
        let handle=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id});
        let mut selection=handle.clone();let mut fixed=serde_json::Map::new();fixed.insert(role.into(),handle);
        let mut current_pitch=Value::Null;
        if flag=="selectedRetainedSoundEvent"{
            let index=usize::try_from(q["event"].as_u64().ok_or("E_TYPE: actual selected score event")?)?;
            let candidates=["/score/events","/nativeScore/score/events"];
            let (path,event)=candidates.iter().find_map(|path|native.pointer(path).and_then(Value::as_array).and_then(|rows|rows.get(index)).map(|row|(format!("{path}/{index}"),row))).ok_or("E_REFERENT: exact retained score event")?;
            let event_id=operative::field(event,"id")?;
            if event["kind"]=="rest"||!event["nativeArtistEvent"].is_null()||
                native["score"]["protectedArtistEventIds"].as_array().is_some_and(|ids|ids.iter().any(|id|id==event_id)){
                return Ok(json!({"choices":[],"reason":"retained Artist material or rest is protected"}));
            }
            selection["nativePath"]=json!(path);fixed.insert("eventId".into(),json!(event_id));
        }
        if role=="voiceSource"{
            let Some(index)=q["unit"].as_u64()else{return Ok(json!({"choices":[]}))};
            let performance=&native["performance"];
            let unit=performance["units"].as_array().and_then(|rows|usize::try_from(index).ok().and_then(|i|rows.get(i))).ok_or("E_REFERENT: exact retained voice unit")?;
            let start=unit["startSample"].as_u64().ok_or("E_TYPE: actual phoneme start")?;
            let end=unit["endSample"].as_u64().filter(|end|*end>start&&Some(*end)<=performance["sampleCount"].as_u64()).ok_or("E_RANGE: actual phoneme end")?;
            for knot in performance["pitch"].as_array().into_iter().flatten(){
                b.charge(1,0)?;let sample=knot["sample"].as_u64().ok_or("E_TYPE: retained vocal pitch clock")?;
                if sample>start{break;}current_pitch=knot["valueHz"].clone();
            }
            if current_pitch.as_f64().is_none_or(|hz|!hz.is_finite()||hz<=0.){return Ok(json!({"choices":[],"reason":"no-retained-positive-pitch-at-selected-unit"}));}
            selection["nativePath"]=json!(format!("/performance/units/{index}"));
            selection["vocalSampleWindow"]=json!({"start":start,"end":end,"currentRequestedHz":current_pitch});
            fixed.insert("startSample".into(),json!(start));fixed.insert("endSample".into(),json!(end));
        }
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual audio producer profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual audio producer profile record")?;
        let mut enrolled=Vec::new();
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.charge(1,0)?;let object=object.as_str().ok_or("E_TYPE: actual audio production object")?;
            let declaration=self.source.record("objects",object,b)?.ok_or("E_REFERENT: audio production declaration")?;
            for(action,entry)in declaration["payload"]["actions"].as_object().into_iter().flatten(){
                b.charge(1,0)?;if entry[flag]!=true{continue;}
                let binding=json!({"operation":"prepare","namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action,"selection":selection});
                let(_,_,signed,mechanism,_)=self.ordinary_action_binding(&binding,b,&cancel)?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
                if !contract.effects.is_empty()||!contract.inputs.contains_key(role)||!contract.inputs.contains_key(parameter)||
                    fixed.keys().any(|key|!contract.inputs.contains_key(key)||signed["inputs"].get(key).is_some_and(|v|v!=&fixed[key])){continue;}
                if declaration["payload"]["parameterControls"].as_array().is_none_or(|rows|!rows.iter().any(|row|row["id"]==parameter&&row["type"]=="number")){continue;}
                if enrolled.len()>=32{return Err("E_RESOURCE_EXHAUSTED: exact audio correction actions".into());}
                enrolled.push(binding);
            }
        }
        let mut choices=Vec::new();
        for binding in enrolled{
            let previous=std::mem::replace(&mut self.view_state["selected"],selection.clone());
            let prepared=self.action_form(&binding,b,cancel.clone());
            self.view_state["selected"]=previous;
            let mut prompt=prepared?["actionPrompt"].clone();
            if !prompt.is_object(){return Err("E_INCOMPLETE: actual audio correction preparation".into());}
            prompt["selection"]=selection.clone();
            let mut pinned=prompt["fixedInputs"].as_object().cloned().unwrap_or_default();
            for(key,value)in &fixed{pinned.insert(key.clone(),value.clone());prompt["inputDefaults"][key]=value.clone();}
            prompt["fixedInputs"]=Value::Object(pinned);prompt["hideInstruction"]=json!(true);
            if let Some(fields)=prompt["parameterControls"].as_array_mut(){
                fields.retain(|field|field["id"]==parameter);
                if role=="voiceSource"{if let Some(field)=fields.first_mut(){
                    let hz=current_pitch.as_f64().ok_or("E_TYPE: actual retained pitch")?;
                    if field["minimum"].as_f64().is_none_or(|min|hz>=min)&&field["maximum"].as_f64().is_none_or(|max|hz<=max){
                        field["default"]=current_pitch.clone();prompt["inputDefaults"][parameter]=current_pitch.clone();
                    }
                }}
            }
            choices.push(prompt);
        }
        let result=json!({"choices":choices,"selection":selection,"scope":"actual-enrolled-audio-correction","canonicalPublication":false});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn action_form(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let(source,object,action,mechanism,operation)=self.ordinary_action_binding(q,b,&cancel)?;
        if action["hostOperation"]=="nativeCreator"{return self.creator_action(&source,&object,&action,q,b,cancel);}
        if action["hostOperation"]=="nativeCollection"{return self.collection_action(&source,&object,&action,q,b,cancel);}
        let declared=crate::native_program::value_bytes(&object,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(&mechanism,b.limits.memory_bytes,0)?)
            .and_then(|value|value.checked_mul(2)).ok_or("E_LIMIT: retained action declarations")?;
        let _declared=self.reserve_external(declared)?;
        let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
        // Production and contextual computation cannot acquire owner mutation
        // powers through a button or user-supplied action name.
        if !contract.effects.is_empty(){return Err("E_PERMISSION: owner changes require their canonical conversation/transaction path".into());}
        let payload=&object["payload"];let mut supplied=serde_json::Map::new();
        for defaults in [&mechanism["payload"]["inputDefaults"],&payload["inputDefaults"],&action["inputs"]]{
            if let Some(fields)=defaults.as_object(){for(name,value)in fields{supplied.insert(name.clone(),value.clone());}}
        }
        let study=self.visual_study_form(&source,payload,&operation,b)?;
        if q["operation"]=="prepare"{
            let(offers,mut cooperation)=self.action_cooperation(payload,b,&cancel)?;
            let historical_benchmark=!study.is_null()&&study["durable"]!=true&&cooperation.iter().any(|slot|slot["id"]=="baselineSource");
            for slot in &mut cooperation{
                if historical_benchmark&&slot["id"]=="baselineSource"{
                    let baselines=slot["offers"].as_array_mut().ok_or("E_INTEGRITY: actual matched study offers")?;
                    baselines.retain(|offer|visual_benchmark_baseline(offer,source.namespace(),source.revision(),&study["producer"]));
                    for offer in baselines{
                        let revision=operative::field(offer,"revision")?;
                        let title=offer["title"].as_str().filter(|name|!name.is_empty()).unwrap_or("Historical producer");
                        b.charge(u64::try_from(title.len()+revision.len())?.div_ceil(16)+1,0)?;
                        offer["title"]=json!(format!("{title} · {revision}"));
                    }
                }
                if slot["nativeVectorResultChoice"]==true{self.vector_result_options(slot,b,cancel.clone())?;}
                if slot["nativeRetainedSceneChoice"]==true{self.retained_scene_options(slot,b,cancel.clone())?;}
            }
            let mut controls=if study.is_null(){contextual_parameter_controls(payload,&contract,&supplied,&action["inputs"],b)?}else{study["pairedControls"].clone()};
            let slots=if study.is_null(){payload["inputSlots"].clone()}else{study["inputSlots"].clone()};
            if payload["nativeVectorPrevious"]==true{
                controls.as_array_mut().ok_or("E_TYPE: native vector animation controls")?
                    .push(self.prior_vector_options(&operation,b,cancel.clone())?);
            }
            if action["selectedRetainedGeometrySurface"]==true{let _=picked_editable_geometry(self,&source,q,b)?;}
            if action["selectedRetainedVocalTake"]==true{
                let selected=&self.view_state["selected"];
                if !self.foreign_request(selected){if let Some(voice)=selected["object"].as_str().and_then(|id|self.generated.get(id)){
                    if let Some((a,z,hz))=vocal_selection(voice,selected)?{
                        supplied.insert("startSample".into(),json!(a));supplied.insert("endSample".into(),json!(z));
                        if let Some(fields)=controls.as_array_mut(){
                            fields.retain(|field|field["id"]=="targetHz");
                            if let Some(value)=hz.as_f64().filter(|value|value.is_finite()&&*value>0.){
                                supplied.insert("targetHz".into(),json!(value));
                                if let Some(field)=fields.first_mut(){field["default"]=json!(value);}
                            }
                        }
                    }
                }}
            }
            let result=json!({"actionPrompt":{"execution":"single","namespace":source.namespace(),"revision":source.revision(),"object":q["object"],"action":q["action"],
                "title":payload["title"],"instructionPlaceholder":payload["instructionPlaceholder"],"hideInstruction":payload["hideInstruction"]==true,"inputDefaults":supplied,"contract":contract,"fixedInputs":action["inputs"],
                "parameterControls":controls,"inputSlots":slots,"studyForm":!study.is_null(),"historicalBenchmark":historical_benchmark,
                "producerRole":payload["producerRole"],"producers":offers,"cooperationSlots":cooperation,
                "themeComparisonVersions":if operation=="theme.study" {payload["themeComparisonVersions"].clone()}else{Value::Null},
                "selection":self.view_state["selected"]}});
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: ordinary derivative action".into());}
        let actual=q["inputs"].as_object().ok_or("E_TYPE: ordinary action named inputs")?;
        for(name,value)in actual{supplied.insert(name.clone(),value.clone());}
        // Signed action bindings select fixed identities/versions. Form edits
        // supply controls but cannot silently retarget those fixed inputs.
        if let Some(fixed)=action["inputs"].as_object(){for(name,value)in fixed{
            if actual.get(name).is_some_and(|selected|selected!=value){return Err("E_PERMISSION: input conflicts with the signed action binding".into());}
            supplied.insert(name.clone(),value.clone());
        }}
        if action["selectedRetainedGeometrySurface"]==true{
            if !contract.inputs.contains_key("geometrySource")||!contract.inputs.contains_key("pickedSurface")||!contract.inputs.contains_key("roughness"){
                return Err("E_BINDING: scoped finish action has no matching signed computation inputs".into());
            }
            let (resource,surface)=picked_editable_geometry(self,&source,q,b)?;
            for (name,value) in [("geometrySource",resource),("pickedSurface",surface)]{
                if actual.get(name).is_some_and(|supplied|!supplied.is_null()&&supplied!=&value){
                    return Err("E_CONFLICT: only the actual current picked geometry can be adjusted".into());
                }
                supplied.insert(name.into(),value);
            }
        }
        if action["selectedRetainedSoundStem"]==true||action["selectedRetainedSoundEvent"]==true{
            if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision()||!contract.inputs.contains_key("mixSource"){
                return Err("E_SCOPE: stem correction belongs to the actual local Sound closure".into());
            }
            let selected=q.get("selection").unwrap_or(&self.view_state["selected"]);
            if self.foreign_request(selected)||selected["outputView"]==true||selected.get("revision").is_some_and(|r|r!=self.source.revision()){
                return Err("E_SCOPE: select a stem retained by this exact Sound revision".into());
            }
            let id=operative::field(selected,"object")?;
            let retained=self.generated.get(id).ok_or("E_REFERENT: select a retained Sound output")?;
            self.retained_output_right(id,&retained["payload"],"local")?;
            self.check_output_retention(&retained["payload"]["consumption"],"local",&cancel)?;
            if retained["type"]!="media:audio"{return Err("E_SCOPE: select an actual retained Sound output".into());}
            if action["selectedRetainedSoundStem"]==true&&!retained["payload"]["sourceRole"].is_string(){
                return Err("E_SCOPE: select an isolated stem, not the complete mix".into());
            }
            if action["selectedRetainedSoundEvent"]==true{
                if !contract.inputs.contains_key("eventId"){return Err("E_TYPE: actual Sound event correction input".into());}
                let path=selected["nativePath"].as_str().filter(|path|["/score/events/","/nativeScore/score/events/"].iter()
                    .any(|base|path.strip_prefix(*base).and_then(|index|index.parse::<usize>().ok()).is_some()))
                    .ok_or("E_SCOPE: select one actual retained score event")?;
                let event=retained["payload"].pointer(path).and_then(|row|row["id"].as_str()).ok_or("E_REFERENT: exact retained score event")?;
                b.charge(path.len()as u64+event.len()as u64+1,0)?;
                if supplied.get("eventId").is_some_and(|value|!value.is_null()&&value!=event){
                    return Err("E_CONFLICT: explicit Sound event differs from the selected retained event".into());
                }
                supplied.insert("eventId".into(),json!(event));
            }
            b.charge(id.len()as u64+1,0)?;
            let handle=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id});
            if supplied.get("mixSource").is_some_and(|value|!value.is_null()&&*value!=handle){
                return Err("E_CONFLICT: explicit stem differs from the selected output".into());
            }
            supplied.insert("mixSource".into(),handle);
        }
        if action["selectedRetainedVocalTake"]==true{
            if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision()||!contract.inputs.contains_key("voiceSource"){
                return Err("E_SCOPE: vocal correction belongs to the actual local Voice closure".into());
            }
            let selected=q.get("selection").unwrap_or(&self.view_state["selected"]);
            if self.foreign_request(selected)||selected["outputView"]==true||selected.get("revision").is_some_and(|r|r!=self.source.revision()){
                return Err("E_SCOPE: select a vocal take retained by this exact Voice revision".into());
            }
            let id=operative::field(selected,"object")?;
            let retained=self.generated.get(id).ok_or("E_REFERENT: select a retained vocal take")?;
            self.retained_output_right(id,&retained["payload"],"local")?;
            self.check_output_retention(&retained["payload"]["consumption"],"local",&cancel)?;
            if retained["type"]!="media:audio"||!retained["payload"]["performance"].is_object(){
                return Err("E_SCOPE: selected output is not an actual retained vocal take".into());
            }
            b.charge(id.len()as u64+1,0)?;
            let handle=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id});
            if supplied.get("voiceSource").is_some_and(|value|!value.is_null()&&*value!=handle){
                return Err("E_CONFLICT: explicit vocal take differs from the selected output".into());
            }
            if let Some((a,z,_))=vocal_selection(retained,selected)?{
                for (field,frame) in [("startSample",a),("endSample",z)]{
                    if actual.get(field).is_some_and(|value|!value.is_null()&&value.as_u64()!=Some(frame)){
                        return Err("E_CONFLICT: explicit vocal timing differs from the selected sample window".into());
                    }
                    supplied.insert(field.into(),json!(frame));
                }
            }
            supplied.insert("voiceSource".into(),handle);
        }
        self.bind_audio_revision(&action,&source,q,&mut supplied,b,&cancel)?;
        validate_contextual_parameter_choices(payload,&supplied,b)?;
        self.validate_action_cooperation(payload,&supplied,&contract,b,&cancel)?;
        self.materialize_style_subject(payload,&mut supplied,b,&cancel)?;
        if let Some(fixed)=action["inputs"].as_object(){for(name,value)in fixed{if supplied.get(name)!=Some(value){return Err("E_PERMISSION: contextual Style selection changed signed input".into());}}}
        let creative=action["mode"]=="creative"||mechanism["payload"]["mode"]=="creative";
        let context=json!({"schema":"asterion.action-context/1","caller":self.caller,"receiver":{"namespace":self.source.namespace(),"revision":self.source.revision()},
            "owner":{"namespace":source.namespace(),"revision":source.revision()},"object":q["object"],"action":q["action"],
            "selection":q.get("selection").unwrap_or(&self.view_state["selected"]),"task":q["task"]});
        let seed=if let Some(seed)=supplied.get("seed").filter(|value|!value.is_null()){seed.clone()}else if creative{
            let mut bytes=[0u8;32];getrandom::fill(&mut bytes).map_err(|error|format!("E_ENTROPY: {error}"))?;json!(bytes)
        }else{json!(operative::digest("native-ordinary-action-seed",&json!({"inputs":supplied,"context":context}))?)};
        self.bind_visual_study(&study,&mut supplied,source.namespace(),source.revision(),&seed,b)?;
        if let Some(fixed)=action["inputs"].as_object(){for(name,value)in fixed{if supplied.get(name)!=Some(value){return Err("E_PERMISSION: matched study changed signed action input".into());}}}
        let mut invocation=json!({"namespace":source.namespace(),"revision":source.revision(),"operation":operation,"inputs":supplied,
            "creative":creative,"seed":seed,"selection":context["selection"],"task":context["task"]});
        for key in ["lease","lease_epoch","generation"]{if let Some(value)=q.get(key){invocation[key]=value.clone();}}
        let retain_ordinary=q["action"]=="produce"&&source.namespace()==self.source.namespace()&&
            source.revision()==self.source.revision()&&self.task_runtime.as_ref().is_some_and(|host|host["directRetention"]==true)&&
            mechanism["payload"].get("continuationProtocol").is_none_or(Value::is_null);
        let mut result=self.derivative_invoke_with_retention(&invocation,b,cancel,retain_ordinary)?;
        result["actionResult"]=json!({"context":context,"operation":operation,
            "canonicalPublication":result["operationalMemory"]["publication"]["published"]==true,"operativeContentChanged":false});
        if let Some(offer)=self.native_scene_save_offer(&result){
            b.charge(64,0)?;result["nativeSceneSaveOffer"]=offer;
        }
        b.output(&result)?;Ok(result)
    }
    pub(super) fn derivative_invoke(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        self.derivative_invoke_with_retention(q,b,cancel,false)
    }
    fn derivative_invoke_with_retention(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>,retain_ordinary:bool)->Result<Value>{
        let extent=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?.checked_mul(2).and_then(|value|value.checked_add(8192)).ok_or("E_LIMIT: actual derivative input binding")?;
        let _inputs=self.reserve_external(extent)?;b.charge(extent.div_ceil(32)+1,0)?;
        let mut invocation=q.clone();
        if invocation.get("seed").is_none_or(Value::is_null){
            if let Some(seed)=q["inputs"].get("seed").filter(|value|!value.is_null()){invocation["seed"]=seed.clone();}
        }
        if q["creative"]==true&&invocation.get("seed").is_none_or(Value::is_null){
            let mut seed=[0u8;32];getrandom::fill(&mut seed).map_err(|error|format!("E_ENTROPY: {error}"))?;invocation["seed"]=json!(seed);
        }
        let namespace=q["namespace"].as_str().unwrap_or(self.source.namespace()).to_owned();
        let revision=q["revision"].as_str().unwrap_or(self.source.revision()).to_owned();
        let source=self.source_at(&namespace,&revision)?;
        let operation=operative::field(q,"operation")?;
        let export=source.manifest().manifest.exports.get(operation);
        let id=export.map(|value|value.object.to_string()).unwrap_or_else(||operation.to_owned());
        let snapshot=PackageSnapshot::new(source);
        let record=snapshot.record("mechanisms",&id,b)?.ok_or("E_UNAVAILABLE: derivative operation")?;
        let contract:operative::contracts::Contract=serde_json::from_value(record["payload"]["contract"].clone())?;
        let mut supplied=invocation.get("inputs").and_then(Value::as_object).cloned().ok_or("E_TYPE: derivative named inputs")?;
        for(name,value)in [("namespace",json!(namespace)),("revision",json!(revision)),("seed",invocation["seed"].clone()),
            ("task",q["task"].clone()),("selection",q["selection"].clone())]{
            if contract.inputs.contains_key(name)&&supplied.get(name).is_none_or(Value::is_null){supplied.insert(name.into(),value);}
        }
        invocation["inputs"]=Value::Object(contract.inputs.keys().map(|name|(name.clone(),supplied.remove(name).unwrap_or(Value::Null))).collect());
        operative::contracts::require_all(&contract.preconditions,&invocation["inputs"],b)?;
        let binding_accounting=b.receipt();
        if retain_ordinary||self.direct_experience_enabled(&invocation){
            let binding=json!({"contract":contract.id,"roles":contract.inputs.keys().collect::<Vec<_>>(),"namespace":namespace,"revision":revision,
                "seed":invocation["seed"],"inputsDigest":operative::digest("derivative-bound-native-input",&invocation["inputs"])? ,"accounting":binding_accounting});
            let mut retained=if retain_ordinary{self.retain_direct_invocation(&invocation,b,cancel)?}
                else{self.observe_direct_invocation(&invocation,b,cancel)?};
            retained["inputBinding"]=binding;return Ok(retained);
        }
        let mut result=self.invoke_metered(&invocation,b,cancel.clone())?;
        result["hostInputBinding"]=json!({"contract":contract.id,"roles":contract.inputs.keys().collect::<Vec<_>>(),"namespace":namespace,"revision":revision,
            "seed":invocation["seed"],"inputsDigest":operative::digest("derivative-bound-native-input",&invocation["inputs"])? ,"accounting":binding_accounting});
        let mut retained=self.accept_production_metered(&result,b,&cancel)?;retained["inputBinding"]=result["hostInputBinding"].clone();Ok(retained)
    }
}

#[cfg(test)]
mod retained_raster_tests{
    use super::*;

    #[test]
    fn ordinary_restoration_preserves_alpha_only_under_real_enrolled_support()->Result<()>{
        assert!(retained_raster_preserve_alpha(&json!({}),true)?);
        assert!(!retained_raster_preserve_alpha(&json!({}),false)?);
        assert!(!retained_raster_preserve_alpha(&json!({"preserveSourceAlpha":false}),true)?);
        assert!(retained_raster_preserve_alpha(&json!({"preserveSourceAlpha":true}),false).is_err());
        assert!(retained_raster_preserve_alpha(&json!({"preserveSourceAlpha":"false"}),true).is_err());
        Ok(())
    }

    #[test]
    fn refinement_pair_rejects_stale_raw_identity_even_for_retained_candidate(){
        let raw=json!({"resource":"raw-png","namespace":"owner","revision":"exact","sha256":"original"});
        let handle=json!({"object":"raw-png","namespace":"owner","revision":"exact"});
        let candidate=json!({"rawBaseline":{"source":handle.clone(),"sha256":"original","replacement":"not-authorized"}});
        let mut construction=json!({"schema":"asterion.retained-tiled-visual-construction/1","revision":"exact",
            "source":{"handle":handle,"sha256":"original"},"editSelection":{"schema":"asterion.image-region-correction/1"}});
        assert!(refinement_uses_raw_baseline(&raw,&candidate,&construction));
        construction["source"]["sha256"]=json!("another-original");
        assert!(!refinement_uses_raw_baseline(&raw,&candidate,&construction));
        construction["source"]["sha256"]=json!("original");
        construction["source"]["handle"]["revision"]=json!("another-revision");
        assert!(!refinement_uses_raw_baseline(&raw,&candidate,&construction));
    }

    #[test]
    fn proportional_enlargement_admits_only_actual_raw_provenance()->Result<()>{
        let mut policy=json!({"maximumPixels":96,"maximumTiles":6,"tileExtent":[5,5],"overlap":1});
        assert_eq!(retained_enlargement_target([6,4],&policy),Some([12,8]));
        policy["maximumPixels"]=json!(95);
        assert_eq!(retained_enlargement_target([6,4],&policy),Some([9,6]));
        policy["maximumTiles"]=json!(3);
        assert_eq!(retained_enlargement_target([6,4],&policy),None);
        assert_eq!(retained_enlargement_target([6,4],&Value::Null),None);
        let grid=proportional_enlargement_grid([2,1],[4,2])?;
        assert!(proportional_enlargement_grid([2,1],[4,3]).is_err());
        assert!(proportional_enlargement_grid([2,1],[2,1]).is_err());
        let hash="a".repeat(64);
        let raw=json!({"sha256":hash,"resource":"raw-png","namespace":"owner","revision":"exact","replacement":"not-authorized"});
        let candidate=json!({"width":4,"height":2});
        let mut construction=json!({"schema":"asterion.retained-tiled-visual-construction/1","revision":"exact",
            "referenceMode":"reconstruction","source":{"sha256":hash,"handle":{"object":"raw-png","namespace":"owner","revision":"exact"},
                "native":{"width":2,"height":1,"presentationOrientationApplied":true}},
            "reconstructionCanvas":{"originalOrientedExtent":[2,1],"outputExtent":[4,2],
                "generatedDetailAuthority":"learned-reconstruction-not-observed-source-detail"},
            "exportVerification":{"extent":[4,2],"completePixelCoverage":true,"exactCorrection":null}});
        assert!(retained_enlargement_uses_raw(&raw,&candidate,&construction,&grid));
        construction["source"]["handle"]["object"]=json!("another-png");
        assert!(!retained_enlargement_uses_raw(&raw,&candidate,&construction,&grid));
        construction["source"]["handle"]["object"]=json!("raw-png");
        construction["referenceMode"]=json!("creative-reference");
        assert!(!retained_enlargement_uses_raw(&raw,&candidate,&construction,&grid));
        Ok(())
    }

    #[test]
    fn exact_fixed_raster_refinement_uses_the_retained_original_and_codec_receipt() {
        let handle=json!({"namespace":"producer","revision":"exact","object":"raw-png"});
        let raw=json!({"namespace":"producer","revision":"exact","resource":"raw-png",
            "sha256":"actual-original","replacement":"not-authorized"});
        let candidate=json!({"width":4,"height":3});
        let mut construction=json!({"profile":"E01","revision":"exact","numericPolicy":"strict-reference-v1",
            "ownedOperations":{"edit_localization":"locate","exact_edit_export":"encode"},
            "source":{"handle":handle,"sourceSha256":"actual-original"},"exactCorrection":{
                "sourceSha256":"actual-original","extent":[4,3],"protectedSourceCodesWrittenDirectly":true,
                "selectedPixels":4,"protectedOrUnaffectedPixels":8,"independentOriginalComparison":"pending"}});
        assert!(retained_raster_construction(&json!({"type":"owned:visual-construction","payload":construction}),
            "E01","exact"));
        assert!(refinement_uses_raw_baseline(&raw,&candidate,&construction));
        construction["source"]["handle"]["revision"]=json!("self");
        assert!(!refinement_uses_raw_baseline(&raw,&candidate,&construction));
        construction["source"]["handle"]["revision"]=json!("exact");
        construction["exactCorrection"]["protectedOrUnaffectedPixels"]=json!(7);
        assert!(!refinement_uses_raw_baseline(&raw,&candidate,&construction));
    }

    #[test]
    fn independent_refinement_selects_only_strict_fully_measured_restoration() {
        let mut measured = json!({"exactColorAuthority":true,"preservesProtected":true,"preservesAlpha":true,
            "editablePixels":2,"protectedPixels":1,"changedEditablePixels":2,"referenceSamples":2,
            "referenceAlphaMatches":true,"rawError":450,"candidateError":0});
        assert!(refinement_candidate_wins(&measured,3,300,false).unwrap());
        assert!(!refinement_candidate_wins(&measured,3,300,true).unwrap());
        assert!(!refinement_candidate_wins(&measured,3,451,false).unwrap());
        measured["candidateError"] = json!(451);
        assert!(!refinement_candidate_wins(&measured,3,1,false).unwrap());
        measured["candidateError"] = json!(0);
        measured["referenceSamples"] = json!(1);
        assert!(!refinement_candidate_wins(&measured,3,1,false).unwrap());
        measured["referenceSamples"] = json!(2);
        measured["preservesAlpha"] = json!(false);
        assert!(!refinement_candidate_wins(&measured,3,1,false).unwrap());
        measured["preservesAlpha"] = json!(true);
        measured["candidateError"] = json!(2 * 3 * 65535 + 1);
        assert!(refinement_candidate_wins(&measured,3,1,false).is_err());
    }

    #[test]
    fn exact_hidden_source_codes_complete_coverage_without_fabricated_visible_samples()->Result<()>{
        let mut measurement=json!({"exactColorAuthority":true,"preservesProtected":true,"preservesAlpha":true,
            "editablePixels":2,"protectedPixels":1,"changedEditablePixels":1,
            "referenceSamples":1,"referenceAlphaMatches":true,"rawError":450,"candidateError":0,
            "transparentEditablePixels":1,"preservesTransparentSourceCodes":true});
        assert!(refinement_candidate_wins(&measurement,3,300,false)?);
        measurement["preservesTransparentSourceCodes"]=json!(false);
        assert!(!refinement_candidate_wins(&measurement,3,300,false)?);
        measurement["preservesTransparentSourceCodes"]=json!(true);
        measurement["transparentEditablePixels"]=json!(2);
        assert!(refinement_candidate_wins(&measurement,3,300,false).is_err());
        measurement["transparentEditablePixels"]=json!(1);
        measurement.as_object_mut().unwrap().remove("preservesTransparentSourceCodes");
        assert!(refinement_candidate_wins(&measurement,3,300,false).is_err());
        Ok(())
    }

    #[test]
    fn independent_refinement_set_requires_unique_best_and_consistent_raw() -> Result<()> {
        let review = |error| json!({"rawError":450,"editablePixels":2,"referenceSamples":2,"candidateError":error});
        let mut rank = RefinementRanking::default();
        assert_eq!(rank.winner(), None);
        rank.observe(0, &review(90))?;
        rank.observe(1, &review(30))?;
        rank.observe(2, &review(60))?;
        assert_eq!(rank.winner(), Some(1));
        rank.observe(3, &review(30))?;
        assert_eq!(rank.winner(), None);
        rank.observe(4, &review(10))?;
        assert_eq!(rank.winner(), Some(4));
        let mut incompatible = review(1);
        incompatible["rawError"] = json!(449);
        assert!(rank.observe(5, &incompatible).is_err());
        assert_eq!(rank.winner(), Some(4));
        Ok(())
    }

    #[test]
    fn retained_refinement_requires_a_live_exact_independent_signed_review() -> Result<()> {
        use crate::neutral::identity::{Genesis, RevisionManifest};
        use ed25519_dalek::{Signer, SigningKey};

        let key = SigningKey::from_bytes(&[84; 32]);
        let reviewer_key = SigningKey::from_bytes(&[85; 32]);
        let namespace = |byte: u8| {
            let mut id = [byte; 16];
            id[6] = 0x4c;
            id[8] = 0x8c;
            NamespaceId(id)
        };
        let owner = namespace(84);
        let reviewer = namespace(85);
        let hex = |z: &[u8]| z.iter().map(|b| format!("{b:02x}")).collect::<String>();
        let envelope = |domain: &str, body: &Value, signer: &SigningKey| -> Result<Value> {
            let digest = operative::digest(domain, body)?;
            Ok(json!({"body":body,"proof":{"publicKey":hex(&signer.verifying_key().to_bytes()),
                "signature":hex(&signer.sign(digest.as_bytes()).to_bytes())}}))
        };
        let dir = tempfile::tempdir()?;
        let path = dir.path().join("refinement-authority.asterion");
        let cancel = AtomicBool::new(false);
        let mut trust = TrustedKeys::default();
        trust.keys.insert(owner, BTreeSet::from([key.verifying_key().to_bytes()]));
        let physical = ReadLimits::default();
        let mut writer = Writer::create(&path, physical)?;
        let genesis = writer.put(ChunkKind::AUTHORITY, &Genesis::bind(owner, "refinement-authority", &key)?.bytes()?)?;
        let signed = SignedManifest::sign(RevisionManifest::new(owner, genesis, None)?,
            AuthorityScope::publication(owner, 0), &key)?;
        writer.commit(signed, |manifest| trust.authorize(manifest), &cancel)?;
        drop(writer);
        let trust_options = BTreeMap::from([
            (owner.to_string(), vec![hex(&key.verifying_key().to_bytes())]),
            (reviewer.to_string(), vec![hex(&reviewer_key.verifying_key().to_bytes())]),
        ]);
        let options = json!({"trustedKeys":trust_options,"observedTime":40});
        let mut session = NativeSession::open(&path, &options)?;
        let pair = json!({"profile":"E01","extent":[3,1],"comparisonState":"requires-independent-measurement",
            "rawBaseline":{"namespace":session.source.namespace(),"revision":session.source.revision(),
                "object":"raw","resource":"raw-png","sha256":"a".repeat(64),"replacement":"not-authorized"},
            "candidate":{"namespace":session.source.namespace(),"revision":session.source.revision(),
                "object":"candidate","resource":"candidate-png","sha256":"b".repeat(64)}});
        let policy = json!({"schema":"asterion.retained-raster-refinement-policy/1","profile":"E01",
            "rawBaseline":pair["rawBaseline"],"extent":pair["extent"],"truthDigest":"c".repeat(64),
            "referenceSha256":"d".repeat(64),"reviewerNamespace":reviewer.to_string(),
            "reviewerKey":hex(&reviewer_key.verifying_key().to_bytes()),"reviewerEpoch":2,
            "minimumCodeImprovement":300,"validFrom":20,"expiresAt":50});
        let mut review = json!({"schema":"asterion.retained-raster-refinement-review/1",
            "policyDigest":operative::digest(REFINEMENT_POLICY_DOMAIN,&policy)?,
            "pairDigest":operative::digest(REFINEMENT_PAIR_DOMAIN,&pair)?,
            "truthDigest":policy["truthDigest"],"referenceSha256":policy["referenceSha256"],
            "reviewerEpoch":2,"measuredAt":30,
            "referenceReadback":{"sha256":policy["referenceSha256"],"decodedRgbaSha256":"e".repeat(64),
                "sampleFormat":"rgba16-expanded","extent":pair["extent"],"sampleCount":2},
            "measurement":{"exactColorAuthority":true,"preservesProtected":true,"preservesAlpha":true,
                "editablePixels":2,"protectedPixels":1,"changedEditablePixels":2,"referenceSamples":2,
                "referenceAlphaMatches":true,"rawError":450,"candidateError":0}});
        let authority = envelope(REFINEMENT_POLICY_DOMAIN, &policy, &key)?;
        let admitted = json!({"refinementPolicy":authority,
            "refinementReview":envelope(REFINEMENT_REVIEW_DOMAIN, &review, &reviewer_key)?});
        let run = |s: &mut NativeSession, command: &Value, actual: &Value| {
            let mut b = Budget::new(Limits{work:100_000_000,..Limits::default()}, &cancel);
            s.select_independent_refinement(command, actual, &mut b)
        };
        let (resident,scratch)=refinement_authority_workspace(
            &[&admitted["refinementPolicy"],&admitted["refinementReview"]],1<<24,8192)?;
        assert!(resident>16384,"ordinary signed review exceeds former wire-sized residency cap");
        // Deny the exact same fully signed authority when its real scratch
        // does not fit the caller's independent memory grant.
        let mut constrained=Budget::new(Limits{work:100_000_000,memory_bytes:scratch-1,..Limits::default()},&cancel);
        assert!(session.select_independent_refinement(&admitted,&pair,&mut constrained).is_err());
        assert!(session.view_state["selected"].is_null());
        assert_eq!(run(&mut session, &admitted, &pair)?["candidateSelected"], true);
        assert_eq!(session.view_state["selected"]["object"], "candidate");

        let mut unrelated = pair.clone();
        unrelated["candidate"]["resource"] = json!("another-candidate-png");
        assert!(run(&mut session, &admitted, &unrelated).is_err());
        assert_eq!(session.view_state["selected"]["object"], "candidate");
        let mut modified = admitted.clone();
        modified["refinementReview"]["body"]["measurement"]["candidateError"] = json!(451);
        assert!(run(&mut session, &modified, &pair).is_err());

        review["measurement"]["candidateError"] = json!(451);
        let rejected = json!({"refinementPolicy":authority,
            "refinementReview":envelope(REFINEMENT_REVIEW_DOMAIN, &review, &reviewer_key)?});
        assert_eq!(run(&mut session, &rejected, &pair)?["candidateSelected"], false);
        assert_eq!(session.view_state["selected"]["object"], "raw");

        let mut legacy=admitted["refinementReview"]["body"].clone();
        legacy.as_object_mut().unwrap().remove("referenceReadback");
        let digest_only=json!({"refinementPolicy":authority,
            "refinementReview":envelope(REFINEMENT_REVIEW_DOMAIN,&legacy,&reviewer_key)?});
        assert_eq!(run(&mut session,&digest_only,&pair)?["candidateSelected"],false);
        assert_eq!(session.view_state["selected"]["object"],"raw");

        let mut revoked = options.clone();
        revoked["revokedKeys"] = json!([hex(&reviewer_key.verifying_key().to_bytes())]);
        let mut read_after_revocation = NativeSession::open(&path, &revoked)?;
        assert!(run(&mut read_after_revocation, &admitted, &pair).is_err());
        assert!(read_after_revocation.view_state["selected"].is_null());
        Ok(())
    }

    #[test]
    fn retained_tiled_raster_uses_actual_prior_typed_conditioning(){
        let legacy=json!({"nativeConstruction":{"nativeConstruction":{"style":"single-frame"}}});
        let mut tiled=legacy.clone();
        tiled["schema"]=json!("asterion.retained-tiled-visual-construction/1");
        tiled["globalNativeConditioning"]=json!({"nativeConstruction":{"nativeConstruction":{"style":"tiled"}}});
        assert_eq!(retained_visual_correction_base(&legacy),&json!({"style":"single-frame"}));
        assert_eq!(retained_visual_correction_base(&tiled),&json!({"style":"tiled"}));
        tiled["globalNativeConditioning"]=Value::Null;
        assert!(retained_visual_correction_base(&tiled).is_null());
    }
}
