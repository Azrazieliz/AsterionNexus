//! Independently reconstruct actual conventional edge attributes after an
//! exact native split. A report attached by the editor is not a verdict.
use super::{array,count,number,Budget,Result,Value};
use crate::native_geometry::EdgeFraction;
use serde_json::json;
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn values<const N:usize>(row:&Value)->Result<[f64;N]>{
    let row=row.as_array().filter(|v|v.len()==N).ok_or("E_EXPORT: exact reopened split field arity")?;
    let mut out=[0.;N];
    for (slot,value) in out.iter_mut().zip(row){
        *slot=number(value)?;
        if f64::from(*slot as f32)!=*slot{return Err("E_EXPORT: raw decoded split fields must hold actual binary32 values".into());}
    }
    Ok(out)
}
fn compare<const N:usize>(raw:&Value,indices:[usize;3],fraction:EdgeFraction,interpolate:bool,
    extent:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(u64::try_from(N)?*96,c)?;
    let rows=raw.as_array().filter(|v|v.len()==extent).ok_or("E_EXPORT: complete reopened split attribute incidence")?;
    let [a,z,m]=indices;
    let left=values::<N>(&rows[a])?;let right=values::<N>(&rows[z])?;let middle=values::<N>(&rows[m])?;
    if !interpolate{
        if left!=right||left!=middle{return Err("E_EXPORT: reopened split changed its common directional endpoint coefficient".into());}
    }else{
        for k in 0..N{
            if fraction.point([left[k],0.,0.],[right[k],0.,0.],b,c)?!=Some([middle[k],0.,0.]){
                return Err("E_EXPORT: reopened edge attribute is not the exact authored fractional value".into());
            }
        }
    }
    Ok(())
}
fn exact_encoded_field<const N:usize>(source:&Value,decoded:&Value,extent:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let source=source.as_array().filter(|v|v.len()==extent).ok_or("E_BINDING: complete original native split field")?;
    let decoded=decoded.as_array().filter(|v|v.len()==extent).ok_or("E_EXPORT: complete decoded split field")?;
    for (old,actual) in source.iter().zip(decoded){
        b.charge(u64::try_from(N)?*24,c)?;
        let original=old.as_array().filter(|v|v.len()==N).ok_or("E_BINDING: signed exact split field dimension")?;
        let actual=values::<N>(actual)?;
        for i in 0..N{
            if f64::from(number(&original[i])? as f32)!=actual[i]{
                return Err("E_EXPORT: decoded split attribute differs from its pinned original native field".into());
            }
        }
    }
    Ok(())
}

/// Ordinary E03 color readback: accessor contents are independently
/// compared to the exact binary32 encoding of every signed native lane.
pub(super) fn observe_color_catalogue(native:&Value,decoded:&Value,extent:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let lanes=decoded.as_object().ok_or("E_EXPORT: actual decoded COLOR_n catalogue")?;
    if native.is_null()||native.as_array().is_some_and(Vec::is_empty){
        if !lanes.is_empty(){return Err("E_EXPORT: unexpected actual decoded COLOR_n lane".into());}
    }else if native.is_array(){
        if lanes.len()!=1||!lanes.contains_key("0"){return Err("E_EXPORT: original primary vertex color accessor".into());}
        exact_encoded_field::<4>(native,&lanes["0"],extent,b,c)?;
    }else{
        let expected=native.as_object().ok_or("E_BINDING: exact owned COLOR_n lanes")?;
        if lanes.len()!=expected.len(){return Err("E_EXPORT: actual vertex color accessor catalogue changed".into());}
        for (key,field) in expected{
            b.charge(16,c)?;
            let actual=lanes.get(key).ok_or("E_EXPORT: independently decoded vertex color accessor is absent")?;
            exact_encoded_field::<4>(field,actual,extent,b,c)?;
        }
    }
    Ok(lanes.len())
}

/// No recomputed or sign-inverted tangent frame can impersonate a carried
/// original. Compare actual GPU-facing binary32 normal/tangent accessors.
pub(super) fn observe_tangent_basis(native:&Value,decoded:&Value,extent:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let source=&native["tangents"];let actual=&decoded["tangents"];
    if source.is_null()||source.as_array().is_some_and(Vec::is_empty){
        if !actual.is_null()&&!actual.as_array().is_some_and(Vec::is_empty){
            return Err("E_EXPORT: unexpected actual decoded tangent basis".into());
        }
        return Ok(false);
    }
    exact_encoded_field::<3>(&native["normals"],&decoded["normals"],extent,b,c)?;
    exact_encoded_field::<4>(source,actual,extent,b,c)?;
    Ok(true)
}

