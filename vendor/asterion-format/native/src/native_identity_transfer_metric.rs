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
/// Correlated spectral challenger, fitted exclusively to equal-weight
/// source families of the study identities. Unlike a greedy residual basis,
/// this diagonalizes the joint signed within-minus-between covariance, so a
/// shared nuisance direction cannot depend on the order of its examples.
/// Resource admission is optional; the ordinary diagonal/greedy qualification
/// always completes first and remains valid when dense fitting cannot finish.
fn spectral_axes(train:&[Vec<Vec<f64>>],centers:&[Vec<f64>],overall:&[f64],
    ridge:f64,evidence:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<Axis>>{
    let d=overall.len();let square=d.checked_mul(d).ok_or("E_LIMIT: spectral covariance extent")?;
    b.reserve((square as u64).saturating_mul(16).saturating_add(d as u64*24))?;
    let mut m=vec![0.;square];let mut basis=vec![0.;square];
    let n=train.len()as f64;
    for (views,center) in train.iter().zip(centers){
        let u=center.iter().zip(overall).map(|(x,y)|x-y).collect::<Vec<_>>();
        let w=1./(n*views.len()as f64);
        b.charge(square as u64,c)?;
        for i in 0..d{for j in 0..d{m[i*d+j]-=u[i]*u[j]/n;}}
        for view in views{
            let u=view.iter().zip(center).map(|(x,y)|x-y).collect::<Vec<_>>();
            b.charge(square as u64,c)?;
            for i in 0..d{for j in 0..d{m[i*d+j]+=w*u[i]*u[j];}}
        }
    }
    for i in 0..d{basis[i*d+i]=1.;}
    // Orthogonal Jacobi rotations; stop at relative numerical convergence
    // or a genuine work/cancellation boundary, never serialize a partial basis.
    let scale=m.iter().map(|x|x.abs()).fold(0.,f64::max);
    if !scale.is_finite(){return Err("E_NUMERIC: spectral covariance".into());}
    if scale==0.{return Ok(Vec::new());}
    let tolerance=scale*f64::EPSILON.sqrt();
    loop{
        let mut largest=0.0f64;
        b.charge(square as u64,c)?;
        for p in 0..d{for q in p+1..d{
            let x=m[p*d+q];largest=largest.max(x.abs());if x.abs()<=tolerance{continue;}
            b.charge((d as u64).saturating_mul(12),c)?;
            let angle=0.5*(2.*x).atan2(m[q*d+q]-m[p*d+p]);
            let (sn,cs)=angle.sin_cos();
            let a=m[p*d+p];let z=m[q*d+q];
            m[p*d+p]=cs*cs*a-2.*sn*cs*x+sn*sn*z;
            m[q*d+q]=sn*sn*a+2.*sn*cs*x+cs*cs*z;
            m[p*d+q]=0.;m[q*d+p]=0.;
            for k in 0..d{
                if k!=p&&k!=q{
                    let(a,z)=(m[k*d+p],m[k*d+q]);
                    let u=cs*a-sn*z;let v=sn*a+cs*z;
                    m[k*d+p]=u;m[p*d+k]=u;m[k*d+q]=v;m[q*d+k]=v;
                }
                let(a,z)=(basis[k*d+p],basis[k*d+q]);
                basis[k*d+p]=cs*a-sn*z;basis[k*d+q]=sn*a+cs*z;
            }
        }}
        if largest<=tolerance{break;}
    }
    let mut order=(0..d).collect::<Vec<_>>();
    order.sort_by(|&a,&z|m[z*d+z].total_cmp(&m[a*d+a]).then(a.cmp(&z)));
    let mut axes=Vec::new();
    for k in order{
        if m[k*d+k]<=tolerance{break;}
        let u=(0..d).map(|i|basis[i*d+k]).collect::<Vec<_>>();
        let(mut w,mut z,mut supported)=(0.,0.,0usize);
        let global=dot(overall,&u);
        for(views,center)in train.iter().zip(centers){
            b.charge(d as u64*(views.len()as u64+2),c)?;
            let mu=dot(center,&u);let local=views.iter().map(|v|(dot(v,&u)-mu).powi(2)).sum::<f64>()/views.len()as f64;
            if local>1e-10{supported+=1;}w+=local/n;z+=(mu-global).powi(2)/n;
        }
        if supported<2||w<=z||w+z<=1e-10{continue;}
        let shrink=(1.-((z+ridge)/(w+ridge)).sqrt()).clamp(0.,1.)*evidence;
        if shrink>1e-6{b.reserve(d as u64*8+64)?;axes.push(Axis{direction:u,shrink});}
    }
    Ok(axes)
}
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
        // Predeclared spectral challenger uses no held labels while fitting;
        // every exact baseline query must be replayed, and no query may lose
        // rank even relative to the strongest individual incumbent metric.
        // Do not consume the entire remaining shared grant: later independent
        // concept projections still need work. Account the scratch peak and
        // observed work in the parent, including an exhausted challenger.
        let mut optional=Budget::new(b.max_bytes.saturating_sub(b.live_bytes),
            b.max_work.saturating_sub(b.work)/2);
        let spectral=optional.with_live_scope(|b|{
            let candidate=spectral_axes(&weighted_train,&weighted_centers,&overall,ridge,evidence,b,c)?;
            if candidate.is_empty(){return Ok(None);}
            let support_bank=bank(&support,&weights,&candidate,b,c)?;
            let(mut gains,mut losses,mut frontier,mut replayed)=(0usize,0usize,0usize,0usize);
            let mut replay=BTreeSet::new();
            for (&id,rows)in groups.iter().filter(|(id,rows)|held_identity(id)&&rows.len()>=2){
                let first=*rows.first_key_value().unwrap().0;
                for (&source,v)in rows{if source==first{continue;}
                    let key=bits(v);if fit_vectors.contains(&key)||!replay.insert(key){continue;}
                    b.reserve(d as u64*8+64)?;
                    let r=rank(v,id,&raw,b,c)?;
                    let mut x=v.clone();if !apply(&mut x,&weights,&[],b,c)?{continue;}let a=rank(&x,id,&diagonal,b,c)?;
                    let z=if let Some(bank)=&mixed{let mut x=v.clone();if !apply(&mut x,&weights,&axes,b,c)?{continue;}rank(&x,id,bank,b,c)?}else{a};
                    let mut x=v.clone();
                    if !apply(&mut x,&weights,&candidate,b,c)?{return Err("E_NUMERIC: spectral held query vanished".into());}
                    let score=rank(&x,id,&support_bank,b,c)?;
                    let incumbent=r.min(a).min(z);
                    if score<incumbent{gains+=1;}else if score>incumbent{losses+=1;}
                    frontier=frontier.max(score);replayed+=1;
                }
            }
            if replayed!=tested{return Err("E_INTEGRITY: spectral held roster changed".into());}
            Ok(Some((candidate,support_bank,frontier,gains,losses)))
        });
        b.peak_bytes=b.peak_bytes.max(b.live_bytes.saturating_add(optional.peak_bytes));
        b.charge(optional.work,c)?;
        let (spectral,state)=match spectral{
            Ok(v)=>(v,"evaluated"),
            Err(e) if e.to_string().starts_with("E_BUDGET")=>(None,"resource-pending"),
            Err(e) if e.to_string().starts_with("E_NUMERIC")=>(None,"numerically-unqualified"),
            Err(e)=>return Err(e),
        };
        let spectral_accepted=tested_ids.len()>=2&&spectral.as_ref().is_some_and(|(_,_,_,g,l)|*g>0&&*l==0);
        let promoted=spectral_accepted||mixed_accepted||diag_accepted;
        let mut result=json!({"schema":SCHEMA,"state":if promoted{"qualified-identity-disjoint-retrieval-priority"}else{"unresolved-identity-transfer-gain"},
            "fitIdentities":train.len(),"heldQueryIdentities":tested_ids.len(),"heldQuerySources":tested,
            "fitSupportPolicy":"one-exact-reviewed-source-group-per-character-minimum-digest/1",
            "identityPartition":"sha256-character-id-first-byte-mod4/1","identityDisjoint":true,"sourceDisjoint":true,
            "heldDuplicateFeaturesExcluded":duplicate,"diagonalImprovements":diag_good,"diagonalRegressions":diag_bad,
            "correlatedNuisanceImprovements":mixed_good,"correlatedNuisanceRegressions":mixed_bad,
            "spectralAssessment":state,"spectralNuisanceAxes":spectral.as_ref().map(|x|x.0.len()).unwrap_or(0),
            "spectralImprovements":spectral.as_ref().map(|x|x.3),
            "spectralRegressions":spectral.as_ref().map(|x|x.4),"spectralAccepted":spectral_accepted,
            "fittedNuisanceAxes":axes.len(),"assessment":"local-one-shot-held-unseen-character-retrieval-not-open-set-calibration",
            "nearAliasIndependenceEstablished":false,"confidenceCalibrated":false,"qualityAccepted":false,"canonicalWrite":false,"exclusionAuthority":false});
        if promoted{
            let (selected,axis,frontier,law)=if spectral_accepted{
                let(a,s,f,_,_)=spectral.unwrap();
                b.reserve(a.len()as u64*(d as u64*8+64)+s.len()as u64*(d as u64*8+128))?;
                (s,a,f,"spectral-correlated-nuisance-suppression")
            }else if mixed_accepted{(mixed.unwrap(),axes,mixed_frontier,"correlated-nuisance-suppression")}else{
                (diagonal,Vec::new(),diag_frontier,"diagonal-transfer")};
            result["weights"]=json!(weights);
            result["axes"]=json!(axis.into_iter().map(|a|json!({"direction":a.direction,"shrink":a.shrink})).collect::<Vec<_>>());
            result["support"]=json!(selected);result["heldRecallFrontier"]=json!(frontier);
            result["reviewedSourceGroups"]=json!(all_review_groups);
            result["selectedLaw"]=json!(law);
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

#[cfg(test)]
mod tests{
    use super::*;
    fn fit_spectral(limit:u64)->Result<Vec<Axis>>{
        let train=vec![vec![vec![0.4,0.4,0.5],vec![-0.4,-0.4,0.5]],
            vec![vec![0.4,0.4,-0.5],vec![-0.4,-0.4,-0.5]]];
        let centers=vec![vec![0.,0.,0.5],vec![0.,0.,-0.5]];
        let mut b=Budget::new(limit,10_000);
        spectral_axes(&train,&centers,&[0.;3],0.001,0.8,&mut b,&AtomicBool::new(false))
    }
    #[test]fn shared_covariance_axis_preserves_identity_direction(){
        let axes=fit_spectral(1<<20).unwrap();assert_eq!(axes.len(),1);
        let a=&axes[0];assert!((a.direction[0].abs()-0.5f64.sqrt()).abs()<1e-10);
        assert!((a.direction[0]-a.direction[1]).abs()<1e-10);assert!(a.direction[2].abs()<1e-10);
        assert!(a.shrink>0.);
    }
    #[test]fn spectral_respects_actual_resource_grant(){
        assert!(fit_spectral(32).err().unwrap().to_string().starts_with("E_BUDGET"));
    }
    #[test]fn challenger_replays_identical_held_roster_and_preserves_incumbent_without_grant(){
        let ids=(1..100).map(|i|format!("CH{i}")).collect::<Vec<_>>();
        let mut rows=Vec::new();
        for (partition,held) in [false,true].into_iter().enumerate(){
            for (i,id) in ids.iter().filter(|id|held_identity(id)==held).take(4).enumerate(){
                for (j,amplitude) in [-0.7,0.2,0.8].into_iter().enumerate(){
                    let angle=(i*2+partition)as f64*0.7;
                    let mut v=vec![amplitude,amplitude,angle.cos(),angle.sin()];assert!(normalize(&mut v));
                    rows.push((id.clone(),format!("{partition}-{i}-{j}"),v));
                }
            }
        }
        let samples=rows.iter().map(|(id,source,embedding)|Sample{identity:id,source,embedding}).collect::<Vec<_>>();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1_000_000);
        let full=fit(&samples,&mut b,&c).unwrap();
        assert_eq!(full["heldQuerySources"],8);assert_eq!(full["heldQueryIdentities"],4);
        assert_eq!(full["spectralAssessment"],"evaluated");
        if full["spectralAccepted"]==true{
            assert_eq!(full["spectralRegressions"],0);assert!(full["spectralImprovements"].as_u64().unwrap()>0);
        }
        let mut fallback=None;
        // Locate a genuine optional-work refusal after the ordinary path
        // has completed; unchanged authority and identical held roster.
        for grant in (b.work/3..b.work.saturating_mul(2)).step_by(32){
            let mut short=Budget::new(1<<20,grant);
            if let Ok(value)=fit(&samples,&mut short,&c){
                if value["spectralAssessment"]=="resource-pending"&&value["heldQuerySources"]==8{
                    fallback=Some(value);break;
                }
            }
        }
        let fallback=fallback.expect("optional challenger should defer on its own work grant");
        assert_eq!(fallback["spectralAccepted"],false);
        assert_eq!(fallback["canonicalWrite"],false);
        assert_eq!(fallback["confidenceCalibrated"],false);
        assert_eq!(fallback["heldQueryIdentities"],4);
    }

}
