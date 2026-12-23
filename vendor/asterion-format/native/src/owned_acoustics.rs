//! Native physical acoustics and uniform partitioned streaming convolution.
//! Source parameters and all material/room choices belong to the owning file.
use super::{amount,fft,number,size,Complex,Signal};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn checked(a:usize,b:usize)->Result<usize>{a.checked_mul(b).ok_or_else(||"E_LIMIT: physical acoustic extent".into())}
fn digest(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let bytes=crate::native_program::value_bytes(value,b.max_bytes,0)?;b.reserve(bytes.checked_mul(4).ok_or("E_LIMIT: acoustic model identity scratch")?)?;
    b.charge(bytes/8+1,c)?;let result=crate::operative::digest("owned-native-physical-acoustics/v1",value)?;b.release(bytes*4);Ok(result)
}
fn vector3(v:&Value)->Result<[f64;3]>{let row=v.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: acoustic spatial coordinate")?;Ok([number(&row[0])?,number(&row[1])?,number(&row[2])?])}

/// A finite event-controlled resonator. All event choices, units, tuning,
/// damping and the independently owned attack signal are supplied by the file.
/// No source waveform is fetched here. Overlapping events have separate delay
/// memory and are summed only after solving their individual recurrences.
pub(super) fn excite(program:&Value, inputs:&Value, b:&mut Budget, c:&AtomicBool)->Result<(Signal,Value)> {
    let rate=size(&inputs["sampleRate"])?;
    let events=inputs["events"].as_array().ok_or("E_TYPE: excitation event sequence")?;
    let source=Signal::read(&inputs["signal"],b,c)?;
    if rate==0 || source.samples>size(&program["maximumSamples"])? ||
        source.channels>size(&program["maximumChannels"])? || events.is_empty() ||
        events.len()>size(&program["maximumEvents"])? {
        return Err("E_LIMIT: admitted excitation clock, event or channel extent".into());
    }
    let law=&inputs["law"];
    let kind=law["kind"].as_str().ok_or("E_TYPE: owned excitation law")?;
    let mut output=Signal::zeros(source.channels,source.samples,b)?;
    b.reserve(amount(events.len(),2048)?)?;
    let mut observed=Vec::with_capacity(events.len());
    let hz=rate as f64;
    for (ordinal,event) in events.iter().enumerate() {
        b.charge(64,c)?;
        if event["kind"]=="rest" { continue; }
        let start=super::time(&event["start"])?;
        let duration=super::time(&event["duration"])?;
        let first=(start*hz).round();
        let end=((start+duration)*hz).round();
        let amplitude=number(&event["amplitude"])?;
        if start<0. || duration<=0. || !end.is_finite() || first>=end || end>source.samples as f64 || amplitude<0. {
            return Err("E_RANGE: excitation must fit the actual source clock".into());
        }
        let onset=first as usize;
        let count=(end as usize).checked_sub(onset).filter(|n|*n>0).ok_or("E_RANGE: event sample extent")?;
        let law_state=match kind {
            "fractional-pluck"=>{
                let frequency=number(&event["frequency_hz"])?;
                let retention=number(&law["retention"])?;
                if !(0.0 < frequency && frequency < hz/2.0 && 0.0 < retention && retention < 1.0) {
                    return Err("E_RANGE: positive sub-Nyquist pitch and passive loop".into());
                }
                // The two-tap loss filter contributes exactly half a sample.
                // Choose the all-pass coefficient by phase at the fundamental,
                // not by rounding the total delay or using DC group delay.
                let target=hz/frequency-0.5;
                if !target.is_finite() || target>=count as f64 {
                    return Err("E_RANGE: event too short for one delay traversal".into());
                }
                let integer=target.floor() as usize;
                let fraction=target-integer as f64;
                let half=std::f64::consts::PI*frequency/hz;
                let t=libm::tan(half);
                let correction=libm::tan(fraction*half);
                let coefficient=(t-correction)/(t+correction);
                if integer==0 || !coefficient.is_finite() || (fraction>0. && coefficient.abs()>=1.) {
                    return Err("E_NUMERIC: finite stable delayed source phase".into());
                }
                let memory=amount(count,8)?;
                b.reserve(memory)?;
                let mut wave=vec![0.0_f64;count];
                for ch in 0..source.channels {
                    let mut prior_input=0.;
                    let mut prior_output=0.;
                    for n in 0..count {
                        b.charge(14,c)?;
                        let value=if n<integer {
                            amplitude*source.value(ch,onset+n)
                        } else {
                            let index=n-integer;
                            let low=0.5*(wave[index]+(if index>0 {wave[index-1]} else {0.0}));
                            let corrected=if fraction==0. {low} else {coefficient*(low-prior_output)+prior_input};
                            prior_input=low;
                            prior_output=corrected;
                            retention*corrected
                        };
                        wave[n]=value;
                        output.values[ch*source.samples+onset+n]+=value;
                    }
                }
                drop(wave);
                b.release(memory);
                json!({"integerDelay":integer,"averagingPhaseSamples":0.5,"allpass":coefficient,
                       "allpassBypassed":fraction==0.0,"retention":retention})
            },
            "damped-strike"=>{
                let frequency=number(&law["frequencyHz"])?;
                let decay=number(&law["decaySeconds"])?;
                let phase=number(&law["phaseRadians"])?;
                if !(frequency>0. && frequency<hz/2. && decay>0.) {
                    return Err("E_RANGE: finite underdamped source mode".into());
                }
                for n in 0..count {
                    b.charge(16+u64::try_from(source.channels)?,c)?;
                    let t=n as f64/hz;
                    let value=amplitude*libm::exp(-t/decay)*libm::sin(std::f64::consts::TAU*frequency*t+phase);
                    for ch in 0..source.channels {output.values[ch*source.samples+onset+n]+=value;}
                }
                json!({"frequencyHz":frequency,"decaySeconds":decay,"phaseRadians":phase})
            },
            _=>return Err("E_UNSUPPORTED: owned excitation law".into()),
        };
        observed.push(json!({"eventIndex":ordinal,"onsetSample":onset,"sampleCount":count,"law":law_state}));
    }
    if observed.is_empty() {return Err("E_TYPE: no active source events".into());}
    source.release(b);
    Ok((output,json!({"schema":"asterion.event-excitation/1","kind":kind,"events":observed})))
}

pub(super) fn modal(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Signal,Value,Value)>{
    let source=Signal::read(&inputs["signal"],b,c)?;let rate=size(&inputs["sampleRate"])?;
    let modes=inputs["modes"].as_array().filter(|r|!r.is_empty()).ok_or("E_TYPE: actual material eigenmodes")?;
    if source.channels!=1||rate==0||modes.len()>size(&program["maximumModes"])?||source.samples>size(&program["maximumSamples"])?{return Err("E_SCOPE: mono force and declared native modal extent".into());}
    let offset=inputs["sampleOffset"].as_u64().ok_or("E_TYPE: exact modal sample offset")?;
    let next=offset.checked_add(source.samples as u64).filter(|n|*n<=program["maximumTotalSamples"].as_u64().unwrap_or(0)).ok_or("E_BUDGET: complete modal sample clock")?;
    let identity_bytes=crate::native_program::value_bytes(&inputs["modes"],b.max_bytes,0)?.checked_add(2048).ok_or("E_LIMIT: modal identity copy")?;
    b.reserve(identity_bytes)?;let identity=digest(&json!({"sampleRate":rate,"modes":modes}),b,c)?;b.release(identity_bytes);
    let state=&inputs["state"];let mut memory=Vec::new();b.reserve(amount(modes.len(),256)?)?;
    if state.is_null(){if offset!=0{return Err("E_CONTINUATION: missing preceding material oscillator state".into());}memory.resize(modes.len(),[0.;2]);}
    else{
        if state["schema"]!="asterion.modal-state/1"||state["model"]!=identity||state["nextSample"]!=offset{return Err("E_CONTINUATION: modal model, material or sample clock changed".into());}
        let rows=state["modes"].as_array().filter(|v|v.len()==modes.len()).ok_or("E_SHAPE: material oscillator state")?;
        for row in rows{let pair=row.as_array().filter(|r|r.len()==2).ok_or("E_SHAPE: modal position/velocity")?;memory.push([number(&pair[0])?,number(&pair[1])?]);}
    }
    let mut output=Signal::zeros(1,source.samples,b)?;let mut initial_energy=0.;let mut final_energy=0.;
    for(index,mode)in modes.iter().enumerate(){
        let frequency=number(&mode["frequency_hz"])?;let damping=number(&mode["damping_ratio"])?;let mass=number(&mode["effective_mass"])?;let coupling=number(&mode["participation"])?;
        if frequency<=0.||frequency>=rate as f64/2.||!(0. ..1.).contains(&damping)||mass<=0.{return Err("E_RANGE: underdamped physical eigenmode".into());}
        let omega=std::f64::consts::TAU*frequency;let wd=omega*(1.-damping*damping).sqrt();let alpha=damping*omega;
        let decay=libm::exp(-alpha/rate as f64);let angle=wd/rate as f64;let cs=libm::cos(angle);let sn=libm::sin(angle);
        let a00=decay*(cs+alpha/wd*sn);let a01=decay*sn/wd;let a10=-decay*omega*omega*sn/wd;let a11=decay*(cs-alpha/wd*sn);
        let b1=-a10/(omega*omega*mass);let b0=(1.-a11-2.*alpha*b1*mass)/(omega*omega*mass);
        let(mut position,mut velocity)=(memory[index][0],memory[index][1]);initial_energy+=0.5*mass*(velocity*velocity+omega*omega*position*position);
        for sample in 0..source.samples{b.charge(14,c)?;let force=source.value(0,sample);let p=a00*position+a01*velocity+b0*force;let v=a10*position+a11*velocity+b1*force;
            if !p.is_finite()||!v.is_finite(){return Err("E_NUMERIC: finite physical oscillator state".into());}position=p;velocity=v;output.values[sample]+=coupling*p;}
        memory[index]=[position,velocity];final_energy+=0.5*mass*(velocity*velocity+omega*omega*position*position);
    }
    if !initial_energy.is_finite()||!final_energy.is_finite(){return Err("E_NUMERIC: modal energy accounting".into());}
    source.release(b);
    Ok((output,json!({"schema":"asterion.modal-state/1","model":identity,"nextSample":next,"modes":memory}),
        json!({"method":"exact-zero-order-hold-state-transition","forceUnit":"N","stateUnits":["m","m/s"],"observedOutputUnit":inputs["outputUnit"],
            "initialMechanicalEnergyJ":initial_energy,"finalMechanicalEnergyJ":final_energy,"modes":modes.len(),"sampleOffset":offset,"independentAcousticAcceptance":"required"})))
}

pub(super) fn room(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Signal,Value)>{
    let room=&inputs["room"];let lengths=vector3(&room["dimensions"])?;let source=vector3(&room["source"])?;
    let receivers=room["receivers"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual acoustic receivers")?;
    let walls=room["walls"].as_array().filter(|v|v.len()==6).ok_or("E_SHAPE: six material reflection coefficients")?;
    let walls=walls.iter().map(number).collect::<Result<Vec<_>>>()?;let rate=size(&inputs["sampleRate"])?;let samples=size(&room["samples"])?;
    let order=size(&room["reflectionOrder"])?;let support=size(&program["fractionalSupport"])?;let speed=number(&room["soundSpeed"])?;let air=number(&room["airAbsorption"])?;
    if rate==0||samples==0||samples>size(&program["maximumImpulseSamples"])?||order>size(&program["maximumReflectionOrder"])?||support==0||speed<=0.||air<0.||
        receivers.len()>size(&program["maximumChannels"])?||walls.iter().any(|w|w.abs()>1.){return Err("E_RANGE: declared physical room and native resource domain".into());}
    if(0..3).any(|axis|lengths[axis]<=0.||source[axis]<=0.||source[axis]>=lengths[axis]){return Err("E_RANGE: source strictly within actual rectangular room".into());}
    b.reserve(amount(receivers.len(),24)?.checked_add(48).ok_or("E_LIMIT: physical room coordinates")?)?;b.charge(receivers.len()as u64*3,c)?;
    let positions=receivers.iter().map(vector3).collect::<Result<Vec<_>>>()?;
    if positions.iter().any(|r|(0..3).any(|a|r[a]<=0.||r[a]>=lengths[a])){return Err("E_RANGE: receiver strictly within actual room".into());}
    let width=order.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: room image frontier")?;
    let candidates=checked(checked(checked(width,width)?,width)?,8)?;b.charge(candidates as u64,c)?;
    let maximum_paths=size(&program["maximumPaths"])?;let taps=2usize.checked_mul(support).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: fractional propagation taps")?;
    b.reserve(amount(taps,8)?)?;let mut kernel=vec![0.;taps];let mut impulse=Signal::zeros(positions.len(),samples,b)?;let mut paths=Vec::new();let mut omitted=0usize;
    let mut clipped=0usize;let mut discarded_absolute_gain=0.;
    let order_i=isize::try_from(order)?;
    for nx in -order_i..=order_i{for ny in -order_i..=order_i{for nz in -order_i..=order_i{for parity in 0..8usize{
        b.charge(16,c)?;let indices=[nx,ny,nz];let flips=[parity&1,(parity>>1)&1,(parity>>2)&1];let mut total=0usize;let mut reflection=1.;let mut image=[0.;3];
        for axis in 0..3{let n=indices[axis];let p=flips[axis]as isize;let low=(n-p).unsigned_abs();let high=n.unsigned_abs();
            total=total.checked_add(low).and_then(|n|n.checked_add(high)).ok_or("E_LIMIT: reflection order")?;
            image[axis]=2.*lengths[axis]*n as f64+(1.-2.*p as f64)*source[axis];
            reflection*=walls[2*axis].powi(i32::try_from(low)?)*walls[2*axis+1].powi(i32::try_from(high)?);}
        if total>order{continue;}
        for(channel,receiver)in positions.iter().enumerate(){b.charge(24,c)?;
            let distance=(0..3).map(|a|(receiver[a]-image[a]).powi(2)).sum::<f64>().sqrt();
            if distance<=0.||!distance.is_finite(){return Err("E_SCOPE: coincident point source requires an actual finite-source acoustic law".into());}
            let physical_delay=distance*rate as f64/speed;let delay=physical_delay+support as f64;
            if !delay.is_finite()||delay>usize::MAX as f64{return Err("E_NUMERIC: representable actual propagation clock".into());}
            let center=delay.floor()as usize;let gain=reflection*libm::exp(-air*distance)/(4.*std::f64::consts::PI*distance);
            let mut sum=0.;
            for(k,w)in kernel.iter_mut().enumerate(){b.charge(12,c)?;let x=center as f64+k as f64-support as f64-delay;
                *w=if x.abs()>=support as f64{0.}else{let sinc=if x.abs()<1e-14{1.}else{libm::sin(std::f64::consts::PI*x)/(std::f64::consts::PI*x)};
                    sinc*(0.5+0.5*libm::cos(std::f64::consts::PI*x/support as f64))};sum+=*w;}
            if !sum.is_finite()||sum.abs()<=1e-14{return Err("E_NUMERIC: nonsingular fractional propagation filter".into());}
            if center.saturating_sub(support)>=samples{omitted+=1;discarded_absolute_gain+=gain.abs()*kernel.iter().map(|x|x.abs()).sum::<f64>()/sum.abs();continue;}
            if paths.len()>=maximum_paths{return Err("E_BUDGET: complete retained early-reflection path frontier".into());}
            b.reserve(1024)?;
            let mut lost=0.;for(k,w)in kernel.iter().enumerate(){b.charge(3,c)?;let index=center as i128+k as i128-support as i128;
                if index>=0&&(index as u128)<samples as u128{impulse.values[channel*samples+index as usize]+=gain*w/sum;}else{lost+=(gain*w/sum).abs();}}
            if lost>0.{clipped+=1;discarded_absolute_gain+=lost;}
            paths.push(json!({"imageIndex":indices,"parity":flips,"receiver":channel,"reflectionOrder":total,"distanceM":distance,
                "physicalDelaySamples":physical_delay,"gain":gain,"phaseFilterLatencySamples":support,"discardedFilterAbsoluteGain":lost}));
        }
    }}}}
    b.release(amount(taps,8)?);
    if !discarded_absolute_gain.is_finite(){return Err("E_NUMERIC: room time-window truncation accounting".into());}
    Ok((impulse,json!({"method":"rectangular-image-source-fractional-delay","paths":paths,"omittedOutsideDeclaredTimeWindow":omitted,
        "clippedFractionalFilterPaths":clipped,"discardedAbsoluteGainBound":discarded_absolute_gain,
        "maximumReflectionOrder":order,"algorithmicLatencySamples":support,"sourceUnit":room["sourceUnit"],"outputUnit":room["outputUnit"],
        "unmodeled":"higher-order diffuse diffraction and nonrectangular boundaries need the owned residual mechanism","independentAcousticAcceptance":"required"})))
}

fn state_signal(v:&Value,length:usize,b:&mut Budget)->Result<Vec<f64>>{
    let rows=v.as_array().filter(|v|v.len()==length).ok_or("E_SHAPE: retained partitioned-convolution buffer")?;b.reserve(amount(length,8)?)?;rows.iter().map(number).collect()
}
/// A causal direct head plus partitioned FFT tail. The first B impulse taps
/// use actual retained sample history; later partitions are ready before the
/// sample that needs them. Thus arbitrary interruption adds no block latency
/// to the score clock or to another independently realized component.
pub(super) fn convolve_block(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Signal,Value,Value)>{
    let source=Signal::read(&inputs["signal"],b,c)?;let impulse=Signal::read(&inputs["impulse"],b,c)?;let rate=size(&inputs["sampleRate"])?;
    let block=size(&program["blockSize"])?;if block==0||!block.is_power_of_two()||rate==0||source.samples>size(&program["maximumSamples"])?||
        impulse.samples>size(&program["maximumImpulseSamples"])?{return Err("E_SCOPE: actual partitioned-convolution clock/profile".into());}
    let channels=source.channels.max(impulse.channels);
    if source.channels!=1&&source.channels!=channels||impulse.channels!=1&&impulse.channels!=channels||channels>size(&program["maximumChannels"])?{
        return Err("E_SCOPE: explicit mono broadcast or matching acoustic convolution channels".into());}
    let partitions=impulse.samples.checked_add(block-1).ok_or("E_LIMIT: response partitions")?/block;let width=checked(block,2)?;let spectra=checked(checked(channels,partitions)?,width)?;
    let offset=inputs["sampleOffset"].as_u64().ok_or("E_TYPE: exact convolution offset")?;let next=offset.checked_add(source.samples as u64)
        .filter(|n|*n<=program["maximumTotalSamples"].as_u64().unwrap_or(0)).ok_or("E_BUDGET: continuous acoustic convolution clock")?;
    let identity_bytes=crate::native_program::value_bytes(&inputs["impulse"],b.max_bytes,0)?.checked_add(2048).ok_or("E_LIMIT: response identity copy")?;
    b.reserve(identity_bytes)?;let model=digest(&json!({"impulse":inputs["impulse"],"rate":rate,"block":block,"sourceChannels":source.channels}),b,c)?;b.release(identity_bytes);
    b.reserve(amount(spectra,32)?)?;let mut kernels=vec![Complex::default();spectra];let mut history=vec![Complex::default();spectra];
    let buffer_len=checked(channels,block)?;let state=&inputs["state"];
    let(mut pending,mut queued,mut overlap,mut fill,mut cursor)=if state.is_null(){
        if offset!=0{return Err("E_CONTINUATION: missing retained acoustic convolution state".into());}
        b.reserve(amount(buffer_len,24)?)?;(vec![0.;buffer_len],vec![0.;buffer_len],vec![0.;buffer_len],0usize,0usize)
    }else{
        if state["schema"]!="asterion.partitioned-convolution-state/2"||state["model"]!=model||state["nextSample"]!=offset{return Err("E_CONTINUATION: actual convolution impulse, channel map or clock changed".into());}
        let spectral=state["history"].as_array().filter(|v|v.len()==spectra).ok_or("E_SHAPE: frequency delay line")?;
        for(i,v)in spectral.iter().enumerate(){b.charge(2,c)?;let a=v.as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: retained complex acoustic state")?;history[i]=Complex{real:number(&a[0])?,imaginary:number(&a[1])?};}
        (state_signal(&state["pending"],buffer_len,b)?,state_signal(&state["queued"],buffer_len,b)?,state_signal(&state["overlap"],buffer_len,b)?,size(&state["fill"] )?,size(&state["cursor"] )?)
    };
    if fill>=block||cursor>=partitions||fill as u64!=offset%block as u64||cursor as u64!=(offset/block as u64)%partitions as u64{return Err("E_CONTINUATION: exact acoustic partition phase".into());}
    for ch in 0..channels{for p in 1..partitions{let begin=(ch*partitions+p)*width;let kernel=&mut kernels[begin..begin+width];
        for i in 0..block{let index=p*block+i;if index<impulse.samples{kernel[i].real=impulse.value(if impulse.channels==1{0}else{ch},index);}}
        fft(kernel,false,b,c)?;}}
    b.reserve(amount(width,16)?)?;let mut frequency=vec![Complex::default();width];let mut output=Signal::zeros(channels,source.samples,b)?;let mut transforms=0usize;
    let head=impulse.samples.min(block);let mut direct_products=0u64;
    for sample in 0..source.samples{
        b.charge(channels as u64*2,c)?;
        for ch in 0..channels{
            pending[ch*block+fill]=source.value(if source.channels==1{0}else{ch},sample);let mut sum=queued[ch*block+fill];let mut correction=0.;
            for tap in 0..head{b.charge(6,c)?;let index=(fill+block-tap)%block;
                let product=impulse.value(if impulse.channels==1{0}else{ch},tap)*pending[ch*block+index];
                let adjusted=product-correction;let next=sum+adjusted;correction=(next-sum)-adjusted;sum=next;}
            direct_products=direct_products.checked_add(head as u64).ok_or("E_LIMIT: actual direct convolution operation count")?;
            output.values[ch*source.samples+sample]=sum;
        }
        fill+=1;if fill<block{continue;}
        if partitions>1{for ch in 0..channels{
            let base=(ch*partitions+cursor)*width;let current=&mut history[base..base+width];current.fill(Complex::default());
            for i in 0..block{current[i].real=pending[ch*block+i];}fft(current,false,b,c)?;
            frequency.fill(Complex::default());
            // This tail is for the following block. H_1 consumes the
            // just-finished X_n; H_2 consumes X_(n-1), and so forth.
            for p in 1..partitions{let old=(cursor+partitions-(p-1))%partitions;let a=(ch*partitions+old)*width;let h=(ch*partitions+p)*width;
                for i in 0..width{b.charge(8,c)?;let product=history[a+i].multiply(kernels[h+i]);frequency[i].real+=product.real;frequency[i].imaginary+=product.imaginary;}}
            fft(&mut frequency,true,b,c)?;for i in 0..block{queued[ch*block+i]=frequency[i].real+overlap[ch*block+i];overlap[ch*block+i]=frequency[block+i].real;}
            transforms+=2;
        }}cursor=(cursor+1)%partitions;fill=0;
    }
    if pending.iter().chain(&queued).chain(&overlap).any(|x|!x.is_finite())||history.iter().any(|z|!z.real.is_finite()||!z.imaginary.is_finite()){
        return Err("E_NUMERIC: finite retained acoustic convolution state".into());}
    let retained=spectra.checked_mul(160).and_then(|n|n.checked_add(buffer_len.checked_mul(120)?)).ok_or("E_LIMIT: retained acoustic convolution JSON")?;b.reserve(retained as u64)?;
    let memory=json!({"schema":"asterion.partitioned-convolution-state/2","model":model,"nextSample":next,"fill":fill,"cursor":cursor,
        "pending":pending,"queued":queued,"overlap":overlap,"history":history.iter().map(|z|[z.real,z.imaginary]).collect::<Vec<_>>()});
    source.release(b);impulse.release(b);b.release(amount(spectra,32)?);b.release(amount(buffer_len,24)?);b.release(amount(width,16)?);
    Ok((output,memory,json!({"method":"causal-direct-head-and-partitioned-overlap-add-tail","blockSize":block,"partitions":partitions,"channels":channels,
        "algorithmicLatencySamples":0,"directHeadTaps":head,"directMultiplyAdds":direct_products,"sampleOffset":offset,"transforms":transforms,"impulseTransforms":channels*(partitions-1),
        "continuation":"arbitrary-sample-boundaries-with-exact-retained-partition-phase","independentAcousticAcceptance":"required"})))
}

#[cfg(test)]
mod future_acceptance{
    use super::*;
    fn signal(values:&[f64])->Value{json!({"shape":[1,1,values.len()],"values":values})}
    #[test]
    fn exact_modal_step_agrees_with_analytic_undamped_forced_oscillator(){
        let rate=1000.;let frequency=20.;let mass=2.;let force=3.;let count=100;let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000_000,1_000_000_000);
        let p=json!({"maximumModes":4,"maximumSamples":1000,"maximumTotalSamples":10000});let inputs=json!({"signal":signal(&vec![force;count]),"sampleRate":rate as usize,"sampleOffset":0,"state":null,"outputUnit":"m",
            "modes":[{"frequency_hz":frequency,"damping_ratio":0.,"effective_mass":mass,"participation":1.}]});
        let(out,_,_)=modal(&p,&inputs,&mut b,&cancel).unwrap();let omega=std::f64::consts::TAU*frequency;
        for(i,actual)in out.values.iter().enumerate(){let expected=force/(mass*omega*omega)*(1.-(omega*(i+1)as f64/rate).cos());assert!((actual-expected).abs()<1e-12);}
    }
    #[test]
    fn interrupted_partitioned_convolution_matches_independent_direct_sum(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000_000,1_000_000_000);let p=json!({"blockSize":4,"maximumSamples":100,"maximumImpulseSamples":100,"maximumChannels":8,"maximumTotalSamples":1000});
        let original=[0.1,-0.2,0.3,1.,0.2,-0.5,0.7];let impulse=[0.5,0.2,-0.1,0.,0.25,0.05];let mut input=original.to_vec();input.resize(original.len()+impulse.len()-1,0.);
        let mut state=Value::Null;let mut actual=Vec::new();let mut offset=0;
        for n in[3,5,2,2]{let(out,next,receipt)=convolve_block(&p,&json!({"signal":signal(&input[offset..offset+n]),"impulse":signal(&impulse),"sampleRate":1000,"sampleOffset":offset,"state":state}),&mut b,&cancel).unwrap();
            assert_eq!(receipt["algorithmicLatencySamples"],0);actual.extend(out.values);state=next;offset+=n;}
        for t in 0..actual.len(){let expected=(0..original.len()).filter_map(|s|t.checked_sub(s).filter(|&j|j<impulse.len()).map(|j|original[s]*impulse[j])).sum::<f64>();assert!((actual[t]-expected).abs()<1e-12);}
        let mut changed=impulse;changed[0]=0.7;assert!(convolve_block(&p,&json!({"signal":signal(&[0.]),"impulse":signal(&changed),"sampleRate":1000,"sampleOffset":offset,"state":state}),&mut b,&cancel).is_err());
    }
    #[test]
    fn a_short_response_uses_the_causal_head_without_creating_a_block_delay(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000_000,1_000_000_000);let p=json!({"blockSize":8,"maximumSamples":100,"maximumImpulseSamples":100,"maximumChannels":8,"maximumTotalSamples":1000});
        let(out,_,receipt)=convolve_block(&p,&json!({"signal":signal(&[1.,2.,3.,4.]),"impulse":signal(&[0.25,0.5]),"sampleRate":1000,"sampleOffset":0,"state":null}),&mut b,&cancel).unwrap();
        assert_eq!(out.values,vec![0.25,1.,1.75,2.5]);assert_eq!(receipt["transforms"],0);assert_eq!(receipt["algorithmicLatencySamples"],0);
    }
    #[test]
    fn direct_room_path_preserves_distance_gain_and_declared_fractional_latency(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000_000,1_000_000_000);let p=json!({"maximumImpulseSamples":1000,"maximumReflectionOrder":3,"fractionalSupport":4,"maximumChannels":8,"maximumPaths":1000});
        let(out,measure)=room(&p,&json!({"sampleRate":1000,"room":{"dimensions":[10.,10.,10.],"source":[1.,1.,1.],"receivers":[[2.,1.,1.]],"walls":[0.5,0.5,0.5,0.5,0.5,0.5],"samples":32,
            "reflectionOrder":0,"soundSpeed":1000.,"airAbsorption":0.,"sourceUnit":"test","outputUnit":"test"}}),&mut b,&cancel).unwrap();
        assert_eq!(measure["paths"].as_array().unwrap().len(),1);assert!((out.values[5]-1./(4.*std::f64::consts::PI)).abs()<1e-12);assert_eq!(measure["algorithmicLatencySamples"],4);
    }
}
