//! Independent measurements over actual, separately decoded observations.
//! The file-owned program freezes selectors, arithmetic, tolerances and bounds.
//! Missing evidence is unknown. A numeric score is never a release decision.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;
#[path="native_independent_review.rs"]mod owner_review;

#[path="native_independent_audio.rs"]mod audio;
// Share the signal estimator only. Producer-side readback has no
// independent truth, evaluator identity or measurement authority.
pub(crate) fn vocal_period(samples:&[f64],rate:u64,b:&mut Budget<'_>)->Result<Option<f64>>{
    audio::period(samples,rate,&json!({"minimumHz":65.0,"maximumHz":1200.0,
        "minimumVariance":1e-8,"differenceThreshold":0.15}),b)
}
#[path="native_independent_writing.rs"]mod writing;
#[path="native_independent_structure.rs"]mod structure;
#[path="native_independent_recognition.rs"]mod recognition;

fn number(value:&Value)->Result<f64>{value.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite independent measurement scalar".into())}
fn positive(value:&Value)->Result<f64>{let v=number(value)?;if v<=0.{return Err("E_RANGE: positive measurement scale".into());}Ok(v)}
fn count(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().filter(|n|*n>0).ok_or("E_TYPE: positive independent measurement bound")?)?)}
fn list(value:&Value)->Result<&Vec<Value>>{value.as_array().ok_or_else(||"E_TYPE: independent measurement array".into())}
fn pointer<'a>(value:&'a Value,path:&Value)->Result<Option<&'a Value>>{
    let path=path.as_str().ok_or("E_TYPE: frozen independent observation pointer")?;
    if !path.is_empty()&&!path.starts_with('/'){return Err("E_TYPE: exact independent observation pointer".into());}
    for token in path.split('/').skip(1){let mut chars=token.chars();while let Some(c)=chars.next(){if c=='~'&&!matches!(chars.next(),Some('0'|'1')){return Err("E_TYPE: observation pointer escape".into());}}}
    Ok(value.pointer(path))
}
pub fn workspace(spec:&Value)->Result<u64>{
    let elements=count(&spec["maximumElements"])? as u64;let checks=count(&spec["maximumChecks"])? as u64;
    elements.checked_mul(1024).and_then(|n|n.checked_add(checks.checked_mul(1024)?)).and_then(|n|n.checked_add(65536))
        .ok_or_else(||"E_LIMIT: independent measurement workspace".into())
}
fn flatten(value:&Value,out:&mut Vec<f64>,maximum:usize,depth:u32,b:&mut Budget<'_>)->Result<()>{
    b.charge(1,0)?;if depth>b.limits.depth.min(128){return Err("E_RESOURCE_EXHAUSTED: independent numeric nesting".into());}
    if let Some(values)=value.as_array(){for value in values{flatten(value,out,maximum,depth+1,b)?;}}
    else if let Some(values)=value.get("values").or_else(||value.get("nativeBytes")){flatten(values,out,maximum,depth+1,b)?;}
    else{if out.len()>=maximum{return Err("E_RESOURCE_EXHAUSTED: independent numeric element allocation".into());}out.push(number(value)?);}
    Ok(())
}
fn values(value:&Value,maximum:usize,b:&mut Budget<'_>)->Result<Vec<f64>>{let mut result=Vec::new();flatten(value,&mut result,maximum,0,b)?;Ok(result)}
#[derive(Debug)]struct Measurement{loss:f64,count:usize,detail:Value,interval:Option<[f64;2]>}
fn measured(loss:f64,count:usize,detail:Value)->Result<Option<Measurement>>{
    if !loss.is_finite()||loss<0.{return Err("E_NUMERIC: independent loss overflow".into());}
    Ok(if count==0{None}else{Some(Measurement{loss,count,detail,interval:None})})
}
fn measured_interval(lower:f64,upper:f64,count:usize,detail:Value)->Result<Option<Measurement>>{
    if !lower.is_finite()||!upper.is_finite()||lower<0.||upper<lower{
        return Err("E_NUMERIC: independent measurement uncertainty interval".into())
    }
    Ok(if count==0{None}else{Some(Measurement{loss:upper,count,detail,interval:Some([lower,upper])})})
}
fn numeric(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let maximum=count(&spec["maximumElements"])?;let a=values(actual,maximum,b)?;let t=values(truth,maximum,b)?;
    if a.len()!=t.len(){return Err("E_INCOMPATIBLE: actual and independent numeric observations have different extents".into());}
    if actual.get("shape").is_some()&&truth.get("shape").is_some()&&actual["shape"]!=truth["shape"]{
        return Err("E_INCOMPATIBLE: independently observed tensor shapes differ".into());
    }
    let scale=positive(&spec["scale"])?;let mut total=0.;let mut largest=0f64;
    let mode=operative::field(spec,"aggregation")?;
    if !matches!(mode,"mae"|"rmse"|"maximum"){return Err("E_TYPE: exact independent numeric aggregation".into());}
    for (a,t)in a.iter().zip(&t){b.charge(6,0)?;let error=((a-t)/scale).abs();largest=largest.max(error);total+=if mode=="rmse"{error*error}else{error};}
    let loss=if a.is_empty(){0.}else if mode=="maximum"{largest}else if mode=="rmse"{(total/a.len()as f64).sqrt()}else{total/a.len()as f64};
    measured(loss,a.len(),json!({"scale":scale,"aggregation":mode,"maximumNormalizedError":largest}))
}
#[derive(PartialEq)]enum Token<'a>{Scalar(char),Word(&'a str),Value(&'a Value)}
impl Token<'_>{fn extent(&self)->u64{match self{Self::Scalar(_)=>4,Self::Word(text)=>text.len()as u64,Self::Value(value)=>value.as_str().map_or(32,|text|text.len()as u64)}}}
fn tokens<'a>(value:&'a Value,mode:&str,maximum:usize,b:&mut Budget<'_>)->Result<Vec<Token<'a>>>{
    if let Some(text)=value.as_str(){b.charge(text.len()as u64,0)?;}
    let mut result=Vec::new();
    let mut push=|token|->Result<()>{b.charge(1,0)?;if result.len()>=maximum{return Err("E_RESOURCE_EXHAUSTED: independent sequence extent".into());}result.push(token);Ok(())};
    match mode{
        "literal-tokens"=>for value in list(value)?{
            if !(value.is_number()||value.is_boolean()||value.as_str().is_some_and(|s|s.len()<=256)){return Err("E_TYPE: bounded literal phonetic or symbolic sequence token".into());}
            push(Token::Value(value))?;
        },
        "unicode-scalars"=>for value in value.as_str().ok_or("E_TYPE: actual decoded Unicode text")?.chars(){push(Token::Scalar(value))?;},
        "whitespace-words"=>for value in value.as_str().ok_or("E_TYPE: actual decoded Unicode text")?.split_whitespace(){push(Token::Word(value))?;},
        _=>return Err("E_TYPE: independently frozen sequence tokenization".into()),
    }Ok(result)
}
fn sequence(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let maximum=count(&spec["maximumElements"])?;let mode=operative::field(spec,"tokenization")?;
    let a=tokens(actual,mode,maximum,b)?;let t=tokens(truth,mode,maximum,b)?;
    let mut previous:Vec<usize>=(0..=t.len()).collect();let mut current=vec![0;t.len()+1];
    for (i,left)in a.iter().enumerate(){current[0]=i+1;for(j,right)in t.iter().enumerate(){b.charge(4+left.extent().min(right.extent()),0)?;
        current[j+1]=(previous[j+1]+1).min(current[j]+1).min(previous[j]+usize::from(left!=right));
    }std::mem::swap(&mut previous,&mut current);}
    let distance=previous[t.len()];measured(distance as f64/t.len().max(1)as f64,a.len().max(t.len()).max(1),
        json!({"edits":distance,"actualTokens":a.len(),"truthTokens":t.len(),"tokenization":mode,"alignment":"independent-dynamic-programming"}))
}
fn voice_recognition(side:&Value,actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let owner=operative::field(spec,"recognizerNamespace")?;
    let revision=operative::field(spec,"recognizerRevision")?;
    let producer=operative::field(truth,"producerNamespace")?;
    let sha=if spec.get("artifactSha256Pointer").is_some(){
        component_actual_path(&spec["artifactSha256Pointer"])?;
        if !operative::field(spec,"artifactSha256Pointer")?.ends_with("/sha256"){
            return Err("E_EVIDENCE: actual synthesized audio artifact binding".into())
        }
        pointer(side,&spec["artifactSha256Pointer"])?.and_then(Value::as_str)
            .ok_or("E_EVIDENCE: independently decoded generated audio digest")?
    }else{operative::field(truth,"audioSha256")?};
    if owner==producer||actual["recognizer"]["namespace"]!=owner||actual["recognizer"]["revision"]!=revision||
        sha.len()!=64||!sha.bytes().all(|byte|byte.is_ascii_hexdigit())||actual["source"]["sha256"]!=sha{
        return Err("E_EVIDENCE: exact original audio and a distinct pinned independent recognizer".into());
    }
    let domain=operative::field(spec,"voiceRecognitionDomain")?;
    let (observed,expected)=match domain{
        "text"=>{
            if actual["state"]!="unambiguous-observation"{return Ok(None);}
            if actual["transcript"]["language"]!=truth["language"]||
                truth["language"].as_str().is_none_or(str::is_empty){
                return Err("E_EVIDENCE: exact observed transcript language".into());
            }
            (&actual["transcript"]["text"],&truth["text"])
        }
        "phones"=>{
            if actual["phones"]["state"]!="observed"&&actual["phones"]["state"]!="no-observed-phone"{return Ok(None);}
            let inventory=operative::field(truth,"phoneticInventory")?;
            if inventory.is_empty()||actual["recognizer"]["phoneticInventory"]!=inventory{
                return Err("E_EVIDENCE: actual shared phonetic inventory for literal error measurement".into());
            }
            (&actual["phones"]["sequence"],&truth["phones"])
        }
        _=>return Err("E_TYPE: independent speech error domain".into()),
    };
    if observed.is_null()||expected.is_null(){return Ok(None);}
    let Some(mut observation)=sequence(observed,expected,spec,b)?else{return Ok(None);};
    observation.detail["audioSha256"]=json!(sha);
    observation.detail["recognizerNamespace"]=json!(owner);
    observation.detail["recognizerRevision"]=json!(revision);
    observation.detail["domain"]=json!(domain);
    observation.detail["provesSpeakerIdentity"]=json!(false);
    Ok(Some(observation))
}
fn sets(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let maximum=count(&spec["maximumElements"])?;
    let read=|value:&Value,b:&mut Budget<'_>|->Result<BTreeSet<String>>{let rows=list(value)?;
        if rows.len()>maximum{return Err("E_RESOURCE_EXHAUSTED: independent canonical set".into());}
        let mut result=BTreeSet::new();for row in rows{let id=row.as_str().ok_or("E_TYPE: actual canonical identifier")?;
            b.charge((id.len()as u64).saturating_mul(u64::from(usize::BITS-(result.len()+1).leading_zeros())+1)+1,0)?;
            if id.is_empty()||id.len()>256||!result.insert(id.into()){return Err("E_IDENTITY: empty or repeated observed canonical identifier".into());}}
        Ok(result)};
    let a=read(actual,b)?;let t=read(truth,b)?;let union=a.union(&t).count();let overlap=a.intersection(&t).count();
    measured(if union==0{0.}else{1.-overlap as f64/union as f64},union.max(1),json!({"intersection":overlap,"union":union,
        "falseAttributions":a.difference(&t).count(),"missedIdentifiers":t.difference(&a).count()}))
}
fn d25_probes(formal:&Value)->Result<[&Value;3]>{
    let probes=[&formal["botanical"],&formal["celestial"],&formal["ceremonial"]];
    let mut ids=BTreeSet::new();let mut paths=BTreeSet::new();
    for probe in probes{
        let id=operative::field(probe,"identity")?;let path=operative::field(probe,"path")?;
        if id.is_empty()||id.len()>1024||!ids.insert(id)||!path.starts_with('/')||path.len()>1024||!paths.insert(path)||
            path.split('/').skip(1).any(|s|matches!(s,""|"active"|"bindings"|"seed"|"controls"|"receipt"|"conceptConstruction"|
                "jointRoleConstruction"|"validation"|"integrationEvidence"|"colour"|"color"|"palette")){
            return Err("E_EVIDENCE: distinct D25 formal coordinates, not role labels or cosmetics".into());
        }
        positive(&probe["minimumChange"])?;
    }
    Ok(probes)
}

