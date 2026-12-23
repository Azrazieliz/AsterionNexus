//! Future exact-real VM boundary cases; never executed in the code-only phase.
use asterion_store::{Result,native_program,operative::{Budget,Limits}};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn compare(operator:&str,left:Value,right:Value,explicit:bool)->Result<Value>{
    let mut expression=json!({"op":"compare","operator":operator,"args":[{"op":"const","value":left},{"op":"const","value":right}]});
    if explicit{expression["numeric"]=json!("exact-real");}
    let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","body":expression});
    let cancel=AtomicBool::new(false);let mut budget=Budget::new(Limits::default(),&cancel);
    let mut unavailable=|_:u32,_:&Value,_:u64,_:u64|->Result<(Value,u64)>{Err("unexpected native call in scalar ordering".into())};
    native_program::execute(&program,&Value::Null,&mut budget,&mut unavailable)
}
#[test]
fn exact_ieee_order_does_not_round_wide_integer_or_subnormal()->Result<()>{
    assert_eq!(compare("gt",json!(9_007_199_254_740_993u64),json!(9_007_199_254_740_992.0),true)?,true);
    assert_eq!(compare("lt",json!(u64::MAX),json!(18_446_744_073_709_551_616.0),true)?,true);
    assert_eq!(compare("gt",json!(f64::from_bits(1)),json!(0),true)?,true);
    assert_eq!(compare("lt",json!(-f64::from_bits(1)),json!(0),true)?,true);
    assert_eq!(compare("lt",json!(f64::MIN),json!(i64::MIN),true)?,true);
    assert_eq!(compare("gt",json!(f64::MAX),json!(u64::MAX),true)?,true);
    assert_eq!(compare("le",json!(-0.0),json!(0),true)?,true);Ok(())
}
#[test]
fn rational_and_ieee_order_is_exact_and_equality_remains_typed()->Result<()>{
    assert_eq!(compare("gt",json!(0.1),json!({"numerator":1,"denominator":10}),true)?,true);
    assert_eq!(compare("le",json!(0.5),json!({"numerator":1,"denominator":2}),true)?,true);
    assert_eq!(compare("eq",json!(1.0),json!(1),true)?,false);
    assert!(compare("gt",json!(0.1),json!(0),false).is_err());
    assert!(compare("lt",json!({"numerator":1,"denominator":0}),json!(0.0),true).is_err());Ok(())
}

#[test]
fn signed_binary64_decimal_roundtrip_keeps_exact_bits()->Result<()>{
    // Exact decimal parsing matters for signed continuous evidence and
    // directed numerical bounds, particularly at binade/subnormal edges.
    for bits in [1u64,0x000f_ffff_ffff_ffff,0x0010_0000_0000_0000,
        0x3fd5_5555_5555_5555,0x3ff0_0000_0000_0001,0x7fef_ffff_ffff_ffff,
        0x8000_0000_0000_0001,0xbfd5_5555_5555_5555]{
        let value=f64::from_bits(bits);
        let encoded=serde_json::to_string(&value)?;
        let decoded: f64=serde_json::from_str(&encoded)?;
        assert_eq!(decoded.to_bits(),bits);
    }
    Ok(())
}
