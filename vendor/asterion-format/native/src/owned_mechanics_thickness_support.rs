//! Exact thickness support for two independently deforming faces whose
//! actual signed material anchors retain a constant relative gap vector.
//! Tangential shape motion is allowed; a separate plane bound must keep
//! all non-anchored vertices on the outward side throughout the cell.
use super::{all_defined,cross,dot,plane_terms,subtract,Budget,Point,Range,Result,Triangle,Value};
use crate::native_geometry::{exact_affine_enclosure,exact_radius_distance_order};
use std::{cmp::Ordering,sync::atomic::AtomicBool};
type Plain=[f64;3];

#[derive(Clone,Copy)]
pub(super) struct Support{
    pub direction:Plain,pub relation:Ordering,pub metric_threshold:Option<Ordering>,
    pub anchored:[usize;2],pub exact_outward_plane_vertices:[[bool;3];2],
}
fn anchor_difference(values:[[f64;3];6],weights:[[f64;3];2],b:&mut Budget,c:&AtomicBool)->Result<Option<Plain>>{
    let [a,z]=weights;let scaled=[-a[0],-a[1],-a[2],z[0],z[1],z[2]];
    let mut result=[0.;3];
    for axis in 0..3{
        let coordinates=values.map(|v|v[axis]);
        let [lo,hi]=exact_affine_enclosure(&scaled,&coordinates,0.,b,c)?;
        if lo!=hi{return Ok(None);}result[axis]=lo;
    }
    Ok(Some(result))
}
fn projected_identity(values:[[f64;3];6],reference:[usize;2],side:usize,vertex:usize,direction:Plain,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let p=values[3*side+vertex];let z=values[3*side+reference[side]];
    let [x,y,t]=direction;
    let [lo,hi]=exact_affine_enclosure(&[x,y,t,-x,-y,-t],&[p[0],p[1],p[2],z[0],z[1],z[2]],0.,b,c)?;
    Ok(lo==0.&&hi==0.)
}
pub(super) fn derive(a:&Triangle,z:&Triangle,weights:[[f64;3];2],sources:&[Value],maximum_depth:usize,
    observation:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Option<Support>>{
    if weights.iter().flatten().any(|v|!v.is_finite()||*v<0.){return Ok(None);}
    for w in weights{if exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{return Ok(None);}}
    let Some(left)=weights[0].iter().position(|v|*v>0.)else{return Ok(None);};
    let Some(right)=weights[1].iter().position(|v|*v>0.)else{return Ok(None);};
    let anchored=[left,right];
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        for (row,id) in a.vertices.into_iter().chain(z.vertices).enumerate(){
            for axis in 0..3{
                if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{return Ok(None);}
            }
        }
        let Some(direction)=anchor_difference(base,weights,b,c)?else{return Ok(None);};
        if direction==[0.;3]{return Ok(None);}
        let mut same_plane=[[true;3];2];
        for (term,positions) in std::iter::once((0usize,base)).chain(basis.into_iter().enumerate().map(|(i,(_,v,_))|(i+1,v))){
            if term>0&&anchor_difference(positions,weights,b,c)?!=Some([0.;3]){return Ok(None);}
            for side in 0..2{for vertex in 0..3{
                if same_plane[side][vertex]&&!projected_identity(positions,anchored,side,vertex,direction,b,c)?{
                    if weights[side][vertex]>0.{return Ok(None);}
                    same_plane[side][vertex]=false;
                }
            }}
        }
        let relation=exact_radius_distance_order(direction,[a.radius,z.radius],b,c)?;
        let metric_threshold=observation.map(|threshold|exact_radius_distance_order(direction,[threshold,0.],b,c)).transpose()?;
        Ok(Some(Support{direction,relation,metric_threshold,anchored,exact_outward_plane_vertices:same_plane}))
    })();
    b.live_bytes=baseline;result
}
pub(super) fn proves(scope:Support,a:[Point;3],z:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(96,c)?;
    if !all_defined(&a)||!all_defined(&z){return Ok(false);}
    let direction=scope.direction.map(Range::exact);
    for (side,vertices) in [a,z].into_iter().enumerate(){
        let anchor=vertices[scope.anchored[side]];
        for (index,point) in vertices.into_iter().enumerate(){
            if scope.exact_outward_plane_vertices[side][index]{continue;}
            let delta=dot(direction,subtract(point,anchor));
            if !delta.defined||side==0&&delta.high>0.||side==1&&delta.low<0.{return Ok(false);}
        }
    }
    Ok(true)
}

