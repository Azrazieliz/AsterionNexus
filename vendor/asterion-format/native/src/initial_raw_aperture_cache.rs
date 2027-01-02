use super::*;
// Exact lossless numerical readout, scoped to the enrolled host's private
// Review-only raw acquisition. It is not a new supervised source or model.
// The host retains and signs the actual native output with the original
// SHA/extent and exact encoder edition, and rechecks original availability
// before reuse. No previously reviewed labels or source partition are cached.
const FIELD_SCHEMA:&str="asterion.e08-raw-original-field/1";
pub(super) fn encode_field(field:&Tensor,extent:[u64;2],sha:&str,edition:&str,b:&mut Budget<'_>)->Result<Value>{
    let bytes=field.values.len().checked_mul(4).ok_or("E_LIMIT: raw field bytes")?;
    if (bytes as u64).checked_mul(4).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact retained raw field".into())}
    b.charge(bytes as u64*4,0)?;
    let mut raw=Vec::with_capacity(bytes);
    for f in &field.values{if !f.is_finite(){return Err("E_NUMERIC: cached raw field".into())}raw.extend(f.to_le_bytes());}
    let mut bits=String::with_capacity(bytes*2);
    use std::fmt::Write as _;
    for byte in &raw{write!(&mut bits,"{byte:02x}")?;}
    Ok(json!({"schema":FIELD_SCHEMA,"edition":edition,"source":sha,"extent":extent,"shape":field.shape,
        "fieldSha256":hash(&raw),"float32LittleEndianHex":bits,"reviewOnly":true,"canonicalWrite":false}))
}
pub(super) fn decode_field(page:&Value,extent:[u64;2],sha:&str,edition:&str,shape:[usize;4],b:&mut Budget<'_>)->Result<Tensor>{
    if page["schema"]!=FIELD_SCHEMA||page["source"]!=sha||page["edition"]!=edition||
       page["extent"]!=json!(extent)||page["shape"]!=json!(shape)||page["reviewOnly"]!=true||page["canonicalWrite"]!=false{
        return Err("E_STALE: exact cached original feature scope".into())
    }
    let count=shape.iter().try_fold(1usize,|a,n|a.checked_mul(*n)).ok_or("E_LIMIT: retained raw field shape")?;
    let bytes=count.checked_mul(4).ok_or("E_LIMIT: retained raw field length")?;
    let wire=operative::field(page,"float32LittleEndianHex")?;
    if wire.len()!=bytes.checked_mul(2).ok_or("E_LIMIT: retained raw field wire")?{
        return Err("E_SHAPE: retained raw field wire".into())
    }
    if (bytes as u64).checked_mul(2).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: retained raw field decode".into())}
    b.charge(bytes as u64*4,0)?;
    let mut raw=Vec::with_capacity(bytes);
    for pair in wire.as_bytes().chunks_exact(2){
        if !pair.iter().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')){return Err("E_TYPE: retained raw field hex".into())}
        raw.push(u8::from_str_radix(std::str::from_utf8(pair)?,16)?);
    }
    if hash(&raw)!=digest(&page["fieldSha256"])?{return Err("E_INTEGRITY: retained raw field changed".into())}
    let mut values=Vec::with_capacity(count);
    for bytes in raw.chunks_exact(4){
        let f=f32::from_le_bytes(bytes.try_into()?);
        if !f.is_finite(){return Err("E_NUMERIC: retained raw field".into())}
        values.push(f);
    }
    Tensor::new(shape.to_vec(),values)
}

