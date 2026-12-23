//! E04 contextual presentation of the actual retained frame/region correction.
//! The producer owns the proposal and exact splice. This adapter cannot
//! manufacture a correction contract or silently replace a Motion-bound result.
use super::*;
#[path="native_animation_study.rs"]pub(super) mod study;

struct AnimationScope<'a>{
    record:&'a Value,
    state:&'a Value,
    construction:&'a str,
    resource:&'a str,
    extent:[usize;5],
    duration:operative::contracts::Rational,
    format:&'a str,
    motion_bound:bool,
    kinematic:bool,
    physical:bool,
}

fn animation_extent(state:&Value)->Result<[usize;5]>{
    let axes=state["media"]["shape"].as_array().filter(|v|v.len()==5).ok_or("E_TYPE: actual NCTHW animation")?;
    let mut shape=[0usize;5];
    for(i,n)in axes.iter().enumerate(){shape[i]=usize::try_from(n.as_u64().filter(|n|*n>0).ok_or("E_TYPE: positive animation extent")?)?;}
    if shape[0]!=1||!matches!(shape[1],1|3|4){return Err("E_TYPE: retained animation channels".into());}
    let count=shape.iter().try_fold(1usize,|a,n|a.checked_mul(*n).ok_or("E_LIMIT: retained animation extent"))?;
    if state["media"]["values"].as_array().is_none_or(|rows|rows.len()!=count){return Err("E_INTEGRITY: retained animation samples".into());}
    Ok(shape)
}
fn uniform_clock(state:&Value,frames:usize,b:&mut Budget<'_>)->Result<operative::contracts::Rational>{
    let rows=state["durations"].as_array().filter(|rows|rows.len()==frames).ok_or("E_INTEGRITY: actual animation clock")?;
    let tick:operative::contracts::Rational=serde_json::from_value(rows[0].clone())?;
    tick.validate()?;
    if tick.numerator<=0{return Err("E_RANGE: positive animation duration".into());}
    for row in rows{b.charge(1,0)?;if row!=&rows[0]{return Err("E_CAPABILITY: this producer requires the original uniform exact clock".into());}}
    let n=tick.numerator.checked_mul(i64::try_from(frames)?).ok_or("E_LIMIT: actual animation duration")?;
    operative::contracts::Rational::new(n,tick.denominator)
}
// The inspection clock is source-relative and exact even beyond JavaScript's
// safe integer interval. It is not a conventional encoder timing receipt.
pub(super) fn retained_frame_clock(delay:&Value,frame:usize,frames:usize)->Result<Value>{
    use operative::contracts::Rational;
    if frame>=frames{return Err("E_RANGE: actual retained inspection frame".into());}
    let tick:Rational=serde_json::from_value(delay.clone())?;
    tick.validate()?;
    if tick.numerator<=0{return Err("E_RANGE: actual positive retained inspection clock".into());}
    let elapsed=|index:usize|->Result<Value>{
        let numerator=tick.numerator.checked_mul(i64::try_from(index)?).ok_or("E_LIMIT: retained inspection clock")?;
        Ok(json!([numerator.to_string(),tick.denominator.to_string()]))
    };
    Ok(json!({"start":elapsed(frame)?,"end":elapsed(frame+1)?,"duration":elapsed(frames)?}))
}
#[cfg(test)]
mod retained_inspection_clock_tests{
    use super::*;
    #[test]
    fn exact_source_frame_cuts_remain_distinct_past_browser_integer_precision(){
        let delay=json!({"numerator":9007199254740993i64,"denominator":9007199254740992u64});
        assert_eq!(retained_frame_clock(&delay,0,2).unwrap(),json!({
            "start":["0","9007199254740992"],"end":["9007199254740993","9007199254740992"],
            "duration":["18014398509481986","9007199254740992"]}));
        let next=retained_frame_clock(&delay,1,2).unwrap();
        assert_eq!(next["start"],json!(["9007199254740993","9007199254740992"]));
        assert_eq!(next["end"],next["duration"]);
        assert!(retained_frame_clock(&delay,2,2).is_err());
    }
}
pub(super) fn correction_rect(value:&Value,width:usize,height:usize)->Result<[usize;4]>{
    let rows=value.as_array().filter(|rows|rows.len()==4).ok_or("E_TYPE: selected native half-open pixel rectangle")?;
    let mut rect=[0usize;4];
    for(i,v)in rows.iter().enumerate(){rect[i]=usize::try_from(v.as_u64().ok_or("E_TYPE: exact native pixel boundary")?)?;}
    if rect[0]>=rect[2]||rect[1]>=rect[3]||rect[2]>width||rect[3]>height{return Err("E_RANGE: selected native pixel rectangle".into());}
    Ok(rect)
}
fn animation_preview(scope:&AnimationScope<'_>,frame:usize,edge:usize,b:&mut Budget<'_>)->Result<Value>{
    animation_tensor_preview(scope.state,scope.extent,frame,edge,b)
}
fn animation_tensor_preview(state:&Value,extent:[usize;5],frame:usize,edge:usize,b:&mut Budget<'_>)->Result<Value>{
    let [_,channels,frames,height,width]=extent;
    if frame>=frames||edge==0||edge>256{return Err("E_RANGE: selected frame or preview viewport".into());}
    let largest=width.max(height);
    let pw=if largest<=edge{width}else{width.checked_mul(edge).ok_or("E_LIMIT: preview extent")?.div_ceil(largest).max(1)};
    let ph=if largest<=edge{height}else{height.checked_mul(edge).ok_or("E_LIMIT: preview extent")?.div_ceil(largest).max(1)};
    let pixels=pw.checked_mul(ph).ok_or("E_LIMIT: preview pixels")?;
    let bytes=(pixels as u64).checked_mul(96).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: animation preview storage")?;
    if bytes>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: selected frame preview".into());}
    let values=state["media"]["values"].as_array().ok_or("E_INTEGRITY: retained samples")?;
    let mut rgba=Vec::<u32>::new();rgba.try_reserve_exact(pixels)?;
    // The enrolled producer's actual signed-unit NCTHW codec was checked
    // before entering this bounded nearest-sample presentation. This is a
    // native sample preview, not a replacement conventional export.
    for y in 0..ph{b.charge(pw as u64*4,0)?;b.check()?;
        let sy=y*height/ph;
        for x in 0..pw{
            let sx=x*width/pw;
            let sample=|channel:usize|->Result<u32>{
                if channel==3&&channels<4{return Ok(255);}
                let ch=if channels==1{0}else{channel};
                let index=((ch*frames+frame)*height+sy)*width+sx;
                let v=values[index].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite retained image sample")?;
                Ok(((v.clamp(-1.,1.)+1.)*127.5).round()as u32)
            };
            rgba.push((sample(3)?<<24)|(sample(0)?<<16)|(sample(1)?<<8)|sample(2)?);
        }
    }
    Ok(json!({"frame":frame,"width":pw,"height":ph,"sourceExtent":[width,height],"argb":rgba,
        "projection":"nearest-native-signed-unit-samples","conventionalExport":false}))
}
// A retained vector source is neither an editable dense correction state
// nor a planar learned window. Inspect the producer's actual source samples
// without asking for a correction capability, redrawing or decoding a GIF.
fn vector_frame_hash(state:&Value,extent:[usize;5],frame:usize,b:&mut Budget<'_>)->Result<String>{
    use sha2::{Digest as _,Sha256};
    let [_,channels,frames,h,w]=extent;
    if channels!=4||frame>=frames{return Err("E_RANGE: actual vector RGBA frame".into());}
    let area=w.checked_mul(h).ok_or("E_LIMIT: vector source area")?;
    let stride=frames.checked_mul(area).ok_or("E_LIMIT: vector source stride")?;
    let values=state["media"]["values"].as_array().ok_or("E_INTEGRITY: actual vector tensor values")?;
    if stride.checked_mul(4)!=Some(values.len()){return Err("E_INTEGRITY: vector tensor extent".into());}
    let mut sha=Sha256::new();
    let mut bytes=[0u8;4096];
    for start in (0..area).step_by(1024){
        let n=(area-start).min(1024);
        b.charge(n as u64*24,0)?;b.check()?;
        for i in 0..n{for c in 0..4{
            let value=values[c*stride+frame*area+start+i].as_f64()
                .filter(|v|(-1.0..=1.0).contains(v)).ok_or("E_INTEGRITY: vector signed-unit sample")?;
            bytes[i*4+c]=((value+1.)*127.5).round()as u8;
        }}
        sha.update(&bytes[..n*4]);
    }
    Ok(format!("{:x}",sha.finalize()))
}

