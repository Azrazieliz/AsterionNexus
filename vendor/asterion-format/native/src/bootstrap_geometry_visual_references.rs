//! Bind actual acquired reference-image projections to the original-model
//! surface decoder's previously unused reserved visual slots. These are
//! appearance references, never calibrated cameras or metric depth.
use super::*;
fn con(v:Value)->Value{json!({"op":"const","value":v})}
fn var(n:&str)->Value{json!({"op":"var","name":n})}
fn get(v:Value,path:&str)->Value{json!({"op":"get","value":v,"path":path})}
fn count(v:Value)->Value{json!({"op":"length","value":v})}
fn integer(op:&str,a:Value,z:Value)->Value{json!({"op":"integer","operator":op,"args":[a,z]})}
fn repeat(n:Value,value:f64)->Value{json!({"op":"numeric.repeat","value":con(json!(value)),"count":n})}
fn compare(op:&str,a:Value,z:Value)->Value{json!({"op":"compare","operator":op,"args":[a,z],"numeric":"exact-real"})}
fn require(condition:Value,value:Value,code:&str)->Value{json!({"op":"assert","condition":condition,"value":value,"code":code})}
fn record(fields:Value)->Value{json!({"op":"record","fields":fields})}
fn concat(args:Vec<Value>)->Value{json!({"op":"concat","args":args})}
fn map(v:Value,name:&str,body:Value)->Value{json!({"op":"map","value":v,"itemName":name,"body":body})}
fn fold(v:Value,body:Value)->Value{json!({"op":"fold","value":v,"initial":con(json!([])),"itemName":"refValues","body":body})}
fn binding(name:&str,value:Value)->Value{json!({"name":name,"value":value})}
pub(super) fn wire(program:&mut Value,reference:&Value,training:&Value,profile:&Value,boundary:&mut Value)->Result<()>{
    let source_shape=&reference["inputs"]["media"]["shape"];
    let h=source_shape[2].as_u64().ok_or("E_MODEL: actual geometry reference raster height")?;
    let w=source_shape[3].as_u64().ok_or("E_MODEL: actual geometry reference raster width")?;
    if source_shape!=&json!([1,4,h,w])||h==0||w==0{return Err("E_MODEL: actual geometry visual reference shape".into());}
    let output=reference["outputs"]["context"].as_str().ok_or("E_MODEL: reference context edge")?;
    let shape=&reference["nodes"].as_array().and_then(|v|v.iter().find(|row|row["id"]==output)).ok_or("E_MODEL: actual reference context")?["shape"];
    let slots=shape[1].as_u64().filter(|v|*v>0).ok_or("E_MODEL: visual reference slots")?;
    let width=shape[2].as_u64().filter(|v|*v>0).ok_or("E_MODEL: visual reference width")?;
    let max=profile["references"]["maximum_views"].as_u64().filter(|v|*v>0).ok_or("E_MODEL: geometry reference capacity")?;
    if shape!=&json!([1,slots,width]){return Err("E_MODEL: actual reference context layout".into());}
    let refs=var("canonicalVisualReferences");let inputs=json!({"op":"input","path":""});
    let selected=json!({"op":"get","value":inputs,"path":"/canonicalReferences","default":con(json!([]))});
    let rows=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: geometry controller bindings")?;
    let offset=rows.iter().position(|row|row["name"]=="surface_context").ok_or("E_MODEL: actual geometry surface context")?;
    let mask_index=rows.iter().position(|row|row["name"]=="surface_mask").ok_or("E_MODEL: actual geometry surface mask")?;
    let total=rows[offset].pointer("/value/fields/values/args/1/count/value").and_then(Value::as_u64).ok_or("E_MODEL: reserved visual and depth context")?;
    let reserved=rows[mask_index].pointer("/value/fields/values/args/1/count/value").and_then(Value::as_u64).ok_or("E_MODEL: reserved visual and depth mask")?;
    if total!=reserved.checked_mul(width).ok_or("E_LIMIT: actual reserved context")?||max.checked_mul(slots).is_none_or(|v|v>reserved){return Err("E_MODEL: inconsistent reference/depth reservation".into());}
    let ref_media=get(var("referenceImage"),"/media");let projection=get(json!({"op":"native.invoke","request":record(json!({
        "inputs":record(json!({"media":ref_media})),"namespace":con(json!({"nativeOwner":true})),
        "operation":con(json!({"nativeRef":"geometry-acquired:geometry-production/reference-fields"})),"revision":con(json!("self"))
    }))}),"/result/outputs/context");
    // Match the exact per-view positional vector from the signed teaching
    // graph. The extracted reference-fields head itself only emits spatial
    // positions; view ordering is part of the full surface curriculum.
    let mut constants=training["nodes"].as_array().ok_or("E_MODEL: actual surface curriculum nodes")?.iter()
        .filter(|node|node["op"]=="constant"&&node["shape"]==json!([1,max,1,width]));
    let values=constants.next().and_then(|node|node["attrs"]["values"].as_array()).ok_or("E_MODEL: signed actual view-position tensor")?;
    let position_count=max.checked_mul(width).ok_or("E_LIMIT: actual view positions")?;
    if constants.next().is_some()||values.len()as u64!=position_count{return Err("E_MODEL: ambiguous view-position tensor".into());}
    let positions=values.chunks(usize::try_from(width)?).map(|row|{
        row.iter().map(|value|value.as_f64().filter(|v|v.is_finite()).map(|v|v as f32).filter(|v|v.is_finite())
            .ok_or_else(||"E_MODEL: actual signed view position".into())).collect::<Result<Vec<_>>>()
    }).collect::<Result<Vec<_>>>()?;
    let at=|value:Value,key:Value|json!({"op":"at","value":value,"key":key});
    let element=var("referenceElement");
    let position=at(at(con(json!(positions)),var("referenceIndex")),integer("rem",element.clone(),con(json!(width))));
    let feature=at(get(var("referenceProjection"),"/values"),element);
    let aligned=map(json!({"op":"range","start":con(json!(0)),"end":con(json!(slots.checked_mul(width).ok_or("E_LIMIT: actual reference features")?))}),
        "referenceElement",json!({"op":"arithmetic","operator":"add","args":[feature,position]}));
    let projected=require(compare("eq",get(var("referenceProjection"),"/shape"),con(json!([1,slots,width]))),
        aligned,"actual-reference-feature-layout");
    let encode=json!({"op":"let","bindings":[binding("referenceProjection",projection)],"body":projected});
    let mut pages=map(refs.clone(),"referenceImage",encode);pages["indexName"]=json!("referenceIndex");
    let values=fold(pages,concat(vec![var("acc"),var("refValues")]));
    let used=integer("mul",count(refs.clone()),con(json!(slots)));
    let padding=integer("sub",con(json!(reserved)),used.clone());
    rows[offset]["value"]["fields"]["values"]=concat(vec![get(var("encoded"),"/context/values"),var("canonicalVisualFeatures"),
        repeat(integer("mul",padding.clone(),con(json!(width))),0.)]);
    rows[mask_index]["value"]["fields"]["values"]=concat(vec![get(var("encoded"),"/mask/values"),repeat(used,1.),repeat(padding,0.)]);
    rows.insert(offset,binding("canonicalVisualFeatures",values));
    rows.insert(offset,binding("canonicalVisualReferences",require(compare("le",count(selected.clone()),con(json!(max))),selected,
        "actual-reference-slot-capacity")));
    fn append_receipt(v:&mut Value,receipt:&Value)->bool{
        if let Some(fields)=v.get_mut("fields").and_then(Value::as_object_mut){
            if fields.contains_key("surfaceProducer")&&fields.contains_key("surfacePreparation"){
                fields.insert("canonicalAppearanceReferences".into(),receipt.clone());return true;
            }
        }
        match v{Value::Array(a)=>a.iter_mut().any(|r|append_receipt(r,receipt)),Value::Object(o)=>o.values_mut().any(|r|append_receipt(r,receipt)),_=>false}
    }
    let receipt=record(json!({"references":map(refs,"referenceImage",get(var("referenceImage"),"/source")),
        "actualReferenceFields":con(json!(true)),"worldCalibrationClaimed":con(json!(false)),"independentIdentityProof":con(json!(false))}));
    if !append_receipt(program,&receipt){return Err("E_MODEL: appearance reference result construction".into());}
    let mut role=super::super::finish::contract("e03","canonical-appearance",&["canonicalReferences"],&[])["inputs"]["canonicalReferences"].clone();
    role["shape"]=json!([{"name":"view","minimum":0,"maximum":max},{"name":"channel","minimum":4,"maximum":4},
        {"name":"height","minimum":h,"maximum":h},{"name":"width","minimum":w,"maximum":w}]);
    role["frame"]=json!("uncalibrated-appearance");
    boundary["inputs"]["canonicalReferences"]=role;
    Ok(())
}

