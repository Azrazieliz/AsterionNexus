//! Matched E05 continuation from a previous bar of the same section.
//! Both arms use the same signed text, score, Gaussian state, prefix,
//! K05 and decode. Section reprises keep the existing one-arm path. The second arm alone also sees the
//! previous bar in the source encoder. Only decoded, aligned PCM decides;
//! no raw reference samples are inserted into the delivered signal.
use super::*;

const POLICY: &str = "asterion.sound-bar-memory/1";

pub(super) struct Reference {
    codes: Vec<i32>,
    start: u64,
    digest: String,
}

fn alignment(q: &Value, layout: &Layout) -> Result<(u64, usize)> {
    let a = &q["pulse"];
    let stream = &q["stream"];
    let bar = a["bar"].as_u64().ok_or("E_CLOCK: absolute bar ordinal")?;
    let bpm = a["bpm"].as_u64().ok_or("E_CLOCK: tempo")?;
    let beats = a["beats"].as_u64().ok_or("E_CLOCK: meter")?;
    let bars = a["bars"].as_u64().ok_or("E_CLOCK: section length")?;
    let position = stream["position"].as_u64().ok_or("E_CLOCK: current frame")?;
    let n = dimension(&stream["remaining"])?;
    if a["policy"] != POLICY || stream["policy"] != controls::POLICY ||
        !(30..=300).contains(&bpm) || !(1..=16).contains(&beats) || bars < 2 ||
        !(8000..=192000).contains(&layout.rate) || q.get("motif").is_some() ||
        bar % bars == 0 || q.get("prefix").is_none() {
        return Err("E_CLOCK: bar memory requires a prior bar within this section".into());
    }
    // Round absolute ticks independently, exactly as in controls::ends.
    let at = |i: u64|->Result<u64>{Ok(i.checked_mul(beats*60*u64::from(layout.rate))
        .and_then(|v|v.checked_add(bpm/2)).ok_or("E_LIMIT: bar clock")?/bpm)};
    let here = at(bar)?;
    let offset = position.checked_sub(here).ok_or("E_CLOCK: early bar memory")?;
    let previous = at(bar - 1)?;
    let next=at(bar.checked_add(1).ok_or("E_LIMIT: bar clock")?)?;
    let aligned=(next-here).min(here-previous);
    let radius = (layout.prefix / 4).min((layout.frames - layout.prefix - 2) / 2);
    if n > layout.frames - layout.prefix - radius || n < (layout.rate as usize).div_ceil(25).max(8) ||
        offset > aligned ||
        n as u64 > aligned - offset ||
        a["start"] != previous + offset {
        return Err("E_CLOCK: shifted, truncated or crossing Sound reference".into());
    }
    Ok((previous + offset, n))
}

fn code(x: &Value) -> Result<i32> {
    Ok(x.as_i64().filter(|v| (-8388608..8388608).contains(v))
       .ok_or("E_RANGE: signed bar PCM")? as i32)
}

fn audio(values: &Value, extent: usize, b: &mut Budget<'_>) -> Result<(Vec<i32>, String)> {
    let row = values.as_array().and_then(|v| v.get(..extent)).ok_or("E_SHAPE: incomplete bar clock")?;
    let mut samples = Vec::new();
    samples.try_reserve_exact(extent)?;
    let mut digest = Sha256::new();
    for chunk in row.chunks(2048) {
        b.charge(chunk.len() as u64 * 32, 0)?;
        for v in chunk {
            let x = code(v)?;
            controls::append(&mut digest, x);
            samples.push(x);
        }
    }
    Ok((samples, format!("{:x}", digest.finalize())))
}

impl Reference {
    fn open(q: &Value, start: u64, extent: usize, b: &mut Budget<'_>) -> Result<Self> {
        let row = &q["pulse"];
        if row["pcm24"].as_array().is_none_or(|v| v.len() != extent) {
            return Err("E_SHAPE: bar memory needs the exact reference".into());
        }
        let (codes, digest) = audio(&row["pcm24"], extent, b)?;
        if row["sha256"] != digest {
            return Err("E_INTEGRITY: previous bar bytes changed".into());
        }
        Ok(Self { codes, start, digest })
    }