/// Read one exact enrolled host-signed manifest member under the existing
/// raw checkpoint's private journal grant. Neither a caller-supplied path
/// nor a lossy independently fitted cohort crosses the ABI.
fn read_exact_page(root:&std::path::Path,descriptor:&Value,b:&mut Budget<'_>)->Result<Value>{
    use std::io::Read;
    let sha=digest(&descriptor["pageSha256"])?;
    let bytes=descriptor["pageBytes"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: exact reviewed page extent")?;
    if bytes>b.limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: exact reviewed page read window".into())}
    let path=root.join(format!("e08-raw-fit-{sha}.json"));
    let meta=std::fs::symlink_metadata(&path)?;
    if !meta.file_type().is_file()||meta.len()!=bytes{return Err("E_INTEGRITY: exact reviewed page changed extent or type".into())}
    b.charge(bytes.checked_mul(3).ok_or("E_LIMIT: exact reviewed page work")?,bytes)?;
    let mut raw=Vec::new();raw.try_reserve_exact(usize::try_from(bytes)?)?;raw.resize(usize::try_from(bytes)?,0);
    let mut file=std::fs::File::open(path)?;
    for v in raw.chunks_mut(64<<10){b.check()?;file.read_exact(v)?;}
    let mut extra=[0u8;1];if file.read(&mut extra)?!=0||hash(&raw)!=sha{return Err("E_INTEGRITY: exact reviewed page digest".into())}
    let previous=b.limits.memory_bytes;
    b.limits.memory_bytes=previous-bytes;
    let parsed=parse(&raw,b);
    b.limits.memory_bytes=b.limits.memory_bytes.checked_add(bytes).ok_or("E_LIMIT: reviewed page buffer release")?;
    parsed
}
pub(super) fn read_original_page(root:&std::path::Path,descriptor:&Value,b:&mut Budget<'_>)->Result<Value>{
    let value=read_exact_page(root,descriptor,b)?;
    if value["source"]!=descriptor["source"]||value["qualificationGroup"]!=descriptor["qualificationGroup"]||
        value["partition"]!=descriptor["partition"]||value.get("cachedField").is_none()||value.get("recognition").is_some(){
        return Err("E_INTEGRITY: enrolled reviewed page scope changed".into())}
    Ok(value)
}


/// Exact signed weak-semantic projection pages are a separate contract,
/// not a reviewed-region or negative-label record. A compact manifest binds
/// original identity, source cohort and region projection before decoding.
pub(super) fn read_semantic_page(root:&std::path::Path,descriptor:&Value,b:&mut Budget<'_>)->Result<Value>{
    let value=read_exact_page(root,descriptor,b)?;
    for key in ["source","group","partition","projectionDigest"]{
        if value[key]!=descriptor[key]{return Err("E_INTEGRITY: enrolled semantic page scope changed".into())}
    }
    // Existing interrupted v1 jobs retain the original signed page digest
    // and may reopen. Every newly admitted v2 manifest additionally pins
    // the complete provenance descriptor rather than trusting a separate
    // compact subset; unknown versions fail closed.
    let version=if descriptor["custodyVersion"].is_null(){1}else{descriptor["custodyVersion"].as_u64().ok_or("E_SCOPE: semantic page custody version")?};
    if !(1..=2).contains(&version){return Err("E_SCOPE: semantic page custody version".into())}
    for key in ["raster","location","duplicateGroup","artistGroup","publisherGroup","unresolvedArtistGroups","publicationGroups","perceptualHash","qualificationHeldExposed"]{
        if (version==2||descriptor.get(key).is_some())&&value[key]!=descriptor[key]{return Err("E_INTEGRITY: enrolled semantic page provenance changed".into())}
    }
    if value.get("projection").is_none()||value.get("cachedField").is_some()||value.get("recognition").is_some(){
        return Err("E_SCOPE: exact weak-semantic projection page".into())
    }
    Ok(value)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn semantic_page_exposure_marker_is_exact_paged_custody()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let source="a".repeat(64);let directory=tempfile::tempdir()?;
        let original=json!({"source":source,"group":source,"partition":"held","projectionDigest":source,
            "projection":{},"qualificationHeldExposed":true});
        let raw=serde_json::to_vec(&original)?;let sha=hash(&raw);
        std::fs::write(directory.path().join(format!("e08-raw-fit-{sha}.json")),&raw)?;
        let mut descriptor=json!({"source":source,"group":source,"partition":"held","projectionDigest":source,
            "pageSha256":sha,"pageBytes":raw.len(),"custodyVersion":2,"qualificationHeldExposed":true});
        assert_eq!(read_semantic_page(directory.path(),&descriptor,&mut b)?,original);
        descriptor["qualificationHeldExposed"]=json!(false);
        assert!(read_semantic_page(directory.path(),&descriptor,&mut b).is_err());
        descriptor.as_object_mut().unwrap().remove("qualificationHeldExposed");
        assert!(read_semantic_page(directory.path(),&descriptor,&mut b).is_err());
        Ok(())
    }
    #[test]fn signed_page_descriptor_reopens_exact_original_and_rejects_changed_group_or_payload()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let source="a".repeat(64);let folder=tempfile::tempdir()?;
        let original=json!({"source":source,"qualificationGroup":source,"partition":"study","cachedField":{"example":"retained actual field"}});
        let raw=serde_json::to_vec(&original)?;let sha=hash(&raw);
        let path=folder.path().join(format!("e08-raw-fit-{sha}.json"));
        std::fs::write(&path,&raw)?;
        let mut descriptor=json!({"source":source,"qualificationGroup":source,"partition":"study","pageSha256":sha,"pageBytes":raw.len()});
        assert_eq!(read_original_page(folder.path(),&descriptor,&mut b)?,original);
        descriptor["partition"]=json!("held");
        assert!(read_original_page(folder.path(),&descriptor,&mut b).is_err());
        descriptor["partition"]=json!("study");
        let mut changed=raw.clone();changed[0]=b'[';std::fs::write(&path,&changed)?;
        assert!(read_original_page(folder.path(),&descriptor,&mut b).is_err());
        Ok(())
    }
    #[test]fn signed_semantic_page_reopens_exact_projection_and_group()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let folder=tempfile::tempdir()?;
        let page=json!({"source":"a".repeat(64),"group":"b".repeat(64),"partition":"study","projectionDigest":"c".repeat(64),
            "raster":"d".repeat(64),"location":"e".repeat(64),"duplicateGroup":"f".repeat(64),
            "unresolvedArtistGroups":["1".repeat(64),"2".repeat(64)],"publicationGroups":["b".repeat(64),"c".repeat(64)],"perceptualHash":"abcd","projection":{"regions":[]}});
        let raw=serde_json::to_vec(&page)?;let sha=hash(&raw);
        let path=folder.path().join(format!("e08-raw-fit-{sha}.json"));std::fs::write(&path,&raw)?;
        let mut descriptor=json!({"source":page["source"],"group":page["group"],"partition":page["partition"],"projectionDigest":page["projectionDigest"],"pageSha256":sha,"pageBytes":raw.len()});
        assert_eq!(read_semantic_page(folder.path(),&descriptor,&mut b)?,page);
        descriptor["group"]=json!("d".repeat(64));
        assert!(read_semantic_page(folder.path(),&descriptor,&mut b).is_err());
        descriptor["group"]=page["group"].clone();
        descriptor["custodyVersion"]=json!(2);
        // Missing optional provenance in a new v2 manifest is not a
        // license to fall back to the older page admission contract.
        assert!(read_semantic_page(folder.path(),&descriptor,&mut b).is_err());
        for key in ["raster","location","duplicateGroup","unresolvedArtistGroups","publicationGroups","perceptualHash"]{descriptor[key]=page[key].clone();}
        assert_eq!(read_semantic_page(folder.path(),&descriptor,&mut b)?,page);
        descriptor["unresolvedArtistGroups"].as_array_mut().unwrap().reverse();
        assert!(read_semantic_page(folder.path(),&descriptor,&mut b).is_err());
        descriptor["unresolvedArtistGroups"]=page["unresolvedArtistGroups"].clone();
        descriptor["publicationGroups"].as_array_mut().unwrap().pop();
        assert!(read_semantic_page(folder.path(),&descriptor,&mut b).is_err());
        descriptor["publicationGroups"]=page["publicationGroups"].clone();
        let mut changed=raw.clone();changed[0]=b'[';std::fs::write(path,&changed)?;
        assert!(read_semantic_page(folder.path(),&descriptor,&mut b).is_err());
        Ok(())
    }
    #[test]fn retained_field_reuses_exact_acquired_float_bits_and_rejects_changed_source_or_edition()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let source="a".repeat(64);let edition="b".repeat(64);
        let tensor=Tensor::new(vec![1,2,1,2],vec![1.0,-0.0,0.125,-0.75])?;
        let mut page=encode_field(&tensor,[3,5],&source,&edition,&mut b)?;
        let restored=decode_field(&page,[3,5],&source,&edition,[1,2,1,2],&mut b)?;
        assert_eq!(tensor.values.iter().map(|f|f.to_bits()).collect::<Vec<_>>(),restored.values.iter().map(|f|f.to_bits()).collect::<Vec<_>>());
        assert!(decode_field(&page,[3,6],&source,&edition,[1,2,1,2],&mut b).is_err());
        assert!(decode_field(&page,[3,5],&source,&source,[1,2,1,2],&mut b).is_err());
        page["float32LittleEndianHex"]=json!("0".repeat(32));
        assert!(decode_field(&page,[3,5],&source,&edition,[1,2,1,2],&mut b).is_err());
        Ok(())
    }
}
