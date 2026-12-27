//! Retain the exact selected field/edit annotation, never a caller's
//! precomputed latent or numerical feature sheet. Implements
//! asterion.owned.construction.conditioning_tensors (owned-typed-fields/1).
use super::{exact, json, operative, parse, Budget, Result, Value};
use sha2::{Digest, Sha256};
use std::collections::{BTreeSet,BTreeMap};

const KINDS: [&str; 7] = [
    "object", "array", "null", "boolean", "integer", "number", "string",
];
const SCHEMA: &str = "asterion.initial-visual-supervision/1";

fn extent(value: &Value, maximum: usize) -> Result<usize> {
    Ok(value
        .as_u64()
        .filter(|n| *n > 0 && *n <= maximum as u64)
        .ok_or("E_LIMIT: bounded visual supervision extent")? as usize)
}

// Ordered pair replacement is equivalent to ByteTokenizer.encode: an
// earlier rank can never refer to a later newly formed token.
fn literal_ids(raw: &[u8], merges: &Value, b: &mut Budget<'_>) -> Result<Vec<usize>> {
    let rules = merges
        .as_array()
        .ok_or("E_MODEL: actual visual tokenizer merges")?;
    let working=(rules.len()as u64).checked_mul(96).and_then(|v|v.checked_add(raw.len()as u64*24+8192))
        .ok_or("E_LIMIT: native literal tokenizer workspace")?;
    if raw.is_empty()||working>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact native label and tokenizer workspace".into());}
    let mut ids = raw.iter().map(|x| *x as usize + 8).collect::<Vec<_>>();
    let mut used = BTreeSet::new();
    for (i, pair) in rules.iter().enumerate() {
        b.charge(ids.len() as u64 * 3 + 16, 0)?;
        let a = extent(&pair[0], 263 + i)?;
        let d = extent(&pair[1], 263 + i)?;
        if a < 8 || d < 8 || pair.as_array().is_none_or(|v| v.len() != 2) || !used.insert((a, d)) {
            return Err("E_MODEL: unknown literal merge".into());
        }
        let (mut r, mut w) = (0, 0);
        while r < ids.len() {
            if ids[r] == a && ids.get(r + 1) == Some(&d) {
                ids[w] = 264 + i;
                r += 2;
            } else {
                ids[w] = ids[r];
                r += 1;
            }
            w += 1;
        }
        ids.truncate(w);
    }
    Ok(ids)
}
fn framed(mut ids:Vec<usize>,capacity:usize)->Result<Vec<usize>>{
    if ids.len().checked_add(2).is_none_or(|n|n>capacity){return Err("E_LIMIT: full visual label or brief required".into());}
    ids.insert(0,1);ids.push(2);ids.resize(capacity,0);Ok(ids)
}
fn encode(raw:&[u8],merges:&Value,capacity:usize,b:&mut Budget<'_>)->Result<Vec<usize>>{
    framed(literal_ids(raw,merges,b)?,capacity)
}

struct Row<'a> {
    parent: Option<usize>,
    value: &'a Value,
    identity: Option<&'a str>,
    label: Value,
    numbers: [f32; 16],
}

fn walk<'a>(
    v: &'a Value,
    parent: Option<usize>,
    path: &mut Vec<Value>,
    ordinal: usize,
    unit: &'a Value,
    frame: &'a Value,
    cap: usize,
    depth_limit:usize,
    structured:bool,
    precise_numeric:bool,
    out: &mut Vec<Row<'a>>,
) -> Result<()> {
    if path.len() > depth_limit || out.len() >= cap {
        return Err("E_LIMIT: complete native visual construction required".into());
    }
    let kind = match v {
        Value::Object(_) => 0,
        Value::Array(_) => 1,
        Value::Null => 2,
        Value::Bool(_) => 3,
        Value::Number(n) if n.is_i64() || n.is_u64() => 4,
        Value::Number(_) => 5,
        Value::String(_) => 6,
    };
    let inherit=|candidate:Option<&'a Value>,previous:&'a Value|->&'a Value{
        if structured{candidate.filter(|v|v.is_string()).unwrap_or(previous)}else{candidate.unwrap_or(previous)}
    };
    let unit=inherit(v.get("units").or_else(||v.get("unit")),unit);
    let frame=inherit(v.get("frame"),frame);
    if !structured&&[unit,frame].iter().any(|x|!x.is_null()&&x.as_str().is_none_or(|s|s.len()>128)){
        return Err("E_TYPE: visual units and frames require literal strings".into());
    }
    // A native frame may itself be a real object or array (camera, axes,
    // units or orientation). Production retains it as ordinary traversed
    // typed children instead of pretending it is a scalar inherited label.
    let mut numbers = [0.0f32; 16];
    numbers[kind] = 1.;
    if v.as_bool() == Some(true) {
        numbers[7] = 1.;
    }
    if let Some(value) = v.as_f64() {
        numbers[8] = if value > 0. {
            1.
        } else if value < 0. {
            -1.
        } else {
            0.
        };
        if value != 0. {
            numbers[9] = (libm::log(value.abs()) / 745.) as f32;
        }
    }
    if let Some(magnitude) = v.as_u64().or_else(|| v.as_i64().map(i64::unsigned_abs)) {
        for limb in 0..4 {
            numbers[10 + limb] = (((magnitude >> (16 * limb)) & 65535) as f64 / 65535.) as f32;
        }
    }else if precise_numeric&&kind==5{
        // The historical real-number lanes 10..13 were all zero.
        // Keep the existing sign/log representation unchanged. Actual
        // unit-interval geometry remains in its original coordinates;
        // smooth signed saturation, mantissa and binary scale retain
        // information across physical units and extreme finite ranges.
        let value=v.as_f64().filter(|z|z.is_finite()).ok_or("E_NUMERIC: exact finite native numerical source")?;
        let (mantissa,exponent)=libm::frexp(value);
        numbers[10]=value.clamp(-1.,1.)as f32;
        numbers[11]=(value/(1.+value.abs()))as f32;
        numbers[12]=mantissa as f32;
        numbers[13]=exponent as f32/1074.;
    }
    numbers[14] = (libm::log1p(ordinal as f64) / 64.) as f32;
    numbers[15] = (libm::log1p(path.len() as f64) / 64.) as f32;
    // Exact admitted numeric literal (including integer magnitudes that
    // cannot be represented in f32) travels with its actual field path.
    // This is the parsed source number, not a guessed semantic label.
    let text=if precise_numeric&&v.is_number(){json!(v.to_string())}else{json!(v.as_str())};
    let label = json!({"path":path,"kind":KINDS[kind],"text":text,"unit":unit,"frame":frame});
    let index = out.len();
    out.push(Row {
        parent,
        value: v,
        identity: v["id"].as_str(),
        label,
        numbers,
    });
    if let Some(m) = v.as_object() {
        let mut keys = m.keys().collect::<Vec<_>>();
        keys.sort();
        for (i, k) in keys.into_iter().enumerate() {
            if !structured&&k.len() > 128 {
                return Err("E_LIMIT: native field key".into());
            }
            path.push(json!(k));
            walk(&m[k], Some(index), path, i, unit, frame, cap, depth_limit,structured,precise_numeric,out)?;
            path.pop();
        }
    }
    if let Some(items) = v.as_array() {
        for (i, child) in items.iter().enumerate() {
            path.push(json!(i));
            walk(child, Some(index), path, i, unit, frame, cap, depth_limit,structured,precise_numeric,out)?;
            path.pop();
        }
    }
    Ok(())
}

