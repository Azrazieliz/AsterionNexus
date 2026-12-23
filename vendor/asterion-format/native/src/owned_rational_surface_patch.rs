//! An editable positive-weight tensor-product Bézier surface. The retained
//! controls are the construction authority; the conforming triangle chart is
//! a bounded realization, not a reconstruction or a collection of loft slices.
use super::{cap,cross,number,positive,quad,unit,vector,MetricPart,PathChart,V3};
use crate::{owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
struct H { value:[f64;4], enclosure:[Range;4] }
impl H {
    fn source(value:&Value,axis_scale:V3)->Result<Self> {
        let v=value.as_array().filter(|v|v.len()==4).ok_or("E_TYPE: actual weighted metric surface control [x,y,z,w]")?;
        let original=[number(&v[0])?,number(&v[1])?,number(&v[2])?];
        let p:V3=std::array::from_fn(|i|original[i]*axis_scale[i]);
        let w=positive(&v[3])?;
        let values=[p[0]*w,p[1]*w,p[2]*w,w];
        let enclosure=std::array::from_fn(|i|if i==3{Range::exact(w)}else{
            Range::exact(original[i]).mul(Range::exact(axis_scale[i])).mul(Range::exact(w))
        });
        if values.iter().any(|v|!v.is_finite())||enclosure.iter().any(|r|!r.defined){
            return Err("E_NUMERIC: finite actual homogeneous surface control".into());
        }
        Ok(Self{value:values,enclosure})
    }
    fn half(a:Self,z:Self)->Self {
        let half=Range::exact(0.5);
        Self{value:std::array::from_fn(|i|a.value[i]*0.5+z.value[i]*0.5),
            enclosure:std::array::from_fn(|i|a.enclosure[i].mul(half).add(z.enclosure[i].mul(half)))}
    }
    fn point(self)->Result<V3> {
        let w=self.value[3];
        let p=std::array::from_fn(|i|self.value[i]/w);
        if w<=0.||p.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: positive finite rational patch sample".into());}
        Ok(p)
    }
}
struct Net { width:usize,height:usize,controls:Vec<H> }
impl Net {
    fn split(&self,along_u:bool,b:&mut Budget,c:&AtomicBool)->Result<[Self;2]>{
        let (lanes,n,stride,step)=if along_u{(self.height,self.width,self.width,1)}
            else{(self.width,self.height,1,self.width)};
        let mut a=self.controls.clone();
        let mut z=self.controls.clone();
        let mut lane=Vec::with_capacity(n);
        for k in 0..lanes{
            lane.clear();
            for i in 0..n{b.charge(1,c)?;lane.push(self.controls[k*stride+i*step]);}
            for row in 1..n{
                for i in 0..n-row{b.charge(24,c)?;lane[i]=H::half(lane[i],lane[i+1]);}
                a[k*stride+row*step]=lane[0];z[k*stride+(n-1-row)*step]=lane[n-1-row];
            }
        }
        Ok([Self{width:self.width,height:self.height,controls:a},Self{width:self.width,height:self.height,controls:z}])
    }
    fn corners(&self)->[H;4] {
        let u=self.width-1;let v=(self.height-1)*self.width;
        [self.controls[0],self.controls[u],self.controls[v],self.controls[u+v]]
    }
    fn normal(&self,i:usize)->Result<V3> {
        let w=self.width;let h=self.height;
        let x=if i%2==0{0}else{w-1};
        let y=if i/2==0{0}else{h-1};
        let at=self.controls[y*w+x];
        let value=at.point()?;
        let derivative=|a:H,z:H|->Result<V3>{
            let dw=z.value[3]-a.value[3];
            let u=std::array::from_fn(|k|(z.value[k]-a.value[k])-value[k]*dw);
            // The common scale (degree, positive sample weight and dyadic
            // domain width) does not change direction.
            unit(u)
        };
        let (ua,uz)=if x==0{(x,x+1)}else{(x-1,x)};
        let (va,vz)=if y==0{(y,y+1)}else{(y-1,y)};
        let du=derivative(self.controls[y*w+ua],self.controls[y*w+uz])?;
        let dv=derivative(self.controls[va*w+x],self.controls[vz*w+x])?;
        unit(cross(du,dv))
    }
    fn bound(&self,corners:[V3;4],b:&mut Budget,c:&AtomicBool)->Result<f64> {
        let [a,u,v,z]=corners.map(|p|p.map(Range::exact));
        // Compare the rational patch to the bilinear interpolation of the exact
        // emitted corners. Use the positive homogeneous weights to bound the
        // difference between rational and unweighted Bernstein coefficients.
        let ru:[Range;3]=std::array::from_fn(|i|u[i].sub(a[i]));
        let rv:[Range;3]=std::array::from_fn(|i|v[i].sub(a[i]));
        let mix:[Range;3]=std::array::from_fn(|i|z[i].sub(v[i]).sub(u[i]).add(a[i]));
        let mut low=f64::INFINITY;let mut high=0f64;let mut error=0f64;let mut span=0f64;
        for (index,h) in self.controls.iter().enumerate(){
            b.charge(112,c)?;
            let w=h.enclosure[3];
            if !w.defined||w.low<=0.{return Err("E_UNIDENTIFIED: positive rational patch weight not enclosed".into());}
            low=low.min(w.low);high=high.max(w.high);
            let x=Range::exact((index%self.width) as f64).div(Range::exact((self.width-1) as f64));
            let y=Range::exact((index/self.width) as f64).div(Range::exact((self.height-1) as f64));
            let location:[Range;3]=std::array::from_fn(|i|ru[i].mul(x).add(rv[i].mul(y)).add(mix[i].mul(x).mul(y)));
            span=span.max(l1(location)?);
            error=error.max(l1(std::array::from_fn(|i|h.enclosure[i].div(w).sub(a[i]).sub(location[i])))?);
        }
        let skew=Range::exact(high).sub(Range::exact(low)).div(Range::exact(low));
        // On either emitted triangle the mixed bilinear term differs from its
        // affine interpolant by at most 1/4 of the cross difference.
        let result=Range::exact(error).add(skew.mul(Range::exact(span)))
            .add(Range::exact(l1(mix)?).mul(Range::exact(0.25)));
        if !result.defined{return Err("E_UNIDENTIFIED: unbounded actual rational patch deviation".into());}
        Ok(result.high)
    }
}
fn l1(values:[Range;3])->Result<f64>{
    let mut result=Range::exact(0.);
    for value in values {
        if !value.defined{return Err("E_UNIDENTIFIED: undescribed finite spatial patch interval".into());}
        result=result.add(Range::exact(value.low.abs().max(value.high.abs())));
    }
    if !result.defined{return Err("E_UNIDENTIFIED: finite spatial patch radius".into());}
    Ok(result.high)
}
struct Grid { u_steps:usize, points:Vec<Option<V3>>, normals:Vec<Option<V3>>, worst:f64,tolerance:f64 }
impl Grid {
    fn cover(&mut self,net:&Net,x:usize,y:usize,width:usize,height:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        if width==1&&height==1{
            let columns=self.u_steps+1;
            let ids=[y*columns+x,y*columns+x+1,(y+1)*columns+x,(y+1)*columns+x+1];
            let mut corners=[[0.;3];4];
            for (i,p) in net.corners().into_iter().enumerate(){
                // Use the *same* emitted vertex on both sides of a dyadic edge.
                // Each adjoining patch certifies its own interval to that value.
                let at=&mut self.points[ids[i]];
                corners[i]=match *at{Some(v)=>v,None=>{let v=p.point()?;*at=Some(v);v}};
            }
            let bound=net.bound(corners,b,c)?;
            self.worst=self.worst.max(bound);
            if bound>self.tolerance{return Ok(false);}
            for (i,&id) in ids.iter().enumerate(){
                b.charge(96,c)?;
                if self.normals[id].is_none(){self.normals[id]=Some(net.normal(i)?);}
            }
            return Ok(true);
        }
        let split_u=width>=height&&width>1;
        let next_width=if split_u{width/2}else{width};
        let next_height=if split_u{height}else{height/2};
        for (i,region) in net.split(split_u,b,c)?.iter().enumerate(){
            let dx=if split_u{i*next_width}else{0};
            let dy=if split_u{0}else{i*next_height};
            if !self.cover(region,x+dx,y+dy,next_width,next_height,b,c)?{return Ok(false);}
        }
        Ok(true)
    }
}
pub(super) fn construct(row:&Value,max_faces:usize,b:&mut Budget,c:&AtomicBool)->Result<MetricPart>{
    let rows=row["controlNetMetres"].as_array().filter(|v|v.len()>=2)
        .ok_or("E_TYPE: actual tensor patch needs at least two control rows")?;
    let width=rows[0].as_array().filter(|v|v.len()>=2).ok_or("E_TYPE: actual tensor patch needs at least two control columns")?.len();
    let height=rows.len();
    let count=width.checked_mul(height).ok_or("E_LIMIT: actual rational surface control population")?;
    // The actual resource budget bounds degree separately from emitted faces.
    // Checked shifts and the face grant bound recursion.
    let axis_scale=if row["controlNetScale"].is_null(){[1.;3]}else{vector(&row["controlNetScale"])?};
    if axis_scale.iter().any(|v|*v<=0.){return Err("E_TYPE: positive axis ratios for authored rational patch".into());}
    let closed=match row.get("weldU"){
        None=>false,Some(value)=>value.as_bool().ok_or("E_TYPE: explicit rational patch U seam authority")?,
    };
    let tolerance=positive(&row["maximumChordDeviationMetres"])?;
    let levels=cap(row,"maximumRefinementDepth")?;
    let extent=usize::try_from((max_faces/2).checked_ilog2().ok_or("E_LIMIT: actual tensor patch mesh admission")?)?;
    let depth=extent.min(levels.saturating_mul(2));
    let cell_memory=count.checked_mul(std::mem::size_of::<H>()).ok_or("E_LIMIT: actual tensor patch control bytes")?;
    let result=b.with_live_scope(|b|->Result<MetricPart>{
        b.reserve(u64::try_from(cell_memory)?)?;
        let mut controls=Vec::with_capacity(count);
        for line in rows{
            let line=line.as_array().filter(|v|v.len()==width).ok_or("E_TYPE: rectangular actual rational control net")?;
            if closed&&line.first()!=line.last(){
                return Err("E_TOPOLOGY: the authored rational U boundaries do not have an identical weighted control curve".into());
            }
            for point in line{b.charge(32,c)?;controls.push(H::source(point,axis_scale)?);}
        }
        let net=Net{width,height,controls};
        for level in 0..=depth {
            // Increasing total degree of dyadic subdivision examines every
            // candidate of fewer faces first. Smooth directions do not pay
            // for the tessellation required by a differently curved axis.
            let low=level.saturating_sub(levels);
            let high=levels.min(level);
            let middle=(level/2).clamp(low,high);
            let ordered=std::iter::once(middle)
                .chain((1..=level).flat_map(|offset|[middle.checked_sub(offset),middle.checked_add(offset)]
                    .into_iter().flatten().filter(move |&i|i>=low&&i<=high)));
            for u_level in ordered{
                let v_level=level-u_level;
                // A welded closed ring needs at least three distinct logical
                // vertices, and the dyadic grid consequently needs four.
                if closed&&u_level<2{continue;}
                let u_steps=1usize.checked_shl(u32::try_from(u_level)?).ok_or("E_LIMIT: tensor patch U depth")?;
                let v_steps=1usize.checked_shl(u32::try_from(v_level)?).ok_or("E_LIMIT: tensor patch V depth")?;
                let stride=u_steps.checked_add(1).ok_or("E_LIMIT: tensor patch columns")?;
                let rows=v_steps.checked_add(1).ok_or("E_LIMIT: tensor patch rows")?;
                let point_count=stride.checked_mul(rows).ok_or("E_LIMIT: tensor patch vertices")?;
                let face_count=u_steps.checked_mul(v_steps).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: tensor patch faces")?;
                let active=b.with_live_scope(|b|->Result<Option<MetricPart>>{
                    // Only this candidate's actual recursion can be resident.
                    // A generous caller maximum must not pre-reject a small mesh.
                    let scratch=cell_memory.checked_mul(level.checked_mul(2).and_then(|n|n.checked_add(3))
                        .ok_or("E_LIMIT: admitted tensor trial depth")?).ok_or("E_LIMIT: simultaneous tensor subdivision scratch")?;
                    let memory=point_count.checked_mul(168).and_then(|v|v.checked_add(face_count.checked_mul(64)?))
                        .and_then(|v|v.checked_add(scratch)).ok_or("E_LIMIT: simultaneous tensor subdivisions, output and grid")?;
                    b.reserve(u64::try_from(memory)?)?;
                    b.charge(u64::try_from(point_count)?,c)?;
                    let mut grid=Grid{u_steps,points:vec![None;point_count],normals:vec![None;point_count],worst:0.,tolerance};
                    if !grid.cover(&net,0,0,u_steps,v_steps,b,c)?{return Ok(None);}
                    let vertices=grid.points.into_iter().collect::<Option<Vec<_>>>()
                        .ok_or("E_INTEGRITY: missing admitted tensor patch corner")?;
                    let normals=grid.normals.into_iter().collect::<Option<Vec<_>>>()
                        .ok_or("E_INTEGRITY: missing admitted rational patch normal")?;
                    if closed{
                        for y in 0..rows{
                            b.charge(8,c)?;
                            if vertices[y*stride]!=vertices[y*stride+u_steps]{
                                return Err("E_TOPOLOGY: rational U seam is not an exact shared rendered coordinate".into());
                            }
                        }
                    }
                    let u=(0..stride).map(|i|i as f64/u_steps as f64).collect::<Vec<_>>();
                    let v=(0..rows).map(|i|i as f64/v_steps as f64).collect::<Vec<_>>();
                    let mut part=MetricPart{vertices,faces:Vec::with_capacity(face_count),axial:None,profile:None};
                    for y in 0..v_steps{
                        for x in 0..u_steps{
                            b.charge(64,c)?;
                            let a=y*stride+x;let z=a+stride;
                            quad(&mut part,a,a+1,z+1,z,"rational-patch-surface");
                        }
                    }
                    part.profile=Some(PathChart{parameters:u,heights:v,closed:false,coincident_last_column:closed,
                        bounds:[[0.,0.],[1.,1.]],ring_size:stride,cross_section_uv:Vec::new(),smooth_normals:Some(normals),
                        accuracy:json!({"construction":"positive rational tensor-product Bezier with conforming dyadic chart",
                            "controlRows":height,"controlColumns":width,"authoredLocalAxisRatios":axis_scale,"dyadicSubdivisionDepth":[u_level,v_level],
                            "requestedLocalDeviationMetres":tolerance,"directedLocalDeviationUpperMetres":grid.worst,
                            "originalCalibrationClaimed":false,"actualPlanarCaps":false,"actualAnalyticTangentNormals":true,"exactWeldedUSeam":closed})});
                    Ok(Some(part))
                })?;
                if let Some(part)=active{return Ok(part);}
            }
        }
        Err("E_UNIDENTIFIED: tensor patch cannot meet its surface tolerance within the actual mesh grant".into())
    })?;
    let retained=result.vertices.len().checked_mul(96).and_then(|v|v.checked_add(result.faces.len().checked_mul(64)?))
        .and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: actual retained rational surface output")?;
    b.reserve(u64::try_from(retained)?)?;
    Ok(result)
}

#[cfg(test)]
mod future_fixture{
    use super::*;
    #[test]
    fn actual_bivariate_rational_surface_refines_a_saddle_and_neighboring_faces_share_corners(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let mut recipe=json!({"shape":"rational-patch","maximumRefinementDepth":8,"maximumChordDeviationMetres":0.012,
            "controlNetMetres":[[[0.,0.,0.,1.],[0.5,0.,0.75,0.8],[1.,0.,0.,1.]],
                                [[0.,0.5,-0.5,1.],[0.5,0.5,0.1,1.4],[1.,0.5,-0.5,1.]],
                                [[0.,1.,0.,1.],[0.5,1.,0.75,0.8],[1.,1.,0.,1.]]]});
        let part=construct(&recipe,8192,&mut b,&c).unwrap();
        let chart=part.profile.as_ref().unwrap();
        let steps=chart.ring_size-1;let vertical=chart.heights.len()-1;
        assert!(steps>1&&vertical>1);
        assert_eq!(part.faces.len(),2*steps*vertical);
        assert_eq!(part.faces[1].0[1],part.faces[3].0[2]);
        assert_eq!(part.faces[0].0[1],part.faces[3].0[0]);
        let center=(vertical/2)*chart.ring_size+steps/2;
        // Direct rational Bernstein observation, independent of the emitter.
        assert!((part.vertices[center][2]-0.06/1.05).abs()<1e-12);
        assert!(chart.accuracy["directedLocalDeviationUpperMetres"].as_f64().unwrap()<=0.012);
        recipe["maximumRefinementDepth"]=json!(1);
        assert!(construct(&recipe,8192,&mut b,&c).err().unwrap().to_string().contains("cannot meet"));
    }
    #[test]
    fn curved_u_with_linear_v_does_not_require_a_square_grid(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let recipe=json!({"shape":"rational-patch","maximumRefinementDepth":8,"maximumChordDeviationMetres":0.008,
            "controlNetMetres":[[[0.,0.,0.,1.],[0.5,0.,0.75,1.],[1.,0.,0.,1.]],
                                [[0.,1.,0.,1.],[0.5,1.,0.75,1.],[1.,1.,0.,1.]]]});
        let p=construct(&recipe,64,&mut b,&c).unwrap();
        let chart=p.profile.unwrap();
        assert_eq!(chart.heights.len(),2);
        assert!(chart.ring_size>3);
        assert_eq!(p.faces.len(),2*(chart.ring_size-1));
    }

}
