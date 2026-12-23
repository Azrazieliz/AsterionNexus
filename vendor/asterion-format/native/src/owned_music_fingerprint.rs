//! Metered original-clock and calibrated uniform replay-speed sample similarity.
//! This compares actual signal shapes, not Artist identity, independent pitch
//! transposition, nonlinear time stretching, or perceptual originality.
use super::{amount, number, size, AtomicBool, Budget, Result, Signal, Value, json};

#[derive(Clone, Copy, PartialEq)]
pub(super) struct Geometry { pub(super) rate: usize, pub(super) window: usize, pub(super) hop: usize, bins: usize }
impl Geometry {
    fn parse(value: &Value, plan: &Value) -> Result<Self> {
        let geometry = Self {
            rate: size(&value["sampleRate"])?, window: size(&value["windowSamples"])?,
            hop: size(&value["hopSamples"])?, bins: size(&value["bins"])?,
        };
        if geometry.rate == 0 || geometry.window == 0 || geometry.window > size(&plan["maximumSamples"])?
            || geometry.hop == 0 || geometry.hop > geometry.window || geometry.bins < 3
            || geometry.bins > geometry.window || geometry.window % geometry.bins != 0
            || geometry.bins > size(&plan["maximumFingerprintBins"])?
        { return Err("E_TYPE: admitted musical fingerprint timebase and bins".into()); }
        Ok(geometry)
    }
    fn count(self, samples: usize) -> usize {
        if samples < self.window { 0 } else { (samples - self.window) / self.hop + 1 }
    }
    fn value(self) -> Value {
        json!({"sampleRate":self.rate, "windowSamples":self.window, "hopSamples":self.hop, "bins":self.bins})
    }
}

fn base_signal(value: &Value, plan: &Value, budget: &mut Budget, cancel: &AtomicBool) -> Result<Signal> {
    let shape = value["shape"].as_array().filter(|shape| shape.len() == 3).ok_or("E_TYPE: fingerprint sound extent")?;
    if size(&shape[1])? > size(&plan["maximumFingerprintChannels"])? || size(&shape[2])? > size(&plan["maximumSamples"])? {
        return Err("E_RESOURCE_EXHAUSTED: music fingerprint input extent".into());
    }
    Signal::read(value, budget, cancel)
}

/// A comparison addresses candidate samples by absolute clock. This is
/// implemented for an in-memory production and for authenticated task audio.
pub(super) trait FingerprintTrace {
    fn sample(&mut self, channel: usize, index: usize) -> Result<f64>;
    fn charge(&mut self, work: u64) -> Result<()>;
    fn reserve(&mut self, bytes: u64) -> Result<()>;
    fn release(&mut self, bytes: u64);
}

#[derive(Clone,Copy,PartialEq,Eq)]
pub(super) struct Replay { numerator: u64, denominator: u64 }
impl Replay {
    const EXACT: Self = Self { numerator:1, denominator:1 };
    fn parse(value:&Value)->Result<Self> {
        let numerator=value["numerator"].as_u64().ok_or("E_TYPE: exact replay ratio numerator")?;
        let denominator=value["denominator"].as_u64().ok_or("E_TYPE: exact replay ratio denominator")?;
        if !(1..=64).contains(&numerator)||!(1..=64).contains(&denominator)||
            numerator>2*denominator||denominator>2*numerator{
            return Err("E_RANGE: bounded calibrated uniform replay ratio".into());
        }
        let (mut a,mut b)=(numerator,denominator);
        while b!=0 { (a,b)=(b,a%b); }
        if a!=1 { return Err("E_TYPE: reduced replay ratio required".into()); }
        Ok(Self{numerator,denominator})
    }
    pub(super) fn coordinate(self, index:usize)->Result<(usize,u64)> {
        let exact=(index as u128)*u128::from(self.numerator);
        let denominator=u128::from(self.denominator);
        Ok((usize::try_from(exact/denominator)?,(exact%denominator)as u64))
    }
    pub(super) fn virtual_samples(self, actual:usize)->Result<usize>{
        let n=(actual-1)as u128*u128::from(self.denominator)/u128::from(self.numerator)+1;
        Ok(usize::try_from(n)?)
    }
}

