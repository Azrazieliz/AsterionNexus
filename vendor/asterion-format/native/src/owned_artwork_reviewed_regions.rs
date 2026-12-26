//! Exact localized owner-reviewed E08 support translated into the actual
//! E01/E02 native original window. The review associates a term with an
//! observed aperture; it does not assert that every pixel depicts a named
//! anatomical feature. Unlabelled pixels retain full positive supervision.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{io::{Read,BufReader},collections::BTreeMap};

pub(super) const POLICY:&str="exact-owner-reviewed-region-priority/1";
const SCHEMA:&str="nexus.reviewed-source-region/1";
const ENCODING:&str="zlib-delta-varint-half-open-runs/1";
fn hex(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f'))).ok_or_else(||"E_EVIDENCE: reviewed region digest".into())}
fn axis(v:&Value)->Result<u64>{v.as_u64().ok_or_else(||"E_EVIDENCE: reviewed original coordinate".into())}
fn pair(v:&Value)->Result<[u64;2]>{let row=v.as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: reviewed original extent")?;Ok([axis(&row[0])?,axis(&row[1])?])}
fn triple(v:&Value)->Result<[u64;3]>{let row=v.as_array().filter(|v|v.len()==3).ok_or("E_EVIDENCE: native original window extent")?;Ok([axis(&row[0])?,axis(&row[1])?,axis(&row[2])?])}
struct Window{h:u64,w:u64,y:u64,x:u64,vh:u64,vw:u64,th:usize,tw:usize}
impl Window{
    fn new(observation:&Value,shape:&[usize])->Result<Self>{
        let [1,c,th,tw]=shape else{return Err("E_INVARIANT: reviewed Artwork raster topology".into())};
        let window=&observation["window"];
        let [_,h,w]=triple(&window["sourceShape"])?;let [z,y,x]=triple(&window["start"])?;
        let [vc,vh,vw]=triple(&window["validExtent"])?;
        if observation["nativeWindowPreserved"]!=true||window["coordinateSystem"]!="original-source-index"||z!=0||h==0||w==0||vc!=*c as u64||vh==0||vw==0||vh>*th as u64||vw>*tw as u64||
            y.checked_add(vh).is_none_or(|v|v>h)||x.checked_add(vw).is_none_or(|v|v>w)||h.checked_mul(w).is_none(){
            return Err("E_EVIDENCE: reviewed region needs the exact native original window coordinate system".into());
        }
        Ok(Self{h,w,y,x,vh,vw,th:*th,tw:*tw})
    }
    fn mark(&self,start:u64,end:u64,mask:&mut [u8],b:&mut Budget<'_>)->Result<()>{
        let first=(start/self.w).max(self.y);let last=((end-1)/self.w).min(self.y+self.vh-1);
        if first>last{return Ok(());}
        for row in first..=last{
            b.branch()?;let base=row*self.w;
            let a=start.max(base+self.x);let z=end.min(base+self.x+self.vw);
            if a<z{let offset=usize::try_from(row-self.y)?*self.tw;
                let a=offset+usize::try_from(a-base-self.x)?;let z=offset+usize::try_from(z-base-self.x)?;
                b.charge((z-a) as u64,0)?;mask[a..z].fill(1);
            }
        }
        Ok(())
    }
}
fn varint(reader:&mut impl Read,hash:&mut Sha256,b:&mut Budget<'_>)->Result<u64>{
    let mut result=0u64;
    for i in 0..10{
        let mut raw=[0u8;1];reader.read_exact(&mut raw).map_err(|_|"E_EVIDENCE: incomplete compressed reviewed region run")?;
        b.charge(1,0)?;hash.update(raw);let payload=u64::from(raw[0]&127);
        if i==9&&payload>1{return Err("E_EVIDENCE: reviewed region run integer overflow".into());}
        result|=payload<<(7*i);
        if raw[0]&128==0{if i!=0&&payload==0{return Err("E_EVIDENCE: noncanonical reviewed region run integer".into());}return Ok(result);}
    }Err("E_EVIDENCE: unbounded reviewed region run integer".into())
}
fn decode(row:&Value,original:&str,window:&Window,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let support=&row["source_support_json"];
    let [h,w]=pair(&support["sourceExtent"])?;let area=h.checked_mul(w).ok_or("E_EVIDENCE: reviewed source area")?;
    let count=axis(&support["sourcePixelCount"])?;let runs=axis(&support["runCount"])?;let expected=hex(&support["runDigest"])?;
    if row["scope"]!="subject"||row["positive"].as_u64()!=Some(1)||row["source_sha"]!=original||hex(&row["edition"]).is_err()||hex(&row["proof"]).is_err()||
        row["authority"].as_u64().is_none_or(|v|v==0)||row["event"].as_str().is_none_or(str::is_empty)||row["term"].as_str().is_none_or(str::is_empty)||
        support["schema"]!=SCHEMA||support["encoding"]!=ENCODING||support["sourceSha256"]!=original||support["aperture"]!=row["aperture"]||
        support["actualOriginalSupport"]!=true||support["claimsCanonicalTruth"]!=false||h!=window.h||w!=window.w||count==0||count>area||runs==0||runs>count{
        return Err("E_EVIDENCE: exact owner-reviewed source and aperture support".into());
    }
    let encoded=support["runsZlibHex"].as_str().filter(|s|!s.is_empty()&&s.len()%2==0).ok_or("E_EVIDENCE: compressed reviewed source region")?;
    let workspace=(encoded.len()as u64/2).checked_add((window.th*window.tw)as u64+65536).ok_or("E_LIMIT: reviewed Artwork region workspace")?;
    if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: reviewed Artwork region support".into());}
    let mut compressed=Vec::new();compressed.try_reserve_exact(encoded.len()/2)?;
    for pair in encoded.as_bytes().chunks_exact(2){b.charge(1,0)?;
        let nibble=|v:u8|match v{b'0'..=b'9'=>Ok(v-b'0'),b'a'..=b'f'=>Ok(v-b'a'+10),_=>Err("E_EVIDENCE: reviewed region hex encoding")};
        compressed.push((nibble(pair[0])?<<4)|nibble(pair[1])?);
    }
    let mut reader=BufReader::new(flate2::bufread::ZlibDecoder::new(compressed.as_slice()));
    let mut hash=Sha256::new();let mut previous=0u64;let mut observed=0u64;let mut selected=vec![0u8;window.th*window.tw];
    for _ in 0..runs{b.check()?;let delta=varint(&mut reader,&mut hash,b)?;let length=varint(&mut reader,&mut hash,b)?;
        let start=previous.checked_add(delta).ok_or("E_EVIDENCE: reviewed region start overflow")?;
        let end=start.checked_add(length).filter(|v|*v<=area&&*v>start).ok_or("E_EVIDENCE: reviewed region run outside original")?;
        observed=observed.checked_add(length).filter(|v|*v<=count).ok_or("E_EVIDENCE: reviewed region support count")?;
        window.mark(start,end,&mut selected,b)?;previous=end;
    }
    let mut extra=[0u8;1];if reader.read(&mut extra).map_err(|_|"E_EVIDENCE: invalid reviewed region compression")?!=0||reader.get_ref().total_in()!=compressed.len()as u64||observed!=count||format!("{:x}",hash.finalize())!=expected{
        return Err("E_EVIDENCE: reviewed source support has changed or is incomplete".into());
    }
    Ok(selected)
}

/// The exact source metadata receipt is independently admitted by caller.
/// Missing, unlocalized, stale, or malformed optional reviewed evidence never
/// removes ordinary visible learning support. Report only matches in this
/// actual selected source window, without claiming anatomical labels per pixel.
pub(super) fn prioritize(source:&Value,original:&str,observation:&Value,shape:&[usize],weights:&mut [f32],b:&mut Budget<'_>)->Result<Option<Value>>{
    let [1,c,th,tw]=shape else{return Err("E_INVARIANT: reviewed Artwork raster".into())};let area=th*tw;
    if weights.len()!=c*area{return Err("E_INVARIANT: reviewed Artwork objective support".into())}
    let mut candidates=source["observations"].as_array().into_iter().flatten().filter(|r|r["scope"]=="reviewed-region"&&r["sourceTable"]=="fusion_e08_region_teaching").peekable();
    if candidates.peek().is_none(){return Ok(None);}
    if area as u64>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: reviewed Artwork objective support".into());}
    let mut authority=None;let mut selected=vec![0u8;area];let mut matched=Vec::new();let mut rejected=0u64;let mut region_count=0u64;
    let mut seen=BTreeMap::new();let window=Window::new(observation,shape)?;
    for candidate in candidates{
        b.branch()?;let row=&candidate["record"];
        let pin=(&row["edition"],&row["authority"]);
        if let Some(old)=authority{if old!=pin{return Ok(Some(json!({"schema":"asterion.reviewed-artwork-region-priority/1","state":"mixed-review-authority-unapplied","claimsCanonicalTruth":false})));}}
        else{authority=Some(pin);}
        // Multiple independently reviewed terms may refer to exactly the
        // same aperture. Cache the exact compressed support and header, not
        // merely its user-readable label. Actual positive review/source
        // binding is still validated independently for each term.
        let support=&row["source_support_json"];
        if row["scope"]!="subject"||row["positive"].as_u64()!=Some(1)||row["source_sha"]!=original||hex(&row["edition"]).is_err()||hex(&row["proof"]).is_err()||
            row["authority"].as_u64().is_none_or(|v|v==0)||row["event"].as_str().is_none_or(str::is_empty)||row["term"].as_str().is_none_or(str::is_empty){rejected+=1;continue;}
        let identity=(support["runDigest"].as_str(),row["aperture"].as_str(),support["runsZlibHex"].as_str());
        if let Some((old,count))=seen.get(&identity){
            if *old!=support{rejected+=1;continue;}
            if *count>0{matched.push(json!({"term":row["term"],"aperture":row["aperture"],"reviewReceipt":row["proof"],"matchedObservedPixels":count}));}
            continue;
        }
        match decode(row,original,&window,b){
            Ok(local)=>{
                let count=local.iter().enumerate().filter(|(i,v)|**v!=0&&(0..*c).any(|k|weights[k*area+*i]>0.)).count();
                seen.insert(identity,(support,count));
                if count==0{continue;}
                region_count+=1;for (a,z) in selected.iter_mut().zip(local){*a|=z;}
                matched.push(json!({"term":row["term"],"aperture":row["aperture"],"reviewReceipt":row["proof"],"matchedObservedPixels":count}));
            },
            Err(e) if e.to_string().starts_with("E_EVIDENCE:")=>{rejected+=1;},
            Err(e)=>return Err(e),
        }
    }
    if matched.is_empty(){return Ok(if rejected==0{None}else{Some(json!({"schema":"asterion.reviewed-artwork-region-priority/1","state":"no-valid-local-support","unappliedRecords":rejected,"claimsCanonicalTruth":false}))});}
    let mut positive=0u64;let mut outside=0u64;
    for (i,&hit) in selected.iter().enumerate(){if i%4096==0{b.check()?;}
        for k in 0..*c{let weight=&mut weights[k*area+i];if *weight<=0.{continue;}
            if hit!=0{*weight+=0.5*(1.-*weight);positive+=1;}else{*weight*=0.75;outside+=1;}
        }
    }
    Ok(Some(json!({"schema":"asterion.reviewed-artwork-region-priority/1","state":"actual-reviewed-local-support","originalSha256":original,
        "reviewedApertures":region_count,"reviewedAssociations":matched,"prioritizedObservedChannels":positive,
        "otherObservedChannelsRetained":outside,"unappliedRecords":rejected,"claimsCanonicalTruth":false})))
}

/// Reuse the exact owner-reviewed source runs for local typed Character
/// occurrences, without allocating or modifying the training weight mask.
/// A reviewed term must equal a separately resolved source Character ID.
pub(super) fn matched_identities(source:&Value,original:&str,observation:&Value,shape:&[usize],weights:&[f32],identities:&[String],b:&mut Budget<'_>)->Result<Option<Value>>{
    let [1,c,th,tw]=shape else{return Err("E_INVARIANT: local Artwork typed raster".into())};let area=th.checked_mul(*tw).ok_or("E_LIMIT: local Artwork typed area")?;
    if c.checked_mul(area)!=Some(weights.len()){return Err("E_INVARIANT: local Artwork typed mask".into());}
    let rows=source["observations"].as_array().into_iter().flatten().filter(|r|r["scope"]=="reviewed-region"&&r["sourceTable"]=="fusion_e08_region_teaching");
    let mut matched=Vec::new();let mut authority=None;let mut window=None;
    for row in rows{
        b.branch()?;let record=&row["record"];let pin=(&record["edition"],&record["authority"]);
        if let Some(old)=authority{if old!=pin{return Ok(None);}}else{authority=Some(pin);}
        if !record["term"].as_str().is_some_and(|id|identities.iter().any(|candidate|candidate==id)){continue;}
        if window.is_none(){match Window::new(observation,shape){Ok(actual)=>window=Some(actual),Err(e) if e.to_string().starts_with("E_EVIDENCE:")=>return Ok(None),Err(e)=>return Err(e)}}
        match decode(record,original,window.as_ref().unwrap(),b){
            Ok(local)=>{let count=local.iter().enumerate().filter(|(i,v)|**v!=0&&(0..*c).any(|k|weights[k*area+*i]>0.)).count();
                if count>0{matched.push(json!({"identity":record["term"],"aperture":record["aperture"],"reviewReceipt":record["proof"],"matchedObservedPixels":count}));}},
            Err(e) if e.to_string().starts_with("E_EVIDENCE:")=>{},Err(e)=>return Err(e),
        }
    }
    Ok(if matched.is_empty(){None}else{Some(json!({"schema":"asterion.artwork-local-reviewed-identity-occurrence/1","originalSha256":original,"identities":matched,"claimsCanonicalTruth":false}))})
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::{io::Write,sync::atomic::AtomicBool};
    fn fixture()->Value{
        let raw=[9u8,4,7,4,3,2]; // exact source runs [9,13), [20,24), [27,29)
        let mut compressor=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::default());
        compressor.write_all(&raw).unwrap();let compressed=compressor.finish().unwrap();
        let encoded=compressed.iter().map(|b|format!("{b:02x}")).collect::<String>();
        json!({"scope":"reviewed-region","sourceTable":"fusion_e08_region_teaching","record":{
            "scope":"subject","positive":1,"term":"HC123","source_sha":"a".repeat(64),"edition":"b".repeat(64),"authority":1,
            "event":"owner-review-event","proof":"c".repeat(64),"aperture":"actual-aperture",
            "source_support_json":{"schema":SCHEMA,"encoding":ENCODING,"sourceSha256":"a".repeat(64),"sourceExtent":[5,8],
                "region":0,"aperture":"actual-aperture","sourcePixelCount":10,"runCount":3,"runDigest":format!("{:x}",Sha256::digest(raw)),
                "runsZlibHex":encoded,"actualOriginalSupport":true,"claimsCanonicalTruth":false}}})
    }
    fn window()->Value{json!({"nativeWindowPreserved":true,"window":{"sourceShape":[4,5,8],"start":[0,1,2],"validExtent":[4,3,4],"coordinateSystem":"original-source-index"}})}
    fn visibility()->Vec<f32>{let mut out=vec![0.;4*4*5];for c in 0..4{for y in 0..3{for x in 0..4{out[c*20+y*5+x]=0.7;}}}out[0]=0.;out}
    #[test]
    fn exact_original_review_intersects_native_window_without_discarding_other_visible_codes()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let first=fixture();let mut second=first.clone();second["record"]["term"]=json!("EC123");let source=json!({"observations":[first,second]});
        let mut weights=visibility();let proof=prioritize(&source,&"a".repeat(64),&window(),&[1,4,4,5],&mut weights,&mut b)?.unwrap();
        assert_eq!(proof["reviewedApertures"],1);assert_eq!(proof["reviewedAssociations"].as_array().unwrap().len(),2);
        assert_eq!(proof["prioritizedObservedChannels"],27); // 7 source intersections x 4, one hidden code
        assert_eq!(proof["otherObservedChannelsRetained"],20);assert_eq!(proof["claimsCanonicalTruth"],false);
        for (i,(a,z)) in weights.iter().zip(visibility()).enumerate(){if z==0.{assert_eq!(*a,0.);}else{
            assert!(*a>0.);let index=i%20;assert_eq!(*a>z,[0,1,2,7,8,11,12].contains(&index));}}
        Ok(())
    }
    #[test]
    fn stale_corrupt_negative_and_mixed_review_authority_never_change_original_support()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let base=visibility();let mut weights=base.clone();let mut row=fixture();row["record"]["source_support_json"]["runDigest"]=json!("f".repeat(64));
        let proof=prioritize(&json!({"observations":[row]}),&"a".repeat(64),&window(),&[1,4,4,5],&mut weights,&mut b)?.unwrap();
        assert_eq!(proof["state"],"no-valid-local-support");assert_eq!(weights,base);
        let mut negative=fixture();negative["record"]["positive"]=json!(0);
        prioritize(&json!({"observations":[negative]}),&"a".repeat(64),&window(),&[1,4,4,5],&mut weights,&mut b)?;assert_eq!(weights,base);
        let mut stale=fixture();stale["record"]["source_sha"]=json!("d".repeat(64));
        prioritize(&json!({"observations":[stale]}),&"a".repeat(64),&window(),&[1,4,4,5],&mut weights,&mut b)?;assert_eq!(weights,base);
        let mut other=fixture();other["record"]["authority"]=json!(2);
        let proof=prioritize(&json!({"observations":[fixture(),other]}),&"a".repeat(64),&window(),&[1,4,4,5],&mut weights,&mut b)?.unwrap();
        assert_eq!(proof["state"],"mixed-review-authority-unapplied");assert_eq!(weights,base);Ok(())
    }
}
