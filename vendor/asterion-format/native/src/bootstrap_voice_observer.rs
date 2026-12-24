//! Acquired speech transcription over one exact acoustic input window.
//! This graph never receives a requested transcript or an evaluator target.
use super::*;

pub(super) fn decoder(graph:Value,src:&Value,tokenizer:&Value)->Result<Value>{
    let profile=&src["voiceProfile"];
    let tokens=dimension(&profile["token_capacity"])?;
    let frames=dimension(&profile["extent"][0])?;
    let confidence=json!({"type":"number","minimum":0,"maximum":1,"maxDigits":12});
    let samples=json!({"type":"integer","minimum":0,"maximum":frames,"maxDigits":20});
    let characters=json!({"type":"integer","minimum":0,"maximum":tokens,"maxDigits":20});
    let schema=json!({"type":"object","additionalProperties":false,
        "required":["text","language","uncertainty","events"],"properties":{
            "text":{"type":"string","minLength":1,"maxLength":tokens},
            "language":{"type":"string","minLength":1,"maxLength":tokens},"uncertainty":confidence,
            "events":{"type":"array","minItems":1,"maxItems":tokens,"items":{
                "type":"object","additionalProperties":false,
                "required":["kind","startSample","endSample","startCharacter","endCharacter","uncertainty"],
                "properties":{"kind":{"enum":["speech","singing","music","noise","silence","unknown"]},
                    "startSample":samples,"endSample":samples,"startCharacter":characters,"endCharacter":characters,
                    "uncertainty":confidence}}}}});
    let mut policy=json!({"beam_width":4,"max_tokens":tokens,"max_grammar_states":32768,
        "plausibility_log_margin":4.0,"max_interpretations":4});
    policy["revision"]=json!(hash(&serde_json::to_vec(&policy)?));
    Ok(json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1",
        "tokenizer":tokenizer,"token_input":"tokens","logits_output":"logits","schema":schema,"policy":policy,
        "context_inputs":{"native":"context_tensor","native_mask":"context_mask"},"forward":graph}))
}

fn input(path:&str)->Value{json!({"op":"input","path":path})}
fn constant(v:Value)->Value{json!({"op":"const","value":v})}
fn variable(name:&str)->Value{json!({"op":"var","name":name})}
fn record(fields:Value)->Value{json!({"op":"record","fields":fields})}
fn get(value:Value,path:&str)->Value{json!({"op":"get","value":value,"path":path})}
fn compare(operator:&str,left:Value,right:Value)->Value{json!({"op":"compare","operator":operator,"numeric":"exact-real","args":[left,right]})}
fn invoke(namespace:&str,id:&Value,inputs:Value)->Value{
    json!({"op":"native.invoke","request":record(json!({
        "namespace":constant(json!(namespace)),"revision":constant(json!("self")),
        "operation":constant(id.clone()),"inputs":inputs}))})
}
pub(super) fn program(src:&Value,refs:&Value,namespace:&str)->Result<Value>{
    let frames=dimension(&src["voiceProfile"]["extent"][0])?;
    let channels=dimension(&src["ownedArchitecture"]["input_channels"])?;
    let levels=src["ownedArchitecture"]["codec_widths"].as_array().filter(|v|!v.is_empty()&&v.len()<=16)
        .ok_or("E_MODEL: acquired acoustic feature hierarchy")?.len();
    let factor=1u64<<(levels*2);
    let extent=frames.div_ceil(factor);
    let clock=dimension(&src["ownedArchitecture"]["sample_rate"])?;
    let media=input("/media");
    let valid=input("/validFrames");
    let feature_index=json!({"op":"integer","operator":"mul","args":[variable("i"),constant(json!(factor))]});
    let mask=record(json!({"shape":constant(json!([1,1,1,extent])),
        "values":{"op":"map","value":{"op":"range","start":constant(json!(0)),"end":constant(json!(extent))},
        "itemName":"i","body":{"op":"if","condition":compare("lt",feature_index,valid.clone()),
            "then":constant(json!(1)),"else":constant(json!(0))}}}));
    let body=json!({"op":"assert","code":"observed-acoustic-window-clock","condition":{"op":"and","items":[
        compare("eq",get(media.clone(),"/shape"),constant(json!([1,channels,frames]))),
        compare("gt",valid.clone(),constant(json!(0))),compare("le",valid.clone(),constant(json!(frames)))]},
        "value":{"op":"let","bindings":[
            {"name":"acoustic","value":get(invoke(namespace,&refs["speech-context"],record(json!({"media":media}))),"/result/outputs/context")},
            {"name":"mask","value":mask},
            {"name":"decoded","value":get(invoke(namespace,&refs["speech-transcription"],
                record(json!({"context_tensor":variable("acoustic"),"context_mask":variable("mask")}))),"/result")}
        ],"body":record(json!({"complete":get(variable("decoded"),"/complete"),"candidates":get(variable("decoded"),"/values"),
            "sampleRate":constant(json!(clock)),"validFrames":valid,"claimsIndependentAcceptance":constant(json!(false))}))}});
    Ok(json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body}))
}
