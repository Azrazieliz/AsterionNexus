//! Prospectively required on new production comparisons. Bind each exact
//! delivery, including the independently run interpretation, to its crossed
//! arm without exporting case identities or per-case losses. Only the joint
//! deployment receives the existing statistical test and release authority.
use super::*;
use sha2::{Digest,Sha256};
const SCHEMA:&str="asterion.closed-production-matrix/1";
const FAMILY:&str="asterion.crossed-family-effects/1";
const RESOLVE:&str="asterion.request.resolve";
const DIRECT_SPECIALIST:&str="asterion.specialist.direct-input";
const DIRECT_VOICE:&str="asterion.voice.direct-input";
const DIRECT_RECOGNITION:&str="asterion.identification.direct-input";
const DIRECT_CREATOR:&str="asterion.creator.direct-input";
fn input_role(c:&Contract)->&'static str{
    if !c.dependencies_before.contains_key("E07")&&!c.dependencies_after.contains_key("E07"){
        if matches!(c.profile.as_str(),"E01"|"E02"|"E03"|"E04"|"E05"){return DIRECT_SPECIALIST}
        if c.profile=="E06"{return DIRECT_VOICE}
        if c.profile=="E08"{return DIRECT_RECOGNITION}
        if c.profile=="E09"{return DIRECT_CREATOR}
    }
    RESOLVE
}
const PRIOR:&str="previous/previous";
const NEXT:&str="candidate/candidate";
const PRODUCER:&str="candidate/previous";
const DEPS:&str="previous/candidate";

fn shape<'a>(c:&'a Contract,p:&ReleasePolicy)->Result<&'a str>{
    let (role,cap)=c.capabilities.iter().next().ok_or("E_SCOPE: empty matrix")?;
    if c.activation!="whole_revision"||c.capabilities.len()!=1||p.metrics.len()!=1||
        cap.metrics.len()!=1||!cap.metrics.contains(&p.metrics[0].id)||
        cap.conditions!=p.metrics[0].strata||cap.exact_checks!=p.exact_checks||
        p.metrics[0].minimum_groups<12||p.metrics[0].loss_min!=0.||p.metrics[0].loss_max!=1.||
        cap.requirement!="improve"||!cap.critical||!cap.exact_checks.contains(MATRIX)||role==RESOLVE||
        cap.exact_checks.len()<2||(!c.dependencies_before.contains_key("E07")&&!((input_role(c)==DIRECT_VOICE&&role=="produce/voice")||(input_role(c)==DIRECT_RECOGNITION&&role=="produce/identification")||(input_role(c)==DIRECT_CREATOR&&role=="nativeVisualStudy/K03")||
            (input_role(c)==DIRECT_SPECIALIST&&match c.profile.as_str(){
                "E01"|"E02"=>role=="produce/image","E03"=>role=="produce/geometry",
                "E04"=>role=="produce/animation","E05"=>role=="produce/sound",_=>false})))||
        c.dependencies_before.contains_key("E07")!=c.dependencies_after.contains_key("E07"){
        return Err("E_SCOPE: matched production requires the complete original technical policy and exact request path".into())
    }
    Ok(role)
}

#[derive(Default)]
struct Mean{count:u64,values:[f64;4]}
impl Mean{
    fn add(&mut self,row:[f64;4]){
        self.count+=1;
        for (mean,x) in self.values.iter_mut().zip(row){*mean+=(x-*mean)/self.count as f64;}
    }
}

#[derive(Default)]
struct Condition<'a>{families:BTreeMap<&'a str,Mean>,cases:u64,veto:u64}
impl<'a> Condition<'a>{
    fn add(&mut self,group:&'a str,values:[f64;4]){
        let [_,producer,dependency,joint]=values;
        self.veto+=u64::from(joint>producer||joint>dependency);
        self.cases+=1;
        self.families.entry(group).or_default().add(values);
    }
    fn summary(&self,metric:&str,condition:&str)->Value{
        let mut mean=Mean::default();let mut higher=false;let mut lower=false;
        for entry in self.families.values(){
            mean.add(entry.values);
            higher|=entry.values[3]>entry.values[0];
            lower|=entry.values[3]<entry.values[0];
        }
        let [base,producer,dependency,joint]=mean.values;
        json!({"schema":FAMILY,"metric":metric,"condition":condition,"cases":self.cases,
            "families":mean.count,"mixed":higher&&lower,"jointWorseThanEither":self.veto,
            "producerEffect":producer-base,"dependencyEffect":dependency-base,
            "producerAtChangedDependencies":joint-dependency,"dependenciesAtChangedProducer":joint-producer,
            "jointEffect":joint-base,"interaction":joint-producer-dependency+base,
            "statisticalClaim":false,"standaloneActivation":false})
    }
}

