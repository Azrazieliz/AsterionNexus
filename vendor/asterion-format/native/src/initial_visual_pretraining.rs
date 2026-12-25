//! E08 private masked-source acquisition. Only physical pixels supervise
//! this phase; no semantic class, identity, depth or content rating is inferred.
use super::{json, exact, Budget, Result, Value};
use sha2::{Digest,Sha256};
use std::collections::BTreeSet;

pub(super) const STAGE:&str="recognition.masked-visual";
pub(super) const TRANSFER:&str="asterion.e08-masked-visual-transfer/1";
const GRAPH:&str="a9c359beed6a1081efa6adb7bc43ea714f2791fc0cf6d2ed0e5924a0c83e353f";
const BANK:&str="0b5003e0dd0887dbc5acbf102c83db51833f5cc941e9a9cde30016dd4d19f354";
const SCHEDULE:&str="b71bfb9bb313a08fa60aae1886b721fe76ec42bd10b656b0f7a74c3d4cc0dd2a";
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
pub(super) fn admit(q:&Value)->Result<()>{
    let arch=&q["proposal"]["architecture"];
    if !selected(q)||q["schema"]!="asterion.initial-native-acquisition/2"||
      arch["programs"].as_object().is_none_or(|v|v.len()!=1)||
      sha(&arch["programs"][STAGE])?!=GRAPH||sha(&arch["parameters"])?!=BANK||
      sha(&q["proposal"]["acquisition"]["stages"])?!=SCHEDULE{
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
fn shared(n:&str)->bool{n.starts_with("parameter/stages.")||n.starts_with("parameter/projections.")}
pub(super) fn transfer(old:&Value,new:&Value,pin:&Value,proof:&Value,
    before:&Value,after:&Value)->Result<(Value,BTreeSet<String>,BTreeSet<String>)>{
    admit(old)?;
    if !target(new)||source(new)["visualInitialization"]!=*pin||source(new)["ownedArchitecture"]!=source(old)["ownedArchitecture"]||
       proof["phase"]!="private-component-acquisition"||proof["gradientMovement"]!=true{
        return Err("E_INCOMPATIBLE: E08 actual completed visual encoder initialization".into())
    }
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
