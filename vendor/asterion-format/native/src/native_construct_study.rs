//! Revision custody for the existing study writer. Only Artist uses a
//! comparison pair held out at the end of the teaching roster. It must stay
//! there at exactly the same recording identities after every extension.
use super::*;

// Compact, in-band only. No locator, run, path, offset or host capability
// can be smuggled in this form. The writer also checks the typed digest of
// the materialized chunk against the expectedDigest below.
pub(super) fn motion_bytes(q:&Value,limits:ReadLimits,budget:&mut operative::Budget<'_>)->Result<Vec<u8>>{
    let text=operative::field(q,"motionHex")?.as_bytes();
    let expected=operative::field(q,"expectedSha256")?;
    let _:Digest=operative::field(q,"expectedDigest")?.parse()?;
    let length=text.len()/2;
    if q.as_object().is_none_or(|r|r.len()!=4)||q["kind"]!=6||length==0||text.len()%2!=0||
        length as u64>limits.raw_record_bytes||length as u64>budget.limits.memory_bytes/8{
        return Err("E_LIMIT: exact inline Motion descriptor extent".into())
    }
    let digit=|v:u8|match v{b'0'..=b'9'=>Ok(v-b'0'),b'a'..=b'f'=>Ok(v-b'a'+10),_=>Err("E_TYPE: lowercase Motion octet")};
    let mut data=Vec::new();data.try_reserve_exact(length)?;
    let mut hash=Sha256::new();
    for page in text.chunks(65536){
        budget.charge(page.len()as u64*5,0)?;
        let start=data.len();
        for pair in page.chunks_exact(2){data.push((digit(pair[0])?<<4)|digit(pair[1])?);}
        hash.update(&data[start..]);
    }
    if format!("{:x}",hash.finalize())!=expected{return Err("E_INTEGRITY: Motion bytes changed".into())}
    Ok(data)
}

