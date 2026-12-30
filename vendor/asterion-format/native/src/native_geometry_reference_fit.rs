//! Ordinary E03 reference refinement: learned geometry-indexed image anchors
//! propose correspondences; actual signed projected pixels localize their
//! evidence, disjoint camera-anchor partitions estimate cameras, and only
//! separate heldout-view improvement can replace the learned surface. Camera
//! scale/intrinsics and canonical 3D truth remain explicitly unknown.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
#[path="native_geometry_reference_material.rs"]mod reference_material;
#[path="native_geometry_reference_rig.rs"]mod reference_rig;
#[path="native_geometry_reference_texture.rs"]pub(super) mod reference_texture;
#[path="native_geometry_silhouette.rs"]mod silhouette;
#[path="native_geometry_reference_detail.rs"]mod reference_detail;
#[path="native_geometry_multicharacter.rs"]mod multicharacter;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual reference rows".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual reference ordinal")?)?)}
fn scalar(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite actual reference scalar".into())}
fn vector<const N:usize>(v:&Value)->Result<[f64;N]>{let row=rows(v)?;if row.len()!=N{return Err("E_SHAPE: actual reference vector".into());}let mut out=[0.;N];for (i,v) in row.iter().enumerate(){out[i]=scalar(v)?;}Ok(out)}
fn object(fields:Value)->Value{let required=fields.as_object().unwrap().keys().cloned().collect::<Vec<_>>();json!({"type":"object","properties":fields,"required":required,"additionalProperties":false})}
/// Exact schema for the acquired sequence decoder, never an externally
/// provided topology or camera. The available anchor count is bounded by
/// actual decoded vertices and the acquired sequence's real token extent.
pub(super) fn schema(asset:&Value,views:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let components=rows(&asset["components"])?;let mut total=0usize;let mut choices=Vec::new();let mut unique=BTreeSet::new();
    let bounded=json!({"type":"number","minimum":0,"maximum":1,"maxDigits":20});
    for component in components{b.charge(96,c)?;let id=component["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual decoded component identity")?;
        let n=rows(&component["vertices"])?.len();if n==0||!unique.insert(id){return Err("E_SCOPE: actual decoded component roster".into());}
        total=total.checked_add(n).ok_or("E_LIMIT: decoded geometry correspondence addresses")?;
        b.reserve(4096+id.len()as u64)?;
        choices.push(object(json!({"component":{"enum":[id]},"vertex":{"type":"integer","minimum":0,"maximum":n-1,"maxDigits":20},
            "visibility":{"enum":["visible","occluded","outside","unsupported"]},"feature":{"enum":["edge","corner","alpha-boundary"]},
            "image":{"type":"array","items":bounded,"minItems":2,"maxItems":2},
            "sigma":{"type":"array","items":{"type":"number","minimum":1e-12,"maximum":1,"maxDigits":20},"minItems":2,"maxItems":2},
            "confidence":bounded,"reason":{"type":"string","minLength":1,"maxLength":128}})));
    }
    if views==0||choices.is_empty(){return Err("E_SCOPE: actual source-view and mesh roster".into());}
    let view=object(json!({"view":{"type":"integer","minimum":0,"maximum":views-1,"maxDigits":20},"model":{"enum":["perspective","affine"]},
        "anchors":{"type":"array","minItems":0,"maxItems":total,"items":{"oneOf":choices}}}));
    Ok(object(json!({"views":{"type":"array","minItems":views,"maxItems":views,"items":view}})))
}
#[derive(Default,Clone,Copy)]
struct Moments{weight:f64,first:[f64;2],second:[f64;2],xx:f64,yy:f64,xy:f64,nearest:f64}
impl Moments{
    fn add(&mut self,p:[f64;2],g:[f64;2],center:[f64;2],radius:[f64;2]){
        let [gx,gy]=g;let weight=gx*gx+gy*gy;if weight==0.{return;}
        let distance=(0..2).map(|k|((p[k]-center[k])/radius[k]).powi(2)).sum::<f64>();
        self.nearest=if self.weight==0.{distance}else{self.nearest.min(distance)};
        self.xx+=gx*gx;self.yy+=gy*gy;self.xy+=gx*gy;self.weight+=weight;
        for k in 0..2{self.first[k]+=weight*p[k];self.second[k]+=weight*p[k]*p[k];}
    }
    fn observation(&self,corner:bool,center:[f64;2],radius:[f64;2])->Option<([f64;2],[f64;2])>{
        let total=self.weight;if !total.is_finite()||total<=0.{return None;}
        let strength=0.5*(self.xx+self.yy-(self.xx-self.yy).hypot(2.*self.xy));
        if corner&&strength<=f64::EPSILON*total{return None;}
        let mean=self.first.map(|v|v/total);
        let uncertainty=std::array::from_fn(|i|((self.second[i]/total-mean[i]*mean[i]).max(0.)+0.25).sqrt());
        if mean.iter().enumerate().any(|(i,v)|(v-center[i]).abs()>radius[i])||uncertainty.iter().enumerate().any(|(i,v)|*v>radius[i]+0.5){return None;}
        Some((mean,uncertainty))
    }
}
struct Image<'a>{w:usize,h:usize,area:usize,value:&'a[Value],handle:Value,digest:String,
    gradient_cache:std::cell::RefCell<Option<Vec<[f64;4]>>>,gradient_bytes:u64}