/// Exact ordinary readback of authored correction coefficients and default
/// controls. This does not claim that every possible resulting pose is safe.
pub(super) fn observe_morph_catalogue(native:&Value,decoded:&Value,extent:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let (targets,weights)=super::uv::authored_morphs(native,b,c)?;
    let actual=array(&decoded["morphTargets"])?;
    if actual.len()!=targets.len(){return Err("E_EXPORT: exact independently decoded morph target count".into());}
    if targets.is_empty(){
        if !decoded["morphWeights"].is_null()&&!array(&decoded["morphWeights"])?.is_empty(){
            return Err("E_EXPORT: unexpected actual decoded morph weights".into());
        }
        return Ok(0);
    }
    let defaults=array(&decoded["morphWeights"])?;
    if defaults.len()!=targets.len(){return Err("E_EXPORT: complete independently decoded morph defaults".into());}
    if targets.iter().any(|target|!target["normals"].is_null()){
        exact_encoded_field::<3>(&native["normals"],&decoded["normals"],extent,b,c)?;
    }
    for (i,(a,z)) in targets.iter().zip(actual).enumerate(){
        b.charge(64,c)?;
        let default=weights.get(i).map(number).transpose()?.unwrap_or(0.);
        if f64::from(default as f32)!=number(&defaults[i])?{return Err("E_EXPORT: changed decoded native morph default".into());}
        for field in ["positions","normals","tangents"]{
            if a[field].is_null(){
                if !z[field].is_null(){return Err("E_EXPORT: introduced an unauthorized decoded morph field".into());}
            }else{exact_encoded_field::<3>(&a[field],&z[field],extent,b,c)?;}
        }
    }
    Ok(targets.len())
}

