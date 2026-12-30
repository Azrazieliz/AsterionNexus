//! Construction from whole-frame, host-observed sRGB projections. Stored
//! SHA-256s distinguish original files from the actual studied projections.
use super::*;
use crate::{native_session::NativeSession,neutral::{container::AuthorityState,identity::Profile},operative::Snapshot,
    visual_transfer::{Rgb,Transfer}};
use std::sync::Arc;
#[path="bootstrap_written_context.rs"]mod written_context;
#[path="bootstrap_motion_semantics.rs"]mod motion_semantics;
const SIDE:usize=32;
const N:usize=SIDE*SIDE;
const WRITTEN_TRANSPORT:&str="asterion.written-study-originals/1";
const WRITTEN_PAGE:usize=1<<20;
struct WrittenSource{role:&'static str,descriptor:Value,pages:Vec<Value>,path:std::path::PathBuf}
fn written_scope(creator:&std::path::Path,witness:&Value)->Result<std::path::PathBuf>{
    let field=|key:&str,prefix:&str|->Result<&str>{
        witness[key].as_str().filter(|name|name.strip_prefix(prefix).is_some_and(|tail|
            tail.len()==36&&tail.bytes().enumerate().all(|(i,c)|if matches!(i,8|13|18|23){c==b'-'}else{c.is_ascii_digit()||matches!(c,b'a'..=b'f')})))
            .ok_or_else(||"E_PATH: held written source scope".into())
    };
    if !witness.as_object().is_some_and(|v|v.len()==2)||!creator.is_absolute()||creator.canonicalize()?.as_path()!=creator{
        return Err("E_PATH: exact preserved written source receiver".into())
    }
    let root=creator.parent().ok_or("E_PATH: preserved written receiver parent")?.join("held-written-study");
    let label=field("capsule","private-stage-v2-")?;
    let dir=root.join(label).join(field("source","written-source-")?);
    if dir.canonicalize()?!=dir||!dir.is_dir()||!std::fs::symlink_metadata(root.join(format!("{label}.hold")))?.file_type().is_file(){
        return Err("E_PATH: live canonical held written capsule".into())
    }
    Ok(dir)
}
const THEME_SURVEY_TRANSPORT:&str="asterion.theme-survey-roster/1";
fn theme_survey_scope(creator:&std::path::Path,witness:&Value)->Result<std::path::PathBuf>{
    let field=|key:&str,prefix:&str|->Result<&str>{
        witness[key].as_str().filter(|name|name.strip_prefix(prefix).is_some_and(|tail|
            tail.len()==36&&tail.bytes().enumerate().all(|(i,c)|if matches!(i,8|13|18|23){c==b'-'}else{c.is_ascii_digit()||matches!(c,b'a'..=b'f')})))
            .ok_or_else(||"E_PATH: held Theme survey source scope".into())
    };
    if witness.as_object().is_none_or(|v|v.len()!=2)||!creator.is_absolute()||creator.canonicalize()?.as_path()!=creator{
        return Err("E_PATH: exact preserved Theme survey receiver".into())
    }
    let root=creator.parent().ok_or("E_PATH: Theme receiver parent")?.join("held-theme-survey");
    let capsule=field("capsule","private-stage-v2-")?;
    let dir=root.join(capsule).join(field("source","theme-source-")?);
    if dir.canonicalize()?!=dir||!dir.is_dir()||!std::fs::symlink_metadata(root.join(format!("{capsule}.hold")))?.file_type().is_file(){
        return Err("E_PATH: live canonical held Theme survey capsule".into())
    }
    Ok(dir)
}
fn theme_survey_input(q:&Value,dir:&std::path::Path,b:&mut Budget<'_>)->Result<Value>{
    use std::io::{BufRead,BufReader,Read};
    let roster=&q["themeSurveyRoster"];
    if q.get("originals").is_some()||q.get("surveys").is_some()||q.get("writtenStudyTransport").is_some()||
        roster.as_object().is_none_or(|v|v.len()!=3||!v.contains_key("originals")||!v.contains_key("surveys")||!v.contains_key("packMaximum")){
        return Err("E_SCOPE: exact separate Theme reference rosters".into())
    }
    let mut hydrated=q.clone();let mut memory=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?;
    for role in ["originals","surveys"]{
        let pin=&roster[role];
        if pin.as_object().is_none_or(|v|v.len()!=4){return Err("E_TYPE: exact Theme roster descriptor".into())}
        let count=usize::try_from(pin["rows"].as_u64().filter(|n|*n>=3).ok_or("E_TYPE: complete Theme roster count")?)?;
        let bytes=pin["bytes"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: exact Theme roster extent")?;
        let max=pin["maxRowBytes"].as_u64().filter(|n|*n>0&&*n<=bytes&&*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: individual Theme row workspace")?;
        let digest=nonempty(pin,"sha256")?;
        let _:Digest=digest.parse()?;
        let path=dir.join(format!("{role}.ndjson"));
        if path.canonicalize()?!=path||!std::fs::symlink_metadata(&path)?.file_type().is_file(){return Err("E_PATH: held Theme roster".into())}
        let mut reader=BufReader::new(std::fs::File::open(path)?);
        let before=reader.get_ref().metadata()?;
        if before.len()!=bytes{return Err("E_INTEGRITY: exact Theme roster bytes".into())}
        let mut hash=Sha256::new();let mut seen=BTreeSet::new();let mut rows=Vec::new();let mut total=0u64;let mut largest=0;
        let minimum=(count as u64).checked_mul(std::mem::size_of::<Value>()as u64).ok_or("E_LIMIT: Theme roster allocation")?;
        if minimum>b.limits.memory_bytes.saturating_sub(memory){return Err("E_RESOURCE_EXHAUSTED: Theme roster handles".into())}
        rows.try_reserve_exact(count)?;
        for _ in 0..count{
            b.check()?;let mut line=Vec::new();
            let n=(&mut reader).take(max.checked_add(1).ok_or("E_LIMIT: Theme row extent")?).read_until(b'\n',&mut line)?;
            if n==0||n as u64>max||line.last()!=Some(&b'\n'){return Err("E_INTEGRITY: complete Theme roster line".into())}
            total=total.checked_add(n as u64).filter(|v|*v<=bytes).ok_or("E_INTEGRITY: Theme roster extent")?;
            largest=largest.max(n as u64);b.charge(n as u64*4,n as u64)?;hash.update(&line);
            let row:Value=serde_json::from_slice(&line)?;
            let sha=nonempty(&row,"sha256")?;let _:Digest=sha.parse()?;
            if !seen.insert(sha.to_owned()){return Err("E_EVIDENCE: duplicate Theme source reference".into())}
            let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
            memory=memory.checked_add(extent).and_then(|n|n.checked_add(128)).filter(|n|*n<=b.limits.memory_bytes/2)
                .ok_or("E_RESOURCE_EXHAUSTED: complete native Theme measured source roster")?;
            rows.push(row);
        }
        let mut extra=[0];let after=reader.get_ref().metadata()?;
        if total!=bytes||largest!=max||reader.read(&mut extra)?!=0||before.modified()?!=after.modified()?||after.len()!=bytes||
            format!("{:x}",hash.finalize())!=digest{return Err("E_INTEGRITY: exact complete Theme source roster".into())}
        hydrated[role]=Value::Array(rows);
    }
    Ok(hydrated)
}
fn written_input(q:&Value,creator:&std::path::Path,b:&mut Budget<'_>)->Result<(Value,Vec<WrittenSource>)>{
    use std::io::Read;
    let dir=written_scope(creator,&q["writtenStudyStage"])?;
    let mut hydrated=q.clone();let mut sources=Vec::new();let mut seen=BTreeSet::new();let mut held=0u64;
    for role in ["written","meshes"]{
        let Some(rows)=q.get(role)else{continue};
        let mut actual=Vec::new();
        for row in rows.as_array().filter(|a|!a.is_empty()).ok_or("E_TYPE: complete written source roster")?{
            b.check()?;
            let fields=row.as_object().ok_or("E_TYPE: written source descriptor")?;
            if fields.len()!=2+usize::from(fields.contains_key("resource"))||!fields.contains_key("sha256")||!fields.contains_key("bytes"){
                return Err("E_TYPE: exact held written source descriptor".into())
            }
            let sha=nonempty(row,"sha256")?;
            let bytes=row["bytes"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: exact held written source extent")?;
            if !sha.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))||sha.len()!=64||!seen.insert(sha.to_owned()){
                return Err("E_EVIDENCE: distinct exact held written sources".into())
            }
            held=held.checked_add(if role=="meshes"{bytes}else{0}).and_then(|v|v.checked_add(bytes.div_ceil(WRITTEN_PAGE as u64).checked_mul(2048)?)).ok_or("E_LIMIT: complete source memory")?;
            if held.checked_mul(3).is_none_or(|v|v>b.limits.memory_bytes/2){return Err("E_RESOURCE_EXHAUSTED: complete native source study workspace".into())}
            let path=dir.join(format!("{sha}.source"));
            if path.canonicalize()?!=path||!std::fs::symlink_metadata(&path)?.file_type().is_file(){return Err("E_PATH: held written source file".into())}
            let mut file=std::fs::File::open(&path)?;let before=file.metadata()?;
            if before.len()!=bytes{return Err("E_INTEGRITY: held written extent".into())}
            let mut raw=Vec::new();if role=="meshes"{raw.try_reserve_exact(usize::try_from(bytes)?)?;}
            let mut full=Sha256::new();let mut pages=Vec::new();let mut at=0u64;
            let mut block=vec![0;WRITTEN_PAGE.min(usize::try_from(bytes)?)];
            while at<bytes{
                b.check()?;let n=usize::try_from((bytes-at).min(WRITTEN_PAGE as u64))?;
                b.charge(n as u64*8,n as u64)?;file.read_exact(&mut block[..n])?;
                full.update(&block[..n]);if role=="meshes"{raw.extend_from_slice(&block[..n]);}
                pages.push(json!({"kind":6,"writtenStudyOriginal":sha,"sourceOffset":at,"length":n,
                    "expectedDigest":Digest::chunk(ChunkKind::NATIVE,&block[..n]).to_string(),"expectedSha256":hash(&block[..n])}));
                at+=n as u64;
            }
            let mut extra=[0];let after=file.metadata()?;
            if file.read(&mut extra)?!=0||after.len()!=bytes||before.modified()?!=after.modified()?||format!("{:x}",full.finalize())!=sha{
                return Err("E_INTEGRITY: held written source changed".into())
            }
            if role=="meshes"{
                let text=String::from_utf8(raw)?;
                if text.trim().is_empty(){return Err("E_TYPE: nonempty exact UTF-8 study original".into())}
                actual.push(json!({"sha256":sha,"text":text}));
            }else{actual.push(row.clone());}
            sources.push(WrittenSource{role,descriptor:row.clone(),pages,path});
        }
        hydrated[role]=Value::Array(actual);
    }
    if sources.is_empty(){return Err("E_TYPE: empty held written source study".into())}
    Ok((hydrated,sources))
}
// The same exact source scanner is used for inline and staged studies.
// Long ordinary prose uses bounded UTF-8 fragments, never a line-sized
// allocation. Only an indivisible typed declaration may require more room.
struct FileWritten<'a>{sources:&'a [&'a WrittenSource]}
impl crate::knowledge_relations::WrittenReader for FileWritten<'_>{
    fn count(&self)->usize{self.sources.len()}
    fn scan(&mut self,i:usize,b:&mut Budget<'_>,visit:&mut crate::knowledge_relations::WrittenVisitor<'_>)->Result<crate::knowledge_relations::WrittenScan>{
        use std::io::BufReader;
        let source=self.sources.get(i).ok_or("E_SCOPE: exact written source ordinal")?;
        let bytes=source.descriptor["bytes"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: exact written source extent")?;
        let sha=nonempty(&source.descriptor,"sha256")?;
        if !std::fs::symlink_metadata(&source.path)?.file_type().is_file()||source.path.canonicalize()?!=source.path{
            return Err("E_PATH: held written original changed".into())
        }
        let file=std::fs::File::open(&source.path)?;let before=file.metadata()?;
        if before.len()!=bytes{return Err("E_INTEGRITY: held written source extent".into())}
        let capacity=65536usize.min(usize::try_from(b.limits.memory_bytes/32)?.max(1));
        let mut reader=BufReader::with_capacity(capacity,file);
        let scan=crate::knowledge_relations::scan_stream(&mut reader,sha,bytes,true,b,visit)?;
        let after=reader.get_ref().metadata()?;
        if after.len()!=bytes||before.modified()?!=after.modified()?{
            return Err("E_INTEGRITY: complete exact written source changed".into())
        }
        Ok(scan)
    }
}

fn written_output(em:&mut Emitter<'_>,sources:&[WrittenSource],role:&str,evidence:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<Value>{
    let mut rows=Vec::new();
    for source in sources.iter().filter(|s|s.role==role){
        let sha=nonempty(&source.descriptor,"sha256")?;let mut chunks=Vec::new();
        for page in &source.pages{
            b.branch()?;let id=nonempty(page,"expectedDigest")?;
            em.roots.insert(id.to_owned());evidence.insert(id.to_owned());
            chunks.push(json!({"chunk":id,"kind":6,"bytes":page["length"]}));
        }
        let id=em.object(&format!("held-{role}/{sha}"),"native:resource",json!({"chunks":chunks,"size":source.descriptor["bytes"],"mime":"text/plain","sha256":sha}),b)?;
        if source.descriptor.get("resource").is_some_and(|prior|prior.as_str()!=Some(id.as_str())){return Err("E_INTEGRITY: retained written resource identity".into())}
        let mut row=source.descriptor.clone();row["resource"]=json!(id);rows.push(row);
    }
    Ok(json!(rows))
}

// The host has already streamed every exact original raster to the current
// scoped lease. The compact ordered roster is a separate checked file,
// rather than an arbitrarily sized Android JSON request.
fn motion_roster(q:&Value,dir:&std::path::Path,b:&mut Budget<'_>)->Result<Value>{
    use std::io::{BufRead,BufReader};
    if q.get("originals").is_some()||q.get("motionOriginalRasters").is_some(){return Err("E_SCOPE: one exact Motion input roster".into())}
    let pin=&q["motionRoster"];
    if !pin.as_object().is_some_and(|o|o.len()==4&&o.contains_key("packMaximum")){return Err("E_TYPE: paged Motion roster".into())}
    let expected=pin["frames"].as_u64().filter(|n|*n>=4).ok_or("E_TYPE: complete Motion clock")?;
    let extent=pin["bytes"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: Motion roster extent")?;
    let path=dir.join("motion-roster.ndjson");
    if path.canonicalize()?!=path||!std::fs::symlink_metadata(&path)?.file_type().is_file(){return Err("E_PATH: actual held Motion roster".into())}
    let raw=std::fs::File::open(path)?;let before=raw.metadata()?;
    if before.len()!=extent{return Err("E_INTEGRITY: Motion roster size".into())}
    let mut reader=BufReader::with_capacity(32768,raw);let mut line=Vec::new();
    let mut hash=Sha256::new();let mut seen=0u64;let mut held=0u64;
    let mut previews=Vec::new();let mut rasters=Vec::new();
    loop{
        b.check()?;let input=reader.fill_buf()?;if input.is_empty(){break}
        let end=input.iter().position(|ch|*ch==b'\n').map_or(input.len(),|i|i+1);let newline=input[end-1]==b'\n';
        if (line.len()as u64).checked_add(end as u64).is_none_or(|n|n>b.limits.memory_bytes/64){return Err("E_RESOURCE_EXHAUSTED: Motion roster row".into())}
        seen=seen.checked_add(end as u64).filter(|n|*n<=extent).ok_or("E_INTEGRITY: Motion roster coverage")?;
        b.charge(end as u64*8,end as u64)?;hash.update(&input[..end]);line.extend_from_slice(&input[..end]);reader.consume(end);
        if !newline{continue}
        let mut row:Value=serde_json::from_slice(&line)?;
        if !row.as_object().is_some_and(|o|o.len()==2)||row["raster"]["ordinal"].as_u64()!=Some(previews.len()as u64)||
            row["preview"]["sha256"]!=row["raster"]["sha256"]||previews.len()as u64>=expected{
            return Err("E_INTEGRITY: exact ordered Motion preview/raster roster".into())
        }
        held=held.checked_add(crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?).filter(|n|*n<=b.limits.memory_bytes/4)
            .ok_or("E_RESOURCE_EXHAUSTED: complete native Motion roster workspace")?;
        previews.push(row["preview"].take());rasters.push(row["raster"].take());line.clear();
    }
    let after=reader.get_ref().metadata()?;
    if !line.is_empty()||seen!=extent||previews.len()as u64!=expected||after.len()!=extent||after.modified()?!=before.modified()?||
        format!("{:x}",hash.finalize())!=nonempty(pin,"sha256")?{
        return Err("E_INTEGRITY: complete ordered Motion roster digest".into())
    }
    let mut out=q.clone();out["originals"]=Value::Array(previews);out["motionOriginalRasters"]=Value::Array(rasters);Ok(out)
}
struct Study {
    raw:Vec<u8>, pixels:Vec<Rgb>, root:String,
    feature:Vec<f64>, alignment:f64,
}

impl AsRef<[u8]> for Study{
    fn as_ref(&self)->&[u8]{&self.raw}
}

fn mean_feature(t:&Value,valid:Option<usize>,b:&mut Budget<'_>)->Result<Vec<f64>>{
    let s=t["shape"].as_array().filter(|s|s.len()==3&&s[0]==1).ok_or("E_SHAPE: E09 sequence")?;
    let dim=|i:usize|s[i].as_u64().filter(|n|(1..=65536).contains(n)).ok_or("E_SHAPE: feature extent");
    let (n,w)=(dim(1)? as usize,dim(2)? as usize);
    let used=valid.unwrap_or(n);
    let rows=t["values"].as_array().filter(|r|used>0&&used<=n&&r.len()==n.checked_mul(w).unwrap_or(0))
        .ok_or("E_SHAPE: actual E09 feature coverage")?;
    b.charge(rows.len() as u64*4,0)?;
    let mut out=vec![0.;w];
    for row in rows.chunks_exact(w).take(used){
        for (sum,x) in out.iter_mut().zip(row){*sum+=x.as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: E09 feature")?/used as f64;}
    }
    let norm=out.iter().map(|x|x*x).sum::<f64>().sqrt();
    if !norm.is_finite()||norm<=1e-12{return Err("E_INCONCLUSIVE: no directional E09 features".into())}
    for x in &mut out{*x/=norm}
    Ok(out)
}
fn similarity(a:&[f64],z:&[f64])->Result<f64>{
    if a.len()!=z.len(){return Err("E_SHAPE: source and brief spaces differ".into())}
    Ok(a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().clamp(-1.,1.))
}
fn project(raw:&[u8],h:usize,w:usize)->Result<Value>{
    if h==0||w==0||SIDE%h!=0||SIDE%w!=0{return Err("E_CAPACITY: exact divisors of the observed image grid required".into())}
    let mut values=vec![0.;4*h*w];
    for (i,p) in raw.chunks_exact(4).enumerate(){
        let j=(i/SIDE*h/SIDE)*w+(i%SIDE*w/SIDE);
        for c in 0..4{values[c*w*h+j]+=(p[c] as f64/127.5-1.)/(N/(w*h)) as f64;}
    }
    Ok(json!({"shape":[1,4,h,w],"values":values}))
}

// Local measured descriptor for repeated Knowledge studies. The signed
// owner's purpose and canonical identity stay fixed. No synthetic text
// embedding or asserted semantic affinity is substituted for E09.
fn local_raster_feature(raw:&[u8])->Vec<f64>{
    let mut descriptor=vec![0.;16*6];
    for y in 0..SIDE{for x in 0..SIDE{
        let at=|x:usize,y:usize|&raw[4*(y*SIDE+x)..4*(y*SIDE+x)+4];
        let p=at(x,y);let r=at((x+1).min(SIDE-1),y);let d=at(x,(y+1).min(SIDE-1));
        let base=6*((y*4/SIDE)*4+x*4/SIDE);let alpha=p[3]as f64/255.;
        for c in 0..3{descriptor[base+c]+=alpha*p[c]as f64/255.;}
        descriptor[base+3]+=alpha*(0..3).map(|i|(p[i]as f64-r[i]as f64).abs()).sum::<f64>()/765.;
        descriptor[base+4]+=alpha*(0..3).map(|i|(p[i]as f64-d[i]as f64).abs()).sum::<f64>()/765.;
        descriptor[base+5]+=alpha;
    }}
    let norm=descriptor.iter().map(|x|x*x).sum::<f64>().sqrt();
    if norm>0.{for x in &mut descriptor{*x/=norm;}}
    descriptor
}
fn owned_study_control_count(profile:&str)->usize{
    match profile{"K02"|"K05"=>2,"K03"|"K04"=>1,_=>0}
}
// Earlier comparison rows are never silently moved into the training set.
// New data is inserted before the exact retained comparison suffix.
fn same_measured_value(a:&Value,z:&Value)->bool{
    match (a,z){
        (Value::Number(a),Value::Number(z))=>{
            if a.is_i64()&&z.is_i64(){a.as_i64()==z.as_i64()}
            else if a.is_u64()&&z.is_u64(){a.as_u64()==z.as_u64()}
            else{a.as_f64()==z.as_f64()}
        },
        (Value::Array(a),Value::Array(z))=>a.len()==z.len()&&a.iter().zip(z).all(|(a,z)|same_measured_value(a,z)),
        (Value::Object(a),Value::Object(z))=>a.len()==z.len()&&a.iter().all(|(k,a)|z.get(k).is_some_and(|z|same_measured_value(a,z))),
        _=>a==z
    }
}
fn preserves_owned_roster(profile:&str,prior:&[Value],next:&[Value])->bool{
    let held=owned_study_control_count(profile);
    prior.len()>=held&&next.len()>=prior.len()&&
        prior[..prior.len()-held].iter().zip(next).all(|(a,z)|same_measured_value(a,z))&&
        (held==0||prior[prior.len()-held..].iter().zip(&next[next.len()-held..]).all(|(a,z)|same_measured_value(a,z)))
}
fn signature(pixels:&[Rgb],profile:&str,k:usize)->Vec<Rgb>{
    if profile=="K04"{
        let mut q=vec![[0.;3];k];
        for c in 0..3{
            let mut values=pixels.iter().map(|p|p[c]).collect::<Vec<_>>();
            values.sort_by(f64::total_cmp);
            for (i,v) in q.iter_mut().enumerate(){v[c]=values[i*(N-1)/(k-1)];}
        }
        q
    }else{
        let mut grid=vec![[0.;3];k*k];let mut avg=[0.;3];
        for (i,rgb) in pixels.iter().enumerate(){
            let cell=&mut grid[(i/SIDE*k/SIDE)*k+i%SIDE*k/SIDE];
            for c in 0..3 {cell[c]+=rgb[c]/(N/(k*k)) as f64;avg[c]+=rgb[c]/N as f64;}
        }
        for cell in &mut grid{for c in 0..3{cell[c]=(cell[c]-avg[c]).clamp(-1.,1.);}}
        grid
    }
}

// Solve the ridge normal equations with a prior on the identity map.
// Each original pair contributes equally, regardless of spatial resolution.
fn fit_pairs(rows:&[Study],lambda:f64)->Result<Transfer>{
    let mut a=[[0.;7];4];
    for (i,row) in a.iter_mut().enumerate(){row[i]=lambda;if i<3{row[4+i]=lambda;}}
    for pair in rows.chunks_exact(2){
        for (x,y) in pair[0].pixels.iter().zip(&pair[1].pixels){
            let v=[x[0],x[1],x[2],1.,y[0],y[1],y[2]];
            for i in 0..4{for j in 0..7{a[i][j]+=v[i]*v[j]/N as f64;}}
        }
    }
    for i in 0..4{
        let mut p=i;
        for r in i+1..4{if a[r][i].abs()>a[p][i].abs(){p=r}}
        a.swap(i,p);let d=a[i][i];
        if d.abs()<1e-10{return Err("E_INCONCLUSIVE: underdetermined colour mapping".into())}
        for v in &mut a[i]{*v/=d}
        let pivot=a[i];
        for (r,row) in a.iter_mut().enumerate(){if r!=i{let gain=row[i];for j in i..7{row[j]-=gain*pivot[j];}}}
    }
    Ok(Transfer::Affine{rows:std::array::from_fn(|c|std::array::from_fn(|i|a[i][4+c]))})
}
fn distance(a:&[Rgb],z:&[Rgb])->Rgb{
    std::array::from_fn(|c|a.iter().zip(z).map(|(x,y)|(x[c]-y[c]).abs()).sum::<f64>()/a.len() as f64)
}
// Select a transferable composition field without consuming its designated
// comparison original. The coarse source grouping is only a nomination.
// Each distinct teaching original is independently withheld once; the fixed
// comparison original is tested only after the resolution is frozen.
fn fit_ordinary_layout(rows:&[Study],prior:&Value,prior_model:&Value,b:&mut Budget<'_>)->Result<(Transfer,Value)>{
    let last=rows.last().ok_or("E_INCOMPLETE: ordinary Theme originals")?;
    let mut held=BTreeSet::new();
    if let Some(old)=prior["evaluation"]["ordinaryLayoutGeneralization"]["heldRoots"].as_array(){
        for root in old{held.insert(root.as_str().ok_or("E_INTEGRITY: retained Theme control root")?.to_owned());}
    }
    held.insert(last.root.clone());
    let old_roster:BTreeSet<_>=prior["originals"].as_array().into_iter().flatten().filter_map(|row|row["sha256"].as_str()).collect();
    let fresh=if old_roster.is_empty(){last}else{
        rows.iter().rev().find(|row|!old_roster.contains(row.root.as_str()))
            .ok_or("E_INCONCLUSIVE: ordinary Theme requires a fresh original control")?
    };
    held.insert(fresh.root.clone());
    if held.iter().any(|root|!rows.iter().any(|row|&row.root==root)){return Err("E_INTEGRITY: retained Theme control missing".into())}
    let teach:Vec<_>=rows.iter().filter(|row|!held.contains(&row.root)).collect();
    let control:Vec<_>=rows.iter().filter(|row|held.contains(&row.root)).collect();
    if teach.len()<2{return Err("E_INCONCLUSIVE: ordinary Theme needs distinct teaching originals".into())}
    let dense:Vec<_>=teach.iter().map(|row|signature(&row.pixels,"K03",8)).collect();
    let mut choices=Vec::new();let mut alternatives=Vec::new();
    let error=|model:&Transfer,target:&[Rgb]|{
        distance(&(0..target.len()).map(|i|model.predict([0.;3],((i%8)as f64+0.5)/8.,
            ((i/8)as f64+0.5)/8.,[0.;3])).collect::<Vec<_>>(),target)
    };
    for k in [2,4,8]{
        b.charge((teach.len()*N*320) as u64,0)?;
        let rows:Vec<_>=teach.iter().map(|row|signature(&row.pixels,"K03",k)).collect();
        let mut total=vec![[0.;3];k*k];
        for row in &rows{for (sum,part) in total.iter_mut().zip(row){for c in 0..3{sum[c]+=part[c];}}}
        let mut errors=[0.;3];let mut neutral=[0.;3];let mut improved=0;
        for (row,target) in rows.iter().zip(&dense){
            b.branch()?;
            let residual=total.iter().zip(row).map(|(all,held)|std::array::from_fn(|c|
                (all[c]-held[c])/(teach.len()-1) as f64)).collect();
            let fit=Transfer::Layout{side:k,residual};
            let next=error(&fit,target);let baseline=distance(&vec![[0.;3];target.len()],target);
            if next.iter().sum::<f64>()+1./255.<baseline.iter().sum::<f64>(){improved+=1;}
            for c in 0..3{errors[c]+=next[c]/teach.len() as f64;neutral[c]+=baseline[c]/teach.len() as f64;}
        }
        let transferable=improved*2>=teach.len()&&errors.iter().sum::<f64>()+1./255.<neutral.iter().sum::<f64>()&&
            (0..3).all(|c|errors[c]<=neutral[c]+1./255.);
        alternatives.push(json!({"side":k,"heldTeachingChannelMAE":errors,"neutralChannelMAE":neutral,
            "improvedTeachingOriginals":improved,"transferable":transferable}));
        if transferable{let residual=total.iter().map(|all|all.map(|x|x/teach.len() as f64)).collect();
            choices.push((errors.iter().sum::<f64>(),Transfer::Layout{side:k,residual},k));}
    }
    let (_,model,side)=choices.into_iter().min_by(|a,z|a.0.total_cmp(&z.0)).ok_or("E_INCONCLUSIVE: no independent ordinary Theme layout transfer")?;
    model.validate()?;
    let target=signature(&fresh.pixels,"K03",8);
    let next=error(&model,&target);let neutral=distance(&vec![[0.;3];target.len()],&target);
    let passed=next.iter().sum::<f64>()+1./255.<neutral.iter().sum::<f64>()&&
        (0..3).all(|c|next[c]<=neutral[c]+1./255.);
    if !passed{return Err("E_INCONCLUSIVE: frozen ordinary Theme control did not transfer".into())}
    let mut comparisons=Vec::new();
    if !prior_model.is_null(){
        let incumbent:Transfer=serde_json::from_value(prior_model.clone())?;
        incumbent.validate()?;
        for row in &control{
            let target=signature(&row.pixels,"K03",8);
            let old=error(&incumbent,&target);let candidate=error(&model,&target);
            let non_regression=(0..3).all(|c|candidate[c]<=old[c]+1./255.);
            let fresh_gain=candidate.iter().sum::<f64>()+1./255.<old.iter().sum::<f64>();
            if !non_regression||row.root==fresh.root&&!fresh_gain{
                return Err("E_INCONCLUSIVE: ordinary Theme candidate did not improve fresh control while preserving retained layout".into())
            }
            comparisons.push(json!({"root":row.root,"priorChannelMAE":old,"candidateChannelMAE":candidate,
                "fresh":row.root==fresh.root,"nonRegressed":non_regression,"improved":fresh_gain}));
        }
    }
    Ok((model,json!({"alternatives":alternatives,"selectedSide":side,"identityChannelMAE":neutral,
        "selectionRoots":control.iter().map(|r|&r.root).collect::<Vec<_>>(),
        "fitRoots":teach.iter().map(|r|&r.root).collect::<Vec<_>>(),"ordinaryLayoutGeneralization":{
        "teachingControls":teach.len(),"finalControlConsumedBySelection":false,"finalControlPassed":passed,
        "heldRoots":held,"freshRoot":fresh.root,"incumbentComparisons":comparisons,
        "candidateChannelMAE":next,"neutralChannelMAE":neutral},"independentQuality":"unevaluated"})))
}
/// Actual original colour distributions, accumulated from the same exact
/// native-resolution survey cores used for the contour/detail acquisition.
/// No resized samples or other original's pixels enter the selected law.
fn native_tone_quantiles(row:&Value,b:&mut Budget<'_>)->Result<Option<Vec<Rgb>>>{
    let Some(hist)=row.get("nativeColourHistogram")else{return Ok(None)};
    let pixels=row["width"].as_u64().and_then(|w|w.checked_mul(row["height"].as_u64()?)).ok_or("E_SHAPE: original histogram extent")?;
    if pixels==0||row["covered"]!=pixels||hist["schema"]!="asterion.native-rgb-histogram/1"||
        hist["corePixels"]!=pixels{return Err("E_EVIDENCE: incomplete original RGB histogram".into());}
    let visible=hist["visible"].as_u64().filter(|&n|n<=pixels).ok_or("E_EVIDENCE: actual visible histogram coverage")?;
    let counts=hist["counts"].as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: native RGB histogram channels")?;
    let mut quantiles=vec![[0.;3];33];
    for(c,channel)in counts.iter().enumerate(){
        let bins=channel.as_array().filter(|v|v.len()==256).ok_or("E_SHAPE: native channel bins")?;
        let mut prefix=0u64;let mut k=0usize;
        for(i,n)in bins.iter().enumerate(){
            b.charge(32,0)?;
            let n=n.as_u64().ok_or("E_TYPE: native channel count")?;
            prefix=prefix.checked_add(n).filter(|&v|v<=visible).ok_or("E_EVIDENCE: native histogram count exceeds source")?;
            while visible>0&&k<33&&(prefix as u128)>(k as u128*(visible-1)as u128/32){
                quantiles[k][c]=i as f64/255.;k+=1;
            }
        }
        if visible!=prefix||visible>0&&k!=33{return Err("E_EVIDENCE: incomplete original RGB channel population".into())}
    }
    if visible==0{return Ok(None)}
    Ok(Some(quantiles))
}

fn tone_error(model:&Transfer,target:&[Rgb])->Rgb{
    distance(&(0..target.len()).map(|i|model.predict([0.;3],0.,0.,[i as f64/32.;3])).collect::<Vec<_>>(),target)
}

/// Distinct native full-source teaching rows may nominate a richer colour
/// law without choosing its resolution from either latest or prior controls.
/// A proposal must transfer to the newly held original while preserving
/// every older independently held source.
fn native_tone_fit(bank:&Value,survey:&Value,coarse:&Transfer,predecessor:&Value,b:&mut Budget<'_>)->Result<Option<(Transfer,Value)>>{
    let rows=bank.as_array().ok_or("E_EVIDENCE: original style bank")?;
    let partition=&survey["styleDetailPartition"];
    if partition["newDistinctControl"]!=true||partition["priorControlsUsedForFitting"]!=false{return Ok(None)}
    let fresh=crate::operative::field(partition,"selectedRoot")?;
    let fit=partition["fitRoots"].as_array().ok_or("E_EVIDENCE: native style tone teaching roster")?;
    let held=partition["heldRoots"].as_array().ok_or("E_EVIDENCE: native style tone controls")?;
    let as_roots=|arr:&[Value]|->Result<BTreeSet<String>>{
        let mut set=BTreeSet::new();for root in arr{
            let root=root.as_str().ok_or("E_TYPE: exact original style root")?;
            if !set.insert(root.to_owned()){return Err("E_EVIDENCE: duplicate style original".into());}
        }Ok(set)
    };
    let fit=as_roots(fit)?;let held=as_roots(held)?;
    if fit.len()<2||!held.contains(fresh)||!fit.is_disjoint(&held){return Ok(None)}
    let mut values=std::collections::BTreeMap::new();
    for row in rows{
        let root=crate::operative::field(row,"sha256")?;
        if !fit.contains(root)&&!held.contains(root){continue}
        let Some(measured)=native_tone_quantiles(row,b)? else{return Ok(None)};
        if values.insert(root.to_owned(),measured).is_some(){return Err("E_EVIDENCE: duplicated native tone source".into());}
    }
    if values.len()!=fit.len()+held.len(){return Err("E_EVIDENCE: missing full-resolution style partition sources".into());}
    let mut sums=vec![[0.;3];33];
    for root in &fit{for(total,sample)in sums.iter_mut().zip(&values[root]){for c in 0..3{total[c]+=sample[c];}}}
    let build=|k:usize,skip:Option<&[Rgb]>|{
        let count=fit.len()-usize::from(skip.is_some());
        Transfer::Tone{quantiles:(0..k).map(|i|{
            let j=i*32/(k-1);
            std::array::from_fn(|c|(sums[j][c]-skip.map_or(0.,|v|v[j][c]))/count as f64)
        }).collect()}
    };
    let fit_count=fit.len();
    let mut choices=Vec::new();let mut alternatives=Vec::new();
    for k in [5,17,33]{
        let mut errors=[0.;3];
        for root in &fit{b.charge(4096,0)?;let target=&values[root];let fit=build(k,Some(target));
            let measured=tone_error(&fit,target);
            for c in 0..3{errors[c]+=measured[c]/(fit_count as f64);}
        }
        alternatives.push(json!({"knots":k,"heldTeachingChannelMAE":errors}));
        choices.push((errors.iter().sum::<f64>(),k));
    }
    let(_,k)=choices.into_iter().min_by(|a,z|a.0.total_cmp(&z.0)).ok_or("E_INCONCLUSIVE: native tone candidates")?;
    let candidate=build(k,None);candidate.validate()?;
    let prior=if predecessor.is_null(){None}else{let p:Transfer=serde_json::from_value(predecessor.clone())?;p.validate()?;Some(p)};
    let mut comparisons=Vec::new();let mut safe=true;let mut fresh_gain=false;
    for root in &held{
        b.charge(4096,0)?;
        let target=&values[root];let candidate_error=tone_error(&candidate,target);let coarse_error=tone_error(coarse,target);
        // For an older control, the actual predecessor is the incumbent.
        // The current challenger did not fit any of the held originals.
        let baseline=prior.as_ref().map(|p|tone_error(p,target)).unwrap_or(coarse_error);
        let no_regression=(0..3).all(|c|candidate_error[c]<=baseline[c]+1./255.);
        let gain=candidate_error.iter().sum::<f64>()+1./255.<baseline.iter().sum::<f64>();
        safe&=no_regression;
        if root==fresh{fresh_gain=gain&&(0..3).all(|c|candidate_error[c]<=coarse_error[c]+1./255.);}
        comparisons.push(json!({"sourceRoot":root,"fresh":root==fresh,"candidateChannelMAE":candidate_error,
            "baselineChannelMAE":baseline,"coarseProposalChannelMAE":coarse_error,"nonRegressed":no_regression,"improved":gain}));
    }
    let admitted=safe&&fresh_gain;
    Ok(Some((candidate,json!({"schema":"asterion.k04-original-tone-study/1","activeFullResolutionModel":admitted,
        "candidateAdmitted":admitted,"fitRoots":fit,"heldRoots":held,"freshRoot":fresh,"selectedKnots":k,
        "alternatives":alternatives,"comparisons":comparisons,"finalControlConsumedBySelection":false,
        "allNativeVisiblePixelsRepresented":true,"eachOriginalEqualWeight":true,"semanticStyleIdentityEstablished":false,
        "independentlyAccepted":false}))))
}

fn fit(profile:&str,rows:&[Study],native_style_candidate:bool,b:&mut Budget<'_>)->Result<(Transfer,Value)>{
    let paired=profile=="K02";
    let split=rows.len()-if paired{2}else{1};
    let (train,check)=rows.split_at(split);
    let mut choices=Vec::new();let mut report=Vec::new();
    let mut weights=Vec::new();
    for row in train{
        let mut density=0.;
        for other in train{
            b.charge(row.feature.len()as u64,0)?;
            density+=1.+similarity(&row.feature,&other.feature)?;
        }
        // Downweight redundant sources. The acquired brief affinity is a
        // bounded relevance prior, never a truth or an authorship decision.
        weights.push((1.+0.25*row.alignment)/(1.+density/train.len() as f64));
    }
    let sum=weights.iter().sum::<f64>();
    for w in &mut weights{*w/=sum;}
    let mut control=None;
    for variant in 0..(if paired{4}else{3}){
        b.charge((rows.len()*N*320) as u64,0)?;
        let (model,errors)=if paired{
            let model=if variant==3{
                Transfer::Affine{rows:[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]]}
            }else{fit_pairs(train,[0.0001,0.01,0.1][variant])?};
            let prediction=check[0].pixels.iter().map(|p|model.predict(*p,0.,0.,[0.;3]).map(|x|x.clamp(0.,1.))).collect::<Vec<_>>();
            control=Some(distance(&check[0].pixels,&check[1].pixels));
            (model,distance(&prediction,&check[1].pixels))
        }else{
            let k=if profile=="K04"{[5,17,33][variant]}else{[2,4,8][variant]};
            let mut field=vec![[0.;3];if profile=="K04"{k}else{k*k}];
            for (row,w) in train.iter().zip(&weights){
                for (cell,s) in field.iter_mut().zip(signature(&row.pixels,profile,k)){
                    for c in 0..3{cell[c]+=s[c]*w;}
                }
            }
            for cell in &mut field{for v in cell{*v=(*v).clamp(-1.,1.);}}
            let model=if profile=="K04"{Transfer::Tone{quantiles:field}}else{Transfer::Layout{side:k,residual:field}};
            // All alternatives face the same dense comparison grid.
            let resolution=if profile=="K04"{33}else{8};
            let target=signature(&check[0].pixels,profile,resolution);
            let prediction=(0..target.len()).map(|i|model.predict([0.;3],((i%8)as f64+0.5)/8.,
                ((i/8)as f64+0.5)/8.,[i as f64/32.;3])).collect::<Vec<_>>();
            (model,distance(&prediction,&target))
        };
        if model.validate().is_err()&&paired{
            report.push(json!({"variant":variant,"state":"unstable"}));
            continue
        }
        model.validate()?;
        let worst=errors.iter().copied().fold(0.,f64::max);
        report.push(json!({"variant":variant,"channelMAE":errors,"worstChannel":worst}));
        choices.push((variant,(worst,model,errors)));
    }
    let (index,(_,model,error))=choices.into_iter().min_by(|a,z|a.1.0.total_cmp(&z.1.0)).ok_or("E_INCOMPLETE: no operator")?;
    // K02 admission is made after fitting the contextual correction. A
    // colour-only gate would reject a pure change of edges or line weight.
    let coarse_rejected=!paired&&error.iter().any(|x|*x>0.25);
    if coarse_rejected&&!native_style_candidate{
        return Err("E_CONFLICT: independent example disagrees with the visual collection".into())
    }
    Ok((model,json!({"alternatives":report,"selected":index,"identityChannelMAE":control,"coarseToneRejected":coarse_rejected,
        "selectionRoots":check.iter().map(|r|&r.root).collect::<Vec<_>>(),
        "fitRoots":train.iter().map(|r|&r.root).collect::<Vec<_>>(),
        "visualWeights":if paired{None}else{Some(weights)},"independentQuality":"unevaluated"})))
}
/// Keep exact raw preview bytes in the signed resource pack. The
/// profile lists only full source SHA / extent and per-frame preview SHA.
/// The APNG presentation is separate and may omit a duplicate endpoint;
/// this resource always includes every original frame in exact order.
fn motion_preview_roster(em:&mut Emitter<'_>,input:&[Value],rows:&[Study],evidence:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<(Value,Value)>{
    if input.len()!=rows.len(){return Err("E_INTEGRITY: exact Motion preview roster".into())}
    let mut buffer=Vec::new();buffer.try_reserve_exact(1<<20)?;
    let mut full=Sha256::new();let mut chunks=Vec::new();let mut roster=Vec::new();let mut n=0u64;
    for (source,row) in input.iter().zip(rows){
        b.check()?;let compact=crate::knowledge_media::compact_motion_preview(source)?;
        if row.raw.len()!=4096||compact["previewSha256"]!=hash(&row.raw)||compact["sha256"]!=row.root{
            return Err("E_INTEGRITY: retained Motion preview bytes".into())
        }
        full.update(&row.raw);n=n.checked_add(4096).ok_or("E_LIMIT: Motion preview resource extent")?;
        buffer.extend_from_slice(&row.raw);roster.push(compact);
        if buffer.len()==1<<20{
            let chunk=em.chunk(&buffer,b)?;evidence.insert(nonempty(&chunk,"chunk")?.to_owned());chunks.push(chunk);buffer.clear();
        }
    }
    if !buffer.is_empty(){let chunk=em.chunk(&buffer,b)?;evidence.insert(nonempty(&chunk,"chunk")?.to_owned());chunks.push(chunk);}
    let sha=format!("{:x}",full.finalize());
    let id=em.object("motion-observation-previews","native:resource",json!({"chunks":chunks,"size":n,"mime":"application/octet-stream","sha256":sha}),b)?;
    Ok((Value::Array(roster),json!({"schema":"asterion.motion-preview-roster/1","resource":id,"frames":rows.len(),"bytes":n,"sha256":sha,"stride":4096,"frameExtent":[32,32],"sourceTrackingEvidence":false})))
}
// Serialize the complete structured temporal report through signed
// resource pages. No duplicate full JSON string/hex transport or full
// serialized byte vector is needed at issuance.
fn motion_report_resource(em:&mut Emitter<'_>,report:&Value,law:bool,b:&mut Budget<'_>)->Result<(Value,BTreeSet<String>)>{
    use std::io::{self,Write};
    struct Pages<'a>{consume:&'a mut dyn FnMut(&[u8])->Result<()>,buffer:Vec<u8>,hash:Sha256,bytes:u64,driver_hash:Option<Sha256>}
    impl Write for Pages<'_>{
        fn write(&mut self,data:&[u8])->io::Result<usize>{
            self.hash.update(data);if let Some(hash)=self.driver_hash.as_mut(){hash.update(data)}self.bytes=self.bytes.checked_add(data.len()as u64).ok_or_else(||io::Error::other("Motion report extent"))?;
            let mut rest=data;
            while !rest.is_empty(){
                let n=rest.len().min((1<<20)-self.buffer.len());self.buffer.extend_from_slice(&rest[..n]);rest=&rest[n..];
                if self.buffer.len()==1<<20{self.flush()?}
            }
            Ok(data.len())
        }
        fn flush(&mut self)->io::Result<()>{
            if !self.buffer.is_empty(){
                (self.consume)(&self.buffer).map_err(|e|io::Error::other(e.to_string()))?;self.buffer.clear();
            }
            Ok(())
        }
    }
    let tree=crate::native_program::value_bytes(report,b.limits.memory_bytes,0)?;
    let mut chunks=Vec::new();let mut roots=BTreeSet::new();
    let mut index=serde_json::Map::new();
    // Serialize the same JSON report in its native canonical map order while
    // recording exact byte ranges. Driver laws are not duplicated in a
    // second resource or in the profile's inline root.
    fn write_report(value:&Value,path:&str,out:&mut Pages<'_>,index:&mut serde_json::Map<String,Value>,limit:u64)->Result<()>{
        if matches!(path,""|"motion"|"motion/drivers"){
            let map=value.as_object().ok_or("E_TYPE: native Motion report map")?;
            out.write_all(b"{")?;
            for (i,(key,row)) in map.iter().enumerate(){
                if i!=0{out.write_all(b",")?}serde_json::to_writer(&mut *out,key)?;out.write_all(b":")?;
                if path=="motion/drivers"{
                    let start=out.bytes;
                    out.driver_hash=Some(Sha256::new());serde_json::to_writer(&mut *out,row)?;
                    let sha=format!("{:x}",out.driver_hash.take().ok_or("E_INTEGRITY: Motion driver hash")?.finalize());
                    let bytes=out.bytes.checked_sub(start).ok_or("E_LIMIT: Motion driver range")?;
                    index.insert(key.clone(),json!({"offset":start,"bytes":bytes,"sha256":sha,
                        "treeBytes":crate::native_program::value_bytes(row,limit,0)?}));
                }else if (path.is_empty()&&key=="motion")||(path=="motion"&&key=="drivers"){
                    write_report(row,if path.is_empty(){"motion"}else{"motion/drivers"},out,index,limit)?;
                }else{serde_json::to_writer(&mut *out,row)?;}
            }
            out.write_all(b"}")?;
        }else{serde_json::to_writer(out,value)?;}
        Ok(())
    }
    // Index exact finite adaptive intervals inside the already retained
    // native law. No duplicated anchor/trajectory JSON is emitted.
    fn write_law(value:&Value,level:u8,out:&mut Pages<'_>,index:&mut Vec<[u8;56]>,limit:u64)->Result<()>{
        if level==2{
            let rows=value.as_array().ok_or("E_TYPE: exact adaptive Motion intervals")?;
            out.write_all(b"[")?;
            for (i,row) in rows.iter().enumerate(){
                if i!=0{out.write_all(b",")?}
                let start=out.bytes;out.driver_hash=Some(Sha256::new());serde_json::to_writer(&mut *out,row)?;
                let hash=out.driver_hash.take().ok_or("E_INTEGRITY: adaptive interval digest")?.finalize();
                let mut entry=[0u8;56];entry[..8].copy_from_slice(&start.to_le_bytes());
                entry[8..16].copy_from_slice(&(out.bytes-start).to_le_bytes());
                entry[16..24].copy_from_slice(&crate::native_program::value_bytes(row,limit,0)?.to_le_bytes());
                entry[24..].copy_from_slice(&hash);index.push(entry);
            }
            out.write_all(b"]")?;
        }else{
            let map=value.as_object().ok_or("E_TYPE: native Motion model")?;out.write_all(b"{")?;
            for (i,(key,row)) in map.iter().enumerate(){
                if i!=0{out.write_all(b",")?}serde_json::to_writer(&mut *out,key)?;out.write_all(b":")?;
                if (level==0&&key=="adaptiveRasterAnchors")||(level==1&&key=="intervals"){
                    write_law(row,level+1,out,index,limit)?;
                }else{serde_json::to_writer(&mut *out,row)?;}
            }
            out.write_all(b"}")?;
        }
        Ok(())
    }
    let finite=law&&report["cycle"]!=true&&report["adaptiveRasterAnchors"].is_object();
    let mut adaptive_index=Vec::<[u8;56]>::new();
    if finite{
        let count=report["adaptiveRasterAnchors"]["intervals"].as_array().ok_or("E_TYPE: adaptive Motion intervals")?.len();
        let index_bytes=(count as u64).checked_mul(56).ok_or("E_LIMIT: adaptive Motion interval index")?;
        if index_bytes>b.limits.memory_bytes.saturating_sub(tree){return Err("E_RESOURCE_EXHAUSTED: adaptive Motion index issuance".into())}
        adaptive_index.try_reserve_exact(count)?;
    }
    let limit=b.limits.memory_bytes;
    let (bytes,sha)={
        let mut consume=|page:&[u8]|->Result<()>{
            let chunk=em.chunk(page,b)?;roots.insert(nonempty(&chunk,"chunk")?.to_owned());chunks.push(chunk);Ok(())
        };
        let mut output=Pages{consume:&mut consume,buffer:Vec::with_capacity(1<<20),hash:Sha256::new(),bytes:0,driver_hash:None};
        if finite{write_law(report,0,&mut output,&mut adaptive_index,limit)?;}else if law{serde_json::to_writer(&mut output,report)?;}else{write_report(report,"",&mut output,&mut index,limit)?;}output.flush()?;
        (output.bytes,format!("{:x}",output.hash.finalize()))
    };
    let id=em.object(if law{"motion-complete-native-law"}else{"motion-complete-temporal-observation"},"native:resource",json!({"chunks":chunks,"size":bytes,"mime":"application/json","sha256":sha}),b)?;
    let mut pin=json!({"schema":if law{"asterion.motion-native-law/1"}else{"asterion.motion-temporal-report/1"},
        "resource":id,"bytes":bytes,"sha256":sha,"treeBytes":tree});
    if law{
        pin["fps"]=report["fps"].clone();pin["intervals"]=json!(report["tracks"].as_array().ok_or("E_TYPE: native Motion tracks")?.len());
        pin["cycle"]=json!(report["cycle"]==true);pin["adaptive"]=json!(report.get("adaptiveRasterAnchors").is_some());
        if finite{
            let count=pin["intervals"].as_u64().ok_or("E_TYPE: Motion interval clock")?;
            if adaptive_index.len()as u64!=count{return Err("E_INTEGRITY: complete adaptive Motion index".into())}
            let mut index_chunks=Vec::new();let mut hash=Sha256::new();let mut buffer=Vec::with_capacity(56*1024);
            for record in adaptive_index{
                buffer.extend_from_slice(&record);
                if buffer.len()==56*1024{hash.update(&buffer);let chunk=em.chunk(&buffer,b)?;
                    roots.insert(nonempty(&chunk,"chunk")?.to_owned());index_chunks.push(chunk);buffer.clear();}
            }
            if !buffer.is_empty(){hash.update(&buffer);let chunk=em.chunk(&buffer,b)?;
                roots.insert(nonempty(&chunk,"chunk")?.to_owned());index_chunks.push(chunk);}
            let bytes=count.checked_mul(56).ok_or("E_LIMIT: adaptive Motion index extent")?;
            let sha=format!("{:x}",hash.finalize());
            let resource=em.object("motion-finite-adaptive-interval-index","native:resource",json!({"chunks":index_chunks,"size":bytes,
                "mime":"application/octet-stream","sha256":sha}),b)?;
            pin["finiteAdaptiveIndex"]=json!({"schema":"asterion.motion-finite-adaptive-index/1","resource":resource,"bytes":bytes,"sha256":sha,
                "stride":56,"intervals":count,"extent":report["adaptiveRasterAnchors"]["extent"]});
        }
    }else{pin["driverRanges"]=json!(index);}
    Ok((pin,roots))
}
// Fixed-width binary records permit an emitted E04 window to read only
// the original temporal intervals it actually intersects. They preserve
// the same f64 phase subtraction and reciprocal regional controls used by
// the historical typed law. Unknown observations remain explicit.
fn motion_interval_resource(em:&mut Emitter<'_>,law:&Value,b:&mut Budget<'_>)->Result<(Value,BTreeSet<String>)>{
    let tracks=law["tracks"].as_array().ok_or("E_TYPE: Motion intervals")?;
    let phase=law["phase"].as_array().ok_or("E_TYPE: Motion phase")?;
    if tracks.len()<3||phase.len()!=tracks.len()+1||phase.first().and_then(Value::as_f64)!=Some(0.)||
        phase.last().and_then(Value::as_f64)!=Some(1.){return Err("E_INTEGRITY: complete Motion clock".into())}
    let mut chunks=Vec::new();let mut roots=BTreeSet::new();let mut hash=Sha256::new();
    const STRIDE:usize=280;const PAGE:usize=1024*STRIDE;
    let mut buffer=Vec::with_capacity(PAGE);
    for (i,track) in tracks.iter().enumerate(){
        b.charge(128,0)?;
        let delta=phase[i+1].as_f64().ok_or("E_TYPE: Motion phase")?-phase[i].as_f64().ok_or("E_TYPE: Motion phase")?;
        if !delta.is_finite()||delta<0.||delta>1.{return Err("E_RANGE: Motion phase".into())}
        buffer.extend_from_slice(&delta.to_le_bytes());
        let cells=track.as_array().filter(|cells|cells.len()==16&&cells.iter().any(|v|!v.is_null())).ok_or("E_TYPE: Motion regional intervals")?;
        for cell in cells{
            if cell.is_null(){buffer.extend_from_slice(&[0;17]);continue}
            let v=cell.as_array().filter(|a|a.len()==2).ok_or("E_SHAPE: Motion regional control")?;
            buffer.push(1);
            for x in v{let n=x.as_f64().filter(|n|n.is_finite()&&n.abs()<=0.25).ok_or("E_RANGE: Motion regional control")?;
                buffer.extend_from_slice(&n.to_le_bytes());}
        }
        if buffer.len()==PAGE{
            hash.update(&buffer);let chunk=em.chunk(&buffer,b)?;roots.insert(nonempty(&chunk,"chunk")?.to_owned());chunks.push(chunk);buffer.clear();
        }
    }
    if !buffer.is_empty(){hash.update(&buffer);let chunk=em.chunk(&buffer,b)?;roots.insert(nonempty(&chunk,"chunk")?.to_owned());chunks.push(chunk);}
    let bytes=(tracks.len()as u64).checked_mul(STRIDE as u64).ok_or("E_LIMIT: Motion interval bytes")?;
    let sha=format!("{:x}",hash.finalize());
    let resource=em.object("motion-regional-intervals","native:resource",json!({"chunks":chunks,"size":bytes,"mime":"application/octet-stream","sha256":sha}),b)?;
    Ok((json!({"schema":"asterion.motion-regional-intervals/1","resource":resource,"bytes":bytes,"sha256":sha,
        "stride":STRIDE,"intervals":tracks.len(),"pageIntervals":1024,"fps":law["fps"],"cycle":law["cycle"]==true,
        "correspondence":law["correspondence"],"coupling":law["coupling"]}),roots))
}
// Closed adaptive material paths are path-major exact binary records,
// not a resampled animation. Keep complete half-pixel controls, reciprocal
// margins, source opening anchor and the exact equal endpoint patch hashes.
fn motion_cyclic_path_resource(em:&mut Emitter<'_>,law:&Value,b:&mut Budget<'_>)->Result<Option<(Value,BTreeSet<String>)>>{
    if law["cycle"]!=true{return Ok(None)}
    let bank=&law["adaptiveRasterAnchors"];
    let Some(paths)=bank["periodicPaths"].as_array().filter(|v|!v.is_empty())else{return Ok(None)};
    let intervals=bank["intervals"].as_array().ok_or("E_TYPE: cyclic adaptive source intervals")?;
    let count=intervals.len();let first=intervals.first().ok_or("E_INTEGRITY: cyclic opening interval")?["anchors"].as_array()
        .ok_or("E_TYPE: cyclic opening anchors")?;
    let extent:[i32;2]=serde::Deserialize::deserialize(&bank["extent"])?;
    if count<3||extent.iter().any(|n|*n<=0){return Err("E_INTEGRITY: cyclic source extent".into())}
    let path_bytes=(count as u64).checked_add(1).and_then(|n|n.checked_mul(24)).and_then(|n|n.checked_add(88)).ok_or("E_LIMIT: cyclic Motion path extent")?;
    let bytes=path_bytes.checked_mul(paths.len()as u64).ok_or("E_LIMIT: cyclic Motion source extent")?;
    let mut roots=BTreeSet::new();let mut chunks=Vec::new();let mut hash=Sha256::new();let mut page=Vec::with_capacity(1<<20);
    let mut emit=|mut data:&[u8],b:&mut Budget<'_>|->Result<()>{
        hash.update(data);
        while !data.is_empty(){let n=data.len().min((1<<20)-page.len());page.extend_from_slice(&data[..n]);data=&data[n..];
            if page.len()==1<<20{let chunk=em.chunk(&page,b)?;roots.insert(nonempty(&chunk,"chunk")?.to_owned());chunks.push(chunk);page.clear();}}
        Ok(())
    };
    let hex=|v:&Value|->Result<[u8;32]>{
        let s=v.as_str().filter(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_hexdigit())).ok_or("E_TYPE: exact cyclic patch digest")?;
        let mut result=[0u8;32];for i in 0..32{result[i]=u8::from_str_radix(&s[2*i..2*i+2],16)?;}Ok(result)
    };
    for path in paths{
        b.check()?;
        let origin:[i32;2]=serde::Deserialize::deserialize(&path["originPixels"])?;
        let opening=first.iter().find(|a|a["originPixels"]==path["originPixels"]).ok_or("E_INTEGRITY: exact cyclic opening anchor")?;
        let displacement:[f64;2]=serde::Deserialize::deserialize(&opening["displacement"])?;
        let controls=path["controlsHalfPixels"].as_array().filter(|a|a.len()==count+1).ok_or("E_INTEGRITY: complete cyclic controls")?;
        let margins=path["reciprocalMargins"].as_array().filter(|a|a.len()==count).ok_or("E_INTEGRITY: complete cyclic margins")?;
        let a=hex(&path["openingPatchSha256"])?;let z=hex(&path["closingPatchSha256"])?;
        if a!=z{return Err("E_INTEGRITY: exact cyclic material seam".into())}
        let mut header=[0u8;88];for axis in 0..2{
            header[axis*4..axis*4+4].copy_from_slice(&origin[axis].to_le_bytes());
            header[72+axis*8..80+axis*8].copy_from_slice(&displacement[axis].to_le_bytes());
        }
        header[8..40].copy_from_slice(&a);header[40..72].copy_from_slice(&z);emit(&header,b)?;
        let mut previous=[0i64;2];
        for (i,control) in controls.iter().enumerate(){
            b.charge(1,0)?;let point:[i64;2]=serde::Deserialize::deserialize(control)?;
            if (i==0||i==count)&&point!=[0,0]{return Err("E_INTEGRITY: cyclic material endpoint".into())}
            for axis in 0..2{
                let location=(origin[axis]as i64).checked_mul(2).and_then(|n|n.checked_add(point[axis])).ok_or("E_LIMIT: cyclic material coordinate")?;
                if location<0||location>=2*extent[axis]as i64||
                    i>0&&point[axis].checked_sub(previous[axis]).is_none_or(|n|n.unsigned_abs()>extent[axis]as u64/2)||
                    i==1&&(displacement[axis]*2.*extent[axis]as f64-point[axis]as f64).abs()>1e-8{
                    return Err("E_INTEGRITY: measured cyclic material control".into())
                }
            }
            let margin=if i<count{margins[i].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_INTEGRITY: actual reciprocal path margin")?}else{0.};
            let mut row=[0u8;24];row[..8].copy_from_slice(&point[0].to_le_bytes());row[8..16].copy_from_slice(&point[1].to_le_bytes());
            row[16..].copy_from_slice(&margin.to_le_bytes());emit(&row,b)?;previous=point;
        }
    }
    drop(emit);
    if !page.is_empty(){let chunk=em.chunk(&page,b)?;roots.insert(nonempty(&chunk,"chunk")?.to_owned());chunks.push(chunk);}
    let sha=format!("{:x}",hash.finalize());
    let resource=em.object("motion-exact-cyclic-material-paths","native:resource",json!({"chunks":chunks,"size":bytes,
        "mime":"application/octet-stream","sha256":sha}),b)?;
    Ok(Some((json!({"schema":"asterion.motion-cyclic-material-paths/1","resource":resource,"bytes":bytes,"sha256":sha,
        "extent":extent,"intervals":count,"paths":paths.len(),"pathBytes":path_bytes,"headerBytes":88,"controlBytes":24,
        "periodicValidation":bank["periodicValidation"]}),roots)))
}
fn motion_report_summary(report:&Value,receipt:&Value)->Result<Value>{
    let motion=&report["motion"];let phase=motion["phase"].as_array().ok_or("E_INTEGRITY: exact Motion phase roster")?;
    let mut summary=json!({"motionReport":receipt,"motion":{"clockHz":motion["clockHz"],"phaseFrames":phase.len(),
        "regionMask":motion["regionMask"],"cycle":{"allDriversPeriodic":motion["cycle"]["allDriversPeriodic"]},
        "correspondence":{"schema":motion["correspondence"]["schema"],"previewUsedAsEvidence":motion["correspondence"]["previewUsedAsEvidence"],"sourceExtent":motion["correspondence"]["sourceExtent"]}}});
    if let Some(evolution)=report.get("independentEvolution"){summary["independentEvolution"]=evolution.clone();}
    Ok(summary)
}
// The same provisional source-window context used by the Android
// Motion reader, derived before the complete signed report is paged.
// This does not infer physical identity or turn interpretation into proof.
fn motion_acquired_context(report:&Value,producer:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
    let motion=&report["motion"];let acquired=&motion["acquiredVideoInterpretation"];
    let correspondence=&motion["correspondence"];
    if acquired["schema"]!="asterion.creator-acquired-motion-video/1"||acquired["producerRevision"]!=producer||
        acquired["canonicalTruth"]!=false||acquired["independentlyAccepted"]!=false||acquired["physicalMotionEstablishedByInterpretation"]!=false||
        correspondence["schema"]!=crate::knowledge_media::MOTION_RASTER_TRANSPORT||correspondence["previewUsedAsEvidence"]!=false{return Ok(None)}
    let originals=correspondence["rasters"].as_array().ok_or("E_INTEGRITY: complete Motion source context")?;
    let fps=motion["clockHz"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: Motion semantic context")?;
    if acquired["originalFrames"]!=originals.len()||acquired["clockHz"]!=fps{return Ok(None)}
    let windows=acquired["windows"].as_array().ok_or("E_INTEGRITY: Motion interpretation windows")?;
    let mut end=0usize;let mut compact=Vec::new();
    let digest=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit()));
    for row in windows{
        let start=usize::try_from(row["startFrame"].as_u64().ok_or("E_TYPE: Motion context start")?)?;
        let valid=usize::try_from(row["validFrames"].as_u64().ok_or("E_TYPE: Motion context extent")?)?;
        if start!=end||valid==0||start.checked_add(valid).is_none_or(|n|n>originals.len())||row["clockHz"]!=fps||
            !digest(&row["inputDigest"])||!digest(&row["outputDigest"]){return Ok(None)}
        let actual=row["sourceRasters"].as_array().ok_or("E_INTEGRITY: Motion semantic raster roster")?;
        if actual.len()!=valid{return Ok(None)}
        for (a,z) in actual.iter().zip(&originals[start..start+valid]){b.charge(1,0)?;if !same_measured_value(a,z){return Ok(None)}}
        end=start+valid;
        if row["completeSearch"]==true&&row["independentlyAccepted"]==false&&
            row["acquiredAgreedFields"].as_object().is_some_and(|m|!m.is_empty()){
            compact.push(json!({"startFrame":start,"endFrameExclusive":end,"clockHz":fps,"observedCandidateRoles":row["acquiredAgreedFields"],
                "interpretationDigest":row["outputDigest"]}));
        }
    }
    if compact.is_empty(){return Ok(None)}
    Ok(Some(json!({"producerRevision":producer,"originalFrames":originals.len(),"windows":compact,
        "scope":"Acquired original video window readings, provisional; not physical trajectories or known identities","canonicalTruth":false})))
}
fn motion_driver_header(driver:&Value)->Result<Value>{
    let source=driver.as_object().ok_or("E_TYPE: Motion driver")?;
    let mut fields=source.iter().filter(|(key,_)|!matches!(key.as_str(),"controls"|"slopes")).map(|(key,value)|(key.clone(),value.clone())).collect::<serde_json::Map<String,Value>>();
    let controls=source.get("controls").ok_or("E_INTEGRITY: Motion controls")?;
    let slopes=source.get("slopes").ok_or("E_INTEGRITY: Motion slopes")?;
    let count=controls.as_array().ok_or("E_TYPE: Motion controls")?.len();
    if slopes.as_array().map(Vec::len)!=Some(count)||count<4{return Err("E_INTEGRITY: complete Motion control roster".into())}
    fields.insert("signedControlCount".into(),json!(count));
    Ok(Value::Object(fields))
}
fn image_content(em:&mut Emitter<'_>,profile:&str,brief:&str,rows:&[Study],report:&Value,
    mechanism:&str,motion_receipt:Option<&Value>,b:&mut Budget<'_>)->Result<(Value,Value,BTreeSet<String>)>{
    let mut examples=Vec::new();let mut roots=BTreeSet::new();
    if profile=="K06"{
        // A repeated closing observation is evidence at precisely T. Do not
        // play it twice at T and T + 1/fps, or loop an open capture.
        let closed=report["motion"]["cycle"]["sameSourceEndpoint"]==true||report["motion"]["cycle"]["identicalOriginalRasterEndpoint"]==true;
        let span=rows.len()-usize::from(closed);
        let durations=Value::Array((0..span).map(|_|json!({"numerator":1,"denominator":report["motion"]["clockHz"]})).collect());
        b.charge((span*N*256) as u64,0)?;
        let frames=rows[..span].iter().map(|row|row.raw.as_slice());
        let bytes=crate::owned_codec::animation_borrowed(frames,SIDE,SIDE,&durations,if closed{0}else{1},||b.check())?;
        let mut sequence_pages=Vec::new();
        for page in bytes.chunks(1<<20){
            let chunk=em.chunk(page,b)?;roots.insert(nonempty(&chunk,"chunk")?.to_owned());sequence_pages.push(chunk);
        }
        let res=em.object("sequence","native:resource",json!({"chunks":sequence_pages,"size":bytes.len(),"mime":"image/apng","sha256":hash(&bytes)}),b)?;
        let loop_title=if report["motion"]["correspondence"]["schema"]==crate::knowledge_media::MOTION_RASTER_TRANSPORT{
            "Small motion preview (not tracking evidence)"
        }else{"Observed motion"};
        let loop_id=em.object("loop","native:representation",json!({"title":loop_title,"resource":res,"durations":durations,
            "periodic":closed,"sourceFrames":rows.len(),"duplicateEndpointFrame":false}),b)?;
        let id=em.object("identity","native:representation",json!({"title":brief,"purpose":brief,"mechanism":mechanism}),b)?;
        let dynamics=em.object("dynamics","native:representation",json!({"title":"Action phase","motion":match motion_receipt{
            Some(receipt)=>motion_report_summary(report,receipt)?["motion"].clone(),None=>report["motion"].clone()},"completeMotionReport":motion_receipt,"mechanism":mechanism}),b)?;
        let links=em.object("tracked","native:representation",json!({"title":"Reversible local displacements","grid":[4,4],"regionMask":report["motion"]["regionMask"],
            "samples":rows.iter().map(|r|json!({"sha256":r.root,"briefAffinity":r.alignment})).collect::<Vec<_>>(),
            "operation":"motion.condition","unknown":report["motion"]["unresolvedTiles"],
            "adaptiveOriginalAnchors":if motion_receipt.is_some(){Value::Null}else{report["motion"]["adaptiveOriginalAnchors"].clone()},
            "completeMotionReport":motion_receipt}),b)?;
        let range=em.object("transfer","native:representation",json!({"title":"Transfer timing to observed target activity",
            "minimumFrames":3,"preserves":["endpoints"],"unknown":["physical scale","joint identity","contact"],
            "combination":"Shared frame rate and length, identical overlapping observations, one target clock."}),b)?;
        return Ok((json!({"motion.identity":[id],"motion.loops":[loop_id],"motion.dynamics":[dynamics],
            "motion.interactions":[links],"motion.variation":[range]}),
            json!({"motion":{"drivers":if motion_receipt.is_some_and(|pin|pin["driverRanges"].is_object()){
                let drivers=report["motion"]["drivers"].as_object().ok_or("E_TYPE: Motion drivers")?;
                Value::Object(drivers.iter().map(|(name,driver)|Ok((name.clone(),motion_driver_header(driver)?)))
                    .collect::<Result<serde_json::Map<String,Value>>>()?)
            }else{report["motion"]["drivers"].clone()},"periodic":report["motion"]["cycle"]["allDriversPeriodic"],"timeUnit":"second"}}),roots))
    }
    for row in rows{
        b.charge((N*256) as u64,0)?;
        let bytes=crate::owned_codec::png(&row.raw,SIDE,SIDE)?;
        let chunk=em.chunk(&bytes,b)?;
        roots.insert(nonempty(&chunk,"chunk")?.to_owned());
        let resource=em.object(&format!("projection/{}",row.root),"native:resource",
            json!({"chunks":[chunk],"size":bytes.len(),"mime":"image/png","sha256":hash(&bytes)}),b)?;
        let palette=signature(&row.pixels,"K04",5);
        let id=em.object(&format!("study/{}",row.root),"native:representation",json!({
            "title":format!("Observed original {}",&row.root[..12]),"resource":resource,"sourceSha256":row.root,"projectionSha256":hash(&row.raw),
            "legend":{"sampleDomain":"sRGB","quantileStep":0.25,"extent":[SIDE,SIDE]},
            "palette":palette,"briefAffinity":if report["independentEvolution"].is_object(){Value::Null}else{json!(row.alignment)},
            "construction":{"method":"whole-frame-projection"}
        }),b)?;
        examples.push(id);
    }
    let identity=em.object("identity","native:representation",json!({"title":brief,"purpose":brief,
        "examples":examples,"operator":mechanism,"qualityAccepted":false}),b)?;
    let study=em.object("comparison","native:representation",json!({"title":"Construction comparison",
        "comparison":report,"mechanism":mechanism}),b)?;
    let (content,data)=match profile{
        "K02"=>{
            let controls=em.object("controls","native:representation",json!({"title":"Transfer strength","range":[0,1],
                "input":"strength","preserves":["alpha","protected pixels"]}),b)?;
            let pairs=examples.chunks_exact(2).map(|p|json!({"before":p[0],"after":p[1]})).collect::<Vec<_>>();
            let taxonomy=em.object("taxonomy","native:representation",json!({"title":"Aligned colour and detail corrections",
                "pairs":pairs,"space":"sRGB","mapping":"RGB and multiscale neighbourhood to RGB","evaluation":"channelMAE"}),b)?;
            let lab=em.object("lab","owned:production-interface",json!({"title":"Paired colour and structure",
                "actions":{"condition":{"operation":"visual.condition"}},"inputDefaults":{"strength":1.0},
                "parameterControls":[{"id":"strength","type":"number","minimum":0,"maximum":1,"label":"Strength"}],
                "mechanism":mechanism,"examples":pairs}),b)?;
            (json!({"methodology.purpose":[identity],"methodology.rules":[study],"methodology.controls":[controls],
                "methodology.taxonomy":[taxonomy],"methodology.laboratory":[lab],"methodology.experiments":[study]}),json!({}))
        },
        "K03"=>{
            let system=em.object("layout","native:representation",json!({"title":"Spatial hierarchy, light and colour",
                "requirements":["normalised whole-frame coordinates"],"dependencies":examples,
                "variation":{"strength":[0,1]},"interaction":"spatial light and coupled contrast by scale",
                "verification":study,"mechanism":mechanism}),b)?;
            let links=rows.windows(2).enumerate().map(|(i,w)|Ok(json!({"from":examples[i],"to":examples[i+1],
                "featureCosine":similarity(&w[0].feature,&w[1].feature)?,
                "featureBasis":if report["independentEvolution"].is_object(){"measured-raster-descriptor"}else{"acquired-observer-feature"},
                "spatialDifference":distance(&signature(&w[0].pixels,profile,4),&signature(&w[1].pixels,profile,4))})))
                .collect::<Result<Vec<_>>>()?;
            let relations=em.object("relations","native:representation",json!({"title":"Reference variation","edges":links}),b)?;
            let mut relation_cards=vec![relations];
            let mut systems=vec![system.clone()];
            // Retain actual region graph and opposing observations as their
            // own interactive evidence, rather than only reference cosine
            // similarity. The named source projection remains inspectable.
            if let Some(patterns)=report["sceneRelations"]["patterns"].as_array(){
                let comparison=&report["sceneRelations"]["independentComparison"];
                let teaching_examples=if let Some(roots)=report["sceneRelations"]["teachingSources"].as_array(){
                    roots.iter().map(|root|rows.iter().position(|row|root.as_str()==Some(row.root.as_str()))
                        .map(|j|examples[j].clone()).ok_or_else(||"E_EVIDENCE: spatial teaching source missing".into())).collect::<Result<Vec<_>>>()?
                }else{examples[..examples.len()-1].to_vec()};
                let comparison_example=rows.iter().position(|row|report["sceneRelations"]["comparisonSource"].as_str()==Some(row.root.as_str()))
                    .and_then(|i|examples.get(i)).ok_or("E_EVIDENCE: spatial comparison source missing")?;
                let geometry=em.object("spatial-relationships","native:representation",json!({
                    "title":"Observed arrangement and contrast","requirements":["corresponding measured regions"],
                    "dependencies":teaching_examples,"variation":report["sceneRelations"]["correspondence"],
                    "interaction":"image-plane location, area, contact and relative luminance",
                    "verification":comparison,"regions":report["sceneRelations"]["regions"],
                    "mechanism":mechanism,"scope":"measured region hypotheses, not semantic subject labels"}),b)?;
                systems.push(geometry);
                for (i,pattern) in patterns.iter().enumerate(){
                    b.branch()?;
                    let source_ids=|key:&str|->Result<Vec<String>>{
                        pattern[key].as_array().ok_or("E_TYPE: scene relation evidence")?.iter().map(|v|{
                            let j=v.as_u64().ok_or("E_TYPE: scene relation source")? as usize;
                            teaching_examples.get(j).cloned().ok_or_else(||"E_EVIDENCE: reserved comparison used for teaching".into())
                        }).collect()
                    };
                    let relation=em.object(&format!("relation/{i}"),"native:representation",json!({
                        "title":format!("Region {} · {} · region {}",pattern["from"],pattern["relation"].as_str().unwrap_or("relation"),pattern["to"]),
                        "relation":pattern["relation"],"participants":[pattern["from"],pattern["to"]],
                        "support":source_ids("examples")?,"opposition":source_ids("opposingExamples")?,
                        "comparisonSource":comparison_example,"independentComparison":comparison["relations"][i],
                        "scope":"measured image regions; semantic correspondence unqualified"}),b)?;
                    relation_cards.push(relation);
                }
            }
            let version=em.object("version","native:representation",json!({"title":brief,"version":"observed","systems":systems,
                "relations":relation_cards,"independentQuality":"unevaluated"}),b)?;
            (json!({"theme.identity":[identity],"theme.representations":examples,"theme.systems":systems,
                "theme.relations":relation_cards,"theme.versions":[version],"theme.variation":[study]}),
                json!({"theme":{"shared":{"rules":{"composition":{"id":"composition","obligation":"preferred",
                    "mechanism":mechanism,"dependencies":[],"conditions":[]}}},"versions":{"observed":{
                    "delta":{"refinements":{},"overrides":{},"additions":{}}}}}}))
        },
        "K04"=>{
            let grammar=em.object("transfer","native:representation",json!({"title":"Edge grammar and channel ranks",
                "mechanism":mechanism,"examples":examples,"preserves":["alpha"],"crossScale":report["structure"]["scaleComparison"]}),b)?;
            let variation=em.object("variation","native:representation",json!({"title":"Tonal variation",
                "domain":"sRGB","comparison":study,"channelRanges":rows.iter().map(|r|signature(&r.pixels,profile,5)).collect::<Vec<_>>()}),b)?;
            let mut grammar_cards=vec![grammar];
            if report["structure"]["contourComparison"].is_object(){
                grammar_cards.push(em.object("contour-grammar","native:representation",json!({
                    "title":"Contour transition grammar","mechanism":mechanism,
                    "measurements":report["structure"]["contourComparison"],
                    "teachingSources":examples[..examples.len()-1],"comparisonSource":examples.last(),
                    "scope":"Observed edge-normal transitions; executable native style residual, not semantic line identity"}),b)?);
            }
            (json!({"style.identity":[identity],"style.illustrations":examples,"style.grammar":grammar_cards,
                "style.studies":[study],"style.variation":[variation]}),json!({}))
        },
        _=>return Err("E_TYPE: visual Knowledge profile".into())
    };
    Ok((content,data,roots))
}