// Compare actual, preregistered native coordinates. Never measure changes to
// an active-role list, invocation receipt, producer score or raster palette.
fn d25_projection(native:&Value,probe:&Value,maximum:usize,b:&mut Budget<'_>)->Result<Option<Vec<f64>>>{
    let Some(value)=pointer(native,&probe["path"])?else{return Ok(None)};
    if !value.is_array(){return Ok(None);}
    let observed=values(value,maximum,b)?;
    Ok((observed.len()>=2).then_some(observed))
}
fn d25_changed(a:&[f64],z:&[f64],minimum:f64,b:&mut Budget<'_>)->Result<bool>{
    b.charge(u64::try_from(a.len())?.saturating_add(1),0)?;
    Ok(a.len()==z.len()&&a.iter().zip(z).any(|(x,y)|{let d=(x-y).abs();d.is_finite()&&d>=minimum}))
}

// The derivative-task route exposes admitted nested handles; nativeInvoke
// returns the invocation envelope. Require the actual K02 dispatch and the
// three independently recaptured E01 realizations from that same result.
fn d25_realizations(side:&Value,path:&str,formal:&Value,maximum:usize,b:&mut Budget<'_>)->Result<Option<Vec<Value>>>{
    let Some(base)=path.strip_suffix("/population").and_then(|route|side.pointer(route))else{return Ok(None)};
    let task_path=path.split('/').take(4).collect::<Vec<_>>().join("/");
    let Some(step)=side.pointer(&task_path)else{return Ok(None)};
    let witness=&step["observation"];
    let receipt=if witness["operation"]=="completeDerivativeTask"{
        let cp=&step["result"]["taskCheckpoint"];
        if witness["actualCompletedTask"]!=true||cp["task"]!=witness["task"]||cp["recoveredActualBytes"]!=true||cp["newExecution"]!=false{return Ok(None);}
        &witness["resultObservation"]
    }else{witness};
    let Some(files)=side["native_state"]["files"].as_object().filter(|v|v.len()<=maximum)else{return Ok(None)};
    b.charge(u64::try_from(files.len())?.saturating_mul(4).saturating_add(1),0)?;
    let pinned=|profile:&str,ns:&Value,rev:&Value|ns.is_string()&&rev.is_string()&&files.values().any(|file|
        file["profile"]==profile&& &file["namespace"]==ns&& &file["revision"]==rev);
    if receipt["actualNativeDispatch"]!=true||!pinned("K02",&receipt["sourceNamespace"],&receipt["sourceRevision"])||
        !(matches!(receipt["nativeRequestMethod"].as_str(),Some("nativeInvoke"|"derivativeInvoke"))&&receipt["nativeOperation"]=="methodology.produce"||
          receipt["nativeRequestMethod"]=="derivativeTask"&&receipt["nativeOperation"]=="result"&&
          base["methodologyCandidates"].as_array().is_some_and(|v|v.len()==3))||
        base["state"]!="constructed-native-population"||base["receiverModified"]!=false{
        return Ok(None);
    }
    let Some(outputs)=base["outputs"].as_array().filter(|v|v.len()==3)else{return Ok(None)};
    let roles=list(&formal["pngRoles"])?;
    if roles.len()!=3{return Err("E_TYPE: exactly three D25 PNG roles".into());}
    let mut bindings=Vec::new();let mut seen=BTreeSet::new();
    for (i,output) in outputs.iter().enumerate(){
        let role=roles[i].as_str().filter(|s|!s.is_empty()&&s.len()<=1024).ok_or("E_TYPE: D25 realization role")?;
        let image=&side["conventional"][role];let production=&output["production"];
        let body=production.get("result").unwrap_or(production);
        let Some(artifacts)=body["artifacts"].as_array().filter(|v|v.len()<=maximum)else{return Ok(None)};
        let Some(digest)=image["sha256"].as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit()))else{return Ok(None)};
        b.charge(u64::try_from(artifacts.len())?.saturating_mul(64).saturating_add(1),0)?;
        if !seen.insert(digest)||output["index"].as_u64()!=Some(i as u64)||
            !pinned("E01",&production["namespace"],&production["revision"])||
            production["invocation"].is_null()&&production["receipt"].is_null()||
            image["identity"]!=role||image["mediaType"]!="image/png"||image["size"].as_u64().unwrap_or(0)==0||
            !artifacts.iter().any(|a|a["mime"]=="image/png"&&a["sha256"]==digest&&
                (a["size"]==image["size"]||a["bytes"]["nativeBytes"].as_array().is_some_and(|v|Some(v.len()as u64)==image["size"].as_u64()))){
            return Ok(None);
        }
        bindings.push(json!({"role":role,"sha256":digest}));
    }
    Ok(Some(bindings))
}
// D25's worked scenario freezes the eight masks for each of three actual
// constructions. Read the native rows directly, not a producer flag or a
// list of unconnected factor masks. This is not a perceptual quality test.
fn d25_intervention_lattice(side:&Value,actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    if spec["kind"]!="exact"||spec["maximumLoss"].as_f64()!=Some(0.)||
        count(&spec["maximumElements"])?<8||count(&spec["maximumChecks"])?<39{
        return Err("E_TYPE: exact D25 full-population lattice policy".into());
    }
    let path=operative::field(spec,"actual")?;
    component_actual_path(&spec["actual"])?;
    let mut suffix=path.split('/').skip(5);
    let population=match suffix.next(){
        Some("population")=>suffix.next().is_none(),
        Some("nativeState"|"result")=>suffix.next()==Some("population")&&suffix.next().is_none(),
        _=>false,
    };
    if path.len()>4096||!path.starts_with("/native_state/steps/")||!population{
        return Err("E_EVIDENCE: D25 requires actual executed native population rows".into());
    }
    let reference=list(truth)?;
    match operative::field(spec,"d25Reference")?{
        "masks" if reference.len()==8&&reference.iter().enumerate().all(|(i,mask)|mask.as_u64()==Some(i as u64))=>{},
        "carriers" if reference.len()==1&&reference[0]==3=>{},
        _=>return Err("E_EVIDENCE: independently frozen D25 factor masks or carrier count".into()),
    }
    let formal=&spec["d25Formal"];
    let probes=d25_probes(formal)?;
    let maximum=count(&spec["maximumElements"])?;
    let mut carriers:Vec<Vec<Vec<f64>>>=Vec::new();
    let candidates=list(actual)?;
    let reject=|reason:&str| measured(1.,1,json!({"d25SameSeedLattice":false,"reason":reason}));
    if candidates.len()!=3{return reject("three actual constructions required");}
    let Some(realized)=d25_realizations(side,path,formal,maximum,b)?else{return reject("unbound K02/E01 realization")};
    for (candidate_index,candidate) in candidates.iter().enumerate(){
        b.charge(1,0)?;
        let Some(bindings)=candidate["bindings"].as_array().filter(|v|v.len()==3)else{return reject("three actual role bindings required")};
        let identities=[bindings[0]["identity"].as_str(),bindings[1]["identity"].as_str(),bindings[2]["identity"].as_str()];
        if identities.iter().any(|v|v.is_none_or(|id|id.is_empty()||id.len()>1024))||
            identities[0]==identities[1]||identities[0]==identities[2]||identities[1]==identities[2]{
            return reject("distinct actual concept bindings required");
        }
        let seed=&candidate["seed"];
        if seed.is_null(){return reject("actual construction seed absent");}
        if candidate["index"].as_u64()!=Some(candidate_index as u64)||bindings.iter().enumerate().any(|(slot,binding)|
                binding["selection"]["requested"]["kind"]!="fixed"||binding["slot"].as_u64()!=Some(slot as u64)||
                binding["identity"]!=candidates[0]["bindings"][slot]["identity"]){
            return reject("changed factor, slot, or non-fixed selection across the population");
        }
        let Some(rows)=candidate["integrationEvidence"]["counterfactuals"].as_array().filter(|v|v.len()==8)
            else{return reject("complete native intervention roster absent")};
        for(mask,row)in rows.iter().enumerate(){
            let memory=b.limits.memory_bytes;
            let seed_bytes=crate::native_program::value_bytes(seed,memory,0)?.saturating_add(
                crate::native_program::value_bytes(&row["seed"],memory,0)?);
            b.charge(seed_bytes.div_ceil(16).saturating_add(32),0)?;
            let receipt=match &row["receipt"]{
                Value::String(value)=>!value.is_empty(),
                Value::Object(value)=>!value.is_empty(),
                _=>false,
            };
            if row["mask"].as_u64()!=Some(mask as u64)||&row["seed"]!=seed||!receipt{
                return reject("wrong mask, changed seed, or missing actual construction receipt");
            }
            let Some(active)=row["active"].as_array()else{return reject("actual active roles missing")};
            let mut selected=active.iter();
            for (index,identity) in identities.iter().enumerate(){
                if mask&(1<<index)!=0&&selected.next().and_then(Value::as_str)!=*identity {
                    return reject("mask does not select exactly the intended native roles");
                }
            }
            if selected.next().is_some(){return reject("extra active roles outside the intervention");}
            let native=&row["native"];
            let resolved=row["state"]=="constructed"&&!native.is_null()&&row["subsetValidation"]["valid"]==true;
            let infeasible=&row["infeasibilityEvidence"];
            let witnessed=infeasible["feasible"]==false&&infeasible["deficiency"]["roles"].as_array().zip(
                infeasible["deficiency"]["targets"].as_array()).is_some_and(|(roles,targets)|roles.len()>targets.len());
            if mask!=7&&!resolved&&!witnessed{return reject("required proper-subset construction remains unobserved");}
            if mask==7{
                let bytes=crate::native_program::value_bytes(native,memory,0)?.saturating_add(
                    crate::native_program::value_bytes(&candidate["native"],memory,0)?);
                b.charge(bytes.div_ceil(16).saturating_add(1),0)?;
                if !resolved||native!=&candidate["native"]{return reject("full-mask state is not the selected native construction");}
            }
        }
        let mut carrier=Vec::new();
        for probe in probes{
            let Some(slot)=bindings.iter().position(|binding|binding["identity"]==probe["identity"])else{
                return reject("actual triad differs from the frozen local identities");
            };
            let removed=&rows[7usize^(1usize<<slot)];
            // A typed infeasibility may remain evidence for other masks.
            // It is not a measured outline, phase or hierarchy change.
            if removed["state"]!="constructed"||removed["subsetValidation"]["valid"]!=true{return Ok(None);}
            let Some(full)=d25_projection(&candidate["native"],probe,maximum,b)?else{return Ok(None)};
            let Some(partial)=d25_projection(&removed["native"],probe,maximum,b)?else{return Ok(None)};
            if !d25_changed(&full,&partial,positive(&probe["minimumChange"])?,b)?{
                return reject("removal left its shared formal projection unchanged or incomparable");
            }
            carrier.push(full);
        }
        for earlier in &carriers{
            let mut different=false;
            for k in 0..3{
                different|=d25_changed(&carrier[k],&earlier[k],positive(&probes[k]["minimumChange"])?,b)?;
            }
            if !different{return reject("repeated shared native carrier with superficial-only variation");}
        }
        carriers.push(carrier);
    }
    measured(0.,39,json!({"d25SameSeedLattice":true,"actualCandidates":3,"observedRows":24,
        "d25FormalRemovals":9,"d25DistinctNativeCarriers":carriers.len(),"d25PngBindings":realized,"objectiveArtisticProof":false}))
}
fn points(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let maximum=count(&spec["maximumElements"])?;let a=list(actual)?;let t=list(truth)?;
    if a.len()>maximum||t.len()>maximum{return Err("E_RESOURCE_EXHAUSTED: independent geometric samples".into());}
    let dimension=count(&spec["dimensions"])?;if dimension>4{return Err("E_TYPE: independent point dimension".into());}
    let scale=positive(&spec["scale"])?;
    for values in [a,t]{for point in values{if list(point)?.len()!=dimension{return Err("E_TYPE: independent point coordinates".into());}for x in list(point)?{number(x)?;}}}
    if a.is_empty()||t.is_empty(){return Ok(None);}
    let mut total=0.;let mut largest=0f64;
    for(left,right)in [(a,t),(t,a)]{for p in left{let mut closest=f64::INFINITY;for q in right{b.charge((dimension*4+1)as u64,0)?;
        let mut d=0.;for axis in 0..dimension{let x=(number(&p[axis])?-number(&q[axis])?)/scale;d+=x*x;}closest=closest.min(d.sqrt());}
        largest=largest.max(closest);total+=closest;}}
    measured(total/(a.len()+t.len())as f64,a.len()+t.len(),json!({"symmetricNearestSampleDistance":true,"maximumSampleDistance":largest,
        "scale":scale,"continuousSurfaceProof":false,"hiddenSurfaceCompleteness":false}))
}
fn protected(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let actual_frames=list(actual)?;let truth_frames=list(&truth["frames"])?;let masks=list(&truth["editableMasks"])?;
    let maximum=count(&spec["maximumElements"])?;
    // Existing byte-RGBA instruments keep their exact previous meaning. A
    // high-precision instrument must explicitly freeze the decoded sample
    // domain. No implicit downconversion or alpha premultiplication is legal.
    let format=match spec.get("sampleFormat"){None=> "rgba8",Some(v)=>v.as_str().ok_or("E_TYPE: independent sample format")?};
    let (ceiling,depth)=match format{"rgba8"=>(255.,8),"rgba16"|"rgba16-expanded"=>(65535.,16),_=>return Err("E_TYPE: frozen independent RGBA sample format".into())};
    if actual_frames.len()!=truth_frames.len()||masks.len()!=truth_frames.len(){return measured(1.,1,json!({"frameCountMismatch":true}));}
    let mut compared=0usize;let mut errors=0usize;let mut all=0usize;
    for((a,t),mask)in actual_frames.iter().zip(truth_frames).zip(masks){
        b.charge(1,0)?;
        if a["width"]!=t["width"]||a["height"]!=t["height"]||a["duration"]!=t["duration"]{return measured(1.,1,json!({"extentOrExactClockChanged":true}));}
        // 16-bit observations must attest the actual independent decoder's
        // bit depth, not merely contain numeric values within 16-bit range.
        if depth==16&&(a["bitDepth"].as_u64()!=Some(16)||t["bitDepth"].as_u64()!=Some(16)){return Ok(None);}
        if format=="rgba16-expanded"&&[a,t].iter().any(|frame|frame["sampleFormat"]!="rgba16-expanded"||!matches!(frame["decodedSourceBitDepth"].as_u64(),Some(8|16))){return Ok(None);}
        if depth==8&&[a,t].iter().any(|frame|frame.get("bitDepth").is_some_and(|v|v.as_u64()!=Some(8))){return Ok(None);}
        if spec.get("requireColorAuthority").is_some_and(|v|v.as_bool()!=Some(true)&&v.as_bool()!=Some(false)){return Err("E_TYPE: frozen color-authority policy".into());}
        if spec["requireColorAuthority"]==true||format=="rgba16-expanded"{
            let(Some(ac),Some(tc))=(a.get("colorAuthority"),t.get("colorAuthority"))else{return Ok(None)};
            if ac.is_null()||tc.is_null(){return Ok(None);}
            let mut extent=0;
            if !equal(ac,tc,&mut extent,maximum,0,b)?{return measured(1.,1,json!({"colorAuthorityChanged":true}));}
        }
        let width=count(&t["width"])?;let height=count(&t["height"])?;
        let pixels=width.checked_mul(height).ok_or("E_LIMIT: independent pixel extent")?;
        all=all.checked_add(pixels).filter(|n|*n<=maximum).ok_or("E_RESOURCE_EXHAUSTED: independent protected pixels")?;
        let channels=pixels.checked_mul(4).ok_or("E_LIMIT: independent pixel channels")?;
        let av=values(&a["rgba"],channels,b)?;let tv=values(&t["rgba"],channels,b)?;let mv=values(mask,pixels,b)?;
        if av.len()!=channels||tv.len()!=channels||mv.len()!=pixels{return Err("E_TYPE: complete independently decoded RGBA/mask extent".into());}
        for pixel in 0..pixels{b.charge(10,0)?;
            if mv[pixel]!=0.&&mv[pixel]!=1.{return Err("E_TYPE: exact independently protected edit mask".into());}
            if av[pixel*4..pixel*4+4].iter().chain(&tv[pixel*4..pixel*4+4]).any(|v|*v<0.||*v>ceiling||v.fract()!=0.){return Err("E_TYPE: actual integer RGBA channels in frozen domain".into());}
            if format=="rgba16-expanded"{for(frame,values)in [(a,&av),(t,&tv)]{if frame["decodedSourceBitDepth"]==8&&values[pixel*4..pixel*4+4].iter().any(|v|*v%257.!=0.){return Err("E_TYPE: eight-bit samples must be losslessly expanded into the frozen common code domain".into());}}}
            if mv[pixel]==0.{compared+=1;if av[pixel*4..pixel*4+4]!=tv[pixel*4..pixel*4+4]{errors+=1;}}
        }
    }
    measured(if compared==0{0.}else{errors as f64/compared as f64},compared,json!({"protectedPixels":compared,"changedProtectedPixels":errors,"sampledFrames":actual_frames.len(),"sampleFormat":format,"transparentRgbCompared":true}))
}
fn waveform(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let maximum=count(&spec["maximumElements"])?;let a=values(actual,maximum,b)?;let t=values(truth,maximum,b)?;
    if a.is_empty()||t.is_empty(){return Ok(None);}
    let lag=usize::try_from(spec["maximumLag"].as_u64().ok_or("E_TYPE: frozen acoustic alignment bound")?)?;
    if lag>=a.len().min(t.len())||lag>maximum{return Err("E_RANGE: acoustic alignment exceeds actual samples".into());}
    let minimum=count(&spec["minimumOverlap"])?;let scale=positive(&spec["scale"])?;
    let mut best:Option<(f64,i64,usize)>=None;
    for shift in -(lag as i64)..=lag as i64{
        b.branch()?;let a_start=if shift>0{shift as usize}else{0};let t_start=if shift<0{(-shift)as usize}else{0};
        let n=(a.len()-a_start).min(t.len()-t_start);if n<minimum{continue;}
        let mut error=0.;for index in 0..n{b.charge(5,0)?;let difference=(a[a_start+index]-t[t_start+index])/scale;error+=difference*difference;}
        let rms=(error/n as f64).sqrt();
        if best.as_ref().is_none_or(|(old,old_shift,_)|rms<*old||rms==*old&&(shift.abs(),shift)<(old_shift.abs(),*old_shift)){best=Some((rms,shift,n));}
    }
    let Some((loss,shift,n))=best else{return Ok(None)};
    measured(loss,n,json!({"sampleLag":shift,"comparedSamples":n,"actualSamples":a.len(),"truthSamples":t.len(),
        "alignmentBound":lag,"waveformOnly":true,"speakerOrMusicalQualityEstablished":false}))
}
fn spectrum(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let maximum=count(&spec["maximumElements"])?;let a=values(actual,maximum,b)?;let t=values(truth,maximum,b)?;
    let n=count(&spec["windowSamples"])?;let bins=list(&spec["bins"])?;
    if n>maximum||bins.len()>count(&spec["maximumChecks"])?{return Err("E_RESOURCE_EXHAUSTED: independent spectral window".into());}
    if a.len()<n||t.len()<n||bins.is_empty(){return Ok(None);}
    let floor=positive(&spec["magnitudeFloor"])?;let mut sum=0.;
    for bin in bins{let k=usize::try_from(bin.as_u64().ok_or("E_TYPE: frozen frequency bin")?)?;if k>n/2{return Err("E_RANGE: frequency bin beyond actual Nyquist grid".into());}
        let mut magnitude=[0.;2];
        for (side,values)in [&a,&t].into_iter().enumerate(){let(mut re,mut im)=(0.,0.);for(index,value)in values[..n].iter().enumerate(){
            b.charge(16,0)?;let phase=2.*std::f64::consts::PI*k as f64*index as f64/n as f64;
            let window=if n==1{1.}else{0.5-0.5*(2.*std::f64::consts::PI*index as f64/(n-1)as f64).cos()};
            re+=value*window*phase.cos();im-=value*window*phase.sin();}magnitude[side]=re.hypot(im)/n as f64;}
        sum+=((magnitude[0]+floor).ln()-(magnitude[1]+floor).ln()).abs();
    }
    measured(sum/bins.len()as f64,bins.len(),json!({"window":"hann","windowSamples":n,"frequencyBins":bins,"spectralOnly":true}))
}
fn equal(left:&Value,right:&Value,extent:&mut usize,maximum:usize,depth:u32,b:&mut Budget<'_>)->Result<bool>{
    b.charge(1,0)?;*extent=extent.checked_add(1).filter(|n|*n<=maximum).ok_or("E_RESOURCE_EXHAUSTED: exact comparison extent")?;
    if depth>b.limits.depth.min(128){return Err("E_RESOURCE_EXHAUSTED: exact comparison nesting".into());}
    match (left,right){
        (Value::Array(a),Value::Array(t))=>{if a.len()!=t.len(){return Ok(false);}for(a,t)in a.iter().zip(t){if !equal(a,t,extent,maximum,depth+1,b)?{return Ok(false);}}Ok(true)},
        (Value::Object(a),Value::Object(t))=>{if a.len()!=t.len(){return Ok(false);}for(k,a)in a{
            b.charge(k.len()as u64+1,0)?;let Some(t)=t.get(k)else{return Ok(false)};if !equal(a,t,extent,maximum,depth+1,b)?{return Ok(false);}}Ok(true)},
        (Value::String(a),Value::String(t))=>{b.charge(a.len().min(t.len())as u64+1,0)?;Ok(a==t)},
        _=>Ok(left==right),
    }
}
fn assertions(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let checks=list(&spec["checks"])?;if checks.is_empty(){return Err("E_EVIDENCE: independent exact checks cannot be empty".into());}if checks.len()>count(&spec["maximumChecks"])?{return Err("E_RESOURCE_EXHAUSTED: independent exact checks".into());}
    let mut failed=Vec::new();let mut unknown=Vec::new();
    for(index,check)in checks.iter().enumerate(){b.branch()?;
        let a=pointer(actual,&check["actual"])?;
        let operands=["truth","literal","otherActual"].iter().filter(|name|check.get(**name).is_some()).count();
        if operands!=1{return Err("E_TYPE: independent assertion needs exactly one comparison operand".into());}
        let expected=if check.get("truth").is_some(){pointer(truth,&check["truth"])?}
            else if check.get("otherActual").is_some(){pointer(actual,&check["otherActual"])?}else{check.get("literal")};
        let(Some(a),Some(t))=(a,expected)else{unknown.push(index);continue};
        let mut extent=0;let maximum=count(&spec["maximumElements"])?;
        let valid=match operative::field(check,"relation")?{
            "equal"=>equal(a,t,&mut extent,maximum,0,b)?,"different"=>!equal(a,t,&mut extent,maximum,0,b)?,
            "less-or-equal"=>number(a)?<=number(t)?,"greater-or-equal"=>number(a)?>=number(t)?,
            "member"=>{let mut found=false;for t in list(t)?{if equal(a,t,&mut extent,maximum,0,b)?{found=true;break;}}found},
            "exact-set"=>{let result=sets(a,t,spec,b)?;result.is_some_and(|r|r.loss==0.)},
            _=>return Err("E_TYPE: independently fixed exact relation".into()),
        };if !valid{failed.push(index);}
    }
    if !unknown.is_empty(){return Ok(None);}
    measured(if checks.is_empty(){0.}else{failed.len()as f64/checks.len()as f64},checks.len(),json!({"failedChecks":failed,"checked":checks.len()}))
}
// Independently evaluate actual numeric fields rather than trusting a
// candidate's reported error, projected coordinate or contact success flag.
fn component_actual_path(path:&Value)->Result<()> {
    let path=path.as_str().ok_or("E_TYPE: independent actual operand")?;
    if path.starts_with("/native_state/steps/"){
        if path.split('/').nth(4)!=Some("result"){return Err("E_EVIDENCE: actual executed native result required".into());}
    }else if !(path.starts_with("/conventional/")||path.starts_with("/independentVisual/")){
        return Err("E_EVIDENCE: independent operand cannot select expected or request state".into());
    }
    Ok(())
}
fn vec3(value:&Value)->Result<[f64;3]>{
    let row=list(value)?;if row.len()!=3{return Err("E_TYPE: independent three-dimensional sample".into());}
    Ok([number(&row[0])?,number(&row[1])?,number(&row[2])?])
}
fn sub3(a:[f64;3],b:[f64;3])->[f64;3]{[a[0]-b[0],a[1]-b[1],a[2]-b[2]]}
fn dot3(a:[f64;3],b:[f64;3])->f64{a[0]*b[0]+a[1]*b[1]+a[2]*b[2]}
fn cross3(a:[f64;3],b:[f64;3])->[f64;3]{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn segment_triangle(origin:&Value,target:&Value,triangle:&Value)->Result<Option<f64>>{
    // Bounded, independent geometric witness, not a proof of complete scene
    // visibility. Near-degenerate and grazing intersections are unknown.
    let origin=vec3(origin)?;let target=vec3(target)?;let vertices=list(triangle)?;
    if vertices.len()!=3{return Err("E_TYPE: actual independent occluder triangle".into());}
    let a=vec3(&vertices[0])?;let e1=sub3(vec3(&vertices[1])?,a);let e2=sub3(vec3(&vertices[2])?,a);
    let direction=sub3(target,origin);let p=cross3(direction,e2);let det=dot3(e1,p);
    let normal=cross3(e1,e2);let norm=dot3(normal,normal).sqrt();let length=dot3(direction,direction).sqrt();
    if !norm.is_finite()||!length.is_finite()||norm<=0.||length<=0.{return Ok(None);}
    let epsilon=1e-10;
    if det.abs()<=epsilon*norm*length{
        // A truly parallel disjoint segment does not intersect. Coplanar
        // or numerically ambiguous observations cannot certify visibility.
        let d0=dot3(sub3(origin,a),normal)/norm;
        let d1=dot3(sub3(target,a),normal)/norm;
        return Ok(if d0.abs()>epsilon*length&&d1.abs()>epsilon*length&&d0.signum()==d1.signum(){Some(0.)}else{None});
    }
    let from=sub3(origin,a);let q=cross3(from,e1);
    let u=dot3(from,p)/det;let v=dot3(direction,q)/det;let t=dot3(e2,q)/det;
    if ![u,v,t].iter().all(|x|x.is_finite()){return Ok(None);}
    if u< -epsilon||v< -epsilon||u+v>1.+epsilon||t< -epsilon||t>1.+epsilon{return Ok(Some(0.));}
    if u<=epsilon||v<=epsilon||u+v>=1.-epsilon||t<=epsilon||t>=1.-epsilon{return Ok(None);}
    Ok(Some(1.))
}
fn numeric_components(side:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let components=list(&spec["actualComponents"])?;
    let maximum=count(&spec["maximumElements"])?;
    if components.is_empty()||components.len()>maximum.min(count(&spec["maximumChecks"])?){
        return Err("E_RESOURCE_EXHAUSTED: exact independent component allocation".into());
    }
    let mut out=Vec::<f64>::new();
    for component in components{b.branch()?;
        let operation=operative::field(component,"operation")?;
        let arity=match operation{"values"|"count"=>1,"difference"|"distance"|"ratio"=>2,"perspective-x"=>4,"perspective-normalized-x"|"segment-triangle"=>3,
            _=>return Err("E_TYPE: independent actual component operation".into())};
        let paths=list(&component["pointers"])?;if paths.len()!=arity{return Err("E_TYPE: exact independent component operands".into());}
        let mut operands=Vec::with_capacity(arity);
        for path in paths{component_actual_path(path)?;let Some(value)=pointer(side,path)?else{return Ok(None)};
            if value.is_null(){return Ok(None);}operands.push(value);}
        if operation=="values"{flatten(operands[0],&mut out,maximum,0,b)?;continue;}
        let value=match operation{
            "count"=>list(operands[0])?.len()as f64,
            "difference"=>number(operands[0])?-number(operands[1])?,
            "ratio"=>{let denominator=number(operands[1])?;if denominator==0.{return Ok(None);}number(operands[0])?/denominator},
            "distance"=>{let left=values(operands[0],4,b)?;let right=values(operands[1],4,b)?;
                if left.is_empty()||left.len()!=right.len(){return Ok(None);}
                left.iter().zip(right).map(|(a,b)|(a-b).powi(2)).sum::<f64>().sqrt()},
            "perspective-x"|"perspective-normalized-x"=>{let depth=number(operands[2])?;if depth<=0.{return Ok(None);}
                number(operands[0])?*number(operands[1])?/depth+if arity==4{number(operands[3])?}else{0.}},
            "segment-triangle"=>{let Some(value)=segment_triangle(operands[0],operands[1],operands[2])?else{return Ok(None)};value},
            _=>unreachable!()};
        if !value.is_finite(){return Ok(None);}
        b.charge(64,0)?;if out.len()>=maximum{return Err("E_RESOURCE_EXHAUSTED: independent numeric component result".into());}out.push(value);
    }
    Ok(Some(json!(out)))
}
// Observe parent-collected kernel measurements, not producer declarations or
// a copied resourceLimitsSatisfied Boolean. The independently held truth binds
// the precise library, experiment and policy before any feedback.
fn process_observation(actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    if spec["kind"]!="exact"||spec["actual"]!="/native_state/processObservation"||spec["truth"]!="/processObservation"{
        return Err("E_TYPE: exact parent process observation and frozen allocation required".into());
    }
    let sha=|v:&Value| v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)));
    if !sha(&truth["experiment"])||!sha(&truth["librarySha256"]){return Err("E_EVIDENCE: independently frozen process identity".into());}
    let Some(policy)=truth["policy"].as_object()else{return Err("E_TYPE: independent process policy".into())};
    let names=["maximumAddressSpaceBytes","maximumRssBytes","maximumCpuNanoseconds","maximumWallNanoseconds","maximumRecordBytes","maximumWork","maximumOutputBytes"];
    if policy.len()!=names.len()+1||names.iter().any(|key|!policy.get(*key).and_then(Value::as_u64).is_some_and(|n|n>0&&n<=i64::MAX as u64))||truth["policy"]["requireCpuDispatch"].as_bool().is_none(){
        return Err("E_TYPE: complete positive frozen process resource policy".into());
    }
    if actual["schema"]!="asterion.independent-process-observation/1"||actual["experiment"]!=truth["experiment"]||actual["librarySha256"]!=truth["librarySha256"]||actual["policy"]!=truth["policy"]{
        return measured(1.,1,json!({"frozenProcessIdentityMismatch":true}));
    }
    let (Some(rss),Some(cpu),Some(wall),Some(cpu_calls),Some(accelerator_calls))=(actual["peakRssBytes"].as_u64(),actual["cpuNanoseconds"].as_u64(),actual["wallNanoseconds"].as_u64(),actual["dispatch"]["successfulCpuCalls"].as_u64(),actual["dispatch"]["successfulAcceleratorCalls"].as_u64())else{return Ok(None)};
    let isolated=&actual["kernelConfinement"];
    let status=&isolated["parentObservedStatus"];
    let limits=&isolated["parentObservedLimits"];
    let filter=&isolated["filter"];
    let Some(rules)=filter["rules"].as_array()else{return Ok(None)};
    if rules.len()>count(&spec["maximumElements"])?{return Err("E_RESOURCE_EXHAUSTED: independent confinement rule extent".into());}
    let mut installed=BTreeSet::new();
    for rule in rules{b.charge(1,0)?;let Some(name)=rule.as_str()else{return Ok(None)};if !installed.insert(name){return Err("E_EVIDENCE: duplicated confinement rule".into());}}
    let required=["socket","socketpair","connect","bind","listen","accept","accept4","sendto","sendmsg","sendmmsg","recvfrom","recvmsg","recvmmsg","execve","execveat","setns","unshare","io_uring_setup","io_uring_enter","io_uring_register","pidfd_getfd","bpf","clone","clone3"];
    let memory=truth["policy"]["maximumAddressSpaceBytes"].as_u64().unwrap();
    let cpu_max=truth["policy"]["maximumCpuNanoseconds"].as_u64().unwrap();
    let seconds=cpu_max.div_ceil(1_000_000_000);
    let confinement=isolated["pid"].as_u64().is_some_and(|n|n>0)&&isolated["experiment"]==truth["experiment"]
        &&status.is_object()&&status==&filter["status"]&&status["Seccomp"]==2&&status["NoNewPrivs"]==1&&status["Threads"]==1
        &&status["Seccomp_filters"].as_u64().is_some_and(|n|n>0)
        &&limits==&isolated["limits"]&&limits["addressSpace"]==json!([memory,memory])&&limits["cpuSeconds"]==json!([seconds,seconds])
        &&filter["socketProbeErrnos"]==json!({"1":1,"2":1,"10":1})&&required.iter().all(|name|installed.contains(name));
    let resources=rss>0&&rss<=truth["policy"]["maximumRssBytes"].as_u64().unwrap()&&cpu<=cpu_max&&wall>0&&wall<=truth["policy"]["maximumWallNanoseconds"].as_u64().unwrap();
    let dispatch=!truth["policy"]["requireCpuDispatch"].as_bool().unwrap()||(cpu_calls>0&&accelerator_calls==0);
    let success=actual["exitCode"].as_i64()==Some(0);
    b.charge(4,0)?;
    measured(if confinement&&resources&&dispatch&&success{0.}else{1.},4,json!({
        "kernelConfinementVerified":confinement,"resourceBoundsVerified":resources,"requiredDispatchVerified":dispatch,"successfulExit":success,
        "peakRssBytes":rss,"cpuNanoseconds":cpu,"wallNanoseconds":wall,"successfulCpuCalls":cpu_calls,"successfulAcceleratorCalls":accelerator_calls
    }))
}

