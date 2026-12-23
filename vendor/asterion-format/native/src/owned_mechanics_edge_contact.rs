//! Independently observe a persistent single contact point on two
//! different, non-collinear moving triangle edges. The contact is bounded
//! by opposite open face halfspaces; equality of sampled anchors alone
//! never excludes further intersection.
use super::{all_defined,cross,dot,plane_terms,subtract,BoundaryLaw,Budget,Point,Range,Result,Triangle,Value};
use crate::native_geometry::exact_affine_enclosure;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
pub(super) struct Anchors{
    pub first:[usize;2],pub second:[usize;2],unused:[usize;2],pub weights:[[f64;3];2],
}
pub(super) fn anchors(law:BoundaryLaw<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Anchors>>{
    let Some(rows)=law.anchor_rows else{return Ok(None);};
    let mut support=[[0usize;2];2];let mut unused=[0usize;2];
    for (row,w) in rows.iter().enumerate(){
        if w.iter().any(|v|!v.is_finite()||*v<0.||*v>=1.)||
            exact_affine_enclosure(&[1.;3],w,-1.,b,c)?!=[0.,0.]{return Ok(None);}
        let mut count=0usize;
        for (i,&w) in w.iter().enumerate(){
            if w==0.{unused[row]=i;}
            else if count<2{support[row][count]=i;count+=1;}
            else{return Ok(None);}
        }
        if count!=2{return Ok(None);}
    }
    Ok(Some(Anchors{first:support[0],second:support[1],unused,weights:rows}))
}
pub(super) fn invariant(first:&Triangle,second:&Triangle,anchors:Anchors,sources:&[Value],maximum_depth:usize,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    coincident_weights(first,second,anchors.weights,sources,maximum_depth,b,c)
}

/// Exact point coincidence in every retained source-expression basis.
/// In contrast with the strictly interior crossed-edge locator, closed
/// edge support includes vertices. The caller must separately prove the
/// relevant line and opposing open face domains.
pub(super) fn coincident_weights(first:&Triangle,second:&Triangle,weights:[[f64;3];2],sources:&[Value],maximum_depth:usize,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for w in weights{
        if w.iter().any(|v|!v.is_finite()||*v<0.||*v>1.)||
            exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{return Ok(false);}
    }
    let baseline=b.live_bytes;
    let result=(||->Result<bool>{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        let indices=first.vertices.into_iter().chain(second.vertices);
        for (row,id) in indices.enumerate(){
            for axis in 0..3{
                if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{
                    return Ok(false);
                }
            }
        }
        let [a,z]=weights;
        let coefficients=[a[0],a[1],a[2],-z[0],-z[1],-z[2]];
        for v in std::iter::once(base).chain(basis.into_iter().map(|(_,v,_)|v)){
            for axis in 0..3{
                let values=v.map(|p|p[axis]);
                if exact_affine_enclosure(&coefficients,&values,0.,b,c)?!=[0.,0.]{return Ok(false);}
            }
        }
        Ok(true)
    })();
    b.live_bytes=baseline;result
}
pub(super) fn opposing_plane(first:[Point;3],second:[Point;3],anchors:Anchors,b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;2]>>{
    b.charge(192,c)?;
    if !all_defined(&first)||!all_defined(&second){return Ok(None);}
    let [a,z]=anchors.first;let [p,q]=anchors.second;
    let normal=cross(subtract(first[z],first[a]),subtract(second[q],second[p]));
    // Exact anchor coincidence makes both edge lines lie in this plane. A
    // strict scalar triple-product witness both proves the lines nonparallel
    // and excludes either finite region outside its named boundary edge.
    let first_side=dot(normal,subtract(first[anchors.unused[0]],first[a]));
    let second_side=dot(normal,subtract(second[anchors.unused[1]],second[p]));
    if first_side.defined&&second_side.defined&&
        (first_side.low>0.&&second_side.high<0.||first_side.high<0.&&second_side.low>0.){
        Ok(Some([first_side,second_side]))
    }else{Ok(None)}
}

/// Project a directed endpoint difference without rounding away cancellation.
fn projected_difference(a:[f64;3],z:[f64;3],normal:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    exact_affine_enclosure(&[-normal[0],-normal[1],-normal[2],normal[0],normal[1],normal[2]],
        &[a[0],a[1],a[2],z[0],z[1],z[2]],0.,b,c)
}

/// Check the binary64 author normal is actually unit at a fixed, narrow
/// tolerance. The geometric zero/parallel/sign decisions below remain exact;
/// this tolerance affects only the roundoff of Newton-scaled virtual work.
pub(super) fn metric_normal(normal:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if normal.iter().any(|v|!v.is_finite()||v.abs()>1.){return Ok(false);}
    let [lo,hi]=exact_affine_enclosure(&normal,&normal,-1.,b,c)?;
    let roundoff=8.*f64::EPSILON;
    Ok(lo>=-roundoff&&hi<=roundoff)
}

pub(super) fn cartesian_axis(normal:[f64;3])->Option<usize>{
    let axis=normal.iter().position(|v|v.abs()==1.)?;
    normal.iter().enumerate().all(|(i,v)|i==axis||*v==0.).then_some(axis)
}

/// Positive friction uses a fixed proper frame. Exact orthogonality is
/// independent of the file's numerical XPBD residual tolerance.
pub(in crate::owned_mechanics) fn fixed_friction_frame(tangent:[[f64;3];2],normal:[f64;3],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let [a,z]=tangent;
    if !metric_normal(a,b,c)?||!metric_normal(z,b,c)?{return Ok(false);}
    for (x,y) in [(a,z),(a,normal),(z,normal)]{
        if exact_affine_enclosure(&x,&y,0.,b,c)?!=[0.,0.]{return Ok(false);}
    }
    let Some(axis)=normal.iter().position(|v|*v!=0.)else{return Ok(false);};
    let j=(axis+1)%3;let k=(axis+2)%3;let sign=normal[axis].signum();
    let [lo,_]=exact_affine_enclosure(&[sign*a[j],-sign*a[k]],&[z[k],z[j]],0.,b,c)?;
    Ok(lo>0.)
}

/// Both signed material edge directions are exact constants in the original
/// source basis. Exact perpendicularity to both edges and signed orientation
/// along a nonzero component prove the supplied common normal is the oriented
/// cross direction, even when it is oblique and the material contact slides.
/// The off-edge vertices must stay strictly on their own side in every
/// configuration. An approximate near-normal is not a valid contact covector.
pub(in crate::owned_mechanics) fn fixed_oriented_normal(corners:[[&[Value];3];2],weights:[[f64;3];2],normal:[f64;3],
    maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if !metric_normal(normal,b,c)?{return Ok(false);}
    let Some(axis)=(0..3).filter(|&i|normal[i]!=0.).max_by(|&a,&z|normal[a].abs().total_cmp(&normal[z].abs()))else{return Ok(false);};
    b.with_live_scope(|b|{
        let mut edges=[[0.;3];2];
        for (side,(face,row)) in corners.into_iter().zip(weights).enumerate(){
            if row.iter().any(|v|!v.is_finite()||*v<0.||*v>=1.)||
                exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{return Ok(false);}
            let Some(unused)=row.iter().position(|v|*v==0.)else{return Ok(false);};
            if row.iter().filter(|v|**v==0.).count()!=1{return Ok(false);}
            let mut used=(0..3).filter(|i|*i!=unused);
            let first=used.next().ok_or("E_INVARIANT: first signed edge endpoint")?;
            let second=used.next().ok_or("E_INVARIANT: second signed edge endpoint")?;
            if !face.iter().all(|p|p.len()==3){return Ok(false);}
            let mut base=[[0.;3];6];let mut basis=Vec::new();
            for (i,p) in [face[first],face[second],face[unused]].into_iter().enumerate(){
                for k in 0..3{
                    if !plane_terms(&p[k],1.,i,k,0,maximum_depth,&mut base,&mut basis,b,c)?{return Ok(false);}
                }
            }
            for (_,sources,_) in basis{
                if sources[0]!=sources[1]||projected_difference(sources[0],sources[2],normal,b,c)?!=[0.,0.]{
                    return Ok(false);
                }
            }
            for k in 0..3{
                let [lo,hi]=exact_affine_enclosure(&[-1.,1.],&[base[0][k],base[1][k]],0.,b,c)?;
                if lo!=hi||!lo.is_finite(){return Ok(false);}
                edges[side][k]=lo;
            }
            if exact_affine_enclosure(&normal,&edges[side],0.,b,c)?!=[0.,0.]{return Ok(false);}
            let normal=if side==0{normal}else{normal.map(|v|-v)};
            if projected_difference(base[0],base[2],normal,b,c)?[0]<=0.{return Ok(false);}
        }
        let [a,z]=edges;
        let j=(axis+1)%3;let k=(axis+2)%3;let sign=normal[axis].signum();
        let [lo,_]=exact_affine_enclosure(&[sign*a[j],-sign*a[k]],&[z[k],z[j]],0.,b,c)?;
        Ok(lo>0.)
    })
}

/// The two actual *changing* finite edges only need the same normal
/// projection at both material endpoints. There is no requirement that
/// end velocities, edge lengths or tangential covectors be uniform.
/// Signed cross orientation and opposite open halfspaces are independently
/// observed on each retained interval. This admission is normal-only.
pub(in crate::owned_mechanics) fn deforming_edge_normal_sources(
    corners:[[&[Value];3];2],weights:[[f64;3];2],normal:[f64;3],depth:usize,tangential:bool,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if !metric_normal(normal,b,c)?{return Ok(false);}
    b.with_live_scope(|b|{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        for (side,(face,row)) in corners.into_iter().zip(weights).enumerate(){
            if row.iter().any(|v|!v.is_finite()||*v<0.||*v>=1.)||
                row.iter().filter(|&&v|v==0.).count()!=1||
                exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]||
                face.iter().any(|p|p.len()!=3){return Ok(false);}
            for (slot,corner) in row.iter().enumerate().filter_map(|(j,w)|(*w>0.).then_some(j)).enumerate(){
                for k in 0..3{
                    if !plane_terms(&face[corner][k],1.,2*side+slot,k,0,depth,&mut base,&mut basis,b,c)?{
                        return Ok(false);
                    }
                }
            }
        }
        if tangential{
            // Do not accumulate XPBD impulses under changing generalized
            // tangent Jacobians. The geometry may deform with time, but
            // each edge must have one exactly affine, uniform work column.
            for (term,coefficient,_) in &basis{
                let mut nodes=0;
                let dependency=super::super::friction::dependencies(term,[depth,16384],0,&mut nodes,b,c)?;
                if dependency&2!=0||dependency&1!=0&&(term["op"]!="coordinate"||
                    coefficient[0]!=coefficient[1]||coefficient[2]!=coefficient[3]){
                    return Ok(false);
                }
            }
        }
        for coefficient in std::iter::once(&base).chain(basis.iter().map(|(_,rows,_)|rows)){
            for k in [0,2]{
                if projected_difference(coefficient[k],coefficient[k+1],normal,b,c)?!=[0.,0.]{
                    return Ok(false);
                }
            }
        }
        Ok(true)
    })
}

