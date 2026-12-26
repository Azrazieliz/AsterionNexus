//! Shared E05 lowering. Studio and evaluator use the same timeline,
//! deterministic alternative policy, noise schedule and PCM byte projection.
//! A take/journal identity is NOT a seed: it also contains producer identity
//! and learned choices and would confound a crossed comparison.
use super::*;

pub(crate) const POLICY:&str="asterion.sound-arranged-pcm/1";

pub(crate) fn ends(bpm:usize,beats:usize,bars:usize,count:usize,rate:u32)->Result<Vec<usize>>{
    if !(30..=300).contains(&bpm)||!(1..=16).contains(&beats)||bars==0||count==0||rate==0{
        return Err("E_TYPE: arrangement clock and section count".into())
    }
    let frame=|i:usize|->Result<usize>{
        let ticks=(i as u64).checked_mul(bars as u64).and_then(|n|n.checked_mul(beats as u64))
            .and_then(|n|n.checked_mul(60*u64::from(rate))).and_then(|n|n.checked_add(bpm as u64/2))
            .ok_or("E_LIMIT: arrangement sample clock")?/bpm as u64;
        Ok(usize::try_from(ticks)?)
    };
    if frame(count)?>u32::MAX as usize{return Err("E_LIMIT: WAV sample clock".into())}
    let mut result=Vec::new();result.try_reserve_exact(count)?;
    for i in 1..=count{result.push(frame(i)?);}
    Ok(result)
}
pub(crate) fn header(frames:usize,rate:u32,channels:usize)->Result<Vec<u8>>{
    let stride=u16::try_from(channels.checked_mul(3).ok_or("E_LIMIT: PCM stride")?)?;
    let data=u32::try_from(frames.checked_mul(usize::from(stride)).ok_or("E_LIMIT: WAV samples")?)?;
    if data==0||rate==0{return Err("E_SHAPE: empty WAV clock".into())}
    let mut out=b"RIFF".to_vec();
    out.extend(data.checked_add(36).ok_or("E_LIMIT: WAV extent")?.to_le_bytes());
    out.extend(b"WAVEfmt ");out.extend(16u32.to_le_bytes());out.extend(1u16.to_le_bytes());out.extend(u16::try_from(channels)?.to_le_bytes());
    out.extend(rate.to_le_bytes());out.extend(rate.checked_mul(u32::from(stride)).ok_or("E_LIMIT: WAV byte rate")?.to_le_bytes());
    out.extend(stride.to_le_bytes());out.extend(24u16.to_le_bytes());out.extend(b"data");out.extend(data.to_le_bytes());
    Ok(out)
}
/// Absolute sample-clock timeline for effects, recorded ambience and other
/// timed sound. Cumulative rounding avoids a fractional-frame drift.
pub(crate) fn duration_ends(micros:u64,count:usize,rate:u32)->Result<Vec<usize>>{
    if micros==0||count==0||rate==0{return Err("E_TYPE: duration and section count".into())}
    let frame=|i:usize|->Result<usize>{
        Ok(usize::try_from(micros.checked_mul(i as u64).and_then(|n|n.checked_mul(u64::from(rate)))
            .and_then(|n|n.checked_add(500_000)).ok_or("E_LIMIT: duration sample clock")?/1_000_000)?)
    };
    let last=frame(count)?;
    if last>u32::MAX as usize||last<count{return Err("E_LIMIT: WAV sample clock".into())}
    let mut previous=0usize;let mut result=Vec::new();result.try_reserve_exact(count)?;
    for i in 1..=count{
        let now=frame(i)?;
        if now<=previous{return Err("E_CLOCK: empty timed section".into())}
        previous=now;result.push(now);
    }
    Ok(result)
}
pub(super) fn grid(q:&Value,layout:&Layout,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    b.charge(16384,0)?;
    let count=dimension(&q["sections"])?;
    let held=(count as u64).checked_mul(64).ok_or("E_LIMIT: Sound clock allocation")?;
    if held>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: Sound section clock".into())}
    b.charge(held,0)?;
    let ends=if let Some(value)=q.get("durationUsPerSection"){
        if ["bpm","beats","bars"].iter().any(|key|q.get(*key).is_some()){
            return Err("E_TYPE: choose either elapsed time or musical clock".into())
        }
        duration_ends(value.as_u64().ok_or("E_TYPE: elapsed section microseconds")?,count,layout.rate)?
    }else{ends(dimension(&q["bpm"])?,dimension(&q["beats"])?,dimension(&q["bars"])?,count,layout.rate)?};
    let header=header(*ends.last().ok_or("E_TYPE: missing section")?,layout.rate,layout.channels)?;
    let result=json!({"revision":revision,"policy":POLICY,"ends":ends,"header":header});
    b.output(&result)?;
    Ok(result)
}
pub(super) fn seed(q:&Value)->Result<Vec<u8>>{
    if let Some(stream)=q.get("stream"){
        if q.get("seed").is_some()||stream["policy"]!=POLICY{return Err("E_TYPE: ambiguous Sound stream seed".into())}
        let mut digest=Sha256::new();
        digest.update(POLICY.as_bytes());
        digest.update(super::super::canvas::bytes(operative::field(stream,"root")?,32)?);
        digest.update(stream["position"].as_u64().ok_or("E_CLOCK: retained Sound position")?.to_be_bytes());
        Ok(digest.finalize().to_vec())
    }else{
        super::super::canvas::bytes(operative::field(q,"seed")?,32)
    }
}
pub(crate) fn append(digest:&mut Sha256,code:i32){digest.update(&code.to_le_bytes()[..3]);}
pub(super) fn receipt(q:&Value,result:&mut Value,channels:usize,b:&mut Budget<'_>)->Result<()>{
    if let Some(stream)=q.get("stream"){
        let frames=dimension(&stream["remaining"])?.min(dimension(&result["frames"])?);
        let count=frames.checked_mul(channels).ok_or("E_LIMIT: delivered PCM codes")?;
        b.charge(count as u64*24,0)?;
        let codes=result["pcm24"].as_array().and_then(|v|v.get(..count)).ok_or("E_INTEGRITY: Sound output count")?;
        let mut digest=Sha256::new();
        for code in codes{
            let value=code.as_i64().filter(|v|(-8388608..8388608).contains(v)).ok_or("E_RANGE: signed PCM24")? as i32;
            append(&mut digest,value);
        }
        result["delivery"]=json!({"policy":POLICY,"frames":frames,"sha256":format!("{:x}",digest.finalize())});
    }
    Ok(())
}
pub(super) fn choose(session:&NativeSession,q:&Value,layout:&Layout,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
    let previous=q["previous"].as_array().ok_or("E_TYPE: previous Sound sections")?;
    let options=q["options"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: Sound alternatives")?;
    let phrase=|v:&Value|->Result<String>{
        let s=v.as_str().filter(|s|!s.trim().is_empty()&&s.len()<=layout.score-2&&s.len()<layout.form)
            .ok_or("E_CAPACITY: complete Sound phrase")?;
        Ok(s.to_owned())
    };
    let extent=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?;
    let cap=b.limits.memory_bytes.checked_sub(extent.saturating_mul(4)).filter(|n|*n>0)
        .ok_or("E_RESOURCE_EXHAUSTED: Sound section context")?;
    b.charge(extent.saturating_mul(4),0)?;
    b.with_memory_cap(cap,|b|{
        let rows=previous.iter().map(phrase).collect::<Result<Vec<_>>>()?;
        let mut retained=phrase(&options[0])?;
        let (mut best_form,mut best_score)=(f64::INFINITY,f64::INFINITY);
        let mut evidence=Vec::new();
        if options.len()>1{
            for item in options{
                let option=phrase(item)?;
                let mut first=rows.len();let mut count=option.len();
                while first>0&&count+1+rows[first-1].len()<layout.form{
                    first-=1;count+=1+rows[first].len();
                }
                let mut context=rows[first..].to_vec();context.push(option.clone());
                let mut result=session.sound_sequence(&json!({"expected":q["expected"],"mode":"arrange",
                    "instruction":q["instruction"],"form":context.join("\n"),"score":option,"specialistRoute":q["specialistRoute"]}),b,cancel.clone())?;
                let loss=|name:&str|result[name].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: arrangement likelihood");
                let (a,z)=(loss("formNll")?,loss("scoreNll")?);
                if a<=best_form&&z<=best_score&&(a<best_form||z<best_score){
                    best_form=a;best_score=z;retained=option.clone();
                }
                result["proposal"]=json!(option);evidence.push(result);
            }
        }
        let result=json!({"revision":q["expected"],"policy":POLICY,"selected":retained,"comparisons":evidence});
        b.output(&result)?;
        Ok(result)
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn production_clock_is_not_limited_to_experiment_section_or_bar_count(){
        let timed=duration_ends(100_000,300,16_000).unwrap();
        assert_eq!(timed.len(),300);assert_eq!(timed[299],480_000);
        assert_eq!(ends(300,1,240,1,16_000).unwrap(),vec![768_000]);
        assert!(ends(30,16,usize::MAX,usize::MAX,192_000).is_err());
    }
    #[test]fn noise_is_matched_across_producer_and_form_changes_but_not_positions(){
        let mut a=json!({"expected":"one","score":"A","stream":{"policy":POLICY,"root":"0".repeat(64),"position":64}});
        let seed0=seed(&a).unwrap();
        a["expected"]=json!("two");a["score"]=json!("B");
        assert_eq!(seed0,seed(&a).unwrap());
        a["stream"]["position"]=json!(65);
        assert_ne!(seed0,seed(&a).unwrap());
        a["seed"]=json!("0".repeat(64));
        assert!(seed(&a).is_err());
    }
    #[test]fn wave_header_is_exact_pcm24_little_endian(){
        let wave=header(2,16000,2).unwrap();
        assert_eq!(&wave[..4],b"RIFF");
        assert_eq!(&wave[4..8],&48u32.to_le_bytes());
        assert_eq!(&wave[24..28],&16000u32.to_le_bytes());
        assert_eq!(&wave[28..32],&96000u32.to_le_bytes());
        assert_eq!(&wave[32..36],&[6,0,24,0]);
        assert_eq!(&wave[40..],&12u32.to_le_bytes());
    }
}

// The measured Studio route and the independent observer must run the same
// bounded whole-form search. It sees only ordinary input phrases. In
// particular it cannot choose the best sounding path against a held-out WAV.
pub(crate) const SEARCH: &str = "asterion.sound-matched-frontier/1";

#[derive(Clone)]
struct FormPath {
    order: Vec<usize>,
    form: f64,
    score: f64,
}
impl FormPath {
    fn dominates(&self, other: &Self) -> bool {
        self.form <= other.form && self.score <= other.score &&
            (self.form < other.form || self.score < other.score)
    }
    fn original(&self) -> bool { self.order.iter().all(|i| *i == 0) }
}

fn frontier(rows: &[FormPath]) -> Result<Vec<FormPath>> {
    let original = rows.iter().position(FormPath::original).ok_or("E_INTEGRITY: original Sound path")?;
    let mut keep = vec![original];
    let mut remaining = (0..rows.len()).collect::<Vec<_>>();
    while !remaining.is_empty() && keep.len() < 4 {
        let layer = remaining.iter().copied().filter(|&i|
            !remaining.iter().any(|&j| rows[j].dominates(&rows[i]))).collect::<Vec<_>>();
        let mut a = *layer.first().ok_or("E_NUMERIC: arrangement frontier")?;
        let mut z = a;
        for &i in &layer {
            if rows[i].form < rows[a].form { a = i; }
            if rows[i].score < rows[z].score { z = i; }
        }
        for i in [a, z].into_iter().chain(layer.iter().copied()) {
            if !keep.contains(&i) && keep.len() < 4 { keep.push(i); }
        }
        remaining.retain(|i| !layer.contains(i));
    }
    Ok(keep.into_iter().map(|i| rows[i].clone()).collect())
}

pub(super) fn search(session: &NativeSession, q: &Value, layout: &Layout, b: &mut Budget<'_>,
                     cancel: Arc<AtomicBool>) -> Result<Value> {
    let rows = q["sections"].as_array().filter(|v| (3..=128).contains(&v.len()))
        .ok_or("E_SHAPE: search needs 3–128 sections")?;
    let extent = crate::native_program::value_bytes(q, b.limits.memory_bytes, 0)?;
    let held = extent.checked_mul(10).and_then(|v| v.checked_add(256*1024))
        .ok_or("E_LIMIT: score frontier")?;
    let cap = b.limits.memory_bytes.checked_sub(held).filter(|n| *n > 0)
        .ok_or("E_RESOURCE_EXHAUSTED: score frontier")?;
    b.charge(held, 0)?;
    b.with_memory_cap(cap, |b| {
        let mut sections = Vec::new();
        for row in rows {
            let options = row.as_array().filter(|v| (1..=4).contains(&v.len()))
                .ok_or("E_TYPE: arrangement alternatives")?;
            let mut section = Vec::new();
            for choice in options {
                let phrase = choice.as_str().filter(|s| !s.trim().is_empty() &&
                    s.len() <= layout.score - 2 && s.len() < layout.form)
                    .ok_or("E_CAPACITY: complete Sound phrase")?;
                section.push(phrase);
            }
            sections.push(section);
        }
        if sections[0].len()!=1 || sections[sections.len()-1].len()!=1 ||
            !sections.iter().any(|row| row.len()>1) {
            return Err("E_INCOMPLETE: fixed ends and competing developments required".into());
        }
        let mut beam = vec![FormPath{order: Vec::new(), form: 0., score: 0.}];
        let mut truncated = false;
        let mut calls = 0usize;
        let mut trace = Sha256::new();
        trace.update(SEARCH.as_bytes());
        for options in &sections {
            let mut expanded = Vec::new();
            for path in &beam {
                for (choice, &phrase) in options.iter().enumerate() {
                    b.check()?;
                    b.branch()?;
                    b.charge(extent.saturating_mul(2), 0)?;
                    let mut first = path.order.len();
                    let mut bytes = phrase.len();
                    while first > 0 {
                        let len = sections[first-1][path.order[first-1]].len();
                        if bytes + 1 + len >= layout.form { break; }
                        first -= 1;
                        bytes += 1 + len;
                    }
                    let previous = (first..path.order.len()).map(|i| sections[i][path.order[i]])
                        .collect::<Vec<_>>().join("\n");
                    let form = if previous.is_empty() { phrase.to_owned() } else { format!("{previous}\n{phrase}") };
                    let r = session.sound_sequence(&json!({"expected":q["expected"],"mode":"arrange",
                        "instruction":q["instruction"],"previousForm":previous,"form":form,"score":phrase,"specialistRoute":q["specialistRoute"]}),b,cancel.clone())?;
                    if r["revision"]!=q["expected"] || dimension(&r["formTargets"])?==0 || dimension(&r["scoreTargets"])?==0 {
                        return Err("E_INTEGRITY: incomplete learned arrangement scores".into());
                    }
                    let loss = |k:&str| r[k].as_f64().filter(|v| v.is_finite()).ok_or("E_NUMERIC: arrangement score");
                    let mut next = path.clone();
                    next.order.push(choice);
                    next.form += loss("formNll")?;
                    next.score += loss("scoreNll")?;
                    if !next.form.is_finite() || !next.score.is_finite() {
                        return Err("E_NUMERIC: complete arrangement score".into());
                    }
                    calls += 1;
                    trace.update((calls as u64).to_be_bytes());
                    trace.update((first as u64).to_be_bytes());
                    trace.update(next.order.iter().map(|i| *i as u8).collect::<Vec<_>>());
                    trace.update(next.form.to_bits().to_be_bytes());
                    trace.update(next.score.to_bits().to_be_bytes());
                    expanded.push(next);
                }
            }
            b.charge(65536, 0)?;
            beam = frontier(&expanded)?;
            truncated |= beam.len() < expanded.len();
        }
        let original = beam.first().ok_or("E_INCOMPLETE: missing supplied path")?;
        let retained = beam.iter().find(|row| row.dominates(original)).unwrap_or(original);
        let selected = retained.order.iter().enumerate().map(|(i,&n)| sections[i][n]).collect::<Vec<_>>();
        let result = json!({"revision":q["expected"],"policy":SEARCH,"selected":selected,
            "formSearch":{"schema":SEARCH,"frontier":4,"calls":calls,"truncated":truncated,
              "trace":format!("{:x}",trace.finalize()),"selected":{"choices":retained.order,
              "form":retained.form,"score":retained.score},"qualityAccepted":false}});
        b.output(&result)?;
        Ok(result)
    })
}

#[cfg(test)]
mod form_tests {
    use super::*;
    #[test]
    fn search_keeps_original_and_both_likelihood_extremes() {
        let paths=[(10.,10.),(1.,9.),(5.,5.),(2.,6.),(7.,2.),(8.,1.)]
            .into_iter().enumerate().map(|(i,(form,score))|FormPath{order:vec![0,i],form,score})
            .collect::<Vec<_>>();
        let result=frontier(&paths).unwrap();
        assert_eq!(result.iter().map(|p|p.order[1]).collect::<Vec<_>>(),vec![0,1,5,2]);
        assert!(frontier(&paths[1..]).is_err());
    }
}


#[cfg(test)]
mod timed_grid_tests {
    use super::*;
    #[test] fn absolute_time_rounds_cumulative_boundaries() {
        assert_eq!(duration_ends(33_333,3,48_000).unwrap(),vec![1600,3200,4800]);
        assert_eq!(duration_ends(21,3,48_000).unwrap(),vec![1,2,3]);
        assert_eq!(duration_ends(125_000,1,16_000).unwrap(),vec![2000]);
        assert!(duration_ends(1,1,48_000).is_err());
        assert!(duration_ends(u64::MAX,2,48_000).is_err());
    }
}
