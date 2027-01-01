//! E08 private masked-source acquisition. Only physical pixels supervise
//! this phase; no semantic class, identity, depth or content rating is inferred.
use super::{json, exact, Budget, Result, Value};
use sha2::{Digest,Sha256};
use std::collections::BTreeSet;
use super::paired_visual_growth as paired;

pub(super) const STAGE:&str="recognition.masked-visual";
pub(super) const TRANSFER:&str="asterion.e08-masked-visual-transfer/1";
fn source(q:&Value)->&Value{&q["proposal"]["architecture"]["source"]}
pub(super) fn selected(q:&Value)->bool{
    q["profile"]=="E08"&&source(q)["purpose"]=="private-component-study"&&source(q)["task"]==STAGE
       &&source(q)["preparation"]=="verified-original-masked-visual/1"
}
fn sha(v:&Value)->Result<String>{Ok(format!("{:x}",Sha256::digest(serde_json::to_vec(v)?)))}
fn digest(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
fn crop(v:&Value)->Result<[u64;4]>{
    let [x,y,w,h]:[u64;4]=serde_json::from_value(v["rect"].clone())?;
    let [width,height]:[u64;2]=serde_json::from_value(v["orientedExtent"].clone())?;
    if w==0||h==0||width==0||height==0||x.checked_add(w).is_none_or(|n|n>width)||y.checked_add(h).is_none_or(|n|n>height){
        return Err("E_EVIDENCE: E08 original crop extent".into())
    }
    Ok([x,y,w,h])
}
fn tier(source:&Value)->Result<&str>{
    match source.get("recognitionCapacityTier"){
        None=>Ok("historic"),Some(v)=>match v.as_str(){Some(n @ ("wide"|"deep"|"massive"|"frontier"|"studio"))=>Ok(n),_=>Err("E_MODEL: exact paired E08 source tier".into())}
    }
}
fn raw_template(tier:&str)->Result<Value>{
    Ok(serde_json::from_str(match tier{
        "historic"=>include_str!("initial_visual_pretraining.json"),
        "wide"=>include_str!("initial_visual_pretraining_wide.json"),
        "deep"=>include_str!("initial_visual_pretraining_deep.json"),
        "massive"=>include_str!("initial_visual_pretraining_massive.json"),
        "frontier"=>include_str!("initial_visual_pretraining_frontier.json"),
        "studio"=>include_str!("initial_visual_pretraining_studio.json"),
        _=>return Err("E_MODEL: unknown paired E08 raw source".into())
    })?)
}
fn full_template(tier:&str)->Result<Option<Value>>{
    Ok(Some(serde_json::from_str(match tier{
        "historic"=>include_str!("initial_recognition_historic.json"),
        "wide"=>include_str!("initial_recognition_wide.json"),
        "deep"=>include_str!("initial_recognition_deep.json"),
        "massive"=>include_str!("initial_recognition_massive.json"),
        "frontier"=>include_str!("initial_recognition_frontier.json"),
        "studio"=>include_str!("initial_recognition_studio.json"),
        _=>return Err("E_MODEL: unknown paired E08 full source".into())
    })?))
}
/// A raw pretraining bank may initialize a full semantic source only when
/// every actual source pyramid parameter and complete fresh graph are the
/// same independently authored pair. The historical template keeps its old
/// transfer path, and later explicit architecture experiments use their own
/// existing native exact predecessor verifier.
fn admit_full_transfer(q:&Value,b:&mut Budget<'_>)->Result<()>{
    let t=tier(source(q))?;
    if t=="historic"&&source(q).get(paired::FIELD).is_none(){return Ok(())}
    let Some(template)=full_template(t)? else{return Ok(())};
    let template=paired::rebuilt_template(&template,source(q),b)?;
    let arch=&q["proposal"]["architecture"];let exact=&template["architecture"];
    if ["programs","parameters","boundaries","limits"].iter().any(|k|arch[*k]!=exact[*k])||
       ["ownedArchitecture","recognitionProfile","recognitionSupervision","acquisitionComponents","parameterNames","recognitionCapacityTier",paired::FIELD].iter().any(|k|source(q)[*k]!=exact["source"][*k])||
       q["proposal"]["acquisition"]["stages"]!=template["stages"]{
        return Err("E_MODEL: exact paired E08 full serving and semantic teaching topology".into())
    }
    Ok(())
}
pub(super) fn admit_fresh_full(q:&Value,b:&mut Budget<'_>)->Result<()>{
    if (tier(source(q))?!="historic"||source(q).get(paired::FIELD).is_some())&&source(q).get("nativeEvolution").is_none(){admit_full_transfer(q,b)?;}
    Ok(())
}
pub(super) fn admit(q:&Value,b:&mut Budget<'_>)->Result<()>{
    let arch=&q["proposal"]["architecture"];
    let template=paired::rebuilt_template(&raw_template(tier(source(q))?)?,source(q),b)?;
    let exact_arch=&template["architecture"];
    if !selected(q)||q["schema"]!="asterion.initial-native-acquisition/2"||
      ["programs","parameters","boundaries","limits"].iter().any(|k|arch[*k]!=exact_arch[*k])||
      source(q)["ownedArchitecture"]!=exact_arch["source"]["ownedArchitecture"]||
      source(q)["parameterNames"]!=exact_arch["source"]["parameterNames"]||
      q["proposal"]["acquisition"]["stages"]!=template["stages"]{
        return Err("E_MODEL: exact shared E08 masked visual operators and objective".into())
    }
    let samples=q["samples"].as_array().ok_or("E_EVIDENCE: E08 source pages")?;
    let roots=q["authority"]["originals"].as_array().filter(|v|v.len()==1).ok_or("E_EVIDENCE: one exact source per E08 batch")?;
    let windows=source(q)["visualWindows"].as_array().filter(|v|!v.is_empty()&&v.len()==samples.len()&&v.len()<=16)
        .ok_or("E_EVIDENCE: exact E08 crop roster")?;
    let mut ids=BTreeSet::new();
    for (row,sample) in windows.iter().zip(samples){
        exact(row,&["originalSha256","orientedExtent","rect","phase","pixelSha256"])?;
        crop(row)?;
        if row["originalSha256"]!=roots[0]||!digest(&row["pixelSha256"])||
            sample["evidence"]!=json!(roots)||sample["stage"]!="stage-0"||
            row["phase"].as_u64().is_none_or(|n|n>=4)||!ids.insert(sha(row)?){
            return Err("E_EVIDENCE: E08 source or crop roster changed".into())
        }
    }
    Ok(())
}
fn tensor(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
/// Host supplies the exact source crop as byte-valued RGB, not a reconstruction
/// target. The native optimizer sees only the deterministically corrupted
/// input and hidden RGB/contrast measurements derived here.
pub(super) fn project(q:&Value,sample:&mut Value,b:&mut Budget<'_>)->Result<()>{
    if !selected(q){return Ok(())}
    exact(sample,&["stage","evidence","fields"])?;
    let fields=&sample["fields"];exact(fields,&["originalRgb","window"])?;
    let window=fields["window"].as_u64().ok_or("E_EVIDENCE: E08 crop index")? as usize;
    let row=source(q)["visualWindows"].get(window).ok_or("E_EVIDENCE: E08 unapproved crop")?;
    if sample["evidence"]!=json!([row["originalSha256"]]){return Err("E_EVIDENCE: E08 crop original changed".into())}
    let rgb=&fields["originalRgb"];
    if rgb["shape"]!=json!([1,3,64,64])||rgb["dtype"]!="f32le"{return Err("E_SHAPE: E08 original RGB aperture".into())}
    let v=rgb["values"].as_array().filter(|v|v.len()==3*64*64).ok_or("E_SHAPE: E08 crop pixels")?;
    let bytes:Vec<u8>=v.iter().map(|x|x.as_u64().and_then(|n|u8::try_from(n).ok()).ok_or("E_EVIDENCE: actual RGB sample byte")).collect::<std::result::Result<_,_>>()?;
    if format!("{:x}",Sha256::digest(&bytes))!=row["pixelSha256"]{return Err("E_INTEGRITY: E08 crop pixels changed".into())}
    b.charge(64*64*10,0)?;
    const N:usize=64*64;const M:usize=32*32;
    let phase=row["phase"].as_u64().filter(|n|*n<4).ok_or("E_EVIDENCE: E08 mask phase")? as usize;
    // Alternating 8-pixel patches. Every phase withholds 25% of the lattice;
    // all four phases cover every pixel. Native target never enters input.
    let masked=|x:usize,y:usize|((x/8)+2*(y/8))%4==phase;
    let mut input=vec![0f32;3*N];
    for c in 0..3{for y in 0..64{for x in 0..64{
        let i=c*N+y*64+x;input[i]=if masked(x,y){0.0}else{bytes[i] as f32/127.5-1.0};
    }}}
    let lum=|x:usize,y:usize|{let i=y*64+x;(0.2126*bytes[i] as f32+0.7152*bytes[N+i] as f32+0.0722*bytes[2*N+i] as f32)/255.};
    let mut target=vec![0f32;5*M];let mut valid=vec![0f32;5*M];
    for y in 0..32{for x in 0..32{
        let (sx,sy)=(x*2,y*2);let i=y*32+x;
        for c in 0..3{
            let j=c*N+sy*64+sx;
            target[c*M+i]=(bytes[j] as f32+bytes[j+1] as f32+bytes[j+64] as f32+bytes[j+65] as f32)/(4.*255.);
        }
        target[3*M+i]=((lum(sx+1,sy)-lum(sx,sy)).abs()+(lum(sx+1,sy+1)-lum(sx,sy+1)).abs())*0.5;
        target[4*M+i]=((lum(sx,sy+1)-lum(sx,sy)).abs()+(lum(sx+1,sy+1)-lum(sx+1,sy)).abs())*0.5;
        if masked(sx,sy){for c in 0..5{valid[c*M+i]=1.;}}
    }}
    let projected=json!({"image":tensor(&[1,3,64,64],input),"target":tensor(&[1,5,32,32],target),"valid":tensor(&[1,5,32,32],valid)});
    let held=crate::native_program::value_bytes(&projected,b.limits.memory_bytes,0)?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: E08 masked pixels")?;
    sample["fields"]=projected;Ok(())
}
pub(super) fn target(q:&Value)->bool{
    q["profile"]=="E08"&&source(q)["purpose"]=="initial-owned-acquisition"&&
      source(q)["recognitionProfile"]["id"]=="visual-regions-64-v2"&&source(q)["recognitionSupervision"]=="observed-2d-regions/1"&&
      source(q).get("visualInitialization").is_some()
}
fn shared(n:&str)->bool{n.starts_with("parameter/stages.")||n.starts_with("parameter/projections.")||n.starts_with(paired::PREFIX)}
pub(super) fn transfer(old:&Value,new:&Value,pin:&Value,proof:&Value,
    before:&Value,after:&Value,b:&mut Budget<'_>)->Result<(Value,BTreeSet<String>,BTreeSet<String>)>{
    admit(old,b)?;
    if !target(new)||source(new)["visualInitialization"]!=*pin||tier(source(new))?!=tier(source(old))?||source(new)["ownedArchitecture"]!=source(old)["ownedArchitecture"]||source(new).get(paired::FIELD)!=source(old).get(paired::FIELD)||
       proof["phase"]!="private-component-acquisition"||proof["gradientMovement"]!=true{
        return Err("E_INCOMPATIBLE: E08 actual completed visual encoder initialization".into())
    }
    admit_full_transfer(new,b)?;
    let a=before.as_object().ok_or("E_MODEL: E08 raw bank")?;
    let z=after.as_object().ok_or("E_MODEL: E08 region bank")?;
    let transferred:BTreeSet<_>=z.keys().filter(|n|shared(n)).cloned().collect();
    let fresh:BTreeSet<_>=z.keys().filter(|n|!shared(n)).cloned().collect();
    let discarded:BTreeSet<_>=a.keys().filter(|n|!shared(n)).cloned().collect();
    if transferred.is_empty()||fresh.is_empty()||discarded!=BTreeSet::from(["parameter/masked_prediction.weight".into(),"parameter/masked_prediction.bias".into()])||
       transferred.iter().any(|k|a.get(k)!=z.get(k))||a.len()!=transferred.len()+discarded.len(){
        return Err("E_INCOMPATIBLE: E08 pyramid parameter descriptors changed".into())
    }
    Ok((json!({"schema":TRANSFER,"source":pin,"transferred":transferred,"fresh":fresh,"newLearnedParameters":fresh.len(),"qualityEvaluated":false}),fresh,discarded))
}
pub(super) fn check_transfer(record:&Value,q:&Value)->Result<BTreeSet<String>>{
    // The full signed proposal is independently admitted against its exact
    // authored pair in admit_fresh_full and during the original transfer.
    tier(source(q))?;
    paired::validate_record_roster(&q["proposal"]["architecture"])?;
    exact(record,&["schema","source","transferred","fresh","newLearnedParameters","qualityEvaluated"])?;
    let bank=q["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: E08 bank")?;
    let inherited:BTreeSet<_>=bank.keys().filter(|n|shared(n)).cloned().collect();
    let fresh:BTreeSet<_>=bank.keys().filter(|n|!shared(n)).cloned().collect();
    if !target(q)||record["schema"]!=TRANSFER||record["source"]!=source(q)["visualInitialization"]||record["qualityEvaluated"]!=false||
       inherited.is_empty()||fresh.is_empty()||record["transferred"]!=json!(inherited)||record["fresh"]!=json!(fresh)||record["newLearnedParameters"]!=json!(fresh.len()){
        return Err("E_INTEGRITY: E08 actual transferred visual parameter roster".into())
    }
    Ok(fresh)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn actual_direct_large_pairs_share_exact_usable_pyramid_slots()->Result<()>{
        let stop=AtomicBool::new(false);
        for (t,expected) in [("wide",31_524_485u64),("deep",126_061_829),("massive",592_527_365),("frontier",596_922_885),("studio",607911685)]{
            let raw=raw_template(t)?;let full=full_template(t)?.unwrap();
            // Each independently authored pair is an independent structural
            // admission, not five consecutive graphs in the default tiny
            // query grant. Size this test grant against the actual complete
            // source descriptors, without increasing production limits.
            let wire=serde_json::to_vec(&full)?.len()as u64+serde_json::to_vec(&raw)?.len()as u64;
            let work=wire.checked_mul(256).ok_or("E_LIMIT: pair fixture work grant")?.max(1_000_000);
            let mut b=Budget::new(crate::operative::Limits{work,..Default::default()},&stop);
            let a=raw["architecture"]["parameters"].as_object().unwrap();let z=full["architecture"]["parameters"].as_object().unwrap();
            for (name,row) in a.iter().filter(|(name,_)|shared(name)) {assert_eq!(z.get(name),Some(row));}
            assert_eq!(a.keys().filter(|name|shared(name)).count(),z.keys().filter(|name|shared(name)).count());
            let elements=a.values().map(|r|r["shape"].as_array().unwrap().iter().map(|v|v.as_u64().unwrap()).product::<u64>()).sum::<u64>();
            assert_eq!(elements,expected);
            let mut q=json!({"profile":"E08","proposal":{"architecture":full["architecture"],"acquisition":{"stages":full["stages"]}}});
            admit_full_transfer(&q,&mut b)?;
            super::super::bootstrap_lower::validate_spatial_expansion(&q["proposal"]["architecture"],&mut b)?;
            q["proposal"]["architecture"]["programs"]["perception"]["outputs"]["class_logits"]=json!("bad");
            let failure=admit_full_transfer(&q,&mut b).err().ok_or("E_TEST: malformed paired source was admitted")?;
            assert!(failure.to_string().contains("exact paired E08 full serving and semantic teaching topology"));
        }
        Ok(())
    }
    #[test]
    fn hidden_source_pixels_are_not_supplied_to_the_encoder()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let pixels:Vec<u8>=(0..12288).map(|i|(i%251)as u8).collect();
        let digest=format!("{:x}",Sha256::digest(&pixels));
        let original="b".repeat(64);
        let mut coverage=vec![0u8;1024];
        for phase in 0..4{
            let q=json!({"profile":"E08","proposal":{"architecture":{"source":{
                "purpose":"private-component-study","task":STAGE,"preparation":"verified-original-masked-visual/1",
                "visualWindows":[{"originalSha256":original,"orientedExtent":[64,64],"rect":[0,0,64,64],"phase":phase,"pixelSha256":digest}]}}}});
            let sample=json!({"stage":"stage-0","evidence":[original],"fields":{"window":0,"originalRgb":{
                "shape":[1,3,64,64],"dtype":"f32le","values":pixels}}});
            let mut denied=sample.clone();
            denied["fields"]["originalRgb"]["values"][0]=json!(255);
            assert!(project(&q,&mut denied,&mut b).is_err());
            let mut projected=sample;
            project(&q,&mut projected,&mut b)?;
            let valid=projected["fields"]["valid"]["values"].as_array().unwrap();
            assert_eq!(valid.iter().filter(|v|v.as_f64()==Some(1.)).count(),5*256);
            for j in 0..1024{if valid[j].as_f64()==Some(1.){
                coverage[j]+=1;
                let at=(j/32*2)*64+j%32*2;
                for c in 0..3{assert_eq!(projected["fields"]["image"]["values"][c*4096+at].as_f64(),Some(0.));}
            }}
        }
        assert!(coverage.iter().all(|&count|count==1));
        Ok(())
    }
    #[test]
    fn exact_identical_rgb_and_phase_have_identical_targets_at_different_positions()->Result<()>{
        let cancel=AtomicBool::new(false);
        let pixels:Vec<u8>=(0..12288).map(|i|(i%251)as u8).collect();
        let digest=format!("{:x}",Sha256::digest(&pixels));
        let original="b".repeat(64);
        for phase in 0..4{
            let mut reference=None;
            for x in [0,64]{
                let q=json!({"profile":"E08","proposal":{"architecture":{"source":{
                    "purpose":"private-component-study","task":STAGE,"preparation":"verified-original-masked-visual/1",
                    "visualWindows":[{"originalSha256":original,"orientedExtent":[128,64],"rect":[x,0,64,64],"phase":phase,"pixelSha256":digest}]}}}});
                let mut sample=json!({"stage":"stage-0","evidence":[original],"fields":{"window":0,"originalRgb":{
                    "shape":[1,3,64,64],"dtype":"f32le","values":pixels}}});
                let mut budget=Budget::new(crate::operative::Limits::default(),&cancel);
                project(&q,&mut sample,&mut budget)?;
                if let Some(first)=reference.as_ref(){assert_eq!(first,&sample["fields"]);}
                else{reference=Some(sample["fields"].clone());}
            }
        }
        Ok(())
    }

    /// Real numerical operator/optimizer path, not a recognition-quality
    /// fixture. The small CPU case verifies continuation on unseen mask phases.
    #[test]
    fn actual_shared_pyramid_updates_and_resumes_moments()->Result<()>{
        use crate::{owned_graph,owned_inference::Budget as Numeric,owned_training,native_kernels::tensor_for};
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{memory_bytes:1<<30,work:1<<36,..crate::operative::Limits::default()},&cancel);
        let template:Value=serde_json::from_str(include_str!("initial_visual_pretraining.json"))?;
        let pixels:Vec<u8>=(0..12288).map(|i|if i%64<32{50+(i/4096*70)as u8}else{180-(i/4096*50)as u8}).collect();
        let sha="a".repeat(64);let digest=format!("{:x}",Sha256::digest(&pixels));
        let windows:Vec<_>=(0..4).map(|phase|json!({"originalSha256":sha,"orientedExtent":[64,64],"rect":[0,0,64,64],"phase":phase,"pixelSha256":digest})).collect();
        let mut samples:Vec<_>=(0..4).map(|i|json!({"stage":"stage-0","evidence":[sha],"fields":{"window":i,"originalRgb":{
            "shape":[1,3,64,64],"dtype":"f32le","values":pixels}}})).collect();
        let mut arch=template["architecture"].clone();arch["source"]["visualWindows"]=json!(windows);
        let plan=json!({"steps":4,"checkpoint_every":2,"seed":123,"learning_rate":0.001,"weight_decay":0.01,
            "gradient_clip":1.0,"maximum_sample_bytes":1048576,"device":"cpu","stages":template["stages"]});
        let q=json!({"schema":"asterion.initial-native-acquisition/2","profile":"E08","authority":{"originals":[sha]},
            "proposal":{"architecture":arch,"acquisition":plan},"samples":samples});
        admit(&q,&mut b)?;
        let limits=&arch["limits"];
        let enrollment=json!({"derivatives":["E08"],"architectureLimits":limits,"policy":{"maximumStepsPerCall":64,
            "optimizer":{"kind":"adamw","beta1":0.9,"beta2":0.999,"epsilon":1e-8}}});
        let authority=json!({"devices":["cpu"],"architectureLimits":limits,"maximumSteps":10000000,"maximumSampleBytes":1048576,
            "maximumStages":128,"maximumScheduleWeight":1048576,"learningRateRange":[1e-10,1.0],"weightDecayRange":[0.0,1.0],"gradientClipRange":[1e-9,10000.0]});
        let checked=owned_graph::admit(&q["proposal"],&enrollment,&authority,&json!({}),&mut b)?;
        for sample in &mut samples{project(&q,sample,&mut b)?;}
        let mut input=json!({"revision":"e08-fixture","recipe":checked.recipe,"samples":samples,"checkpoint":null});
        let mut n=Numeric::new(1<<30,1<<36);
        let first=owned_training::acquire(&checked.program,&checked.graphs,&input,&super::super::NoParents,&mut n,&cancel,&tensor_for,None,None)?;
        assert_eq!(first["checkpoint"]["step"],2);
        input["checkpoint"]=first["checkpoint"].clone();
        let mut n=Numeric::new(1<<30,1<<36);
        let next=owned_training::acquire(&checked.program,&checked.graphs,&input,&super::super::NoParents,&mut n,&cancel,&tensor_for,None,None)?;
        assert_eq!(next["checkpoint"]["step"],4);
        let a=&first["checkpoint"]["parameters"]["parameter/stages.0.0.weight"];
        let z=&next["checkpoint"]["parameters"]["parameter/stages.0.0.weight"];
        assert_eq!(a["step"],2);assert_eq!(z["step"],4);assert_ne!(a["tensor"],z["tensor"]);
        assert_ne!(a["first"],z["first"]);assert_ne!(a["second"],z["second"]);
        assert!(next["last"]["loss"].as_f64().unwrap().is_finite());
        Ok(())
    }

}
