//! File-owned overlapping gesture targets and bounded variational trajectories.
//! The runtime supplies numerical mechanics, never a phone inventory, speaker,
//! language, articulator model or preferred expressive performance.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: gesture sequence".into())}
fn object(v:&Value)->Result<&serde_json::Map<String,Value>>{v.as_object().ok_or_else(||"E_TYPE: gesture record".into())}
fn string(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()).ok_or_else(||"E_TYPE: gesture identity".into())}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite gesture value".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact gesture extent")?)?)}
fn bytes(n:usize,m:usize)->Result<u64>{(n as u64).checked_mul(m as u64).and_then(|n|n.checked_add(4096)).ok_or_else(||"E_LIMIT: gesture allocation".into())}
#[derive(Clone)]
struct Channel<'a>{id:&'a str,semantic:&'a str,min:f64,max:f64,baseline:f64,weight:f64,smoothing:f64}
struct Rule<'a>{id:&'a str,selector:&'a Value,targets:&'a serde_json::Map<String,Value>,priority:f64,before:f64,after:f64}
struct Model<'a>{channels:Vec<Channel<'a>>,rules:Vec<Rule<'a>>}
struct Performance<'a>{rate:usize,samples:usize,units:&'a Vec<Value>}
fn checked_phone_selector(selector:&Value)->Result<()> {
    object(selector)?;
    object(&selector["features"])?;
    if !selector["language"].is_null(){string(&selector["language"])?;}
    let minimum=selector.get("minimumStress").map(number).transpose()?.unwrap_or(0.);
    let maximum=selector.get("maximumStress").map(number).transpose()?.unwrap_or(1.);
    if !(0. ..=1.).contains(&minimum)||!(minimum..=1.).contains(&maximum){
        return Err("E_RANGE: ordered normalized stress selector".into());
    }
    Ok(())
}
fn checked_neighbour(neighbour:&Value)->Result<()> {
    object(neighbour)?;
    match neighbour["kind"].as_str(){
        Some("utterance-edge") if neighbour.as_object().is_some_and(|o|o.len()==1)=>Ok(()),
        Some("adjacent-phone") => {
            checked_phone_selector(&neighbour["phone"])?;
            if number(&neighbour["maximumGapSeconds"])?<0.{
                return Err("E_RANGE: nonnegative actual interphone gap".into());
            }
            Ok(())
        }
        _=>Err("E_TYPE: actual adjacent-phone or utterance-edge gesture selector".into()),
    }
}
fn model(value:&Value)->Result<Model<'_>>{
    if value["schema"]!="asterion.gesture-law/1"{return Err("E_TYPE: owned articulatory gesture law".into());}
    let mut ids=BTreeSet::new();let mut semantics=BTreeSet::new();let mut channels=Vec::new();
    for row in array(&value["channels"])?{
        let id=string(&row["id"])?;let semantic=string(&row["semanticId"])?;string(&row["unit"])?;
        let c=Channel{id,semantic,min:number(&row["minimum"] )?,max:number(&row["maximum"] )?,baseline:number(&row["baseline"] )?,
            weight:number(&row["baselineWeight"] )?,smoothing:number(&row["smoothingSeconds"] )?};
        if !ids.insert(id)||!semantics.insert(semantic)||c.min>=c.max||!(c.max-c.min).is_finite()||c.baseline<c.min||c.baseline>c.max||c.weight<=0.||c.smoothing<0.{
            return Err("E_RANGE: unique gesture channel, domain and passive smoothing".into());}
        channels.push(c);
    }
    if channels.is_empty(){return Err("E_SCOPE: no actual gesture channels".into());}
    let mut rule_ids=BTreeSet::new();let mut rules=Vec::new();
    for row in array(&value["rules"])?{
        let id=string(&row["id"])?;let selector=&row["selector"];checked_phone_selector(selector)?;
        for side in ["previous","next"]{if let Some(neighbour)=selector.get(side){checked_neighbour(neighbour)?;}}
        let targets=object(&row["targets"])?;let priority=number(&row["priority"])?;let before=number(&row["anticipationSeconds"])?;let after=number(&row["releaseSeconds"])?;
        if !rule_ids.insert(id)||targets.is_empty()||priority<=0.||before<0.||after<0.{return Err("E_RANGE: actual gesture rule and overlap support".into());}
        for(k,v)in targets{let c=channels.iter().find(|c|c.id==k).ok_or("E_SCOPE: gesture rule channel")?;let n=number(v)?;
            if n<c.min||n>c.max{return Err("E_RANGE: gesture target outside owned physical domain".into());}}
        rules.push(Rule{id,selector,targets,priority,before,after});
    }
    Ok(Model{channels,rules})
}
fn performance(value:&Value)->Result<Performance<'_>>{
    let rate=count(&value["sampleRate"])?;let samples=count(&value["sampleCount"])?;let units=array(&value["units"])?;
    if rate==0||samples<2||units.is_empty(){return Err("E_RANGE: complete gesture performance clock".into());}
    let mut previous=0;
    for unit in units{let a=count(&unit["startSample"])?;let b=count(&unit["endSample"])?;string(&unit["language"])?;
        if !unit["features"].is_object()&&!unit["features"].is_array(){return Err("E_TYPE: actual articulatory feature record or set".into());}
        if a<previous||b<=a||b>samples{return Err("E_SCOPE: ordered nonoverlapping phone support".into());}previous=b;
        let stress=number(&unit["stress"])?;if !(0. ..=1.).contains(&stress){return Err("E_RANGE: actual phone stress".into());}}
    Ok(Performance{rate,samples,units})
}
fn phone_matches(selector:&Value,unit:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
    budget.charge(6,cancel)?;
    if !selector["language"].is_null()&&selector["language"]!=unit["language"]{return Ok(false);}
    for(k,v)in object(&selector["features"])?{
        if let Some(features)=unit["features"].as_array(){budget.charge(features.len() as u64+1,cancel)?;
            let presence=features.iter().any(|f|f.as_str()==Some(k));
            if v.as_bool()!=Some(presence){return Ok(false);}}
        else{budget.charge(1,cancel)?;if unit["features"].get(k)!=Some(v){return Ok(false);}}}
    if let Some(minimum)=selector.get("minimumStress"){if number(&unit["stress"])?<number(minimum)?{return Ok(false);}}
    if let Some(maximum)=selector.get("maximumStress"){if number(&unit["stress"] )?>number(maximum)?{return Ok(false);}}
    Ok(true)
}
fn matches(selector:&Value,p:&Performance<'_>,i:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
    let unit=&p.units[i];
    if !phone_matches(selector,unit,budget,cancel)?{return Ok(false);}
    for (side,next) in [("previous",false),("next",true)]{
        let Some(context)=selector.get(side)else{continue;};
        let other=if next{p.units.get(i+1)}else{i.checked_sub(1).and_then(|index|p.units.get(index))};
        match (context["kind"].as_str(),other) {
            (Some("utterance-edge"),None)=>{},
            (Some("adjacent-phone"),Some(other))=>{
                let gap=if next{count(&other["startSample"])?-count(&unit["endSample"])?}
                    else{count(&unit["startSample"])?-count(&other["endSample"])?};
                if gap as f64/p.rate as f64>number(&context["maximumGapSeconds"])?||
                    !phone_matches(&context["phone"],other,budget,cancel)?{return Ok(false);}
            },
            _=>return Ok(false),
        }
    }
    Ok(true)
}
fn smoothstep(x:f64)->f64{let x=x.clamp(0.,1.);x*x*(3.-2.*x)}
fn support(rule:&Rule<'_>,a:f64,b:f64,t:f64)->f64{
    rule.priority*if t<a{if rule.before==0.{0.}else{smoothstep((t-a+rule.before)/rule.before)}}
        else if t>b{if rule.after==0.{0.}else{smoothstep((b+rule.after-t)/rule.after)}}else{1.}
}
fn times(p:&Performance<'_>,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Vec<usize>>{
    let step=count(&policy["stepSamples"])?;let maximum=count(&policy["maximumFrames"])?;
    if step==0||maximum<2{return Err("E_RANGE: declared gesture frame resource extent".into());}
    let n=p.samples.checked_add(step-1).ok_or("E_LIMIT: gesture frame count")?/step;
    let capacity=n.checked_add(p.units.len().checked_mul(2).ok_or("E_LIMIT: gesture boundaries")?).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: gesture frame count")?;
    budget.reserve(bytes(capacity,24)?)?;let mut result=BTreeSet::new();
    for i in 0..n{budget.charge(1,cancel)?;result.insert(i*step);}
    result.insert(p.samples-1);
    for u in p.units{result.insert(count(&u["startSample"])?);result.insert(count(&u["endSample"])?-1);}
    if result.len()>maximum{return Err("E_BUDGET: complete gesture frame frontier requires larger admitted profile".into());}
    Ok(result.into_iter().collect())
}
fn solve(channel:&Channel<'_>,clock:&[usize],rate:usize,weights:&[f64],right:&[f64],budget:&mut Budget,cancel:&AtomicBool)->Result<Vec<f64>>{
    let n=clock.len();if n!=weights.len()||n!=right.len()||n<2{return Err("E_SHAPE: gesture variational system".into());}
    budget.reserve(bytes(n,40)?)?;let mut diag=weights.to_vec();let mut rhs=right.to_vec();let mut upper=vec![0.;n-1];
    for i in 0..n-1{budget.charge(8,cancel)?;let dt=(clock[i+1]-clock[i])as f64/rate as f64;
        let k=channel.smoothing*channel.smoothing/(dt*dt);if !k.is_finite(){return Err("E_NUMERIC: gesture smoothness scale".into());}
        diag[i]+=k;diag[i+1]+=k;upper[i]=-k;}
    for i in 1..n{budget.charge(6,cancel)?;if diag[i-1]<=0.||!diag[i-1].is_finite(){return Err("E_NUMERIC: gesture positive variational pivot".into());}
        let q=upper[i-1]/diag[i-1];diag[i]-=q*upper[i-1];rhs[i]-=q*rhs[i-1];}
    if diag[n-1]<=0.||!diag[n-1].is_finite(){return Err("E_NUMERIC: gesture final pivot".into());}
    rhs[n-1]/=diag[n-1];for i in(0..n-1).rev(){budget.charge(4,cancel)?;rhs[i]=(rhs[i]-upper[i]*rhs[i+1])/diag[i];}
    if rhs.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: finite articulatory trajectory".into());}
    budget.release(bytes(n,40)?);Ok(rhs)
}
fn weights(m:&Model<'_>,p:&Performance<'_>,clock:&[usize],channel:&Channel<'_>,budget:&mut Budget,cancel:&AtomicBool)->Result<(Vec<f64>,Vec<Vec<f64>>)>{
    let n=clock.len();let cell_bytes=m.rules.len().checked_add(1).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: gesture basis")?;
    budget.reserve(bytes(n,cell_bytes)?.checked_add(bytes(m.rules.len(),std::mem::size_of::<Vec<f64>>())?).ok_or("E_LIMIT: gesture basis rows")?)?;
    let mut totals=vec![channel.weight;n];let mut basis=vec![vec![0.;n];m.rules.len()];
    let seconds=|sample:usize|sample as f64/p.rate as f64;
    for(ri,rule)in m.rules.iter().enumerate(){if !rule.targets.contains_key(channel.id){continue;}
        // Check sparse phonological context once per phone. Only visit knots
        // in that gesture's actual anticipation/hold/release support.
        for(ui,unit)in p.units.iter().enumerate(){if !matches(rule.selector,p,ui,budget,cancel)?{continue;}
            let a=seconds(count(&unit["startSample"])?);let b=seconds(count(&unit["endSample"])?);
            budget.charge((n.ilog2() as u64+2)*8,cancel)?;
            let first=clock.partition_point(|sample|seconds(*sample)<a-rule.before);
            let last=clock.partition_point(|sample|seconds(*sample)<=b+rule.after);
            for i in first..last{budget.charge(20,cancel)?;basis[ri][i]+=support(rule,a,b,seconds(clock[i]));}
        }
        for (total,weight) in totals.iter_mut().zip(&basis[ri]){budget.charge(2,cancel)?;*total+=weight;}
    }
    Ok((totals,basis))
}
pub fn trajectory(value:&Value,performance_value:&Value,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let model_bytes=crate::native_program::value_bytes(value,budget.max_bytes,0)?;budget.charge(model_bytes/16+1,cancel)?;budget.reserve(model_bytes.checked_mul(3).ok_or("E_LIMIT: gesture law copy")?)?;
    let m=model(value)?;let p=performance(performance_value)?;let clock=times(&p,policy,budget,cancel)?;
    let frame_bytes=m.channels.iter().try_fold(256usize,|sum,c|sum.checked_add(c.semantic.len().checked_mul(2)?.checked_add(192)?)).ok_or("E_LIMIT: gesture output frame")?;
    budget.reserve(bytes(clock.len(),frame_bytes)?)?;
    let mut output=vec![serde_json::Map::new();clock.len()];let mut energy=serde_json::Map::new();
    for c in &m.channels{
        let before=budget.live_bytes;let(w,basis)=weights(&m,&p,&clock,c,budget,cancel)?;let mut b=vec![c.weight*c.baseline;clock.len()];
        for(ri,r)in m.rules.iter().enumerate(){if let Some(target)=r.targets.get(c.id){let target=number(target)?;for(i,x)in b.iter_mut().enumerate(){budget.charge(2,cancel)?;*x+=basis[ri][i]*target;}}}
        let q=solve(c,&clock,p.rate,&w,&b,budget,cancel)?;let mut variation=0.;
        for(i,x)in q.iter().enumerate(){if *x<c.min-1e-10*(1.+c.min.abs())||*x>c.max+1e-10*(1.+c.max.abs()){return Err("E_NUMERIC: variational gesture escaped convex target bounds".into());}
            output[i].insert(c.semantic.into(),json!(x));if i>0{variation+=(x-q[i-1]).powi(2)/((clock[i]-clock[i-1])as f64/p.rate as f64);}}
        energy.insert(c.semantic.into(),json!(variation));budget.release(budget.live_bytes-before);
    }
    Ok(json!({"schema":"asterion.articulatory-trajectory/1","sampleRate":p.rate,"sampleCount":p.samples,
        "channels":value["channels"],"frames":clock.iter().zip(output).map(|(sample,values)|json!({"sample":sample,"values":values})).collect::<Vec<_>>(),
        "interpolation":"linear-continuous","overlap":"priority-weighted-smoothstep-support","solver":"positive-tridiagonal-variational-smoothing",
        "variationEnergy":energy,"sourceModel":value["sourceRevision"],"empiricalAcceptance":"requires-independent-acoustic-and-articulatory-evidence"}))
}
fn interpolate(clock:&[usize],values:&[f64],sample:usize)->Result<f64>{
    if sample<clock[0]||sample>*clock.last().unwrap(){return Err("E_SCOPE: observed gesture frame outside complete performance".into());}
    match clock.binary_search(&sample){Ok(i)=>Ok(values[i]),Err(i)=>{let a=i-1;let r=(sample-clock[a])as f64/(clock[i]-clock[a])as f64;Ok(values[a]*(1.-r)+values[i]*r)}}
}
fn scope(rows:&[Value],policy:&Value)->Result<()> {
    let maximum=count(&policy["maximumObservations"])?;if rows.is_empty()||rows.len()>maximum{return Err("E_BUDGET: complete gesture acquisition source extent".into());}
    let mut ids=BTreeSet::new();let mut roots=BTreeMap::new();let mut works=BTreeMap::new();
    for row in rows{if !ids.insert(string(&row["id"])?) {return Err("E_SCOPE: duplicate gesture observation".into());}
        let part=string(&row["partition"])?;if !["fit","selection"].contains(&part){return Err("E_SCOPE: gesture fit or heldout selection; test is untouched".into());}
        let work=string(&row["sourceWork"])?;if let Some(old)=works.insert(work,part){if old!=part{return Err("E_INDEPENDENCE: gesture source work crosses fit/selection".into());}}
        if array(&row["sourceRoots"])?.is_empty(){return Err("E_SCOPE: actual gesture observation original roots".into());}
        for root in array(&row["sourceRoots"])?{if let Some(old)=roots.insert(string(root)?,part){if old!=part{return Err("E_INDEPENDENCE: same gesture original crosses fit/selection".into());}}}
        if row["measurementProvenance"]["sourceSha256"].as_str().is_none()||row["measurementProvenance"]["extractorRevision"].as_str().is_none(){return Err("E_SCOPE: gesture measurements require pinned actual source/extractor lineage".into());}
    }
    for(part,field)in[("fit","minimumFitWorks"),("selection","minimumSelectionWorks")]{let n=count(&policy[field])?;
        if n==0||works.values().filter(|p|**p==part).count()<n{return Err("E_INDEPENDENCE: insufficient distinct gesture source works".into());}}
    Ok(())
}
/// Acquire actual context-selected gesture targets; timing, domains and channel
/// meanings remain the file's supplied, independently calibrated mechanism.
/// Sparse source frames contribute to a constrained normal equation. A true
/// heldout source partition scores the result without updating its parameters.
pub fn fit_targets(value:&Value,observations:&Value,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let observed_bytes=crate::native_program::value_bytes(observations,budget.max_bytes,0)?;
    budget.charge(observed_bytes/16+1,cancel)?;
    let rows=array(observations)?;scope(rows,policy)?;let m=model(value)?;
    let maximum_rules=count(&policy["maximumRules"])?;let iterations=count(&policy["maximumIterations"])?;let max_frames=count(&policy["maximumObservedFrames"])?;
    let tolerance=number(&policy["convergenceTolerance"])?;let maximum_rms=number(&policy["maximumSelectionNormalizedRms"])?;
    if m.rules.len()>maximum_rules||iterations==0||max_frames==0||tolerance<=0.||maximum_rms<=0.{return Err("E_RANGE: bounded calibrated gesture fitting policy".into());}
    let storage=crate::native_program::value_bytes(value,budget.max_bytes,0)?.checked_mul(4)
        .and_then(|n|n.checked_add(observed_bytes.checked_mul(2)?))
        .and_then(|n|n.checked_add((rows.len()as u64).checked_mul(m.channels.len()as u64)?.checked_mul(2048)?)).ok_or("E_LIMIT: gesture fitted model")?;budget.reserve(storage)?;
    let mut fitted=value.clone();let mut reports=Vec::new();let mut converged=true;
    for c in &m.channels{
        let free=m.rules.iter().enumerate().filter(|(_,r)|r.targets.contains_key(c.id)).map(|(i,_)|i).collect::<Vec<_>>();let d=free.len();if d==0{continue;}
        let before=budget.live_bytes;budget.reserve(bytes(d.checked_mul(d).and_then(|n|n.checked_mul(2)).and_then(|n|n.checked_add(d.checked_mul(8)?)).ok_or("E_LIMIT: gesture normal equation")?,8)?)?;
        let mut gram=vec![vec![0.;d];d];let mut rhs=vec![0.;d];let mut measured=0usize;
        let mut work_rows=BTreeMap::new();for row in rows.iter().filter(|r|r["partition"]=="fit"){
            if array(&row["frames"])?.iter().any(|frame|frame["values"].get(c.semantic).is_some()){
                *work_rows.entry(string(&row["sourceWork"])?).or_insert(0usize)+=1;}}
        if work_rows.len()<count(&policy["minimumFitWorks"])?{converged=false;reports.push(json!({"channel":c.semantic,"state":"missing-independent-fit-works"}));budget.release(budget.live_bytes-before);continue;}
        for row in rows.iter().filter(|r|r["partition"]=="fit"){
            let scratch=budget.live_bytes;let p=performance(&row["performance"])?;let clock=times(&p,policy,budget,cancel)?;
            let(w,basis)=weights(&m,&p,&clock,c,budget,cancel)?;
            budget.reserve(bytes(clock.len(),(d+1).checked_mul(8).ok_or("E_LIMIT: gesture fit responses")?)?)?;
            let baseline=solve(c,&clock,p.rate,&w,&vec![c.weight*c.baseline;clock.len()],budget,cancel)?;
            let mut response=Vec::new();for &ri in &free{response.push(solve(c,&clock,p.rate,&w,&basis[ri],budget,cancel)?);}
            let frames=array(&row["frames"])?;if frames.is_empty()||frames.len()>max_frames{return Err("E_BUDGET: full observed gesture frames".into());}
            for frame in frames{let Some(observed)=frame["values"].get(c.semantic)else{continue};let t=count(&frame["sample"])?;let y=number(observed)?;
                let sigma=number(&frame["sigma"][c.semantic])?;if sigma<=0.||y<c.min||y>c.max{return Err("E_RANGE: actual gesture target observation and uncertainty".into());}
                let target=y-interpolate(&clock,&baseline,t)?;let source_rows=*work_rows.get(string(&row["sourceWork"])?).ok_or("E_INDEPENDENCE: actual channel source work")?;
                let weight=1./(sigma*sigma*frames.len()as f64*source_rows as f64*work_rows.len()as f64);
                let x=response.iter().map(|r|interpolate(&clock,r,t)).collect::<Result<Vec<_>>>()?;measured+=1;
                budget.charge((d as u64).checked_mul(d as u64+2).ok_or("E_LIMIT: gesture fit work")?,cancel)?;
                for i in 0..d{rhs[i]+=weight*x[i]*target;for j in 0..d{gram[i][j]+=weight*x[i]*x[j];}}
            }budget.release(budget.live_bytes-scratch);
        }
        // Check the unregularized design rank before fitting. A prior or a
        // box bound cannot turn an unobserved gesture into acquired evidence.
        let mut factor=gram.clone();let scale=(0..d).map(|i|gram[i][i]).fold(0.,f64::max);let rank=number(&policy["rankTolerance"])?;
        if !(0. ..1.).contains(&rank)||rank==0.{return Err("E_RANGE: gesture fit rank tolerance".into());}
        let mut identifiable=scale>0.;for i in 0..d{let pivot=factor[i][i]-(0..i).map(|k|factor[i][k]*factor[i][k]).sum::<f64>();
            if !pivot.is_finite()||pivot<=rank*scale{identifiable=false;break;}factor[i][i]=pivot.sqrt();
            for j in i+1..d{factor[j][i]=(factor[j][i]-(0..i).map(|k|factor[j][k]*factor[i][k]).sum::<f64>())/factor[i][i];}budget.charge((d as u64).saturating_mul(d as u64),cancel)?;}
        if !identifiable{converged=false;reports.push(json!({"channel":c.semantic,"state":"unidentified-targets","frames":measured}));budget.release(budget.live_bytes-before);continue;}
        let mut x=free.iter().map(|&ri|number(&m.rules[ri].targets[c.id])).collect::<Result<Vec<_>>>()?;let mut done=false;let mut performed=0;
        for iteration in 0..iterations{let mut delta:f64=0.;for i in 0..d{budget.charge(d as u64+4,cancel)?;let residual=rhs[i]-(0..d).filter(|j|*j!=i).map(|j|gram[i][j]*x[j]).sum::<f64>();
                let next=(residual/gram[i][i]).clamp(c.min,c.max);delta=delta.max((next-x[i]).abs());x[i]=next;}
            performed=iteration+1;if delta<=tolerance{done=true;break;}}
        converged&=done;for(i,&ri)in free.iter().enumerate(){fitted["rules"][ri]["targets"][c.id]=json!(x[i]);}
        reports.push(json!({"channel":c.semantic,"state":if done{"fitted-targets"}else{"unresolved-optimization"},"frames":measured,"iterations":performed}));budget.release(budget.live_bytes-before);
    }
    let mut heldout=Vec::new();let mut selected=BTreeMap::<(String,String),(f64,usize)>::new();
    for row in rows.iter().filter(|r|r["partition"]=="selection"){
        let before=budget.live_bytes;let result=trajectory(&fitted,&row["performance"],policy,budget,cancel)?;let frames=array(&result["frames"])?;
        let clock=frames.iter().map(|f|count(&f["sample"])).collect::<Result<Vec<_>>>()?;
        for c in &m.channels{let ys=frames.iter().map(|f|number(&f["values"][c.semantic])).collect::<Result<Vec<_>>>()?;let mut local=0.;let mut local_n=0;
            let observed=array(&row["frames"])?;if observed.len()>max_frames{return Err("E_BUDGET: complete heldout gesture observations".into());}
            for frame in observed{if let Some(v)=frame["values"].get(c.semantic){budget.charge(4,cancel)?;let actual=number(v)?;let expected=interpolate(&clock,&ys,count(&frame["sample"])?)?;
                local+=(actual-expected).powi(2);local_n+=1;}}
            if local_n>0{let key=(c.semantic.to_owned(),string(&row["sourceWork"])?.to_owned());let totals=selected.entry(key).or_insert((0.,0));
                totals.0+=local/(c.max-c.min).powi(2);totals.1+=local_n;
                heldout.push(json!({"observation":row["id"],"channel":c.semantic,"count":local_n,"rms":(local/local_n as f64).sqrt(),
                    "normalizedRms":(local/local_n as f64).sqrt()/(c.max-c.min)}));}}
        budget.release(budget.live_bytes-before);
    }
    let mut selected_channels=Vec::new();let mut passed=converged;
    for c in &m.channels{let works=selected.iter().filter(|((channel,_),_)|channel==c.semantic).collect::<Vec<_>>();
        let mean=if works.is_empty(){None}else{Some((works.iter().map(|(_,sum)|sum.0/sum.1 as f64).sum::<f64>()/works.len()as f64).sqrt())};
        let accepted=works.len()>=count(&policy["minimumSelectionWorks"])?&&mean.is_some_and(|x|x<=maximum_rms);passed&=accepted;
        selected_channels.push(json!({"channel":c.semantic,"sourceWorks":works.len(),"normalizedRms":mean,"withinCalibratedTolerance":accepted}));}
    Ok(json!({"state":if passed{"fitted"}else{"unresolved"},"model":fitted,"fit":reports,"selection":heldout,"selectionChannels":selected_channels,
        "method":"observed-target-constrained-variable-projection","independentlyAccepted":false,"canonicalWrite":false,
        "unidentified":"anatomical meaning and perceptual fidelity require separately attributed observation and acoustic acceptance"}))
}

