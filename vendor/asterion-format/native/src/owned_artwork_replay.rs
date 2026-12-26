//! Revisit the actual original native tile where the codec's reconstruction
//! objective was difficult. This is teaching evidence, not independent quality.
use crate::Result;
use serde_json::{json,Value};

pub(crate) const POLICY:&str="asterion.artwork-localized-reconstruction-replay/1";
fn sha(v:&Value)->Option<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
pub(crate) fn observation(sample:&Value,stage:&Value,loss:f64,view:Option<&str>)->Option<Value>{
    if stage["graph"]!="codec"||sample["partition"]!="construction"||!loss.is_finite()||loss<0.0{return None}
    let view=view.filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))?;
    let source=sample["preparation"].as_array()?.iter().find(|r|r["fields"]["media"]=="/media"&&r["sourceObservation"]["nativeWindowPreserved"]==true&&r["sourceObservation"]["artworkScale"]=="detail")?;
    let observed=&source["sourceObservation"];let selection=&observed["selection"];
    if selection["artworkResolvedSchedule"]!="role-scale-rotation/3"||selection["artworkVisitSchedule"]!="role-scale-rotation/1"||selection["artworkTextureRequired"]!=true||observed["textureConditioning"]["targetIsOriginal"]!=true{return None}
    let original=sha(&observed["sha256"])?;
    if !sample["evidence"].as_array()?.contains(&json!(original)){return None}
    let revision=sha(&sample["sourceRevision"])?;
    let mut result=json!({"schema":POLICY,"sourceSha256":original,"sourceRevision":revision,"operation":source["operation"].as_str()?,
        "visitSeed":selection["artworkVisitSeed"].as_u64()?,"detailEpoch":selection["artworkVisitEpoch"].as_u64()?,
        "selectedWindow":observed["selectedWindow"].as_u64()?,"preparedViewDigest":view,"reconstructionLoss":loss});
    if let Some(prior)=sample.get("artworkLocalizedReplay"){
        if prior["preparedViewDigest"]==view&&prior["sourceSha256"]==original&&prior["sourceRevision"]==revision&&
            prior["reconstructionLoss"].as_f64().is_some_and(|v|v.is_finite()&&v>=0.0){
            result["pairedPriorReconstructionLoss"]=prior["reconstructionLoss"].clone();
        }
    }
    Some(result)
}
/// Current construction authority and actual original media are checked by
/// the caller before resolution. No stale evidence, caller pixels or changed
/// preparation operation can replace the existing source teacher.
pub(crate) fn select(plan:&Value,source:&Value,revision:&str,operation:&str,selection:&Value,role:&str,ordinal:u64)->Result<Option<(u64,Value)>>{
    if plan.is_null()||role!="codec"||selection["artworkVisitSchedule"]!="role-scale-rotation/3"{return Ok(None)}
    if plan["schema"]!=POLICY||plan["sourceRevision"]!=revision{return Ok(None)}
    let Some(original)=sha(&source["sha256"])else{return Ok(None)};
    let Some(row)=plan["views"].get(original)else{return Ok(None)};
    if row["schema"]!=POLICY||row["sourceSha256"]!=original||row["sourceRevision"]!=revision||
        row["operation"]!=operation||row["visitSeed"]!=selection["artworkVisitSeed"]||sha(&row["preparedViewDigest"]).is_none()||
        row["reconstructionLoss"].as_f64().is_none_or(|v|!v.is_finite()||v<0.)||row["selectedWindow"].as_u64().is_none(){return Err("E_INTEGRITY: localized Artwork replay source".into())}
    let epoch=row["detailEpoch"].as_u64().and_then(|v|v.checked_mul(2)).and_then(|v|v.checked_add(ordinal&1))
        .ok_or("E_LIMIT: exact localized Artwork replay epoch")?;
    Ok(Some((epoch,row.clone())))
}
pub(crate) fn verify(row:&Value,receipts:&[Value])->Result<()>{
    let observed=receipts.iter().find(|r|r["operation"]==row["operation"]&&r["sourceObservation"]["sha256"]==row["sourceSha256"]&&r["fields"]["media"]=="/media")
        .map(|r|&r["sourceObservation"]).ok_or("E_EVIDENCE: localized Artwork replay teacher")?;
    if observed["selectedWindow"]!=row["selectedWindow"]||observed["nativeWindowPreserved"]!=true||observed["artworkScale"]!="detail"||
        observed["selection"]["artworkVisitEpoch"]!=row["detailEpoch"]||observed["selection"]["artworkVisitSeed"]!=row["visitSeed"]{
        return Err("E_INTEGRITY: localized prior original window did not reopen".into());
    }Ok(())
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn source_bound_exact_local_replay(){
        let sha="a".repeat(64);let revision="b".repeat(64);let view="c".repeat(64);
        let source=json!({"sha256":sha,"nativeWindowPreserved":true,"artworkScale":"detail","selectedWindow":17,
            "textureConditioning":{"targetIsOriginal":true},"selection":{"artworkResolvedSchedule":"role-scale-rotation/3","artworkVisitSchedule":"role-scale-rotation/1",
            "artworkTextureRequired":true,"artworkVisitSeed":42,"artworkVisitEpoch":5}});
        let receipt=json!({"operation":"prepare","fields":{"media":"/media"},"sourceObservation":source});
        let sample=json!({"partition":"construction","sourceRevision":revision,"evidence":[sha],"preparation":[receipt]});
        let row=observation(&sample,&json!({"graph":"codec"}),0.7,Some(&view)).unwrap();
        let plan=json!({"schema":POLICY,"sourceRevision":revision,"views":{(sha.clone()):row}});
        let selection=json!({"artworkVisitSchedule":"role-scale-rotation/3","artworkVisitSeed":42});
        for ordinal in [0,1,123,456]{
            let (epoch,r)=select(&plan,&source,&revision,"prepare",&selection,"codec",ordinal).unwrap().unwrap();
            assert_eq!(epoch/2,5);assert_eq!((epoch^ordinal)&1,0);verify(&r,&[receipt.clone()]).unwrap();
        }
        assert!(select(&plan,&json!({"sha256":"d".repeat(64)}),&revision,"prepare",&selection,"codec",0).unwrap().is_none());
        assert!(select(&plan,&source,&revision,"other",&selection,"codec",0).is_err());
        assert!(select(&plan,&source,&revision,"prepare",&selection,"native-conditioning",0).unwrap().is_none());
        let mut paired=sample.clone();paired["artworkLocalizedReplay"]=row.clone();
        let same=observation(&paired,&json!({"graph":"codec"}),0.4,Some(&view)).unwrap();
        assert_eq!(same["pairedPriorReconstructionLoss"],0.7);
        assert!(observation(&paired,&json!({"graph":"codec"}),0.4,Some(&"d".repeat(64))).unwrap().get("pairedPriorReconstructionLoss").is_none());
        let mut wrong=receipt.clone();wrong["sourceObservation"]["selectedWindow"]=json!(18);
        assert!(verify(&row,&[wrong]).is_err());
        let mut test=sample.clone();test["partition"]=json!("sealed");assert!(observation(&test,&json!({"graph":"codec"}),0.7,Some(&view)).is_none());
    }
}
