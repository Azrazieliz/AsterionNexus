//! Independent observation of renderer inputs after the pose has actually
//! been evaluated. This checks sampled normal fields and exact 32-bit
//! attribute correspondence; it does not equate lighting or raster pixels.
use super::{transformed_normal,Asset,IDENTITY};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn compare<const N:usize>(expected:&Value,actual:&[[f32;N]],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let rows=expected.as_array().filter(|v|v.len()==actual.len()).ok_or("E_BINDING: exact source/evaluated surface attribute incidence")?;
    for (row,observed) in rows.iter().zip(actual){
        b.charge(u64::try_from(N)?.checked_add(8).ok_or("E_LIMIT: actual surface attribute work")?,c)?;
        let row=row.as_array().filter(|v|v.len()==N).ok_or("E_BINDING: complete source/evaluated surface attribute vector")?;
        for (source,actual) in row.iter().zip(observed){
            let expected=source.as_f64().filter(|v|v.is_finite()&&v.abs()<=f64::from(f32::MAX)).ok_or("E_BINDING: finite source surface attribute")? as f32;
            if actual.to_bits()!=expected.to_bits(){return Err("E_BINDING: posed renderer replaced an unchanged surface attribute".into());}
        }
    }
    Ok(())
}
fn geometric_shading(points:&[[f32;3]],faces:&[[u32;3]],normals:&[[f32;3]],b:&mut Budget,c:&AtomicBool)->Result<(usize,f64)>{
    if points.len()!=normals.len(){return Err("E_BINDING: evaluated normal and position incidence differ".into());}
    let bytes=u64::try_from(points.len())?.checked_mul(48).ok_or("E_LIMIT: independently observed native normal workspace")?;
    b.reserve(bytes)?;
    let result=(||->Result<(usize,f64)>{
        let mut sum=Vec::new();sum.try_reserve_exact(points.len())?;sum.resize(points.len(),[0f64;3]);
        for face in faces{
            b.charge(96,c)?;
            let index=face.map(|v|v as usize);
            let p=|i:usize|points.get(i).map(|p|p.map(f64::from)).ok_or("E_BINDING: evaluated oriented surface incidence");
            let a=p(index[0])?;let d=p(index[1])?;let z=p(index[2])?;
            let a0=std::array::from_fn::<_,3,_>(|k|d[k]-a[k]);let a1=std::array::from_fn::<_,3,_>(|k|z[k]-a[k]);
            let cross=std::array::from_fn::<_,3,_>(|k|a0[(k+1)%3]*a1[(k+2)%3]-a0[(k+2)%3]*a1[(k+1)%3]);
            for id in index{for (k,value) in cross.into_iter().enumerate(){sum[id][k]+=value;}}
        }
        let mut count=0usize;let mut worst=0f64;
        for (value,actual) in sum.into_iter().zip(normals){
            b.charge(32,c)?;
            let norm=value[0].hypot(value[1]).hypot(value[2]);
            if !norm.is_finite()||norm<=0.{continue;}
            let delta=std::array::from_fn::<_,3,_>(|i|value[i]/norm-f64::from(actual[i]));
            let error=delta[0].hypot(delta[1]).hypot(delta[2]);
            if !error.is_finite(){return Err("E_BINDING: nonfinite actual normal chord discrepancy".into());}
            worst=worst.max(error);count+=1;
        }
        Ok((count,worst))
    })();
    b.release(bytes);result
}

