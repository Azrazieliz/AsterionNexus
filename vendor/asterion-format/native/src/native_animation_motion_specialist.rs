//! Reuse E04's independently acquired spatial-motion sequence specialist in
//! actual rig production. Scoring is teacher-forced on complete alternative
//! observed motion records, not an expensive autoregressive second generator.
//! Only uncertain contradictory observed displacements may be withheld. No
//! learned probability manufactures a raster observation or metric 3D pose.
use super::*;

fn vector(row:&Value)->Option<[f64;2]>{
    let a=row.as_array().filter(|v|v.len()==2)?;
    let v=[a[0].as_f64()?,a[1].as_f64()?];
    v.iter().all(|n|n.is_finite()).then_some(v)
}
fn norm(v:[f64;2])->f64{v[0].hypot(v[1])}
fn difference(a:[f64;2],z:[f64;2])->f64{norm([a[0]-z[0],a[1]-z[1]])}

// Same compact direction representation as the actual E04 corpus target.
fn direction(tracks:&[Value])->Result<Value>{
    let mut total=[[0.;2];16];let mut counts=[0usize;16];
    for frame in tracks{
        let row=frame.as_array().filter(|r|r.len()==16).ok_or("E_SHAPE: observed animation region roster")?;
        for(k,p)in row.iter().enumerate(){if p.is_null(){continue;}
            let [x,y]=vector(p).ok_or("E_NUMERIC: observed animation vector")?;
            total[k][0]+=x;total[k][1]+=y;counts[k]+=1;
        }
    }
    let regions=(0..16).map(|k|if counts[k]==0{Value::Null}else{
        json!([(total[k][0]*1000./counts[k]as f64).round()as i32,
            (total[k][1]*1000./counts[k]as f64).round()as i32,counts[k]])
    }).collect::<Vec<_>>();
    Ok(json!({"kind":"motion","displacementMilliAndSupport":regions}))
}
fn phase(tracks:&[Value])->Result<Vec<f64>>{
    let mut values=vec![0.];let mut elapsed=0.;
    for frame in tracks{
        let rows=frame.as_array().filter(|v|v.len()==16).ok_or("E_SHAPE: actual motion tracks")?;
        let (energy,count)=rows.iter().filter_map(vector).fold((0.,0usize),|(sum,n),v|(sum+v[0]*v[0]+v[1]*v[1],n+1));
        if count>0{elapsed+=(energy/count as f64).sqrt();}values.push(elapsed);
    }
    let n=values.len()-1;
    for(i,v)in values.iter_mut().enumerate(){*v=if elapsed>0.{*v/elapsed}else{i as f64/n.max(1)as f64};}
    Ok(values)
}

pub(super) fn alternative(guide:&Value,w:usize,h:usize,b:&mut Budget<'_>)->Result<Option<(Vec<Value>,Vec<[usize;2]>)>>{
    let original=guide["law"]["tracks"].as_array().ok_or("E_SHAPE: actual motion guide")?;
    let evidence=guide["evidence"]["intervals"].as_array().filter(|r|r.len()==original.len()).ok_or("E_EVIDENCE: exact motion intervals")?;
    if original.len()<3{return Ok(None);}
    let mut filtered=original.clone();let mut withheld=Vec::new();
    let pixel=(1./w as f64).hypot(1./h as f64);
    for t in 1..original.len()-1{b.check()?;for k in 0..16{
        b.charge(96,0)?;
        let Some(a)=vector(&original[t-1][k])else{continue;};
        let Some(x)=vector(&original[t][k])else{continue;};
        let Some(z)=vector(&original[t+1][k])else{continue;};
        let margin=|i:usize|evidence[i]["reciprocalMargins"][k].as_f64();
        let (Some(am),Some(xm),Some(zm))=(margin(t-1),margin(t),margin(t+1))else{continue;};
        if ![am,xm,zm].iter().all(|n|n.is_finite()&&*n>0.){continue;}
        // Preserve observed holds and real abrupt motion. Only propose
        // withholding when both adjacent *independently high support*
        // correspondences agree, while this reciprocal match is weak and
        // contradicts their direction by more than actual pixel spacing.
        if xm>=am.min(zm)*0.5||a[0]*z[0]+a[1]*z[1]<=0.||norm(x)==0.{continue;}
        let disagreement=difference(a,z);
        if difference(a,x).min(difference(z,x))<=2.*disagreement+2.*pixel{continue;}
        if x[0]*(a[0]+z[0])+x[1]*(a[1]+z[1])>=0.{continue;}
        filtered[t][k]=Value::Null;withheld.push([t,k]);
    }}
    if withheld.is_empty(){Ok(None)}else{Ok(Some((filtered,withheld)))}
}

fn mean_nll(logits:&Value,targets:&[i64],cap:usize,vocabulary:usize,b:&mut Budget<'_>)->Result<f64>{
    if logits["shape"]!=json!([1,cap,vocabulary])||targets.is_empty()||targets.len()>cap{
        return Err("E_SHAPE: actual E04 spatial-motion logits".into());
    }
    let values=logits["values"].as_array().filter(|r|r.len()==product(&[cap,vocabulary]).unwrap_or(0)).ok_or("E_SHAPE: E04 motion sequence")?;
    let mut sum=0.;
    for(i,&target)in targets.iter().enumerate(){
        b.check()?;b.charge((vocabulary as u64).saturating_mul(64),0)?;
        let row=&values[i*vocabulary..(i+1)*vocabulary];let target=usize::try_from(target)?;
        if target>=vocabulary{return Err("E_BINDING: motion target vocabulary".into());}
        let mut maximum=f64::NEG_INFINITY;
        for v in row{maximum=maximum.max(finite(v)?);}
        let mut mass=0.;
        for v in row{mass+=libm::exp(finite(v)?-maximum);}
        sum+=libm::log(mass)+maximum-finite(&row[target])?;
    }
    let mean=sum/targets.len()as f64;
    if !mean.is_finite(){return Err("E_NUMERIC: actual motion sequence likelihood".into());}
    Ok(mean)
}