fn root(cell:&Cell,name:&str,role:&str,input:&str,observation:&Observation,b:&mut Budget<'_>)->Result<String>{
    let mut digest=Sha256::new();
    digest.update(operative::digest("production-matrix-arm/1",&json!([observation.allocation,
        observation.contract_digest,name,cell.producer,cell.producer_sha256,cell.dependencies]))?.as_bytes());
    for (id,trial) in &cell.trials{
        if trial.completed{
            if trial.output_digests.len()!=2||!trial.output_digests.contains_key(role)||
                !trial.output_digests.contains_key(input){
                return Err("E_INCOMPLETE: exact delivered operation and interpreter required".into())
            }
            let prior=&observation.cells[PRIOR].trials[id];
            if prior.completed&&trial.output_digests.get(input)!=prior.output_digests.get(input){
                return Err("E_INTERPRETATION: crossed arms resolved different inputs".into())
            }
        }
        let row=json!([id,trial]);
        b.charge(crate::native_program::value_bytes(&row,b.limits.memory_bytes/8,0)?,0)?;
        digest.update(operative::digest_metered("production-matrix-observation/1",&row,&mut |n|b.charge(n,0))?.as_bytes());
    }
    Ok(format!("{:x}",digest.finalize()))
}

/// Called after every producer, vector, seed, case, source family and resource
/// record has been matched. A failed control prevents the aggregate instead of
/// changing the observed set. No individual protected result leaves this port.
pub(super) fn collect(c:&Contract,obs:&Observation,p:&ReleasePolicy,batch:&EvaluationBatch,complete:bool,
                      suitable:bool,b:&mut Budget<'_>)->Result<(Value,Vec<Value>)>{
    let role=shape(c,p)?;let mut arms=BTreeMap::new();
    for (key,cell) in &obs.cells{arms.insert(key,root(cell,key,role,input_role(c),obs,b)?);}
    let mut effects=Vec::new();let mut veto=0u64;
    let crossed=c.dependency_changed();
    if crossed&&complete&&suitable{
        let metric=&p.metrics[0];
        let old=&obs.cells[PRIOR].trials;
        let hold=(old.len()as u64).checked_mul(256).ok_or("E_LIMIT: production family count")?;
        if hold>b.limits.memory_bytes/8{return Err("E_RESOURCE: paired family table".into())}
        let mut conditions=BTreeMap::<&str,Condition<'_>>::new();
        for (id,row) in old{
            b.charge(128,0)?;
            let mut values=[0.;4];
            for (i,key) in [PRIOR,PRODUCER,DEPS,NEXT].into_iter().enumerate(){
                values[i]=*obs.cells[key].trials[id].losses.get(&metric.id)
                    .ok_or("E_INCOMPLETE: missing matched production axis")?;
            }
            conditions.entry(row.stratum.as_str()).or_default().add(&row.independent_group,values);
        }
        for label in &metric.strata{
            let group=conditions.get(label.as_str()).ok_or("E_INCOMPLETE: missing frozen condition")?;
            if (group.families.len()as u64)<metric.minimum_groups as u64{
                return Err("E_EVIDENCE: insufficient families for production matrix".into())
            }
            veto+=group.veto;
            effects.push(group.summary(&metric.id,label));
        }
    }
    let protected=batch.exact_results.get(MATRIX)==Some(&true);
    if protected&&(!complete||veto>0){
        return Err("E_INTEGRITY: a missing or stronger crossed arm cannot be certified".into())
    }
    let proof=json!({"schema":SCHEMA,"contractDigest":obs.contract_digest,"allocation":obs.allocation,
        "role":role,"attempted":batch.attempted,"crossed":crossed,"arms":arms,"protected":protected,
        "standaloneActivation":false,"statisticalClaimForIsolatedEffects":false});
    Ok((proof,effects))
}

fn check_summary(row:&Value,metric:&str,condition:&str,minimum:u64)->Result<u64>{
    let count=row["cases"].as_u64().ok_or("E_TYPE: crossed case count")?;
    if row["schema"]!=FAMILY||row["condition"]!=condition||row["metric"]!=metric||
        row["families"].as_u64().is_none_or(|n|n<minimum||n>count)||!row["mixed"].is_boolean()||
        row["jointWorseThanEither"]!=0||row["statisticalClaim"]!=false||row["standaloneActivation"]!=false{
        return Err("E_INTEGRITY: incomplete or confounded crossed controls".into())
    }
    let n=|key:&str,limit:f64|row[key].as_f64().filter(|x|x.is_finite()&&x.abs()<=limit)
        .ok_or("E_NUMERIC: bounded matched effect");
    let producer=n("producerEffect",1.)?;let dependency=n("dependencyEffect",1.)?;
    let joint=n("jointEffect",1.)?;let interaction=n("interaction",2.)?;
    let a=n("producerAtChangedDependencies",1.)?;let d=n("dependenciesAtChangedProducer",1.)?;
    if a>1e-12||d>1e-12||(joint-producer-dependency-interaction).abs()>1e-12||
        (joint-dependency-a).abs()>1e-12||(joint-producer-d).abs()>1e-12{
        return Err("E_INTEGRITY: crossed axis closure".into())
    }
    Ok(count)
}

