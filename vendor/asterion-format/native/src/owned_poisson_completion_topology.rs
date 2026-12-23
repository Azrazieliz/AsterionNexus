//! Compare complete alternate hidden patch topologies at an exact fitted shell.
//! Measured triangles keep their actual positions and source-face correspondence.
use super::*;
#[path="owned_poisson_completion_channel.rs"]mod channel;
use crate::native_geometry::{shell_orientation,ShellLocation};
use std::cmp::Ordering;

struct Shell{faces:Vec<usize>,minimum:Point,maximum:Point,normalized_volume:f64,parent:Option<usize>,depth:usize}
struct ShellGeometry<'a>{vertices:&'a[Point],faces:&'a[[usize;3]],shells:&'a[Shell],face_shells:&'a[usize]}
struct Mesh{
    vertices:Vec<Point>, faces:Vec<[usize;3]>, face_sources:Vec<Option<usize>>,
    normals:Vec<Point>, topology:[usize;3], pairs:usize, volume:f64,normalized_volume:f64,
    shells:Vec<Shell>,face_shells:Vec<usize>,forest_digest:String,
}
impl Mesh{
    fn cavities(&self)->usize{self.shells.iter().filter(|shell|shell.depth%2==1).count()}
    fn islands(&self)->usize{self.shells.iter().filter(|shell|shell.depth>0&&shell.depth%2==0).count()}
    fn signature(&self)->([usize;3],usize,String){(self.topology,self.cavities(),self.forest_digest.clone())}
}

fn request_digest(component:&Value,frame:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let available=b.max_bytes.saturating_sub(b.live_bytes);
        let extent=crate::native_program::value_bytes(&component["vertices"],available,0)?
            .checked_add(crate::native_program::value_bytes(&component["triangles"],available,0)?)
            .ok_or("E_LIMIT: topology reference digest")?;
        b.reserve(extent.checked_add(1024).ok_or("E_LIMIT: topology reference digest")?)?;
        let geometry=json!({"frame":frame,"units":"m","components":[{"id":component["id"],
            "vertices":component["vertices"],"triangles":component["triangles"]}]});
        let (_,encoded)=crate::native_program::canonical_extent(&geometry,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(encoded.checked_mul(2).ok_or("E_LIMIT: exact topology reference digest work")?,c)?;
        crate::operative::digest("K01-measured-body-bind-geometry/v1",&geometry)
    })
}

fn indices(row:&Value,n:usize)->Result<[usize;3]>{
    let f=array(row)?;
    if f.len()!=3{return Err("E_TOPOLOGY: actual hidden patch triangle".into());}
    let id=[count(&f[0])?,count(&f[1])?,count(&f[2])?];
    if id.iter().any(|i|*i>=n)||id[0]==id[1]||id[0]==id[2]||id[1]==id[2]{
        return Err("E_TOPOLOGY: distinct exact hidden patch vertex incidence".into());
    }
    Ok(id)
}

fn boundary(faces:impl Iterator<Item=[usize;3]>,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<[usize;2],i8>>{
    b.with_live_scope(|b|{
        let mut edges=BTreeMap::<[usize;2],(i8,u8)>::new();
        for [a,z,q] in faces{
            b.charge(96,c)?;
            for [from,to] in [[a,z],[z,q],[q,a]]{
                let key=[from.min(to),from.max(to)];
                let direction=if from<to{1}else{-1};
                if !edges.contains_key(&key){b.reserve(128)?;}
                let edge=edges.entry(key).or_default();
                if edge.1==2||edge.1==1&&edge.0==direction{return Err("E_TOPOLOGY: hidden patch orientation or edge multiplicity".into());}
                edge.0+=direction;edge.1+=1;
            }
        }
        let count=edges.values().filter(|row|row.1==1).count();
        b.reserve(u64::try_from(count)?.checked_mul(112).ok_or("E_LIMIT: exact patch boundary")?)?;
        Ok(edges.into_iter().filter_map(|(edge,(direction,n))|(n==1).then_some((edge,direction))).collect())
    })
}

fn connected_shells(points:&[Point],faces:&[[usize;3]],domain:Domain,expected:usize,max_depth:usize,minimum_normalized_volume:f64,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(Vec<Shell>,Vec<usize>)>>{
    let capacity=u64::try_from(points.len())?.checked_mul(32)
        .and_then(|v|v.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(96)?))
        .ok_or("E_LIMIT: separate solid incidence workspace")?;
    b.reserve(capacity)?;
    let mut parent=(0..points.len()).collect::<Vec<_>>();
    let mut rank=vec![0u8;points.len()];
    fn root(parent:&mut [usize],mut i:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        while parent[i]!=i{b.charge(4,c)?;parent[i]=parent[parent[i]];i=parent[i];}
        Ok(i)
    }
    for &[a,z,q] in faces{
        b.charge(16,c)?;
        for other in [z,q]{
            let mut r=root(&mut parent,a,b,c)?;let mut s=root(&mut parent,other,b,c)?;
            if r==s{continue;}
            if rank[r]<rank[s]{std::mem::swap(&mut r,&mut s);}
            parent[s]=r;
            if rank[r]==rank[s]{rank[r]=rank[r].checked_add(1).ok_or("E_LIMIT: solid incidence rank")?;}
        }
    }
    let mut roots=BTreeMap::new();let mut shells=Vec::<Shell>::new();let mut face_shells=Vec::with_capacity(faces.len());
    for (i,&f) in faces.iter().enumerate(){
        b.charge(48,c)?;
        let r=root(&mut parent,f[0],b,c)?;
        let shell=*roots.entry(r).or_insert_with(||{
            let id=shells.len();
            shells.push(Shell{faces:vec![],minimum:points[f[0]],maximum:points[f[0]],normalized_volume:0.,parent:None,depth:0});
            id
        });
        let s=&mut shells[shell];
        // Tetrahedral volume from a point belonging to this exact closed shell
        // avoids cancellation with unrelated exterior coordinates or shell size.
        let anchor=points[faces[s.faces.first().copied().unwrap_or(i)][0]];
        let v=f.map(|index|scale(sub(points[index],anchor),1./domain.size));
        s.normalized_volume=finite(s.normalized_volume+dot(v[0],cross(v[1],v[2]))/6.)?;
        for vertex in f{
            for axis in 0..3{
                s.minimum[axis]=s.minimum[axis].min(points[vertex][axis]);
                s.maximum[axis]=s.maximum[axis].max(points[vertex][axis]);
            }
        }
        s.faces.push(i);face_shells.push(shell);
    }
    if shells.len()!=expected{return Err("E_TOPOLOGY: independently derived separate solid count differs".into());}
    if shells.iter().any(|s|s.normalized_volume.abs()<minimum_normalized_volume){return Ok(None);}
    // The full BVH already ruled out crossing and contact. With connected
    // disjoint shells, one exact strict query then determines containment.
    // Box comparisons are broad-phase rejection only, never a void proof.
    b.reserve(u64::try_from(shells.len())?.checked_mul(64).ok_or("E_LIMIT: exact shell ancestry")?)?;
    let mut enclosures=vec![Vec::<usize>::new();shells.len()];
    for (i,s) in shells.iter().enumerate(){
        let mut hierarchy=None;
        for (j,other) in shells.iter().enumerate(){
            b.charge(24,c)?;
            if j==i||(0..3).any(|axis|s.maximum[axis]<other.maximum[axis]||s.minimum[axis]>other.minimum[axis]){continue;}
            if hierarchy.is_none(){
                hierarchy=Some(Bvh::build(s.faces.len(),8,|f|Ok(faces[s.faces[f]].map(|v|points[v])),b,c)?);
            }
            let h=hierarchy.as_ref().ok_or("E_INVARIANT: independent shell nesting hierarchy")?;
            match h.strict_shell_location(points[faces[other.faces[0]][0]],&SHELL_RAYS,b,c)?.0{
                ShellLocation::Outside=>{},
                ShellLocation::Unresolved=>return Ok(None),
                ShellLocation::Inside=>{
                    if enclosures[j].len()>=max_depth{return Ok(None);}
                    b.reserve(32)?;enclosures[j].try_reserve_exact(1)?;enclosures[j].push(i);
                }
            }
        }
        if let Some(h)=hierarchy{b.release(h.resident_bytes());}
    }
    for (i,shell) in shells.iter_mut().enumerate(){
        let ancestors=&enclosures[i];
        shell.depth=ancestors.len();
        if !ancestors.is_empty(){
            // Every containing shell was found by a strict exact test on
            // a disjoint watertight surface. The immediate containing shell
            // must have exactly the other ancestors, in outer-to-inner
            // order independent of the order of the signed mesh.
            let mut parent=None;
            for &ancestor in ancestors{
                b.charge(16,c)?;
                let above=&enclosures[ancestor];
                if above.len()+1!=shell.depth{continue;}
                if parent.replace(ancestor).is_some(){return Ok(None);}
                for prior in above{
                    b.charge(u64::from(usize::BITS),c)?;
                    if ancestors.binary_search(prior).is_err(){return Ok(None);}
                }
            }
            shell.parent=parent;
            if shell.parent.is_none(){return Ok(None);}
        }
        let expected=if shell.depth%2==1{Ordering::Less}else{Ordering::Greater};
        let exact=b.with_live_scope(|b|{
            b.reserve(u64::try_from(shell.faces.len())?.checked_mul(72).ok_or("E_LIMIT: exact shell winding buffer")?)?;
            let mut triangles=Vec::new();triangles.try_reserve_exact(shell.faces.len())?;
            for &f in &shell.faces{b.charge(16,c)?;triangles.push(faces[f].map(|v|points[v]));}
            shell_orientation(&triangles,b,c)
        })?;
        // Never flip the signed candidate windings or publish a positive
        // nested material shell. Exterior material normals and cavity normals
        // must independently agree with the exact geometric containment.
        if exact!=expected||shell.normalized_volume.total_cmp(&0.)!=expected{return Ok(None);}
    }
    Ok(Some((shells,face_shells)))
}

/// Canonical topology, not a component label or authored ordering. Include
/// every independently computed shell genus and the full containment tree so
/// equal aggregate genus/counts cannot conflate two material topologies.
fn forest_signature(shells:&[Shell],faces:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(shells.len())?.checked_mul(256).ok_or("E_LIMIT: canonical shell topology tree")?)?;
        let mut order=(0..shells.len()).collect::<Vec<_>>();
        let mut child_digests=vec![Vec::<String>::new();shells.len()];
        let mut roots=Vec::new();
        b.charge(u64::try_from(shells.len())?.checked_mul(u64::from(usize::BITS)*8)
            .ok_or("E_LIMIT: canonical shell order")?,c)?;
        order.sort_unstable_by_key(|i|std::cmp::Reverse(shells[*i].depth));
        for i in order{
            b.charge(64,c)?;
            let shell=&shells[i];
            let topology=b.with_live_scope(|b|{
                b.reserve(u64::try_from(shell.faces.len())?.checked_mul(24).ok_or("E_LIMIT: actual shell genus incidence")?)?;
                let mut local=Vec::new();local.try_reserve_exact(shell.faces.len())?;
                for &f in &shell.faces{
                    b.charge(16,c)?;
                    local.push(faces[f]);
                }
                crate::owned_surface_edit::inspect_closed_topology(&local,b,c)
            })?;
            if topology[0]!=1||topology[1]!=0{return Err("E_INVARIANT: canonical topology requires one closed shell".into());}
            let mut children=std::mem::take(&mut child_digests[i]);
            b.charge(u64::try_from(children.len())?.checked_mul(1024).ok_or("E_LIMIT: canonical shell children")?,c)?;
            children.sort_unstable();
            let pin=crate::operative::digest("K01-measured-laminar-topology-node/v1",
                &json!({"genus":topology[2],"children":children}))?;
            if let Some(parent)=shell.parent{child_digests[parent].push(pin);}else{roots.push(pin);}
        }
        b.charge(u64::try_from(roots.len())?.checked_mul(1024).ok_or("E_LIMIT: canonical shell roots")?,c)?;
        roots.sort_unstable();
        crate::operative::digest("K01-measured-laminar-topology-forest/v1",&json!(roots))
    })
}

