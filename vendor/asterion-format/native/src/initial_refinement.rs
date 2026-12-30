//! Authenticated cumulative acquisition of the same owned computational graph.
//! The host supplies both signed journals and isolated storage capabilities.
//! Inherited state is never accepted from a generated request or public URI.
use super::*;
use crate::native_session::{acquisition_storage::span_path,learning_cycle::Work};
use std::{collections::BTreeMap,fs,io::Read};

pub(super) struct Parent<'a>{pub request:&'a [u8],pub progress:&'a [u8],pub grant:&'a Grant}

pub(super) fn same_moment_dynamics(previous:&Value,next:&Value)->bool{
    // Learning rate, regularization, epsilon and clipping may be refined
    // within the newly admitted numerical policy. Adam's moments and bias
    // correction retain their original beta dynamics and cumulative clocks.
    previous["kind"]==next["kind"]&&[("beta1",0.9),("beta2",0.999)].iter().all(|(name,default)|
        previous[*name].as_f64().unwrap_or(*default)==next[*name].as_f64().unwrap_or(*default))
}

// Serving and supervised token windows may change. Rebuild the exact allowed
// successor from the admitted parent, including the cross-attention mask.
// Parameter references, operators, role boundaries and position origins remain exact.
fn writing_windows(old:&mut owned_graph::Checked,new:&owned_graph::Checked,b:&mut Budget<'_>)->Result<Value>{
    let windows=|g:&owned_graph::Checked|->Result<[u64;2]>{
        let mut dims=[0;2];
        for (i,key) in ["request-encoder","request-decoder"].into_iter().enumerate(){
            dims[i]=g.graphs.get(key).ok_or("E_INCOMPLETE: Writing graph")?["inputs"]["tokens"]["shape"][1]
                .as_u64().ok_or("E_SHAPE: request tokens")?;
        }
        Ok(dims)
    };
    let from=windows(old)?;let to=windows(new)?;
    const ROLES:[&str;7]=["discourse-plan","discourse-revision","language-realization","document-revision","semantic-repair","duplex-semantic-parser","semantic-entailment"];
    let teaching=|g:&owned_graph::Checked|->Result<u64>{
        g.graphs.get("discourse-plan").ok_or("E_INCOMPLETE: Writing teaching graph")?
            ["inputs"]["brief_tokens"]["shape"][1].as_u64().filter(|n|*n>=256&&*n%128==0)
            .ok_or_else(||"E_SHAPE: Writing teaching positions".into())
    };
    let before_teaching=teaching(old)?;let after_teaching=teaching(new)?;
    if from[0]<2944||from[1]<256||to[0]<from[0]||to[1]<from[1]||(to==from&&before_teaching==after_teaching)||
        to[0]%128!=0||to[1]%128!=0{
        return Err("E_CAPACITY: incompatible Writing request extent".into())
    }
    for (i,key) in ["request-encoder","request-decoder"].into_iter().enumerate(){
        if from==to{break;}
        let g=old.graphs.get_mut(key).ok_or("E_MODEL: Writing request head")?;
        g["inputs"]["tokens"]["shape"][1]=json!(to[i]);
        if i==1{
            if g["inputs"]["native"]["shape"][1]!=from[0]||g["inputs"]["native_mask"]["shape"]!=json!([1,1,1,from[0]]){
                return Err("E_SHAPE: inconsistent Writing memory".into())
            }
            g["inputs"]["native"]["shape"][1]=json!(to[0]);
            g["inputs"]["native_mask"]["shape"][3]=json!(to[0]);
        }
        let mut positions=0;let mut attention=0;
        for node in g["nodes"].as_array_mut().ok_or("E_MODEL: request program")?{
            b.branch()?;
            let dim=if i==1&&node["inputs"][0]=="native"{0}else{i};
            let axis=if node["shape"].as_array().is_some_and(|s|s.len()==4){3}else{1};
            if node["shape"][axis]!=from[dim]{return Err("E_SHAPE: unexpected Writing sequence layout".into())}
            match operative::field(node,"op")?{
                "position_grid"=>{
                    if node["attrs"]["spatial"]!=json!([from[i]]){return Err("E_SHAPE: Writing positions".into())}
                    node["attrs"]["spatial"][0]=json!(to[i]);positions+=1;
                },
                "attention"=>{
                    let inputs=node["inputs"].as_array().ok_or("E_MODEL: attention inputs")?;
                    if i==1&&node["attrs"]["causal"]==true{attention+=1}
                    else if inputs.len()!=4{return Err("E_INCOMPATIBLE: unmasked Writing memory".into())}
                },
                "reshape"|"not_equal" if i==0=>{},
                "rms_norm"|"linear"|"embedding"|"add"|"silu"|"mul"=>{},
                _=>return Err("E_INCOMPATIBLE: unsupported Writing operator".into())
            }
            if node["attrs"].get("shape").is_some(){
                if node["attrs"]["shape"]!=node["shape"]{return Err("E_SHAPE: unexpected reshape".into())}
                node["attrs"]["shape"][axis]=json!(to[dim]);
            }
            node["shape"][axis]=json!(to[dim]);
        }
        if positions!=1||(i==1&&attention==0){return Err("E_INCOMPATIBLE: missing position or causal path".into())}
    }
    if before_teaching!=after_teaching{
        let scale=|dim:u64|->Result<u64>{
            if dim%before_teaching!=0||!(1..=3).contains(&(dim/before_teaching)){
                return Err("E_SHAPE: unexpected Writing teaching extent".into())
            }
            (dim/before_teaching).checked_mul(after_teaching).ok_or_else(||"E_LIMIT: Writing teaching extent".into())
        };
        for role in ROLES{
            let graph=old.graphs.get_mut(role).ok_or("E_MODEL: Writing teaching role")?;
            for value in graph["inputs"].as_object_mut().ok_or("E_MODEL: Writing teaching ports")?.values_mut(){
                if value["shape"]!=json!([1,before_teaching]){return Err("E_SHAPE: unexpected Writing teaching port".into())}
                value["shape"][1]=json!(after_teaching);
            }
            for node in graph["nodes"].as_array_mut().ok_or("E_MODEL: Writing teaching nodes")?{
                b.branch()?;
                let shape=node["shape"].as_array().ok_or("E_SHAPE: Writing teaching node")?;
                let op=operative::field(node,"op")?;
                let axis=match shape.len(){
                    4=>Some(3),
                    3 if shape[1].as_u64().is_some_and(|n|n%before_teaching==0&&(1..=3).contains(&(n/before_teaching)))=>Some(1),
                    3 if role=="semantic-entailment"&&op=="reshape"&&shape[1]==1&&shape[2]==before_teaching=>Some(2),
                    2 if matches!(op,"not_equal"|"concat")=>Some(1),_=>None,
                };
                if let Some(axis)=axis{
                    let next=scale(shape[axis].as_u64().ok_or("E_SHAPE: Writing axis")?)?;
                    if node["attrs"].get("shape").is_some(){
                        if node["attrs"]["shape"]!=node["shape"]{return Err("E_SHAPE: Writing teaching reshape".into())}
                        node["attrs"]["shape"][axis]=json!(next);
                    }
                    if node["op"]=="position_grid"{node["attrs"]["spatial"][0]=json!(next);}
                    node["shape"][axis]=json!(next);
                }
            }
        }
    }
    if old.graphs!=new.graphs{return Err("E_INCOMPATIBLE: non-window Writing change".into())}
    // Historical records remain exact. Larger resource-admitted windows
    // use a new version; all operator/shape/parameter correspondence has
    // already been rebuilt, and the independently admitted graph owns the
    // actual tensor/workspace extent rather than these historical presets.
    let expanded=to[0]>8192||to[1]>2048;
    let teaching_changed=before_teaching!=after_teaching;
    let mut record=json!({"schema":if teaching_changed{"asterion.writing-window-growth/3"}else if expanded{"asterion.writing-window-growth/2"}else{"asterion.writing-window-growth/1"},
        "previous":from,"next":to,"newLearnedParameters":0,"qualityEvaluated":false});
    if expanded||teaching_changed{record["resourceDerived"]=json!(true);}
    if teaching_changed{record["previousTeaching"]=json!(before_teaching);record["nextTeaching"]=json!(after_teaching);}
    Ok(record)
}

