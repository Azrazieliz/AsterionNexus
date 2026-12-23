//! Blind multichannel audition components from the actual original mixture.
//! Labels, clean-source attribution and uniqueness are intentionally unknown.
use super::{amount,fft,number,size,AtomicBool,Budget,Complex,Result,Signal,Value,json};

pub(super) fn separate(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let baseline=b.live_bytes;
    let outcome=inner(program,inputs,b,c);
    if outcome.is_err(){b.live_bytes=baseline;}
    outcome
}

fn inner(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let source=Signal::read(&inputs["signal"],b,c)?;
    let rate=size(&inputs["sampleRate"])?;
    let rank=size(&inputs["rank"])?;
    let frame=size(&program["frameSamples"])?;
    let hop=size(&program["hopSamples"])?;
    let updates=size(&program["iterations"])?;
    let epsilon=number(&program["minimumMagnitude"])?;
    if rate==0||rank==0||rank>size(&program["maximumRank"])?||frame<16||!frame.is_power_of_two()||
        hop==0||hop>frame/2||updates==0||epsilon<=0.||source.channels>size(&program["maximumChannels"])?||
        source.samples>size(&program["maximumSamples"])?{
        return Err("E_RANGE: bounded original spectral decomposition domain".into());
    }
    let count=source.samples.div_ceil(hop);
    if count<=rank||count>size(&program["maximumFrames"])?{return Err("E_SCOPE: enough independent source frames for the requested factorization".into());}
    let bins=frame/2+1;
    let cells=bins.checked_mul(count).ok_or("E_LIMIT: source time-frequency extent")?;
    let basis_cells=bins.checked_mul(rank).ok_or("E_LIMIT: source factor basis extent")?;
    let activation_cells=count.checked_mul(rank).ok_or("E_LIMIT: source factor activation extent")?;
    // Review mixture, estimate, factor updates, STFT window, squared weight
    // trace and one FFT per channel without retaining original complex frames.
    let scratch=amount(cells,16)?.checked_add(amount(basis_cells,16)?)
        .and_then(|n|n.checked_add(amount(activation_cells,16).ok()?))
        .and_then(|n|n.checked_add(amount(bins,8).ok()?))
        .and_then(|n|n.checked_add(amount(rank,64).ok()?))
        .and_then(|n|n.checked_add(amount(frame,48).ok()?))
        .and_then(|n|n.checked_add(amount(source.samples,8).ok()?))
        .ok_or("E_LIMIT: spectral factor scratch")?;
    b.reserve(scratch)?;
    let mut mixtures=vec![0.;cells];
    let mut estimates=vec![0.;cells];
    let mut w=vec![0.;basis_cells];let mut wt=vec![0.;basis_cells];
    let mut h=vec![0.;activation_cells];let mut ht=vec![0.;activation_cells];
    let mut support=vec![0.;source.samples];
    let mut spectrum=vec![Complex::default();frame];
    let mut original=vec![Complex::default();frame];
    let window=(0..frame).map(|i|libm::sin(std::f64::consts::PI*(i as f64+0.5)/frame as f64)).collect::<Vec<_>>();
    let analysis=|t:usize,ch:usize,buffer:&mut [Complex],b:&mut Budget|->Result<()>{
        b.charge((frame as u64).checked_mul(6).ok_or("E_LIMIT: source STFT framing work")?,c)?;
        let start=t*hop;
        for i in 0..frame{
            let value=start.checked_add(i).and_then(|n|n.checked_sub(frame/2))
                .filter(|offset|*offset<source.samples).map_or(0.,|offset|source.value(ch,offset));
            buffer[i]=Complex{real:value*window[i],imaginary:0.};
        }
        fft(buffer,false,b,c)
    };
    for t in 0..count{for ch in 0..source.channels{
        analysis(t,ch,&mut spectrum,b)?;
        b.charge(bins as u64*8,c)?;
        for f in 0..bins{let z=spectrum[f];mixtures[t*bins+f]+=(z.real*z.real+z.imaginary*z.imaginary).sqrt()/source.channels as f64;}
    }}
    b.charge(cells as u64,c)?;
    if mixtures.iter().all(|value|*value<epsilon){return Err("E_EVIDENCE: original mixture contains no independently measurable spectral components".into());}
    // Start from different time strata of actual audio. All candidate
    // templates and amplitudes are fitted, not pre-labelled instruments.
    for k in 0..rank{
        let start=k*count/rank;let end=(k+1)*count/rank;
        let mut strongest=(start,0.);
        for t in start..end{
            b.charge(bins as u64,c)?;
            let energy=mixtures[t*bins..(t+1)*bins].iter().sum::<f64>();
            if energy>strongest.1{strongest=(t,energy);}
        }
        b.charge(bins as u64*4+count as u64,c)?;
        let norm=strongest.1+bins as f64*epsilon;
        for f in 0..bins{w[k*bins+f]=(mixtures[strongest.0*bins+f]+epsilon)/norm;}
        for t in 0..count{h[t*rank+k]=(0.25+0.75*(1.-t.abs_diff(strongest.0)as f64/count as f64)).max(epsilon);}
    }
    let estimate=|w:&[f64],h:&[f64],out:&mut [f64],b:&mut Budget|->Result<()>{
        for t in 0..count{
            b.charge((bins as u64).checked_mul(2*rank as u64+1).ok_or("E_LIMIT: spectral approximation work")?,c)?;
            for f in 0..bins{let mut x=0.;for k in 0..rank{x+=w[k*bins+f]*h[t*rank+k];}
                if !x.is_finite(){return Err("E_NUMERIC: finite nonnegative spectral factorization".into());}
                out[t*bins+f]=x.max(epsilon);
            }
        }Ok(())
    };
    for _ in 0..updates{
        estimate(&w,&h,&mut estimates,b)?;
        for t in 0..count{for k in 0..rank{
            b.charge(bins as u64*6+5,c)?;
            let mut plus=0.;let mut norm=0.;
            for f in 0..bins{let a=w[k*bins+f];plus+=a*mixtures[t*bins+f]/estimates[t*bins+f];norm+=a;}
            ht[t*rank+k]=(h[t*rank+k]*plus/norm.max(epsilon)).max(epsilon);
        }}
        std::mem::swap(&mut h,&mut ht);
        estimate(&w,&h,&mut estimates,b)?;
        for k in 0..rank{
            b.charge(count as u64,c)?;
            let norm=(0..count).map(|t|h[t*rank+k]).sum::<f64>().max(epsilon);
            for f in 0..bins{
                b.charge(count as u64*5+5,c)?;
                let mut plus=0.;for t in 0..count{plus+=h[t*rank+k]*mixtures[t*bins+f]/estimates[t*bins+f];}
                wt[k*bins+f]=(w[k*bins+f]*plus/norm).max(epsilon);
            }
            b.charge(bins as u64*2+count as u64,c)?;
            let mass=wt[k*bins..(k+1)*bins].iter().sum::<f64>();
            for f in 0..bins{wt[k*bins+f]/=mass;}
            for t in 0..count{h[t*rank+k]*=mass;}
        }
        std::mem::swap(&mut w,&mut wt);
    }
    estimate(&w,&h,&mut estimates,b)?;
    b.charge(cells as u64*8,c)?;
    let error=mixtures.iter().zip(&estimates).map(|(x,y)|(x-y).abs()).sum::<f64>()/
        mixtures.iter().sum::<f64>().max(epsilon);
    // A partition of actual complex bins preserves inter-channel phase.
    // Analyse one channel and resynthesize each component in one short block.
    // The final residual closes the exact sample domain, including padding.
    let mut parts=(0..rank).map(|_|Signal::zeros(source.channels,source.samples,b)).collect::<Result<Vec<_>>>()?;
    let mut sum_by_bin=vec![0.;bins];
    for t in 0..count{
        b.charge((bins as u64).checked_mul(2*rank as u64+1).and_then(|n|n.checked_add(frame as u64*4))
            .ok_or("E_LIMIT: source mask normalization work")?,c)?;
        for f in 0..bins{sum_by_bin[f]=(0..rank).map(|k|w[k*bins+f]*h[t*rank+k]).sum::<f64>();}
        let location=|i:usize|(t*hop).checked_add(i).and_then(|n|n.checked_sub(frame/2)).filter(|n|*n<source.samples);
        for i in 0..frame{if let Some(at)=location(i){support[at]+=window[i]*window[i];}}
        for ch in 0..source.channels{
            analysis(t,ch,&mut original,b)?;
            for k in 0..rank{
                b.charge(frame as u64*12,c)?;
                for f in 0..frame{
                    let bin=f.min(frame-f);
                    let mask=(w[k*bins+bin]*h[t*rank+k]/sum_by_bin[bin].max(f64::MIN_POSITIVE)).clamp(0.,1.);
                    spectrum[f]=Complex{real:original[f].real*mask,imaginary:original[f].imaginary*mask};
                }
                fft(&mut spectrum,true,b,c)?;
                for i in 0..frame{if let Some(at)=location(i){parts[k].values[ch*source.samples+at]+=spectrum[i].real*window[i];}}
            }
        }
    }
    let mut residual=Signal::zeros(source.channels,source.samples,b)?;
    let mut maximum_residual=0f64;
    for ch in 0..source.channels{for i in 0..source.samples{
        b.charge(rank as u64*5+5,c)?;
        if support[i]<=1e-12{return Err("E_INTEGRITY: source frame left an uncovered native sample".into());}
        let mut recombined=0.;
        let at=ch*source.samples+i;
        for part in &mut parts{part.values[at]/=support[i];recombined+=part.values[at];}
        residual.values[at]=source.values[at]-recombined;
        maximum_residual=maximum_residual.max(residual.values[at].abs());
    }}
    let mut output=Vec::with_capacity(rank);b.reserve(amount(rank,384)?)?;
    let mut peak=maximum_residual;
    for (index,part) in parts.into_iter().enumerate(){
        b.charge(part.values.len()as u64,c)?;
        peak=part.values.iter().fold(peak,|old,new|old.max(new.abs()));
        output.push(json!({"index":index,"signal":part.output(b)?,"attribution":"unresolved"}));part.release(b);
    }
    b.charge(residual.values.len()as u64,c)?;
    let leftover=residual.output(b)?;
    residual.release(b);drop(residual);source.release(b);drop(source);
    let factor_cells=basis_cells.checked_add(activation_cells).ok_or("E_LIMIT: retained source factor extent")?;
    b.reserve(amount(factor_cells,std::mem::size_of::<Value>()+8)?)?;
    b.charge(factor_cells as u64*4+32,c)?;
    let result=json!({"components":output,"residual":leftover,"sampleRate":rate,"factorModel":{
        "schema":"asterion.spectral-decomposition/1","sampleRate":rate,"frameSamples":frame,"hopSamples":hop,
        "basis":{"shape":[rank,bins],"values":w},"activations":{"shape":[count,rank],"values":h},
        "coordinate":"frame centers on exact original sample clock","componentAuthority":"unattributed-native-estimate"},
        "measurement":{"observedFrames":count,"iterations":updates,"rank":rank,"normalizedSpectralError":error,
            "peakResidual":maximum_residual,"linearExportGain":(0.999999/peak.max(0.999999)).min(1.0),"unknownComponentSemantics":true,
            "sameTimeOrigin":true,"independentSourceSeparationAcceptance":"pending"}});
    drop((w,h,wt,ht,mixtures,estimates,support,window,spectrum,original,sum_by_bin));
    b.release(scratch);
    Ok(result)
}