fn encode_page(rows:&[Row<'_>],offset:usize,n:usize,capacity:usize,merges:&Value,b:&mut Budget<'_>)->Result<Value>{
    let empty = json!({"path":[],"kind":"null","text":null,"unit":null,"frame":null});
    let mut labels = Vec::with_capacity(n * capacity);
    let mut numbers = Vec::with_capacity(n * 16);
    let mut adjacency = Vec::with_capacity(n * n);
    let mut valid = Vec::with_capacity(n);
    for i in 0..n {
        let row = rows.get(offset+i);
        labels.extend(encode(
            &serde_json::to_vec(row.map_or(&empty, |r| &r.label))?,
            merges,
            capacity,
            b,
        )?);
        numbers.extend(row.map_or([0.; 16], |r| r.numbers));
        valid.push(i32::from(row.is_some()));
        let mut edges = Vec::with_capacity(n);
        for j in 0..n {
            let adjacent = i == j
                || row.zip(rows.get(offset+j)).is_some_and(|(l, r)| {
                    l.parent == Some(offset+j)
                        || r.parent == Some(offset+i)
                        || l.value.as_str().is_some_and(|s| Some(s) == r.identity)
                        || r.value.as_str().is_some_and(|s| Some(s) == l.identity)
                });
            edges.push(if adjacent { 1.0f32 } else { 0.0 });
        }
        let total: f32 = edges.iter().sum();
        adjacency.extend(edges.into_iter().map(|x| x / total));
    }
    let mut fields=json!({});
    fields["labels"] = json!({"dtype":"int32","shape":[1,n,capacity],"values":labels});
    fields["fields"] = json!({"dtype":"f32le","shape":[1,n,16],"values":numbers});
    fields["adjacency"] = json!({"dtype":"f32le","shape":[1,n,n],"values":adjacency});
    fields["valid"] = json!({"dtype":"f32le","shape":[1,n],"values":valid});
    Ok(fields)
}

pub(crate) fn typed(
    construction:&Value,profile:&Value,merges:&Value,fields:&mut Value,b:&mut Budget<'_>,
)->Result<()> {
    let n=extent(&profile["construction"]["nodes"],32)?;
    let capacity=extent(&profile["construction"]["label_tokens"],256)?;
    if construction.as_object().is_none_or(|m|m.is_empty()){return Err("E_TYPE: nonempty visual construction".into());}
    let mut rows=Vec::new();
    walk(construction,None,&mut Vec::new(),0,&Value::Null,&Value::Null,n,8,false,false,&mut rows)?;
    let page=encode_page(&rows,0,n,capacity,merges,b)?;
    for (name,value) in page.as_object().ok_or("E_TYPE: visual fields")?{fields[name]=value.clone();}
    Ok(())
}

/// Same exact learned typed-field projection for a compact actual E03 source
/// construction record. Unlike the historic private visual-study route its
/// extent comes from the signed full geometry architecture.
pub(crate) fn typed_geometry(construction:&Value,profile:&Value,merges:&Value,b:&mut Budget<'_>)->Result<Value>{
    let n=extent(&profile["nodes"],65536)?;
    let capacity=extent(&profile["label_tokens"],65536)?;
    let depth=extent(&profile["maximum_depth"],65536)?;
    let extent=(n as u64).checked_mul((n+capacity+17)as u64).and_then(|v|v.checked_mul(64))
        .ok_or("E_LIMIT: actual typed Geometry field lattice")?;
    if extent>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: actual Geometry typed construction".into());}
    let mut rows=Vec::new();
    walk(construction,None,&mut Vec::new(),0,&Value::Null,&Value::Null,n,depth,false,false,&mut rows)?;
    b.charge((n as u64).checked_mul((n+capacity+17)as u64).ok_or("E_LIMIT: geometry field projection work")?,0)?;
    encode_page(&rows,0,n,capacity,merges,b)
}

/// Production can bind an entire independently acquired scene larger than one
/// learned context. Keep absolute field paths and identities across pages;
/// the flow integrates the separate contexts at the same latent/time, not
/// by concatenating beyond its signed tensor capacity or dropping fields.
pub(crate) fn typed_pages(construction:&Value,profile:&Value,merges:&Value,b:&mut Budget<'_>,use_page:impl FnMut(Value,&mut Budget<'_>)->Result<()>)->Result<usize>{
    Ok(typed_pages_internal(construction,profile,merges,b,None,false,false,false,use_page)?.0)
}
/// A curriculum visit teaches one actual production page, without building
/// every page's numerical adjacency and padding or allocating all pages.
/// The visited page is selected from the complete literal segmentation by
/// an occurrence-specific ordinal; production still traverses every page.
pub(crate) fn typed_selected_page(construction:&Value,profile:&Value,merges:&Value,ordinal:u64,b:&mut Budget<'_>)->Result<(Value,usize,usize)>{
    let mut selected=None;
    let (count,_,_,_)=typed_pages_internal(construction,profile,merges,b,Some(ordinal),false,false,false,|page,_|{selected=Some(page);Ok(())})?;
    if count==0{return Err("E_INVARIANT: actual typed Artwork page count".into());}
    Ok((selected.ok_or("E_INVARIANT: actual typed Artwork selected page")?,(ordinal%count as u64)as usize,count))
}
pub(crate) const RELATIONAL_PAGES:&str="asterion.artwork-typed-relation-pages/1";
pub(crate) fn typed_relational_pages(construction:&Value,profile:&Value,merges:&Value,b:&mut Budget<'_>,use_page:impl FnMut(Value,&mut Budget<'_>)->Result<()>)->Result<(usize,usize)>{
    let (count,bridges,_,_)=typed_pages_internal(construction,profile,merges,b,None,true,false,false,use_page)?;Ok((count,bridges))
}
/// Same exact graph pages with internal source-path-only locality metadata.
pub(crate) fn typed_scoped_relational_pages(construction:&Value,profile:&Value,merges:&Value,b:&mut Budget<'_>,use_page:impl FnMut(Value,&mut Budget<'_>)->Result<()>)->Result<(usize,usize)>{
    let (count,bridges,_,_)=typed_pages_internal(construction,profile,merges,b,None,true,true,false,use_page)?;Ok((count,bridges))
}
pub(crate) fn typed_relational_selected_page(construction:&Value,profile:&Value,merges:&Value,ordinal:u64,b:&mut Budget<'_>)->Result<(Value,usize,usize,usize)>{
    let mut selected=None;
    let (count,bridges,_,_)=typed_pages_internal(construction,profile,merges,b,Some(ordinal),true,false,false,|page,_|{selected=Some(page);Ok(())})?;
    if count==0{return Err("E_INVARIANT: actual relational Artwork page count".into());}
    Ok((selected.ok_or("E_INVARIANT: actual relational Artwork selected page")?,(ordinal%count as u64)as usize,count,bridges))
}
/// Reserve actual geometry-directed curriculum visits for pages containing
/// source-bound reviewed bounds/relations; interleave ordinary complete page
/// visits so adding spatial supervision does not starve earlier fields.
pub(crate) fn typed_spatial_selected_page(construction:&Value,profile:&Value,merges:&Value,b:&mut Budget<'_>,ordinal:u64)->Result<(Value,usize,usize,usize,usize)>{
    let mut selected=None;
    let(count,bridges,index,spatial)=typed_pages_internal(construction,profile,merges,b,Some(ordinal),true,false,true,|page,_|{selected=Some(page);Ok(())})?;
    Ok((selected.ok_or("E_INVARIANT: actual spatial Artwork selected page")?,index,count,bridges,spatial))
}
/// Additional endpoint pages contain only exact original segments. Parent
/// links, exact identity references, and long-field continuation links that
/// cross the ordinary page boundary now coexist in the actual signed graph
/// input. No synthetic relationship or guessed semantic label is supplied.
fn subject_field(row:&Row<'_>)->Option<u64>{
    let path=row.label["path"].as_array()?;
    if path.first()?.as_str()!=Some("characters"){return None;}
    let index=path.get(1)?.as_u64()?;
    // The selected K01 source directly owns these fields. Relationship
    // objects are not appearance ownership and remain global.
    if path.len()==2||path.get(2)?.as_str().is_some_and(|p|matches!(p,"id"|"name"|"features"|"appearance"|"localReferenceAppearance"))&&
        !path.iter().skip(3).any(|p|p.as_str().is_some_and(|s|matches!(s,"relations"|"relationships"|"from"|"to"|"subject"|"target"))){
        Some(index)
    }else{None}
}
/// Each signed source segment remains once in an ordinary page. Split at
/// actual single-subject ownership boundaries, not at guessed semantic
/// labels; cross-scope relationship bridge pages are preserved separately.
fn subject_partition(rows:&[Row<'_>],segments:&[(usize,Vec<usize>)],n:usize,b:&mut Budget<'_>)->Result<(Vec<std::ops::Range<usize>>,Vec<usize>,u64)>{
    let bytes=(segments.len()as u64).checked_mul(40).ok_or("E_LIMIT: actual subject page partition")?;
    if bytes>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: actual subject page partition".into());}
    let mut ranges=Vec::new();let mut mapping=Vec::with_capacity(segments.len());let mut start=0usize;let mut previous=None;
    for (i,(row,_)) in segments.iter().enumerate(){
        b.charge(8,0)?;let owner=subject_field(&rows[*row]);
        if i>start&&(i-start>=n||owner!=previous){ranges.push(start..i);start=i;}
        mapping.push(ranges.len());previous=owner;
    }
    if start<segments.len(){ranges.push(start..segments.len());}Ok((ranges,mapping,bytes))
}
fn relation_pages(rows:&[Row<'_>],segments:&[(usize,Vec<usize>)],n:usize,partition:Option<&[usize]>,available:u64,b:&mut Budget<'_>)->Result<(Vec<Vec<usize>>,u64)>{
    if n<2{return Ok((Vec::new(),0));}
    let plan_base=(rows.len()as u64).checked_mul(128).ok_or("E_LIMIT: actual Artwork relationship index")?;
    if plan_base>available{return Err("E_RESOURCE_EXHAUSTED: actual Artwork relationship index".into());}
    let mut first=vec![None;rows.len()];let mut last=vec![None;rows.len()];let mut ids=BTreeMap::<&str,Vec<usize>>::new();
    for (i,row) in rows.iter().enumerate(){b.charge(8,0)?;if let Some(id)=row.identity{ids.entry(id).or_default().push(i);}}
    let mut edge_set=BTreeSet::<(usize,usize)>::new();
    let mut used=plan_base;
    let mut add=|a:usize,z:usize,b:&mut Budget<'_>|->Result<()>{
        b.charge(16,0)?;
        if partition.map_or(a/n,|p|p[a])!=partition.map_or(z/n,|p|p[z]){
            let edge=(a.min(z),a.max(z));
            if !edge_set.contains(&edge){used=used.checked_add(64).ok_or("E_LIMIT: actual Artwork bridge edge roster")?;
                if used>available{return Err("E_RESOURCE_EXHAUSTED: exact Artwork relationship edges".into());}
                edge_set.insert(edge);
            }
        }
        Ok(())
    };
    for (i,(r,_)) in segments.iter().enumerate(){
        b.check()?;if first[*r].is_none(){first[*r]=Some(i);}else if let Some(previous)=last[*r]{add(previous,i,b)?;}
        last[*r]=Some(i);
    }
    for (i,row) in rows.iter().enumerate(){
        b.check()?;
        let mut join=|j:usize,b:&mut Budget<'_>|->Result<()>{
            if let Some((a,z))=first[i].zip(first[j]){add(a,z,b)?;}
            if let Some((a,z))=last[i].zip(last[j]){add(a,z,b)?;}
            Ok(())
        };
        if let Some(parent)=row.parent{join(parent,b)?;}
        if let Some(matches)=row.value.as_str().and_then(|s|ids.get(s)).filter(|rows|rows.len()==1){join(matches[0],b)?;}
    }
    drop(add);
    let mut pages=Vec::<Vec<usize>>::new();let mut current=Vec::<usize>::new();let mut included=BTreeSet::new();
    for (a,z) in edge_set{
        b.charge(16,0)?;
        let additions=usize::from(!included.contains(&a))+usize::from(!included.contains(&z));
        if current.len().checked_add(additions).is_none_or(|v|v>n){
            pages.push(std::mem::take(&mut current));included.clear();
        }
        for index in [a,z]{if included.insert(index){
            used=used.checked_add(64).ok_or("E_LIMIT: actual Artwork bridge pages")?;
            if used>available{return Err("E_RESOURCE_EXHAUSTED: actual Artwork bridge page plan".into());}
            current.push(index);
        }}
    }
    if !current.is_empty(){pages.push(current);}
    // Conservative actual footprint includes temporary edge/index structures
    // as well as retained page storage; no fixed relation-count ceiling.
    Ok((pages,used))
}
fn typed_pages_internal(construction:&Value,profile:&Value,merges:&Value,b:&mut Budget<'_>,selected:Option<u64>,relations:bool,annotate_scope:bool,spatial_select:bool,mut use_page:impl FnMut(Value,&mut Budget<'_>)->Result<()>)->Result<(usize,usize,usize,usize)>{
    let n=extent(&profile["construction"]["nodes"],65536)?;
    let capacity=extent(&profile["construction"]["label_tokens"],65536)?;
    if capacity<3{return Err("E_MODEL: native Artwork label needs BOS, content and EOS".into());}
    if construction.as_object().is_none_or(|m|m.is_empty()){return Err("E_TYPE: nonempty visual construction".into());}
    let total=crate::native_program::value_bytes(construction,b.limits.memory_bytes,0)?;
    let live=total.checked_mul(8).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: typed Artwork source")?;
    let page=(n as u64).checked_mul((capacity as u64).checked_add(n as u64).and_then(|v|v.checked_add(18)).ok_or("E_LIMIT: native Artwork page shape")?)
        .and_then(|v|v.checked_mul(std::mem::size_of::<Value>()as u64+16)).ok_or("E_LIMIT: actual typed Artwork page storage")?;
    if live.checked_add(page).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: Artwork source and exact learned page".into())}
    b.charge(total.div_ceil(8)+1,0)?;
    let cap=usize::try_from((b.limits.memory_bytes-live-page)/8192)?;
    let mut rows=Vec::new();
    walk(construction,None,&mut Vec::new(),0,&Value::Null,&Value::Null,cap,b.limits.depth as usize,true,crate::owned_artwork_corpus::typed_observation::numeric_enabled(profile),&mut rows)?;
    // A long literal field is represented in consecutive token segments,
    // preserving every original token, its original field index and real
    // adjacency. Rows that fit use the exact legacy encoding. These pages
    // are not new semantic objects or truncated Character/Theme evidence.
    let actual_rows=rows.iter().try_fold(0u64,|sum,row|->Result<u64>{
        sum.checked_add(crate::native_program::value_bytes(&row.label,b.limits.memory_bytes,0)?)
            .and_then(|v|v.checked_add(512)).ok_or_else(||"E_LIMIT: exact Artwork typed row index".into())
    })?;
    let live=live.max(actual_rows.checked_add(total).ok_or("E_LIMIT: actual Artwork source and field labels")?);
    if live.checked_add(page).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual Artwork typed source and page".into());}
    let mut segments:Vec<(usize,Vec<usize>)>=Vec::new();
    let mut stored=0u64;
    for(index,row)in rows.iter().enumerate(){
        b.check()?;
        let ids=literal_ids(&serde_json::to_vec(&row.label)?,merges,b)?;
        for chunk in ids.chunks(capacity-2){
            stored=stored.checked_add(capacity as u64*8+128).ok_or("E_LIMIT: actual Artwork literal segments")?;
            if live.checked_add(page).and_then(|v|v.checked_add(stored)).is_none_or(|v|v>b.limits.memory_bytes){
                return Err("E_RESOURCE_EXHAUSTED: exact complete Artwork label segments".into());
            }
            segments.push((index,framed(chunk.to_vec(),capacity)?));
        }
    }
    let empty=json!({"path":[],"kind":"null","text":null,"unit":null,"frame":null});
    let empty_ids=literal_ids(&serde_json::to_vec(&empty)?,merges,b)?;
    let padding=if empty_ids.len()+2<=capacity{framed(empty_ids,capacity)?}else{vec![0;capacity]};
    let remaining=b.limits.memory_bytes.saturating_sub(live+stored);
    let subject_course=relations&&crate::owned_artwork_corpus::typed_observation::subject_enabled(profile);
    let partition=if subject_course{Some(b.with_memory_cap(remaining.saturating_sub(page),|b|subject_partition(&rows,&segments,n,b))?)}else{None};
    let partition_bytes=partition.as_ref().map_or(0,|v|v.2);
    let remaining=remaining.checked_sub(partition_bytes).ok_or("E_RESOURCE_EXHAUSTED: exact Artwork subject partition")?;
    let (bridges,bridge_bytes)=if relations{relation_pages(&rows,&segments,n,partition.as_ref().map(|v|v.1.as_slice()),remaining.saturating_sub(page),b)?}else{(Vec::new(),0)};
    let base=partition.as_ref().map_or(segments.len().div_ceil(n),|v|v.0.len());
    let base_range=|i:usize|partition.as_ref().map_or_else(||i*n..((i+1)*n).min(segments.len()),|p|p.0[i].clone());
    let count=base.checked_add(bridges.len()).ok_or("E_LIMIT: actual Artwork production pages")?;
    if count==0{return Err("E_INVARIANT: empty typed Artwork segmentation".into());}
    let mut targets=Vec::new();
    let target_bytes=if spatial_select{
        let bytes=(count as u64).checked_mul(std::mem::size_of::<usize>()as u64).ok_or("E_LIMIT: actual spatial Artwork page roster")?;
        if bytes.checked_add(page).is_none_or(|v|v>remaining.saturating_sub(bridge_bytes)){return Err("E_RESOURCE_EXHAUSTED: exact spatial Artwork page roster".into());}
        targets.try_reserve_exact(count)?;
        let is_spatial=|segment:usize|{
            let path=&rows[segments[segment].0].label["path"];
            path[0]=="scene"&&matches!(path[1].as_str(),Some("artworkObservation"|"reviewedLocalApertures"))&&matches!(path[2].as_str(),Some("regions"|"relations"))
        };
        for i in 0..count{
            b.charge(n as u64+1,0)?;
            let observed=if i<base{base_range(i).any(|index|is_spatial(index))}
                else{bridges[i-base].iter().copied().any(|index|is_spatial(index))};
            if observed{targets.push(i);}
        }
        bytes
    }else{0};
    let (begin,end)=if let Some(ordinal)=selected{
        let start=if targets.is_empty(){(ordinal%count as u64)as usize}
            else if ordinal&1==1{targets[((ordinal>>1)%targets.len()as u64)as usize]}
            else{((ordinal>>1)%count as u64)as usize};
        (start,start+1)
    }else{(0,count)};
    b.with_memory_cap(remaining.saturating_sub(bridge_bytes).saturating_sub(target_bytes),|b|{
        for page_index in begin..end{
            let range=if page_index<base{Some(base_range(page_index))}else{None};
            let segment_at=|i:usize|->Option<&(usize,Vec<usize>)>{
                if let Some(range)=&range{if i<range.len(){segments.get(range.start+i)}else{None}}
                else{bridges[page_index-base].get(i).and_then(|index|segments.get(*index))}
            };
            b.check()?;
            b.charge((n as u64).checked_mul(n as u64+capacity as u64+32).ok_or("E_LIMIT: actual Artwork typed page work")?,0)?;
            let mut labels=Vec::with_capacity(n*capacity);let mut numbers=Vec::with_capacity(n*16);
            let mut adjacency=Vec::with_capacity(n*n);let mut valid=Vec::with_capacity(n);
            for i in 0..n{
                let segment=segment_at(i);let row=segment.map(|(index,_)|&rows[*index]);
                labels.extend_from_slice(segment.map_or(padding.as_slice(),|(_,tokens)|tokens.as_slice()));
                numbers.extend(row.map_or([0.;16],|r|r.numbers));valid.push(i32::from(segment.is_some()));
                let mut edges=Vec::with_capacity(n);
                for j in 0..n{
                    let other=segment_at(j);
                    let adjacent=i==j||segment.zip(other).is_some_and(|((l,_),(r,_))|{
                        let (left,right)=(&rows[*l],&rows[*r]);
                        l==r||left.parent==Some(*r)||right.parent==Some(*l)||
                            left.value.as_str().is_some_and(|v|Some(v)==right.identity)||
                            right.value.as_str().is_some_and(|v|Some(v)==left.identity)
                    });
                    edges.push(if adjacent{1.0f32}else{0.});
                }
                let total:f32=edges.iter().sum();adjacency.extend(edges.into_iter().map(|x|x/total));
            }
            let mut fields=json!({"labels":{"dtype":"int32","shape":[1,n,capacity],"values":labels},
                "fields":{"dtype":"f32le","shape":[1,n,16],"values":numbers},
                "adjacency":{"dtype":"f32le","shape":[1,n,n],"values":adjacency},
                "valid":{"dtype":"f32le","shape":[1,n],"values":valid}});
            if annotate_scope{
                let mut single=None;let mut complete=true;
                for i in 0..n{
                    let Some((index,_))=segment_at(i)else{continue};
                    let path=&rows[*index].label["path"];
                    let subject=if path[0]=="characters"&&matches!(path[2].as_str(),Some("appearance"|"localReferenceAppearance")){path[1].as_u64()}else{None};
                    let Some(subject)=subject else{complete=false;break;};
                    if single.is_some_and(|v|v!=subject){complete=false;break;}
                    single=Some(subject);
                }
                if complete{if let Some(subject)=single{fields["appearanceSubjectIndex"]=json!(subject);}}
                if subject_course{
                    let mut one=None;let mut complete=true;
                    for i in 0..n{
                        let Some((index,_))=segment_at(i)else{continue};
                        let Some(subject)=subject_field(&rows[*index])else{complete=false;break;};
                        if one.is_some_and(|old|old!=subject){complete=false;break;}one=Some(subject);
                    }
                    // A bridge spanning Character and scene geometry or
                    // two independent subjects stays GLOBAL. It must not
                    // be erased by a local identity mask.
                    if complete{if let Some(subject)=one{fields["subjectScopeIndex"]=json!(subject);}}
                }
            }
            use_page(fields,b)?;
        }
        Ok((count,bridges.len(),begin,targets.len()))
    })
}

