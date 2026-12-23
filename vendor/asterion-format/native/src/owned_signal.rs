//! Bounded generic signal mathematics for immutable file-owned programs.
//! This module contains no score, voice, timbre model, trained parameter or
//! source-selection policy. The invoking closure supplies actual signals,
//! clocks, coefficients, channel maps and retained continuation state.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

#[path="owned_signal_graph.rs"]mod causal_graph;
#[path="owned_acoustics.rs"]mod acoustics;
#[path="owned_room_mesh.rs"]pub(crate) mod room_mesh;
#[path="owned_room_spectral.rs"]pub(crate) mod room_spectral;
#[path="owned_room_fdn.rs"]mod room_fdn;
#[path="owned_audio_blocks.rs"]pub(crate) mod blocks;
#[path="owned_audio_stream.rs"]pub(crate) mod stream;
#[path="owned_music_fingerprint.rs"]mod music_fingerprint;
#[path="owned_music_harmonic_match.rs"]mod music_harmonic_match;
#[path="owned_vocal_correction.rs"]mod vocal_correction;
#[path="owned_vocal_splice.rs"]mod vocal_splice;
#[path="owned_sound_splice.rs"]mod sound_splice;
#[path="owned_music_observation.rs"]mod music_observation;
#[path="owned_music_mix_fit.rs"]mod music_mix_fit;
#[path="owned_music_decompose.rs"]mod music_decompose;
#[path="owned_music_alignment.rs"]mod music_alignment;

