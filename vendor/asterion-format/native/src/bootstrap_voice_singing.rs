//! Grammar lowering for the actual acquired score/alignment sequence heads.
//! Uses the enrolled literal source language, not an external composer.
use super::*;
pub(super) fn decoder(role:&str,graph:Value,src:&Value,tokenizer:&Value)->Result<Value>{
    let profile=&src["voiceProfile"];let tokens=dimension(&profile["token_capacity"])?;let phones=dimension(&profile["phone_capacity"])?;
    let rate=dimension(&src["ownedArchitecture"]["sample_rate"])?;let text_limit=dimension(&profile["context_capacity"])?;
    let integer=json!({"type":"integer","minimum":0,"maximum":9_007_199_254_740_991u64,"maxDigits":16});
    let positive=json!({"type":"integer","minimum":1,"maximum":9_007_199_254_740_991u64,"maxDigits":16});
    let clock=json!({"type":"object","additionalProperties":false,"required":["numerator","denominator"],"properties":{"numerator":integer,"denominator":positive}});
    let position=json!({"type":"integer","minimum":0,"maximum":text_limit,"maxDigits":20});
    let literal=json!({"type":"string","minLength":1,"maxLength":tokens});let unit=json!({"type":"number","minimum":0,"maximum":1,"maxDigits":12});
    let schema=if role=="singing-score"{json!({"type":"object","additionalProperties":false,"required":["kind","notes"],"properties":{"kind":{"enum":["singing"]},
        "notes":{"type":"array","minItems":1,"maxItems":phones,"items":{"type":"object","additionalProperties":false,"required":["id","start","duration","frequency_hz","text_start","text_end","register","effort","dynamics"],"properties":{
            "id":literal,"start":clock,"duration":clock,"frequency_hz":{"type":"number","minimum":1,"maximum":rate/2,"maxDigits":12},
            "text_start":position,"text_end":position,"register":literal,"effort":unit,"dynamics":unit}}}}})
    }else if role=="singing-alignment"{json!({"type":"object","additionalProperties":false,"required":["segments"],"properties":{"segments":{"type":"array","minItems":1,"maxItems":phones,
        "items":{"type":"object","additionalProperties":false,"required":["phone_index","note_id","weight"],"properties":{"phone_index":{"type":"integer","minimum":0,"maximum":phones-1,"maxDigits":20},"note_id":literal,
        "weight":{"type":"number","minimum":0.000000000001,"maxDigits":12}}}}}})}else{return Err("E_MODEL: acquired original singing planning role".into())};
    let mut policy=json!({"beam_width":4,"max_tokens":tokens,"max_grammar_states":32768,"plausibility_log_margin":4.0,"max_interpretations":4});
    policy["revision"]=json!(hash(&serde_json::to_vec(&policy)?));
    Ok(json!({"version":1,"origin":"asterion-developed","numerical_policy":"strict-reference-v1","tokenizer":tokenizer,"token_input":"tokens","logits_output":"logits","schema":schema,"policy":policy,
        "context_inputs":{"native":"context_tensor","native_mask":"context_mask"},"forward":graph}))
}
