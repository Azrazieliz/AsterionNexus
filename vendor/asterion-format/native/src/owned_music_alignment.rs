//! Align independently supplied musical labels to actual source observations.
//! Neither clocks nor pitch-class evidence can infer a named function, note,
//! metre, or phrase. Such labels only enter from the admitted sidecar.
use super::{amount, number, size, AtomicBool, Budget, Result, Value, json};
use std::collections::BTreeSet;

fn field<'a>(row:&'a Value,key:&str)->Result<&'a str>{
    row[key].as_str().filter(|s|!s.is_empty()).ok_or_else(||format!("E_TYPE: musical anchor field {key}").into())
}
fn positive(row:&Value,key:&str)->Result<usize>{let n=size(&row[key])?;if n==0{Err(format!("E_TYPE: positive musical anchor field {key}").into())}else{Ok(n)}}

#[derive(Clone, Copy)]
struct Anchor{tick:usize,sample:usize,observation:Option<usize>,holdout:bool}

#[derive(Clone, Copy)]
struct AtSample{numerator:i128,denominator:i128}
impl AtSample{
    fn absolute_error(self,actual:usize)->f64{
        ((self.numerator-self.denominator*actual as i128).abs() as f64)/self.denominator as f64
    }
    fn value(self)->Result<Value>{
        fn gcd(mut a:i128,mut b:i128)->i128{while b>0{let r=a%b;a=b;b=r;}a}
        let div=gcd(self.numerator,self.denominator);
        Ok(json!({"numerator":u64::try_from(self.numerator/div)?,"denominator":u64::try_from(self.denominator/div)?}))
    }
    fn before(self,sample:usize)->bool{self.numerator<=sample as i128*self.denominator}
}

fn project(tick:usize,fit:&[Anchor])->Result<AtSample>{
    let end=fit.partition_point(|row|row.tick<tick);
    if end==0 && fit[0].tick!=tick || end==fit.len(){return Err("E_CLOCK: musical time is outside the independently anchored span".into());}
    if fit[end].tick==tick{return Ok(AtSample{numerator:fit[end].sample as i128,denominator:1});}
    let left=fit[end-1];let right=fit[end];
    let ticks=(right.tick-left.tick)as i128;
    let base=(left.sample as i128).checked_mul(ticks).ok_or("E_LIMIT: exact musical sample clock")?;
    let advance=((tick-left.tick)as i128).checked_mul((right.sample-left.sample)as i128).ok_or("E_LIMIT: exact musical sample interpolation")?;
    Ok(AtSample{numerator:base.checked_add(advance).ok_or("E_LIMIT: derived musical sample position")?,denominator:ticks})
}

