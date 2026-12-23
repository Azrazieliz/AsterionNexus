//! Compact, exact host staging transport. Only the authenticated host
//! supplies this file. The signed plan still determines every typed chunk,
//! raw hash, position and extent; there are no per-chunk source paths.
use super::*;

pub(super) struct Pack {
    input: std::fs::File,
    offset: u64,
    extent: u64,
    repeats: Option<Repeats>,
}

// A compact pack stores only literal bytes followed by a strictly ordered
// table of (logical offset, length, earlier literal offset) in big-endian
// u64s. MAX denotes exact zeroes. No expression, path, nested reference or
// cache lookup is possible. At most one row and one checked chunk are live.
// The signed logical descriptors are unchanged, including repeated chunks.
const ROW:u64=24;
const FORMAT:&str="nexus-verified-pack-runs/1";
#[derive(Clone,Copy)]
struct Run{start:u64,bytes:u64,prior:u64}
struct Repeats{
    payload:u64,
    physical:u64,
    literal:u64,
    index:u64,
    expected:[u8;32],
    digest:Sha256,
    row:Option<Run>,
}
impl Repeats{
    fn load(&mut self,input:&mut std::fs::File,at:u64,b:&mut operative::Budget<'_>)->Result<()> {
        if self.row.is_some()||self.index==self.physical{return Ok(())}
        b.charge(ROW*4,ROW)?;
        let mut record=[0u8;ROW as usize];
        input.seek(SeekFrom::Start(self.index))?;
        input.read_exact(&mut record)?;
        self.index=self.index.checked_add(ROW).filter(|n|*n<=self.physical).ok_or("E_INTEGRITY: pack run extent")?;
        self.digest.update(record);
        let row=Run{start:u64::from_be_bytes(record[..8].try_into()?),
            bytes:u64::from_be_bytes(record[8..16].try_into()?),
            prior:u64::from_be_bytes(record[16..].try_into()?)};
        if row.start<at||!(64..=1<<20).contains(&row.bytes){
            return Err("E_INTEGRITY: overlapping, empty or oversized pack run".into());
        }
        self.row=Some(row);
        Ok(())
    }
    fn expand(&mut self,input:&mut std::fs::File,mut at:u64,end:u64,mut out:&mut [u8],
              b:&mut operative::Budget<'_>)->Result<()> {
        while at<end{
            b.check()?;
            self.load(input,at,b)?;
            let next=self.row.map_or(end,|r|r.start.min(end));
            if next>at{
                let length=(next-at).min(1<<20);
                let tail=self.literal.checked_add(length).filter(|n|*n<=self.payload)
                    .ok_or("E_INTEGRITY: missing private pack literal")?;
                let (dest,rest)=out.split_at_mut(usize::try_from(length)?);
                input.seek(SeekFrom::Start(self.literal))?;
                input.read_exact(dest)?;
                self.literal=tail;out=rest;at+=length;
            }else{
                let row=self.row.take().ok_or("E_INTERNAL: missing pack run")?;
                if row.start!=at||row.bytes>end-at{return Err("E_INTEGRITY: pack run crosses a signed chunk".into())}
                let (dest,rest)=out.split_at_mut(usize::try_from(row.bytes)?);
                if row.prior==u64::MAX{dest.fill(0);}
                else{
                    if row.prior.checked_add(row.bytes).is_none_or(|n|n>self.literal){
                        return Err("E_INTEGRITY: pack run is not an earlier checked literal".into());
                    }
                    input.seek(SeekFrom::Start(row.prior))?;
                    input.read_exact(dest)?;
                }
                out=rest;at+=row.bytes;
            }
        }
        Ok(())
    }
}