struct ReplayTrace<'a,T>{source:&'a mut T,replay:Replay}
impl<T:FingerprintTrace> FingerprintTrace for ReplayTrace<'_,T>{
    fn sample(&mut self, channel:usize,index:usize)->Result<f64>{
        if self.replay==Replay::EXACT{return self.source.sample(channel,index);}
        self.source.charge(14)?;
        let(i,residue)=self.replay.coordinate(index)?;
        let a=self.source.sample(channel,i)?;
        if residue==0{return Ok(a);}
        let b=self.source.sample(channel,i.checked_add(1).ok_or("E_LIMIT: interpolated replay sample")?)?;
        let part=residue as f64/self.replay.denominator as f64;
        let value=a*(1.-part)+b*part;
        if !value.is_finite(){return Err("E_NUMERIC: finite interpolated replay sample".into());}
        Ok(value)
    }
    fn charge(&mut self,work:u64)->Result<()>{self.source.charge(work)}
    fn reserve(&mut self,bytes:u64)->Result<()>{self.source.reserve(bytes)}
    fn release(&mut self,bytes:u64){self.source.release(bytes)}
}

fn replay_options(row:&Value)->Result<([Replay;9],usize)>{
    let mut options=[Replay::EXACT;9];
    let mut count=1;
    if let Some(configured)=row.get("calibratedReplayRatios"){
        let rows=configured.as_array().filter(|v|!v.is_empty()&&v.len()<=8)
            .ok_or("E_TYPE: bounded calibrated replay alternatives")?;
        for value in rows {
            let replay=Replay::parse(value)?;
            if options[..count].contains(&replay){return Err("E_TYPE: duplicate replay scope".into());}
            options[count]=replay;
            count+=1;
        }
    }
    Ok((options,count))
}

struct DenseTrace<'a> { signal: &'a Signal, budget: &'a mut Budget, cancel: &'a AtomicBool }
impl FingerprintTrace for DenseTrace<'_> {
    fn sample(&mut self, channel: usize, index: usize) -> Result<f64> { Ok(self.signal.value(channel, index)) }
    fn charge(&mut self, work: u64) -> Result<()> { self.budget.charge(work, self.cancel) }
    fn reserve(&mut self, bytes: u64) -> Result<()> { self.budget.reserve(bytes) }
    fn release(&mut self, bytes: u64) { self.budget.release(bytes); }
}

fn normalized(input: &mut impl FingerprintTrace, channel: usize, offset: usize, geometry: Geometry,
    floor: f64, bins: &mut [f64]) -> Result<bool>
{
    input.charge(u64::try_from(geometry.window)?.checked_add(u64::try_from(geometry.bins)? * 4)
        .ok_or("E_LIMIT: fingerprint frame work")?)?;
    let stride = geometry.window / geometry.bins;
    for (index, bin) in bins.iter_mut().enumerate() {
        let begin = offset + index * stride;
        let mut sum = 0.0;
        for i in begin..begin + stride { sum += input.sample(channel, i)?; }
        *bin = sum / stride as f64;
    }
    let mean: f64 = bins.iter().sum::<f64>() / geometry.bins as f64;
    for bin in bins.iter_mut() { *bin -= mean; }
    let length: f64 = bins.iter().map(|bin| bin * bin).sum::<f64>().sqrt();
    if !length.is_finite() { return Err("E_NUMERIC: finite fingerprint frame".into()); }
    if length <= floor * (geometry.bins as f64).sqrt() { return Ok(false); }
    for bin in bins.iter_mut() { *bin /= length; }
    Ok(true)
}

fn floor(value: &Value) -> Result<f64> {
    let value = number(value)?;
    if value <= 0.0 { return Err("E_TYPE: musical fingerprint needs a calibrated amplitude floor".into()); }
    Ok(value)
}

fn proposed_extent(geometry: Geometry, samples: usize, plan: &Value) -> Result<usize> {
    let frames = geometry.count(samples);
    if frames > size(&plan["maximumFingerprintWindows"])? {
        return Err("E_RESOURCE_EXHAUSTED: musical fingerprint window grant".into());
    }
    Ok(frames)
}

pub(super) fn observe(plan: &Value, inputs: &Value, budget: &mut Budget, cancel: &AtomicBool) -> Result<Value> {
    let before = budget.live_bytes;
    let result = observe_inner(plan, inputs, budget, cancel);
    if result.is_err() { budget.live_bytes = before; }
    result
}

