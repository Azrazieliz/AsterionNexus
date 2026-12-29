//! Evidence-driven parameter updates for complete independently owned
//! Knowledge files. The signed editable field declares its measurement
//! role, unit and estimator; the native operation calculates a successor
//! from new source measurements rather than accepting a proposed value.
//! The field carries its own accumulated observations and its operative
//! estimate. The existing reconciliation and whole-file validator decide
//! whether the resulting candidate may become a signed revision.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

pub(crate) fn roles(profile:&str)->&'static [&'static str]{
    match profile{
        "K01"=>&["character-proportion","character-appearance","character-attribute"],
        "K02"=>&["methodology-outcome"],
        "K03"=>&["theme-relation","theme-relationship-distribution"],
        "K04"=>&["style-contour","style-morphometry","style-material"],
        "K05"=>&["artist-acoustics","artist-vocal-acoustics","artist-performance-event"],
        "K06"=>&["motion-phase","motion-trajectory","motion-period"],
        _=>&[]
    }
}
fn estimator(kind:&str)->&'static str{
    match kind{
        "methodology-outcome"=>"outcome",
        "theme-relation"|"theme-relationship-distribution"|"character-attribute"|"artist-performance-event"=>"distribution",
        "motion-phase"=>"circular",
        _=>"robust-location"
    }
}
fn hash(v:&Value)->Result<&str>{
    let s=v.as_str().ok_or("E_EVIDENCE: exact source digest")?;
    let _:crate::neutral::Digest=s.parse()?;Ok(s)
}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: finite measured value".into())}
fn vector(v:&Value)->Result<Vec<f64>>{
    if v.is_number(){return Ok(vec![number(v)?])}
    v.as_array().filter(|a|!a.is_empty()).ok_or("E_TYPE: actual measured vector")?.iter().map(number).collect()
}
fn median(mut values:Vec<f64>)->Result<f64>{
    if values.is_empty(){return Err("E_EVIDENCE: no independent measured values".into())}
    values.sort_by(f64::total_cmp);
    let mid=values.len()/2;
    let value=if values.len()%2==0{values[mid-1]/2.+values[mid]/2.}else{values[mid]};
    if !value.is_finite(){return Err("E_NUMERIC: measured median".into())}Ok(value)
}
// A batch identifier is not independent evidence. Overlapping *teaching*
// originals across batches share one statistical work, while reused held
// controls never merge teaching groups. Older rows without this explicit
// provenance retain their original grouping; do not guess their role.
fn work_groups<'a>(rows:&'a [Value],overlap:bool,budget:&mut Budget<'_>)->Result<BTreeMap<&'a str,Vec<&'a Value>>>{
    let mut groups=BTreeMap::new();
    for row in rows{
        budget.branch()?;
        let work=operative::field(row,"work")?;
        if work.trim().is_empty(){return Err("E_EVIDENCE: source work identity".into());}
        groups.entry(work).or_insert_with(Vec::new).push(row);
    }
    if !overlap{return Ok(groups);}
    let works=groups.into_iter().collect::<Vec<_>>();
    let mut parents=(0..works.len()).collect::<Vec<_>>();
    fn root(parents:&mut [usize],mut i:usize)->usize{
        while parents[i]!=i{parents[i]=parents[parents[i]];i=parents[i];}i
    }
    let mut owner=BTreeMap::<&str,usize>::new();
    for (i,(_,group)) in works.iter().enumerate(){
        for row in group{
            if let Some(roots)=row["teachingRoots"].as_array(){
                for value in roots{
                    budget.branch()?;
                    let digest=hash(value)?;
                    if let Some(&j)=owner.get(digest){
                        let a=root(&mut parents,i);let z=root(&mut parents,j);
                        parents[a.max(z)]=a.min(z);
                    }else{owner.insert(digest,i);}
                }
            }
        }
    }
    let mut merged=BTreeMap::<&str,Vec<&Value>>::new();
    for (i,(_,group)) in works.iter().enumerate(){
        budget.charge(group.len()as u64,0)?;
        merged.entry(works[root(&mut parents,i)].0).or_default().extend(group.iter().copied());
    }
    Ok(merged)
}
fn fit(kind:&str,rows:&[Value],budget:&mut Budget<'_>)->Result<Value>{
    let groups=work_groups(rows,estimator(kind)!="outcome",budget)?;
    if groups.is_empty(){return Err("E_EVIDENCE: new measured source required".into())}
    budget.charge(rows.len()as u64*16+groups.len()as u64*8,0)?;
    match estimator(kind){
        "distribution"=>{
            // Equal weight per independent source work; many samples of
            // one scene or performance cannot dominate the relationship.
            let mut probabilities=BTreeMap::<String,f64>::new();
            for (_,group) in &groups{
                for row in group{
                    budget.branch()?;
                    let key=match &row["value"]{Value::String(s) if !s.is_empty()=>s.clone(),
                        Value::Bool(v)=>v.to_string(),_=>return Err("E_TYPE: measured relational or categorical observation".into())};
                    *probabilities.entry(key).or_default()+=1./group.len()as f64/groups.len()as f64;
                }
            }
            Ok(json!(probabilities))
        },
        "circular"=>{
            // Phase is a turn, not a linear number. A measurement at the
            // cycle seam is close to either side of the seam.
            let mut sum=[0.;2];
            for group in groups.values(){
                for row in group{
                    budget.branch()?;
                    let phase=number(&row["value"])?;
                    if !(0. ..=1.).contains(&phase){return Err("E_RANGE: phase in turns".into())}
                    let angle=phase*std::f64::consts::TAU;
                    sum[0]+=libm::cos(angle)/group.len()as f64/groups.len()as f64;
                    sum[1]+=libm::sin(angle)/group.len()as f64/groups.len()as f64;
                }
            }
            let resultant=libm::hypot(sum[0],sum[1]);
            let phase=if resultant<=1e-12{Value::Null}else{json!((libm::atan2(sum[1],sum[0])/std::f64::consts::TAU).rem_euclid(1.))};
            Ok(json!({"phaseTurns":phase,"resultant":resultant.min(1.)}))
        },
        "outcome"=>{
            // Select a real previously tried parameterization, never
            // generate a favourable unmeasured objective value.
            let mut candidates=BTreeMap::<String,(Value,BTreeMap<String,Vec<f64>>)>::new();
            for row in rows{
                budget.branch()?;
                let parameter=row.get("value").ok_or("E_TYPE: actual tested Methodology setting")?;
                let loss=number(&row["loss"])?;
                let key=operative::digest("knowledge-methodology-parameter/1",parameter)?;
                let (_,works)=candidates.entry(key).or_insert_with(||(parameter.clone(),BTreeMap::new()));
                works.entry(operative::field(row,"work")?.to_owned()).or_default().push(loss);
            }
            // Match on the exact same independent source work within each
            // pair. An unrelated new trial must not erase the evidence for
            // previous matched comparisons. Only a directly observed
            // winner over every tested alternative can replace the prior
            // setting; ties, cycles and missing comparisons are retained.
            let trials=candidates.into_values().map(|(parameter,works)|{
                let losses=works.into_iter().map(|(work,values)|Ok((work,median(values)?)))
                    .collect::<Result<BTreeMap<_,_>>>()?;
                Ok((parameter,losses))
            }).collect::<Result<Vec<_>>>()?;
            let mut wins=vec![0usize;trials.len()];
            let mut pairwise=Vec::new();
            let mut matched=vec![BTreeSet::<String>::new();trials.len()];
            let mut free=budget.limits.memory_bytes;
            for a in 0..trials.len(){
                for z in a+1..trials.len(){
                    budget.branch()?;
                    let mut differences=Vec::new();let mut compared=Vec::new();
                    for (work,&left) in &trials[a].1{
                        budget.charge(1,0)?;
                        if let Some(&right)=trials[z].1.get(work){
                            let delta=left-right;
                            if !delta.is_finite(){return Err("E_NUMERIC: matched methodology difference".into())}
                            differences.push(delta);compared.push(work.clone());
                        }
                    }
                    let row=if compared.is_empty(){
                        json!({"left":a,"right":z,"state":"unmatched","sourceWorks":[]})
                    }else{
                        matched[a].extend(compared.iter().cloned());matched[z].extend(compared.iter().cloned());
                        let delta=median(differences)?;
                        // Avoid awarding a winner based on floating-point
                        // ordering of numerically equal measured outcomes.
                        if delta<0.{wins[a]+=1;}
                        if delta>0.{wins[z]+=1;}
                        json!({"left":a,"right":z,"state":"paired","difference":delta,"sourceWorks":compared})
                    };
                    let held=crate::native_program::value_bytes(&row,free,0)?;
                    free=free.checked_sub(held+64).ok_or("E_RESOURCE_EXHAUSTED: methodology paired comparisons")?;
                    pairwise.push(row);
                }
            }
            let winner=(0..trials.len()).find(|&i|trials.len()==1||wins[i]==trials.len()-1);
            let alternatives=trials.iter().enumerate().map(|(i,(parameter,losses))|{
                let works=if trials.len()==1{losses.values().copied().collect::<Vec<_>>()}
                    else{matched[i].iter().map(|work|losses[work]).collect()};
                let loss=if works.is_empty(){Value::Null}else{json!(median(works)?)};
                Ok(json!({"parameter":parameter,"loss":loss,"sourceWorks":if trials.len()==1{losses.len()}else{matched[i].len()},
                    "directWins":wins[i]}))
            }).collect::<Result<Vec<_>>>()?;
            let Some(i)=winner else{return Ok(json!({"state":"no-comparable-outcomes","alternatives":alternatives,
                "pairedComparisons":pairwise,"comparisonPolicy":"direct-matched-work-dominance/1"}))};
            Ok(json!({"parameter":trials[i].0,"measuredLoss":alternatives[i]["loss"],"sourceWorks":alternatives[i]["sourceWorks"],
                "alternatives":alternatives,"pairedComparisons":pairwise,"comparisonPolicy":"direct-matched-work-dominance/1"}))
        },
        _=>{
            // Per-work medians, then a population median per coordinate;
            // this preserves units, reduces duplicate-view bias, and works
            // on vectors (landmarks, contour normals, acoustic and motion
            // features) instead of a single undifferentiated global score.
            let width=vector(&rows[0]["value"])?.len();
            let mut per=vec![Vec::<f64>::new();width];
            for group in groups.values(){
                let mut sample=vec![Vec::<f64>::new();width];
                for row in group{
                    let v=vector(&row["value"])?;
                    if v.len()!=width{return Err("E_SHAPE: consistent measured coordinates".into())}
                    budget.charge(width as u64*4,0)?;
                    for(i,x)in v.into_iter().enumerate(){sample[i].push(x);}
                }
                for(i,values)in sample.into_iter().enumerate(){per[i].push(median(values)?);}
            }
            let estimate=per.into_iter().map(median).collect::<Result<Vec<_>>>()?;
            Ok(if rows[0]["value"].is_number(){json!(estimate[0])}else{json!(estimate)})
        }
    }
}