impl<'a> Image<'a>{
    fn open(reference:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let media=&reference["media"];let shape=rows(&media["shape"])?;
        if shape.len()!=4||shape[0]!=1||shape[1]!=4{return Err("E_SHAPE: actual RGBA reference features".into());}
        let (h,w)=(count(&shape[2])?,count(&shape[3])?);let area=w.checked_mul(h).filter(|n|*n>0).ok_or("E_LIMIT: actual reference raster")?;
        let value=rows(&media["values"])?;if value.len()!=area.checked_mul(4).ok_or("E_LIMIT: complete source raster tensor")?{return Err("E_SHAPE: actual original projection values".into());}
        let source=&reference["source"];let digest=source.get("sourceResourceSha256").or_else(||source.get("canonicalResourceSha256")).and_then(Value::as_str).filter(|v|v.len()==64&&v.bytes().all(|n|n.is_ascii_hexdigit())).ok_or("E_INTEGRITY: exact original reference digest")?.to_owned();
        let expected=source["projectionSha256"].as_str().ok_or("E_INTEGRITY: exact native source projection digest")?;
        b.reserve(4096)?;let mut hash=Sha256::new();let mut block=Vec::with_capacity(4096);
        for i in 0..area{if i%1024==0{b.charge(16*1024,c)?;}for channel in 0..4{let n=scalar(&value[channel*area+i])?;if !(-1.0..=1.0).contains(&n){return Err("E_NUMERIC: exact native reference intensity".into());}block.push(((n+1.)*127.5).round()as u8);}
            if block.len()==4096{hash.update(&block);block.clear();}}
        hash.update(&block);b.release(4096);if format!("{:x}",hash.finalize())!=expected{return Err("E_INTEGRITY: learned reference tensor differs from verified projected pixels".into());}
        let gradient_bytes=(area as u64).checked_mul(32).unwrap_or(u64::MAX);
        // Optional per-original cache, not a source resolution limit. Keep
        // enough physical room for the current anchor and shape fit.
        let (gradient_cache,gradient_bytes)=if gradient_bytes<=b.max_bytes.saturating_sub(b.live_bytes)/4{
            b.reserve(gradient_bytes)?;
            let mut data=Vec::new();if data.try_reserve_exact(area).is_ok(){data.resize(area,[f64::NAN;4]);(Some(data),gradient_bytes)}
            else{b.release(gradient_bytes);(None,0)}
        }else{(None,0)};
        Ok(Self{w,h,area,value,handle:source.clone(),digest,gradient_cache:std::cell::RefCell::new(gradient_cache),gradient_bytes})
    }
    fn sample(&self,x:usize,y:usize,alpha:bool)->f64{let i=y*self.w+x;let raw=|channel:usize|(self.value[channel*self.area+i].as_f64().unwrap()+1.)*0.5;
        if alpha{raw(3)}else{raw(3)*(0.2126*raw(0)+0.7152*raw(1)+0.0722*raw(2))}}
    fn gradient(&self,x:usize,y:usize,alpha:bool,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
        let mut cache=self.gradient_cache.borrow_mut();let lane=if alpha{2}else{0};
        if let Some(rows)=cache.as_ref(){let row=rows[y*self.w+x];if row[lane].is_finite(){b.charge(8,c)?;return Ok([row[lane],row[lane+1]]);}}
        b.charge(32,c)?;
        let g=[(self.sample(x+1,y,alpha)-self.sample(x-1,y,alpha))*0.5,(self.sample(x,y+1,alpha)-self.sample(x,y-1,alpha))*0.5];
        if let Some(rows)=cache.as_mut(){rows[y*self.w+x][lane..lane+2].copy_from_slice(&g);}
        Ok(g)
    }
    /// Learnable semantic prediction supplies a search location, not a
    /// calibrated probability. Actual local edge/corner evidence supplies
    /// position and spatial uncertainty. Unobserved/flat patches remain so.
    fn measure(&self,anchor:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;2],[f64;2])>>{
        if anchor["visibility"]!="visible"||self.w<3||self.h<3{return Ok(None);}
        let feature=anchor["feature"].as_str().ok_or("E_TYPE: actual visual anchor feature")?;
        if !matches!(feature,"edge"|"corner"|"alpha-boundary"){return Ok(None);}
        let alpha=feature=="alpha-boundary";let predicted=vector::<2>(&anchor["image"])?;let sigma=vector::<2>(&anchor["sigma"])?;
        if predicted.iter().any(|v|!(0.0..=1.0).contains(v))||sigma.iter().any(|v|*v<=0.||*v>1.){return Ok(None);}
        let size=[self.w as f64,self.h as f64];let center=std::array::from_fn::<_,2,_>(|i|predicted[i]*size[i]-0.5);
        let radius=std::array::from_fn::<_,2,_>(|i|(sigma[i]*size[i]).ceil().max(1.));
        let lo=std::array::from_fn::<_,2,_>(|i|(center[i]-radius[i]).floor().max(1.)as usize);
        let hi=std::array::from_fn::<_,2,_>(|i|(center[i]+radius[i]).ceil().min(size[i]-2.).max(0.)as usize);
        if lo[0]>hi[0]||lo[1]>hi[1]{return Ok(None);}
        let width=hi[0]-lo[0]+1;let height=hi[1]-lo[1]+1;
        let count=width.checked_mul(height).ok_or("E_LIMIT: actual source anchor window")?;
        let memory=(count as u64).checked_mul(40).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: actual connected anchor workspace")?;
        if memory>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
        b.with_live_scope(|b|{
            b.reserve(memory)?;
            let mut gradients=vec![[0.;2];count];
            for y in lo[1]..=hi[1]{for x in lo[0]..=hi[0]{
                let g=self.gradient(x,y,alpha,b,c)?;b.charge(16,c)?;
                gradients[(y-lo[1])*width+x-lo[0]]=g;

            }}
            let mut visited=vec![false;count];let mut modes=Vec::with_capacity(2);let mut stack=Vec::new();let mut members=Vec::new();
            stack.try_reserve_exact(count)?;members.try_reserve_exact(count)?;
            for start in 0..count{b.charge(1,c)?;if visited[start]||gradients[start]==[0.;2]{continue;}
                visited[start]=true;stack.push(start);members.clear();
                while let Some(at)=stack.pop(){b.charge(16,c)?;members.push(at);let x=at%width;let y=at/width;
                    for dy in y.saturating_sub(1)..=(y+1).min(height-1){for dx in x.saturating_sub(1)..=(x+1).min(width-1){
                        let i=dy*width+dx;if !visited[i]&&gradients[i]!=[0.;2]{visited[i]=true;stack.push(i);}
                    }}
                }
                b.charge((members.len()as u64).saturating_mul((members.len().max(1).ilog2()+1)as u64),c)?;
                members.sort_unstable();let mut local=Moments::default();
                for &at in &members{b.charge(16,c)?;local.add([(lo[0]+at%width)as f64,(lo[1]+at/width)as f64],gradients[at],center,radius);}
                if let Some(observed)=local.observation(feature=="corner",center,radius){
                    let candidate=(local.nearest,observed);
                    if modes.len()<2{modes.push(candidate);modes.sort_by(|a,z|a.0.total_cmp(&z.0));}
                    else if candidate.0<modes[1].0{modes[1]=candidate;modes.sort_by(|a,z|a.0.total_cmp(&z.0));}
                }
            }
            if modes.is_empty(){return Ok(None);}
            // Never average disconnected edges into a point which was not
            // present. Select only an unambiguous closest compatible mode.
            // A connected feature preserves the original raster-order sums.
            modes.sort_by(|a,z|a.0.total_cmp(&z.0));
            if modes.len()>1&&(modes[1].0-modes[0].0).abs()<=f64::EPSILON*modes[1].0.abs().max(1.){return Ok(None);}
            Ok(Some(modes[0].1))
        })
    }
}
fn unresolved(reason:&str,_asset:&Value,views:Value)->Value{json!({"state":"original-learned-proposal-retained","reason":reason,"asset":null,"views":views,
    "worldCalibrationEstablished":false,"independentGeometryVerified":false,"canonicalWrite":false})}
fn camera_policy(model:&str)->Value{let minimum=if model=="affine"{4}else{6};json!({
    "minimumFitAnchors":minimum,"minimumHeldoutAnchors":2,"maximumFitRmsSigma":3.,"maximumHeldoutRmsSigma":3.,"minimumDepth":1e-8,
    "iterations":8,"eigenSweeps":120,"eigenTolerance":1e-12,"rankTolerance":1e-10,"huberSigma":2.,
    "affine":{"minimum_fit_anchors":4,"minimum_heldout_anchors":2,"minimum_covariance_determinant":1e-12,"maximum_fit_rms":3.,"minimum_axis_separation":1e-5}})}