impl NativeSession{
    fn retained_vector_frame(&self,id:&str,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let row=self.generated.get(id).ok_or("E_REFERENT: vector animation")?;
        let native=&row["payload"];
        let construction=operative::field(native,"construction")?;
        let resource=operative::field(native,"resource")?;
        let record=self.generated.get(construction).ok_or("E_REFERENT: vector construction")?;
        let state=&record["payload"];
        let observed=&state["rendererObservation"];
        let operation=operative::field(native,"vectorProducer")?;
        let info=self.resource_info_bounded(resource,b)?;
        if row["type"]!="media:animation"||native["role"]!="executable.results"||native["native2D"]!=true||
            native["vectorAnimation"]!=true||record["type"]!="owned:E04-construction"||state["producer"]!=operation||
            observed["terminalFrameEmitted"]!=false||observed["digestCodec"]!="raw-straight-rgba8-row-major-sha256"||
            info["construction"]!=construction||info["mime"]!=native["mime"]||!self.artifacts.contains_key(resource){
            return Err("E_INTEGRITY: actual retained vector animation and renderer".into());
        }
        for (key,value) in [(id,native),(construction,state),(resource,&info)]{
            self.retained_output_right(key,value,"local")?;
            self.check_output_retention(&value["consumption"],"local",cancel)?;
        }
        let extent=|field:&str|->Result<usize>{Ok(usize::try_from(native[field].as_u64().filter(|n|*n>0)
            .ok_or("E_INTEGRITY: retained vector source extent")?)?)};
        let (width,height,frames)=(extent("width")?,extent("height")?,extent("frameCount")?);
        let frame=usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: actual vector source sample")?)?;
        let edge=usize::try_from(q["maxEdge"].as_u64().unwrap_or(192))?;
        if frame>=frames||edge==0||edge>256{return Err("E_RANGE: retained vector source sample".into());}
        if observed["width"]!=native["width"]||observed["height"]!=native["height"]{
            return Err("E_INTEGRITY: actual vector renderer canvas".into());
        }
        let (mut preview,tick)=match state["schema"].as_str(){
            Some("asterion.native-vector-animation-state/1") if operation.starts_with("produce/planar-vector/")=>{
                if !state["media"].is_object(){return Ok(json!({"available":false,"reason":"no-retained-vector-tensor"}));}
                let shape=animation_extent(state)?;
                if shape!=[1,4,frames,height,width]||observed["nativeRasterDigests"].as_array().is_none_or(|rows|rows.len()!=frames){
                    return Err("E_INTEGRITY: actual vector source tensor or frame digests".into());
                }
                uniform_clock(state,frames,b)?;
                if state["durations"]!=native["durations"]{return Err("E_INTEGRITY: vector source clock differs".into());}
                let hash=vector_frame_hash(state,shape,frame,b)?;
                if observed["nativeRasterDigests"][frame]!=hash{return Err("E_INTEGRITY: vector source RGBA digest".into());}
                let _retained=self.reserve_external((edge as u64).pow(2)*96+65536)?;
                let mut value=animation_tensor_preview(state,shape,frame,edge,b)?;
                value["decodedRgbaSha256"]=json!(hash);
                (value,&state["durations"][0])
            }
            Some("asterion.native-vector-animation-state/2") if operation.starts_with("produce/planar-vector-task/")=>{
                let journal=state["frameJournal"].as_array().filter(|rows|rows.len()==frames)
                    .ok_or("E_INTEGRITY: retained vector journal extent")?;
                let entry=&journal[frame];
                if observed["frameCount"]!=frames as u64||observed["frame"]!=frames as u64||observed["endpointIsObservationOnly"]!=true||
                    observed["startRasterDigest"]!=journal[0]["rawDigest"]||entry["index"]!=frame as u64||entry["duration"]!=state["clock"]{
                    return Err("E_INTEGRITY: retained vector frame clock or terminal observation".into());
                }
                let name=operative::field(entry,"name")?;
                let prefix=format!("{}@{}/",self.source.namespace(),self.source.revision());
                let image=name.strip_prefix(&prefix).ok_or("E_INTEGRITY: exact vector frame namespace and revision")?;
                let png=self.resource_info_bounded(image,b)?;
                if png["mime"]!="image/png"||png["sha256"]!=entry["sha256"]||png["construction"]!=construction||
                    !self.artifacts.contains_key(image){return Err("E_INTEGRITY: actual vector PNG identity".into());}
                self.retained_output_right(image,&png,"local")?;
                self.check_output_retention(&png["consumption"],"local",cancel)?;
                let value=self.retained_journal_preview(image,&png,frame,[width,height],edge,b)?;
                if value["decodedRgbaSha256"]!=entry["rawDigest"]{return Err("E_INTEGRITY: decoded vector source RGBA digest".into());}
                (value,&state["clock"])
            }
            _=>return Err("E_SCOPE: vector animation producer and retained state differ".into())
        };
        preview["clock"]=retained_frame_clock(tick,frame,frames)?;
        preview["namespace"]=json!(self.source.namespace());preview["revision"]=json!(self.source.revision());
        preview["object"]=json!(id);preview["frameCount"]=json!(frames);
        if q.get("studyTrack").is_some(){
            let _context=self.reserve_external(65536)?;
            preview["overlay"]=study::vector(q,state,frame)?;
        }
        b.output(&preview)?;Ok(preview)
    }
}

