//! Registered single-sheet geometry shared by independent ordinary Character
//! reconstruction and bare/equipped comparison. Candidates are proposed only
//! from fitting meshes. The calling operation separately replays held-out rays.
use crate::{native_geometry::{orientation_2d,Bvh,Interval,Ray},owned_inference::Budget,Result};
use std::{cmp::Ordering,collections::BTreeMap,sync::atomic::AtomicBool};
#[path="owned_character_bare_overlap_certificate.rs"]pub(crate) mod compatibility;
type Point=[f64;3];
pub(crate) const MAX_VIEWS:usize=8;
#[derive(Clone,Copy)]
pub(crate) struct Sample{pub point:Point,pub low:f64,pub high:f64,pub mask:u16,
    pub source:[Option<usize>;MAX_VIEWS],pub originals:[Option<Point>;MAX_VIEWS]}

pub(crate) fn direction(banks:&[Vec<[Point;3]>],b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,bool)>>{
    let mut scores=[0f64;3];let mut signs=[0i8;3];let mut rejected=[false;3];
    for bank in banks{for points in bank{
        for axis in 0..3{
            if rejected[axis]{continue;}
            b.charge(52,c)?;
            let (u,v)=((axis+1)%3,(axis+2)%3);
            // A globally small projected area is not a disambiguator. Every
            // individual measured face must preserve one directed chart.
            let ord=orientation_2d(points.map(|p|[p[u],p[v]]),b,c)?;
            let sign=match ord{Ordering::Less=>-1,Ordering::Greater=>1,Ordering::Equal=>0};
            if sign==0||signs[axis]!=0&&signs[axis]!=sign{rejected[axis]=true;continue;}
            signs[axis]=sign;
            let x=points[1][u]-points[0][u];let y=points[1][v]-points[0][v];
            let a=points[2][u]-points[0][u];let z=points[2][v]-points[0][v];
            scores[axis]+=(x*z-y*a).abs();
        }
    }}
    Ok((0..3).filter(|&i|!rejected[i]&&signs[i]!=0&&scores[i].is_finite())
        .max_by(|&a,&z|scores[a].total_cmp(&scores[z]).then_with(||z.cmp(&a)))
        .map(|axis|(axis,signs[axis]>0)))
}
pub(crate) type ChartEdge=[[f64;2];2];
/// Establish an injective projected simplicial support and retain every
/// actual boundary edge, including hole boundaries. This lets a bounded
/// enclosed-footprint proof reject a tiny gap even between sample rays.
pub(crate) fn projected_boundary(bank:&[[Point;3]],axis:usize,forward:bool,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<ChartEdge>,usize)>>{
    let (u,v)=((axis+1)%3,(axis+2)%3);
    b.reserve(u64::try_from(bank.len())?.checked_mul(880).ok_or("E_LIMIT: exact projected source incidence")?)?;
    let mut ids=BTreeMap::new();let mut points=Vec::new();let mut edge_counts=BTreeMap::new();let mut faces=Vec::new();
    for triangle in bank{
        let p=triangle.map(|p|[p[u],p[v]]);
        if orientation_2d(p,b,c)?!=if forward{Ordering::Greater}else{Ordering::Less}{return Ok(None);}
        let mut indices=[0;3];
        for i in 0..3{
            let q=p[i];let key=q.map(|f|if f==0.{0}else{f.to_bits()});
            if let Some(&(index,world_depth))=ids.get(&key){
                if world_depth!=triangle[i][axis]{return Ok(None);}
                indices[i]=index;
            }else{
                indices[i]=points.len();points.push(q);ids.insert(key,(indices[i],triangle[i][axis]));
            }
        }
        for i in 0..3{
            let mut k=[indices[i],indices[(i+1)%3]];k.sort_unstable();
            let entry=edge_counts.entry(k).or_insert(0usize);*entry+=1;
            if *entry>2{return Ok(None);}
        }
        faces.push(indices);
    }
    let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|j|[points[j][0],points[j][1],0.])),b,c)?;
    let (tested,issues)=tree.surface_intersections(&faces,maximum,1,b,c)?;
    let held=tree.resident_bytes();drop(tree);b.release(held);
    if !issues.is_empty(){return Ok(None);}
    Ok(Some((edge_counts.into_iter().filter_map(|(edge,n)|(n==1).then(||edge.map(|i|points[i]))).collect(),tested)))
}

pub(crate) fn covered_footprint(tri:[[f64;2];3],edge_bank:&[ChartEdge],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let bounds=|i:usize|[tri.iter().map(|p|p[i]).fold(f64::INFINITY,f64::min),
        tri.iter().map(|p|p[i]).fold(f64::NEG_INFINITY,f64::max)];
    let [x,y]=[bounds(0),bounds(1)];
    for edge in edge_bank{
        b.charge(32,c)?;
        if edge[0][0].max(edge[1][0])<x[0]||edge[0][0].min(edge[1][0])>x[1]||
            edge[0][1].max(edge[1][1])<y[0]||edge[0][1].min(edge[1][1])>y[1]{continue;}
        // Separating-axis theorem for a segment and the convex triangle.
        // Exact signs are needed; a possible touch is not coverage proof.
        let mut separate=false;
        for i in 0..3{
            let a=tri[i];let z=tri[(i+1)%3];let interior=orientation_2d([a,z,tri[(i+2)%3]],b,c)?;
            if interior==Ordering::Equal{return Ok(false);}
            let side_a=orientation_2d([a,z,edge[0]],b,c)?;let side_z=orientation_2d([a,z,edge[1]],b,c)?;
            if side_a==side_z&&side_a==interior.reverse(){separate=true;break;}
        }
        if !separate{
            let signs=[orientation_2d([edge[0],edge[1],tri[0]],b,c)?,
                orientation_2d([edge[0],edge[1],tri[1]],b,c)?,
                orientation_2d([edge[0],edge[1],tri[2]],b,c)?];
            separate=signs[0]!=Ordering::Equal&&signs[1]==signs[0]&&signs[2]==signs[0];
        }
        if !separate{return Ok(false);}
    }
    Ok(true)
}
pub(crate) fn sample(ray:Ray,support:&[Bvh],axis:usize,limit:f64,conflict:&mut bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Sample>>{
    let mut source=[None;MAX_VIEWS];let mut originals=[None;MAX_VIEWS];let mut mask=0u16;
    let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;
    let mut singleton=0.;
    for (i,tree) in support.iter().enumerate(){
        let Some(hit)=tree.closest(ray,Interval::open(0.,f64::INFINITY),&[],b,c)? else{continue;};
        // Reject this sample and keep its conflict in the local footprint
        // ledger. A contradictory original cannot become a hidden bridge.
        if !hit.front_facing||tree.closest(ray,Interval::open(hit.parameter_bounds[1],f64::INFINITY),&[],b,c)?.is_some(){
            *conflict=true;return Ok(None);
        }
        low=low.min(hit.position_bounds[axis][0]);high=high.max(hit.position_bounds[axis][1]);singleton=hit.position[axis];
        mask|=1<<i;source[i]=Some(hit.index);originals[i]=Some(hit.position);
    }
    if mask==0{return Ok(None);}
    if high-low>limit{*conflict=true;return Ok(None);}
    let mut point=ray.origin;point[axis]=if mask.count_ones()==1{singleton}else{low+(high-low)*0.5};
    Ok(Some(Sample{point,low,high,mask,source,originals}))
}
