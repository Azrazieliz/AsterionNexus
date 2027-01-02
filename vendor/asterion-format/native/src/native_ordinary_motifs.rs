//! E08 ordinary unsupervised local vocabulary. Acquired region embeddings
//! are the input, not names, labels, tags, or an external annotation. One
//! fit pair learns a directional prototype and its own contrast cutoff.
//! Held and query sources cannot update the fitted direction. Recurring
//! visual evidence is not semantic identity or calibrated class membership.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;
#[path="native_ordinary_spatial.rs"] mod spatial;
#[path="native_semantic_density.rs"] mod density;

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
    let mut projection=json!({"schema":PROJECTION,"encoding":"relative-symmetric-int8/1","dimension":d,"sourceRegionRows":region,
        "regions":regions,"sourceExtent":extent,"fieldExtent":[h,w],"semanticLabelEstablished":false,"canonicalWrite":false});
    // Derive geometry directly from the actual acquired field, even when
    // there is no semantic bank or signed recognition continuation. Keep
    // the aperture encoding unchanged so old directional models still use
    // the exact feature space they were qualified on.
    let proposals=b.with_live_scope(|b|{
        let rows=Rows::read(&projection,b,c)?;
        if let Some(graph)=spatial::Graph::read(&projection,&rows,b,c)?{graph.proposals(b,c)}else{Ok(json!([]))}
    })?;
    b.reserve(crate::operative::canonical(&proposals)?.len()as u64)?;
    projection["subjectProposals"]=proposals;
    Ok(projection)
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
/// Compact second-order local representation. Orthogonally mixed powers
/// expose products between any acquired channels without requiring a
/// predeclared anatomy vocabulary or allocating a quadratic parameter
/// matrix. Independent signed permutations are deterministic and are not
/// fitted from labels, holdouts or the query's publisher metadata.
fn interaction_rows(rows:&Rows,b:&mut Budget,c:&AtomicBool)->Result<Rows>{
    let n=rows.d.checked_next_power_of_two().ok_or("E_LIMIT: semantic interaction extent")?;
    let width=rows.d.checked_add(n.checked_mul(4).ok_or("E_LIMIT: semantic interaction extent")?).ok_or("E_LIMIT: semantic interaction extent")?;
    let retained=(rows.local.len()as u64).checked_add(1).and_then(|v|v.checked_mul((width as u64).checked_mul(8)?.checked_add(256)?)).ok_or("E_LIMIT: semantic interaction rows")?;
    b.reserve(retained)?;
    b.with_live_scope(|b|{
        b.reserve((n as u64).checked_mul(4*16+8).ok_or("E_LIMIT: semantic interaction plan")?)?;
        let mut seeds=Vec::new();
        fn next(seed:&mut u64)->u64{*seed=seed.wrapping_add(0x9e3779b97f4a7c15);let mut z=*seed;
            z=(z^(z>>30)).wrapping_mul(0xbf58476d1ce4e5b9);z=(z^(z>>27)).wrapping_mul(0x94d049bb133111eb);z^(z>>31)}
        let mut seed=0x5ca7a008c11d49f4u64;
        for _ in 0..4{
            let mut permutation=(0..n).collect::<Vec<_>>();
            for i in (1..n).rev(){let j=(next(&mut seed)%(i as u64+1))as usize;permutation.swap(i,j);}
            let signs=(0..n).map(|_|if next(&mut seed)&1==0{1.}else{-1.}).collect::<Vec<_>>();
            seeds.push((permutation,signs));
            b.charge(n as u64*3,c)?;
        }
        let mut local=Vec::with_capacity(rows.local.len());let mut whole=vec![0.;width];
        let mut scratch=vec![0.;n];let normalizer=(n as f64).sqrt();
        for (region,row) in &rows.local{
            let work=(n as u64).checked_mul(12+4*(n.trailing_zeros()as u64)).and_then(|v|v.checked_add(width as u64*2)).ok_or("E_LIMIT: semantic interaction work")?;
            b.charge(work,c)?;
            let mut features=Vec::with_capacity(width);features.extend_from_slice(row);
            for (p,sign) in &seeds{
                for i in 0..n{scratch[i]=row.get(p[i]).copied().unwrap_or(0.)*sign[i];}
                let mut step=1;
                while step<n{for i in (0..n).step_by(step*2){for j in i..i+step{let x=scratch[j];let z=scratch[j+step];scratch[j]=x+z;scratch[j+step]=x-z;}}step*=2;}
                // Center the power on the unit-energy baseline. Scaling by
                // sqrt(n)/2 keeps these independent interaction blocks
                // comparable in energy to the original normalized channels.
                let scale=0.5/normalizer;
                features.extend(scratch.iter().map(|x|(x*x-1.)*scale));
            }
            if !normalize(&mut features){return Err("E_NUMERIC: semantic interaction direction".into())}
            for (v,z) in whole.iter_mut().zip(&features){*v+=z;}
            local.push((*region,features));
        }
        let whole=if normalize(&mut whole){Some(whole)}else{None};
        Ok(Rows{d:width,local,whole})
    })
}
/// Regional evidence with a separate, leave-one-aperture-out nuisance
/// residual. Scene-wide color/texture/style often contributes strongly to
/// every embedding. Removing only its shared component exposes the local
/// deviations while the original local feature remains available for
/// genuinely repeated objects or a region spanning most of the picture.
/// Scale the residual by its quantization-derived uncertainty before
/// normalizing its direction: an almost identical region must not promote
/// numerical noise into unit semantic evidence. A genuine local detail can
/// transfer between different magnitudes of shared scene/style energy.
/// No study or query metadata enters this representation.
fn regional_contrast_rows(rows:&Rows,b:&mut Budget,c:&AtomicBool)->Result<Rows>{
    let width=rows.d.checked_mul(2).ok_or("E_LIMIT: regional contrast extent")?;
    let retained=(rows.local.len()as u64).checked_add(1).and_then(|v|v.checked_mul((width as u64).checked_mul(8)?.checked_add(256)?)).ok_or("E_LIMIT: regional contrast rows")?;
    b.reserve(retained)?;
    b.with_live_scope(|b|{
        b.reserve((rows.d as u64).checked_mul(24).ok_or("E_LIMIT: regional contrast scratch")?)?;
        let mut sum=vec![0.;rows.d];let mut sum_error=0.;
        // Decoded symmetric-int8 directions have bounded quantization
        // uncertainty. The largest coordinate determines the step; a
        // dimension-aware norm bound accounts for both rounding and
        // normalization. Do not equate weak residual amplitude with a
        // reliable, shape-invariant local direction.
        let error=|v:&[f64]|v.iter().map(|x|x.abs()).fold(0.,f64::max)*(rows.d as f64).sqrt()/127.;
        for (_,v) in &rows.local{b.charge(rows.d as u64*2,c)?;for (a,x) in sum.iter_mut().zip(v){*a+=x;}sum_error+=error(v);}
        let mut nuisance=vec![0.;rows.d];let mut whole=vec![0.;width];
        let mut local=Vec::with_capacity(rows.local.len());
        for (region,row) in &rows.local{
            b.charge((rows.d as u64).checked_mul(13).ok_or("E_LIMIT: regional contrast work")?,c)?;
            for ((z,a),x) in nuisance.iter_mut().zip(&sum).zip(row){*z=a-x;}
            let nuisance_norm=nuisance.iter().map(|x|x*x).sum::<f64>().sqrt();
            let shared=if normalize(&mut nuisance){similarity(row,&nuisance,b,c)?.max(0.)}else{0.};
            // Negative or unsupported similarities are not a shared
            // nuisance component. Bound the amplification by accumulated
            // direction quantization uncertainty, including cancellation
            // in the leave-one-out mean.
            let mut features=Vec::with_capacity(width);features.extend_from_slice(row);
            let own_error=error(row);
            let nuisance_error=if nuisance_norm>0.{((sum_error-own_error).max(0.)/nuisance_norm).min(1.)}else{1.};
            let residual=if shared>0.{row.iter().zip(&nuisance).map(|(x,z)|x-shared*z).collect::<Vec<_>>()}else{vec![0.;rows.d]};
            let residual_norm=residual.iter().map(|x|x*x).sum::<f64>().sqrt();
            let uncertainty=2.*(own_error+nuisance_error);
            let scale=if residual_norm>uncertainty{(1.-uncertainty/residual_norm)/residual_norm}else{0.};
            features.extend(residual.into_iter().map(|x|x*scale));
            if !normalize(&mut features){return Err("E_NUMERIC: regional contrast direction".into())}
            for (a,x) in whole.iter_mut().zip(&features){*a+=x;}
            local.push((*region,features));
        }
        let whole=if normalize(&mut whole){Some(whole)}else{None};
        Ok(Rows{d:width,local,whole})
    })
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
    KEYS.iter().all(|&k|a[k]!=z[k])&&fingerprint_disjoint(a,z)
}
/// A production query is not another training or held observation. The
/// artist and publication context need not be novel. Physical reuse still
/// cannot masquerade as transfer: exact source, raster, locator, direction
/// payload, verified duplicate family and near-duplicate fingerprint all
/// remain independent. Old pins lacking a separate family continue to
/// reserve their original `group` as a duplicate guard.
fn query_disjoint(a:&Value,z:&Value)->bool{
    if ["source","raster","location","projectionDigest"].iter().any(|k|a[*k]==z[*k]){return false;}
    fn family(v:&Value)->&str{v["duplicateGroup"].as_str().unwrap_or_else(||v["group"].as_str().unwrap_or(""))}
    if family(a)==family(z){return false;}
    fingerprint_disjoint(a,z)
}
fn fingerprint_disjoint(a:&Value,z:&Value)->bool{
    match (a["perceptualHash"].as_str(),z["perceptualHash"].as_str()){
        (Some(a),Some(z))=>fingerprint_strings_disjoint(a,z),_=>true}
}
fn fingerprint_strings_disjoint(a:&str,z:&str)->bool{
    if a.len()==z.len(){
        let digit=|x: u8|if x.is_ascii_digit(){x-b'0'}else{x-b'a'+10};
        // Reuse ordinary visual near-variant threshold. This excludes
        // likely duplicate originals from a study comparison, not from
        // Library, retrieval or a character's recognized identity.
        let d=a.bytes().zip(z.bytes()).map(|(x,y)|(digit(x)^digit(y)).count_ones()).sum::<u32>();
        if d<=4{return false;}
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


// Weakly supervised local semantic learning. Ordinary publisher tags are
// positive bags (not region labels). Other independently tagged bags are
// unlabeled with respect to the target, never semantic negatives. A latent
// local direction must transfer across exact original groups, distinguish
// recorded positive cohorts and pass a sequestered held-out PU comparison.
const SEMANTIC_MODEL:&str="asterion.e08-weak-semantic-model/1";
fn semantic_held(group:&str)->bool{
    let mut hash=Sha256::new();hash.update(b"e08-weak-held/1:");hash.update(group.as_bytes());
    let digest=hash.finalize();u32::from_be_bytes([digest[0],digest[1],digest[2],digest[3]])%4==0
}
/// Shared validation of the borrowed retained pin. A successful call
/// establishes the exact same strings/family order as `semantic_pin`;
/// no owned normalized JSON tree is needed merely to check a query.
fn semantic_pin_fields<'a>(row:&'a Value,partition:&str,mut validate:impl FnMut(&'a Value)->Result<&'a str>)->Result<&'a str>{
    if row["partition"]!=partition{return Err("E_SCOPE: semantic prepartitioned source".into())}
    for key in KEYS{validate(&row[key])?;}
    for key in ["artistGroup","publisherGroup","duplicateGroup"]{
        if !row[key].is_null(){validate(&row[key])?;}
    }
    let mut publication_cohort=None;
    if !row["publicationGroups"].is_null(){
        let values=row["publicationGroups"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact publication custody")?;
        let mut previous=None;let mut held=None;let mut primary=false;
        for value in values{let candidate=validate(value)?;
            if previous.is_some_and(|v|v>=candidate){return Err("E_SCOPE: unique ordered publication custody".into())}
            previous=Some(candidate);primary|=row["group"]==candidate;
            if held.is_none()&&semantic_held(candidate){held=Some(candidate)}
        }
        if !primary{return Err("E_SCOPE: primary publication missing from custody".into())}
        publication_cohort=held.or_else(||values[0].as_str());
    }
    if !row["unresolvedArtistGroups"].is_null(){
        let values=row["unresolvedArtistGroups"].as_array().filter(|v|v.len()>=2&&row["artistGroup"].is_null()&&row["publisherGroup"].is_null()).ok_or("E_SCOPE: uncertain artist cohort custody")?;
        let mut previous=None;let mut held=None;
        for value in values{let candidate=validate(value)?;
            if previous.is_some_and(|v|v>=candidate){return Err("E_SCOPE: unique ordered artist cohort custody".into())}
            previous=Some(candidate);if held.is_none()&&semantic_held(candidate){held=Some(candidate);}
        }
        return Ok(held.unwrap_or(values[0].as_str().ok_or("E_EVIDENCE: possible artist cohort")?))
    }
    row["artistGroup"].as_str().or(publication_cohort).or_else(||["duplicateGroup","group"].into_iter().find_map(|k|row[k].as_str()))
        .ok_or_else(||"E_EVIDENCE: exact semantic cohort identity".into())
}
fn validate_semantic_fingerprint(row:&Value)->Result<()> {
    if let Some(hash)=row["perceptualHash"].as_str(){
        if hash.is_empty()||!hash.bytes().all(|x|x.is_ascii_digit()||matches!(x,b'a'..=b'f')){return Err("E_EVIDENCE: semantic source fingerprint".into())}
    }
    Ok(())
}
fn semantic_pin(row:&Value,partition:&str)->Result<Value>{
    let cohort=semantic_pin_fields(row,partition,digest)?;
    if partition!="query"&&semantic_held(cohort)!=(partition=="held"){
        return Err("E_EVIDENCE: semantic artist/source partition changed".into())
    }
    validate_semantic_fingerprint(row)?;
    let mut result=json!({"partition":partition});
    for key in KEYS{result[key]=row[key].clone();}
    for key in ["artistGroup","publisherGroup","duplicateGroup"]{
        if !row[key].is_null(){result[key]=row[key].clone();}
    }
    if row["perceptualHash"].is_string(){result["perceptualHash"]=row["perceptualHash"].clone();}
    if row["unresolvedArtistGroups"].is_array(){result["unresolvedArtistGroups"]=row["unresolvedArtistGroups"].clone();}
    if row["publicationGroups"].is_array(){result["publicationGroups"]=row["publicationGroups"].clone();}
    Ok(result)
}
fn possible_artists(pin:&Value)->impl Iterator<Item=&str>{
    pin["artistGroup"].as_str().into_iter().chain(pin["unresolvedArtistGroups"].as_array().into_iter().flatten().filter_map(Value::as_str))
}
fn artist_candidates(pin:&Value)->u64{pin["unresolvedArtistGroups"].as_array().map_or(0,|v|v.len()as u64)+pin["publicationGroups"].as_array().map_or(0,|v|v.len()as u64)}
fn publications(pin:&Value)->impl Iterator<Item=&str>{pin["publicationGroups"].as_array().into_iter().flatten().filter_map(Value::as_str)}
fn publication_overlap(a:&Value,z:&Value)->bool{
    if publications(a).any(|v|z["group"]==v)||publications(z).any(|v|a["group"]==v){return true}
    let(mut a,mut z)=(publications(a).peekable(),publications(z).peekable());
    while let (Some(x),Some(y))=(a.peek(),z.peek()){
        match x.cmp(y){std::cmp::Ordering::Equal=>return true,std::cmp::Ordering::Less=>{a.next();},std::cmp::Ordering::Greater=>{z.next();}}
    }false
}
fn artist_overlap(a:&Value,z:&Value)->bool{
    // Validated possible artist rosters are sorted and unique. Do not
    // multiply work by their Cartesian product when a work has mirrors.
    let(mut a,mut z)=(possible_artists(a).peekable(),possible_artists(z).peekable());
    while let (Some(x),Some(y))=(a.peek(),z.peek()){
        match x.cmp(y){std::cmp::Ordering::Equal=>return true,std::cmp::Ordering::Less=>{a.next();},std::cmp::Ordering::Greater=>{z.next();}}
    }false
}
/// Repeated concept modes commonly retain the same source/artist custody.
/// Cache *only* successful exact 64-hex string validations and deterministic
/// cohort hashes in the lifetime of one immutable query. Every pin still
/// verifies its fields, expected partition, and fingerprint; membership is
/// exact string equality and a cache hit on one field cannot bypass another
/// field's validation. When the optional cache outgrows its actual memory
/// share, continue checking all remaining pins without caching, not a
/// weaker or truncated custody scan.
struct QueryPinChecks<'a>{
    digests:std::collections::HashSet<&'a str>,
    partitions:std::collections::HashMap<&'a str,bool>,
    reserved:u64,
    maximum:u64,
}
impl<'a> QueryPinChecks<'a>{
    fn new(b:&Budget)->Self{Self{digests:Default::default(),partitions:Default::default(),reserved:0,
        maximum:b.max_bytes.saturating_sub(b.live_bytes)/8}}
    fn admit(&mut self,b:&mut Budget)->bool{
        // Conservative bound per borrowed key and hash-table allocation,
        // metered against the same live native resource grant as inference.
        let bytes=96u64;
        let Some(next)=self.reserved.checked_add(bytes).filter(|v|*v<=self.maximum)else{return false};
        if b.reserve(bytes).is_err(){return false;}
        self.reserved=next;true
    }
    fn digest(&mut self,v:&'a Value,b:&mut Budget)->Result<&'a str>{
        if let Some(s)=v.as_str(){if self.digests.contains(s){return Ok(s)}}
        let s=digest(v)?;
        if self.admit(b){self.digests.insert(s);}Ok(s)
    }
    fn validate(&mut self,row:&'a Value,partition:&str,b:&mut Budget,c:&AtomicBool)->Result<()> {
        b.charge(1+artist_candidates(row),c)?;
        let cohort=semantic_pin_fields(row,partition,|v|self.digest(v,b))?;
        if partition!="query"{
            let is_held=if let Some(&known)=self.partitions.get(cohort){known}else{
                let selected=semantic_held(cohort);
                if self.admit(b){self.partitions.insert(cohort,selected);}selected
            };
            if is_held!=(partition=="held"){return Err("E_EVIDENCE: semantic artist/source partition changed".into())}
        }
        validate_semantic_fingerprint(row)
    }
    fn disable(&mut self,b:&mut Budget){
        let bytes=self.reserved;self.reserved=0;self.maximum=0;
        self.digests=Default::default();self.partitions=Default::default();b.release(bytes);
    }
    fn reserve_result(&mut self,bytes:u64,b:&mut Budget)->Result<()> {
        // Optional computation reuse must not make an otherwise fitting
        // real result fail. Drop the cache and retry the exact result's
        // reservation if it needs the cache's live memory share.
        match b.reserve(bytes){Ok(())=>Ok(()),Err(failed)=>{
            if self.reserved==0{return Err(failed);}
            self.disable(b);b.reserve(bytes)
        }}
    }
    fn release(mut self,b:&mut Budget){self.disable(b);}
}
struct SemanticBag {
    pin:Value, aliases:Vec<Value>, quarantined:bool, previously_consulted:bool, rows:Rows, context:Option<Rows>, interactions:Option<Rows>, relative:Option<Rows>, topics:BTreeSet<String>, artist:Option<String>,
    publisher:Option<String>, publication_group:Option<String>,
}
impl SemanticBag {
    fn read(row:&Value,want_context:bool,want_interactions:bool,want_relative:bool,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let partition=row["partition"].as_str().filter(|s|matches!(*s,"study"|"held"|"query"))
            .ok_or("E_SCOPE: semantic cohort partition")?;
        b.charge(artist_candidates(row),c)?;
        let pin=semantic_pin(row,partition)?;
        // Exposure belongs to qualification custody, not the physical
        // source pin or model input. A previously observed holdout may
        // still reveal alias bridges but cannot qualify a new hypothesis.
        let previously_consulted=if row["qualificationHeldExposed"].is_null(){false}else{
            row["qualificationHeldExposed"].as_bool().ok_or("E_EVIDENCE: exact held exposure marker")?};
        if previously_consulted&&partition=="query"{return Err("E_SCOPE: held exposure is not query metadata".into());}
        let canonical=crate::operative::canonical(&row["projection"])?;
        b.charge(canonical.len()as u64,c)?;
        if format!("{:x}",Sha256::digest(&canonical))!=digest(&row["projectionDigest"])?{
            return Err("E_INTEGRITY: exact semantic projection digest changed".into())
        }
        let optional=|k:&str|->Result<Option<String>>{
            if row[k].is_null(){Ok(None)}else{Ok(Some(digest(&row[k])?.to_owned()))}
        };
        let artist=optional("artistGroup")?;let publisher=optional("publisherGroup")?;
        let mut topics=BTreeSet::new();
        if partition!="query"{
            let tags=row["topics"].as_array().ok_or("E_EVIDENCE: exact positive publisher concepts")?;
            for tag in tags{
                let tag=tag.as_str().filter(|v|!v.trim().is_empty()&&!v.chars().any(char::is_control))
                    .ok_or("E_TYPE: semantic concept identifier")?;
                b.reserve(tag.len()as u64+64)?;
                topics.insert(tag.to_owned());
            }
        }
        let rows=Rows::read(&row["projection"],b,c)?;
        let context=if want_context&&!previously_consulted {
            // Geometry is pinned to the same original projection; only the
            // numerical descriptor changes. A context model never borrows
            // a source tag or generated candidate at inference.
            b.with_live_scope(|b|{
                let Some(graph)=spatial::Graph::read(&row["projection"],&rows,b,c)?else{return Ok(None)};
                Ok(Some(graph.contextual_rows(&rows,b,c)?))
            })?
        }else{None};
        if let Some(value)=&context{
            b.reserve((value.local.len()as u64).checked_add(1).and_then(|n|n.checked_mul((value.d as u64).checked_mul(8)?.checked_add(256)?)).ok_or("E_LIMIT: retained contextual features")?)?;
        }
        let interactions=if want_interactions&&!previously_consulted{Some(interaction_rows(&rows,b,c)?)}else{None};
        let relative=if want_relative&&!previously_consulted{Some(regional_contrast_rows(&rows,b,c)?)}else{None};
        Ok(Self{pin,aliases:Vec::new(),quarantined:false,previously_consulted,rows,context,interactions,relative,topics,artist,publisher,publication_group:None})
    }
    fn positive(&self,concept:&str)->bool{self.topics.contains(concept)}
    fn group(&self)->&str{self.publication_group.as_deref().unwrap_or_else(||self.pin["group"].as_str().unwrap())}
    fn held(&self)->bool{self.pin["partition"]=="held"}
    fn custody(&self)->impl Iterator<Item=&Value>{std::iter::once(&self.pin).chain(self.aliases.iter())}

}
/// Family-level custody is NOT semantic equivalence of every local pixel.
/// A crop or transcoded/edited near-original can omit the target or have
/// different publisher labels. Select an actual target-witness original
/// before fitting, using only its recorded topics (not numerical scores,
/// held performance, or prediction). Distinct physical sources never
/// lend their labels to that representative. Same exact source bytes may
/// combine independently witnessed publisher-positive topics.
fn prefer_witness(a:&SemanticBag,z:&SemanticBag,concept:Option<&str>)->bool{
    let target=|v:&SemanticBag|concept.is_some_and(|id|v.positive(id));
    let a_positive=target(a);let z_positive=target(z);
    if a_positive!=z_positive{return a_positive;}
    fn key(v:&SemanticBag)->[&str;3]{["source","projectionDigest","location"].map(|k|v.pin[k].as_str().unwrap_or(""))}
    key(a)<=key(z)
}
fn merge_witnesses(a:SemanticBag,z:SemanticBag,concept:Option<&str>)->SemanticBag{
    let disputed_artist=a.artist!=z.artist;let disputed_publisher=a.publisher!=z.publisher;
    let quarantine=a.quarantined||z.quarantined||a.held()!=z.held();
    let exact_source=a.pin["source"]==z.pin["source"];
    let (mut kept,other)=if prefer_witness(&a,&z,concept){(a,z)}else{(z,a)};
    if exact_source{kept.topics.extend(other.topics);}
    kept.aliases.push(other.pin);kept.aliases.extend(other.aliases);
    kept.quarantined|=quarantine;
    kept.previously_consulted|=other.previously_consulted;
    if disputed_artist{kept.artist=None;}if disputed_publisher{kept.publisher=None;}
    kept
}
fn semantic_bags(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<SemanticBag>>{
    let rows=q["sources"].as_array().ok_or("E_SHAPE: semantic evidence bags")?;
    semantic_bags_from(rows,q["concept"].as_str(),b,c,|row,b,c|SemanticBag::read(row,q["allowContextScope"]==true,q["allowDiscriminativeFit"]==true,q["allowDiscriminativeFit"]==true&&q["allowRegionalContrast"]!=false,b,c))
}
fn semantic_bags_from(rows:&[Value],concept:Option<&str>,b:&mut Budget,c:&AtomicBool,
    mut read:impl FnMut(&Value,&mut Budget,&AtomicBool)->Result<SemanticBag>)->Result<Vec<SemanticBag>>{
    // Alias equivalence is transitive, regardless of encounter order. An
    // exact or near-duplicate bridge may connect two rows already read;
    // keeping only accepted representatives would otherwise allow a third
    // related original to count as independent held evidence. Keep every
    // exact source pin (including discarded numerical aliases) in custody.
    let mut result:Vec<Option<SemanticBag>>=Vec::new();
    let mut parents=Vec::<usize>::new();
    fn root(parents:&mut [usize],mut i:usize)->usize{
        while parents[i]!=i{parents[i]=parents[parents[i]];i=parents[i];}i
    }
    let mut exact=std::collections::BTreeMap::<(&str,String),usize>::new();
    let mut fingerprints=Vec::<(usize,String)>::new();
    let mut fingerprint_index=BTreeMap::<(usize,usize,String),Vec<usize>>::new();
    // <=4 differing bits imply an identical one of five disjoint
    // nonempty nibble bands. Very short legacy fingerprints use a single
    // length bucket. Every candidate still checks the exact bit distance.
    let bands=|hash:&str|->Vec<(usize,usize,String)>{
        if hash.len()<5{return vec![(hash.len(),0,String::new())]}
        (0..5).map(|i|(hash.len(),i,hash[hash.len()*i/5..hash.len()*(i+1)/5].to_owned())).collect()
    };
    for row in rows{
        let prior_bytes=b.live_bytes;
        let bag=read(row,b,c)?;
        if bag.pin["partition"]=="query"{return Err("E_SCOPE: a query cannot teach semantic fit".into())}
        let id=parents.len();let mut related=BTreeSet::<usize>::new();
        for key in ["source","raster","location","projectionDigest","duplicateGroup"]{
            if let Some(value)=bag.pin[key].as_str(){
                b.charge(1,c)?;
                if let Some(&prior)=exact.get(&(key,value.to_owned())){related.insert(root(&mut parents,prior));}
            }
        }
        if let Some(hash)=bag.pin["perceptualHash"].as_str(){
            // Include discarded aliases, not just numerical representatives.
            // Identify exact distance candidates without scanning unrelated
            // fingerprints across a potentially very large fitting cohort.
            b.with_live_scope(|b|{
                let mut candidates=BTreeSet::<usize>::new();
                for key in bands(hash){if let Some(roster)=fingerprint_index.get(&key){for &index in roster{
                    b.charge(1,c)?;if candidates.insert(index){b.reserve(48)?;}
                }}}
                for index in candidates{
                    let (prior,previous)=&fingerprints[index];b.charge(hash.len()as u64,c)?;
                    if !fingerprint_strings_disjoint(hash,previous){related.insert(root(&mut parents,*prior));}
                }
                Ok(())
            })?;
        }
        // A conflicted alias family is never admitted to either side. It
        // must not stall every unrelated concept forever simply because a
        // mirrored source acquired a different publisher partition. Keep
        // the complete family for further bridge discovery and report the
        // quarantine rather than silently promoting one side.
        let mut quarantine=false;
        for &prior in &related{
            let known=result[prior].as_ref().ok_or("E_INVARIANT: semantic alias root")?;
            quarantine|=known.quarantined||known.held()!=bag.held();
        }
        let pin=bag.pin.clone();let chosen=related.iter().next().copied().unwrap_or(id);
        parents.push(chosen);b.reserve(64)?;
        if chosen==id{
            b.reserve(crate::operative::canonical(&pin)?.len()as u64+256)?;
            result.push(Some(bag));
        }else{
            // One independently witnessed family counts once even when a
            // late bridge connects multiple representatives. Preserve the
            // exact numerical rows of a real positive source when one
            // exists, instead of assigning another crop's metadata to an
            // unrelated representative. The discarded numerical buffers can
            // be released only when their actual ownership is known;
            // previously merged buffers remain conservatively charged.
            let prior=result[chosen].take().ok_or("E_INVARIANT: semantic alias representative")?;
            if prefer_witness(&prior,&bag,concept){
                let extra=crate::operative::canonical(&bag.pin)?.len()as u64+320+bag.topics.iter().map(|t|t.len()as u64+64).sum::<u64>();
                b.live_bytes=prior_bytes;b.reserve(extra)?;
            }else{b.reserve(128)?;}
            let mut merged=merge_witnesses(prior,bag,concept);merged.quarantined|=quarantine;
            for other in related.into_iter().filter(|v|*v!=chosen){
                let other_bag=result[other].take().ok_or("E_INVARIANT: late semantic alias representative")?;
                parents[other]=chosen;
                merged=merge_witnesses(merged,other_bag,concept);
            }
            result[chosen]=Some(merged);result.push(None);
        }
        for key in ["source","raster","location","projectionDigest","duplicateGroup"]{
            if let Some(value)=pin[key].as_str(){let entry=(key,value.to_owned());
                if !exact.contains_key(&entry){b.reserve(value.len()as u64+128)?;exact.insert(entry,id);}
            }
        }
        if let Some(hash)=pin["perceptualHash"].as_str(){
            b.reserve(hash.len()as u64+64)?;let index=fingerprints.len();fingerprints.push((id,hash.to_owned()));
            for key in bands(hash){b.reserve(key.2.len()as u64+96)?;fingerprint_index.entry(key).or_default().push(index);}
        }
    }
    let mut result=result.into_iter().flatten().collect::<Vec<_>>();
    reconcile_publication_custody(&mut result,b,c)?;
    if result.iter().any(|r|r.rows.d!=result.first().map_or(r.rows.d,|z|z.rows.d)){
        return Err("E_SHAPE: shared semantic region encoder".into())
    }
    Ok(result)
}
/// Transitive publication custody is separate from physical pixel equivalence.
fn reconcile_publication_custody(bags:&mut [SemanticBag],b:&mut Budget,c:&AtomicBool)->Result<()> {
    if !bags.iter().any(|bag|bag.custody().any(|pin|pin["publicationGroups"].is_array())){return Ok(())}
    fn root(parent:&mut [usize],mut i:usize)->usize{while parent[i]!=i{parent[i]=parent[parent[i]];i=parent[i]}i}
    fn link(parent:&mut [usize],a:usize,z:usize){let a=root(parent,a);let z=root(parent,z);if a!=z{parent[a.max(z)]=a.min(z)}}
    let groups=b.with_live_scope(|b|->Result<BTreeMap<usize,Vec<usize>>>{
        b.reserve(bags.len()as u64*40)?;
        let mut parents=(0..bags.len()).collect::<Vec<_>>();let mut known=BTreeMap::<&str,usize>::new();
        for (i,bag) in bags.iter().enumerate(){for pin in bag.custody(){for publication in publications(pin){
            b.charge(1,c)?;if let Some(&j)=known.get(publication){link(&mut parents,i,j)}else{b.reserve(96)?;known.insert(publication,i);}
        }}}
        for(i,bag)in bags.iter().enumerate(){for pin in bag.custody(){
            b.charge(1,c)?;if let Some(&j)=pin["group"].as_str().and_then(|v|known.get(v)){link(&mut parents,i,j)}
        }}
        let mut clusters=BTreeMap::<usize,Vec<usize>>::new();
        for i in 0..bags.len(){clusters.entry(root(&mut parents,i)).or_default().push(i)}
        Ok(clusters)
    })?;
    b.reserve(bags.len()as u64*40)?;
    for indices in groups.values(){
        let group=indices.iter().flat_map(|&i|bags[i].custody()).flat_map(publications).min().map(str::to_owned);
        let Some(group)=group else{continue};
        let held=indices.iter().any(|&i|bags[i].held());let study=indices.iter().any(|&i|!bags[i].held());
        let bad=held&&study||indices.iter().any(|&i|bags[i].quarantined);
        let spent=indices.iter().any(|&i|bags[i].previously_consulted);
        for &i in indices{b.charge(1,c)?;b.reserve(group.len()as u64+64)?;bags[i].publication_group=Some(group.clone());bags[i].quarantined|=bad;bags[i].previously_consulted|=spent;}
    }
    Ok(())
}
fn local_score(rows:&Rows,center:&[f64],b:&mut Budget,c:&AtomicBool)->Result<(f64,Option<usize>,f64)>{
    let Some(whole)=rows.whole.as_ref()else{return Ok((-1.,None,0.))};
    let global=similarity(center,whole,b,c)?;
    let mut best=-1.;let mut index=None;
    for (i,(_,row))in rows.local.iter().enumerate(){
        let score=similarity(center,row,b,c)?;
        if score>best{best=score;index=Some(i)}
    }
    // A direction that resembles only global scene/artist statistics is
    // not localized semantic evidence. Multiple matching local instances
    // are allowed; same-image duplicate rows do not invalidate two feet.
    if best-global<=1e-9||best<=0.{return Ok((-1.,None,global));}
    Ok((best,index,global))
}
#[derive(Clone,Copy,Debug,Eq,PartialEq,Ord,PartialOrd)]
enum AssociationScope{Local,Contextual,Interaction,Relative,Image}
impl AssociationScope{
    fn parse(model:&Value)->Result<Self>{match (model["observationScope"].as_str(),model["featureFamily"].as_str()){
        (None|Some("local-candidate"),None)=>Ok(Self::Local),
        (Some("local-candidate"),Some("adjacent-two-hop-apertures/1"))=>Ok(Self::Contextual),
        (Some("local-candidate"),Some("orthogonal-aperture-interactions/1"))=>Ok(Self::Interaction),
        (Some("local-candidate"),Some("leave-one-aperture-out-contrast/1"))=>Ok(Self::Relative),
        (Some("image-candidate"),None)=>Ok(Self::Image),
        _=>Err("E_SCOPE: weak semantic association scope".into())}}
    fn wire(self)->&'static str{match self{Self::Local|Self::Contextual|Self::Interaction|Self::Relative=>"local-candidate",Self::Image=>"image-candidate"}}
    fn confidence_kind(self)->&'static str{match self{
        Self::Local=>"conservative-recorded-positive-vs-unlabeled-local-association",
        Self::Contextual=>"conservative-recorded-positive-vs-unlabeled-contextual-local-association",
        Self::Interaction=>"conservative-recorded-positive-vs-unlabeled-interaction-local-association",
        Self::Relative=>"conservative-recorded-positive-vs-unlabeled-relative-local-association",
        Self::Image=>"conservative-recorded-positive-vs-unlabeled-whole-image-association"}}
    fn rows(self,bag:&SemanticBag)->Option<&Rows>{match self{Self::Contextual=>bag.context.as_ref(),Self::Interaction=>bag.interactions.as_ref(),Self::Relative=>bag.relative.as_ref(),_=>Some(&bag.rows)}}
    fn attach_family(self,model:&mut Value){match self{Self::Contextual=>{model["featureFamily"]=json!("adjacent-two-hop-apertures/1");},Self::Interaction=>{model["featureFamily"]=json!("orthogonal-aperture-interactions/1");},Self::Relative=>{model["featureFamily"]=json!("leave-one-aperture-out-contrast/1");},_=>{}}}
}
fn association_score<'a>(bag:&'a SemanticBag,center:&[f64],scope:AssociationScope,b:&mut Budget,c:&AtomicBool)
    ->Result<(f64,Option<&'a [f64]>)>{
    match scope{
        AssociationScope::Local|AssociationScope::Contextual|AssociationScope::Interaction|AssociationScope::Relative=>{
            let Some(rows)=scope.rows(bag)else{return Ok((-1.,None))};
            let(score,index,_)=local_score(rows,center,b,c)?;Ok((score,index.map(|i|rows.local[i].1.as_slice())))},
        AssociationScope::Image=>{
            // Whole-image evidence is deliberately distinct. It cannot
            // localize an attribute, but supports qualified scene-level
            // association even when every aperture resembles the whole.
            let Some(whole)=bag.rows.whole.as_ref()else{return Ok((-1.,None))};
            let score=similarity(center,whole,b,c)?;Ok((score,Some(whole.as_slice())))
        }
    }
}
fn group_scores<'a>(bags:impl Iterator<Item=&'a SemanticBag>,center:&[f64],concept:&str,scope:AssociationScope,b:&mut Budget,c:&AtomicBool)
    ->Result<Vec<(String,bool,f64,BTreeSet<String>)>>{
    let mut groups=std::collections::BTreeMap::<String,(bool,f64,f64,BTreeSet<String>,BTreeSet<String>)>::new();
    for bag in bags{
        // Untagged material is not a contrasting known cohort. It remains
        // available for unsupervised learning elsewhere.
        if bag.topics.is_empty(){continue;}
        let (score,_)=association_score(bag,center,scope,b,c)?;
        let group=groups.entry(bag.group().to_owned()).or_insert((false,-1.,-1.,BTreeSet::new(),BTreeSet::new()));
        if bag.positive(concept){group.0=true;group.1=group.1.max(score);group.3.extend(bag.topics.iter().cloned());}
        else {group.2=group.2.max(score);group.4.extend(bag.topics.iter().cloned());}
    }
    Ok(groups.into_iter().map(|(key,(p,s,u,t,v))|if p{(key,true,s,t)}else{(key,false,u,v)}).collect())
}
type GroupScore=(String,bool,f64,BTreeSet<String>);
fn accumulate_union(union:&mut std::collections::BTreeMap<String,GroupScore>,scores:&[GroupScore],cutoff:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for (group,positive,score,topics) in scores{
        b.charge(1,c)?;
        let hit=u64::from(*score>=cutoff)as f64;
        if let Some(row)=union.get_mut(group){
            // Every mode must examine the identical group roster and recorded
            // concept polarity. This union is a serving decision, not a
            // sum of correlated model confidence or a source label change.
            if row.1!=*positive||&row.3!=topics{return Err("E_INVARIANT: semantic bank union population changed".into())}
            row.2=row.2.max(hit);
        }else{
            b.reserve(group.len()as u64+topics.iter().map(|t|t.len()as u64+64).sum::<u64>()+256)?;
            union.insert(group.clone(),(group.clone(),*positive,hit,topics.clone()));
        }
    }
    Ok(())
}
fn rates(rows:&[(String,bool,f64,BTreeSet<String>)],cutoff:f64)->(u64,u64,u64,u64){
    let(mut pos,mut pos_hit,mut unlabeled,mut unlabeled_hit)=(0,0,0,0);
    for (_,p,s,_)in rows{
        if *p{pos+=1;pos_hit+=u64::from(*s>=cutoff);}
        else{unlabeled+=1;unlabeled_hit+=u64::from(*s>=cutoff);}
    }
    (pos,pos_hit,unlabeled,unlabeled_hit)
}
fn interval(k:u64,n:u64)->(f64,f64){
    // Wilson descriptive 90% intervals for observed source-group hit
    // rates. This is NOT a calibrated probability that a region is a
    // particular anatomical object.
    if n==0{return (0.,1.);}
    let n=n as f64;let p=k as f64/n;let z=1.6448536269514722f64;
    let denom=1.+z*z/n;
    let mid=(p+z*z/(2.*n))/denom;
    let half=z*(p*(1.-p)/n+z*z/(4.*n*n)).sqrt()/denom;
    ((mid-half).max(0.),(mid+half).min(1.))
}
fn lift(r:(u64,u64,u64,u64))->f64{
    if r.0==0||r.2==0{0.}else{r.1 as f64/r.0 as f64-r.3 as f64/r.2 as f64}
}
fn conservative_lift(r:(u64,u64,u64,u64))->f64{
    interval(r.1,r.0).0-interval(r.3,r.2).1
}
fn contrast_wire(r:(u64,u64,u64,u64))->Value{
    json!({"positiveGroups":r.0,"positiveMatches":r.1,"unlabeledGroups":r.2,"unlabeledMatches":r.3,
        "observedPositiveUnlabeledLift":lift(r),"positiveRateInterval90":interval(r.1,r.0),
        "unlabeledRateInterval90":interval(r.3,r.2),"conservativeLift90":conservative_lift(r)})
}
/// Distinct images of one prolific artist/publisher are not independent
/// artist/publisher trials. Evaluate the macro per-provenance hit rates
/// alongside source-group rates, counting each known provenance group once
/// per polarity. Unknown or conflicting provenance remains excluded and
/// is reported rather than fabricated. These are still PU statistics, not
/// anatomical accuracy or precision against explicit negatives.
fn provenance_transfer(bags:&[&SemanticBag],rows:&[(String,bool,f64,BTreeSet<String>)],cutoff:f64,
    artist:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve((bags.len()as u64).checked_add(rows.len()as u64).and_then(|n|n.checked_mul(96)).ok_or("E_LIMIT: held provenance cohorts")?)?;
    let mut group_keys=std::collections::BTreeMap::<&str,Option<&str>>::new();
    for bag in bags{
        b.charge(1,c)?;
        let key=if artist{bag.artist.as_deref()}else{bag.publisher.as_deref()};
        let old=group_keys.entry(bag.group()).or_insert(key);
        if *old!=key{*old=None;}
    }
    let mut provenance=std::collections::BTreeMap::<&str,(u64,u64,u64,u64)>::new();
    let mut unknown=0u64;
    for(group,positive,score,_)in rows{
        b.charge(1,c)?;
        let Some(Some(key))=group_keys.get(group.as_str())else{unknown+=1;continue};
        let vote=provenance.entry(*key).or_default();
        let hit=u64::from(*score>=cutoff);
        if *positive{vote.0+=1;vote.1+=hit;}else{vote.2+=1;vote.3+=hit;}
    }
    let(mut positive,mut unlabeled,mut positive_rate,mut unlabeled_rate)=(0u64,0u64,0.,0.);
    for (p,ph,u,uh) in provenance.into_values(){
        if p>0{positive+=1;positive_rate+=ph as f64/p as f64;}
        if u>0{unlabeled+=1;unlabeled_rate+=uh as f64/u as f64;}
    }
    let mut out=json!({"knownPositiveProvenanceGroups":positive,"knownUnlabeledProvenanceGroups":unlabeled,
        "unknownOrConflictingSourceGroups":unknown,"provenanceKind":if artist{"artist"}else{"publisher"},
        "falsePositiveAccuracyEstablished":false});
    if positive>0&&unlabeled>0{
        let pr=positive_rate/positive as f64;let ur=unlabeled_rate/unlabeled as f64;
        let bound=(20f64.ln()/(2.*positive as f64)).sqrt()+(20f64.ln()/(2.*unlabeled as f64)).sqrt();
        out["positiveMacroRate"]=json!(pr);out["unlabeledMacroRate"]=json!(ur);
        out["observedMacroLift"]=json!(pr-ur);out["conservativeMacroLift90"]=json!(pr-ur-bound);
        out["macroTransferSupported"]=json!(pr-ur-bound>0.);
    }else{out["macroTransferSupported"]=json!(false);}
    Ok(out)
}
fn fit_cutoff(rows:&[(String,bool,f64,BTreeSet<String>)],b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64,f64)>>{
    let mut observed=rows.iter().filter_map(|row|(row.2>0.).then_some((row.2,row.1))).collect::<Vec<_>>();
    b.charge((rows.len() as u64).checked_mul(usize::BITS as u64).ok_or("E_LIMIT: semantic cutoff ordering")?,c)?;
    observed.sort_by(|x,y|y.0.total_cmp(&x.0));
    let pos=rows.iter().filter(|r|r.1).count()as u64;
    let unlabeled=rows.len()as u64-pos;
    let(mut pos_hit,mut unlabeled_hit,mut i)=(0u64,0u64,0usize);
    let mut best:Option<(f64,f64,f64)>=None;
    while i<observed.len(){
        let score=observed[i].0;
        while i<observed.len()&&observed[i].0==score{
            if observed[i].1{pos_hit+=1}else{unlabeled_hit+=1}
            i+=1;
        }
        let previous=observed.get(i).map_or(0.,|r|r.0);
        let cutoff=previous+(score-previous)*0.5;
        let r=(pos,pos_hit,unlabeled,unlabeled_hit);
        if r.0<2||r.2<2||r.1<2||lift(r)<=0.{continue;}
        let conservative=conservative_lift(r);
        let candidate=(cutoff,lift(r),conservative);
        if best.is_none_or(|z|conservative>z.2||(conservative==z.2&&candidate.1>z.1)){
            best=Some(candidate);
        }
    }
    Ok(best)
}
fn group_centroid(study:&[&SemanticBag],seed:&[f64],concept:&str,scope:AssociationScope,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let mut center=seed.to_vec();
    // Latent assignment in bags, one selected region per source cohort.
    // In each iteration every available positive bag participates. The
    // convergence bound limits numerical iterations, not source coverage.
    for _ in 0..8{
        let mut assigned=std::collections::BTreeMap::<&str,(f64,&[f64])>::new();
        for row in study.iter().copied().filter(|row|row.positive(concept)){
            let (s,direction)=association_score(row,&center,scope,b,c)?;
            if let Some(direction)=direction.filter(|_|s>0.){
                let slot=assigned.entry(row.group()).or_insert((s,direction));
                if s>slot.0{*slot=(s,direction);}
            }
        }
        if assigned.len()<2{return Ok(None)}
        let mut next=vec![0.;center.len()];
        for (_,v) in assigned.values(){for(a,z)in next.iter_mut().zip(v.iter()){*a+=z;}}
        if !normalize(&mut next){return Ok(None)}
        let match_=similarity(&center,&next,b,c)?;
        center=next;if match_>1.-1e-8{break;}
    }
    Ok(Some(center))
}
/// Learn a competing local direction from positive-unlabelled *cohorts*,
/// not a named negative class. The strongest actually matching aperture in
/// each contrasting source group votes once. Project away shared contrast
/// representation, and test the resulting direction on the same study
/// cohorts before any sequestered held source can be read by selection.
/// Exact coupled or indeterminate evidence does not produce a direction.
fn hard_contrast_directions(study:&[&SemanticBag],center:&[f64],concept:&str,scope:AssociationScope,cutoff:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<f64>>>{
    let mut matched=std::collections::BTreeMap::<&str,(f64,&[f64])>::new();
    for bag in study.iter().copied().filter(|v|!v.positive(concept)&&!v.topics.is_empty()){
        let(score,direction)=association_score(bag,center,scope,b,c)?;
        if score<cutoff||score<=0.{continue;}
        let Some(value)=direction else{continue};
        if !matched.contains_key(bag.group()){b.reserve(96)?;}
        let slot=matched.entry(bag.group()).or_insert((score,value));if score>slot.0{*slot=(score,value);}
    }
    if matched.is_empty(){return Ok(Vec::new())}
    b.reserve((center.len()as u64).checked_mul(32).ok_or("E_LIMIT: hard contrast workspace")?)?;
    let mut control=vec![0.;center.len()];
    for (_,v) in matched.values(){b.charge(center.len()as u64,c)?;for (a,z)in control.iter_mut().zip(v.iter()){*a+=z;}}
    if !normalize(&mut control){return Ok(Vec::new())}
    let shared=similarity(center,&control,b,c)?;
    if shared<=0.{return Ok(Vec::new())}
    // Half and full projection subtraction explore an uncertainty-aware
    // numerical update while preserving the original candidate as a control.
    // An unlabelled genuine target may occur, so this is not source-exclusion
    // or a semantic negative label and cannot override a worse study result.
    let mut directions=Vec::new();
    for factor in [0.5,1.0]{
        let mut candidate=center.iter().zip(&control).map(|(p,z)|p-factor*shared*z).collect::<Vec<_>>();
        b.charge(center.len()as u64,c)?;
        if normalize(&mut candidate)&&similarity(center,&candidate,b,c)?<1.-1e-8{directions.push(candidate)}
    }
    Ok(directions)
}
/// Learn a discriminative *direction* from the same weak study bags as
/// the prototype fitter. A publisher concept is a bag-level witness; no
/// region is annotated by the publisher. Smooth multiple-instance pooling
/// distributes the derivative over plausible local appearances and learns
/// against independently observed tagged, target-unlabelled source groups.
/// The result is only another candidate for the existing quantized held
/// qualification, never a new semantic label or a calibrated probability.
fn discriminative_direction(study:&[&SemanticBag],concept:&str,scope:AssociationScope,seed:Option<&[f64]>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    struct Group<'a>{positive:bool,rows:Vec<&'a [f64]>,artist:Option<&'a str>,group:&'a str}
    let mut groups=BTreeMap::<&str,Group>::new();
    // Cheap admission before allocating the optional per-group state.
    let upper=study.iter().try_fold(0u64,|sum,bag|{
        let n=scope.rows(bag).map_or(0,|r|if scope==AssociationScope::Image{1}else{r.local.len()});
        sum.checked_add(192)?.checked_add((n as u64).checked_mul(32)?)
    }).ok_or("E_LIMIT: discriminative source group workspace")?;
    if upper>b.max_bytes.saturating_sub(b.live_bytes)||study.len()as u64>b.max_work.saturating_sub(b.work){return Ok(None)}
    b.reserve(upper)?;
    let mut dimension=None;
    for &bag in study{
        if bag.topics.is_empty(){continue}
        let Some(rows)=scope.rows(bag)else{continue};
        let mut artist=bag.artist.as_deref();
        if scope==AssociationScope::Relative{
            for pin in bag.custody(){b.charge(1,c)?;if pin["unresolvedArtistGroups"].is_array()||pin["artistGroup"].as_str().is_some_and(|v|Some(v)!=artist){artist=None;}}
        }
        let group=groups.entry(bag.group()).or_insert_with(||Group{positive:false,rows:Vec::new(),artist,group:bag.group()});
        if group.artist!=artist{group.artist=None;}
        let positive=bag.positive(concept);
        // Match group_scores: a witnessed positive publication may also have
        // unlabelled attachments, but they do not supply target contrasts.
        if positive&&!group.positive{group.positive=true;group.rows.clear();}
        if positive!=group.positive{continue}
        let add:Box<dyn Iterator<Item=&[f64]>>=match scope{
            AssociationScope::Local|AssociationScope::Contextual|AssociationScope::Interaction|AssociationScope::Relative=>Box::new(rows.local.iter().map(|(_,x)|x.as_slice())),
            AssociationScope::Image=>Box::new(rows.whole.iter().map(|x|x.as_slice())),
        };
        for row in add{
            if dimension.is_some_and(|d|row.len()!=d){return Err("E_SHAPE: discriminative semantic feature extent".into())}
            dimension=Some(row.len());group.rows.push(row);
        }
        b.charge(1,c)?;
    }
    let Some(d)=dimension else{return Ok(None)};
    let groups=groups.into_values().filter(|g|!g.rows.is_empty()).collect::<Vec<_>>();
    let positives=groups.iter().filter(|g|g.positive).count();let unlabeled=groups.len()-positives;
    if positives<2||unlabeled<2{return Ok(None)}
    // A prolific known artist must not carry the same training mass as
    // dozens of independent artists. The challenger restores equal
    // provenance mass per polarity; unknown artists remain separate source
    // groups rather than fabricated artist identities. Existing angular
    // incumbents use their exact previous source weighting.
    let source_weights=if scope==AssociationScope::Relative{
        b.reserve((groups.len()as u64).checked_mul(96).ok_or("E_LIMIT: semantic artist weights")?)?;
        let mut counts=BTreeMap::<(bool,bool,&str),usize>::new();
        let key=|i:usize|{let row=&groups[i];(row.positive,row.artist.is_some(),row.artist.unwrap_or(row.group))};
        for i in 0..groups.len(){b.charge(1,c)?;*counts.entry(key(i)).or_default()+=1;}
        let artists=counts.keys().filter(|v|v.0).count();let other=counts.len()-artists;
        (0..groups.len()).map(|i|{let k=key(i);0.5/(if k.0{artists}else{other})as f64/counts[&k]as f64}).collect::<Vec<_>>()
    }else{groups.iter().map(|g|if g.positive{0.5/positives as f64}else{0.5/unlabeled as f64}).collect::<Vec<_>>()};
    b.reserve((source_weights.len()as u64).checked_mul(8).ok_or("E_LIMIT: semantic source weights")?)?;
    let row_count=groups.iter().map(|g|g.rows.len()as u64).sum::<u64>();
    let per_round=row_count.checked_mul((d as u64).checked_mul(2).and_then(|v|v.checked_add(16)).ok_or("E_LIMIT: discriminative fit cost")?)
        .and_then(|v|v.checked_add((d as u64).checked_mul(12)?)).ok_or("E_LIMIT: discriminative fit cost")?;
    // The numerical optimizer is optional. Leave enough grant for its real
    // evaluation and the existing held/custody path; do not make a tight
    // resource window lose an already available prototype.
    let iterations=64u64;
    let estimate=per_round.checked_mul(iterations+2).ok_or("E_LIMIT: discriminative fit cost")?;
    let scratch=(d as u64).checked_mul(8*7).and_then(|v|v.checked_add(row_count.checked_mul(8)?)).ok_or("E_LIMIT: discriminative fit memory")?;
    if estimate>b.max_work.saturating_sub(b.work)/2||scratch>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None)}
    b.reserve(scratch)?;
    let mut weights=vec![0.;d+1];
    if let Some(seed)=seed{
        if seed.len()!=d{return Err("E_SHAPE: discriminative semantic seed".into())}
        for (v,z) in weights[..d].iter_mut().zip(seed){*v=2.*z;}
    }else{
        // Independent source-balanced first moment, including every local
        // aperture. This initializes weights without selecting any held
        // example or assigning a particular region the publisher label.
        for (group,&weight) in groups.iter().zip(&source_weights){
            let rate=if group.positive{2.*weight}else{-2.*weight};
            let scale=rate/group.rows.len()as f64;
            for row in &group.rows{for (v,z) in weights[..d].iter_mut().zip(*row){*v+=scale*z;}}
        }
        b.charge(row_count.checked_mul(d as u64).ok_or("E_LIMIT: discriminative initialization")?,c)?;
        if !normalize(&mut weights[..d]){return Ok(None)}
        for v in &mut weights[..d]{*v*=2.;}
    }
    let(mut first,mut second,mut gradient)=(vec![0.;d+1],vec![0.;d+1],vec![0.;d+1]);
    let mut scores=Vec::<f64>::new();
    let(mut correction1,mut correction2)=(1.,1.);
    // Soft maximum is an extent-neutral approximation to the eventual
    // strongest-aperture vote. No fixed row/artist or vocabulary count.
    // Adam updates and L2 weight penalty are dimension/product invariant;
    // the held source never participates in optimizer state or selection.
    for _ in 0..iterations{
        b.charge(per_round,c)?;
        gradient.fill(0.);
        for (group,&cohort_weight) in groups.iter().zip(&source_weights){
            scores.clear();
            for row in &group.rows{scores.push(weights[..d].iter().zip(*row).map(|(x,y)|x*y).sum::<f64>());}
            let largest=scores.iter().copied().fold(f64::NEG_INFINITY,f64::max);
            let temperature=0.25;
            for x in &mut scores{*x=((*x-largest)/temperature).exp();}
            let total=scores.iter().sum::<f64>();
            let logits=largest+temperature*(total/group.rows.len()as f64).ln()+weights[d];
            let probability=if logits>=0.{1./(1.+(-logits).exp())}else{let x=logits.exp();x/(1.+x)};
            let error=(probability-if group.positive{1.}else{0.})*cohort_weight;
            gradient[d]+=error;
            for (&score,row) in scores.iter().zip(&group.rows){
                let scale=error*score/total;
                for (v,z) in gradient[..d].iter_mut().zip(*row){*v+=scale*z;}
            }
        }
        correction1*=0.9;correction2*=0.99;
        for i in 0..=d{
            let g=gradient[i]+if i<d{0.01*weights[i]}else{0.};
            first[i]=0.9*first[i]+0.1*g;second[i]=0.99*second[i]+0.01*g*g;
            weights[i]-=0.05*(first[i]/(1.-correction1))/((second[i]/(1.-correction2)).sqrt()+1e-8);
        }
    }
    // Discard the training offset: the serving cutoff is independently fit
    // using the exact same quantized angular decision as earlier models.
    weights.pop();if !normalize(&mut weights){return Ok(None)}
    Ok(Some(weights))
}
fn confounders(rows:&[(String,bool,f64,BTreeSet<String>)],concept:&str,cutoff:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let tags=rows.iter().filter(|row|row.1).flat_map(|row|row.3.iter()).filter(|tag|tag.as_str()!=concept)
        .cloned().collect::<BTreeSet<_>>();
    let mut unresolved=Vec::new();
    for tag in tags{
        let(mut same,mut separate,mut contrast,mut same_hits,mut separate_hits,mut contrast_hits)=(0u64,0u64,0u64,0u64,0u64,0u64);
        for (_,target,score,topics)in rows{
            b.charge(1,c)?;let other=topics.contains(&tag);let hit=u64::from(*score>=cutoff);
            match (*target,other){
                (true,true)=>{same+=1;same_hits+=hit;}
                (true,false)=>{separate+=1;separate_hits+=hit;}
                (false,true)=>{contrast+=1;contrast_hits+=hit;}
                _=>{}
            }
        }
        // Perfect observed coupling is not distinguishable. Discordant
        // positive bags provide genuine opportunity to separate; absent
        // tag still means unknown, not a confirmed negative.
        let coupled=separate==0&&contrast==0;
        let target_without_fails=separate>0&&separate_hits==0&&same_hits>0;
        let same_control_fails=contrast>0&&same>0&&
            (same_hits as u128)*(contrast as u128)<=(contrast_hits as u128)*(same as u128);
        if coupled||target_without_fails||same_control_fails{
            b.reserve(tag.len()as u64+256)?;
            unresolved.push(json!({"concept":tag,"targetAndOtherPositive":same,"targetRecordedWithoutOther":separate,
                "otherPositiveTargetUnlabeled":contrast,"sharedMatches":same_hits,"targetIndependentMatches":separate_hits,
                "otherPositiveMatches":contrast_hits,"reason":if coupled{"inseparable-recorded-cooccurrence"}else{"no-local-separation"}}));
        }
    }
    Ok(unresolved)
}
pub(crate) fn semantic_fit(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let concept=semantic_concept(q)?;
    let bags=semantic_bags(q,b,c)?;
    semantic_fit_bags(concept,bags,&q["priorModels"],q["allowImageScope"]==true,q["allowDiscriminativeFit"]==true,q["allowDensityStudy"]==true,b,c)
}
fn semantic_concept(q:&Value)->Result<&str>{
    Ok(q["concept"].as_str().filter(|s|!s.trim().is_empty()&&!s.chars().any(char::is_control)).ok_or("E_TYPE: semantic target")?)
}
/// Read one exact native projection page at a time, retaining only decoded
/// numerical bags for the same cohort fit. The caller must attest the page
/// before supplying it; no page becomes a separate independently fit model.
pub(crate) fn semantic_fit_paged(q:&Value,b:&mut Budget,c:&AtomicBool,
    mut read:impl FnMut(&Value,&mut Budget)->Result<(Value,u64)>)->Result<Value>{
    let concept=semantic_concept(q)?;
    let pages=q["sources"].as_array().ok_or("E_SHAPE: semantic evidence pages")?;
    let bags=semantic_bags_from(pages,Some(concept),b,c,|descriptor,b,c|{
        let (page,bytes)=read(descriptor,b)?;
        b.reserve(bytes)?;
        let bag=SemanticBag::read(&page,q["allowContextScope"]==true,q["allowDiscriminativeFit"]==true,q["allowDiscriminativeFit"]==true&&q["allowRegionalContrast"]!=false,b,c);
        b.release(bytes);
        bag
    })?;
    semantic_fit_bags(concept,bags,&q["priorModels"],q["allowImageScope"]==true,q["allowDiscriminativeFit"]==true,q["allowDensityStudy"]==true,b,c)
}
fn semantic_fit_bags(concept:&str,bags:Vec<SemanticBag>,prior:&Value,allow_image:bool,allow_discriminative:bool,allow_density:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let study=bags.iter().filter(|v|!v.held()&&!v.quarantined&&!v.previously_consulted).collect::<Vec<_>>();
    let prior_exposure=bags.iter().filter(|v|v.previously_consulted).count();
    let mut quarantined_groups=BTreeMap::<&str,Vec<&Value>>::new();
    for bag in bags.iter().filter(|v|v.quarantined){quarantined_groups.entry(bag.group()).or_default().extend(bag.custody());}
    let quarantined_families=quarantined_groups.into_values().collect::<Vec<_>>();
    let excluded=quarantined_families.iter().flatten().copied().collect::<Vec<_>>();
    for pin in &excluded{b.reserve(crate::operative::canonical(pin)?.len()as u64*2+128)?;}
    // A bridge discovered later can reveal that an already active bank
    // tested a near-original family it had used in study. Fixed prior
    // directions cannot save that invalid qualification. Identify only
    // priors actually touching BOTH sides of the same excluded family.
    let alias=|a:&Value,z:&Value|["source","raster","location","projectionDigest","duplicateGroup"].iter().any(|k|
        a[*k].as_str().zip(z[*k].as_str()).is_some_and(|(x,y)|x==y))||!fingerprint_disjoint(a,z)||publication_overlap(a,z);
    let mut contaminated=BTreeSet::<String>::new();
    if let Some(prior)=prior.as_array().filter(|_|!quarantined_families.is_empty()){for item in prior{
        let id=digest(&item["id"])?;let model=&item["model"];
        if model["schema"]!=SEMANTIC_MODEL||model["concept"]!=concept||model["qualification"]["admitted"]!=true||
            model["canonicalWrite"]!=false||model["semanticLabelEstablished"]!=false{return Err("E_SCOPE: prior bank quarantine custody".into())}
        let study=model["studySources"].as_array().ok_or("E_SCOPE: prior study custody")?;
        let held=model["heldSources"].as_array().ok_or("E_SCOPE: prior held custody")?;
        for (partition,pins) in [("study",study),("held",held)]{for pin in pins{b.charge(1+artist_candidates(pin),c)?;semantic_pin(pin,partition)?;}}
        for family in &quarantined_families{
            let touching=|side:&[Value],b:&mut Budget|->Result<bool>{for pin in side{for source in family{b.charge(1,c)?;if alias(pin,source){return Ok(true)}}}Ok(false)};
            if touching(study,b)?&&touching(held,b)?{contaminated.insert(id.to_owned());break;}
        }
    }}
    // Independently witnessed artists cannot cross the held boundary.
    // Unknown artist provenance is not invented. It is reported separately.
    let mut study_artists=BTreeSet::<&str>::new();
    for &bag in &study{for pin in bag.custody(){b.charge(1,c)?;for artist in possible_artists(pin){
        b.charge(1,c)?;if study_artists.insert(artist){b.reserve(64)?;}
    }}}
    let mut held=Vec::new();
    for bag in bags.iter().filter(|v|v.held()&&!v.quarantined&&!v.previously_consulted){
        let mut overlaps=false;for pin in bag.custody(){b.charge(1,c)?;
            for artist in possible_artists(pin){b.charge(1,c)?;if study_artists.contains(artist){overlaps=true;break;}}
            if overlaps{break;}}
        if !overlaps{held.push(bag);}
    }
    // Exposure-only cohorts can still reveal a newly contaminated prior
    // above. Once custody is reconciled, do not spend costly optimization
    // on a hypothesis that lacks even the necessary untouched positive
    // and unlabeled holdout sides. No study direction is discarded from
    // an admitted bank; new independent arrivals can start the next fit.
    if prior_exposure>0&&(!held.iter().any(|v|v.positive(concept))||!held.iter().any(|v|!v.positive(concept))){
        return Ok(json!({"schema":"asterion.e08-weak-semantic-fit/1","models":[],"status":"waiting-fresh-independent-held-positive-unlabeled",
            "canonicalWrite":false,"semanticLabelEstablished":false,"heldUsedByFit":false,
            "quarantinedCrossPartitionSources":excluded,"previouslyConsultedQualificationFamiliesExcluded":prior_exposure,
            "quarantinedFamilies":quarantined_families,"contaminatedPriorIds":contaminated}));
    }
    let study_pins=study.iter().flat_map(|r|r.custody().cloned()).collect::<Vec<_>>();
    let held_pins=held.iter().flat_map(|r|r.custody().cloned()).collect::<Vec<_>>();
    struct Candidate{direction:String,center:Vec<f64>,cutoff:f64,lift:f64,conservative:f64,confounders:usize,coverage:Vec<String>,contrast_refined:bool,discriminative_refined:bool,scope:AssociationScope}
    fn rank(a:&Candidate,z:&Candidate)->std::cmp::Ordering{
        a.confounders.cmp(&z.confounders).then_with(||z.conservative.total_cmp(&a.conservative))
            .then_with(||z.lift.total_cmp(&a.lift)).then_with(||a.discriminative_refined.cmp(&z.discriminative_refined)).then_with(||a.scope.cmp(&z.scope)).then_with(||a.direction.cmp(&z.direction))
    }
    // Preserve the best study-only mode for each distinct observed
    // positive cohort coverage. Different forms/appearances need not
    // collapse into one average direction. No held example picks a mode.
    let mut candidates=std::collections::BTreeMap::<(AssociationScope,Vec<String>),Candidate>::new();
    let mut seen_directions=BTreeSet::new();
    let mut scopes=vec![AssociationScope::Local];
    if study.iter().chain(held.iter()).all(|bag|bag.context.is_some()){scopes.push(AssociationScope::Contextual);}
    if allow_image{scopes.push(AssociationScope::Image);}
    for &scope in &scopes{for bag in study.iter().copied().filter(|v|v.positive(concept)){
        let rows=scope.rows(bag).ok_or("E_SCOPE: complete contextual cohort")?;
        let seeds:Box<dyn Iterator<Item=&[f64]>>=match scope{
            AssociationScope::Local|AssociationScope::Contextual|AssociationScope::Interaction|AssociationScope::Relative=>Box::new(rows.local.iter().map(|(_,x)|x.as_slice())),
            AssociationScope::Image=>Box::new(rows.whole.iter().map(|x|x.as_slice())),
        };
        for seed in seeds{
            let Some(seed_wire)=encode(seed)else{continue};
            if !seen_directions.insert((scope,seed_wire.clone())){continue;}
            b.reserve(seed_wire.len()as u64+64)?;
            let candidate=b.with_live_scope(|b|{
                b.reserve((rows.d as u64).checked_mul(64).and_then(|v|v.checked_add(study.len()as u64*256)).ok_or("E_LIMIT: semantic direction workspace")?)?;
                let Some(center)=group_centroid(&study,seed,concept,scope,b,c)?else{return Ok(None)};
                let evaluate=|a:&[f64],contrast_refined:bool,b:&mut Budget|->Result<Option<Candidate>>{
                    let Some(encoded)=encode(a)else{return Ok(None)};
                    // Quantized serving and training always agree.
                    let center=decode(&json!(encoded),rows.d,b,c)?;
                    let scores=group_scores(study.iter().copied(),&center,concept,scope,b,c)?;
                    let Some((cutoff,lift,conservative))=fit_cutoff(&scores,b,c)?else{return Ok(None)};
                    let inseparable=confounders(&scores,concept,cutoff,b,c)?.len();
                    let coverage=scores.iter().filter(|row|row.1&&row.2>=cutoff).map(|row|row.0.clone()).collect::<Vec<_>>();
                    Ok(Some(Candidate{direction:encoded,center,cutoff,lift,conservative,confounders:inseparable,coverage,contrast_refined,discriminative_refined:false,scope}))
                };
                let mut best=evaluate(&center,false,b)?;
                // Even when the original direction has no feasible cutoff,
                // compare it with actual local support in the contrasting
                // tagged groups. This optimizes separation, not a threshold
                // relaxation or a promotion of absent labels to negatives.
                let cutoff=best.as_ref().map_or(0.0,|v|v.cutoff);
                let refined=hard_contrast_directions(&study,&center,concept,scope,cutoff,b,c)?;
                for direction in refined{
                    if let Some(candidate)=evaluate(&direction,true,b)?{
                        if best.as_ref().is_none_or(|old| {
                            (candidate.confounders<old.confounders||candidate.conservative>old.conservative||candidate.lift>old.lift)&&
                            rank(&candidate,old).is_lt()
                        }){best=Some(candidate)}
                    }
                }
                Ok(best)
            })?;
            if let Some(candidate)=candidate{
                let key=(candidate.scope,candidate.coverage.clone());
                if candidates.get(&key).is_none_or(|z|rank(&candidate,z).is_lt()){
                    if !candidates.contains_key(&key){
                        b.reserve((candidate.center.len()as u64).checked_mul(16).and_then(|v|v.checked_add(candidate.coverage.len()as u64*256))
                            .and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: retained semantic mode")?)?;
                    }
                    candidates.insert(key,candidate);
                }
            }
        }
    }}
    // General discriminative weak fitting over all study source groups.
    // Keep independently useful directional prototypes rather than
    // substituting a worse fitted family everywhere. A perfect study
    // separator cannot be improved by fitting an additional mode.
    let mut alternate:Option<Candidate>=None;
    let mut relative_alternate:Option<Candidate>=None;
    let mut relative_residual_fit=false;
    if allow_discriminative&&study.iter().chain(held.iter()).all(|bag|bag.interactions.is_some()){
        scopes.push(AssociationScope::Interaction);
    }
    if allow_discriminative&&study.iter().chain(held.iter()).all(|bag|bag.relative.is_some()){scopes.push(AssociationScope::Relative);}
    if allow_discriminative {for scope in scopes{
        let strongest=candidates.values().filter(|q|q.scope==scope).min_by(|a,z|rank(a,z));
        if strongest.is_some_and(|q|q.confounders==0&&q.lift>=1.-1e-12){continue}
        let seed=strongest.map(|q|q.center.clone());
        for start in std::iter::once(None).chain(seed.as_deref().map(Some)){
            // A second initialization is retained only when an existing
            // study-derived prototype actually supplies a distinct seed.
            let candidate=b.with_live_scope(|b|{
                let Some(center)=discriminative_direction(&study,concept,scope,start,b,c)?else{return Ok(None)};
                let Some(direction)=encode(&center)else{return Ok(None)};
                let center=decode(&json!(direction),center.len(),b,c)?;
                let scores=group_scores(study.iter().copied(),&center,concept,scope,b,c)?;
                let Some((cutoff,lift,conservative))=fit_cutoff(&scores,b,c)?else{return Ok(None)};
                let inseparable=confounders(&scores,concept,cutoff,b,c)?.len();
                let coverage=scores.iter().filter(|row|row.1&&row.2>=cutoff).map(|row|row.0.clone()).collect::<Vec<_>>();
                Ok(Some(Candidate{direction,center,cutoff,lift,conservative,confounders:inseparable,coverage,
                    contrast_refined:false,discriminative_refined:true,scope}))
            })?;
            if let Some(candidate)=candidate{
                let slot=if scope==AssociationScope::Relative{&mut relative_alternate}else{&mut alternate};
                if slot.as_ref().is_none_or(|old|rank(&candidate,old).is_lt()){
                    let bytes=(candidate.center.len()as u64).checked_mul(16)
                        .and_then(|v|v.checked_add(candidate.coverage.len()as u64*256)).and_then(|v|v.checked_add(512))
                        .ok_or("E_LIMIT: retained discriminative semantic mode")?;
                    b.reserve(bytes)?;
                    *slot=Some(candidate);
                }
            }
        }
    }}
    let mut ranked=candidates.into_values().collect::<Vec<_>>();
    ranked.sort_by(rank);
    let mut covered=BTreeSet::<(AssociationScope,String)>::new();
    let mut selected=Vec::new();
    for candidate in ranked{
        // A mode adds independent observed positive coverage or does not
        // participate. Only statistically supported, separated study
        // candidates cover groups; the strongest inconclusive candidate
        // may remain in diagnostics without suppressing a later mode.
        let coverage_scope=if candidate.scope==AssociationScope::Contextual{AssociationScope::Local}else{candidate.scope};
        if candidate.confounders==0&&candidate.conservative>0.&&candidate.coverage.iter().any(|g|!covered.contains(&(coverage_scope,g.clone()))){
            covered.extend(candidate.coverage.iter().cloned().map(|g|(coverage_scope,g)));
            selected.push(candidate);
        }else if selected.is_empty(){
            selected.push(candidate);
        }
    }
    // A rare appearance can be swallowed by a source-wide positive mean.
    // Freeze the study-only incumbent bank first, then fit a challenger on
    // its still-uncovered recorded-positive cohorts and the original
    // tagged, target-unlabelled contrasts. This is boosting of exact
    // publisher evidence, never self-generated labels or held feedback.
    // Only one relative candidate (full or residual, selected on study)
    // goes to held evaluation, so a failed alternative cannot fish there.
    if allow_discriminative&&study.iter().chain(held.iter()).all(|v|v.relative.is_some()){
        let proposed=b.with_live_scope(|b|->Result<Option<Candidate>>{
            let mut base=BTreeMap::<String,GroupScore>::new();
            for mode in selected.iter().chain(alternate.iter()).filter(|v|v.confounders==0&&v.conservative>0.){
                let a=group_scores(study.iter().copied(),&mode.center,concept,mode.scope,b,c)?;
                accumulate_union(&mut base,&a,mode.cutoff,b,c)?;
            }
            if base.is_empty(){return Ok(None)}
            b.reserve((study.len()as u64).checked_mul(8).ok_or("E_LIMIT: residual cohort roster")?)?;
            let residual=study.iter().copied().filter(|v|!v.positive(concept)||base.get(v.group()).is_none_or(|hit|hit.2<0.5)).collect::<Vec<_>>();
            if residual.len()==study.len(){return Ok(None)}
            // Every still-uncovered original contributes; optimizer may
            // decline on an actual work/memory grant, preserving the
            // incumbent and the already fitted full-cohort candidate.
            let Some(center)=discriminative_direction(&residual,concept,AssociationScope::Relative,None,b,c)?else{return Ok(None)};
            let Some(direction)=encode(&center)else{return Ok(None)};
            let center=decode(&json!(direction),center.len(),b,c)?;
            let scores=group_scores(study.iter().copied(),&center,concept,AssociationScope::Relative,b,c)?;
            let mut residual_scores=Vec::new();
            for v in scores.iter().filter(|v|!v.1||base.get(&v.0).is_none_or(|hit|hit.2<0.5)){
                b.reserve(v.0.len()as u64+v.3.iter().map(|t|t.len()as u64+64).sum::<u64>()+256)?;
                residual_scores.push(v.clone());
            }
            let Some((cutoff,_,_))=fit_cutoff(&residual_scores,b,c)?else{return Ok(None)};
            let rr=rates(&scores,cutoff);let conservative=conservative_lift(rr);
            let inseparable=confounders(&scores,concept,cutoff,b,c)?.len();
            let coverage=scores.iter().filter(|v|v.1&&v.2>=cutoff).map(|v|v.0.clone()).collect::<Vec<_>>();
            // Require actual study extension with conservative incremental
            // recorded-positive/unlabelled separation. The full union and
            // all original held gates still qualify below.
            let before=base.values().fold((0u64,0u64,0u64,0u64),|mut r,v|{if v.1{r.0+=1;r.1+=u64::from(v.2>=0.5)}else{r.2+=1;r.3+=u64::from(v.2>=0.5)}r});
            let incremental=|candidate:&[GroupScore],threshold:f64,b:&mut Budget|->Result<(u64,u64,u64,u64)>{
                let mut after=before;
                for v in candidate{b.charge(1,c)?;
                    let old=base.get(&v.0).ok_or("E_INVARIANT: residual study roster")?;
                    if old.1!=v.1||old.3!=v.3{return Err("E_INVARIANT: residual study label roster".into())}
                    if old.2<0.5&&v.2>=threshold{if v.1{after.1+=1}else{after.3+=1}}
                }Ok(after)
            };
            let after=incremental(&scores,cutoff,b)?;
            if after.1<=before.1||after.3>before.3||conservative_lift(rates(&residual_scores,cutoff))<=0.{return Ok(None)}
            if let Some(old)=relative_alternate.as_ref(){
                let existing=group_scores(study.iter().copied(),&old.center,concept,old.scope,b,c)?;
                let previous=incremental(&existing,old.cutoff,b)?;
                if previous.3<=before.3&&previous.1>=after.1{return Ok(None)}
            }
            Ok(Some(Candidate{direction,center,cutoff,lift:lift(rr),conservative,confounders:inseparable,coverage,
                contrast_refined:false,discriminative_refined:true,scope:AssociationScope::Relative}))
        })?;
        if let Some(candidate)=proposed{
            b.reserve((candidate.center.len()as u64).checked_mul(16).and_then(|v|v.checked_add(candidate.coverage.len()as u64*256)).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: residual semantic mode")?)?;
            relative_alternate=Some(candidate);relative_residual_fit=true;
        }
    }
    if selected.is_empty()&&alternate.is_none()&&relative_alternate.is_none(){
        return Ok(json!({"schema":"asterion.e08-weak-semantic-fit/1","models":[],"status":"insufficient-distinct-positive-unlabeled-local-evidence",
            "canonicalWrite":false,"semanticLabelEstablished":false,"heldUsedByFit":false,
            "quarantinedCrossPartitionSources":excluded,"previouslyConsultedQualificationFamiliesExcluded":prior_exposure,"quarantinedFamilies":quarantined_families,"contaminatedPriorIds":contaminated}))
    }
    let multiplicity=selected.len()as u64;
    let known_artists=study.iter().chain(held.iter()).all(|v|v.artist.is_some())&&!held.is_empty();
    let independent_publisher=held.iter().filter_map(|v|v.publisher.as_ref()).any(|p|study.iter().all(|z|z.publisher.as_ref()!=Some(p)));
    let mut models=Vec::new();
    let mut union_study=std::collections::BTreeMap::<String,GroupScore>::new();
    let mut union_held=std::collections::BTreeMap::<String,GroupScore>::new();
    for Candidate{direction,center,cutoff,coverage,contrast_refined,discriminative_refined,scope,..} in selected{
        let study_scores=group_scores(study.iter().copied(),&center,concept,scope,b,c)?;
        let held_scores=group_scores(held.iter().copied(),&center,concept,scope,b,c)?;
        let sr=rates(&study_scores,cutoff);let hr=rates(&held_scores,cutoff);
        if multiplicity>1{accumulate_union(&mut union_study,&study_scores,cutoff,b,c)?;accumulate_union(&mut union_held,&held_scores,cutoff,b,c)?;}
        let unresolved=confounders(&study_scores,concept,cutoff,b,c)?;
        let held_unresolved=confounders(&held_scores,concept,cutoff,b,c)?;
        // When an ordinary concept has several study-selected modes, use a
        // union-bound simultaneous concentration penalty on the held rates.
        // We never fish through held examples for the prettiest direction.
        let adjusted=if multiplicity==1{conservative_lift(hr)}
            else if hr.0==0||hr.2==0{-1.}
            else {
                let logarithm=(40.*(multiplicity+1)as f64).ln();
                lift(hr)-(logarithm/(2.*hr.0 as f64)).sqrt()-(logarithm/(2.*hr.2 as f64)).sqrt()
            };
        let admitted=sr.0>=2&&sr.2>=2&&hr.0>=2&&hr.2>=2&&conservative_lift(sr)>0.&&adjusted>0.
            &&unresolved.is_empty()&&held_unresolved.is_empty();
        let artist_transfer=b.with_live_scope(|b|provenance_transfer(&held,&held_scores,cutoff,true,b,c))?;
        let publisher_transfer=b.with_live_scope(|b|provenance_transfer(&held,&held_scores,cutoff,false,b,c))?;
        let qualification=json!({"admitted":admitted,"study":contrast_wire(sr),"held":contrast_wire(hr),
            "heldArtistTransfer":artist_transfer,"heldPublisherTransfer":publisher_transfer,
            "studyConfounders":unresolved,"heldConfounders":held_unresolved,"heldUsedByFit":false,
            "studyPositiveGroupsCovered":coverage,"studySelectedModeCount":multiplicity,"heldAdjustedConservativeLift":adjusted,
            "studyHardUnlabelledContrastRefinement":contrast_refined,"studyDiscriminativeRegionalFit":discriminative_refined,
            "heldSourceGroupsIndependent":!held.is_empty(),"heldArtistGroupsIndependentlyWitnessed":known_artists,
            "heldCrossPublisherWitness":independent_publisher,"heldArtistOverlapExcluded":bags.iter().filter(|v|v.held()&&!v.quarantined&&!v.previously_consulted).count()-held.len(),
            "previouslyConsultedQualificationFamiliesExcluded":prior_exposure,
            "confidenceKind":scope.confidence_kind(),"localizationScope":scope.wire(),
            "sourceTopicWitnessPolicy":"exact-physical-original-positive-only/1",
            "semanticAccuracyEstablished":false,"absenceIsUnknown":true,"localizedRegionGroundTruth":false});
        let mut model=json!({"schema":SEMANTIC_MODEL,"concept":concept,"direction":direction,"dimension":center.len(),"cutoff":cutoff,
            "observationScope":scope.wire(),
            "studySources":study_pins,"heldSources":held_pins,"qualification":qualification,
            "canonicalWrite":false,"semanticLabelEstablished":false});
        scope.attach_family(&mut model);
        b.reserve(crate::operative::canonical(&model)?.len()as u64+512)?;
        models.push(model);
    }
    if multiplicity>1{
        // Initial banks need the same actual joint serving qualification as
        // later retained/new-mode unions. Multiple individually acceptable
        // modes can accumulate disjoint false-positive hits. Freeze all
        // study-selected modes before held evaluation, then test the union
        // rather than quietly OR-ing whichever held modes looked best.
        let ss=union_study.into_values().collect::<Vec<_>>();let hs=union_held.into_values().collect::<Vec<_>>();
        let sr=rates(&ss,0.5);let hr=rates(&hs,0.5);
        let adjusted=if hr.0==0||hr.2==0{-1.}else{
            let logarithm=(40.*(multiplicity+1)as f64).ln();
            lift(hr)-(logarithm/(2.*hr.0 as f64)).sqrt()-(logarithm/(2.*hr.2 as f64)).sqrt()
        };
        let accepted=models.iter().all(|m|m["qualification"]["admitted"]==true)&&conservative_lift(sr)>0.&&adjusted>0.&&
            confounders(&ss,concept,0.5,b,c)?.is_empty()&&confounders(&hs,concept,0.5,b,c)?.is_empty();
        for (i,model) in models.iter_mut().enumerate(){
            model["qualification"]["initialJointBankQualified"]=json!(accepted);
            model["qualification"]["initialUnionStudy"]=contrast_wire(sr);
            model["qualification"]["initialUnionHeld"]=contrast_wire(hr);
            model["qualification"]["initialUnionAdjustedConservativeLift"]=json!(adjusted);
            // The strongest mode was chosen first by study-only rank. A
            // failed union cannot cause post-hoc held selection of another
            // direction; only that preselected mode may remain admitted.
            if !accepted&&i>0{model["qualification"]["admitted"]=json!(false);}
        }
    }
    // A second family is a predeclared challenger, not a held-selected
    // replacement for the existing angular/interaction bank. Keep the
    // incumbent's qualification unchanged; the new family must improve
    // held-group recall without raising unlabelled matched cohorts under
    // its own simultaneous bank qualification.
    for (extra,Candidate{direction,center,cutoff,coverage,scope,..}) in alternate.into_iter().map(|v|(0u64,v)).chain(relative_alternate.into_iter().map(|v|(1u64,v))){
        let study_scores=group_scores(study.iter().copied(),&center,concept,scope,b,c)?;
        let held_scores=group_scores(held.iter().copied(),&center,concept,scope,b,c)?;
        let sr=rates(&study_scores,cutoff);let hr=rates(&held_scores,cutoff);
        let study_confounds=confounders(&study_scores,concept,cutoff,b,c)?;
        let held_confounds=confounders(&held_scores,concept,cutoff,b,c)?;
        // Predeclare one new candidate BEFORE opening held evidence. A
        // simultaneous bound accounts for this additional hypothesis and
        // its possible union with the old independently selected bank.
        let logarithm=(40.*(multiplicity+2+extra)as f64).ln();
        let adjusted_lift=|r:(u64,u64,u64,u64)|if r.0==0||r.2==0{-1.}else{
            lift(r)-(logarithm/(2.*r.0 as f64)).sqrt()-(logarithm/(2.*r.2 as f64)).sqrt()};
        let adjusted=adjusted_lift(hr);
        let qualified=sr.0>=2&&sr.2>=2&&hr.0>=2&&hr.2>=2&&conservative_lift(sr)>0.&&adjusted>0.&&
            study_confounds.is_empty()&&held_confounds.is_empty();
        let mut admitted=false;
        let mut union_study=Value::Null;let mut union_held=Value::Null;let mut union_adjusted=Value::Null;
        if qualified{
            let mut old_study=BTreeMap::<String,GroupScore>::new();let mut old_held=BTreeMap::<String,GroupScore>::new();
            let preceding=models.iter().filter(|m|m["qualification"]["admitted"]==true).count();
            for mode in models.iter().filter(|m|m["qualification"]["admitted"]==true){
                let s=AssociationScope::parse(mode)?;let w=decode(&mode["direction"],n(&mode["dimension"])?,b,c)?;
                let threshold=mode["cutoff"].as_f64().ok_or("E_NUMERIC: prior study cutoff")?;
                let a=group_scores(study.iter().copied(),&w,concept,s,b,c)?;let z=group_scores(held.iter().copied(),&w,concept,s,b,c)?;
                accumulate_union(&mut old_study,&a,threshold,b,c)?;accumulate_union(&mut old_held,&z,threshold,b,c)?;
            }
            let before_study=rates(&old_study.values().cloned().collect::<Vec<_>>(),0.5);
            let before_held=rates(&old_held.values().cloned().collect::<Vec<_>>(),0.5);
            accumulate_union(&mut old_study,&study_scores,cutoff,b,c)?;accumulate_union(&mut old_held,&held_scores,cutoff,b,c)?;
            let a=old_study.into_values().collect::<Vec<_>>();let z=old_held.into_values().collect::<Vec<_>>();
            let ar=rates(&a,0.5);let zr=rates(&z,0.5);let union=adjusted_lift(zr);
            // Never replace a working prototype with a fitted alternative
            // on the basis of study loss or coincidental held coverage.
            // Expand only if source-group coverage actually increases and
            // target-unlabelled matched cohorts do not increase on held.
            // If no old mode qualified, keep the independently admitted
            // candidate without granting any new category authority.
            admitted=conservative_lift(ar)>0.&&union>0.&&confounders(&a,concept,0.5,b,c)?.is_empty()&&
                confounders(&z,concept,0.5,b,c)?.is_empty()&&
                (preceding==0||(ar.1>=before_study.1&&zr.1>before_held.1&&zr.3<=before_held.3));
            if admitted{
                union_study=contrast_wire(ar);union_held=contrast_wire(zr);union_adjusted=json!(union);
                for model in models.iter_mut().filter(|m|m["qualification"]["admitted"]==true){
                    model["qualification"]["initialJointBankQualified"]=json!(true);
                    model["qualification"]["initialUnionStudy"]=union_study.clone();model["qualification"]["initialUnionHeld"]=union_held.clone();
                    model["qualification"]["initialUnionAdjustedConservativeLift"]=union_adjusted.clone();
                }
            }
        }
        let artist_transfer=b.with_live_scope(|b|provenance_transfer(&held,&held_scores,cutoff,true,b,c))?;
        let publisher_transfer=b.with_live_scope(|b|provenance_transfer(&held,&held_scores,cutoff,false,b,c))?;
        let qualification=json!({"admitted":admitted,"study":contrast_wire(sr),"held":contrast_wire(hr),
            "heldArtistTransfer":artist_transfer,"heldPublisherTransfer":publisher_transfer,
            "studyConfounders":study_confounds,"heldConfounders":held_confounds,"heldUsedByFit":false,
            "studyPositiveGroupsCovered":coverage,"studySelectedModeCount":multiplicity+1+extra,"heldAdjustedConservativeLift":adjusted,
            "studyDiscriminativeRegionalFit":true,"studyHardUnlabelledContrastRefinement":false,"studyRegionalNuisanceResidual":scope==AssociationScope::Relative,"studyArtistProvenanceBalanced":scope==AssociationScope::Relative,
            "studyUncoveredPositiveCurriculum":scope==AssociationScope::Relative&&relative_residual_fit,
            "initialJointBankQualified":admitted,"initialUnionStudy":union_study,"initialUnionHeld":union_held,
            "initialUnionAdjustedConservativeLift":union_adjusted,"initialExpansionRequiresNonregression":true,
            "heldSourceGroupsIndependent":!held.is_empty(),"heldArtistGroupsIndependentlyWitnessed":known_artists,
            "heldCrossPublisherWitness":independent_publisher,"heldArtistOverlapExcluded":bags.iter().filter(|v|v.held()&&!v.quarantined&&!v.previously_consulted).count()-held.len(),
            "previouslyConsultedQualificationFamiliesExcluded":prior_exposure,
            "confidenceKind":scope.confidence_kind(),"localizationScope":scope.wire(),
            "sourceTopicWitnessPolicy":"exact-physical-original-positive-only/1",
            "semanticAccuracyEstablished":false,"absenceIsUnknown":true,"localizedRegionGroundTruth":false});
        let mut model=json!({"schema":SEMANTIC_MODEL,"concept":concept,"direction":direction,"dimension":center.len(),"cutoff":cutoff,
            "observationScope":scope.wire(),"studySources":study_pins,"heldSources":held_pins,"qualification":qualification,
            "canonicalWrite":false,"semanticLabelEstablished":false});
        scope.attach_family(&mut model);
        b.reserve(crate::operative::canonical(&model)?.len()as u64+512)?;
        models.push(model);
    }
    let mut result=json!({"schema":"asterion.e08-weak-semantic-fit/1","models":models,"canonicalWrite":false,
        "semanticLabelEstablished":false,"heldUsedByFit":false,"quarantinedCrossPartitionSources":excluded,"previouslyConsultedQualificationFamiliesExcluded":prior_exposure,
        "quarantinedFamilies":quarantined_families,"contaminatedPriorIds":contaminated});
    if let Some(prior)=prior.as_array().filter(|v|!v.is_empty()&&contaminated.is_empty()){
        // The extra feature family is a predeclared extension hypothesis.
        // It must not block a previously available joint qualification.
        // Requalify the incumbent proposal unchanged; evaluate the expanded
        // bank with the identical fresh held roster and its larger
        // simultaneous bound. Admit only a measured, nonregressing
        // extension, never a post-hoc held-selected replacement.
        let next=result["models"].as_array().unwrap();
        let ordinary=next.iter().filter(|m|m["featureFamily"]!="leave-one-aperture-out-contrast/1").collect::<Vec<_>>();
        let all=next.iter().collect::<Vec<_>>();
        let mut joint=b.with_live_scope(|b|joint_qualification_refs(concept,&study,&held,prior,&ordinary,true,b,c))?;
        if all.len()!=ordinary.len(){
            let retained=joint.as_ref().map(|(models,_)|crate::operative::canonical(models).map(|v|v.len()as u64)).transpose()?.unwrap_or(0);
            b.reserve(retained)?;
            // Fixed-only comparison is not itself a new edition. It
            // establishes what the old bank does on the same fresh cohort
            // if the standard proposal supplied no genuinely new modes.
            let comparison=b.with_live_scope(|b|->Result<Option<(Value,Value)>>{
                if let Some((models,_))=&joint{return Ok(Some((models[0]["qualification"]["jointUnionStudy"].clone(),models[0]["qualification"]["jointUnionHeld"].clone())))}
                let Some((models,_))=joint_qualification_refs(concept,&study,&held,prior,&[],false,b,c)?else{return Ok(None)};
                Ok(Some((models[0]["qualification"]["jointUnionStudy"].clone(),models[0]["qualification"]["jointUnionHeld"].clone())))
            });
            let extra=b.with_live_scope(|b|->Result<Option<(Value,Vec<String>)>>{
                let Some((before_study,before_held))=comparison?else{return Ok(None)};
                let Some((m,ids))=joint_qualification_refs(concept,&study,&held,prior,&all,true,b,c)?else{return Ok(None)};
                let after_study=&m[0]["qualification"]["jointUnionStudy"];
                let after_held=&m[0]["qualification"]["jointUnionHeld"];
                let comparable=|a:&Value,z:&Value|a["positiveGroups"]==z["positiveGroups"]&&a["unlabeledGroups"]==z["unlabeledGroups"];
                let nonregressing=|a:&Value,z:&Value|a["positiveMatches"].as_u64()>=z["positiveMatches"].as_u64()&&a["unlabeledMatches"].as_u64()<=z["unlabeledMatches"].as_u64();
                if comparable(after_study,&before_study)&&comparable(after_held,&before_held)&&nonregressing(after_study,&before_study)&&
                    nonregressing(after_held,&before_held)&&after_held["positiveMatches"].as_u64()>before_held["positiveMatches"].as_u64(){Ok(Some((m,ids)))}else{Ok(None)}
            });
            b.release(retained);
            match extra{Ok(Some(expanded))=>joint=Some(expanded),Ok(None)=>{},Err(error)=>{
                // Optional extra qualification cannot revoke a valid
                // ordinary edition on an actual resource grant refusal.
                let msg=error.to_string();if !msg.contains("E_RESOURCE")&&!msg.contains("E_BUDGET"){return Err(error)}
            }}
        }
        if let Some((models,ids))=joint{
            b.reserve(crate::operative::canonical(&models)?.len()as u64)?;
            result["models"]=models;
            result["jointPriorModeCount"]=json!(ids.len());
            result["jointPriorIds"]=json!(ids);
        }
    }
    // A predeclared research mode is never a recognition model. It has its
    // own fit/calibration state and identical source-custody held roster.
    // Ordinary qualification remains usable if optional resources decline.
    if allow_density&&allow_discriminative{
        let mut held_consulted=false;
        let study_result=b.with_live_scope(|b|->Result<Option<Value>>{
            let mut incumbent=BTreeMap::<String,GroupScore>::new();
            // Compare against the actual ordinary bank proposal on exactly
            // the same fresh held roster, not the public drawing benchmark.
            for model in result["models"].as_array().into_iter().flatten().filter(|v|v["qualification"]["admitted"]==true){
                let scope=AssociationScope::parse(model)?;
                let direction=decode(&model["direction"],n(&model["dimension"])?,b,c)?;
                let cutoff=model["cutoff"].as_f64().ok_or("E_NUMERIC: density incumbent cutoff")?;
                let scores=group_scores(held.iter().copied(),&direction,concept,scope,b,c)?;
                accumulate_union(&mut incumbent,&scores,cutoff,b,c)?;
            }
            density::study(concept,&study,&held,allow_image,&study_pins,&held_pins,&incumbent,&mut held_consulted,b,c)
        });
        match study_result{
            Ok(Some(receipt))=>{let amount=crate::operative::canonical(&receipt)?.len()as u64;
                if amount<=b.max_bytes.saturating_sub(b.live_bytes){b.reserve(amount)?;result["densityStudy"]=receipt;}
            },Ok(None)=>{},Err(error)=>{let reason=error.to_string();if !reason.contains("E_BUDGET")&&!reason.contains("E_RESOURCE")&&!reason.contains("E_LIMIT: density")&&!reason.contains("E_LIMIT: retained density"){return Err(error)}}
        }
        // Even when a grant prevents retaining the optional parameters, a
        // consulted held family is spent, not silently recycled next time.
        if held_consulted&&result["densityStudy"].is_null(){result["densityHeldExposed"]=Value::Array(held_pins);}
    }
    Ok(result)
}
/// Prior modes are fixed before the new cohort's held population is
/// examined. The full proposed serving bank is tested with simultaneous
/// uncertainty bounds and every mode must pass. If any mode fails, the
/// ordinary independently qualified candidate is still returned for archival;
/// the caller must never independently union it with the prior bank.
fn joint_qualification(concept:&str,study:&[&SemanticBag],held:&[&SemanticBag],prior:&[Value],next:&[Value],
    b:&mut Budget,c:&AtomicBool)->Result<Option<(Value,Vec<String>)>>{
    let next=next.iter().collect::<Vec<_>>();
    joint_qualification_refs(concept,study,held,prior,&next,true,b,c)
}
fn joint_qualification_refs(concept:&str,study:&[&SemanticBag],held:&[&SemanticBag],prior:&[Value],next:&[&Value],
    require_expansion:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<(Value,Vec<String>)>>{
    let mut prior_ids=BTreeSet::<String>::new();
    let mut prior_study=std::collections::BTreeMap::<String,Value>::new();
    let mut prior_held=std::collections::BTreeMap::<String,Value>::new();
    let mut proposals=Vec::<&Value>::new();
    let mut directions=BTreeSet::<(String,u64,usize,AssociationScope)>::new();
    let key=|model:&Value|->Result<(String,u64,usize,AssociationScope)>{
        let direction=model["direction"].as_str().ok_or("E_TYPE: fixed semantic direction")?.to_owned();
        let cutoff=model["cutoff"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=1.).ok_or("E_NUMERIC: fixed semantic cutoff")?;
        Ok((direction,cutoff.to_bits(),n(&model["dimension"])?,AssociationScope::parse(model)?))
    };
    for item in prior{
        let id=digest(&item["id"])?;
        if !prior_ids.insert(id.to_owned()){return Err("E_EVIDENCE: duplicate prior semantic mode".into())}
        let model=&item["model"];
        if model["schema"]!=SEMANTIC_MODEL||model["concept"]!=concept||model["qualification"]["admitted"]!=true||
            model["canonicalWrite"]!=false||model["semanticLabelEstablished"]!=false{
            return Err("E_SCOPE: exact prior qualified semantic mode".into())
        }
        for (partition,field,bank) in [("study","studySources",&mut prior_study),("held","heldSources",&mut prior_held)]{
            let pins=model[field].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact prior semantic source custody")?;
            for row in pins{
                b.charge(artist_candidates(row),c)?;
                let pin=semantic_pin(row,partition)?;
                let canonical=String::from_utf8(crate::operative::canonical(&pin)?)?;
                if !bank.contains_key(&canonical){b.reserve(canonical.len()as u64*2+256)?;bank.insert(canonical,pin);}
            }
        }
        if directions.insert(key(model)?){proposals.push(model);}
    }
    let prior_count=proposals.len();
    for model in next{if directions.insert(key(model)?){proposals.push(model);}}
    if require_expansion&&proposals.len()==prior_count{return Ok(None)}
    // Prior held evidence cannot inform newly fitted directions. Exact and
    // near-duplicate original pins and independently known artist groups are
    // all excluded, not just identical database row ids.
    let disjoint_cohort=|a:&Value,z:&Value|disjoint(a,z)&&
        a["duplicateGroup"].as_str().zip(z["duplicateGroup"].as_str()).is_none_or(|(x,y)|x!=y)&&
        !artist_overlap(a,z)&&!publication_overlap(a,z);
    for current in study{
        for pin in prior_held.values(){for row in current.custody(){b.charge(1+artist_candidates(row)+artist_candidates(pin),c)?;if !disjoint_cohort(row,pin){return Ok(None)}}}
    }
    let mut fresh_held=Vec::new();
    for current in held{
        let mut fresh=true;
        'historical:for pin in prior_study.values().chain(prior_held.values()){
            for row in current.custody(){b.charge(1+artist_candidates(row)+artist_candidates(pin),c)?;if !disjoint_cohort(row,pin){fresh=false;break 'historical;}}
        }
        if fresh{fresh_held.push(*current);}
    }
    if fresh_held.is_empty(){return Ok(None)}
    // Keep every previous consulted source as custody, even if it is not
    // counted in new qualification, then record the actual fresh test pins.
    for (bank,cohort) in [(&mut prior_study,study),(&mut prior_held,held)]{
        for row in cohort{for pin in row.custody(){
            let encoded=String::from_utf8(crate::operative::canonical(pin)?)?;
            if !bank.contains_key(&encoded){b.reserve(encoded.len()as u64*2+256)?;bank.insert(encoded,pin.clone());}
        }}
    }
    let study_pins=prior_study.into_values().collect::<Vec<_>>();
    let held_pins=prior_held.into_values().collect::<Vec<_>>();
    let multiplicity=proposals.len()as u64;
    let artists=study.iter().chain(fresh_held.iter()).all(|v|v.artist.is_some());
    let independent_publisher=fresh_held.iter().filter_map(|v|v.publisher.as_ref()).any(|p|study.iter().all(|z|z.publisher.as_ref()!=Some(p)));
    let mut combined=Vec::new();
    let mut union_study=std::collections::BTreeMap::<String,GroupScore>::new();
    let mut union_held=std::collections::BTreeMap::<String,GroupScore>::new();
    // The full serving union is an additional statistical comparison, not
    // merely a collection of individually acceptable decisions. Measure
    // the fixed incumbent on exactly these fresh source rows BEFORE any
    // proposed mode contributes. A later appended ordinary mode must meet
    // the same nonregression rule as the dedicated relative challenger.
    let counts=|rows:&BTreeMap<String,GroupScore>|rows.values().fold((0u64,0u64,0u64,0u64),|mut r,row|{
        if row.1{r.0+=1;r.1+=u64::from(row.2>=0.5)}else{r.2+=1;r.3+=u64::from(row.2>=0.5)}r});
    let mut incumbent=None;
    for (ordinal,model) in proposals.into_iter().enumerate(){
        let(direction,bits,dimension,scope)=key(model)?;let cutoff=f64::from_bits(bits);
        let center=decode(&json!(direction),dimension,b,c)?;
        if study.iter().chain(fresh_held.iter()).any(|v|scope.rows(v).is_none_or(|rows|rows.d!=dimension)){return Ok(None)}
        let ss=group_scores(study.iter().copied(),&center,concept,scope,b,c)?;
        let hs=group_scores(fresh_held.iter().copied(),&center,concept,scope,b,c)?;
        let sr=rates(&ss,cutoff);let hr=rates(&hs,cutoff);
        let study_confounds=confounders(&ss,concept,cutoff,b,c)?;let held_confounds=confounders(&hs,concept,cutoff,b,c)?;
        let coverage=ss.iter().filter(|row|row.1&&row.2>=cutoff).map(|row|row.0.clone()).collect::<Vec<_>>();
        accumulate_union(&mut union_study,&ss,cutoff,b,c)?;accumulate_union(&mut union_held,&hs,cutoff,b,c)?;
        if ordinal+1==prior_count{
            b.charge((union_study.len()as u64).checked_add(union_held.len()as u64).ok_or("E_LIMIT: incumbent comparison roster")?,c)?;
            incumbent=Some((counts(&union_study),counts(&union_held)));
        }
        if sr.0<2||sr.2<2||hr.0<2||hr.2<2{return Ok(None)}
        let logarithm=(40.*(multiplicity+1)as f64).ln();
        let adjusted=lift(hr)-(logarithm/(2.*hr.0 as f64)).sqrt()-(logarithm/(2.*hr.2 as f64)).sqrt();
        if conservative_lift(sr)<=0.||adjusted<=0.||!study_confounds.is_empty()||!held_confounds.is_empty(){return Ok(None)}
        let artist_transfer=b.with_live_scope(|b|provenance_transfer(&fresh_held,&hs,cutoff,true,b,c))?;
        let publisher_transfer=b.with_live_scope(|b|provenance_transfer(&fresh_held,&hs,cutoff,false,b,c))?;
        let qualification=json!({"admitted":true,"study":contrast_wire(sr),"held":contrast_wire(hr),
            "heldArtistTransfer":artist_transfer,"heldPublisherTransfer":publisher_transfer,
            "studyConfounders":study_confounds,"heldConfounders":held_confounds,"heldUsedByFit":false,
            "studyPositiveGroupsCovered":coverage,"studySelectedModeCount":multiplicity,"heldAdjustedConservativeLift":adjusted,
            "heldSourceGroupsIndependent":true,"heldArtistGroupsIndependentlyWitnessed":artists,
            "heldCrossPublisherWitness":independent_publisher,"heldArtistOverlapExcluded":held.len()-fresh_held.len(),
            "confidenceKind":scope.confidence_kind(),"localizationScope":scope.wire(),
            "semanticAccuracyEstablished":false,"absenceIsUnknown":true,"localizedRegionGroundTruth":false,
            "jointFixedModeRequalification":true,"freshJointHeldOnly":true,
            "sourceTopicWitnessPolicy":model["qualification"]["sourceTopicWitnessPolicy"],
            "freshQualificationSourceWitnessPolicy":"exact-physical-original-positive-only/1",
            "studyHardUnlabelledContrastRefinement":model["qualification"]["studyHardUnlabelledContrastRefinement"]==true,
            "studyDiscriminativeRegionalFit":model["qualification"]["studyDiscriminativeRegionalFit"]==true,
            "studyRegionalNuisanceResidual":model["qualification"]["studyRegionalNuisanceResidual"]==true,
            "studyArtistProvenanceBalanced":model["qualification"]["studyArtistProvenanceBalanced"]==true,
            "studyUncoveredPositiveCurriculum":model["qualification"]["studyUncoveredPositiveCurriculum"]==true});
        let mut mode=json!({"schema":SEMANTIC_MODEL,"concept":concept,"direction":direction,"dimension":dimension,"cutoff":cutoff,"observationScope":scope.wire(),
            "studySources":study_pins,"heldSources":held_pins,"qualification":qualification,
            "canonicalWrite":false,"semanticLabelEstablished":false});
        scope.attach_family(&mut mode);
        b.reserve(crate::operative::canonical(&mode)?.len()as u64+512)?;
        combined.push(mode);
    }
    let us=union_study.into_values().collect::<Vec<_>>();
    let uh=union_held.into_values().collect::<Vec<_>>();
    let sr=rates(&us,0.5);let hr=rates(&uh,0.5);
    if hr.0<2||hr.2<2{return Ok(None)}
    let logarithm=(40.*(multiplicity+1)as f64).ln();
    let union_adjusted=lift(hr)-(logarithm/(2.*hr.0 as f64)).sqrt()-(logarithm/(2.*hr.2 as f64)).sqrt();
    if conservative_lift(sr)<=0.||union_adjusted<=0.||!confounders(&us,concept,0.5,b,c)?.is_empty()||
        !confounders(&uh,concept,0.5,b,c)?.is_empty(){return Ok(None)}
    let expansion=if require_expansion&&prior_count>0{
        let Some((a,z))=incumbent else{return Err("E_INVARIANT: retained semantic incumbent comparison".into())};
        let comparable=|old:(u64,u64,u64,u64),new:(u64,u64,u64,u64)|
            old.0==new.0&&old.2==new.2&&new.1>=old.1&&new.3<=old.3;
        // Missing target tags remain unknown, not semantic negatives.
        // Nevertheless an optional extension must NOT add new matched
        // target-unlabelled groups on the identical fresh roster, or claim
        // progress when it only repackages the existing decisions.
        // No additional target-unlabelled detection can be hidden by a
        // prolific artist's aggregate because the fixed union only adds hits.
        if !comparable(a,sr)||!comparable(z,hr)||hr.1<=z.1{return Ok(None)}
        true
    }else{false};
    for model in &mut combined{
        model["qualification"]["jointPriorIds"]=json!(prior_ids.iter().collect::<Vec<_>>());
        model["qualification"]["jointUnionStudy"]=contrast_wire(sr);
        model["qualification"]["jointUnionHeld"]=contrast_wire(hr);
        model["qualification"]["jointUnionAdjustedConservativeLift"]=json!(union_adjusted);
        if expansion{let (a,z)=incumbent.unwrap();
            model["qualification"]["jointExpansionNonregressing"]=json!(true);
            model["qualification"]["jointIncumbentStudy"]=contrast_wire(a);
            model["qualification"]["jointIncumbentHeld"]=contrast_wire(z);
        }
    }
    Ok(Some((json!(combined),prior_ids.into_iter().collect())))
}
/// Compute the exact qualification digest without a temporary complete
/// serialized copy of its potentially very large historical custody roster.
/// The consumed canonical byte/work receipt is identical to canonical().
fn qualification_receipt(qualification:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    struct MeteredHash{hash:Sha256,bytes:u64}
    impl std::io::Write for MeteredHash{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            self.bytes=self.bytes.checked_add(bytes.len()as u64).ok_or_else(||std::io::Error::other("E_LIMIT: semantic qualification digest"))?;
            self.hash.update(bytes);Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut writer=MeteredHash{hash:Sha256::new(),bytes:0};crate::operative::write_canonical(qualification,&mut writer)?;
    b.charge(writer.bytes,c)?;Ok(format!("{:x}",writer.hash.finalize()))
}
pub(crate) fn semantic_observe(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let source=&q["source"];
    if source["partition"]!="query"{return Err("E_SCOPE: semantic query partition".into())}
    let models=q["models"].as_array().ok_or("E_SHAPE: semantic models")?;
    let context=models.iter().any(|item|item["model"]["featureFamily"]=="adjacent-two-hop-apertures/1");
    let interactions=models.iter().any(|item|item["model"]["featureFamily"]=="orthogonal-aperture-interactions/1");
    let relative=models.iter().any(|item|item["model"]["featureFamily"]=="leave-one-aperture-out-contrast/1");
    let bag=SemanticBag::read(source,context,interactions,relative,b,c)?;
    let mut observations=Vec::new();
    let merged_geometry=q.get("geometryObservations").filter(|x|!x.is_null());
    if merged_geometry.is_some()&&!models.is_empty(){return Err("E_SCOPE: geometry-only reconciliation cannot teach or replace semantic inference".into())}
    let bounds_by_region=source["projection"]["regions"].as_array().ok_or("E_SHAPE: semantic projection region roster")?
        .iter().filter_map(|row|row["region"].as_u64().map(|id|(id,row.get("sourceBounds")))).collect::<std::collections::BTreeMap<_,_>>();
    b.reserve((bounds_by_region.len()as u64).checked_mul(64).ok_or("E_LIMIT: source bounds index")?)?;
    let mut custody=QueryPinChecks::new(b);
    // End the optional query cache's memory scope on both success and error.
    let evaluated=(||->Result<()>{for item in models{
        let id=digest(&item["id"])?;let model=&item["model"];
        if model["schema"]!=SEMANTIC_MODEL||model["canonicalWrite"]!=false||model["semanticLabelEstablished"]!=false||
            model["qualification"]["admitted"]!=true{continue;}
        let mut duplicate=false;
        for side in ["studySources","heldSources"]{
            for pin in model[side].as_array().ok_or("E_EVIDENCE: exact semantic fit custody")?{
                custody.validate(pin,if side=="studySources"{"study"}else{"held"},b,c)?;
                if !query_disjoint(&bag.pin,pin){duplicate=true;break;}
            }
            if duplicate{break;}
        }
        let scope=AssociationScope::parse(model)?;
        let Some(rows)=scope.rows(&bag)else{continue};
        if duplicate||n(&model["dimension"])?!=rows.d{continue;}
        let cutoff=model["cutoff"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=1.).ok_or("E_NUMERIC: semantic cutoff")?;
        let qualification=&model["qualification"];
        if qualification["confidenceKind"]!=scope.confidence_kind(){continue;}
        let mut confidence=qualification["heldAdjustedConservativeLift"].as_f64().unwrap_or(0.).min(
            qualification["study"]["conservativeLift90"].as_f64().unwrap_or(0.)).clamp(0.,1.);
        if qualification["jointFixedModeRequalification"]==true{
            confidence=confidence.min(qualification["jointUnionAdjustedConservativeLift"].as_f64().unwrap_or(0.))
                .min(qualification["jointUnionStudy"]["conservativeLift90"].as_f64().unwrap_or(0.));
        }else if qualification["initialJointBankQualified"]==true{
            confidence=confidence.min(qualification["initialUnionAdjustedConservativeLift"].as_f64().unwrap_or(0.))
                .min(qualification["initialUnionStudy"]["conservativeLift90"].as_f64().unwrap_or(0.));
        }
        if confidence<=0.{continue;}
        // Exact full study provenance remains in the retained model (the
        // caller checks its digest). Do not duplicate its possibly very
        // large contributor/coverage roster on every hit in one image.
        let qualification_digest=qualification_receipt(qualification,b,c)?;
        let local_qualification=Value::Object(qualification.as_object().ok_or("E_TYPE: semantic qualification object")?
            .iter().filter(|(k,_)|!matches!(k.as_str(),"studyPositiveGroupsCovered"|"jointPriorIds"))
            .map(|(k,v)|(k.clone(),v.clone())).collect());
        let scratch=crate::native_program::value_bytes(&local_qualification,b.max_bytes,0)?
            .checked_add((rows.d as u64).checked_mul(8).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: semantic query direction workspace")?)
            .ok_or("E_LIMIT: semantic query scratch")?;
        // Optional reuse is relinquished before genuinely required scratch
        // if needed. No speculative numerical dispatch and retry, so work
        // is charged once. Retain each actual hit directly instead of an
        // unmetered intermediate Vec of all the model's hit documents.
        custody.reserve_result(scratch,b)?;
        let evaluated_model=(||->Result<()>{
            let center=decode(&model["direction"],rows.d,b,c)?;
            let Some(whole)=rows.whole.as_ref()else{return Ok(())};
            let global=similarity(&center,whole,b,c)?;
            let mut retain=|hit:Value,b:&mut Budget|->Result<()>{
                custody.reserve_result(crate::operative::canonical(&hit)?.len()as u64+256,b)?;
                observations.push(hit);Ok(())
            };
            if scope==AssociationScope::Image{
                let margin=global-cutoff;
                if margin>0.{
                    let extent=source["projection"]["sourceExtent"].as_array().filter(|e|e.len()==2);
                    if let Some((height,width))=extent.and_then(|e|e[0].as_u64().zip(e[1].as_u64())).filter(|(h,w)|*h>0&&*w>0){
                        retain(json!({"id":id,"concept":model["concept"],"region":-1,"sourceBounds":[0,0,width,height],
                            "similarity":global,"margin":margin,"confidence":confidence,"confidenceKind":scope.confidence_kind(),
                            "qualification":local_qualification,"qualificationDigest":qualification_digest,"scope":scope.wire(),
                            "canonicalWrite":false,"semanticLabelEstablished":false}),b)?;
                    }
                }
                return Ok(())
            }
            for (region,row)in &rows.local{
                let s=similarity(&center,row,b,c)?;
                let margin=s-cutoff.max(global);
                if s<cutoff||margin<=1e-9{continue;}
                let bounds=bounds_by_region.get(&(*region as u64)).copied().flatten();
                let mut hit=json!({"id":id,"concept":model["concept"],"region":region,"sourceBounds":bounds,
                    "similarity":s,"margin":margin,"confidence":confidence,"confidenceKind":qualification["confidenceKind"],
                    "qualification":local_qualification,"qualificationDigest":qualification_digest,
                    "scope":"local-candidate","canonicalWrite":false,"semanticLabelEstablished":false});
                scope.attach_family(&mut hit);retain(hit,b)?;
            }
            Ok(())
        })();
        b.release(scratch);evaluated_model?;
    }Ok(())})();
    custody.release(b);evaluated?;
    // A caller reconciling multiple bounded native model pages may submit
    // its already validated compact local roster for geometry ONLY. Such
    // rows are not returned as observations, cannot establish qualification,
    // and never enter semantic fitting. This avoids laundering an arbitrary
    // application-supplied hit into the signed native evidence pipeline.
    let compact=if let Some(roster)=merged_geometry{
        let roster=roster.as_array().ok_or("E_SHAPE: geometry-only observation roster")?;
        for row in roster{
            b.charge(1,c)?;
            if row.as_object().is_none_or(|m|m.len()!=3||m.keys().any(|k|!matches!(k.as_str(),"concept"|"region"|"confidence")))||
                row["concept"].as_str().is_none_or(|v|v.trim().is_empty()||v.chars().any(char::is_control)){
                return Err("E_SCOPE: compact geometry-only observation".into())
            }
        }
        Some(roster.as_slice())
    }else{None};
    let want_geometry=q["returnGeometry"].as_bool().unwrap_or(true)||compact.is_some();
    let geometry=if want_geometry{b.with_live_scope(|b|{
        let Some(graph)=spatial::Graph::read(&source["projection"],&bag.rows,b,c)?else{return Ok(None)};
        let proposals=graph.proposals(b,c)?;
        let local=if compact.is_none(){observations.iter().filter(|r|r["scope"]=="local-candidate").map(|r|
            json!({"concept":r["concept"],"region":r["region"],"confidence":r["confidence"]})).collect::<Vec<_>>()}else{Vec::new()};
        b.reserve((local.len()as u64).checked_mul(192).ok_or("E_LIMIT: compact geometry roster")?)?;
        let (instances,relations)=graph.instances(compact.unwrap_or(&local),&proposals,b,c)?;
        Ok(Some((proposals,instances,relations)))
    })?}else{None};
    let mut result=json!({"schema":"asterion.e08-weak-semantic-observe/1","observations":observations,
        "canonicalWrite":false,"semanticLabelEstablished":false,"absenceIsUnknown":true});
    if let Some((proposals,instances,relations))=geometry{
        for value in [&proposals,&instances,&relations]{b.reserve(crate::operative::canonical(value)?.len()as u64)?;}
        result["subjectProposals"]=proposals;result["localInstances"]=instances;result["observedRelations"]=relations;
        result["localGeometryComplete"]=json!(true);
        result["geometrySource"]=json!(if compact.is_some(){"caller-reconciled-local-candidates-geometry-only"}else{"native-inference-local-candidates"});
        result["geometryConveysSemanticAuthority"]=json!(false);
    }else{result["localGeometryComplete"]=json!(false);}
    Ok(result)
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
    fn semantic_original(i:u64,partition:&str,v:Value,topics:&[&str],artist:&str)->Value{
        let id=format!("{:x}",Sha256::digest(format!("original-semantic:{i}").as_bytes()));
        let group=(0u64..).map(|k|format!("{:x}",Sha256::digest(format!("semantic-group:{i}:{k}").as_bytes())))
            .find(|g|partition=="query"||held(g)==(partition=="held")).unwrap();
        let fingerprint=(0u64..).map(|k|format!("{:x}",Sha256::digest(format!("semantic-artist:{artist}:{k}").as_bytes())))
            .find(|g|partition=="query"||semantic_held(g)==(partition=="held")).unwrap();
        let projection=format!("{:x}",Sha256::digest(crate::operative::canonical(&v).unwrap()));
        json!({"source":id,"group":group,"raster":id,"location":id,"projectionDigest":projection,
            "partition":partition,"projection":v,"topics":topics,"artistGroup":fingerprint})
    }
    #[test]fn publication_mirror_custody_groups_pages_without_merging_pixels_or_labels()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32_000_000,20_000_000);
        let group=|name:&str,held:bool|(0u64..).map(|i|format!("{:x}",Sha256::digest(format!("publication:{name}:{i}").as_bytes()))).find(|v|semantic_held(v)==held).unwrap();
        let a=group("a",false);let z=group("b",false);let h=group("held",true);
        let make=|i:u64,partition:&str,v:Value,topics:&[&str],mut pubs:Vec<String>|{
            let mut row=semantic_original(i,partition,v,topics,"unused");row.as_object_mut().unwrap().remove("artistGroup");
            pubs.sort();row["group"]=json!(pubs[0]);row["publicationGroups"]=json!(pubs);
            row["duplicateGroup"]=row["source"].clone();row
        };
        let left=make(901,"study",rows(vec![1.,0.,0.,0.,1.,0.],&mut b,&c)?,&["one"],vec![a.clone()]);
        let middle=make(902,"study",rows(vec![0.,0.,1.,0.,1.,0.],&mut b,&c)?,&["other"],vec![z.clone(),a.clone()]);
        let right=make(903,"held",rows(vec![0.,1.,0.,-1.,0.,0.],&mut b,&c)?,&["other"],vec![z.clone(),h.clone()]);
        let clean=semantic_bags(&json!({"concept":"one","sources":[left,middle]}),&mut b,&c)?;
        assert_eq!(clean.len(),2);assert_eq!(clean[0].group(),clean[1].group());
        assert!(clean[0].positive("one"));assert!(!clean[1].positive("one"));
        assert_ne!(clean[0].rows.local[0].1,clean[1].rows.local[0].1);
        let rates=group_scores(clean.iter(),&[1.,0.,0.],"one",AssociationScope::Local,&mut b,&c)?;
        assert_eq!(rates.len(),1);assert!(rates[0].1);
        let mixed=semantic_bags(&json!({"concept":"one","sources":[left,middle,right]}),&mut b,&c)?;
        assert_eq!(mixed.len(),3);assert!(mixed.iter().all(|bag|bag.quarantined));
        assert!(mixed.iter().all(|bag|bag.group()==mixed[0].group()));
        assert_eq!(mixed.iter().filter(|bag|bag.positive("one")).count(),1);
        assert!(query_disjoint(&left,&middle));
        let mut malformed=right.clone();malformed["publicationGroups"].as_array_mut().unwrap().reverse();
        assert!(semantic_pin(&malformed,"held").is_err());
        let result=semantic_fit(&json!({"concept":"one","sources":[left,middle,right]}),&mut b,&c)?;
        assert_eq!(result["quarantinedFamilies"].as_array().unwrap().len(),1);
        assert_eq!(result["quarantinedFamilies"][0].as_array().unwrap().len(),3);
        Ok(())
    }
    #[test]fn ordinary_density_study_is_archival_and_uses_only_study_parameters()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,300_000_000);
        let mut sources=Vec::new();
        for (partition,offset) in [("study",0u64),("held",1000u64)]{for i in 0..96u64{
            let positive=i%2==0;let variation=(i+1)as f64*0.006+if offset==0{0.0}else{0.003};let extra=0.03+((i*7)%17)as f64*0.005+if offset==0{0.0}else{0.002};
            let v=if positive{vec![1.,variation,extra,0.4,0.1+variation,0.,1.,0.2+variation,0.1]}
                else{vec![variation,extra,1.,0.1+variation,0.2,0.4,0.1,variation,1.]};
            sources.push(semantic_original(offset+i,partition,rows(v,&mut b,&c)?,if positive{&["one"]}else{&["other"]},&format!("density-{}",offset+i)));
        }}
        let q=json!({"concept":"one","sources":sources,"allowImageScope":true,"allowDiscriminativeFit":true,"allowDensityStudy":true});
        let result=semantic_fit(&q,&mut b,&c)?;let study=&result["densityStudy"];
        assert_eq!(study["candidateOnly"],true);assert_eq!(study["admitted"],false);assert_eq!(study["heldUsedByFit"],false);
        assert_eq!(study["canonicalWrite"],false);assert_eq!(study["localizedRegionGroundTruth"],false);
        assert!(study["held"]["positiveMatches"].as_u64().unwrap()>0);
        assert_eq!(study["held"]["unlabeledMatches"],0);
        assert!(result["models"].as_array().unwrap().iter().all(|m|m["schema"]==SEMANTIC_MODEL));
        let mut changed=q.clone();for row in changed["sources"].as_array_mut().unwrap().iter_mut().filter(|v|v["partition"]=="held"){
            // Contradict the independent held labels; candidate parameters
            // and study cutoff cannot change even though held rates do.
            row["topics"]=if row["topics"][0]=="one"{json!(["other"])}else{json!(["one"])};
        }
        let mut again=Budget::new(192_000_000,300_000_000);
        let alternate=semantic_fit(&changed,&mut again,&c)?;
        for key in ["recordedPositiveMixture","targetUnlabelledMixture","studyOnlyCutoff","studyOnlyPositiveSupportFloor"]{assert_eq!(study[key],alternate["densityStudy"][key]);}
        Ok(())
    }
    /// Exactly the same isolated feature vocabulary and feature-frequency
    /// distribution occurs under both weak labels. Only the arrangement of
    /// the actual source apertures distinguishes the classes. The held
    /// artists and source IDs never enter study, and query metadata is not
    /// allowed to resolve the ambiguity. This is a numerical contextual
    /// discrimination regression, not an illustration competence claim.
    #[test]fn ordinary_semantic_learns_contextual_discrimination_from_arrangement()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,300_000_000);
        fn arrangement(positive:bool,ordinal:usize,reverse:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
            let a=[1.,0.,0.,0.];let z=[0.,1.,0.,0.];let x=[0.,0.,1.,0.];
            let d=[0.,0.,0.,1.];let v=[-1.,0.,0.,0.];let w=[0.,-1.,0.02*((ordinal/2)+1)as f64,0.];
            let mut cells=if positive{vec![x,z,a,z,x,d,v,w]}else{vec![x,z,a,x,z,d,v,w]};
            if reverse{cells.reverse();}
            let mut p=project(&json!({"features":{"shape":[1,cells.len(),4],"values":cells.into_iter().flatten().collect::<Vec<_>>()}}),b,c)?;
            p["sourceExtent"]=json!([1,8]);
            for i in 0..8{p["regions"][i]["sourceBounds"]=json!([i,0,1,1]);}
            Ok(p)
        }
        let mut sources=Vec::new();
        for phase in ["study","held"]{for i in 0..16{
            for positive in [true,false]{
                let ord=sources.len();let p=arrangement(positive,ord,i%2==1,&mut b,&c)?;
                let tags=if positive{vec!["shape-in-context","shared-subparts"]}else{vec!["shared-subparts"]};
                sources.push(semantic_original(ord as u64,phase,p,&tags,&format!("{phase}-{i}")));
            }
        }}
        let mut fit=Budget::new(192_000_000,300_000_000);
        let isolated=semantic_fit(&json!({"concept":"shape-in-context","sources":sources}),&mut fit,&c)?;
        assert!(isolated["models"].as_array().unwrap().iter().all(|m|m["qualification"]["admitted"]!=true),"same isolated palette accidentally qualified");
        let mut fit=Budget::new(192_000_000,300_000_000);
        let learned=semantic_fit(&json!({"concept":"shape-in-context","sources":sources,"allowContextScope":true}),&mut fit,&c)?;
        let models=learned["models"].as_array().unwrap().iter().filter(|m|m["qualification"]["admitted"]==true)
            .enumerate().map(|(i,m)|json!({"id":format!("{:064x}",i),"model":m})).collect::<Vec<_>>();
        assert!(!models.is_empty(),"contextual representation could not separate arrangement: {learned}");
        assert!(models.iter().all(|m|m["model"]["featureFamily"]=="adjacent-two-hop-apertures/1"));
        let query=semantic_original(90,"query",arrangement(true,90,true,&mut b,&c)?,&[],"unknown-style");
        let control=semantic_original(91,"query",arrangement(false,91,false,&mut b,&c)?,&["shape-in-context"],"unknown-style");
        let mut observe=Budget::new(64_000_000,30_000_000);
        let actual=semantic_observe(&json!({"source":query,"models":models}),&mut observe,&c)?;
        assert!(!actual["observations"].as_array().unwrap().is_empty());
        let mut observe=Budget::new(64_000_000,30_000_000);
        let wrong=semantic_observe(&json!({"source":control,"models":models}),&mut observe,&c)?;
        assert!(wrong["observations"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn ordinary_semantic_late_duplicate_bridge_merges_votes_and_retains_all_custody()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(4_000_000,20_000_000);
        let mut a=semantic_original(700,"study",rows(vec![1.,0.1,0.,0.,1.,0.],&mut b,&c)?,&["one"],"a");
        let mut z=semantic_original(702,"study",rows(vec![1.,0.2,0.,0.,1.,0.],&mut b,&c)?,&["two"],"z");
        let mut bridge=semantic_original(701,"study",rows(vec![1.,0.3,0.,0.,1.,0.],&mut b,&c)?,&["three"],"bridge");
        a["perceptualHash"]=json!("0".repeat(32));z["perceptualHash"]=json!(format!("f{}f","0".repeat(30)));bridge["perceptualHash"]=json!(format!("f{}","0".repeat(31)));
        let actual=semantic_bags(&json!({"concept":"two","sources":[a,z,bridge]}),&mut b,&c)?;
        assert_eq!(actual.len(),1);assert_eq!(actual[0].custody().count(),3);
        assert_eq!(actual[0].pin["source"],z["source"]);
        assert_eq!(actual[0].topics,BTreeSet::from(["two".to_owned()]));
        assert!(actual[0].artist.is_none());
        // Reorder the same physical family; the actual positive bytes,
        // not encounter order, choose the source representation.
        let reordered=semantic_bags(&json!({"concept":"two","sources":[bridge,a,z]}),&mut b,&c)?;
        assert_eq!(reordered[0].pin["source"],z["source"]);
        assert_eq!(reordered[0].topics,actual[0].topics);
        assert_eq!(reordered[0].custody().count(),3);
        // Identical exact source bytes may preserve distinct publisher
        // topics, unlike near-cropped variants with different source hashes.
        let mut exact=z.clone();exact["topics"]=json!(["four"]);
        let exact=semantic_bags(&json!({"concept":"two","sources":[z,exact]}),&mut b,&c)?;
        assert_eq!(exact[0].topics,BTreeSet::from(["two".to_owned(),"four".to_owned()]));
        assert_eq!(exact[0].custody().count(),2);
        let mut held=semantic_original(703,"held",rows(vec![1.,0.4,0.,0.,1.,0.],&mut b,&c)?,&["two"],"held");
        held["perceptualHash"]=json!(format!("f{}f","0".repeat(30)));
        let other=semantic_original(704,"study",rows(vec![0.,0.,1.,0.,1.,0.],&mut b,&c)?,&["one"],"other");
        let prior=json!([{"id":"f".repeat(64),"model":{"schema":SEMANTIC_MODEL,"concept":"one","qualification":{"admitted":true},
            "canonicalWrite":false,"semanticLabelEstablished":false,"studySources":[semantic_pin(&a,"study")?],"heldSources":[semantic_pin(&held,"held")?]}}]);
        let conflicted=semantic_bags(&json!({"sources":[a,held,bridge,other]}),&mut b,&c)?;
        assert_eq!(conflicted.len(),2);
        assert!(conflicted[0].quarantined&&conflicted[0].custody().count()==3);
        assert!(!conflicted[1].quarantined);
        let fit=semantic_fit_bags("one",conflicted,&prior,false,false,false,&mut b,&c)?;
        assert_eq!(fit["quarantinedCrossPartitionSources"].as_array().unwrap().len(),3);
        assert_eq!(fit["contaminatedPriorIds"],json!(["f".repeat(64)]));
        assert!(fit["jointPriorIds"].is_null());
        assert!(fit["models"].as_array().unwrap().is_empty());
        Ok(())
    }
    fn semantic_fixture(correlated:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
        let mut sources=Vec::new();
        for phase in ["study","held"]{
            for i in 0..8{
                let drift=(i*2+i32::from(phase=="held"))as f64/42.;
                let target=rows(vec![1.,drift,0.,0.,1.,0.,0.,0.,1.],b,c)?;
                let tags=if correlated{vec!["concept-local","tied"]}else if i%2==0{vec!["concept-local","different-known"]}else{vec!["concept-local"]};
                sources.push(semantic_original(sources.len()as u64,phase,target,&tags,phase));
                let background=rows(vec![0.,1.,drift,0.,0.,1.,-1.,0.,0.],b,c)?;
                sources.push(semantic_original(sources.len()as u64,phase,background,&["different-known"],phase));
            }
        }
        Ok(sources)
    }
    #[test]fn weak_semantic_learns_transferred_local_positive_unlabeled_structure()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32_000_000,20_000_000);
        let sources=semantic_fixture(false,&mut b,&c)?;
        let learned=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        let model=learned["models"][0].clone();
        assert_eq!(model["qualification"]["admitted"],true);
        assert_eq!(model["qualification"]["heldArtistGroupsIndependentlyWitnessed"],true);
        // Eight distinct works by one held artist do not count as eight
        // independent artist trials. Their ordinary source contrast still
        // remains available, but broad artist-level transfer isn't qualified.
        assert_eq!(model["qualification"]["heldArtistTransfer"]["knownPositiveProvenanceGroups"],1);
        assert_eq!(model["qualification"]["heldArtistTransfer"]["knownUnlabeledProvenanceGroups"],1);
        assert_eq!(model["qualification"]["heldArtistTransfer"]["macroTransferSupported"],false);
        assert_eq!(model["qualification"]["absenceIsUnknown"],true);
        assert_eq!(model["qualification"]["semanticAccuracyEstablished"],false);
        // Actual query-local observed region moves to another position.
        let query=semantic_original(90,"query",rows(vec![0.,0.,1.,1.,0.1,0.,0.,1.,0.],&mut b,&c)?,&[],"novel");
        let models=json!([{"id":"e".repeat(64),"model":model}]);
        let observed=semantic_observe(&json!({"source":query,"models":models}),&mut b,&c)?;
        assert_eq!(observed["observations"].as_array().unwrap().len(),1);
        assert_eq!(observed["observations"][0]["region"],1);
        assert_eq!(observed["observations"][0]["concept"],"concept-local");
        assert_eq!(observed["observations"][0]["semanticLabelEstablished"],false);
        let ambiguous=semantic_original(91,"query",rows(vec![0.,0.,1.,0.,1.,0.,-1.,0.,0.],&mut b,&c)?,&[],"novel");
        assert!(semantic_observe(&json!({"source":ambiguous,"models":models}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        // Study and held original custody cannot reappear as novel query.
        let mut duplicate=sources[0].clone();duplicate["partition"]=json!("query");
        assert!(semantic_observe(&json!({"source":duplicate,"models":models}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn weak_semantic_multimode_union_must_not_add_disjoint_false_matches()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(8_000_000,8_000_000);
        let make=|first:bool|(0..256).map(|i|{
            let positive=i<128;
            let hit=positive||if first{i<192}else{i>=192};
            (format!("group-{i}"),positive,if hit{1.}else{0.},BTreeSet::from([if positive{"target"}else{"control"}.to_owned()]))
        }).collect::<Vec<_>>();
        let a=make(true);let z=make(false);
        assert!(conservative_lift(rates(&a,0.5))>0.);assert!(conservative_lift(rates(&z,0.5))>0.);
        let mut union=std::collections::BTreeMap::new();accumulate_union(&mut union,&a,0.5,&mut b,&c)?;accumulate_union(&mut union,&z,0.5,&mut b,&c)?;
        let counts=rates(&union.into_values().collect::<Vec<_>>(),0.5);
        assert_eq!(counts,(128,128,128,128));assert!(conservative_lift(counts)<=0.);
        Ok(())
    }
    #[test]fn weak_semantic_hard_local_contrast_removes_shared_feature_without_inventing_negative_labels()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32_000_000,20_000_000);
        // Target and another recorded topic share the first visual channel;
        // the second distinguishes their local appearances. A strong
        // unlabeled control legitimately competes in the visual feature
        // space but never acquires an explicit target-negative label.
        let target=rows(vec![1.,0.35,0.,0.,0.,1.],&mut b,&c)?;
        let control=rows(vec![1.,-0.35,0.,0.,0.,1.],&mut b,&c)?;
        let sources=vec![semantic_original(0,"study",target,&["target"],"study"),
                         semantic_original(1,"study",control,&["other"],"study")];
        let bags=semantic_bags(&json!({"sources":sources}),&mut b,&c)?;
        let study=bags.iter().collect::<Vec<_>>();
        let center=bags[0].rows.local[0].1.clone();
        let separation=|v:&[f64],b:&mut Budget|->Result<f64>{Ok(similarity(v,&bags[0].rows.local[0].1,b,&c)?-
            similarity(v,&bags[1].rows.local[0].1,b,&c)?)};
        let before=separation(&center,&mut b)?;
        let candidates=hard_contrast_directions(&study,&center,"target",AssociationScope::Local,0.2,&mut b,&c)?;
        assert!(!candidates.is_empty());
        assert!(candidates.iter().any(|d|separation(d,&mut b).unwrap()>before));
        assert!(!bags[1].positive("target"));
        assert_eq!(bags[1].topics,BTreeSet::from(["other".to_owned()]));
        Ok(())
    }
    #[test]fn disputed_artist_partition_reserves_every_possible_artist_and_retains_custody()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let study=semantic_original(90,"study",rows(vec![1.,0.,0.,0.,1.,0.],&mut b,&c)?,&["x"],"study");
        let mut disputed=semantic_original(91,"held",rows(vec![1.,0.,0.1,0.,0.,1.],&mut b,&c)?,&["x"],"held");
        let mut groups=vec![study["artistGroup"].as_str().unwrap(),disputed["artistGroup"].as_str().unwrap()].into_iter().map(str::to_owned).collect::<Vec<_>>();groups.sort();
        disputed.as_object_mut().unwrap().remove("artistGroup");disputed["unresolvedArtistGroups"]=json!(groups);
        let retained=semantic_pin(&disputed,"held")?;
        assert_eq!(retained["unresolvedArtistGroups"],disputed["unresolvedArtistGroups"]);
        assert!(artist_overlap(&study,&retained));assert!(retained["artistGroup"].is_null());
        disputed["partition"]=json!("study");assert!(semantic_pin(&disputed,"study").is_err());
        disputed["partition"]=json!("held");disputed["unresolvedArtistGroups"].as_array_mut().unwrap().reverse();
        assert!(semantic_pin(&disputed,"held").is_err());
        Ok(())
    }
    #[test]fn regional_contrast_removes_shared_nuisance_without_amplifying_repeat_noise()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let p=rows(vec![5.,1.,0.,5.,0.,1.,5.,0.,0.],&mut b,&c)?;
        let basic=Rows::read(&p,&mut b,&c)?;
        let contrast=regional_contrast_rows(&basic,&mut b,&c)?;
        assert_eq!(contrast.d,6);assert_eq!(contrast.local.iter().map(|row|row.0).collect::<Vec<_>>(),vec![0,1,2]);
        // Secondary block favors local morphology over the scene-common
        // first channel, while base channels remain present.
        for (i,(_,v)) in contrast.local.iter().take(2).enumerate(){
            assert!(v[0]>0.);assert!(v[4+i].abs()>v[3].abs());
            assert!((v.iter().map(|x|x*x).sum::<f64>()-1.).abs()<1e-10);
        }
        let repeats=Rows::read(&rows(vec![1.,0.,0.,1.,0.,0.],&mut b,&c)?,&mut b,&c)?;
        let unchanged=regional_contrast_rows(&repeats,&mut b,&c)?;
        assert!(unchanged.local.iter().all(|(_,v)|v[0]>0.99&&v[3..].iter().all(|x|x.abs()<1e-12)));
        Ok(())
    }
    #[test]fn learned_relative_bank_retains_distinctions_when_isolated_feature_marginals_match()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,300_000_000);
        // Both study polarities contain the same individual signed local
        // appearances. Their within-bag variation differs; a stable shared
        // nuisance must not make the repeated region its own evidence.
        fn sample(positive:bool,k:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
            let sign=if k%2==0{1.}else{-1.};let other=if positive{-sign}else{sign};
            let drift=(k/2)as f64*0.003;
            let mut p=project(&json!({"features":{"shape":[1,2,4],"values":[3.,sign,drift,0.07,3.,other,drift,0.07]}}),b,c)?;
            p["sourceExtent"]=json!([1,2]);for i in 0..2{p["regions"][i]["sourceBounds"]=json!([i,0,1,1]);}Ok(p)
        }
        let mut sources=Vec::new();
        for (partition,start) in [("study",0usize),("held",128usize)]{
            for k in start..start+128{for (positive,label) in [(true,"local-variation"),(false,"shared-appearance")]{
                let p=sample(positive,k,&mut b,&c)?;
                sources.push(semantic_original(sources.len()as u64,partition,p,&[label],&format!("{partition}-{k}")));
            }}
        }
        let mut fit=Budget::new(192_000_000,300_000_000);
        let ordinary=semantic_fit(&json!({"concept":"local-variation","sources":sources,"allowDiscriminativeFit":true,"allowRegionalContrast":false}),&mut fit,&c)?;
        let mut fit=Budget::new(192_000_000,300_000_000);
        let fitted=semantic_fit(&json!({"concept":"local-variation","sources":sources,"allowDiscriminativeFit":true}),&mut fit,&c)?;
        let relative=fitted["models"].as_array().unwrap().iter().find(|v|v["featureFamily"]=="leave-one-aperture-out-contrast/1").ok_or("relative challenger missing")?;
        let qualification=&relative["qualification"];
        assert!(qualification["held"]["conservativeLift90"].as_f64().unwrap()>0.);
        assert_eq!(qualification["heldUsedByFit"],false);
        assert_eq!(ordinary["models"].as_array().unwrap().iter().filter(|m|m["qualification"]["admitted"]==true).count(),1);
        // Existing angular mode already has complete held coverage; no
        // redundant challenger can inflate confidence or claim new recall.
        assert_eq!(qualification["admitted"],false);
        let relative=fitted["models"].as_array().unwrap().iter().filter(|m|m["qualification"]["admitted"]==true)
            .enumerate().map(|(i,m)|json!({"id":format!("{:064x}",i),"model":m})).collect::<Vec<_>>();
        assert_eq!(relative.len(),1);
        let query=semantic_original(900,"query",sample(true,284,&mut b,&c)?,&[],"query");
        let clean=semantic_observe(&json!({"source":query,"models":relative}),&mut b,&c)?;
        assert!(!clean["observations"].as_array().unwrap().is_empty());
        assert!(clean["observations"].as_array().unwrap().iter().all(|r|r["semanticLabelEstablished"]==false&&r["canonicalWrite"]==false));
        let negative=semantic_original(901,"query",sample(false,284,&mut b,&c)?,&["local-variation"],"query");
        assert!(semantic_observe(&json!({"source":negative,"models":relative}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        let mut mislabel=query.clone();mislabel["topics"]=json!(["shared-appearance"]);
        assert_eq!(clean,semantic_observe(&json!({"source":mislabel,"models":relative}),&mut b,&c)?);
        Ok(())
    }
    #[test]fn weak_semantic_discriminative_interactions_transfer_unseen_channel_cooccurrence()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,300_000_000);
        // Both independently recorded concepts have identical single
        // channel marginal support. Only the conjunction of two observed
        // channels distinguishes their signed local structure. Different
        // source cohorts contribute different nuisance appearances.
        fn sample(positive:bool,ordinal:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
            let sign=if ordinal%2==0{1.}else{-1.};
            let other=if positive{sign}else{-sign};
            let drift=(ordinal%16)as f64*0.02;
            let drift2=(ordinal/16)as f64*0.018;
            let cells=vec![sign,other,drift,drift2,0.,0.,0.3-drift*0.12,1.,0.04+drift2,-0.01+drift,0.3,1.];
            let mut p=project(&json!({"features":{"shape":[1,3,4],"values":cells}}),b,c)?;
            p["sourceExtent"]=json!([1,3]);for i in 0..3{p["regions"][i]["sourceBounds"]=json!([i,0,1,1]);}
            Ok(p)
        }
        let mut sources=Vec::new();
        for (partition,start) in [("study",0usize),("held",64usize)]{
            for k in start..start+64{for (positive,label) in [(true,"concurrent-sign"),(false,"contrasting-sign")]{
                let projection=sample(positive,k,&mut b,&c)?;
                sources.push(semantic_original(sources.len()as u64,partition,projection,&[label],partition));
            }}
        }
        let q=json!({"concept":"concurrent-sign","sources":sources,"allowDiscriminativeFit":true});
        let bags=semantic_bags(&q,&mut b,&c)?;
        let study=bags.iter().filter(|v|!v.held()).collect::<Vec<_>>();
        let held=bags.iter().filter(|v|v.held()).collect::<Vec<_>>();
        let scope=AssociationScope::Interaction;
        let fit=b.with_live_scope(|b|discriminative_direction(&study,"concurrent-sign",scope,None,b,&c))?.unwrap();
        let encoded=encode(&fit).unwrap();let center=decode(&json!(encoded),fit.len(),&mut b,&c)?;
        let s=group_scores(study.iter().copied(),&center,"concurrent-sign",scope,&mut b,&c)?;
        let (cutoff,_,_)=fit_cutoff(&s,&mut b,&c)?.unwrap();
        let z=group_scores(held.iter().copied(),&center,"concurrent-sign",scope,&mut b,&c)?;
        let r=rates(&z,cutoff);assert!(r.1>=r.0*3/4&&r.3<=r.2/4,"held interaction transfer {r:?}");
        let mut fit_budget=Budget::new(192_000_000,300_000_000);
        let fitted=semantic_fit(&q,&mut fit_budget,&c)?;
        let alternate=fitted["models"].as_array().unwrap().iter().find(|r|r["qualification"]["studyDiscriminativeRegionalFit"]==true).unwrap();
        assert_eq!(alternate["qualification"]["heldUsedByFit"],false);
        assert_eq!(alternate["semanticLabelEstablished"],false);
        assert_eq!(alternate["canonicalWrite"],false);
        let models=fitted["models"].as_array().unwrap().iter().filter(|m|m["qualification"]["admitted"]==true)
            .enumerate().map(|(i,m)|json!({"id":format!("{:x}",Sha256::digest(format!("interaction-mode:{i}").as_bytes())),"model":m})).collect::<Vec<_>>();
        assert!(!models.is_empty());
        let query=semantic_original(900,"query",sample(true,173,&mut b,&c)?,&[],"query");
        let clean=semantic_observe(&json!({"source":query,"models":models}),&mut b,&c)?;
        assert!(clean["observations"].as_array().unwrap().iter().any(|r|r["region"]==0));
        let mut misleading=query.clone();misleading["topics"]=json!(["contrasting-sign"]);
        assert_eq!(clean,semantic_observe(&json!({"source":misleading,"models":models}),&mut b,&c)?);
        let mut prior=q["sources"][0].clone();prior["partition"]=json!("query");
        assert!(semantic_observe(&json!({"source":prior,"models":models}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn weak_semantic_query_pin_cache_preserves_exact_custody_and_optional_memory_fallback()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32_000_000,20_000_000);
        let sources=semantic_fixture(false,&mut b,&c)?;
        let learned=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        let model=learned["models"][0].clone();assert_eq!(model["qualification"]["admitted"],true);
        let pins=model["studySources"].as_array().unwrap();
        assert_eq!(pins[0]["artistGroup"],pins[1]["artistGroup"]); // actual cache-hit cohort
        let mut malformed=pins[1].clone();malformed["location"]=json!("bad-digest");
        let mut bad_fingerprint=pins[1].clone();bad_fingerprint["perceptualHash"]=json!("G");
        let mut bad_publisher=pins[1].clone();bad_publisher["publisherGroup"]=json!(7);
        let mut wrong_partition=pins[1].clone();wrong_partition["partition"]=json!("held");
        let mut wrong_cohort=pins[1].clone();wrong_cohort["artistGroup"]=model["heldSources"][0]["artistGroup"].clone();
        for maximum in [8_000_000,1]{
            // Insufficient memory disables optional caching, never custody
            // checks; repeat the identical validation against both budgets.
            let mut validation_budget=Budget::new(maximum,1_000_000);
            let mut checks=QueryPinChecks::new(&validation_budget);
            checks.validate(&pins[0],"study",&mut validation_budget,&c)?;
            checks.validate(&pins[1],"study",&mut validation_budget,&c)?;
            assert!(checks.validate(&malformed,"study",&mut validation_budget,&c).is_err());
            assert!(checks.validate(&bad_fingerprint,"study",&mut validation_budget,&c).is_err());
            assert!(checks.validate(&bad_publisher,"study",&mut validation_budget,&c).is_err());
            assert!(checks.validate(&wrong_partition,"study",&mut validation_budget,&c).is_err());
            assert!(checks.validate(&wrong_cohort,"study",&mut validation_budget,&c).is_err());
            if maximum>1{assert_eq!(checks.partitions.len(),2)}else{assert_eq!(checks.reserved,0);}
            checks.release(&mut validation_budget);assert_eq!(validation_budget.live_bytes,0);
        }
        // A real result receives the complete ambient grant when the only
        // previous resident allocation is this optional reuse cache.
        let mut result_budget=Budget::new(65_536,1_000_000);let mut checks=QueryPinChecks::new(&result_budget);
        checks.validate(&pins[0],"study",&mut result_budget,&c)?;assert!(checks.reserved>0);
        checks.reserve_result(65_536,&mut result_budget)?;assert_eq!(checks.reserved,0);assert_eq!(result_budget.live_bytes,65_536);
        checks.release(&mut result_budget);result_budget.release(65_536);assert_eq!(result_budget.live_bytes,0);
        let query=semantic_original(90,"query",rows(vec![0.,0.,1.,1.,0.1,0.,0.,1.,0.],&mut b,&c)?,&[],"novel");
        let good=json!({"id":"e".repeat(64),"model":model});
        let result=semantic_observe(&json!({"source":query,"models":[good.clone()]}),&mut b,&c)?;
        assert_eq!(result["observations"][0]["region"],1);
        let mut broken=good.clone();broken["model"]["studySources"][1]=malformed;
        assert!(semantic_observe(&json!({"source":query,"models":[broken]}),&mut b,&c).is_err());
        // Borrowed comparison must retain exact and near-family exclusions.
        let mut exact=query.clone();exact["source"]=pins[0]["source"].clone();
        assert!(semantic_observe(&json!({"source":exact,"models":[good.clone()]}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        let mut near=good;near["model"]["studySources"][0]["perceptualHash"]=json!("0123456789abcdef");
        let mut query_near=query;query_near["perceptualHash"]=json!("0123456789abcdee");
        assert!(semantic_observe(&json!({"source":query_near,"models":[near]}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn weak_semantic_new_originals_of_familiar_artist_are_not_excluded()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32_000_000,20_000_000);
        let mut sources=semantic_fixture(false,&mut b,&c)?;
        // Independent source family keys remain fixed even if the same
        // publisher account groups several distinct original works.
        for (i,s) in sources.iter_mut().enumerate(){s["duplicateGroup"]=json!(format!("{:x}",Sha256::digest(format!("fixture-family:{i}").as_bytes())));}
        let learned=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        let model=learned["models"][0].clone();assert_eq!(model["qualification"]["admitted"],true);
        let models=json!([{"id":"e".repeat(64),"model":model}]);
        let mut query=semantic_original(90,"query",rows(vec![0.,0.,1.,1.,0.1,0.,0.,1.,0.],&mut b,&c)?,&[],"novel");
        query["artistGroup"]=sources[0]["artistGroup"].clone();query["group"]=sources[0]["group"].clone();
        query["duplicateGroup"]=json!("f".repeat(64));
        let actual=semantic_observe(&json!({"source":query,"models":models}),&mut b,&c)?;
        assert_eq!(actual["observations"][0]["region"],1);
        // Same family/new exact source is still not transfer evidence.
        query["duplicateGroup"]=sources[0]["duplicateGroup"].clone();
        assert!(semantic_observe(&json!({"source":query,"models":models}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        // Legacy family protection is retained when the query's family is
        // not available as a separate duplicate key.
        query.as_object_mut().unwrap().remove("duplicateGroup");
        let mut legacy=model.clone();for pin in legacy["studySources"].as_array_mut().unwrap(){pin.as_object_mut().unwrap().remove("duplicateGroup");}
        assert!(semantic_observe(&json!({"source":query,"models":[{"id":"e".repeat(64),"model":legacy}]}),&mut b,&c)?["observations"].as_array().unwrap().is_empty());
        Ok(())
    }

    /// Raster fixture for the actual native aperture -> fit -> inference
    /// mechanism. No model parameters or owner images are available in a
    /// source build. Here the explicit field is the decoded RGB image itself
    /// (the simplest native feature basis), NOT the trained E08 pyramid.
    /// Original PNG content is generated then decoded before projection.
    fn visual_png(ordinal:usize,marks:&[[u32;4]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        use image::{ImageBuffer,Rgb,ImageFormat};
        let(w,h)=(32u32,24u32);
        let mut raster=ImageBuffer::from_pixel(w,h,Rgb([21u8+(ordinal%45)as u8,30+(ordinal%11)as u8,220]));
        // A shared non-target local structure and varied low-level colour
        // provide corresponding hard positive/unlabelled scene controls.
        for y in 0..4{for x in 0..8{raster.put_pixel(x,y,Rgb([20,225,25+(ordinal%15)as u8]));}}
        for &[x,y,ww,hh] in marks{for py in y..y+hh{for px in x..x+ww{
            raster.put_pixel(px,py,Rgb([230+(ordinal%20)as u8,25+(ordinal%13)as u8,20]));
        }}}
        let mut encoded=std::io::Cursor::new(Vec::new());image::DynamicImage::ImageRgb8(raster).write_to(&mut encoded,ImageFormat::Png)?;
        let original=encoded.into_inner();
        let rgb=image::load_from_memory_with_format(&original,ImageFormat::Png)?.to_rgb8();
        let mut chw=vec![0.;(w*h*3)as usize];
        for (i,pixel) in rgb.pixels().enumerate(){for k in 0..3{chw[k*(w*h)as usize+i]=f32::from(pixel[k])/127.5-1.;}}
        let tensor=crate::owned_inference::Tensor::new(vec![1,3,h as usize,w as usize],chw)?;
        let projection=project_field(&tensor,[h as u64,w as u64],b,c)?;
        let actual=format!("{:x}",Sha256::digest(&original));
        let mut source=semantic_original(ordinal as u64,"query",projection,&[],"raster");
        source["source"]=json!(actual);source["raster"]=json!(format!("{:x}",Sha256::digest(rgb.as_raw())));
        Ok(source)
    }
    fn raster_partition(mut row:Value,partition:&str,artist:&str,topics:&[&str])->Value{
        let artist=(0u64..).map(|k|format!("{:x}",Sha256::digest(format!("raster-artist:{artist}:{k}").as_bytes())))
             .find(|x|partition=="query"||semantic_held(x)==(partition=="held")).unwrap();
        row["partition"]=json!(partition);row["artistGroup"]=json!(artist);row["topics"]=json!(topics);row
    }
    #[test]fn ordinary_semantic_pixels_localize_disjoint_marks_and_ignore_misleading_query_metadata()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,220_000_000);
        let mut sources=Vec::new();
        for phase in ["study","held"]{for i in 0..12usize{
            let ordinal=sources.len();let x=8+(i%3)*8;let y=4+(i%2)*8;
            let mut positive=visual_png(ordinal,&[[x as u32,y as u32,4,4]],&mut b,&c)?;
            positive=raster_partition(positive,phase,&format!("{phase}-{i}"),&["warm-mark","shared-context"]);
            let control=raster_partition(visual_png(ordinal+1,&[],&mut b,&c)?,phase,&format!("{phase}-{i}"),&["shared-context"]);
            sources.push(positive);sources.push(control);
        }}
        let mut fit_budget=Budget::new(128_000_000,220_000_000);
        let learned=semantic_fit(&json!({"concept":"warm-mark","sources":sources}),&mut fit_budget,&c)?;
        let models=learned["models"].as_array().unwrap().iter().filter(|m|m["qualification"]["admitted"]==true)
            .enumerate().map(|(i,m)|json!({"id":format!("{:064x}",i),"model":m})).collect::<Vec<_>>();
        assert!(!models.is_empty(),"pixel-derived target did not separate the corresponding raster controls: {learned}");
        let query=visual_png(91,&[[4,8,4,4],[20,12,4,4]],&mut b,&c)?;
        let mut query_budget=Budget::new(64_000_000,30_000_000);
        let actual=semantic_observe(&json!({"source":query,"models":models}),&mut query_budget,&c)?;
        let instances=actual["localInstances"].as_array().unwrap();
        assert_eq!(instances.len(),2,"not two disconnected pixel-local candidates: {actual}");
        assert!(instances.iter().any(|r|r["sourceBounds"]==json!([4,8,4,4])));
        assert!(instances.iter().any(|r|r["sourceBounds"]==json!([20,12,4,4])));
        assert!(instances.iter().all(|r|r["semanticLabelEstablished"]==false));
        let regions=actual["subjectProposals"].as_array().unwrap();
        assert!(regions.iter().any(|r|r["sourceBounds"]==json!([4,8,4,4])&&r["subjectEstablished"]==false));
        assert!(regions.iter().any(|r|r["sourceBounds"]==json!([20,12,4,4])&&r["subjectEstablished"]==false));
        let mut misleading=query.clone();misleading["topics"]=json!(["not-warm-mark","unrelated-person"]);
        let mut misleading_budget=Budget::new(64_000_000,30_000_000);
        let second=semantic_observe(&json!({"source":misleading,"models":models}),&mut misleading_budget,&c)?;
        assert_eq!(actual,second,"query metadata must not modify either local classification or geometry");
        let mut false_label=visual_png(92,&[],&mut b,&c)?;false_label["topics"]=json!(["warm-mark"]);
        let mut control_budget=Budget::new(64_000_000,30_000_000);
        let absent=semantic_observe(&json!({"source":false_label,"models":models}),&mut control_budget,&c)?;
        assert!(absent["observations"].as_array().unwrap().is_empty());
        assert_eq!(absent["absenceIsUnknown"],true);
        // No bank is needed for appearance-support discovery from pixels.
        let mut scratch=Budget::new(64_000_000,20_000_000);
        let independent=semantic_observe(&json!({"source":query,"models":[]}),&mut scratch,&c)?;
        assert_eq!(independent["subjectProposals"],actual["subjectProposals"]);
        assert!(independent["localInstances"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn ordinary_semantic_uniform_pixels_require_separate_held_whole_image_association()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,220_000_000);
        let mut sources=Vec::new();
        for phase in ["study","held"]{for i in 0..10usize{
            let ordinal=sources.len();
            // Every positive aperture is identical in each original. A
            // local-vs-whole comparison must NOT create a virtual region.
            let positive=raster_partition(visual_png(ordinal,&[[0,0,32,24]],&mut b,&c)?,phase,&format!("uniform-{phase}-{i}"),&["warm-field"]);
            let control=raster_partition(visual_png(ordinal+1,&[],&mut b,&c)?,phase,&format!("uniform-{phase}-{i}"),&["other-field"]);
            sources.push(positive);sources.push(control);
        }}
        let mut local_budget=Budget::new(128_000_000,220_000_000);
        let local_only=semantic_fit(&json!({"concept":"warm-field","sources":sources}),&mut local_budget,&c)?;
        assert!(local_only["models"].as_array().unwrap().iter().all(|m|m["qualification"]["admitted"]==false));
        let mut fit_budget=Budget::new(128_000_000,220_000_000);
        let learned=semantic_fit(&json!({"concept":"warm-field","sources":sources,"allowImageScope":true}),&mut fit_budget,&c)?;
        let models=learned["models"].as_array().unwrap().iter().filter(|m|m["qualification"]["admitted"]==true)
            .enumerate().map(|(i,m)|json!({"id":format!("{:064x}",i),"model":m})).collect::<Vec<_>>();
        assert!(!models.is_empty());assert!(models.iter().all(|m|m["model"]["observationScope"]=="image-candidate"));
        let mut query=visual_png(95,&[[0,0,32,24]],&mut b,&c)?;
        query["topics"]=json!(["misleading-other-field"]);
        let mut inference=Budget::new(64_000_000,30_000_000);
        let actual=semantic_observe(&json!({"source":query,"models":models}),&mut inference,&c)?;
        let found=actual["observations"].as_array().unwrap();
        assert_eq!(found.len(),1,"no separate whole-image association recognized: {actual}");
        assert_eq!(found[0]["scope"],"image-candidate");assert_eq!(found[0]["region"],-1);
        assert_eq!(found[0]["sourceBounds"],json!([0,0,32,24]));
        assert_eq!(found[0]["confidenceKind"],"conservative-recorded-positive-vs-unlabeled-whole-image-association");
        assert_eq!(found[0]["semanticLabelEstablished"],false);
        assert_eq!(found[0]["qualification"]["localizedRegionGroundTruth"],false);
        assert!(actual["localInstances"].as_array().unwrap().is_empty());
        let control=visual_png(94,&[],&mut b,&c)?;
        let mut held_control=Budget::new(64_000_000,30_000_000);
        let rejected=semantic_observe(&json!({"source":control,"models":models}),&mut held_control,&c)?;
        assert!(rejected["observations"].as_array().unwrap().is_empty());
        Ok(())
    }
    #[test]fn geometry_reconciliation_is_exact_provisional_and_never_promotes_caller_hits()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64_000_000,20_000_000);
        let query=visual_png(110,&[[4,8,4,4],[20,12,4,4]],&mut b,&c)?;
        let regions=query["projection"]["regions"].as_array().unwrap();
        let at=|bounds:Value|->Value{regions.iter().find(|row|row["sourceBounds"]==bounds).unwrap()["region"].clone()};
        let a=at(json!([4,8,4,4]));let z=at(json!([8,8,4,4]));
        let roster=json!([{"concept":"candidate-a","region":a,"confidence":0.6},
                           {"concept":"candidate-b","region":a,"confidence":0.5},
                           {"concept":"candidate-c","region":z,"confidence":0.7}]);
        let actual=semantic_observe(&json!({"source":query,"models":[],"geometryObservations":roster}),&mut b,&c)?;
        assert_eq!(actual["geometrySource"],"caller-reconciled-local-candidates-geometry-only");
        assert_eq!(actual["geometryConveysSemanticAuthority"],false);
        assert!(actual["observations"].as_array().unwrap().is_empty());
        assert_eq!(actual["localInstances"].as_array().unwrap().len(),3);
        let relations=actual["observedRelations"].as_array().unwrap();
        assert!(relations.iter().any(|r|r["kind"]=="overlap"));
        assert!(relations.iter().any(|r|r["kind"]=="adjacent"));
        assert!(relations.iter().all(|r|r["semanticRelationEstablished"]==false));
        let malformed=json!([{"concept":"candidate-a","region":9999999,"confidence":0.8}]);
        assert!(semantic_observe(&json!({"source":query,"models":[],"geometryObservations":malformed}),&mut b,&c).is_err());
        let model_and_geometry=json!({"source":query,"models":[{}],"geometryObservations":roster});
        assert!(semantic_observe(&model_and_geometry,&mut b,&c).is_err());
        let mut compact_budget=Budget::new(64_000_000,20_000_000);
        let pending=semantic_observe(&json!({"source":query,"models":[],"returnGeometry":false}),&mut compact_budget,&c)?;
        assert_eq!(pending["localGeometryComplete"],false);
        assert!(pending.get("subjectProposals").is_none());
        Ok(())
    }
    #[test]fn weak_semantic_paged_fit_is_joint_and_exact_after_reopen()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32_000_000,20_000_000);
        let sources=semantic_fixture(false,&mut b,&c)?;
        let ordinary=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        let manifest=sources.iter().enumerate().map(|(i,row)|json!({"index":i,"source":row["source"]})).collect::<Vec<_>>();
        let q=json!({"concept":"concept-local","sources":manifest});
        let mut budget=Budget::new(32_000_000,20_000_000);
        let mut opened=0;
        let paged=semantic_fit_paged(&q,&mut budget,&c,|descriptor,_|{
            let index=n(&descriptor["index"])?;let row=sources[index].clone();
            assert_eq!(row["source"],descriptor["source"]);opened+=1;
            let bytes=crate::operative::canonical(&row)?.len()as u64*4;
            Ok((row,bytes))
        })?;
        assert_eq!(opened,sources.len());assert_eq!(ordinary,paged);
        let mut interrupted=Budget::new(32_000_000,20_000_000);
        assert!(semantic_fit_paged(&q,&mut interrupted,&c,|descriptor,_|{
            let i=n(&descriptor["index"])?;if i==sources.len()/2{return Err("E_CANCELLED: page interrupted".into())}
            Ok((sources[i].clone(),4096))
        }).is_err());
        Ok(())
    }
    #[test]fn weak_semantic_joint_qualification_preserves_fixed_prior_and_excludes_reused_holdout()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,80_000_000);
        let sources=semantic_fixture(false,&mut b,&c)?;
        let learned=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        let old=learned["models"][0].clone();assert_eq!(old["qualification"]["admitted"],true);
        let prior=vec![json!({"id":"a".repeat(64),"model":old})];
        // A distinct study-selected candidate direction (no held-selected
        // threshold), and fresh disjoint groups testing both fixed forms.
        let next=vec![json!({"direction":"007f00","cutoff":0.8,"dimension":3})];
        let mut current=Vec::new();
        for phase in ["study","held"]{
            for i in 0..128{
                let dx=(i%16+1)as f64/127.;let dy=(i/16+1+if phase=="held"{8}else{0})as f64/127.;
                let pixels=if i%2==0{vec![1.,0.,0.,-dx,-dy,1.,0.,0.,1.]}
                    else{vec![0.,1.,0.,-dx,-dy,1.,0.,0.,1.]};
                let projection=rows(pixels,&mut b,&c)?;
                let row=semantic_original(1000+current.len()as u64,phase,projection,&["concept-local"],&format!("fresh-{phase}"));
                current.push(row);
                // Known-unlabeled controls share the exact same local
                // background patches. A perfectly coupled background is
                // otherwise not identifiable from image-level positives.
                let pixels=if i%2==0{vec![-1.,0.,0.,-dx,-dy,1.,0.,0.,1.]}
                    else{vec![0.,-1.,0.,-dx,-dy,1.,0.,0.,1.]};
                let control=rows(pixels,&mut b,&c)?;
                let row=semantic_original(1000+current.len()as u64,phase,control,&["different-known"],&format!("fresh-{phase}"));
                current.push(row);
            }
        }
        let bags=semantic_bags(&json!({"sources":current}),&mut b,&c)?;
        assert_eq!(bags.len(),current.len());
        let study=bags.iter().filter(|v|!v.held()).collect::<Vec<_>>();
        let held=bags.iter().filter(|v|v.held()).collect::<Vec<_>>();
        let (actual,ids)=joint_qualification("concept-local",&study,&held,&prior,&next,&mut b,&c)?.expect("fresh simultaneous positive association");
        assert_eq!(ids,vec!["a".repeat(64)]);assert_eq!(actual.as_array().unwrap().len(),2);
        assert_eq!(actual[0]["direction"],old["direction"]);assert_eq!(actual[0]["cutoff"],old["cutoff"]);
        for model in actual.as_array().unwrap(){
            assert_eq!(model["qualification"]["admitted"],true);
            assert_eq!(model["qualification"]["studySelectedModeCount"],2);
            assert_eq!(model["qualification"]["freshJointHeldOnly"],true);
            assert_eq!(model["qualification"]["jointExpansionNonregressing"],true);
            assert!(model["qualification"]["jointUnionHeld"]["positiveMatches"].as_u64().unwrap()>model["qualification"]["jointIncumbentHeld"]["positiveMatches"].as_u64().unwrap());
            assert_eq!(model["qualification"]["jointUnionHeld"]["unlabeledMatches"],model["qualification"]["jointIncumbentHeld"]["unlabeledMatches"]);
            assert!(model["qualification"]["jointUnionAdjustedConservativeLift"].as_f64().unwrap()>0.);
            assert!(model["heldSources"].as_array().unwrap().iter().any(|pin|pin==&old["heldSources"][0]));
        }
        // Exercise the real paged entry with no caller-supplied new mode.
        // Its native study-only candidate selection must actually discover
        // the second local appearance before joint serving can be admitted.
        let manifest=current.iter().enumerate().map(|(i,row)|json!({"index":i,"source":row["source"]})).collect::<Vec<_>>();
        let mut joint_budget=Budget::new(192_000_000,80_000_000);
        let fit=semantic_fit_paged(&json!({"concept":"concept-local","sources":manifest,"priorModels":prior}),&mut joint_budget,&c,|descriptor,_|{
            let index=n(&descriptor["index"])?;let row=current[index].clone();
            assert_eq!(row["source"],descriptor["source"]);
            let bytes=crate::operative::canonical(&row)?.len()as u64*4;
            Ok((row,bytes))
        })?;
        assert_eq!(fit["jointPriorIds"],json!(["a".repeat(64)]),"automatic study mode did not jointly qualify: {}",fit);
        let models=fit["models"].as_array().unwrap();
        assert!(models.len()>=2);
        assert!(models.iter().any(|m|m["direction"]==old["direction"]&&m["cutoff"]==old["cutoff"]));
        assert!(models.iter().all(|m|m["qualification"]["admitted"]==true&&m["qualification"]["freshJointHeldOnly"]==true&&
            m["qualification"]["jointPriorIds"]==fit["jointPriorIds"]));
        // The novel held-out original contains no publisher tags or artist
        // hints. Query only its verified projected pixel representation.
        let mut query=semantic_original(99999,"query",rows(vec![0.,0.,1.,0.,1.,0.,-0.1,0.,1.],&mut b,&c)?,&[],"query-novel");
        query.as_object_mut().unwrap().remove("topics");query.as_object_mut().unwrap().remove("artistGroup");
        let wrappers=models.iter().map(|model|json!({"id":format!("{:x}",Sha256::digest(crate::operative::canonical(model).unwrap())),"model":model})).collect::<Vec<_>>();
        let observed=semantic_observe(&json!({"source":query,"models":wrappers}),&mut joint_budget,&c)?;
        let hits=observed["observations"].as_array().unwrap();assert!(!hits.is_empty(),"new visual mode did not transfer to unseen query pixels");
        for hit in hits{
            let model=wrappers.iter().find(|m|m["id"]==hit["id"]).unwrap();
            let q=&model["model"]["qualification"];
            assert_eq!(hit["region"],1,"unexpected weak local candidate model={} hit={}",model["model"]["direction"],hit);
            let confidence=hit["confidence"].as_f64().unwrap();
            assert!(confidence>0.&&confidence<=q["jointUnionAdjustedConservativeLift"].as_f64().unwrap()&&
                confidence<=q["jointUnionStudy"]["conservativeLift90"].as_f64().unwrap());
        }
        let reused=sources.iter().filter(|v|v["partition"]=="held").map(|v|SemanticBag::read(v,false,false,false,&mut b,&c)).collect::<Result<Vec<_>>>()?;
        let reused=reused.iter().collect::<Vec<_>>();
        assert!(joint_qualification("concept-local",&study,&reused,&prior,&next,&mut b,&c)?.is_none());
        let impossible=vec![json!({"direction":"00007f","cutoff":0.8,"dimension":3})];
        assert!(joint_qualification("concept-local",&study,&held,&prior,&impossible,&mut b,&c)?.is_none());
        // One newly matched target-unlabelled group in a genuinely fresh
        // held cohort is enough to withhold an OPTIONAL extension even
        // though it still adds many actual recorded positives. Preserve
        // the incumbent and let another independent contrast cohort decide.
        let mut confounded=current.clone();let extra=confounded.iter_mut().find(|row|row["partition"]=="held"&&row["topics"]==json!(["different-known"])&&row["projection"]["regions"][0]["direction"].as_str().is_some_and(|s|s.starts_with("0081"))).expect("held control with negative second direction");
        let projection=rows(vec![0.,1.,0.,-0.123,-0.233,1.,0.,0.,1.],&mut b,&c)?;
        *extra=semantic_original(70000,"held",projection,&["different-known"],"fresh-held");
        let bags=semantic_bags(&json!({"concept":"concept-local","sources":confounded}),&mut b,&c)?;
        let study=bags.iter().filter(|v|!v.held()).collect::<Vec<_>>();let held=bags.iter().filter(|v|v.held()).collect::<Vec<_>>();
        assert!(joint_qualification("concept-local",&study,&held,&prior,&next,&mut b,&c)?.is_none());
        Ok(())
    }
    #[test]fn spent_held_families_remain_custody_only_for_later_candidate_fit()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(192_000_000,300_000_000);
        let mut sources=semantic_fixture(false,&mut b,&c)?;
        let initial_work=b.work;
        let baseline=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        let ordinary_work=b.work-initial_work;
        assert!(baseline["models"].as_array().unwrap().iter().any(|m|m["qualification"]["admitted"]==true));
        let exposed=sources.iter_mut().filter(|v|v["partition"]=="held").map(|v|{
            v["qualificationHeldExposed"]=json!(true);1usize
        }).sum::<usize>();
        let before=b.work;
        let repeated=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        assert_eq!(repeated["status"],"waiting-fresh-independent-held-positive-unlabeled");
        assert!(b.work-before<ordinary_work,"custody-only repeated evaluation should not spend a study fit");
        assert_eq!(repeated["previouslyConsultedQualificationFamiliesExcluded"],exposed);
        assert!(repeated["models"].as_array().unwrap().iter().all(|m|m["qualification"]["admitted"]!=true));
        // Even a newly registered related crop cannot recycle that held
        // family. Its distinct pixels and pin remain real custody.
        let old=sources.iter().find(|row|row["partition"]=="held").unwrap().clone();
        let mut alias=semantic_original(987654,"held",rows(vec![1.,0.4,0.,0.,1.,0.],&mut b,&c)?,&["concept-local"],"new-alias");
        alias["duplicateGroup"]=old["source"].clone();
        let mut old=old;old["duplicateGroup"]=alias["duplicateGroup"].clone();
        let linked=semantic_bags(&json!({"concept":"concept-local","sources":[old,alias]}),&mut b,&c)?;
        assert_eq!(linked.len(),1);assert!(linked[0].previously_consulted);assert_eq!(linked[0].custody().count(),2);
        Ok(())
    }
    #[test]fn weak_semantic_does_not_invent_identifiability_or_use_held_to_fit()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(48_000_000,30_000_000);
        let sources=semantic_fixture(true,&mut b,&c)?;
        let learned=semantic_fit(&json!({"concept":"concept-local","sources":sources}),&mut b,&c)?;
        assert_eq!(learned["models"][0]["qualification"]["admitted"],false);
        assert_eq!(learned["models"][0]["qualification"]["studyConfounders"][0]["concept"],"tied");
        let mut independent=semantic_fixture(false,&mut b,&c)?;
        let one=semantic_fit(&json!({"concept":"concept-local","sources":independent}),&mut b,&c)?;
        // Change only held pixels. It can affect admission, never center,
        // study cutoff, or studied association statistics.
        for (index,value) in independent.iter_mut().enumerate(){if value["partition"]=="held"{
            let drift=index as f64/53.;
            value["projection"]=rows(vec![0.,drift,1.,-0.5,1.,0.,0.,-1.,0.],&mut b,&c)?;
            value["projectionDigest"]=json!(format!("{:x}",Sha256::digest(crate::operative::canonical(&value["projection"])?)));
        }}
        let two=semantic_fit(&json!({"concept":"concept-local","sources":independent}),&mut b,&c)?;
        assert_eq!(one["models"][0]["direction"],two["models"][0]["direction"]);
        assert_eq!(one["models"][0]["cutoff"],two["models"][0]["cutoff"]);
        assert_eq!(one["models"][0]["qualification"]["study"],two["models"][0]["qualification"]["study"]);
        assert_eq!(two["models"][0]["qualification"]["admitted"],false);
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
