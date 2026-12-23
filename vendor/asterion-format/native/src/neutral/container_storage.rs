//! Physical bytes and an unpublished append share the ordinary container
//! reader. A private append borrows a fixed, already pinned committed prefix;
//! only its suffix is written to a host-owned temporary file. This is a byte
//! view of the existing container format, not a second file format or store.
use super::*;
use std::io::{Error,ErrorKind};
use std::sync::Arc;

#[derive(Clone)]
struct FileCursor{file:Arc<Mutex<File>>,at:u64}
impl FileCursor{
    fn new(file:File)->Self{Self{file:Arc::new(Mutex::new(file)),at:0}}
    fn len(&self)->std::io::Result<u64>{Ok(self.file.lock().map_err(|_|Error::other("E_INTERNAL: physical byte lock"))?.metadata()?.len())}
    fn sync_all(&self)->std::io::Result<()>{self.file.lock().map_err(|_|Error::other("E_INTERNAL: physical flush lock"))?.sync_all()}
    fn set_len(&self,length:u64)->std::io::Result<()>{self.file.lock().map_err(|_|Error::other("E_INTERNAL: physical extent lock"))?.set_len(length)}
}
impl Read for FileCursor{
    fn read(&mut self,bytes:&mut[u8])->std::io::Result<usize>{
        let mut file=self.file.lock().map_err(|_|Error::other("E_INTERNAL: physical read lock"))?;
        file.seek(SeekFrom::Start(self.at))?;let read=file.read(bytes)?;
        self.at=self.at.checked_add(read as u64).ok_or_else(||Error::other("E_LIMIT: physical read position"))?;Ok(read)
    }
}
impl Write for FileCursor{
    fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
        let mut file=self.file.lock().map_err(|_|Error::other("E_INTERNAL: physical write lock"))?;
        file.seek(SeekFrom::Start(self.at))?;let written=file.write(bytes)?;
        self.at=self.at.checked_add(written as u64).ok_or_else(||Error::other("E_LIMIT: physical write position"))?;Ok(written)
    }
    fn flush(&mut self)->std::io::Result<()>{self.file.lock().map_err(|_|Error::other("E_INTERNAL: physical flush lock"))?.flush()}
}

pub(super) enum Backing{
    Physical(FileCursor),
    Private{prefix:Arc<Reader>,end:u64,tail:FileCursor,at:u64},
}
impl Backing{
    pub(super) fn physical(file:File)->Self{Self::Physical(FileCursor::new(file))}
    pub(super) fn private(prefix:Arc<Reader>,tail:File)->Result<Self>{
        if prefix.is_private()?{return Err("E_SCOPE: private validation cannot create an unbounded chain of byte views".into());}
        let end=prefix.commit.committed_end;
        if tail.metadata()?.len()!=0{return Err("E_CONFLICT: private append suffix is not empty".into());}
        Ok(Self::Private{prefix,end,tail:FileCursor::new(tail),at:end})
    }
    pub(super) fn fork(&self)->Self{match self{
        Self::Physical(file)=>Self::Physical(file.clone()),
        Self::Private{prefix,end,tail,at}=>Self::Private{prefix:prefix.clone(),end:*end,tail:tail.clone(),at:*at},
    }}
    pub(super) fn is_private(&self)->bool{matches!(self,Self::Private{..})}
    pub(super) fn lock_preserved_file(&self)->Result<()> {
        let Self::Physical(cursor)=self else{return Err("E_PERMISSION: preserved physical baseline cannot be a private suffix".into());};
        let file=cursor.file.lock().map_err(|_|"E_INTERNAL: preserved baseline file lock")?;
        if !file.metadata()?.is_file(){return Err("E_PERMISSION: preserved baseline must be an ordinary file".into());}
        fs2::FileExt::try_lock_shared(&*file)?;
        // FileCursor retains this exact descriptor for the whole reader.
        Ok(())
    }
    pub(super) fn prefix(&self)->Option<Arc<Reader>>{match self{Self::Private{prefix,..}=>Some(prefix.clone()),_=>None}}
    pub(super) fn len(&self)->std::io::Result<u64>{match self{
        Self::Physical(file)=>file.len(),
        Self::Private{end,tail,..}=>end.checked_add(tail.len()?).ok_or_else(||Error::other("E_LIMIT: private byte extent")),
    }}
    pub(super) fn sync_all(&self)->std::io::Result<()>{match self{Self::Physical(file)=>file.sync_all(),Self::Private{tail,..}=>tail.sync_all()}}
    pub(super) fn set_len(&self,length:u64)->std::io::Result<()>{match self{
        Self::Physical(file)=>file.set_len(length),
        Self::Private{end,tail,..}=>tail.set_len(length.checked_sub(*end).ok_or_else(||Error::new(ErrorKind::PermissionDenied,"E_PERMISSION: private append cannot truncate its source"))?),
    }}
}
fn position(at:u64,length:u64,seek:SeekFrom)->std::io::Result<u64>{
    let value=match seek{SeekFrom::Start(value)=>return Ok(value),SeekFrom::Current(delta)=>i128::from(at)+i128::from(delta),SeekFrom::End(delta)=>i128::from(length)+i128::from(delta)};
    u64::try_from(value).map_err(|_|Error::new(ErrorKind::InvalidInput,"E_RANGE: native byte position"))
}
impl Seek for Backing{
    fn seek(&mut self,seek:SeekFrom)->std::io::Result<u64>{
        let at=match self{Self::Physical(file)=>file.at,Self::Private{at,..}=>*at};
        let next=position(at,if matches!(seek,SeekFrom::End(_)){self.len()?}else{0},seek)?;
        match self{Self::Physical(file)=>file.at=next,Self::Private{at,..}=>*at=next};Ok(next)
    }
}
impl Read for Backing{
    fn read(&mut self,bytes:&mut[u8])->std::io::Result<usize>{match self{
        Self::Physical(file)=>file.read(bytes),
        Self::Private{prefix,end,tail,at}=>{
            if bytes.is_empty(){return Ok(0);}
            let read=if *at<*end{
                let count=bytes.len().min(usize::try_from(*end-*at).unwrap_or(usize::MAX));
                let mut source=prefix.file.lock().map_err(|_|Error::other("E_INTERNAL: private source read lock"))?;
                source.seek(SeekFrom::Start(*at))?;source.read(&mut bytes[..count])?
            }else{tail.at=*at-*end;tail.read(bytes)?};
            *at=at.checked_add(read as u64).ok_or_else(||Error::other("E_LIMIT: private read position"))?;Ok(read)
        },
    }}
}
impl Write for Backing{
    fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{match self{
        Self::Physical(file)=>file.write(bytes),
        Self::Private{end,tail,at,..}=>{
            tail.at=at.checked_sub(*end).ok_or_else(||Error::new(ErrorKind::PermissionDenied,"E_PERMISSION: private append cannot write its source"))?;
            let written=tail.write(bytes)?;
            *at=at.checked_add(written as u64).ok_or_else(||Error::other("E_LIMIT: private write position"))?;Ok(written)
        },
    }}
    fn flush(&mut self)->std::io::Result<()>{match self{Self::Physical(file)=>file.flush(),Self::Private{tail,..}=>tail.flush()}}
}