/// Rebuild incidence from actual decoded coordinates, not retained producer
/// indices. Exact equal points weld render seam duplicates; rounding or
/// tolerance-based welding could conceal a split or changed material wall.
fn decoded_incidence(triangles:&[[Point;3]],b:&mut Budget,c:&AtomicBool)->Result<(Vec<Point>,Vec<[usize;3]>)>{
    let capacity=u64::try_from(triangles.len())?.checked_mul(512)
        .ok_or("E_LIMIT: decoded exact laminar incidence workspace")?;
    b.reserve(capacity)?;
    let mut positions=Vec::new();let mut faces=Vec::new();let mut indices=BTreeMap::new();
    faces.try_reserve_exact(triangles.len())?;
    for triangle in triangles{
        b.charge(96,c)?;
        let mut face=[0;3];
        for (i,p) in triangle.iter().enumerate(){
            if p.iter().any(|x|!x.is_finite()){return Err("E_EVIDENCE: finite exact decoded laminar coordinates".into());}
            let key=p.map(|x|if x==0.{0}else{x.to_bits()});
            face[i]=*indices.entry(key).or_insert_with(||{
                let ordinal=positions.len();positions.push(*p);ordinal
            });
        }
        faces.push(face);
    }
    Ok((positions,faces))
}

pub(super) fn check_reopened_free_space_geometry(triangles:&[[Point;3]],decoded:&Bvh,pairs:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<usize>{
    b.with_live_scope(|b|{
        let (_,faces)=decoded_incidence(triangles,b,c)?;
        let topology=crate::owned_surface_edit::inspect_closed_topology(&faces,b,c)?;
        if topology[0]==0||topology[1]!=0{
            return Err("E_UNACCEPTED: actual decoded free-space comparison requires closed oriented surface incidence".into());
        }
        let (tested,hits)=decoded.surface_intersections(&faces,pairs,1,b,c)?;
        if !hits.is_empty(){return Err("E_UNACCEPTED: actual decoded solid boundaries intersect during free-space comparison".into());}
        Ok(tested)
    })
}

pub(super) fn observe_reopened_laminar(spec:&Value,triangles:&[[Point;3]],decoded:&Bvh,witness:&Value,
    rays:&BTreeMap<(usize,usize),extract::ReopenedDepthHit>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if spec["schema"]!="asterion.k01-original-laminar-topology/1"||spec.as_object().is_none_or(|v|v.len()!=6){
        return Err("E_EVIDENCE: exact retained K01 laminar topology scope".into());
    }
    let expected=digest(&spec["laminarTopologyDigest"])?;
    let shell_count=count(&spec["closedShellCount"])?;
    let pairs=count(&spec["maximumIndependentFacePairChecks"])?;
    let minimum=positive(&spec["minimumNormalizedShellVolume"])?;
    let domain=Domain::read(&spec["coordinateDomain"])?;
    if shell_count==0||pairs==0||triangles.is_empty(){
        return Err("E_EVIDENCE: actual laminar geometry and original pair budget required".into());
    }
    b.with_live_scope(|b|{
        let (positions,faces)=decoded_incidence(triangles,b,c)?;
        let topology=crate::owned_surface_edit::inspect_closed_topology(&faces,b,c)?;
        if topology[0]!=shell_count||topology[1]!=0{
            return Err("E_UNACCEPTED: actual decoded geometry changed the retained closed shell set".into());
        }
        let (tested,hits)=decoded.surface_intersections(&faces,pairs,1,b,c)?;
        if !hits.is_empty(){return Err("E_UNACCEPTED: actual decoded laminar boundaries touch or intersect".into());}
        let (shells,face_shells)=connected_shells(&positions,&faces,domain,shell_count,usize::MAX,minimum,b,c)?
            .ok_or("E_UNACCEPTED: actual decoded laminar containment or alternating winding changed")?;
        let actual=forest_signature(&shells,&faces,b,c)?;
        if actual!=expected{return Err("E_UNACCEPTED: actual decoded shell genus or canonical containment forest changed".into());}
        let (cavities,islands)=observe_decoded_nested(witness,rays,&shells,&face_shells,&positions,&faces,decoded,b,c)?;
        Ok(json!({"laminarTopologyDigest":actual,"verifiedShells":shells.len(),"decodedFacePairChecks":tested,
            "verifiedCavityFirstHits":cavities,"verifiedIslandFirstHits":islands}))
    })
}

fn observe_decoded_nested(witness:&Value,rays:&BTreeMap<(usize,usize),extract::ReopenedDepthHit>,
    shells:&[Shell],face_shells:&[usize],points:&[Point],faces:&[[usize;3]],decoded:&Bvh,b:&mut Budget,c:&AtomicBool)
    ->Result<(usize,usize)>{
    b.reserve(u64::try_from(shells.len())?.checked_mul(384).ok_or("E_LIMIT: decoded shell identity bijection")?)?;
    let mut matched=BTreeSet::new();
    let mut source_to_actual=BTreeMap::new();let mut actual_to_source=BTreeMap::new();
    let mut cavities=0usize;let mut islands=0usize;
    for (negative,key,hit_key,parent_key,verified) in [
        (true,"originalCavityInteriorWitnesses","independentOriginalInteriorFirstHits","parentExteriorShellIndex",&mut cavities),
        (false,"originalNestedIslandExteriorWitnesses","independentOriginalAdjacentVoidFirstHits","parentCavityShellIndex",&mut islands),
    ]{
        let Some(rows)=witness.get(key) else{continue};
        for row in array(rows)?{
            b.charge(32,c)?;
            let source=count(&row["shellIndex"])?;
            let source_parent=count(&row[parent_key])?;
            let sources=array(&row[hit_key])?;
            if sources.len()!=2||source==source_parent||sources[0]["source"]==sources[1]["source"]
                ||sources[0]["cameraMetres"]==sources[1]["cameraMetres"]{
                return Err("E_EVIDENCE: each nested boundary needs two distinct matching retained camera rays".into());
            }
            let map_ray=|r:&Value|->Result<&extract::ReopenedDepthHit>{
                let key=(count(&r["source"])?,count(&r["originalPixel"])?);
                let actual=rays.get(&key).ok_or("E_EVIDENCE: actual retained nested camera ray")?;
                if vector(&r["cameraMetres"])?!=actual.origin||actual.hit.barycentric_bounds.iter().any(|a|a[0]<=0.){
                    return Err("E_UNACCEPTED: actual decoded nested boundary first hit is not bound to a unique interior face".into());
                }
                Ok(actual)
            };
            let first=map_ray(&sources[0])?;
            let second=map_ray(&sources[1])?;
            let id=face_shells[first.hit.index];
            let shell=&shells[id];
            let parent=shell.parent.ok_or("E_UNACCEPTED: actual nested first hit lands on an exterior shell")?;
            if face_shells[second.hit.index]!=id||!matched.insert(id)||(shell.depth%2==1)!=negative
                ||count(&row["shellDepth"])?!=shell.depth{
                return Err("E_UNACCEPTED: actual first hits do not establish the same original nested shell and winding depth".into());
            }
            for (recorded,actual) in [(source,id),(source_parent,parent)]{
                if source_to_actual.insert(recorded,actual).is_some_and(|prior|prior!=actual)
                    ||actual_to_source.insert(actual,recorded).is_some_and(|prior|prior!=recorded){
                    return Err("E_UNACCEPTED: actual decoded nested camera hits change the original shell-to-parent correspondence".into());
                }
            }
            let void=&shells[if negative{id}else{parent}];
            b.with_live_scope(|b|{
                let void_bvh=Bvh::build(void.faces.len(),8,|f|Ok(faces[void.faces[f]].map(|i|points[i])),b,c)?;
                let island=if negative{None}else{Some(Bvh::build(shell.faces.len(),8,|f|Ok(faces[shell.faces[f]].map(|i|points[i])),b,c)?)};
                for ray in [first,second]{
                    if void_bvh.strict_shell_location(ray.origin,&SHELL_RAYS,b,c)?.0!=ShellLocation::Inside||
                        decoded.strict_oriented_shell_location(ray.origin,&SHELL_RAYS,true,b,c)?.0!=ShellLocation::Outside{
                        return Err("E_UNACCEPTED: actual decoded nested camera is not inside that wall's material-free adjacent void".into());
                    }
                    if let Some(island)=&island{
                        if island.strict_shell_location(ray.origin,&SHELL_RAYS,b,c)?.0!=ShellLocation::Outside{
                            return Err("E_UNACCEPTED: actual decoded island camera is not outside the original island boundary".into());
                        }
                    }
                }
                Ok(())
            })?;
            *verified+=2;
        }
    }
    if matched.len()!=shells.iter().filter(|s|s.parent.is_some()).count(){
        return Err("E_EVIDENCE: actual decoded nested shells do not all retain independent camera first hits".into());
    }
    Ok((cavities,islands))
}

fn shell_capture_sources(h:&Bvh,mesh:&Mesh,base:&Evidence,domain:Domain,limit:f64,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Vec<(BTreeSet<usize>,BTreeSet<usize>)>>>{
    b.reserve(u64::try_from(mesh.shells.len())?.checked_mul(160).ok_or("E_LIMIT: separate shell evidence banks")?)?;
    let mut sources=vec![(BTreeSet::new(),BTreeSet::new());mesh.shells.len()];
    for sample in &base.samples{
        b.charge(16,c)?;
        let Some(camera)=sample.depth_camera else{continue};
        let point=domain.world(sample.point)?;
        let sigma=finite(sample.sigma*domain.size)?;
        if let DepthHit::Exact{hit,..}=checked_depth_hit(h,camera,point,sigma,limit,b,c)?{
            if !hit.barycentric_bounds.iter().all(|axis|axis[0]>0.)||mesh.face_sources[hit.index].is_none(){continue;}
            let shell=mesh.face_shells[hit.index];
            if mesh.shells[shell].parent.is_some(){continue;}
            let entry=if sample.heldout{&mut sources[shell].1}else{&mut sources[shell].0};
            if !entry.contains(&sample.source){b.reserve(112)?;entry.insert(sample.source);}
        }
    }
    if sources.iter().zip(&mesh.shells).any(|((fit,heldout),s)|s.parent.is_none()&&(fit.is_empty()||heldout.is_empty())){
        Ok(None)
    }else{Ok(Some(sources))}
}

// Evidence status records the actual missing class, not the maximum shell
// depth allowed by the caller's hypothesis family.
enum NestedCapture{
    Complete(Value),AwaitingCavity,AwaitingIsland,NotCompared,
}
impl NestedCapture{
    fn into_receipt(self)->Option<Value>{
        match self{Self::Complete(value)=>Some(value),_=>None}
    }
}
/// A nested wall is positively evidenced by first hits from the adjacent
/// material-free region: within the void for a negative wall and outside a
/// positive island but within its negative parent for an island wall.
fn nested_capture_sources(h:&Bvh,mesh:&ShellGeometry<'_>,originals:&[&Evidence],domain:Domain,limit:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<NestedCapture>{
    b.with_live_scope(|b|{
        let mut cavities=Vec::new();let mut islands=Vec::new();
        // Every cavity prerequisite must be established before reporting
        // that only positive island boundary observations remain.
        for negative in [true,false]{for (i,shell) in mesh.shells.iter().enumerate(){
            let Some(parent)=shell.parent else{continue};
            if (shell.depth%2==1)!=negative{continue;}
            let void=&mesh.shells[if negative{i}else{parent}];
            let volume=Bvh::build(void.faces.len(),8,|f|Ok(mesh.faces[void.faces[f]].map(|v|mesh.vertices[v])),b,c)?;
            let island=if negative{None}else{
                Some(Bvh::build(shell.faces.len(),8,|f|Ok(mesh.faces[shell.faces[f]].map(|v|mesh.vertices[v])),b,c)?)
            };
            let mut observed=BTreeMap::<usize,(&Sample,Point,usize)>::new();
            for sample in originals.iter().flat_map(|bank|bank.samples.iter()){
                b.charge(16,c)?;
                if !sample.heldout||observed.contains_key(&sample.source){continue;}
                let Some(camera)=sample.depth_camera else{continue};
                if (0..3).any(|axis|camera[axis]<=void.minimum[axis]||camera[axis]>=void.maximum[axis]){continue;}
                let point=domain.world(sample.point)?;
                let sigma=finite(sample.sigma*domain.size)?;
                let DepthHit::Exact{hit,..}=checked_depth_hit(h,camera,point,sigma,limit,b,c)? else{continue};
                if mesh.face_shells[hit.index]!=i||!hit.barycentric_bounds.iter().all(|axis|axis[0]>0.){continue;}
                if volume.strict_shell_location(camera,&SHELL_RAYS,b,c)?.0!=ShellLocation::Inside||
                    h.strict_oriented_shell_location(camera,&SHELL_RAYS,true,b,c)?.0!=ShellLocation::Outside{continue;}
                if let Some(island)=&island{
                    if island.strict_shell_location(camera,&SHELL_RAYS,b,c)?.0!=ShellLocation::Outside{continue;}
                }
                b.reserve(144)?;
                observed.insert(sample.source,(sample,camera,hit.index));
            }
            b.release(volume.resident_bytes());drop(volume);
            if let Some(island)=island{b.release(island.resident_bytes());drop(island);}
            let mut pair=None;
            'pairs:for (a,(sa,ca,fa)) in &observed{
                for (z,(sz,cz,fz)) in observed.range((std::ops::Bound::Excluded(*a),std::ops::Bound::Unbounded)){
                    b.charge(32,c)?;
                    if ca==cz||!independent_selection_pair(originals,*a,*z,p,b,c)?{continue;}
                    pair=Some([json!({"source":a,"originalPixel":sa.pixel,"cameraMetres":ca,"candidateFaceIndex":fa}),
                        json!({"source":z,"originalPixel":sz.pixel,"cameraMetres":cz,"candidateFaceIndex":fz})]);
                    break 'pairs;
                }
            }
            let Some(witnesses)=pair else{
                return Ok(if negative{NestedCapture::AwaitingCavity}else{NestedCapture::AwaitingIsland});
            };
            b.reserve(2048)?;
            if negative{
                cavities.push(json!({"shellIndex":i,"parentExteriorShellIndex":parent,"shellDepth":shell.depth,
                    "independentOriginalInteriorFirstHits":witnesses}));
            }else{
                islands.push(json!({"shellIndex":i,"parentCavityShellIndex":parent,"shellDepth":shell.depth,
                    "independentOriginalAdjacentVoidFirstHits":witnesses}));
            }
        }}
        Ok(NestedCapture::Complete(json!({"cavities":cavities,"islands":islands})))
    })
}

fn original_forest_scope(signature:&str,closed:usize,domain:Domain,p:&Policy)->Value{
    json!({"schema":"asterion.k01-original-laminar-topology/1","laminarTopologyDigest":signature,
        "closedShellCount":closed,"maximumIndependentFacePairChecks":p.pairs,
        "minimumNormalizedShellVolume":p.minimum_component_volume,
        "coordinateDomain":{"origin":domain.origin,"size":domain.size}})
}

pub(super) fn observe_extracted_shells(points:&[Point],faces:&[[usize;3]],h:&Bvh,expected:usize,
    originals:&[&Evidence],domain:Domain,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    b.with_live_scope(|b|{
        let (shells,face_shells)=connected_shells(points,faces,domain,expected,usize::MAX,p.minimum_component_volume,b,c)?
            .ok_or("E_UNACCEPTED: actual extracted shell winding or containment does not describe consistent material")?;
        let signature=forest_signature(&shells,faces,b,c)?;
        let nested=shells.iter().filter(|s|s.parent.is_some()).count();
        let geometry=ShellGeometry{vertices:points,faces,shells:&shells,face_shells:&face_shells};
        let proof=if let (true,Some(limit))=(nested>0,p.closed_heldout_first_hit_sigma){
            nested_capture_sources(h,&geometry,originals,domain,limit,p,b,c)?.into_receipt()
        }else{None};
        let state=if nested==0{"no-nested-boundary"}else if proof.is_some(){"matched-independent-original-boundaries"}
            else{"unresolved-missing-independent-original-boundary-views"};
        let report=json!({"shellCount":shells.len(),"nestedShellCount":nested,"laminarTopologyDigest":signature,
            "nestedBoundaryEvidence":state,"provisional":nested>0&&proof.is_none(),"canonicalFact":false});
        let mut witness=json!({"originalLaminarTopology":original_forest_scope(&signature,shells.len(),domain,p)});
        if let Some(mut rows)=proof{
            if !array(&rows["cavities"])?.is_empty(){witness["originalCavityInteriorWitnesses"]=rows["cavities"].take();}
            if !array(&rows["islands"])?.is_empty(){witness["originalNestedIslandExteriorWitnesses"]=rows["islands"].take();}
        }
        Ok((report,witness))
    })
}

fn independent_selection_pair(originals:&[&Evidence],a:usize,z:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut left=None;let mut right=None;
    for report in originals.iter().flat_map(|bank|bank.reports.iter()){
        b.charge(8,c)?;
        let slot=if report["source"]==a{&mut left}else if report["source"]==z{&mut right}else{continue};
        if slot.replace(report).is_some(){return Err("E_EVIDENCE: duplicate cavity selection report".into());}
    }
    let (Some(a),Some(z))=(left,right) else{return Ok(false);};
    if a["partition"]!="heldout"||z["partition"]!="heldout"||
        a["state"]!="source-asserted-measured"||z["state"]!="source-asserted-measured"||
        digest(&a["sha256"])?==digest(&z["sha256"])?||
        original_depth_label(&a["sourceGroup"],p)?==original_depth_label(&z["sourceGroup"],p)?{
        return Ok(false);
    }
    let (a,z)=(&a["independentCaptureScope"],&z["independentCaptureScope"]);
    if original_depth_label(&a["sourceWork"],p)?==original_depth_label(&z["sourceWork"],p)?{return Ok(false);}
    let (a,z)=(array(&a["captureLineage"])?,array(&z["captureLineage"])?);
    if a.is_empty()||z.is_empty(){return Ok(false);}
    for left in a{
        for right in z{
            b.charge(32,c)?;
            if original_depth_label(left,p)?==original_depth_label(right,p)?{return Ok(false);}
        }
    }
    Ok(true)
}

fn proposed(row:&Value,base_points:&[Point],base_faces:&[[usize;3]],replacement:&BTreeSet<usize>,permitted:&BTreeSet<usize>,
    seam:&BTreeMap<[usize;2],i8>,domain:Domain,max_depth:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Mesh>>{
    let extra=array(&row["newVerticesMetres"])?;
    let new_faces=array(&row["triangles"])?;
    let vertices=base_points.len().checked_add(extra.len()).ok_or("E_LIMIT: exact hidden patch vertices")?;
    let faces=base_faces.len().checked_sub(replacement.len()).and_then(|n|n.checked_add(new_faces.len())).ok_or("E_LIMIT: exact hidden patch faces")?;
    if vertices>p.vertices||faces>p.faces{return Err("E_LIMIT: hidden topology family exceeds the admitted mesh domain".into());}
    let layout=u64::try_from(vertices)?.checked_mul(176).and_then(|x|x.checked_add(u64::try_from(faces).ok()?.checked_mul(144)?))
        .ok_or("E_LIMIT: topology candidate workspace")?;
    b.reserve(layout)?;
    let mut points=base_points.to_vec();
    for x in extra{
        b.charge(24,c)?;
        let pt=vector(x)?;
        if domain.local(pt).iter().any(|v|!v.is_finite()||*v<0.||*v>1.){return Ok(None);}
        points.push(pt);
    }
    let mut incidence=Vec::with_capacity(faces);
    let mut origin=Vec::with_capacity(faces);
    for (i,&face) in base_faces.iter().enumerate(){
        b.charge(16,c)?;
        if replacement.contains(&i){continue;}
        incidence.push(face);origin.push(Some(i));
    }
    let patch_start=incidence.len();
    for row in new_faces{
        b.charge(24,c)?;
        let face=indices(row,vertices)?;
        if face.iter().any(|i|*i<base_points.len()&&!permitted.contains(i)){
            return Err("E_SCOPE: patch cannot reach an unrelated native vertex".into());
        }
        incidence.push(face);origin.push(None);
    }
    let edge=match boundary(incidence[patch_start..].iter().copied(),b,c){
        Ok(x)=>x,Err(e) if e.to_string().starts_with("E_TOPOLOGY:")=>return Ok(None),Err(e)=>return Err(e)
    };
    b.reserve(u64::try_from(edge.len())?.checked_mul(112).ok_or("E_LIMIT: topology patch comparison")?)?;
    if &edge!=seam{return Ok(None);}
    let topology=match crate::owned_surface_edit::inspect_closed_topology(&incidence,b,c){
        Ok(x)=>x,Err(e) if e.to_string().starts_with("E_TOPOLOGY:")=>return Ok(None),Err(e)=>return Err(e)
    };
    if topology[0]==0||topology[1]!=0{return Ok(None);}
    let mut occupied=vec![false;vertices];
    for face in &incidence{b.charge(12,c)?;for &v in face{occupied[v]=true;}}
    if occupied[base_points.len()..].iter().any(|used|!*used){return Ok(None);}
    let mut remap=vec![0;vertices];
    let mut compact=Vec::new();
    for (i,(&pt,&used)) in points.iter().zip(&occupied).enumerate(){
        b.charge(16,c)?;
        if used{remap[i]=compact.len();compact.push(pt);}
    }
    for f in &mut incidence{b.charge(12,c)?;*f=f.map(|i|remap[i]);}
    let mut normals=vec![[0.;3];compact.len()];
    for f in &incidence{
        b.charge(64,c)?;
        let corners=f.map(|i|domain.local(compact[i]));
        let n=cross(sub(corners[1],corners[0]),sub(corners[2],corners[0]));
        if finite(norm(n))?<=p.min_area{return Ok(None);}
        for &i in f{normals[i]=add(normals[i],n);}
    }
    for n in &mut normals{
        b.charge(16,c)?;
        let length=finite(norm(*n))?;
        if length==0.{return Ok(None);}*n=scale(*n,1./length);
    }
    let mesh=Bvh::build(incidence.len(),8,|i|Ok(incidence[i].map(|v|compact[v])),b,c)?;
    let (pairs,hits)=mesh.surface_intersections(&incidence,p.pairs,1,b,c)?;
    b.release(mesh.resident_bytes());drop(mesh);
    if !hits.is_empty(){return Ok(None);}
    let Some((shells,face_shells))=connected_shells(&compact,&incidence,domain,topology[0],max_depth,p.minimum_component_volume,b,c)? else{return Ok(None);};
    let volume=finite(shells.iter().map(|s|s.normalized_volume).sum::<f64>())?;
    if volume<p.minimum_component_volume{return Ok(None);}
    let forest_digest=forest_signature(&shells,&incidence,b,c)?;
    b.reserve(u64::try_from(forest_digest.len())?.checked_add(128).ok_or("E_LIMIT: actual shell topology digest retention")?)?;
    Ok(Some(Mesh{vertices:compact,faces:incidence,face_sources:origin,normals,topology,pairs,shells,face_shells,forest_digest,
        volume:finite(volume*domain.size*domain.size*domain.size)?,normalized_volume:volume}))
}

pub(super) fn apply(extracted:&mut Value,spec:&Value,base:&Evidence,selection:&Evidence,domain:Domain,frame:&Value,
    p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let generated=spec["schema"]==HIDDEN_CHANNEL_FAMILY;
        if spec.as_object().is_none_or(|x|x.len()!=if generated{6}else{5}){
            return Err("E_SCOPE: exact source-bound hidden topology family".into());
        }
        let max_depth=if spec["schema"]==HIDDEN_LAMINAR_FAMILY{usize::MAX}
            else if spec["schema"]==HIDDEN_CAVITY_FAMILY{1}else{0};
        let component=&extracted["component"];
        let baseline=request_digest(component,frame,b,c)?;
        if digest(&spec["baseBindingGeometryDigest"])?!=baseline{return Err("E_BINDING: signed hidden topology must target the exact freshly fitted geometry".into());}
        let states=array(&component["reconstructionEvidence"]["faceState"])?;
        let old_vertices=array(&component["vertices"])?;
        let old_faces=array(&component["triangles"])?;
        if states.len()!=old_faces.len(){return Err("E_INVARIANT: actual native hidden face evidence".into());}
        let count=array(&spec["replaceFaces"])?;
        if count.is_empty(){return Err("E_SCOPE: enroll actual hidden patches for alternative topologies".into());}
        b.reserve(u64::try_from(old_vertices.len())?.checked_mul(48)
            .and_then(|n|n.checked_add(u64::try_from(old_faces.len()).ok()?.checked_mul(192)?))
            .ok_or("E_LIMIT: exact reference topology data")?)?;
        let mut replacement=BTreeSet::new();
        let mut permitted=BTreeSet::new();
        let mut base_points=Vec::with_capacity(old_vertices.len());
        let mut base_faces=Vec::with_capacity(old_faces.len());
        for v in old_vertices{b.charge(16,c)?;base_points.push(vector(v)?);}
        for f in old_faces{b.charge(24,c)?;base_faces.push(indices(f,base_points.len())?);}
        for id in count{
            b.charge(32,c)?;
            let id=super::count(id)?;
            if states.get(id).is_none_or(|s|s!="constructed-completion")||!replacement.insert(id){
                return Err("E_SCOPE: replace only separately named unobserved fit faces".into());
            }
            permitted.extend(base_faces[id]);
        }
        let seam=boundary(replacement.iter().map(|&i|base_faces[i]),b,c)?;
        b.reserve(u64::try_from(seam.len())?.checked_mul(112).ok_or("E_LIMIT: retained hidden boundary")?)?;
        if seam.is_empty(){return Err("E_SCOPE: a hidden edit needs an unchanged fitted boundary collar".into());}
        let generated_rows;
        let producer;
        let variants:&[Value]=if generated{
            let Some((rows,report))=channel::candidates(spec,&seam,&replacement,&base_points,&base_faces,p,b,c)?else{
                return Ok(json!({"mode":"local-hidden-topology-patches-with-fixed-measured-faces","selectedCandidate":null,
                    "compatibleCount":0,"selectionAuthority":"unresolved","canonicalFact":false,"recipe":spec,
                    "reason":"no-two-oriented-hidden-collars-with-an-admitted-channel","candidateAlternatives":[],
                    "selectionCaptures":selection.reports}));
            };
            generated_rows=rows;producer=report;
            &generated_rows
        }else{
            producer=Value::Null;
            array(&spec["alternatives"])?
        };
        if variants.len()<2{return Err("E_SCOPE: enumerate independently distinguishable alternative topologies".into());}

        let reference=Bvh::build(base_faces.len(),8,|i|Ok(base_faces[i].map(|v|base_points[v])),b,c)?;
        let limit=p.closed_heldout_first_hit_sigma.ok_or("E_EVIDENCE: exact original first-hit support")?;
        let mut seen=BTreeSet::new();let mut outcomes=Vec::new();let mut valid_topologies=BTreeSet::new();
        let mut rejected_topologies=BTreeSet::new();
        let mut accepted=0usize;let mut unresolved_count=0usize;let mut winner=None;
        for row in variants{
            b.charge(48,c)?;
            if row.as_object().is_none_or(|r|r.len()!=3){return Err("E_SCOPE: exact topology candidate wire shape".into());}
            let id=label(&row["id"],p)?;
            b.reserve(u64::try_from(id.len())?.checked_mul(4).and_then(|n|n.checked_add(768)).ok_or("E_LIMIT: retained topology outcome")?)?;
            if !seen.insert(id.clone()){return Err("E_SCOPE: duplicate topology candidate identity".into());}
            let prior=b.live_bytes;
            let candidate=(||->Result<Option<(Mesh,OriginalCheck,OriginalCheck,Value,NestedCapture)>>{
                let Some(mesh)=proposed(row,&base_points,&base_faces,&replacement,&permitted,&seam,domain,max_depth,p,b,c)? else{return Ok(None);};
                let h=Bvh::build(mesh.faces.len(),8,|i|Ok(mesh.faces[i].map(|v|mesh.vertices[v])),b,c)?;
                let common=original_checks(&h,Some(&reference),Some(&mesh.face_sources),base,domain,limit,b,c)?;
                if matches!(&common,OriginalCheck::Contradicted){return Ok(None);}
                let extra=original_checks(&h,None,None,selection,domain,limit,b,c)?;
                let support=if mesh.shells.len()>1&&matches!(&common,OriginalCheck::Compatible(_)){
                    let Some(sources)=shell_capture_sources(&h,&mesh,base,domain,limit,b,c)?else{
                        // A shell lacking its own distinct witnesses is not
                        // ruled out by the originals. Do not select another
                        // assembly merely because this one is underobserved.
                        return Ok(Some((mesh,OriginalCheck::Unresolved,extra,Value::Null,NestedCapture::NotCompared)));
                    };
                    json!(sources.into_iter().map(|(fit,heldout)|json!({"fitOriginalSourceIndices":fit,
                        "heldoutOriginalSourceIndices":heldout})).collect::<Vec<_>>())
                }else{Value::Null};
                let interior=if mesh.cavities()>0&&matches!(&common,OriginalCheck::Compatible(_))&&matches!(&extra,OriginalCheck::Compatible(_)){
                    let shape=ShellGeometry{vertices:&mesh.vertices,faces:&mesh.faces,shells:&mesh.shells,face_shells:&mesh.face_shells};
                    let actual=nested_capture_sources(&h,&shape,&[selection],domain,limit,p,b,c)?;
                    if let NestedCapture::Complete(value)=&actual{
                        b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                    }
                    actual
                }else{NestedCapture::Complete(json!([]))};
                Ok(Some((mesh,common,extra,support,interior)))
            })();
            b.live_bytes=prior;
            let Some((mesh,common,extra,support,interior))=candidate? else{
                outcomes.push(json!({"id":id,"state":"incompatible-topology-or-base-originals"}));continue;};
            let topology=mesh.signature();
            let base_compatible=matches!(&common,OriginalCheck::Compatible(_));
            if base_compatible{valid_topologies.insert(topology.clone());}
            let state=match (&common,&extra){
                (_,OriginalCheck::Contradicted)=>"incompatible-selection-originals",
                (OriginalCheck::Contradicted,_)=>"incompatible-base-originals",
                (OriginalCheck::Unresolved,_)|(_,OriginalCheck::Unresolved)=>{
                    unresolved_count+=1;"unresolved-original-comparison"
                }
                (OriginalCheck::Compatible(_),OriginalCheck::Compatible(_)) if matches!(&interior,NestedCapture::AwaitingCavity)=>
                    "compatible-awaiting-independent-cavity-originals",
                (OriginalCheck::Compatible(_),OriginalCheck::Compatible(_)) if matches!(&interior,NestedCapture::AwaitingIsland)=>
                    "compatible-awaiting-independent-nested-originals",
                (OriginalCheck::Compatible(_),OriginalCheck::Compatible(_)) if matches!(&interior,NestedCapture::NotCompared)=>
                    return Err("E_INVARIANT: compatible nested topology lacks original comparison".into()),
                _=>"compatible"
            };
            let interior=interior.into_receipt().unwrap_or(Value::Null);
            outcomes.push(json!({"id":id,"state":state,
                "topology":mesh.topology,"cavityCount":topology.1,"materialIslandCount":mesh.islands(),
                "laminarTopologyDigest":if mesh.forest_digest.is_empty(){None}else{Some(mesh.forest_digest.as_str())},"checkedPairCount":mesh.pairs,"worldSignedVolume":mesh.volume}));
            if let (OriginalCheck::Compatible(common),OriginalCheck::Compatible(extra))=(common,extra){
                accepted+=1;
                if accepted==1&&!interior.is_null(){
                    let n=u64::try_from(mesh.vertices.len())?.checked_mul(64)
                        .and_then(|x|x.checked_add(u64::try_from(mesh.faces.len()).ok()?.checked_mul(96)?))
                        .and_then(|x|x.checked_add(u64::try_from(mesh.shells.len()).ok()?.checked_mul(144)?))
                        .ok_or("E_LIMIT: retained exact topology candidate")?;
                    let available=b.max_bytes.saturating_sub(b.live_bytes);
                    let original_bytes=crate::native_program::value_bytes(&common,available,0)?
                        .checked_add(crate::native_program::value_bytes(&extra,available,0)?)
                        .and_then(|n|n.checked_add(crate::native_program::value_bytes(&support,available,0).ok()?))
                        .and_then(|n|n.checked_add(crate::native_program::value_bytes(&interior,available,0).ok()?))
                        .ok_or("E_LIMIT: retained original witness")?;
                    let residency=n.checked_add(original_bytes).ok_or("E_LIMIT: retained topology winner")?;
                    b.reserve(residency)?;winner=Some((id,mesh,common,extra,support,interior,residency));
                }else if let Some((_,_,_,_,_,_,bytes))=winner.take(){b.release(bytes);}
            }else if base_compatible&&state=="incompatible-selection-originals"{rejected_topologies.insert(topology);}
        }
        let selection_available=!selection.samples.is_empty()||!selection.rays.is_empty();
        let distinguish=selection_available&&unresolved_count==0&&winner.as_ref().is_some_and(|(_,mesh,_,_,_,_,_)|{
            let signature=mesh.signature();
            rejected_topologies.iter().any(|z|z!=&signature)
        });
        let selected=if distinguish{
            let (id,mesh,mut common,mut extra,support,interior,_)=winner.ok_or("E_INVARIANT: directly distinguished hidden topology")?;
            common["maximumFreeSpaceReadbackPairChecks"]=json!(p.pairs);
            b.reserve(1024)?;
            common["originalLaminarTopology"]=original_forest_scope(&mesh.forest_digest,mesh.shells.len(),domain,p);
            extracted["report"]["orientedMaterialShells"]=json!({"shellCount":mesh.shells.len(),
                "nestedShellCount":mesh.shells.iter().filter(|s|s.parent.is_some()).count(),
                "laminarTopologyDigest":mesh.forest_digest,
                "nestedBoundaryEvidence":if mesh.cavities()>0{"matched-independent-original-boundaries"}else{"no-nested-boundary"},
                "provisional":false,"canonicalFact":false});
            if mesh.cavities()>0{
                b.reserve(crate::native_program::value_bytes(&interior,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                common["originalCavityInteriorWitnesses"]=interior["cavities"].clone();
                if mesh.islands()>0{common["originalNestedIslandExteriorWitnesses"]=interior["islands"].clone();}
            }
            install(extracted,mesh,&id,&baseline,support,interior,b,c)?;
            let rays=array(&extra["originalHeldoutRays"])?.len();
            common["originalHeldoutRays"].as_array_mut().ok_or("E_INVARIANT: actual base depth witnesses")?
                .append(extra["originalHeldoutRays"].as_array_mut().ok_or("E_INVARIANT: actual selecting depth witnesses")?);
            retain_selection_free_space(&mut common,&mut extra)?;
            extracted["closedDepthWitness"]=common;
            extracted["report"]["selectedMeshOriginalEvidence"]=json!({"actualFirstHitRays":extracted["closedDepthWitness"]["originalHeldoutRays"].as_array().map(Vec::len),
                "selectingOriginalFirstHitRays":rays,"heldoutUsedForFieldFit":false,"selectionWasRestrictedToDeclaredFamily":true,
                "baseFieldObservationsDescribeBaseline":true});
            Some(id)
        }else{None};
        let selected_by_original=selected.is_some();
        Ok(json!({"mode":"local-hidden-topology-patches-with-fixed-measured-faces","selectedCandidate":selected,
            "compatibleCount":accepted,"comparedDistinctBaseTopologies":valid_topologies.len(),"unresolvedOriginalComparisons":unresolved_count,
            "selectionCaptures":selection.reports,"candidateAlternatives":outcomes,"recipe":spec,"producer":producer,
            "selectionAuthority":if selected_by_original{"bounded-original-selection-comparison"}else{"unresolved"},
            "comparisonScope":"finite independently compared hidden patch topologies; never a canonical fact","canonicalFact":false}))
    })
}

fn install(extracted:&mut Value,mesh:Mesh,id:&str,baseline:&str,support:Value,interior:Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let component=&mut extracted["component"];
    let v=u64::try_from(mesh.vertices.len())?;let f=u64::try_from(mesh.faces.len())?;
    b.reserve(v.checked_mul(512).and_then(|n|n.checked_add(f.checked_mul(448)?))
        .ok_or("E_LIMIT: emitted hidden topology buffers and face evidence")?)?;
    let evidence=&mut component["reconstructionEvidence"];
    let old_cells=array(&evidence["faceCells"])?;
    let old_states=array(&evidence["faceState"])?;
    let hits=array(&evidence["measuredFitFaceCorrespondence"]["hits"])?;
    b.reserve(u64::try_from(old_states.len())?.checked_mul(24).ok_or("E_LIMIT: fitted triangle ancestry map")?)?;
    let mut reverse=vec![None;old_states.len()];
    let mut states=Vec::with_capacity(mesh.faces.len());let mut cells=Vec::with_capacity(mesh.faces.len());
    let mut hidden_count=0usize;
    for (i,source) in mesh.face_sources.iter().enumerate(){
        b.charge(24,c)?;
        if let Some(s)=source{reverse[*s]=Some(i);cells.push(old_cells[*s].clone());states.push(old_states[*s].clone());}
        else{cells.push(Value::Null);states.push(json!("constructed-completion"));}
        if states.last().is_some_and(|x|x=="constructed-completion"){hidden_count+=1;}
    }
    let mut remapped=Vec::new();
    for hit in hits{
        b.charge(32,c)?;
        let i=count(&hit["face"])?;
        let actual=reverse.get(i).copied().flatten().ok_or("E_INTEGRITY: fitted first-hit anchor omitted by topology patch")?;
        let bytes=crate::native_program::value_bytes(hit,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_add(64).ok_or("E_LIMIT: retained mapped original fit ray")?)?;
        let mut hit=hit.clone();hit["face"]=json!(actual);remapped.push(hit);
    }
    evidence["measuredFitFaceCorrespondence"]["hits"]=json!(remapped);
    evidence["faceCells"]=json!(cells);evidence["faceState"]=json!(states);
    evidence["originalFittedFaceAncestry"]=json!(mesh.face_sources);
    evidence["faceIndexSpace"]=json!("selected explicit surface faces; baseline finite-element samples retain original cell scope");
    evidence["unobservedRegionAuthority"]=json!("selected bounded topology hypothesis; not canonical anatomy");
    if mesh.cavities()>0{
        // A negative boundary is not independently usable as a solid;
        // opening an exterior alone would instead silently fill its cavities.
        let mut assembly=Vec::new();
        for (i,shell) in mesh.shells.iter().enumerate(){
            b.charge(64,c)?;
            b.reserve(u64::try_from(shell.faces.len())?.checked_mul(48).and_then(|n|n.checked_add(1024))
                .ok_or("E_LIMIT: retained nested shell face scope")?)?;
            let negative=shell.depth%2==1;
            assembly.push(json!({"shellIndex":i,"parentShellIndex":shell.parent,"nestingDepth":shell.depth,
                "parentExteriorShellIndex":if negative{shell.parent}else{None},
                "parentCavityShellIndex":if negative{None}else{shell.parent},"candidateFaceIndices":shell.faces,
                "boundaryRole":if negative{"negative-cavity"}else if shell.depth>0{"positive-material-island"}else{"positive-material-exterior"},
                "baseOriginalPartitions":support[i]}));
        }
        if let Some(fields)=evidence.as_object_mut(){fields.remove("separateMeasuredShells");}
        evidence["nestedMeasuredMaterialAssembly"]=json!({"shells":assembly,"cavityInteriorOriginalWitnesses":interior["cavities"],
            "materialIslandOriginalWitnesses":interior["islands"],
            "laminarTopologyDigest":if mesh.forest_digest.is_empty(){None}else{Some(mesh.forest_digest.as_str())},
            "standaloneShellReadback":false,"canonicalMutation":false,"materialRule":"oriented-nonzero-winding"});
    }else if mesh.shells.len()>1{
        let mut separated=Vec::new();
        for (ordinal,shell) in mesh.shells.iter().enumerate(){
            b.charge(64,c)?;
            let workspace=u64::try_from(shell.faces.len())?.checked_mul(864).ok_or("E_LIMIT: separately usable native shell layout")?;
            b.reserve(workspace)?;
            let mut lookup=BTreeMap::new();let mut vertices=Vec::new();
            let mut triangles=Vec::new();let mut fitted=Vec::new();
            for &f in &shell.faces{
                b.charge(48,c)?;
                let mut local=[0;3];
                for (i,&v) in mesh.faces[f].iter().enumerate(){
                    local[i]=*lookup.entry(v).or_insert_with(||{let at=vertices.len();vertices.push(v);at});
                }
                triangles.push(local);
                if evidence["faceState"][f]=="measured-first-hit-fit"{
                    let prior=mesh.face_sources[f].ok_or("E_INTEGRITY: each measured shell anchor must retain exact earlier incidence")?;
                    fitted.push(prior);
                }
            }
            if fitted.is_empty(){return Err("E_EVIDENCE: a separate shell has no retained measured fitting anchors".into());}
            let anchor=json!({"baseBindingGeometryDigest":baseline,"retainedSourceFaces":fitted});
            let shell_id=crate::operative::digest("K01-measured-solid-component-ancestry/v1",&anchor)?;
            separated.push(json!({"shellBindingDigest":shell_id,"ancestry":anchor,"vertexIndices":vertices,
                "faceIndices":shell.faces,"localTriangles":triangles,"originalPartitions":support[ordinal],
                "canonicalMutation":false,"independentlyCheckedDisjoint":true}));
        }
        evidence["separateMeasuredShells"]=json!(separated);
    }
    let scope=component["faceLabels"].as_array().and_then(|rows|rows.first()).and_then(Value::as_str)
        .ok_or("E_INVARIANT: signed solid component role")?.to_owned();
    component["faceLabels"]=json!(vec![scope;mesh.faces.len()]);
    component["uv"]=json!(vec![[0.;2];mesh.vertices.len()]);
    component["vertices"]=json!(mesh.vertices);component["triangles"]=json!(mesh.faces);component["normals"]=json!(mesh.normals);
    component["hiddenCompletionCandidate"]=json!(id);
    let report=&mut extracted["report"];
    report["vertices"]=json!(v);report["faces"]=json!(f);
    report["cavityCount"]=json!(mesh.cavities());
    report["materialIslandCount"]=json!(mesh.islands());
    report["materialComponents"]=json!(mesh.topology[0].saturating_sub(mesh.cavities()));
    report["connectedComponents"]=json!(mesh.topology[0]);report["boundaryLoops"]=json!(mesh.topology[1]);report["genusSum"]=json!(mesh.topology[2]);
    report["worldVolume"]=json!(mesh.volume);report["exactSelfIntersectionPairChecks"]=json!(mesh.pairs);
    report["constructedCompletionFaces"]=json!(hidden_count);report["sourceSupportedFitFaces"]=json!(f-u64::try_from(hidden_count)?);
    report["normalizedSignedVolume"]=json!(mesh.normalized_volume);
    Ok(())
}

#[cfg(test)]
mod future_distinct_topology_fixtures{
    use super::*;
    #[test]
    fn separate_positive_shells_need_separate_original_partitions_and_cannot_hide_nesting()->Result<()>{
        fn tetra(origin:Point,size:f64)->[Point;4]{
            [origin,add(origin,[size,0.,0.]),add(origin,[0.,size,0.]),add(origin,[0.,0.,size])]
        }
        let mut points=tetra([0.1,0.1,0.2],0.25).to_vec();
        points.extend(tetra([0.55,0.1,0.2],0.25));
        let faces=vec![[0,2,1],[0,1,3],[0,3,2],[1,2,3],[4,6,5],[4,5,7],[4,7,6],[5,6,7]];
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut p=Policy::read(&tests::policy())?;p.minimum_component_volume=1e-8;
        let domain=Domain{origin:[0.;3],size:1.};
        let (shells,face_shells)=connected_shells(&points,&faces,domain,2,0,p.minimum_component_volume,&mut b,&c)?
            .ok_or("E_FIXTURE: two independently separated shells")?;
        assert_eq!(face_shells,[0,0,0,0,1,1,1,1]);
        let mesh=Mesh{vertices:points,faces:faces.clone(),face_sources:(0..8).map(Some).collect(),
            normals:vec![],topology:[2,0,0],pairs:0,volume:0.,normalized_volume:0.,shells,face_shells,forest_digest:String::new()};
        let h=Bvh::build(faces.len(),8,|f|Ok(faces[f].map(|i|mesh.vertices[i])),&mut b,&c)?;
        let ray=|x,source,heldout|Sample{source,heldout,pixel:7,point:[x,0.14,0.2],
            depth_camera:Some([x,0.14,-1.]),sigma:0.0001,normal:[0.,0.,-1.],area:1.,weight:1.};
        let mut base=Evidence{samples:vec![ray(0.13,0,false),ray(0.13,1,true),ray(0.58,2,false)],rays:vec![],reports:vec![]};
        assert!(shell_capture_sources(&h,&mesh,&base,domain,3.,&mut b,&c)?.is_none());
        base.samples.push(ray(0.58,3,true));
        let sources=shell_capture_sources(&h,&mesh,&base,domain,3.,&mut b,&c)?
            .ok_or("E_FIXTURE: shell-wise independent original support")?;
        assert_eq!(sources[0],(BTreeSet::from([0]),BTreeSet::from([1])));
        assert_eq!(sources[1],(BTreeSet::from([2]),BTreeSet::from([3])));
        let mut nested=tetra([0.1,0.1,0.1],0.7).to_vec();
        nested.extend(tetra([0.24,0.23,0.22],0.09));
        assert!(connected_shells(&nested,&faces,domain,2,0,p.minimum_component_volume,&mut b,&c)?.is_none());
        Ok(())
    }

    #[test]
    fn only_distinct_interior_originals_can_authorize_a_contained_negative_boundary()->Result<()>{
        fn cube(lo:f64,hi:f64)->[Point;8]{
            [[lo,lo,lo],[hi,lo,lo],[hi,hi,lo],[lo,hi,lo],
             [lo,lo,hi],[hi,lo,hi],[hi,hi,hi],[lo,hi,hi]]
        }
        let faces=[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],
                   [1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]];
        let points=cube(0.1,0.9);
        let original=json!({"component":{"id":"fixture","vertices":points,"triangles":faces,"faceLabels":vec!["body";12],
            "reconstructionEvidence":{"faceState":(0..12).map(|i|if i<2{"measured-first-hit-fit"}else{"constructed-completion"}).collect::<Vec<_>>(),
                "faceCells":(0..12).collect::<Vec<_>>(),"measuredFitFaceCorrespondence":{"hits":[{"face":0,"source":0,"pixel":7}]}}},"report":{}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<28);
        let frame=json!("registered");
        let pin=request_digest(&original["component"],&frame,&mut b,&c)?;
        let mut negative=vec![faces[2]];
        negative.extend(faces.iter().map(|&[a,b,d]|[a+8,d+8,b+8]));
        let spec=json!({"schema":HIDDEN_CAVITY_FAMILY,"baseBindingGeometryDigest":pin,"replaceFaces":[2],
            "selectionDepthSources":[2,3],"alternatives":[
                {"id":"solid","newVerticesMetres":[],"triangles":[faces[2]]},
                {"id":"void","newVerticesMetres":cube(0.35,0.65),"triangles":negative}]});
        let depth=|source,heldout,origin,point|Sample{source,heldout,pixel:7,point,depth_camera:Some(origin),
            sigma:0.0001,normal:[0.,0.,1.],area:1.,weight:1.};
        let base=Evidence{samples:vec![depth(0,false,[0.61,0.41,-0.5],[0.61,0.41,0.1]),
            depth(1,true,[0.58,0.41,-0.5],[0.58,0.41,0.1])],rays:vec![],reports:vec![]};
        let report=|source,work,lineage:&str|json!({"source":source,"state":"source-asserted-measured","partition":"heldout",
            "sourceGroup":format!("group-{source}"),"sha256":format!("{source:064x}"),
            "independentCaptureScope":{"sourceWork":work,"captureLineage":[lineage]}});
        let mut selection=Evidence{samples:vec![depth(2,true,[0.47,0.44,0.56],[0.47,0.44,0.35])],
            rays:vec![],reports:vec![report(2,"work-a","rig-a")]};
        let domain=Domain{origin:[0.;3],size:1.};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(3.);
        p.vertices=100;p.faces=100;p.pairs=10000;
        let mut actual=original.clone();
        let mut before_spec=spec.clone();
        before_spec["selectionDepthSources"]=json!([]);
        let provisional=apply(&mut actual,&before_spec,&base,&Evidence{samples:vec![],rays:vec![],reports:vec![]},
            domain,&frame,&p,&mut b,&c)?;
        assert_eq!(provisional["compatibleCount"],2);
        assert!(provisional["selectedCandidate"].is_null());
        assert_eq!(provisional["candidateAlternatives"][1]["state"],"compatible-awaiting-independent-cavity-originals");
        assert_eq!(actual,original);
        let pending=apply(&mut actual,&spec,&base,&selection,domain,&frame,&p,&mut b,&c)?;
        assert!(pending["selectedCandidate"].is_null());
        assert_eq!(pending["candidateAlternatives"][1]["state"],"compatible-awaiting-independent-cavity-originals");
        assert_eq!(actual,original);
        selection.samples.push(depth(3,true,[0.54,0.48,0.52],[0.54,0.48,0.35]));
        selection.reports.push(report(3,"work-b","rig-a"));
        assert!(apply(&mut actual,&spec,&base,&selection,domain,&frame,&p,&mut b,&c)?["selectedCandidate"].is_null());
        assert_eq!(actual,original);
        selection.reports[1]=report(3,"work-b","rig-b");
        let selected=apply(&mut actual,&spec,&base,&selection,domain,&frame,&p,&mut b,&c)?;
        assert_eq!(selected["selectedCandidate"],"void");
        assert_eq!(actual["report"]["cavityCount"],1);
        assert_eq!(actual["report"]["materialComponents"],1);
        assert!(actual["component"]["reconstructionEvidence"]["separateMeasuredShells"].is_null());
        assert_eq!(actual["component"]["reconstructionEvidence"]["nestedMeasuredMaterialAssembly"]["shells"][1]["boundaryRole"],"negative-cavity");
        let candidate_points=array(&actual["component"]["vertices"])?;
        let candidate_faces=array(&actual["component"]["triangles"])?;
        let decoded=candidate_faces.iter().map(|f|->Result<[Point;3]>{
            let [a,z,q]=indices(f,candidate_points.len())?;
            Ok([vector(&candidate_points[a])?,vector(&candidate_points[z])?,vector(&candidate_points[q])?])
        }).collect::<Result<Vec<_>>>()?;
        let witness=&actual["closedDepthWitness"];
        assert_eq!(extract::observe_reopened_depth(witness,&decoded,&mut b,&c)?["verifiedOriginalCavityCameraLocations"],2);
        let filled=faces.iter().map(|f|f.map(|i|points[i])).collect::<Vec<_>>();
        assert!(extract::observe_reopened_depth(witness,&filled,&mut b,&c).is_err());
        let mut wrong=spec.clone();
        wrong["alternatives"][1]["triangles"]=json!(std::iter::once(faces[2])
            .chain(faces.iter().map(|f|f.map(|v|v+8))).collect::<Vec<_>>());
        assert!(apply(&mut original.clone(),&wrong,&base,&selection,domain,&frame,&p,&mut b,&c)?["selectedCandidate"].is_null());
        Ok(())
    }

    #[test]
    fn contained_positive_island_needs_independent_views_from_the_actual_adjacent_void()->Result<()>{
        fn cube(lo:f64,hi:f64)->[Point;8]{
            [[lo,lo,lo],[hi,lo,lo],[hi,hi,lo],[lo,hi,lo],
             [lo,lo,hi],[hi,lo,hi],[hi,hi,hi],[lo,hi,hi]]
        }
        let faces=[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],
                   [1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]];
        let original=json!({"component":{"id":"fixture","vertices":cube(0.1,0.9),"triangles":faces,"faceLabels":vec!["body";12],
            "reconstructionEvidence":{"faceState":(0..12).map(|i|if i<2{"measured-first-hit-fit"}else{"constructed-completion"}).collect::<Vec<_>>(),
                "faceCells":(0..12).collect::<Vec<_>>(),"measuredFitFaceCorrespondence":{"hits":[{"face":0,"source":0,"pixel":7}]}}},"report":{}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let frame=json!("registered");
        let pin=request_digest(&original["component"],&frame,&mut b,&c)?;
        let mut negative=vec![faces[2]];
        negative.extend(faces.iter().map(|&[a,b,d]|[a+8,d+8,b+8]));
        let mut nested=negative.clone();
        nested.extend(faces.iter().map(|f|f.map(|v|v+16)));
        let depth=|source,heldout,origin,point|Sample{source,heldout,pixel:7,point,depth_camera:Some(origin),
            sigma:0.0001,normal:[0.,0.,1.],area:1.,weight:1.};
        let base=Evidence{samples:vec![depth(0,false,[0.61,0.41,-0.5],[0.61,0.41,0.1]),
            depth(1,true,[0.58,0.41,-0.5],[0.58,0.41,0.1])],rays:vec![],reports:vec![]};
        let report=|source|json!({"source":source,"state":"source-asserted-measured","partition":"heldout",
            "sourceGroup":format!("group-{source}"),"sha256":format!("{source:064x}"),
            "independentCaptureScope":{"sourceWork":format!("work-{source}"),"captureLineage":[format!("capture-{source}")]}});
        let mut selection=Evidence{samples:vec![depth(2,true,[0.31,0.29,0.45],[0.31,0.29,0.2]),
            depth(3,true,[0.35,0.28,0.66],[0.35,0.28,0.2]),depth(4,true,[0.49,0.46,0.31],[0.49,0.46,0.42])],
            rays:vec![],reports:vec![report(2),report(3),report(4)]};
        let nested_points=cube(0.2,0.8).into_iter().chain(cube(0.42,0.58)).collect::<Vec<_>>();
        let spec=json!({"schema":HIDDEN_LAMINAR_FAMILY,"baseBindingGeometryDigest":pin,"replaceFaces":[2],
            "selectionDepthSources":[2,3,4,5],"alternatives":[
                {"id":"cavity","newVerticesMetres":cube(0.2,0.8),"triangles":negative},
                {"id":"island","newVerticesMetres":nested_points,"triangles":nested}]});
        let domain=Domain{origin:[0.;3],size:1.};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(3.);
        p.vertices=100;p.faces=100;p.pairs=10000;
        let mut actual=original.clone();
        let mut before_spec=spec.clone();
        before_spec["selectionDepthSources"]=json!([]);
        let provisional=apply(&mut actual,&before_spec,&base,&Evidence{samples:vec![],rays:vec![],reports:vec![]},
            domain,&frame,&p,&mut b,&c)?;
        assert_eq!(provisional["compatibleCount"],2);
        assert!(provisional["selectedCandidate"].is_null());
        assert_eq!(provisional["candidateAlternatives"][1]["state"],"compatible-awaiting-independent-cavity-originals");
        assert_eq!(actual,original);
        let pending=apply(&mut actual,&spec,&base,&selection,domain,&frame,&p,&mut b,&c)?;
        assert!(pending["selectedCandidate"].is_null());
        assert_eq!(pending["candidateAlternatives"][1]["state"],"compatible-awaiting-independent-nested-originals");
        assert_eq!(actual,original);
        // From inside solid the view to the island's upper exterior wall is
        // back-facing. An accepted negative cavity must not legitimize it.
        selection.samples.push(depth(5,true,[0.53,0.46,0.53],[0.53,0.46,0.58]));
        selection.reports.push(report(5));
        assert!(apply(&mut actual,&spec,&base,&selection,domain,&frame,&p,&mut b,&c)?["selectedCandidate"].is_null());
        assert_eq!(actual,original);
        selection.samples[3]=depth(5,true,[0.53,0.46,0.67],[0.53,0.46,0.58]);
        let selection_result=apply(&mut actual,&spec,&base,&selection,domain,&frame,&p,&mut b,&c)?;
        assert_eq!(selection_result["selectedCandidate"],"island");
        assert_eq!(actual["report"]["cavityCount"],1);
        assert_eq!(actual["report"]["materialIslandCount"],1);
        assert_eq!(actual["report"]["materialComponents"],2);
        let assembly=&actual["component"]["reconstructionEvidence"]["nestedMeasuredMaterialAssembly"];
        assert_eq!(assembly["shells"][1]["parentExteriorShellIndex"],0);
        assert_eq!(assembly["shells"][2]["parentCavityShellIndex"],1);
        assert_eq!(assembly["shells"][2]["boundaryRole"],"positive-material-island");
        let candidate_points=array(&actual["component"]["vertices"])?;
        let candidate_faces=array(&actual["component"]["triangles"])?;
        let mut points=Vec::new();let mut parsed=Vec::new();
        for p in candidate_points{points.push(vector(p)?);}
        for f in candidate_faces{parsed.push(indices(f,points.len())?);}
        let mut decoded=parsed.iter().map(|&f|f.map(|i|points[i])).collect::<Vec<_>>();
        let frozen=Bvh::build(parsed.len(),8,|i|Ok(decoded[i]),&mut b,&c)?;
        let (unproven,only_forest)=observe_extracted_shells(&points,&parsed,&frozen,3,&[&base],domain,&p,&mut b,&c)?;
        assert_eq!(unproven["provisional"],true);
        assert!(only_forest["originalCavityInteriorWitnesses"].is_null());
        let (shown,observed)=observe_extracted_shells(&points,&parsed,&frozen,3,&[&base,&selection],domain,&p,&mut b,&c)?;
        assert_eq!(shown["provisional"],false);
        assert_eq!(shown["nestedShellCount"],2);
        assert_eq!(array(&observed["originalNestedIslandExteriorWitnesses"])?.len(),1);
        b.release(frozen.resident_bytes());drop(frozen);
        let mut misoriented=parsed.clone();
        for row in array(&assembly["shells"][1]["candidateFaceIndices"])?{misoriented[count(row)?].swap(1,2);}
        let wrong=Bvh::build(misoriented.len(),8,|i|Ok(misoriented[i].map(|j|points[j])),&mut b,&c)?;
        assert!(observe_extracted_shells(&points,&misoriented,&wrong,3,&[&base,&selection],domain,&p,&mut b,&c).is_err());
        b.release(wrong.resident_bytes());drop(wrong);
        let witness=&actual["closedDepthWitness"];
        let reopened=extract::observe_reopened_depth(witness,&decoded,&mut b,&c)?;
        assert_eq!(reopened["verifiedOriginalCavityCameraLocations"],2);
        assert_eq!(reopened["verifiedOriginalIslandCameraLocations"],2);
        assert_eq!(reopened["verifiedLaminarTopology"]["verifiedShells"],3);
        assert_eq!(reopened["verifiedLaminarTopology"]["laminarTopologyDigest"],assembly["laminarTopologyDigest"]);
        let mut reordered=decoded.clone();reordered.reverse();
        assert_eq!(extract::observe_reopened_depth(witness,&reordered,&mut b,&c)?["verifiedLaminarTopology"]["verifiedShells"],3);
        // The replacement observer still has original depth and occupies
        // material-free space, but it looks at the negative wall, not the
        // same positive decoded island as its purported companion.
        let mut wrong_wall=witness.clone();
        wrong_wall["originalNestedIslandExteriorWitnesses"][0]["independentOriginalAdjacentVoidFirstHits"][0]=
            witness["originalCavityInteriorWitnesses"][0]["independentOriginalInteriorFirstHits"][0].clone();
        assert!(extract::observe_reopened_depth(&wrong_wall,&decoded,&mut b,&c)
            .unwrap_err().to_string().contains("same original nested shell"));
        let mut wrong_parent=witness.clone();
        wrong_parent["originalNestedIslandExteriorWitnesses"][0]["parentCavityShellIndex"]=json!(0);
        assert!(extract::observe_reopened_depth(&wrong_parent,&decoded,&mut b,&c)
            .unwrap_err().to_string().contains("shell-to-parent correspondence"));
        let mut open=decoded.clone();
        open.remove(28); // lateral island face, not either original axial hit
        assert!(extract::observe_reopened_depth(witness,&open,&mut b,&c).is_err());
        let mut changed=witness.clone();
        changed["originalLaminarTopology"]["laminarTopologyDigest"]=json!("0".repeat(64));
        assert!(extract::observe_reopened_depth(&changed,&decoded,&mut b,&c).is_err());
        decoded.truncate(24);
        assert!(extract::observe_reopened_depth(witness,&decoded,&mut b,&c).is_err());
        parsed.reverse();
        let (shells,_)=connected_shells(&points,&parsed,domain,3,usize::MAX,p.minimum_component_volume,&mut b,&c)?
            .ok_or("E_FIXTURE: exact reordering of the laminar shell set")?;
        assert_eq!(assembly["laminarTopologyDigest"],json!(forest_signature(&shells,&parsed,&mut b,&c)?));
        assert!(connected_shells(&points,&parsed,domain,3,1,p.minimum_component_volume,&mut b,&c)?.is_none());
        Ok(())
    }

    #[test]
    fn original_visible_clearance_can_distinguish_tunnel_from_closed_alternative()->Result<()>{
        let points=[[0.2,0.2,0.2],[0.8,0.2,0.2],[0.8,0.8,0.2],[0.2,0.8,0.2],
                    [0.2,0.2,0.8],[0.8,0.2,0.8],[0.8,0.8,0.8],[0.2,0.8,0.8]];
        let faces=[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],
                   [1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]];
        let original=json!({"component":{"id":"fixture","vertices":points,"triangles":faces,"faceLabels":vec!["body";12],
            "reconstructionEvidence":{"faceState":(0..12).map(|i|if i<2{"measured-first-hit-fit"}else{"constructed-completion"}).collect::<Vec<_>>(),
                "faceCells":(0..12).collect::<Vec<_>>(),"measuredFitFaceCorrespondence":{"hits":[{"face":0,"source":0,"pixel":7}]}}},"report":{}});
        let mut tunnel=Vec::<[usize;3]>::new();
        for (outer,inner) in [([0,1,5,4],[8,9,10,11]),([2,3,7,6],[13,12,15,14])]{
            for i in 0..4{
                let z=(i+1)%4;
                tunnel.push([outer[i],outer[z],inner[z]]);
                tunnel.push([outer[i],inner[z],inner[i]]);
            }
        }
        for i in 0..4{
            let z=(i+1)%4;
            tunnel.push([8+i,8+z,12+z]);tunnel.push([8+i,12+z,12+i]);
        }
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<27);
        let frame=json!("registered");
        let pin=request_digest(&original["component"],&frame,&mut b,&c)?;
        let spec=json!({"schema":HIDDEN_TOPOLOGY_FAMILY,"baseBindingGeometryDigest":pin,"replaceFaces":[4,5,8,9],
            "selectionDepthSources":[],"alternatives":[
                {"id":"closed","newVerticesMetres":[],"triangles":[faces[4],faces[5],faces[8],faces[9]]},
                {"id":"tunnel","newVerticesMetres":[[0.4,0.2,0.4],[0.6,0.2,0.4],[0.6,0.2,0.6],[0.4,0.2,0.6],
                    [0.4,0.8,0.4],[0.6,0.8,0.4],[0.6,0.8,0.6],[0.4,0.8,0.6]],"triangles":tunnel}]});
        let depth=|source,heldout,origin,point|Sample{source,heldout,pixel:7,point,depth_camera:Some(origin),
            sigma:0.0001,normal:[0.,0.,1.],area:1.,weight:1.};
        let base=Evidence{samples:vec![depth(0,false,[0.58,0.43,-1.],[0.58,0.43,0.2]),
            depth(1,true,[0.58,0.43,-1.],[0.58,0.43,0.2])],rays:vec![],reports:vec![]};
        let mut selecting=Evidence{samples:vec![],rays:vec![],reports:vec![]};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(3.);
        p.vertices=100;p.faces=100;p.pairs=10000;
        let domain=Domain{origin:[0.;3],size:1.};
        let mut actual=original.clone();
        let no_observations=apply(&mut actual,&spec,&base,&selecting,domain,&frame,&p,&mut b,&c)?;
        assert_eq!(no_observations["compatibleCount"],2);assert_eq!(no_observations["comparedDistinctBaseTopologies"],2);
        assert!(no_observations["selectedCandidate"].is_null());assert_eq!(actual,original);
        // An independent clear interval traverses the actual bore without
        // fabricating a selecting surface observation.
        // The selecting capture's interval has actual calibrated cleared
        // extent, but no reliably oriented first-hit surface sample.
        selecting.rays.push(Ray{origin:[0.5,0.,0.5],end:[0.5,1.,0.5],source:2,pixel:8,heldout:true});
        let original_report=|source,partition:&str|json!({"source":source,"state":"source-asserted-measured","partition":partition,
            "sourceGroup":format!("camera-{source}"),"independentCaptureScope":{"sourceWork":format!("work-{source}"),
                "captureLineage":[format!("capture-{source}")]}});
        selecting.reports.push(original_report(2,"heldout"));
        let mut combined=Evidence{samples:base.samples.clone(),rays:selecting.rays.clone(),
            reports:vec![original_report(0,"fit"),original_report(1,"heldout"),selecting.reports[0].clone()]};
        p.minimum_heldout=1;
        let mut enrolled=spec.clone();
        enrolled["selectionDepthSources"]=json!([2]);
        let mut inferred=Evidence{samples:combined.samples.clone(),rays:combined.rays.clone(),reports:combined.reports.clone()};
        inferred.reports[2]["state"]=json!("owned-inferred");
        assert!(super::super::split(&mut inferred,&enrolled,&p,&mut b,&c).is_err());
        let selecting=super::super::split(&mut combined,&enrolled,&p,&mut b,&c)?;
        assert!(selecting.samples.is_empty());assert_eq!(selecting.rays.len(),1);
        let choice=apply(&mut actual,&enrolled,&combined,&selecting,domain,&frame,&p,&mut b,&c)?;
        assert_eq!(choice["selectedCandidate"],"tunnel");
        assert_eq!(actual["report"]["genusSum"],1);
        assert_eq!(actual["component"]["triangles"][0],json!(faces[0]));
        assert_eq!(actual["component"]["reconstructionEvidence"]["measuredFitFaceCorrespondence"]["hits"][0]["face"],0);
        let wrong=faces.iter().map(|f|f.map(|i|points[i])).collect::<Vec<_>>();
        let read_points=array(&actual["component"]["vertices"])?;
        let idx=array(&actual["component"]["triangles"])?;
        let parsed=idx.iter().map(|v|->Result<[Point;3]>{
            let i=indices(v,read_points.len())?;
            Ok([vector(&read_points[i[0]])?,vector(&read_points[i[1]])?,vector(&read_points[i[2]])?])
        }).collect::<Result<Vec<_>>>()?;
        let witness=&actual["closedDepthWitness"];
        assert_eq!(extract::observe_reopened_depth(witness,&parsed,&mut b,&c)?["verifiedFreeSpaceRays"],1);
        assert!(extract::observe_reopened_depth(witness,&wrong,&mut b,&c).is_err());
        let auto=json!({"schema":HIDDEN_CHANNEL_FAMILY,"baseBindingGeometryDigest":pin,"replaceFaces":[4,5,8,9],
            "selectionDepthSources":[2],"insetFraction":2./3.,"maximumConnectorChordMetres":0.65});
        let mut generated=original.clone();
        let decision=apply(&mut generated,&auto,&combined,&selecting,domain,&frame,&p,&mut b,&c)?;
        assert_eq!(decision["selectedCandidate"],"native-channel");
        assert_eq!(decision["producer"]["selectionOriginalsUsedForProposal"],false);
        assert_eq!(generated["report"]["genusSum"],1);
        let read_points=array(&generated["component"]["vertices"])?;
        let idx=array(&generated["component"]["triangles"])?;
        let actual=idx.iter().map(|v|->Result<[Point;3]>{
            let i=indices(v,read_points.len())?;
            Ok([vector(&read_points[i[0]])?,vector(&read_points[i[1]])?,vector(&read_points[i[2]])?])
        }).collect::<Result<Vec<_>>>()?;
        let proof=extract::observe_reopened_depth(&generated["closedDepthWitness"],&actual,&mut b,&c)?;
        assert_eq!(proof["verifiedFreeSpaceRays"],1);
        assert_eq!(proof["verifiedLaminarTopology"]["verifiedShells"],1);
        let mut too_short=auto.clone();too_short["maximumConnectorChordMetres"]=json!(0.59);
        let mut no_channel=original.clone();
        assert_eq!(apply(&mut no_channel,&too_short,&combined,&selecting,domain,&frame,&p,&mut b,&c)?["reason"],
            "no-two-oriented-hidden-collars-with-an-admitted-channel");
        assert_eq!(no_channel,original);
        let mut tampered=spec.clone();tampered["baseBindingGeometryDigest"]=json!("0".repeat(64));
        assert!(apply(&mut original.clone(),&tampered,&base,&selecting,domain,&frame,&p,&mut b,&c).is_err());
        Ok(())
    }
}