pub(super) fn project(
    request: &Value,
    role: &str,
    sample: &mut Value,
    grid: [usize; 4],
    b: &mut Budget<'_>,
) -> Result<()> {
    let source = &request["proposal"]["architecture"]["source"];
    let profile = &source["imageProfile"];
    let assets = &source["ownedAssets"];
    let Some(raw) = assets.get("initialImageSupervision") else {
        if profile.get("flowProjection").is_some() {
            return Err("E_EVIDENCE: original visual supervision required".into());
        }
        return Ok(());
    };
    let text = raw
        .as_str()
        .filter(|s| s.len() <= 16384)
        .ok_or("E_LIMIT: bounded visual annotation")?;
    if profile.get("flowProjection").is_none() || b.limits.memory_bytes < 4 << 20 {
        return Err("E_LIMIT: supervised codec allocation".into());
    }
    b.charge(text.len() as u64 * 16 + 1, 0)?;
    let note = parse(text.as_bytes(), b)?;
    exact(
        &note,
        &[
            "schema",
            "profile",
            "source",
            "target",
            "fit",
            "teaching",
            "brief",
            "construction",
            "coverage",
        ],
    )?;
    if note["schema"] != SCHEMA || note["profile"] != request["profile"] {
        return Err("E_EVIDENCE: wrong visual annotation profile".into());
    }
    let direct = if request["profile"] == "E01" {
        "analytic-drawing"
    } else {
        "radiometric-construction"
    };
    let teaching = &note["teaching"];
    if direct == "analytic-drawing" {
        exact(teaching, &[direct])?;
    } else {
        exact(teaching, &[direct, "radiometric-inverse"])?;
    }
    let before = operative::field(&note, "source")?;
    let after = operative::field(&note, "target")?;
    let fit = note["fit"]
        .as_array()
        .ok_or("E_EVIDENCE: ordered fit set")?;
    let mut images = BTreeSet::from([before, after]);
    if before == after
        || (request["profile"] == "E01" && !fit.is_empty())
        || (request["profile"] == "E02"
            && (fit.len() < 2
                || fit.len() > extent(&profile["inverse"]["maximumViews"], 16)?
                || fit[0] != after))
    {
        return Err("E_EVIDENCE: expected a distinct edit pair and ordered fit originals".into());
    }
    for id in fit.iter().skip(1) {
        if !images.insert(id.as_str().ok_or("E_TYPE: fit original")?) {
            return Err("E_EVIDENCE: duplicate fit".into());
        }
    }
    let catalog = assets["initialImages"]
        .as_object()
        .ok_or("E_EVIDENCE: image catalogue")?;
    if images != catalog.keys().map(String::as_str).collect() {
        return Err("E_EVIDENCE: visual roster mismatch".into());
    }
    let id = format!("{:x}", Sha256::digest(text.as_bytes()));
    let mut allowed = images;
    if !allowed.insert(&id) {
        return Err("E_EVIDENCE: reused supervision".into());
    }
    for doc in teaching
        .as_object()
        .ok_or("E_TYPE: teaching documents")?
        .values()
    {
        if !allowed.insert(doc.as_str().ok_or("E_TYPE: teaching document")?) {
            return Err("E_EVIDENCE: reused visual teaching document".into());
        }
    }
    let approved = request["authority"]["originals"]
        .as_array()
        .ok_or("E_PERMISSION: visual originals")?;
    if approved.len() != allowed.len()
        || !approved
            .iter()
            .all(|s| s.as_str().is_some_and(|k| allowed.contains(k)))
    {
        return Err("E_PERMISSION: supervision outside signed acquisition".into());
    }
    let mut roots = vec![id.as_str()];
    let originals = &sample["imageOriginals"];
    let before_ok = originals["source"]["sha256"] == before;
    let after_ok = originals["media"]["sha256"] == after;
    let direct_or_inverse = teaching.get(role).is_some();
    let ok = match role {
        "codec" | "image-flow" | "realistic-image-flow" | "radiometric-construction" => {
            roots.push(after);
            after_ok
        }
        "analytic-drawing" => true,
        "native-conditioning" => {
            roots.extend([before, after]);
            before_ok && after_ok
        }
        "edit-localization" => {
            roots.extend([before, after]);
            originals["image"]["sha256"] == before
        }
        "radiometric-inverse" => {
            let pins = sample["fitOriginals"]
                .as_array()
                .ok_or("E_EVIDENCE: ordered fit")?;
            for d in fit {
                roots.push(d.as_str().ok_or("E_TYPE: fit original")?);
            }
            pins.len() >= fit.len()
                && pins.iter().zip(fit).all(|(p, d)| &p["sha256"] == d)
                && pins[fit.len()..].iter().all(Value::is_null)
        }
        _ => false,
    };
    if direct_or_inverse {
        roots.push(operative::field(teaching, role)?);
        exact(&sample["fields"], &["tokens", "targets"])?;
    } else {
        exact(&sample["fields"], &[])?;
    }
    roots.sort();
    if !ok || sample["evidence"] != json!(roots) {
        return Err("E_EVIDENCE: ordered visual originals or annotation binding changed".into());
    }
    let [_, c, h, w] = grid;
    let coverage = operative::field(&note, "coverage")?.as_bytes();
    if coverage.len() != h * w
        || !coverage.contains(&b'E')
        || !coverage.contains(&b'P')
        || !coverage.iter().all(|v| matches!(v, b'E' | b'P' | b'?'))
    {
        return Err("E_EVIDENCE: explicit editable, protected or unknown coverage required".into());
    }
    if role == "codec" {
        return Ok(());
    }
    let fields = &mut sample["fields"];
    let merges = &assets["tokenizer"]["merges"];
    let capacity = extent(&profile["context_capacity"], 512)?;
    let brief = operative::field(&note, "brief")?;
    if brief.trim().is_empty() || brief.chars().any(char::is_control) {
        return Err("E_EVIDENCE: visual brief".into());
    }
    let labels = encode(brief.as_bytes(), merges, capacity, b)?;
    fields["brief_tokens"] = json!({"dtype":"int32","shape":[1,capacity],"values":labels});
    if role == "native-conditioning" {
        typed(&note["construction"], profile, merges, fields, b)?;
        let protected = coverage
            .iter()
            .cycle()
            .take(c * h * w)
            .map(|v| i32::from(*v == b'P'))
            .collect::<Vec<_>>();
        fields["protected"] = json!({"dtype":"f32le","shape":grid,"values":protected});
    }
    if role == "edit-localization" {
        let editable = coverage
            .iter()
            .map(|v| i32::from(*v == b'E'))
            .collect::<Vec<_>>();
        let valid = coverage
            .iter()
            .map(|v| i32::from(*v != b'?'))
            .collect::<Vec<_>>();
        fields["editable"] = json!({"dtype":"f32le","shape":[1,1,h,w],"values":editable});
        fields["editable_valid"] = json!({"dtype":"f32le","shape":[1,1,h,w],"values":valid});
    }
    let bytes = crate::native_program::value_bytes(fields, b.limits.memory_bytes, 0)?;
    b.limits.memory_bytes = b
        .limits
        .memory_bytes
        .checked_sub(bytes)
        .ok_or("E_LIMIT: typed visual observation")?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn signed_finite_numeric_fields_keep_exact_units_and_real_geometry_strength()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source=json!({"scene":{"artworkObservation":{"regions":[{"id":"A","bounds":[0.2,0.25,0.5,0.75]}]}},"calibration":{
            "unit":"m","small":1e-300,"large":1e300,"negative":-0.25,"exactInteger":u64::MAX}});
        let mut legacy=Vec::new();let mut precise=Vec::new();
        walk(&source,None,&mut Vec::new(),0,&Value::Null,&Value::Null,4096,128,true,false,&mut legacy)?;
        walk(&source,None,&mut Vec::new(),0,&Value::Null,&Value::Null,4096,128,true,true,&mut precise)?;
        assert_eq!(legacy.len(),precise.len());
        for (old,new) in legacy.iter().zip(&precise){
            assert_eq!(&old.numbers[..10],&new.numbers[..10]);assert_eq!(&old.numbers[14..],&new.numbers[14..]);
            if new.value.is_number(){
                assert_eq!(new.label["path"],old.label["path"]);assert_eq!(new.label["unit"],old.label["unit"]);
                assert_eq!(new.label["text"],new.value.to_string());
                if new.value.as_i64().is_some()||new.value.as_u64().is_some(){assert_eq!(new.numbers,old.numbers);}
                else{assert_eq!(&old.numbers[10..14],&[0.;4]);assert!(new.numbers.iter().all(|v|v.is_finite()));}
            }else{assert_eq!(new.label,old.label);assert_eq!(new.numbers,old.numbers);}
        }
        let a=precise.iter().find(|row|row.value.as_f64()==Some(0.2)).unwrap();
        let z=precise.iter().find(|row|row.value.as_f64()==Some(0.25)).unwrap();
        assert!((z.numbers[10]-a.numbers[10]-0.05).abs()<1e-6);
        assert!((z.numbers[9]-a.numbers[9]).abs()<0.001);
        let mut profile=json!({"construction":{"nodes":4,"label_tokens":256}});
        profile["corpusFlowProjection"]["selfSupervision"]["preciseNumericFields"]=json!(crate::owned_artwork_corpus::typed_observation::NUMERIC_POLICY);
        let mut serving=Vec::new();let (total,bridges)=typed_scoped_relational_pages(&source,&profile,&json!([]),&mut b,|mut x,_|{
            x.as_object_mut().unwrap().remove("appearanceSubjectIndex");serving.push(x);Ok(())})?;
        for ordinal in [0u64,1,2,3,total as u64+1]{
            let(page,index,count,actual_bridges,spatial)=typed_spatial_selected_page(&source,&profile,&json!([]),&mut b,ordinal)?;
            assert_eq!((count,actual_bridges),(total,bridges));assert!(spatial>0);assert_eq!(page,serving[index]);
        }
        Ok(())
    }
    #[test]
    fn subject_partition_keeps_exact_identity_segments_and_cross_subject_relationships()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let actual=json!({"characters":[{"id":"A","appearance":{"hair":"white","eyes":"green"}},{"id":"B","appearance":{"hair":"blue","eyes":"red"}}],
            "scene":{"artworkObservation":{"regions":[{"id":"rA","characterIdentity":"A","bounds":[0.,0.,0.4,1.]},{"id":"rB","characterIdentity":"B","bounds":[0.6,0.,1.,1.]}],
                "relations":[{"kind":"left","from":"rA","to":"rB"}]}}});
        let mut profile=json!({"construction":{"nodes":4,"label_tokens":256}});
        profile["corpusFlowProjection"]["selfSupervision"]["subjectPartitionFields"]=json!(crate::owned_artwork_corpus::typed_observation::SUBJECT_POLICY);
        let mut pages=Vec::new();let (count,bridges)=typed_scoped_relational_pages(&actual,&profile,&json!([]),&mut b,|page,_|{pages.push(page);Ok(())})?;
        let mut subjects=BTreeSet::new();let mut cross=false;
        for (i,page) in pages.iter().enumerate(){
            if let Some(subject)=page["subjectScopeIndex"].as_u64(){subjects.insert(subject);}
            if i>=count-bridges&&page.get("subjectScopeIndex").is_none(){
                let mut ids=Vec::new();
                for row in page["labels"]["values"].as_array().unwrap().chunks_exact(256){
                    let bytes=row.iter().skip(1).map(|v|v.as_u64().unwrap()).take_while(|v|*v>=8).map(|v|(v-8)as u8).collect::<Vec<_>>();
                    if let Ok(label)=serde_json::from_slice::<Value>(&bytes){ids.push(label);}
                }
                cross|=ids.iter().any(|r|r["path"][0]=="characters")&&ids.iter().any(|r|r["path"][0]=="scene");
            }
        }
        assert_eq!(subjects,BTreeSet::from([0,1]));assert!(cross&&bridges>0);
        for ordinal in [0u64,1,2,3,count as u64+1]{
            let(page,index,actual_count,actual_bridges,_)=typed_spatial_selected_page(&actual,&profile,&json!([]),&mut b,ordinal)?;
            let mut serving=pages[index].clone();serving.as_object_mut().unwrap().remove("appearanceSubjectIndex");serving.as_object_mut().unwrap().remove("subjectScopeIndex");
            assert_eq!((actual_count,actual_bridges),(count,bridges));assert_eq!(page,serving);
        }
        Ok(())
    }
    #[test]
    fn relational_pages_restore_exact_cross_page_identity_adjacency_and_preserve_legacy_pages()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source=json!({"a":{"id":"actor-A","kind":"person"},"z":{"relation":"on","subject":"actor-A"}});
        let profile=json!({"construction":{"nodes":2,"label_tokens":256}});
        let mut old=Vec::new();let base=typed_pages(&source,&profile,&json!([]),&mut b,|page,_|{old.push(page);Ok(())})?;
        let mut actual=Vec::new();let(count,bridges)=typed_relational_pages(&source,&profile,&json!([]),&mut b,|page,_|{actual.push(page);Ok(())})?;
        assert!(bridges>0);assert_eq!(count,base+bridges);assert_eq!(&actual[..base],old.as_slice());
        let path=|page:&Value,i:usize|->Result<Value>{
            let values=page["labels"]["values"].as_array().ok_or("actual label values")?;
            let octets=values[i*256+1..(i+1)*256].iter().map(|v|v.as_u64().unwrap()).take_while(|v|*v>=8).map(|v|(v-8)as u8).collect::<Vec<_>>();
            Ok(serde_json::from_slice(&octets)?)
        };
        let mut witnessed=false;
        for page in &actual[base..]{
            let a=path(page,0)?;let z=path(page,1)?;
            let endpoint=|x:&Value,y:&Value|x["path"]==json!(["a"])&&y["path"]==json!(["z","subject"])&&y["text"]=="actor-A";
            if endpoint(&a,&z)||endpoint(&z,&a){
                assert_eq!(page["adjacency"]["values"],json!([0.5,0.5,0.5,0.5]));witnessed=true;
            }
        }
        assert!(witnessed);
        for ordinal in [base,count-1,count+1]{
            let(page,index,selected_count,selected_bridges)=typed_relational_selected_page(&source,&profile,&json!([]),ordinal as u64,&mut b)?;
            assert_eq!((selected_count,selected_bridges,index),(count,bridges,ordinal%count));
            assert_eq!(page,actual[index]);
        }
        Ok(())
    }
    #[test]
    fn actual_local_appearance_page_annotations_do_not_change_graph_tensors()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source=json!({"characters":[{"id":"A","appearance":{"eyes":"blue","hair":"long","material":"silk","value":"fine"}},{"id":"B","appearance":{"eyes":"brown","hair":"short"}}],"scene":{"subject":"A"}});
        let profile=json!({"construction":{"nodes":2,"label_tokens":256}});
        let mut ordinary=Vec::new();typed_relational_pages(&source,&profile,&json!([]),&mut b,|page,_|{ordinary.push(page);Ok(())})?;
        let mut annotated=Vec::new();let mut scopes=Vec::new();
        typed_scoped_relational_pages(&source,&profile,&json!([]),&mut b,|mut page,_|{
            if let Some(scope)=page.as_object_mut().unwrap().remove("appearanceSubjectIndex"){scopes.push(scope);}
            annotated.push(page);Ok(())
        })?;
        assert_eq!(annotated,ordinary);assert!(scopes.iter().any(|v|*v==0));
        Ok(())
    }
    #[test]
    fn actual_spatial_curriculum_visits_exact_production_pages_containing_reviewed_bounds()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let source=json!({"characters":[{"id":"A"},{"id":"B"}],"scene":{"artworkObservation":{"regions":[{"id":"rA","characterIdentity":"A","bounds":[0.,0.,0.25,0.5]},{"id":"rB","characterIdentity":"B","bounds":[0.75,0.,1.,0.5]}],
            "relations":[{"kind":"left","from":"rA","to":"rB","minimum":0.75}]}}});
        let profile=json!({"construction":{"nodes":2,"label_tokens":256}});
        let mut ordinary=Vec::new();let (total,bridges)=typed_relational_pages(&source,&profile,&json!([]),&mut b,|page,_|{ordinary.push(page);Ok(())})?;
        let (selected,index,count,actual_bridges,spatial)=typed_spatial_selected_page(&source,&profile,&json!([]),&mut b,1)?;
        assert!(spatial>0&&spatial<total);assert_eq!((count,actual_bridges),(total,bridges));assert_eq!(selected,ordinary[index]);
        let labels=selected["labels"]["values"].as_array().unwrap();let mut witnessed=false;
        for row in labels.chunks_exact(256){
            let bytes=row.iter().skip(1).map(|v|v.as_u64().unwrap()).take_while(|v|*v>=8).map(|v|(v-8)as u8).collect::<Vec<_>>();
            if let Ok(label)=serde_json::from_slice::<Value>(&bytes){let path=&label["path"];witnessed|=path[0]=="scene"&&path[1]=="artworkObservation"&&matches!(path[2].as_str(),Some("regions"|"relations"));}
        }
        assert!(witnessed);Ok(())
    }
    fn sample() -> (Value, Value) {
        let before = "1".repeat(64);
        let after = "2".repeat(64);
        let answer = "3".repeat(64);
        let note = json!({"schema":SCHEMA,"profile":"E01","source":before,"target":after,"fit":[],
            "teaching":{"analytic-drawing":answer},"brief":"é","coverage":"PE?P",
            "construction":{"id":"a","ref":"a","x":-65537}});
        let text = serde_json::to_string(&note).unwrap();
        let id = format!("{:x}", Sha256::digest(text.as_bytes()));
        let mut roots = vec![before.clone(), after.clone(), id.clone()];
        roots.sort();
        let request = json!({"profile":"E01","authority":{"originals":[before,after,answer,id]},"proposal":{"architecture":{"source":{
            "ownedAssets":{"initialImageSupervision":text,"initialImages":{(before.clone()):"png",(after.clone()):"png"},"tokenizer":{"merges":[]}},
            "imageProfile":{"flowProjection":"asterion.initial-owned-codec-flow/1","context_capacity":8,"construction":{"nodes":5,"label_tokens":128}}
        }}}});
        let row = json!({"fields":{},"evidence":roots,"imageOriginals":{"source":{"sha256":before},"media":{"sha256":after}}});
        (request, row)
    }

    #[test]
    fn native_field_types_links_masks_and_bytes_retain_exact_support() -> Result<()> {
        let c = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &c);
        let (request, mut row) = sample();
        let mut edit = row.clone();
        edit["imageOriginals"] = json!({"image":row["imageOriginals"]["source"]});
        project(
            &request,
            "native-conditioning",
            &mut row,
            [1, 3, 2, 2],
            &mut b,
        )?;
        let fields = &row["fields"];
        assert_eq!(
            fields["brief_tokens"]["values"],
            json!([1, 203, 177, 2, 0, 0, 0, 0])
        );
        assert_eq!(fields["valid"]["values"], json!([1, 1, 1, 1, 0]));
        assert_eq!(
            fields["protected"]["values"],
            json!([1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1])
        );
        let values = &fields["fields"]["values"];
        assert_eq!(values[3 * 16 + 4], 1.0);
        assert_eq!(values[3 * 16 + 8], -1.0);
        for i in [10, 11] {
            assert_eq!(values[3 * 16 + i].as_f64().unwrap() as f32, 1. / 65535.);
        }
        assert_eq!(fields["adjacency"]["values"][24], 1.0);
        let labels = &fields["labels"]["values"];
        assert_eq!(labels[4 * 128], 1);
        let expected = br#"{"frame":null,"kind":"null","path":[],"text":null,"unit":null}"#;
        for (i, ch) in expected.iter().enumerate() {
            assert_eq!(labels[4 * 128 + i + 1], *ch as u64 + 8);
        }
        assert_eq!(labels[4 * 128 + expected.len() + 1], 2);
        project(
            &request,
            "edit-localization",
            &mut edit,
            [1, 3, 2, 2],
            &mut b,
        )?;
        assert_eq!(edit["fields"]["editable"]["values"], json!([0, 1, 0, 0]));
        assert_eq!(
            edit["fields"]["editable_valid"]["values"],
            json!([1, 1, 0, 1])
        );
        Ok(())
    }

    #[test]
    fn refuse_replaced_annotation_reassigned_evidence_and_precomputed_inputs() {
        let c = AtomicBool::new(false);
        let mut b = Budget::new(operative::Limits::default(), &c);
        let (request, row) = sample();
        let reject = |req: &Value, mut page: Value, b: &mut Budget<'_>| {
            assert!(project(req, "native-conditioning", &mut page, [1, 3, 2, 2], b).is_err())
        };
        let mut swapped = row.clone();
        swapped["imageOriginals"]["source"] = row["imageOriginals"]["media"].clone();
        reject(&request, swapped, &mut b);
        for key in [
            "state",
            "noise",
            "time",
            "target_velocity",
            "labels",
            "protected",
            "brief_tokens",
        ] {
            let mut injected = row.clone();
            injected["fields"][key] = json!({});
            reject(&request, injected, &mut b);
        }
        let mut changed = request.clone();
        let note = &mut changed["proposal"]["architecture"]["source"]["ownedAssets"]
            ["initialImageSupervision"];
        *note = json!(note.as_str().unwrap().replace("PE?P", "PEPP"));
        reject(&changed, row.clone(), &mut b);
        let mut unselected = request;
        unselected["authority"]["originals"][3] = json!("0".repeat(64));
        reject(&unselected, row, &mut b);
    }
}