#[cfg(test)]
mod deferred{
    use super::*;
    #[test]
    fn component_mixture_reconstructs_both_actual_channels_and_ends()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,10_000_000);
        let mut pcm=Vec::new();
        for ch in 0..2{for i in 0..421 {
            let a=libm::sin(std::f64::consts::TAU*i as f64/8.)*if i<240{0.25}else{0.04};
            let z=libm::sin(std::f64::consts::TAU*i as f64/5.)*if i>180{0.18}else{0.025};
            pcm.push(if ch==0{a+z}else{0.4*a+0.9*z});
        }}
        let input=json!({"signal":{"shape":[1,2,421],"values":pcm},"sampleRate":16000,"rank":2});
        let plan=json!({"frameSamples":64,"hopSamples":24,"iterations":8,"minimumMagnitude":0.000001,
            "maximumRank":4,"maximumChannels":2,"maximumSamples":500,"maximumFrames":30});
        let actual=separate(&plan,&input,&mut b,&c)?;
        assert_eq!(actual["components"].as_array().unwrap().len(),2);
        for i in 0..842{
            let sum=actual["components"][0]["signal"]["values"][i].as_f64().unwrap()+
                actual["components"][1]["signal"]["values"][i].as_f64().unwrap()+actual["residual"]["values"][i].as_f64().unwrap();
            assert!((sum-pcm[i]).abs()<1e-12);
        }
        assert_eq!(actual["measurement"]["unknownComponentSemantics"],true);
        Ok(())
    }
}
