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

#[cfg(test)]
mod tests{
    use super::*;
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
