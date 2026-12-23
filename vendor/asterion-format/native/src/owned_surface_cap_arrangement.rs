//! Constrained exact polygon-domain triangulation of planar sections with
//! holes or disjoint islands. Even/odd chord membership is evaluated at
//! an exact midpoint, and actual edge incidence closes the arrangement.
use super::{between,meets,Flat};
use crate::{native_geometry::{orientation_2d,planar_midpoint_domain},owned_inference::Budget,Result};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Edge=[usize;2];
fn key([a,z]:Edge)->Edge{[a.min(z),a.max(z)]}
fn clash(one:Edge,two:Edge,points:&[Flat],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let [a,z]=one;let [p,q]=two;
    if key(one)==key(two){return Ok(true);}
    for (common,other) in [(a,z),(z,a)]{
        let far=if p==common{Some(q)}else if q==common{Some(p)}else{None};
        if let Some(far)=far{
            let [m,u,v]=[points[common],points[other],points[far]];
            return Ok(orientation_2d([m,u,v],b,c)?==Ordering::Equal&&(between(m,u,v)||between(m,v,u)));
        }
    }
    meets(points[a],points[z],points[p],points[q],b,c)
}
fn half(a:Flat,v:Flat)->bool{v[1]<a[1]||v[1]==a[1]&&v[0]<a[0]}
fn angle(at:usize,one:usize,two:usize,points:&[Flat],b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
    let [at,one,two]=[points[at],points[one],points[two]];
    let (a,z)=(half(at,one),half(at,two));
    if a!=z{return Ok(a.cmp(&z));}
    let order=orientation_2d([at,one,two],b,c)?;
    if order==Ordering::Equal{return Err("E_TOPOLOGY: two arrangement halfedges occupy the same incident ray".into());}
    Ok(order.reverse())
}

pub(super) fn triangulate(points:&[Flat],rings:&[(usize,usize)],maximum_candidates:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;3]>>{
    let n=points.len();
    let mut boundary=Vec::<Edge>::new();boundary.try_reserve_exact(n)?;
    let mut occupied=0usize;
    for &(start,end) in rings{
        if start!=occupied||end>n||end.saturating_sub(start)<3{return Err("E_SCOPE: exact planar trim boundary partition".into());}
        for i in start..end{boundary.push([i,if i+1==end{start}else{i+1}]);}
        occupied=end;
    }
    if boundary.len()!=n||n<3{return Err("E_SCOPE: actual planar trim ring incidence".into());}
    let total_candidates=n.checked_mul(n.saturating_sub(1)).ok_or("E_LIMIT: planar cut chord count")?/2;
    if total_candidates.saturating_sub(boundary.len())>maximum_candidates{
        return Err("E_LIMIT: actual planar arrangement chord enumeration exceeds its signed grant".into());
    }
    let edges_limit=n.checked_mul(3).ok_or("E_LIMIT: actual planar edge limit")?;
    let extent=u64::try_from(n)?.checked_mul(384)
        .and_then(|v|v.checked_add(u64::try_from(edges_limit).ok()?.checked_mul(768)?))
        .ok_or("E_LIMIT: bounded arrangement edge incidence and sweep storage")?;
    b.reserve(extent)?;
    let mut original=BTreeMap::new();let mut edges=BTreeSet::<Edge>::new();
    for (i,&e) in boundary.iter().enumerate(){
        b.charge(6,c)?;
        if points[e[0]]==points[e[1]]||original.insert(key(e),e).is_some(){
            return Err("E_TOPOLOGY: actual planar cap boundary edge is zero or repeated".into());
        }
        for &earlier in &boundary[..i]{
            if clash(e,earlier,points,b,c)?{return Err("E_TOPOLOGY: planar cap sections intersect or share coincident edge points".into());}
        }
        edges.insert(key(e));
    }
    for a in 0..n{for z in a+1..n{
        b.charge(8,c)?;
        let chord=[a,z];
        if edges.contains(&chord){continue;}
        let mut blocked=false;
        for &edge in &edges{if clash(chord,edge,points,b,c)?{blocked=true;break;}}
        if !blocked&&planar_midpoint_domain(points,&boundary,chord,b,c)?==Some(true){
            if edges.len()>=edges_limit{return Err("E_INVARIANT: arrangement exceeded planar graph incidence".into());}
            edges.insert(chord);
        }
    }}
    let mut outgoing=vec![Vec::<usize>::new();n];
    for &[a,z] in &edges{outgoing[a].push(z);outgoing[z].push(a);}
    for (source,neighbors) in outgoing.iter_mut().enumerate(){
        // Fallible exact insertion order bounds cancellations, unlike a
        // scalar atan2 that can silently coalesce near-collinear rays.
        for right in 1..neighbors.len(){
            let mut j=right;
            while j>0&&angle(source,neighbors[j-1],neighbors[j],points,b,c)?==Ordering::Greater{
                neighbors.swap(j-1,j);j-=1;
            }
        }
    }
    let mut visited=BTreeSet::new();let mut tris=Vec::new();tris.try_reserve_exact(edges_limit)?;
    for &edge in &edges{for initial in [edge,[edge[1],edge[0]]]{
        if visited.contains(&initial){continue;}
        let mut current=initial;
        let mut cycle=Vec::new();let mut outside=false;let mut directed_interior=false;let mut chords=false;
        loop{
            b.charge(12,c)?;
            if !visited.insert(current){return Err("E_TOPOLOGY: independently enumerated arrangement face loops merge".into());}
            cycle.push(current[0]);
            if let Some(&oriented)=original.get(&key(current)){
                if oriented==current{directed_interior=true;}else{outside=true;}
            }else{chords=true;}
            let [a,z]=current;
            let order=&outgoing[z];let previous=order.iter().position(|v|*v==a).ok_or("E_BINDING: exact reverse arrangement edge")?;
            b.charge(u64::try_from(order.len())?,c)?;
            current=[z,order[(previous+order.len()-1)%order.len()]];
            if current==initial{break;}
        }
        if outside{
            if directed_interior||chords{return Err("E_TOPOLOGY: a side boundary points into a hole or carries contradictory cap orientation".into());}
            continue;
        }
        if cycle.len()!=3{return Err("E_UNIDENTIFIED: exact chord arrangement did not fully triangulate the authorized solid section".into());}
        let triangle=[cycle[0],cycle[1],cycle[2]];
        if orientation_2d(triangle.map(|i|points[i]),b,c)?!=Ordering::Greater{
            return Err("E_TOPOLOGY: actual cap face arrangement does not face the removed half-space".into());
        }
        tris.push(triangle);
    }}
    if tris.is_empty()||visited.len()!=edges.len()*2{return Err("E_TOPOLOGY: actual planar triangulation left a halfedge unobserved".into());}
    Ok(tris)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_planar_arrangement_preserves_a_hole_and_a_disjoint_island(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let points=[[0.,0.],[8.,0.],[8.,8.],[0.,8.],
            [2.,2.],[2.,6.],[6.,6.],[6.,2.],
            [10.,0.],[12.,0.],[12.,2.],[10.,2.]];
        let faces=triangulate(&points,&[(0,4),(4,8),(8,12)],100,&mut b,&c).unwrap();
        assert_eq!(faces.len(),10);
        let hole=[4.,4.];
        for f in faces{
            let [a,z,q]=f.map(|i|points[i]);
            assert!([[a,z,hole],[z,q,hole],[q,a,hole]].into_iter().any(|v|
                orientation_2d(v,&mut b,&c).unwrap()==Ordering::Less));
        }
    }
}
