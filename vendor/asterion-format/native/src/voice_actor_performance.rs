//! Generic dialogue actor performance from actual prior generated PCM.
//! Compare the same resolved phone only; never infer human identity from
//! register or coloration. No recorded source voice or future speech.
use super::*;
use serde_json::{json,Value};
use std::collections::BTreeMap;
pub(super) const POLICY:&str="asterion.voice-generic-actor-performance/1";
type Rows=BTreeMap<u64,(u64,[f64;3])>;
fn sha(s:&Value)->bool{s.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)))}
fn seed(v:&Value)->bool{v.as_array().is_some_and(|a|a.len()==32&&a.iter().all(|v|v.as_u64().is_some_and(|n|n<=255)))}
fn parse(v:&Value)->Result<Rows>{
 let rows=v.as_array().ok_or("E_TYPE: generic actor phone observations")?;
 let mut result=Rows::new();
 for row in rows{
    let phone=row["phone"].as_u64().ok_or("E_TYPE: actor phone")?;
    let count=row["count"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: actor phone observations")?;
    let a=row["mean"].as_array().filter(|a|a.len()==3).ok_or("E_SHAPE: actor acoustic coordinates")?;
    let mut values=[0.;3];for(i,v)in a.iter().enumerate(){values[i]=v.as_f64().filter(|n|n.is_finite()&&(0.0..=1.).contains(n)).ok_or("E_NUMERIC: generic actor acoustic observation")?;}
    if result.insert(phone,(count,values)).is_some(){return Err("E_INTEGRITY: repeated actor phone observation".into())}
 }Ok(result)
}
fn wire(rows:&Rows)->Value{json!(rows.iter().map(|(phone,(count,mean))|json!({"phone":phone,"count":count,"mean":mean})).collect::<Vec<_>>())}
fn merge(rows:&mut Rows,phone:u64,n:u64,values:[f64;3])->Result<()>{
 let (count,mean)=rows.entry(phone).or_insert((0,[0.;3]));let total=count.checked_add(n).ok_or("E_LIMIT: actor observations")?;
 *mean=std::array::from_fn(|i|mean[i]+(values[i]-mean[i])*n as f64/total as f64);*count=total;Ok(())
}
pub(super) fn observe(rows:&mut Rows,phone:u64,center:f64,zero_crossing:f64,lag_one:f64)->Result<()>{
 // Actual periodic register center, normalized logarithmically, plus coarse
 // physical periodic coloration. These are not speaker embeddings.
 if !center.is_finite()||!(45.0..=1200.).contains(&center)||!zero_crossing.is_finite()||!lag_one.is_finite(){return Ok(())}
 merge(rows,phone,1,[libm::log(center/45.)/libm::log(1200./45.),zero_crossing.clamp(0.,1.),((lag_one+1.)*0.5).clamp(0.,1.)])
}
pub(super) fn observation(rows:&Rows)->Value{wire(rows)}
pub(super) type Observation=Rows;
pub(super) struct Context{root:String,speaker:String,ordinal:u64,own:Rows,peers:Vec<Rows>,digest:String}
fn profile(state:&Value,root:&str,revision:&str,speaker:Option<&str>)->Result<(String,Rows)>{
 let body=&state["body"];let row=&body["actorPerformanceProfile"];
 if !sha(&state["digest"])||state["digest"]!=operative::digest("native-voice-causal-history",body)?||
    body["revision"]!=revision||body["schema"]!=super::continuity::POLICY||
    row["policy"]!=POLICY||row["dialogueRoot"]!=root||row["speakerRoot"]!=body["root"]||
    row["through"]!=body["nextPhrase"]||row["lastPcmSha256"]!=body["lastPcmSha256"]||!sha(&row["lastPcmSha256"])||
    row["claimsIdentity"]!=false||!seed(&row["latentSeed"])||speaker.is_some_and(|s|row["speakerRoot"]!=s){return Err("E_INTEGRITY: prior actual generic actor profile".into())}
 Ok((operative::field(row,"speakerRoot")?.to_owned(),parse(&row["phones"])?))
}
impl Context{
 pub(super) fn open(q:&Value,revision:&str)->Result<Option<Self>>{
    let Some(row)=q.get("actorPerformanceContext")else{return Ok(None)};
    let dialogue=&q["dialogueContext"];let continuity=&q["continuity"];
    if row.as_object().is_none_or(|r|r.len()!=4)||row["policy"]!=POLICY||q["mode"]!="produce"||q.get("requiredVocalSource").is_some()||q["reviewTransition"]==true||
       dialogue["policy"]!=super::lexical::DIALOGUE_POLICY||row["dialogueRoot"]!=dialogue["root"]||
       row["speakerRoot"]!=continuity["root"]||row["speakerRoot"]!=dialogue["speakerRoot"]||!sha(&row["dialogueRoot"])||!sha(&row["speakerRoot"]){
       return Err("E_SCOPE: exact generic dialogue actor performance".into())
    }
    let root=operative::field(row,"dialogueRoot")?.to_owned();let speaker=operative::field(row,"speakerRoot")?.to_owned();
    let ordinal=continuity["phrase"].as_u64().ok_or("E_CLOCK: generic actor phrase")?;
    if !seed(&q["seed"]){return Err("E_TYPE: generic actor latent seed".into())}
    let own=if let Some(previous)=continuity.get("previous"){
        let observed=profile(previous,&root,revision,Some(&speaker))?.1;
        if previous["body"]["actorPerformanceProfile"]["latentSeed"]!=q["seed"]{return Err("E_INTEGRITY: prior selected generic actor seed".into())}
        observed
    }else{Rows::new()};
    let peers=row["peers"].as_array().ok_or("E_TYPE: prior generic actor peers")?;
    let prior_turns=dialogue["ordinal"].as_u64().ok_or("E_CLOCK: prior dialogue actors")?;
    let mut seen=std::collections::BTreeSet::new();let mut profiles=Vec::new();
    for previous in peers{let (name,rows)=profile(previous,&root,revision,None)?;
        if name==speaker||!seen.insert(name)||previous["body"]["nextPhrase"].as_u64().is_none_or(|n|n==0||n>prior_turns){return Err("E_INTEGRITY: distinct actor prior".into())}profiles.push(rows);}
    Ok(Some(Self{root,speaker,ordinal,own,peers:profiles,digest:operative::digest("voice-actor-context",row)?}))
 }
 pub(super) fn score(&self,observed:&Value)->Result<Option<Value>>{
    let rows=parse(observed)?;
    let distance=|a:&[f64;3],z:&[f64;3]|0.65*(a[0]-z[0]).abs()+0.2*(a[1]-z[1]).abs()+0.15*(a[2]-z[2]).abs();
    let mut own=0.;let mut other=0.;let mut support=Vec::new();
    for(phone,(_,mean))in &rows{
        let a=self.own.get(phone).map(|(_,v)|distance(mean,v));
        let z=self.peers.iter().filter_map(|p|p.get(phone).map(|(_,v)|distance(mean,v))).min_by(f64::total_cmp);
        if a.is_none()&&z.is_none(){continue}
        if let Some(a)=a{own+=a;}if let Some(z)=z{other+=z;}
        support.push(json!([phone,a.is_some(),z.is_some()]));
    }
    if support.is_empty(){return Ok(None)}
    let n=support.len()as f64;
    Ok(Some(json!({"policy":POLICY,"contextDigest":self.digest,"support":support,"ownDistance":own/n,"peerDistance":other/n,
        "loss":(own-other*0.5)/n,"claimsIdentity":false})))
 }
 pub(super) fn retain(&self,observed:Option<&Value>,pcm:&Value,selected_seed:&Value)->Result<Value>{
    if !sha(pcm)||!seed(selected_seed){return Err("E_INTEGRITY: actor profile final PCM binding".into())}
    let mut next=self.own.clone();if let Some(observed)=observed{for(phone,(count,mean))in parse(observed)?{merge(&mut next,phone,count,mean)?;}}
    Ok(json!({"policy":POLICY,"dialogueRoot":self.root,"speakerRoot":self.speaker,"through":self.ordinal.checked_add(1).ok_or("E_CLOCK: actor phrase")?,
        "phones":wire(&next),"lastPcmSha256":pcm,"latentSeed":selected_seed,"claimsIdentity":false}))
 }
}
pub(super) fn comparison(a:Option<&Value>,z:Option<&Value>)->(bool,bool){
 match(a,z){
 (Some(a),Some(z)) if a["contextDigest"]==z["contextDigest"]&&a["support"]==z["support"]=>{
    let own=a["ownDistance"].as_f64().zip(z["ownDistance"].as_f64()).is_some_and(|(a,z)|z<=a+1e-8);
    let peer=a["peerDistance"].as_f64().zip(z["peerDistance"].as_f64()).is_some_and(|(a,z)|z+1e-8>=a);
    let improvement=a["loss"].as_f64().zip(z["loss"].as_f64()).is_some_and(|(a,z)|z+1e-8<a);
    (own&&peer,own&&peer&&improvement)
 },(None,None)=>(true,false),_=>(false,false)
 }
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn same_phone_only_and_actual_actor_distance()->Result<()>{
    let mut own=Rows::new();observe(&mut own,12,100.,0.1,0.9)?;let mut peers=Rows::new();observe(&mut peers,12,250.,0.2,0.6)?;
    let ctx=Context{root:String::new(),speaker:String::new(),ordinal:1,own,peers:vec![peers],digest:"a".repeat(64)};
    let mut old=Rows::new();observe(&mut old,12,200.,0.15,0.8)?;observe(&mut old,99,700.,0.4,0.2)?;
    let mut better=Rows::new();observe(&mut better,12,105.,0.1,0.9)?;
    let a=ctx.score(&wire(&old))?.unwrap();let z=ctx.score(&wire(&better))?.unwrap();assert_eq!(a["support"],json!([[12,true,true]]));
    assert_eq!(comparison(Some(&a),Some(&z)),(true,true));assert_eq!(comparison(Some(&z),Some(&a)),(false,false));
    let retained=ctx.retain(Some(&wire(&better)),&json!("a".repeat(64)),&json!(vec![1u8;32]))?;assert_eq!(retained["phones"][0]["count"],2);Ok(())
 }
}