    pub(super) fn condition(&self, source: &mut [f32], prior: &[Vec<f64>], layout: &Layout, b: &mut Budget<'_>) -> Result<()> {
        let n = self.codes.len() / layout.channels;
        let width = n.min(layout.prefix);
        let fade = (layout.rate as usize / 250).max(1).min(n / 2);
        // Keep relative accents rather than copying the old bar's level.
        // Match recent energy with one gain for all channels.
        b.charge(self.codes.len() as u64 * 48, 0)?;
        let mut current = 0.;
        let mut previous = 0.;
        for ch in 0..layout.channels {
            for i in 0..width {
                current += prior[ch][layout.prefix - width + i].powi(2);
                previous += (self.codes[i * layout.channels + ch] as f64 / 8388608.).powi(2);
            }
        }
        let gain = (0.45 * libm::sqrt((current + 1e-6) / (previous + 1e-6))).min(0.65);
        for (i, frame) in self.codes.chunks_exact(layout.channels).enumerate() {
            if i % 1024 == 0 { b.check()?; }
            let t = i.min(n - i - 1).min(fade) as f64 / fade as f64;
            let weight = t * t * (3. - 2. * t);
            for (ch, &x) in frame.iter().enumerate() {
                let v = &mut source[ch * layout.frames + layout.prefix + i];
                *v = ((*v as f64 + weight * gain * x as f64 / 8388608.) / (1. + weight * gain)) as f32;
            }
        }
        Ok(())
    }
}

struct Shape {
    levels: Vec<f64>,
    colour: Vec<f64>,
    correlation: [f64; 12],
    full_scale: usize,
    energy: f64,
}

impl Shape {
    fn read(data: &[i32], rate: usize, channels: usize, b: &mut Budget<'_>) -> Result<Self> {
        let step = (rate / 200).max(1);
        let hop = step.checked_mul(channels).ok_or("E_LIMIT: pulse hop")?;
        let mut result = Self {
            levels: Vec::new(), colour: Vec::new(), correlation: [0.; 12], full_scale: 0, energy: 0.,
        };
        let hops = data.len().div_ceil(hop);
        result.levels.try_reserve_exact(hops)?;
        result.colour.try_reserve_exact(hops)?;
        // Compare accent movement, not an absolute gain. Sum channel
        // energies instead of folding a wide or anti-phase mix to silence.
        for (k, part) in data.chunks(hop).enumerate() {
            b.charge(part.len() as u64 * 48 + 128, 0)?;
            let mut power = 0.;
            let mut change = 0.;
            for (j, &v) in part.iter().enumerate() {
                let index = k * hop + j;
                if v == 8388607 || v == -8388608 { result.full_scale += 1; }
                let x = v as f64 / 8388608.;
                power += x * x;
                if index >= channels {
                    change += (x - data[index - channels] as f64 / 8388608.).powi(2);
                }
            }
            result.energy += power;
            let floor = part.len() as f64 * 1e-10;
            result.levels.push(0.5 * libm::log((power + floor) / part.len() as f64));
            result.colour.push(0.5 * libm::log((change + floor) / (power + floor)));
        }
        // Normalized lag response across octaves, not a pitch claim.
        for (bin, hz) in [65, 82, 104, 131, 165, 208, 262, 330, 415, 523, 659, 831].into_iter().enumerate() {
            let lag = ((rate + hz / 2) / hz).max(1) * channels;
            if lag >= data.len() { continue; }
            let mut cross = 0.;
            let mut norm = 0.;
            for (j, block) in data[lag..].chunks(2048).enumerate() {
                b.charge(block.len() as u64 * 12, 0)?;
                for (i, &v) in block.iter().enumerate() {
                    let x = v as f64;
                    let z = data[j * 2048 + i] as f64;
                    cross += x * z;
                    norm += x * x + z * z;
                }
            }
            result.correlation[bin] = 2. * cross / norm.max(1.);
        }
        Ok(result)
    }

