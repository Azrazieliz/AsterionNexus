//! Compact, bijective wire transport for a full Creator proposal. Numerical
//! learning predicts typed content and child counts, not serialized node IDs
//! and repeated references that follow mechanically from preorder.
use crate::Result;
use serde_json::{json,Map,Value};
use std::collections::BTreeSet;

const ROOT_KEYS:[&str;11]=["assertions","content","data","derivative","discovery","exports","mechanisms",
    "objects","operations","relations","uncertainty"];
const DEPTH:usize=256;
const BLUEPRINT_KEYS:[&str;2]=["data","derivative"];
/// Only empty structural collections are mechanically implied. An absent
/// substantive feature, executable law, relationship or author source
/// is never supplied by this transport.
fn structural_default(key:&str)->Option<Value>{
    match key{
        "assertions"|"mechanisms"|"objects"|"relations"|"uncertainty"=>Some(json!([])),
        "content"|"discovery"|"exports"|"operations"=>Some(json!({})),
        _=>None,
    }
}


fn legacy_value(rows:&[Value],at:usize,visited:&mut BTreeSet<usize>,depth:usize)->Result<Value>{
    if depth>DEPTH||!visited.insert(at){return Err("E_TREE: repeated or excessively deep Creator node".into());}
    let row=rows.get(at).ok_or("E_TREE: missing Creator node")?;
    if row["id"].as_u64()!=Some(at as u64){return Err("E_TREE: exact Creator identity".into());}
    let child=|value:&Value,seen:&mut BTreeSet<usize>|->Result<Value>{
        let id=usize::try_from(value.as_u64().ok_or("E_TREE: native child")?)?;
        if id<=at{return Err("E_TREE: native forward child".into());}
        legacy_value(rows,id,seen,depth+1)
    };
    Ok(match row["kind"].as_str(){
        Some("object")=>{
            let mut map=Map::new();
            for entry in row["entries"].as_array().ok_or("E_TREE: native entries")?{
                let key=entry["key"].as_str().ok_or("E_TREE: native key")?;
                if map.insert(key.into(),child(&entry["value"],visited)?).is_some(){return Err("E_TREE: duplicate native key".into());}
            }
            Value::Object(map)
        },
        Some("array")=>Value::Array(row["items"].as_array().ok_or("E_TREE: native items")?.iter()
            .map(|v|child(v,visited)).collect::<Result<_>>()?),
        Some("null")=>Value::Null,
        Some("boolean")if row["value"].is_boolean()=>row["value"].clone(),
        Some("integer")if row["value"].is_i64()||row["value"].is_u64()=>row["value"].clone(),
        Some("number")if row["value"].is_f64()=>row["value"].clone(),
        Some("string")if row["value"].is_string()=>row["value"].clone(),
        _=>return Err("E_TREE: exact native scalar".into()),
    })
}

fn compact_node(value:&Value,rows:&mut Vec<Value>,root:Option<bool>,depth:usize)->Result<()>{
    if depth>DEPTH{return Err("E_TREE: Creator depth".into());}
    match value{
        Value::Object(map)=>{
            let keys=if let Some(blueprint)=root{
                if ROOT_KEYS.iter().any(|key|!map.contains_key(*key)){return Err("E_TREE: required complete Creator root".into());}
                if blueprint{
                    if !map["data"].is_object(){return Err("E_TREE: actual semantic Blueprint data".into());}
                    BLUEPRINT_KEYS.iter().copied().chain(map.keys().map(String::as_str).filter(|key|
                        !BLUEPRINT_KEYS.contains(key)&&structural_default(key).is_none_or(|empty|map[*key]!=empty)))
                        .collect::<Vec<_>>()
                }else{ROOT_KEYS.iter().copied().chain(map.keys().map(String::as_str).filter(|k|!ROOT_KEYS.contains(k))).collect::<Vec<_>>()}
            }else{map.keys().map(String::as_str).collect::<Vec<_>>()};
            rows.push(json!({"o":keys}));for key in keys{compact_node(&map[key],rows,None,depth+1)?;}
        },
        Value::Array(values)=>{rows.push(json!({"a":values.len()}));for v in values{compact_node(v,rows,None,depth+1)?;}},
        Value::Null=>rows.push(json!({"z":null})),
        Value::Bool(v)=>rows.push(json!({"b":v})),
        Value::Number(v)=>if v.is_f64(){rows.push(json!({"n":v}));}else{rows.push(json!({"i":v}));},
        Value::String(v)=>rows.push(json!({"s":v})),
    }Ok(())
}

pub(crate) fn compact(tree:&Value)->Result<Value>{compact_format(tree,false)}
pub(crate) fn compact_blueprint(tree:&Value)->Result<Value>{compact_format(tree,true)}
fn compact_format(tree:&Value,blueprint:bool)->Result<Value>{
    if tree["root"]!=0{return Err("E_TREE: native root".into());}
    let rows=tree["nodes"].as_array().filter(|v|!v.is_empty()).ok_or("E_TREE: native rows")?;
    let mut visited=BTreeSet::new();let value=legacy_value(rows,0,&mut visited,0)?;
    if visited.len()!=rows.len()||!value.is_object()||value["derivative"]!=tree["derivative"]{return Err("E_TREE: exact connected Creator root".into());}
    let mut output=Vec::with_capacity(rows.len());compact_node(&value,&mut output,Some(blueprint),0)?;
    Ok(json!({"derivative":tree["derivative"],"nodes":output}))
}

