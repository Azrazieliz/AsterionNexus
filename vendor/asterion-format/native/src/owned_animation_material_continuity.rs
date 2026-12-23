//! Actual committed artwork disocclusion appearance in native material
//! coordinates. Generated completions remain task-local, not canonical.
use super::{count,finite,product,Budget,Result,Value};
use crate::owned_mechanics::interval::Range;
use serde_json::json;
use sha2::{Digest,Sha256};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet}};

#[derive(Clone,Copy)]
struct LinearLimits{output_error:f64,nodes:usize}
#[derive(Clone,Copy)]
struct CompositeLimits{visible:f64,uncertainty:f64,laws:usize,linear:Option<LinearLimits>,alpha_nodes:Option<usize>}
struct Limits{atlas:usize,window:usize,difference:f64,composite:Option<CompositeLimits>,neighbours:Option<usize>,backing_samples:Option<usize>,subpixel:bool,stack:Option<StackLimits>,heldout:bool,cross_occluder:bool,mixed_original:bool,backing_consensus:Option<BackingConsensus>,inferred_paint:bool}
#[derive(Clone,Copy)]
struct BackingConsensus{minimum:usize,maximum:usize,disagreement:f64}
#[derive(Clone,Copy)]
struct StackLimits{layers:usize,cells:usize}
impl Limits{
    fn read(value:&Value)->Result<Self>{
        let backing_consensus=if let Some(spec)=value.get("registeredBackingConsensus"){
            let minimum=count(&spec["minimumViews"])?;let maximum=count(&spec["maximumViews"])?;
            let disagreement=finite(&spec["maximumPremultipliedDisagreement"])?;
            if value["schema"]!="asterion.native-revealed-material-continuity-policy/11"
                ||spec.as_object().is_none_or(|v|v.len()!=4)||spec["schema"]!="asterion.native-registered-backing-consensus/1"
                ||minimum<2||maximum<minimum||maximum>8||disagreement<=0.||disagreement>0.25{
                return Err("E_SCOPE: signed independent registered original backing consensus".into());
            }
            Some(BackingConsensus{minimum,maximum,disagreement})
        }else{None};
        let inferred_paint=value.get("inferredMaterialViewPins").is_some();
        if inferred_paint&&(value["schema"]!="asterion.native-revealed-material-continuity-policy/11"
            ||value["inferredMaterialViewPins"].as_array().is_none_or(|v|v.is_empty()||v.len()>4096)){
            return Err("E_SCOPE: signed independent inferred-paint views".into());
        }
        let fields=value.as_object().map(|v|v.len()-usize::from(backing_consensus.is_some())-usize::from(inferred_paint));
        let composite=match (value["schema"].as_str(),fields){
            (Some("asterion.native-revealed-material-continuity-policy/1"),Some(4))=>None,
            (Some("asterion.native-revealed-material-continuity-policy/2"),Some(7))|
            (Some("asterion.native-revealed-material-continuity-policy/3"),Some(9))|
            (Some("asterion.native-revealed-material-continuity-policy/4"),Some(10))|
            (Some("asterion.native-revealed-material-continuity-policy/5"),Some(12))|
            (Some("asterion.native-revealed-material-continuity-policy/6"),Some(14))|
            (Some("asterion.native-revealed-material-continuity-policy/7"),Some(14))|
            (Some("asterion.native-revealed-material-continuity-policy/8"),Some(16))|
            (Some("asterion.native-revealed-material-continuity-policy/9"),Some(17))|
            (Some("asterion.native-revealed-material-continuity-policy/10"),Some(17))|
            (Some("asterion.native-revealed-material-continuity-policy/11"),Some(17))=>{
                let alpha_nodes=if matches!(fields,Some(10|12|14|16|17)){
                    let nodes=count(&value["maximumAlphaSearchNodes"])?;
                    if !(32..=4096).contains(&nodes){return Err("E_SCOPE: signed independent alpha inverse bounds".into());}
                    Some(nodes)
                }else{None};
                let linear=if matches!(fields,Some(9|10|12|14|16|17)){
                    let output_error=finite(&value["maximumLinearOutputError"])?;
                    let nodes=count(&value["maximumLinearSearchNodes"])?;
                    if output_error<=0.||output_error>0.01||!(32..=4096).contains(&nodes){
                        return Err("E_SCOPE: signed independent linear-light inverse bounds".into());
                    }
                    Some(LinearLimits{output_error,nodes})
                }else{None};
                let visible=finite(&value["minimumEffectiveOpacity"])?;
                let uncertainty=finite(&value["maximumSourceUncertainty"])?;
                let laws=count(&value["maximumPigmentLawsPerSample"])?;
                if visible<=0.||visible>1.||uncertainty<=0.||uncertainty>1.||!(1..=1024).contains(&laws){
                    return Err("E_SCOPE: signed composited appearance observability budget".into());
                }
                Some(CompositeLimits{visible,uncertainty,laws,linear,alpha_nodes})
            },
            _=>return Err("E_SCOPE: signed revealed material continuity policy".into()),
        };
        let neighbours=if matches!(fields,Some(12|14|16|17)){
            let limit=count(&value["maximumNeighbourCandidates"])?;
            if !(1..=65536).contains(&limit){return Err("E_SCOPE: signed material neighbourhood search bound".into());}
            Some(limit)
        }else{None};
        let backing_samples=if matches!(fields,Some(14|16|17)){
            let limit=count(&value["maximumIsolatedBackingSamples"])?;
            if !(1..=1048576).contains(&limit){return Err("E_SCOPE: signed independent backing sample bound".into());}
            Some(limit)
        }else{None};
        let stack=if matches!(fields,Some(16|17)){
            let layers=count(&value["maximumBackedLayersPerRay"])?;
            let cells=count(&value["maximumBackedRayCellsPerWindow"])?;
            if !(1..=1024).contains(&layers)||!(1..=1048576).contains(&cells){
                return Err("E_SCOPE: signed independent backing ray population".into());
            }
            Some(StackLimits{layers,cells})
        }else{None};
        let out=Self{atlas:count(&value["maximumAtlasSamples"])?,window:count(&value["maximumWindowSamples"])?,
            difference:finite(&value["maximumAppearanceDifference"])?,composite,neighbours,backing_samples,
            subpixel:matches!(value["schema"].as_str(),Some("asterion.native-revealed-material-continuity-policy/7"|
                "asterion.native-revealed-material-continuity-policy/8"|
                "asterion.native-revealed-material-continuity-policy/9"|
                "asterion.native-revealed-material-continuity-policy/10"|
                "asterion.native-revealed-material-continuity-policy/11")),stack,
            heldout:matches!(value["schema"].as_str(),Some("asterion.native-revealed-material-continuity-policy/9"|
                "asterion.native-revealed-material-continuity-policy/10"|"asterion.native-revealed-material-continuity-policy/11")),
            cross_occluder:matches!(value["schema"].as_str(),Some("asterion.native-revealed-material-continuity-policy/10"|
                "asterion.native-revealed-material-continuity-policy/11")),
            mixed_original:value["schema"]=="asterion.native-revealed-material-continuity-policy/11",backing_consensus,inferred_paint};
        if !(1..=1048576).contains(&out.atlas)||!(1..=1048576).contains(&out.window)||!(0. ..=2.).contains(&out.difference){
            return Err("E_SCOPE: bounded revealed material appearance and actual sample population".into());
        }Ok(out)
    }
}
fn digest(value:&Value)->Result<&str>{
    value.as_str().filter(|v|v.len()==64&&v.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b)))
        .ok_or_else(||"E_BINDING: original artwork digest".into())
}
fn label(value:&Value)->Result<&str>{
    value.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or_else(||"E_BINDING: original material region identity".into())
}
#[derive(Clone,PartialEq,Eq,PartialOrd,Ord)]
struct Key{region:String,occluder:String,position:[u64;2]}
fn key(row:&Value,width:usize,height:usize)->Result<Key>{
    let region=label(&row["region"])?;let occluder=label(&row["originalOccluder"])?;
    if region==occluder{return Err("E_BINDING: separately identified original occluder and revealed material".into());}
    let coords=row["sourceCoordinate"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: source material coordinates")?;
    let x=finite(&coords[0])?;let y=finite(&coords[1])?;
    if x<0.||x>width.saturating_sub(1)as f64||y<0.||y>height.saturating_sub(1)as f64{
        return Err("E_BINDING: actual source material coordinate outside enrolled artwork".into());
    }
    let bits=|v:f64|if v==0.{0}else{v.to_bits()};
    Ok(Key{region:region.into(),occluder:occluder.into(),position:[bits(x),bits(y)]})
}
fn rgba(row:&Value,channels:usize)->Result<Vec<f64>>{
    row.as_array().filter(|v|v.len()==channels).ok_or("E_BINDING: actual revealed material channels")?
        .iter().map(|v|{let v=finite(v)?;if !(-1. ..=1.).contains(&v){return Err("E_BINDING: signed-unit revealed material channel".into());}Ok(v)}).collect()
}
fn fully_visible(sample:&[f64],channels:usize)->bool{channels==3||channels==4&&sample[3]==1.}
struct Entry{first:usize,last:usize,first_sample:Vec<Range>,last_sample:Vec<Range>}
fn intervals(sample:&[f64])->Vec<Range>{sample.iter().copied().map(Range::exact).collect()}
fn retained_sample(row:&Value,channels:usize,composite:Option<CompositeLimits>)->Result<Vec<Range>>{
    if let Some(limits)=composite{
        row.as_array().filter(|v|v.len()==channels).ok_or("E_BINDING: retained material channel intervals")?
            .iter().map(|v|{
                let r=v.as_array().filter(|x|x.len()==2).ok_or("E_BINDING: retained directed source interval")?;
                let r=Range::interval(finite(&r[0])?,finite(&r[1])?);
                if !r.defined||r.low< -1.||r.high>1.||r.sub(Range::exact(r.low)).high>limits.uncertainty{
                    return Err("E_BINDING: retained source uncertainty exceeds acquired observability".into());
                }Ok(r)
            }).collect()
    }else{
        let sample=rgba(row,channels)?;
        if !fully_visible(&sample,channels){return Err("E_BINDING: retained directly visible material sample".into());}
        Ok(intervals(&sample))
    }
}
fn saved_sample(sample:&[Range],composite:bool)->Value{
    if composite{json!(sample.iter().map(|r|[r.low,r.high]).collect::<Vec<_>>())}
    else{json!(sample.iter().map(|r|r.low).collect::<Vec<_>>())}
}
fn difference(a:&[Range],z:&[Range])->Result<f64>{
    let mut largest=0f64;
    for (&a,&z) in a.iter().zip(z){
        let e=a.sub(z);
        if !e.defined{return Err("E_NUMERIC: directed material appearance difference".into());}
        largest=largest.max(e.low.abs().max(e.high.abs()));
    }Ok(largest)
}
// Distinct output rays may resolve the same exact source coordinate at
// the same clock. They are simultaneous constraints on one material
// sample, not a permission for temporal appearance drift.
fn same_frame_sample(first:&[Range],other:&[Range])->Result<Vec<Range>>{
    if first.len()!=other.len(){return Err("E_BINDING: same-clock material channel extent".into());}
    first.iter().zip(other).map(|(a,z)|{
        if !a.defined||!z.defined{return Err("E_NUMERIC: same-clock material observation".into());}
        let common=Range::interval(a.low.max(z.low),a.high.min(z.high));
        if !common.defined{return Err("E_UNACCEPTED: committed rays disagree on the same material coordinate at one clock".into());}
        Ok(common)
    }).collect()
}
fn contains(r:Range,v:f64)->bool{r.defined&&r.low<=v&&v<=r.high}
/// A chart is an independently acquired, convex area on just one original
/// material/occluder identity. Its spatial bound is a signed premise, not
/// something inferred from generated frames. L-infinity units are signed
/// color-channel difference per original source pixel.
struct Chart<'a>{region:&'a str,occluders:Vec<&'a str>,artwork:&'a str,bounds:[f64;4],radius:f64,gradient:f64}
impl<'a> Chart<'a>{
    fn enrolled(value:&'a Value,width:usize,height:usize,optional:bool,cross_occluder:bool,b:&mut Budget<'_>)->Result<Vec<Self>>{
        let rows=value.as_array().filter(|v|(optional||!v.is_empty())&&v.len()<=1024).ok_or("E_SCOPE: signed material charts")?;
        let mut keys=BTreeSet::new();let mut result=Vec::with_capacity(rows.len());
        for row in rows{
            b.charge(96,0)?;
            if row.as_object().is_none_or(|v|v.len()!=8)||!keys.insert(label(&row["chartId"])?) {
                return Err("E_BINDING: exact independent original material chart identity".into());
            }
            let region=label(&row["region"])?;
            let scope=&row["originalOccluder"];
            let occluders=if let Some(group)=scope.as_array(){
                if !cross_occluder||!(2..=64).contains(&group.len()){
                    return Err("E_BINDING: bounded independently enrolled original occluder cohort".into());
                }
                let mut ids=Vec::with_capacity(group.len());
                for value in group{
                    b.charge(32,0)?;
                    let id=label(value)?;
                    if ids.last().is_some_and(|previous|*previous>=id){
                        return Err("E_BINDING: distinct ordered original occluder identities".into());
                    }
                    ids.push(id);
                }
                ids
            }else{vec![label(scope)?]};
            let artwork=digest(&row["artworkSha256"])?;
            let calibration=&row["independentCalibration"];
            if calibration.as_object().is_none_or(|p|p.len()!=4)||calibration["partition"]!="protected-independent"
                ||label(&calibration["evidenceRoot"])?=="self"||label(&calibration["revision"])?=="self"{
                return Err("E_BINDING: protected independent material chart calibration".into());
            }
            if digest(&calibration["mediaSha256"])?==artwork{
                return Err("E_BINDING: chart calibration is independent of the animated source original".into());
            }
            let coords=row["sourceBounds"].as_array().filter(|v|v.len()==4).ok_or("E_BINDING: signed convex material source box")?;
            let bounds=[finite(&coords[0])?,finite(&coords[1])?,finite(&coords[2])?,finite(&coords[3])?];
            let radius=finite(&row["maximumCoordinateDistance"])?;let gradient=finite(&row["maximumSourceGradient"])?;
            if occluders.contains(&region)||bounds[0]<0.||bounds[1]<0.||bounds[0]>bounds[2]||bounds[1]>bounds[3]||
                bounds[2]>(width-1)as f64||bounds[3]>(height-1)as f64||bounds[..2]==bounds[2..]
                ||radius<=0.||radius>width.max(height)as f64||gradient<0.{
                return Err("E_BINDING: actual chart scope and finite measured same-material gradient".into());
            }
            result.push(Self{region,occluders,artwork,bounds,radius,gradient});
        }Ok(result)
    }
    fn contains(&self,[x,y]:[f64;2])->bool{
        self.bounds[0]<=x&&x<=self.bounds[2]&&self.bounds[1]<=y&&y<=self.bounds[3]
    }
}
#[derive(Default)]
struct NeighbourObservation{verified:usize,cross_occluder:usize,inconclusive:usize,bounded_out:usize,largest:f64}
fn apparent_disagreement(before:&[Range],now:&[Range],spatial_cost:Range,bound:f64)->Result<Option<f64>>{
    let mut upper=0f64;let mut lower=0f64;
    for (&prior,&current) in before.iter().zip(now){
        let diff=current.sub(prior);
        if !diff.defined{return Err("E_NUMERIC: directed material neighbourhood comparison".into());}
        upper=upper.max(diff.low.abs().max(diff.high.abs()));
        let min=if diff.low>=0.{diff.low}else if diff.high<=0.{-diff.high}else{0.};
        lower=lower.max(min);
    }
    // With only neighbour evidence the spatial allowance must be added to
    // certify an upper bound and subtracted to certify a contradiction.
    let upper=Range::exact(upper).add(spatial_cost);
    let lower=Range::exact(lower).sub(spatial_cost);
    if !upper.defined||!lower.defined{return Err("E_NUMERIC: directed original material neighbourhood envelope".into());}
    if lower.low>bound{return Err("E_UNACCEPTED: actual committed nearby material contradicts independently enrolled spatial and temporal bounds".into());}
    Ok((upper.high<=bound).then_some(upper.high))
}
impl NeighbourObservation{
    fn observe(&mut self,charts:&[Chart<'_>],source:&str,atlas:&BTreeMap<Key,Entry>,id:&Key,frame:usize,now:&[Range],
        max_candidates:usize,bound:f64,b:&mut Budget<'_>)->Result<()>{
        if atlas.is_empty(){return Ok(());}
        let [x,y]=id.position.map(f64::from_bits);
        let mut candidates=0;let mut accepted=0;let mut cross=0;let mut unknown=0;let mut largest=0f64;
        for chart in charts{
            b.charge(16,0)?;
            if chart.artwork!=source||chart.region!=id.region.as_str()||!chart.occluders.contains(&id.occluder.as_str())||!chart.contains([x,y]){continue;}
            let radius=Range::exact(chart.radius);
            let low=Range::exact(x).sub(radius).low.max(chart.bounds[0]).max(0.);
            let high=Range::exact(x).add(radius).high.min(chart.bounds[2]);
            for &occluder in &chart.occluders{
                b.charge(32,0)?;
                let edge=|value:f64,y:u64|Key{region:id.region.clone(),occluder:occluder.into(),
                    position:[if value==0.{0}else{value.to_bits()},y]};
                for (other,entry) in atlas.range(edge(low,0)..=edge(high,u64::MAX)){
                    b.charge(64,0)?;
                    if other==id{continue;}
                    if candidates==max_candidates{
                        // A partially traversed neighbourhood is not a completed
                        // independent comparison. Contradictions found in its
                        // prefix have already rejected the candidate; positive
                        // prefix witnesses must not promote the incomplete
                        // neighbourhood or its apparent maximum drift.
                        self.bounded_out+=1;return Ok(());
                    }
                    candidates+=1;
                    let [xx,yy]=other.position.map(f64::from_bits);
                    if !chart.contains([xx,yy]){continue;}
                    let dx=Range::exact(x).sub(Range::exact(xx));
                    let dy=Range::exact(y).sub(Range::exact(yy));
                    let distance=dx.low.abs().max(dx.high.abs()).max(dy.low.abs()).max(dy.high.abs());
                    if !distance.is_finite()||distance>chart.radius{continue;}
                    let spatial_cost=Range::exact(distance).mul(Range::exact(chart.gradient));
                    // Test actual same-frame observations against the independent
                    // spatial premise wherever observed; do not score them as a
                    // temporal match.
                    if entry.last==frame{
                        apparent_disagreement(&entry.last_sample,now,spatial_cost,0.)?;
                    }
                    for (index,(observed,usage)) in [(entry.first,&entry.first_sample),(entry.last,&entry.last_sample)].into_iter().enumerate(){
                        if observed>=frame{continue;}
                        // When only a first sample exists it is also the latest.
                        if index==1&&entry.first==entry.last{continue;}
                        b.charge(96,0)?;
                        match apparent_disagreement(usage,now,spatial_cost,bound)?{
                            Some(value)=>{accepted+=1;cross+=usize::from(other.occluder!=id.occluder);largest=largest.max(value);},
                            None=>unknown+=1,
                        }
                    }
                }
            }
        }
        self.verified+=accepted;self.cross_occluder+=cross;self.inconclusive+=unknown;self.largest=self.largest.max(largest);Ok(())
    }
}
struct Backing<'a>{
    front:&'a str,region:&'a str,occluder:&'a str,artwork:&'a str,media:&'a str,
    rect:[usize;4],channels:usize,samples:&'a [Value],tap_contrast:Option<f64>,
}
impl Backing<'_>{
    fn contains(&self,[x,y]:[f64;2])->bool{
        x>=self.rect[0]as f64&&x<=(self.rect[0]+self.rect[2]-1)as f64&&
            y>=self.rect[1]as f64&&y<=(self.rect[1]+self.rect[3]-1)as f64
    }
    fn pixel(&self,point:[usize;2])->Result<Vec<f64>>{
        let [x,y,w,h]=self.rect;
        if point[0]<x||point[0]-x>=w||point[1]<y||point[1]-y>=h{
            return Err("E_BINDING: a positive filter tap lacks independently isolated layer coverage".into());
        }
        let offset=(point[1]-y)*w+point[0]-x;let plane=w*h;
        (0..self.channels).map(|ch|signed_unit(&self.samples[ch*plane+offset])).collect()
    }
    fn subpixel(&self,point:[f64;2],opacity:f64,b:&mut Budget<'_>)->Result<Vec<Range>>{
        let one=Range::exact(1.);let zero=Range::exact(0.);let two=Range::exact(2.);
        let x=point[0].floor();let y=point[1].floor();
        let dx=Range::exact(point[0]).sub(Range::exact(x));let dy=Range::exact(point[1]).sub(Range::exact(y));
        let fx=point[0]>x;let fy=point[1]>y;
        let mut min=[f64::INFINITY;4];let mut max=[f64::NEG_INFINITY;4];
        let mut sums=[zero;4];let mut opaque=true;
        for iy in 0..=usize::from(fy){for ix in 0..=usize::from(fx){
            b.charge(96,0)?;
            let raw=self.pixel([x as usize+ix,y as usize+iy])?;
            let ax=if !fx{one}else if ix==0{one.sub(dx)}else{dx};
            let ay=if !fy{one}else if iy==0{one.sub(dy)}else{dy};
            let weight=ax.mul(ay);
            let coverage=if self.channels==4{alpha_unit(Range::exact(raw[3]))}else{one};
            opaque&=coverage.low==1.;
            for ch in 0..self.channels{
                let premult=if ch==3{coverage}else{Range::exact(raw[ch]).mul(coverage)};
                min[ch]=min[ch].min(premult.low);max[ch]=max[ch].max(premult.high);
                sums[ch]=sums[ch].add(weight.mul(premult));
            }
        }}
        let maximum=self.tap_contrast.ok_or("E_SCOPE: no enrolled subpixel layer reconstruction")?;
        for ch in 0..self.channels{
            if Range::exact(max[ch]).sub(Range::exact(min[ch])).high>maximum{
                return Err("E_UNACCEPTED: isolated subpixel support crosses the acquired layer contrast bound".into());
            }
        }
        let alpha=if self.channels==4&&!opaque{sums[3]}else{one};
        if !alpha.defined||alpha.low<=0.{return Err("E_UNACCEPTED: no observable isolated subpixel backing coverage".into());}
        let mut observed=Vec::with_capacity(self.channels);
        for ch in 0..self.channels{
            let value=if ch==3&&opaque&&opacity==1.{one}else if ch==3{
                let stored=two.mul(alpha).sub(one);
                let stored=Range::interval(stored.low.max(-1.),stored.high.min(1.));
                two.mul(Range::exact(opacity).mul(alpha_unit(stored))).sub(one)
            }else{sums[ch].div(alpha)};
            if !value.defined{return Err("E_NUMERIC: directed premultiplied backing reconstruction".into());}
            observed.push(Range::interval(value.low.max(-1.),value.high.min(1.)));
        }
        Ok(observed)
    }
}
fn check_registered_source_lattice(value:&Value,rect:[usize;4],b:&mut Budget<'_>)->Result<()>{
    b.charge(192,0)?;
    let fields=value.as_object().ok_or("E_BINDING: exact source lattice registration")?;
    let perspective=value.get("denominator");
    if fields.len()!=4+usize::from(perspective.is_some())||value["maximumResamplingError"].as_i64()!=Some(0){
        return Err("E_BINDING: unmeasured resampling cannot be admitted as a direct original".into());
    }
    let signed=|v:&Value|->Result<i128>{
        let v=v.as_i64().and_then(|v|i32::try_from(v).ok()).ok_or("E_BINDING: bounded integral affine registration")?;
        Ok(i128::from(v))
    };
    let pair=|row:&Value|->Result<[i128;2]>{
        let row=row.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: two coordinates in affine source map")?;
        Ok([signed(&row[0])?,signed(&row[1])?])
    };
    let rows=value["matrix"].as_array().filter(|r|r.len()==2).ok_or("E_BINDING: 2D integral affine source map")?;
    let matrix=[pair(&rows[0])?,pair(&rows[1])?];
    let [u,v]=pair(&value["offset"])?;
    let [f,g,e]=if let Some(row)=perspective{
        let row=row.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual 2D perspective denominator")?;
        let coefficients=[signed(&row[0])?,signed(&row[1])?,signed(&row[2])?];
        if coefficients[0]==0&&coefficients[1]==0{
            return Err("E_BINDING: constant denominator belongs to the affine source contract".into());
        }
        coefficients
    }else{[0,0,1]};
    let [[a0,a1],[a2,a3]]=matrix;
    if a0*(a3*e-v*g)-a1*(a2*e-v*f)+u*(a2*g-a3*f)==0{
        return Err("E_BINDING: singular capture lattice is not an isolated observation".into());
    }
    let crop=value["captureBounds"].as_array().filter(|r|r.len()==4).ok_or("E_BINDING: admitted capture extent")?;
    let crop=[signed(&crop[0])?,signed(&crop[1])?,signed(&crop[2])?,signed(&crop[3])?];
    if crop[0]<0||crop[1]<0||crop[2]<=0||crop[3]<=0{
        return Err("E_BINDING: exact affine source crop does not have positive observed area".into());
    }
    let [x,y,w,h]=rect.map(|v|v as i128);
    let at=|[px,py]:[i128;2]|->Result<()>{
        let divisor=f*px+g*py+e;
        if divisor<=0{
            return Err("E_BINDING: registered original contains a projective pole".into());
        }
        for (i,numerator) in [a0*px+a1*py+u,a2*px+a3*py+v].into_iter().enumerate(){
            let original=numerator/divisor;
            if numerator%divisor!=0||original<crop[i]||original>=crop[i]+crop[i+2]{
                return Err("E_BINDING: correspondence would use an unsupported or unmeasured original texel".into());
            }
        }
        Ok(())
    };
    for p in [[x,y],[x+w-1,y],[x,y+h-1],[x+w-1,y+h-1]]{at(p)?;}
    if perspective.is_some(){
        // Corner bounds prove no pole/extrapolation, but not integer source
        // addresses inside a perspective patch. Check the actual bounded
        // pixel population independently instead of trusting an assertion.
        for py in y..y+h{
            for px in x..x+w{
                b.charge(16,0)?;
                at([px,py])?;
            }
        }
    }
    Ok(())
}
fn load_backings<'a>(policy:&'a Value,limit:usize,width:usize,height:usize,subpixel:bool,allow_registration:bool,
    consensus:Option<BackingConsensus>,b:&mut Budget<'_>)->Result<BTreeMap<&'a str,Backing<'a>>>{
    let rows=policy["isolatedBackings"].as_array().filter(|v|v.len()<=1024
        &&(!v.is_empty()||policy.get("inferredMaterialViewPins").is_some()&&consensus.is_none()))
        .ok_or("E_SCOPE: signed separately observed layers")?;
    let mut total=0usize;let mut result=BTreeMap::new();
    let mut distinct_roots=BTreeSet::new();let mut distinct_media=BTreeSet::new();
    for row in rows{
        b.charge(96,0)?;
        if row.as_object().is_none_or(|v|v.len()!=9+usize::from(subpixel)){return Err("E_BINDING: signed isolated layer descriptor".into());}
        let id=label(&row["backingId"])?;let front=label(&row["frontRegion"])?;
        let region=label(&row["region"])?;let occluder=label(&row["originalOccluder"])?;
        let artwork=digest(&row["artworkSha256"])?;
        let calibration=&row["independentCalibration"];
        let media=digest(&calibration["mediaSha256"])?;let root=label(&calibration["evidenceRoot"])?;
        if consensus.is_some()&&(!distinct_roots.insert(root)||!distinct_media.insert(media)){
            return Err("E_BINDING: overlapping backing views are aliases of the same original evidence".into());
        }
        let registration=calibration.get("registrationCalibration");
        if let Some(registration)=registration{
            b.charge(96,0)?;
            let side_root=label(&registration["evidenceRoot"])?;
            let side_digest=digest(&registration["mediaSha256"])?;
            let lattice=registration.get("sourceLattice");
            if !allow_registration||registration.as_object().is_none_or(|pin|pin.len()!=3+usize::from(lattice.is_some()))||side_root=="self"
                ||side_root==root||side_digest==media||side_digest==artwork||label(&registration["revision"])?=="self"{
                return Err("E_BINDING: separate immutable source registration calibration for raw planar backing".into());
            }
        }
        if calibration.as_object().is_none_or(|p|p.len()!=4+usize::from(registration.is_some()))
            ||calibration["partition"]!="protected-independent"
            ||root=="self"||label(&calibration["revision"])?=="self"
            ||media==artwork||front==region||region==occluder{
            return Err("E_BINDING: protected original isolated layer separate from the animated composite".into());
        }
        let coords=row["sourceRect"].as_array().filter(|v|v.len()==4).ok_or("E_BINDING: exact measured layer rectangle")?;
        let rect=[count(&coords[0])?,count(&coords[1])?,count(&coords[2])?,count(&coords[3])?];
        let channels=count(&row["channels"])?;
        if rect[2]==0||rect[3]==0||rect[0].checked_add(rect[2]).is_none_or(|r|r>width)
            ||rect[1].checked_add(rect[3]).is_none_or(|r|r>height)||!matches!(channels,3|4){
            return Err("E_BINDING: measured original layer rectangle and channels".into());
        }
        let samples=row["samples"].as_array().filter(|v|product(&[rect[2],rect[3],channels]).is_ok_and(|n|n==v.len()))
            .ok_or("E_BINDING: exact native source sample extent for isolated layer")?;
        total=total.checked_add(samples.len()).filter(|n|*n<=limit).ok_or("E_LIMIT: isolated layer sample grant")?;
        if let Some(lattice)=registration.and_then(|pin|pin.get("sourceLattice")){
            check_registered_source_lattice(lattice,rect,b)?;
        }
        for chunk in samples.chunks(256){b.charge(u64::try_from(chunk.len())?*8,0)?;for p in chunk{signed_unit(p)?;}}
        let tap_contrast=if subpixel{
            let sampling=&row["sampling"];
            let maximum=finite(&sampling["maximumTapPremultipliedDifference"])?;
            if sampling.as_object().is_none_or(|v|v.len()!=2)||sampling["mode"]!="bounded-premultiplied-bilinear/1"
                ||!(0. ..=2.).contains(&maximum){
                return Err("E_BINDING: signed isolated subpixel footprint contrast".into());
            }
            Some(maximum)
        }else{None};
        if result.insert(id,Backing{front,region,occluder,artwork,media,rect,channels,samples,tap_contrast}).is_some(){
            return Err("E_BINDING: unique independent layer observation".into());
        }
    }
    if consensus.is_some_and(|limits|result.len()<limits.minimum){
        return Err("E_BINDING: incomplete signed original backing consensus population".into());
    }
    Ok(result)
}
fn backing_color(observed:&Backing<'_>,point:[f64;2],opacity:f64,interpolate:bool,b:&mut Budget<'_>)->Result<Vec<Range>>{
    if interpolate{return observed.subpixel(point,opacity,b);}
    let mut values=observed.pixel([point[0]as usize,point[1]as usize])?;
    if observed.channels==4{
        values[3]=2.*(opacity*((values[3]+1.)/2.))-1.;
        if values[3]== -1.{return Err("E_BINDING: fully transparent backing was not independently sampled as a visible contributor".into());}
    }
    Ok(intervals(&values))
}
/// Compare independently registered original source rasters before using any
/// one to materialize the output. Checking all channels of all full native
/// taps (not merely the final filtered color) prevents cancelling differences.
fn verify_backing_views(observed:&[(&str,&Backing<'_>)],point:[f64;2],channels:usize,maximum:f64,
    b:&mut Budget<'_>)->Result<()>{
    let [x,y]=point.map(|v|v.floor()as usize);
    let include_x=usize::from(point[0]>x as f64);
    let include_y=usize::from(point[1]>y as f64);
    for dy in 0..=include_y{for dx in 0..=include_x{
        let mut min=[f64::INFINITY;4];let mut max=[f64::NEG_INFINITY;4];
        let mut first=None;let mut all_equal=true;
        for &(_,view) in observed{
            b.charge(96,0)?;
            let raw=view.pixel([x+dx,y+dy])?;
            if let Some(values)=&first{all_equal&=values==&raw;}else{first=Some(raw.clone());}
            let alpha=if channels==4{alpha_unit(Range::exact(raw[3]))}else{Range::exact(1.)};
            for ch in 0..channels{
                let value=if ch==3{alpha}else{Range::exact(raw[ch]).mul(alpha)};
                min[ch]=min[ch].min(value.low);max[ch]=max[ch].max(value.high);
            }
        }
        if !all_equal&&min[..channels].iter().zip(&max).any(|(&low,&high)|
            Range::exact(high).sub(Range::exact(low)).high>maximum){
            return Err("E_UNACCEPTED: independently reopened original layer views disagree at an actual source tap".into());
        }
    }}
    Ok(())
}
fn backing_sample(observations:&BTreeMap<&str,Backing<'_>>,proof:&Value,front:&Value,source:&str,channels:usize,
    subpixel:bool,stacked:bool,consensus:Option<BackingConsensus>,b:&mut Budget<'_>)->Result<(Vec<Range>,bool)>{
    if proof.as_object().is_none_or(|v|v.len()!=8+usize::from(subpixel)+usize::from(consensus.is_some()))||
        proof["noInterveningLayers"].as_bool()!=Some(!stacked)||front["usesGeneratedBackground"]!=false{
        return Err("E_BINDING: separately observed backing cannot reuse generated foreground paint or skip another layer".into());
    }
    let id=label(&proof["backingId"])?;
    let region=label(&proof["region"])?;let occluder=label(&proof["originalOccluder"])?;
    let foreground=label(&front["region"])?;
    let layer=count(&proof["currentLayer"])?;
    if layer>=count(&front["currentLayer"])?||layer>=count(&proof["originalCoverLayer"])?{
        return Err("E_BINDING: actual compositor layer ordering and originally hidden backing".into());
    }
    let xy=proof["sourceCoordinate"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: exact source lattice backing coordinate")?;
    let point=if subpixel{[finite(&xy[0])?,finite(&xy[1])?]}else{[count(&xy[0])? as f64,count(&xy[1])? as f64]};
    let interpolate=point.iter().any(|v|v.floor()!=*v);
    if subpixel&&proof["sampling"]!=if interpolate{"bounded-premultiplied-bilinear/1"}else{"exact-lattice"}{
        return Err("E_BINDING: actual backing sample filter differs from its original source coordinate".into());
    }
    let mut found=Vec::new();found.try_reserve_exact(consensus.map_or(1,|limits|limits.maximum))?;
    for (candidate,entry) in observations{
        b.charge(32,0)?;
        if entry.front==foreground&&entry.region==region&&entry.occluder==occluder&&entry.artwork==source
            &&entry.channels==channels&&entry.contains(point){
            if found.len()==consensus.map_or(1,|limits|limits.maximum){
                return Err("E_BINDING: ambiguous or over-budget independently observed lower layer coverage".into());
            }
            found.push((*candidate,entry));
        }
    }
    let (observed_id,observed)=*found.first().ok_or("E_BINDING: no exact independently observed source sample for lower layer")?;
    if id!=observed_id{return Err("E_BINDING: exact lower layer authority differs from compositor receipt".into());}
    let opacity=finite(&proof["surfaceOpacity"])?;
    if !(0. ..=1.).contains(&opacity)||opacity==0.||channels==3&&!stacked&&opacity!=1.{
        return Err("E_BINDING: actual effective lower layer opacity in its native channel model".into());
    }
    if let Some(limits)=consensus{
        let roster=proof["registeredBackingViews"].as_array().filter(|v|v.len()==found.len()&&v.len()>=limits.minimum)
            .ok_or("E_BINDING: complete actual independently registered backing roster per ray")?;
        for (claimed,&(actual,_)) in roster.iter().zip(&found){
            b.charge(16,0)?;
            if claimed.as_str()!=Some(actual){return Err("E_BINDING: registered original backing roster was substituted".into());}
        }
        verify_backing_views(&found,point,channels,limits.disagreement,b)?;
        for &(_,other) in &found[1..]{
            // Comparing raw taps cannot replace each original view's own
            // independently bounded subpixel eligibility.
            backing_color(other,point,opacity,interpolate,b)?;
        }
    }
    Ok((backing_color(observed,point,opacity,interpolate,b)?,interpolate))
}

struct RayCell<'a>{region:&'a str,layer:usize,points:[[f64;2];3],original:[[f64;2];3],flow:[f64;2],
    opacity:f64,pigment:usize,laws:Option<&'a [Value]>}
fn point(value:&Value)->Result<[f64;2]>{
    let v=value.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: independent planar ray coordinate")?;
    Ok([finite(&v[0])?,finite(&v[1])?])
}
fn triangle(value:&Value)->Result<[[f64;2];3]>{
    let v=value.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: independent planar ray triangle")?;
    Ok([point(&v[0])?,point(&v[1])?,point(&v[2])?])
}
fn ray_cells<'a>(rows:&'a [Value],b:&mut Budget<'_>)->Result<Vec<RayCell<'a>>>{
    let mut result=Vec::new();result.try_reserve_exact(rows.len())?;
    for row in rows{
        b.charge(96,0)?;
        let laws=row.get("pigmentLaws").map(|v|v.as_array().map(Vec::as_slice).ok_or("E_BINDING: actual held-out pigment laws")).transpose()?;
        if row.as_object().is_none_or(|v|v.len()!=7+usize::from(laws.is_some())){
            return Err("E_BINDING: complete actual solved planar ray cell".into());
        }
        let opacity=finite(&row["surfaceOpacity"])?;
        if !(0. ..=1.).contains(&opacity){return Err("E_BINDING: bounded actual ray opacity".into());}
        let pigment=count(&row["pigmentCount"])?;
        if laws.is_some_and(|laws|laws.len()!=pigment){return Err("E_BINDING: actual held-out source pigment count".into());}
        result.push(RayCell{region:label(&row["region"])?,layer:count(&row["layer"])?,points:triangle(&row["points"])?,
            original:triangle(&row["original"])?,flow:point(&row["flow"])?,opacity,pigment,laws});
    }
    Ok(result)
}
fn cross(a:[Range;2],z:[Range;2])->Range{a[0].mul(z[1]).sub(a[1].mul(z[0]))}
fn subtract(a:[f64;2],z:[f64;2])->[Range;2]{
    [0,1].map(|i|Range::exact(a[i]).sub(Range::exact(z[i])))
}
fn orient(points:[[f64;2];3],b:&mut Budget<'_>)->Result<Ordering>{
    b.charge(64,0)?;
    let value=cross(subtract(points[1],points[0]),subtract(points[2],points[0]));
    if value.low>0.{return Ok(Ordering::Greater);}
    if value.high<0.{return Ok(Ordering::Less);}
    // The projected raster may hit an exact shared edge. Use measured
    // dyadic predicates rather than treating a directed interval straddle
    // as foreground/background or guessing float epsilon incidence.
    let mut nested=crate::owned_inference::Budget::new(b.limits.memory_bytes.min(2<<20),b.limits.work.saturating_sub(b.work));
    let result=crate::native_geometry::orientation_2d(points,&mut nested,b.cancellation());
    b.record_observed(nested.work,0,false)?;
    result
}
impl RayCell<'_>{
    fn hit(&self,p:[f64;2],b:&mut Budget<'_>)->Result<bool>{
        b.charge(32,0)?;
        for axis in 0..2{
            let lo=self.points.iter().map(|q|q[axis]).fold(f64::INFINITY,f64::min);
            let hi=self.points.iter().map(|q|q[axis]).fold(f64::NEG_INFINITY,f64::max);
            if p[axis]<lo||p[axis]>hi{return Ok(false);}
        }
        let base=orient(self.points,b)?;
        if base==Ordering::Equal{return Err("E_BINDING: actual solved backing ray has a degenerate triangle".into());}
        for i in 0..3{
            let edge=orient([self.points[i],self.points[(i+1)%3],p],b)?;
            if edge!=Ordering::Equal&&edge!=base{return Ok(false);}
        }
        Ok(true)
    }
    fn inverse(&self,p:[f64;2],b:&mut Budget<'_>)->Result<[Range;2]>{
        b.charge(144,0)?;
        if self.points==self.original&&self.flow==[0.,0.]{return Ok(p.map(Range::exact));}
        let [a,z,q]=self.points;
        let ab=subtract(z,a);let ac=subtract(q,a);let ap=subtract(p,a);
        let area=cross(ab,ac);
        let v=cross(ap,ac).div(area);let w=cross(ab,ap).div(area);
        let weights=[Range::exact(1.).sub(v).sub(w),v,w];
        let result=[0,1].map(|i|(0..3).fold(Range::exact(0.),|sum,j|sum.add(weights[j].mul(Range::exact(self.original[j][i]))))
            .add(Range::exact(self.flow[i])));
        if result.iter().any(|r|!r.defined){return Err("E_NUMERIC: unresolved independent solved inverse ray position".into());}
        Ok(result)
    }
    fn check_inverse(&self,p:[f64;2],asserted:[f64;2],b:&mut Budget<'_>)->Result<()>{
        if self.inverse(p,b)?.into_iter().zip(asserted).any(|(bound,value)|!contains(bound,value)){
            return Err("E_BINDING: actual ordered backing sample is not at the solved inverse source coordinate".into());
        }
        Ok(())
    }
}
fn complete_ray<'r,'a>(cells:&'r [RayCell<'a>],pixel:[f64;2],count_limit:usize,b:&mut Budget<'_>)
    ->Result<BTreeMap<usize,&'r RayCell<'a>>>{
    let mut hits=BTreeMap::<usize,&RayCell<'_>>::new();
    for cell in cells{
        if !cell.hit(pixel,b)?{continue;}
        if let Some(first)=hits.get(&cell.layer){
            if first.region!=cell.region||first.opacity!=cell.opacity||first.pigment!=cell.pigment||first.laws!=cell.laws{
                return Err("E_BINDING: ambiguous independently reobserved actual artwork ray layer".into());
            }
            let trivial=first.flow==cell.flow&&((first.points==first.original&&cell.points==cell.original)
                ||(first.points==cell.points&&first.original==cell.original));
            if !trivial{
                // The ray-cell workspace already reserves this one serial
                // exact-geometry scratch bank alongside all retained layers.
                let mut nested=crate::owned_inference::Budget::new(2<<20,b.limits.work.saturating_sub(b.work));
                let agreement=crate::native_geometry::planar_inverse_maps_agree(pixel,
                    [first.points,cell.points],[first.original,cell.original],[first.flow,cell.flow],&mut nested,b.cancellation());
                b.record_observed(nested.work,0,false)?;
                if !agreement?{
                    return Err("E_BINDING: independently reobserved layer has inconsistent inverse material coordinates".into());
                }
            }
        }else{
            if hits.len()>=count_limit{return Err("E_UNACCEPTED: actual artwork ray contains excess independent layers".into());}
            hits.insert(cell.layer,cell);
        }
    }
    Ok(hits)
}
/// Only actual, separately custody-pinned original plate pixels are
/// present here. The captured fit/inference atlas and producer raster
/// receipts cannot supply missing samples to this independent observer.
struct OriginalCrop<'a>{region:&'a str,layer:usize,full:[usize;4],crop:Option<([usize;4],&'a [u8])>}
#[derive(Default)]
struct OriginalCropRoster<'a>{rays:BTreeMap<&'a str,Vec<OriginalCrop<'a>>>,roots:BTreeSet<&'a str>,media:BTreeSet<&'a str>}
fn scope_rect(value:&Value)->Result<[usize;4]>{
    let values=value.as_array().filter(|v|v.len()==4).ok_or("E_SCOPE: exact signed original crop extent")?;
    Ok([count(&values[0])?,count(&values[1])?,count(&values[2])?,count(&values[3])?])
}
fn original_pin<'a>(pin:&'a Value)->Result<(&'a str,&'a str)>{
    if pin.as_object().is_none_or(|v|v.len()!=3)||label(&pin["revision"])?=="self"||label(&pin["evidenceRoot"])?=="self"{
        return Err("E_BINDING: original held-out layer specimen needs distinct exact evidence custody".into());
    }
    Ok((label(&pin["evidenceRoot"])?,digest(&pin["mediaSha256"])?))
}
impl<'a> OriginalCropRoster<'a>{
    fn admit(value:Option<&'a Value>,source:&str,width:usize,height:usize,cap:StackLimits,b:&mut Budget<'_>)->Result<Self>{
        let mut result=Self::default();
        let Some(value)=value else{return Ok(result);};
        let scopes=value.as_array().filter(|v|!v.is_empty()&&v.len()<=64)
            .ok_or("E_SCOPE: bounded admitted held-out original layer roster")?;
        let mut active=false;
        for scope in scopes{
            b.charge(96,0)?;
            if digest(&scope["artworkSha256"])?!=source{continue;}
            if active||scope["schema"]!="asterion.native-heldout-original-layer-crops/1"{
                return Err("E_BINDING: unique original layer crop authority for the committed original".into());
            }
            active=true;
            let (root,media)=original_pin(&scope["sourceAuthority"])?;
            if media==source{return Err("E_BINDING: original crop calibration aliases its composite".into());}
            result.roots.insert(root);result.media.insert(media);
            let rays=scope["rays"].as_array().filter(|v|!v.is_empty()&&v.len()<=4096)
                .ok_or("E_SCOPE: actual separate original-layer ray crop population")?;
            for ray in rays{
                let id=label(&ray["id"])?;
                let rows=ray["planes"].as_array().filter(|v|v.len()>=2&&v.len()<=cap.layers+1)
                    .ok_or("E_SCOPE: complete held-out raw original ray layer population")?;
                let mut planes=Vec::new();planes.try_reserve_exact(rows.len())?;
                let mut last=None;let mut unique=BTreeSet::new();
                for row in rows{
                    b.charge(128,0)?;
                    let (root,pin)=original_pin(&row["sourceEvidence"])?;
                    if digest(&row["sourceSha256"])?!=pin||pin==source||pin==media||!unique.insert(pin){
                        return Err("E_BINDING: actual original crop source-plane custody or independence".into());
                    }
                    result.roots.insert(root);result.media.insert(pin);
                    let region=label(&row["region"])?;let layer=count(&row["layer"])?;
                    let full=scope_rect(&row["sourceRect"])?;
                    let [x,y,w,h]=full;
                    if last.is_some_and(|prior|prior>=layer)||w==0||h==0||x.checked_add(w).is_none_or(|v|v>width)
                        ||y.checked_add(h).is_none_or(|v|v>height){
                        return Err("E_SCOPE: ordered exact full original layer support bounds".into());
                    }
                    last=Some(layer);
                    let crop=if row["borrowVerifiedDisjointComposite"]==true{
                        if !row["rgbaHex"].is_null()||!row["availableRect"].is_null(){return Err("E_BINDING: borrowed original layer must not substitute a crop".into());}
                        None
                    }else{
                        let available=scope_rect(&row["availableRect"])?;
                        let [cx,cy,cw,ch]=available;
                        let raw=row["rgbaHex"].as_str().ok_or("E_BINDING: held-out byte-exact original plane crop")?.as_bytes();
                        if product(&[cw,ch,8])?!=raw.len()||cw>0&&ch>0&&(cx<x||cy<y||cx.checked_add(cw).is_none_or(|v|v>x+w)
                            ||cy.checked_add(ch).is_none_or(|v|v>y+h)){
                            return Err("E_BINDING: actual sampled bytes and signed original footprint agree".into());
                        }
                        Some((available,raw))
                    };
                    planes.push(OriginalCrop{region,layer,full,crop});
                }
                if result.rays.insert(id,planes).is_some(){return Err("E_BINDING: duplicate independently observed source ray".into());}
            }
        }
        Ok(result)
    }
}
fn crop_nibble(value:u8)->Result<u8>{
    match value{
        b'0'..=b'9'=>Ok(value-b'0'),b'a'..=b'f'=>Ok(value-b'a'+10),
        _=>Err("E_BINDING: exact source-layer crop byte".into()),
    }
}
const ZERO:Range=Range{low:0.,high:0.,defined:true};
const ONE:Range=Range{low:1.,high:1.,defined:true};
fn unit_range(value:Range)->Range{if value.defined{Range::interval(value.low.max(0.),value.high.min(1.))}else{value}}
fn signed_range(value:Range)->Range{if value.defined{Range::interval(value.low.max(-1.),value.high.min(1.))}else{value}}
fn unit_complement(value:Range)->Range{
    if value.low==value.high&&matches!(value.low,0.|1.){Range::exact(1.-value.low)}else{unit_range(ONE.sub(value))}
}
fn sample_fraction(value:Range,base:isize)->Range{
    let low=value.low.max(base as f64);let high=value.high.min((base+1)as f64);
    if low==high&&(low==base as f64||low==(base+1)as f64){Range::exact(low-base as f64)}
    else{unit_range(Range::interval(low,high).sub(Range::exact(base as f64)))}
}
impl OriginalCrop<'_>{
    fn tap(&self,p:[isize;2],original:&OriginalBacking<'_,'_>,b:&mut Budget<'_>)->Result<[Range;4]>{
        b.charge(64,0)?;
        let [x0,y0,w,h]=self.full;
        let [Ok(x),Ok(y)]=p.map(usize::try_from)else{return Ok([ZERO;4]);};
        if x<x0||y<y0||x>=x0+w||y>=y0+h{return Ok([ZERO;4]);}
        let rgba=if let Some(([cx,cy,cw,ch],bytes))=self.crop{
            if x<cx||y<cy||x>=cx+cw||y>=cy+ch{return Err("E_EVIDENCE: independently observed material crop does not cover the actual inverse tap".into());}
            let start=((y-cy)*cw+x-cx)*8;
            let mut raw=[0_u8;4];
            for (k,v) in raw.iter_mut().enumerate(){*v=(crop_nibble(bytes[start+2*k])?<<4)|crop_nibble(bytes[start+2*k+1])?;}
            let unit=|v:u8|match v{0=>ZERO,255=>ONE,_=>unit_range(Range::exact(f64::from(v)).div(Range::exact(255.)))};
            std::array::from_fn(|i|if i==3{unit(raw[i])}else{signed_range(unit(raw[i]).mul(Range::exact(2.)).sub(ONE))})
        }else{
            // The independently acquired source layer is a complete
            // verified disjoint cutout, so its retained composite's exact
            // source pixel can be borrowed only under unique ray ownership.
            let ray=complete_ray(original.cells,[x as f64,y as f64],original.cells.len(),b)?;
            if ray.is_empty()||ray.len()==1&&!ray.get(&self.layer).is_some_and(|r|r.region==self.region){
                return Ok([ZERO;4]);
            }
            let hit=ray.get(&self.layer).ok_or("E_BINDING: actual disjoint original crop ownership")?;
            if ray.len()!=1||hit.region!=self.region||hit.opacity!=1.||hit.pigment!=0{
                return Err("E_BINDING: flattened original tap is not an isolated measured layer".into());
            }
            let plane=product(&[original.width,original.height])?;
            let at=y*original.width+x;
            let value=|k|signed_unit(&original.values[k*plane+at]).map(Range::exact);
            [value(0)?,value(1)?,value(2)?,alpha_unit(value(3)?)]
        };
        Ok([rgba[0].mul(rgba[3]),rgba[1].mul(rgba[3]),rgba[2].mul(rgba[3]),rgba[3]])
    }
    fn sample(&self,point:[Range;2],original:&OriginalBacking<'_,'_>,b:&mut Budget<'_>)->Result<[Range;4]>{
        let [x,y]=point;
        if !x.defined||!y.defined||x.low< -2.||y.low< -2.||x.high>original.width as f64+1.||y.high>original.height as f64+1.{
            return Err("E_SCOPE: directed independently loaded original material address".into());
        }
        let [x0,y0]=[x.low.floor()as isize,y.low.floor()as isize];
        let [x1,y1]=[x.high.floor()as isize,y.high.floor()as isize];
        if x1-x0>2||y1-y0>2{return Err("E_SCOPE: conditioned independently held-out filter uncertainty".into());}
        let mut output:Option<[Range;4]>=None;
        for py in y0..=y1{for px in x0..=x1{
            let u=sample_fraction(x,px);let v=sample_fraction(y,py);
            let uw=[unit_complement(u),u];let vw=[unit_complement(v),v];
            let mut sum=[ZERO;4];let mut opaque=true;
            for dy in 0..2{for dx in 0..2{
                let weight=uw[dx].mul(vw[dy]);
                if weight.high<=0.{continue;}
                let tap=self.tap([px+dx as isize,py+dy as isize],original,b)?;
                opaque&=tap[3].low==1.&&tap[3].high==1.;
                for k in 0..4{sum[k]=sum[k].add(weight.mul(tap[k]));}
            }}
            sum[3]=if opaque{ONE}else{unit_range(sum[3])};
            if sum.iter().any(|v|!v.defined){return Err("E_NUMERIC: original plate interval sampling".into());}
            output=Some(if let Some(prev)=output{
                std::array::from_fn(|i|Range::interval(prev[i].low.min(sum[i].low),prev[i].high.max(sum[i].high)))
            }else{sum});
        }}
        output.ok_or_else(||"E_EVIDENCE: original material sample has no certified address".into())
    }
}
struct OriginalBacking<'r,'a>{cells:&'r [RayCell<'a>],values:&'r [Value],width:usize,height:usize}

impl OriginalBacking<'_, '_>{
    fn taps(&self,hit:&RayCell<'_>,asserted:[f64;2],pixel:[f64;2],b:&mut Budget<'_>)
        ->Result<([(usize,usize,Range);4],bool)>{

        let mut coordinate=hit.inverse(pixel,b)?;
        if coordinate.iter().zip(asserted).any(|(&r,v)|!contains(r,v)){
            return Err("E_BINDING: backing footprint differs from independently solved inverse coordinates".into());
        }
        if coordinate.iter().any(|r|r.low!=r.high&&r.low.floor()!=r.high.floor()){
            // An exact lattice boundary is admissible, even if directed
            // floating arithmetic straddled it. Otherwise no one bilinear
            // cell covers all possible source tap addresses.
            let mut nested=crate::owned_inference::Budget::new(2<<20,b.limits.work.saturating_sub(b.work));
            let exact=crate::native_geometry::planar_inverse_maps_agree(pixel,[hit.points,hit.points],
                [hit.original,[asserted;3]],[hit.flow,[0.;2]],&mut nested,b.cancellation());
            b.record_observed(nested.work,0,false)?;
            if !exact?{return Err("E_UNACCEPTED: ambiguous independent original bilinear support".into());}
            coordinate=asserted.map(Range::exact);
        }
        let dimensions=[self.width,self.height];
        if coordinate.iter().zip(dimensions).any(|(r,n)|!r.defined||r.low<0.||r.high>(n-1)as f64){
            return Err("E_BINDING: actual original footprint escapes the independently observed canvas".into());
        }
        let base=coordinate.map(|r|r.low.floor()as usize);
        let one=Range::exact(1.);let zero=Range::exact(0.);
        let frac=[0,1].map(|i|{
            if coordinate[i].low==base[i]as f64&&coordinate[i].high==base[i]as f64{return zero;}
            let delta=coordinate[i].sub(Range::exact(base[i]as f64));
            Range::interval(delta.low.max(0.),delta.high.min(1.))
        });

        let mut taps=[(0usize,0usize,zero);4];
        for (i,(dy,dx)) in [(0usize,0usize),(0,1),(1,0),(1,1)].into_iter().enumerate(){
            b.charge(96,0)?;
            let weight=(if dx==0{one.sub(frac[0])}else{frac[0]}).mul(if dy==0{one.sub(frac[1])}else{frac[1]});
            if !weight.defined{return Err("E_UNACCEPTED: invalid directed original backing weight".into());}
            taps[i]=((base[0]+dx).min(self.width-1),(base[1]+dy).min(self.height-1),weight);
        }
        Ok((taps,coordinate.iter().any(|r|r.low.fract()!=0.||r.low!=r.high)))
    }
    fn check_hidden_footprint(&self,hit:&RayCell<'_>,row:&Value,pixel:[f64;2],b:&mut Budget<'_>)->Result<()>{
        let cover_region=label(&row["originalOccluder"])?;
        let cover_layer=count(&row["originalCoverLayer"])?;
        let (taps,_)=self.taps(hit,point(&row["sourceCoordinate"])?,pixel,b)?;
        for (x,y,weight) in taps{
            if weight.high<=0.{continue;}
            let mut ray=complete_ray(self.cells,[x as f64,y as f64],self.cells.len(),b)?;
            ray.retain(|_,cell|cell.opacity>0.);
            let cover=ray.pop_last().map(|(_,cell)|cell).ok_or("E_BINDING: signed hidden material has no actual original occluder")?;
            if cover.region!=cover_region||cover.layer!=cover_layer||cover.opacity!=1.||
                !ray.get(&hit.layer).is_some_and(|cell|cell.region==hit.region){
                return Err("E_BINDING: original hidden footprint and retained cover differ at a positive material tap".into());
            }
        }
        Ok(())
    }
    /// Reopen real author-owned original pixels through the static material
    /// charts. A visible current layer alone cannot certify that its original
    /// interpolation footprint isolates the same material.
    fn sample(&self,hit:&RayCell<'_>,row:&Value,pixel:[f64;2],channels:usize,b:&mut Budget<'_>)->Result<(Vec<Range>,bool)>{
        if row.as_object().is_none_or(|v|v.len()!=5)||row["sourceKind"]!="visible-original-footprint"{
            return Err("E_BINDING: exact source-observed moved backing witness".into());
        }
        let (taps,interpolated)=self.taps(hit,point(&row["sourceCoordinate"])?,pixel,b)?;
        let one=Range::exact(1.);let zero=Range::exact(0.);
        let mut premult=[zero;3];let mut alpha=zero;let mut opaque=true;
        let plane=product(&[self.width,self.height])?;
        for (x,y,weight) in taps{
            b.charge(96,0)?;
            if weight.high<=0.{continue;}
            let mut ray=complete_ray(self.cells,[x as f64,y as f64],self.cells.len(),b)?;
            ray.retain(|_,cell|cell.opacity>0.);
            let source=ray.pop_last().map(|(_,cell)|cell).ok_or("E_BINDING: no independently visible original layer at positive filter tap")?;
            if !ray.is_empty()||source.region!=hit.region||source.layer!=hit.layer||source.opacity!=1.||
                source.pigment!=0||source.points!=source.original||source.flow!=[0.;2]{
                return Err("E_BINDING: original backing tap does not isolate the mapped native material".into());
            }
            let index=y*self.width+x;
            let source_alpha=if channels==4{alpha_unit(Range::exact(signed_unit(&self.values[3*plane+index])?))}else{one};
            opaque&=source_alpha.low==1.;
            let visible=weight.mul(source_alpha);
            for (ch,channel) in premult.iter_mut().enumerate(){
                *channel=channel.add(visible.mul(Range::exact(signed_unit(&self.values[ch*plane+index])?)));
            }
            alpha=alpha.add(visible);
        }
        if opaque{alpha=one;}
        if !alpha.defined||alpha.low<=0.{
            return Err("E_UNACCEPTED: no bounded positive alpha in actual original backing footprint".into());
        }
        let mut rgba=Vec::with_capacity(channels);
        for value in premult{
            let value=value.div(alpha);
            if !value.defined{return Err("E_UNACCEPTED: unresolved material color on actual isolated original footprint".into());}
            rgba.push(Range::interval(value.low.max(-1.),value.high.min(1.)));
        }
        if channels==4{
            let a=if opaque&&hit.opacity==1.{one}else{alpha.mul(Range::exact(hit.opacity)).mul(Range::exact(2.)).sub(one)};
            rgba.push(Range::interval(a.low.max(-1.),a.high.min(1.)));
        }
        Ok((rgba,interpolated))
    }
}
struct VerifiedStack{color:Vec<Range>,layers:Vec<(Range,bool)>,original_members:usize,masked_members:usize}
fn backing_stack(observations:&BTreeMap<&str,Backing<'_>>,proof:&Value,front:&Value,source:&str,channels:usize,
    cells:&[RayCell<'_>],pixel:[f64;2],authority:StackLimits,original:Option<&OriginalBacking<'_,'_>>,
    consensus:Option<BackingConsensus>,b:&mut Budget<'_>)->Result<VerifiedStack>{
    let layers=proof.as_array().filter(|p|!p.is_empty()&&p.len()<=authority.layers)
        .ok_or("E_LIMIT: exact bounded backing stack population")?;
    // Validate the full geometry, then select actual positive-opacity
    // contributions; transparent charts are not independently painted layers.
    let mut hits=complete_ray(cells,pixel,cells.len(),b)?;
    hits.retain(|_,hit|hit.opacity>0.);
    let (_,nearest)=hits.pop_last().ok_or("E_BINDING: no actual visible foreground ray intersection")?;
    let masked_members=hits.len().checked_sub(layers.len())
        .filter(|&count|count==0||original.is_some()).ok_or("E_BINDING: exact ordered backing ray suffix population")?;
    if nearest.region!=label(&front["region"])?||nearest.layer!=count(&front["currentLayer"])?
        ||nearest.opacity!=finite(&front["surfaceOpacity"])?||nearest.pigment!=count(&front["pigmentOperationCount"])?{
        return Err("E_BINDING: full actual ray incidence, foreground and backing population".into());
    }
    nearest.check_inverse(pixel,point(&front["sourceCoordinate"])?,b)?;
    let one=Range::exact(1.);let zero=Range::exact(0.);let mut coverage=zero;let mut colors=[zero;3];
    let mut seen=BTreeSet::new();let mut proofs=Vec::with_capacity(layers.len());let mut rgb_closed=false;let mut original_members=0usize;
    for (proof_index,((depth,hit),row)) in hits.into_iter().skip(masked_members).zip(layers).enumerate(){
        b.charge(192,0)?;
        if depth!=count(&row["currentLayer"])?||hit.region!=label(&row["region"])?||
            hit.opacity!=finite(&row["surfaceOpacity"])?||hit.pigment!=0{
            return Err("E_BINDING: ordered backing does not match an actual lower ray hit".into());
        }
        hit.check_inverse(pixel,point(&row["sourceCoordinate"])?,b)?;
        let (rgba,interpolated)=if row["sourceKind"]=="visible-original-footprint"{
            let source=original.ok_or("E_SCOPE: signed mixed original and measured backing policy")?;
            let result=source.sample(hit,row,pixel,channels,b)?;
            original_members+=1;result
        }else{
            if let Some(original)=original{original.check_hidden_footprint(hit,row,pixel,b)?;}
            let result=backing_sample(observations,row,front,source,channels,true,true,consensus,b)?;
            let id=label(&row["backingId"])?;
            let media=observations.get(id).ok_or("E_BINDING: independent lower backing observation")?.media;
            if !seen.insert(media){return Err("E_BINDING: distinct backing ray members need separate protected layer evidence".into());}
            result
        };
        let a=if channels==4{alpha_unit(rgba[3])}else{Range::exact(hit.opacity)};
        if proof_index==0&&masked_members>0&&a.low!=1.{
            return Err("E_UNACCEPTED: omitted deeper geometry is not behind a proved opaque backing".into());
        }
        rgb_closed|=a.low==1.;
        let remain=one.sub(a);
        for ch in 0..3{colors[ch]=a.mul(rgba[ch]).add(remain.mul(colors[ch]));}
        coverage=a.add(remain.mul(coverage));
        proofs.push((a,interpolated));
    }
    if channels==3&&!rgb_closed{
        return Err("E_UNACCEPTED: measured RGB backing stack still transmits past every independent layer".into());
    }
    if !coverage.defined||coverage.low<=0.{return Err("E_UNACCEPTED: no independently observed stacked backing coverage".into());}
    let mut color=Vec::with_capacity(channels);
    for val in colors{
        let val=val.div(coverage);
        if !val.defined{return Err("E_NUMERIC: directed stacked premultiplied color".into());}
        color.push(Range::interval(val.low.max(-1.),val.high.min(1.)));
    }
    if channels==4{color.push(coverage.mul(Range::exact(2.)).sub(one));}
    Ok(VerifiedStack{color,layers:proofs,original_members,masked_members})
}

struct HeldOutLayer<'a>{depth:usize,region:&'a str,coordinate:[f64;2],error:f64,opacity:[f64;2]}
struct HeldOutRay<'a>{id:&'a str,pixel:[usize;2],layers:Vec<HeldOutLayer<'a>>,require_stack:bool}
#[derive(Default)]
struct HeldOutRays<'a>{by_frame:BTreeMap<usize,Vec<HeldOutRay<'a>>>,applicable:usize}
#[derive(Default)]
struct HeldOutReceipt{rays:usize,layers:usize,stack_rays:usize,original_stack_rays:usize,largest:f64}
fn exact_delay(value:&Value)->Result<crate::operative::contracts::Rational>{
    let clock:crate::operative::contracts::Rational=serde_json::from_value(value.clone())?;
    clock.validate()?;
    if clock.numerator<=0{return Err("E_CLOCK: positive reduced held-out solved artwork frame duration".into());}
    Ok(clock)
}
impl<'a> HeldOutRays<'a>{
    #[cfg(test)]
    fn enrolled(policy:&'a Value,input:&Value,source:&str,width:usize,height:usize,stack:StackLimits,
        b:&mut Budget<'_>)->Result<Self>{
        Self::with_crops(policy,input,source,width,height,stack,&OriginalCropRoster::default(),b)
    }
    fn with_crops(policy:&'a Value,input:&Value,source:&str,width:usize,height:usize,stack:StackLimits,
        originals:&OriginalCropRoster<'_>,b:&mut Budget<'_>)->Result<Self>{
        let rows=policy["heldOutRayTraces"].as_array().filter(|v|!v.is_empty()&&v.len()<=4096)
            .ok_or("E_SCOPE: signed independent held-out artwork rays")?;
        let clock=&input["sequenceClock"];
        if clock.as_object().is_none_or(|v|v.len()!=2){return Err("E_CLOCK: actual committed held-out ray sequence clock".into());}
        let delay=exact_delay(&clock["frameDelay"])?;let total=count(&clock["totalFrames"])?;
        if total==0{return Err("E_CLOCK: actual nonempty held-out ray sequence".into());}
        let mut unique=BTreeSet::new();let mut result=Self::default();let mut fitting=BTreeSet::new();
        for key in ["coordinateCharts","isolatedBackings"]{
            for row in policy[key].as_array().ok_or("E_SCOPE: admitted isolated/fit policy population")?{
                b.charge(32,0)?;
                let pin=&row["independentCalibration"];
                fitting.insert((label(&pin["evidenceRoot"])?,digest(&pin["mediaSha256"])?));
                if let Some(registration)=pin.get("registrationCalibration"){
                    b.charge(32,0)?;
                    fitting.insert((label(&registration["evidenceRoot"])?,digest(&registration["mediaSha256"])?));
                }
            }
        }
        if let Some(pins)=policy.get("inferredMaterialViewPins"){
            for pin in pins.as_array().ok_or("E_SCOPE: inferred material view provenance")?{
                b.charge(96,0)?;
                if pin.as_object().is_none_or(|row|row.len()!=3)||label(&pin["revision"])?=="self"
                    ||label(&pin["evidenceRoot"])?=="self"{
                    return Err("E_BINDING: exact independent raw paint validation or construction pin".into());
                }
                fitting.insert((label(&pin["evidenceRoot"])?,digest(&pin["mediaSha256"])?));
            }
        }
        let fitting_roots=fitting.iter().map(|r|r.0).collect::<BTreeSet<_>>();
        let fitting_media=fitting.iter().map(|r|r.1).collect::<BTreeSet<_>>();
        for row in rows{
            b.charge(128,0)?;
            let id=label(&row["id"])?;
            if row.as_object().is_none_or(|v|v.len()!=9)||!unique.insert(id) {
                return Err("E_SCOPE: unique exact held-out ray identity".into());
            }
            let artwork=digest(&row["artworkSha256"])?;
            let pin=&row["independentCalibration"];
            let root=label(&pin["evidenceRoot"])?;let media=digest(&pin["mediaSha256"])?;
            if pin.as_object().is_none_or(|v|v.len()!=4)||pin["partition"]!="protected-independent"||
                label(&pin["revision"])?=="self"||root=="self"||media==artwork||fitting_roots.contains(root)||fitting_media.contains(media)
                ||originals.roots.contains(root)||originals.media.contains(media){
                return Err("E_BINDING: held-out artwork ray shares original or input calibration provenance".into());
            }
            let on_clock=exact_delay(&row["frameDelay"])?;
            let length=count(&row["totalFrames"])?;let frame=count(&row["frame"])?;
            let xy=row["pixel"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: held-out pixel identity")?;
            let pixel=[count(&xy[0])?,count(&xy[1])?];
            let require_stack=row["requireVerifiedStack"].as_bool().ok_or("E_BINDING: held-out stack coverage obligation")?;
            if length==0||frame>=length||pixel[0]>=width||pixel[1]>=height{
                return Err("E_BINDING: actual held-out clock or raster extent".into());
            }
            let layer_rows=row["layers"].as_array().filter(|v|!v.is_empty()&&v.len()<=stack.layers+1&&(!require_stack||v.len()>=2))
                .ok_or("E_SCOPE: complete held-out artwork material ray layer order")?;
            let mut last=None;let mut layers=Vec::with_capacity(layer_rows.len());
            for layer in layer_rows{
                b.charge(72,0)?;
                if layer.as_object().is_none_or(|v|v.len()!=5){return Err("E_BINDING: complete held-out layer position".into());}
                let depth=count(&layer["layer"])?;
                let region=label(&layer["region"])?;
                let coordinate=point(&layer["materialCoordinate"])?;
                let error=finite(&layer["maximumSourceCoordinateError"])?;
                let opacity=point(&layer["opacityInterval"])?;
                if last.is_some_and(|p|p>=depth)||coordinate[0]<0.||coordinate[0]>(width-1)as f64
                    ||coordinate[1]<0.||coordinate[1]>(height-1)as f64||error<0.||error>width.max(height)as f64||
                    opacity[0]<0.||opacity[1]>1.||opacity[0]>opacity[1]{
                    return Err("E_BINDING: signed held-out material identity and observation bounds".into());
                }
                last=Some(depth);
                layers.push(HeldOutLayer{depth,region,coordinate,error,opacity});
            }
            if artwork==source&&on_clock==delay&&length==total{
                result.applicable+=1;
                result.by_frame.entry(frame).or_default().push(HeldOutRay{id,pixel,layers,require_stack});
            }
        }
        Ok(result)
    }
    fn completed_count(&self,next:usize)->usize{
        self.by_frame.range(..next).map(|(_,rows)|rows.len()).sum()
    }
    fn check_frame(&self,frame:usize,geometry:&[RayCell<'_>],visible_stacks:&BTreeSet<usize>,width:usize,
        source_crops:&OriginalCropRoster<'_>,original:Option<&OriginalBacking<'_,'_>>,raster:&[Value],frames:usize,local:usize,
        limits:Option<CompositeLimits>,difference:f64,output:&mut HeldOutReceipt,b:&mut Budget<'_>)->Result<()>{
        let Some(rays)=self.by_frame.get(&frame)else{return Ok(());};
        for ray in rays{
            b.charge(96,0)?;
            let pixel=ray.pixel.map(|x|x as f64);
            let actual=complete_ray(geometry,pixel,ray.layers.len(),b)?;
            if actual.len()!=ray.layers.len(){
                return Err("E_UNACCEPTED: solved artwork omits a held-out measured layer at the actual ray".into());
            }
            for ((depth,hit),expected) in actual.iter().zip(&ray.layers){
                if *depth!=expected.depth||hit.region!=expected.region||hit.opacity<expected.opacity[0]||hit.opacity>expected.opacity[1]{
                    return Err("E_UNACCEPTED: actual solved artwork contradicts held-out layer order, role or opacity".into());
                }
                let inverse=hit.inverse(pixel,b)?;
                for (observed,reference) in inverse.into_iter().zip(expected.coordinate){
                    let difference=observed.sub(Range::exact(reference));
                    let upper=difference.low.abs().max(difference.high.abs());
                    if !difference.defined||upper>expected.error{
                        return Err("E_UNACCEPTED: actual solved artwork inverse correspondence contradicts held-out material observation".into());
                    }
                    output.largest=output.largest.max(upper);
                }
                output.layers+=1;
            }
            if ray.require_stack{
                let index=ray.pixel[1]*width+ray.pixel[0];
                if let Some(crops)=source_crops.rays.get(ray.id){
                    let original=original.ok_or("E_BINDING: original held-out source crops need actual original geometry and media")?;
                    let limits=limits.ok_or("E_SCOPE: original crop stack requires independently enrolled appearance tolerance")?;
                    let plane=product(&[original.width,original.height])?;
                    let actual_rgba=[0,1,2,3].map(|k|&raster[(k*frames+local)*plane+index]);
                    verify_original_crop_composite(crops,&actual,pixel,index,original,actual_rgba,limits,difference,b)?;
                    output.original_stack_rays+=1;
                }else if !visible_stacks.contains(&index){
                    return Err("E_UNACCEPTED: held-out required hidden-layer stack lacks a verified actual committed composite".into());
                }
                output.stack_rays+=1;
            }
            output.rays+=1;
        }
        Ok(())
    }
}

fn signed_unit(v:&Value)->Result<f64>{
    let v=finite(v)?;
    if !(-1. ..=1.).contains(&v){return Err("E_BINDING: signed-unit committed artwork raster".into());}
    Ok(v)
}
// Verify an independent real fractional power without trusting the
// approximation used by the forward renderer. libm only proposes the
// center of a bracket; directed integer powers authorize both ends.
fn integer_power(base:Range,mut n:u32)->Range{
    let mut out=Range::exact(1.);let mut factor=base;
    while n!=0{
        if n&1!=0{out=out.mul(factor);}
        n>>=1;
        if n!=0{factor=factor.square();}
    }out
}
fn fractional_point(value:f64,numerator:u32,denominator:u32)->Result<Range>{
    if value==0.||value==1.{return Ok(Range::exact(value));}
    if value<0.||!value.is_finite(){return Err("E_NUMERIC: valid independent sRGB fractional domain".into());}
    let target=integer_power(Range::exact(value),numerator);
    let guess=libm::pow(value,numerator as f64/denominator as f64);
    let epsilon=2f64.powi(-40);
    let low=(guess-epsilon).max(0.);let high=guess+epsilon;
    if target.defined&&integer_power(Range::exact(low),denominator).high<=target.low&&
        integer_power(Range::exact(high),denominator).low>=target.high{
        return Ok(Range::interval(low,high));
    }
    Err("E_NUMERIC: could not independently certify sRGB fractional power".into())
}
fn fractional(value:Range,numerator:u32,denominator:u32)->Result<Range>{
    if !value.defined{return Err("E_NUMERIC: actual interval sRGB transfer".into());}
    let lo=fractional_point(value.low,numerator,denominator)?;
    let hi=fractional_point(value.high,numerator,denominator)?;
    Ok(Range::interval(lo.low,hi.high))
}
// Decode/encode over split domains: the two standard approximations are
// not assumed to be exactly joined at either breakpoint.
fn transfer(value:Range,encode:bool)->Result<Range>{
    if !value.defined{return Err("E_NUMERIC: actual interval sRGB transfer".into());}
    let knee=if encode{0.0031308}else{0.04045};
    let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;
    if value.low<=knee{
        let side=Range::interval(value.low,value.high.min(knee));
        let out=if encode{side.mul(Range::exact(12.92))}else{side.div(Range::exact(12.92))};
        low=low.min(out.low);high=high.max(out.high);
    }
    if value.high>knee{
        // Include the limit from above when the interval crosses the knee.
        let side=Range::interval(value.low.max(knee),value.high);
        let offset=Range::exact(0.055);let scale=Range::exact(1.055);
        let out=if encode{fractional(side,5,12)?.mul(scale).sub(offset)}
            else{fractional(side.add(offset).div(scale),12,5)?};
        low=low.min(out.low);high=high.max(out.high);
    }
    Ok(Range::interval(low,high))
}
struct LinearChannel{
    coefficient:Range,additive:bool,clamp:bool,shared:bool,background:Range,
    front:Range,back:Range,out:Range,error:Range,
}
impl LinearChannel{
    fn rendered(&self,source:Range)->Result<Range>{
        let one=Range::exact(1.);let two=Range::exact(2.);
        let unit=source.add(one).div(two);
        let decoded=transfer(Range::interval(unit.low.max(0.),unit.high.min(1.)),false)?;
        let adjusted=if self.additive{decoded.add(self.coefficient)}else{decoded.mul(self.coefficient)};
        if !adjusted.defined{return Err("E_NUMERIC: independent linear-light pigment domain".into());}
        // With a reject boundary, any source in an entirely out-of-domain
        // cell is inadmissible. Mixed boundary cells retain their valid subset.
        if !self.clamp&&(adjusted.high<0.||adjusted.low>1.){return Ok(Range::interval(1.,-1.));}
        let adjusted=Range::interval(adjusted.low.clamp(0.,1.),adjusted.high.clamp(0.,1.));
        let foreground=transfer(adjusted,true)?.mul(two).sub(one);
        let background=if self.shared{source}else{self.background};
        let composed=self.front.mul(foreground).add(self.back.mul(background)).div(self.out);
        if !composed.defined{return Err("E_NUMERIC: independent linear-light composite".into());}
        Ok(composed.add(self.error))
    }
    fn observe(&self,observed:f64,maximum:f64,nodes:usize,b:&mut Budget<'_>)->Result<Option<Range>>{
        scalar_preimage(|cell|self.rendered(cell),observed,maximum,nodes,2048,b)
    }
}
/// Bound all scalar source values consistent with a directed output. Split
/// both branches: shared backgrounds, clipping and discrete sRGB knees do
/// not justify assuming a single root. Width and exhaustion are distinct
/// from a proof that the producer's selected value was uniquely visible.
fn scalar_preimage(rendered:impl Fn(Range)->Result<Range>,observed:f64,maximum:f64,nodes:usize,work:u64,
    b:&mut Budget<'_>)->Result<Option<Range>>{
    let mut stack=Vec::with_capacity(65);
    stack.push(Range::interval(-1.,1.));
    let mut answer:Option<Range>=None;let mut evaluated=0;
    while let Some(cell)=stack.pop(){
        if evaluated==nodes{return Ok(None);}
        evaluated+=1;
        b.charge(work,0)?;
        if !contains(rendered(cell)?,observed){continue;}
        let width=cell.sub(Range::exact(cell.low)).high;
        if width<=maximum*0.25{
            let hull=match answer{Some(r)=>Range::interval(r.low.min(cell.low),r.high.max(cell.high)),None=>cell};
            if hull.sub(Range::exact(hull.low)).high>maximum{return Ok(None);}
            answer=Some(hull);
            continue;
        }
        let mid=cell.low+(cell.high-cell.low)*0.5;
        if mid<=cell.low||mid>=cell.high||stack.len()>=63{return Ok(None);}
        stack.push(Range::interval(mid,cell.high));stack.push(Range::interval(cell.low,mid));
    }
    Ok(answer)
}
fn alpha_unit(signed:Range)->Range{
    if signed.low==signed.high{
        if signed.low== -1.{return Range::exact(0.);}
        if signed.low==1.{return Range::exact(1.);}
    }
    let unit=signed.add(Range::exact(1.)).div(Range::exact(2.));
    Range::interval(unit.low.max(0.),unit.high.min(1.))
}
#[derive(Clone,Copy)]
struct AlphaMix{front:Range,back:Range,out:Range}
fn alpha_mix(opacity:f64,source:Range,background:Range)->AlphaMix{
    let front=Range::exact(opacity).mul(source);
    let back=Range::exact(1.).sub(front).mul(background);
    AlphaMix{front,back,out:front.add(back)}
}
fn source_alpha_from_output(opacity:f64,shared:bool,original_background:Range,observed:f64,limits:CompositeLimits,
    b:&mut Budget<'_>)->Result<Option<Range>>{
    let Some(nodes)=limits.alpha_nodes else{return Ok(None);};
    // An independently opaque backdrop hides source alpha regardless of
    // foreground alpha. Do not copy the candidate alpha as an observation.
    if !shared&&(opacity==0.||original_background.low==1.){return Ok(None);}
    // Keep room for propagation of the alpha interval into the three
    // independently recovered color channels.
    scalar_preimage(|source|{
        let unit=alpha_unit(source);
        let mix=alpha_mix(opacity,unit,if shared{unit}else{original_background});
        if !mix.out.defined{return Err("E_NUMERIC: directed RGBA alpha observation".into());}
        Ok(mix.out.mul(Range::exact(2.)).sub(Range::exact(1.)))
    },observed,limits.uncertainty*0.0625,nodes,128,b)
}
fn heldout_pigment(rgb:Range,laws:&[Value],channel:usize,limits:CompositeLimits,b:&mut Budget<'_>)->Result<Range>{
    if laws.is_empty(){return Ok(rgb);}
    if laws.len()>limits.laws{return Err("E_LIMIT: held-out original color law population".into());}
    let first=&laws[0];
    let op=first["operator"].as_str().ok_or("E_BINDING: original held-out pigment operator")?;
    let linear=first["units"]=="linear-rgb";
    let additive=op=="add";
    if !matches!(op,"add"|"multiply")||(linear&&limits.linear.is_none())
        ||!(linear||first["units"]=="srgb-unit")||!matches!(first["boundary"].as_str(),Some("clamp"|"reject")){
        return Err("E_BINDING: independently supported original held-out pigment law".into());
    }
    let mut coefficient=if additive{ZERO}else{ONE};
    for law in laws{
        b.charge(96,0)?;
        if law["operator"]!=first["operator"]||law["units"]!=first["units"]||law["boundary"]!=first["boundary"]
            ||laws.len()>1&&law["composition"]!=if additive{"additive"}else{"multiplicative"}{
            return Err("E_BINDING: exact ordered compatible source pigment law".into());
        }
        let row=law["value"].as_array().filter(|v|matches!(v.len(),1|3))
            .ok_or("E_SCOPE: held-out original pigment coefficient extent")?;
        let amount=Range::exact(finite(&row[if row.len()==1{0}else{channel}])?);
        coefficient=if additive{coefficient.add(amount)}else{coefficient.mul(amount)};
    }
    let encoded=alpha_unit(signed_range(rgb));
    b.charge(if linear{4096}else{128},0)?;
    let base=if linear{transfer(encoded,false)?}else{encoded};
    let mut target=if additive{base.add(coefficient)}else{base.mul(coefficient)};
    if !target.defined||first["boundary"]=="reject"&&(target.low<0.||target.high>1.){
        return Err("E_EVIDENCE: original color law leaves the independently observed gamut".into());
    }
    target=Range::interval(target.low.clamp(0.,1.),target.high.clamp(0.,1.));
    if linear{target=transfer(target,true)?;}
    Ok(signed_range(target.mul(Range::exact(2.)).sub(ONE)))
}

fn verify_original_crop_composite(crops:&[OriginalCrop<'_>],ray:&BTreeMap<usize,&RayCell<'_>>,pixel:[f64;2],index:usize,
    original:&OriginalBacking<'_,'_>,actual:[&Value;4],limits:CompositeLimits,tolerance:f64,b:&mut Budget<'_>)->Result<()>{
    if crops.len()!=ray.len(){return Err("E_EVIDENCE: complete original crops do not cover the observed layer ray".into());}
    let mut backdrop=[ZERO;3];let mut alpha=ZERO;let mut alphas=Vec::new();
    alphas.try_reserve_exact(crops.len())?;
    for (crop,(&depth,hit)) in crops.iter().zip(ray){
        b.charge(128,0)?;
        if crop.region!=hit.region||crop.layer!=depth{
            return Err("E_BINDING: held-out original source pixels belong to different actual layer geometry".into());
        }
        let sampled=crop.sample(hit.inverse(pixel,b)?,original,b)?;
        let effective=unit_range(sampled[3].mul(Range::exact(hit.opacity)));
        let remain=unit_complement(effective);
        let laws=hit.laws.unwrap_or(&[]);
        if hit.pigment!=laws.len(){return Err("E_EVIDENCE: actual applied held-out pigment laws were not retained".into());}
        for ch in 0..3{
            let foreground=if sampled[3].high<=0.{ZERO}
                else if laws.is_empty(){sampled[ch].mul(Range::exact(hit.opacity))}
                else{heldout_pigment(sampled[ch].div(sampled[3]),laws,ch,limits,b)?.mul(effective)};
            backdrop[ch]=foreground.add(remain.mul(backdrop[ch]));
        }
        alpha=unit_range(effective.add(remain.mul(alpha)));
        alphas.push(effective);
    }
    let mut visible=0;let mut remaining=ONE;
    for layer in alphas.into_iter().rev(){
        if remaining.mul(layer).low>0.{visible+=1;}
        remaining=unit_range(remaining.mul(unit_complement(layer)));
    }
    if visible<2||!alpha.defined||alpha.low<=0.{
        return Err("E_UNACCEPTED: held-out original crop ray does not show two independent visible contributions".into());
    }
    let expected:[Range;4]=std::array::from_fn(|ch|if ch==3{signed_range(alpha.mul(Range::exact(2.)).sub(ONE))}
        else{signed_range(backdrop[ch].div(alpha))});
    let observed=[signed_unit(actual[0])?,signed_unit(actual[1])?,signed_unit(actual[2])?,signed_unit(actual[3])?];
    if expected.iter().any(|e|!e.defined){return Err("E_NUMERIC: unresolved original crop composite forward interval".into());}
    if expected.iter().zip(observed).all(|(e,shown)|e.sub(Range::exact(shown)).low.abs().max(e.sub(Range::exact(shown)).high.abs())<=tolerance){
        return Ok(());
    }
    // A genuinely unchanged original ray keeps the decoded PNG bytes
    // instead of computing a new unquantized composite. Check that
    // actual output, exact original geometry, and physical byte bounds
    // independently before accepting a quantization difference.
    let rest=complete_ray(original.cells,pixel,ray.len(),b)?;
    if rest.len()!=ray.len()||!rest.iter().zip(ray).all(|((old_depth,a),(new_depth,z))|
        old_depth==new_depth&&a.region==z.region&&a.opacity==z.opacity&&a.pigment==0&&z.pigment==0
        &&a.points==a.original&&z.points==z.original&&a.flow==[0.;2]&&z.flow==[0.;2]){
        return Err("E_EVIDENCE: independent original-plate compositor contradicts actual committed samples".into());
    }
    let plane=product(&[original.width,original.height])?;
    for ch in 0..4{
        let original_value=signed_unit(&original.values[ch*plane+index])?;
        let code=((original_value+1.)*127.5).round();
        let byte=expected[ch].add(ONE).mul(Range::exact(127.5));
        if original_value.to_bits()!=observed[ch].to_bits()||!byte.defined||byte.low>code+0.5||byte.high<code-0.5{
            return Err("E_EVIDENCE: actual unchanged held-out ray does not retain its qualified original bytes".into());
        }
    }
    Ok(())
}

fn compare_composite(sample:&Value,generated:&[f64],observed:&[f64],background:&[Range],
    opacity:f64,limits:CompositeLimits,b:&mut Budget<'_>)->Result<Option<Vec<Range>>>{
    let shared=sample["usesGeneratedBackground"].as_bool().ok_or("E_BINDING: actual compositor background provenance")?;
    let laws=sample["pigmentLaws"].as_array().filter(|v|v.len()<=limits.laws)
        .ok_or("E_LIMIT: actual pigment roster at sampled output")?;
    if laws.len()!=count(&sample["pigmentOperationCount"])?{
        return Err("E_BINDING: actual compositor pigment count".into());
    }
    let one=Range::exact(1.);let zero=Range::exact(0.);let two=Range::exact(2.);
    let alpha=|s:&[f64]|if s.len()==4{alpha_unit(Range::exact(s[3]))}else{one};
    let original_alpha=if background.len()==4{alpha_unit(background[3])}else{one};
    let AlphaMix{front:fg,back:bg,out}=alpha_mix(opacity,alpha(generated),original_alpha);
    if observed.len()==4&&!contains(out.mul(two).sub(one),observed[3]){
        return Err("E_EVIDENCE: compositor alpha does not equal actual committed output".into());
    }
    if !out.defined{return Err("E_NUMERIC: directed composite alpha".into());}
    if out.high==0.{
        if observed.iter().any(|&v|v!= -1.){return Err("E_EVIDENCE: actual fully transparent sample is not canonical transparent".into());}
        return Ok(None);
    }
    if out.low<=0.{return Ok(None);}
    let mut invertible=fg.low>=limits.visible;
    let mut inverse_mix=AlphaMix{front:fg,back:bg,out};
    let mut independent_alpha=None;
    if observed.len()==4&&limits.alpha_nodes.is_some(){
        independent_alpha=source_alpha_from_output(opacity,shared,original_alpha,observed[3],limits,b)?
            .filter(|&value|contains(value,generated[3]));
        if let Some(alpha)=independent_alpha{
            let alpha=alpha_unit(alpha);
            inverse_mix=alpha_mix(opacity,alpha,if shared{alpha}else{original_alpha});
            invertible&=inverse_mix.front.low>=limits.visible&&inverse_mix.out.low>0.;
        }else{invertible=false;}
    }
    let mut coefficients=if laws.first().is_some_and(|law|law["operator"]=="add"){[zero;3]}else{[one;3]};
    let mut linear=false;
    for law in laws{
        b.charge(96,0)?;
        let first=&laws[0];
        let op=law["operator"].as_str().ok_or("E_BINDING: original pigment operator")?;
        let units=law["units"].as_str().ok_or("E_BINDING: original pigment units")?;
        if law.as_object().is_none_or(|v|v.len()!=5)||!matches!(op,"add"|"multiply")||
            !matches!(units,"linear-rgb"|"srgb-unit")||
            !matches!(law["boundary"].as_str(),Some("clamp"|"reject"))||
            law["operator"]!=first["operator"]||law["units"]!=first["units"]||law["boundary"]!=first["boundary"]||
            (laws.len()>1&&law["composition"]!=if op=="add"{"additive"}else{"multiplicative"}){
            return Err("E_BINDING: signed compatible original pigment composition".into());
        }
        let values=law["value"].as_array().filter(|v|matches!(v.len(),1|3)).ok_or("E_BINDING: original pigment channel extent")?;
        for (ch,coef) in coefficients.iter_mut().enumerate(){
            let v=Range::exact(finite(&values[if values.len()==1{0}else{ch}])?);
            *coef=if op=="add"{coef.add(v)}else{coef.mul(v)};
        }
        linear|=units=="linear-rgb";
    }
    if linear{
        let Some(calibration)=limits.linear else{return Ok(None);};
        let mut recovered=Vec::with_capacity(observed.len());
        let error=Range::interval(-calibration.output_error,calibration.output_error);
        for ch in 0..3{
            let model=LinearChannel{coefficient:coefficients[ch],additive:laws[0]["operator"]=="add",
                clamp:laws[0]["boundary"]=="clamp",shared,background:background[ch],
                front:fg,back:bg,out,error};
            b.charge(2048,0)?;
            if !contains(model.rendered(Range::exact(generated[ch]))?,observed[ch]){
                return Err("E_EVIDENCE: independently recomposed linear-light sample differs from actual committed color".into());
            }
            if invertible{
                let model=LinearChannel{front:inverse_mix.front,back:inverse_mix.back,out:inverse_mix.out,..model};
                match model.observe(observed[ch],limits.uncertainty,calibration.nodes,b)?{
                    Some(enclosure) if contains(enclosure,generated[ch])=>recovered.push(enclosure),
                    _=>invertible=false,
                }
            }
        }
        if !invertible{return Ok(None);}
        if observed.len()==4{recovered.push(independent_alpha.unwrap_or_else(||Range::exact(generated[3])));}
        return Ok(Some(recovered));
    }
    let mut result=Vec::with_capacity(observed.len());
    for ch in 0..3{
        let original=Range::exact(generated[ch]);let bg_observed=background[ch];
        let additive=laws.first().is_some_and(|law|law["operator"]=="add");
        let (m,k)=if additive{(one,coefficients[ch].mul(two))}
            else{(coefficients[ch],coefficients[ch].sub(one))};
        let raw=m.mul(original).add(k);
        if !raw.defined{return Err("E_NUMERIC: finite independent compositor pigment calculation".into());}
        // Forward check independently in the renderer's signed-unit sRGB
        // equation, with directed arithmetic enclosing intermediate rounding.
        let unit=original.add(one).div(two);
        let unit=if additive{unit.add(coefficients[ch])}else{unit.mul(coefficients[ch])};
        let foreground=if laws.is_empty(){original}else{
            if laws[0]["boundary"]=="reject"&&(unit.high<0.||unit.low>1.){
                return Err("E_EVIDENCE: actual pigment crosses original reject boundary".into());
            }
            Range::interval(unit.low.clamp(0.,1.),unit.high.clamp(0.,1.)).mul(two).sub(one)
        };
        let color=fg.mul(foreground).add(bg.mul(bg_observed)).div(out);
        if !contains(color,observed[ch]){
            return Err("E_EVIDENCE: independently recomposed sample differs from actual committed color".into());
        }
        // Saturation destroys inverse information. Recover only the actual
        // locally injective compositor branch. The candidate must not lie on
        // a plateau threshold unless the pigment is exactly the identity.
        // With a shared generated background a negative pigment multiplier
        // can turn the composed law back across its own clipping thresholds,
        // creating another source solution even on a locally sloped branch.
        if (shared&&m.low<0.)||
            (m.low!=1.||m.high!=1.||k.low!=0.||k.high!=0.)&&(raw.low<= -1.||raw.high>=1.){

            invertible=false;
            continue;
        }
        let inverse_front=inverse_mix.front;let inverse_back=inverse_mix.back;
        let slope=if shared{inverse_front.mul(m).add(inverse_back)}else{inverse_front.mul(m)};
        let base=if shared{inverse_front.mul(k)}else{inverse_front.mul(k).add(inverse_back.mul(bg_observed))};
        // Bound renderer-vs-affine algebra roundoff at the admitted material
        // evaluation rather than assigning a guessed color tolerance.
        let nominal=fg.mul(raw).add(bg.mul(bg_observed)).div(out);
        let residual=color.sub(nominal);
        let recovered=Range::exact(observed[ch]).sub(residual).mul(inverse_mix.out).sub(base).div(slope);
        if !recovered.defined{invertible=false;continue;}
        let recovered=Range::interval(recovered.low.max(-1.),recovered.high.min(1.));
        if !contains(recovered,generated[ch])||recovered.sub(Range::exact(recovered.low)).high>limits.uncertainty{
            invertible=false;continue;
        }
        result.push(recovered);
    }
    if !invertible{return Ok(None);}
    if observed.len()==4{result.push(independent_alpha.unwrap_or_else(||Range::exact(generated[3])));}
    Ok(Some(result))
}
pub(super) fn workspace(policy:&Value,input:&Value,prior:&Value,b:&mut Budget<'_>)->Result<u64>{
    let limits=Limits::read(policy)?;
    if input.is_null(){
        if limits.heldout||!prior.is_null(){return Err("E_BINDING: enrolled original material observation cannot omit its committed frame roster".into());}
        return Ok(0);
    }
    let inferred_pin_bytes=if limits.inferred_paint{
        u64::try_from(policy["inferredMaterialViewPins"].as_array().ok_or("E_SCOPE: bounded inferred original view pins")?.len())?*512
    }else{0};
    let chart_bytes=if limits.neighbours.is_some(){
        let charts=policy["coordinateCharts"].as_array().filter(|r|(limits.backing_samples.is_some()||!r.is_empty())&&r.len()<=1024)
            .ok_or("E_SCOPE: bounded signed material chart workspace")?;
        u64::try_from(charts.len())?.checked_mul(1536).ok_or("E_LIMIT: material chart workspace")?
    }else{0};
    let backing_bytes=if let Some(limit)=limits.backing_samples{
        let rows=policy["isolatedBackings"].as_array().filter(|v|v.len()<=1024
            &&(!v.is_empty()||limits.inferred_paint&&limits.backing_consensus.is_none()))
            .ok_or("E_SCOPE: bounded independent backing workspace")?;
        let mut count=0usize;
        for row in rows{
            b.charge(16,0)?;
            count=count.checked_add(row["samples"].as_array().ok_or("E_BINDING: isolated layer original samples")?.len())
                .filter(|n|*n<=limit).ok_or("E_LIMIT: bounded isolated backing sample extent")?;
        }
        u64::try_from(count)?.checked_mul(64).and_then(|n|n.checked_add(u64::try_from(rows.len()).ok()?.checked_mul(1024)?))
            .ok_or("E_LIMIT: independently observed lower layer workspace")?
    }else{0};
    let heldout_bytes=if limits.heldout{
        let stack=limits.stack.ok_or("E_INVARIANT: held-out authority requires solved ray bounds")?;
        let rows=policy["heldOutRayTraces"].as_array().filter(|v|!v.is_empty()&&v.len()<=4096)
            .ok_or("E_SCOPE: held-out ray workspace")?;
        let mut count=0usize;
        for row in rows{
            b.charge(16,0)?;
            let layers=row["layers"].as_array().filter(|v|!v.is_empty()&&v.len()<=stack.layers+1)
                .ok_or("E_SCOPE: bounded held-out ray layers")?;
            count=count.checked_add(layers.len()).ok_or("E_LIMIT: held-out occurrence extent")?;
        }
        u64::try_from(count)?.checked_add(u64::try_from(rows.len())?).and_then(|n|n.checked_mul(2048))
            .ok_or("E_LIMIT: independent held-out ray memory")?
    }else{0};
    let previous=if prior.is_null(){0}else{prior["entries"].as_array().filter(|v|v.len()<=limits.atlas)
        .ok_or("E_BINDING: bounded authentic prior material atlas")?.len()};
    let frames=input["frames"].as_array().ok_or("E_BINDING: complete material sample frame roster")?;
    let mut samples=0usize;let mut pigment_laws=0usize;let mut stack_rows=0usize;
    let mut ray_count=if limits.mixed_original{
        let bound=limits.stack.ok_or("E_SCOPE: mixed backing original facet budget")?.cells;
        input["originalRayCells"].as_array().filter(|v|!v.is_empty()&&v.len()<=bound)
            .ok_or("E_BINDING: bounded complete original artwork geometry for moved backing isolation")?.len()
    }else if input.get("originalRayCells").is_some(){
        return Err("E_SCOPE: original backing geometry requires signed mixed layer continuity authority".into());
    }else{0};
    for row in frames{
        b.charge(32,0)?;
        let roster=row["samples"].as_array().ok_or("E_BINDING: actual revealed sample roster")?;
        samples=samples.checked_add(roster.len()).filter(|n|*n<=limits.window)
            .ok_or("E_LIMIT: revealed material per-window sample grant")?;
        if let Some(stack)=limits.stack{
            let cells=row["rayCells"].as_array().ok_or("E_BINDING: complete actual geometry of backed rays")?;
            ray_count=ray_count.checked_add(cells.len()).filter(|n|*n<=stack.cells)
                .ok_or("E_LIMIT: actual backed ray window geometry grant")?;
            for sample in roster{
                b.charge(16,0)?;
                if !sample["isolatedBackingStack"].is_null(){
                    let layers=sample["isolatedBackingStack"].as_array().filter(|v|!v.is_empty()&&v.len()<=stack.layers)
                        .ok_or("E_LIMIT: backing ray stack grant")?;
                    stack_rows=stack_rows.checked_add(layers.len()).ok_or("E_LIMIT: backing ray witness extent")?;
                }
            }
        }
        if let Some(calibration)=limits.composite{
            for sample in roster{
                b.charge(12,0)?;
                let laws=sample["pigmentLaws"].as_array().filter(|v|v.len()<=calibration.laws)
                    .ok_or("E_LIMIT: per-sample material pigment observation grant")?;
                pigment_laws=pigment_laws.checked_add(laws.len()).ok_or("E_LIMIT: material pigment work extent")?;
            }
        }
    }
    u64::try_from(previous.checked_add(samples).ok_or("E_LIMIT: material atlas workspace extent")?)?
        .checked_mul(4096).and_then(|n|n.checked_add(u64::try_from(pigment_laws).ok()?.checked_mul(768)?))
        .and_then(|n|n.checked_add(chart_bytes)).and_then(|n|n.checked_add(backing_bytes))
        .and_then(|n|n.checked_add(inferred_pin_bytes)).and_then(|n|n.checked_add(heldout_bytes))
        .and_then(|n|n.checked_add(u64::try_from(ray_count).ok()?.checked_mul(2048)?))
        .and_then(|n|n.checked_add(u64::try_from(stack_rows).ok()?.checked_mul(2048)?))
        .and_then(|n|n.checked_add(if ray_count>0{2<<20}else{0})).and_then(|n|n.checked_add(65536))
        .ok_or_else(||"E_LIMIT: actual revealed material workspace".into())
}

// A backing policy can contain a large signed tile population. Retain the
// exact typed JSON identity rather than copying all source samples into each
// frontier. Preserve original string bytes (the role matcher uses exact
// identity, not Unicode folding). Scratch never holds a second serialized tile.
fn policy_identity(policy:&Value,crops:Option<&Value>,b:&mut Budget<'_>)->Result<String>{
    struct HashWriter<'a,'b>{sha:Sha256,budget:&'a mut Budget<'b>}
    impl std::io::Write for HashWriter<'_,'_>{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            self.budget.charge(bytes.len()as u64,0).map_err(|error|std::io::Error::other(error.to_string()))?;
            self.sha.update(bytes);
            Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut writer=HashWriter{sha:Sha256::new(),budget:b};
    writer.sha.update(b"asterion.exact-committed-material-policy/1\0");
    serde_json::to_writer(&mut writer,policy)?;
    if let Some(crops)=crops{
        writer.sha.update(b"\0asterion.exact-heldout-original-layer-crops/1\0");
        serde_json::to_writer(&mut writer,crops)?;
    }
    Ok(format!("{:x}",writer.sha.finalize()))
}

/// Compare directly visible v1 completion samples or v2 source intervals
/// recovered from the actual committed compositor. Ambiguous source colors
/// remain unproved and are not populated from production guesses.
#[cfg(test)]
pub(super) fn observe(policy:&Value,input:&Value,prior:&Value,proposal:&[Value],original:&Value,shape:[usize;4],
    clock:[usize;3],b:&mut Budget<'_>)->Result<(Value,Value)>{
    observe_with_original_crops(policy,input,prior,proposal,original,shape,clock,None,b)
}
pub(super) fn observe_with_original_crops(policy:&Value,input:&Value,prior:&Value,proposal:&[Value],original:&Value,
    shape:[usize;4],clock:[usize;3],crop_spec:Option<&Value>,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let limits=Limits::read(policy)?;
    if input.is_null(){
        // A held-out policy is an obligation even before the first enrolled
        // ray is due. An empty, clock-bound frame roster is valid; absence
        // of the packet is not an observation or a permissible initial state.
        if limits.heldout||crop_spec.is_some()||!prior.is_null(){
            return Err("E_BINDING: enrolled original material observation cannot omit its committed frame roster".into());
        }
        return Ok((Value::Null,Value::Null));
    }
    let [channels,frames,width,height]=shape;let [offset,skip,append]=clock;
    let v2=limits.composite.is_some();
    let v3=limits.composite.is_some_and(|v|v.linear.is_some());
    let v4=limits.composite.is_some_and(|v|v.alpha_nodes.is_some());
    let v5=limits.neighbours.is_some();let v6=limits.backing_samples.is_some();
    let sample_schema=if v2{"asterion.native-artwork-revealed-material-samples/2"}else{"asterion.native-artwork-revealed-material-samples/1"};
    let frontier_schema=if limits.mixed_original{"asterion.native-committed-material-frontier/11"}
        else if limits.cross_occluder{"asterion.native-committed-material-frontier/10"}
        else if limits.heldout{"asterion.native-committed-material-frontier/9"}
        else if limits.stack.is_some(){"asterion.native-committed-material-frontier/8"}
        else if limits.subpixel{"asterion.native-committed-material-frontier/7"}
        else if v6{"asterion.native-committed-material-frontier/6"}
        else if v5{"asterion.native-committed-material-frontier/5"}
        else if v4{"asterion.native-committed-material-frontier/4"}
        else if v3{"asterion.native-committed-material-frontier/3"}else if v2{
        "asterion.native-committed-material-frontier/2"
    }else{"asterion.native-committed-material-frontier/1"};
    if input["schema"]!=sample_schema||!matches!(channels,3|4)
        ||width==0||height==0||append==0||skip.checked_add(append).is_none_or(|n|n>frames)
        ||proposal.len()!=product(&[channels,frames,height,width])?{
        return Err("E_BINDING: actual revealed artwork committed sample domain".into());
    }
    let source=digest(&input["sourceSha256"])?;
    if crop_spec.is_some()&&(!limits.mixed_original||channels!=4){
        return Err("E_SCOPE: independent original layer crops require v11 actual RGBA material authority".into());
    }
    let original_crops=if let Some(spec)=crop_spec{
        OriginalCropRoster::admit(Some(spec),source,width,height,
            limits.stack.ok_or("E_SCOPE: complete held-out original ray bounds")?,b)?
    }else{OriginalCropRoster::default()};
    let held_out=if limits.heldout{
        HeldOutRays::with_crops(policy,input,source,width,height,limits.stack.ok_or("E_SCOPE: complete held-out ray geometry bounds")?,
            &original_crops,b)?
    }else{HeldOutRays::default()};
    let mut heldout_receipt=HeldOutReceipt::default();
    let prior_held_out=if limits.heldout{held_out.completed_count(offset)}else{0};
    let policy_sha=if v6{Some(policy_identity(policy,crop_spec,b)?)}else{None};
    let charts=if v5{Chart::enrolled(&policy["coordinateCharts"],width,height,v6,limits.cross_occluder,b)?}else{Vec::new()};
    let backings=limits.backing_samples.map(|limit|load_backings(policy,limit,width,height,limits.subpixel,limits.mixed_original,limits.backing_consensus,b)).transpose()?.unwrap_or_default();
    let mut neighbours=NeighbourObservation::default();
    let plane=product(&[width,height])?;
    let original=if v2{
        if original["shape"]!=json!([1,channels,height,width]){
            return Err("E_BINDING: exact original artwork extent for independent compositor verification".into());
        }
        let count=product(&[channels,plane])?;
        Some(original["values"].as_array().filter(|v|v.len()==count)
            .ok_or("E_BINDING: original artwork samples for independent compositor verification")?)
    }else{None};
    let original_cells=if limits.mixed_original{
        let bound=limits.stack.ok_or("E_SCOPE: mixed backing original facet budget")?.cells;
        let rows=input["originalRayCells"].as_array().filter(|v|!v.is_empty()&&v.len()<=bound)
            .ok_or("E_BINDING: complete actual original source geometry")?;
        ray_cells(rows,b)?
    }else{Vec::new()};
    let original_backing=if limits.mixed_original{
        Some(OriginalBacking{cells:&original_cells,values:original.ok_or("E_BINDING: real original raster for mixed backing")?,
            width,height})
    }else{None};
    let mut atlas=BTreeMap::<Key,Entry>::new();
    if offset==0{
        if !prior.is_null(){return Err("E_BINDING: first artwork window cannot invent prior material observations".into());}
    }else{
        let exact_policy=match (&policy_sha,prior.get("policySha256")){
            (Some(expected),Some(prior_sha))=>prior.get("policy").is_none()&&prior_sha.as_str()==Some(expected.as_str()),
            (_,None)=>prior["policy"]==*policy, // Resume a pre-compaction exact frontier once.
            (None,Some(_))=>false,
        };
        let exact_heldout=!limits.heldout||(prior["sequenceClock"]==input["sequenceClock"]&&
            prior["verifiedHeldOutRays"].as_u64()==Some(u64::try_from(prior_held_out)?));
        if prior["schema"]!=frontier_schema||prior["sourceSha256"]!=source||!exact_heldout
            ||prior["nextFrame"].as_u64()!=Some(u64::try_from(offset)?)||!exact_policy||prior["extent"]!=json!([channels,height,width]){
            return Err("E_BINDING: exact authenticated material frontier at original global clock".into());
        }
        let rows=prior["entries"].as_array().filter(|v|v.len()<=limits.atlas).ok_or("E_BINDING: retained original material atlas")?;
        for row in rows{
            b.charge(128,0)?;
            let id=key(row,width,height)?;let first=count(&row["firstFrame"])?;let last=count(&row["lastFrame"])?;
            let mut first_sample=retained_sample(&row["firstSample"],channels,limits.composite)?;
            let mut last_sample=retained_sample(&row["lastSample"],channels,limits.composite)?;
            if first>last||last>=offset||first!=last&&difference(&first_sample,&last_sample)?>limits.difference{
                return Err("E_BINDING: authentic retained committed appearance samples".into());
            }
            if first==last{
                // Older frontiers can retain two observations of their
                // sole frame. Reopen their common support before reuse.
                first_sample=same_frame_sample(&first_sample,&last_sample)?;
                last_sample=first_sample.clone();
            }
            if atlas.insert(id,Entry{first,last,first_sample,last_sample}).is_some(){
                return Err("E_BINDING: authentic retained committed appearance samples".into());
            }
        }
    }
    let rows=input["frames"].as_array().ok_or("E_BINDING: complete original material sample roster")?;
    // The producer passes one record per real window frame, including
    // overlap; only the new committed frame interval may change the atlas.
    let origin=offset.checked_sub(skip).ok_or("E_CLOCK: artwork material observation cannot use uncommitted preroll")?;
    if rows.len()<skip+append||rows.len()>frames{return Err("E_BINDING: actual material sample frame coverage".into());}
    let mut total=0usize;let mut comparable=0usize;let mut repeated=0usize;let mut reappeared=0usize;let mut skipped=0usize;
    let mut largest=0f64;let mut composited=0usize;let mut nonlinear=0usize;let mut independently_observed_alpha=0usize;let mut separated_layers=0usize;let mut subpixel_backings=0usize;let mut checked_stack_pixels=0usize;
    let mut independently_visible_layers=0usize;let mut reopened_stack_layers=0usize;let mut ray_count=original_cells.len();
    let mut original_backing_members=0usize;let mut masked_backing_members=0usize;
    let mut unobserved_layered_backdrops=0usize;
    for (local,row) in rows.iter().enumerate(){
        b.charge(64,0)?;
        let frame=origin.checked_add(local).ok_or("E_LIMIT: material source frame clock")?;
        if count(&row["frame"])?!=frame{return Err("E_BINDING: complete ordered artwork material clock".into());}
        let samples=row["samples"].as_array().ok_or("E_BINDING: actual per-frame material samples")?;
        if count(&row["sampleCount"])?!=samples.len(){return Err("E_BINDING: material sample roster count changed".into());}
        total=total.checked_add(samples.len()).filter(|n|*n<=limits.window).ok_or("E_LIMIT: per-window material sample work")?;
        if local<skip||local>=skip+append{continue;}
        let geometry=if let Some(stack)=limits.stack{
            let cells=row["rayCells"].as_array().ok_or("E_BINDING: actual backed ray cells at committed clock")?;
            ray_count=ray_count.checked_add(cells.len()).filter(|n|*n<=stack.cells)
                .ok_or("E_LIMIT: actual backed ray window geometry")?;
            ray_cells(cells,b)?
        }else{Vec::new()};
        let mut pixels=BTreeSet::new();let mut qualified_stacks=BTreeSet::new();
        for sample in samples{
            b.charge(192,0)?;
            let index=count(&sample["pixelIndex"])?;
            if index>=plane||!pixels.insert(index)||sample["completionWasGenerated"]!=true{
                return Err("E_BINDING: actual distinct newly revealed output sample incidence".into());
            }
            let id=key(sample,width,height)?;
            let generated=rgba(&sample["completionSample"],channels)?;
            let opacity=finite(&sample["surfaceOpacity"])?;
            if !(0. ..=1.).contains(&opacity){return Err("E_BINDING: actual material surface opacity".into());}
            let pigmentation=count(&sample["pigmentOperationCount"])?;
            let mut observed=Vec::with_capacity(channels);
            if let Some(calibration)=limits.composite{
                for ch in 0..channels{
                    let value=signed_unit(&proposal[(ch*frames+local)*plane+index])?;
                    observed.push(value);
                }
                let shared=sample["usesGeneratedBackground"].as_bool().ok_or("E_BINDING: actual compositor background provenance")?;
                let backing=&sample["isolatedBacking"];let stack=&sample["isolatedBackingStack"];
                if !sample["unobservedLayeredBackground"].is_null(){
                    let inferred=sample["unobservedLayeredBackground"].as_bool().ok_or("E_BINDING: exact learned backing status")?;
                    if inferred{
                        if !backing.is_null()||!stack.is_null(){
                            return Err("E_BINDING: inferred background cannot claim independently observed backing".into());
                        }
                        // A different independently generated lower layer is
                        // not ground truth and is not equal to the generated
                        // foreground. Do not rank it with signed backings.
                        if opacity!=1.||!fully_visible(&generated,channels){
                            unobserved_layered_backdrops+=1;skipped+=1;continue;
                        }
                    }
                }
                if !backing.is_null()&&(!stack.is_null()||limits.stack.is_some()){
                    return Err("E_BINDING: independent ray policy may not bypass its required backing stack".into());
                }
                let mut proofs=Vec::new();
                let (mut background,interpolated)=if !stack.is_null(){
                    let authority=limits.stack.ok_or("E_SCOPE: independently backed ray requires signed stack authority")?;
                    let observed=backing_stack(&backings,stack,sample,source,channels,&geometry,
                        [(index%width)as f64,(index/width)as f64],authority,original_backing.as_ref(),limits.backing_consensus,b)?;
                    original_backing_members+=observed.original_members;
                    masked_backing_members+=observed.masked_members;
                    proofs=observed.layers;
                    (observed.color,proofs.iter().any(|&(_,interpolated)|interpolated))
                }else if !backing.is_null(){
                    if !v6{return Err("E_SCOPE: independently observed layers require signed backing authority".into());}
                    backing_sample(&backings,backing,sample,source,channels,limits.subpixel,false,None,b)?
                }else{(Vec::with_capacity(channels),false)};
                if backing.is_null()&&stack.is_null(){
                    for ch in 0..channels{
                        background.push(Range::exact(if shared{generated[ch]}else{
                            signed_unit(&original.ok_or("E_BINDING: verified original artwork")?[ch*plane+index])?
                        }));
                    }
                }
                match compare_composite(sample,&generated,&observed,&background,opacity,calibration,b)?{
                    Some(enclosure)=>{
                        if opacity!=1.||pigmentation!=0||!fully_visible(&generated,channels){composited+=1;}
                        if v3&&sample["pigmentLaws"][0]["units"]=="linear-rgb"{nonlinear+=1;}
                        if v4&&channels==4{independently_observed_alpha+=1;}
                        if !backing.is_null()||!stack.is_null(){
                            let one=Range::exact(1.);
                            let front=if channels==4{alpha_unit(enclosure[3]).mul(Range::exact(opacity))}else{Range::exact(opacity)};
                            if front.high<1.{separated_layers+=1;if interpolated{subpixel_backings+=1;}}
                            if !stack.is_null(){
                                checked_stack_pixels+=1;
                                let mut contributes=false;
                                reopened_stack_layers=reopened_stack_layers.checked_add(proofs.len()).ok_or("E_LIMIT: verified backing stack count")?;
                                let mut transmission=one.sub(front);
                                for (alpha,_) in proofs.into_iter().rev(){
                                    b.charge(32,0)?;
                                    if alpha.mul(transmission).low>0.{independently_visible_layers+=1;contributes=true;}
                                    transmission=transmission.mul(one.sub(alpha));
                                }
                                if limits.heldout&&contributes{qualified_stacks.insert(index);}
                            }
                        }
                        // Keep the inverse enclosure, not the renderer's proposed raw colour.
                        comparable+=1;
                        if let Some(max_candidates)=limits.neighbours{
                            neighbours.observe(&charts,source,&atlas,&id,frame,&enclosure,max_candidates,limits.difference,b)?;
                        }
                        retain_observation(&mut atlas,id,frame,enclosure,limits.atlas,limits.difference,
                            &mut largest,&mut repeated,&mut reappeared)?;
                    },
                    None=>{skipped+=1;},
                }
                continue;
            }
            if opacity!=1.||pigmentation!=0||!fully_visible(&generated,channels){
                skipped+=1;continue;
            }
            for ch in 0..channels{
                let value=finite(&proposal[(ch*frames+local)*plane+index])?;
                if value!=generated[ch]{
                    return Err("E_EVIDENCE: directly visible revealed material sample does not equal actual committed raster".into());
                }
                observed.push(value);
            }
            comparable+=1;
            retain_observation(&mut atlas,id,frame,intervals(&observed),limits.atlas,limits.difference,
                &mut largest,&mut repeated,&mut reappeared)?;
        }
        if limits.heldout{held_out.check_frame(frame,&geometry,&qualified_stacks,width,&original_crops,original_backing.as_ref(),
            proposal,frames,local,limits.composite,limits.difference,&mut heldout_receipt,b)?;}
    }
    let entries=atlas.into_iter().map(|(key,value)|json!({"region":key.region,"originalOccluder":key.occluder,
        "sourceCoordinate":key.position.map(f64::from_bits),"firstFrame":value.first,"lastFrame":value.last,
        "firstSample":saved_sample(&value.first_sample,v2),"lastSample":saved_sample(&value.last_sample,v2)})).collect::<Vec<_>>();
    let next=offset.checked_add(append).ok_or("E_LIMIT: material frontier clock")?;
    let mut observation=json!({"schema":"asterion.native-committed-material-continuity-observation/1",
        "sourceSha256":source,"firstFrame":offset,"frameCount":append,"actualComparableOutputSamples":comparable,
        "actualRepeatedSourceCoordinateComparisons":repeated,"actualMaterialReappearancesAfterVisibilityGap":reappeared,
        "mixedOrPigmentedSamplesNotCompared":skipped,"retainedMaterialCoordinates":entries.len(),
        "maximumDirectedAppearanceDifference":largest,"signedMaximumAppearanceDifference":limits.difference,
        "scope":"fully opaque generated material at identical source coordinates; actual committed raster",
        "noncoincidentCoordinatesNotProved":true,"canonicalHiddenAppearanceProved":false});
    if v2{
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/2");
        observation["scope"]=json!("task-local generated material at identical source coordinates; observable from actual committed raster under signed sRGB pigment and alpha composition");
        observation["recoveredCompositedSourceSamples"]=json!(composited);
        observation["nonlinearOrNoninvertibleSamplesNotProved"]=json!(skipped);
    }
    if v3{
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/3");
        observation["scope"]=json!("task-local generated material at identical source coordinates; signed observable sRGB and linear-light recomposition of actual committed raster");
        observation["recoveredLinearLightSourceSamples"]=json!(nonlinear);
    }
    if v4{
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/4");
        observation["recoveredIndependentAlphaSamples"]=json!(independently_observed_alpha);
        observation["rgbaAlphaUnobservableNotCompared"]=json!(true);
    }
    if v5{
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/5");
        if let Some(record)=observation.as_object_mut(){record.remove("noncoincidentCoordinatesNotProved");}
        observation["unpairedOrOutOfChartCoordinatesNotProved"]=json!(true);
        observation["localNoncoincidentNeighbourhood"]=json!({"verifiedPairs":neighbours.verified,"inconclusivePairs":neighbours.inconclusive,
            "searchesBeyondSignedCandidateBudget":neighbours.bounded_out,"maximumDirectedDriftBound":neighbours.largest,
            "premise":"same source artwork, original material/occluder chart and independently enrolled L-infinity spatial envelope",
            "samplesNotEquatedAsSameExactCoordinate":true});
    }
    if unobserved_layered_backdrops>0{
        observation["unobservedLayeredBackdropsExcluded"]=json!(unobserved_layered_backdrops);
    }
    if v6{
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/6");
        observation["separatelyObservedBackingComparisons"]=json!(separated_layers);
        observation["unobservedLowerLayersNotReconstructed"]=json!(true);
    }
    if limits.subpixel{
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/7");
        observation["verifiedIsolatedBackingSubpixelComparisons"]=json!(subpixel_backings);
        observation["interpolatedValuesAreNotDirectSourceObservations"]=json!(true);
    }
    if limits.stack.is_some(){
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/8");
        observation["independentlyVerifiedStackPixels"]=json!(checked_stack_pixels);
        observation["reopenedSeparateBackingMembers"]=json!(reopened_stack_layers);
        observation["provedContributingBackingMembers"]=json!(independently_visible_layers);
    }
    let verified_held_out=prior_held_out.checked_add(heldout_receipt.rays).ok_or("E_LIMIT: held-out artwork ray progress")?;
    if limits.heldout{
        if verified_held_out!=held_out.completed_count(next){
            return Err("E_INTEGRITY: incomplete exact held-out ray population through committed frame frontier".into());
        }
        observation["schema"]=json!(if limits.cross_occluder{"asterion.native-committed-material-continuity-observation/10"}
            else{"asterion.native-committed-material-continuity-observation/9"});
        observation["heldOutSolvedRayObservation"]=json!({"applicableOnExactSequenceClock":held_out.applicable,
            "verifiedInCommittedWindow":heldout_receipt.rays,"verifiedThroughCommittedFrontier":verified_held_out,
            "reobservedLayers":heldout_receipt.layers,
            "independentlyVerifiedRequiredStackRays":heldout_receipt.stack_rays,
            "independentlyReopenedOriginalStackRays":heldout_receipt.original_stack_rays,
            "maximumDirectedMaterialCoordinateError":heldout_receipt.largest,
            "coverage":"exact protected held-out raster rays only; not a claim about unsampled frames or canonical hidden appearance"});
    }
    if limits.mixed_original{
        observation["schema"]=json!("asterion.native-committed-material-continuity-observation/11");
        observation["reopenedVisibleOriginalBackingMembers"]=json!(original_backing_members);
        observation["deeperGeometryBehindVerifiedOpaqueBackingNotInvented"]=json!(masked_backing_members);
    }
    if limits.cross_occluder{
        observation["verifiedCrossOccluderMaterialComparisons"]=json!(neighbours.cross_occluder);
        observation["crossOccluderPremise"]=json!("independently enrolled common material chart, exact original occluder cohort and spatial gradient");
    }
    let mut frontier=json!({"schema":frontier_schema,"sourceSha256":source,"nextFrame":next,
        "extent":[channels,height,width],"entries":entries});
    if let Some(sha)=policy_sha{frontier["policySha256"]=json!(sha);}else{frontier["policy"]=policy.clone();}
    if limits.heldout{
        frontier["sequenceClock"]=input["sequenceClock"].clone();
        frontier["verifiedHeldOutRays"]=json!(verified_held_out);
    }
    Ok((frontier,observation))
}
fn retain_observation(atlas:&mut BTreeMap<Key,Entry>,id:Key,frame:usize,observed:Vec<Range>,atlas_limit:usize,difference_limit:f64,
    largest:&mut f64,repeated:&mut usize,reappeared:&mut usize)->Result<()>{
    if let Some(entry)=atlas.get_mut(&id){
        if frame<entry.last{return Err("E_CLOCK: material observation cannot precede its last committed sample".into());}
        if frame==entry.last{
            let common=same_frame_sample(&entry.last_sample,&observed)?;
            if entry.first==frame{entry.first_sample=common.clone();}
            entry.last_sample=common;
            return Ok(());
        }
        let error=difference(&entry.first_sample,&observed)?.max(difference(&entry.last_sample,&observed)?);
        if error>difference_limit{
            return Err("E_UNACCEPTED: actual reappearing material differs from retained committed appearance".into());
        }
        *largest=(*largest).max(error);*repeated+=1;
        if frame>entry.last.saturating_add(1){*reappeared+=1;}
        entry.last=frame;entry.last_sample=observed;
    }else{
        if atlas.len()>=atlas_limit{return Err("E_LIMIT: actual material correspondence atlas grant".into());}
        atlas.insert(id,Entry{first:frame,last:frame,first_sample:observed.clone(),last_sample:observed});
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn heldout_original_plate_crops_independently_recompose_true_two_layer_output(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<25,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let geometry=[[-0.5,-0.5],[1.5,-0.5],[-0.5,1.5]];
        let far=RayCell{region:"raw far",layer:1,points:geometry,original:geometry,flow:[0.;2],opacity:1.,pigment:0,laws:None};
        let near=RayCell{region:"raw near",layer:2,points:geometry,original:geometry,flow:[0.;2],opacity:1.,pigment:0,laws:None};
        let cells=[far,near];
        let ray=complete_ray(&cells,[0.,0.],2,&mut b).unwrap();
        let crops=[
            OriginalCrop{region:"raw far",layer:1,full:[0,0,1,1],crop:Some(([0,0,1,1],b"0000ffff"))},
            OriginalCrop{region:"raw near",layer:2,full:[0,0,1,1],crop:Some(([0,0,1,1],b"ff000080"))},
        ];
        let flattened=[json!(1./255.),json!(-1.),json!(-1./255.),json!(1.)];
        let original=OriginalBacking{cells:&cells,values:&flattened,width:1,height:1};
        let constraints=CompositeLimits{visible:0.01,uncertainty:0.01,laws:4,linear:None,alpha_nodes:None};
        let output=flattened.each_ref();
        assert!(verify_original_crop_composite(&crops,&ray,[0.,0.],0,&original,output,constraints,0.0001,&mut b).is_ok());
        let bad=[json!(1./255.),json!(0.5),json!(-1./255.),json!(1.)];
        assert!(verify_original_crop_composite(&crops,&ray,[0.,0.],0,&original,bad.each_ref(),constraints,0.0001,&mut b).is_err());
        let foreign=[
            OriginalCrop{region:"raw far",layer:1,full:[0,0,1,1],crop:Some(([0,0,1,1],b"0000ffff"))},
            OriginalCrop{region:"opaque unrelated",layer:2,full:[0,0,1,1],crop:Some(([0,0,1,1],b"ff0000ff"))},
        ];
        assert!(verify_original_crop_composite(&foreign,&ray,[0.,0.],0,&original,output,constraints,0.0001,&mut b).is_err());
    }

    #[test]
    fn committed_same_clock_material_identity_survives_occlusion_and_refuses_a_split_colour(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/1",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.125});
        let one=json!({"region":"rear","originalOccluder":"front","sourceCoordinate":[0.,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.25,0.5,-0.25],
            "surfaceOpacity":1.,"pigmentOperationCount":0});
        let mut two=one.clone();
        two["pixelIndex"]=json!(1);
        two["completionSample"][0]=json!(0.3125);
        let mut initial=json!({"schema":"asterion.native-artwork-revealed-material-samples/1",
            "sourceSha256":"a".repeat(64),"frames":[
            {"frame":0,"sampleCount":2,"samples":[one,two]},{"frame":1,"sampleCount":0,"samples":[]}]});
        let mut actual=json!([0.25,0.3125,0.,0.,0.5,0.5,0.,0.,-0.25,-0.25,0.,0.]);
        let run=|input:&Value,proposed:&Value,b:&mut Budget<'_>|observe(&policy,input,&Value::Null,
            proposed.as_array().unwrap(),&Value::Null,[3,2,2,1],[0,0,2],b);
        assert!(matches!(run(&initial,&actual,&mut b),Err(error) if error.to_string().contains("one clock")));
        initial["frames"][0]["samples"][1]["completionSample"][0]=json!(0.25);
        actual[1]=json!(0.25);
        let (prior,first)=run(&initial,&actual,&mut b).unwrap();
        assert_eq!(first["actualRepeatedSourceCoordinateComparisons"],0);
        let mut resumed=initial.clone();
        resumed["frames"]=json!([{"frame":2,"sampleCount":1,"samples":[initial["frames"][0]["samples"][0]]}]);
        let later_values=json!([0.25,0.,0.5,0.,-0.25,0.]);
        let reopen=|old:&Value,b:&mut Budget<'_>|observe(&policy,&resumed,old,later_values.as_array().unwrap(),
            &Value::Null,[3,1,2,1],[2,0,1],b);
        let (_,receipt)=reopen(&prior,&mut b).unwrap();
        assert_eq!(receipt["actualMaterialReappearancesAfterVisibilityGap"],1);
        let mut split=prior;
        split["entries"][0]["lastSample"][0]=json!(0.3125);
        assert!(matches!(reopen(&split,&mut b),Err(error) if error.to_string().contains("one clock")));
        let merged=same_frame_sample(&[Range::interval(0.125,0.375)],&[Range::interval(0.25,0.5)]).unwrap();
        assert_eq!([merged[0].low,merged[0].high],[0.25,0.375]);
    }

    #[test]
    fn actual_material_reappears_after_gap_and_inconsistent_completion_fails(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/1",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.01});
        let sample=json!({"region":"rear","originalOccluder":"front","sourceCoordinate":[0.,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.25,0.5,-0.25],
            "surfaceOpacity":1.,"pigmentOperationCount":0});
        let input=json!({"schema":"asterion.native-artwork-revealed-material-samples/1",
            "sourceSha256":"a".repeat(64),"frames":[
            {"frame":0,"sampleCount":1,"samples":[sample.clone()]},
            {"frame":1,"sampleCount":0,"samples":[]}]});
        let values=json!([0.25,0.,0.5,0.,-0.25,0.]);
        let (prior,_)=observe(&policy,&input,&Value::Null,values.as_array().unwrap(),&Value::Null,[3,2,1,1],[0,0,2],&mut b).unwrap();
        let mut next=input.clone();
        next["frames"].as_array_mut().unwrap().push(json!({"frame":2,"sampleCount":1,"samples":[sample.clone()]}));
        let next_values=json!([0.25,0.,0.25,0.5,0.,0.5,-0.25,0.,-0.25]);
        let (_,receipt)=observe(&policy,&next,&prior,next_values.as_array().unwrap(),&Value::Null,[3,3,1,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["actualRepeatedSourceCoordinateComparisons"],1);
        assert_eq!(receipt["actualMaterialReappearancesAfterVisibilityGap"],1);
        next["frames"][2]["samples"][0]["completionSample"][0]=json!(-0.25);
        assert!(observe(&policy,&next,&prior,next_values.as_array().unwrap(),&Value::Null,[3,3,1,1],[2,2,1],&mut b).is_err());
        let mut changed=next_values.clone();changed[2]=json!(-0.25);
        assert!(observe(&policy,&next,&prior,changed.as_array().unwrap(),&Value::Null,[3,3,1,1],[2,2,1],&mut b).is_err());
    }
}

#[cfg(test)]
mod compositor_tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn actual_cross_window_opacity_pigment_changes_preserve_only_observable_material(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/2",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,"maximumPigmentLawsPerSample":6});
        let original=json!({"shape":[1,3,1,2],"values":[-0.5,0.5,-0.5,0.5,-0.5,0.5]});
        let sample=json!({"region":"rear","originalOccluder":"front","sourceCoordinate":[0.25,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.25,0.25,0.25],
            "surfaceOpacity":0.5,"usesGeneratedBackground":false,"pigmentOperationCount":1,
            "pigmentLaws":[{"value":[0.125],"units":"srgb-unit","operator":"add","boundary":"clamp","composition":"exclusive"}]});
        let initial=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[
            {"frame":0,"sampleCount":1,"samples":[sample.clone()]},
            {"frame":1,"sampleCount":0,"samples":[]}]});
        let first_pixels=json!(vec![0.;12]);
        let (prior,receipt)=observe(&policy,&initial,&Value::Null,first_pixels.as_array().unwrap(),&original,[3,2,2,1],[0,0,2],&mut b).unwrap();
        assert_eq!(receipt["recoveredCompositedSourceSamples"],1);
        let mut changed_output=sample;
        changed_output["pixelIndex"]=json!(1);
        changed_output["surfaceOpacity"]=json!(0.25);
        changed_output["pigmentLaws"][0]["value"]=json!([-0.125]);
        let mut resumed=initial.clone();
        resumed["frames"].as_array_mut().unwrap().push(json!({"frame":2,"sampleCount":1,"samples":[changed_output]}));
        let pixels=|last:f64|json!([0.,0.,0.,0.,0.,last,0.,0.,0.,0.,0.,last,0.,0.,0.,0.,0.,last]);
        let actual=pixels(0.375);
        let (_,receipt)=observe(&policy,&resumed,&prior,actual.as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["actualMaterialReappearancesAfterVisibilityGap"],1);
        assert!(observe(&policy,&resumed,&prior,pixels(0.3125).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).is_err());
        resumed["frames"][2]["samples"][0]["completionSample"]=json!([0.,0.,0.]);
        // Both independently recomposited output colors are legitimate; the
        // final false material colour still cannot pass across the gap.
        assert!(observe(&policy,&resumed,&prior,pixels(0.3125).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).is_err());
        resumed["frames"][2]["samples"][0]["pigmentLaws"][0]["value"]=json!([1.]);
        let (_,skip)=observe(&policy,&resumed,&prior,pixels(0.625).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(skip["nonlinearOrNoninvertibleSamplesNotProved"],1);
        assert_eq!(skip["actualMaterialReappearancesAfterVisibilityGap"],0);
    }
    #[test]
    fn linear_light_inverse_preserves_color_and_reports_clipping_as_unobserved(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/3",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,"maximumLinearSearchNodes":256});
        let original=json!({"shape":[1,3,1,1],"values":[-0.5,-0.5,-0.5]});
        // sRGB 0.5 -> 0.21404114048223255 linear; adding the
        // following amount gives linear 0.25, encoding to sRGB
        // 0.5370987304831942. Independently mix with the original.
        let sample=json!({"region":"rear","originalOccluder":"front","sourceCoordinate":[0.,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.,0.,0.],
            "surfaceOpacity":0.5,"usesGeneratedBackground":false,"pigmentOperationCount":1,
            "pigmentLaws":[{"value":[0.03595885951776745],"units":"linear-rgb",
                "operator":"add","boundary":"clamp","composition":"exclusive"}]});
        let input=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[
            {"frame":0,"sampleCount":1,"samples":[sample.clone()]},
            {"frame":1,"sampleCount":0,"samples":[]}]});
        let v0= -0.2129012695168058;
        let actual=json!([v0,0.,v0,0.,v0,0.]);
        let (prior,receipt)=observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[3,2,1,1],[0,0,2],&mut b).unwrap();
        assert_eq!(receipt["recoveredLinearLightSourceSamples"],1);
        let mut next=input;
        let mut updated=sample;
        updated["surfaceOpacity"]=json!(0.25);
        next["frames"].as_array_mut().unwrap().push(json!({"frame":2,"sampleCount":1,"samples":[updated]}));
        let v1= -0.3564506347584029;
        let actual=json!([v0,0.,v1,v0,0.,v1,v0,0.,v1]);
        let (_,receipt)=observe(&policy,&next,&prior,actual.as_array().unwrap(),&original,[3,3,1,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["actualMaterialReappearancesAfterVisibilityGap"],1);
        let false_color=json!([v0,0.,0.,v0,0.,0.,v0,0.,0.]);
        assert!(observe(&policy,&next,&prior,false_color.as_array().unwrap(),&original,[3,3,1,1],[2,2,1],&mut b).is_err());
        next["frames"][2]["samples"][0]["pigmentLaws"][0]["value"]=json!([1.]);
        let clipped=json!([v0,0.,-0.125,v0,0.,-0.125,v0,0.,-0.125]);
        let (_,receipt)=observe(&policy,&next,&prior,clipped.as_array().unwrap(),&original,[3,3,1,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["recoveredLinearLightSourceSamples"],0);
        assert_eq!(receipt["nonlinearOrNoninvertibleSamplesNotProved"],1);
    }

    #[test]
    fn rgba_recovers_alpha_from_actual_raster_and_does_not_infer_an_opaque_backdrop(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/4",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,
            "maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":512});
        let original=json!({"shape":[1,4,1,2],"values":[0.5,0.5,0.5,0.5,0.5,0.5,-0.5,1.]});
        let sample=json!({"region":"rear","originalOccluder":"front","sourceCoordinate":[0.25,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.5,0.5,0.5,0.],
            "surfaceOpacity":0.5,"usesGeneratedBackground":false,"pigmentOperationCount":0,"pigmentLaws":[]});
        let initial=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[
            {"frame":0,"sampleCount":1,"samples":[sample.clone()]},
            {"frame":1,"sampleCount":0,"samples":[]}]});
        // independent background b=.25, source a=.5, layer opacity .5.
        // f=.25; output alpha=.25 + (1-.25)*.25=.4375 -> signed -.125.
        let first_pixels=json!([0.5,0.,0.,0., 0.5,0.,0.,0., 0.5,0.,0.,0., -0.125,0.,0.,0.]);
        let (prior,receipt)=observe(&policy,&initial,&Value::Null,first_pixels.as_array().unwrap(),&original,[4,2,2,1],[0,0,2],&mut b).unwrap();
        assert_eq!(receipt["recoveredIndependentAlphaSamples"],1);
        let mut updated=sample;
        updated["pixelIndex"]=json!(1);
        updated["usesGeneratedBackground"]=json!(true);
        let mut next=initial;
        next["frames"].as_array_mut().unwrap().push(json!({"frame":2,"sampleCount":1,"samples":[updated]}));
        let pixels=|last:f64|json!([0.5,0.,0.,0.,0.,0.5, 0.5,0.,0.,0.,0.,0.5,
                                    0.5,0.,0.,0.,0.,0.5, -0.125,0.,0.,0.,0.,last]);
        // The reused backdrop now has the same unknown source alpha .5:
        // .25+(1-.25)*.5=.625 -> signed .25.
        let (_,receipt)=observe(&policy,&next,&prior,pixels(0.25).as_array().unwrap(),&original,[4,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["actualMaterialReappearancesAfterVisibilityGap"],1);
        assert!(observe(&policy,&next,&prior,pixels(0.484375).as_array().unwrap(),&original,[4,3,2,1],[2,2,1],&mut b).is_err());
        next["frames"][2]["samples"][0]["completionSample"][3]=json!(0.25);
        // Same RGB and internally valid output alpha, but changing the
        // actual inferred source alpha from .5 to .625 cannot pass.
        assert!(observe(&policy,&next,&prior,pixels(0.484375).as_array().unwrap(),&original,[4,3,2,1],[2,2,1],&mut b).is_err());
        next["frames"][2]["samples"][0]["usesGeneratedBackground"]=json!(false);
        let (_,receipt)=observe(&policy,&next,&prior,pixels(1.).as_array().unwrap(),&original,[4,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["recoveredIndependentAlphaSamples"],0);
        assert_eq!(receipt["nonlinearOrNoninvertibleSamplesNotProved"],1);
    }

    #[test]
    fn noncoincident_material_checks_use_only_observable_same_chart_neighbours(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/5",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.05,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,
            "maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":512,"maximumNeighbourCandidates":16,
            "coordinateCharts":[{"chartId":"independent-rear-strip","region":"rear","originalOccluder":"front",
                "artworkSha256":"a".repeat(64),"sourceBounds":[0.,0.,1.,0.],
                "maximumCoordinateDistance":0.5,"maximumSourceGradient":0.2,"independentCalibration":{
                    "evidenceRoot":"calibration/independent-chart","revision":"independent-chart-revision",
                    "mediaSha256":"b".repeat(64),"partition":"protected-independent"}}]});
        let original=json!({"shape":[1,3,1,2],"values":[0.,0.,0.,0.,0.,0.]});
        let sample=json!({"region":"rear","originalOccluder":"front","sourceCoordinate":[0.25,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.25,0.25,0.25],
            "surfaceOpacity":1.,"usesGeneratedBackground":false,"pigmentOperationCount":0,"pigmentLaws":[]});
        let initial=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[
            {"frame":0,"sampleCount":1,"samples":[sample.clone()]},
            {"frame":1,"sampleCount":0,"samples":[]}]});
        let first_pixels=json!([0.25,0.25,0.,0., 0.25,0.25,0.,0., 0.25,0.25,0.,0.]);
        let (prior,_)=observe(&policy,&initial,&Value::Null,first_pixels.as_array().unwrap(),&original,[3,2,2,1],[0,0,2],&mut b).unwrap();
        let pixels=|last:f64|json!([0.25,0.25,0.,0.,0.,last, 0.25,0.25,0.,0.,0.,last, 0.25,0.25,0.,0.,0.,last]);
        let mut updated=sample.clone();
        updated["pixelIndex"]=json!(1);
        updated["sourceCoordinate"]=json!([0.375,0.]);
        updated["completionSample"]=json!([0.26,0.26,0.26]);
        let mut next=initial.clone();
        next["frames"].as_array_mut().unwrap().push(json!({"frame":2,"sampleCount":1,"samples":[updated]}));
        let (_,receipt)=observe(&policy,&next,&prior,pixels(0.26).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["localNoncoincidentNeighbourhood"]["verifiedPairs"],1);
        assert_eq!(receipt["actualRepeatedSourceCoordinateComparisons"],0);
        next["frames"][2]["samples"][0]["completionSample"]=json!([0.29,0.29,0.29]);
        let (_,receipt)=observe(&policy,&next,&prior,pixels(0.29).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["localNoncoincidentNeighbourhood"]["inconclusivePairs"],1);
        next["frames"][2]["samples"][0]["completionSample"]=json!([0.4,0.4,0.4]);
        assert!(observe(&policy,&next,&prior,pixels(0.4).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).is_err());
        next["frames"][2]["samples"][0]["originalOccluder"]=json!("another-original-occluder");
        let (_,receipt)=observe(&policy,&next,&prior,pixels(0.4).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["localNoncoincidentNeighbourhood"]["verifiedPairs"],0);

        let mut restricted=policy;
        restricted["maximumNeighbourCandidates"]=json!(1);
        let mut initial=initial;
        let mut second=sample;
        second["sourceCoordinate"]=json!([0.5,0.]);second["pixelIndex"]=json!(1);
        initial["frames"][0]["samples"].as_array_mut().unwrap().push(second);
        initial["frames"][0]["sampleCount"]=json!(2);
        let (prior,_)=observe(&restricted,&initial,&Value::Null,first_pixels.as_array().unwrap(),&original,[3,2,2,1],[0,0,2],&mut b).unwrap();
        next["frames"][2]["samples"][0]["originalOccluder"]=json!("front");
        next["frames"][2]["samples"][0]["completionSample"]=json!([0.26,0.26,0.26]);
        let (_,receipt)=observe(&restricted,&next,&prior,pixels(0.26).as_array().unwrap(),&original,[3,3,2,1],[2,2,1],&mut b).unwrap();
        assert_eq!(receipt["localNoncoincidentNeighbourhood"]["verifiedPairs"],0);
        assert_eq!(receipt["localNoncoincidentNeighbourhood"]["searchesBeyondSignedCandidateBudget"],1);
    }

    #[test]
    fn isolated_lower_layer_is_reopened_from_its_own_original_before_separation(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/6",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,
            "maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":512,"maximumNeighbourCandidates":16,
            "coordinateCharts":[],"maximumIsolatedBackingSamples":4,
            "isolatedBackings":[{"backingId":"isolated-rear-cloth","frontRegion":"ribbon","region":"rear-cloth",
                "originalOccluder":"original-front","artworkSha256":"a".repeat(64),"sourceRect":[0,0,1,1],
                "channels":4,"samples":[-0.5,0.75,0.,-0.5],"independentCalibration":{
                    "evidenceRoot":"calibration/isolated-original","revision":"isolated-original-revision",
                    "mediaSha256":"b".repeat(64),"partition":"protected-independent"}}]});
        let original=json!({"shape":[1,4,1,1],"values":[0.,0.,0.,1.]});
        let witness=json!({"region":"ribbon","originalOccluder":"original-front","sourceCoordinate":[0.,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.5,-0.25,0.25,0.],
            "currentLayer":2,"surfaceOpacity":0.5,"usesGeneratedBackground":false,"pigmentOperationCount":0,"pigmentLaws":[],
            "isolatedBacking":{"backingId":"isolated-rear-cloth","region":"rear-cloth","originalOccluder":"original-front",
                "sourceCoordinate":[0,0],"currentLayer":1,"originalCoverLayer":4,"surfaceOpacity":1.,"noInterveningLayers":true}});
        let mut input=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[{"frame":0,"sampleCount":1,"samples":[witness]}]});
        // Upper effective alpha = .25, lower = .25, resulting alpha
        // .4375. Colors below are exact rational expectations, not sampled
        // from the verifier or flattened original.
        let actual=json!([(1./14.),(5./28.),(1./7.),-0.125]);
        let (_,receipt)=observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).unwrap();
        assert_eq!(receipt["separatelyObservedBackingComparisons"],1);
        assert_eq!(receipt["recoveredIndependentAlphaSamples"],1);
        let reused_flattened_original=json!([0.125,-0.0625,0.0625,1.]);
        assert!(observe(&policy,&input,&Value::Null,reused_flattened_original.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).is_err());
        input["frames"][0]["samples"][0]["isolatedBacking"]["sourceCoordinate"]=json!([1,0]);
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).is_err());
        input["frames"][0]["samples"][0]["isolatedBacking"]["sourceCoordinate"]=json!([0,0]);
        input["frames"][0]["samples"][0]["isolatedBacking"]["noInterveningLayers"]=json!(false);
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).is_err());
    }

    #[test]
    fn isolated_subpixel_backing_uses_all_observed_premultiplied_taps(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let mut policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/7",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,
            "maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":512,"maximumNeighbourCandidates":16,
            "coordinateCharts":[],"maximumIsolatedBackingSamples":16,
            "isolatedBackings":[{"backingId":"isolated-rear-cloth","frontRegion":"ribbon","region":"rear-cloth",
                "originalOccluder":"original-front","artworkSha256":"a".repeat(64),"sourceRect":[0,0,2,2],
                "channels":4,"samples":[1.,-1.,0.,0.5, 0.,1.,0.5,0., 0.,-1.,0.5,0.5, 1.,-1.,0.,0.],
                "sampling":{"mode":"bounded-premultiplied-bilinear/1","maximumTapPremultipliedDifference":1.1},
                "independentCalibration":{"evidenceRoot":"calibration/isolated-original","revision":"isolated-original-revision",
                    "mediaSha256":"b".repeat(64),"partition":"protected-independent"}}]});
        let original=json!({"shape":[1,4,2,2],"values":vec![0.;16]});
        let witness=json!({"region":"ribbon","originalOccluder":"original-front","sourceCoordinate":[0.5,0.5],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.5,-0.25,0.25,0.],
            "currentLayer":2,"surfaceOpacity":0.5,"usesGeneratedBackground":false,"pigmentOperationCount":0,"pigmentLaws":[],
            "isolatedBacking":{"backingId":"isolated-rear-cloth","region":"rear-cloth","originalOccluder":"original-front",
                "sourceCoordinate":[0.5,0.5],"currentLayer":1,"originalCoverLayer":4,"surfaceOpacity":0.5,
                "noInterveningLayers":true,"sampling":"bounded-premultiplied-bilinear/1"}});
        let mut input=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[{"frame":0,"sampleCount":1,"samples":[witness]}]});
        // True filtered backing is [.625,.125,.25] at alpha .5;
        // the independently observed fully transparent tap may not affect
        // chroma. Layer opacity halves backing alpha before upper compositing.
        let actual=json!([(31./56.),0.,0.,0., (-5./56.),0.,0.,0., 0.25,0.,0.,0., -0.125,0.,0.,0.]);
        let (_,receipt)=observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,2,2],[0,0,1],&mut b).unwrap();
        assert_eq!(receipt["verifiedIsolatedBackingSubpixelComparisons"],1);
        assert_eq!(receipt["interpolatedValuesAreNotDirectSourceObservations"],true);
        let wrong_unassociated_color=json!([0.3,0.,0.,0., 0.1,0.,0.,0., 0.25,0.,0.,0., -0.125,0.,0.,0.]);
        assert!(observe(&policy,&input,&Value::Null,wrong_unassociated_color.as_array().unwrap(),&original,[4,1,2,2],[0,0,1],&mut b).is_err());
        input["frames"][0]["samples"][0]["isolatedBacking"]["sampling"]=json!("exact-lattice");
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,2,2],[0,0,1],&mut b).is_err());
        input["frames"][0]["samples"][0]["isolatedBacking"]["sampling"]=json!("bounded-premultiplied-bilinear/1");
        policy["isolatedBackings"][0]["sampling"]["maximumTapPremultipliedDifference"]=json!(0.9);
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,2,2],[0,0,1],&mut b).is_err());
        policy["isolatedBackings"][0]["sampling"]["maximumTapPremultipliedDifference"]=json!(1.1);
        policy["isolatedBackings"][0]["sourceRect"]=json!([0,0,1,2]);
        policy["isolatedBackings"][0]["samples"]=json!([1.,0., 0.,0.5, 0.,0.5, 1.,0.]);
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,2,2],[0,0,1],&mut b).is_err());
    }

    #[test]
    fn actual_ray_requires_every_distinct_protected_backing_in_composite_order(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let tile=|id:&str,region:&str,digest:&str,rgb:[f64;3]|json!({
            "backingId":id,"frontRegion":"ribbon","region":region,"originalOccluder":"original-front",
            "artworkSha256":"a".repeat(64),"sourceRect":[0,0,1,1],"channels":4,
            "samples":[rgb[0],rgb[1],rgb[2],-0.5],
            "sampling":{"mode":"bounded-premultiplied-bilinear/1","maximumTapPremultipliedDifference":1.},
            "independentCalibration":{"evidenceRoot":id,"revision":"protected-separated-observation",
                "mediaSha256":digest,"partition":"protected-independent"}});
        let mut policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/8",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,
            "maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":512,"maximumNeighbourCandidates":16,
            "coordinateCharts":[],"maximumIsolatedBackingSamples":8,
            "maximumBackedLayersPerRay":4,"maximumBackedRayCellsPerWindow":16,
            "isolatedBackings":[tile("protected-far","far",&"b".repeat(64),[-0.5,0.,0.5]),
                tile("protected-near","near",&"c".repeat(64),[0.5,0.5,0.])]});
        let original=json!({"shape":[1,4,1,1],"values":[0.,0.,0.,1.]});
        let proof=|id:&str,region:&str,layer:usize|json!({
            "backingId":id,"region":region,"originalOccluder":"original-front","sourceCoordinate":[0,0],
            "currentLayer":layer,"originalCoverLayer":4,"surfaceOpacity":1.,"noInterveningLayers":false,"sampling":"exact-lattice"});
        let witness=json!({"region":"ribbon","originalOccluder":"original-front","sourceCoordinate":[0.,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.5,-0.5,0.25,0.],
            "currentLayer":3,"surfaceOpacity":0.5,"usesGeneratedBackground":false,"pigmentOperationCount":0,"pigmentLaws":[],
            "isolatedBackingStack":[proof("protected-far","far",1),proof("protected-near","near",2)]});
        let cell=|region:&str,layer:usize,opacity:f64|json!({"region":region,"layer":layer,"surfaceOpacity":opacity,"pigmentCount":0,
            "points":[[-1.,-1.],[2.,-1.],[-1.,2.]],"original":[[-1.,-1.],[2.,-1.],[-1.,2.]],"flow":[0.,0.]});
        let mut input=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[{"frame":0,"sampleCount":1,"samples":[witness.clone()],
                "rayCells":[cell("near",2,1.),cell("ribbon",3,0.5),cell("far",1,1.)]}]});
        // Exact top/near/far contribution weights are 16/64, 12/64,
        // 9/64 respectively. Colors use independent rational evaluation.
        let actual=json!([(19./74.),(-2./37.),(17./74.),0.15625]);
        let (frontier,receipt)=observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).unwrap();
        assert_eq!(frontier["policySha256"],policy_identity(&policy,None,&mut b).unwrap());
        assert!(frontier.get("policy").is_none(),"retained windows must not duplicate independent tile pixels");
        let mut later=input.clone();
        let mut new_frame=later["frames"][0].clone();
        new_frame["frame"]=json!(1);
        later["frames"]=json!([new_frame]);
        assert!(observe(&policy,&later,&frontier,actual.as_array().unwrap(),&original,[4,1,1,1],[1,0,1],&mut b).is_ok());
        let mut changed_policy=policy.clone();
        changed_policy["isolatedBackings"][0]["samples"][0]=json!(-0.49);
        assert!(observe(&changed_policy,&later,&frontier,actual.as_array().unwrap(),&original,[4,1,1,1],[1,0,1],&mut b).is_err());
        assert_eq!(receipt["independentlyVerifiedStackPixels"],1);
        assert_eq!(receipt["reopenedSeparateBackingMembers"],2);
        assert_eq!(receipt["provedContributingBackingMembers"],2);
        input["frames"][0]["samples"][0]["isolatedBackingStack"].as_array_mut().unwrap().remove(0);
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).is_err());
        input["frames"][0]["samples"][0]=witness.clone();
        input["frames"][0]["samples"][0]["isolatedBackingStack"].as_array_mut().unwrap().reverse();
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).is_err());
        input["frames"][0]["samples"][0]=witness;
        input["frames"][0]["rayCells"].as_array_mut().unwrap().push(cell("ambiguous-separate-region",2,1.));
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).is_err());
        input["frames"][0]["rayCells"].as_array_mut().unwrap().pop();
        policy["isolatedBackings"][1]["independentCalibration"]["mediaSha256"]=json!("b".repeat(64));
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[4,1,1,1],[0,0,1],&mut b).is_err());
    }

    #[test]
    fn exact_clock_held_out_ray_checks_solved_inverse_geometry_even_without_revealed_sample(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let delay=json!({"numerator":1,"denominator":24});
        let layer=json!({"layer":2,"region":"moving-ribbon","materialCoordinate":[1.,0.],
            "maximumSourceCoordinateError":0.00001,"opacityInterval":[0.49,0.51]});
        let mut policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/9",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,
            "maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":512,"maximumNeighbourCandidates":16,
            "coordinateCharts":[],"maximumIsolatedBackingSamples":3,
            "maximumBackedLayersPerRay":4,"maximumBackedRayCellsPerWindow":16,
            "isolatedBackings":[{"backingId":"isolated-rear-cloth","frontRegion":"moving-ribbon","region":"rear-cloth",
                "originalOccluder":"original-front","artworkSha256":"a".repeat(64),"sourceRect":[0,0,1,1],
                "channels":3,"samples":[-0.5,0.75,0.],
                "sampling":{"mode":"bounded-premultiplied-bilinear/1","maximumTapPremultipliedDifference":1.},
                "independentCalibration":{"evidenceRoot":"separate-backing","revision":"isolated-original-revision",
                    "mediaSha256":"b".repeat(64),"partition":"protected-independent"}}],
            "heldOutRayTraces":[{"id":"held-out-at-one","artworkSha256":"a".repeat(64),"totalFrames":2,
                "frameDelay":delay,"frame":1,"pixel":[0,0],"requireVerifiedStack":false,"layers":[layer],
                "independentCalibration":{"evidenceRoot":"protected-capture","revision":"measured-original-revision",
                    "mediaSha256":"c".repeat(64),"partition":"protected-independent"}}]});
        let original=json!({"shape":[1,3,1,2],"values":[0.,0.,0.,0.,0.,0.]});
        let actual=json!([0.,0.,0.,0.,0.,0.]);
        let mut input=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"sequenceClock":{"totalFrames":2,"frameDelay":delay},
            "frames":[{"frame":0,"sampleCount":0,"samples":[],"rayCells":[]}]});
        let (prior,receipt)=observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[3,1,2,1],[0,0,1],&mut b).unwrap();
        assert_eq!(receipt["heldOutSolvedRayObservation"]["verifiedThroughCommittedFrontier"],0);
        // Missing observations are distinct from an actual empty roster.
        // Neither first publication nor resumed publication may bypass an
        // independently enrolled later ray by dropping the entire packet.
        assert!(workspace(&policy,&Value::Null,&Value::Null,&mut b).is_err());
        assert!(observe(&policy,&Value::Null,&Value::Null,actual.as_array().unwrap(),&original,[3,1,2,1],[0,0,1],&mut b).is_err());
        assert!(observe(&policy,&Value::Null,&Value::Null,actual.as_array().unwrap(),&original,[3,1,2,1],[1,0,1],&mut b).is_err());
        assert!(observe(&policy,&Value::Null,&prior,actual.as_array().unwrap(),&original,[3,1,2,1],[1,0,1],&mut b).is_err());
        input["frames"][0]["frame"]=json!(1);
        // Solved triangle translates the source by -1 on x. Independently
        // measured material coordinate at output pixel (0,0) is (1,0).
        let geometry=json!([{"region":"moving-ribbon","layer":2,"surfaceOpacity":0.5,"pigmentCount":0,
            "points":[[-1.,-1.],[2.,-1.],[-1.,2.]],"original":[[0.,-1.],[3.,-1.],[0.,2.]],"flow":[0.,0.]}]);
        input["frames"][0]["rayCells"]=geometry.clone();
        let (_,receipt)=observe(&policy,&input,&prior,actual.as_array().unwrap(),&original,[3,1,2,1],[1,0,1],&mut b).unwrap();
        assert_eq!(receipt["heldOutSolvedRayObservation"]["verifiedInCommittedWindow"],1);
        assert_eq!(receipt["heldOutSolvedRayObservation"]["verifiedThroughCommittedFrontier"],1);
        input["frames"][0]["rayCells"][0]["flow"]=json!([-0.25,0.]);
        assert!(observe(&policy,&input,&prior,actual.as_array().unwrap(),&original,[3,1,2,1],[1,0,1],&mut b).is_err());
        input["frames"][0]["rayCells"]=json!([]);
        assert!(observe(&policy,&input,&prior,actual.as_array().unwrap(),&original,[3,1,2,1],[1,0,1],&mut b).is_err());
        input["frames"][0]["rayCells"]=geometry;
        input["sequenceClock"]["frameDelay"]=json!({"numerator":1,"denominator":25});
        assert!(observe(&policy,&input,&prior,actual.as_array().unwrap(),&original,[3,1,2,1],[1,0,1],&mut b).is_err());
        input["sequenceClock"]["frameDelay"]=delay;
        policy["heldOutRayTraces"][0]["independentCalibration"]["mediaSha256"]=json!("b".repeat(64));
        assert!(observe(&policy,&input,&prior,actual.as_array().unwrap(),&original,[3,1,2,1],[1,0,1],&mut b).is_err());
    }

    #[test]
    fn actual_rgb_backings_apply_each_layer_opacity_over_proved_opaque_support(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let tile=|id:&str,region:&str,digest:&str,rgb:[f64;3]|json!({
            "backingId":id,"frontRegion":"ribbon","region":region,"originalOccluder":"original-front",
            "artworkSha256":"a".repeat(64),"sourceRect":[0,0,1,1],"channels":3,"samples":rgb,
            "sampling":{"mode":"bounded-premultiplied-bilinear/1","maximumTapPremultipliedDifference":1.},
            "independentCalibration":{"evidenceRoot":id,"revision":"protected-separated-observation",
                "mediaSha256":digest,"partition":"protected-independent"}});
        let policy=json!({"schema":"asterion.native-revealed-material-continuity-policy/8",
            "maximumAtlasSamples":16,"maximumWindowSamples":16,"maximumAppearanceDifference":0.001,
            "minimumEffectiveOpacity":0.1,"maximumSourceUncertainty":0.000001,
            "maximumPigmentLawsPerSample":6,"maximumLinearOutputError":0.00000000001,
            "maximumLinearSearchNodes":256,"maximumAlphaSearchNodes":512,"maximumNeighbourCandidates":16,
            "coordinateCharts":[],"maximumIsolatedBackingSamples":6,
            "maximumBackedLayersPerRay":4,"maximumBackedRayCellsPerWindow":16,
            "isolatedBackings":[tile("protected-far","far",&"b".repeat(64),[-0.5,0.,0.5]),
                tile("protected-near","near",&"c".repeat(64),[0.5,0.5,0.])]});
        let original=json!({"shape":[1,3,1,1],"values":[0.,0.,0.]});
        let proof=|id:&str,region:&str,layer:usize,opacity:f64|json!({
            "backingId":id,"region":region,"originalOccluder":"original-front","sourceCoordinate":[0,0],
            "currentLayer":layer,"originalCoverLayer":4,"surfaceOpacity":opacity,"noInterveningLayers":false,"sampling":"exact-lattice"});
        let witness=json!({"region":"ribbon","originalOccluder":"original-front","sourceCoordinate":[0.,0.],
            "pixelIndex":0,"completionWasGenerated":true,"completionSample":[0.5,-0.5,0.25],
            "currentLayer":3,"surfaceOpacity":0.5,"usesGeneratedBackground":false,"pigmentOperationCount":0,"pigmentLaws":[],
            "isolatedBackingStack":[proof("protected-far","far",1,1.),proof("protected-near","near",2,0.25)]});
        let cell=|region:&str,layer:usize,opacity:f64|json!({"region":region,"layer":layer,"surfaceOpacity":opacity,"pigmentCount":0,
            "points":[[-1.,-1.],[2.,-1.],[-1.,2.]],"original":[[-1.,-1.],[2.,-1.],[-1.,2.]],"flow":[0.,0.]});
        let mut input=json!({"schema":"asterion.native-artwork-revealed-material-samples/2",
            "sourceSha256":"a".repeat(64),"frames":[{"frame":0,"sampleCount":1,"samples":[witness],
                "rayCells":[cell("near",2,0.25),cell("ribbon",3,0.5),cell("far",1,1.)]}]});
        // Opaque far contributes 3/8, translucent near 1/8, upper 1/2.
        let actual=json!([0.125,-0.1875,0.3125]);
        let (_,receipt)=observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[3,1,1,1],[0,0,1],&mut b).unwrap();
        assert_eq!(receipt["provedContributingBackingMembers"],2);
        let foreground_ignores_near_opacity=json!([0.5,0.,0.125]);
        assert!(observe(&policy,&input,&Value::Null,foreground_ignores_near_opacity.as_array().unwrap(),&original,[3,1,1,1],[0,0,1],&mut b).is_err());
        input["frames"][0]["rayCells"][2]["surfaceOpacity"]=json!(0.75);
        input["frames"][0]["samples"][0]["isolatedBackingStack"][0]["surfaceOpacity"]=json!(0.75);
        assert!(observe(&policy,&input,&Value::Null,actual.as_array().unwrap(),&original,[3,1,1,1],[0,0,1],&mut b).is_err());
    }

}

