//! Conventional stereo labels are opaque extras to other tools. Only restore
//! them as editable roles when they still refer to the exact active triangles
//! from the package's scoped export. This digest is binding, not authority.
use super::{Budget,Digest,Result,Sha256,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

pub(crate) const NAME:&str="asterionStereoObservedRegions";
const SCHEMA:&str="asterion.stereo-observed-face-labels/1";
fn integer(v:&Value)->Option<usize>{usize::try_from(v.as_u64()?).ok()}
fn primitive(document:&Value)->Option<(usize,&Value)>{
    let scene=integer(&document["scene"]).unwrap_or(0);
    let active=document["scenes"][scene]["nodes"].as_array().filter(|v|v.len()==1)?;
    let node=&document["nodes"][integer(&active[0])?];
    if node["children"].as_array().is_some_and(|v|!v.is_empty())||
        !node["skin"].is_null()||!node["matrix"].is_null()||!node["rotation"].is_null()||
        !node["scale"].is_null()||!node["translation"].is_null(){
        return None;
    }
    let mesh=integer(&node["mesh"])?;
    let rows=document["meshes"][mesh]["primitives"].as_array().filter(|v|v.len()==1)?;
    if rows[0]["mode"].as_u64().unwrap_or(4)!=4||!rows[0]["targets"].is_null(){return None;}
    Some((mesh,&rows[0]))
}
fn bytes<'a>(document:&Value,binary:&'a [u8],slot:&Value,kind:u64,dimension:&str,width:usize)->Option<(&'a [u8],usize)>{
    let accessor=&document["accessors"][integer(slot)?];
    let view=&document["bufferViews"][integer(&accessor["bufferView"])?];
    if accessor["componentType"]!=kind||accessor["type"]!=dimension||!accessor["sparse"].is_null()||
        accessor["normalized"]==true||view["buffer"]!=0||!view["byteStride"].is_null(){
        return None;
    }
    let count=integer(&accessor["count"])?;
    let begin=integer(&view["byteOffset"]).unwrap_or(0);
    let len=integer(&view["byteLength"])?;
    let offset=integer(&accessor["byteOffset"]).unwrap_or(0);
    let end=offset.checked_add(count.checked_mul(width)?)?;
    if end>len{return None;}
    Some((binary.get(begin.checked_add(offset)?..begin.checked_add(end)?)?,count))
}
fn labels(scope:&Value,count:usize)->Option<&Vec<Value>>{
    if scope["schema"]!=SCHEMA||scope["taxonomyAuthority"]!=false||
        scope["component"].as_str().is_none_or(str::is_empty)||
        scope["sourceSha256"].as_array().is_none_or(|v|v.len()!=2||v.iter().any(|id|
            id.as_str().is_none_or(|s|s.len()!=64||!s.bytes().all(|v|v.is_ascii_hexdigit())))){
        return None;
    }
    scope["faceLabels"].as_array().filter(|v|v.len()==count)
}
fn start(vertices:usize,indices:usize)->Sha256{
    let mut sha=Sha256::new();
    sha.update(b"ASTERION-original-observed-face-labels-f32-u32/1\0");
    sha.update((vertices as u64).to_le_bytes());sha.update((indices as u64).to_le_bytes());
    sha
}
fn finish(mut sha:Sha256,scope:&Value,values:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Option<String>>{
    let Some(component)=scope["component"].as_str().filter(|x|!x.is_empty()&&x.len()<=256)else{return Ok(None);};
    b.charge(384,c)?;
    sha.update((component.len()as u32).to_le_bytes());sha.update(component.as_bytes());
    for id in scope["sourceSha256"].as_array().into_iter().flatten(){
        let Some(id)=id.as_str()else{return Ok(None);};
        sha.update(id.as_bytes());
    }
    for label in values{
        b.charge(96,c)?;
        let Some(s)=label.as_str().filter(|s|!s.is_empty()&&s.len()<=128)else{return Ok(None);};
        sha.update((s.len()as u32).to_le_bytes());sha.update(s.as_bytes());
    }
    Ok(Some(format!("{:x}",sha.finalize())))
}

pub(super) fn stamp(document:&mut Value,binary:&[u8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if document["extras"][NAME].is_null(){return Ok(());}
    let next=(||->Result<Option<String>>{
        let Some((_,part))=primitive(document)else{return Ok(None);};
        let Some((positions,vcount))=bytes(document,binary,&part["attributes"]["POSITION"],5126,"VEC3",12)else{return Ok(None);};
        let Some((indices,icount))=bytes(document,binary,&part["indices"],5125,"SCALAR",4)else{return Ok(None);};
        if icount==0||icount%3!=0{return Ok(None);}
        let Some(roles)=labels(&document["extras"][NAME],icount/3)else{return Ok(None);};
        let mut sha=start(vcount,icount);
        for extent in [positions,indices]{for block in extent.chunks(65536){b.charge(u64::try_from(block.len())?,c)?;sha.update(block);}}
        finish(sha,&document["extras"][NAME],roles,b,c)
    })()?;
    let old=document["extras"][NAME]["geometrySha256"].as_str();
    if let Some(digest)=next.filter(|d|old.is_none_or(|x|x==d.as_str())){
        document["extras"][NAME]["geometrySha256"]=json!(digest);
    }else{
        // Composed or re-topologized GLB may still be a valid product.
        // Leave its native source attachments intact, but do not stamp an
        // earlier exact planar-face claim onto new conventional triangles.
        if let Some(extras)=document["extras"].as_object_mut(){extras.remove(NAME);}
    }
    Ok(())
}

pub(crate) fn reopen(document:&Value,mesh:usize,part:usize,vertices:&[[f32;3]],indices:Option<&[u32]>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let scope=&document["extras"][NAME];
    if scope.is_null()||part!=0{return Ok(None);}
    let Some((active,_))=primitive(document)else{return Ok(None);};
    if active!=mesh{return Ok(None);}
    let Some(indices)=indices.filter(|x|!x.is_empty()&&x.len()%3==0)else{return Ok(None);};
    let Some(roles)=labels(scope,indices.len()/3)else{return Ok(None);};
    let mut sha=start(vertices.len(),indices.len());
    for point in vertices{
        b.charge(24,c)?;
        for value in point{sha.update(value.to_le_bytes());}
    }
    for i in indices{b.charge(8,c)?;sha.update(i.to_le_bytes());}
    let expected=scope["geometrySha256"].as_str();
    if expected.is_none()||finish(sha,scope,roles,b,c)?.as_deref()!=expected{return Ok(None);}
    b.reserve(u64::try_from(roles.len())?.checked_mul(384).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: restored conventional stereo semantic role incidence")?)?;
    Ok(Some(json!({"state":"exact-original-face-label-incidence","faceLabels":roles,
        "geometrySha256":scope["geometrySha256"],"sourceSha256":scope["sourceSha256"],"taxonomyAuthority":false,
        "originalAcquisitionAuthorityEstablished":false})))
}