/// A portable certificate is not a release of the original protected files.
/// Verify the separately signed aggregate and exact delivery commitments;
/// full observation reconstruction remains in the independent ledger.
pub(super) fn verify(c:&Contract,p:&ReleasePolicy,allocation:&str,observed:&Value,b:&mut Budget<'_>)->Result<Value>{
    let role=shape(c,p)?;let matrix=&observed["productionMatrix"];
    let digest=c.digest()?;let crossed=c.dependency_changed();
    let count=observed["attempted"].as_u64().ok_or("E_TYPE: production case count")?;
    let names=observed["matchedCombinations"].as_array().ok_or("E_TYPE: crossed roles")?;
    let arms=matrix["arms"].as_object().ok_or("E_TYPE: crossed delivery digests")?;
    if matrix["schema"]!=SCHEMA||matrix["contractDigest"]!=digest||matrix["role"]!=role||
        matrix["allocation"]!=allocation||matrix["attempted"]!=count||matrix["protected"]!=true||
        matrix["crossed"]!=crossed||arms.len()!=names.len()||
        matrix["standaloneActivation"]!=false||matrix["statisticalClaimForIsolatedEffects"]!=false{
        return Err("E_INTEGRITY: incomplete production closure".into())
    }
    let mut pins=BTreeSet::new();
    for key in names{
        let value=operative::field(&matrix["arms"],key.as_str().ok_or("E_TYPE: matched arm")?)?;
        pin(value)?;
        if !pins.insert(value){return Err("E_INTEGRITY: duplicated delivery commitment".into())}
    }
    let rows=observed["interactions"].as_array().ok_or("E_TYPE: production contrasts")?;
    let metric=&p.metrics[0];
    if rows.len()!=(if crossed{metric.strata.len()}else{0}){return Err("E_INCOMPLETE: matched condition inventory".into())}
    let mut total=0u64;
    for (row,name) in rows.iter().zip(&metric.strata){
        b.charge(128,0)?;
        total=total.checked_add(check_summary(row,&metric.id,name,metric.minimum_groups as u64)?)
            .ok_or("E_LIMIT: crossed trial count")?;
    }
    if crossed&&total!=count{return Err("E_INCOMPLETE: missing matched cases".into())}
    Ok(matrix.clone())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test] fn direct_voice_commits_its_own_input_not_a_fictitious_interpreter(){
        let mut c=Contract{schema:String::new(),profile:"E06".into(),baseline:String::new(),candidate:String::new(),
            baseline_sha256:String::new(),candidate_sha256:String::new(),baseline_architecture:String::new(),candidate_architecture:String::new(),
            activation:"whole_revision".into(),components:BTreeMap::new(),capabilities:BTreeMap::new(),dependencies_before:BTreeMap::new(),
            dependencies_after:BTreeMap::new(),resource_ceilings:BTreeMap::new(),predecessor_profile:None};
        assert_eq!(input_role(&c),DIRECT_VOICE);
        c.dependencies_before.insert("E07".into(),"a".repeat(64));c.dependencies_after=c.dependencies_before.clone();
        assert_eq!(input_role(&c),RESOLVE);
        c.dependencies_before.clear();c.dependencies_after.clear();
        for profile in ["E01","E02","E03","E04","E05"] {
            c.profile=profile.into();
            assert_eq!(input_role(&c),DIRECT_SPECIALIST);
            c.dependencies_before.insert("E07".into(),"a".repeat(64));c.dependencies_after=c.dependencies_before.clone();
            assert_eq!(input_role(&c),RESOLVE);
            c.dependencies_before.clear();c.dependencies_after.clear();
        }
    }
    #[test] fn an_overrepresented_family_does_not_outvote_another(){
        let mut row=Condition::default();
        for _ in 0..20{row.add("one",[1.,0.5,0.6,0.1]);}
        row.add("two",[0.,0.6,0.5,0.2]);
        let value=row.summary("loss","condition");
        assert_eq!(value["families"],2);
        assert!((value["jointEffect"].as_f64().unwrap()+0.35).abs()<1e-10);
        assert_eq!(value["mixed"],true);
        assert_eq!(check_summary(&value,"loss","condition",2).unwrap(),21);
        assert!(check_summary(&value,"loss","condition",12).is_err());
        let mut changed=value.clone();changed["interaction"]=json!(0.);
        assert!(check_summary(&changed,"loss","condition",2).is_err());
        row.add("third",[0.8,0.1,0.9,0.3]);
        assert!(check_summary(&row.summary("loss","condition"),"loss","condition",2).is_err());
    }
}
