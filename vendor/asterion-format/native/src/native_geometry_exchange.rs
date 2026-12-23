//! Optional direct E03 interchange eligibility. This reopens the actual
//! learned GLB through the shared editable-scene reader. It does not call
//! the independent reviewer, use a target or run a second producer.
use super::*;
use crate::owned_inference::Budget as Workspace;
use sha2::{Digest as _,Sha256};

fn keep(ok:bool)->Result<()>{
    if !ok{return Err("E_SCOPE: direct skinned Geometry profile mismatch".into())}
    Ok(())
}
fn keys(row:&Value,allowed:&[&str])->Result<()>{
    keep(row.as_object().is_some_and(|o|o.keys().all(|k|allowed.contains(&k.as_str()))))
}
fn index(row:&Value)->Result<usize>{
    Ok(usize::try_from(row.as_u64().ok_or("E_TYPE: exported model index")?)?)
}
fn factor(v:&Value)->Result<f64>{
    v.as_f64().filter(|x|(0.0..=1.).contains(x)).ok_or_else(||"E_RANGE: material parameter".into())
}
fn hash(data:&[u8],b:&mut Workspace,c:&AtomicBool)->Result<String>{
    let mut h=Sha256::new();
    for block in data.chunks(65536){b.charge(block.len()as u64*4,c)?;h.update(block);}
    Ok(format!("{:x}",h.finalize()))
}

fn material(v:&Value,sampler:&Value)->Result<()>{
    keys(v,&["name","pbrMetallicRoughness","alphaMode","doubleSided"])?;
    keep(v["name"]=="Learned UV material"&&v["doubleSided"]==true)?;
    let p=&v["pbrMetallicRoughness"];
    keys(p,&["baseColorFactor","metallicFactor","roughnessFactor","baseColorTexture"])?;
    keep(p["baseColorTexture"]==json!({"index":0,"texCoord":0}))?;
    factor(&p["metallicFactor"])?;factor(&p["roughnessFactor"])?;
    let tint=p["baseColorFactor"].as_array().filter(|a|a.len()==4).ok_or("E_SHAPE: base color")?;
    for component in tint{factor(component)?;}
    keep(if factor(&tint[3])?<1.{v["alphaMode"]=="BLEND"}else{v.get("alphaMode").is_none()})?;
    keys(sampler,&["minFilter","magFilter","wrapS","wrapT"])?;
    keep(matches!(index(&sampler["magFilter"])?,9728|9729)&&
        matches!(index(&sampler["minFilter"])?,9728|9729|9984..=9987))?;
    for key in ["wrapS","wrapT"]{keep(matches!(index(&sampler[key])?,10497|33071|33648))?;}
    Ok(())
}

fn f32_at(bytes:&[u8],i:usize)->Result<f64>{
    let a=i.checked_mul(4).ok_or("E_LIMIT: component offset")?;
    let data=bytes.get(a..).and_then(|v|v.get(..4)).ok_or("E_SHAPE: truncated model stream")?;
    let x=f32::from_le_bytes(data.try_into()?);
    keep(x.is_finite())?;Ok(f64::from(x))
}

