//! Re-admit an actually existing Character under the current frozen objective
//! and independent plan. This path does not trust a historical "complete"
//! label, copy a template or publish a new revision merely to refresh metadata.
use super::*;

impl NativeSession{
    pub(super) fn creator_prepare_retained(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let request=state["request"].clone();let target=target(configuration,&request)?;let retained=&target["reuseCandidate"];
        if request["derivative"]!="K01"||retained["namespace"]!=target["namespace"]||retained["revision"]!=target["expectedRevision"]{
            return Err("E_PERMISSION: current selective re-admission must bind the actual existing independent Character".into());
        }
        let path=Path::new(operative::field(target,"path")?);let(reader,_reservation)=self.creator_child(path,operative::field(retained,"revision")?,configuration,b,None)?;
        crate::native_construct::deny_clinical_publication(&reader.source.reader.manifest().manifest)?;
        let export=reader.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual retained profile export")?;
        let profile=reader.source.record("objects",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual retained native Character profile")?;
        let previous=&profile["payload"]["data"]["collectionSource"];let current=&request["objective"]["collectionSource"];
        if reader.source.namespace()!=operative::field(retained,"namespace")?||reader.source.reader.manifest().manifest.profile!=Some(Profile::Knowledge(1))||
            export.object.to_string()!=retained["object"]||reader.source.reader.manifest().chunk_digest()?.to_string()!=retained["manifestChunk"]||
            profile["payload"]["data"]["character"]["identity"]["canonicalForm"]!=request["identity"]||previous!=&retained["retainedSource"]||
            previous["schema"]!="asterion.native-collection-source/1"||["canonicalFacts","evidencePins","policyDigest"].iter().any(|key|previous[*key]!=current[*key]){
            return Err("E_STALE: retained Character input facts or actual source dependency pins differ; existing knowledge requires construction instead of assumed reuse".into());
        }
        let(hash,size)=store::digest_file(path,configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: actual retained target extent")?,b)?;
        let producer_profile=self.creator_profile(b)?;let(observed,media)=self.creator_evidence(configuration,&request,&producer_profile,b,cancel)?;
        state["sourceEvidence"]=observed;state["mediaAssets"]=media;
        state["candidate"]=json!({"candidateFile":path,"candidateSha256":hash,"candidateBytes":size,"namespace":retained["namespace"],"revision":retained["revision"],
            "object":retained["object"],"manifestChunk":retained["manifestChunk"],"profile":"K01","state":"retained_independent_admission_pending","published":true,"empiricalReleaseVerified":false});
        state["candidateDigest"]=json!(operative::digest("native-creator-retained-candidate",&json!({"requestDigest":state["requestDigest"],"candidate":state["candidate"],"retainedSource":previous}))?);
        state["native"]=json!({"derivative":"K01","namespace":retained["namespace"],"uncertainty":profile["payload"]["data"]["uncertainty"],"missingObligations":profile["payload"]["data"]["missingObligations"]});
        state["productionReceipt"]=json!({"kind":"actual-independent-file-re-admission","sourceRevision":retained["revision"],"sourceManifest":retained["manifestChunk"],
            "retainedSource":previous,"currentObjective":request["objective"],"newProductionClaimed":false});
        state["retainedCandidate"]=json!(true);state["phase"]=json!("inspection");Ok(())
    }
}