fn points(asset:&Value)->Result<BTreeMap<&str,&Vec<Value>>>{let mut out=BTreeMap::new();for component in rows(&asset["components"])?{let id=component["id"].as_str().ok_or("E_TYPE: actual decoded component identity")?;if out.insert(id,rows(&component["vertices"])?).is_some(){return Err("E_INTEGRITY: actual decoded component roster".into());}}Ok(out)}
fn project_error(asset:&Value,cameras:&[Value],observations:&[Value],partition:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let vertices=points(asset)?;let mut n=0usize;let mut error=0.;
    for row in observations.iter().filter(|v|v["partition"]==partition){b.charge(96,c)?;let p=vector::<3>(&vertices[row["component"].as_str().ok_or("E_TYPE: actual component")?][count(&row["vertex"])?])?;
        let matrix=&cameras[count(&row["view"])?]["matrix"];let m=[vector::<4>(&matrix[0])?,vector::<4>(&matrix[1])?,vector::<4>(&matrix[2])?];
        let h=m.map(|r|r[3]+(0..3).map(|i|r[i]*p[i]).sum::<f64>());if !h[2].is_finite()||h[2]<=1e-8{return Ok(None);}
        let measured=vector::<2>(&row["image"])?;let sigma=vector::<2>(&row["sigma"])?;
        if let Some(normal)=row.get("normal"){
            let normal=vector::<2>(normal)?;
            error+=((normal[0]*(h[0]/h[2]-measured[0])+normal[1]*(h[1]/h[2]-measured[1]))/sigma[0]).powi(2);n+=1;
        }else{error+=(0..2).map(|i|((h[i]/h[2]-measured[i])/sigma[i]).powi(2)).sum::<f64>();n+=2;}
    }Ok((n>0&&error.is_finite()).then(||(error/n as f64).sqrt()))
}
type PositionKey=[u64;3];
fn position_key(p:[f64;3])->PositionKey{p.map(|x|if x==0.{0}else{x.to_bits()})}
/// Retain actual exact boundary attachment while components stay separately
/// editable. A positional coincidence alone never licenses joining two
/// independent parts. Only the two uniquely reciprocal boundary edges of
/// two distinct components nominate their corresponding endpoint groups.
fn fit_policy(asset:&Value,observations:Vec<Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut low=[f64::INFINITY;3];let mut high=[f64::NEG_INFINITY;3];let mut protected=Vec::new();let mut seams=Vec::new();
    let mut equal=BTreeMap::<PositionKey,BTreeMap<&str,Vec<Value>>>::new();
    let mut boundary=BTreeMap::<[PositionKey;2],Vec<(&str,bool)>>::new();
    for component in rows(&asset["components"])?{let id=component["id"].as_str().ok_or("E_TYPE: actual proposed component")?;
        let data=rows(&component["vertices"])?;let faces=rows(&component["triangles"])?;
        b.reserve((data.len()as u64).checked_mul(240).and_then(|v|v.checked_add((faces.len()as u64).checked_mul(480)?)).ok_or("E_LIMIT: actual surface seam positions and edges")?)?;
        let mut keys=Vec::with_capacity(data.len());
        for (i,row) in data.iter().enumerate(){b.charge(48,c)?;let p=vector::<3>(row)?;for j in 0..3{low[j]=low[j].min(p[j]);high[j]=high[j].max(p[j]);}
            let key=position_key(p);keys.push(key);equal.entry(key).or_default().entry(id).or_default().push(json!({"component":id,"vertex":i}));}
        // A decoded editable morph is an independent basis, not a
        // static mesh. Without matching source morph correspondence, the
        // optional image fit retains its actual undeformed base.
        if component.get("morphTargets").or_else(||component.get("morph_targets")).and_then(Value::as_array).is_some_and(|v|!v.is_empty()){
            for i in 0..data.len(){b.reserve(128+id.len()as u64)?;protected.push(json!({"component":id,"vertex":i}));}
        }
        let mut incidence=BTreeMap::<[usize;2],(usize,[usize;2])>::new();
        for row in faces{let tri=vector_face(row,data.len())?;for i in 0..3{b.charge(32,c)?;
            let dir=[tri[i],tri[(i+1)%3]];let mut edge=dir;edge.sort_unstable();
            let entry=incidence.entry(edge).or_insert((0,dir));entry.0+=1;
        }}
        for (_,(n,e)) in incidence{if n!=1{continue;}let dir=[keys[e[0]],keys[e[1]]];if dir[0]==dir[1]{continue;}
            let mut undirected=dir;undirected.sort_unstable();boundary.entry(undirected).or_default().push((id,dir==undirected));}
        if let Some(req)=asset["surfaceConstruction"]["components"].as_array().and_then(|r|r.iter().find(|r|r["component"]==id)){
            let mut fixed=BTreeSet::new();for v in rows(&req["protectedVertices"])?{fixed.insert(count(v)?);}
            for feature in rows(&req["featureEdges"])?{for v in rows(&feature["vertices"])?{fixed.insert(count(v)?);}}
            if fixed.iter().any(|&v|v>=data.len()){return Err("E_SCOPE: actual source protected surface vertex".into());}
            protected.extend(fixed.into_iter().map(|i|json!({"component":id,"vertex":i})));
        }
    }
    let mut joins=BTreeMap::<PositionKey,Vec<(&str,&str)>>::new();
    for (ends,edges) in boundary{b.charge(16,c)?;if let [(a,d),(z,e)]=edges.as_slice(){if a!=z&&d!=e{
        for endpoint in ends{joins.entry(endpoint).or_default().push((a,z));}
    }}}
    for (key,mut by_component) in equal{let links=joins.remove(&key).unwrap_or_default();
        while let Some((&id,_))=by_component.first_key_value(){let mut stack=vec![id];let mut group=Vec::new();
            while let Some(id)=stack.pop(){let Some(values)=by_component.remove(id)else{continue;};group.extend(values);
                for &(a,z) in &links{b.charge(8,c)?;if a==id{stack.push(z);}else if z==id{stack.push(a);}}
            }
            if group.len()>1{seams.push(group);}
        }
    }
    let span=(high[0]-low[0]).hypot(high[1]-low[1]).hypot(high[2]-low[2]);if !span.is_finite()||span<=0.||!(span*span).is_finite()||span*span==0.{return Err("E_NUMERIC: actual proposed surface extent".into());}
    // Scale-relative numerical trust region, not a product resolution cap.
    // No metric measurement exists to authorize large deformations.
    Ok(json!({"iterations":32,"backtracking":12,"edgeWeight":0.01/(span*span),"priorWeight":0.001/(span*span),"huberSigma":2.,
        "minimumDepth":1e-8,"minimumDoubleArea":1e-14*span*span,"maximumStep":0.04*span,"maximumDisplacement":0.15*span,
        "gradientTolerance":1e-8/span,"maximumFitRmsSigma":3.,"maximumHeldoutRmsSigma":3.,"protected":protected,"seams":seams,"observations":observations}))
}
fn vector_face(v:&Value,n:usize)->Result<[usize;3]>{let row=rows(v)?;if row.len()!=3{return Err("E_TOPOLOGY: actual fit face".into());}
    let face=[count(&row[0])?,count(&row[1])?,count(&row[2])?];if face.iter().any(|i|*i>=n){return Err("E_SCOPE: actual fit face vertex".into());}Ok(face)}
