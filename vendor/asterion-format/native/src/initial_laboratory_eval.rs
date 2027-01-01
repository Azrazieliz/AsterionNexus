//! Independent held-out numerical observation of a private signed component.
//! No optimizer, candidate publication or writes to acquired tensor spans.
use super::*;
use crate::{native_session::{acquisition_storage::span_path,learning_cycle::Work},owned_inference};
use std::{cell::RefCell,collections::{BTreeMap,BTreeSet},io::Read,fs::File};
#[path="studio_spectral_observation.rs"]mod spectral_observation;
#[path="initial_raw_recognition_apertures.rs"]mod raw_apertures;

struct Parameters<'a>{work:&'a Work, saved:Option<&'a Value>, seed:&'a Value, declarations:&'a Value}
impl ParameterSource for Parameters<'_>{
    fn load(&self,local:&str,descriptor:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Tensor>{
        let name=descriptor["acquisitionKey"].as_str().unwrap_or(local);
        let declared=self.declarations.get(name).ok_or("E_MODEL: laboratory parameter declaration")?;
        let shape=owned_inference::integers(&descriptor["shape"])?;
        if declared["shape"]!=descriptor["shape"]{return Err("E_MODEL: laboratory parameter shape".into());}
        let Some(saved)=self.saved else{return owned_training::initialize(name,declared,self.seed,b,c)};
        let row=saved["parameters"].get(name).ok_or("E_INTEGRITY: laboratory acquired parameter")?;
        let record=&row["tensor"];
        let size=owned_inference::extent(&shape)?.checked_mul(4).ok_or("E_LIMIT: laboratory tensor bytes")?;
        if record["shape"]!=descriptor["shape"]||record["dtype"]!="f32le"||record["bytes"]!=size{
            return Err("E_INTEGRITY: laboratory tensor topology".into());
        }
        let mut bytes=Vec::with_capacity(size);
        for span in record["nativeSpans"].as_array().ok_or("E_TYPE: laboratory tensor span index")?{
            let count=span["bytes"].as_u64().filter(|n|*n>0&&*n<=size.saturating_sub(bytes.len())as u64).ok_or("E_INTEGRITY: laboratory span extent")?;
            b.charge(count*5+1,c)?;
            let path=span_path(&self.work.root,span)?;
            let meta=std::fs::symlink_metadata(&path)?;
            if !meta.file_type().is_file()||meta.len()!=count{return Err("E_INTEGRITY: changed laboratory parameter span".into());}
            let start=bytes.len();File::open(path)?.take(count+1).read_to_end(&mut bytes)?;
            if bytes.len()-start!=count as usize||span["sha256"]!=format!("{:x}",Sha256::digest(&bytes[start..])){
                return Err("E_INTEGRITY: laboratory parameter span hash".into());
            }
        }
        if bytes.len()!=size||record["sha256"]!=format!("{:x}",Sha256::digest(&bytes)){return Err("E_INTEGRITY: laboratory parameter digest".into());}
        Tensor::new(shape,bytes.chunks_exact(4).map(|w|f32::from_le_bytes(w.try_into().unwrap())).collect())
    }
}
fn objective_target(data:&Value,objective:&Value)->Result<Tensor>{
    // Match the native optimizer's exact target conversion: already-f32
    // cross-entropy labels are numerical observations, not an integer
    // wire representation. Request conversion only for real integer words.
    let conversion=if matches!(objective["kind"].as_str(),Some("cross_entropy"|"ctc"))&&
        !matches!(data["dtype"].as_str(),None|Some("float32"|"f32"|"<f4"|"f32le")){
        json!({"conversion":{"to":"f32","from":["int8","int16","int32","int64","uint8","uint16","uint32","uint64"],
            "rounding":"exact","purpose":"lossless-integer-index"}})
    }else{Value::Null};
    tensor_for(data,&conversion)
}
/// Reuse immutable authenticated weights across the same sealed evaluation,
/// never across checkpoints, owners or an optimizer. Reserve cache capacity
/// separately from the graph arena using the actual shape and reuse roster.
struct HeldParameters<'a>{
    source:&'a dyn ParameterSource,keys:BTreeSet<String>,values:RefCell<BTreeMap<String,Tensor>>
}
impl ParameterSource for HeldParameters<'_>{
    fn load(&self,name:&str,descriptor:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Tensor>{
        let key=descriptor["acquisitionKey"].as_str().unwrap_or(name);
        if !self.keys.contains(key){return self.source.load(name,descriptor,b,c);}
        if let Some(tensor)=self.values.borrow().get(key){
            if tensor.shape!=owned_inference::integers(&descriptor["shape"])?{return Err("E_INTEGRITY: held parameter cache shape".into());}
            b.charge(tensor.values.len()as u64+1,c)?;
            return Ok(tensor.clone());
        }
        let tensor=self.source.load(name,descriptor,b,c)?;
        b.charge(tensor.values.len()as u64+1,c)?;
        self.values.borrow_mut().insert(key.to_owned(),tensor.clone());
        Ok(tensor)
    }
}
fn held_cache(checked:&owned_graph::Checked,rows:&[Value],memory:u64)->Result<(BTreeSet<String>,u64)>{
    let mut usage=BTreeMap::<String,(u64,u64)>::new();
    let mut max_graph=0u64;let mut measured=BTreeMap::<String,u64>::new();
    let shape_bytes=|descriptor:&Value|->Result<u64>{
        (owned_inference::extent(&owned_inference::integers(&descriptor["shape"])?)?as u64)
            .checked_mul(4).ok_or("E_LIMIT: held tensor bytes".into())
    };
    for row in rows{
        let stage=checked.recipe["stages"].as_array().and_then(|v|v.iter().find(|s|s["name"]==row["stage"])).ok_or("E_MODEL: held-out stage")?;
        let name=operative::field(stage,"graph")?;
        let graph=checked.graphs.get(name).ok_or("E_MODEL: held-out graph")?;
        if !measured.contains_key(name){
            let mut extent=0u64;
            for descriptor in graph["inputs"].as_object().ok_or("E_MODEL: held graph inputs")?.values()
                .chain(graph["parameters"].as_object().ok_or("E_MODEL: held graph parameters")?.values())
                .chain(graph["nodes"].as_array().ok_or("E_MODEL: held graph nodes")?.iter()){
                extent=extent.checked_add(shape_bytes(descriptor)?).ok_or("E_LIMIT: held graph shape extent")?;
            }
            measured.insert(name.to_owned(),extent);
            max_graph=max_graph.max(extent);
        }
        let mut seen=BTreeSet::new();
        for (local,d) in graph["parameters"].as_object().ok_or("E_MODEL: held graph parameters")?{
            let key=d["acquisitionKey"].as_str().unwrap_or(local);
            if seen.insert(key){
                let bytes=shape_bytes(d)?.checked_add(key.len()as u64+256).ok_or("E_LIMIT: held cached weight")?;
                let row=usage.entry(key.to_owned()).or_insert((0,bytes));
                if row.1!=bytes{return Err("E_INTEGRITY: held shared parameter extent".into());}
                row.0+=1;
            }
        }
    }
    // Leave the entire conservative graph sum and additional transient
    // kernel allowance available; if that does not fit, do not cache.
    let budget=memory.saturating_sub(max_graph.saturating_mul(2)).min(memory/8);
    let mut ranked=usage.into_iter().filter(|(_,r)|r.0>1).collect::<Vec<_>>();
    ranked.sort_by(|a,b|b.1.0.cmp(&a.1.0).then_with(||b.1.1.cmp(&a.1.1)).then_with(||a.0.cmp(&b.0)));
    let mut used=0u64;let mut keys=BTreeSet::new();
    for (key,(_,size)) in ranked{if let Some(next)=used.checked_add(size).filter(|n|*n<=budget){used=next;keys.insert(key);}}
    Ok((keys,used))
}
fn loss(checked:&owned_graph::Checked,source:&dyn ParameterSource,rows:&[Value],memory:u64,work:u64,c:&AtomicBool,detail:bool)->Result<(Vec<f64>,BTreeMap<String,Vec<f64>>)>{
    let (keys,cache_bytes)=held_cache(checked,rows,memory)?;
    let retained=HeldParameters{source,keys,values:RefCell::new(BTreeMap::new())};
    let mut numeric=Numeric::new(memory.checked_sub(cache_bytes).ok_or("E_RESOURCE: held parameter cache")?,work);let mut losses=Vec::new();let mut objectives=BTreeMap::<String,Vec<f64>>::new();
    for row in rows{
        numeric.charge(1,c)?;
        let stage=checked.recipe["stages"].as_array().and_then(|v|v.iter().find(|s|s["name"]==row["stage"])).ok_or("E_MODEL: held-out stage")?;
        let graph=checked.graphs.get(operative::field(stage,"graph")?).ok_or("E_MODEL: held-out graph")?;
        let before=numeric.live_bytes;
        let result=(||->Result<f64>{
            let relocated=crate::owned_decode::creator_windows::training_graph(graph,stage,row,&mut numeric,c)?;
            let graph=relocated.as_ref().unwrap_or(graph);
            let mut input=BTreeMap::new();
            for(name,path)in stage["inputs"].as_object().ok_or("E_MODEL: held-out input binding")?{
                let pointer=path.as_str().ok_or("E_TYPE: held-out input pointer")?;
                let data=row["fields"].pointer(pointer).ok_or("E_EVIDENCE: held-out input absent")?;
                input.insert(name.clone(),tensor_for(data,&graph["inputs"][name])?);
            }
            let outputs=owned_inference::execute(graph,&input,&retained,&mut numeric,c)?;
            let mut total=0.;
            for objective in stage["objectives"].as_array().ok_or("E_MODEL: held-out objectives")?{
                let prediction=outputs.get(operative::field(objective,"output")?).ok_or("E_MODEL: held-out output")?;
                let data=row["fields"].pointer(operative::field(objective,"target")?).ok_or("E_EVIDENCE: held-out target absent")?;
                let target=objective_target(data,objective)?;
                let valid=objective["validity"].as_str().map(|p|->Result<Tensor>{
                    tensor_for(row["fields"].pointer(p).ok_or("E_EVIDENCE: held-out validity absent")?,&Value::Null)
                }).transpose()?;
                let loss=owned_training::objective(prediction,&target,valid.as_ref(),objective,&mut numeric,c)?.0;
                if detail{objectives.entry(operative::field(objective,"output")?.to_owned()).or_default().push(loss);}
                total+=loss;
            }
            if !total.is_finite()||total<0.{return Err("E_NUMERIC: held-out loss".into());}Ok(total)
        })();
        numeric.live_bytes=before;
        losses.push(result?);
    }
    Ok((losses,objectives))
}
/// A sealed exercise observes the same input/output contract, not the
/// internal hidden width. Authenticated neutral residual expansions may be
/// compared against their predecessor on precisely the same original teacher.
fn same_creator_observation_contract(actual:&Value,held:&Value)->bool{
    if actual["programs"]==held["programs"]&&actual["parameters"]==held["parameters"]{return true;}
    if actual["source"]["nativeEvolution"]["schema"]!=super::architecture_growth::RECORD||
        actual["source"]["nativeEvolution"]["behaviorAtInitialization"]!="residual-identity-over-finite-operands"||
        actual["boundaries"]!=held["boundaries"]||
        actual["source"]["ownedAssets"]["tokenizer"]!=held["source"]["ownedAssets"]["tokenizer"]{return false;}
    let (Some(a),Some(z))=(actual["programs"].as_object(),held["programs"].as_object()) else{return false;};
    if a.len()!=z.len(){return false;}
    fn output_shapes(graph:&Value)->Option<BTreeMap<String,Value>>{
        let mut result=BTreeMap::new();
        for (port,node) in graph["outputs"].as_object()?{
            let key=node.as_str()?;
            let descriptor=graph["nodes"].as_array()?.iter().find(|r|r["id"]==key)
                .or_else(||graph["inputs"].get(key)).or_else(||graph["parameters"].get(key))?;
            let shape=descriptor.get("shape")?;
            if !shape.is_array(){return None;}
            result.insert(port.clone(),shape.clone());
        }
        Some(result)
    }
    a.iter().all(|(name,graph)|z.get(name).is_some_and(|other|{
        graph["inputs"]==other["inputs"]&&output_shapes(graph).is_some_and(|shape|Some(shape)==output_shapes(other))
    }))
}
fn run(request_raw:&[u8],previous:&[u8],holdout_raw:&[u8],signer:Digest,root:std::path::PathBuf,maximum:u64,memory:u64,journal:JournalBudget,c:&AtomicBool)->Result<Vec<u8>>{
    let available=journal.available(learning_memory(memory),&[request_raw.len(),previous.len(),holdout_raw.len()],16<<20)?;
    let mut b=Budget::new(Limits{work:16_000_000_000,read_bytes:storage::read_window(maximum)?,memory_bytes:available,depth:64,output_bytes:journal.progress as u64,branches:journal.branches()},c);
    let request=parse(request_raw,&mut b)?;
    let grant=Grant{root,maximum,verify:true};
    authorize(&request,Some(&grant),&mut b)?;
    // The independently signed acquisition may already authorize a larger
    // resident computation window. Evaluation is bounded by the very same
    // native storage-derived grant, not the historical exercise default.
    b.limits.work=private_work(&request,&grant)?;
    let holdout=parse(holdout_raw,&mut b)?;
    if matches!(holdout["schema"].as_str(),Some("asterion.e08-raw-aperture-fit/1"|"asterion.e08-raw-aperture-query/1"|"asterion.e08-raw-aperture-local-review/1"|"asterion.e08-raw-unlabeled-paged-study/1"|"asterion.e08-raw-aperture-extract/1"|"asterion.e08-raw-aperture-paged-fit/1"|"asterion.e08-grounded-open-concept-fit/1"|"asterion.e08-raw-ordinary-project/1"|"asterion.e08-raw-ordinary-fit/1"|"asterion.e08-raw-ordinary-observe/1"|"asterion.e08-raw-ordinary-semantic-fit/1"|"asterion.e08-raw-ordinary-semantic-paged-fit/1"|"asterion.e08-raw-ordinary-semantic-observe/1")){
        return raw_apertures::run(&request,request_raw,previous,&holdout,holdout_raw,signer,&grant,&mut b,c);
    }
    let full_creator=request["profile"]=="E09"&&request["proposal"]["architecture"]["source"]["purpose"]=="initial-owned-acquisition";
    let full_voice=refinement::full_voice_target(&request)&&refinement::studio_target(&request);
    if !full_creator&&!full_voice&&(!matches!(request["profile"].as_str(),Some("E03"|"E06"|"E09"))||
        request["proposal"]["architecture"]["source"]["purpose"]!="private-component-study"){
        return Err("E_SCOPE: laboratory component or full Creator observation".into());
    }
    if holdout["schema"]!="asterion.local-laboratory-holdout/1"||holdout["profile"]!=request["profile"]||
        holdout["authority"]["partition"]!="sealed"||holdout["authority"]["learningAllowed"]!=false||
        holdout["authority"]["sealedTruth"]!=true{return Err("E_SCOPE: actual separate sealed observation bank".into());}
    let mut prior=parse(previous,&mut b)?;
    if prior["complete"]!=true{return Err("E_INCOMPLETE: complete candidate required for holdout".into());}
    let rev=format!("{:x}",Sha256::digest(request_raw));
    let saved=checkpoint(&mut prior,&request,&rev,&signer.to_string(),Some(&grant))?;
    let work=grant.open(&request,&mut b)?;
    // Full Voice comparison observes only the compatible acoustic bank;
    // each retained tensor used below is read and hashed by Parameters.
    // The full signed completed journal is still validated above.
    if !full_voice{storage::verify(&work,&request,&saved,&mut b)?;}
    let acquired=roots(&request["authority"]["originals"])?;
    let held=roots(&holdout["authority"]["originals"])?;
    if !held.is_disjoint(&acquired){return Err("E_EVIDENCE: holdout overlaps construction".into());}
    for parameter in saved["parameters"].as_object().ok_or("E_TYPE: acquired bank")?.values(){
        if parameter["acquisition"]["evidence"].as_array().is_some_and(|roots|roots.iter().any(|r|r.as_str().and_then(|s|s.parse::<Digest>().ok()).is_some_and(|digest|held.contains(&digest)))){
            return Err("E_EVIDENCE: holdout overlaps cumulative parameter evidence".into());
        }
    }
    let raw_rows=holdout["samples"].as_array().filter(|r|!r.is_empty()&&r.len()<=4096).ok_or("E_EVIDENCE: held-out samples")?;
    // The full Creator's independently signed held-out request supplies
    // raw originals and lesson structure, never optimizer access. Reuse
    // the actual native source verification and tokenizer for every role.
    let projected=if full_creator{
        let independent=&holdout["sourceRequest"];
        let arch=&request["proposal"]["architecture"];
        let held_arch=&independent["proposal"]["architecture"];
        // Sampling weights decide optimizer exposure, not the mathematical
        // definition of the separately evaluated objective. Older trained
        // schedules can be compared on the same independent new examples.
        let stage_semantics=|q:&Value|->Option<Vec<Value>>{
            q["proposal"]["acquisition"]["stages"].as_array().map(|rows|rows.iter().map(|row|{
                let mut copy=row.clone();
                if let Some(fields)=copy.as_object_mut(){fields.remove("weight");}
                copy
            }).collect())
        };
        if independent["profile"]!="E09"||independent["authority"]["partition"]!="sealed"||
            independent["authority"]["learningAllowed"]!=false||independent["authority"]["sealedTruth"]!=true||
            roots(&independent["authority"]["originals"])?!=held||
            !same_creator_observation_contract(arch,held_arch)||
            held_arch["source"]["creatorProfile"]!=arch["source"]["creatorProfile"]||
            stage_semantics(independent)!=stage_semantics(&request)||
            held_arch["source"]["ownedAssets"].get("initialCreator").is_none(){
            return Err("E_EVIDENCE: independent full Creator exercise profile and originals".into());
        }
        let stages=independent["proposal"]["acquisition"]["stages"].as_array().ok_or("E_MODEL: held Creator roles")?;
        let count=bootstrap_lower::creator_bundle_count(independent,&mut b)?;
        let trained=bootstrap_lower::creator_bundle_count(&request,&mut b)?;
        // A previous single-pair model can still be evaluated against the
        // new separate broader holdout. For bundles, verify source/work
        // independence as well as the enclosing lesson digests.
        if raw_rows.len()!=stages.len()+count-1{return Err("E_EVIDENCE: every held-out Creator study required".into());}
        if trained>1||count>1{
            let acquired=bootstrap_lower::creator_bundle_identities(&request,&mut b)?;
            let sealed=bootstrap_lower::creator_bundle_identities(independent,&mut b)?;
            if !acquired.is_disjoint(&sealed){return Err("E_EVIDENCE: held-out Creator pair source or work overlaps learning".into());}
        }
        let mut projected=raw_rows.clone();
        let size=value_bytes(&holdout["samples"],b.limits.memory_bytes,0)?;
        b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(size).ok_or("E_RESOURCE: held Creator sample residency")?;
        for (i,row) in projected.iter_mut().enumerate(){
            let stage=if i<count{0}else{i-count+1};
            if row["stage"]!=format!("stage-{stage}"){return Err("E_EVIDENCE: independent Creator role order".into());}
            if stage==0&&count>1&&row["fields"]["constructorOrdinal"].as_u64()!=Some(i as u64){
                return Err("E_EVIDENCE: independent constructor ordinal".into());
            }
            let role=operative::field(&stages[stage],"entry")?;
            storage::project_held_creator(independent,role,row,&mut b)?;
        }
        Some(projected)
    }else{None};
    let rows=projected.as_deref().unwrap_or(raw_rows);
    let mut observed=BTreeSet::new();
    let observation_request=if full_voice{
        let independent=&holdout["sourceRequest"];
        if !refinement::spectral_voice_component(independent)||independent["authority"]["partition"]!="sealed"||
            independent["authority"]["learningAllowed"]!=false||independent["authority"]["sealedTruth"]!=true||
            roots(&independent["authority"]["originals"])?!=held {
            return Err("E_EVIDENCE: exact independent spectral Voice observation".into());
        }
        let full=&request["proposal"]["architecture"]["parameters"];
        let measured=independent["proposal"]["architecture"]["parameters"].as_object().ok_or("E_MODEL: acoustic evaluation parameter roster")?;
        if measured.is_empty()||measured.iter().any(|(name,descriptor)|full.get(name)!=Some(descriptor)){
            return Err("E_INCOMPATIBLE: incumbent acoustic parameters cannot execute the exact spectral observation".into());
        }
        refinement::admit_studio_voice_component(independent)?;
        independent
    }else{&request};
    for row in rows{
        exact(row,&["stage","fields","evidence"])?;
        let sources=roots(&row["evidence"])?;
        if !sources.is_subset(&held){return Err("E_EVIDENCE: held-out sample binding".into());}
        observed.extend(sources);check_fields(row,observation_request["proposal"]["acquisition"]["maximum_sample_bytes"].as_u64().ok_or("E_MODEL: sample budget")?,&mut b)?;
    }
    if observed!=held{return Err("E_EVIDENCE: held-out original missing".into());}
    let checked=admit(observation_request,&mut b)?;
    let spectral=refinement::spectral_voice_component(observation_request);
    if spectral{spectral_observation::verify(observation_request,rows,&mut b)?;}
    let limit=b.limits.memory_bytes.checked_sub(value_bytes(&holdout,b.limits.memory_bytes,0)?).ok_or("E_RESOURCE: laboratory holdout residency")?;
    let source=Parameters{work:&work,saved:Some(&saved),seed:&checked.recipe["seed"],declarations:&checked.parameters};
    let initial=Parameters{saved:None,..source};
    // When the caller compares two actual retained editions on this exact
    // disjoint signed exercise, recomputing two random initializations
    // contributes no evidence. First acquisition still performs that control.
    let retained_only=match holdout.get("comparisonMode"){
        None=>false,
        Some(v) if (full_creator||spectral)&&v=="retained-model-only/1"=>true,
        _=>return Err("E_TYPE: unsupported laboratory comparison mode".into())
    };
    let observation_work=b.limits.work.saturating_sub(b.work)/if retained_only{1}else{2};
    let (before,before_objectives)=if retained_only{(Vec::new(),BTreeMap::new())}else{loss(&checked,&initial,rows,limit,observation_work,c,spectral)?};
    let (after,after_objectives)=loss(&checked,&source,rows,limit,observation_work,c,spectral)?;
    let mut reply=json!({"schema":"asterion.local-laboratory-comparison/1","profile":request["profile"],
        "requestSha256":rev,"checkpointSha256":format!("{:x}",Sha256::digest(previous)),
        "holdoutSha256":format!("{:x}",Sha256::digest(holdout_raw)),"before":before,"after":after,
        "heldoutConsumedByOptimizer":false,"canonicalWrite":false,"qualificationAccepted":false});
    if spectral{
        reply["objectiveReadback"]=json!({"policy":"asterion.independent-studio-spectral-readback/1",
            "before":before_objectives,"after":after_objectives,"targetsIndependentlyMeasured":true,
            "claimsCanonicalIdentity":false,"claimsPronunciation":false,"claimsProfessionalVocalQuality":false});
    }
    Ok(serde_json::to_vec(&reply)?)
}
#[no_mangle]
pub extern "system" fn Java_org_asterion_runtime_InitialAcquisition_laboratoryEvaluate0(mut env:JNIEnv,_:JClass,request:JByteArray,
    previous:JByteArray,key:JByteArray,root:JByteArray,maximum:i64,holdout:JByteArray)->jbyteArray{
    let result=catch_unwind(AssertUnwindSafe(||->Result<jbyteArray>{
        let admission=host::begin_learning_admission()?;
        let journal=JournalBudget::jni(&mut env,admission.memory_limit())?;
        if !(1..=journal.request as i32).contains(&env.get_array_length(&request)?)||
            !(1..=journal.progress as i32).contains(&env.get_array_length(&previous)?)||
            !(1..=journal.request as i32).contains(&env.get_array_length(&holdout)?)||
            !(1..=4096).contains(&env.get_array_length(&root)?)||env.get_array_length(&key)?!=32{return Err("E_LIMIT: laboratory comparison wire".into());}
        let signer=Digest(env.convert_byte_array(&key)?.try_into().map_err(|_|"E_TYPE: laboratory signer")?);
        let reply=run(&env.convert_byte_array(&request)?,&env.convert_byte_array(&previous)?,&env.convert_byte_array(&holdout)?,signer,
            String::from_utf8(env.convert_byte_array(&root)?)?.into(),u64::try_from(maximum)?,admission.memory_limit(),journal,&AtomicBool::new(false))?;
        Ok(env.byte_array_from_slice(&reply)?.into_raw())
    }));
    match result{Ok(Ok(reply))=>reply,failure=>{
        let message=match failure{Ok(Err(e))=>e.to_string(),_=>"E_INTERNAL: laboratory comparison".into()};
        #[cfg(target_os="android")]crate::android::report_diagnostic(&mut env,&message);
        #[cfg(not(target_os="android"))]let _=env.throw_new("java/io/IOException",message);
        std::ptr::null_mut()
    }}
}

