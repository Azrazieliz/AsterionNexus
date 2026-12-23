//! Independently prove the covered section of a moving whole-cell bed.
//! Geometry may straddle cell edges; cell assignment comes from pressure
//! domain authority, not from triangulation incidence.
use super::*;
use crate::{native_geometry::orientation_2d,owned_mechanics::affine_impact::dyadic_scaled};
use num_bigint::{BigInt,Sign};
use std::cmp::Ordering;

type Point=[f64;2];
type Triangle=[Point;3];
type Rect=[[f64;2];2];

fn determinant([a,z,p]:Triangle,b:&mut Budget,c:&AtomicBool)->Result<BigInt>{
    // Binary64 source coordinates have at most 2098 scaled bits; product
    // and enormous-coordinate subtraction stay exact. Charge a worst-case
    // limb product before those native multiplications.
    b.charge(42_000,c)?;
    let [a,z,p]=[a,z,p].map(|q|q.map(dyadic_scaled));
    Ok((&z[0]-&a[0])*(&p[1]-&a[1])-(&z[1]-&a[1])*(&p[0]-&a[0]))
}
fn positive_overlap(a:&Triangle,z:&Triangle,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // For two CCW convex triangles, an edge of either is a separating
    // axis iff all vertices of the other are on or outside it. Exact
    // shared edges and points therefore do not count as covering area.
    for (p,q) in [(a,z),(z,a)]{
        for i in 0..3{
            let mut inside=false;
            for r in q{
                if orientation_2d([p[i],p[(i+1)%3],*r],b,c)?==Ordering::Greater{inside=true;break;}
            }
            if !inside{return Ok(false);}
        }
    }
    Ok(true)
}
fn bounds(points:&Triangle)->Rect{
    std::array::from_fn(|i|[points.iter().map(|p|p[i]).fold(f64::INFINITY,f64::min),
        points.iter().map(|p|p[i]).fold(f64::NEG_INFINITY,f64::max)])
}
fn open_boxes(a:Rect,z:Rect)->bool{(0..2).all(|i|a[i][0]<z[i][1]&&z[i][0]<a[i][1])}
fn overlaps_cell(points:&Triangle,k:Rect,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let a=[k[0][0],k[1][0]];let z=[k[0][1],k[1][1]];
    let q=[z[0],a[1]];let p=[a[0],z[1]];
    Ok(positive_overlap(points,&[a,q,z],b,c)?||positive_overlap(points,&[a,z,p],b,c)?)
}
/// Closed projected intersection, rather than area-only overlap. The
/// tracer's corridor is an enclosing rectangle; if an original triangle
/// even grazes it we still check the upper floor for the whole interval.
pub(super) fn may_touch_corridor(mut points:Triangle,corridor:Rect,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(42,c)?;
    let bb=bounds(&points);
    if (0..2).any(|axis|bb[axis][0]>corridor[axis][1]||bb[axis][1]<corridor[axis][0]){return Ok(false);}
    match orientation_2d(points,b,c)?{
        Ordering::Less=>points.swap(1,2),
        Ordering::Greater=>{},
        Ordering::Equal=>return Err("E_BINDING: verified tracer floor source triangle lost projected area".into()),
    }
    let corners=[
        [corridor[0][0],corridor[1][0]],[corridor[0][1],corridor[1][0]],
        [corridor[0][1],corridor[1][1]],[corridor[0][0],corridor[1][1]],
    ];
    for i in 0..3{
        let mut separated=true;
        for r in corners{
            if orientation_2d([points[i],points[(i+1)%3],r],b,c)?!=Ordering::Less{
                separated=false;
                break;
            }
        }
        if separated{return Ok(false);}
    }
    Ok(true)
}
#[cfg(test)]
fn reject_extra(covered:&[Triangle],mut actual:Triangle,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let box_actual=bounds(&actual);
    match orientation_2d(actual,b,c)?{
        Ordering::Equal=>return Ok(()),
        Ordering::Less=>actual.swap(1,2),
        Ordering::Greater=>{},
    }
    for &source in covered{
        b.charge(26,c)?;
        if !open_boxes(bounds(&source),box_actual){continue;}
        let face=if orientation_2d(source,b,c)?==Ordering::Less{[source[0],source[2],source[1]]}else{source};
        if positive_overlap(&face,&actual,b,c)?{
            return Err("E_BINDING: unassigned original moving body triangles double-cover its hydraulic pressure domain".into());
        }
    }
    Ok(())
}
pub(super) fn reject_extra_in_cell(mut p:Triangle,cell:usize,columns:usize,origin:[f64;2],spacing:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    match orientation_2d(p,b,c)?{
        Ordering::Equal=>return Ok(()),
        Ordering::Less=>p.swap(1,2),
        Ordering::Greater=>{},
    }
    let mid=[origin[0]+(cell%columns)as f64*spacing[0],origin[1]+(cell/columns)as f64*spacing[1]];
    let rect=std::array::from_fn(|i|[mid[i]-0.5*spacing[i],mid[i]+0.5*spacing[i]]);
    if open_boxes(bounds(&p),rect)&&overlaps_cell(&p,rect,b,c)?{
        return Err("E_BINDING: an unassigned moving face occupies the stationary remainder of a partial hydraulic cell".into());
    }
    Ok(())
}
/// Compare the complete actual horizontal-face remainder against all
/// matching hydraulic datums. Open intersection (not a touching seam)
/// is displaced area even when it lies in a cell absent from the enrollment.
pub(super) fn reject_unassigned_bed(unassigned:&[(Triangle,f64)],base:&[f64],offset:f64,columns:usize,
    origin:[f64;2],spacing:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if unassigned.is_empty(){return Ok(());}
    if columns==0||base.len()<columns||base.len()%columns!=0{return Err("E_BINDING: actual rectangular hydraulic footprint".into());}
    let rows=base.len()/columns;
    b.with_live_scope(|b|{
        b.reserve(bytes(columns.checked_add(rows).ok_or("E_LIMIT: hydraulic remainder axis extent")?,16)?)?;
        let mut edges=[Vec::<[f64;2]>::with_capacity(columns),Vec::<[f64;2]>::with_capacity(rows)];
        for (axis,count) in [columns,rows].into_iter().enumerate(){
            for index in 0..count{
                b.charge(24,c)?;
                let center=origin[axis]+index as f64*spacing[axis];
                let lo=center-0.5*spacing[axis];
                let hi=center+0.5*spacing[axis];
                if !lo.is_finite()||!hi.is_finite()||lo>=hi||edges[axis].last().is_some_and(|p|p[0]>=lo||p[1]>=hi){
                    return Err("E_BINDING: independently resolved monotone actual bed cell extents".into());
                }
                edges[axis].push([lo,hi]);
            }
        }
        for &(mut triangle,plane) in unassigned{
            match orientation_2d(triangle,b,c)?{
                Ordering::Equal=>continue,
                Ordering::Less=>triangle.swap(1,2),
                Ordering::Greater=>{},
            }
            let bbox=bounds(&triangle);
            let search=|axis:usize|edges[axis].partition_point(|p|p[1]<=bbox[axis][0])..
                edges[axis].partition_point(|p|p[0]<bbox[axis][1]);
            b.charge(bytes(columns.ilog2()as usize+rows.ilog2()as usize+2,12)?,c)?;
            let xs=search(0);
            let ys=search(1);
            for y in ys{for x in xs.clone(){
                b.charge(30,c)?;
                if base[y*columns+x]+offset==plane&&overlaps_cell(&triangle,[edges[0][x],edges[1][y]],b,c)?{
                    return Err("E_BINDING: actual unassigned moving floor face has positive area at an enrolled hydraulic bed datum".into());
                }
            }}
        }
        Ok(())
    })
}
struct Grid{axis:[Vec<[f64;2]>;2],columns:usize,rows:usize}
impl Grid{
    fn new(total:usize,columns:usize,origin:[f64;2],spacing:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if columns==0||total<columns||total%columns!=0||spacing.iter().any(|d|!d.is_finite()||*d<=0.){
            return Err("E_TYPE: actual rectangular hydraulic footprint frame".into());
        }
        let rows=total/columns;
        b.reserve(bytes(columns.checked_add(rows).ok_or("E_LIMIT: hydraulic cell axis extent")?,16)?)?;
        let mut axis=[Vec::with_capacity(columns),Vec::with_capacity(rows)];
        for i in 0..2{
            let count=if i==0{columns}else{rows};
            let dx=dyadic_scaled(spacing[i]);
            for k in 0..count{
                b.charge(550,c)?;
                let center=origin[i]+k as f64*spacing[i];
                let lo=center-0.5*spacing[i];let hi=center+0.5*spacing[i];
                if !lo.is_finite()||!hi.is_finite()||lo>=hi||axis[i].last().is_some_and(|p:&[f64;2]|p[1]!=lo)
                    ||dyadic_scaled(hi)-dyadic_scaled(lo)!=dx{
                    return Err("E_UNIDENTIFIED: represented original cell rectangles need one exact nonoverlapping physical spacing".into());
                }
                axis[i].push([lo,hi]);
            }
        }
        Ok(Self{axis,columns,rows})
    }
    fn rect(&self,cell:usize)->Rect{[self.axis[0][cell%self.columns],self.axis[1][cell/self.columns]]}
    fn domain(&self)->Rect{[[self.axis[0][0][0],self.axis[0][self.columns-1][1]],
        [self.axis[1][0][0],self.axis[1][self.rows-1][1]]]}
}
/// A single translating body may retain discrete terraces. Bijections
/// between original and represented moving planes prevent contact eligibility
/// from changing silently when two close datums round to the same height.
pub(super) fn prove_terraces(faces:&[(Triangle,f64)],cells:&[(usize,f64,f64)],total:usize,columns:usize,
    origin:[f64;2],spacing:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    use std::collections::BTreeMap;
    if faces.is_empty()||cells.is_empty(){return Err("E_BINDING: actual moving pressure terraces are absent".into());}
    let key=|v:f64|if v==0.{0}else{v.to_bits()};
    b.with_live_scope(|b|{
        b.reserve(bytes(cells.len(),160)?.checked_add(bytes(faces.len(),112)?).ok_or("E_LIMIT: actual pressure terrace partition")?)?;
        let mut current=BTreeMap::<u64,(u64,Vec<usize>,Vec<Triangle>)>::new();
        let mut originals=BTreeMap::new();
        for &(id,datum,pose) in cells{
            b.charge(54,c)?;
            if !datum.is_finite()||!pose.is_finite(){return Err("E_NUMERIC: finite actual pressure terraces".into());}
            let native=key(datum);let moved=key(pose);
            if originals.insert(native,moved).is_some_and(|prior|prior!=moved){
                return Err("E_BINDING: one authored hydraulic datum moved to multiple represented terraces".into());
            }
            let row=current.entry(moved).or_insert_with(||(native,vec![],vec![]));
            if row.0!=native{return Err("E_UNIDENTIFIED: distinct original hydraulic terraces collapse in the actual translated geometry".into());}
            row.1.push(id);
        }
        for &(triangle,pose) in faces{
            b.charge(48,c)?;
            if !pose.is_finite(){return Err("E_NUMERIC: finite actual pressure facet height".into());}
            current.get_mut(&key(pose)).ok_or("E_BINDING: a moving pressure facet occupies no admitted hydraulic terrace")?.2.push(triangle);
        }
        for (_,owned,triangles) in current.values(){
            b.charge(28,c)?;
            // Independently verify open-area exclusivity and exact complete
            // coverage for the actual original cell union at each datum.
            prove(triangles,owned,total,columns,origin,spacing,b,c)?;
        }
        Ok(())
    })
}
/// All input triangles are actual source-geometry XY (projected through
/// the chosen hydraulic vertical axis). Coplanarity and source incidence
/// are checked by the caller, independently of this coverage proof.
pub(super) fn prove(points:&[Triangle],owned:&[usize],total:usize,columns:usize,origin:[f64;2],spacing:[f64;2],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    prove_area(points,owned,total,columns,origin,spacing,None,b,c)
}
pub(super) fn prove_fraction(points:&[Triangle],cell:usize,fraction:f64,total:usize,columns:usize,origin:[f64;2],spacing:[f64;2],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    if !fraction.is_finite()||fraction<=0.||fraction>=1.{return Err("E_SCOPE: strict partial-cell area fraction".into());}
    prove_area(points,&[cell],total,columns,origin,spacing,Some(fraction),b,c)
}
fn prove_area(points:&[Triangle],owned:&[usize],total:usize,columns:usize,origin:[f64;2],spacing:[f64;2],fraction:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        if points.is_empty()||owned.is_empty(){return Err("E_BINDING: actual populated rigid footprint".into());}
        let grid=Grid::new(total,columns,origin,spacing,b,c)?;
        let domain=grid.domain();
        b.reserve(bytes(points.len(),112)?.checked_add(bytes(total,1)?).and_then(|n|n.checked_add(12_288))
            .ok_or("E_LIMIT: exact rigid bottom footprint scratch")?)?;
        let mut admitted=vec![false;total];
        for &i in owned{
            b.charge(8,c)?;
            if std::mem::replace(admitted.get_mut(i).ok_or("E_BINDING: actual owned hydraulic cell")?,true){
                return Err("E_BINDING: duplicate rigid bottom footprint cell".into());
            }
        }
        let mut occupied=BigInt::from(0u8);
        let mut triangles=Vec::with_capacity(points.len());
        for &row in points{
            for p in row{
                b.charge(12,c)?;
                if (0..2).any(|i|!p[i].is_finite()||p[i]<domain[i][0]||p[i]>domain[i][1]){
                    return Err("E_BINDING: rigid bottom footprint leaves the original liquid domain".into());
                }
            }
            let exact=determinant(row,b,c)?;
            let triangle=match exact.sign(){
                Sign::NoSign=>return Err("E_BINDING: degenerate actual rigid bottom triangle".into()),
                Sign::Minus=>{occupied-=exact;[row[0],row[2],row[1]]},
                Sign::Plus=>{occupied+=exact;row},
            };
            let bb=bounds(&triangle);
            // Bound candidates on each grid axis before checking cell
            // membership. Exact edge touches are not extra pressure area.
            let xs=grid.axis[0].partition_point(|p|p[1]<=bb[0][0])..grid.axis[0].partition_point(|p|p[0]<bb[0][1]);
            let ys=grid.axis[1].partition_point(|p|p[1]<=bb[1][0])..grid.axis[1].partition_point(|p|p[0]<bb[1][1]);
            b.charge(u64::try_from(grid.columns.ilog2()+grid.rows.ilog2()+4)?.checked_mul(12).ok_or("E_LIMIT: footprint axis work")?,c)?;
            for y in ys{for x in xs.clone(){
                b.charge(14,c)?;
                let cell=y*columns+x;
                if !admitted[cell]&&overlaps_cell(&triangle,grid.rect(cell),b,c)?{
                    return Err("E_BINDING: actual moving footprint covers an unowned hydraulic cell".into());
                }
            }}
            for (p,previous) in &triangles{
                b.charge(12,c)?;
                if open_boxes(*previous,bb)&&positive_overlap(p,&triangle,b,c)?{
                    return Err("E_BINDING: independently detected positive-area overlap in rigid moving-bottom coverage".into());
                }
            }
            triangles.push((triangle,bb));
        }
        b.charge(45_000,c)?;
        let need=dyadic_scaled(spacing[0])*dyadic_scaled(spacing[1])*BigInt::from(owned.len())*2u8;
        let agrees=if let Some(part)=fraction{b.charge(42_000,c)?;(occupied<<1074usize)==need*dyadic_scaled(part)}else{occupied==need};
        if !agrees{return Err("E_BINDING: exact moving-bottom triangle area differs from admitted hydraulic coverage".into());}
        Ok(())
    })
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn large_original_triangles_cross_cell_seams_without_per_cell_mesh_cuts(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let p=[[[0.,0.],[2.,0.],[2.,1.]],[[0.,0.],[2.,1.],[0.,1.]]];
        assert!(prove(&p,&[0,1],4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_ok());
        assert!(prove(&p,&[0,2],4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
        assert!(prove(&p[..1],&[0,1],4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
        assert!(prove(&[p[0],p[0]],&[0,1],4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
        assert!(reject_extra(&p,[[0.,0.],[1.,0.],[1.,0.5]],&mut b,&c).is_err());
        assert!(reject_extra(&p,[[0.,1.],[2.,1.],[1.,2.]],&mut b,&c).is_ok());
    }
    #[test]
    fn nonrectangular_mesh_union_has_no_hidden_area_in_the_missing_corner(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let triangles=[
            [[0.,0.],[2.,0.],[2.,1.]],[[0.,0.],[2.,1.],[1.,1.]],
            [[0.,0.],[1.,1.],[0.,2.]],[[0.,2.],[1.,1.],[1.,2.]],
        ];
        assert!(prove(&triangles,&[0,1,2],4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_ok());
        let mut changed=triangles;
        changed[3][2]=[1.25,2.];
        assert!(prove(&changed,&[0,1,2],4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
    }
    #[test]
    fn known_half_cell_area_is_measured_independently_of_the_declared_fraction(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let triangle=[[[0.,0.],[1.,0.],[1.,1.]]];
        assert!(prove_fraction(&triangle,0,0.5,4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_ok());
        assert!(prove_fraction(&triangle,0,0.75,4,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
        assert!(reject_extra_in_cell([[0.,0.],[1.,1.],[0.,1.]],0,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
        assert!(reject_extra_in_cell([[1.,0.],[2.,0.],[1.,1.]],0,2,[0.5,0.5],[1.,1.],&mut b,&c).is_ok());
    }
    #[test]
    fn diagonal_patch_leaves_its_box_corner_wet_but_does_not_hide_exact_grazing(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let floor=[[0.,0.],[1.,0.],[1.,1.]];
        assert!(!may_touch_corridor(floor,[[0.125,0.25],[0.625,0.875]],&mut b,&c).unwrap());
        assert!(may_touch_corridor(floor,[[0.125,0.25],[0.25,0.875]],&mut b,&c).unwrap());
        assert!(may_touch_corridor(floor,[[0.125,0.25],[0.125,0.875]],&mut b,&c).unwrap());
    }
}

#[cfg(test)]
mod future_unassigned_bed_fixtures{
    use super::*;
    #[test]
    fn actual_discrete_terraces_keep_independent_full_cell_unions(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<25);
        let p=[[0.,0.],[1.,0.],[1.,1.]];
        let q=[[0.,0.],[1.,1.],[0.,1.]];
        let r=[[1.,0.],[2.,0.],[2.,1.]];
        let s=[[1.,0.],[2.,1.],[1.,1.]];
        let shape=[(p,0.25),(q,0.25),(r,0.75),(s,0.75)];
        let cells=[(0,0.,0.25),(1,0.5,0.75)];
        assert!(prove_terraces(&shape,&cells,2,2,[0.5,0.5],[1.,1.],&mut b,&c).is_ok());
        let crossed=[(p,0.75),(q,0.75),(r,0.25),(s,0.25)];
        assert!(prove_terraces(&crossed,&cells,2,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
        assert!(prove_terraces(&shape,&[(0,0.,0.25),(1,0.5,0.25)],2,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
    }
    #[test]
    fn actual_bed_ownership_includes_omitted_neighbour_but_not_edge_contact_or_other_heights(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<25);
        let datum=[0.,0.];
        let near=[[1.,0.],[2.,0.],[1.,1.]];
        assert!(reject_unassigned_bed(&[(near,0.125)],&datum,0.125,2,[0.5,0.5],[1.,1.],&mut b,&c).is_err());
        assert!(reject_unassigned_bed(&[(near,0.25)],&datum,0.125,2,[0.5,0.5],[1.,1.],&mut b,&c).is_ok());
        let edge=[[2.,0.],[3.,0.],[2.,1.]];
        assert!(reject_unassigned_bed(&[(edge,0.125)],&datum,0.125,2,[0.5,0.5],[1.,1.],&mut b,&c).is_ok());
    }
}
