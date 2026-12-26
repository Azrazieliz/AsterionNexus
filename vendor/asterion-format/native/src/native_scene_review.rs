// Evidence is the decoded raster, never the requested layout. A named part
// is grounded by a user swatch and a contiguous support, not its spelling.
use super::{Budget,Result,Value,json};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
pub(super) const FIXED_BYTES:u64=65536;
pub(super) const SCENE_PIXEL_BYTES:u64=128;
pub(super) const SCENE_ITEM_BYTES:u64=4096;
pub(super) const RASTER_PIXEL_BYTES:u64=32;
type Rgb=[f64;3];
fn distance(a:Rgb,z:Rgb)->f64{
    libm::sqrt((0..3).map(|k|(a[k]-z[k]).powi(2)).sum())
}
fn neighbours(i:usize,w:usize,h:usize)->[usize;4]{
    [if i%w>0{i-1}else{i},if i%w+1<w{i+1}else{i},
     if i>=w{i-w}else{i},if i+w<h*w{i+w}else{i}]
}
fn component(start:usize,seen:&mut [bool],w:usize,h:usize,allow:impl Fn(usize)->bool,b:&mut Budget<'_>)->Result<Vec<usize>>{
    let mut q=vec![start];seen[start]=true;
    let mut at=0;
    while at<q.len(){
        if at%1024==0{b.check()?;}
        for j in neighbours(q[at],w,h){
            if !seen[j]&&allow(j){seen[j]=true;q.push(j);}
        }
        at+=1;
    }
    Ok(q)
}
/// Keep the rich leave-one-region geometry witness as structured evidence.
/// Only actual scalar residuals may enter the comparison map; previously
/// treating the nested geometry object as a number made every K01 review fail.
fn identity_errors(identity:&Value,prefix:&str,errors:&mut BTreeMap<String,f64>)->Result<()> {
    for key in ["missingStableRegions","lostContacts","maxCenterDrift","excessColorDistance"]{
        // Missing style-relative color support cannot be represented as a
        // zero error or reward canonical recoloring. Different evidence
        // frontiers remain incomparable in the existing selection path.
        if key=="excessColorDistance"&&identity[key].is_null()&&identity["absoluteColorCompared"]==false{continue;}
        errors.insert(format!("{prefix}/{key}"),super::sample(&identity[key])?);
    }
    if identity["colorEvidenceScope"]=="exact-K04-relative-color-order"{
        let total=identity["relativeColorOrdersExpected"].as_u64().ok_or("E_TYPE: actual style-relative order scope")?;
        let observed=identity["relativeColorOrdersObserved"].as_u64().filter(|n|*n<=total).ok_or("E_EVIDENCE: actual style-relative observed orders")?;
        errors.insert(format!("{prefix}/relative-color-unresolved"),(total-observed)as f64);
    }
    let geometry=&identity["geometry"];
    if geometry.is_object(){
        errors.insert(format!("{prefix}/geometry-disagreements"),super::sample(&geometry["disagreements"])?);
        errors.insert(format!("{prefix}/geometry-unresolved"),geometry["nonReciprocalOrMissing"].as_array().ok_or("E_TYPE: Character geometry evidence")?.len()as f64);
    }
    Ok(())
}
/// A planned subject region must explicitly bind the K01 identity. Never
/// guess the left or right character because of selection order or colour.
pub(super) fn subject_bounds(scene:&Value,identity:&str,b:&mut Budget<'_>)->Result<Option<[f64;4]>>{
    let mut pending=vec![scene];let mut matches=Vec::new();
    while let Some(node)=pending.pop(){
        b.charge(1,0)?;
        if let Some(fields)=node.as_object(){
            let same=["characterIdentity","character","subject","identity"].iter().any(|key|node[*key].as_str()==Some(identity));
            if same{if let Some(bounds)=node["bounds"].as_array().filter(|v|v.len()==4){
                let Ok(a)=bounds.iter().map(|v|v.as_f64().ok_or("E_TYPE: subject bound")).collect::<std::result::Result<Vec<_>,_>>().and_then(|v|v.try_into().map_err(|_|"E_SHAPE: subject bound"))else{continue};
                let a:[f64;4]=a;
                if a.iter().all(|v|(0.0..=1.0).contains(v))&&a[0]<a[2]&&a[1]<a[3]&&!matches.contains(&a){matches.push(a);}
            }}
            // K03 artworkObservation regions may identify a subregion
            // of a Character (hair, sleeve, reflection). They are not a
            // second competing full-subject box.
            pending.extend(fields.iter().filter(|(key,_)|key.as_str()!="artworkObservation").map(|(_,value)|value));
        }else if let Some(rows)=node.as_array(){pending.extend(rows);}
    }
    Ok(if matches.len()==1{matches.pop()}else{None})
}
fn subject_audit(q:&Value,pixels:&[Rgb],rgba:&[u8],w:usize,h:usize,b:&mut Budget<'_>,errors:&mut BTreeMap<String,f64>)->Result<Value>{
    let Some(characters)=q["artworkConstruction"]["characters"].as_array()else{return Ok(Value::Null)};
    if characters.len()<2{return Ok(Value::Null)}
    let scene=&q["artworkConstruction"]["scene"];
    let mut boxes=Vec::new();
    for subject in characters{boxes.push(subject_bounds(scene,crate::operative::field(subject,"id")?,b)?);}
    let swatches=if super::subject_support::intersections(&boxes){
        super::theme_raster::subject_swatches(&q["artworkConstruction"],&q["knowledge"],b)?
    }else{Vec::new()};
    let mut observed=Vec::new();
    for (i,subject) in characters.iter().enumerate(){
        b.check()?;
        let identity=crate::operative::field(subject,"id")?;
        let Some(bounds)=boxes[i]else{observed.push(json!({"identity":identity,"state":"unlocalized"}));continue};
        if subject["appearance"].is_null(){observed.push(json!({"identity":identity,"state":"no-measured-appearance","bounds":bounds}));continue;}
        let support=super::subject_support::visible(identity,i,&boxes,&swatches,rgba,w,h,b)?.ok_or("E_INTEGRITY: bound subject disappeared")?;
        let [x,y,right,bottom]=support.bounds;let partial=support.mask.is_some();
        if partial{
            errors.insert(format!("identity/subject-{i}/unresolved-visible-support"),
                1.-support.visible_count()as f64/((right-x)*(bottom-y)).max(1)as f64);
        }
        if right-x<2||bottom-y<2||support.visible_count()==0{observed.push(json!({"identity":identity,"state":"unresolved-raster-support","bounds":bounds,
            "unassignedOverlapPixels":support.overlap-support.observed_overlap}));continue}
        let mut crop=Vec::with_capacity((right-x)*(bottom-y));
        for yy in y..bottom{b.check()?;crop.extend_from_slice(&pixels[yy*w+x..yy*w+right]);}
        let expected=crate::knowledge_appearance::audit_context_masked(&crop,right-x,bottom-y,&json!({"model":subject["appearance"],"strength":1}),&q["knowledge"],&q["artworkConstruction"],support.mask.as_deref(),b)?;
        if partial{
            // The unobserved part of an overlapping subject cannot vote
            // against identity, anatomy or canonical colour. Only actual
            // visible residuals and unresolved coverage enter selection.
            if let Some(residual)=expected["excessColorDistance"].as_f64(){
                errors.insert(format!("identity/subject-{i}/visible-color-residual"),residual);
            }
            if expected["colorEvidenceScope"]=="exact-K04-relative-color-order"{
                let seen=expected["relativeColorOrdersObserved"].as_u64().unwrap_or(0);
                errors.insert(format!("identity/subject-{i}/unresolved-relative-orders"),
                    expected["relativeColorOrdersExpected"].as_u64().unwrap_or(0).saturating_sub(seen)as f64);
            }
        }else{identity_errors(&expected,&format!("identity/subject-{i}"),errors)?;}
        // Every selected Character's appearance is a competing interpretation
        // of this same bounded observed region. Report ambiguity, never claim
        // that a colour correspondence proves canonical identity.
        let loss=|row:&Value|->Result<f64>{Ok(if partial{
            row["excessColorDistance"].as_f64().unwrap_or(0.)+row["geometry"]["disagreements"].as_f64().unwrap_or(0.)
        }else{super::sample(&row["missingStableRegions"])?+super::sample(&row["lostContacts"])?+
            row["excessColorDistance"].as_f64().unwrap_or(0.)+super::sample(&row["maxCenterDrift"])?})};
        let base=loss(&expected)?;let mut alternatives=Vec::new();let mut competing=false;
        for (j,other) in characters.iter().enumerate(){if i==j||other["appearance"].is_null(){continue}
            let competing_audit=crate::knowledge_appearance::audit_context_masked(&crop,right-x,bottom-y,&json!({"model":other["appearance"],"strength":1}),&q["knowledge"],&q["artworkConstruction"],support.mask.as_deref(),b)?;
            let residual=loss(&competing_audit)?;
            let comparable=expected["excessColorDistance"].is_null()==competing_audit["excessColorDistance"].is_null()&&
                expected["relativeColorOrdersObserved"]==competing_audit["relativeColorOrdersObserved"];
            competing|=!comparable||residual<=base;
            alternatives.push(json!({"identity":other["id"],"residual":residual,"comparableColorSupport":comparable}));
        }
        errors.insert(format!("identity/subject-{i}/competing-region"),if competing{1.}else{0.});
        observed.push(json!({"identity":identity,"bounds":bounds,"observed":expected,"alternatives":alternatives,
            "exclusiveVisiblePixels":support.exclusive,"observedOverlapPixels":support.observed_overlap,
            "unassignedOverlapPixels":support.overlap-support.observed_overlap,
            "state":if competing{"ambiguous-appearance"}else if partial{"partially-visible-appearance-observed"}else{"bounded-appearance-observed"},"canonicalIdentityProved":false}));
    }
    Ok(json!(observed))
}
pub(super) fn workspace(q:&Value)->Result<u64>{
    let dimension=|key:&str|q[key].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: scene resolution");
    let pixels=dimension("width")?.checked_mul(dimension("height")?).ok_or("E_LIMIT: scene extent")?;
    let parts=q["scene"]["parts"].as_array().ok_or("E_TYPE: scene parts")?.len()as u64;
    let links=q["scene"]["links"].as_array().ok_or("E_TYPE: scene links")?.len()as u64;
    // Includes both decoded originals, labels, connected-component queues,
    // scratch visitation, per-part observations and returned region records.
    let subjects=q["artworkConstruction"]["characters"].as_array().map_or(0,Vec::len);
    let appearance=q["knowledge"].as_array().is_some_and(|rows|rows.iter().any(|r|r["profile"]=="K01"));
    let theme=&q["artworkConstruction"]["themeRasterSource"];
    let theme_items=theme["regions"].as_array().map_or(0,Vec::len).checked_add(theme["relations"].as_array().map_or(0,Vec::len))
        .ok_or("E_LIMIT: Theme raster observation roster")? as u64;
    let pixel_bytes=SCENE_PIXEL_BYTES+(if subjects>0||appearance{96}else{0})+(if subjects>1{32}else{0})+(if theme.is_object(){40}else{0});
    pixels.checked_mul(pixel_bytes).and_then(|v|v.checked_add(parts.checked_add(links)?.checked_add(theme_items)?.checked_mul(SCENE_ITEM_BYTES)?))
        .and_then(|v|v.checked_add(FIXED_BYTES)).ok_or_else(||"E_LIMIT: complete scene review allocation".into())
}
pub(super) fn raster_workspace(q:&Value)->Result<u64>{
    let dimension=|key:&str|q[key].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: raster review resolution");
    dimension("width")?.checked_mul(dimension("height")?).and_then(|n|n.checked_mul(RASTER_PIXEL_BYTES))
        .and_then(|n|n.checked_add(FIXED_BYTES)).ok_or_else(||"E_LIMIT: exact raster review allocation".into())
}
fn regime_observation(q:&Value,actual:&[u8],w:usize,h:usize,coverage:&str,b:&mut Budget<'_>)->Result<Value>{
    let regime=match q.get("regime"){
        None=>"original-creation",Some(v)=>v.as_str().ok_or("E_TYPE: explicit artistic evaluation regime")?,
    };
    if !matches!(regime,"original-creation"|"reconstruction"|"selective-transformation"){
        return Err("E_TYPE: artistic evaluation regime".into())
    }
    if regime=="original-creation"{
        return Ok(json!({"kind":regime,"referenceFidelityUsed":false,
            "scope":"requested observed relationships, acquired identity and output differentiation",
            "artisticCriticism":"requires independently qualified or blinded observation"}));
    }
    let n=w.checked_mul(h).ok_or("E_LIMIT: reference image extent")?;
    let reference=super::bytes(q["referenceRgba"].as_str().ok_or("E_EVIDENCE: exact original raster required for this regime")?,n*4)?;
    let edit=if regime=="selective-transformation"{
        Some(super::bytes(q["editableMask"].as_str().ok_or("E_SCOPE: explicit editable pixel support required")?,n)?)
    }else{None};
    let mut mae=[0f64;4];let mut protected=0usize;let mut changed=0usize;let mut maximum=0f64;
    let mut edited_change=0.;let mut edited=0usize;let mut bounds=[w,h,0usize,0usize];
    for i in 0..n{
        if i%1024==0{b.check()?;}b.charge(32,0)?;
        let is_protected=edit.as_ref().is_none_or(|mask|mask[i]==0);let mut pixel=0f64;
        for c in 0..4{let error=actual[4*i+c].abs_diff(reference[4*i+c])as f64/255.;pixel=pixel.max(error);
            if is_protected{mae[c]+=error;}}
        if is_protected{protected+=1;maximum=maximum.max(pixel);if pixel>0.{changed+=1;
            bounds[0]=bounds[0].min(i%w);bounds[1]=bounds[1].min(i/w);bounds[2]=bounds[2].max(i%w+1);bounds[3]=bounds[3].max(i/w+1);}}
        else{edited+=1;edited_change+=pixel;}
    }
    if regime=="selective-transformation"&&coverage=="provided-raster"&&edited==0{
        return Err("E_SCOPE: selective transformation requires observed editable support".into())
    }
    let mut scales=Vec::new();let mut radius=1usize;
    while radius<w.max(h){
        let mut horizontal=0.;let mut vertical=0.;let mut horizontal_pairs=0usize;let mut vertical_pairs=0usize;
        for y in 0..h{b.check()?;for x in 0..w{
            let i=y*w+x;
            if edit.as_ref().is_some_and(|mask|mask[i]!=0){continue}
            for (dx,dy) in [(radius,0),(0,radius)]{
                let Some(xx)=x.checked_add(dx).filter(|v|*v<w)else{continue};
                let Some(yy)=y.checked_add(dy).filter(|v|*v<h)else{continue};let j=yy*w+xx;
                if edit.as_ref().is_some_and(|mask|mask[j]!=0){continue}
                b.charge(24,0)?;let mut error=0.;
                for c in 0..3{let a=actual[4*i+c]as f64-actual[4*j+c]as f64;
                    let r=reference[4*i+c]as f64-reference[4*j+c]as f64;error+=(a-r).abs()/765.;}
                if dx>0{horizontal+=error;horizontal_pairs+=1}else{vertical+=error;vertical_pairs+=1}
            }
        }}
        scales.push(json!({"radiusPixels":radius,"horizontalDifference":horizontal,"verticalDifference":vertical,
            "horizontalPairs":horizontal_pairs,"verticalPairs":vertical_pairs,"observedPairs":horizontal_pairs+vertical_pairs}));
        let Some(next)=radius.checked_mul(2)else{break};radius=next;
    }
    Ok(json!({"kind":regime,"referenceFidelityUsed":true,"protectedPixels":protected,"changedProtectedPixels":changed,
        "channelMAE":if protected>0{json!(mae.map(|v|v/protected as f64))}else{Value::Null},
        "maximumProtectedError":if protected>0{Some(maximum)}else{None},
        "protectedSupportObserved":protected>0,"editableSupportObserved":edited>0,"coverage":coverage,
        "actualWindowSha256":format!("{:x}",Sha256::digest(actual)),"referenceWindowSha256":format!("{:x}",Sha256::digest(&reference)),
        "editableMaskSha256":edit.as_ref().map(|mask|format!("{:x}",Sha256::digest(mask))),
        "changedProtectedBounds":if changed>0{json!(bounds)}else{Value::Null},
        "editablePixels":edited,"meanEditableChange":if edited>0{Some(edited_change/edited as f64)}else{None},
        "spatialDifferenceScales":scales,"scope":"aligned supplied raster preservation and within-observation finite differences",
        "requestedTransformationStatus":"requires-independent-observation","artisticExcellenceEstablished":false}))
}
/// Disjoint exact windows let the host observe every original pixel without
/// projecting a large source into one JSON envelope. Each result names only
/// its own support; the caller must establish disjoint complete coverage.
pub(super) fn inspect_raster(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    if !matches!(q["regime"].as_str(),Some("reconstruction"|"selective-transformation")){
        return Err("E_TYPE: exact raster preservation regime".into())
    }
    let maximum=usize::try_from(b.limits.memory_bytes/RASTER_PIXEL_BYTES)?;
    let (w,h)=(super::axis(&q["width"],maximum)?,super::axis(&q["height"],maximum)?);
    let n=w.checked_mul(h).filter(|n|*n<=maximum).ok_or("E_RESOURCE_EXHAUSTED: exact raster review extent")?;
    if raster_workspace(q)?>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact raster review workspace".into())}
    let window=&q["window"];
    let number=|key:&str|window[key].as_u64().ok_or("E_TYPE: exact raster window coordinates");
    let (x,y,cw,ch)=(number("x")?,number("y")?,number("canvasWidth")?,number("canvasHeight")?);
    if x.checked_add(w as u64).is_none_or(|end|end>cw)||y.checked_add(h as u64).is_none_or(|end|end>ch){
        return Err("E_SCOPE: exact raster window outside original frame".into())
    }
    for key in ["sourceSha256","referenceRasterSha256"]{
        if q[key].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|c|c.is_ascii_hexdigit())||v.bytes().all(|c|c==b'0')){
            return Err("E_EVIDENCE: exact original and decoded reference identity required".into())
        }
    }
    let actual=super::bytes(q["rgba"].as_str().ok_or("E_TYPE: exact raster pixels")?,n.checked_mul(4).ok_or("E_LIMIT: exact raster pixels")?)?;
    let mut observation=regime_observation(q,&actual,w,h,"exact-window",b)?;
    observation["window"]=window.clone();observation["observedResolution"]=json!([w,h]);
    observation["sourceSha256"]=q["sourceSha256"].clone();observation["referenceRasterSha256"]=q["referenceRasterSha256"].clone();
    Ok(json!({"regime":observation,"qualityAccepted":false}))
}
pub(super) fn inspect(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let maximum=usize::try_from(b.limits.memory_bytes/SCENE_PIXEL_BYTES)?;
    let (w,h)=(super::axis(&q["width"],maximum)?,super::axis(&q["height"],maximum)?);
    let n=w.checked_mul(h).filter(|n|*n<=maximum).ok_or("E_RESOURCE_EXHAUSTED: scene original-resolution workspace")?;
    let bytes=super::bytes(q["rgba"].as_str().ok_or("E_TYPE: scene pixels")?,n.checked_mul(4).ok_or("E_LIMIT: scene pixels")?)?;
    let nodes=q["scene"]["parts"].as_array().ok_or("E_TYPE: scene parts")?;
    let links=q["scene"]["links"].as_array().ok_or("E_TYPE: scene links")?;
    if workspace(q)?>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: complete scene review workspace".into())}
    let mut colors=Vec::<Rgb>::new();
    for node in nodes{
        let rgb=super::bytes(node["rgb"].as_str().ok_or("E_TYPE: scene swatch")?,3)?;
        let c=std::array::from_fn(|k|rgb[k]as f64/255.);
        b.charge((colors.len()as u64).checked_mul(32).ok_or("E_LIMIT: scene color correspondences")?,0)?;
        if colors.iter().any(|&a|distance(a,c)<0.12){return Err("E_AMBIGUOUS: close scene swatches".into())}
        colors.push(c);
    }
    let work=(nodes.len()as u64).checked_mul(256).and_then(|v|v.checked_add((links.len()as u64).checked_mul(32)?))
        .and_then(|v|v.checked_add(512)).and_then(|v|v.checked_mul(n as u64)).ok_or("E_LIMIT: scene review work")?;
    b.charge(work,0)?;
    let pixels=bytes.chunks_exact(4).map(|p|{
        let a=p[3]as f64/255.;
        std::array::from_fn(|k|a*p[k]as f64/255.+(1.-a)*0.5)
    }).collect::<Vec<Rgb>>();
    let none=nodes.len();
    let mut labels=vec![none;n];let mut edge=vec![0.;n];
    let mut energy=[0.;3];let mut mirror=0.;let mut clipping=0;
    let mut cells=[[0.;3];16];
    for (i,&p) in pixels.iter().enumerate(){
        if i%1024==0{b.check()?}
        let (x,y)=(i%w,i/w);
        if bytes[4*i+3]<128{continue}
        let mut best=0.28;
        for (k,&c) in colors.iter().enumerate(){
            let d=distance(p,c);
            if d<best{labels[i]=k;best=d;}
        }
        if p.iter().any(|&x|x==0.||x==1.){clipping+=1;}
        mirror+=distance(p,pixels[y*w+w-1-x]);
        for (k,r) in [1,(w.min(h)/12).max(2),(w.min(h)/4).max(3)].into_iter().enumerate(){
            let d=(distance(p,pixels[y*w+(x+r).min(w-1)])+distance(p,pixels[(y+r).min(h-1)*w+x]))*0.5;
            if k==0{edge[i]=d;}
            energy[k]+=d;
            cells[4*(y*4/h)+x*4/w][k]+=d;
        }
    }
    let mut seen=vec![false;n];let mut mass=vec![0usize;none];
    let mut main=vec![Vec::<usize>::new();none];let mut second=vec![0usize;none];
    for i in 0..n{
        let k=labels[i];if k==none||seen[i]{continue}
        let mut part=component(i,&mut seen,w,h,|j|labels[j]==k,b)?;
        mass[k]+=part.len();
        if part.len()>main[k].len(){std::mem::swap(&mut main[k],&mut part);}
        second[k]=second[k].max(part.len());
    }
    let mut owner=vec![none;n];
    for (k,v) in main.iter().enumerate(){for &i in v{owner[i]=k;}}
    let mut centers=vec![[0.;2];none];let mut contacts=BTreeSet::new();
    let mut apertures=BTreeSet::new();let mut focal=vec![0.;none];
    let mut observed=Vec::new();let mut errors=BTreeMap::new();
    let mut uncertain=Vec::new();
    for (k,part) in main.iter().enumerate(){
        b.check()?;
        let m=part.len()as f64;
        let present=part.len()>=(n/500).max(3);
        errors.insert(format!("absent/{k}"),if present{0.}else{1.});
        if !present{observed.push(Value::Null);continue}
        if second[k]*2>=part.len(){uncertain.push(k);}
        let mut lo=[w,h];let mut hi=[0usize;2];let mut chroma=0.;
        for &i in part{
            let xy=[i%w,i/w];
            for t in 0..2{
                centers[k][t]+=(xy[t]as f64+0.5)/m/[w,h][t]as f64;
                lo[t]=lo[t].min(xy[t]);hi[t]=hi[t].max(xy[t]);
            }
            chroma+=distance(pixels[i],colors[k])/m;
            focal[k]+=edge[i]/libm::sqrt(m);
            for j in neighbours(i,w,h){
                if owner[j]!=none&&owner[j]!=k{contacts.insert((k,owner[j]));}
            }
        }
        let mut holes=0;
        seen.fill(false);
        for i in 0..n{
            if seen[i]||owner[i]==k{continue}
            let region=component(i,&mut seen,w,h,|j|owner[j]!=k,b)?;
            if region.len()>=2&&region.iter().all(|&j|j%w>0&&j%w+1<w&&j>=w&&j+w<n){
                holes+=1;
                for j in region{if owner[j]!=none{apertures.insert((owner[j],k));}}
            }
        }
        let ratio=(hi[0]-lo[0]+1)as f64/(hi[1]-lo[1]+1)as f64;
        let shape=match nodes[k]["shape"].as_str(){
            Some("tall")=>(ratio-0.8).max(0.),Some("wide")=>(1.25-ratio).max(0.),
            Some("ring")=>if holes>0{0.}else{1.},
            Some("solid")=>holes as f64,Some("any")=>0.,_=>return Err("E_TYPE: scene morphology".into())
        };
        errors.insert(format!("shape/{k}"),shape);
        errors.insert(format!("swatch/{k}"),chroma);
        errors.insert(format!("fragmentation/{k}"),1.-m/mass[k]as f64);
        observed.push(json!({"center":centers[k],"box":[lo,hi],"area":m/n as f64,"holes":holes,"focus":focal[k]}));
    }
    let mut means=vec![[0f64;3];none];
    for (k,part) in main.iter().enumerate(){
        for &i in part{for c in 0..3{means[k][c]+=pixels[i][c]/part.len()as f64;}}
    }
    // Compare opposing chromatic directions after separating achromatic
    // energy. A neutral patch cannot satisfy a complementary palette.
    let opponent=|k:usize|{
        let [r,g,b]=means[k];
        [r-g,(r+g-2.*b)/libm::sqrt(3.)]
    };
    let mut chains=0;
    for (k,link) in links.iter().enumerate(){
        let index=|t:usize|link[t].as_u64().filter(|i|*i<none as u64).map(|v|v as usize).ok_or("E_RANGE: scene endpoint");
        let (a,z)=(index(0)?,index(2)?);
        if a==z{return Err("E_CONFLICT: self relation".into())}
        let binary=|ok:bool|if ok{0.}else{1.};
        let loss=if observed[a].is_null()||observed[z].is_null(){1.}else{match link[1].as_str(){
            Some("left")=>(centers[a][0]+0.08-centers[z][0]).max(0.),
            Some("above")=>(centers[a][1]+0.08-centers[z][1]).max(0.),
            Some("touch")=>binary(contacts.contains(&(a,z))),
            Some("inside")=>binary(apertures.contains(&(a,z))),
            Some("focus")=>(1.2*focal[z]+0.01-focal[a]).max(0.),
            Some("larger")=>(1.1-main[a].len()as f64/main[z].len()as f64).max(0.),
            Some("complement")=>{
                let [r,s]=opponent(a);let [u,v]=opponent(z);
                let aa=r*r+s*s;let zz=u*u+v*v;
                if aa.min(zz)<0.012{1.}else{(0.75+(r*u+s*v)/libm::sqrt(aa*zz)).max(0.)}
            },
            Some("path")=>{
                let t=index(3)?;
                if a==t||z==t||observed[t].is_null(){1.}else{
                    // A distinct intermediate fixation must project inside
                    // the route, with an ordered fall in local edge energy.
                    let dx=centers[t][0]-centers[a][0];let dy=centers[t][1]-centers[a][1];
                    let ux=centers[z][0]-centers[a][0];let uy=centers[z][1]-centers[a][1];
                    let len=dx*dx+dy*dy;
                    if len<0.0225{1.}else{
                        let p=(ux*dx+uy*dy)/len;
                        let side=(ux*dy-uy*dx).abs()/len;
                        let fall=|x:usize,y:usize|(1.1*focal[y]+0.01-focal[x]).max(0.)/(0.1+focal[y]);
                        (0.25-p).max(0.).max((p-0.75).max(0.)).max((side-0.28).max(0.))
                            .max(fall(a,z)).max(fall(z,t))
                    }
                }
            },
            Some("hinge")=>{
                let t=index(3)?;
                if a==t||z==t||observed[t].is_null()||!contacts.contains(&(a,z))||!contacts.contains(&(z,t)){1.}else{
                    let limb=|i:usize|[centers[i][0]-centers[z][0],centers[i][1]-centers[z][1]];
                    let [x,y]=limb(a);let [u,v]=limb(t);
                    let d=x*x+y*y;let e=u*u+v*v;
                    if d.min(e)<0.0016{1.}else{
                        // Connected arms, broadly comparable lengths and
                        // separated directions. No anatomical inference.
                        ((x*u+y*v)/libm::sqrt(d*e)-0.65).max(0.).max((0.16-d.min(e)/d.max(e)).max(0.))
                    }
                }
            },
            Some("bridge")=>{
                let t=index(3)?;
                if a==t||z==t||observed[t].is_null(){1.}else{
                    let ok=contacts.contains(&(a,z))&&contacts.contains(&(z,t))&&!contacts.contains(&(a,t));
                    if ok{chains+=1;}binary(ok)
                }
            },
            _=>return Err("E_TYPE: unsupported relationship".into())
        }};
        errors.insert(format!("relation/{k}"),loss);
    }
    let mut differentiation=Vec::new();
    if let Some(parent)=q.get("compare"){
        let parts=parent["parts"].as_array().filter(|v|v.len()==none).ok_or("E_SHAPE: alternative layout")?;
        for (k,item) in parts.iter().enumerate(){
            if item.is_null()||observed[k].is_null(){continue}
            let dx=centers[k][0]-super::sample(&item["center"][0])?;
            let dy=centers[k][1]-super::sample(&item["center"][1])?;
            let change=(main[k].len()as f64/n as f64-super::sample(&item["area"])?).abs();
            let topology=item["holes"]!=observed[k]["holes"];
            if dx*dx+dy*dy>0.0064||change>0.04||topology{
                differentiation.push(json!({"part":k,"travel":libm::sqrt(dx*dx+dy*dy),"areaChange":change,"apertureChange":topology}));
            }
        }
    }
    let mut identity=Value::Null;
    if let Some(row)=q["knowledge"].as_array().and_then(|a|a.iter().find(|r|r["profile"]=="K01"))
        .filter(|_|q["artworkConstruction"]["characters"].as_array().is_none_or(|rows|rows.len()<2)){
        identity=crate::knowledge_appearance::audit_context(&pixels,w,h,row,&q["knowledge"],&q["artworkConstruction"],b)?;
        identity_errors(&identity,"identity",&mut errors)?;
    }
    let subjects=subject_audit(q,&pixels,&bytes,w,h,b,&mut errors)?;
    let theme_observation=super::theme_raster::observe(&q["artworkConstruction"],&q["knowledge"],&pixels,&edge,&bytes,w,h,&mut errors,b)?;
    let hierarchy=cells.iter().map(|v|(v[0]/energy[0].max(1e-8)-v[2]/energy[2].max(1e-8)).abs()).sum::<f64>()*0.5;
    let sampling=q.get("observationSampling").map(|v|v.as_str().ok_or("E_TYPE: canvas observation sampling")).transpose()?;
    let coverage=match sampling{
        None|Some("original-pixels")=>"provided-raster",
        Some("bilinear-projection")=>{
            let source=q["sourceResolution"].as_array().filter(|v|v.len()==2&&v.iter().all(|n|n.as_u64().is_some_and(|n|n>0)))
                .ok_or("E_SHAPE: projected observation source resolution")?;
            if source[0]==json!(w)&&source[1]==json!(h){return Err("E_SCOPE: unchanged resolution is an original-pixel observation".into())}
            "projected-raster"
        },_=>return Err("E_TYPE: canvas observation sampling".into()),
    };
    let regime=regime_observation(q,&bytes,w,h,coverage,b)?;
    let mut corrections=Vec::new();
    for (k,part) in observed.iter().enumerate(){
        let mut causes=Vec::new();
        for field in ["absent","shape","fragmentation"]{let name=format!("{field}/{k}");
            if let Some(loss)=errors.get(&name).filter(|loss|**loss>0.){causes.push(json!({"measurement":name,"loss":loss}));}}

        if !causes.is_empty(){corrections.push(json!({"part":k,"box":part["box"],"causes":causes,
            "scope":if part.is_null(){"unlocalized-missing-support"}else{"observed-regional-support"}}));}
    }
    Ok(json!({"layoutDifferences":differentiation,"errors":errors,"parts":observed,"ambiguous":uncertain,"identity":identity,"subjectObservations":subjects,"themeObservation":theme_observation,
        "bridges":chains,"contacts":contacts,"scales":energy.map(|v|v/n as f64),
        "detailRedistribution":hierarchy,"mirrorDifference":mirror/n as f64,"regime":regime,
        "correctionRegions":corrections,"observedResolution":[w,h],
        "scaleRadiiPixels":[1,(w.min(h)/12).max(2),(w.min(h)/4).max(3)],
        "saturationBoundary":clipping as f64/n as f64,"qualityAccepted":false}))
}

