//! Host filesystem primitives used by publication/evaluator journals. Every
//! visible immutable record is complete before its name becomes observable.
use crate::Result;
use std::{fs::{File,OpenOptions},io::{Read,Write},path::Path};

pub fn sync_directory(path:&Path)->Result<()>{
    #[cfg(windows)]{
        use std::os::windows::fs::OpenOptionsExt;
        OpenOptions::new().read(true).custom_flags(0x02000000).open(path)?.sync_all()?;
    }
    #[cfg(not(windows))]File::open(path)?.sync_all()?;
    Ok(())
}
pub fn replace(source:&Path,target:&Path)->Result<()>{
    #[cfg(windows)]{
        use std::os::windows::ffi::OsStrExt;
        #[link(name="kernel32")]
        extern "system"{fn MoveFileExW(existing:*const u16,replacement:*const u16,flags:u32)->i32;}
        let wide=|path:&Path|->Result<Vec<u16>>{
            let mut value:Vec<u16>=path.as_os_str().encode_wide().collect();
            if value.contains(&0){return Err("E_PATH: embedded NUL in publication path".into());}
            value.push(0);Ok(value)
        };
        let source=wide(source)?;let target=wide(target)?;
        if unsafe{MoveFileExW(source.as_ptr(),target.as_ptr(),0x1|0x8)}==0{return Err(std::io::Error::last_os_error().into());}
    }
    #[cfg(not(windows))]std::fs::rename(source,target)?;
    sync_directory(target.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or_else(||Path::new(".")))
}
pub fn create_immutable(path:&Path,bytes:&[u8])->Result<()>{
    let parent=path.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or_else(||Path::new("."));
    let mut temporary=tempfile::NamedTempFile::new_in(parent)?;
    temporary.write_all(bytes)?;temporary.as_file().sync_all()?;
    match temporary.persist_noclobber(path){
        Ok(_)=>sync_directory(parent),
        Err(error)if error.error.kind()==std::io::ErrorKind::AlreadyExists=>{
            let mut old=Vec::new();File::open(path)?.take(bytes.len() as u64+1).read_to_end(&mut old)?;
            if old!=bytes{return Err("E_CONFLICT: immutable journal identity reused".into());}Ok(())
        }
        Err(error)=>Err(error.error.into()),
    }
}