// Derive the only permitted spatial successor from the admitted parent.
// Spatial tokens, local attention windows, camera memory, RGB differences
// and masking axes are dependent quantities. Feature widths, text paths,
// grouping, all parameter descriptors and operator edges remain exact.
fn spatial_growth(old:&mut owned_graph::Checked,before:&Value,after:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if before["extent"]==after["extent"]{return Ok(None)}
    let extent=|p:&Value|->Result<[usize;2]>{
        let [h,w]:[usize;2]=serde_json::from_value(p["extent"].clone())?;
        if !(16..=128).contains(&h)||!(16..=128).contains(&w)||h%8!=0||w%8!=0||h*w>8192||
            p["context_capacity"]!=48||p["construction"]["nodes"]!=16{
            return Err("E_CAPACITY: unsupported visual lattice".into())
        }
        Ok([h,w])
    };
    let [h,w]=extent(before)?;let [nh,nw]=extent(after)?;
    if nh<h||nw<w{return Err("E_INCOMPATIBLE: shrinking a learned axis".into())}
    let (cells,next)=(h*w/4,nh*nw/4);
    for (name,g) in &mut old.graphs{
        let mut live=BTreeSet::<String>::new();
        for port in ["media","image","source","state","reference_images"]{
            let Some(input)=g["inputs"].get_mut(port)else{continue};
            let d=if port=="state"{2}else{1};
            let shape=input["shape"].as_array_mut().filter(|s|s.len()>=4).ok_or("E_SHAPE: image input")?;
            let n=shape.len();
            if shape[n-2]!=h/d||shape[n-1]!=w/d{return Err("E_SHAPE: acquired input does not match lattice".into())}
            shape[n-2]=json!(nh/d);shape[n-1]=json!(nw/d);live.insert(port.to_owned());
        }
        if live.is_empty(){continue}
        let views=if name=="radiometric-inverse"{3}else{1};
        let camera=matches!(name.as_str(),"radiometric-inverse"|"radiometric-construction");
        for node in g["nodes"].as_array_mut().ok_or("E_MODEL: image path")?{
            b.branch()?;
            let op=operative::field(node,"op")?;
            let mask=op=="constant"&&node["shape"]==json!([cells/4,1,1,4]);
            let grid=op=="position_grid"&&node["attrs"]["spatial"]==json!([h/2,w/2]);
            let linked=node["inputs"].as_array().ok_or("E_MODEL: spatial graph inputs")?.iter().enumerate()
                .any(|(i,id)|(i==0||matches!(op,"concat"|"add"|"mul"|"sub"))&&id.as_str().is_some_and(|s|live.contains(s)));
            if op=="adaptive_avg_pool"||!(linked||grid||mask||(camera&&op=="expand")){continue}
            let mut s:Vec<usize>=serde_json::from_value(node["shape"].clone())?;
            if s.len()<3{return Err("E_MODEL: spatial path lost rank".into())}
            let i=s.len()-1;
            let (a,z)=(s[i-1],s[i]);
            if mask{
                if node["attrs"]["values"].as_array().is_none_or(|v|v.len()!=cells||v.iter().any(|x|*x!=1)){
                    return Err("E_MODEL: learned or irregular spatial mask".into())
                }
                b.charge(next as u64*8,0)?;
                s[0]=next/4;node["attrs"]["values"]=json!(vec![1;next]);
            }else if i>=3&&a==h/2&&z==w/2{s[i-1]=nh/2;s[i]=nw/2;}
            else if i>=3&&(h-1..=h).contains(&a)&&(w-1..=w).contains(&z){s[i-1]=nh+a-h;s[i]=nw+z-w;}
            else if i==2&&s[0]==cells/4&&a==4{s[0]=next/4;}
            else if i==2&&a==cells{s[1]=next;}
            else if i==2&&z==cells{s[2]=next;}
            else if camera&&i==2&&a==views*cells{s[1]=views*next;}
            else if camera&&i==2&&a==64+views*cells{s[1]=64+views*next;}
            else if camera&&i==3&&z==views*cells{s[3]=views*next;}
            else if camera&&i==3&&z==64+views*cells{s[3]=64+views*next;}
            else{return Err("E_MODEL: unknown spatial dependency".into())}
            if grid{node["attrs"]["spatial"]=json!([nh/2,nw/2]);}
            if node["attrs"].get("shape").is_some(){
                if node["attrs"]["shape"]!=node["shape"]{return Err("E_MODEL: shape metadata differs".into())}
                node["attrs"]["shape"]=json!(s);
            }
            node["shape"]=json!(s);
            live.insert(operative::field(node,"id")?.to_owned());
        }
    }
    Ok(Some(json!({"graph":"visual-lattice","oldGrid":[h,w],"newGrid":[nh,nw],
        "oldLatentCells":cells,"newLatentCells":next,"qualityEvaluated":false})))
}

/// Visual growth extends a causal decoder's query
/// axis. Absolute sinusoidal coordinates for existing positions do not
/// depend on total length. Cross-attention memory and all weights stay fixed.
fn compatible_windows(old:&mut owned_graph::Checked,new:&owned_graph::Checked,source:&Value,request:&Value,
    b:&mut Budget<'_>)->Result<Value>{
    let visual=matches!(request["profile"].as_str(),Some("E01"|"E02"));
    let before=&source["proposal"]["architecture"]["source"];
    let after=&request["proposal"]["architecture"]["source"];
    if before.get("recognitionSupervision")!=after.get("recognitionSupervision"){
        return Err("E_INCOMPATIBLE: recognition supervision cannot change underneath inherited learning state".into())
    }
    if (visual||request["profile"]=="E07")&&before["ownedAssets"]["tokenizer"]!=after["ownedAssets"]["tokenizer"]{
        return Err("E_INCOMPATIBLE: an acquired token id cannot change its byte sequence".into())
    }
    if old.graphs==new.graphs{return Ok(Value::Null)}
    if studio_voice_component(source)||studio_voice_component(request){return Err("E_INCOMPATIBLE: studio acoustic topology cannot change underneath its optimizer".into())}
    if raw_voice_component(source)&&raw_voice_component(request){return acoustic_window_migration(old,new,source,request,b)}
    if request["profile"]=="E07"{return writing_windows(old,new,b)}
    if !visual{return Err("E_INCOMPATIBLE: unknown structural transition".into())}
    let mut changes=Vec::new();
    let spatial=spatial_growth(old,&before["imageProfile"],&after["imageProfile"],b)?;
    let schema=if let Some(row)=spatial{
        changes.push(row);"asterion.visual-grid-growth/1"
    }else{"asterion.causal-window-growth/1"};
    for(name,graph)in &mut old.graphs{
        let next=new.graphs.get(name).ok_or("E_INCOMPATIBLE: missing graph")?;
        if &*graph==next{continue}
        let pointer=match name.as_str(){
            "analytic-drawing"|"radiometric-construction"=>"/token_capacity",
            "radiometric-inverse"=>"/inverse/tokenCapacity",
            _=>return Err("E_INCOMPATIBLE: only visual proposal windows may evolve".into())
        };
        let from=graph["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: old decoder length")?;
        let to=next["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: new decoder length")?;
        if from<2||to<=from||to>512||to%32!=0||
            before["imageProfile"].pointer(pointer).and_then(Value::as_u64)!=Some(from)||
            after["imageProfile"].pointer(pointer).and_then(Value::as_u64)!=Some(to){
            return Err("E_CAPACITY: unsupported visual window migration".into())
        }
        graph["inputs"]["tokens"]["shape"][1]=json!(to);
        let mut dynamic=BTreeSet::<String>::new();
        let mut positions=0;let mut causal=0;
        for node in graph["nodes"].as_array_mut().ok_or("E_MODEL: visual decoder rows")?{
            b.branch()?;
            let inputs=node["inputs"].as_array().ok_or("E_MODEL: node inputs")?;
            let changes_axis=|i:usize|inputs.get(i).and_then(Value::as_str).is_some_and(|s|s=="tokens"||dynamic.contains(s));
            let op=operative::field(node,"op")?;
            let position=op=="position_grid"&&!dynamic.is_empty()&&node["attrs"]["spatial"]==json!([from]);
            if !position&&!(0..inputs.len()).any(|i|changes_axis(i)){continue}
            match op{
                "position_grid" if position=>{positions+=1;},
                "embedding" if inputs[0]=="tokens"&&dynamic.is_empty()=>{},
                "attention" if changes_axis(0)=>{
                    if changes_axis(1)||changes_axis(2){
                        if !changes_axis(1)||!changes_axis(2)||node["attrs"]["causal"]!=true{
                            return Err("E_INCOMPATIBLE: non-causal query expansion".into())
                        }
                        causal+=1;
                    }
                },
                "rms_norm"|"linear"|"add"|"silu"|"mul" if changes_axis(0)=>{},
                _=>return Err("E_INCOMPATIBLE: unproved dependency on token extent".into())
            }
            if node["shape"].as_array().is_none_or(|s|s.len()!=3||s[0]!=1||s[1]!=from){
                return Err("E_INCOMPATIBLE: token axis remapping".into())
            }
            if position{node["attrs"]["spatial"][0]=json!(to);node["attrs"]["shape"][1]=json!(to);}
            node["shape"][1]=json!(to);
            dynamic.insert(operative::field(node,"id")?.to_owned());
        }
        if positions!=1||causal==0||&*graph!=next||!dynamic.contains(operative::field(&graph["outputs"],"logits")?){
            return Err("E_INCOMPATIBLE: successor changes more than causal positions".into())
        }
        changes.push(json!({"graph":name,"oldWindow":from,"newWindow":to}));
    }
    if changes.is_empty()||old.graphs!=new.graphs{return Err("E_INCOMPATIBLE: unmatched successor graph".into())}
    Ok(json!({"schema":schema,"changes":changes,"newLearnedParameters":0}))
}