    fn distance(&self, reference: &Self) -> [f64; 3] {
        let mut pulse = 0.;
        let mut colour = 0.;
        for i in 0..self.levels.len() {
            if i > 0 {
                let change = |s: &Self| (s.levels[i] - s.levels[i - 1]).clamp(-2., 2.);
                pulse += (change(self) - change(reference)).abs();
            }
            colour += (self.colour[i] - reference.colour[i]).abs();
        }
        let lag = self.correlation.iter().zip(reference.correlation).map(|(x, z)| (*x - z).abs()).sum::<f64>();
        let n = self.levels.len() as f64;
        [pulse / (n - 1.).max(1.), colour / n, lag / 12.]
    }
}

fn seam(data: &[i32], q: &Value, layout: &Layout) -> Result<f64> {
    let mut peak = 0f64;
    for ch in 0..layout.channels {
        let i = (ch + 1) * layout.prefix;
        let a = code(&q["prefix"][i - 2])?;
        let z = code(&q["prefix"][i - 1])?;
        let slope = data[ch] - z;
        peak = peak.max((slope.abs() + (slope - (z - a)).abs()) as f64 / 8388608.);
    }
    Ok(peak)
}

fn matched(result: &Value, extent: usize, b: &mut Budget<'_>) -> Result<Vec<i32>> {
    let (data, hash) = audio(&result["pcm24"], extent, b)?;
    if result["delivery"]["sha256"] != hash {
        return Err("E_INTEGRITY: Sound comparison differs from delivered samples".into());
    }
    Ok(data)
}

