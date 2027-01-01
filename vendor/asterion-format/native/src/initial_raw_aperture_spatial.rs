//! Learn local contrast directly from the actual acquired raw visual field
//! and explicitly reviewed source-support incidences. The complement of a
//! review is unknown, never a negative class. This is a separate tentative
//! spatial retrieval model, not an accepted subject mask, identity
//! calibration, segmentation model or canonical writer.
use super::*;

const SCHEMA:&str="asterion.e08-reviewed-spatial-contrast/1";

pub(super) struct Review{
    pub term:String,
    pub positive:bool,
    pub counts:std::sync::Arc<[u64]>,
}
pub(super) struct Original{
    pub sha:String,
    pub group:String,
    pub held:bool,
    pub field:Tensor,
    pub reviews:Vec<Review>,
}
impl Original{
    pub(super) fn resident(&self)->Result<u64>{
        let mut bytes=(self.field.values.len()as u64).checked_mul(4).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: streamed original field")?;
        let mut unique=BTreeSet::<*const u64>::new();
        for r in &self.reviews{
            bytes=bytes.checked_add(128+r.term.len()as u64).ok_or("E_LIMIT: streamed review")?;
            if unique.insert(r.counts.as_ptr()){bytes=bytes.checked_add((r.counts.len()as u64).checked_mul(8).ok_or("E_LIMIT: streamed support")?).ok_or("E_LIMIT: streamed support")?;}
        }
        Ok(bytes)
    }
}
#[derive(Default)]
struct Direction{
    sum:Vec<f64>,
    count:u64,
}
impl Direction{
    fn add(&mut self,row:&[f64],count:u64)->Result<()>{
        if count==0{return Ok(());}
        if self.sum.is_empty(){self.sum=vec![0.;row.len()];}
        if self.sum.len()!=row.len(){return Err("E_SHAPE: spatial direction dimensions".into());}
        for (sum,v) in self.sum.iter_mut().zip(row){*sum+=v*count as f64;}
        self.count=self.count.checked_add(count).ok_or("E_LIMIT: spatial reviewed pixel incidence")?;
        Ok(())
    }
    fn mean(&self)->Option<Vec<f64>>{
        if self.count==0{return None;}
        let mut v=self.sum.iter().map(|x|x/self.count as f64).collect::<Vec<_>>();
        let norm=v.iter().map(|x|x*x).sum::<f64>().sqrt();
        if !norm.is_finite()||norm<=0.{return None;}
        for x in &mut v{*x/=norm;}Some(v)
    }
}
#[derive(Default)]
struct Term{
    directions:BTreeMap<(String,bool),Direction>,
    sources:BTreeMap<String,String>,
}
#[derive(Default)]
struct Score{
    known:u64,
    local:u64,
    whole:u64,
    predicted_positive:u64,
    predicted_negative:u64,
    abstained:u64,
}
impl Score{
    fn add(&mut self,count:u64,prediction:Option<bool>,whole:Option<bool>,truth:bool)->Result<()>{
        self.known=self.known.checked_add(count).ok_or("E_LIMIT: held observed pixels")?;
        if prediction==Some(truth){self.local=self.local.checked_add(count).ok_or("E_LIMIT: held local agreement")?;}
        if whole==Some(truth){self.whole=self.whole.checked_add(count).ok_or("E_LIMIT: held whole agreement")?;}
        let count_for=match prediction{Some(true)=>&mut self.predicted_positive,Some(false)=>&mut self.predicted_negative,None=>&mut self.abstained};
        *count_for=count_for.checked_add(count).ok_or("E_LIMIT: held local decision incidence")?;
        Ok(())
    }
}
struct Cells{
    width:usize,height:usize,channels:usize,
    // Empty row => no usable feature; do not treat it as negative evidence.
    cells:Vec<Vec<f64>>,
    whole:Option<Vec<f64>>,
    resident:u64,
}
fn cells(field:&Tensor,b:&mut Budget<'_>)->Result<Cells>{
    let [1,c,h,w]=field.shape.as_slice() else{return Err("E_SHAPE: acquired spatial field".into());};
    let n=h.checked_mul(*w).filter(|v|*v>0).ok_or("E_LIMIT: acquired spatial grid")?;
    if *c==0||field.values.len()!=n.checked_mul(*c).ok_or("E_LIMIT: acquired field size")?{return Err("E_SHAPE: acquired spatial field values".into());}
    let bytes=(n as u64).checked_mul((*c as u64).checked_mul(8).and_then(|v|v.checked_add(64)).ok_or("E_LIMIT: spatial cells")?).ok_or("E_LIMIT: spatial cells")?;
    if bytes>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: acquired local feature cells".into());}
    b.charge((n as u64).checked_mul(*c as u64).and_then(|v|v.checked_mul(6)).ok_or("E_LIMIT: spatial cell work")?,0)?;
    let mut out=Vec::with_capacity(n);let mut whole=Direction::default();
    for i in 0..n{
        b.check()?;
        let mut x=Vec::with_capacity(*c);let mut norm=0.;
        for k in 0..*c{let v=f64::from(field.values[k*n+i]);if !v.is_finite(){return Err("E_NUMERIC: acquired spatial field".into());}norm+=v*v;x.push(v);}
        if norm<=0.{out.push(Vec::new());continue;}
        let norm=norm.sqrt();for v in &mut x{*v/=norm;}whole.add(&x,1)?;out.push(x);
    }
    Ok(Cells{width:*w,height:*h,channels:*c,cells:out,whole:whole.mean(),resident:bytes})
}
fn decision(cell:&[f64],positive:&[f64],negative:&[f64])->Option<f64>{
    if cell.is_empty()||cell.len()!=positive.len()||cell.len()!=negative.len(){return None;}
    let margin=cell.iter().zip(positive.iter().zip(negative)).map(|(x,(p,n))|x*(p-n)).sum::<f64>();
    if margin.is_finite(){Some(margin)}else{None}
}
fn sign(v:Option<f64>)->Option<bool>{
    v.and_then(|v|if v>0.{Some(true)}else if v<0.{Some(false)}else{None})
}
/// Fit one representative per actual reviewed group and polarity so dense
/// masks, related copies or extensive annotation of one source do not
/// dominate separate independent work groups. No held label is passed here.
#[derive(Default)]
struct FitBank{
    terms:BTreeMap<String,Term>,
    groups:BTreeSet<String>,
    retained:u64,
}
impl FitBank{
    fn add(&mut self,original:&Original,b:&mut Budget<'_>)->Result<()>{
        if original.held{return Err("E_EVIDENCE: held source cannot enter spatial fit".into())}
        if self.groups.insert(original.group.clone()){
            self.retained=self.retained.checked_add(128+original.group.len()as u64).ok_or("E_LIMIT: fit group roster")?;
        }
        let c=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(self.retained),|b|cells(&original.field,b))?;
        for review in &original.reviews{
            if review.counts.len()!=c.cells.len(){return Err("E_SHAPE: actual reviewed spatial support".into());}
            if !self.terms.contains_key(&review.term){
                self.retained=self.retained.checked_add(192+review.term.len()as u64).ok_or("E_LIMIT: local term roster")?;
            }
            let term=self.terms.entry(review.term.clone()).or_default();
            if term.sources.insert(original.sha.clone(),original.group.clone()).is_none(){
                self.retained=self.retained.checked_add(256+review.term.len()as u64).ok_or("E_LIMIT: local source roster")?;
            }
            let key=(original.group.clone(),review.positive);
            if !term.directions.contains_key(&key){self.retained=self.retained.checked_add(c.channels as u64*8+384).ok_or("E_LIMIT: local group model")?;}
            if self.retained>b.limits.memory_bytes.saturating_sub(c.resident){return Err("E_RESOURCE_EXHAUSTED: local reviewed group model".into());}
            let direction=term.directions.entry(key).or_default();
            for (row,count) in c.cells.iter().zip(review.counts.iter()){
                if *count==0||row.is_empty(){continue;}
                b.charge(c.channels as u64,0)?;direction.add(row,*count)?;
            }
        }
        Ok(())
    }
    fn freeze(self,b:&mut Budget<'_>)->Result<Frozen>{
        let mut out=Frozen{groups:self.groups,models:BTreeMap::new(),sources:BTreeMap::new(),measured:BTreeMap::new(),retained:0};
        out.retained=out.groups.iter().try_fold(0u64,|acc,g|acc.checked_add(128+g.len()as u64).ok_or("E_LIMIT: frozen group roster"))?;
        let mut fit_remaining=self.retained.saturating_sub(out.retained);
        // Consume one term at a time; retained fit group sums and frozen
        // vectors are both budgeted. No original field survives this phase.
        for (term,bank) in self.terms{
            b.charge(1,0)?;
            let available=b.limits.memory_bytes.saturating_sub(fit_remaining).saturating_sub(out.retained);
            let mode=b.with_memory_cap(available,|b|prototypes(&bank,b))?;
            let old=bank.directions.values().try_fold(192+term.len()as u64,|acc,d|{
                acc.checked_add((d.sum.len()as u64).checked_mul(8)?.checked_add(384)?)
            }).and_then(|n|n.checked_add((bank.sources.len()as u64).checked_mul(256+term.len()as u64)?)).ok_or("E_LIMIT: consumed local fit term")?;
            // Exactly this term's retained buffers are now replaced or
            // dropped; unused conservative reservation is not refunded.
            fit_remaining=fit_remaining.checked_sub(old).ok_or("E_INTEGRITY: local fit resident accounting")?;
            if let Some(model)=mode{
                let modes=if let Some((a,z))=&model.modes{
                    a.iter().chain(z).try_fold(0u64,|acc,v|acc.checked_add((v.len()as u64).checked_mul(8)?.checked_add(64)?)).ok_or("E_LIMIT: frozen mode vectors")?
                }else{0};
                let vectors=model.centroid.as_ref().map_or(0,|(a,z)|(a.len()+z.len())as u64*8)
                    .checked_add(modes).ok_or("E_LIMIT: frozen modes")?;
                let roster=bank.sources.iter().try_fold(0u64,|acc,(sha,g)|acc.checked_add(128+(sha.len()+g.len())as u64).ok_or("E_LIMIT: frozen source roster"))?;
                let added=vectors.checked_add(roster).and_then(|n|n.checked_add(1024+term.len()as u64*2)).ok_or("E_LIMIT: frozen local model")?;
                out.retained=out.retained.checked_add(added).ok_or("E_LIMIT: frozen local model")?;
                if out.retained>b.limits.memory_bytes.saturating_sub(fit_remaining){return Err("E_RESOURCE_EXHAUSTED: frozen local model".into())}
                out.models.insert(term.clone(),model);out.sources.insert(term,bank.sources);
            }
        }
        Ok(out)
    }
}
struct Contrast{
    centroid:Option<(Vec<f64>,Vec<f64>)>,
    modes:Option<(Vec<Vec<f64>>,Vec<Vec<f64>>)>,
    fit_comparison:Value,
}
fn cosine(x:&[f64],y:&[f64])->Option<f64>{
    if x.is_empty()||x.len()!=y.len(){return None;}
    let v=x.iter().zip(y).map(|(a,b)|a*b).sum::<f64>();v.is_finite().then_some(v)
}
fn mode_score(x:&[f64],positive:&[Vec<f64>],negative:&[Vec<f64>])->Option<f64>{
    let p=positive.iter().filter_map(|v|cosine(x,v)).reduce(f64::max)?;
    let n=negative.iter().filter_map(|v|cosine(x,v)).reduce(f64::max)?;
    Some(p-n)
}
impl Contrast{
    fn margin(&self,row:&[f64])->Option<f64>{
        if let Some((p,n))=&self.modes{return mode_score(row,p,n);}
        self.centroid.as_ref().and_then(|(p,n)|decision(row,p,n))
    }
    fn work(&self,channels:usize)->Result<u64>{
        let comparisons=self.modes.as_ref().map_or(2,|(p,n)|p.len()+n.len());
        (comparisons as u64).checked_mul(channels as u64).and_then(|v|v.checked_add(1)).ok_or_else(||"E_LIMIT: local contrast work".into())
    }
}
/// Variant retrieval keeps one acquired direction per independent source
/// group, not synthetic transformations or a fixed number of prototypes.
/// Decide between a single centroid and a nearest-group representation
/// using only leave-one-fit-group-out comparisons. The later held labels
/// never choose a model, and a cancelled global centroid does not destroy
/// independently supported opposite appearance modes.
fn prototypes(term:&Term,b:&mut Budget<'_>)->Result<Option<Contrast>>{
    let temporary=term.directions.iter().try_fold(0u64,|acc,((group,_),direction)|{
        acc.checked_add((direction.sum.len()as u64).checked_mul(16)?.checked_add(group.len()as u64+256)?)
    }).ok_or("E_LIMIT: exact local mode comparison")?;
    if temporary>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact local mode comparison".into())}
    let mut p=Direction::default();let mut n=Direction::default();
    let mut groups=BTreeSet::new();let mut bank=Vec::new();
    for ((group,positive),d) in &term.directions{
        if let Some(v)=d.mean(){groups.insert(group);if *positive{p.add(&v,1)?;}else{n.add(&v,1)?;}
            bank.push((group,*positive,v));}
    }
    if groups.len()<2||bank.is_empty(){return Ok(None);}
    let centroid=p.mean().zip(n.mean());
    let channel=bank[0].2.len()as u64;
    let nrows=bank.len()as u64;
    let work=nrows.checked_mul(nrows).and_then(|v|v.checked_mul(channel.checked_mul(8)?.checked_add(8)?));
    let bytes=nrows.checked_mul(channel.checked_mul(8).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: independent modes")?).ok_or("E_LIMIT: independent modes")?;
    // This is an optional representation comparison. If real residual
    // device resources cannot compare all genuine groups, preserve the
    // centroid instead of learning from a silently truncated mode bank.
    if work.is_none_or(|v|v>b.limits.work.saturating_sub(b.work))||bytes>b.limits.memory_bytes{
        return Ok(centroid.map(|centroid|Contrast{centroid:Some(centroid),modes:None,
            fit_comparison:json!({"state":"resource-deferred","heldLabelsUsed":false,"selected":"centroid"})}));
    }
    b.charge(work.unwrap(),0)?;
    let mut counts=[0u64;2];let mut ordinary=[0u64;2];let mut varied=[0u64;2];
    for (group,truth,x) in &bank{
        b.check()?;
        let mut p=Direction::default();let mut n=Direction::default();
        let mut positive=None::<f64>;let mut negative=None::<f64>;
        for (other,label,y) in &bank{
            // All polarities from the same original work group are held
            // together, including multiple reviewed subjects.
            if other==group{continue;}
            if *label{
                p.add(y,1)?;if let Some(v)=cosine(x,y){positive=Some(positive.map_or(v,|z|z.max(v)));}
            }else{
                n.add(y,1)?;if let Some(v)=cosine(x,y){negative=Some(negative.map_or(v,|z|z.max(v)));}
            }
        }
        let Some((positive,negative))=positive.zip(negative) else{continue;};
        let at=usize::from(*truth);counts[at]+=1;
        if sign(p.mean().zip(n.mean()).and_then(|(p,n)|decision(x,&p,&n)))==Some(*truth){ordinary[at]+=1;}
        if sign(Some(positive-negative))==Some(*truth){varied[at]+=1;}
    }
    let use_modes=counts.iter().all(|n|*n>0)&&(0..2).all(|i|varied[i]>=ordinary[i])&&(0..2).any(|i|varied[i]>ordinary[i]);
    let modes=if use_modes{
        let mut p=Vec::new();let mut n=Vec::new();
        for (_,truth,x) in bank{if truth{p.push(x);}else{n.push(x);}}
        if p.is_empty()||n.is_empty(){None}else{Some((p,n))}
    }else{None};
    if centroid.is_none()&&modes.is_none(){return Ok(None);}
    Ok(Some(Contrast{centroid,modes,fit_comparison:json!({"state":"fit-only-leave-one-group-out",
        "polarityOrder":[false,true],"observedGroups":counts,"centroidAgreement":ordinary,"groupModeAgreement":varied,
        "heldLabelsUsed":false,"selected":if use_modes{"independent-group-modes"}else{"centroid"}})}))
}
/// Explicit held labels are tested against the frozen local model and the
/// very same model's whole-image control. Agreement is measured only on
/// observed reviewed support, group-balanced and polarity-balanced. Encoder
/// pretraining exposure remains recorded by the caller, so this is not
/// end-to-end identity calibration even when local retrieval improves.
struct Frozen{
    groups:BTreeSet<String>,
    models:BTreeMap<String,Contrast>,
    sources:BTreeMap<String,BTreeMap<String,String>>,
    measured:BTreeMap<(String,String,bool),Score>,
    retained:u64,
}
impl Frozen{
    fn evaluate(&mut self,original:&Original,b:&mut Budget<'_>)->Result<()>{
        if !original.held||self.groups.contains(&original.group){return Err("E_EVIDENCE: spatial held groups overlap fit".into())}
        let c=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(self.retained),|b|cells(&original.field,b))?;
        for review in &original.reviews{
            let Some(model)=self.models.get(&review.term) else{continue;};
            if review.counts.len()!=c.cells.len(){return Err("E_SHAPE: held reviewed spatial support".into());}
            if self.sources.get_mut(&review.term).ok_or("E_INTEGRITY: fitted term sources")?.insert(original.sha.clone(),original.group.clone()).is_none(){
                self.retained=self.retained.checked_add(256).ok_or("E_LIMIT: observed local source roster")?;
            }
            let whole=sign(c.whole.as_ref().and_then(|x|model.margin(x)));
            let work=model.work(c.channels)?;
            let key=(review.term.clone(),original.group.clone(),review.positive);
            if !self.measured.contains_key(&key){
                self.retained=self.retained.checked_add(192+review.term.len()as u64+original.group.len()as u64).ok_or("E_LIMIT: spatial group scores")?;
            }
            if self.retained>b.limits.memory_bytes.saturating_sub(c.resident){return Err("E_RESOURCE_EXHAUSTED: exact spatial group scores".into())}
            let value=self.measured.entry(key).or_default();
            for (row,count) in c.cells.iter().zip(review.counts.iter()){
                if *count==0{continue;}
                b.charge(work,0)?;
                value.add(*count,sign(model.margin(row)),whole,review.positive)?;
            }
        }
        Ok(())
    }
    fn finish(self,edition:&str,b:&mut Budget<'_>)->Result<Value>{
    let Frozen{models,mut sources,measured,retained,..}=self;
    let mut free=b.limits.memory_bytes.saturating_sub(retained);
    let mut result=Vec::new();
    for (term,model) in models{
        let mut summary=Vec::new();let mut group_scores=Vec::new();
        let mut known_positive=0u64;let mut known_negative=0u64;
        let(mut true_positive,mut false_positive,mut abstained)=(0u64,0u64,0u64);
        for polarity in [true,false]{
            let (mut local,mut whole,mut groups,mut known)=(0.,0.,0u64,0u64);
            let(mut positive_incidence,mut negative_incidence,mut abstained_incidence)=(0u64,0u64,0u64);
            let(mut macro_positive_rate,mut macro_abstain_rate)=(0.,0.);
            for ((measured_term,_,truth),score) in measured.range((term.clone(),String::new(),false)..){
                if measured_term!=&term{break;}
                b.charge(1,0)?;
                if *truth!=polarity||score.known==0{continue;}
                local+=score.local as f64/score.known as f64;whole+=score.whole as f64/score.known as f64;groups+=1;
                known=known.checked_add(score.known).ok_or("E_LIMIT: held local known support")?;
                positive_incidence=positive_incidence.checked_add(score.predicted_positive).ok_or("E_LIMIT: held positive decisions")?;
                negative_incidence=negative_incidence.checked_add(score.predicted_negative).ok_or("E_LIMIT: held negative decisions")?;
                abstained_incidence=abstained_incidence.checked_add(score.abstained).ok_or("E_LIMIT: held abstained decisions")?;
                macro_positive_rate+=score.predicted_positive as f64/score.known as f64;
                macro_abstain_rate+=score.abstained as f64/score.known as f64;
            }
            if groups>0{local/=groups as f64;whole/=groups as f64;macro_positive_rate/=groups as f64;macro_abstain_rate/=groups as f64;group_scores.push((local,whole));}
            if polarity{known_positive=known;true_positive=positive_incidence}else{known_negative=known;false_positive=positive_incidence}
            abstained=abstained.checked_add(abstained_incidence).ok_or("E_LIMIT: total held abstentions")?;
            summary.push(json!({"positive":polarity,"groups":groups,"observedPixels":known,
                "localAgreement":if groups>0{Some(local)}else{None},"wholeAgreement":if groups>0{Some(whole)}else{None},
                "predictedPositiveObservedPixels":positive_incidence,"predictedNegativeObservedPixels":negative_incidence,
                "abstainedObservedPixels":abstained_incidence,"macroPositiveDecisionRate":if groups>0{Some(macro_positive_rate)}else{None},
                "macroAbstentionRate":if groups>0{Some(macro_abstain_rate)}else{None}}));
        }
        let divide=|p:u64,n:u64|(n>0).then(||p as f64/n as f64);
        let predicted_positive=true_positive.checked_add(false_positive).ok_or("E_LIMIT: known positive decisions")?;
        let known=known_positive.checked_add(known_negative).ok_or("E_LIMIT: all explicitly held support")?;
        let observed_metrics=json!({"knownPositiveSupport":known_positive,"knownNegativeSupport":known_negative,
            "truePositiveObservedSupport":true_positive,"falsePositiveObservedSupport":false_positive,
            "observedSupportPrecision":divide(true_positive,predicted_positive),
            "observedSupportRecall":divide(true_positive,known_positive),
            "observedSupportFalsePositiveRate":divide(false_positive,known_negative),
            "observedSupportAbstentionRate":divide(abstained,known),
            "scope":"explicitly-observed-region-support-only","wholeImageAccuracyEstablished":false,
            "pixelPerfectMaskGroundTruthEstablished":false,"unobservedSupportIsUnknown":true});
        // Both actual polarities must have independent observed support.
        // Optional review guidance has to improve the matched whole-image
        // control without reducing its agreement for either observed class.
        // Ordinary Analyze is not blocked by an unmeasured/negative result.
        let eligible=group_scores.len()==2&&group_scores.iter().all(|(a,z)|a>=z)&&group_scores.iter().any(|(a,z)|a>z);
        // Avoid allocating a large JSON output tree before the resident
        // numerical model and earlier result rows have left enough room.
        let centroid_cells=model.centroid.as_ref().map_or(0,|(a,z)|(a.len()+z.len())as u64);
        let mode_cells=if let Some((a,z))=&model.modes{
            a.iter().chain(z).try_fold(0u64,|acc,v|acc.checked_add(v.len()as u64+1)).ok_or("E_LIMIT: local model output cells")?
        }else{0};
        let roster=sources.get(&term).map_or(0,|v|v.len()as u64);
        let estimate=centroid_cells.checked_add(mode_cells).and_then(|n|n.checked_mul(96)).and_then(|n|n.checked_add(roster.checked_mul(512)?)).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: spatial model output tree")?;
        if estimate>free{return Err("E_RESOURCE_EXHAUSTED: exact spatial model output tree".into())}
        let row=json!({"term":term,"positive":model.centroid.as_ref().map(|(p,_)|p),
            "negative":model.centroid.as_ref().map(|(_,n)|n),
            "positiveModes":model.modes.as_ref().map(|(p,_)|p),"negativeModes":model.modes.as_ref().map(|(_,n)|n),
            "fitOnlyModeComparison":model.fit_comparison,"heldLabels":summary,"heldObservedSupportMetrics":observed_metrics,
            "eligibleForTentativeRegions":eligible,"observedSourceGroups":sources.remove(&term).unwrap_or_default(),
            "calibrated":false,"canonicalWrite":false});
        free=free.checked_sub(value_bytes(&row,free,0)?).ok_or("E_RESOURCE_EXHAUSTED: spatial model result")?;
        result.push(row);
    }
    Ok(json!({"schema":SCHEMA,"edition":edition,"fit":"reviewed-local-cell-directions-by-source-group",
        "control":"same-frozen-local-model-whole-image-direction","terms":result,"heldLabelsConsumedByFit":false,
        "segmentationQualified":false,"calibrated":false,"canonicalWrite":false}))
    }
}
pub(super) fn acquire(originals:&[Original],edition:&str,b:&mut Budget<'_>)->Result<Value>{
    let mut fit=FitBank::default();
    for original in originals.iter().filter(|o|!o.held){fit.add(original,b)?;}
    let mut frozen=fit.freeze(b)?;
    for original in originals.iter().filter(|o|o.held){frozen.evaluate(original,b)?;}
    frozen.finish(edition,b)
}
/// Exact same arithmetic/order as the inline fit. Study pages are reduced
/// to group/polarity vector sums immediately; held pages are opened only
/// after all model selection is frozen. Only one actual local field and its
/// masks is resident at a time; no fixed source/region count or approximation.
pub(super) fn acquire_streamed(descriptors:&[Value],edition:&str,b:&mut Budget<'_>,
    mut load:impl FnMut(&Value,&mut Budget<'_>)->Result<Original>)->Result<Value>{
    let mut fit=FitBank::default();let mut seen=BTreeSet::new();
    if (descriptors.len()as u64).checked_mul(96).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact spatial page roster".into())}
    for row in descriptors{
        if !matches!(row["partition"].as_str(),Some("study"|"held"))||
            !seen.insert(row["source"].as_str().ok_or("E_EVIDENCE: spatial page source")?){
            return Err("E_EVIDENCE: exact unique spatial page partitions".into())
        }
    }
    drop(seen);
    for row in descriptors.iter().filter(|r|r["partition"]=="study"){
        let original=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(fit.retained),|b|load(row,b))?;
        if row["source"]!=original.sha||row["qualificationGroup"]!=original.group{return Err("E_INTEGRITY: streamed study source changed".into())}
        let bytes=original.resident()?;
        b.with_memory_cap(b.limits.memory_bytes.saturating_sub(bytes),|b|fit.add(&original,b))?;
    }
    let mut frozen=fit.freeze(b)?;
    for row in descriptors.iter().filter(|r|r["partition"]=="held"){
        let original=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(frozen.retained),|b|load(row,b))?;
        if row["source"]!=original.sha||row["qualificationGroup"]!=original.group{return Err("E_INTEGRITY: streamed held source changed".into())}
        let bytes=original.resident()?;
        b.with_memory_cap(b.limits.memory_bytes.saturating_sub(bytes),|b|frozen.evaluate(&original,b))?;
    }
    frozen.finish(edition,b)
}
fn rect(cell_rect:[usize;4],extent:[u64;2],gh:usize,gw:usize)->Result<[u64;4]>{
    let [l,t,r,d]=cell_rect;let [h,w]=extent;
    let x=ceil(num(l as u64,w)?,gw as u64);
    let y=ceil(num(t as u64,h)?,gh as u64);
    let right=ceil(num(r as u64,w)?,gw as u64);
    let bottom=ceil(num(d as u64,h)?,gh as u64);
    Ok([x,y,right-x,bottom-y])
}
/// Discrete connected positive-contrast cells are review *hypotheses*;
/// no unobserved background is ever labelled and no cell below contrast
/// becomes a negative observation. Mapping reports exact source cell
/// extents rather than claiming precise subject boundaries.
pub(super) fn suggest(model:&Value,edition:&str,sha:&str,group:&str,field:&Tensor,extent:[u64;2],b:&mut Budget<'_>)->Result<Value>{
    suggest_for_terms(model,edition,sha,group,field,extent,None,b)
}
/// Read-only already acquired local contrasts; ordinary use requires
/// both actual held polarities, positive improvement and no canonical
/// effect. These observations cannot establish a semantic mask or identity.
pub(super) fn held_contrast_qualified(term:&Value)->bool{
    let Some(rows)=term["heldLabels"].as_array().filter(|v|v.len()==2) else{return false};
    let mut polarities=BTreeSet::new();let mut improved=false;
    for row in rows{
        let Some(polarity)=row["positive"].as_bool()else{return false};
        if !polarities.insert(polarity)||row["groups"].as_u64().unwrap_or(0)==0||row["observedPixels"].as_u64().unwrap_or(0)==0{return false;}
        let (Some(local),Some(whole))=(row["localAgreement"].as_f64(),row["wholeAgreement"].as_f64())else{return false};
        if !(0. ..=1.).contains(&local)||!(0. ..=1.).contains(&whole)||local<whole{return false;}
        improved|=local>whole;
    }
    let Some(sources)=term["observedSourceGroups"].as_object()else{return false};
    let mut groups=BTreeSet::new();
    let digest=|s:&str|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'));
    for (sha,group) in sources{
        let Some(group)=group.as_str()else{return false};
        if !digest(sha)||!digest(group)||group>sha.as_str(){return false;}
        groups.insert(group);
    }
    improved&&groups.len()>=2&&term["eligibleForTentativeRegions"]==true&&term["calibrated"]==false&&term["canonicalWrite"]==false&&
        term["fitOnlyModeComparison"]["heldLabelsUsed"]==false
}
/// Compare two frozen, source-qualified models on the same independently
/// held observed region. Do not select by aggregate alone: one retained
/// held region losing correct support blocks a competitive replacement.
pub(super) fn compare_named_held(old:&Value,new:&Value,original:&Original,b:&mut Budget<'_>)->Result<Value>{
    if !original.held||original.reviews.len()!=1||!held_contrast_qualified(old)||!held_contrast_qualified(new)||
        old["term"]!=new["term"]||old["term"]!=original.reviews[0].term{
        return Err("E_EVIDENCE: exact named held contrast comparison".into())
    }
    let c=cells(&original.field,b)?;
    let parse=|term:&Value|->Result<Contrast>{
        let valid=|row:&Vec<f64>|row.len()==c.channels&&row.iter().all(|v|v.is_finite());
        let centroid=serde_json::from_value::<Option<Vec<f64>>>(term["positive"].clone())?
            .zip(serde_json::from_value::<Option<Vec<f64>>>(term["negative"].clone())?);
        if centroid.as_ref().is_some_and(|(p,n)|!valid(p)||!valid(n)){return Err("E_SHAPE: prior named direction".into())}
        let modes=if term["fitOnlyModeComparison"]["selected"]=="independent-group-modes"{
            let p:Vec<Vec<f64>>=serde_json::from_value(term["positiveModes"].clone())?;
            let n:Vec<Vec<f64>>=serde_json::from_value(term["negativeModes"].clone())?;
            if p.is_empty()||n.is_empty()||p.iter().chain(&n).any(|v|!valid(v)){return Err("E_SHAPE: prior named modes".into())}
            Some((p,n))
        }else{None};
        if centroid.is_none()&&modes.is_none(){return Err("E_EVIDENCE: retained named model is empty".into())}
        Ok(Contrast{centroid,modes,fit_comparison:Value::Null})
    };
    let need=value_bytes(old,b.limits.memory_bytes,0)?.checked_add(value_bytes(new,b.limits.memory_bytes,0)?)
        .ok_or("E_LIMIT: competitive directions")?;
    if need>b.limits.memory_bytes.saturating_sub(c.resident){return Err("E_RESOURCE_EXHAUSTED: competitive named directions".into())}
    let old_model=parse(old)?;let new_model=parse(new)?;
    let review=&original.reviews[0];if review.counts.len()!=c.cells.len(){return Err("E_SHAPE: held named region support".into())}
    let mut before=Score::default();let mut after=Score::default();
    let work=old_model.work(c.channels)?.checked_add(new_model.work(c.channels)?).ok_or("E_LIMIT: competitive named work")?;
    for (row,count) in c.cells.iter().zip(review.counts.iter()){
        if *count==0{continue;}
        b.charge(work,0)?;
        before.add(*count,sign(old_model.margin(row)),None,review.positive)?;
        after.add(*count,sign(new_model.margin(row)),None,review.positive)?;
    }
    if before.known==0||before.known!=after.known{return Err("E_EVIDENCE: actual nonempty held named support".into())}
    Ok(json!({"source":original.sha,"qualificationGroup":original.group,"positive":review.positive,
        "observedPixels":before.known,"incumbentCorrect":before.local,"candidateCorrect":after.local,
        "nonRegressed":after.local>=before.local,"improved":after.local>before.local}))
}
pub(super) fn suggest_for_terms(model:&Value,edition:&str,sha:&str,group:&str,field:&Tensor,extent:[u64;2],
                              selected:Option<&BTreeSet<String>>,b:&mut Budget<'_>)->Result<Value>{
    if model["schema"]!=SCHEMA||model["edition"]!=edition||model["heldLabelsConsumedByFit"]!=false||
        model["canonicalWrite"]!=false||model["calibrated"]!=false||model["segmentationQualified"]!=false{
        return Err("E_STALE: exact acquired spatial review model".into());
    }
    let c=cells(field,b)?;let mut result=Vec::new();let mut retained=0u64;
    for term in model["terms"].as_array().ok_or("E_TYPE: actual spatial review terms")?{
        b.check()?;
        if term["eligibleForTentativeRegions"]!=true{continue;}
        if let Some(selected)=selected{
            if !term["term"].as_str().is_some_and(|id|selected.contains(id))||!held_contrast_qualified(term){continue;}
        }
        let sources=term["observedSourceGroups"].as_object().ok_or("E_TYPE: spatial source groups")?;
        if sources.contains_key(sha)||sources.values().any(|v|v.as_str()==Some(group)){continue;}
        let valid=|row:&Vec<f64>|row.len()==c.channels&&row.iter().all(|x|x.is_finite());
        let centroid:Option<(Vec<f64>,Vec<f64>)>=serde_json::from_value::<Option<Vec<f64>>>(term["positive"].clone())?
            .zip(serde_json::from_value::<Option<Vec<f64>>>(term["negative"].clone())?);
        if centroid.as_ref().is_some_and(|(p,n)|!valid(p)||!valid(n)){return Err("E_SHAPE: frozen local direction".into());}
        let modes=if term["fitOnlyModeComparison"]["selected"]=="independent-group-modes"{
            if term["fitOnlyModeComparison"]["heldLabelsUsed"]!=false{return Err("E_EVIDENCE: local mode selection used held labels".into());}
            let p:Vec<Vec<f64>>=serde_json::from_value(term["positiveModes"].clone())?;
            let n:Vec<Vec<f64>>=serde_json::from_value(term["negativeModes"].clone())?;
            if p.is_empty()||n.is_empty()||p.iter().chain(&n).any(|row|!valid(row)){return Err("E_SHAPE: frozen acquired local groups".into());}
            Some((p,n))
        }else{None};
        if centroid.is_none()&&modes.is_none(){return Err("E_EVIDENCE: no frozen acquired local representation".into());}
        let model=Contrast{centroid,modes,fit_comparison:Value::Null};
        let mut scores=Vec::with_capacity(c.cells.len());
        b.charge((c.cells.len()as u64).checked_mul(model.work(c.channels)?).ok_or("E_LIMIT: local variant query")?,0)?;
        for row in &c.cells{scores.push(model.margin(row).filter(|v|*v>0.));}
        let mut seen=vec![false;scores.len()];
        for seed in 0..scores.len(){
            if seen[seed]||scores[seed].is_none(){continue;}
            let mut queue=std::collections::VecDeque::from([seed]);seen[seed]=true;
            let (mut left,mut top,mut right,mut bottom)=(c.width,c.height,0,0);
            let mut count=0u64;let mut strongest=0f64;
            while let Some(cell)=queue.pop_front(){
                b.charge(1,0)?;let x=cell%c.width;let y=cell/c.width;
                left=left.min(x);top=top.min(y);right=right.max(x+1);bottom=bottom.max(y+1);
                count+=1;strongest=strongest.max(scores[cell].unwrap());
                let neighbors=[x.checked_sub(1).map(|_|cell-1),(x+1<c.width).then_some(cell+1),
                    y.checked_sub(1).map(|_|cell-c.width),(y+1<c.height).then_some(cell+c.width)];
                for next in neighbors.into_iter().flatten(){if !seen[next]&&scores[next].is_some(){seen[next]=true;queue.push_back(next);}}
            }
            let bounds=rect([left,top,right,bottom],extent,c.height,c.width)?;
            if bounds[2]==0||bounds[3]==0||selected.is_some()&&bounds==[0,0,extent[1],extent[0]]{continue;}
            let row=json!({"term":term["term"],"sourceBounds":bounds,"encodedCellBounds":[left,top,right-left,bottom-top],
                "positiveContrastCells":count,"strongestObservedContrast":strongest,"heldLabels":term["heldLabels"],
                "kind":"tentative-reviewed-local-contrast","subjectIdentityEstablished":false,"calibrated":false});
            retained=retained.checked_add(value_bytes(&row,b.limits.memory_bytes.saturating_sub(retained),0)?).ok_or("E_LIMIT: local review hypotheses")?;
            if retained>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: local review hypotheses".into());}
            result.push(row);
        }
    }
    Ok(json!({"basis":SCHEMA,"source":sha,"sourceExtent":extent,"encodedGrid":[c.height,c.width],
        "regions":result,"reviewOnly":true,"segmentationQualified":false,"calibrated":false,"canonicalWrite":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn source(sha:char,held:bool,positive:bool,reverse:bool)->Result<Original>{
        let mut values=vec![1.,0.,0.,1.];if reverse{values=vec![0.,1.,1.,0.]}
        let counts=if positive^reverse{vec![1,0]}else{vec![0,1]};
        Ok(Original{sha:sha.to_string().repeat(64),group:sha.to_string().repeat(64),held,
            field:Tensor::new(vec![1,2,1,2],values)?,reviews:vec![Review{term:"CH1".into(),positive,counts:counts.into()}]})
    }
    #[test]fn source_disjoint_reviewed_cells_improve_matched_whole_control()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&stop);
        let rows=vec![source('a',false,true,false)?,source('b',false,false,false)?,
            source('c',true,true,true)?,source('d',true,false,true)?];
        let edition="e".repeat(64);
        let model=acquire(&rows,&edition,&mut b)?;
        assert_eq!(model["terms"][0]["eligibleForTentativeRegions"],true);
        let metrics=&model["terms"][0]["heldObservedSupportMetrics"];
        assert_eq!(metrics["observedSupportPrecision"],json!(1.));
        assert_eq!(metrics["observedSupportRecall"],json!(1.));
        assert_eq!(metrics["observedSupportFalsePositiveRate"],json!(0.));
        assert_eq!(metrics["unobservedSupportIsUnknown"],true);
        assert_eq!(metrics["wholeImageAccuracyEstablished"],false);
        let q=source('f',false,true,true)?;
        let observed=suggest(&model,&edition,&q.sha,&q.group,&q.field,[1,7],&mut b)?;
        assert_eq!(observed["regions"].as_array().unwrap().len(),1);
        assert_eq!(observed["regions"][0]["sourceBounds"],json!([4,0,3,1]));
        assert_eq!(observed["regions"][0]["subjectIdentityEstablished"],false);
        assert!(suggest(&model,&edition,&rows[0].sha,&rows[0].group,&q.field,[1,7],&mut b)?["regions"].as_array().unwrap().is_empty());
        let overlap=vec![source('a',false,true,false)?,source('a',true,false,false)?];
        assert!(acquire(&overlap,&edition,&mut b).is_err());
        Ok(())
    }
    #[test]fn ordinary_local_query_only_retains_selected_qualified_unseen_terms()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&stop);
        let rows=vec![source('a',false,true,false)?,source('b',false,false,false)?,
            source('c',true,true,true)?,source('d',true,false,true)?];
        let edition="e".repeat(64);
        let mut model=acquire(&rows,&edition,&mut b)?;
        model["terms"][0]["term"]=json!("HC1");
        assert!(held_contrast_qualified(&model["terms"][0]));
        let q=source('f',false,true,true)?;
        let selected=BTreeSet::from(["HC1".to_string()]);
        let found=suggest_for_terms(&model,&edition,&q.sha,&q.group,&q.field,[1,7],Some(&selected),&mut b)?;
        assert_eq!(found["regions"][0]["term"],"HC1");
        assert_eq!(found["regions"][0]["subjectIdentityEstablished"],false);
        assert!(suggest_for_terms(&model,&edition,&q.sha,&rows[0].group,&q.field,[1,7],Some(&selected),&mut b)?["regions"].as_array().unwrap().is_empty());
        model["terms"][0]["heldLabels"][1]["groups"]=json!(0);
        assert!(!held_contrast_qualified(&model["terms"][0]));
        assert!(suggest_for_terms(&model,&edition,&q.sha,&q.group,&q.field,[1,7],Some(&selected),&mut b)?["regions"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn streamed_pages_keep_exact_inline_group_statistics_and_freeze_before_held_labels()->Result<()>{
        let cancel=AtomicBool::new(false);
        let rows=vec![source('a',false,true,false)?,source('c',true,true,true)?,
            source('b',false,false,false)?,source('d',true,false,true)?];
        let descriptors=rows.iter().enumerate().map(|(i,r)|json!({"source":r.sha,"qualificationGroup":r.group,
            "partition":if r.held{"held"}else{"study"},"index":i})).collect::<Vec<_>>();
        let mut inline=Budget::new(Limits::default(),&cancel);let edition="e".repeat(64);
        let expected=acquire(&rows,&edition,&mut inline)?;
        let mut opened=Vec::new();let mut paged=Budget::new(Limits::default(),&cancel);
        let actual=acquire_streamed(&descriptors,&edition,&mut paged,|row,_|{
            let index=row["index"].as_u64().unwrap()as usize;opened.push(index);
            let original=&rows[index];
            source(original.sha.chars().next().unwrap(),original.held,original.reviews[0].positive,original.held)
        })?;
        assert_eq!(opened,vec![0,2,1,3]);assert_eq!(actual,expected);
        Ok(())
    }
    #[test]fn fit_only_group_mode_retains_opposite_independent_variants()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&stop);
        let mut bank=Term::default();
        for (i,(truth,x)) in [(true,[1.,0.]),(true,[1.,0.]),(true,[-1.,0.]),(true,[-1.,0.]),
            (false,[0.,1.]),(false,[0.,1.]),(false,[0.,-1.]),(false,[0.,-1.])].into_iter().enumerate(){
            bank.directions.entry((format!("source-{i}"),truth)).or_default().add(&x,1)?;
        }
        let model=prototypes(&bank,&mut b)?.unwrap();
        assert!(model.centroid.is_none());
        assert_eq!(model.fit_comparison["selected"],"independent-group-modes");
        assert_eq!(model.fit_comparison["heldLabelsUsed"],false);
        assert!(model.margin(&[-1.,0.]).unwrap()>0.);
        assert!(model.margin(&[0.,-1.]).unwrap()<0.);
        Ok(())
    }
    #[test]fn positive_only_does_not_invent_negative_background()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&stop);
        let m=acquire(&[source('a',false,true,false)?,source('b',false,true,false)?],&"e".repeat(64),&mut b)?;
        assert_eq!(m["terms"],json!([]));Ok(())
    }
}

/// One exact independently observed region; its labels are deliberately
/// absent. A recurrence here is a visual feature hypothesis, not a term,
/// semantic mask, unknown-class decision, fit update or negative label.
pub(super) struct UnlabeledRegion{
    pub sha:String,pub group:String,pub extent:[u64;2],pub support:Vec<u64>,pub field:Tensor,
}
/// A discovery pair nominates one reciprocal local angular match. A third
/// source group is entirely excluded from selection. Whole-field and
/// competing local cells provide numerical controls, never class negatives.
/// Process bounded source groups, not a permanent acquisition ceiling.
pub(super) fn unlabeled_recurrence(source:&[UnlabeledRegion],edition:&str,b:&mut Budget<'_>)->Result<Value>{
    if source.len()!=3||source.iter().map(|r|&r.group).collect::<BTreeSet<_>>().len()!=3||
       source.iter().map(|r|&r.sha).collect::<BTreeSet<_>>().len()!=3{return Err("E_SCOPE: two discovery originals and one disjoint evaluation original".into());}
    let mut fields=Vec::<Cells>::new();let mut available=Vec::<Vec<usize>>::new();let mut retained=0u64;
    for r in source{
        let c=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained),|b|cells(&r.field,b))?;
        retained=retained.checked_add(c.resident).ok_or("E_LIMIT: local hypothesis fields")?;
        if r.support.len()!=c.cells.len(){return Err("E_SHAPE: actual observed region support".into());}
        let mut inside=Vec::new();
        for (i,(x,n)) in c.cells.iter().zip(&r.support).enumerate(){
            b.charge(1,0)?;if x.is_empty()||*n==0{continue;}
            let y=i/c.width;let x=i%c.width;
            let bounds=rect([x,y,x+1,y+1],r.extent,c.height,c.width)?;
            if bounds[2].checked_mul(bounds[3])==Some(*n){inside.push(i);}
        }
        fields.push(c);available.push(inside);
    }
    let no_result=||json!({"schema":"asterion.e08-unlabeled-local-recurrence/1","edition":edition,"hypothesis":null,
        "semanticNoveltyEstablished":false,"semanticLabelEstablished":false,"semanticNegativeLabels":false,"canonicalWrite":false,"learned":false});
    if available.iter().any(|a|a.len()<2)||fields.iter().any(|f|f.whole.is_none()){return Ok(no_result());}
    let [a,z,h]=fields.as_slice() else{unreachable!()};let dim=a.channels;
    if z.channels!=dim||h.channels!=dim{return Err("E_SHAPE: exact acquired common feature basis".into());}
    let Some(whole)=cosine(a.whole.as_ref().unwrap(),z.whole.as_ref().unwrap())else{return Ok(no_result())};
    let mut best=None::<(usize,usize,f64)>;
    for &i in &available[0]{for &j in &available[1]{
        b.charge(dim as u64,0)?;
        if let Some(v)=cosine(&a.cells[i],&z.cells[j]){if best.is_none_or(|(_,_,p)|v>p){best=Some((i,j,v));}}
    }}
    let Some((i,j,sim))=best else{return Ok(no_result())};
    let mut other=f64::NEG_INFINITY;
    for &x in &available[0]{if x!=i{b.charge(dim as u64,0)?;if let Some(v)=cosine(&a.cells[x],&z.cells[j]){other=other.max(v);}}}
    for &x in &available[1]{if x!=j{b.charge(dim as u64,0)?;if let Some(v)=cosine(&a.cells[i],&z.cells[x]){other=other.max(v);}}}
    if sim<=whole||sim<=other||sim<=0.||!other.is_finite(){return Ok(no_result());}
    let mut d=Direction::default();d.add(&a.cells[i],1)?;d.add(&z.cells[j],1)?;
    let Some(center)=d.mean()else{return Ok(no_result())};
    let Some(held_whole)=cosine(&center,h.whole.as_ref().unwrap())else{return Ok(no_result())};
    let mut first=None::<(usize,f64)>;let mut second=f64::NEG_INFINITY;
    for &k in &available[2]{
        b.charge(dim as u64,0)?;
        if let Some(v)=cosine(&center,&h.cells[k]){
            if first.is_none_or(|(_,s)|v>s){if let Some((_,s))=first{second=second.max(s);}first=Some((k,v));}
            else{second=second.max(v);}
        }
    }
    let Some((k,held))=first else{return Ok(no_result())};
    if held<=held_whole||held<=second||held<=0.||!second.is_finite(){return Ok(no_result());}
    let mut members=Vec::new();
    for (n,index) in [i,j,k].into_iter().enumerate(){let f=&fields[n];let r=&source[n];let x=index%f.width;let y=index/f.width;
        members.push(json!({"source":r.sha,"qualificationGroup":r.group,"sourceBounds":rect([x,y,x+1,y+1],r.extent,f.height,f.width)?,
            "sourceExtent":r.extent,"encoderCell":[y,x],"wholeCellInsideReviewedSupport":true,"held":n==2}));}
    Ok(json!({"schema":"asterion.e08-unlabeled-local-recurrence/1","edition":edition,"hypothesis":{
        "members":members,"discoverySimilarity":sim,"discoveryWholeControl":whole,"discoveryCompetingLocalControl":other,
        "heldSimilarity":held,"heldWholeControl":held_whole,"heldCompetingLocalControl":second,"heldParticipatedInSelection":false},
        "semanticNoveltyEstablished":false,"semanticLabelEstablished":false,"semanticNegativeLabels":false,
        "canonicalWrite":false,"learned":false,"familyLocalSegmentationEstablished":false,"heldEncoderUnseenEstablished":false}))
}