// Before the first update the available signed parent slots determine
// whether a paired moment restart is necessary. A continued Creator job
// already has its own authenticated weight and moment spans. Its start
// decision must not be remade from a parent's later storage inventory.
fn select_restarts(profile:&Value,continued:Option<&Value>,parent:&serde_json::Map<String,Value>,
    discover:impl FnOnce()->Result<BTreeSet<String>>)->Result<BTreeSet<String>>{
    let Some(base)=continued.filter(|_|profile=="E09")else{return discover()};
    let selected=base["parameters"].as_object().ok_or("E_INTEGRITY: signed Creator refinement base")?;
    let mut restarted=BTreeSet::new();
    for(name,start)in selected{
        let Some(prior)=start.get("priorUpdates")else{continue};
        let row=parent.get(name).ok_or("E_INTEGRITY: signed restart parameter not in the parent")?;
        if prior.as_u64().is_none()||prior!=&row["step"]||start["step"]!=0||
            start["acquisition"]["updates"]!=0||start["tensorSha256"]!=row["tensor"]["sha256"]{
            return Err("E_INTEGRITY: signed Creator optimizer restart differs from its parent".into());
        }
        restarted.insert(name.clone());
    }
    Ok(restarted)
}

// A separate private E06 acoustic component history may continue from its
// own completed, exact signed optimizer checkpoint. This does not certify
// the complete nine-role Voice architecture; ordinary executable refinement
// still uses the full bootstrap component admission below.
pub(super) fn spectral_voice_component(request:&Value)->bool{
    let source=&request["proposal"]["architecture"]["source"];
    request["profile"]=="E06"&&source["purpose"]=="private-component-study"
        &&source["task"]=="voice.waveform-continuation"
        &&source["voiceCapacityEdition"]=="nexus.voice.studio48k.v3"
        &&source["acousticSampling"]=="verified-original-observed-mono-48khz-studio-spectral-pcm/3"

}
fn studio_voice_component(request:&Value)->bool{
    let source=&request["proposal"]["architecture"]["source"];
    request["profile"]=="E06"&&source["purpose"]=="private-component-study"
        &&source["task"]=="voice.waveform-continuation"
        &&source["voiceCapacityEdition"]=="nexus.voice.studio48k.v3"
        &&(source["acousticSampling"]=="verified-original-observed-mono-48khz-studio-causal-pcm/2"||spectral_voice_component(request))
}
pub(super) fn admit_studio_voice_component(q:&Value)->Result<()>{
    if !studio_voice_component(q){return Ok(())}
    let arch=&q["proposal"]["architecture"];
    let graph=&arch["programs"]["voice.waveform-continuation"];
    let spectral=spectral_voice_component(q);
    if spectral&&arch["source"]["spectralObservation"]!="exact-authored-q20-magnitude-and-envelope/1"{return Err("E_EVIDENCE: exact spectral acoustic observations".into())}
    let digest=if spectral{"93ca6586682abe0a0a0c9b7b02679c9d806b3450c505f1b3e3345d0d62fc8523"}
        else{"85c03b2e8777693f3371aadbcdf67bed2cae7683f7376eab98e9f13bc457f843"};
    if arch["programs"].as_object().map_or(0,|v|v.len())!=1||
        format!("{:x}",Sha256::digest(serde_json::to_vec(graph)?))!=digest{
        return Err("E_INTEGRITY: exact studio acoustic-only training graph required".into())
    }
    let mut stage=json!([{"entry":"voice.waveform-continuation","corpus":"local","inputs":{"media":"media","native_mask":"native_mask","time":"time"},
        "objectives":[{"kind":"l1","output":"reconstruction","target":"media","weight":1},
            {"kind":"l1","output":"continuation","target":"future","weight":1},
            {"kind":"l1","output":"futureDelta","target":"futureDeltaTarget","weight":1}],"weight":1}]);
    if spectral{
        let objectives=stage[0]["objectives"].as_array_mut().unwrap();
        for output in ["prefixSpectrum64","futureSpectrum64","prefixSpectrum256","futureSpectrum256",
            "prefixSpectrum1024","futureSpectrum1024","prefixEnergy","prefixArticulation","futureEnergy","futureArticulation"]{
            objectives.push(json!({"kind":"l1","output":output,"target":format!("{output}Target"),"weight":1}));
        }
    }
    if q["proposal"]["acquisition"]["stages"]!=stage{
        return Err("E_EVIDENCE: exact studio acoustic-only prediction objectives required".into())
    }
    Ok(())
}
fn raw_voice_component(request:&Value)->bool{
    let source=&request["proposal"]["architecture"]["source"];
    studio_voice_component(request)||(request["profile"]=="E06" && source["purpose"]=="private-component-study"
        && source["task"]=="voice.waveform-continuation"
        && source["acousticSampling"]=="verified-original-observed-mono-48khz-next-block-samples-and-deltas/1")
}
pub(super) const ACOUSTIC_WINDOW:&str="asterion.e06-acoustic-window-migration/1";
fn acoustic_window(request:&Value)->Result<u64>{
    if !raw_voice_component(request){return Err("E_INCOMPATIBLE: exact observed Voice component required".into())}
    let graph=&request["proposal"]["architecture"]["programs"]["voice.waveform-continuation"];
    let n=graph["inputs"]["acousticMedia"]["shape"][2].as_u64().filter(|n|(12..=4096).contains(n)&&n%4==0)
        .ok_or("E_SHAPE: measured acoustic context window")?;
    if graph["inputs"]["acousticMedia"]["shape"]!=json!([1,1,n]){
        return Err("E_SHAPE: exact mono acoustic observation window".into());
    }
    Ok(n)
}
pub(super) const ACOUSTIC_CODEC_WINDOW:&str="asterion.e06-acoustic-codec-window-migration/1";
fn acoustic_codec_window(request:&Value)->Result<u64>{
    let acoustic=acoustic_window(request)?;
    let source=&request["proposal"]["architecture"]["source"];
    let graph=&request["proposal"]["architecture"]["programs"]["voice.waveform-continuation"];
    let size=graph["inputs"]["media"]["shape"][2].as_u64().ok_or("E_SHAPE: Voice codec window")?;
    if graph["inputs"]["media"]["shape"]!=json!([1,1,size])||
        !(size==16&&source.get("codecObservationFrames").is_none()||
          size==acoustic&&source["codecObservationFrames"]==size){return Err("E_SHAPE: actual observed Voice codec window".into())}
    Ok(size)
}
fn acoustic_window_migration(old:&mut owned_graph::Checked,new:&owned_graph::Checked,source:&Value,request:&Value,
                             b:&mut Budget<'_>)->Result<Value>{
    let from=acoustic_window(source)?;let to=acoustic_window(request)?;
    let old_codec=acoustic_codec_window(source)?;let new_codec=acoustic_codec_window(request)?;
    if from==to&&old_codec==new_codec{return Err("E_INCOMPATIBLE: acoustic graph changed without a window transition".into())}
    let graph=old.graphs.get_mut("voice.waveform-continuation").ok_or("E_MODEL: prior acoustic graph")?;
    graph["inputs"]["acousticMedia"]["shape"]=json!([1,1,to]);
    graph["inputs"]["media"]["shape"]=json!([1,1,new_codec]);
    let mut count=0;let mut codec_count=0;
    for node in graph["nodes"].as_array_mut().ok_or("E_MODEL: acquired acoustic nodes")?{
        b.branch()?;
        let id=operative::field(node,"id")?;
        if id.starts_with("acoustic/"){
            let (before,after)=match operative::field(node,"op")?{
                "conv"|"silu"=>(json!([1,8,from/4]),json!([1,8,to/4])),
                "transpose"|"linear"=>(json!([1,from/4,8]),json!([1,to/4,8])),
                _=>return Err("E_INCOMPATIBLE: nonlocal acoustic extent dependency".into())
            };
            if node["shape"]!=before{return Err("E_INCOMPATIBLE: unexpected changed acoustic port".into())}
            node["shape"]=after;count+=1;
        }else if id.starts_with("codec/"){
            let shape=node["shape"].as_array().filter(|v|v.len()==3&&v[0]==1).ok_or("E_SHAPE: acquired Voice codec node")?;
            let channels=shape[1].as_u64().ok_or("E_SHAPE: acquired Voice codec channels")?;
            let (before,after)=match operative::field(node,"op")?{
                "conv"|"group_norm"|"silu"|"add" if matches!(channels,4|8)=>(old_codec/2,new_codec/2),
                "conv_transpose" if channels==1=>(old_codec,new_codec),
                _=>return Err("E_INCOMPATIBLE: unsupported Voice codec extent dependency".into())
            };
            if shape[2]!=before{return Err("E_INCOMPATIBLE: unexpected changed codec port".into())}
            node["shape"]=json!([1,channels,after]);codec_count+=1;
        }
    }
    // Both graphs must be exactly equal after reconstructing the shape
    // change. Preserve operator attributes, graph edges and all parameters.
    if count!=4||codec_count!=18||old.graphs!=new.graphs{return Err("E_INCOMPATIBLE: acoustic or codec shape changed learned computation".into())}
    if old_codec==new_codec{
        Ok(json!({"schema":ACOUSTIC_WINDOW,"previous":from,"next":to,"newLearnedParameters":0,"qualityEvaluated":false}))
    }else{
        Ok(json!({"schema":ACOUSTIC_CODEC_WINDOW,"previous":[from,old_codec],"next":[to,new_codec],
            "newLearnedParameters":0,"qualityEvaluated":false}))
    }
}
pub(super) fn check_acoustic_codec_window_record(record:&Value,request:&Value)->Result<()>{
    exact(record,&["schema","previous","next","newLearnedParameters","qualityEvaluated"])?;
    let before:[u64;2]=serde_json::from_value(record["previous"].clone())?;
    let after=[acoustic_window(request)?,acoustic_codec_window(request)?];
    if record["schema"]!=ACOUSTIC_CODEC_WINDOW||record["next"]!=json!(after)||before==after
        ||!(12..=4096).contains(&before[0])||before[0]%4!=0||!(before[1]==16||before[1]==before[0])
        ||before[1]==after[1]||record["newLearnedParameters"]!=0||record["qualityEvaluated"]!=false{
        return Err("E_INTEGRITY: observed acoustic and codec window migration".into())
    }
    Ok(())
}
pub(super) fn check_acoustic_window_record(record:&Value,request:&Value)->Result<()>{
    exact(record,&["schema","previous","next","newLearnedParameters","qualityEvaluated"])?;
    let before=record["previous"].as_u64().filter(|n|(12..=4096).contains(n)&&n%4==0)
        .ok_or("E_INTEGRITY: previous acoustic window")?;
    let after=acoustic_window(request)?;
    if record["schema"]!=ACOUSTIC_WINDOW||record["next"]!=after||before==after
        ||record["newLearnedParameters"]!=0||record["qualityEvaluated"]!=false{
        return Err("E_INTEGRITY: measured acoustic window migration".into())
    }
    Ok(())
}
fn acoustic_parent_pin(source:&Value,parent:&Parent<'_>)->Value{
    json!({"job":source["job"],"requestSha256":format!("{:x}",Sha256::digest(parent.request)),
        "checkpointSha256":format!("{:x}",Sha256::digest(parent.progress))})
}
pub(super) fn admit_raw_voice_proof(source:&Value,proof:&Value)->Result<()>{
    admit_studio_voice_component(source)?;
    let from=&source["proposal"]["architecture"]["source"];
    if !raw_voice_component(source)||proof["phase"]!="private-component-acquisition"||proof["gradientMovement"]!=true
        || from["ownedArchitecture"]["profile"]!="E06"||from["ownedArchitecture"]["sample_rate"]!=48000
        || from["acousticEntry"]!="voice.transcription.context"{
        return Err("E_INCOMPATIBLE: exact completed raw Voice acoustic component required".into());
    }
    let roots=source["authority"]["originals"].as_array().ok_or("E_EVIDENCE: acoustic component originals")?;
    let windows=from["acousticWindows"].as_array().ok_or("E_EVIDENCE: acoustic component observations")?;
    let samples=source["samples"].as_array().ok_or("E_EVIDENCE: acoustic component samples")?;
    let stages=source["proposal"]["acquisition"]["stages"].as_array().ok_or("E_MODEL: acoustic component schedule")?;
    if windows.len()!=samples.len()||windows.is_empty()||stages.len()!=1||!stages[0]["objectives"].as_array().is_some_and(|rows|
        if studio_voice_component(source){
            rows.len()==(if spectral_voice_component(source){13}else{3}) && [("reconstruction","media"),("continuation","future"),("futureDelta","futureDeltaTarget")].iter()
                .all(|(o,t)|rows.iter().any(|r|r["output"]==*o&&r["target"]==*t&&r["kind"]=="l1"))
        }else{rows.iter().any(|r|r["output"]=="acousticContext"&&r["target"]=="laterAcoustics")}){
        return Err("E_EVIDENCE: actual private acoustic objective and observation roster required".into());
    }
    for (window,sample) in windows.iter().zip(samples){
        let original=&window["sourceSha256"];
        let projection=&window["actualOriginalProjection"];
        if !roots.contains(original)||projection["originalSha256"]!=*original||projection["observedRate"]!=48000
            ||!sample["evidence"].as_array().is_some_and(|e|e.contains(original)){
            return Err("E_EVIDENCE: acoustic observation parent is not its enrolled original".into());
        }
    }
    // checkpoint() already verified exact stored catalog, job, signer,
    // update count and completion; the unchanged optimizer and graph
    // catalogs and all copied tensor/moment digests are checked separately.
    Ok(())
}