fn non_regressive(base:[f64;3],candidate:[f64;3],join:f64,next_join:f64,clipped:usize,next_clipped:usize)->bool{
    candidate.iter().zip(base).all(|(&x,y)|x<=y+1e-6)&&next_join<=join+1e-6&&next_clipped<=clipped
}
pub(super) fn render(
    session: &NativeSession, q: &Value, layout: &Layout, b: &mut Budget<'_>, cancel: Arc<AtomicBool>,
) -> Result<Value> {
    let (start, n) = alignment(q, layout)?;
    let extent = layout.channels.checked_mul(n).ok_or("E_LIMIT: pulse comparison")?;
    let held = (layout.frames as u64).checked_mul(layout.channels as u64)
        .and_then(|v| v.checked_mul(256)).and_then(|v| v.checked_add(65536))
        .ok_or("E_LIMIT: live matched Sound outputs")?;
    let _hold = session.reserve_external(held)?;
    let reference = Reference::open(q, start, extent, b)?;
    let base = session.sound_window(q, layout, None, b, cancel.clone())?;
    b.branch()?;
    let guided = session.sound_window(q, layout, Some(&reference), b, cancel.clone())?;
    let a = matched(&base, extent, b)?;
    let z = matched(&guided, extent, b)?;
    let observe = |pcm: &[i32], b: &mut Budget<'_>| Shape::read(pcm, layout.rate as usize, layout.channels, b);
    let goal = observe(&reference.codes, b)?;
    let first = observe(&a, b)?;
    let second = observe(&z, b)?;
    let x = first.distance(&goal);
    let y = second.distance(&goal);
    let left = seam(&a, q, layout)?;
    let right = seam(&z, q, layout)?;
    let active = |s: &Shape| s.energy > extent as f64 * 1e-9;
    let distinct = z != a && z != reference.codes;
    // Existing independently measured alignment, continuity and clipping
    // criteria remain the first decision. A learned form prior can resolve
    // only a physically non-regressive near tie, never override poor audio.
    let mut admissible=active(&goal)&&active(&first)&&active(&second)&&distinct&&
        non_regressive(x,y,left,right,first.full_scale,second.full_scale);
    let hierarchy_operation=format!("owned/{}/acoustic-form-hierarchy-likelihood",layout.label);
    let hierarchical=session.source.reader.manifest().manifest.exports.contains_key(&hierarchy_operation);
    let operation=if hierarchical{hierarchy_operation}else{format!("owned/{}/acoustic-form-likelihood",layout.label)};
    let mut expressive=None;
    if hierarchical&&admissible{
        // Within the same section, learn whether an aligned repeat preserves
        // broad accent contour as well as local pulse. This is measured on
        // actual rendered candidates and prior bar, not an artistic verdict.
        let observe=|candidate:&Shape,b:&mut Budget<'_>|->Result<f64>{
            let work=std::cell::Cell::new(0u64);let remaining=b.limits.work.saturating_sub(b.work);
            let result=crate::owned_sound_corpus::acoustic_contour_distance(&goal.levels,&candidate.levels,&|w|{
                b.check()?;let next=work.get().checked_add(w).ok_or("E_LIMIT: acoustic contour work")?;
                if next>remaining{return Err("E_RESOURCE_EXHAUSTED: expressive Sound contour".into());}work.set(next);Ok(())
            })?;
            b.charge(work.get(),0)?;Ok(result)
        };
        let baseline=observe(&first,b)?;let guided=observe(&second,b)?;
        admissible=guided<=baseline+1e-6;
        expressive=Some(json!({"policy":"asterion.acoustic-contour/1","baseline":baseline,"guided":guided,"nonRegressive":admissible,"claimsIndependentAcceptance":false}));
    }
    let mut selected=admissible&&y[0]+1e-6<x[0];
    let mut planned=None;
    // Already rendered candidates: use the same acquired prospective
    // target and actual delivered acoustic measurements to settle a
    // non-regressive near tie without another graph pass.
    let forecast_a=&base["acousticForecast"];let forecast_z=&guided["acousticForecast"];
    if admissible&&forecast_a["policy"]==crate::owned_sound_corpus::future_plan::POLICY&&
        forecast_a["policy"]==forecast_z["policy"]&&forecast_a["prefixDigest"]==forecast_z["prefixDigest"]&&forecast_a["category"]==forecast_z["category"]{
        if let (Some(x),Some(y))=(forecast_a["actualReadback"]["axisDistance"].as_u64(),forecast_z["actualReadback"]["axisDistance"].as_u64()){
            if !selected&&y<x{selected=true;}
            planned=Some(json!({"policy":forecast_a["policy"],"baselineDistance":x,"guidedDistance":y,
                "sameProspectiveCategory":true,"claimsIndependentAcceptance":false}));
        }
    }
    let mut learned=None;
    if admissible&&!selected&&layout.channels==2&&session.source.reader.manifest().manifest.exports.contains_key(&operation){
        let limits=b.limits.clone();
        // Keep ordinary rendering viable on actual hardware. Optional
        // tie-break uses only a portion of the remaining operation grant;
        // every attempted inference is still charged by its real ledger.
        b.limits.work=b.work+limits.work.saturating_sub(b.work)/3;
        b.limits.read_bytes=b.read_bytes+limits.read_bytes.saturating_sub(b.read_bytes)/3;
        b.limits.output_bytes=b.output_bytes+limits.output_bytes.saturating_sub(b.output_bytes)/3;
        let result=(||->Result<(f64,f64)>{
            let context=session.acoustic_form_context(q,layout,b,cancel.clone())?;
            let baseline=session.acoustically_score_form(context.clone(),layout,&a,hierarchical,&q["specialistRoute"],b,cancel.clone())?;
            let guided=session.acoustically_score_form(context,layout,&z,hierarchical,&q["specialistRoute"],b,cancel.clone())?;
            Ok((baseline,guided))
        })();
        b.limits=limits;
        match result{
            Ok((baseline,guided))=>{
                selected=guided+1e-6<baseline;
                learned=Some(json!({"policy":if hierarchical{"asterion.observed-sound-form/2"}else{"asterion.observed-sound-form/1"},"baselineNll":baseline,"guidedNll":guided,"selected":selected,"claimsIndependentAcceptance":false}));
            },
            Err(error) if error.to_string().contains("E_RESOURCE_EXHAUSTED")||error.to_string().contains("E_BUDGET")=>{
                learned=Some(json!({"policy":if hierarchical{"asterion.observed-sound-form/2"}else{"asterion.observed-sound-form/1"},"state":"insufficient-operation-resources","selected":false,"claimsIndependentAcceptance":false}));
            },
            Err(error)=>return Err(error),
        }
    }
    let mut decision = json!({
        "policy":POLICY, "start":reference.start, "frames":n, "reference":reference.digest,
        "baseline":base["delivery"]["sha256"], "guided":guided["delivery"]["sha256"],
        "offsets":["accent","colour","lag"], "baselineErrors":x, "guidedErrors":y,
        "baselineJoin":left, "guidedJoin":right, "selected":selected,
        "baselineFullScale":first.full_scale, "guidedFullScale":second.full_scale,
        "independentQualification":false
    });
    if let Some(value)=learned{decision["learnedForm"]=value;}
    if let Some(value)=planned{decision["prospectivePlanReadback"]=value;}
    if let Some(value)=expressive{decision["hierarchicalContour"]=value;}
    b.output(&decision)?;
    let mut result = if selected { guided } else { base };
    result["pulse"] = decision;
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn layout() -> Layout {
        Layout { label:String::new(), frames:2048, prefix:512, rate:16_000, channels:2,
            latent_channels:2,latent_frames:256,context:100,width:8,score:128,form:96 }
    }
    #[test]
    fn learned_form_can_only_resolve_an_independently_non_regressive_tie(){
        assert!(non_regressive([1.,2.,3.],[1.,2.,2.8],0.1,0.1,0,0));
        assert!(!non_regressive([1.,2.,3.],[0.8,2.1,2.8],0.1,0.1,0,0));
        assert!(!non_regressive([1.,2.,3.],[1.,2.,2.8],0.1,0.2,0,0));
        assert!(!non_regressive([1.,2.,3.],[1.,2.,2.8],0.1,0.1,0,1));
    }
    #[test]
    fn memory_must_stay_on_the_absolute_bar_grid_and_out_of_reprises() {
        let l=layout();
        let mut q=json!({"stream":{"policy":controls::POLICY,"position":14015,"remaining":1408},
            "pulse":{"policy":POLICY,"bar":2,"beats":1,"bars":4,"bpm":137,"start":7007},"prefix":[]});
        assert_eq!(alignment(&q,&l).unwrap(),(7007,1408));
        q["pulse"]["start"]=json!(7008);
        assert!(alignment(&q,&l).is_err());
        q["pulse"]["start"]=json!(7007);
        q["pulse"]["bars"]=json!(2);
        assert!(alignment(&q,&l).is_err());
        q["pulse"]["bars"]=json!(4);
        q["motif"]=json!([]);
        assert!(alignment(&q,&l).is_err());
    }
    #[test]
    fn accent_motion_survives_wide_stereo_and_changed_level() {
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let shape=|at:usize,gain:i32,b:&mut Budget<'_>|{
            let mut pcm=Vec::new();
            for frame in 0..1280{
                let x=if (at..at+240).contains(&frame){gain}else{gain/4};
                pcm.extend([x,-x]);
            }
            Shape::read(&pcm,16000,2,b).unwrap()
        };
        let goal=shape(160,1_000_000,&mut b);
        let timed=shape(160,500_000,&mut b);
        let moved=shape(640,1_000_000,&mut b);
        assert!(goal.energy>0.&&timed.distance(&goal)[0]+0.01<moved.distance(&goal)[0]);
    }
}