fn observe_inner(plan: &Value, inputs: &Value, budget: &mut Budget, cancel: &AtomicBool) -> Result<Value> {
    let geometry = Geometry::parse(&inputs["geometry"], plan)?;
    if size(&inputs["sampleRate"])? != geometry.rate { return Err("E_INTEGRITY: observed original and fingerprint sample clock differ".into()); }
    let floor = floor(&inputs["amplitudeFloor"])?;
    let signal = base_signal(&inputs["signal"], plan, budget, cancel)?;
    let frames = proposed_extent(geometry, signal.samples, plan)?;
    if frames == 0 { return Err("E_RANGE: original is shorter than one musical fingerprint frame".into()); }
    let scalars = signal.channels.checked_mul(frames).and_then(|n| n.checked_mul(geometry.bins + 3)).ok_or("E_LIMIT: fingerprint output extent")?;
    budget.reserve(amount(scalars, std::mem::size_of::<Value>() * 2 + 8)?)?;
    let buf_size = amount(geometry.bins, 8)?;
    budget.reserve(buf_size)?;
    let mut buffer = vec![0.0; geometry.bins];
    let mut channels = Vec::with_capacity(signal.channels);
    let mut non_silent = 0usize;
    let mut input = DenseTrace { signal: &signal, budget, cancel };
    for channel in 0..signal.channels {
        let mut features = Vec::with_capacity(frames);
        for frame in 0..frames {
            let present = normalized(&mut input, channel, frame * geometry.hop, geometry, floor, &mut buffer)?;
            if present { non_silent += 1; features.push(json!(buffer)); } else { features.push(Value::Null); }
        }
        channels.push(Value::Array(features));
    }
    let mut result = json!({"schema":"asterion.native-sample-fingerprint/1","geometry":geometry.value(),
        "startSample":0,"samples":signal.samples,"amplitudeFloor":floor,"channels":channels,"nonSilentFrames":non_silent,
        "scope":"original-clock-gain-and-polarity-tolerant-sample-shape","perceptualOriginality":"unverified"});
    if inputs["geometry"]["observeHarmonicContour"]==true{
        result["harmonic"]=super::music_harmonic_match::observe(&mut input,signal.channels,frames,geometry,floor)?;
    }
    budget.release(buf_size);
    signal.release(budget);
    Ok(json!({"fingerprint":result}))
}

#[derive(Clone, Copy, Default)]
struct Run { direct: usize, inverted: usize }

fn compare_track(candidate: &mut impl FingerprintTrace, candidate_channel: usize, source: &[Value], frames: usize,
    geometry: Geometry, floor: f64, threshold: f64, salient: usize)
    -> Result<((usize, usize, usize, bool), bool)>
{
    let source_windows = source.len();
    let allocation = amount(source_windows, std::mem::size_of::<Run>())?
        .checked_add(amount(geometry.bins, 8)?).ok_or("E_LIMIT: sample fingerprint comparison scratch")?;
    candidate.reserve(allocation)?;
    let result = (||{
        let mut rolling = vec![Run::default(); source_windows];
        let mut buffer = vec![0.0; geometry.bins];
        let mut best = (0, 0, 0, false);
        let(mut active,mut eligible)=(0usize,false);
        for i in 0..frames {
            let present = normalized(candidate, candidate_channel, i * geometry.hop, geometry, floor, &mut buffer)?;
            candidate.charge(u64::try_from(source_windows)?)?;
            if !present { active=0;rolling.fill(Run::default()); continue; }
            active+=1;eligible|=active>=salient;
            for j in (0..source_windows).rev() {
                let previous = if j > 0 { rolling[j - 1] } else { Run::default() };
                let Some(features) = source[j].as_array() else { rolling[j] = Run::default(); continue; };
                candidate.charge(u64::try_from(geometry.bins)?)?;
                let mut dot = 0.0;
                for (value, feature) in buffer.iter().zip(features) { dot += *value * number(feature)?; }
                let direct = if dot >= threshold { previous.direct + 1 } else { 0 };
                let inverted = if dot <= -threshold { previous.inverted + 1 } else { 0 };
                rolling[j] = Run { direct, inverted };
                let run = direct.max(inverted);
                if run > best.0 { best = (run, i + 1 - run, j + 1 - run, inverted > direct); }
            }
        }
        Ok((best,eligible))
    })();
    candidate.release(allocation);
    result
}

