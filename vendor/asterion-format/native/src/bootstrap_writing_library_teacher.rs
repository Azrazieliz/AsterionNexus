//! Reconstruct the exact bounded self-supervised full Writer studies from
//! actual observed Unicode source windows. The original is owned by the
//! host's signed Library acquisition; do not call these author revisions
//! or independently reviewed literary assertions.
use crate::{Result,operative::{self,Budget}};
use serde_json::{json,Value};
use sha2::{Digest as _,Sha256};
use std::collections::BTreeSet;
fn hash(value:&str)->String{format!("{:x}",Sha256::digest(value.as_bytes()))}
fn pin<'a>(v:&'a Value,key:&str)->Result<&'a str>{let x=operative::field(v,key)?;crate::neutral::identity::Digest::from_str(x)?;Ok(x)}
use std::str::FromStr;
fn clean(x:&str)->bool{!x.trim().is_empty()&&x.chars().all(|c|!c.is_control()&&!matches!(c,'\u{feff}'|'\u{202a}'..='\u{202e}'|'\u{2066}'..='\u{2069}'|'\u{061c}'|'\u{200e}'|'\u{200f}'))}
fn offset(v:&Value,k:&str)->Result<u64>{v[k].as_u64().ok_or("E_EVIDENCE: source-derived Writing offset".into())}
pub(super) fn verify(proof:&Value,studies:&Value,b:&mut Budget<'_>)->Result<Value>{
    if proof["schema"]!="nexus.writing-library-derived-course/1"||operative::field(proof,"account")?.parse::<crate::neutral::identity::NamespaceId>().is_err(){
        return Err("E_EVIDENCE: source-derived Writing course".into());
    }
    pin(proof,"approval")?;pin(&proof["foundation"],"checkpointSha256")?;
    let rows=proof["rows"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual Writing source windows")?;
    let mut roots=BTreeSet::new();let mut projection=BTreeSet::new();
    let mut role:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
    for (i,row) in rows.iter().enumerate(){
        b.check()?;let source=&row["source"];let root=pin(source,"originalSha256")?;
        if !roots.insert(root.to_owned()){return Err("E_EVIDENCE: repeated original in derived Writing course".into());}
        projection.insert(pin(source,"projectionSha256")?.to_owned());
        let left_raw=operative::field(row,"prefix")?;let right_raw=operative::field(row,"target")?;
        b.charge((left_raw.len()+right_raw.len())as u64,0)?;
        if hash(left_raw)!=pin(source,"prefixSha256")?||hash(right_raw)!=pin(source,"targetSha256")?{
            return Err("E_INTEGRITY: retained literal window digest".into());
        }
        let start=offset(source,"prefixStart")?;let mid=offset(source,"targetStart")?;let end=offset(source,"targetEnd")?;
        if mid.checked_sub(start)!=Some(left_raw.len()as u64)||end.checked_sub(mid)!=Some(right_raw.len()as u64){
            return Err("E_EVIDENCE: actual adjacent source window offsets".into());
        }
        let a=operative::field(row,"first")?;let z=operative::field(row,"second")?;
        for (name,actual,origin,literal) in [("first",left_raw,start,a),("second",right_raw,mid,z)]{
            let at=usize::try_from(offset(row,&format!("{name}Start"))?.checked_sub(origin).ok_or("E_EVIDENCE: source literal start")?)?;
            let until=usize::try_from(offset(row,&format!("{name}End"))?.checked_sub(origin).ok_or("E_EVIDENCE: source literal end")?)?;
            if !clean(literal)||actual.get(at..until)!=Some(literal){
                return Err("E_EVIDENCE: exact observed source literal".into());}
        }
        if a==z{return Err("E_EVIDENCE: distinct adjacent source spans".into());}
        let length=z.chars().count();let bytes=z.len();
        let brief=format!("Continue after [{a}]; next span has {length} scalars.");
        let plan="Preserve source ordering and realize the next span.".to_owned();
        let revised=format!("Next span: {length} Unicode scalars; {bytes} UTF-8 bytes.");
        let premise=format!("Only these two exact spans are known in order: [{a}] then [{z}].");
        let (statement,label)=match i%3{
            0=>(format!("The first exact span is [{a}]."),"entailed"),
            1=>(format!("The first exact span is [{z}]."),"contradicted"),
            _=>(format!("The unseen next span after these two is [{a}]."),"unknown")
        };
        role[0].extend([brief.clone(),z.to_owned()]);
        role[1].extend([brief,plan,revised]);
        role[2].extend([premise,statement,label.to_owned()]);
        role[3].extend([format!("{z} [inserted extra text]"),z.to_owned(),format!("[{a}] then [{z}]")]);
    }
    for (i,name) in ["language","narrative","continuity","revision"].iter().enumerate(){
        if studies[*name].as_str()!=Some(role[i].join("\n").as_str()){
            return Err("E_INTEGRITY: derived Writing study diverged from exact source-grounded exercises".into());
        }
    }
    Ok(json!({"originals":roots,"projections":projection,"authorRevision":false,"literaryTruth":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn source_bound_unicode_course_requires_actual_span_and_reversible_answer()->Result<()>{
        let a="Le lac était calme.";let z="風が水面を渡った。";
        let mid=a.len()as u64;let end=mid+z.len()as u64;
        let row=json!({"source":{"originalSha256":hash(&format!("{a}{z}")),"projectionSha256":hash(&format!("{a}{z}")),
            "prefixStart":0,"targetStart":mid,"targetEnd":end,"prefixSha256":hash(a),"targetSha256":hash(z),"endOfWork":true},
            "prefix":a,"target":z,"first":a,"second":z,"firstStart":0,"firstEnd":mid,"secondStart":mid,"secondEnd":end});
        let proof=json!({"schema":"nexus.writing-library-derived-course/1","account":"11111111-1111-4111-8111-111111111111",
            "approval":"a".repeat(64),"foundation":{"checkpointSha256":"b".repeat(64)},"rows":[row]});
        let n=z.chars().count();let bytes=z.len();let brief=format!("Continue after [{a}]; next span has {n} scalars.");
        let studies=json!({"language":format!("{brief}\n{z}"),
            "narrative":format!("{brief}\nPreserve source ordering and realize the next span.\nNext span: {n} Unicode scalars; {bytes} UTF-8 bytes."),
            "continuity":format!("Only these two exact spans are known in order: [{a}] then [{z}].\nThe first exact span is [{a}].\nentailed"),
            "revision":format!("{z} [inserted extra text]\n{z}\n[{a}] then [{z}]")});
        let flag=std::sync::atomic::AtomicBool::new(false);
        let limits=crate::operative::Limits{work:1<<20,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:1<<20,branches:1024,depth:32};
        let mut b=Budget::new(limits,&flag);
        assert_eq!(verify(&proof,&studies,&mut b)?["originals"],json!([hash(&format!("{a}{z}"))]));
        let mut changed=proof.clone();changed["rows"][0]["secondStart"]=json!(0);
        assert!(verify(&changed,&studies,&mut b).is_err());
        let mut changed=studies.clone();changed["continuity"]=json!("invented label");
        assert!(verify(&proof,&changed,&mut b).is_err());
        Ok(())
    }
}