#[cfg(test)]
mod cross_occluder_material_source_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn protected_common_chart_compares_real_noncoincident_material_through_two_original_covers(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let source="a".repeat(64);
        let chart=json!({"chartId":"ribbon-crossing","region":"ribbon","originalOccluder":["hair","sleeve"],
            "artworkSha256":source,"sourceBounds":[0.,0.,2.,1.],"maximumCoordinateDistance":1.,
            "maximumSourceGradient":0.001,"independentCalibration":{"partition":"protected-independent",
                "evidenceRoot":"independent/pigment","revision":"exact-pigment-r4","mediaSha256":"b".repeat(64)}});
        let rows=json!([chart]);
        assert!(Chart::enrolled(&rows,3,2,false,false,&mut b).is_err());
        let charts=Chart::enrolled(&rows,3,2,false,true,&mut b).unwrap();
        let hidden=|cover:&str,x:f64|Key{region:"ribbon".into(),occluder:cover.into(),position:[x.to_bits(),0]};
        let old=hidden("hair",0.5);let reopened=hidden("sleeve",0.75);let unrelated=hidden("other",0.75);
        let stable=intervals(&[0.125,0.25,0.5]);let conflicting=intervals(&[0.8,-0.5,0.]);
        let raw=BTreeMap::from([(old,Entry{first:1,last:1,first_sample:stable.clone(),last_sample:stable.clone()})]);
        let mut checks=NeighbourObservation::default();
        checks.observe(&charts,&source,&raw,&reopened,4,&stable,16,0.01,&mut b).unwrap();
        assert_eq!(checks.cross_occluder,1);
        assert!(checks.observe(&charts,&source,&raw,&reopened,4,&conflicting,16,0.01,&mut b).is_err());
        let mut not_enrolled=NeighbourObservation::default();
        not_enrolled.observe(&charts,&source,&raw,&unrelated,4,&conflicting,16,0.01,&mut b).unwrap();
        assert_eq!(not_enrolled.cross_occluder,0);
        let mut duplicate=rows.clone();duplicate[0]["originalOccluder"]=json!(["hair","hair"]);
        assert!(Chart::enrolled(&duplicate,3,2,false,true,&mut b).is_err());
    }
}