#[cfg(test)]
mod future_acceptance{
    use super::*;
    fn law()->Value{json!({"schema":"asterion.gesture-law/1","sourceRevision":"owned-evidence:1","channels":[
        {"id":"a","semanticId":"gesture:opening","unit":"m","minimum":0.,"maximum":1.,"baseline":0.,"baselineWeight":0.01,"smoothingSeconds":0.02}],
        "rules":[{"id":"open","selector":{"features":{"class":"open"},"language":"test"},"targets":{"a":0.8},"priority":1.,"anticipationSeconds":0.05,"releaseSeconds":0.05},
            {"id":"closed","selector":{"features":{"class":"closed"},"language":"test"},"targets":{"a":0.1},"priority":3.,"anticipationSeconds":0.02,"releaseSeconds":0.02}]})}
    fn performance_()->Value{json!({"sampleRate":1000,"sampleCount":400,"units":[
        {"startSample":50,"endSample":180,"language":"test","features":{"class":"open"},"stress":0.},
        {"startSample":180,"endSample":350,"language":"test","features":{"class":"closed"},"stress":0.}]})}
    fn policy()->Value{json!({"stepSamples":10,"maximumFrames":100,"maximumObservations":20,"maximumRules":10,"maximumIterations":300,
        "maximumObservedFrames":100,"minimumFitWorks":2,"minimumSelectionWorks":1,"convergenceTolerance":1e-10,"maximumSelectionNormalizedRms":1e-6,"rankTolerance":1e-10})}
    #[test]
    fn unsmoothed_overlap_matches_independent_weighted_target_equation(){
        let mut law=law();law["channels"][0]["smoothingSeconds"]=json!(0.);let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000_000,1_000_000_000);
        let y=trajectory(&law,&performance_(),&policy(),&mut b,&cancel).unwrap();let at=y["frames"].as_array().unwrap().iter().find(|f|f["sample"]==180).unwrap();
        let expected=(0.8+3.*0.1)/(0.01+1.+3.);assert!((at["values"]["gesture:opening"].as_f64().unwrap()-expected).abs()<1e-12);
    }
    #[test]
    fn concurrent_targets_preserve_clock_domains_and_anticipation(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000_000,1_000_000_000);let p=performance_();let y=trajectory(&law(),&p,&policy(),&mut b,&cancel).unwrap();
        let frames=y["frames"].as_array().unwrap();assert_eq!(frames.first().unwrap()["sample"],0);assert_eq!(frames.last().unwrap()["sample"],399);
        assert!(frames.iter().all(|f|(0. ..=1.).contains(&f["values"]["gesture:opening"].as_f64().unwrap())));
        let before=frames.iter().find(|f|f["sample"]==30).unwrap()["values"]["gesture:opening"].as_f64().unwrap();assert!(before>0.);
        let early=frames.iter().find(|f|f["sample"]==100).unwrap()["values"]["gesture:opening"].as_f64().unwrap();
        let late=frames.iter().find(|f|f["sample"]==250).unwrap()["values"]["gesture:opening"].as_f64().unwrap();assert!(early>late);
    }
    #[test]
    fn phonological_context_changes_target_and_never_crosses_unadmitted_pause(){
        let mut law=law();law["channels"][0]["smoothingSeconds"]=json!(0.);
        law["rules"][0]["selector"]["previous"]=json!({"kind":"utterance-edge"});
        law["rules"][0]["selector"]["next"]=json!({"kind":"adjacent-phone","maximumGapSeconds":0.005,"phone":{"features":{"class":"closed"},"language":"test"}});
        let mut p=performance_();
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000_000,1_000_000_000);
        let sample=|law:&Value,p:&Value,b:&mut Budget| {
            let result=trajectory(law,p,&policy(),b,&cancel).unwrap();
            result["frames"].as_array().unwrap().iter().find(|f|f["sample"]==100).unwrap()["values"]["gesture:opening"].as_f64().unwrap()
        };
        assert!((sample(&law,&p,&mut b)-0.8/1.01).abs()<1e-12);
        p["units"][1]["startSample"]=json!(185);
        assert!((sample(&law,&p,&mut b)-0.8/1.01).abs()<1e-12); // exact 5 ms
        p["units"][1]["startSample"]=json!(186);
        assert_eq!(sample(&law,&p,&mut b),0.);
        p["units"][1]["startSample"]=json!(180);
        p["units"][1]["language"]=json!("another-admitted-locale");
        assert_eq!(sample(&law,&p,&mut b),0.);
        p["units"][1]["language"]=json!("test");
        p["units"].as_array_mut().unwrap().insert(0,json!({"startSample":0,"endSample":50,"language":"test","features":{"class":"closed"},"stress":0.}));
        assert_eq!(sample(&law,&p,&mut b),0.);
    }
    #[test]
    fn exact_observed_target_fit_and_independent_source_rejection(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(2_000_000_000,2_000_000_000);let p=performance_();let actual=trajectory(&law(),&p,&policy(),&mut b,&cancel).unwrap();
        let frames=actual["frames"].as_array().unwrap().iter().map(|f|json!({"sample":f["sample"],"values":f["values"],"sigma":{"gesture:opening":1.}})).collect::<Vec<_>>();
        let mut rows=Vec::new();for(i,partition)in["fit","fit","selection"].iter().enumerate(){rows.push(json!({"id":format!("r{i}"),"sourceWork":format!("w{i}"),"sourceRoots":[format!("original{i}")],
            "partition":partition,"performance":p,"frames":frames,"measurementProvenance":{"sourceSha256":format!("sha{i}"),"extractorRevision":"measurement:1"}}));}
        let mut initial=law();initial["rules"][0]["targets"]["a"]=json!(0.4);initial["rules"][1]["targets"]["a"]=json!(0.4);
        let result=fit_targets(&initial,&json!(rows),&policy(),&mut b,&cancel).unwrap();assert_eq!(result["state"],"fitted");
        assert!((result["model"]["rules"][0]["targets"]["a"].as_f64().unwrap()-0.8).abs()<1e-5);
        rows[2]["sourceRoots"]=rows[0]["sourceRoots"].clone();assert!(fit_targets(&initial,&json!(rows),&policy(),&mut b,&cancel).is_err());
    }
}
