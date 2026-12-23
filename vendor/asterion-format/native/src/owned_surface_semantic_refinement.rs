//! Preserve native renderer triangle selectors through exact face subdivision.
//! Exact signed barycentric locations are carried in the parent simplex;
//! other attachment or point-locator dialects are never guessed.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};
use crate::native_geometry::{Point,RationalPlane,RationalVertex};

#[derive(Clone,Copy)]
pub(super) struct Children{pub first:usize,pub count:usize,pub edge_offset:Option<usize>,
    pub fraction:Option<crate::native_geometry::EdgeFraction>}

fn carry_location(location:&Value,old:usize,range:Children,interior:Option<Point>,b:&mut Budget,c:&AtomicBool)->Result<(usize,Value)>{
    if location["kind"]!="triangle-barycentric"||location["triangle"].as_u64()!=Some(u64::try_from(old)?)||
        location.as_object().is_none_or(|keys|keys.keys().any(|k|!matches!(k.as_str(),
            "kind"|"triangle"|"barycentric"|"sumTolerance"|"frame"|"component"|"node"|"mesh"|"primitive"|"topology"))){
        return Err("E_SCOPE: this edit cannot infer an unknown or conflicting semantic attachment locator".into());
    }
    let weights=location["barycentric"].as_array().filter(|v|v.len()==3)
        .ok_or("E_BINDING: exact original semantic barycentric coordinates")?;
    let mut coeff=[0.;3];
    for i in 0..3{coeff[i]=weights[i].as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v))
        .ok_or("E_BINDING: finite nonnegative original barycentric coordinate")?;}
    let weights=coeff;
    let (child,resolved)=match (range.count,range.edge_offset,range.fraction){
        (1,None,None)=>{
            let identity=[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
            if !crate::native_geometry::exact_barycentric_point(weights,identity,weights,b,c)?{
                return Err("E_UNIDENTIFIED: retained semantic point has no exact original source barycentric authority".into());
            }
            (range.first,weights)
        },
        (2,Some(start),Some(fraction)) if start<3=>{
            let oriented=[weights[start],weights[(start+1)%3],weights[(start+2)%3]];
            let (on_first,local)=fraction.child_barycentric(oriented,b,c)?
                .ok_or("E_UNIDENTIFIED: semantic point cannot retain its exact original barycentric location after splitting")?;
            let child=range.first.checked_add(if on_first{0}else{1}).ok_or("E_LIMIT: semantic child face")?;
            (child,local)
        },
        (3,None,None)=>{
            let inserted=interior.ok_or("E_BINDING: actual original face interior coordinates")?;
            let identity=[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
            if inserted.iter().any(|w|*w<=0.)||!crate::native_geometry::exact_barycentric_point(inserted,identity,inserted,b,c)?{
                return Err("E_BINDING: strictly interior exact source partition".into());
            }
            let point=RationalVertex::from_binary64_barycentric(identity,weights,b,c)?;
            let mut candidates=Vec::new();
            for side in 0..3{
                let domain=[identity[side],identity[(side+1)%3],inserted];
                let plane=RationalPlane::from_triangle(domain,b,c)?;
                let vertices=domain.map(|v|RationalVertex::from_binary64(v,b,c)).into_iter().collect::<Result<Vec<_>>>()?;
                let Some(interval)=point.barycentric([&vertices[0],&vertices[1],&vertices[2]],&plane,b,c)?else{continue;};
                if interval.iter().any(|r|r[0]!=r[1]){continue;}
                let exact=interval.map(|r|r[0]);
                if RationalVertex::from_binary64_barycentric(domain,exact,b,c)?!=point{
                    return Err("E_INVARIANT: interior refinement did not preserve the exact material point".into());
                }
                candidates.push((range.first.checked_add(side).ok_or("E_LIMIT: interior child ordinal")?,exact));
            }
            candidates.into_iter().min_by_key(|r|r.0)
                .ok_or("E_UNIDENTIFIED: refined interior material location cannot be represented in the existing exact locator dialect")?
        },
        _=>return Err("E_BINDING: actual child incidence for retained point locator".into()),
    };
    let mut result=location.clone();result["triangle"]=json!(child);result["barycentric"]=json!(resolved);
    Ok((child,result))
}

pub(super) fn triangle_bindings(source:&Value,component:usize,children:&[Children],b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    triangle_bindings_with_interiors(source,component,children,&BTreeMap::new(),b,c)
}
pub(super) fn triangle_bindings_with_interiors(source:&Value,component:usize,children:&[Children],
    interiors:&BTreeMap<usize,Point>,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let Some(bindings)=source.get("semanticBindings")else{return Ok((Value::Null,Value::Null))};
    if bindings.is_null(){return Ok((Value::Null,Value::Null));}
    let parts=source["components"].as_array().ok_or("E_BINDING: actual native semantic components")?;
    let chosen=parts.get(component).ok_or("E_BINDING: actual semantic component identity")?;
    let component_id=chosen["id"].as_str().ok_or("E_BINDING: original semantic component identifier")?;
    let node=|part:&Value,index:usize|->Result<usize>{
        Ok(part["node"].as_u64().map(usize::try_from).transpose()?.unwrap_or(index))
    };
    let primitive=|part:&Value|->Result<u64>{Ok(if part["primitive"].is_null(){0}else{
        part["primitive"].as_u64().ok_or("E_BINDING: actual retained native primitive")?
    })};
    let selected_node=node(chosen,component)?;let selected_primitive=primitive(chosen)?;
    let mut siblings=0usize;let mut duplicates=0usize;
    for (index,part) in parts.iter().enumerate(){
        b.charge(16,c)?;
        if node(part,index)?==selected_node{
            siblings+=1;
            if primitive(part)?==selected_primitive{duplicates+=1;}
        }
    }
    if duplicates!=1{return Err("E_BINDING: ambiguous actual semantic node and primitive".into());}
    let bindings=bindings.as_array().filter(|v|v.len()<=65_536).ok_or("E_LIMIT: native semantic binding catalog")?;
    let mut output=Vec::new();let mut changed=0usize;let mut copies=0usize;let mut point_remaps=0usize;
    let retain=|value:&Value,b:&mut Budget|->Result<()>{
        let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(bytes.div_ceil(8)+16,c)?;
        b.reserve(bytes.checked_add(96).ok_or("E_LIMIT: retained semantic selector copy")?)
    };
    for binding in bindings{
        b.charge(16,c)?;
        if output.len()>=65_536{return Err("E_LIMIT: expanded native semantic binding catalog".into());}
        let matched=if binding["node"].is_null(){binding["component"]==component_id}
            else{binding["node"].as_u64()==Some(u64::try_from(selected_node)?)&&
                (binding["primitive"].is_null()||binding["primitive"].as_u64()==Some(selected_primitive))};
        if matched&&!binding["component"].is_null()&&binding["component"]!=component_id{
            return Err("E_BINDING: conflicting native semantic selector component".into());
        }
        if !matched&&binding["component"]==component_id&&!binding["node"].is_null(){
            return Err("E_BINDING: conflicting native semantic selector identities".into());
        }
        if !matched||binding["triangle"].is_null(){
            retain(binding,b)?;output.push(binding.clone());continue;
        }
        if !binding["node"].is_null()&&binding["primitive"].is_null()&&siblings>1{
            return Err("E_SCOPE: one native face selector currently spans several distinct node primitives".into());
        }
        let old=usize::try_from(binding["triangle"].as_u64().ok_or("E_BINDING: actual native triangle ordinal")?)?;
        let &range=children.get(old).ok_or("E_BINDING: semantic selector refers to a missing original face")?;
        if range.count==1&&range.first==old{
            retain(binding,b)?;output.push(binding.clone());continue;
        }
        if binding["target"].as_str().is_none_or(str::is_empty)||binding.as_object().is_none_or(|keys|
            keys.iter().any(|(k,value)|!value.is_null()&&!matches!(k.as_str(),"component"|"node"|"primitive"|"triangle"|
                "target"|"label"|"authority"|"namespace"|"revision"|"type"|"scope"|"evidence"|"locator"))){
            return Err("E_SCOPE: a point, attachment or unknown locator cannot be remapped as a whole original face".into());
        }
        if !binding["locator"].is_null(){
            let locator=&binding["locator"];
            for (key,actual) in [("node",u64::try_from(selected_node)?),("primitive",selected_primitive),
                ("mesh",u64::try_from(component)?)]{
                if !locator[key].is_null()&&locator[key].as_u64()!=Some(actual){
                    return Err("E_BINDING: nested point locator names a different native primitive".into());
                }
            }
            if (!locator["component"].is_null()&&locator["component"]!=component_id)||
                (!locator["topology"].is_null()&&locator["topology"]!="native-triangles"){
                return Err("E_BINDING: nested point locator does not refer to the same native triangle domain".into());
            }
            retain(binding,b)?;b.reserve(768)?;
            let (child,locator)=carry_location(locator,old,range,interiors.get(&old).copied(),b,c)?;
            let mut bound=binding.clone();bound["triangle"]=json!(child);bound["locator"]=locator;output.push(bound);
            point_remaps+=1;copies+=1;
        }else{
            let end=range.first.checked_add(range.count).ok_or("E_LIMIT: actual remapped semantic triangle interval")?;
            if output.len().checked_add(range.count).is_none_or(|n|n>65_536){return Err("E_LIMIT: expanded native semantic binding catalog".into());}
            for index in range.first..end{
                retain(binding,b)?;let mut bound=binding.clone();bound["triangle"]=json!(index);output.push(bound);
            }
            copies+=range.count;
        }
        changed+=1;
    }
    if output.len()>65_536{return Err("E_LIMIT: expanded native semantic binding catalog".into());}
    b.reserve(640)?;
    Ok((Value::Array(output),json!({"actualOriginalTriangleSelectorsRemapped":changed,"actualChildSelectorsEmitted":copies,
        "preservedUnselectedSelectors":bindings.len()-changed,"exactOriginalBarycentricLocationsRebound":point_remaps,
        "scope":"whole native face incidence and exactly supported barycentric locations, no guessed attachment"})))
}


/// Preserve the actual material point under an exact diagonal replacement.
/// A whole-face selector may survive only if both old faces carry identical
/// signed scopes. A one-sided face binding is a semantic cut even when the
/// two triangles have the same appearance label.
pub(super) fn flip_bindings(source:&Value,component:usize,slots:[usize;2],
    old:[[Point;3];2],new:[[Point;3];2],b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    if source["semanticBindings"].is_null(){return Ok((Value::Null,Value::Null));}
    let parts=source["components"].as_array().ok_or("E_BINDING: actual native semantic components")?;
    let chosen=parts.get(component).ok_or("E_BINDING: selected semantic component")?;
    let component_id=chosen["id"].as_str().ok_or("E_BINDING: actual component identity")?;
    let node=|part:&Value,index:usize|->Result<u64>{
        if part["node"].is_null(){Ok(u64::try_from(index)?)}else{Ok(part["node"].as_u64().ok_or("E_BINDING: actual native node")?)}
    };
    let primitive=|part:&Value|->Result<u64>{
        if part["primitive"].is_null(){Ok(0)}else{Ok(part["primitive"].as_u64().ok_or("E_BINDING: actual native primitive")?)}
    };
    let selected_node=node(chosen,component)?;let selected_primitive=primitive(chosen)?;
    let mut siblings=0usize;let mut duplicates=0usize;
    for (index,part) in parts.iter().enumerate(){
        b.charge(16,c)?;
        if node(part,index)?==selected_node{siblings+=1;if primitive(part)?==selected_primitive{duplicates+=1;}}
    }
    if duplicates!=1{return Err("E_BINDING: ambiguous selected native primitive".into());}
    let bindings=source["semanticBindings"].as_array().filter(|v|v.len()<=65_536).ok_or("E_LIMIT: native semantic binding catalog")?;
    let mut output=Vec::new();let mut whole=BTreeMap::<String,[usize;2]>::new();let mut point_count=0usize;
    let mut witnesses=Vec::new();
    let planes=[RationalPlane::from_triangle(new[0],b,c)?,RationalPlane::from_triangle(new[1],b,c)?];
    let rational=[
        [RationalVertex::from_binary64(new[0][0],b,c)?,RationalVertex::from_binary64(new[0][1],b,c)?,RationalVertex::from_binary64(new[0][2],b,c)?],
        [RationalVertex::from_binary64(new[1][0],b,c)?,RationalVertex::from_binary64(new[1][1],b,c)?,RationalVertex::from_binary64(new[1][2],b,c)?]
    ];
    for (ordinal,binding) in bindings.iter().enumerate(){
        let bytes=crate::native_program::value_bytes(binding,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(bytes.div_ceil(8)+32,c)?;
        b.reserve(bytes.checked_add(160).ok_or("E_LIMIT: retained diagonal semantic selector")?)?;
        let mut bound=binding.clone();
        let same_component=binding["component"]==component_id;
        let same_node=binding["node"].as_u64()==Some(selected_node);
        let same_primitive=binding["primitive"].is_null()||binding["primitive"].as_u64()==Some(selected_primitive);
        let matched=if binding["node"].is_null(){same_component}else{same_node&&same_primitive};
        if !matched{
            // A selector with both identities must not escape correction
            // merely because its node and component claims disagree.
            if same_component&&!binding["node"].is_null(){return Err("E_BINDING: conflicting native selector identities".into());}
            output.push(bound);continue;
        }
        if !binding["component"].is_null()&&!same_component{return Err("E_BINDING: conflicting native selector component".into());}
        if binding["triangle"].is_null(){
            if !binding["locator"]["triangle"].is_null(){return Err("E_SCOPE: nested triangle locator lacks an explicit native selector".into());}
            output.push(bound);continue;
        }
        let face=usize::try_from(binding["triangle"].as_u64().ok_or("E_BINDING: actual native triangle ordinal")?)?;
        let Some(side)=slots.iter().position(|v|*v==face)else{output.push(bound);continue;};
        if !binding["node"].is_null()&&binding["primitive"].is_null()&&siblings>1{
            return Err("E_SCOPE: diagonal selector spans distinct node primitives".into());
        }
        if binding["target"].as_str().is_none_or(str::is_empty)||binding.as_object().is_none_or(|keys|
            keys.iter().any(|(k,v)|!v.is_null()&&!matches!(k.as_str(),"component"|"node"|"primitive"|"triangle"|
                "target"|"label"|"authority"|"namespace"|"revision"|"type"|"scope"|"evidence"|"locator"))){
            return Err("E_SCOPE: unknown native semantic attachment law on selected diagonal".into());
        }
        if binding["locator"].is_null(){
            b.reserve(bytes.checked_add(160).ok_or("E_LIMIT: exact whole-face selector comparison")?)?;
            let mut scope=binding.clone();
            scope.as_object_mut().ok_or("E_BINDING: semantic selector object")?.remove("triangle");
            scope.as_object_mut().ok_or("E_BINDING: semantic selector object")?.remove("locator");
            let key=serde_json::to_string(&scope)?;
            let counts=whole.entry(key).or_default();
            counts[side]=counts[side].checked_add(1).ok_or("E_LIMIT: whole-face selector multiplicity")?;
        }else{
            let locator=&binding["locator"];
            if locator["kind"]!="triangle-barycentric"||locator["triangle"]!=binding["triangle"]||
                locator.as_object().is_none_or(|keys|keys.keys().any(|k|!matches!(k.as_str(),
                    "kind"|"triangle"|"barycentric"|"sumTolerance"|"frame"|"component"|"node"|"mesh"|"primitive"|"topology"))){
                return Err("E_SCOPE: unknown or conflicting native point locator".into());
            }
            for (key,actual) in [("node",selected_node),("primitive",selected_primitive),("mesh",u64::try_from(component)?)]{
                if !locator[key].is_null()&&locator[key].as_u64()!=Some(actual){return Err("E_BINDING: point locator names a different primitive".into());}
            }
            if (!locator["component"].is_null()&&locator["component"]!=component_id)||
                (!locator["topology"].is_null()&&locator["topology"]!="native-triangles"){
                return Err("E_BINDING: point locator names a different native topology".into());
            }
            let weights=locator["barycentric"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact source point weights")?;
            let mut w=[0.;3];for i in 0..3{w[i]=weights[i].as_f64().ok_or("E_BINDING: actual source barycentric scalar")?;}
            let point=RationalVertex::from_binary64_barycentric(old[side],w,b,c)?;
            let mut candidates=Vec::new();
            for i in 0..2{
                let [a,z,q]=&rational[i];
                let Some(interval)=point.barycentric([a,z,q],&planes[i],b,c)?else{continue;};
                if interval.iter().any(|r|r[0]!=r[1]){continue;}
                let exact=interval.map(|r|r[0]);
                if RationalVertex::from_binary64_barycentric(new[i],exact,b,c)?!=point{
                    return Err("E_INVARIANT: diagonal rebind did not preserve the exact material point".into());
                }
                candidates.push((slots[i],exact));
            }
            // On the new shared edge both incidences represent the identical
            // proved point. The lowest face ordinal is deterministic.
            let (face,weights)=candidates.into_iter().min_by_key(|r|r.0)
                .ok_or("E_UNIDENTIFIED: diagonal replacement cannot retain the point in the exact locator dialect")?;
            bound["triangle"]=json!(face);bound["locator"]["triangle"]=json!(face);
            bound["locator"]["barycentric"]=json!(weights);
            b.reserve(bytes.checked_mul(2).and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: retained source material-point authority")?)?;
            witnesses.push(json!({"bindingOrdinal":ordinal,"component":component_id,
                "originalBinding":binding,"originalTriangleMetres":old[side],"exactOriginalPoint":point.wire(b,c)?,
                "currentBinding":bound}));
            point_count+=1;
        }
        output.push(bound);
    }
    if whole.values().any(|v|v[0]!=v[1]){
        return Err("E_SCOPE: diagonal replacement would erase a signed native face boundary".into());
    }
    b.reserve(512)?;
    Ok((Value::Array(output),json!({"exactMaterialPointRebindings":point_count,
        "preservedPairedWholeFaceScopes":whole.len(),"pointWitnesses":witnesses,"independentExportProofRequired":true})))
}

#[cfg(test)]
mod future_bound_semantics{
    use super::*;
    #[test]
    fn exact_child_selectors_preserve_the_original_target_authority_and_unaffected_meshes(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<22);
        let mut source=json!({"components":[{"id":"reference"},{"id":"coat","node":7}],
            "semanticBindings":[{"component":"coat","triangle":0,"target":"seam","revision":"r0","authority":"owner"},
                {"node":7,"primitive":0,"triangle":1,"target":"fold"},
                {"component":"reference","triangle":0,"target":"unaltered"},
                {"component":"coat","target":"whole"}]});
        let children=[Children{first:0,count:2,edge_offset:Some(0),fraction:Some(crate::native_geometry::EdgeFraction::read(&Value::Null).unwrap())},
            Children{first:2,count:1,edge_offset:None,fraction:None}];
        let (new,receipt)=triangle_bindings(&source,1,&children,&mut b,&c).unwrap();
        assert_eq!(new[0],source["semanticBindings"][0]);
        assert_eq!(new[1],json!({"component":"coat","triangle":1,"target":"seam","revision":"r0","authority":"owner"}));
        assert_eq!(new[2],json!({"node":7,"primitive":0,"triangle":2,"target":"fold"}));
        assert_eq!(new[3],source["semanticBindings"][2]);assert_eq!(new[4],source["semanticBindings"][3]);
        assert_eq!(receipt["actualChildSelectorsEmitted"],3);
        source["semanticBindings"][0]["locator"]=json!({"triangle":0,"barycentric":[0.1,0.8,0.1]});
        assert!(triangle_bindings(&source,1,&children,&mut b,&c).is_err());
        source["semanticBindings"][0]["locator"]=json!({"kind":"triangle-barycentric","triangle":0,"barycentric":[0.125,0.75,0.125]});
        let (modified,witness)=triangle_bindings(&source,1,&children,&mut b,&c).unwrap();
        assert_eq!(modified[0]["triangle"],1);
        assert_eq!(modified[0]["locator"],json!({"kind":"triangle-barycentric","triangle":1,"barycentric":[0.25,0.625,0.125]}));
        assert_eq!(witness["exactOriginalBarycentricLocationsRebound"],1);
        source["semanticBindings"][0]["locator"]["barycentric"]=json!([0.125,0.75,0.126]);
        assert!(triangle_bindings(&source,1,&children,&mut b,&c).is_err());
    }
}
