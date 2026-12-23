//! Source-bound image-plane relations from the actual retained mask scores.
//! The envelopes are Frechet bounds conditional on the represented marginal
//! scores. They are not confidence intervals, new calibration, independent
//! evidence, or observations of hidden depth. Coarser dyadic cells deliberately
//! forget within-cell location; the finest cells retain the signed mask grid.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Map,Value};

fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().filter(|v|*v>0).ok_or("E_TYPE: positive relational observation extent")?)?)}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite relational observation scalar".into())}
fn list(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual relational observation array".into())}
fn up(x:f64)->f64{if x==f64::INFINITY{x}else if x==0.{f64::from_bits(1)}else{f64::from_bits(if x>0.{x.to_bits()+1}else{x.to_bits()-1})}}
fn down(x:f64)->f64{if x==f64::NEG_INFINITY{x}else if x==0.{-f64::from_bits(1)}else{f64::from_bits(if x>0.{x.to_bits()-1}else{x.to_bits()+1})}}
#[derive(Clone,Copy)]
struct Bound{lo:f64,hi:f64}
impl Bound{
    const ZERO:Self=Self{lo:0.,hi:0.};
    fn point(v:f64)->Self{Self{lo:v,hi:v}}
    fn add(self,r:Self)->Self{if self.lo==0.&&self.hi==0.{r}else if r.lo==0.&&r.hi==0.{self}else{Self{lo:down(self.lo+r.lo).max(0.),hi:up(self.hi+r.hi)}}}
    fn unit(self)->Self{Self{lo:self.lo.max(0.).min(1.),hi:self.hi.max(0.).min(1.)}}
    fn divide(self,r:Self)->Option<Self>{if r.lo<=0.{None}else if self.lo==0.&&self.hi==0.{Some(Self::ZERO)}else{Some(Self{lo:down(self.lo/r.hi),hi:up(self.hi/r.lo)})}}
    fn array(self)->[f64;2]{[self.lo,self.hi]}
}
struct Layout{regions:usize,h:usize,w:usize,plane:usize,values:usize,levels:usize,pairs:usize}
fn layout(q:&Value)->Result<Layout>{
    if q["schema"]!="asterion.recognition-relational-observation/1"{return Err("E_TYPE: relational observation schema".into());}
    let shape=list(&q["logits"]["shape"])?;
    if shape.len()!=4||shape[0]!=1{return Err("E_SHAPE: actual single-image instance mask tensor".into());}
    let regions=count(&shape[1])?;let h=count(&shape[2])?;let w=count(&shape[3])?;
    let plane=h.checked_mul(w).ok_or("E_LIMIT: relational mask plane")?;
    let values=plane.checked_mul(regions).ok_or("E_LIMIT: relational mask tensor")?;
    if regions>count(&q["maximumRegions"])?||plane>count(&q["maximumPixels"])?||list(&q["logits"]["values"])?.len()!=values{
        return Err("E_RESOURCE_EXHAUSTED: complete admitted relational mask tensor".into());
    }
    // Counts must remain exactly representable in the score-mass arithmetic.
    if plane as u128>1u128<<52{return Err("E_LIMIT: exactly represented relational cell count".into());}
    let mut levels=1usize;let(mut lh,mut lw)=(h,w);
    while lh>1||lw>1{lh=lh.div_ceil(2);lw=lw.div_ceil(2);levels+=1;}
    let pairs=regions.checked_mul(regions-1).ok_or("E_LIMIT: relational pair count")?/2;
    Ok(Layout{regions,h,w,plane,values,levels,pairs})
}
pub(super) fn workspace(q:&Value)->Result<u64>{
    let l=layout(q)?;
    let cap=u64::MAX;
    let source=super::value_bytes(&q["source"],cap,0)?;
    let calibration=super::value_bytes(&q["calibration"],cap,0)?;
    let entry=source.checked_add(calibration).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: relational provenance extent")?;
    (l.values as u64).checked_mul(64)
        .and_then(|v|v.checked_add((l.regions as u64).checked_mul(8192)?))
        .and_then(|v|v.checked_add((l.pairs as u64).checked_mul((l.levels as u64).checked_mul(4096)?.checked_add(entry.checked_mul(6)?)?)?))
        .and_then(|v|v.checked_add(source.checked_add(calibration)?.checked_mul(4)?))
        .and_then(|v|v.checked_add(65536)).ok_or_else(||"E_LIMIT: complete relational working set".into())
}
fn probability(logit:f64,temperature:f64,offset:f64)->Result<f64>{
    let z=(logit+offset)/temperature;
    if !z.is_finite(){return Err("E_NUMERIC: finite represented mask score".into());}
    Ok(if z>=0.{1./(1.+libm::exp(-z))}else{let e=libm::exp(z);e/(1.+e)})
}
fn ratio(numerator:Bound,denominator:Bound)->Value{numerator.divide(denominator).map_or(Value::Null,|v|json!(v.unit().array()))}
fn quantity(catalog:&mut Map<String,Value>,q:&Value,left:usize,right:usize,name:&str,bounds:Bound,units:&str,digest:&str)->Result<()>{
    if !bounds.lo.is_finite()||!bounds.hi.is_finite()||bounds.lo>bounds.hi{return Err("E_NUMERIC: finite ordered image relation envelope".into());}
    let key=format!("pair/{left}/{right}/{name}");
    let mid=bounds.lo+(bounds.hi-bounds.lo)*0.5;
    let uncertainty=up((mid-bounds.lo).abs().max((bounds.hi-mid).abs()));
    catalog.insert(key.clone(),json!({"measurement":key,"region":null,"regions":[left,right],
        "direction":[left,right],"source":q["source"],"sourceSha256":q["sourceSha256"],"frame":q["source"],
        "value":mid,"uncertainty":uncertainty,"interval":bounds.array(),"units":units,
        "support":{"relationalInputDigest":digest,"maskShape":[q["logits"]["shape"][2],q["logits"]["shape"][3]],
            "sourceExtent":q["sourceExtent"],"measurement":name},
        "calibration":q["calibration"]["revision"],"status":"observed-score-envelope",
        "uncertaintyKind":"conditional-score-and-cell-location-envelope","empiricalConfidence":null,
        "perspectiveResolved":false,"canonicalWrite":false}));
    Ok(())
}
pub(super) fn observe(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let l=layout(q)?;
    if workspace(q)?>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: relational working set".into());}
    let sha=operative::field(q,"sourceSha256")?;
    if sha.len()!=64||!sha.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)){
        return Err("E_EVIDENCE: exact original image digest for relations".into());
    }
    for key in ["namespace","revision","object"]{if operative::field(&q["source"],key)?.is_empty(){return Err("E_EVIDENCE: actual pinned relation source".into());}}
    let extent=list(&q["sourceExtent"])?;
    let maximum_pixels=count(&q["maximumPixels"])?;
    if extent.len()!=2||count(&extent[0])?.checked_mul(count(&extent[1])?).is_none_or(|n|n>maximum_pixels||n as u128>1u128<<52){
        return Err("E_SCOPE: admitted original image relation extent".into());
    }
    let calibration=&q["calibration"];let cut=number(&q["thresholdLogit"])?;
    let score_policy=operative::field(q,"scorePolicy")?;
    let(temperature,offset,calibrated)=match score_policy{
        "acquired-mask-calibration"=>{
            if calibration["independent"]!=true||calibration["evidence"].is_null()||operative::field(calibration,"revision")?.is_empty(){
                return Err("E_EVIDENCE: signed acquired mask calibration must remain attached".into());
            }
            let temperature=number(&calibration["temperature"])?;let offset=number(&calibration["offset"])?;
            let threshold=number(&calibration["probability_threshold"])?;
            if temperature<=0.||!(0. ..1.).contains(&threshold){return Err("E_RANGE: acquired mask score domain".into());}
            (temperature,offset,true)
        },
        "unvalidated-logit-sigmoid" if calibration.is_null() && cut == 0. => (1.,0.,false),
        _=>return Err("E_EVIDENCE: explicit acquired or unvalidated mask score policy".into()),
    };
    // On the calibrated path thresholdLogit is the same literal used by the
    // signed producer's binary masks. Its exact supplied bits avoid a second
    // boundary from a different host logarithm implementation at a tie. The
    // unvalidated path records its explicit zero-logit support convention.
    let digest=operative::digest_metered("recognition-relational-input",q,&mut |n|b.charge(n,0))?;
    let values=list(&q["logits"]["values"])?;
    let mut grid=Vec::new();grid.try_reserve_exact(l.values)?;
    let mut mass=vec![Bound::ZERO;l.regions];let mut numerator=vec![[Bound::ZERO;2];l.regions];let mut supported=vec![0usize;l.regions];
    for region in 0..l.regions{for y in 0..l.h{b.check()?;for x in 0..l.w{
        b.charge(40,0)?;
        let logit=number(&values[region*l.plane+y*l.w+x])?;
        supported[region]+=usize::from(logit>=cut);
        let p=probability(logit,temperature,offset)?;let score=Bound::point(p);grid.push(score);mass[region]=mass[region].add(score);
        for(axis,position,size)in [(0,x,l.w),(1,y,l.h)]{
            let lo=down(position as f64/size as f64).max(0.);let hi=up((position+1)as f64/size as f64).min(1.);
            numerator[region][axis]=numerator[region][axis].add(Bound{lo:down(p*lo).max(0.),hi:up(p*hi)});
        }
    }}}
    let mut centroids=Vec::new();centroids.try_reserve_exact(l.regions)?;
    let mut regions=Vec::new();regions.try_reserve_exact(l.regions)?;
    for region in 0..l.regions{
        let centroid=[numerator[region][0].divide(mass[region]),numerator[region][1].divide(mass[region])];
        centroids.push(centroid);
        regions.push(json!({"region":region,"thresholdSupportCells":supported[region],
            "scoreMass":mass[region].divide(Bound::point(l.plane as f64)).map(|v|v.unit().array()),
            "scoreCentroidBounds":centroid.map(|v|v.map(|v|v.unit().array())),
            "state":if supported[region]>0{"represented-mask-support"}else{"insufficient-mask-support"}}));
    }
    let mut profiles:Vec<Vec<Value>>=Vec::new();profiles.try_reserve_exact(l.pairs)?;
    let mut finest=Vec::new();finest.try_reserve_exact(l.pairs)?;
    for _ in 0..l.pairs{let mut rows=Vec::new();rows.try_reserve_exact(l.levels)?;profiles.push(rows);finest.push(Bound::ZERO);}
    let(mut h,mut w,mut span,mut level)=(l.h,l.w,1usize,0usize);
    loop{
        let cells=h.checked_mul(w).ok_or("E_LIMIT: relational level grid")?;
        let mut pair=0usize;
        for left in 0..l.regions{for right in left+1..l.regions{
            let mut overlap=Bound::ZERO;
            for y in 0..h{b.check()?;for x in 0..w{
                b.charge(16,0)?;
                let area=span.min(l.h-y*span).checked_mul(span.min(l.w-x*span)).ok_or("E_LIMIT: exact partial relational cell")? as f64;
                let a=grid[left*cells+y*w+x];let z=grid[right*cells+y*w+x];
                overlap=overlap.add(Bound{lo:down(down(a.lo+z.lo)-area).max(0.),hi:a.hi.min(z.hi).min(area)});
            }}
            if level==0{finest[pair]=overlap;}
            let total=mass[left].add(mass[right]);
            let union=Bound{lo:down(total.lo-overlap.hi).max(0.),hi:up(total.hi-overlap.lo).min(l.plane as f64)};
            profiles[pair].push(json!({"level":level,"grid":[h,w],"cellSpanInMaskPixels":span,
                "cellSpanInSourcePixels":[span as f64*count(&extent[1])? as f64/l.w as f64,span as f64*count(&extent[0])? as f64/l.h as f64],
                "overlapArea":overlap.divide(Bound::point(l.plane as f64)).map(|v|v.unit().array()),
                "leftContainedInRight":ratio(overlap,mass[left]),"rightContainedInLeft":ratio(overlap,mass[right]),
                "intersectionOverUnion":ratio(overlap,union)}));
            pair+=1;
        }}
        if h==1&&w==1{break;}
        let(nh,nw)=(h.div_ceil(2),w.div_ceil(2));let next_cells=nh.checked_mul(nw).ok_or("E_LIMIT: relational pooled plane")?;
        let next_count=next_cells.checked_mul(l.regions).ok_or("E_LIMIT: relational pooled tensor")?;
        let mut next=Vec::new();next.try_reserve_exact(next_count)?;next.resize(next_count,Bound::ZERO);
        for region in 0..l.regions{for y in 0..h{b.check()?;for x in 0..w{
            b.charge(4,0)?;let index=region*next_cells+(y/2)*nw+x/2;
            next[index]=next[index].add(grid[region*cells+y*w+x]);
        }}}
        grid=next;h=nh;w=nw;span=span.checked_mul(2).ok_or("E_LIMIT: relational dyadic scale")?;level+=1;
    }
    let mut pairs=Vec::new();pairs.try_reserve_exact(l.pairs)?;let mut catalog=Map::new();let mut pair=0;
    for left in 0..l.regions{for right in left+1..l.regions{
        b.charge(20,0)?;let overlap=finest[pair];let available=supported[left]>0&&supported[right]>0;
        let mut displacement=[None,None];
        for axis in 0..2{if let(Some(a),Some(z))=(centroids[left][axis],centroids[right][axis]){
            displacement[axis]=Some(Bound{lo:down(z.lo-a.hi).max(-1.),hi:up(z.hi-a.lo).min(1.)});
        }}
        if available&&calibrated{
            quantity(&mut catalog,q,left,right,"overlap-area",overlap.divide(Bound::point(l.plane as f64)).ok_or("E_INVARIANT: nonempty mask plane")?.unit(),"image-area-fraction",&digest)?;
            for(name,denominator)in [("left-contained-in-right",mass[left]),("right-contained-in-left",mass[right])]{
                if let Some(bounds)=overlap.divide(denominator){quantity(&mut catalog,q,left,right,name,bounds.unit(),"conditional-score-fraction",&digest)?;}
            }
            let total=mass[left].add(mass[right]);let union=Bound{lo:down(total.lo-overlap.hi).max(0.),hi:up(total.hi-overlap.lo).min(l.plane as f64)};
            if let Some(bounds)=overlap.divide(union){quantity(&mut catalog,q,left,right,"intersection-over-union",bounds.unit(),"score-overlap-ratio",&digest)?;}
            for(axis,name)in ["displacement-x","displacement-y"].iter().enumerate(){if let Some(bounds)=displacement[axis]{quantity(&mut catalog,q,left,right,name,bounds,"normalized-image",&digest)?;}}
        }
        pairs.push(json!({"ordinal":pair,"regions":[left,right],"direction":[left,right],"state":if available{"conditional-score-envelope"}else{"insufficient-mask-support"},
            "scoreCentroidDisplacement":displacement.map(|v|v.map(Bound::array)),"scales":std::mem::take(&mut profiles[pair])}));
        pair+=1;
    }}
    // The full table remains retained. Only redundant field names, source
    // pins and unsupported-pair repetition are removed from the learned
    // context; every eligible pair and every scale still appears.
    let mut context_pairs=Vec::new();context_pairs.try_reserve_exact(l.pairs)?;
    for pair in &pairs{b.check()?;if pair["state"]!="conditional-score-envelope"{continue;}
        let mut scales=Vec::new();scales.try_reserve_exact(l.levels)?;
        for scale in list(&pair["scales"])?{b.charge(16,0)?;scales.push(json!([
            scale["cellSpanInMaskPixels"],scale["overlapArea"],scale["leftContainedInRight"],
            scale["rightContainedInLeft"],scale["intersectionOverUnion"]]));}
        context_pairs.push(json!({"regions":pair["regions"],"displacement":pair["scoreCentroidDisplacement"],"scales":scales}));
    }
    let context=json!({"frame":"normalized-original-image-top-left-y-down","maskShape":[l.h,l.w],
        "regions":regions,"pairSelection":"both-threshold-supported","pairs":context_pairs,
        "scaleFields":["cellSpanInMaskPixels","overlapAreaBounds","leftContainmentBounds","rightContainmentBounds","intersectionOverUnionBounds"],
        "envelopes":"conditional represented-score Frechet and cell-location bounds","scorePolicy":score_policy,
        "empiricalConfidence":null,"hiddenDepthObserved":false});
    Ok(json!({"schema":"asterion.recognition-relational-evidence/1","source":q["source"],"sourceSha256":sha,
        "sourceExtent":q["sourceExtent"],"maskShape":[l.h,l.w],"inputDigest":digest,"calibration":calibration,"scorePolicy":score_policy,
        "thresholdLogit":cut,"regions":regions,"pairs":pairs,"catalog":catalog,"context":context,
        "frame":"normalized-original-image-top-left-y-down","scalePolicy":"complete-dyadic-coarsening-of-actual-mask-grid",
        "envelopeMeaning":"Frechet bounds conditional on represented marginal scores; within-cell location remains unknown",
        "arithmetic":"outward binary64 envelope around represented scores",
        "independentSamples":false,"empiricalConfidence":null,"hiddenDepthObserved":false,"canonicalWrite":false}))
}