#[cfg(test)]
mod mixed_original_backing_source_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn exact_affine_source_contract_checks_all_corners_and_never_admits_resampling(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let mut lattice=json!({"matrix":[[1,1],[0,2]],"offset":[-1,-1],
            "captureBounds":[0,0,6,5],"maximumResamplingError":0});
        assert!(check_registered_source_lattice(&lattice,[1,1,3,2],&mut b).is_ok());
        lattice["captureBounds"]=json!([0,0,4,5]);
        assert!(check_registered_source_lattice(&lattice,[1,1,3,2],&mut b).is_err());
        lattice["captureBounds"]=json!([0,0,6,5]);
        lattice["maximumResamplingError"]=json!(0.01);
        assert!(check_registered_source_lattice(&lattice,[1,1,3,2],&mut b).is_err());
        lattice["maximumResamplingError"]=json!(0);
        lattice["matrix"]=json!([[1,1],[2,2]]);
        assert!(check_registered_source_lattice(&lattice,[1,1,3,2],&mut b).is_err());
    }

    #[test]
    fn exact_perspective_checks_actual_interior_not_just_integral_corners(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let mut lattice=json!({"matrix":[[12,0],[0,12]],"offset":[0,0],"denominator":[1,0,2],
            "captureBounds":[0,0,7,13],"maximumResamplingError":0});
        assert!(check_registered_source_lattice(&lattice,[0,0,3,3],&mut b).is_ok());
        // Every corner still lands exactly. Internal x==1 needs a fraction.
        lattice["matrix"]=json!([[8,0],[0,8]]);
        assert!(check_registered_source_lattice(&lattice,[0,0,3,3],&mut b).is_err());
        lattice["matrix"]=json!([[12,0],[0,12]]);
        lattice["denominator"]=json!([-1,0,2]);
        assert!(check_registered_source_lattice(&lattice,[0,0,3,3],&mut b).is_err());
    }

    #[test]
    fn inferred_color_views_never_stand_in_for_original_backing_or_independent_ray_measurements(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let source="a".repeat(64);
        let delay=json!({"numerator":1,"denominator":24});
        let mut policy=json!({"coordinateCharts":[],"isolatedBackings":[],
            "inferredMaterialViewPins":[{"evidenceRoot":"color-holdout","revision":"exact","mediaSha256":"b".repeat(64)}],
            "heldOutRayTraces":[{"id":"geometry-holdout","artworkSha256":source,"totalFrames":2,
                "frameDelay":delay,"frame":0,"pixel":[0,0],"requireVerifiedStack":false,
                "layers":[{"layer":1,"region":"rear","materialCoordinate":[0.,0.],
                           "maximumSourceCoordinateError":0.001,"opacityInterval":[0.9,1.]}],
                "independentCalibration":{"evidenceRoot":"alias-of-color-holdout","revision":"exact",
                    "mediaSha256":"b".repeat(64),"partition":"protected-independent"}}]});
        let parameters=StackLimits{layers:4,cells:10};
        let input=json!({"sequenceClock":{"totalFrames":2,"frameDelay":delay}});
        assert!(load_backings(&policy,16,2,2,true,true,None,&mut b).unwrap().is_empty());
        assert!(HeldOutRays::enrolled(&policy,&input,&source,2,2,parameters,&mut b).is_err());
        policy["heldOutRayTraces"][0]["independentCalibration"]["mediaSha256"]=json!("c".repeat(64));
        assert!(HeldOutRays::enrolled(&policy,&input,&source,2,2,parameters,&mut b).is_ok());
    }

    #[test]
    fn registered_consensus_reopens_each_original_tap_and_preserves_a_measured_color(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<24,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let source="a".repeat(64);
        let tile=|id:&str,media:&str,red:[f64;2]|json!({
            "backingId":id,"frontRegion":"ribbon","region":"rear","originalOccluder":"mask",
            "artworkSha256":source,"sourceRect":[0,0,2,1],"channels":4,
            "samples":[red[0],red[1],0.,0.,0.,0.,1.,1.],
            "sampling":{"mode":"bounded-premultiplied-bilinear/1","maximumTapPremultipliedDifference":1.},
            "independentCalibration":{"evidenceRoot":id,"revision":"protected-original",
                "mediaSha256":media,"partition":"protected-independent"}});
        let mut policy=json!({"isolatedBackings":[tile("view-b",&"c".repeat(64),[0.1328125,0.3828125]),
            tile("view-a",&"b".repeat(64),[0.125,0.375])]});
        let limits=Some(BackingConsensus{minimum:2,maximum:3,disagreement:0.02});
        policy["isolatedBackings"][1]["independentCalibration"]["registrationCalibration"]=json!({
            "evidenceRoot":"raw-first-registration","mediaSha256":"d".repeat(64),"revision":"immutable-solved-lattice"});
        assert!(load_backings(&policy,16,2,1,true,false,limits,&mut b).is_err());
        let front=json!({"region":"ribbon","currentLayer":2,"usesGeneratedBackground":false});
        let mut proof=json!({"backingId":"view-a","region":"rear","originalOccluder":"mask",
            "sourceCoordinate":[0.5,0.],"sampling":"bounded-premultiplied-bilinear/1",
            "currentLayer":1,"originalCoverLayer":4,"surfaceOpacity":1.,
            "noInterveningLayers":false,"registeredBackingViews":["view-a","view-b"]});
        let observations=load_backings(&policy,16,2,1,true,true,limits,&mut b).unwrap();
        let (color,fractional)=backing_sample(&observations,&proof,&front,&source,4,true,true,limits,&mut b).unwrap();
        assert!(fractional&&contains(color[0],0.25)&&!contains(color[0],0.25390625));
        proof["registeredBackingViews"]=json!(["view-b","view-a"]);
        assert!(backing_sample(&observations,&proof,&front,&source,4,true,true,limits,&mut b).is_err());
        proof["registeredBackingViews"]=json!(["view-a"]);
        assert!(backing_sample(&observations,&proof,&front,&source,4,true,true,limits,&mut b).is_err());
        proof["registeredBackingViews"]=json!(["view-a","view-b"]);
        // Opposite tap errors would give exactly the same filtered RGB.
        policy["isolatedBackings"][0]["samples"][0]=json!(0.5);
        policy["isolatedBackings"][0]["samples"][1]=json!(0.);
        let observations=load_backings(&policy,16,2,1,true,true,limits,&mut b).unwrap();
        assert!(backing_sample(&observations,&proof,&front,&source,4,true,true,limits,&mut b).is_err());
        policy["isolatedBackings"][0]["independentCalibration"]["mediaSha256"]=json!("b".repeat(64));
        assert!(load_backings(&policy,16,2,1,true,true,limits,&mut b).is_err());
    }

    #[test]
    fn directly_visible_moving_backing_reopens_actual_nonlattice_original_footprint(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let original=[[0.,0.],[2.,0.],[0.,2.]];
        let still=RayCell{region:"ribbon",layer:1,points:original,original,flow:[0.;2],opacity:1.,pigment:0,laws:None};
        let moved=RayCell{region:"ribbon",layer:1,points:[[0.,0.],[4.,0.],[0.,4.]],original,flow:[0.;2],opacity:0.5,pigment:0,laws:None};
        let rgba=json!([-1.,1.,0.,-1.,1.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.,0.,
            0.25,0.25,0.25,0.25,0.25,0.25,0.25,0.25,0.25,
            1.,1.,1.,1.,1.,1.,1.,1.,1.]);
        let mut proof=json!({"region":"ribbon","currentLayer":1,"surfaceOpacity":0.5,
            "sourceKind":"visible-original-footprint","sourceCoordinate":[0.5,0.5]});
        let cells=[still];
        let context=OriginalBacking{cells:&cells,values:rgba.as_array().unwrap(),width:3,height:3};
        let (sample,subpixel)=context.sample(&moved,&proof,[1.,1.],4,&mut b).unwrap();
        assert!(subpixel&&contains(sample[0],0.)&&contains(sample[2],0.25)&&contains(sample[3],0.));
        let cover=RayCell{region:"front",layer:5,points:original,original,flow:[0.;2],opacity:0.5,pigment:0,laws:None};
        let conflicting=[RayCell{region:"ribbon",layer:1,points:original,original,flow:[0.;2],opacity:1.,pigment:0,laws:None},cover];
        let context=OriginalBacking{cells:&conflicting,values:rgba.as_array().unwrap(),width:3,height:3};
        assert!(context.sample(&moved,&proof,[1.,1.],4,&mut b).is_err());
        proof["sourceCoordinate"]=json!([0.75,0.5]);
        let context=OriginalBacking{cells:&cells,values:rgba.as_array().unwrap(),width:3,height:3};
        assert!(context.sample(&moved,&proof,[1.,1.],4,&mut b).is_err());
    }

    #[test]
    fn measured_hidden_tile_cannot_cross_the_original_occluder_boundary_with_only_a_centre_match(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let original=[[0.,0.],[2.,0.],[0.,2.]];
        let original_cover=[[0.,0.],[1.5,0.],[0.,1.5]];
        let pixel_values=vec![json!(0.);36];
        let policy=|region:&'static str,layer,points|RayCell{region,layer,points,original:points,flow:[0.;2],opacity:1.,pigment:0,laws:None};
        let moved=RayCell{region:"ribbon",layer:1,points:[[0.,0.],[4.,0.],[0.,4.]],original,flow:[0.;2],opacity:0.5,pigment:0,laws:None};
        let proof=json!({"region":"ribbon","originalOccluder":"cover","originalCoverLayer":4,
            "currentLayer":1,"surfaceOpacity":0.5,"sourceCoordinate":[0.5,0.5]});
        let full=[policy("ribbon",1,original),policy("cover",4,original)];
        let valid=OriginalBacking{cells:&full,values:&pixel_values,width:3,height:3};
        assert!(valid.check_hidden_footprint(&moved,&proof,[1.,1.],&mut b).is_ok());
        let partial=[policy("ribbon",1,original),policy("cover",4,original_cover)];
        let unsafe_footprint=OriginalBacking{cells:&partial,values:&pixel_values,width:3,height:3};
        assert!(unsafe_footprint.check_hidden_footprint(&moved,&proof,[1.,1.],&mut b).is_err());
    }


    #[test]
    fn only_a_proved_opaque_original_backing_may_hide_an_unobserved_deeper_member(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let still=[[0.,0.],[2.,0.],[0.,2.]];
        let points=[[0.,0.],[4.,0.],[0.,4.]];
        let cell=|region:&'static str,layer,opacity,points|RayCell{region,layer,points,original:still,flow:[0.;2],opacity,pigment:0,laws:None};
        let original=[cell("near",2,1.,still)];
        let rgba=vec![json!(1.);36];
        let sources=OriginalBacking{cells:&original,values:&rgba,width:3,height:3};
        let mut posed=[cell("unmeasured-deep",1,1.,points),cell("near",2,1.,points),cell("front",3,0.5,points)];
        let source="a".repeat(64);
        let front=json!({"region":"front","currentLayer":3,"surfaceOpacity":0.5,"pigmentOperationCount":0,"sourceCoordinate":[0.5,0.5]});
        let mut proof=json!([{"region":"near","currentLayer":2,"surfaceOpacity":1.,
            "sourceKind":"visible-original-footprint","sourceCoordinate":[0.5,0.5]}]);
        let limit=StackLimits{layers:4,cells:10};
        let result=backing_stack(&BTreeMap::new(),&proof,&front,&source,4,&posed,[1.,1.],limit,Some(&sources),None,&mut b).unwrap();
        assert_eq!(result.masked_members,1);
        assert!(contains(result.color[0],1.));
        posed[1].opacity=0.75;
        proof[0]["surfaceOpacity"]=json!(0.75);
        assert!(backing_stack(&BTreeMap::new(),&proof,&front,&source,4,&posed,[1.,1.],limit,Some(&sources),None,&mut b).is_err());
    }

}
