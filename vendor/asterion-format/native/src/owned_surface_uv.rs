//! Actual intrinsic and conformal chart recovery with bounded cuts and measured
//! distortion. Chart coordinates replace no geometry, skin or source identity.
//! Bad charts are split only while the explicit seam and chart budgets allow.
use super::*;
#[path="owned_surface_uv_intrinsic.rs"]mod intrinsic;
#[path="owned_surface_uv_seams.rs"]mod seams;

struct Chart{vertices:Vec<usize>,faces:Vec<usize>,triangles:Vec<[usize;3]>,uv:Vec<[f64;2]>,boundary:Vec<usize>,iterations:usize,residual:f64,
    stretch:f64,area_ratio:f64,solver:&'static str,internal_seams:Vec<Edge>}
fn dual(mesh:&Mesh,t:&Topology,b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<usize>>>{
    let mut adjacency=vec![Vec::new();mesh.faces.len()];
    for(e,uses)in &t.edges{
        b.charge(32,c)?;
        if uses.len()==2&&!mesh.features.contains_key(e){
            adjacency[uses[0].face].push(uses[1].face);adjacency[uses[1].face].push(uses[0].face);
        }
    }
    Ok(adjacency)
}
fn connected_groups(adjacency:&[Vec<usize>],limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<usize>>>{
    let mut seen=vec![false;adjacency.len()];let mut groups=Vec::new();
    for root in 0..adjacency.len(){if seen[root]{continue;}let mut queue=VecDeque::from([root]);let mut group=Vec::new();
        while let Some(i)=queue.pop_front(){b.charge(4,c)?;if seen[i]{continue;}seen[i]=true;group.push(i);
            if group.len()==limit{break;}for &next in &adjacency[i]{if !seen[next]{queue.push_back(next);}}}
        groups.push(group);
    }Ok(groups)
}
fn connected_cut(adjacency:&[Vec<usize>],group:&[usize],b:&mut Budget,c:&AtomicBool)->Result<(Vec<usize>,Vec<usize>)>{
    let members=group.iter().copied().collect::<BTreeSet<_>>();
    let mut index=BTreeMap::new();let mut order=Vec::new();let mut parents=Vec::<Option<usize>>::new();
    let mut stack=vec![(group[0],None)];
    while let Some((v,parent))=stack.pop(){
        b.charge(64,c)?;
        if index.contains_key(&v){continue;}
        let local=order.len();index.insert(v,local);order.push(v);parents.push(parent);
        for &next in adjacency[v].iter().rev(){
            if members.contains(&next)&&!index.contains_key(&next){stack.push((next,Some(local)));}
        }
    }
    if order.len()!=group.len(){return Err("E_TOPOLOGY: chart split needs one connected physical face region".into());}
    let mut sizes=vec![1usize;order.len()];
    for i in (1..order.len()).rev(){
        b.charge(16,c)?;
        let parent=parents[i].ok_or("E_INVARIANT: actual connected chart cut tree")?;
        sizes[parent]=sizes[parent].checked_add(sizes[i]).ok_or("E_LIMIT: actual chart subregion size")?;
    }
    let cut=(1..order.len()).min_by_key(|&i|sizes[i].abs_diff(order.len()-sizes[i]))
        .ok_or("E_INVARIANT: actual chart split needs two regions")?;
    let end=cut.checked_add(sizes[cut]).ok_or("E_LIMIT: actual connected chart cut range")?;
    let right=order[cut..end].to_vec();order.drain(cut..end);
    // Deleting one tree edge gives two connected pieces. DFS visit order
    // makes the detached subtree contiguous even with non-tree dual edges.
    Ok((order,right))
}
fn multiply(diagonal:&[f64],edges:&[(usize,usize,f64)],value:&[[f64;2]],b:&mut Budget,c:&AtomicBool)->Result<Vec<[f64;2]>>{
    b.charge((diagonal.len()*4+edges.len()*4)as u64,c)?;let mut result=diagonal.iter().zip(value).map(|(d,v)|[d*v[0],d*v[1]]).collect::<Vec<_>>();
    for &(a,z,w)in edges{for axis in 0..2{result[a][axis]-=w*value[z][axis];}}
    if result.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: harmonic atlas operator overflow".into());}Ok(result)
}
fn scalar_product(a:&[[f64;2]],z:&[[f64;2]])->Result<f64>{finite(a.iter().zip(z).map(|(a,z)|a[0]*z[0]+a[1]*z[1]).sum())}
fn solve(diagonal:&[f64],edges:&[(usize,usize,f64)],rhs:&[[f64;2]],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<[f64;2]>,usize,f64)>>{
    let mut value=vec![[0.;2];rhs.len()];let mut residual=rhs.to_vec();let mut direction=residual.clone();let mut square=scalar_product(&residual,&residual)?;
    let target=p.solve_tolerance*libm::sqrt(square).max(1.);let mut iterations=0;
    while libm::sqrt(square)>target&&iterations<p.iterations{iterations+=1;b.charge((rhs.len()*24)as u64,c)?;
        let projected=multiply(diagonal,edges,&direction,b,c)?;let denominator=scalar_product(&direction,&projected)?;
        if denominator<=0.{return Ok(None);}let step=square/denominator;
        for i in 0..value.len(){for axis in 0..2{value[i][axis]=finite(value[i][axis]+step*direction[i][axis])?;residual[i][axis]=finite(residual[i][axis]-step*projected[i][axis])?;}}
        let next=scalar_product(&residual,&residual)?;let beta=next/square;
        for i in 0..direction.len(){for axis in 0..2{direction[i][axis]=finite(residual[i][axis]+beta*direction[i][axis])?;}}square=next;
    }
    // Admission uses the actual final matrix residual, not the recursive CG
    // residual, whose floating-point drift is not proof of convergence.
    let projected=multiply(diagonal,edges,&value,b,c)?;let actual=libm::sqrt(projected.iter().zip(rhs).map(|(a,z)|(a[0]-z[0]).powi(2)+(a[1]-z[1]).powi(2)).sum::<f64>());
    if !actual.is_finite()||actual>target{return Ok(None);}Ok(Some((value,iterations,actual)))
}
fn metrics(faces:&[[usize;3]],uv:&[[f64;2]],position:impl Fn(usize)->Point,
    p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64)>>{
    let mut stretch=1f64;let mut scales=Vec::new();let mut source_area=0.;let mut target_area=0.;
    for face in faces{b.charge(128,c)?;let v=face.map(|i|position(i));let q=face.map(|i|uv[i]);
        if crate::native_geometry::orientation_2d(q,b,c)?!=std::cmp::Ordering::Greater{return Ok(None);}
        let x=sub(v[1],v[0]);let y=sub(v[2],v[0]);let length_=length(x);let area=length(cross(x,y));
        if !length_.is_finite()||!area.is_finite()||length_==0.||area<=p.area{return Ok(None);}
        let horizontal=dot(scale(x,1./length_),y);let height=area/length_;
        let first=[(q[1][0]-q[0][0])/length_,(q[1][1]-q[0][1])/length_];
        let second=[((q[2][0]-q[0][0])-first[0]*horizontal)/height,((q[2][1]-q[0][1])-first[1]*horizontal)/height];
        let det=first[0]*second[1]-first[1]*second[0];let a=first[0]*first[0]+first[1]*first[1];let d=second[0]*second[0]+second[1]*second[1];let off=first[0]*second[0]+first[1]*second[1];
        let discriminant=(a-d).hypot(2.*off);let largest=0.5*(a+d+discriminant);
        let uv_area=(q[1][0]-q[0][0])*(q[2][1]-q[0][1])-(q[1][1]-q[0][1])*(q[2][0]-q[0][0]);
        if !det.is_finite()||det<=0.||!largest.is_finite()||uv_area<=p.uv_tolerance{return Ok(None);}
        stretch=stretch.max(largest/det);source_area+=area;target_area+=uv_area;scales.push(uv_area/area);
    }
    let average=target_area/source_area;let mut ratio=1f64;for value in scales{let relative=value/average;ratio=ratio.max(relative).max(1./relative);}
    if !stretch.is_finite()||!ratio.is_finite(){return Ok(None);}Ok(Some((stretch,ratio)))
}
/// Read just the chart's actual native coordinate-lane address. The
/// address survives in the conventional archive's exact correspondence
/// extras; presence alone never stands in for decoded accessors.
pub(super) fn recovered_coordinate_set(component:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    if component["uvMode"]!="recovered"{return Ok(0);}
    let charts=array(&component["uvCharts"])?;
    if charts.is_empty(){return Err("E_EXPORT: recovered atlas chart catalog".into());}
    let mut chosen=None;
    for chart in charts{
        b.charge(16,c)?;
        let lane=chart.get("uvSet").map(count).transpose()?.unwrap_or(0);
        if chosen.replace(lane).is_some_and(|prior|prior!=lane){
            return Err("E_EXPORT: one recovered chart catalog must share its actual coordinate lane".into());
        }
    }
    chosen.ok_or_else(||"E_EXPORT: exact recovered atlas coordinate lane".into())
}

/// Independent reconstruction of the distortion certificate from decoded
/// POSITION/TEXCOORD_0/index accessors. Only the exact face address ranges
/// come from the already matched native chart catalog, never its metrics.
pub(super) fn observe_decoded_distortion(component:&Value,positions:&[Value],uv:&[Value],indices:&[Value],
    p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let charts=array(&component["uvCharts"])?;
        if charts.is_empty()||charts.len()>p.charts||positions.len()!=uv.len()||indices.len()%3!=0{
            return Err("E_EXPORT: exact decoded atlas/chart incidence".into());
        }
        let mut side=1usize;
        while side.checked_mul(side).ok_or("E_LIMIT: decoded atlas grid extent")?<charts.len(){side+=1;b.charge(1,c)?;}
        b.reserve(bytes(positions.len(),96)?.checked_add(bytes(indices.len(),192)?)
            .and_then(|n|n.checked_add(bytes(charts.len(),512).ok()?)).ok_or("E_LIMIT: decoded chart measurement and seam workspace")?)?;
        let unpack=side as f64/(1.-2.*p.padding);
        let mut points=Vec::new();let mut coordinates=Vec::new();
        points.try_reserve_exact(positions.len())?;coordinates.try_reserve_exact(uv.len())?;
        for (v,q) in positions.iter().zip(uv){
            b.charge(64,c)?;
            points.push(vector::<3>(v)?);coordinates.push(vector::<2>(q)?.map(|x|x*unpack));
        }
        let mut faces=Vec::new();faces.try_reserve_exact(indices.len()/3)?;
        for row in indices.chunks_exact(3){
            b.charge(24,c)?;
            let face=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
            if face.iter().any(|&v|v>=points.len()){return Err("E_EXPORT: actual decoded chart triangle vertex".into());}
            faces.push(face);
        }
        let source_topology=array(&component["topologyVertices"])?;
        let source_uv_ids=array(&component["uvVertices"])?;
        if source_topology.len()!=points.len()||source_uv_ids.len()!=points.len(){
            return Err("E_EXPORT: exact surface and UV vertex identifiers for actual atlas seam measurement".into());
        }
        let mut topology=Vec::new();let mut uv_ids=Vec::new();
        topology.try_reserve_exact(points.len())?;uv_ids.try_reserve_exact(points.len())?;
        for (v,q) in source_topology.iter().zip(source_uv_ids){
            b.charge(16,c)?;topology.push(count(v)?);uv_ids.push(count(q)?);
        }
        let mut seams=BTreeMap::<Edge,Vec<(Edge,Edge)>>::new();
        for tri in &faces{
            for k in 0..3{
                b.charge(40,c)?;
                let [a,z]=[tri[k],tri[(k+1)%3]];
                let [a,z]=if topology[a]<topology[z]{[a,z]}else{[z,a]};
                if topology[a]==topology[z]{return Err("E_EXPORT: degenerate actual seam incidence".into());}
                seams.entry([topology[a],topology[z]]).or_default().push(([a,z],[uv_ids[a],uv_ids[z]]));
            }
        }
        let mut measured_seams=Vec::new();let mut seam_length=0.;
        for (id,uses) in seams{
            b.charge(40,c)?;
            if uses.len()==1{continue;}
            let [(a,left),(z,right)]=uses.as_slice()else{return Err("E_EXPORT: non-manifold actual atlas seam edge".into());};
            if a.map(|i|points[i])!=z.map(|i|points[i]){
                return Err("E_EXPORT: distinct actual geometry welded by a claimed atlas seam identity".into());
            }
            if left!=right{
                measured_seams.push(id);
                seam_length=crate::native_geometry::distance_upper_add(seam_length,points[a[0]],points[a[1]])?;
            }
        }
        if measured_seams.len()>p.seam_edges||seam_length>p.seam_length{
            return Err("E_EXPORT: actual decoded atlas exceeds signed source seam extent".into());
        }
        let mut covered=0usize;let mut proof=Vec::new();
        for row in charts{
            b.charge(32,c)?;
            let first=count(&row["firstFace"])?;let count=count(&row["faceCount"])?;
            let end=first.checked_add(count).filter(|n|*n<=faces.len()).ok_or("E_EXPORT: decoded chart address range")?;
            if first!=covered||count==0{return Err("E_EXPORT: chart ranges must cover actual UV primitives exactly once".into());}
            let Some((stretch,area_ratio))=metrics(&faces[first..end],&coordinates,|i|points[i],p,b,c)?
            else{return Err("E_EXPORT: decoded atlas degenerates in the actual conventional metric domain".into());};
            if stretch>p.stretch||area_ratio>p.area_ratio{
                return Err("E_EXPORT: actual decoded atlas exceeds signed stretch or area-distortion bounds".into());
            }
            proof.push(json!({"firstFace":first,"actualFaceCount":count,"maximumConformalStretch":stretch,"maximumAreaRatio":area_ratio}));
            covered=end;
        }
        if covered!=faces.len(){return Err("E_EXPORT: one or more actual conventional UV faces lack an exact chart".into());}
        Ok(json!({"state":"observed-actual-decoded-chart-distortion","actualAccessorGeometryUsed":true,
            "actualAccessorUvUsed":true,"actualDecodedSeamEdges":measured_seams,
            "actualDecodedSeamLengthUpperBoundMetres":seam_length,"charts":proof}))
    })
}

fn admission(faces:&[[usize;3]],uv:&[[f64;2]],points:&[Point],p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(f64,f64)>>{
    let Some((stretch,area_ratio))=metrics(faces,uv,|i|points[i],p,b,c)?else{return Ok(None);};
    if stretch>p.stretch||area_ratio>p.area_ratio{return Ok(None);}
    let hierarchy=crate::native_geometry::Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|[uv[v][0],uv[v][1],0.])),b,c)?;
    let proof=hierarchy.surface_intersections(faces,p.pairs,1,b,c);
    b.release(hierarchy.resident_bytes());
    if !proof?.1.is_empty(){return Ok(None);}
    Ok(Some((stretch,area_ratio)))
}
fn map_chart(mesh:&Mesh,t:&Topology,faces:Vec<usize>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Chart>>{
    let chosen=faces.iter().copied().collect::<BTreeSet<_>>();
    // A named seam must actually cut the parameterization; it may not be
    // traversed indirectly and disappear merely because both sides are in
    // the same graph component.
    for &face in &faces{
        let tri=mesh.faces[face].vertices;
        for k in 0..3{
            b.charge(16,c)?;
            let e=edge(tri[k],tri[(k+1)%3]);
            if mesh.features.contains_key(&e)&&t.edges[&e].iter().filter(|u|chosen.contains(&u.face)).count()==2{return Ok(None);}
        }
    }
    let mut vertices=faces.iter().flat_map(|i|mesh.faces[*i].vertices).collect::<BTreeSet<_>>().into_iter().collect::<Vec<_>>();
    let local=vertices.iter().enumerate().map(|(i,v)|(*v,i)).collect::<BTreeMap<_,_>>();
    let mut triangles=faces.iter().map(|i|mesh.faces[*i].vertices.map(|v|local[&v])).collect::<Vec<_>>();
    let Some((mut loops,chi))=seams::boundaries(vertices.len(),&triangles,b,c)?else{return Ok(None);};
    let twice_genus=2-loops.len()as i128-chi;
    if twice_genus<0||twice_genus%2!=0{return Ok(None);}
    let mut points=vertices.iter().map(|&i|mesh.vertices[i].position).collect::<Vec<_>>();
    let mut internal_seams=Vec::new();
    if loops.len()!=1||twice_genus!=0{
        let proposal=if twice_genus==0&&loops.len()>1{
            seams::open_rings(&points,&triangles,&loops,p,b,c)?
        }else{
            seams::open_handles(&points,&triangles,&loops,usize::try_from(twice_genus)?,p,b,c)?
        };
        let Some((seam_vertices,seam_triangles,source_edges))=proposal else{return Ok(None);};
        internal_seams=source_edges.into_iter().map(|[a,z]|edge(vertices[a],vertices[z])).collect();
        vertices=seam_vertices.iter().map(|&v|vertices[v]).collect();
        points=seam_vertices.iter().map(|&v|points[v]).collect();
        triangles=seam_triangles;
        let Some((cut_loops,1))=seams::boundaries(vertices.len(),&triangles,b,c)?else{return Ok(None);};
        loops=cut_loops;
    }
    let boundary=loops.pop().ok_or("E_INVARIANT: actual oriented chart disk boundary")?;
    if !loops.is_empty(){return Ok(None);}
    if let Some(uv)=intrinsic::unfold(&points,&triangles,b,c)?{
        if let Some((stretch,area_ratio))=admission(&triangles,&uv,&points,p,b,c)?{
            return Ok(Some(Chart{vertices,faces,triangles,uv,boundary,iterations:0,residual:0.,stretch,area_ratio,solver:"intrinsic-ordered-edge-development",internal_seams}));
        }
    }
    if faces.len()>1{
        if let Some((uv,iterations,residual))=intrinsic::conformal(&points,&triangles,&boundary,p,b,c)?{
            if let Some((stretch,area_ratio))=admission(&triangles,&uv,&points,p,b,c)?{
                return Ok(Some(Chart{vertices,faces,triangles,uv,boundary,iterations,residual,stretch,area_ratio,solver:"area-weighted-conformal-least-squares",internal_seams}));
            }
        }
    }
    let mut uv=vec![[0.;2];vertices.len()];let mut iterations=0;let mut residual=0.;
    if faces.len()==1{
        let f=triangles[0];let points=f.map(|i|mesh.vertices[vertices[i]].position);let x=sub(points[1],points[0]);let y=sub(points[2],points[0]);let length_=length(x);
        let px=dot(scale(x,1./length_),y);let py=length(cross(x,y))/length_;let low=0f64.min(px);let high=length_.max(px);let side=(high-low).max(py);
        if !side.is_finite()||side<=0.{return Ok(None);}uv[f[0]]=[-low/side,0.];uv[f[1]]=[(length_-low)/side,0.];uv[f[2]]=[(px-low)/side,py/side];
    }else{
        let lengths=(0..boundary.len()).map(|i|length(sub(mesh.vertices[vertices[boundary[i]]].position,mesh.vertices[vertices[boundary[(i+1)%boundary.len()]]].position))).collect::<Vec<_>>();
        let perimeter=lengths.iter().sum::<f64>();if !perimeter.is_finite()||perimeter<=0.{return Ok(None);}let mut walked=0.;
        for(i,&v)in boundary.iter().enumerate(){b.charge(8,c)?;let phase=2.*std::f64::consts::PI*walked/perimeter;uv[v]=[0.5+0.5*libm::cos(phase),0.5+0.5*libm::sin(phase)];walked+=lengths[i];}
        let mut neighbors=vec![BTreeSet::new();vertices.len()];
        for face in &triangles{b.charge(32,c)?;for k in 0..3{
            let [a,z]=[face[k],face[(k+1)%3]];neighbors[a].insert(z);neighbors[z].insert(a);
        }}
        let fixed=boundary.iter().copied().collect::<BTreeSet<_>>();let interior=(0..vertices.len()).filter(|i|!fixed.contains(i)).collect::<Vec<_>>();
        let index=interior.iter().enumerate().map(|(i,v)|(*v,i)).collect::<BTreeMap<_,_>>();
        if !interior.is_empty(){let mut diagonal=vec![0.;interior.len()];let mut rhs=vec![[0.;2];interior.len()];let mut edges=Vec::new();
            for(&vertex,&i)in &index{for &neighbor in &neighbors[vertex]{b.charge(16,c)?;
                let distance=length(sub(mesh.vertices[vertices[vertex]].position,mesh.vertices[vertices[neighbor]].position));let weight=1./distance;
                if !weight.is_finite()||weight<=0.{return Ok(None);}diagonal[i]+=weight;
                if let Some(&j)=index.get(&neighbor){edges.push((i,j,weight));}else{for axis in 0..2{rhs[i][axis]+=weight*uv[neighbor][axis];}}
            }}
            let Some((solved,steps,error))=solve(&diagonal,&edges,&rhs,p,b,c)?else{return Ok(None)};iterations=steps;residual=error;
            for(&vertex,value)in interior.iter().zip(solved){uv[vertex]=value;}
        }
    }
    let Some((stretch,area_ratio))=admission(&triangles,&uv,&points,p,b,c)?else{return Ok(None);};
    Ok(Some(Chart{vertices,faces,triangles,uv,boundary,iterations,residual,stretch,area_ratio,solver:"convex-boundary-weighted-harmonic",internal_seams}))
}
fn recover(mesh:&Mesh,t:&Topology,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Chart>,Value)>{
    let adjacency=dual(mesh,t,b,c)?;
    let mut pending=VecDeque::from(connected_groups(&adjacency,p.chart_faces,b,c)?);let mut charts=Vec::new();let mut cuts=0usize;
    if pending.len()>p.charts{return Err("E_INCOMPLETE: actual semantic charts exceed the owned chart budget".into());}
    while let Some(group)=pending.pop_front(){b.charge(group.len()as u64,c)?;
        if let Some(chart)=map_chart(mesh,t,group.clone(),p,b,c)?{charts.push(chart);}
        else{
            if group.len()==1{return Err("E_NUMERIC: even the actual intrinsic triangle chart cannot meet the declared UV tolerance".into());}
            if charts.len()+pending.len()+2>p.charts{return Err("E_INCOMPLETE: no valid low-distortion atlas within the actual chart budget".into());}
            let (left,right)=connected_cut(&adjacency,&group,b,c)?;
            pending.push_back(left);pending.push_back(right);cuts+=1;
        }
    }
    let mut assignment=vec![usize::MAX;mesh.faces.len()];for(i,chart)in charts.iter().enumerate(){for &face in &chart.faces{assignment[face]=i;}}
    let mut seams=BTreeSet::<Edge>::new();let mut seam_length=0.;
    for chart in &charts{for &e in &chart.internal_seams{b.charge(16,c)?;seams.insert(e);}}
    for(e,uses)in &t.edges{b.charge(4,c)?;if uses.len()==2&&assignment[uses[0].face]!=assignment[uses[1].face]{seams.insert(*e);}}
    for &e in &seams{
        b.charge(16,c)?;
        seam_length=crate::native_geometry::distance_upper_add(seam_length,mesh.vertices[e[0]].position,mesh.vertices[e[1]].position)?;
    }
    if seams.len()>p.seam_edges||seam_length>p.seam_length{return Err("E_INCOMPLETE: actual atlas cuts exceed the declared seam count or metric length".into());}
    Ok((charts,json!({"mode":"recovered","cuts":cuts,"seamEdges":seams,"seamLengthUpperBound":seam_length,"actualOverlapCheck":"exact finite-coordinate triangle predicates",
        "solver":"intrinsic development, area-weighted conformal least squares or convex-boundary harmonic energy; topology-connected chart cuts"})))
}
fn preserved(mesh:&Mesh,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Chart>,Value)>{
    let vertices=mesh.vertices.iter().enumerate().filter(|(_,v)|v.active).map(|(i,_)|i).collect::<Vec<_>>();let local=vertices.iter().enumerate().map(|(i,v)|(*v,i)).collect::<BTreeMap<_,_>>();
    let triangles=mesh.faces.iter().map(|f|f.vertices.map(|v|local[&v])).collect::<Vec<_>>();let uv=vertices.iter().map(|i|mesh.vertices[*i].uv).collect::<Vec<_>>();
    for face in &triangles{let orientation=crate::native_geometry::orientation_2d(face.map(|i|uv[i]),b,c)?;
        if orientation==std::cmp::Ordering::Equal||p.positive_uv&&orientation!=std::cmp::Ordering::Greater{return Err("E_UV: actual preserved chart has forbidden orientation or a singular triangle".into());}}
    let mut pairs=0;if p.unique_uv{let hierarchy=crate::native_geometry::Bvh::build(triangles.len(),8,|i|Ok(triangles[i].map(|v|[uv[v][0],uv[v][1],0.])),b,c)?;
        let result=hierarchy.surface_intersections(&triangles,p.pairs,1,b,c);b.release(hierarchy.resident_bytes());let(tested,overlap)=result?;pairs=tested;
        if !overlap.is_empty(){return Err("E_UV: actual authored chart overlap violates the target contract".into());}}
    Ok((vec![Chart{vertices,faces:(0..mesh.faces.len()).collect(),triangles,uv,boundary:vec![],iterations:0,residual:0.,stretch:0.,area_ratio:0.,solver:"preserve-authored-coordinates",internal_seams:Vec::new()}],
        json!({"mode":"preserved","coordinates":"actual authored UVs with source-weighted split interpolation","positiveOrientationRequired":p.positive_uv,
            "nonoverlapRequired":p.unique_uv,"testedPairs":pairs,"distortionFitPerformed":false})))
}
pub(super) fn authored_fields(source:&Value)->Result<Option<&serde_json::Map<String,Value>>>{
    let primary=source.get("uvSets").filter(|v|!v.is_null());
    let alternate=source.get("texcoords").filter(|v|!v.is_null());
    if primary.zip(alternate).is_some_and(|(a,z)|a!=z){
        return Err("E_CONFLICT: prepared original alternate UV-set aliases disagree".into());
    }
    primary.or(alternate).map(|v|v.as_object().ok_or_else(||"E_SHAPE: canonical source UV set map".into())).transpose()
}

fn preserve_fields(source:&Value,coordinates:&[[f64;2]],origins:&[Vec<(usize,f64)>],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Value>>{
    let Some(fields)=authored_fields(source)?else{return Ok(None);};
    let count=array(&source["vertices"])?.len();
    let mut result=serde_json::Map::new();
    let uv_memory=bytes(origins.len(),160)?.checked_mul(u64::try_from(fields.len())?)
        .and_then(|n|n.checked_add(bytes(fields.len(),192).ok()?)).ok_or("E_LIMIT: retained transferred UV lanes")?;
    // The map becomes part of the retained preparation result; a per-lane
    // parsed source buffer is temporary even when rebasing the primary atlas.
    b.reserve(uv_memory)?;
    for (name,field) in fields{
        let id=name.parse::<u32>()?;
        if id.to_string()!=*name{return Err("E_BINDING: canonical prepared UV-set identifier".into());}
        let field=array(field)?;
        if field.len()!=count{return Err("E_SHAPE: complete alternate source UV lane".into());}
        if id==0{
            b.charge(u64::try_from(coordinates.len())?,c)?;
            result.insert(name.clone(),json!(coordinates));continue;
        }
        let rows=b.with_live_scope(|b|->Result<Value>{
            b.reserve(bytes(count,16)?)?;
            let mut original=Vec::new();original.try_reserve_exact(count)?;
            for row in field{b.charge(16,c)?;original.push(vector::<2>(row)?);}
            let mut rows=Vec::new();rows.try_reserve_exact(origins.len())?;
            for stencil in origins{
                if let [(vertex,weight)]=stencil.as_slice(){
                    if *weight==1.{
                        b.charge(12,c)?;
                        rows.push(*original.get(*vertex).ok_or("E_BINDING: exact UV source index")?);
                        continue;
                    }
                }
                let mut uv=[0.;2];
                for &(vertex,coefficient) in stencil{
                    b.charge(24,c)?;
                    let value=original.get(vertex).ok_or("E_BINDING: UV source stencil refers outside the authored lane")?;
                    for axis in 0..2{uv[axis]=finite(uv[axis]+value[axis]*coefficient)?;}
                }
                rows.push(uv);
            }
            Ok(json!(rows))
        })?;
        result.insert(name.clone(),rows);
    }
    Ok(Some(Value::Object(result)))
}

pub(super) fn authored_morphs<'a>(part:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<(&'a[Value],&'a[Value])>{
    for (a,z) in [("morphTargets","morph_targets"),("morphWeights","morph_weights")]{
        if part.get(a).zip(part.get(z)).is_some_and(|(x,y)|x!=y){
            return Err("E_CONFLICT: exact original native morph target or weight aliases".into());
        }
    }
    let entries=|a:&str,z:&str|->Result<&'a[Value]>{
        part.get(a).or_else(||part.get(z)).filter(|v|!v.is_null())
            .map(|v|array(v).map(Vec::as_slice)).transpose().map(|v|v.unwrap_or(&[]))
    };
    let targets=entries("morphTargets","morph_targets")?;
    let weights=entries("morphWeights","morph_weights")?;
    let supplied_weights=part.get("morphWeights").or_else(||part.get("morph_weights")).is_some_and(|v|!v.is_null());
    if targets.len()>256||supplied_weights&&weights.len()!=targets.len(){
        return Err("E_LIMIT: exact original morph target catalogue and default controls".into());
    }
    for target in targets{
        b.charge(32,c)?;
        let fields=target.as_object().filter(|v|!v.is_empty()).ok_or("E_BINDING: original nonempty morph target")?;
        if fields.keys().any(|name|!matches!(name.as_str(),"positions"|"normals"|"tangents"))||fields.values().any(Value::is_null){
            return Err("E_SCOPE: actual defined native morph coefficient fields".into());
        }
    }
    for weight in weights{
        b.charge(8,c)?;
        if number(weight)?.abs()>f64::from(f32::MAX){return Err("E_RANGE: representable default native morph weight".into());}
    }
    Ok((targets,weights))
}
fn transport_morphs(part:&Value,origins:&[Vec<(usize,f64)>],b:&mut Budget,c:&AtomicBool)->Result<Option<(Value,Value)>>{
    let (targets,weights)=authored_morphs(part,b,c)?;
    if targets.is_empty(){return Ok(None);}
    let extent=array(&part["vertices"])?.len();
    b.reserve(bytes(targets.len(),360)?.checked_add(bytes(weights.len(),48)?).ok_or("E_LIMIT: retained editable morph catalogue")?)?;
    let mut result=Vec::new();result.try_reserve_exact(targets.len())?;
    for target in targets{
        let mut output=serde_json::Map::new();
        for field in ["positions","normals","tangents"]{
            let Some(values)=target.get(field)else{continue;};
            let values=array(values)?;
            if values.len()!=extent{return Err("E_BINDING: complete original morph field per render vertex".into());}
            b.reserve(bytes(origins.len(),240)?.checked_add(128).ok_or("E_LIMIT: actual output morph lane")?)?;
            let rows=b.with_live_scope(|b|->Result<Value>{
                b.reserve(bytes(extent,24)?.checked_add(bytes(origins.len(),24)?).ok_or("E_LIMIT: original and transformed morph coefficient buffers")?)?;
                let mut original=Vec::new();original.try_reserve_exact(extent)?;
                for row in values{
                    b.charge(24,c)?;
                    let value=vector::<3>(row)?;
                    if value.iter().any(|v|v.abs()>f64::from(f32::MAX)){return Err("E_RANGE: exact portable morph coefficient domain".into());}
                    original.push(value);
                }
                let mut transformed=Vec::new();transformed.try_reserve_exact(origins.len())?;
                for stencil in origins{
                    if let [(i,weight)] = stencil.as_slice(){
                        if *weight==1.{
                            b.charge(8,c)?;
                            transformed.push(*original.get(*i).ok_or("E_BINDING: exact unchanged morph source address")?);continue;
                        }
                    }
                    if field!="positions"{
                        return Err("E_SCOPE: altered vertex domain is not authorized for an original directional morph".into());
                    }
                    let mut position=[0.;3];
                    for &(i,weight) in stencil{
                        b.charge(48,c)?;
                        let p=original.get(i).ok_or("E_BINDING: exact morph source stencil vertex")?;
                        for k in 0..3{position[k]=finite(position[k]+p[k]*weight)?;}
                    }
                    if position.iter().any(|v|v.abs()>f64::from(f32::MAX)){return Err("E_RANGE: representable carried morph coefficient".into());}
                    transformed.push(position);
                }
                Ok(json!(transformed))
            })?;
            output.insert(field.to_owned(),rows);
        }
        result.push(Value::Object(output));
    }
    Ok(Some((json!(result),if weights.is_empty(){json!(vec![0.;targets.len()])}else{json!(weights)})))
}

