//! Scope-preserving composition of two actually realized E06 takes.
//! This is an edit operator, not a pronunciation generator or identity fit.
//! The provider supplies the exact pinned waveform and native phonetic state.
use super::{amount,number,size,Signal};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::BTreeSet;
use std::sync::atomic::AtomicBool;

fn list(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: actual vocal edit sequence".into())}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_TYPE: actual vocal edit identity".into())}
fn same_except(a:&Value,b:&Value,ignored:&[&str])->bool{
    a.as_object().zip(b.as_object()).is_some_and(|(a,b)|
        a.keys().filter(|k|!ignored.contains(&k.as_str())).count()==b.keys().filter(|k|!ignored.contains(&k.as_str())).count()&&
        a.iter().filter(|(k,_)|!ignored.contains(&k.as_str())).all(|(k,v)|b.get(k)==Some(v)))
}
struct Partition<'a>{before:Vec<&'a Value>,selected:Vec<&'a Value>,after:Vec<&'a Value>,literal:BTreeSet<usize>}
fn partition<'a>(performance:&'a Value,start:usize,end:usize,samples:usize,max_units:usize,literal_length:usize,
                 b:&mut Budget,c:&AtomicBool)->Result<Partition<'a>>{
    let units=list(&performance["units"])?;
    if units.len()>max_units{return Err("E_BUDGET: complete phonetic edit topology".into());}
    b.reserve(amount(units.len(),3*std::mem::size_of::<&Value>())?)?;
    let mut result=Partition{before:Vec::new(),after:Vec::new(),selected:Vec::new(),literal:BTreeSet::new()};
    let mut previous=0;
    for unit in units{
        b.charge(12,c)?;
        let a=size(&unit["startSample"])?;let z=size(&unit["endSample"])?;
        let span=list(&unit["literalSpan"])?;
        if a<previous||a>=z||z>samples||span.len()!=2{return Err("E_SCOPE: ordered complete native phone and literal anchors".into());}
        previous=z;
        if z<=start{result.before.push(unit);}else if a>=end{result.after.push(unit);}
        else if a<start||z>end{return Err("E_SCOPE: edit boundaries cannot split a retained phone".into());}
        else {
            let from=size(&span[0])?;let to=size(&span[1])?;
            if from>=to||to>literal_length{return Err("E_SCOPE: selected unit loses its literal text anchors".into());}
            for p in from..to{b.charge(1,c)?;if result.literal.insert(p){b.reserve(64)?;}}
            result.selected.push(unit);
        }
    }
    if result.selected.first().is_none_or(|u|u["startSample"]!=start)||result.selected.last().is_none_or(|u|u["endSample"]!=end){
        return Err("E_SCOPE: one nonempty complete phonetic window in both base and candidate".into());
    }
    for unit in result.before.iter().chain(&result.after){
        let span=list(&unit["literalSpan"])?;
        let a=size(&span[0])?;let z=size(&span[1])?;
        if a>=z||z>literal_length||result.literal.range(a..z).next().is_some(){
            return Err("E_SCOPE: selected text anchors overlap an unselected native phone".into());
        }
    }
    Ok(result)
}
fn tick(value:&Value,rate:usize)->Result<usize>{
    let (a,d)=if let Some(v)=value.as_u64(){(v as u128,1)}else{
        (value["numerator"].as_u64().ok_or("E_TYPE: exact numerator of changed note clock")? as u128,
        value["denominator"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: exact denominator of changed note clock")? as u128)};
    let scaled=a.checked_mul(rate as u128).ok_or("E_LIMIT: score sample clock")?;
    if scaled%d!=0{return Err("E_SCOPE: changed note cannot resolve exactly to native samples".into());}
    Ok(usize::try_from(scaled/d)?)
}
fn check_score(base:&Value,candidate:&Value,expression:bool,rate:usize,start:usize,end:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if base==candidate{return Ok(false);}
    if !expression||!same_except(base,candidate,&["notes"]){return Err("E_SCOPE: edit would change score authority".into());}
    let a=list(&base["notes"])?;let z=list(&candidate["notes"])?;
    if a.len()!=z.len(){return Err("E_SCOPE: edit would change score membership".into());}
    for (x,y) in a.iter().zip(z){
        b.charge(20,c)?;
        if x==y{continue;}
        if !same_except(x,y,&["effort","dynamics","register","pitch_control"]){
            return Err("E_SCOPE: scoped expression edit would change immutable note score anchors".into());}
        let first=tick(&x["start"],rate)?;
        let last=first.checked_add(tick(&x["duration"],rate)?).ok_or("E_LIMIT: changed note extent")?;
        if first<start||last>end||first>=last{return Err("E_SCOPE: changed note is not wholly within selected phonetic window".into());}
    }
    Ok(true)
}
fn hold(points:&[(usize,Value)],time:usize,field:&str)->Result<Value>{
    let index=points.partition_point(|(sample,_)|*sample<=time);
    if index==0{return Ok(points[0].1.clone());}
    let (a,left)=&points[index-1];
    if field=="register"||index>=points.len()||*a==time{return Ok(left.clone());}
    let (z,right)=&points[index];
    let alpha=(time-*a)as f64/(*z-*a)as f64;
    let x=number(left)?;let y=number(right)?;
    Ok(json!(x*(1.-alpha)+y*alpha))
}
fn track(performance:&Value,field:&str,samples:usize,max:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<(usize,Value)>>{
    let raw=list(&performance[field])?;
    if raw.is_empty()||raw.len()>max{return Err("E_BUDGET: complete vocal contour track scope".into());}
    b.reserve(amount(raw.len(),192)?)?;
    let mut points=Vec::with_capacity(raw.len());
    let field_key=if field=="pitch"{"valueHz"}else{"value"};
    for point in raw{
        b.charge(5,c)?;
        let sample=size(&point["sample"])?;let value=&point[field_key];
        if sample>=samples||points.last().is_some_and(|(previous,_)|*previous>=sample){return Err("E_SCOPE: exact ordered native control track".into());}
        if field=="register"{let label=text(value)?;b.reserve(label.len()as u64)?;b.charge(label.len()as u64,c)?;}else{
            let value=number(value)?;
            if (field=="pitch"&&value<=0.)||(field!="pitch"&&!(0. ..=1.).contains(&value)){return Err("E_RANGE: native edit contour domain".into());}
        }
        points.push((sample,value.clone()));
    }
    Ok(points)
}
fn compose_track(a:&[(usize,Value)],z:&[(usize,Value)],field:&str,start:usize,end:usize,samples:usize,
    b:&mut Budget,c:&AtomicBool)->Result<(Value,bool)>{
    let mut change=false;
    let mut grid=BTreeSet::new();
    for at in [start,end-1].into_iter().chain(a.iter().chain(z).map(|p|p.0).filter(|at|(start..end).contains(at))){
        b.charge(5,c)?;if grid.insert(at){b.reserve(64)?;}
    }
    for time in grid{
        b.charge(12,c)?;
        let x=hold(a,time,field)?;let y=hold(z,time,field)?;
        if field=="register"{change|=x!=y;}else{
            let left=number(&x)?;let right=number(&y)?;
            change|=(left-right).abs()>1e-8*left.abs().max(right.abs()).max(1.);
        }
    }
    b.reserve(4096)?;
    let mut output=Vec::new();
    let mut emit=|sample,value|{
        let value_bytes=crate::native_program::value_bytes(&value,b.max_bytes,0)?;
        b.reserve(2048u64.checked_add(value_bytes.checked_mul(2).ok_or("E_LIMIT: vocal trajectory value")?).ok_or("E_LIMIT: vocal trajectory row")?)?;
        b.charge(value_bytes/32+1,c)?;
        output.push(if field=="pitch"{json!({"sample":sample,"valueHz":value})}else{json!({"sample":sample,"value":value})});
        Ok::<(),Box<dyn std::error::Error>>(())
    };
    for (at,value) in a.iter().filter(|(at,_)|*at<start){emit(*at,value.clone())?;}
    if start>0&&a.binary_search_by_key(&(start-1),|p|p.0).is_err(){emit(start-1,hold(a,start-1,field)?)?;}
    if z.binary_search_by_key(&start,|p|p.0).is_err(){emit(start,hold(z,start,field)?)?;}
    for (at,value) in z.iter().filter(|(at,_)|(start..end).contains(at)){emit(*at,value.clone())?;}
    if z.binary_search_by_key(&(end-1),|p|p.0).is_err()&&end-1!=start{emit(end-1,hold(z,end-1,field)?)?;}
    if end<samples&&a.binary_search_by_key(&end,|p|p.0).is_err(){emit(end,hold(a,end,field)?)?;}
    for (at,value) in a.iter().filter(|(at,_)|*at>=end){emit(*at,value.clone())?;}
    Ok((Value::Array(output),change))
}

fn digest_outside(signal:&Signal,start:usize,end:usize,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut h=Sha256::new();
    h.update(b"asterion:E06-unselected-f64-samples/1");
    for n in [signal.channels,signal.samples,start,end]{h.update((n as u64).to_le_bytes());}
    for channel in 0..signal.channels{
        for sample in (0..start).chain(end..signal.samples){
            b.charge(2,c)?;
            h.update(signal.value(channel,sample).to_bits().to_le_bytes());
        }
    }
    Ok(format!("{:x}",h.finalize()))
}

pub(super) fn splice(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mode=text(&inputs["correctionKind"])?;
    let expression=match mode{"pronunciation"|"timing"=>false,"expression"=>true,_=>return Err("E_SCOPE: typed pronunciation, timing or expression vocal edit".into())};
    let waveform=&inputs["signal"];let incoming=&inputs["candidateSignal"];
    let mut signal=Signal::read(waveform,b,c)?;
    let rate=size(&inputs["sampleRate"])?;let samples=signal.samples;
    let start=size(&inputs["startSample"])?;let end=size(&inputs["endSample"])?;
    let fade=size(&program["edgeFadeSamples"])?;let span=end.checked_sub(start).ok_or("E_SCOPE: ordered edit interval")?;
    let maximum_delta=number(&program["maximumBoundaryRmsDelta"])?;
    let minimum_delta=number(&program["minimumInteriorRmsChange"])?;
    if rate==0||incoming["shape"]!=waveform["shape"]||end>samples||fade<2||
        span<=fade.checked_mul(2).ok_or("E_LIMIT: vocal fade extent")?||span>size(&program["maximumEditSamples"])?||
        maximum_delta<=0.||maximum_delta>2.||minimum_delta<=0.||minimum_delta>=2.{
        return Err("E_SCOPE: matching waveform channels/clock and admitted nonempty edit interior".into());
    }
    let replacements=list(&incoming["values"])?;
    if replacements.len()!=signal.values.len(){return Err("E_TYPE: actual candidate waveform extent".into());}
    let base=&inputs["base"];let candidate=&inputs["candidate"];
    let perf=&base["performance"];let revised=&candidate["performance"];
    if base["transcript"]!=candidate["transcript"]||base["identityOwner"]!=candidate["identityOwner"]||
        base["pronunciation"]["language"]!=candidate["pronunciation"]["language"]||perf["mode"]!=revised["mode"]||
        size(&perf["sampleRate"])?!=rate||size(&revised["sampleRate"])?!=rate||size(&perf["sampleCount"])?!=samples||size(&revised["sampleCount"])?!=samples{
        return Err("E_SCOPE: same exact utterance, dialect, attributed owner and native production clock".into());
    }
    let protected_score=check_score(&base["score"],&candidate["score"],expression,rate,start,end,b,c)?;
    let text=text(&base["transcript"])?;
    b.charge(text.len()as u64,c)?;let literal_length=text.chars().count();
    let a=partition(perf,start,end,samples,size(&program["maximumUnits"])?,literal_length,b,c)?;
    let z=partition(revised,start,end,samples,size(&program["maximumUnits"])?,literal_length,b,c)?;
    let same_units=|x:&[&Value],y:&[&Value]|x.len()==y.len()&&x.iter().zip(y).all(|(p,q)|same_except(p,q,&["phonologicalUnit"]));
    if a.literal!=z.literal||!same_units(&a.before,&z.before)||!same_units(&a.after,&z.after){
        return Err("E_SCOPE: phonetic edit changed unselected semantic anchors or selected a different literal substring".into());
    }
    if expression&&!same_units(&a.selected,&z.selected){
        return Err("E_SCOPE: expression cannot change the selected text-to-phoneme bindings".into());
    }
    let same_phones=a.selected.len()==z.selected.len()&&a.selected.iter().zip(&z.selected).all(|(p,q)|
        ["phone","symbol","features","language"].into_iter().all(|field|p[field]==q[field]));
    if mode=="pronunciation"&&same_phones{return Err("E_SCOPE: pronunciation correction must actually select a different reading".into());}
    if mode=="timing"{
        // Keep vocabulary, order, literal support, timbre owner and score
        // fixed. Only an internal shared phone boundary may move.
        if !same_phones||a.selected.len()<2{return Err("E_SCOPE: timing edit needs the same adjacent phones".into());}
        let mut shifted=false;
        for (i,(old,new)) in a.selected.iter().zip(&z.selected).enumerate(){
            b.charge(8,c)?;
            if !same_except(old,new,&["startSample","endSample"]){
                return Err("E_SCOPE: timing edit changed a protected phonetic binding".into());
            }
            if i>0&&old["startSample"]!=new["startSample"]{
                if a.selected[i-1]["endSample"]!=old["startSample"]||z.selected[i-1]["endSample"]!=new["startSample"]{
                    return Err("E_SCOPE: timing edit may not insert or remove a gap".into());
                }
                shifted=true;
            }else if i>0&&a.selected[i-1]["endSample"]!=z.selected[i-1]["endSample"]{
                return Err("E_SCOPE: timing edit must preserve unselected gaps".into());
            }
        }
        if !shifted{return Err("E_SCOPE: timing correction did not change a shared boundary".into());}
    }
    let max_track=size(&program["maximumControlPoints"])?;
    let mut performance=serde_json::Map::new();let mut controls_changed=false;
    for field in ["pitch","voicing","effort","register"]{
        let scratch=b.live_bytes;
        let original=track(perf,field,samples,max_track,b,c)?;
        let selected=track(revised,field,samples,max_track,b,c)?;
        let (output,changed)=compose_track(&original,&selected,field,start,end,samples,b,c)?;
        controls_changed|=changed;
        drop(original);drop(selected);
        let output_bytes=crate::native_program::value_bytes(&output,b.max_bytes,0)?;
        let accounted=b.live_bytes-scratch;
        if accounted<output_bytes{return Err("E_INTEGRITY: vocal track reservation below retained trajectory".into());}
        b.release(accounted-output_bytes);
        performance.insert(field.into(),output);
    }
    if expression&&!controls_changed&&!protected_score{
        return Err("E_SCOPE: expression edit must supply actually changed selected prosody or musical controls".into());
    }
    let before_digest=digest_outside(&signal,start,end,b,c)?;
    let mut boundary_energy=0.0;let mut interior_energy=0.0;
    for ch in 0..signal.channels{
        for i in start..end{
            b.charge(16,c)?;
            let index=ch*samples+i;
            let source=signal.values[index];let nominee=number(&replacements[index])?;
            if source.abs()>1.||nominee.abs()>1.{return Err("E_RANGE: vocal mix requires signed-unit native samples".into());}
            let distance=(i-start).min(end-1-i);
            let delta=nominee-source;
            if distance<fade{
                boundary_energy+=delta*delta;
                if distance!=0{let t=distance as f64/fade as f64;let w=t*t*(3.-2.*t);signal.values[index]=source*(1.-w)+nominee*w;}
            }else{
                interior_energy+=delta*delta;
                signal.values[index]=nominee;
            }
        }
    }
    let rms_boundary=(boundary_energy/(signal.channels as f64*2.*fade as f64)).sqrt();
    let rms_interior=(interior_energy/(signal.channels as f64*(span-2*fade)as f64)).sqrt();
    if rms_boundary>maximum_delta||rms_interior<minimum_delta{
        return Err("E_EVIDENCE: selected vocal candidate is not an audible compatible local replacement".into());
    }
    let after_digest=digest_outside(&signal,start,end,b,c)?;
    if before_digest!=after_digest{return Err("E_INTEGRITY: edited vocal result changed protected unselected PCM".into());}
    let total_units=a.before.len()+z.selected.len()+a.after.len();
    let unit_extent=crate::native_program::value_bytes(&perf["units"],b.max_bytes,0)?.checked_add(
        crate::native_program::value_bytes(&revised["units"],b.max_bytes,0)?).ok_or("E_LIMIT: vocal edit semantic output")?;
    b.reserve(unit_extent.checked_mul(4).and_then(|n|n.checked_add((total_units as u64).checked_mul(1536)?))
        .ok_or("E_LIMIT: vocal retained phonology and trajectory")?)?;
    let units=a.before.iter().chain(&z.selected).chain(&a.after).map(|u|(**u).clone()).collect::<Vec<_>>();
    let pronunciation_units=units.iter().map(|u|json!({"phone":u["phone"],"start":u["literalSpan"][0],"end":u["literalSpan"][1],
        "stress":u["stress"],"boundary":u["boundary"],"language":u["language"]})).collect::<Vec<_>>();
    let result_score=if protected_score{&candidate["score"]}else{&base["score"]};
    let result_pronunciation=json!({"language":base["pronunciation"]["language"],"units":pronunciation_units,"scope":"spliced-authorized-phonetic-units"});
    performance.insert("units".into(),json!(units));
    performance.insert("sampleCount".into(),json!(samples));
    performance.insert("sampleRate".into(),json!(rate));
    performance.insert("mode".into(),perf["mode"].clone());
    performance.insert("clock".into(),json!({"sampleRate":rate,"sampleCount":samples,"timeUnit":"s"}));
    performance.insert("pronunciation".into(),result_pronunciation.clone());
    let output=signal.output(b)?;signal.release(b);
    Ok(json!({"signal":output,"sampleRate":rate,"performance":performance,"pronunciation":result_pronunciation,"score":result_score,
        "measurement":{"kind":mode,"exactScope":{"startSample":start,"endSample":end,"edgeFadeSamples":fade},
            "nativeClockPreserved":true,"literalTranscriptPreserved":true,"attributedOwnerRetained":true,"speakerParametersReestimated":false,
            "unselectedNativeSampleSha256":after_digest,"exactUnselectedSamplePreservation":true,"comparedUnselectedSamples":signal.channels*(samples-span),
            "selectedInteriorRmsChange":rms_interior,"boundaryRawRmsDifference":rms_boundary,"selectedExpressionScoreFieldsChanged":protected_score,
            "intelligibilityAcceptance":"independent-measurement-required","identityAcceptance":"independent-listening-required"}}))
}

#[cfg(test)]
mod future_acceptance{
    use super::*;
    fn policy()->Value{json!({"maximumEditSamples":40,"edgeFadeSamples":3,"maximumUnits":20,"maximumControlPoints":24,
        "maximumBoundaryRmsDelta":0.5,"minimumInteriorRmsChange":0.01})}
    fn units(center:usize)->Value{
        Value::Array([(1,0,10),(center,10,30),(3,30,40)].into_iter().enumerate().map(|(i,(phone,a,z))|
            json!({"startSample":a,"endSample":z,"literalSpan":[i,i+1],"symbol":format!("phone{phone}"),"phone":phone,
                "phonologicalUnit":i,"features":{"class":"fixture"},"language":"qaa","stress":0.,"boundary":"syllable"})).collect())
    }
    fn take(center:usize)->Value{
        json!({"transcript":"abc","score":{"kind":"speech","notes":[]},"pronunciation":{"language":"qaa"},
            "identityOwner":{"namespace":"fixture","revision":"exact","operation":"character.voice"},
            "performance":{"sampleCount":40,"sampleRate":1000,"units":units(center),"mode":"speech",
                "pitch":[{"sample":0,"valueHz":180.}],"voicing":[{"sample":0,"value":1.}],
                "effort":[{"sample":0,"value":0.25}],"register":[{"sample":0,"value":"modal"}]}})
    }
    fn input()->Value{
        let signal=vec![0.1;80];
        let incoming=vec![0.2;80];
        json!({"signal":{"shape":[1,2,40],"values":signal},"candidateSignal":{"shape":[1,2,40],"values":incoming},
            "sampleRate":1000,"startSample":10,"endSample":30,"correctionKind":"pronunciation","base":take(2),"candidate":take(4)})
    }
    #[test]
    fn phonetic_replacement_is_audible_and_preserves_every_unselected_native_sample_per_channel(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let fixture=input();
        let out=splice(&policy(),&fixture,&mut b,&c).unwrap();
        assert_eq!(out["performance"]["units"][1]["phone"],4);
        for channel in 0..2{
            for i in (0..10).chain(30..40){
                let at=channel*40+i;
                assert_eq!(out["signal"]["values"][at],fixture["signal"]["values"][at]);
            }
            assert_eq!(out["signal"]["values"][channel*40+15],json!(0.2));
            assert_eq!(out["signal"]["values"][channel*40+10],json!(0.1));
            assert_eq!(out["signal"]["values"][channel*40+29],json!(0.1));
        }
        assert_eq!(out["measurement"]["comparedUnselectedSamples"],40);
        assert!(out["measurement"]["unselectedNativeSampleSha256"].as_str().is_some_and(|s|s.len()==64));
    }
    #[test]
    fn expression_preserves_phone_identity_and_rejects_changes_without_operative_controls(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let mut fixture=input();
        fixture["correctionKind"]=json!("expression");
        fixture["candidate"]=take(2);
        assert!(splice(&policy(),&fixture,&mut b,&c).is_err());
        fixture["candidate"]["performance"]["effort"]=json!([{"sample":0,"value":0.25},{"sample":10,"value":0.8},{"sample":25,"value":0.45}]);
        let out=splice(&policy(),&fixture,&mut b,&c).unwrap();
        assert_eq!(out["performance"]["units"],units(2));
        let effort=out["performance"]["effort"].as_array().unwrap();
        assert_eq!(effort.iter().find(|p|p["sample"]==10).unwrap()["value"],json!(0.8));
        assert_eq!(effort.iter().find(|p|p["sample"]==30).unwrap()["value"],json!(0.25));
    }
    #[test]
    fn unauthorized_phone_cut_take_scope_or_unselected_phonology_never_returns_output(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let mut fixture=input();fixture["startSample"]=json!(11);
        assert!(splice(&policy(),&fixture,&mut b,&c).is_err());
        fixture=input();fixture["candidate"]["identityOwner"]["revision"]=json!("changed-owner");
        assert!(splice(&policy(),&fixture,&mut b,&c).is_err());
        fixture=input();fixture["candidate"]["performance"]["units"][2]["symbol"]=json!("changed-protected-phone");
        assert!(splice(&policy(),&fixture,&mut b,&c).is_err());
    }
}