// No unknown extension, source URI, metadata, hidden buffer tail, alternate
// scene or animation can ride on a jointed result. All vertex rows are
// consumed, including zero-padded lanes of the final influence set.
fn inspect(raw:&[u8],b:&mut Workspace,c:&AtomicBool)->Result<Value>{
    let glb=gltf::binary::Glb::from_slice(raw)?;
    let bin=glb.bin.as_deref().ok_or("E_TYPE: inline Geometry buffer required")?;
    let origin=28usize.checked_add(glb.json.len()).ok_or("E_LIMIT: model header")?;
    keep(origin.checked_add(bin.len())==Some(raw.len())&&origin%4==0&&bin.len()%4==0)?;
    let (doc,j,_)=crate::scene_asset::reopen_editable_glb_document(raw,&glb.json,bin,None,b,c)?;
    keys(&j,&["asset","scene","scenes","nodes","meshes","skins","materials","images","textures","buffers",
        "samplers","accessors","bufferViews"])?;
    keep(j["asset"]==json!({"version":"2.0","generator":"Asterion native owned output"})&&j["scene"]==0&&
        j["scenes"]==json!([{"nodes":[0,1]}])&&j["buffers"]==json!([{"byteLength":bin.len()}])&&
        j["textures"]==json!([{"source":0,"sampler":0}])&&doc.meshes().len()==1&&doc.skins().len()==1&&
        doc.materials().len()==1&&doc.samplers().len()==1)?;
    material(&j["materials"][0],&j["samplers"][0])?;
    let skin=&j["skins"][0];
    let ids=skin["joints"].as_array().ok_or("E_TYPE: joint palette")?;
    let m=ids.len();
    keep((1..=65536).contains(&m)&&doc.nodes().len()==m+1)?;
    let sets=m.div_ceil(4);
    let faces=3+2*sets;let inverse=faces+1;let png=inverse+1;
    keep(doc.views().len()==png+1&&doc.accessors().len()==png&&
        j["images"]==json!([{"bufferView":png,"mimeType":"image/png"}])&&
        j["nodes"][0]==json!({"mesh":0,"name":"Learned surface","skin":0}))?;
    keys(skin,&["joints","inverseBindMatrices"])?;
    keep(index(&skin["inverseBindMatrices"])?==inverse)?;
    let attrs=&j["meshes"][0]["primitives"][0]["attributes"];
    keys(&j["meshes"][0],&["name","primitives"])?;
    let prim=&j["meshes"][0]["primitives"][0];
    keys(prim,&["attributes","indices","mode","material"])?;
    keep(j["meshes"][0]["name"]=="Learned surface"&&
        j["meshes"][0]["primitives"].as_array().is_some_and(|a|a.len()==1)&&
        attrs.as_object().is_some_and(|o|o.len()==faces)&&attrs["POSITION"]==0&&attrs["NORMAL"]==1&&
        attrs["TEXCOORD_0"]==2&&prim["mode"]==4&&prim["material"]==0&&index(&prim["indices"])?==faces)?;
    let views=&j["bufferViews"];let access=&j["accessors"];
    let n=index(&access[0]["count"])?;
    keep(n>=3&&n<=bin.len()/12)?;
    let corners=(n-2).checked_mul(3).ok_or("E_LIMIT: triangle corners")?;
    b.reserve((n as u64)*64+(m as u64)*384)?;
    let mut end=0usize;
    let mut ranges=Vec::new();
    for k in 0..=png{
        b.charge(1024,c)?;
        let v=&views[k];
        keys(v,&["buffer","byteOffset","byteLength"])?;
        let bytes=index(&v["byteLength"])?;
        keep(v["buffer"]==0&&index(&v["byteOffset"])?==end&&end%4==0&&bytes>0)?;
        let start=end;
        end=start.checked_add(bytes).filter(|&x|x<=bin.len()).ok_or("E_SHAPE: model buffer end")?;
        ranges.push(&bin[start..end]);
        if k==png{break}
        let a=&access[k];
        if k==0{keys(a,&["componentType","count","type","bufferView","min","max"])?}
        else{keys(a,&["componentType","count","type","bufferView"])?}
        let (component,kind,count,width)=if k<2{(5126,"VEC3",n,12)}
            else if k==2{(5126,"VEC2",n,8)}
            else if k<faces{
                let attribute=if k%2==1{"JOINTS"}else{"WEIGHTS"};
                let name=format!("{attribute}_{}",(k-3)/2);
                keep(index(&attrs[name.as_str()])?==k)?;
                if k%2==1{(5123,"VEC4",n,8)}else{(5126,"VEC4",n,16)}
            }else if k==faces{(5125,"SCALAR",corners,4)}else{(5126,"MAT4",m,64)};
        keep(index(&a["bufferView"])?==k&&a["componentType"]==component&&a["type"]==kind&&
            index(&a["count"])?==count&&count.checked_mul(width)==Some(bytes))?;
    }
    keep(bin.len()-end<4&&bin[end..].iter().all(|v|*v==0))?;

    let mut parents:Vec<Option<usize>>=vec![None;m];
    let mut pivots=vec![[0_f64;3];m];
    let mut skeleton=Sha256::new();
    // Exact E03-to-E04 rest binding. In palette order: parent+1 u16
    // (0 denotes the root), local translation f64x3 and the translation
    // column of the GLB inverse bind f32x3. Rotations/scales must be identity.
    let mut palette=Vec::with_capacity(m*38);
    for k in 0..m{
        b.charge(1536,c)?;
        let row=&j["nodes"][k+1];
        keys(row,&["name","translation","rotation","scale","children"])?;
        keep(index(&ids[k])?==k+1&&row["name"]==format!("pivot-{k}")&&
            row["rotation"].as_array().is_some_and(|a|a.len()==4)&&
            row["translation"].as_array().is_some_and(|a|a.len()==3)&&
            row["scale"].as_array().is_some_and(|a|a.len()==3)&&
            (0..4).all(|i|row["rotation"][i].as_f64()==Some(if i==3{1.}else{0.}))&&
            (0..3).all(|i|row["scale"][i].as_f64()==Some(1.)))?;
        if let Some(children)=row.get("children"){
            for child in children.as_array().ok_or("E_SHAPE: model children")?{
                b.charge(64,c)?;
                let target=index(child)?;
                keep(target>k+1&&target<=m&&parents[target-1].replace(k).is_none())?;
            }
        }
        keep((k==0)==parents[k].is_none())?;
        let parent=parents[k].map(|n|pivots[n]).unwrap_or([0.;3]);
        let parent_id=parents[k].map_or(0,|v|v+1);
        skeleton.update((parent_id as u32).to_le_bytes());
        palette.extend_from_slice(&u16::try_from(parent_id)?.to_le_bytes());
        for axis in 0..3{
            let x=number(&row["translation"][axis])?;
            pivots[k][axis]=parent[axis]+x;
            skeleton.update(x.to_le_bytes());
            palette.extend_from_slice(&x.to_le_bytes());
        }
        for i in 0..16{
            let expected=if i%5==0{1.}else if (12..15).contains(&i){-pivots[k][i-12]}else{0.};
            let actual=f32_at(ranges[inverse],16*k+i)?;
            if (12..15).contains(&i){
                keep((actual-expected).abs()<=2e-4)?;
                palette.extend_from_slice(&(actual as f32).to_le_bytes());
            }else{keep(actual==expected)?}
        }
    }

    let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
    let mut vertices=Vec::with_capacity(n);let mut active=vec![false;m];
    for i in 0..n{
        b.charge(640,c)?;
        let mut point=[0.;3];let mut normal=0.;
        for axis in 0..3{
            point[axis]=f32_at(ranges[0],3*i+axis)?;
            lo[axis]=lo[axis].min(point[axis]);hi[axis]=hi[axis].max(point[axis]);
            normal+=f32_at(ranges[1],3*i+axis)?.powi(2);
        }
        keep((normal-1.).abs()<=1e-4)?;
        f32_at(ranges[2],2*i)?;f32_at(ranges[2],2*i+1)?;
        let mut total=0.;
        for set in 0..sets{
            b.charge(256,c)?;
            let index_bytes=&ranges[3+2*set][8*i..8*(i+1)];
            for lane in 0..4{
                let joint=u16::from_le_bytes(index_bytes[2*lane..2*lane+2].try_into()?)as usize;
                let weight=f32_at(ranges[4+2*set],4*i+lane)?;
                let ordinal=set*4+lane;
                if ordinal<m{
                    keep(joint==ordinal&&(0.0..=1.0).contains(&weight))?;
                    total+=weight;active[joint]|=weight>0.;
                }else{keep(joint==0&&weight==0.)?}
            }
        }
        keep((total-1.).abs()<=1e-5)?;
        vertices.push(point);
    }
    for key in ["min","max"]{keep(access[0][key].as_array().is_some_and(|a|a.len()==3))?;}
    for d in 0..3{
        keep(number(&access[0]["min"][d])?as f32==lo[d]as f32&&number(&access[0]["max"][d])?as f32==hi[d]as f32)?;
    }
    let mut seen=vec![false;n];let mut tail=[0usize;2];
    for (i,face) in ranges[faces].chunks_exact(12).enumerate(){
        b.charge(256,c)?;
        let mut tri=[0usize;3];
        for (k,raw) in face.chunks_exact(4).enumerate(){
            let v=u32::from_le_bytes(raw.try_into()?)as usize;
            keep(v<n)?;tri[k]=v;
        }
        if i%2!=0{tri.swap(0,1)}
        if i==0{keep(tri[0]!=tri[1])?;seen[tri[0]]=true;seen[tri[1]]=true;}
        else{keep(tri[..2]==tail)?}
        keep(!seen[tri[2]])?;seen[tri[2]]=true;
        let [a,z,d]=tri.map(|k|vertices[k]);
        keep((0..3).any(|x|{let y=(x+1)%3;(z[x]-a[x])*(d[y]-a[y])!=(z[y]-a[y])*(d[x]-a[x])}))?;
        tail=[tri[1],tri[2]];
    }
    let bytes=ranges[png];
    keep(bytes.len()>=33&&bytes.starts_with(b"\x89PNG\r\n\x1a\n")&& &bytes[12..16]==b"IHDR")?;
    let width=u32::from_be_bytes(bytes[16..20].try_into()?);
    let height=u32::from_be_bytes(bytes[20..24].try_into()?);
    keep(width>0&&height>0)?;
    let pixels=(width as u64).checked_mul(height as u64).ok_or("E_LIMIT: texture plane")?;
    let scratch=pixels.checked_mul(32).and_then(|x|x.checked_add(65536)).ok_or("E_LIMIT: texture readback")?;
    b.reserve(scratch)?;b.charge(scratch,c)?;
    let image=image::load_from_memory_with_format(bytes,image::ImageFormat::Png)?.to_rgba8();
    b.charge(scratch,c)?;
    keep(image.dimensions()==(width,height)&&
        crate::owned_codec::png(&image,width as usize,height as usize)?.as_slice()==bytes)?;
    let digest=hash(raw,b,c)?;
    let shape=json!({"format":"model/gltf-binary","version":"2.0","unit":"meter","axes":"RH +X right +Y up -Z view",
        "topology":"triangles","lod":0,"skin":true,"morph":false,"collision":false,"uv":"TEXCOORD_0",
        "material":"metallic-roughness+baseColor","color":"sRGB-rgba8","textureWidth":width,"textureHeight":height,
        "rig":"e03.pivot-skin/1","joints":m,"weightSets":sets,"retarget":"preserve-palette"});
    let mut detail=json!({"vertices":n,"triangles":n-2,"min":lo,"max":hi,"skeletonSha256":format!("{:x}",skeleton.finalize()),
        "jointNaming":"pivot-{ordinal}","weightedJoints":active.iter().filter(|&&x|x).count(),
        "positionOffset":origin,"uvOffset":origin+index(&views[2]["byteOffset"])?,
        "paletteOffset":origin+index(&views[3]["byteOffset"])?,
        "indexOffset":origin+index(&views[faces]["byteOffset"])?,
        "inverseBindOffset":origin+index(&views[inverse]["byteOffset"])?,
        "pngOffset":origin+index(&views[png]["byteOffset"])?,"pngBytes":bytes.len(),
        "positionSha256":hash(ranges[0],b,c)?,"normalSha256":hash(ranges[1],b,c)?,"uvSha256":hash(ranges[2],b,c)?,
        "indexSha256":hash(ranges[faces],b,c)?,"inverseBindSha256":hash(ranges[inverse],b,c)?,
        "influenceSha256":hash(&bin[index(&views[3]["byteOffset"])?..index(&views[faces]["byteOffset"])?],b,c)?,
        "pngSha256":hash(bytes,b,c)?,"material":j["materials"][0],"sampler":j["samplers"][0]});
    detail["import"]=json!("Keep all four-lane influence sets, pivot order and inverse binds. Open strip, uncalibrated generated proportions. No retargeting, animation, morph, collision or engine acceptance.");
    detail["paletteSha256"]=json!(hash(&palette,b,c)?);
    let mut packed=String::with_capacity(palette.len()*2);
    let digits=b"0123456789abcdef";
    for page in palette.chunks(65536){
        b.charge(page.len()as u64*8,c)?;
        for &v in page{packed.push(digits[(v>>4)as usize]as char);packed.push(digits[(v&15)as usize]as char);}
    }
    Ok(json!({"schema":"asterion.geometry-transfer/1","sha256":digest,"bytes":raw.len(),"technical":shape,"palette":packed,
        "surface":detail,"retention":["local","export","share"],"granted":false,"qualityAccepted":false}))
}

pub(super) fn observe(artifact:&Value,b:&mut Budget<'_>,c:&AtomicBool)->Result<Value>{
    let mut check=Workspace::new(b.limits.memory_bytes/3,b.limits.work.saturating_sub(b.work));
    let evidence=(||->Result<Value>{
        let raw=crate::owned_codec::checked_source_bytes(artifact,&mut check,c)?;
        let receipt=inspect(&raw,&mut check,c)?;
        keep(artifact["sha256"]==receipt["sha256"])?;
        Ok(receipt)
    })();
    b.record_observed(check.work,0,false)?;
    evidence
}
