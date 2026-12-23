//! Actual native Beer-Lambert transport through retained posed closed shells.
//! Homogeneous or spatially affine extinction, with separately admitted
//! single scattering through the same actual metric shell intervals.
use super::{position,Asset,NativeView,V3};
use crate::{native_geometry::{exact_affine_enclosure,orientation_2d,Bvh,Interval,Ray},owned_inference::Budget,owned_mechanics::interval::{self,Range},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[derive(Clone,Copy,Debug)]
pub(super) struct Policy{pairs:usize,crossings:usize,uncertainty:f64,optical:Option<f64>,scatter_samples:usize,
    multiple:Option<MultipleScattering>}
#[derive(Clone,Copy,Debug)]
pub(super) struct MultipleScattering{pub orders:usize,pub directions:usize,pub chord_samples:usize}
impl MultipleScattering{
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!="asterion.native-bounded-volume-scattering-orders/1"||value.as_object().is_none_or(|v|v.len()!=4){
            return Err("E_TYPE: exact signed multiple-volume-scattering policy".into());
        }
        let count=|field:&str,maximum:u64|->Result<usize>{Ok(usize::try_from(value[field].as_u64()
            .filter(|v|(2..=maximum).contains(v)).ok_or("E_LIMIT: explicit higher scattering order or integration extent")?)?)};
        Ok(Self{orders:count("maximumScatteringOrders",8_000_000)?,directions:count("directionsPerInteraction",256)?,
            chord_samples:count("samplesPerInterVolumeChord",256)?})
    }
    fn value(self)->Value{json!({"schema":"asterion.native-bounded-volume-scattering-orders/1",
        "maximumScatteringOrders":self.orders,"directionsPerInteraction":self.directions,"samplesPerInterVolumeChord":self.chord_samples})}
}
impl Policy{
    pub(super) fn read(v:&Value)->Result<Self>{
        let scatter_samples=usize::try_from(v.get("singleScatteringSamplesPerChord").map(|v|v.as_u64()
            .filter(|n|(2..=256).contains(n)).ok_or("E_LIMIT: explicit camera quadrature grant per native scattering chord"))
            .transpose()?.unwrap_or(0))?;
        let multiple=v.get("multipleScattering").map(MultipleScattering::read).transpose()?;
        if multiple.is_some()&&scatter_samples==0{
            return Err("E_SCOPE: further physical scattering orders need the actual camera quadrature and one-scatter source".into());
        }
        let extra=usize::from(scatter_samples!=0)+usize::from(multiple.is_some());
        let optical=match v["schema"].as_str(){
            Some("asterion.native-posed-homogeneous-absorption/1") if v.as_object().is_some_and(|m|m.len()==4+extra)=>None,
            Some("asterion.native-posed-affine-absorption/1") if v.as_object().is_some_and(|m|m.len()==5+extra)=>
                Some(v["maximumOpticalDepthUncertainty"].as_f64().filter(|v|v.is_finite()&&*v>0.)
                    .ok_or("E_SCOPE: independently directed affine optical uncertainty grant")?),
            _=>return Err("E_SCOPE: exact signed native volume ray policy".into()),
        };
        let pairs=usize::try_from(v["maximumIndependentShellPairs"].as_u64().filter(|n|(1..=16_777_216).contains(n))
            .ok_or("E_LIMIT: actual native volume shell pair grant")?)?;
        let crossings=usize::try_from(v["maximumCrossingsPerRay"].as_u64().filter(|n|(2..=16_777_216).contains(n))
            .ok_or("E_LIMIT: all actual ordered native volume crossings")?)?;
        let uncertainty=v["maximumPathLengthUncertaintyMetres"].as_f64().filter(|v|v.is_finite()&&*v>0.)
            .ok_or("E_SCOPE: positive independent native volume metric uncertainty bound")?;
        Ok(Self{pairs,crossings,uncertainty,optical,scatter_samples,multiple})
    }
    pub(super) fn includes_affine(self)->bool{self.optical.is_some()}
    pub(super) fn scatter_samples(self)->usize{self.scatter_samples}
    pub(super) fn multiple(self)->Option<MultipleScattering>{self.multiple}
    pub(super) fn value(self)->Value{
        let mut result=json!({"schema":if self.optical.is_some(){"asterion.native-posed-affine-absorption/1"}
                else{"asterion.native-posed-homogeneous-absorption/1"},
            "maximumIndependentShellPairs":self.pairs,"maximumCrossingsPerRay":self.crossings,"maximumPathLengthUncertaintyMetres":self.uncertainty});
        if let Some(optical)=self.optical{result["maximumOpticalDepthUncertainty"]=json!(optical);}
        if self.scatter_samples!=0{result["singleScatteringSamplesPerChord"]=json!(self.scatter_samples);}
        if let Some(policy)=self.multiple{result["multipleScattering"]=policy.value();}
        result
    }
}

