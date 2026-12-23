//! Measurements on actual, clocked original PCM. A periodic onset grid is a
//! hypothesis, not a transcription, metre, named chord or verified work.
use super::{amount, fft, number, size, AtomicBool, Budget, Complex, Result, Signal, Value, json};
#[path="owned_music_pulse_track.rs"]mod pulse_track;
#[path="owned_music_recurrence.rs"]mod phrase_recurrence;

#[derive(Clone, Copy)]
struct Frame {
    sample: usize,
    energy: f64,
    flux: f64,
    chroma: [f64;12],
    chroma_energy: f64,
}

fn policy_limit(plan: &Value, field: &str) -> Result<usize> {
    let value = size(&plan[field])?;
    if value == 0 { return Err("E_TYPE: musical source observation capacity".into()); }
    Ok(value)
}
fn median(values: &mut [f64]) -> f64 {
    values.sort_unstable_by(f64::total_cmp);
    values[values.len()/2]
}
fn gcd(mut a: usize, mut b: usize) -> usize {
    while b != 0 { let r = a % b; a = b; b = r; } a
}
fn phase_error(coordinate: usize, phase: usize, lag: usize) -> usize {
    let relative = coordinate % lag;
    let gap = relative.abs_diff(phase);
    gap.min(lag - gap)
}
fn average(frames:&[Frame],budget:&mut Budget,cancel:&AtomicBool)->Result<([f64;12],f64)>{
    budget.charge(u64::try_from(frames.len())?.checked_mul(16).ok_or("E_LIMIT: novelty window work")?,cancel)?;
    let mut chroma=[0.0;12];let mut power=0.0;
    for frame in frames{for (sum,value) in chroma.iter_mut().zip(frame.chroma){*sum+=value;}
        power+=frame.energy;}
    for item in &mut chroma{*item/=frames.len() as f64;}
    Ok((chroma,power/frames.len() as f64))
}

