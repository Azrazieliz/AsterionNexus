//! Actual source-bound editable morph actuation. The original authored
//! coefficient basis remains untouched. Registered opening rays bind real
//! source raster anchors to actual front-facing source surfaces; verified
//! source motion then fits native weight channels in their original basis.
use super::*;
use crate::native_geometry::{Bvh,Triangle};
use std::collections::BTreeMap;
type XY=[f64;2];
type Weights=Vec<f32>;
struct Vertex{base:Vec3,influences:Vec<(usize,f64)>}
struct Part{node:usize,slot:Option<usize>,default_controls:Weights,palette:Vec<(usize,Matrix)>,vertices:Vec<Vertex>,deltas:Vec<Option<Vec<Vec3>>>,faces:Vec<[usize;3]>,opaque:bool,double_sided:bool}
struct Anchor{part:usize,face:usize,bary:[f64;3],slot:usize,pub screen:XY,heldout:bool}
pub(super) struct Opening{parts:Vec<Part>,anchors:Vec<Anchor>,nodes:Vec<usize>,initial:Vec<Weights>,memory:u64,complete_contact_scene:bool}
#[derive(Default)]pub(super) struct Witness{pub accepted:usize,pub supported:usize,pub fit_before:f64,pub fit_after:f64,pub held_before:f64,pub held_after:f64,pub contact_checked:usize,pub contact_shortened:usize,pub contact_rejected:usize,pub contact_deferred:usize}
struct Field{base:Vec3,coefficients:Vec<Vec3>,target:Vec3}
fn point(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|i|m[i][3]+(0..3).map(|k|m[i][k]*p[k]).sum::<f64>())}
fn vector(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|i|(0..3).map(|k|m[i][k]*p[k]).sum::<f64>())}
fn area(t:Triangle)->f64{norm(cross(sub(t[1],t[0]),sub(t[2],t[0])))}
impl Part{
    fn resident(&self)->Result<u64>{
        let influences=self.vertices.iter().map(|v|v.influences.capacity()as u64).sum::<u64>();
        let morph=self.deltas.iter().flatten().map(|v|v.capacity()as u64).sum::<u64>();
        (self.vertices.capacity()as u64).checked_mul(64).and_then(|n|n.checked_add(influences.checked_mul(16)?))
            .and_then(|n|n.checked_add(morph.checked_mul(24)?)).and_then(|n|n.checked_add((self.faces.capacity()as u64).checked_mul(24)?))
            .and_then(|n|n.checked_add((self.palette.capacity()as u64).checked_mul(160)?)).and_then(|n|n.checked_add((self.deltas.capacity()as u64).checked_mul(32)?))
            .and_then(|n|n.checked_add((self.default_controls.capacity()as u64).checked_mul(4)?)).and_then(|n|n.checked_add(128)).ok_or_else(||"E_LIMIT: actual retained morph source bank".into())
    }
    fn transforms(&self,world:&[Matrix])->Vec<Matrix>{self.palette.iter().map(|(i,m)|mul(world[*i],*m)).collect()}
    fn transform(&self,i:usize,world:&[Matrix],palettes:&[Matrix],p:Vec3,delta:bool)->Vec3{
        let apply=|m:Matrix|if delta{vector(m,p)}else{point(m,p)};
        if palettes.is_empty(){apply(world[self.node])}else{self.vertices[i].influences.iter().fold(ZERO,|value,&(j,w)|add(value,scale(apply(palettes[j]),w)))}
    }
    fn posed(&self,world:&[Matrix],weight:&[f32],b:&mut Numeric,c:&AtomicBool)->Result<Vec<Vec3>>{
        let palettes=self.transforms(world);b.charge(palettes.len()as u64*128,c)?;
        let mut result=Vec::with_capacity(self.vertices.len());
        for (i,v) in self.vertices.iter().enumerate(){
            b.charge(64+64*v.influences.len()as u64+16*self.deltas.len()as u64,c)?;
            let p=self.deltas.iter().zip(weight).fold(v.base,|p,(d,w)|d.as_ref().map_or(p,|q|add(p,scale(q[i],f64::from(*w)))));
            result.push(self.transform(i,world,&palettes,p,false));
        }Ok(result)
    }
    fn field(&self,anchor:&Anchor,world:&[Matrix],target:Vec3,travel:Vec3,b:&mut Numeric,c:&AtomicBool)->Result<Field>{
        let palettes=self.transforms(world);let face=self.faces[anchor.face];b.charge(palettes.len()as u64*128,c)?;
        let mut base=travel;let mut coefficients=vec![ZERO;self.deltas.len()];
        for (i,mass) in face.into_iter().zip(anchor.bary){
            b.charge((self.deltas.len()as u64+1).checked_mul((self.vertices[i].influences.len()as u64+1)*96).ok_or("E_LIMIT: actual morph field work")?,c)?;
            base=add(base,scale(self.transform(i,world,&palettes,self.vertices[i].base,false),mass));
            for (k,delta)in self.deltas.iter().enumerate(){if let Some(row)=delta{coefficients[k]=add(coefficients[k],scale(self.transform(i,world,&palettes,row[i],true),mass));}}
        }
        Ok(Field{base,coefficients,target})
    }
}
impl Opening{
    pub(super) fn screens(&self)->Vec<XY>{self.anchors.iter().map(|a|a.screen).collect()}
    pub(super) fn initial(&self)->&[Weights]{&self.initial}
    pub(super) fn nodes(&self)->&[usize]{&self.nodes}
    pub(super) fn anchors(&self)->usize{self.anchors.len()}
    pub(super) fn memory(&self)->u64{self.memory}
    pub(super) fn complete_contact_scene(&self)->bool{self.complete_contact_scene}
    pub(super) fn read(rig:&Rig,doc:&gltf::Document,bin:&[u8],camera:&registered::Projection,points:&[XY],frames:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        if points.len()<3{return Ok(None);}
        let available_at_entry=b.max_bytes.saturating_sub(b.live_bytes);
        let available_work=b.max_work.saturating_sub(b.work);
        let nodes=doc.nodes().collect::<Vec<_>>();let mut source=Self{parts:vec![],anchors:vec![],nodes:vec![],initial:vec![],memory:0,complete_contact_scene:false};
        let mut triangles=Vec::<Triangle>::new();let mut owners=Vec::<(usize,usize)>::new();
        for &node in &rig.order{let Some(mesh)=nodes[node].mesh()else{continue;};
            let width=mesh.primitives().next().map_or(0,|p|p.morph_targets().len());
            let initial=nodes[node].weights().or_else(||mesh.weights()).map(|v|v.to_vec()).unwrap_or_else(||vec![0.;width]);
            if initial.len()!=width||initial.iter().any(|v|!v.is_finite()){return Ok(None);}
            let slot=if width>0{let i=source.nodes.len();source.nodes.push(node);source.initial.push(initial.clone());Some(i)}else{None};
            let palette=if let Some(skin)=nodes[node].skin(){
                let joints=skin.joints().map(|n|n.index()).collect::<Vec<_>>();
                let inv=skin.reader(|buf|if buf.index()==0{Some(bin)}else{None}).read_inverse_bind_matrices().map(|m|m.map(ordinary_matrix).collect::<Vec<_>>()).unwrap_or_else(||vec![identity();joints.len()]);
                if joints.len()!=inv.len(){return Ok(None);}joints.into_iter().zip(inv).collect::<Vec<_>>()
            }else{Vec::new()};
            for primitive in mesh.primitives(){
                if primitive.mode()!=gltf::mesh::Mode::Triangles||primitive.morph_targets().len()!=width{return Ok(None);}
                let reader=primitive.reader(|buf|if buf.index()==0{Some(bin)}else{None});
                let Some(raw)=reader.read_positions()else{return Ok(None)};
                let n=raw.len();b.reserve((n as u64).checked_mul(128).ok_or("E_LIMIT: actual morph primitive vertices")?)?;
                let mut vertices=raw.map(|p|Vertex{base:p.map(f64::from),influences:Vec::new()}).collect::<Vec<_>>();
                if !palette.is_empty(){
                    let sets=primitive.attributes().filter_map(|(k,_)|if let gltf::Semantic::Joints(i)=k{Some(i)}else{None}).collect::<BTreeSet<_>>();
                    if sets.is_empty(){return Ok(None);}
                    b.reserve((n as u64).checked_mul((sets.len()as u64).checked_mul(128).ok_or("E_LIMIT: actual morph influence sets")?).ok_or("E_LIMIT: actual morph influence roster")?)?;
                    for set in sets{let(Some(j),Some(w))=(reader.read_joints(set),reader.read_weights(set))else{return Ok(None)};
                        let j=j.into_u16();let w=w.into_f32();if j.len()!=n||w.len()!=n{return Ok(None);}
                        for(i,(j,w))in j.zip(w).enumerate(){b.charge(64,c)?;for k in 0..4{
                            let joint=j[k]as usize;let mass=f64::from(w[k]);if joint>=palette.len()||!mass.is_finite()||mass<0.{return Ok(None);}
                            if mass>0.{vertices[i].influences.push((joint,mass));}
                        }}
                    }
                    if vertices.iter().any(|v|(v.influences.iter().map(|v|v.1).sum::<f64>()-1.).abs()>1e-5){return Ok(None);}
                }
                let mut deltas=Vec::new();
                for (positions,_,_)in reader.read_morph_targets(){
                    if let Some(p)=positions{if p.len()!=n{return Ok(None);}b.reserve((n as u64).checked_mul(24).ok_or("E_LIMIT: actual original morph position basis")?)?;
                        b.charge(n as u64*8,c)?;deltas.push(Some(p.map(|v|v.map(f64::from)).collect::<Vec<_>>()));}
                    else{deltas.push(None);}
                }
                if deltas.len()!=width{return Ok(None);}
                let indices=reader.read_indices().map(|v|v.into_u32().map(|i|i as usize).collect::<Vec<_>>()).unwrap_or_else(||(0..n).collect());
                if indices.len()%3!=0||indices.iter().any(|&i|i>=n){return Ok(None);}
                b.reserve((indices.len()as u64).checked_mul(96).ok_or("E_LIMIT: actual morph opening triangles")?)?;
                let faces=indices.chunks_exact(3).map(|v|[v[0],v[1],v[2]]).collect::<Vec<_>>();
                let part=Part{node,slot,default_controls:initial.clone(),palette:palette.clone(),vertices,deltas,faces,opaque:primitive.material().alpha_mode()==gltf::material::AlphaMode::Opaque,double_sided:primitive.material().double_sided()};
                b.reserve((n as u64).checked_mul(24).ok_or("E_LIMIT: actual opening posed morph vertices")?)?;
                let posed=part.posed(&rig.rest,&initial,b,c)?;let at=source.parts.len();
                for(i,f)in part.faces.iter().enumerate(){let triangle=f.map(|k|posed[k]);if area(triangle)==0.{continue;}triangles.push(triangle);owners.push((at,i));}
                source.parts.push(part);
            }
        }
        if source.nodes.is_empty()||triangles.is_empty(){return Ok(None);}
        let tree=Bvh::build(triangles.len(),8,|i|Ok(triangles[i]),b,c)?;
        for &screen in points{
            let Some((ray,interval))=camera.ray(screen)else{continue;};let Some(hit)=tree.closest(ray,interval,&[],b,c)?else{continue;};
            let(part,face)=owners[hit.index];let p=&source.parts[part];let Some(slot)=p.slot else{continue;};
            if !p.opaque||!p.double_sided&&!hit.front_facing||p.deltas.iter().all(Option::is_none)||hit.barycentric_bounds.iter().any(|v|v[0]<=0.){continue;}
            if tree.closest(ray,interval,&[hit.index],b,c)?.is_some_and(|z|z.parameter_bounds[0]<=hit.parameter_bounds[1]){continue;}
            source.anchors.push(Anchor{part,face,bary:hit.barycentric,slot,screen,heldout:false});
        }
        let mut count=BTreeMap::<usize,usize>::new();for a in &source.anchors{*count.entry(a.slot).or_default()+=1;}
        source.anchors.retain(|a|count[&a.slot]>=3);if source.anchors.is_empty(){return Ok(None);}
        let mut ordinal=BTreeMap::<usize,usize>::new();for a in &mut source.anchors{let n=ordinal.entry(a.slot).or_default();a.heldout=*n%3==2;*n+=1;}
        // Keep original whole-scene occluders when the actual physical
        // grant covers both their retained geometry and independent
        // contact BVHs. Otherwise preserve the prior local shape-only
        // path, never claim unavailable scene contact verification.
        let full_memory=source.parts.iter().try_fold(0u64,|sum,p|->Result<u64>{sum.checked_add(p.resident()?).ok_or_else(||"E_LIMIT: actual morph contact scene residency".into())})?;
        let face_count=source.parts.iter().try_fold(0u64,|sum,p|->Result<u64>{sum.checked_add(p.faces.len()as u64).ok_or_else(||"E_LIMIT: actual morph contact faces".into())})?;
        let complete=source.parts.len()>1&&face_count==triangles.len()as u64&&
            full_memory.checked_add(contact_workspace(face_count)?).is_some_and(|n|n<=available_at_entry/2)&&
            face_count.checked_mul(1024).and_then(|n|n.checked_mul(frames as u64)).is_some_and(|n|n<=available_work);
        source.complete_contact_scene=complete;
        let slot_map=ordinal.keys().enumerate().map(|(i,&old)|(old,i)).collect::<BTreeMap<_,_>>();
        let mut part_map=BTreeMap::new();let mut parts=Vec::new();
        for (old,mut part)in source.parts.into_iter().enumerate(){
            let slot=part.slot.and_then(|v|slot_map.get(&v).copied());
            if slot.is_none()&&!complete{continue;}
            part.slot=slot;part_map.insert(old,parts.len());source.memory=source.memory.checked_add(part.resident()?).ok_or("E_LIMIT: actual retained morph source")?;parts.push(part);
        }
        source.parts=parts;
        for a in &mut source.anchors{a.part=part_map[&a.part];a.slot=slot_map[&a.slot];}
        source.nodes=slot_map.keys().map(|&old|source.nodes[old]).collect();
        source.initial=slot_map.keys().map(|&old|source.initial[old].clone()).collect();
        source.memory=source.memory.checked_add((source.anchors.capacity()as u64).checked_mul(128).ok_or("E_LIMIT: actual morph source anchors")?)
            .and_then(|n|n.checked_add(source.initial.iter().map(|v|v.capacity()as u64*4+64).sum::<u64>())).ok_or("E_LIMIT: actual retained morph state")?;
        Ok(Some(source))
    }
    pub(super) fn refine(&self,rig:&Rig,pose:&[Quat],previous:&[Weights],targets:&[Option<XY>],camera:&registered::Projection,travel:Vec3,w:&mut Witness,b:&mut Numeric,c:&AtomicBool)->Result<Option<Vec<Weights>>>{
        let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/8);
        let result=b.with_live_scope(|b|->Result<Option<(Vec<Weights>,Witness)>>{
            let world=skin_quality::portable_world(rig,pose,b,c)?;
            let field_bytes=self.anchors.iter().try_fold(0u64,|sum,a|->Result<u64>{sum.checked_add((self.initial[a.slot].len()as u64).checked_mul(64).ok_or("E_LIMIT: actual morph fit coefficients")?).and_then(|v|v.checked_add(256)).ok_or_else(||"E_LIMIT: actual morph fit rows".into())})?;
            b.reserve(field_bytes)?;
            let mut groups=BTreeMap::<usize,Vec<(Field,bool)>>::new();
            for (a,target)in self.anchors.iter().zip(targets){
                if let Some(p)=target{let field=self.parts[a.part].field(a,&world,camera.target(*p),travel,b,c)?;
                    groups.entry(a.slot).or_default().push((field,a.heldout));}
            }
            let mut next=previous.to_vec();let mut proof=Witness::default();
            let mut contact=if self.complete_contact_scene{
                // Exact posed geometry from the same original source and
                // same current rig. Prepare once, refit its triangle bank
                // for each actual morph proposal without decoding again.
                match ContactScene::read(&self.parts,&world,previous,b,c){
                    Ok(Some(v))=>Some(v),
                    Ok(None)=>{w.contact_deferred+=1;return Ok(None);},
                    Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE","E_GEOMETRY"].iter().any(|code|e.to_string().contains(code))=>{w.contact_deferred+=1;return Ok(None);},
                    Err(e)=>return Err(e),
                }
            }else{None};
            for(slot,fields)in groups{
                if let Some((candidate,errors))=fit(camera,&previous[slot],&fields,b,c)?{
                    let mut line=1.;
                    let mut accepted=None;let mut contact_failed=false;
                    loop{
                        let trial=if line==1.{candidate.clone()}else{previous[slot].iter().zip(&candidate).map(|(a,z)|(f64::from(*a)+line*(f64::from(*z)-f64::from(*a)))as f32).collect::<Vec<_>>()};
                        if trial==previous[slot]{break;}
                        let Some(measured)=candidate_errors(camera,&trial,&fields,errors,b,c)?else{
                            line*=0.5;if line<=f64::EPSILON{break;}continue;
                        };
                        let shape=shape_nonworse(&self.parts,&world,slot,&previous[slot],&trial,b,c)?;
                        let mut contact_ok=true;
                        if shape{if let Some(bank)=contact.as_mut(){
                            match bank.propose(&self.parts,&world,slot,&trial,b,c){
                                Ok(Some(ok))=>{proof.contact_checked+=1;contact_ok=ok;},
                                Ok(None)=>{w.contact_deferred+=1;break;},
                                Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE","E_GEOMETRY"].iter().any(|code|e.to_string().contains(code))=>{w.contact_deferred+=1;break;},
                                Err(e)=>return Err(e),
                            }
                        }}
                        if shape&&contact_ok{accepted=Some((trial,measured));break;}
                        if !contact_ok{proof.contact_rejected+=1;contact_failed=true;}
                        // Actual representable smaller control advance,
                        // not a replacement pose or a synthetic action.
                        line*=0.5;if line<=f64::EPSILON{break;}
                    }
                    if let Some((trial,measured))=accepted{
                        if line<1.&&contact_failed{proof.contact_shortened+=1;}
                        if let Some(bank)=contact.as_mut(){bank.commit();}
                        next[slot]=trial;proof.accepted+=1;proof.supported+=fields.len();
                        proof.fit_before+=measured[0];proof.fit_after+=measured[1];proof.held_before+=measured[2];proof.held_after+=measured[3];
                    }
                }
            }
            // Incidence checks and rejected collisions also matter when
            // no actual candidate survives this sample.
            w.contact_checked+=proof.contact_checked;w.contact_shortened+=proof.contact_shortened;w.contact_rejected+=proof.contact_rejected;
            Ok((proof.accepted>0).then_some((next,proof)))
        });b.max_work=limit;
        match result{
            Ok(Some((next,proof)))=>{w.accepted+=proof.accepted;w.supported+=proof.supported;w.fit_before+=proof.fit_before;w.fit_after+=proof.fit_after;w.held_before+=proof.held_before;w.held_after+=proof.held_after;Ok(Some(next))},
            Ok(None)=>Ok(None),Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>Ok(None),Err(e)=>Err(e),
        }
    }
}
fn contact_workspace(faces:u64)->Result<u64>{
    faces.checked_mul(512).and_then(|v|v.checked_add(4<<20)).ok_or_else(||"E_LIMIT: actual morph contact workspace".into())
}
struct ContactScene{baseline:Bvh,trial:Bvh,triangles:Vec<Triangle>,candidate:Vec<Triangle>,ids:Vec<[usize;3]>,domains:Vec<usize>,slices:Vec<std::ops::Range<usize>>}
impl ContactScene{
    fn read(parts:&[Part],world:&[Matrix],previous:&[Weights],b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let count=parts.iter().try_fold(0usize,|sum,p|sum.checked_add(p.faces.len()).ok_or("E_LIMIT: actual morph contact face count"))?;
        let bytes=contact_workspace(count as u64)?;
        if bytes>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
        b.reserve(bytes)?;
        let mut triangles=Vec::with_capacity(count);let mut ids=Vec::with_capacity(count);let mut domains=Vec::with_capacity(count);let mut slices=Vec::new();let mut vertex_offset=0usize;
        for (index,part)in parts.iter().enumerate(){
            let first=triangles.len();
            let weights=part.slot.map_or(part.default_controls.as_slice(),|slot|previous[slot].as_slice());
            let posed=b.with_live_scope(|b|->Result<Option<Vec<Triangle>>>{
                b.reserve((part.vertices.len()as u64).checked_mul(24).and_then(|v|v.checked_add((part.faces.len()as u64).checked_mul(72)?)).ok_or("E_LIMIT: actual morph contact pose rows")?)?;
                let posed=part.posed(world,weights,b,c)?;let mut rows=Vec::with_capacity(part.faces.len());
                for face in &part.faces{b.charge(48,c)?;let triangle=face.map(|i|posed[i]);if !area(triangle).is_finite()||area(triangle)==0.{return Ok(None);}rows.push(triangle);}
                Ok(Some(rows))
            })?;
            let Some(posed)=posed else{return Ok(None);};triangles.extend(posed);
            for face in &part.faces{
                ids.push([vertex_offset.checked_add(face[0]).ok_or("E_LIMIT: actual contact vertex")?,
                    vertex_offset.checked_add(face[1]).ok_or("E_LIMIT: actual contact vertex")?,
                    vertex_offset.checked_add(face[2]).ok_or("E_LIMIT: actual contact vertex")?]);domains.push(index);
            }
            slices.push(first..triangles.len());vertex_offset=vertex_offset.checked_add(part.vertices.len()).ok_or("E_LIMIT: actual morph contact vertex roster")?;
        }
        let baseline=Bvh::build(count,8,|i|Ok(triangles[i]),b,c)?;
        let trial=Bvh::build(count,8,|i|Ok(triangles[i]),b,c)?;
        Ok(Some(Self{baseline,trial,candidate:triangles.clone(),triangles,ids,domains,slices}))
    }
    fn propose(&mut self,parts:&[Part],world:&[Matrix],slot:usize,weights:&Weights,b:&mut Numeric,c:&AtomicBool)->Result<Option<bool>>{
        self.candidate.copy_from_slice(&self.triangles);
        for (index,part)in parts.iter().enumerate().filter(|(_,p)|p.slot==Some(slot)){
            let valid=b.with_live_scope(|b|->Result<bool>{
                b.reserve((part.vertices.len()as u64).checked_mul(24).ok_or("E_LIMIT: actual proposed morph surface positions")?)?;
                let posed=part.posed(world,weights,b,c)?;
                for (out,face)in self.candidate[self.slices[index].clone()].iter_mut().zip(&part.faces){
                    b.charge(48,c)?;let triangle=face.map(|i|posed[i]);if !area(triangle).is_finite()||area(triangle)==0.{return Ok(false);}*out=triangle;
                }
                Ok(true)
            })?;
            if !valid{return Ok(Some(false));}
        }
        self.trial.refit(|i|Ok(self.candidate[i]),b,c)?;
        let delta=self.baseline.cross_transverse_delta(&self.trial,&self.ids,&self.domains,b,c)?;
        Ok(Some(delta["sameExactFaceContactIncidence"]==true))
    }
    fn commit(&mut self){std::mem::swap(&mut self.baseline,&mut self.trial);std::mem::swap(&mut self.triangles,&mut self.candidate);}
}
fn shape_nonworse(parts:&[Part],world:&[Matrix],slot:usize,initial:&Weights,trial:&Weights,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
    for part in parts.iter().filter(|p|p.slot==Some(slot)){
        let valid=b.with_live_scope(|b|->Result<bool>{
            b.reserve((part.vertices.len()as u64).checked_mul(64).ok_or("E_LIMIT: actual posed morph comparison")?)?;
            let a=part.posed(world,initial,b,c)?;let z=part.posed(world,trial,b,c)?;
            for face in &part.faces{b.charge(48,c)?;let old=area(face.map(|i|a[i]));let new=area(face.map(|i|z[i]));
                if !new.is_finite()||old>0.&&new<=old*f64::EPSILON.sqrt(){return Ok(false);}}
            Ok(true)
        })?;
        if !valid{return Ok(false);}
    }
    Ok(true)
}
fn candidate_errors(camera:&registered::Projection,trial:&Weights,fields:&[(Field,bool)],before:[f64;4],b:&mut Numeric,c:&AtomicBool)->Result<Option<[f64;4]>>{
    let fit=fields.iter().filter(|(_,held)|!*held).map(|(f,_)|f).collect::<Vec<_>>();
    let held=fields.iter().filter(|(_,held)|*held).map(|(f,_)|f).collect::<Vec<_>>();
    b.charge((fields.len()as u64).checked_mul((trial.len()as u64+1)*64).ok_or("E_LIMIT: actual corrected morph evidence")?,c)?;
    let (Some(a),Some(z))=(error(camera,trial,&fit),error(camera,trial,&held))else{return Ok(None)};
    Ok((a<before[0]&&z<before[2]).then_some([before[0],a,before[2],z]))
}
fn predict(field:&Field,weights:&Weights)->Vec3{field.coefficients.iter().zip(weights).fold(field.base,|p,(d,w)|add(p,scale(*d,f64::from(*w))))}
fn error(camera:&registered::Projection,weights:&Weights,fields:&[&Field])->Option<f64>{
    fields.iter().try_fold(0.,|sum,f|camera.residual(predict(f,weights),f.target).map(|(e,_)|sum+e))
}
fn fit(camera:&registered::Projection,initial:&Weights,fields:&[(Field,bool)],b:&mut Numeric,c:&AtomicBool)->Result<Option<(Weights,[f64;4])>>{
    let fit=fields.iter().filter(|(_,held)|!*held).map(|(f,_)|f).collect::<Vec<_>>();
    let held=fields.iter().filter(|(_,held)|*held).map(|(f,_)|f).collect::<Vec<_>>();
    if fit.len()<2||held.is_empty(){return Ok(None);}
    let(Some(initial_error),Some(held_before))=(error(camera,initial,&fit),error(camera,initial,&held))else{return Ok(None)};
    let mut weights=initial.clone();let mut value=initial_error;
    loop{
        let mut gradient=vec![0.;weights.len()];let mut scale2=vec![0.;weights.len()];
        for field in &fit{
            let Some((_,force))=camera.residual(predict(field,&weights),field.target)else{return Ok(None)};
            for(k,d)in field.coefficients.iter().enumerate(){b.charge(32,c)?;gradient[k]+=dot(force,*d);scale2[k]+=dot(*d,*d);}
        }
        let step=gradient.iter().zip(&scale2).map(|(g,s)|if *s>0.{g/s}else{0.}).collect::<Vec<_>>();
        if step.iter().any(|v|!v.is_finite())||step.iter().all(|v|v.abs()<=1e-8){break;}
        let mut line=1.;let mut accepted=None;
        while line>1e-8{
            b.charge((fit.len()as u64).checked_mul((weights.len()as u64+1)*64).ok_or("E_LIMIT: actual morph fitting work")?,c)?;
            let candidate=weights.iter().zip(&step).map(|(w,d)|(f64::from(*w)+d*line)as f32).collect::<Vec<_>>();
            if candidate==weights{break;}
            if candidate.iter().all(|v|v.is_finite()){if let Some(z)=error(camera,&candidate,&fit){if z<value{accepted=Some((candidate,z));break;}}}
            line*=0.5;
        }
        let Some((candidate,z))=accepted else{break;};let gain=value-z;weights=candidate;value=z;
        if gain<=f64::EPSILON*initial_error.max(1.)*64.{break;}
    }
    let Some(held_after)=error(camera,&weights,&held)else{return Ok(None)};
    if value>=initial_error||held_after>=held_before{return Ok(None);}
    Ok(Some((weights,[initial_error,value,held_before,held_after])))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_morph_surface_cannot_cross_original_adjacent_part_when_smaller_control_still_improves()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<27,1<<30);
        let moving=Part{node:0,slot:Some(0),default_controls:vec![0.],palette:vec![],
            vertices:[[-1.,-0.5,0.],[-1.,0.5,0.],[-0.5,0.,0.]].into_iter().map(|base|Vertex{base,influences:vec![]}).collect(),
            deltas:vec![Some(vec![[0.,0.,0.],[0.,0.,0.],[1.5,0.,0.]])],faces:vec![[0,1,2]],opaque:true,double_sided:true};
        let fixed=Part{node:1,slot:None,default_controls:vec![],palette:vec![],
            vertices:[[0.,-2.,-1.],[0.,2.,-1.],[0.,0.,2.]].into_iter().map(|base|Vertex{base,influences:vec![]}).collect(),
            deltas:vec![],faces:vec![[0,1,2]],opaque:true,double_sided:true};
        let parts=[moving,fixed];let world=[identity(),identity()];
        let mut bank=ContactScene::read(&parts,&world,&[vec![0.]],&mut b,&c)?.expect("actual complete source contact scene");
        assert_eq!(bank.propose(&parts,&world,0,&vec![1.],&mut b,&c)?,Some(false));
        assert_eq!(bank.propose(&parts,&world,0,&vec![0.25],&mut b,&c)?,Some(true));bank.commit();
        let camera=registered::Projection::terminal_fixture();
        let fields=[[-0.8,-0.2,0.],[-0.8,0.2,0.],[-0.6,0.,0.]].into_iter().enumerate().map(|(i,base)|{
            let d=[0.4+i as f64*0.2,0.,0.];let target=camera.target(camera.screen(add(base,d)).unwrap());
            (Field{base,coefficients:vec![d],target},i==2)
        }).collect::<Vec<_>>();
        let (_,before)=fit(&camera,&vec![0.],&fields,&mut b,&c)?.expect("actual source fit proposal");
        let corrected=candidate_errors(&camera,&vec![0.25],&fields,before,&mut b,&c)?.expect("smaller shape keeps heldout evidence");
        assert!(corrected[1]<corrected[0]&&corrected[3]<corrected[2]);assert!(shape_nonworse(&parts,&world,0,&vec![0.],&vec![0.25],&mut b,&c)?);
        // Refit from actual accepted control, not a stale opening BVH.
        assert_eq!(bank.propose(&parts,&world,0,&vec![1.],&mut b,&c)?,Some(false));
        Ok(())
    }
    #[test]fn independently_supported_original_shape_controls_change_without_joint_motion()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<26);
        let camera=registered::Projection::terminal_fixture();
        let expected=[0.44f32,-0.26];let initial=vec![0.1,0.];
        let samples=[[-0.6,-0.1,0.],[-0.2,0.3,0.],[0.2,0.4,0.],[0.55,-0.1,0.],[-0.1,-0.4,0.],[0.3,-0.25,0.]];
        let fields=samples.into_iter().enumerate().map(|(i,base)|{
            let coefficients=vec![[0.3+base[1]*0.2,0.1,0.],[0.05,0.25+base[0]*0.1,0.]];
            let p=coefficients.iter().zip(expected).fold(base,|p,(d,w)|add(p,scale(*d,f64::from(w))));
            Ok((Field{base,coefficients,target:camera.target(camera.screen(p).ok_or("actual visible shape fixture")?)},i%3==2))
        }).collect::<Result<Vec<_>>>()?;
        let (weights,errors)=fit(&camera,&initial,&fields,&mut b,&c)?.expect("actual independently supported shape controls");
        assert!((weights[0]-expected[0]).abs()<0.01&&(weights[1]-expected[1]).abs()<0.01,"{weights:?}");
        assert!(errors[1]<errors[0]*0.01&&errors[3]<errors[2]*0.01,"{errors:?}");
        assert!(fit(&camera,&initial,&fields[..2],&mut b,&c)?.is_none());
        Ok(())
    }
}
