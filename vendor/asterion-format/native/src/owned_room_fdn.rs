//! A strictly passive, band-dependent feedback-delay model for room tails.
//! A dynamic source and geometry remain in the invoking room construction.
use super::{amount, number, size, Signal};
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::f64::consts::TAU;
use std::sync::atomic::AtomicBool;

fn list(v: &Value) -> Result<&[Value]> {
    v.as_array().map(Vec::as_slice).ok_or_else(|| "E_TYPE: actual room decay sequence".into())
}
fn extent(rows: &[Value], max: usize, minimum: usize) -> Result<()> {
    if rows.len() < minimum || rows.len() > max { return Err("E_SCOPE: admitted room decay extent".into()); }
    Ok(())
}
fn hadamard(values: &mut [f64]) {
    let n=values.len();
    let mut width=1;
    while width<n {
        for pair in values.chunks_exact_mut(2*width) {
            for i in 0..width {
                let (x,y)=(pair[i],pair[i+width]);
                pair[i]=x+y;
                pair[i+width]=x-y;
            }
        }
        width*=2;
    }
    let normalization=1./(n as f64).sqrt();
    for x in values { *x*=normalization; }
}
// Check the realizable line graph itself (every state is delayed ≥1 samples,
// then observed and returned to a buffer). The 2-norm of the normalized mixing
// matrix is proved independently of its butterfly implementation: its row
// products are parity characters; a nonzero XOR pairs columns of opposite sign.
fn feedback_certificate(n: usize, delays: &[usize], g: &[f64]) -> Result<(f64, usize)> {
    if !n.is_power_of_two() || n<2 || delays.len()!=n || g.len()!=n || delays.contains(&0)
        || g.iter().any(|x| !x.is_finite() || !(0. ..1.).contains(x)) {
        return Err("E_STABILITY: positive delay graph and strictly contractive band gains".into());
    }
    let rho=g.iter().copied().fold(0.,f64::max);
    // Keep margin for floating-point evaluation, not only exact real arithmetic.
    let margin=32.*f64::EPSILON*(n.trailing_zeros()+1) as f64;
    let bound=rho*(1.+margin);
    if bound>=1. { return Err("E_STABILITY: feedback gain lacks finite-precision passivity margin".into()); }
    Ok((bound,*delays.iter().max().ok_or("E_STABILITY: no realized delay")?))
}
fn parse_mix(v: &Value, n: usize, out: &mut [f64], b: &mut Budget, c: &AtomicBool) -> Result<()> {
    let row=list(v)?;
    if row.len()!=n || out.len()!=n { return Err("E_SHAPE: room feedback coefficient line map".into()); }
    for (x,v) in out.iter_mut().zip(row) { b.charge(2,c)?; *x=number(v)?; }
    Ok(())
}
pub(super) fn add_tail(program: &Value, room: &Value, output: &mut Signal, diffuse_geometry: Option<&mut Signal>, rate: usize, support: usize, b: &mut Budget, c: &AtomicBool) -> Result<Value> {
    let config=&room["lateField"];
    if config.is_null() { return Ok(Value::Null); }
    let policy=&program["generalRoom"]["lateField"];
    let rows=list(&config["delaySamples"])?;
    let splits=list(&config["splitHz"])?;
    let bands=list(&config["decaySeconds"])?;
    let ears=list(&config["receiverMix"])?;
    let delays=rows.len();
    extent(rows,size(&policy["maximumLines"])?,2)?;
    extent(bands,size(&policy["maximumBands"])?,1)?;
    if !delays.is_power_of_two() || splits.len().checked_add(1)!=Some(bands.len()) || ears.len()!=output.channels {
        return Err("E_SHAPE: power-of-two room feedback network and actual band/receiver maps".into());
    }
    let width=output.channels.checked_mul(delays).ok_or("E_LIMIT: feedback output routing")?;
    let count=bands.len().checked_mul(delays).ok_or("E_LIMIT: room feedback band-line extent")?;
    let scratch1=[amount(delays,4*std::mem::size_of::<usize>())?,amount(width,8)?,amount(count,8)?,
        amount(delays,24)?,amount(splits.len(),16)?].into_iter()
        .try_fold(0u64,|sum,n|sum.checked_add(n).ok_or("E_LIMIT: room feedback scratch"))?;
    b.reserve(scratch1)?;
    let mut lengths=Vec::with_capacity(delays);
    let mut bases=Vec::with_capacity(delays);
    let mut buffer_len=0usize;
    for row in rows {
        b.charge(8,c)?;
        let d=size(row)?;
        if d==0 || d>size(&policy["maximumLineDelaySamples"])? || lengths.contains(&d) {
            return Err("E_SCOPE: distinct strictly positive bounded room delay lines".into());
        }
        b.charge(u64::try_from(lengths.len())?,c)?;
        bases.push(buffer_len);
        lengths.push(d);
        buffer_len=buffer_len.checked_add(d).ok_or("E_LIMIT: room delay state")?;
    }
    let onset=size(&config["startSample"])?;
    let start=onset.checked_add(support).ok_or("E_LIMIT: room late-field sample clock")?;
    let fade=size(&config["fadeInSamples"])?;
    let first_tap=start.checked_add(*lengths.iter().min().ok_or("E_SCOPE: no room delay line")?).ok_or("E_LIMIT: first room tail arrival")?;
    let source=super::room_mesh::coordinate(&room["source"])?;
    for v in list(&room["receivers"])? {
        b.charge(18,c)?;
        let target=super::room_mesh::coordinate(v)?;
        let min_arrival=(0..3).map(|i|(target[i]-source[i]).powi(2)).sum::<f64>().sqrt()*rate as f64/number(&room["soundSpeed"])?;
        if !min_arrival.is_finite() || onset as f64+(*lengths.iter().min().unwrap() as f64)<min_arrival {
            return Err("E_CLOCK: room feedback cannot precede free-space travel".into());
        }
    }
    if first_tap>=output.samples || fade>output.samples-first_tap { return Err("E_SCOPE: complete admitted room tail onset/fade".into()); }
    let mut crossover=Vec::with_capacity(splits.len());
    let mut floor=0.;
    for split in splits {
        b.charge(12,c)?;
        let hz=number(split)?;
        if hz<=floor || hz>=rate as f64/2. { return Err("E_RANGE: increasing room split frequencies below Nyquist".into()); }
        let pole=libm::exp(-TAU*hz/rate as f64);
        if !(0. ..1.).contains(&pole) || pole==0. { return Err("E_NUMERIC: room crossover pole precision".into()); }
        crossover.push(pole);
        floor=hz;
    }
    let mut injection=vec![0.;delays];
    parse_mix(&config["sourceMix"],delays,&mut injection,b,c)?;
    let mut projection=vec![0.;width];
    for (i,row) in ears.iter().enumerate() { parse_mix(row,delays,&mut projection[i*delays..(i+1)*delays],b,c)?; }
    let nontrivial=|v:&[f64]|v.iter().map(|x|x*x).sum::<f64>();
    if !(0. ..=1.).contains(&nontrivial(&injection)) || nontrivial(&injection)==0.
        || projection.chunks_exact(delays).any(|p| !(0. ..=1.).contains(&nontrivial(p)) || nontrivial(p)==0.) {
        return Err("E_RANGE: nonzero energy-normalized room injection and receiver projection".into());
    }

    let target=&config["calibration"];
    let calibration=if target.is_null(){None}else{
        let energy=list(&target["receiverBandEnergy"])?;
        let from=size(&target["analysisStartSample"])?.checked_add(support).ok_or("E_LIMIT: measured room clock")?;
        let to=size(&target["analysisEndSample"])?.checked_add(support).ok_or("E_LIMIT: measured room clock")?;
        let peak=number(&policy["maximumCalibrationGain"])?;
        if target["schema"]!="asterion.room-decay-fit-result/1"||target["state"]!="fitted"||size(&target["sampleRate"])?!=rate
            ||target["splitHz"]!=config["splitHz"]||target["decaySeconds"]!=config["decaySeconds"]
            ||target["roomRevision"]!=room["roomRevision"]||room["roomRevision"].as_str().is_none_or(str::is_empty)
            ||target["receiverLayout"]!=room["receiverLayout"]||list(&room["receiverLayout"])?.len()!=output.channels
            ||energy.len()!=output.channels||from<first_tap||from>=to||to>output.samples||peak<1.{
            return Err("E_SCOPE: stable room calibration needs the admitted fitted revision, bands, receiver order and analysis window".into());
        }
        for r in energy {
            b.charge(u64::try_from(bands.len())?,c)?;
            let v=list(r)?;
            if v.len()!=bands.len()||v.iter().any(|e|!e.as_f64().is_some_and(|x|x.is_finite()&&x>0.)){
                return Err("E_TYPE: finite positive measured receiver/band energy".into());
            }
        }
        Some((energy,from,to,peak))
    };
    let mut calibrated_signal=if calibration.is_some(){Some(Signal::zeros(output.channels,output.samples,b)?)}else{None};
    let mut matrix=vec![0.;count];
    let scratch2=[amount(buffer_len,8)?,amount(delays,8+std::mem::size_of::<usize>())?]
        .into_iter().try_fold(0u64,|sum,n|sum.checked_add(n).ok_or("E_LIMIT: room feedback line scratch"))?;
    b.reserve(scratch2)?;
    let receipt_ch=if calibration.is_some(){output.channels}else{0};
    b.reserve(amount(bands.len(),receipt_ch.checked_mul(384).and_then(|n|n.checked_add(768)).ok_or("E_LIMIT: acoustic feedback receipt")?)?
        .checked_add(1024).ok_or("E_LIMIT: acoustic feedback receipt")?)?;
    let mut buffers=vec![0.;buffer_len];
    let mut position=vec![0;delays];
    let mut delayed=vec![0.;delays];
    let mut current=vec![0.;delays];
    let mut certificate=Vec::with_capacity(bands.len());
    for (i,band) in bands.iter().enumerate() {
        let decay=number(band)?;
        if decay<=0. { return Err("E_RANGE: actual positive band 60 dB decay".into()); }
        let gains=&mut matrix[i*delays..(i+1)*delays];
        for (g,&d) in gains.iter_mut().zip(&lengths) {
            b.charge(15,c)?;
            *g=libm::exp(-libm::log(1000.)*(d as f64/rate as f64)/decay);
        }
        let (bound,block)=feedback_certificate(delays,&lengths,gains)?;
        certificate.push(json!({"decay60Seconds":decay,"roundoffAwarePassivityBound":bound,"maximumDelaySamples":block,"delayStateEnergyBlockBound":bound*bound}));
    }
    let work=amount(delays,usize::try_from(delays.trailing_zeros())?.checked_mul(2)
        .and_then(|n|n.checked_add(24+output.channels.checked_mul(4)?)).ok_or("E_LIMIT: room feedback work")?)?;
    let fade_at=|sample:usize| {
        if sample<first_tap { 0. } else if fade==0 { 1. } else { ((sample-first_tap) as f64/fade as f64).min(1.) }
    };
    if let Some(geometry)=diffuse_geometry {
        if geometry.samples!=output.samples || geometry.channels!=output.channels { return Err("E_SHAPE: diffuse room transition".into()); }
        for ch in 0..output.channels {
            for sample in 0..output.samples {
                b.charge(6,c)?;
                let i=ch*output.samples+sample;
                output.values[i]+=geometry.values[i]*(1.-fade_at(sample)).sqrt();
            }
        }
    }
    let mut max_numeric_energy_error=0f64;
    let mut ending_energy=0.;
    for band in 0..bands.len() {
        b.charge(u64::try_from(buffer_len)?,c)?;
        buffers.fill(0.);
        position.fill(0);
        let mut left=0.;
        let mut right=0.;
        let gains=&matrix[band*delays..(band+1)*delays];
        for sample in start..output.samples {
            let excitation=if sample==start { 1. } else { 0. };
            let fade_gain=fade_at(sample).sqrt();
            b.charge(work,c)?;
            let lo=if band==0{0.}else{
                let pole=crossover[band-1]; left=pole*left+(1.-pole)*excitation;left
            };
            let hi=if band==splits.len(){excitation}else{
                let pole=crossover[band]; right=pole*right+(1.-pole)*excitation;right
            };
            for i in 0..delays {
                delayed[i]=buffers[bases[i]+position[i]];
                current[i]=delayed[i]*gains[i];
            }
            let expected=current.iter().map(|x|x*x).sum::<f64>();
            hadamard(&mut current);
            // Independently audit conservation on the actual butterfly outputs,
            // before injection, projection or storage. No input/output mask can
            // hide an unstable realization.
            let actual=current.iter().map(|x|x*x).sum::<f64>();
            let difference=(actual-expected).abs();
            let tolerance=64.*f64::EPSILON*(delays.trailing_zeros()+1) as f64*expected.max(f64::MIN_POSITIVE);
            if !actual.is_finite() || difference>tolerance.max(16.*f64::from_bits(1)) {
                return Err("E_STABILITY: observed room feedback lost orthogonal energy conservation".into());
            }
            max_numeric_energy_error=max_numeric_energy_error.max(difference);
            for (receiver,mix) in projection.chunks_exact(delays).enumerate() {
                let audible=mix.iter().zip(&delayed).map(|(gain,x)|gain*x).sum::<f64>();
                let i=receiver*output.samples+sample;
                if let Some(window)=calibrated_signal.as_mut(){window.values[i]=fade_gain*audible;}
                else{output.values[i]+=fade_gain*audible;}
            }
            for i in 0..delays {
                buffers[bases[i]+position[i]]=current[i]+injection[i]*(hi-lo);
                position[i]=(position[i]+1)%lengths[i];
            }
        }
        b.charge(u64::try_from(buffer_len)?,c)?;
        ending_energy+=buffers.iter().map(|x|x*x).sum::<f64>();
        if let (Some((targets,from,to,peak)),Some(window))=(calibration,calibrated_signal.as_ref()){
            let mut rows=Vec::with_capacity(output.channels);
            for receiver in 0..output.channels{
                let i=receiver*output.samples;
                b.charge(amount(to-from,5)?,c)?;
                let measured=window.values[i+from..i+to].iter().map(|x|x*x).sum::<f64>();
                let target=number(&targets[receiver][band])?;
                let scale=(target/measured).sqrt();
                if measured<=0.||!scale.is_finite()||scale>peak||scale<1./peak{
                    return Err("E_CALIBRATION: realized late room receiver energy exceeds measured correction range".into());
                }
                // This post-loop gain cannot affect the certified feedback
                // state. Scaling the actual band projection preserves decay.
                for sample in start..output.samples{
                    b.charge(3,c)?;
                    output.values[i+sample]+=window.values[i+sample]*scale;
                }
                rows.push(json!({"receiver":receiver,"targetSquareSum":target,"uncalibratedSquareSum":measured,"pressureScale":scale}));
            }
            certificate[band]["projectionCalibration"]=json!(rows);
        }
    }
    if let Some(window)=calibrated_signal {window.release(b);}
    if !ending_energy.is_finite() { return Err("E_NUMERIC: remaining room feedback energy".into()); }
    drop((lengths,bases,crossover,injection,projection,matrix,buffers,position,delayed,current));
    b.release(scratch1.checked_add(scratch2).ok_or("E_LIMIT: acoustic feedback live scratch")?);
    Ok(json!({"method":"band-decay-normalized-orthogonal-feedback-delays","firstPossibleArrivalSample":first_tap,"fadeInSamples":fade,
        "clockTerminationSample":output.samples,"bandCertificates":certificate,"maximumObservedOrthogonalEnergyError":max_numeric_energy_error,
        "retainedLineEnergyAtTruncation":ending_energy,"finiteRenderedImpulse":true,
        "transition":"equal-power-complement-to-geometric-diffuse-only","measuredLateBandProjectionCalibrated":calibration.is_some(),
        "independentBandDecayQualification":"required"}))
}

