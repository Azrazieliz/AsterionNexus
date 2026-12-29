//! Role-specific original whole-form context. This is passed to the actual
//! existing acquired text encoder before native section choice and delivery,
//! rather than selecting a category after decoding. No score/audio content
//! from another work is accepted here; prior roles are host-custodied own
//! rendered section observations. No claim of independently acquired
//! multi-role semantics or of artistic quality.
use crate::Result;
use serde_json::{json,Value};
use std::collections::BTreeSet;
pub(crate) const POLICY:&str="asterion.original-instrumental-role-context/1";
fn exact(v:&Value,keys:&[&str])->bool{v.as_object().is_some_and(|o|o.len()==keys.len()&&keys.iter().all(|k|o.contains_key(*k)))}
fn text<'a>(v:&'a Value,key:&str)->Result<&'a str>{v[key].as_str().filter(|s|!s.trim().is_empty()&&!s.chars().any(char::is_control)).ok_or_else(||"E_EVIDENCE: original role literal".into())}
fn number(v:&Value,key:&str)->Result<u64>{v[key].as_u64().ok_or_else(||"E_CLOCK: original role section".into())}
fn hash(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
pub(crate) struct Context<'a>{row:&'a Value,text:String}
impl<'a> Context<'a>{
    pub(super) fn open(q:&'a Value,rate:u64)->Result<Option<Self>>{
        let Some(row)=q.get("originalRoleContext")else{return Ok(None)};
        let context=Self::lesson(row,rate)?;
        let section=number(row,"section")?;let a=number(row,"sectionStart")?;let z=number(row,"sectionEnd")?;let total=number(row,"totalFrames")?;
        let clock=&q["wholeForm"];let position=number(clock,"position")?;
        if position<a||position>=z||number(clock,"totalFrames")?!=total{return Err("E_CLOCK: original role section extent".into())}
        match q["mode"].as_str(){
            Some("compose-acoustic-goal")=>if position!=a||q["previous"].as_array().is_none_or(|v|v.len()as u64!=section){return Err("E_CLOCK: prior native section score context".into())},
            Some("continue")=>{
                let end=number(&q["stream"],"position")?.checked_add(number(&q["stream"],"remaining")?).ok_or("E_LIMIT: role continuation extent")?;
                if number(&q["stream"],"position")?!=position||end>z{return Err("E_CLOCK: role delivery must stay inside authored section".into())}
            },
            Some("evaluate-original-role")=>if position!=a{return Err("E_CLOCK: heldout role section origin".into())},
            _=>return Err("E_SCOPE: original role context".into())
        }
        Ok(Some(context))
    }
    /// Exact same projection used by owner-approved acquisition, ordinary
    /// production and independent likelihood evaluation. Source ingestion
    /// validates the actual independent stem observations separately.
    pub(crate) fn lesson(row:&'a Value,rate:u64)->Result<Self>{
        if !exact(row,&["policy","authoredForm","section","sectionStart","sectionEnd","totalFrames","sampleRate","role","sharedIntention","roleIntention","priorRoles"])||
            row["policy"]!=POLICY||!hash(&row["authoredForm"])||number(row,"sampleRate")?!=rate{return Err("E_SCOPE: original role context".into())}
        let a=number(row,"sectionStart")?;let z=number(row,"sectionEnd")?;let total=number(row,"totalFrames")?;
        number(row,"section")?;
        if a>=z||z>total{return Err("E_CLOCK: original role section extent".into())}
        let role=text(row,"role")?;
        let mut literal=format!("\nSection intention: {}. Part {}: {}.",text(row,"sharedIntention")?,role,text(row,"roleIntention")?);
        let mut roles=BTreeSet::new();let mut sources=BTreeSet::new();
        for prior in row["priorRoles"].as_array().ok_or("E_EVIDENCE: preceding original roles")?{
            if !exact(prior,&["role","goal","rms","relativeDynamics","source","pcm"])||!hash(&prior["source"])||!hash(&prior["pcm"]){
                return Err("E_EVIDENCE: original preceding role witness".into())}
            let name=text(prior,"role")?;
            if name==role||!roles.insert(name)||!sources.insert(text(prior,"source")?){return Err("E_EVIDENCE: distinct preceding roles".into())}
            let rms=prior["rms"].as_f64().filter(|x|x.is_finite()&&(0.0..=1.0).contains(x)).ok_or("E_EVIDENCE: measured role power")?;
            let dynamics=prior["relativeDynamics"].as_f64().filter(|x|x.is_finite()&&(-1.0..=1.0).contains(x)).ok_or("E_EVIDENCE: measured role dynamics")?;
            // Compact quantities are observed input, not a prescribed
            // acoustic target or a presumed instrument classifier.
            literal.push_str(&format!("\nPrior part {name}: {}; observed level {:.3}, dynamics {:.3}.",text(prior,"goal")?,rms,dynamics));
        }
        Ok(Self{row,text:literal})
    }
    pub(crate) fn apply(&self,brief:&str)->String{format!("{brief}{}",self.text)}
    pub(super) fn receipt(&self,actual:&str,position:u64)->Result<Value>{
        Ok(json!({"policy":POLICY,"source":self.row,"encoderInputDigest":crate::operative::digest("original-role-encoder-input",&json!(actual))?,
            "position":position,"actualContextApplied":true,"usesFutureTarget":false,"independentMusicalQualityAccepted":false}))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn only_exact_section_and_distinct_preceding_sources_enter_context()->Result<()>{
        let mut q=json!({"mode":"compose-acoustic-goal","wholeForm":{"totalFrames":200,"position":0},"previous":[],
            "originalRoleContext":{"policy":POLICY,"authoredForm":"a".repeat(64),"section":0,"sectionStart":0,"sectionEnd":100,"totalFrames":200,"sampleRate":100,
                "role":"foreground","sharedIntention":"contrast","roleIntention":"develop independently","priorRoles":[{"role":"support","goal":"Sound, quiet", "rms":0.1,"relativeDynamics":-0.1,"source":"b".repeat(64),"pcm":"c".repeat(64)}]}});
        assert!(Context::open(&q,100)?.unwrap().apply("Original").contains("Prior part support"));
        q["originalRoleContext"]["priorRoles"][0]["role"]=json!("foreground");
        assert!(Context::open(&q,100).is_err());Ok(())
    }
}
