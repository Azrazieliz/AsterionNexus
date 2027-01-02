//! Original morph coefficient transfer from physically corresponding
//! POSITION displacement fields. Names are secondary disambiguation only;
//! no face, expression, muscle, or other semantic morph basis is invented.
use super::*;
#[path="native_animation_surface_correspondence.rs"]mod correspondence;

const EPS:f64=32.*f32::EPSILON as f64;
fn point(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|r|m[r][3]+(0..3).map(|k|m[r][k]*p[k]).sum::<f64>())}
fn vector(m:Matrix,p:Vec3)->Vec3{std::array::from_fn(|r|(0..3).map(|k|m[r][k]*p[k]).sum::<f64>())}
fn area(p:[Vec3;3])->f64{norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))}
struct Part{base:Vec<Vec3>,world:Matrix,faces:Vec<[usize;3]>,deltas:Vec<Option<Vec<Vec3>>>,
    palette:Vec<(usize,Matrix)>,influences:Vec<Vec<(usize,f64)>>}
struct Shape{node:usize,name:Option<String>,default:Vec<f32>,parts:Vec<Part>,center:Vec3,span:f64}
pub(super) struct Catalog{shapes:Vec<Shape>}
/// The same measured surface-area principal frame is reusable for actual
/// donor skin enrollment. This contains no morph, label or identity data.
pub(super) fn principal_frame(triangles:impl IntoIterator<Item=[Vec3;3]>,center:Vec3,span:f64,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec3,f64,[Vec3;3])>>{
    Ok(correspondence::measured_principal_frame(triangles,center,span,true,b,c)?.map(|v|v.measured_components()))
}
pub(super) fn actual_channel(rig:&Rig,ch:&gltf::animation::Channel<'_>)->bool{
    let n=ch.target().node();rig.order.contains(&n.index())&&ch.target().property()==gltf::animation::Property::MorphTargetWeights&&
        n.mesh().is_some_and(|m|m.primitives().any(|p|p.morph_targets().any(|t|t.positions().is_some())))
}
fn read_shape(n:gltf::Node<'_>,rig:&Rig,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Option<Shape>>{
    let Some(mesh)=n.mesh()else{return Ok(None)};
    let width=mesh.primitives().next().map_or(0,|p|p.morph_targets().len());
    if width==0{return Ok(None);}
    let default=n.weights().or_else(||mesh.weights()).map(|v|v.to_vec()).unwrap_or_else(||vec![0.;width]);
    if default.len()!=width||default.iter().any(|v|!v.is_finite()){return Ok(None);}
    let world=rig.rest[n.index()];let mut low=[f64::INFINITY;3];let mut high=[f64::NEG_INFINITY;3];
    let palette=if let Some(skin)=n.skin(){
        let joints=skin.joints().map(|n|n.index()).collect::<Vec<_>>();
        let inv=skin.reader(|v|if v.index()==0{Some(bin)}else{None}).read_inverse_bind_matrices()
            .map(|r|r.map(ordinary_matrix).collect::<Vec<_>>()).unwrap_or_else(||vec![identity();joints.len()]);
        if joints.len()!=inv.len(){return Ok(None);}joints.into_iter().zip(inv).collect::<Vec<_>>()
    }else{Vec::new()};
    let mut parts=Vec::new();
    for primitive in mesh.primitives(){
        if primitive.mode()!=gltf::mesh::Mode::Triangles||primitive.morph_targets().len()!=width{return Ok(None);}
        let reader=primitive.reader(|v|if v.index()==0{Some(bin)}else{None});
        let Some(positions)=reader.read_positions()else{return Ok(None)};let count=positions.len();
        b.reserve((count as u64).checked_mul(96).ok_or("E_LIMIT: actual morph correspondence vertices")?)?;
        let base=positions.map(|v|v.map(f64::from)).collect::<Vec<_>>();
        for &p in &base{b.charge(32,c)?;let w=point(world,p);
            if w.iter().any(|v|!v.is_finite()){return Ok(None);}
            for i in 0..3{low[i]=low[i].min(w[i]);high[i]=high[i].max(w[i]);}
        }
        let indices=reader.read_indices().map(|v|v.into_u32().map(|x|x as usize).collect::<Vec<_>>()).unwrap_or_else(||(0..count).collect());
        if indices.len()%3!=0||indices.iter().any(|&v|v>=count){return Ok(None);}
        b.reserve(indices.len()as u64*24)?;
        let faces=indices.chunks_exact(3).map(|r|[r[0],r[1],r[2]]).collect::<Vec<_>>();
        let mut deltas=Vec::new();
        for (positions,_,_)in reader.read_morph_targets(){
            if let Some(v)=positions{
                if v.len()!=count{return Ok(None);}
                b.reserve(count as u64*24)?;b.charge(count as u64*12,c)?;
                let v=v.map(|v|v.map(f64::from)).collect::<Vec<_>>();
                if v.iter().flatten().any(|v|!v.is_finite()){return Ok(None);}deltas.push(Some(v));
            }else{deltas.push(None);}
        }
        if deltas.len()!=width{return Ok(None);}
        let mut influences=vec![Vec::<(usize,f64)>::new();count];
        if !palette.is_empty(){
            let sets=primitive.attributes().filter_map(|(k,_)|if let gltf::Semantic::Joints(i)=k{Some(i)}else{None}).collect::<BTreeSet<_>>();
            let weights=primitive.attributes().filter_map(|(k,_)|if let gltf::Semantic::Weights(i)=k{Some(i)}else{None}).collect::<BTreeSet<_>>();
            if sets.is_empty()||sets!=weights{return Ok(None);}
            b.reserve((count as u64).checked_mul(sets.len()as u64*128).ok_or("E_LIMIT: actual morph influence sets")?)?;
            for set in sets{let(Some(j),Some(w))=(reader.read_joints(set),reader.read_weights(set))else{return Ok(None)};
                let j=j.into_u16();let w=w.into_f32();if j.len()!=count||w.len()!=count{return Ok(None);}
                for(i,(j,w))in j.zip(w).enumerate(){b.charge(64,c)?;for k in 0..4{
                    let joint=j[k]as usize;let mass=f64::from(w[k]);if joint>=palette.len()||!mass.is_finite()||mass<0.{return Ok(None);}
                    if mass>0.{influences[i].push((joint,mass));}
                }}
            }
            if influences.iter().any(|v|(v.iter().map(|v|v.1).sum::<f64>()-1.).abs()>1e-5){return Ok(None);}
        }
        parts.push(Part{base,world,faces,deltas,palette:palette.clone(),influences});
    }
    let span=norm(sub(high,low));
    if parts.is_empty()||!span.is_finite()||span<=0.{return Ok(None);}
    Ok(Some(Shape{node:n.index(),name:n.name().map(str::to_owned),default,parts,center:scale(add(low,high),0.5),span}))
}
impl Catalog{
    pub(super) fn read(rig:&Rig,doc:&gltf::Document,bin:&[u8],b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        let mut shapes=Vec::new();
        for n in doc.nodes().filter(|n|rig.order.contains(&n.index())){if let Some(s)=read_shape(n,rig,bin,b,c)?{shapes.push(s);}}
        Ok(Self{shapes})
    }
    /// Every active skinned morph-bearing mesh affected by the new joint
    /// curves must have an independently checked retained morph surface.
    /// If there is no separate skin bank, these surfaces must cover all
    /// active skinned geometry instead of certifying only a convenient part.
    pub(super) fn covers_combined_skin(&self,rig:&Rig,doc:&gltf::Document,motions:&[Motion],separate_skin:bool)->bool{
        doc.nodes().filter(|n|rig.order.contains(&n.index())&&n.skin().is_some()&&n.mesh().is_some()).all(|n|{
            let mesh=n.mesh().unwrap();let morph=mesh.primitives().any(|p|p.morph_targets().len()>0);
            if separate_skin&&!morph{return true;}
            motions.iter().any(|m|m.target_node()==n.index()&&self.shapes[m.target].parts.len()==mesh.primitives().len())
        })
    }
}
fn same_surface(a:&Shape,z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
    if a.parts.len()!=z.parts.len(){return Ok(false);}
    for (a_part,z_part)in a.parts.iter().zip(&z.parts){
        if a_part.base.len()!=z_part.base.len()||a_part.faces!=z_part.faces{return Ok(false);}
        for (&p,&q)in a_part.base.iter().zip(&z_part.base){
            b.charge(96,c)?;
            let p=scale(sub(point(a_part.world,p),a.center),1./a.span);
            let q=scale(sub(point(z_part.world,q),z.center),1./z.span);
            if norm(sub(p,q))>EPS{return Ok(false);}
        }
    }Ok(true)
}
fn coefficient(a:&Shape,z:&Shape,s:usize,t:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<f64>>{
    // Discover scalar equivalence of complete original displacement fields
    // in the actual aligned physical frame. All primitive/vertex rows must
    // agree; a label or a nearest vertex is never enough.
    let mut numerator=0.;let mut denominator=0.;let mut observed=0.;
    let sample=|part:&Part,index:usize,i:usize,span:f64|->Vec3{
        part.deltas[index].as_ref().map_or(ZERO,|v|scale(vector(part.world,v[i]),1./span))
    };
    for (p,q)in a.parts.iter().zip(&z.parts){for i in 0..p.base.len(){b.charge(96,c)?;
        let x=sample(p,s,i,a.span);let y=sample(q,t,i,z.span);numerator+=dot(x,y);denominator+=dot(y,y);observed+=dot(x,x);
    }}
    if denominator<=0.||observed<=0.||!denominator.is_finite()||!observed.is_finite(){return Ok(None);}
    let factor=numerator/denominator;if !factor.is_finite()||factor==0.{return Ok(None);}
    for (p,q)in a.parts.iter().zip(&z.parts){for i in 0..p.base.len(){b.charge(96,c)?;
        let x=sample(p,s,i,a.span);let y=scale(sample(q,t,i,z.span),factor);
        if norm(sub(x,y))>EPS*norm(x).max(norm(y)).max(f64::MIN_POSITIVE){return Ok(None);}
    }}
    Ok(Some(factor))
}
fn correspond_bases(a:&Shape,z:&Shape,active:&BTreeSet<usize>,relation:Option<&correspondence::Relation>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Vec<(usize,usize,f64)>>>{
    let mut rows=Vec::new();let mut used=BTreeSet::new();
    for &s in active{let mut choices=Vec::new();for t in 0..z.default.len(){
        let ratio=if let Some(relation)=relation{relation.coefficient(a,z,s,t,b,c)?}else{coefficient(a,z,s,t,b,c)?};
        if let Some(ratio)=ratio{choices.push((t,ratio));}
    }
        if choices.len()!=1||!used.insert(choices[0].0){return Ok(None);}
        rows.push((s,choices[0].0,choices[0].1));
    }
    Ok(Some(rows))
}
fn sample_vector(times:&[f32],values:&[f32],width:usize,scheme:&str,time:f64)->Result<Vec<f64>>{
    let actual=if scheme=="CUBICSPLINE"{crate::scene_asset::sample_portable_cubic_weights(times,values,width,time)?}
        else{crate::scene_asset::sample_portable_pose(times,values,width,false,scheme=="LINEAR",time)?};
    Ok(actual.into_iter().map(f64::from).collect())
}
/// Exact Hermite derivative of the independently authored physical weight
/// law. Interior trims retain their derivative; outside the authored range
/// the source is constant. At a genuine key, preserve each authored side.
pub(super) fn cubic_tangent(times:&[f32],values:&[f32],width:usize,time:f64,outgoing:bool)->Result<Vec<f64>>{
    let stride=width.checked_mul(3).ok_or("E_LIMIT: actual cubic weight stride")?;
    if width==0||times.is_empty()||times.len().checked_mul(stride)!=Some(values.len()){return Err("E_SHAPE: actual cubic tangent roster".into())}
    let upper=times.partition_point(|v|f64::from(*v)<=time);
    if upper==0{return Ok(vec![0.;width])}
    let lower=upper-1;
    if f64::from(times[lower])==time{
        let start=lower*stride+if outgoing{2*width}else{0};return Ok(values[start..start+width].iter().copied().map(f64::from).collect());
    }
    if upper==times.len(){return Ok(vec![0.;width])}
    let dt=f64::from(times[upper])-f64::from(times[lower]);if !dt.is_finite()||dt<=0.{return Err("E_CLOCK: distinct source cubic tangent keys".into())}
    let u=(time-f64::from(times[lower]))/dt;let u2=u*u;
    let result=(0..width).map(|i|{
        let a=f64::from(values[lower*stride+width+i]);let z=f64::from(values[upper*stride+width+i]);
        let m=f64::from(values[lower*stride+2*width+i]);let n=f64::from(values[upper*stride+i]);
        (6.*u2-6.*u)*(a-z)/dt+(3.*u2-4.*u+1.)*m+(3.*u2-2.*u)*n
    }).collect::<Vec<_>>();
    if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: original cubic morph tangent".into())}Ok(result)
}
pub(super) struct Motion{
    source:usize,target:usize,source_default:Vec<f32>,target_default:Vec<f32>,mapping:Vec<(usize,usize,f64)>,
    surface_witnesses:usize,surface_alignment:Option<&'static str>,basis_fit:Option<Value>,
    times:Vec<f32>,values:Vec<f32>,scheme:&'static str,baseline:Vec<Vec<f64>>,pub(super) track:Track,
}
impl Motion{
    pub(super) fn new(source:&Catalog,target:&Catalog,source_node:usize,times:Vec<f32>,values:Vec<f32>,scheme:&'static str,world:&[Matrix],b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let Some(a)=source.shapes.iter().find(|v|v.node==source_node)else{return Ok(None)};
        let width=a.default.len();let factor=if scheme=="CUBICSPLINE"{3}else{1};
        if times.len().checked_mul(width).and_then(|v|v.checked_mul(factor))!=Some(values.len())||values.iter().any(|v|!v.is_finite()){return Err("E_SHAPE: actual source morph key incidence".into());}
        let mut active=BTreeSet::new();
        for (i,key)in values.chunks_exact(width).enumerate(){
            b.charge(width as u64*8,c)?;
            let tangent=factor==3&&i%3!=1;
            for k in 0..width{if key[k]!=(if tangent{0.}else{a.default[k]}){active.insert(k);}}
        }
        if active.is_empty(){return Ok(None);}
        let mut possible=Vec::new();let mut ambiguous_exact=BTreeSet::new();
        // Preserve the established exact receiving path globally: no mixed
        // fit can consume its budget or introduce a second candidate while
        // any exact 1:1 target is independently available.
        for mixed in [false,true]{
            for (index,z)in target.shapes.iter().enumerate(){
                if mixed&&(z.default.len()<2||ambiguous_exact.contains(&index)){continue}
                let mut ambiguous=false;
                let result=b.with_live_scope(|b|->Result<Option<(usize,Vec<(usize,usize,f64)>,usize,Option<&'static str>,Option<Value>)>>{
                    let same=same_surface(a,z,b,c)?;
                    if same&&!mixed{return Ok(correspond_bases(a,z,&active,None,b,c)?.map(|rows|(index,rows,0,None,None)))}
                    let direct=b.with_live_scope(|b|->Result<Option<(Vec<(usize,usize,f64)>,usize,Option<Value>)>>{
                        let Some(relation)=correspondence::Relation::build(a,z,b,c)?else{return Ok(None)};
                        if mixed{Ok(relation.fit_subspace(a,z,&active,b,c)?.map(|(rows,proof)|(rows,relation.len(),Some(proof))))}
                        else{Ok(correspond_bases(a,z,&active,Some(&relation),b,c)?.map(|rows|(rows,relation.len(),None)))}
                    })?;
                    if let Some((rows,count,proof))=direct{return Ok(Some((index,rows,count,None,proof)))}
                    // The exact same world/incidence chart must not invent
                    // another symmetric orientation to resolve ambiguity.
                    if same{return Ok(None)}
                    let Some((source,targets,alignment))=correspondence::oriented_frames(a,z,b,c)?else{return Ok(None)};
                    let Some(prepared)=correspondence::PreparedFrames::new(a,z,[source,targets[0]],b,c)?else{return Ok(None)};
                    let probes=if !mixed&&alignment=="reciprocal-facet-normal-sampled-surface"{
                        correspondence::PreparedFrames::source_field_probes(a,source,&active,b,c)?
                    }else{Vec::new()};
                    let mut selected:Option<(Vec<(usize,usize,f64)>,usize,Option<Value>)>=None;
                    for &target in &targets{
                        let measured=b.with_live_scope(|b|->Result<Option<(Vec<(usize,usize,f64)>,usize,Option<Value>)>>{
                            if !mixed&&!prepared.plausible_fields(z,target,&probes,b,c)?{return Ok(None)}
                            let Some(relation)=prepared.relation(a,z,[source,target],b,c)?else{return Ok(None)};
                            if mixed{Ok(relation.fit_subspace(a,z,&active,b,c)?.map(|(rows,proof)|(rows,relation.len(),Some(proof))))}
                            else{Ok(correspond_bases(a,z,&active,Some(&relation),b,c)?.map(|rows|(rows,relation.len(),None)))}
                        })?;
                        if let Some((rows,count,proof))=measured{
                            let retained=(rows.len()as u64).checked_mul(32).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: qualified positional coefficient retention")?;
                            b.reserve(retained)?;
                            if let Some((old,_,_))=&selected{
                                if old.len()!=rows.len()||old.iter().zip(&rows).any(|(a,z)|a.0!=z.0||a.1!=z.1||
                                    (a.2-z.2).abs()>EPS*(a.2.abs().max(z.2.abs()))){ambiguous=true;return Ok(None)}
                                b.release(retained);
                            }else{selected=Some((rows,count,proof))}
                        }
                    }
                    Ok(selected.map(|(rows,count,proof)|(index,rows,count,Some(alignment),proof)))
                })?;
                if ambiguous&&!mixed{b.reserve(64)?;ambiguous_exact.insert(index);}
                if let Some(result)=result{
                    b.reserve((result.1.len()as u64).checked_mul(32).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: retained original receiving basis candidate")?)?;
                    possible.push(result);
                }
            }
            if !possible.is_empty(){break}
        }
        if possible.len()>1{
            // Name may resolve duplicate physical instances only after each
            // candidate independently proves its vertex and basis law.
            possible.retain(|(i,_,_,_,_)|a.name.is_some()&&a.name==target.shapes[*i].name);
        }
        if possible.len()!=1{return Ok(None);}
        let (target_index,mapping,surface_witnesses,surface_alignment,basis_fit)=possible.pop().unwrap();let z=&target.shapes[target_index];
        let mut baseline=Vec::new();
        for part in &z.parts{
            let faces=b.with_live_scope(|b|->Result<Vec<f64>>{
                let posed=part.pose(world,z.node,&z.default,b,c)?;
                b.reserve(part.faces.len()as u64*8)?;
                Ok(part.faces.iter().map(|&f|area(f.map(|i|posed[i]))).collect())
            })?;
            if faces.iter().any(|v|!v.is_finite()){return Ok(None);}
            b.reserve(faces.len()as u64*8)?;baseline.push(faces);
        }
        Ok(Some(Self{source:source_node,target:target_index,source_default:a.default.clone(),target_default:z.default.clone(),
            mapping,surface_witnesses,surface_alignment,basis_fit,times,values,scheme,baseline,track:Track{node:z.node,path:"weights",times:vec![],values:vec![],width:z.default.len()}}))
    }
    pub(super) fn target_node(&self)->usize{self.track.node}
    pub(super) fn coefficient_work(&self)->u64{(self.track.width as u64).saturating_mul(64).saturating_add((self.mapping.len()as u64).saturating_mul(32))}
    pub(super) fn agrees(&self,a:&[f32],z:&[f32])->bool{
        a.len()==z.len()&&a.iter().zip(z).all(|(&x,&y)|x.is_finite()&&y.is_finite()&&
            (f64::from(x)-f64::from(y)).abs()<=EPS*(1.+f64::from(x.abs().max(y.abs()))))
    }
    pub(super) fn preserved_curve(&self,lo:f64,hi:f64,frames:usize,fps:usize,closed:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Track,&'static str)>>{
        if !matches!(self.scheme,"LINEAR"|"STEP"|"CUBICSPLINE"){return Ok(None);}
        let duration=(frames-1)as f64/fps as f64;
        let mut keys=vec![lo];keys.extend(self.times.iter().map(|&v|f64::from(v)).filter(|&v|v>lo&&v<hi));keys.push(hi);
        let factor=if self.scheme=="CUBICSPLINE"{3}else{1};
        b.reserve((keys.len()as u64).checked_mul((self.track.width as u64).checked_mul(factor).and_then(|n|n.checked_add(1)).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: actual editable morph key width")?).ok_or("E_LIMIT: actual editable morph key retention")?)?;
        let mut track=Track{node:self.track.node,path:"weights",times:vec![],values:vec![],width:self.track.width};
        for &t in &keys{
            b.charge(self.coefficient_work().saturating_mul(if self.scheme=="CUBICSPLINE"{3}else{1}),c)?;
            let clock=retarget::clock_portable((t-lo)/(hi-lo)*duration,self.scheme=="STEP"&&t<hi);
            if !clock.is_finite()||track.times.last().is_some_and(|&v|clock<=v){return Ok(None);}
            let mut values=self.values(t)?;
            if closed&&t==hi{
                let first=self.values(lo)?;if !self.agrees(&values,&first){return Ok(None);}values=first;
            }
            track.times.push(clock);
            if self.scheme=="CUBICSPLINE"{
                let first=f64::from(self.times[0]);let last=f64::from(*self.times.last().unwrap());
                let incoming=if t==first&&lo<first{vec![0.;self.track.width]}else{self.tangent(t,false,(hi-lo)/duration)?};
                let outgoing=if t==last&&hi>last{vec![0.;self.track.width]}else{self.tangent(t,true,(hi-lo)/duration)?};
                track.values.extend(incoming);track.values.extend(values);track.values.extend(outgoing);
            }else{track.values.extend(values);}
        }
        let source=|time:f64|self.values(lo+(hi-lo)*(time/duration).clamp(0.,1.));
        for frame in 0..frames{
            b.charge(self.coefficient_work().saturating_mul(if self.scheme=="CUBICSPLINE"{3}else{1}),c)?;let time=frame as f64/fps as f64;
            let expected=if closed&&frame==frames-1{self.values(lo)?}else{source(time)?};
            if !self.agrees(&retarget::portable_sample(&track,self.scheme,time)?,&expected){return Ok(None);}
        }
        for pair in track.times.windows(2){
            let fractions:&[f64]=if self.scheme=="CUBICSPLINE"{&[0.2,0.5,0.8]}else{&[0.5]};
            for &u in fractions{b.charge(self.coefficient_work().saturating_mul(if self.scheme=="CUBICSPLINE"{3}else{1}),c)?;let time=f64::from(pair[0])+(f64::from(pair[1])-f64::from(pair[0]))*u;
                if !self.agrees(&retarget::portable_sample(&track,self.scheme,time)?,&source(time)?){return Ok(None);}
            }
        }
        Ok(Some((track,self.scheme)))
    }
    fn tangent(&self,time:f64,outgoing:bool,clock_ratio:f64)->Result<Vec<f32>>{
        let source=cubic_tangent(&self.times,&self.values,self.source_default.len(),time,outgoing)?;
        let mut result=vec![0f64;self.target_default.len()];
        for &(s,t,r)in &self.mapping{result[t]+=r*source[s]*clock_ratio;}
        let result=result.into_iter().map(|x|x as f32).collect::<Vec<_>>();
        if result.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: transformed portable cubic morph tangent".into())}Ok(result)
    }
    pub(super) fn values(&self,time:f64)->Result<Vec<f32>>{
        let source=sample_vector(&self.times,&self.values,self.source_default.len(),self.scheme,time)?;
        let mut out=self.target_default.iter().copied().map(f64::from).collect::<Vec<_>>();
        // Independent source directions can contribute to one receiving
        // physical basis. Sum all deltas relative to the original target
        // rest coefficient exactly once, then materialize portable weights.
        for &(s,t,r)in &self.mapping{out[t]+=r*(source[s]-f64::from(self.source_default[s]));}
        let out=out.into_iter().map(|v|v as f32).collect::<Vec<_>>();
        if out.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: original transformed morph weight".into());}Ok(out)
    }
    pub(super) fn verify(&self,catalog:&Catalog,world:&[Matrix],weights:&[f32],b:&mut Numeric,c:&AtomicBool)->Result<Option<usize>>{
        let shape=&catalog.shapes[self.target];let mut checked=0;
        for (part,base)in shape.parts.iter().zip(&self.baseline){
            let result=b.with_live_scope(|b|->Result<Option<usize>>{
                let points=part.pose(world,shape.node,weights,b,c)?;let mut checked=0;
                for (&face,&initial)in part.faces.iter().zip(base){
                    b.charge(64,c)?;let posed=area(face.map(|i|points[i]));
                    if !posed.is_finite()||initial>0.&&posed/initial<=f64::EPSILON.sqrt(){return Ok(None);}
                    if initial>0.{checked+=1;}
                }Ok(Some(checked))
            })?;
            let Some(result)=result else{return Ok(None)};checked+=result;
        }Ok((checked>0).then_some(checked))
    }
    /// Re-evaluate the exact combined skeletal and positional morph
    /// deformation under the independently sampled original source laws
    /// and the candidate serialized clock. Verify every original target
    /// vertex and all originally nondegenerate faces in both worlds.
    pub(super) fn same_transfer(&self,catalog:&Catalog,source_world:&[Matrix],emitted_world:&[Matrix],expected:&[f32],actual:&[f32],b:&mut Numeric,c:&AtomicBool)->Result<Option<usize>>{
        let shape=&catalog.shapes[self.target];let mut vertices=0usize;
        for (part,base)in shape.parts.iter().zip(&self.baseline){
            let result=b.with_live_scope(|b|->Result<Option<usize>>{
                let source=part.pose(source_world,shape.node,expected,b,c)?;
                let emitted=part.pose(emitted_world,shape.node,actual,b,c)?;
                for (&a,&z)in source.iter().zip(&emitted){
                    b.charge(64,c)?;
                    if norm(sub(a,z))>2.*EPS*shape.span.max(norm(a)).max(norm(z)){return Ok(None);}
                }
                for (&face,&initial)in part.faces.iter().zip(base){
                    b.charge(96,c)?;let a=area(face.map(|i|source[i]));let z=area(face.map(|i|emitted[i]));
                    if !a.is_finite()||!z.is_finite()||initial>0.&&(a/initial<=f64::EPSILON.sqrt()||z/initial<=f64::EPSILON.sqrt()){return Ok(None);}
                }
                Ok(Some(source.len()))
            })?;
            let Some(result)=result else{return Ok(None)};vertices=vertices.checked_add(result).ok_or("E_LIMIT: actual morph vertex checks")?;
        }Ok((vertices>0).then_some(vertices))
    }
    pub(super) fn evidence(&self,scheme:&str,qualified:bool)->Value{
        json!({"sourceNode":self.source,"targetNode":self.track.node,"path":"weights",
            "originalInterpolation":self.scheme,"exportedInterpolation":scheme,"originalCurveClockQualified":qualified,"originalKeyCount":self.times.len(),
            "actualMorphBasisCorrespondence":self.mapping.iter().map(|(s,t,r)|json!({"sourceBasis":s,"targetBasis":t,"coefficientScale":r})).collect::<Vec<_>>(),
            "relativeToOriginalTargetRestWeights":true,"independentUnseenMorphMeaningClaimed":false,"actualMorphBasisSubspaceFit":self.basis_fit,
            "surfaceCorrespondence":self.surface_alignment.unwrap_or_else(||if self.surface_witnesses>0{"reciprocal-sampled-original-surface"}else{"exact-original-vertex-incidence"}),
            "reciprocalVertexEdgeInteriorFieldWitnesses":self.surface_witnesses})
    }
}
impl Part{
    fn pose(&self,world:&[Matrix],node:usize,weights:&[f32],b:&mut Numeric,c:&AtomicBool)->Result<Vec<Vec3>>{
        b.reserve((self.palette.len()as u64).checked_mul(128).and_then(|v|v.checked_add(self.base.len()as u64*24)).ok_or("E_LIMIT: actual morph pose scratch")?)?;
        let palettes=self.palette.iter().map(|(i,m)|mul(world[*i],*m)).collect::<Vec<_>>();
        b.charge(palettes.len()as u64*128,c)?;
        let mut out=Vec::new();
        for (i,&p)in self.base.iter().enumerate(){
            b.charge((self.deltas.len()as u64).checked_mul(32).and_then(|v|v.checked_add(self.influences[i].len()as u64*96+64)).ok_or("E_LIMIT: actual morph posed surface work")?,c)?;
            let p=self.deltas.iter().zip(weights).fold(p,|p,(d,w)|d.as_ref().map_or(p,|v|add(p,scale(v[i],f64::from(*w)))));
            let p=if palettes.is_empty(){point(world[node],p)}else{self.influences[i].iter().fold(ZERO,|sum,&(j,w)|add(sum,scale(point(palettes[j],p),w)))};
            if p.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual posed morph surface".into());}
            out.push(p);
        }Ok(out)
    }
}