/// With source-wise normal orthogonality established, certify the signed
/// world cross and the two open wedges throughout this interval. Reversing
/// pair storage must reverse the authored cross, but not its actual law.
pub(super) fn oriented_deforming_edges(first:[Point;3],second:[Point;3],anchors:Anchors,
    direction:[f64;3],reversed:bool,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(128,c)?;
    let [a,z]=anchors.first;let [p,q]=anchors.second;
    let n=direction.map(|x|Range::exact(if reversed{-x}else{x}));
    let cross=cross(subtract(first[z],first[a]),subtract(second[q],second[p]));
    let alignment=dot(n,cross);
    let first_height=dot(n,subtract(first[anchors.unused[0]],first[a]));
    let second_height=dot(n,subtract(second[anchors.unused[1]],second[p]));
    Ok(alignment.defined&&alignment.low>0.&&first_height.defined&&first_height.low>0.&&
        second_height.defined&&second_height.high<0.)
}

/// Full-cell closure via exact projection of singleton coordinates, not
/// rounded dot products or overlapping projected intervals. Tangentially
/// varying source components outside this case need the separate source
/// basis proof (which retains cancellations between terms).
pub(super) fn closed_fixed_plane(first:[Point;3],second:[Point;3],anchors:Anchors,normal:[f64;3],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut origin=None;
    for p in anchors.first.into_iter().map(|i|first[i]).chain(anchors.second.into_iter().map(|i|second[i])){
        let mut exact=[0.;3];
        for axis in 0..3{
            if !p[axis].defined{return Ok(false);}
            if normal[axis]==0.{continue;}
            if p[axis].low!=p[axis].high{return Ok(false);}
            exact[axis]=p[axis].low;
        }
        if let Some(a)=origin{
            if projected_difference(a,exact,normal,b,c)?!=[0.,0.]{return Ok(false);}
        }else{origin=Some(exact);}
    }
    Ok(true)
}