impl Pack {
    pub(super) fn open(
        value: Option<&Value>,
        budget: &mut operative::Budget<'_>,
    ) -> Result<Option<Self>> {
        let Some(value) = value else {
            return Ok(None);
        };
        let compact=value["format"]==FORMAT;
        if value.as_object().is_none_or(|row| {
            !row.contains_key("path") || !row.contains_key("bytes") ||
                if compact{row.len()!=5||!row.contains_key("payloadBytes")||!row.contains_key("indexSha256")}
                else{row.len()!=2}
        }) {
            return Err("E_TYPE: exact private source pack locator".into());
        }
        let path = Path::new(operative::field(value, "path")?);
        let extent = value["bytes"]
            .as_u64()
            .filter(|n| (1..=9_007_199_254_740_991u64).contains(n))
            .ok_or("E_LIMIT: bounded private source pack extent")?;
        if extent >= budget.limits.read_bytes.saturating_sub(budget.read_bytes) {
            return Err("E_RESOURCE_EXHAUSTED: private pack read budget".into());
        }
        budget.branch()?;
        if !std::fs::symlink_metadata(path)?.file_type().is_file() {
            return Err("E_PERMISSION: private source pack must be an ordinary file".into());
        }
        let input = std::fs::File::open(path)?;
        let observed = input.metadata()?;
        let physical=observed.len();
        if !observed.is_file()||(!compact&&physical!=extent){
            return Err("E_INTEGRITY: selected private pack extent differs".into());
        }
        let repeats=if compact{
            let payload=value["payloadBytes"].as_u64().ok_or("E_TYPE: pack payload extent")?;
            let index=physical.checked_sub(payload).filter(|n|*n>0&&*n%ROW==0)
                .ok_or("E_INTEGRITY: incomplete private pack index")?;
            if physical>=extent||index/ROW>(extent-payload)/64||
                extent.checked_add(index).is_none_or(|n|n>=budget.limits.read_bytes.saturating_sub(budget.read_bytes)){
                return Err("E_RESOURCE_EXHAUSTED: inadmissible compact pack or read envelope".into())
            }
            Some(Repeats{payload,physical,literal:0,index:payload,digest:Sha256::new(),row:None,
                expected:decode_hex::<32>(operative::field(value,"indexSha256")?)?})
        }else{None};
        Ok(Some(Self {input,offset:0,extent,repeats}))
    }

    pub(super) fn read(
        &mut self,
        descriptor: &Value,
        limits: ReadLimits,
        budget: &mut operative::Budget<'_>,
    ) -> Result<Vec<u8>> {
        if descriptor.as_object().is_none_or(|row| {
            row.len() != 5
                || [
                    "kind",
                    "offset",
                    "length",
                    "expectedDigest",
                    "expectedSha256",
                ]
                .iter()
                .any(|k| !row.contains_key(*k))
        }) {
            return Err("E_PERMISSION: packed native chunks require exact typed extents and digests, not individual sources".into());
        }
        let length = descriptor["length"]
            .as_u64()
            .filter(|n| *n > 0 && *n <= limits.raw_record_bytes)
            .ok_or("E_LIMIT: packed native chunk extent")?;
        let end = self
            .offset
            .checked_add(length)
            .filter(|n| *n <= self.extent)
            .ok_or("E_INTEGRITY: packed chunk exceeds retained source")?;
        if descriptor["offset"].as_u64() != Some(self.offset) {
            return Err(
                "E_INTEGRITY: packed chunk does not occupy its exact contiguous source range"
                    .into(),
            );
        }
        budget.charge(
            length
                .checked_mul(2)
                .and_then(|n| n.checked_add(1))
                .ok_or("E_LIMIT: packed source chunk work")?,
            length,
        )?;
        let n = usize::try_from(length)?;
        let mut data = Vec::new();
        data.try_reserve_exact(n)?;
        data.resize(n,0);
        if let Some(repeats)=&mut self.repeats {
            repeats.expand(&mut self.input,self.offset,end,&mut data,budget)?;
        }else{
            self.input.read_exact(&mut data)?;
        }
        if format!("{:x}", Sha256::digest(&data))
                != operative::field(descriptor, "expectedSha256")?
        {
            return Err("E_INTEGRITY: acquired packed chunk changed".into());
        }
        self.offset = end;
        Ok(data)
    }