/// Extract an actual measured field input from the domain's native
/// visual/acoustic/motion/procedure report. The field owner names the
/// exact report pointer and unit. No host guess, label-to-number mapping,
/// generated replacement value or E09 invocation is involved.
pub(crate) fn report_measurements(profile:&str,namespace:&str,revision:&str,
    knowledge:&Value,report:&Value,teaching:&[String],roots:&[String],intake_batch:&Value,budget:&mut Budget<'_>)->Result<Value>{
    let roots=roots.iter().map(|root|{let _:crate::neutral::Digest=root.parse()?;Ok(root.clone())})
        .collect::<Result<BTreeSet<String>>>()?;
    if roots.is_empty(){return Err("E_EVIDENCE: actual measured source work".into())}
    let teaching=teaching.iter().cloned().collect::<BTreeSet<_>>();
    if teaching.is_empty()||!teaching.is_subset(&roots){return Err("E_EVIDENCE: exact teaching source work".into())}
    let work=operative::digest("knowledge-study-source-work/1",&json!(teaching))?;
    let digest=operative::digest("knowledge-study-measurement-sources/1",&json!(roots))?;
    let fields=knowledge["editableFields"].as_object().ok_or("E_SCOPE: actual signed measured field catalog")?;
    let mut measurements=Vec::new();
    for(field,definition)in fields{
        budget.branch()?;
        let Some(rule)=definition.get("measurementLearning")else{continue};
        if definition["authority"]!=namespace{continue}
        let Some(pointer)=rule["reportPointer"].as_str().filter(|p|p.starts_with('/')&&p.len()<=4096)else{continue};
        let kind=operative::field(rule,"kind")?;
        if !roles(profile).contains(&kind){return Err("E_SCOPE: native report measurement belongs to a different Knowledge domain".into())}
        let units=operative::field(rule,"units")?;
        let Some(value)=report.pointer(pointer).filter(|v|!v.is_null())else{continue};
        match estimator(kind){
            "distribution"=>if !(value.is_boolean()||value.as_str().is_some_and(|s|!s.is_empty())){continue},
            "circular"=>if units!="turn"||value.as_f64().is_none_or(|v|!(0. ..=1.).contains(&v)){continue},
            "robust-location"=>if vector(value).is_err(){continue},
            "outcome"=>{},
            _=>unreachable!(),
        }
        let mut measured=json!({"namespace":namespace,"revision":revision,"field":field,
            "kind":kind,"units":units,"state":"independently-measured","sourceSha256":digest,
            "work":work,"sourceRoots":roots,"teachingRoots":teaching,"sample":pointer,"value":value});
        if kind=="methodology-outcome"{
            let Some(loss)=rule["lossPointer"].as_str().and_then(|p|report.pointer(p)).and_then(Value::as_f64).filter(|v|v.is_finite())else{continue};
            measured["loss"]=json!(loss);
        }
        measurements.push(measured);
    }
    let evidence=roots.iter().cloned().chain(std::iter::once(digest)).collect::<BTreeSet<_>>();
    Ok(json!({"schema":"asterion.knowledge-measured-batch/1","knowledgeNamespace":namespace,
        "knowledgeRevision":revision,"measurements":measurements,"evidence":evidence,"intakeBatch":intake_batch,
        "sourceMeasurement":"actual-native-specialist-report","qualityAccepted":false}))
}
/// A measured field has an explicit signed measurementLearning descriptor
/// and an ordinary editable object containing estimate and measurements.
/// Its complete historical source rows are retained inside the same field.
#[path="knowledge_production_witness.rs"]
mod production_witness;
#[path="knowledge_methodology_trials.rs"]
mod methodology_trials;
#[path="knowledge_theme_light_learning.rs"]
mod theme_light_learning;
/// Ordinary whole-recording dynamics are not isolated vocal identity,
/// performance transfer, pitch, melody or a matched before/after pair.
/// Fit only a declared relative-RMS acoustic field, with new source groups
/// selected before measuring and a new recording never taught to the fit.
const ARTIST_ACOUSTIC_SCHEMA:&str="asterion.k05-owned-recording-dynamics/1";
const ARTIST_RECORDING_POLICY:&str="asterion.k05-independent-recording-dynamics/1";
const ARTIST_METRICS:[&str;3]=["quietRelativeRms","medianRelativeRms","strongRelativeRms"];
fn artist_recording_work(identity:&str,recording:&str)->Result<String>{
    operative::digest("knowledge-artist-recording-work/1",&json!([identity,recording]))
}
fn enrolled_artist(knowledge:&Value)->Option<&Value>{
    let state=&knowledge["acousticDynamics"];
    (state["schema"]==ARTIST_ACOUSTIC_SCHEMA).then_some(state)
}
fn relative_rms(value:&Value)->Result<f64>{
    let n=number(value)?;
    if !(0. ..=1.).contains(&n){return Err("E_RANGE: relative acoustic aggregate".into())}
    Ok(n)
}
fn exact_artist_path(field:&Value,metric:&str,namespace:&str)->bool{
    field["authority"]==namespace&&field["pointer"]==format!("/acousticDynamics/{metric}")&&
        field["measurementLearning"]["kind"]=="artist-acoustics"&&field["measurementLearning"]["units"]=="relative-rms"&&
        field["measurementLearning"]["reportPointer"]==format!("/artistReferenceDynamics/{metric}")&&
        field["measurementLearning"]["independentRecordingPolicy"]==ARTIST_RECORDING_POLICY
}
fn observed_artist_changes(profile:&str,knowledge:&Value,input:&Value,evidence:&Value,budget:&mut Budget<'_>)->Result<Value>{
    if profile!="K05"{return Err("E_SCOPE: ordinary artist acoustic observation".into());}
    let namespace=operative::field(input,"knowledgeNamespace")?;
    let revision=operative::field(input,"knowledgeRevision")?;
    let identity=hash(&input["artistIdentity"])?;
    let enrolled=enrolled_artist(knowledge);
    if enrolled.is_some_and(|state|state["identity"]!=identity){
        return Err("E_SCOPE: ordinary recording study belongs to another attributed Artist".into())
    }
    let allowed=evidence.as_array().ok_or("E_EVIDENCE: ordinary recording evidence")?.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    let originals=input["recordings"].as_array().filter(|v|v.len()>=3).ok_or("E_EVIDENCE: separate artist teaching and comparison recordings")?;
    let mut keys=BTreeSet::new();let mut works=BTreeSet::new();let mut readings=Vec::new();let mut recordings=BTreeMap::new();
    let mut retained_roots=BTreeSet::new();let mut retained_recordings=BTreeSet::new();
    if let Some(state)=enrolled{
        for metric in ARTIST_METRICS{
            for row in state[metric]["measurements"].as_array().into_iter().flatten(){
                retained_roots.insert(hash(&row["sourceSha256"])?);
                retained_recordings.insert(operative::field(row,"recording")?);
            }
            for row in state[metric]["independentOriginalComparisons"].as_array().into_iter().flatten(){
                retained_roots.insert(hash(&row["heldOriginal"])?);
                retained_recordings.insert(operative::field(row,"recording")?);
            }
        }
        // Every originally reserved recording stays independent even if
        // a particular quantile had incomplete source coverage.
        let roster=&state["sourceRoster"];
        for row in roster["fit"].as_array().into_iter().flatten().chain(std::iter::once(&roster["held"])){
            retained_roots.insert(hash(&row["source"])?);
            retained_recordings.insert(operative::field(row,"recording")?);
        }
    }
    for row in originals{
        budget.branch()?;
        let root=hash(&row["sha256"])?;let work=operative::field(row,"recording")?;
        if row["identity"]!=identity||!allowed.contains(root)||!keys.insert(root)||!works.insert(work)||work.is_empty()||
            retained_roots.contains(root)||retained_recordings.contains(work){
            return Err("E_EVIDENCE: distinct new attributed recording identities".into());
        }
        recordings.insert(root,work);
        let total=row["frames"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: complete recording frame count")?;
        let intervals=row["intervals"].as_array().filter(|a|!a.is_empty()).ok_or("E_EVIDENCE: complete acoustic distribution")?;
        let mut weighted=Vec::new();let mut n=0u64;let mut max=0.0f64;
        for v in intervals{
            budget.branch()?;
            let frames=v["frames"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: measured recording interval")?;
            let rms=number(&v["rms"])?;
            if !(0. ..=1.).contains(&rms){return Err("E_NUMERIC: relative acoustic scale".into())}
            n=n.checked_add(frames).filter(|n|*n<=total).ok_or("E_EVIDENCE: complete original interval coverage")?;
            max=max.max(rms);weighted.push((rms,frames));
        }
        if n!=total||max<=0.0{return Ok(json!([]));}
        weighted.sort_by(|a,z|a.0.total_cmp(&z.0));
        let quantiles=[10u128,50,90].map(|q|{
            let threshold=((total as u128)*q).div_ceil(100).max(1);
            let mut covered=0u128;
            for (x,n) in &weighted{covered+=*n as u128;if covered>=threshold{return x/max;}}
            weighted.last().unwrap().0/max
        });
        readings.push((root,quantiles));
    }
    let Some((held,observed))=readings.last()else{return Ok(json!([]))};
    if input["heldOriginal"]!=*held{return Err("E_EVIDENCE: exact prospectively selected holdout".into())}
    let fields=knowledge["editableFields"].as_object().ok_or("E_SCOPE: actual signed artist acoustic fields")?;
    let metric=|pointer:&str|->Option<usize>{
        let name=pointer.strip_prefix("/artistReferenceDynamics/").or_else(||pointer.strip_prefix("/artist/"))?;
        ["quietRelativeRms","medianRelativeRms","strongRelativeRms"].iter().position(|v|*v==name)
    };
    let mut rows=Vec::new();let mut selected=BTreeMap::new();
    for (field,definition) in fields{
        budget.branch()?;
        let rule=&definition["measurementLearning"];
        if definition["authority"]!=namespace||rule["kind"]!="artist-acoustics"||rule["units"]!="relative-rms"{continue}
        let Some(i)=rule["reportPointer"].as_str().and_then(metric)else{continue};
        if enrolled.is_some()&&!exact_artist_path(definition,ARTIST_METRICS[i],namespace){continue}
        let prior=knowledge.pointer(operative::field(definition,"pointer")?).ok_or("E_REFERENT: measured artist field")?;
        let Some(old)=prior["estimate"].as_f64().filter(|v|(0. ..=1.).contains(v))else{continue};
        // No reused held control may enter a later training population.
        if prior["measurements"].as_array().is_some_and(|history|history.iter().any(|r|r["sourceRoots"].as_array().is_some_and(|roots|roots.iter().any(|sha|sha==*held)))){continue}
        if prior["independentOriginalComparisons"].as_array().is_some_and(|controls|controls.iter().any(|control|
            control["heldOriginal"].as_str().is_some_and(|sha|keys.contains(sha)))){continue}
        selected.insert(field.as_str(),(i,old));
        for (root,values) in &readings[..readings.len()-1]{
            let teaching=json!([root]);
            let work=operative::digest("knowledge-study-source-work/1",&teaching)?;
            rows.push(json!({"namespace":namespace,"revision":revision,"field":field,"kind":"artist-acoustics",
                "units":"relative-rms","state":"independently-measured","sourceSha256":root,"work":work,
                "sourceRoots":teaching,"teachingRoots":teaching,"sample":rule["reportPointer"],"value":values[i]}));
        }
    }
    let converted=json!({"schema":"asterion.knowledge-measured-batch/1","knowledgeNamespace":namespace,
        "knowledgeRevision":revision,"measurements":rows});
    let proposed=measured_rows_changes(profile,knowledge,&converted,evidence,budget,true)?;
    let mut retained=Vec::new();
    for mut change in proposed.as_array().cloned().unwrap_or_default(){
        let field=operative::field(&change,"field")?.to_owned();
        let Some((i,old))=selected.get(field.as_str()).copied()else{continue};
        let Some(new)=change["replacement"]["estimate"].as_f64()else{continue};
        let value=observed[i];
        if (new-value).abs()+1e-10>=(old-value).abs(){continue}
        // Retain every existing independently withheld observation as a
        // control; never allow a new result to erase that measured success.
        let prior_controls=change["expected"]["independentOriginalComparisons"].as_array().cloned().unwrap_or_default();
        if prior_controls.iter().any(|control|{
            control["observed"].as_f64().is_none_or(|v|(new-v).abs()>(old-v).abs()+1e-10)
        }){continue}
        if input["priorControl"]["metrics"].as_array().is_some_and(|metrics|metrics.iter().any(|m|
            m["metric"]==["quietRelativeRms","medianRelativeRms","strongRelativeRms"][i]&&m["heldValue"].as_f64()
                .is_some_and(|v|(new-v).abs()>(old-v).abs()+1e-10))){continue}
        let mut controls=prior_controls;
        let mut control=json!({"heldOriginal":held,"observed":value,"before":old,"after":new,"artistIdentity":identity,
            "fitExcludedHoldout":true,"independentlyAccepted":false});
        if enrolled.is_some(){
            let recording=recordings.get(held).ok_or("E_EVIDENCE: exact held recording attribution")?;
            control["recording"]=json!(recording);
            control["recordingWork"]=json!(artist_recording_work(identity,recording)?);
            let previous=change["expected"]["measurements"].as_array().ok_or("E_INTEGRITY: retained artist measures")?.len();
            let samples=change["replacement"]["measurements"].as_array_mut().ok_or("E_TYPE: successor artist measures")?;
            for sample in samples.iter_mut().skip(previous){
                let recording=recordings.get(hash(&sample["sourceSha256"])?).ok_or("E_EVIDENCE: actual new recording attribution")?;
                sample["recording"]=json!(recording);
                sample["recordingWork"]=json!(artist_recording_work(identity,recording)?);
            }
        }
        controls.push(control);
        change["replacement"]["independentOriginalComparisons"]=json!(controls);
        // An older edition whose declared schema cannot retain the
        // independent controls must keep its existing operative estimate.
        if !crate::owned_decode::valid(&change["replacement"],&fields.get(&field).ok_or("E_SCOPE: signed artist field changed")?["schema"]){continue}
        retained.push(change);
    }
    // Individually improving coordinates cannot cross the quiet/middle/
    // strong ordering of the same relative RMS distribution. Select the
    // best actually held-tested noncrossing combination of the at most
    // three independently retained candidates, never invent a value.
    if let Some(state)=enrolled{
        let mut candidates=Vec::new();
        for change in &retained{
            let field=operative::field(change,"field")?;
            if let Some(i)=ARTIST_METRICS.iter().position(|metric|field==format!("artist-acoustic/{metric}")){
                let old=relative_rms(&change["expected"]["estimate"])?;
                let new=relative_rms(&change["replacement"]["estimate"])?;
                let gain=(old-observed[i]).abs()-(new-observed[i]).abs();
                candidates.push((i,new,gain,change.clone()));
            }
        }
        let base=[relative_rms(&state[ARTIST_METRICS[0]]["estimate"])?,
            relative_rms(&state[ARTIST_METRICS[1]]["estimate"])?,
            relative_rms(&state[ARTIST_METRICS[2]]["estimate"])?];
        let(mut best,mut best_gain)=(0usize,0.0);
        for mask in 1usize..(1usize<<candidates.len()){
            budget.branch()?;
            let mut next=base;let mut gain=0.;
            for (j,(i,value,improved,_)) in candidates.iter().enumerate(){if mask&(1<<j)!=0{next[*i]=*value;gain+=*improved;}}
            if next[0]<=next[1]&&next[1]<=next[2]&&gain>best_gain{best=mask;best_gain=gain;}
        }
        retained=candidates.into_iter().enumerate().filter_map(|(j,(_,_,_,change))|(best&(1<<j)!=0).then_some(change)).collect();
    }
    Ok(json!(retained))
}

/// Validate and enact only the actual independent acoustic update. The
/// compiler signs the catalog, field schemas and this operation together;
/// neither a host-proposed estimate nor a generic edit can manufacture
/// source measurements. Reconcile the top-level projection with the
/// authoritative profile record consumed by ordinary signed reads.
pub(crate) fn reconcile_artist_acoustics(before:&Value,candidate:&Value,profile:&str,namespace:&str,strict:bool,
    budget:&mut Budget<'_>)->Result<Value>{
    fn profile_row<'a>(snapshot:&'a Value,id:&str)->Result<&'a Value>{
        snapshot["objects"].get(id).or_else(||snapshot["objects"].as_array().and_then(|rows|rows.iter().find(|row|row["id"]==id)))
            .ok_or_else(||"E_INTEGRITY: exact Artist profile reconciliation record missing".into())
    }
    fn same_except(a:&Value,z:&Value,key:&str)->bool{
        a.as_object().zip(z.as_object()).is_some_and(|(a,z)|a.len()==z.len()&&
            a.iter().all(|(name,value)|name==key||z.get(name)==Some(value)))
    }
    fn exact_value(a:f64,z:f64)->bool{(a-z).abs()<=1e-12}
    fn insert_record<'a>(root:&'a str,recording:&'a str,control:bool,roots:&mut BTreeMap<&'a str,(&'a str,bool)>,
        recordings:&mut BTreeMap<&'a str,(&'a str,bool)>)->Result<()>{
        if roots.get(root).is_some_and(|v|*v!=(recording,control))||recordings.get(recording).is_some_and(|v|*v!=(root,control)){
            return Err("E_EVIDENCE: acoustic teaching and controls must be disjoint independent recording works".into())
        }
        roots.insert(root,(recording,control));recordings.insert(recording,(root,control));Ok(())
    }
    if before["namespace"]!=namespace||candidate["namespace"]!=namespace||before["revision"]!=candidate["revision"]||
        before["profile"]!="K05"||candidate["profile"]!="K05"{
        return Err("E_SCOPE: exact own Artist revision reconciliation".into())
    }
    let old_row=profile_row(before,profile)?;let next_row=profile_row(candidate,profile)?;
    let old_data=&old_row["payload"]["data"];let next_data=&next_row["payload"]["data"];
    let old=&old_data["artist"];let next=&next_data["artist"];
    let left=enrolled_artist(old).ok_or("E_SCOPE: signed ordinary acoustic law missing")?;
    let right=enrolled_artist(next).ok_or("E_SCOPE: successor ordinary acoustic law missing")?;
    let identity=hash(&left["identity"])?;
    let original_report=&old_data["artistReferenceDynamics"];
    let original=&original_report["recordingFitEvidence"];
    let roster=&left["sourceRoster"];
    let original_fit=roster["fit"].as_array().filter(|rows|rows.len()>=2).ok_or("E_INTEGRITY: original attributed acoustic teaching roster")?;
    let original_held=&roster["held"];
    if original["schema"]!="asterion.creator-artist-ordinary-acoustic-enrollment/1"||original["artistIdentity"]!=identity||
        original["fitMeasurements"]!=roster["fit"]||original["heldMeasurement"]!=*original_held||
        original["fitExcludedHoldout"]!=true||original["independentlyAccepted"]!=false||
        next_data["artistReferenceDynamics"]!=*original_report{
        return Err("E_INTEGRITY: ordinary acoustic field must retain the exact signed initial fit and withheld evidence".into())
    }
    if right["identity"]!=identity||right["schema"]!=ARTIST_ACOUSTIC_SCHEMA||right["sourceRoster"]!=left["sourceRoster"]||
        right["scope"]!="relative-rms-original-level-aggregate"||right["independentlyAccepted"]!=false||
        left["scope"]!=right["scope"]||left["independentlyAccepted"]!=false||
        left.as_object().is_none_or(|old|right.as_object().is_none_or(|new|old.len()!=new.len()||
            old.iter().any(|(key,value)|!ARTIST_METRICS.contains(&key.as_str())&&new.get(key)!=Some(value)))){
        return Err("E_INTEGRITY: attributed recording provenance and acoustic schema cannot be replaced".into())
    }
    if strict&&(!same_except(old_row,next_row,"payload")||!same_except(&old_row["payload"],&next_row["payload"],"data")||
        !same_except(old_data,next_data,"artist")||!same_except(old,next,"acousticDynamics")||
        !same_except(&before["objects"],&candidate["objects"],profile)||
        ["assertions","relations","mechanisms","content","operations"].into_iter().any(|key|before[key]!=candidate[key])){
        return Err("E_SCOPE: this standalone native reconciliation owns only the measured relative acoustic fields".into())
    }
    let mut measurements=BTreeMap::new();let mut recording_works=BTreeMap::new();let mut changes=Vec::new();let mut estimates=[0.;3];
    for (i,metric) in ARTIST_METRICS.iter().enumerate(){
        budget.branch()?;
        let field_id=format!("artist-acoustic/{metric}");
        let declaration=&next["editableFields"][&field_id];
        if !exact_artist_path(declaration,metric,namespace)||old["editableFields"][&field_id]!=*declaration{
            return Err("E_SCOPE: unchanged signed acoustic field contract required".into())
        }
        let prior=&left[*metric];let successor=&right[*metric];
        if !crate::owned_decode::valid(prior,&declaration["schema"])||!crate::owned_decode::valid(successor,&declaration["schema"]){
            return Err("E_TYPE: actual measured acoustic field violates own schema".into())
        }
        let old_estimate=relative_rms(&prior["estimate"])?;let estimate=relative_rms(&successor["estimate"])?;estimates[i]=estimate;
        let old_samples=prior["measurements"].as_array().ok_or("E_TYPE: retained acoustics teaching")?;
        let samples=successor["measurements"].as_array().ok_or("E_TYPE: measured acoustics teaching")?;
        let old_controls=prior["independentOriginalComparisons"].as_array().ok_or("E_TYPE: retained acoustic comparison")?;
        let controls=successor["independentOriginalComparisons"].as_array().ok_or("E_TYPE: measured acoustic comparison")?;
        if samples.len()<old_samples.len()||controls.len()<old_controls.len()||
            !old_samples.iter().zip(samples).all(|(a,z)|a==z)||!old_controls.iter().zip(controls).all(|(a,z)|a==z){
            return Err("E_INTEGRITY: retained independent acoustic source observations cannot be overwritten".into())
        }
        if samples.len()<original_fit.len()||controls.is_empty(){
            return Err("E_INTEGRITY: retained original attributed acoustic measurements missing".into())
        }
        for (initial,row) in original_fit.iter().zip(samples){
            if initial["source"]!=row["sourceSha256"]||initial["recording"]!=row["recording"]||
                !exact_value(relative_rms(&initial["relativeRms"][i])?,relative_rms(&row["value"])?){
                return Err("E_INTEGRITY: initial acoustic teaching differs from signed native source fit".into())
            }
        }
        let initial=&controls[0];
        let initial_estimate=relative_rms(&original_report["metrics"][i]["fitMedian"])?;
        if initial["initialReferenceComparison"]!=true||initial["heldOriginal"]!=original_held["source"]||
            initial["recording"]!=original_held["recording"]||
            !exact_value(relative_rms(&initial["observed"])?,relative_rms(&original_held["relativeRms"][i])?)||
            !exact_value(relative_rms(&initial["before"])?,initial_estimate)||
            !exact_value(relative_rms(&initial["after"])?,initial_estimate){
            return Err("E_INTEGRITY: initial acoustic control cannot become a fitted or rewritten measurement".into())
        }
        let mut sample_ids=BTreeSet::new();let mut sample_roots=BTreeSet::new();let mut control_roots=BTreeSet::new();
        for row in samples{
            budget.branch()?;
            let root=hash(&row["sourceSha256"])?;let recording=operative::field(row,"recording")?;
            let work=operative::digest("knowledge-study-source-work/1",&json!([root]))?;
            let id=operative::digest("knowledge-observed-measurement/1",&json!([namespace,field_id,"artist-acoustics","relative-rms",root,
                work,format!("/artistReferenceDynamics/{metric}")]))?;
            if row["work"]!=work||row["id"]!=id||row["sourceRoots"]!=json!([root])||row["teachingRoots"]!=json!([root])||
                row["recordingWork"]!=artist_recording_work(identity,recording)?||
                !sample_ids.insert(id)||!sample_roots.insert(root){return Err("E_INTEGRITY: exact independent relative acoustic teaching roster".into())}
            relative_rms(&row["value"])?;
            insert_record(root,recording,false,&mut measurements,&mut recording_works)?;
        }
        for row in controls{
            budget.branch()?;
            let root=hash(&row["heldOriginal"])?;let recording=operative::field(row,"recording")?;
            if row["artistIdentity"]!=identity||row["recordingWork"]!=artist_recording_work(identity,recording)?||
                row["fitExcludedHoldout"]!=true||row["independentlyAccepted"]!=false||!control_roots.insert(root){
                return Err("E_EVIDENCE: exact withheld recording comparison".into())
            }
            relative_rms(&row["observed"])?;relative_rms(&row["before"])?;relative_rms(&row["after"])?;
            insert_record(root,recording,true,&mut measurements,&mut recording_works)?;
        }
        // Repeat the independent equal-work estimator from the actual
        // accumulated, noninvertible per-original measurements.
        let refit=relative_rms(&fit("artist-acoustics",samples,budget)?)?;
        if !exact_value(refit,estimate){return Err("E_NUMERIC: acoustic estimate differs from native source population".into())}
        if successor!=prior{
            if samples.len()<old_samples.len()+2||controls.len()!=old_controls.len()+1{
                return Err("E_EVIDENCE: acoustic evolution requires new distinct teaching and exactly one held measurement".into())
            }
            for control in old_controls{
                let observed=relative_rms(&control["observed"])?;
                if (estimate-observed).abs()>(old_estimate-observed).abs()+1e-10{
                    return Err("E_INCONCLUSIVE: previous acoustic comparison regressed".into())
                }
            }
            let control=controls.last().ok_or("E_EVIDENCE: new acoustic comparison")?;
            let held=relative_rms(&control["observed"])?;
            if control["initialReferenceComparison"]==true||!exact_value(relative_rms(&control["before"])?,old_estimate)||
                !exact_value(relative_rms(&control["after"])?,estimate)||(estimate-held).abs()+1e-10>=(old_estimate-held).abs(){
                return Err("E_INCONCLUSIVE: candidate failed fresh independent acoustic comparison".into())
            }
            changes.push(json!({"field":field_id,"before":old_estimate,"after":estimate,"heldOriginal":control["heldOriginal"],
                "sourceMeasurements":samples.len(),"retainedControls":controls.len(),"qualityAccepted":false}));
        }
    }
    if estimates[0]>estimates[1]||estimates[1]>estimates[2]{
        return Err("E_CONFLICT: relative RMS quantiles must preserve distribution order".into())
    }
    let live=crate::native_program::value_bytes(candidate,budget.limits.memory_bytes,0)?;
    budget.charge(live.div_ceil(16)+1,0)?;
    let mut reconciled=candidate.clone();
    reconciled["data"]=next_data.clone();
    reconciled["artist"]=next.clone();
    Ok(json!({"complete":true,"valid":true,"candidate":reconciled,"witnesses":changes,
        "constructionAuthority":namespace,"scope":"same-independent-file-artist-acoustic-reconciliation",
        "identityEstablished":false,"qualityAccepted":false}))
}