fn size(value:&Value)->Result<usize>{Ok(usize::try_from(value.as_u64().ok_or("E_TYPE: positive signal extent")?)?)}
fn number(value:&Value)->Result<f64>{value.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite signal value".into())}
fn amount(count:usize,bytes:usize)->Result<u64>{Ok(u64::try_from(count.checked_mul(bytes).ok_or("E_LIMIT: signal allocation extent")?)?)}

struct Signal{channels:usize,samples:usize,values:Vec<f64>}
impl Signal{
    fn read(value:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Self>{
        let shape=value["shape"].as_array().filter(|v|v.len()==3&&v[0]==1).ok_or("E_TYPE: actual NCT signal")?;
        let channels=size(&shape[1])?;let samples=size(&shape[2])?;let count=channels.checked_mul(samples).ok_or("E_LIMIT: signal extent")?;
        if channels==0||samples==0{return Err("E_TYPE: nonempty actual signal".into());}
        let raw=value["values"].as_array().filter(|v|v.len()==count).ok_or("E_TYPE: actual signal extent")?;
        budget.reserve(amount(count,8)?)?;budget.charge(u64::try_from(count)?,cancel)?;
        let values=raw.iter().map(number).collect::<Result<Vec<_>>>()?;Ok(Self{channels,samples,values})
    }
    fn zeros(channels:usize,samples:usize,budget:&mut Budget)->Result<Self>{
        let count=channels.checked_mul(samples).ok_or("E_LIMIT: signal extent")?;budget.reserve(amount(count,8)?)?;
        Ok(Self{channels,samples,values:vec![0.;count]})
    }
    fn release(&self,budget:&mut Budget){budget.release((self.values.len()as u64)*8);}
    fn value(&self,channel:usize,sample:usize)->f64{self.values[channel*self.samples+sample]}
    fn output(&self,budget:&mut Budget)->Result<Value>{
        budget.reserve(amount(self.values.len(),std::mem::size_of::<Value>()+8)?)?;
        let values=self.values.iter().map(|value|{
            if !value.is_finite(){return Err("E_NUMERIC: finite signal output required".into());}Ok(*value)
        }).collect::<Result<Vec<_>>>()?;Ok(json!({"shape":[1,self.channels,self.samples],"values":values,"dtype":"float64"}))
    }
}

fn resample(source:&Signal,source_rate:usize,target_rate:usize,support:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<Signal>{
    if source_rate==0||target_rate==0||support==0{return Err("E_TYPE: positive sample clocks and filter support".into());}
    let count=source.samples.checked_mul(target_rate).and_then(|n|n.checked_add(source_rate-1)).ok_or("E_LIMIT: resampled extent")?/source_rate;
    let cutoff=(target_rate as f64/source_rate as f64).min(1.);
    let radius=libm::ceil(support as f64/cutoff)as usize;
    if radius>i64::MAX as usize{return Err("E_LIMIT: signal support".into());}
    let mut output=Signal::zeros(source.channels,count,budget)?;
    let taps=radius.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: signal tap extent")?;
    budget.reserve(amount(taps,8)?)?;let mut weights=vec![0.;taps];
    for frame in 0..count{
        budget.charge(u64::try_from(taps.checked_mul(source.channels+1).ok_or("E_LIMIT: resampling work")?)?,cancel)?;
        let numerator=(frame as u128)*(source_rate as u128);let whole=usize::try_from(numerator/target_rate as u128)?;
        let phase=(numerator%target_rate as u128)as f64/target_rate as f64;
        let mut total=0.;for(tap,weight)in weights.iter_mut().enumerate(){
            let offset=tap as i64-radius as i64;let distance=phase-offset as f64;
            let angle=std::f64::consts::PI*distance*cutoff;
            let sinc=if angle.abs()<1e-14{1.}else{libm::sin(angle)/angle};
            let window=if distance.abs()<radius as f64{0.5+0.5*libm::cos(std::f64::consts::PI*distance/radius as f64)}else{0.};
            *weight=cutoff*sinc*window;total+=*weight;
        }
        if !total.is_finite()||total.abs()<1e-15{return Err("E_NUMERIC: signal reconstruction normalization".into());}
        for channel in 0..source.channels{let mut sum=0.;for(tap,weight)in weights.iter().enumerate(){
            let index=whole as i128+tap as i128-radius as i128;
            if index>=0&&index<source.samples as i128{sum+=source.value(channel,index as usize)*weight/total;}
        }output.values[channel*count+frame]=sum;}
    }budget.release(amount(taps,8)?);Ok(output)
}

#[derive(Clone,Copy,Default)]struct Complex{real:f64,imaginary:f64}
impl Complex{
    fn multiply(self,other:Self)->Self{Self{real:self.real*other.real-self.imaginary*other.imaginary,imaginary:self.real*other.imaginary+self.imaginary*other.real}}
}
fn fft(values:&mut[Complex],inverse:bool,budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
    let count=values.len();if count==0||!count.is_power_of_two(){return Err("E_TYPE: radix-two transform extent".into());}
    if count==1{return Ok(());}
    let bits=count.trailing_zeros();for index in 0..count{let reversed=index.reverse_bits()>>(usize::BITS-bits);if index<reversed{values.swap(index,reversed);}}
    let mut block=2;while block<=count{
        budget.charge(u64::try_from(count)?,cancel)?;let angle=(if inverse{std::f64::consts::TAU}else{-std::f64::consts::TAU})/block as f64;
        for start in (0..count).step_by(block){for offset in 0..block/2{
            let phase=angle*offset as f64;let weight=Complex{real:libm::cos(phase),imaginary:libm::sin(phase)};
            let left=values[start+offset];let right=values[start+offset+block/2].multiply(weight);
            values[start+offset]=Complex{real:left.real+right.real,imaginary:left.imaginary+right.imaginary};
            values[start+offset+block/2]=Complex{real:left.real-right.real,imaginary:left.imaginary-right.imaginary};
        }}if block==count{break;}block=block.checked_mul(2).ok_or("E_LIMIT: FFT extent")?;
    }
    if inverse{for value in values{value.real/=count as f64;value.imaginary/=count as f64;}}Ok(())
}

fn convolve(source:&Signal,impulse:&Signal,block:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<Signal>{
    if block==0||impulse.channels!=1&&impulse.channels!=source.channels{return Err("E_TYPE: actual convolution channel map/block".into());}
    let count=source.samples.checked_add(impulse.samples).and_then(|n|n.checked_sub(1)).ok_or("E_LIMIT: actual response tail")?;
    let needed=block.checked_add(impulse.samples).and_then(|n|n.checked_sub(1)).ok_or("E_LIMIT: transform extent")?;
    let extent=needed.checked_next_power_of_two().ok_or("E_LIMIT: transform extent")?;
    budget.reserve(amount(extent,32)?)?;let mut kernel=vec![Complex::default();extent];let mut transformed=vec![Complex::default();extent];
    let mut output=Signal::zeros(source.channels,count,budget)?;
    for channel in 0..source.channels{
        kernel.fill(Complex::default());let selected=if impulse.channels==1{0}else{channel};
        for(index,value)in kernel.iter_mut().take(impulse.samples).enumerate(){value.real=impulse.value(selected,index);}fft(&mut kernel,false,budget,cancel)?;
        for start in (0..source.samples).step_by(block){
            transformed.fill(Complex::default());let length=block.min(source.samples-start);
            for(index,value)in transformed.iter_mut().take(length).enumerate(){value.real=source.value(channel,start+index);}fft(&mut transformed,false,budget,cancel)?;
            for(value,coefficient)in transformed.iter_mut().zip(&kernel){*value=value.multiply(*coefficient);}fft(&mut transformed,true,budget,cancel)?;
            for(index,value)in transformed.iter().take(length+impulse.samples-1).enumerate(){output.values[channel*count+start+index]+=value.real;}
        }
    }budget.release(amount(extent,32)?);Ok(output)
}

fn biquad(source:&Signal,coefficients:&Value,state:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<(Signal,Value)>{
    let feed=coefficients["b"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: three feed-forward coefficients")?.iter().map(number).collect::<Result<Vec<_>>>()?;
    let feedback=coefficients["a"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: three feedback coefficients")?.iter().map(number).collect::<Result<Vec<_>>>()?;
    if feedback[0]==0.{return Err("E_NUMERIC: nonzero filter normalization".into());}
    let(feed,feedback)=(feed.iter().map(|v|v/feedback[0]).collect::<Vec<_>>(),feedback.iter().map(|v|v/feedback[0]).collect::<Vec<_>>());
    // Jury conditions for strict second-order stability, including conjugate
    // poles. An unstable coefficient set is never silently clipped.
    if feedback[2].abs()>=1.||1.+feedback[1]+feedback[2]<=0.||1.-feedback[1]+feedback[2]<=0.{return Err("E_NUMERIC: unstable actual biquad".into());}
    let mut memory=vec![vec![0.;source.channels];2];
    if !state.is_null(){for row in 0..2{let values=state[row].as_array().filter(|v|v.len()==source.channels).ok_or("E_TYPE: retained filter state")?;for(channel,value)in values.iter().enumerate(){memory[row][channel]=number(value)?;}}}
    let mut output=Signal::zeros(source.channels,source.samples,budget)?;
    for channel in 0..source.channels{for frame in 0..source.samples{
        budget.charge(5,cancel)?;let value=source.value(channel,frame);let result=feed[0]*value+memory[0][channel];
        memory[0][channel]=feed[1]*value-feedback[1]*result+memory[1][channel];memory[1][channel]=feed[2]*value-feedback[2]*result;
        output.values[channel*source.samples+frame]=result;
    }}Ok((output,json!(memory)))
}

fn time(value:&Value)->Result<f64>{
    if value.is_object(){let numerator=value["numerator"].as_i64().map(|v|v as f64).or_else(||value["numerator"].as_u64().map(|v|v as f64)).ok_or("E_TYPE: native control time")?;
        let denominator=value["denominator"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: native control clock")?;Ok(numerator/denominator as f64)
    }else{number(value)}
}
fn gain(points:&Value,samples:usize,rate:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<Vec<f64>>{
    let points=points.as_array().filter(|p|!p.is_empty()).ok_or("E_TYPE: actual gain field")?;
    let controls=points.iter().map(|p|Ok((time(&p["time"])?*rate as f64,number(&p["gain"])?))).collect::<Result<Vec<_>>>()?;
    if controls.iter().any(|(t,g)|!t.is_finite()||*t<0.||*g<0.)||controls.windows(2).any(|p|p[0].0>=p[1].0){return Err("E_TYPE: monotone nonnegative gain controls".into());}
    budget.reserve(amount(samples,8)?)?;let mut values=Vec::with_capacity(samples);let mut cursor=0;
    for sample in 0..samples{
        budget.charge(1,cancel)?;let position=sample as f64;
        while cursor+1<controls.len()&&controls[cursor+1].0<=position{cursor+=1;}
        let value=if cursor+1==controls.len()||position<=controls[0].0{controls[cursor].1}else{
            let phase=(position-controls[cursor].0)/(controls[cursor+1].0-controls[cursor].0);controls[cursor].1*(1.-phase)+controls[cursor+1].1*phase
        };values.push(value);
    }Ok(values)
}

fn mix(inputs:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Signal>{
    let samples=size(&inputs["samples"])?;let rate=size(&inputs["sampleRate"])?;let channels=size(&inputs["channels"])?;
    if samples==0||rate==0||channels==0{return Err("E_TYPE: actual mixed signal clock".into());}
    let mut output=Signal::zeros(channels,samples,budget)?;
    for stem in inputs["stems"].as_array().filter(|s|!s.is_empty()).ok_or("E_TYPE: actual component stems")?{
        let source=Signal::read(&stem["signal"],budget,cancel)?;let start=size(&stem["startSample"])?;
        if start.checked_add(source.samples).is_none_or(|stop|stop>samples){return Err("E_TYPE: stem tail outside exact mix clock".into());}
        let matrix=stem["matrix"].as_array().filter(|v|v.len()==channels).ok_or("E_TYPE: explicit output channel matrix")?;
        let mut channel_matrix=Vec::new();for row in matrix{
            let values=row.as_array().filter(|v|v.len()==source.channels).ok_or("E_TYPE: source channel matrix")?;
            channel_matrix.push(values.iter().map(number).collect::<Result<Vec<_>>>()?);
        }
        let envelope=gain(&stem["gain"],source.samples,rate,budget,cancel)?;
        for channel in 0..channels{for frame in 0..source.samples{
            budget.charge(u64::try_from(source.channels)?,cancel)?;
            let sum=(0..source.channels).map(|from|source.value(from,frame)*channel_matrix[channel][from]).sum::<f64>();
            output.values[channel*samples+start+frame]+=sum*envelope[frame];
        }}budget.release(amount(envelope.len(),8)?);source.release(budget);
    }Ok(output)
}

// A file owns the graph, its routing matrices, clocks, nonlinear parameters
// and declared filter tails. This generic executor contains no musical policy.
// All edges refer to previously realized sources/nodes; an explicit delay is
// an exact sample offset, not a resampling or implicit truncation operation.
const CHANNEL_LAYOUTS:[&[&str];8]=[
    &["M"],&["FL","FR"],&["FL","FR","FC"],&["FL","FR","BL","BR"],
    &["FL","FR","FC","BL","BR"],&["FL","FR","FC","LFE","BL","BR"],
    &["FL","FR","FC","LFE","BC","SL","SR"],&["FL","FR","FC","LFE","BL","BR","SL","SR"],
];
fn graph_id(value:&Value)->Result<&str>{
    value.as_str().filter(|s|!s.is_empty()&&s.len()<=4096).ok_or_else(||"E_TYPE: actual signal graph identity".into())
}
fn graph_field_set(value:&Value,fields:&[&str])->Result<()>{
    let object=value.as_object().ok_or("E_TYPE: explicit signal graph record")?;
    if object.len()!=fields.len()||fields.iter().any(|name|!object.contains_key(*name)){
        return Err("E_TYPE: signal graph record differs from declared semantic fields".into());
    }Ok(())
}
fn graph_layout(value:&Value)->Result<usize>{
    let layout=value.as_array().filter(|v|(1..=8).contains(&v.len())).ok_or("E_TYPE: supported conventional channel layout")?;
    if layout.iter().zip(CHANNEL_LAYOUTS[layout.len()-1]).any(|(actual,expected)|actual.as_str()!=Some(*expected)){
        return Err("E_TYPE: explicit conventional channel order required; arbitrary channel permutations are not silently relabeled".into());
    }
    Ok(layout.len())
}
fn graph_number(value:&Value)->Result<f64>{number(value)}
fn graph_matrix(edge:&Value,source:&Signal,target:&mut Signal,budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
    let delay=size(&edge["delaySamples"])?;let gain=graph_number(&edge["gain"])?;
    if gain<0.||delay.checked_add(source.samples).is_none_or(|end|end>target.samples){
        return Err("E_TYPE: causal signal routing gain or complete source tail".into());
    }
    let rows=edge["matrix"].as_array().filter(|rows|rows.len()==target.channels).ok_or("E_TYPE: graph output channel map")?;
    let count=source.channels.checked_mul(target.channels).ok_or("E_LIMIT: signal matrix")?;
    let memory=amount(count,8)?;budget.reserve(memory)?;
    let mut matrix=Vec::with_capacity(count);
    for row in rows{
        for value in row.as_array().filter(|r|r.len()==source.channels).ok_or("E_TYPE: graph input channel map")?{
            matrix.push(graph_number(value)?);
        }
    }
    for to in 0..target.channels{
        for frame in 0..source.samples{
            budget.charge(u64::try_from(source.channels)?.saturating_mul(2).saturating_add(2),cancel)?;
            let value=(0..source.channels).map(|from|source.value(from,frame)*matrix[to*source.channels+from]).sum::<f64>()*gain;
            let sample=&mut target.values[to*target.samples+delay+frame];*sample+=value;
            if !sample.is_finite(){return Err("E_NUMERIC: graph summation left finite domain".into());}
        }
    }
    drop(matrix);budget.release(memory);Ok(())
}
fn graph_effect(signal:Signal,effect:&Value,rate:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<(Signal,Value)>{
    let kind=graph_id(&effect["kind"])?;
    match kind{
        "sum"=>{graph_field_set(effect,&["kind"])?;Ok((signal,Value::Null))},
        "biquad"=>{
            graph_field_set(effect,&["kind","coefficients"])?;
            let(output,memory)=biquad(&signal,&effect["coefficients"],&Value::Null,budget,cancel)?;
            if output.values.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: graph biquad trajectory".into());}
            signal.release(budget);Ok((output,memory))
        },
        "tanh"=>{
            graph_field_set(effect,&["kind","drive","ceiling"])?;
            let drive=number(&effect["drive"])?;let ceiling=number(&effect["ceiling"])?;
            if drive<=0.||ceiling<=0.{return Err("E_TYPE: finite positive saturation controls".into());}
            let mut output=signal;
            for x in &mut output.values{
                budget.charge(1,cancel)?;
                let driven=*x*drive;if !driven.is_finite(){return Err("E_NUMERIC: nonlinear graph drive overflow".into());}
                *x=ceiling*libm::tanh(driven);
            }
            Ok((output,Value::Null))
        },
        "compressor"=>{
            graph_field_set(effect,&["kind","threshold","ratio","attackSeconds","releaseSeconds","makeupGain"])?;
            let threshold=number(&effect["threshold"])?;let ratio=number(&effect["ratio"])?;
            let attack=number(&effect["attackSeconds"])?;let release=number(&effect["releaseSeconds"])?;let makeup=number(&effect["makeupGain"])?;
            if threshold<=0.||ratio<1.||attack<=0.||release<=0.||makeup<0.{
                return Err("E_TYPE: nonlinear dynamic-range controls".into());
            }
            let attack=libm::exp(-1./(attack*rate as f64));let release=libm::exp(-1./(release*rate as f64));
            if !(0. ..1.).contains(&attack)||!(0. ..1.).contains(&release){
                return Err("E_NUMERIC: representable compressor response constants".into());
            }
            let mut output=signal;let mut envelope=0f64;let mut minimum=1f64;
            for frame in 0..output.samples{
                budget.charge(u64::try_from(output.channels)?.saturating_mul(3).saturating_add(12),cancel)?;
                let peak=(0..output.channels).map(|ch|output.value(ch,frame).abs()).fold(0.,f64::max);
                let coefficient=if peak>envelope{attack}else{release};
                envelope=coefficient*envelope+(1.-coefficient)*peak;
                let gain=if envelope>threshold{libm::exp(libm::log(envelope/threshold)*(1./ratio-1.))}else{1.};
                minimum=minimum.min(gain);
                for ch in 0..output.channels{
                    let x=&mut output.values[ch*output.samples+frame];*x*=gain*makeup;
                    if !x.is_finite(){return Err("E_NUMERIC: compressor trajectory".into());}
                }
            }
            Ok((output,json!({"detector":"linked-channel-peak","envelope":envelope,"minimumGain":minimum})))
        },
        _=>Err("E_UNSUPPORTED: file-owned signal graph effect".into()),
    }
}
fn signal_graph(inputs:&Value,program:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<(Signal,Value)>{
    use std::collections::{BTreeMap,BTreeSet};
    let graph=&inputs["graph"];graph_field_set(graph,&["schema","sampleRate","channelLayout","nodes","output"])?;
    let rate=size(&inputs["sampleRate"])?;let minimum=size(&inputs["minimumSamples"])?;
    let maximum=size(&program["maximumSamples"])?;let max_nodes=size(&program["maximumNodes"])?;let max_edges=size(&program["maximumEdges"])?;
    if graph["schema"]!="asterion.signal-graph/1"||size(&graph["sampleRate"])?!=rate||rate==0||minimum==0||minimum>maximum{
        return Err("E_TYPE: exact file-owned signal graph clock".into());
    }
    let channels=graph_layout(&graph["channelLayout"])?;
    let nodes=graph["nodes"].as_array().filter(|n|!n.is_empty()&&n.len()<=max_nodes).ok_or("E_BUDGET: graph node population")?;
    let stems=inputs["stems"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_nodes).ok_or("E_BUDGET: graph source population")?;
    let final_id=graph_id(&graph["output"])?;
    if graph_id(&nodes.last().ok_or("E_TYPE: graph output")?["id"])?!=final_id{return Err("E_TYPE: graph output must be the final topological node".into());}
    let metadata=(nodes.len().checked_add(stems.len()).and_then(|n|n.checked_mul(2048)).ok_or("E_LIMIT: graph metadata")?)as u64;
    budget.reserve(metadata)?;
    let mut declared=BTreeSet::<&str>::new();let mut uses=BTreeMap::<&str,usize>::new();let mut total_edges=0usize;
    for stem in stems{
        graph_field_set(stem,&["id","signal","gain"])?;
        let id=graph_id(&stem["id"])?;
        if !declared.insert(id){return Err("E_IDENTITY: repeated graph source".into());}
        uses.insert(id,0);
    }
    // Validate the entire dependency graph before any signal realization.
    for node in nodes{
        graph_field_set(node,&["id","channels","inputs","tailSamples","effect"])?;
        let id=graph_id(&node["id"])?;let extent=size(&node["channels"])?;
        if declared.contains(id)||!(1..=8).contains(&extent){return Err("E_TYPE: distinct signal node and admitted channel extent".into());}
        let edges=node["inputs"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: graph node input edges")?;
        total_edges=total_edges.checked_add(edges.len()).filter(|n|*n<=max_edges).ok_or("E_BUDGET: graph edge population")?;
        for edge in edges{
            budget.charge(1,cancel)?;graph_field_set(edge,&["from","delaySamples","matrix","gain"])?;
            let source=graph_id(&edge["from"])?;
            let count=uses.get_mut(source).ok_or("E_CAUSALITY: graph edge is not an earlier actual source or node")?;
            *count=count.checked_add(1).ok_or("E_LIMIT: graph edge count")?;
        }
        let tail=size(&node["tailSamples"])?;
        if tail>maximum||tail!=0&&node["effect"]["kind"]!="biquad"{return Err("E_TYPE: explicit filter-tail extent".into());}
        declared.insert(id);uses.insert(id,0);
    }
    if uses.iter().any(|(id,uses)|*id!=final_id&&*uses==0)||uses[final_id]!=0{
        return Err("E_SCOPE: every realized source and intermediate must contribute to the declared graph output".into());
    }
    let mut live=BTreeMap::<&str,Signal>::new();let mut trace=Vec::with_capacity(nodes.len());
    for stem in stems{
        let id=graph_id(&stem["id"])?;let mut signal=Signal::read(&stem["signal"],budget,cancel)?;
        if !(1..=8).contains(&signal.channels)||signal.samples>maximum{return Err("E_BUDGET: complete graph source extent".into());}
        let envelope=gain(&stem["gain"],signal.samples,rate,budget,cancel)?;
        for ch in 0..signal.channels{for (frame,scale) in envelope.iter().enumerate(){
            budget.charge(1,cancel)?;let value=&mut signal.values[ch*signal.samples+frame];*value*=scale;
            if !value.is_finite(){return Err("E_NUMERIC: source automation".into());}
        }}
        let held=amount(envelope.len(),8)?;drop(envelope);budget.release(held);live.insert(id,signal);
    }
    for node in nodes{
        budget.charge(1,cancel)?;
        let id=graph_id(&node["id"])?;let extent=size(&node["channels"])?;
        let edges=node["inputs"].as_array().ok_or("E_TYPE: graph edges")?;
        let mut samples=0usize;
        for edge in edges{
            let signal=live.get(graph_id(&edge["from"])?).ok_or("E_INTEGRITY: live graph input")?;
            samples=samples.max(size(&edge["delaySamples"])?.checked_add(signal.samples).ok_or("E_LIMIT: graph sample extent")?);
        }
        samples=samples.checked_add(size(&node["tailSamples"])?).ok_or("E_LIMIT: graph filter tail")?;
        if id==final_id{samples=samples.max(minimum);if extent!=channels{return Err("E_TYPE: graph output channel layout mismatch".into());}}
        if samples>maximum{return Err("E_BUDGET: complete graph response exceeds admitted duration".into());}
        let mut signal=Signal::zeros(extent,samples,budget)?;
        for edge in edges{
            let source=graph_id(&edge["from"])?;
            graph_matrix(edge,live.get(source).ok_or("E_INTEGRITY: graph source lifetime")?,&mut signal,budget,cancel)?;
            let count=uses.get_mut(source).ok_or("E_INTEGRITY: graph use count")?;
            *count=count.checked_sub(1).ok_or("E_INTEGRITY: graph use underflow")?;
            if *count==0{let retired=live.remove(source).ok_or("E_INTEGRITY: graph source release")?;retired.release(budget);drop(retired);}
        }
        let(signal,memory)=graph_effect(signal,&node["effect"],rate,budget,cancel)?;
        trace.push(json!({"id":id,"channels":extent,"samples":signal.samples,"effect":node["effect"]["kind"],"finalState":memory}));
        live.insert(id,signal);
    }
    let output=live.remove(final_id).ok_or("E_INTEGRITY: actual graph output")?;
    if !live.is_empty(){return Err("E_INTEGRITY: unconsumed graph state".into());}
    Ok((output,json!({"schema":"asterion.signal-graph-receipt/1","output":final_id,"channelLayout":graph["channelLayout"],
        "nodes":trace,"sourceGainAppliedOnce":true,"panAuthority":"explicit-matrix","completeDeclaredTail":true,
        "filterTailPolicy":"authored-finite-support; no infinite-response claim"})))
}

#[derive(Clone,Copy,PartialEq,Eq)]
enum VocalNoiseRole{Aspiration,Frication,Release}
impl VocalNoiseRole{fn name(self)->&'static str{match self{Self::Aspiration=>"aspiration",Self::Frication=>"frication",Self::Release=>"release"}}}
struct VocalNoise{id:String,role:VocalNoiseRole,section:usize,gain:f64}
struct WaveFrame{sample:usize,areas:Vec<f64>,retention:Vec<f64>,reflection:[f64;2],frequency:f64,gain:f64,
    harmonics:Vec<f64>,spectral_exponent:f64,noise_gain:f64,noise_index:usize,nasal_reflection:Option<f64>,sources:Vec<VocalNoise>}
fn wave_frame(value:&Value,sections:usize,rate:usize,nasal:bool,budget:&mut Budget)->Result<WaveFrame>{
    let vector=|value:&Value,length:Option<usize>,budget:&mut Budget|->Result<Vec<f64>>{
        let raw=value.as_array().filter(|v|!v.is_empty()&&length.is_none_or(|n|n==v.len())).ok_or("E_TYPE: actual waveguide control vector")?;
        budget.reserve(amount(raw.len(),8)?)?;raw.iter().map(number).collect()
    };
    let areas=vector(&value["areas"],Some(sections),budget)?;let retention=vector(&value["retention"],Some(sections),budget)?;
    let reflection=[number(&value["reflection"][0])?,number(&value["reflection"][1])?];
    let frequency=number(&value["frequency"])?;let gain=number(&value["gain"])?;let noise_gain=number(&value["noiseGain"])?;
    let noise_index=size(&value["noiseIndex"])?;let harmonics=vector(&value["harmonics"],None,budget)?;
    let nasal_reflection=value.get("nasalReflection").filter(|v|!v.is_null()).map(number).transpose()?;
    if areas.iter().any(|a|*a<=0.)||retention.iter().any(|a|*a<0.||*a>1.)||reflection.iter().any(|a|a.abs()>=1.)
        ||frequency<=0.||frequency>=rate as f64/2.||gain<0.||noise_gain<0.||noise_index>=sections
        ||nasal_reflection.is_some()!=nasal||nasal_reflection.is_some_and(|r|r.abs()>=1.){
        return Err("E_NUMERIC: waveguide area, passivity, oscillator or injection domain".into());
    }
    let mut sources=Vec::new();
    if let Some(raw)=value.get("noiseSources").filter(|v|!v.is_null()){
        let rows=raw.as_array().ok_or("E_TYPE: actual routed vocal excitation sources")?;
        budget.reserve(amount(rows.len(),std::mem::size_of::<VocalNoise>())?)?;
        sources.reserve(rows.len());
        for row in rows{
            let id=row["id"].as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: native vocal excitation identity")?;
            if sources.iter().any(|source:&VocalNoise|source.id==id){return Err("E_TYPE: repeated vocal excitation source".into());}
            let role=match row["kind"].as_str(){Some("aspiration")=>VocalNoiseRole::Aspiration,Some("frication")=>VocalNoiseRole::Frication,
                Some("release")=>VocalNoiseRole::Release,_=>return Err("E_TYPE: unknown routed vocal excitation".into())};
            let section=size(&row["location"])?;let gain=number(&row["amplitude"])?;
            if section>=sections||gain<0.||(role==VocalNoiseRole::Aspiration&&section!=0){
                return Err("E_RANGE: actual vocal excitation source support and domain".into());
            }
            budget.reserve(amount(id.len(),1)?)?;
            sources.push(VocalNoise{id:id.to_owned(),role,section,gain});
        }
    }
    Ok(WaveFrame{sample:size(&value["sample"] )?,areas,retention,reflection,frequency,gain,harmonics,
        spectral_exponent:number(&value["spectralExponent"] )?,noise_gain,noise_index,nasal_reflection,sources})
}

fn vocal_excitation(injection:&mut[f64],left:&WaveFrame,right:&WaveFrame,noise:&Signal,sample:usize,
    t:f64,glottal:f64){
    let sections=injection.len()/2;
    injection.fill(0.);
    injection[0]=glottal;
    let turbulence=((1.-t)*left.noise_gain+t*right.noise_gain)*noise.value(0,sample);
    injection[left.noise_index]+=turbulence;
    injection[sections+left.noise_index]-=turbulence;
    for (i,(a,b)) in left.sources.iter().zip(&right.sources).enumerate(){
        let pressure=noise.value(i+1,sample);
        for (route,weight) in [(a,1.-t),(b,t)]{
            let excitation=pressure*weight*route.gain;
            injection[route.section]+=excitation;
            // Aspiration is injected as a source of glottal flow. Frication
            // and stop release drive the two directions of a constriction
            // in opposing phase instead of masquerading as voiced energy.
            if route.role!=VocalNoiseRole::Aspiration{injection[sections+route.section]-=excitation;}
        }
    }
}

// For each incoming pressure wave p_i, the common junction pressure is
// 2*sum(A_i*p_i)/sum(A_i). The reflected wave is common pressure minus
// p_i. Positive area ratios conserve weighted travelling-wave power.
// Normalize before summing so that even very large positive areas do not
// overflow while forming exact two- or three-port scattering coefficients.
fn pressure_junction(areas:&[f64], incoming:&[usize], outgoing:&[usize],mut emit:impl FnMut(usize,usize,f64)){
    let scale=areas.iter().copied().fold(0.,f64::max);
    let norm=areas.iter().map(|area|area/scale).sum::<f64>();
    for (column,&source) in incoming.iter().enumerate(){
        let weight=2.*(areas[column]/scale)/norm;
        for (row,&destination) in outgoing.iter().enumerate(){emit(destination,source,weight-if row==column{1.}else{0.});}
    }
}

fn tract_links(area:&[f64],reflection:[f64;2],nasal:Option<(usize,usize,f64)>,mut emit:impl FnMut(usize,usize,f64)){
    let sections=area.len();
    let oral=nasal.map_or(sections,|layout|layout.0);
    emit(0,sections,reflection[0]);emit(sections+oral-1,oral-1,reflection[1]);
    if let Some((_,_,r))=nasal{emit(2*sections-1,sections-1,r);}
    for section in 0..sections-1{
        // The last oral section terminates at the lips, not at the first
        // nasal tube, which is independently connected at the velum.
        if section+1==oral{continue;}
        if nasal.is_some_and(|layout|layout.1==section){
            pressure_junction(&[area[section],area[section+1],area[oral]],
                &[section,sections+section+1,sections+oral],
                &[sections+section,section+1,oral],&mut emit);
        }else{
            let a=area[section];let b=area[section+1];
            let r=if (a+b).is_finite(){(a-b)/(a+b)}else{(a/2.-b/2.)/(a/2.+b/2.)};
            emit(sections+section,section,r);emit(sections+section,sections+section+1,1.-r);
            emit(section+1,section,1.+r);emit(section+1,sections+section+1,-r);
        }
    }
}
fn dense_solve(matrix:&mut[f64],right:&mut[f64],count:usize,tolerance:f64,budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
    for column in 0..count{
        budget.charge(u64::try_from((count-column).checked_mul(count-column).ok_or("E_LIMIT: waveguide solve work")?)?,cancel)?;
        let pivot=(column..count).max_by(|a,b|matrix[a*count+column].abs().total_cmp(&matrix[b*count+column].abs())).ok_or("E_NUMERIC: empty waveguide solve")?;
        let norm=matrix[pivot*count..(pivot+1)*count].iter().map(|x|x.abs()).fold(0.,f64::max);
        if matrix[pivot*count+column].abs()<=norm*tolerance{return Err("E_NUMERIC: ill-conditioned instantaneous waveguide network".into());}
        if pivot!=column{for index in 0..count{matrix.swap(pivot*count+index,column*count+index);}right.swap(pivot,column);}
        let scale=matrix[column*count+column];
        for row in column+1..count{let factor=matrix[row*count+column]/scale;matrix[row*count+column]=0.;
            for index in column+1..count{let pivot_value=matrix[column*count+index];matrix[row*count+index]-=factor*pivot_value;}
            let pivot_right=right[column];right[row]-=factor*pivot_right;}
    }
    for row in (0..count).rev(){let value=right[row]-(row+1..count).map(|column|matrix[row*count+column]*right[column]).sum::<f64>();
        right[row]=value/matrix[row*count+row];if !right[row].is_finite(){return Err("E_NUMERIC: waveguide solve result".into());}}
    Ok(())
}
fn waveguide(inputs:&Value,program:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<(Signal,Value,Value)>{
    let rate=size(&inputs["sampleRate"] )?;let samples=size(&inputs["samples"] )?;
    let raw=inputs["delaysSamples"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual propagation delays")?;
    let sections=raw.len();let count=sections.checked_mul(2).ok_or("E_LIMIT: waveguide states")?;
    let nasal_layout=inputs.get("nasalBranch").filter(|layout|!layout.is_null()).map(|layout|->Result<(usize,usize)>{
        let oral=size(&layout["oralSectionCount"])?;let split=size(&layout["afterOralSection"])?;
        if oral<2||oral>=sections||split>=oral-1{return Err("E_TYPE: branched vocal tract needs connected oral and nasal tubes".into());}
        Ok((oral,split))
    }).transpose()?;
    let oral=nasal_layout.map_or(sections,|layout|layout.0);
    budget.reserve(amount(sections,96)?)?;
    let delays=raw.iter().map(number).collect::<Result<Vec<_>>>()?;
    if samples==0||rate==0||delays.iter().any(|v|*v<=0.||*v>usize::MAX as f64){return Err("E_TYPE: physical propagation domain".into());}
    let integers=delays.iter().map(|v|libm::floor(*v)as usize).collect::<Vec<_>>();
    let fractions=delays.iter().zip(&integers).map(|(value,integer)|value-*integer as f64).collect::<Vec<_>>();
    let coefficient=fractions.iter().map(|fraction|(1.-fraction)/(1.+fraction)).collect::<Vec<_>>();
    let buffer_count=integers.iter().try_fold(0usize,|sum,n|sum.checked_add(*n).ok_or("E_LIMIT: waveguide delay storage"))?.checked_mul(2).ok_or("E_LIMIT: waveguide delay storage")?;
    let matrix_count=count.checked_mul(count).ok_or("E_LIMIT: instantaneous scattering matrix")?;
    let instantaneous=integers.contains(&0);
    let matrix_scratch=if instantaneous{matrix_count.checked_mul(2).ok_or("E_LIMIT: waveguide matrix scratch")?}else{0};
    let scratch=buffer_count.checked_add(count.checked_mul(12).ok_or("E_LIMIT: waveguide work state")?).and_then(|n|n.checked_add(matrix_scratch)).ok_or("E_LIMIT: waveguide scratch")?;
    budget.reserve(amount(scratch,8)?)?;
    let mut buffers=(0..count).map(|index|vec![0.;integers[index%sections]]).collect::<Vec<_>>();
    let mut cursor=vec![0usize;count];let mut prior_input=vec![0.;count];let mut prior_output=vec![0.;count];
    let mut phase=0.;let mut radiation_prior=0.;
    if let Some(state)=inputs.get("state").filter(|value|!value.is_null()){
        phase=number(&state["phase"])?;radiation_prior=number(&state["radiation"])?;
        if !(0. ..1.).contains(&phase)||state.get("nasalBranch").unwrap_or(&Value::Null)!=inputs.get("nasalBranch").unwrap_or(&Value::Null){
            return Err("E_TYPE: retained waveguide state phase or branch topology differs".into());}
        if (state.get("delaysSamples").is_some()||nasal_layout.is_some()) &&
            (state["delaysSamples"]!=inputs["delaysSamples"]||state["sampleRate"]!=inputs["sampleRate"]){
            return Err("E_TYPE: retained waveguide propagation clock or delays differ".into());}
        for index in 0..count{
            let row=state["buffers"][index].as_array().filter(|v|v.len()==integers[index%sections]).ok_or("E_TYPE: retained delay-line extent")?;
            for(destination,source)in buffers[index].iter_mut().zip(row){*destination=number(source)?;}
            cursor[index]=size(&state["cursor"][index])?;
            if cursor[index]>=integers[index%sections].max(1){return Err("E_TYPE: retained delay cursor".into());}
            prior_input[index]=number(&state["allpassInput"][index])?;prior_output[index]=number(&state["allpassOutput"][index])?;
        }
    }
    let frames=inputs["frames"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual waveguide trajectories")?;
    budget.reserve(amount(frames.len(),std::mem::size_of::<WaveFrame>())?)?;
    let frames=frames.iter().map(|value|wave_frame(value,sections,rate,nasal_layout.is_some(),budget)).collect::<Result<Vec<_>>>()?;
    if frames[0].sample!=0||frames.last().ok_or("E_TYPE: waveguide frame")?.sample!=samples-1
        ||frames.windows(2).any(|p|p[0].sample>=p[1].sample||p[0].harmonics.len()!=p[1].harmonics.len()||
            p[0].sources.len()!=p[1].sources.len()||p[0].sources.iter().zip(&p[1].sources).any(|(a,b)|a.id!=b.id||a.role!=b.role)){
        return Err("E_TYPE: complete monotone waveguide clock and source identity extent".into());
    }
    let route_ids=frames[0].sources.iter().map(|route|route.id.as_str()).collect::<Vec<_>>();
    let route_kinds=frames[0].sources.iter().map(|route|route.role.name()).collect::<Vec<_>>();
    if let Some(state)=inputs.get("state").filter(|value|!value.is_null()){
        if (state.get("noiseRouteIds").is_some()||!route_ids.is_empty())&&
            (state["noiseRouteIds"]!=json!(route_ids)||state["noiseRouteKinds"]!=json!(route_kinds)){
            return Err("E_TYPE: retained vocal source topology differs".into());
        }
    }
    let noise=Signal::read(&inputs["noise"],budget,cancel)?;
    if frames[0].sources.len().checked_add(1)!=Some(noise.channels)||noise.samples!=samples{return Err("E_TYPE: actual independent stochastic excitation clocks".into());}
    let tolerance=number(&program["solveTolerance"])?;if tolerance<=0.||tolerance>=1.{return Err("E_TYPE: waveguide solve tolerance".into());}
    let mut output=Signal::zeros(1,samples,budget)?;let mut selected=0usize;
    let mut known=vec![0.;count];let mut direct=vec![0.;count];let mut incoming=vec![0.;count];
    let mut travelling=vec![0.;count];let mut retention=vec![0.;sections];let mut area=vec![0.;sections];
    let mut injection=vec![0.;count];
    let mut scattering=if instantaneous{vec![0.;matrix_count]}else{Vec::new()};let mut matrix=if instantaneous{vec![0.;matrix_count]}else{Vec::new()};
    for sample in 0..samples{
        while selected+1<frames.len()&&frames[selected+1].sample<=sample{selected+=1;}
        let left=&frames[selected];let right=&frames[(selected+1).min(frames.len()-1)];
        budget.charge(u64::try_from(count.checked_mul(48).and_then(|n|n.checked_add(left.harmonics.len().checked_mul(64)?))
            .and_then(|n|n.checked_add(left.sources.len().checked_mul(24)?)).ok_or("E_LIMIT: waveguide step work")?)?,cancel)?;
        let t=if left.sample==right.sample{0.}else{(sample-left.sample)as f64/(right.sample-left.sample)as f64};
        let interpolate=|a:f64,b:f64|a*(1.-t)+b*t;
        for section in 0..sections{area[section]=interpolate(left.areas[section],right.areas[section]);retention[section]=interpolate(left.retention[section],right.retention[section]);}
        let frequency=interpolate(left.frequency,right.frequency);phase=(phase+frequency/rate as f64).rem_euclid(1.);
        let tilt=interpolate(left.spectral_exponent,right.spectral_exponent);let mut excitation=0.;
        for(harmonic,(a,b))in left.harmonics.iter().zip(&right.harmonics).enumerate(){
            let order=(harmonic+1)as f64;if order*frequency>=rate as f64/2.{continue;}
            excitation+=interpolate(*a,*b)*libm::sin(std::f64::consts::TAU*order*phase)/libm::pow(order,tilt);
        }
        excitation*=interpolate(left.gain,right.gain);
        let legacy_turbulence=interpolate(left.noise_gain,right.noise_gain)*noise.value(0,sample);
        if !left.sources.is_empty(){vocal_excitation(&mut injection,left,right,&noise,sample,t,excitation);}
        let reflection=[interpolate(left.reflection[0],right.reflection[0]),interpolate(left.reflection[1],right.reflection[1])];
        let nasal=nasal_layout.map(|(oral,split)|(oral,split,interpolate(left.nasal_reflection.unwrap_or(0.),right.nasal_reflection.unwrap_or(0.))));
        for index in 0..count{
            let section=index%sections;direct[index]=0.;
            if integers[section]==0{direct[index]=coefficient[section];known[index]=prior_input[index]-coefficient[section]*prior_output[index];}
            else{let delayed=buffers[index][cursor[index]];
                known[index]=if fractions[section]>1e-14{coefficient[section]*delayed+prior_input[index]-coefficient[section]*prior_output[index]}else{delayed};
                prior_input[index]=delayed;prior_output[index]=known[index];}
        }
        if instantaneous{
            scattering.fill(0.);tract_links(&area,reflection,nasal,|row,col,gain|scattering[row*count+col]=gain);
            for row in 0..count{let loss=retention[row%sections];incoming[row]=0.;
                for column in 0..count{let value=scattering[row*count+column]*loss;incoming[row]+=value*known[column];matrix[row*count+column]=(if row==column{1.}else{0.})-value*direct[column];}}
            if left.sources.is_empty(){
                incoming[0]+=excitation*retention[0];incoming[left.noise_index]+=legacy_turbulence*retention[left.noise_index];
                incoming[sections+left.noise_index]-=legacy_turbulence*retention[left.noise_index];
            }else{for index in 0..count{incoming[index]+=injection[index]*retention[index%sections];}}
            dense_solve(&mut matrix,&mut incoming,count,tolerance,budget,cancel)?;
            for index in 0..count{travelling[index]=known[index]+direct[index]*incoming[index];}
        }else{
            travelling.copy_from_slice(&known);incoming.fill(0.);
            tract_links(&area,reflection,nasal,|row,col,gain|incoming[row]+=gain*travelling[col]);
            if left.sources.is_empty(){
                incoming[0]+=excitation;incoming[left.noise_index]+=legacy_turbulence;incoming[sections+left.noise_index]-=legacy_turbulence;
                for index in 0..count{incoming[index]*=retention[index%sections];}
            }else{for index in 0..count{incoming[index]=(incoming[index]+injection[index])*retention[index%sections];}}
        }
        let radiation=(1.+reflection[1])*travelling[oral-1]+
            nasal.map_or(0.,|(_,_,r)|(1.+r)*travelling[sections-1]);
        let radiated=radiation-radiation_prior;
        if !radiated.is_finite(){return Err("E_NUMERIC: nonfinite vocal radiation".into());}
        output.values[sample]=radiated;radiation_prior=radiation;
        for index in 0..count{let section=index%sections;if !incoming[index].is_finite(){return Err("E_NUMERIC: nonfinite waveguide state".into());}
            if integers[section]==0{prior_input[index]=incoming[index];prior_output[index]=travelling[index];}
            else{buffers[index][cursor[index]]=incoming[index];cursor[index]=(cursor[index]+1)%integers[section];}}
    }
    noise.release(budget);
    let state=json!({"phase":phase,"radiation":radiation_prior,"buffers":buffers,"cursor":cursor,"allpassInput":prior_input,
        "allpassOutput":prior_output,"nasalBranch":inputs["nasalBranch"],"delaysSamples":inputs["delaysSamples"],"sampleRate":rate,
        "noiseRouteIds":route_ids,"noiseRouteKinds":route_kinds});
    let measurement=json!({"method":"variable-area-travelling-wave-network","fractionalDelay":"first-order-Thiran",
        "instantaneousConstraintsSolved":instantaneous,"bandlimitedExcitation":true,"canonicalIdentityModelInKernel":false,
        "junctionLaw":"specific-acoustic-impedance/weighted-pressure-continuity","oralNasalCoupling":nasal_layout.is_some(),
        "independentNoiseSourceCount":frames[0].sources.len()});
    Ok((output,state,measurement))
}

#[cfg(test)]
mod future_vocal_passivity{
    use super::*;

    #[test]
    fn three_port_airway_is_pressure_continuous_and_preserves_area_weighted_power(){
        let areas=[3.,1.5,0.5];
        let incident=[0.35,-0.27,0.98];
        let mut outgoing=[0.;3];
        pressure_junction(&areas,&[0,1,2],&[0,1,2],|row,col,gain|outgoing[row]+=gain*incident[col]);
        let pressure=2.*(3.*0.35+1.5*(-0.27)+0.5*0.98)/5.;
        let old_energy=(0..3).map(|i|areas[i]*incident[i]*incident[i]).sum::<f64>();
        let new_energy=(0..3).map(|i|areas[i]*outgoing[i]*outgoing[i]).sum::<f64>();
        assert!((old_energy-new_energy).abs()<1e-14);
        for i in 0..3{assert!((incident[i]+outgoing[i]-pressure).abs()<1e-14);}
    }

    #[test]
    fn oral_and_nasal_radiation_arrive_on_independently_predicted_samples(){
        let n=12;
        // A unit excitation from the glottis reaches the branch at sample
        // two. The weighted pressure there is 2*2/(2+1+1)=1. The lip
        // and nostril share that pressure and have delays three and five.
        // The glottis and both terminations absorb their incident waves.
        let drive=|sample,gain|json!({"sample":sample,"areas":[2.,1.,1.],"retention":[1.,1.,1.],
            "reflection":[0.,0.],"nasalReflection":0.,"frequency":1000.,"gain":gain,
            "harmonics":[1.],"spectralExponent":0.,"noiseGain":0.,"noiseIndex":0});
        let inputs=json!({"sampleRate":4000,"samples":n,"delaysSamples":[2.,3.,5.],
            "nasalBranch":{"oralSectionCount":2,"afterOralSection":0},
            "frames":[drive(0,1.),drive(1,0.),drive(n-1,0.)],
            "noise":{"shape":[1,1,n],"values":vec![0.;n]}});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let(signal,retained,report)=waveguide(&inputs,&json!({"solveTolerance":1e-12}),&mut b,&cancel).unwrap();
        let expected=[0.,0.,0.,0.,0.,1.,-1.,1.,-1.,0.,0.,0.];
        for (observed,expected)in signal.values.iter().zip(expected){assert!((*observed-expected).abs()<1e-13);}
        assert_eq!(report["oralNasalCoupling"],json!(true));
        let mut changed=inputs;changed["nasalBranch"]["afterOralSection"]=json!(1);changed["state"]=retained;
        assert!(waveguide(&changed,&json!({"solveTolerance":1e-12}),&mut b,&cancel).is_err());
    }
    #[test]
    fn aspiration_frication_and_release_exercise_independent_excitation_paths(){
        let n=12;
        let drive=|sample|json!({"sample":sample,"areas":[2.,2.],"retention":[1.,1.],"reflection":[0.,0.],
            "frequency":1000.,"gain":0.,"harmonics":[1.],"spectralExponent":0.,"noiseGain":0.,"noiseIndex":1,
            "noiseSources":[{"id":"a","kind":"aspiration","location":0,"amplitude":1.},
                {"id":"f","kind":"frication","location":1,"amplitude":1.},{"id":"r","kind":"release","location":1,"amplitude":1.}]});
        let mut sources=vec![0.;n*4];sources[n]=1.;sources[2*n]=2.;sources[3*n+1]=3.;
        let inputs=json!({"sampleRate":4000,"samples":n,"delaysSamples":[2.,3.],"frames":[drive(0),drive(n-1)],
            "noise":{"shape":[1,4,n],"values":sources}});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        // Lip pressure arrivals: 2 at t3, 3 at t4, 1 at t5. The
        // corresponding separately reconstructed radiated signal differentiates it.
        let(signal,retained,report)=waveguide(&inputs,&json!({"solveTolerance":1e-12}),&mut b,&cancel).unwrap();
        assert_eq!(signal.values,vec![0.,0.,0.,2.,1.,-2.,-1.,0.,0.,0.,0.,0.]);
        assert_eq!(report["independentNoiseSourceCount"],3);
        assert_eq!(retained["noiseRouteIds"],json!(["a","f","r"]));
        let mut changed=inputs;changed["frames"][1]["noiseSources"][0]["id"]=json!("not-a");
        assert!(waveguide(&changed,&json!({"solveTolerance":1e-12}),&mut b,&cancel).is_err());
    }
}

#[path="owned_vocal_pitch.rs"]
mod vocal_pitch;

pub fn execute(program:&Value,inputs:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    if program["schema"]!="asterion.signal/1"||program["numericPolicy"]!="strict-reference-v1"{return Err("E_TYPE: owned numerical signal program".into());}
    let operation=program["operation"].as_str().ok_or("E_TYPE: actual signal operator")?;
    if operation=="measure-vocal-pitch"{return vocal_pitch::measure(program,inputs,budget,cancel);}
    if operation=="correct-vocal-pitch"{return vocal_correction::pitch(program,inputs,budget,cancel);}
    if operation=="splice-vocal-correction"{return vocal_splice::splice(program,inputs,budget,cancel);}
    if operation=="splice-sound-region"{return sound_splice::splice(program,inputs,budget,cancel);}
    if operation=="decompose-original-sound"{return music_decompose::separate(program,inputs,budget,cancel);}
    if matches!(operation,"sound-reference-window"|"sound-reference-pad"){
        let source=Signal::read(&inputs["signal"],budget,cancel)?;
        let rate=size(&inputs["sampleRate"])?;
        let window=&inputs["window"];
        let(start,end)=if window.is_null(){(0,source.samples)}else{(size(&window["startSample"])?,size(&window["endSample"])?)};
        let extent=end.checked_sub(start).filter(|n|*n>0&&end<=source.samples).ok_or("E_RANGE: exact original Sound sample window")?;
        if rate==0||extent>size(&program["maximumSamples"])?{return Err("E_LIMIT: admitted original Sound reference duration".into());}
        let(samples,channels)=if operation=="sound-reference-pad"{(size(&program["samples"])?,size(&program["channels"])?)}else{(extent,source.channels)};
        if extent>samples||channels==0||source.channels!=channels&&source.channels!=1{
            return Err("E_INCOMPATIBLE: actual Sound reference must fit the native codec clock and channel topology".into());
        }
        let mut output=Signal::zeros(channels,samples,budget)?;
        for ch in 0..channels{
            budget.charge(samples as u64,cancel)?;
            let input_ch=if source.channels==1{0}else{ch};
            output.values[ch*samples..ch*samples+extent].copy_from_slice(&source.values[input_ch*source.samples+start..input_ch*source.samples+end]);
        }
        let signal=output.output(budget)?;output.release(budget);drop(output);
        let source_channels=source.channels;source.release(budget);drop(source);
        return Ok(json!({"signal":signal,"sampleRate":rate,"clock":{"samples":samples,"rate":rate},"state":null,
            "measurement":{"startSample":start,"endSample":end,"lengthSamples":extent,"codecSamples":samples,
                "sourceChannels":source_channels,"outputChannels":channels,"zeroPadding":samples-extent,
                "clock":"explicit relative decoded-source sample clock"}}));
    }
    if operation=="graph-block"{return causal_graph::execute(program,inputs,budget,cancel);}
    if operation=="master-blocks"{return blocks::master(program,inputs,budget,cancel);}
    if operation=="music-fingerprint-observe"{return music_fingerprint::observe(program,inputs,budget,cancel);}
    if operation=="music-fingerprint-verify"{return music_fingerprint::verify(program,inputs,budget,cancel);}
    if operation=="music-observe-original"{return music_observation::observe(program,inputs,budget,cancel);}
    if operation=="music-observe-mix-levels"{return music_mix_fit::observe(program,inputs,budget,cancel);}
    if operation=="music-align-anchors"{return music_alignment::align(program,inputs,budget,cancel);}
    let rate=size(&inputs["sampleRate"])?;if rate==0{return Err("E_TYPE: positive native signal sample rate".into());}
    let mut state=Value::Null;let mut measurement=Value::Null;
    let output=if operation=="mix"{mix(inputs,budget,cancel)?}else if operation=="graph"{
        let(output,receipt)=signal_graph(inputs,program,budget,cancel)?;measurement=receipt;output
    }else if operation=="event-excitation"{
        let(signal,measure)=acoustics::excite(program,inputs,budget,cancel)?;measurement=measure;signal
    }else if operation=="modal"{
        let(output,memory,measure)=acoustics::modal(program,inputs,budget,cancel)?;state=memory;measurement=measure;output
    }else if operation=="room-impulse"{
        let(output,measure)=if inputs["room"]["schema"]=="asterion.acoustic-room-facets/1"{room_mesh::room(program,inputs,budget,cancel)?}else{acoustics::room(program,inputs,budget,cancel)?};measurement=measure;output
    }else if operation=="convolve-block"{
        let(output,memory,measure)=acoustics::convolve_block(program,inputs,budget,cancel)?;state=memory;measurement=measure;output
    }else if operation=="waveguide"{
        let(output,memory,measure)=waveguide(inputs,program,budget,cancel)?;state=memory;measurement=measure;output
    }else{
        let source=Signal::read(&inputs["signal"],budget,cancel)?;
        let output=match operation{
            "resample"=>resample(&source,size(&inputs["sourceRate"] )?,rate,size(&program["support"] )?,budget,cancel)?,
            "convolve"=>{let impulse=Signal::read(&inputs["impulse"],budget,cancel)?;let output=convolve(&source,&impulse,size(&program["block"] )?,budget,cancel)?;impulse.release(budget);output},
            "biquad"=>{let(output,memory)=biquad(&source,&inputs["coefficients"],&inputs["state"],budget,cancel)?;state=memory;output},
            "gain"=>{let gain=number(&inputs["gain"])?;let mut output=Signal::zeros(source.channels,source.samples,budget)?;
                for(value,original)in output.values.iter_mut().zip(&source.values){*value=*original*gain;}output},
            "master-gain"=>{
                let factor=size(&program["oversampling"])?;if factor<2{return Err("E_TYPE: declared true-peak oversampling".into());}
                let support=size(&program["support"])?;let high=resample(&source,rate,rate.checked_mul(factor).ok_or("E_LIMIT: oversampled clock")?,support,budget,cancel)?;
                let mut peak=high.values.iter().map(|v|v.abs()).fold(0.,f64::max);let mix_peak=peak;high.release(budget);
                if let Some(references)=inputs["references"].as_array(){for reference in references{
                    let reference=Signal::read(reference,budget,cancel)?;
                    let high=resample(&reference,rate,rate.checked_mul(factor).ok_or("E_LIMIT: oversampled clock")?,support,budget,cancel)?;
                    peak=high.values.iter().map(|v|v.abs()).fold(peak,f64::max);high.release(budget);reference.release(budget);
                }}
                let ceiling=number(&inputs["ceiling"])?;if ceiling<=0.||ceiling>1.{return Err("E_TYPE: native mastered ceiling".into());}
                let gain=if peak>ceiling{ceiling/peak}else{1.};let mut output=Signal::zeros(source.channels,source.samples,budget)?;
                for(value,original)in output.values.iter_mut().zip(&source.values){*value=*original*gain;}
                measurement=json!({"method":"windowed-sinc","support":support,"oversampling":factor,"boundary":"zero","before":mix_peak,"after":mix_peak*gain,"maximumRetainedStemOrMixPeak":peak,
                    "masterGain":gain,"independentStandardValidation":"pending"});output
            },
            _=>return Err("E_UNSUPPORTED: declared generic signal operator".into()),
        };source.release(budget);output
    };
    let value=output.output(budget)?;Ok(json!({"signal":value,"sampleRate":rate,"clock":{"start":{"numerator":0,"denominator":1},"samples":output.samples,"rate":rate},
        "state":state,"measurement":measurement}))
}

#[cfg(test)]
mod future_sound_reference{
    use super::*;
    #[test]
    fn exact_original_window_is_selected_before_mono_replication_and_padding()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,100_000);
        let input=json!({"signal":{"shape":[1,1,6],"values":[0.0,0.2,-0.5,0.75,0.1,0.3]},
            "sampleRate":16000,"window":{"startSample":1,"endSample":4}});
        let select=json!({"schema":"asterion.signal/1","numericPolicy":"strict-reference-v1","operation":"sound-reference-window","maximumSamples":6});
        let selected=execute(&select,&input,&mut budget,&cancel)?;
        let pad=json!({"schema":"asterion.signal/1","numericPolicy":"strict-reference-v1","operation":"sound-reference-pad",
            "maximumSamples":4,"samples":4,"channels":2});
        let actual=execute(&pad,&json!({"signal":selected["signal"],"sampleRate":16000,"window":null}),&mut budget,&cancel)?;
        assert_eq!(actual["signal"]["shape"],json!([1,2,4]));
        assert_eq!(actual["signal"]["values"],json!([0.2,-0.5,0.75,0.0,0.2,-0.5,0.75,0.0]));
        assert_eq!(actual["measurement"]["zeroPadding"],1);
        Ok(())
    }
}