pub(super) fn observe(native:&Value,evaluated:&Asset,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let parts=native["parts"].as_array().or_else(||native["components"].as_array()).ok_or("E_BINDING: complete native source component universe")?;
    let bindings=native["timeline"]["coordinatePath"]["bindings"].as_array().ok_or("E_BINDING: actual bound native coordinates")?;
    b.reserve(u64::try_from(bindings.len())?.checked_mul(96).ok_or("E_LIMIT: native rendered shading binding scope")?)?;
    let mut driven=BTreeSet::new();
    for row in bindings{
        b.charge(1,c)?;
        if row["kind"]=="component"{
            driven.insert(row["id"].as_str().ok_or("E_BINDING: actual driven surface identifier")?);
        }
    }
    if let Some(expression)=native["timeline"]["coordinateProofBinding"]["expressionPoseComponents"].as_array(){
        b.reserve(u64::try_from(expression.len())?.checked_mul(96).ok_or("E_LIMIT: original expression normal observer roster")?)?;
        for id in expression{
            b.charge(16,c)?;
            driven.insert(id.as_str().ok_or("E_BINDING: original expression normal observation component identity")?);
        }
    }
    let limit=if policy["maximumSampledNormalChordError"].is_null(){None}else{
        Some(policy["maximumSampledNormalChordError"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=2.)
            .ok_or("E_TYPE: actual sampled geometry normal chord tolerance")?)
    };
    let mut normal_vertices=0usize;let mut unresolved=0usize;let mut worst=0f64;
    let mut uv_rows=0usize;let mut color_rows=0usize;let mut other_normal_components=0usize;
    for instance in &evaluated.instances{
        b.charge(32,c)?;
        let source=parts.get(instance.mesh).ok_or("E_BINDING: actual evaluated shading component ownership")?;
        let source_id=source["id"].as_str().ok_or("E_BINDING: exact native shading component identity")?;
        let mesh=&instance.geometry;
        let mut sets=BTreeMap::new();let temporary=b.live_bytes;
        if let Some(fields)=source["uvSets"].as_object().or_else(||source["texcoords"].as_object()){
            for (key,row) in fields{b.reserve(96)?;b.charge(8,c)?;sets.insert(key.parse::<u32>()?,row);}
        }
        if let Some(alias)=source.get("uvs").or_else(||source.get("uv")).filter(|v|!v.is_null()){
            b.reserve(96)?;sets.entry(0).or_insert(alias);
        }
        if sets.len()!=mesh.uvs.len(){return Err("E_BINDING: posed renderer added or dropped a native UV field".into());}
        for (key,values) in sets{
            let actual=mesh.uvs.get(&key).ok_or("E_BINDING: missing evaluated UV field")?;
            compare(values,actual,b,c)?;
            uv_rows=uv_rows.checked_add(actual.len()).ok_or("E_LIMIT: actual evaluated UV rows")?;
        }
        b.live_bytes=temporary;
        let expected=if source["colors"].is_object(){source["colors"].get("0")}else{source.get("colors").filter(|v|!v.is_null())};
        match (expected,&mesh.colors){
            (Some(source),Some(actual))=>{compare(source,actual,b,c)?;color_rows=color_rows.checked_add(actual.len()).ok_or("E_LIMIT: actual evaluated color rows")?;}
            (None,None)=>{},
            _=>return Err("E_BINDING: posed renderer added or dropped consumed native vertex color".into()),
        }
        if !driven.contains(source_id){other_normal_components+=1;continue;}
        if instance.world!=IDENTITY{return Err("E_BINDING: final mechanical shading remained under a second component transform".into());}
        if let Some(normals)=&mesh.normals{
            let scratch=u64::try_from(normals.len())?.checked_mul(16).ok_or("E_LIMIT: evaluated shading normal scratch")?;
            b.reserve(scratch)?;
            let (count,error)={
                let mut world=Vec::new();world.try_reserve_exact(normals.len())?;
                for value in normals{b.charge(24,c)?;world.push(transformed_normal(instance.normal,*value));}
                geometric_shading(&mesh.positions,&mesh.triangles,&world,b,c)?
            };
            b.release(scratch);
            normal_vertices=normal_vertices.checked_add(count).ok_or("E_LIMIT: actual sampled geometric normal rows")?;
            unresolved=unresolved.checked_add(normals.len()-count).ok_or("E_LIMIT: actual unresolved normal rows")?;
            worst=worst.max(error);
        }else{unresolved=unresolved.checked_add(mesh.positions.len()).ok_or("E_LIMIT: unresolved actual native vertex normals")?;}
    }
    if limit.is_some_and(|tolerance|unresolved>0||worst>tolerance){
        return Err("E_BINDING: actual sampled final-world normals exceed the declared geometric shading agreement".into());
    }
    b.reserve(4096)?;
    Ok(json!({"state":if normal_vertices==0{"no-final-world-sampled-normals"}else if unresolved>0{"partially-observed"}else{"observed"},
        "positionsAlreadyCollisionBound":true,"sampledNormalVertices":normal_vertices,"unresolvedNormalVertices":unresolved,
        "componentsWithoutFinalWorldNormalRule":other_normal_components,
        "maximumObservedNormalChordDeviation":(normal_vertices>0).then_some(worst),"declaredMaximumSampledNormalChordError":limit,
        "exactPosedVertexUvRows":uv_rows,"exactPosedVertexColorRows":color_rows,
        "continuousWorldNormalProof":false,"pixelShadingOrLightingEquivalence":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_world_shading_observer_separates_opposed_normals_from_the_same_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let points=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let good=geometric_shading(&points,&[[0,1,2]],&[[0.,0.,1.];3],&mut b,&c).unwrap();
        let bad=geometric_shading(&points,&[[0,1,2]],&[[0.,0.,-1.];3],&mut b,&c).unwrap();
        assert_eq!(good,(3,0.));assert_eq!(bad,(3,2.));
    }
}
