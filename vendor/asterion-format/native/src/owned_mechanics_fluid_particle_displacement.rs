//! Fully submerged rigid bodies in one independently proved resident cell.
//! The existing finite-volume state continues to represent WATER ONLY.
//! For a body staying inside that cell, its closed native volume contributes
//! V/A to the actual mean free surface. A horizontal drag translation does
//! not move occupied volume across cell faces. The equivalent flat-bed model
//! is explicit: it is not resolved 3D flow around the hull.
use super::*;
use crate::native_geometry::{orientation_2d,orientation_3d,shell_orientation,Point,Triangle};
use std::cmp::Ordering;
use std::collections::{BTreeMap,BTreeSet};
#[path="owned_mechanics_fluid_particle_occupancy.rs"]pub(in super::super) mod occupancy;

pub(in super::super) struct Proof{
    datum:f64,volume:Range,maximum_head_error:f64,
    vertices:usize,faces:usize,face_ids:Vec<usize>,head_bound:Option<Range>,
    triangles:Vec<Triangle>,resident_column:Option<occupancy::Column>,original_clip:Option<Range>,
}
// The prescribed vertical-axis screw has an exact rational unit-circle
// parameter u = gain*t² (t is the original rational native clock). Every
// intermediate physical transform lies inside the single conservative
// swept cylinder, independently of sample cadence.
pub(super) struct Yaw{
    centre:Point,axis:usize,gain:f64,radius:f64,tolerance:f64,
    points:Vec<([usize;3],Point)>,
}
impl Yaw{
    pub(super) fn read(record:&Value,policy:&Value,input:&Value,name:&str,axis:usize,bindings:&[Value],positions:&[f64],
        baseline:Option<&[Value]>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if record["schema"]!="asterion.native-resident-prescribed-yaw/1"
            ||record.as_object().is_none_or(|v|v.len()!=4)||axis>=3||policy["allowResidentPrescribedYaw"]!=true
            ||!input["channel"]["grid"]["stationaryBaffles"].is_null(){
            return Err("E_SCOPE: original single-column analytic vertical yaw requires an unobstructed surveyed liquid cell".into());
        }
        let gain=real(&record["stereographicGainPerSecondSquared"])?;
        let tolerance=real(&record["maximumProjectionErrorMetres"])?;
        if gain==0.||tolerance<=0.||tolerance>real(&policy["maximumYawProjectionErrorMetres"])?{
            return Err("E_SCOPE: actual finite prescribed yaw and explicit output projection error grant".into());
        }
        let pivot=array(&record["pivotMetres"])?;
        if pivot.len()!=3{return Err("E_BINDING: exact original immersed solid vertical yaw pivot".into());}
        let centre=[real(&pivot[0])?,real(&pivot[1])?,real(&pivot[2])?];
        let liquid=&input["channel"]["component"];
        for v in array(&input["collisionGeometry"]["vertices"])?{
            b.charge(14,c)?;
            if v["source"]["component"]!=name&&v["source"]["component"]!=*liquid{
                return Err("E_SCOPE: source prescribed yaw cylinder cannot infer occlusion clearance for unrelated geometry".into());
            }
        }
        let (points,radius)=b.with_live_scope(|b|{
            let mut rows=BTreeMap::new();
            for (i,q) in bindings.iter().enumerate(){
                b.charge(22,c)?;
                if q["id"]!=name{continue;}
                let key=size(&q["vertex"])?;let k=size(&q["axis"])?;
                if k>=3{return Err("E_BINDING: actual yaw original world coordinate axis".into());}
                if !rows.contains_key(&key){b.reserve(160)?;}
                let slots=rows.entry(key).or_insert([None;3]);
                if slots[k].replace(i).is_some(){return Err("E_BINDING: actual yaw vertex has conflicting original coordinate ordinals".into());}
            }
            b.reserve(bytes(rows.len(),128)?)?;
            let a=(axis+1)%3;let z=(axis+2)%3;
            let e=Range::exact;
            let mut radius=0f64;let mut points=Vec::with_capacity(rows.len());
            for slots in rows.values(){
                b.charge(64,c)?;
                let [Some(x),Some(y),Some(z0)]=*slots else{return Err("E_BINDING: actual yaw source vertex must carry complete coordinates".into());};
                let ids=[x,y,z0];let mut point=[0.;3];
                for k in 0..3{point[k]=if let Some(source)=baseline{real(&source[ids[k]])?}else{positions[ids[k]]};}
                let squared=e(point[a]).sub(e(centre[a])).square().add(e(point[z]).sub(e(centre[z])).square());
                let bound=interval::sqrt_range(squared,b,c)?;
                if !bound.defined{return Err("E_NUMERIC: directed sampled-independent original yaw radius".into());}
                radius=radius.max(bound.high);
                points.push((ids,point));
            }
            Ok::<_,Box<dyn std::error::Error>>((points,radius))
        })?;
        b.reserve(bytes(points.len(),64)?.checked_add(512).ok_or("E_LIMIT: retained measured yaw source geometry")?)?;
        if radius<=0.||points.is_empty(){return Err("E_EVIDENCE: actual nontrivial swept solid yaw radius".into());}
        Ok(Self{centre,axis,gain,radius,tolerance,points})
    }
    pub(super) fn extend_envelope(&self,lower:&mut Point,upper:&mut Point)->Result<()>{
        for k in 0..3{
            if k==self.axis{continue;}
            let end=Range::exact(self.radius).add(Range::exact(self.tolerance));
            let coordinate=Range::exact(self.centre[k]).add(Range::interval(-end.high,end.high));
            if !coordinate.defined{return Err("E_NUMERIC: actual continuous authored yaw support cylinder".into());}
            lower[k]=coordinate.low;upper[k]=coordinate.high;
        }
        Ok(())
    }
    pub(super) fn project(&self,when:&Value,axis:usize,shift:f64,values:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let at=crate::owned_mechanics::cycle::rational(when)?;
        if at.numerator<0||axis==self.axis||axis>=3{return Err("E_CLOCK: actual authored yaw and independent horizontal displacement axes".into());}
        let clock=interval::rational_clock_key(at);
        let e=Range::exact;
        let u=e(self.gain).mul(clock.square());
        let shown=at.numerator as f64/at.denominator as f64;
        let p=self.gain*shown*shown;
        let d=1.+p*p;
        let directed=e(1.).add(u.square());
        let cos=e(1.).sub(u.square()).div(directed);
        let sin=e(2.).mul(u).div(directed);
        if !d.is_finite()||!cos.defined||!sin.defined{return Err("E_NUMERIC: signed prescribed yaw projection is outside its finite rational support".into());}
        let a=(self.axis+1)%3;let z=(self.axis+2)%3;
        let s=2.*p/d;let q=(1.-p*p)/d;
        for &(ids,point) in &self.points{
            b.charge(180,c)?;
            let mut wire=point;
            let x=point[a]-self.centre[a];let y=point[z]-self.centre[z];
            wire[a]=self.centre[a]+(q*x-s*y);wire[z]=self.centre[z]+(s*x+q*y);
            // At the exact original origin, do not introduce a subtraction
            // and addition round-trip into already enrolled world geometry.
            if at.numerator==0{wire=point;}
            wire[axis]+=shift;
            let x=e(point[a]).sub(e(self.centre[a]));let y=e(point[z]).sub(e(self.centre[z]));
            let mut expected=point.map(e);
            expected[a]=e(self.centre[a]).add(cos.mul(x).sub(sin.mul(y)));
            expected[z]=e(self.centre[z]).add(sin.mul(x).add(cos.mul(y)));
            if at.numerator==0{expected=point.map(e);}
            expected[axis]=expected[axis].add(e(shift));
            for k in 0..3{
                let error=e(wire[k]).sub(expected[k]);
                if !error.defined||error.low< -self.tolerance||error.high>self.tolerance{
                    return Err("E_EVIDENCE: represented yaw pose differs from the original rigid unit-circle law".into());
                }
                *values.get_mut(ids[k]).ok_or("E_BINDING: actual prescribed yaw coordinate projection")?=wire[k];
            }
        }
        Ok(())
    }
    pub(super) fn receipt(&self)->Value{
        json!({"schema":"asterion.native-resident-prescribed-yaw-observation/1",
            "sourcePivotMetres":self.centre,"verticalAxis":self.axis,"stereographicGainPerSecondSquared":self.gain,
            "originalSweptCylinderRadiusMetres":self.radius,"maximumProjectionErrorMetres":self.tolerance,
            "residencyEnvelopeIncludesRepresentedProjectionMargin":true,
            "bodyYawLaw":"u=gain*t^2; cosine=(1-u^2)/(1+u^2); sine=2*u/(1+u^2)",
            "continuousClosedColumnResidenceIndependentOfPoseSamples":true,
            "rotationAuthority":"prescribed vertical rigid kinematics; no hydrodynamic torque solve",
            "geometryOutput":"native collision and artwork mesh positions at exact original render keys"})
    }
}

