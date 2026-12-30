//! The ordinary V8 source-free producer consumes the learned layout and
//! independent surface page decoders, then existing native mesh preparation,
//! texturing, GLB export and reimport. Reference/rig requests retain their
//! established whole-surface route.
use super::*;
fn con(v:Value)->Value{json!({"op":"const","value":v})}
fn var(n:&str)->Value{json!({"op":"var","name":n})}
fn get(v:Value,path:&str)->Value{json!({"op":"get","value":v,"path":path})}
fn concat(args:Vec<Value>)->Value{json!({"op":"concat","args":args})}
fn count(v:Value)->Value{json!({"op":"length","value":v})}
fn compare(op:&str,a:Value,z:Value)->Value{json!({"op":"compare","operator":op,"args":[a,z],"numeric":"exact-real"})}
fn and(items:Vec<Value>)->Value{json!({"op":"and","items":items})}
fn branch(condition:Value,yes:Value,no:Value)->Value{json!({"op":"if","condition":condition,"then":yes,"else":no})}
fn record(fields:Value)->Value{json!({"op":"record","fields":fields})}
fn binding(name:&str,value:Value)->Value{json!({"name":name,"value":value})}
fn bind(bindings:Vec<Value>,body:Value)->Value{json!({"op":"let","bindings":bindings,"body":body})}
fn invoke(role:&str,inputs:Value)->Value{
    get(json!({"op":"native.invoke","request":record(json!({"inputs":inputs,"namespace":con(json!({"nativeOwner":true})),
        "operation":con(json!({"nativeRef":format!("geometry-acquired:geometry-production/{role}")})),
        "revision":con(json!("self"))}))}),"/result")
}
fn nonempty_decode(v:Value)->Value{and(vec![compare("eq",get(v.clone(),"/complete"),con(json!(true))),compare("gt",count(get(v,"/values")),con(json!(0)))])}
pub(super) fn wire(program:&mut Value,surface:&Value,profile:&Value)->Result<()>{
    let rows=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: actual hierarchy controller")?;
    let at_decode=rows.iter().position(|r|r["name"]=="decoded").ok_or("E_MODEL: actual surface decoder binding")?;
    let original=rows[at_decode]["value"].clone();
    let policy=rows.iter().find(|row|row["value"]["op"]=="geometry.prepare-surface")
        .map(|row|row["value"]["policy"].clone()).filter(|v|v["op"]=="const")
        .ok_or("E_BINDING: exact ordinary signed surface preflight policy")?;
    let shape=&surface["inputs"]["native"]["shape"];
    let total=shape[1].as_u64().ok_or("E_MODEL: actual native hierarchy context extent")?;
    let width=shape[2].as_u64().ok_or("E_MODEL: actual native hierarchy context width")?;
    let brief=profile["context_capacity"].as_u64().filter(|x|*x<=total&&*x>=2).ok_or("E_MODEL: actual hierarchy signed brief capacity")?;
    let extra=total-brief;let pad=extra.checked_mul(width).ok_or("E_LIMIT: hierarchy context reserve")?;
    let instruction=get(json!({"op":"input","path":""}),"/instruction");
    let layout_text=concat(vec![con(json!("Plan editable assembly. ")),instruction.clone()]);
    let page_text=concat(vec![con(json!("Build editable part ")),get(var("layoutPart"),"/name"),con(json!(". ")),instruction.clone()]);
    let fits=|v:Value|compare("le",json!({"op":"text.byte-length","value":v}),con(json!(brief-2)));
    let decode=|role:&str,text:Value|{
        let encoded=invoke("context",record(json!({"text":text})));
        let context=record(json!({"shape":con(json!([1,total,width])),
            "values":concat(vec![get(var("hierarchyContext"),"/context/values"),json!({"op":"numeric.repeat","count":con(json!(pad)),"value":con(json!(0.))})])}));
        let mask=record(json!({"shape":con(json!([1,1,1,total])),
            "values":concat(vec![get(var("hierarchyContext"),"/mask/values"),json!({"op":"numeric.repeat","count":con(json!(extra)),"value":con(json!(0.))})])}));
        bind(vec![binding("hierarchyContext",encoded)],invoke(role,record(json!({"context_tensor":context,"context_mask":mask}))))
    };
    let null=con(Value::Null);
    let layout_decoded=decode("assembly-layout",layout_text.clone());
    let layouts=branch(nonempty_decode(var("layoutDecode")),get(var("layoutDecode"),"/values"),con(json!([])));
    let page_decode=branch(fits(page_text.clone()),decode("assembly-page",page_text),null.clone());
    let page_values=branch(compare("ne",var("pageDecode"),null.clone()),
        branch(nonempty_decode(var("pageDecode")),get(var("pageDecode"),"/values"),con(json!([]))),con(json!([])));
    let pages=json!({"op":"map","value":get(var("layout"),"/parts"),"itemName":"layoutPart","body":bind(vec![binding("pageDecode",page_decode)],page_values)});
    let complete=compare("eq",count(json!({"op":"filter","value":var("pages"),"itemName":"page","body":compare("gt",count(var("page")),con(json!(0)))})),count(var("pages")));
    let assembly=bind(vec![binding("pages",pages)],branch(complete,json!({"op":"geometry.assemble-learned-pages","layout":var("layout"),"pages":var("pages"),"frontier":var("layoutBeam"),"surfacePolicy":policy}),null.clone()));
    let has_parts=compare("ge",count(get(var("layout"),"/parts")),con(json!(2)));
    let trial=bind(vec![binding("layout",get(var("layoutBeam"),"/value"))],branch(has_parts,assembly,null.clone()));
    // Decoder-native order is the outer layout preference. Do not compare
    // raw page likelihood across different conditioning prompts. Once a
    // layout has a geometrically admitted assembly other layouts need not
    // invoke their learned page decoders again.
    let candidate=bind(vec![binding("layoutDecode",layout_decoded)],json!({"op":"fold","value":layouts,
        "itemName":"layoutBeam","initial":(null.clone()),"body":branch(compare("ne",var("acc"),null.clone()),var("acc"),trial)}));
    // All variable names come from the actual V1+ reference-wire controller.
    // Hierarchy is source-free only; other knowledge/reference paths keep
    // their acquired positioning and correspondence head untouched.
    let eligible=and(vec![compare("eq",var("native_construction"),null.clone()),
        compare("eq",count(var("canonicalVisualReferences")),con(json!(0))),fits(layout_text)]);
    let candidate=branch(eligible,candidate,null.clone());
    rows.insert(at_decode,binding("hierarchyCandidate",candidate));
    let decoded=record(json!({"complete":con(json!(true)),"values":{"op":"array","items":[var("hierarchyCandidate")]}}));
    rows[at_decode+1]["value"]=branch(compare("ne",var("hierarchyCandidate"),null),decoded,original);
    fn retain(v:&mut Value)->bool{
        if let Some(fields)=v.get_mut("fields").and_then(Value::as_object_mut){
            if fields.contains_key("surfaceProducer")&&fields.contains_key("surfacePreparation"){
                fields.insert("nativeHierarchy".into(),json!({"op":"get","value":var("selected"),"path":"/hierarchy","default":con(Value::Null)}));
                return true;
            }
        }
        match v{Value::Array(v)=>v.iter_mut().any(retain),Value::Object(v)=>v.values_mut().any(retain),_=>false}
    }
    if !retain(program){return Err("E_MODEL: actual hierarchy construction output".into());}Ok(())
}