struct Peak {lag:usize,phase:usize,correlation:f64,support:usize,phase_fit:f64}
fn observe_pulse(
    frames: &[Frame], onsets: &[(usize,f64)], rate: usize, hop: usize, plan: &Value, budget: &mut Budget, cancel: &AtomicBool
) -> Result<(Value,Option<usize>)> {
    let low = number(&plan["minimumTempoBpm"])?;
    let high = number(&plan["maximumTempoBpm"])?;
    let minimum_support = policy_limit(plan,"minimumPulseCycles")?;
    let maximum_options = policy_limit(plan,"maximumHypotheses")?;
    let confidence = number(&plan["minimumPulseCorrelation"])?;
    let uncertainty = number(&plan["minimumPulseMargin"])?;
    if !(0.0<low&&low<high&&(0.0..=1.0).contains(&confidence)&&(0.0..=1.0).contains(&uncertainty)) {
        return Err("E_TYPE: calibrated native pulse search range and thresholds".into());
    }
    let lower=(60.0 * rate as f64 / (hop as f64 * high)).ceil().max(1.0) as usize;
    let upper=((60.0 * rate as f64 / (hop as f64 * low)).floor() as usize).min(frames.len()/minimum_support);
    if lower>=upper || onsets.len()<minimum_support {
        return Ok((json!({"state":"unresolved","reason":"insufficient-onset-cycles","hypotheses":[]}),None));
    }
    // A low floor prevents silence from introducing its own periodicity.
    let allocation=amount(frames.len(),8)?.checked_add(amount(upper-lower+1,32)?)
        .and_then(|n|n.checked_add(amount(upper,8).ok()?))
        .and_then(|n|n.checked_add(amount(maximum_options.min(upper-lower+1),std::mem::size_of::<Peak>()).ok()?))
        .ok_or("E_LIMIT: onset autocorrelation scratch")?;
    budget.reserve(allocation)?;
    let result=(||{
        let mut envelope=vec![0.0;frames.len()];
        for (frame,strength) in onsets{envelope[*frame]=*strength;}
        let mut candidates=Vec::with_capacity(upper-lower+1);
        for lag in lower..=upper {
            budget.charge(u64::try_from(frames.len()-lag)?.checked_mul(8).ok_or("E_LIMIT: onset autocorrelation work")?,cancel)?;
            let(mut a,mut b,mut dot)=(0.0,0.0,0.0);
            let mut support=0usize;
            for (now,prior) in envelope[lag..].iter().zip(&envelope){a+=now*now;b+=prior*prior;dot+=now*prior;
                if *now>0.0&&*prior>0.0{support+=1;}}
            let correlation=(dot/(a*b).sqrt().max(f64::MIN_POSITIVE)).clamp(0.0,1.0);
            candidates.push((lag,correlation,support));
        }
        let mut peaks=Vec::with_capacity(maximum_options.min(candidates.len()));
        // Local maxima suppress adjacent lags within one resolvable peak.
        // We retain octave/time alternatives instead of treating strong
        // periodicity as evidence for one canonical beat hierarchy.
        for (index,(lag,correlation,support)) in candidates.iter().copied().enumerate(){
            budget.charge(1, cancel)?;
            if support<minimum_support-1 || correlation==0.0 ||
                index>0&&candidates[index-1].1>correlation ||
                index+1<candidates.len()&&candidates[index+1].1>=correlation {continue;}
            if peaks.len()>=maximum_options&&peaks.last().is_some_and(|p:&Peak|p.correlation>=correlation){continue;}
            let work=lag.checked_add(onsets.len().checked_mul(5).ok_or("E_LIMIT: onset phase observations")?)
                .and_then(|n|n.checked_add(peaks.len()))
                .ok_or("E_LIMIT: native phase work")?;
            budget.charge(u64::try_from(work)?,cancel)?;
            let mut phases=vec![0.0;lag];
            let mut mass=0.0;
            for &(at,strength) in onsets {
                let phase=at%lag;phases[phase]+=strength;mass+=strength;
                if lag>2{phases[(phase+lag-1)%lag]+=strength*0.25;phases[(phase+1)%lag]+=strength*0.25;}
            }
            let mut best=0;
            for id in 1..lag { if phases[id]>phases[best]{best=id;} }
            let phase_fit=phases[best]/mass.max(f64::MIN_POSITIVE);
            let insert=peaks.partition_point(|p:&Peak|p.correlation>correlation ||
                (p.correlation==correlation&&p.phase_fit>=phase_fit));
            if insert<maximum_options{if peaks.len()==maximum_options{peaks.pop();}
                peaks.insert(insert,Peak{lag,phase:best,correlation,support,phase_fit});}
        }
        let Some(main)=peaks.first()else{return Ok((json!({"state":"unresolved","reason":"no-independent-periodic-onset-pairs","hypotheses":[]}),None));};
        let overlap=peaks.get(1).map_or(0.0,|p|p.correlation);
        let selected=main.correlation>=confidence&&main.correlation-overlap>=uncertainty;
        let analysis_frame_offset=frames[0].sample;
        let mut hypotheses=Vec::with_capacity(peaks.len());
        let projected=amount(peaks.len(),768)?;
        budget.reserve(projected)?;
        budget.charge(u64::try_from(peaks.len())?.checked_mul(24+u64::try_from(onsets.len())?).ok_or("E_LIMIT: pulse result work")?,cancel)?;
        for p in &peaks {
            let period=p.lag.checked_mul(hop).ok_or("E_LIMIT: actual pulse-sample period")?;
            let numerator=60usize.checked_mul(rate).ok_or("E_LIMIT: actual BPM rational")?;
            let divisor=gcd(numerator,period);
            let offset=(p.phase.checked_mul(hop).and_then(|phase|phase.checked_add(analysis_frame_offset))
                .ok_or("E_LIMIT: actual pulse phase timestamp")?)%period;
            let jitter=onsets.iter().map(|(index,_)|phase_error(*index,p.phase,p.lag) as f64).sum::<f64>() / onsets.len() as f64;
            hypotheses.push(json!({"periodSamples":period,"phaseSample":offset,"tempoBpm":{"numerator":numerator/divisor,"denominator":period/divisor},
                "lagFrames":p.lag,"pairSupport":p.support,"correlation":p.correlation,"onsetPhaseFit":p.phase_fit,
                "meanOnsetResidualSamples":jitter*hop as f64,"notatedTickUnitKnown":false}));
        }
        Ok((json!({"state":if selected{"hypothesis-resolved"}else{"ambiguous"},
            "selected":if selected{json!(0)}else{Value::Null},"hypotheses":hypotheses,
            "correlationMargin":main.correlation-overlap,"basis":"windowed-spectral-flux-onset-periodicity",
            "metricHierarchyKnown":false,"timeSignatureKnown":false,
            "uncertainty":"raw audio does not by itself establish the intended beat level, metre or notated tempo"}),if selected{Some(main.lag)}else{None}))
    })();
    budget.release(allocation);result
}

