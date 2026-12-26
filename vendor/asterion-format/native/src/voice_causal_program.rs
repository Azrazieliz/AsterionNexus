//! Lower causal Voice context into the existing acquired acoustic realization
//! port. The phonetic plan and learned current performance remain unchanged;
//! selected Character/Artist physical realization bypasses this free branch.
use crate::Result;
use serde_json::{json,Value};

pub(super) fn input()->Value{
    json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceContinuity","default":{"op":"const","value":null}})
}
pub(super) fn rows_input()->Value{
    json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceCausalRows","default":{"op":"const","value":null}})
}
pub(super) fn bind(program:&mut Value,capacity:usize,width:usize)->Result<()>{bind_width(program,capacity,width,8)}
pub(super) fn bind_width(program:&mut Value,capacity:usize,width:usize,coordinates:usize)->Result<()>{
    if !matches!(coordinates,8|16)||width<coordinates||capacity==0{return Err("E_MODEL: causal Voice conditioning dimensions".into());}
    let count=capacity.checked_mul(width).ok_or("E_LIMIT: causal Voice conditioning dimensions")?;
    fn patch(value:&mut Value,count:usize,width:usize,coordinates:usize)->usize{
        let old=json!({"op":"get","path":"/acoustic","value":{"op":"var","name":"performance"}});
        if let Some(fields)=value.as_object_mut(){
            if fields.get("identity")==Some(&old){
                let prior=input();
                let index=json!({"op":"var","name":"causalIndex"});
                let column=json!({"op":"integer","operator":"rem","args":[index,{"op":"const","value":width}]});
                // Replace only the explicitly admitted continuity
                // coordinates (eight historically, sixteen for the short-tail
                // curriculum). Additional specialist features from the
                // current performance remain present on wider architectures.
                let fallback=json!({
                    "op":"if","condition":{"op":"compare","operator":"eq","args":[prior,{"op":"const","value":null}]},
                    "then":old,"else":{"op":"assert","code":"actual-causal-voice-coordinate-count",
                        "condition":{"op":"compare","operator":"eq","args":[{"op":"length","value":prior},{"op":"const","value":coordinates}]},
                        "value":{"op":"record","fields":{"shape":{"op":"get","path":"/shape","value":old},
                            "values":{"op":"map","value":{"op":"range","start":{"op":"const","value":0},"end":{"op":"const","value":count}},
                                "itemName":"causalIndex","body":{"op":"if",
                                    "condition":{"op":"compare","operator":"lt","numeric":"exact-real","args":[column,{"op":"const","value":coordinates}]},
                                    "then":{"op":"at","value":prior,"key":column},
                                    "else":{"op":"at","value":{"op":"get","path":"/values","value":old},"key":index}}}}}}});
                // New controller accepts actual per-phone causal rows measured
                // by the native production wrapper from a first rendered take.
                // Null rows retain prior-phrase/learned fallback continuity.
                let rows=rows_input();
                let row=json!({"op":"at","value":rows,"key":{"op":"integer","operator":"div","args":[index,{"op":"const","value":width}]}});
                let expected=json!({"op":"const","value":count/width});
                fields.insert("identity".into(),json!({"op":"if","condition":{"op":"compare","operator":"eq","args":[rows,{"op":"const","value":null}]},
                    "then":fallback,"else":{"op":"assert","code":"exact-voice-causal-row-capacity","condition":{"op":"compare","operator":"eq","args":[{"op":"length","value":rows},expected]},
                    "value":{"op":"let","bindings":[{"name":"causalFallback","value":fallback}],"body":{"op":"record","fields":{
                        "shape":{"op":"get","path":"/shape","value":old},"values":{"op":"map","value":{"op":"range","start":{"op":"const","value":0},"end":{"op":"const","value":count}},
                            "itemName":"causalIndex","body":{"op":"if","condition":{"op":"compare","operator":"lt","numeric":"exact-real","args":[column,{"op":"const","value":coordinates}]},
                                "then":{"op":"if","condition":{"op":"compare","operator":"eq","args":[row,{"op":"const","value":null}]},
                                     "then":{"op":"at","value":{"op":"get","path":"/values","value":{"op":"var","name":"causalFallback"}},"key":index},
                                     "else":{"op":"assert","code":"exact-voice-causal-phone-coordinates","condition":{"op":"compare","operator":"eq","args":[{"op":"length","value":row},{"op":"const","value":coordinates}]},
                                         "value":{"op":"at","value":row,"key":column}}},
                                "else":{"op":"at","value":{"op":"get","path":"/values","value":{"op":"var","name":"causalFallback"}},"key":index}}}}}}}}));
                return 1;
            }
            return fields.values_mut().map(|z|patch(z,count,width,coordinates)).sum()
        }
        if let Some(rows)=value.as_array_mut(){return rows.iter_mut().map(|z|patch(z,count,width,coordinates)).sum();}
        0
    }
    if patch(program,count,width,coordinates)!=1{return Err("E_MODEL: exact free Voice continuity binding".into());}
    let fields=program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields")
        .filter(|f|f.is_object()).ok_or("E_MODEL: Voice causal provenance")?;
    fields["causalVoiceContinuity"]=input();
    fields["causalVoiceRows"]=rows_input();
    Ok(())
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn both_actual_templates_bind_only_free_realization_not_phonology_or_timing()->Result<()>{
        for raw in [include_str!("bootstrap_voice.json"),include_str!("bootstrap_voice_identity.json")]{
            let template:Value=serde_json::from_str(raw)?;
            let original=template["window"].clone();
            let mut program=original.clone();
            bind(&mut program,32,16)?;
            let a=original["body"]["value"]["bindings"].as_array().unwrap();
            let z=program["body"]["value"]["bindings"].as_array().unwrap();
            for (x,y) in a.iter().zip(z){
                if matches!(x["name"].as_str(),Some("brief"|"pronunciation"|"ids"|"phones"|"performance"|"timeline")){assert_eq!(x,y);}
            }
            assert_eq!(program.pointer("/body/value/body/body/fields/objects/items/1/fields/payload/fields/causalVoiceContinuity"),Some(&input()));
            assert_eq!(program.pointer("/body/value/body/body/fields/objects/items/1/fields/payload/fields/causalVoiceRows"),Some(&rows_input()));
            let text=serde_json::to_string(&program)?;
            assert!(text.contains("actual-causal-voice-coordinate-count")&&text.contains("causalIndex"));
            assert!(bind(&mut program,32,16).is_err());
            let mut expanded=original.clone();bind_width(&mut expanded,32,32,16)?;
            let text=serde_json::to_string(&expanded)?;
            assert!(text.contains("\"code\":\"actual-causal-voice-coordinate-count\"")&&text.contains("\"value\":16"));
            for (x,y) in a.iter().zip(expanded["body"]["value"]["bindings"].as_array().unwrap()){
                if matches!(x["name"].as_str(),Some("brief"|"pronunciation"|"ids"|"phones"|"performance"|"timeline")){assert_eq!(x,y);}
            }
        }
        Ok(())
    }
}