/// Search every integer phase for exact-clock near-reuse. One in every K
/// source frames is an anchor: every qualifying run of K consecutive frames
/// necessarily contains exactly one. This avoids repeating the full
/// candidate×source dynamic program for each possible sub-hop offset.
fn compare_exact_off_grid(candidate: &mut impl FingerprintTrace, channel: usize, source: &[Value],
    samples: usize, geometry:Geometry, floor:f64, threshold:f64, minimum:usize)
    ->Result<((usize,usize,usize,bool),bool)>
{
    let allocation=amount(geometry.bins,16)?.checked_add(amount(geometry.hop,std::mem::size_of::<usize>())?)
        .and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: exact sub-hop matching scratch")?;
    candidate.reserve(allocation)?;
    let result=(||{
        let last=samples.checked_sub(geometry.window).ok_or("E_LIMIT: exact candidate window extent")?;
        let mut frame=vec![0.;geometry.bins];let mut verify=vec![0.;geometry.bins];
        let mut phase_run=vec![0usize;geometry.hop];let mut eligible=false;
        let dot=|bins:&[f64],ref_frame:&[Value],candidate:&mut dyn FingerprintTrace|->Result<f64>{
            candidate.charge(u64::try_from(bins.len())?)?;
            bins.iter().zip(ref_frame).try_fold(0.,|sum,(&x,y)|Ok(sum+x*number(y)?))
        };
        for offset in 1..=last{
            candidate.charge(2)?;
            let phase=offset%geometry.hop;if phase==0{continue;}
            if !normalized(candidate,channel,offset,geometry,floor,&mut frame)?{phase_run[phase]=0;continue;}
            phase_run[phase]+=1;eligible|=phase_run[phase]>=minimum;
            for anchor in (minimum-1..source.len()).step_by(minimum){
                candidate.charge(3)?;
                let Some(reference)=source[anchor].as_array()else{continue;};
                let correlation=dot(&frame,reference,candidate)?;
                if correlation.abs()<threshold{continue;}
                let invert=correlation<0.;
                let mut left=0;
                let mut right=0;
                for step in 1..minimum{
                    let shift=step.checked_mul(geometry.hop).ok_or("E_LIMIT: exact source anchor shift")?;
                    let (Some(at),Some(src))=(offset.checked_sub(shift),anchor.checked_sub(step))else{break;};
                    let Some(reference)=source[src].as_array()else{break;};
                    if !normalized(candidate,channel,at,geometry,floor,&mut verify)?{break;}
                    let value=dot(&verify,reference,candidate)?;
                    if if invert{value> -threshold}else{value<threshold}{break;}
                    left+=1;
                }
                for step in 1..minimum-left{
                    let shift=step.checked_mul(geometry.hop).ok_or("E_LIMIT: exact candidate anchor shift")?;
                    let(Some(at),Some(src))=(offset.checked_add(shift),anchor.checked_add(step))else{break;};
                    if at>last||src>=source.len(){break;}
                    let Some(reference)=source[src].as_array()else{break;};
                    if !normalized(candidate,channel,at,geometry,floor,&mut verify)?{break;}
                    let value=dot(&verify,reference,candidate)?;
                    if if invert{value> -threshold}else{value<threshold}{break;}
                    right+=1;
                }
                if left+right+1>=minimum{return Ok(((minimum,offset-left*geometry.hop,anchor-left,invert),true));}
            }
        }
        Ok(((0,0,0,false),eligible))
    })();
    candidate.release(allocation);
    result
}

pub(super) fn verify(plan: &Value, inputs: &Value, budget: &mut Budget, cancel: &AtomicBool) -> Result<Value> {
    let before = budget.live_bytes;
    let result = verify_inner(plan, inputs, budget, cancel);
    if result.is_err() { budget.live_bytes = before; }
    result
}

fn verify_inner(plan: &Value, inputs: &Value, budget: &mut Budget, cancel: &AtomicBool) -> Result<Value> {
    let candidate = base_signal(&inputs["signal"], plan, budget, cancel)?;
    let result = verify_trace(plan, &inputs["references"], size(&inputs["sampleRate"])?, candidate.channels, candidate.samples,
        &mut DenseTrace { signal: &candidate, budget, cancel });
    candidate.release(budget);
    result
}

