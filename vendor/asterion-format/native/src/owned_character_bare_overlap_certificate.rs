//! Continuous inter-view compatibility along the measurement chart. Pixel
//! sampling can miss a shallow competing surface entirely; original triangle
//! supports, not sampled grid vertices, define the proof domain.
use super::Point;
use crate::{native_geometry::orientation_2d,owned_inference::Budget,owned_mechanics::interval::Range,Result};
use std::{cmp::Ordering,collections::BTreeMap,sync::atomic::AtomicBool};

type Planar=[[f64;2];3];
type Triangle=[Point;3];
pub(crate) struct Index{
    tiles:BTreeMap<(usize,usize),Vec<(usize,usize)>>,
    axis:usize,
}
impl Index {
    pub(crate) fn build(banks:&[Vec<Triangle>],axis:usize,origin:[f64;2],step:f64,dimensions:[usize;2],
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut tiles=BTreeMap::<(usize,usize),Vec<(usize,usize)>>::new();
        let coordinates=[(axis+1)%3,(axis+2)%3];
        for (view,bank) in banks.iter().enumerate(){for (face,tri) in bank.iter().enumerate(){
            b.charge(80,c)?;
            let mut spans=[[0;2];2];
            for i in 0..2{
                let at=coordinates[i];
                let lo=tri.iter().map(|p|p[at]).fold(f64::INFINITY,f64::min);
                let hi=tri.iter().map(|p|p[at]).fold(f64::NEG_INFINITY,f64::max);
                let x=Range::exact(lo).sub(Range::exact(origin[i])).div(Range::exact(step));
                let y=Range::exact(hi).sub(Range::exact(origin[i])).div(Range::exact(step));
                if !x.defined||!y.defined{return Err("E_EVIDENCE: finite outward bound on actual projected originals".into());}
                // Include both neighbors at a grid boundary. A triangle
                // that only touches the proposed tile may still veto it.
                let low=(libm::floor(x.low)-1.).max(0.) as usize;
                let high=(libm::ceil(y.high)+1.).max(0.) as usize;
                spans[i]=[low.min(dimensions[i]-1),high.min(dimensions[i]-1)];
            }
            for x in spans[0][0]..=spans[0][1]{for y in spans[1][0]..=spans[1][1]{
                b.charge(48,c)?;
                if !tiles.contains_key(&(x,y)){b.reserve(160)?;}
                b.reserve(64)?;tiles.entry((x,y)).or_default().push((view,face));
            }}
        }}
        Ok(Self{tiles,axis})
    }

    pub(crate) fn check(&self,x:usize,y:usize,proposed:Triangle,banks:&[Vec<Triangle>],
        maximum_error:f64,b:&mut Budget,c:&AtomicBool)->Result<(bool,usize)>{
        let coordinates=[(self.axis+1)%3,(self.axis+2)%3];
        let uv=|p:Point|coordinates.map(|k|p[k]);
        let output=proposed.map(uv);
        let Some(references)=self.tiles.get(&(x,y))else{return Ok((false,0));};
        // Two independently projected originals accepted within this
        // radius of the output cannot differ by more than the signed
        // original-to-original overlap tolerance anywhere on that face.
        let radius=Range::exact(maximum_error).mul(Range::exact(0.5)).low;
        let mut compared=0usize;
        for &(view,face) in references{
            b.charge(64,c)?;
            let native=banks[view][face];let source=native.map(uv);
            if strictly_disjoint(output,source,b,c)?{continue;}
            compared+=1;
            // Height disagreement is affine over the proposed triangle.
            // Bounding its values at all three corners also bounds it at
            // every original intersection, including a subpixel island.
            let projected=source.map(|p|p.map(Range::exact));
            let denominator=orient(projected[0],projected[1],projected[2]);
            if !denominator.defined||denominator.low<=0.&&denominator.high>=0.{return Ok((false,compared));}
            for (local,world) in output.into_iter().zip(proposed){
                b.charge(192,c)?;
                let point=local.map(Range::exact);
                let weights=std::array::from_fn::<_,3,_>(|i|
                    orient(projected[(i+1)%3],projected[(i+2)%3],point).div(denominator));
                // Evaluate around one source height: a large global frame
                // origin must not manufacture residuals through cancellation.
                let origin=Range::exact(native[0][self.axis]);
                let axial=origin.add((1..3).fold(Range::exact(0.),|sum,i|sum.add(weights[i].mul(
                    Range::exact(native[i][self.axis]).sub(origin)))));
                let residual=Range::exact(world[self.axis]).sub(axial);
                if !residual.defined||residual.low< -radius||residual.high>radius{return Ok((false,compared));}
            }
        }
        Ok((compared!=0,compared))
    }
}

fn orient(a:[Range;2],z:[Range;2],q:[Range;2])->Range{
    z[0].sub(a[0]).mul(q[1].sub(a[1])).sub(z[1].sub(a[1]).mul(q[0].sub(a[0])))
}
fn strictly_disjoint(a:Planar,z:Planar,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Cheap exact coordinate ordering first; no tolerance here may hide a
    // possibly intersecting original from the directed plane comparison.
    for i in 0..2{
        let extrema=|tri:Planar|tri.into_iter().fold([f64::INFINITY,f64::NEG_INFINITY],
            |range,p|[range[0].min(p[i]),range[1].max(p[i])]);
        let [alo,ahi]=extrema(a);let [zlo,zhi]=extrema(z);
        if ahi<zlo||zhi<alo{return Ok(true);}
    }
    for (local,other) in [(a,z),(z,a)]{
        for i in 0..3{
            let p=local[i];let q=local[(i+1)%3];
            let inside=orientation_2d([p,q,local[(i+2)%3]],b,c)?;
            if inside==Ordering::Equal{return Ok(false);}
            let outside=inside.reverse();
            if orientation_2d([p,q,other[0]],b,c)?==outside&&orientation_2d([p,q,other[1]],b,c)?==outside
                &&orientation_2d([p,q,other[2]],b,c)?==outside{return Ok(true);}
        }
    }
    Ok(false)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn sub_sample_discordance_blocks_the_actual_intersection_not_the_other_tile(){
        let original=vec![vec![[[0.,0.,1.],[2.,0.,1.],[0.,2.,1.]]],
            vec![[[0.61,0.29,1.03],[0.63,0.29,1.03],[0.61,0.31,1.03]]]];
        let candidate=[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]];
        let safe=[[0.,1.,1.],[1.,1.,1.],[0.,1.9,1.]];
        let mut b=Budget::new(1<<27,1<<28);let c=AtomicBool::new(false);
        let index=Index::build(&original,2,[0.,0.],1.,[2,2],&mut b,&c).unwrap();
        assert!(!index.check(0,0,candidate,&original,0.001,&mut b,&c).unwrap().0);
        assert!(index.check(0,1,safe,&original,0.001,&mut b,&c).unwrap().0);
    }
}