fn admit_voice_component_parent(source:&Value,request:&Value,proof:&Value,parent:&Parent<'_>)->Result<()>{
    let to=&request["proposal"]["architecture"]["source"];
    if !raw_voice_component(request)||studio_voice_component(source)!=studio_voice_component(request)||to["componentAcousticParent"]!=acoustic_parent_pin(source,parent)
        ||to["acousticEntry"]!="voice.transcription.context"{
        return Err("E_INCOMPATIBLE: exact acoustic component successor required".into());
    }
    admit_raw_voice_proof(source,proof)
}
#[path="initial_writing_library.rs"]mod writing_library;
// The raw Writing route uses the exact shared intent/sequence lowering,
// never treats an unlabelled manuscript as a complete semantic lesson.
pub(super) fn raw_writing_component(q:&Value)->bool{
    let source=&q["proposal"]["architecture"]["source"];
    q["profile"]=="E07"&&source["purpose"]=="private-component-study"&&source["task"]=="writing.library-continuation"&&source["preparation"]=="verified-original-ordered-utf8-continuation/1"
}
pub(super) fn admit_writing_component(q:&Value)->Result<()>{
    let arch=&q["proposal"]["architecture"];let source=&arch["source"];
    if !raw_writing_component(q)||
        q["proposal"]["acquisition"]["stages"]!=json!([{"entry":"writing.library-continuation","corpus":"writing.library-continuation","inputs":{"brief_tokens":"brief_tokens","tokens":"tokens"},"objectives":[{"class_axis":2,"ignore_index":-100,"kind":"cross_entropy","output":"logits","target":"targets","weight":1}],"weight":1}]){
        return Err("E_MODEL: exact shared Writing continuation lowering".into());
    }
    writing_library::topology(arch)?;
    let roots=q["authority"]["originals"].as_array().filter(|v|v.len()==1).ok_or("E_EVIDENCE: exact written work")?;
    let samples=q["samples"].as_array().ok_or("E_EVIDENCE: actual written observations")?;
    let windows=source["literalWindows"].as_array().filter(|v|!v.is_empty()&&v.len()==samples.len()).ok_or("E_EVIDENCE: ordered source spans")?;
    let mut previous=None;
    for (index,(row,sample)) in windows.iter().zip(samples).enumerate(){
        let prefix=row["prefixStart"].as_u64().ok_or("E_EVIDENCE: prefix start")?;
        let start=row["targetStart"].as_u64().ok_or("E_EVIDENCE: target start")?;
        let end=row["targetEnd"].as_u64().ok_or("E_EVIDENCE: target end")?;
        let opening=index==0&&prefix==0&&start==0&&row["openingOfWork"]==true;
        if row["originalSha256"]!=roots[0]||sample["evidence"]!=json!(roots)||(!opening&&(prefix>=start||row.get("openingOfWork").is_some()))||start>=end||start-prefix>1022||end-start>254||previous.is_some_and(|p|p!=start)||
            ["projectionSha256","prefixSha256","targetSha256"].iter().any(|k|row[k].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))){
            return Err("E_EVIDENCE: written source span changed or unordered".into());
        }
        previous=Some(end);
    }
    writing_library::literals(windows,samples)?;
    Ok(())
}
fn admit_writing_parent(source:&Value,request:&Value,proof:&Value,parent:&Parent<'_>)->Result<()>{
    admit_writing_component(source)?;admit_writing_component(request)?;
    if source["proposal"]["architecture"]["source"]["ownedArchitecture"]!=request["proposal"]["architecture"]["source"]["ownedArchitecture"]{
        return Err("E_INCOMPATIBLE: continued Writer library topology changed".into())
    }
    if proof["phase"]!="private-component-acquisition"||proof["gradientMovement"]!=true||
        request["proposal"]["architecture"]["source"]["componentWritingParent"]!=acoustic_parent_pin(source,parent){
        return Err("E_INCOMPATIBLE: exact completed Writing component parent required".into());
    }
    Ok(())
}
// E09's independently tested structural component can continue the exact
// same graph and Adam state without transferring any Writing or Voice model.
fn raw_creator_structure(q:&Value)->bool{
    let arch=&q["proposal"]["architecture"];let source=&arch["source"];
    q["profile"]=="E09"&&source["purpose"]=="private-component-study"&&
        source["task"]=="creator.structure-continuation"&&source["creatorStructureLab"]=="independent-structure-lab/1"&&
        arch["programs"].as_object().is_some_and(|p|p.len()==1&&p.contains_key("creator.structure-continuation"))&&
        source["ownedArchitecture"]["profile"]=="E09"&&source["sequenceRoot"]=="program"
}
fn admit_creator_structure_parent(source:&Value,request:&Value,proof:&Value,parent:&Parent<'_>)->Result<()>{
    if !raw_creator_structure(source)||!raw_creator_structure(request)||
        proof["phase"]!="private-component-acquisition"||proof["gradientMovement"]!=true||
        request["proposal"]["architecture"]["source"]["componentCreatorParent"]!=acoustic_parent_pin(source,parent){
        return Err("E_INCOMPATIBLE: exact completed E09 structure component parent required".into());
    }
    let old=&source["proposal"];let new=&request["proposal"];
    if old["architecture"]["programs"]!=new["architecture"]["programs"]||
        old["architecture"]["parameters"]!=new["architecture"]["parameters"]||
        old["architecture"]["boundaries"]!=new["architecture"]["boundaries"]||
        old["acquisition"]["stages"]!=new["acquisition"]["stages"]{
        return Err("E_INCOMPATIBLE: E09 structure component topology changed".into());
    }
    Ok(())
}