fn audio_original(row:&Value)->Result<Vec<u8>>{
    let encoded=row["wave"].as_str().filter(|s|s.is_ascii()&&s.len()%2==0&&s.len()<=131072)
        .ok_or("E_LIMIT: complete WAV up to 64 KiB")?;
    let bytes=encoded.as_bytes().chunks_exact(2).map(|p|->Result<u8>{
        Ok(u8::from_str_radix(std::str::from_utf8(p)?,16)?)
    }).collect::<Result<Vec<_>>>()?;
    if hash(&bytes)!=nonempty(row,"sha256")?{return Err("E_INTEGRITY: WAV original digest".into())}
    Ok(bytes)
}
fn artist_content(em:&mut Emitter<'_>,input:&[Value],brief:&str,report:&Value,mechanism:&str,
    streamed:&[Vec<Value>],audition:Option<Vec<u8>>,b:&mut Budget<'_>)->Result<(Value,Value,BTreeSet<String>)>{
    let mut examples=Vec::new();let mut controls=Vec::new();let mut roots=BTreeSet::new();
    for (i,row) in input.iter().enumerate(){
        let (chunks,extent)=if streamed.is_empty(){
            let bytes=audio_original(row)?;
            let chunk=em.chunk(&bytes,b)?;
            roots.insert(nonempty(&chunk,"chunk")?.to_owned());
            (vec![chunk],bytes.len()as u64)
        }else{
            let mut chunks=Vec::new();let mut length=0u64;
            for page in streamed.get(i).ok_or("E_INTEGRITY: missing Artist track descriptors")?{
                b.branch()?;
                let id=nonempty(page,"expectedDigest")?;
                let n=page["length"].as_u64().ok_or("E_INTEGRITY: Artist page extent")?;
                if page["artistOriginal"]!=row["sha256"]||page["sourceOffset"].as_u64()!=Some(length){
                    return Err("E_INTEGRITY: changed Artist source or order".into())
                }
                length=length.checked_add(n).ok_or("E_LIMIT: Artist page coverage")?;
                roots.insert(id.to_owned());em.roots.insert(id.to_owned());
                chunks.push(json!({"chunk":id,"kind":6,"bytes":n}));
            }
            if length==0||row["bytes"].as_u64()!=Some(length){return Err("E_INTEGRITY: Artist source extent".into())}
            (chunks,length)
        };
        // A retained comparison pair can move to the end of a longer
        // roster without surrendering either existing semantic identity.
        let ordinal=if streamed.is_empty(){i as u64}else{row["sourceOrdinal"].as_u64().unwrap_or(i as u64)};
        let res=em.object(&format!("recording/{ordinal}"),"native:resource",json!({
            "chunks":chunks,"size":extent,"mime":"audio/wav","sha256":row["sha256"]}),b)?;
        let work=em.object(&format!("work/{ordinal}"),"native:representation",json!({
            "resource":res,"mime":"audio/wav","title":if i%2==0{"Matched comparison"}else{"Attributed original"},
            "attribution":row["attribution"],"sourceSha256":row["sha256"],"pair":i/2,"sourceOrdinal":ordinal}),b)?;
        if i%2==0{controls.push(work)}else{examples.push(work)}
    }
    let id=em.object("identity","native:representation",json!({"title":brief,"attribution":input[1]["attribution"],
        "authority":"user supplied","authorshipVerified":false}),b)?;
    let rule=em.object("contrast","native:representation",json!({"title":"Relative spectral balance and local level variation","mechanism":mechanism,
        "observations":report["artist"],"excludes":["intent","independent attribution","voice identity"]}),b)?;
    // The audition is the only derived track with a known time mapping.
    // Two independent source performances have no automatic synchronization.
    let alignment=if let Some(a)=report["artist"].get("audition"){
        let frame=a["firstFrame"].as_i64().filter(|n|*n>=0).ok_or("E_CLOCK: audition frame")?;
        let rate=a["sampleRate"].as_u64().ok_or("E_CLOCK: audition sample rate")?;
        crate::operative::contracts::Rational::new(-frame,rate)?
    }else{crate::operative::contracts::Rational::new(0,1)?};
    let comparison=controls.last().ok_or("E_EVIDENCE: missing Artist control")?;
    let mut listen=Vec::new();
    for (i,(control,work)) in controls.iter().zip(&examples).enumerate(){
        listen.push(json!({"object":control,"label":format!("Pair {} · control",i+1)}));
        listen.push(json!({"object":work,"label":format!("Pair {} · attributed",i+1)}));
    }
    let study=em.object("pairs","native:representation",json!({"title":"Matched material","attributed":examples,
        "comparators":controls,"comparison":report,"examples":listen,
        "comparisons":[{"label":"Selection control and applied change",
            "description":"Play the applied audio, then compare at the same point in the original. Other recordings are independent.",
            "reference":{"object":comparison,"label":"Complete selection control"},
            "generated":{"object":em.id("audition"),"label":"Applied audition"},
            "alignment":{"offsetSeconds":alignment}}]}),b)?;
    let variation=em.object("variation","native:representation",json!({"title":"Between-work variation","ranges":report["artist"]["trainingRange"],
        "conflicts":report["artist"]["unsupported"],"periods":"unknown","examples":examples,
        "description":"Attributed works. Neither chronology nor creative period was established by these pairs."}),b)?;
    // Generate an audible application on the comparison work. This derivative
    // must not label a source recording as an independent demonstration.
    let title=if report["artist"]["audition"]["excerpt"]==true{"Applied excerpt of selection control"}else{"Applied to selection control"};
    let bytes=if let Some(bytes)=audition{bytes}else{
    let original=audio_original(&input[input.len()-2])?;
    let audio=crate::knowledge_audio::read(&original,b)?;
    let t=json!({"shape":[1,1,audio.samples.len()],"values":audio.samples});
    let mut model=json!({"kind":"ArtistContrast","offset":report["artist"]["offset"],"levelExponent":report["artist"]["levelExponent"]});
    if let Some(policy)=report["artist"].get("spectralPolicy"){model["spectralPolicy"]=policy.clone();}
    let out=crate::knowledge_audio::apply(t,&json!([{"model":model,"strength":1.}]),audio.rate,false,b)?;
    let mut cursor=std::io::Cursor::new(Vec::new());
    let mut wav=hound::WavWriter::new(&mut cursor,hound::WavSpec{channels:1,sample_rate:audio.rate,bits_per_sample:16,sample_format:hound::SampleFormat::Int})?;
    for v in out["values"].as_array().ok_or("E_SHAPE: demonstration")?{
        wav.write_sample((v.as_f64().ok_or("E_TYPE: PCM")?.clamp(-1.,1.)*32767.).round() as i16)?;
    }
    wav.finalize()?;
    cursor.into_inner()
    };
    let chunk=em.chunk(&bytes,b)?;
    let res=em.object("demonstration","native:resource",json!({"chunks":[chunk],"mime":"audio/wav","size":bytes.len(),"sha256":hash(&bytes)}),b)?;
    let demo=em.object("audition","native:representation",json!({"title":title,"mime":"audio/wav",
        "resource":res,"mechanism":mechanism,"source":controls.last(),"attributed":false}),b)?;
    Ok((json!({"artist.identity":[id],"artist.examples":examples,"artist.studies":[study],"artist.variation":[variation],
        "artist.grammar":[rule],"artist.demonstrations":[demo]}),json!({}),roots))
}