/// The finite vertex pair defines a valid common normal when the two
/// complete oriented support cones oppose along its actual relative
/// vector. This is a geometric statement for the entire cell, even
/// while the direction and length vary independently in world space.
#[derive(Clone,Copy)]
pub(super) struct MovingCorner{
    pub anchors:[usize;2],pub direction:[Range;3],pub squared:Range,
    pub thickness:Option<Ordering>,pub metric_threshold:Option<Ordering>,
}
fn strict_compare(squared:Range,radius:Range)->Option<Ordering>{
    let band=radius.square();
    if !squared.defined||!band.defined{return None;}
    if squared.low>band.high{Some(Ordering::Greater)}
    else if squared.high<band.low{Some(Ordering::Less)}
    else{None}
}

pub(super) fn moving_corner(a:[Point;3],z:[Point;3],radii:[f64;2],metric:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<MovingCorner>>{
    if !all_defined(&a)||!all_defined(&z){return Ok(None);}
    let total=Range::exact(radii[0]).add(Range::exact(radii[1]));
    if !total.defined{return Ok(None);}
    for (i,p) in a.into_iter().enumerate(){for (j,q) in z.into_iter().enumerate(){
        b.charge(96,c)?;
        let direction=subtract(q,p);
        let squared=direction.into_iter().fold(Range::exact(0.),|sum,coordinate|sum.add(coordinate.square()));
        if !squared.defined||squared.low<=0.{continue;}
        let thickness=strict_compare(squared,total);
        let metric_threshold=metric.and_then(|threshold|strict_compare(squared,Range::exact(threshold)));
        if thickness.is_none()&&metric_threshold.is_none(){continue;}
        let mut supported=true;
        for (k,point) in a.into_iter().enumerate(){
            if k==i{continue;}
            let delta=dot(direction,subtract(point,p));
            if !delta.defined||delta.high>0.{supported=false;break;}
        }
        if !supported{continue;}
        for (k,point) in z.into_iter().enumerate(){
            if k==j{continue;}
            let delta=dot(direction,subtract(point,q));
            if !delta.defined||delta.low<0.{supported=false;break;}
        }
        if supported{return Ok(Some(MovingCorner{anchors:[i,j],direction,squared,thickness,metric_threshold}));}
    }}
    Ok(None)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_variable_world_distance_has_independent_nearest_support_and_no_boundary_law(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let point=|v:[f64;3]|v.map(Range::exact);
        let first=[point([0.,0.,0.]),point([-0.5,-0.75,0.]),point([-0.5,0.,0.8])];
        let last=[[
            Range::interval(1.,1.05),Range::interval(0.15,0.2),Range::interval(0.1,0.15)],
            point([1.5,0.4,0.]),point([1.6,0.1,0.75])];
        let separated=moving_corner(first,last,[0.25,0.25],Some(1.25),&mut b,&c).unwrap().unwrap();
        assert_eq!(separated.anchors,[0,0]);
        assert_eq!(separated.thickness,Some(Ordering::Greater));
        assert_eq!(separated.metric_threshold,Some(Ordering::Less));
        assert!(separated.direction[0].high>separated.direction[0].low);
        let overlapping=moving_corner(first,last,[0.625,0.625],Some(0.5),&mut b,&c).unwrap().unwrap();
        assert_eq!(overlapping.thickness,Some(Ordering::Less));
        assert_eq!(overlapping.metric_threshold,Some(Ordering::Greater));
        assert!(moving_corner(first,last,[0.5,0.55],None,&mut b,&c).unwrap().is_none());
        let mut shifted=last;shifted[1]=point([0.6,0.,0.]);
        let changed=moving_corner(first,shifted,[0.25,0.25],Some(1.25),&mut b,&c).unwrap();
        assert!(changed.is_none_or(|proof|proof.anchors!=[0,0]));
    }
}

#[derive(Clone,Copy)]
pub(super) struct MovingFeature{
    pub kind:&'static str,pub first:usize,pub second:usize,pub parameters:[Option<[f64;2]>;4],
    pub direction:Point,pub squared:Range,pub thickness:Option<Ordering>,pub metric_threshold:Option<Ordering>,
}
fn enclosed(value:Range)->Option<[f64;2]>{value.defined.then_some([value.low,value.high])}
fn squared_norm(value:Point)->Range{
    value.into_iter().fold(Range::exact(0.),|sum,coordinate|sum.add(coordinate.square()))
}
fn scale(value:Point,amount:Range)->Point{value.map(|axis|axis.mul(amount))}
fn add(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i].add(z[i]))}
fn positive(value:Range)->bool{value.defined&&value.low>0.}
fn open(value:Range)->bool{positive(value)&&value.high<1.}
fn supports(axis:Point,point:Point,others:impl IntoIterator<Item=Point>,outward:bool)->bool{
    others.into_iter().all(|other|{
        let bound=dot(axis,subtract(other,point));
        bound.defined&&if outward{bound.high<=0.}else{bound.low>=0.}
    })
}
#[derive(Clone,Copy)]
struct OrderedMetric{direction:Point,squared:Range,thickness:Option<Ordering>,metric_threshold:Option<Ordering>}
fn ordered_metric(direction:Point,squared:Range,thickness:Range,threshold:Option<f64>)->Option<OrderedMetric>{
    if !positive(squared){return None;}
    let thickness=strict_compare(squared,thickness);
    let metric_threshold=threshold.and_then(|threshold|strict_compare(squared,Range::exact(threshold)));
    (thickness.is_some()||metric_threshold.is_some()).then_some(OrderedMetric{direction,squared,thickness,metric_threshold})
}
fn vertex_triangle(k:usize,vertex_sheet:[Point;3],face:[Point;3],thickness:Range,threshold:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<(OrderedMetric,Range,Range)>>{
    b.charge(264,c)?;
    let v=vertex_sheet[k];let e=subtract(face[1],face[0]);let f=subtract(face[2],face[0]);
    let n=cross(e,f);let norm=squared_norm(n);
    if !positive(norm){return Ok(None);}
    let w=subtract(v,face[0]);
    let gap=dot(n,w);
    let squared=gap.square().div(norm);
    let directed=scale(n,gap.neg().div(norm));
    let Some(metric)=ordered_metric(directed,squared,thickness,threshold)else{return Ok(None);};
    let (ee,ff,ef,ew,fw)=(squared_norm(e),squared_norm(f),dot(e,f),dot(e,w),dot(f,w));
    // The projected point has the same line products as w: the
    // normal component annihilates both exact in-plane edge vectors.
    let u=ew.mul(ff).sub(fw.mul(ef)).div(norm);
    let t=fw.mul(ee).sub(ew.mul(ef)).div(norm);
    if !open(u)||!open(t)||u.add(t).high>=1.||
        !supports(metric.direction,v,vertex_sheet.into_iter().enumerate().filter(|(i,_)|*i!=k).map(|(_,x)|x),true){
        return Ok(None);
    }
    Ok(Some((metric,u,t)))
}
fn vertex_edge(k:usize,j:usize,vertex_sheet:[Point;3],edge_sheet:[Point;3],thickness:Range,threshold:Option<f64>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<(OrderedMetric,Range)>>{
    b.charge(192,c)?;
    let (v,p)=(vertex_sheet[k],edge_sheet[j]);let edge=subtract(edge_sheet[(j+1)%3],p);
    let norm=squared_norm(edge);
    if !positive(norm){return Ok(None);}
    let t=dot(subtract(v,p),edge).div(norm);
    if !open(t){return Ok(None);}
    let nearest=add(p,scale(edge,t));
    let direction=subtract(nearest,v);
    let Some(metric)=ordered_metric(direction,squared_norm(direction),thickness,threshold)else{return Ok(None);};
    if !supports(direction,v,vertex_sheet.into_iter().enumerate().filter(|(i,_)|*i!=k).map(|(_,x)|x),true)
        ||!supports(direction,p,[edge_sheet[(j+2)%3]],false){
        return Ok(None);
    }
    // The exact closest line delta is orthogonal to the edge, so the
    // third-face-corner support can use the more stable endpoint p.
    Ok(Some((metric,t)))
}
fn edge_edge(i:usize,j:usize,a:[Point;3],z:[Point;3],thickness:Range,threshold:Option<f64>,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(OrderedMetric,Range,Range)>>{
    b.charge(288,c)?;
    let p=a[i];let q=z[j];let e=subtract(a[(i+1)%3],p);let f=subtract(z[(j+1)%3],q);let w=subtract(q,p);
    let cross=cross(e,f);let det=squared_norm(cross);
    if !positive(det){return Ok(None);}
    let (ee,ff,ef,ew,fw)=(squared_norm(e),squared_norm(f),dot(e,f),dot(e,w),dot(f,w));
    let u=ff.mul(ew).sub(ef.mul(fw)).div(det);
    let v=ef.mul(ew).sub(ee.mul(fw)).div(det);
    if !open(u)||!open(v){return Ok(None);}
    // The unconstrained closest points on two nonparallel lines have
    // exact separation along their cross product. This avoids
    // re-subtracting the correlated parametric contact positions.
    let gap=dot(w,cross);
    let direction=scale(cross,gap.div(det));
    let Some(metric)=ordered_metric(direction,gap.square().div(det),thickness,threshold)else{return Ok(None);};
    if !supports(direction,p,[a[(i+2)%3]],true)||!supports(direction,q,[z[(j+2)%3]],false){return Ok(None);}
    Ok(Some((metric,u,v)))
}
pub(super) fn moving_features(a:[Point;3],z:[Point;3],radii:[f64;2],threshold:Option<f64>,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<MovingFeature>>{
    if !all_defined(&a)||!all_defined(&z){return Ok(None);}
    if let Some(corner)=moving_corner(a,z,radii,threshold,b,c)?{
        return Ok(Some(MovingFeature{kind:"vertex-vertex",first:corner.anchors[0],second:corner.anchors[1],
            parameters:[None;4],direction:corner.direction,squared:corner.squared,thickness:corner.thickness,
            metric_threshold:corner.metric_threshold}));
    }
    let thickness=Range::exact(radii[0]).add(Range::exact(radii[1]));
    if !thickness.defined{return Ok(None);}
    let response=|m:OrderedMetric,kind:&'static str,first:usize,second:usize,parameters,reverse:bool|MovingFeature{
        kind,first,second,parameters,direction:if reverse{m.direction.map(|v|v.neg())}else{m.direction},
        squared:m.squared,thickness:m.thickness,metric_threshold:m.metric_threshold,
    };
    for side in 0..2{
        let (point,other)=if side==0{(a,z)}else{(z,a)};
        for i in 0..3{
            if let Some((m,u,v))=vertex_triangle(i,point,other,thickness,threshold,b,c)?{
                let (kind,first,second)=if side==0{("vertex-face",i,0)}else{("face-vertex",0,i)};
                let parameters=if side==0{[None,None,enclosed(u),enclosed(v)]}else{[enclosed(u),enclosed(v),None,None]};
                return Ok(Some(response(m,kind,first,second,parameters,side!=0)));
            }
        }
        for i in 0..3{for j in 0..3{
            if let Some((m,t))=vertex_edge(i,j,point,other,thickness,threshold,b,c)?{
                let (kind,first,second)=if side==0{("vertex-edge",i,j)}else{("edge-vertex",j,i)};
                let parameters=if side==0{[None,None,enclosed(t),None]}else{[enclosed(t),None,None,None]};
                return Ok(Some(response(m,kind,first,second,parameters,side!=0)));
            }
        }}
    }
    for i in 0..3{for j in 0..3{
        if let Some((m,u,v))=edge_edge(i,j,a,z,thickness,threshold,b,c)?{
            return Ok(Some(response(m,"edge-edge",i,j,[enclosed(u),None,enclosed(v),None],false)));
        }
    }}
    Ok(None)
}

#[cfg(test)]
mod finite_feature_tests{
    use super::*;
    #[test]
    fn moving_vertex_projects_into_an_actual_finite_face_and_not_its_plane_extension(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let point=|v:[f64;3]|v.map(Range::exact);
        let mut upper=[[Range::interval(0.25,0.27),Range::interval(0.22,0.24),Range::interval(1.,1.05)],
            point([0.3,0.6,1.8]),point([0.65,0.25,1.9])];
        let lower=[point([0.,0.,0.]),point([1.,0.,0.]),point([0.,1.,0.])];
        let proof=moving_features(upper,lower,[0.25,0.25],Some(1.25),&mut b,&c).unwrap().unwrap();
        assert_eq!(proof.kind,"vertex-face");
        assert_eq!(proof.first,0);
        assert!(proof.parameters[2].is_some_and(|u|u[0]>0.&&u[1]<0.3));
        assert_eq!(proof.thickness,Some(Ordering::Greater));
        assert_eq!(proof.metric_threshold,Some(Ordering::Less));
        upper[0][0]=Range::interval(1.25,1.3);
        assert!(vertex_triangle(0,upper,lower,Range::exact(0.5),Some(1.25),&mut b,&c).unwrap().is_none());
    }
    #[test]
    fn interior_skew_lines_require_actual_finite_edges_and_opposed_third_corners(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let point=|v:[f64;3]|v.map(Range::exact);
        let left=[point([-1.,0.,0.]),point([1.,0.,0.]),point([0.,0.5,-1.])];
        let h=Range::interval(0.75,0.78);
        let mut right=[[Range::exact(0.25),Range::exact(-1.),h],[Range::exact(0.25),Range::exact(1.),h],point([0.5,0.,1.5])];
        let (proof,s,t)=edge_edge(0,0,left,right,Range::exact(1.),Some(0.5),&mut b,&c).unwrap().unwrap();
        assert!(open(s)&&open(t));
        assert_eq!(proof.thickness,Some(Ordering::Less));
        assert_eq!(proof.metric_threshold,Some(Ordering::Greater));
        right[2][2]=Range::exact(0.25);
        assert!(edge_edge(0,0,left,right,Range::exact(1.),Some(0.5),&mut b,&c).unwrap().is_none());
    }
}

#[derive(Clone,Copy)]
pub(super) struct HarmonicAnchor{
    pub anchors:[usize;2],pub weights:[[f64;3];2],pub reference:Plain,pub relation:Ordering,
    pub metric_threshold:Option<Ordering>,pub exact_outward_plane_vertices:[[bool;3];2],
}
fn exact_dot(a:Plain,z:Plain,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{exact_affine_enclosure(&a,&z,0.,b,c)}
type Basis=[[f64;3];6];
/// Exact polynomial coefficient of the rotating offset projected onto
/// the actual difference between a material vertex and its source
/// anchor plane reference. Do not round edge-vector differences.
fn zero_products(terms:[(Plain,&Basis);2],root:usize,vertex:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut scales=[0.;12];let mut values=[0.;12];
    for (i,(direction,positions)) in terms.into_iter().enumerate(){
        for j in 0..3{
            scales[6*i+j]=direction[j];scales[6*i+3+j]=-direction[j];
            values[6*i+j]=positions[vertex][j];values[6*i+3+j]=positions[root][j];
        }
    }
    Ok(exact_affine_enclosure(&scales,&values,0.,b,c)?==[0.,0.])
}
fn harmonic_plane(fixed:Plain,u:Plain,v:Plain,bases:&Basis,basis:&[(&Value,Basis,u64)],
    phase:&Value,root:usize,vertex:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if root==vertex{return Ok(true);}
    let zero=[[0.;3];6];let mut cosine=&zero;let mut sine=&zero;
    let phase_extent=crate::native_program::value_bytes(phase,b.max_bytes,0)?;
    for (expr,coefficients,extent) in basis{
        b.charge((*extent).checked_add(phase_extent).ok_or("E_LIMIT: actual source harmonic support phase comparison")?,c)?;
        let matching=expr["args"].as_array().is_some_and(|args|args.len()==1&&&args[0]==phase);
        match (matching,expr["op"].as_str()){
            (true,Some("cos"))=>cosine=coefficients,
            (true,Some("sin"))=>sine=coefficients,
            _=>{
                for direction in [fixed,u,v]{
                    if !zero_products([(direction,coefficients),([0.;3],&zero)],root,vertex,b,c)?{return Ok(false);}
                }
            }
        }
    }
    // Eliminate sin^2 as 1-cos^2. The remaining five coefficients
    // are tested exactly; interval coincidence alone is not evidence that
    // an interior anchor stays on its actual moving support plane.
    for terms in [
        [(fixed,bases),(v,sine)],[(u,bases),(fixed,cosine)],[(v,bases),(fixed,sine)],
        [(u,cosine),(v.map(|x|-x),sine)],[(u,sine),(v,cosine)],
    ]{
        if !zero_products(terms,root,vertex,b,c)?{return Ok(false);}
    }
    Ok(true)
}
pub(super) fn harmonic(a:&Triangle,z:&Triangle,weights:[[f64;3];2],sources:&[Value],maximum_depth:usize,
    observation:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Option<HarmonicAnchor>>{
    if weights.iter().flatten().any(|v|!v.is_finite()||*v<0.){return Ok(None);}
    for w in weights{if exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{return Ok(None);}}
    let (Some(first),Some(second))=(weights[0].iter().position(|v|*v>0.),weights[1].iter().position(|v|*v>0.))
        else{return Ok(None);};
    let baseline=b.live_bytes;
    let result=(||->Result<Option<HarmonicAnchor>>{
        let mut bases=[[0.;3];6];let mut basis=Vec::new();
        for (row,id) in a.vertices.into_iter().chain(z.vertices).enumerate(){
            for axis in 0..3{
                if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut bases,&mut basis,b,c)?{
                    return Ok(None);
                }
            }
        }
        let Some(fixed)=anchor_difference(bases,weights,b,c)?else{return Ok(None);};
        let(mut radial,mut tangential)=(None,None);
        for &(expr,coefficients,extent) in &basis{
            b.charge(extent,c)?;
            let Some(vector)=anchor_difference(coefficients,weights,b,c)?else{return Ok(None);};
            if vector==[0.;3]{continue;}
            let Some(phase)=expr["args"].as_array().filter(|v|v.len()==1).map(|v|&v[0])else{return Ok(None);};
            match expr["op"].as_str(){
                Some("cos") if radial.is_none()=>radial=Some((phase,vector)),
                Some("sin") if tangential.is_none()=>tangential=Some((phase,vector)),
                _=>return Ok(None),
            }
        }
        let (Some((cos,u)),Some((sin,v)))=(radial,tangential)else{return Ok(None);};
        let left=crate::native_program::value_bytes(cos,b.max_bytes,0)?;
        let right=crate::native_program::value_bytes(sin,b.max_bytes,0)?;
        b.charge(left.checked_add(right).ok_or("E_LIMIT: actual common harmonic phase proof")?,c)?;
        if cos!=sin||exact_dot(u,v,b,c)?!=[0.,0.]||
            exact_dot(fixed,u,b,c)?!=[0.,0.]||exact_dot(fixed,v,b,c)?!=[0.,0.]{
            return Ok(None);
        }
        let [low,high]=exact_affine_enclosure(&[u[0],u[1],u[2],-v[0],-v[1],-v[2]],
            &[u[0],u[1],u[2],v[0],v[1],v[2]],0.,b,c)?;
        if low!=0.||high!=0.{return Ok(None);}
        let anchors=[first,second];
        let mut plane=[[false;3];2];
        for i in 0..2{for j in 0..3{
            plane[i][j]=harmonic_plane(fixed,u,v,&bases,&basis,cos,3*i+anchors[i],3*i+j,b,c)?;
            if weights[i][j]>0.&&!plane[i][j]{return Ok(None);}
        }}
        let mut reference=[0.;3];
        for i in 0..3{
            let Some(sum)=super::exact_sum(fixed[i],u[i])else{return Ok(None);};
            reference[i]=sum;
        }
        if reference==[0.;3]{return Ok(None);}
        let relation=exact_radius_distance_order(reference,[a.radius,z.radius],b,c)?;
        let metric_threshold=observation.map(|threshold|exact_radius_distance_order(reference,[threshold,0.],b,c)).transpose()?;
        Ok(Some(HarmonicAnchor{anchors,weights,reference,relation,metric_threshold,exact_outward_plane_vertices:plane}))
    })();
    b.live_bytes=baseline;result
}
pub(super) fn harmonic_support(proof:HarmonicAnchor,a:[Point;3],z:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<Point>>{
    b.charge(264,c)?;
    if !all_defined(&a)||!all_defined(&z){return Ok(None);}
    let anchor=|triangle:[Point;3],weights:[f64;3]|triangle.into_iter().zip(weights)
        .fold([Range::exact(0.);3],|p,(q,w)|if w==0.{p}else{add(p,scale(q,Range::exact(w)))});
    let direction=subtract(anchor(z,proof.weights[1]),anchor(a,proof.weights[0]));
    let [i,j]=proof.anchors;
    if !supports(direction,a[i],a.into_iter().enumerate().filter(|(k,_)|!proof.exact_outward_plane_vertices[0][*k]).map(|(_,x)|x),true)
        ||!supports(direction,z[j],z.into_iter().enumerate().filter(|(k,_)|!proof.exact_outward_plane_vertices[1][*k]).map(|(_,x)|x),false){
        return Ok(None);
    }
    Ok(Some(direction))
}

/// Exact signed fixed-length gap directed by an arbitrary admitted source
/// vector, scaled by the square root of that same vector's squared norm.
/// Unlike harmonic/isometric references this needs no shared rigid motion.
#[derive(Clone,Copy)]
pub(super) struct NormalizedAnchor<'a>{
    pub anchors:[usize;2],pub weights:[[f64;3];2],pub operands:[Option<&'a Value>;3],pub gain:f64,
    pub relation:Ordering,pub metric_threshold:Option<Ordering>,pub exact_outward_plane_vertices:[[bool;3];2],
    pub margin:Option<(f64,&'a Value)>,
}
/// For an enrolled edge or face the gap direction must be exactly
/// perpendicular to every supporting point's relative displacement.
/// Treat unchanged owning terms as symbols; products commute, but no
/// inferred equality between different source trees is allowed.
fn normalized_plane(operands:[Option<&Value>;3],norm:&Value,base:&Basis,basis:&[(&Value,Basis,u64)],
    root:usize,vertex:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if root==vertex{return Ok(true);}
    use std::collections::BTreeMap;
    type Terms=BTreeMap<(bool,Vec<u8>,Vec<u8>),Vec<[f64;2]>>;
    let prior=b.live_bytes;
    let result=(||->Result<bool>{
        let mut products=Terms::new();
        let symbol=|value:&Value,b:&mut Budget|->Result<(f64,Vec<u8>)>{
            if let Some(v)=super::literal(value)?{return Ok((v,Vec::new()));}
            let extent=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent.checked_mul(4).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: exact normal-support symbolic term")?)?;
            b.charge(extent.checked_add(16).ok_or("E_LIMIT: exact normalized support term hash work")?,c)?;
            Ok((1.,crate::operative::canonical(value)?))
        };
        let constant=serde_json::json!(1.);
        for (axis,component) in operands.into_iter().enumerate(){
            let Some(component)=component else{continue;};
            let (left,x)=symbol(component,b)?;
            for (expr,positions) in std::iter::once((&constant,base)).chain(basis.iter().map(|(e,p,_)|(*e,p))){
                b.charge(32,c)?;
                let a=positions[vertex][axis];let z=positions[root][axis];
                if a==z{continue;}
                let mut divisor=false;let mut expr=expr;
                if expr["op"]=="div"{
                    if let Some(values)=expr["args"].as_array().filter(|v|v.len()==2){
                        let extent=crate::native_program::value_bytes(&values[1],b.max_bytes,0)?;
                        b.charge(extent.checked_add(16).ok_or("E_LIMIT: exact common norm divisor check")?,c)?;
                        if &values[1]==norm{divisor=true;expr=&values[0];}
                    }
                }
                let (right,y)=symbol(expr,b)?;
                let [lo,hi]=exact_affine_enclosure(&[left],&[right],0.,b,c)?;
                if lo!=hi{return Ok(false);}
                if lo==0.{continue;}
                b.reserve(u64::try_from(x.len().checked_add(y.len()).ok_or("E_LIMIT: normalized support product key")?)?
                    .checked_mul(2).and_then(|v|v.checked_add(256)).ok_or("E_LIMIT: exact normalized support symbolic products")?)?;
                let key=if x<=y{(divisor,x.clone(),y)}else{(divisor,y,x.clone())};
                products.entry(key).or_default().extend([[lo,a],[-lo,z]]);
            }
        }
        for pairs in products.values(){
            b.reserve(u64::try_from(pairs.len())?.checked_mul(16).ok_or("E_LIMIT: exact normalized tangent product sum")?)?;
            let a=pairs.iter().map(|v|v[0]).collect::<Vec<_>>();let z=pairs.iter().map(|v|v[1]).collect::<Vec<_>>();
            if exact_affine_enclosure(&a,&z,0.,b,c)?!=[0.,0.]{return Ok(false);}
        }
        Ok(true)
    })();
    b.live_bytes=prior;result
}
pub(super) fn normalized<'a>(a:&Triangle,z:&Triangle,weights:[[f64;3];2],sources:&'a[Value],maximum_depth:usize,
    threshold:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Option<NormalizedAnchor<'a>>>{
    if weights.iter().flatten().any(|v|!v.is_finite()||*v<0.){return Ok(None);}
    for w in weights{if exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{return Ok(None);}}
    let (Some(first),Some(second))=(weights[0].iter().position(|v|*v>0.),weights[1].iter().position(|v|*v>0.))
        else{return Ok(None);};
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        for (row,id) in a.vertices.into_iter().chain(z.vertices).enumerate(){
            for axis in 0..3{
                if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{return Ok(None);}
            }
        }
        if anchor_difference(base,weights,b,c)?!=Some([0.;3]){return Ok(None);}
        let mut gain=None;let mut norm=None;let mut operands=[None;3];
        let mut common_margin:Option<(f64,&Value)>=None;let mut variable=None;
        let same=|one:&Value,two:&Value,b:&mut Budget|->Result<bool>{
            let left=crate::native_program::value_bytes(one,b.max_bytes,0)?;
            let right=crate::native_program::value_bytes(two,b.max_bytes,0)?;
            b.charge(left.checked_add(right).ok_or("E_LIMIT: exact normalized support expression binding")?,c)?;
            Ok(one==two)
        };
        for &(expr,coefficients,extent) in &basis{
            b.charge(extent,c)?;
            let Some(vector)=anchor_difference(coefficients,weights,b,c)?else{return Ok(None);};
            if vector==[0.;3]{continue;}
            let mut fraction=expr;
            let mut observed_margin=None;
            if expr["op"]=="mul"{
                let Some([one,two])=expr["args"].as_array().map(Vec::as_slice)else{return Ok(None);};
                let radial=if one["op"]=="div"{fraction=one;two}else if two["op"]=="div"{fraction=two;one}else{return Ok(None);};
                if radial["op"]!="add"{return Ok(None);}
                let Some([base,square])=radial["args"].as_array().map(Vec::as_slice)else{return Ok(None);};
                let Some(radius)=super::literal(base)?else{return Ok(None);};
                if radius<=0.||square["op"]!="mul"{return Ok(None);}
                let Some([one,two])=square["args"].as_array().map(Vec::as_slice)else{return Ok(None);};
                if !same(one,two,b)?{return Ok(None);}
                observed_margin=Some((radius,one));
            }
            if variable.is_some_and(|v|v!=observed_margin.is_some()){return Ok(None);}
            variable=Some(observed_margin.is_some());
            if let Some((r,expr))=observed_margin{
                if let Some((first_radius,first))=common_margin{
                    if first_radius!=r||!same(first,expr,b)?{return Ok(None);}
                }else{common_margin=Some((r,expr));}
            }
            if fraction["op"]!="div"{return Ok(None);}
            let Some(inputs)=fraction["args"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
            let Some(axis)=vector.iter().position(|v|*v!=0.)else{return Ok(None);};
            if vector.iter().enumerate().any(|(i,v)|i!=axis&&*v!=0.)||operands[axis].is_some()
                ||gain.is_some_and(|g|g!=vector[axis]){
                return Ok(None);
            }
            if let Some(first)=norm{if !same(first,&inputs[1],b)?{return Ok(None);}}else{norm=Some(&inputs[1]);}
            gain=Some(vector[axis]);operands[axis]=Some(&inputs[0]);
        }
        let (Some(gain),Some(norm))=(gain,norm)else{return Ok(None);};
        if norm["op"]!="sqrt"{return Ok(None);}
        let Some([square])=norm["args"].as_array().map(Vec::as_slice)else{return Ok(None);};
        if square["op"]!="add"{return Ok(None);}
        let Some(values)=square["args"].as_array().filter(|v|v.len()==3)else{return Ok(None);};
        for (i,key) in values.iter().enumerate(){
            if let Some(actual)=operands[i]{
                if key["op"]!="mul"{return Ok(None);}
                let Some([first,second])=key["args"].as_array().map(Vec::as_slice)else{return Ok(None);};
                if !same(first,actual,b)?||!same(second,actual,b)?{return Ok(None);}
            }else if super::literal(key)?!=Some(0.){return Ok(None);}
        }
        let anchors=[first,second];let mut same_plane=[[false;3];2];
        for i in 0..2{for j in 0..3{
            same_plane[i][j]=normalized_plane(operands,norm,&base,&basis,3*i+anchors[i],3*i+j,b,c)?;
            if weights[i][j]>0.&&!same_plane[i][j]{return Ok(None);}
        }}
        let length=if let Some((radius,_))=common_margin{
            let [lo,hi]=exact_affine_enclosure(&[gain.abs()],&[radius],0.,b,c)?;
            if lo!=hi{return Ok(None);}lo
        }else{gain.abs()};
        let length=[length,0.,0.];
        let relation=exact_radius_distance_order(length,[a.radius,z.radius],b,c)?;
        // A variable margin is admitted only above the exact signed
        // physical thickness. Do not infer permanent contact, overlap,
        // or a pair exemption from an inconclusive metric threshold.
        if common_margin.is_some()&&relation!=Ordering::Equal{return Ok(None);}
        let metric_threshold=threshold.map(|v|exact_radius_distance_order(length,[v,0.],b,c)).transpose()?
            .filter(|order|common_margin.is_none()||*order==Ordering::Greater);
        Ok(Some(NormalizedAnchor{anchors,weights,operands,gain,relation,metric_threshold,
            exact_outward_plane_vertices:same_plane,margin:common_margin}))
    })();
    b.live_bytes=baseline;result
}
pub(super) fn normalized_support(model:NormalizedAnchor<'_>,a:[Point;3],z:[Point;3],
    mut evaluate:impl FnMut(&Value,&mut Budget)->Result<Range>,b:&mut Budget,c:&AtomicBool)->Result<Option<(Point,bool)>>{
    b.charge(264,c)?;
    if !all_defined(&a)||!all_defined(&z){return Ok(None);}
    let mut reference=[Range::exact(0.);3];
    for (i,maybe) in model.operands.iter().enumerate(){
        if let Some(operand)=maybe{reference[i]=evaluate(operand,b)?;}
    }
    let norm=super::super::interval::sqrt_range(squared_norm(reference),b,c)?;
    if !norm.defined||norm.low<=0.{return Ok(None);}
    let (gain,strict)=if let Some((base,source))=model.margin{
        let term=evaluate(source,b)?;
        if !term.defined{return Ok(None);}
        (Range::exact(base).add(term.square()).mul(Range::exact(model.gain)),term.low>0.||term.high<0.)
    }else{(Range::exact(model.gain),model.relation==Ordering::Greater)};
    let direction=reference.map(|v|v.mul(gain).div(norm));
    let [i,j]=model.anchors;
    if !supports(direction,a[i],a.into_iter().enumerate().filter(|(k,_)|!model.exact_outward_plane_vertices[0][*k]).map(|(_,x)|x),true)
        ||!supports(direction,z[j],z.into_iter().enumerate().filter(|(k,_)|!model.exact_outward_plane_vertices[1][*k]).map(|(_,x)|x),false){
        return Ok(None);
    }
    Ok(Some((direction,strict)))
}