#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) enum Law{
    Homogeneous(V3),
    Participating{absorption:V3,scattering:V3,anisotropy:f32},
    Affine{base:V3,origin:V3,gradients:[V3;3]},
}
impl Law{
    fn admit(self,instance:&super::Instance,policy:Policy,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if matches!(self,Self::Participating{..})&&policy.scatter_samples==0{
            return Err("E_SCOPE: native participating medium requires signed camera single-scattering quadrature".into());
        }
        let Self::Affine{base,origin,gradients}=self else{return Ok(());};
        if policy.optical.is_none(){return Err("E_SCOPE: actual spatially affine absorption needs the separate optical depth grant".into());}
        b.with_live_scope(|b|{
            let geometry=&instance.geometry;
            b.reserve(u64::try_from(geometry.positions.len())?.checked_add(128).ok_or("E_LIMIT: posed affine shell vertex use")?)?;
            let mut seen=vec![false;geometry.positions.len()];
            for face in &geometry.triangles{for &i in face{
                b.charge(48,c)?;
                if std::mem::replace(&mut seen[i as usize],true){continue;}
                let p=position(instance.world,geometry.positions[i as usize]).map(f64::from);
                for (k,g) in gradients.iter().enumerate(){
                    let g=g.map(f64::from);
                    let coeff=[g[0],g[1],g[2],-g[0],-g[1],-g[2]];
                    let at=[p[0],p[1],p[2],f64::from(origin[0]),f64::from(origin[1]),f64::from(origin[2])];
                    let [lo,_]=exact_affine_enclosure(&coeff,&at,f64::from(base[k]),b,c)?;
                    // The actual occupied interior lies in the convex hull
                    // of its independently closed indexed boundary.
                    if lo<0.{return Err("E_EVIDENCE: signed spatial absorption becomes negative on the actual posed volume".into());}
                }
            }}
            Ok(())
        })?;
        Ok(())
    }
    fn at(self,k:usize,point:[Range;3])->Result<Range>{
        match self{
            Self::Homogeneous(coefficient)=>Ok(Range::exact(f64::from(coefficient[k]))),
            Self::Participating{absorption,scattering,..}=>Ok(Range::exact(f64::from(absorption[k]))
                .add(Range::exact(f64::from(scattering[k])))),
            Self::Affine{base,origin,gradients}=>{
                let value=(0..3).fold(Range::exact(f64::from(base[k])),|sum,axis|
                    sum.add(Range::exact(f64::from(gradients[k][axis])).mul(point[axis].sub(Range::exact(f64::from(origin[axis]))))));
                if !value.defined||value.high<0.{return Err("E_NUMERIC: actual directed affine absorption coefficient".into());}
                // Nonnegative on each admitted posed shell by its exact
                // world vertex certificate, including a true zero density.
                Ok(Range::interval(value.low.max(0.),value.high))
            }
        }
    }
}

#[derive(Clone,Copy)]struct Surface{instance:usize,triangle:usize,medium:usize,edge_mates:[usize;3],vertices:[u32;3],degrees:[usize;3]}
pub(super) struct Volumes{tree:Bvh,faces:Vec<Surface>,media:Vec<(Law,f32)>,policy:Policy,scattering:bool}
#[derive(Clone,Copy)]struct Crossing{medium:usize,parameter:Range,face:usize,mate:Option<usize>,front_facing:bool,vertex:Option<(u32,usize,usize)>}
#[derive(Clone,Copy)]struct Segment{start:Range,end:Range,coefficient:Law,density:f32}
pub(super) struct Path{segments:Vec<Segment>,metric:Range,uncertainty:f64,optical:Option<f64>,ray:Ray}