/// Exact shared learned palette context supplied to every skinned page.
/// No generated palette string is trusted as an index-to-joint binding.
pub(super) fn wire_articulated(program:&mut Value,surface:&Value,profile:&Value,text_learned:bool,reference_learned:bool)->Result<()>{
    let rows=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: actual articulated controller")?;
    let at_decode=rows.iter().position(|r|r["name"]=="decoded").ok_or("E_MODEL: actual native decoder binding")?;
    let prior_static=rows.iter().position(|r|r["name"]=="hierarchyCandidate");
    let original=rows[at_decode]["value"].clone();
    let policy=rows.iter().find(|row|row["value"]["op"]=="geometry.prepare-surface")
        .map(|row|row["value"]["policy"].clone()).filter(|v|v["op"]=="const")
        .ok_or("E_BINDING: exact ordinary signed surface preflight policy")?;
    let shape=&surface["inputs"]["native"]["shape"];let total=shape[1].as_u64().ok_or("E_MODEL: actual articulated context extent")?;
    let width=shape[2].as_u64().ok_or("E_MODEL: actual articulated context width")?;
    let brief=profile["context_capacity"].as_u64().filter(|x|*x<=total&&*x>=2).ok_or("E_MODEL: signed articulated brief capacity")?;
    let extra=total-brief;let pad=extra.checked_mul(width).ok_or("E_LIMIT: actual articulated context pad")?;
    let construction=profile["construction"]["nodes"].as_u64().filter(|v|*v<=extra).ok_or("E_MODEL: actual articulated construction slots")?;
    let reserved=extra-construction;
    let integers=|op:&str,a:Value,z:Value|json!({"op":"integer","operator":op,"args":[a,z]});
    let zeros=|n:Value|json!({"op":"numeric.repeat","count":n,"value":con(json!(0.))});
    let actual=var("canonicalVisualFeatures");
    let features=count(actual.clone());
    let used=integers("div",features.clone(),con(json!(width)));
    let remaining=integers("sub",con(json!(reserved)),used.clone());
    let reference_present=compare("gt",count(var("canonicalVisualReferences")),con(json!(0)));
    let instruction=get(json!({"op":"input","path":""}),"/instruction");
    let layout_text=concat(vec![con(json!("Plan articulated assembly. ")),instruction.clone()]);
    let palette=get(var("articulatedPart"),"/jointPalette");
    let valid=compare("eq",count(json!({"op":"filter","value":palette.clone(),"itemName":"slot",
        "body":compare("ge",var("slot"),count(get(var("articulatedLayout"),"/joints")))})),con(json!(0)));
    let joint_name=get(json!({"op":"at","value":get(var("articulatedLayout"),"/joints"),"key":var("slot")}),"/id");
    let palette_text=json!({"op":"fold","value":palette,"initial":con(json!("")),"itemName":"slot",
        "body":concat(vec![var("acc"),joint_name,con(json!(";"))])});
    let page_text=concat(vec![con(json!("Build skinned part ")),get(var("articulatedPart"),"/name"),con(json!(". Palette ")),
        palette_text,con(json!(" ")),instruction.clone()]);
    let fits=|v:Value|compare("le",json!({"op":"text.byte-length","value":v}),con(json!(brief-2)));
    let decode=|role:&str,text:Value|{
        let encoded=invoke("context",record(json!({"text":text})));
        let (values,masks)=if reference_learned{
            (concat(vec![get(var("artContext"),"/context/values"),zeros(con(json!(construction*width))),actual.clone(),
                zeros(integers("mul",remaining.clone(),con(json!(width))))]),
             concat(vec![get(var("artContext"),"/mask/values"),zeros(con(json!(construction))),
                json!({"op":"numeric.repeat","count":used.clone(),"value":con(json!(1.))}),zeros(remaining.clone())]))
        }else{
            (concat(vec![get(var("artContext"),"/context/values"),zeros(con(json!(pad)))]),
             concat(vec![get(var("artContext"),"/mask/values"),zeros(con(json!(extra)))]))
        };
        let context=record(json!({"shape":con(json!([1,total,width])),"values":values}));
        let mask=record(json!({"shape":con(json!([1,1,1,total])),"values":masks}));
        bind(vec![binding("artContext",encoded)],invoke(role,record(json!({"context_tensor":context,"context_mask":mask}))))
    };
    let null=con(Value::Null);
    let layouts=branch(nonempty_decode(var("artLayoutDecode")),get(var("artLayoutDecode"),"/values"),con(json!([])));
    let page_decode=branch(valid,branch(fits(page_text.clone()),decode("articulated-page",page_text),null.clone()),null.clone());
    let page_values=branch(compare("ne",var("artPageDecode"),null.clone()),
        branch(nonempty_decode(var("artPageDecode")),get(var("artPageDecode"),"/values"),con(json!([]))),con(json!([])));
    let pages=json!({"op":"map","value":get(var("articulatedLayout"),"/parts"),"itemName":"articulatedPart","body":bind(vec![binding("artPageDecode",page_decode)],page_values)});
    let complete=compare("eq",count(json!({"op":"filter","value":var("artPages"),"itemName":"page","body":compare("gt",count(var("page")),con(json!(0)))})),count(var("artPages")));
    let assembly=bind(vec![binding("artPages",pages)],branch(complete,json!({"op":"geometry.assemble-learned-pages","layout":var("articulatedLayout"),"pages":var("artPages"),"frontier":var("artLayoutBeam"),"surfacePolicy":policy}),null.clone()));
    let route=if reference_learned{branch(reference_present,con(json!(true)),con(json!(text_learned)))}
        else{compare("eq",count(var("canonicalVisualReferences")),con(json!(0)))};
    let eligible=and(vec![compare("eq",var("native_construction"),null.clone()),route,fits(layout_text.clone())]);
    let trial=bind(vec![binding("articulatedLayout",get(var("artLayoutBeam"),"/value"))],
        branch(compare("ge",count(get(var("articulatedLayout"),"/parts")),con(json!(2))),assembly,null.clone()));
    let candidate=branch(eligible,bind(vec![binding("artLayoutDecode",decode("articulated-layout",layout_text))],
        json!({"op":"fold","value":layouts,"itemName":"artLayoutBeam","initial":(null.clone()),
            "body":branch(compare("ne",var("acc"),null.clone()),var("acc"),trial)})),null.clone());
    let insertion=prior_static.unwrap_or(at_decode);rows.insert(insertion,binding("articulatedCandidate",candidate));
    if let Some(i)=prior_static{
        let previous=rows[i+1]["value"].clone();
        rows[i+1]["value"]=branch(compare("ne",var("articulatedCandidate"),null.clone()),null.clone(),previous);
    }
    let decoded=record(json!({"complete":con(json!(true)),"values":{"op":"array","items":[var("articulatedCandidate")]}}));
    rows[at_decode+1]["value"]=branch(compare("ne",var("articulatedCandidate"),null.clone()),decoded,original);
    if prior_static.is_none(){
        fn retain(v:&mut Value)->bool{
            if let Some(fields)=v.get_mut("fields").and_then(Value::as_object_mut){
                if fields.contains_key("surfaceProducer")&&fields.contains_key("surfacePreparation"){
                    fields.insert("nativeHierarchy".into(),json!({"op":"get","value":var("selected"),"path":"/hierarchy","default":con(Value::Null)}));return true;
                }
            }
            match v{Value::Array(v)=>v.iter_mut().any(retain),Value::Object(v)=>v.values_mut().any(retain),_=>false}
        }
        if !retain(program){return Err("E_MODEL: actual articulated construction receipt".into());}
    }Ok(())
}
