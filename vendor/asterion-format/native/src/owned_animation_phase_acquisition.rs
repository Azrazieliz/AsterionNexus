//! E04 observation and bounded harmonic fitting from actual temporal codec
//! state. The result is provisional and never confers production authority.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

const BASIS:&str="cos-then-sin-for-each-increasing-harmonic";
fn integer(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual phase extent")?)?)}
fn positive(v:&Value)->Result<usize>{let n=integer(v)?;if n==0{Err("E_RANGE: positive phase extent required".into())}else{Ok(n)}}
fn real(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: finite phase scalar".into())}
fn count(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: admitted phase workspace extent".into())}
fn tariff(a:usize,z:usize)->Result<u64>{Ok(u64::try_from(count(a,z)?)?)}
fn zeros(n:usize,b:&mut Budget)->Result<Vec<f64>>{b.reserve(tariff(n,8)?.checked_add(64).ok_or("E_LIMIT: numeric phase memory")?)?;let mut v=Vec::new();v.try_reserve_exact(n)?;v.resize(n,0.);Ok(v)}

#[derive(Clone,Copy,PartialEq,Eq)]
struct Clock{n:i128,d:i128}
impl Clock{
    fn new(n:i128,d:i128)->Result<Self>{
        if d<=0{return Err("E_CLOCK: positive capture time denominator".into());}
        let (mut a,mut z)=(n.unsigned_abs(),d as u128);
        while z!=0{(a,z)=(z,a%z);}
        let div=i128::try_from(a)?;
        Ok(Self{n:n/div,d:d/div})
    }
    fn read(value:&Value)->Result<Self>{
        let n=value["numerator"].as_i64().map(i128::from).or_else(||value["numerator"].as_u64().map(i128::from)).ok_or("E_CLOCK: exact capture numerator")?;
        let d=value["denominator"].as_u64().map(i128::from).ok_or("E_CLOCK: exact capture denominator")?;
        Self::new(n,d)
    }
    fn mul(self,count:i128)->Result<Self>{Self::new(self.n.checked_mul(count).ok_or("E_CLOCK: capture lattice product overflow")?,self.d)}
    fn sub(self,z:Self)->Result<Self>{
        // Use the common-denominator gcd before multiplying. No floating
        // time or display-rounded frame rate enters source admission.
        let (mut a,mut r)=(self.d,z.d);
        while r!=0{(a,r)=(r,a%r);}
        let (left,right)=(z.d/a,self.d/a);
        let n=self.n.checked_mul(left).and_then(|n|n.checked_sub(z.n.checked_mul(right)?)).ok_or("E_CLOCK: exact source interval overflow")?;
        let d=self.d.checked_mul(left).ok_or("E_CLOCK: exact source denominator overflow")?;
        Self::new(n,d)
    }
}
pub(crate) fn project_window(decoded:&mut Value,alignment:&Value,p:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let w=positive(&p["width"])?;let h=positive(&p["height"])?;
    let expected=positive(&p["windowFrames"])?;let stride=positive(&p["codecFactor"])?;
    let channels=positive(&p["channels"])?;
    if !matches!(channels,3|4)||expected%stride!=0{return Err("E_SHAPE: owned source codec phase window topology".into());}
    let decoded_count=positive(&decoded["native"]["frameCount"])?;
    let kept=&decoded["native"]["retainedPixelWindow"];
    let (retained_first,retained_count)=if kept.is_null(){(0,decoded_count)}
        else{(integer(&kept["start"])?,positive(&kept["count"])?)};
    let decoded_channels=positive(&decoded["frames"]["shape"][1])?;
    if !(decoded_channels==4||decoded_channels==channels)||
        decoded["frames"]["shape"]!=json!([1,decoded_channels,retained_count,h,w])||decoded["native"]["width"]!=w||decoded["native"]["height"]!=h{
        return Err("E_SHAPE: actual source capture must agree with the enrolled codec canvas and complete window".into());
    }
    let declared=alignment["mime"].as_str().ok_or("E_TYPE: actual authorized capture MIME")?;
    let container=decoded["native"]["source"]["container"].as_str().ok_or("E_TYPE: actual capture container")?;
    if !matches!((container,declared),("quicktime","video/quicktime"|"video/mp4")|("webm","video/webm")|("ivf","video/x-ivf")){
        return Err("E_TYPE: actual packet-timed video source and independently pinned MIME must agree".into());
    }
    let begin=integer(&alignment["startFrame"])?;
    let zero=integer(&alignment["phaseZeroFrame"])?;
    let terminal=integer(&alignment["terminalFrame"])?;
    let period=positive(&alignment["periodFrames"])?;
    let last=begin.checked_add(expected-1).filter(|n|*n<decoded_count).ok_or("E_CLOCK: incomplete original phase capture window")?;
    if zero.checked_add(period)!=Some(terminal)||terminal>=decoded_count||period%stride!=0||begin.abs_diff(zero)%stride!=0{
        return Err("E_CLOCK: original independently observed terminal and codec lattice disagree".into());
    }
    let source_positions=decoded["positions"].as_array().filter(|x|x.len()==decoded_count).ok_or("E_CLOCK: actual original packet positions")?;
    if !kept.is_null()&&(decoded["durations"].as_array().map(Vec::len)!=Some(decoded_count)||
        decoded["native"]["declaredDurations"].as_array().map(Vec::len)!=Some(decoded_count)){
        return Err("E_CLOCK: a retained phase window still needs the actual complete packet timing record".into());
    }

    let cadence=Clock::read(&alignment["cadence"])?;
    let actual_zero=Clock::read(&source_positions[zero])?;
    if cadence.n<=0||actual_zero!=Clock::read(&alignment["phaseZeroTime"])?
        ||Clock::read(&source_positions[terminal])?!=Clock::read(&alignment["terminalTime"])?{
        return Err("E_CLOCK: actual separately observed phase landmarks or cadence were not reproduced".into());
    }
    for i in begin.min(zero)..=last.max(terminal){
        b.charge(128,c)?;
        let offset=i128::try_from(i)?-i128::try_from(zero)?;
        if Clock::read(&source_positions[i])?.sub(actual_zero)?!=cadence.mul(offset)?{
            return Err("E_CLOCK: variable, missing or different source presentation samples cannot enter a fixed latent phase lattice".into());
        }
    }
    if retained_first.checked_add(retained_count).is_none_or(|end|end>decoded_count){
        return Err("E_CLOCK: actual retained pixels exceed their original presentation lattice".into());
    }
    let local_first=begin.checked_sub(retained_first)
        .filter(|start|start.checked_add(expected).is_some_and(|end|end<=retained_count))
        .ok_or("E_CLOCK: owned phase decode did not retain its admitted source window")?;
    let area=count(w,h)?;let frame_band=count(expected,area)?;
    let decoded_extent=count(count(decoded_channels,retained_count)?,area)?;
    let values=decoded["frames"]["values"].as_array().filter(|v|v.len()==decoded_extent)
        .ok_or("E_SHAPE: complete decoded phase capture tensor")?;
    let extent=count(channels,frame_band)?;
    let transferred=local_first==0&&retained_count==expected&&channels==decoded_channels;
    b.reserve(8192)?;
    let mut retained=Vec::new();
    if !transferred{b.reserve(tariff(extent,64)?)?;retained.try_reserve_exact(extent)?;}
    // Exact motion fingerprints come from the actual decoded tensor in the
    // same pass as the crop. A different container or shifted subset is not
    // enough to hide reuse of two identical changing, nonuniform frames.
    let fingerprint_memory=tariff(expected,448)?.checked_add(8192).ok_or("E_LIMIT: actual decoded phase fingerprint scratch")?;
    b.reserve(fingerprint_memory)?;
    let mut frame_hashes=Vec::new();frame_hashes.try_reserve_exact(expected)?;
    let mut nonuniform=vec![false;expected];
    let seed=|domain:&[u8]|{
        let mut hash=Sha256::new();hash.update(domain);
        for axis in [w,h,channels]{hash.update((axis as u64).to_le_bytes());}
        hash
    };
    for _ in 0..expected{frame_hashes.push(seed(b"ASTERION/native-exact-phase-frame/v1\0"));}
    let mut hash_bytes=[0u8;8192];
    for channel in 0..channels{
        let start=count(channel*retained_count+local_first,area)?;
        for frame in 0..expected{
            let first=start+count(frame,area)?;
            let pixels=&values[first..first+area];
            let mut origin=None;
            for chunk in pixels.chunks(1024){
                b.charge(tariff(chunk.len(),24)?,c)?;
                if !transferred{retained.extend_from_slice(chunk);}
                for (i,value) in chunk.iter().enumerate(){
                    let v=real(value)?;
                    if !(-1. ..=1.).contains(&v){return Err("E_RANGE: decoded original phase sample outside its signed codec domain".into());}
                    let bits=if v==0.{0}else{v.to_bits()};
                    if let Some(first)=origin{nonuniform[frame]|=first!=bits;}else{origin=Some(bits);}
                    hash_bytes[i*8..(i+1)*8].copy_from_slice(&bits.to_le_bytes());
                }
                frame_hashes[frame].update(&hash_bytes[..chunk.len()*8]);
            }
        }
    }
    let frames=frame_hashes.into_iter().map(|value|<[u8;32]>::from(value.finalize())).collect::<Vec<_>>();
    let varies=frames.windows(2).any(|row|row[0]!=row[1]);
    let mut transitions=Vec::new();
    for (i,pair) in frames.windows(2).enumerate(){
        b.charge(128,c)?;
        if pair[0]==pair[1]||!nonuniform[i]||!nonuniform[i+1]{continue;}
        let mut digest=seed(b"ASTERION/native-exact-phase-changing-pair/v1\0");
        digest.update(pair[0]);digest.update(pair[1]);
        transitions.push(format!("{:x}",digest.finalize()));
    }
    drop((frames,nonuniform));b.release(fingerprint_memory);
    b.reserve(tariff(transitions.len(),128)?)?;
    let origin=i64::try_from(i128::try_from(begin)?-i128::try_from(zero)?)?;
    let mut result=json!({"media":{"shape":[1,channels,expected,h,w],"values":null,"dtype":"f32"},
        "observation":{"sourceSha256":decoded["sourceSha256"],"originFrame":origin,"periodFrames":period,
            "startFrame":begin,"endFrameInclusive":last,"phaseZeroFrame":zero,"terminalFrame":terminal,
            "startTime":source_positions[begin],"endTime":source_positions[last],"cadence":alignment["cadence"],
            "track":decoded["native"]["source"]["track"],"container":container,
            "vp8DependencyPacketWindow":decoded["native"]["source"]["phaseDependencyPacketWindow"],
            "actualPacketClock":true,"materializedSourcePixelFrames":retained_count,"transferredRetainedPixelStorage":transferred,"temporalPixelsVary":varies,
            "exactChangingNonuniformFramePairs":transitions,"sourceWindowFrames":expected,"frameReuse":false,"pixelDomain":"owned-source-codec-signed-unit-code-values"}});
    result["media"]["values"]=if transferred{decoded["frames"]["values"].take()}else{Value::Array(retained)};
    Ok(result)
}

fn topology(p:&Value)->Result<(usize,usize,usize)>{
    let s=p["latentShape"].as_array().filter(|v|v.len()==5&&v[0]==1).ok_or("E_SHAPE: enrolled temporal latent topology")?;
    let channels=positive(&s[1])?;let times=positive(&s[2])?;let area=count(positive(&s[3])?,positive(&s[4])?)?;
    if times<2{return Err("E_SHAPE: independent phase acquisition requires more than one actual latent time cell".into());}
    Ok((channels,times,area))
}
pub(crate) fn summarize(value:&Value,p:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let(channels,times,area)=topology(p)?;let size=count(channels,times)?;
    let extent=count(size,area)?;
    if value["shape"]!=p["latentShape"]{return Err("E_SHAPE: reopened source codec latent has a different topology".into());}
    let input=value["values"].as_array().filter(|v|v.len()==extent).ok_or("E_SHAPE: exact observed source codec latent extent")?;
    let max=real(&p["maximumObservedLatentMagnitude"])?;
    if max<=0.||max>f64::from(f32::MAX){return Err("E_RANGE: admitted observed codec range".into());}
    b.reserve(tariff(size,128)?.checked_add(4096).ok_or("E_LIMIT: actual source channel moment storage")?)?;
    let mut moments=Vec::new();moments.try_reserve_exact(size)?;
    for row in input.chunks_exact(area){
        let(mut mean,mut sum)=(0.,0.);
        for (i,sample) in row.iter().enumerate(){
            if i%1024==0{b.charge(tariff((area-i).min(1024),14)?,c)?;}
            let n=real(sample)?;
            if n.abs()>max{return Err("E_RANGE: observed latent exceeds the enrolled numerical support".into());}
            let delta=n-mean;
            mean+=delta/(i+1)as f64;
            sum+=delta*(n-mean);
        }
        let variance=(sum/area as f64).max(0.);
        if !mean.is_finite()||!variance.is_finite(){return Err("E_NUMERIC: unresolved measured temporal latent moments".into());}
        moments.push([mean,variance]);
    }
    Ok(json!({"latentShape":p["latentShape"],"moments":moments,"cellsPerMoment":area,
        "spatialResidualRetained":true}))
}

struct Rows<'a>{phase:&'a [Value],moments:&'a[Value],root:&'a str,partition:&'a str,transitions:&'a[Value]}
fn evidence<'a>(row:&'a Value,p:&Value,features:usize,times:usize,channels:usize,area:usize,b:&mut Budget,c:&AtomicBool)->Result<Rows<'a>>{
    b.charge(128,c)?;
    let phase=&row["phase"];
    let statistics=&row["statistics"];
    if phase["channelOrder"]!=BASIS||phase["phase"]["shape"]!=json!([1,features,times])
        ||statistics["latentShape"]!=p["latentShape"]||statistics["spatialResidualRetained"]!=true
        ||statistics["cellsPerMoment"]!=area||row["observation"]["actualPacketClock"]!=true||row["observation"]["temporalPixelsVary"]!=true{
        return Err("E_BINDING: genuine phase-temporal training observation scope".into());
    }
    let phase=phase["phase"]["values"].as_array().filter(|v|count(features,times).ok()==Some(v.len())).ok_or("E_SHAPE: native harmonic phase features")?;
    for entry in phase{b.charge(4,c)?;if real(entry)?.abs()>1.{return Err("E_RANGE: actual cyclic feature range".into());}}
    let moments=statistics["moments"].as_array().filter(|v|count(channels,times).ok()==Some(v.len())).ok_or("E_SHAPE: native observed latent moments")?;
    let root=row["root"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: stable phase evidence root")?;
    let partition=row["partition"].as_str().filter(|p|matches!(*p,"fit"|"calibrate"|"check")).ok_or("E_BINDING: actual disjoint capture partition")?;
    let transitions=row["observation"]["exactChangingNonuniformFramePairs"].as_array()
        .ok_or("E_BINDING: actual independently decoded temporal transition evidence")?;
    let frames=positive(&p["sourceWindowFrames"])?;
    if positive(&row["observation"]["sourceWindowFrames"])?!=frames||transitions.len()>=frames{
        return Err("E_BINDING: temporal transition evidence disagrees with signed decoded frame count".into());
    }
    Ok(Rows{phase,moments,root,partition,transitions})
}
fn features(row:&Rows<'_>,time:usize,times:usize,target:&mut[f64])->Result<()>{
    target[0]=1.;
    for(i,x)in target.iter_mut().enumerate().skip(1){*x=real(&row.phase[(i-1)*times+time])?;}
    Ok(())
}
fn measured(row:&Rows<'_>,t:usize,channel:usize,times:usize)->Result<(f64,f64)>{
    let moment=row.moments[channel*times+t].as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: finite actual phase latent moment pair")?;
    let (a,z)=(real(&moment[0])?,real(&moment[1])?);
    if z<0.{return Err("E_RANGE: measured spatial variance is not negative".into());}Ok((a,z))
}
fn regress(rows:&[Rows<'_>],terms:usize,times:usize,channels:usize,minimum:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<f64>,f64)>>{
    let mut matrix=zeros(count(terms,terms)?,b)?;let mut rhs=zeros(count(channels,terms)?,b)?;
    let mut x=zeros(terms,b)?;
    let mut fitted=0usize;
    for row in rows.iter().filter(|r|r.partition=="fit"){
        for time in 0..times{
            b.charge(tariff(count(terms,terms.checked_add(channels).ok_or("E_LIMIT: phase feature work")?)?,8)?,c)?;
            features(row,time,times,&mut x)?;
            for i in 0..terms{for j in 0..=i{matrix[i*terms+j]+=x[i]*x[j];}}
            for channel in 0..channels{let(y,_)=measured(row,time,channel,times)?;for i in 0..terms{rhs[channel*terms+i]+=x[i]*y;}}
            fitted=fitted.checked_add(1).ok_or("E_LIMIT: phase samples")?;
        }
    }
    if fitted<terms{return Ok(None);}
    // The rank test uses the *unregularized* observed Gram matrix. An
    // artificial diagonal cannot hide absent phase observations.
    let mut min_pivot:f64=1.;
    for i in 0..terms{for j in 0..=i{
        b.charge(u64::try_from(j)?.saturating_mul(4).saturating_add(32),c)?;
        let correction=(0..j).map(|k|matrix[i*terms+k]*matrix[j*terms+k]).sum::<f64>();
        let term=matrix[i*terms+j]-correction;
        if i==j{
            let ratio=term/(fitted as f64);
            if !ratio.is_finite()||ratio<minimum{return Ok(None);}
            min_pivot=min_pivot.min(ratio);
            matrix[i*terms+j]=term.sqrt();
        }else{matrix[i*terms+j]=term/matrix[j*terms+j];}
    }}
    let mut coefficient=zeros(count(channels,terms)?,b)?;
    for channel in 0..channels{
        let span=&mut coefficient[channel*terms..(channel+1)*terms];
        for i in 0..terms{
            b.charge(tariff(i+1,8)?,c)?;
            span[i]=(rhs[channel*terms+i]-(0..i).map(|j|matrix[i*terms+j]*span[j]).sum::<f64>())/matrix[i*terms+i];
        }
        for i in (0..terms).rev(){
            b.charge(tariff(terms-i,8)?,c)?;
            span[i]=(span[i]-(i+1..terms).map(|j|matrix[j*terms+i]*span[j]).sum::<f64>())/matrix[i*terms+i];
        }
        if span.iter().any(|v|!v.is_finite()){return Ok(None);}
    }
    Ok(Some((coefficient,min_pivot)))
}
struct Errors{actual:f64,shuffled:f64,spatial:f64}
fn errors(row:&Rows<'_>,beta:&[f64],terms:usize,times:usize,channels:usize,b:&mut Budget,c:&AtomicBool)->Result<Errors>{
    let before=b.live_bytes;
    let result=(||->Result<Errors>{
        let mut x=zeros(terms,b)?;let mut permuted=zeros(terms,b)?;
        let(mut actual,mut shuffled,mut spatial)=(0.,0.,0.);
        // The predeclared one-cell cyclic shift is a deterministic fixed
        // derangement, never chosen after evaluation or fed into fitting.
        for time in 0..times{
            features(row,time,times,&mut x)?;
            features(row,(time+1)%times,times,&mut permuted)?;
            for channel in 0..channels{
                b.charge(tariff(terms,12)?.saturating_add(32),c)?;
                let (y,var)=measured(row,time,channel,times)?;
                let weights=&beta[channel*terms..(channel+1)*terms];
                let predict=|feat:&[f64]|weights.iter().zip(feat).map(|(a,z)|a*z).sum::<f64>();
                actual+=(y-predict(&x)).powi(2)+var;
                shuffled+=(y-predict(&permuted)).powi(2)+var;spatial+=var;
            }
        }
        let n=count(times,channels)? as f64;
        let result=Errors{actual:(actual/n).sqrt(),shuffled:(shuffled/n).sqrt(),spatial:(spatial/n).sqrt()};
        if [result.actual,result.shuffled,result.spatial].iter().any(|n|!n.is_finite()){return Err("E_NUMERIC: actual phase held-out error overflow".into());}
        Ok(result)
    })();
    b.live_bytes=before;result
}
pub(crate) fn fit(input:&Value,p:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let before=b.live_bytes;
    let result=fit_scoped(input,p,b,c);
    b.live_bytes=before;
    if let Ok(value)=&result{
        let n=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(before),0)?;
        b.charge(n.div_ceil(8)+1,c)?;b.reserve(n)?;
    }
    result
}
fn fit_scoped(input:&Value,p:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let(channels,times,area)=topology(p)?;
    let h=positive(&p["harmonics"])?;let terms=count(h,2)?.checked_add(1).ok_or("E_LIMIT: finite harmonic terms")?;
    let input=input.as_array().filter(|a|!a.is_empty()&&a.len()<=integer(&p["maximumHistories"]).unwrap_or(0)).ok_or("E_LIMIT: bounded phase observations")?;
    b.reserve(tariff(input.len(),8192)?.checked_add(tariff(count(channels,terms)?,128)?).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: phase evidence output extent")?)?;
    let mut observed=Vec::new();observed.try_reserve_exact(input.len())?;
    for row in input{observed.push(evidence(row,p,terms-1,times,channels,area,b,c)?);}
    let mut sizes=[0usize;3];
    let mut transition_owners=BTreeMap::<&str,&str>::new();
    for(index,row)in observed.iter().enumerate(){
        for old in &observed[..index]{
            b.charge((row.root.len()as u64).saturating_add(16),c)?;
            if row.root==old.root{return Err("E_BINDING: repeated capture root in actual phase fit".into());}
        }
        for value in row.transitions{
            b.charge(288,c)?;
            let digest=value.as_str().filter(|s|s.len()==64&&s.as_bytes().iter().all(|n|matches!(*n,b'0'..=b'9'|b'a'..=b'f')))
                .ok_or("E_BINDING: canonical actual temporal transition fingerprint")?;
            match transition_owners.entry(digest){
                std::collections::btree_map::Entry::Occupied(prior) if *prior.get()!=row.root=>
                    return Err("E_EVIDENCE: distinct phase histories reuse an exact changing original frame pair".into()),
                std::collections::btree_map::Entry::Vacant(new)=>{b.reserve(192)?;new.insert(row.root);},
                _=>{},
            }
        }
        sizes[match row.partition{"fit"=>0,"calibrate"=>1,_=>2}]+=1;
    }
    let examined=transition_owners.len();
    drop(transition_owners);b.release(tariff(examined,192)?);
    let alpha_n=positive(&p["miscoverageNumerator"])?;let alpha_d=positive(&p["miscoverageDenominator"])?;
    if alpha_n>=alpha_d{return Err("E_RANGE: exact conformal miscoverage policy".into());}
    let k=count(sizes[1].checked_add(1).ok_or("E_LIMIT: actual independent calibration count")?,alpha_d-alpha_n)?.div_ceil(alpha_d);
    let pivot=real(&p["minimumPivotRatio"])?;
    let magnitude=real(&p["maximumCoefficientMagnitude"])?;
    let max_source=real(&p["maximumSourceMagnitude"])?;
    let max_rmse=real(&p["maximumHeldoutRmse"])?;
    let improvement=real(&p["minimumShuffleImprovement"])?;
    if !(0.<pivot&&pivot<=1.&&magnitude>0.&&max_source>0.&&max_rmse>0.&&improvement>0.){
        return Err("E_RANGE: actual enrolled phase fit and independent evidence policy".into());
    }
    let unresolved=|reason|json!({"state":reason,"bias":null,"coefficients":null,"minimumPivotRatio":null,
        "calibratedRmse":null,"calibration":[],"checks":[],"partitionSizes":sizes,
        "distinctDecodedChangingFramePairs":examined,"checkedOperator":false});
    for (i,key) in ["minimumFitHistories","minimumCalibrationHistories","minimumCheckHistories"].iter().enumerate(){
        if sizes[i]<positive(&p[*key])?{return Ok(unresolved("insufficient-independent-captures"));}
    }
    if k==0||k>sizes[1]{return Ok(unresolved("insufficient-calibration-for-enrolled-miscoverage"));}
    let Some((beta,rank))=regress(&observed,terms,times,channels,pivot,b,c)? else{return Ok(unresolved("phase-basis-not-identifiable"));};
    if beta.iter().any(|n|n.abs()>magnitude)||beta.chunks_exact(terms).any(|row|row.iter().map(|n|n.abs()).sum::<f64>()>max_source)
        ||beta.chunks_exact(terms).all(|row|row[1..].iter().all(|n|*n==0.)){
        return Ok(unresolved("fitted-phase-effect-outside-enrolled-source-domain"));
    }
    let mut calibration=Vec::new();calibration.try_reserve_exact(sizes[1])?;
    let mut scores=Vec::new();scores.try_reserve_exact(sizes[1])?;
    for row in observed.iter().filter(|r|r.partition=="calibrate"){
        let e=errors(row,&beta,terms,times,channels,b,c)?;scores.push(e.actual);
        b.reserve((row.root.len()as u64).saturating_mul(2))?;
        calibration.push(json!({"root":row.root,"captureRmse":e.actual,"spatialBroadcastFloorRmse":e.spatial}));
    }
    b.charge(tariff(count(scores.len(),usize::BITS as usize)?,8)?,c)?;
    scores.sort_unstable_by(f64::total_cmp);
    let uncertainty=scores[k-1];
    let mut checks=Vec::new();checks.try_reserve_exact(sizes[2])?;
    let mut passed=uncertainty<=max_rmse;
    for row in observed.iter().filter(|r|r.partition=="check"){
        let e=errors(row,&beta,terms,times,channels,b,c)?;
        let admitted=e.actual<=max_rmse&&e.actual<=uncertainty&&e.shuffled-e.actual>=improvement;
        passed&=admitted;
        b.reserve((row.root.len()as u64).saturating_mul(2))?;
        checks.push(json!({"root":row.root,"truePhaseError":e.actual,"shuffledPhaseError":e.shuffled,
            "spatialBroadcastFloorRmse":e.spatial,"withinCalibratedCaptureError":e.actual<=uncertainty,
            "admitted":admitted}));
    }
    let bias=beta.chunks_exact(terms).map(|row|row[0]).collect::<Vec<_>>();
    let coefficients=beta.chunks_exact(terms).map(|row|&row[1..]).collect::<Vec<_>>();
    Ok(json!({"state":if passed{"measured-candidate-with-disjoint-checks"}else{"heldout-phase-lift-not-supported"},
        "bias":bias,"coefficients":coefficients,"minimumPivotRatio":rank,"calibratedRmse":uncertainty,
        "calibration":calibration,"checks":checks,"partitionSizes":sizes,
        "distinctDecodedChangingFramePairs":examined,"checkedOperator":passed,
        "numericMethod":"unregularized-capture-fit-and-split-conformal-residual-rank",
        "miscoverage":{"numerator":alpha_n,"denominator":alpha_d},"finiteCalibrationRank":k,
        "comparison":"source-codec-latent-capture-rmse-vs-fixed-shuffled-phase",
        "guaranteeScope":"capture-distribution-only-under-exchangeability;not-heldout-production-or-closure"}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn clock(n:usize)->Value{json!({"numerator":n,"denominator":30})}
    fn capture()->Value{
        let values=(0..4).flat_map(|ch|(0..8).map(move |frame|f64::from(frame)/10.+f64::from(ch)/100.)).collect::<Vec<_>>();
        json!({"native":{"frameCount":8,"width":1,"height":1,"source":{"container":"quicktime","track":7}},
            "frames":{"shape":[1,4,8,1,1],"values":values},"positions":(0..8).map(clock).collect::<Vec<_>>(),
            "sourceSha256":"a".repeat(64)})
    }
    fn alignment()->Value{json!({"mime":"video/quicktime","startFrame":1,"phaseZeroFrame":1,"terminalFrame":7,
        "periodFrames":6,"phaseZeroTime":clock(1),"terminalTime":clock(7),"cadence":clock(1)})}
    #[test]
    fn actual_distinct_packet_frames_enter_exact_temporal_source_crop()->Result<()>{
        let p=json!({"width":1,"height":1,"windowFrames":4,"codecFactor":2,"channels":3});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=capture();let got=project_window(&mut source.clone(),&alignment(),&p,&mut b,&c)?;
        assert_eq!(got["media"]["shape"],json!([1,3,4,1,1]));
        assert_eq!(got["media"]["values"][0],source["frames"]["values"][1]);
        assert_eq!(got["media"]["values"][3],source["frames"]["values"][4]);
        assert_eq!(got["media"]["values"][4],source["frames"]["values"][9]);
        assert_eq!(got["observation"]["track"],7);
        let mut bad=source.clone();bad["positions"][5]=clock(6);
        assert!(project_window(&mut bad,&alignment(),&p,&mut b,&c).is_err());
        let mut still=source.clone();still["frames"]["values"]=json!(vec![0.;32]);
        assert_eq!(project_window(&mut still,&alignment(),&p,&mut b,&c)?["observation"]["temporalPixelsVary"],false);
        Ok(())
    }
    fn row(root:&str,partition:&str,offset:f64)->Value{
        json!({"root":root,"partition":partition,
            "phase":{"channelOrder":BASIS,"phase":{"shape":[1,2,4],"values":[1.,0.,-1.,0.,0.,1.,0.,-1.]}},
            "statistics":{"latentShape":[1,1,4,1,2],"cellsPerMoment":2,"spatialResidualRetained":true,
                "moments":[[3.+offset,0.04],[2.+offset,0.04],[-1.+offset,0.04],[0.+offset,0.04]]},
            "observation":{"actualPacketClock":true,"temporalPixelsVary":true,"sourceWindowFrames":4,"exactChangingNonuniformFramePairs":[]}})
    }
    fn policy()->Value{json!({"latentShape":[1,1,4,1,2],"sourceWindowFrames":4,"harmonics":1,"maximumHistories":8,"miscoverageNumerator":1,
        "miscoverageDenominator":2,"minimumFitHistories":1,"minimumCalibrationHistories":2,"minimumCheckHistories":1,
        "minimumPivotRatio":0.1,"maximumCoefficientMagnitude":4.,"maximumSourceMagnitude":5.,
        "maximumHeldoutRmse":0.4,"minimumShuffleImprovement":0.01})}
    #[test]
    fn rewrapped_shifted_windows_with_the_same_real_changing_pair_cannot_cross_fit_and_check()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<27);
        let p=json!({"width":2,"height":1,"windowFrames":4,"codecFactor":1,"channels":3});
        let make=|pin:&str,begin:usize|{
            let mut src=capture();src["native"]["width"]=json!(2);src["sourceSha256"]=json!(pin.repeat(64));
            src["frames"]["shape"]=json!([1,4,8,1,2]);
            let pixels=(0..4).flat_map(|ch|(0..8).flat_map(move |i|[i as f64/16.+ch as f64/32.,1.-i as f64/16.])).collect::<Vec<_>>();
            src["frames"]["values"]=json!(pixels);
            let mut alignment=alignment();alignment["startFrame"]=json!(begin);(src,alignment)
        };
        let (mut a,aa)=make("a",1);let (mut z,zz)=make("b",2);
        let left=project_window(&mut a,&aa,&p,&mut b,&c)?;
        let right=project_window(&mut z,&zz,&p,&mut b,&c)?;
        assert_ne!(left["media"],right["media"]);
        let mut first=row("distinct-fit-root","fit",0.);let mut second=row("distinct-check-root","check",0.);
        first["observation"]=left["observation"].clone();second["observation"]=right["observation"].clone();
        let input=json!([first,row("cal-a","calibrate",0.1),row("cal-b","calibrate",0.15),second]);
        assert!(fit(&input,&policy(),&mut b,&c).unwrap_err().to_string().contains("reuse an exact changing original frame pair"));
        Ok(())
    }

    #[test]
    fn independent_capture_calibration_retains_spatial_loss_and_does_not_change_fit()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut captures=json!([row("fit","fit",0.),row("cal-a","calibrate",0.1),row("cal-b","calibrate",0.15),row("unused","check",0.02)]);
        let observed=fit(&captures,&policy(),&mut b,&c)?;
        assert_eq!(observed["state"],"measured-candidate-with-disjoint-checks");
        assert_eq!(observed["bias"],json!([1.]));
        let coefficient=observed["coefficients"][0][0].as_f64().unwrap();
        assert!((coefficient-2.).abs()<1e-12);
        assert_eq!(observed["finiteCalibrationRank"],2);
        let residual=observed["calibratedRmse"].as_f64().unwrap();
        assert!((residual-0.25).abs()<1e-12);
        captures[3]=row("unused","check",0.9);
        let failed=fit(&captures,&policy(),&mut b,&c)?;
        assert_eq!(failed["coefficients"],observed["coefficients"]);
        assert_eq!(failed["calibratedRmse"],observed["calibratedRmse"]);
        assert_eq!(failed["checkedOperator"],false);
        captures[3]["root"]=json!("fit");assert!(fit(&captures,&policy(),&mut b,&c).is_err());
        Ok(())
    }
    #[test]
    fn actual_phase_design_needs_identifiable_rank_not_just_rows()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut first=row("fit","fit",0.);
        first["phase"]["phase"]["values"]=json!([1.,1.,1.,1.,0.,0.,0.,0.]);
        let captures=json!([first,row("cal-a","calibrate",0.1),row("cal-b","calibrate",0.15),row("others","check",0.02)]);
        assert_eq!(fit(&captures,&policy(),&mut b,&c)?["state"],"phase-basis-not-identifiable");
        Ok(())
    }
}