fn planar_overlap(a:Triangle,z:Triangle,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let project=|p:Point|[p[(axis+1)%3],p[(axis+2)%3]];
    let mut a=a.map(project);let mut z=z.map(project);
    if orientation_2d(a,b,c)?==Ordering::Less{a.swap(1,2);}
    if orientation_2d(z,b,c)?==Ordering::Less{z.swap(1,2);}
    for (p,q) in [(a,z),(z,a)]{for i in 0..3{
        let mut inside=false;
        for r in q{if orientation_2d([p[i],p[(i+1)%3],r],b,c)?==Ordering::Greater{inside=true;break;}}
        if !inside{return Ok(false);}
    }}
    Ok(true)
}
fn volume(triangles:&[Triangle],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let e=Range::exact;
    let origin=triangles[0][0];
    let mut v=e(0.);
    for t in triangles{
        b.charge(250,c)?;
        let p=t.map(|point|std::array::from_fn::<_,3,_>(|i|e(point[i]).sub(e(origin[i]))));
        let cross=|i:usize|p[1][(i+1)%3].mul(p[2][(i+2)%3]).sub(p[1][(i+2)%3].mul(p[2][(i+1)%3]));
        v=v.add((0..3).fold(e(0.),|sum,i|sum.add(p[0][i].mul(cross(i)))));
    }
    let v=v.div(e(6.));
    if !v.defined||v.low<=0.{return Err("E_EVIDENCE: independently observed native immersed solid positive volume".into());}
    Ok(v)
}
impl Proof{
    pub(in super::super) fn read(record:&Value,policy:&Value,input:&Value,name:&str,cell:usize,bindings:&[Value],positions:&[f64],
        baseline:Option<&[Value]>,adjacent:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if record["schema"]!="asterion.native-resident-convex-solid-liquid-displacement/1"||record.as_object().is_none_or(|v|v.len()!=2+usize::from(v.contains_key("prescribedYaw"))+usize::from(v.contains_key("prescribedCrossColumn"))+usize::from(v.contains_key("reciprocalCrossColumn")))
            ||policy["allowResidentDisplacedSolid"]!=true||!input["channel"]["movingBottomCoupling"].is_null()
            ||!adjacent.is_null(){
            return Err("E_SCOPE: fully immersed finite-volume solid needs one stationary original resident cell and explicit policy".into());
        }
        let max_faces=size(&policy["maximumDisplacedSolidFaces"])?;
        let max_volume=real(&policy["maximumDisplacedSolidVolumeCubicMetres"])?;
        let maximum_head_error=real(&record["maximumEquivalentBedErrorMetres"])?;
        let allowed_error=real(&policy["maximumDisplacedSolidBedErrorMetres"])?;
        if max_faces<4||max_volume<=0.||maximum_head_error<=0.||maximum_head_error>allowed_error{
            return Err("E_SCOPE: actual finite displaced volume, geometry and independent column residual grants".into());
        }
        let mut datum=None;
        for target in array(&input["channel"]["coordinateTargets"])?{
            b.charge(12,c)?;
            if size(&target["cell"])?!=cell{continue;}
            let value=real(&target["bedLevelMetres"])?;
            if datum.replace(value).is_some_and(|p|p!=value){return Err("E_BINDING: original solid resident floor datum".into());}
        }
        let datum=datum.ok_or("E_BINDING: solid resident cell must retain an authored physical floor datum")?;
        let geometry=&input["collisionGeometry"];
        if geometry["surfacePhysics"][name]["domain"]!="solid"{
            return Err("E_SCOPE: independently closed original immersed source must be enrolled as a solid".into());
        }
        let alleged=array(&geometry["vertices"])?;
        let source_faces=array(&geometry["triangles"])?;
        let geometry_max=size(&policy["maximumDisplacedSolidFaces"])?;
        let (volume,vertices,face_ids,triangles)=b.with_live_scope(|b|{
            let mut locations=BTreeMap::new();
            for (at,q) in bindings.iter().enumerate(){
                b.charge(18,c)?;
                if q["id"]!=name{continue;}
                let id=size(&q["vertex"])?;let k=size(&q["axis"])?;
                if k>=3{return Err("E_BINDING: actual original solid world axes".into());}
                if !locations.contains_key(&id){
                    if locations.len()>=geometry_max{return Err("E_LIMIT: actual immersed solid original vertex population".into());}
                    b.reserve(160)?;
                }
                let row=locations.entry(id).or_insert([None;3]);
                if row[k].replace(at).is_some(){return Err("E_BINDING: actual solid original coordinate has duplicate authority".into());}
            }
            let mut points=BTreeMap::new();let mut seen=BTreeSet::new();let mut bits=BTreeSet::new();
            for (index,q) in alleged.iter().enumerate(){
                b.charge(21,c)?;
                if q["source"]["component"]!=name&&q["id"]["component"]!=name{continue;}
                if q["source"]["component"]!=name||q["id"]["component"]!=name||q["id"]["vertex"]!=q["source"]["vertex"]{
                    return Err("E_BINDING: exact source identity of every immersed collision vertex".into());
                }
                let id=size(&q["source"]["vertex"])?;
                if !seen.insert(id){return Err("E_BINDING: actual solid original vertex is repeated in collision source".into());}
                let coords=locations.get(&id).ok_or("E_BINDING: actual solid original vertex position binding")?;
                let record=array(&q["position"])?;
                if record.len()!=3{return Err("E_BINDING: independently readable solid source coordinate".into());}
                let mut p=[0.;3];
                for k in 0..3{
                    let at=coords[k].ok_or("E_BINDING: actual solid original full XYZ incidence")?;
                    if record[k]["op"]!="coordinate"||size(&record[k]["index"])?!=at{
                        return Err("E_BINDING: actual solid must use its exact native coordinate selectors".into());
                    }
                    p[k]=if let Some(source)=baseline{real(&source[at])?}else{positions[at]};
                }
                if !bits.insert(p.map(|x|if x==0.{0}else{x.to_bits()})){
                    return Err("E_BINDING: exact immersed solid topology uses unique geometric vertex identities".into());
                }
                b.reserve(256)?;
                points.insert(index,p);
            }
            if points.len()<4||points.len()!=locations.len(){return Err("E_BINDING: every actual immersed original vertex must participate in the geometric shell roster".into());}
            let mut triangles=Vec::new();let mut projections=Vec::new();let mut edges=BTreeMap::<(usize,usize),(bool,usize)>::new();
            let mut used=BTreeSet::new();let mut ids=BTreeSet::new();let mut graph=Vec::new();
            for row in source_faces{
                b.charge(32,c)?;
                if row["source"]["component"]!=name&&row["id"]["component"]!=name{continue;}
                if row["source"]["component"]!=name||row["id"]["component"]!=name||row["id"]["triangle"]!=row["source"]["triangle"]{
                    return Err("E_BINDING: exact source identity of every immersed collision face".into());
                }
                if triangles.len()>=max_faces||real(&row["thickness"])?!=0.{
                    return Err("E_LIMIT: actual solid vertex geometry must bound volume independently of artificial shell thickness".into());
                }
                let id=size(&row["source"]["triangle"])?;
                if !ids.insert(id){return Err("E_BINDING: duplicate original solid triangle identity".into());}
                let q=array(&row["vertices"])?;
                if q.len()!=3{return Err("E_BINDING: actual solid oriented triangle roster".into());}
                let ranks=[size(&q[0])?,size(&q[1])?,size(&q[2])?];
                if ranks[0]==ranks[1]||ranks[0]==ranks[2]||ranks[1]==ranks[2]{
                    return Err("E_BINDING: actual solid triangulation has distinct vertices".into());
                }
                let t=[*points.get(&ranks[0]).ok_or("E_BINDING: actual solid first triangle vertex")?,
                    *points.get(&ranks[1]).ok_or("E_BINDING: actual solid second triangle vertex")?,
                    *points.get(&ranks[2]).ok_or("E_BINDING: actual solid third triangle vertex")?];
                let mut interior=false;
                for &p in points.values(){
                    b.charge(16,c)?;
                    match orientation_3d([t[0],t[1],t[2],p],b,c)?{
                        Ordering::Less=>interior=true,Ordering::Equal=>{},
                        Ordering::Greater=>return Err("E_EVIDENCE: original immersed faces do not bound an outward oriented convex solid".into()),
                    }
                }
                if !interior{return Err("E_EVIDENCE: actual immersed hull face lacks a strictly interior opposite point".into());}
                let mut axis=None;
                for k in 0..3{
                    if orientation_2d(t.map(|p|[p[(k+1)%3],p[(k+2)%3]]),b,c)?!=Ordering::Equal{axis=Some(k);break;}
                }
                let axis=axis.ok_or("E_BINDING: nondegenerate projected immersed hull face")?;
                b.reserve(704)?;
                let tri=triangles.len();
                graph.push(Vec::with_capacity(3));
                for (a,z) in [(ranks[0],ranks[1]),(ranks[1],ranks[2]),(ranks[2],ranks[0])]{
                    used.insert(a);
                    let edge=(a.min(z),a.max(z));let directed=a<z;
                    if let Some((prior,other))=edges.get_mut(&edge){
                        if *other==usize::MAX||*prior==directed{return Err("E_EVIDENCE: solid original oriented shell has nonmanifold edges".into());}
                        graph[*other].push(tri);graph[tri].push(*other);
                        *other=usize::MAX;
                    }else{edges.insert(edge,(directed,tri));}
                }
                triangles.push(t);projections.push(axis);
            }
            if triangles.len()<4||used.len()!=points.len()||edges.values().any(|row|row.1!=usize::MAX){
                return Err("E_EVIDENCE: actual immersed original shell is not complete and closed".into());
            }
            let mut pending=vec![0usize];let mut connected=BTreeSet::new();
            while let Some(i)=pending.pop(){
                b.charge(16,c)?;
                if connected.insert(i){pending.extend(graph[i].iter().copied());}
            }
            if connected.len()!=triangles.len(){return Err("E_EVIDENCE: actual immersed solid needs one connected oriented shell".into());}
            for (i,&t) in triangles.iter().enumerate(){for &z in &triangles[i+1..]{
                b.charge(20,c)?;
                let mut coplanar=true;
                for p in z{if orientation_3d([t[0],t[1],t[2],p],b,c)?!=Ordering::Equal{coplanar=false;break;}}
                if coplanar&&planar_overlap(t,z,projections[i],b,c)?{
                    return Err("E_EVIDENCE: original convex immersed shell double-covers its actual pressure volume".into());
                }
            }}
            if shell_orientation(&triangles,b,c)?!=Ordering::Greater{return Err("E_EVIDENCE: actual immersed solid oriented enclosed volume".into());}
            let volume=volume(&triangles,b,c)?;
            Ok::<_,Box<dyn std::error::Error>>((volume,points.len(),ids.into_iter().collect::<Vec<_>>(),triangles))
        })?;
        b.reserve(bytes(face_ids.len(),24)?.checked_add(bytes(triangles.len(),128)?).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: resident immersed solid receipt and replay mesh")?)?;
        if volume.high>max_volume{return Err("E_SCOPE: actual independently recovered immersed volume exceeds declaration".into());}
        Ok(Self{datum,volume,maximum_head_error,vertices,faces:face_ids.len(),face_ids,head_bound:None,triangles,resident_column:None,original_clip:None})
    }
    pub(super) fn locate(&mut self,origin:[f64;2],spacing:[f64;2],axes:[usize;2],cell:[usize;2],
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        let e=Range::exact;
        let area=e(spacing[0]).mul(e(spacing[1]));
        let gain=self.volume.div(area);
        if !gain.defined||gain.low<=0.{return Err("E_NUMERIC: actual finite-volume cross section of resident solid".into());}
        self.head_bound=Some(gain);
        let extents=std::array::from_fn(|i|{
            let centre=origin[i]+cell[i]as f64*spacing[i];
            [centre-0.5*spacing[i],centre+0.5*spacing[i]]
        });
        let column=occupancy::Column{axes,extents};
        let maximum_error=(area.mul(e(self.maximum_head_error))).low;
        if !maximum_error.is_finite()||maximum_error<=0.{return Err("E_BINDING: actual original solid occupancy error grant".into());}
        let clipped=b.with_live_scope(|b|->Result<Range>{
            occupancy::partition(&self.triangles,&[column],self.volume,maximum_error,b,c)?
                .first().copied().ok_or_else(||"E_BINDING: actual resident source solid must produce a clipped pressure column".into())
        })?;
        self.original_clip=Some(clipped);
        self.resident_column=Some(column);
        self.represented_bed(self.datum)?;
        Ok(())
    }
    pub(super) fn verify_swept_volume(&self,axis:usize,position:Range,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let col=self.resident_column.ok_or("E_BINDING: independently clipped native resident liquid column")?;
        let gain=self.head_bound.ok_or("E_BINDING: independently observed native resident solid volume")?;
        let area=self.volume.div(gain);
        let cap=area.mul(Range::exact(self.maximum_head_error));
        let occupied=occupancy::swept(&self.triangles,col,axis,position,b,c)?;
        let error=occupied.sub(self.volume);
        if !cap.defined||!error.defined||error.low< -cap.low||error.high>cap.low{
            return Err("E_EVIDENCE: actual translated solid crosses its enrolled displacement column".into());
        }
        Ok(())
    }
    pub(in super::super) fn cross_column_authority(&self)->(&[Triangle],Range,f64){
        (&self.triangles,self.volume,self.maximum_head_error)
    }
    pub(in super::super) fn cross_receipt(&self)->Value{
        json!({"schema":"asterion.native-cross-column-source-solid-observation/1",
            "sourceVertices":self.vertices,"sourceTriangles":self.faces,"sourceTriangleIds":self.face_ids,
            "originalHomePhysicalBedMetres":self.datum,"actualSolidVolumeCubicMetres":[self.volume.low,self.volume.high],
            "maximumEquivalentBedErrorMetres":self.maximum_head_error,"retainedStateVolume":"water-only",
            "volumeTransportAcrossCellFaces":true,
            "physicalScope":"fully submerged prescribed horizontal rigid kinematics; no hydrodynamic reciprocal torque or force"})
    }
    pub(super) fn datum(&self)->f64{self.datum}
    pub(super) fn physical_head(&self,water_depth:f64)->Result<Range>{
        let gain=self.head_bound.ok_or("E_BINDING: independently admitted original immersed column rise")?;
        let head=Range::exact(self.datum).add(Range::exact(water_depth)).add(gain);
        if !head.defined{return Err("E_NUMERIC: directed actual submerged solid clearance head".into());}
        Ok(head)
    }
    pub(super) fn represented_bed(&self,datum:f64)->Result<f64>{
        if datum!=self.datum{return Err("E_BINDING: original displaced solid floor datum changed".into());}
        let gain=self.head_bound.ok_or("E_BINDING: exact independently admitted immersed volume and cell area")?;
        occupancy::represented_column_floor(datum,gain,self.maximum_head_error)
    }
    pub(super) fn receipt(&self)->Result<Value>{
        let gain=self.head_bound.ok_or("E_BINDING: actual solid column projection")?;
        let clipped=self.original_clip.ok_or("E_BINDING: original solid column clipping is absent")?;
        Ok(json!({"schema":"asterion.native-resident-convex-solid-displacement-observation/1",
            "sourceVertices":self.vertices,"sourceTriangles":self.faces,"sourceTriangleIds":self.face_ids,
            "originalPhysicalBedMetres":self.datum,"representedHydraulicBedMetres":self.represented_bed(self.datum)?,
            "actualSolidVolumeCubicMetres":[self.volume.low,self.volume.high],
            "actualColumnRiseMetres":[gain.low,gain.high],"exactOriginalColumnClippedVolumeCubicMetres":[clipped.low,clipped.high],
            "actualSweptOccupancyMethod":"exact axis-plane clipping with independent directed source volume or rigid yaw cylinder","maximumEquivalentBedErrorMetres":self.maximum_head_error,
            "retainedStateVolume":"water-only","volumeTransportAcrossCellFaces":false,
            "physicalScope":"fully submerged convex rigid mesh and one fixed column; no resolved 3D pressure or rotational fluid inertia"}))
    }
}