pub(super) fn has_color_fields(source:&Value)->bool{
    source.get("colors").is_some_and(|v|!v.is_null()&&
        v.as_array().is_none_or(|a|!a.is_empty())&&v.as_object().is_none_or(|m|!m.is_empty()))
}
fn transport_color(source:&Value,origins:&[Vec<(usize,f64)>],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if !has_color_fields(source){return Ok(None);}
    let raw=&source["colors"];let count=array(&source["vertices"])?.len();
    let transport_lane=|raw:&Value,b:&mut Budget|->Result<Value>{
        b.reserve(bytes(origins.len(),320)?.checked_add(128).ok_or("E_LIMIT: retained vertex RGBA lane")?)?;
        b.with_live_scope(|b|{
            let rows=array(raw)?;
            if rows.len()!=count{return Err("E_BINDING: complete authored RGBA lane incidence".into());}
            b.reserve(bytes(count,32)?.checked_add(bytes(origins.len(),32)?).ok_or("E_LIMIT: source RGBA and interpolated values")?)?;
            let mut original=Vec::new();original.try_reserve_exact(count)?;
            for row in rows{
                b.charge(32,c)?;
                let color=vector::<4>(row)?;
                if color.iter().any(|v|!(0. ..=1.).contains(v)){
                    return Err("E_RANGE: original linear RGBA values must lie inside the standard color domain".into());
                }
                original.push(color);
            }
            let mut result=Vec::new();result.try_reserve_exact(origins.len())?;
            for stencil in origins{
                if let [(i,weight)] = stencil.as_slice(){
                    if *weight==1.{
                        b.charge(16,c)?;
                        result.push(*original.get(*i).ok_or("E_BINDING: original RGBA vertex provenance")?);
                        continue;
                    }
                }
                let mut low=[f64::INFINITY;4];let mut high=[f64::NEG_INFINITY;4];
                let mut actual=[0.;4];let mut total=0.;
                for &(origin,weight) in stencil{
                    b.charge(64,c)?;
                    if !weight.is_finite()||weight<0.{return Err("E_BINDING: nonnegative actual source RGBA weight".into());}
                    let color=original.get(origin).ok_or("E_BINDING: original RGBA vertex inside source authority")?;
                    for k in 0..4{
                        low[k]=low[k].min(color[k]);high[k]=high[k].max(color[k]);
                        actual[k]=finite(actual[k]+weight*color[k])?;
                    }
                    total+=weight;
                }
                if !total.is_finite()||total<=0.{return Err("E_BINDING: normalized original RGBA ancestry".into());}
                // The construction is affine. Enforce the actual original
                // convex component bounds against finite rounding only.
                for k in 0..4{actual[k]=(actual[k]/total).clamp(low[k],high[k]);}
                result.push(actual);
            }
            Ok(json!(result))
        })
    };
    if raw.is_array(){return transport_lane(raw,b).map(Some);}
    let sets=raw.as_object().ok_or("E_SHAPE: named actual COLOR_n fields")?;
    let mut result=serde_json::Map::new();
    for (n,raw) in sets{
        b.charge(32,c)?;
        let set=n.parse::<u32>()?;
        if set.to_string()!=*n{return Err("E_BINDING: canonical actual COLOR_n lane".into());}
        result.insert(n.clone(),transport_lane(raw,b)?);
    }
    Ok(Some(Value::Object(result)))
}

