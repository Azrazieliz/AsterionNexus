//! Source-grounded, optional K01 appearance conditioning from the actual
//! acquired image encoder. Channel moments are observation features, not a
//! semantic recognition verdict, pose transfer, or copied reference pixels.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
const PLAN:&str="asterion.artwork-k01-latent-reference-plan/1";
pub(super) const LOCAL_PLAN:&str="asterion.artwork-k01-latent-reference-plan/2";
pub(super) const FEEDBACK_PLAN:&str="asterion.artwork-k01-latent-reference-plan/3";
pub(super) const FEEDBACK:&str="asterion.artwork-k01-reference-observation/1";
#[path="artwork_identity_local.rs"] mod local;
pub(super) use local::LocalMap;
pub(super) fn assess_local(plan:&Value,map:&LocalMap,b:&mut Budget<'_>)->Result<Option<Value>>{local::assess(&plan["local"],map,plan["referenceViews"].as_array().ok_or("E_EVIDENCE: local source roster")?.len(),b)}
fn sha(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))).ok_or_else(||"E_INTEGRITY: Artwork reference digest".into())}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: Artwork reference latent".into())}
fn pin(v:&Value)->Result<()>{if v["profile"]!="K01"||v["namespace"].as_str().is_none_or(str::is_empty){return Err("E_SCOPE: actual K01 reference pin".into());}for k in ["revision","sha256","manifestChunk"]{sha(&v[k])?;}Ok(())}
#[derive(Clone,Debug)]pub(super) struct Moments{pub mean:Vec<f64>,pub spread:Vec<f64>}
/// The exact independent source bank key is distinct from any generated
/// parent. Match the actual selected signed source, complete ordered original
/// and projection roster, raw bytes, exact applied style rules and producer
/// grid. No stale parent coordinates can be cached here.
pub(super) fn reference_proof(knowledge:&Value,view:&Value)->Result<Value>{
    let original=sha(&view["originalSha256"])?;let projection=sha(&view["projectionSha256"])?;
    let mut proof=json!({"originalSha256":original,"projectionSha256":projection,"width":view["width"],"height":view["height"]});
    if let Some(custody)=view.get("originalCustody"){
        if custody["schema"]!="asterion.k01-native-original-projection/1"||custody["selectedRevision"]!=knowledge["revision"]||custody["namespace"]!=knowledge["namespace"]||
           custody["projectionSha256"]!=projection||custody["resource"].as_str().is_none_or(str::is_empty)||custody["sourceBytes"].as_u64().is_none_or(|v|v==0)||
           !matches!(custody["sourceRole"].as_str(),Some("signed-canonical"|"signed-original-reference-custody"))||custody["filter"]!="lanczos3"||custody["fullOriginalSourceWindow"]!=true||
           custody["originalResolution"].as_array().is_none_or(|r|r.len()!=2||r.iter().any(|v|v.as_u64().is_none_or(|n|n==0))){
            return Err("E_EVIDENCE: exact K01 original custody projection".into());
        }
        proof["originalCustody"]=custody.clone();
    }
    Ok(proof)
}
pub(super) fn reference_source(knowledge:&Value,rows:&[Value],style_rules:&Value,revision:&str,head:&str,grid:[usize;5],b:&mut Budget<'_>)->Result<(String,Vec<Value>)>{
    pin(knowledge)?;if rows.len()<2{return Err("E_INCONCLUSIVE: independent K01 visual reference roster".into());}
    let mut originals=BTreeSet::new();let mut projections=BTreeSet::new();let mut proof=Vec::new();
    for row in rows{b.check()?;
        let original=sha(&row["originalSha256"])?;let projection=sha(&row["projectionSha256"])?;
        if !originals.insert(original)||!projections.insert(projection){return Err("E_EVIDENCE: duplicate K01 visual source".into());}
        let w=row["width"].as_u64().filter(|v|*v>0&&*v<=grid[0]as u64).ok_or("E_SHAPE: actual K01 reference projection width")?;
        let h=row["height"].as_u64().filter(|v|*v>0&&*v<=grid[1]as u64).ok_or("E_SHAPE: actual K01 reference projection height")?;
        let raw=row["rgba"].as_str().filter(|v|w.checked_mul(h).and_then(|n|n.checked_mul(8))==Some(v.len()as u64)).ok_or("E_SHAPE: actual K01 reference projection bytes")?;
        let mut digest=Sha256::new();let decode=|v:u8|match v{b'0'..=b'9'=>Some(v-b'0'),b'a'..=b'f'=>Some(v-b'a'+10),_=>None};
        // Bounded streaming validation, never a second full decoded raster.
        for chunk in raw.as_bytes().chunks(8192){b.charge(chunk.len()as u64+1,0)?;let mut buf=[0u8;4096];let mut len=0;
            for pair in chunk.chunks_exact(2){buf[len]=decode(pair[0]).zip(decode(pair[1])).map(|(a,z)|a*16+z).ok_or("E_TYPE: actual K01 projection hex")?;len+=1;}digest.update(&buf[..len]);}
        if format!("{:x}",digest.finalize())!=projection{return Err("E_INTEGRITY: exact K01 cached source projection changed".into());}
        proof.push(reference_proof(knowledge,row)?);
    }
    let key=crate::operative::digest_metered("artwork-k01-independent-reference-bank/1",&json!({"knowledge":knowledge,"references":proof,"styleRules":style_rules,"producerRevision":revision,"artworkHead":head,"grid":grid}),&mut |n|b.charge(n,0))?;
    Ok((key,proof))
}
pub(super) fn retained_bank_bytes(moments:&Vec<Moments>,maps:&Vec<LocalMap>,proof:&Vec<Value>,b:&mut Budget<'_>)->Result<u64>{
    let mut bytes=(moments.capacity()as u64).checked_mul(std::mem::size_of::<Moments>()as u64)
        .and_then(|v|v.checked_add((maps.capacity()as u64).checked_mul(std::mem::size_of::<LocalMap>()as u64)?))
        .and_then(|v|v.checked_add((proof.capacity()as u64).checked_mul(std::mem::size_of::<Value>()as u64)?)).ok_or("E_LIMIT: retained K01 reference vectors")?;
    for row in moments{bytes=bytes.checked_add((row.mean.capacity()as u64).checked_add(row.spread.capacity()as u64).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: retained reference moments")?).ok_or("E_LIMIT: retained reference moment bank")?;}
    for map in maps{bytes=bytes.checked_add(map.retained_bytes()?).ok_or("E_LIMIT: retained reference feature bank")?;}
    for row in proof{bytes=bytes.checked_add(crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: exact retained reference proof")?;}
    Ok(bytes)
}
/// Pool only actual covered latent cells. This removes translation/pose
/// coordinates from the reference descriptor without inventing invariant
/// identity or forcing a reference pose onto the generated subject.
pub(super) fn moments(latent:&Value,alpha:&[f32],w:usize,h:usize,b:&mut Budget<'_>)->Result<Moments>{
    let [1,c,lh,lw]:[usize;4]=serde_json::from_value(latent["shape"].clone())? else{return Err("E_SHAPE: acquired Artwork reference latent".into())};
    if c==0||lh==0||lw==0||alpha.len()!=w.checked_mul(h).ok_or("E_LIMIT: reference aperture area")?||w==0||h==0{return Err("E_SHAPE: acquired Artwork reference grid".into());}
    let cells=lh.checked_mul(lw).ok_or("E_LIMIT: reference latent cells")?;let samples=latent["values"].as_array().filter(|v|cells.checked_mul(c)==Some(v.len())).ok_or("E_SHAPE: acquired Artwork reference values")?;
    let mut support=vec![0f64;cells];let mut total=0.;
    for y in 0..lh{b.check()?;for x in 0..lw{let y0=y*h/lh;let y1=((y+1)*h).div_ceil(lh).min(h);let x0=x*w/lw;let x1=((x+1)*w).div_ceil(lw).min(w);
        let mut sum=0.;for yy in y0..y1{for xx in x0..x1{let v=alpha[yy*w+xx];if !v.is_finite()||!(0.0..=1.0).contains(&v){return Err("E_NUMERIC: Artwork reference coverage".into());}sum+=v as f64;}}
        let weight=sum/((y1-y0)*(x1-x0))as f64;support[y*lw+x]=weight;total+=weight;
    }}
    if total<=0.{return Err("E_INCONCLUSIVE: no visible Artwork reference samples".into());}
    let mut mean=Vec::with_capacity(c);let mut spread=Vec::with_capacity(c);
    for k in 0..c{b.charge(cells as u64*8+1,0)?;let mut sum=0.;let mut square=0.;for i in 0..cells{
        let v=finite(&samples[k*cells+i])?;sum+=support[i]*v;square+=support[i]*v*v;
    }let m=sum/total;mean.push(m);spread.push(libm::sqrt((square/total-m*m).max(0.)));}
    Ok(Moments{mean,spread})
}
/// A channel participates only when independently observed means agree
/// within the actual within-view spread. Move toward the nearest observed
/// interval, never toward a single reference's unbounded value. The partial
/// gain is a comparison candidate operator, not a semantic acceptance rule.
pub(super) fn direction(references:&[Moments],parent:&Moments)->Result<Vec<f64>>{
    let c=parent.mean.len();if references.len()<2||c==0||parent.spread.len()!=c||references.iter().any(|r|r.mean.len()!=c||r.spread.len()!=c){return Err("E_INCONCLUSIVE: acquired independent reference views required".into());}
    let mut result=Vec::with_capacity(c);
    for k in 0..c{
        let low=references.iter().map(|r|r.mean[k]).fold(f64::INFINITY,f64::min);let high=references.iter().map(|r|r.mean[k]).fold(f64::NEG_INFINITY,f64::max);
        let mut scales=references.iter().map(|r|r.spread[k]).collect::<Vec<_>>();scales.sort_by(f64::total_cmp);let scale=(scales[(scales.len()-1)/2]+scales[scales.len()/2])*0.5;
        let p=parent.mean[k];if ![low,high,scale,p].iter().all(|v|v.is_finite())||scale<0.{return Err("E_NUMERIC: acquired Artwork reference distribution".into());}
        let range=high-low;
        let delta=if scale>0.&&range<=scale{(p.clamp(low,high)-p).clamp(-scale,scale)*0.35*(1.-range/scale)}else{0.};
        result.push(delta);
    }Ok(result)
}
fn digest(value:&Value,b:&mut Budget<'_>)->Result<String>{
    let mut canonical=value.clone();canonical.as_object_mut().ok_or("E_TYPE: Artwork reference plan")?.remove("digest");
    // Android preserves numeric values but can serialize a whole f64 as an
    // integer literal. Canonicalize only the actually typed floating arrays.
    for key in ["bounds","delta"]{let values=canonical[key].as_array().ok_or("E_SHAPE: Artwork reference numeric plan")?.iter().map(finite).collect::<Result<Vec<_>>>()?;canonical[key]=json!(values);}
    if matches!(canonical["schema"].as_str(),Some(LOCAL_PLAN|FEEDBACK_PLAN)){
        let rows=canonical["local"]["cells"].as_array_mut().ok_or("E_SHAPE: actual K01 local field")?;
        for row in rows{let values=row["delta"].as_array().ok_or("E_SHAPE: typed K01 local field")?.iter().map(finite).collect::<Result<Vec<_>>>()?;row["delta"]=json!(values);}
    }
    if let Some(rows)=canonical.get_mut("local").and_then(|v|v.get_mut("recovery")).and_then(|v|v.get_mut("witnesses")).and_then(Value::as_array_mut){
        for row in rows{row["heldOutResidualCells"]=json!(finite(&row["heldOutResidualCells"])?);}
    }
    if let Some(rows)=canonical.get_mut("local").and_then(|v|v.get_mut("assessment")).and_then(|v|v.get_mut("cells")).and_then(Value::as_array_mut){
        for row in rows{for key in ["low","high","scale","confidence"]{row[key]=json!(finite(&row[key])?);}}
    }
    if canonical["schema"]==FEEDBACK_PLAN{
        canonical["parentSupport"]=json!(finite(&canonical["parentSupport"])?);
        let fields=canonical["envelope"].as_array_mut().ok_or("E_TYPE: actual independent visual envelope")?;
        for row in fields{for key in ["low","high","scale","confidence"]{row[key]=json!(finite(&row[key])?);}}
    }
    crate::operative::digest_metered("artwork-k01-latent-reference-plan",&canonical,&mut |n|b.charge(n,0))
}
pub(super) fn style_pin(rules:&Value)->Result<Value>{
    let styles=rules.as_array().ok_or("E_TYPE: Artwork reference rules")?.iter().filter(|r|r["profile"]=="K04"&&r["model"]["kind"]=="Tone"&&r["strength"].as_f64().is_some_and(|v|v>0.)).collect::<Vec<_>>();
    if styles.len()>1{return Err("E_CONFLICT: Artwork reference style selection".into());}
    Ok(styles.first().map_or(Value::Null,|r|json!({"namespace":r["namespace"],"revision":r["revision"],"sha256":r["sha256"],"manifestChunk":r["manifestChunk"]})))
}
pub(super) fn seal(identity:&str,knowledge:&Value,parent:&Value,views:&[Value],bounds:[f64;4],delta:Vec<f64>,revision:&str,head:&str,style:&Value,b:&mut Budget<'_>)->Result<Value>{
    pin(knowledge)?;sha(&parent["parentRasterSha256"])?;sha(&parent["projectionSha256"])?;
    let mut originals=BTreeSet::new();let mut projections=BTreeSet::new();
    for view in views{if !originals.insert(sha(&view["originalSha256"])?)||!projections.insert(sha(&view["projectionSha256"])?) {return Err("E_EVIDENCE: duplicate K01 reference view".into());}}
    if views.len()<2||identity.is_empty()||delta.iter().any(|v|!v.is_finite()){return Err("E_INCONCLUSIVE: actual independent K01 visual reference support".into());}
    let value=json!({"schema":PLAN,"identity":identity,"knowledge":knowledge,"parentRasterSha256":parent["parentRasterSha256"],"parentProjectionSha256":parent["projectionSha256"],
        "referenceViews":views,"bounds":bounds,"delta":delta,"producerRevision":revision,"artworkHead":head,"style":style,"identityEstablished":false});
    let digest=digest(&value,b)?;
    let mut value=value;value["digest"]=json!(digest);Ok(value)
}
pub(super) fn seal_local(identity:&str,knowledge:&Value,parent:&Value,views:&[Value],bounds:[f64;4],delta:Vec<f64>,references:&[LocalMap],parent_map:&LocalMap,revision:&str,head:&str,style:&Value,b:&mut Budget<'_>)->Result<Value>{
    let c=delta.len();
    let mut value=seal(identity,knowledge,parent,views,bounds,delta,revision,head,style,b)?;
    if references.len()!=views.len(){return Err("E_EVIDENCE: exact K01 local source roster".into());}
    value["schema"]=json!(LOCAL_PLAN);value["local"]=local::plan(references,parent_map,b)?;
    local::Field::parse(&value["local"],c,views.len())?;
    value["digest"]=json!(digest(&value,b)?);Ok(value)
}
pub(super) fn seal_local_assessed(identity:&str,knowledge:&Value,parent:&Value,views:&[Value],bounds:[f64;4],delta:Vec<f64>,references:&[LocalMap],parent_map:&LocalMap,revision:&str,head:&str,style:&Value,b:&mut Budget<'_>)->Result<Value>{
    let c=delta.len();
    let mut value=seal(identity,knowledge,parent,views,bounds,delta,revision,head,style,b)?;
    if references.len()!=views.len(){return Err("E_EVIDENCE: exact K01 local source roster".into());}
    value["schema"]=json!(LOCAL_PLAN);value["local"]=local::plan_assessed(references,parent_map,b)?;
    local::Field::parse(&value["local"],c,views.len())?;
    value["digest"]=json!(digest(&value,b)?);Ok(value)
}
pub(super) fn seal_local_recovered(identity:&str,knowledge:&Value,parent:&Value,views:&[Value],bounds:[f64;4],delta:Vec<f64>,references:&[LocalMap],parent_map:&LocalMap,revision:&str,head:&str,style:&Value,assess:bool,b:&mut Budget<'_>)->Result<Value>{
    let c=delta.len();let mut value=seal(identity,knowledge,parent,views,bounds,delta,revision,head,style,b)?;
    if references.len()!=views.len(){return Err("E_EVIDENCE: exact K01 local source roster".into());}
    value["schema"]=json!(LOCAL_PLAN);value["local"]=local::plan_recovered(references,parent_map,assess,b)?;
    local::Field::parse(&value["local"],c,views.len())?;
    value["digest"]=json!(digest(&value,b)?);Ok(value)
}
pub(super) fn seal_local_perspective(identity:&str,knowledge:&Value,parent:&Value,views:&[Value],bounds:[f64;4],delta:Vec<f64>,references:&[LocalMap],parent_map:&LocalMap,revision:&str,head:&str,style:&Value,assess:bool,b:&mut Budget<'_>)->Result<Value>{
    let c=delta.len();let mut value=seal(identity,knowledge,parent,views,bounds,delta,revision,head,style,b)?;
    if references.len()!=views.len(){return Err("E_EVIDENCE: exact K01 local source roster".into());}
    value["schema"]=json!(LOCAL_PLAN);value["local"]=local::plan_perspective(references,parent_map,assess,b)?;
    local::Field::parse(&value["local"],c,views.len())?;
    value["digest"]=json!(digest(&value,b)?);Ok(value)
}
/// Retain the actual stable independent-view intervals separately from the
/// parent-conditioned intervention. A good parent can have zero delta while
/// still providing useful evidence against a later candidate regression.
fn envelope(refs:&[Moments],c:usize)->Result<Vec<Value>>{
    if refs.len()<2||refs.iter().any(|r|r.mean.len()!=c||r.spread.len()!=c){return Err("E_SHAPE: independent K01 envelope".into());}
    let mut out=Vec::new();for k in 0..c{
        let lo=refs.iter().map(|r|r.mean[k]).fold(f64::INFINITY,f64::min);let hi=refs.iter().map(|r|r.mean[k]).fold(f64::NEG_INFINITY,f64::max);
        let mut scales=refs.iter().map(|r|r.spread[k]).collect::<Vec<_>>();scales.sort_by(f64::total_cmp);let scale=(scales[(scales.len()-1)/2]+scales[scales.len()/2])*0.5;
        if ![lo,hi,scale].iter().all(|v|v.is_finite())||scale<0.{return Err("E_NUMERIC: actual K01 observed envelope".into());}
        if scale>0.&&hi-lo<scale{out.push(json!({"channel":k,"low":lo,"high":hi,"scale":scale,"confidence":1.-(hi-lo)/scale}));}
    }Ok(out)
}
pub(super) fn coverage(alpha:&[f32])->Result<f64>{
    if alpha.is_empty()||alpha.iter().any(|v|!v.is_finite()||!(0.0..=1.0).contains(v)){return Err("E_SHAPE: actual K01 reference support".into());}
    Ok(alpha.iter().map(|v|*v as f64).sum::<f64>()/alpha.len()as f64)
}
pub(super) fn seal_feedback(mut plan:Value,refs:&[Moments],parent_support:f64,b:&mut Budget<'_>)->Result<Value>{
    if plan["schema"]!=LOCAL_PLAN||!parent_support.is_finite()||!(0.0..=1.0).contains(&parent_support)||parent_support==0.{return Err("E_EVIDENCE: actual K01 feedback parent support".into());}
    let c=plan["delta"].as_array().ok_or("E_SHAPE: actual K01 channels")?.len();
    plan["schema"]=json!(FEEDBACK_PLAN);plan["parentSupport"]=json!(parent_support);plan["envelope"]=json!(envelope(refs,c)?);
    plan["digest"]=json!(digest(&plan,b)?);Ok(plan)
}
pub(super) fn seal_overlap(mut plan:Value,support:Value,b:&mut Budget<'_>)->Result<Value>{
    if plan["schema"]!=FEEDBACK_PLAN||support["schema"]!=super::subject_support::LATENT_OVERLAP||support["projectionSha256"]!=plan["parentProjectionSha256"]{return Err("E_SCOPE: actual projected K01 support".into());}
    plan["overlapSupport"]=support;plan["digest"]=json!(digest(&plan,b)?);Ok(plan)
}
pub(super) fn assess(plan:&Value,observed:&Moments,support:f64,support_sha:&str,actual:&Value,revision:&str,head:&str,style:&Value,b:&mut Budget<'_>)->Result<Value>{
    if plan["schema"]!=FEEDBACK_PLAN||plan["producerRevision"]!=revision||plan["artworkHead"]!=head||plan["style"]!=*style||plan["identityEstablished"]!=false||
        digest(plan,b)?!=sha(&plan["digest"])?{return Err("E_INTEGRITY: exact K01 feedback plan".into());}
    pin(&plan["knowledge"])?;sha(&actual["parentRasterSha256"])?;sha(&actual["projectionSha256"])?;sha(&json!(support_sha))?;
    if observed.mean.len()!=observed.spread.len()||observed.mean.len()!=plan["delta"].as_array().ok_or("E_SHAPE: acquired K01 feedback channels")?.len()||
        !support.is_finite()||!(0.0..=1.0).contains(&support)||support==0.{return Err("E_SHAPE: actual K01 candidate feature support".into());}
    let mut prior=None;let mut error=0.;let mut weight=0.;let envelope=plan["envelope"].as_array().ok_or("E_TYPE: actual K01 reference interval roster")?;
    for row in envelope{b.branch()?;
        let k=row["channel"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<observed.mean.len()&&prior.is_none_or(|p|*v>p)).ok_or("E_SHAPE: actual K01 stable channel")?;prior=Some(k);
        let low=finite(&row["low"])?;let high=finite(&row["high"])?;let scale=finite(&row["scale"])?;let confidence=finite(&row["confidence"])?;
        if low>high||scale<=0.||!(0.0..=1.0).contains(&confidence)||confidence==0.||high-low>=scale{return Err("E_EVIDENCE: actual K01 reference envelope".into());}
        let v=observed.mean[k];if !v.is_finite(){return Err("E_NUMERIC: actual observed K01 feature".into());}
        let e=(v-v.clamp(low,high))/scale;error+=confidence*e*e;weight+=confidence;
    }
    if !error.is_finite()||!weight.is_finite(){return Err("E_NUMERIC: actual K01 feedback residual".into());}
    Ok(json!({"schema":FEEDBACK,"planDigest":plan["digest"],"identity":plan["identity"],"knowledge":plan["knowledge"],"producerRevision":revision,"artworkHead":head,
        "rasterSha256":actual["parentRasterSha256"],"projectionSha256":actual["projectionSha256"],"support":support,"supportSha256":support_sha,"stableChannels":envelope.len(),
        "normalizedObservedDistance":if weight>0.{Some(error/weight)}else{None},"identityEstablished":false,"artisticAcceptance":"unreviewed"}))
}
#[derive(Clone)]pub(super) struct Applied{pub cells:u64,pub channels:u64,pub local_cells:u64,pub local_channels:u64,pub overlap_cells:u64,pub identities:BTreeMap<String,u64>}
fn inside(bounds:[f64;4],x:f64,y:f64)->bool{x>=bounds[0]&&x<bounds[2]&&y>=bounds[1]&&y<bounds[3]}
/// A single reference delta per subject and channel is shared across the
/// whole composition. Only actual visible pixel support in exactly one
/// explicitly authored subject contributes. Mixed subjects within a latent
/// cell receive no delta; no geometry warp or synthesized alpha is involved.
pub(super) fn apply(latent:&mut Value,rgba:&[u8],w:usize,h:usize,x:usize,y:usize,cw:usize,ch:usize,boxes:&[(String,[f64;4])],plans:&Value,revision:&str,head:&str,parent_sha:&str,style:&Value,b:&mut Budget<'_>)->Result<Applied>{
    apply_mode(latent,rgba,w,h,x,y,cw,ch,boxes,plans,revision,head,parent_sha,style,false,b)
}
pub(super) fn apply_mode(latent:&mut Value,rgba:&[u8],w:usize,h:usize,x:usize,y:usize,cw:usize,ch:usize,boxes:&[(String,[f64;4])],plans:&Value,revision:&str,head:&str,parent_sha:&str,style:&Value,local_only:bool,b:&mut Budget<'_>)->Result<Applied>{
    apply_mode_overlap(latent,rgba,w,h,x,y,cw,ch,boxes,plans,revision,head,parent_sha,style,local_only,&[],b)
}
pub(super) fn apply_mode_overlap(latent:&mut Value,rgba:&[u8],w:usize,h:usize,x:usize,y:usize,cw:usize,ch:usize,boxes:&[(String,[f64;4])],plans:&Value,revision:&str,head:&str,parent_sha:&str,style:&Value,local_only:bool,swatches:&[super::theme_raster::SubjectSwatch],b:&mut Budget<'_>)->Result<Applied>{
    let [1,c,lh,lw]:[usize;4]=serde_json::from_value(latent["shape"].clone())? else{return Err("E_SHAPE: acquired Artwork source latent".into())};
    if c==0||lh==0||lw==0||cw==0||ch==0||w==0||h==0||rgba.len()!=w.checked_mul(h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: reference conditioning raster")?{return Err("E_SHAPE: Artwork reference conditioning grid".into());}
    let plans=plans.as_array().ok_or("E_TYPE: actual Artwork reference plans")?;let mut lookup=BTreeMap::new();
    let mut overlap_masks=BTreeMap::new();let mut swatches_sha=None;
    for row in plans{
        b.check()?;if !matches!(row["schema"].as_str(),Some(PLAN|LOCAL_PLAN|FEEDBACK_PLAN))||row["producerRevision"]!=revision||row["artworkHead"]!=head||row["parentRasterSha256"]!=parent_sha||row["identityEstablished"]!=false||row["style"]!=*style{return Err("E_STALE: Artwork reference plan source changed".into());}
        let expected=sha(&row["digest"])?;
        if digest(row,b)?!=expected{return Err("E_INTEGRITY: Artwork reference plan changed".into());}
        pin(&row["knowledge"])?;let identity=row["identity"].as_str().ok_or("E_TYPE: actual Artwork reference identity")?;
        let(bounds_index,(_,bounds))=boxes.iter().enumerate().find(|(_,pair)|pair.0==identity).ok_or("E_SCOPE: Artwork reference identity is not explicitly bound")?;
        if row["bounds"].as_array().and_then(|v|v.iter().map(Value::as_f64).collect::<Option<Vec<_>>>()).as_deref()!=Some(bounds.as_slice()){return Err("E_STALE: Artwork reference subject bounds changed".into());}
        let mut delta=row["delta"].as_array().filter(|v|v.len()==c).ok_or("E_SHAPE: Artwork reference channel delta")?.iter().map(finite).collect::<Result<Vec<_>>>()?;
        let field=if matches!(row["schema"].as_str(),Some(LOCAL_PLAN|FEEDBACK_PLAN)){let field=local::Field::parse(&row["local"],c,row["referenceViews"].as_array().ok_or("E_EVIDENCE: local K01 source roster")?.len())?;
            if field.grid()!=(lw,lh){return Err("E_SHAPE: exact acquired K01 producer grid".into());}Some(field)}else{None};
        if local_only{
            if row["schema"]!=FEEDBACK_PLAN||row["local"]["status"]!="measured"{return Err("E_SCOPE: current-parent measured local reference detail".into());}
            // Fine construction adds independently corroborated local detail
            // only. Unsupported cells get no global channel displacement.
            delta.fill(0.);
        }
        if let Some(support)=row.get("overlapSupport"){
            if support["projectionSha256"]!=row["parentProjectionSha256"]{return Err("E_INTEGRITY: exact parent overlap projection".into());}
            if swatches_sha.is_none(){swatches_sha=Some(super::subject_support::swatch_digest(swatches,b)?);}
            overlap_masks.insert(bounds_index,super::subject_support::ProjectedMask::parse(support,swatches_sha.as_deref().unwrap(),b)?);
        }
        if lookup.insert(bounds_index,(delta,field)).is_some(){return Err("E_CONFLICT: more than one Artwork reference plan for a subject".into());}
    }
    let cells=lh.checked_mul(lw).ok_or("E_LIMIT: Artwork latent cell extent")?;
    let values=latent["values"].as_array_mut().filter(|v|cells.checked_mul(c)==Some(v.len())).ok_or("E_SHAPE: Artwork source latent values")?;
    let mut result=Applied{cells:0,channels:0,local_cells:0,local_channels:0,overlap_cells:0,identities:BTreeMap::new()};
    for j in 0..lh{b.check()?;for i in 0..lw{
        let y0=j*h/lh;let y1=((j+1)*h).div_ceil(lh).min(h);let x0=i*w/lw;let x1=((i+1)*w).div_ceil(lw).min(w);
        let count=(y1-y0)*(x1-x0);let mut owner=None;let mut support=0.;let mut conflict=false;let mut used_overlap=false;let mut weights=BTreeMap::new();
        b.charge((count as u64).checked_mul(boxes.len()as u64*6+8+if !overlap_masks.is_empty(){swatches.len()as u64*boxes.len()as u64*24+16}else{0}+if lookup.values().any(|(_,field)|field.is_some()){32}else{0}).ok_or("E_LIMIT: Artwork reference support work")?,0)?;
        for yy in y0..y1{for xx in x0..x1{
            if x+xx>=cw||y+yy>=ch{continue;}let alpha=rgba[(yy*w+xx)*4+3];if alpha==0{continue;}
            let px=(x as f64+xx as f64+0.5)/cw as f64;let py=(y as f64+yy as f64+0.5)/ch as f64;
            let mut candidates=boxes.iter().enumerate().filter(|(_,pair)|inside(pair.1,px,py));
            let Some((first,_))=candidates.next()else{continue};
            let index=if let Some((second,_))=candidates.next(){
                let mut observed=None;let mut ambiguous=false;
                for candidate in [first,second].into_iter().chain(candidates.map(|(i,_)|i)){
                    let (id,box_)=&boxes[candidate];
                    if overlap_masks.get(&candidate).is_some_and(|m|m.allows(px,py,*box_))&&
                        super::subject_support::unique_swatch(id,px,py,&rgba[(yy*w+xx)*4..(yy*w+xx)*4+4],swatches){
                        if observed.is_some(){ambiguous=true;break}observed=Some(candidate);
                    }
                }
                if ambiguous||observed.is_none(){conflict=true;continue}used_overlap=true;observed.unwrap()
            }else{first};
            if owner.is_some_and(|old|old!=index){conflict=true;continue;}owner=Some(index);let opacity=f64::from(alpha)/255.;support+=opacity;
            if let Some((_,Some(field)))=lookup.get(&index){let bounds=boxes[index].1;field.accumulate((px-bounds[0])/(bounds[2]-bounds[0]),(py-bounds[1])/(bounds[3]-bounds[1]),opacity,&mut weights);}
        }}
        if conflict||count==0||support==0.{continue;}let Some(index)=owner else{continue};let Some((delta,field))=lookup.get(&index)else{continue};
        let weight=support/count as f64;let mut changed=0;let mut local_changed=0;
        for k in 0..c{
            if field.is_none()&&delta[k]==0.{continue;}
            let at=k*cells+j*lw+i;let value=finite(&values[at])?;
            let base=weight*delta[k];
            let local=if let Some(field)=field{let(sum,mass)=field.direction(k,&weights);if mass>0.{(sum+(support-mass).max(0.)*delta[k])/count as f64}else{base}}else{base};
            let z=(value+local)as f32;if !z.is_finite(){return Err("E_NUMERIC: reference-conditioned source latent".into());}
            if z!=value as f32{values[at]=json!(z);changed+=1;}
            if z!=(value+base)as f32{local_changed+=1;}
        }
        if changed>0{if used_overlap{result.overlap_cells+=1;}result.cells+=1;result.channels+=changed;*result.identities.entry(boxes[index].0.clone()).or_default()+=1;}
        if local_changed>0{result.local_cells+=1;result.local_channels+=local_changed;}
    }}Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn knowledge()->Value{json!({"profile":"K01","namespace":"asterion:K01/example","revision":"aa".repeat(32),"sha256":"bb".repeat(32),"manifestChunk":"cc".repeat(32)})}
    fn views()->Vec<Value>{vec![json!({"originalSha256":"01".repeat(32),"projectionSha256":"02".repeat(32)}),json!({"originalSha256":"03".repeat(32),"projectionSha256":"04".repeat(32)})]}
    fn parent()->Value{json!({"parentRasterSha256":"05".repeat(32),"projectionSha256":"06".repeat(32)})}
    #[test]fn independent_reference_cache_key_excludes_parent_but_requires_exact_raw_source_style_producer()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let mut rows=Vec::new();for (i,bytes) in [[255u8,0,0,255],[0u8,0,255,255]].into_iter().enumerate(){
            rows.push(json!({"originalSha256":format!("{:02x}",i+1).repeat(32),"projectionSha256":format!("{:x}",Sha256::digest(bytes)),"width":1,"height":1,
                "rgba":bytes.iter().map(|v|format!("{v:02x}")).collect::<String>()}));}
        let style=json!([{"model":{"kind":"Tone"},"strength":0.5}]);let (key,proof)=reference_source(&knowledge(),&rows,&style,"rev","head",[4,4,2,2,2],&mut b)?;
        assert_eq!(proof.len(),2);assert!(!proof[0].as_object().unwrap().contains_key("rgba"));
        assert_eq!(reference_source(&knowledge(),&rows,&style,"rev","head",[4,4,2,2,2],&mut b)?.0,key);
        assert_ne!(reference_source(&knowledge(),&rows,&style,"other","head",[4,4,2,2,2],&mut b)?.0,key);
        assert_ne!(reference_source(&knowledge(),&rows,&json!([{"model":{"kind":"Tone"},"strength":0.8}]),"rev","head",[4,4,2,2,2],&mut b)?.0,key);
        let projection=rows[0]["projectionSha256"].clone();
        rows[0]["originalCustody"]=json!({"schema":"asterion.k01-native-original-projection/1","selectedRevision":knowledge()["revision"],"namespace":knowledge()["namespace"],
            "sourceBytes":91842,"resource":"actual-reference","sourceRole":"signed-canonical","filter":"lanczos3","fullOriginalSourceWindow":true,
            "originalResolution":[1920,1080],"projectionSha256":projection});
        let (original_key,original_proof)=reference_source(&knowledge(),&rows,&style,"rev","head",[4,4,2,2,2],&mut b)?;
        assert_ne!(original_key,key);assert_eq!(original_proof[0]["originalCustody"],rows[0]["originalCustody"]);
        rows[0]["originalCustody"]["selectedRevision"]=json!("bad");
        assert!(reference_source(&knowledge(),&rows,&style,"rev","head",[4,4,2,2,2],&mut b).is_err());
        rows[0].as_object_mut().unwrap().remove("originalCustody");
        rows[0]["rgba"]=json!("00ff00ff");assert!(reference_source(&knowledge(),&rows,&style,"rev","head",[4,4,2,2,2],&mut b).is_err());Ok(())
    }
    #[test]fn fine_reference_applies_only_current_parent_local_witnesses_no_global_shift()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let make=|values:Vec<f64>,b:&mut Budget<'_>|->Result<LocalMap>{let tensor=json!({"shape":[1,1,1,4],"values":values});let alpha=[1.;4];let m=moments(&tensor,&alpha,4,1,b)?;LocalMap::read(&tensor,&alpha,4,1,m,b)};
        let sources=vec![make(vec![0.,1.,2.,3.],&mut b)?,make(vec![3.,0.,2.,1.],&mut b)?];let current=make(vec![10.,20.,30.,40.],&mut b)?;
        let refs=vec![Moments{mean:vec![0.5],spread:vec![2.]},Moments{mean:vec![1.],spread:vec![2.]}];
        let bounds=[0.,0.,1.,1.];let mut actual_parent=parent();actual_parent["parentRasterSha256"]=json!("09".repeat(32));
        let mut plan=seal_local("A",&knowledge(),&actual_parent,&views(),bounds,vec![10.],&sources,&current,"rev","head",&Value::Null,&mut b)?;
        // Genuine independent matching fields from the actual current parent.
        plan=seal_feedback(plan,&refs,1.,&mut b)?;
        let boxes=vec![("A".to_owned(),bounds)];let original=json!({"shape":[1,1,1,4],"values":[10.,20.,30.,40.]});let mut latent=original.clone();
        let rgba=vec![255u8;4*4];let plans=json!([plan]);
        let result=apply_mode(&mut latent,&rgba,4,1,0,0,4,1,&boxes,&plans,"rev","head",actual_parent["parentRasterSha256"].as_str().unwrap(),&Value::Null,true,&mut b)?;
        assert!(result.local_channels>0&&result.local_channels==result.channels);assert!(latent["values"].as_array().unwrap().iter().zip(original["values"].as_array().unwrap()).all(|(a,z)|a.as_f64().unwrap()<=z.as_f64().unwrap()));
        assert!(apply_mode(&mut latent,&rgba,4,1,0,0,4,1,&boxes,&plans,"rev","head",parent()["parentRasterSha256"].as_str().unwrap(),&Value::Null,true,&mut b).is_err());Ok(())
    }
    #[test]fn feedback_measures_actual_stable_view_residual_and_excludes_unstable_channels()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let refs=vec![Moments{mean:vec![0.,-4.],spread:vec![2.,1.]},Moments{mean:vec![0.5,4.],spread:vec![2.,1.]}];
        let candidate=Moments{mean:vec![3.,100.],spread:vec![1.;2]};let mut plan=seal("A",&knowledge(),&parent(),&views(),[0.,0.,1.,1.],vec![0.,0.],"rev","head",&Value::Null,&mut b)?;
        plan["schema"]=json!(LOCAL_PLAN);plan["local"]=json!({"cells":[]});
        let mut plan=seal_feedback(plan,&refs,1.,&mut b)?;
        assert_eq!(plan["envelope"].as_array().unwrap().len(),1);
        let actual=parent();let support="07".repeat(32);
        let a=assess(&plan,&candidate,1.,&support,&actual,"rev","head",&Value::Null,&mut b)?;
        let better=Moments{mean:vec![0.25,-999.],spread:vec![1.;2]};
        let z=assess(&plan,&better,1.,&support,&actual,"rev","head",&Value::Null,&mut b)?;
        assert_eq!(z["normalizedObservedDistance"],0.);assert!(a["normalizedObservedDistance"].as_f64().unwrap()>0.);
        assert_eq!(a["supportSha256"],support);assert_eq!(a["identityEstablished"],false);
        plan["envelope"][0]["high"]=json!(2.5);
        assert!(assess(&plan,&better,1.,&support,&actual,"rev","head",&Value::Null,&mut b).is_err());Ok(())
    }
    #[test]fn stable_cross_view_features_only_move_outside_observed_envelope()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let latent=json!({"shape":[1,2,2,2],"values":[1.,3.,5.,999.,2.,4.,6.,999.]});
        let observed=moments(&latent,&[1.,1.,1.,0.],2,2,&mut b)?;assert_eq!(observed.mean,vec![3.,4.]);
        let refs=vec![Moments{mean:vec![0.,-4.,1.],spread:vec![2.,1.,1.]},Moments{mean:vec![0.5,4.,1.2],spread:vec![2.,1.,1.]}];
        let parent=Moments{mean:vec![4.,9.,1.1],spread:vec![1.;3]};let delta=direction(&refs,&parent)?;
        assert!(delta[0]<0.);assert_eq!(&delta[1..],&[0.,0.]);
        let shifted=parent.mean[0]+delta[0];assert!(shifted>0.5&&shifted<parent.mean[0]);Ok(())
    }
    #[test]fn actual_local_reference_shift_never_reaches_other_subject_overlap_or_hidden_pixel()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let boxes=vec![("A".to_owned(),[0.,0.,0.75,1.]),("B".to_owned(),[0.25,0.,1.,1.])];
        let a=seal("A",&knowledge(),&parent(),&views(),boxes[0].1,vec![0.5],"rev","head",&Value::Null,&mut b)?;
        let z=seal("B",&knowledge(),&parent(),&views(),boxes[1].1,vec![-0.2],"rev","head",&Value::Null,&mut b)?;
        let plans=json!([a,z]);let mut latent=json!({"shape":[1,1,1,4],"values":[1.,2.,3.,4.]});let mut rgba=vec![255u8;8*2*4];
        for y in 0..2{rgba[(y*8+0)*4+3]=0;rgba[(y*8+1)*4+3]=0;}
        let actual=apply(&mut latent,&rgba,8,2,0,0,8,2,&boxes,&plans,"rev","head",parent()["parentRasterSha256"].as_str().unwrap(),&Value::Null,&mut b)?;
        assert_eq!(latent["values"][0],1.);assert_eq!(latent["values"][1],2.);assert_eq!(latent["values"][2],3.);assert_eq!(latent["values"][3].as_f64().unwrap()as f32,3.8f32);
        assert_eq!(actual.cells,1);assert_eq!(actual.identities.get("B"),Some(&1));
        let mut tamper=plans.clone();tamper[0]["delta"][0]=json!(100.);assert!(apply(&mut latent,&rgba,8,2,0,0,8,2,&boxes,&tamper,"rev","head",parent()["parentRasterSha256"].as_str().unwrap(),&Value::Null,&mut b).is_err());
        // JSON integer literals from Android preserve exact typed floating
        // values; the native digest canonicalizes those arrays only.
        let mut normalized=plans.clone();normalized[0]["bounds"][0]=json!(0);assert!(apply(&mut latent,&rgba,8,2,0,0,8,2,&boxes,&normalized,"rev","head",parent()["parentRasterSha256"].as_str().unwrap(),&Value::Null,&mut b).is_ok());
        Ok(())
    }
    #[test]fn local_reference_field_changes_only_exclusive_observed_cells_and_survives_wire_canonicalization()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let map=|values:Vec<f64>,b:&mut Budget<'_>|->Result<LocalMap>{
            let v=json!({"shape":[1,1,1,4],"values":values});let alpha=[1.;4];
            let moments=moments(&v,&alpha,4,1,b)?;LocalMap::read(&v,&alpha,4,1,moments,b)
        };
        let observed=vec![map(vec![0.,1.,2.,3.],&mut b)?,map(vec![3.,0.,2.,1.],&mut b)?];let crop=map(vec![10.,20.,30.,40.],&mut b)?;
        let boxes=vec![("A".to_owned(),[0.,0.,0.75,1.]),("B".to_owned(),[0.75,0.,1.,1.])];
        let reference=seal_local("A",&knowledge(),&parent(),&views(),boxes[0].1,vec![0.],&observed,&crop,"rev","head",&Value::Null,&mut b)?;
        assert_eq!(reference["schema"],LOCAL_PLAN);assert!(!reference["local"]["cells"].as_array().unwrap().is_empty());
        let mut plans=json!([reference]);let mut latent=json!({"shape":[1,1,1,4],"values":[10.,20.,30.,40.]});let mut rgba=vec![255u8;8*2*4];
        for y in 0..2{rgba[(y*8)*4+3]=0;rgba[(y*8+1)*4+3]=0;}
        let actual=apply(&mut latent,&rgba,8,2,0,0,8,2,&boxes,&plans,"rev","head",parent()["parentRasterSha256"].as_str().unwrap(),&Value::Null,&mut b)?;
        assert_eq!(latent["values"][0],10.);assert_eq!(latent["values"][3],40.);
        assert!(latent["values"][1].as_f64().unwrap()<20.&&latent["values"][2].as_f64().unwrap()<30.);
        assert_eq!(actual.local_cells,2);assert_eq!(actual.local_channels,2);
        plans[0]["bounds"][0]=json!(0);assert!(apply(&mut latent,&rgba,8,2,0,0,8,2,&boxes,&plans,"rev","head",parent()["parentRasterSha256"].as_str().unwrap(),&Value::Null,&mut b).is_ok());
        plans[0]["local"]["cells"][0]["delta"][0]=json!(100.);assert!(apply(&mut latent,&rgba,8,2,0,0,8,2,&boxes,&plans,"rev","head",parent()["parentRasterSha256"].as_str().unwrap(),&Value::Null,&mut b).is_err());
        Ok(())
    }

}
