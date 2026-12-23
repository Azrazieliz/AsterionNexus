//! Independently preserve actual original texture coordinates, normals and
//! materials across bounded planar Boolean retessellation. True source
//! triangle boundaries are arrangement cuts, not guessed UV seams.
use super::{count,rows,vec,Arrangement,BoundaryFace,Budget,Ordering,Point,Result,Value};
use crate::{native_geometry::{RationalPlane,RationalVertex},owned_mechanics::interval::{sqrt_range,Range}};
use serde_json::json;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
pub(super) struct Policy{
    pub maximum_faces:usize,pub maximum_uv:f64,pub maximum_normal:f64,pub coincident:usize,pub cavity_material:Option<u64>,
}
pub(super) fn read(scope:&Value)->Result<Option<Policy>>{
    let Some(value)=scope.get("preserveBoundaryAppearance").filter(|v|!v.is_null())else{return Ok(None);};
    if value["schema"]!="asterion.native-planar-boolean-retained-appearance/1"||value.as_object().is_none_or(|v|v.len()!=5&&v.len()!=6){
        return Err("E_TYPE: source-only native Boolean appearance retention grant".into());
    }
    let maximum_faces=count(&value["maximumOriginalFaces"])?;
    let maximum_uv=super::super::real(&value["maximumPortableUvError"])?;
    let maximum_normal=super::super::real(&value["maximumUnitNormalError"])?;
    let coincident=match value["coincidentDonor"].as_str(){
        Some("target")=>0,Some("cutter")=>1,_=>return Err("E_SCOPE: explicit authority where both original solid boundaries coincide".into()),
    };
    if maximum_faces==0||maximum_uv<0.||maximum_normal<=0.||maximum_normal>2.{
        return Err("E_SCOPE: actual finite appearance admission and limits".into());
    }
    let cavity_material=value.get("cavityMaterial").filter(|v|!v.is_null()).map(super::super::integer).transpose()?;
    Ok(Some(Policy{maximum_faces,maximum_uv,maximum_normal,coincident,cavity_material}))
}

struct Face{points:[RationalVertex;3],plane:RationalPlane,uv:[[f64;2];3],normal:[Point;3],
    material:u64,label:String,source:usize}
pub(super) struct Source{faces:[Vec<Face>;2],policy:Policy}
impl Source{
    pub(super) fn load(policy:Policy,target:&Value,cutter:&Value,materials:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut faces=[Vec::new(),Vec::new()];
        let extent=rows(target,"triangles")?.len().checked_add(rows(cutter,"triangles")?.len()).ok_or("E_LIMIT: actual donor triangles")?;
        if extent>policy.maximum_faces{return Err("E_BUDGET: actual original texture/normal donors exceed the signed appearance grant".into());}
        b.reserve(u64::try_from(extent)?.checked_mul(4096).ok_or("E_LIMIT: actual retained rational face donors")?)?;
        for (i,part) in [target,cutter].into_iter().enumerate(){
            let positions=rows(part,"vertices")?;let uv=rows(part,"uv")?;let normals=rows(part,"normals")?;
            let role=rows(part,"faceLabels")?;
            let explicit=part["faceMaterials"].as_array();
            let triangles=rows(part,"triangles")?;faces[i].try_reserve_exact(triangles.len())?;
            if explicit.is_some_and(|v|v.len()!=triangles.len()){return Err("E_BINDING: original donor face material incidence".into());}
            for (j,triangle) in triangles.iter().enumerate(){
                b.charge(96,c)?;
                let corners=super::super::triple(triangle,positions.len())?;
                let p=[vec::<3>(&positions[corners[0]])?,vec::<3>(&positions[corners[1]])?,vec::<3>(&positions[corners[2]])?];
                let points=[RationalVertex::from_binary64(p[0],b,c)?,RationalVertex::from_binary64(p[1],b,c)?,
                    RationalVertex::from_binary64(p[2],b,c)?];
                let material=super::super::integer(explicit.map_or(&part["material"],|v|&v[j]))?;
                if usize::try_from(material)? >= materials{return Err("E_BINDING: missing authored Boolean donor material".into());}
                let label=role[j].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual original texture face role")?.to_owned();
                let plane=RationalPlane::from_triangle(p,b,c)?;
                let uv=[vec::<2>(&uv[corners[0]])?,vec::<2>(&uv[corners[1]])?,vec::<2>(&uv[corners[2]])?];
                let normal=[vec::<3>(&normals[corners[0]])?,vec::<3>(&normals[corners[1]])?,vec::<3>(&normals[corners[2]])?];
                faces[i].push(Face{points,plane,uv,normal,material,label,source:j});
            }
        }
        Ok(Self{faces,policy})
    }
    pub(super) fn assess(&self,model:&Arrangement,skin:&BoundaryFace,b:&mut Budget,c:&AtomicBool)->Result<Option<Attributes>>{
        let source=if skin.class==2{self.policy.coincident}else{skin.class};
        let polygon=&skin.polygon;
        let plane=&model.planes[polygon.plane];
        let mut candidate=None;
        for face in &self.faces[source]{
            b.charge(48,c)?;
            if face.plane!=plane.exact{continue;}
            let mut coordinates=Vec::new();coordinates.try_reserve_exact(polygon.vertices.len())?;
            for &v in &polygon.vertices{
                let point=&model.arena.positions[v];
                let Some(bary)=point.barycentric([&face.points[0],&face.points[1],&face.points[2]],&face.plane,b,c)?else{break;};
                coordinates.push(bary.map(|value|Range::interval(value[0],value[1])));
            }
            if coordinates.len()==polygon.vertices.len(){
                if candidate.is_some(){return Err("E_BINDING: two actual original face surfaces claim one texture patch".into());}
                candidate=Some((face,coordinates));
            }
        }
        let (face,bary)=candidate.ok_or("E_UNIDENTIFIED: actual Boolean surface cannot remain inside one original texture/material triangle")?;
        let original_orientation=RationalVertex::orientation(&face.points[0],&face.points[1],&face.points[2],plane.axis,b,c)?;
        let same=original_orientation==(if polygon.positive==plane.dominant_positive{Ordering::Greater}else{Ordering::Less});
        if !same{
            if source==1&&self.policy.cavity_material.is_some(){return Ok(None);}
            return Err("E_CAPABILITY: reversed cut surface needs an independently authored material rather than silently mirrored original texture".into());
        }
        let uv_orientation=crate::native_geometry::orientation_2d(face.uv,b,c)?;
        if uv_orientation==Ordering::Equal{return Err("E_UV: actual original texture face is degenerate".into());}
        let mut uv=Vec::new();let mut normals=Vec::new();let mut uv_error=0f64;let mut normal_error=0f64;
        for weights in &bary{
            b.charge(96,c)?;
            let original_uv=interpolate(face.uv,*weights);
            let projected_uv=original_uv.map(center_to_f32);
            uv_error=uv_error.max(max_error(original_uv,projected_uv,b,c)?);
            uv.push(projected_uv);
            let ideal=interpolate(face.normal,*weights);
            let initial=ideal.map(center_to_f32);
            let scale=initial[0].hypot(initial[1]).hypot(initial[2]);
            if !scale.is_finite()||scale<=1e-12{return Err("E_UNIDENTIFIED: interpolated actual source surface normal is singular".into());}
            let next=initial.map(|x|f64::from((x/scale)as f32));
            normal_error=normal_error.max(max_error(ideal,next,b,c)?);
            normals.push(next);
        }
        let uniform=hemisphere(&face.normal,&normals,b,c)?;
        let bound=Range::exact(normal_error).mul(Range::exact(2.)).div(Range::exact(uniform));
        if uv_error>self.policy.maximum_uv||!bound.defined||bound.high>self.policy.maximum_normal{
            return Err("E_CONSTRAINT: portable Boolean retessellation exceeds its actual original appearance envelope".into());
        }
        Ok(Some(Attributes{uv,normals,material:face.material,label:face.label.clone(),source,triangle:face.source,
            uv_error,normal_error:bound.high,uv_orientation}))
    }
}
pub(super) struct Attributes{pub uv:Vec<[f64;2]>,pub normals:Vec<Point>,pub material:u64,pub label:String,
    pub source:usize,pub triangle:usize,pub uv_error:f64,pub normal_error:f64,pub uv_orientation:Ordering}