#[cfg(test)]
#[test]
fn actual_local_recurrence_requires_held_and_competing_controls()->Result<()>{
    let stop=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&stop);
    let sample=|sha:&str,values:Vec<f32>|->Result<UnlabeledRegion>{Ok(UnlabeledRegion{sha:sha.repeat(64),group:sha.repeat(64),extent:[1,2],support:vec![1,1],field:Tensor::new(vec![1,3,1,2],values)?})};
    let mut cohort=vec![sample("a",vec![1.,0.,0.,1.,0.,0.])?,sample("b",vec![1.,0.,0.,0.,0.,1.])?,sample("c",vec![1.,0.,0.,-1.,0.,0.])?];
    let found=unlabeled_recurrence(&cohort,&"d".repeat(64),&mut b)?;
    assert!(found["hypothesis"].is_object());assert_eq!(found["hypothesis"]["members"][2]["held"],true);
    assert_eq!(found["semanticLabelEstablished"],false);assert_eq!(found["semanticNegativeLabels"],false);
    cohort[2].support[1]=0;
    assert!(unlabeled_recurrence(&cohort,&"d".repeat(64),&mut b)?["hypothesis"].is_null());
    cohort[2].group=cohort[0].group.clone();assert!(unlabeled_recurrence(&cohort,&"d".repeat(64),&mut b).is_err());Ok(())
}