pub(super) fn construct(source:&Value,mesh:&Mesh,t:&Topology,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    construct_with_texture_scope(source,mesh,t,p,false,b,c)
}
pub(super) fn construct_with_texture_scope(source:&Value,mesh:&Mesh,t:&Topology,p:&Policy,retain_bound_primary:bool,
    b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let(charts,mut report)=if mesh.recover_uv{recover(mesh,t,p,b,c)?}else{preserved(mesh,p,b,c)?};
    let coordinate_set=if retain_bound_primary{
        // Neither the actual sampler nor the physical appearance changes.
        // Generate a new nonconflicting atlas lane, beside the original
        // primary and all original secondary material attribute sets.
        let original=authored_fields(source)?;
        let mut candidate=1u32;
        while original.is_some_and(|sets|sets.contains_key(&candidate.to_string())){
            b.charge(8,c)?;
            candidate=candidate.checked_add(1).ok_or("E_LIMIT: available independent atlas coordinate set")?;
        }
        candidate
    }else{0};
    let mut side=1usize;while side.checked_mul(side).ok_or("E_LIMIT: atlas grid extent")?<charts.len(){side+=1;}
    let mut positions=Vec::new();let mut faces=Vec::new();let mut coordinates=Vec::new();let mut normals_=Vec::new();let mut weights=Vec::new();let mut joints=Vec::new();
    let mut tangents=Vec::new();
    if mesh.vertices.first().is_some_and(|v|v.basis.is_some()){
        b.reserve(bytes(p.output_vertices,32)?)?;
    }
    let mut original_primary=Vec::new();
    if retain_bound_primary{b.reserve(bytes(p.output_vertices,16)?)?;}
    let mut topology_vertices=Vec::new();let mut uv_vertices=Vec::new();let mut uv_vertex_ids=BTreeMap::new();let mut origins=Vec::new();let mut ancestry=Vec::new();let mut labels=Vec::new();let mut face_materials=Vec::new();let mut chart_records=Vec::new();
    for(i,chart)in charts.iter().enumerate(){let mut mapped=BTreeMap::new();let mut face_ids=Vec::new();let first_face=faces.len();
        for(&source_face,local_face)in chart.faces.iter().zip(&chart.triangles){let mut face=[0usize;3];
            for corner in 0..3{b.charge((p.origins+p.influences+16)as u64,c)?;let local=local_face[corner];let vertex=chart.vertices[local];
                let basis=mesh.vertices[vertex].basis;
                let(normal,fan)=if let Some(frame)=basis{(frame.normal,0)}else{super::normals(mesh,t,vertex,source_face,b,c)?};
                let key=(local,fan);
                let index=if let Some(&index)=mapped.get(&key){index}else{
                    if positions.len()==p.output_vertices{return Err("E_LIMIT: actual UV/normal seam vertex duplication exceeds the output profile".into());}
                    let index=positions.len();let source=&mesh.vertices[vertex];let uv=chart.uv[local];
                    let packed=if mesh.recover_uv{[(uv[0]*(1.-2.*p.padding)+p.padding+(i%side)as f64)/side as f64,
                        (uv[1]*(1.-2.*p.padding)+p.padding+(i/side)as f64)/side as f64]}else{uv};
                    positions.push(source.position);coordinates.push(packed);normals_.push(normal);topology_vertices.push(vertex);origins.push(source.sources.clone());
                    if retain_bound_primary{original_primary.push(source.uv);}
                    if let Some(tangent)=basis.and_then(|frame|frame.tangent){tangents.push(tangent);}
                    let next=uv_vertex_ids.len();uv_vertices.push(*uv_vertex_ids.entry((i,local)).or_insert(next));
                    if !source.weights.is_empty(){joints.push(source.weights.keys().copied().collect::<Vec<_>>());weights.push(source.weights.values().copied().collect::<Vec<_>>());}
                    mapped.insert(key,index);index
                };face[corner]=index;
            }
            faces.push(face);face_ids.push(source_face);ancestry.push(mesh.faces[source_face].sources.clone());labels.push(mesh.faces[source_face].label.clone());face_materials.push(mesh.faces[source_face].material);
        }
        chart_records.push(json!({"index":i,"uvSet":coordinate_set,"firstFace":first_face,"faceCount":face_ids.len(),"sourceFaces":face_ids,"sourceVertices":chart.vertices,
             "sourceBoundary":chart.boundary.iter().map(|j|chart.vertices[*j]).collect::<Vec<_>>(),
            "withinChartSourceCutEdges":chart.internal_seams,"solver":chart.solver,"solverIterations":chart.iterations,"actualSolverResidual":chart.residual,
            "maximumConformalStretch":if mesh.recover_uv{json!(chart.stretch)}else{Value::Null},"maximumAreaRatio":if mesh.recover_uv{json!(chart.area_ratio)}else{Value::Null}}));
    }
    // Packing itself changes actual finite coordinates. Recheck all emitted
    // triangles rather than treating an earlier chart check as sufficient.
    let packed_ids=faces.iter().map(|f|f.map(|v|topology_vertices[v])).collect::<Vec<_>>();
    if mesh.recover_uv||p.unique_uv{let hierarchy=crate::native_geometry::Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|[coordinates[v][0],coordinates[v][1],0.])),b,c)?;
        // A normal-only split retains the same explicit UV vertex. Separate
        // charts have different UV identities even at one geometric vertex.
        let ids=faces.iter().map(|f|f.map(|v|uv_vertices[v])).collect::<Vec<_>>();
        let proof=hierarchy.surface_intersections(&ids,p.pairs,1,b,c);b.release(hierarchy.resident_bytes());let(tested,overlaps)=proof?;
        if !overlaps.is_empty(){return Err("E_UV: actual packed atlas overlaps".into());}report["packedPairChecks"]=json!(tested);}
    for face in &faces{let points=face.map(|v|coordinates[v]);let direction=crate::native_geometry::orientation_2d(points,b,c)?;
        if direction==std::cmp::Ordering::Equal||(mesh.recover_uv||p.positive_uv)&&direction!=std::cmp::Ordering::Greater{return Err("E_UV: actual packed triangle orientation".into());}}
    let primary=if retain_bound_primary{&original_primary}else{&coordinates};
    let transferred_colors=transport_color(source,&origins,b,c)?;
    let transferred_morphs=transport_morphs(source,&origins,b,c)?;
    let mut transferred=preserve_fields(source,primary,&origins,b,c)?;
    if retain_bound_primary{
        b.reserve(bytes(coordinates.len(),192)?.checked_add(256).ok_or("E_LIMIT: independent recovered atlas coordinate records")?)?;
        let fields=transferred.get_or_insert_with(||Value::Object(serde_json::Map::new()));
        let lanes=fields.as_object_mut().ok_or("E_INVARIANT: actual native UV lane catalog")?;
        if lanes.insert(coordinate_set.to_string(),json!(coordinates)).is_some(){
            return Err("E_CONFLICT: recovered atlas may not replace an actual source texture lane".into());
        }
        report["originalTextureCoordinatesRetained"]=json!(true);
        report["recoveredUvSet"]=json!(coordinate_set);
        report["materialsResampled"]=json!(false);
    }
    let mut result=source.clone();
    if let Some((targets,weights))=transferred_morphs{
        let map=result.as_object_mut().ok_or("E_BINDING: actual retained corrective morph object")?;
        map.remove("morph_targets");map.remove("morph_weights");
        result["morphTargets"]=targets;result["morphWeights"]=weights;
        report["originalCorrectiveMorphFieldsRetained"]=json!(true);
    }
    if !tangents.is_empty(){
        if tangents.len()!=positions.len(){return Err("E_BINDING: complete original normal-map tangent lane".into());}
        result["tangents"]=json!(tangents);
        report["originalTangentBasisRetained"]=json!(true);
    }else if source.get("tangents").is_some(){
        result.as_object_mut().ok_or("E_TYPE: editable surface tangent lane")?.remove("tangents");
    }
    if let Some(colors)=transferred_colors{
        result["colors"]=colors;
        report["originalColorFieldsTransferred"]=json!(true);
    }else if source.get("colors").is_some(){
        result.as_object_mut().ok_or("E_TYPE: editable surface color catalogue")?.remove("colors");
    }
    if let Some(fields)=transferred{
        let map=result.as_object_mut().ok_or("E_TYPE: editable surface object")?;
        map.remove("uvSets");
        map.insert("texcoords".into(),fields);
    }
    if !source["uvs"].is_null(){result.as_object_mut().ok_or("E_TYPE: editable surface object")?.remove("uvs");}
    if !source["faceMaterials"].is_null(){result["faceMaterials"]=json!(face_materials);}
    result["vertices"]=json!(positions);result["triangles"]=json!(faces);result["uv"]=json!(primary);result["normals"]=json!(normals_);
    result["weights"]=json!(weights);result["joint_indices"]=json!(joints);result["topologyVertices"]=json!(topology_vertices);result["topologyFaces"]=json!(packed_ids);result["uvVertices"]=json!(uv_vertices);
    result["sourceVertexWeights"]=json!(origins);result["sourceFaces"]=json!(ancestry);result["faceLabels"]=json!(labels);result["uvCharts"]=json!(chart_records);
    result["uvMode"]=json!(if mesh.recover_uv{"recovered"}else{"preserved"});
    result["surfaceFeatureIndexSpace"]=json!("topologyVertices values; UV/normal seams are explicit duplicated vertices");
    report["charts"]=json!(chart_records);report["outputVertices"]=json!(positions.len());report["complete"]=json!(true);Ok((result,report))
}