fn verify_closed(instance:&super::Instance,grant:usize,remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;3]>>{
    let g=&instance.geometry;
    let mates=b.with_live_scope(|b|{
        b.reserve(u64::try_from(g.positions.len())?.checked_mul(160)
            .and_then(|v|v.checked_add(u64::try_from(g.triangles.len()).ok()?.checked_mul(512)?))
            .ok_or("E_LIMIT: actual posed volume topology and metric proof workspace")?)?;
        let mut edges=BTreeMap::<[u32;2],([u32;2],usize,usize)>::new();
        let mut mates=vec![[usize::MAX;3];g.triangles.len()];
        let mut source=Vec::new();source.try_reserve_exact(g.triangles.len())?;
        for (face_index,&face) in g.triangles.iter().enumerate(){
            for i in 0..3{
                b.charge(160,c)?;
                let a=face[(i+1)%3];let z=face[(i+2)%3];let key=[a.min(z),a.max(z)];
                if a==z{return Err("E_EVIDENCE: native volume boundary repeats a vertex in one edge".into());}
                if let Some(&(direction,earlier,opposite))=edges.get(&key){
                    if mates[earlier][opposite]!=usize::MAX||direction!=[z,a]{
                        return Err("E_EVIDENCE: native volume needs a consistently oriented two-sided shell".into());
                    }
                    mates[earlier][opposite]=face_index;mates[face_index][i]=earlier;
                }else{edges.insert(key,([a,z],face_index,i));}
            }
            source.push(face.map(|i|i as usize));
        }
        if source.is_empty()||mates.iter().any(|row|row.contains(&usize::MAX)){
            return Err("E_EVIDENCE: actual native absorbing boundary is not closed".into());
        }
        let vertex=|i:usize|position(instance.world,g.positions[i]).map(f64::from);
        for face in &source{
            let points=face.map(vertex);
            let mut binary_nondegenerate=false;
            for axis in 0..3{
                if !orientation_2d(points.map(|q|[q[(axis+1)%3],q[(axis+2)%3]]),b,c)?.is_eq(){
                    binary_nondegenerate=true;break;
                }
            }
            if !binary_nondegenerate{return Err("E_EVIDENCE: actual posed absorbing shell has a degenerate triangle".into());}
        }
        let tree=Bvh::build(source.len(),8,|i|Ok(source[i].map(vertex)),b,c)?;
        let (actual,conflicts)=tree.surface_intersections(&source,grant.min(*remaining),1,b,c)?;
        *remaining=remaining.checked_sub(actual).ok_or("E_LIMIT: cumulative independent volume pairs")?;
        if !conflicts.is_empty(){return Err("E_EVIDENCE: actual native absorbing shell self-intersects".into());}
        Ok(mates)
    })?;
    b.reserve(u64::try_from(mates.capacity())?.checked_mul(24).ok_or("E_LIMIT: retained exact volume adjacency")?)?;
    Ok(mates)
}
pub(super) fn boundary_digest(points:usize,triangles:usize,mut point:impl FnMut(usize)->Result<V3>,
    mut triangle:impl FnMut(usize)->Result<[u32;3]>,c:&AtomicBool)->Result<String>{
    let mut digest=Sha256::new();digest.update(b"asterion:measured-affine-world-boundary/v1");
    digest.update(u64::try_from(points)?.to_le_bytes());digest.update(u64::try_from(triangles)?.to_le_bytes());
    for i in 0..points{
        if i%1024==0{crate::component::check(c)?;}
        for coordinate in point(i)?{
            let bits=if coordinate==0.{0}else{coordinate.to_bits()};
            digest.update(bits.to_le_bytes());
        }
    }
    for i in 0..triangles{
        if i%1024==0{crate::component::check(c)?;}
        for index in triangle(i)?{digest.update(index.to_le_bytes());}
    }
    Ok(format!("{:x}",digest.finalize()))
}
pub(super) fn posed_boundary_digest(instance:&super::Instance,c:&AtomicBool)->Result<String>{
    let mesh=&instance.geometry;
    boundary_digest(mesh.positions.len(),mesh.triangles.len(),|i|Ok(position(instance.world,mesh.positions[i])),|i|Ok(mesh.triangles[i]),c)
}