/// Reduce all four source endpoint projections in the same expression
/// basis before intervaling any moving coordinate. A varying tangential
/// term vanishes exactly; a remaining normal term must be independently
/// held at exactly zero on the retained cell. This separates unconstrained
/// generalized motion (which may open contact) from the actual phase.
pub(super) fn plane_zero_terms<'a>(first:&Triangle,second:&Triangle,anchors:Anchors,normal:[f64;3],
    sources:&'a [Value],maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<&'a Value>>>{
    if normal.iter().any(|v|!v.is_finite())||normal==[0.;3]{return Ok(None);}
    let terms=b.with_live_scope(|b|{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        let a=anchors.first.map(|v|first.vertices[v]);
        let z=anchors.second.map(|v|second.vertices[v]);
        for (row,id) in a.into_iter().chain(z).enumerate(){
            for axis in 0..3{
                if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{
                    return Ok(None);
                }
            }
        }
        let same_projection=|points:[[f64;3];6],b:&mut Budget|->Result<bool>{
            for &point in &points[1..4]{
                if projected_difference(points[0],point,normal,b,c)?!=[0.,0.]{return Ok(false);}
            }
            Ok(true)
        };
        if !same_projection(base,b)?{return Ok(None);}
        b.reserve(super::super::bytes(basis.len(),std::mem::size_of::<&Value>())?)?;
        let mut terms=Vec::new();terms.try_reserve_exact(basis.len())?;
        for (term,values,_) in basis{
            if !same_projection(values,b)?{terms.push(term);}
        }
        Ok(Some(terms))
    })?;
    if let Some(terms)=&terms{b.reserve(super::super::bytes(terms.capacity(),std::mem::size_of::<&Value>())?)?;}
    Ok(terms)
}

