//! Gain-independent, unordered acoustic expression relation for ordinary
//! reference K05. No pitch, event sequence, waveform, melody or artist
//! identity is learned. Independent source groups and held-out prediction
//! establish only the conditional aggregate energy statistic.
use super::{Budget,Result,Value,json};
pub(crate) const POLICY:&str="asterion.k05-ordinary-energy-relation/1";
type Point=[f64;2];
fn point(n:u64,rises:u64,sum:f64,square:f64)->Option<Point>{
    if n<20||rises>=n||!sum.is_finite()||!square.is_finite()||sum<=0.||square<=0.||
        sum>n as f64+1e-8||square>sum+1e-8||sum*sum>square*n as f64+1e-8{return None}
    Some([rises as f64/(n-1)as f64,(1.-sum*sum/(square*n as f64)).clamp(0.,1.)])
}
pub(crate) fn source(original:&Value)->Option<Point>{
    let p=&original["temporalRecurrence"];let frames=original["frames"].as_u64()?;let rate=original["sampleRate"].as_u64()?;
    let hop=p["hopFrames"].as_u64()?;let split=p["fitEndFrame"].as_u64()?;
    let tail=p["partialTailFrames"].as_u64()?;
    if p["schema"]!="asterion.creator-acoustic-pulse-observation/1"||p["wholeFrameCoverage"]!=true||p["crossSplitPairs"]!=0||
        p["frames"]!=frames||p["sampleRate"]!=rate||hop!=(rate.checked_add(50)?/100).max(1)||split%hop!=0||split>=frames||
        tail!=(frames-split)%hop{return None}
    let half=|name:&str,expected:u64|->Option<(u64,u64,f64,f64)>{
        let r=&p[name];let n=r["completeBlocks"].as_u64()?;let rises=r["positiveFluxBlocks"].as_u64()?;
        let sum=r["energySum"].as_f64()?;let square=r["energySquareSum"].as_f64()?;
        (n==expected).then_some(point(n,rises,sum,square)?).map(|_|(n,rises,sum,square))
    };
    let a=half("fit",split/hop)?;let z=half("withheld",(frames-split)/hop)?;
    let n=a.0.checked_add(z.0)?;
    let mut result=point(n,a.1.checked_add(z.1)?,a.2+z.2,a.3+z.3)?;
    result[0]=(a.1+z.1)as f64/(n-2)as f64;Some(result)
}
#[derive(Clone,Copy)]pub(crate) struct Relation{pub mean:Point,pub slope:f64,pub support:Point}
fn regression(points:impl Iterator<Item=Point>+Clone)->Option<Relation>{
    let n=points.clone().count();if n<2{return None}
    let mean=points.clone().fold([0.;2],|a,p|[a[0]+p[0]/n as f64,a[1]+p[1]/n as f64]);
    let (xx,xy)=points.clone().fold((0.,0.),|(a,z),p|(a+(p[0]-mean[0]).powi(2),z+(p[0]-mean[0])*(p[1]-mean[1])));
    let support=points.fold([1f64,0f64],|a,p|[a[0].min(p[0]),a[1].max(p[0])]);
    if xx<=1e-12||support[1]-support[0]<0.025{return None}
    let slope=xy/xx;
    if !slope.is_finite()||slope.abs()>4.||slope.abs()<1e-6||support.iter().any(|x|!(0. ..=1.).contains(&(mean[1]+slope*(x-mean[0])))){return None}
    Some(Relation{mean,slope,support})
}
impl Relation{fn target(self,x:f64)->Option<f64>{(self.support[0]..=self.support[1]).contains(&x).then_some(self.mean[1]+self.slope*(x-self.mean[0]))}}
pub(crate) fn admit(points:&[Point],held:Point)->Option<Relation>{
    if points.len()<3||points.iter().flatten().chain(&held).any(|p|!(0. ..=1.).contains(p)){return None}
    let law=regression(points.iter().copied())?;
    // Leave-one-original-out must improve the unconditional estimate on
    // average; the completely separate held root must also improve.
    let mut old=0.;let mut new=0.;
    for(i,p)in points.iter().enumerate(){let fit=regression(points.iter().enumerate().filter(|(j,_)|*j!=i).map(|(_,x)|*x))?;
        let prediction=fit.mean[1]+fit.slope*(p[0]-fit.mean[0]);
        if !(0. ..=1.).contains(&prediction)||fit.slope.signum()!=law.slope.signum(){return None}
        old+=(p[1]-fit.mean[1]).powi(2);new+=(p[1]-prediction).powi(2);
    }
    let prediction=law.target(held[0])?;
    (new+1e-9<old&&(held[1]-prediction).abs()+1e-6<(held[1]-law.mean[1]).abs()).then_some(law)
}
pub(crate) fn report(fit:Vec<(&str,Point)>,held:(&str,Point))->Option<Value>{
    let points=fit.iter().map(|(_,p)|*p).collect::<Vec<_>>();let law=admit(&points,held.1)?;
    Some(json!({"schema":POLICY,"fit":fit.iter().map(|(r,p)|json!({"source":r,"point":p})).collect::<Vec<_>>(),
        "held":{"source":held.0,"point":held.1},"mean":law.mean,"slope":law.slope,"support":law.support,
        "clock":"complete-10ms-decoded-energy-blocks","identityEstablished":false,"orderedSourceEventsRetained":false,"fitExcludedHoldout":true}))
}
fn parse(v:&Value)->Option<Relation>{
    if v["schema"]!=POLICY||v["identityEstablished"]!=false||v["orderedSourceEventsRetained"]!=false||v["fitExcludedHoldout"]!=true||
        v["clock"]!="complete-10ms-decoded-energy-blocks"{return None}
    let digest=|v:&Value|v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')));
    let point=|v:&Value|->Option<Point>{let a=v.as_array().filter(|v|v.len()==2)?;Some([a[0].as_f64()?,a[1].as_f64()?])};
    let mut roots=std::collections::BTreeSet::new();let mut fit=Vec::new();
    for row in v["fit"].as_array()?{let root=&row["source"];if !digest(root)||!roots.insert(root.as_str()?){return None}fit.push(point(&row["point"])?);}
    let h=&v["held"];if !digest(&h["source"])||!roots.insert(h["source"].as_str()?){return None}
    let law=admit(&fit,point(&h["point"])? )?;
    (point(&v["mean"])?==law.mean&&point(&v["support"])?==law.support&&v["slope"].as_f64()?==law.slope).then_some(law)
}
fn levels(pcm:&[Vec<f64>],start:usize,end:usize,hop:usize,b:&mut Budget<'_>)->Result<Vec<f64>>{
    let channels=pcm.len();let mut rows=Vec::new();
    for i in (start..end).step_by(hop){if end-i<hop{break}
        b.charge((hop as u64).saturating_mul(channels as u64*8),0)?;
        let mut power=0.;for ch in pcm{for &x in &ch[i..i+hop]{let q=(x*8388608.).round()/8388608.;power+=q*q;}}
        rows.push(power/(hop*channels)as f64);
    }Ok(rows)
}
fn observed(rows:&[f64])->Option<Point>{
    point(rows.len()as u64,rows.windows(2).filter(|r|r[1]>r[0]).count()as u64,rows.iter().sum(),rows.iter().map(|v|v*v).sum())
}
/// Apply to actual generated interior only. Positive monotone envelope
/// factors preserve waveform polarity, clock and pitch path; no source
/// events participate. Reobserve quantized samples before accepting.
pub(crate) fn apply(pcm:&mut [Vec<f64>],start:usize,end:usize,rate:u32,law:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let n=law["fit"].as_array().map_or(0,Vec::len)as u64;
    let fit_work=n.saturating_mul(n).saturating_mul(64);
    if fit_work>b.limits.work.saturating_sub(b.work)/8||n.saturating_mul(256)>b.limits.memory_bytes/8{return Ok(None)}
    b.charge(fit_work,0)?;let Some(operator)=parse(law)else{return Ok(None)};let hop=((rate as usize+50)/100).max(1);
    let extent=end.saturating_sub(start);if pcm.is_empty()||extent/hop<20||pcm.iter().any(|r|r.len()<end){return Ok(None)}
    let sample=(extent as u64).saturating_mul(pcm.len()as u64);let work=sample.saturating_mul(96);
    if work>b.limits.work.saturating_sub(b.work)/4||sample.saturating_mul(8)>b.limits.memory_bytes/8{return Ok(None)}
    let base=levels(pcm,start,end,hop,b)?;let Some(before)=observed(&base)else{return Ok(None)};
    let Some(target)=operator.target(before[0])else{return Ok(None)};
    if (target-before[1]).abs()<1e-4{return Ok(None)}
    let mean=base.iter().sum::<f64>()/base.len()as f64;if mean<=1e-15{return Ok(None)}
    // Compression/expansion acts only on this new generated waveform's
    // relative envelope. Try two bounded directions and retain only an
    // actual verified improvement against the relation and unchanged flux
    // context; never use the source's temporal ordering.
    let mut winner=None;let mut error=(target-before[1]).abs();
    for exponent in [0.125,0.25,0.5].map(|x|if target>before[1]{x}else{-x}){
        let gains=base.iter().map(|v|libm::exp((0.5*exponent*libm::log((v+mean*1e-6)/(mean+mean*1e-6))).clamp(-0.25,0.25))).collect::<Vec<_>>();
        let mut candidate=pcm.iter().map(|r|r[start..end].to_vec()).collect::<Vec<_>>();let mut valid=true;
        b.charge(sample.saturating_mul(12),0)?;
        for row in &mut candidate{for(i,x)in row.iter_mut().enumerate(){
            let p=((i as f64+0.5)/hop as f64-0.5).clamp(0.,(gains.len()-1)as f64);
            let j=p.floor()as usize;let f=p-j as f64;let taper=(i.min(extent-1-i)as f64/hop as f64).clamp(0.,1.);
            *x*=1.+taper*((1.-f)*gains[j]+f*gains[(j+1).min(gains.len()-1)]-1.);
            if !x.is_finite()||x.abs()>8388607./8388608.{valid=false;break}
        }if !valid{break}}
        if !valid{continue}
        let Some(after)=observed(&levels(&candidate,0,extent,hop,b)?)else{continue};
        if (after[0]-before[0]).abs()>1./(base.len()-1)as f64{continue}
        let Some(after_target)=operator.target(after[0])else{continue};let residual=(after[1]-target).abs().max((after[1]-after_target).abs());
        if residual+1e-6<error{error=residual;winner=Some((candidate,after,exponent));}
    }
    let Some((candidate,after,exponent))=winner else{return Ok(None)};
    for(row,new)in pcm.iter_mut().zip(candidate){row[start..end].copy_from_slice(&new);}
    Ok(Some(json!({"policy":POLICY,"before":before,"target":target,"after":after,"afterResidual":error,"exponent":exponent,
        "measuredStart":start,"measuredFrames":extent,"quantizedReadback":true,"sourceAudioReplayed":false,"qualityAccepted":false})))
}