pub(super) fn observe(plan:&Value,inputs:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let baseline=budget.live_bytes;
    let result=observe_inner(plan,inputs,budget,cancel);
    if result.is_err(){budget.live_bytes=baseline;}
    result
}
fn observe_inner(plan:&Value,inputs:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let frame=policy_limit(plan,"frameSamples")?;
    let hop=policy_limit(plan,"hopSamples")?;
    let context=policy_limit(plan,"changeContextFrames")?;
    let maximum_frames=policy_limit(plan,"maximumFrames")?;
    let maximum_channels=policy_limit(plan,"maximumChannels")?;
    let maximum_samples=policy_limit(plan,"maximumSamples")?;
    let rate=size(&inputs["sampleRate"])?;
    let minimum_hz=number(&plan["minimumSpectralHz"])?;
    let maximum_hz=number(&plan["maximumSpectralHz"])?;
    let tuning=number(&plan["referenceA4Hz"])?;
    let onset_floor=number(&plan["minimumFlux"])?;
    let multiplier=number(&plan["onsetMadMultiplier"])?;
    let change_threshold=number(&plan["minimumChangeContrast"])?;
    if rate==0 || frame<16 || !frame.is_power_of_two() || hop>frame || !(0.0<minimum_hz&&minimum_hz<maximum_hz&&tuning>0.0) ||
        !(onset_floor>0.0&&multiplier>0.0&&change_threshold>0.0) {
        return Err("E_TYPE: calibrated native spectral observation window".into());
    }
    let audio=&inputs["signal"];
    let shape=audio["shape"].as_array().filter(|x|x.len()==3).ok_or("E_TYPE: original musical PCM extent")?;
    if size(&shape[1])?>maximum_channels || size(&shape[2])?>maximum_samples {
        return Err("E_RESOURCE_EXHAUSTED: exact original musical PCM grant".into());
    }
    let signal=Signal::read(audio,budget,cancel)?;
    let count=if signal.samples>=frame{(signal.samples-frame)/hop+1}else{0};
    if count==0 {
        signal.release(budget);
        return Ok(json!({"observation":{"schema":"asterion.native-musical-observation/1",
            "clock":{"sampleRate":rate,"observedSamples":0,"originalSamples":size(&shape[2])?},
            "pulse":{"state":"unresolved","reason":"shorter-than-one-complete-analysis-frame","hypotheses":[]},
            "onsets":[],"pitchClassObservations":[],"changes":[],"claimsTranscription":false}}));
    }
    if count>maximum_frames{return Err("E_RESOURCE_EXHAUSTED: actual musical observation frame count".into());}
    let length=frame/2+1;
    let lower=(minimum_hz*frame as f64/rate as f64).ceil().max(1.0) as usize;
    let upper=((maximum_hz*frame as f64/rate as f64).floor() as usize).min(length.saturating_sub(2));
    if lower>=upper {return Err("E_RANGE: retained spectrum cannot resolve the requested acoustic band".into());}
    let scratch=amount(frame,24)?.checked_add(amount(length,24)?).and_then(|n|n.checked_add(amount(count,192).ok()?))
        .ok_or("E_LIMIT: spectral analysis working set")?;
    budget.reserve(scratch)?;
    budget.charge(u64::try_from(frame)?,cancel)?;
    let window=(0..frame).map(|i|0.5-0.5*libm::cos(std::f64::consts::TAU*i as f64/(frame-1)as f64)).collect::<Vec<_>>();
    let mut fft_input=vec![Complex::default();frame];
    let mut power=vec![0.0;length];
    let mut previous=vec![0.0;length];
    let mut frames=Vec::with_capacity(count);
    let mut prior_rms=0.0;
    for index in 0..count {
        let start=index*hop;
        power.fill(0.0);
        let mut energy=0.0;
        for channel in 0..signal.channels{
            budget.charge(u64::try_from(frame)?.checked_mul(4).ok_or("E_LIMIT: channel spectrum work")?,cancel)?;
            for bin in 0..frame {
                let sample=signal.value(channel,start+bin);
                energy+=sample*sample;
                fft_input[bin]=Complex{real:sample*window[bin],imaginary:0.0};
            }
            fft(&mut fft_input,false,budget,cancel)?;
            for (total,f) in power.iter_mut().zip(&fft_input){*total+=f.real*f.real+f.imaginary*f.imaginary;}
        }
        budget.charge(u64::try_from(upper-lower+1)?.checked_mul(18).ok_or("E_LIMIT: spectral novelty work")?,cancel)?;
        let rms=(energy/(frame*signal.channels)as f64).sqrt();
        let mut flux=0.0;
        let mut chroma=[0.0;12];
        for bin in lower..=upper {
            let value=(power[bin]/signal.channels as f64).sqrt()/frame as f64;
            let logged=libm::log1p(value*100.0);
            flux+=(logged-previous[bin]).max(0.0);
            previous[bin]=logged;
            if power[bin]>0.0&&power[bin]>=power[bin-1]&&power[bin]>power[bin+1]{
                // Local parabolic interpolation limits systematic frequency
                // bin rounding. Chroma is tonal evidence, not note identity.
                let a=power[bin-1];let b=power[bin];let c=power[bin+1];
                let curvature=a-2.0*b+c;
                let delta=if curvature.abs()>f64::MIN_POSITIVE{(0.5*(a-c)/curvature).clamp(-0.5,0.5)}else{0.0};
                let hertz=(bin as f64+delta)*rate as f64/frame as f64;
                let midi=69.0+12.0*libm::log2(hertz/tuning);
                let nearest=midi.round();
                let fidelity=(1.0-2.0*(midi-nearest).abs()).max(0.0);
                chroma[(nearest as i32).rem_euclid(12)as usize]+=value*fidelity;
            }
        }
        let chroma_energy=chroma.iter().sum::<f64>();
        if chroma_energy>0.0{for x in &mut chroma{*x/=chroma_energy;}}
        let flux=flux/(upper-lower+1)as f64+0.5*(rms-prior_rms).max(0.0);
        if !rms.is_finite()||!flux.is_finite()||!chroma_energy.is_finite(){return Err("E_NUMERIC: finite musical signal observations".into());}
        // No claim about an onset before the first complete source frame.
        frames.push(Frame{sample:start+frame/2,energy:rms,flux:if index==0 {0.0}else{flux},chroma,chroma_energy});
        prior_rms=rms;
    }
    budget.charge(u64::try_from(count)?.checked_mul(2*(count.ilog2() as u64+1)).ok_or("E_LIMIT: robust novelty work")?,cancel)?;
    let mut novelty=frames.iter().map(|f|f.flux).collect::<Vec<_>>();
    let middle=median(&mut novelty);
    for value in &mut novelty{*value=(*value-middle).abs();}
    let mad=median(&mut novelty);
    let cutoff=(middle+multiplier*mad).max(onset_floor);
    let onsets=(1..count.saturating_sub(1)).filter_map(|i|{
        (frames[i].flux>=cutoff&&frames[i].flux>=frames[i-1].flux&&frames[i].flux>frames[i+1].flux).then_some((i,frames[i].flux))
    }).collect::<Vec<_>>();
    let (pulse,lag)=observe_pulse(&frames,&onsets,rate,hop,plan,budget,cancel)?;
    let adaptive=pulse_track::track(&onsets,frames[0].sample,rate,hop,plan,budget,cancel)?;
    let recurrence=phrase_recurrence::observe(&frames,&onsets,plan,budget,cancel)?;
    budget.reserve(amount(count,1280)?)?;
    let neighborhood=lag.unwrap_or(context).max(context).min(count/2);
    let mut changes=Vec::new();
    if neighborhood>0{
        for position in (neighborhood..count-neighborhood).step_by(context){
            let (before,before_rms)=average(&frames[position-neighborhood..position],budget,cancel)?;
            let(after,after_rms)=average(&frames[position..position+neighborhood],budget,cancel)?;
            let harmonic=0.5*before.iter().zip(after).map(|(a,b)|(*a-b).abs()).sum::<f64>();
            let contrast=(after_rms-before_rms).abs()/after_rms.max(before_rms).max(f64::MIN_POSITIVE);
            if harmonic.max(contrast)>=change_threshold {
                changes.push(json!({"candidateSample":frames[position].sample,"contextFramesEachSide":neighborhood,
                    "harmonicContrast":harmonic,"energyContrast":contrast,"state":"acoustic-change-not-phrase-label"}));
            }
        }
    }
    let result=json!({"schema":"asterion.native-musical-observation/1",
        "clock":{"sampleRate":rate,"originalSamples":signal.samples,"observedSamples":(count-1)*hop+frame,
            "unobservedTailSamples":signal.samples-((count-1)*hop+frame),"frameSamples":frame,"hopSamples":hop,
            "coordinate":"source-sample-index-from-first-decoded-frame"},
        "pulse":pulse,"adaptivePulse":adaptive,"phraseRecurrence":recurrence,
        "onsetCalibration":{"medianFlux":middle,"medianAbsoluteDeviation":mad,"appliedThreshold":cutoff},
        "onsets":onsets.iter().map(|(index,flux)|json!({"centerSample":frames[*index].sample,"flux":flux,
            "localizationUncertaintySamples":frame/2})).collect::<Vec<_>>(),
        "pitchClassObservations":frames.iter().map(|f|json!({"centerSample":f.sample,"energyRms":f.energy,
            "classMass":f.chroma,"pitchedPeakSupport":f.chroma_energy,
            "referenceA4Hz":tuning,"chromaticConvention":"C=0 in 12-tone equal temperament; no inferred key or note labels"})).collect::<Vec<_>>(),
        "changes":changes,"claimsTranscription":false,"claimsAttribution":false,"independentMusicalAcceptance":"pending"});
    budget.release(scratch);signal.release(budget);
    Ok(json!({"observation":result}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn plan()->Value{json!({"frameSamples":512,"hopSamples":128,"changeContextFrames":4,
        "maximumFrames":768,"maximumChannels":2,"maximumSamples":65536,
        "minimumTempoBpm":45.0,"maximumTempoBpm":200.0,"minimumPulseCycles":4,"maximumHypotheses":6,
        "minimumPulseCorrelation":0.45,"minimumPulseMargin":0.1,"minimumSpectralHz":45.0,"maximumSpectralHz":3300.0,
        "referenceA4Hz":440.0,"minimumFlux":0.001,"onsetMadMultiplier":3.0,"minimumChangeContrast":0.35})}
    fn signal(samples:&[f64])->Value{json!({"sampleRate":8192,"signal":{"shape":[1,1,samples.len()],"values":samples}})}

    #[test]
    fn actual_pcm_attacks_support_an_exact_tempo_candidate_without_asserting_metre()->Result<()>{
        let period=4096;
        // Independent source truth: identical positive/negative transients
        // every half second, with no perceptual assertion of the beat level.
        let mut input=vec![0.0;period*10];
        for onset in (period..input.len()).step_by(period){
            for index in 0..96{
                input[onset+index]=0.5*(1.0-index as f64/96.0)*if index%3==0{1.0}else{-0.5};
            }
        }
        let cancel=AtomicBool::new(false);
        let result=observe(&plan(),&signal(&input),&mut Budget::new(1<<28,25_000_000),&cancel)?;
        let observation=&result["observation"];
        assert_eq!(observation["clock"]["originalSamples"],input.len());
        assert_eq!(observation["claimsTranscription"],false);
        assert_eq!(observation["pulse"]["timeSignatureKnown"],false);
        let candidates=observation["pulse"]["hypotheses"].as_array().ok_or("actual periodic hypotheses")?;
        assert!(candidates.iter().any(|row|row["periodSamples"].as_u64().is_some_and(|samples|samples.abs_diff(period as u64)<=128)));
        assert!(observation["onsets"].as_array().is_some_and(|events|events.len()>=8));
        Ok(())
    }

    #[test]
    fn pitch_class_evidence_and_an_acoustic_change_do_not_assert_a_named_chord()->Result<()>{
        let input=(0..16384).map(|i|{
            let hz=if i<8192{440.0}else{329.6275569128699};
            0.25*libm::sin(std::f64::consts::TAU*hz*i as f64/8192.0)
        }).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        let observed=observe(&plan(),&signal(&input),&mut Budget::new(1<<28,25_000_000),&cancel)?;
        let observed=&observed["observation"];
        let dominant = |frame: usize| observed["pitchClassObservations"][frame]["classMass"].as_array().unwrap().iter().enumerate()
            .max_by(|a,b|a.1.as_f64().unwrap().total_cmp(&b.1.as_f64().unwrap())).map(|(index,_)|index);
        assert_eq!(dominant(20),Some(9));
        assert_eq!(dominant(95),Some(4));
        assert!(observed["changes"].as_array().is_some_and(|rows|rows.iter().any(|row|
            row["candidateSample"].as_u64().is_some_and(|sample|sample.abs_diff(8192)<=1024)&&row["state"]=="acoustic-change-not-phrase-label")));
        assert_eq!(observed["claimsAttribution"],false);
        Ok(())
    }

    #[test]
    fn silence_and_resource_failure_are_not_metrical_observations()->Result<()>{
        let cancel=AtomicBool::new(false);
        let input=signal(&vec![0.0;8192]);
        let observed=observe(&plan(),&input,&mut Budget::new(1<<28,6_000_000),&cancel)?;
        assert_eq!(observed["observation"]["pulse"]["state"],"unresolved");
        assert_eq!(observed["observation"]["onsets"],json!([]));
        let mut b=Budget::new(1<<24,9000);b.reserve(64)?;
        assert!(observe(&plan(),&input,&mut b,&cancel).is_err());
        assert_eq!(b.live_bytes,64);
        assert!(b.work>=8192);
        Ok(())
    }
}