    pub(super) fn finish(mut self, budget: &mut operative::Budget<'_>) -> Result<()> {
        budget.charge(1, 1)?;
        let physical=if let Some(r)=self.repeats{
            if r.row.is_some()||r.index!=r.physical||r.literal!=r.payload||
                <[u8;32]>::from(r.digest.finalize())!=r.expected{
                return Err("E_INTEGRITY: incomplete or changed private pack run coverage".into());
            }
            self.input.seek(SeekFrom::Start(r.physical))?;
            r.physical
        }else{self.extent};
        if self.offset != self.extent
            || self.input.metadata()?.len() != physical
            || self.input.read(&mut [0u8; 1])? != 0
        {
            return Err(
                "E_INTEGRITY: private source pack was only partly consumed or its extent changed"
                    .into(),
            );
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn row(offset: u64, raw: &[u8]) -> Value {
        json!({"kind":6,"offset":offset,"length":raw.len(),"expectedDigest":Digest::chunk(ChunkKind::NATIVE,raw).to_string(),
               "expectedSha256":format!("{:x}",Sha256::digest(raw))})
    }

    #[test]
    fn one_pinned_pack_only_accepts_complete_exact_ranges() -> Result<()> {
        let directory = tempfile::tempdir()?;
        let path = directory.path().join("pack");
        std::fs::write(&path, b"abcdef")?;
        let control = json!({"path":path,"bytes":6});
        let cancel = AtomicBool::new(false);
        let mut b = operative::Budget::new(operative::Limits::default(), &cancel);
        let mut pack = Pack::open(Some(&control), &mut b)?.unwrap();
        assert!(pack
            .read(&row(1, b"abc"), ReadLimits::default(), &mut b)
            .is_err());
        let mut individual = row(0, b"abc");
        individual["path"] = json!(path);
        assert!(pack
            .read(&individual, ReadLimits::default(), &mut b)
            .is_err());
        assert_eq!(
            pack.read(&row(0, b"abc"), ReadLimits::default(), &mut b)?,
            b"abc"
        );
        assert!(pack.finish(&mut b).is_err());
        let mut pack = Pack::open(Some(&control), &mut b)?.unwrap();
        assert_eq!(
            pack.read(&row(0, b"abc"), ReadLimits::default(), &mut b)?,
            b"abc"
        );
        assert_eq!(
            pack.read(&row(3, b"def"), ReadLimits::default(), &mut b)?,
            b"def"
        );
        pack.finish(&mut b)?;
        let mut pack = Pack::open(Some(&control), &mut b)?.unwrap();
        assert!(pack
            .read(&row(0, b"xbc"), ReadLimits::default(), &mut b)
            .is_err());
        Ok(())
    }

    fn packed(path:&std::path::Path,prior:u64)->Result<Value>{
        let mut raw=vec![7u8;64];
        raw.extend_from_slice(b"end");
        let mut table=Vec::new();
        for n in [64u64,64,prior,128,64,u64::MAX]{table.extend_from_slice(&n.to_be_bytes());}
        raw.extend_from_slice(&table);std::fs::write(path,raw)?;
        Ok(json!({"path":path,"bytes":195,"format":FORMAT,"payloadBytes":67,
            "indexSha256":format!("{:x}",Sha256::digest(&table))}))
    }
    #[test]
    fn compact_pack_checks_logical_bytes_and_disallows_nonliteral_references()->Result<()> {
        let dir=tempfile::tempdir()?;
        let path=dir.path().join("pack");
        let cancel=AtomicBool::new(false);
        let mut b=operative::Budget::new(operative::Limits::default(),&cancel);
        let mut expected=vec![7u8;128];
        expected.extend_from_slice(&[0u8;64]);expected.extend_from_slice(b"end");
        let mut locator=packed(&path,0)?;
        let mut pack=Pack::open(Some(&locator),&mut b)?.unwrap();
        assert_eq!(pack.read(&row(0,&expected),ReadLimits::default(),&mut b)?,expected);
        pack.finish(&mut b)?;
        locator["indexSha256"]=json!("00".repeat(32));
        let mut pack=Pack::open(Some(&locator),&mut b)?.unwrap();
        pack.read(&row(0,&expected),ReadLimits::default(),&mut b)?;
        assert!(pack.finish(&mut b).is_err());
        let invalid=packed(&path,64)?;
        let mut pack=Pack::open(Some(&invalid),&mut b)?.unwrap();
        assert!(pack.read(&row(0,&expected),ReadLimits::default(),&mut b).is_err());
        Ok(())
    }
}