#[cfg(test)]
mod future_acceptance {
    use super::*;
    #[test]
    fn causal_fdn_matches_two_line_independent_recurrence() -> Result<()> {
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1_000_000,1_000_000);
        let mut output=Signal::zeros(1,21,&mut b)?;
        let program=json!({"generalRoom":{"lateField":{"maximumLines":8,"maximumBands":4,"maximumLineDelaySamples":300}}});
        let room=json!({"source":[1.,0.,0.],"receivers":[[2.,0.,0.]],"soundSpeed":1000.,
            "lateField":{"delaySamples":[2,3],"sourceMix":[1.,0.],"receiverMix":[[1.,0.]],"startSample":1,
            "fadeInSamples":0,"splitHz":[],"decaySeconds":[1.]}});
        let receipt=add_tail(&program,&room,&mut output,None,1000,4,&mut b,&c)?;
        let (g0,g1)=(10f64.powf(-0.006),10f64.powf(-0.009));
        let mut y0=[0.;16];
        let mut y1=[0.;16];
        for t in 0usize..16 {
            if let Some(i)=t.checked_sub(2) { y0[t]=(g0*y0[i]+g1*y1[i])/2f64.sqrt()+if i==0 {1.} else {0.}; }
            if let Some(i)=t.checked_sub(3) { y1[t]=(g0*y0[i]-g1*y1[i])/2f64.sqrt(); }
            assert!((output.values[t+5]-y0[t]).abs()<1e-12);
        }
        assert_eq!(receipt["firstPossibleArrivalSample"],7);
        assert!(output.values[..7].iter().all(|v|*v==0.));
        Ok(())
    }
    #[test]
    fn energetic_amplification_and_zero_delay_cannot_acquire_a_certificate() {
        assert!(feedback_certificate(2,&[0,3],&[0.9,0.9]).is_err());
        assert!(feedback_certificate(2,&[2,3],&[0.2,1.001]).is_err());
        assert!(feedback_certificate(2,&[2,3],&[0.2,1.-f64::EPSILON]).is_err());
    }
    #[test]
    fn fitted_late_projection_matches_measured_energy_without_changing_causality() -> Result<()> {
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1_000_000,1_000_000);
        let mut output=Signal::zeros(1,21,&mut b)?;
        let program=json!({"generalRoom":{"lateField":{"maximumLines":8,"maximumBands":4,
            "maximumLineDelaySamples":300,"maximumCalibrationGain":10.}}});
        let mut room=json!({"source":[1.,0.,0.],"receivers":[[2.,0.,0.]],"soundSpeed":1000.,"roomRevision":"r1","receiverLayout":["left"],
            "lateField":{"delaySamples":[2,3],"sourceMix":[1.,0.],"receiverMix":[[1.,0.]],"startSample":1,
            "fadeInSamples":0,"splitHz":[],"decaySeconds":[1.],
            "calibration":{"schema":"asterion.room-decay-fit-result/1","state":"fitted","sampleRate":1000,"roomRevision":"r1",
                "receiverLayout":["left"],"analysisStartSample":3,"analysisEndSample":15,"splitHz":[],"decaySeconds":[1.],
                "receiverBandEnergy":[[2.25]]}}});
        let receipt=add_tail(&program,&room,&mut output,None,1000,4,&mut b,&c)?;
        assert_eq!(receipt["measuredLateBandProjectionCalibrated"],true);
        assert!(output.values[..7].iter().all(|v|*v==0.));
        let independent=output.values[7..19].iter().map(|x|x*x).sum::<f64>();
        assert!((independent-2.25).abs()<1e-12);
        room["lateField"]["calibration"]["roomRevision"]=json!("other");
        assert!(add_tail(&program,&room,&mut output,None,1000,4,&mut b,&c).is_err());
        Ok(())
    }
}