pub(super) const VOICE_TRANSFER:&str="asterion.e06-acoustic-bootstrap-transfer/1";
fn transfer_name(name:&str)->bool{
    name.starts_with("parameter/waveform.codec.")||matches!(name,"parameter/alignment_features.0.weight"|"parameter/alignment_features.0.bias"|"parameter/transcription_context.weight"|"parameter/transcription_context.bias")
}
pub(super) fn studio_target(request:&Value)->bool{
    matches!(request["proposal"]["architecture"]["source"]["voiceCapacityEdition"].as_str(),Some("nexus.voice.studio48k.v3"|"nexus.voice.concert48k.v1"|"nexus.voice.symphonic48k.v1"|"nexus.voice.studio48k.v4"|"nexus.voice.concert48k.v2"|"nexus.voice.symphonic48k.v2"|"nexus.voice.studio48k.v5"|"nexus.voice.concert48k.v3"|"nexus.voice.symphonic48k.v3"|"nexus.voice.studio48k.v6"|"nexus.voice.concert48k.v4"|"nexus.voice.symphonic48k.v4"|"nexus.voice.studio48k.v7"|"nexus.voice.concert48k.v5"|"nexus.voice.symphonic48k.v5"|"nexus.voice.studio48k.v8"|"nexus.voice.concert48k.v6"|"nexus.voice.symphonic48k.v6"|"nexus.voice.studio48k.v9"|"nexus.voice.concert48k.v7"|"nexus.voice.symphonic48k.v7"|"nexus.voice.studio48k.v10"|"nexus.voice.concert48k.v8"|"nexus.voice.symphonic48k.v8"|"nexus.voice.orchestral48k.v1"|"nexus.voice.studio48k.v11"|"nexus.voice.concert48k.v9"|"nexus.voice.symphonic48k.v9"|"nexus.voice.orchestral48k.v2"))
}
fn target_transfer_name(name:&str,studio:bool)->bool{
    if studio {name.starts_with("parameter/waveform.")||name.starts_with("parameter/alignment_features.")||name.starts_with("parameter/transcription_context.")}
    else {transfer_name(name)}
}
pub(super) fn full_voice_target(request:&Value)->bool{
    let source=&request["proposal"]["architecture"]["source"];
    request["profile"]=="E06"&&source["purpose"]=="initial-owned-acquisition"&&source["voiceProfile"]["id"]=="nexus.voice.library48k.v2"
        &&source["ownedArchitecture"]["sample_rate"]==48000&&source["ownedArchitecture"]["input_channels"]==1
        &&if studio_target(request){
            source["ownedArchitecture"]["codec_widths"]==json!([32,64,96,128,192])&&source["ownedArchitecture"]["context_width"]==128
            &&source["ownedArchitecture"]["latent_channels"]==16&&source["ownedArchitecture"]["width"]==384&&source["ownedArchitecture"]["depth"]==12
        }else{source["ownedArchitecture"]["codec_widths"]==json!([8])&&source["ownedArchitecture"]["context_width"]==8
            &&source["ownedArchitecture"]["latent_channels"]==4}
}
fn voice_transfer_plan(source:&Value,request:&Value,proof:&Value,parent:&Parent<'_>,old:&owned_graph::Checked,new:&owned_graph::Checked)->Result<(Value,BTreeSet<String>,BTreeSet<String>)>{
    admit_raw_voice_proof(source,proof)?;
    let pin=acoustic_parent_pin(source,parent);
    if !full_voice_target(request)||studio_voice_component(source)!=studio_target(request)||request["proposal"]["architecture"]["source"]["acousticInitialization"]!=pin{
        return Err("E_INCOMPATIBLE: explicit acoustic initialization of the compatible full Voice topology required".into())
    }
    let old_catalog=old.parameters.as_object().ok_or("E_MODEL: acoustic source parameters")?;
    let new_catalog=new.parameters.as_object().ok_or("E_MODEL: Voice target parameters")?;
    let transferred:BTreeSet<String>=new_catalog.keys().filter(|n|target_transfer_name(n,studio_target(request))).cloned().collect();
    if transferred.len()<5||transferred.iter().filter(|n|n.starts_with("parameter/waveform.codec.")).count()==0
        ||transferred.iter().any(|name|old_catalog.get(name).is_none_or(|old|{
            let new=&new_catalog[name];old["shape"]!=new["shape"]||old["dtype"]!=new["dtype"]||old["trainable"]!=new["trainable"]
        })) {
        return Err("E_INCOMPATIBLE: exact acoustic and waveform codec parameter ports differ".into())
    }
    let fresh:BTreeSet<String>=new_catalog.keys().filter(|n|!transferred.contains(*n)).cloned().collect();
    let discarded:BTreeSet<String>=old_catalog.keys().filter(|n|!transferred.contains(*n)).cloned().collect();
    if fresh.is_empty(){return Err("E_MODEL: full Voice must independently acquire its remaining mechanisms".into())}
    let record=json!({"schema":VOICE_TRANSFER,"source":pin,"transferred":transferred,"fresh":fresh,
        "newLearnedParameters":fresh.len(),"qualityEvaluated":false});
    Ok((record,fresh,discarded))
}
pub(super) fn check_voice_transfer_record(record:&Value,request:&Value)->Result<BTreeSet<String>>{
    exact(record,&["schema","source","transferred","fresh","newLearnedParameters","qualityEvaluated"])?;
    if record["schema"]!=VOICE_TRANSFER||!full_voice_target(request)||record["qualityEvaluated"]!=false||
        record["source"]!=request["proposal"]["architecture"]["source"]["acousticInitialization"]{
        return Err("E_INTEGRITY: Voice acoustic initialization record".into())
    }
    let catalog=request["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: full Voice parameter declaration")?;
    let transferred:BTreeSet<String>=catalog.keys().filter(|n|target_transfer_name(n,studio_target(request))).cloned().collect();
    let fresh:BTreeSet<String>=catalog.keys().filter(|n|!transferred.contains(*n)).cloned().collect();
    if transferred.len()<5||fresh.is_empty()||record["transferred"]!=json!(transferred)||record["fresh"]!=json!(fresh)||record["newLearnedParameters"]!=json!(fresh.len()){
        return Err("E_INTEGRITY: complete transferred and independently initialized Voice parameter roster".into())
    }
    Ok(fresh)
}

/// Extract the compatible observed-acoustic bank of a completed full
/// studio Voice. The discarded roster belongs solely to the private child:
/// the production incumbent, linguistic/expressive tensors and optimizer
/// remain immutable in their existing full journal.
pub(super) const VOICE_EXTRACT:&str="asterion.e06-full-acoustic-extraction/1";
fn voice_extract_plan(source:&Value,request:&Value,proof:&Value,parent:&Parent<'_>,old:&owned_graph::Checked,new:&owned_graph::Checked,b:&mut Budget<'_>)->Result<(Value,BTreeSet<String>,BTreeSet<String>)>{
    admit_studio_voice_component(request)?;
    let pin=acoustic_parent_pin(source,parent);
    if !full_voice_target(source)||!studio_target(source)||!spectral_voice_component(request)||
        request["proposal"]["architecture"]["source"]["componentAcousticParent"]!=pin||
        request["proposal"]["architecture"]["source"]["voiceIncumbentAcoustic"]!=pin {
        return Err("E_INCOMPATIBLE: exact completed studio Voice acoustic extraction".into());
    }
    bootstrap_component_admission::admit(source,proof,b)?;
    let old_catalog=old.parameters.as_object().ok_or("E_MODEL: full Voice parameter bank")?;
    let new_catalog=new.parameters.as_object().ok_or("E_MODEL: acoustic extraction bank")?;
    let transferred:BTreeSet<String>=new_catalog.keys().cloned().collect();
    if transferred.is_empty()||transferred.iter().any(|name|!target_transfer_name(name,true)||old_catalog.get(name)!=new_catalog.get(name)){
        return Err("E_INCOMPATIBLE: exact existing Voice acoustic parameter descriptors required".into());
    }
    let discarded:BTreeSet<String>=old_catalog.keys().filter(|n|!transferred.contains(*n)).cloned().collect();
    if discarded.is_empty(){return Err("E_INCOMPATIBLE: extraction cannot replace the full Voice bank".into())}
    Ok((json!({"schema":VOICE_EXTRACT,"source":pin,"transferred":transferred,"newLearnedParameters":0,"qualityEvaluated":false}),BTreeSet::new(),discarded))
}
pub(super) fn check_voice_extract_record(record:&Value,request:&Value)->Result<()>{
    exact(record,&["schema","source","transferred","newLearnedParameters","qualityEvaluated"])?;
    let source=&request["proposal"]["architecture"]["source"];
    let catalog=request["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: extracted acoustic bank")?;
    let transferred:BTreeSet<String>=catalog.keys().cloned().collect();
    if !spectral_voice_component(request)||record["schema"]!=VOICE_EXTRACT||record["newLearnedParameters"]!=0||record["qualityEvaluated"]!=false||
        record["source"]!=source["voiceIncumbentAcoustic"]||record["source"]!=source["componentAcousticParent"]||
        transferred.is_empty()||transferred.iter().any(|name|!target_transfer_name(name,true))||record["transferred"]!=json!(transferred){
        return Err("E_INTEGRITY: exact extracted Voice acoustic bank".into())
    }
    Ok(())
}