fn read_compact(rows:&[Value],cursor:&mut usize,depth:usize)->Result<Value>{
    if depth>DEPTH{return Err("E_TREE: Creator depth".into());}
    let row=rows.get(*cursor).and_then(Value::as_object).filter(|r|r.len()==1).ok_or("E_TREE: exact compact node")?;
    *cursor+=1;
    let (tag,v)=row.iter().next().unwrap();
    Ok(match tag.as_str(){
        "o"=>{
            let keys=v.as_array().filter(|a|a.len()<=rows.len()-*cursor).ok_or("E_TREE: compact object child count")?;
            let mut map=Map::new();
            for key in keys{
                let key=key.as_str().ok_or("E_TREE: compact object key")?;
                if map.contains_key(key){return Err("E_TREE: duplicate compact key".into());}
                map.insert(key.into(),read_compact(rows,cursor,depth+1)?);
            }Value::Object(map)
        },
        "a"=>{
            let count=usize::try_from(v.as_u64().ok_or("E_TREE: compact array length")?)?;
            if count>rows.len()-*cursor{return Err("E_TREE: compact array child count".into());}
            let mut values=Vec::with_capacity(count);
            for _ in 0..count{values.push(read_compact(rows,cursor,depth+1)?);}
            Value::Array(values)
        },
        "z" if v.is_null()=>Value::Null,
        "b" if v.is_boolean()=>v.clone(),
        "i" if v.is_i64()||v.is_u64()=>v.clone(),
        "n" if v.is_f64()=>v.clone(),
        "s" if v.is_string()=>v.clone(),
        _=>return Err("E_TREE: exact compact scalar".into()),
    })
}

fn typed_node(value:&Value,rows:&mut Vec<Value>,depth:usize)->Result<usize>{
    if depth>DEPTH{return Err("E_TREE: Creator depth".into());}
    let id=rows.len();rows.push(Value::Null);
    let row=match value{
        Value::Object(map)=>{let mut entries=Vec::with_capacity(map.len());for(key,v)in map{entries.push(json!({"key":key,"value":typed_node(v,rows,depth+1)?}));}json!({"id":id,"kind":"object","entries":entries})},
        Value::Array(a)=>{let items=a.iter().map(|v|typed_node(v,rows,depth+1)).collect::<Result<Vec<_>>>()?;json!({"id":id,"kind":"array","items":items})},
        Value::Null=>json!({"id":id,"kind":"null"}),
        Value::Bool(_)=>json!({"id":id,"kind":"boolean","value":value}),
        Value::String(_)=>json!({"id":id,"kind":"string","value":value}),
        Value::Number(n)=>json!({"id":id,"kind":if n.is_f64(){"number"}else{"integer"},"value":value}),
    };rows[id]=row;Ok(id)
}

pub(crate) fn expand(value:&Value)->Result<Value>{expand_format(value,false)}
pub(crate) fn expand_blueprint(value:&Value)->Result<Value>{expand_format(value,true)}
fn expand_format(value:&Value,blueprint:bool)->Result<Value>{
    let rows=value["nodes"].as_array().filter(|a|!a.is_empty()).ok_or("E_TREE: compact node list")?;
    let mut cursor=0;let mut root=read_compact(rows,&mut cursor,0)?;
    if cursor!=rows.len()||!root.is_object()||root["derivative"]!=value["derivative"]{
        return Err("E_TREE: exact connected compact Creator root".into());
    }
    if blueprint {
        if !root["data"].is_object(){return Err("E_TREE: actual semantic Blueprint data".into());}
        let map=root.as_object_mut().unwrap();
        for key in ROOT_KEYS{
            if !map.contains_key(key){
                map.insert(key.into(),structural_default(key).ok_or("E_TREE: missing substantive Blueprint field")?);
            }
        }
    }
    if ROOT_KEYS.iter().any(|key|root.get(*key).is_none()){
        return Err("E_TREE: exact complete compact Creator root".into());
    }
    let mut typed=Vec::with_capacity(rows.len());typed_node(&root,&mut typed,0)?;
    Ok(json!({"derivative":value["derivative"],"root":0,"nodes":typed}))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn compact_full_proposal_roundtrip_preserves_scalar_types_and_extensions()->Result<()>{
        let value=json!({"aardvark":"extension","assertions":[],"content":{"value":1.0},"data":{"int":1},"derivative":"K02","discovery":{},
            "exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[null,true,"é"]});
        let mut nodes=vec![];typed_node(&value,&mut nodes,0)?;
        let original=json!({"derivative":"K02","root":0,"nodes":nodes});
        let wire=compact(&original)?;assert_eq!(expand(&wire)?,original);
        assert!(serde_json::to_vec(&wire)?.len()<serde_json::to_vec(&original)?.len());
        let mut bad=wire.clone();bad["nodes"][0]["o"][1]=bad["nodes"][0]["o"][0].clone();
        assert!(expand(&bad).is_err());
        let mut bad=wire;bad["nodes"].as_array_mut().unwrap().pop();assert!(expand(&bad).is_err());
        Ok(())
    }
    #[test]fn blueprint_reconstructs_empty_structure_but_never_invents_knowledge()->Result<()>{
        let value=json!({"aardvark":"extension","assertions":[],"content":{},"data":{"fact":"actual"},"derivative":"K02",
            "discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
        let mut nodes=vec![];typed_node(&value,&mut nodes,0)?;
        let original=json!({"derivative":"K02","root":0,"nodes":nodes});
        let wire=compact_blueprint(&original)?;
        assert_eq!(wire["nodes"][0]["o"],json!(["data","derivative","aardvark"]));
        assert_eq!(expand_blueprint(&wire)?,original);
        assert!(expand(&wire).is_err());
        assert!(serde_json::to_vec(&wire)?.len()<serde_json::to_vec(&compact(&original)?)?.len());
        let mut bad=wire;bad["nodes"][1]=json!({"z":null});
        assert!(expand_blueprint(&bad).is_err());
        Ok(())
    }
}
