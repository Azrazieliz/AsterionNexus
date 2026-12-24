//! Selective original-precision spectral inspection. The displayed frequency
//! bins are calculated from the exact retained audio window, never a caption
//! or a synthetic visualization. This path does not use PCM16 transport.
use super::*;

fn transform(real:&mut[f64],imaginary:&mut[f64],charge:&dyn Fn(u64)->Result<()>)->Result<()>{
    let n=real.len();if n!=imaginary.len()||!n.is_power_of_two(){return Err("E_SHAPE: actual radix-two acoustic transform".into());}
    let mut reversed=0usize;for at in 1..n{charge(1)?;let mut bit=n>>1;while reversed&bit!=0{reversed^=bit;bit>>=1;}reversed^=bit;
        if at<reversed{real.swap(at,reversed);imaginary.swap(at,reversed);}}
    let mut width=2;while width<=n{let angle=-std::f64::consts::TAU/width as f64;let(cos,sin)=(libm::cos(angle),libm::sin(angle));
        for start in(0..n).step_by(width){let(mut wr,mut wi)=(1.,0.);for k in 0..width/2{
            charge(20)?;let a=start+k;let z=a+width/2;let tr=wr*real[z]-wi*imaginary[z];let ti=wr*imaginary[z]+wi*real[z];
            real[z]=real[a]-tr;imaginary[z]=imaginary[a]-ti;real[a]+=tr;imaginary[a]+=ti;
            let next=wr*cos-wi*sin;wi=wr*sin+wi*cos;wr=next;
        }}if width==n{break;}width=width.checked_mul(2).ok_or("E_LIMIT: acoustic transform extent")?;
    }Ok(())
}
pub(crate) fn powers(input:&[f64],size:usize,rate:u32,charge:&dyn Fn(u64)->Result<()>)->Result<Vec<f64>>{
    if input.len()>size||size<2||rate==0{return Err("E_SHAPE: actual acoustic window extent".into());}
    let mut real=vec![0.;size];let mut imaginary=vec![0.;size];let mut weight_square=0.;
    for(index,&sample)in input.iter().enumerate(){charge(12)?;if !sample.is_finite(){return Err("E_NUMERIC: original acoustic samples must be finite".into());}
        let w=0.5-0.5*libm::cos(std::f64::consts::TAU*index as f64/size as f64);real[index]=sample*w;weight_square+=w*w;}
    if weight_square<=0.{return Err("E_RANGE: acoustic window contains no nonzero window support".into());}
    transform(&mut real,&mut imaginary,charge)?;let normalization=f64::from(rate)*weight_square;
    let mut result=Vec::with_capacity(size/2+1);for index in 0..=size/2{charge(8)?;
        let factor=if index==0||index==size/2{1.}else{2.};let value=factor*(real[index]*real[index]+imaginary[index]*imaginary[index])/normalization;
        if !value.is_finite(){return Err("E_NUMERIC: finite actual spectral power".into());}result.push(value);
    }Ok(result)
}