pub(super) fn verify_trace(plan: &Value, references: &Value, rate: usize, candidate_channels: usize, candidate_samples: usize,
    candidate: &mut impl FingerprintTrace) -> Result<Value> {
    let evidence = references.as_array().ok_or("E_TYPE: acquired musical fingerprint references")?;
    if evidence.len() > size(&plan["maximumFingerprints"])? { return Err("E_RESOURCE_EXHAUSTED: musical fingerprint count".into()); }
    let maximum_channels = size(&plan["maximumFingerprintChannels"])?;
    if rate == 0 || candidate_samples == 0 || candidate_samples > size(&plan["maximumSamples"])?
        || candidate_channels == 0 || candidate_channels > maximum_channels {
        return Err("E_RESOURCE_EXHAUSTED: actual fingerprint candidate extent".into());
    }
    let mut compared = 0usize;
    let mut unmatched_clock = 0usize;
    let mut unobservable = 0usize;
    let mut transformed_comparisons = 0usize;
    let mut matches = Vec::new();
    let mut harmonic_matches=Vec::new();
    for row in evidence {
        candidate.charge(1)?;
        if row["kind"] != "sample-fingerprint" { return Err("E_TYPE: musical sample fingerprint reference".into()); }
        let trace = &row["fingerprint"];
        if trace["schema"] != "asterion.native-sample-fingerprint/1" || trace["startSample"] != 0 {
            return Err("E_TYPE: actual origin-zero musical sample fingerprints".into());
        }
        let identity = row["id"].as_str().filter(|id| !id.is_empty()).ok_or("E_TYPE: source fingerprint identity")?;
        let calibration = row["calibration"].as_str().filter(|id| !id.is_empty()).ok_or("E_TYPE: actual sample similarity calibration")?;
        let source_root = row["source"].as_str().filter(|id| !id.is_empty()).ok_or("E_TYPE: sample fingerprint original pin")?;
        let geometry = Geometry::parse(&trace["geometry"], plan)?;
        if geometry.rate != rate { unmatched_clock += 1; continue; }
        let bound = proposed_extent(geometry, size(&trace["samples"])?, plan)?;
        let threshold = number(&row["minimumCorrelation"])?;
        let salient = size(&row["minimumConsecutiveWindows"])?;
        if threshold <= 0.0 || threshold > 1.0 || salient < 2 || salient > bound {
            return Err("E_TYPE: actual calibrated near-reuse duration and correlation".into());
        }
        candidate.charge(256)?;
        let (options, count)=replay_options(row)?;
        let floor = floor(&trace["amplitudeFloor"])?;
        let tracks = trace["channels"].as_array().filter(|rows| !rows.is_empty() && rows.len() <= maximum_channels)
            .ok_or("E_TYPE: sample fingerprint channels")?;
        let mut has_salient_source = false;
        for track in tracks {
            let features = track.as_array().filter(|features| features.len() == bound).ok_or("E_TYPE: exact retained original window extent")?;
            candidate.charge(u64::try_from(features.len())?)?;
            let mut active = 0usize;
            for feature in features {
                let Some(vector) = feature.as_array() else {
                    if !feature.is_null() { return Err("E_TYPE: unavailable fingerprint frame".into()); }
                    active = 0; continue;
                };
                if vector.len() != geometry.bins { return Err("E_TYPE: actual fingerprint bin count".into()); }
                candidate.charge(u64::try_from(vector.len())?)?;
                let mut norm = 0.0; let mut mean = 0.0;
                for value in vector { let value = number(value)?; norm += value * value; mean += value; }
                if (norm - 1.0).abs() > 1e-8 || mean.abs() > 1e-8 { return Err("E_INTEGRITY: normalized source fingerprint".into()); }
                active += 1;
                has_salient_source |= active >= salient;
            }
        }
        let mut tested=[0usize;9];
        for (index,replay) in options[..count].iter().enumerate(){
            let samples=replay.virtual_samples(candidate_samples)?;
            tested[index]=proposed_extent(geometry,samples,plan)?;
        }
        if let Some(policy)=row.get("harmonicCalibration"){
            if policy["calibration"].as_str().is_none_or(str::is_empty)||
                trace["harmonic"]["schema"]!="asterion.native-harmonic-fingerprint/1"{
                return Err("E_TYPE: independently calibrated actual harmonic fingerprint".into());
            }
            let harmonic=trace["harmonic"]["channels"].as_array().filter(|a|a.len()==tracks.len())
                .ok_or("E_TYPE: harmonic reference channel correspondence")?;
            for (original_channel,channel) in harmonic.iter().enumerate(){
                let frames=channel.as_array().filter(|a|a.len()==bound).ok_or("E_TYPE: exact harmonic reference extent")?;
                for candidate_channel in 0..candidate_channels{
                    for &replay in &options[..count]{
                        let observations=super::music_harmonic_match::matches(candidate,candidate_channel,candidate_samples,frames,
                            geometry,floor,policy,replay)?;
                        for mut m in observations{
                            let bytes=identity.len().checked_add(source_root.len()).ok_or("E_LIMIT: harmonic provenance text")?;
                            candidate.reserve(amount(bytes,4)?.checked_add(1024).ok_or("E_LIMIT: harmonic observation metadata")?)?;
                            m["fingerprint"]=json!(identity);
                            m["source"]=json!(source_root);
                            m["harmonicCalibration"]=policy["calibration"].clone();
                            m["originalChannel"]=json!(original_channel);
                            m["candidateChannel"]=json!(candidate_channel);
                            m["replayRatio"]=json!({"numerator":replay.numerator,"denominator":replay.denominator});
                            harmonic_matches.push(m);
                        }
                    }
                }
            }
        }
        if !has_salient_source || tested[..count].iter().all(|frames|*frames<salient) { unobservable += 1; continue; }
        let mut eligible_comparison=false;
        for (original_channel, track) in tracks.iter().enumerate() {
            let features = track.as_array().ok_or("E_TYPE: original fingerprint track")?;
            candidate.charge(u64::try_from(features.len())?)?;
            let mut active=0;
            if !features.iter().any(|frame|{
                active=if frame.is_array(){active+1}else{0};
                active>=salient
            }){continue;}
            for candidate_channel in 0..candidate_channels {
                for (&replay,&frames) in options[..count].iter().zip(&tested[..count]){
                if frames<salient{continue;}
                let ((length, generated_start, original_start, inverted),grid_eligible) =
                    compare_track(&mut ReplayTrace{source:candidate,replay}, candidate_channel, features, frames, geometry, floor, threshold,salient)?;
                let (length,first,original_start,inverted,eligible)=if replay==Replay::EXACT&&length<salient&&geometry.hop>1{
                    let ((off_grid,offset,source,invert),off_eligible)=compare_exact_off_grid(candidate,candidate_channel,
                        features,candidate_samples,geometry,floor,threshold,salient)?;
                    (off_grid,offset,source,invert,grid_eligible||off_eligible)
                }else{(length,generated_start*geometry.hop,original_start,inverted,grid_eligible)};
                eligible_comparison|=eligible;
                transformed_comparisons+=usize::from(eligible&&replay!=Replay::EXACT);
                if length >= salient {
                    let metadata_len = identity.len().checked_add(calibration.len()).and_then(|n| n.checked_add(source_root.len()))
                        .ok_or("E_LIMIT: native fingerprint match description")?;
                    candidate.reserve(4096u64.checked_add(amount(metadata_len, 4)?)
                        .ok_or("E_LIMIT: native fingerprint match description")?)?;
                    let original_span=(length-1)*geometry.hop+geometry.window;
                    let (first_candidate,fraction)=replay.coordinate(first)?;
                    let (last_candidate,last_fraction)=replay.coordinate(first+original_span-1)?;
                    matches.push(json!({"fingerprint":identity,"source":source_root,"calibration":calibration,
                        "originalChannel":original_channel,"candidateChannel":candidate_channel,"firstSourceSample":original_start * geometry.hop,
                        "firstCandidateSample":first_candidate,"firstCandidateFractionNumerator":fraction,
                        "consecutiveWindows":length,"sampleSpan":original_span,
                        "candidateReadSpanSamples":last_candidate-first_candidate+1+usize::from(last_fraction!=0),
                        "replayRatio":{"numerator":replay.numerator,"denominator":replay.denominator},
                        "sampleRate":rate,"inverted":inverted,
                        "minimumCorrelation":threshold}));
                }
                }
            }
        }
        compared+=usize::from(eligible_comparison);
        unobservable+=usize::from(!eligible_comparison);
    }
    Ok(json!({"measurement":{"matches":matches,"harmonicReviewCandidates":harmonic_matches,
        "requiresHarmonicReview":!harmonic_matches.is_empty(),"veto":!matches.is_empty(),"compared":compared,
        "differentSampleClock":unmatched_clock,"noObservableSpan":unobservable,"transformedComparisons":transformed_comparisons,
        "scope":"bounded-calibrated-uniform-replay-sample-shape",
        "acceptedPerceptualOriginality":false}}))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn signal(samples: &[f64]) -> Value { json!({"shape":[1,1,samples.len()],"values":samples}) }
    fn fixture() -> (Value, Value, Vec<f64>) {
        let plan = json!({"maximumSamples":128,"maximumFingerprintBins":16,"maximumFingerprintChannels":2,
            "maximumFingerprintWindows":32,"maximumFingerprints":4});
        let original = vec![0.2,-0.2,0.2,-0.2, 0.3,0.3,-0.3,-0.3, -0.5,0.5,0.5,-0.5];
        let observation = json!({"sampleRate":1000,"signal":signal(&original),"amplitudeFloor":0.001,
            "geometry":{"sampleRate":1000,"windowSamples":4,"hopSamples":4,"bins":4}});
        (plan, observation, original)
    }

    #[test]
    fn silent_support_cannot_be_clear_and_non_grid_reuse_crosses_trace_boundaries()->Result<()>{
        let (plan, source, original)=fixture();
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,2_000_000);
        let trace=observe(&plan,&source,&mut budget,&cancel)?["fingerprint"].clone();
        let evidence=json!([{"kind":"sample-fingerprint","fingerprint":trace,"source":"known-fixture-original",
            "id":"fixture","calibration":"independent-threshold-fixture","minimumCorrelation":0.99999,"minimumConsecutiveWindows":3}]);
        let quiet=verify(&plan,&json!({"sampleRate":1000,"signal":signal(&[0.00005;16]),"references":evidence.clone()}),&mut budget,&cancel)?;
        assert_eq!(quiet["measurement"]["compared"],0);
        assert_eq!(quiet["measurement"]["noObservableSpan"],1);
        struct SplitTrace<'a>{left:&'a[f64],right:&'a[f64],budget:&'a mut Budget,cancel:&'a AtomicBool}
        impl FingerprintTrace for SplitTrace<'_>{
            fn sample(&mut self,channel:usize,index:usize)->Result<f64>{
                if channel!=0{return Err("E_TYPE: mono fixture".into());}
                if index<self.left.len(){Ok(self.left[index])}else{Ok(self.right[index-self.left.len()])}
            }
            fn charge(&mut self,n:u64)->Result<()>{self.budget.charge(n,self.cancel)}
            fn reserve(&mut self,n:u64)->Result<()>{self.budget.reserve(n)}
            fn release(&mut self,n:u64){self.budget.release(n);}
        }
        let mut generated=vec![0.067;3];
        generated.extend(original);
        generated.push(0.13);
        let (left,right)=generated.split_at(8);
        let report=verify_trace(&plan,&evidence,1000,1,generated.len(),
            &mut SplitTrace{left,right,budget:&mut budget,cancel:&cancel})?;
        assert_eq!(report["measurement"]["veto"],true);
        assert_eq!(report["measurement"]["matches"][0]["firstCandidateSample"],3);
        assert_eq!(report["measurement"]["matches"][0]["sampleSpan"],12);
        Ok(())
    }

    #[test]
    fn identifiable_reuse_is_detected_on_the_actual_shifted_rescaled_pcm() -> Result<()> {
        let (plan, source, original) = fixture();
        let cancel = AtomicBool::new(false);
        let mut budget = Budget::new(1 << 20, 1_000_000);
        let trace = observe(&plan, &source, &mut budget, &cancel)?["fingerprint"].clone();
        let mut generated = vec![0.0; 4];
        generated.extend(original.iter().map(|sample: &f64| -0.73 * *sample + 0.05));
        let evidence = json!({"kind":"sample-fingerprint","fingerprint":trace,"source":"known-fixture-original",
            "id":"fixture","calibration":"independent-threshold-fixture","minimumCorrelation":0.995,"minimumConsecutiveWindows":3});
        let query = |rate, signal_values: &[f64]| json!({"sampleRate":rate,"signal":signal(signal_values),"references":[evidence]});
        let result = verify(&plan, &query(1000, &generated), &mut budget, &cancel)?;
        assert_eq!(result["measurement"]["veto"], true);
        assert_eq!(result["measurement"]["matches"][0]["firstCandidateSample"], 4);
        assert_eq!(result["measurement"]["matches"][0]["sampleSpan"], 12);
        assert_eq!(result["measurement"]["matches"][0]["inverted"], true);

        generated[8..12].copy_from_slice(&[-0.1,0.1,-0.1,0.1]);
        let different = verify(&plan, &query(1000, &generated), &mut budget, &cancel)?;
        assert_eq!(different["measurement"]["veto"], false);
        assert_eq!(different["measurement"]["compared"], 1);
        let incompatible = verify(&plan, &query(2000, &generated), &mut budget, &cancel)?;
        assert_eq!(incompatible["measurement"]["differentSampleClock"], 1);
        assert_eq!(incompatible["measurement"]["compared"], 0);
        assert_eq!(incompatible["measurement"]["acceptedPerceptualOriginality"], false);
        Ok(())
    }

    #[test]
    fn calibrated_uniform_replay_reuses_the_same_rolling_witness() -> Result<()> {
        let (plan, source, original)=fixture();
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1_000_000);
        let trace=observe(&plan,&source,&mut budget,&cancel)?["fingerprint"].clone();
        let mut slowed=Vec::new();
        for pair in original.windows(2){slowed.push(pair[0]);slowed.push((pair[0]+pair[1])*0.5);}
        slowed.push(*original.last().unwrap());
        let reference=json!({"kind":"sample-fingerprint","fingerprint":trace,"source":"known-fixture-original",
            "id":"fixture","calibration":"independent-threshold-fixture","minimumCorrelation":0.995,
            "minimumConsecutiveWindows":3,"calibratedReplayRatios":[{"numerator":2,"denominator":1}]});
        let result=verify(&plan,&json!({"sampleRate":1000,"signal":signal(&slowed),"references":[reference]}),&mut budget,&cancel)?;
        let measurement=&result["measurement"];
        assert_eq!(measurement["transformedComparisons"],1);
        assert!(measurement["matches"].as_array().unwrap().iter().any(|m|
            m["replayRatio"]["numerator"]==2&&m["candidateReadSpanSamples"]==23&&m["sampleSpan"]==12));
        assert_eq!(measurement["acceptedPerceptualOriginality"],false);
        Ok(())
    }

    #[test]
    fn transposed_and_retimed_changing_phrase_is_a_review_candidate_not_a_sample_veto() -> Result<()> {
        let frame=2048;
        let rate=8192;
        let source=[57,60,64,62,69,67];
        let wave=|transpose:i32,repeats:usize|source.iter().flat_map(|note|{
            let hz=440.*libm::exp2(f64::from(note+transpose-69)/12.);
            (0..frame*repeats).map(move|i|0.2*libm::sin(std::f64::consts::TAU*hz*i as f64/rate as f64))
        }).collect::<Vec<_>>();
        let plan=json!({"maximumSamples":32768,"maximumFingerprintBins":16,"maximumFingerprintChannels":1,
            "maximumFingerprintWindows":32,"maximumFingerprints":2});
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<24,100_000_000);
        let original=wave(0,1);
        let candidate=wave(3,2);
        let trace=observe(&plan,&json!({"sampleRate":rate,"signal":signal(&original),"amplitudeFloor":1e-10,
            "geometry":{"sampleRate":rate,"windowSamples":frame,"hopSamples":frame,"bins":16,"observeHarmonicContour":true}}),
            &mut budget,&cancel)?["fingerprint"].clone();
        let reference=json!({"kind":"sample-fingerprint","fingerprint":trace,"source":"analytic-original",
            "id":"pinned-original","calibration":"analytic-waveform","minimumCorrelation":1.0,"minimumConsecutiveWindows":6,
            "calibratedReplayRatios":[{"numerator":2,"denominator":1}],
            "harmonicCalibration":{"calibration":"independent-phrase-fixture","minimumSimilarity":0.97,"minimumWindows":6,
                "minimumTransitions":4,"pitchClassShifts":[3]}});
        let result=verify(&plan,&json!({"sampleRate":rate,"signal":signal(&candidate),"references":[reference]}),&mut budget,&cancel)?;
        let measurement=&result["measurement"];
        assert_eq!(measurement["veto"],false);
        assert_eq!(measurement["requiresHarmonicReview"],true);
        assert!(measurement["harmonicReviewCandidates"].as_array().unwrap().iter().any(|m|m["pitchClassShift"]==3&&
            m["replayRatio"]["numerator"]==2&&m["changingNotes"]==5));
        Ok(())
    }

    #[test]
    fn failed_observation_releases_live_scratch_without_erasing_spent_work() -> Result<()> {
        let (plan, source, _) = fixture();
        let cancel = AtomicBool::new(false);
        let mut budget = Budget::new(1 << 20, 16);
        budget.reserve(64)?;
        assert!(observe(&plan, &source, &mut budget, &cancel).is_err());
        assert_eq!(budget.live_bytes, 64);
        assert!(budget.peak_bytes > budget.live_bytes);
        assert!(budget.work > 0);
        Ok(())
    }
}