#[cfg(test)]
mod developed_atlas_fixtures{
    use super::*;
    fn policy()->Value{
        json!({"maximumVertices":32,"maximumFaces":24,"maximumComponents":2,"maximumOperations":1,
            "maximumSweeps":8,"maximumCharts":1,"maximumChartFaces":24,"maximumPairChecks":128,
            "maximumConstraintEdges":64,"maximumVertexSources":8,"maximumFaceSources":8,
            "maximumSkinInfluences":8,"maximumSolverIterations":64,"maximumOutputVertices":64,"maximumLabelBytes":64,
            "minimumDoubleArea":1e-8,"splitRatio":32.,"collapseRatio":0.01,"maximumSurfaceDeviation":0.005,
            "minimumFaceNormalCosine":0.35,"creaseCosine":-0.1,"maximumSkinWeightChange":0.25,"minimumFlipImprovement":0.0,
            "uvTolerance":1e-8,"uvSolverTolerance":1e-9,"maximumConformalStretch":1.005,"maximumAreaRatio":1.005,
            "maximumSeamLength":0.,"maximumSeamEdges":0,"atlasPadding":0.01,"requireTargetBand":false,
            "requireUniqueUV":true,"requirePositiveUV":true,"maximumEditTrials":16,"exportEditRatio":0.0001,
            "maximumExportCoordinateError":1e-6,"maximumExportNormalError":1e-6,
            "maximumExportUVError":1e-6,"maximumExportWeightError":1e-6})
    }
    #[test]
    fn folded_concave_skinless_surface_keeps_one_metric_atlas_through_real_glb_roundtrip()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"joints":[],"frame":"metered","lengthUnit":"m","materials":[{"id":"shell","base_color":[1.,1.,1.,1.]}],
            "components":[{"id":"bent-panel","material":0,
                "vertices":[[0.,0.,0.],[12.,0.,0.],[12.,1.,0.],[1.,1.,0.],[1.,1.,1.],[0.,1.,1.],[0.,1.,0.]],
                "triangles":[[0,1,2],[0,2,3],[0,3,6],[6,3,4],[6,4,5]],"weights":[],"joint_indices":[]}]});
        let requirements=json!({"components":[{
            "component":"bent-panel","targetEdgeLength":2.,"connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["shell","shell","shell","shell","shell"],"uvMode":"recover"}]});
        let mut policy=policy();
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let atlas=&prepared["components"][0]["atlas"];
        assert_eq!(atlas["cuts"],0);
        assert_eq!(atlas["seamEdges"],json!([]));
        assert_eq!(atlas["charts"][0]["solver"],"intrinsic-ordered-edge-development");
        let asset=&prepared["asset"];let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        let reopened=&proof["components"][0]["decodedUvDistortion"];
        assert_eq!(reopened["actualAccessorGeometryUsed"],true);
        assert_eq!(reopened["charts"][0]["actualFaceCount"],5);
        assert!(reopened["charts"][0]["maximumConformalStretch"].as_f64().unwrap()<1.001);
        assert!(reopened["charts"][0]["maximumAreaRatio"].as_f64().unwrap()<1.001);
        // Keep the output explicitly editable and orientation-preserving.
        // Broad byte/UV equivalence here cannot stand in for the separately
        // signed low-distortion constraint on the actual decoded geometry.
        let mut distorted=asset.clone();
        let coordinates=distorted["components"][0]["uv"].as_array_mut().unwrap();
        for row in coordinates{row[0]=json!(row[0].as_f64().unwrap()*0.5);}
        let written=crate::owned_codec::encode(&codec,&json!({"actual":distorted}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        policy["maximumExportUVError"]=json!(1.);
        assert!(super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("exceeds signed stretch or area-distortion bounds"));
        Ok(())
    }

    #[test]
    fn one_meter_slit_unrolls_a_closed_angular_wall_without_changing_its_real_topology()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"joints":[],"frame":"metered","lengthUnit":"m","materials":[{"id":"wall","base_color":[1.,1.,1.,1.]}],
            "components":[{"id":"sleeve","material":0,
                "vertices":[[0.,0.,0.],[2.,0.,0.],[2.,2.,0.],[0.,2.,0.],[0.,0.,1.],[2.,0.,1.],[2.,2.,1.],[0.,2.,1.]],
                "triangles":[[0,1,5],[0,5,4],[1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]],
                "weights":[],"joint_indices":[]}]});
        let requirements=json!({"components":[{
            "component":"sleeve","targetEdgeLength":2.,"connectedComponents":1,"boundaryLoops":2,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":vec!["side";8],"uvMode":"recover"}]});
        let mut policy=policy();
        policy["maximumSeamLength"]=json!(1.01);policy["maximumSeamEdges"]=json!(1);
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];let atlas=&prepared["components"][0]["atlas"];
        assert_eq!(atlas["charts"].as_array().unwrap().len(),1);
        assert_eq!(atlas["charts"][0]["withinChartSourceCutEdges"],atlas["seamEdges"]);
        assert_eq!(atlas["charts"][0]["solver"],"intrinsic-ordered-edge-development");
        assert_eq!(atlas["seamEdges"].as_array().unwrap().len(),1);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        let component=&proof["components"][0];let distortion=&component["decodedUvDistortion"];
        assert_eq!(component["topology"]["boundaryLoops"].as_array().unwrap().len(),2);
        assert_eq!(distortion["actualDecodedSeamEdges"],atlas["seamEdges"]);
        assert!(distortion["actualDecodedSeamLengthUpperBoundMetres"].as_f64().unwrap()<=1.01);
        assert!(distortion["charts"][0]["maximumConformalStretch"].as_f64().unwrap()<1.001);
        policy["maximumSeamLength"]=json!(0.9);
        assert!(super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("exceeds signed source seam extent"));
        assert!(super::super::prepare(&source,&requirements,&policy,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn primal_dual_handle_cut_decodes_one_chart_without_dropping_torus_faces()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let ring=[[1.,0.],[0.,1.],[-1.,0.],[0.,-1.]];
        let mut positions=Vec::new();let mut faces=Vec::new();
        for [x,y] in ring{
            for [radius,height] in ring{positions.push([(3.+radius)*x,(3.+radius)*y,height]);}
        }
        let vertex=|i:usize,j:usize|4*(i%4)+(j%4);
        for i in 0..4{for j in 0..4{
            let [a,z,q,w]=[vertex(i,j),vertex(i+1,j),vertex(i+1,j+1),vertex(i,j+1)];
            faces.push([a,z,q]);faces.push([a,q,w]);
        }}
        let source=json!({"joints":[],"frame":"metered","lengthUnit":"m","materials":[{"id":"shell","base_color":[1.,1.,1.,1.]}],
            "components":[{"id":"closed-handle","material":0,"vertices":positions,"triangles":faces,"weights":[],"joint_indices":[]}]});
        let requirements=json!({"components":[{
            "component":"closed-handle","targetEdgeLength":3.,"connectedComponents":1,"boundaryLoops":0,"genusSum":1,
            "protectedVertices":[],"featureEdges":[],"faceLabels":vec!["side";32],"uvMode":"recover"}]});
        let mut policy=policy();
        policy["maximumFaces"]=json!(48);policy["maximumChartFaces"]=json!(48);policy["maximumPairChecks"]=json!(4096);
        policy["maximumSeamLength"]=json!(128.);policy["maximumSeamEdges"]=json!(64);
        policy["maximumConformalStretch"]=json!(256.);policy["maximumAreaRatio"]=json!(256.);policy["creaseCosine"]=json!(-1.);
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];let atlas=&prepared["components"][0]["atlas"];
        assert_eq!(atlas["charts"].as_array().unwrap().len(),1);
        assert!(atlas["charts"][0]["withinChartSourceCutEdges"].as_array().unwrap().len()>2);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        let component=&proof["components"][0];
        assert_eq!(component["topology"]["genusSum"],1);
        assert!(component["topology"]["boundaryLoops"].as_array().unwrap().is_empty());
        assert_eq!(component["decodedUvDistortion"]["charts"][0]["actualFaceCount"],32);
        assert_eq!(component["decodedUvDistortion"]["actualDecodedSeamEdges"],atlas["seamEdges"]);
        Ok(())
    }

    #[test]
    fn native_rgba_fields_are_actually_subdivided_and_reopened_without_source_appearance_rewrite()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"joints":[],"frame":"metered","lengthUnit":"m","materials":[{"id":"surface","base_color":[1.,1.,1.,1.]}],
            "components":[{"id":"colored-panel","material":0,
                "vertices":[[0.,0.,0.],[2.,0.,0.],[2.,1.,0.],[0.,1.,0.]],
                "triangles":[[0,1,2],[0,2,3]],"weights":[],"joint_indices":[],
                "colors":{"0":[[0.,0.,0.,1.],[1.,0.,0.,0.75],[1.,0.,0.5,0.5],[1.,1.,0.,0.25]],
                          "1":[[1.,0.125,0.,0.25],[0.,1.,0.,0.],[0.,0.875,1.,1.],[0.,0.,0.,0.75]]}}]});
        let requirements=json!({"components":[{
            "component":"colored-panel","targetEdgeLength":1.,"connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["shell","shell"],"uvMode":"recover"}]});
        let mut policy=policy();
        policy["splitRatio"]=json!(1.4);
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];let surface=&asset["components"][0];
        let inserted=surface["sourceVertexWeights"].as_array().unwrap().iter().position(|v|*v==json!([[0,0.5],[1,0.5]])).unwrap();
        assert_eq!(surface["colors"]["0"][inserted],json!([0.5,0.,0.,0.875]));
        assert_eq!(surface["colors"]["1"][inserted],json!([0.5,0.5625,0.,0.125]));
        assert_eq!(prepared["components"][0]["atlas"]["originalColorFieldsTransferred"],true);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        assert_eq!(proof["components"][0]["decodedVertexColorSets"],2);
        let mut wrong=asset.clone();
        wrong["components"][0]["colors"]["1"][inserted][3]=json!(0.875);
        let written=crate::owned_codec::encode(&codec,&json!({"actual":wrong}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        assert!(super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("differs from its pinned original native field"));
        Ok(())
    }

    #[test]
    fn actual_authored_tangent_basis_survives_rechart_and_only_constant_basis_subdivision()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"joints":[],"frame":"metered","lengthUnit":"m","materials":[{"id":"surface","base_color":[1.,1.,1.,1.]}],
            "components":[{"id":"directional-panel","material":0,
                "vertices":[[0.,0.,0.],[2.,0.,0.],[2.,1.,0.],[0.,1.,0.]],"uv":[[0.,0.],[1.,0.],[1.,1.],[0.,1.]],
                "triangles":[[0,1,2],[0,2,3]],"weights":[],"joint_indices":[],
                "normals":vec![[0.,0.,1.];4],
                "tangents":[[1.,0.,0.,1.],[1.,0.,0.,1.],[0.,1.,0.,-1.],[0.,1.,0.,-1.]]}]});
        let requirements=json!({"components":[{
            "component":"directional-panel","targetEdgeLength":1.,"connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["shell","shell"],"uvMode":"recover"}]});
        let mut policy=policy();
        policy["splitRatio"]=json!(1.4);
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];let surface=&asset["components"][0];
        let inserted=surface["sourceVertexWeights"].as_array().unwrap().iter().position(|v|*v==json!([[0,0.5],[1,0.5]])).unwrap();
        assert_eq!(surface["tangents"][inserted],json!([1.,0.,0.,1.]));
        assert_eq!(surface["uvCharts"][0]["uvSet"],1);
        assert!(surface["sourceVertexWeights"].as_array().unwrap().iter().all(|v|*v!=json!([[0,0.5],[2,0.5]])));
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        assert_eq!(proof["components"][0]["actualAuthoredNormalTangentBasisDecoded"],true);
        let mut wrong=asset.clone();
        wrong["components"][0]["tangents"][inserted][3]=json!(-1.);
        let written=crate::owned_codec::encode(&codec,&json!({"actual":wrong}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        assert!(super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("differs from its pinned original native field"));
        Ok(())
    }

    #[test]
    fn actual_corrective_fields_keep_authored_units_defaults_and_exact_decoded_morph_accessors()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"joints":[],"frame":"metered","lengthUnit":"m","materials":[{"id":"surface","base_color":[1.,1.,1.,1.]}],
            "components":[{"id":"corrective-panel","material":0,
                "vertices":[[0.,0.,0.],[2.,0.,0.],[2.,1.,0.],[0.,1.,0.]],
                "triangles":[[0,1,2],[0,2,3]],"weights":[],"joint_indices":[],
                "morph_targets":[{"positions":[[0.,0.,0.],[0.,0.,0.25],[0.,0.,0.5],[0.,0.,0.25]]}],"morph_weights":[0.375]}]});
        let requirements=json!({"components":[{
            "component":"corrective-panel","targetEdgeLength":1.,"connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["shell","shell"],"uvMode":"recover"}]});
        let mut policy=policy();
        policy["splitRatio"]=json!(1.4);
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];let surface=&asset["components"][0];
        let inserted=surface["sourceVertexWeights"].as_array().unwrap().iter().position(|v|*v==json!([[0,0.5],[1,0.5]])).unwrap();
        assert_eq!(surface["morphTargets"][0]["positions"][inserted],json!([0.,0.,0.125]));
        assert_eq!(surface["morphWeights"],json!([0.375]));
        assert_eq!(prepared["components"][0]["atlas"]["originalCorrectiveMorphFieldsRetained"],true);
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        assert_eq!(proof["components"][0]["actualDecodedCorrectiveMorphTargets"],1);
        assert_eq!(proof["components"][0]["defaultCorrectiveBindSurface"]["maximumDecodedBindDisplacementMetres"],json!(0.1875));
        assert_eq!(proof["components"][0]["defaultCorrectiveBindSurface"]["fullPosedOrArbitraryWeightQualification"],false);
        let mut wrong=asset.clone();
        wrong["components"][0]["morphTargets"][0]["positions"][inserted][2]=json!(0.1875);
        let written=crate::owned_codec::encode(&codec,&json!({"actual":wrong}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        assert!(super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("differs from its pinned original native field"));
        // A producer and the encoder can agree on the same malformed
        // coefficients. The independently evaluated active shape still
        // has to retain usable topology when its actual default is applied.
        let mut collapsed=asset.clone();
        let geometry=collapsed["components"][0]["vertices"].as_array().unwrap().iter()
            .map(|row|row.as_array().unwrap().iter().map(|x|-x.as_f64().unwrap()).collect::<Vec<_>>()).collect::<Vec<_>>();
        collapsed["components"][0]["morphTargets"][0]["positions"]=json!(geometry);
        collapsed["components"][0]["morphWeights"]=json!([1.]);
        let written=crate::owned_codec::encode(&codec,&json!({"actual":collapsed}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        assert!(super::super::verify_export(&collapsed,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("inadmissible actual/default corrective bind surface"));
        let mut direction=source;
        direction["components"][0]["normals"]=json!(vec![[0.,0.,1.];4]);
        direction["components"][0]["morph_targets"][0]["normals"]=json!([[0.,0.,0.],[0.,0.25,0.],[0.,0.5,0.],[0.,0.25,0.]]);
        let prepared=super::super::prepare(&direction,&requirements,&policy,&mut b,&cancel)?;
        let component=&prepared["asset"]["components"][0];
        // Never normalize a newly invented intermediate direction field.
        assert_eq!(component["vertices"].as_array().unwrap().len(),4);
        assert!(component["sourceVertexWeights"].as_array().unwrap().iter().all(|v|v.as_array().unwrap().len()==1));
        assert_eq!(component["morphTargets"][0]["normals"].as_array().unwrap().len(),4);
        Ok(())
    }

    #[test]
    fn actual_active_decoded_skin_correctives_measure_joint_hierarchy_and_reject_a_posed_collapse()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"frame":"metered","lengthUnit":"m","matrixConvention":"row-major","materials":[{"id":"surface","base_color":[1.,1.,1.,1.]}],
            "joints":[{"id":"root","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]},
                      {"id":"hinge","parent":0,"translation":[0.25,0.5,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}],
            "inverse_bind_matrices":[[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]],
                                     [[1.,0.,0.,0.125],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]],
            "components":[{"id":"corrective-skin","material":0,
                "vertices":[[0.,0.,0.],[2.,0.,0.],[2.,1.,0.],[0.,1.,0.]],"triangles":[[0,1,2],[0,2,3]],
                "weights":[[1.],[1.],[1.],[1.]],"joint_indices":[[0],[1],[1],[0]],
                "morphTargets":[{"positions":vec![[0.,0.,0.25];4]}],"morphWeights":[0.375]}]});
        let requirements=json!({"components":[{
            "component":"corrective-skin","targetEdgeLength":1.,"connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["shell","shell"],"uvMode":"recover"}]});
        let policy=policy();
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        let measured=&proof["components"][0]["defaultCorrectiveBindSurface"];
        assert_eq!(measured["state"],"observed-actual-decoded-default-skinned-corrective-surface");
        assert_eq!(measured["actualDecodedSkinPaletteUsed"],true);
        assert_eq!(measured["actualDecodedBoundsMetres"],json!([[0.,0.,0.09375],[2.375,1.5,0.09375]]));
        assert_eq!(measured["maximumDecodedWorldCorrectionMetres"],json!(0.09375));
        let mut collapsed=asset.clone();
        collapsed["joints"][1]["translation"]=json!([-2.125,0.,0.]);
        let written=crate::owned_codec::encode(&codec,&json!({"actual":collapsed}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        // Both actual corrective coefficients and actual skin data here
        // exactly match the producer. Only posed geometry exposes the
        // collapsed cross section, not any malformed source accessor.
        assert!(super::super::verify_export(&collapsed,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("inadmissible actual/default corrective posed surface"));
        Ok(())
    }

    #[test]
    fn cross_component_containment_uses_actual_conventional_world_representatives()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let source=json!({"joints":[],"frame":"metered","lengthUnit":"m","materials":[{"id":"surface","base_color":[1.,1.,1.,1.]}],
            "components":[{"id":"closed-shell","material":0,
                "nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[100.,0.,0.]},
                "vertices":[[0.,0.,0.],[4.,0.,0.],[0.,4.,0.],[0.,0.,4.]],
                "triangles":[[0,2,1],[0,1,3],[0,3,2],[1,2,3]],"uv":[[0.,0.],[1.,0.],[1.,1.],[0.,1.]],
                "weights":[],"joint_indices":[]},
                {"id":"inside-sheet","material":0,
                "nodeTransform":{"schema":"asterion.native-component-trs/1","translation":[100.,0.,0.]},
                "vertices":[[0.5,0.5,0.5],[1.,0.5,0.5],[0.5,1.,0.5]],"triangles":[[0,1,2]],
                "uv":[[0.,0.],[1.,0.],[0.,1.]],"weights":[],"joint_indices":[]}]});
        let requirements=json!({"components":[{
            "component":"closed-shell","targetEdgeLength":2.,"connectedComponents":1,"boundaryLoops":0,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["shell","shell","shell","shell"],"uvMode":"preserve"},
            {"component":"inside-sheet","targetEdgeLength":1.,"connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["sheet"],"uvMode":"preserve"}]});
        let mut policy=policy();
        policy["requireUniqueUV"]=json!(false);policy["requirePositiveUV"]=json!(false);
        let native=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&native["asset"];
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        assert_eq!(proof["crossComponentBoundaryObservation"]["state"],"no-boundary-intersection-observed");
        assert_eq!(proof["crossComponentContainmentObservation"]["relations"][0]["sourceComponentIndex"],1);
        assert_eq!(proof["crossComponentContainmentObservation"]["relations"][0]["location"],"inside");
        Ok(())
    }

    #[test]
    fn actual_corrective_default_scene_cannot_reuse_rest_only_clearance_certificate()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let component=|name:&str,z:f64|json!({"id":name,"material":0,
            "vertices":[[0.,0.,z],[2.,0.,z],[0.,1.,z]],"triangles":[[0,1,2]],"weights":[],"joint_indices":[]});
        let mut moving=component("corrective-sheet",0.);
        moving["morphTargets"]=json!([{"positions":vec![[0.,0.,1.];3]}]);
        moving["morphWeights"]=json!([1.]);
        let source=json!({"joints":[],"lengthUnit":"m","frame":"metered","materials":[{"id":"surface","base_color":[1.,1.,1.,1.]}],
            "components":[moving,component("reference-sheet",1.)]});
        let required=|name:&str|json!({"component":name,"targetEdgeLength":1.,"connectedComponents":1,"boundaryLoops":1,"genusSum":0,
            "protectedVertices":[],"featureEdges":[],"faceLabels":["sheet"],"uvMode":"recover"});
        let mut requirements=json!({"components":[required("corrective-sheet"),required("reference-sheet")]});
        let policy=policy();
        let prepared=super::super::prepare(&source,&requirements,&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let proof=super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)?;
        assert_eq!(proof["crossComponentBoundaryObservation"]["state"],"no-boundary-intersection-observed");
        assert_eq!(proof["actualDecodedDefaultScene"]["boundaryObservation"]["state"],"interaction-observed");
        requirements["boundaryClearances"]=json!([{"firstComponent":"corrective-sheet","secondComponent":"reference-sheet",
            "minimumDistanceMetres":0.5}]);
        assert!(super::super::verify_export(asset,&decoded,&requirements,&policy,&mut b,&cancel)
            .unwrap_err().to_string().contains("actual boundary clearance at least 0.5 m is not established"));
        Ok(())
    }

    #[test]
    fn conformal_fallback_solves_actual_curved_faces_with_positive_uv()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<27);let mut policy=Policy::read(&policy())?;
        policy.stretch=1.3;policy.area_ratio=1.3;
        let points=[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.],[0.5,0.5,0.25]];
        let faces=[[0,1,4],[1,2,4],[2,3,4],[3,0,4]];
        let (uv,steps,actual)=intrinsic::conformal(&points,&faces,&[0,1,2,3],&policy,&mut b,&c)?
            .ok_or("E_FIXTURE: actual curved disk solve")?;
        assert!(steps>0&&actual<1e-8);
        let (stretch,area_ratio)=admission(&faces,&uv,&points,&policy,&mut b,&c)?
            .ok_or("E_FIXTURE: independently observed curved atlas quality")?;
        assert!(stretch<1.3&&area_ratio<1.3);
        Ok(())
    }
}