impl Attributes{
    pub(super) fn witness(&self)->Value{
        json!({"sourcePart":self.source,"sourceTriangle":self.triangle,"maximumPortableUvError":self.uv_error,
            "maximumContinuousUnitNormalError":self.normal_error,"kind":"actual-original-same-material-texture-lineage"})
    }
}
fn interpolate<const N:usize>(samples:[[f64;N];3],weights:[Range;3])->[Range;N]{
    std::array::from_fn(|k|(0..3).fold(Range::exact(0.),|value,i|value.add(weights[i].mul(Range::exact(samples[i][k])))))
}
fn center_to_f32(value:Range)->f64{
    if !value.defined{return f64::NAN;}
    f64::from((value.low*0.5+value.high*0.5)as f32)
}
fn max_error<const N:usize>(value:[Range;N],projected:[f64;N],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut squared=Range::exact(0.);
    for (x,p) in value.into_iter().zip(projected){
        if !p.is_finite()||!x.defined{return Err("E_NUMERIC: actual bounded original portable attribute".into());}
        if x.low==p&&x.high==p{continue;}
        let d=x.sub(Range::exact(p));let radius=d.low.abs().max(d.high.abs());
        squared=squared.add(Range::exact(radius).mul(Range::exact(radius)));
    }
    let d=sqrt_range(squared,b,c)?;
    if !d.defined{return Err("E_UNIDENTIFIED: actual retained material interpolation is unbounded".into());}
    Ok(d.high)
}
fn hemisphere(old:&[Point;3],new:&[Point],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut best=0f64;
    for normal in *old{
        b.charge(32,c)?;
        let norm=normal.into_iter().fold(Range::exact(0.),|value,n|value.add(Range::exact(n).mul(Range::exact(n))));
        let denominator=sqrt_range(norm,b,c)?;
        if !denominator.defined||denominator.low<=0.{continue;}
        let mut support=f64::INFINITY;
        for point in old.iter().chain(new){
            let dot=normal.into_iter().zip(point).fold(Range::exact(0.),|sum,(a,z)|sum.add(Range::exact(a).mul(Range::exact(*z))));
            let value=dot.div(denominator);
            if !value.defined{support=f64::NEG_INFINITY;break;}
            support=support.min(value.low);
        }
        best=best.max(support);
    }
    if best<=0.{return Err("E_UNIDENTIFIED: the actual original and retessellated normal field has no common hemisphere".into());}
    Ok(best)
}
