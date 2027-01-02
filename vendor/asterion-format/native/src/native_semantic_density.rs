//! Research-only source-balanced multi-instance density contrast. The
//! publisher's topic labels are weak publication witnesses, not regional
//! truth or negatives. Parameters are fitted before any held rows are read.
//! Nothing here is an active recognition mode or a canonical observation.
use super::*;

struct Group<'a>{positive:bool,rows:Vec<&'a [f64]>,artist:Option<&'a str>,id:&'a str}
fn groups<'a>(bags:&[&'a SemanticBag],concept:&str,scope:AssociationScope,b:&mut Budget,c:&AtomicBool)->Result<Vec<Group<'a>>>{
    let mut groups=BTreeMap::<&str,Group>::new();
    for &bag in bags{
        if bag.topics.is_empty(){continue}
        let Some(rows)=scope.rows(bag)else{continue};
        if !groups.contains_key(bag.group()){b.reserve(192)?;}
        let group=groups.entry(bag.group()).or_insert_with(||Group{positive:false,rows:Vec::new(),artist:bag.artist.as_deref(),id:bag.group()});
        if group.artist!=bag.artist.as_deref(){group.artist=None}
        let positive=bag.positive(concept);
        if positive&&!group.positive{group.positive=true;group.rows.clear()}
        if positive!=group.positive{continue}
        let iter:Box<dyn Iterator<Item=&[f64]>>=if scope==AssociationScope::Image{Box::new(rows.whole.iter().map(|r|r.as_slice()))}
            else{Box::new(rows.local.iter().map(|(_,r)|r.as_slice()))};
        for row in iter{b.reserve(16)?;b.charge(1,c)?;group.rows.push(row)}
    }
    Ok(groups.into_values().filter(|g|!g.rows.is_empty()).collect())
}
fn calibration(group:&Group)->bool{
    let mut hash=Sha256::new();hash.update(b"e08-density-study-calibration/1:");hash.update(group.artist.unwrap_or(group.id).as_bytes());
    let digest=hash.finalize();u32::from_be_bytes([digest[0],digest[1],digest[2],digest[3]])%5==0
}
#[derive(Clone)]
struct Component{weight:f64,mean:Vec<f64>,variance:Vec<f64>}
struct Mixture{components:Vec<Component>}
fn log_density(row:&[f64],component:&Component)->f64{
    component.weight.ln()-0.5*row.iter().zip(component.mean.iter().zip(&component.variance)).map(|(x,(mu,var))|{
        let error=x-mu;var.ln()+error*error/var
    }).sum::<f64>()
}
fn logsum(scores:&[f64])->f64{
    let top=scores.iter().copied().fold(f64::NEG_INFINITY,f64::max);
    top+scores.iter().map(|x|(x-top).exp()).sum::<f64>().ln()
}
impl Mixture{
    fn score(&self,row:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
        b.charge((row.len()as u64).checked_mul(self.components.len()as u64).ok_or("E_LIMIT: density comparison")?,c)?;
        let scores=self.components.iter().map(|v|log_density(row,v)).collect::<Vec<_>>();Ok(logsum(&scores))
    }
    fn wire(&self)->Value{json!(self.components.iter().map(|p|json!({"weight":p.weight,"mean":p.mean,"variance":p.variance})).collect::<Vec<_>>())}
}
/// Fit diagonal mixtures by weighted EM. Every artist/publication custody
/// unit has equal total mass within a polarity; no large bag can multiply
/// weak evidence. Mixture order is chosen by fit-only effective-sample BIC.
fn fit(group:&[&Group],d:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Mixture>>{
    if group.len()<2||d==0{return Ok(None)}
    let mut counts=BTreeMap::new();for g in group{*counts.entry(g.artist.unwrap_or(g.id)).or_insert(0usize)+=1}
    let effective=counts.len()as f64;if effective<2.{return Ok(None)}
    let row_count=group.iter().try_fold(0u64,|sum,g|sum.checked_add(g.rows.len()as u64)).ok_or("E_LIMIT: density study rows")?;
    b.reserve(row_count.checked_mul(32).and_then(|n|n.checked_add((d as u64).checked_mul(64)?)).ok_or("E_LIMIT: density study memory")?)?;
    let data=group.iter().flat_map(|g|{
        let weight=1./counts[g.artist.unwrap_or(g.id)]as f64/g.rows.len()as f64;
        g.rows.iter().map(move|&r|(r,weight))
    }).collect::<Vec<_>>();
    if data.iter().any(|(r,_)|r.len()!=d||r.iter().any(|v|!v.is_finite())){return Err("E_NUMERIC: density study feature shape".into())}
    let mut mean=vec![0.;d];let mut variance=vec![0.;d];
    for &(r,w) in &data{b.charge(d as u64,c)?;for (a,x)in mean.iter_mut().zip(r){*a+=w*x/effective}}
    for &(r,w) in &data{b.charge(d as u64,c)?;for j in 0..d{variance[j]+=w*(r[j]-mean[j]).powi(2)/effective}}
    // Scale floor is learned from the observed overall dispersion, with
    // numerical epsilon only for genuinely constant directions.
    let shared=variance.iter().sum::<f64>()/d as f64;
    let floor=variance.iter().map(|x|(x*0.02).max(shared*0.002).max(1e-10)).collect::<Vec<_>>();
    for j in 0..d{variance[j]=variance[j].max(floor[j])}
    let mut order=1usize;let maximum=(effective.sqrt().floor()as usize).max(1);
    let mut best:Option<(f64,Mixture)>=None;let mut retained=0u64;
    while order<=maximum{
        // Optional study may never consume the remainder of an ordinary fit.
        let arithmetic=(data.len()as u64).saturating_mul(d as u64).saturating_mul(order as u64).saturating_mul(64*4+8);
        let scratch=(d as u64).saturating_mul(order as u64).saturating_mul(96).saturating_add(order as u64*128);
        if arithmetic>b.max_work.saturating_sub(b.work)/3||scratch>b.max_bytes.saturating_sub(b.live_bytes){break}
        let candidate=b.with_live_scope(|b|->Result<Option<(f64,Mixture)>>{
            b.reserve(scratch)?;
            let mut components=vec![Component{weight:1./order as f64,mean:mean.clone(),variance:variance.clone()}];
            // Farthest distinct actual fit observation, deterministic and
            // independent of source labels beyond the fit partition.
            while components.len()<order{
                let mut selected=None;let mut distance=-1.;
                for &(row,_) in &data{
                    b.charge(d as u64*components.len()as u64,c)?;
                    let next=components.iter().map(|p|row.iter().zip(&p.mean).map(|(a,z)|(a-z).powi(2)).sum::<f64>()).fold(f64::INFINITY,f64::min);
                    if next>distance{distance=next;selected=Some(row)}
                }
                let Some(row)=selected.filter(|_|distance>1e-12)else{return Ok(None)};
                components.push(Component{weight:1./order as f64,mean:row.to_vec(),variance:variance.clone()});
            }
            let mut previous=f64::NEG_INFINITY;
            let mut likelihood=previous;
            for _ in 0..64{
                let mut mass=vec![0.;order];let mut first=vec![vec![0.;d];order];let mut second=vec![vec![0.;d];order];likelihood=0.;
                for &(row,weight) in &data{
                    b.charge(d as u64*order as u64*3,c)?;
                    let score=components.iter().map(|v|log_density(row,v)).collect::<Vec<_>>();let total=logsum(&score);
                    if !total.is_finite(){return Ok(None)}
                    likelihood+=weight*total;
                    for i in 0..order{
                        let w=weight*(score[i]-total).exp();mass[i]+=w;
                        for j in 0..d{first[i][j]+=w*row[j];second[i][j]+=w*row[j]*row[j]}
                    }
                }
                if mass.iter().any(|m|*m<=1e-9){return Ok(None)}
                if (likelihood-previous).abs()<=1e-7*effective{break}
                previous=likelihood;
                for i in 0..order{
                    components[i].weight=mass[i]/effective;
                    for j in 0..d{let mu=first[i][j]/mass[i];components[i].mean[j]=mu;components[i].variance[j]=(second[i][j]/mass[i]-mu*mu).max(floor[j]);}
                }
            }
            // Score the final parameters, not the pre-update iteration.
            let model=Mixture{components};likelihood=0.;
            for &(row,w) in &data{likelihood+=w*model.score(row,b,c)?;}
            let parameters=order as f64*(2.*d as f64+1.)-1.;let bic=-2.*likelihood+parameters*effective.ln();
            Ok(bic.is_finite().then_some((bic,model)))
        })?;
        if let Some((score,model))=candidate{
            if best.as_ref().map_or(true,|(old,_)|score<*old){
                let size=(d as u64).checked_mul(model.components.len()as u64).and_then(|v|v.checked_mul(16)).and_then(|v|v.checked_add(model.components.len()as u64*128)).ok_or("E_LIMIT: retained density mixture")?;
                b.reserve(size)?;best=Some((score,model));b.release(retained);retained=size;
            }
        }
        order=match order.checked_mul(2){Some(v)=>v,None=>break};
    }
    Ok(best.map(|(_,v)|v))
}
fn group_score(g:&Group,p:&Mixture,u:&Mixture,support_floor:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut best=f64::NEG_INFINITY;
    for row in &g.rows{let positive=p.score(row,b,c)?;
        // A ratio of two tiny out-of-support densities is not a match.
        if positive>=support_floor{best=best.max(positive-u.score(row,b,c)?);}}
    Ok(best)
}
/// Sequestered held evaluation of a candidate fixed solely from study
/// groups. Receipts deliberately stay outside the normal model roster.
/// No claim that target-unlabelled is negative, or that a bag's most likely
/// aperture corresponds to the concept/subject, is made.
pub(super) fn study(concept:&str,fit_bags:&[&SemanticBag],held_bags:&[&SemanticBag],allow_image:bool,
    study_pins:&[Value],held_pins:&[Value],incumbent:&BTreeMap<String,GroupScore>,held_consulted:&mut bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let scope=if allow_image{AssociationScope::Image}else{AssociationScope::Local};
    let study=groups(fit_bags,concept,scope,b,c)?;
    let fit_positive=study.iter().filter(|g|g.positive&&!calibration(g)).collect::<Vec<_>>();
    let fit_other=study.iter().filter(|g|!g.positive&&!calibration(g)).collect::<Vec<_>>();
    let cal=study.iter().filter(|g|calibration(g)).collect::<Vec<_>>();
    if fit_positive.len()<2||fit_other.len()<2||cal.iter().filter(|g|g.positive).count()<2||cal.iter().filter(|g|!g.positive).count()<2{return Ok(None)}
    let d=fit_positive[0].rows[0].len();
    let Some(p)=fit(&fit_positive,d,b,c)?else{return Ok(None)};
    let Some(u)=fit(&fit_other,d,b,c)?else{return Ok(None)};
    let mut positive_support=Vec::new();
    for g in cal.iter().filter(|g|g.positive){
        let mut support=f64::NEG_INFINITY;for row in &g.rows{support=support.max(p.score(row,b,c)?)}
        positive_support.push(support);
    }
    positive_support.sort_by(f64::total_cmp);
    let support_floor=positive_support[positive_support.len()/10];
    let mut threshold=0.0f64;let mut calibration_positive=Vec::new();
    for g in &cal{let score=group_score(g,&p,&u,support_floor,b,c)?;if g.positive{calibration_positive.push(score)}else{threshold=threshold.max(score)}}
    // Exact study-only comparator with abstention. A tiny numerical margin
    // avoids a score tie becoming a false positive; no held cutoff tuning.
    threshold+=threshold.abs().max(1.)*1e-12;
    if !threshold.is_finite()||!calibration_positive.iter().any(|v|*v>=threshold){return Ok(None)}
    let held=groups(held_bags,concept,scope,b,c)?;
    let(mut pos,mut pos_hits,mut other,mut other_hits,mut inc_pos,mut inc_other,mut gain_pos,mut gain_other)=(0u64,0u64,0u64,0u64,0u64,0u64,0u64,0u64);
    *held_consulted=true;
    for g in &held{
        let hit=u64::from(group_score(g,&p,&u,support_floor,b,c)?>=threshold);
        let old=u64::from(incumbent.get(g.id).is_some_and(|v|v.2>=0.5));
        if g.positive{pos+=1;pos_hits+=hit;inc_pos+=old;gain_pos+=hit*(1-old)}
        else{other+=1;other_hits+=hit;inc_other+=old;gain_other+=hit*(1-old)}
    }
    let raw=json!({"schema":"asterion.e08-probabilistic-semantic-study/1","concept":concept,"observationScope":scope.wire(),
        "dimension":d,"recordedPositiveMixture":p.wire(),"targetUnlabelledMixture":u.wire(),"studyOnlyCutoff":threshold,"studyOnlyPositiveSupportFloor":support_floor,
        "fitPositiveGroups":fit_positive.len(),"fitTargetUnlabelledGroups":fit_other.len(),"calibrationGroups":cal.len(),
        "calibrationPositiveMatches":calibration_positive.iter().filter(|v|**v>=threshold).count(),
        "held":{"positiveGroups":pos,"positiveMatches":pos_hits,"unlabeledGroups":other,"unlabeledMatches":other_hits},
        "ordinaryProposalHeld":{"positiveMatches":inc_pos,"unlabeledMatches":inc_other},
        "extensionHeld":{"newPositiveMatches":gain_pos,"newUnlabeledMatches":gain_other,"positiveMatches":inc_pos+gain_pos,"unlabeledMatches":inc_other+gain_other},
        "studySources":study_pins,"heldSources":held_pins,"heldUsedByFit":false,"candidateOnly":true,"admitted":false,
        "semanticAccuracyEstablished":false,"localizedRegionGroundTruth":false,"absenceIsUnknown":true,"canonicalWrite":false});
    Ok(Some(raw))
}