pub(super) fn observe(component:&Value,decoded:&Value,joints:&[Vec<usize>],weights:&[Vec<f64>],
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(history)=component.get("surfaceEdgeSubdivisions").filter(|v|!v.is_null())else{return Ok(Value::Null)};
    let history=array(history)?;
    let positions=array(&decoded["vertices"])?;
    let extent=positions.len();
    let topology=array(&component["topologyVertices"])?;
    let uv_ids=array(&component["uvVertices"])?;
    if topology.len()!=extent||uv_ids.len()!=extent||history.len()>extent||joints.len()!=weights.len()||
        !joints.is_empty()&&joints.len()!=extent{
        return Err("E_EXPORT: independent actual fractional surface authority extent".into());
    }
    let tex=decoded["texcoords"].as_object().ok_or("E_EXPORT: actual conventional UV catalogue")?;
    let colors=decoded["colors"].as_object().ok_or("E_EXPORT: actual conventional color catalogue")?;
    let planned_uv=component["texcoords"].as_object().or_else(||component["uvSets"].as_object());
    let planned_colors=component["colors"].as_object();
    let expected_uv=planned_uv.map_or(1,|uv|uv.len()+(!uv.contains_key("0")) as usize);
    let expected_colors=planned_colors.map_or(component["colors"].is_array() as usize,|sets|sets.len());
    if !tex.contains_key("0")||tex.len()!=expected_uv||colors.len()!=expected_colors||
        planned_uv.is_some_and(|sets|sets.keys().any(|name|!tex.contains_key(name)))||
        planned_colors.is_some_and(|sets|sets.keys().any(|name|!colors.contains_key(name)))||
        component["colors"].is_array()&&!colors.contains_key("0")||
        (component["tangents"].is_null()!=decoded["tangents"].is_null()){
        return Err("E_EXPORT: actual decoded fractional edge attribute catalogue changed".into());
    }
    if let Some(sets)=planned_uv{
        for (name,source) in sets{exact_encoded_field::<2>(source,&tex[name],extent,b,c)?;}
    }
    if let Some(sets)=planned_colors{
        for (name,source) in sets{exact_encoded_field::<4>(source,&colors[name],extent,b,c)?;}
    }else if component["colors"].is_array(){
        exact_encoded_field::<4>(&component["colors"],&colors["0"],extent,b,c)?;
    }
    let mut inserted=BTreeSet::new();let mut total=0usize;
    for row in history{
        b.charge(128,c)?;
        let edge=array(&row["priorTopologyEdge"])?;
        let alias=array(&row["actualRenderAliases"])?;
        if row["schema"]!="asterion.exact-surface-edge-subdivision/1"||edge.len()!=2||!(1..=2).contains(&alias.len()){
            return Err("E_BINDING: actual exact edge attribute subdivision history".into());
        }
        let endpoints=[count(&edge[0])?,count(&edge[1])?];
        if endpoints[0]>=endpoints[1]{return Err("E_BINDING: canonical original edge direction for exact attribute observation".into());}
        let target=count(&row["insertedTopologyVertex"])?;
        let fraction=EdgeFraction::read(&row["edgeFraction"])?;
        for record in alias{
            b.charge(96,c)?;
            let a=array(&record["previousRenderEdge"])?;
            if a.len()!=2{return Err("E_BINDING: two actual retained render endpoints for the split".into());}
            let [left,right,mid]=[count(&a[0])?,count(&a[1])?,count(&record["renderVertex"])?];
            if left>=mid||right>=mid||mid>=extent||[count(&topology[left])?,count(&topology[right])?]!=endpoints
                ||count(&topology[mid])?!=target||count(&record["topologyVertex"])?!=target||uv_ids[mid]!=record["uvVertex"]||
                inserted.contains(&mid){
                return Err("E_EXPORT: actual decoded fractional edge endpoints, seam alias or new vertex was substituted".into());
            }
            b.reserve(96)?;inserted.insert(mid);
            let domain=[left,right,mid];
            compare::<3>(&decoded["vertices"],domain,fraction,true,extent,b,c)?;
            compare::<3>(&decoded["normals"],domain,fraction,false,extent,b,c)?;
            if !decoded["tangents"].is_null(){compare::<4>(&decoded["tangents"],domain,fraction,false,extent,b,c)?;}
            for uv in tex.values(){compare::<2>(uv,domain,fraction,true,extent,b,c)?;}
            for color in colors.values(){compare::<4>(color,domain,fraction,true,extent,b,c)?;}
            if !joints.is_empty()&&(joints[left]!=joints[mid]||joints[right]!=joints[mid]
                ||weights[left]!=weights[mid]||weights[right]!=weights[mid]){
                return Err("E_EXPORT: reopened exact split changed normalized effective skin support".into());
            }
            total+=1;
        }
    }
    b.reserve(1024)?;
    Ok(json!({"schema":"asterion.reopened-fractional-edge-attribute-observation/1","actualSubdivisions":history.len(),
        "actualRenderAliases":total,"decodedUvSets":tex.len(),"decodedColorSets":colors.len(),
        "completeDecodedEffectiveSkinCompared":!joints.is_empty(),"nativePositionMorphsCheckedSeparately":true}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_decoded_nonprimary_uv_and_color_must_keep_the_same_fraction_on_the_edge(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut component=json!({"topologyVertices":[1,2,4],"uvVertices":[0,1,2],"texcoords":{"1":[]},"colors":{
            "0":[]},"surfaceEdgeSubdivisions":[{"schema":"asterion.exact-surface-edge-subdivision/1","priorTopologyEdge":[1,2],
            "insertedTopologyVertex":4,"edgeFraction":{"numerator":1,"denominator":4},
            "actualRenderAliases":[{"previousRenderEdge":[0,1],"renderVertex":2,"topologyVertex":4,"uvVertex":2}]}]});
        let mut actual=json!({"vertices":[[0.,0.,0.],[4.,0.,0.],[1.,0.,0.]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "texcoords":{"0":[[0.,0.],[1.,0.],[0.25,0.]],"1":[[4.,1.],[8.,4.],[5.,1.75]]},
            "colors":{"0":[[0.,0.,0.,1.],[1.,1.,0.,1.],[0.25,0.25,0.,1.]]}});
        component["texcoords"]["1"]=actual["texcoords"]["1"].clone();
        component["colors"]=actual["colors"].clone();
        assert_eq!(observe(&component,&actual,&[],&[],&mut b,&c).unwrap()["actualRenderAliases"],1);
        actual["texcoords"]["1"][2][0]=json!(6.);
        assert!(observe(&component,&actual,&[],&[],&mut b,&c).is_err());
        // The editor and encoder can agree on the same wrong value, but the
        // independent endpoint comparison must still veto that artifact.
        component["texcoords"]["1"][2][0]=json!(6.);
        assert!(observe(&component,&actual,&[],&[],&mut b,&c).unwrap_err().to_string().contains("authored fractional value"));
        actual["texcoords"]["1"][2][0]=json!(5.);
        component["texcoords"]["1"][2][0]=json!(5.);
        actual["colors"]["0"][2][1]=json!(0.5);
        assert!(observe(&component,&actual,&[],&[],&mut b,&c).is_err());
    }
}
