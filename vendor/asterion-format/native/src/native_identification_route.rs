//! One constrained export for Studio and independent observation. It consumes
//! an actual leased original, not a flattened thumbnail, answer key, identity
//! claim, or caller-supplied boxes. Canonical decisions are never made here.
use super::*;

const OP:&str="produce/identification";
impl NativeSession{
    fn identification_contract(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let m=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!m.dependencies.is_empty()||
            m.profile!=Some(Profile::Executable(8))||!m.exports.contains_key(OP){
            return Err("E_PERMISSION: signed self-contained Identification edition required".into())
        }
        let profile=m.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Identification export")?;
        let profile=self.source.record("objects",&profile.object.to_string(),b)?.ok_or("E_INCOMPLETE: Identification profile")?;
        let cards=profile["payload"]["content"]["executable.production"].as_array().ok_or("E_TYPE: Identification interfaces")?;
        let mut result=None;
        for id in cards{
            let id=id.as_str().ok_or("E_TYPE: Identification card")?;
            let card=self.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: signed Identification card")?;
            let p=&card["payload"];
            if p["actions"]["produce"]["operation"]!=OP{continue}
            let slot=&p["inputSlots"][0];
            if result.is_some()||p["inputSlots"].as_array().map(Vec::len)!=Some(1)||slot["id"]!="source"||
                slot["required"]!=true||slot["multiple"]!=false||p["identityAuthority"]!=false||
                p["calibration"]!="pending"||p["nativeStateRetained"]!=true||
                slot["maxBytes"].as_u64().unwrap_or(0)==0||p["queryCount"].as_u64().unwrap_or(0)==0||
                p["contextCapacity"].as_u64().unwrap_or(0)==0{
                return Err("E_SCOPE: required single uncalibrated visual observer".into())
            }
            result=Some(json!({"schema":"asterion.identification-route/1","namespace":self.source.namespace(),
                "revision":self.source.revision(),"maximumBytes":slot["maxBytes"],"mimeTypes":slot["acceptedMimeTypes"],
                "maximumBrief":p["contextCapacity"],"queries":p["queryCount"],"operation":OP,"canonicalWrite":false}));
        }
        Ok(result.ok_or("E_INCOMPLETE: signed Identification card unavailable")?)
    }

    pub(crate) fn identification_evidence(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let contract=self.identification_contract(q,b)?;
        if q["mode"]=="inspect"{return Ok(contract)}
        let original=&q["original"];
        let brief=operative::field(q,"brief")?;
        if q["mode"]!="observe"||brief.trim().is_empty()||brief.len() as u64>contract["maximumBrief"].as_u64().unwrap_or(0)||
            original["state"]!="observed_input"||original["object"]!=original["resource"]||
            original["size"].as_u64().is_none_or(|n|n==0||n>contract["maximumBytes"].as_u64().unwrap_or(0))||
            !matches!(original["mime"].as_str(),Some("image/png"|"image/jpeg"|"image/webp"))||
            !contract["mimeTypes"].as_array().is_some_and(|types|types.contains(&original["mime"])){
            return Err("E_SCOPE: current leased original and fitting observation brief required".into())
        }
        let models=q["knowledge"].as_array().ok_or("E_TYPE: exact comparison roster")?;
        let request=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?;
        let _hold=self.reserve_external(request.checked_mul(3).and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: evidence envelope")?)?;
        b.charge(request.div_ceil(16)+1,0)?;
        let mut result=self.derivative_invoke(&json!({"operation":OP,"seed":vec![0u8;32],"inputs":{
            "instruction":brief,"condition":"","prior":"","nativeInputs":{"source":[original]},"visualKnowledge":models}}),b,cancel)?;
        let construction=operative::field(&result,"construction")?;
        let record=self.generated.get(construction).ok_or("E_INCOMPLETE: actual Identification construction")?;
        let observed=&record["payload"];
        if result["namespace"]!=self.source.namespace()||result["revision"]!=self.source.revision()||
            result["published"]!=false||result["state"]!="unaccepted-candidate"||record["type"]!="owned:E08-construction"||
            observed["source_revision"]!=self.source.revision()||observed["schema"]!="asterion.initial-recognition-observation/1"||
            observed["canonical_write"]!=false||observed["empiricalAcceptance"]!="pending"||
            observed["identification"]["status"]!="deferred-review"||!observed["identification"]["identity"].is_null()||
            !observed["identification"]["probability"].is_null()||observed["pixels"]["sourceSha256"]!=original["sha256"]||
            ["namespace","revision","object","sha256","mime","size"].iter().any(|k|observed["source"][*k]!=original[*k])||
            !observed["measurements"]["relational"].is_object()||!observed["observations"]["mask_logits"].is_object()||
            observed["observations"]["mask_logits"]["shape"][1]!=contract["queries"]{
            return Err("E_INTEGRITY: original or producer observation changed".into())
        }
        let appearance=&observed["appearanceComparison"];
        let mut support=Vec::new();
        if models.is_empty(){
            if !appearance.is_null(){return Err("E_INTEGRITY: unexpected roster comparison".into())}
        }else{
            let comparisons=appearance["comparisons"].as_array().ok_or("E_INCOMPLETE: missing Character comparison")?;
            if comparisons.len()!=models.len()||appearance["canonicalWrite"]!=false||appearance["requiresIndependentIdentification"]!=true{
                return Err("E_AUTHORITY: comparisons are evidence, not identification".into())
            }
            for (comparison,model) in comparisons.iter().zip(models){
                if comparison["candidate"]!=model["model"]["identity"]||comparison["status"]!="uncalibrated"||
                    !comparison["identity"].is_null()||["revision","namespace","sha256","taxonomy"].iter().any(|k|comparison[*k]!=model[*k]){
                    return Err("E_INTEGRITY: comparison roster or authority changed".into())
                }
                if comparison["coverage"]=="within-observed-variation"{support.push(comparison["candidate"].clone());}
            }
        }
        result["evidenceRoute"]=contract;
        result["sourceSha256"]=original["sha256"].clone();
        result["appearanceSupport"]=Value::Array(support);
        result["canonicalWrite"]=json!(false);
        result["qualityAccepted"]=json!(false);
        Ok(result)
    }
}
