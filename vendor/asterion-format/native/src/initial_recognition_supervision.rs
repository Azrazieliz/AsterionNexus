//! Explicitly limited E08 supervision. Missing measurements are not zero
//! observations, and cannot acquire a depth or uncertainty prediction head.
use super::{Budget, Result, Value};

pub(super) const OBSERVED_2D: &str = "observed-2d-regions/1";
pub(super) const UNOBSERVED: [&str; 3] = ["variance", "relative_inverse_depth", "depth_variance"];

pub(super) fn two_dimensional(source: &Value) -> Result<bool> {
    match source.get("recognitionSupervision") {
        None => Ok(false),
        Some(value) if value.as_str() == Some(OBSERVED_2D) && source["ownedArchitecture"]["profile"] == "E08" => Ok(true),
        _ => Err("E_MODEL: unknown or misplaced recognition supervision scope".into()),
    }
}

/// Every wider semantic acquisition stage receives the complete ordered
/// authorized original set. At sixteen scheduled updates there are four
/// observations per role; longer curricula may admit more sources later.
pub(super) fn admit_batch(q:&Value,b:&mut Budget<'_>)->Result<()>{
    let source=&q["proposal"]["architecture"]["source"];
    if q["profile"]!="E08"||source["purpose"]!="initial-owned-acquisition"{return Ok(())}
    super::visual_pretraining::admit_fresh_full(q,b)?;
    if source["recognitionProfile"]["id"]!="visual-regions-64-v2"{return Ok(())}
    if !two_dimensional(source)?{return Err("E_EVIDENCE: wider E08 requires actual 2D supervision semantics".into())}
    let original=q["authority"]["originals"].as_array().filter(|v|!v.is_empty()&&v.len()<=4).ok_or("E_EVIDENCE: bounded E08 study batch")?;
    let plan=&q["proposal"]["acquisition"];
    let samples=q["samples"].as_array().filter(|v|v.len()==4*original.len()).ok_or("E_EVIDENCE: all E08 study roles need observations")?;
    let stages=plan["stages"].as_array().filter(|v|v.len()==4).ok_or("E_MODEL: four E08 acquired roles")?;
    if plan["steps"]!=16||plan["checkpoint_every"]!=4{return Err("E_MODEL: exact wider E08 schedule".into())}
    for (i,role) in ["perception","native-observation","native-conditioning","observation-correction"].iter().enumerate(){
        if stages[i]["entry"]!=*role||stages[i]["weight"]!=1{return Err("E_MODEL: E08 acquired role order".into())}
        for (j,pin) in original.iter().enumerate(){
            let row=&samples[i*original.len()+j];
            if row["stage"]!=format!("stage-{i}")||row["evidence"]!=serde_json::json!([pin]){
                return Err("E_EVIDENCE: E08 role/source correspondence changed".into())
            }
        }
    }
    Ok(())
}

/// A v2 2D page has no depth/variance targets at all. The four reserved
/// construction coordinates stay inert placeholders, never measurements.
/// Ordinary positive-support checks still apply to every included loss.
pub(super) fn sample(source: &Value, sample: &Value, b: &mut Budget<'_>) -> Result<()> {
    if !two_dimensional(source)? {
        return Ok(());
    }
    let fields = sample["fields"].as_object().ok_or("E_TYPE: E08 observed fields")?;
    if ["box_variance", "inverse_depth", "depth_variance", "depth_valid"]
        .iter().any(|name| fields.contains_key(*name))
    {
        return Err("E_EVIDENCE: unmeasured E08 depth or uncertainty target".into());
    }
    if let Some(construction) = fields.get("fields") {
        let shape = construction["shape"].as_array().ok_or("E_SHAPE: E08 construction fields")?;
        let rows = shape.get(1).and_then(Value::as_u64).ok_or("E_SHAPE: E08 query rows")?;
        let values = construction["values"].as_array().ok_or("E_TYPE: E08 construction values")?;
        b.charge(rows.checked_mul(4).ok_or("E_LIMIT: E08 reserved fields")? + 1, 0)?;
        if shape.len() != 3 || shape[0] != 1 || shape[2] != 16 || rows == 0
            || u64::try_from(values.len())? != rows.checked_mul(16).ok_or("E_LIMIT: E08 fields")?
            || values.chunks_exact(16).any(|row| row[4..8].iter().any(|v| v.as_f64() != Some(0.0)))
        {
            return Err("E_EVIDENCE: 2D E08 reserved uncertainty fields are not observations".into());
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn observed_2d_never_relabels_missing_depth_as_zero_measurements() -> Result<()> {
        let source = json!({"ownedArchitecture":{"profile":"E08"},"recognitionSupervision":OBSERVED_2D});
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &cancel);
        assert!(two_dimensional(&source)?);
        assert!(!two_dimensional(&json!({"ownedArchitecture":{"profile":"E08"}}))?);
        let mut page = json!({"fields":{"fields":{"shape":[1,2,16],"values":vec![0;32]}}});
        sample(&source, &page, &mut b)?;
        for field in ["box_variance", "inverse_depth", "depth_variance", "depth_valid"] {
            page["fields"][field] = json!({"shape":[1],"values":[0]});
            assert!(sample(&source, &page, &mut b).is_err());
            page["fields"].as_object_mut().unwrap().remove(field);
        }
        page["fields"]["fields"]["values"][4] = json!(0.1);
        assert!(sample(&source, &page, &mut b).is_err());
        assert!(two_dimensional(&json!({"ownedArchitecture":{"profile":"E07"},"recognitionSupervision":OBSERVED_2D})).is_err());
        assert!(two_dimensional(&json!({"ownedArchitecture":{"profile":"E08"},"recognitionSupervision":"all-observed"})).is_err());
        Ok(())
    }

    #[test]
    fn inherited_representation_keeps_its_supervision_meaning() {
        let limited = json!({"recognitionProfile":{"id":"neutral"},"recognitionSupervision":OBSERVED_2D});
        let full = json!({"recognitionProfile":{"id":"neutral"}});
        assert!(super::super::architecture_growth::same_profile_contracts(&limited, &limited));
        assert!(!super::super::architecture_growth::same_profile_contracts(&limited, &full));
        assert!(!super::super::architecture_growth::same_profile_contracts(&full, &limited));
    }
}