pub(super) fn window(grant:&Grant<'_>,snapshot:&Value,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;let id=q["object"].as_str().ok_or("E_TYPE: actual spectral audio object")?;let native=audio_body(snapshot,id)?;
    let resource=resource_id(native)?;let _reader=grant.hold(131072)?;
    let mut wav=hound::WavReader::new(BufReader::with_capacity(65_536,Resource::with_grant(grant,resource)?))?;let spec=wav.spec();
    if spec.channels==0||spec.sample_rate==0||!matches!(spec.bits_per_sample,8|16|24|32)||
        spec.sample_format==hound::SampleFormat::Float&&spec.bits_per_sample!=32{return Err("E_CAPABILITY: spectral original PCM format".into());}
    let channel=usize::try_from(q["channel"].as_u64().unwrap_or(0))?;if channel>=usize::from(spec.channels){return Err("E_RANGE: actual acoustic channel".into());}
    let size=usize::try_from(q["windowFrames"].as_u64().unwrap_or(1024))?;let hop=usize::try_from(q["hopFrames"].as_u64().unwrap_or((size/2)as u64))?;
    let columns=usize::try_from(q["windows"].as_u64().unwrap_or(16))?;
    if size<2||!size.is_power_of_two()||hop==0||hop>size||columns==0{return Err("E_RESOURCE: valid acoustic inspection resolution and bounded caller grant required".into());}
    let total=u64::from(wav.duration());let first=q["startFrame"].as_u64().unwrap_or(0);if first>=total{return Err("E_RANGE: actual spectral start frame".into());}
    let extent=(columns-1).checked_mul(hop).and_then(|n|n.checked_add(size)).ok_or("E_LIMIT: actual spectral sample window")?;
    let count=usize::try_from((total-first).min(extent as u64))?;if count<2{return Err("E_RANGE: spectral window requires two actual samples".into());}
    let columns=columns.min(1+(count-2)/hop);let cells=columns.checked_mul(size/2+1).ok_or("E_LIMIT: actual spectral cells")?;
    let memory=(count as u64).checked_mul(8).and_then(|n|n.checked_add((size as u64).checked_mul(32)?)).and_then(|n|n.checked_add((cells as u64).checked_mul(64)?))
        .and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: complete spectral working set")?;let _memory=grant.hold(memory)?;
    grant.charge((count as u64).checked_mul(u64::from(spec.channels)).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: actual spectral source decode work")?)?;
    wav.seek(u32::try_from(first)?)?;let mut input=Vec::with_capacity(count);
    let mut samples:Box<dyn Iterator<Item=Result<f64>>+'_>=if spec.sample_format==hound::SampleFormat::Float{
        Box::new(wav.samples::<f32>().map(|v|{let v=f64::from(v?);if !v.is_finite(){return Err("E_INTEGRITY: nonfinite original acoustic sample".into());}Ok(v)}))
    }else{let denominator=2f64.powi(i32::from(spec.bits_per_sample)-1);Box::new(wav.samples::<i32>().map(move|v|Ok(f64::from(v?)/denominator)))};
    for frame in 0..count{if frame%1024==0{check(c)?;}for slot in 0..usize::from(spec.channels){let sample=samples.next().ok_or("E_INTEGRITY: short original spectral window")??;
        if slot==channel{input.push(sample);}}}
    let mut tracks=Vec::with_capacity(columns);for index in 0..columns{check(c)?;let begin=index*hop;let end=(begin+size).min(count);
        let values=powers(&input[begin..end],size,spec.sample_rate,&|work|grant.charge(work))?;
        tracks.push(json!({"index":index,"startFrame":first+begin as u64,"centerFrame":first+begin as u64+(size/2)as u64,
            "observedFrames":end-begin,"zeroPaddedFrames":size-(end-begin),"powerPerHz":values}));
    }
    Ok(json!({"schema":"asterion.acoustic-spectrum/1","object":id,"resource":resource,"revision":snapshot["revision"],"channel":channel,
        "sampleRate":spec.sample_rate,"channels":spec.channels,"sourceBits":spec.bits_per_sample,"sourceFormat":if spec.sample_format==hound::SampleFormat::Float{"float"}else{"signed-normalized-integer"},
        "lengthFrames":total,"startFrame":first,"endFrame":first+count as u64,"windowFrames":size,"hopFrames":hop,"frequencyBinHz":f64::from(spec.sample_rate)/size as f64,
        "window":"periodic Hann with actual observed squared-window normalization","powerUnit":"full-scale-squared per Hz","tracks":tracks,
        "sourceRequantization":false,"semanticOrPerceptualInference":false}))
}

#[cfg(test)]mod future_actual_spectrum{
    use super::*;
    #[test]fn a_bin_centred_tone_has_its_actual_frequency_and_integrated_power(){
        let n=256;let rate=8192;let input=(0..n).map(|i|libm::sin(std::f64::consts::TAU*16.*i as f64/n as f64)).collect::<Vec<_>>();
        let result=powers(&input,n,rate,&|_|Ok(())).unwrap();let peak=result.iter().enumerate().max_by(|a,b|a.1.total_cmp(b.1)).unwrap().0;
        assert_eq!(peak,16);assert_eq!(peak as f64*rate as f64/n as f64,512.);
        let integral=result.iter().sum::<f64>()*rate as f64/n as f64;assert!((integral-0.5).abs()<1e-12);
    }
    #[test]fn silent_audio_stays_zero_and_nonfinite_originals_are_rejected(){
        assert!(powers(&[0.;64],64,16000,&|_|Ok(())).unwrap().iter().all(|n|*n==0.));
        assert!(powers(&[f64::NAN;64],64,16000,&|_|Ok(())).is_err());
    }
}
