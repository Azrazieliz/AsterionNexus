//! Causal, resumable signal graphs with real delayed feedback and processor
//! memory. The file owns all topology, coefficients, controls and stability
//! weights. This numerical executor owns no musical or acoustic policy.
use super::{amount,graph_field_set,graph_id,graph_layout,number,size,Signal};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

fn checked(left:usize,right:usize)->Result<usize>{left.checked_mul(right).ok_or_else(||"E_LIMIT: signal graph extent".into())}
fn reserve_values(count:usize,b:&mut Budget)->Result<()>{b.reserve(amount(count,std::mem::size_of::<Value>()+16)?)}
fn finite(value:f64)->Result<f64>{if value.is_finite(){Ok(value)}else{Err("E_NUMERIC: finite causal graph trajectory required".into())}}
fn vector(value:&Value,count:usize)->Result<Vec<f64>>{
    value.as_array().filter(|v|v.len()==count).ok_or("E_TYPE: exact retained signal state extent")?.iter().map(number).collect()
}
fn digest_piece(hash:&mut Sha256,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let(native,encoded)=crate::native_program::canonical_extent(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let scratch=native.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: signal binding scratch")?;
    b.reserve(scratch)?;let result=(||->Result<()>{b.charge(native.checked_add(encoded).ok_or("E_LIMIT: signal binding work")?,c)?;
        let bytes=crate::operative::canonical(value)?;if bytes.len()as u64>encoded{return Err("E_INVARIANT: signal binding extent".into());}
        hash.update((bytes.len()as u64).to_le_bytes());hash.update(bytes);Ok(())})();b.release(scratch);result
}

#[derive(Clone,Copy,PartialEq)]enum Port{Signal,Alternate,Sidechain}
struct Edge{from:usize,port:Port,delay:usize,matrix:Vec<f64>,gain:f64,memory:Vec<f64>,cursor:usize}
enum Effect{
    Sum,
    Biquad{feed:[f64;3],feedback:[f64;3],z1:Vec<f64>,z2:Vec<f64>,bound:f64},
    Tanh{drive:f64,ceiling:f64,factor:usize,taps:Vec<f64>,history:Vec<f64>,cursor:usize,previous:Vec<f64>},
    Compressor{threshold:f64,ratio:f64,attack:f64,release:f64,makeup:f64,envelope:f64,sidechain:bool},
    Switch{threshold:f64,retention:f64,position:f64,sidechain:bool},
}
impl Effect{
    fn memory_values(&self)->usize{match self{Self::Sum=>0,Self::Biquad{z1,z2,..}=>z1.len()+z2.len(),
        Self::Tanh{history,previous,..}=>history.len()+previous.len()+1,Self::Compressor{..}|Self::Switch{..}=>1}}
    fn bound(&self)->Option<f64>{match self{Self::Sum=>Some(1.),Self::Biquad{bound,..}=>Some(*bound),
        Self::Tanh{drive,taps,..}=>Some(drive*taps.iter().map(|x|x.abs()).sum::<f64>()),_=>None}}
    fn memory(&self)->Value{match self{
        Self::Sum=>Value::Null,
        Self::Biquad{z1,z2,..}=>json!({"z1":z1,"z2":z2}),
        Self::Tanh{history,cursor,previous,..}=>json!({"history":history,"cursor":cursor,"previous":previous}),
        Self::Compressor{envelope,..}=>json!({"envelope":envelope}),
        Self::Switch{position,..}=>json!({"position":position}),
    }}
    fn tick(&mut self,signal:&[f64],alternate:&[f64],sidechain:&[f64],out:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(signal.len()as u64,c)?;
        match self{
            Self::Sum=>out.copy_from_slice(signal),
            Self::Biquad{feed,feedback,z1,z2,..}=>for ch in 0..signal.len(){b.charge(5,c)?;
                out[ch]=finite(feed[0]*signal[ch]+z1[ch])?;
                z1[ch]=finite(feed[1]*signal[ch]-feedback[1]*out[ch]+z2[ch])?;z2[ch]=finite(feed[2]*signal[ch]-feedback[2]*out[ch])?;
            },
            Self::Tanh{drive,ceiling,factor,taps,history,cursor,previous}=>{
                for step in 1..=*factor{
                    for ch in 0..signal.len(){b.charge((taps.len()+4)as u64,c)?;
                        let input=previous[ch]+(signal[ch]-previous[ch])*(step as f64/ *factor as f64);
                        history[ch*taps.len()+*cursor]=finite(*ceiling*libm::tanh(finite(input* *drive/ *ceiling)?))?;
                        if step==*factor{let mut value=0.;for(tap,weight)in taps.iter().enumerate(){value+=weight*history[ch*taps.len()+(*cursor+taps.len()-tap)%taps.len()];}
                            out[ch]=finite(value)?;}
                    }*cursor=(*cursor+1)%taps.len();
                }previous.copy_from_slice(signal);
            },
            Self::Compressor{threshold,ratio,attack,release,makeup,envelope,sidechain:external}=>{
                let detector=if *external{sidechain}else{signal};let level=detector.iter().map(|x|x.abs()).fold(0.,f64::max);
                let retention=if level>*envelope{*attack}else{*release};*envelope=finite(retention* *envelope+(1.-retention)*level)?;
                let gain=if *envelope>*threshold{*makeup*libm::pow(*envelope/ *threshold,1./ *ratio-1.)}else{*makeup};
                for(ch,sample)in signal.iter().enumerate(){out[ch]=finite(sample*gain)?;}
            },
            Self::Switch{threshold,retention,position,sidechain:external}=>{
                let detector=if *external{sidechain}else{signal};let level=detector.iter().map(|x|x.abs()).fold(0.,f64::max);
                let target=if level>=*threshold{1.}else{0.};*position=finite(*retention* *position+(1.-*retention)*target)?;
                for ch in 0..signal.len(){out[ch]=finite(signal[ch]* *position+alternate[ch]*(1.-*position))?;}
            },
        }Ok(())
    }
}
struct Node{id:String,channels:usize,edges:Vec<Edge>,effect:Effect}

fn coefficient_bound(feed:[f64;3],feedback:[f64;3],steps:usize,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    // Bound the complete impulse response, including the infinite stable tail.
    // Stable 2x2 companion powers eventually contract in this induced norm;
    // an exhausted search stays explicitly uncertified for feedback admission.
    let a=[[-feedback[1],-feedback[2]],[1.,0.]];let mut power:[[f64;2];2]=[[1.,0.],[0.,1.]];let mut sum=0.;
    for _ in 0..steps{b.charge(16,c)?;let norm=power.iter().map(|row|row[0].abs()+row[1].abs()).fold(0.,f64::max);
        if norm<1.-64.*f64::EPSILON{
            let h0=feed[0];let h1=feed[1]-feedback[1]*h0;let h2=feed[2]-feedback[1]*h1-feedback[2]*h0;
            return finite((h0.abs()+h1.abs()+h2.abs().max(h1.abs())*sum/(1.-norm))*(1.+256.*f64::EPSILON));
        }sum=finite(sum+norm)?;
        let mut next=[[0.;2];2];for i in 0..2{for j in 0..2{next[i][j]=finite(power[i][0]*a[0][j]+power[i][1]*a[1][j])?;}}power=next;
    }Ok(f64::INFINITY)
}
fn effect(value:&Value,state:&Value,channels:usize,rate:usize,p:&Value,b:&mut Budget,c:&AtomicBool)->Result<Effect>{
    let read=|name:&str|number(&value[name]);let kind=graph_id(&value["kind"])?;
    let retention=|seconds:f64|->Result<f64>{if seconds<0.{return Err("E_RANGE: causal processor time".into());}
        Ok(if seconds==0.{0.}else{libm::exp(-1./(rate as f64*seconds))})};
    match kind{
        "sum"=>{graph_field_set(value,&["kind"])?;if !state.is_null(){return Err("E_STATE: sum has no processor memory".into());}Ok(Effect::Sum)},
        "biquad"=>{
            graph_field_set(value,&["kind","coefficients"])?;let a=vector(&value["coefficients"]["a"],3)?;let raw=vector(&value["coefficients"]["b"],3)?;
            if a[0]==0.{return Err("E_RANGE: nonzero biquad normalization".into());}
            let feed=[finite(raw[0]/a[0])?,finite(raw[1]/a[0])?,finite(raw[2]/a[0])?];let feedback=[1.,finite(a[1]/a[0])?,finite(a[2]/a[0])?];
            if feedback[2].abs()>=1.||1.+feedback[1]+feedback[2]<=0.||1.-feedback[1]+feedback[2]<=0.{return Err("E_UNSTABLE: causal biquad poles".into());}
            b.reserve(amount(channels,16)?)?;let(z1,z2)=if state.is_null(){(vec![0.;channels],vec![0.;channels])}else{
                graph_field_set(state,&["z1","z2"])?;(vector(&state["z1"],channels)?,vector(&state["z2"],channels)?)};
            let bound=coefficient_bound(feed,feedback,size(&p["maximumStabilityIterations"] )?,b,c)?;
            Ok(Effect::Biquad{feed,feedback,z1,z2,bound})
        },
        "tanh"=>{
            graph_field_set(value,&["kind","drive","ceiling","oversampling","lowpass"])?;
            let drive=read("drive")?;let ceiling=read("ceiling")?;let factor=size(&value["oversampling"])?;
            let raw=value["lowpass"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual nonlinear reconstruction filter")?;
            if drive<=0.||ceiling<=0.||factor<2||factor>size(&p["maximumOversampling"])?||raw.len()>size(&p["maximumFirTaps"])?||raw.len()%2!=1||
                (raw.len()-1)%(factor*2)!=0{return Err("E_SCOPE: explicit oversampled nonlinear operator and integral causal filter latency".into());}
            b.reserve(amount(raw.len(),8)?)?;let taps=raw.iter().map(number).collect::<Result<Vec<_>>>()?;
            let sum=taps.iter().sum::<f64>();let tolerance=number(&p["coefficientTolerance"])?;
            if (sum-1.).abs()>tolerance||taps.iter().zip(taps.iter().rev()).any(|(a,b)|(a-b).abs()>tolerance){return Err("E_RANGE: normalized symmetric nonlinear antialias filter".into());}
            let count=checked(channels,taps.len())?;b.reserve(amount(count.checked_add(channels).ok_or("E_LIMIT: nonlinear memory")?,8)?)?;
            let(history,cursor,previous)=if state.is_null(){(vec![0.;count],0,vec![0.;channels])}else{
                graph_field_set(state,&["history","cursor","previous"])?;(vector(&state["history"],count)?,size(&state["cursor"] )?,vector(&state["previous"],channels)?)};
            if cursor>=taps.len(){return Err("E_STATE: actual nonlinear filter cursor".into());}
            Ok(Effect::Tanh{drive,ceiling,factor,taps,history,cursor,previous})
        },
        "compressor"=>{
            graph_field_set(value,&["kind","threshold","ratio","attackSeconds","releaseSeconds","makeupGain","sidechain"])?;
            let threshold=read("threshold")?;let ratio=read("ratio")?;let makeup=read("makeupGain")?;
            if threshold<=0.||ratio<1.||makeup<0.{return Err("E_RANGE: actual dynamics parameters".into());}
            let envelope=if state.is_null(){0.}else{graph_field_set(state,&["envelope"])?;number(&state["envelope"])?};
            if envelope<0.{return Err("E_STATE: nonnegative detector memory".into());}
            Ok(Effect::Compressor{threshold,ratio,attack:retention(read("attackSeconds")?)?,release:retention(read("releaseSeconds")?)?,makeup,envelope,
                sidechain:value["sidechain"].as_bool().ok_or("E_TYPE: explicit dynamics detector")?})
        },
        "switch"=>{
            graph_field_set(value,&["kind","threshold","transitionSeconds","sidechain"])?;let threshold=read("threshold")?;
            let position=if state.is_null(){0.}else{graph_field_set(state,&["position"])?;number(&state["position"])?};
            if threshold<0.||!(0.0..=1.0).contains(&position){return Err("E_RANGE: actual conditional signal branch".into());}
            Ok(Effect::Switch{threshold,retention:retention(read("transitionSeconds")?)?,position,
                sidechain:value["sidechain"].as_bool().ok_or("E_TYPE: explicit conditional detector")?})
        },
        _=>Err("E_UNSUPPORTED: actual causal signal processor".into()),
    }
}

fn automation(points:&Value,sample:u64,rate:usize)->Result<f64>{
    let points=points.as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: source gain controls")?;
    let mut previous=None;let mut result=None;let position=sample as f64/rate as f64;
    for point in points{let time=super::time(&point["time"])?;let gain=number(&point["gain"])?;
        if time<0.||gain<0.||previous.is_some_and(|(before,_)|time<=before){return Err("E_RANGE: strictly ordered source automation".into());}
        if result.is_none(){match previous{None if position<=time=>result=Some(gain),Some((before,value))if position<=time=>{
            let alpha=(position-before)/(time-before);result=Some(value*(1.-alpha)+gain*alpha);},_=>{}}}previous=Some((time,gain));
    }finite(result.unwrap_or(previous.ok_or("E_TYPE: actual gain field")?.1))
}

pub(super) fn execute(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let graph=&inputs["graph"];graph_field_set(graph,&["schema","sampleRate","channelLayout","nodes","output","feedbackWeights","tailSamples"])?;
    let rate=size(&inputs["sampleRate"])?;let samples=size(&inputs["samples"])?;let offset=inputs["sampleOffset"].as_u64().ok_or("E_TYPE: absolute graph sample offset")?;
    let max_nodes=size(&program["maximumNodes"])?;let max_edges=size(&program["maximumEdges"])?;
    let max_samples=size(&program["maximumSamples"])?;let max_delay=size(&program["maximumDelaySamples"])?;
    let tolerance=number(&program["coefficientTolerance"])?;let margin=number(&program["stabilityMargin"])?;
    let end=offset.checked_add(samples as u64).filter(|v|*v<=program["maximumTotalSamples"].as_u64().unwrap_or(0)).ok_or("E_BUDGET: complete graph clock")?;
    if graph["schema"]!="asterion.signal-graph/2"||rate==0||size(&graph["sampleRate"])?!=rate||samples==0||samples>max_samples||
        !(0.0..1.0).contains(&tolerance)||tolerance==0.||!(0.0..1.0).contains(&margin)||margin==0.{return Err("E_TYPE: actual bounded causal signal graph policy".into());}
    if graph["tailSamples"].as_u64().is_none_or(|v|v>program["maximumTotalSamples"].as_u64().unwrap_or(0)){return Err("E_RANGE: exact authored causal response tail".into());}
    let channels=graph_layout(&graph["channelLayout"])?;
    let raw_nodes=graph["nodes"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_nodes).ok_or("E_BUDGET: actual signal node population")?;
    let stems=inputs["stems"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_nodes).ok_or("E_BUDGET: actual signal source population")?;
    let count=stems.len().checked_add(raw_nodes.len()).ok_or("E_LIMIT: graph population")?;
    b.reserve(amount(count,16384)?)?;
    let mut ids=BTreeMap::new();let mut extents=Vec::with_capacity(count);let mut topology=Vec::new();let mut signals=Vec::new();
    for stem in stems{graph_field_set(stem,&["id","signal","gain"])?;let id=graph_id(&stem["id"])?;
        let signal=Signal::read(&stem["signal"],b,c)?;if !(1..=8).contains(&signal.channels)||signal.samples>samples||ids.insert(id,extents.len()).is_some(){return Err("E_TYPE: distinct aligned graph sources".into());}
        if stem["gain"].as_array().is_none_or(|v|v.is_empty()||v.len()>size(&program["maximumControlPoints"]).unwrap_or(0)){return Err("E_BUDGET: actual source control population".into());}
        let control_memory=crate::native_program::value_bytes(&stem["gain"],b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(control_memory)?;
        topology.push(json!({"id":id,"channels":signal.channels,"gain":stem["gain"]}));extents.push(signal.channels);signals.push(signal);
    }
    for node in raw_nodes{graph_field_set(node,&["id","channels","inputs","effect"])?;let id=graph_id(&node["id"])?;let extent=size(&node["channels"])?;
        if !(1..=8).contains(&extent)||ids.insert(id,extents.len()).is_some(){return Err("E_TYPE: distinct causal processor identities".into());}extents.push(extent);
    }
    let final_index=*ids.get(graph_id(&graph["output"])?).ok_or("E_IDENTITY: declared graph output")?;
    if final_index<stems.len()||extents[final_index]!=channels{return Err("E_TYPE: actual processor output channel layout".into());}
    let mut hash=Sha256::new();hash.update(b"asterion-causal-signal-state-v1\0");digest_piece(&mut hash,program,b,c)?;digest_piece(&mut hash,graph,b,c)?;
    reserve_values(checked(topology.len(),4)?,b)?;digest_piece(&mut hash,&json!(topology),b,c)?;let identity=format!("{:x}",hash.finalize());
    let state=&inputs["state"];if state.is_null(){if offset!=0{return Err("E_STATE: a nonzero graph offset needs its exact earlier processor state".into());}}
    else{graph_field_set(state,&["schema","binding","nextSample","nodes"])?;
        if state["schema"]!="asterion.signal-graph-state/1"||state["binding"]!=identity||state["nextSample"].as_u64()!=Some(offset)||
            state["nodes"].as_array().is_none_or(|v|v.len()!=raw_nodes.len()){return Err("E_STATE: graph topology, controls or continuous clock changed".into());}}
    let mut nodes=Vec::with_capacity(raw_nodes.len());let mut total_edges=0usize;let mut delay_values=0usize;
    let reach_count=checked(raw_nodes.len(),raw_nodes.len())?;b.reserve(amount(reach_count,1)?)?;let mut reach=vec![false;reach_count];
    let mut outgoing=vec![Vec::<usize>::new();count];let mut indegree=vec![0usize;raw_nodes.len()];
    for(index,raw)in raw_nodes.iter().enumerate(){b.charge(1,c)?;let node_index=stems.len()+index;let extent=extents[node_index];let id=graph_id(&raw["id"])?;
        let saved=if state.is_null(){&Value::Null}else{&state["nodes"][index]};if !saved.is_null(){graph_field_set(saved,&["id","effect","edges"])?;if saved["id"]!=id{return Err("E_STATE: exact processor identity".into());}}
        let raw_edges=raw["inputs"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: causal processor inputs")?;
        total_edges=total_edges.checked_add(raw_edges.len()).filter(|v|*v<=max_edges).ok_or("E_BUDGET: complete causal edge extent")?;
        b.reserve(amount(raw_edges.len(),std::mem::size_of::<Edge>()+64)?)?;
        if !saved.is_null()&&saved["edges"].as_array().is_none_or(|v|v.len()!=raw_edges.len()){return Err("E_STATE: exact retained edge incidence".into());}
        let mut edges=Vec::with_capacity(raw_edges.len());let mut has_signal=false;let mut has_sidechain=false;let mut has_alternate=false;
        for(ordinal,edge)in raw_edges.iter().enumerate(){graph_field_set(edge,&["from","port","delaySamples","matrix","gain"])?;let from=*ids.get(graph_id(&edge["from"])?).ok_or("E_IDENTITY: actual causal edge source")?;
            let port=match edge["port"].as_str(){Some("signal")=>{has_signal=true;Port::Signal},Some("alternate")=>{has_alternate=true;Port::Alternate},Some("sidechain")=>{has_sidechain=true;Port::Sidechain},_=>return Err("E_TYPE: actual signal input port".into())};
            let delay=size(&edge["delaySamples"])?;let gain=number(&edge["gain"])?;if delay>max_delay{return Err("E_BUDGET: explicit delayed feedback extent".into());}
            let matrix_count=checked(extent,extents[from])?;b.reserve(amount(matrix_count,8)?)?;let mut matrix=Vec::with_capacity(matrix_count);
            b.charge(matrix_count as u64,c)?;
            for row in edge["matrix"].as_array().filter(|v|v.len()==extent).ok_or("E_TYPE: exact processor output matrix")?{matrix.extend(vector(row,extents[from])?);}
            let memory_count=checked(delay,extents[from])?;delay_values=delay_values.checked_add(memory_count).filter(|v|*v<=max_delay).ok_or("E_BUDGET: aggregate retained delay samples")?;
            b.charge(memory_count as u64,c)?;
            b.reserve(amount(memory_count,8)?)?;let prior=if saved.is_null(){&Value::Null}else{&saved["edges"][ordinal]};
            let(memory,cursor)=if prior.is_null(){(vec![0.;memory_count],0)}else{graph_field_set(prior,&["memory","cursor"])?;(vector(&prior["memory"],memory_count)?,size(&prior["cursor"] )?)};
            if delay==0&&cursor!=0||delay>0&&cursor>=delay{return Err("E_STATE: causal delay cursor".into());}
            if from>=stems.len(){reach[(from-stems.len())*raw_nodes.len()+index]=true;if delay==0{indegree[index]+=1;outgoing[from].push(index);}}
            edges.push(Edge{from,port,delay,matrix,gain,memory,cursor});
        }
        let processor=effect(&raw["effect"],&saved["effect"],extent,rate,program,b,c)?;
        b.charge(processor.memory_values()as u64,c)?;
        let sidechain=matches!(&processor,Effect::Compressor{sidechain:true,..}|Effect::Switch{sidechain:true,..});
        if !has_signal||has_sidechain!=sidechain||has_alternate!=matches!(&processor,Effect::Switch{..}){return Err("E_SCOPE: every actual signal port belongs to its processor".into());}
        nodes.push(Node{id:id.into(),channels:extent,edges,effect:processor});
    }
    // Kahn order admits delayed cycles while rejecting every zero-delay loop.
    let mut order=Vec::with_capacity(nodes.len());let mut ready=Vec::new();for(i,n)in indegree.iter().enumerate(){if *n==0{ready.push(i);}}
    while let Some(index)=ready.pop(){order.push(index);for target in &outgoing[stems.len()+index]{b.charge(1,c)?;indegree[*target]-=1;if indegree[*target]==0{ready.push(*target);}}}
    if order.len()!=nodes.len(){return Err("E_CAUSALITY: zero-delay signal cycle".into());}
    for pivot in 0..nodes.len(){b.charge(nodes.len()as u64,c)?;for from in 0..nodes.len(){if reach[from*nodes.len()+pivot]{for to in 0..nodes.len(){b.charge(1,c)?;reach[from*nodes.len()+to]|=reach[pivot*nodes.len()+to];}}}}
    // Every source/processor must contribute to the output, including detector
    // and delayed paths. Dead learned branches are not counted as production.
    for index in 0..nodes.len(){if stems.len()+index!=final_index&&!reach[index*nodes.len()+final_index-stems.len()]{return Err("E_SCOPE: disconnected causal processor".into());}}
    for source in 0..stems.len(){if !nodes.iter().any(|node|node.edges.iter().any(|edge|edge.from==source)){return Err("E_SCOPE: disconnected actual source".into());}}
    let weights=graph["feedbackWeights"].as_array().filter(|v|v.len()==nodes.len()).ok_or("E_TYPE: actual feedback norm weights")?;let mut weight=vec![0.;nodes.len()];
    for entry in weights{graph_field_set(entry,&["id","weight"])?;let index=*ids.get(graph_id(&entry["id"])?).ok_or("E_IDENTITY: feedback weight")?;
        let value=number(&entry["weight"])?;if index<stems.len()||value<=0.||weight[index-stems.len()]!=0.{return Err("E_TYPE: distinct positive feedback norm weights".into());}weight[index-stems.len()]=value;}
    let mut loop_bounds=Vec::new();for index in 0..nodes.len(){if !reach[index*nodes.len()+index]{continue;}
        let bound=nodes[index].effect.bound().filter(|x|x.is_finite()).ok_or("E_STABILITY: this conditional or stateful operator has no admitted contraction bound for feedback")?;
        let mut sum=0.;for edge in &nodes[index].edges{if edge.from<stems.len(){continue;}let from=edge.from-stems.len();if !reach[index*nodes.len()+from]{continue;}
            if edge.port!=Port::Signal{return Err("E_STABILITY: feedback detector coupling needs its own proved state bound".into());}
            let norm=edge.matrix.chunks(extents[edge.from]).map(|row|row.iter().map(|x|x.abs()).sum::<f64>()).fold(0.,f64::max);
            sum=finite(sum+norm*edge.gain.abs()*weight[from]/weight[index])?;
        }let actual=finite(bound*sum)?;if actual>=1.-margin{return Err("E_UNSTABLE: actual delayed-loop small-gain bound".into());}
        loop_bounds.push(json!({"node":nodes[index].id,"weightedLoopGain":actual,"requiredBelow":1.-margin}));
    }
    let scratch=checked(count,8)?;b.reserve(amount(scratch,8)?)?;let mut current=vec![[0.;8];count];
    let mut output=Signal::zeros(channels,samples,b)?;let mut peak=0f64;
    for frame in 0..samples{
        b.charge(count as u64,c)?;for(index,signal)in signals.iter().enumerate(){let controls=&stems[index]["gain"];b.charge(controls.as_array().map_or(0,|v|v.len())as u64,c)?;
            let gain=automation(controls,offset+frame as u64,rate)?;for ch in 0..signal.channels{current[index][ch]=if frame<signal.samples{finite(signal.value(ch,frame)*gain)?}else{0.};}}
        for index in &order{let node=&mut nodes[*index];let mut signal=[0.;8];let mut alternate=[0.;8];let mut sidechain=[0.;8];
            for edge in &node.edges{let target=match edge.port{Port::Signal=>&mut signal,Port::Alternate=>&mut alternate,Port::Sidechain=>&mut sidechain};
                for ch in 0..node.channels{b.charge(extents[edge.from]as u64,c)?;let mut value=0.;for from in 0..extents[edge.from]{let sample=if edge.delay==0{current[edge.from][from]}else{edge.memory[from*edge.delay+edge.cursor]};
                    value+=sample*edge.matrix[ch*extents[edge.from]+from];}target[ch]=finite(target[ch]+edge.gain*value)?;}}
            node.effect.tick(&signal[..node.channels],&alternate[..node.channels],&sidechain[..node.channels],&mut current[stems.len()+*index][..node.channels],b,c)?;
        }
        for node in &mut nodes{for edge in &mut node.edges{if edge.delay>0{b.charge(extents[edge.from]as u64,c)?;for ch in 0..extents[edge.from]{edge.memory[ch*edge.delay+edge.cursor]=current[edge.from][ch];}edge.cursor=(edge.cursor+1)%edge.delay;}}}
        for ch in 0..channels{let value=current[final_index][ch];peak=peak.max(value.abs());output.values[ch*samples+frame]=value;}
    }
    let processor_values=nodes.iter().try_fold(0usize,|sum,node|sum.checked_add(node.effect.memory_values()).ok_or("E_LIMIT: processor memory extent"))?;
    let retained_count=delay_values.checked_add(checked(nodes.len(),32)?).and_then(|n|n.checked_add(processor_values)).and_then(|n|n.checked_add(total_edges.checked_mul(8)?)).ok_or("E_LIMIT: retained processor output")?;reserve_values(retained_count,b)?;
    b.charge(retained_count as u64,c)?;
    let memories=nodes.iter().map(|node|json!({"id":node.id,"effect":node.effect.memory(),"edges":node.edges.iter().map(|edge|
        json!({"memory":edge.memory,"cursor":edge.cursor})).collect::<Vec<_>>()})).collect::<Vec<_>>();
    let state=json!({"schema":"asterion.signal-graph-state/1","binding":identity,"nextSample":end,"nodes":memories});
    let result=output.output(b)?;
    Ok(json!({"signal":result,"sampleRate":rate,"clock":{"start":{"numerator":offset,"denominator":rate},"samples":samples,"rate":rate},"state":state,
        "measurement":{"schema":"asterion.causal-signal-block/1","startSample":offset,"endSample":end,"samplePeak":peak,
            "channelLayout":graph["channelLayout"],"zeroDelayAcyclic":true,"delayedLoopBounds":loop_bounds,
            "sourceGainAppliedOnce":true,"stateContinuesExactly":true,"empiricalAntialiasAndAcousticAcceptance":"pending"}}))
}

#[cfg(test)]mod tests{
    use super::*;
    fn policy()->Value{json!({"schema":"asterion.signal/1","operation":"graph-block","numericPolicy":"strict-reference-v1",
        "maximumNodes":16,"maximumEdges":32,"maximumSamples":1024,"maximumTotalSamples":4096,"maximumDelaySamples":512,
        "maximumFirTaps":65,"maximumOversampling":8,"maximumStabilityIterations":128,"maximumControlPoints":16,
        "coefficientTolerance":1e-10,"stabilityMargin":1e-8})}
    fn edge(from:&str,port:&str,delay:usize,gain:f64)->Value{json!({"from":from,"port":port,"delaySamples":delay,"matrix":[[1.]],"gain":gain})}
    fn source(id:&str,values:&[f64])->Value{json!({"id":id,"signal":{"shape":[1,1,values.len()],"values":values},"gain":[{"time":0.,"gain":1.}]})}
    fn graph(effect:Value,edges:Vec<Value>)->Value{json!({"schema":"asterion.signal-graph/2","sampleRate":48000,"channelLayout":["M"],
        "nodes":[{"id":"bus","channels":1,"inputs":edges,"effect":effect}],"output":"bus","feedbackWeights":[{"id":"bus","weight":1.}],"tailSamples":0})}
    fn run(graph:Value,stems:Vec<Value>,samples:usize,offset:u64,state:Value)->Result<Value>{
        let mut budget=Budget::new(1<<28,100_000_000);execute(&policy(),&json!({"graph":graph,"stems":stems,"samples":samples,
            "sampleRate":48000,"sampleOffset":offset,"state":state}),&mut budget,&AtomicBool::new(false))
    }
    #[test]fn delayed_feedback_is_actual_continuous_recurrence()->Result<()>{
        let g=graph(json!({"kind":"sum"}),vec![edge("x","signal",0,1.),edge("bus","signal",1,0.5)]);
        let whole=run(g.clone(),vec![source("x",&[1.,0.,0.,0.,0.,0.])],6,0,Value::Null)?;
        assert_eq!(whole["signal"]["values"],json!([1.,0.5,0.25,0.125,0.0625,0.03125]));
        let first=run(g.clone(),vec![source("x",&[1.,0.,0.])],3,0,Value::Null)?;
        let last=run(g,vec![source("x",&[0.,0.,0.])],3,3,first["state"].clone())?;
        assert_eq!(last["signal"]["values"],json!([0.125,0.0625,0.03125]));assert_eq!(last["state"],whole["state"]);Ok(())
    }
    #[test]fn actual_state_cannot_move_to_changed_graph_or_clock()->Result<()>{
        let mut g=graph(json!({"kind":"sum"}),vec![edge("x","signal",0,1.),edge("bus","signal",1,0.5)]);
        let first=run(g.clone(),vec![source("x",&[1.])],1,0,Value::Null)?;
        assert!(run(g.clone(),vec![source("x",&[0.])],1,2,first["state"].clone()).is_err());
        g["nodes"][0]["inputs"][1]["gain"]=json!(0.25);
        assert!(run(g,vec![source("x",&[0.])],1,1,first["state"].clone()).is_err());Ok(())
    }
    #[test]fn zero_delay_and_unstable_feedback_are_rejected(){
        for(delay,gain)in[(0,0.5),(1,1.01)]{let g=graph(json!({"kind":"sum"}),vec![edge("x","signal",0,1.),edge("bus","signal",delay,gain)]);
            assert!(run(g,vec![source("x",&[1.,0.])],2,0,Value::Null).is_err());}
    }
    #[test]fn actual_sidechain_controls_compression()->Result<()>{
        let g=graph(json!({"kind":"compressor","threshold":0.5,"ratio":2.,"attackSeconds":0.,"releaseSeconds":0.,"makeupGain":1.,"sidechain":true}),
            vec![edge("x","signal",0,1.),edge("control","sidechain",0,1.)]);
        let result=run(g,vec![source("x",&[1.,1.]),source("control",&[0.,1.])],2,0,Value::Null)?;
        assert_eq!(result["signal"]["values"][0],1.);assert!((number(&result["signal"]["values"][1])?-libm::sqrt(0.5)).abs()<1e-14);Ok(())
    }
    #[test]fn nonlinear_filter_and_detector_memory_survive_block_boundaries()->Result<()>{
        for effect in [json!({"kind":"tanh","drive":3.,"ceiling":0.8,"oversampling":2,"lowpass":[0.125,0.25,0.25,0.25,0.125]}),
            json!({"kind":"biquad","coefficients":{"a":[1.,-0.5,0.],"b":[0.5,0.,0.]}}),
            json!({"kind":"compressor","threshold":0.4,"ratio":3.,"attackSeconds":0.001,"releaseSeconds":0.02,"makeupGain":1.,"sidechain":false})]{
            let g=graph(effect,vec![edge("x","signal",0,1.)]);let whole=run(g.clone(),vec![source("x",&[1.,-0.5,0.2,0.,0.9,-1.])],6,0,Value::Null)?;
            let first=run(g.clone(),vec![source("x",&[1.,-0.5,0.2])],3,0,Value::Null)?;let last=run(g,vec![source("x",&[0.,0.9,-1.])],3,3,first["state"].clone())?;
            assert_eq!(last["signal"]["values"],Value::Array(whole["signal"]["values"].as_array().unwrap()[3..].to_vec()));assert_eq!(last["state"],whole["state"]);
        }Ok(())
    }
    #[test]fn conditional_signal_branch_changes_actual_samples()->Result<()>{
        let g=graph(json!({"kind":"switch","threshold":0.5,"transitionSeconds":0.,"sidechain":true}),vec![
            edge("a","signal",0,1.),edge("b","alternate",0,1.),edge("control","sidechain",0,1.)]);
        let result=run(g,vec![source("a",&[1.,1.]),source("b",&[-1.,-1.]),source("control",&[0.,1.])],2,0,Value::Null)?;
        assert_eq!(result["signal"]["values"],json!([-1.,1.]));Ok(())
    }
}
