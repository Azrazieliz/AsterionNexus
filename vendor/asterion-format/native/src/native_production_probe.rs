//! Prospective comparison on a self-contained signed edition. The target
//! never enters the producer. Only unlinked evaluator scratch, no identity decision or authority
//! to promote an edition is available here.
use super::*;
#[path="native_writing_sequence.rs"]mod writing_sequence;
#[path="native_phone_writing.rs"]mod phone_writing;
#[path="native_phone_identification.rs"]mod phone_identification;
#[path="native_phone_composition.rs"]mod phone_composition;
#[path="native_phone_visual.rs"]mod phone_visual;
type CanvasFiles=(Option<std::fs::File>,std::fs::File,std::fs::File);
enum Presentation{Canvas(CanvasFiles),Animation(std::fs::File)}
#[path="native_phone_geometry.rs"]mod phone_geometry;
#[path="native_geometry_exchange.rs"]mod geometry_exchange;
#[path="native_phone_edition.rs"]mod edition;
#[path="native_phone_pcm.rs"]mod phone_pcm;
#[path="native_development_wave.rs"]mod development_wave;
#[path="native_phone_contrast.rs"]mod vocal_pair;
#[path="native_phone_sound.rs"]mod phone_sound;
#[path="native_phone_animation.rs"]mod phone_animation;
#[path="native_phone_output.rs"]mod phone_output;
#[path="native_probe_motion.rs"]mod motion_evidence;

#[path="native_probe_topology.rs"]mod link_evidence;
#[path="native_probe_acoustic_path.rs"]mod path_evidence;
fn number(v:&Value)->Result<f64>{
    v.as_f64().filter(|x|x.is_finite()&&x.abs()<1e12).ok_or_else(||"E_NUMERIC: observation".into())
}
fn array(v:&Value,max:usize)->Result<&[Value]>{
    v.as_array().filter(|a|!a.is_empty()&&a.len()<=max).map(Vec::as_slice).ok_or_else(||"E_SHAPE: observation".into())
}
fn tensor(v:&Value,rank:usize,max:usize)->Result<(Vec<usize>,Vec<f64>)>{
    let shape=array(&v["shape"],rank)?.iter().map(|x|x.as_u64().filter(|n|*n>0&&*n<=max as u64)
        .map(|n|n as usize).ok_or("E_SHAPE: dimension")).collect::<std::result::Result<Vec<_>,_>>()?;
    let a=array(&v["values"],max)?;
    if shape.len()!=rank||shape[0]!=1||shape.iter().try_fold(1usize,|x,&y|x.checked_mul(y))!=Some(a.len()){
        return Err("E_SHAPE: observation tensor".into())
    }
    Ok((shape,a.iter().map(number).collect::<Result<Vec<_>>>()?))
}
fn observation_capacity(b:&Budget<'_>,bytes_per_element:u64)->Result<usize>{
    let bound=b.limits.memory_bytes/bytes_per_element;
    if bound==0{return Err("E_RESOURCE_EXHAUSTED: observation scratch".into())}
    Ok(usize::try_from(bound)?)
}
fn geometry(p:&Value,target:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mesh=&p["asset"];
    let maximum=observation_capacity(b,512)?;
    let rows=array(&mesh["vertices"],maximum)?;
    let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
    let mut vertices=Vec::new();
    for row in rows{
        b.charge(96,0)?;
        let point=[number(&row[0])?,number(&row[1])?,number(&row[2])?];
        for i in 0..3{lo[i]=lo[i].min(point[i]);hi[i]=hi[i].max(point[i]);}
        vertices.push(point);
    }
    let scale=(0..3).map(|k|hi[k]-lo[k]).fold(0.,f64::max);
    if scale<=1e-12{return Err("E_GEOMETRY: collapsed surface".into())}
    let mut incidence=std::collections::BTreeMap::<(usize,usize),(usize,i32)>::new();
    let mut unique=BTreeSet::new();let mut repeated=0;
    let mut surface=0.;
    let mut used=BTreeSet::new();let mut collapsed=0;let mut worst=0f64;
    for face in array(&mesh["faces"],maximum)?{
        if face.as_array().is_none_or(|v|v.len()!=3){return Err("E_TOPOLOGY: exact triangle indices".into())}
        b.charge(1024,0)?;
        let mut ids=[0;3];
        for i in 0..3{
            ids[i]=face[i].as_u64().filter(|x|*x<rows.len()as u64).ok_or("E_TOPOLOGY: face index")? as usize;
            used.insert(ids[i]);
        }
        let edge=|i:usize,j:usize|std::array::from_fn::<f64,3,_>(|k|(vertices[ids[i]][k]-vertices[ids[j]][k])/scale);
        let x=edge(1,0);let y=edge(2,0);
        let area=libm::sqrt((0..3).map(|k|(x[k]*y[(k+1)%3]-x[(k+1)%3]*y[k]).powi(2)).sum::<f64>());
        if area<=1e-10{collapsed+=1;}
        surface+=area;
        let mut key=ids;key.sort_unstable();
        if !unique.insert(key){repeated+=1;}
        let mut sum=0.;
        for k in 0..3{
            let (a,z)=(ids[k],ids[(k+1)%3]);
            let entry=incidence.entry((a.min(z),a.max(z))).or_default();
            entry.0+=1;entry.1+=if a<z{1}else{-1};
            sum+=edge(k,(k+1)%3).iter().map(|v|v*v).sum::<f64>();
        }
        worst=worst.max(1.-2.*libm::sqrt(3.)*area/sum.max(1e-14));
    }
    let weights=array(&mesh["weights"],rows.len())?;
    if weights.len()!=rows.len(){return Err("E_SHAPE: vertex influence rows".into())}
    if surface<=1e-10{return Err("E_GEOMETRY: empty triangulated surface".into())}
    let mut seams=0f64;
    let mut bones=Vec::new();
    let mut unbound=0;let mut defect=0f64;
    for row in weights{
        let mut sum=0f64;let mut influence=Vec::new();
        for w in array(row,maximum/rows.len().max(1))?{b.charge(8,0)?;let w=number(w)?;sum+=w;defect=defect.max(-w);influence.push(w);}
        bones.push(influence);
        if sum<=0.{unbound+=1}
        defect=defect.max((sum-1.).abs());
    }
    for &(i,j) in incidence.keys(){
        if bones[i].len()!=bones[j].len(){return Err("E_SHAPE: inconsistent joint palette".into())}
        b.charge(bones[i].len()as u64*8,0)?;
        let d=bones[i].iter().zip(&bones[j]).map(|(x,y)|(x-y).abs()).sum::<f64>();
        seams=seams.max(d*0.5);
    }
    let dimensions=[number(&target[0])?,number(&target[1])?,number(&target[2])?];
    let longest=dimensions.iter().copied().fold(0.,f64::max);
    if longest<=0.||dimensions.iter().any(|d|*d<0.){return Err("E_SHAPE: expected proportions".into())}
    let errors=std::array::from_fn::<_,3,_>(|i|((hi[i]-lo[i])/scale-dimensions[i]/longest).abs());
    Ok(json!({"duplicateFaces":repeated,"jointDiscontinuity":seams,"width":errors[0],"height":errors[1],"depth":errors[2],"degenerateFaces":collapsed,
        "unusedVertices":rows.len()-used.len(),"worstTriangleDistortion":worst,"unboundVertices":unbound,"weightDefect":defect,
        "nonManifoldEdges":incidence.values().filter(|v|v.0>2).count(),"windingConflicts":incidence.values().filter(|v|v.0==2&&v.1!=0).count()}))
}

