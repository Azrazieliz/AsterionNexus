//! Learn an appearance metric that can transfer to characters whose
//! identities supplied no metric-fitting data. Ordinary exact subject
//! reviews provide supervision; no special regional annotation, inferred
//! K07 trait label, or automatic graph decision is used as truth.
//! Held character identities receive a separate one-shot support source
//! and unseen view queries. All supported identities are rival candidates.
use super::{Budget,Result,Value,json,normalize,weighted,Sample,identity};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

const SCHEMA:&str="asterion.e08-identity-transfer-metric/1";
type Groups<'a>=BTreeMap<&'a str,BTreeMap<&'a str,Vec<f64>>>;
fn held_identity(id:&str)->bool{Sha256::digest(id.as_bytes())[0]&3==0}
fn dot(a:&[f64],z:&[f64])->f64{a.iter().zip(z).map(|(x,y)|x*y).sum()}
fn bits(x:&[f64])->Vec<u64>{x.iter().map(|n|if *n==0.{0}else{n.to_bits()}).collect()}
fn source_means<'a>(samples:&[Sample<'a>],b:&mut Budget,c:&AtomicBool)->Result<Groups<'a>>{
    let mut identities=BTreeMap::<&str,BTreeSet<&str>>::new();
    for row in samples{b.charge(1,c)?;identities.entry(row.source).or_default().insert(row.identity);}
    let mut acc=BTreeMap::<(&str,&str),(Vec<f64>,BTreeSet<Vec<u64>>)>::new();
    for row in samples{
        // Multi-character source groups cannot straddle the independent
        // identity boundary or provide a leaked rival.
        if identities[row.source].len()!=1{continue;}
        let d=row.embedding.len();b.charge(d as u64,c)?;
        let key=(row.identity,row.source);
        if !acc.contains_key(&key){b.reserve(d as u64*8+256)?;}
        let e=acc.entry(key).or_insert_with(||(vec![0.;d],BTreeSet::new()));
        if e.0.len()!=d{return Err("E_SHAPE: compatible identity transfer features".into());}
        let key=bits(row.embedding);if e.1.contains(&key){continue;}
        b.reserve(d as u64*8+64)?;e.1.insert(key);
        for (sum,x) in e.0.iter_mut().zip(row.embedding){*sum+=x;}
    }
    let mut groups=Groups::new();
    for ((id,source),(mut vector,seen))in acc{
        b.release(seen.len()as u64*(vector.len()as u64*8+64));
        if normalize(&mut vector){groups.entry(id).or_default().insert(source,vector);}
    }
    Ok(groups)
}
fn mean<'a>(values:impl Iterator<Item=&'a Vec<f64>>,d:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let mut out=vec![0.;d];let mut n=0u64;
    for x in values{if x.len()!=d{return Err("E_SHAPE: transfer mean".into());}
        b.charge(d as u64,c)?;for(i,v)in x.iter().enumerate(){out[i]+=v;}n+=1;}
    if n==0{return Err("E_EVIDENCE: transfer mean without source groups".into());}
    for v in &mut out{*v/=n as f64;}Ok(out)
}
#[derive(Clone)]
struct Axis{direction:Vec<f64>,shrink:f64}
fn apply(x:&mut [f64],weights:&[f64],axes:&[Axis],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(x.len()as u64*4,c)?;
    if !weighted(x,weights)?{return Ok(false);}
    for a in axes{
        if a.direction.len()!=x.len(){return Err("E_SHAPE: transfer nuisance axis".into());}
        b.charge(x.len()as u64*4,c)?;
        let scale=dot(x,&a.direction)*a.shrink;
        for(v,u)in x.iter_mut().zip(&a.direction){*v-=scale*u;}
    }
    Ok(normalize(x))
}
fn rank(q:&[f64],id:&str,bank:&BTreeMap<&str,Vec<f64>>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let own=bank.get(id).ok_or("E_EVIDENCE: held identity support source")?;
    let threshold=dot(q,own);let mut rank=1;
    for (&candidate,v)in bank{
        b.charge(q.len()as u64,c)?;
        if candidate!=id&&dot(q,v)>=threshold{rank+=1;}
    }Ok(rank)
}
fn bank<'a>(support:&BTreeMap<&'a str,(&str,&Vec<f64>)>,weights:&[f64],axes:&[Axis],b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,Vec<f64>>>{
    let mut result=BTreeMap::new();
    for (&id,(_,row))in support{
        b.reserve(row.len()as u64*8+128)?;let mut v=row.to_vec();
        if !apply(&mut v,weights,axes,b,c)?{return Err("E_NUMERIC: transfer support vanished".into());}
        result.insert(id,v);
    }Ok(result)
}
pub(super) fn fit(samples:&[Sample<'_>],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let groups=source_means(samples,b,c)?;
        let Some(d)=groups.values().flat_map(|x|x.values()).next().map(Vec::len)else{return Ok(Value::Null)};
        if d==0||groups.values().flat_map(|x|x.values()).any(|x|x.len()!=d){return Err("E_SHAPE: exact transfer feature space".into());}
        let train=groups.iter().filter(|(id,rows)|!held_identity(id)&&rows.len()>=2).collect::<Vec<_>>();
        let mut support=BTreeMap::new();let mut fit_vectors=BTreeSet::new();let mut all_review_groups=BTreeSet::new();
        for (&id,rows)in &groups{
            let (&source,v)=rows.first_key_value().unwrap();support.insert(id,(source,v));
            for (&source,v)in rows{b.charge(d as u64,c)?;all_review_groups.insert(source);
                if !held_identity(id)||source==*rows.first_key_value().unwrap().0{
                    b.reserve(d as u64*8+64)?;fit_vectors.insert(bits(v));
                }}
        }
        let held_count=groups.iter().filter(|(id,rows)|held_identity(id)&&rows.len()>=2).count();
        let base=||json!({"schema":SCHEMA,"state":"insufficient-identity-disjoint-views","fitIdentities":train.len(),
            "heldIdentitiesWithViews":held_count,"identityDisjoint":true,"confidenceCalibrated":false,"canonicalWrite":false,"exclusionAuthority":false});
        if train.len()<2||held_count<2{return Ok(base());}
        let mut centroids=Vec::new();let mut within=vec![0.;d];let mut between=vec![0.;d];
        let n=train.len()as f64;
        for (_,rows)in &train{
            b.reserve(d as u64*8+64)?;let center=mean(rows.values(),d,b,c)?;
            let w=1./(n*rows.len()as f64);
            for v in rows.values(){b.charge(d as u64,c)?;for i in 0..d{within[i]+=(v[i]-center[i]).powi(2)*w;}}
            centroids.push(center);
        }
        let center=mean(centroids.iter(),d,b,c)?;
        for v in &centroids{b.charge(d as u64,c)?;for i in 0..d{between[i]+=(v[i]-center[i]).powi(2)/n;}}
        let peak=within.iter().zip(&between).map(|(a,z)|a+z).fold(0.,f64::max);
        if peak<=0.||!peak.is_finite(){return Ok(base());}
        let ridge=(peak*0.01).max(f64::MIN_POSITIVE);
        let source_count=train.iter().map(|(_,rows)|rows.len()).sum::<usize>() as f64;
        let evidence=source_count/(source_count+d as f64);
        let mut weights=within.iter().zip(&between).map(|(w,z)|((1.-evidence)+evidence*(z+ridge)/(w+ridge)).sqrt()).collect::<Vec<_>>();
        let avg=weights.iter().sum::<f64>()/d as f64;for x in &mut weights{*x/=avg;}
        if weights.iter().any(|w|!w.is_finite()||*w<=0.){return Err("E_NUMERIC: transfer diagonal".into());}
        // Learn correlated nuisance directions from same-character view
        // residuals, not just independent channel weights. Each candidate
        // axis must have actual within-class support across multiple fit
        // identities and greater within than between-class variation.
        let mut weighted_train=Vec::<Vec<Vec<f64>>>::new();let mut weighted_centers=Vec::new();
        for (_,rows)in &train{
            let mut list=Vec::new();
            for v in rows.values(){b.reserve(d as u64*8+32)?;let mut x=v.clone();
                if !apply(&mut x,&weights,&[],b,c)?{return Err("E_NUMERIC: transfer weighted fit views".into());}list.push(x);}
            b.reserve(d as u64*8+32)?;weighted_centers.push(mean(list.iter(),d,b,c)?);weighted_train.push(list);
        }
        let overall=mean(weighted_centers.iter(),d,b,c)?;
        let mut axes=Vec::<Axis>::new();
        'directions:for (views,mean)in weighted_train.iter().zip(&weighted_centers){for view in views{
            // Reserve enough actual remaining grant for independent ranking.
            // Adaptive rank is bounded by the observed feature topology and
            // physical grant, never a fixed number of learned coordinates.
            let estimate=(d as u64).saturating_mul(8).saturating_mul((axes.len()as u64).saturating_add(source_count as u64).saturating_add(32));
            if axes.len()>=d||estimate>b.max_work.saturating_sub(b.work)/3||d as u64*8+64>b.max_bytes.saturating_sub(b.live_bytes)/3{break 'directions;}
            let mut u=view.iter().zip(mean).map(|(x,m)|x-m).collect::<Vec<_>>();
            for a in &axes{b.charge(d as u64*4,c)?;let v=dot(&u,&a.direction);for(x,z)in u.iter_mut().zip(&a.direction){*x-=v*z;}}
            if !normalize(&mut u){continue;}
            let(mut w,mut z,mut supported)=(0.,0.,0usize);
            for(views,m)in weighted_train.iter().zip(&weighted_centers){
                b.charge(d as u64*(views.len()as u64+2),c)?;
                let mu=dot(m,&u);let local=views.iter().map(|v|(dot(v,&u)-mu).powi(2)).sum::<f64>()/views.len()as f64;
                if local>1e-10{supported+=1;}w+=local/n;z+=(mu-dot(&overall,&u)).powi(2)/n;
            }
            if supported<2||w<=z||w+z<=1e-10{continue;}
            let shrink=(1.-((z+ridge)/(w+ridge)).sqrt()).clamp(0.,1.)*evidence;
            if shrink>1e-6{b.reserve(d as u64*8+64)?;axes.push(Axis{direction:u,shrink});}
        }}
        let neutral=vec![1.;d];let raw=bank(&support,&neutral,&[],b,c)?;let diagonal=bank(&support,&weights,&[],b,c)?;
        let mixed=if axes.is_empty(){None}else{Some(bank(&support,&weights,&axes,b,c)?)};
        let(mut tested,mut tested_ids,mut duplicate)=(0usize,BTreeSet::new(),0usize);
        let(mut diag_good,mut diag_bad,mut mixed_good,mut mixed_bad)=(0usize,0usize,0usize,0usize);
        let(mut diag_frontier,mut mixed_frontier)=(0usize,0usize);let mut held_vectors=BTreeSet::new();
        for (&id,rows)in groups.iter().filter(|(id,rows)|held_identity(id)&&rows.len()>=2){
            let first=*rows.first_key_value().unwrap().0;
            for (&source,v)in rows{if source==first{continue;}
                let key=bits(v);if fit_vectors.contains(&key)||!held_vectors.insert(key){duplicate+=1;continue;}
                b.reserve(d as u64*8+64)?;
                let r=rank(v,id,&raw,b,c)?;
                let mut x=v.clone();if !apply(&mut x,&weights,&[],b,c)?{continue;}let a=rank(&x,id,&diagonal,b,c)?;
                let z=if let Some(bank)=&mixed{let mut x=v.clone();if !apply(&mut x,&weights,&axes,b,c)?{continue;}rank(&x,id,bank,b,c)?}else{a};
                tested+=1;tested_ids.insert(id);diag_frontier=diag_frontier.max(a);mixed_frontier=mixed_frontier.max(z);
                if a<r{diag_good+=1;}else if a>r{diag_bad+=1;}
                if z<r.min(a){mixed_good+=1;}else if z>r.min(a){mixed_bad+=1;}
            }
        }
        let mixed_accepted=tested_ids.len()>=2&&mixed_good>0&&mixed_bad==0;
        let diag_accepted=tested_ids.len()>=2&&diag_good>0&&diag_bad==0;
        let promoted=mixed_accepted||diag_accepted;
        let mut result=json!({"schema":SCHEMA,"state":if promoted{"qualified-identity-disjoint-retrieval-priority"}else{"unresolved-identity-transfer-gain"},
            "fitIdentities":train.len(),"heldQueryIdentities":tested_ids.len(),"heldQuerySources":tested,
            "fitSupportPolicy":"one-exact-reviewed-source-group-per-character-minimum-digest/1",
            "identityPartition":"sha256-character-id-first-byte-mod4/1","identityDisjoint":true,"sourceDisjoint":true,
            "heldDuplicateFeaturesExcluded":duplicate,"diagonalImprovements":diag_good,"diagonalRegressions":diag_bad,
            "correlatedNuisanceImprovements":mixed_good,"correlatedNuisanceRegressions":mixed_bad,
            "fittedNuisanceAxes":axes.len(),"assessment":"local-one-shot-held-unseen-character-retrieval-not-open-set-calibration",
            "nearAliasIndependenceEstablished":false,"confidenceCalibrated":false,"qualityAccepted":false,"canonicalWrite":false,"exclusionAuthority":false});
        if promoted{
            let (selected,axis,frontier)=if mixed_accepted{(mixed.unwrap(),axes,mixed_frontier)}else{(diagonal,Vec::new(),diag_frontier)};
            result["weights"]=json!(weights);
            result["axes"]=json!(axis.into_iter().map(|a|json!({"direction":a.direction,"shrink":a.shrink})).collect::<Vec<_>>());
            result["support"]=json!(selected);result["heldRecallFrontier"]=json!(frontier);
            result["reviewedSourceGroups"]=json!(all_review_groups);
            result["selectedLaw"]=json!(if mixed_accepted{"correlated-nuisance-suppression"}else{"diagonal-transfer"});
        }Ok(result)
    })
}
pub(super) fn priority(model:&Value,embedding:&[f64],source_group:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    if model["state"]!="qualified-identity-disjoint-retrieval-priority"{return Ok(Vec::new());}
    if model["schema"]!=SCHEMA||model["identityDisjoint"]!=true||model["sourceDisjoint"]!=true||
        model["confidenceCalibrated"]!=false||model["exclusionAuthority"]!=false||model["canonicalWrite"]!=false{
        return Err("E_EVIDENCE: identity-disjoint retrieval metric".into());}
    let sources=model["reviewedSourceGroups"].as_array().ok_or("E_EVIDENCE: transfer source groups")?;
    b.charge(sources.len()as u64,c)?;
    if sources.iter().any(|x|x.as_str()==Some(source_group)){return Ok(Vec::new());}
    let weights=super::vector(&model["weights"])?;let mut axes=Vec::new();
    for a in model["axes"].as_array().ok_or("E_MODEL: transfer nuisance axes")?{
        let direction=super::vector(&a["direction"])?;let shrink=a["shrink"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=1.).ok_or("E_NUMERIC: transfer shrink")?;
        if direction.len()!=embedding.len(){return Err("E_SHAPE: transfer nuisance direction".into());}
        b.reserve(direction.len()as u64*8+64)?;axes.push(Axis{direction,shrink});
    }
    let mut x=embedding.to_vec();if !apply(&mut x,&weights,&axes,b,c)?{return Ok(Vec::new());}
    let support=model["support"].as_object().ok_or("E_EVIDENCE: transfer exact positive support")?;
    let frontier=model["heldRecallFrontier"].as_u64().filter(|n|*n>0&&*n<=support.len()as u64).ok_or("E_EVIDENCE: transfer recall frontier")?as usize;
    let mut scores=Vec::new();
    for(id,vector)in support{if !identity(id){return Err("E_SCOPE: transfer identity support".into());}
        let y=super::vector(vector)?;if y.len()!=x.len(){return Err("E_SHAPE: transfer support extent".into());}
        b.charge(x.len()as u64,c)?;b.reserve(id.len()as u64+64)?;scores.push((id.clone(),dot(&x,&y).clamp(-1.,1.)));}
    scores.sort_by(|a,z|z.1.total_cmp(&a.1).then_with(||a.0.cmp(&z.0)));
    let threshold=scores.get(frontier-1).map(|r|r.1).unwrap_or(f64::NEG_INFINITY);
    scores.retain(|r|r.1>=threshold);Ok(scores)
}
