//! Open actual original manifold rings and handles along metered edges.
//! Seam copies are actual chart corners; no source point or face is moved.
use super::*;
use std::cmp::Ordering;
use std::collections::BinaryHeap;

pub(super) fn boundaries(vertex_count:usize,faces:&[[usize;3]],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(Vec<Vec<usize>>,i128)>>{
    let mut edges=BTreeMap::<Edge,Vec<(usize,usize)>>::new();
    for face in faces{b.charge(48,c)?;for k in 0..3{
        let [a,z]=[face[k],face[(k+1)%3]];
        edges.entry(edge(a,z)).or_default().push((a,z));
    }}
    let mut next=BTreeMap::new();let mut incoming=BTreeSet::new();
    for uses in edges.values(){
        b.charge(16,c)?;
        match uses.as_slice(){
            [(a,z)] if a!=z=>{
                if next.insert(*a,*z).is_some()||!incoming.insert(*z){return Ok(None);}
            }
            [(a,z),(u,v)] if a==v&&z==u&&a!=z=>{},
            _=>return Ok(None),
        }
    }
    let mut seen=BTreeSet::new();let mut loops=Vec::new();
    for &root in next.keys(){
        if seen.contains(&root){continue;}
        let mut path=Vec::new();let mut at=root;
        loop{
            b.charge(16,c)?;
            if !seen.insert(at){if at!=root{return Ok(None);}break;}
            path.push(at);
            let Some(&v)=next.get(&at)else{return Ok(None);};at=v;
        }
        if path.len()<3{return Ok(None);}
        loops.push(path);
    }
    Ok(Some((loops,vertex_count as i128-edges.len()as i128+faces.len()as i128)))
}

#[derive(Clone,Copy)]struct Candidate{distance:f64,vertex:usize}
impl PartialEq for Candidate{
    fn eq(&self,other:&Self)->bool{self.distance.total_cmp(&other.distance)==Ordering::Equal&&self.vertex==other.vertex}
}
impl Eq for Candidate{}
impl PartialOrd for Candidate{
    fn partial_cmp(&self,other:&Self)->Option<Ordering>{Some(self.cmp(other))}
}
impl Ord for Candidate{
    fn cmp(&self,other:&Self)->Ordering{
        other.distance.total_cmp(&self.distance).then_with(||other.vertex.cmp(&self.vertex))
    }
}
fn representative(parent:&mut[usize],mut i:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    while parent[i]!=i{
        b.charge(8,c)?;
        parent[i]=parent[parent[i]];i=parent[i];
    }
    Ok(i)
}
type Cut=(Vec<usize>,Vec<[usize;3]>,Vec<Edge>);
pub(super) fn open_rings(points:&[Point],faces:&[[usize;3]],loops:&[Vec<usize>],p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Cut>>{
    b.with_live_scope(|b|{
        if loops.len()<2||loops.len()-1>p.seam_edges{return Ok(None);}
        b.reserve(bytes(points.len(),192)?.checked_add(bytes(faces.len(),1024)?)
            .ok_or("E_LIMIT: actual UV seam graph and split-corner workspace")?)?;
        let mut uses=BTreeMap::<Edge,Vec<(usize,usize)>>::new();
        for (f,face) in faces.iter().enumerate(){b.charge(64,c)?;for k in 0..3{
            uses.entry(edge(face[k],face[(k+1)%3])).or_default().push((f,k));
        }}
        let mut neighbors=vec![Vec::<(usize,f64)>::new();points.len()];
        for (&[a,z],touches) in &uses{
            b.charge(40,c)?;
            if touches.len()!=2{continue;}
            let metric=length(sub(points[a],points[z]));
            if !metric.is_finite()||metric<=0.{return Ok(None);}
            neighbors[a].push((z,metric));neighbors[z].push((a,metric));
        }
        let mut owner=vec![None;points.len()];let mut joined=vec![false;loops.len()];
        for (group,curve) in loops.iter().enumerate(){for &v in curve{
            b.charge(16,c)?;
            if owner[v].replace(group).is_some(){return Ok(None);}
        }}
        let mut sources=vec![false;points.len()];
        for &v in &loops[0]{sources[v]=true;}joined[0]=true;
        let mut cuts=BTreeSet::new();let mut total=0.;
        for _ in 1..loops.len(){
            let mut queue=BinaryHeap::new();let mut distance=vec![f64::INFINITY;points.len()];let mut from=vec![None;points.len()];
            for (v,&selected) in sources.iter().enumerate(){
                b.charge(8,c)?;
                if selected{distance[v]=0.;queue.push(Candidate{distance:0.,vertex:v});}
            }
            let mut target=None;
            while let Some(Candidate{distance:here,vertex:v})=queue.pop(){
                b.charge(32,c)?;
                if here!=distance[v]{continue;}
                if let Some(untouched)=owner[v].filter(|&i|!joined[i]){target=Some((v,untouched));break;}
                for &(z,span) in &neighbors[v]{
                    b.charge(48,c)?;
                    let next=here+span;
                    if next<distance[z]{
                        from[z]=Some(v);distance[z]=next;queue.push(Candidate{distance:next,vertex:z});
                    }
                }
            }
            let Some((mut at,group))=target else{return Ok(None);};
            // Reconstruct from the actual graph predecessor chain, not a
            // proposed edge from straight-line proximity in world space.
            while let Some(prev)=from[at]{
                b.charge(40,c)?;
                let seam=edge(at,prev);
                if !cuts.insert(seam){return Ok(None);}
                total=crate::native_geometry::distance_upper_add(total,points[at],points[prev])?;
                if cuts.len()>p.seam_edges||total>p.seam_length{return Ok(None);}
                sources[at]=true;at=prev;
            }
            if !sources[at]{return Ok(None);}
            for &v in &loops[group]{sources[v]=true;}
            joined[group]=true;
        }
        split_corners(faces,&uses,cuts,b,c)
    })
}

fn split_corners(faces:&[[usize;3]],uses:&BTreeMap<Edge,Vec<(usize,usize)>>,cuts:BTreeSet<Edge>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Cut>>{
    let corner_count=faces.len().checked_mul(3).ok_or("E_LIMIT: actual atlas corner extent")?;
    let mut parent=(0..corner_count).collect::<Vec<_>>();let mut depth=vec![0u8;corner_count];
    for (edge,touch) in uses{
        b.charge(32,c)?;
        let [(a,i),(z,j)]=touch.as_slice()else{continue;};
        if cuts.contains(edge){continue;}
        let (a,i,z,j)=(*a,*i,*z,*j);
        for (v,w) in [(3*a+i,3*z+(j+1)%3),(3*a+(i+1)%3,3*z+j)]{
            let [v,w]=[representative(&mut parent,v,b,c)?,representative(&mut parent,w,b,c)?];
            if v==w{continue;}
            let (lo,hi)=if depth[v]<=depth[w]{(v,w)}else{(w,v)};
            parent[lo]=hi;
            if depth[lo]==depth[hi]{depth[hi]=depth[hi].checked_add(1).ok_or("E_LIMIT: actual chart corner union depth")?;}
        }
    }
    let mut indices=BTreeMap::new();let mut vertices=Vec::new();let mut triangles=Vec::new();
    triangles.try_reserve_exact(faces.len())?;
    for (f,face) in faces.iter().enumerate(){
        let mut actual=[0;3];
        for i in 0..3{
            b.charge(40,c)?;
            let root=representative(&mut parent,3*f+i,b,c)?;
            let local=*indices.entry(root).or_insert_with(||{vertices.push(face[i]);vertices.len()-1});
            if vertices[local]!=face[i]{return Err("E_INTEGRITY: seam corner grouping crossed different source vertices".into());}
            actual[i]=local;
        }
        triangles.push(actual);
    }
    // Verify the split itself. Merely finding paths on the source
    // graph is not proof of one actual topological chart disk.
    let Some((curves,chi))=boundaries(vertices.len(),&triangles,b,c)?else{return Ok(None);};
    if curves.len()!=1||chi!=1{return Ok(None);}
    Ok(Some((vertices,triangles,cuts.into_iter().collect())))
}

fn shortest_tree(neighbors:&[Vec<(usize,f64)>],root:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(Vec<Option<usize>>,Vec<f64>)>>{
    let mut distance=vec![f64::INFINITY;neighbors.len()];let mut prev=vec![None;neighbors.len()];
    let mut queue=BinaryHeap::new();distance[root]=0.;queue.push(Candidate{distance:0.,vertex:root});
    while let Some(Candidate{distance:here,vertex:v})=queue.pop(){
        b.charge(32,c)?;
        if here!=distance[v]{continue;}
        for &(z,span) in &neighbors[v]{
            b.charge(48,c)?;
            let next=here+span;
            if next<distance[z]{prev[z]=Some(v);distance[z]=next;queue.push(Candidate{distance:next,vertex:z});}
        }
    }
    if distance.iter().any(|d|!d.is_finite()){return Ok(None);}
    Ok(Some((prev,distance)))
}
fn add_path(mut at:usize,prev:&[Option<usize>],boundary:&BTreeMap<Edge,usize>,cuts:&mut BTreeSet<Edge>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    while let Some(z)=prev[at]{
        b.charge(24,c)?;
        let seam=edge(at,z);
        if !boundary.contains_key(&seam){
            cuts.insert(seam);
        }
        at=z;
    }
    Ok(())
}
fn fits_cut(points:&[Point],cuts:&BTreeSet<Edge>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if cuts.is_empty()||cuts.len()>p.seam_edges{return Ok(false);}
    let mut measure=0.;
    for &[a,z] in cuts{
        b.charge(16,c)?;
        measure=crate::native_geometry::distance_upper_add(measure,points[a],points[z])?;
        if measure>p.seam_length{return Ok(false);}
    }
    Ok(true)
}

/// A primal tree and disjoint dual tree leave exactly 2g handle edges.
/// Opening their tree paths eliminates handles. Existing boundary loops are
/// attached through real primal paths, then quotient corner topology is
/// recounted. Virtual cap faces are combinatorial only and never exported.
pub(super) fn open_handles(points:&[Point],faces:&[[usize;3]],loops:&[Vec<usize>],twice_genus:usize,
    p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Cut>>{
    b.with_live_scope(|b|{
        if p.seam_edges<2||p.seam_length<=0.{return Ok(None);}
        b.reserve(bytes(points.len(),384)?.checked_add(bytes(faces.len(),1280)?)
            .ok_or("E_LIMIT: actual UV handle cut graph and corner workspace")?)?;
        let mut uses=BTreeMap::<Edge,Vec<(usize,usize)>>::new();
        for (f,face) in faces.iter().enumerate(){b.charge(64,c)?;for k in 0..3{
            uses.entry(edge(face[k],face[(k+1)%3])).or_default().push((f,k));
        }}
        let mut boundary=BTreeMap::new();
        let dual_count=faces.len().checked_add(loops.len()).ok_or("E_LIMIT: real topology with virtual boundary nodes")?;
        for (curve,row) in loops.iter().enumerate(){for k in 0..row.len(){
            b.charge(16,c)?;
            if boundary.insert(edge(row[k],row[(k+1)%row.len()]),faces.len()+curve).is_some(){return Ok(None);}
        }}
        let mut neighbors=vec![Vec::<(usize,f64)>::new();points.len()];
        for &[a,z] in uses.keys(){
            b.charge(40,c)?;
            let metric=length(sub(points[a],points[z]));
            if !metric.is_finite()||metric<=0.{return Ok(None);}
            neighbors[a].push((z,metric));neighbors[z].push((a,metric));
        }
        let mut cuts=BTreeSet::new();
        if twice_genus==0&&loops.is_empty(){
            // A genus-zero closed surface first opens on an actual
            // two-edge incision, not a discarded model polygon.
            let mut selected=None;
            for (v,edges) in neighbors.iter().enumerate(){
                b.charge(bytes(edges.len(),48)?,c)?;
                let mut candidates=edges.iter().copied();
                let (Some(a),Some(z))=(candidates.next(),candidates.next())else{continue;};
                let (mut first,mut second)=if a.1<=z.1{(a,z)}else{(z,a)};
                for lane in candidates{
                    if lane.1<first.1{second=first;first=lane;}
                    else if lane.1<second.1{second=lane;}
                }
                let length_=first.1+second.1;
                if selected.as_ref().is_none_or(|(best,_)|length_<*best){
                    selected=Some((length_,[edge(v,first.0),edge(v,second.0)]));
                }
            }
            let Some((_,incision))=selected else{return Ok(None);};
            cuts.extend(incision);
        }else{
            let root=loops.first().and_then(|v|v.first()).copied().unwrap_or(0);
            let Some((prev,distance))=shortest_tree(&neighbors,root,b,c)?else{return Ok(None);};
            let mut primal=BTreeSet::new();
            for (i,&z) in prev.iter().enumerate(){b.charge(8,c)?;if let Some(z)=z{primal.insert(edge(i,z));}}
            let mut dual_edges=Vec::new();
            for (&pair,touch) in &uses{
                b.charge(32,c)?;
                if primal.contains(&pair){continue;}
                let faces=match touch.as_slice(){
                    [(a,_),(z,_)]=>[*a,*z],
                    [(a,_)]=>[*a,*boundary.get(&pair).ok_or("E_TOPOLOGY: actual manifold opening incidence")?],
                    _=>return Ok(None),
                };
                let [a,z]=pair;
                dual_edges.push((length(sub(points[a],points[z])),pair,faces));
            }
            // Keep longer dual edges whenever possible, leaving lower-cost
            // original handle candidates. Work remains bounded independently
            // of whether the resulting metric cut fits the signed allowance.
            let sort_factor=usize::BITS-(dual_edges.len().max(1)).leading_zeros();
            b.charge(bytes(dual_edges.len(),usize::try_from(sort_factor)?.checked_mul(96).ok_or("E_LIMIT: actual cut edge sort")?)?,c)?;
            dual_edges.sort_unstable_by(|a,z|z.0.total_cmp(&a.0).then_with(||a.1.cmp(&z.1)));
            let mut forest=(0..dual_count).collect::<Vec<_>>();let mut joined=0usize;let mut generators=Vec::new();
            for (_,pair,[a,z]) in dual_edges{
                b.charge(32,c)?;
                let [a,z]=[representative(&mut forest,a,b,c)?,representative(&mut forest,z,b,c)?];
                if a!=z{forest[a.max(z)]=a.min(z);joined+=1;}
                else{generators.push(pair);}
            }
            if joined+1!=dual_count||generators.len()!=twice_genus{return Ok(None);}
            for [a,z] in generators{
                b.charge(16,c)?;
                if !boundary.contains_key(&edge(a,z)){cuts.insert(edge(a,z));}
                add_path(a,&prev,&boundary,&mut cuts,b,c)?;
                add_path(z,&prev,&boundary,&mut cuts,b,c)?;
            }
            for row in loops.iter().skip(1){
                b.charge(bytes(row.len(),24)?,c)?;
                let Some(&v)=row.iter().min_by(|&&a,&&z|distance[a].total_cmp(&distance[z]).then_with(||a.cmp(&z)))else{return Ok(None);};
                add_path(v,&prev,&boundary,&mut cuts,b,c)?;
            }
            // A dangling path to an arbitrary chosen chart root does not
            // open a handle. Remove these unnecessary slit branches unless
            // they end at a real original boundary cycle.
            let protected=loops.iter().flatten().copied().collect::<BTreeSet<_>>();
            let mut incidence=vec![BTreeSet::new();points.len()];
            for &[a,z] in &cuts{b.charge(24,c)?;incidence[a].insert(z);incidence[z].insert(a);}
            let mut leaves=(0..points.len()).filter(|v|incidence[*v].len()==1&&!protected.contains(v)).collect::<Vec<_>>();
            while let Some(a)=leaves.pop(){
                b.charge(32,c)?;
                if incidence[a].len()!=1||protected.contains(&a){continue;}
                let Some(z)=incidence[a].pop_first()else{continue;};
                incidence[z].remove(&a);cuts.remove(&edge(a,z));
                if incidence[z].len()==1&&!protected.contains(&z){leaves.push(z);}
            }
        }
        if !fits_cut(points,&cuts,p,b,c)?{return Ok(None);}
        split_corners(faces,&uses,cuts,b,c)
    })
}
