//! User-directed relative pace and acquired stress emphasis at the native
//! performance duration tensor, before timeline and learned acoustic flow.
//! No fabricated emotion label, speaker identity or waveform retiming.
use crate::Result;
use serde_json::{json,Value};
pub(crate) const POLICY:&str="asterion.voice-learned-delivery-control/1";
pub(crate) const ACOUSTIC_STRESS_POLICY:&str="asterion.voice-acquired-acoustic-stress/1";
pub(crate) const BALANCED_CLOCK_POLICY:&str="asterion.voice-balanced-delivery-clock/1";
pub(crate) fn input()->Value{
    json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceDelivery","default":{"op":"const","value":null}})
}
pub(crate) fn verify(value:&Value)->Result<()>{
    if value.as_object().is_none_or(|o|o.len()!=3)||value["policy"]!=POLICY||
        value["pace"].as_f64().is_none_or(|v|!v.is_finite()||v<=0.)||
        value["emphasis"].as_f64().is_none_or(|v|!v.is_finite()||!(0.0..=1.0).contains(&v)){
        return Err("E_TYPE: actual relative Voice delivery controls".into())
    }Ok(())
}
fn named(name:&str)->Value{json!({"op":"var","name":name})}
fn get(value:Value,path:&str)->Value{json!({"op":"get","value":value,"path":path})}
fn constant(value:Value)->Value{json!({"op":"const","value":value})}
fn arithmetic(operator:&str,args:Vec<Value>)->Value{json!({"op":"arithmetic","operator":operator,"args":args})}
fn compare(operator:&str,args:Vec<Value>)->Value{json!({"op":"compare","operator":operator,"numeric":"exact-real","args":args})}
fn at(value:Value,key:Value)->Value{json!({"op":"at","value":value,"key":key})}
fn stress_for(index:Value)->Value{
    let stress_candidate=json!({"op":"get","value":at(get(named("pronunciation"),"/units"),index.clone()),"path":"/stress",
        "default":constant(json!(0.5))});
    let stress=json!({"op":"if","condition":named("manual"),"then":constant(json!(0.5)),
        "else":{"op":"let","bindings":[{"name":"deliveryStress","value":stress_candidate}],
            "body":{"op":"if","condition":{"op":"get","path":"/matched","value":{"op":"match","pattern":{"$type":"number","$var":"stress"},"value":named("deliveryStress")}},
                "then":arithmetic("max",vec![constant(json!(0.)),arithmetic("min",vec![constant(json!(1.)),named("deliveryStress")])]),
                "else":constant(json!(0.5))}}});
    stress
}
fn integer(operator:&str,args:Vec<Value>)->Value{json!({"op":"integer","operator":operator,"args":args})}
/// Adjust the actual acquired waveform conditioning, not a post-hoc
/// synthesis filter or a fabricated pronunciation. Only known physical
/// amplitude coordinates participate; pitch, periodicity and relative
/// spectra remain byte-for-byte predicted. Old signed editions keep bind().
pub(crate) fn bind_acoustic_stress(program:&mut Value,capacity:usize,width:usize)->Result<()>{
    if width<8||capacity==0{return Err("E_MODEL: acquired Voice acoustic stress dimensions".into())}
    let count=capacity.checked_mul(width).ok_or("E_LIMIT: Voice acoustic stress extent")?;
    let performance=program["body"]["value"]["bindings"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["name"]=="performance"))
        .ok_or("E_MODEL: acquired Voice acoustic stress binding")?;
    let fields=performance.pointer_mut("/value/body/else/value/args/1/fields").and_then(Value::as_object_mut)
        .ok_or("E_MODEL: existing exact Voice delivery adjustment")?;
    if !fields.contains_key("duration")||fields.contains_key("acoustic"){return Err("E_MODEL: detached acoustic stress adjustment".into())}
    let acoustic=get(named("deliveryPrediction"),"/acoustic");
    let values=get(acoustic.clone(),"/values");let index=named("stressFeature");
    let phone=integer("div",vec![index.clone(),constant(json!(width))]);
    let column=integer("rem",vec![index.clone(),constant(json!(width))]);
    let original=named("stressObserved");
    let emphasis=get(input(),"/emphasis");
    let signed=json!({"op":"or","items":[compare("eq",vec![column.clone(),constant(json!(2))]),compare("eq",vec![column.clone(),constant(json!(6))])]});
    let amplitudes=json!({"op":"or","items":[
        compare("lt",vec![column.clone(),constant(json!(2))]),signed.clone(),
        {"op":"and","items":[compare("ge",vec![column.clone(),constant(json!(8))]),compare("le",vec![column.clone(),constant(json!(11))])]},
        compare("eq",vec![column.clone(),constant(json!(13))]),
        {"op":"and","items":[compare("ge",vec![column.clone(),constant(json!(16))]),compare("lt",vec![column.clone(),constant(json!(64))])]}
    ]});
    let lower=json!({"op":"if","condition":signed,"then":constant(json!(-1.)),"else":constant(json!(0.))});
    let gain_phone=named("stressPhone");
    let peak=at(values.clone(),integer("add",vec![integer("mul",vec![gain_phone.clone(),constant(json!(width))]),constant(json!(1))]));
    let requested=arithmetic("add",vec![constant(json!(1.)),arithmetic("mul",vec![constant(json!(0.5)),emphasis.clone(),
        arithmetic("sub",vec![stress_for(gain_phone.clone()),constant(json!(0.5))])])]);
    let gain=json!({"op":"let","bindings":[{"name":"stressPeak","value":peak},{"name":"stressGain","value":requested}],
        "body":{"op":"if","condition":{"op":"and","items":[compare("gt",vec![named("stressPeak"),constant(json!(0.))]),
            compare("le",vec![named("stressPeak"),constant(json!(1.))])]},
            "then":arithmetic("min",vec![named("stressGain"),arithmetic("div",vec![constant(json!(1.)),named("stressPeak")])]),
            "else":named("stressGain")}});
    let gains=json!({"op":"map","value":{"op":"range","start":constant(json!(0)),"end":constant(json!(capacity))},
        "itemName":"stressPhone","body":{"op":"if","condition":compare("lt",vec![gain_phone,json!({"op":"length","value":named("ids")})]),
            "then":gain,"else":constant(json!(1.))}});
    let adjusted=arithmetic("max",vec![lower.clone(),arithmetic("min",vec![constant(json!(1.)),arithmetic("mul",vec![original.clone(),at(named("acousticStressGains"),phone.clone())])])]);
    let mapped=json!({"op":"map","value":values,
        "itemName":"stressObserved","indexName":"stressFeature","body":{"op":"if","condition":{"op":"and","items":[
            compare("lt",vec![phone,json!({"op":"length","value":named("ids")})]),amplitudes,
            compare("ge",vec![original.clone(),lower]),compare("le",vec![original.clone(),constant(json!(1.))])]},
            "then":adjusted,"else":original}});
    fields.insert("acoustic".into(),json!({"op":"if","condition":{"op":"or","items":[named("manual"),compare("eq",vec![emphasis,constant(json!(0.))])]},
        "then":acoustic.clone(),"else":{"op":"assert","code":"exact-voice-acoustic-stress-shape",
            "condition":{"op":"and","items":[{"op":"compare","operator":"eq","args":[get(acoustic.clone(),"/shape"),constant(json!([1,capacity,width]))]},compare("eq",vec![json!({"op":"length","value":get(acoustic.clone(),"/values")}),constant(json!(count))])]},
            "value":{"op":"let","bindings":[{"name":"acousticStressGains","value":gains}],
                "body":{"op":"merge","replace":true,"args":[acoustic,{"op":"record","fields":{"values":mapped}}]}}}}));
    Ok(())
}
/// Select a new exact-clock controller only on newly emitted editions.
/// All learned timing and stress inputs come from existing actual bindings.
pub(crate) fn bind_balanced_clock(program:&mut Value,hop:u64,maximum:u64)->Result<()>{
    if hop==0||maximum==0{return Err("E_CLOCK: actual learned Voice extent".into())}
    let performance=program["body"]["value"]["bindings"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["name"]=="performance"))
        .ok_or("E_MODEL: acquired Voice pace binding")?;
    let values=performance.pointer_mut("/value/body/else/value/args/1/fields/duration/args/1/fields/values")
        .ok_or("E_MODEL: existing Voice duration adjustment")?;
    if values["op"]!="map"{return Err("E_MODEL: detached existing Voice duration map".into())}
    let stress=json!({"op":"map","value":{"op":"range","start":constant(json!(0)),"end":{"op":"length","value":named("ids")}},
        "itemName":"balancedPhone","body":stress_for(named("balancedPhone"))});
    *values=json!({"op":"voice.balance-delivery-clock","request":{"op":"record","fields":{
        "durations":get(named("deliveryPrediction"),"/duration/values"),"stress":stress,
        "pace":get(input(),"/pace"),"emphasis":get(input(),"/emphasis"),
        "hop":constant(json!(hop)),"maximum":constant(json!(maximum))}}});
    Ok(())
}
pub(crate) fn bind(program:&mut Value,capacity:usize)->Result<()>{
    if capacity==0{return Err("E_MODEL: actual Voice phone capacity".into())}
    let rows=program["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: Voice delivery bindings")?;
    let performance=rows.iter_mut().find(|row|row["name"]=="performance").ok_or("E_MODEL: acquired Voice performance binding")?;
    let raw=performance["value"].take();
    let control=input();
    let duration=get(named("deliveryPrediction"),"/duration");
    let values=get(duration.clone(),"/values");
    let pace=get(control.clone(),"/pace");
    let emphasis=get(control.clone(),"/emphasis");
    let index=named("deliveryPhoneIndex");
    let stress=stress_for(index.clone());
    let original=at(values.clone(),index.clone());
    let factor=json!({"op":"if","condition":compare("eq",vec![emphasis.clone(),constant(json!(0.))]),"then":constant(json!(1.)),
        "else":arithmetic("add",vec![constant(json!(1.)),arithmetic("mul",vec![emphasis.clone(),
            arithmetic("sub",vec![stress,constant(json!(0.5))])])])});
    let adjusted=arithmetic("div",vec![arithmetic("mul",vec![original.clone(),factor]),pace.clone()]);
    // Padded slots retain their exact acquired values. The learned
    // pronunciation's stress only influences actual articulated phones.
    let mapped=json!({"op":"map","value":{"op":"range","start":constant(json!(0)),"end":constant(json!(capacity))},
        "itemName":"deliveryPhoneIndex","body":{"op":"if","condition":compare("lt",vec![index,json!({"op":"length","value":named("ids")})]),
            "then":adjusted,"else":original}});
    let corrected=json!({"op":"merge","replace":true,"args":[named("deliveryPrediction"),{"op":"record","fields":{
        "duration":{"op":"merge","replace":true,"args":[duration,{"op":"record","fields":{"values":mapped}}]}}}]});
    performance["value"]=json!({"op":"let","bindings":[{"name":"deliveryPrediction","value":raw}],
        "body":{"op":"if","condition":{"op":"or","items":[named("singing"),compare("eq",vec![control,constant(Value::Null)])]},
            "then":named("deliveryPrediction"),"else":{"op":"assert","code":"positive-actual-voice-delivery",
                "condition":{"op":"and","items":[compare("gt",vec![pace,constant(json!(0.))]),
                    compare("ge",vec![emphasis.clone(),constant(json!(0.))]),compare("le",vec![emphasis,constant(json!(1.))])]},
                "value":corrected}}});
    // Both the exact planner and waveform controller use the adjusted
    // duration binding. Singing score's exact authored clock is untouched.
    Ok(())
}
#[cfg(test)]
mod tests{
 use super::*;
 #[test]fn new_balanced_clock_replaces_only_existing_duration_map_in_both_templates()->Result<()>{
    for raw in [include_str!("bootstrap_voice.json"),include_str!("bootstrap_voice_identity.json")]{
        let root:Value=serde_json::from_str(raw)?;let mut program=root["window"].clone();
        bind(&mut program,32)?;let old=program.clone();
        bind_balanced_clock(&mut program,160,10000)?;
        let a=old["body"]["value"]["bindings"].as_array().unwrap();let z=program["body"]["value"]["bindings"].as_array().unwrap();
        for(x,y)in a.iter().zip(z){
            if x["name"]!="performance"{assert_eq!(x,y)}else{
                let mut restored=y.clone();
                let pointer="/value/body/else/value/args/1/fields/duration/args/1/fields/values";
                assert_eq!(restored.pointer(pointer).unwrap()["op"],"voice.balance-delivery-clock");
                *restored.pointer_mut(pointer).unwrap()=x.pointer(pointer).unwrap().clone();
                assert_eq!(x,&restored);
            }
        }
        assert!(bind_balanced_clock(&mut program,160,10000).is_err());
    }Ok(())
 }
 #[test]fn acoustic_stress_preserves_existing_duration_and_all_other_actual_template_bindings()->Result<()>{
    for raw in [include_str!("bootstrap_voice.json"),include_str!("bootstrap_voice_identity.json")]{
        let template:Value=serde_json::from_str(raw)?;let mut program=template["window"].clone();
        bind(&mut program,32)?;let prior=program.clone();bind_acoustic_stress(&mut program,32,128)?;
        let a=prior["body"]["value"]["bindings"].as_array().unwrap();
        let z=program["body"]["value"]["bindings"].as_array().unwrap();
        for (x,y)in a.iter().zip(z){
            if x["name"]!="performance"{assert_eq!(x,y)}else{
                let mut stripped=y.clone();
                stripped.pointer_mut("/value/body/else/value/args/1/fields").unwrap().as_object_mut().unwrap().remove("acoustic");
                assert_eq!(x,&stripped);
            }
        }
        assert!(bind_acoustic_stress(&mut program,32,128).is_err());
    }Ok(())
 }
 #[test]fn actual_native_stress_projection_changes_only_amplitude_and_preserves_headroom()->Result<()>{
    let root:Value=serde_json::from_str(include_str!("bootstrap_voice.json"))?;
    let mut template=root["window"].clone();bind(&mut template,3)?;bind_acoustic_stress(&mut template,3,96)?;
    let performance=template["body"]["value"]["bindings"].as_array().unwrap().iter().find(|v|v["name"]=="performance").unwrap();
    let expression=performance.pointer("/value/body/else/value/args/1/fields/acoustic").unwrap();
    let mut baseline=vec![0.25;288];baseline[1]=0.96;baseline[97]=0.4;
    let run=|emphasis:f64,manual:bool|->Result<Value>{
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":{"op":"let","bindings":[
                {"name":"deliveryPrediction","value":constant(json!({"acoustic":{"shape":[1,3,96],"values":baseline}}))},
                {"name":"pronunciation","value":constant(json!({"units":[{"stress":1.},{"stress":0.}]}))},
                {"name":"ids","value":constant(json!([1,2]))},{"name":"manual","value":constant(json!(manual))}],
                "body":expression}});
        let input=json!({"voiceDelivery":{"policy":POLICY,"pace":1.,"emphasis":emphasis}});
        let stop=std::sync::atomic::AtomicBool::new(false);let mut b=crate::operative::Budget::new(crate::operative::Limits::default(),&stop);
        crate::native_program::execute(&program,&input,&mut b,&mut|_,_,_,_|Err("no effects".into()))
    };
    let out=run(1.,false)?;let rows=out["values"].as_array().unwrap();
    assert!((rows[0].as_f64().unwrap()-0.25/0.96).abs()<1e-12);
    assert_eq!(rows[1].as_f64().unwrap(),1.);
    assert_eq!(rows[96].as_f64().unwrap(),0.1875);
    for col in [3,4,5,7,12,14,15,64,72,95]{
        assert_eq!(rows[col],baseline[col]);assert_eq!(rows[96+col],baseline[96+col]);
    }
    assert_eq!(&rows[192..],&baseline[192..].iter().map(|v|json!(v)).collect::<Vec<_>>());
    assert_eq!(run(0.,false)?["values"],json!(baseline));assert_eq!(run(1.,true)?["values"],json!(baseline));Ok(())
 }
 #[test]fn learned_performance_binding_changes_before_both_clock_and_flow_and_preserves_score(){
    for raw in [include_str!("bootstrap_voice.json"),include_str!("bootstrap_voice_identity.json")]{
        let original:Value=serde_json::from_str(raw).unwrap();
        let mut program=original["window"].clone();let before=program.clone();
        bind(&mut program,32).unwrap();
        let a=before["body"]["value"]["bindings"].as_array().unwrap();
        let z=program["body"]["value"]["bindings"].as_array().unwrap();
        for (x,y) in a.iter().zip(z){
            if x["name"]!="performance"{assert_eq!(x,y)}
            else{
                assert_eq!(y["value"]["bindings"][0]["value"],x["value"]);
                assert_eq!(y["value"]["body"]["condition"]["items"][0],named("singing"));
            }
        }
    }
 }
}
