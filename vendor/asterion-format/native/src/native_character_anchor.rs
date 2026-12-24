//! The verified canonical slot is the only source for a Character's first
//! appearance observation. Reopen it through the same authenticated image
//! reader the host uses. Its small comparison tensor does not replace the
//! original or count as a full-resolution regional survey.
use super::*;

pub(crate) fn verify(parent:&Arc<Reader>,record:Value,first:&Value,b:&mut Budget<'_>)->Result<()>{
    b.check()?;
    if parent.authority()!=AuthorityState::Authorized||
        parent.manifest().manifest.profile!=Some(Profile::Knowledge(1))||
        record["id"]!=first["resource"]||record["payload"]["sha256"]!=first["sha256"]||
        first["sha256"]!=first["canonicalResourceSha256"]{
        return Err("E_IDENTITY: verified canonical Character resource required".into())
    }
    let info=&record["payload"];
    let codec=match info["mime"].as_str(){
        Some("image/png")=>"png",Some("image/jpeg")=>"jpeg",Some("image/webp")=>"webp",
        Some("image/tiff")=>"tiff",Some("image/bmp"|"image/x-ms-bmp")=>"bmp",
        _=>return Err("E_UNSUPPORTED: canonical Character still-image codec".into())
    };
    let size=info["size"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: canonical image extent")?;
    b.charge(4096*16,0)?;
    let remaining=b.limits.work.checked_sub(b.work).ok_or("E_LIMIT: canonical projection work")?;
    let q=json!({"operation":"conditionImage","codec":codec,"conditioningChannels":4,"conditioningExtent":[32,32],
        "maximumSourceBytes":size,"maximumPixels":remaining-remaining/2});
    let snapshot=PackageSnapshot::new(Arc::clone(parent));
    let projection=project_original(&snapshot,record,None,&q,b,None)?;
    check(&projection,size,first)?;
    b.check()
}

fn check(projection:&Value,size:u64,first:&Value)->Result<()>{
    let native=&projection["native"];
    let op=&native["conditioning"];
    let px=&projection["pixels"];
    if projection["sourceSha256"]!=first["sha256"]||native["originalResourcePreserved"]!=true||
        native["presentationOrientationApplied"]!=true||op["filter"]!="lanczos3"||
        op["canonicalRepresentationReplaced"]!=false||!op["globalOutputGrid"].is_null()||
        op["sourceWindow"]!=json!([0,0,native["width"],native["height"]])||px["shape"]!=json!([1,4,32,32]){
        return Err("E_EVIDENCE: full-frame signed canonical projection required".into())
    }
    // Earlier signed studies did not carry the decoder annotation. Their
    // original bytes are checked identically and never silently re-projected.
    if let Some(claim)=first.get("canonicalSource"){
        if claim!=&json!({"width":native["width"],"height":native["height"],"bytes":size,
            "mime":native["mime"],"sampler":op["implementation"]}){
            return Err("E_INTEGRITY: canonical projection descriptor changed".into())
        }
    }
    let values=px["values"].as_array().filter(|r|r.len()==4096).ok_or("E_SHAPE: canonical RGBA comparison")?;
    let claimed=decode_hex::<4096>(operative::field(first,"rgba")?)?;
    for (i,&code) in claimed.iter().enumerate(){
        let sample=values[(i%4)*1024+i/4].as_f64().filter(|x|(-1.0..=1.0).contains(x))
            .ok_or("E_TYPE: canonical RGBA value")?;
        if ((sample+1.)*127.5).round()as u8!=code||i%4==3&&code!=255{
            return Err("E_EVIDENCE: first Character view differs from its complete canonical projection".into())
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn canonical_anchor_cannot_substitute_samples_window_or_source_descriptor(){
        let mut first=json!({"sha256":"1".repeat(64),"rgba":"ff8000ff".repeat(1024)});
        let mut projection=json!({"sourceSha256":first["sha256"],"native":{"width":9000,"height":6000,
            "mime":"image/png","originalResourcePreserved":true,"presentationOrientationApplied":true,
            "conditioning":{"filter":"lanczos3","implementation":"native-png","globalOutputGrid":null,
                "canonicalRepresentationReplaced":false,"sourceWindow":[0,0,9000,6000]}},
            "pixels":{"shape":[1,4,32,32],"values":(0..4096).map(|i|[1.,0.,-1.,1.][i/1024]).collect::<Vec<_>>()}});
        assert!(check(&projection,7000,&first).is_ok());
        first["canonicalSource"]=json!({"width":9000,"height":6000,"bytes":7000,"mime":"image/png","sampler":"native-png"});
        assert!(check(&projection,7000,&first).is_ok());
        assert!(check(&projection,7001,&first).is_err());
        projection["native"]["conditioning"]["sourceWindow"][0]=json!(1);
        assert!(check(&projection,7000,&first).is_err());
        projection["native"]["conditioning"]["sourceWindow"][0]=json!(0);
        projection["pixels"]["values"][1024]=json!(-0.7);
        assert!(check(&projection,7000,&first).is_err());
    }
}