pub(super) fn reconcile(guide:&mut Value,alternative:(Vec<Value>,Vec<[usize;2]>),head:&Value,lex:&Value,text:&Value,pages:&[Value],
    call:&impl Fn(&str,Value,&mut Budget<'_>)->Result<Value>,b:&mut Budget<'_>)->Result<()>{
    let (filtered,withheld)=alternative;
    let cap=positive(&head["inputs"]["tokens"]["shape"][1])?;
    let output=head["outputs"]["logits"].as_str().ok_or("E_MODEL: actual motion logits edge")?;
    let vocabulary=positive(&head["nodes"].as_array().and_then(|nodes|nodes.iter().find(|row|row["id"]==output))
        .ok_or("E_MODEL: motion output")?["shape"][2])?;
    if head["inputs"]["tokens"]["shape"]!=json!([1,cap]){
        return Err("E_SHAPE: acquired E04 spatial-motion specialist".into());
    }
    let original=guide["law"]["tracks"].as_array().ok_or("E_SHAPE: source motion law")?;
    let score=|rows:&[Value],b:&mut Budget<'_>|->Result<f64>{
        let target=direction(rows)?;
        let ids=crate::owned_animation_corpus::tokens(&serde_json::to_string(&target)?,cap+1,lex,b)?;
        if ids.len()<2{return Err("E_MODEL: acquired E04 direction token sequence".into());}
        let mut input=ids[..ids.len()-1].to_vec();input.resize(cap,0);
        let tokens=json!({"shape":[1,cap],"dtype":"int32","values":input});
        // All actual typed construction pages are evaluated against the
        // same motion alternative without discarding selected knowledge.
        let mut sum=0.;let mut count=0usize;
        for page in std::iter::once(text).chain(pages){
            b.check()?;
            let native=page.get("native").unwrap_or(&page["context"]);
            let mask=page.get("native_mask").unwrap_or(&page["mask"]);
            if native["shape"]!=head["inputs"]["native"]["shape"]||mask["shape"]!=head["inputs"]["native_mask"]["shape"]{
                return Err("E_SHAPE: acquired spatial-motion context differs from ordinary animation".into());
            }
            let mut observed=call("spatial-motion",json!({"native":native,"native_mask":mask,"tokens":tokens}),b)?;
            let logits=observed["outputs"]["logits"].take();
            sum+=mean_nll(&logits,&ids[1..],cap,vocabulary,b)?;count+=1;
        }
        Ok(sum/count as f64)
    };
    let before=score(original,b)?;let after=score(&filtered,b)?;
    // Average token likelihood is a learned contextual preference, not
    // calibrated motion truth. Withhold only when actual independent pixel
    // evidence already identified a contradiction and the learned ranking
    // improves by more than a numerical tie.
    let chosen=after+0.01<before;
    if chosen{
        guide["law"]["phase"]=json!(phase(&filtered)?);
        guide["law"]["tracks"]=json!(filtered);
    }
    guide["evidence"]["learnedMotionReconciliation"]=json!({"schema":"asterion.e04-observed-motion-reconciliation/1",
        "specialist":"spatial-motion","candidateScope":"subset of actual reciprocal pixel observations","rawMeanTokenNll":before,
        "subsetMeanTokenNll":after,"withheldIfSelected":withheld,"subsetSelected":chosen,"independentMotionCapture":false,
        "inventedObservations":false});
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn only_a_weak_reversing_region_is_an_alternative_and_scoring_uses_actual_logits()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let row=|v:Value|{let mut cells=vec![Value::Null;16];cells[4]=v;json!(cells)};
        let margin=|v:f64|{let mut cells=vec![Value::Null;16];cells[4]=json!(v);json!({"reciprocalMargins":cells})};
        let tracks=vec![row(json!([0.1,0.])),row(json!([-0.1,0.])),row(json!([0.11,0.]))];
        let guide=json!({"law":{"tracks":tracks},"evidence":{"intervals":[margin(5.),margin(0.5),margin(6.)]}});
        let (filtered,withheld)=alternative(&guide,144,96,&mut b)?.unwrap();
        assert_eq!(withheld,vec![[1,4]]);
        assert_eq!(filtered[0],guide["law"]["tracks"][0]);assert_eq!(filtered[2],guide["law"]["tracks"][2]);
        assert_eq!(filtered[1][4],Value::Null);
        let raw=direction(guide["law"]["tracks"].as_array().unwrap())?;
        let candidate=direction(&filtered)?;
        assert_eq!(raw["displacementMilliAndSupport"][4],json!([37,0,3]));
        assert_eq!(candidate["displacementMilliAndSupport"][4],json!([105,0,2]));
        let p=json!({"shape":[1,2,3],"values":[4.,0.,0.,0.,4.,0.]});
        assert!(mean_nll(&p,&[0,1],2,3,&mut b)?<mean_nll(&p,&[1,2],2,3,&mut b)?);
        Ok(())
    }
}