pub(super) fn zero_on_clock(model:&[&Value],b:&mut Budget,c:&AtomicBool,
    mut observe:impl FnMut(&Value,&mut Budget)->Result<Range>)->Result<bool>{
    for term in model{
        b.charge(1,c)?;
        let value=observe(term,b)?;
        if !value.defined||value.low!=0.||value.high!=0.{return Ok(false);}
    }
    Ok(true)
}

// Keep a known sign on products that touch zero. Directed multiplication
// may otherwise add a small negative enclosing endpoint to an exactly
// nonnegative term and mistake a real boundary contact for uncertainty.
fn sign_product(a:Range,z:Range)->Range{
    let value=a.mul(z);
    if !value.defined{return value;}
    if a.low>=0.&&z.low>=0.||a.high<=0.&&z.high<=0.{
        Range::interval(value.low.max(0.),value.high)
    }else if a.low>=0.&&z.high<=0.||a.high<=0.&&z.low>=0.{
        Range::interval(value.low,value.high.min(0.))
    }else{value}
}
fn signed_cross(a:Point,z:Point)->Point{
    std::array::from_fn(|k|{
        let p=(k+1)%3;let q=(k+2)%3;
        sign_product(a[p],z[q]).sub(sign_product(a[q],z[p]))
    })
}
fn signed_dot(a:Point,z:Point)->Range{
    (0..3).fold(Range::exact(0.),|value,k|value.add(sign_product(a[k],z[k])))
}