impl Volumes{
    pub(super) fn has_scattering(&self)->bool{
        self.scattering
    }
    pub(super) fn prepare(asset:&Asset,view:&NativeView,policy:Option<Policy>,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let mut active=Vec::new();let mut triangles=0usize;let mut scratch=0u64;
        for (i,instance) in asset.instances.iter().enumerate().filter(|(_,i)|view.includes(i)){
            let mut law=None;let mut found=0usize;
            for t in 0..instance.geometry.triangles.len(){
                b.charge(32,c)?;
                let material=&asset.materials[instance.face_material(t)];
                let Some(coefficient)=material.volume_absorption else{continue;};
                if material.base[3]!=0.||!material.blend{
                    return Err("E_SCOPE: material animation cannot give an enrolled clear volume boundary a competing surface opacity".into());
                }
                let density=material.volume_density;
                if !density.is_finite()||density<0.{return Err("E_SCOPE: actual sampled volume density must be passive".into());}
                if law.is_some_and(|v|v!=(coefficient,density)){return Err("E_SCOPE: one actual absorbing density law per closed native instance".into());}
                law=Some((coefficient,density));found+=1;
            }
            if let Some(law)=law{
                if policy.is_none(){return Err("E_SCOPE: actual absorbing geometry needs explicitly admitted native volume transport".into());}
                if found!=instance.geometry.triangles.len(){return Err("E_SCOPE: entire exact native boundary must use one enrolled homogeneous absorbing law".into());}
                triangles=triangles.checked_add(found).ok_or("E_LIMIT: actual native absorbing triangle population")?;
                b.reserve(192)?;scratch+=192;active.push((i,law));
            }
        }
        if let Some(retained)=asset.description.get("measuredNativeAffineShell"){
            let mut targets=active.iter().filter(|(index,_)|{
                let item=&asset.instances[*index];
                retained["node"].as_u64()==Some(item.node as u64)&&retained["primitive"].as_u64()==Some(item.primitive as u64)
            });
            let (index,(law,density))=targets.next().ok_or("E_SCOPE: selected native optical production must retain its actual calibrated affine shell")?;
            let instance=&asset.instances[*index];let mesh=&instance.geometry;
            b.charge(u64::try_from(mesh.positions.len())?.checked_add(u64::try_from(mesh.triangles.len())?)
                .and_then(|n|n.checked_mul(64)).ok_or("E_LIMIT: original measured affine boundary observation")?,c)?;
            let boundary=posed_boundary_digest(instance,c)?;
            if targets.next().is_some()||*density!=1.||!matches!(law,Law::Affine{..})||
                retained["boundarySha256"]!=boundary.as_str(){
                return Err("E_SCOPE: world-calibrated affine material cannot silently follow an unmeasured moving shell or animated density".into());
            }
        }
        if active.is_empty(){return Ok(None);}
        let policy=policy.ok_or("E_SCOPE: explicit native volume profile")?;
        b.reserve(u64::try_from(triangles)?.checked_mul(128).ok_or("E_LIMIT: retained native absorbing triangle and vertex bindings")?)?;
        let mut faces=Vec::new();faces.try_reserve_exact(triangles)?;
        b.reserve(u64::try_from(active.len())?.checked_mul(112).ok_or("E_LIMIT: retained actual absorption laws")?)?;
        let mut media=Vec::new();media.try_reserve_exact(active.len())?;let mut scattering=false;
        let mut remaining=policy.pairs;
        for (index,law) in active{
            let instance=&asset.instances[index];
            let mates=verify_closed(instance,policy.pairs,&mut remaining,b,c)?;
            law.0.admit(instance,policy,b,c)?;
            scattering|=matches!(law.0,Law::Participating{..});
            let retained=u64::try_from(mates.capacity())?.checked_mul(24).ok_or("E_LIMIT: actual checked volume adjacency bytes")?;
            let medium=media.len();media.push(law);let first=faces.len();
            let scratch=u64::try_from(instance.geometry.positions.len())?.checked_mul(16).ok_or("E_LIMIT: actual original volume vertex degrees")?;
            b.reserve(scratch)?;
            let mut degrees=vec![0usize;instance.geometry.positions.len()];
            for triangle in &instance.geometry.triangles{for &vertex in triangle{
                b.charge(12,c)?;
                let degree=&mut degrees[vertex as usize];
                *degree=degree.checked_add(1).ok_or("E_LIMIT: native volume vertex incident face count")?;
            }}
            for (triangle,edge_mates) in mates.into_iter().enumerate(){
                b.charge(56,c)?;
                let vertices=instance.geometry.triangles[triangle];
                faces.push(Surface{instance:index,triangle,medium,edge_mates:edge_mates.map(|v|first+v),
                    vertices,degrees:vertices.map(|v|degrees[v as usize])});
            }
            drop(degrees);b.release(scratch);
            b.release(retained);
        }
        b.release(scratch);
        let tree=Bvh::build(faces.len(),8,|i|{
            let row=faces[i];let instance=&asset.instances[row.instance];let g=&instance.geometry;
            Ok(g.triangles[row.triangle].map(|i|position(instance.world,g.positions[i as usize]).map(f64::from)))
        },b,c)?;
        Ok(Some(Self{tree,faces,media,policy,scattering}))
    }
    pub(super) fn trace(&self,ray:Ray,b:&mut Budget,c:&AtomicBool)->Result<Path>{
        let path=b.with_live_scope(|b|->Result<Path>{
            let observed=self.tree.ordered_hits(ray,Interval::open(0.,f64::INFINITY),self.policy.crossings,b,c)?;
            let count=observed.len();
            b.reserve(u64::try_from(count)?.checked_mul(640).ok_or("E_LIMIT: retained exact volume ray boundary and path workspace")?)?;
            let mut hits=Vec::new();hits.try_reserve_exact(count)?;
            let mut by_face=BTreeMap::new();
            let mut vertex_clusters=BTreeMap::<(usize,u32),Vec<usize>>::new();
            for hit in observed{
                b.charge(224,c)?;
                let surface=self.faces[hit.index];
                let mut zeros=[0usize;3];let mut used=0;
                for (i,bound) in hit.barycentric_bounds.iter().enumerate(){
                    if bound[0]>0.{continue;}
                    if *bound!=[0.;2]{return Err("E_UNIDENTIFIED: actual native volume barycentric incidence".into());}
                    zeros[used]=i;used+=1;
                }
                let (edge,vertex)=match used{
                    0=>(None,None),
                    1=>(Some(zeros[0]),None),
                    2=>{
                        let corner=3-zeros[0]-zeros[1];
                        if hit.barycentric_bounds[corner]!=[1.;2]{return Err("E_INTEGRITY: exact original vertex weights".into());}
                        let id=surface.vertices[corner];
                        vertex_clusters.entry((surface.medium,id)).or_default().push(hits.len());
                        (None,Some((id,corner,surface.degrees[corner])))
                    },
                    _=>return Err("E_INTEGRITY: invalid exact volume hit barycentrics".into()),
                };
                let bound=Range::interval(hit.parameter_bounds[0],hit.parameter_bounds[1]);
                if !bound.defined||bound.low<0.{return Err("E_NUMERIC: directed native volume ray metric parameter".into());}
                if by_face.insert(hit.index,hits.len()).is_some(){return Err("E_INTEGRITY: duplicated original volume ray hit".into());}
                hits.push(Crossing{medium:surface.medium,parameter:bound,face:hit.index,
                    mate:edge.map(|i|surface.edge_mates[i]),front_facing:hit.front_facing,vertex});
            }
            // Two exact transversal hits on the same original indexed edge
            // describe one crossing when facing agrees, or a tangent when it
            // opposes. No closeness epsilon merges nearby independent shells.
            let mut keep=vec![true;count];
            for (index,entry) in hits.iter().enumerate(){
                b.charge(64,c)?;
                let Some(mate)=entry.mate else{continue;};
                if !keep[index]{continue;}
                let i=*by_face.get(&mate).ok_or("E_UNIDENTIFIED: actual volume ray lacks the second transverse side of its shared edge")?;
                let other=hits[i];
                if i<=index||other.medium!=entry.medium||other.mate!=Some(entry.face)||
                    other.parameter.low!=entry.parameter.low||other.parameter.high!=entry.parameter.high{
                    return Err("E_INTEGRITY: actual exact volume edge hit order and metric parameter disagree".into());
                }
                keep[i]=false;keep[index]=entry.front_facing==other.front_facing;
            }
            for ((medium,vertex),indices) in vertex_clusters{
                b.charge(u64::try_from(indices.len())?.checked_mul(96).ok_or("E_LIMIT: actual original volume fan work")?,c)?;
                let first=hits[indices[0]];let bounds=first.parameter;
                if first.vertex.is_none_or(|(_,_,degree)|degree!=indices.len()){
                    return Err("E_UNIDENTIFIED: actual volume vertex lacks one or more transverse original fan faces".into());
                }
                let mut connected=BTreeSet::new();
                let mut next=vec![indices[0]];
                while let Some(i)=next.pop(){
                    b.charge(128,c)?;
                    if !connected.insert(i){continue;}
                    let hit=hits[i];
                    let (id,corner,degree)=hit.vertex.ok_or("E_BINDING: actual original fan vertex incidence")?;
                    if hit.medium!=medium||id!=vertex||degree!=indices.len()||hit.parameter.low!=bounds.low||hit.parameter.high!=bounds.high{
                        return Err("E_INTEGRITY: exact volume fan incidence or world hit parameter disagreement".into());
                    }
                    for direction in [(corner+1)%3,(corner+2)%3]{
                        let original=self.faces[hit.face].edge_mates[direction];
                        let matched=*by_face.get(&original).ok_or("E_UNIDENTIFIED: incomplete actual transverse original volume vertex fan")?;
                        if !connected.contains(&matched){next.push(matched);}
                    }
                }
                if connected.len()!=indices.len(){return Err("E_UNIDENTIFIED: actual native volume has separate vertex fan components".into());}
                let fan=indices.iter().map(|&i|{
                    let hit=hits[i];let corner=hit.vertex.ok_or("E_BINDING: certified actual volume fan corner")?.1;
                    Ok((hit.face,corner))
                }).collect::<Result<Vec<_>>>()?;
                let crossing=self.tree.vertex_fan_crossing(&fan,ray.direction,b,c)?;
                for &i in &indices{keep[i]=false;}
                keep[indices[0]]=crossing;
            }
            let metric=if count==0{Range::exact(1.)}else{
                interval::sqrt_range(ray.direction.iter().fold(Range::exact(0.),|sum,v|sum.add(Range::exact(*v).square())),b,c)?
            };
            if !metric.defined||metric.low<=0.{return Err("E_NUMERIC: actual native absorption ray metric norm".into());}
            // A closed bounded shell is outside at infinity, even if the
            // receiver itself starts inside. Work backwards to obtain the
            // exact interior segments without camera-side assumptions.
            let mut open=BTreeMap::<usize,Crossing>::new();let mut segments=Vec::new();segments.try_reserve_exact(count)?;
            for (entry,keep) in hits.into_iter().zip(keep).rev(){
                b.charge(144,c)?;
                if !keep{continue;}
                if let Some(other)=open.remove(&entry.medium){
                    segments.push(Segment{start:entry.parameter,end:other.parameter,coefficient:self.media[entry.medium].0,density:self.media[entry.medium].1});
                }else{open.insert(entry.medium,entry);}
            }
            for entry in open.into_values(){
                b.charge(48,c)?;
                segments.push(Segment{start:Range::exact(0.),end:entry.parameter,coefficient:self.media[entry.medium].0,density:self.media[entry.medium].1});
            }
            Ok(Path{segments,metric,uncertainty:self.policy.uncertainty,optical:self.policy.optical,ray})
        })?;
        b.reserve(path.retained_bytes()?)?;
        Ok(path)
    }
}
pub(super) struct ScatterSite{
    pub point:[f64;3],pub parameter:f64,pub weighted_scattering:[f64;3],
    pub anisotropy:f64,pub view_transmission:[f64;3],
}
impl Path{
    pub(super) fn segment_count(&self)->usize{self.segments.len()}
    pub(super) fn retained_bytes(&self)->Result<u64>{u64::try_from(self.segments.capacity())?
        .checked_mul(u64::try_from(std::mem::size_of::<Segment>())?)
        .ok_or_else(||"E_LIMIT: live actual posed volume path intervals".into())}
    pub(super) fn event_probability(&self,maximum:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<[f64;3]>{
        Ok(self.depth_at(maximum.map(|d|[d;2]),b,c)?.map(|depth|-libm::expm1(-depth)))
    }
    /// One midpoint quadrature node on the actual clipped world chord.
    /// Overlapping media contribute separately but every node traverses
    /// the total extinction of all intervening media on its camera path.
    pub(super) fn scatter_site(&self,segment:usize,index:usize,samples:usize,maximum:f64,
        b:&mut Budget,c:&AtomicBool)->Result<Option<ScatterSite>>{
        b.charge(96,c)?;
        let segment=&self.segments[segment];
        let Law::Participating{scattering,anisotropy,..}=segment.coefficient else{return Ok(None);};
        if segment.density==0.||segment.start.low>=maximum{return Ok(None);}
        let start=Range::interval(segment.start.low.min(maximum),segment.start.high.min(maximum));
        let end=Range::interval(segment.end.low.min(maximum),segment.end.high.min(maximum));
        let length=end.sub(start).mul(self.metric);
        if !length.defined||length.high-length.low>self.uncertainty{
            return Err("E_UNIDENTIFIED: actual scattering chord exceeds its signed metric uncertainty".into());
        }
        if length.high<=0.{return Ok(None);}
        let a=start.low*0.5+start.high*0.5;
        let z=end.low*0.5+end.high*0.5;
        let t=|fraction:f64|a+(z-a)*(fraction/samples as f64);
        let parameter=t(index as f64+0.5);
        if !parameter.is_finite()||parameter<0.||parameter>maximum{
            return Err("E_NUMERIC: finite actual scattering site on the clipped camera ray".into());
        }
        let point=std::array::from_fn(|k|self.ray.direction[k].mul_add(parameter,self.ray.origin[k]));
        if point.iter().any(|v|!v.is_finite()){
            return Err("E_NUMERIC: finite actual world scattering coordinate".into());
        }
        let step=(length.low.max(0.)*0.5+length.high*0.5)/samples as f64;
        let weighted_scattering=scattering.map(|v|f64::from(v)*f64::from(segment.density)*step);
        // Integrate the camera exponential analytically for constant
        // extinction over this cell. For varying extinction this is its
        // bounded log-linear quadrature, not a claim of exact integration.
        let bounds=[t(index as f64),t(index as f64+1.)];
        let first=self.depth_at(Some([bounds[0];2]),b,c)?;
        let last=self.depth_at(Some([bounds[1];2]),b,c)?;
        let view_transmission=std::array::from_fn(|k|{
            let delta=(last[k]-first[k]).max(0.);
            let shape=if delta>0.{-libm::expm1(-delta)/delta}else{1.};
            libm::exp(-first[k])*shape
        });
        Ok(Some(ScatterSite{point,parameter,weighted_scattering,anisotropy:f64::from(anisotropy),view_transmission}))
    }
    pub(super) fn measured_extent(&self,detector_parameter:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        if !detector_parameter.is_finite()||detector_parameter<=0.||self.segments.is_empty(){
            return Err("E_EVIDENCE: measured transmission needs a closed shell crossing before its calibrated detector".into());
        }
        let mut total=Range::exact(0.);
        for segment in &self.segments{
            b.charge(112,c)?;
            if segment.start.low<=0.||segment.end.high>=detector_parameter{
                return Err("E_EVIDENCE: measured original light and detector must both be outside the actual closed specimen".into());
            }
            let length=segment.end.sub(segment.start).mul(self.metric);
            if !length.defined||length.low<=0.{return Err("E_UNIDENTIFIED: actual measured optical path is not securely resolved".into());}
            total=total.add(length);
        }
        let uncertainty=Range::exact(total.high).sub(Range::exact(total.low));
        if !total.defined||!uncertainty.defined||uncertainty.high>self.uncertainty{
            return Err("E_UNIDENTIFIED: cumulative optical path uncertainty exceeds the measured shell grant".into());
        }
        Ok(total)
    }
    /// Independent actual metric chord and its first world moments. These
    /// are design-matrix observations, not chosen material coefficients.
    pub(super) fn measured_moments(&self,detector:f64,origin:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<[Range;4]>{
        let length=self.measured_extent(detector,b,c)?;
        let mut total=[length,Range::exact(0.),Range::exact(0.),Range::exact(0.)];
        for segment in &self.segments{
            b.charge(384,c)?;
            let l=segment.end.sub(segment.start).mul(self.metric);
            let centre=segment.start.add(segment.end).mul(Range::exact(0.5));
            for (axis,&origin) in origin.iter().enumerate(){
                let coordinate=Range::exact(self.ray.origin[axis]).sub(Range::exact(origin))
                    .add(Range::exact(self.ray.direction[axis]).mul(centre));
                total[axis+1]=total[axis+1].add(l.mul(coordinate));
            }
        }
        if total.iter().any(|v|!v.defined){return Err("E_UNIDENTIFIED: finite original world optical path moments".into());}
        Ok(total)
    }

    pub(super) fn at(&self,parameter:Option<[f64;2]>,b:&mut Budget,c:&AtomicBool)->Result<V3>{
        Ok(self.depth_at(parameter,b,c)?.map(|depth|libm::exp(-depth)as f32))
    }
    fn depth_at(&self,parameter:Option<[f64;2]>,b:&mut Budget,c:&AtomicBool)->Result<[f64;3]>{
        let mut depth=[Range::exact(0.);3];
        for segment in &self.segments{
            b.charge(240,c)?;
            if parameter.is_some_and(|[_,upper]|upper<=segment.start.low){continue;}
            let clip=|p:Range|match parameter{
                Some([a,z])=>Range::interval(p.low.min(a),p.high.min(z)),None=>p,
            };
            let [start,end]=[clip(segment.start),clip(segment.end)];
            let length=end.sub(start);
            if !length.defined{return Err("E_NUMERIC: actual finite native absorption interval".into());}
            let length=Range::interval(length.low.max(0.),length.high.max(0.)).mul(self.metric);
            let uncertainty=Range::exact(length.high).sub(Range::exact(length.low));
            if !length.defined||!uncertainty.defined||uncertainty.high>self.uncertainty{
                return Err("E_UNIDENTIFIED: directed native volume path length exceeds its signed uncertainty grant".into());
            }
            if length.high==0.{continue;}
            let point=if matches!(segment.coefficient,Law::Affine{..}){
                b.charge(224,c)?;
                let centre=start.mul(Range::exact(0.5)).add(end.mul(Range::exact(0.5)));
                std::array::from_fn(|axis|Range::exact(self.ray.origin[axis]).add(Range::exact(self.ray.direction[axis]).mul(centre)))
            }else{[Range::exact(0.);3]};
            // The mean of an affine law along a straight segment is its
            // exact law at the midpoint. No sampling/step bias is hidden.
            for (k,section) in depth.iter_mut().enumerate(){*section=section.add(length.mul(segment.coefficient.at(k,point)?).mul(Range::exact(f64::from(segment.density))));}
        }
        for range in &depth{
            if !range.defined{return Err("E_NUMERIC: finite accumulated native absorption".into());}
            if let Some(maximum)=self.optical{
                let spread=Range::exact(range.high).sub(Range::exact(range.low));
                if !spread.defined||spread.high>maximum{return Err("E_UNIDENTIFIED: independently directed affine optical depth exceeds its signed uncertainty".into());}
            }
        }
        let value=depth.map(|d|(d.low*0.5+d.high*0.5).max(0.));
        if value.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite accumulated camera optical depth".into());}
        Ok(value)
    }
}
