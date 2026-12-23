//! Noncircular Creator succession. The actual newly authored E09 is reopened
//! in a fresh native session. Its predecessor and seed executables are not
//! registered sources; it must make a different held-out derivative and pass
//! that derivative's separately owned independent admission before promotion.
use super::*;

// The independent owner freezes either one trial or an ordered suite.
// The source boundary remains the existing E09 clean construction path;
// a suite does not introduce another producer or a new execution engine.
fn frozen_requests(plan:&Value)->Result<Vec<(String,Value)>>{
    let scope=&plan["successor"];
    let rows=if let Some(trials)=scope.get("trials"){
        trials.as_array().filter(|rows|!rows.is_empty()&&rows.len()<=64)
            .ok_or("E_RESOURCE: actual bounded independent successor trial suite")?.iter().map(|row|{
                let id=operative::field(row,"id")?;
                if id.is_empty()||id.len()>128||id.chars().any(|c|c.is_control())||id.contains('/'){
                    return Err("E_TYPE: successor trial identity".into());
                }
                Ok((id.to_owned(),row["derivative"].clone(),row["request"].clone()))
            }).collect::<Result<Vec<_>>>()?
    }else{vec![("single".into(),scope["derivative"].clone(),scope["request"].clone())]};
    let mut ids=BTreeSet::new();let mut covered=BTreeSet::new();let mut result=Vec::new();
    for(id,derivative,request)in rows{
        if !ids.insert(id.clone())||!request.is_object()||request["derivative"]!=derivative||request["derivative"]=="E09"||
            request["operation"].as_str().is_none_or(str::is_empty)||request.get("acquisitionJob").is_some()||
            request["evidence"].as_array().is_none_or(Vec::is_empty)||request["obligations"].as_array().is_none_or(|rows|!rows.iter().any(|v|v=="profile_valid")){
            return Err("E_EVALUATION: exact distinct held-out derivative objective, actual source evidence and independent obligations required".into());
        }
        let derivative=operative::field(&request,"derivative")?;Profile::parse(derivative)?;
        covered.insert(derivative.to_owned());result.push((id,request));
    }
    if let Some(required)=scope.get("requiredDerivatives"){
        let rows=required.as_array().filter(|rows|!rows.is_empty()&&rows.len()<=15).ok_or("E_EVALUATION: actual required successor derivative coverage")?;
        let mut unique=BTreeSet::new();
        for row in rows{
            let derivative=row.as_str().ok_or("E_TYPE: exact successor profile")?;
            if !unique.insert(derivative)||!covered.contains(derivative){return Err("E_INCOMPLETE: frozen successor suite omits a required derivative".into());}
        }
    }
    if scope.get("independentAcrossTrials").is_some_and(|v|!v.is_boolean()){
        return Err("E_TYPE: independently frozen cross-trial lineage policy".into());
    }
    Ok(result)
}
fn authorities<'a>(configuration:&'a Value,requests:&[(String,Value)])->Result<Vec<&'a Value>>{
    let scope=&configuration["successor"];
    let rows=if let Some(trials)=scope.get("trials"){
        let rows=trials.as_array().filter(|v|v.len()==requests.len()).ok_or("E_PERMISSION: exact successor trial grants")?;
        for ((id,request),row)in requests.iter().zip(rows){
            if row["id"]!=*id||row["request"]!=*request{return Err("E_PERMISSION: successor host grants differ from frozen independent trial requests".into());}
        }
        rows.iter().collect::<Vec<_>>()
    }else{
        if requests.len()!=1||requests[0].0!="single"||scope["request"]!=requests[0].1{return Err("E_PERMISSION: exact successor trial grant differs from frozen request".into());}
        vec![scope]
    };
    let mut namespaces=BTreeSet::new();let mut paths=BTreeSet::new();
    for ((_,request),authority) in requests.iter().zip(&rows){
        let host=&authority["hostOptions"];
        let child_target=target(&host["taskRuntime"]["creator"],request)?;
        let namespace=operative::field(child_target,"namespace")?;NamespaceId::from_str(namespace)?;
        let path=operative::field(child_target,"path")?;
        if authority["executionAuthorized"]!=true||authority["constructionGrant"]!=true||
            authority["maximumAdvances"].as_u64().is_none_or(|n|n==0)||
            !child_target["expectedRevision"].is_null()||!child_target["reuseCandidate"].is_null()||
            !namespaces.insert(namespace)||!paths.insert(path){
            return Err("E_PERMISSION: every successor trial needs its own new target and bounded construction grant".into());
        }
    }
    Ok(rows)
}
// Structural identity and provider catalog differences do not establish
// behavior. An independently frozen probe selects a semantic result under
// identical effective input and states both expected observable values.
fn behavior_operations(probe:&Value)->Result<(&str,&str)>{
    if let Some(operations)=probe.get("operations"){
        if probe.get("operation").is_some(){return Err("E_TYPE: choose one behavior probe operation form".into());}
        Ok((operative::field(operations,"predecessor")?,operative::field(operations,"successor")?))
    }else{
        let shared=operative::field(probe,"operation")?;Ok((shared,shared))
    }
}
fn behavior_scope(plan:&Value)->Result<&Value>{
    let probe=&plan["successor"]["behaviorDelta"];
    let(before,after)=behavior_operations(probe)?;
    let pointer=operative::field(probe,"pointer")?;
    let expected=&probe["expected"];
    if before.is_empty()||after.is_empty()||probe["inputs"].as_object().is_none_or(|rows|rows.contains_key("revision"))||
        probe.get("seed").is_none_or(Value::is_null)||
        probe.get("bindRevisionInput").is_some_and(|value|!value.is_boolean())||
        !pointer.starts_with('/')||pointer.len()>4096||
        pointer.split('/').any(|part|matches!(part,"namespace"|"owner"|"revision"|"sourceRevision"|"receipt"|"provenance"|"dependencies"|"manifestChunk"))||
        expected.get("predecessor").is_none()||expected.get("successor").is_none()||expected["predecessor"]==expected["successor"]{
        return Err("E_EVALUATION: actual changed Creator behavior needs distinct frozen semantic observables and shared inputs".into());
    }
    Ok(probe)
}
fn qualify_behavior(probe:&Value,prior:&Value,next:&Value)->Result<()>{
    let pointer=operative::field(probe,"pointer")?;
    let before=prior["result"].pointer(pointer).ok_or("E_EVALUATION: actual predecessor semantic observable")?;
    let after=next["result"].pointer(pointer).ok_or("E_EVALUATION: actual successor semantic observable")?;
    if before==after||before!=&probe["expected"]["predecessor"]||after!=&probe["expected"]["successor"]||
        prior["receipt"].as_object().is_none()||next["receipt"].as_object().is_none(){
        return Err("E_EVALUATION: independently frozen actual successor behavior contrast was not observed".into());
    }
    Ok(())
}
fn check_retained_behavior(plan:&Value,candidate:&Value,behavior:&Value)->Result<()>{
    let probe=behavior_scope(plan)?;
    if behavior["complete"]!=true||behavior["creator"]!=candidate_binding(candidate)||
        behavior["scopeDigest"]!=operative::digest("native-successor-behavior-probe",probe)?||
        behavior["predecessor"]["value"]!=probe["expected"]["predecessor"]||
        behavior["successor"]["value"]!=probe["expected"]["successor"]{
        return Err("E_INCOMPLETE: actual changed Creator provider behavior is not bound to this candidate and frozen plan".into());
    }
    for observation in [&behavior["predecessor"],&behavior["successor"]]{
        NamespaceId::from_str(operative::field(observation,"namespace")?)?;
        for key in ["revision","receiptDigest","exportClosure"]{Digest::from_str(operative::field(observation,key)?)?;}
    }
    if behavior["predecessor"]["namespace"]==candidate["namespace"]||behavior["successor"]["namespace"]!=candidate["namespace"]||
        behavior["successor"]["revision"]!=candidate["revision"]{
        return Err("E_AUTHORITY: changed Creator behavior did not execute on its two exact independent packages".into());
    }
    Ok(())
}
pub(super) fn validate_successor_scope(plan:&Value,configuration:&Value)->Result<()>{
    let requests=frozen_requests(plan)?;authorities(configuration,&requests)?;
    let probe=behavior_scope(plan)?;
    if configuration["successor"]["behaviorProbeGrant"]!=true||&configuration["successor"]["behaviorDelta"]!=probe{
        return Err("E_PERMISSION: independently frozen behavior probe requires its exact opening-host permission".into());
    }
    Ok(())
}
// Construction rows can describe a prepared sample rather than a raw
// original. Include its actual retained members and companion observations
// before deciding whether a successor trial is independent.
#[derive(Default)]
struct OriginalLineage{roots:BTreeSet<String>,groups:BTreeSet<String>,retained_bytes:u64}
impl OriginalLineage{
    fn admit(&mut self,bytes:u64,b:&Budget<'_>)->Result<()>{
        self.retained_bytes=self.retained_bytes.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/32)
            .ok_or("E_RESOURCE_EXHAUSTED: exact successor original lineage exceeds its bounded working set")?;
        Ok(())
    }
    fn merge(&mut self,other:&Self,b:&mut Budget<'_>)->Result<()>{
        for (root,groups) in [(&other.roots,false),(&other.groups,true)]{
            for value in root{
                b.charge(u64::try_from(value.len())?.div_ceil(16).saturating_add(1),0)?;
                if !(if groups{self.groups.contains(value)}else{self.roots.contains(value)}){
                    self.admit(u64::try_from(value.len())?.checked_add(128).ok_or("E_LIMIT: exact original lineage extent")?,b)?;
                    if groups{self.groups.insert(value.clone());}else{self.roots.insert(value.clone());}
                }
            }
        }
        Ok(())
    }
    fn root(&mut self,root:&Value,b:&mut Budget<'_>)->Result<()>{
        if root.is_null(){return Ok(());}
        let value=root.as_str().ok_or("E_EVIDENCE: exact successor original digest")?;
        let value=Digest::from_str(value)?.to_string();b.charge(4,0)?;
        if !self.roots.contains(&value){self.admit(192,b)?;self.roots.insert(value);}
        Ok(())
    }
    fn group(&mut self,group:&Value,b:&mut Budget<'_>)->Result<()>{
        if group.is_null(){return Ok(());}
        let value=group.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact successor original group")?;
        b.charge(u64::try_from(value.len())?.div_ceil(16).saturating_add(1),0)?;
        if !self.groups.contains(value){
            self.admit(u64::try_from(value.len())?.checked_add(128).ok_or("E_LIMIT: exact original group extent")?,b)?;
            self.groups.insert(value.to_owned());
        }
        Ok(())
    }
    fn group_list(&mut self,values:&Value,b:&mut Budget<'_>)->Result<()>{
        if !values.is_null(){for value in values.as_array().ok_or("E_EVIDENCE: exact original group list")?{self.group(value,b)?;}}
        Ok(())
    }
    fn absorb_source(&mut self,record:&Value,b:&mut Budget<'_>)->Result<()>{
        b.branch()?;
        self.group_list(&record["groups"],b)?;
        self.group_list(&record["sourceGroups"],b)?;
        self.group_list(&record["provenance"]["groups"],b)?;
        for provenance in [&record["provenance"],&record["pin"]["provenance"]]{
            for key in ["source_group","work_group","sourceWork"]{self.group(&provenance[key],b)?;}
        }
        let acquired=&record["provenance"]["nativeAcquisition"];
        self.group_list(&acquired["groups"],b)?;
        if let Some(roots)=acquired.get("sources"){
            for root in roots.as_array().ok_or("E_EVIDENCE: exact retained acquired original source roots")?{
                self.root(root,b)?;
            }
        }
        let companion=&record["native"]["perception"]["companionEvidence"];
        self.root(&companion["root"],b)?;
        self.group_list(&companion["groups"],b)?;
        Ok(())
    }
    fn intersects(&self,other:&Self)->bool{
        !self.roots.is_disjoint(&other.roots)||!self.groups.is_disjoint(&other.groups)
    }
}
fn parent_lineage(state:&Value,b:&mut Budget<'_>)->Result<OriginalLineage>{
    let mut parent=OriginalLineage::default();
    for row in state["sourceEvidence"].as_array().ok_or("E_EVIDENCE: parent construction source inventory")?{
        // Non-original retained rows (e.g. methodology candidate references)
        // may also be evidence. Include exact digest roots without treating
        // opaque semantic locators as alleged byte identities.
        for key in ["root","sha256"]{
            if row[key].as_str().is_some_and(|root|Digest::from_str(root).is_ok()){parent.root(&row[key],b)?;}
        }
        parent.absorb_source(row,b)?;
        if row["epistemic"]=="retained-signed-native-source"&&row["native"]["payload"]["induction"]["schema"]=="asterion.induced-mechanism/1"{
            let(roots,groups)=crate::native_program::mechanism_induction::reused_source_lineage(row,b)?;
            for root in roots{parent.root(&json!(root),b)?;}
            for group in groups{parent.group(&json!(group),b)?;}
        }
    }
    if let Some(media)=state["mediaAssets"].as_object(){
        for asset in media.values().filter(|asset|asset["origin"]=="observed-input"){
            parent.root(&asset["descriptor"]["sha256"],b)?;
            parent.absorb_source(asset,b)?;
            parent.absorb_source(&asset["lineage"],b)?;
        }
    }
    for requirement in state["inductionRequirements"].as_array().into_iter().flatten(){
        for key in ["sourceRoots","measurementSourceRoots","reusedOriginalSourceClosure"]{
            if let Some(roots)=requirement[key].as_array(){for root in roots{parent.root(root,b)?;}}
        }
        parent.group_list(&requirement["constructionGroups"],b)?;
    }
    Ok(parent)
}
pub(super) fn construction_lineage(state:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,BTreeSet<String>)>{
    let lineage=parent_lineage(state,b)?;Ok((lineage.roots,lineage.groups))
}
fn require_protected_lineage(lineage:&OriginalLineage,protected:&[Value],b:&mut Budget<'_>)->Result<()>{
    if lineage.groups.is_empty(){return Err("E_EVIDENCE: exact held-out work provenance is required".into());}
    let protected=roster::protected(protected,b)?;
    for group in &lineage.groups{
        b.charge(1+(group.len()as u64).div_ceil(16),0)?;
        if !protected.contains(group.as_str()){
            return Err("E_EVALUATION: actual successor original lineage is outside the independently frozen held-out work groups".into());
        }
    }
    Ok(())
}
fn trial_lineage(request:&Value,grant:&Value,parent:&OriginalLineage,protected:&[Value],now:u64,b:&mut Budget<'_>)->Result<(OriginalLineage,Vec<Value>)>{
    let mut trial=OriginalLineage::default();let mut sources=Vec::new();
    let evidence=request["evidence"].as_array().filter(|rows|!rows.is_empty())
        .ok_or("E_EVIDENCE: bounded exact frozen successor evidence")?;
    let requested=roster::granted(evidence,b)?;
    let mut exact_roots=BTreeSet::new();
    for id in evidence{
        b.branch()?;
        let source=super::evidence::actual_source(&grant["hostOptions"]["taskRuntime"]["creator"],id.as_str().ok_or("E_EVIDENCE: exact successor source")?,now)?;
        let root=Digest::from_str(super::evidence::creator_granted_evidence_root(source)?)?.to_string();
        if !exact_roots.insert(root.clone()){return Err("E_EVIDENCE: identical original in multiple frozen successor slots".into())}
        trial.root(&json!(root),b)?;
        trial.absorb_source(source,b)?;
        // Native Creator reads an original's companion clock from a separate
        // ordinary evidence capability. The exact frozen request must contain
        // that capability as well, so the trial closure checks its root and
        // every work group regardless of request ordering.
        if let Some(clock)=source.get("clockEvidence"){
            let companion=operative::field(clock,"source")?;
            b.charge(1,0)?;
            if !requested.contains(companion){
                return Err("E_EVIDENCE: held-out original clock escaped the frozen successor evidence roster".into());
            }
        }
        let retained=crate::native_program::value_bytes(&source["resource"],b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(&source["groups"],b.limits.memory_bytes,0)?)
            .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: successor source receipt extent")?;
        trial.admit(retained,b)?;
        sources.push(json!({"source":source["resource"],"root":root,"groups":source["groups"]}));
    }
    // Compare the entire transitive provenance, not just the caller-facing
    // top-level label that can alias an unprotected prepared work.
    require_protected_lineage(&trial,protected,b)?;
    if trial.roots.is_empty()||trial.intersects(parent){
        return Err("E_EVALUATION: successor trial reuses original evidence or work lineage from predecessor construction".into());
    }
    Ok((trial,sources))
}
/// Before any child publication, exclude *every* trial's actual source
/// lineage from the predecessor and (when enrolled) from its sibling trials.
fn preflight_trial_lineage(requests:&[(String,Value)],grants:&[&Value],current:usize,independent:bool,
    parent:&OriginalLineage,protected:&[Value],now:u64,b:&mut Budget<'_>)->Result<(OriginalLineage,Vec<Value>)>{
    let mut prior=OriginalLineage::default();let mut retained=None;
    for (index,((_,request),grant)) in requests.iter().zip(grants).enumerate(){
        let (actual,sources)=trial_lineage(request,grant,parent,protected,now,b)?;
        if independent&&actual.intersects(&prior){
            return Err("E_EVIDENCE: independent successor trial grants overlap original work lineage".into());
        }
        if independent{prior.merge(&actual,b)?;}
        if index==current{retained=Some((actual,sources));}
    }
    retained.ok_or_else(||"E_INTEGRITY: successor lineage does not bind an actual trial cursor".into())
}
fn candidate_binding(candidate:&Value)->Value{
    json!({"namespace":candidate["namespace"],"revision":candidate["revision"],"manifestChunk":candidate["manifestChunk"],"sha256":candidate["candidateSha256"]})
}
fn held_out_partition(plan:&Value)->Result<String>{
    let protected=plan["protectedGroups"].as_array().filter(|rows|!rows.is_empty())
        .ok_or("E_EVIDENCE: independently frozen successor held-out work groups")?;
    operative::digest("native-successor-held-out-partition/1",&json!(protected))
}
fn checked_trial(result:&Value,candidate:&Value,id:&str,request:&Value,partition:&str)->Result<()>{
    let produced=&result["produced"];let review=&result["independentReview"];
    let witnesses=review["witnesses"].as_object().ok_or("E_EVALUATION: actual successor output witnesses")?;
    if result["trialId"]!=id||result["requestDigest"]!=operative::digest("native-successor-request",request)?||
        result["heldOutPartition"]!=partition||
        result["creator"]!=candidate_binding(candidate)||result["complete"]!=true||
        result["predecessorAbsent"]!=true||result["seedExecutableAbsent"]!=true||result["actualNewDerivativeConstruction"]!=true||
        produced["profile"]!=request["derivative"]||produced["namespace"]==candidate["namespace"]||
        review["independent"]!=true||review["actualExecution"]!=true||review["verifierNamespace"]==candidate["namespace"]||review["verifierNamespace"]==produced["namespace"]||review["candidateRevision"]!=produced["revision"]||
        review["candidateSha256"]!=produced["sha256"]||
        witnesses.values().any(|w|w["verdict"]!="true")||
        request["obligations"].as_array().is_none_or(|rows|rows.iter().any(|key|key.as_str().is_none_or(|k|!witnesses.contains_key(k))))||
        result["heldOutOriginalSources"].as_array().is_none_or(Vec::is_empty)||
        result["heldOutOriginalRootClosure"].as_array().is_none_or(Vec::is_empty){
        return Err("E_INCOMPLETE: actual successor trial does not bind independent publication of the frozen derivative".into());
    }
    let closure=result["heldOutOriginalRootClosure"].as_array().unwrap().iter().map(|root|
        Digest::from_str(root.as_str().ok_or("E_EVIDENCE: exact retained successor original digest")?).map_err(Into::into)
    ).collect::<Result<BTreeSet<_>>>()?;
    for original in result["heldOutOriginalSources"].as_array().unwrap(){
        if !closure.contains(&Digest::from_str(operative::field(original,"root")?)?){
            return Err("E_INTEGRITY: successor lineage dropped a proved original source root".into());
        }
    }
    NamespaceId::from_str(operative::field(produced,"namespace")?)?;
    NamespaceId::from_str(operative::field(review,"verifierNamespace")?)?;
    Digest::from_str(operative::field(review,"verifierRevision")?)?;
    for key in ["revision","sha256","manifestChunk"]{Digest::from_str(operative::field(produced,key)?)?;}
    Ok(())
}
// Replay checks the same independently frozen partition as live admission.
fn retained_successor_lineage<'a>(trial:&'a Value,protected:&BTreeSet<&str>,independent:bool,
    groups:&mut BTreeSet<&'a str>,roots:&mut BTreeSet<Digest>)->Result<()>{
    let work=trial["heldOutWorkGroups"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: exact retained successor work lineage")?;
    for group in work{
        let name=group.as_str().ok_or("E_EVIDENCE: exact retained successor work group")?;
        if !protected.contains(name){
            return Err("E_EVALUATION: retained successor work is outside its independently frozen partition".into());
        }
        if independent&&!groups.insert(name){
            return Err("E_EVIDENCE: independently held-out successor trials reuse a work group".into());
        }
    }
    if independent{
        let original=trial["heldOutOriginalRootClosure"].as_array().filter(|v|!v.is_empty())
            .ok_or("E_EVIDENCE: exact retained successor original roots")?;
        for root in original{
            if !roots.insert(Digest::from_str(root.as_str().ok_or("E_EVIDENCE: exact retained successor original digest")?)?){
                return Err("E_EVIDENCE: independently held-out successor trials reuse an original root".into());
            }
        }
    }
    Ok(())
}
pub(super) fn validate_successor_admission(state:&Value)->Result<()>{
    let requests=frozen_requests(&state["plan"])?;let result=&state["successor"];let candidate=&state["candidate"];
    check_retained_behavior(&state["plan"],candidate,&state["successorBehavior"])?;
    if result["changedProviderBehavior"]!=state["successorBehavior"]{return Err("E_INTEGRITY: successor omitted its separately frozen changed behavior witness".into());}
    if result["complete"]!=true||result["creator"]!=candidate_binding(candidate)||result["planDigest"]!=state["planDigest"]||
        result["actualNewDerivativeConstruction"]!=true||result["predecessorAbsent"]!=true||result["seedExecutableAbsent"]!=true{
        return Err("E_INCOMPLETE: actual independent successor suite is not bound to this candidate and frozen plan".into());
    }
    let trials=result["trials"].as_object().filter(|m|m.len()==requests.len()).ok_or("E_INCOMPLETE: complete actual successor trial suite")?;
    let partition=held_out_partition(&state["plan"])?;
    if result["trialCount"].as_u64()!=Some(u64::try_from(requests.len())?){
        return Err("E_INTEGRITY: successor trial count differs from the frozen suite".into());
    }
    let protected=state["plan"]["protectedGroups"].as_array().ok_or("E_EVIDENCE: frozen successor partition")?
        .iter().map(|value|value.as_str().filter(|name|!name.is_empty()).ok_or("E_EVIDENCE: exact frozen successor work group"))
        .collect::<std::result::Result<BTreeSet<_>,_>>()?;
    let independent=state["plan"]["successor"]["independentAcrossTrials"]==true;
    let(mut groups,mut roots)=(BTreeSet::new(),BTreeSet::new());
    let mut targets=BTreeSet::new();
    for(id,request)in requests{
        let trial=trials.get(&id).ok_or("E_INCOMPLETE: actual independently reviewed successor trial")?;
        checked_trial(trial,candidate,&id,&request,&partition)?;
        if state["qualificationProtocol"]==super::downstream::PROTOCOL&&matches!(Profile::parse(operative::field(&request,"derivative")?)?,Profile::Knowledge(_)){
            let downstream=&trial["independentReview"]["downstream"];let produced=&trial["produced"];
            if downstream["protocol"]!=super::downstream::PROTOCOL||downstream["complete"]!=true||
                downstream["candidate"]["namespace"]!=produced["namespace"]||downstream["candidate"]["revision"]!=produced["revision"]||
                downstream["candidate"]["sha256"]!=produced["sha256"]||downstream["cases"].as_array().is_none_or(Vec::is_empty)||
                trial["independentReview"]["witnesses"]["downstream_mechanism_utility"]["verdict"]!="true"{
                return Err("E_INCOMPLETE: new Creator succession requires its produced Knowledge to pass actual downstream consumer qualification".into());
            }
        }
        retained_successor_lineage(trial,&protected,independent,&mut groups,&mut roots)?;
        if !targets.insert(operative::field(&trial["produced"],"namespace")?){return Err("E_INTEGRITY: successor trials reuse a target identity".into());}
    }
    Ok(())
}
fn executable_sources_absent(child:&NativeSession,producer:&str,forbidden:&BTreeSet<String>)->Result<()> {
    if child.source.namespace()==producer||forbidden.contains(child.source.namespace()){
        return Err("E_EVALUATION: successor is not an independently owned new Creator".into());
    }
    for((namespace,_),reader)in &child.pinned_sources{
        if namespace==producer||forbidden.contains(namespace)||matches!(reader.manifest().manifest.profile,Some(Profile::Executable(_))){
            return Err("E_EVALUATION: predecessor or external seed executable is present in the clean successor computation context".into());
        }
    }
    for pin in &child.source.reader.manifest().manifest.dependencies{
        if (pin.namespace.to_string()==producer||forbidden.contains(&pin.namespace.to_string()))&&pin.class==neutral::identity::DependencyClass::Operative{
            return Err("E_EVALUATION: successor declares its predecessor or a seed executable as operative competence".into());
        }
    }Ok(())
}

