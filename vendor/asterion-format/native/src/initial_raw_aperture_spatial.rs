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
}
impl Score{
    fn add(&mut self,count:u64,prediction:Option<bool>,whole:Option<bool>,truth:bool)->Result<()>{
        self.known=self.known.checked_add(count).ok_or("E_LIMIT: held observed pixels")?;
        if prediction==Some(truth){self.local=self.local.checked_add(count).ok_or("E_LIMIT: held local agreement")?;}
        if whole==Some(truth){self.whole=self.whole.checked_add(count).ok_or("E_LIMIT: held whole agreement")?;}
        Ok(())
    }
}
struct Cells{
    width:usize,height:usize,channels:usize,
    // Empty row => no usable feature; do not treat it as negative evidence.
    cells:Vec<Vec<f64>>,
    whole:Option<Vec<f64>>,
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
    Ok(Cells{width:*w,height:*h,channels:*c,cells:out,whole:whole.mean()})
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
fn fit(originals:&[Original],b:&mut Budget<'_>)->Result<BTreeMap<String,Term>>{
    let mut terms=BTreeMap::<String,Term>::new();let mut retained=0u64;
    for original in originals.iter().filter(|o|!o.held){
        let c=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained),|b|cells(&original.field,b))?;
        for review in &original.reviews{
            if review.counts.len()!=c.cells.len(){return Err("E_SHAPE: actual reviewed spatial support".into());}
            let term=terms.entry(review.term.clone()).or_default();
            if term.sources.insert(original.sha.clone(),original.group.clone()).is_none(){
                retained=retained.checked_add(256+review.term.len()as u64).ok_or("E_LIMIT: local source roster")?;
            }
            let key=(original.group.clone(),review.positive);
            if !term.directions.contains_key(&key){retained=retained.checked_add(c.channels as u64*8+384).ok_or("E_LIMIT: local group model")?;}
            if retained>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: local reviewed group model".into());}
            let direction=term.directions.entry(key).or_default();
            for (row,count) in c.cells.iter().zip(review.counts.iter()){
                if *count==0||row.is_empty(){continue;}
                b.charge(c.channels as u64,0)?;direction.add(row,*count)?;
            }
        }
    }
    Ok(terms)
}
fn prototypes(term:&Term)->Result<Option<(Vec<f64>,Vec<f64>)>>{
    let mut p=Direction::default();let mut n=Direction::default();
    let mut groups=BTreeSet::new();
    for ((group,positive),d) in &term.directions{
        if let Some(v)=d.mean(){groups.insert(group);if *positive{p.add(&v,1)?;}else{n.add(&v,1)?;}}
    }
    if groups.len()<2{return Ok(None);}
    Ok(p.mean().zip(n.mean()))
}
/// Explicit held labels are tested against the frozen local model and the
/// very same model's whole-image control. Agreement is measured only on
/// observed reviewed support, group-balanced and polarity-balanced. Encoder
/// pretraining exposure remains recorded by the caller, so this is not
/// end-to-end identity calibration even when local retrieval improves.
pub(super) fn acquire(originals:&[Original],edition:&str,b:&mut Budget<'_>)->Result<Value>{
    let fit_groups:BTreeSet<_>=originals.iter().filter(|o|!o.held).map(|o|&o.group).collect();
    if originals.iter().filter(|o|o.held).any(|o|fit_groups.contains(&o.group)){return Err("E_EVIDENCE: spatial held groups overlap fit".into());}
    let fitted=fit(originals,b)?;
    let mut models=BTreeMap::new();let mut sources=BTreeMap::new();
    for (term,bank) in &fitted{b.charge(1,0)?;if let Some((p,n))=prototypes(bank)?{models.insert(term.clone(),(p,n));sources.insert(term.clone(),bank.sources.clone());}}
    let mut measured=BTreeMap::<(String,String,bool),Score>::new();
    for original in originals.iter().filter(|o|o.held){
        let c=cells(&original.field,b)?;
        for review in &original.reviews{
            let Some((p,n))=models.get(&review.term) else{continue;};
            if review.counts.len()!=c.cells.len(){return Err("E_SHAPE: held reviewed spatial support".into());}
            sources.get_mut(&review.term).ok_or("E_INTEGRITY: fitted term sources")?.insert(original.sha.clone(),original.group.clone());
            let whole=sign(c.whole.as_ref().and_then(|x|decision(x,p,n)));
            let value=measured.entry((review.term.clone(),original.group.clone(),review.positive)).or_default();
            for (row,count) in c.cells.iter().zip(review.counts.iter()){
                if *count==0{continue;}
                b.charge(c.channels as u64+1,0)?;
                value.add(*count,sign(decision(row,p,n)),whole,review.positive)?;
            }
        }
    }
    let mut result=Vec::new();
    for (term,(positive,negative)) in models{
        let mut summary=Vec::new();let mut group_scores=Vec::new();
        for polarity in [true,false]{
            let (mut local,mut whole,mut groups,mut known)=(0.,0.,0u64,0u64);
            for ((measured_term,_,truth),score) in &measured{
                if measured_term!=&term||*truth!=polarity||score.known==0{continue;}
                local+=score.local as f64/score.known as f64;whole+=score.whole as f64/score.known as f64;groups+=1;
                known=known.checked_add(score.known).ok_or("E_LIMIT: held local known support")?;
            }
            if groups>0{local/=groups as f64;whole/=groups as f64;group_scores.push((local,whole));}
            summary.push(json!({"positive":polarity,"groups":groups,"observedPixels":known,
                "localAgreement":if groups>0{Some(local)}else{None},"wholeAgreement":if groups>0{Some(whole)}else{None}}));
        }
        // Both actual polarities must have independent observed support.
        // Optional review guidance has to improve the matched whole-image
        // control without reducing its agreement for either observed class.
        // Ordinary Analyze is not blocked by an unmeasured/negative result.
        let eligible=group_scores.len()==2&&group_scores.iter().all(|(a,z)|a>=z)&&group_scores.iter().any(|(a,z)|a>z);
        result.push(json!({"term":term,"positive":positive,"negative":negative,"heldLabels":summary,
            "eligibleForTentativeRegions":eligible,"observedSourceGroups":sources.remove(&term).unwrap_or_default(),
            "calibrated":false,"canonicalWrite":false}));
    }
    Ok(json!({"schema":SCHEMA,"edition":edition,"fit":"reviewed-local-cell-directions-by-source-group",
        "control":"same-frozen-local-model-whole-image-direction","terms":result,"heldLabelsConsumedByFit":false,
        "segmentationQualified":false,"calibrated":false,"canonicalWrite":false}))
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
    if model["schema"]!=SCHEMA||model["edition"]!=edition||model["heldLabelsConsumedByFit"]!=false||
        model["canonicalWrite"]!=false||model["calibrated"]!=false||model["segmentationQualified"]!=false{
        return Err("E_STALE: exact acquired spatial review model".into());
    }
    let c=cells(field,b)?;let mut result=Vec::new();let mut retained=0u64;
    for term in model["terms"].as_array().ok_or("E_TYPE: actual spatial review terms")?{
        b.check()?;
        if term["eligibleForTentativeRegions"]!=true{continue;}
        let sources=term["observedSourceGroups"].as_object().ok_or("E_TYPE: spatial source groups")?;
        if sources.contains_key(sha)||sources.values().any(|v|v.as_str()==Some(group)){continue;}
        let p:Vec<f64>=serde_json::from_value(term["positive"].clone())?;
        let n:Vec<f64>=serde_json::from_value(term["negative"].clone())?;
        if p.len()!=c.channels||n.len()!=c.channels||p.iter().chain(&n).any(|x|!x.is_finite()){return Err("E_SHAPE: frozen local direction".into());}
        let mut scores=Vec::with_capacity(c.cells.len());
        b.charge(c.cells.len()as u64*(c.channels as u64+1),0)?;
        for row in &c.cells{scores.push(decision(row,&p,&n).filter(|v|*v>0.));}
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
            if bounds[2]==0||bounds[3]==0{continue;}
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
    #[test]fn positive_only_does_not_invent_negative_background()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&stop);
        let m=acquire(&[source('a',false,true,false)?,source('b',false,true,false)?],&"e".repeat(64),&mut b)?;
        assert_eq!(m["terms"],json!([]));Ok(())
    }
}