pub(super) fn sliding_contact(first:[Point;3],second:[Point;3],anchors:Anchors,
    b:&mut Budget,c:&AtomicBool)->Result<Option<([Range;2],[Range;2])>>{
    // With exact coplanarity certified separately, the nonzero cross
    // determinant still has one line intersection at a finite endpoint.
    // Prove both complementary parameters from separate endpoint
    // equations. Subtracting two uncertain quotients cannot distinguish
    // a true edge-to-vertex transition from exit past the edge.
    let Some(sides)=opposing_plane(first,second,anchors,b,c)?else{return Ok(None);};
    b.charge(320,c)?;
    let [a,z]=anchors.first;let [p,q]=anchors.second;
    let e=subtract(first[z],first[a]);let f=subtract(second[q],second[p]);
    let r=subtract(second[p],first[a]);let normal=signed_cross(e,f);
    let denominator=normal.into_iter().fold(Range::exact(0.),|sum,x|sum.add(x.square()));
    if !denominator.defined||denominator.low<=0.{return Ok(None);}
    let numerator=[signed_dot(signed_cross(r,f),normal),signed_dot(signed_cross(r,e),normal)];
    let complement=[
        signed_dot(signed_cross(subtract(first[z],second[p]),f),normal),
        signed_dot(signed_cross(e,subtract(second[q],first[a])),normal),
    ];
    if numerator.iter().chain(&complement).any(|p|!p.defined||p.low<0.){
        return Ok(None);
    }
    let parameters=numerator.map(|p|{
        let found=p.div(denominator);
        if !found.defined{return found;}
        // Finite closed support has already been proved by the four
        // numerators, so these clamped edges are true source bounds.
        Range::interval(found.low.max(0.),found.high.min(1.))
    });
    Ok(parameters.iter().all(|p|p.defined).then_some((parameters,sides)))
}

#[cfg(test)]
mod future_endpoint_contact_fixtures{
    use super::*;
    #[test]
    fn exact_finite_sliding_support_can_reach_an_endpoint_but_not_extend_past_it(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let anchors=Anchors{first:[0,1],second:[0,1],unused:[2,2],weights:[[0.5,0.5,0.];2]};
        let origin=|lo,hi|[[Range::interval(lo,hi),Range::exact(0.),Range::exact(0.)],
            [Range::exact(1.),Range::exact(0.),Range::exact(0.)],[Range::exact(0.),Range::exact(0.),Range::exact(1.)]];
        let second=[[0.,-1.,0.],[0.,1.,0.],[0.,0.,-1.]].map(|p|p.map(Range::exact));
        let (parameters,_)=sliding_contact(origin(-0.25,0.),second,anchors,&mut b,&c).unwrap().unwrap();
        assert_eq!(parameters[0].low,0.);
        assert!(parameters[0].high>=0.2);
        assert!(sliding_contact(origin(-0.25,0.01),second,anchors,&mut b,&c).unwrap().is_none());
    }
}
