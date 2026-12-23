//! Metric rational profile loft with directed geometric error admission.
//! Curves are owned edit controls, not learned topology or a scan likeness.
use super::{cap,cross,dot,length,number,positive,quad,scale,sub,unit,vector,Frame,MetricPart,PathChart,V3};
use crate::{owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

const MAX_N:usize=6;
#[derive(Clone,Copy)]
struct H{n:[f64;3],i:[Range;3],exact:Option<[f64;2]>}
impl H{
    fn source(value:&Value)->Result<Self>{
        let row=value.as_array().filter(|n|n.len()==3).ok_or("E_TYPE: rational profile weighted metric control point")?;
        let (x,y,w)=(number(&row[0])?,number(&row[1])?,positive(&row[2])?);
        let i=[Range::exact(x).mul(Range::exact(w)),Range::exact(y).mul(Range::exact(w)),Range::exact(w)];
        if i.iter().any(|q|!q.defined){return Err("E_NUMERIC: overflowed authored rational control coordinate".into());}
        Ok(Self{n:[x*w,y*w,w],i,exact:Some([x,y])})
    }
    fn half(a:Self,z:Self)->Self{
        Self{n:std::array::from_fn(|i|a.n[i]*0.5+z.n[i]*0.5),
             i:std::array::from_fn(|i|a.i[i].mul(Range::exact(0.5)).add(z.i[i].mul(Range::exact(0.5)))),exact:None}
    }
    fn point(self)->Result<[f64;2]>{
        let p=self.exact.unwrap_or([self.n[0]/self.n[2],self.n[1]/self.n[2]]);
        if p.iter().any(|n|!n.is_finite())||self.n[2]<=0.{return Err("E_NUMERIC: finite positive-weight rational evaluation".into());}
        Ok(p)
    }
    fn enclosure(self)->[Range;2]{
        self.exact.map(|v|v.map(Range::exact)).unwrap_or_else(||[self.i[0].div(self.i[2]),self.i[1].div(self.i[2])])
    }
}
#[derive(Clone,Copy)]
struct Curve{c:[H;MAX_N],len:usize}
impl Curve{
    fn read(value:&Value)->Result<Self>{
        let points=value.as_array().filter(|v|(2..=MAX_N).contains(&v.len())).ok_or("E_TYPE: bounded positive-weight rational Bezier arc")?;
        let mut c=[H::source(&points[0])?;MAX_N];
        for (i,p) in points.iter().enumerate(){c[i]=H::source(p)?;}
        Ok(Self{c,len:points.len()})
    }
    fn start(self)->Result<[f64;2]>{self.c[0].point()}
    fn end(self)->Result<[f64;2]>{self.c[self.len-1].point()}
    fn split(self)->(Self,Self){
        let(mut a,mut z,mut tmp)=(self,self,self.c);
        for row in 1..self.len{
            for i in 0..self.len-row{tmp[i]=H::half(tmp[i],tmp[i+1]);}
            a.c[row]=tmp[0];z.c[self.len-1-row]=tmp[self.len-1-row];
        }
        (a,z)
    }
    fn chord_error(self,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let a=self.start()?;let z=self.end()?;
        let diff:[Range;2]=std::array::from_fn(|k|Range::exact(z[k]).sub(Range::exact(a[k])));
        let degree=Range::exact((self.len-1)as f64);
        let mut weight_low=f64::INFINITY;let mut weight_high=0f64;let mut error=0f64;
        for (i,h) in self.c[..self.len].iter().enumerate(){
            b.charge(96,c)?;
            if !h.i[2].defined||h.i[2].low<=0.{return Err("E_UNIDENTIFIED: positive rational weight enclosure is not resolved".into());}
            weight_low=weight_low.min(h.i[2].low);weight_high=weight_high.max(h.i[2].high);
            let u=Range::exact(i as f64).div(degree);let position=h.enclosure();
            let delta=std::array::from_fn(|j|position[j].sub(Range::exact(a[j]).add(diff[j].mul(u))));
            error=error.max(l1(delta)?);
        }
        // Positive homogeneous weights form a convex combination. Besides
        // distance from their matching chord controls, account for the exact
        // shift in the weighted vs ordinary Bernstein parameter.
        let shift=Range::exact(weight_high).sub(Range::exact(weight_low)).div(Range::exact(weight_low));
        let total=Range::exact(error).add(Range::exact(l1(diff)?).mul(shift));
        if !total.defined{return Err("E_UNIDENTIFIED: metric rational chord tolerance is unbounded".into());}
        Ok(total.high)
    }
}
fn positioned(frame:&Frame,p:[f64;2])->(V3,[Range;3]){
    let actual=frame.apply([p[0],p[1],0.]);
    let enclosure=std::array::from_fn(|k|Range::exact(frame.origin[k])
        .add(Range::exact(frame.u[k]).mul(Range::exact(p[0])))
        .add(Range::exact(frame.v[k]).mul(Range::exact(p[1]))));
    (actual,enclosure)
}
fn l1_spatial(value:[Range;3])->Result<f64>{
    let acc=Range::exact(l1([value[0],value[1]])?)
        .add(Range::exact(value[2].low.abs().max(value[2].high.abs())));
    if !value[2].defined||!acc.defined{return Err("E_UNIDENTIFIED: finite spatial loft enclosure".into());}
    Ok(acc.high)
}
fn station(value:&Value)->Result<Frame>{
    let origin=vector(&value["originMetres"])?;
    let axis=unit(vector(&value["axisDirection"])?)?;
    let radial=vector(&value["radialReference"])?;
    let u=unit(sub(radial,scale(axis,dot(axis,radial))))?;
    Ok(Frame{origin,u,v:unit(cross(axis,u))?,axis})
}
fn l1(value:[Range;2])->Result<f64>{
    if value.iter().any(|r|!r.defined){return Err("E_UNIDENTIFIED: nonfinite directed loft difference".into());}
    let sum=Range::exact(value[0].low.abs().max(value[0].high.abs())).add(Range::exact(value[1].low.abs().max(value[1].high.abs())));
    if !sum.defined{return Err("E_UNIDENTIFIED: directed rational surface length bound".into());}
    Ok(sum.high)
}
struct Samples{parameters:Vec<f64>,rings:Vec<Vec<[f64;2]>>,maximum:usize,worst:f64}
impl Samples{
    fn subdivision(&mut self,curves:&[Curve],frames:&[Frame],lo:f64,hi:f64,remaining:usize,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let mut deviation=0f64;
        let mut prior=None::<(V3,V3,f64)>;
        for (curve,frame) in curves.iter().zip(frames){
            let ua=l1_spatial(frame.u.map(Range::exact))?;
            let va=l1_spatial(frame.v.map(Range::exact))?;
            let local=Range::exact(curve.chord_error(b,c)?).mul(Range::exact(ua.max(va)));
            let (a,ar)=positioned(frame,curve.start()?);let (z,zr)=positioned(frame,curve.end()?);
            let per_ax=|interval:[Range;3],v:V3|l1_spatial(std::array::from_fn(|i|interval[i].sub(Range::exact(v[i]))));
            let error=local.add(Range::exact(per_ax(ar,a)?.max(per_ax(zr,z)?)));
            if !error.defined{return Err("E_UNIDENTIFIED: finite directed 3D profile chart".into());}
            let error=error.high;deviation=deviation.max(error);
            if let Some((pa,pz,pe))=prior{
                // Difference between the ruled chord quadrilateral (bilinear)
                // and its actual chosen two triangles is bounded by the
                // mixed metric derivative times the maximum barycentric 1/4.
                let mix=std::array::from_fn(|j|Range::exact(a[j]).sub(Range::exact(z[j]))
                    .sub(Range::exact(pa[j])).add(Range::exact(pz[j])));
                let error=Range::exact(error.max(pe)).add(Range::exact(l1_spatial(mix)?).mul(Range::exact(0.25)));
                if !error.defined{return Err("E_UNIDENTIFIED: directed ruled profile triangulation difference".into());}
                deviation=deviation.max(error.high);
            }
            prior=Some((a,z,error));
        }
        if deviation<=tolerance{
            if self.parameters.len()>=self.maximum{return Err("E_LIMIT: complete adaptive loft face and chart grant".into());}
            self.parameters.push(hi);
            for (ring,curve) in self.rings.iter_mut().zip(curves){ring.push(curve.end()?);}
            self.worst=self.worst.max(deviation);
            return Ok(());
        }
        if remaining==0{return Err("E_UNIDENTIFIED: adaptive rational profile needs finer admitted surface tolerance".into());}
        let (mut left,mut right)=(Vec::with_capacity(curves.len()),Vec::with_capacity(curves.len()));
        for curve in curves{
            b.charge(128,c)?;
            let (a,z)=curve.split();left.push(a);right.push(z);
        }
        let mid=lo*0.5+hi*0.5;
        if !(lo<mid&&mid<hi){return Err("E_UNIDENTIFIED: nonzero marked loft parameter interval".into());}
        self.subdivision(&left,frames,lo,mid,remaining-1,tolerance,b,c)?;
        self.subdivision(&right,frames,mid,hi,remaining-1,tolerance,b,c)
    }
}
pub(super) fn construct(row:&Value,max_faces:usize,b:&mut Budget,c:&AtomicBool)->Result<MetricPart>{
    let sections=row["sections"].as_array().filter(|n|(2..=64).contains(&n.len())).ok_or("E_TYPE: actual corresponding metric profile sections")?;
    let closed=row["closedRim"].as_bool().ok_or("E_TYPE: explicit open or welded-profile rim")?;
    let cap_ends=row["capEnds"].as_bool().ok_or("E_TYPE: explicit separate planar endcap authority")?;
    let tolerance=positive(&row["maximumChordDeviationMetres"])?;
    let levels=cap(row,"maximumRefinementDepth")?;
    let max_columns=max_faces.checked_div(2*(sections.len()-1)+2*usize::from(cap_ends)).ok_or("E_LIMIT: actual loft face incidence")?+1;
    if cap_ends&&!closed||levels>14||max_columns<3{return Err("E_SCOPE: cap requires a closed profile, and subdivision needs a finite face grant".into());}
    let first=sections[0]["arcs"].as_array().filter(|n|!n.is_empty()&&n.len()<max_columns).ok_or("E_LIMIT: complete bounded rational arc correspondence")?;
    let arc_count=first.len();
    let scratch=sections.len().checked_mul(arc_count).and_then(|n|n.checked_add(sections.len()*(levels+3)*3))
        .and_then(|n|n.checked_mul(std::mem::size_of::<Curve>()))
        .and_then(|n|n.checked_add(sections.len().checked_mul(max_columns)?.checked_mul(48)?))
        .and_then(|n|n.checked_add(max_faces.checked_mul(96)?)).ok_or("E_LIMIT: simultaneous rational loft geometry budget")?;
    b.reserve(u64::try_from(scratch)?)?;
    let mut heights=Vec::with_capacity(sections.len());let mut profiles=Vec::with_capacity(sections.len());
    let mut frames=Vec::<Frame>::with_capacity(sections.len());
    let spatial=!sections[0]["sectionFrame"].is_null();
    for section in sections{
        if spatial!=!section["sectionFrame"].is_null()||spatial&&!section["axialMetres"].is_null(){
            return Err("E_SCOPE: every actual loft section needs the same metric frame authority".into());
        }
        let (height,frame)=if spatial{
            let frame=station(&section["sectionFrame"])?;
            let previous=heights.last().copied().unwrap_or(0.);
            let height=frames.last().map_or(0.,|p|previous+length(sub(frame.origin,p.origin)));
            (height,frame)
        }else{
            let z=number(&section["axialMetres"])?;
            (z,Frame{origin:[0.,0.,z],u:[1.,0.,0.],v:[0.,1.,0.],axis:[0.,0.,1.]})
        };
        if !height.is_finite()||heights.last().is_some_and(|last|height<=*last){
            return Err("E_TOPOLOGY: strictly ordered distinct metric profile sections".into());
        }
        let arcs=section["arcs"].as_array().filter(|n|n.len()==arc_count).ok_or("E_SCOPE: every parallel loft section needs the same editable arc correspondence")?;
        let mut actual=Vec::with_capacity(arc_count);
        for (i,arc) in arcs.iter().enumerate(){
            b.charge(128,c)?;
            let curve=Curve::read(arc)?;
            let prior:Option<Curve>=actual.last().copied();
            if i>0&&prior.ok_or("E_INTEGRITY: previous rational arc")?.end()?!=curve.start()?{
                return Err("E_TOPOLOGY: corresponding authored rational arc endpoints do not actually weld".into());
            }
            actual.push(curve);
        }
        if closed&&actual[0].start()?!=actual[arc_count-1].end()?{
            return Err("E_TOPOLOGY: closed declared rational profile has an open seam".into());
        }
        heights.push(height);frames.push(frame);profiles.push(actual);
    }
    let mut samples=Samples{parameters:Vec::with_capacity(max_columns),rings:Vec::with_capacity(sections.len()),maximum:max_columns,worst:0.};
    samples.parameters.push(0.);
    for profile in &profiles{let mut ring=Vec::with_capacity(max_columns);ring.push(profile[0].start()?);samples.rings.push(ring);}
    for arc in 0..arc_count{
        let scope=profiles.iter().map(|profile|profile[arc]).collect::<Vec<_>>();
        let bound=arc_count as f64;
        samples.subdivision(&scope,&frames,arc as f64/bound,(arc+1)as f64/bound,levels,tolerance,b,c)?;
    }
    let ring_size=samples.parameters.len().checked_sub(usize::from(closed)).ok_or("E_TOPOLOGY: actual metric loft vertex incidence")?;
    if ring_size<2||closed&&ring_size<3{return Err("E_TOPOLOGY: actual observed profile contour extent".into());}
    let mut part=MetricPart{vertices:Vec::with_capacity(ring_size*sections.len()),faces:Vec::new(),axial:None,profile:None};
    let mut bounds=[[f64::INFINITY;2],[f64::NEG_INFINITY;2]];let mut cross_section_uv=Vec::with_capacity(ring_size*sections.len());
    for (i,ring) in samples.rings.iter().enumerate(){
        let points=&ring[..ring_size];
        let mut area=Range::exact(0.);
        for (k,&[x,y]) in points.iter().enumerate(){
            b.charge(64,c)?;
            let next=points[(k+1)%ring_size];
            if closed{
                area=area.add(Range::exact(x).mul(Range::exact(next[1])).sub(Range::exact(y).mul(Range::exact(next[0]))));
            }
            bounds[0][0]=bounds[0][0].min(x); bounds[0][1]=bounds[0][1].min(y);
            bounds[1][0]=bounds[1][0].max(x); bounds[1][1]=bounds[1][1].max(y);
            part.vertices.push(frames[i].apply([x,y,0.]));cross_section_uv.push([x,y]);
        }
        if closed&&(!area.defined||area.low<=0.){
            return Err("E_TOPOLOGY: closed metric loft needs positively oriented actual planar section".into());
        }
    }
    for station in 0..heights.len()-1{for i in 0..ring_size-usize::from(!closed){
        b.charge(64,c)?;
        let j=(i+1)%ring_size;let a=station*ring_size;let z=a+ring_size;
        quad(&mut part,a+i,a+j,z+j,z+i,"rational-profile-side");
    }}
    if cap_ends{
        for (which,station) in [0,heights.len()-1].into_iter().enumerate(){
            let cap=crate::owned_surface_edit::triangulate_simple_metric_cap(&samples.rings[station][..ring_size],b,c)?;
            for face in cap{
                let [a,z,q]=face.map(|v|v+station*ring_size);
                part.faces.push(if which==0{([a,q,z],"rational-profile-start-cap")}else{([a,z,q],"rational-profile-end-cap")});
            }
        }
    }
    if part.faces.len()>max_faces{return Err("E_LIMIT: all actual loft parts within aggregate face grant".into());}
    part.profile=Some(PathChart{parameters:samples.parameters,heights,closed,coincident_last_column:false,bounds,ring_size,cross_section_uv,smooth_normals:None,
        accuracy:json!({"construction":"positive rational Bezier profiles with continuous ruled section correspondence",
            "requestedLocalDeviationMetres":tolerance,"directedLocalDeviationUpperMetres":samples.worst,
            "arcCount":arc_count,"originalCalibrationClaimed":false,"actualPlanarCaps":cap_ends,"spatialSectionFrames":spatial})});
    Ok(part)
}

#[cfg(test)]
mod authored_fixture{
    use super::*;
    fn circle(scale:f64)->Value{
        let w=0.5f64.sqrt();
        json!([[[scale,0.,1.],[scale,scale,w],[0.,scale,1.]],
            [[0.,scale,1.],[-scale,scale,w],[-scale,0.,1.]],
            [[-scale,0.,1.],[-scale,-scale,w],[0.,-scale,1.]],
            [[0.,-scale,1.],[scale,-scale,w],[scale,0.,1.]]])
    }
    #[test]
    fn actual_rational_taper_emits_editable_closed_two_section_surface(){
        let mut recipe=json!({"shape":"rational-loft","closedRim":true,"capEnds":true,
            "maximumChordDeviationMetres":0.001,"maximumRefinementDepth":10,
            "sections":[{"axialMetres":0.,"arcs":circle(0.20)},{"axialMetres":0.4,"arcs":circle(0.10)}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let mesh=construct(&recipe,8192,&mut b,&c).unwrap();
        let chart=mesh.profile.as_ref().unwrap();
        assert_eq!(mesh.vertices.len(),2*chart.ring_size);
        assert!(chart.ring_size>12&&chart.closed);
        for p in &mesh.vertices{
            assert!((p[0].hypot(p[1])-if p[2]==0.{0.20}else{0.10}).abs()<1e-14);
        }
        let faces=mesh.faces.iter().map(|(f,_)|*f).collect::<Vec<_>>();
        let count=crate::owned_surface_edit::inspect_closed_topology(&faces,&mut b,&c).unwrap();
        assert!(count[0]>0);
        assert!(chart.accuracy["directedLocalDeviationUpperMetres"].as_f64().unwrap()<=0.001);
        assert!(mesh.faces.iter().any(|(_,label)|*label=="rational-profile-start-cap"));
        recipe["sections"][1]["arcs"][0][0][2]=json!(0.0);
        assert!(construct(&recipe,8192,&mut b,&c).is_err());
    }
    #[test]
    fn spatial_section_frames_generate_an_actual_bent_editable_profile(){
        let recipe=json!({"shape":"rational-loft","closedRim":true,"capEnds":true,
            "maximumChordDeviationMetres":0.001,"maximumRefinementDepth":10,
            "sections":[{"sectionFrame":{"originMetres":[0.,0.,0.],"axisDirection":[0.,0.,1.],"radialReference":[1.,0.,0.]},
                         "arcs":circle(0.05)},
                        {"sectionFrame":{"originMetres":[0.10,0.,0.40],"axisDirection":[0.30,0.,1.],"radialReference":[1.,0.,0.]},
                         "arcs":circle(0.06)},
                        {"sectionFrame":{"originMetres":[0.30,0.,0.70],"axisDirection":[0.65,0.,1.],"radialReference":[1.,0.,0.]},
                         "arcs":circle(0.05)}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let mesh=construct(&recipe,8192,&mut b,&c).unwrap();
        let chart=mesh.profile.as_ref().unwrap();
        assert_eq!(mesh.vertices.len(),3*chart.ring_size);
        let normal=unit([0.65,0.,1.]).unwrap();
        let end=&mesh.vertices[2*chart.ring_size..];
        assert!(end.iter().all(|v|dot(sub(*v,[0.30,0.,0.70]),normal).abs()<1e-14));
        assert!(end.iter().any(|v|(v[2]-0.70).abs()>0.012));
        assert_eq!(chart.accuracy["spatialSectionFrames"],true);
    }
    #[test]
    fn open_measured_profile_is_not_closed_by_default_or_granted_false_precision(){
        let recipe=json!({"shape":"rational-loft","closedRim":false,"capEnds":false,
            "maximumChordDeviationMetres":1e-8,"maximumRefinementDepth":1,
            "sections":[{"axialMetres":0.,"arcs":[[[0.,0.,1.],[1.,2.,0.4],[2.,0.,1.]]]},
                        {"axialMetres":1.,"arcs":[[[0.,0.,1.],[1.,4.,0.5],[1.5,0.,1.]]]}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let error=construct(&recipe,64,&mut b,&c).err().unwrap().to_string();
        assert!(error.contains("finer admitted surface tolerance"));
    }
}
