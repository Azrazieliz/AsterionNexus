//! Independently frozen visible-mask observations of actual E08 output.
//! Every predicted slot and annotated instance participates in one complete
//! assignment, including empty dummy partners. Its policy is fixed before
//! observation. Pair geometry is recomputed from raw output scores, never
//! accepted from the producer's relational evidence or identity declarations.
use super::{count,list,number,pointer,Measurement,measured_interval};
use crate::{native_program::assignment,operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;

fn up(x:f64)->f64{if x==f64::INFINITY{x}else if x==0.{f64::from_bits(1)}else{f64::from_bits(if x>0.{x.to_bits()+1}else{x.to_bits()-1})}}
fn down(x:f64)->f64{if x==f64::NEG_INFINITY{x}else if x==0.{-f64::from_bits(1)}else{f64::from_bits(if x>0.{x.to_bits()-1}else{x.to_bits()+1})}}
#[derive(Clone,Copy)]
struct Range{lo:f64,hi:f64}
impl Range{
    const ZERO:Self=Self{lo:0.,hi:0.};
    fn add(self,z:Self)->Self{if self.lo==0.&&self.hi==0.{z}else if z.lo==0.&&z.hi==0.{self}else{Self{lo:down(self.lo+z.lo).max(0.),hi:up(self.hi+z.hi)}}}
    fn unit(self)->Self{Self{lo:self.lo.max(0.).min(1.),hi:self.hi.max(0.).min(1.)}}
    fn scale(self,d:f64)->Self{if self.lo==0.&&self.hi==0.{Self::ZERO}else{Self{lo:down(self.lo/d).max(0.),hi:up(self.hi/d)}}}
    fn product(self,z:Self)->Self{if self.hi==0.||z.hi==0.{Self::ZERO}else{Self{lo:down(self.lo*z.lo).max(0.),hi:up(self.hi*z.hi)}}}
    fn fraction(self,z:Self)->Option<Self>{if z.lo<=0.{None}else if self.hi==0.{Some(Self::ZERO)}else{Some(Self{lo:down(self.lo/z.hi).max(0.),hi:up(self.hi/z.lo)})}}
    fn array(self)->[f64;2]{[self.lo,self.hi]}
}
fn rational(n:u128,d:u128)->Result<Range>{
    if d==0||n>d||d>1u128<<52{return Err("E_RANGE: exactly represented independent mask-cell area".into());}
    if n==0{return Ok(Range::ZERO);}if n==d{return Ok(Range{lo:1.,hi:1.});}
    let value=n as f64/d as f64;
    Ok(Range{lo:down(value).max(0.),hi:up(value).min(1.)})
}
fn squared(v:f64)->Range{if v==0.{Range::ZERO}else if v==1.{Range{lo:1.,hi:1.}}else{Range{lo:down(v*v).max(0.),hi:up(v*v).min(1.)}}}
fn loss(p:f64,t:Range)->Range{
    // Source-pixel Brier loss, including within-cell binary annotation
    // variation. Squaring a fractional downsampled truth would hide it.
    let absent=Range{lo:down(1.-t.hi).max(0.),hi:up(1.-t.lo).min(1.)};
    let complement=Range{lo:down(1.-p).max(0.),hi:up(1.-p).min(1.)};
    squared(p).product(absent).add(complement.product(complement).product(t)).unit()
}
fn distance(a:Range,t:Range,scale:f64)->Range{
    Range{lo:down((a.lo-t.hi).max(t.lo-a.hi).max(0.)/scale).max(0.),
        hi:up((a.lo-t.hi).abs().max((a.hi-t.lo).abs())/scale)}
}
fn source_bound(side:&Value,actual:&Value,truth:&Value,spec:&Value)->Result<()>{
    super::component_actual_path(&spec["actual"])?;
    super::component_actual_path(&spec["sourceSha256Pointer"])?;
    if !operative::field(spec,"sourceSha256Pointer")?.ends_with("/pixels/sourceSha256"){
        return Err("E_EVIDENCE: exact retained recognition source digest selector".into());
    }
    let sha=pointer(side,&spec["sourceSha256Pointer"])?.and_then(Value::as_str).ok_or("E_EVIDENCE: actual retained recognition source digest")?;
    if sha.len()!=64||!sha.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c))||
        actual["pixels"]["sourceSha256"]!=sha||truth["sourceSha256"]!=sha||
        actual["calibrations"]["mask_calibration"]!=spec["maskCalibration"]||
        actual["measurements"]["relational"]["scorePolicy"]!=spec["scorePolicy"]{
        return Err("E_EVIDENCE: original image and exact frozen score calibration differ".into());
    }
    if spec["correspondence"]!="complete-minimum-upper-brier-dummy-assignment"||
        !matches!(spec["quantity"].as_str(),Some("instance-brier"|"instance-and-pair-geometry")){
        return Err("E_TYPE: independently frozen complete instance correspondence policy".into());
    }
    let original=list(&actual["pixels"]["shape"])?;
    if original.len()!=4||original[0]!=1||count(&original[2])?==0||count(&original[3])?==0||truth["sourceExtent"]!=json!([original[2],original[3]]){
        return Err("E_FRAME: annotation and actual original image extent differ".into());
    }
    Ok(())
}
fn project(mask:&[Value],th:usize,tw:usize,h:usize,w:usize,b:&mut Budget<'_>)->Result<Vec<Range>>{
    let mut out=Vec::new();out.try_reserve_exact(h.checked_mul(w).ok_or("E_LIMIT: independent projected mask")?)?;
    let denominator=(th as u128).checked_mul(tw as u128).ok_or("E_LIMIT: independent exact mask area")?;
    for y in 0..h{b.check()?;for x in 0..w{
        let x0=(x as u128)*(tw as u128);let x1=((x+1)as u128)*(tw as u128);
        let y0=(y as u128)*(th as u128);let y1=((y+1)as u128)*(th as u128);
        let first_x=usize::try_from(x0/(w as u128))?;let end_x=usize::try_from(x1.div_ceil(w as u128))?.min(tw);
        let first_y=usize::try_from(y0/(h as u128))?;let end_y=usize::try_from(y1.div_ceil(h as u128))?.min(th);
        let mut occupied=0u128;
        for yy in first_y..end_y{b.check()?;for xx in first_x..end_x{
            b.charge(8,0)?;
            let dx=x1.min(((xx+1)as u128)*(w as u128))-x0.max((xx as u128)*(w as u128));
            let dy=y1.min(((yy+1)as u128)*(h as u128))-y0.max((yy as u128)*(h as u128));
            if mask[yy*tw+xx].as_bool().ok_or("E_TYPE: complete independent visible binary mask")?{
                occupied=occupied.checked_add(dx.checked_mul(dy).ok_or("E_LIMIT: exact annotated overlap")?).ok_or("E_LIMIT: exact annotated support")?;
            }
        }}
        out.push(rational(occupied,denominator)?);
    }}
    Ok(out)
}
struct Geometry{mass:Range,centroid:[Option<Range>;2]}
fn predicted_geometry(scores:&[f64],h:usize,w:usize,b:&mut Budget<'_>)->Result<Geometry>{
    let mut mass=Range::ZERO;let mut sums=[Range::ZERO;2];
    for(y,row)in scores.chunks_exact(w).enumerate(){b.check()?;for(x,&p)in row.iter().enumerate(){
        b.charge(12,0)?;let represented=Range{lo:p,hi:p};mass=mass.add(represented);
        for(axis,position,size)in [(0,x,w),(1,y,h)]{
            let footprint=Range{lo:down(position as f64/size as f64).max(0.),hi:up((position+1)as f64/size as f64).min(1.)};
            sums[axis]=sums[axis].add(represented.product(footprint));
        }
    }}
    Ok(Geometry{mass:mass.scale((h*w)as f64).unit(),centroid:sums.map(|sum|sum.fraction(mass).map(Range::unit))})
}
fn truth_geometry(mask:&[Value],h:usize,w:usize,b:&mut Budget<'_>)->Result<Geometry>{
    let mut n=0u128;let mut sums=[0u128;2];
    for(y,row)in mask.chunks_exact(w).enumerate(){b.check()?;for(x,value)in row.iter().enumerate(){
        b.charge(4,0)?;if value.as_bool().ok_or("E_TYPE: exact visible independent annotation")?{
            n+=1;sums[0]=sums[0].checked_add(x as u128).ok_or("E_LIMIT: annotated centroid")?;
            sums[1]=sums[1].checked_add(y as u128).ok_or("E_LIMIT: annotated centroid")?;
        }
    }}
    if n==0{return Err("E_EVIDENCE: an independently named visible instance needs actual support".into());}
    let mut centroid=[None,None];
    for(axis,size)in [(0,w),(1,h)]{
        let denominator=n.checked_mul(size as u128).ok_or("E_LIMIT: annotated centroid domain")?;
        let lo=rational(sums[axis],denominator)?.lo;let hi=rational(sums[axis]+n,denominator)?.hi;
        centroid[axis]=Some(Range{lo,hi});
    }
    Ok(Geometry{mass:rational(n,(h as u128)*(w as u128))?,centroid})
}
fn displacement(left:&Geometry,right:&Geometry,axis:usize)->Option<Range>{
    let(a,z)=(left.centroid[axis]?,right.centroid[axis]?);
    Some(Range{lo:down(z.lo-a.hi).max(-1.),hi:up(z.hi-a.lo).min(1.)})
}
pub(super) fn measure(side:&Value,actual:&Value,truth:&Value,spec:&Value,b:&mut Budget<'_>)->Result<Option<Measurement>>{
    if actual["observations"]["mask_logits"].is_null()||truth["complete"]!=true{return Ok(None);}
    if truth["schema"]!="asterion.independent-visible-instance-masks/1"||truth["supportDomain"]!="visible-image-support"{
        return Err("E_TYPE: independently frozen complete visible-instance masks".into());
    }
    source_bound(side,actual,truth,spec)?;
    let calibration=&spec["maskCalibration"];
    let(temperature,offset)=match operative::field(spec,"scorePolicy")?{
        "acquired-mask-calibration"=>{
            let temperature=number(&calibration["temperature"])?;let offset=number(&calibration["offset"])?;
            let threshold=number(&calibration["probability_threshold"])?;
            if temperature<=0.||!(0. ..1.).contains(&threshold)||calibration["independent"]!=true||calibration["evidence"].is_null()||operative::field(calibration,"revision")?.is_empty(){
                return Err("E_EVIDENCE: exact frozen acquired mask score policy".into());
            }(temperature,offset)
        },
        "unvalidated-logit-sigmoid" if calibration.is_null()=>(1.,0.),
        _=>return Err("E_EVIDENCE: exact frozen calibrated or unvalidated score policy".into()),
    };
    let tensor=&actual["observations"]["mask_logits"];let shape=list(&tensor["shape"])?;
    if shape.len()!=4||shape[0]!=1{return Err("E_SHAPE: actual retained instance logits".into());}
    let regions=count(&shape[1])?;let h=count(&shape[2])?;let w=count(&shape[3])?;
    let plane=h.checked_mul(w).ok_or("E_LIMIT: actual mask grid")?;
    let grid=list(&truth["maskShape"])?;if grid.len()!=2{return Err("E_SHAPE: independent annotation grid".into());}
    let th=count(&grid[0])?;let tw=count(&grid[1])?;let truth_plane=th.checked_mul(tw).ok_or("E_LIMIT: annotation mask grid")?;
    let instances=list(&truth["instances"])?;let ntruth=instances.len();
    let n=regions.checked_add(ntruth).ok_or("E_LIMIT: complete dummy assignment extent")?;
    let cells=n.checked_mul(n).ok_or("E_LIMIT: complete assignment matrix")?;
    let np=regions.checked_mul(plane).ok_or("E_LIMIT: actual mask logits")?;
    let nt=ntruth.checked_mul(truth_plane).ok_or("E_LIMIT: annotation cells")?;
    let projected=ntruth.checked_mul(plane).ok_or("E_LIMIT: projected independent cells")?;
    let elements=np.checked_add(nt).and_then(|v|v.checked_add(projected)).ok_or("E_LIMIT: complete observed mask elements")?;
    let pair_count=ntruth.checked_mul(ntruth.saturating_sub(1)).ok_or("E_LIMIT: independent relation count")?/2;
    let maximum_checks=count(&spec["maximumChecks"])?;
    if elements>count(&spec["maximumElements"])?||cells.checked_add(pair_count.checked_mul(5).ok_or("E_LIMIT: independent pair checks")?).is_none_or(|v|v>maximum_checks)||
        plane as u128>1u128<<52||truth_plane as u128>1u128<<52||list(&tensor["values"])?.len()!=np{
        return Err("E_RESOURCE_EXHAUSTED: complete instance and relation observation grant".into());
    }
    let mut scores=Vec::new();scores.try_reserve_exact(np)?;
    for value in list(&tensor["values"])?{b.charge(24,0)?;let z=(number(value)?+offset)/temperature;
        if !z.is_finite(){return Err("E_NUMERIC: independent represented mask score overflow".into());}
        scores.push(if z>=0.{1./(1.+libm::exp(-z))}else{let e=libm::exp(z);e/(1.+e)});
    }
    let mut ids=BTreeSet::new();let mut targets=Vec::new();targets.try_reserve_exact(ntruth)?;
    let mut target_geometry=Vec::new();target_geometry.try_reserve_exact(ntruth)?;
    for row in instances{
        let id=operative::field(row,"id")?;
        if id.is_empty()||id.len()>1024||!ids.insert(id){return Err("E_EVIDENCE: distinct independently annotated instance identities".into());}
        let mask=list(&row["mask"])?;if mask.len()!=truth_plane{return Err("E_SHAPE: complete independent visible mask".into());}
        target_geometry.push(truth_geometry(mask,th,tw,b)?);targets.push(project(mask,th,tw,h,w,b)?);
    }
    let mut produced_geometry=Vec::new();produced_geometry.try_reserve_exact(regions)?;
    let mut dummy=Vec::new();dummy.try_reserve_exact(regions)?;
    for row in scores.chunks_exact(plane){
        produced_geometry.push(predicted_geometry(row,h,w,b)?);
        let mut cost=Range::ZERO;for &p in row{b.charge(2,0)?;cost=cost.add(squared(p));}dummy.push(cost.scale(plane as f64).unit());
    }
    let mut bounds=Vec::new();bounds.try_reserve_exact(cells)?;
    let mut matrix=Vec::new();matrix.try_reserve_exact(n)?;
    for row in 0..n{b.check()?;let mut costs=Vec::new();costs.try_reserve_exact(n)?;for col in 0..n{
        let cost=if row<regions&&col<ntruth{
            let mut value=Range::ZERO;
            for(&p,&t)in scores[row*plane..(row+1)*plane].iter().zip(&targets[col]){b.charge(16,0)?;value=value.add(loss(p,t));}
            value.scale(plane as f64).unit()
        }else if row<regions{dummy[row]}else if col<ntruth{target_geometry[col].mass}else{Range::ZERO};
        bounds.push(cost);costs.push(json!(cost.hi));
    }matrix.push(Value::Array(costs));}
    let matrix=Value::Array(matrix);
    let requirements=assignment::requirements(&matrix,b)?;
    let held=(elements as u64).checked_mul(64).and_then(|v|v.checked_add((cells as u64).checked_mul(128)?))
        .and_then(|v|v.checked_add((n as u64).checked_mul(4096)?)).and_then(|v|v.checked_add(requirements.memory)).ok_or("E_LIMIT: independent instance matching workspace")?;
    if held>super::workspace(spec)?{return Err("E_RESOURCE_EXHAUSTED: complete exact instance matching workspace".into());}
    b.charge(requirements.work,0)?;let matched=assignment::solve(&matrix,&requirements,b)?;
    let mut mapping=vec![None;ntruth];let mut unmatched=Vec::new();unmatched.try_reserve_exact(regions)?;
    let mut assignments=Vec::new();assignments.try_reserve_exact(n)?;let mut unary=Range::ZERO;
    for(row,&col)in matched.columns.iter().enumerate(){b.charge(4,0)?;let cost=bounds[row*n+col];unary=unary.add(cost);
        if row<regions&&col<ntruth{mapping[col]=Some(row);}
        if row<regions&&col>=ntruth{unmatched.push(row);}
        if row<regions||col<ntruth{assignments.push(json!({"predictedRegion":if row<regions{Some(row)}else{None},
            "referenceInstance":if col<ntruth{Some(&instances[col]["id"])}else{None},"sourcePixelBrierBounds":cost.array()}));}
    }
    unary=unary.scale(ntruth.max(1)as f64);
    let mut lower=unary.lo;let mut upper=unary.hi;let mut pair_details=Vec::new();pair_details.try_reserve_exact(pair_count)?;
    let mut checks=0usize;
    if spec["quantity"]=="instance-and-pair-geometry"{for left in 0..ntruth{for right in left+1..ntruth{
        b.check()?;
        let(Some(a),Some(z))=(mapping[left],mapping[right])else{
            lower=lower.max(1.);upper=upper.max(1.);checks+=1;
            pair_details.push(json!({"referenceInstances":[instances[left]["id"],instances[right]["id"]],"state":"missing-required-instance","lossBounds":[1.,1.]}));continue;
        };
        let mut overlap=Range::ZERO;
        for(&p,&q)in scores[a*plane..(a+1)*plane].iter().zip(&scores[z*plane..(z+1)*plane]){
            b.charge(8,0)?;overlap=overlap.add(Range{lo:down(down(p+q)-1.).max(0.),hi:p.min(q)});
        }
        overlap=overlap.scale(plane as f64).unit();
        let left_mask=list(&instances[left]["mask"])?;let right_mask=list(&instances[right]["mask"])?;let mut common=0u128;
        for(x,y)in left_mask.iter().zip(right_mask){b.charge(2,0)?;if x.as_bool()==Some(true)&&y.as_bool()==Some(true){common+=1;}}
        let truth_overlap=rational(common,truth_plane as u128)?;
        let mut dimensions=Vec::new();dimensions.try_reserve_exact(5)?;
        for(name,observed,reference,scale)in [
            ("overlap-area",Some(overlap),Some(truth_overlap),1.),
            ("left-contained-in-right",overlap.fraction(produced_geometry[a].mass).map(Range::unit),truth_overlap.fraction(target_geometry[left].mass).map(Range::unit),1.),
            ("right-contained-in-left",overlap.fraction(produced_geometry[z].mass).map(Range::unit),truth_overlap.fraction(target_geometry[right].mass).map(Range::unit),1.),
            ("displacement-x",displacement(&produced_geometry[a],&produced_geometry[z],0),displacement(&target_geometry[left],&target_geometry[right],0),2.),
            ("displacement-y",displacement(&produced_geometry[a],&produced_geometry[z],1),displacement(&target_geometry[left],&target_geometry[right],1),2.)]{
            let error=match(observed,reference){(Some(a),Some(t))=>distance(a,t,scale),_=>Range{lo:0.,hi:1.}};
            lower=lower.max(error.lo);upper=upper.max(error.hi);checks+=1;
            dimensions.push(json!({"quantity":name,"observedBounds":observed.map(Range::array),"referenceBounds":reference.map(Range::array),"normalizedErrorBounds":error.array()}));
        }
        pair_details.push(json!({"referenceInstances":[instances[left]["id"],instances[right]["id"]],"predictedRegions":[a,z],"dimensions":dimensions}));
    }}}
    measured_interval(lower,upper,n.checked_add(checks).ok_or("E_LIMIT: independent observation sample count")?,json!({
        "sourceSha256":truth["sourceSha256"],"sourceExtent":truth["sourceExtent"],"maskShape":[h,w],"annotationShape":[th,tw],
        "predictedSlots":regions,"referenceInstances":ntruth,"assignments":assignments,"unmatchedPredictedSlots":unmatched,
        "unmatchedReferenceInstances":mapping.iter().enumerate().filter(|(_,value)|value.is_none()).map(|(index,_)|&instances[index]["id"]).collect::<Vec<_>>(),
        "instanceBrierBounds":unary.array(),"pairGeometry":pair_details,"correspondence":spec["correspondence"],
        "assignmentCostBounds":[matched.lower,matched.upper],"assignmentTiePolicy":"ascending columns with stable augmenting predecessors",
        "normalization":"all instance costs per reference instance; maximum with each required pair geometry error",
        "sourceProjection":"exact area intersection of original-coordinate cell footprints",
        "envelopes":"conditional represented-score Frechet and cell-location bounds; not empirical confidence","scorePolicy":spec["scorePolicy"],
        "usesProducerRelationalReports":false,"identityAccuracyObserved":false,"hiddenDepthObserved":false}))
}
