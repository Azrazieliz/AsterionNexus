//! Compact, bijective wire transport for a full Creator proposal. Numerical
//! learning predicts typed content and child counts, not serialized node IDs
//! and repeated references that follow mechanically from preorder.
use crate::Result;
use serde_json::{json,Map,Value};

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


// The wire is already a tree. Keep references into the exact parsed
// rows plus ordered child indices, rather than constructing a second full
// nested JSON value and walking it again. A candidate may have tens of
// thousands of native fields; only its final representation owns scalars.
#[derive(Debug)]
enum Indexed<'a>{Object(Vec<(&'a str,usize)>),Array(Vec<usize>),Scalar(&'static str,&'a Value)}
impl<'a> Indexed<'a>{
    fn object(&self)->Option<&[(&'a str,usize)]>{match self{Self::Object(fields)=>Some(fields),_=>None}}
    fn scalar(&self)->Option<&Value>{match self{Self::Scalar(_,v)=>Some(v),_=>None}}
    fn field(&self,key:&str)->Option<usize>{let entries=self.object()?;entries.binary_search_by(|(name,_)|name.cmp(&key)).ok().map(|i|entries[i].1)}
    fn collection_empty(&self,key:&str)->bool{match key{
        "assertions"|"mechanisms"|"objects"|"relations"|"uncertainty"=>matches!(self,Self::Array(ids) if ids.is_empty()),
        "content"|"discovery"|"exports"|"operations"=>matches!(self,Self::Object(fields) if fields.is_empty()),_=>false}}
}
fn ordered_fields(mut fields:Vec<(&str,usize)>)->Result<Vec<(&str,usize)>>{
    fields.sort_unstable_by(|a,b|a.0.cmp(b.0));
    if fields.windows(2).any(|pair|pair[0].0==pair[1].0){return Err("E_TREE: duplicate native key".into());}Ok(fields)
}
fn child_id(value:&Value,at:usize,total:usize)->Result<usize>{
    let id=usize::try_from(value.as_u64().ok_or("E_TREE: native child")?)?;
    if id<=at||id>=total{return Err("E_TREE: native forward child".into());}Ok(id)
}
fn legacy_index(rows:&[Value])->Result<Vec<Indexed<'_>>>{
    let mut index=Vec::with_capacity(rows.len());
    let mut depths=vec![None;rows.len()];depths[0]=Some(0usize);
    for (at,row) in rows.iter().enumerate(){
        let depth=depths[at].ok_or("E_TREE: disconnected Creator node")?;
        if row["id"].as_u64()!=Some(at as u64){return Err("E_TREE: exact Creator identity".into());}
        let node=match row["kind"].as_str(){
            Some("object")=>Indexed::Object(ordered_fields(row["entries"].as_array().ok_or("E_TREE: native entries")?.iter()
                .map(|entry|Ok((entry["key"].as_str().ok_or("E_TREE: native key")?,child_id(&entry["value"],at,rows.len())?)))
                .collect::<Result<Vec<_>>>()?)?),
            Some("array")=>Indexed::Array(row["items"].as_array().ok_or("E_TREE: native items")?.iter().map(|v|child_id(v,at,rows.len())).collect::<Result<_>>()?),
            Some("null")=>Indexed::Scalar("z",&Value::Null),
            Some("boolean")if row["value"].is_boolean()=>Indexed::Scalar("b",&row["value"]),
            Some("integer")if row["value"].is_i64()||row["value"].is_u64()=>Indexed::Scalar("i",&row["value"]),
            Some("number")if row["value"].is_f64()=>Indexed::Scalar("n",&row["value"]),
            Some("string")if row["value"].is_string()=>Indexed::Scalar("s",&row["value"]),
            _=>return Err("E_TREE: exact native scalar".into()),
        };
        let mut visit=|child:usize|->Result<()>{
            if depth>=DEPTH||depths[child].replace(depth+1).is_some(){return Err("E_TREE: repeated or excessively deep Creator node".into());}Ok(())
        };
        match &node{Indexed::Object(entries)=>{for (_,child) in entries{visit(*child)?;}},
            Indexed::Array(ids)=>{for child in ids{visit(*child)?;}},Indexed::Scalar(..)=>{}}
        index.push(node);
    }
    Ok(index)
}
fn root_derivative(index:&[Indexed<'_>],expected:&Value)->Result<()> {
    if index[0].field("derivative").and_then(|i|index[i].scalar())!=Some(expected){return Err("E_TREE: exact connected Creator root".into());}Ok(())
}
fn root_order<'a>(index:&[Indexed<'a>],blueprint:bool)->Result<Vec<(&'a str,usize)>>{
    let root=&index[0];let fields=root.object().ok_or("E_TREE: complete Creator root object")?;
    if ROOT_KEYS.iter().any(|key|root.field(key).is_none()){return Err("E_TREE: required complete Creator root".into());}
    if blueprint&&!matches!(index[root.field("data").unwrap()],Indexed::Object(_)){return Err("E_TREE: actual semantic Blueprint data".into());}
    let fixed=if blueprint{BLUEPRINT_KEYS.as_slice()}else{ROOT_KEYS.as_slice()};
    let mut order=fixed.iter().map(|&key|(key,root.field(key).unwrap())).collect::<Vec<_>>();
    order.extend(fields.iter().copied().filter(|(key,id)|!fixed.contains(key)&&(!blueprint||!index[*id].collection_empty(key))));
    Ok(order)
}
fn compact_emit(index:&[Indexed<'_>],at:usize,rows:&mut Vec<Value>,root:Option<&[(&str,usize)]>){
    match &index[at]{
        Indexed::Object(fields)=>{
            let fields=root.unwrap_or(fields);
            rows.push(json!({"o":fields.iter().map(|(key,_)|*key).collect::<Vec<_>>()}));
            for (_,id) in fields{compact_emit(index,*id,rows,None);}
        }
        Indexed::Array(ids)=>{rows.push(json!({"a":ids.len()}));for id in ids{compact_emit(index,*id,rows,None);}}
        Indexed::Scalar(tag,value)=>{let mut map=Map::new();map.insert((*tag).into(),(*value).clone());rows.push(Value::Object(map));}
    }
}

pub(crate) fn compact(tree:&Value)->Result<Value>{compact_format(tree,false)}
pub(crate) fn compact_blueprint(tree:&Value)->Result<Value>{compact_format(tree,true)}
fn compact_format(tree:&Value,blueprint:bool)->Result<Value>{
    if tree["root"]!=0{return Err("E_TREE: native root".into());}
    let rows=tree["nodes"].as_array().filter(|v|!v.is_empty()).ok_or("E_TREE: native rows")?;
    let index=legacy_index(rows)?;root_derivative(&index,&tree["derivative"])?;
    let order=root_order(&index,blueprint)?;
    let mut output=Vec::with_capacity(rows.len());compact_emit(&index,0,&mut output,Some(&order));
    Ok(json!({"derivative":tree["derivative"],"nodes":output}))
}

// A compact row's child identities follow from the preceding child's exact
// subtree extent. Derive those spans once in reverse preorder, rather than
// retaining all reconstructed descendants inside nested Value containers.
fn compact_index(rows:&[Value])->Result<Vec<Indexed<'_>>>{
    let n=rows.len();
    // Any connected tree with N nodes has exactly N-1 child edges, and
    // every prefix needs an unfilled slot for its next node. Check declared
    // arity before allocating indices so overlapping/disconnected invalid
    // rows cannot consume quadratic memory in the reverse extent pass.
    let mut pending=1usize;let mut edges=0usize;
    for row in rows{
        let fields=row.as_object().filter(|r|r.len()==1).ok_or("E_TREE: exact compact node")?;
        let children=if let Some(keys)=fields.get("o"){keys.as_array().ok_or("E_TREE: compact object child count")?.len()}
            else if let Some(size)=fields.get("a"){usize::try_from(size.as_u64().ok_or("E_TREE: compact array length")?)?}else{0};
        edges=edges.checked_add(children).filter(|sum|*sum<n).ok_or("E_TREE: too many compact child edges")?;
        pending=pending.checked_sub(1).and_then(|v|v.checked_add(children)).ok_or("E_TREE: disconnected compact Creator rows")?;
    }
    if pending!=0||edges!=n-1{return Err("E_TREE: incomplete compact Creator rows".into());}
    let mut end=vec![0usize;n];let mut reversed=Vec::with_capacity(n);
    for at in (0..n).rev(){
        let row=rows[at].as_object().filter(|r|r.len()==1).ok_or("E_TREE: exact compact node")?;
        let (tag,v)=row.iter().next().unwrap();let mut cursor=at+1;
        let mut next=||->Result<usize>{
            let child=cursor;cursor=*end.get(child).filter(|z|**z>child).ok_or("E_TREE: incomplete compact subtree")?;Ok(child)
        };
        let node=match tag.as_str(){
            "o"=>{let keys=v.as_array().filter(|keys|keys.len()<=n-at-1).ok_or("E_TREE: compact object child count")?;
                Indexed::Object(ordered_fields(keys.iter().map(|key|Ok((key.as_str().ok_or("E_TREE: compact object key")?,next()?))).collect::<Result<_>>()?)?)},
            "a"=>{let count=usize::try_from(v.as_u64().ok_or("E_TREE: compact array length")?)?;
                if count>n-at-1{return Err("E_TREE: compact array child count".into());}
                Indexed::Array((0..count).map(|_|next()).collect::<Result<_>>()?)},
            "z" if v.is_null()=>Indexed::Scalar("z",v),"b" if v.is_boolean()=>Indexed::Scalar("b",v),
            "i" if v.is_i64()||v.is_u64()=>Indexed::Scalar("i",v),"n" if v.is_f64()=>Indexed::Scalar("n",v),
            "s" if v.is_string()=>Indexed::Scalar("s",v),_=>return Err("E_TREE: exact compact scalar".into()),
        };
        end[at]=cursor;reversed.push(node);
    }
    if end[0]!=n{return Err("E_TREE: disconnected compact Creator rows".into());}
    reversed.reverse();Ok(reversed)
}
fn typed_emit(index:&[Indexed<'_>],at:usize,rows:&mut Vec<Value>,depth:usize)->Result<usize>{
    if depth>DEPTH{return Err("E_TREE: Creator depth".into());}
    let id=rows.len();rows.push(Value::Null);
    let row=match &index[at]{
        Indexed::Object(fields)=>{let mut entries=Vec::with_capacity(fields.len());for(key,child)in fields{
            entries.push(json!({"key":key,"value":typed_emit(index,*child,rows,depth+1)?}));}
            json!({"id":id,"kind":"object","entries":entries})},
        Indexed::Array(ids)=>{let items=ids.iter().map(|child|typed_emit(index,*child,rows,depth+1)).collect::<Result<Vec<_>>>()?;
            json!({"id":id,"kind":"array","items":items})},
        Indexed::Scalar("z",_)=>json!({"id":id,"kind":"null"}),
        Indexed::Scalar(tag,value)=>json!({"id":id,"kind":match *tag{"s"=>"string","i"=>"integer","n"=>"number","b"=>"boolean",_=>unreachable!()},"value":value}),
    };rows[id]=row;Ok(id)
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

/// Materialize one actual candidate for semantic composition. Do not retain
/// multiple duplicate nested values; the caller merges this into its current
/// candidate and drops the fragment. The flat codec still handles ordinary
/// acquisition and decoding directly.
pub(crate) fn materialize_proposal(tree:&Value)->Result<Value>{
    if tree["root"]!=0{return Err("E_TREE: native root".into());}
    let rows=tree["nodes"].as_array().filter(|v|!v.is_empty()).ok_or("E_TREE: native rows")?;
    let index=legacy_index(rows)?;root_derivative(&index,&tree["derivative"])?;
    root_order(&index,false)?;
    fn value(index:&[Indexed<'_>],at:usize)->Value{match &index[at]{
        Indexed::Object(fields)=>Value::Object(fields.iter().map(|(key,id)|((*key).to_owned(),value(index,*id))).collect()),
        Indexed::Array(ids)=>Value::Array(ids.iter().map(|id|value(index,*id)).collect()),
        Indexed::Scalar(_,v)=>(*v).clone(),
    }}
    Ok(value(&index,0))
}
pub(crate) fn type_proposal(value:&Value)->Result<Value>{
    if !value.is_object()||ROOT_KEYS.iter().any(|key|value.get(*key).is_none())||!value["derivative"].is_string(){
        return Err("E_TREE: exact complete semantic Creator proposal".into());}
    let mut typed=Vec::new();typed_node(value,&mut typed,0)?;
    Ok(json!({"derivative":value["derivative"],"root":0,"nodes":typed}))
}

pub(crate) fn expand(value:&Value)->Result<Value>{expand_format(value,false)}
pub(crate) fn expand_blueprint(value:&Value)->Result<Value>{expand_format(value,true)}
fn expand_format(value:&Value,blueprint:bool)->Result<Value>{
    let rows=value["nodes"].as_array().filter(|a|!a.is_empty()).ok_or("E_TREE: compact node list")?;
    let mut index=compact_index(rows)?;root_derivative(&index,&value["derivative"])?;
    if blueprint{
        if !index[0].field("data").is_some_and(|id|matches!(index[id],Indexed::Object(_))){return Err("E_TREE: actual semantic Blueprint data".into());}
        let mut fields=index[0].object().ok_or("E_TREE: compact root object")?.to_vec();
        for key in ROOT_KEYS{
            if index[0].field(key).is_none(){
                let child=index.len();let default=structural_default(key).ok_or("E_TREE: missing substantive Blueprint field")?;
                index.push(if default.is_array(){Indexed::Array(Vec::new())}else{Indexed::Object(Vec::new())});fields.push((key,child));
            }
        }
        index[0]=Indexed::Object(ordered_fields(fields)?);
    }
    if ROOT_KEYS.iter().any(|key|index[0].field(key).is_none()){return Err("E_TREE: exact complete compact Creator root".into());}
    let mut typed=Vec::with_capacity(index.len());typed_emit(&index,0,&mut typed,0)?;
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
    #[test]fn wide_independent_knowledge_tree_roundtrips_with_exact_extensions()->Result<()>{
        // Unlike a small paired teaching fixture, this tree contains 8,000
        // distinct items with real scalar and relationship content. The
        // production codec composes every row without a second nested tree.
        let knowledge=(0..8_000).map(|id|json!({"id":id,"name":format!("concept-{id}"),
            "relatedTo":(id+1)%8000,"weight":id as f64/8.0,"active":id%2==0})).collect::<Vec<_>>();
        let value=json!({"assertions":[],"content":{},"data":{"theme":{"concepts":knowledge}},"derivative":"K03",
            "discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[],
            "extension":{"authored":"source only","allow":false}});
        let mut nodes=vec![];typed_node(&value,&mut nodes,0)?;
        assert!(nodes.len()>40_000);
        let original=json!({"derivative":"K03","root":0,"nodes":nodes});
        let wire=compact_blueprint(&original)?;assert_eq!(expand_blueprint(&wire)?,original);
        Ok(())
    }
    #[test]fn verifies_forward_tree_and_preorder_arity_before_composition()->Result<()>{
        let value=json!({"assertions":[],"content":{},"data":{"methodology":{"name":"x"}},"derivative":"K02",
            "discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
        let mut nodes=vec![];typed_node(&value,&mut nodes,0)?;
        let original=json!({"derivative":"K02","root":0,"nodes":nodes});
        let mut reordered=original.clone();reordered["nodes"][0]["entries"].as_array_mut().unwrap().reverse();
        assert_eq!(compact(&reordered)?,compact(&original)?);
        let mut alias=original.clone();alias["nodes"][0]["entries"][1]["value"]=alias["nodes"][0]["entries"][0]["value"].clone();
        assert!(compact(&alias).is_err());
        let mut extra=compact_blueprint(&original)?;extra["nodes"].as_array_mut().unwrap().push(json!({"z":null}));
        assert!(expand_blueprint(&extra).is_err());
        let bad=json!({"derivative":"K02","nodes":[{"o":["data","derivative"]},{"a":9999999},{"s":"K02"}]});
        assert!(expand_blueprint(&bad).is_err());Ok(())
    }

}
