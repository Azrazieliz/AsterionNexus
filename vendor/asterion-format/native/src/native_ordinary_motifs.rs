//! E08 ordinary unsupervised local vocabulary. Acquired region embeddings
//! are the input, not names, labels, tags, or an external annotation. One
//! fit pair learns a directional prototype and its own contrast cutoff.
//! Held and query sources cannot update the fitted direction. Recurring
//! visual evidence is not semantic identity or calibrated class membership.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use sha2::{Digest,Sha256};
use std::collections::BTreeSet;
use std::sync::atomic::AtomicBool;

const PROJECTION: &str = "asterion.e08-ordinary-region-projection/1";
const MODEL: &str = "asterion.e08-ordinary-motif/1";

fn n(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_SHAPE: ordinary region dimension")?)?)}
fn digest(v:&Value)->Result<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||matches!(x,b'a'..=b'f')))
        .ok_or_else(||"E_EVIDENCE: ordinary original key".into())
}
fn encode(v:&[f64])->Option<String>{
    let scale=v.iter().map(|x|x.abs()).fold(0.,f64::max);
    if scale==0.||!scale.is_finite(){return None;}
    const HEX:&[u8;16]=b"0123456789abcdef";
    let mut out=String::with_capacity(v.len().checked_mul(2)?);
    for &x in v{
        let byte=((x/scale*127.).round().clamp(-127.,127.) as i8)as u8;
        out.push(HEX[(byte>>4)as usize]as char);out.push(HEX[(byte&15)as usize]as char);
    }
    Some(out)
}
fn normalize(v:&mut [f64])->bool{
    let norm=v.iter().map(|x|x*x).sum::<f64>().sqrt();
    if norm==0.||!norm.is_finite(){return false;}
    for x in v{*x/=norm;}true
}
fn decode(s:&Value,d:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    b.charge(u64::try_from(d)?,c)?;
    let wire=s.as_str().ok_or("E_TYPE: ordinary quantized direction")?;
    if wire.len()!=d.checked_mul(2).ok_or("E_LIMIT: direction extent")?{return Err("E_SHAPE: ordinary quantized direction".into())}
    fn digit(x:u8)->Result<u8>{
        match x { b'0'..=b'9'=>Ok(x-b'0'), b'a'..=b'f'=>Ok(x-b'a'+10), _=>Err("E_TYPE: ordinary quantized direction alphabet".into()) }
    }
    let mut out=Vec::with_capacity(d);
    for x in wire.as_bytes().chunks_exact(2){
        let v=((digit(x[0])?<<4)|digit(x[1])?)as i8;
        if v==-128{return Err("E_NUMERIC: ordinary direction quantization".into())}
        out.push(f64::from(v));
    }
    if !normalize(&mut out){return Err("E_NUMERIC: empty ordinary direction".into())}
    Ok(out)
}
fn similarity(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if a.len()!=z.len(){return Err("E_SHAPE: ordinary learned encoder mismatch".into())}
    b.charge(a.len()as u64,c)?;
    Ok(a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().clamp(-1.,1.))
}

/// Store only the compact angular encoding from the actual native tensor.
/// Relative int8 rounding is a representation choice; all fitting and
/// qualifying comparisons use that SAME decoded direction, not a silently
/// higher-precision teacher. Region indices are actual row addresses, not
/// inferred object boundaries. No arbitrary image or channel limit.
pub(crate) fn project(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let f=&q["features"];
    let shape=f["shape"].as_array().filter(|a|a.len()==3).ok_or("E_SHAPE: ordinary native feature tensor")?;
    let (one,rows,d)=(n(&shape[0])?,n(&shape[1])?,n(&shape[2])?);
    if one!=1||rows==0||d<2{return Err("E_SHAPE: ordinary native feature tensor".into())}
    let vals=f["values"].as_array().filter(|a|Some(a.len())==rows.checked_mul(d)).ok_or("E_SHAPE: complete ordinary features")?;
    let bytes=(rows as u64).checked_mul((d as u64).checked_mul(2).and_then(|v|v.checked_add(320)).ok_or("E_LIMIT: projection")?)
        .and_then(|v|v.checked_add((d as u64).checked_mul(8)?)).ok_or("E_LIMIT: projection")?;
    b.reserve(bytes)?;
    let mut out=Vec::new();
    for (i,row) in vals.chunks_exact(d).enumerate(){
        b.charge(d as u64,c)?;
        let x=row.iter().map(|x|x.as_f64().filter(|y|y.is_finite()).ok_or_else(||"E_NUMERIC: ordinary native feature".into())).collect::<Result<Vec<_>>>()?;
        if let Some(wire)=encode(&x){out.push(json!({"region":i,"direction":wire}));}
    }
    Ok(json!({"schema":PROJECTION,"encoding":"relative-symmetric-int8/1","dimension":d,"sourceRegionRows":rows,
        "regions":out,"semanticLabelEstablished":false,"canonicalWrite":false}))
}