// Read only the actual authored region/point and the corresponding solved
// sample. UI positions are not trusted as authored point identities.
fn planar_point(scope:&AnimationScope<'_>,region:&str,point:usize,frame:usize,b:&mut Budget<'_>)->Result<Value>{
    let regions=scope.record["motionConstruction"]["artwork"]["regions"].as_array().ok_or("E_INTEGRITY: retained artwork regions")?;
    let row=regions.iter().find(|row|row["id"]==region).ok_or("E_REFERENT: actual authored motion region")?;
    let points=row["points"].as_array().ok_or("E_INTEGRITY: actual native points")?;
    if point>=points.len(){return Err("E_RANGE: actual region point".into());}
    let offset=usize::try_from(row["pointOffset"].as_u64().ok_or("E_INTEGRITY: native point offset")?)?;
    let global=offset.checked_add(point).ok_or("E_LIMIT: native point index")?;
    let pose=scope.state["motionBoundary"]["frames"].get(frame).ok_or("E_RANGE: actual solved motion sample")?;
    let region_pin=scope.state["motionBoundary"]["pointRegions"].get(global).ok_or("E_INTEGRITY: point region mapping")?;
    if region_pin!=region{return Err("E_INTEGRITY: retained region point mapping".into());}
    let position=pose["points"].get(global).ok_or("E_INTEGRITY: actual solved point")?;
    let velocity=pose["velocity"].as_array().ok_or("E_INTEGRITY: actual solved point velocity")?;
    let start=global.checked_mul(2).ok_or("E_LIMIT: velocity index")?;
    let v=velocity.get(start..start.checked_add(2).ok_or("E_LIMIT: velocity index")?).ok_or("E_INTEGRITY: actual solved point velocity")?;
    if position.as_array().is_none_or(|p|p.len()!=2||p.iter().any(|x|x.as_f64().is_none_or(|n|!n.is_finite())))||
        v.iter().any(|x|x.as_f64().is_none_or(|n|!n.is_finite())){return Err("E_INTEGRITY: actual native point coordinates".into());}
    b.charge(1,0)?;
    let anchor=row["anchors"].as_array().is_some_and(|rows|rows.iter().any(|value|value.as_u64()==Some(point as u64)));
    let actuator=scope.record["motionConstruction"]["artwork"]["dynamics"]["correctionActuators"].as_array()
        .and_then(|rows|rows.iter().find(|row|row["region"]==region&&row["point"]==point as u64));
    let result=json!({"region":region,"point":point,"frame":frame,"position":position,"velocity":v,
        "anchor":anchor,"selectable":!anchor&&(!scope.physical||actuator.is_some()),"physical":scope.physical,
        "actuator":actuator.map(|row|json!({"maximumForce":row["maximumForce"],"forceUnit":row["forceUnit"],
            "positionTolerance":row["positionTolerance"],"velocityTolerance":row["velocityTolerance"]}))});
    b.output(&result)?;Ok(result)
}
fn planar_points(scope:&AnimationScope<'_>,frame:usize,after:usize,limit:usize,b:&mut Budget<'_>)->Result<(Vec<Value>,Option<usize>)>{
    let regions=scope.record["motionConstruction"]["artwork"]["regions"].as_array().ok_or("E_INTEGRITY: retained artwork regions")?;
    let mut index=0usize;let mut result=Vec::new();
    for row in regions{
        b.charge(1,0)?;
        let id=operative::field(row,"id")?;let points=row["points"].as_array().ok_or("E_INTEGRITY: actual native points")?;
        for point in 0..points.len(){
            b.charge(1,0)?;
            if index>=after{
                if result.len()==limit{return Ok((result,Some(index)));}
                result.push(planar_point(scope,id,point,frame,b)?);
            }
            index=index.checked_add(1).ok_or("E_LIMIT: actual point count")?;
        }
    }
    if after>index{return Err("E_RANGE: actual point page offset".into());}
    Ok((result,None))
}
impl NativeSession{
    fn animation_scope<'a>(&'a self,id:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Option<AnimationScope<'a>>>{
        let Some(record)=self.generated.get(id)else{return Ok(None);};
        let native=&record["payload"];
        if record["type"]!="media:animation"||native["role"]!="executable.results"||native["native2D"]!=true{return Ok(None);}
        let construction=operative::field(native,"construction")?;
        let resource=operative::field(native,"resource")?;
        let actual=self.generated.get(construction).ok_or("E_INCOMPLETE: actual retained animation construction")?;
        let retained=&actual["payload"];
        let state=&retained["animationSourceState"];
        if actual["type"]!="owned:E04-construction"||retained["profile"]!="E04"||
            retained["revision"]!=self.source.revision()||state["schema"]!="asterion.native-animation-state/1"||!state["motionBound"].is_boolean(){return Ok(None);}
        let motion_bound=state["motionBound"]==true;
        let mut kinematic=false;let mut physical=false;
        if motion_bound{
            let motion=&retained["motionConstruction"];
            let sources=motion["sources"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: original Motion selections")?;
            if !retained["source"]["handle"].is_object()||!motion["artwork"]["regions"].is_array()||
                !state["motionSignature"].is_string()||!state["motionBoundary"]["authority"].is_string()||
                !state["motionBoundary"]["frames"].is_array()||!state["motionBoundary"]["pointRegions"].is_array()||
                retained["motionVerification"]["complete"]!=true||retained["motionVerification"]["coherent"]!=true{
                return Ok(None);
            }
            for row in sources{
                b.charge(1,0)?;
                if row["source"]["namespace"]!=row["pin"]["namespace"]||row["source"]["revision"]!=row["pin"]["revision"]{
                    return Err("E_INTEGRITY: original Motion input authority".into());
                }
            }
            let fields=motion["sampled"]["fields"].as_array().ok_or("E_INTEGRITY: actual sampled Motion fields")?;
            physical=!motion["solved"]["nativeMechanicalCycle"].is_null()||!motion["artwork"]["dynamics"].is_null()||fields.iter().any(|field|
                matches!(field["effect"].as_str(),Some("force"|"soft-trajectory"))||!field["nativeDriver"]["stateLaw"].is_null());
            kinematic=!physical||motion["artwork"]["dynamics"]["correctionActuators"].as_array().is_some_and(|v|!v.is_empty());
        }
        let info=self.resource_info_bounded(resource,b)?;
        if !self.artifacts.contains_key(resource)||info["construction"]!=construction||info["mime"]!=native["mime"]{return Err("E_INTEGRITY: animation artifact construction pin".into());}
        for(identity,body)in [(id,native),(construction,retained),(resource,&info)]{
            self.retained_output_right(identity,body,"local")?;self.check_output_retention(&body["consumption"],"local",cancel)?;
        }
        let extent=animation_extent(state)?;
        if native["width"]!=extent[4]as u64||native["height"]!=extent[3]as u64||native["frameCount"]!=extent[2]as u64||
            native["durations"]!=state["durations"]{return Err("E_INTEGRITY: native animation presentation extent or clock".into());}
        let duration=uniform_clock(state,extent[2],b)?;
        let format=operative::field(retained,"exportFormat")?;
        // Confirm the numerical display domain against the actual signed
        // codec program of the producing closure rather than the MIME label.
        let codec=operative::field(&retained["ownedOperations"],"export")?;
        let codec=self.source.record("mechanisms",codec,b)?.ok_or("E_REFERENT: native animation codec mechanism")?;
        let program=operative::field(&codec["payload"],"program")?;
        let program=self.source.record("objects",program,b)?.ok_or("E_REFERENT: actual codec program")?;
        if program["payload"]["schema"]!="asterion.codec/1"||program["payload"]["layout"]!="NCTHW"||
            program["payload"]["sampleDomain"]!="signed-unit"{return Ok(None);}
        Ok(Some(AnimationScope{record:retained,state,construction,resource,extent,duration,format,motion_bound,kinematic,physical}))
    }

