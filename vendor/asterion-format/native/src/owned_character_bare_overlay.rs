//! Exact common refinement of two independently measured planar charts.
//! A split adds only incidence on existing original material triangles;
//! it may not invent unobserved geometry or round a crossing off its plane.
use crate::{native_geometry::{exact_planar_partition,Bvh,RationalPlane,RationalVertex},owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

const MAX_SOURCE_FACES:usize=4096;
const MAX_LINES:usize=512;
const MAX_POLYGONS:usize=16_384;
const MAX_VERTICES:usize=32_768;
pub(crate) type MetricPosition=[u64;3];
fn exact_point(point:MetricPosition)->[f64;3]{point.map(f64::from_bits)}
#[derive(Clone,Copy)]struct Witness{side:usize,face:usize}
struct Grant{initial:usize,remaining:usize}
impl Grant{
    fn take(&mut self,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        b.charge(u64::try_from(steps)?.checked_mul(24).ok_or("E_LIMIT: exact overlay work charge")?,c)?;
        if let Some(left)=self.remaining.checked_sub(steps){self.remaining=left;Ok(true)}else{Ok(false)}
    }
}
fn intern(v:RationalVertex,vertices:&mut Vec<RationalVertex>,known:&mut BTreeMap<RationalVertex,usize>,b:&mut Budget)->Result<Option<usize>>{
    if let Some(&at)=known.get(&v){return Ok(Some(at));}
    if vertices.len()==MAX_VERTICES{return Ok(None);}
    b.reserve(v.resident_bytes()?.checked_mul(2).and_then(|n|n.checked_add(192)).ok_or("E_LIMIT: exact measured overlay vertices")?)?;
    let at=vertices.len();vertices.push(v.clone());known.insert(v,at);Ok(Some(at))
}
struct PlaneBank{
    axis:usize,orientation:Ordering,side_mask:u16,source:Vec<([usize;3],Witness)>,
}
struct Region{axis:usize,orientation:Ordering,corners:Vec<usize>,witness:Witness}
fn canonical(triangle:[usize;3])->[usize;3]{
    let at=if triangle[0]<=triangle[1]&&triangle[0]<=triangle[2]{0}
        else if triangle[1]<=triangle[2]{1}else{2};
    [triangle[at],triangle[(at+1)%3],triangle[(at+2)%3]]
}
fn triangulate(mut polygon:Vec<usize>,vertices:&[RationalVertex],axis:usize,normal:Ordering,
    grant:&mut Grant,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<[usize;3]>>>{
    if polygon.len()<3{return Ok(None);}
    b.reserve(u64::try_from(polygon.len())?.checked_mul(96).ok_or("E_LIMIT: retained source polygon triangulation")?)?;
    let mut result=Vec::new();
    // All cells are convex. Choose the lowest exact interned corner among
    // positive ears, excluding an ear whose removal collapses the rest.
    // Keeping collinear boundary points avoids a fabricated T-junction.
    while polygon.len()>3{
        let n=polygon.len();
        let mut selected=None;
        for i in 0..n{
            if !grant.take(1,b,c)?{return Ok(None);}
            let tri=[polygon[(i+n-1)%n],polygon[i],polygon[(i+1)%n]];
            if RationalVertex::orientation(&vertices[tri[0]],&vertices[tri[1]],&vertices[tri[2]],axis,b,c)?!=normal{continue;}
            let mut remains=false;
            for &point in &polygon{
                if point==tri[1]||tri[0]==point||tri[2]==point{continue;}
                if !grant.take(1,b,c)?{return Ok(None);}
                if RationalVertex::orientation(&vertices[tri[0]],&vertices[tri[2]],&vertices[point],axis,b,c)?==normal{
                    remains=true;break;
                }
            }
            if remains&&selected.is_none_or(|(old,_)|polygon[i]<polygon[old]){selected=Some((i,tri));}
        }
        let Some((i,tri))=selected else{return Ok(None);};
        result.push(canonical(tri));polygon.remove(i);
    }
    let tri:[usize;3]=polygon.try_into().map_err(|_|"E_BINDING: exact remaining source polygon triangle")?;
    if RationalVertex::orientation(&vertices[tri[0]],&vertices[tri[1]],&vertices[tri[2]],axis,b,c)?!=normal{return Ok(None);}
    result.push(canonical(tri));Ok(Some(result))
}

fn side_cells(source:[usize;3],planes:&BTreeSet<RationalPlane>,vertices:&mut Vec<RationalVertex>,
    known:&mut BTreeMap<RationalVertex,usize>,grant:&mut Grant,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Vec<usize>>>>{
    b.reserve(256)?;
    let mut polygons=vec![source.to_vec()];
    for plane in planes{
        let mut split=Vec::new();
        for polygon in polygons{
            if !grant.take(polygon.len(),b,c)?{return Ok(None);}
            let side=polygon.iter().map(|&i|plane.side(&vertices[i],b,c)).collect::<Result<Vec<_>>>()?;
            if !side.contains(&Ordering::Less)||!side.contains(&Ordering::Greater){split.push(polygon);continue;}
            b.reserve(u64::try_from(polygon.len()+2)?.checked_mul(64).and_then(|n|n.checked_add(256))
                .ok_or("E_LIMIT: retained exact measured overlay split polygons")?)?;
            let (mut left,mut right)=(Vec::new(),Vec::new());
            for i in 0..polygon.len(){
                let v=polygon[i];let j=(i+1)%polygon.len();
                if side[i]!=Ordering::Greater{left.push(v);}
                if side[i]!=Ordering::Less{right.push(v);}
                if side[i]!=Ordering::Equal&&side[j]!=Ordering::Equal&&side[i]!=side[j]{
                    if !grant.take(1,b,c)?{return Ok(None);}
                    let cut=RationalVertex::cut(&vertices[v],&vertices[polygon[j]],plane,b,c)?;
                    let Some(at)=intern(cut,vertices,known,b)?else{return Ok(None);};
                    left.push(at);right.push(at);
                }
            }
            if left.len()<3||right.len()<3{return Ok(None);}
            split.push(left);split.push(right);
            if split.len()>MAX_POLYGONS{return Ok(None);}
        }
        polygons=split;
    }
    Ok(Some(polygons))
}

/// Conform cuts at the boundary between two supporting planes, without
/// moving either plane or extending them as a replacement surface. Every
/// inserted corner was already produced from an original exact domain.
fn conform(polygon:&[usize],points:&[[f64;3]],bounds:&[[Range;3]],vertices:&[RationalVertex],grant:&mut Grant,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<usize>>>{
    let mut output=Vec::new();
    for i in 0..polygon.len(){
        let a=polygon[i];let z=polygon[(i+1)%polygon.len()];
        let axis=(0..3).max_by(|&k,&j|(points[a][k]-points[z][k]).abs().total_cmp(&(points[a][j]-points[z][j]).abs()))
            .ok_or("E_INVARIANT: actual planar seam coordinate")?;
        let order=vertices[a].axis_compare(&vertices[z],axis,b,c)?;
        if order==Ordering::Equal{return Ok(None);}
        if !grant.take(points.len(),b,c)?{return Ok(None);}
        let mut interior=Vec::new();
        for (candidate,q) in bounds.iter().enumerate(){
            if candidate==a||candidate==z{continue;}
            if (0..3).any(|k|q[k].high<bounds[a][k].low.min(bounds[z][k].low)
                ||q[k].low>bounds[a][k].high.max(bounds[z][k].high)){continue;}
            if !grant.take(2,b,c)?{return Ok(None);}
            if vertices[a].axis_compare(&vertices[candidate],axis,b,c)?!=order
                ||vertices[candidate].axis_compare(&vertices[z],axis,b,c)?!=order{continue;}
            for offset in 1..=2{
                if !grant.take(1,b,c)?{return Ok(None);}
                let dropped=(axis+offset)%3;
                if RationalVertex::orientation(&vertices[a],&vertices[z],&vertices[candidate],dropped,b,c)?!=Ordering::Equal{
                    break;
                }
                if offset==2{b.reserve(64)?;interior.push(candidate);}
            }
        }
        let n=u64::try_from(interior.len())?;
        b.charge(n.checked_mul(u64::from(u64::BITS-n.leading_zeros())+1)
            .ok_or("E_LIMIT: retained exact conformed boundary sort work")?,c)?;
        interior.sort_unstable_by(|&i,&j|{let present=points[i][axis].total_cmp(&points[j][axis]);
            if order==Ordering::Less{present}else{present.reverse()}});
        for i in 1..interior.len(){
            let mut j=i;
            while j>0{
                if !grant.take(1,b,c)?{return Ok(None);}
                let compare=vertices[interior[j-1]].axis_compare(&vertices[interior[j]],axis,b,c)?;
                if compare==order{break;}
                if compare==Ordering::Equal{return Ok(None);}
                interior.swap(j-1,j);j-=1;
            }
        }
        b.reserve(64)?;output.push(a);output.extend(interior);
    }
    Ok(Some(output))
}

pub(crate) struct Refined{
    pub points:Vec<[f64;3]>,pub faces:Vec<[usize;3]>,pub provenance:Vec<Vec<(usize,usize,bool)>>,
    pub rational:Value,pub shared:usize,pub extension:usize,pub planes:usize,pub common_planes:usize,
    pub pairs:usize,pub work:usize,
}

pub(crate) fn refine(inputs:&[&[[MetricPosition;3]]],maximum:usize,projection_tolerance:f64,
    require_unique_extension:bool,source_face_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Refined>>{
    if !(2..=8).contains(&inputs.len())||inputs.iter().any(|v|v.is_empty())||
        inputs.iter().map(|v|v.len()).sum::<usize>()>source_face_limit.min(MAX_SOURCE_FACES)||maximum==0{return Ok(None);}
    let result=b.with_live_scope(|b|->Result<Option<Refined>>{
        let mut grant=Grant{initial:maximum,remaining:maximum};
        let mut groups=BTreeMap::<RationalPlane,PlaneBank>::new();
        let mut vertices=Vec::new();let mut known=BTreeMap::new();
        let mut input=BTreeMap::<MetricPosition,usize>::new();
        for (side,chart) in inputs.iter().enumerate(){
            for (face,&tri) in chart.iter().enumerate(){
                if !grant.take(4,b,c)?{return Ok(None);}
                let actual=tri.map(exact_point);
                let plane=RationalPlane::from_triangle(actual,b,c)?;
                let (axis,_)=plane.dominant();
                let project=|p:[f64;3]|[p[(axis+1)%3],p[(axis+2)%3]];
                let orientation=crate::native_geometry::orientation_2d(actual.map(project),b,c)?;
                if orientation==Ordering::Equal{return Ok(None);}
                let mut ids=[0usize;3];
                for k in 0..3{
                    if !input.contains_key(&tri[k]){
                        let value=RationalVertex::from_binary64(actual[k],b,c)?;
                        let Some(at)=intern(value,&mut vertices,&mut known,b)?else{return Ok(None);};
                        b.reserve(128)?;input.insert(tri[k],at);
                    }
                    ids[k]=input[&tri[k]];
                }
                if !groups.contains_key(&plane){
                    b.reserve(plane.resident_bytes()?.checked_add(256).ok_or("E_LIMIT: retained original plane authority")?)?;
                }
                let group=groups.entry(plane).or_insert_with(||PlaneBank{axis,orientation,side_mask:0,source:Vec::new()});
                if group.orientation!=orientation{return Ok(None);}
                group.side_mask|=1u16<<side;
                b.reserve(128)?;group.source.push((ids,Witness{side,face}));
            }
        }
        let shared_planes=groups.values().filter(|group|group.side_mask.count_ones()>1).count();
        if shared_planes==0{return Ok(None);}
        let mut regions=Vec::new();
        for (plane,bank) in &groups{
            let mut lines=BTreeSet::new();
            if bank.side_mask.count_ones()>1{
                for &(_,witness) in &bank.source{
                    let tri=inputs[witness.side][witness.face].map(exact_point);
                    for k in 0..3{
                        if !grant.take(1,b,c)?{return Ok(None);}
                        let partition=plane.edge_partition([tri[k],tri[(k+1)%3]],b,c)?;
                        if !lines.contains(&partition){
                            if lines.len()==MAX_LINES{return Ok(None);}
                            b.reserve(partition.resident_bytes()?.checked_add(192).ok_or("E_LIMIT: retained measured overlay partition lines")?)?;
                            lines.insert(partition);
                        }
                    }
                }
            }
            for &(source,witness) in &bank.source{
                let Some(cells)=side_cells(source,&lines,&mut vertices,&mut known,&mut grant,b,c)?else{return Ok(None);};
                for corners in cells{
                    b.reserve(256)?;
                    regions.push(Region{axis:bank.axis,orientation:bank.orientation,corners,witness});
                    if regions.len()>MAX_POLYGONS{return Ok(None);}
                }
            }
        }
        let mut positions=Vec::new();positions.try_reserve_exact(vertices.len())?;
        let mut outward=Vec::new();outward.try_reserve_exact(vertices.len())?;
        let mut shown=BTreeSet::new();let mut maximum_error=0.0f64;
        for v in &vertices{
            if !grant.take(1,b,c)?{return Ok(None);}
            let (point,bounds)=v.presentation(b,c)?;
            let mut error=Range::exact(0.);
            for k in 0..3{
                if bounds[k]==[point[k];2]{continue;}
                let delta=Range::interval(bounds[k][0],bounds[k][1]).sub(Range::exact(point[k]));
                if !delta.defined{return Ok(None);}
                error=error.add(Range::exact(delta.low.abs().max(delta.high.abs())));
            }
            if !error.defined||error.high>projection_tolerance||!shown.insert(point.map(|v|if v==0.{0}else{v.to_bits()})){
                return Ok(None);
            }
            maximum_error=maximum_error.max(error.high);
            positions.push(point);
            outward.push(bounds.map(|[lo,hi]|Range::interval(lo,hi)));
        }
        let rounded=maximum_error>0.;
        let mut output=BTreeMap::<[usize;3],Vec<Witness>>::new();
        let mut assignments=BTreeMap::<(usize,usize),Vec<[usize;3]>>::new();
        for region in regions{
            let Some(conformed)=conform(&region.corners,&positions,&outward,&vertices,&mut grant,b,c)?else{return Ok(None);};
            let Some(children)=triangulate(conformed,&vertices,region.axis,region.orientation,&mut grant,b,c)?else{return Ok(None);};
            for child in children{
                if !grant.take(1,b,c)?{return Ok(None);}
                b.reserve(256)?;
                let sources=output.entry(child).or_default();
                if sources.iter().any(|r|r.side==region.witness.side){return Ok(None);}
                sources.push(region.witness);
                assignments.entry((region.witness.side,region.witness.face)).or_default().push(child);
            }
        }
        let mut joins=[0u16;8];let mut shared=0;
        for entries in output.values(){
            if !grant.take(entries.len(),b,c)?{return Ok(None);}
            let mask=entries.iter().fold(0u16,|mask,entry|mask|(1u16<<entry.side));
            if entries.len()>1{shared+=1;for entry in entries{joins[entry.side]|=mask;}}
        }
        let extension=output.len()-shared;
        if shared==0||require_unique_extension&&extension==0{return Ok(None);}
        let mut reached=1u16;
        for _ in inputs{
            reached=joins.iter().enumerate().fold(reached,|out,(i,join)|if out&(1u16<<i)!=0{out|*join}else{out});
        }
        if reached!=(1u16<<inputs.len())-1{return Ok(None);}
        for ((side,face),children) in &assignments{
            if !grant.take(children.len().saturating_add(1),b,c)?{return Ok(None);}
            let original=inputs[*side][*face];
            let source=original.map(exact_point);
            b.reserve(u64::try_from(children.len())?.checked_mul(96).ok_or("E_LIMIT: measured planar source partition proof")?)?;
            if rounded{
                let parent=original.map(|p|&vertices[input[&p]]);
                let plane=RationalPlane::from_triangle(source,b,c)?;
                let partition=children.iter().map(|row|row.map(|i|&vertices[i])).collect::<Vec<_>>();
                if !RationalVertex::exact_partition(parent,&partition,&plane,b,c)?{return Ok(None);}
            }else{
                let partition=children.iter().map(|row|row.map(|i|positions[i])).collect::<Vec<_>>();
                if !exact_planar_partition(source,&partition,b,c)?{return Ok(None);}
            }
        }
        let mut retained=BTreeMap::new();let mut geometry=Vec::new();let mut faces=Vec::new();
        for tri in output.keys(){
            if !grant.take(1,b,c)?{return Ok(None);}
            faces.push(tri.map(|at|*retained.entry(at).or_insert_with(||{let i=geometry.len();geometry.push(positions[at]);i})));
        }
        let mut rational=Value::Null;
        if rounded{
            let mut bounds=vec![[Range::exact(0.);3];geometry.len()];
            let mut witness=vec![Value::Null;geometry.len()];
            b.reserve(u64::try_from(geometry.len())?.checked_mul(768).ok_or("E_LIMIT: exact rational body overlay source map")?)?;
            for (&exact,&portable) in &retained{
                bounds[portable]=outward[exact];witness[portable]=vertices[exact].wire(b,c)?;
            }
            let allowance=grant.remaining;
            if allowance==0||!crate::owned_mechanics::verify_directed_shell_cell(&bounds,&faces,allowance,&mut grant.remaining,b,c)?{
                return Ok(None);
            }
            rational=json!({"schema":"asterion.character-exact-rational-chart-refinement/1","exactVertices":witness,
                "maximumPortableProjectionErrorMetres":maximum_error,"completeDirectedShellProof":true});
        }
        if grant.remaining==0{return Ok(None);}
        let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|p|geometry[p])),b,c)?;
        let (pairs,crossings)=match tree.surface_intersections(&faces,grant.remaining,1,b,c){
            Ok(v)=>v,
            Err(e) if e.to_string().starts_with("E_LIMIT: complete surface intersection proof exceeds its admitted pair bound")=>return Ok(None),
            Err(e)=>return Err(e),
        };
        if !crossings.is_empty()||!grant.take(pairs,b,c)?{return Ok(None);}
        let mut provenance=Vec::new();
        for (tri,sources) in output{
            let mut actual=Vec::new();
            for source in sources{
                b.charge(96,c)?;b.reserve(96)?;
                let from=inputs[source.side][source.face].map(exact_point);
                let actual_points=tri.map(|id|positions[id]);
                let direct=(0..3).any(|k|actual_points==[from[k],from[(k+1)%3],from[(k+2)%3]]);
                actual.push((source.side,source.face,direct));
            }
            provenance.push(actual);
        }
        Ok(Some(Refined{points:geometry,faces,provenance,rational,shared,extension,planes:groups.len(),
            common_planes:shared_planes,pairs,work:grant.initial-grant.remaining}))
    })?;
    if let Some(value)=&result{
        let proof=crate::native_program::value_bytes(&value.rational,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let references=value.provenance.iter().try_fold(0usize,|sum,row|sum.checked_add(row.len()).ok_or("E_LIMIT: exact original fold references"))?;
        let geometry=value.points.len().checked_add(value.faces.len()).and_then(|n|n.checked_add(references))
            .ok_or("E_LIMIT: emitted exact folded proof")?;
        b.reserve(proof.checked_add(u64::try_from(geometry)?.checked_mul(96).ok_or("E_LIMIT: exact retained fold geometry")?)
            .ok_or("E_LIMIT: exact folded proof and live provenance")?)?;
    }
    Ok(result)
}
