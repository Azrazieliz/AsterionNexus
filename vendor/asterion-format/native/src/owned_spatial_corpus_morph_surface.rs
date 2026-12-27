//! Original editable morph coefficients, separate from posed geometry.
//! Every coefficient is copied from the same selected original accessor
//! ordinal as the native base surface. Source node default controls take
//! precedence over mesh defaults; absent glTF defaults are exactly zero.
use super::*;
#[derive(Clone,Copy)]pub(crate) struct Extent{pub targets:usize,pub fields:usize,pub tangent:bool}
fn actual_weight(v:&Value)->Result<f64>{let x=n(v)?;if x.abs()>f64::from(f32::MAX){return Err("E_RANGE: actual original morph control".into());}Ok(x)}
pub(crate) fn extent(part:&Value,node:&Value)->Option<Extent>{
    let vertices=part["vertices"].as_array()?.len();
    let targets=part["morphTargets"].as_array()?;
    if targets.len()>256{return None;} // actual existing native GLB morph exporter extent
    if targets.is_empty(){return (node["weights"].is_null()&&part["morphWeights"].is_null()).then_some(Extent{targets:0,fields:0,tangent:false});}
    for key in [&node["weights"],&part["morphWeights"]]{if !key.is_null()&&key.as_array().is_none_or(|v|v.len()!=targets.len()){return None;}}
    let mut field_count=0usize;let mut tangent=false;
    for row in targets{
        let fields=row.as_object()?;
        if fields.keys().any(|k|!matches!(k.as_str(),"positions"|"normals"|"tangents")){return None;}
        let mut any=false;
        for (key,base)in [("positions","vertices"),("normals","normals"),("tangents","tangents")]{
            if row[key].is_null(){continue;}
            if row[key].as_array().is_none_or(|a|a.len()!=vertices)||part[base].as_array().is_none_or(|a|a.len()!=vertices){return None;}
            field_count=field_count.checked_add(1)?;any=true;tangent|=key=="tangents";
        }
        if !any{return None;}
    }
    Some(Extent{targets:targets.len(),fields:field_count,tangent})
}
/// Existing native lexicon has a signed finite token extent. Use actual
/// source coefficient incidence to choose complete face windows; never
/// truncate or silently replace a morph target. Exact serialization is
/// still measured by the actual sequence teacher.
pub(crate) fn face_span(extent:Extent,tokens:usize,prior:usize)->Option<usize>{
    if extent.targets==0{return Some(prior);}
    let catalogue=extent.targets.checked_mul(128)?.checked_add(1024)?;
    let per_face=900usize.checked_add(extent.fields.checked_mul(3*3*32+32)?)?
        .checked_add(if extent.tangent{3*4*32+32}else{0})?;
    let available=tokens.saturating_sub(catalogue);
    // Even a conservative estimate below one face is not proof of an
    // actual serialized overflow: try one complete face and measure.
    Some((available/per_face).max(1).min(prior))
}
fn row<const N:usize>(source:&Value)->Result<Value>{
    let values=rows(source)?;if values.len()!=N{return Err("E_SHAPE: actual original morph accessor row".into());}
    for v in values{actual_weight(v)?;}Ok(source.clone())
}
pub(super) fn prepare(decoded:&Value,patch:&Value,target:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let node_index=index(&patch["source"]["node"])?;let node=&decoded["nodes"][node_index];
    let primitive=index(&patch["source"]["primitive"])?;let mesh=index(&node["mesh"])?;
    let part=rows(&decoded["parts"])?.iter().find(|p|p["mesh"].as_u64()==Some(mesh as u64)&&p["primitive"].as_u64()==Some(primitive as u64))
        .ok_or("E_BINDING: same original morph primitive")?;
    let actual=extent(part,node).ok_or("E_EVIDENCE: original editable morph catalogue incomplete")?;
    if actual.targets==0{return Ok(None);}
    if patch["source"]["frame"]!="original-accessor"{return Err("E_BINDING: original morph needs its exact undeformed accessor frame".into());}
    let ordinals=rows(&patch["source"]["originalVertexOrdinals"])?;
    let bytes=(ordinals.len()as u64).checked_mul((actual.fields as u64).checked_mul(256).ok_or("E_LIMIT: actual morph coefficient fields")?)
        .and_then(|n|n.checked_add((actual.targets as u64).checked_mul(1024)?)).ok_or("E_LIMIT: actual morph surface target residency")?;
    b.reserve(bytes)?;
    let mut targets=Vec::new();targets.try_reserve_exact(actual.targets)?;
    for original in rows(&part["morphTargets"])?{
        let mut fields=serde_json::Map::new();
        for key in ["positions","normals","tangents"]{
            if original[key].is_null(){continue;}
            let values=rows(&original[key])?;
            let selected=ordinals.iter().map(|ordinal|->Result<Value>{
                b.charge(24,c)?;row::<3>(values.get(index(ordinal)?).ok_or("E_BINDING: selected original morph vertex")?)
            }).collect::<Result<Vec<_>>>()?;
            fields.insert(key.into(),json!(selected));
        }
        targets.push(Value::Object(fields));
    }
    let (weights,authority)=if !node["weights"].is_null(){(rows(&node["weights"])?.clone(),"original-node-defaults")}
        else if !part["morphWeights"].is_null(){(rows(&part["morphWeights"])?.clone(),"original-mesh-defaults")}
        else{(vec![json!(0.);actual.targets],"glTF-implicit-zero-defaults")};
    if weights.len()!=actual.targets{return Err("E_EVIDENCE: original morph default control incidence".into());}
    for w in &weights{actual_weight(w)?;}
    if actual.tangent{
        b.reserve((ordinals.len()as u64).checked_mul(256).ok_or("E_LIMIT: actual morph base tangent lane")?)?;
        let available=rows(&part["tangents"])?;
        let selected=ordinals.iter().map(|ordinal|->Result<Value>{
            b.charge(24,c)?;let value=row::<4>(available.get(index(ordinal)?).ok_or("E_BINDING: selected original morph base tangent")?)?;
            if !matches!(value[3].as_f64(),Some(1.)|Some(-1.)){return Err("E_EVIDENCE: original morph tangent handedness".into());}
            Ok(value)
        }).collect::<Result<Vec<_>>>()?;
        target["components"][0]["tangents"]=json!(selected);
    }
    target["components"][0]["morphTargets"]=json!(targets);
    target["components"][0]["morphWeights"]=json!(weights);
    Ok(Some(json!({"schema":"asterion.e03-original-morph-basis/1","originalNode":node_index,"originalPrimitive":primitive,
        "actualTargetCount":actual.targets,"actualCoefficientFields":actual.fields,"defaultWeightAuthority":authority,
        "originalVertexOrdinals":ordinals,"sourceFrame":"undeformed-original-accessor","completeTargetRoster":true,
        "baseTangentsObserved":actual.tangent,"posedSurfaceClaimed":false,"unobservedTargetNamesInvented":false})))
}