// A named export and a deserializable descriptor are not enough. Bind
// the signed export's actual native contract chunk to its owned mechanism
// and to the caller ports used by the existing Creator path.
fn successor_contract(child:&NativeSession,operation:&str,inputs:&[&str],outputs:&[&str],effects:&[&str],b:&mut Budget<'_>)->Result<Value>{
    let reader=&child.source.reader;
    let export=reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: actual successor owned export")?;
    if reader.authority()!=AuthorityState::Authorized||export.object.namespace.to_string()!=child.source.namespace(){
        return Err("E_AUTHORITY: successor operation must be owned by its signed independent E09".into());
    }
    let mechanism=child.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual successor mechanism")?;
    let reference=reader.reference(export.contract)?;
    b.charge(reference.raw_bytes.div_ceil(32)+1,reference.raw_bytes)?;
    let actual=reader.get_bounded(reference.digest,b.limits.memory_bytes/8,b.cancellation())?;
    if actual.kind!=ChunkKind::NATIVE{return Err("E_INTEGRITY: actual successor contract chunk kind".into());}
    // Contract sets are canonically serialized by the package writer; the
    // producer's native JSON may list the same checks in a different order.
    let signed:operative::contracts::Contract=serde_json::from_value(decode_projection(&actual.bytes,b.limits.memory_bytes/4)?)?;
    let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
    let fingerprint=contract.fingerprint()?;
    if signed.fingerprint()?!=fingerprint{
        return Err("E_INTEGRITY: successor signed export contract differs from actual owned mechanism".into());
    }
    if contract.effects!=effects.iter().map(|value|(*value).to_owned()).collect::<BTreeSet<_>>()||
        inputs.iter().any(|key|!contract.inputs.contains_key(*key))||
        outputs.iter().any(|key|!contract.outputs.contains_key(*key))||
        (contract.owner_revision!="self"&&contract.owner_revision!=child.source.revision()){
        return Err("E_INCOMPATIBLE: actual successor contract cannot serve its required independently owned call path".into());
    }
    Ok(json!({"operation":operation,"object":export.object.to_string(),"closure":export.closure.to_string(),
        "contractChunk":export.contract.to_string(),"contractFingerprint":fingerprint}))
}
impl NativeSession{
    fn successor_behavior(&self,child:&NativeSession,probe:&Value,candidate:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let(prior_operation,next_operation)=behavior_operations(probe)?;
        let extent=crate::native_program::value_bytes(probe,b.limits.memory_bytes,0)?;
        if extent>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: exact frozen Creator behavior fixture".into());}
        let _inputs=self.reserve_external(extent.checked_mul(3).ok_or("E_LIMIT: retained successor behavior arguments")?)?;
        // Pure owned operations only. The predecessor is invoked here in
        // its own authorized context, never registered with the clean child.
        let prior_contract=successor_contract(self,prior_operation,&[],&[],&[],b)?;
        let next_contract=successor_contract(child,next_operation,&[],&[],&[],b)?;
        let run=|session:&NativeSession,operation:&str,b:&mut Budget<'_>|->Result<Value>{
            let mut inputs=probe["inputs"].clone();
            if probe["bindRevisionInput"]==true{inputs["revision"]=json!(session.source.revision());}
            let actual=session.invoke_metered(&json!({"operation":operation,"revision":session.source.revision(),
                "inputs":inputs,"seed":probe["seed"]}),b,cancel.clone())?;
            if !actual["dependencies"].as_array().is_some_and(|rows|rows.iter().all(|row|
                row["namespace"]==session.source.namespace()&&row["revision"]==session.source.revision())){
                return Err("E_AUTHORITY: separate behavior contrast cannot borrow another executable or unscoped source".into());
            }
            Ok(actual)
        };
        let prior=run(self,prior_operation,b)?;
        let extent=crate::native_program::value_bytes(&prior,b.limits.memory_bytes,0)?;
        let _prior=self.reserve_external(extent.checked_add(1024).ok_or("E_LIMIT: actual predecessor contrast retention")?)?;
        let next=run(child,next_operation,b)?;
        qualify_behavior(probe,&prior,&next)?;
        let pointer=operative::field(probe,"pointer")?;
        let observe=|session:&NativeSession,contract:&Value,actual:&Value|->Result<Value>{
            let value=actual["result"].pointer(pointer).ok_or("E_EVALUATION: actual changed provider output")?;
            Ok(json!({"namespace":session.source.namespace(),"revision":session.source.revision(),
                "exportClosure":contract["closure"],"receiptDigest":operative::digest("native-successor-behavior-receipt",&actual["receipt"])?,"value":value}))
        };
        let mut observed=json!({"complete":true,"creator":candidate_binding(candidate),"scopeDigest":operative::digest("native-successor-behavior-probe",probe)?,
            "operations":{"predecessor":prior_operation,"successor":next_operation},"pointer":pointer,
            "predecessor":observe(self,&prior_contract,&prior)?,"successor":observe(child,&next_contract,&next)?});
        if next_operation=="creator.contact.project-affine-rows"{
            let export=child.source.reader.manifest().manifest.exports.get(next_operation)
                .ok_or("E_INCOMPLETE: signed successor affine projector")?;
            let mechanism=child.source.record("mechanisms",&export.object.to_string(),b)?
                .ok_or("E_INCOMPLETE: signed successor affine mechanism")?;
            let program=operative::field(&mechanism["payload"],"program")?;
            let owned=SemanticId::from_str(program)?;
            if owned.namespace.to_string()!=child.source.namespace(){
                return Err("E_AUTHORITY: successor affine program is not owned by the exact new E09".into());
            }
            let body=child.source.record("objects",program,b)?.ok_or("E_INCOMPLETE: successor affine body")?;
            if matches!(body["type"].as_str(),Some("owned:native-program"|"owned:constructed-program"))&&
                body["payload"]==super::super::projection_execution::exact_affine_body(true){
                observed["workedProjector"]=json!({"operation":next_operation,"guard":"adaptive-schur-rank-aware",
                    "exportClosure":export.closure.to_string(),"program":program});
            }
        }
        Ok(observed)
    }
    fn successor_catalog(&self,child:&NativeSession,b:&mut Budget<'_>)->Result<Value>{
        if child.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9)){return Err("E_EVALUATION: actual successor is not E09".into());}
        let root=child.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual successor profile export")?.object.to_string();
        let record=child.source.record("objects",&root,b)?.ok_or("E_INCOMPLETE: actual successor profile")?;let data=&record["payload"]["data"];
        let mut entries=serde_json::Map::new();
        for derivative in (1..=7).map(|index|format!("K{index:02}")).chain((1..=9).map(|index|format!("E{index:02}"))){
            let mut rows=Vec::new();
            for catalog in ["portableProviderOperations","architectureProviderOperations"]{
                let operations=data[catalog][&derivative].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INCOMPLETE: actual successor lacks one of the sixteen construction/acquisition providers")?;
                for operation in operations{
                    b.charge(1,0)?;let operation=operation.as_str().ok_or("E_TYPE: actual successor operation name")?;
                    let mut contract=if catalog=="portableProviderOperations"{
                        successor_contract(child,operation,&["evidence","objective","seed","revision","deterministic","mediaAssets","acquiredAssets","acquiredGraphs","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"],
                            &["nativeCandidate","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed"],&[],b)?
                    }else{successor_contract(child,operation,&["evidence","objective","seed","revision","deterministic"],
                        &["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"],&[],b)?};
                    contract["catalog"]=json!(catalog);rows.push(contract);
                }
            }entries.insert(derivative,Value::Array(rows));
        }
        let mut observers=serde_json::Map::new();
        for modality in ["image","audio","video","geometry","text"]{
            let mut rows=Vec::new();
            let operations=data["observationOperations"][modality].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INCOMPLETE: actual successor raw-source perception catalog")?;
            for operation in operations{
                b.charge(1,0)?;let name=operation.as_str().ok_or("E_TYPE: actual raw-source observer name")?;
                rows.push(successor_contract(child,name,&["resource","objective","evidence","seed","revision","deterministic","track","schedule","embeddedImage"],
                    &["observations","source","state","sourceRevision","sourceBytesPreserved","completeSourceCoverage","canonicalWrite","receiverAdaptation"],&[],b)?);
            }
            observers.insert(modality.to_owned(),Value::Array(rows));
        }
        let mut fitters=serde_json::Map::new();
        for derivative in ["K01","K04","K05","K06","E06","E07","E08"]{
            let mut rows=Vec::new();
            let operations=data["nativeReconstructionOperations"][derivative].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INCOMPLETE: actual successor lacks its derivative-specific native reconstruction fitter")?;
            for operation in operations{
                let operation=operation.as_str().ok_or("E_TYPE: actual native reconstruction operation")?;
                rows.push(successor_contract(child,operation,&["evidence","objective","seed","revision"],
                    &["derivative","sourceRevision","state","evidence","canonicalWrite","acquisitionPerformed"],&[],b)?);
            }
            fitters.insert(derivative.to_owned(),Value::Array(rows));
        }
        entries.insert("observationContracts".into(),Value::Object(observers));
        entries.insert("reconstructionContracts".into(),Value::Object(fitters));
        let discovery=operative::field(data,"mechanismDiscoveryOperation")?;
        entries.insert("discoveryContract".into(),successor_contract(child,discovery,&["request"],&["discovery"],&[],b)?);
        let acquisition=data["nativeAcquisitionOperations"].as_object().ok_or("E_INCOMPLETE: actual successor acquisition catalog")?;
        let mut enrolled=serde_json::Map::new();
        let declared=data["architectureProviderOperations"].as_object().ok_or("E_TYPE: successor architecture provider catalog")?;
        let required=declared.keys().cloned().collect::<BTreeSet<_>>();
        let mut covered=BTreeSet::new();
        for (operation,entry) in acquisition.iter().filter(|(_,entry)|entry["source"]=="owned-architecture-corpus"){
            b.branch()?;
            let mut receipt=successor_contract(child,operation,&["recipe","samples","revision","checkpoint"],
                &["checkpoint"],&["candidate:parameters"],b)?;
            let export=child.source.reader.manifest().manifest.exports.get(operation).ok_or("E_INCOMPLETE: successor acquisition export")?;
            let mechanism=child.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: successor acquisition mechanism")?;
            let program_id=operative::field(&mechanism["payload"],"program")?;
            if entry["mechanism"]!=export.object.to_string()||entry["program"]!=program_id||
                entry["canonicalWrite"]!=false||entry["independentReleaseRequired"]!=true||
                mechanism["payload"]["acquisitionGrantRequired"]!=true||mechanism["payload"]["origin"]!="asterion-developed"{
                return Err("E_AUTHORITY: successor topology acquisition must bind the actual independently owned and separately granted mechanism".into());
            }
            let program_record=child.source.record("objects",program_id,b)?.ok_or("E_INCOMPLETE: successor actual acquisition program")?;
            let program=&program_record["payload"];
            let providers=program["architectureProviders"].as_object().filter(|rows|!rows.is_empty()).ok_or("E_INCOMPLETE: successor actual architecture acquisition providers")?;
            let keys=providers.keys().cloned().collect::<BTreeSet<_>>();
            let names=|value:&Value|->Result<BTreeSet<String>>{
                let rows=value.as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: actual nonempty acquisition name list")?;
                let names=rows.iter().map(|row|row.as_str().map(str::to_owned).ok_or("E_TYPE: actual acquisition name")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
                if names.len()!=rows.len(){return Err("E_CONFLICT: repeated actual acquisition name".into());}Ok(names)
            };
            if program["schema"]!="asterion.native-acquisition/1"||program["source"]!="owned-architecture-corpus"||
                program["origin"]!="asterion-developed"||program["canonicalWrite"]!=false||program["releaseAuthority"]!="independent-product-admission"||
                names(&program["derivatives"])?!=keys||names(&entry["derivatives"])?!=keys||!keys.is_subset(&required)||
                program["architectureLimits"].as_object().is_none_or(|m|m.is_empty()||m.values().any(|v|v.as_u64().unwrap_or(0)==0))||
                program["policy"]["maximumStepsPerCall"].as_u64().unwrap_or(0)==0||program["policy"]["maximumInputBytes"].as_u64().unwrap_or(0)==0{
                return Err("E_INCOMPLETE: actual bounded successor acquisition program, release authority and derivative enrollment must agree".into());
            }
            for (derivative,operations) in providers{
                if names(operations)?!=names(&declared[derivative])?{
                    return Err("E_INCOMPATIBLE: actual successor acquisition program does not bind its signed architecture construction providers".into());
                }
            }
            covered.extend(keys);
            receipt["program"]=json!(program_id);
            receipt["programDigest"]=json!(operative::digest("successor-owned-architecture-acquisition/1",program)?);
            enrolled.insert(operation.clone(),receipt);
        }
        if covered!=required{return Err("E_INCOMPLETE: successor actual topology acquisition lacks declared derivative coverage".into());}
        entries.insert("acquisitionContracts".into(),Value::Object(enrolled));
        Ok(Value::Object(entries))
    }

    pub(super) fn creator_successor(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        validate_successor_scope(&state["plan"],configuration)?;
        let requests=frozen_requests(&state["plan"])?;let grants=authorities(configuration,&requests)?;
        let candidate=state["candidate"].clone();let binding=candidate_binding(&candidate);
        if state["successorSuite"].is_null(){
            // A prior single-trial continuation cannot silently certify a
            // different candidate or a newly frozen trial scope.
            if !state["successorProgress"].is_null(){return Err("E_REBASE_REQUIRED: reopen successor verification under its exact suite checkpoint".into());}
            state["successorSuite"]=json!({"creator":binding,"planDigest":state["planDigest"],"next":0,"trials":{}});
        }
        let suite=&state["successorSuite"];
        let cursor=usize::try_from(suite["next"].as_u64().ok_or("E_INTEGRITY: successor trial cursor")?)?;
        if suite["creator"]!=binding||suite["planDigest"]!=state["planDigest"]||cursor>=requests.len()||
            suite["trials"].as_object().is_none_or(|m|m.len()!=cursor){
            return Err("E_REBASE_REQUIRED: successor suite scope differs from actual candidate or frozen plan".into());
        }
        let partition=held_out_partition(&state["plan"])?;
        for (id,request) in &requests[..cursor]{checked_trial(&suite["trials"][id],&candidate,id,request,&partition)?;}
        let (id,request)=&requests[cursor];let authority=grants[cursor];
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let parent=parent_lineage(state,b)?;
        // creator_plan already checks that the construction/acquisition
        // exclusions cover these signed groups. A broader opening-host
        // exclusion cannot grant the independent reviewer new trial evidence.
        let protected=state["plan"]["protectedGroups"].as_array().filter(|rows|!rows.is_empty())
            .ok_or("E_EVIDENCE: independently frozen successor held-out work groups")?;
        let (trial,sources)=preflight_trial_lineage(&requests,&grants,cursor,state["plan"]["successor"]["independentAcrossTrials"]==true,
            &parent,protected,now,b)?;
        self.creator_successor_trial(configuration,state,id,request,authority,&parent,&trial,&sources,&partition,b,cancel)?;
        state["successorSummary"]["trialId"]=json!(id);state["successorSummary"]["completedTrials"]=json!(cursor);
        state["successorSummary"]["totalTrials"]=json!(requests.len());
        if state["successor"]["complete"]!=true{return Ok(());}
        let result=state["successor"].clone();checked_trial(&result,&candidate,id,request,&partition)?;
        if state["plan"]["successor"]["independentAcrossTrials"]==true{
            let groups: BTreeSet<String>=serde_json::from_value(result["heldOutWorkGroups"].clone())?;
            let roots:BTreeSet<String>=serde_json::from_value(result["heldOutOriginalRootClosure"].clone())?;
            for prior in state["successorSuite"]["trials"].as_object().unwrap().values(){
                b.branch()?;let old:BTreeSet<String>=serde_json::from_value(prior["heldOutWorkGroups"].clone())?;
                let old_roots:BTreeSet<String>=serde_json::from_value(prior["heldOutOriginalRootClosure"].clone())?;
                if !groups.is_disjoint(&old)||!roots.is_disjoint(&old_roots){
                    return Err("E_EVIDENCE: frozen independent successor trials reuse original work lineage".into());
                }
            }
        }
        state["successorSuite"]["trials"][id]=result.clone();state["successorSuite"]["next"]=json!(cursor+1);
        state["successorProgress"]=Value::Null;state["successorAdvances"]=json!(0);
        state["successorSummary"]["completedTrials"]=json!(cursor+1);
        if cursor+1<requests.len(){state["successor"]=Value::Null;state["successorSummary"]["complete"]=json!(false);state["phase"]=json!("succession");return Ok(());}
        // Retain the single-trial fields for existing independent reviewers,
        // plus the actual complete ordered suite and exact candidate pin.
        state["successor"]=result;state["successor"]["trials"]=state["successorSuite"]["trials"].clone();
        state["successor"]["planDigest"]=state["planDigest"].clone();
        state["successor"]["trialCount"]=json!(requests.len());
        state["successor"]["changedProviderBehavior"]=state["successorBehavior"].clone();
        validate_successor_admission(state)?;
        state["phase"]=json!("review");Ok(())
    }

    fn creator_successor_trial(&self,configuration:&Value,state:&mut Value,trial_id:&str,request:&Value,authority:&Value,
        parent:&OriginalLineage,trial:&OriginalLineage,trial_sources:&[Value],partition:&str,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        if authority["executionAuthorized"]!=true||authority["constructionGrant"]!=true{
            return Err("E_PERMISSION: actual predecessor-free successor trial is not host-authorized".into());
        }
        let candidate=state["candidate"].clone();let host=&authority["hostOptions"];
        if host.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"taskRuntime"|"dependencies")))||host["taskRuntime"]["creator"]["executionAuthorized"]!=true{
            return Err("E_PERMISSION: clean successor receives only its separately granted native sources and Creator runtime".into());
        }
        let mut options=host.clone();options["edit"]=json!(true);options["signingKeyFile"]=target(configuration,&state["request"])?["signingKeyFile"].clone();
        // Internal host selection for the clean child. The production request
        // does not acquire a new capability or decide what its trace says.
        options["taskRuntime"]["creator"]["successorProductionTrace"]=json!(true);
        let(mut child,_memory)=self.creator_child(Path::new(operative::field(&candidate,"candidateFile")?),operative::field(&candidate,"revision")?,configuration,b,Some(&options))?;
        if child.source.namespace()!=candidate["namespace"]||child.source.reader.manifest().chunk_digest()?.to_string()!=candidate["manifestChunk"]{
            return Err("E_STALE: actual successor trial opened a different private E09 file".into());
        }
        let forbidden: BTreeSet<String>=serde_json::from_value(authority["forbiddenSeedNamespaces"].clone())?;
        if !forbidden.contains(self.source.namespace()){return Err("E_PERMISSION: successor absence policy must explicitly include its actual predecessor".into());}
        for namespace in &forbidden{NamespaceId::from_str(namespace)?;}
        executable_sources_absent(&child,self.source.namespace(),&forbidden)?;
        if state["successorBehavior"].is_null(){
            let probe=behavior_scope(&state["plan"])?;
            let behavior=self.successor_behavior(&child,probe,&candidate,b,cancel)?;
            state["successorBehavior"]=behavior;
        }
        check_retained_behavior(&state["plan"],&candidate,&state["successorBehavior"])?;
        let reviewer=operative::field(&host["taskRuntime"]["creator"]["evaluator"],"namespace")?;
        if forbidden.contains(reviewer)||reviewer==child.source.namespace(){return Err("E_EVALUATION: held-out trial reviewer cannot access the predecessor as its evaluator".into());}
        let catalog=self.successor_catalog(&child,b)?;
        let child_target=target(&host["taskRuntime"]["creator"],request)?;
        if child_target["namespace"]==candidate["namespace"]||child_target["namespace"]==self.source.namespace()||!child_target["expectedRevision"].is_null(){
            return Err("E_EVALUATION: successor must originally author a distinct new held-out derivative identity".into());
        }
        // Host-created leases are independently bound to this new caller.
        // No old session registry, parameter cache or predecessor callback is
        // copied into the clean computation context.
        if let Some(attachments)=authority["sourceAttachments"].as_array(){for attachment in attachments{
            if attachment["namespace"]==self.source.namespace()||attachment["namespace"]==candidate["namespace"]{
                return Err("E_EVALUATION: clean successor cannot attach predecessor execution".into());
            }
            child.attach_clip(attachment,cancel.clone())?;
        }}
        executable_sources_absent(&child,self.source.namespace(),&forbidden)?;
        let job=format!("successor-{}",&operative::digest("native-successor-work",&json!({"parentJob":state["id"],"candidate":candidate["revision"],"trial":trial_id,"request":request}))?[..40]);
        let steps=state["successorAdvances"].as_u64().unwrap_or(0).checked_add(1).ok_or("E_LIMIT: actual successor continuation count")?;
        if steps>authority["maximumAdvances"].as_u64().filter(|value|*value>0).ok_or("E_RESOURCE: actual bounded successor trial")?{
            return Err("E_RESOURCE_EXHAUSTED: actual successor continuation exceeded its frozen host grant".into());
        }
        let operation=if state["successorProgress"].is_null(){"start"}else{"advance"};
        let result=child.creator(&json!({"operation":operation,"job":job,"request":request}),b,cancel.clone())?;
        executable_sources_absent(&child,self.source.namespace(),&forbidden)?;
        state["successorAdvances"]=json!(steps);state["successorProgress"]=result.clone();
        state["successorSummary"]=json!({"candidateNamespace":candidate["namespace"],"candidateRevision":candidate["revision"],"derivative":request["derivative"],
            "phase":result["phase"],"predecessorRegistered":false,"seedExecutablesRegistered":false,"complete":false});
        if result["phase"]=="rejected"||result["phase"]=="cancelled"{
            state["successor"]=json!({"complete":false,"reason":"actual independent held-out production was not admitted","verification":result["verification"]});state["phase"]=json!("review");return Ok(());
        }
        if result["phase"]!="complete"{return Ok(());}
        if result["published"]!=true||result["targetFile"]["namespace"]!=child_target["namespace"]||result["derivative"]!=request["derivative"]{
            return Err("E_EVALUATION: successor did not actually publish the independently admitted held-out file".into());
        }
        let path=Path::new(operative::field(child_target,"path")?);let revision=operative::field(&result,"revision")?;
        let actual=memory::open_reader(path,Some(revision),false,&self.trust,0,b)?;
        if actual.manifest().manifest.namespace.to_string()!=child_target["namespace"]||actual.manifest().manifest.profile!=Some(Profile::parse(operative::field(&request,"derivative")?)?)||
            actual.manifest().chunk_digest()?.to_string()!=result["targetFile"]["manifestChunk"]{
            return Err("E_INTEGRITY: successor's reported derivative differs from its actual independently opened native file".into());
        }
        let(hash,size)=store::digest_file(path,host["taskRuntime"]["creator"]["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: actual successor output extent")?,b)?;
        if result["verification"]["candidateRevision"]!=revision||result["verification"]["candidateSha256"]!=hash||result["verification"]["independent"]!=true{
            return Err("E_EVALUATION: actual newly authored derivative lacks its own exact independent admission".into());
        }
        let trace=&result["successorProductionTrace"];
        let operation=operative::field(request,"operation")?;
        let export=child.source.reader.manifest().manifest.exports.get(operation)
            .ok_or("E_EVIDENCE: held-out Creator actual owned export")?;
        // A previously admitted child can remain valid without inventing
        // a retroactive transcript. The independent D23 gate requires an
        // actual trace before granting its newer optional-call coverage.
        if !trace.is_null(){
            if trace["schema"]!="asterion.native-successor-construction-trace/1"||trace["namespace"]!=candidate["namespace"]||
                trace["revision"]!=candidate["revision"]||trace["operation"]!=operation||trace["exportClosure"]!=export.closure.to_string()||
                trace["foreignCalls"].as_array().is_none(){
                return Err("E_EVIDENCE: actual independently admitted held-out file has a mismatched constructor call trace".into());
            }
            Digest::from_str(operative::field(trace,"receiptDigest")?)?;
        }
        let observed_sources=child.pinned_sources.keys().map(|(namespace,revision)|json!({"namespace":namespace,"revision":revision})).collect::<Vec<_>>();
        state["successor"]=json!({"complete":true,"trialId":trial_id,"requestDigest":operative::digest("native-successor-request",request)?,"creator":candidate_binding(&candidate),
            "produced":{"namespace":child_target["namespace"],"revision":revision,"profile":request["derivative"],"manifestChunk":actual.manifest().chunk_digest()?.to_string(),"sha256":hash,"bytes":size},
            "independentReview":result["verification"],"actualOwnedProviderCatalog":catalog,"actualRegisteredSources":observed_sources,
            "productionTrace":trace,
            "heldOutOriginalSources":trial_sources,"heldOutOriginalRootClosure":trial.roots,"heldOutPartition":partition,
            "heldOutWorkGroups":trial.groups,"parentConstructionGroups":parent.groups,
            "predecessorAbsent":true,"seedExecutableAbsent":true,"actualNewDerivativeConstruction":true});
        state["successorSummary"]["complete"]=json!(true);state["phase"]=json!("review");Ok(())
    }
}