fn observation(side:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    let Some(actual)=pointer(side,&spec["actual"])?else{return Ok(None)};
    let Some(truth)=pointer(truth,&spec["truth"])?else{return Ok(None)};
    if actual.is_null()||truth.is_null(){return Ok(None);}
    if spec.get("actualComponents").is_some(){
        if spec["measure"]!="numeric"||spec["actual"]!=""{return Err("E_TYPE: independent numeric component policy".into());}
        let Some(projected)=numeric_components(side,spec,b)?else{return Ok(None)};
        return numeric(&projected,truth,spec,b);
    }
    match operative::field(spec,"measure")?{
        "numeric"=>numeric(actual,truth,spec,b),"sequence-edits"=>sequence(actual,truth,spec,b),"canonical-set"=>sets(actual,truth,spec,b),
        "d25-intervention-lattice"=>d25_intervention_lattice(side,actual,truth,spec,b),
        "point-samples"=>points(actual,truth,spec,b),"protected-rgba"=>protected(actual,truth,spec,b),"waveform"=>waveform(actual,truth,spec,b),
        "spectral-window"=>spectrum(actual,truth,spec,b),"acoustic-decay"=>audio::decay(actual,truth,spec,b),
        "acoustic-arrivals"=>audio::arrivals(actual,truth,spec,b),
        "voice-periodicity"=>audio::pitch(actual,truth,spec,b),"voice-recognition-edits"=>voice_recognition(side,actual,truth,spec,b),
        "stem-additivity"=>audio::stem_sum(actual,truth,spec,b),"assertions"=>assertions(actual,truth,spec,b),
        "selective-text-edits"=>writing::selected_text(actual,truth,spec,b),
        "writing-commitments"=>writing::commitments(actual,truth,spec,b),
        "writing-global-consistency"=>writing::global_consistency(actual,truth,spec,b),
        "kinematic-constraints"=>structure::kinematics(side,actual,truth,spec,b),
        "musical-motif-structure"=>structure::motifs(side,actual,truth,spec,b),
        "recognition-instance-relations"=>recognition::measure(side,actual,truth,spec,b),
        "owner-review"=>owner_review::measure(actual,truth,spec,b),
        "process-observation"=>process_observation(actual,truth,spec,b),
        _=>Err("E_UNSUPPORTED: independent measurement algorithm".into()),
    }
}
pub fn measure(spec:&Value,request:&Value,b:&mut Budget<'_>)->Result<Value>{
    if spec["schema"]!="asterion.independent-measurement/1"||spec["metric"]!=request["metric"]||request["evidence"].is_null()||request["independent_group"].is_null(){
        return Err("E_EVIDENCE: exact independent metric/evidence/group scope".into());
    }
    if workspace(spec)?>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: independent measurement scratch".into());}
    let scope=operative::field(spec,"observationScope")?;if scope.is_empty()||scope.len()>1024{return Err("E_TYPE: bounded stated independent observation scope".into());}
    let metric=operative::field(spec,"metric")?;if metric.is_empty()||metric.len()>1024{return Err("E_TYPE: bounded independent metric identity".into());}
    let candidate=observation(&request["candidate"],&request["truth"],spec,b)?;
    let mut result=json!({"metric":request["metric"],"evidence":request["evidence"],"independent_group":request["independent_group"],
        "stratum":request["stratum"],"source_role":"independent-frozen-truth-and-actual-observations","observationScope":scope,
        "measurement":spec["measure"],"releaseAcceptance":false,"continuousOrUnobservedClaims":false});
    if spec["kind"]=="exact"{
        result["kind"]=json!("exact");let tolerance=number(&spec["maximumLoss"])?;if tolerance<0.{return Err("E_RANGE: independent exact tolerance".into());}
        if matches!(spec["measure"].as_str(),Some("canonical-set"|"protected-rgba"|"assertions"|"owner-review"|"selective-text-edits"|"writing-commitments"|"writing-global-consistency"|"process-observation"))&&tolerance!=0.{
            return Err("E_RANGE: required exact observations cannot admit a failed invariant".into());
        }
        if let Some(value)=candidate{
            let verdict=match value.interval{
                Some([_,upper])if upper<=tolerance=>"true",
                Some([lower,_])if lower>tolerance=>"false",
                Some(_)=>"unknown",
                None=>if value.loss<=tolerance{"true"}else{"false"},
            };
            result["verdict"]=json!(verdict);result["loss"]=json!(value.loss);
            if let Some(bounds)=value.interval{result["lossBounds"]=json!(bounds);}
            if verdict=="unknown"{result["reason"]=json!("observed-uncertainty-crosses-independent-acceptance-boundary");}
            result["samples"]=json!(value.count);result["measurementDetail"]=value.detail;
        }else{result["verdict"]=json!("unknown");result["reason"]=json!("required-actual-observation-missing-or-empty");}
    }else if spec["kind"]=="empirical"{
        let baseline=observation(&request["baseline"],&request["truth"],spec,b)?;
        let(Some(candidate),Some(baseline))=(candidate,baseline)else{return Err("E_UNAVAILABLE: paired independent measurement lacks actual observations".into())};
        let scale=positive(&spec["lossNormalization"])?;
        let baseline_loss=baseline.interval.map_or(baseline.loss,|bounds|bounds[0]);
        let candidate_loss=candidate.interval.map_or(candidate.loss,|bounds|bounds[1]);
        result["kind"]=json!("empirical");result["baseline_loss"]=json!((baseline_loss/scale).min(1.));result["candidate_loss"]=json!((candidate_loss/scale).min(1.));
        if let Some(bounds)=baseline.interval{result["baselineLossBounds"]=json!(bounds);}
        if let Some(bounds)=candidate.interval{result["candidateLossBounds"]=json!(bounds);}
        if baseline.interval.is_some()||candidate.interval.is_some(){result["uncertaintyPolicy"]=json!("candidate-upper-versus-baseline-lower");}
        result["baselineRawLoss"]=json!(baseline.loss);result["candidateRawLoss"]=json!(candidate.loss);
        result["baselineSamples"]=json!(baseline.count);result["candidateSamples"]=json!(candidate.count);
        result["baselineDetail"]=baseline.detail;result["candidateDetail"]=candidate.detail;
    }else{return Err("E_TYPE: exact or empirical independent instrument".into());}
    b.output(&result)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn policy(method:&str)->Value{json!({"schema":"asterion.independent-measurement/1","metric":"actual-measurement","measure":method,
        "kind":"exact","actual":"/decoded","truth":"/expected","maximumElements":128,"maximumChecks":16,
        "maximumLoss":0.,"observationScope":"independently decoded observations only","scale":1.})}
    fn request(actual:Value,truth:Value)->Value{json!({"metric":"actual-measurement","evidence":"independent-source","independent_group":"heldout-family", "stratum":"actual-format",
        "candidate":{"decoded":actual,"complete":true,"quality":1.},"truth":{"expected":truth}})}
    fn observed(spec:&Value,input:&Value)->Result<Value>{let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&cancel);measure(spec,input,&mut b)}
    #[test]fn absent_observation_does_not_inherit_candidate_success()->Result<()>{
        let mut spec=policy("numeric");spec["aggregation"]=json!("maximum");
        let mut input=request(Value::Null,json!([1.]));input["candidate"]=json!({"complete":true,"quality":1.});
        let result=observed(&spec,&input)?;assert_eq!(result["verdict"],"unknown");assert_eq!(result["releaseAcceptance"],false);Ok(())
    }
    #[test]fn d25_native_factor_lattice_rejects_seed_role_and_full_state_substitution()->Result<()>{
        // Independently authored counterexamples: no claim of actual artistry.
        let mut spec=policy("d25-intervention-lattice");
        spec["actual"]=json!("/native_state/steps/produce/result/population");
        spec["maximumChecks"]=json!(39);spec["d25Reference"]=json!("masks");
        spec["d25Formal"]=json!({
            "botanical":{"identity":"botanical","path":"/form/outline","minimumChange":0.1},
            "celestial":{"identity":"celestial","path":"/form/phases","minimumChange":0.1},
            "ceremonial":{"identity":"ceremonial","path":"/form/progression","minimumChange":0.1},
            "pngRoles":["realization-a","realization-b","realization-c"]});
        let bindings=["celestial","botanical","ceremonial"];
        let make=|i:usize|{
            let seed=json!({"seed":"frozen-study","candidate":i,"repair":0});
            let rows=(0usize..8).map(|mask|{
                let active:Vec<_>=bindings.iter().enumerate().filter(|(index,_)|mask&(1<<*index)!=0)
                    .map(|(_,role)|*role).collect();
                let native=json!({"panel":i,"form":{"outline":[i+1, mask&2],"phases":[2,mask&1],"progression":[4,mask&4]}});
                json!({"mask":mask,"active":active,"seed":seed,"native":native,"state":"constructed",
                    "subsetValidation":{"valid":true},"receipt":"fixture-invocation"})
            }).collect::<Vec<_>>();
            let fixed:Vec<_>=bindings.iter().enumerate().map(|(slot,id)|json!({"slot":slot,"identity":id,"selection":{"requested":{"kind":"fixed"}}})).collect();
            json!({"index":i,"seed":seed,"bindings":fixed,"native":rows[7]["native"],"integrationEvidence":{"counterfactuals":rows}})
        };
        let mut input=request(Value::Null,json!([0,1,2,3,4,5,6,7]));
        let mut outputs=Vec::new();
        for (i,key) in ["realization-a","realization-b","realization-c"].iter().enumerate(){
            let digest=format!("{:02x}",i+1).repeat(32);
            input["candidate"]["conventional"][*key]=json!({"identity":key,"mediaType":"image/png","size":20,"sha256":digest});
            outputs.push(json!({"index":i,"production":{"namespace":"drawing","revision":"r1","invocation":{"id":i},
                "artifacts":[{"mime":"image/png","sha256":digest,"size":20}]}}));
        }
        input["candidate"]["native_state"]=json!({"files":{"designer":{"profile":"K02","namespace":"designer","revision":"r0"},
            "drawing":{"profile":"E01","namespace":"drawing","revision":"r1"}},"steps":{"produce":{
            "observation":{"actualNativeDispatch":true,"nativeRequestMethod":"derivativeInvoke","nativeOperation":"methodology.produce",
                "sourceNamespace":"designer","sourceRevision":"r0"},
            "result":{"state":"constructed-native-population","receiverModified":false,"population":[make(0),make(1),make(2)],"outputs":outputs}}}});
        let measured=observed(&spec,&input)?;
        assert_eq!(measured["verdict"],"true");assert_eq!(measured["measurementDetail"]["d25FormalRemovals"],9);
        let mut carriers=spec.clone();carriers["d25Reference"]=json!("carriers");
        let mut number=input.clone();number["truth"]["expected"]=json!([3]);
        assert_eq!(observed(&carriers,&number)?["verdict"],"true");
        let mut same=input.clone();
        let repeated=&mut same["candidate"]["native_state"]["steps"]["produce"]["result"]["population"][2];
        *repeated=make(0);repeated["index"]=json!(2);
        assert_eq!(observed(&spec,&same)?["verdict"],"false");
        let mut unbound=input.clone();
        unbound["candidate"]["conventional"]["realization-b"]["sha256"]=json!("fe".repeat(32));
        assert_eq!(observed(&spec,&unbound)?["verdict"],"false");
        for (pair,path,value) in [
            (0,"/integrationEvidence/counterfactuals/3/seed",json!("different-seed")),
            (1,"/integrationEvidence/counterfactuals/4/active",json!(["botanical"])),
            (2,"/integrationEvidence/counterfactuals/7/native/panel",json!(99)),
            (0,"/integrationEvidence/counterfactuals/0/receipt",Value::Null),
            (0,"/integrationEvidence/counterfactuals/5/native/form/outline",json!([1,2])),
        ]{
            let mut corrupted=input.clone();
            *corrupted["candidate"]["native_state"]["steps"]["produce"]["result"]["population"][pair]
                .pointer_mut(path).ok_or("authored D25 fixture path")?=value;
            assert_eq!(observed(&spec,&corrupted)?["verdict"],"false");
        }
        Ok(())
    }
    #[test]fn speech_edits_require_the_exact_audio_and_a_separate_pinned_recognizer()->Result<()>{
        let mut spec=policy("voice-recognition-edits");
        spec["voiceRecognitionDomain"]=json!("text");spec["tokenization"]=json!("whitespace-words");
        spec["recognizerNamespace"]=json!("independent-recognizer");spec["recognizerRevision"]=json!("held-out-revision");
        let sha="a".repeat(64);
        let actual=json!({"state":"unambiguous-observation","transcript":{"language":"en","text":"three voices heard"},
            "source":{"sha256":sha},"recognizer":{"namespace":"independent-recognizer","revision":"held-out-revision"}});
        let truth=json!({"producerNamespace":"production","audioSha256":sha,"language":"en","text":"two voices heard"});
        let mut input=request(actual,truth);
        let result=observed(&spec,&input)?;
        assert_eq!(result["measurementDetail"]["edits"],1);
        input["candidate"]["decoded"]["state"]=json!("ambiguous");
        assert_eq!(observed(&spec,&input)?["verdict"],"unknown");
        input["truth"]["expected"]["producerNamespace"]=json!("independent-recognizer");
        assert!(observed(&spec,&input).is_err());
        Ok(())
    }
    #[test]fn protected_text_islands_use_an_independent_literal_alignment()->Result<()>{
        let truth=json!({"originalText":"A\u{301}|X|雪|Y|end","editableSpans":[{"start":3,"end":4},{"start":7,"end":8}]});
        let policy=policy("selective-text-edits");
        let retained=observed(&policy,&request(json!("A\u{301}|new|雪|also new|end"),truth.clone()))?;
        assert_eq!(retained["verdict"],"true");
        assert_eq!(retained["measurementDetail"]["producerEditMapUsed"],false);
        assert_eq!(observed(&policy,&request(json!("A\u{301}|new|月|also new|end"),truth.clone()))?["verdict"],"false");
        assert_eq!(observed(&policy,&request(json!("Á|new|雪|also new|end"),truth))?["verdict"],"false");
        Ok(())
    }
    #[test]fn writing_commitments_link_an_independent_semantic_read_to_literal_export()->Result<()>{
        use sha2::{Digest,Sha256};
        let text="Mira thought the road was open.";
        let sha=format!("{:x}",Sha256::digest(text.as_bytes()));
        let belief=json!({"kind":"belief","observer":"mira","entity":"road","property":"open","value":true,"time":10,"polarity":"positive"});
        let world=json!({"kind":"state","entity":"road","property":"open","value":true,"time":10,"polarity":"positive"});
        let mut policy=policy("writing-commitments");
        policy["semanticObserverNamespace"]=json!("separate-parser");policy["semanticObserverRevision"]=json!("held-out");
        policy["semanticObserverMechanism"]=json!("reading");
        let actual=json!({"text":text,"observer":{"namespace":"separate-parser","revision":"held-out","mechanism":"reading","receipt":"fixture",
            "result":{"status":"one-supported-reading","literalSha256":sha,"interpretation":{"complete":true,
                "readings":[{"supportedInterpretation":true,"check":{"compatible":true,"completeLiteralCoverage":true},
                    "reading":{"clauses":[{"commitment":"asserted","speaker":null,"claims":[belief.clone()]}]}}]}}}});
        let truth=json!({"producerNamespace":"writing","requiredCommitments":[{"claim":belief,"commitment":"asserted","speaker":null}],
            "forbiddenCommitments":[{"claim":world,"commitment":"asserted","speaker":null}]});
        let result=observed(&policy,&request(actual.clone(),truth.clone()))?;
        assert_eq!(result["verdict"],"true");
        let mut changed=actual;
        changed["text"]=json!("Same receipt on different text");
        assert!(observed(&policy,&request(changed,truth)).is_err());
        Ok(())
    }
    #[test]fn canonical_false_attributions_are_measured_against_actual_truth()->Result<()>{
        let result=observed(&policy("canonical-set"),&request(json!(["CH000001","CH000003"]),json!(["CH000001","CH000002"])))?;
        assert_eq!(result["verdict"],"false");assert_eq!(result["measurementDetail"]["falseAttributions"],1);assert_eq!(result["measurementDetail"]["missedIdentifiers"],1);Ok(())
    }
    #[test]fn unicode_alignment_counts_edits_without_ascii_replacement()->Result<()>{
        let mut spec=policy("sequence-edits");spec["tokenization"]=json!("unicode-scalars");
        let result=observed(&spec,&request(json!("声é"),json!("声e\u{301}")))?;
        assert_eq!(result["measurementDetail"]["edits"],2);assert_eq!(result["verdict"],"false");Ok(())
    }
    #[test]fn exact_decoded_protected_pixels_are_not_candidate_metadata()->Result<()>{
        let frame=|pixel:Value|json!({"width":1,"height":1,"duration":[1,24],"rgba":{"nativeBytes":pixel}});
        let actual=json!([frame(json!([4,5,7,255]))]);let truth=json!({"frames":[frame(json!([4,5,6,255]))],"editableMasks":[[0]]});
        let result=observed(&policy("protected-rgba"),&request(actual,truth))?;
        assert_eq!(result["verdict"],"false");assert_eq!(result["measurementDetail"]["changedProtectedPixels"],1);
        let empty=request(json!([frame(json!([4,5,7,255]))]),json!({"frames":[frame(json!([4,5,6,255]))],"editableMasks":[[1]]}));
        assert_eq!(observed(&policy("protected-rgba"),&empty)?["verdict"],"unknown");Ok(())
    }
    #[test]fn rgba16_exact_protection_includes_hidden_rgb_and_source_profile()->Result<()>{
        let mut spec=policy("protected-rgba");spec["sampleFormat"]=json!("rgba16");spec["requireColorAuthority"]=json!(true);
        let frame=|pixel:Value|json!({"width":1,"height":1,"duration":null,"bitDepth":16,"rgba":pixel,
            "colorAuthority":{"kind":"icc","sha256":"independently-decoded-profile"}});
        let truth=json!({"frames":[frame(json!([32768,65534,42,0]))],"editableMasks":[[0]]});
        let exact=request(json!([frame(json!([32768,65534,42,0]))]),truth.clone());
        assert_eq!(observed(&spec,&exact)?["verdict"],"true");
        let changed=request(json!([frame(json!([32769,65534,42,0]))]),truth.clone());
        assert_eq!(observed(&spec,&changed)?["verdict"],"false");
        let mut missing=exact.clone();missing["candidate"]["decoded"][0].as_object_mut().unwrap().remove("bitDepth");
        assert_eq!(observed(&spec,&missing)?["verdict"],"unknown");
        let mut wrong_profile=exact;wrong_profile["candidate"]["decoded"][0]["colorAuthority"]["sha256"]=json!("other-profile");
        assert_eq!(observed(&spec,&wrong_profile)?["verdict"],"false");
        Ok(())
    }
    #[test]fn empirical_losses_require_both_actual_sides()->Result<()>{
        let mut spec=policy("numeric");spec["kind"]=json!("empirical");spec["aggregation"]=json!("rmse");spec["lossNormalization"]=json!(2.);
        let mut input=request(json!([1.,2.]),json!([1.,1.]));assert!(observed(&spec,&input).is_err());
        input["baseline"]=json!({"decoded":[3.,3.]});let result=observed(&spec,&input)?;
        assert_eq!(result["baseline_loss"],1.);assert!(result["candidate_loss"].as_f64().unwrap()<1.);assert_eq!(result["stratum"],"actual-format");Ok(())
    }
    #[test]fn cancellation_and_allocation_exhaustion_cannot_return_a_score()->Result<()>{
        let mut spec=policy("sequence-edits");spec["tokenization"]=json!("literal-tokens");spec["maximumElements"]=json!(1);
        assert!(observed(&spec,&request(json!(["a","b"]),json!(["a"]))).is_err());
        let cancel=AtomicBool::new(true);let mut b=Budget::new(operative::Limits::default(),&cancel);
        assert!(measure(&policy("canonical-set"),&request(json!(["SE0001"]),json!(["SE0001"])),&mut b).is_err());Ok(())
    }
}