pub(super) const WRITING_TRANSFER:&str="asterion.e07-library-language-transfer/1";
fn full_writing_target(q:&Value)->bool{
    let source=&q["proposal"]["architecture"]["source"];
    q["profile"]=="E07"&&source["purpose"]=="initial-owned-acquisition"&&source.get("componentWritingInitialization").is_some()
}
fn writing_transfer_name(name:&str)->bool{
    name.starts_with("parameter/intent.")||name.starts_with("parameter/blocks.")||matches!(name,"parameter/logits.weight"|"parameter/norm.weight"|"parameter/tokens.weight")
}
fn writing_transfer_plan(source:&Value,request:&Value,proof:&Value,parent:&Parent<'_>,old:&owned_graph::Checked,new:&owned_graph::Checked)->Result<(Value,BTreeSet<String>,BTreeSet<String>)>{
    admit_writing_component(source)?;
    let pin=acoustic_parent_pin(source,parent);
    if !full_writing_target(request)||proof["phase"]!="private-component-acquisition"||proof["gradientMovement"]!=true||
        request["proposal"]["architecture"]["source"]["componentWritingInitialization"]!=pin||
        source["proposal"]["architecture"]["source"]["ownedArchitecture"]!=request["proposal"]["architecture"]["source"]["ownedArchitecture"]{
        return Err("E_INCOMPATIBLE: exact observed Writing initialization topology".into());
    }
    let old_catalog=old.parameters.as_object().ok_or("E_MODEL: Writing language bank")?;
    let catalog=new.parameters.as_object().ok_or("E_MODEL: full Writing parameter bank")?;
    let transferred:BTreeSet<String>=catalog.keys().filter(|n|writing_transfer_name(n)).cloned().collect();
    if transferred.len()!=writing_library::transferred_count(&request["proposal"]["architecture"]["source"])?||old_catalog.len()!=transferred.len()||transferred.iter().any(|name|old_catalog.get(name)!=catalog.get(name)){
        return Err("E_INCOMPATIBLE: exact shared Writing parameter descriptors changed".into());
    }
    let fresh:BTreeSet<String>=catalog.keys().filter(|n|!transferred.contains(*n)).cloned().collect();
    if fresh.is_empty(){return Err("E_MODEL: full Writing must acquire its remaining mechanisms".into());}
    Ok((json!({"schema":WRITING_TRANSFER,"source":pin,"transferred":transferred,"fresh":fresh,"newLearnedParameters":fresh.len(),"qualityEvaluated":false}),fresh,BTreeSet::new()))
}
pub(super) fn check_writing_transfer_record(record:&Value,request:&Value)->Result<BTreeSet<String>>{
    exact(record,&["schema","source","transferred","fresh","newLearnedParameters","qualityEvaluated"])?;
    if record["schema"]!=WRITING_TRANSFER||!full_writing_target(request)||record["qualityEvaluated"]!=false||record["source"]!=request["proposal"]["architecture"]["source"]["componentWritingInitialization"]{
        return Err("E_INTEGRITY: Writing initialization receipt".into());
    }
    let catalog=request["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: Writing target catalog")?;
    let transferred:BTreeSet<String>=catalog.keys().filter(|n|writing_transfer_name(n)).cloned().collect();
    let fresh:BTreeSet<String>=catalog.keys().filter(|n|!transferred.contains(*n)).cloned().collect();
    if transferred.len()!=writing_library::transferred_count(&request["proposal"]["architecture"]["source"])?||fresh.is_empty()||record["transferred"]!=json!(transferred)||record["fresh"]!=json!(fresh)||record["newLearnedParameters"]!=json!(fresh.len()){
        return Err("E_INTEGRITY: shared Writing language and fresh specialist parameter roster".into());
    }
    Ok(fresh)
}

