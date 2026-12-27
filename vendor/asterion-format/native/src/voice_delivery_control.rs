//! User-directed relative pace and acquired stress emphasis at the native
//! performance duration tensor, before timeline and learned acoustic flow.
//! No fabricated emotion label, speaker identity or waveform retiming.
use crate::Result;
use serde_json::{json,Value};
pub(crate) const POLICY:&str="asterion.voice-learned-delivery-control/1";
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
    let stress_candidate=json!({"op":"get","value":at(get(named("pronunciation"),"/units"),index.clone()),"path":"/stress",
        "default":constant(json!(0.5))});
    let stress=json!({"op":"if","condition":named("manual"),"then":constant(json!(0.5)),
        "else":{"op":"let","bindings":[{"name":"deliveryStress","value":stress_candidate}],
            "body":{"op":"if","condition":{"op":"get","path":"/matched","value":{"op":"match","pattern":{"$type":"number","$var":"stress"},"value":named("deliveryStress")}},
                "then":arithmetic("max",vec![constant(json!(0.)),arithmetic("min",vec![constant(json!(1.)),named("deliveryStress")])]),
                "else":constant(json!(0.5))}}});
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
