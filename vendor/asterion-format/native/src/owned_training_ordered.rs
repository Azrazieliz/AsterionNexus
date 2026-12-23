//! Read a complete immutable tensor in monotonically ordered blocks. The
//! native host authenticates each physical span once as it enters the cursor
//! and verifies the whole-record digest on finish. Smaller hosts may elect
//! their original authenticated range reader when no cursor window fits.
use super::*;

pub trait OrderedInput {
    /// The owning blocked operation admits the output and conversion arrays.
    /// Implementors admit any persistent window before returning the cursor.
    fn read(&mut self, start:usize, count:usize, b:&mut Budget, c:&AtomicBool) -> Result<Vec<u8>>;
    fn finish(self:Box<Self>) -> Result<()>;
}

pub(crate) struct Stream<'a> {
    store:&'a dyn CheckpointStorage,
    record:&'a Value,
    width:usize,
    next:usize,
    total:usize,
    cursor:Option<Box<dyn OrderedInput+'a>>,
}

impl<'a> Stream<'a> {
    pub(crate) fn open(store:&'a dyn CheckpointStorage, record:&'a Value, shape:&[usize],
                       dtype:&str, b:&mut Budget, c:&AtomicBool) -> Result<Self> {
        let total = extent(shape)?;
        let width = match dtype {
            "f32le" => 4,
            "f64le" => 8,
            _ => return Err("E_TYPE: ordered input precision".into()),
        };
        if total == 0 || record["dtype"] != dtype || integers(&record["shape"])? != shape
            || record["bytes"].as_u64() != Some(u64::try_from(total.checked_mul(width)
                .ok_or("E_LIMIT: ordered input extent")?)?)
        {
            return Err("E_INTEGRITY: ordered input topology".into());
        }
        let cursor = store.ordered_input(record,shape,dtype,b,c)?;
        if cursor.is_none() { store.validate_record(record,false,b,c)?; }
        Ok(Self{store,record,width,next:0,total,cursor})
    }

    fn advance(&mut self, start:usize, count:usize, width:usize) -> Result<()> {
        if self.width != width || start != self.next || count == 0 {
            return Err("E_INTEGRITY: ordered input type, gap or replay".into());
        }
        self.next = start.checked_add(count).filter(|n| *n<=self.total)
            .ok_or("E_INTEGRITY: ordered input overrun")?;
        Ok(())
    }

    pub(crate) fn take32(&mut self, start:usize, count:usize, b:&mut Budget, c:&AtomicBool) -> Result<Vec<f32>> {
        self.advance(start,count,4)?;
        let Some(cursor) = &mut self.cursor else { return self.store.read_f32_range(self.record,start,count,b,c) };
        let raw = cursor.read(start,count,b,c)?;
        if raw.len() != count*4 { return Err("E_INTEGRITY: incomplete f32 block".into()); }
        let mut values = Vec::new();
        values.try_reserve_exact(count)?;
        for word in raw.chunks_exact(4) {
            let n = f32::from_le_bytes(word.try_into()?);
            if !n.is_finite() { return Err("E_NUMERIC: finite ordered parameter".into()); }
            values.push(n);
        }
        Ok(values)
    }

    pub(crate) fn take64(&mut self, start:usize, count:usize, b:&mut Budget, c:&AtomicBool) -> Result<Vec<f64>> {
        self.advance(start,count,8)?;
        let Some(cursor) = &mut self.cursor else { return self.store.read_f64_range(self.record,start,count,b,c) };
        let raw = cursor.read(start,count,b,c)?;
        if raw.len() != count*8 { return Err("E_INTEGRITY: incomplete f64 block".into()); }
        let mut values = Vec::new();
        values.try_reserve_exact(count)?;
        for word in raw.chunks_exact(8) {
            let n = f64::from_le_bytes(word.try_into()?);
            if !n.is_finite() { return Err("E_NUMERIC: finite ordered adjoint".into()); }
            values.push(n);
        }
        Ok(values)
    }

    pub(crate) fn finish(self) -> Result<()> {
        if self.next != self.total { return Err("E_INTEGRITY: ordered input truncated".into()); }
        if let Some(cursor) = self.cursor { cursor.finish()?; }
        Ok(())
    }
}