#[cfg(test)]
mod e01_identity_observation_fixtures {
    use super::*;
    #[test]
    fn style_relative_review_never_rewards_missing_color_evidence() -> Result<()> {
        let identity=json!({"missingStableRegions":1,"lostContacts":2,"maxCenterDrift":0.05,"excessColorDistance":null,
            "absoluteColorCompared":false,"colorEvidenceScope":"exact-K04-relative-color-order","relativeColorOrdersExpected":6,"relativeColorOrdersObserved":0});
        let mut errors=BTreeMap::new();identity_errors(&identity,"identity",&mut errors)?;
        assert!(!errors.contains_key("identity/excessColorDistance"));
        assert_eq!(errors["identity/relative-color-unresolved"],6.);
        let mut seen=identity;seen["excessColorDistance"]=json!(0.02);seen["relativeColorOrdersObserved"]=json!(3);
        let mut errors=BTreeMap::new();identity_errors(&seen,"identity",&mut errors)?;
        assert_eq!(errors["identity/excessColorDistance"],0.02);assert_eq!(errors["identity/relative-color-unresolved"],3.);
        Ok(())
    }
    #[test]
    fn structured_geometry_is_retained_and_scalar_residuals_are_independent() -> Result<()> {
        let identity=json!({"missingStableRegions":1,"lostContacts":2,"maxCenterDrift":0.05,"excessColorDistance":0.01,
            "geometry":{"disagreements":1,"nonReciprocalOrMissing":[0,3],"trials":[{"region":2,"state":"ambiguous"}]}});
        let mut errors=BTreeMap::new();identity_errors(&identity,"identity",&mut errors)?;
        assert_eq!(errors["identity/geometry-unresolved"],2.);
        assert_eq!(errors["identity/geometry-disagreements"],1.);
        assert!(!errors.contains_key("identity/geometry"));
        Ok(())
    }
}