// Compare energy envelopes, lag structure and band redistribution separately.
// Reference samples are planar PCM normalized by the host. Channels stay
// independent, including phase opposition which a mono mix would erase.
fn acoustic(p:&Value,target:&Value,voice:bool,rate:usize,extended:bool,b:&mut Budget<'_>)->Result<Value>{
    let reference_rate=match target.get("sampleRate"){
        Some(value)=>usize::try_from(value.as_u64().filter(|v|*v>0).ok_or("E_TYPE: independent reference clock")?)?,
        None=>if voice{8000}else{16000},
    };
    if reference_rate!=rate{return Err("E_INCOMPATIBLE: independently captured reference and production use different clocks".into())}
    let (s,out)=tensor(&p["audio"],3,observation_capacity(b,160)?)?;
    let (r,truth)=if let Some(raw)=target.get("pcm16le"){
        let code=raw.as_str().ok_or("E_TYPE: packed PCM reference")?.as_bytes();
        let frames=code.len()/8;
        if target.get("values").is_some()||code.len()%8!=0||frames<128||frames>observation_capacity(b,320)?||
            target["shape"]!=json!([1,2,frames]){
            return Err("E_SHAPE: bounded complete stereo reference".into())
        }
        let nibble=|x:u8|match x{b'0'..=b'9'=>Ok(x-b'0'),b'a'..=b'f'=>Ok(x-b'a'+10),_=>Err("E_ENCODING: PCM hexadecimal digit")};
        let mut values=vec![0.;2*frames];
        for (i,pair)in code.chunks_exact(4).enumerate(){
            if i%1024==0{b.charge(((2*frames-i).min(1024)*16)as u64,0)?;}
            let value=i16::from_le_bytes([(nibble(pair[0])?<<4)|nibble(pair[1])?,(nibble(pair[2])?<<4)|nibble(pair[3])?]);
            values[(i%2)*frames+i/2]=f64::from(value)/32768.;
        }
        (vec![1,2,frames],values)
    }else{tensor(target,3,observation_capacity(b,160)?)?};
    let n=if voice{p["timeline"]["end"].as_u64().ok_or("E_SHAPE: vocal crop")? as usize}else{s[2]};
    if n<128||n>s[2]||r[2]<128||s[1]!=r[1]{return Err("E_SHAPE: audio duration or channel layout".into())}
    acoustic_features(&s,&out,&r,&truth,n,voice,rate,extended,b)
}
fn acoustic_features(s:&[usize],out:&[f64],r:&[usize],truth:&[f64],n:usize,voice:bool,rate:usize,extended:bool,b:&mut Budget<'_>)->Result<Value>{
    let features=|x:&[f64],b:&mut Budget<'_>|->Result<(Vec<f64>,Vec<f64>,Vec<f64>,f64)>{
        let mut envelope=Vec::new();let mut bands=Vec::new();let mut lag=Vec::new();
        let dc=x.iter().sum::<f64>()/x.len()as f64;
        let energy=x.iter().map(|v|(v-dc).powi(2)).sum::<f64>();
        if energy<=1e-12{return Err("E_INCOMPLETE: no acoustic variation".into())}
        for i in 0..16{
            let part=&x[i*x.len()/16..(i+1)*x.len()/16];
            envelope.push(libm::sqrt(part.iter().map(|v|(v-dc).powi(2)).sum::<f64>()/energy));
        }
        // Orthogonal pair differences at successively halved rates.
        let mut data=x.iter().map(|v|v-dc).collect::<Vec<_>>();
        for _ in 0..7{
            b.charge(data.len()as u64*24,0)?;
            bands.push(data.chunks_exact(2).map(|a|(a[0]-a[1]).powi(2)*0.5).sum::<f64>()/energy);
            data=data.chunks_exact(2).map(|a|(a[0]+a[1])*std::f64::consts::FRAC_1_SQRT_2).collect();
        }
        for d in 1..=96{
            b.charge(x.len()as u64*8,0)?;
            lag.push(x[d..].iter().zip(x).map(|(l,r)|(l-dc)*(r-dc)).sum::<f64>()/energy);
        }
        Ok((envelope,bands,lag,dc))
    };
    // Compare the time evolution of periodicity and spectral changes,
    // keeping energy, articulation, clipping and recurrence separate.
    let trajectory=|x:&[f64],b:&mut Budget<'_>|->Result<([f64;8],[f64;8],f64)>{
        let mut pitch=[0.;8];let mut attack=[0.;8];let mut peak=0f64;
        for i in 0..8{
            let z=&x[i*x.len()/8..(i+1)*x.len()/8];
            let dc=z.iter().sum::<f64>()/z.len()as f64;
            let power=z.iter().map(|v|(v-dc).powi(2)).sum::<f64>();
            attack[i]=libm::sqrt(z.windows(2).map(|p|(p[1]-p[0]).powi(2)).sum::<f64>()/power.max(1e-10));
            let mut best=0.35f64;
            if rate==0{return Err("E_SHAPE: actual acoustic sample rate required".into())}
            for d in rate/1000..=(rate/65).min(z.len()/2){
                b.charge(z.len()as u64*16,0)?;
                let mut xy=0f64;let mut norm=0f64;
                for (&a,&c) in z[d..].iter().zip(z){
                    xy+=(a-dc)*(c-dc);
                    norm+=(a-dc).powi(2)+(c-dc).powi(2);
                }
                let similarity=2.*xy/norm.max(1e-10);
                if similarity>best{best=similarity;pitch[i]=libm::log2(rate as f64/d as f64/65.);}
            }
        }
        for p in x.windows(2){peak=peak.max((p[1]-p[0]).abs());}
        Ok((pitch,attack,peak))
    };
    let mut errors=[0f64;8];
    let mut aligned=[0f64;3];
    for c in 0..s[1]{
        if extended{
            let measures=path_evidence::observe(&out[c*s[2]..c*s[2]+n],&truth[c*r[2]..(c+1)*r[2]],rate,voice,b)?;
            for i in 0..3{aligned[i]=aligned[i].max(measures[i]);}
        }
        let a=features(&out[c*s[2]..c*s[2]+n],b)?;
        let z=features(&truth[c*r[2]..(c+1)*r[2]],b)?;
        let distance=|x:&[f64],y:&[f64]|x.iter().zip(y).map(|(u,v)|(u-v).abs()).sum::<f64>()/x.len()as f64;
        let (p,u,j)=trajectory(&out[c*s[2]..c*s[2]+n],b)?;
        let (q,v,k)=trajectory(&truth[c*r[2]..(c+1)*r[2]],b)?;
        errors[4]+=distance(&p,&q);errors[5]+=distance(&u,&v);
        errors[6]+=(j-k).max(0.);
        for i in 0..8{for t in 0..i{
            errors[7]+=((a.0[2*i]-a.0[2*t]).abs()-(z.0[2*i]-z.0[2*t]).abs()).abs()/28.;
        }}
        errors[0]+=distance(&a.0,&z.0);errors[1]+=distance(&a.1,&z.1);
        errors[2]+=distance(&a.2,&z.2);errors[3]+=(a.3-z.3).abs();
    }
    let mut result=json!({"durationSamples":n.abs_diff(r[2]),"energyContour":errors[0],"scaleBands":errors[1],
        "periodicity":errors[2],"dcOffset":errors[3],"pitchContour":errors[4],
        "articulationEnvelope":errors[5],"jumpExcess":errors[6],"recurrence":errors[7]});
    if extended{
        result[if voice{"vocalBandPath"}else{"octavePooledPath"}]=json!(aligned[0]);
        result["relativeTimingDrift"]=json!(aligned[1]);
        result["spectralRecurrence"]=json!(aligned[2]);
    }
    Ok(result)
}