#[cfg(test)]
mod e01_paged_construction_fixtures {
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn e01_paged_typed_context_covers_every_signed_field_without_truncating() -> Result<()> {
        let stop=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&stop);
        let source=json!({"subjects":[{"id":"a","pose":1},{"id":"b","pose":2}],"light":0.6});
        let profile=json!({"construction":{"nodes":3,"label_tokens":256}});
        let mut rows=0;let mut pages=0;
        let count=typed_pages(&source,&profile,&json!([]),&mut b,|value,_|{
            assert_eq!(value["fields"]["shape"],json!([1,3,16]));
            rows+=value["valid"]["values"].as_array().unwrap().iter().filter(|v|**v==json!(1)).count();
            pages+=1;Ok(())
        })?;
        // Root, light, subjects array, two objects and their four leaves.
        assert_eq!(rows,9);
        assert_eq!(count,pages);
        assert_eq!(count,3);
        Ok(())
    }
}

#[cfg(test)]
#[test]
fn production_long_typed_label_retains_complete_source_tokens_across_pages()->Result<()>{
    let stop=std::sync::atomic::AtomicBool::new(false);
    let mut limits=operative::Limits::default();limits.work=64_000_000;
    let mut b=Budget::new(limits,&stop);
    let mut nested=json!({"literal":"actual long source label ".repeat(24),"frame":{"origin":[0,1,2],"units":"pixel"}});
    for _ in 0..10{nested=json!({"child":nested});}
    let mut rows=Vec::new();
    walk(&nested,None,&mut Vec::new(),0,&Value::Null,&Value::Null,4096,128,true,false,&mut rows)?;
    let expected=rows.iter().flat_map(|r|serde_json::to_vec(&r.label).unwrap()).map(|v|v as u64+8).collect::<Vec<_>>();
    let mut observed=Vec::new();
    let pages=typed_pages(&nested,&json!({"construction":{"nodes":3,"label_tokens":32}}),&json!([]),&mut b,|page,_|{
        let labels=page["labels"]["values"].as_array().unwrap();let valid=page["valid"]["values"].as_array().unwrap();
        for row in 0..3{if valid[row].as_f64()==Some(1.){observed.extend(labels[row*32..row*32+32].iter().filter_map(|v|v.as_u64().filter(|n|*n>=8)));}}
        Ok(())
    })?;
    assert!(pages>1);assert_eq!(observed,expected);Ok(())
}

#[cfg(test)]
#[test]
fn selected_typed_curriculum_page_is_exact_production_page()->Result<()>{
    let stop=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&stop);
    let source=json!({"characters":[{"id":"actual observed subject"}],"scene":{"tags":["actual source tag"]},"operation":"same original refinement"});
    let profile=json!({"construction":{"nodes":3,"label_tokens":48}});let mut pages=Vec::new();
    let count=typed_pages(&source,&profile,&json!([]),&mut b,|page,_|{pages.push(page);Ok(())})?;
    assert!(count>2);for ordinal in [0u64,1,count as u64-1,count as u64+1]{let(page,index,actual)=typed_selected_page(&source,&profile,&json!([]),ordinal,&mut b)?;
        assert_eq!(actual,count);assert_eq!(page,pages[index]);assert_eq!(index,(ordinal%count as u64)as usize);}
    Ok(())
}