/// Ordinary E03's actual acquired correspondence head uses the identical
/// observed reference-feature slots as the surface decoder. The acquired
/// correspondence head has no depth lane: trim only its originally absent
/// padding, verify the exact signed graph layout, and do not encode again.
pub(super) fn wire_correspondence(program:&mut Value,reference:&Value,correspondence:&Value,surface_training:&Value,correspondence_training:&Value,profile:&Value,boundary:&mut Value)->Result<()>{
    let output=reference["outputs"]["context"].as_str().ok_or("E_MODEL: acquired reference feature output")?;
    let shape=&reference["nodes"].as_array().and_then(|v|v.iter().find(|row|row["id"]==output)).ok_or("E_MODEL: acquired reference feature geometry")?["shape"];
    let slots=shape[1].as_u64().filter(|v|*v>0).ok_or("E_MODEL: acquired per-view slots")?;
    let width=shape[2].as_u64().filter(|v|*v>0).ok_or("E_MODEL: acquired correspondence width")?;
    let maximum=profile["references"]["maximum_views"].as_u64().ok_or("E_MODEL: acquired reference slot capacity")?;
    let reference_slots=maximum.checked_mul(slots).ok_or("E_LIMIT: actual acquired correspondence context")?;
    // The acquired shared view head is identical by graph extraction, but
    // its per-view position tensor is outside that cut. Check both actual
    // teacher graphs before reusing the surface feature bank.
    fn positions<'a>(training:&'a Value,shape:&Value)->Result<&'a Value>{
        let mut rows=training["nodes"].as_array().ok_or("E_MODEL: actual reference training nodes")?.iter()
            .filter(|row|row["op"]=="constant"&&row["shape"]==*shape);
        let row=rows.next().ok_or("E_MODEL: actual reference view position tensor")?;
        if rows.next().is_some(){return Err("E_MODEL: ambiguous actual reference view position tensor".into());}Ok(&row["attrs"]["values"])
    }
    let position_shape=json!([1,maximum,1,width]);
    if positions(surface_training,&position_shape)?!=positions(correspondence_training,&position_shape)?{
        return Err("E_MODEL: acquired correspondence and surface position laws differ".into());
    }
    let base=profile["context_capacity"].as_u64().and_then(|n|n.checked_add(profile["construction"]["nodes"].as_u64()?)).ok_or("E_MODEL: actual acquired construction prefix")?;
    let total=base.checked_add(reference_slots).ok_or("E_LIMIT: actual acquired correspondence context")?;
    if correspondence["inputs"]["native"]["shape"]!=json!([1,total,width])||correspondence["inputs"]["native_mask"]["shape"]!=json!([1,1,1,total]){
        return Err("E_MODEL: acquired correspondence context does not match the actual reference-only training layout".into());
    }
    let refs=var("canonicalVisualReferences");let asset=var("proposed_asset");
    let extra=var("supplementalVisualReferences");let all=var("allRefinementReferences");
    let extra_input=json!({"op":"get","value":{"op":"input","path":""},"path":"/supplementalReferences","default":con(json!([]))});
    let mut extra_contract=boundary["inputs"]["canonicalReferences"].clone();
    // Additional observations are independent correspondence pages, not
    // additional simultaneous surface decoder slots. Real memory/read/work
    // and wire extent govern their admitted array, not the learned graph's
    // fixed number of resident reference positions.
    // Android JSON-array ordinals use signed 32-bit addressing; actual
    // resource grants and native wire limits are far smaller in practice.
    extra_contract["shape"][0]["maximum"]=json!(i32::MAX as u64);
    boundary["inputs"]["supplementalReferences"]=extra_contract;
    let rows=program["body"]["bindings"].as_array_mut().ok_or("E_MODEL: acquired ordinary geometry bindings")?;
    let position=rows.iter().position(|v|v["name"]=="surface_requirements").ok_or("E_MODEL: actual selected surface before preparation")?;
    let used=integer("mul",count(refs.clone()),con(json!(slots)));let padding=integer("sub",con(json!(reference_slots)),used.clone());
    let context=record(json!({"shape":con(json!([1,total,width])),"values":concat(vec![get(var("encoded"),"/context/values"),var("canonicalVisualFeatures"),repeat(integer("mul",padding.clone(),con(json!(width))),0.)])}));
    let mask=record(json!({"shape":con(json!([1,1,1,total])),"values":concat(vec![get(var("encoded"),"/mask/values"),repeat(used,1.),repeat(padding,0.)])}));
    let decode=get(json!({"op":"native.invoke","request":record(json!({"inputs":record(json!({
        "context_tensor":context,"context_mask":mask,"value_schema":var("leadingCorrespondenceSchema")})),
        "namespace":con(json!({"nativeOwner":true})),"operation":con(json!({"nativeRef":"geometry-acquired:geometry-production/reference-correspondence"})),"revision":con(json!("self"))}))}),"/result");
    let maybe=|condition:Value,yes:Value,no:Value|json!({"op":"if","condition":condition,"then":yes,"else":no});
    let base_schema=json!({"op":"geometry.reference-correspondence-schema","asset":asset.clone(),"references":refs.clone()});
    let full_schema=json!({"op":"geometry.reference-correspondence-schema","asset":asset.clone(),"references":all.clone()});
    let leading_schema=json!({"op":"geometry.reference-correspondence-schema","asset":asset.clone(),"references":refs.clone(),"page":true});
    let unresolved=con(json!({"state":"no-independent-single-character-view-set","worldCalibrationEstablished":false,"independentGeometryVerified":false}));
    let improved=|v:Value|compare("eq",get(v,"/state"),con(json!("reference-reprojection-improved-candidate")));
    let base_refined=maybe(compare("ne",var("referenceCorrespondenceSchema"),con(Value::Null)),
        json!({"op":"geometry.refine-reference-correspondence","asset":asset.clone(),"references":refs.clone(),"decoded":var("leadingReferenceCorrespondence")}),unresolved.clone());
    // Encode each supplemental input with the exact signed view-zero
    // positional law, then invoke the same acquired correspondence graph
    // on one actual source image. Its local view ordinal is verified and
    // mapped to a unique global source ordinal by native refinement.
    let position_values=positions(surface_training,&position_shape)?.as_array().ok_or("E_MODEL: actual supplemental position law")?
        .iter().take(width as usize).map(|v|v.as_f64().filter(|v|v.is_finite()).map(|v|v as f32).filter(|v|v.is_finite()).ok_or("E_NUMERIC: supplemental position law")).collect::<std::result::Result<Vec<_>,_>>()?;
    if position_values.len()!=width as usize{return Err("E_MODEL: incomplete supplemental view-zero position law".into());}
    let at=|value:Value,key:Value|json!({"op":"at","value":value,"key":key});
    let extra_media=get(var("extraReference"),"/media");
    let projection=get(json!({"op":"native.invoke","request":record(json!({"inputs":record(json!({"media":extra_media})),
        "namespace":con(json!({"nativeOwner":true})),"operation":con(json!({"nativeRef":"geometry-acquired:geometry-production/reference-fields"})),"revision":con(json!("self"))}))}),"/result/outputs/context");
    let element=var("supplementalElement");
    let values=map(json!({"op":"range","start":con(json!(0)),"end":con(json!(slots.checked_mul(width).ok_or("E_LIMIT: supplemental view cells")?))}),
        "supplementalElement",json!({"op":"arithmetic","operator":"add","args":[at(get(var("supplementalProjection"),"/values"),element.clone()),
            at(con(json!(position_values)),integer("rem",element,con(json!(width))))]}));
    let one_context=record(json!({"shape":con(json!([1,total,width])),"values":concat(vec![get(var("encoded"),"/context/values"),values,
        repeat(con(json!((reference_slots-slots).checked_mul(width).ok_or("E_LIMIT: supplemental context padding")?)),0.)])}));
    let one_mask=record(json!({"shape":con(json!([1,1,1,total])),"values":concat(vec![get(var("encoded"),"/mask/values"),repeat(con(json!(slots)),1.),
        repeat(con(json!(reference_slots-slots)),0.)])}));
    let single=json!({"op":"array","items":[var("extraReference")]});
    let one_schema=json!({"op":"geometry.reference-correspondence-schema","asset":var("referenceIncumbent"),"references":single,"page":true});
    let one_decode=get(json!({"op":"native.invoke","request":record(json!({"inputs":record(json!({"context_tensor":one_context,"context_mask":one_mask,"value_schema":one_schema})),
        "namespace":con(json!({"nativeOwner":true})),"operation":con(json!({"nativeRef":"geometry-acquired:geometry-production/reference-correspondence"})),"revision":con(json!("self"))}))}),"/result");
    let extra_pages=map(extra.clone(),"extraReference",json!({"op":"let","bindings":[
        binding("supplementalProjection",projection)],"body":require(compare("eq",get(var("supplementalProjection"),"/shape"),con(json!([1,slots,width]))),one_decode,"actual-supplemental-reference-layout")}));
    let eligible=json!({"op":"and","items":[compare("gt",count(extra.clone()),con(json!(0))),compare("ne",var("fullCorrespondenceSchema"),con(Value::Null)),
        compare("ne",var("leadingCorrespondenceSchema"),con(Value::Null))]});
    let supplemental=maybe(eligible.clone(),json!({"op":"geometry.refine-reference-correspondence","asset":var("referenceIncumbent"),"references":all.clone(),
        "decoded":record(json!({"schema":con(json!("asterion.e03-paged-correspondence/1")),"leadingCount":count(refs.clone()),
            "leading":var("leadingReferenceCorrespondence"),"supplemental":extra_pages}))}),unresolved.clone());
    let selected_supplemental=improved(var("supplementalReferenceRefinement"));
    let paged_result=json!({"op":"let","bindings":[
        binding("baseReferenceRefinement",base_refined.clone()),
        binding("referenceIncumbent",maybe(improved(var("baseReferenceRefinement")),get(var("baseReferenceRefinement"),"/asset"),asset.clone())),
        binding("supplementalReferenceRefinement",supplemental)],
        "body":{"op":"merge","replace":true,"args":[maybe(selected_supplemental.clone(),var("supplementalReferenceRefinement"),var("baseReferenceRefinement")),
            record(json!({"supplementalOutcome":record(json!({"attempted":con(json!(true)),"selected":selected_supplemental.clone(),
                "state":get(var("supplementalReferenceRefinement"),"/state"),
                "observation":maybe(selected_supplemental.clone(),con(Value::Null),json!({"op":"merge","replace":true,"args":[var("supplementalReferenceRefinement"),con(json!({"asset":null}))]}))}))}))]}});
    let selected_extra=json!({"op":"get","value":var("referenceRefinement"),"path":"/supplementalOutcome/selected","default":con(json!(false))});
    let refinement=json!({"op":"let","bindings":[
        binding("leadingReferenceCorrespondence",maybe(compare("ne",var("leadingCorrespondenceSchema"),con(Value::Null)),decode,con(Value::Null)))],
        "body":maybe(eligible,paged_result,base_refined)});
    let ordered=vec![
        binding("supplementalVisualReferences",extra_input),binding("allRefinementReferences",concat(vec![refs.clone(),extra.clone()])),
        binding("referenceCorrespondenceSchema",base_schema),binding("fullCorrespondenceSchema",maybe(compare("gt",count(extra.clone()),con(json!(0))),full_schema,con(Value::Null))),
        binding("leadingCorrespondenceSchema",maybe(compare("ne",var("referenceCorrespondenceSchema"),con(Value::Null)),var("referenceCorrespondenceSchema"),
            maybe(compare("ne",var("fullCorrespondenceSchema"),con(Value::Null)),leading_schema,con(Value::Null)))),
        binding("referenceRefinement",refinement),
        binding("refinementReferences",maybe(selected_extra,all.clone(),refs.clone())),
        binding("proposed_asset",maybe(improved(var("referenceRefinement")),get(var("referenceRefinement"),"/asset"),asset))];
    rows.splice(position..position,ordered);
    let export=rows.iter().position(|v|v["name"]=="encoded_output").ok_or("E_MODEL: actual generated texture before GLB export")?;
    let source_texture=maybe(json!({"op":"and","items":[var("texture_active"),compare("eq",get(var("referenceRefinement"),"/state"),con(json!("reference-reprojection-improved-candidate")))]}),
        json!({"op":"geometry.refine-reference-texture","asset":var("asset"),"references":var("refinementReferences"),"sources":get(var("referenceRefinement"),"/textureSources")}),con(Value::Null));
    rows.insert(export,binding("sourceTextureRefinement",source_texture));
    rows.insert(export+1,binding("asset",maybe(compare("ne",var("sourceTextureRefinement"),con(Value::Null)),get(var("sourceTextureRefinement"),"/asset"),var("asset"))));
    // The construction already retains the selected complete mesh. Do not
    // duplicate it in the source-bound geometric evaluation evidence.
    let receipt=json!({"op":"merge","replace":true,"args":[var("referenceRefinement"),con(json!({"asset":null}))]});
    fn retain(v:&mut Value,receipt:&Value)->bool{
        if let Some(fields)=v.get_mut("fields").and_then(Value::as_object_mut){if fields.contains_key("surfaceProducer")&&fields.contains_key("surfacePreparation"){
            fields.insert("acquiredReferenceRefinement".into(),receipt.clone());
            fields.insert("supplementalReferenceObservation".into(),record(json!({"sourceCount":count(var("supplementalVisualReferences")),
                "actualRefinementAttempted":json!({"op":"get","value":var("referenceRefinement"),"path":"/supplementalOutcome/attempted","default":con(json!(false))}),
                "actualRefinementSelected":json!({"op":"get","value":var("referenceRefinement"),"path":"/supplementalOutcome/selected","default":con(json!(false))}),
                "actualRefinementState":json!({"op":"get","value":var("referenceRefinement"),"path":"/supplementalOutcome/state","default":con(json!("not-requested-or-eligible"))}),
                "sourceUses":map(var("supplementalVisualReferences"),"supplementalSource",get(var("supplementalSource"),"/source")),
                "independentGeometryVerified":con(json!(false))})));
            fields.insert("sourceTextureDetail".into(),json!({"op":"if","condition":compare("ne",var("sourceTextureRefinement"),con(Value::Null)),"then":get(var("sourceTextureRefinement"),"/receipt"),"else":con(Value::Null)}));return true;}}
        match v{Value::Array(a)=>a.iter_mut().any(|r|retain(r,receipt)),Value::Object(o)=>o.values_mut().any(|r|retain(r,receipt)),_=>false}
    }
    if !retain(program,&receipt){return Err("E_MODEL: actual correspondence output receipt binding".into());}Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn ordinary_decoder_binds_real_reference_head_and_keeps_depth_slots_unobserved()->Result<()>{
        let source=json!({"inputs":{"media":{"shape":[1,4,128,128]}},"nodes":[{"id":"imageFeatures","shape":[1,256,128]}],"outputs":{"context":"imageFeatures"}});
        let mut controller=json!({"body":{"bindings":[
            binding("surface_context",record(json!({"shape":con(json!([1,2240,128])),"values":concat(vec![get(var("encoded"),"/context/values"),repeat(con(json!(262144)),0.)])}))),
            binding("surface_mask",record(json!({"shape":con(json!([1,1,1,2240])),"values":concat(vec![get(var("encoded"),"/mask/values"),repeat(con(json!(2048)),0.)])})))],
            "body":record(json!({"surfaceProducer":con(json!("producer")),"surfacePreparation":con(json!("native"))}))}});
        let mut contract=json!({"inputs":{}});
        let training=json!({"nodes":[{"op":"constant","shape":[1,4,1,128],"attrs":{"values":vec![0.25;512]}}]});
        wire(&mut controller,&source,&training,&json!({"references":{"maximum_views":4}}),&mut contract)?;
        assert_eq!(contract["inputs"]["canonicalReferences"]["shape"][0]["maximum"],4);
        let bindings=controller["body"]["bindings"].as_array().unwrap();
        assert_eq!(bindings[0]["name"],"canonicalVisualReferences");
        assert!(bindings[1].to_string().contains("geometry-acquired:geometry-production/reference-fields"));
        assert_eq!(bindings[2]["value"]["fields"]["shape"]["value"],json!([1,2240,128]));
        assert_eq!(bindings[3]["value"]["fields"]["shape"]["value"],json!([1,1,1,2240]));
        // With four actual views exactly 1024 reference positions become
        // visible, the other 1024 reserved depth positions remain masked.
        assert_eq!(bindings[3].pointer("/value/fields/values/args/1/count/args/1/value"),Some(&json!(256)));
        assert_eq!(bindings[3].pointer("/value/fields/values/args/2/count/args/0/value"),Some(&json!(2048)));
        assert_eq!(controller.pointer("/body/body/fields/canonicalAppearanceReferences/fields/worldCalibrationClaimed/value"),Some(&json!(false)));
        Ok(())
    }
}