    pub(super) fn retained_animation_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.foreign_request(q)||q["hostView"]==true||q["outputView"]==true||
            q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){return Err("E_PERMISSION: open the exact local Animation producer".into());}
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(4)){return Ok(json!({"available":false,"reason":"not-an-animation-producer"}));}
        let id=operative::field(q,"object")?;
        if q["operation"]=="inspect-frame"&&self.generated.get(id).is_some_and(|row|row["payload"]["vectorAnimation"]==true){
            return self.retained_vector_frame(id,q,b,&cancel);
        }
        if self.generated.get(id).and_then(|row|row["payload"]["construction"].as_str()).and_then(|id|self.generated.get(id))
            .is_some_and(|row|row["payload"]["animationSourceState"]["schema"]=="asterion.native-planar-animation-source/1"){
            return self.retained_planar_animation_correction(q,b,cancel);
        }
        let Some(scope)=self.animation_scope(id,b,&cancel)?else{return Ok(json!({"available":false,"reason":"no-independent-retained-frame-correction-state"}));};
        let [_,_,frames,height,width]=scope.extent;
        if q["operation"]=="inspect-frame"{
            let index=usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: actual inspection frame")?)?;
            let edge=usize::try_from(q["maxEdge"].as_u64().unwrap_or(192))?;
            let _retained=self.reserve_external((edge.min(256)as u64).pow(2)*96+65536)?;
            let mut result=animation_preview(&scope,index,edge,b)?;
            result["namespace"]=json!(self.source.namespace());result["revision"]=json!(self.source.revision());result["object"]=json!(id);
            result["frameCount"]=json!(frames);
            result["clock"]=retained_frame_clock(&scope.state["durations"][0],index,frames)?;
            if q.get("studyTrack").is_some(){
                let _overlay=self.reserve_external(65536)?;
                result["overlay"]=study::planar(q,scope.record,index,&scope.state["durations"][0],[width,height],b)?;
            }
            b.output(&result)?;return Ok(result);
        }
        let operation=operative::field(scope.state,"operation")?;
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: producer profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: producer profile record")?;
        let mut choices=Vec::new();
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.charge(1,0)?;
            let object=object.as_str().ok_or("E_TYPE: actual production object")?;
            let declaration=self.source.record("objects",object,b)?.ok_or("E_REFERENT: actual production interface")?;
            for(action,signed)in declaration["payload"]["actions"].as_object().into_iter().flatten(){
                if signed["operation"]!=operation||signed["taskOperation"].is_string(){continue;}
                let binding=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action});
                let(_,_,signed,mechanism,actual_operation)=self.ordinary_action_binding(&binding,b,&cancel)?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
                if actual_operation!=operation||!contract.effects.is_empty()||scope.motion_bound&&!contract.inputs.contains_key("nativeArtwork")||
                    !["nativeAnimationCorrection","nativeInputs","nativeProtection","motionSources","duration","instruction","outputFormat","playback"].iter().all(|role|contract.inputs.contains_key(*role))||
                    signed["inputs"].as_object().is_some_and(|fields|["nativeAnimationCorrection","nativeInputs","nativeProtection","motionSources","duration","instruction","outputFormat","playback","nativeConstruction","nativeArtwork","seed"].iter().any(|role|fields.contains_key(*role))){continue;}
                choices.push(json!({"object":object,"action":action,"title":declaration["payload"]["title"],"execution":"single"}));
            }
        }
        if q["operation"]=="prepare"{
            let result=json!({"available":!choices.is_empty(),"namespace":self.source.namespace(),"revision":self.source.revision(),
                "object":id,"frameCount":frames,"width":width,"height":height,"duration":scope.duration,"choices":choices,
                "scope":"exact-native-frame-window-and-pixel-region","outputFormat":scope.format,"motionBound":scope.motion_bound,"kinematicSupported":scope.kinematic,"physical":scope.physical});
            b.output(&result)?;return Ok(result);
        }
        if choices.is_empty(){return Err("E_CAPABILITY: no actual compatible retained Animation correction action".into());}
        if q["operation"]=="preview"{
            let index=usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: selected frame")?)?;
            let edge=usize::try_from(q["maxEdge"].as_u64().unwrap_or(192))?;
            let _retained=self.reserve_external((edge.min(256)as u64).pow(2)*96+65536)?;
            let mut result=animation_preview(&scope,index,edge,b)?;
            result["namespace"]=json!(self.source.namespace());result["revision"]=json!(self.source.revision());result["object"]=json!(id);
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]=="points"{
            if !scope.kinematic{return Err("E_CAPABILITY: the actual Motion solver does not admit soft kinematic targets".into());}
            let frame=usize::try_from(q["frame"].as_u64().ok_or("E_TYPE: actual motion sample index")?)?;
            let after=usize::try_from(q["after"].as_u64().unwrap_or(0))?;
            let limit=usize::try_from(q["limit"].as_u64().unwrap_or(32))?;
            if frame>=frames||!(1..=128).contains(&limit){return Err("E_RANGE: bounded native point inspection".into());}
            let rows=planar_points(&scope,frame,after,limit,b)?;
            let result=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,"frame":frame,"points":rows.0,"next":rows.1});
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: retained Animation correction".into());}
        if !self.compute{return Err("E_PERMISSION: native compute grant".into());}
        let choice=choices.iter().find(|row|row["object"]==q["productionObject"]&&row["action"]==q["action"]).ok_or("E_PERMISSION: selected action is not the actual producer")?;
        let first=usize::try_from(q["firstFrame"].as_u64().ok_or("E_TYPE: first selected frame")?)?;
        let end=usize::try_from(q["lastFrameExclusive"].as_u64().ok_or("E_TYPE: exclusive end frame")?)?;
        if first>=end||end>frames{return Err("E_RANGE: selected native frame interval".into());}
        let rect=correction_rect(&q["rect"],width,height)?;
        let instruction=operative::field(q,"instruction")?.trim();if instruction.is_empty(){return Err("E_TYPE: describe the precise correction".into());}
        let count=width.checked_mul(height).ok_or("E_LIMIT: selected animation mask")?;
        let bytes=(count as u64).checked_mul(128).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: native animation mask memory")?;
        if bytes>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: complete native animation region mask".into());}
        let _memory=self.reserve_external(bytes)?;
        let mut mask=Vec::new();mask.try_reserve_exact(count)?;
        let earlier=scope.state["editable"].as_array();
        if earlier.is_some_and(|v|v.len()!=count)||(!scope.state["editable"].is_null()&&earlier.is_none()){
            return Err("E_INTEGRITY: retained editable mask extent".into());
        }
        let mut writable=0usize;
        for y in 0..height{b.charge(width as u64,0)?;b.check()?;
            for x in 0..width{
                let selected=x>=rect[0]&&x<rect[2]&&y>=rect[1]&&y<rect[3];
                let allowed=if let Some(row)=earlier{row[y*width+x].as_bool().ok_or("E_TYPE: retained editable pixel")?}else{true};
                if selected&&allowed{writable+=1;}mask.push(Value::Bool(selected&&allowed));
            }
        }
        if writable==0{return Err("E_RANGE: region contains no previously editable sample".into());}
        let source=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":scope.construction});
        let targets=if q["kinematicTargets"].is_null(){Vec::new()}else{
            let rows=q["kinematicTargets"].as_array().ok_or("E_TYPE: explicit native kinematic targets")?;
            if rows.len()>64||!rows.is_empty()&&!scope.kinematic{return Err("E_CAPABILITY: actual selected Motion route cannot admit these kinematic targets".into());}
            let mut keys=BTreeSet::new();
            for row in rows{
                if row.as_object().is_none_or(|fields|fields.len()!=6||fields.keys().any(|key|!matches!(key.as_str(),"region"|"point"|"frame"|"position"|"velocity"|"weight"))){
                    return Err("E_TYPE: exact native kinematic target fields".into());
                }
                let region=operative::field(row,"region")?;
                let point=usize::try_from(row["point"].as_u64().ok_or("E_TYPE: selected native point")?)?;
                let frame=usize::try_from(row["frame"].as_u64().ok_or("E_TYPE: selected motion sample")?)?;
                if frame<=first||frame>=end||!keys.insert((region,point,frame)){return Err("E_SCOPE: target must be unique and strictly inside the protected frame cuts".into());}
                let actual=planar_point(&scope,region,point,frame,b)?;
                if actual["selectable"]!=true{return Err("E_SCOPE: selected point is an anchor or lacks its enrolled physical actuator".into());}
                for key in ["position","velocity"]{
                    if row[key].as_array().is_none_or(|values|values.len()!=2||values.iter().any(|value|value.as_f64().is_none_or(|n|!n.is_finite()))){
                        return Err("E_TYPE: two finite native coordinate values".into());
                    }
                }
                if row["weight"].as_f64().is_none_or(|n|!n.is_finite()||n<=0.){return Err("E_RANGE: positive soft target weight".into());}
                // The owned signed solver enforces its own displacement and
                // weight ceilings, exact cut states and protected motion laws.
            }
            rows.clone()
        };
        let edit=json!({"schema":"asterion.animation-correction/1","source":source,"firstFrame":first,"lastFrameExclusive":end,
            "region":{"shape":[height,width],"values":mask},"kinematicTargets":targets});
        let original=scope.record.pointer("/nativeConstruction/nativeConstruction").unwrap_or(&Value::Null);
        let artwork=if scope.motion_bound{&scope.record["motionConstruction"]["artwork"]}else{&Value::Null};
        let source_handle=&scope.record["source"]["handle"];
        let motion_rows=if scope.motion_bound{scope.record["motionConstruction"]["sources"].as_array().ok_or("E_INTEGRITY: original Motion source selections")?.as_slice()}else{&[]};
        let mut context_bytes=crate::native_program::value_bytes(original,b.limits.memory_bytes,0)?;
        for value in [artwork,source_handle]{context_bytes=context_bytes.checked_add(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: original animation authority")?;}
        for row in motion_rows{context_bytes=context_bytes.checked_add(crate::native_program::value_bytes(&row["source"],b.limits.memory_bytes,0)?).ok_or("E_LIMIT: original Motion authority")?;}
        let original_bytes=context_bytes.checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: retained animation context")?;
        let _context=self.reserve_external(original_bytes)?;
        let playback=operative::field(&scope.record["playback"],"requested")?;
        if !matches!(playback,"auto"|"once"|"repeat"){return Err("E_INTEGRITY: retained native playback policy".into());}
        let motion_sources:Vec<&Value>=motion_rows.iter().map(|row|&row["source"]).collect();
        let native_inputs=if source_handle.is_object(){json!({"source":[source_handle]})}else{json!({})};
        let request=json!({"operation":"invoke","namespace":self.source.namespace(),"revision":self.source.revision(),"object":choice["object"],"action":choice["action"],
            "selection":{"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,"firstFrame":first,"lastFrameExclusive":end,"rect":rect},
            "inputs":{"instruction":instruction,"duration":scope.duration,"outputFormat":scope.format,"playback":playback,
                "nativeInputs":native_inputs,"nativeProtection":null,"nativeConstruction":original,"nativeArtwork":artwork,"motionSources":motion_sources,"nativeAnimationCorrection":edit}});
        let provenance=json!({"source":id,"construction":scope.construction,"resource":scope.resource,"firstFrame":first,"lastFrameExclusive":end,"rect":rect,
            "preservation":"owned-exact-native-input-samples-outside-frame-window-and-region","motionBound":scope.motion_bound,
            "kinematicTargetCount":targets.len(),"canonicalPublication":false});
        let construction=scope.construction.to_owned();
        let mut result=self.action_form(&request,b,cancel)?;
        let prior=&self.generated.get(&construction).ok_or("E_INTEGRITY: retained original animation state")?["payload"];
        let current=&self.generated.get(operative::field(&result,"construction")?).ok_or("E_INTEGRITY: actual corrected animation state")?["payload"];
        let previous=&prior["animationSourceState"];let state=&current["animationSourceState"];let witness=&state["correction"];
        if state["schema"]!="asterion.native-animation-state/1"||state["operation"]!=previous["operation"]||
            state["durations"]!=previous["durations"]||state["media"]["shape"]!=previous["media"]["shape"]||
            state["motionBound"]!=previous["motionBound"]||witness["source"]!=source||
            witness["firstFrame"]!=first as u64||witness["lastFrameExclusive"]!=end as u64||
            witness["retainedOutsideScope"]!="exact-native-input-samples"||witness["motionBound"]!=previous["motionBound"]||
            current["playback"]["requested"]!=prior["playback"]["requested"]{
            return Err("E_INTEGRITY: actual owned animation correction witness or protected presentation is absent".into());
        }
        if previous["motionBound"]==true&&(current["motionVerification"]["complete"]!=true||current["motionVerification"]["coherent"]!=true||
            state["motionBoundary"]["authority"]!=previous["motionBoundary"]["authority"]||
            (targets.is_empty()&&state["motionSignature"]!=previous["motionSignature"])||
            (!targets.is_empty()&&(witness["kinematicTargets"]!=json!(targets)||state["motionSignature"]==previous["motionSignature"]))){
            return Err("E_SCOPE: actual corrected Motion authority or scoped kinematic proof differs".into());
        }
        result["correction"]=provenance;result["animationCorrectionEvidence"]=witness.clone();b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn frame_region_is_half_open_and_bounded(){
        assert_eq!(correction_rect(&json!([1,2,7,8]),7,8).unwrap(),[1,2,7,8]);
        for bad in [json!([0,0,0,3]),json!([2,0,1,1]),json!([0,0,8,2]),json!([0,0,1.5,2]),json!([-1,0,2,2])]{assert!(correction_rect(&bad,7,8).is_err());}
    }
    #[test]fn vector_frame_hash_binds_channel_order_and_original_rgba_before_scaling()->Result<()>{
        use sha2::{Digest as _,Sha256};
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits::default(),&cancel);
        let mut state=json!({"media":{"shape":[1,4,2,1,1],"values":[-1,1,1,-1,-1,1,1,1]}});
        let shape=animation_extent(&state)?;
        for (frame,rgba,argb) in [(0usize,[0u8,255,0,255],0xff00ff00u32),(1,[255,0,255,255],0xffff00ff)]{
            assert_eq!(vector_frame_hash(&state,shape,frame,&mut budget)?,format!("{:x}",Sha256::digest(rgba)));
            let preview=animation_tensor_preview(&state,shape,frame,192,&mut budget)?;
            assert_eq!(preview["argb"],json!([argb]));
        }
        assert!(vector_frame_hash(&state,shape,2,&mut budget).is_err());
        state["media"]["values"][1]=json!(2);
        assert!(vector_frame_hash(&state,shape,1,&mut budget).is_err());
        Ok(())
    }
    #[test]fn native_animation_extent_requires_complete_tensor(){
        assert_eq!(animation_extent(&json!({"media":{"shape":[1,1,2,1,2],"values":[0,1,2,3]}})).unwrap(),[1,1,2,1,2]);
        assert!(animation_extent(&json!({"media":{"shape":[1,1,2,1,2],"values":[0,1]}})).is_err());
    }
}
