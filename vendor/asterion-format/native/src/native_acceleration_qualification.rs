//! Independent host-governed qualification of a numerical lowering. These
//! receipts authorize skipping repeated oracle computation only in their exact
//! signed device, mechanism, topology, precision and input-domain scope.
use crate::{native_session::verify_statement,neutral::identity::{TrustedKeys,NamespaceId},operative,owned_inference::Tensor,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},str::FromStr,time::Instant};
use sha2::{Digest,Sha256};

#[derive(Default)]
pub(crate) struct Qualifications {bodies:Vec<Value>,plans:Vec<Evaluation>,binding:Value,now:u64,started:Option<Instant>}
impl Qualifications {
    pub(crate) fn bind(&mut self,configuration:&Value,trust:&TrustedKeys,binding:Value,now:u64)->Result<()> {
        self.bodies.clear();self.plans.clear();self.binding=binding;self.now=now;self.started=Some(Instant::now());
        if configuration.is_null(){return Ok(());}
        let authorities=configuration["authorities"].as_array().ok_or("E_AUTHORITY: independent numerical evaluator allowlist")?.iter()
            .map(|v|v.as_str().ok_or("E_AUTHORITY: numerical evaluator identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        for envelope in configuration["receipts"].as_array().ok_or("E_AUTHORITY: actual numerical qualification receipts")?{
            let body=&envelope["body"];let issuer=operative::field(body,"issuer")?;
            if !authorities.contains(issuer)||issuer==self.binding["namespace"].as_str().unwrap_or(""){
                return Err("E_AUTHORITY: an owned mechanism cannot qualify its own approximate backend".into());
            }
            verify_statement(trust,issuer,"accelerator-qualification",body,&envelope["proof"])?;
            let namespace=NamespaceId::from_str(issuer)?;
            if body["authorityEpoch"].as_u64().is_none_or(|epoch|epoch<trust.minimum_epoch.get(&namespace).copied().unwrap_or(0)){
                return Err("E_AUTHORITY: numerical qualification authority epoch was revoked".into());
            }
            if body["schema"]!="asterion.accelerator-qualification/1"||body["subject"]!=self.binding||
                body["validFrom"].as_u64().is_none_or(|time|time>now)||body["validUntil"].as_u64().is_none_or(|time|time<=now){continue;}
            if body["independentEvidence"].as_array().is_none_or(|rows|rows.is_empty())||body["verification"].as_str()!=Some("held-out-native-reference-and-domain-invariants"){
                return Err("E_EVIDENCE: numerical qualification needs independent evaluation lineage and native invariants".into());}
            self.bodies.push(body.clone());
        }
        if let Some(plans)=configuration.get("evaluationPlans"){
            for envelope in plans.as_array().ok_or("E_TYPE: independent numerical evaluation plans")?{
                let body=&envelope["body"];let issuer=operative::field(body,"issuer")?;
                if !authorities.contains(issuer)||issuer==self.binding["namespace"].as_str().unwrap_or(""){return Err("E_AUTHORITY: numerical held-out evaluation is independently governed".into());}
                verify_statement(trust,issuer,"accelerator-evaluation-plan",body,&envelope["proof"])?;
                let namespace=NamespaceId::from_str(issuer)?;
                if body["authorityEpoch"].as_u64().is_none_or(|epoch|epoch<trust.minimum_epoch.get(&namespace).copied().unwrap_or(0)){return Err("E_AUTHORITY: revoked numerical evaluation plan".into());}
                if body["schema"]!="asterion.accelerator-evaluation-plan/1"||body["subject"]!=self.binding||body["validFrom"].as_u64().is_none_or(|time|time>now)||body["validUntil"].as_u64().is_none_or(|time|time<=now){continue;}
                self.plans.push(Evaluation::new(body)?);
            }
        }Ok(())
    }
    pub(crate) fn permits(&self,op:&str,phase:&str,attrs:&Value,args:&[&Tensor],out:&[f32],shape:&[usize],device:&Value,
        tolerance:[f64;2],boundaries:&Value,parameter_scope:&str,originals_f64:&[(usize,&[f64])])->Option<Value>{
        // Exact logical use cannot be authorized by statistical calibration.
        if tolerance==[0.0,0.0]||out.iter().any(|v|!v.is_finite()){return None;}
        let topology=json!({"name":op,"phase":phase,"attributes":attrs,"inputShapes":args.iter().map(|t|t.shape.clone()).collect::<Vec<_>>(),"outputShape":shape});
        let digest=operative::digest("native-operator-specialization",&json!({"subject":self.binding,"operator":topology,"device":device,"parameterScope":parameter_scope})).ok()?;
        let current=self.now.saturating_add(self.started.map(|time|time.elapsed().as_secs()).unwrap_or(0));
        for body in &self.bodies{
            if body["validUntil"].as_u64().is_none_or(|time|time<=current){continue;}
            if body["operator"]!=topology||body["device"]!=*device||body["specializationDigest"]!=digest||body["parameterScope"]!=parameter_scope||body["exactBoundaryGuards"]!=*boundaries{continue;}
            let a=body["absoluteTolerance"].as_f64()?;let r=body["relativeTolerance"].as_f64()?;
            if !a.is_finite()||!r.is_finite()||a<0.0||r<0.0||r>=1.0||a>tolerance[0]||r>tolerance[1]{continue;}
            let domains=body["inputDomains"].as_array()?;if domains.len()!=args.len(){continue;}
            let within=args.iter().zip(domains).enumerate().all(|(index,(tensor,domain))|{
                let(Some(low),Some(high))=(domain["minimum"].as_f64(),domain["maximum"].as_f64())else{return false};
                if !low.is_finite()||!high.is_finite()||low>high{return false;}
                if let Some((_,values))=originals_f64.iter().find(|(original_index,_)|*original_index==index){return values.len()==tensor.values.len()&&values.iter().all(|v|v.is_finite()&&*v>=low&&*v<=high);}
                tensor.values.iter().all(|v|v.is_finite()&&(*v as f64)>=low&&(*v as f64)<=high)
            });if !within{continue;}
            // Every protected exact decision boundary is from the owned policy
            // and repeated in the independently signed qualification. An empty
            // list is a concrete policy declaration, not a missing field.
            let guards=boundaries.as_array()?;let mut clear=true;
            for guard in guards{let threshold=guard["threshold"].as_f64()?;let margin=guard["referenceMargin"].as_f64()?;
                if !threshold.is_finite()||!margin.is_finite()||margin<0.0{return None;}
                let values=if guard["tensor"]=="output"{out}else{let index=usize::try_from(guard["input"].as_u64()?).ok()?;args.get(index)?.values.as_slice()};
                // Calibration is bounded relative to the reference, not the
                // candidate. Invert that inequality conservatively here.
                if values.iter().any(|v|(*v as f64-threshold).abs()<=margin+(a+r*(*v as f64).abs())/(1.0-r)){clear=false;break;}
                for(index,original)in originals_f64{if guard["input"].as_u64()==Some(*index as u64)&&original.iter().any(|v|(*v-threshold).abs()<=margin+(a+r*v.abs())/(1.0-r)){clear=false;break;}}}
            if clear{return Some(json!({"issuer":body["issuer"],"specializationDigest":digest,"independentEvidence":body["independentEvidence"],"exactBoundaryReference":false}));}
        }None
    }
    pub(crate) fn observing(&self)->bool{!self.plans.is_empty()}
    /// Advisory pre-dispatch shape/route screening only. A possible
    /// matching certificate still requires the actual device identity,
    /// attributes, domains, exact boundary witnesses and result checks
    /// in permits(). A receipt for a different graph primitive cannot
    /// keep an otherwise redundant NPU/GPU proposal active.
    pub(crate) fn potential_route(&self,op:&str,phase:&str,shapes:&[Vec<usize>],
                                 backend:&str,precision:&str,parameter_scope:&str)->bool{
        let current=self.now.saturating_add(self.started.map(|time|time.elapsed().as_secs()).unwrap_or(0));
        self.bodies.iter().any(|body|{
            if body["validUntil"].as_u64().is_none_or(|time|time<=current)||
                body["operator"]["name"]!=op||body["operator"]["phase"]!=phase||
                body["device"]["backend"]!=backend||body["device"]["precision"]!=precision||
                body["parameterScope"]!=parameter_scope{return false;}
            let Some(expected)=body["operator"]["inputShapes"].as_array()else{return false;};
            // The actual backward specialization also contains the retained
            // upstream gradient shape after these ordinary input tensors.
            let extra=usize::from(phase=="backward");
            expected.len()==shapes.len()+extra&&expected.iter().zip(shapes).all(|(a,z)|a==&json!(z))
        })
    }
    pub(crate) fn has_admissions(&self)->bool{!self.bodies.is_empty()}
    pub(crate) fn observe(&mut self,op:&str,phase:&str,attrs:&Value,args:&[&Tensor],out:&Tensor,reference:Reference<'_>,device:&Value,
        tolerance:[f64;2],boundaries:&Value,parameter_scope:&str,originals_f64:&[(usize,&[f64])])->Result<()> {
        if self.plans.is_empty(){return Ok(());}
        let topology=json!({"name":op,"phase":phase,"attributes":attrs,"inputShapes":args.iter().map(|t|t.shape.clone()).collect::<Vec<_>>(),"outputShape":out.shape});
        let specialization=operative::digest("native-operator-specialization",&json!({"subject":self.binding,"operator":topology,"device":device,"parameterScope":parameter_scope}))?;
        let probe=probe_digest(args,originals_f64)?;
        let current=self.now.saturating_add(self.started.map(|time|time.elapsed().as_secs()).unwrap_or(0));
        for plan in &mut self.plans{
            let target=&plan.body["qualification"];
            if plan.body["validUntil"].as_u64().is_none_or(|time|time<=current)||target["operator"]!=topology||target["device"]!=*device||target["parameterScope"]!=parameter_scope||target["exactBoundaryGuards"]!=*boundaries{continue;}
            let absolute=target["absoluteTolerance"].as_f64().ok_or("E_NUMERIC: evaluation absolute tolerance")?;
            let relative=target["relativeTolerance"].as_f64().ok_or("E_NUMERIC: evaluation relative tolerance")?;
            if absolute>tolerance[0]||relative>tolerance[1]{continue;}
            let Some(declared)=plan.expected.get(&probe)else{continue};
            let mut observed=plan.observed.remove(&probe).unwrap_or_default();
            let mut passed=reference.len()==out.values.len();let(mut maximum_absolute,mut maximum_relative)=(0.0f64,0.0f64);
            for(index,value)in out.values.iter().enumerate(){let actual=*value as f64;let expected=reference.get(index).unwrap_or(f64::NAN);let delta=(actual-expected).abs();
                if !actual.is_finite()||!expected.is_finite()||delta>absolute+relative*expected.abs(){passed=false;}
                maximum_absolute=maximum_absolute.max(if delta.is_finite(){delta}else{f64::MAX});maximum_relative=maximum_relative.max((delta/expected.abs().max(f64::MIN_POSITIVE)).min(f64::MAX));}
            passed&=in_domains(args,&target["inputDomains"],originals_f64);
            let mut invariants=Vec::new();
            for invariant in plan.body["invariants"].as_array().ok_or("E_EVIDENCE: independently declared actual invariants")?{
                let okay=check_invariant(invariant,&out.values,reference)?;passed&=okay;invariants.push(json!({"rule":invariant,"passed":okay}));}
            observed.calls=observed.calls.checked_add(1).ok_or("E_LIMIT: qualification observation count")?;observed.passed=observed.passed&&passed;
            observed.maximum_absolute=observed.maximum_absolute.max(maximum_absolute);observed.maximum_relative=observed.maximum_relative.max(maximum_relative);
            let observation=json!({"runIdentity":plan.run_identity,"inputDigest":probe,"independentSample":declared["evidence"],"specializationDigest":specialization,"maximumAbsoluteError":maximum_absolute,"maximumRelativeError":maximum_relative,"allOutputElementsCompared":out.values.len(),"invariants":invariants,"passed":passed});
            // Chain real observations without retaining activation tensors.
            observed.chain=operative::digest("native-numerical-evaluation-chain",&json!({"previous":observed.chain,"observation":observation}))?;
            observed.last=observation;plan.observed.insert(probe.clone(),observed);plan.specialization=specialization.clone();
        }Ok(())
    }
    pub(crate) fn evaluations(&self)->Value{Value::Array(self.plans.iter().map(|plan|{
        let probes=plan.observed.iter().map(|(digest,value)|json!({"inputDigest":digest,"observations":value.calls,"passed":value.passed,"observationChain":value.chain,"maximumAbsoluteError":value.maximum_absolute,"maximumRelativeError":value.maximum_relative,"last":value.last})).collect::<Vec<_>>();
        let complete=!plan.expected.is_empty()&&plan.expected.iter().all(|(digest,expected)|plan.observed.get(digest).is_some_and(|seen|seen.passed&&seen.calls>=expected["minimumObservations"].as_u64().unwrap_or(u64::MAX)));
        json!({"schema":"asterion.accelerator-evaluation-observations/1","runIdentity":plan.run_identity,"plan":plan.body,"planDigest":plan.digest,"specializationDigest":plan.specialization,"probes":probes,"allPlannedHeldOutInputsObserved":complete,"qualificationGranted":false})
    }).collect())}
}

#[derive(Clone,Copy)]
pub(crate) enum Reference<'a>{F32(&'a[f32]),F64(&'a[f64])}
impl Reference<'_>{fn len(self)->usize{match self{Self::F32(v)=>v.len(),Self::F64(v)=>v.len()}}fn get(self,index:usize)->Option<f64>{match self{Self::F32(v)=>v.get(index).copied().map(f64::from),Self::F64(v)=>v.get(index).copied()}}}
struct Evaluation{body:Value,digest:String,run_identity:String,expected:BTreeMap<String,Value>,observed:BTreeMap<String,Probe>,specialization:String}
struct Probe{calls:u64,passed:bool,chain:String,maximum_absolute:f64,maximum_relative:f64,last:Value}
impl Default for Probe{fn default()->Self{Self{calls:0,passed:true,chain:String::new(),maximum_absolute:0.0,maximum_relative:0.0,last:Value::Null}}}
impl Evaluation{
    fn new(body:&Value)->Result<Self>{let target=&body["qualification"];
        if !matches!(target["parameterScope"].as_str(),Some("immutable-source"|"range-qualified-private-acquisition"))||!target["operator"].is_object()||!target["device"].is_object()||!target["exactBoundaryGuards"].is_array()||!target["inputDomains"].is_array(){return Err("E_TYPE: complete numerical evaluation specialization".into());}
        for key in ["absoluteTolerance","relativeTolerance"]{let value=target[key].as_f64().ok_or("E_NUMERIC: explicit evaluation error bound")?;if !value.is_finite()||value<0.0{return Err("E_NUMERIC: finite nonnegative evaluation error bound".into());}}
        if body["invariants"].as_array().is_none_or(|rows|rows.is_empty())||body["independentEvidence"].as_array().is_none_or(|rows|rows.is_empty()){return Err("E_EVIDENCE: independent held-out lineage and actual domain invariants".into());}
        let mut expected=BTreeMap::new();for row in body["heldOutInputs"].as_array().ok_or("E_EVIDENCE: independently fixed held-out probes")?{let digest=operative::field(row,"inputDigest")?;
            if digest.len()!=64||!digest.bytes().all(|v|v.is_ascii_hexdigit())||row["minimumObservations"].as_u64().is_none_or(|v|v==0)||row["evidence"].is_null()||expected.insert(digest.to_owned(),row.clone()).is_some(){return Err("E_EVIDENCE: unique exact held-out tensor digests and required observations".into());}}
        if expected.is_empty(){return Err("E_EVIDENCE: at least one independently selected numerical probe".into());}
        let mut nonce=[0u8;16];getrandom::fill(&mut nonce).map_err(|error|format!("E_ENTROPY: numerical observation identity {error}"))?;
        let run_identity=nonce.iter().map(|byte|format!("{byte:02x}")).collect::<String>();
        Ok(Self{body:body.clone(),digest:operative::digest("native-accelerator-evaluation-plan",body)?,run_identity,expected,observed:BTreeMap::new(),specialization:String::new()})
    }
}
fn in_domains(args:&[&Tensor],domains:&Value,originals:&[(usize,&[f64])])->bool{let Some(domains)=domains.as_array()else{return false};if domains.len()!=args.len(){return false;}
    args.iter().zip(domains).enumerate().all(|(index,(tensor,domain))|{let(Some(low),Some(high))=(domain["minimum"].as_f64(),domain["maximum"].as_f64())else{return false};if !low.is_finite()||!high.is_finite()||low>high{return false;}
        if let Some((_,values))=originals.iter().find(|(i,_)|*i==index){return values.len()==tensor.values.len()&&values.iter().all(|v|v.is_finite()&&*v>=low&&*v<=high);}
        tensor.values.iter().all(|v|v.is_finite()&&(*v as f64)>=low&&(*v as f64)<=high)})}
/// A separate evaluator prepares held-out identities over actual IEEE values,
/// including f64 adjoints/moments before a lower-precision device conversion.
pub(crate) fn probe_digest(args:&[&Tensor],originals:&[(usize,&[f64])])->Result<String>{let mut hash=Sha256::new();hash.update(b"asterion-numerical-held-out-inputs-v1\0");hash.update((args.len()as u64).to_le_bytes());
    for(index,tensor)in args.iter().enumerate(){hash.update((tensor.shape.len()as u64).to_le_bytes());for dimension in &tensor.shape{hash.update((*dimension as u64).to_le_bytes());}
        hash.update((tensor.values.len()as u64).to_le_bytes());if let Some((_,values))=originals.iter().find(|(i,_)|*i==index){if values.len()!=tensor.values.len(){return Err("E_MODEL: actual original qualification extent".into());}hash.update([8u8]);for value in *values{hash.update(value.to_bits().to_le_bytes());}}
        else{hash.update([4u8]);for value in &tensor.values{hash.update(value.to_bits().to_le_bytes());}}}Ok(format!("{:x}",hash.finalize()))}
fn check_invariant(rule:&Value,candidate:&[f32],reference:Reference<'_>)->Result<bool>{if candidate.len()!=reference.len(){return Ok(false);}let kind=operative::field(rule,"kind")?;
    if kind=="finite"{return Ok(candidate.iter().enumerate().all(|(i,v)|v.is_finite()&&reference.get(i).is_some_and(f64::is_finite)));}
    if kind=="preserve-sign"{return Ok(candidate.iter().enumerate().all(|(i,v)|{let r=reference.get(i).unwrap_or(f64::NAN);r.is_finite()&&v.is_finite()&&(*v>0.0)==(r>0.0)&&(*v<0.0)==(r<0.0)}));}
    if kind=="bounds"{let low=crate::owned_inference::number(rule,"minimum",f64::NAN)?;let high=crate::owned_inference::number(rule,"maximum",f64::NAN)?;if low>high{return Err("E_NUMERIC: evaluation invariant interval".into());}
        return Ok(candidate.iter().enumerate().all(|(i,v)|{let r=reference.get(i).unwrap_or(f64::NAN);(*v as f64)>=low&&(*v as f64)<=high&&r>=low&&r<=high}));}
    let width=usize::try_from(rule["width"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: independent invariant row width")?)?;if candidate.len()%width!=0{return Err("E_TYPE: independent invariant extent".into());}
    match kind{
        "preserve-argmax"=>{for row in 0..candidate.len()/width{let(mut actual,mut expected)=(0,0);for j in 1..width{if candidate[row*width+j]>candidate[row*width+actual]{actual=j;}if reference.get(row*width+j)>reference.get(row*width+expected){expected=j;}}if actual!=expected{return Ok(false);}}Ok(true)},
        "sum"=>{let expected=crate::owned_inference::number(rule,"expected",f64::NAN)?;let absolute=crate::owned_inference::number(rule,"absoluteTolerance",-1.0)?;let relative=crate::owned_inference::number(rule,"relativeTolerance",-1.0)?;if absolute<0.0||relative<0.0{return Err("E_NUMERIC: actual invariant tolerance".into());}
            for row in 0..candidate.len()/width{let actual=candidate[row*width..(row+1)*width].iter().map(|v|*v as f64).sum::<f64>();let oracle=(0..width).map(|j|reference.get(row*width+j).unwrap_or(f64::NAN)).sum::<f64>();if !actual.is_finite()||!oracle.is_finite()||(actual-expected).abs()>absolute+relative*expected.abs()||(oracle-expected).abs()>absolute+relative*expected.abs(){return Ok(false);}}Ok(true)},
        _=>Err("E_CAPABILITY: declared invariant has no independent native numerical evaluator".into())
    }
}

/// Host evaluator assembly, never a file program capability. This consumes the
/// actual observations collected by the independently controlled runner and
/// returns an unsigned candidate. Only that evaluator's separate signing key
/// can grant the capability consumed by `bind`; a producer cannot self-qualify.
pub(crate) fn assemble(plan:&Value,observations:&[Value],trust:&TrustedKeys,now:u64)->Result<Value>{
    let body=&plan["body"];let issuer=operative::field(body,"issuer")?;
    verify_statement(trust,issuer,"accelerator-evaluation-plan",body,&plan["proof"])?;
    let authority=NamespaceId::from_str(issuer)?;
    if issuer==body["subject"]["namespace"].as_str().unwrap_or("")||body["schema"]!="asterion.accelerator-evaluation-plan/1"||body["validFrom"].as_u64().is_none_or(|v|v>now)||body["validUntil"].as_u64().is_none_or(|v|v<=now)||body["authorityEpoch"].as_u64().is_none_or(|v|v<trust.minimum_epoch.get(&authority).copied().unwrap_or(0)){return Err("E_AUTHORITY: current independently authorized numerical evaluation plan".into());}
    let expected=Evaluation::new(body)?;let target=&body["qualification"];
    let specialization=operative::digest("native-operator-specialization",&json!({"subject":body["subject"],"operator":target["operator"],"device":target["device"],"parameterScope":target["parameterScope"]}))?;
    let mut measured=BTreeMap::<(String,String),(u64,Value)>::new();
    for report in observations{
        if report["schema"]!="asterion.accelerator-evaluation-observations/1"||report["planDigest"]!=expected.digest||report["plan"]!=*body||report["specializationDigest"]!=specialization{return Err("E_INTEGRITY: independent numerical observation plan/specialization changed".into());}
        let run=operative::field(report,"runIdentity")?;if run.len()!=32||!run.bytes().all(|v|v.is_ascii_hexdigit()){return Err("E_INTEGRITY: numerical observation run identity".into());}
        for probe in report["probes"].as_array().ok_or("E_EVIDENCE: actual independently collected numerical probes")?{
            let digest=operative::field(probe,"inputDigest")?;if !expected.expected.contains_key(digest){return Err("E_EVIDENCE: observation outside exact independent held-out set".into());}
            let chain=operative::field(probe,"observationChain")?;
            if probe["passed"]!=true||probe["last"]["passed"]!=true||probe["last"]["runIdentity"]!=run||probe["last"]["specializationDigest"]!=specialization||probe["last"]["inputDigest"]!=digest||probe["last"]["allOutputElementsCompared"].as_u64().is_none_or(|v|v==0){return Err("E_NUMERIC: held-out backend failed actual numerical comparison or domain invariant".into());}
            let count=probe["observations"].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: actual numerical observation count")?;
            let entry=measured.entry((run.to_owned(),digest.to_owned())).or_insert((0,Value::Null));
            if count>entry.0{*entry=(count,json!({"runIdentity":run,"inputDigest":digest,"observations":count,"observationChain":chain,"maximumAbsoluteError":probe["maximumAbsoluteError"],"maximumRelativeError":probe["maximumRelativeError"]}));}
            else if count==entry.0&&entry.1["observationChain"]!=chain{return Err("E_INTEGRITY: conflicting numerical observation chain".into());}
        }
    }
    let mut totals=BTreeMap::<String,u64>::new();let mut evidence=Vec::new();for((_,digest),(count,row))in measured{let total=totals.entry(digest).or_default();*total=total.checked_add(count).ok_or("E_LIMIT: aggregated numerical observations")?;evidence.push(row);}
    if expected.expected.iter().any(|(digest,plan)|totals.get(digest).copied().unwrap_or(0)<plan["minimumObservations"].as_u64().unwrap_or(u64::MAX)){return Err("E_INCOMPLETE: independently planned numerical held-out samples remain unobserved".into());}
    let measurement=operative::digest("native-accelerator-evaluation-observations",&Value::Array(evidence.clone()))?;
    let mut lineage=body["independentEvidence"].as_array().ok_or("E_EVIDENCE: qualification lineage")?.clone();lineage.push(json!({"evaluationPlan":expected.digest,"measurementDigest":measurement,"heldOutObservations":evidence}));
    Ok(json!({"schema":"asterion.accelerator-qualification-candidate/1","requiresIndependentSignature":true,"signingPurpose":"accelerator-qualification","qualificationGranted":false,
        "body":{"schema":"asterion.accelerator-qualification/1","issuer":issuer,"authorityEpoch":body["authorityEpoch"],"subject":body["subject"],"validFrom":now,"validUntil":body["validUntil"],
            "operator":target["operator"],"device":target["device"],"specializationDigest":specialization,"parameterScope":target["parameterScope"],"absoluteTolerance":target["absoluteTolerance"],"relativeTolerance":target["relativeTolerance"],
            "inputDomains":target["inputDomains"],"exactBoundaryGuards":target["exactBoundaryGuards"],"verification":"held-out-native-reference-and-domain-invariants","independentEvidence":lineage}}))
}

#[cfg(test)]
mod source_authored_tests{
    use super::*;
    fn prepared(boundaries:Value,absolute:f64,relative:f64)->(Qualifications,Tensor,Value){
        let tensor=Tensor::new(vec![1],vec![3.0]).unwrap();let binding=json!({"namespace":"producer","revision":"owned-revision"});let device=json!({"hardwareIdentity":"actual-test-device","codeDigest":"actual-test-code"});
        let topology=json!({"name":"relu","phase":"forward","attributes":{},"inputShapes":[[1]],"outputShape":[1]});
        let digest=operative::digest("native-operator-specialization",&json!({"subject":binding,"operator":topology,"device":device,"parameterScope":"immutable-source"})).unwrap();
        let body=json!({"issuer":"independent-evaluator","validUntil":1000,"operator":topology,"device":device,"parameterScope":"immutable-source","specializationDigest":digest,
            "absoluteTolerance":absolute,"relativeTolerance":relative,"inputDomains":[{"minimum":0.0,"maximum":10.0}],"exactBoundaryGuards":boundaries,"independentEvidence":["test-only-independent-evaluation"]});
        (Qualifications{bodies:vec![body],binding,now:1,started:None,..Qualifications::default()},tensor,device)
    }
    #[test]fn qualification_is_scoped_to_exact_device_domain_and_boundary(){
        let guards=json!([{ "tensor":"output","threshold":1.0,"referenceMargin":0.0 }]);
        let(q,t,d)=prepared(guards.clone(),0.0,0.5);
        assert!(q.permits("relu","forward",&json!({}),&[&t],&[3.0],&[1],&d,[0.0,0.5],&guards,"immutable-source",&[]).is_none());
        let(q,t,d)=prepared(json!([]),0.001,0.001);
        assert!(q.permits("relu","forward",&json!({}),&[&t],&[3.0],&[1],&d,[0.001,0.001],&json!([]),"immutable-source",&[]).is_some());
        assert!(q.permits("relu","forward",&json!({}),&[&t],&[3.0],&[1],&json!({"hardwareIdentity":"other-phone"}),[0.001,0.001],&json!([]),"immutable-source",&[]).is_none());
        assert!(q.permits("relu","forward",&json!({}),&[&t],&[3.0],&[1],&d,[0.001,0.001],&json!([]),"immutable-source",&[(0,&[10.00000000001])]).is_none());
    }
    #[test]fn scheduler_receipt_hint_never_confuses_other_operator_or_device_routes(){
        let(mut q,_,_)=prepared(json!([]),0.001,0.001);
        q.bodies[0]["device"]["backend"]=json!("vulkan");q.bodies[0]["device"]["precision"]=json!("float32");
        assert!(q.potential_route("relu","forward",&[vec![1]],"vulkan","float32","immutable-source"));
        assert!(!q.potential_route("linear","forward",&[vec![1]],"vulkan","float32","immutable-source"));
        assert!(!q.potential_route("relu","forward",&[vec![1]],"qnn-htp","float16","immutable-source"));
        assert!(!q.potential_route("relu","forward",&[vec![2]],"vulkan","float32","immutable-source"));
        assert!(!q.potential_route("relu","forward",&[vec![1]],"vulkan","float32","range-qualified-private-acquisition"));
    }
    #[test]fn a_float32_cast_cannot_launder_original_adjoint_probe_identity(){
        let tensor=Tensor::new(vec![1],vec![1.0]).unwrap();let source=[1.0+f64::EPSILON];
        assert_ne!(probe_digest(&[&tensor],&[]).unwrap(),probe_digest(&[&tensor],&[(0,&source)]).unwrap());
        assert_eq!(probe_digest(&[&tensor],&[(0,&source)]).unwrap(),probe_digest(&[&tensor],&[(0,&source)]).unwrap());
    }
    #[test]fn producer_configuration_cannot_replace_an_independent_signed_grant(){
        let mut qualification=Qualifications::default();let forged=json!({"authorities":["producer"],"receipts":[{"body":{"issuer":"producer"},"proof":{}}]});
        assert!(qualification.bind(&forged,&TrustedKeys::default(),json!({"namespace":"producer"}),1).is_err());
    }
}