/// Raw acquired pyramid has a dense field rather than a qualified subject
/// partition. Pool actual native feature cells into complete spatial
/// apertures, then split above-median textured blocks for more detail.
/// This is a local learned representation, not a source image size limit
/// or a claim that the resulting apertures segment semantic objects.
pub(crate) fn project_field(field:&crate::owned_inference::Tensor,extent:[u64;2],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let [one,d,h,w]=field.shape.as_slice()else{return Err("E_SHAPE: ordinary raw learned field".into())};
    let (d,h,w)=(*d,*h,*w);
    if *one!=1||d<2||h==0||w==0||extent.contains(&0){return Err("E_SHAPE: ordinary raw learned field".into())}
    // Every raw feature cell contributes; block width is in the actual
    // feature lattice. Detail selection is based on measured latent
    // residual, not semantic annotations or a fixed maximum source size.
    let block=4usize;
    let mut coarse=Vec::new();
    let mut residuals=Vec::new();
    let bytes=(h as u64).checked_mul(w as u64).and_then(|v|v.checked_mul(32)).and_then(|v|v.checked_add((d as u64).checked_mul(32)?)).ok_or("E_LIMIT: raw aperture basis")?;
    b.reserve(bytes)?;
    let value=|channel:usize,y:usize,x:usize|f64::from(field.values[channel*h*w+y*w+x]);
    for y in (0..h).step_by(block){for x in (0..w).step_by(block){
        let bottom=(y+block).min(h);let right=(x+block).min(w);
        let mut variance=0.;
        let count=(bottom-y)*(right-x);
        for channel in 0..d{
            let(mut sum,mut sq)=(0.,0.);
            for yy in y..bottom{for xx in x..right{let v=value(channel,yy,xx);sum+=v;sq+=v*v;}}
            variance+=(sq/count as f64-(sum/count as f64).powi(2)).max(0.);
        }
        b.charge((d as u64).checked_mul(count as u64).ok_or("E_LIMIT: raw feature variance")?,c)?;
        coarse.push(([x,y,right,bottom],variance));residuals.push(variance);
    }}
    residuals.sort_by(f64::total_cmp);
    let median=*residuals.get(residuals.len()/2).ok_or("E_EVIDENCE: ordinary raw aperture basis")?;
    let mut regions=Vec::new();let mut region=0usize;
    for ([x,y,right,bottom],variance) in coarse{
        let detail=variance>median&&variance>0.&&(right-x>2||bottom-y>2);
        let stride=if detail{2}else{block};
        for yy in (y..bottom).step_by(stride){for xx in (x..right).step_by(stride){
            let y1=(yy+stride).min(bottom);let x1=(xx+stride).min(right);
            let mut direction=vec![0.;d];
            let count=(y1-yy)*(x1-xx);
            for channel in 0..d{for jy in yy..y1{for jx in xx..x1{direction[channel]+=value(channel,jy,jx);}}}
            b.charge((d as u64).checked_mul(count as u64).ok_or("E_LIMIT: raw aperture projection")?,c)?;
            if let Some(wire)=encode(&direction){
                // Cell coverage mapped to actual oriented original space.
                // This is a feature aperture only, never a subject mask.
                let map=|i:usize,extent:u64,grid:usize|((i as u128*extent as u128)/grid as u128)as u64;
                let x0=map(xx,extent[1],w);let y0=map(yy,extent[0],h);
                let xe=map(x1,extent[1],w);let ye=map(y1,extent[0],h);
                if xe>x0&&ye>y0{
                    b.reserve((d as u64).checked_mul(2).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: raw aperture result")?)?;
                    regions.push(json!({"region":region,"direction":wire,"sourceBounds":[x0,y0,xe-x0,ye-y0]}));
                }
            }
            region=region.checked_add(1).ok_or("E_LIMIT: raw aperture rows")?;
        }}
    }
    Ok(json!({"schema":PROJECTION,"encoding":"relative-symmetric-int8/1","dimension":d,"sourceRegionRows":region,
        "regions":regions,"sourceExtent":extent,"fieldExtent":[h,w],"semanticLabelEstablished":false,"canonicalWrite":false}))
}

struct Rows { d:usize, local:Vec<(usize,Vec<f64>)>, whole:Option<Vec<f64>> }
impl Rows {
    fn read(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if v["schema"]!=PROJECTION||v["encoding"]!="relative-symmetric-int8/1"||
            v["semanticLabelEstablished"]!=false||v["canonicalWrite"]!=false{return Err("E_SCOPE: ordinary region projection".into())}
        let (d,extent)=(n(&v["dimension"])?,n(&v["sourceRegionRows"])?);
        if d<2||extent==0{return Err("E_SHAPE: ordinary projection dimension".into())}
        let rows=v["regions"].as_array().ok_or("E_SHAPE: ordinary region rows")?;
        let amount=(rows.len() as u64).checked_add(1).and_then(|v|v.checked_mul((d as u64).checked_mul(8)?.checked_add(256)?)).ok_or("E_LIMIT: ordinary projection")?;
        b.reserve(amount)?;
        let mut local=Vec::new();let mut seen=BTreeSet::new();let mut whole=vec![0.;d];
        for row in rows{
            let i=n(&row["region"])?;
            if i>=extent||!seen.insert(i){return Err("E_SCOPE: ordinary source region row".into())}
            let x=decode(&row["direction"],d,b,c)?;
            for (a,z) in whole.iter_mut().zip(&x){*a+=z;}
            local.push((i,x));
        }
        let whole=if normalize(&mut whole){Some(whole)}else{None};
        Ok(Self{d,local,whole})
    }
    fn score(&self,center:&[f64],match_i:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64,f64)>>{
        let Some(whole)=self.whole.as_ref()else{return Ok(None)};
        let whole=similarity(center,whole,b,c)?;
        let positive=similarity(center,&self.local[match_i].1,b,c)?;
        let mut other=f64::NEG_INFINITY;
        for (i,(_,v)) in self.local.iter().enumerate(){if i!=match_i{other=other.max(similarity(center,v,b,c)?);}}
        if !other.is_finite(){return Ok(None)}
        Ok(Some((positive,whole,other)))
    }
}
const KEYS:[&str;5]=["source","group","raster","location","projectionDigest"];
fn held(group:&str)->bool{
    let digest=Sha256::digest(format!("e08-ordinary-local-holdout/1:{group}").as_bytes());
    u32::from_be_bytes([digest[0],digest[1],digest[2],digest[3]])%4==0
}
fn pin(row:&Value,partition:&str)->Result<Value>{
    if row["partition"]!=partition{return Err("E_SCOPE: ordinary pre-partitioned source".into())}
    let mut result=json!({"partition":partition});
    for key in KEYS{
        result[key]=json!(digest(&row[key])?);
    }
    if partition!="query"&&held(digest(&row["group"])?)!=(partition=="held"){
        return Err("E_EVIDENCE: ordinary source group partition changed".into())
    }
    if let Some(hash)=row["perceptualHash"].as_str(){
        if hash.is_empty()||!hash.bytes().all(|x|x.is_ascii_digit()||matches!(x,b'a'..=b'f')){return Err("E_EVIDENCE: ordinary source fingerprint".into())}
        result["perceptualHash"]=json!(hash);
    }
    Ok(result)
}
fn disjoint(a:&Value,z:&Value)->bool{
    if !KEYS.iter().all(|&k|a[k]!=z[k]){return false;}
    if let (Some(a),Some(z))=(a["perceptualHash"].as_str(),z["perceptualHash"].as_str()){
        if a.len()==z.len(){
            let digit=|x: u8|if x.is_ascii_digit(){x-b'0'}else{x-b'a'+10};
            // Reuse ordinary visual near-variant threshold. This excludes
            // likely duplicate originals from a study comparison, not from
            // Library, retrieval or a character's recognized identity.
            let d=a.bytes().zip(z.bytes()).map(|(x,y)|(digit(x)^digit(y)).count_ones()).sum::<u32>();
            if d<=4{return false;}
        }
    }
    true
}
#[derive(Clone,Copy)]
struct Best{index:usize,first:f64,second:f64}
impl Best{
    fn new()->Self{Self{index:0,first:f64::NEG_INFINITY,second:f64::NEG_INFINITY}}
    fn add(&mut self,i:usize,v:f64){
        if v>self.first{self.second=self.first;self.first=v;self.index=i;}
        else{self.second=self.second.max(v);}
    }
    fn strict(self)->bool{self.first>self.second&&self.first>0.&&self.second.is_finite()}
}

/// Fit all distinct reciprocal local matches from two actual discovery
/// views. Candidate directions and cutoffs derive only from these two
/// fit sources' same-image competitors and whole-image context; no held
/// group participates. Duplicate regions/ties are inconclusive.
pub(crate) fn fit(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let inputs=q["sources"].as_array().filter(|x|x.len()==2).ok_or("E_SCOPE: two actual study originals")?;
    let pa=pin(&inputs[0],"study")?;let pz=pin(&inputs[1],"study")?;
    if !disjoint(&pa,&pz){return Err("E_EVIDENCE: duplicate ordinary original or representation".into())}
    let a=Rows::read(&inputs[0]["projection"],b,c)?;let z=Rows::read(&inputs[1]["projection"],b,c)?;
    let mut models=Vec::new();
    if a.d!=z.d{return Err("E_SHAPE: ordinary feature space".into())}
    if a.local.len()<2||z.local.len()<2||a.whole.is_none()||z.whole.is_none(){return Ok(json!({"models":models,"canonicalWrite":false}))}
    let whole=similarity(a.whole.as_ref().unwrap(),z.whole.as_ref().unwrap(),b,c)?;
    b.reserve((a.local.len()as u64).checked_add(z.local.len()as u64).and_then(|x|x.checked_mul(48)).ok_or("E_LIMIT: reciprocal matches")?)?;
    let mut left=vec![Best::new();a.local.len()];let mut right=vec![Best::new();z.local.len()];
    for (i,(_,v)) in a.local.iter().enumerate(){
        for (j,(_,w)) in z.local.iter().enumerate(){
            let s=similarity(v,w,b,c)?;
            left[i].add(j,s);right[j].add(i,s);
        }
    }
    for (i,m) in left.iter().copied().enumerate(){
        let j=m.index;
        if !m.strict()||!right[j].strict()||right[j].index!=i||m.first<=whole{continue;}
        let fitted=b.with_live_scope(|b|{
            b.reserve((a.d as u64).checked_mul(24).ok_or("E_LIMIT: ordinary center")?)?;
            b.charge(a.d as u64,c)?;
            let sum=a.local[i].1.iter().zip(&z.local[j].1).map(|(x,y)|x+y).collect::<Vec<_>>();
            let Some(encoded)=encode(&sum)else{return Ok(None)};
            let center=decode(&json!(encoded),a.d,b,c)?;
            let Some((ap,aw,ao))=a.score(&center,i,b,c)?else{return Ok(None)};
            let Some((zp,zw,zo))=z.score(&center,j,b,c)?else{return Ok(None)};
            let low=ap.min(zp);let high=aw.max(ao).max(zw).max(zo).max(0.);
            if low<=high{return Ok(None)}
            let cutoff=high+(low-high)*0.5;
            Ok(Some(json!({"schema":MODEL,"dimension":a.d,"direction":encoded,"cutoff":cutoff,
                "fit":[pa.clone(),pz.clone()],"fitRows":[a.local[i].0,z.local[j].0],
                "fitMinimum":low,"fitCompetition":high,"pairSimilarity":m.first,"pairWholeControl":whole,
                "heldConsumedByFit":false,"semanticLabelEstablished":false,"canonicalWrite":false})))
        })?;
        if let Some(model)=fitted{
            b.reserve((a.d as u64).checked_mul(2).and_then(|x|x.checked_add(2048)).ok_or("E_LIMIT: ordinary motif")?)?;
            models.push(model);
        }
    }
    Ok(json!({"models":models,"canonicalWrite":false}))
}

/// Test a learned direction on an ordinary held/query view. Query never
/// changes the center or the fitted cutoff. The highest local region must
/// win against BOTH the current original's context and its local rivals.
/// A nonmatch is not a negative semantic annotation.
pub(crate) fn observe(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let phase=q["phase"].as_str().filter(|s|matches!(*s,"held"|"query"|"study")).ok_or("E_SCOPE: ordinary motif observation phase")?;
    let source=&q["source"];
    let p=pin(source,phase)?;
    let r=Rows::read(&source["projection"],b,c)?;
    let models=q["models"].as_array().ok_or("E_SHAPE: ordinary motif candidates")?;
    let mut matches=Vec::new();let mut compared=Vec::new();
    let Some(whole)=r.whole.as_ref()else{return Ok(json!({"matches":matches,"compared":compared,"canonicalWrite":false}))};
    if r.local.len()<2{return Ok(json!({"matches":matches,"compared":compared,"canonicalWrite":false}))}
    for model in models{
        b.charge(1,c)?;
        let m=&model["model"];
        let id=digest(&model["id"])?;
        if m["schema"]!=MODEL||m["heldConsumedByFit"]!=false||m["semanticLabelEstablished"]!=false||m["canonicalWrite"]!=false{return Err("E_SCOPE: ordinary learned motif".into())}
        let cutoff=m["cutoff"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<1.).ok_or("E_NUMERIC: fitted ordinary cutoff")?;
        let fitted=m["fit"].as_array().filter(|a|a.len()==2).ok_or("E_SCOPE: actual ordinary fit pair")?;
        let a=pin(&fitted[0],"study")?;let z=pin(&fitted[1],"study")?;
        if !disjoint(&a,&z){return Err("E_EVIDENCE: ordinary motif fit alias".into())}
        if !disjoint(&p,&a)||!disjoint(&p,&z)||n(&m["dimension"])?!=r.d{continue;}
        let hit=b.with_live_scope(|b|{
            b.reserve((r.d as u64).checked_mul(8).ok_or("E_LIMIT: motif comparison")?)?;
            let center=decode(&m["direction"],r.d,b,c)?;
            let baseline=similarity(&center,whole,b,c)?;
            let mut best=Best::new();
            for(i,(_,row))in r.local.iter().enumerate(){best.add(i,similarity(&center,row,b,c)?);}
            if best.strict()&&best.first>cutoff&&best.first>baseline{
                Ok(Some(json!({"id":id,"region":r.local[best.index].0,
                    "similarity":best.first,"wholeControl":baseline,"localControl":best.second,"cutoff":cutoff,
                    "margin":best.first-cutoff.max(baseline).max(best.second)})))
            }else{Ok(None)}
        })?;
        b.reserve(96)?;compared.push(id);
        if let Some(hit)=hit{b.reserve(768)?;matches.push(hit);}
    }
    Ok(json!({"matches":matches,"compared":compared,"canonicalWrite":false}))
}

/// This is deliberately weak, image-level semantics from ordinary source
/// tags: did a tagged publication topic recur more often among actual
/// matching local views than among the other compared, explicitly tagged
/// originals? Missing tags and nonmatching regions are NOT semantic
/// negatives, and no association is a localized label. Rank by the study
/// split only, then require corroboration in a separate held split.
pub(crate) fn associate(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let totals=&q["totals"];
    let study_hits=totals["studyMatch"].as_u64().ok_or("E_EVIDENCE: ordinary topic matched population")?;
    let study_other=totals["studyOther"].as_u64().ok_or("E_EVIDENCE: ordinary topic contrast population")?;
    let held_hits=totals["heldMatch"].as_u64().ok_or("E_EVIDENCE: ordinary topic held population")?;
    let held_other=totals["heldOther"].as_u64().ok_or("E_EVIDENCE: ordinary topic held contrast population")?;
    let mut ranked=Vec::<(f64,Value)>::new();
    if study_hits<2||study_other<2||held_hits==0||held_other==0{
        return Ok(json!({"topics":[],"semanticLabelEstablished":false,"heldUsedByFit":false,"canonicalWrite":false}))
    }
    let candidates=q["topics"].as_array().ok_or("E_SHAPE: ordinary source topics")?;
    let mut seen=BTreeSet::new();
    for row in candidates{
        b.charge(1,c)?;
        let tag=row["topic"].as_str().filter(|s|!s.trim().is_empty()&&!s.chars().any(char::is_control)).ok_or("E_TYPE: ordinary source topic")?;
        if !seen.insert(tag){return Err("E_EVIDENCE: duplicate topic aggregate".into())}
        let a=row["studyMatch"].as_u64().ok_or("E_EVIDENCE: topic source counts")?;
        let z=row["studyOther"].as_u64().ok_or("E_EVIDENCE: topic source counts")?;
        let h=row["heldMatch"].as_u64().ok_or("E_EVIDENCE: topic source counts")?;
        let x=row["heldOther"].as_u64().ok_or("E_EVIDENCE: topic source counts")?;
        if a>study_hits||z>study_other||h>held_hits||x>held_other{return Err("E_EVIDENCE: topic count exceeds distinct compared originals".into())}
        // Both study and held require positive empirical co-occurrence lift.
        // Regularize numerical ranking toward equal rates. A missing tag is
        // only lack of recorded topic occurrence, never evidence of absence.
        if a<2||h==0||(a as u128)*(study_other as u128)<=(z as u128)*(study_hits as u128)||
            (h as u128)*(held_other as u128)<=(x as u128)*(held_hits as u128){continue;}
        let fit_rate=(a as f64+0.5)/(study_hits as f64+1.);
        let other_rate=(z as f64+0.5)/(study_other as f64+1.);
        let held_rate=h as f64/held_hits as f64;
        let held_background=x as f64/held_other as f64;
        let lift=(fit_rate/other_rate).ln();
        if !lift.is_finite()||lift<=0.{continue}
        b.reserve((tag.len()as u64).checked_add(512).ok_or("E_LIMIT: ordinary topic output")?)?;
        ranked.push((lift,json!({"topic":tag,"studyTopicMatches":a,"studyTaggedMatches":study_hits,
            "studyTopicOther":z,"studyTaggedOther":study_other,"studySmoothedLogLift":lift,
            "heldTopicMatches":h,"heldTaggedMatches":held_hits,"heldTopicOther":x,"heldTaggedOther":held_other,
            "heldObservedLiftDifference":held_rate-held_background,"sourceLevelOnly":true,"semanticLabelEstablished":false})));
    }
    // Held agreement gates admission, NEVER ranking or numerical fitting.
    ranked.sort_by(|(a,aa),(z,zz)|z.total_cmp(a).then_with(||aa["topic"].as_str().cmp(&zz["topic"].as_str())));
    Ok(json!({"topics":ranked.into_iter().map(|(_,r)|r).collect::<Vec<_>>(),
        "semanticLabelEstablished":false,"heldUsedByFit":false,"canonicalWrite":false}))
}

/// A recurring native visual prototype may correlate with a particular
/// *observation difficulty*, not with a new semantic category. Contrast
/// against explicitly resolved observations in the same signed scope;
/// lack of annotation, hidden features and missing candidate coverage are
/// never negative labels. Fit rankings use study sources, held only gates.
pub(crate) fn associate_open_context(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=q["contexts"].as_array().ok_or("E_SHAPE: ordinary open observation contexts")?;
    let mut result=Vec::new();let mut seen=BTreeSet::new();
    for row in rows{
        b.charge(1,c)?;
        let key=digest(&row["context"])?;
        if !seen.insert(key){return Err("E_EVIDENCE: duplicate observation context".into());}
        digest(&row["taxonomyDigest"])?;
        let kind=row["kind"].as_str().ok_or("E_TYPE: open observation kind")?;
        let state=row["state"].as_str().ok_or("E_TYPE: open observation state")?;
        let family=row["family"].as_str().ok_or("E_TYPE: open observation family")?;
        let valid=match(kind,state){
            ("subject-identity","supported-no-known-match"|"supported-outside-perceptual-domain"|"retained-uncertain")=>family=="CH",
            ("subject-family","visible-applicable-deferred-review")=>!family.is_empty()&&family!="CH"&&family!="SE",
            _=>false,
        };
        if !valid||row["sameScopeExplicitKnownControl"]!=true{return Err("E_SCOPE: ordinary observation/context control".into());}
        let totals=&row["totals"];let unresolved=&row["unresolved"];
        // Count real known-scope controls in both predeclared partitions;
        // never infer that absent or inapplicable observations are negatives.
        let sum=|v:&Value,a:&str,z:&str|->Result<u64>{v[a].as_u64().zip(v[z].as_u64()).and_then(|(a,z)|a.checked_add(z)).ok_or_else(||"E_EVIDENCE: context population counts".into())};
        let study_known=sum(totals,"studyMatch","studyOther")?.checked_sub(sum(unresolved,"studyMatch","studyOther")?).ok_or("E_EVIDENCE: invalid context study controls")?;
        let held_known=sum(totals,"heldMatch","heldOther")?.checked_sub(sum(unresolved,"heldMatch","heldOther")?).ok_or("E_EVIDENCE: invalid context held controls")?;
        if study_known<2||held_known<1{continue;}
        let mut candidate=unresolved.clone();candidate["topic"]=json!(state);
        let comparison=associate(&json!({"totals":totals,"topics":[candidate]}),b,c)?;
        if let Some(hit)=comparison["topics"].as_array().and_then(|a|a.first()){
            result.push(json!({"context":key,"taxonomyDigest":row["taxonomyDigest"],"kind":kind,"family":family,
                "calibration":row["calibration"],"state":state,"association":hit,"explicitStudyKnownControls":study_known,
                "explicitHeldKnownControls":held_known,"sourceLevelOnly":true,"heldUsedByFit":false,
                "semanticNoveltyEstablished":false,"localizedFamilyEstablished":false,"identityAccepted":false,
                "canonicalWrite":false,"automaticFilingAuthority":false}));
        }
    }
    Ok(json!({"schema":"asterion.e08-ordinary-open-observation-contrast/1","contexts":result,
        "semanticNoveltyEstablished":false,"heldUsedByFit":false,"canonicalWrite":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn original(ch:char,partition:&str,v:Value)->Value{
        let id=ch.to_string().repeat(64);
        // Keep the actual source IDs distinct; choose their deterministic
        // group among fixtures matching the predeclared partition.
        let group=(0u64..).map(|i|format!("{:x}",Sha256::digest(format!("{ch}:{i}").as_bytes())))
            .find(|g|partition=="query"||held(g)==(partition=="held")).unwrap();
        json!({"source":id,"group":group,"raster":id,"location":id,"projectionDigest":id,
            "partition":partition,"projection":v})
    }
    fn rows(v:Vec<f64>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        project(&json!({"features":{"shape":[1,v.len()/3,3],"values":v}}),b,c)
    }
    #[test]fn learns_reusable_local_directions_without_labels()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let a=original('a',"study",rows(vec![1.,0.,0.,0.,1.,0.],&mut b,&c)?);
        let z=original('b',"study",rows(vec![1.,0.05,0.,0.,0.,1.],&mut b,&c)?);
        let learned=fit(&json!({"sources":[a,z]}),&mut b,&c)?;
        let models=learned["models"].as_array().unwrap();assert_eq!(models.len(),1);
        let held=original('c',"held",rows(vec![0.,-1.,0.,1.,0.,0.02],&mut b,&c)?);
        let m=json!({"id":"d".repeat(64),"model":models[0]});
        let q=json!({"phase":"held","source":held,"models":[m]});
        let actual=observe(&q,&mut b,&c)?;
        assert_eq!(actual["matches"][0]["region"],1);
        let duplicate=original('a',"held",rows(vec![0.,-1.,0.,1.,0.,0.02],&mut b,&c)?);
        assert!(observe(&json!({"phase":"held","source":duplicate,"models":[m]}),&mut b,&c)?["matches"].as_array().unwrap().is_empty());
        let tied=original('e',"query",rows(vec![1.,0.,0.,1.,0.,0.],&mut b,&c)?);
        assert!(observe(&json!({"phase":"query","source":tied,"models":[m]}),&mut b,&c)?["matches"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn ordinary_topics_use_held_contrast_but_not_held_ranking()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let q=json!({"totals":{"studyMatch":4,"studyOther":12,"heldMatch":2,"heldOther":4},
            "topics":[
                {"topic":"specific","studyMatch":4,"studyOther":1,"heldMatch":1,"heldOther":0},
                {"topic":"generic","studyMatch":4,"studyOther":12,"heldMatch":2,"heldOther":4},
                {"topic":"unsupported","studyMatch":4,"studyOther":0,"heldMatch":0,"heldOther":1},
                {"topic":"weaker","studyMatch":3,"studyOther":3,"heldMatch":2,"heldOther":0}
            ]});
        let out=associate(&q,&mut b,&c)?;
        assert_eq!(out["topics"].as_array().unwrap().len(),2);
        assert_eq!(out["topics"][0]["topic"],"specific");
        assert_eq!(out["topics"][1]["topic"],"weaker");
        assert_eq!(out["semanticLabelEstablished"],false);
        Ok(())
    }
}