fn tree_errors(tree:&Value,target:&Value,b:&mut Budget<'_>)->Result<Value>{
    let maximum=observation_capacity(b,768)?;
    let nodes=array(&tree["nodes"],maximum)?;
    let mut ids=std::collections::BTreeMap::new();
    for node in nodes{
        let id=node["id"].as_u64().ok_or("E_TREE: node address")?;
        if ids.insert(id,node).is_some(){return Err("E_TREE: repeated address".into())}
    }
    let root=tree["root"].as_u64().ok_or("E_TREE: root")?;
    let mut stack=vec![root];let mut visited=BTreeSet::new();
    let mut duplicates=0;
    while let Some(id)=stack.pop(){
        b.branch()?;
        if !visited.insert(id){return Err("E_TREE: reused or cyclic child".into())}
        let row=ids.get(&id).ok_or("E_TREE: missing child")?;
        let mut keys=BTreeSet::new();
        if let Some(entries)=row["entries"].as_array(){
            for e in entries{
                b.branch()?;
                if !keys.insert(operative::field(e,"key")?){duplicates+=1;}
                stack.push(e["value"].as_u64().ok_or("E_TREE: entry address")?);
            }
        }
        if let Some(items)=row["items"].as_array(){for e in items{
            b.branch()?;stack.push(e.as_u64().ok_or("E_TREE: item address")?);
        }}
    }
    let mut lookup=|path:&Value|->Result<Option<Value>>{
        let mut at=Some(root);
        for key in array(path,usize::try_from(b.limits.depth)?)?{
            let Some(node)=at.and_then(|id|ids.get(&id))else{return Ok(None)};
            at=if let Some(entries)=node["entries"].as_array(){
                b.charge(entries.len()as u64*256,0)?;
                entries.iter().find(|e|&e["key"]==key).and_then(|e|e["value"].as_u64())
            }else{
                key.as_str().and_then(|s|s.parse::<usize>().ok()).and_then(|i|node["items"][i].as_u64())
            };
        }
        let leaf=at.and_then(|id|ids.get(&id)).and_then(|v|v.get("value"));
        if leaf.is_some_and(|v|v.is_array()||v.is_object()){return Err("E_TYPE: expected a scalar proposal leaf".into())}
        Ok(leaf.cloned())
    };
    let mut missing=0;let mut wrong=0;let mut inconsistent=0;
    for assertion in array(target,maximum)?{
        let Some(value)=lookup(&assertion["path"])? else{missing+=1;continue};
        if let Some(path)=assertion.get("related"){
            let Some(other)=lookup(path)? else{missing+=1;continue};
            let valid=match assertion["operator"].as_str(){
                Some(op @ ("sum"|"product"|"ratio"))=>{
                    let Some(third)=lookup(&assertion["operand"])? else{missing+=1;continue};
                    match (value.as_f64(),other.as_f64(),third.as_f64()){
                        (Some(goal),Some(x),Some(y))=>{
                            let actual=match op{
                                "sum"=>x+y,"product"=>x*y,
                                _ if y.abs()>1e-12=>x/y,_=>f64::NAN
                            };
                            actual.is_finite()&&(goal-actual).abs()<=1e-6*goal.abs().max(actual.abs()).max(1.)
                        },
                        _=>false
                    }
                },
                Some("same")=>value==other&&!value.is_null(),
                Some("different")=>value!=other&&!value.is_null()&&!other.is_null(),
                Some("less")=>value.as_f64().zip(other.as_f64()).is_some_and(|(x,y)|x<y),
                _=>return Err("E_TYPE: tree relation".into())
            };
            if !valid{inconsistent+=1;}
        }else{
            let actual=match value.as_str(){Some(s)=>s.to_owned(),None=>value.to_string()};
            if assertion["literal"]!=actual{wrong+=1;}
        }
    }
    Ok(json!({"unreachableNodes":nodes.len()-visited.len(),"duplicateKeys":duplicates,
        "missingPaths":missing,"contradictedValues":wrong,"failedRelations":inconsistent}))
}
struct TextOnly;
impl crate::owned_inference::ParameterSource for TextOnly{
    fn load(&self,_:&str,_:&Value,_:&mut crate::owned_inference::Budget,_:&AtomicBool)->Result<crate::owned_inference::Tensor>{
        Err("E_PERMISSION: comparison tokenization cannot read parameters".into())
    }
}
fn entailment(v:&Value,target:&Value)->Result<Value>{
    let (_,scores)=tensor(v,2,3)?;
    let label=target.as_u64().filter(|v|*v<3).ok_or("E_TYPE: expected relation")? as usize;
    if scores.len()!=3{return Err("E_SHAPE: entailment logits".into())}
    let largest=scores.iter().copied().fold(f64::NEG_INFINITY,f64::max);
    let sum=scores.iter().map(|x|libm::exp(x-largest)).sum::<f64>();
    let mut error=0.;let mut stronger=0;
    for (i,s) in scores.iter().enumerate(){
        if i!=label&&*s>=scores[label]{stronger+=1}
        error+=(libm::exp(s-largest)/sum-if i==label{1.}else{0.}).powi(2);
    }
    Ok(json!({"competingLabelsAtOrAboveTruth":stronger,"squaredProbabilityError":error,
        "negativeLogLikelihood":largest-scores[label]+libm::log(sum)}))
}
// Treat a predicted pixel as a constant probability over its footprint.
// Integrate the labelled fractions by exact integer overlap. Unknown truth
// contributes to neither the denominator nor the false positive rate.
fn annotated_mask(union:&[f64],w:usize,h:usize,target:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.charge((union.len()as u64).saturating_mul(32),0)?;
    if target["absent"]==true{
        if target.get("mask").is_some(){return Err("E_TYPE: contradictory absence annotation".into())}
        let mut peak=0f64;let mut loss=0.;let mut alarms=0usize;
        for &p in union{peak=peak.max(p);loss+=p*p;alarms+=usize::from(p>=0.5);}
        return Ok(json!({"absenceBrier":loss/union.len()as f64,"peakFalseAlarm":peak,"falseAlarmArea":alarms as f64/union.len()as f64}))
    }
    let rows=target["mask"].as_array().filter(|v|v.len()>=2).ok_or("E_SHAPE: segmentation grid")?;
    let ny=rows.len();let nx=rows[0].as_str().filter(|v|v.len()>=2).ok_or("E_SHAPE: segmentation width")?.len();
    let extent=nx.checked_mul(ny).and_then(|n|n.checked_mul(w)).and_then(|n|n.checked_mul(h)).ok_or("E_RANGE: segmentation area")?;
    let mut positive=0.;let mut negative=0.;let mut tp=0.;let mut fp=0.;let mut loss=0.;let mut boundary=0.;let mut edge=0.;
    let mut bins=[[0f64;3];10];
    for (y,row) in rows.iter().enumerate(){
        let line=row.as_str().filter(|r|r.len()==nx).ok_or("E_SHAPE: inconsistent annotation")?.as_bytes();
        let top=y*h;let bottom=top+h;
        b.charge(nx as u64,0)?;
        for (x,&label) in line.iter().enumerate(){
            let foreground=match label{b'1'=>true,b'0'=>false,b'?'=>continue,_=>return Err("E_TYPE: unknown segmentation label".into())};
            let opposite=if foreground{b'0'}else{b'1'};
            let adjacent=|j:usize|rows.get(j).and_then(Value::as_str).and_then(|r|r.as_bytes().get(x))==Some(&opposite);
            let border=(x>0&&line[x-1]==opposite)||line.get(x+1)==Some(&opposite)||(y>0&&adjacent(y-1))||adjacent(y+1);
            let left=x*w;let right=left+w;
            let cols=left/nx..right.div_ceil(nx);
            for j in top/ny..bottom.div_ceil(ny){
                b.charge((cols.len()as u64).saturating_mul(48),0)?;
                let dy=bottom.min((j+1)*ny)-top.max(j*ny);
                for i in cols.clone(){
                    let dx=right.min((i+1)*nx)-left.max(i*nx);
                    let weight=(dx*dy)as f64;let p=union[j*w+i];
                    let error=if foreground{positive+=weight;tp+=p*weight;1.-p}else{negative+=weight;fp+=p*weight;p};
                    if border{boundary+=weight;edge+=weight*error;}
                    loss+=weight*error*error;
                    let bin=&mut bins[((10.*p)as usize).min(9)];
                    bin[0]+=weight;bin[1]+=weight*p;if foreground{bin[2]+=weight;}
                }
            }
        }
    }
    if positive==0.||negative==0.||boundary==0.{return Err("E_AMBIGUOUS: need labelled inside, outside and adjoining boundary".into())}
    let mass=positive+negative;
    let gap=bins.iter().map(|bin|(bin[1]-bin[2]).abs()).sum::<f64>()/mass;
    Ok(json!({"maskBrier":loss/mass,"maskOverlapLoss":(1.-tp/(positive+fp)).max(0.),
        "interiorMiss":(1.-tp/positive).max(0.),"exteriorLeakage":fp/negative,
        "edgeLoss":edge/boundary,"calibrationGap":gap,"labelledFraction":mass/extent as f64}))
}
fn localization(v:&Value,target:&Value,b:&mut Budget<'_>)->Result<Value>{
    let (s,masks)=tensor(v,4,observation_capacity(b,96)?)?;
    // Combine mask hypotheses before examining the truth. Choosing the
    // best mask with the answer key would reward extra distractors.
    let mut union=vec![0f64;s[2]*s[3]];
    for mask in masks.chunks_exact(s[2]*s[3]){
        b.charge((s[2]*s[3])as u64*24,0)?;
        for (peak,z) in union.iter_mut().zip(mask){*peak=(*peak).max(1./(1.+libm::exp(-z.clamp(-60.,60.))));}
    }
    if target.is_object(){return annotated_mask(&union,s[3],s[2],target,b)}
    let a=[number(&target[0])?,number(&target[1])?,number(&target[2])?,number(&target[3])?];
    if !(0.<=a[0]&&a[0]<a[2]&&a[2]<=1.&&0.<=a[1]&&a[1]<a[3]&&a[3]<=1.){
        return Err("E_FRAME: normalized foreground rectangle".into())
    }
    let mut calibration=0.;let mut intersection=0.;let mut area=0.;
    let mut inside=0.;let mut outside=0.;let mut count=0usize;
        for (i,&p) in union.iter().enumerate(){
            let x=((i%s[3])as f64+0.5)/s[3]as f64;let y=((i/s[3])as f64+0.5)/s[2]as f64;
            if x>=a[0]&&y>=a[1]&&x<a[2]&&y<a[3]{
                inside+=1.-p;count+=1;calibration+=(1.-p).powi(2);intersection+=p;area+=1.;
            }else{outside+=p;calibration+=p*p;area+=p;}
        }
    if count==0||count==union.len(){return Err("E_AMBIGUOUS: rectangle needs interior and exterior mask support".into())}
    Ok(json!({"interiorMiss":inside/count as f64,"exteriorLeakage":outside/(union.len()-count)as f64,
        "boxBrier":calibration/union.len()as f64,"softOverlapLoss":1.-intersection/area}))
}
impl NativeSession{
    fn production_inputs(&self,profile:u8,case:&Value,seed:&Value)->Result<(&'static str,Value)>{
            let brief=operative::field(case,"brief")?;
            let mut input=json!({"instruction":brief,"revision":self.source.revision(),"seed":seed});
            let op=match profile{
                1|2=>"image",
                3=>{input["construction"]=case["argument"].clone();"geometry"},
                4=>{input["frameRate"]=case["argument"].clone();"animation"},
                5=>{input["score"]=case["argument"].clone();"sound"},
                6=>{input["phones"]=case["argument"].clone();input["notes"]=case["notes"].clone();"voice"},
                9=>{input["derivative"]=case["argument"].clone();"knowledge-proposal"},
                _=>return Err("E_TYPE: unsupported profile".into())
            };
            Ok((op,input))
    }
    // Same exact invocation as the sealed observer. Only the ordinary
    // production session can materialize and retain a deliverable. This port
    // never accepts a target, a different seed or extra Knowledge.
    pub(super) fn scoped_production(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q.get("rules").is_some(){return Err("E_PERMISSION: isolated operation excludes Knowledge".into())}
        self.fixed_production(q,None,b,cancel)
    }
    // Only the host's current exact joint certificate can select this UI
    // route. This native port is a producer, NOT an evaluator, certificate
    // issuer or independent source of authority.
    pub(super) fn measured_geometry(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q["profile"]!="E03"||q["namespace"]!=self.source.namespace()||
            !self.source.reader.preserved_sha256().is_some_and(|sha|q["producerSha256"]==sha.to_string()){
            return Err("E_STALE: measured Geometry producer and revision".into())
        }
        let rules=q["rules"].as_array().filter(|v|v.len()<=6).ok_or("E_TYPE: measured Geometry Knowledge")?;
        for rule in rules{
            if !matches!(operative::field(rule,"profile")?,"K02"|"K03"|"K04"){
                return Err("E_SCOPE: Geometry Knowledge type".into())
            }
            operative::field(rule,"namespace")?;
            decode_hex::<32>(operative::field(rule,"revision")?)?;
            decode_hex::<32>(operative::field(rule,"sha256")?)?;
        }
        if rules.is_empty(){return self.fixed_production(q,None,b,cancel)}
        let bytes=crate::native_program::value_bytes(&q["rules"],b.limits.memory_bytes,0)?;
        let available=b.limits.memory_bytes.checked_sub(bytes.saturating_mul(3)).filter(|n|*n>0)
            .ok_or("E_RESOURCE_EXHAUSTED: measured Geometry rules")?;
        b.charge(bytes.div_ceil(64),0)?;
        b.with_memory_cap(available,|b|self.fixed_production(q,Some(&q["rules"]),b,cancel))
    }
    fn fixed_production(&mut self,q:&Value,operators:Option<&Value>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let m=&self.source.reader.manifest().manifest;
        let Some(Profile::Executable(n @ 1..=9))=m.profile else{return Err("E_TYPE: signed producer".into())};
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!m.dependencies.is_empty()||q["profile"]!=format!("E{n:02}")||
            q.get("target").is_some()||q.get("seed").is_some()||q.get("visualKnowledge").is_some(){
            return Err("E_PERMISSION: isolated fixed-seed operation required".into())
        }
        let seed=json!(vec![0u8;32]);
        if n==8{
            let request=json!({"case":q["case"],"image":q["image"],"profile":"E08","expected":q["expected"],
                "seed":seed,"routedPreview":true,"retainMask":true});
            let value=self.production_probe(&request,b,cancel)?;
            return Ok(value)
        }
        let (op,mut inputs)=self.production_inputs(n,&q["case"],&seed)?;
        if let Some(rules)=operators{
            if n!=3{return Err("E_SCOPE: only direct Geometry".into())}
            inputs["visualKnowledge"]=rules.clone();
        }
        let result=self.invoke_metered(&json!({"operation":format!("produce/{op}"),"inputs":inputs,"seed":seed}),b,cancel.clone())?;
        if result["revision"]!=self.source.revision()||result["namespace"]!=self.source.namespace(){
            return Err("E_STALE: scoped production changed revision".into())
        }
        if q["method"]=="nativeMeasuredGeometry"{
            let mesh=&array(&result["result"]["artifacts"],1)?[0];
            if mesh["mime"]!="model/gltf-binary"{return Err("E_TYPE: complete Geometry GLB required".into())}
            self.check_output_retention(&result["dependencies"],"local",&cancel)?;
        }
        let exchange=if q["method"]=="nativeMeasuredGeometry"&&q["prepareInterchange"]==true{
            // This is owner-requested format validation. It cannot promote an
            // edition, grant rights to Control or expose the construction.
            self.check_output_retention(&result["dependencies"],"export",&cancel)?;
            self.check_output_retention(&result["dependencies"],"share",&cancel)?;
            let limit=self.available_memory()?.min(b.limits.memory_bytes);
            let resident=crate::native_program::value_bytes(&result,limit,0)?;
            let scratch=limit.checked_sub(resident).filter(|n|*n>=65536)
                .ok_or("E_RESOURCE_EXHAUSTED: direct Geometry interchange")?;
            b.charge(resident.div_ceil(64),0)?;
            let artifact=&array(&result["result"]["artifacts"],1)?[0];
            let report=b.with_memory_cap(scratch,|b|geometry_exchange::observe(artifact,b,&cancel))?;
            b.output(&report)?;
            Some(report)
        }else{None};
        let digest=operative::digest_metered("production-probe",&result["result"],&mut |n|b.charge(n,0))?;
        let mut output=self.accept_production_metered(&result,b,&cancel)?;
        output["operationDigest"]=json!(digest);
        output["sourceRevision"]=json!(self.source.revision());
        // Do not trust identically named fields returned by executable code.
        if let Some(row)=output.as_object_mut(){row.remove("geometryExchange");}
        if let Some(report)=exchange{
            let a=&array(&output["artifacts"],1)?[0];
            let id=operative::field(a,"resource")?;
            if a["namespace"]!=self.source.namespace()||a["revision"]!=self.source.revision()||
                a["outputView"]!=false||a["sha256"]!=report["sha256"]||a["size"]!=report["bytes"]||
                !self.artifacts.contains_key(id){return Err("E_INTEGRITY: retained E03 interchange binding".into())}
            let prior=&self.generated.get(id).ok_or("E_REFERENT: retained E03 model")?["payload"];
            // A duplicate byte result may have an older, narrower grant.
            for mode in ["local","export","share"]{
                self.retained_output_right(id,prior,mode)?;
                self.check_output_retention(&prior["consumption"],mode,&cancel)?;
                self.check_output_retention(&result["dependencies"],mode,&cancel)?;
            }
            output["geometryExchange"]=report;
            b.check()?;
        }
        Ok(output)
    }
    pub(crate) fn phone_document_structure(&self,b:&mut Budget<'_>)->Result<String>{
        let semantic=self.phone_structure("E07",b)?;
        let writing=phone_output::structure(self,7,b)?;
        operative::digest("phone-writing-architecture/1",&json!([semantic,writing]))
    }
    pub(crate) fn phone_structure(&self,profile:&str,b:&mut Budget<'_>)->Result<String>{
        let m=&self.source.reader.manifest().manifest;
        let Some(Profile::Executable(n @ 1..=9))=m.profile else{return Err("E_SCOPE: signed phone executable".into())};
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            !m.dependencies.is_empty()||profile!=format!("E{n:02}"){
            return Err("E_PERMISSION: isolated signed operation for the exact profile required".into())
        }
        if n!=7{return phone_output::structure(self,n,b)}
        let mut parts=Vec::new();
        for op in ["asterion.request.decode","writing/semantic-entailment"]{
            // The first acquired Writing edition keeps request.decode private
            // in the signed resolver closure. Its public document program is
            // lowered from the same acquired lexical table and encoder. Keep
            // the logical comparison role unchanged for retained receipts.
            let export=if op=="asterion.request.decode"{self.writing_lexical_export()}else{op};
            let id=m.exports.get(export).ok_or("E_INCOMPLETE: signed operation")?.object.to_string();
            let mechanism=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: operation definition")?;
            let source=self.source.record("objects",operative::field(&mechanism["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: graph")?;
            let g=&source["payload"];
            let mut parameters=std::collections::BTreeMap::new();
            if let Some(map)=g["parameters"].as_object(){
                for (key,value) in map{b.charge(64,0)?;parameters.insert(key,json!([value["shape"],value["dtype"]]));}
            }
            parts.push(operative::digest_metered("phone-operation-structure/1",&json!([op,g["version"],g["tokenizer"],
                g["inputs"],g["nodes"],g["outputs"],parameters,g["encoder"]["nodes"]]),&mut |n|b.charge(n,0))?);
        }
        operative::digest("phone-entailment-architecture/1",&json!(parts))
    }
    fn probe_input_slots(&self,op:&str,port:&str,b:&mut Budget<'_>)->Result<usize>{
        let id=self.source.reader.manifest().manifest.exports.get(op).ok_or("E_INCOMPLETE: signed comparison operation")?.object.to_string();
        let m=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: comparison mechanism")?;
        let p=self.source.record("objects",operative::field(&m["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: comparison graph")?;
        let graph=&p["payload"];
        let shape=if graph["inputs"][port].is_object(){&graph["inputs"][port]["shape"]}
            else if graph["encoder"]["inputs"][port].is_object(){&graph["encoder"]["inputs"][port]["shape"]}
            else{&graph["field"]["inputs"][port]["shape"]};
        let dimensions=shape.as_array().filter(|v|v.len()==2&&v[0]==1).ok_or("E_SHAPE: exact signed comparison token input")?;
        let extent=usize::try_from(dimensions[1].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: nonempty comparison token window")?)?;
        if extent>observation_capacity(b,64)?{return Err("E_RESOURCE_EXHAUSTED: comparison lexical workspace".into())}
        Ok(extent)
    }
    fn probe_text(&self,operation:&str,text:&str,capacity:usize,markers:bool,b:&mut Budget<'_>)->Result<Value>{
        if text.trim().is_empty(){return Err("E_TYPE: complete comparison text required".into())}
        let manifest=&self.source.reader.manifest().manifest;
        let id=manifest.exports.get(operation).ok_or("E_INCOMPLETE: signed comparison tokenizer")?.object.to_string();
        let mechanism=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: actual comparison lexical mechanism")?;
        let source=self.source.record("objects",operative::field(&mechanism["payload"],"program")?,b)?.ok_or("E_INCOMPLETE: actual comparison tokenizer program")?;
        let tokenizer=&source["payload"]["tokenizer"];
        if !tokenizer.is_object(){return Err("E_MODEL: actual acquired lexical identity table required".into())}
        let pad=usize::try_from(tokenizer["pad"].as_u64().ok_or("E_MODEL: acquired comparison padding token")?)?;
        let encoded_capacity=capacity.checked_add(if markers{0}else{2}).ok_or("E_LIMIT: comparison lexical shape")?;
        let source_bytes=crate::native_program::value_bytes(&source,b.limits.memory_bytes,0)?;
        let held=crate::native_program::value_bytes(tokenizer,b.limits.memory_bytes,0)?.checked_add(text.len()as u64)
            .and_then(|v|v.checked_mul(8)).and_then(|v|v.checked_add(source_bytes)).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: comparison tokenizer workspace")?;
        let available=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: comparison lexical observation")?;
        let program=json!({"version":1,"origin":"asterion-developed","encode_only":true,"token_capacity":encoded_capacity,
            "context_encode":{"input":"text","textOnly":true},"tokenizer":tokenizer});
        let mut numeric=crate::owned_inference::Budget::new(available,b.limits.work.saturating_sub(b.work));
        let encoded=crate::owned_decode::encode(&program,&json!({"text":text}),&TextOnly,&mut numeric,b.cancellation());
        b.record_observed(numeric.work,0,false)?;
        let encoded=encoded?;
        let used=usize::try_from(encoded["tokenCount"].as_u64().filter(|v|*v>=2).ok_or("E_SHAPE: complete signed comparison tokenization")?)?;
        let values=encoded["tokens"]["values"].as_array().filter(|v|v.len()==encoded_capacity&&used<=v.len()).ok_or("E_SHAPE: comparison token extent")?;
        let selected=if markers{&values[..used]}else{&values[1..used-1]};
        if selected.len()>capacity{return Err("E_CAPACITY: complete comparison text exceeds actual lexical head".into())}
        let mut ids=Vec::new();ids.try_reserve_exact(capacity)?;
        for value in selected{ids.push(usize::try_from(value.as_u64().ok_or("E_TYPE: comparison token identity")?)?);}
        ids.resize(capacity,pad);Ok(json!({"shape":[1,capacity],"dtype":"int32","values":ids}))
    }
    // Historical standalone Writing editions may expose the request decoder.
    // Current lowering deliberately exports only produce/document: its signed
    // program owns the same tokenizer constructed from acquired source merges.
    // No unsigned table, default alphabet or unrelated executable is admitted.
    fn writing_lexical_export(&self)->&'static str {
        if self.source.reader.manifest().manifest.exports.contains_key("asterion.request.decode") {
            "asterion.request.decode"
        }else{"produce/document"}
    }
    // Identical lexical projection and inference in the scoped production
    // action and in the sealed evaluator. Neither accepts a target as input.
    fn entailment_output(&self,case:&Value,seed:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let brief=operative::field(case,"brief")?;
        let inputs=json!({"brief_tokens":self.probe_text(self.writing_lexical_export(),brief,self.probe_input_slots("writing/semantic-entailment","brief_tokens",b)?,true,b)?,
                "plan_tokens":self.probe_text(self.writing_lexical_export(),operative::field(case,"argument")?,self.probe_input_slots("writing/semantic-entailment","plan_tokens",b)?,true,b)?,
                "statement_tokens":self.probe_text(self.writing_lexical_export(),operative::field(case,"statement")?,self.probe_input_slots("writing/semantic-entailment","statement_tokens",b)?,true,b)?});
        let mut r=self.invoke_metered(&json!({"operation":"writing/semantic-entailment","inputs":inputs,"seed":seed}),b,cancel.clone())?;
        if r["namespace"]!=self.source.namespace()||r["revision"]!=self.source.revision(){return Err("E_STALE: entailment producer".into())}
        self.check_output_retention(&r["dependencies"],"local",&cancel)?;
        Ok(r["result"].take())
    }
    pub(crate) fn routed_entailment(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let m=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!m.dependencies.is_empty()||!matches!(m.profile,Some(Profile::Executable(7))){
            return Err("E_PERMISSION: signed standalone Writing edition required".into())
        }
        // Preserve the established fixed seed irrespective of optional caller
        // fields, and expose its exact value for reproducibility observations.
        let seed=json!(vec![0u8;32]);
        let output=self.entailment_output(&q["case"],&seed,b,cancel)?;
        let (_,scores)=tensor(&output["outputs"]["logits"],2,3)?;
        if scores.len()!=3{return Err("E_SHAPE: entailment logits".into())}
        let best=scores.iter().copied().fold(f64::NEG_INFINITY,f64::max);
        let mut winners=scores.iter().enumerate().filter(|(_,v)|**v==best);
        let index=winners.next().ok_or("E_NUMERIC: missing score")?.0;
        let label=if winners.next().is_some(){"ambiguous"}else{["entailed","contradicted","unknown"][index]};
        // Keep the full dispatch receipt hash for operational evidence. It
        // includes measured wall times, cache observations and resource use;
        // reopening need not reproduce those observations byte-for-byte.
        // The separate prediction identity binds the complete actual tensor
        // output to its signed producer, exact input and fixed seed instead.
        let prediction=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),
            "program":output["program"],"numericPolicy":output["numericPolicy"],
            "case":q["case"],"seed":seed,"outputs":output["outputs"]});
        let result=json!({"revision":self.source.revision(),"label":label,"logits":scores,"seed":seed,
            "predictionDigest":operative::digest_metered("routed-entailment-prediction/1",&prediction,&mut |n|b.charge(n,0))?,
            "outputDigest":operative::digest_metered("production-probe",&output,&mut |n|b.charge(n,0))?});
        b.output(&result)?;Ok(result)
    }
    pub(crate) fn phone_observe(&self,q:&Value,pcm:Option<std::fs::File>,canvas:Option<CanvasFiles>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let m=&self.source.reader.manifest().manifest;
        let Some(Profile::Executable(n @ 1..=9))=m.profile else{return Err("E_SCOPE: signed phone executable".into())};
        if q["profile"]!=format!("E{n:02}")||q["namespace"]!=self.source.namespace(){
            return Err("E_SCOPE: sealed operation observer".into())
        }
        self.production_observation(q,pcm,canvas.map(Presentation::Canvas),None,None,b,cancel)
    }
    pub(crate) fn phone_directed_export(&self,q:&Value,reference:std::fs::File,output:std::fs::File,
                                         b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(4))||
            q["profile"]!="E04"||q["namespace"]!=self.source.namespace()||
            !matches!(q["editionTarget"].as_str(),Some("camera"|"cuts"|"drawn-interval"))||
            q["animationEmission"]!="lossless-apng/1"{
            return Err("E_SCOPE: sealed directed animation publication".into())
        }
        self.production_observation(q,Some(reference),Some(Presentation::Animation(output)),None,None,b,cancel)
    }
    pub(crate) fn phone_contrast(&self,q:&Value,wanted:std::fs::File,other:std::fs::File,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(6))||
            q["profile"]!="E06"||q["namespace"]!=self.source.namespace()||q.get("editionTarget").is_none()||
            q.get("voiceContrast").is_none(){
            return Err("E_SCOPE: sealed vocal comparison".into())
        }
        self.production_observation(q,Some(wanted),None,Some(other),None,b,cancel)
    }
    pub(super) fn production_probe(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if q.get("editionTarget").is_some(){return Err("E_SCOPE: edition observations are private".into())}
        let development=q.get("developmentWave").map(|_|development_wave::open(self,q,b)).transpose()?;
        self.production_observation(q,None,None,None,development,b,cancel)
    }
    fn production_observation(&self,q:&Value,pcm:Option<std::fs::File>,presentation:Option<Presentation>,foil:Option<std::fs::File>,development:Option<development_wave::Recording>,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let m=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!m.dependencies.is_empty(){
            return Err("E_PERMISSION: current signed self-contained trial required".into())
        }
        let profile=match m.profile{Some(Profile::Executable(n @ 1..=9))=>n,_=>return Err("E_TYPE: probe profile".into())};
        let available=self.available_memory()?.min(b.limits.memory_bytes);
        let scratch=q.get("maximumObservationBytes").map(|v|v.as_u64().ok_or("E_TYPE: observation resource grant")).transpose()?
            .unwrap_or(available/3);
        if scratch==0||scratch>available{return Err("E_RESOURCE_EXHAUSTED: complete production comparison workspace".into())}
        let _held=self.reserve_external(scratch)?;
        b.with_memory_cap(scratch,|b|{
        let (canvas,animation)=match presentation{
            Some(Presentation::Canvas(files))=>(Some(files),None),
            Some(Presentation::Animation(file))=>(None,Some(file)),None=>(None,None),
        };
        let case=&q["case"];let target=&q["target"];
        let brief=operative::field(case,"brief")?;
        let seed=array(&q["seed"],32)?;
        if seed.len()!=32||seed.iter().any(|v|v.as_u64().is_none_or(|n|n>255)){return Err("E_TYPE: paired seed".into())}
        let call=|op:&str,input:Value,b:&mut Budget<'_>|->Result<Value>{
            let mut r=self.invoke_metered(&json!({"operation":op,"inputs":input,"seed":seed}),b,cancel.clone())?;
            if r["namespace"]!=self.source.namespace()||r["revision"]!=self.source.revision(){
                return Err("E_STALE: comparison head changed".into())
            }
            self.check_output_retention(&r["dependencies"],"local",&cancel)?;
            Ok(r["result"].take())
        };
        let extended=match q.get("observationPolicy"){
            None=>false,Some(v) if v=="nexus.production-structure/1"&&matches!(profile,3|5|6)=>true,
            _=>return Err("E_SCOPE: unsupported prospective observation policy".into())
        };
        let replay=q["historicalDigestOnly"]==true;
        let preview=q["routedPreview"]==true;
        if (replay||preview)&&(profile==7||q["profile"]!=format!("E{profile:02}")||q.get("target").is_some()||
            (replay&&preview)||seed.iter().any(|v|v.as_u64()!=Some(0))){
            return Err("E_SCOPE: isolated operation accepts only a fixed seed and no target".into())
        }
        // Only a development comparison or the private frozen matrix
        // supplies Knowledge. Scoped operations and history are isolated.
        // The app reopens the signed rule closure. This endpoint neither issues
        // a qualification nor treats the projected records as evidence.
        let knowledge=q.get("visualKnowledge");
        if let Some(rules)=knowledge{
            if replay||preview||!(matches!(profile,3..=6)||matches!(profile,1|2)&&canvas.is_some()||profile==7&&q.get("editionTarget").is_some())||
                (q.get("editionTarget").is_none()&&(q.get("profile").is_some()||q["method"]!="nativeProductionProbe"))||q["producerNamespace"]!=self.source.namespace()||
                !self.source.reader.preserved_sha256().is_some_and(|sha|q["producerSha256"]==sha.to_string()){
                return Err("E_PERMISSION: projected rules require the exact development producer".into())
            }
            for rule in array(rules,if profile==6{1}else{6})?{
                decode_hex::<32>(operative::field(rule,"sha256")?)?;
                operative::field(rule,"namespace")?;
                operative::field(rule,"revision")?;
            }
        }
        if profile==7&&q.get("editionTarget").is_some(){
            return phone_writing::observe(self,q,pcm.ok_or("E_EVIDENCE: private Writing document scratch")?,b,&cancel)
        }
        if matches!(profile,1|2)&&q.get("editionTarget").is_some(){
            return phone_visual::observe(self,profile,q,pcm.ok_or("E_EVIDENCE: sealed visual raster")?,
                canvas.ok_or("E_EVIDENCE: isolated canvas evaluation required")?,b,&cancel)
        }
        if profile==4&&q.get("editionTarget").is_some()&&q["editionTarget"]!="window"{
            return phone_animation::observe(self,q,pcm.ok_or("E_EVIDENCE: sealed APNG")?,None,animation,b,&cancel)
        }
        if profile==5&&q.get("editionTarget").is_some(){
            if pcm.is_none()||target["signal"]!="exported-pcm/1"||target["sampleRate"]!=16000{
                return Err("E_EVIDENCE: complete Sound edition requires isolated reference PCM".into())
            }
            if q["soundSchedule"]!="window"{
                return phone_sound::observe(self,q,pcm.ok_or("E_EVIDENCE: reference PCM")?,b,cancel.clone())
            }
        }
        if profile==6&&q["voiceContrast"].get("phrasePlan").is_some(){
            if q.get("editionTarget").is_none()||!extended||seed.iter().any(|v|v.as_u64()!=Some(0)){
                return Err("E_SCOPE: sealed fixed-seed Voice sequence required".into())
            }
            return vocal_pair::sequence(self,q,pcm.ok_or("E_EVIDENCE: complete wanted Voice WAV")?,
                foil.ok_or("E_EVIDENCE: complete contrasting Voice WAV")?,b,cancel.clone())
        }
        let visible=|r:&Value,b:&mut Budget<'_>|->Result<Value>{
            let digest=operative::digest_metered("production-probe",r,&mut |n|b.charge(n,0))?;
            let mut answer=json!({"revision":self.source.revision(),"outputDigest":digest,"canonicalWrite":false,"qualityAccepted":false});
            if profile==8&&preview&&q["retainMask"]==true{
                let _=tensor(&r["outputs"]["mask_logits"],4,observation_capacity(b,96)?)?;
                answer["maskLogits"]=r["outputs"]["mask_logits"].clone();
            }else if preview{answer["preview"]=phone_output::preview(profile,r,b,&cancel)?;}
            b.output(&answer)?;Ok(answer)
        };
        let mut details=Value::Null;
        let mut mesh_moments=None;
        let (output,mut errors,scope)=if profile==7{
            let r=self.entailment_output(case,&q["seed"],b,cancel.clone())?;
            let errors=entailment(&r["outputs"]["logits"],target)?;
            (r,errors,"three-way semantic consistency only")
        }else if profile==8{
            let mut labels=m.exports.keys().filter_map(|s|s.strip_prefix("owned/")?.strip_suffix("/perception"));
            let label=labels.next().ok_or("E_INCOMPLETE: perception")?;
            if labels.next().is_some(){return Err("E_AMBIGUOUS: perception".into())}
            let ctx=call(&format!("owned/{label}/context"),json!({"tokens":self.probe_text(&format!("owned/{label}/lexical"),brief,self.probe_input_slots(&format!("owned/{label}/context"),"tokens",b)?,false,b)?}),b)?;
            let r=call(&format!("owned/{label}/perception"),json!({"image":q["image"],"native":ctx["outputs"]["context"]}),b)?;
            if replay||preview{return visible(&r,b)}
            let errors=localization(&r["outputs"]["mask_logits"],target,b)?;
            (r,errors,if target.is_object(){"labelled foreground or absent object, no identity decision"}else{"mask support for an annotated rectangle, no identity decision"})
        }else{
            let adapted=if profile==6{development.as_ref().map(|dev|dev.case_for(self,case,b)).transpose()?}else{None};
            let production_case=adapted.as_ref().unwrap_or(case);
            let (op,mut input)=self.production_inputs(profile,production_case,&q["seed"])?;
            // Prospective controller-refresh comparison uses actual signed
            // capabilities on each arm, not caller-selected phonemes or
            // reference audio. Historical replay and ordinary probes are exact.
            let mut pronunciation_refresh=false;let mut spectral_refresh=false;let mut pitch_refresh=false;let mut score_pitch_refresh=false;
            if let Some(marker)=q.get("voiceControllerRefresh"){
                if marker!="nexus.voice-controller-refresh/1"||profile!=6||q["method"]!="nativeProductionProbe"||replay||preview||development.is_none(){
                    return Err("E_SCOPE: ordinary signed Voice controller refresh comparison".into())
                }
                let phone_empty=input["phones"].as_array().is_some_and(|x|x.is_empty());
                let note_empty=input["notes"].as_array().is_some_and(|x|x.is_empty());
                if (phone_empty&&note_empty)||(!phone_empty&&!note_empty){
                    let pid=m.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed Voice profile")?.object.to_string();
                    let pr=self.source.record("objects",&pid,b)?.ok_or("E_INCOMPLETE: signed Voice profile object")?;
                    let id=pr["payload"]["content"]["executable.production"][0].as_str().ok_or("E_INCOMPLETE: signed Voice production")?;
                    let card=self.source.record("objects",id,b)?.ok_or("E_INCOMPLETE: signed Voice controller")?;
                    use crate::native_program::{voice_pronunciation_choice as choice,voice_spectral_realization as spectrum,voice_pitch_realization as pitch};
                    if !note_empty&&!phone_empty{
                        if card["payload"]["scorePitchRealizationPolicy"]==pitch::SCORE_POLICY{
                            input["voiceScorePitchRealizationPolicy"]=json!(pitch::SCORE_POLICY);score_pitch_refresh=true;
                        }
                    }else{
                        if card["payload"]["pronunciationChoicePolicy"]==choice::POLICY{
                            input["voicePronunciationChoice"]=json!(choice::POLICY);input["voicePronunciationLanguage"]=json!("");pronunciation_refresh=true;
                        }
                        if card["payload"]["pitchRealizationPolicy"]==pitch::POLICY{
                            input["voicePitchRealizationPolicy"]=json!(pitch::POLICY);pitch_refresh=true;
                        }
                        if card["payload"]["spectralRealizationPolicy"]==spectrum::POLICY{
                            input["voiceSpectralRealizationPolicy"]=json!(spectrum::POLICY);spectral_refresh=true;
                        }
                    }
                }
            }
            if profile==6&&foil.is_some(){
                // Same producer envelope as nativeVoicePhrase, including
                // an explicitly empty Knowledge list on the absence arm.
                input["visualKnowledge"]=json!([]);
            }
            let r=if let Some(rules)=knowledge{
                let bytes=crate::native_program::value_bytes(rules,b.limits.memory_bytes,0)?;
                // Account for the request, its input clone and invoke envelope.
                let free=b.limits.memory_bytes.checked_sub(bytes.saturating_mul(3)).filter(|n|*n>0)
                    .ok_or("E_RESOURCE_EXHAUSTED: comparison rule projection")?;
                b.charge(bytes.div_ceil(64),0)?;
                b.with_memory_cap(free,|b|{
                    input["visualKnowledge"]=rules.clone();
                    call(&format!("produce/{op}"),input,b)
                })?
            }else{call(&format!("produce/{op}"),input,b)?};
            if replay||preview{return visible(&r,b)}
            if profile==4&&q.get("editionTarget").is_some(){
                return phone_animation::observe(self,q,pcm.ok_or("E_EVIDENCE: sealed APNG")?,Some(&r),None,b,&cancel)
            }
            let p=&r["objects"][1]["payload"];
            if !p.is_object(){return Err("E_INCOMPLETE: missing operational observation".into())}
            if pronunciation_refresh&&p["pronunciationChoice"]["policy"]!=crate::native_program::voice_pronunciation_choice::POLICY{
                return Err("E_INTEGRITY: actual acquired pronunciation refresh not executed".into())
            }
            if pitch_refresh&&p["pitchRealization"]["policy"]!=crate::native_program::voice_pitch_realization::POLICY{
                return Err("E_INTEGRITY: actual acquired pitch refresh not executed".into())
            }
            if score_pitch_refresh&&p["pitchRealization"]["policy"]!=crate::native_program::voice_pitch_realization::SCORE_POLICY{
                return Err("E_INTEGRITY: actual acquired score pitch refresh not executed".into())
            }
            if spectral_refresh&&p["spectralRealization"]["policy"]!=crate::native_program::voice_spectral_realization::POLICY{
                return Err("E_INTEGRITY: actual acquired spectral refresh not executed".into())
            }
            let (errors,scope)=match profile{
                1|2=>(phone_output::visual(&r,target,b,&cancel)?,if target.get("detail").is_some(){"native pixel detail and reduced PNG reference"}else{"32 × 32 PNG projection"}),
                3=>{
                    let observed=if target.is_object()&&q.get("editionTarget").is_some(){
                        // Only now, with the signed GLB already completed,
                        // read the held model and compute its measurements.
                        let file=pcm.ok_or("E_EVIDENCE: isolated Geometry GLB")?;
                        let (moments,views)=phone_geometry::compare(file,&r,target,b,&cancel)?;
                        mesh_moments=Some(moments);
                        Some(views)
                    }else{None};
                    let mut errors=geometry(p,mesh_moments.as_ref().unwrap_or(target),b)?;
                    if let Some(extra)=observed{
                        let map=errors.as_object_mut().ok_or("E_TYPE: Geometry metrics")?;
                        for (name,metric) in extra.as_object().ok_or("E_TYPE: Geometry views")?{
                            map.insert(name.clone(),metric.clone());
                        }
                    }
                    if extended{
                        let checks=link_evidence::observe(&p["asset"],b)?;
                        for field in ["disconnectedVertexLinks","branchedVertexLinks"]{errors[field]=checks[field].clone();}
                    }
                    (errors,if mesh_moments.is_some()&&target.get("materialViews").is_some(){
                        "four unlit rest views of the actual textured GLB plus near and hidden surfaces at rest and opposed skin poses; no anatomical, lighting or artistic acceptance"
                    }else if mesh_moments.is_some(){"orthographic near and hidden surfaces at rest and two opposed skin poses; no anatomical or material quality claim"}
                        else{"mesh incidence, proportions and skin binding"})
                },
                4=>{let mut measured=motion_evidence::measure(p,target,b)?;details=measured["details"].take();
                    (measured["errors"].take(),"multiscale bidirectionally checked screen correspondence; excludes inferred articulated contacts")},
                5|6=>{
                    let rate=usize::try_from(r["objects"][0]["payload"]["sampleRate"].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: actual produced audio clock")?)?;
                    let observed=if let Some(dev)=development{
                        if p["instruction"]!=case["brief"]||profile==5&&p["score"]!=case["argument"]||
                            profile==6&&p["notes"]!=production_case["notes"]{
                            return Err("E_INTEGRITY: changed development score or instruction".into())
                        }
                        if profile==6{
                            let limit=observation_capacity(b,128)?;
                            let phones=case["argument"].as_array().filter(|v|v.len()<=limit)
                                .ok_or("E_SHAPE: automatic speech or explicit phone sequence")?;
                            if !phones.is_empty(){
                                let spoken=array(&p["timeline"]["segments"],observation_capacity(b,128)?)?;
                                b.charge(phones.len()as u64*32,0)?;
                                if spoken.len()!=phones.len()||spoken.iter().zip(phones).any(|(s,n)|s["phone"]!=*n){
                                    return Err("E_INTEGRITY: altered development phones".into())
                                }
                            }
                        }
                        let (measured,receipt)=dev.observe(&r,profile==6,rate,b,&cancel)?;
                        if profile==5&&receipt["exportedSamples"]!=p["audio"]["shape"][2]{
                            return Err("E_INCOMPLETE: truncated development performance".into())
                        }
                        details=receipt;
                        measured
                    }else if let Some(file)=pcm{
                        if profile==6&&p["notes"]!=case["notes"]{return Err("E_INTEGRITY: altered note request".into())}
                        phone_pcm::observe(&r,target,profile==6,rate,file,foil.map(|f|(&q["voiceContrast"],f)),b,&cancel)?
                    }else{acoustic(p,target,profile==6,rate,extended,b)?};
                    let scope=if q.get("developmentWave").is_some(){
                        "delivered WAV against a complete development signal at its reference clock; no independent, musical or linguistic acceptance"
                    }else if observed.get("contrastMiss").is_some(){
                        "one independently labeled vocal contrast in delivered PCM, not general understanding or speaker identity"
                    }else{"acoustic reference only, excludes musical intent, language and speaker identity"};
                    (observed,scope)
                },
                _=>(tree_errors(&p["typedTree"],target,b)?,"proposal tree and expected facts only, downstream operation untested")
            };
            (r,errors,scope)
        };
        if let Some(reference)=q.get("editionTarget"){
            edition::observe(profile,&output,case,mesh_moments.as_ref().unwrap_or(reference),&mut errors,b,&cancel)?;
        }
        let digest=operative::digest_metered("production-probe", &output,&mut |n|b.charge(n,0))?;
        let mut r=json!({"revision":self.source.revision(),"outputDigest":digest,"errors":errors,"scope":scope,
            "details":details,"qualityAccepted":false,"canonicalWrite":false});
        if knowledge.is_some(){r["jointProducerSha256"]=q["producerSha256"].clone();}
        b.output(&r)?;Ok(r)
        })
    }
}
