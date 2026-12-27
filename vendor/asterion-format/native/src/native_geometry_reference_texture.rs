//! Source-bound local UV chromatic detail for *newly generated* editable
//! textures. The accepted geometry's inferred cameras are not calibrated
//! albedo observations. Only uniquely owned UV interiors and the same
//! visible actual facet in independently corroborating originals contribute.
use super::*;
type P3=[f64;3]; type P2=[f64;2];
#[derive(Clone,Copy)]struct Face{p:[P3;3],uv:Option<[P2;3]>,material:usize,component:usize}
#[derive(Clone,Copy)]struct Pixel{depth:f64,face:usize}
#[derive(Clone,Copy)]struct Texel{p:P3,face:usize}
struct View<'a>{w:usize,h:usize,values:&'a[Value],matrix:[[f64;4];3],raster:Vec<Pixel>}
const NONE:usize=usize::MAX;
fn edge(a:P2,z:P2,p:P2)->f64{(z[0]-a[0])*(p[1]-a[1])-(z[1]-a[1])*(p[0]-a[0])}
fn bary(p:[P2;3],q:P2)->Option<P3>{let d=edge(p[0],p[1],p[2]);if d==0.||!d.is_finite(){return None;}
    let v=[edge(p[1],p[2],q)/d,edge(p[2],p[0],q)/d,edge(p[0],p[1],q)/d];
    v.iter().all(|n|n.is_finite()&&*n>=0.).then_some(v)}
fn projected(p:P3,m:[[f64;4];3])->Option<P3>{let x=m.map(|r|r[3]+(0..3).map(|k|r[k]*p[k]).sum::<f64>());if x[2]<=0.||x.iter().any(|v|!v.is_finite()){return None;}let q=[x[0]/x[2],x[1]/x[2],x[2]];q.iter().all(|v|v.is_finite()).then_some(q)}
fn extent(p:[P2;3],w:usize,h:usize,shift:f64)->Option<[usize;4]>{
    let x0=p.iter().map(|v|v[0]).fold(f64::INFINITY,f64::min)-shift;let x1=p.iter().map(|v|v[0]).fold(f64::NEG_INFINITY,f64::max)-shift;
    let y0=p.iter().map(|v|v[1]).fold(f64::INFINITY,f64::min)-shift;let y1=p.iter().map(|v|v[1]).fold(f64::NEG_INFINITY,f64::max)-shift;
    let a=x0.ceil().max(0.);let z=x1.floor().min((w-1)as f64);let q=y0.ceil().max(0.);let r=y1.floor().min((h-1)as f64);
    if a>z||q>r||[a,z,q,r].iter().any(|v|!v.is_finite()){None}else{Some([a as usize,z as usize,q as usize,r as usize])}
}
fn cost(bounds:[usize;4],per:u64)->u64{((bounds[1]-bounds[0]+1)as u64).saturating_mul((bounds[3]-bounds[2]+1)as u64).saturating_mul(per)}
fn linear(v:f64)->f64{if v<=0.04045{v/12.92}else{((v+0.055)/1.055).powf(2.4)}}
fn srgb(v:f64)->Option<u8>{if !v.is_finite()||!(0. ..=1.).contains(&v){return None;}
    Some(((if v<=0.0031308{12.92*v}else{1.055*v.powf(1./2.4)-0.055})*255.).round()as u8)}
