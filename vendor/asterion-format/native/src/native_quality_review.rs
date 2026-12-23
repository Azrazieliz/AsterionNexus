//! Host-only owner review on the existing native session. Opening authority,
//! frozen policy and source paths never come from a candidate/action result.
use super::*;

impl NativeSession{
    pub(super) fn quality_review(&self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let configuration=self.task_runtime.as_ref().and_then(|v|v.get("qualityReview"))
            .filter(|v|v.is_object()).ok_or("E_PERMISSION: separately granted owner-quality review authority")?;
        if configuration["reviewGrant"]!=true||configuration["evaluationGrant"]!=true||configuration["executionAuthorized"]!=true{
            return Err("E_PERMISSION: owner review requires the independently authorized acceptance phase".into());
        }
        let plan=operative::field(q,"plan")?;
        let selected=configuration["plans"].get(plan).filter(|v|v.is_object())
            .ok_or("E_PERMISSION: review plan was not assigned by the opening host")?;
        let extent=crate::native_program::value_bytes(configuration,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?)
            .and_then(|n|n.checked_mul(3)).filter(|n|*n<=b.limits.memory_bytes/2)
            .ok_or("E_RESOURCE_EXHAUSTED: protected review request workspace")?;
        let _memory=self.reserve_external(extent)?;let previous=b.limits.memory_bytes;b.limits.memory_bytes-=extent;
        let result=(||->Result<Value>{
            let mut host=configuration.clone();host.as_object_mut().ok_or("E_TYPE: review configuration")?.remove("plans");
            host["assignedPlan"]=selected.clone();
            // Only observations and human answers cross this boundary. In
            // particular, request paths, keys, trust and rubric are ignored.
            host["request"]=json!({"operation":q["operation"],"slot":q["slot"],"presentation":q["presentation"],"answers":q["answers"]});
            crate::native_evolution::review(&host,b)
        })();b.limits.memory_bytes=previous;result
    }
}
