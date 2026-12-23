//! Exact source-solid clipping for native finite-volume column occupancy.
//! The caller supplies an already verified outward convex shell. All cuts,
//! support-face ordering and cap incidence are exact rational. Volume is
//! independently accumulated in directed binary64 intervals after clipping;
//! no rounded presentation polygon decides which column owns liquid volume.
use super::*;
use crate::native_geometry::{RationalPlane,RationalVertex,Triangle};
use std::cmp::Ordering;
use std::collections::BTreeSet;

type Polygon=Vec<RationalVertex>;
type Shell=Vec<Polygon>;

#[derive(Clone,Copy,Debug,PartialEq)]
pub(in super::super::super) struct Column{pub axes:[usize;2],pub extents:[[f64;2];2]}
impl Column {
    fn check(&self)->Result<()> {
        if self.axes[0]>=3||self.axes[1]>=3||self.axes[0]==self.axes[1]||self.extents.iter().any(|r|
            !r[0].is_finite()||!r[1].is_finite()||r[0]>=r[1]){
            return Err("E_BINDING: independent finite native liquid column domain".into());
        }
        Ok(())
    }
    fn overlaps(&self,z:&Self)->bool{
        (0..2).all(|i|self.extents[i][0]<z.extents[i][1]&&z.extents[i][0]<self.extents[i][1])
    }
}
#[derive(Clone,Copy)]
pub(in super::super::super) struct Yaw{pub pivot:[f64;3],pub axis:usize,pub parameter:f64}
#[derive(Clone,Copy)]
pub(in super::super::super) struct RigidPose{pub centre:[f64;3],pub chart:[f64;3],pub shift:[f64;3]}
#[derive(Clone,Copy)]
enum Orient{Yaw(Yaw),Rigid(RigidPose)}
fn original_vertex(p:[f64;3],rotation:Option<Orient>,b:&mut Budget,c:&AtomicBool)->Result<RationalVertex>{
    match rotation{
        Some(Orient::Yaw(y))=>RationalVertex::yaw_binary64(p,y.pivot,y.axis,y.parameter,b,c),
        Some(Orient::Rigid(r))=>RationalVertex::rigid_chart_binary64(p,r.centre,r.chart,b,c),
        None=>RationalVertex::from_binary64(p,b,c),
    }
}
pub(in super::super::super) fn yaw_volume(triangles:&[Triangle],column:Column,yaw:Yaw,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    column.check()?;
    if triangles.len()<4||column.axes.contains(&yaw.axis){return Err("E_BINDING: original yaw hull and horizontal clipping axes".into());}
    b.with_live_scope(|b|{
        b.reserve(bytes(triangles.len(),128)?)?;
        let mut shell=Vec::new();shell.try_reserve_exact(triangles.len())?;
        for t in triangles{
            let mut face=Vec::new();
            for p in t{append(&mut face,&original_vertex(*p,Some(Orient::Yaw(yaw)),b,c)?,b,c)?;}
            shell.push(face);
        }
        for (i,&axis) in column.axes.iter().enumerate(){
            let [lo,hi]=column.extents[i];
            shell=clip(shell,axis,lo,0.,Ordering::Greater,b,c)?;
            if shell.is_empty(){return Ok(Range::exact(0.));}
            shell=clip(shell,axis,hi,0.,Ordering::Less,b,c)?;
            if shell.is_empty(){return Ok(Range::exact(0.));}
        }
        observed_volume(&shell,b,c)
    })
}
/// Independent rotated-solid volume and its vertical first moment
/// about the original physical column floor. The entire shape must be
/// submerged; the caller checks continuously valid spherical clearance.
pub(in super::super::super) fn rigid_column(triangles:&[Triangle],column:Column,pose:RigidPose,vertical:usize,floor:f64,
    b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    with_rigid_column(triangles,column,pose,vertical,None,b,c,|shell,b|observed_moments(shell,Some((vertical,pose.shift[vertical],floor)),b,c))
}
/// Exact half-space intersections with the current free surface and all
/// horizontal cell sides. Signed first moments are about the transformed
/// mass centre: the common translation cancels exactly.
#[cfg(test)]
pub(in super::super::super) fn rigid_wet_column(triangles:&[Triangle],column:Column,pose:RigidPose,vertical:usize,head:f64,
    b:&mut Budget,c:&AtomicBool)->Result<[Range;4]>{
    with_rigid_column(triangles,column,pose,vertical,Some(head),b,c,|shell,b|{
        observed_spatial_moments(shell,pose.centre.map(|q|Some((0.,q))),b,c)
    })
}
/// An exact original posed shell intersected with one admitted horizontal
/// column. The rational half-spaces commute; close the lateral shell once
/// with the same oriented caps, then cut each requested head independently.
pub(in super::super::super) struct RigidWetColumn{
    shell:Shell,vertical:usize,pose:RigidPose,resident:u64,
}
impl RigidWetColumn{
    pub(in super::super::super) fn prepare(triangles:&[Triangle],column:Column,pose:RigidPose,vertical:usize,
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        column.check()?;
        if triangles.len()<4||vertical>=3||column.axes.contains(&vertical)||pose.shift.iter().any(|v|!v.is_finite()){
            return Err("E_BINDING: actual original spatial rigid hull and directed water-column moment".into());
        }
        let (shell,resident)=b.with_live_scope(|b|->Result<_>{
            b.reserve(bytes(triangles.len(),128)?)?;
            let mut shell=Vec::new();shell.try_reserve_exact(triangles.len())?;
            // Each exact original material vertex depends only on this pose,
            // not which incident face names it. Share that exact construction
            // without altering the oriented source incidence.
            let mut posed=std::collections::BTreeMap::<[u64;3],RationalVertex>::new();
            for triangle in triangles{
                let mut face=Vec::new();
                for point in triangle{
                    let key=point.map(f64::to_bits);
                    b.charge(u64::from(posed.len().max(1).ilog2()+1)*48,c)?;
                    if let std::collections::btree_map::Entry::Vacant(slot)=posed.entry(key){
                        let vertex=original_vertex(*point,Some(Orient::Rigid(pose)),b,c)?;
                        b.reserve(vertex.resident_bytes()?.checked_add(128).ok_or("E_LIMIT: actual posed wet-shell vertex")?)?;
                        slot.insert(vertex);
                    }
                    append(&mut face,posed.get(&key).ok_or("E_INVARIANT: actual posed wet-shell vertex")?,b,c)?;
                }
                shell.push(face);
            }
            for (i,&axis) in column.axes.iter().enumerate(){
                if shell.is_empty(){break;}
                let [lo,hi]=column.extents[i];
                shell=clip(shell,axis,lo,pose.shift[axis],Ordering::Greater,b,c)?;
                if shell.is_empty(){break;}
                shell=clip(shell,axis,hi,pose.shift[axis],Ordering::Less,b,c)?;
            }
            let mut size=bytes(shell.capacity(),32)?;
            for face in &shell{
                size=size.checked_add(bytes(face.capacity(),32)?).ok_or("E_LIMIT: exact retained lateral shell")?;
                for point in face{
                    b.charge(16,c)?;
                    size=size.checked_add(point.resident_bytes()?).ok_or("E_LIMIT: exact retained lateral vertex")?;
                }
            }
            Ok((shell,size))
        })?;
        b.reserve(resident)?;
        Ok(Self{shell,vertical,pose,resident})
    }
    pub(in super::super::super) fn at_head(&self,head:f64,b:&mut Budget,c:&AtomicBool)->Result<[Range;4]>{
        if !head.is_finite(){return Err("E_BINDING: finite original rigid column free-surface cut".into());}
        b.with_live_scope(|b|{
            // Each head starts from the same immutable metered lateral
            // shell: an older query can never erode a newer fluid column.
            b.charge(self.resident,c)?;
            b.reserve(self.resident)?;
            let shell=clip(self.shell.clone(),self.vertical,head,self.pose.shift[self.vertical],Ordering::Less,b,c)?;
            observed_spatial_moments(&shell,self.pose.centre.map(|q|Some((0.,q))),b,c)
        })
    }
}
/// Material-volume moments about the moving mass centre, preserving
/// quadratic drag integration in a closed exact wetted clipped shell.
#[derive(Clone,Copy)]
pub(in super::super::super) struct DragMoments{pub volume:Range,pub first:[Range;3],pub second:[[Range;3];3]}
pub(in super::super::super) fn rigid_drag_moments(triangles:&[Triangle],column:Column,pose:RigidPose,vertical:usize,head:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<DragMoments>{
    with_rigid_column(triangles,column,pose,vertical,head,b,c,|shell,b|{
        let e=Range::exact;
        let mut result=DragMoments{volume:e(0.),first:[e(0.);3],second:[[e(0.);3];3]};
        if shell.is_empty(){return Ok(result);}
        let point=|p:&RationalVertex,b:&mut Budget|->Result<[Range;3]>{
            let (_,bounds)=p.presentation(b,c)?;
            Ok(std::array::from_fn(|k|Range::interval(bounds[k][0],bounds[k][1]).sub(e(pose.centre[k]))))
        };
        let root=point(&shell[0][0],b)?;
        let relative=|p:[Range;3]|-> [Range;3] {std::array::from_fn(|k|p[k].sub(root[k]))};
        for face in shell{
            let a=point(&face[0],b)?;let mut x=point(&face[1],b)?;
            for v in &face[2..]{
                b.charge(690,c)?;
                let z=point(v,b)?;let [d,f,g]=[relative(a),relative(x),relative(z)];
                let volume=(0..3).fold(e(0.),|r,k|{
                    let(i,j)=((k+1)%3,(k+2)%3);
                    r.add(d[k].mul(f[i].mul(g[j]).sub(f[j].mul(g[i]))))
                }).div(e(6.));
                result.volume=result.volume.add(volume);
                let sum=std::array::from_fn::<_,3,_>(|k|root[k].add(a[k]).add(x[k]).add(z[k]));
                for k in 0..3{
                    result.first[k]=result.first[k].add(volume.mul(sum[k]).mul(e(0.25)));
                    for j in k..3{
                        let aligned=root[k].mul(root[j]).add(a[k].mul(a[j])).add(x[k].mul(x[j])).add(z[k].mul(z[j]));
                        let quadratic=sum[k].mul(sum[j]).add(aligned).div(e(20.));
                        result.second[k][j]=result.second[k][j].add(volume.mul(quadratic));
                    }
                }
                x=z;
            }
        }
        result.volume=Range::interval(result.volume.low.max(0.),result.volume.high);
        for i in 0..3{for j in i+1..3{result.second[j][i]=result.second[i][j];}}
        if !result.volume.defined||result.first.iter().chain(result.second.iter().flatten()).any(|p|!p.defined){
            return Err("E_NUMERIC: exact original wetted quadratic drag moments are unresolved".into());
        }
        Ok(result)
    })
}
fn with_rigid_column<T>(triangles:&[Triangle],column:Column,pose:RigidPose,vertical:usize,surface:Option<f64>,
    b:&mut Budget,c:&AtomicBool,observe:impl FnOnce(&Shell,&mut Budget)->Result<T>)->Result<T>{
    column.check()?;
    if triangles.len()<4||vertical>=3||column.axes.contains(&vertical)||surface.is_some_and(|v|!v.is_finite())||
        pose.shift.iter().any(|v|!v.is_finite()){
        return Err("E_BINDING: actual original spatial rigid hull and directed water-column moment".into());
    }
    b.with_live_scope(|b|{
        b.reserve(bytes(triangles.len(),128)?)?;
        let mut shell=Vec::new();shell.try_reserve_exact(triangles.len())?;
        for t in triangles{
            let mut face=Vec::new();
            for p in t{append(&mut face,&original_vertex(*p,Some(Orient::Rigid(pose)),b,c)?,b,c)?;}
            shell.push(face);
        }
        if let Some(head)=surface{shell=clip(shell,vertical,head,pose.shift[vertical],Ordering::Less,b,c)?;}
        for (i,&axis) in column.axes.iter().enumerate(){
            if shell.is_empty(){break;}
            let [lo,hi]=column.extents[i];
            shell=clip(shell,axis,lo,pose.shift[axis],Ordering::Greater,b,c)?;
            if shell.is_empty(){break;}
            shell=clip(shell,axis,hi,pose.shift[axis],Ordering::Less,b,c)?;
        }
        observe(&shell,b)
    })
}
fn append(poly:&mut Polygon,point:&RationalVertex,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(16,c)?;
    if poly.last()!=Some(point){
        b.reserve(point.resident_bytes()?.checked_add(32).ok_or("E_LIMIT: retained exact solid clip vertex")?)?;
        poly.push(point.clone());
    }
    Ok(())
}
fn cap(mut corners:Vec<RationalVertex>,axis:usize,keep:Ordering,b:&mut Budget,c:&AtomicBool)->Result<Polygon>{
    // Exact monotone hull. Sorting uses fallible, metered rational
    // comparison on the plane rather than implicit rounding or BigInt Ord.
    for i in 1..corners.len(){
        let mut j=i;
        while j>0{
            let u=corners[j-1].axis_compare(&corners[j],(axis+1)%3,b,c)?;
            let order=if u==Ordering::Equal{corners[j-1].axis_compare(&corners[j],(axis+2)%3,b,c)?}else{u};
            if order!=Ordering::Greater{break;}
            corners.swap(j-1,j);
            j-=1;
        }
    }
    let half=|indices:&mut dyn Iterator<Item=usize>,b:&mut Budget|->Result<Vec<usize>>{
        let mut list=Vec::new();
        for i in indices{
            b.charge(12,c)?;
            while list.len()>=2{
                let [a,z]=[list[list.len()-2],list[list.len()-1]];
                if RationalVertex::orientation(&corners[a],&corners[z],&corners[i],axis,b,c)?==Ordering::Greater{break;}
                list.pop();
            }
            list.push(i);
        }
        Ok(list)
    };
    b.reserve(bytes(corners.len(),96)?)?;
    let mut lower=half(&mut (0..corners.len()),b)?;
    let mut upper=half(&mut (0..corners.len()).rev(),b)?;
    lower.pop();upper.pop();
    lower.extend(upper);
    if lower.len()<3{return Err("E_GEOMETRY: positive immersed section needs an exact cap area".into());}
    // Projected CCW gives +axis normal. If retaining the positive half
    // space, the cut's outward normal instead points towards -axis.
    if keep==Ordering::Greater{lower.reverse();}
    let mut result=Vec::new();
    for i in lower{append(&mut result,&corners[i],b,c)?;}
    Ok(result)
}
fn clip(shell:Shell,axis:usize,level:f64,shift:f64,keep:Ordering,b:&mut Budget,c:&AtomicBool)->Result<Shell>{
    let plane=RationalPlane::axis_pullback(axis,level,shift,b,c)?;
    b.reserve(plane.resident_bytes()?)?;
    let mut clipped=Vec::new();let mut vertices=BTreeSet::new();
    let mut any_inside=false;let mut any_outside=false;
    for face in &shell{
        b.charge(20,c)?;
        let mut polygon=Vec::new();
        let mut side=plane.side(face.last().ok_or("E_BINDING: actual candidate solid face has no vertices")?,b,c)?;
        let mut previous=face.last().ok_or("E_BINDING: actual candidate solid polygon predecessor")?;
        for next in face{
            let end=plane.side(next,b,c)?;
            any_inside|=end==keep;
            any_outside|=end!=keep&&end!=Ordering::Equal;
            if side!=end&&side!=Ordering::Equal&&end!=Ordering::Equal{
                let at=RationalVertex::cut(previous,next,&plane,b,c)?;
                append(&mut polygon,&at,b,c)?;
            }
            if end==keep||end==Ordering::Equal{append(&mut polygon,next,b,c)?;}
            side=end;previous=next;
        }
        if polygon.len()>1&&polygon.first()==polygon.last(){polygon.pop();}
        if polygon.len()<3{continue;}
        for p in &polygon{
            if plane.side(p,b,c)?==Ordering::Equal{
                let words=p.resident_bytes()?;
                b.charge(words.checked_mul(u64::from(vertices.len().max(1).ilog2()+2))
                    .ok_or("E_LIMIT: exact cap source identity comparison")?,c)?;
                if !vertices.contains(p){
                    b.reserve(words.checked_add(64).ok_or("E_LIMIT: retained exact cap source point")?)?;
                    vertices.insert(p.clone());
                }
            }
        }
        b.reserve(96)?;
        clipped.push(polygon);
    }
    if !any_inside{return Ok(Vec::new());}
    if !any_outside{return Ok(shell);}
    b.reserve(96)?;
    clipped.push(cap(vertices.into_iter().collect(),axis,keep,b,c)?);
    Ok(clipped)
}
fn observed_volume(shell:&Shell,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    observed_moments(shell,None,b,c).map(|p|p[0])
}
fn observed_moments(shell:&Shell,vertical:Option<(usize,f64,f64)>,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    let mut datum=[None;3];
    if let Some((axis,shift,base))=vertical{datum[axis]=Some((shift,base));}
    let measure=observed_spatial_moments(shell,datum,b,c)?;
    let moment=vertical.map_or(Range::exact(0.),|(axis,_,_)|measure[axis+1]);
    if moment.high<0.{return Err("E_EVIDENCE: clipped immersed column first moment below original physical floor".into());}
    Ok([measure[0],Range::interval(moment.low.max(0.),moment.high)])
}
fn observed_spatial_moments(shell:&Shell,datum:[Option<(f64,f64)>;3],b:&mut Budget,c:&AtomicBool)->Result<[Range;4]>{
    let e=Range::exact;
    if shell.is_empty(){return Ok([e(0.);4]);}
    let to_range=|p:&RationalVertex,b:&mut Budget|->Result<[Range;3]>{
        let (_,bracket)=p.presentation(b,c)?;
        Ok(bracket.map(|r|Range::interval(r[0],r[1])))
    };
    let origin=to_range(&shell[0][0],b)?;
    let mut volume=e(0.);let mut moment=[e(0.);3];
    let project=|p:&RationalVertex,b:&mut Budget|->Result<[Range;3]>{
        let p=to_range(p,b)?;
        Ok(std::array::from_fn(|k|p[k].sub(origin[k])))
    };
    let any_moment=datum.iter().any(Option::is_some);
    for face in shell{
        let a=project(&face[0],b)?;
        let mut z=project(&face[1],b)?;
        for p in &face[2..]{
            b.charge(174,c)?;
            let q=project(p,b)?;
            let mut tetra=e(0.);
            for k in 0..3{
                let (x,y)=((k+1)%3,(k+2)%3);
                let contribution=a[k].mul(z[x].mul(q[y]).sub(z[y].mul(q[x])));
                // Keep exactly the established directed volume accumulation.
                volume=volume.add(contribution);
                if any_moment{tetra=tetra.add(contribution);}
            }
            for (axis,d) in datum.into_iter().enumerate(){
                if let Some((shift,base))=d{
                    b.charge(96,c)?;
                    let reference=origin[axis].add(e(shift)).sub(e(base));
                    let centroid=reference.add(a[axis].add(z[axis]).add(q[axis]).mul(e(0.25)));
                    moment[axis]=moment[axis].add(tetra.mul(centroid));
                }
            }
            z=q;
        }
    }
    let volume=volume.div(e(6.));let moment=moment.map(|v|v.div(e(6.)));
    if !volume.defined||volume.high<0.||moment.iter().any(|v|!v.defined){
        return Err("E_EVIDENCE: valid exact rigid cell volume and spatial first moments".into());
    }
    Ok([Range::interval(volume.low.max(0.),volume.high),moment[0],moment[1],moment[2]])
}
/// The resident hull is entirely inside its original horizontal cell. Clip
/// its closed original solid at the actual free-surface plane and observe
/// volume and first moment about that cell's stationary physical floor.
pub(in super::super::super) fn wet_volume_moment(triangles:&[Triangle],vertical:usize,level:f64,shift:f64,floor:f64,
    b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    wet_column_volume_moment(triangles,None,vertical,level,[0.;3],shift,floor,b,c)
}
pub(in super::super::super) fn wet_spatial_volume_moment(triangles:&[Triangle],column:Column,vertical:usize,
    level:f64,shift:[f64;3],floor:f64,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    column.check()?;
    if column.axes.contains(&vertical)||vertical>=3||shift.iter().any(|v|!v.is_finite()){
        return Err("E_BINDING: original spatial wet-column pullback axes".into());
    }
    wet_column_volume_moment(triangles,Some(column),vertical,level,shift,shift[vertical],floor,b,c)
}
fn wet_column_volume_moment(triangles:&[Triangle],column:Option<Column>,vertical:usize,level:f64,
    world_shift:[f64;3],shift:f64,floor:f64,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
    if vertical>=3||[level,shift,floor].iter().any(|v|!v.is_finite())||level<floor||triangles.len()<4{
        return Err("E_BINDING: original closed resident shell and finite liquid head cut".into());
    }
    b.with_live_scope(|b|{
        let p=RationalPlane::axis_pullback(vertical,level,shift,b,c)?;
        b.reserve(p.resident_bytes()?.checked_add(bytes(triangles.len(),128)?).ok_or("E_LIMIT: actual free-surface cut scratch")?)?;
        let mut shell=Vec::new();shell.try_reserve_exact(triangles.len())?;
        let mut submerged=false;
        for face in triangles{
            b.charge(42,c)?;
            let mut polygon=Vec::new();
            for point in face{
                let source=RationalVertex::from_binary64(*point,b,c)?;
                submerged|=p.side(&source,b,c)?==Ordering::Less;
                append(&mut polygon,&source,b,c)?;
            }
            shell.push(polygon);
        }
        if !submerged{return Ok([Range::exact(0.);2]);}
        let mut shell=clip(shell,vertical,level,shift,Ordering::Less,b,c)?;
        if let Some(column)=column{
            for (i,&axis) in column.axes.iter().enumerate(){
                shell=clip(shell,axis,column.extents[i][0],world_shift[axis],Ordering::Greater,b,c)?;
                if shell.is_empty(){return Ok([Range::exact(0.);2]);}
                shell=clip(shell,axis,column.extents[i][1],world_shift[axis],Ordering::Less,b,c)?;
                if shell.is_empty(){return Ok([Range::exact(0.);2]);}
            }
        }
        observed_moments(&shell,Some((vertical,shift,floor)),b,c)
    })
}
pub(in super::super::super) fn sample(triangles:&[Triangle],column:Column,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    sample_translated(triangles,column,[0.;2],b,c)
}
fn sample_translated(triangles:&[Triangle],column:Column,offset:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    column.check()?;
    if triangles.len()<4{return Err("E_BINDING: independently closed original immersion shell before column clipping".into());}
    b.with_live_scope(|b|{
        let bounds:[[Range;2];2]=std::array::from_fn(|i|column.extents[i].map(|v|Range::exact(v).sub(Range::exact(offset[i]))));
        if bounds.iter().flatten().any(|r|!r.defined){return Err("E_NUMERIC: directed rigid column pullback boundaries".into());}
        let mut inside=true;
        let mut low=[f64::INFINITY;2];let mut high=[f64::NEG_INFINITY;2];
        for point in triangles.iter().flatten(){
            b.charge(20,c)?;
            for (i,&axis) in column.axes.iter().enumerate(){
                if !point[axis].is_finite(){return Err("E_TYPE: actual finite immersed source geometry".into());}
                low[i]=low[i].min(point[axis]);high[i]=high[i].max(point[axis]);
                inside&=bounds[i][0].high<=point[axis]&&point[axis]<=bounds[i][1].low;
            }
        }
        if (0..2).any(|i|high[i]<=bounds[i][0].low||low[i]>=bounds[i][1].high){
            return Ok(Range::exact(0.));
        }
        if inside{return super::volume(triangles,b,c);}
        // Exact pullback into the original geometry avoids deforming
        // differently rounded vertices under a common world translation.
        b.reserve(bytes(triangles.len(),128)?)?;
        let mut shell=Vec::new();
        for face in triangles{
            let mut poly=Vec::new();
            for point in face{
                append(&mut poly,&RationalVertex::from_binary64(*point,b,c)?,b,c)?;
            }
            shell.push(poly);
        }
        for i in 0..2{
            shell=clip(shell,column.axes[i],column.extents[i][0],offset[i],Ordering::Greater,b,c)?;
            if shell.is_empty(){return Ok(Range::exact(0.));}
            shell=clip(shell,column.axes[i],column.extents[i][1],offset[i],Ordering::Less,b,c)?;
            if shell.is_empty(){return Ok(Range::exact(0.));}
        }
        observed_volume(&shell,b,c)
    })
}
/// Every candidate column must be disjoint; its directed occupied volume
/// is accounted for against the independently measured entire source shell.
pub(in super::super::super) fn partition(triangles:&[Triangle],columns:&[Column],whole:Range,maximum_residual:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    partition_translated(triangles,columns,whole,maximum_residual,None,b,c)
}
pub(in super::super::super) fn partition_translated(triangles:&[Triangle],columns:&[Column],whole:Range,maximum_residual:f64,
    translation:Option<(usize,f64)>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    let mut shift=[0.;3];
    if let Some((axis,value))=translation{
        if axis>=3||columns.iter().any(|column|!column.axes.contains(&axis)){
            return Err("E_BINDING: native rigid translation must lie on an enrolled horizontal column axis".into());
        }
        shift[axis]=value;
    }
    partition_spatial(triangles,columns,whole,maximum_residual,shift,b,c)
}
pub(in super::super::super) fn partition_spatial(triangles:&[Triangle],columns:&[Column],whole:Range,maximum_residual:f64,
    shift:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    if columns.is_empty()||!whole.defined||whole.low<=0.||!maximum_residual.is_finite()||maximum_residual<=0.{
        return Err("E_BINDING: independently enrolled source volume and finite matched column occupancy".into());
    }
    b.reserve(bytes(columns.len(),std::mem::size_of::<Range>())?)?;
    let mut rows=Vec::with_capacity(columns.len());
    let mut total=Range::exact(0.);
    for (i,&col) in columns.iter().enumerate(){
        col.check()?;
        for other in &columns[..i]{
            b.charge(30,c)?;
            if col.axes!=other.axes||col.overlaps(other){
                return Err("E_EVIDENCE: native displaced liquid columns double-own actual world area".into());
            }
        }
        let offset=col.axes.map(|world|shift[world]);
        let observed=sample_translated(triangles,col,offset,b,c)?;
        total=total.add(observed);
        rows.push(observed);
    }
    let error=total.sub(whole);
    if !error.defined||error.low< -maximum_residual||error.high>maximum_residual{
        return Err("E_EVIDENCE: clipped actual source volumes do not enclose the complete enrolled solid".into());
    }
    Ok(rows)
}

/// Directed all-time enclosed occupancy for any position inside a
/// certified one-axis rigid translation range. Use exact clipping of a
/// common inner column and enclosing outer column in original coordinates.
/// This remains valid through reversals and arbitrarily many face grazes;
/// endpoint occupancy alone is not used as a swept bound.
pub(in super::super::super) fn swept(triangles:&[Triangle],column:Column,axis:usize,position:Range,
    b:&mut Budget,c:&AtomicBool)->Result<Range>{
    column.check()?;
    let i=column.axes.iter().position(|&world|world==axis).ok_or("E_BINDING: actual horizontal swept displacement axis")?;
    if !position.defined{return Err("E_NUMERIC: valid continuous immersed solid displacement enclosure".into());}
    let mut outer=column;let mut inner=column;
    let lo=Range::exact(column.extents[i][0]).sub(position);
    let hi=Range::exact(column.extents[i][1]).sub(position);
    if !lo.defined||!hi.defined{return Err("E_NUMERIC: actual directed swept native column endpoints".into());}
    inner.extents[i]=[lo.high,hi.low];
    outer.extents[i]=[lo.low,hi.high];
    let lower=if inner.extents[i][0]<inner.extents[i][1]{sample(triangles,inner,b,c)?.low}else{0.};
    let upper=sample(triangles,outer,b,c)?.high;
    let result=Range::interval(lower,upper);
    if !result.defined{return Err("E_EVIDENCE: inconsistent independently clipped swept liquid column occupancies".into());}
    Ok(result)
}

/// Orthogonal submerged solid area crossing a shared world-column
/// plane. A coincident supporting facet permits either one-sided
/// derivative; enclose that kink instead of inventing a smooth force.
pub(in super::super::super) fn section(triangles:&[Triangle],axis:usize,level:f64,offset:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    section_strip(triangles,axis,level,offset,None,b,c)
}
pub(in super::super::super) fn section_strip(triangles:&[Triangle],axis:usize,level:f64,offset:f64,
    strip:Option<(usize,[f64;2],f64)>,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    section_measure(triangles,axis,level,offset,strip,None,None,None,None,b,c)
}
/// Independent cap integral of max(head-y,0) over the actual rigid
/// section, in the floor-independent world vertical datum. Opposite
/// columns have independent surface cuts; whole area times head
/// difference would incorrectly include any dry portion.
pub(in super::super::super) fn wet_section_pressure(triangles:&[Triangle],axis:usize,level:f64,offset:f64,
    strip:(usize,[f64;2],f64),vertical:usize,head:Range,rise:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if vertical>=3||vertical==axis||vertical==strip.0||!head.defined||!rise.is_finite(){
        return Err("E_BINDING: original wet strip vertical ordinate".into());
    }
    let low=section_measure(triangles,axis,level,offset,Some(strip),Some((vertical,head.low,rise)),None,None,None,b,c)?;
    let high=section_measure(triangles,axis,level,offset,Some(strip),Some((vertical,head.high,rise)),None,None,None,b,c)?;
    let bounds=Range::interval(low.low,high.high);
    if !bounds.defined{return Err("E_EVIDENCE: inconsistent actual wet strip cap pressure enclosure".into());}
    Ok(bounds)
}
/// First moment of a closed rigid section about the actual bearing,
/// along the transverse axis. This independently supplies the torque
/// lever even where a centroid shortcut on the exterior would be wrong.
pub(in super::super::super) fn yaw_section_arm(triangles:&[Triangle],axis:usize,level:f64,strip:(usize,[f64;2],f64),
    yaw:Yaw,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if axis>=3||axis==yaw.axis||strip.0==axis||strip.0==yaw.axis||strip.0>=3{
        return Err("E_BINDING: original surface strip force normal and bearing lever axes".into());
    }
    section_measure(triangles,axis,level,0.,Some(strip),None,Some(Orient::Yaw(yaw)),Some((strip.0,yaw.pivot[strip.0])),None,b,c)
}
pub(in super::super::super) fn rigid_section(triangles:&[Triangle],axis:usize,level:f64,strip:(usize,[f64;2]),pose:RigidPose,
    arm:Option<usize>,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if axis>=3||strip.0>=3||axis==strip.0||arm.is_some_and(|k|k>=3||k==axis){
        return Err("E_BINDING: original spatial section and two transverse torque coordinates".into());
    }
    // Before translation, the lever is measured about the mounted
    // mass centre; the common shift cancels exactly.
    section_measure(triangles,axis,level,pose.shift[axis],Some((strip.0,strip.1,pose.shift[strip.0])),
        None,Some(Orient::Rigid(pose)),arm.map(|k|(k,pose.centre[k])),None,b,c)
}
/// Integrate clipped hydrostatic cap load or its moment about the actual
/// moving mass centre. The pressure/lever product is quadratic on each
/// original cap triangle, so separate centroid products are forbidden.
#[cfg(test)]
pub(in super::super::super) fn rigid_wet_cap(triangles:&[Triangle],axis:usize,level:f64,strip:(usize,[f64;2]),pose:RigidPose,
    vertical:usize,head:f64,arm:Option<usize>,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if vertical>=3||axis>=3||strip.0>=3||axis==strip.0||axis==vertical||strip.0==vertical||
        arm.is_some_and(|k|k>=3||k==axis){
        return Err("E_BINDING: original rotating wet-cap load requires distinct physical section axes".into());
    }
    section_measure(triangles,axis,level,pose.shift[axis],Some((strip.0,strip.1,pose.shift[strip.0])),
        Some((vertical,head,pose.shift[vertical])),Some(Orient::Rigid(pose)),arm.map(|k|(k,pose.centre[k])),None,b,c)
}
/// Force and both pressure-weighted transverse arms from one actual
/// clipped cap ring. The separately integrated original exterior still
/// adjudicates the resulting wrench.
pub(in super::super::super) fn rigid_wet_cap_load(triangles:&[Triangle],axis:usize,level:f64,strip:(usize,[f64;2]),pose:RigidPose,
    vertical:usize,head:f64,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
    if vertical>=3||axis>=3||strip.0>=3||axis==strip.0||axis==vertical||strip.0==vertical{
        return Err("E_BINDING: original rotating wet-cap load requires distinct physical section axes".into());
    }
    let arms=[None,Some((strip.0,pose.centre[strip.0])),Some((vertical,pose.centre[vertical]))];
    section_measures(triangles,axis,level,pose.shift[axis],Some((strip.0,strip.1,pose.shift[strip.0])),
        Some((vertical,head,pose.shift[vertical])),Some(Orient::Rigid(pose)),arms,None,b,c)
}
/// Solid occupancy of an actual vertical hydraulic opening, not a
/// hydrostatic pressure integral. Clip both bed and head before projecting.
pub(in super::super::super) fn rigid_wet_section_area(triangles:&[Triangle],axis:usize,level:f64,strip:(usize,[f64;2]),pose:RigidPose,
    vertical:usize,floor:f64,head:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if vertical>=3||axis>=3||strip.0>=3||axis==strip.0||axis==vertical||strip.0==vertical||!head.is_finite()||!floor.is_finite(){
        return Err("E_BINDING: original wetted passage physical section coordinates".into());
    }
    if head<=floor{return Ok(Range::exact(0.));}
    section_measure(triangles,axis,level,pose.shift[axis],Some((strip.0,strip.1,pose.shift[strip.0])),
        Some((vertical,head,pose.shift[vertical])),Some(Orient::Rigid(pose)),None,Some(floor),b,c)
}
fn section_measure(triangles:&[Triangle],axis:usize,level:f64,offset:f64,strip:Option<(usize,[f64;2],f64)>,
    wet:Option<(usize,f64,f64)>,yaw:Option<Orient>,arm:Option<(usize,f64)>,area_above:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    section_measures(triangles,axis,level,offset,strip,wet,yaw,[arm],area_above,b,c).map(|p|p[0])
}
fn section_measures<const N:usize>(triangles:&[Triangle],axis:usize,level:f64,offset:f64,strip:Option<(usize,[f64;2],f64)>,
    wet:Option<(usize,f64,f64)>,yaw:Option<Orient>,arms:[Option<(usize,f64)>;N],area_above:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<[Range;N]>{
    b.with_live_scope(|b|{
        let plane=RationalPlane::axis_pullback(axis,level,offset,b,c)?;
        b.reserve(plane.resident_bytes()?)?;
        let mut points=BTreeSet::new();
        let mut inside=false;let mut outside=false;
        for face in triangles{
            b.charge(42,c)?;
            let verts=[original_vertex(face[0],yaw,b,c)?,original_vertex(face[1],yaw,b,c)?,original_vertex(face[2],yaw,b,c)?];
            let resident=verts.iter().try_fold(0u64,|acc,v|->Result<u64>{
                Ok(acc.checked_add(v.resident_bytes()?).ok_or("E_LIMIT: actual rational section face")?)
            })?;
            b.reserve(resident)?;
            let side=[plane.side(&verts[0],b,c)?,plane.side(&verts[1],b,c)?,plane.side(&verts[2],b,c)?];
            inside|=side.contains(&Ordering::Less);
            outside|=side.contains(&Ordering::Greater);
            let mut retain=|p:RationalVertex,b:&mut Budget|->Result<()>{
                let size=p.resident_bytes()?;
                b.charge(size.checked_mul(u64::from(points.len().max(1).ilog2()+2))
                    .ok_or("E_LIMIT: exact section incidence comparison")?,c)?;
                let reserved=size.checked_add(64).ok_or("E_LIMIT: original section vertex")?;
                b.reserve(reserved)?;
                if !points.insert(p){b.release(reserved);}
                Ok(())
            };
            for i in 0..3{
                let next=(i+1)%3;
                if side[i]==Ordering::Equal{retain(verts[i].clone(),b)?;}
                else if side[next]!=Ordering::Equal&&side[i]!=side[next]{
                    retain(RationalVertex::cut(&verts[i],&verts[next],&plane,b,c)?,b)?;
                }
            }
            b.release(resident);
        }
        if points.len()<3{return Ok([Range::exact(0.);N]);}
        let corners:Vec<_>=points.into_iter().collect();
        b.reserve(bytes(corners.len(),96)?)?;
        // A grazing source edge may contain several split vertices.
        // Prove nonzero area before requesting an oriented polygon.
        let mut area_possible=false;
        for next in &corners[2..]{
            if RationalVertex::orientation(&corners[0],&corners[1],next,axis,b,c)?!=Ordering::Equal{area_possible=true;break;}
        }
        if !area_possible{return Ok([Range::exact(0.);N]);}
        let mut ring=cap(corners,axis,Ordering::Less,b,c)?;
        if let Some((other,[lo,hi],shift))=strip{
            if other==axis||other>=3||lo>=hi{return Err("E_BINDING: natural rectangular grid interface strip".into());}
            let lower=RationalPlane::axis_pullback(other,lo,shift,b,c)?;
            let upper=RationalPlane::axis_pullback(other,hi,shift,b,c)?;
            b.reserve(lower.resident_bytes()?.checked_add(upper.resident_bytes()?).ok_or("E_LIMIT: exact grid interface strip limits")?)?;
            ring=clip_open_face(ring,&lower,Ordering::Greater,true,b,c)?;
            ring=clip_open_face(ring,&upper,Ordering::Less,true,b,c)?;
            if ring.len()<3{return Ok([Range::exact(0.);N]);}
        }
        if let Some((vertical,head,rise))=wet{
            let surface=RationalPlane::axis_pullback(vertical,head,rise,b,c)?;
            b.reserve(surface.resident_bytes()?)?;
            ring=clip_open_face(ring,&surface,Ordering::Less,true,b,c)?;
            if ring.len()<3{return Ok([Range::exact(0.);N]);}
            if let Some(floor)=area_above{
                let bed=RationalPlane::axis_pullback(vertical,floor,rise,b,c)?;
                b.reserve(bed.resident_bytes()?)?;
                ring=clip_open_face(ring,&bed,Ordering::Greater,true,b,c)?;
                if ring.len()<3{return Ok([Range::exact(0.);N]);}
            }
        }
        let e=Range::exact;
        let mut measures=[e(0.);N];
        for i in 1..ring.len()-1{
            let points=[&ring[0],&ring[i],&ring[i+1]];
            let [lo,hi]=RationalVertex::projected_area_bounds(points,axis,b,c)?;
            let area=Range::interval(lo,hi);
            let mut shown=[None;3];
            let mut point=|k:usize,b:&mut Budget|->Result<[[f64;2];3]>{
                if let Some(q)=shown[k]{return Ok(q);}
                let (_,r)=points[k].presentation(b,c)?;
                shown[k]=Some(r);
                Ok(r)
            };
            for (slot,arm) in measures.iter_mut().zip(arms){
                let measure=match (wet,arm){
                    (Some((vertical,head,rise)),Some((transverse,pivot)))=>{
                        let (mut pressures,mut levers,mut products)=(e(0.),e(0.),e(0.));
                        for k in 0..3{
                            b.charge(105,c)?;
                            let r=point(k,b)?;
                            let q=e(head).sub(Range::interval(r[vertical][0],r[vertical][1]).add(e(rise)));
                            if !q.defined||q.high<0.{return Err("E_EVIDENCE: exact wet pressure moment retained a dry cap point".into());}
                            let pressure=Range::interval(q.low.max(0.),q.high);
                            let lever=Range::interval(r[transverse][0],r[transverse][1]).sub(e(pivot));
                            pressures=pressures.add(pressure);levers=levers.add(lever);products=products.add(pressure.mul(lever));
                        }
                        area.mul(pressures.mul(levers).add(products).div(e(12.)))
                    }
                    (Some((vertical,head,rise)),None) if area_above.is_none()=>{
                        let mut sum=e(0.);
                        for k in 0..3{
                            b.charge(42,c)?;
                            let r=point(k,b)?;
                            let q=e(head).sub(Range::interval(r[vertical][0],r[vertical][1]).add(e(rise)));
                            if !q.defined||q.high<0.{return Err("E_EVIDENCE: dry original cap vertex retained in wet pressure integral".into());}
                            sum=sum.add(Range::interval(q.low.max(0.),q.high));
                        }
                        area.mul(sum.div(e(3.)))
                    }
                    (None,Some((transverse,pivot)))=>{
                        let mut sum=e(0.);
                        for k in 0..3{
                            b.charge(42,c)?;
                            let r=point(k,b)?;
                            sum=sum.add(Range::interval(r[transverse][0],r[transverse][1]).sub(e(pivot)));
                        }
                        area.mul(sum.div(e(3.)))
                    }
                    (_,None)=>area,
                };
                *slot=slot.add(measure);
            }
        }
        for (area,arm) in measures.iter_mut().zip(arms){
            if arm.is_some(){
                if !area.defined{return Err("E_NUMERIC: finite exact native bearing first moment".into());}
                if !(inside&&outside){*area=Range::interval(area.low.min(0.),area.high.max(0.));}
            }else{
                if !area.defined||area.high<0.{return Err("E_NUMERIC: valid exact native submerged section area".into());}
                *area=Range::interval(if (strip.is_some()&&wet.is_none())||inside&&outside{area.low.max(0.)}else{0.},area.high);
            }
        }
        Ok(measures)
    })
}

// Clip a single original oriented face without manufacturing cap faces.
// The verifier integrates only actual pressure-bearing exterior triangles.
fn clip_open_face(face:Polygon,plane:&RationalPlane,keep:Ordering,owns_coincident:bool,
    b:&mut Budget,c:&AtomicBool)->Result<Polygon>{
    if face.is_empty(){return Ok(face);}
    let mut previous=face.last().ok_or("E_INVARIANT: original exterior face predecessor")?;
    let mut from=plane.side(previous,b,c)?;
    let mut all_coincident=true;
    let mut clipped=Vec::new();
    for point in &face{
        b.charge(16,c)?;
        let to=plane.side(point,b,c)?;
        all_coincident&=to==Ordering::Equal;
        if from!=to&&from!=Ordering::Equal&&to!=Ordering::Equal{
            append(&mut clipped,&RationalVertex::cut(previous,point,plane,b,c)?,b,c)?;
        }
        if to==keep||to==Ordering::Equal{append(&mut clipped,point,b,c)?;}
        previous=point;from=to;
    }
    if all_coincident&&!owns_coincident{return Ok(Vec::new());}
    if clipped.len()>1&&clipped[0]==clipped[clipped.len()-1]{clipped.pop();}
    Ok(clipped)
}

/// Pressure integrated over retained original hull facets only. With a
/// planar fragment and affine hydrostatic pressure, resultant force is a
/// first-moment integral but torque is quadratic; a single centroid force
/// does not in general produce the correct torque.
#[derive(Clone,Copy)]
pub(in super::super::super) struct Wrench{pub force:[Range;3],pub moment:[Range;3]}
impl Wrench{
    pub fn zero()->Self{Self{force:[Range::exact(0.);3],moment:[Range::exact(0.);3]}}
    pub fn add(self,row:Self)->Self{Self{
        force:std::array::from_fn(|i|self.force[i].add(row.force[i])),
        moment:std::array::from_fn(|i|self.moment[i].add(row.moment[i])),
    }}
    pub fn mul(self,scale:Range)->Self{
        Self{force:self.force.map(|v|v.mul(scale)),moment:self.moment.map(|v|v.mul(scale))}
    }
    pub fn defined(self)->bool{self.force.into_iter().chain(self.moment).all(|v|v.defined)}
}
fn cross(a:[Range;3],z:[Range;3])->[Range;3]{std::array::from_fn(|i|{
    let (j,k)=((i+1)%3,(i+2)%3);
    a[j].mul(z[k]).sub(a[k].mul(z[j]))
})}

pub(in super::super::super) fn exterior_pressure_wrench(triangles:&[Triangle],column:Column,axis:usize,vertical:usize,
    offset:f64,head_above_datum:Range,datum:f64,minimum_clearance:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    if !column.axes.contains(&axis){return Err("E_BINDING: original pressure projection lane".into());}
    let mut shift=[0.;3];shift[axis]=offset;
    exterior_spatial_wrench(triangles,column,vertical,shift,head_above_datum,datum,minimum_clearance,b,c)
}
pub(in super::super::super) fn exterior_spatial_wrench(triangles:&[Triangle],column:Column,vertical:usize,
    shift:[f64;3],head_above_datum:Range,datum:f64,minimum_clearance:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    exterior_clipped_wrench(triangles,column,vertical,shift,head_above_datum,datum,minimum_clearance,None,None,b,c)
}
pub(in super::super::super) fn wet_exterior_wrench(triangles:&[Triangle],column:Column,vertical:usize,
    shift:[f64;3],head:f64,datum:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    exterior_clipped_wrench(triangles,column,vertical,shift,Range::exact(head).sub(Range::exact(datum)),datum,0.,Some(head),None,b,c)
}
pub(in super::super::super) fn yaw_exterior(triangles:&[Triangle],column:Column,
    yaw:Yaw,head:Range,datum:f64,minimum_clearance:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    exterior_clipped_wrench(triangles,column,yaw.axis,[0.;3],head,datum,minimum_clearance,None,Some(Orient::Yaw(yaw)),b,c)
}
pub(in super::super::super) fn rigid_exterior(triangles:&[Triangle],column:Column,pose:RigidPose,vertical:usize,head:Range,
    datum:f64,minimum_clearance:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    exterior_clipped_wrench(triangles,column,vertical,pose.shift,head,datum,minimum_clearance,None,Some(Orient::Rigid(pose)),b,c)
}
pub(in super::super::super) fn rigid_wet_exterior(triangles:&[Triangle],column:Column,pose:RigidPose,vertical:usize,
    head:f64,datum:f64,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    exterior_clipped_wrench(triangles,column,vertical,pose.shift,Range::exact(head).sub(Range::exact(datum)),datum,0.,
        Some(head),Some(Orient::Rigid(pose)),b,c)
}
fn exterior_clipped_wrench(triangles:&[Triangle],column:Column,vertical:usize,
    shift:[f64;3],head_above_datum:Range,datum:f64,minimum_clearance:f64,surface:Option<f64>,yaw:Option<Orient>,b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
    column.check()?;
    if vertical>=3||column.axes.contains(&vertical)||!head_above_datum.defined||shift.iter().any(|v|!v.is_finite()){
        return Err("E_BINDING: original independently observed wet exterior projected axes".into());
    }
    b.with_live_scope(|b|{
        let shifts=column.axes.map(|i|shift[i]);
        let make=|i:usize,side:usize,b:&mut Budget|->Result<RationalPlane>{
            let plane=RationalPlane::axis_pullback(column.axes[i],column.extents[i][side],shifts[i],b,c)?;
            b.reserve(plane.resident_bytes()?)?;
            Ok(plane)
        };
        let planes=[[make(0,0,b)?,make(0,1,b)?],[make(1,0,b)?,make(1,1,b)?]];
        let wet=if let Some(head)=surface{
            let plane=RationalPlane::axis_pullback(vertical,head,shift[vertical],b,c)?;
            b.reserve(plane.resident_bytes()?)?;Some(plane)
        }else{None};
        let e=Range::exact;
        let mut observed=Wrench::zero();
        for face in triangles{
            b.charge(96,c)?;
            let contribution=b.with_live_scope(|b|->Result<Wrench>{
                let mut original=Vec::with_capacity(3);
                b.reserve(3*96)?;
                for point in face{
                    append(&mut original,&original_vertex(*point,yaw,b,c)?,b,c)?;
                }
                let normals=[
                    RationalVertex::orientation(&original[0],&original[1],&original[2],column.axes[0],b,c)?,
                    RationalVertex::orientation(&original[0],&original[1],&original[2],column.axes[1],b,c)?,
                ];
                let mut clip=original;
                for (i,pair) in planes.iter().enumerate(){
                    // A coincident original exterior belongs to the wet
                    // side pointed to by the original normal, never both.
                    clip=clip_open_face(clip,&pair[0],Ordering::Greater,normals[i]==Ordering::Greater,b,c)?;
                    clip=clip_open_face(clip,&pair[1],Ordering::Less,normals[i]==Ordering::Less,b,c)?;
                }
                if let Some(surface)=&wet{clip=clip_open_face(clip,surface,Ordering::Less,true,b,c)?;}
                let project=|p:&RationalVertex,b:&mut Budget|->Result<[Range;3]>{
                    let (_,r)=p.presentation(b,c)?;
                    Ok(r.map(|r|Range::interval(r[0],r[1])))
                };
                if clip.len()<3{return Ok(Wrench::zero());}
                let a=project(&clip[0],b)?;
                let mut z=project(&clip[1],b)?;
                let mut supported=Wrench::zero();
                for index in 2..clip.len(){
                    b.charge(460,c)?;
                    let t=project(&clip[index],b)?;
                    let delta=|p:[Range;3]|std::array::from_fn(|i|p[i].sub(a[i]));
                    // Translation cancels before computing facet area.
                    let area=cross(delta(z),delta(t)).map(|r|r.mul(e(0.5)));
                    if area.iter().all(|r|r.low==0.&&r.high==0.){z=t;continue;}
                    let positions=[a,z,t];
                    let head=positions.map(|p|{
                        let enforced=head_above_datum.sub(p[vertical].add(e(shift[vertical])).sub(e(datum)));
                        if wet.is_some()&&enforced.defined&&enforced.high>=0.{
                            // The exact wet clip proves nonnegative liquid
                            // pressure; a directed world-height enclosure
                            // may extend infinitesimally beyond the cut.
                            Range::interval(enforced.low.max(0.),enforced.high)
                        }else{enforced}
                    });
                    if head.iter().any(|r|!r.defined||r.low<minimum_clearance){
                        return Err("E_EVIDENCE: independent original pressure-bearing exterior lacks required submerged clearance".into());
                    }
                    let sum=head[0].add(head[1]).add(head[2]);
                    let force=area.map(|r|r.mul(sum.div(e(3.))).neg());
                    // About the fixed original world origin: E[lambda_i
                    // lambda_j] = (1 + [i=j]) / 12. This integrates the
                    // true pressure-weighted arm, not its centroid proxy.
                    let arm=std::array::from_fn(|i|{
                        let shifted=positions.map(|p|p[i].add(e(shift[i])));
                        let total=shifted[0].add(shifted[1]).add(shifted[2]);
                        total.mul(sum).add(shifted[0].mul(head[0])).add(shifted[1].mul(head[1]))
                            .add(shifted[2].mul(head[2])).div(e(12.))
                    });
                    supported=supported.add(Wrench{force,moment:cross(arm,area).map(Range::neg)});
                    z=t;
                }
                Ok(supported)
            })?;
            observed=observed.add(contribution);
        }
        if !observed.defined(){return Err("E_EVIDENCE: finite independently integrated pressure wrench over original exterior".into());}
        Ok(observed)
    })
}

/// A fixed-water split of a column while an outside actuator moves the
/// complete submerged solid horizontally. The positive displacement can
/// move between columns; water masses must not be changed by this split.
#[derive(Clone,Copy)]
pub(in super::super::super) struct WaterColumn {
    pub area:f64,
    pub original_floor:f64,
    pub water_depth:f64,
}
pub(in super::super::super) fn represented_column_floor(datum:f64,gain:Range,maximum_error:f64)->Result<f64>{
    if !datum.is_finite()||!gain.defined||gain.low<0.||!maximum_error.is_finite()||maximum_error<=0.{
        return Err("E_BINDING: actual finite solid gain and explicitly bounded hydraulic projection".into());
    }
    let bed=datum+(gain.low*0.5+gain.high*0.5);
    let represented=Range::exact(bed).sub(Range::exact(datum));
    let residual=represented.sub(gain);
    if !residual.defined||gain.low>0.&&represented.low<=0.||residual.low< -maximum_error||residual.high>maximum_error{
        return Err("E_EVIDENCE: actual hydraulic column representation cannot retain independently measured positive solid volume".into());
    }
    Ok(bed)
}
pub(in super::super::super) struct Exchange {
    pub represented_before:Vec<f64>,
    pub represented_after:Vec<f64>,
    pub total_body_volume_before:Range,
    pub total_body_volume_after:Range,
    pub net_body_volume_change:Range,
    pub moved_volume:Range,
    pub prescribed_work:Range,
}
/// Observe the pressure-work exchange associated with conservative body
/// occupancy repartition at fixed water volume. With an entirely submerged
/// rigid body translated horizontally, its *total* vertical moment is
/// constant, so the change in water's true gravitational potential over the
/// entire domain is the difference of the full-column head squares. It is
/// NOT generally the change of a fictitious raised-bed potential. This is
/// independently observed pressure work, separate from numerical
/// advection. A reciprocal body solve must balance it independently.
pub(in super::super::super) fn exchange(before:&[Range],after:&[Range],columns:&[WaterColumn],whole:Range,
    density:f64,gravity:f64,maximum_volume_residual:f64,maximum_head_error:f64,b:&mut Budget,c:&AtomicBool)->Result<Exchange>{
    if columns.is_empty()||columns.len()!=before.len()||columns.len()!=after.len()||!whole.defined||whole.low<=0.
        ||[density,gravity,maximum_volume_residual,maximum_head_error].into_iter().any(|v|!v.is_finite()||v<=0.){
        return Err("E_BINDING: complete actual moving-solid water and occupancy partition".into());
    }
    let e=Range::exact;
    let datum=columns.iter().map(|z|z.original_floor).fold(f64::INFINITY,f64::min);
    b.reserve(bytes(columns.len(),2*std::mem::size_of::<f64>())?)?;
    let mut before_beds=Vec::with_capacity(columns.len());
    let mut after_beds=Vec::with_capacity(columns.len());
    let (mut va,mut vz,mut moved,mut work)=(e(0.),e(0.),e(0.),e(0.));
    for ((&a,&z),&col) in before.iter().zip(after).zip(columns){
        b.charge(250,c)?;
        if !a.defined||!z.defined||a.low<0.||z.low<0.||!col.area.is_finite()||col.area<=0.
            ||!col.original_floor.is_finite()||!col.water_depth.is_finite()||col.water_depth<0.{
            return Err("E_NUMERIC: valid observed water-only column and actual displaced solid mass".into());
        }
        let area=e(col.area);
        let rise=|volume:Range|->Result<Range>{
            let v=volume.div(area);
            if !v.defined||v.high<0.{return Err("E_NUMERIC: directed originally nonnegative solid volume per column".into());}
            Ok(Range::interval(v.low.max(0.),v.high))
        };
        let x=rise(a)?;let y=rise(z)?;
        before_beds.push(represented_column_floor(col.original_floor,x,maximum_head_error)?);
        after_beds.push(represented_column_floor(col.original_floor,y,maximum_head_error)?);
        va=va.add(a);vz=vz.add(z);
        let delta=z.sub(a);
        let positive=Range::interval(delta.low.max(0.),delta.high.max(0.));
        moved=moved.add(positive);
        // Algebraically factor the two squares around a shared physical
        // datum; A*delta_head equals the independently clipped volume change.
        let relative=e(col.original_floor).sub(e(datum)).add(e(col.water_depth));
        let full_head_sum=e(2.).mul(relative).add(x).add(y);
        work=work.add(e(0.5).mul(delta).mul(full_head_sum));
    }
    let close=|r:Range|r.defined&&r.low>= -maximum_volume_residual&&r.high<=maximum_volume_residual;
    let delta=vz.sub(va);
    if !close(va.sub(whole))||!close(vz.sub(whole))||!close(delta)||!moved.defined{
        return Err("E_EVIDENCE: actual moving solid gained or lost occupied volume between water columns".into());
    }
    let work=work.mul(e(density)).mul(e(gravity));
    if !work.defined{return Err("E_EVIDENCE: finite independently observed physical body-actuator work".into());}
    Ok(Exchange{represented_before:before_beds,represented_after:after_beds,total_body_volume_before:va,total_body_volume_after:vz,
        net_body_volume_change:delta,moved_volume:moved,prescribed_work:work})
}

#[cfg(test)]
mod fixtures{
    use super::*;
    fn body()->[Triangle;4]{
        let a=[0.,0.,0.];let b=[1.,0.,0.];let c=[0.,0.,1.];let d=[0.,1.,0.];
        [[a,b,c],[a,d,b],[a,c,d],[b,d,c]]
    }
    #[test]
    fn affine_pressure_torque_observes_quadratic_true_moment_not_centroid_force(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let face=[[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]]];
        let col=Column{axes:[0,2],extents:[[-1.,2.],[-1.,1.]]};
        let result=exterior_pressure_wrench(&face,col,0,1,0.,Range::exact(3.),0.,0.1,&mut b,&c).unwrap();
        let contains=|v:Range,actual:f64|v.low<=actual&&v.high>=actual;
        assert!(contains(result.force[2],-4./3.));
        assert!(contains(result.moment[0],-5./12.));
        assert!(contains(result.moment[1],11./24.));
        assert!(!contains(result.moment[1],4./9.)); // centroid-force shortcut
        let shift=0.125;
        let moved=exterior_pressure_wrench(&face,col,0,1,shift,Range::exact(3.),0.,0.1,&mut b,&c).unwrap();
        assert!(contains(moved.moment[1],11./24.+shift*4./3.));
        assert!(contains(moved.moment[0],-5./12.));
    }
    #[test]
    fn exact_cross_cell_tetrahedron_shard_volume_and_face_grazing(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let columns=[Column{axes:[0,2],extents:[[-1.,0.25],[-1.,1.]]},
            Column{axes:[0,2],extents:[[0.25,1.],[-1.,1.]]},
            Column{axes:[0,2],extents:[[1.,2.],[-1.,1.]]}];
        let whole=super::super::volume(&body(),&mut b,&c).unwrap();
        let split=partition(&body(),&columns,whole,1e-12,&mut b,&c).unwrap();
        let analytic=0.75f64.powi(3)/6.;
        assert!(split[1].low<=analytic&&analytic<=split[1].high);
        assert!(split[0].low<=1./6.-analytic&&1./6.-analytic<=split[0].high);
        assert_eq!(split[2].high,0.);
        assert!(partition(&body(),&columns[1..],whole,1e-12,&mut b,&c).is_err());
        assert!(partition(&body(),&[columns[0],columns[0]],whole,1e-12,&mut b,&c).is_err());
    }
    #[test]
    fn half_ulp_rigid_translation_transfers_actual_tetra_shard_without_rounding_away_a_vertex(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=body();
        let shift=2f64.powi(-53);
        let right=Column{axes:[0,2],extents:[[1.,2.],[-1.,2.]]};
        let left=Column{axes:[0,2],extents:[[-1.,1.],[-1.,2.]]};
        let whole=super::super::volume(&source,&mut b,&c).unwrap();
        let translated=partition_translated(&source,&[left,right],whole,1e-12,Some((0,shift)),&mut b,&c).unwrap();
        let analytic=shift.powi(3)/6.;
        assert!(translated[1].low>0.&&translated[1].low<=analytic&&analytic<=translated[1].high);
        // Rounding p+shift in world coordinates first rounds the
        // rightmost x to 1 exactly and loses the complete positive shard.
        let rounded=source.map(|f|f.map(|mut p|{p[0]+=shift;p}));
        let old=sample(&rounded,right,&mut b,&c).unwrap();
        assert_eq!(old.high,0.);
    }
    #[test]
    fn swept_translation_binding_contains_real_cross_face_motion_not_just_nominal_pose(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let col=Column{axes:[0,2],extents:[[0.75,2.],[-1.,2.]]};
        let swept_volume=swept(&body(),col,0,Range::interval(0.,0.5),&mut b,&c).unwrap();
        let lower=0.25f64.powi(3)/6.;let upper=0.75f64.powi(3)/6.;
        assert!(swept_volume.low<=lower&&swept_volume.high>=upper);
        let middle=0.5f64.powi(3)/6.;
        assert!(swept_volume.low<middle&&swept_volume.high>middle);
    }
    #[test]
    fn exact_cross_cell_translation_conserves_solid_and_measures_actuator_work_without_adding_water(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let original=body();
        let shifted=original.map(|face|face.map(|p|[p[0]+0.5,p[1],p[2]]));
        let columns=[Column{axes:[0,2],extents:[[-1.,0.75],[-1.,1.]]},
            Column{axes:[0,2],extents:[[0.75,2.],[-1.,1.]]}];
        let whole=super::super::volume(&original,&mut b,&c).unwrap();
        let before=partition(&original,&columns,whole,1e-12,&mut b,&c).unwrap();
        let after=partition(&shifted,&columns,whole,1e-12,&mut b,&c).unwrap();
        let water=[WaterColumn{area:2.,original_floor:-1.,water_depth:2.5},
            WaterColumn{area:2.,original_floor:-1.,water_depth:3.}];
        let flow=exchange(&before,&after,&water,whole,1000.,8.,1e-12,1e-12,&mut b,&c).unwrap();
        let old_right=0.25f64.powi(3)/6.;let new_right=0.75f64.powi(3)/6.;
        let moved=new_right-old_right;
        assert!(flow.moved_volume.low<=moved&&moved<=flow.moved_volume.high);
        let expected_work=8000.*moved*(0.5+(new_right+old_right-1./6.)/2.);
        assert!(flow.prescribed_work.low-1e-9<=expected_work&&expected_work<=flow.prescribed_work.high+1e-9);
        assert!(flow.net_body_volume_change.low<=0.&&0.<=flow.net_body_volume_change.high);
        assert!(flow.total_body_volume_before.low<=1./6.&&1./6.<=flow.total_body_volume_before.high);
        assert!(flow.total_body_volume_after.low<=1./6.&&1./6.<=flow.total_body_volume_after.high);
        assert!(flow.represented_before[0]>flow.represented_after[0]&&flow.represented_before[1]<flow.represented_after[1]);
        assert!(exchange(&before,&[Range::exact(0.),after[1]],&water,whole,1000.,8.,1e-12,1e-12,&mut b,&c).is_err());
    }
    #[test]
    fn orthogonal_clip_forms_two_actual_caps_and_resolves_nondyadic_crossings(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let col=Column{axes:[0,2],extents:[[0.15,0.65],[0.2,0.72]]};
        let v=sample(&body(),col,&mut b,&c).unwrap();
        let a=|p:f64,z:f64|(1.-p-z).max(0.).powi(3)/6.;
        let expected=a(0.15,0.2)-a(0.65,0.2)-a(0.15,0.72)+a(0.65,0.72);
        assert!(v.low-1e-14<=expected&&expected<=v.high+1e-14&&v.low>0.);
    }
}

#[cfg(test)]
mod planar_strip_fixtures{
    use super::*;
    #[test]
    fn exact_original_cross_section_is_clipped_to_each_perpendicular_face_strip(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let row=section_strip(&original,0,0.25,0.,Some((2,[-0.5,0.25],0.)),&mut b,&c).unwrap();
        let col=section_strip(&original,2,0.25,0.,Some((0,[-0.5,0.25],0.)),&mut b,&c).unwrap();
        let cross_section=0.5*(0.75*0.75-0.5*0.5);
        assert!(row.low<=cross_section&&row.high>=cross_section);
        assert!(col.low<=cross_section&&col.high>=cross_section);
        let moved=section_strip(&original,0,0.375,0.125,Some((2,[-0.25,0.5],0.25)),&mut b,&c).unwrap();
        assert_eq!([moved.low,moved.high],[row.low,row.high]);
    }
}

#[cfg(test)]
mod free_surface_moment_fixtures{
    use super::*;
    #[test]
    fn exact_general_rotation_keeps_closed_original_volume_and_rotated_first_moment(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,2.,0.],[0.,0.,3.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let pose=RigidPose{centre:[0.;3],chart:[1.;3],shift:[0.,0.5,0.]};
        // The proper 120-degree diagonal rotation cycles x->y->z->x.
        let expected=[[0.,1.,0.],[0.,0.,2.],[3.,0.,0.]];
        for (point,out) in [x,y,z].into_iter().zip(expected){
            let face=RationalVertex::rigid_chart_binary64(point,pose.centre,pose.chart,&mut b,&c).unwrap();
            assert_eq!(face.presentation(&mut b,&c).unwrap().0,out);
        }
        let left=Column{axes:[0,2],extents:[[-1.,1.5],[-1.,3.]]};
        let right=Column{axes:[0,2],extents:[[1.5,4.],[-1.,3.]]};
        let low=rigid_column(&original,left,pose,1,0.,&mut b,&c).unwrap();
        let high=rigid_column(&original,right,pose,1,0.,&mut b,&c).unwrap();
        let encloses=|a:Range,z:f64|a.low<=z&&z<=a.high;
        assert!(encloses(low[0],7./8.)&&encloses(high[0],1./8.));
        assert!(encloses(low[1].add(high[1]),0.75));
    }
    #[test]
    fn exact_lateral_rigid_shell_reuses_source_and_keeps_each_wet_head_independent(){
        let c=AtomicBool::new(false);
        let budget=||Budget::new(1<<24,1<<28);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let pose=RigidPose{centre:[0.;3],chart:[1.;3],shift:[0.,0.125,0.]};
        let column=Column{axes:[0,2],extents:[[0.125,0.375],[0.0625,0.625]]};
        let mut ordinary=budget();let mut prepared=budget();
        let shell=RigidWetColumn::prepare(&original,column,pose,1,&mut prepared,&c).unwrap();
        let heads=[0.375,0.125,0.625,0.25,0.875,0.375];
        let mut first=None;
        for head in heads{
            let original=rigid_wet_column(&original,column,pose,1,head,&mut ordinary,&c).unwrap();
            let actual=shell.at_head(head,&mut prepared,&c).unwrap();
            for (a,z) in actual.into_iter().zip(original){
                assert!(a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high);
            }
            if head==0.125{assert!(actual.iter().all(|q|q.low==0.&&q.high==0.));}
            if head==0.375{
                let comparable=actual.map(|q|(q.low,q.high));
                if let Some(first)=first{assert_eq!(comparable,first);}else{first=Some(comparable);}
            }
        }
        assert!(prepared.work<ordinary.work);
    }
    #[test]
    fn exact_original_bearing_cap_first_moment_matches_separately_integrated_outer_torque(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let left=Column{axes:[0,2],extents:[[-2.,0.5],[-2.,2.]]};
        let right=Column{axes:[0,2],extents:[[0.5,2.],[-2.,2.]]};
        let r=Range::exact;
        let old=Yaw{axis:1,pivot:[0.;3],parameter:0.};
        let arm=yaw_section_arm(&original,0,0.5,(2,[-2.,2.],0.),old,&mut b,&c).unwrap();
        let encloses=|a:Range,z:f64|a.low<=z&&z<=a.high;
        assert!(encloses(arm,1./48.));
        let full=yaw_exterior(&original,left,old,r(2.),0.,0.1,&mut b,&c).unwrap()
            .add(yaw_exterior(&original,right,old,r(3.),0.,0.1,&mut b,&c).unwrap());
        assert!(encloses(full.moment[1],-1./48.));
        let new=Yaw{parameter:0.25,..old};
        let old_volume=yaw_volume(&original,right,old,&mut b,&c).unwrap();
        let new_volume=yaw_volume(&original,right,new,&mut b,&c).unwrap();
        let total=yaw_volume(&original,left,new,&mut b,&c).unwrap().add(new_volume);
        assert!(encloses(total,1./6.)&&(old_volume.low>new_volume.high||new_volume.low>old_volume.high));
        let (point,_) = RationalVertex::yaw_binary64(x,[0.;3],1,0.25,&mut b,&c).unwrap().presentation(&mut b,&c).unwrap();
        assert!((point[0]-15./17.).abs()<1e-14&&(point[2]+8./17.).abs()<1e-14);
    }
    #[test]
    fn exact_spatial_wet_cap_integrates_pressure_times_local_arm_not_product_of_centroids(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let pose=RigidPose{centre:[0.;3],chart:[0.;3],shift:[0.;3]};
        let strip=(2,[-1.,2.]);
        let force=rigid_wet_cap(&original,0,0.5,strip,pose,1,0.25,None,&mut b,&c).unwrap();
        let y=rigid_wet_cap(&original,0,0.5,strip,pose,1,0.25,Some(1),&mut b,&c).unwrap();
        let z=rigid_wet_cap(&original,0,0.5,strip,pose,1,0.25,Some(2),&mut b,&c).unwrap();
        let batch=rigid_wet_cap_load(&original,0,0.5,strip,pose,1,0.25,&mut b,&c).unwrap();
        let tuple=|v:Range|(v.low,v.high,v.defined);
        assert_eq!(batch.map(tuple),[force,z,y].map(tuple));
        // Coincident exterior face: preserve the directed enclosure of
        // both possible adjacent cap interpretations, including zero.
        let on_face=rigid_wet_cap_load(&original,0,0.,strip,pose,1,0.25,&mut b,&c).unwrap();
        assert_eq!(on_face.map(tuple),[None,Some(2),Some(1)].map(|arm|{
            tuple(rigid_wet_cap(&original,0,0.,strip,pose,1,0.25,arm,&mut b,&c).unwrap())
        }));
        assert!(on_face.iter().all(|q|q.low<=0.&&q.high>=0.)&&on_face[0].high>0.);
        let dry=rigid_wet_cap_load(&original,0,0.5,strip,pose,1,-0.125,&mut b,&c).unwrap();
        assert_eq!(dry.map(tuple),[(0.,0.,true);3]);
        let has=|r:Range,a:f64|r.low<=a&&a<=r.high;
        assert!(has(force,5./384.)&&has(y,1./1024.)&&has(z,17./6144.));
        let column=Column{axes:[0,2],extents:[[-1.,0.5],[-1.,2.]]};
        let measure=rigid_wet_column(&original,column,pose,1,0.25,&mut b,&c).unwrap();
        assert!(has(measure[0],5./64.)&&measure[2].low>0.);
        let turn=RigidPose{chart:[1.;3],..pose};
        let fresh=rigid_wet_column(&original,column,turn,1,0.25,&mut b,&c).unwrap();
        assert!(has(fresh[0],5./64.)); // arbitrary exact proper rotation of this symmetric tetrahedron
        let section=rigid_wet_section_area(&original,0,0.5,strip,turn,1,0.125,0.25,&mut b,&c).unwrap();
        // Independent integral of the section width 1/2-y, over the
        // actually wetted ribbon above 1/8 and below 1/4.
        assert!(has(section,5./128.));
        assert_eq!(rigid_wet_section_area(&original,0,0.5,strip,turn,1,0.25,0.125,&mut b,&c).unwrap().high,0.);
        let moved=RigidPose{shift:[1.,0.,0.],..turn};
        assert_eq!(rigid_wet_section_area(&original,0,0.5,strip,moved,1,0.125,0.25,&mut b,&c).unwrap().high,0.);
    }
    #[test]
    fn exact_clipped_material_second_moments_admit_distributed_not_point_drag(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let hull=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let col=Column{axes:[0,2],extents:[[-1.,2.],[-1.,2.]]};
        let p=RigidPose{centre:[0.;3],chart:[0.;3],shift:[0.;3]};
        let full=rigid_drag_moments(&hull,col,p,1,None,&mut b,&c).unwrap();
        let wet=rigid_drag_moments(&hull,col,p,1,Some(0.5),&mut b,&c).unwrap();
        let has=|r:Range,q:f64|r.low<=q&&q<=r.high;
        assert!(has(full.volume,1./6.)&&has(full.first[1],1./24.)&&has(full.second[1][1],1./60.));
        assert!(has(full.second[0][1],1./120.)&&has(full.second[1][0],1./120.));
        assert!(has(wet.volume,7./48.)&&has(wet.first[1],11./384.)&&has(wet.second[1][1],1./120.));
        // A centroid torque proxy loses this actual angular dissipation
        // even while retaining the same total mass and first moment.
        assert!(wet.second[1][1].low>wet.first[1].square().div(wet.volume).high);
    }
    #[test]
    fn actual_partially_wet_neighbours_have_distinct_truncated_cap_pressure_and_conserve_original_volume(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let left=Column{axes:[0,2],extents:[[-1.,0.5],[-1.,2.]]};
        let right=Column{axes:[0,2],extents:[[0.5,2.],[-1.,2.]]};
        let r=Range::exact;
        let low=wet_spatial_volume_moment(&original,left,1,0.25,[0.;3],-1.,&mut b,&c).unwrap();
        let high=wet_spatial_volume_moment(&original,right,1,0.5,[0.;3],-1.,&mut b,&c).unwrap();
        let encloses=|a:Range,z:f64|a.low<=z&&z<=a.high;
        assert!(encloses(low[0],5./64.)&&encloses(high[0],1./48.));
        let strip=(2,[-1.,2.],0.);
        let cap_l=wet_section_pressure(&original,0,0.5,0.,strip,1,r(0.25),0.,&mut b,&c).unwrap();
        let cap_r=wet_section_pressure(&original,0,0.5,0.,strip,1,r(0.5),0.,&mut b,&c).unwrap();
        assert!(encloses(cap_l,5./384.)&&encloses(cap_r,1./24.));
        let full=wet_exterior_wrench(&original,left,1,[0.;3],0.25,-1.,&mut b,&c).unwrap()
            .add(wet_exterior_wrench(&original,right,1,[0.;3],0.5,-1.,&mut b,&c).unwrap());
        assert!(encloses(full.force[0],-11./384.)&&encloses(full.force[1],19./192.)&&encloses(full.force[2],0.));
        assert!(encloses(cap_l.sub(cap_r),-11./384.));
        // A whole submerged cross-section times head difference would
        // incorrectly report -1/32 in the same source geometry.
        assert!(!encloses(cap_l.sub(cap_r),-1./32.));
    }
    #[test]
    fn exact_tetra_wet_volume_first_moment_and_original_surface_force_agree(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let [a,x,y,z]=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let original=[[a,x,z],[a,y,x],[a,z,y],[x,y,z]];
        let [volume,moment]=wet_volume_moment(&original,1,0.5,0.,-1.,&mut b,&c).unwrap();
        let encloses=|r:Range,x:f64|r.low<=x&&r.high>=x;
        assert!(encloses(volume,7./48.));
        assert!(encloses(moment,67./384.));
        let moved=wet_volume_moment(&original,1,0.75,0.25,-1.,&mut b,&c).unwrap();
        assert!(encloses(moved[0],7./48.)&&encloses(moved[1],67./384.+7./192.));
        assert_eq!(wet_volume_moment(&original,1,-0.5,0.,-1.,&mut b,&c).unwrap()[0].high,0.);
        let cell=Column{axes:[0,2],extents:[[-0.5,1.5],[-0.5,1.5]]};
        let load=wet_exterior_wrench(&original,cell,1,[0.;3],0.5,-1.,&mut b,&c).unwrap();
        assert!(encloses(load.force[0],0.)&&encloses(load.force[2],0.)&&encloses(load.force[1],7./48.));
    }
}