fn contact_delta(original:&Value,candidate:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use crate::native_geometry::{Bvh,Triangle};
    let old=rows(&original["components"])?;let new=rows(&candidate["components"])?;
    if old.len()!=new.len(){return Err("E_SCOPE: unchanged editable component roster required".into());}
    if old.len()<2{return Ok(json!({"sameExactFaceContactIncidence":true,"oldExactCrossFaceContacts":0,"newExactCrossFaceContacts":0,
        "lostExactCrossFaceContacts":0,"introducedExactCrossFaceContacts":0,"physicalContactLawEstablished":false,"penetrationClassified":false,"continuousSweptContactEstablished":false}));}
    b.with_live_scope(|b|{
        let extent=old.iter().try_fold(0usize,|sum,part|->Result<usize>{sum.checked_add(rows(&part["triangles"])?.len()).ok_or_else(||"E_LIMIT: complete original cross-contact face roster".into())})?;
        let row=(2*std::mem::size_of::<Triangle>()+std::mem::size_of::<[usize;3]>()+std::mem::size_of::<usize>())as u64;
        b.reserve((extent as u64).checked_mul(row).ok_or("E_LIMIT: exact cross-component contact input")?)?;
        let mut source=Vec::<Triangle>::new();let mut target=Vec::<Triangle>::new();let mut faces=Vec::new();let mut domains=Vec::new();let mut base=0usize;
        source.try_reserve_exact(extent)?;target.try_reserve_exact(extent)?;faces.try_reserve_exact(extent)?;domains.try_reserve_exact(extent)?;
        for (domain,(a,z)) in old.iter().zip(new).enumerate(){
            let av=rows(&a["vertices"])?;let zv=rows(&z["vertices"])?;let tris=rows(&a["triangles"])?;
            if a["id"]!=z["id"]||av.len()!=zv.len()||a["triangles"]!=z["triangles"]{return Err("E_SCOPE: unchanged original component and face incidence required".into());}
            for row in tris{b.charge(48,c)?;let face=vector_face(row,av.len())?;
                source.push([vector(&av[face[0]])?,vector(&av[face[1]])?,vector(&av[face[2]])?]);
                target.push([vector(&zv[face[0]])?,vector(&zv[face[1]])?,vector(&zv[face[2]])?]);
                faces.push([base.checked_add(face[0]).ok_or("E_LIMIT: global geometry ordinal")?,base.checked_add(face[1]).ok_or("E_LIMIT: global geometry ordinal")?,base.checked_add(face[2]).ok_or("E_LIMIT: global geometry ordinal")?]);domains.push(domain);
            }
            base=base.checked_add(av.len()).ok_or("E_LIMIT: global geometry vertices")?;
        }
        // Preserve actual original face ordinals even when the candidate
        // relocates and is independently spatially partitioned.
        let a=Bvh::build(source.len(),8,|i|Ok(source[i]),b,c)?;
        let z=Bvh::build(target.len(),8,|i|Ok(target[i]),b,c)?;
        a.cross_contact_delta(&z,&faces,&domains,b,c)
    })
}
fn intersection_free(asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for component in rows(&asset["components"])?{let vertices=rows(&component["vertices"])?;let triangles=rows(&component["triangles"])?;
        if triangles.is_empty(){return Ok(false);}
        let ids=triangles.iter().map(|row|{let a=rows(row)?;if a.len()!=3{return Err("E_TOPOLOGY: actual fit face".into());}Ok([count(&a[0])?,count(&a[1])?,count(&a[2])?])}).collect::<Result<Vec<_>>>()?;
        if ids.iter().flatten().any(|v|*v>=vertices.len()){return Ok(false);}
        let tree=crate::native_geometry::Bvh::build(ids.len(),8,|i|Ok([vector(&vertices[ids[i][0]])?,vector(&vertices[ids[i][1]])?,vector(&vertices[ids[i][2]])?]),b,c)?;
        let max=ids.len().checked_mul(ids.len()).ok_or("E_LIMIT: complete actual fitted surface pair extent")?;
        let checked=tree.surface_intersections(&ids,max,1,b,c);b.release(tree.resident_bytes());if !checked?.1.is_empty(){return Ok(false);}
    }Ok(true)
}
/// A caller-selected reference set is a fitting scope, not a Character
/// identity assertion. Do not mix it with canonical Character groups or
/// unrelated owner selections in a single camera fit.
pub(super) fn same_reference_group(refs:&[Value])->bool{
    let Some(first)=refs.first().map(|r|&r["source"])else{return false};
    let owner=|source:&Value|source["sourceRole"]=="owner-selected-original"&&source["canonicalAuthorityCreated"]==false&&
        source.get("characterSha256").is_none()&&source["ownerReferenceSetSha256"].as_str().is_some_and(|v|v.len()==64&&v.bytes().all(|c|c.is_ascii_hexdigit()));
    if owner(first){
        return refs.iter().all(|r|owner(&r["source"])&&r["source"]["ownerReferenceSetSha256"]==first["ownerReferenceSetSha256"]);
    }
    first["characterSha256"].as_str().is_some()&&refs.iter().all(|r|r["source"]["characterSha256"]==first["characterSha256"]&&!owner(&r["source"]))
}
/// Combine actual completed acquired local-view pages, never invent a
/// missing anchor, reuse a local ordinal as a different original, or turn
/// a partially decoded extra page into full source coverage.
fn merge_reference_pages(decoded:&Value,expected:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let leading=count(&decoded["leadingCount"])?;
    let supplemental=rows(&decoded["supplemental"])?;
    if leading==0||leading.checked_add(supplemental.len())!=Some(expected){return Ok(None)}
    fn observed_views(result:&Value)->Option<&Vec<Value>>{
        if result["complete"]!=true{return None}
        result["values"].as_array()?.first()?.get("value")?.get("views")?.as_array()
    }
    let Some(base)=observed_views(&decoded["leading"]).filter(|v|v.len()==leading)else{return Ok(None)};
    let mut unique=BTreeSet::new();let mut merged=Vec::new();
    for view in base{
        let index=count(&view["view"])?;
        if index>=leading||!unique.insert(index){return Ok(None)}
        b.charge(128,c)?;b.reserve(crate::native_program::value_bytes(view,b.max_bytes,0)?)?;
        merged.push(view.clone());
    }
    for(i,result)in supplemental.iter().enumerate(){
        b.charge(128,c)?;
        let Some(page)=observed_views(result).filter(|v|v.len()==1&&v[0]["view"]==0)else{return Ok(None)};
        b.reserve(crate::native_program::value_bytes(&page[0],b.max_bytes,0)?)?;
        let mut view=page[0].clone();view["view"]=json!(leading+i);merged.push(view);
    }
    Ok(Some(json!({"values":[{"value":{"views":merged}}]})))
}
/// Native fit consumes only acquired proposals over the actual proposed
/// topology. No external camera/geometry measurements enter this route.
pub(super) fn refine(asset:&Value,references:&Value,decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        let refs=rows(references)?;if refs.len()<3{return Ok(unresolved("fewer-than-three-distinct-fit-and-heldout-views",asset,json!([])));}
        let merged;
        let decoded=if decoded["schema"]=="asterion.e03-paged-correspondence/1"{
            merged=merge_reference_pages(decoded,refs.len(),b,c)?;
            let Some(value)=merged.as_ref()else{return Ok(unresolved("incomplete-acquired-supplemental-view-pages",asset,json!([])))};
            value
        }else{decoded};
        if !same_reference_group(refs){
            if refs.iter().all(|r|r["source"]["characterSha256"].as_str().is_some()){
                return multicharacter::refine(asset,refs,decoded,b,c);
            }
            return Ok(unresolved("distinct-or-unbound-owner-and-character-reference-groups",asset,json!([])));
        }
        let Some(proposal)=decoded["values"].as_array().and_then(|rows|rows.first()).map(|r|&r["value"])else{return Ok(unresolved("acquired-correspondence-did-not-decode",asset,json!([])));};
        let views=rows(&proposal["views"])?;if views.len()!=refs.len(){return Ok(unresolved("incomplete-acquired-view-roster",asset,json!([])));}
        let vertices=points(asset)?;let mut unique_views=BTreeSet::new();let mut unique_sources=BTreeSet::new();let mut measurements=Vec::new();let mut occupied_anchors=BTreeMap::<usize,BTreeSet<(String,usize)>>::new();
        for view in views{let index=count(&view["view"])?;if index>=refs.len()||!unique_views.insert(index){return Ok(unresolved("invalid-acquired-view-identity",asset,json!([])));}
            let image=Image::open(&refs[index],b,c)?;if !unique_sources.insert(image.digest.clone()){return Ok(unresolved("repeated-signed-original-reference",asset,json!([])));}
            let mut unique=BTreeSet::new();let mut supported=Vec::new();
            for anchor in rows(&view["anchors"])?{b.charge(32,c)?;let component=anchor["component"].as_str().ok_or("E_TYPE: acquired actual component")?;
                let vertex=count(&anchor["vertex"])?;let Some(point)=vertices.get(component).and_then(|r|r.get(vertex))else{continue};if !unique.insert((component,vertex)){continue;}
                if let Some((pixel,sigma))=image.measure(anchor,b,c)?{b.reserve(512+component.len()as u64)?;supported.push(json!({"component":component,"vertex":vertex,"point":point,"image":pixel,"sigma":sigma}));}
            }
            // Stable geometric anchor partition independent of predicted
            // confidence/output order: camera-fit, camera-check and shape
            // evidence are mutually exclusive inside every source view.
            supported.sort_by(|a,z|a["component"].as_str().cmp(&z["component"].as_str()).then(a["vertex"].as_u64().cmp(&z["vertex"].as_u64())));
            occupied_anchors.insert(index,supported.iter().map(|v|Ok((v["component"].as_str().ok_or("E_TYPE: actual occupied reference anchor")?.to_owned(),count(&v["vertex"])?))).collect::<Result<BTreeSet<_>>>()?);
            let mut camera_fit=Vec::new();let mut camera_check=Vec::new();let mut shape_rows=Vec::new();
            for (i,row) in supported.into_iter().enumerate(){match i%4{0=>camera_check.push(row),1=>shape_rows.push(row),_=>camera_fit.push(row)}}
            // No gradient planes survive the actual per-view sampling.
            image.gradient_cache.borrow_mut().take();b.release(image.gradient_bytes);
            let model=view["model"].as_str().ok_or("E_TYPE: actual acquired camera family")?;
            let policy=camera_policy(model);let camera=b.with_live_scope(|b|super::camera_fit::fit(&json!(camera_fit),&json!(camera_check),model,&policy,b,c))?;
            b.reserve(crate::native_program::value_bytes(&camera,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            measurements.push((index,image.handle,image.digest,camera,shape_rows,camera_fit.len(),camera_check.len()));
        }
        measurements.sort_by_key(|row|row.0);let usable=measurements.iter().filter(|row|row.3["state"]=="fitted"&&!row.4.is_empty()).count();
        let summary=measurements.iter().map(|row|json!({"view":row.0,"source":row.1,"camera":row.3,"cameraFitAnchors":row.5,"cameraCheckAnchors":row.6,"disjointShapeAnchors":row.4.len()})).collect::<Vec<_>>();
        if usable<3{return Ok(unresolved("insufficient-measured-and-independently-checked-camera-views",asset,json!(summary)));}
        // Hold out one whole resolved view, fixed before the shape solve.
        // No camera-fitting/checking anchor enters its shape evidence.
        let mut cameras=Vec::new();let mut sources=Vec::new();let mut observations=Vec::new();let mut source_indices=Vec::new();
        for (original_view,handle,digest,camera,shape,_,_) in measurements.into_iter().filter(|row|row.3["state"]=="fitted"&&!row.4.is_empty()){
            let index=cameras.len();let mut camera=camera;camera["source"]=handle.clone();camera["origin"]=json!("acquired-image-proposed-camera");
            cameras.push(camera);sources.push(json!({"handle":handle,"sha256":digest}));source_indices.push(original_view);
            for mut row in shape{row["view"]=json!(index);row["partition"]=json!(if index==usable-1{"heldout"}else{"fit"});observations.push(row);}
        }
        let (Some(prior_point_fit),Some(prior_held))=(project_error(asset,&cameras,&observations,"fit",b,c)?,project_error(asset,&cameras,&observations,"heldout",b,c)?)else{return Ok(unresolved("original-learned-proposal-has-no-finite-checked-projection",asset,json!(summary)));};
        // The camera/shape anchor partition is frozen before deriving
        // additional actual cutout constraints. Never use a heldout image
        // to propose contour rows or reuse any camera anchor vertex.
        let mut silhouettes=Vec::new();let mut silhouette_memory=0u64;
        let work_limit=b.max_work;b.max_work=b.work.saturating_add(work_limit.saturating_sub(b.work)/4);
        let silhouette_result=(||->Result<()>{
            for(view,&original)in source_indices.iter().enumerate(){
                if let Some(evidence)=silhouette::measure(asset,&refs[original],&cameras[view],view,view+1==usable,&occupied_anchors[&original],b,c)?{
                    let held=evidence.rows.iter().try_fold(0u64,|sum,row|->Result<u64>{Ok(sum.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or("E_LIMIT: actual contour observation memory")?)})?;
                    let held=held.checked_add((evidence.edges.capacity()as u64).checked_mul(std::mem::size_of::<silhouette::EdgeObservation>()as u64).ok_or("E_LIMIT: actual retained edge evidence")?).ok_or("E_LIMIT: retained silhouette evidence")?;
                    let held=held.checked_add(crate::native_program::value_bytes(&evidence.proof,b.max_bytes,0)?).ok_or("E_LIMIT: retained original coverage proof")?;
                    if held>b.max_bytes.saturating_sub(b.live_bytes){break;}
                    b.reserve(held)?;silhouette_memory=silhouette_memory.checked_add(held).ok_or("E_LIMIT: retained silhouette observations")?;silhouettes.push(evidence);
                }
            }Ok(())
        })();b.max_work=work_limit;
        match silhouette_result{Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>{silhouettes.clear();b.release(silhouette_memory);silhouette_memory=0;},Err(e)=>return Err(e),Ok(())=>{}}
        let contour_enabled=silhouettes.iter().any(|s|s.view+1==usable)&&silhouettes.iter().filter(|s|s.view+1!=usable&&!s.rows.is_empty()).count()>=2;
        // A separate fit-only source topology proposal can introduce
        // additional geometric degrees of freedom along an actual coarse
        // edge when multiple independent originals disagree with its
        // interpolated contour. The initial bind surface remains identical.
        let mut detail=None;
        if contour_enabled{
            let work_limit=b.max_work;b.max_work=b.work.saturating_add(work_limit.saturating_sub(b.work)/4);
            let proposed=b.with_live_scope(|b|reference_detail::refine(asset,&silhouettes,b,c));b.max_work=work_limit;
            match proposed{
                Ok(Some(value))=>{
                    let memory=crate::native_program::value_bytes(&value.asset,b.max_bytes,0)?;
                    let extra=value.rows.iter().try_fold(0u64,|sum,row|->Result<u64>{sum.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or_else(||"E_LIMIT: actual retained fine geometry rows".into())})?;
                    if memory.checked_add(extra.saturating_mul(2)).is_some_and(|n|n<=b.max_bytes.saturating_sub(b.live_bytes)){b.reserve(memory+extra*2)?;detail=Some(value);}
                },
                Ok(None)=>{},
                Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>{},
                Err(e)=>return Err(e),
            }
        }
        let fit_asset=detail.as_ref().map_or(asset,|d|&d.asset);
        let point_observations=if contour_enabled{
            let memory=observations.iter().try_fold(0u64,|sum,row|->Result<u64>{Ok(sum.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or("E_LIMIT: retained independent point observations")?)})?;
            b.reserve(memory.checked_add(silhouette_memory).ok_or("E_LIMIT: actual combined contour observations")?)?;
            let prior=observations.clone();
            for evidence in &silhouettes{
                // Normalize density of the actual silhouette contour bank
                // against this source's independently acquired point rows.
                // Mesh tessellation alone must not overwhelm point evidence.
                let point_rows=prior.iter().filter(|r|r["view"]==evidence.view&&r["partition"]=="fit").count().max(1);
                let detail_rows=detail.as_ref().map_or(0,|d|d.rows.iter().filter(|r|r["view"]==evidence.view).count());
                let sigma=((evidence.rows.len()+detail_rows)as f64/point_rows as f64).sqrt().max(1.);
                for row in &evidence.rows{let mut row=row.clone();row["sigma"]=json!([sigma,sigma]);observations.push(row);}
                if let Some(detail)=&detail{for row in detail.rows.iter().filter(|r|r["view"]==evidence.view){
                    let mut row=row.clone();row["sigma"]=json!([sigma,sigma]);observations.push(row);
                }}
            }
            Some(prior)
        }else{silhouettes.clear();b.release(silhouette_memory);None};
        let Some(prior_fit)=project_error(fit_asset,&cameras,&observations,"fit",b,c)?else{return Ok(unresolved("unresolved-original-contour-projection",asset,json!(summary)));};
        let request=fit_policy(fit_asset,observations,b,c)?;
        let fitted=match b.with_live_scope(|b|super::surface_fit::fit_reference_contact(fit_asset,&json!(cameras),&json!(sources),&request,b,c)){
            Ok(value)=>value,Err(e) if e.to_string().starts_with("E_GEOMETRY:")||e.to_string().starts_with("E_TOPOLOGY:")=>return Ok(unresolved("numerical-shape-fit-unresolved",asset,json!(summary))),Err(e)=>return Err(e)};
        b.reserve(crate::native_program::value_bytes(&fitted,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let improvement=fitted["state"]=="fitted"&&fitted["fitRmsSigma"].as_f64().is_some_and(|x|x<prior_fit)&&fitted["heldoutRmsSigma"].as_f64().is_some_and(|x|x<prior_held)&&
            fitted["pointSupport"].as_array().is_some_and(|rows|rows.iter().any(|row|row["supportedVertices"].as_u64().unwrap_or(0)>0));
        if !improvement{let mut result=unresolved("independent-shape-error-did-not-improve",asset,json!(summary));
            if let Some(proof)=fitted.get("contactCorrection"){result["contactCorrection"]=proof.clone();}return Ok(result); }
        let candidate=&fitted["asset"];
        if let Some(point_observations)=point_observations{
            let point_fit=project_error(candidate,&cameras,&point_observations,"fit",b,c)?;
            if !point_fit.is_some_and(|value|value<prior_point_fit){return Ok(unresolved("source-contour-proposal-did-not-improve-existing-point-fit",asset,json!(summary)));}
        }
        let mut silhouette_rows=Vec::new();
        if contour_enabled{
            // Strictly independent whole-source comparison. The heldout
            // original never proposed a contour normal or modified cameras.
            let work_limit=b.max_work;b.max_work=b.work.saturating_add(work_limit.saturating_sub(b.work)/3);
            let checked=(||->Result<bool>{
                for evidence in &silhouettes{
                    let Some(mut row)=silhouette::evaluate(evidence,candidate,&refs[source_indices[evidence.view]],&cameras[evidence.view],b,c)?else{return Ok(false)};
                    row["heldout"]=json!(evidence.view+1==usable);
                    let a=scalar(&row["originalRelativeSilhouetteError"])?;let z=scalar(&row["refinedRelativeSilhouetteError"])?;
                    silhouette_rows.push(row);
                    if z>a{return Ok(false);}
                }
                Ok(true)
            })();b.max_work=work_limit;
            let passed=match checked{Ok(v)=>v,Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>false,Err(e)=>return Err(e)};
            if !passed{let mut result=unresolved("whole-original-observed-silhouette-did-not-preserve-observed-shape",asset,json!(summary));result["wholeObjectSilhouette"]=json!({"views":silhouette_rows,"heldoutExcludedFromFitting":true});return Ok(result);}
        }
        if !intersection_free(candidate,b,c)?{return Ok(unresolved("proposed-shape-refinement-has-self-intersection",asset,json!(summary)));}
        // The contact guard already checked the exact final vertex bank
        // before heldout evaluation. Final shading transport changes no
        // vertices, so reuse the actual independent contact receipt.
        let contacts=if let Some(proof)=fitted.get("contactCorrection"){proof["finalDelta"].clone()}else{contact_delta(fit_asset,candidate,b,c)?};
        if contacts["sameExactFaceContactIncidence"]!=true{let mut result=unresolved("reference-refit-changed-exact-cross-component-contact-incidence",asset,json!(summary));result["crossComponentContactDelta"]=contacts;return Ok(result);}
        let mut result=fitted;
        let point_support=result.as_object_mut().unwrap().remove("pointSupport").unwrap_or(Value::Null);
        let rig=reference_rig::refine(fit_asset,&mut result["asset"],&point_support,b,c)?;
        result["pointSupport"]=point_support;
        if !rig.is_null(){result["sourceRigTransport"]=rig;}
        if let Some(detail)=&detail{
            let improved=silhouette_rows.iter().any(|r|r["heldout"]==true&&r["refinedRelativeSilhouetteError"].as_f64().zip(r["originalRelativeSilhouetteError"].as_f64()).is_some_and(|(z,a)|z<a));
            let moved=detail.inserted.iter().filter(|&&(component,vertex)|result["asset"]["components"][component]["vertices"][vertex]!=detail.asset["components"][component]["vertices"][vertex]).count();
            let protected=if improved{reference_detail::protect(&mut result["asset"],detail)?}else{0};
            let mut receipt=detail.receipt.clone();receipt["movedDetailVertices"]=json!(moved);receipt["preservedDuringLaterRemeshing"]=json!(protected);
            receipt["heldoutWholeSilhouetteImproved"]=json!(improved);receipt["independentPointMetricDepthEstablished"]=json!(false);
            result["sourceFineGeometrySubdivision"]=receipt;
        }
        // The accepted fitted surface and its existing camera/evidence
        // partitions also nominate actual material context. No new source
        // projection or camera inference is needed.
        let material=reference_material::refine(&mut result["asset"],refs,&cameras,&sources,b,c)?;
        if !material.is_null(){result["sourceMaterialContextRefinement"]=material;}
        let texture_cameras=if result["effectiveCameras"].is_array(){result["effectiveCameras"].clone()}else{json!(cameras)};
        result["textureSources"]=json!({"schema":"asterion.e03-reference-texture-sources/1","cameras":texture_cameras,"sources":sources});
        result["state"]=json!("reference-reprojection-improved-candidate");result["views"]=json!(summary);
        if refs[0]["source"]["sourceRole"]=="owner-selected-original"{
            result["ownerReferenceFitScope"]=json!({"ownerReferenceSetSha256":refs[0]["source"]["ownerReferenceSetSha256"],"canonicalAuthorityCreated":false,"subjectIdentityEstablished":false});
        }
        if contour_enabled{
            let opaque=silhouette_rows.iter().filter(|v|v["coverageBasis"]=="observed-separable-opaque-rgb-region").count();
            result["wholeObjectSilhouette"]=json!({"schema":if opaque==0{"asterion.e03-whole-object-alpha-contour/1"}else{"asterion.e03-whole-object-source-contour/2"},"views":silhouette_rows,"actualOpaqueSourceViews":opaque,
            "heldoutExcludedFromFitting":true,"cameraAnchorsReusedAsContourRows":false,"contourNormalOnly":true,
            "wholeProjectedTriangleUnionMeasured":true,"unknownOpaqueBackgroundSegmented":false,"semanticForegroundEstablished":false,"metricDepthOrCanonicalGeometryEstablished":false});}
        if contour_enabled{result["originalPointFitRmsSigma"]=json!(prior_point_fit);}
        result["originalFitRmsSigma"]=json!(prior_fit);result["originalHeldoutRmsSigma"]=json!(prior_held);result["worldCalibrationEstablished"]=json!(false);
        result["independentGeometryVerified"]=json!(false);result["pointSupportScope"]=json!("heldout inferred-camera image geometry; no metric calibration, surface visibility or canonical truth established");
        result["withinComponentSelfIntersectionChecked"]=json!(true);result["crossComponentContactPreservationVerified"]=json!(false);result["exactCrossComponentFaceContactIncidencePreserved"]=json!(true);result["crossComponentContactDelta"]=contacts;result["disjointCameraAndShapeRows"]=json!(true);result["heldoutViewExcludedFromShapeFit"]=json!(true);Ok(result)
    })?;let memory=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(memory)?;Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn disconnected_edges_never_average_into_blank_space_and_reuse_actual_gradients()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);let(w,h)=(20usize,12usize);let area=w*h;
        // Two equally strong vertical boundaries; midpoint is flat.
        let mut v=vec![-1.;4*area];
        for y in 0..h{for x in 0..w{let i=y*w+x;for k in 0..3{v[k*area+i]=if (5..15).contains(&x){1.}else{-1.};}v[3*area+i]=1.;}}
        let mut hash=Sha256::new();for i in 0..area{for k in 0..4{hash.update([((v[k*area+i]+1f64)*127.5).round()as u8]);}}
        let r=json!({"media":{"shape":[1,4,h,w],"values":v},"source":{"sourceResourceSha256":"a".repeat(64),"projectionSha256":format!("{:x}",hash.finalize())}});
        let image=Image::open(&r,&mut b,&c)?;
        let q=|x:f64|json!({"visibility":"visible","feature":"edge","image":[(x+0.5)/w as f64,0.5],"sigma":[0.5,0.3]});
        assert!(image.measure(&q(9.5),&mut b,&c)?.is_none());
        let left=image.measure(&q(5.),&mut b,&c)?.expect("actual left source edge");assert!((left.0[0]-4.5).abs()<1e-12);
        let right=image.measure(&q(14.),&mut b,&c)?.expect("actual right source edge");assert!((right.0[0]-14.5).abs()<1e-12);
        let start=b.work;let repeated=image.measure(&q(5.),&mut b,&c)?.unwrap();let cached=b.work-start;
        image.gradient_cache.borrow_mut().take();b.release(image.gradient_bytes);
        let start=b.work;let uncached=image.measure(&q(5.),&mut b,&c)?.unwrap();let cold=b.work-start;
        assert_eq!(left,repeated);assert_eq!(repeated,uncached);assert!(cached<cold);
        println!("actual edge x={} versus {}, cached work {} vs {}",left.0[0],right.0[0],cached,cold);Ok(())
    }
    #[test]fn contact_directed_active_set_preserves_supported_unaffected_shape_before_heldout()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let source=json!({"components":[
          {"id":"base","vertices":[[0.,0.,2.],[1.,0.,2.],[0.,1.,2.]],"triangles":[[0,1,2]],"uvs":[[0,0],[1,0],[0,1]]},
          {"id":"coat","vertices":[[0.2,0.2,2.06],[0.6,0.2,2.06],[0.2,0.6,2.06]],"triangles":[[0,1,2]],"uvs":[[0,1],[1,1],[0,0]]},
          {"id":"detail","vertices":[[2.,0.,2.],[2.5,0.,2.],[2.,0.5,2.]],"triangles":[[0,1,2]],"uvs":[[1,1],[1,0],[0,0]]}]});
        let truth=[[[0.,0.,2.],[1.,0.,2.],[0.,1.,2.]],[[0.2,0.2,1.98],[0.6,0.2,2.06],[0.2,0.6,2.06]],
            [[2.10,0.12,2.15],[2.60,0.12,2.15],[2.10,0.62,2.15]]];
        let cameras:[[[f64;4];3];3]=[
          [[1.,0.4,0.2,0.],[0.2,1.,-0.1,0.],[0.,0.,0.,1.]],
          [[0.35,0.1,1.,0.],[0.8,-0.4,0.35,0.],[0.,0.,0.,1.]],
          [[0.6,0.2,-0.3,0.],[0.1,0.7,0.5,0.],[0.,0.,0.,1.]]];
        let camera_values=json!((0..3).map(|i|json!({"source":i,"matrix":cameras[i],"origin":"explicit-source-calibration"})).collect::<Vec<_>>());
        let sources=json!((0..3).map(|i|json!({"handle":i,"sha256":format!("{:064x}",i+1)})).collect::<Vec<_>>());
        let mut obs=Vec::new();for (i,camera) in cameras.iter().enumerate(){for (j,points) in truth.iter().enumerate(){for (k,p) in points.iter().enumerate(){
            let image=[0,1].map(|r|camera[r][3]+(0..3).map(|a|camera[r][a]*p[a]).sum::<f64>());
            obs.push(json!({"component":(["base","coat","detail"][j]),"vertex":k,"view":i,"image":image,"sigma":[0.05,0.05],"partition":if i<2{"fit"}else{"heldout"}}));
        }}}
        let prior=project_error(&source,camera_values.as_array().unwrap(),&obs,"heldout",&mut b,&cancel)?.unwrap();
        let request=fit_policy(&source,obs,&mut b,&cancel)?;
        // The old complete source fit improves the image but introduces
        // actual contact between two independent editable parts.
        let first=super::super::surface_fit::fit(&source,&camera_values,&sources,&request,&mut b,&cancel)?;
        assert_eq!(first["state"],"fitted");let bad=contact_delta(&source,&first["asset"],&mut b,&cancel)?;
        assert!(bad["introducedExactCrossFaceContacts"].as_u64().unwrap()>0);
        // Correct only the actual changed contact faces, retain the
        // unrelated learned detail and transported authored shading.
        let result=super::super::surface_fit::fit_reference_contact(&source,&camera_values,&sources,&request,&mut b,&cancel)?;
        assert_eq!(result["state"],"fitted","{result}");let proof=&result["contactCorrection"];
        assert_eq!(proof["correctionRounds"],1);assert_eq!(proof["newlyProtectedVertices"],6);
        assert!(proof["retainedWarmStartVertexSamples"].as_u64().unwrap()>=3);
        assert_eq!(proof["wholeShapeWarmStartResets"],0);assert_eq!(proof["candidateBvhRefits"],2);
        assert_eq!(proof["triangulatedInitializationRuns"],1);assert_eq!(proof["heldoutUsedForCorrection"],false);
        assert_eq!(proof["finalDelta"]["sameExactFaceContactIncidence"],true);
        let corrected=&result["asset"];for i in 0..2{assert_eq!(corrected["components"][i]["vertices"],source["components"][i]["vertices"]);}
        assert_ne!(corrected["components"][2]["vertices"],source["components"][2]["vertices"]);
        for i in 0..3{assert_eq!(corrected["components"][i]["uvs"],source["components"][i]["uvs"]);assert_eq!(corrected["components"][i]["triangles"],source["components"][i]["triangles"]);}
        let held=result["heldoutRmsSigma"].as_f64().unwrap();assert!(held<prior);println!("contact correction retained independent heldout {prior} -> {held}; {proof}");
        // Hidden shape observations cannot select a correction. With the
        // same fit source, replacing only heldout observations must leave
        // the actual active-set/geometric correction proof unchanged.
        let mut changed=request.clone();
        for row in changed["observations"].as_array_mut().unwrap().iter_mut().filter(|v|v["partition"]=="heldout"){
            row["image"][0]=json!(row["image"][0].as_f64().unwrap()+100.);
        }
        let rejected=super::super::surface_fit::fit_reference_contact(&source,&camera_values,&sources,&changed,&mut Budget::new(1<<29,1<<31),&cancel)?;
        assert_eq!(rejected["state"],"unresolved");assert_eq!(rejected["contactCorrection"],*proof);assert!(rejected["asset"].is_null());Ok(())
    }
    #[test]fn exact_boundary_attachment_groups_distinct_editable_parts_but_not_point_only_contact()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=json!({"components":[
          {"id":"top","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]]},
          {"id":"bottom","vertices":[[1.,0.,0.],[0.,0.,0.],[1.,-1.,0.]],"triangles":[[0,1,2]]},
          {"id":"separate","vertices":[[0.,0.,0.],[-1.,0.,1.],[-1.,1.,1.]],"triangles":[[0,1,2]]}]});
        let policy=fit_policy(&source,vec![],&mut b,&cancel)?;
        let groups=rows(&policy["seams"])?;assert_eq!(groups.len(),2);
        assert!(groups.iter().all(|g|g.as_array().unwrap().len()==2&&g.as_array().unwrap().iter().all(|v|v["component"]!="separate")));
        let mut moved=source.clone();
        for v in moved["components"].as_array_mut().unwrap().iter_mut().take(2){
            for vertex in v["vertices"].as_array_mut().unwrap(){vertex[2]=json!(0.1);}
        }
        let delta=contact_delta(&source,&moved,&mut b,&cancel)?;
        assert_eq!(delta["lostExactCrossFaceContacts"],2);assert_eq!(delta["introducedExactCrossFaceContacts"],0);
        // Translation of all three parts preserves the exact face pair
        // incidence while all original ordinal/UV/skin rosters stay put.
        let mut together=source.clone();for comp in together["components"].as_array_mut().unwrap(){
            for vertex in comp["vertices"].as_array_mut().unwrap(){vertex[2]=json!(vertex[2].as_f64().unwrap()+0.25);}
        }
        let retained=contact_delta(&source,&together,&mut b,&cancel)?;
        assert_eq!(retained["sameExactFaceContactIncidence"],true);assert_eq!(retained["oldExactCrossFaceContacts"],3);
        Ok(())
    }
    #[test]fn coupled_native_fit_moves_exact_shared_boundary_without_merging_material_parts()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=json!({"components":[
          {"id":"top","vertices":[[0.,0.,2.],[1.,0.,2.],[0.,1.,2.]],"triangles":[[0,1,2]],"uvs":[[0,0],[1,0],[0,1]],"weights":[]},
          {"id":"bottom","vertices":[[1.,0.,2.],[0.,0.,2.],[1.,-1.,2.]],"triangles":[[0,1,2]],"uvs":[[0,1],[1,1],[0,0]],"weights":[]}]});
        let truth=[[[0.03,0.,2.04],[1.08,-0.025,2.035],[0.02,1.055,1.97]],[[1.08,-0.025,2.035],[0.03,0.,2.04],[1.07,-1.04,2.05]]];
        let cameras:[[[f64;4];3];3]=[
          [[1.,0.4,0.2,0.],[0.2,1.,-0.1,0.],[0.,0.,0.,1.]],
          [[0.35,0.1,1.,0.],[0.8,-0.4,0.35,0.],[0.,0.,0.,1.]],
          [[0.6,0.2,-0.3,0.],[0.1,0.7,0.5,0.],[0.,0.,0.,1.]]];
        let camera_values=json!((0..3).map(|i|json!({"source":i,"matrix":cameras[i],"origin":"explicit-source-calibration"})).collect::<Vec<_>>());
        let sources=json!((0..3).map(|i|json!({"handle":i,"sha256":format!("{:064x}",i+1)})).collect::<Vec<_>>());
        let mut obs=Vec::new();for (i,camera) in cameras.iter().enumerate(){for (j,points) in truth.iter().enumerate(){for (k,p) in points.iter().enumerate(){
            let image=[0,1].map(|r|camera[r][3]+(0..3).map(|a|camera[r][a]*p[a]).sum::<f64>());
            obs.push(json!({"component":if j==0{"top"}else{"bottom"},"vertex":k,"view":i,"image":image,"sigma":[0.01,0.01],"partition":if i<2{"fit"}else{"heldout"}}));
        }}}
        let request=fit_policy(&source,obs,&mut b,&cancel)?;
        let result=super::super::surface_fit::fit(&source,&camera_values,&sources,&request,&mut b,&cancel)?;
        assert_eq!(result["state"],"fitted");let asset=&result["asset"];
        assert_ne!(asset["components"][0]["vertices"][0],source["components"][0]["vertices"][0]);
        assert_eq!(asset["components"][0]["vertices"][0],asset["components"][1]["vertices"][1]);
        assert_eq!(asset["components"][0]["vertices"][1],asset["components"][1]["vertices"][0]);
        for i in 0..2{assert_eq!(asset["components"][i]["uvs"],source["components"][i]["uvs"]);assert_eq!(asset["components"][i]["triangles"],source["components"][i]["triangles"]);}
        let delta=contact_delta(&source,asset,&mut b,&cancel)?;assert_eq!(delta["sameExactFaceContactIncidence"],true);assert_eq!(delta["oldExactCrossFaceContacts"],1);
        assert!(result["heldoutRmsSigma"].as_f64().unwrap()<0.1);Ok(())
    }
    #[test]fn independent_cross_component_face_pairs_detect_new_intersection_without_welding()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let a=json!({"components":[{"id":"base","vertices":[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]],"triangles":[[0,1,2]]},
            {"id":"coat","vertices":[[0.2,0.2,0.2],[0.8,0.2,0.2],[0.2,0.8,0.2]],"triangles":[[0,1,2]]}]});
        let mut z=a.clone();z["components"][1]["vertices"][0][2]=json!(-0.2);
        let delta=contact_delta(&a,&z,&mut b,&cancel)?;
        assert_eq!(delta["introducedExactCrossFaceContacts"],1);assert_eq!(delta["lostExactCrossFaceContacts"],0);
        assert_eq!(delta["firstIntroduced"],json!([0,1]));assert_eq!(delta["penetrationClassified"],false);Ok(())
    }
    fn original()->(Value,Vec<[f64;3]>){
        let points=(0..16).map(|i|{let x=(i%4)as f64;let y=(i/4)as f64;[x,y,((i%4)*(i/4)+i%4+2*(i/4)) as f64%5.*0.3]}).collect::<Vec<_>>();
        let mut triangles=Vec::new();for y in 0..3{for x in 0..3{let i=y*4+x;triangles.push([i,i+1,i+5]);triangles.push([i,i+5,i+4]);}}
        let asset=json!({"components":[{"id":"panel","vertices":points,"triangles":triangles,"uvs":(0..16).map(|i|[(i%4)as f64/3.,(i/4)as f64/3.]).collect::<Vec<_>>(),"weights":[],"joint_indices":[]}],
            "surfaceConstruction":{"components":[{"component":"panel","protectedVertices":[],"featureEdges":[]}]}});
        (asset,points)
    }
    fn evidence(points:&[[f64;3]])->Result<(Value,Value)>{
        let mut refs=Vec::new();let mut views=Vec::new();let w=96usize;let h=96usize;let area=w*h;
        let cameras:[[[f64;4];2];3]=[[[16.,0.,0.,20.],[0.,16.,0.,20.]],[[14.,0.,7.,20.],[0.,16.,3.,20.]],[[15.,3.,-6.,27.],[-3.,15.,8.,27.]]];
        for (index,camera) in cameras.iter().enumerate(){
            let mut rgba=vec![0u8;area*4];for pixel in rgba.chunks_exact_mut(4){pixel[3]=255;}
            let mut anchors=Vec::new();for (i,&p) in points.iter().enumerate(){let mut p=p;if i%4==1{p[0]+=0.18;p[1]-=0.16;p[2]+=0.12;}
                let projected=camera.map(|r|r[3]+(0..3).map(|i|r[i]*p[i]).sum::<f64>());
                for y in (projected[1].floor()as isize-4)..=(projected[1].ceil()as isize+4){for x in (projected[0].floor()as isize-4)..=(projected[0].ceil()as isize+4){if x<0||y<0||x>=w as isize||y>=h as isize{continue;}
                    let d=(x as f64-projected[0]).powi(2)+(y as f64-projected[1]).powi(2);let intensity=(255.*(-d/1.2).exp()).round()as u8;let offset=(y as usize*w+x as usize)*4;
                    for k in 0..3{rgba[offset+k]=rgba[offset+k].max(intensity);}}}
                anchors.push(json!({"component":"panel","vertex":i,"visibility":"visible","feature":"corner","image":[(projected[0]+0.5)/w as f64,(projected[1]+0.5)/h as f64],"sigma":[2./w as f64,2./h as f64],"confidence":0.9,"reason":"synthetic heldout fixture actual raster mark"}));
            }
            let mut values=Vec::new();for k in 0..4{for i in 0..area{values.push(f64::from(rgba[i*4+k])/127.5-1.);}}
            refs.push(json!({"source":{"characterSha256":"a".repeat(64),"sourceResourceSha256":format!("{:064x}",index+1),"projectionSha256":format!("{:x}",Sha256::digest(&rgba))},"media":{"shape":[1,4,h,w],"values":values}}));
            views.push(json!({"view":index,"model":"affine","anchors":anchors}));
        }Ok((json!(refs),json!({"values":[{"value":{"views":views}}]})))
    }
    #[test]fn genuine_owner_selected_original_scope_is_not_canonical_character_authority()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);let(asset,points)=original();let(mut refs,decoded)=evidence(&points)?;
        for r in refs.as_array_mut().unwrap(){
            let source=r["source"].as_object_mut().unwrap();source.remove("characterSha256");
            source.insert("sourceRole".into(),json!("owner-selected-original"));source.insert("canonicalAuthorityCreated".into(),json!(false));
            source.insert("ownerReferenceSetSha256".into(),json!("c".repeat(64)));
        }
        assert!(same_reference_group(refs.as_array().unwrap()));
        let fitted=refine(&asset,&refs,&decoded,&mut b,&c)?;
        assert_eq!(fitted["state"],"reference-reprojection-improved-candidate");
        assert_eq!(fitted["ownerReferenceFitScope"]["canonicalAuthorityCreated"],false);
        refs[1]["source"]["ownerReferenceSetSha256"]=json!("d".repeat(64));
        assert!(!same_reference_group(refs.as_array().unwrap()));
        assert_eq!(refine(&asset,&refs,&decoded,&mut b,&c)?["state"],"original-learned-proposal-retained");Ok(())
    }
    #[test]fn learned_correspondence_schema_and_source_hash_bind_real_geometry()->Result<()>{let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);let(asset,points)=original();let actual=schema(&asset,3,&mut b,&c)?;
        assert_eq!(actual["properties"]["views"]["maxItems"],3);assert_eq!(actual.pointer("/properties/views/items/properties/anchors/items/oneOf/0/properties/vertex/maximum"),Some(&json!(15)));
        let(refs,decoded)=evidence(&points)?;let mut tampered=refs.clone();tampered[0]["media"]["values"][0]=json!(1.);assert!(refine(&asset,&tampered,&decoded,&mut b,&c).is_err());
        let mut mixed=refs.clone();mixed[1]["source"]["characterSha256"]=json!("b".repeat(64));assert_eq!(refine(&asset,&mixed,&decoded,&mut b,&c)?["state"],"original-learned-proposal-retained");Ok(())}
    #[test]fn actual_distinct_image_support_and_heldout_camera_improve_editable_surface()->Result<()>{let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);let(asset,points)=original();let(refs,decoded)=evidence(&points)?;
        let got=refine(&asset,&refs,&decoded,&mut b,&c)?;
        assert_eq!(got["state"],"reference-reprojection-improved-candidate","{}",got.get("reason").unwrap_or(&Value::Null));
        assert!(got["fitRmsSigma"].as_f64().unwrap()<got["originalFitRmsSigma"].as_f64().unwrap());
        assert!(got["heldoutRmsSigma"].as_f64().unwrap()<got["originalHeldoutRmsSigma"].as_f64().unwrap());
        eprintln!("fit {} -> {}; heldout {} -> {}",got["originalFitRmsSigma"],got["fitRmsSigma"],got["originalHeldoutRmsSigma"],got["heldoutRmsSigma"]);
        assert_eq!(got["worldCalibrationEstablished"],false);assert_eq!(got["heldoutViewExcludedFromShapeFit"],true);
        assert_eq!(got["asset"]["components"][0]["triangles"],asset["components"][0]["triangles"]);assert_eq!(got["asset"]["components"][0]["uvs"],asset["components"][0]["uvs"]);Ok(())}
    #[test]fn two_independent_actual_character_view_sets_fit_without_cross_subject_geometry_or_texture(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let(mut asset,points)=original();let (mut refs,mut decoded)=evidence(&points).unwrap();
        let mut second=asset["components"][0].clone();second["id"]=json!("second-panel");
        for p in second["vertices"].as_array_mut().unwrap(){p[0]=json!(p[0].as_f64().unwrap()+8.);}
        asset["components"].as_array_mut().unwrap().push(second);
        asset["surfaceConstruction"]["components"].as_array_mut().unwrap().push(json!({"component":"second-panel","protectedVertices":[],"featureEdges":[]}));
        let(mut other_refs,mut other_decoded)=evidence(&points).unwrap();
        for(i,r)in other_refs.as_array_mut().unwrap().iter_mut().enumerate(){
            r["source"]["characterSha256"]=json!("b".repeat(64));r["source"]["sourceResourceSha256"]=json!(format!("{:064x}",i+4));
            let area=96*96;let values=r["media"]["values"].as_array_mut().unwrap();
            // Distinct actual original colour, identical landmark locations.
            for v in &mut values[..area]{*v=json!(v.as_f64().unwrap()*0.5-0.5);}
            let mut hash=Sha256::new();for j in 0..area{for k in 0..4{hash.update([((values[k*area+j].as_f64().unwrap()+1.)*127.5).round()as u8]);}}
            r["source"]["projectionSha256"]=json!(format!("{:x}",hash.finalize()));
        }
        for(i,v)in other_decoded["values"][0]["value"]["views"].as_array_mut().unwrap().iter_mut().enumerate(){
            v["view"]=json!(i+3);for row in v["anchors"].as_array_mut().unwrap(){row["component"]=json!("second-panel");}
        }
        refs.as_array_mut().unwrap().append(other_refs.as_array_mut().unwrap());
        decoded["values"][0]["value"]["views"].as_array_mut().unwrap().append(other_decoded["values"][0]["value"]["views"].as_array_mut().unwrap());
        let got=refine(&asset,&refs,&decoded,&mut b,&c).unwrap();
        assert_eq!(got["state"],"reference-reprojection-improved-candidate","{}",got.get("reason").unwrap_or(&Value::Null));
        let groups=got["independentCharacterSourceGroups"]["groups"].as_array().unwrap();assert_eq!(groups.len(),2);
        assert_eq!(groups[0]["components"],json!(["panel"]));assert_eq!(groups[1]["components"],json!(["second-panel"]));
        for group in groups{assert!(group["fittedHeldoutRmsSigma"].as_f64().unwrap()<group["originalHeldoutRmsSigma"].as_f64().unwrap());}
        assert_eq!(got["textureSources"]["schema"],"asterion.e03-reference-texture-source-groups/2");
        assert_eq!(got["exactCrossComponentFaceContactIncidencePreserved"],true);
    }
}