pub(super) fn originals(profile:Profile,prev:&Value,next:&Value,before:&[Value],after:&[Value],
                        budget:&mut operative::Budget<'_>)->Result<bool>{
    if matches!(profile,Profile::Knowledge(3|4)){
        let prior=&prev["evaluation"]["survey"]["illumination"];
        let revised=&next["evaluation"]["survey"]["illumination"];
        if let Some(controls)=prior.get("controls"){
            if controls.as_array().is_none_or(|a|a.len()!=2||a[0]==a[1])||controls!=&revised["controls"]{
                return Err("E_EVIDENCE: preserve the exact earlier lighting controls".into())
            }
        }
    }
    if profile==Profile::Knowledge(3){
        let old=&prev["evaluation"]["survey"];let revised=&next["evaluation"]["survey"];
        let before=prev["surveys"].as_array().map(Vec::as_slice).unwrap_or_default();
        let after=next["surveys"].as_array().map(Vec::as_slice).unwrap_or_default();
        let mut controls=BTreeSet::<String>::new();
        if let Some(held)=old["themeDetailPartition"]["heldRoots"].as_array(){
            for root in held{
                let root=root.as_str().ok_or("E_EVIDENCE: earlier Theme detail control")?;
                if !controls.insert(root.to_owned())||!before.iter().any(|r|r["sha256"]==root){
                    return Err("E_EVIDENCE: changed earlier Theme detail control".into())}
            }
        }else if let Some(index)=old["selectionIndex"].as_u64(){
            let row=before.get(usize::try_from(index)?).ok_or("E_EVIDENCE: prior Theme detail control index")?;
            controls.insert(operative::field(row,"sha256")?.to_owned());
        }
        if !controls.is_empty(){
            let partition=&revised["themeDetailPartition"];
            if partition["schema"]!="asterion.k03-detail-partition/1"||partition["priorControlsUsedForFitting"]!=false||
                partition["earlierControlsNonRegressed"]!=true{
                return Err("E_EVIDENCE: Theme detail revision lacks the retained independent control partition".into())
            }
            let held=partition["heldRoots"].as_array().ok_or("E_EVIDENCE: complete Theme regional control roster")?;
            let mut seen=BTreeSet::new();
            for root in held{
                let root=root.as_str().ok_or("E_EVIDENCE: Theme control source")?;
                if !seen.insert(root)||!after.iter().any(|r|r["sha256"]==root){return Err("E_EVIDENCE: missing or duplicate Theme regional control".into())}
            }
            if controls.iter().any(|root|!seen.contains(root.as_str())){return Err("E_EVIDENCE: earlier Theme control disappeared".into())}
            if partition["newDistinctControl"]==true{
                let selected=operative::field(partition,"selectedRoot")?;
                let fit=partition["fitRoots"].as_array().ok_or("E_EVIDENCE: complete Theme detail fit sources")?;
                let mut distinct=BTreeSet::new();
                if controls.contains(selected)||!seen.contains(selected)||fit.len()<2||fit.iter().any(|r|
                    r.as_str().is_none_or(|v|seen.contains(v)||!distinct.insert(v)||!after.iter().any(|row|row["sha256"]==v))){
                    return Err("E_EVIDENCE: Theme held-out and teaching sources overlap".into())
                }
            }
        }
    }
    if profile==Profile::Knowledge(6){
        let a=&prev["evaluation"]["motion"];let z=&next["evaluation"]["motion"];
        if a["clockHz"]!=z["clockHz"]||a.get("regionMask").map_or(Some(65535),Value::as_u64)!=
            z.get("regionMask").map_or(Some(65535),Value::as_u64){
            return Err("E_CONFLICT: preserve the original Motion study clock and regions".into())
        }
        if next.get("previewRoster").is_some(){
            let resource=&next["previewRoster"];
            if prev.get("previewRoster").is_some()&&prev["previewRoster"]["resource"]!=resource["resource"]{
                return Err("E_CONFLICT: preserve the signed Motion preview resource identity".into())
            }
            if resource["schema"]!="asterion.motion-preview-roster/1"||resource["frames"]!=after.len()||
                resource["stride"]!=4096||resource["sourceTrackingEvidence"]!=false||
                resource["bytes"].as_u64()!=Some((after.len()as u64).checked_mul(4096).ok_or("E_LIMIT: Motion preview resource")?)||
                after.len()<before.len(){return Ok(false)}
            for (i,row) in after.iter().enumerate(){
                budget.charge(4096,0)?;
                if crate::knowledge_media::compact_motion_preview(row)?!=*row{return Ok(false)}
                if i<before.len()&&!crate::knowledge_media::same_motion_preview(&before[i],row)?{return Ok(false)}
            }
            return Ok(true)
        }
        if prev.get("previewRoster").is_some(){return Ok(false)}
    }
    if profile!=Profile::Knowledge(5)||prev["schema"]!="asterion.artist-contrast/1"{
        if next["independentStudy"]==true&&matches!(profile,Profile::Knowledge(2..=4)){
            let held=if profile==Profile::Knowledge(2){2}else{1};
            return Ok(before.len()>=held&&after.len()>=before.len()&&
                after.starts_with(&before[..before.len()-held])&&after.ends_with(&before[before.len()-held..]))
        }
        return Ok(after.starts_with(before))
    }
    if prev["schema"]!=next["schema"]||before.len()<6||before.len()%2!=0||after.len()<before.len()||after.len()%2!=0{
        return Ok(false)
    }
    if before==after{return Ok(true)}
    let first_new=before.len()-2;
    let selector=after.len()-2;
    let held=&next["evaluation"]["artist"]["selectionSha256"];
    if held!=&json!([before[first_new]["sha256"],before[first_new+1]["sha256"]]){return Ok(false)}
    let mut hashes=BTreeSet::new();let mut ids=BTreeSet::new();
    for (i,row) in after.iter().enumerate(){
        budget.charge(2048,0)?;
        let digest=operative::field(row,"sha256")?;
        let Some(bytes)=row["bytes"].as_u64().filter(|v|*v>=44)else{return Ok(false)};
        let Some(ordinal)=row["sourceOrdinal"].as_u64().filter(|v|*v<after.len()as u64)else{return Ok(false)};
        if ordinal%2!=i as u64%2||i%2==1&&after[i-1]["sourceOrdinal"]!=ordinal-1||
            !ids.insert(ordinal)||!hashes.insert(digest)||digest.len()!=64||
            !digest.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))||
            row.as_object().is_none_or(|r|r.len()!=3+i%2)||
            (if i%2==1{row["attribution"]!=before[1]["attribution"]||
                row["attribution"].as_str().is_none_or(|s|s.trim().is_empty())}else{row.get("attribution").is_some()}){
            return Ok(false)
        }
        let old=if i<first_new{i}else if i>=selector{first_new+(i-selector)}else{
            // Fresh pairs are allocated after every old identity, including
            // the comparison pair. They may not inherit a displaced slot.
            if ordinal!=(before.len()+i-first_new)as u64{return Ok(false)}
            continue
        };
        let prior=&before[old];
        if prior["sha256"]!=row["sha256"]||prior["attribution"]!=row["attribution"]||
            prior.get("sourceOrdinal").map_or(Some(old as u64),Value::as_u64)!=Some(ordinal){
            return Ok(false)
        }
        if let Some(wave)=prior.get("wave"){
            // Historical inline studies are upgraded through the same
            // SHA-256 and length, not by discarding the old wave witness.
            let Some(hex)=wave.as_str().filter(|v|v.len()<=131072&&Some(v.len()as u64)==bytes.checked_mul(2))else{return Ok(false)};
            if prior.as_object().is_none_or(|r|r.len()!=2+i%2){return Ok(false)}
            budget.charge(bytes*12,0)?;
            let mut sha=Sha256::new();
            for pair in hex.as_bytes().chunks_exact(2){
                let value=u8::from_str_radix(std::str::from_utf8(pair)?,16)?;
                sha.update([value]);
            }
            if format!("{:x}",sha.finalize())!=digest{return Ok(false)}
        }else{
            let mut expected=prior.clone();
            expected["sourceOrdinal"]=json!(ordinal);
            if &expected!=row{return Ok(false)}
        }
    }
    Ok(true)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn compact_motion_is_exact_and_cannot_switch_to_a_host_path(){
        let cancel=AtomicBool::new(false);let mut b=operative::Budget::new(operative::Limits::default(),&cancel);
        let raw=[0,0,1,255,191,7];
        let mut q=json!({"kind":6,"expectedDigest":Digest::chunk(ChunkKind::NATIVE,&raw).to_string(),
            "expectedSha256":format!("{:x}",Sha256::digest(raw)),"motionHex":"000001ffbf07"});
        assert_eq!(motion_bytes(&q,ReadLimits::default(),&mut b).unwrap(),raw);
        q["path"]=json!("not-an-authorized-location");
        assert!(motion_bytes(&q,ReadLimits::default(),&mut b).is_err());
        q.as_object_mut().unwrap().remove("path");
        q["motionHex"]=json!("000001ffbf08");
        assert!(motion_bytes(&q,ReadLimits::default(),&mut b).is_err());
        q["motionHex"]=json!("000001ffbf0");
        assert!(motion_bytes(&q,ReadLimits::default(),&mut b).is_err());
    }

    fn study(rows:&[Value])->Value{
        let n=rows.len();
        json!({"schema":"asterion.artist-contrast/1","evaluation":{"artist":{"selectionSha256":[
            rows[n-2]["sha256"],rows[n-1]["sha256"]]}}})
    }
    fn row(i:u64)->Value{
        let mut r=json!({"sha256":format!("{i:064x}"),"sourceOrdinal":i,"bytes":350});
        if i%2==1{r["attribution"]=json!("A");}
        r
    }
    fn preserved(old:&[Value],new:&[Value])->bool{
        let cancel=AtomicBool::new(false);
        let mut b=operative::Budget::new(operative::Limits::default(),&cancel);
        originals(Profile::Knowledge(5),&study(old),&study(new),old,new,&mut b).unwrap()
    }
    #[test]
    fn only_insertion_before_the_unchanged_selection_pair_is_admissible(){
        let old=(0..6).map(row).collect::<Vec<_>>();
        let mut next=[0,1,2,3,6,7,4,5].map(row);
        assert!(preserved(&old,&next));
        let third=[0,1,2,3,6,7,8,9,4,5].map(row);
        assert!(preserved(&next,&third));
        assert!(!preserved(&old,&[0,1,2,3,4,5,6,7].map(row)));
        next[7]["bytes"]=json!(351);
        assert!(!preserved(&old,&next));
        next[7]=row(5);next[2]["sha256"]=next[6]["sha256"].clone();
        assert!(!preserved(&old,&next));
    }
}