impl NativeSession{
    fn rig_cycle_study(&self,q:&Value,target:NamespaceId,brief:&str,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let (raw,observed)=self.retained_rig_cycle_law(q,b,&cancel)?;
        let law=&observed["law"];let original=&observed["observation"];
        let finite=law["schema"]==crate::native_program::rig_cycle_law::FINITE_SCHEMA;
        if !finite&&law["schema"]!=crate::native_program::rig_cycle_law::SCHEMA{return Err("E_INTEGRITY: retained local motion law kind".into());}
        let field=if finite{"observedRigFinite"}else{"observedRigCycle"};
        let clock=if finite{"sourceFrames"}else{"periodFrames"};
        let study_schema=if finite{"asterion.measured-rig-finite-study/1"}else{"asterion.measured-rig-cycle-study/1"};
        let mut pack_bytes=Vec::new();let mut sink=|block:&[u8]|->Result<()>{pack_bytes.extend_from_slice(block);Ok(())};
        let registry=Value::Null;
        let pack=b.limits.output_bytes.saturating_sub(b.output_bytes)/2;
        let mut em=new_emitter(target,&registry,pack,&mut sink,b)?;
        let mut source_chunks=Vec::new();let mut evidence=BTreeSet::new();
        // Preserve the actual animated original, in independently hashed
        // source pages. No model or motion is reconstructed for this asset.
        for page in raw.chunks(1<<20){
            let chunk=em.chunk(page,b)?;evidence.insert(nonempty(&chunk,"chunk")?.to_owned());source_chunks.push(chunk);
        }
        let source_size=raw.len();let source_sha=hash(&raw);drop(raw);
        let resource=em.object("exact-animated-source","native:resource",json!({"chunks":source_chunks,"size":source_size,
            "mime":"model/gltf-binary","sha256":source_sha}),b)?;
        let profile=em.id("asterion.profile");
        // Resolve the law from the current signed profile, not a separately
        // mutable host projection. Old finite and raster samplers unchanged.
        let query=json!({"op":"native.query","request":{"op":"record","fields":{"operation":{"op":"const","value":"get"},
            "kind":{"op":"const","value":"objects"},"revision":{"op":"const","value":"self"},"id":{"op":"const","value":profile},"limit":{"op":"const","value":1}}}});
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":{"op":"let","bindings":[{"name":"profile","value":query}],"body":{"op":"motion.sample-measured-rig-cycle",
                "law":{"op":"get","value":{"op":"var","name":"profile"},"path":format!("/records/0/payload/data/motion/{field}")},"times":{"op":"input","path":"/times"}}}});
        let op=if finite{"motion.sample-rig-finite"}else{"motion.sample-rig-cycle"};
        let mechanism=em.mechanism(op,program,"native.program",finish::contract("motion",op,&["times"],
            &["schema","state",clock,"sourceFps","sourceSha256","receiverModified","independentlyAccepted","tracks"]),true,b)?;
        let identity=em.object("motion-identity","native:representation",json!({"title":brief,"purpose":brief,"mechanism":mechanism,"qualityAccepted":false}),b)?;
        let mut representation=json!({"title":if finite{"Exact retained finite native rig action"}else{"Exact retained native rig motion"},"resource":resource,
            "sourceClip":law["sourceClip"],"sourceFps":law["sourceFps"],"periodic":!finite});
        representation[clock]=law[clock].clone();
        let loop_id=em.object("motion-loop","native:representation",representation,b)?;
        let dynamics=em.object("motion-dynamics","native:representation",json!({"title":if finite{"Measured finite local joint curves"}else{"Measured local joint phases"},"mechanism":mechanism,
            "scope":"observed-local-rotation-and-translation","observation":original,"contactEstablished":false}),b)?;
        let comparison=json!({"schema":study_schema,"observation":original,"sourceSha256":source_sha,
            "qualityAccepted":false,"independentlyAccepted":false});
        let mut data=json!({"motion":{},"visualStudy":{"schema":study_schema,"instruction":brief,
            "creator":self.source.namespace(),"revision":self.source.revision(),"evaluation":comparison,"accepted":false}});
        data["motion"][field]=law.clone();
        let profile_object=em.object("asterion.profile","asterion:profile",json!({"data":data,"operations":em.ops,"content":{
            "motion.identity":[identity],"motion.loops":[loop_id],"motion.dynamics":[dynamics]}}),b)?;
        em.exports["asterion.profile"]=json!({"object":profile_object,"contract":finish::contract("motion","profile",&[],&[]),
            "policy":{"scope":"private","publication":false},"closureRoots":[{"table":"objects","id":profile_object}]});
        let mut chunks=em.chunks;
        let mut result=json!({"derivative":"K06","namespace":target.to_string(),"records":em.records,"exports":em.exports,
            "ownedRoots":em.roots,"evidenceRoots":evidence,"dependencies":[],"comparison":comparison});
        for chunk in &mut chunks{
            let i=chunk["offset"].as_u64().ok_or("E_INTEGRITY: rig source pack offset")? as usize;
            let n=chunk["length"].as_u64().ok_or("E_INTEGRITY: rig source pack length")? as usize;
            let bytes=pack_bytes.get(i..i+n).ok_or("E_INTEGRITY: exact rig source pack")?;
            let digits=b"0123456789abcdef";let mut text=String::new();text.try_reserve_exact(n.checked_mul(2).ok_or("E_LIMIT: exact rig source hex")?)?;
            for page in bytes.chunks(65536){b.charge(page.len()as u64*4,0)?;for &v in page{text.push(digits[(v>>4)as usize]as char);text.push(digits[(v&15)as usize]as char);}}
            *chunk=json!({"kind":6,"expectedDigest":chunk["expectedDigest"],"expectedSha256":chunk["expectedSha256"],"motionHex":text});
        }
        result["chunks"]=json!(chunks);b.output(&result)?;Ok(result)
    }
}
impl NativeSession{
    // Read one exact selected law without deserializing the complete
    // multi-driver report. The range, digest and header are all signed.
    pub(in crate::native_session) fn read_motion_driver(&self,data:&Value,key:&str,b:&mut Budget<'_>)->Result<Option<Value>>{
        let pin=&data["visualStudy"]["evaluation"]["motionReport"];
        let Some(ranges)=pin.get("driverRanges")else{return Ok(None)};
        let header=data["motion"]["drivers"].get(key).ok_or("E_REFERENT: selected Motion driver")?;
        let range=ranges.get(key).ok_or("E_INTEGRITY: missing signed Motion driver range")?;
        let id=nonempty(pin,"resource")?;let info=self.resource_info_bounded(id,b)?;
        let size=pin["bytes"].as_u64().ok_or("E_TYPE: signed Motion report extent")?;
        if pin["schema"]!="asterion.motion-temporal-report/1"||info["size"]!=size||info["sha256"]!=pin["sha256"]||info["mime"]!="application/json"{
            return Err("E_INTEGRITY: signed Motion report scope".into())}
        let start=range["offset"].as_u64().ok_or("E_TYPE: driver range offset")?;
        let bytes=range["bytes"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: driver range extent")?;
        let end=start.checked_add(bytes).filter(|v|*v<=size).ok_or("E_RANGE: signed driver range")?;
        let tree=range["treeBytes"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: signed driver tree")?;
        let workspace=tree.checked_mul(3).and_then(|n|n.checked_add(1<<20)).filter(|n|*n<=b.limits.memory_bytes)
            .ok_or("E_RESOURCE_EXHAUSTED: selected signed Motion driver workspace")?;
        let _held=self.reserve_external(workspace)?;
        use std::io::{self,Read};
        struct Range<'a,'b,'c>{session:&'a NativeSession,id:&'a str,b:&'b mut Budget<'c>,at:u64,end:u64,hash:Sha256,buffer:Vec<u8>,pos:usize}
        impl Read for Range<'_,'_,'_>{
            fn read(&mut self,out:&mut [u8])->io::Result<usize>{
                if out.is_empty(){return Ok(0)}
                if self.pos==self.buffer.len(){
                    if self.at==self.end{return Ok(0)}
                    let end=self.at+(self.end-self.at).min(1<<20);
                    self.buffer=self.session.resource_bounded(self.id,self.at,end,self.b).map_err(|e|io::Error::other(e.to_string()))?;
                    if self.buffer.len()as u64!=end-self.at{return Err(io::Error::other("Motion driver range extent"))}
                    self.hash.update(&self.buffer);self.at=end;self.pos=0;
                }
                let n=out.len().min(self.buffer.len()-self.pos);out[..n].copy_from_slice(&self.buffer[self.pos..self.pos+n]);self.pos+=n;Ok(n)
            }
        }
        let mut input=Range{session:self,id,b,at:start,end,hash:Sha256::new(),buffer:vec![],pos:0};
        let driver:Value=serde_json::from_reader(&mut input)?;
        if input.at!=end||input.pos!=input.buffer.len()||format!("{:x}",input.hash.finalize())!=nonempty(range,"sha256")?||
            driver["target"]!=key||!same_measured_value(&motion_driver_header(&driver)?,header){
            return Err("E_INTEGRITY: signed Motion driver header and exact range".into())}
        Ok(Some(driver))
    }
    pub(in crate::native_session) fn read_motion_temporal_report(&self,summary:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
        let Some(pin)=summary.get("motionReport")else{return Ok(None)};
        if pin["schema"]!="asterion.motion-temporal-report/1"{return Err("E_TYPE: signed Motion report resource".into())}
        let id=nonempty(pin,"resource")?;let info=self.resource_info_bounded(id,b)?;
        let bytes=pin["bytes"].as_u64().filter(|n|*n>0&&*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: exact native Motion report workspace")?;
        if info["size"]!=bytes||info["sha256"]!=pin["sha256"]||info["mime"]!="application/json"{return Err("E_INTEGRITY: signed Motion report extent".into())}
        let tree=pin["treeBytes"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: signed Motion report decoded extent")?;
        let workspace=tree.checked_mul(2).filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: signed Motion report tree workspace")?;
        let _tree=self.reserve_external(workspace)?;
        // Native resource pages are verified before they reach the parser.
        // Stream through serde's reader, retaining the parsed report only.
        use std::io::{self,Read};
        struct Resource<'a,'b,'c>{session:&'a NativeSession,id:&'a str,b:&'b mut Budget<'c>,at:u64,size:u64,hash:Sha256,buffer:Vec<u8>,pos:usize}
        impl Read for Resource<'_,'_,'_>{
            fn read(&mut self,out:&mut [u8])->io::Result<usize>{
                if out.is_empty(){return Ok(0)}
                if self.pos==self.buffer.len(){
                    if self.at==self.size{return Ok(0)}
                    let end=self.at+(self.size-self.at).min(1<<20);
                    self.buffer=self.session.resource_bounded(self.id,self.at,end,self.b).map_err(|e|io::Error::other(e.to_string()))?;
                    if self.buffer.len()as u64!=end-self.at{return Err(io::Error::other("Motion report range extent"))}
                    self.hash.update(&self.buffer);self.at=end;self.pos=0;
                }
                let n=out.len().min(self.buffer.len()-self.pos);out[..n].copy_from_slice(&self.buffer[self.pos..self.pos+n]);self.pos+=n;Ok(n)
            }
        }
        let mut input=Resource{session:self,id,b,at:0,size:bytes,hash:Sha256::new(),buffer:vec![],pos:0};
        let report:Value=serde_json::from_reader(&mut input)?;
        if input.at!=bytes||input.pos!=input.buffer.len()||format!("{:x}",input.hash.finalize())!=nonempty(pin,"sha256")?||
            !same_measured_value(&motion_report_summary(&report,pin)?,summary){return Err("E_INTEGRITY: complete signed Motion report/summary".into())}
        crate::native_program::value_bytes(&report,workspace,0)?;
        Ok(Some(report))
    }
    pub(in crate::native_session) fn visual_study(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let manifest=&self.source.reader.manifest().manifest;
        let independent=q["independentStudy"]==true;
        let measurement_only=q["measurementOnly"]==true;
        if measurement_only&&!independent{return Err("E_SCOPE: measured-only updates belong to the selected Knowledge file".into())}
        let profile=nonempty(q,"derivative")?;
        if !matches!(profile,"K01"|"K02"|"K03"|"K04"|"K05"|"K06"){return Err("E_UNSUPPORTED: visual construction scope".into())}
        let brief=operative::field(q,"instruction")?.trim();
        if brief.is_empty()||brief.contains('\0'){return Err("E_INCOMPLETE: exact Knowledge purpose".into());}
        let brief_bytes=u64::try_from(brief.len())?;
        b.charge(brief_bytes,0)?;
        // Request, canonical purpose, signed content and readback coexist.
        // Charge actual resident bytes rather than a fixed character limit.
        let _purpose_memory=self.reserve_external(brief_bytes.checked_mul(8).ok_or("E_LIMIT: exact Knowledge purpose workspace")?)?;
        let target=nonempty(q,"target")?.parse::<NamespaceId>()?;
        let expected_profile=Profile::Knowledge(profile[1..].parse::<u8>()?);
        if q["expected"]!=self.source.revision()||!self.compute||self.output_only||
            (independent&&(manifest.profile!=Some(expected_profile)||target!=manifest.namespace||
                self.source.reader.authority()!=AuthorityState::Authorized||self.source.reader.preserved_sha256().is_none()||self.edit))||
            (!independent&&(manifest.profile!=Some(Profile::Executable(9))||target==manifest.namespace)){
            return Err("E_PERMISSION: current signed Creator or exact read-only Knowledge evolution authority required".into())
        }
        if q.get("rigCycleOriginal").is_some(){
            if profile!="K06"||independent||measurement_only||self.edit||
                self.source.reader.authority()!=AuthorityState::Authorized||self.source.reader.preserved_sha256().is_none(){
                return Err("E_PERMISSION: current preserved read-only Creator required for original rig cycle".into());
            }
            return self.rig_cycle_study(q,target,brief,b,cancel);
        }
        let motion_stage=if q.get("motionRoster").is_some(){
            if profile!="K06"||q["motionTransport"]!=crate::knowledge_media::MOTION_RASTER_TRANSPORT||
                self.source.reader.authority()!=AuthorityState::Authorized||self.source.reader.preserved_sha256().is_none()||self.edit{
                return Err("E_PERMISSION: exact preserved original Motion roster scope".into())
            }
            let source=self.source.reader.restart_path().ok_or("E_PERMISSION: physical original Motion receiver")?;
            Some(crate::knowledge_media::original_motion_stage(source,&q["motionOriginalStage"])?)
        }else{None};
        let held_motion=motion_stage.as_ref().map(|dir|motion_roster(q,dir,b)).transpose()?;
        let _motion_roster_memory=held_motion.as_ref().map(|q|crate::native_program::value_bytes(q,b.limits.memory_bytes,0)
            .and_then(|n|self.reserve_external(n))).transpose()?;
        let q=held_motion.as_ref().unwrap_or(q);
        let theme_stage=if q.get("themeSurveyRoster").is_some()||q.get("themeSurveyStage").is_some()||q.get("themeSurveyTransport").is_some(){
            if profile!="K03"||q["themeSurveyTransport"]!=THEME_SURVEY_TRANSPORT||self.source.reader.authority()!=AuthorityState::Authorized||
                self.source.reader.preserved_sha256().is_none()||self.edit{return Err("E_PERMISSION: exact preserved Theme reference roster".into())}
            let source=self.source.reader.restart_path().ok_or("E_PERMISSION: physical preserved Theme receiver")?;
            Some(theme_survey_scope(source,&q["themeSurveyStage"])?)
        }else{None};
        let held_theme=theme_stage.as_ref().map(|dir|theme_survey_input(q,dir,b)).transpose()?;
        let _theme_roster_memory=held_theme.as_ref().map(|q|crate::native_program::value_bytes(q,b.limits.memory_bytes,0)
            .and_then(|n|self.reserve_external(n))).transpose()?;
        let q=held_theme.as_ref().unwrap_or(q);
        let profile_id=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed profile")?.object.to_string();
        let root=self.source.record("objects",&profile_id,b)?.ok_or("E_INCOMPLETE: signed receiver profile")?;
        let mut previous_study=Value::Null;
        if independent{
            if let Some(batch)=q.get("intakeBatch").filter(|v|!v.is_null()){
                let _:Digest=batch.as_str().ok_or("E_TYPE: exact intake batch digest")?.parse()?;
            }
            if q["predecessor"]["namespace"]!=target.to_string()||q["predecessor"]["revision"]!=self.source.revision()||
                q["predecessor"]["profile"]!=profile{
                return Err("E_STALE: exact Knowledge predecessor required".into());
            }
            if profile=="K01"{
                let identity=&root["payload"]["data"]["character"]["identity"]["canonicalForm"];
                if !identity.is_string()||q["identity"]!=*identity{return Err("E_IDENTITY: retained Character identity required".into())}
                if !measurement_only&&manifest.exports.contains_key("knowledge.reconcile"){
                    // A complete file may already own the three sparse
                    // appearance clauses. Only an independently confirmed
                    // comparison can use the existing extension writer;
                    // there is no replacement of the richer profile.
                    if !q["characterStudyEvidence"].is_array()||!manifest.dependencies.is_empty()||
                        !["character.appearance","character.compare","character.observations"].iter().all(|name|manifest.exports.contains_key(*name)){
                        return Err("E_SCOPE: complete Character requires its own compatible signed sparse appearance extension".into())
                    }
                }
                if !measurement_only&&manifest.exports.contains_key("character.observations"){
                    previous_study=self.invoke_metered(&json!({"operation":"character.observations","inputs":{}}),b,cancel.clone())?["result"]["observations"].clone();
                }
            }else if !measurement_only{
                previous_study=root["payload"]["data"]["visualStudy"].clone();
                if profile=="K06"{if let Some(report)=self.read_motion_temporal_report(&previous_study["evaluation"],b)?{previous_study["evaluation"]=report;}}
                // A fully constructed file may also carry a study. Its
                // richer native mechanisms cannot be replaced by a small
                // measured study export. Its own signed evolution law is
                // the authority for those mechanisms.
                if manifest.exports.contains_key("knowledge.reconcile"){
                    return Err("E_SCOPE: complete Knowledge uses its own acquired reconciliation and specialist learning law".into())
                }
                if previous_study.is_null(){return Err("E_UNAVAILABLE: this edition does not own the measured study mechanism".into())}
            }
            if !previous_study.is_null(){
                if brief!=previous_study["instruction"].as_str().unwrap_or("")||!same_measured_value(&q["parents"],&previous_study["parents"]){
                    return Err("E_CONFLICT: preserve the retained purpose and dependencies during ordinary measured evolution".into())
                }
                let old=previous_study["originals"].as_array().ok_or("E_INTEGRITY: previous study originals")?;
                let next=q["originals"].as_array().ok_or("E_TYPE: successor observations")?;
                // Artist streaming upgrades legacy inline rows; the existing
                // native writer verifies that exact byte-preserving upgrade.
                if profile=="K06"&&previous_study["schema"]==crate::knowledge_media::MOTION_RASTER_TRANSPORT{
                    if next.len()<old.len(){return Err("E_CONFLICT: earlier Motion previews missing".into())}
                    for (a,z) in old.iter().zip(next){if !crate::knowledge_media::same_motion_preview(a,z)?{return Err("E_CONFLICT: retained original Motion preview changed".into())}}
                }else if profile!="K05"&&!preserves_owned_roster(profile,old,next){return Err("E_CONFLICT: earlier teaching and held-out examples changed".into())}
                for key in ["surveys","meshes","written"]{
                    if previous_study[key].as_array().is_some_and(|rows|q[key].as_array().is_none_or(|v|v.len()<rows.len()||!rows.iter().zip(v).all(|(a,z)|same_measured_value(a,z)))){
                        return Err("E_CONFLICT: retained measured evidence changed".into())
                    }
                }
                let condition=match profile{"K01"=>"character.appearance","K05"=>"artist.condition","K06"=>"motion.condition",_=>"visual.condition"};
                if profile!="K01"{
                    let actual=self.invoke_metered(&json!({"operation":condition,"inputs":{"strength":1}}),b,cancel.clone())?;
                    let actual=actual["result"]["condition"].as_object().ok_or("E_INTEGRITY: retained study law")?;
                    for key in ["model","structure","proportions","relations"]{
                        if !same_measured_value(actual.get(key).unwrap_or(&Value::Null),q["predecessor"].get(key).unwrap_or(&Value::Null)){
                            return Err("E_CONFLICT: successor must learn from the actual retained law".into())
                        }
                    }
                }
            }
        }
        if theme_stage.is_some(){
            let coverage=q["surveys"].as_array().ok_or("E_INTEGRITY: complete Theme survey roots")?.iter()
                .map(|r|nonempty(r,"sha256")).collect::<Result<BTreeSet<_>>>()?;
            let retained=previous_study["originals"].as_array().into_iter().flatten()
                .filter_map(|r|r["sha256"].as_str()).collect::<BTreeSet<_>>();
            if q["originals"].as_array().ok_or("E_INTEGRITY: Theme whole-view roots")?.iter()
                .any(|r|r["sha256"].as_str().is_none_or(|sha|!coverage.contains(sha)&&!retained.contains(sha))){
                return Err("E_EVIDENCE: new whole Theme view lacks its exact full original survey".into())
            }
        }
        let paged=q.get("writtenStudyTransport").is_some()||q.get("writtenStudyStage").is_some();
        let mut held_sources=None;
        if paged{
            if !matches!(profile,"K02"|"K03")||q["writtenStudyTransport"]!=WRITTEN_TRANSPORT||
                self.source.reader.authority()!=AuthorityState::Authorized||self.source.reader.preserved_sha256().is_none()||self.edit{
                return Err("E_PERMISSION: exact authorized written study source transport".into())
            }
            let path=self.source.reader.restart_path().ok_or("E_PERMISSION: preserved physical written study receiver")?;
            held_sources=Some(written_input(q,path,b)?);
        }
        let _written_memory=held_sources.as_ref().map(|(input,_)|crate::native_program::value_bytes(input,b.limits.memory_bytes,0)
            .and_then(|bytes|self.reserve_external(bytes))).transpose()?;
        let (held_input,held_pages)=held_sources.map_or((None,None),|(input,sources)|(Some(input),Some(sources)));
        let q=held_input.as_ref().unwrap_or(q);
        let measured_domain=match profile{"K01"=>"character","K02"=>"methodology","K03"=>"theme","K04"=>"style","K05"=>"artist","K06"=>"motion",_=>unreachable!()};
        if measurement_only&&!manifest.exports.contains_key("knowledge.evolve.measured-domain"){
            return Err("E_UNAVAILABLE: this edition does not own its specialist measurement update law".into())
        }
        // Measuring a complete file does not run the smaller study
        // replacement or use its predecessor as a prior fit.
        let mut measurement_request;
        let q=if measurement_only&&profile!="K01"{
            measurement_request=q.clone();
            measurement_request["predecessor"]=Value::Null;
            &measurement_request
        }else{q};
        let recordings=if profile=="K05"{
            self.artist_originals.as_ref().map(|grant|crate::knowledge_audio::stream::Roster::open(grant,q,b)).transpose()?
        }else{None};
        let original_motion=profile=="K06"&&q["motionTransport"]==crate::knowledge_media::MOTION_RASTER_TRANSPORT;
        if (profile=="K06"&&q.get("motionTransport").is_some()&&q["motionTransport"]!="exact-hex/1"&&!original_motion)||
            q.get("motionOriginalRasters").is_some()!=original_motion||q.get("motionOriginalStage").is_some()!=original_motion{
            return Err("E_SCOPE: exact versioned Motion transport required".into());
        }
        if original_motion&&(self.source.reader.authority()!=AuthorityState::Authorized||
            self.source.reader.preserved_sha256().is_none()||self.edit){
            return Err("E_PERMISSION: current preserved read-only Creator required for original Motion".into());
        }
        if original_motion&&!q["predecessor"].is_null()&&
            (q["predecessor"]["profile"]!="K06"||q["predecessor"]["namespace"]!=target.to_string()||
             q["predecessor"]["model"]["correspondence"]!=2||
             nonempty(&q["predecessor"],"revision")?.parse::<Digest>().is_err()){
            return Err("E_STALE: original Motion predecessor must be the same v2 study".into());
        }
        let compact_motion=profile=="K06"&&(q["motionTransport"]=="exact-hex/1"||original_motion);
        let input=q["originals"].as_array().filter(|v|recordings.is_some()||
            (profile=="K06"&&v.len()>=4)||
            profile!="K06"&&if matches!(profile,"K05"|"K02"){v.len()>=6&&v.len()%2==0}else{v.len()>=3})
            .ok_or("E_INCOMPLETE: three distinct examples or three ordered before/after pairs required")?;
        if original_motion{
            let signed_preview=["sha256","rgba","width","height"];
            if input.iter().any(|row|!row.as_object().is_some_and(|o|
                o.len()==signed_preview.len()&&signed_preview.iter().all(|key|o.contains_key(*key)))){
                return Err("E_TYPE: separate Motion preview and original raster fields required".into());
            }
        }
        let head=|name:&str|->Result<&str>{
            let mut candidates=manifest.exports.keys().filter(|s|s.starts_with("owned/")&&s.rsplit('/').next()==Some(name));
            let selected=candidates.next().ok_or("E_UNAVAILABLE: Creator observation head")?;
            if candidates.next().is_some(){return Err("E_AMBIGUOUS: multiple observation heads".into())}
            Ok(selected.as_str())
        };
        let artist=profile=="K05";
        let feature=if independent{"owned.local-raster-or-acoustic-measurement/1"}else{head(if artist{"audio-source-features"}else{"image-source-features"})?};
        let context=if independent{"retained-purpose-no-new-semantic-inference"}else{head("context")?};
        let form=if independent{Value::Null}else{
            let production=nonempty(&json!({"id":root["payload"]["content"]["executable.production"][0]}),"id")?.to_owned();
            self.source.record("objects",&production,b)?.ok_or("E_INCOMPLETE: E09 production")?
        };
        let local_size=if artist{json!([2,4096])}else{json!([4,SIDE,SIDE])};
        let size=if independent{&local_size}else{&form["payload"]["observationWindows"][if artist{"audio"}else{"image"}]["source_extent"]};
        let dim=|i:usize|size[i].as_u64().filter(|v|*v<=SIDE as u64).ok_or("E_CAPACITY: image observation shape");
        let (h,w)=if artist{(0,0)}else{(dim(1)? as usize,dim(2)? as usize)};
        if !artist&&size[0]!=4{return Err("E_TYPE: RGBA observation required".into())}
        let workspace=if profile=="K06"{
            // Each interval needs 16 forward searches plus at least two
            // inverse searches before it can supply any evidence. This is a
            // necessary floor; actual matches and E09 calls remain metered.
            let count=input.len()as u64;
            let work=(count-1).checked_mul(18*17*17*25*18).ok_or("E_LIMIT: Motion correspondence grant")?;
            if !original_motion&&work>b.limits.work.saturating_sub(b.work){return Err("E_RESOURCE_EXHAUSTED: complete Motion interval search".into())}
            // Whole projected views, typed grid reports, overlapping
            // evidence tables, trajectory controls and APNG transport.
            // Legacy array-per-octet envelopes cost a Value per octet.
            let payload=if compact_motion{2}else{std::mem::size_of::<Value>()as u64};
            let per_frame=N as u64*(4*payload+4*8)+16*16384;
            count.checked_mul(per_frame).and_then(|v|v.checked_add(12<<20)).and_then(|v|
                v.checked_add(if original_motion{crate::knowledge_media::MOTION_RASTER_WORKSPACE}else{0}))
                .filter(|v|*v<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: complete Motion evidence workspace")?
        }else if let Some(recordings)=&recordings{recordings.workspace}else{
            // Account actual input and every retained whole-view feature,
            // plus the decoded detail raster and result readback. The
            // signed task's real memory grant determines its complete
            // admissible roster, not an arbitrary 16/8 source limit.
            let mut required=if artist{72u64<<20}else{24u64<<20};
            for row in input{
                b.check()?;
                let wire=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
                required=required.checked_add(wire.checked_mul(2).ok_or("E_LIMIT: whole-view record workspace")?)
                    .and_then(|n|n.checked_add(160u64<<10)).ok_or("E_LIMIT: complete whole-view evidence workspace")?;
            }
            if required>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: complete original whole-view evidence".into())}
            required
        };
        let workspace=match q.get("surveys"){
            Some(bank)=>workspace.checked_add(crate::visual_field::survey_workspace(bank,profile,b)?)
                .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: full regional study and visual head")?,
            None=>workspace,
        };
        let _held=self.reserve_external(workspace)?;
        // A byte-complete tokenizer can only shorten the byte sequence
        // through merges. Reserve both boundary tokens for every window.
        let limit=if independent{4096}else{form["payload"]["contextCapacity"].as_u64().filter(|n|(7..=65536).contains(n))
            .ok_or("E_CAPACITY: E09 context window")? as usize-2};
        let purpose=format!("{profile}:{brief}");
        let mut covered=0usize;let mut replayed=0usize;
        let mut tail=purpose.as_str();
        let mut intent=Vec::<f64>::new();
        let mut coverage=Vec::new();
        if !independent{
        while !tail.is_empty(){
            b.check()?;
            let mut end=limit.min(tail.len());
            while !tail.is_char_boundary(end){end-=1;}
            if end<tail.len(){
                if let Some((i,ch))=tail[..end].char_indices().rev().find(|&(i,c)|i>=end/2&&c.is_whitespace()){
                    end=i+ch.len_utf8();
                }
            }
            if end==0{return Err("E_CAPACITY: exact Unicode E09 context window".into())}
            let (fragment,next)=tail.split_at(end);
            let (summary,reused)=self.visual_purpose_window(context,fragment,b,|budget|{
                let goal=self.invoke_metered(&json!({"operation":context,"inputs":{"text":fragment}}),budget,cancel.clone())?;
                let used=goal["result"]["tokenCount"].as_u64().ok_or("E_INTEGRITY: brief tokens")? as usize;
                let v=mean_feature(&goal["result"]["context"],Some(used),budget)?;
                let pure=goal["validatedPure"]==true&&goal["acquisitionGranted"]==false;
                Ok((json!({"tokens":used,"featureBits":v.iter().map(|x|x.to_bits()).collect::<Vec<_>>()}),pure))
            })?;
            let used=summary["tokens"].as_u64().filter(|x|*x>0).ok_or("E_INTEGRITY: exact purpose fragment tokens")? as usize;
            let v=summary["featureBits"].as_array().filter(|x|!x.is_empty()).ok_or("E_INTEGRITY: exact purpose features")?.iter()
                .map(|x|x.as_u64().map(f64::from_bits).filter(|v|v.is_finite()).ok_or("E_INTEGRITY: exact purpose feature bits".into()))
                .collect::<Result<Vec<_>>>()?;
            if reused{replayed=replayed.checked_add(1).ok_or("E_LIMIT: exact purpose replayed window count")?;}
            if intent.is_empty(){intent.resize(v.len(),0.);}
            if intent.len()!=v.len(){return Err("E_SHAPE: inconsistent purpose features".into())}
            for (sum,value) in intent.iter_mut().zip(v){*sum+=value*end as f64;}
            covered=covered.checked_add(end).ok_or("E_LIMIT: exact purpose window coverage")?;
            coverage.try_reserve(1)?;
            let retained=u64::try_from(coverage.len()+1)?.checked_mul(96).ok_or("E_LIMIT: purpose window coverage ledger")?;
            if retained>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: exact purpose window ledger".into())}
            coverage.push([end,used]);tail=next;
        }
        if covered!=purpose.len(){return Err("E_INTEGRITY: incomplete exact Knowledge purpose".into());}
        let norm=libm::sqrt(intent.iter().map(|x|x*x).sum::<f64>());
        if !norm.is_finite()||norm<=1e-12{return Err("E_INCONCLUSIVE: no coherent instruction direction".into())}
        for v in &mut intent{*v/=norm;}
        }
        // A paired procedure can learn the residual correction after composing
        // earlier signed studies. Embed the actual operators so exports remain
        // self-contained. The host resolves their source pins independently.
        let parents=q["parents"].as_array().ok_or("E_TYPE: explicit study parents")?;
        if parents.len()>2||(!parents.is_empty()&&!matches!(profile,"K02"|"K04")){return Err("E_TYPE: incompatible study dependency".into())}
        let mut dependencies=Vec::new();let mut last=0;let mut namespaces=BTreeSet::new();
        for row in parents{
            let ns=nonempty(row,"namespace")?.parse::<NamespaceId>()?;
            for k in ["revision","sha256","manifestChunk"]{let _:Digest=nonempty(row,k)?.parse()?;}
            let model:Transfer=serde_json::from_value(row["model"].clone())?;
            model.validate()?;
            let order=match model.profile(){"K03"=>1,"K04"=>2,_=>0};
            if ns==target||!namespaces.insert(ns.to_string())||(profile=="K04"&&order!=1)||order<=last||row["profile"]!=model.profile()||row["strength"].as_f64()!=Some(1.0){
                return Err("E_CONFLICT: incompatible visual parent or order".into())
            }
            last=order;
            dependencies.push(json!({"namespace":row["namespace"],"revision":row["revision"],"manifestChunk":row["manifestChunk"],
                "class":3,"policy":{"embeddedVisualRule":true,"sha256":row["sha256"],"profile":row["profile"]}}));
        }
        let mut rows=Vec::new();let mut originals=BTreeSet::new();let mut projections=BTreeSet::new();
        let mut feature_reused=0usize;
        let mut levels=Vec::new();let mut bands=Vec::new();let mut affinity=Vec::new();
        let mut control_track=None;let mut spatial=Vec::new();let mut macro_counts=Vec::new();let mut transition_counts=Vec::new();let mut articulations=Vec::new();let mut attacks=Vec::new();let mut releases=Vec::new();let mut tracks=Vec::new();let mut measurements=Vec::new();let mut audition=None;
        for (index,row) in input.iter().enumerate(){
            if artist{
                if index%2==0{
                    if !row["attribution"].is_null(){return Err("E_CONFLICT: controls must not claim artist attribution".into())}
                }else if nonempty(row,"attribution")?!=nonempty(&input[1],"attribution")?{
                    return Err("E_CONFLICT: multiple attributions in one study".into())
                }
                let width=size[1].as_u64().filter(|n|(1..=65536).contains(n)).ok_or("E_SHAPE: audio observation extent")? as usize;
                let channels=size[0].as_u64().filter(|n|(1..=2).contains(n)).ok_or("E_SHAPE: audio observation channels")? as usize;
                let projection=if let Some(sources)=&recordings{
                    let mut measured=sources.measure(index,width,channels,b)?;
                    bands.push(measured.bands);levels.push(measured.spread);attacks.push(measured.attack);releases.push(measured.release);
                    spatial.push(measured.spatial);macro_counts.push(measured.macro_counts);transition_counts.push(measured.transition_counts);articulations.push(measured.articulation);measurements.push(measured.observation.take());
                    tracks.push(std::mem::take(&mut measured.descriptors));
                    let projection=std::mem::take(&mut measured.projection);
                    if index==input.len()-2{control_track=Some(measured);}
                    projection
                }else{
                    let bytes=audio_original(row)?;
                    if !originals.insert(hash(&bytes)){return Err("E_CONFLICT: repeated recording".into())}
                    let clip=crate::knowledge_audio::read(&bytes,b)?;
                    levels.push(crate::knowledge_audio::dynamics(&clip.samples,clip.rate));
                    bands.push(crate::knowledge_audio::measure(&clip.samples,clip.rate,b)?);
                    (0..width*channels).map(|i|clip.samples[(i%width)*clip.samples.len()/width]).collect::<Vec<_>>()
                };
                if !independent{
                    let observed=self.invoke_metered(&json!({"operation":feature,"inputs":{"media":{"shape":[1,channels,width],"values":projection}}}),b,cancel.clone())?;
                    affinity.push(similarity(&intent,&mean_feature(&observed["result"]["outputs"]["context"],None,b)?)?);
                }
                continue
            }
            b.charge((N*128) as u64,0)?;
            let root=nonempty(row,"sha256")?.to_string();
            let _:Digest=root.parse()?;
            let raw=crate::native_session::decode_hex::<{4*N}>(nonempty(row,"rgba")?)?.to_vec();
            if profile!="K06"&&(!originals.insert(root.clone())||!projections.insert(hash(&raw))){
                return Err("E_CONFLICT: repeated original or identical visual observation".into())
            }
            if !original_motion&&raw.chunks_exact(4).any(|p|p[3]!=255){return Err("E_UNSUPPORTED: colour fitting requires opaque originals".into())}
            let (embedding,alignment)=if independent{(local_raster_feature(&raw),0.)}else{
                // This is an exact numerical replay of the same signed
                // E09 observation head and native projection, not a
                // transferable inference from similar original pixels.
                let key=format!("asterion.e09-visual-source/1:{h}:{w}:{}",hash(&raw));
                let (summary,reused)=self.visual_purpose_window(feature,&key,b,|budget|{
                    let observed=self.invoke_metered(&json!({"operation":feature,"inputs":{"media":project(&raw,h,w)?}}),budget,cancel.clone())?;
                    let embedding=mean_feature(&observed["result"]["outputs"]["context"],None,budget)?;
                    Ok((json!({"featureBits":embedding.iter().map(|v|v.to_bits()).collect::<Vec<_>>()}),
                        observed["validatedPure"]==true&&observed["acquisitionGranted"]==false))
                })?;
                let embedding=summary["featureBits"].as_array().filter(|r|!r.is_empty()).ok_or("E_INTEGRITY: exact visual observation feature")?
                    .iter().map(|v|v.as_u64().map(f64::from_bits).filter(|x|x.is_finite()).ok_or("E_INTEGRITY: exact visual observation feature bits".into()))
                    .collect::<Result<Vec<_>>>()?;
                if reused{feature_reused=feature_reused.checked_add(1).ok_or("E_LIMIT: exact visual source reuse count")?;}
                let alignment=similarity(&intent,&embedding)?;
                (embedding,alignment)
            };
            // Motion consumes the exact byte projection directly. RGB
            // floating-point colour-fit samples are not used in this role.
            let pixels=if profile=="K06"{Vec::new()}else if profile=="K02"&&!parents.is_empty()&&rows.len()%2==0{
                let tensor=crate::visual_transfer::apply(project(&raw,SIDE,SIDE)?,&q["parents"],b)?;
                let values=tensor["values"].as_array().ok_or("E_TYPE: conditioned pixels")?;
                (0..N).map(|i|std::array::from_fn(|c|(values[c*N+i].as_f64().unwrap_or(f64::NAN)+1.)*0.5)).collect()
            }else{raw.chunks_exact(4).map(|rgb|std::array::from_fn(|c|rgb[c] as f64/255.)).collect()};
            rows.push(Study{root,raw,pixels,feature:embedding,alignment});
        }
        let character=profile=="K01";
        let (mut rule,mut report)=if character{
            let identity=nonempty(q,"identity")?;
            if identity.len()>512||q["predecessor"]["namespace"]!=target.to_string()||q["predecessor"]["profile"]!="K01"||
                input[0]["canonicalResourceSha256"]!=input[0]["sha256"]{
                return Err("E_IDENTITY: require existing K01 and its signed canonical illustration".into())
            }
            let _:Digest=nonempty(&q["predecessor"],"revision")?.parse()?;
            let images=rows.iter().map(|r|r.pixels.clone()).collect::<Vec<_>>();
            let (model,mut report)=crate::knowledge_appearance::construct(identity,&images,b)?;
            if let Some(source)=input[0].get("canonicalSource"){
                let size=crate::native_program::value_bytes(source,8192,0)?;
                b.charge(size,0)?;
                report["canonicalSource"]=source.clone();
            }
            report["briefAffinity"]=json!(rows.iter().map(|r|r.alignment).collect::<Vec<_>>());
            (json!({"op":"record","fields":{"model":{"op":"const","value":model},"strength":{"op":"input","path":"/strength"}}}),report)
        }else if artist{
            let pairs=bands.chunks_exact(2).map(|pair|std::array::from_fn(|c|pair[1][c]-pair[0][c])).collect::<Vec<[f64;4]>>();
            let contrasts=levels.chunks_exact(2).map(|pair|[pair[0],pair[1]]).collect::<Vec<_>>();
            let (model,assessment)=if let Some(sources)=&recordings{
                let control=control_track.take().ok_or("E_EVIDENCE: Artist control missing")?;
                let rises=attacks.chunks_exact(2).map(|p|[p[0],p[1]]).collect::<Vec<_>>();
                let tails=releases.chunks_exact(2).map(|p|[p[0],p[1]]).collect::<Vec<_>>();
                let (mut model,mut report,demo)=sources.select(&control,&pairs,&contrasts,&rises,&tails,&articulations,bands[bands.len()-1],&q["predecessor"]["model"],b)?;
                crate::knowledge_audio::space::fit(&spatial,&q["predecessor"]["model"],&mut model,&mut report)?;
                crate::knowledge_audio::macro_grammar::fit(&macro_counts,&q["predecessor"]["model"],&mut model,&mut report)?;
                crate::knowledge_audio::macro_grammar::fit_transitions(&transition_counts,&q["predecessor"]["model"],&mut model,&mut report)?;
                report["recordings"]=Value::Array(measurements);
                if model.get("spatialPolicy").is_some(){report["audition"]["demonstratesStereoWidth"]=json!(false);}
                audition=Some(demo);
                (model,report)
            }else{
                let control=crate::knowledge_audio::read(&audio_original(&input[input.len()-2])?,b)?;
                crate::knowledge_audio::select(&pairs,&contrasts,&control,bands[bands.len()-1],&q["predecessor"]["model"],b)?
            };
            (json!({"op":"record","fields":{"model":{"op":"const","value":model},
                "strength":{"op":"input","path":"/strength"}}}),
             json!({"artist":assessment,"comparisons":pairs,"briefAffinity":affinity,"independentQuality":"unevaluated"}))
        }else if profile=="K06"{
            let fps=q["fps"].as_u64().filter(|n|(1..=240).contains(n)).ok_or("E_RANGE: original frame rate")? as u32;
            let regions=match q.get("motionRegions"){
                None=>u16::MAX,
                Some(v)=>v.as_u64().and_then(|v|u16::try_from(v).ok()).filter(|v|*v!=0)
                    .ok_or("E_RANGE: choose at least one of sixteen Motion regions")?,
            };
            let endpoint_identity=rows.first().zip(rows.last()).is_some_and(|(first,last)|first.root==last.root);
            let (mut law,mut report)=if original_motion{
                let descriptors=q["motionOriginalRasters"].as_array().ok_or("E_TYPE: held original Motion raster roster")?;
                let source=self.source.reader.restart_path().ok_or("E_PERMISSION: physically held Creator Motion scope required")?;
                let regional_cycle=!independent&&q["motionCycleEvidencePolicy"]=="exact-local-seam/1";
                let adaptive_coordination=(!independent&&q["motionAdaptiveCoordinationPolicy"]=="measured-relative-flow/1")||
                    (independent&&q["predecessor"]["model"].get("adaptiveRasterAnchors").is_some());
                let learned=(!independent&&q["motionAcquiredInterpretationPolicy"]=="original-raster-windows/1").then(||
                    manifest.exports.get("interpret/video").and_then(|e|motion_semantics::dims(&root,&form,&e.object.to_string()))).flatten();
                let projection=learned.and_then(|(dims,tokens)|{
                    let [_,h,w]=dims;let cells=h.checked_mul(w)? as u64;
                    let available=self.available_memory().ok()?.min(b.limits.memory_bytes.saturating_sub(workspace))/8;
                    let scratch=cells.checked_mul(64)?;
                    let frame=cells.checked_mul(16)?.checked_add(64)?;
                    let count=usize::try_from(available.checked_sub(scratch)?/frame).ok()?.min(input.len());
                    if count==0{return None}
                    Some((dims,tokens,count,scratch.checked_add(frame.checked_mul(count as u64)?)?))
                });
                if let Some((dims,tokens,count,memory))=projection{
                    if let Ok(_projection_hold)=self.reserve_external(memory){
                        let mut captured=crate::knowledge_media::VideoProjection::new(dims,count,b.limits.work.saturating_sub(b.work)/8);
                        let(law,mut report)=crate::knowledge_media::observe_projected_original_rasters(input,descriptors,source,&q["motionOriginalStage"],fps,regions,&mut captured,regional_cycle,adaptive_coordination,b)?;
                        let old=b.limits.work;
                        b.limits.work=b.work.saturating_add(old.saturating_sub(b.work)/2);
                        let optional=self.acquired_motion_windows(&captured,tokens,descriptors,fps,b,&cancel);
                        b.limits.work=old;
                        match optional{
                            Ok(Some(learned))=>report["motion"]["acquiredVideoInterpretation"]=learned,
                            Ok(None)=>{},
                            Err(error)if ["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|error.to_string().starts_with(p))=>{b.check()?;},
                            Err(error)=>return Err(error)
                        }
                        (law,report)
                    }else{crate::knowledge_media::observe_original_rasters_cycle(input,descriptors,source,&q["motionOriginalStage"],fps,regions,regional_cycle,adaptive_coordination,b)?}
                }else{crate::knowledge_media::observe_original_rasters_cycle(input,descriptors,source,&q["motionOriginalStage"],fps,regions,regional_cycle,adaptive_coordination,b)?}
            }else{crate::knowledge_media::observe(&rows,fps,endpoint_identity,regions,b)?};
            if original_motion&&independent&&!q["predecessor"].is_null(){
                crate::knowledge_media::retain_adaptive_prefix(&mut law,&q["predecessor"]["model"],&mut report,b)?;
            }
            (json!({"op":"record","fields":{"model":{"op":"const","value":law},"strength":{"op":"input","path":"/strength"}}}),report)
        }else{
        let ordinary_theme=profile=="K03"&&(q["ordinaryLibraryThemeStudy"]==true||previous_study["evaluation"]["ordinaryLibraryThemeStudy"]==true);
        let full_style_candidate=profile=="K04"&&q["surveys"].is_array();
        let (mut model,mut report)=if ordinary_theme{fit_ordinary_layout(&rows,&previous_study,&q["predecessor"]["model"],b)?}
            else{fit(profile,&rows,full_style_candidate,b)?};
        if independent&&!q["predecessor"].is_null(){
            let prior:Transfer=serde_json::from_value(q["predecessor"]["model"].clone())?;
            prior.validate()?;
            let score=|candidate:&Transfer|->Rgb{
                if profile=="K02"{
                    let source=&rows[rows.len()-2].pixels;
                    distance(&source.iter().map(|p|candidate.predict(*p,0.,0.,[0.;3]).map(|v|v.clamp(0.,1.))).collect::<Vec<_>>(),&rows[rows.len()-1].pixels)
                }else{
                    let target=signature(&rows[rows.len()-1].pixels,profile,if profile=="K04"{33}else{8});
                    distance(&(0..target.len()).map(|i|candidate.predict([0.;3],((i%8)as f64+0.5)/8.,
                        ((i/8)as f64+0.5)/8.,[i as f64/32.;3])).collect::<Vec<_>>(),&target)
                }
            };
            let old=score(&prior);let next=score(&model);
            let retain=(0..3).any(|c|next[c]>old[c]+1./255.);
            if ordinary_theme&&retain{return Err("E_INCONCLUSIVE: ordinary Theme candidate regressed on retained comparison".into())}
            if retain{model=prior;}
            report["previousColourLawComparison"]=json!({"priorChannelMAE":old,"candidateChannelMAE":next,
                "retainedPrior":retain,"comparisonUnchanged":true});
        }
        // Legacy projections can participate in a revision at their actual
        // resolution. Never upsample them and claim additional evidence.
        let side=if input.iter().all(|v|v.get("detailRgba").is_some()){64}else{SIDE};
        let mut images=Vec::new();
        for (i,row) in input.iter().enumerate(){
            if side==SIDE{images.push(rows[i].pixels.clone());continue}
            b.charge((side*side*96)as u64,0)?;
            let raw=crate::native_session::decode_hex::<16384>(nonempty(row,"detailRgba")?)?;
            if raw.chunks_exact(4).any(|p|p[3]!=255){return Err("E_UNSUPPORTED: opaque detail study required".into())}
            let pixels=if profile=="K02"&&!parents.is_empty()&&i%2==0{
                let values=(0..4).flat_map(|c|raw.chunks_exact(4).map(move|p|p[c]as f64/127.5-1.)).collect::<Vec<_>>();
                let t=crate::visual_transfer::apply(json!({"shape":[1,4,side,side],"values":values}),&q["parents"],b)?;
                (0..side*side).map(|j|std::array::from_fn(|c|(t["values"][c*side*side+j].as_f64().unwrap_or(f64::NAN)+1.)*0.5)).collect()
            }else{raw.chunks_exact(4).map(|p|std::array::from_fn(|c|p[c]as f64/255.)).collect()};
            images.push(pixels);
        }
        let (mut structure,mut assessment)=if profile=="K02"{
            let mut x=Vec::new();let mut y=Vec::new();let mut baseline=Vec::new();
            for pair in images.chunks_exact(2){
                x.push(pair[0].clone());y.push(pair[1].clone());
                baseline.push(pair[0].iter().map(|p|model.predict(*p,0.,0.,[0.;3]).map(|v|v.clamp(0.,1.))).collect());
            }
            let (structure,assessment)=crate::visual_structure::paired(&x,&y,&baseline,side,b)?;
            let index=x.len()-1;
            let source=&x[index];
            let truth=&y[index];
            let mut prediction=baseline[index].clone();
            crate::visual_structure::render(source,&mut prediction,side,side,&[(structure.clone(),1.)],b)?;
            let error=distance(&prediction,truth);
            let unchanged=distance(source,truth);
            if (0..3).any(|c|error[c]>unchanged[c]+1./255.)||!(0..3).any(|c|error[c]+1./255. < unchanged[c]){
                return Err("E_INCONCLUSIVE: no transferable paired correction improved the selection pair without channel regression".into())
            }
            report["composedChannelMAE"]=json!(error);
            report["unmodifiedChannelMAE"]=json!(unchanged);
            if !q["predecessor"].is_null(){
                let old=&q["predecessor"];
                let prior:Transfer=serde_json::from_value(old["model"].clone())?;
                prior.validate()?;
                let mut control=source.iter().map(|p|prior.predict(*p,0.,0.,[0.;3]).map(|v|v.clamp(0.,1.))).collect::<Vec<_>>();
                if let Some(raw)=old.get("structure"){
                    let prior:crate::visual_structure::Structure=serde_json::from_value(raw.clone())?;
                    prior.check("K02")?;
                    crate::visual_structure::render(source,&mut control,side,side,&[(prior,1.)],b)?;
                }
                report["previousComposedChannelMAE"]=json!(distance(&control,truth));
            }
            (structure,assessment)
        }else{crate::visual_structure::observe(profile,&images,side,b)?};
        let previous=&q["predecessor"];
        if !previous.is_null(){
            if previous["profile"]!=profile||previous["namespace"]!=target.to_string(){return Err("E_STALE: visual predecessor identity".into())}
            let prior:Transfer=serde_json::from_value(previous["model"].clone())?;
            prior.validate()?;
            if prior.profile()!=profile{return Err("E_CONFLICT: incompatible predecessor operator".into())}
            crate::visual_structure::reconcile(&mut structure,&previous["structure"],&mut assessment)?;
            let baseline=if profile=="K02"{
                let before=&rows[rows.len()-2].pixels;
                distance(&before.iter().map(|p|prior.predict(*p,0.,0.,[0.;3]).map(|v|v.clamp(0.,1.))).collect::<Vec<_>>(),
                    &rows[rows.len()-1].pixels)
            }else{
                let target=signature(&rows[rows.len()-1].pixels,profile,if profile=="K04"{33}else{8});
                let predicted=(0..target.len()).map(|i|prior.predict([0.;3],((i%8)as f64+0.5)/8.,
                    ((i/8)as f64+0.5)/8.,[i as f64/32.;3])).collect::<Vec<_>>();
                distance(&predicted,&target)
            };
            report["previousChannelMAE"]=json!(baseline);
        }
        if let Some(bank)=q.get("surveys"){
            let (field,study)=crate::visual_field::fit(bank,profile,&q["predecessor"],&previous_study,b)?;
            report["survey"]=study;
            structure.field=field;
            if profile=="K04"{
                let previous_full=previous_study["evaluation"]["fullResolutionTone"]["activeFullResolutionModel"]==true;
                let proposal=native_tone_fit(bank,&report["survey"],&model,&q["predecessor"]["model"],b)?;
                match proposal{
                    Some((candidate,mut evidence))=>{
                        if evidence["candidateAdmitted"]==true{
                            model=candidate;
                        }else if previous_full{
                            model=serde_json::from_value(q["predecessor"]["model"].clone())?;
                            evidence["activeFullResolutionModel"]=json!(true);
                            evidence["retainedExactPredecessorTone"]=json!(true);
                        }
                        report["fullResolutionTone"]=evidence;
                    },
                    None if previous_full=>{
                        model=serde_json::from_value(q["predecessor"]["model"].clone())?;
                        report["fullResolutionTone"]=json!({"schema":"asterion.k04-original-tone-study/1","activeFullResolutionModel":true,
                            "retainedExactPredecessorTone":true,"candidateAdmitted":false,"reason":"distinct full-resolution controls or exact native colour measurements not available"});
                    },
                    None=>{}
                }
                if report.get("fullResolutionTone").is_some(){
                    if let Some(previous)=report.get_mut("previousColourLawComparison"){previous["scope"]=json!("coarse-proposal-before-original-tone-selection");}
                }
                if report["coarseToneRejected"]==true&&report["fullResolutionTone"]["activeFullResolutionModel"]!=true{
                    return Err("E_CONFLICT: neither coarse projection nor independent original-resolution tone established transfer".into());
                }
                model.validate()?;
            }
            if profile=="K02"{
                let source=&images[images.len()-2];let truth=&images[images.len()-1];
                let mut enhanced=source.iter().map(|p|model.predict(*p,0.,0.,[0.;3]).map(|v|v.clamp(0.,1.))).collect::<Vec<_>>();
                crate::visual_structure::render(source,&mut enhanced,side,side,&[(structure.clone(),1.)],b)?;
                let error=distance(&enhanced,truth);
                if (0..3).any(|c|error[c]>report["composedChannelMAE"][c].as_f64().unwrap_or(0.)+1./255.){
                    structure.field=None;
                    report["survey"]["rejectedOnPreservation"]=json!(true);
                }else{report["composedChannelMAE"]=json!(error);}
            }
        }
        structure.check(profile)?;
        // A style inherits a theme's layout in its actual rendering program.
        // Measure the composed result on the selection example as well.
        if profile=="K04"&&!parents.is_empty(){
            let mut chain=parents.clone();
            chain.push(json!({"model":model,"structure":structure,"strength":1.}));
            let sample=&rows[rows.len()-1];
            let out=crate::visual_transfer::apply(project(&sample.raw,SIDE,SIDE)?,&Value::Array(chain),b)?;
            let pixels=(0..N).map(|i|std::array::from_fn(|c|(out["values"][c*N+i].as_f64().unwrap_or(f64::NAN)+1.)*0.5)).collect::<Vec<Rgb>>();
            report["jointToneDeviation"]=json!(distance(&signature(&pixels,profile,33),&signature(&sample.pixels,profile,33)));
        }
        report["structure"]=assessment;
        report["detailExtent"]=json!(side);
        report["scope"]=json!("visual relationships only");
        drop(images);
        (json!({"op":"record","fields":{"structure":{"op":"const","value":structure},"model":{"op":"const","value":model},
            "strength":{"op":"input","path":"/strength"}}}),report)
        };

        // A rebind is an explicit new candidate. Re-evaluate the *old*
        // complete chain on the same incoming original, not the output of
        // the replacement parents. The writer also checks the previous pins.
        if let Some(old)=q.get("previousParents"){
            let original=old.as_array().filter(|v|!v.is_empty()&&v.len()==parents.len())
                .ok_or("E_CONFLICT: dependency arity changed")?;
            if !matches!(profile,"K02"|"K04")||q["predecessor"].is_null(){
                return Err("E_TYPE: dependent visual study required".into())
            }
            let mut changes=Vec::new();
            for (prior,next) in original.iter().zip(parents){
                if prior["profile"]!=next["profile"]||prior["namespace"]!=next["namespace"]||
                    prior["strength"].as_f64()!=Some(1.0){
                    return Err("E_CONFLICT: preserve parent roles and namespaces".into())
                }
                if prior["revision"]!=next["revision"]{
                    changes.push(json!({"profile":next["profile"],"namespace":next["namespace"],
                        "from":prior["revision"],"to":next["revision"],"previousSha":prior["sha256"],
                        "previousManifest":prior["manifestChunk"],"sha256":next["sha256"],"manifestChunk":next["manifestChunk"]}));
                }else if prior!=next{return Err("E_CONFLICT: unchanged pin has different program".into())}
            }
            if changes.is_empty(){return Err("E_STALE: no changed parent revisions".into())}
            let mut chain=original.clone();
            chain.push(q["predecessor"].clone());
            let i=if profile=="K02"{input.len()-2}else{input.len()-1};
            let side=if profile=="K02"&&report["detailExtent"]==64{64}else{SIDE};
            let decode=|i:usize|->Result<Vec<u8>>{
                if side==SIDE{Ok(rows[i].raw.clone())}
                else{Ok(crate::native_session::decode_hex::<16384>(nonempty(&input[i],"detailRgba")?)?.to_vec())}
            };
            let raw=decode(i)?;
            let values=(0..4).flat_map(|c|raw.chunks_exact(4).map(move|p|p[c]as f64/127.5-1.)).collect::<Vec<_>>();
            let t=crate::visual_transfer::apply(json!({"shape":[1,4,side,side],"values":values}),&Value::Array(chain),b)?;
            let pixels=(0..side*side).map(|j|std::array::from_fn(|c|(t["values"][c*side*side+j].as_f64().unwrap_or(f64::NAN)+1.)*0.5)).collect::<Vec<Rgb>>();
            if profile=="K02"{
                let target=decode(i+1)?.chunks_exact(4).map(|p|std::array::from_fn(|c|p[c]as f64/255.)).collect::<Vec<Rgb>>();
                report["previousComposedChannelMAE"]=json!(distance(&pixels,&target));
                report.as_object_mut().ok_or("E_TYPE: comparison")?.remove("previousChannelMAE");
            }else{
                report["previousJointToneDeviation"]=json!(distance(&signature(&pixels,profile,33),&signature(&rows[i].pixels,profile,33)));
            }
            report["dependencyChanges"]=Value::Array(changes);
        }
        if let Some(raw)=q.get("meshes"){
            if profile!="K02"{return Err("E_TYPE: paired rest shapes require Methodology".into())}
            if !q["meshSelectorOrdinal"].is_null()&&q["predecessor"].is_null(){
                return Err("E_EVIDENCE: only a retained study can pin a prior comparison pair".into())
            }
            let (law,assessment)=crate::knowledge_proportions::discover(raw,&q["meshSelectorOrdinal"],b)?;
            report["proportions"]=assessment;
            rule["fields"]["proportions"]=json!({"op":"const","value":law});
        }
        if !artist&&profile!="K06"{
            if let Some(bank)=q["surveys"].as_array(){
                let missing=bank.iter().filter_map(|row|row["sha256"].as_str()).filter(|root|!originals.contains(*root)).collect::<Vec<_>>();
                report["wholeViewCoverage"]=json!({"measuredWholeViews":rows.len(),"originalResolutionSurveyRows":bank.len(),
                    "surveySourcesWithoutDistinctRetainedWholeProjection":missing,"globalSourceCountCeiling":false,
                    "exactProcessAttestedFeatureReplays":feature_reused,"nativeFeatureProjectionOnly":true,"canonicalIdentityInferred":false});
            }
        }
        if q["ordinaryLibraryStyleStudy"]==true||previous_study["evaluation"]["ordinaryLibraryStyleStudy"]==true{
            if profile!="K04"{return Err("E_SCOPE: ordinary Library style study is K04 only".into())}
            report["ordinaryLibraryStyleStudy"]=json!(true);
        }
        if q["ordinaryLibraryThemeStudy"]==true||previous_study["evaluation"]["ordinaryLibraryThemeStudy"]==true{
            if profile!="K03"{return Err("E_SCOPE: ordinary Library Theme study is K03 only".into())}
            report["ordinaryLibraryThemeStudy"]=json!(true);
        }
        if let Some(capture)=q.get("ordinaryLibraryMotionSource"){
            if profile!="K06"||independent||!original_motion||capture["schema"]!="nexus.ordinary-library-motion-study/1"||
                capture["wholeSource"]!=false||capture["loopEstablished"]!=false||
                capture["rigIdentityEstablished"]!=false||capture["independentlyAccepted"]!=false{
                return Err("E_SCOPE: ordinary Library source is a finite decoded Motion observation".into())
            }
            let source:Digest=nonempty(capture,"sourceSha256")?.parse()?;
            let _=source; // The clip itself is host-verified; this reader independently verifies held decoded frame rasters.
            if capture["sourceLocation"].as_u64().unwrap_or(0)==0||capture["sourceBytes"].as_u64().unwrap_or(0)==0||
                capture["videoTrack"].as_u64().is_none()||capture["decode"]["scaled"]!=false||
                capture["decode"]["basis"]!="decoded-cropped-presentation-raster"{
                return Err("E_EVIDENCE: ordinary Library Motion source binding".into())
            }
            let roots=capture["decodedFrameSha256"].as_array().ok_or("E_TYPE: decoded Motion frame roots")?;
            let times=capture["timestampsUs"].as_array().ok_or("E_TYPE: decoded presentation times")?;
            let fps=q["fps"].as_u64().filter(|v|*v>0&&*v<=240).ok_or("E_RANGE: Motion clock")?;
            let duration=capture["sourceDurationUs"].as_u64().ok_or("E_RANGE: Motion source duration")?;
            let start=times.first().and_then(Value::as_u64).ok_or("E_RANGE: Motion start")?;
            let extent=&report["motion"]["correspondence"]["sourceExtent"];
            if roots.len()!=rows.len()||times.len()!=rows.len()||rows.len()<4||capture["clockHz"]!=fps||
                extent[0]!=capture["decode"]["width"]||extent[1]!=capture["decode"]["height"]{
                return Err("E_EVIDENCE: mismatched decoded Motion roster".into())
            }
            let mut last=None;let mut max_drift=0;
            for (i,(row,time)) in rows.iter().zip(times).enumerate(){
                b.branch()?;
                let time=time.as_u64().filter(|time|*time<duration&&last.is_none_or(|last|last<*time))
                    .ok_or("E_RANGE: nonsequential decoded presentation clock")?;
                if roots[i].as_str()!=Some(row.root.as_str()){return Err("E_INTEGRITY: decoded Motion frame changed".into())}
                let expected=start.checked_add((i as u64).checked_mul(1_000_000).and_then(|v|v.checked_add(fps/2))
                    .ok_or("E_RANGE: Motion clock extent")?/fps).ok_or("E_RANGE: Motion clock extent")?;
                max_drift=max_drift.max(time.abs_diff(expected));last=Some(time);
            }
            if capture["maxClockQuantizationUs"]!=max_drift||max_drift>1000u64.max(50_000/fps){
                return Err("E_EVIDENCE: decoded clock exceeds finite Motion quantization".into())
            }
            report["motion"]["ordinaryLibraryCapture"]=capture.clone();
            report["motion"]["ordinaryLibraryCaptureAuthority"]=json!({"sourceClip":"host-selected verified Library location",
                "decodedTimestamps":"host codec observations; quantization checked against native clock",
                "heldFrameRasters":"native digest and reciprocal correspondence verified",
                "clipBitstreamIndependentlyDecodedByKnowledge":false,"independentlyAccepted":false});
        }else if independent&&profile=="K06"&&previous_study["evaluation"]["motion"]["ordinaryLibraryCapture"].is_object(){
            // The file-owned learner may extend an exact retained decoded
            // sequence without a Creator. Do not lose the original clip
            // provenance or pretend newly appended observations came from it.
            let previous=&previous_study["evaluation"]["motion"];
            let capture=&previous["ordinaryLibraryCapture"];
            let roots=capture["decodedFrameSha256"].as_array().ok_or("E_INTEGRITY: retained Motion capture roots")?;
            if roots.len()>rows.len()||!roots.iter().zip(&rows).all(|(root,row)|root.as_str()==Some(row.root.as_str())){
                return Err("E_EVIDENCE: original Library Motion capture must survive evolution".into())
            }
            report["motion"]["ordinaryLibraryCapture"]=capture.clone();
            report["motion"]["ordinaryLibraryCaptureAuthority"]=previous["ordinaryLibraryCaptureAuthority"].clone();
            report["motion"]["ordinaryLibraryCaptureExtension"]=json!({"originalDecodedFrames":roots.len(),
                "additionalFrameCount":rows.len()-roots.len(),"additionalFramesAttributedToOriginalClip":false});
        }
        report["contextWindows"]=json!(coverage);
        report["contextCoverage"]=json!({"bytes":covered,"expectedBytes":purpose.len(),
            "complete":!independent&&covered==purpose.len(),"orderedContextWindows":true,
            "crossWindowRelationshipsFullyResolved":false,"independentPurposeReinterpreted":false,
            "reusedExactContextWindows":replayed,"reuseScope":"actual-process-attested-native-window"});
        if independent{
            if report.get("briefAffinity").is_some(){report["briefAffinity"]=Value::Null;}
            let no_regression=if profile=="K02"{
                let a=report["previousComposedChannelMAE"].as_array();
                let z=report["composedChannelMAE"].as_array();
                a.zip(z).is_none_or(|(a,z)|a.iter().zip(z).all(|(a,z)|z.as_f64().zip(a.as_f64())
                    .is_some_and(|(z,a)|z<=a+1./255.)))
            }else if profile=="K04"&&report["survey"]["styleDetailPartition"].is_object(){
                let partition=&report["survey"]["styleDetailPartition"];
                let ordinary=q["ordinaryLibraryStyleStudy"]==true||previous_study["evaluation"]["ordinaryLibraryStyleStudy"]==true;
                partition["newDistinctControl"]==true&&partition["earlierControlsNonRegressed"]==true&&
                    (!ordinary||partition["newControlImproved"]==true)
            }else{profile!="K01"};
            report["independentEvolution"]=json!({"domain":profile,"parent":self.source.revision(),
                "scope":"measured-domain-refit","purposeAffinity":"not-remeasured",
                "priorSemanticObservationsRetainedInParent":true,"independentlyAccepted":false,
                "selectedByMeasuredComparison":no_regression,"intakeBatch":q["intakeBatch"]});
        }
        let paged_writing=held_pages.as_ref().map(|sources|sources.iter().filter(|s|s.role=="written").collect::<Vec<_>>()).unwrap_or_default();
        let mut relations=if paged_writing.is_empty(){crate::knowledge_relations::discover(&q["written"],brief,b)?}
            else{crate::knowledge_relations::discover_loaded(brief,b,&mut FileWritten{sources:&paged_writing})?};
        if !relations.is_null()&&!matches!(profile,"K01"|"K02"|"K03"){
            return Err("E_TYPE: unsupported written study role".into())
        }
        // Never feed a reserved comparison image to the construction search.
        // Study raw projections, before any inherited visual transfer.
        let train=match profile{"K02"=>rows.len()-2,"K03"|"K04"=>rows.len()-1,_=>rows.len()};
        let mut links=if independent{
            previous_study["evaluation"]["relations"]["grounding"]["contextCandidates"].as_array().cloned().unwrap_or_default()
        }else{Vec::new()};
        let mut survey=written_context::Survey::default();
        let spatial=if !artist&&profile!="K06"{
            let ordinary_theme=report["ordinaryLibraryThemeStudy"]==true;
            let teaching:Vec<_>=if ordinary_theme{
                let roots=report["fitRoots"].as_array().ok_or("E_INTEGRITY: Theme teaching roster")?;
                rows.iter().filter(|row|roots.iter().any(|root|root.as_str()==Some(row.root.as_str()))).collect()
            }else{rows[..train].iter().collect()};
            let images=teaching.iter().map(|row|row.raw.chunks_exact(4).map(|p|
                std::array::from_fn(|c|p[c]as f64/255.)).collect::<Vec<Rgb>>()).collect::<Vec<_>>();
            // Directly compare observed writing against the same E09 space
            // as these projections. Exclude authored directives and record
            // the runner-up. A positive margin conveys no identity authority.
            for (i,document) in q["written"].as_array().into_iter().flatten().enumerate().filter(|_|!independent){
                let encode=|part:&str,b:&mut Budget<'_>|{
                    let goal=self.invoke_metered(&json!({"operation":context,"inputs":{"text":part}}),b,cancel.clone())?;
                    let tokens=goal["result"]["tokenCount"].as_u64().ok_or("E_INTEGRITY: written observation tokens")?;
                    mean_feature(&goal["result"]["context"],Some(usize::try_from(tokens)?),b)
                };
                let link=if paged_writing.is_empty(){survey.compare(document,&rows[..train],limit,b,encode)?}
                    else{survey.compare_loaded(i,&mut FileWritten{sources:&paged_writing},&rows[..train],limit,b,encode)?};
                if let Some(link)=link{links.push(link);}
            }
            let control=if ordinary_theme{
                rows.iter().find(|row|report["ordinaryLayoutGeneralization"]["freshRoot"].as_str()==Some(row.root.as_str()))
            }else if profile=="K03"{rows.get(train)}else{None};
            let check=control.map(|row|row.raw.chunks_exact(4).map(|p|
                std::array::from_fn(|c|p[c]as f64/255.)).collect::<Vec<Rgb>>());
            let mut observed=crate::knowledge_appearance::spatial_observations(&images,check.as_deref(),b)?;
            if ordinary_theme{
                observed["teachingSources"]=json!(teaching.iter().map(|row|&row.root).collect::<Vec<_>>());
                observed["comparisonSource"]=json!(control.ok_or("E_INTEGRITY: fresh spatial control")?.root);
            }
            observed
        }else{Value::Null};
        crate::knowledge_grounding::attach(&mut relations,q,profile,&spatial,&bands,&report,&links,b)?;
        if q["written"].as_array().is_some_and(|rows|!rows.is_empty())&&relations["grounding"].is_object(){
            relations["grounding"]["contextCoverage"]=survey.coverage();
        }
        if character{
            if let Some(bank)=q.get("surveys"){
                let (model,assessment)=crate::knowledge_appearance::learn_regions(bank,b)?;
                rule["fields"]["regional"]=json!({"op":"const","value":model});
                report["survey"]=assessment;
            }
        }
        if character&&independent&&!measurement_only&&q["characterStudyEvidence"].is_array(){
            if previous_study.is_null(){return Err("E_EVIDENCE: exact retained Character observations".into())}
            let incumbent=self.invoke_metered(&json!({"operation":"character.appearance","inputs":{"strength":1}}),b,cancel.clone())?["result"]["condition"].clone();
            let mut candidate=json!({"model":rule["fields"]["model"]["value"],"strength":1});
            if rule["fields"]["regional"]["value"].is_object(){candidate["regional"]=rule["fields"]["regional"]["value"].clone();}
            let source_sha=self.source.reader.preserved_sha256().ok_or("E_PERMISSION: preserved Character predecessor")?.to_string();
            if crate::knowledge_appearance::preserve_confirmed_variation(&incumbent,&mut candidate,b)?{
                let comparison=crate::knowledge_appearance::evaluate_confirmed_variation(&incumbent,&candidate,&previous_study,q,
                    self.source.namespace(),self.source.revision(),&source_sha,b)?;
                rule["fields"]["model"]["value"]=candidate["model"].clone();
                if candidate["regional"].is_object(){rule["fields"]["regional"]=json!({"op":"const","value":candidate["regional"]});}
                else if let Some(fields)=rule["fields"].as_object_mut(){fields.remove("regional");}
                report["appearance"]["supported"]=json!(candidate["model"]["stable"].as_array().ok_or("E_INTEGRITY: stable region roster")?.iter().filter(|v|**v==true).count());
                report["independentEvolution"]["selectedByMeasuredComparison"]=comparison["selectedByMeasuredComparison"].clone();
                report["characterVariationComparison"]=comparison;
                let mut retained=Vec::new();
                for record in previous_study["evaluation"]["characterVariationControls"].as_array().into_iter().flatten().chain(q["characterStudyControls"].as_array().into_iter().flatten()){
                    b.charge(crate::native_program::value_bytes(record,b.limits.memory_bytes,0)?,0)?;
                    retained.push(record.clone());
                }
                report["characterVariationControls"]=json!(retained);
                report["survey"]["geometryAtlasRetained"]=json!(true);
            }else{
                report["characterVariationComparison"]=json!({"schema":"asterion.k01-confirmed-appearance-comparison/1",
                    "selectedByMeasuredComparison":false,"reason":"canonical appearance graph or retained regional source roster changed"});
            }
        }
        if profile=="K03"&&!spatial.is_null(){
            report["sceneRelations"]=spatial.clone();
            if report["ordinaryLibraryThemeStudy"]!=true{report["sceneRelations"]["comparisonSource"]=json!(rows[train].root);}
            if report["ordinaryLibraryThemeStudy"]==true{
                let c=&spatial["independentComparison"];
                let supported=c["supported"].as_u64().unwrap_or(0);
                let opposed=c["opposed"].as_u64().unwrap_or(0);
                if supported==0||supported<=opposed{return Err("E_INCONCLUSIVE: ordinary Theme region relations did not transfer".into())}
            }
        }
        if independent&&relations["grounding"].is_object(){
            relations["grounding"]["newTextImageAffinityMeasured"]=json!(false);
            if let Some(old)=previous_study["evaluation"]["relations"]["grounding"].get("contextCoverage"){
                relations["grounding"]["contextCoverage"]=old.clone();
            }
        }
        if !relations.is_null(){
            report["relations"]=relations.clone();
            rule["fields"]["relations"]=json!({"op":"const","value":relations});
        }
        if measurement_only{
            // The held comparison and canonical anchor are witnesses, not
            // additional training works. The group digest covers all actual
            // teaching originals, including full-resolution survey sources.
            let excluded=owned_study_control_count(profile);
            let start=usize::from(profile=="K01");
            let end=input.len().checked_sub(excluded).ok_or("E_EVIDENCE: source work extent")?;
            let mut teaching=input[start..end].iter().map(|row|operative::field(row,"sha256").map(str::to_owned)).collect::<Result<Vec<_>>>()?;
            let mut roots=input.iter().map(|row|operative::field(row,"sha256").map(str::to_owned)).collect::<Result<Vec<_>>>()?;
            if let Some(bank)=q["surveys"].as_array(){
                let held=report["survey"]["illumination"]["controls"].as_array();
                for (i,item) in bank.iter().enumerate(){
                    let root=operative::field(item,"sha256")?;
                    roots.push(root.to_owned());
                    if !held.is_some_and(|controls|controls.iter().any(|v|v==root))&&
                        report["survey"]["selectionIndex"].as_u64()!=Some(i as u64)&&!input[end..].iter().any(|v|v["sha256"]==root){
                        teaching.push(root.to_owned());
                    }
                }
            }
            if let Some(meshes)=q["meshes"].as_array(){
                for (i,row) in meshes.iter().enumerate(){
                    let root=operative::field(row,"sha256")?.to_owned();roots.push(root.clone());
                    let selector=report["proportions"]["selectorOrdinal"].as_u64();
                    if selector!=Some((i/2+1)as u64){teaching.push(root);}
                }
            }
            if let Some(written)=q["written"].as_array(){
                for row in written{
                    let root=operative::field(row,"sha256")?.to_owned();roots.push(root.clone());teaching.push(root);
                }
            }
            let packet=crate::native_program::knowledge_domain_learning::report_measurements(profile,
                self.source.namespace(),self.source.revision(),&root["payload"]["data"][measured_domain],
                &report,&teaching,&roots,&q["intakeBatch"],b)?;
            b.output(&packet)?;return Ok(packet);
        }
        let mut bytes=Vec::new();
        let mut pack_file=motion_stage.as_ref().or(theme_stage.as_ref()).map(|dir|std::fs::OpenOptions::new().create_new(true).write(true)
            .open(dir.join(if theme_stage.is_some(){"theme-issued.pack"}else{"motion-issued.pack"}))).transpose()?;
        let mut pack_extent=0u64;
        let mut sink=|block:&[u8]|->Result<()>{
            use std::io::Write;
            if let Some(file)=pack_file.as_mut(){
                file.write_all(block)?;pack_extent=pack_extent.checked_add(block.len()as u64).ok_or("E_LIMIT: Motion generated pack extent")?;
            }else{bytes.extend_from_slice(block);}
            Ok(())
        };
        let registry=Value::Null;
        let pack=if motion_stage.is_some(){q["motionRoster"]["packMaximum"].as_u64().filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: held Motion pack storage grant")?.min(b.limits.output_bytes.saturating_sub(b.output_bytes))}
            else if theme_stage.is_some(){q["themeSurveyRoster"]["packMaximum"].as_u64().filter(|n|*n>0)
                .ok_or("E_RESOURCE_EXHAUSTED: held Theme generated pack storage grant")?.min(b.limits.output_bytes.saturating_sub(b.output_bytes))}
            else if profile=="K06"{(workspace/4).min(b.limits.output_bytes.saturating_sub(b.output_bytes))}else{1<<20};
        let mut em=new_emitter(target,&registry,pack,&mut sink,b)?;
        let mut chain=parents.iter().map(|r|json!({"op":"const","value":r})).collect::<Vec<_>>();
        chain.push(rule.clone());
        let (condition,apply,operator)=if character{("character.appearance","character.compare","appearance.compare")}
            else if artist{("artist.condition","artist.apply","artist.transfer")}
            else if profile=="K06"{("motion.condition","motion.apply","animation.transfer")}
            else{("visual.condition","visual.apply","image.transfer")};
        for (name,mut inputs,out,mut expression) in [
            (condition,vec!["strength"],"condition",rule.clone()),
            (apply,vec!["strength","media"],"media",json!({"op":operator,
                "models":{"op":"array","items":chain},"tensor":{"op":"input","path":"/media"}}))
        ]{
            if character&&name==apply{
                // Comparison output is evidence, never a recognized identity.
                expression["models"]["items"][0]["fields"]["namespace"]=json!({"op":"const","value":target.to_string()});
            }
            if artist&&name==apply{
                inputs.push("sampleRate");
                expression["rate"]=json!({"op":"input","path":"/sampleRate"});
            }
            let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
                "body":{"op":"record","fields":{(out):expression}}});
            let contract=finish::contract("visual",name,&inputs,&[out]);
            em.mechanism(name,program,"native.program",contract,true,b)?;
        }
        let report_resource=if motion_stage.is_some(){Some(motion_report_resource(&mut em,&report,false,b)?)}else{None};
        let native_law=if motion_stage.is_some(){
            let model=&rule["fields"]["model"]["value"];
            let (mut pin,mut roots)=motion_report_resource(&mut em,model,true,b)?;
            let (intervals,regional_roots)=motion_interval_resource(&mut em,model,b)?;
            pin["regionalIntervals"]=intervals;roots.extend(regional_roots);
            if let Some((cyclic,cyclic_roots))=motion_cyclic_path_resource(&mut em,model,b)?{
                pin["cyclicAdaptivePaths"]=cyclic;roots.extend(cyclic_roots);
            }
            Some((pin,roots))
        }else{None};
        let report_pin=report_resource.as_ref().map(|(pin,_)|pin);
        let summary=report_pin.map(|pin|motion_report_summary(&report,pin)).transpose()?;
        let evidence=if character{
            let mut data=json!({"schema":"asterion.character-regions/1","instruction":brief,"creator":self.source.namespace(),
                "revision":self.source.revision(),"feature":feature,"context":context,"originals":input,
                "parents":[],"previousRevision":q["predecessor"]["revision"],"evaluation":report,"accepted":false,"independentStudy":independent});
            if let Some(surveys)=q.get("surveys"){data["surveys"]=surveys.clone();}
        if let Some(meshes)=q.get("meshes"){data["visualStudy"]["meshes"]=meshes.clone();}
        if let Some(written)=q["written"].as_array(){data["written"]=json!(written);}
            em.mechanism("character.observations",json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
                "body":{"op":"record","fields":{"observations":{"op":"const","value":data}}}}),"native.program",
                finish::contract("character","character.observations",&[],&["observations"]),true,b)?;
            let mut roots=BTreeSet::new();
            for row in &rows{
                let bytes=crate::owned_codec::png(&row.raw,SIDE,SIDE)?;
                let chunk=em.chunk(&bytes,b)?;
                roots.insert(nonempty(&chunk,"chunk")?.to_owned());
            }
            roots
        }else{
        let mechanism=nonempty(&em.ops,apply)?.to_owned();
        let (content,mut data,mut evidence)=if artist{artist_content(&mut em,input,brief,&report,&mechanism,&tracks,audition,b)?}
            else{image_content(&mut em,profile,brief,&rows,&report,&mechanism,report_pin,b)?};
        if let Some((_,roots))=report_resource.as_ref(){evidence.extend(roots.iter().cloned());}
        if let Some((_,roots))=native_law.as_ref(){evidence.extend(roots.iter().cloned());}
        let preview_roster=if motion_stage.is_some(){Some(motion_preview_roster(&mut em,input,&rows,&mut evidence,b)?)}else{None};
        let originals=preview_roster.as_ref().map(|(rows,_)|rows.clone()).unwrap_or_else(||json!(input));
        data["visualStudy"]=json!({"schema":if artist{"asterion.artist-contrast/1"}else if original_motion{crate::knowledge_media::MOTION_RASTER_TRANSPORT}
            else if profile=="K06"{"asterion.motion-phase/1"}else{"asterion.visual-transfer/1"},"instruction":brief,"creator":self.source.namespace(),
             "revision":self.source.revision(),"feature":feature,"context":context,"originals":originals,
             "parents":parents,"previousRevision":q["predecessor"]["revision"],"evaluation":summary.as_ref().unwrap_or(&report),"accepted":false,"independentStudy":independent});
        if let Some((_,resource))=preview_roster{data["visualStudy"]["previewRoster"]=resource;}
        if let Some((law,_))=native_law.as_ref(){
            data["visualStudy"]["motionNativeLaw"]=law.clone();
            if let Some(context)=motion_acquired_context(&report,self.source.revision(),b)?{
                data["visualStudy"]["motionAcquiredContext"]=context;
            }
        }
        if let Some(surveys)=q.get("surveys"){data["visualStudy"]["surveys"]=surveys.clone();}
        if let Some(sources)=held_pages.as_ref(){
            data["visualStudy"]["writtenStudyTransport"]=json!(WRITTEN_TRANSPORT);
            for role in ["written","meshes"]{
                if q.get(role).is_some(){data["visualStudy"][role]=written_output(&mut em,sources,role,&mut evidence,b)?;}
            }
        }else{
            if let Some(meshes)=q.get("meshes"){data["visualStudy"]["meshes"]=meshes.clone();}
            if let Some(written)=q["written"].as_array(){data["visualStudy"]["written"]=json!(written);}
        }
        let profile_object=em.object("asterion.profile","asterion:profile",json!({"data":data,"operations":em.ops,"content":content}),b)?;
        em.exports["asterion.profile"]=json!({"object":profile_object,"contract":finish::contract("visual","profile",&[],&[]),
            "policy":{"scope":"private","publication":false},"closureRoots":[{"table":"objects","id":profile_object}]});
        evidence
        };
        let mut chunks=em.chunks;
        let mut result=json!({"derivative":profile,"namespace":target.to_string(),"records":em.records,"exports":em.exports,
            "ownedRoots":em.roots,"evidenceRoots":evidence,"dependencies":dependencies,"comparison":summary.as_ref().unwrap_or(&report)});
        if let Some(file)=pack_file.as_ref(){
            file.sync_all()?;
            if file.metadata()?.len()!=pack_extent||pack_extent==0{return Err("E_INTEGRITY: generated Motion pack extent".into())}
            b.output_bytes=b.output_bytes.checked_add(pack_extent).filter(|n|*n<=b.limits.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: complete original Motion generated pack")?;
            if theme_stage.is_some(){result["themeSurveyPack"]=json!({"roster":q["themeSurveyRoster"],"bytes":pack_extent});}
            else{result["motionPack"]=json!({"rosterSha256":q["motionRoster"]["sha256"],"bytes":pack_extent});}
        }
        for chunk in &mut chunks{
            if motion_stage.is_some()||theme_stage.is_some(){
                let offset=chunk["offset"].as_u64().ok_or("E_INTEGRITY: Motion generated pack offset")?;
                let length=chunk["length"].as_u64().filter(|n|*n>0&&offset.checked_add(*n).is_some_and(|end|end<=pack_extent)).ok_or("E_INTEGRITY: generated Motion pack range")?;
                *chunk=json!({"kind":6,(if theme_stage.is_some(){"themePackOffset"}else{"motionPackOffset"}):offset,"length":length,
                    "expectedDigest":chunk["expectedDigest"],"expectedSha256":chunk["expectedSha256"]});
                continue
            }
            let i=chunk["offset"].as_u64().ok_or("E_INTEGRITY: pack offset")? as usize;
            let n=chunk["length"].as_u64().ok_or("E_INTEGRITY: pack length")? as usize;
            b.charge(n as u64*4,0)?;
            let raw=bytes.get(i..i+n).ok_or("E_INTEGRITY: emitted visual pack")?;
            let mut descriptor=json!({"kind":6,"expectedDigest":chunk["expectedDigest"],"expectedSha256":chunk["expectedSha256"]});
            if compact_motion{
                // Stay in the existing authenticated inline route. Convert
                // pages directly to ASCII, not one heap Value per octet.
                let digits=b"0123456789abcdef";
                let mut text=String::new();text.try_reserve_exact(n.checked_mul(2).ok_or("E_LIMIT: compact Motion bytes")?)?;
                for page in raw.chunks(65536){
                    b.charge(page.len()as u64*4,0)?;
                    for &v in page{text.push(digits[(v>>4)as usize]as char);text.push(digits[(v&15)as usize]as char);}
                }
                descriptor["motionHex"]=Value::String(text);
            }else{descriptor["bytes"]=json!(raw);}
            *chunk=descriptor;
        }
        chunks.extend(tracks.into_iter().flatten());
        drop(paged_writing);
        if let Some(sources)=held_pages{for source in sources{chunks.extend(source.pages);}}
        result["chunks"]=Value::Array(chunks);
        if motion_stage.is_some()&&q.get("motionHostHeapBytes").is_some(){
            // A paged capture's Java source roster is small, but current
            // signed program records and host comparison parse are still
            // data dependent. Measure their real encoded response size
            // without allocating another serialized copy, before JNI can
            // allocate the String or the host enters structured parsing.
            use std::io::{self,Write};
            struct Extent(u64);
            impl Write for Extent{
                fn write(&mut self,bytes:&[u8])->io::Result<usize>{
                    self.0=self.0.checked_add(bytes.len()as u64).ok_or_else(||io::Error::other("Motion host response extent"))?;
                    Ok(bytes.len())
                }
                fn flush(&mut self)->io::Result<()>{Ok(())}
            }
            let heap=q["motionHostHeapBytes"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE_EXHAUSTED: Motion host heap grant")?;
            let mut wire=Extent(0);serde_json::to_writer(&mut wire,&result)?;
            let report=result["comparison"]["motionReport"]["bytes"].as_u64().ok_or("E_INTEGRITY: exact Motion report extent")?;
            let candidate=wire.0.checked_add(65536).ok_or("E_LIMIT: Motion host envelope")?;
            let needed=candidate.checked_mul(24).and_then(|v|v.checked_add(report.checked_mul(16)?)).ok_or("E_LIMIT: Motion host working set")?;
            let abi=64u64<<20;
            if candidate>abi||needed>heap{
                let count=input.len()as u128;
                // Advisory retry extent is derived from the actual failed
                // candidate/report cost. It is not output permission or
                // a claim that a shortened source is a complete action.
                let estimate=((count*(heap as u128)/(needed.max(1)as u128)).min(count*(abi as u128)/(candidate.max(1)as u128))*3/4)
                    .min(count.saturating_sub(1));
                let prefix=if estimate>=4{estimate}else{0};
                return Err(format!("E_RESOURCE_EXHAUSTED: complete Motion host materialization candidateBytes={} reportBytes={} requiredHeap={} grantedHeap={} suggestedPrefix={}",
                    candidate,report,needed,heap,prefix).into())
            }
        }
        if theme_stage.is_some(){
            use std::io::{self,Write};
            struct Size(u64);
            impl Write for Size{
                fn write(&mut self,bytes:&[u8])->io::Result<usize>{self.0=self.0.checked_add(bytes.len()as u64).ok_or_else(||io::Error::other("Theme response extent"))?;Ok(bytes.len())}
                fn flush(&mut self)->io::Result<()>{Ok(())}
            }
            let heap=q["themeHostHeapBytes"].as_u64().filter(|n|*n>0).ok_or("E_RESOURCE_EXHAUSTED: Theme host heap grant")?;
            let mut size=Size(0);serde_json::to_writer(&mut size,&result)?;
            let wire=size.0.checked_add(65536).ok_or("E_LIMIT: Theme host response envelope")?;
            if wire>64u64<<20||wire.checked_mul(18).is_none_or(|n|n>heap){
                return Err(format!("E_RESOURCE_EXHAUSTED: complete Theme signed-profile response bytes={} hostHeap={}; no reference omitted",wire,heap).into())
            }
        }
        b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]
mod independent_study_tests{
    use super::*;
    #[test]fn keeps_exact_comparison_work_out_of_new_training(){
        let old=vec![json!({"sha":"a"}),json!({"sha":"b"}),json!({"sha":"held"})];
        assert!(preserves_owned_roster("K04",&old,&[old[0].clone(),old[1].clone(),json!({"sha":"new"}),old[2].clone()]));
        assert!(!preserves_owned_roster("K04",&old,&[old[0].clone(),old[1].clone(),old[2].clone(),json!({"sha":"new"})]));
        let paired=vec![json!(1),json!(2),json!(3),json!(4),json!(5),json!(6)];
        assert!(preserves_owned_roster("K02",&paired,&[json!(1),json!(2),json!(3),json!(4),json!(7),json!(8),json!(5),json!(6)]));
        assert!(!preserves_owned_roster("K02",&paired,&[json!(1),json!(2),json!(3),json!(4),json!(5),json!(6),json!(7),json!(8)]));
    }
    #[test]fn measured_local_descriptor_supports_visual_diversity_without_text_inference(){
        let mut a=vec![255u8;4*N];let mut z=a.clone();
        for (i,p) in a.chunks_exact_mut(4).enumerate(){p[1]=0;p[2]=0;if i%2==0{p[0]=0;}}
        for p in z.chunks_exact_mut(4){p[0]=0;p[1]=255;p[2]=0;}
        let a=local_raster_feature(&a);let z=local_raster_feature(&z);
        assert_eq!(a.len(),96);assert!((a.iter().map(|x|x*x).sum::<f64>()-1.).abs()<1e-10);
        assert!(a.iter().zip(&z).map(|(x,y)|x*y).sum::<f64>()<0.9);
        assert!(same_measured_value(&json!({"value":1}),&json!({"value":1.0})));
    }
}
