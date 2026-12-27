//! Generic dialogue actor performance from actual prior generated PCM.
//! Compare matching phonemes and, after independent held-phone calibration,
//! transferable register intervals. Never infer identity, retain source audio,
//! or use future speech.
use super::*;
use serde_json::{json,Value};
use std::collections::BTreeMap;
pub(super) const POLICY:&str="asterion.voice-generic-actor-performance/1";
pub(super) const GENERALIZATION:&str="asterion.voice-actor-held-phone-register/1";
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
/// Transfer only a broad measured log-pitch register across *unseen*
/// phonemes. The same canonical phone ID never appears in both fit and
/// calibration. No source pitch track, phoneme sequence, identity label or
/// audio is retained. The register is intentionally an interval, not a
/// prescribed pitch or an accent/identity classifier.
#[derive(Clone,Debug)]
struct Register{range:[f64;2],fit:Vec<u64>,held:Vec<u64>}
fn held_phone(id:u64)->Result<bool>{
    // Stable domain-separated split shared across actors and languages.
    let key=operative::digest("voice-actor-independent-phone-partition",&json!(id))?;
    Ok(key.as_bytes().first().is_some_and(|b|matches!(*b,b'0'..=b'3')))
}
impl Register{
 fn fit(rows:&Rows)->Result<Option<Self>>{
    let mut lower=f64::INFINITY;let mut upper=f64::NEG_INFINITY;let mut fit=Vec::new();let mut held=Vec::new();
    for (&phone,(_,coordinates)) in rows{
       let center=coordinates[0];
       if held_phone(phone)? {held.push(phone)}else{fit.push(phone);lower=lower.min(center);upper=upper.max(center);}
    }
    // Two distinct fit phones establish a range; held phones must
    // demonstrate transfer to genuinely different acquired phone IDs.
    // Fewer independent observations leave this optional comparison absent.
    if fit.len()<2||held.is_empty(){return Ok(None)}
    if held.iter().any(|id|{let v=rows[id].1[0];v<lower||v>upper}){return Ok(None)}
    Ok(Some(Self{range:[lower,upper],fit,held}))
 }
 fn distance(&self,center:f64)->f64{
    (self.range[0]-center).max(center-self.range[1]).max(0.)
 }
 fn independent(&self,other:&Self)->bool{self.range[1]<other.range[0]||other.range[1]<self.range[0]}
 fn proof(&self)->Value{json!({"interval":self.range,"fitPhoneIds":self.fit,"heldPhoneIds":self.held})}
}
pub(super) struct Context{root:String,speaker:String,ordinal:u64,own:Rows,peers:Vec<Rows>,digest:String,generalize:bool}
fn profile(state:&Value,root:&str,revision:&str,speaker:Option<&str>,generalize:bool)->Result<(String,Rows)>{
 let body=&state["body"];let row=&body["actorPerformanceProfile"];
 if !sha(&state["digest"])||state["digest"]!=operative::digest("native-voice-causal-history",body)?||
    body["revision"]!=revision||body["schema"]!=super::continuity::POLICY||
    row["policy"]!=POLICY||row["dialogueRoot"]!=root||row["speakerRoot"]!=body["root"]||
    row["through"]!=body["nextPhrase"]||row["lastPcmSha256"]!=body["lastPcmSha256"]||!sha(&row["lastPcmSha256"])||
    row["claimsIdentity"]!=false||!seed(&row["latentSeed"])||speaker.is_some_and(|s|row["speakerRoot"]!=s)||
    (if generalize{row["generalizationPolicy"]!=GENERALIZATION}else{row.get("generalizationPolicy").is_some()}){return Err("E_INTEGRITY: prior actual generic actor profile".into())}
 Ok((operative::field(row,"speakerRoot")?.to_owned(),parse(&row["phones"])?))
}
impl Context{
 pub(super) fn open(q:&Value,revision:&str)->Result<Option<Self>>{
    let Some(row)=q.get("actorPerformanceContext")else{return Ok(None)};
    let dialogue=&q["dialogueContext"];let continuity=&q["continuity"];
    let generalize=row["generalizationPolicy"]==GENERALIZATION;
    if row.get("generalizationPolicy").is_some()&&!generalize||row.as_object().is_none_or(|r|r.len()!=if generalize{5}else{4})||row["policy"]!=POLICY||q["mode"]!="produce"||q.get("requiredVocalSource").is_some()||q["reviewTransition"]==true||
       dialogue["policy"]!=super::lexical::DIALOGUE_POLICY||row["dialogueRoot"]!=dialogue["root"]||
       row["speakerRoot"]!=continuity["root"]||row["speakerRoot"]!=dialogue["speakerRoot"]||!sha(&row["dialogueRoot"])||!sha(&row["speakerRoot"]){
       return Err("E_SCOPE: exact generic dialogue actor performance".into())
    }
    let root=operative::field(row,"dialogueRoot")?.to_owned();let speaker=operative::field(row,"speakerRoot")?.to_owned();
    let ordinal=continuity["phrase"].as_u64().ok_or("E_CLOCK: generic actor phrase")?;
    if !seed(&q["seed"]){return Err("E_TYPE: generic actor latent seed".into())}
    let own=if let Some(previous)=continuity.get("previous"){
        let observed=profile(previous,&root,revision,Some(&speaker),generalize)?.1;
        if previous["body"]["actorPerformanceProfile"]["latentSeed"]!=q["seed"]{return Err("E_INTEGRITY: prior selected generic actor seed".into())}
        observed
    }else{Rows::new()};
    let peers=row["peers"].as_array().ok_or("E_TYPE: prior generic actor peers")?;
    let prior_turns=dialogue["ordinal"].as_u64().ok_or("E_CLOCK: prior dialogue actors")?;
    let mut seen=std::collections::BTreeSet::new();let mut profiles=Vec::new();
    for previous in peers{let (name,rows)=profile(previous,&root,revision,None,generalize)?;
        if name==speaker||!seen.insert(name)||previous["body"]["nextPhrase"].as_u64().is_none_or(|n|n==0||n>prior_turns){return Err("E_INTEGRITY: distinct actor prior".into())}profiles.push(rows);}
    Ok(Some(Self{root,speaker,ordinal,own,peers:profiles,digest:operative::digest("voice-actor-context",row)?,generalize}))
 }
 /// Calibrate each prior actor independently on held *phone IDs*, not
 /// observations from the current candidate. A previously unseen phone
 /// never teaches the score that chooses its own retake. Ambiguous peer
 /// ranges abstain; the original single-phone comparison is unaffected.
 fn transfer(&self,rows:&Rows)->Result<Option<Value>>{
    if !self.generalize{return Ok(None)}
    let Some(own)=Register::fit(&self.own)?else{return Ok(None)};
    let mut peers=Vec::new();
    for peer in &self.peers{
        let Some(model)=Register::fit(peer)?else{return Ok(None)};
        if !own.independent(&model){return Ok(None)}
        peers.push(model);
    }
    let mut comparisons=Vec::new();let (mut own_error,mut peer_distance)=(0.,0.);
    for(phone,(_,coordinates)) in rows{
       if self.own.contains_key(phone){continue}
       let center=coordinates[0];
       let violation=own.distance(center);
       let peer=peers.iter().map(|model|model.distance(center)).min_by(f64::total_cmp);
       own_error+=violation;peer_distance+=peer.unwrap_or(0.);
       comparisons.push(json!({"phone":phone,"ownViolation":violation,"nearestPeerDistance":peer}));
    }
    if comparisons.is_empty(){return Ok(None)}
    let n=comparisons.len()as f64;
    Ok(Some(json!({"policy":GENERALIZATION,"source":"previous-delivered-generated-pcm",
        "ownCalibration":own.proof(),"peerCalibration":peers.iter().map(Register::proof).collect::<Vec<_>>(),
        "unseenPhoneComparisons":comparisons,"meanIntervalViolation":own_error/n,
        "meanPeerDistance":if peers.is_empty(){None}else{Some(peer_distance/n)},
        "usesCurrentAsFit":false,"claimsIdentity":false,"claimsIndependentQuality":false})))
 }
 pub(super) fn score(&self,observed:&Value)->Result<Option<Value>>{
    let rows=parse(observed)?;
    let transfer=self.transfer(&rows)?;
    let distance=|a:&[f64;3],z:&[f64;3]|0.65*(a[0]-z[0]).abs()+0.2*(a[1]-z[1]).abs()+0.15*(a[2]-z[2]).abs();
    let mut own=0.;let mut other=0.;let mut support=Vec::new();
    for(phone,(_,mean))in &rows{
        let a=self.own.get(phone).map(|(_,v)|distance(mean,v));
        let z=self.peers.iter().filter_map(|p|p.get(phone).map(|(_,v)|distance(mean,v))).min_by(f64::total_cmp);
        if a.is_none()&&z.is_none(){continue}
        if let Some(a)=a{own+=a;}if let Some(z)=z{other+=z;}
        support.push(json!([phone,a.is_some(),z.is_some()]));
    }
    if support.is_empty()&&transfer.is_none(){return Ok(None)}
    let n=support.len().max(1)as f64;
    let same_loss=(own-other*0.5)/n;
    let mut result=json!({"policy":POLICY,"contextDigest":self.digest,"support":support,"ownDistance":own/n,"peerDistance":other/n,
        "loss":same_loss,"claimsIdentity":false});
    if self.generalize{
        result["generalizationPolicy"]=json!(GENERALIZATION);
        result["samePhoneLoss"]=json!(same_loss);
        if let Some(transfer)=transfer{
            let loss=transfer["meanIntervalViolation"].as_f64().unwrap_or(0.)-0.5*transfer["meanPeerDistance"].as_f64().unwrap_or(0.);
            result["loss"]=json!(if support.is_empty(){loss}else{(same_loss+loss)*0.5});
            result["generalization"]=transfer;
        }
    }
    Ok(Some(result))
 }
 pub(super) fn retain(&self,observed:Option<&Value>,pcm:&Value,selected_seed:&Value)->Result<Value>{
    if !sha(pcm)||!seed(selected_seed){return Err("E_INTEGRITY: actor profile final PCM binding".into())}
    let mut next=self.own.clone();if let Some(observed)=observed{for(phone,(count,mean))in parse(observed)?{merge(&mut next,phone,count,mean)?;}}
    let mut profile=json!({"policy":POLICY,"dialogueRoot":self.root,"speakerRoot":self.speaker,"through":self.ordinal.checked_add(1).ok_or("E_CLOCK: actor phrase")?,
        "phones":wire(&next),"lastPcmSha256":pcm,"latentSeed":selected_seed,"claimsIdentity":false});
    if self.generalize{profile["generalizationPolicy"]=json!(GENERALIZATION);}
    Ok(profile)
 }
}
fn transfer_comparison(a:Option<&Value>,z:Option<&Value>)->(bool,bool){
    match(a,z){
        (None,None)=>(true,false),
        (Some(a),Some(z)) if a["policy"]==GENERALIZATION&&z["policy"]==GENERALIZATION&&
            a["ownCalibration"]==z["ownCalibration"]&&a["peerCalibration"]==z["peerCalibration"]&&
            a["usesCurrentAsFit"]==false&&z["usesCurrentAsFit"]==false=>{
            let Some((a,z))=a["unseenPhoneComparisons"].as_array().zip(z["unseenPhoneComparisons"].as_array())else{return(false,false)};
            if a.is_empty()||a.len()!=z.len(){return(false,false)}
            let mut improved=false;
            for(a,z)in a.iter().zip(z){
                if a["phone"]!=z["phone"]{return(false,false)}
                let Some((before,after))=a["ownViolation"].as_f64().zip(z["ownViolation"].as_f64())else{return(false,false)};
                if !before.is_finite()||!after.is_finite()||after>before+1e-8{return(false,false)}
                improved|=after+1e-8<before;
                match(a["nearestPeerDistance"].as_f64(),z["nearestPeerDistance"].as_f64()){
                    (None,None)=>{},
                    (Some(a),Some(z)) if a.is_finite()&&z.is_finite()&&z+1e-8>=a=>{improved|=z>a+1e-8;},
                    _=>return(false,false),
                }
            }
            (true,improved)
        },
        _=>(false,false)
    }
}
pub(super) fn comparison(a:Option<&Value>,z:Option<&Value>)->(bool,bool){
 match(a,z){
 (Some(a),Some(z)) if a["contextDigest"]==z["contextDigest"]&&a["support"]==z["support"]&&a["generalizationPolicy"]==z["generalizationPolicy"]=>{
    let own=a["ownDistance"].as_f64().zip(z["ownDistance"].as_f64()).is_some_and(|(a,z)|z<=a+1e-8);
    let peer=a["peerDistance"].as_f64().zip(z["peerDistance"].as_f64()).is_some_and(|(a,z)|z+1e-8>=a);
    let key=if a["generalizationPolicy"]==GENERALIZATION{"samePhoneLoss"}else{"loss"};
    let improvement=a[key].as_f64().zip(z[key].as_f64()).is_some_and(|(a,z)|z+1e-8<a);
    let (transfer_ok,transfer_improved)=transfer_comparison(a.get("generalization"),z.get("generalization"));
    (own&&peer&&transfer_ok,own&&peer&&transfer_ok&&(improvement||transfer_improved))
 },(None,None)=>(true,false),_=>(false,false)
 }
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn same_phone_only_and_actual_actor_distance()->Result<()>{
    let mut own=Rows::new();observe(&mut own,12,100.,0.1,0.9)?;let mut peers=Rows::new();observe(&mut peers,12,250.,0.2,0.6)?;
    let ctx=Context{root:String::new(),speaker:String::new(),ordinal:1,own,peers:vec![peers],digest:"a".repeat(64),generalize:false};
    let mut old=Rows::new();observe(&mut old,12,200.,0.15,0.8)?;observe(&mut old,99,700.,0.4,0.2)?;
    let mut better=Rows::new();observe(&mut better,12,105.,0.1,0.9)?;
    let a=ctx.score(&wire(&old))?.unwrap();let z=ctx.score(&wire(&better))?.unwrap();assert_eq!(a["support"],json!([[12,true,true]]));
    assert_eq!(comparison(Some(&a),Some(&z)),(true,true));assert_eq!(comparison(Some(&z),Some(&a)),(false,false));
    let retained=ctx.retain(Some(&wire(&better)),&json!("a".repeat(64)),&json!(vec![1u8;32]))?;assert_eq!(retained["phones"][0]["count"],2);Ok(())
 }
 fn partition_ids()->Result<(Vec<u64>,Vec<u64>)>{
    let(mut fit,mut held)=(vec![],vec![]);
    for id in 0..100 {if held_phone(id)?{held.push(id)}else{fit.push(id)}}
    assert!(fit.len()>=4&&held.len()>=2);
    Ok((fit,held))
 }
 fn register_rows(lo:f64,hi:f64,held_center:f64)->Result<Rows>{
    let(fit,held)=partition_ids()?;let mut rows=Rows::new();
    merge(&mut rows,fit[0],1,[lo,0.1,0.9])?;
    merge(&mut rows,fit[1],1,[hi,0.1,0.9])?;
    merge(&mut rows,held[0],1,[held_center,0.1,0.9])?;Ok(rows)
 }
 fn candidate(centers:&[f64])->Result<Value>{
    let(fit,_)=partition_ids()?;let mut rows=Rows::new();
    for(i,&center)in centers.iter().enumerate(){merge(&mut rows,fit[i+2],1,[center,0.1,0.9])?}
    Ok(wire(&rows))
 }
 #[test]fn held_phone_register_compares_unseen_candidates()->Result<()>{
    let ctx=Context{root:String::new(),speaker:String::new(),ordinal:1,own:register_rows(0.25,0.45,0.34)?,
        peers:vec![register_rows(0.65,0.8,0.72)?],digest:"a".repeat(64),generalize:true};
    let old=ctx.score(&candidate(&[0.7])?)?.unwrap();
    let better=ctx.score(&candidate(&[0.35])?)?.unwrap();
    assert_eq!(old["support"],json!([]));
    let t=&old["generalization"];assert_eq!(t["usesCurrentAsFit"],false);assert_eq!(t["claimsIndependentQuality"],false);
    assert!(t["meanIntervalViolation"].as_f64().unwrap()>0.);
    assert_eq!(better["generalization"]["meanIntervalViolation"],0.0);
    assert_eq!(comparison(Some(&old),Some(&better)),(true,true));
    assert_eq!(comparison(Some(&better),Some(&old)),(false,false));
    let mut changed=better.clone();changed["generalization"]["ownCalibration"]["interval"]=json!([0.1,0.9]);
    assert_eq!(comparison(Some(&old),Some(&changed)),(false,false));
    let old=ctx.score(&candidate(&[0.7,0.35])?)?.unwrap();
    let worse_on_one=ctx.score(&candidate(&[0.35,0.7])?)?.unwrap();
    assert_eq!(comparison(Some(&old),Some(&worse_on_one)),(false,false));
    Ok(())
 }
 #[test]fn held_phone_register_abstains_without_independent_support()->Result<()>{
    let mut ctx=Context{root:String::new(),speaker:String::new(),ordinal:1,own:register_rows(0.25,0.45,0.57)?,
        peers:vec![register_rows(0.65,0.8,0.72)?],digest:"a".repeat(64),generalize:true};
    let observed=candidate(&[0.35])?;
    assert!(ctx.score(&observed)?.is_none());
    ctx.own=register_rows(0.25,0.45,0.34)?;
    ctx.peers=vec![register_rows(0.4,0.8,0.72)?];
    assert!(ctx.score(&observed)?.is_none());
    ctx.peers=vec![Rows::new()];
    assert!(ctx.score(&observed)?.is_none());
    ctx.peers.clear();
    assert!(ctx.score(&observed)?.is_some());
    ctx.generalize=false;
    assert!(ctx.score(&observed)?.is_none());
    Ok(())
 }

}
