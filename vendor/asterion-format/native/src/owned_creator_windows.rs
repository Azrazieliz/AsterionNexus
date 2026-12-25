//! E09's learned row-separable sequence graphs have sinusoidal position
//! coordinates, not learned position tables. Relocate a complete context and
//! causal token window without changing, truncating, or initializing weights.
//! This is an invocation-local architectural capability, not learned quality.
use crate::{owned_inference::{self,Budget},Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

fn dims(v:&Value)->Result<Vec<usize>>{owned_inference::integers(v)}
fn put_shape(v:&mut Value,shape:&[usize]){*v=json!(shape);}

/// Recompute every typed edge from the original proven operations. Only the
/// concrete sequence axes may change; any unsupported shape fails explicitly.
pub(crate) fn resize(graph:&Value,changes:&BTreeMap<String,Vec<usize>>,token:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let bytes=crate::native_program::value_bytes(graph,b.max_bytes,0)?;
    b.reserve(bytes.checked_mul(4).ok_or("E_LIMIT: resized sequence graph")?)?;
    b.charge(bytes.div_ceil(8)+1,c)?;
    let mut result=graph.clone();
    let mut old=BTreeMap::<String,Vec<usize>>::new();
    let mut next=BTreeMap::<String,Vec<usize>>::new();
    for(name,descriptor)in graph["inputs"].as_object().ok_or("E_MODEL: sequence inputs")?{
        let shape=dims(&descriptor["shape"])?;
        let replacement=changes.get(name).unwrap_or(&shape);
        if shape.len()!=replacement.len()||shape.first()!=Some(&1)||replacement.first()!=Some(&1)||
            shape.iter().zip(replacement).enumerate().any(|(axis,(a,z))|a!=z&&
                !(axis==1&&(shape.len()==2||shape.len()==3)||axis==3&&shape.len()==4&&shape[..3]==[1,1,1])){
            return Err("E_MODEL: only a complete sequence axis can be relocated".into());
        }
        old.insert(name.clone(),shape.clone());next.insert(name.clone(),replacement.clone());
        put_shape(&mut result["inputs"][name]["shape"],replacement);
    }
    if changes.keys().any(|name|!old.contains_key(name)){return Err("E_MODEL: unknown Creator input axis".into());}
    for(name,desc)in graph["parameters"].as_object().ok_or("E_MODEL: Creator weights")?{
        let shape=dims(&desc["shape"])?;
        if old.insert(name.clone(),shape.clone()).is_some(){return Err("E_MODEL: duplicate sequence edge".into());}
        next.insert(name.clone(),shape);
    }
    let from=*old.get(token).and_then(|v|v.get(1)).ok_or("E_MODEL: sequence token width")?;
    let to=*next.get(token).and_then(|v|v.get(1)).ok_or("E_MODEL: sequence token width")?;
    if from==0||to==0{return Err("E_MODEL: empty sequence".into());}
    let rows=result["nodes"].as_array_mut().ok_or("E_MODEL: Creator typed operations")?;
    let mut previous_embedding:Option<(Vec<usize>,Vec<usize>)>=None;
    for row in rows{
        b.charge(1,c)?;
        let id=row["id"].as_str().ok_or("E_MODEL: operation identity")?.to_owned();
        let op=row["op"].as_str().ok_or("E_MODEL: operation name")?.to_owned();
        if !matches!(op.as_str(),"embedding"|"position_grid"|"add"|"not_equal"|"reshape"|"rms_norm"|"linear"|"attention"|"silu"|"mul"){
            return Err("E_MODEL: non-row-separable Creator sequence graph".into());
        }
        let edges=row["inputs"].as_array().ok_or("E_MODEL: sequence operands")?.iter()
            .map(|v|v.as_str().ok_or("E_MODEL: sequence operand")).collect::<std::result::Result<Vec<_>,_>>()?;
        let original=edges.iter().map(|name|old.get(*name).map(Vec::as_slice).ok_or("E_MODEL: original typed edge"))
            .collect::<std::result::Result<Vec<_>,_>>()?;
        let resized=edges.iter().map(|name|next.get(*name).map(Vec::as_slice).ok_or("E_MODEL: relocated typed edge"))
            .collect::<std::result::Result<Vec<_>,_>>()?;
        let shape=dims(&row["shape"])?;
        let original_shape=owned_inference::primitive_shape_only(&op,&original,&row["attrs"])?;
        if original_shape!=shape{return Err("E_INTEGRITY: original Creator graph shape".into());}
        let mut attrs=row["attrs"].clone();
        if op=="position_grid"{
            // The joined training graph contains TWO position grids, one
            // for the structured context and one for the answer prefix.
            // Their preceding embedding identifies the actual sequence
            // even when both original extents happen to be equal.
            let (origin,replacement)=previous_embedding.as_ref()
                .filter(|(old,_)|*old==shape)
                .map(|(old,new)|(old[1],new[1]))
                .unwrap_or((from,to));
            if attrs["spatial"]!=json!([origin])||shape.len()!=3||shape[..2]!=[1,origin]{
                return Err("E_MODEL: not a sinusoidal sequence position grid".into());
            }
            attrs["spatial"]=json!([replacement]);attrs["shape"]=json!([1,replacement,shape[2]]);
        }else if op=="reshape"&&original!=resized{
            if original.len()!=1||original[0].len()!=2||resized[0].len()!=2||
                original[0][0]!=1||resized[0][0]!=1||shape.iter().filter(|n|**n!=1).count()!=1||
                !shape.contains(&original[0][1]){
                return Err("E_MODEL: unknown Creator mask reshape".into());
            }
            let mut relocated=shape.clone();
            let axis=relocated.iter().position(|v|*v==original[0][1]).ok_or("E_MODEL: sequence mask axis")?;
            relocated[axis]=resized[0][1];attrs["shape"]=json!(relocated);
        }
        let new_shape=owned_inference::primitive_shape_only(&op,&resized,&attrs)?;
        previous_embedding=if op=="embedding" {Some((shape.clone(),new_shape.clone()))} else {None};
        if old.insert(id.clone(),shape).is_some()||next.insert(id,new_shape.clone()).is_some(){
            return Err("E_MODEL: duplicate typed Creator node".into());
        }
        row["attrs"]=attrs;row["shape"]=json!(new_shape);
    }
    // Output bindings and every authenticated parameter descriptor remain
    // byte-identical. Nothing has been learned or qualified by this change.
    Ok(result)
}

/// Only E09's two-input native-construction teaching graph has these
/// exact ports and a single token loss. The authenticated pair projection
/// has already established the full context and shifted answer. Reflow
/// ephemeral activations without changing any parameter or Adam identity.
pub(crate) fn training_graph(graph:&Value,stage:&Value,sample:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if stage["graph"]!="native-construction" || graph["inputs"].as_object().is_none_or(|o|
        o.len()!=2||!o.contains_key("brief_tokens")||!o.contains_key("tokens")) {return Ok(None);}
    let mut extents=BTreeMap::new();
    for(name,target)in [("brief_tokens","brief_tokens"),("tokens","tokens")] {
        let shape=dims(&sample["fields"][target]["shape"])?;
        if shape.len()!=2||shape[0]!=1||shape[1]<2{return Err("E_MODEL: complete Creator training sequence extent".into());}
        if dims(&graph["inputs"][name]["shape"])?!=shape {extents.insert(name.to_owned(),shape);}
    }
    if sample["fields"]["targets"]["shape"]!=sample["fields"]["tokens"]["shape"]{
        return Err("E_EVIDENCE: exact shifted Creator target extent".into());
    }
    if extents.is_empty(){return Ok(None);}
    Ok(Some(resize(graph,&extents,"tokens",b,c)?))
}

/// Compute a search allocation from the actual remaining native work and
/// memory rather than the tiny training token count. The optimizer's
/// acquired context and decoder widths are retained; all normal budget
/// accounting still applies inside every inference/grammar step.
pub(super) fn search_capacity(graph:&Value,token:&str,context:usize,base:usize,beam:usize,b:&Budget)->Result<usize>{
    let rows=graph["nodes"].as_array().ok_or("E_MODEL: Creator decoder")?;
    let logits=graph["outputs"].as_object().and_then(|v|v.values().next()).and_then(Value::as_str)
        .ok_or("E_MODEL: Creator decoder output")?;
    let vocab=rows.iter().find(|r|r["id"]==logits).and_then(|r|r["shape"][2].as_u64()).ok_or("E_MODEL: Creator vocabulary")?;
    let width=rows.iter().filter(|r|r["op"]=="attention").filter_map(|r|r["shape"][2].as_u64()).max().ok_or("E_MODEL: Creator attention width")?;
    let levels=rows.iter().filter(|r|r["op"]=="attention"&&r["attrs"]["causal"]==true).count() as u64;
    let beam=u64::try_from(beam)?;
    let work=b.max_work.saturating_sub(b.work);
    let per_row=(vocab.saturating_mul(64).saturating_add((context as u64).saturating_mul(width).saturating_mul(8))
        .saturating_add((rows.len() as u64).saturating_mul(width).saturating_mul(8))).saturating_mul(beam).max(1);
    let quadratic=width.saturating_mul(levels.max(1)).saturating_mul(beam).saturating_mul(8).max(1);
    let memory_per_token=(width.saturating_mul(levels.max(1)).saturating_mul(8).saturating_mul(beam.saturating_mul(2).saturating_add(1)))
        .saturating_add(vocab.saturating_mul(4)).saturating_add(128).max(1);
    let memory=b.max_bytes.saturating_sub(b.live_bytes)/4;
    let room=(work/per_row).min((work/quadratic).isqrt()).min(memory/memory_per_token);
    let capacity=usize::try_from(room).unwrap_or(usize::MAX).max(base);
    // The complete typed token tensor still has an exact integer extent.
    if dims(&graph["inputs"][token]["shape"])?!=[1,base]{return Err("E_MODEL: Creator original search window".into());}
    Ok(capacity)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn graph()->Value{
        json!({"inputs":{"tokens":{"shape":[1,3]},"native":{"shape":[1,2,4]},"native_mask":{"shape":[1,1,1,2]}},
            "parameters":{"embedding":{"shape":[9,4]},"output":{"shape":[9,4]}},
            "nodes":[
                {"id":"e","op":"embedding","inputs":["tokens","embedding"],"shape":[1,3,4],"attrs":{}},
                {"id":"p","op":"position_grid","inputs":[],"shape":[1,3,4],"attrs":{"shape":[1,3,4],"spatial":[3]}},
                {"id":"sum","op":"add","inputs":["e","p"],"shape":[1,3,4],"attrs":{}},
                {"id":"cross","op":"attention","inputs":["sum","native","native","native_mask"],"shape":[1,3,4],"attrs":{"heads":1,"causal":false}},
                {"id":"logits","op":"linear","inputs":["cross","output"],"shape":[1,3,9],"attrs":{}}
            ],"outputs":{"logits":"logits"}})
    }
    #[test]fn extends_native_context_and_token_axes_without_changing_weights()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let source=graph();
        let changed=resize(&source,&BTreeMap::from([("tokens".into(),vec![1,7]),("native".into(),vec![1,5,4]),
            ("native_mask".into(),vec![1,1,1,5])]),"tokens",&mut b,&cancel)?;
        assert_eq!(source["parameters"],changed["parameters"]);
        assert_eq!(source["outputs"],changed["outputs"]);
        assert_eq!(changed["nodes"][1]["attrs"]["spatial"],json!([7]));
        assert_eq!(changed["nodes"][3]["shape"],json!([1,7,4]));
        assert_eq!(changed["nodes"][4]["shape"],json!([1,7,9]));
        assert_eq!(source["inputs"]["native"]["shape"],json!([1,2,4]));
        Ok(())
    }
    #[test]fn rejects_unproved_operations_and_changed_feature_width(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let source=graph();
        assert!(resize(&source,&BTreeMap::from([("native".into(),vec![1,5,8])]),"tokens",&mut b,&cancel).is_err());
        let mut bad=source;
        bad["nodes"][2]["op"]=json!("transpose");
        assert!(resize(&bad,&BTreeMap::from([("tokens".into(),vec![1,7])]),"tokens",&mut b,&cancel).is_err());
    }
    #[test]fn adapts_mask_reshape_from_exact_complete_tokens()->Result<()>{
        let source=json!({"inputs":{"tokens":{"shape":[1,3]}},"parameters":{},"nodes":[
            {"id":"observed","op":"not_equal","inputs":["tokens"],"shape":[1,3],"attrs":{"scalar":0}},
            {"id":"mask","op":"reshape","inputs":["observed"],"shape":[1,1,1,3],"attrs":{"shape":[1,1,1,3]}}],
            "outputs":{"mask":"mask"}});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let new=resize(&source,&BTreeMap::from([("tokens".into(),vec![1,9])]),"tokens",&mut b,&cancel)?;
        assert_eq!(new["nodes"][1]["attrs"]["shape"],json!([1,1,1,9]));
        Ok(())
    }
}

