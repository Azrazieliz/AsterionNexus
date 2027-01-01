//! An independent host-only evaluator for an explicitly routed operation.
//! Only original cases enter this port. Neither a score, signing domain,
//! observation nor a proposed decision can be supplied by a caller.
use super::*;
use crate::native_competence::{Cell,Contract,Observation,Trial};
use crate::operative::evolution::{Evidence,EvidenceKind,MetricPolicy,PairedObservation};
use std::sync::Arc;
use unicode_normalization::UnicodeNormalization;

pub(super) enum Next { Progress(Value), Evaluate(Value) }
#[path="native_phone_modalities.rs"]mod modalities;
#[path="native_phone_creator.rs"]mod creator;
#[path="native_phone_monitor.rs"]mod monitor;
const CONDITION:&str="independent-family";
// Exact evaluator shipped in the preceding phone release. Only grants without
// a generation field can use its retained metrics and replay projection.
const LEGACY:&str="1f5e7c81f9df634d318c7544051127bb770ce34ff253df0383e3b82f67c5499d";
fn one(s:&str)->BTreeSet<String>{BTreeSet::from([s.to_owned()])}
fn hash(data:&[u8])->String{format!("{:x}",Sha256::digest(data))}
fn normalized(text:&str)->String{text.nfc().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase()}
fn progress(id:&str,phase:&str,done:usize,total:usize)->Next{
    Next::Progress(json!({"schema":"asterion.phone-review/1","allocation":id,"phase":phase,
        "finishedArms":done,"arms":total,"published":false}))
}
fn role_signature(q:&Value,side:&str,b:&mut Budget<'_>)->Result<String>{
    let session=open(q,side,b)?;
    if q["profile"]=="E07"&&q.get("edition").is_some(){return session.phone_document_structure(b)}
    if q["profile"]=="E08"&&q.get("edition").is_some(){return session.phone_identification_structure(b)}
    session.phone_structure(operative::field(q,"profile")?,b)
}
fn open(q:&Value,side:&str,b:&mut Budget<'_>)->Result<crate::native_session::NativeSession>{
    let target=&q["target"];
    let mut options=q["producerTrust"].clone();
    if options.as_object().is_none_or(|m|m.keys().any(|k|!matches!(k.as_str(),"trustedKeys"|"minimumEpochs"|"revokedKeys"))){
        return Err("E_PERMISSION: isolated observation opening".into())
    }
    options["revision"]=target[side].clone();
    options["preservedBaselineSha256"]=target[format!("{side}Sha256")].clone();
    options["compute"]=json!(true);
    options["budget"]=q["budget"].clone();
    crate::native_session::NativeSession::open_metered(Path::new(operative::field(target,&format!("{side}File"))?),&options,b)
}
fn edition_vector(q:&Value,side:&str,b:&mut Budget<'_>)->Result<BTreeMap<String,String>>{
    if q.get("edition").is_none(){return Ok(BTreeMap::new())}
    let binding=&q["edition"][side];
    let pins:BTreeMap<String,String>=serde_json::from_value(binding["dependencies"].clone())?;
    let profile=operative::field(q,"profile")?;
    let resolver=match pins.get("E07"){Some(pin)=>pin.as_str(),None if profile!="E07"=>"",_=>return Err("E_INCOMPLETE: embedded E07 checkpoint".into())};
    let session=open(q,side,b)?;
    // An empty resolver is allowed only for a physically reopened signed
    // direct specialist edition with no interpreter export.
    session.phone_edition(profile,resolver,b)?;
    let rules=binding["operators"].as_array().ok_or("E_INCOMPLETE: exact approved Knowledge")?;
    if q["profile"]=="E09"{
        if !rules.is_empty(){return Err("E_SCOPE: composition does not consume external study parents".into())}
        drop(session);
        creator::vector(q,&pins,b)?;
        return Ok(pins)
    }
    let mut keys=BTreeSet::new();
    for rule in rules{
        b.charge(2048,0)?;
        let name=format!("{}:{}",operative::field(rule,"profile")?,operative::field(rule,"namespace")?);
        let role=if pins.get(&name).is_some_and(|v|!crate::native_competence::knowledge_absent(&name,v)){name}else{format!("parent:{name}")};
        if crate::native_competence::knowledge_absent(&role,operative::field(rule,"sha256")?)||!keys.insert(role.clone())||pins.get(&role).map(String::as_str)!=Some(operative::field(rule,"sha256")?){
            return Err("E_STALE: Knowledge projection and transitive pins differ".into())
        }
        decode_hex::<32>(operative::field(rule,"revision")?)?;
        if q["profile"]=="E08"{
            if rule["profile"]!="K01"||!role.starts_with("K01:"){
                return Err("E_SCOPE: only directly observed Character comparisons".into())
            }
            if let Some(catalog)=rule.get("taxonomy"){
                let key=format!("K07:{}",operative::field(catalog,"namespace")?);
                decode_hex::<32>(operative::field(catalog,"revision")?)?;
                if catalog["association"]!="exact"||pins.get(&key).map(String::as_str)!=Some(operative::field(catalog,"sha256")?){
                    return Err("E_INTEGRITY: comparator taxonomy identity".into())
                }
                keys.insert(key);
            }
        }
    }
    let other=if side=="baseline"{"candidate"}else{"baseline"};
    for (role,sha) in &pins{
        if crate::native_competence::knowledge_absent(role,sha){
            let opposite=operative::field(&q["edition"][other]["dependencies"],role)?;
            if keys.contains(role)||crate::native_competence::knowledge_absent(role,opposite){
                return Err("E_INTEGRITY: absence cannot supply a rule or occur on both sides".into())
            }
            keys.insert(role.clone());
        }
    }
    if pins.keys().any(|k|k!="E07"&&!keys.contains(k)&&!(q["profile"]=="E06"&&k.starts_with("parent:"))){
        return Err("E_INCOMPLETE: missing projected operator".into())
    }
    Ok(pins)
}
fn width(q:&Value)->usize{
    if q["edition"]["baseline"]["dependencies"]!=q["edition"]["candidate"]["dependencies"]{4}else{2}
}
fn dependencies(index:usize,stride:usize)->&'static str{
    if index%stride==0||stride==4&&index%stride==2{"baseline"}else{"candidate"}
}
fn freeze(q:&Value,id:&str,rows:&[Value],a:&Authority,state:&mut State,parent:Option<String>,b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<()>{
    let (namespace,candidate,baseline)=target(q,a,b)?;
    let owner=NamespaceId::from_str(&namespace)?;
    let producer=native_construct::trust(&q["producerTrust"])?;
    let key=a.key.as_ref().ok_or("E_PERMISSION: evaluator signing capability")?.verifying_key().to_bytes();
    if producer.keys.values().any(|keys|keys.contains(&key))||producer.keys.get(&owner)!=a.trust.keys.get(&owner){
        return Err("E_AUTHORITY: producer and independent evaluator must be distinct".into())
    }
    let before=role_signature(q,"baseline",b)?;
    let after=role_signature(q,"candidate",b)?;
    let sensor=modalities::instrument(operative::field(q,"profile")?,q.get("edition").is_some())?;
    let dependencies_before=edition_vector(q,"baseline",b)?;
    let dependencies_after=edition_vector(q,"candidate",b)?;
    if sensor.profile!="E07"&&sensor.whole&&dependencies_before.contains_key("E07")!=dependencies_after.contains_key("E07"){
        return Err("E_SCOPE: compare like-for-like direct or interpreted editions".into())
    }
    if sensor.whole&&rows.iter().any(|r|r["case"]["utterance"].as_str().is_none_or(|s|s.trim().is_empty())){
        return Err("E_SCOPE: an independent language request is required for every production case".into())
    }
    if sensor.whole&&sensor.profile=="E06"&&!dependencies_before.contains_key("E07"){
        let mut controls=BTreeSet::new();
        for row in rows{
            let mut input=row["case"].clone();input.as_object_mut().ok_or("E_TYPE: direct vocal input")?.remove("utterance");
            // Varying an unused language-request string must not turn a
            // repeated direct studio control into an independent family.
            if !controls.insert(operative::digest("phone-direct-voice-input/1",&input)?){return Err("E_EVIDENCE: duplicate direct vocal production controls".into())}
        }
    }

    let spatial=sensor.whole&&sensor.profile=="E08"&&modalities::spatial_extension(rows);
    if sensor.whole&&sensor.profile=="E08"{
        let rules=q["edition"]["candidate"]["operators"].as_array().ok_or("E_TYPE: exact evaluation roster")?;
        let mut people=BTreeSet::new();
        for entry in rules{
            let identity=operative::field(&entry["model"],"identity")?;
            if identity.trim().is_empty()||!people.insert(identity){return Err("E_EVIDENCE: unique approved Character roster".into())}
        }
        let mut exposed=BTreeSet::new();
        for side in ["baseline","candidate"]{
            let arm=&q["edition"][side];
            let sources=arm["comparisonEvidence"].as_array().ok_or("E_EVIDENCE: Character evidence exclusions")?;
            let entries=arm["operators"].as_array().ok_or("E_TYPE: immutable comparison roster")?;
            if sources.is_empty()!=entries.is_empty(){return Err("E_EVIDENCE: incomplete Character evidence inventory".into())}
            for value in sources{
                b.charge(256,0)?;
                let sha=value.as_str().ok_or("E_TYPE: exact Character original digest")?;
                decode_hex::<32>(sha)?;
                exposed.insert(sha);
            }
            for entry in entries{
                if !people.contains(operative::field(&entry["model"],"identity")?){
                    return Err("E_SCOPE: a displaced Character requires broader qualification".into())
                }
            }
        }
        for row in rows{
            b.charge(256,0)?;
            let projection=operative::field(row,"imageProjection")?;
            decode_hex::<32>(projection)?;
            if exposed.contains(operative::field(row,"source")?)||exposed.contains(projection){
                return Err("E_EVIDENCE: independent reference overlaps Character evidence".into())
            }
        }
        let positives=rows.iter().filter(|r|r["target"]["condition"]=="known-appearance")
            .map(|r|operative::field(&r["target"],"identity")).collect::<Result<BTreeSet<_>>>()?;
        if spatial{
            // edition_vector reopened both signed resolvers. No Character,
            // taxonomy or absence marker may enter even a crossed arm.
            if q["productionMatrix"]!="sealed-matched-axes/1"||!people.is_empty()||!exposed.is_empty()||
                [&dependencies_before,&dependencies_after].iter().any(|pins|!pins.is_empty()&&(pins.len()!=1||!pins.contains_key("E07"))){
                return Err("E_SCOPE: spatial review needs two exact roster-free production arms".into())
            }
        }else if people.len()<2||positives!=people{
            return Err("E_INCOMPLETE: label independent known examples for every Character and at least one alternative".into())
        }
        if modalities::roster_extension(rows){
            let mixed=rows.iter().filter(|r|r["target"]["condition"]=="mixed-roster")
                .map(|r|operative::field(&r["target"],"identity")).collect::<Result<BTreeSet<_>>>()?;
            if mixed!=people||q["productionMatrix"]!="sealed-matched-axes/1"{
                return Err("E_INCOMPLETE: one known Character among unknown subjects for each approved Character".into())
            }
        }
        // Taxonomy is context only; no changed K07 or interpreted
        // taxonomic value can piggyback on an appearance review.
        let mut references=BTreeMap::new();
        for side in ["baseline","candidate"]{
            let mut entries=BTreeMap::new();
            for rule in q["edition"][side]["operators"].as_array().ok_or("E_TYPE: exact roster")?{
                if let Some(t)=rule.get("taxonomy"){
                    entries.insert(operative::field(&rule["model"],"identity")?,t);
                }
            }
            if side=="baseline"{references=entries}
            else if references!=entries{return Err("E_SCOPE: changed taxonomy needs independent qualification".into())}
        }
    }
    let mut checks=one(sensor.check);
    if creator::proposals(rows)?{
        if !sensor.whole||sensor.profile!="E09"||q["productionMatrix"]!="sealed-matched-axes/1"||
            !modalities::emission(&sensor,rows)?{
            return Err("E_SCOPE: Creator proposal protection requires full signed K03 output controls".into())
        }
        checks.insert(creator::PROPOSALS.into());
    }
    if spatial{checks.insert(modalities::SPATIAL_CHECK.into());}
    if sensor.whole&&sensor.profile=="E08"&&modalities::roster_extension(rows){
        checks.insert(modalities::ROSTER_CHECK.into());
    }
    if q.get("productionMatrix").is_some(){checks.insert(crate::native_competence::MATRIX.into());}
    if let Some(policy)=q["edition"].get("writerControllerPolicy"){
        if sensor.profile!="E07"||!sensor.whole||!matches!(policy.as_str(),Some("nexus.writer-controller-refresh/1"|"nexus.writer-semantic-documents/1"))||q.get("productionMatrix").is_none(){
            return Err("E_SCOPE: exact matched Writer controller review".into())
        }
        checks.insert("compare-actual-writer-controller-documents/1".into());
    }
    if modalities::emission(&sensor,rows)?{checks.insert(modalities::publication(sensor.profile).into());}
    if modalities::material_views(&sensor,rows)?{
        if q["productionMatrix"]!="sealed-matched-axes/1"{return Err("E_SCOPE: matched material review required".into())}
        checks.insert(modalities::MATERIAL_CHECK.into());
    }
    if modalities::animation_emission(&sensor,rows)?{
        if q["productionMatrix"]!="sealed-matched-axes/1"{return Err("E_SCOPE: matched animation publication required".into())}
        checks.insert(modalities::APNG_CHECK.into());
    }
    if rows.iter().any(|r|r["direction"].get("boundaryInputs").is_some()){
        if !sensor.whole||sensor.profile!="E04"{return Err("E_SCOPE: drawing disclosure requires a production Animation case".into())}
        checks.insert("protect-exact-drawings-and-interior-motion".into());
    }
    if sensor.profile=="E07"&&sensor.whole&&rows.iter().any(|r|r["writing"].get("carryDigests").is_some()){
        checks.insert(consequences::CHECK.into());
    }
    if rows.iter().any(|r|r["writing"].get("earlierSection").is_some()||r["writingTruth"].get("recall").is_some()){
        if sensor.profile!="E07"||!sensor.whole||!checks.contains(consequences::CHECK)||
            !checks.contains(crate::native_competence::MATRIX){
            return Err("E_SCOPE: earlier recall requires matched reports, edits and carried revisions".into())
        }
        checks.insert(consequences::RECALL_CHECK.into());
    }
    if sensor.profile=="E03"&&sensor.whole{checks.insert("independent-multiview-and-articulation".into());}
    if sensor.profile=="E05"&&sensor.whole&&modalities::sound_extension(rows){
        if q.get("productionMatrix").is_none(){return Err("E_SCOPE: expanded Sound requires matched controls".into())}
        checks.insert(modalities::SOUND_CHECK.into());
    }
    if sensor.profile=="E06"&&sensor.whole{
        if modalities::voice_extension(rows){
            if q.get("productionMatrix").is_none(){return Err("E_SCOPE: phrase transitions require matched controls".into())}
            checks.insert(modalities::VOICE_CHECK.into());
        }
        // Open only one signed file at once. Both inventories must agree
        // exactly on the reviewed IDs, their language/symbol and sample clock.
        let vocabulary=|side:&str,b:&mut Budget<'_>|->Result<String>{
            open(q,side,b)?.phone_voice_inventory(rows,b,flag.clone())
        };
        if vocabulary("baseline",b)?!=vocabulary("candidate",b)?{
            return Err("E_SCOPE: reviewed phonetic definitions or delivery clock changed".into())
        }
        for condition in sensor.conditions(rows)?{
            let mut lengths=BTreeSet::new();
            for row in rows{
                b.charge(128,0)?;
                if sensor.condition(row)?==condition.as_str(){
                    lengths.insert(row["target"].as_array().ok_or("E_TYPE: transcribed phonemes")?.len());
                }
            }
            if lengths.len()<2{return Err("E_INCOMPLETE: vary phrase lengths in each vocal condition".into())}
        }
        checks.insert("independent-minimal-pair-and-clock".into());
    }
    let evaluator=modalities::revision();
    let truth=operative::digest("phone-independent-originals",&q["cases"])?;
    let policy=ReleasePolicy{id:format!("phone/{namespace}/{}/1",sensor.role),evaluator_revision:evaluator.clone(),truth_revision:truth,
        alpha:0.05,authorized_scope:one(sensor.role),exact_checks:checks.clone(),minimum_coverage:1.0,
        metrics:vec![MetricPolicy{id:sensor.metric.into(),strata:sensor.conditions(rows)?,minimum_groups:12,loss_min:0.0,loss_max:1.0,
            allowed_degradation:0.0,required_gain:Some(0.01),alpha_share:1.0}]};
    validate_release(&policy)?;
    let policy_digest=operative::digest("release-policy",&serde_json::to_value(&policy)?)?;
    let mut partition=Partition{construction:BTreeSet::new(),development:BTreeSet::new(),sealed:BTreeSet::new(),
        evidence:BTreeMap::new(),evaluator_revision:evaluator,policy_revision:policy_digest.clone()};
    let mut excluded:BTreeSet<String>=serde_json::from_value(q["excluded"].clone())?;
    if excluded.is_empty(){return Err("E_EVIDENCE: complete construction history required".into())}
    let mut reserved=BTreeSet::new();
    if sensor.whole&&sensor.profile=="E09"{creator::freeze(q,&mut excluded,a,b,flag)?;}
    let mut subjects=BTreeMap::new();let mut groups=BTreeMap::new();let mut keys=BTreeSet::new();
    let mut labels=BTreeSet::new();let mut distinct=BTreeSet::new();let mut related=BTreeSet::new();
    let mut population=BTreeMap::<&str,BTreeSet<String>>::new();
    for row in rows{
        b.charge(2048,0)?;
        let family=normalized(operative::field(row,"family")?);
        if family.is_empty()||family.len()>256{return Err("E_EVIDENCE: independent source family required".into())}
        let group=hash(family.as_bytes());
        population.entry(sensor.condition(row)?).or_default().insert(group.clone());
        if sensor.profile=="E07"{
            let label=row["target"].as_u64().filter(|v|*v<=2).ok_or("E_TYPE: independent relation label")?;
            labels.insert(label);
            let relation=if sensor.whole{
                for token in modalities::writing_markers(row,&excluded,b)?{
                    if subjects.insert(token.clone(),group.clone()).is_some_and(|prior|prior!=group){
                        return Err("E_EVIDENCE: related Writing passages must stay in one family".into())
                    }
                    keys.insert(token);
                }
                &row["relation"]
            }else{&row["case"]};
            for field in ["brief","argument","statement"]{
                let original=operative::field(relation,field)?;
                let value=normalized(original);
                if value.is_empty()||excluded.contains(&hash(value.as_bytes()))||excluded.contains(&hash(original.as_bytes())){
                    return Err("E_EVIDENCE: repeated development text or invalid independent case".into())
                }
                // Rephrasing another field cannot turn a previously exposed
                // premise or statement into a fresh qualification family.
                if field!="argument"{
                    let token=format!("text:{}",hash(value.as_bytes()));
                    if subjects.insert(token.clone(),group.clone()).is_some_and(|prior|prior!=group){
                        return Err("E_EVIDENCE: related material must stay in the same family".into())
                    }
                    keys.insert(token);
                }
            }
        }else{
            let (markers,relation)=modalities::admit(&sensor,row,a,&excluded,&mut reserved,b)?;
            if relation{related.insert(sensor.condition(row)?);}
            for token in markers{
                if subjects.insert(token.clone(),group.clone()).is_some_and(|prior|prior!=group){
                    return Err("E_EVIDENCE: shared media, instruction or lineage must stay in the same family".into())
                }
                keys.insert(token);
            }
        }
        let (source,input)=modalities::evidence(&sensor,row)?;
        if !distinct.insert(input.clone())||excluded.contains(&source)||excluded.contains(&group){
            return Err("E_EVIDENCE: duplicate or exposed independent case".into())
        }
        keys.insert(format!("source:{source}"));keys.insert(format!("provenance:{group}"));keys.insert(format!("subject:{input}"));
        groups.insert(source.clone(),group.clone());
        partition.sealed.insert(source.clone());
        partition.evidence.insert(source.clone(),Evidence{id:source.clone(),kind:EvidenceKind::IndependentWitness,
            source_digest:source,provenance_group:group,derived_from:BTreeSet::new(),subject_groups:one(&input),
            rights:json!({"evaluate":true,"learn":false}),instrument:json!(if spatial{
                "original-and-frozen-visible-instances-without-comparators"
            }else{sensor.instrument}),
            coordinate_or_time:Value::Null,uncertainty:json!("evaluator-declared"),scope:sensor.role.into()});
    }
    if sensor.conditions(rows)?.iter().any(|k|population.get(k.as_str()).is_none_or(|groups|groups.len()<12)){
        return Err("E_INCOMPLETE: 12 independent families per observation condition required".into())
    }
    if sensor.profile=="E07"&&labels.len()!=3{return Err("E_INCOMPLETE: all three relation labels required".into())}
    if sensor.profile=="E09"&&!sensor.whole&&population.keys().any(|k|!related.contains(k)){return Err("E_INCOMPLETE: relational proposal assertion required".into())}
    partition.validate_bounded(b)?;
    let partition_digest=operative::digest("evidence-partition",&serde_json::to_value(&partition)?)?;
    let limits:Limits=serde_json::from_value(q["budget"].clone())?;
    let scope=one(sensor.role);
    let contract=Contract{schema:"asterion.competence-contract/1".into(),profile:sensor.profile.into(),activation:if sensor.whole{"whole_revision".into()}else{"scoped_components".into()},
        baseline:baseline.clone(),candidate:candidate.clone(),baseline_sha256:operative::field(&q["target"],"baselineSha256")?.into(),
        candidate_sha256:operative::field(&q["target"],"candidateSha256")?.into(),baseline_architecture:before,candidate_architecture:after,
        components:BTreeMap::from([(sensor.role.into(),crate::native_competence::Component{before:Some(baseline.clone()),after:Some(candidate.clone()),
            uses:BTreeSet::new(),independently_routable:!sensor.whole,parameters:BTreeSet::new()})]),
        capabilities:BTreeMap::from([(sensor.role.into(),crate::native_competence::Capability{components:one(sensor.role),conditions:sensor.conditions(rows)?,
            metrics:one(sensor.metric),exact_checks:checks,requirement:"improve".into(),critical:true})]),
        dependencies_before,dependencies_after,
        resource_ceilings:BTreeMap::from([("work".into(),limits.work),("readBytes".into(),limits.read_bytes),
            ("outputBytes".into(),limits.output_bytes),("branches".into(),limits.branches)]),
        predecessor_profile:q["predecessor"].as_str().map(String::from)};
    contract.validate(&policy,&scope,b)?;
    let mut parents=BTreeSet::new();
    for old in state.allocations.values().filter(|v|v.namespace==namespace&&v.candidate==baseline){
        if let Some(digest)=&old.competence_profile{
            let prior=a.retained(digest,"competence-profile",b)?;
            contract.preserves_inventory(&serde_json::from_value(prior["contract"].clone())?)?;
            parents.insert(digest.clone());
        }
    }
    if contract.predecessor_profile.as_ref().is_some_and(|p|!parents.contains(p))||(!parents.is_empty()&&contract.predecessor_profile.is_none()){
        return Err("E_SCOPE: exact prior qualification inventory required".into())
    }
    let (trial,weight)=state.sealed.allocate(&policy.id,id,keys)?;
    let allocation=Allocation{id:id.into(),release:policy.id.clone(),trial,weight,policy,policy_digest,partition_digest,
        namespace,candidate,baseline,scope,independent_groups:groups.values().cloned().collect(),evidence_ids:partition.sealed.clone(),
        evidence_groups:groups,state:"allocated".into(),batch_digest:None,review_digest:None,initial_comparison:None,
        competence:Some(contract),competence_profile:None,exposure_digest:None,observation_digest:None,
        diagnostic_contract:None,diagnostic_observation_digest:None,diagnosis_digest:None};
    let frozen=a.envelope("phone-frozen-experiment",&json!({"allocation":allocation,"partition":partition,"cases":rows,
        "excluded":excluded,"budget":q["budget"]}))?;
    a.new_file(&format!("frozen-{id}.json"),&frozen,b)?;
    state.allocations.insert(id.into(),allocation);a.store(state,parent,b)?;Ok(())
}
// The approved candidate is replayed through the identical producer and
// original independent observer. Only the initial arm may create a K03 file.
fn observe(q:&Value,a:&Authority,id:&str,index:usize,row:&Value,side:&str,b:&mut Budget<'_>,flag:Arc<AtomicBool>,
           retained:Option<&Value>)->Result<Value>{
    let old=b.limits.clone();
    let mut sub=old.clone();
    sub.work=old.work.saturating_sub(12_000_000);
    sub.output_bytes=old.output_bytes.saturating_sub(65536);
    sub.memory_bytes=old.memory_bytes*3/4;
    b.limits=sub;
    let observed=(||->Result<Value>{
        if q["profile"]=="E07"&&q.get("edition").is_none(){
            // Preserve both the original arm workspace and its exact observed
            // output for an interrupted, already-frozen Writing comparison.
            let session=open(q,side,b)?;
            let probe=modalities::probe(q,row,a,side,false,b)?;
            return session.phone_observe(&probe,None,None,b,flag)
        }
        let mut probe=modalities::probe(q,row,a,side,false,b)?;
        let mut interpreted=None;
        let mut input_field="resolvedInput";
        if q.get("edition").is_some(){
            let binding=&q["edition"][dependencies(index,width(q))];
            if let Some(utterance)=row["case"]["utterance"].as_str(){
                // Drop the resolver session before opening the producer.
                // The exact approved case is compared outside both sessions.
                let mut expected=row["case"].clone();
                expected.as_object_mut().ok_or("E_TYPE: expected instruction")?.remove("utterance");
                if matches!(q["profile"].as_str(),Some("E01"|"E02"|"E03"|"E04"|"E05"))&&binding["dependencies"].get("E07").is_none(){
                    // A standalone specialist receives exactly the approved
                    // studio controls, not the held reference or an invented
                    // interpreter. Reopen the signed direct marker before
                    // execution and bind these actual inputs to each arm.
                    let producer=open(q,side,b)?;
                    producer.phone_edition(operative::field(q,"profile")?,"",b)?;drop(producer);
                    interpreted=Some(operative::digest("phone-direct-specialist-input/1",&expected)?);
                    input_field="directInput";probe["case"]=expected;
                }else if q["profile"]=="E06"&&binding["dependencies"].get("E07").is_none(){
                    // The direct studio explicitly receives the reviewed
                    // public controls, never the independent phoneme target.
                    // Reopen the exact signed direct path on the crossed arm.
                    let producer=open(q,side,b)?;producer.phone_edition("E06","",b)?;drop(producer);
                    interpreted=Some(operative::digest("phone-direct-voice-input/1",&expected)?);
                    input_field="directInput";probe["case"]=expected;
                }else if q["profile"]=="E08"&&binding["dependencies"].get("E07").is_none(){
                    // Direct Identification receives only its explicit public
                    // input; original labels remain in sealed reference data.
                    let producer=open(q,side,b)?;producer.phone_edition("E08","",b)?;drop(producer);
                    interpreted=Some(operative::digest("phone-direct-identification-input/1",&expected)?);
                    input_field="directInput";probe["case"]=expected;
                }else if q["profile"]=="E09"&&binding["dependencies"].get("E07").is_none(){
                    // The Creator directly receives the frozen public brief
                    // and kind, never the independent targets or solutions.
                    let producer=open(q,side,b)?;producer.phone_edition("E09","",b)?;drop(producer);
                    interpreted=Some(operative::digest("phone-direct-creator-input/1",&expected)?);
                    input_field="directInput";probe["case"]=expected;
                }else{
                    let resolved={
                        let interpreter=open(q,dependencies(index,width(q)),b)?;
                        interpreter.phone_interpret(utterance,operative::field(q,"profile")?,
                            operative::field(&binding["dependencies"],"E07")?,b,flag.clone())?
                    };
                    if resolved!=expected{return Err("E_INTERPRETATION: output differs from approved input".into())}
                    interpreted=Some(operative::digest("phone-interpreted-input",&resolved)?);
                    probe["case"]=resolved;
                }
            }else if q["edition"]["baseline"]["dependencies"]["E07"]!=q["edition"]["candidate"]["dependencies"]["E07"]{
                return Err("E_SCOPE: no crossed interpreter input".into())
            }
            let rules=&q["edition"][dependencies(index,width(q))]["operators"];
            if rules.as_array().is_some_and(|items|!items.is_empty()){probe["visualKnowledge"]=rules.clone();}
            probe["editionTarget"]=row["target"].clone();
            probe["producerNamespace"]=q["target"]["namespace"].clone();
            probe["producerSha256"]=q["target"][format!("{side}Sha256")].clone();
        }
        let held=crate::native_program::value_bytes(&probe,b.limits.memory_bytes,0)?;
        let cap=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: sealed observation input")?;
        b.with_memory_cap(cap,|b|{
            if q["profile"]=="E09"&&q.get("edition").is_some(){
                let mut value=creator::observe(q,side,&probe["case"],row,a,id,index,b,flag,retained)?;
                if let Some(digest)=interpreted{value[input_field]=json!(digest);}
                return Ok(value)
            }
            let mut session=open(q,side,b)?;
            if q.get("edition").is_some()&&q["profile"]=="E08"{
                let path=modalities::identification_original(a,&probe["original"],b)?;
                let mut value=session.phone_identification(&probe,&path,b,flag)?;
                if let Some(digest)=interpreted{value[input_field]=json!(digest);}
                return Ok(value)
            }
            let mut canvas=None;
            let reference=if q.get("edition").is_some()&&matches!(q["profile"].as_str(),Some("E01"|"E02")){
                let (truth,source)=modalities::visual(a,&probe["canvas"],&probe["target"],b)?;
                canvas=Some((source,modalities::scratch(a,id,index,0)?,modalities::scratch(a,id,index,1)?));
                Some(truth)
            }else if q["profile"]=="E03"&&q.get("edition").is_some()&&probe["target"].is_object(){
                Some(modalities::geometry(a,&probe["target"])?)
            }else if q["profile"]=="E07"&&q.get("edition").is_some(){
                Some(modalities::scratch(a,id,index,2)?)
            }else if q["profile"]=="E04"&&q.get("edition").is_some(){
                Some(modalities::animation(a,&probe["target"],b)?)
            }else{modalities::pcm(a,&probe["target"],b)?};
            let mut value=if let Some(pair)=probe.get("voiceContrast"){
                let other=modalities::pcm(a,&pair["wave"],b)?.ok_or("E_EVIDENCE: private contrast WAV")?;
                session.phone_contrast(&probe,reference.ok_or("E_EVIDENCE: private reference WAV")?,other,b,flag)?
            }else if probe.get("animationEmission").is_some()&&probe["editionTarget"]!="window"{
                session.phone_directed_export(&probe,reference.ok_or("E_EVIDENCE: private animation reference")?,
                    modalities::scratch(a,id,index,3)?,b,flag)?
            }else{session.phone_observe(&probe,reference,canvas,b,flag)?};
            if let Some(digest)=interpreted{value[input_field]=json!(digest);}
            Ok(value)
        })
    })();
    b.limits=old;
    b.check()?;
    observed
}
fn arm(q:&Value,a:&Authority,id:&str,index:usize,row:&Value,side:&str,b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<()>{
    let name=format!("arm-{id}-{index}.json");
    let started=format!("intent-{id}-{index}.json");
    let mut intent=json!({"allocation":id,"index":index,"side":side,"revision":q["target"][side]});
    if q.get("edition").is_some(){
        intent["dependencies"]=q["edition"][dependencies(index,width(q))]["dependencies"].clone();
    }
    let interrupted=a.root.join(&started).try_exists()?;
    if !interrupted{
        let mark=a.envelope("phone-arm-intent",&intent)?;
        a.new_file(&started,&mark,b)?;
    }
    // A missing result after the durable start is an interrupted attempt,
    // never a reason to run a second, adaptively selected sample.
    let mut result=intent;
    if !interrupted{
        let observed=observe(q,a,id,index,row,side,b,flag,None);
        match observed{
            Ok(value)=>result["observation"]=value,
            Err(error)=>{
                let reason=error.to_string();
                result["failure"]=json!(reason.split(':').next().unwrap_or("failed").chars().take(64).collect::<String>());
            }
        }
        result["resources"]=b.receipt();
    }else{result["failure"]=json!("interrupted-after-intent");}
    b.charge(6_400_000,0)?;
    let envelope=a.envelope("phone-observed-arm",&result)?;
    a.new_file(&name,&envelope,b)
}
fn trial(a:&Authority,allocation:&Allocation,contract:&Contract,row:&Value,index:usize,side:&str,b:&mut Budget<'_>)->Result<(Trial,Value)>{
    let sensor=modalities::instrument(&contract.profile,contract.activation=="whole_revision")?;
    let path=a.root.join(format!("arm-{}-{index}.json",allocation.id));
    let envelope=operative::transactions::read_json_bounded(&path,65536,b)?;
    b.charge(6_400_000,0)?;
    let record=a.verify(&envelope,"phone-observed-arm")?;
    let expected=if side=="baseline"{&contract.baseline}else{&contract.candidate};
    if record["allocation"]!=allocation.id||record["index"]!=index||record["side"]!=side||record["revision"]!=expected.as_str(){
        return Err("E_INTEGRITY: mismatched signed observation".into())
    }
    if sensor.whole{
        let stride=if contract.dependency_changed(){4}else{2};
        let pins=if dependencies(index,stride)=="baseline"{&contract.dependencies_before}else{&contract.dependencies_after};
        if record["dependencies"]!=serde_json::to_value(pins)?{return Err("E_STALE: crossed arm closure".into())}
    }
    let (source,input)=modalities::evidence(&sensor,row)?;
    let group=allocation.evidence_groups.get(&source).ok_or("E_EVIDENCE: original not allocated")?;
    let mut value=Trial{evidence:source,independent_group:group.clone(),stratum:sensor.condition(row)?.into(),input_digest:input,
        seed:"00".repeat(32),budget:contract.resource_ceilings.clone(),output_digests:BTreeMap::new(),losses:BTreeMap::new(),
        exact_results:BTreeMap::new(),resources:if record["resources"].is_object(){serde_json::from_value(record["resources"].clone())?}else{BTreeMap::new()},
        completed:false};
    if record.get("failure").is_some(){return Ok((value,Value::Null))}
    let observation=&record["observation"];
    if observation["revision"]!=expected.as_str(){return Err("E_INTEGRITY: observed wrong producer".into())}
    if observation["canonicalWrite"]!=false||observation["qualityAccepted"]!=false{
        return Err("E_SCOPE: observation carried product authority".into())
    }
    if sensor.whole&&row["case"].get("utterance").is_some(){
        let mut expected=row["case"].clone();
        expected.as_object_mut().ok_or("E_TYPE: expected production arguments")?.remove("utterance");
        let direct=!contract.dependencies_before.contains_key("E07")&&!contract.dependencies_after.contains_key("E07");
        let (domain,field,role)=if direct&&matches!(contract.profile.as_str(),"E01"|"E02"|"E03"|"E04"|"E05"){("phone-direct-specialist-input/1","directInput","asterion.specialist.direct-input")}
            else if direct&&contract.profile=="E06"{("phone-direct-voice-input/1","directInput","asterion.voice.direct-input")}
            else if direct&&contract.profile=="E08"{("phone-direct-identification-input/1","directInput","asterion.identification.direct-input")}
            else if direct&&contract.profile=="E09"{("phone-direct-creator-input/1","directInput","asterion.creator.direct-input")}
            else{("phone-interpreted-input","resolvedInput","asterion.request.resolve")};
        let digest=operative::digest(domain,&expected)?;
        if observation[field]!=digest{return Err("E_INTEGRITY: missing matched production input".into())}
        value.output_digests.insert(role.into(),digest);
    }
    if sensor.whole&&sensor.profile=="E09"{
        creator::verify(a,&allocation.id,index,observation,row,&record["dependencies"],b)?;
    }
    modalities::check_export(row,observation)?;
    let errors=&observation["errors"];
    if sensor.profile=="E07"&&contract.capabilities.get(sensor.role).is_some_and(|cap|cap.exact_checks.contains("compare-actual-writer-controller-documents/1"))&&
        !matches!(errors["writerControllerComparison"].as_str(),Some("nexus.writer-controller-refresh/1"|"nexus.writer-semantic-documents/1")){
        return Err("E_INTEGRITY: missing actual matched Writer controller document observation".into())
    }
    value.losses.insert(sensor.metric.into(),modalities::loss(&sensor,errors,row)?);
    value.output_digests.insert(sensor.role.into(),operative::field(observation,"outputDigest")?.into());
    value.completed=true;Ok((value,errors.clone()))
}
fn signed_batch(q:&Value,a:&Authority,allocation:&Allocation,rows:&[Value],b:&mut Budget<'_>)->Result<Next>{
    let contract=allocation.competence.as_ref().ok_or("E_INTEGRITY: missing contract")?;
    let sensor=modalities::instrument(&contract.profile,contract.activation=="whole_revision")?;
    let stride=if contract.dependency_changed(){4}else{2};
    let names=if stride==4{vec!["previous/previous","previous/candidate","candidate/previous","candidate/candidate"]}
        else{vec!["previous/previous","candidate/candidate"]};
    let mut cells=BTreeMap::new();
    for &name in &names{
        let after=name.starts_with("candidate/");
        cells.insert(name.to_string(),Cell{
            producer:if after{contract.candidate.clone()}else{contract.baseline.clone()},
            producer_sha256:if after{contract.candidate_sha256.clone()}else{contract.baseline_sha256.clone()},
            dependencies:if name.ends_with("/candidate"){contract.dependencies_after.clone()}else{contract.dependencies_before.clone()},
            trials:BTreeMap::new()});
    }
    let mut pairs=Vec::new();let mut exact=true;
    for (i,row) in rows.iter().enumerate(){
        let mut arms=Vec::new();
        for (k,name) in names.iter().enumerate(){
            arms.push(trial(a,allocation,contract,row,stride*i+k,if name.starts_with("candidate/"){"candidate"}else{"baseline"},b)?);
        }
        let (left,prior)=&arms[0];let (right,next)=&arms[stride-1];
        let mut protected=left.completed&&right.completed&&modalities::preserve(&sensor,prior,next)?;
        // A missing cross arm or a joint loss worse than either isolated
        // change vetoes promotion. Interaction contrasts are diagnostic.
        if stride==4{
            for (cross,errors) in &arms[1..3]{
                protected=protected&&cross.completed&&modalities::preserve(&sensor,errors,next)?&&
                    right.losses[sensor.metric]<=cross.losses[sensor.metric];
            }
        }
        exact&=protected;
        if left.completed&&right.completed{
            pairs.push(PairedObservation{metric:sensor.metric.into(),stratum:left.stratum.clone(),independent_group:left.independent_group.clone(),
                baseline_loss:left.losses[sensor.metric],candidate_loss:right.losses[sensor.metric]});
        }
        // The new contrast check is conjunctive with all existing
        // waveform/timeline protections. Historical allocations retain
        // exactly the original signed check and never gain a new claim.
        for check in &allocation.policy.exact_checks{
            if check=="protect-exact-drawings-and-interior-motion"&&protected&&left.stratum=="drawn-interval"&&
                (next.get("interiorFrames").is_none()||prior.get("interiorFrames").is_none()){
                return Err("E_INTEGRITY: missing independent interior comparison".into())
            }
            if check=="independent-multiview-and-articulation"&&protected&&
                (next.get("rigUnresolved").is_none()||prior.get("rigUnresolved").is_none()){
                return Err("E_INTEGRITY: missing independent rig comparison".into())
            }
            if check=="independent-minimal-pair-and-clock"&&protected&&
                (next.get("contrastMiss").is_none()||prior.get("contrastMiss").is_none()){
                return Err("E_INTEGRITY: missing independent contrast observations".into())
            }
        }
        for check in &allocation.policy.exact_checks{
            arms[stride-1].0.exact_results.insert(check.clone(),protected);
        }
        for (name,(value,_)) in names.iter().zip(arms){
            cells.get_mut(*name).ok_or("E_INTEGRITY: missing cell")?.trials.insert(i.to_string(),value);
        }
    }
    let observed=Observation{allocation:allocation.id.clone(),contract_digest:contract.digest()?,cells};
    let value=serde_json::to_value(observed)?;
    let proof=a.envelope("competence-observation",&value)?;
    a.new_file(&format!("observed-{}.json",allocation.id),&proof,b)?;
    let batch=EvaluationBatch{allocation:allocation.id.clone(),baseline:contract.baseline.clone(),candidate:contract.candidate.clone(),
        evaluator_revision:allocation.policy.evaluator_revision.clone(),truth_revision:allocation.policy.truth_revision.clone(),
        attempted:rows.len()as u64,completed:pairs.len()as u64,observations:pairs,exact_results:allocation.policy.exact_checks.iter().map(|key|(key.clone(),exact)).collect(),
        signed_by:a.namespace.clone(),signature:Value::Null};
    let mut body=serde_json::to_value(&batch)?;
    body.as_object_mut().ok_or("E_TYPE: batch")?.remove("signature");
    let signature=a.envelope("evaluation-batch",&body)?;
    body["signature"]=signature["proof"].clone();
    Ok(Next::Evaluate(json!({"target":q["target"],"batch":body,"deliverIndependentOutcome":true,
        "competenceObservation":value,"competenceObservationProof":proof["proof"]})))
}
// Byte-exact SHA-256 of native_phone_review.rs + native_production_probe.rs
// + operative/evolution.rs + native_competence.rs, in the original order at
// 3554a2d3 and efb182a6. No legacy digest can mint a new allocation. Only
// authenticated state for the original unchanged entailment rule can resume;
// a different profile, policy or observation instrument remains stale.
fn writing_compatibility(allocation:&Allocation,q:&Value,b:&mut Budget<'_>)->Result<bool>{
    let policy=&allocation.policy;
    if q["profile"]!="E07"||!matches!(policy.evaluator_revision.as_str(),
        "8759809b6ba0e07cf5da5cbb3c48a6fc1763b492d99a9896391e76c52226a219"|
        "b39689148269ed92992b3484d163ee6c6e0c89968a2f7574711f2ddef59831b8"){
        return Ok(false)
    }
    let Some(c)=&allocation.competence else{return Ok(false)};
    let limits:Limits=serde_json::from_value(q["budget"].clone())?;
    let role="semantic-entailment";
    let p=ReleasePolicy{id:format!("phone/{}/{role}/1",allocation.namespace),evaluator_revision:policy.evaluator_revision.clone(),
        truth_revision:policy.truth_revision.clone(),alpha:0.05,authorized_scope:one(role),
        exact_checks:one("preserve-correct-decisions"),minimum_coverage:1.0,
        metrics:vec![MetricPolicy{id:"half-squared-probability-error".into(),strata:one(CONDITION),minimum_groups:12,
            loss_min:0.,loss_max:1.,allowed_degradation:0.,required_gain:Some(0.01),alpha_share:1.}]};
    let exact=serde_json::to_value(&p)?;
    if serde_json::to_value(policy)?!=exact||allocation.policy_digest!=operative::digest("release-policy",&exact)?||
        allocation.scope!=one(role)||allocation.release!=p.id||c.profile!="E07"||c.activation!="scoped_components"||
        !c.dependencies_before.is_empty()||!c.dependencies_after.is_empty()||c.components.len()!=1||c.capabilities.len()!=1||
        !c.components.contains_key(role)||!c.capabilities.contains_key(role)||c.candidate!=allocation.candidate||c.baseline!=allocation.baseline||
        c.resource_ceilings!=BTreeMap::from([("work".into(),limits.work),("readBytes".into(),limits.read_bytes),
            ("outputBytes".into(),limits.output_bytes),("branches".into(),limits.branches)]){
        return Ok(false)
    }
    c.validate(policy,&allocation.scope,b)?;
    Ok(true)
}
// Observations are installed in increasing order under the evaluator
// lock. Locate the next slot without rescanning all previous pathnames.
// This is only a scheduling hint. Adjudication still authenticates every
// arm in the exact frozen roster. Missing records can never produce a win.
fn frontier(a:&Authority,id:&str,total:usize,b:&mut Budget<'_>)->Result<usize>{
    let mut lo=0;let mut hi=total;
    while lo<hi{
        b.charge(100,0)?;
        let mid=lo+(hi-lo)/2;
        if a.root.join(format!("arm-{id}-{mid}.json")).try_exists()?{lo=mid+1}else{hi=mid}
    }
    if lo<total&&lo+1<total{
        b.charge(200,0)?;
        let next=lo+1;
        if a.root.join(format!("arm-{id}-{next}.json")).try_exists()?||
            a.root.join(format!("intent-{id}-{next}.json")).try_exists()?{
            return Err("E_INTEGRITY: discontinuous sealed observations".into())
        }
    }
    Ok(lo)
}
pub(super) fn advance(q:&Value,a:&Authority,state:&mut State,parent:Option<String>,b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<Next>{
    let sensor=modalities::instrument(operative::field(q,"profile")?,q.get("edition").is_some())?;
    if q["independentCustody"]!=true||InitialComparison::target(&q["target"])?.is_some(){
        return Err("E_PERMISSION: separately controlled sealed references required".into())
    }
    let rows=q["cases"].as_array().ok_or("E_TYPE: independent cases")?;
    let stride=width(q);
    let total=rows.len().checked_mul(stride).ok_or("E_LIMIT: review arms")?;
    let mut identity=json!({"target":q["target"],"issuer":a.namespace,
        "producerTrust":q["producerTrust"],"budget":q["budget"],"cases":rows,"excluded":q["excluded"],"predecessor":q["predecessor"],"profile":q["profile"]});
    if let Some(edition)=q.get("edition"){
        identity["edition"]=edition.clone();
        if q.get("historicalReplay").is_some(){return Err("E_SCOPE: whole production uses its approved workload monitor".into())}
    }
    if let Some(generation)=q.get("generation"){
        decode_hex::<32>(generation.as_str().ok_or("E_TYPE: review generation")?)?;
        identity["generation"]=generation.clone();
    }
    if let Some(mode)=q.get("productionMatrix"){
        if !sensor.whole||q.get("generation").is_none()||mode!="sealed-matched-axes/1"{
            return Err("E_SCOPE: prospective full production matrix required".into())
        }
        identity["productionMatrix"]=mode.clone();
    }
    if let Some(grant)=q.get("productionMonitor"){
        if !sensor.whole||q.get("generation").is_none()||
            !(grant=="retired-production/1"||grant==monitor::MATCHED&&q["productionMatrix"]=="sealed-matched-axes/1"){
            return Err("E_PERMISSION: a separate historical production check grant is required".into())
        }
        identity["productionMonitor"]=grant.clone();
    }
    if q.get("productionReplay").is_some()&&(q.get("productionMonitor").is_none()||q.get("reviewControl").is_some()||
        q.get("historicalReplay").is_some()){
        return Err("E_SCOPE: production monitoring is separate from observation and release authority".into())
    }
    let id=operative::digest("phone-qualification/1",&identity)?;
    drop(identity);
    // Reservation is a terminal operation for this invocation, never a
    // hint to start an arm. Even a retried or delayed command can only
    // return the exact same unexposed reservation or fail closed.
    if q["reviewControl"]=="reserve"{
        if q.get("historicalReplay").is_some()||q.get("generation").is_none()||
            rows.len()<3||(total as u64).saturating_mul(65536)>b.limits.memory_bytes/2{
            return Err("E_SCOPE: complete fresh review reservation required".into())
        }
        if a.root.join(format!("intent-{id}-0.json")).try_exists()?||a.root.join(format!("arm-{id}-0.json")).try_exists()?{
            return Err("E_INTEGRITY: previously attempted comparison".into())
        }
        if let Some(allocation)=state.allocations.get(&id){
            let keys=state.sealed.allocated.get(&id).ok_or("E_PERMISSION: this review is no longer reserved")?;
            if allocation.state!="allocated"||!keys.is_disjoint(&state.sealed.retired)||
                allocation.exposure_digest.is_some()||allocation.observation_digest.is_some()||
                allocation.batch_digest.is_some()||allocation.review_digest.is_some()||allocation.competence_profile.is_some(){
                return Err("E_PERMISSION: this reservation is no longer unused".into())
            }
        }else{
            if state.sealed.allocated.contains_key(&id){return Err("E_INTEGRITY: reservation record missing".into())}
            freeze(q,&id,rows,a,state,parent,b,flag)?;
        }
        return Ok(progress(&id,"reserved",0,total))
    }
    // Inspect the authoritative ledger under the same exclusive lock as
    // exposure. A lost JNI response can never establish non-exposure.
    if let Some(action)=q.get("reviewControl"){
        if q.get("historicalReplay").is_some()||!matches!(action.as_str(),Some("status"|"withdraw")){
            return Err("E_PERMISSION: invalid review control".into())
        }
        let Some(allocation)=state.allocations.get_mut(&id)else{
            if state.sealed.allocated.contains_key(&id)||a.root.join(format!("intent-{id}-0.json")).try_exists()?||
                a.root.join(format!("arm-{id}-0.json")).try_exists()?{
                return Err("E_INTEGRITY: incomplete allocation history".into())
            }
            return Ok(progress(&id,"unallocated",0,total))
        };
        if action=="withdraw"&&allocation.state=="allocated"{
            if allocation.exposure_digest.is_some()||allocation.observation_digest.is_some()||allocation.batch_digest.is_some()||
                allocation.review_digest.is_some()||allocation.competence_profile.is_some()||
                a.root.join(format!("intent-{id}-0.json")).try_exists()?||a.root.join(format!("arm-{id}-0.json")).try_exists()?{
                return Err("E_INTEGRITY: exposure or attempt recorded".into())
            }
            let keys=state.sealed.allocated.remove(&id).ok_or("E_INTEGRITY: missing reservation")?;
            if !keys.is_disjoint(&state.sealed.retired){return Err("E_INTEGRITY: reservation overlaps retired evidence".into())}
            // Keep the frozen record, signed tombstone and spent alpha. Do
            // not decrement release_trials or touch the retired set.
            allocation.state="withdrawn".into();
            a.store(state,parent,b)?;
            return Ok(progress(&id,"withdrawn",0,total))
        }
        let done=frontier(a,&id,total,b)?;
        let phase=match allocation.state.as_str(){
            "allocated"=>"reserved","withdrawn"=>"withdrawn","reviewed"=>"reviewed",
            "exposed" if done==0&&!a.root.join(format!("intent-{id}-0.json")).try_exists()?=>"retired-before-exposure",
            "exposed" if done<total=>"observing","exposed"|"consumed"=>"adjudicating",
            _=>return Err("E_INTEGRITY: unknown review phase".into())
        };
        return Ok(progress(&id,phase,done,total))
    }
    if rows.len()<3||(total as u64).saturating_mul(65536)>b.limits.memory_bytes/2{
        return Err("E_RESOURCE_EXHAUSTED: observation replay workspace".into())
    }
    if let Some(check)=q.get("historicalReplay").or_else(||q.get("productionReplay")){
        if check["allocation"]!=id||!state.allocations.contains_key(&id){
            return Err("E_STALE: no such retired allocation".into())
        }
    }
    let Some(allocation)=state.allocations.get_mut(&id)else{
        if q.get("productionReplay").is_some(){return Err("E_PERMISSION: monitoring cannot allocate evidence".into())}
        freeze(q,&id,rows,a,state,parent,b,flag.clone())?;
        return Ok(progress(&id,"reserved",0,total))
    };
    if rows.iter().any(|r|r["writing"].get("carryDigests").is_some())&&
        (!allocation.policy.exact_checks.contains(consequences::CHECK)||!sensor.whole||sensor.profile!="E07"){
        return Err("E_PERMISSION: consequence propagation is outside this sealed review".into())
    }
    let recall=rows.iter().any(|r|r["writing"].get("earlierSection").is_some()||r["writingTruth"].get("recall").is_some());
    if recall!=allocation.policy.exact_checks.contains(consequences::RECALL_CHECK)||
        recall&&(sensor.profile!="E07"||!sensor.whole||!allocation.policy.exact_checks.contains(consequences::CHECK)||
            q["productionMatrix"]!="sealed-matched-axes/1"){
        return Err("E_PERMISSION: earlier passage recall is outside the frozen comparison".into())
    }
    let matrix=q.get("productionMatrix").is_some();
    if matrix!=allocation.policy.exact_checks.contains(crate::native_competence::MATRIX){
        return Err("E_PERMISSION: observation matrix outside frozen production grant".into())
    }
    let spatial=sensor.whole&&sensor.profile=="E08"&&modalities::spatial_extension(rows);
    if spatial!=allocation.policy.exact_checks.contains(modalities::SPATIAL_CHECK)||spatial&&!matrix{
        return Err("E_PERMISSION: spatial-only observations need their own prospective matched review".into())
    }
    let roster=sensor.whole&&sensor.profile=="E08"&&modalities::roster_extension(rows);
    if roster!=allocation.policy.exact_checks.contains(modalities::ROSTER_CHECK)||roster&&!matrix{
        return Err("E_PERMISSION: mixed roster and negative observations need a prospective paired review".into())
    }
    let sound=sensor.whole&&sensor.profile=="E05"&&modalities::sound_extension(rows);
    if sound!=allocation.policy.exact_checks.contains(modalities::SOUND_CHECK)||sound&&!matrix{
        return Err("E_PERMISSION: arrangement controls outside the prospective Sound contract".into())
    }
    let paired_voice=sensor.whole&&sensor.profile=="E06"&&modalities::voice_extension(rows);
    if paired_voice!=allocation.policy.exact_checks.contains(modalities::VOICE_CHECK)||paired_voice&&!matrix{
        return Err("E_PERMISSION: phrase transitions outside the prospective Voice contract".into())
    }
    let png=modalities::emission(&sensor,rows)?;
    if png!=allocation.policy.exact_checks.contains(modalities::publication(sensor.profile)){
        return Err("E_PERMISSION: progressive output not covered by this sealed review".into())
    }
    let textured=modalities::material_views(&sensor,rows)?;
    if textured!=allocation.policy.exact_checks.contains(modalities::MATERIAL_CHECK)||
        textured&&(!matrix||!allocation.policy.exact_checks.contains("independent-multiview-and-articulation")){
        return Err("E_PERMISSION: unapproved Geometry material observation".into())
    }
    let apng=modalities::animation_emission(&sensor,rows)?;
    if apng!=allocation.policy.exact_checks.contains(modalities::APNG_CHECK)||apng&&!matrix{
        return Err("E_PERMISSION: unapproved animation publication".into())
    }
    let proposals=creator::proposals(rows)?;
    if proposals!=allocation.policy.exact_checks.contains(creator::PROPOSALS)||
        proposals&&(!sensor.whole||sensor.profile!="E09"||!matrix||!png||allocation.policy.evaluator_revision!=modalities::revision()){
        return Err("E_PERMISSION: proposal tasks require their prospective Creator inventory".into())
    }
    let disclosures=rows.iter().any(|r|r["direction"].get("boundaryInputs").is_some());
    if disclosures!=allocation.policy.exact_checks.contains("protect-exact-drawings-and-interior-motion")||
        disclosures&&(!sensor.whole||sensor.profile!="E04"){
        return Err("E_PERMISSION: drawing inputs are outside this sealed review".into())
    }
    // 1b8a5ff: exact SHA-256 over all 54 previously shipped instrument
    // sources in order. Never let a retired allocation acquire a newer
    // controlled observation via an earlier compatibility clause.
    let revision=modalities::revision();
    if allocation.policy.evaluator_revision!=revision&&allocation.policy.exact_checks.iter().any(|key|
        key.as_str()!=sensor.check&&!matches!(key.as_str(),crate::native_competence::MATRIX|modalities::ROSTER_CHECK|
            modalities::PNG_CHECK|modalities::LAYOUT_CHECK|consequences::CHECK|
            "protect-exact-drawings-and-interior-motion"|"independent-multiview-and-articulation"|
            "independent-minimal-pair-and-clock")){
        return Err("E_STALE: historical evaluator cannot authorize a new measurement".into())
    }
    if allocation.policy.truth_revision!=operative::digest("phone-independent-originals",&q["cases"])?||
        (allocation.policy.evaluator_revision!=revision&&
            allocation.policy.evaluator_revision!="aa3f16f44f6fb95089f757945d229e669099a6bb22b97ec47d4e60e9177bcd65"&&
            // Exact engineering baseline before matched post-activation replay.
            // No historical approval ever authorized the new extra controls.
            !(allocation.policy.evaluator_revision=="38bed2f32332f654ef68aa3071085d78cee295afa41a92b9a18ba991e253687b"&&
                q["productionMonitor"]!=monitor::MATCHED&&!roster)&&
            // Synchronized replay checkpoint dc147eb, before the E08
            // negative and mixed-roster controls were available.
            !(allocation.policy.evaluator_revision=="4fb94ef08a910b45be5f8daac6c0ca735304a7881d8c923e74774166eb308d5e"&&!roster)&&
            !(allocation.policy.evaluator_revision=="defa5205770262fda6efa87a02430000fda2f093e6b29576db3ae8243b771606"&&!matrix)&&
            !(allocation.policy.evaluator_revision=="1036ed596145d0b8d185681ae56260a14c13ba70ba1f942ed55cf497ad229c11"&&
                !(sensor.profile=="E09"&&png))&&
            !(allocation.policy.evaluator_revision=="4b3965b595caf2a405d502384b4d78a2cba7c5490fba43f3738e5d91a8bb11b6"&&!png)&&
            allocation.policy.evaluator_revision!="c09aafae9220db75f941e8cbd86c3c0cc949923af069a84b319a54f994bacd55"&&
            !(allocation.policy.evaluator_revision=="3dfa69f0158e5fcf4996bdae2c1a15aea320439f9a77f42f33a956685d42271e"&&!disclosures)&&
            !(allocation.policy.evaluator_revision=="69df2df00339aff1efef54d6cf32aca13b7116e8265fb7aeae0772c3039c511a"&&
                sensor.profile=="E07"&&!rows.iter().any(|r|r["writing"].get("carryDigests").is_some()))&&
            !(allocation.policy.evaluator_revision=="ac69e0f28406f5a0cc0f43ad7ff3c87fc9c8a63ad6062802850104aad4ea50b6"&&
                !rows.iter().any(|r|r["writing"].get("carryDigests").is_some()))&&
            allocation.policy.evaluator_revision!="595ba22309aeca2f4b0a44736c54dde24c2d29f3587b6de866fe7d8d17230e39"&&
            allocation.policy.evaluator_revision!="e62ec0388ba9d0ad80460ed197d066a2329229913520f678280f8232f7e720e9"&&
            allocation.policy.evaluator_revision!="99b164681ef8c3c50b1b6bc17d8d01205e90bebdd7f7b4accf99a845e371dd77"&&
            allocation.policy.evaluator_revision!="b4fbc1cbdd25a79776ec4d8040ed7d094bc5c3cbb619f341a185acb85ec9b8b3"&&
            allocation.policy.evaluator_revision!="a3fa8bf6fc946a9c63255cef9690a17a8a6ebbb20eb55ca01970ac464153dde6"&&
            !(allocation.policy.evaluator_revision=="1a3c215bbd3ff939279606e61ee9565772388f35c4d21fbd0f578938933649a6"&&
                !(q["profile"]=="E09"&&q.get("edition").is_some()))&&
            !(allocation.policy.evaluator_revision=="f2f58c2e68bb83644432d488e26f794647292fd5068648d37e812e32d285ba4e"&&
                !(q["profile"]=="E09"&&q.get("edition").is_some()))&&
            !(allocation.policy.evaluator_revision=="dc24b904d477bbc899ce329cf5014eeea9f08be1142d6ea00d7ed639f4e84e5d"&&
                !(q["profile"]=="E08"&&q.get("edition").is_some()))&&
            allocation.policy.evaluator_revision!="a4995659ac2aa2fce3e70480bf6498d9d09add5469101c7e423a13da35f80714"&&
            allocation.policy.evaluator_revision!="d9f832435e94aecdb7ba4fecc031270dccf21a520606a0f8e2252e6fbf9fc315"&&
            allocation.policy.evaluator_revision!="a9d7b83b2ec2e438472a0a1ce55c0580af20d588466040aa21d4c1d69b3dff82"&&
            !(allocation.policy.evaluator_revision=="3004c4117aec7c8f37f0b6592656140c22dd059b3d35dabe5832e99b0ee42a6e"&&
                !(q["profile"]=="E04"&&q.get("edition").is_some()))&&
            allocation.policy.evaluator_revision!="cdae2d73d42223a98e9dd2b745aacabe1679a72180b7bc3ec3681784e0a0ac47"&&
            allocation.policy.evaluator_revision!="911443f337251bc7dd2c27c3733adf4d183923bea332e3039232104cddaa8594"&&
            !(allocation.policy.evaluator_revision=="cda814916096106e4dd27dbc2faa62685e02bbcba23732237a18ed906d59cce7"&&
                !(q["profile"]=="E05"&&q.get("edition").is_some()))&&
            allocation.policy.evaluator_revision!="4bccc7d27b4904d22f7bc975cf6a6999ef1d01d1663ce260830076c067c32b56"&&
            allocation.policy.evaluator_revision!="c5990ad95fdedbf00f3d9f9f6543f2e5c6ce215c72cc7845fdfb9abc371e0bcc"&&
            allocation.policy.evaluator_revision!="0cc0123f9d72760b285b02be659ad6e65d54adc1b48a2a40936bab301c02ade7"&&
            allocation.policy.evaluator_revision!="9fce2ce5182d8ae894cc6b137d05b697e148b232d37c9bedaf8b8200eb25f170"&&
            allocation.policy.evaluator_revision!="6b1b47a454d9aa5f1fec66aff54e3b983a7c5f237e90ad613752da5ce96a9602"&&
            allocation.policy.evaluator_revision!="b482264c2f79c226379da48e6957555512eb73dfe6013c0d1c3880a19531165b"&&
            allocation.policy.evaluator_revision!="59594c40d51f8adbd288e073759406284ce4775086f46207e5d2443904e17e58"&&
            allocation.policy.evaluator_revision!="3a1add33fd3e4e860a938c7ca350a1133bf0ca6f4992635b69bc738aae2ab74a"&&
            allocation.policy.evaluator_revision!="5e57a44de53c1f0364762411c6393e0b7cbc9c12f22b75ce0070ea3e29a919d2"&&
            !(allocation.policy.evaluator_revision==LEGACY&&q.get("generation").is_none())&&!writing_compatibility(allocation,q,b)?){
        return Err("E_STALE: sealed evidence or native evaluator revision changed".into())
    }
    if let Some(check)=q.get("productionReplay"){
        return monitor::replay(q,check,a,allocation,rows,b,flag)
    }
    if let Some(check)=q.get("historicalReplay"){
        // No release verdict or novel observation may come out of this path.
        let certificate=allocation.competence_profile.as_deref().ok_or("E_PENDING: qualified profile required")?;
        if allocation.state!="reviewed"||check["certificate"]!=certificate{
            return Err("E_PERMISSION: exact qualified historical profile required".into())
        }
        let index=usize::try_from(check["index"].as_u64().ok_or("E_TYPE: historical case index")?)?;
        let row=rows.get(index).ok_or("E_SCOPE: historical case")?;
        let contract=allocation.competence.as_ref().ok_or("E_INTEGRITY: retained contract")?;
        let (old,_)=trial(a,allocation,contract,row,index*2+1,"candidate",b)?;
        let expected=old.output_digests.get(sensor.role).ok_or("E_INCOMPLETE: historical output")?;
        let session=open(q,"candidate",b)?;
        let observed=if sensor.profile=="E07"{
            session.routed_entailment(&json!({"expected":contract.candidate,"case":row["case"]}),b,flag)?
        }else{
            let probe=modalities::probe(q,row,a,"candidate",true,b)?;
            session.phone_observe(&probe,None,None,b,flag)?
        };
        let digest=operative::field(&observed,"outputDigest")?;
        let body=json!({"schema":"asterion.retired-replay/1","allocation":id,"certificate":certificate,
            "candidateSha256":contract.candidate_sha256,"index":index,"historical":true,
            "expected":expected,"actual":digest,"matched":digest==expected.as_str(),"resources":b.receipt()});
        let (receipt,_)=a.record(if sensor.profile=="E07"{"retired-entailment-replay"}else{"retired-scoped-replay"},&body,b)?;
        return Ok(Next::Progress(json!({"schema":"asterion.retired-replay/1","allocation":id,
            "index":index,"receipt":receipt,"matched":digest==expected.as_str(),"published":false})))
    }
    if allocation.state=="reviewed"{return Ok(Next::Progress(delivery(a,allocation,b)?))}
    if allocation.state=="allocated"{
        let contract=allocation.competence.as_ref().ok_or("E_INTEGRITY: competence contract")?;
        let body=json!({"allocation":id,"contractDigest":contract.digest()?,"candidate":allocation.candidate,
            "baseline":allocation.baseline,"policyDigest":allocation.policy_digest,"partitionDigest":allocation.partition_digest});
        allocation.exposure_digest=Some(operative::digest("competence-exposure",&body)?);
        allocation.state="exposed".into();
        state.sealed.retire(&id)?;
        a.store(state,parent,b)?;
        return Ok(progress(&id,"retired-before-exposure",0,total))
    }
    if !matches!(allocation.state.as_str(),"exposed"|"consumed")||allocation.exposure_digest.is_none(){
        return Err("E_INTEGRITY: sealed observation state".into())
    }
    let i=frontier(a,&id,total,b)?;
    if i<total{
        if allocation.state!="exposed"{return Err("E_INTEGRITY: consumed observation disappeared".into())}
        arm(q,a,&id,i,&rows[i/stride],if i%stride<stride/2{"baseline"}else{"candidate"},b,flag)?;
        return Ok(progress(&id,"observing",i+1,total))
    }
    signed_batch(q,a,allocation,rows,b)
}