pub(crate) fn changes(profile:&str,knowledge:&Value,input:&Value,evidence:&Value,budget:&mut Budget<'_>)->Result<Value>{
    if roles(profile).is_empty(){return Err("E_SCOPE: measured Knowledge domain".into())}
    if input["schema"]=="asterion.k05-independent-recording-dynamics/1"{return observed_artist_changes(profile,knowledge,input,evidence,budget);}
    if input["schema"]==crate::knowledge_causal_retake_trials::SCHEMA{return crate::knowledge_causal_retake_trials::changes(profile,knowledge,input,evidence,budget);}
    if input["schema"]==crate::knowledge_methodology_alternatives::SCHEMA{return crate::knowledge_methodology_alternatives::changes(profile,knowledge,input,evidence,budget);}
    if input["schema"]=="asterion.k02-independent-transfer-trials/1"{return methodology_trials::changes(profile,knowledge,input,evidence,budget);}
    if input["schema"]=="asterion.k03-independent-light-calibration/1"{return theme_light_learning::changes(profile,knowledge,input,evidence,budget);}
    measured_rows_changes(profile,knowledge,input,evidence,budget,false)
}
fn measured_rows_changes(profile:&str,knowledge:&Value,input:&Value,evidence:&Value,budget:&mut Budget<'_>,artist_recording:bool)->Result<Value>{
    let sources=evidence.as_array().ok_or("E_EVIDENCE: retained observation references")?;
    let allowed=sources.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
    let production=input["schema"]=="nexus.knowledge-production-observation/1";
    let rows=if production{input["receipt"]["nativeResult"].get("knowledgeMeasurements")}
        else if input["schema"]=="asterion.knowledge-measured-batch/1"{input.get("measurements")}
        else{None};
    let empty=Vec::new();
    let rows=rows.map(|v|v.as_array().ok_or("E_TYPE: measured Knowledge batch")).transpose()?.unwrap_or(&empty);
    if rows.is_empty()&&(!production||input["outputWitnesses"].as_array().is_none_or(Vec::is_empty)){return Ok(json!([]));}
    let namespace=operative::field(input,"knowledgeNamespace")?;
    let revision=operative::field(input,"knowledgeRevision")?;
    let receipt=if production{Some(hash(&input["receiptSha256"])?)}else{None};
    if receipt.is_some_and(|sha|!allowed.contains(sha)){return Err("E_EVIDENCE: actual retained production receipt".into())}
    let independently_witnessed=if production{production_witness::measure(profile,knowledge,input,budget)?}else{Vec::new()};
    if rows.is_empty()&&independently_witnessed.is_empty(){return Ok(json!([]));}
    let owner_fields=knowledge["editableFields"].as_object().ok_or("E_SCOPE: signed measurable Knowledge fields")?;
    let mut changes=Vec::new();
    for (field,definition) in owner_fields{
        let Some(rule)=definition.get("measurementLearning")else{continue};
        if rule["independentRecordingPolicy"]==ARTIST_RECORDING_POLICY&&!artist_recording{continue}
        if definition["authority"]!=namespace{continue}
        let kind=operative::field(rule,"kind")?;
        let units=operative::field(rule,"units")?;
        if !roles(profile).contains(&kind){return Err("E_SCOPE: declared measurement kind belongs to another Knowledge domain".into())}
        if kind=="motion-phase"&&units!="turn"{return Err("E_TYPE: motion phase declaration must use turns".into())}
        let value=knowledge.pointer(operative::field(definition,"pointer")?).ok_or("E_REFERENT: measured field")?;
        let history=value["measurements"].as_array().ok_or("E_TYPE: retained measured field history")?;
        if !value.is_object()||value.get("estimate").is_none(){return Err("E_TYPE: actual learned field state".into())}
        let mut combined=history.clone();
        let mut observed=BTreeMap::new();
        for row in history{
            let id=operative::field(row,"id")?.to_owned();
            if observed.insert(id,row.clone()).is_some(){return Err("E_INTEGRITY: duplicate source observation in retained state".into())}
        }
        let mut any=false;
        for (row,witnessed) in rows.iter().map(|row|(row,false)).chain(independently_witnessed.iter().map(|row|(row,true)))
            .filter(|(row,_)|row["namespace"]==namespace&&row["revision"]==revision&&row["field"]==field.as_str()){
            if production&&rule.get("productionWitness").is_some()&&!witnessed{continue;}
            // A file-owned acquisition declares the measurement role, units
            // and its own target. An arbitrary executable score is not a
            // measurement of this field.
            budget.branch()?;
            if row["kind"]!=kind||row["units"]!=units||row["state"]!="independently-measured" {continue}
            let digest=hash(&row["sourceSha256"])?;
            if production{
                let verified=input["receipt"]["files"].as_array().is_some_and(|files|files.iter().any(|f|f["sha256"]==digest));
                if !verified{continue}
            }else if !allowed.contains(digest){continue}
            let id=operative::digest("knowledge-observed-measurement/1",&json!([namespace,field,kind,units,digest,row["work"],row.get("sample").unwrap_or(&Value::Null)]))?;
            let original_roots=if let Some(source_roots)=row["sourceRoots"].as_array(){
                let set=source_roots.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
                if !production&&!set.is_subset(&allowed){continue}
                if set.is_empty(){continue}
                set.into_iter().map(str::to_owned).collect::<Vec<_>>()
            }else{vec![digest.to_owned()]};
            let mut sample=json!({"id":id,"work":operative::field(row,"work")?,"sourceSha256":digest,
                "sourceRoots":original_roots,"value":row["value"]});
            if let Some(roots)=row["teachingRoots"].as_array(){
                let teaching=roots.iter().map(hash).collect::<Result<BTreeSet<_>>>()?;
                let full=original_roots.iter().map(String::as_str).collect::<BTreeSet<_>>();
                if teaching.is_empty()||!teaching.is_subset(&full){continue;}
                let canonical=operative::digest("knowledge-study-source-work/1",&json!(teaching))?;
                if row["work"]!=canonical{continue;}
                if production&&!input["receipt"]["files"].as_array().is_some_and(|files|
                    teaching.iter().all(|sha|files.iter().any(|file|file["sha256"]==*sha))){continue;}
                sample["teachingRoots"]=json!(teaching);
            }
            if witnessed{sample["productionWitness"]=row["productionWitness"].clone();}
            if kind=="methodology-outcome"{sample["loss"]=json!(number(&row["loss"])?);}
            if let Some(old)=observed.get(&id){
                if old!=&sample{
                    // The same exact generated bytes may be retained by
                    // several receipts or checked against another enrolled
                    // control. Neither is another independent original.
                    // Keep the first witness, but reject changed numerical
                    // values or output coverage for those same bytes.
                    if witnessed&&old["productionWitness"].is_object()&&
                        ["id","work","sourceSha256","teachingRoots","value"].iter().all(|k|old[*k]==sample[*k])&&
                        old["productionWitness"]["outputCoverage"]==sample["productionWitness"]["outputCoverage"]{continue;}
                    // Legacy exact observations remain immutable. A replay
                    // with newly explicit provenance is not a second source.
                    let mut legacy=sample.clone();
                    legacy.as_object_mut().ok_or("E_TYPE: measured source")?.remove("teachingRoots");
                    if old.get("teachingRoots").is_some()||old!=&legacy{return Err("E_CONFLICT: duplicate measurement identity contains different observations".into())}
                }
                continue
            }
            observed.insert(id,sample.clone());combined.push(sample);any=true;
        }
        if any{
            let estimate=fit(kind,&combined,budget)?;
            let mut successor=value.clone();
            if estimate["state"]!="no-comparable-outcomes"{successor["estimate"]=estimate;}
            successor["measurements"]=Value::Array(combined);
            let held=crate::native_program::value_bytes(&successor,budget.limits.memory_bytes,0)?;
            budget.charge(held.div_ceil(32)+1,0)?;
            changes.push(json!({"field":field,"expected":value,"replacement":successor}));
        }
    }
    Ok(json!(changes))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn robust_weight_is_per_work_and_phase_wraps(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let rows=vec![json!({"work":"a","value":[2.,4.]}),json!({"work":"a","value":[2.,4.]}),
            json!({"work":"a","value":[2.,4.]}),json!({"work":"b","value":[6.,8.]})];
        assert_eq!(fit("character-proportion",&rows,&mut b).unwrap(),json!([4.,6.]));
        let rows=vec![json!({"work":"a","value":0.99}),json!({"work":"b","value":0.01})];
        let result=fit("motion-phase",&rows,&mut b).unwrap();
        let phase=result["phaseTurns"].as_f64().unwrap();
        assert!(phase<0.015||phase>0.985);
    }
    #[test]fn exact_source_measurements_accumulate_and_replay_idempotently(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let mut knowledge=json!({"editableFields":{"width":{"authority":"owner","pointer":"/contour",
            "measurementLearning":{"kind":"style-contour","units":"px","reportPointer":"/width"}}},
            "contour":{"estimate":2.,"measurements":[]}});
        let a="a".repeat(64);let held="b".repeat(64);
        let packet=report_measurements("K04","owner","r1",&knowledge,&json!({"width":4.}),&[a.clone()],&[a,held],&Value::Null,&mut b).unwrap();
        let delta=changes("K04",&knowledge,&packet,&packet["evidence"],&mut b).unwrap();
        assert_eq!(delta[0]["replacement"]["estimate"],4.);
        knowledge["contour"]=delta[0]["replacement"].clone();
        assert_eq!(changes("K04",&knowledge,&packet,&packet["evidence"],&mut b).unwrap(),json!([]));
        let z="c".repeat(64);let held="d".repeat(64);
        let next=report_measurements("K04","owner","r2",&knowledge,&json!({"width":8.}),&[z.clone()],&[z,held],&Value::Null,&mut b).unwrap();
        let delta=changes("K04",&knowledge,&next,&next["evidence"],&mut b).unwrap();
        assert_eq!(delta[0]["replacement"]["estimate"],6.);
        assert_eq!(delta[0]["replacement"]["measurements"].as_array().unwrap().len(),2);
        let fake=changes("K04",&knowledge,&next,&json!(["f".repeat(64)]),&mut b).unwrap();
        assert_eq!(fake,json!([]));
    }
    #[test]fn reused_teaching_sources_do_not_gain_independent_weight_and_controls_do_not_merge(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let a="a".repeat(64);let extra="b".repeat(64);let z="c".repeat(64);let control="d".repeat(64);
        let rows=vec![
            json!({"work":"first","value":2.,"teachingRoots":[a],"sourceRoots":[a,control]}),
            json!({"work":"increment","value":2.,"teachingRoots":[a,extra],"sourceRoots":[a,extra,control]}),
            json!({"work":"distinct","value":8.,"teachingRoots":[z],"sourceRoots":[z,control]})
        ];
        assert_eq!(fit("style-contour",&rows,&mut b).unwrap(),5.);
        let rows=vec![
            json!({"work":"first","value":"near","teachingRoots":[a],"sourceRoots":[a,control]}),
            json!({"work":"increment","value":"near","teachingRoots":[a,extra],"sourceRoots":[a,extra,control]}),
            json!({"work":"distinct","value":"far","teachingRoots":[z],"sourceRoots":[z,control]})
        ];
        assert_eq!(fit("theme-relation",&rows,&mut b).unwrap(),json!({"near":0.5,"far":0.5}));
    }
    #[test]fn methodology_pairs_survive_absence_of_global_common_work_and_cycles_defer(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let mut rows=vec![
            json!({"work":"AB","value":"A","loss":0.2}),json!({"work":"AB","value":"B","loss":0.7}),
            json!({"work":"BC","value":"B","loss":0.3}),json!({"work":"BC","value":"C","loss":0.6}),
            json!({"work":"AC","value":"A","loss":0.1}),json!({"work":"AC","value":"C","loss":0.4})
        ];
        let result=fit("methodology-outcome",&rows,&mut b).unwrap();
        assert_eq!(result["parameter"],"A");assert_eq!(result["sourceWorks"],2);
        assert_eq!(result["pairedComparisons"].as_array().unwrap().len(),3);
        // No common work across all settings: both matched comparisons are
        // meaningful, but a cycle cannot promote any setting.
        rows[5]["loss"]=json!(0.01);
        let result=fit("methodology-outcome",&rows,&mut b).unwrap();
        assert_eq!(result["state"],"no-comparable-outcomes");
        assert_eq!(result["pairedComparisons"].as_array().unwrap().len(),3);
    }
    #[test]fn relation_support_and_measured_procedure_outcomes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let rows=vec![json!({"work":"a","value":true}),json!({"work":"a","value":true}),json!({"work":"b","value":false})];
        assert_eq!(fit("theme-relation",&rows,&mut b).unwrap(),json!({"true":0.5,"false":0.5}));
        let rows=vec![json!({"work":"a","value":[1],"loss":0.4}),json!({"work":"a","value":[2],"loss":0.2})];
        assert_eq!(fit("methodology-outcome",&rows,&mut b).unwrap()["parameter"],json!([2]));
    }
}