fn chroma(v:P3)->Option<P3>{let sum=v.iter().sum::<f64>();(sum.is_finite()&&sum>0.).then(||v.map(|x|x/sum))}
fn error(a:P3,z:P3)->f64{(0..3).map(|i|(a[i]-z[i]).powi(2)).sum()}
fn correct(rgb:[u8;3],factor:P3,fit:&[P3],held:P3)->Option<([u8;3],f64,f64)>{
    let old=std::array::from_fn(|i|linear(rgb[i]as f64/255.)*factor[i]);let sum=old.iter().sum::<f64>();let prior=chroma(old)?;
    if fit.len()<2||factor.iter().any(|v|*v<0.||*v>1.){return None;}
    let mut desired=[0.;3];for v in fit{for i in 0..3{desired[i]+=v[i]/fit.len()as f64;}}
    let channel=|i:usize|if factor[i]==0.{(desired[i]==0.).then_some(rgb[i])}else{srgb(desired[i]*sum/factor[i])};
    let next=[channel(0)?,channel(1)?,channel(2)?];
    let actual=chroma(std::array::from_fn(|i|linear(next[i]as f64/255.)*factor[i]))?;
    let(before,after)=(error(prior,held),error(actual,held));
    if after>=before||fit.iter().any(|&v|error(actual,v)>error(prior,v))||next==rgb{return None;}
    Some((next,before,after))
}
fn actual_faces(asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Face>>>{
    let parts=rows(&asset["components"])?;let materials=rows(&asset["materials"])?;
    let extent=parts.iter().try_fold(0usize,|n,p|->Result<usize>{n.checked_add(rows(&p["triangles"])?.len()).ok_or_else(||"E_LIMIT: actual texture surface face roster".into())})?;
    let memory=(extent as u64).checked_mul(160).ok_or("E_LIMIT: actual texture facet bank")?;
    if memory>b.max_bytes.saturating_sub(b.live_bytes)||(extent as u64).saturating_mul(64)>b.max_work.saturating_sub(b.work)/4{return Ok(None);}b.reserve(memory)?;
    let mut faces=Vec::with_capacity(extent);
    for (component,part) in parts.iter().enumerate(){let points=rows(&part["vertices"])?;let triangles=rows(&part["triangles"])?;let default=part.get("material").filter(|v|!v.is_null()).map(count).transpose()?;
        let uv=part["uv"].as_array().or_else(||part["uvs"].as_array()).filter(|v|v.len()==points.len());let materials_by_face=part["faceMaterials"].as_array();
        if materials_by_face.is_some_and(|r|r.len()!=triangles.len()){return Ok(None);}
        for (i,row) in triangles.iter().enumerate(){b.charge(64,c)?;let ids=vector_face(row,points.len())?;
            let Some(material)=materials_by_face.and_then(|r|r.get(i)).filter(|v|!v.is_null()).map(count).transpose()?.or(default)else{return Ok(None)};if material>=materials.len(){return Ok(None);}
            let p=[vector(&points[ids[0]])?,vector(&points[ids[1]])?,vector(&points[ids[2]])?];
            let uv=uv.and_then(|v|Some([vector(&v[ids[0]]).ok()?,vector(&v[ids[1]]).ok()?,vector(&v[ids[2]]).ok()?]));
            faces.push(Face{p,uv,material,component});
        }
    }Ok(Some(faces))
}
fn observe<'a>(faces:&[Face],scope:Option<&BTreeSet<usize>>,reference:&'a Value,camera:&Value,deadline:u64,b:&mut Budget,c:&AtomicBool)->Result<Option<View<'a>>>{
    if camera["model"]!="perspective"{return Ok(None);}
    let media=&reference["media"];let shape=rows(&media["shape"])?;if shape.len()!=4||shape[0]!=1||shape[1]!=4{return Ok(None);}
    let (h,w)=(count(&shape[2])?,count(&shape[3])?);if w<2||h<2{return Ok(None);}
    let area=w.checked_mul(h).ok_or("E_LIMIT: source texture raster")?;let values=rows(&media["values"])?;
    if values.len()!=area.checked_mul(4).ok_or("E_LIMIT: exact reference texture data")?{return Ok(None);}
    let bytes=(area as u64).checked_mul(std::mem::size_of::<Pixel>()as u64).ok_or("E_LIMIT: reference texture visibility bank")?;
    if bytes>b.max_bytes.saturating_sub(b.live_bytes)||(area as u64).saturating_mul(16)>deadline.saturating_sub(b.work){return Ok(None);}
    // Recheck the immutable projection digest, not a regenerated or
    // recompressed source. No gradient cache or image decoding is repeated.
    let mut hash=Sha256::new();for i in 0..area{b.charge(16,c)?;let mut pixel=[0;4];for channel in 0..4{let v=scalar(&values[channel*area+i])?;
        if !(-1. ..=1.).contains(&v){return Ok(None);}pixel[channel]=((v+1.)*127.5).round()as u8;}hash.update(pixel);}
    if reference["source"]["projectionSha256"]!=format!("{:x}",hash.finalize()){return Err("E_INTEGRITY: source texture projection changed".into());}
    let matrix=[vector(&camera["matrix"][0])?,vector(&camera["matrix"][1])?,vector(&camera["matrix"][2])?];
    b.reserve(bytes)?;let mut raster=vec![Pixel{depth:f64::INFINITY,face:NONE};area];
    for (index,face) in faces.iter().enumerate(){
        if scope.is_some_and(|s|!s.contains(&face.component)){continue;}
        if deadline.saturating_sub(b.work)<64{return Ok(None);}b.charge(64,c)?;
        let [Some(a),Some(z),Some(q)]=face.p.map(|p|projected(p,matrix))else{return Ok(None)};
        let p=[[a[0],a[1]],[z[0],z[1]],[q[0],q[1]]];let Some(boxed)=extent(p,w,h,0.)else{continue};
        if cost(boxed,32)>deadline.saturating_sub(b.work){return Ok(None);}
        for y in boxed[2]..=boxed[3]{for x in boxed[0]..=boxed[1]{b.charge(32,c)?;let Some(weights)=bary(p,[x as f64,y as f64])else{continue};
            let depth=1./(weights[0]/a[2]+weights[1]/z[2]+weights[2]/q[2]);if !depth.is_finite()||depth<=0.{continue;}
            let slot=&mut raster[y*w+x];let tolerance=depth.abs().max(if slot.depth.is_finite(){slot.depth.abs()}else{0.})*f64::EPSILON*32.;
            if depth<slot.depth-tolerance{*slot=Pixel{depth,face:index};}else if (depth-slot.depth).abs()<=tolerance&&slot.face!=index{slot.face=NONE;}
        }}
    }
    Ok(Some(View{w,h,values,matrix,raster}))
}
fn sample(view:&View<'_>,texel:Texel)->Option<P3>{
    let p=projected(texel.p,view.matrix)?;if p[0]<0.||p[1]<0.||p[0]>=(view.w-1)as f64||p[1]>=(view.h-1)as f64{return None;}
    let (x,y)=(p[0].floor()as usize,p[1].floor()as usize);let u=p[0]-x as f64;let v=p[1]-y as f64;let area=view.w*view.h;
    let mut rgb=[0.;3];
    for (row,wy) in [(y,1.-v),(y+1,v)]{for(col,wx)in[(x,1.-u),(x+1,u)]{
        let i=row*view.w+col;
        // Four actual same-facet opaque samples exclude occlusion,
        // silhouette, UV seam and overlapping-material boundary mixtures.
        if view.raster[i].face!=texel.face||view.values[3*area+i].as_f64()!=Some(1.){return None;}
        for k in 0..3{let value=view.values[k*area+i].as_f64()?;rgb[k]+=wx*wy*linear((value+1.)*0.5);}
    }}chroma(rgb)
}
fn atlas(faces:&[Face],material:usize,component:usize,w:usize,h:usize,deadline:u64,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Option<Texel>>>>{
    let n=w.checked_mul(h).ok_or("E_LIMIT: actual learned UV atlas extent")?;
    let bytes=(n as u64).checked_mul(64).ok_or("E_LIMIT: actual UV chart support")?;
    if bytes>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}b.reserve(bytes)?;
    let mut atlas=vec![None;n];let mut ambiguous=vec![false;n];
    for (index,face) in faces.iter().enumerate().filter(|(_,f)|f.material==material&&f.component==component){
        let Some(uv)=face.uv else{return Ok(None)};
        if uv.iter().flatten().any(|n|!(0. ..=1.).contains(n)){return Ok(None);}
        let p=uv.map(|v|[v[0]*w as f64,v[1]*h as f64]);let Some(boxed)=extent(p,w,h,0.5)else{continue};
        if cost(boxed,32)>deadline.saturating_sub(b.work){return Ok(None);}
        for y in boxed[2]..=boxed[3]{for x in boxed[0]..=boxed[1]{b.charge(32,c)?;let Some(weights)=bary(p,[x as f64+0.5,y as f64+0.5])else{continue};
            let i=y*w+x;if ambiguous[i]{continue;}if atlas[i].is_some(){atlas[i]=None;ambiguous[i]=true;continue;}
            let point=std::array::from_fn(|k|(0..3).map(|j|weights[j]*face.p[j][k]).sum());
            atlas[i]=Some(Texel{p:point,face:index});
        }}
    }Ok(Some(atlas))
}
fn apply_patch(material:&mut Value,patch:&[(usize,[u8;3])])->Result<()>{
    let values=material["texture_rgba"]["values"].as_array_mut().ok_or("E_TYPE: actual editable texture data")?;
    for &(i,rgb) in patch{for k in 0..3{values[i*4+k]=json!(rgb[k]);}}Ok(())
}
fn remap_material(component:&mut Value,source:usize,derived:usize)->Result<()>{
    if component.get("material").filter(|v|!v.is_null()).map(count).transpose()?==Some(source){component["material"]=json!(derived);}
    if let Some(rows)=component["faceMaterials"].as_array_mut(){for row in rows{if !row.is_null()&&count(row)?==source{*row=json!(derived);}}}
    Ok(())
}
pub(crate) fn refine(mut asset:Value,references:&Value,proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if proof["schema"]!="asterion.e03-reference-texture-source-groups/2"{
        return refine_scoped(asset,references,proof,None,b,c);
    }
    let groups=rows(&proof["groups"])?;let mut used=BTreeSet::new();let mut receipts=Vec::new();
    for group in groups{
        let components=rows(&group["components"])?;
        let ids=components.iter().map(|v|v.as_str().ok_or("E_TYPE: exact source group component identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        let scoped=rows(&asset["components"])?.iter().enumerate().filter_map(|(i,p)|p["id"].as_str().filter(|id|ids.contains(id)).map(|_|i)).collect::<BTreeSet<_>>();
        if scoped.is_empty()||scoped.len()!=ids.len()||scoped.iter().any(|i|!used.insert(*i)){
            return Err("E_SCOPE: independent source texture group component ownership".into());
        }
        // Exact source view group preserved: do not mix unrelated images.
        let sources=rows(&group["sources"])?;
        if sources.iter().any(|r|r["handle"]["characterSha256"]!=group["characterSha256"]){
            return Err("E_BINDING: independent source texture group custody".into());
        }
        let proof=json!({"schema":"asterion.e03-reference-texture-sources/1","cameras":group["cameras"],"sources":group["sources"]});
        let mut output=refine_scoped(asset,references,&proof,Some(&scoped),b,c)?;
        asset=output["asset"].take();receipts.push(json!({"characterSha256":group["characterSha256"],"components":components,"receipt":output["receipt"]}));
    }
    Ok(json!({"asset":asset,"receipt":{"schema":"asterion.e03-independent-source-texture-groups/1","groups":receipts,
        "globalCrossCharacterMaterialTransfer":false,"independentIdentityVerified":false}}))
}
fn refine_scoped(mut asset:Value,references:&Value,proof:&Value,scope:Option<&BTreeSet<usize>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let fallback=|asset:Value|json!({"asset":asset,"receipt":null});
    let Some(cameras)=proof["cameras"].as_array().filter(|v|v.len()>=3)else{return Ok(fallback(asset))};
    let Some(sources)=proof["sources"].as_array().filter(|v|v.len()==cameras.len())else{return Ok(fallback(asset))};
    if proof["schema"]!="asterion.e03-reference-texture-sources/1"{return Ok(fallback(asset));}
    let refs=rows(references)?;let mut unique=BTreeSet::new();let mut selected=Vec::new();
    for(camera,source)in cameras.iter().zip(sources){let handle=&source["handle"];
        let Some(digest)=source["sha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|x|x.is_ascii_hexdigit()))else{return Ok(fallback(asset))};
        if !unique.insert(digest)||camera["source"]!=*handle{return Ok(fallback(asset));}
        let Some(reference)=refs.iter().find(|r|r["source"]==*handle)else{return Ok(fallback(asset))};
        if handle.get("sourceResourceSha256").or_else(||handle.get("canonicalResourceSha256")).and_then(Value::as_str)!=Some(digest){return Ok(fallback(asset));}
        selected.push((camera,reference));
    }
    let deadline=b.work.saturating_add(b.max_work.saturating_sub(b.work)/3);
    let result=b.with_live_scope(|b|->Result<Value>{
        let Some(faces)=actual_faces(&asset,b,c)?else{return Ok(Value::Null)};
        let mut views=Vec::new();for(camera,reference)in selected{
            let Some(v)=observe(&faces,scope,reference,camera,deadline,b,c)?else{return Ok(Value::Null)};views.push(v);}
        let mut changes=Vec::new();let mut remaps=Vec::new();
        let original_count=rows(&asset["materials"])?.len();
        let mut domain_ids=rows(&asset["materials"])?.iter().filter_map(|v|v["id"].as_str().map(str::to_owned)).collect::<BTreeSet<_>>();
        for material in 0..original_count{
            let components=faces.iter().filter(|f|f.material==material).map(|f|f.component).collect::<BTreeSet<_>>();
            if components.is_empty(){continue;}
            let row=&asset["materials"][material];
            if ["gltf","baseTexture","baseColorTexture","nativeTexture"].iter().any(|k|row.get(*k).is_some_and(|v|!v.is_null())){continue;}
            let Ok(factor)=vector::<4>(&row["base_color"])else{continue};if factor[3]!=1.||factor[..3].iter().any(|v|*v<0.||*v>1.){continue;}
            let texture=&row["texture_rgba"];let Some(shape)=texture["shape"].as_array().filter(|r|r.len()==3&&r[2]==4)else{continue};
            let(h,w)=(count(&shape[0])?,count(&shape[1])?);if h==0||w==0{continue;}let n=w.checked_mul(h).ok_or("E_LIMIT: actual learned texture grid")?;
            let Some(bytes)=texture["values"].as_array().filter(|v|v.len()==n.checked_mul(4).unwrap_or(0))else{continue};
            let work=(n as u64).saturating_mul(views.len()as u64).saturating_mul(96);
            let Ok(copy_cost)=crate::native_program::value_bytes(row,b.max_bytes,0)else{continue};
            let mut proposals=Vec::new();
            for &component in &components{
                if scope.is_some_and(|s|!s.contains(&component)){continue;}
                if work>deadline.saturating_sub(b.work){break;}
                // A complete derivative map is allocated only if its
                // actual source evidence changes at least one texel.
                if copy_cost>b.max_bytes.saturating_sub(b.live_bytes){break;}
                let change=b.with_live_scope(|b|->Result<Option<(Vec<(usize,[u8;3])>,f64,f64)>>{
                    let Some(atlas)=atlas(&faces,material,component,w,h,deadline.saturating_sub(work),b,c)?else{return Ok(None)};
                    let patch_bytes=(n as u64).checked_mul(2*std::mem::size_of::<(usize,[u8;3])>()as u64).ok_or("E_LIMIT: actual UV patch support")?;
                    if patch_bytes>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
                    b.reserve(patch_bytes)?;
                    let mut patch=Vec::new();let mut before=0.;let mut after=0.;let mut fit=Vec::with_capacity(views.len()-1);
                    for(i,texel)in atlas.into_iter().enumerate(){b.charge(views.len()as u64*96,c)?;let Some(texel)=texel else{continue};
                        if bytes[i*4+3].as_u64()!=Some(255){continue;}
                        let rgb=|k:usize|bytes[i*4+k].as_u64().and_then(|v|u8::try_from(v).ok());
                        let (Some(r),Some(g),Some(bl))=(rgb(0),rgb(1),rgb(2))else{continue};
                        let Some(held)=sample(views.last().unwrap(),texel)else{continue};
                        fit.clear();fit.extend(views[..views.len()-1].iter().filter_map(|v|sample(v,texel)));
                        let Some((color,a,z))=correct([r,g,bl],[factor[0],factor[1],factor[2]],&fit,held)else{continue};
                        patch.push((i,color));before+=a;after+=z;
                    }
                    Ok((!patch.is_empty()).then_some((patch,before,after)))
                })?;
                let Some((patch,before,after))=change else{continue};
                // Keep an actual retained patch reservation while the
                // other component proposals are still being measured.
                let retained=(patch.capacity()as u64).checked_mul(std::mem::size_of::<(usize,[u8;3])>()as u64).ok_or("E_LIMIT: retained UV patch")?;
                if retained>b.max_bytes.saturating_sub(b.live_bytes){break;}b.reserve(retained)?;
                proposals.push((component,patch,before,after,retained));
            }
            if proposals.is_empty(){continue;}
            // Each prepared component owns its own coordinate chart. A
            // shared original material may now need independent texture
            // detail; never overwrite an unobserved sibling's appearance.
            // Reuse the original material index when EVERY domain is
            // independently supported, avoiding an orphan material. All
            // other edited domains get an independently editable material.
            let replace_original=proposals.len()==components.len();
            let mut detached=BTreeSet::new();let mut first=None;
            for (ordinal,(component,patch,before,after,retained)) in proposals.into_iter().enumerate(){
                if replace_original&&ordinal==0{first=Some((component,patch,before,after,retained));continue;}
                if copy_cost>b.max_bytes.saturating_sub(b.live_bytes){b.release(retained);continue;}
                b.reserve(copy_cost)?;
                let mut derivative=asset["materials"][material].clone();
                let mut digest=Sha256::new();digest.update(b"asterion.e03-independent-material-domain/1");
                digest.update((material as u64).to_le_bytes());digest.update((component as u64).to_le_bytes());
                digest.update(derivative["id"].as_str().unwrap_or("").as_bytes());
                let id=format!("material-domain-{:x}",digest.finalize());
                if !domain_ids.insert(id.clone()){return Err("E_IDENTITY: independent editable texture domain identity".into());}
                derivative["id"]=json!(id);
                apply_patch(&mut derivative,&patch)?;
                let assigned=rows(&asset["materials"])?.len();
                asset["materials"].as_array_mut().unwrap().push(derivative);
                remap_material(&mut asset["components"][component],material,assigned)?;detached.insert(component);
                remaps.push(json!({"originalMaterial":material,"component":component,"editableMaterial":assigned}));
                changes.push(json!({"material":assigned,"sourceMaterial":material,"component":component,"correctedTexels":patch.len(),"priorHeldoutChromaticityError":before,"correctedHeldoutChromaticityError":after}));
                b.release(retained);
            }
            if let Some((component,patch,before,after,retained))=first{
                // Only modify the shared original index if every other
                // supported component has actually been detached. If a
                // resource grant prevented one, keep their original exact.
                if components.iter().all(|&part|part==component||detached.contains(&part)){
                    apply_patch(&mut asset["materials"][material],&patch)?;
                    changes.push(json!({"material":material,"sourceMaterial":material,"component":component,"correctedTexels":patch.len(),"priorHeldoutChromaticityError":before,"correctedHeldoutChromaticityError":after}));
                }
                b.release(retained);
            }
        }
        Ok(json!({"schema":"asterion.e03-source-bound-uv-chromatic-detail/1","changes":changes,"independentOriginalViews":views.len(),"independentEditableMaterialDomains":remaps,
            "actualUV0UniqueFaceInteriorOnly":true,"actualProjectiveOcclusionChecked":true,"heldoutExcludedFromFit":true,
            "alphaAndOtherMaterialMapsUnchanged":true,"geometryAndUVUnchanged":true,"unsupportedSharedMaterialDomainsRetained":true,"calibratedAlbedoEstablished":false,
            "independentTextureQualityVerified":false}))
    })?;
    Ok(json!({"asset":asset,"receipt":result}))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn incompatible_heldout_and_unrepresentable_material_color_never_override_learned_texel(){
        assert!(correct([128;3],[1.;3],&[[1.,0.,0.];2],[0.,1.,0.]).is_none());
        assert!(correct([128;3],[1.,0.,1.],&[[0.,1.,0.];2],[0.,1.,0.]).is_none());
        let (rgb,_,_)=correct([128;3],[1.,0.,1.],&[[1.,0.,0.];2],[1.,0.,0.]).unwrap();assert_eq!(rgb[1],128);
    }
    #[test]fn shared_uv_material_domains_recover_distinct_visible_component_paint_and_keep_occluded_sibling()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<30);
        let(w,h)=(32,16);let area=w*h;let mut values=vec![-1.;area*4];let mut packed=Vec::new();
        for y in 0..h{for x in 0..w{let i=y*w+x;let rgba=if x<16{[255,0,0,255]}else{[0,0,255,255]};
            for k in 0..4{values[k*area+i]=rgba[k]as f64/127.5-1.;}packed.extend(rgba);
        }}
        let hash=format!("{:x}",Sha256::digest(&packed));
        let refs=(0..3).map(|i|json!({"source":{"sourceResourceSha256":format!("{:064x}",i+1),"projectionSha256":hash},
            "media":{"shape":[1,4,h,w],"values":values}})).collect::<Vec<_>>();
        let cameras=refs.iter().map(|r|json!({"model":"perspective","matrix":[[1,0,0,0],[0,1,0,0],[0,0,1,0]],"source":r["source"]})).collect::<Vec<_>>();
        let sources=refs.iter().map(|r|json!({"handle":r["source"],"sha256":r["source"]["sourceResourceSha256"]})).collect::<Vec<_>>();
        let proof=json!({"schema":"asterion.e03-reference-texture-sources/1","cameras":cameras,"sources":sources});
        let mat=json!({"id":"shared","base_color":[1.,1.,1.,1.],"normalTexture":{"shape":[1,1,4],"values":[128,128,255,255]},
            "texture_rgba":{"shape":[8,8,4],"values":[128,128,128,255].repeat(64)}});
        let part=|x:f64,z:f64|json!({"vertices":[[x*z,2.*z,z],[(x+11.)*z,2.*z,z],[x*z,13.*z,z]],"triangles":[[0,1,2]],"uv":[[0,0],[1,0],[0,1]],"material":0,"faceMaterials":[0]});
        // Two disjoint visible parts with identical UV islands and a
        // third part perfectly occluded by the left one.
        let asset=json!({"components":[part(2.,1.),part(18.,1.),part(2.,2.)],"materials":[mat]});
        let out=refine(asset.clone(),&json!(refs),&proof,&mut b,&c)?;
        assert_eq!(out["asset"]["materials"].as_array().unwrap().len(),3);
        let a=count(&out["asset"]["components"][0]["material"])?;let z=count(&out["asset"]["components"][1]["material"])?;
        assert_ne!(a,z);assert!(a>0&&z>0);assert_eq!(out["asset"]["components"][2]["material"],0);
        assert_eq!(out["asset"]["components"][0]["faceMaterials"],json!([a]));assert_eq!(out["asset"]["components"][1]["faceMaterials"],json!([z]));
        assert_eq!(out["asset"]["materials"][0],asset["materials"][0]);
        for i in 0..3{assert_eq!(out["asset"]["components"][i]["vertices"],asset["components"][i]["vertices"]);assert_eq!(out["asset"]["components"][i]["uv"],asset["components"][i]["uv"]);}
        let texel=(8+1)*4;let left=&out["asset"]["materials"][a]["texture_rgba"]["values"];let right=&out["asset"]["materials"][z]["texture_rgba"]["values"];
        assert!(left[texel].as_u64().unwrap()>128&&left[texel+2]==0);
        assert!(right[texel+2].as_u64().unwrap()>128&&right[texel]==0);
        assert_eq!(out["asset"]["materials"][a]["normalTexture"],asset["materials"][0]["normalTexture"]);
        assert_eq!(out["asset"]["materials"][z]["normalTexture"],asset["materials"][0]["normalTexture"]);
        assert_eq!(out["receipt"]["independentEditableMaterialDomains"].as_array().unwrap().len(),2);
        Ok(())
    }
    #[test]fn exact_visible_uv_interiors_recover_local_distinct_chroma_and_keep_unobserved_texels()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<29);let (w,h)=(16,16);let area=w*h;
        let mut values=vec![-1.;area*4];let mut packed=Vec::new();
        for y in 0..h{for x in 0..w{let i=y*w+x;let rgb=if x<8{[255,0,0,255]}else{[0,0,255,255]};
            for k in 0..4{values[k*area+i]=rgb[k]as f64/127.5-1.;}packed.extend(rgb);
        }}
        let projection=format!("{:x}",Sha256::digest(&packed));
        let refs=(0..3).map(|i|json!({"source":{"sourceResourceSha256":format!("{:064x}",i+1),"projectionSha256":projection},
            "media":{"shape":[1,4,h,w],"values":values}})).collect::<Vec<_>>();
        let cameras=refs.iter().map(|r|json!({"model":"perspective","matrix":[[1,0,0,0],[0,1,0,0],[0,0,1,0]],"source":r["source"]})).collect::<Vec<_>>();
        let sources=refs.iter().map(|r|json!({"handle":r["source"],"sha256":r["source"]["sourceResourceSha256"]})).collect::<Vec<_>>();
        let proof=json!({"schema":"asterion.e03-reference-texture-sources/1","cameras":cameras,"sources":sources});
        let pixels=[128,128,128,255].repeat(64);
        let material=json!({"base_color":[1.,1.,1.,1.],"metallic":0.2,"roughness":0.7,"normalTexture":{"shape":[1,1,4],"values":[128,128,255,255]},"texture_rgba":{"shape":[8,8,4],"values":pixels}});
        let part=|z:f64,m|json!({"vertices":[[2.*z,2.*z,z],[13.*z,2.*z,z],[2.*z,13.*z,z]],"triangles":[[0,1,2]],"uv":[[0,0],[1,0],[0,1]],"material":m});
        let asset=json!({"components":[part(1.,0),part(2.,1)],"materials":[material.clone(),material]});
        let result=refine(asset.clone(),&json!(refs),&proof,&mut b,&c)?;
        let receipt=&result["receipt"];assert_eq!(receipt["changes"].as_array().unwrap().len(),1);
        assert_eq!(receipt["changes"][0]["material"],0);assert_eq!(result["asset"]["materials"][1],asset["materials"][1]);
        assert_eq!(result["asset"]["components"],asset["components"]);
        assert_eq!(result["asset"]["materials"][0]["normalTexture"],asset["materials"][0]["normalTexture"]);
        let out=result["asset"]["materials"][0]["texture_rgba"]["values"].as_array().unwrap();
        let red=(8+1)*4;let blue=(8+5)*4;let hidden=63*4;
        assert!(out[red].as_u64().unwrap()>128);assert_eq!(out[red+2],0);
        assert!(out[blue+2].as_u64().unwrap()>128);assert_eq!(out[blue],0);
        assert_eq!(&out[hidden..hidden+4],&asset["materials"][0]["texture_rgba"]["values"].as_array().unwrap()[hidden..hidden+4]);
        assert!(out.iter().skip(3).step_by(4).all(|v|v==255));
        println!("actual locally corroborated UV texels {} heldout error {} -> {}",receipt["changes"][0]["correctedTexels"],receipt["changes"][0]["priorHeldoutChromaticityError"],receipt["changes"][0]["correctedHeldoutChromaticityError"]);
        Ok(())
    }
}