pub(super) fn prepare(parent:&Parent<'_>,request:&Value,checked:&owned_graph::Checked,
    key:Digest,target:&Work,continued:Option<&Value>,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let source=parse(parent.request,b)?;
    // Both raw parent rows were authenticated by the existing JVM P-256
    // boundary. Reading that history retains its own signed storage scope;
    // a separately approved successor can have a different immutable cap.
    // The host still supplies the isolated parent directory, never the row.
    let inherited=Grant{root:parent.grant.root.clone(),verify:true,
        maximum:source["authority"]["maximumStorageBytes"].as_u64()
            .filter(|n|(4<<20..=9_007_199_254_740_991u64).contains(n))
            .ok_or("E_PERMISSION: original signed refinement storage grant")?};
    authorize(&source,Some(&inherited),b)?;
    let mut proof=parse(parent.progress,b)?;
    let saved=checkpoint(&mut proof,&source,&format!("{:x}",Sha256::digest(parent.request)),&key.to_string(),Some(&inherited))?;
    proof["checkpoint"]=saved;
    super::voice_supervised_correction::verify_parent(request,&source,parent.request,parent.progress)?;
    let text_transfer=text_foundation::selected(request);
    // Only the distinct signed owner transfer grant may cross profiles;
    // ordinary cumulative refinement retains its same-intelligence boundary.
    if (!text_transfer&&source["profile"]!=request["profile"])||source["job"]==request["job"]||proof["complete"]!=true{
        return Err("E_PERMISSION: distinct completed acquisition of the same intelligence required".into());
    }
    let mut prior=admit(&source,b)?;
    let mut resident=value_bytes(&source,b.limits.memory_bytes,0)?.checked_add(value_bytes(&proof,b.limits.memory_bytes,0)?)
        .ok_or("E_LIMIT: refinement verification workspace")?;
    for value in prior.graphs.values().chain([&prior.program,&prior.parameters,&prior.recipe]){
        resident=resident.checked_add(value_bytes(value,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: inherited graph workspace")?;
    }
    if resident>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: compatible parent verification workspace".into());}

    // Reconstruct a neutral expansion independently from the authenticated
    // predecessor. A declaration of preservation alone grants nothing.
    let voice_transfer=raw_voice_component(&source)&&full_voice_target(request);
    let voice_extract=request["proposal"]["architecture"]["source"].get("voiceIncumbentAcoustic").is_some();
    let writing_transfer=raw_writing_component(&source)&&full_writing_target(request);
    let visual_transfer=visual_pretraining::selected(&source)&&visual_pretraining::target(request);
    let transfer=voice_transfer||writing_transfer||visual_transfer||text_transfer;
    let (migration,fresh,mut discarded)=if text_transfer{text_foundation::transfer(&source,request,&acoustic_parent_pin(&source,parent),b)?}
    else if voice_extract{voice_extract_plan(&source,request,&proof,parent,&prior,checked,b)?}
    else if voice_transfer{voice_transfer_plan(&source,request,&proof,parent,&prior,checked)?}
    else if writing_transfer{writing_transfer_plan(&source,request,&proof,parent,&prior,checked)?}
    else if visual_transfer{visual_pretraining::transfer(&source,request,&acoustic_parent_pin(&source,parent),&proof,&prior.parameters,&checked.parameters,b)?}
    else if let Some((migration,fresh))=super::paired_visual_growth::transition(&source,request,b)?{(migration,fresh,BTreeSet::new())}
    else{
        let migration=if let Some(growth)=architecture_growth::transition(&source,request,b)?{growth}
            else{compatible_windows(&mut prior,checked,&source,request,b)?};
        let fresh=if migration["schema"]==architecture_growth::RECORD{architecture_growth::check_record(&migration,request)?}else{BTreeSet::new()};
        (migration,fresh,BTreeSet::new())
    };
    if request["authority"].get("adapterFocus").is_some()&&
        (migration["schema"]!=architecture_growth::RECORD||fresh!=architecture_growth::adapter_roster(request)?){
        return Err("E_INCOMPATIBLE: selective adapter acquisition requires the exact new growth from this authenticated parent".into());
    }
    let old_catalog=prior.parameters.as_object().ok_or("E_MODEL: inherited parameter catalog")?;
    let new_catalog=checked.parameters.as_object().ok_or("E_MODEL: successor parameter catalog")?;
    // Only the independently reconstructed factorization may remove a
    // parameter. Preserve lineage for all evidence that trained the old map.
    let retired=if migration["schema"]==architecture_growth::RECORD&&migration["plan"]["components"][0]["representation"]=="factor-linear/1"{
        let key=operative::field(&migration["plan"]["components"][0],"retire")?;
        if !old_catalog.contains_key(key)||new_catalog.contains_key(key)||checked.recipe.get("exclusiveParameters").is_some(){
            return Err("E_INCOMPATIBLE: private projection retirement needs full acquisition".into())
        }
        Some(key.to_owned())
    }else{None};
    if let Some(name)=&retired{discarded.insert(name.clone());}
    if old_catalog.len().checked_sub(discarded.len()).and_then(|n|n.checked_add(fresh.len()))!=Some(new_catalog.len())||
        (!transfer&&old_catalog.iter().any(|(name,desc)|!discarded.contains(name)&&(new_catalog.get(name)!=Some(desc)||fresh.contains(name))))||
        fresh.iter().any(|name|!new_catalog.contains_key(name))||
        (!text_transfer&&!same_moment_dynamics(&prior.program["policy"]["optimizer"],&checked.program["policy"]["optimizer"])){
        return Err("E_INCOMPATIBLE: native graph or optimizer changed; explicit parameter migration is required".into());
    }
    if text_transfer{text_foundation::check_record(&migration,request,b)?;bootstrap_component_admission::admit_checked(&source,&proof,b,&prior.recipe)?;}
    else if voice_extract{check_voice_extract_record(&migration,request)?;}
    else if voice_transfer{check_voice_transfer_record(&migration,request)?;}
    else if writing_transfer{check_writing_transfer_record(&migration,request)?;}
    else if visual_transfer{visual_pretraining::check_transfer(&migration,request)?;}
    else if visual_pretraining::selected(&source)||visual_pretraining::selected(request){
        visual_pretraining::admit(&source,b)?;visual_pretraining::admit(request,b)?;
        if proof["phase"]!="private-component-acquisition"||proof["gradientMovement"]!=true||request["proposal"]["architecture"]["source"]["visualParent"]!=acoustic_parent_pin(&source,parent){return Err("E_INCOMPATIBLE: exact completed E08 visual component parent".into())}
    }
    else if raw_voice_component(&source)||raw_voice_component(request){
        if !migration.is_null(){if migration["schema"]==ACOUSTIC_CODEC_WINDOW{check_acoustic_codec_window_record(&migration,request)?;}else{check_acoustic_window_record(&migration,request)?;}}
        admit_voice_component_parent(&source,request,&proof,parent)?;
    }else if raw_writing_component(&source)||raw_writing_component(request){
        admit_writing_parent(&source,request,&proof,parent)?;
    }else if raw_creator_structure(&source)||raw_creator_structure(request){
        admit_creator_structure_parent(&source,request,&proof,parent)?;
    }else{
        bootstrap_component_admission::admit(&source,&proof,b)?;
    }
    let rows=proof["checkpoint"]["parameters"].as_object().ok_or("E_TYPE: inherited parameter bank")?;
    let work=inherited.open(&source,b)?;
    // Adam moments form a pair at a specific clock. Never pair a surviving
    // old moment with a fresh one. Complete sibling parameters keep both.
    let restart=if text_transfer{
        // Independent target task starts at its own Adam clock, while the
        // donor's immutable tensor and moments remain untouched.
        rows.keys().filter(|name|!discarded.contains(*name)).cloned().collect::<BTreeSet<_>>()
    }else{select_restarts(&request["profile"],continued,rows,||{
        let mut restart=BTreeSet::<String>::new();
        for (parameter,row) in rows{if voice_extract&&discarded.contains(parameter){continue} for name in ["first","second"]{
            for span in row[name]["nativeSpans"].as_array().filter(|s|!s.is_empty()).ok_or("E_INTEGRITY: original slot index")?{
                b.charge(64,0)?;
                match fs::symlink_metadata(span_path(&work.root,span)?){
                    Ok(meta) if meta.file_type().is_file()=>{},
                    Err(e) if e.kind()==std::io::ErrorKind::NotFound=>{restart.insert(parameter.clone());},
                    _=>return Err("E_INTEGRITY: invalid optimizer span".into()),
                }
            }
        }}
        Ok(restart)
    })?};
    let absent=!restart.is_empty();
    if absent&&!text_transfer&&(raw_voice_component(request)||raw_writing_component(request)||raw_creator_structure(request)||writing_transfer||visual_pretraining::selected(request)||visual_transfer){return Err("E_INTEGRITY: exact prior acoustic optimizer moments are unavailable".into())}
    if absent&&!text_transfer&&(!migration.is_null()||checked.recipe.get("exclusiveParameters").is_some()){
        return Err("E_INCOMPATIBLE: a restart needs exact topology, all components and a full evidence schedule".into())
    }
    let mut lineage=serde_json::Map::new();
    for(name,row)in rows{
        if discarded.contains(name){continue}
        b.branch()?;
        let mut old=json!({"step":row["step"],"acquisition":row["acquisition"],"tensorSha256":row["tensor"]["sha256"]});
        if restart.contains(name){
            old["priorUpdates"]=row["step"].clone();
            old["step"]=json!(0);old["acquisition"]["updates"]=json!(0);
            if text_transfer{old["acquisition"]=json!({"updates":0,"evidence":[],"objectives":[]});}
        }
        if checked.recipe.get("exclusiveParameters").is_some(){
            old["firstSha256"]=row["first"]["sha256"].clone();
            old["secondSha256"]=row["second"]["sha256"].clone();
        }
        lineage.insert(name.clone(),old);
    }
    if !fresh.is_empty(){
        let mut numeric=Numeric::new(b.limits.memory_bytes/2,b.limits.work-b.work);
        for name in &fresh{
            let hash=owned_training::initializer_digest(name,&checked.parameters[name],&checked.recipe["seed"],&mut numeric,b.cancellation())?;
            lineage.insert(name.clone(),json!({"origin":"initialized-component/1","step":0,
                "acquisition":{"updates":0,"evidence":[],"objectives":[]},"tensorSha256":hash}));
        }
        b.charge(numeric.work,0)?;
    }
    let mut base=json!({"schema":"asterion.native-refinement-base/1","requestSha256":format!("{:x}",Sha256::digest(parent.request)),
        "checkpointSha256":format!("{:x}",Sha256::digest(parent.progress)),"signerSha256":key.to_string(),"parameters":lineage});
    let mut prior_evidence=if !discarded.is_empty()||proof.get("recoveryBase").is_some()||proof["refinementBase"].get("priorEvidence").is_some(){inherited_roots(&proof)?}else{BTreeSet::new()};
    for name in &discarded{
        prior_evidence.extend(lineage_roots(&proof["checkpoint"]["parameters"][name]["acquisition"]["evidence"])?);
    }
    if !prior_evidence.is_empty(){base["priorEvidence"]=json!(prior_evidence.into_iter().map(|d|d.to_string()).collect::<Vec<_>>());}
    if !migration.is_null(){base["capacityMigration"]=migration;}
    if absent{
        base["optimizerRestart"]=json!(if text_transfer{"cross-profile-foundation-new-moments/1"}else if restart.len()==rows.len(){"authenticated-weights-missing-moments/1"}else{"component-moment-restart/1"});
    }
    // Keep rebuilding the full signed lineage with the exact parent
    // request/checkpoint, owner, topology and tensor/warm-slot hashes.
    // The caller compares this to the enrolled child before opening it.
    if continued.is_some(){return Ok((Value::Null,base));}
    if !text_transfer&&!voice_extract{
        if absent{crate::native_session::acquisition_storage::verify_component_slots(&work.root,&proof["checkpoint"],false,&restart,false,b)?;}
        else{storage::verify(&work,&source,&proof["checkpoint"],b)?;}
    }
    for name in &discarded{
        proof["checkpoint"]["parameters"].as_object_mut().and_then(|p|p.remove(name))
            .ok_or("E_INTEGRITY: retired projection missing from checkpoint")?;
    }
    // The full signed donor acquisition/coverage proof was admitted above.
    // Independently verify only the actual selected masters now; no donor
    // moment or unrelated tensor must be loaded, copied, or retained.
    if text_transfer||voice_extract{crate::native_session::acquisition_storage::verify_component_slots(&work.root,&proof["checkpoint"],false,&restart,false,b)?;}
    let rows=proof["checkpoint"]["parameters"].as_object().ok_or("E_TYPE: successor parameter bank")?;
    let mut references=BTreeMap::new();
    for (name,row) in rows{for slot in ["tensor","first","second"]{
        if restart.contains(name)&&slot!="tensor"{continue}
        for reference in row[slot]["nativeSpans"].as_array().ok_or("E_INTEGRITY: inherited native spans")?{
            b.branch()?;let name=operative::field(reference,"sha256")?.to_owned();
            if references.insert(name,reference).is_some_and(|old|old!=reference){return Err("E_INTEGRITY: inherited span alias".into());}
        }
    }}
    let mut footprint=target.storage_footprint(b)?.bytes;
    let mut block=[0u8;65536];
    for reference in references.values(){
        let destination=span_path(&target.root,reference)?;
        let count=reference["bytes"].as_u64().ok_or("E_TYPE: inherited span extent")?;
        if destination.exists(){
            let info=fs::symlink_metadata(&destination)?;
            if !info.file_type().is_file()||info.len()!=count{return Err("E_INTEGRITY: refinement destination span".into());}
            continue;
        }
        footprint=footprint.checked_add(count).filter(|n|*n<=target.storage).ok_or("E_RESOURCE_EXHAUSTED: cumulative acquisition storage")?;
        // Native spans are immutable and content addressed. A retained link
        // survives retirement of the parent's name and avoids doubling disk
        // writes for large tensors. Cross-volume storage uses bounded copying.
        let source=span_path(&work.root,reference)?;
        if crate::native_session::acquisition_storage::shareable_span(&source,count)?&&
            fs::hard_link(&source,&destination).is_ok(){b.charge(1,0)?;continue;}
        // Logical inherited capacity does not authorize an unexpected
        // physical copy when hard linking is impossible on this device.
        #[cfg(target_os="android")]
        {let free=fs2::available_space(&target.root)?;
            if count>free.saturating_sub((64u64<<20).max(free/20)){return Err("E_RESOURCE_EXHAUSTED: phone recovery reserve reached during inherited span copy".into());}}
        let stage=target.root.join(format!("acquisition-stage-{}",operative::field(reference,"sha256")?));
        if stage.exists(){
            if !fs::symlink_metadata(&stage)?.file_type().is_file(){return Err("E_PERMISSION: refinement staging type".into());}
            fs::remove_file(&stage)?;
        }
        let result=(||->Result<()>{
            let mut input=fs::File::open(&source)?;
            let mut output=fs::OpenOptions::new().create_new(true).write(true).open(&stage)?;
            let mut remaining=count;let mut written=0usize;
            while remaining>0{
                let n=usize::try_from(remaining.min(block.len()as u64))?;
                b.charge((n as u64)*2,n as u64)?;input.read_exact(&mut block[..n])?;
                crate::native_session::acquisition_storage::append_fresh_pages(&mut output,&block[..n],&mut written)?;
                remaining-=n as u64;
            }
            let mut extra=[0u8;1];if input.read(&mut extra)?!=0{return Err("E_INTEGRITY: inherited span changed extent".into());}
            crate::native_session::acquisition_storage::finish_private_span_copy(&output,count,written)?;
            drop(output);fs::rename(&stage,&destination)?;Ok(())
        })();
        if result.is_err(){let _=fs::remove_file(&stage);}result?;
    }
    fs::File::open(&target.root)?.sync_all()?;
    // Verify copied bytes as complete tensor and optimizer records, including
    // finite values, nonnegative variance, full digests and exact extents.
    crate::native_session::acquisition_storage::verify_component_slots(&target.root,&proof["checkpoint"],false,&restart,true,b)?;
    if absent{
        for (name,row) in proof["checkpoint"]["parameters"].as_object_mut().ok_or("E_TYPE: optimizer restart")?{
            if !restart.contains(name){continue}
            row["step"]=json!(0);row["acquisition"]["updates"]=json!(0);
            if text_transfer{row["acquisition"]=json!({"updates":0,"evidence":[],"objectives":[]});}
            row["first"]=Value::Null;row["second"]=Value::Null;
        }
    }
    if !fresh.is_empty(){
        // Populate the complete warm bank before evidence projection, which
        // may itself execute the expanded graph. Existing spans stay exact.
        let store=crate::native_session::acquisition_storage::Storage::open(&target.root,target.storage,Some(&proof["checkpoint"]),b)?;
        store.admit_metadata(b.limits.memory_bytes/8)?;
        let reads=b.nested_read_meter((b.limits.read_bytes-b.read_bytes)/2);
        store.grant(reads.clone(),target.storage)?;
        let mut numeric=Numeric::new(b.limits.memory_bytes/2,b.limits.work-b.work);
        if text_transfer{for name in &restart{
            let shape=crate::owned_inference::integers(&checked.parameters[name]["shape"])?;
            let zero=numeric.with_live_scope(|numeric|crate::owned_training::CheckpointStorage::zero_f64(&store,&shape,numeric,b.cancellation()))?;
            let row=&mut proof["checkpoint"]["parameters"][name];row["first"]=zero.clone();row["second"]=zero;
        }}
        for name in &fresh{
            let row=owned_training::initialize_record(name,&checked.parameters[name],&checked.recipe["seed"],&store,&mut numeric,b.cancellation())?;
            if row["tensor"]["sha256"]!=base["parameters"][name]["tensorSha256"]{
                return Err("E_INTEGRITY: named component initializer changed".into())
            }
            proof["checkpoint"]["parameters"][name]=row;
        }
        store.persist_seed(&proof["checkpoint"],&mut numeric,b.cancellation())?;
        b.charge(numeric.work,0)?;
        b.observed_precharged_reads(reads.used())?;
    }
    Ok((proof["checkpoint"].take(),base))
}

#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_refined0(
    mut env:JNIEnv,_:JClass,request:JByteArray,previous:JByteArray,key:JByteArray,root:JByteArray,
    maximum:jni::sys::jlong,parent_request:JByteArray,parent_progress:JByteArray,parent_root:JByteArray)->jbyteArray{
    let run=catch_unwind(AssertUnwindSafe(||->Result<jbyteArray>{
        let admission=host::begin_learning_admission()?;
        let journal=JournalBudget::jni(&mut env,admission.memory_limit())?;
        for(array,low,high)in [(&request,1,journal.request),(&previous,0,journal.progress),(&key,32,32),(&root,1,4096),
            (&parent_request,1,journal.request),(&parent_progress,1,journal.progress),(&parent_root,1,4096)]{
            let n=env.get_array_length(array)?;if n<low||n as usize>high{return Err("E_LIMIT: cumulative acquisition wire".into());}
        }
        let signer=Digest(env.convert_byte_array(&key)?.try_into().map_err(|_|"E_TYPE: enrolled key digest")?);
        let target=Grant{root:String::from_utf8(env.convert_byte_array(&root)?)?.into(),maximum:u64::try_from(maximum)?,verify:false};
        let inherited=Grant{root:String::from_utf8(env.convert_byte_array(&parent_root)?)?.into(),maximum:target.maximum,verify:true};
        let parent_request=env.convert_byte_array(&parent_request)?;let parent_progress=env.convert_byte_array(&parent_progress)?;
        let parent=Parent{request:&parent_request,progress:&parent_progress,grant:&inherited};
        let bytes=advance(&env.convert_byte_array(&request)?,&env.convert_byte_array(&previous)?,signer,admission.memory_limit(),journal,
            Some(&target),None,Some(&parent),&AtomicBool::new(false))?;
        Ok(env.byte_array_from_slice(&bytes)?.into_raw())
    }));
    match run{Ok(Ok(reply))=>reply,failure=>{
        let message=match failure{Ok(Err(e))=>e.to_string(),_=>"E_INTERNAL: cumulative acquisition error".to_owned()};
        #[cfg(target_os="android")]crate::android::report_diagnostic(&mut env,&message);
        #[cfg(not(target_os="android"))]{let _=env.throw_new("java/io/IOException",message);}
        std::ptr::null_mut()
    }}
}

#[cfg(test)]
mod restart_tests{
    use super::*;
    fn parent()->serde_json::Map<String,Value>{
        json!({"weight":{"step":17,"tensor":{"sha256":"a".repeat(64)}}})
            .as_object().unwrap().clone()
    }
    fn reset()->Value{
        json!({"parameters":{"weight":{"priorUpdates":17,"step":0,
            "acquisition":{"updates":0},"tensorSha256":"a".repeat(64)}}})
    }
    #[test]
    fn child_keeps_its_exact_restart_choice_after_parent_cleanup_or_restore()->Result<()>{
        let old=parent();
        let warm=json!({"parameters":{"weight":{"step":17,"acquisition":{"updates":17},"tensorSha256":"a".repeat(64)}}});
        let creator=json!("E09");
        let vanished=||Ok(BTreeSet::from(["weight".to_owned()]));
        let restored=||Ok(BTreeSet::new());
        assert_eq!(select_restarts(&creator,None,&old,vanished)?,BTreeSet::from(["weight".to_owned()]));
        assert!(select_restarts(&creator,Some(&warm),&old,vanished)?.is_empty());
        assert_eq!(select_restarts(&creator,Some(&reset()),&old,restored)?,BTreeSet::from(["weight".to_owned()]));
        // Other profiles still take their existing selection path.
        assert_eq!(select_restarts(&json!("E07"),Some(&warm),&old,vanished)?,BTreeSet::from(["weight".to_owned()]));
        Ok(())
    }
    #[test]
    fn restarts_cannot_change_parent_step_weight_or_starting_clock(){
        let old=parent();
        for(path,bad)in [("/parameters/weight/priorUpdates",json!(18)),
            ("/parameters/weight/tensorSha256",json!("b".repeat(64))),
            ("/parameters/weight/step",json!(1)),("/parameters/weight/acquisition/updates",json!(1))]{
            let mut changed=reset();
            *changed.pointer_mut(path).unwrap()=bad;
            assert!(select_restarts(&json!("E09"),Some(&changed),&old,
                ||panic!("continued Creator must not reread parent's optimizer inventory")).is_err());
        }
        assert!(select_restarts(&json!("E09"),Some(&reset()),&serde_json::Map::new(),
            ||panic!("continued Creator must not use a substitute parent")).is_err());
    }
}