#[cfg(test)]mod subject_overlap_tests{
    use super::*;
    #[test]fn actual_partial_subject_audit_does_not_penalize_unobserved_identity_regions()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1_000_000_000,..Default::default()},&cancel);
        let teaching=(0..1024).map(|i|if (6..12).contains(&(i%32))&&(8..20).contains(&(i/32)){[0.8,0.2,0.2]}
            else if (20..26).contains(&(i%32))&&(8..20).contains(&(i/32)){[0.2,0.2,0.8]}else{[0.45;3]}).collect::<Vec<_>>();
        let (a,_)=crate::knowledge_appearance::construct("CH1",&[teaching.clone(),teaching.clone(),teaching.clone()],&mut b)?;
        let (z,_)=crate::knowledge_appearance::construct("CH2",&[teaching.clone(),teaching.clone(),teaching],&mut b)?;
        let q=json!({"artworkConstruction":{"characters":[{"id":"CH1","appearance":a},{"id":"CH2","appearance":z}],
            "scene":{"subjects":[{"characterIdentity":"CH1","bounds":[0.,0.,0.75,1.]},{"characterIdentity":"CH2","bounds":[0.25,0.,1.,1.]}],
                "artworkObservation":{"regions":[{"characterIdentity":"CH1","bounds":[0.1,0.2,0.3,0.4]}]}}}});
        let (w,h)=(32,32);let rgba=(0..w*h).flat_map(|i|if i%w<16{[120,35,45,255]}else{[50,55,180,255]}).collect::<Vec<_>>();
        let pixels=rgba.chunks_exact(4).map(|c|std::array::from_fn(|i|f64::from(c[i])/255.)).collect::<Vec<_>>();
        let mut errors=BTreeMap::new();let out=subject_audit(&q,&pixels,&rgba,w,h,&mut b,&mut errors)?;
        for row in out.as_array().unwrap(){
            assert_eq!(row["exclusiveVisiblePixels"],8*h);assert_eq!(row["observedOverlapPixels"],0);
            assert_eq!(row["unassignedOverlapPixels"],16*h);
            assert_eq!(row["observed"]["observationScope"],"partially-visible-subject");assert_eq!(row["canonicalIdentityProved"],false);
        }
        assert!(!errors.keys().any(|key|key.contains("missingStableRegions")||key.contains("lostContacts")));
        assert!(errors.keys().any(|key|key.contains("unresolved-visible-support")));
        Ok(())
    }
}