#[cfg(test)]mod future_successor_scope{
    use super::*;
    #[test]fn a_semantically_unchanged_clone_cannot_satisfy_changed_provider_behavior(){
        let mut plan=json!({"successor":{"behaviorDelta":{"operation":"projection","pointer":"/projected/width",
            "inputs":{"observed":5},"seed":3,"expected":{"predecessor":8,"successor":10}}}});
        let before=json!({"result":{"projected":{"width":8}},"receipt":{"source":"prior"}});
        let cloned=json!({"result":{"projected":{"width":8}},"receipt":{"source":"next"}});
        let actual=json!({"result":{"projected":{"width":10}},"receipt":{"source":"next"}});
        assert!(qualify_behavior(behavior_scope(&plan).unwrap(),&before,&cloned).is_err());
        assert!(qualify_behavior(behavior_scope(&plan).unwrap(),&before,&actual).is_ok());
        plan["successor"]["behaviorDelta"]["pointer"]=json!("/projected/sourceRevision");
        assert!(behavior_scope(&plan).is_err());
    }
    #[test]fn parent_lineage_includes_original_bytes_hidden_behind_prepared_rows_and_companions(){
        use std::sync::atomic::AtomicBool;
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let prepared="1".repeat(64);let source="2".repeat(64);let clock="3".repeat(64);let media="4".repeat(64);
        let state=json!({"sourceEvidence":[{"root":prepared,"groups":["prepared-group"],
            "provenance":{"nativeAcquisition":{"sources":[source],"groups":["actual-original-work"]}},
            "native":{"perception":{"companionEvidence":{"root":clock,"groups":["clock-work"]}}}}],
            "mediaAssets":{"original":{"origin":"observed-input","descriptor":{"sha256":media},
                "lineage":{"provenance":{"sourceWork":"media-work"}}}}});
        let parent=parent_lineage(&state,&mut b).unwrap();
        assert_eq!(parent.roots.len(),4);
        for root in ["2".repeat(64),"3".repeat(64),"4".repeat(64)]{
            let mut other=OriginalLineage::default();other.roots.insert(root);other.groups.insert("renamed-work".into());
            assert!(parent.intersects(&other));
        }
        assert!(parent.groups.contains("actual-original-work")&&parent.groups.contains("clock-work")&&parent.groups.contains("media-work"));
    }
    #[test]fn renamed_or_nested_work_cannot_escape_the_signed_successor_partition(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let mut lineage=OriginalLineage::default();
        lineage.absorb_source(&json!({"groups":["declared-held-out"],"provenance":{"sourceWork":"prepared-source",
            "nativeAcquisition":{"groups":["upstream-work"]}},
            "native":{"perception":{"companionEvidence":{"groups":["clock-work"]}}}}),&mut b).unwrap();
        assert!(require_protected_lineage(&lineage,&[json!("declared-held-out")],&mut b).is_err());
        assert!(require_protected_lineage(&lineage,&[json!("declared-held-out"),json!("prepared-source"),json!("upstream-work")],&mut b).is_err());
        assert!(require_protected_lineage(&lineage,&[json!("declared-held-out"),json!("prepared-source"),json!("upstream-work"),json!("clock-work")],&mut b).is_ok());
    }
    #[test]fn successor_trial_cannot_repeat_the_creator_derivative_or_reuse_an_old_acquisition_job(){
        let mut plan=json!({"successor":{"derivative":"E09","request":{"derivative":"E09","operation":"construct/file/E09","evidence":["original"],"obligations":["profile_valid"]}}});
        assert!(frozen_requests(&plan).is_err());
        plan["successor"]["derivative"]=json!("K04");plan["successor"]["request"]["derivative"]=json!("K04");
        plan["successor"]["request"]["acquisitionJob"]=json!("predecessor-job");assert!(frozen_requests(&plan).is_err());
        plan["successor"]["request"].as_object_mut().unwrap().remove("acquisitionJob");assert!(frozen_requests(&plan).is_ok());
    }
    #[test]fn retained_successor_rechecks_partition_and_independent_originals(){
        let protected=BTreeSet::from(["authoring-a","authoring-b"]);
        let first=json!({"heldOutWorkGroups":["authoring-a"],"heldOutOriginalRootClosure":["1".repeat(64)]});
        let second=json!({"heldOutWorkGroups":["authoring-b"],"heldOutOriginalRootClosure":["2".repeat(64)]});
        let alias=json!({"heldOutWorkGroups":["authoring-b"],"heldOutOriginalRootClosure":["1".repeat(64)]});
        let outside=json!({"heldOutWorkGroups":["other"],"heldOutOriginalRootClosure":["3".repeat(64)]});
        let check=|other:&Value,independent|{
            let(mut groups,mut roots)=(BTreeSet::new(),BTreeSet::new());
            retained_successor_lineage(&first,&protected,independent,&mut groups,&mut roots).unwrap();
            retained_successor_lineage(other,&protected,independent,&mut groups,&mut roots)
        };
        assert!(check(&second,true).is_ok());
        assert!(check(&first,true).is_err());
        assert!(check(&alias,true).is_err());
        assert!(check(&alias,false).is_ok());
        assert!(check(&outside,false).is_err());
    }
    #[test]fn frozen_suite_needs_every_required_derivative_and_distinct_trial_id(){
        let row=|id:&str,derivative:&str|json!({"id":id,"derivative":derivative,
            "request":{"derivative":derivative,"operation":"construct/file","evidence":["original"],"obligations":["profile_valid"]}});
        let mut plan=json!({"successor":{"requiredDerivatives":["K01","E07"],"trials":[row("character","K01"),row("writing","E07")]}});
        assert_eq!(frozen_requests(&plan).unwrap().len(),2);
        plan["successor"]["trials"][1]=row("character","E07");assert!(frozen_requests(&plan).is_err());
        plan["successor"]["trials"][1]=row("writing","E03");assert!(frozen_requests(&plan).is_err());
    }
}
