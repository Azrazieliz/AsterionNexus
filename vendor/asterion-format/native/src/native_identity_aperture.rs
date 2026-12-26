//! Reviewed aperture views are independent of their source's sample count.
//! Multiple genuinely different visible regions of the same original must
//! not disappear into a single averaged identity vector. Use second-best
//! distinct-original support, and independently compare held source groups
//! against ordinary averaged source representations. Retrieval only.
use super::{Budget,Result,Value,json,normalize,adapt,vector,sha,text,identity_metric};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

const SCHEMA:&str="asterion.e08-reviewed-aperture-priority/1";
type Group=Vec<Vec<f64>>;
type Bank=BTreeMap<String,BTreeMap<String,Group>>;
fn held(source:&str)->bool{
    source.as_bytes().first().is_some_and(|b|matches!(*b,b'0'|b'4'|b'8'|b'c'))
}
fn key(x:&[f64])->Vec<u64>{x.iter().map(|n|if *n==0.{0}else{n.to_bits()}).collect()}
fn receipt(state:&str)->Value{
    json!({"schema":SCHEMA,"state":state,"sourceDisjoint":true,"confidenceCalibrated":false,
        "exclusionAuthority":false,"canonicalWrite":false,"qualityAccepted":false})
}
fn dot(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if a.len()!=z.len(){return Err("E_SHAPE: actual reviewed aperture extent".into());}
    b.charge(a.len()as u64,c)?;
    let v=a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>();
    if !v.is_finite(){return Err("E_NUMERIC: aperture identity similarity".into());}
    Ok(v.clamp(-1.,1.))
}
fn supported(query:&[f64],bank:&Bank,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,f64>>{
    let mut scores=BTreeMap::new();
    for(id,sources)in bank{
        let(mut first,mut second)=(-2_f64,-2_f64);
        for rows in sources.values(){
            let mut best=-2_f64;
            for x in rows{best=best.max(dot(query,x,b,c)?);}
            if best>first{second=first;first=best;}else if best>second{second=best;}
        }
        // Exactly two independent originals must support this local view.
        if second>=-1.{scores.insert(id.clone(),second);}
    }
    Ok(scores)
}
fn baseline(query:&[f64],means:&Bank,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,f64>>{
    let mut result=BTreeMap::new();
    for(id,rows)in means{
        let mut best=-2_f64;
        for group in rows.values(){for x in group{best=best.max(dot(query,x,b,c)?);}}
        result.insert(id.clone(),best);
    }
    Ok(result)
}
fn rank(scores:&BTreeMap<String,f64>,id:&str)->usize{
    let Some(own)=scores.get(id)else{return scores.len()+1;};
    1+scores.iter().filter(|(other,score)|other.as_str()!=id&&*score>=own).count()
}
fn means(bank:&Bank,population:&Value,b:&mut Budget,c:&AtomicBool)->Result<Bank>{
    let mut result=Bank::new();
    for(id,sources)in bank{
        let mut averaged=BTreeMap::new();
        for(source,views)in sources{
            let d=views[0].len();
            b.reserve(d as u64*8+source.len()as u64+128)?;
            let mut x=vec![0.;d];
            for v in views{b.charge(d as u64,c)?;for (a,z)in x.iter_mut().zip(v){*a+=z;}}
            if adapt(&mut x,population)?{averaged.insert(source.clone(),vec![x]);}
        }
        result.insert(id.clone(),averaged);
    }
    Ok(result)
}
pub(super) fn fit(rows:&[Value],population:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let mut fit=Bank::new();let mut check=Bank::new();
        let mut seen=BTreeSet::<(String,String,String)>::new();
        let mut originals=BTreeSet::new();let mut dimensions=None;
        // Parse and retain actual normalized unique owner-confirmed views.
        // Every source SHA remains on one deterministic side of the split.
        for row in rows{
            b.charge(1,c)?;
            if row["scope"]!="subject"||row["positive"]!=true{continue;}
            let id=text(&row["term"])?;
            if !identity_metric::identity(id){continue;}
            let source=sha(&row["source"])?;
            let group=super::qualification_group(row)?;
            let aperture=row["aperture"].as_str().filter(|v|!v.is_empty()).unwrap_or("sole-observation");
            let k=(id.to_owned(),source.to_owned(),aperture.to_owned());
            b.reserve((id.len()+source.len()+aperture.len()+128)as u64)?;
            if !seen.insert(k){continue;}
            let mut x=vector(&row["embedding"])?;let d=x.len();
            b.charge(d as u64*2,c)?;
            if dimensions.is_some_and(|n|n!=d)||!normalize(&mut x){return Err("E_SHAPE: reviewed aperture representation".into());}
            dimensions=Some(d);
            let bank=if held(group){&mut check}else{&mut fit};
            let views=bank.entry(id.into()).or_default().entry(group.into()).or_default();
            if views.iter().any(|old|old==&x){continue;}
            b.reserve(d as u64*8+256)?;views.push(x);
            originals.insert(source.to_owned());
        }
        if !fit.values().flat_map(|x|x.values()).any(|x|x.len()>1){return Ok(receipt("no-distinct-same-original-apertures"));}
        // Exact duplicates across different purported fitting originals
        // cannot manufacture a second independent source of support.
        let mut fit_vectors=BTreeSet::<Vec<u64>>::new();
        for sources in fit.values_mut(){
            let mut unique=BTreeSet::new();
            for views in sources.values_mut(){
                for v in std::mem::take(views){
                    b.charge(v.len()as u64,c)?;b.reserve(v.len()as u64*16+128)?;
                    if unique.insert(key(&v)){fit_vectors.insert(key(&v));views.push(v);}
                }
            }
            sources.retain(|_,views|!views.is_empty());
        }
        if fit.len()<2||fit.values().any(|sources|sources.len()<2){return Ok(receipt("insufficient-independent-aperture-fit"));}
        let classes=fit.keys().cloned().collect::<BTreeSet<_>>();
        let mut qualified=receipt("insufficient-independent-aperture-holdout");
        // Compare both ordinary raw and population-adapted averaged source
        // views. An unsupported/cancelled baseline mean has no score, not
        // a fabricated perfect or zero-confidence match.
        let raw=means(&fit,&Value::Null,b,c)?;
        let adapted=means(&fit,population,b,c)?;
        let mut evaluated=BTreeMap::<String,(usize,usize,usize)>::new();
        let mut held_classes=BTreeSet::new();let mut held_count=0u64;let mut frontier=0usize;let mut regression=false;
        let mut held_vectors=BTreeSet::<(String,Vec<u64>)>::new();
        for(id,sources)in &check{
            if !classes.contains(id){continue;}
            for(source,views)in sources{
                let mut worst=(0,0,0);
                for x in views{
                    b.charge(x.len()as u64,c)?;
                    let bits=key(x);if fit_vectors.contains(&bits){continue;}
                    b.reserve(x.len()as u64*8+id.len()as u64+128)?;
                    if !held_vectors.insert((id.clone(),bits)){continue;}
                    let score=rank(&supported(x,&fit,b,c)?,id);
                    let raw_rank=rank(&baseline(x,&raw,b,c)?,id);
                    let mut y=x.clone();if !adapt(&mut y,population)?{continue;}
                    let adapted_rank=rank(&baseline(&y,&adapted,b,c)?,id);
                    if score>raw_rank||score>adapted_rank{regression=true;}
                    worst.0=worst.0.max(score);worst.1=worst.1.max(raw_rank);worst.2=worst.2.max(adapted_rank);
                    held_count+=1;
                }
                if worst.0>0{
                    held_classes.insert(id.clone());frontier=frontier.max(worst.0);
                    let result=evaluated.entry(source.clone()).or_default();
                    result.0=result.0.max(worst.0);result.1=result.1.max(worst.1);result.2=result.2.max(worst.2);
                }
            }
        }
        qualified["fitIdentities"]=json!(fit.len());
        qualified["heldOriginals"]=json!(evaluated.len());qualified["heldApertures"]=json!(held_count);
        qualified["heldSourceWorstRanks"]=json!(evaluated.values().map(|(a,x,y)|[a,x,y]).collect::<Vec<_>>());
        if held_classes!=classes||evaluated.is_empty(){return Ok(qualified);}
        if regression||evaluated.values().any(|(a,x,y)|a>x||a>y){
            qualified["state"]=json!("heldout-aperture-regression");return Ok(qualified);
        }
        if !evaluated.values().any(|(a,x,y)|a<x.min(y)){
            qualified["state"]=json!("heldout-aperture-no-independent-gain");return Ok(qualified);
        }
        qualified["state"]=json!("qualified-aperture-priority");
        qualified["activeRepresentation"]=json!("second-distinct-reviewed-source-group-local-view-support");
        qualified["dimension"]=json!(dimensions.unwrap());
        qualified["heldOutRecallFrontier"]=json!(frontier);
        qualified["reviewedSources"]=json!(originals);
        qualified["fitViews"]=json!(fit);
        Ok(qualified)
    })
}
pub(super) fn priority(model:&Value,raw:&[f64],source:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    let model=&model["identityMetric"]["apertureMetric"];
    if model["state"]!="qualified-aperture-priority"{return Ok(vec![]);}
    if model["schema"]!=SCHEMA||model["exclusionAuthority"]!=false||model["canonicalWrite"]!=false||model["sourceDisjoint"]!=true||
        model["confidenceCalibrated"]!=false||model["dimension"]!=json!(raw.len()){
        return Err("E_SCOPE: exact evaluated aperture priority model".into());
    }
    if model["reviewedSources"].as_array().ok_or("E_EVIDENCE: reviewed aperture originals")?.iter().any(|v|v==source){return Ok(vec![]);}
    let bank=model["fitViews"].as_object().filter(|v|v.len()>=2).ok_or("E_EVIDENCE: distinct source aperture bank")?;
    let frontier=model["heldOutRecallFrontier"].as_u64().filter(|v|*v>0&&*v<=bank.len()as u64)
        .ok_or("E_EVIDENCE: held aperture frontier")? as usize;
    b.reserve(raw.len()as u64*8)?;
    let mut query=raw.to_vec();if !normalize(&mut query){return Ok(vec![]);}
    // The fitted bank is already resident as native wire data. Stream its
    // exact source views directly; do not clone/deserialise the complete
    // roster for every newly observed original.
    let mut scores=Vec::new();
    for(id,sources)in bank{
        if !identity_metric::identity(id){return Err("E_SCOPE: reviewed CH aperture identity".into());}
        let sources=sources.as_object().filter(|v|v.len()>=2).ok_or("E_EVIDENCE: second independent source support")?;
        let(mut first,mut second)=(-2_f64,-2_f64);
        for(source,views)in sources{
            if source.len()!=64||!source.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v))||held(source){
                return Err("E_EVIDENCE: exact independent fitting source".into());
            }
            let views=views.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: retained source aperture directions")?;
            let mut best=-2_f64;
            for view in views{
                let vector=view.as_array().filter(|v|v.len()==query.len()).ok_or("E_SHAPE: fitted aperture direction")?;
                let(mut norm,mut dot)=(0.,0.);
                b.charge(query.len()as u64*3,c)?;
                for(x,v)in query.iter().zip(vector){
                    let v=v.as_f64().filter(|n|n.is_finite()).ok_or("E_NUMERIC: fitted aperture scalar")?;
                    norm+=v*v;dot+=x*v;
                }
                if !norm.is_finite()||(norm-1.).abs()>1e-8||!dot.is_finite(){return Err("E_SHAPE: normalized fitted aperture direction".into());}
                best=best.max(dot.clamp(-1.,1.));
            }
            if best>first{second=first;first=best;}else if best>second{second=best;}
        }
        b.reserve(id.len()as u64+64)?;scores.push((id.clone(),second));
    }
    scores.sort_by(|a,z|z.1.total_cmp(&a.1).then_with(||a.0.cmp(&z.0)));
    let cutoff=scores.get(frontier-1).map(|v|v.1).unwrap_or(-1.);
    scores.retain(|(_,score)|*score>=cutoff&&*score>0.);
    Ok(scores)
}