fn closest_onset(sample:usize,events:&[Value],maximum_error:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<Option<(usize,usize)>>{
    budget.charge(u64::try_from(events.len().checked_mul(3).ok_or("E_LIMIT: observed onset scan")?)?,cancel)?;
    let mut best=None;
    let mut tie=false;
    for(index,row)in events.iter().enumerate(){
        let actual=size(&row["centerSample"])?;let error=sample.abs_diff(actual);
        if error>maximum_error{continue;}
        match best{
            None=>{best=Some((index,actual,error));tie=false;}
            Some((_,_,prior))if error<prior=>{best=Some((index,actual,error));tie=false;}
            Some((_,_,prior))if error==prior=>tie=true,
            _=>(),
        }
    }
    Ok(if tie{None}else{best.map(|(index,actual,_)|(index,actual))})
}

fn range_samples(start:AtSample,end:AtSample,frames:&[Value],budget:&mut Budget,cancel:&AtomicBool)->Result<(usize,usize)>{
    // The actual raw upstream observer emits strictly increasing immutable
    // sample positions. Locate this interval without copying the observation.
    budget.charge(u64::try_from(frames.len().max(1).ilog2()+2)?*4,cancel)?;
    let first=frames.partition_point(|frame|!start.before(frame["centerSample"].as_u64().unwrap_or(0) as usize));
    let last=frames.partition_point(|frame|!end.before(frame["centerSample"].as_u64().unwrap_or(0) as usize));
    Ok((first,last))
}

pub(super) fn align(plan:&Value,input:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let before=budget.live_bytes;
    let result=align_inner(plan,input,budget,cancel);
    if result.is_err(){budget.live_bytes=before;}
    result
}

fn align_inner(plan:&Value,input:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let observed=&input["observation"];let labels=&input["annotations"];
    if observed["schema"]!="asterion.native-musical-observation/1"||observed["claimsTranscription"]!=false||
        labels["schema"]!="asterion.musical-structure-anchors/1"||labels["sourceAudioSha256"]!=input["audioSha256"]||
        labels["track"]!=input["audioTrack"]||input["audioSha256"]==input["annotationSha256"]{
        return Err("E_EVIDENCE: exact audio observation and separately authorized annotation media scope".into());
    }
    let partition=field(labels,"partition")?;
    if !matches!(partition,"fit"|"selection"){return Err("E_PERMISSION: test annotations remain untouched".into());}
    let work=field(labels,"sourceWork")?;let session=field(labels,"sourceSession")?;
    let era=field(labels,"era")?;let ticks_per_beat=positive(labels,"ticksPerBeat")?;
    let proof=field(input,"observationRevision")?;
    let audio_root=field(input,"audioRoot")?;let annotation_root=field(input,"annotationRoot")?;
    if audio_root==annotation_root{return Err("E_EVIDENCE: distinct independently supplied annotation root".into());}
    let maximum_anchors=positive(plan,"maximumAnchors")?;
    let maximum_segments=positive(plan,"maximumRegions")?;
    let maximum_systems=positive(plan,"maximumSystems")?;
    let maximum_observations=positive(plan,"maximumAcousticObservations")?;
    let tolerance=positive(plan,"maximumAnchorOnsetErrorSamples")?;
    let maximum_residual=number(&plan["maximumSelectionResidualSamples"])?;
    let minimum_mass=number(&plan["minimumAnnotatedPitchClassMass"])?;
    let minimum_tonal_support=number(&plan["minimumPitchedPeakSupport"])?;
    let minimum_segment_frames=positive(plan,"minimumSegmentFrames")?;
    if !(maximum_residual>0.0&&minimum_mass>0.0&&minimum_mass<=1.0&&minimum_tonal_support>0.0){
        return Err("E_TYPE: exact declared calibration thresholds".into());
    }
    let clock=&observed["clock"];
    let recorded_samples=positive(clock,"observedSamples")?;let source_rate=positive(clock,"sampleRate")?;
    let original_samples=positive(clock,"originalSamples")?;
    if recorded_samples>original_samples{return Err("E_CLOCK: actual observed sample extent".into());}
    let events=observed["onsets"].as_array().filter(|rows|rows.len()<=maximum_observations)
        .ok_or("E_RESOURCE_EXHAUSTED: bounded source-onset observations")?;
    let chroma=observed["pitchClassObservations"].as_array().filter(|rows|rows.len()<=maximum_observations)
        .ok_or("E_RESOURCE_EXHAUSTED: bounded source tonal observations")?;
    let changes=observed["changes"].as_array().filter(|rows|rows.len()<=maximum_observations)
        .ok_or("E_RESOURCE_EXHAUSTED: bounded original structural change observations")?;
    let records=events.len().checked_add(chroma.len()).and_then(|n|n.checked_add(changes.len())).ok_or("E_LIMIT: measured original count")?;
    budget.charge(u64::try_from(records)?,cancel)?;
    for (sample,rows) in [("centerSample",events),("centerSample",chroma),("candidateSample",changes)] {
        let mut previous=None;
        for row in rows{
            let time=size(&row[sample])?;
            if time>=recorded_samples||previous.is_some_and(|p|time<=p){return Err("E_CLOCK: ordered original measurement time".into());}
            previous=Some(time);
        }
    }
    let anchor_rows=labels["anchors"].as_array().filter(|rows|rows.len()>=3&&rows.len()<=maximum_anchors)
        .ok_or("E_EVIDENCE: finite independently selected fit and check anchors")?;
    let systems=labels["systems"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=maximum_systems)
        .ok_or("E_RESOURCE_EXHAUSTED: actual scoped fit systems")?;
    let scratch=amount(anchor_rows.len(),512)?.checked_add(amount(systems.len(),256)?)
        .ok_or("E_LIMIT: exact anchor sidecar scratch")?;
    budget.reserve(scratch)?;
    let mut fit=Vec::new();let mut check=Vec::new();let mut seen_observations=BTreeSet::new();
    let mut prior=None;
    for row in anchor_rows{
        budget.charge(6,cancel)?;
        let tick=size(&row["tick"])?;let captured=size(&row["sample"])?;
        let holdout=match field(row,"partition")?{"calibration"=>false,"check"=>true,_=>return Err("E_SCOPE: explicit within-work clock split".into())};
        let (observation,sample)=match field(row,"kind")?{
            "onset"=>{let(index,actual)=closest_onset(captured,events,tolerance,budget,cancel)?
                .ok_or("E_EVIDENCE: independent note-time anchor has no unique actual measured onset")?;
                if !seen_observations.insert(index){return Err("E_EVIDENCE: calibration and check must address distinct measured onset events".into());}
                (Some(index),actual)},
            "source-start" if !holdout&&tick==0&&captured==0=>(None,0),
            "observed-end" if !holdout&&captured==recorded_samples=>(None,recorded_samples),
            _=>return Err("E_EVIDENCE: an anchor cannot substitute an asserted or padded sample location".into()),
        };
        if prior.is_some_and(|(t,s)|tick<=t||sample<=s){return Err("E_CLOCK: strictly advancing independently aligned score and audio anchors".into());}
        prior=Some((tick,sample));
        let aligned=Anchor{tick,sample,observation,holdout};if holdout{check.push(aligned);}else{fit.push(aligned);}
    }
    if fit.len()<2||check.is_empty(){return Err("E_EVIDENCE: at least two fit knots and one independently selected observed time check".into());}
    let mut error=0.0;let mut clock_witness=Vec::new();
    for row in &check{
        budget.charge(12,cancel)?;
        // Guard by interior support; never extrapolate over a held-out event.
        let prediction=project(row.tick,&fit)?;let residual=prediction.absolute_error(row.sample);
        error+=residual*residual;
        clock_witness.push(json!({"tick":row.tick,"sourceSample":row.sample,"rawOnsetIndex":row.observation,
            "predictedSample":prediction.value()?,"residualSamples":residual}));
    }
    let rms=(error/check.len()as f64).sqrt();
    if rms>maximum_residual||!rms.is_finite(){return Ok(json!({"alignment":{
        "state":"unresolved-held-out-clock","heldOutRmsSamples":rms,"maximumHeldOutRmsSamples":maximum_residual,
        "clockChecks":clock_witness,"reconstructionEvidence":{"schema":"asterion.native-reconstruction-evidence/1","derivative":"K05","observations":[]},
        "claimsTranscription":false}}));}

    let mut observations=Vec::new();let mut invalid=Vec::new();let mut unique=BTreeSet::new();
    let mut regions_count=0usize;
    for system in systems{
        let id=field(system,"id")?;let role=field(system,"role")?;let kind=field(system,"kind")?;
        if !matches!(kind,"form"|"phrase"|"harmony") || !unique.insert(id){return Err("E_TYPE: unique existing scoped musical grammar systems".into());}
        let regions=system["regions"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: actual annotated score regions")?;
        regions_count=regions_count.checked_add(regions.len()).filter(|n|*n<=maximum_segments).ok_or("E_RESOURCE_EXHAUSTED: bounded annotated regions")?;
        let mut sequence=Vec::new();let mut region_error=Vec::new();let mut next=None;
        for region in regions{
            budget.charge(16,cancel)?;
            let function=field(region,"function")?;
            budget.reserve(4096u64.checked_add(amount(function.len(),8)?).ok_or("E_LIMIT: observed musical region projection")?)?;
            let tick=size(&region["startTick"])?;let duration=positive(region,"durationTicks")?;
            if next.is_some_and(|end|end!=tick){return Err("E_CLOCK: contiguous independently annotated sequence".into());}
            let end=tick.checked_add(duration).ok_or("E_LIMIT: annotated musical tick extent")?;next=Some(end);
            let start=project(tick,&fit)?;
            let stop=project(end,&fit)?;
            let (first,last)=range_samples(start,stop,chroma,budget,cancel)?;
            let cue=match region["startCue"].as_str(){
                Some("onset")=>Some((events,"centerSample","onset")),
                Some("acoustic-change")=>Some((changes,"candidateSample","acoustic-change")),
                None if region["startCue"].is_null()=>None,
                _=>return Err("E_TYPE: optional independently specified acoustic anchor cue".into()),
            };
            let boundary=if let Some((rows,field,kind))=cue{
                budget.charge(u64::try_from(rows.len())?.checked_mul(4).ok_or("E_LIMIT: independent boundary cue work")?,cancel)?;
                let mut best=None;
                let mut closest=tolerance as f64;
                let mut tie=false;
                for (id,event)in rows.iter().enumerate(){
                    let residual=start.absolute_error(size(&event[field])?);
                    if residual<closest || residual==closest&&best.is_none(){closest=residual;best=Some(id);tie=false;}
                    else if residual==closest{tie=true;}
                }
                if tie{best=None;}
                if best.is_none(){region_error.push(json!({"startTick":tick,"reason":"requested-boundary-cue-not-observed","cueKind":kind}));}
                json!({"cueKind":kind,"cueComparisonIndex":best,
                    "residualSamples":if best.is_some(){json!(closest)}else{Value::Null}})
            }else{Value::Null};
            let mut harmonic=Value::Null;
            if kind=="harmony"{
                let classes=region["pitchClasses"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=12).ok_or("E_TYPE: independently supplied harmonic role classes")?;
                let mut authored=BTreeSet::new();
                for pc in classes {
                    let p=size(pc)?;if p>=12||!authored.insert(p){return Err("E_TYPE: unique explicit annotated pitch classes".into());}
                }
                let mut mass=0.0;let mut count=0usize;
                for raw in &chroma[first..last] {
                    budget.charge(24,cancel)?;
                    if number(&raw["pitchedPeakSupport"])?<minimum_tonal_support{continue;}
                    let values=raw["classMass"].as_array().filter(|rows|rows.len()==12).ok_or("E_EVIDENCE: actual observed chroma shape")?;
                    for pc in &authored{mass+=number(&values[*pc])?;}count+=1;
                }
                let support=if count==0{0.0}else{mass/count as f64};
                harmonic=json!({"authoredPitchClasses":classes,"observedMassInAuthoredClasses":support,"supportedFrames":count,
                    "minimumObservedMass":minimum_mass,"functionInferredFromChroma":false});
                if count<minimum_segment_frames||support<minimum_mass{
                    region_error.push(json!({"startTick":tick,"reason":"insufficient-measured-tonal-support","evidence":harmonic}));
                }
            }else if last-first<minimum_segment_frames{
                region_error.push(json!({"startTick":tick,"reason":"insufficient-original-frame-coverage"}));
            }
            sequence.push(json!({"function":function,"startTick":tick,"durationTicks":duration,
                "nativeContent":{"labelOrigin":"independently-supplied-annotation","originalSampleStart":start.value()?,"originalSampleEnd":stop.value()?,
                    "firstPitchFrame":first,"pastLastPitchFrame":last,"harmonicConstraintEvidence":harmonic,"boundaryCueEvidence":boundary}}));
        }
        let label_bytes=[id,role,work,session,proof,era,audio_root,annotation_root].iter()
            .try_fold(0usize,|sum,s|sum.checked_add(s.len()).ok_or("E_LIMIT: native annotation metadata"))?;
        let projection=4096u64.checked_add(amount(label_bytes,12)?).ok_or("E_LIMIT: source-bound musical reconstruction rows")?;
        budget.reserve(projection)?;
        if !region_error.is_empty(){invalid.push(json!({"system":id,"unresolved":region_error}));continue;}
        let identity=crate::operative::digest("original-music-anchor-observations/v1",&json!({
            "audio":input["audioSha256"],"annotation":input["annotationSha256"],"system":id,"kind":kind,
            "sourceWork":work,"partition":partition,"observer":proof}))?;
        observations.push(json!({"id":identity,"system":id,"kind":kind,"era":era,"role":role,
            "ticksPerBeat":ticks_per_beat,"posteriorWeight":1,"partition":partition,"sourceWork":work,"sourceSession":session,
            "sourceAudioSha256":input["audioSha256"],"sourceAnnotationSha256":input["annotationSha256"],
            "sourceRoots":[audio_root,annotation_root],"sequence":sequence,
            "uncertainty":[{"scope":"annotator-supplied-function-labels","rawAudioClassifiesFunction":false,
                "heldOutClockRmsSamples":rms,"independentMusicalAcceptance":"pending"}]}));
    }
    let knots=fit.iter().map(|anchor|json!({"tick":anchor.tick,"sourceSample":anchor.sample,"rawOnsetIndex":anchor.observation,
        "heldOut":anchor.holdout})).collect::<Vec<_>>();
    let state=if observations.is_empty(){"unresolved-acoustic-support"}else if invalid.is_empty(){"source-bound-grammar-fit-candidate"}else{"partial-source-bound-grammar-fit-candidate"};
    let aligned=json!({"state":state,"clock":{"sampleRate":source_rate,"ticksPerBeat":ticks_per_beat,"knots":knots,
        "basis":"piecewise-rational-interpolation-of-observed-calibration-landmarks","heldOutChecks":clock_witness,
        "heldOutRmsSamples":rms,"maximumHeldOutRmsSamples":maximum_residual},
        "reconstructionEvidence":{"schema":"asterion.native-reconstruction-evidence/1","derivative":"K05","observations":observations},
        "unresolved":invalid,"claimsTranscription":false,"claimsAttribution":false,"vocabularyInferred":false,
        "independentSelectionOfFittedGrammar":"still-required"});
    budget.release(scratch);
    Ok(json!({"alignment":aligned}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn plan()->Value{json!({"maximumAnchors":16,"maximumRegions":12,"maximumSystems":4,"maximumAcousticObservations":64,
        "maximumAnchorOnsetErrorSamples":10,"maximumSelectionResidualSamples":3.0,"minimumAnnotatedPitchClassMass":0.8,
        "minimumPitchedPeakSupport":0.05,"minimumSegmentFrames":2})}
    fn fixture()->Value{
        // Independent source-time knot truth: tick 4 at 200 samples, tick 8
        // at 440 samples, then tick 12 at 700 samples. Tick 6 is withheld.
        let chroma=(40..700).step_by(40).map(|time|{
            let mut classes=[0.0;12];classes[if time<440{9}else{4}]=1.0;
            json!({"centerSample":time,"pitchedPeakSupport":0.4,"classMass":classes})
        }).collect::<Vec<_>>();
        json!({"audioSha256":"a".repeat(64),"annotationSha256":"b".repeat(64),"audioRoot":"original-audio-pinned",
            "annotationRoot":"independent-sidecar-pinned","audioTrack":2,"observationRevision":"signed-native-observer",
            "observation":{"schema":"asterion.native-musical-observation/1","claimsTranscription":false,
                "onsets":[{"centerSample":200},{"centerSample":320},{"centerSample":440}],
                "pitchClassObservations":chroma,"changes":[{"candidateSample":440}],
                "clock":{"sampleRate":1000,"originalSamples":720,"observedSamples":700}},
            "annotations":{"schema":"asterion.musical-structure-anchors/1","sourceAudioSha256":"a".repeat(64),"track":2,
                "sourceWork":"scope-recorded-work","sourceSession":"scope-separated-session","era":"era-a","ticksPerBeat":4,
                "partition":"selection","anchors":[{"tick":0,"kind":"source-start","sample":0,"partition":"calibration"},
                    {"tick":4,"kind":"onset","sample":199,"partition":"calibration"},
                    {"tick":6,"kind":"onset","sample":321,"partition":"check"},
                    {"tick":8,"kind":"onset","sample":439,"partition":"calibration"},
                    {"tick":12,"kind":"observed-end","sample":700,"partition":"calibration"}],
                "systems":[{"id":"heldout-harmony","kind":"harmony","role":"harmonic-function","regions":[
                    {"function":"the-annotator-harmonic-role-a","startTick":0,"durationTicks":8,"pitchClasses":[9]},
                    {"function":"the-annotator-harmonic-role-b","startTick":8,"durationTicks":4,
                        "pitchClasses":[4],"startCue":"acoustic-change"}]}]}})
    }

    #[test]
    fn produces_only_source_bound_holdout_candidate_with_exact_variable_clock()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1_000_000);
        let result=align(&plan(),&fixture(),&mut b,&cancel)?;
        let alignment=&result["alignment"];
        assert_eq!(alignment["state"],"source-bound-grammar-fit-candidate");
        assert_eq!(alignment["clock"]["heldOutChecks"][0]["rawOnsetIndex"],1);
        assert_eq!(alignment["clock"]["heldOutChecks"][0]["predictedSample"],json!({"numerator":320,"denominator":1}));
        let row=&alignment["reconstructionEvidence"]["observations"][0];
        assert_eq!(row["partition"],"selection");
        assert_eq!(row["sourceRoots"],json!(["original-audio-pinned","independent-sidecar-pinned"]));
        assert_eq!(row["sequence"][1]["function"],"the-annotator-harmonic-role-b");
        assert_eq!(row["sequence"][1]["nativeContent"]["boundaryCueEvidence"]["cueComparisonIndex"],0);
        assert!(row.get("notes").is_none());
        assert_eq!(alignment["claimsTranscription"],false);
        Ok(())
    }

    #[test]
    fn wrong_independent_clock_or_harmonic_evidence_cannot_be_fitted()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1_000_000);
        let mut shifted=fixture();
        shifted["annotations"]["anchors"][2]["sample"]=json!(340);
        shifted["observation"]["onsets"][1]["centerSample"]=json!(340);
        let result=align(&plan(),&shifted,&mut b,&cancel)?;
        assert_eq!(result["alignment"]["state"],"unresolved-held-out-clock");
        assert_eq!(result["alignment"]["reconstructionEvidence"]["observations"],json!([]));

        let mut wrong=fixture();wrong["annotations"]["systems"][0]["regions"][1]["pitchClasses"]=json!([8]);
        let result=align(&plan(),&wrong,&mut b,&cancel)?;
        assert_eq!(result["alignment"]["state"],"unresolved-acoustic-support");
        assert_eq!(result["alignment"]["reconstructionEvidence"]["observations"],json!([]));

        let mut split_leak=fixture();split_leak["annotations"]["anchors"][2]["sample"]=json!(200);
        assert!(align(&plan(),&split_leak,&mut b,&cancel).is_err());
        let mut wrong_recording=fixture();wrong_recording["annotations"]["sourceAudioSha256"]=json!("c".repeat(64));
        assert!(align(&plan(),&wrong_recording,&mut b,&cancel).is_err());
        Ok(())
    }
}