#[cfg(test)]
mod process_metric_tests {
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn process_bounds_and_dispatch_cannot_be_substituted_by_a_success_flag()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&cancel);
        let policy=json!({"maximumAddressSpaceBytes":1073741824u64,"maximumRssBytes":1024,"maximumCpuNanoseconds":1000000000u64,"maximumWallNanoseconds":2000000000u64,"maximumRecordBytes":1024,"maximumWork":1000,"maximumOutputBytes":1024,"requireCpuDispatch":true});
        let truth=json!({"experiment":"a".repeat(64),"librarySha256":"b".repeat(64),"policy":policy});
        let status=json!({"Seccomp":2,"NoNewPrivs":1,"Threads":1,"Seccomp_filters":1});
        let limits=json!({"addressSpace":[1073741824u64,1073741824u64],"cpuSeconds":[1,1]});
        let mut actual=json!({"schema":"asterion.independent-process-observation/1","experiment":truth["experiment"],"librarySha256":truth["librarySha256"],"policy":truth["policy"],
            "kernelConfinement":{"pid":42,"experiment":truth["experiment"],"parentObservedStatus":status,"parentObservedLimits":limits,"limits":limits,
            "filter":{"status":status,"socketProbeErrnos":{"1":1,"2":1,"10":1},"rules":["socket","socketpair","connect","bind","listen","accept","accept4","sendto","sendmsg","sendmmsg","recvfrom","recvmsg","recvmmsg","execve","execveat","setns","unshare","io_uring_setup","io_uring_enter","io_uring_register","pidfd_getfd","bpf","clone","clone3"]}},
            "exitCode":0,"peakRssBytes":1024,"cpuNanoseconds":1000,"wallNanoseconds":2000,"dispatch":{"successfulCpuCalls":1,"successfulAcceleratorCalls":0},"resourceLimitsSatisfied":true});
        let spec=json!({"kind":"exact","actual":"/native_state/processObservation","truth":"/processObservation","maximumElements":64});
        assert_eq!(process_observation(&actual,&truth,&spec,&mut b)?.unwrap().loss,0.);
        actual["peakRssBytes"]=json!(1025);
        assert_eq!(process_observation(&actual,&truth,&spec,&mut b)?.unwrap().loss,1.);
        actual["peakRssBytes"]=json!(1024);
        actual["dispatch"]["successfulAcceleratorCalls"]=json!(1);
        assert_eq!(process_observation(&actual,&truth,&spec,&mut b)?.unwrap().loss,1.);
        actual["dispatch"]["successfulAcceleratorCalls"]=json!(0);
        actual["kernelConfinement"]["parentObservedStatus"]["Seccomp"]=json!(0);
        assert_eq!(process_observation(&actual,&truth,&spec,&mut b)?.unwrap().loss,1.);
        Ok(())
    }
}
