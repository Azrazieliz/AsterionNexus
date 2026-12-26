//! Select actual future-continuation ancestry not shared by the exact prior
//! reconstruction path. This freezes codec tensors AND their optimizer slots
//! in a signed corrective continuation; no parameter-name heuristic.
use crate::Result;
use serde_json::Value;
use std::collections::BTreeSet;
pub(super) const POLICY:&str="asterion.voice-acoustic-continuation-correction/1";
const PROTECTED:&[&str]=&["reconstruction","prefixSpectrum64","prefixSpectrum256","prefixSpectrum1024","prefixEnergy","prefixArticulation"];
const FUTURE:&[&str]=&["continuation","futureDelta","futureSpectrum64","futureSpectrum256","futureSpectrum1024","futureEnergy","futureArticulation"];
fn closure<'a>(graph:&'a Value,outputs:&[&str],charge:&dyn Fn(u64)->Result<()>)->Result<BTreeSet<&'a str>>{
    let mut needed=BTreeSet::new();
    for key in outputs{needed.insert(graph["outputs"][*key].as_str().ok_or("E_MODEL: exact acoustic corrective objective")?);}
    for row in graph["nodes"].as_array().ok_or("E_MODEL: exact acoustic graph")?.iter().rev(){
        charge(1)?;
        let id=row["id"].as_str().ok_or("E_MODEL: acoustic graph edge")?;
        if needed.contains(id){
            for input in row["inputs"].as_array().ok_or("E_MODEL: acoustic graph inputs")?{needed.insert(input.as_str().ok_or("E_MODEL: acoustic input edge")?);}
        }
    }
    let params=graph["parameters"].as_object().ok_or("E_MODEL: acoustic parameter roster")?;
    needed.retain(|name|params.contains_key(*name));Ok(needed)
}
pub(super) fn select<'a>(graph:&'a Value,charge:&dyn Fn(u64)->Result<()>)->Result<BTreeSet<&'a str>>{
    let protected=closure(graph,PROTECTED,charge)?;let mut future=closure(graph,FUTURE,charge)?;
    future.retain(|name|!protected.contains(name));
    if future.is_empty()||protected.is_empty(){return Err("E_INCOMPATIBLE: no independent acoustic continuation path".into())}
    Ok(future)
}
pub(super) fn validate(request:&Value)->Result<bool>{
    let source=&request["proposal"]["architecture"]["source"];
    let Some(row)=source.get("voiceAcousticCorrection")else{return Ok(false)};
    if request["profile"]!="E06"||source["purpose"]!="private-component-study"||source["task"]!="voice.waveform-continuation"||source["voiceCapacityEdition"]!="nexus.voice.studio48k.v3"||
        source["acousticSampling"]!="verified-original-observed-mono-48khz-studio-spectral-pcm/3"||
        !source["componentAcousticParent"].is_object()||request["authority"].get("refinementFocus").is_some()||request["authority"].get("adapterFocus").is_some()||
        row.as_object().is_none_or(|v|v.len()!=3)||row["policy"]!=POLICY||
        !matches!(row["focus"].as_str(),Some("dynamic-envelope"|"periodic-control"|"spectral-transition"))||
        row["evidenceDigest"].as_str().is_none_or(|d|d.len()!=64||!d.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))){
        return Err("E_PERMISSION: signed acoustic correction requires its exact retained spectral component predecessor".into())
    }Ok(true)
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_acoustic_ancestry_preserves_shared_codec_not_parameter_prefixes()->Result<()>{
        use serde_json::json;
        let graph=json!({"outputs":{"reconstruction":"x","prefixSpectrum64":"x","prefixSpectrum256":"x","prefixSpectrum1024":"x","prefixEnergy":"x","prefixArticulation":"x",
            "continuation":"z","futureDelta":"z","futureSpectrum64":"z","futureSpectrum256":"z","futureSpectrum1024":"z","futureEnergy":"z","futureArticulation":"z"},
            "parameters":{"surprising":{"shape":[3]},"shared":{"shape":[5]}},
            "nodes":[{"id":"x","inputs":["media","shared"]},{"id":"z","inputs":["x","surprising"]}]});
        assert_eq!(select(&graph,&|_|Ok(()))?,BTreeSet::from(["surprising"]));Ok(())
    }
}
