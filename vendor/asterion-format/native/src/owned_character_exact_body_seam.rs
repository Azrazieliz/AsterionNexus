//! Exact cross-observation body seam assembly, separate from immutable
//! acquisition inputs and the unstitched body/rig/material representation.
use super::{size,source_receipt,Bvh,Piece,Point,Ref};
use crate::{native_geometry::{orientation_2d,RationalVertex},owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Position=[u64;3];
fn position(point:Point)->Position{point.map(|v|if v==0.{0}else{v.to_bits()})}
fn ordered<T:Ord+Copy>(a:T,z:T)->[T;2]{if a<z{[a,z]}else{[z,a]}}

#[derive(Clone,Copy)]
struct Boundary {piece:usize,face:usize,local:[usize;2],positions:[Position;2]}

/// Portable affine locator into the original oriented source face. For
/// unmodified incidence, use exact corner identity even when the displayed
/// coordinates are only a projection of retained rational originals. A cut
/// is admitted by partition_face only on binary64 source charts, so an
/// inserted corner can be located with the independent exact predicate.
pub(super) fn source_corner_weights(original:Point,source:[Point;3],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<[[f64;2];3]>>{
    b.charge(16,c)?;
    if let Some(i)=source.iter().position(|v|*v==original){
        let mut weights=[[0.,0.];3];weights[i]=[1.,1.];return Ok(Some(weights));
    }
    crate::native_geometry::exact_triangle_weights(original,source,b,c)
}
fn unresolved(state:&str)->Value{
    json!({"state":state,"nativeBody":null,"sourceObservationsRetained":true,"canonicalMutation":false})
}
fn same_original_vertex(a:&Piece,ai:usize,z:&Piece,zi:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(32,c)?;
    if a.vertices[ai]!=z.vertices[zi]{return Ok(false);}
    match (&a.rational_refinement,&z.rational_refinement){
        (Some(a),Some(z))=>{
            let left=&a.vertices[ai];let right=&z.vertices[zi];
            b.charge(left.resident_bytes()?.checked_add(right.resident_bytes()?)
                .ok_or("E_LIMIT: exact Character seam endpoint comparison")?,c)?;
            Ok(left==right)
        },
        (Some(source),None)=>Ok(source.bounds[ai].iter().zip(z.vertices[zi]).all(|(bound,v)|bound.defined&&bound.low==v&&bound.high==v)),
        (None,Some(source))=>Ok(source.bounds[zi].iter().zip(a.vertices[ai]).all(|(bound,v)|bound.defined&&bound.low==v&&bound.high==v)),
        (None,None)=>Ok(true),
    }
}
fn boundaries(pieces:&[Piece],b:&mut Budget,c:&AtomicBool)->Result<Option<BTreeMap<[Position;2],Vec<Boundary>>>>{
    let mut families=BTreeMap::<[Position;2],Vec<Boundary>>::new();
    for (piece_id,piece) in pieces.iter().enumerate(){
        let mut edges=BTreeMap::<[usize;2],(usize,[usize;2],usize)>::new();
        for (face,ids) in piece.faces.iter().enumerate(){
            for k in 0..3{
                b.charge(32,c)?;
                let a=ids[k];let z=ids[(k+1)%3];
                let key=ordered(a,z);
                if let Some((_,direction,n))=edges.get_mut(&key){
                    if *n!=1||*direction!=[z,a]{return Ok(None);}
                    *n=2;
                }else{b.reserve(128)?;edges.insert(key,(face,[a,z],1));}
            }
        }
        for (_, (face,local,n)) in edges{
            b.charge(24,c)?;
            if n==2{continue;}
            let positions=local.map(|v|position(piece.vertices[v]));
            if positions[0]==positions[1]{return Ok(None);}
            b.reserve(256)?;
            families.entry(ordered(positions[0],positions[1])).or_default().push(Boundary{piece:piece_id,face,local,positions});
        }
    }
    Ok(Some(families))
}
// Exact local assembly and the unrefined visible shell belong to the same
// observation family; only independent bare originals can authorize a cross-family seam.
fn source_family(piece:&Piece)->Option<u8>{
    match piece.family{"visible-shared-body"|"visible-measured-region-body"|"retained-measured-body"=>Some(0),
        "measured-bare-counterpart"|"inferred-hidden-patch"=>Some(1),
        "independently-measured-registration-collar"=>Some(2),_=>None}
}
fn cross_source(a:&Piece,z:&Piece)->bool{
    a.family!=z.family&&match (source_family(a),source_family(z)){
        (Some(0),Some(1))|(Some(1),Some(0))=>true,
        (Some(2),Some(_))=>matches!(z.family,"retained-measured-body"|"inferred-hidden-patch"),
        (Some(_),Some(2))=>matches!(a.family,"retained-measured-body"|"inferred-hidden-patch"),
        _=>false,
    }
}
fn seam_contacts(pieces:&[Piece],families:&BTreeMap<[Position;2],Vec<Boundary>>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<[Boundary;2]>>>{
    let mut pairs=Vec::new();
    for rows in families.values(){
        b.charge(u64::try_from(rows.len())?.checked_mul(16).and_then(|v|v.checked_add(32)).ok_or("E_LIMIT: measured seam owner enumeration")?,c)?;
        let families=rows.iter().fold(0u8,|mask,row|mask|source_family(&pieces[row.piece]).map_or(0,|v|1<<v));
        let cross=families.count_ones()>1;
        if !cross{continue;}
        let [a,z]=rows.as_slice()else{return Ok(None);};
        if !cross_source(&pieces[a.piece],&pieces[z.piece])||a.positions!=[z.positions[1],z.positions[0]]{return Ok(None);}
        if !same_original_vertex(&pieces[a.piece],a.local[0],&pieces[z.piece],z.local[1],b,c)?
            ||!same_original_vertex(&pieces[a.piece],a.local[1],&pieces[z.piece],z.local[0],b,c)?{
            continue;
        }
        if pairs.len()>=maximum{return Err("E_LIMIT: actual measured Character seam edge count".into());}
        b.reserve(256)?;
        pairs.push([*a,*z]);
    }
    Ok(Some(pairs))
}

#[derive(Clone,Copy,PartialEq,Eq,PartialOrd,Ord)]
struct EdgeId(usize,usize,[usize;2]);
impl Boundary{
    fn id(self)->EdgeId{EdgeId(self.piece,self.face,self.local)}
}
struct Chain{parent:Boundary,edges:Vec<Boundary>}
fn subdivision_chains(pieces:&[Piece],families:&BTreeMap<[Position;2],Vec<Boundary>>,pairs:&[[Boundary;2]],
    check_limit:usize,edge_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Chain>>>{
    let mut result=Vec::new();
    if check_limit==0{return Ok(Some(result));}
    let mut used=BTreeSet::new();
    for row in pairs{for edge in row{
        b.reserve(128)?;used.insert(edge.id());
    }}
    let mut checks=0usize;let mut uses=pairs.len();
    let boundary=||families.values().flatten().copied();
    for parent in boundary(){
        let piece=&pieces[parent.piece];
        if used.contains(&parent.id())||piece.rational_refinement.is_some()||
            source_family(piece).is_none(){continue;}
        let [a,z]=parent.local.map(|i|piece.vertices[i]);
        let Some(axis)=(0..3).find(|&k|a[k]!=z[k])else{continue;};
        let lower=a[axis].min(z[axis]);let upper=a[axis].max(z[axis]);
        let (chain,examined)=b.with_live_scope(|b|->Result<_>{
            let mut candidates=BTreeMap::<Position,Boundary>::new();
            for child in boundary(){
                b.charge(16,c)?;
                let peer=&pieces[child.piece];
                if !cross_source(piece,peer)||peer.rational_refinement.is_some()||used.contains(&child.id()){continue;}
                let [u,v]=child.local.map(|j|peer.vertices[j]);
                if u[axis]<lower||u[axis]>upper||v[axis]<lower||v[axis]>upper||
                    (0..3).any(|k|u[k]<a[k].min(z[k])||u[k]>a[k].max(z[k])||v[k]<a[k].min(z[k])||v[k]>a[k].max(z[k]))||
                    !(a[axis]<z[axis]&&u[axis]>v[axis]||a[axis]>z[axis]&&u[axis]<v[axis]){
                    continue;
                }
                checks=checks.checked_add(1).filter(|n|*n<=check_limit)
                    .ok_or("E_LIMIT: actual independent Character seam subdivision comparisons")?;
                if crate::native_geometry::common_line_axis([a,z,u,v],[[0.;3];4],b,c)?.is_none(){continue;}
                b.reserve(192)?;
                if candidates.insert(child.positions[0],child).is_some(){
                    // A truly ambiguous exact branch cannot be chosen by
                    // iteration order or presentation error.
                    return Ok((None,checks));
                }
            }
            let mut at=parent.positions[1];let stop=parent.positions[0];
            let mut chain=Vec::new();
            while at!=stop{
                b.charge(48,c)?;
                let Some(next)=candidates.remove(&at)else{return Ok((Some(Vec::new()),checks));};
                b.reserve(160)?;chain.push(next);at=next.positions[1];
                if chain.len()>edge_limit{return Err("E_LIMIT: exact measured Character subdivision chain".into());}
            }
            if chain.len()>1&&!candidates.is_empty(){
                // In addition to a route, another measured edge occupies
                // some of that same seam. Do not lose that original.
                return Ok((None,checks));
            }
            Ok((Some(chain),checks))
        })?;
        checks=examined;
        let Some(chain)=chain else{return Ok(None);};
        if chain.len()<2{continue;}
        uses=uses.checked_add(chain.len()).filter(|n|*n<=edge_limit).ok_or("E_LIMIT: actual Character seam segments")?;
        b.reserve(u64::try_from(chain.len())?.checked_mul(384).and_then(|n|n.checked_add(256))
            .ok_or("E_LIMIT: retained measured Character seam chains")?)?;
        used.insert(parent.id());
        for edge in &chain{used.insert(edge.id());}
        result.push(Chain{parent,edges:chain});
    }
    Ok(Some(result))
}

fn partition_face(original:[usize;3],cuts:&BTreeMap<[usize;2],Vec<usize>>,vertices:&[Point],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Vec<[usize;3]>>>{
    let mut children=vec![original];
    for k in 0..3{
        let [start,end]=[original[k],original[(k+1)%3]];
        let Some(points)=cuts.get(&[start,end])else{continue;};
        let mut from=start;
        for &mid in points{
            b.charge(u64::try_from(children.len())?.checked_mul(48).ok_or("E_LIMIT: exact body seam facet incidence")?,c)?;
            let (i,e)=children.iter().enumerate().find_map(|(i,face)|
                (0..3).find(|&e|face[e]==from&&face[(e+1)%3]==end).map(|e|(i,e)))
                .ok_or("E_INTEGRITY: exact Character seam split must retain the actual original oriented edge")?;
            let other=children[i][(e+2)%3];
            children[i]=[from,mid,other];
            b.reserve(192)?;children.push([mid,end,other]);from=mid;
        }
    }
    if children.len()>1{
        b.reserve(u64::try_from(children.len())?.checked_mul(96).ok_or("E_LIMIT: exact Character seam source face partition")?)?;
        let parts=children.iter().map(|tri|tri.map(|i|vertices[i])).collect::<Vec<_>>();
        if !crate::native_geometry::exact_planar_partition(original.map(|i|vertices[i]),&parts,b,c)?{return Ok(None);}
    }
    Ok(Some(children))
}

struct Union {parent:Vec<usize>,depth:Vec<u8>}
impl Union{
    fn with_len(n:usize)->Self{Self{parent:(0..n).collect(),depth:vec![0;n]}}
    fn root(&self,mut i:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        while i!=self.parent[i]{b.charge(6,c)?;i=self.parent[i];}Ok(i)
    }
    fn join(&mut self,a:usize,z:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let mut a=self.root(a,b,c)?;let mut z=self.root(z,b,c)?;
        if a==z{return Ok(());}
        if self.depth[a]<self.depth[z]{std::mem::swap(&mut a,&mut z);}
        self.parent[z]=a;if self.depth[a]==self.depth[z]{self.depth[a]+=1;}
        Ok(())
    }
}

// Use actual native vertex incidence, not the source object partition. The
// independently checked manifold links exclude a vertex-only self-touch.
fn topology_components(vertex_count:usize,triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Union>{
    b.reserve(u64::try_from(vertex_count)?.checked_mul(16).ok_or("E_LIMIT: body component connectivity")?)?;
    let mut groups=Union::with_len(vertex_count);
    for &[a,z,q] in triangles{
        b.charge(24,c)?;
        groups.join(a,z,b,c)?;groups.join(a,q,b,c)?;
    }
    Ok(groups)
}

pub(super) fn verify_topology(triangles:&[[usize;3]],vertices:&[Point],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<[usize;2]>>>{
    let mut edges=BTreeMap::<[usize;2],([usize;2],bool)>::new();
    let mut links=BTreeMap::<usize,Vec<[usize;2]>>::new();
    for ids in triangles{
        if ids[0]==ids[1]||ids[0]==ids[2]||ids[1]==ids[2]{return Ok(None);}
        let mut nondegenerate=false;
        for axis in 0..3{
            let coords=ids.map(|i|[vertices[i][(axis+1)%3],vertices[i][(axis+2)%3]]);
            if orientation_2d(coords,b,c)?!=Ordering::Equal{nondegenerate=true;break;}
        }
        if !nondegenerate{return Ok(None);}
        for i in 0..3{
            b.charge(32,c)?;b.reserve(256)?;
            let a=ids[i];let z=ids[(i+1)%3];let u=ids[(i+2)%3];
            if let Some((direction,paired))=edges.get_mut(&ordered(a,z)){
                if *paired||*direction!=[z,a]{return Ok(None);}
                *paired=true;
            }else{edges.insert(ordered(a,z),([a,z],false));}
            links.entry(a).or_default().push([z,u]);
        }
    }
    // A manifold surface link is a single simple path (boundary) or cycle.
    for link in links.into_values(){
        let mut graph=BTreeMap::<usize,BTreeSet<usize>>::new();
        for [a,z] in link{
            b.charge(32,c)?;b.reserve(256)?;
            if !graph.entry(a).or_default().insert(z)||!graph.entry(z).or_default().insert(a){return Ok(None);}
        }
        let mut endpoints=0usize;
        for neighbors in graph.values(){
            b.charge(16,c)?;
            if neighbors.len()==1{endpoints+=1;}else if neighbors.len()!=2{return Ok(None);}
        }
        if endpoints!=0&&endpoints!=2{return Ok(None);}
        let Some((&seed,_))=graph.first_key_value()else{return Ok(None);};
        let mut reached=BTreeSet::new();let mut queue=vec![seed];
        while let Some(node)=queue.pop(){
            b.charge(16,c)?;b.reserve(96)?;
            if !reached.insert(node){continue;}
            queue.extend(graph[&node].iter().filter(|v|!reached.contains(*v)).copied());
        }
        if reached.len()!=graph.len(){return Ok(None);}
    }
    let mut boundaries=Vec::new();
    for (direction,paired) in edges.into_values(){if !paired{boundaries.push(direction);}}
    Ok(Some(boundaries))
}

pub(super) fn assemble(pieces:&[Piece],frame:&Value,membership:&Value,scope:&Value,maximum_components:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let result=b.with_live_scope(|b|->Result<Value>{
        // Inferred composition has its own output authority and must never
        // enter the measured-body route merely because the same exact
        // geometric seam algorithm can be reused.
        let inferred=pieces.iter().any(|p|p.family=="inferred-hidden-patch");
        let collar=pieces.iter().position(|p|p.family=="independently-measured-registration-collar");
        if collar.is_some()&&!inferred||inferred&&(
            pieces.iter().filter(|p|p.family=="independently-measured-registration-collar").count()>1||
            pieces.iter().any(|p|!matches!(p.family,"retained-measured-body"|"inferred-hidden-patch"|"independently-measured-registration-collar"))||
            !pieces.iter().any(|p|p.family=="retained-measured-body")){
            return Err("E_BINDING: separate measured and inferred surface assembly authorities".into());
        }
        let edge_limit=size(&scope["maximumSeamEdges"])?;
        let pair_limit=size(&scope["maximumVerificationPairs"])?;
        if edge_limit>262144||pair_limit>16777216{return Err("E_LIMIT: exact independent Character seam grants".into());}
        let split_limit=scope.get("maximumBoundaryRefinementPairs").map(size).transpose()?.unwrap_or(0);
        if split_limit>16_777_216{return Err("E_LIMIT: independent Character seam subdivision grant".into());}
        let Some(boundary)=boundaries(pieces,b,c)?else{
            return Ok(unresolved("unresolved-ambiguous-directed-measured-body-seams"));
        };
        let Some(pairs)=seam_contacts(pieces,&boundary,edge_limit,b,c)?else{
            return Ok(unresolved("unresolved-ambiguous-directed-measured-body-seams"));
        };
        let Some(chains)=subdivision_chains(pieces,&boundary,&pairs,split_limit,edge_limit,b,c)?else{
            return Ok(unresolved("unresolved-ambiguous-exact-measured-seam-subdivision"));
        };
        if pairs.is_empty()&&chains.is_empty(){return Ok(unresolved("unresolved-no-exact-measured-body-seam"));}
        if inferred{
            // A supported inference patch must attach its ENTIRE observed
            // boundary, not just a coincident edge. Unattached geometry is
            // still an independent candidate, never a body completion.
            let mut covered=BTreeSet::new();
            for pair in &pairs{for edge in pair{b.charge(16,c)?;b.reserve(128)?;covered.insert(edge.id());}}
            for chain in &chains{
                b.charge(16,c)?;b.reserve(128)?;covered.insert(chain.parent.id());
                for edge in &chain.edges{b.charge(16,c)?;b.reserve(128)?;covered.insert(edge.id());}
            }
            let mut required=0usize;
            for edge in boundary.values().flatten(){
                b.charge(16,c)?;
                if pieces[edge.piece].family=="inferred-hidden-patch"{
                    required+=1;
                    if !covered.contains(&edge.id()){
                        return Ok(unresolved("unresolved-inferred-patch-has-unattached-original-boundary"));
                    }
                }
            }
            if required==0{return Ok(unresolved("unresolved-inferred-patch-without-observed-attachment-boundary"));}
            // The common refinement operates on a roster, not just the
            // first inferred chart. Each connected region of each original
            // inference must have its own measured attachment; another
            // patch's verified seam never grants authority to a closed island.
            let every_component_anchored=b.with_live_scope(|b|->Result<bool>{
                let mut incidence=BTreeMap::<usize,Vec<usize>>::new();
                for edge in boundary.values().flatten(){
                    b.charge(16,c)?;
                    if pieces[edge.piece].family=="inferred-hidden-patch"{
                        b.reserve(64)?;
                        incidence.entry(edge.piece).or_default().push(edge.local[0]);
                    }
                }
                for (i,hidden) in pieces.iter().enumerate(){
                    if hidden.family!="inferred-hidden-patch"{continue;}
                    let Some(anchors)=incidence.get(&i)else{return Ok(false);};
                    if !b.with_live_scope(|b|->Result<bool>{
                        let groups=topology_components(hidden.vertices.len(),&hidden.faces,b,c)?;
                        let mut supplied=BTreeSet::new();
                        for &v in anchors{
                            b.charge(12,c)?;b.reserve(96)?;
                            supplied.insert(groups.root(v,b,c)?);
                        }
                        for face in &hidden.faces{
                            b.charge(12,c)?;
                            if !supplied.contains(&groups.root(face[0],b,c)?){return Ok(false);}
                        }
                        Ok(true)
                    })?{return Ok(false);}
                }
                Ok(true)
            })?;
            if !every_component_anchored{return Ok(unresolved("unresolved-inferred-island-without-measured-seam"));}
            if let Some(i)=collar{
                // Every measured strip component has to bridge the two
                // distinct sources. A dangling strip or island is not fill.
                let supported=b.with_live_scope(|b|->Result<bool>{
                    let source=&pieces[i];
                    let groups=topology_components(source.vertices.len(),&source.faces,b,c)?;
                    let mut joined=BTreeMap::<usize,u8>::new();
                    let mut apply=|a:Boundary,z:Boundary,b:&mut Budget|->Result<()>{
                        let (edge,other)=if a.piece==i{(a,z)}else if z.piece==i{(z,a)}else{return Ok(());};
                        let bit=match pieces[other.piece].family{
                            "retained-measured-body"=>1,"inferred-hidden-patch"=>2,
                            _=>return Err("E_INTEGRITY: exact measured collar join escaped enrolled sources".into()),
                        };
                        let root=groups.root(edge.local[0],b,c)?;
                        b.charge(32,c)?;b.reserve(96)?;
                        *joined.entry(root).or_default()|=bit;
                        Ok(())
                    };
                    for &[a,z] in &pairs{apply(a,z,b)?;}
                    for chain in &chains{for &edge in &chain.edges{apply(chain.parent,edge,b)?;}}
                    for bound in boundary.values().flatten().filter(|bound|bound.piece==i){
                        b.charge(16,c)?;
                        if !covered.contains(&bound.id()){return Ok(false);}
                    }
                    for face in &source.faces{
                        b.charge(16,c)?;
                        if joined.get(&groups.root(face[0],b,c)?)!=Some(&3){return Ok(false);}
                    }
                    Ok(true)
                })?;
                if !supported{return Ok(unresolved("unresolved-registered-collar-does-not-exactly-bridge-both-original-boundaries"));}
            }
        }
        let mut offsets=Vec::new();let mut vertices_count=0usize;let mut face_count=0usize;
        for piece in pieces{
            b.charge(16,c)?;b.reserve(48)?;offsets.push(vertices_count);
            vertices_count=vertices_count.checked_add(piece.vertices.len()).ok_or("E_LIMIT: assembled source vertices")?;
            face_count=face_count.checked_add(piece.faces.len()).ok_or("E_LIMIT: assembled source faces")?;
        }
        let storage=u64::try_from(vertices_count)?.checked_mul(512)
            .and_then(|v|v.checked_add(u64::try_from(face_count).ok()?.checked_mul(1024)?))
            .ok_or("E_LIMIT: simultaneous assembled surface, incidence and original lineage")?;
        b.reserve(storage)?;
        let mut union=Union::with_len(vertices_count);
        let mut components=Union::with_len(pieces.len());
        let index=|piece:usize,vertex:usize|offsets[piece]+vertex;
        let mut seam_faces=Vec::new();
        for [a,z] in &pairs{
            b.charge(32,c)?;b.reserve(960)?;
            components.join(a.piece,z.piece,b,c)?;
            for k in 0..2{
                let u=index(a.piece,a.local[k]);let v=index(z.piece,z.local[1-k]);
                union.join(u,v,b,c)?;
            }
            seam_faces.push(json!({"first":source_receipt(pieces,Ref{domain:a.piece,face:a.face}),
                "second":source_receipt(pieces,Ref{domain:z.piece,face:z.face}),
                "sourceEndpoints":[pieces[a.piece].vertices[a.local[0]],pieces[a.piece].vertices[a.local[1]]]}));
        }
        // A whole reversed chain must cover the original edge. Join
        // only exact input endpoints; intermediate coordinates remain
        // actual vertices of the finer source, not projected inventions.
        for chain in &chains{
            let parent=chain.parent;let first=chain.edges[0];let last=chain.edges[chain.edges.len()-1];
            for edge in &chain.edges{components.join(parent.piece,edge.piece,b,c)?;}
            union.join(index(parent.piece,parent.local[1]),index(first.piece,first.local[0]),b,c)?;
            union.join(index(parent.piece,parent.local[0]),index(last.piece,last.local[1]),b,c)?;
            for rows in chain.edges.windows(2){
                let [a,z]=[rows[0],rows[1]];
                union.join(index(a.piece,a.local[1]),index(z.piece,z.local[0]),b,c)?;
            }
        }
        let mut remap=BTreeMap::<usize,usize>::new();let mut vertices=Vec::new();let mut origins=Vec::<Vec<Value>>::new();
        let mut rational_sources=Vec::<Option<(usize,usize)>>::new();
        // An actual multi-chart junction is admissible when its complete link
        // is a manifold. It cannot, however, identify two different vertices
        // inside any single measured source piece.
        let mut local_owners=BTreeSet::<(usize,usize)>::new();
        let mut triangles=Vec::new();let mut face_refs=Vec::new();let mut face_refined=Vec::new();let mut domains=BTreeMap::<usize,Vec<usize>>::new();
        let mut source_ids=Vec::new();
        for (piece_id,piece) in pieces.iter().enumerate(){
            let mut ids=Vec::new();
            for (i,&point) in piece.vertices.iter().enumerate(){
                b.charge(32,c)?;
                let k=union.root(index(piece_id,i),b,c)?;
                if !local_owners.insert((k,piece_id)){
                    return Ok(unresolved("unresolved-measured-seam-aliases-two-indices-in-one-source"));
                }
                let id=*remap.entry(k).or_insert_with(||{
                    let id=vertices.len();vertices.push(point);origins.push(Vec::new());rational_sources.push(None);id
                });
                if piece.rational_refinement.is_some()&&rational_sources[id].is_none(){rational_sources[id]=Some((piece_id,i));}
                if vertices[id]!=point{return Err("E_INTEGRITY: proposed seam moves measured Character geometry".into());}
                let mut origin=json!({"sourceKind":piece.family,"sourcePatchIndex":piece.source_object_index,
                    "sourceRegionSeed":piece.region,"sourceVertex":piece.vertex_source[i]});
                if let Some((denominator,weighted))=&piece.measured_vertex_authority{
                    origin["sourceVertexIsLocalAssemblyIndex"]=json!(true);
                    origin["originalWeightedVertexKeys"]=weighted[i].clone();
                    origin["originalWeightedVertexDenominator"]=json!(denominator);
                }
                origins[id].push(origin);
                ids.push(id);
            }
            source_ids.push(ids);
        }
        let mut splits=BTreeMap::<(usize,usize),BTreeMap<[usize;2],Vec<usize>>>::new();
        let mut chain_evidence=Vec::new();
        for chain in &chains{
            let parent=chain.parent;
            let ids=&source_ids[parent.piece];
            let key=parent.local.map(|j|ids[j]);
            let mut cuts=Vec::new();let mut finer=Vec::new();
            for (i,edge) in chain.edges.iter().rev().enumerate(){
                b.charge(64,c)?;b.reserve(1280)?;
                if i+1<chain.edges.len(){cuts.push(source_ids[edge.piece][edge.local[0]]);}
                finer.push(source_receipt(pieces,Ref{domain:edge.piece,face:edge.face}));
            }
            if splits.entry((parent.piece,parent.face)).or_default().insert(key,cuts).is_some(){
                return Err("E_INTEGRITY: more than one refined authority for an original Character edge".into());
            }
            let mut receipt=json!({"parent":source_receipt(pieces,Ref{domain:parent.piece,face:parent.face}),
                "sourceEndpoints":key.map(|j|vertices[j]),"onlyOppositeOriginalVerticesInserted":true});
            receipt[if inferred{"reversedSourceSubedges"}else{"reversedMeasuredSubedges"}]=json!(finer);
            chain_evidence.push(receipt);
        }
        for (piece_id,piece) in pieces.iter().enumerate(){
            let domain=components.root(piece_id,b,c)?;
            if !inferred&&domains.len()>=maximum_components&&!domains.contains_key(&domain){
                return Err("E_LIMIT: actual independently assembled body component count".into());
            }
            let ids=&source_ids[piece_id];
            for (i,tri) in piece.faces.iter().enumerate(){
                b.charge(24,c)?;
                let original=tri.map(|v|ids[v]);
                let children=if let Some(cuts)=splits.get(&(piece_id,i)){
                    let Some(parts)=partition_face(original,cuts,&vertices,b,c)?else{
                        return Ok(unresolved("unresolved-measured-seam-does-not-partition-original-body-face"));
                    };
                    parts
                }else{vec![original]};
                let refined=children.len()!=1;
                for child in children{
                    b.reserve(256)?;
                    if !inferred{domains.entry(domain).or_default().push(triangles.len());}
                    triangles.push(child);face_refs.push(Ref{domain:piece_id,face:i});face_refined.push(refined);
                }
            }
        }
        let Some(boundary)=verify_topology(&triangles,&vertices,b,c)?else{
            return Ok(unresolved("unresolved-exact-body-seam-would-break-surface-topology"));
        };
        if inferred{
            // A single retained object or independently completed chart may
            // contain multiple regions. Reopen each actual welded shell and
            // apply closure/orientation to it separately below.
            let groups=topology_components(vertices.len(),&triangles,b,c)?;
            for (i,face) in triangles.iter().enumerate(){
                b.charge(16,c)?;
                let domain=groups.root(face[0],b,c)?;
                if domains.len()>=maximum_components&&!domains.contains_key(&domain){
                    return Err("E_LIMIT: actual independently assembled body component count".into());
                }
                domains.entry(domain).or_default().push(i);
            }
        }
        let tree=Bvh::build(triangles.len(),4,|i|Ok(triangles[i].map(|v|vertices[v])),b,c)?;
        let (tested,conflicts)=tree.surface_intersections(&triangles,pair_limit,1,b,c)?;
        let resident=tree.resident_bytes();drop(tree);b.release(resident);
        if let Some([a,z])=conflicts.first().copied(){
            let mut result=unresolved("unresolved-measured-body-seam-has-actual-post-stitch-intersection");
            result["firstConflict"]=json!({"first":source_receipt(pieces,face_refs[a]),"second":source_receipt(pieces,face_refs[z])});
            return Ok(result);
        }
        let contains_rational=rational_sources.iter().any(Option::is_some);
        let mut directed_pairs=0;
        if contains_rational{
            let mut remaining=pair_limit.checked_sub(tested).ok_or("E_INVARIANT: body seam native pair accounting")?;
            let allowed=remaining;
            let proven=b.with_live_scope(|b|{
                b.reserve(u64::try_from(vertices.len())?.checked_mul(96).ok_or("E_LIMIT: directed assembled Character vertex trace")?)?;
                let mut bounds=Vec::new();bounds.try_reserve_exact(vertices.len())?;
                for (point,source) in vertices.iter().zip(&rational_sources){
                    b.charge(48,c)?;
                    let row=if let Some((p,i))=*source{
                        pieces[p].rational_refinement.as_ref().ok_or("E_INVARIANT: actual exact assembled source chart")?.bounds[i]
                    }else{point.map(Range::exact)};
                    bounds.push(row);
                }
                crate::owned_mechanics::verify_directed_shell_cell(&bounds,&triangles,allowed,&mut remaining,b,c)
            })?;
            directed_pairs=allowed-remaining;
            if !proven{return Ok(unresolved("unresolved-assembled-exact-rational-surface-has-no-directed-shell-proof"));}
        }
        let mut vertex_domain=BTreeMap::<usize,usize>::new();
        for (&domain,faces) in &domains{for &face in faces{
            b.charge(24,c)?;
            for id in triangles[face]{
                if vertex_domain.insert(id,domain).is_some_and(|d|d!=domain){
                    return Err("E_INTEGRITY: exact seam correction has different component ownership for one native vertex".into());
                }
            }
        }}
        let mut retained_boundaries=BTreeMap::<usize,Vec<[usize;2]>>::new();
        for edge in boundary{
            b.charge(12,c)?;
            retained_boundaries.entry(vertex_domain[&edge[0]]).or_default().push(edge);
        }
        let mut output=Vec::new();let mut source_maps=Vec::new();
        for (domain,faces) in domains{
            let mut vertex_local=BTreeMap::new();let mut local_points=Vec::new();let mut local_origins=Vec::new();
            let mut local_authority=Vec::new();let mut local_tris=Vec::new();let mut sources=Vec::new();
            for face in faces{
                b.charge(32,c)?;
                local_tris.push(triangles[face].map(|v|*vertex_local.entry(v).or_insert_with(||{
                    let n=local_points.len();local_points.push(vertices[v]);local_origins.push(std::mem::take(&mut origins[v]));
                    local_authority.push(rational_sources[v]);n
                })));
                let reference=face_refs[face];
                let mut receipt=source_receipt(pieces,reference);
                if face_refined[face]{receipt["originalFaceExactlySubdivided"]=json!(true);}
                if inferred{
                    let piece=&pieces[reference.domain];
                    let source_indices=piece.faces[reference.face];
                    let source=source_indices.map(|v|piece.vertices[v]);
                    let mut weights=[[[0.,0.];3];3];
                    for (i,&id) in triangles[face].iter().enumerate(){
                        let located=source_corner_weights(vertices[id],source,b,c)?
                            .ok_or("E_INTEGRITY: independently reopened attached corner left its original oriented face")?;
                        if !face_refined[face]&&located[i]!=[1.,1.]{
                            return Err("E_INVARIANT: attached unsplit source corner order changed".into());
                        }
                        if piece.rational_refinement.is_some()&&face_refined[face]{
                            return Err("E_INVARIANT: rational source face subdivision lacks a retained exact affine proof".into());
                        }
                        weights[i]=located;
                    }
                    b.reserve(2304)?;
                    receipt["originalFaceCornerCorrespondence"]=json!({"sourceVertexIndices":source_indices,
                        "cornerBarycentricBounds":weights,
                        "state":if face_refined[face]{"exact-planar-child"}else{"exact-original-corner-order"}});
                }
                sources.push(receipt);
            }
            let empty=Vec::new();
            let edges=retained_boundaries.get(&domain).unwrap_or(&empty);
            let name=if inferred{format!("body-inferred-seam-root-{domain}")}else{format!("body-seam-root-{domain}")};
            if inferred&&edges.is_empty(){
                // A topologically closed result must also retain outward
                // oriented actual geometry. Closure does not establish
                // that the unknown anatomy is a measured original.
                let topology=crate::owned_surface_edit::inspect_closed_topology(&local_tris,b,c)?;
                if topology[0]!=1||topology[1]!=0{
                    return Ok(unresolved("unresolved-inferred-body-closed-component-topology"));
                }
                b.reserve(u64::try_from(local_tris.len())?.checked_mul(96).ok_or("E_LIMIT: inferred closed component faces")?)?;
                let shell=local_tris.iter().map(|f|f.map(|v|local_points[v])).collect::<Vec<_>>();
                if crate::native_geometry::shell_orientation(&shell,b,c)?!=Ordering::Greater{
                    return Ok(unresolved("unresolved-inferred-body-closed-component-orientation"));
                }
            }
            let refinement=if local_authority.iter().any(Option::is_some){
                let mut exact=Vec::new();let mut maximum_error=0f64;
                for (displayed,source) in local_points.iter().zip(local_authority){
                    let wire=if let Some((p,i))=source{
                        let authority=pieces[p].rational_refinement.as_ref().ok_or("E_INVARIANT: retained stitched exact rational source chart")?;
                        let mut error=Range::exact(0.);
                        for (k,bound) in authority.bounds[i].iter().enumerate(){
                            if bound.defined&&bound.low==displayed[k]&&bound.high==displayed[k]{continue;}
                            let delta=bound.sub(Range::exact(displayed[k]));
                            if !delta.defined{return Err("E_INVARIANT: invalid stitched exact rational presentation".into());}
                            error=error.add(Range::exact(delta.low.abs().max(delta.high.abs())));
                        }
                        if !error.defined||error.high>authority.maximum_error{return Err("E_INTEGRITY: stitched rational presentation exceeds its measured source grant".into());}
                        maximum_error=maximum_error.max(error.high);
                        authority.vertices[i].wire(b,c)?
                    }else{
                        RationalVertex::from_binary64(*displayed,b,c)?.wire(b,c)?
                    };
                    exact.push(wire);
                }
                Some(json!({"schema":"asterion.character-exact-rational-chart-refinement/1","exactVertices":exact,
                    "maximumPortableProjectionErrorMetres":maximum_error,"completeDirectedShellProof":true}))
            }else{None};
            let mut component=json!({"id":name,"vertices":local_points,"triangles":local_tris});
            if let Some(refinement)=refinement{component["sourceAuthority"]=json!({"rationalRefinement":refinement});}
            output.push(component);
            source_maps.push(json!({"component":name,
                "faceSources":sources,"vertexSources":local_origins,
                "nativeOpenBoundaryEdges":edges.iter().map(|edge|edge.map(|v|vertex_local[&v])).collect::<Vec<_>>()}));
        }
        let mut result=json!({"schema":if inferred{"asterion.character-exact-inferred-body-attachment/1"}else{"asterion.character-measured-exact-body-seam-assembly/1"},
            "state":if inferred{"independently-checked-inferred-patch-attached-to-retained-body"}else{"independently-checked-exact-from-measured-body-seams"},
            "nativeBody":{"schema":if inferred{"asterion.character-inferred-composite-body-mesh/1"}else{"asterion.character-independent-observed-body-mesh/1"},
                "characterForm":membership["characterForm"],"frame":frame,"units":"m","space":"world","deformation":"final",
                "registeredPoseSha256":membership["registeredPoseSha256"],"bareConfigurationSha256":membership["bareConfigurationSha256"],
                "materials":[],"components":output},
             "sourceMaps":source_maps,"independentlyPartitionedSeamChains":chain_evidence,
            "actualPostStitchTrianglePairsTested":tested,
            "hasExactRationalSourceGeometry":contains_rational,"actualDirectedRationalPairChecks":directed_pairs,"sourceObservationsRetained":true,
            "sourceGeometryMoved":false,"newBoundaryCaps":false,"unobservedAnatomyInferred":inferred,"newMaterialOrRigBinding":false,
            "canonicalMutation":false,"empiricalAcceptance":"pending"});
        result[if collar.is_some(){"registeredMeasuredCollarInterfacePairs"}else if inferred{"measuredToInferredSeamEdgePairs"}else{"measuredSeamEdgePairs"}]=json!(seam_faces);
        if inferred{
            result["allInferredPatchBoundaryEdgesAttached"]=json!(true);
            result["wholeBodyCoverageCertified"]=json!(false);
            result["allComponentsTopologicallyClosed"]=json!(result["sourceMaps"].as_array().is_some_and(|maps|
                maps.iter().all(|m|m["nativeOpenBoundaryEdges"].as_array().is_some_and(Vec::is_empty))));
        }
        Ok(result)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn patch(family:&'static str,region:usize,points:[Point;3])->Piece{
        Piece{family,region,source_object_index:region,vertices:points.into(),faces:vec![[0,1,2]],
            vertex_source:vec![0,1,2],face_source:vec![region],bare_patch_incidence:None,partial_face_incidence:None,measured_vertex_authority:None,rational_refinement:None,
            closed_measured_topology:None}
    }
    fn check(pieces:&[Piece])->Value{
        assemble(pieces,&json!("world"),&json!({"characterForm":"example"}),&json!({"maximumSeamEdges":16,"maximumVerificationPairs":64}),
            8,&mut Budget::new(1<<26,1<<25),&AtomicBool::new(false)).unwrap()
    }
    #[test]
    fn one_inference_chart_can_close_two_measured_components_without_admitting_a_detached_island(){
        let a=[0.,0.,0.];let z=[1.,0.,0.];let q=[0.,1.,0.];let v=[0.,0.,1.];
        let shift=|[x,y,z]:Point,d:f64|[x+d,y,z];
        let mut measured=patch("retained-measured-body",0,[a,z,q]);
        measured.vertices.extend([v,shift(a,4.),shift(z,4.),shift(q,4.),shift(v,4.)]);
        measured.vertex_source=(0..8).collect();
        measured.faces=vec![[0,2,1],[0,1,3],[0,3,2],[4,6,5],[4,5,7],[4,7,6]];
        measured.face_source=(0..6).collect();
        let mut hidden=patch("inferred-hidden-patch",1,[z,q,v]);
        hidden.vertices.extend([shift(z,4.),shift(q,4.),shift(v,4.)]);
        hidden.vertex_source=(0..6).collect();
        hidden.faces.push([3,4,5]);hidden.face_source.push(2);
        let mut pieces=[measured,hidden];
        let observed=check(&pieces);
        assert_eq!(observed["state"],"independently-checked-inferred-patch-attached-to-retained-body");
        assert_eq!(observed["nativeBody"]["components"].as_array().unwrap().len(),2);
        assert_eq!(observed["allComponentsTopologicallyClosed"],true);
        for map in observed["sourceMaps"].as_array().unwrap(){
            let rows=map["faceSources"].as_array().unwrap();
            assert_eq!(rows.iter().filter(|v|v["sourceKind"]=="inferred-hidden-patch").count(),1);
            assert_eq!(rows.iter().filter(|v|v["sourceKind"]=="retained-measured-body").count(),3);
        }
        let hidden=&mut pieces[1];
        hidden.vertices.extend([shift(a,8.),shift(z,8.),shift(q,8.),shift(v,8.)]);
        hidden.faces.extend([[6,8,7],[6,7,9],[6,9,8],[7,8,9]]);
        hidden.vertex_source.extend(6..10);hidden.face_source.extend(3..7);
        let refused=check(&pieces);
        assert_eq!(refused["state"],"unresolved-inferred-island-without-measured-seam");
        assert!(refused["nativeBody"].is_null());
    }

    #[test]
    fn exact_reversed_measured_edge_stitches_native_topology_and_both_source_vertex_lineages(){
        let a=[0.,0.,1.];let z=[1.,0.,1.];
        let output=check(&[patch("visible-shared-body",4,[a,z,[0.,1.,1.]]),
            patch("measured-bare-counterpart",9,[z,a,[1.,-1.,1.25]])]);
        assert_eq!(output["state"],"independently-checked-exact-from-measured-body-seams");
        assert_eq!(output["nativeBody"]["components"][0]["triangles"],json!([[0,1,2],[1,0,3]]));
        assert_eq!(output["sourceMaps"][0]["vertexSources"][0].as_array().unwrap().len(),2);
        assert_eq!(output["sourceMaps"][0]["nativeOpenBoundaryEdges"].as_array().unwrap().len(),4);
        assert_eq!(output["measuredSeamEdgePairs"][0]["first"]["sourceFace"],4);
        assert_eq!(output["measuredSeamEdgePairs"][0]["second"]["sourceFace"],9);
        assert_eq!(output["sourceGeometryMoved"],false);
    }
    #[test]
    fn exact_cross_region_subdivision_uses_the_entire_reverse_measured_edge_chain(){
        let a=[0.,0.,1.];let z=[2.,0.,1.];let midpoint=[1.,0.,1.];let below=[1.,-1.,1.25];
        let coarse=||patch("visible-shared-body",4,[a,z,[0.,1.,1.]]);
        let finer=|moved:[f64;3]|{
            let mut rows=patch("measured-bare-counterpart",9,[z,moved,below]);
            rows.vertices.push(a);rows.vertex_source.push(3);
            rows.faces.push([1,3,2]);rows.face_source.push(10);rows
        };
        let run=|pieces:&[Piece],with_refinement:bool|{
            let mut value=json!({"maximumSeamEdges":16,"maximumVerificationPairs":64});
            if with_refinement{value["maximumBoundaryRefinementPairs"]=json!(64);}
            assemble(pieces,&json!("world"),&json!({"characterForm":"example"}),&value,8,
                &mut Budget::new(1<<26,1<<25),&AtomicBool::new(false)).unwrap()
        };
        assert_eq!(run(&[coarse(),finer(midpoint)],false)["state"],"unresolved-no-exact-measured-body-seam");
        let merged=run(&[coarse(),finer(midpoint)],true);
        assert_eq!(merged["state"],"independently-checked-exact-from-measured-body-seams");
        assert_eq!(merged["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),4);
        assert_eq!(merged["sourceMaps"][0]["nativeOpenBoundaryEdges"].as_array().unwrap().len(),4);
        assert_eq!(merged["sourceMaps"][0]["faceSources"][0]["originalFaceExactlySubdivided"],true);
        assert_eq!(merged["sourceMaps"][0]["faceSources"][1]["sourceFace"],4);
        assert_eq!(merged["independentlyPartitionedSeamChains"][0]["reversedMeasuredSubedges"].as_array().unwrap().len(),2);
        let point_index=merged["nativeBody"]["components"][0]["vertices"].as_array().unwrap()
            .iter().position(|v|v==&json!(midpoint)).unwrap();
        assert_eq!(merged["sourceMaps"][0]["vertexSources"][point_index][0]["sourceKind"],"measured-bare-counterpart");
        assert_eq!(run(&[coarse(),finer([1.,0.015625,1.])],true)["state"],"unresolved-no-exact-measured-body-seam");
        let incomplete=patch("measured-bare-counterpart",9,[z,midpoint,below]);
        assert_eq!(run(&[coarse(),incomplete],true)["state"],"unresolved-no-exact-measured-body-seam");
    }
    fn rational_corner(mut piece:Piece,corner:usize)->Piece{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<25);
        let exact=piece.vertices.iter().enumerate().map(|(i,p)|{
            if i==corner{RationalVertex::read(&json!({"numerators":["1","0","3"],"denominator":"3"}),&mut b,&c).unwrap()}
            else{RationalVertex::from_binary64(*p,&mut b,&c).unwrap()}
        }).collect::<Vec<_>>();
        let mut maximum_error=0f64;
        let bounds=exact.iter().enumerate().map(|(i,p)|{
            let (display,bounds)=p.presentation(&mut b,&c).unwrap();
            piece.vertices[i]=display;
            let mut error=Range::exact(0.);
            for k in 0..3{
                if bounds[k]==[display[k];2]{continue;}
                let delta=Range::interval(bounds[k][0],bounds[k][1]).sub(Range::exact(display[k]));
                error=error.add(Range::exact(delta.low.abs().max(delta.high.abs())));
            }
            maximum_error=maximum_error.max(error.high);
            bounds.map(|[low,high]|Range::interval(low,high))
        }).collect::<Vec<_>>();
        piece.rational_refinement=Some(super::super::RationalChart{vertices:exact,bounds,maximum_error});
        piece
    }

    #[test]
    fn rational_character_seam_keeps_exact_corners_and_rejects_equal_rounded_different_source(){
        let a=[1./3.,0.,1.];let z=[1.,0.,1.];
        let visible=||rational_corner(patch("visible-shared-body",4,[a,z,[0.,1.,1.]]),0);
        let bare=||patch("measured-bare-counterpart",9,[z,a,[1.,-1.,1.25]]);
        let checked=check(&[visible(),rational_corner(bare(),1)]);
        assert_eq!(checked["state"],"independently-checked-exact-from-measured-body-seams");
        assert_eq!(checked["actualDirectedRationalPairChecks"],1);
        let authority=&checked["nativeBody"]["components"][0]["sourceAuthority"]["rationalRefinement"];
        assert_eq!(authority["exactVertices"][0]["numerators"],json!(["1","0","3"]));
        assert_eq!(authority["exactVertices"][0]["denominator"],"3");
        assert!(authority["maximumPortableProjectionErrorMetres"].as_f64().unwrap()>0.);
        let collision=check(&[visible(),bare()]);
        assert_eq!(collision["state"],"unresolved-no-exact-measured-body-seam");
        assert!(collision["nativeBody"].is_null());
    }

    #[test]
    fn four_independent_charts_meet_at_a_complete_observed_manifold_fan(){
        let o=[0.,0.,1.];let e=[1.,0.,1.];let n=[0.,1.,1.];let w=[-1.,0.,1.];let s=[0.,-1.,1.];
        let output=check(&[
            patch("visible-shared-body",0,[o,e,n]),patch("measured-bare-counterpart",1,[o,n,w]),
            patch("visible-shared-body",2,[o,w,s]),patch("measured-bare-counterpart",3,[o,s,e]),
        ]);
        assert_eq!(output["state"],"independently-checked-exact-from-measured-body-seams");
        assert_eq!(output["nativeBody"]["components"][0]["vertices"].as_array().unwrap().len(),5);
        assert_eq!(output["sourceMaps"][0]["vertexSources"][0].as_array().unwrap().len(),4);
        assert_eq!(output["sourceMaps"][0]["nativeOpenBoundaryEdges"].as_array().unwrap().len(),4);
        assert_eq!(output["measuredSeamEdgePairs"].as_array().unwrap().len(),4);
        assert_eq!(output["sourceGeometryMoved"],false);
    }

    #[test]
    fn measured_chart_junction_must_not_alias_two_vertices_from_one_original_piece(){
        let o=[0.,0.,1.];let e=[1.,0.,1.];let n=[0.,1.,1.];let w=[-1.,0.,1.];let s=[0.,-1.,1.];
        let mut visible=patch("visible-shared-body",0,[o,e,n]);
        visible.vertices.extend([o,w,s]);visible.faces.push([3,4,5]);
        visible.vertex_source.extend([3,4,5]);visible.face_source.push(1);
        let output=check(&[visible,patch("measured-bare-counterpart",2,[o,n,w]),
            patch("measured-bare-counterpart",3,[o,s,e])]);
        assert_eq!(output["state"],"unresolved-measured-seam-aliases-two-indices-in-one-source");
        assert!(output["nativeBody"].is_null());
    }

    #[test]
    fn ambiguous_winding_and_inexact_near_seams_do_not_modify_the_source_domains(){
        let a=[0.,0.,1.];let z=[1.,0.,1.];
        let visible=patch("visible-shared-body",4,[a,z,[0.,1.,1.]]);
        let bad=check(&[visible,patch("measured-bare-counterpart",9,[a,z,[1.,-1.,1.]])]);
        assert_eq!(bad["state"],"unresolved-ambiguous-directed-measured-body-seams");
        let near=check(&[patch("visible-shared-body",4,[a,z,[0.,1.,1.]]),
            patch("measured-bare-counterpart",9,[z,[0.,0.,1.+f64::EPSILON],[1.,-1.,1.25]])]);
        assert_eq!(near["state"],"unresolved-no-exact-measured-body-seam");
        assert!(near["nativeBody"].is_null());
    }
    #[test]
    fn nominal_edge_cannot_join_coplanar_overlapping_faces(){
        let a=[0.,0.,1.];let z=[1.,0.,1.];
        let output=check(&[patch("visible-shared-body",4,[a,z,[0.,1.,1.]]),
            patch("measured-bare-counterpart",9,[z,a,[0.,0.5,1.]])]);
        assert_eq!(output["state"],"unresolved-measured-body-seam-has-actual-post-stitch-intersection");
        assert!(output["nativeBody"].is_null());
    }
}