#[cfg(test)]
mod target_tests{
    use super::*;
    #[test]fn heldout_targets_follow_the_same_wire_conversion_as_the_optimizer()->Result<()>{
        let objective=json!({"kind":"cross_entropy"});
        let float=json!({"dtype":"f32le","shape":[1,3],"values":[8,2,-100]});
        let integer=json!({"dtype":"int32","shape":[1,3],"values":[8,2,-100]});
        let a=objective_target(&float,&objective)?;
        let b=objective_target(&integer,&objective)?;
        assert_eq!(a.shape,b.shape);
        assert_eq!(a.values,b.values);
        assert_eq!(a.values,vec![8.,2.,-100.]);
        Ok(())
    }
}

#[cfg(test)]
mod creator_observation_contract_tests{
    use super::*;
    #[test]
    fn neutral_specialist_can_be_compared_on_exact_original_ports(){
        let base=json!({"programs":{"construction":{"inputs":{"x":{"shape":[1,4,8],"dtype":"f32le"}},
            "nodes":[{"id":"out","shape":[1,4,16]}],"outputs":{"logits":"out"}}},
            "parameters":{"old":{}}, "boundaries":{"construction":{"input":"x"}},
            "source":{"ownedAssets":{"tokenizer":{"vocabulary":"same"}}}});
        let mut expanded=base.clone();
        expanded["source"]["nativeEvolution"]=json!({"schema":super::super::architecture_growth::RECORD,
            "behaviorAtInitialization":"residual-identity-over-finite-operands"});
        expanded["parameters"]["new"]=json!({});
        expanded["programs"]["construction"]["nodes"]=json!([{"id":"residual","shape":[1,4,8]},{"id":"out","shape":[1,4,16]}]);
        assert!(same_creator_observation_contract(&expanded,&base));
        expanded["programs"]["construction"]["nodes"][1]["shape"]=json!([1,4,17]);
        assert!(!same_creator_observation_contract(&expanded,&base));
        expanded["programs"]["construction"]["nodes"][1]["shape"]=json!([1,4,16]);
        expanded["source"]["ownedAssets"]["tokenizer"]["vocabulary"]=json!("changed");
        assert!(!same_creator_observation_contract(&expanded,&base));
    }
}