#[cfg(test)]
mod joined_training_tests{
    use super::*;
    #[test]fn equal_old_axes_are_relocated_by_their_own_embedding()->Result<()>{
        let d=json!({"shape":[1,3]});let g=json!({"inputs":{"tokens":d,"brief_tokens":d},
            "parameters":{"intent":{"shape":[16,4]},"decoder":{"shape":[16,4]},"output":{"shape":[16,4]}},
            "nodes":[
                {"id":"e","op":"embedding","inputs":["brief_tokens","intent"],"shape":[1,3,4],"attrs":{}},
                {"id":"p","op":"position_grid","inputs":[],"shape":[1,3,4],"attrs":{"shape":[1,3,4],"spatial":[3]}},
                {"id":"c","op":"add","inputs":["e","p"],"shape":[1,3,4],"attrs":{}},
                {"id":"q","op":"embedding","inputs":["tokens","decoder"],"shape":[1,3,4],"attrs":{}},
                {"id":"t","op":"position_grid","inputs":[],"shape":[1,3,4],"attrs":{"shape":[1,3,4],"spatial":[3]}},
                {"id":"s","op":"add","inputs":["q","t"],"shape":[1,3,4],"attrs":{}},
                {"id":"a","op":"attention","inputs":["s","c","c"],"shape":[1,3,4],"attrs":{"heads":1,"causal":false}},
                {"id":"logits","op":"linear","inputs":["a","output"],"shape":[1,3,16],"attrs":{}}
            ],"outputs":{"logits":"logits"}});
        let sample=json!({"fields":{"tokens":{"shape":[1,19]},"targets":{"shape":[1,19]},"brief_tokens":{"shape":[1,11]}}});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let r=training_graph(&g,&json!({"graph":"native-construction"}),&sample,&mut b,&cancel)?.unwrap();
        assert_eq!(r["nodes"][1]["shape"],json!([1,11,4]));
        assert_eq!(r["nodes"][4]["shape"],json!([1,19,4]));
        assert_eq!(r["nodes"][7]["shape"],json!([1,19,16]));
        assert_eq!(r["parameters"],g["parameters"]);
        assert_eq!(r["outputs"],g["outputs"]);
        Ok(())
    }
}
