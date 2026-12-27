//! Spatial incidence of exact acquired local appearance pages. Typed labels
//! and global/cross-subject pages remain unchanged. Authored regions and
//! independently qualified candidate support are exclusive; unplaced
//! appearance remains contextual outside already supported regions.
use super::{Budget,Result,Value,scene_review,global_reference};
use serde_json::json;
use std::collections::BTreeMap;
use sha2::{Digest,Sha256};
pub(super) const SCHEMA:&str="asterion.artwork-local-appearance-pages/1";
pub(super) const HYBRID:&str="asterion.artwork-hybrid-subject-context/1";
pub(super) const AREA_PROJECTION:&str="asterion.artwork-localizer-area-projection/1";
pub(super) const FOUNDATION:&str="asterion.artwork-foundation-subject-pages/1";
/// The source-free authored arrangement is conditioned in the same crop
/// which will actually become the visible output, never a guessed fit.
pub(super) fn foundation_crop(raw:&Value,canvas:[usize;2])->Result<[usize;4]>{
    let [cw,ch]=canvas;
    if raw["schema"]!=FOUNDATION||raw["frame"]!=json!(canvas)||raw.as_object().is_none_or(|r|r.len()!=4){return Err("E_EVIDENCE: exact authored Foundation scope frame".into());}
    let [tw,th]:[usize;2]=serde_json::from_value(raw["target"].clone())?;
    let crop:[usize;4]=serde_json::from_value(raw["crop"].clone())?;
    if [tw,th,cw,ch].contains(&0){return Err("E_FRAME: exact Foundation scope target".into());}
    // Same center-first aspect-preserving crop as the ordinary host's
    // Foundation candidate. Other ordinary candidate crops remain free.
    let ratio=(cw as u128)*(th as u128);let other=(ch as u128)*(tw as u128);
    let w=if ratio>other{usize::try_from(((ch as u128)*(tw as u128)/(th as u128)).max(1).min(cw as u128))?}else{cw};
    let h=if ratio<other{usize::try_from(((cw as u128)*(th as u128)/(tw as u128)).max(1).min(ch as u128))?}else{ch};
    if crop!=[(cw-w)/2,(ch-h)/2,w,h]{return Err("E_EVIDENCE: actual center-pinned Foundation crop differs".into());}
    Ok(crop)
}
fn crop_bounds(bounds:[f64;4],crop:[usize;4],canvas:[usize;2])->[f64;4]{
    let [x,y,w,h]=crop;let[cw,ch]=canvas;
    [(x as f64+bounds[0]*w as f64)/cw as f64,(y as f64+bounds[1]*h as f64)/ch as f64,
     (x as f64+bounds[2]*w as f64)/cw as f64,(y as f64+bounds[3]*h as f64)/ch as f64]
}
/// Exact area outside the union of protected authored rectangles. Used for
/// both authored exclusive support and candidate-localized residuals.
fn uncovered_area(cell:[f64;4],others:&[[f64;4]],b:&mut Budget<'_>)->Result<f64>{
    if cell[0]>=cell[2]||cell[1]>=cell[3]{return Ok(0.);}
    b.charge((others.len()as u64).checked_mul(12).ok_or("E_LIMIT: actual competing appearance scope")?+1,0)?;
    let overlaps=others.iter().filter_map(|v|{
        let z=[cell[0].max(v[0]),cell[1].max(v[1]),cell[2].min(v[2]),cell[3].min(v[3])];
        (z[0]<z[2]&&z[1]<z[3]).then_some(z)
    }).collect::<Vec<_>>();
    let mut removed=0.;
    if !overlaps.is_empty(){
        let mut xs=overlaps.iter().flat_map(|v|[v[0],v[2]]).collect::<Vec<_>>();
        xs.sort_by(f64::total_cmp);xs.dedup();
        for pair in xs.windows(2){
            b.charge((overlaps.len()as u64).checked_mul((overlaps.len().max(1).ilog2()as u64+8)*4).ok_or("E_LIMIT: actual appearance overlap union")?,0)?;
            let mut ys=overlaps.iter().filter(|r|r[0]<pair[1]&&r[2]>pair[0]).map(|r|[r[1],r[3]]).collect::<Vec<_>>();
            ys.sort_by(|a,z|a[0].total_cmp(&z[0]));
            let mut length=0.;let mut edge=cell[1];
            for [a,z] in ys{length+=(z-a.max(edge)).max(0.);edge=edge.max(z);}
            removed+=(pair[1]-pair[0])*length;
        }
    }
    Ok(((cell[2]-cell[0])*(cell[3]-cell[1])-removed).max(0.))
}
fn pixel_bounds(a:[f64;4],canvas:[usize;2])->[f64;4]{
    [a[0]*canvas[0]as f64,a[1]*canvas[1]as f64,a[2]*canvas[0]as f64,a[3]*canvas[1]as f64]
}
fn mask(bounds:[f64;4],competing:&[[f64;4]],window:[usize;4],canvas:[usize;2],grid:[usize;2],b:&mut Budget<'_>)->Result<Vec<f32>>{
    let [x,y,w,h]=window;let [cw,ch]=canvas;let [lw,lh]=grid;
    if [w,h,cw,ch,lw,lh].contains(&0)||x>=cw||y>=ch||bounds.iter().any(|v|!v.is_finite()||!(0.0..=1.).contains(v))||bounds[0]>=bounds[2]||bounds[1]>=bounds[3]{
        return Err("E_SHAPE: actual authored appearance aperture".into());
    }
    let area=lw.checked_mul(lh).ok_or("E_LIMIT: actual appearance aperture plane")?;
    let dx=w as f64/lw as f64;let dy=h as f64/lh as f64;
    let r=pixel_bounds(bounds,canvas);
    let others=competing.iter().map(|a|pixel_bounds(*a,canvas)).collect::<Vec<_>>();
    let mut out=Vec::with_capacity(area);
    for j in 0..lh{
        b.charge((lw as u64).checked_mul(20).ok_or("E_LIMIT: actual appearance aperture work")?+1,0)?;
        let top=y as f64+j as f64*dy;let bottom=top+dy;
        for i in 0..lw{
            let left=x as f64+i as f64*dx;let right=left+dx;
            let cell=[left.max(r[0]),top.max(r[1]),right.min(r[2]).min(cw as f64),bottom.min(r[3]).min(ch as f64)];
            let exclusive=uncovered_area(cell,&others,b)?;
            out.push((exclusive/(dx*dy)).clamp(0.,1.)as f32);
        }
    }
    Ok(out)
}
/// Use just the explicit, unique authored apertures. Duplicate selected
/// identities are ambiguous and cannot silently be treated as distinct.
pub(super) fn authored_apertures(construction:&Value,b:&mut Budget<'_>)->Result<(Vec<Option<[f64;4]>>,bool)>{
    let actual=construction["characters"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    let mut unique=std::collections::BTreeSet::<&str>::new();let mut bounds=Vec::with_capacity(actual.len());
    let mut distinct=true;
    for row in actual{
        let id=row["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual appearance subject identity")?;
        if !unique.insert(id){distinct=false;}
        bounds.push(scene_review::subject_bounds(&construction["scene"],id,b)?);
    }
    if !distinct{bounds.fill(None);}
    Ok((bounds,distinct))
}
/// Erase predictions for already authored identities and wholly enclosed
/// authored cells; any fractional boundary is clipped exactly again when
/// projecting support into each local render window. No authored geometry
/// is synthesized from a learned mask.
pub(super) fn protect_candidate_support(support:&mut Value,bounds:&[Option<[f64;4]>],canvas:[usize;2],grid:[usize;2],b:&mut Budget<'_>)->Result<()>{
    let has_authored=bounds.iter().any(Option::is_some);
    if !has_authored&&support.get("projectionFrame").is_none(){return Ok(());}
    let [lw,lh]=grid;
    if support["grid"]!=json!(grid){return Err("E_SHAPE: actual protected localizer grid".into());}
    let protected=bounds.iter().flatten().map(|v|pixel_bounds(*v,canvas)).collect::<Vec<_>>();
    let geometry=TentativeGrid::parse(support,canvas)?.geometry(canvas);
    let [ox,oy,sx,sy]=geometry;
    let cells=support["cells"].as_array_mut().filter(|v|lw.checked_mul(lh)==Some(v.len())).ok_or("E_SHAPE: exact candidate support grid")?;
    for (i,cell) in cells.iter_mut().enumerate(){
        b.check()?;
        if let Some(index)=cell.as_u64().and_then(|v|usize::try_from(v).ok()){
            if index>=bounds.len(){return Err("E_EVIDENCE: actual tentative subject index".into());}
            let x=i%lw;let y=i/lw;
            let rect=[(ox+x as f64*sx).max(0.),(oy+y as f64*sy).max(0.),
                (ox+(x+1)as f64*sx).min(canvas[0]as f64),(oy+(y+1)as f64*sy).min(canvas[1]as f64)];
            if bounds[index].is_some()||uncovered_area(rect,&protected,b)?==0.{*cell=Value::Null;}
        }
    }
    if has_authored{support["hybridAuthoredApertures"]=json!(bounds);}
    Ok(())
}
pub(super) fn route(pages:Vec<Value>,construction:&Value,window:[usize;4],canvas:[usize;2],grid:[usize;2],hybrid:bool,b:&mut Budget<'_>)->Result<(Vec<Value>,Value,Value)>{
    route_mode(pages,construction,window,canvas,grid,None,None,hybrid,b)
}
pub(super) fn route_foundation(pages:Vec<Value>,construction:&Value,window:[usize;4],canvas:[usize;2],grid:[usize;2],raw:&Value,hybrid:bool,b:&mut Budget<'_>)->Result<(Vec<Value>,Value,Value)>{
    let crop=foundation_crop(raw,canvas)?;let (pages,weights,mut proof)=route_mode(pages,construction,window,canvas,grid,Some(crop),None,hybrid,b)?;
    proof["schema"]=json!(FOUNDATION);proof["frameBinding"]=raw.clone();proof["sourceFreeVelocity"]=json!(true);Ok((pages,weights,proof))
}
/// Tentative identity mask over a real generated candidate, never a
/// synthetic scene position or a substitute for an authored aperture.
pub(super) fn route_tentative(pages:Vec<Value>,construction:&Value,window:[usize;4],canvas:[usize;2],grid:[usize;2],support:&Value,hybrid:bool,b:&mut Budget<'_>)->Result<(Vec<Value>,Value,Value)>{
    let mut unsigned=support.clone();let digest=support["digest"].as_str().ok_or("E_EVIDENCE: actual tentative support identity")?;
    unsigned.as_object_mut().ok_or("E_EVIDENCE: actual tentative support")?.remove("digest");
    if support["schema"]!="asterion.artwork-tentative-subject-support/1"||support["canvas"]!=json!(canvas)||support["authoredBounds"]!=false||
        support["claimsCanonicalTruth"]!=false||support["backgroundAccuracyEstablished"]!=false||digest!=crate::operative::digest_metered("artwork-tentative-subject-support/1",&unsigned,&mut |n|b.charge(n,0))?{
        return Err("E_EVIDENCE: exact candidate-localizer evidence".into());
    }
    route_mode(pages,construction,window,canvas,grid,None,Some(support),hybrid,b)
}
struct TentativeGrid<'a>{
    width:usize,height:usize,cells:&'a [Value],
    frame:Option<([usize;2],[usize;4])>,
}
impl<'a> TentativeGrid<'a>{
    fn parse(support:&'a Value,canvas:[usize;2])->Result<Self>{
        let [width,height]:[usize;2]=serde_json::from_value(support["grid"].clone())?;
        let cells=support["cells"].as_array().filter(|v|width.checked_mul(height)==Some(v.len())).ok_or("E_SHAPE: exact tentative subject support grid")?;
        let count=support["identities"].as_array().ok_or("E_EVIDENCE: actual tentative subject identities")?.len();
        if [width,height].contains(&0)||cells.iter().any(|v|!v.is_null()&&v.as_u64().is_none_or(|j|j>=count as u64)){
            return Err("E_EVIDENCE: actual tentative subject labels".into());
        }
        let frame=if let Some(row)=support.get("projectionFrame"){
            if row["schema"]!=AREA_PROJECTION{return Err("E_EVIDENCE: exact area-localizer projection schema".into());}
            let resolution:[usize;2]=serde_json::from_value(row["resolution"].clone())?;
            let [u,v]=resolution;
            let fitted:[usize;4]=serde_json::from_value(row["fitted"].clone())?;
            if u%width!=0||v%height!=0||fitted!=global_reference::fit(canvas[0],canvas[1],u,v)?||
                fitted[2]>canvas[0]||fitted[3]>canvas[1]{
                return Err("E_EVIDENCE: exact non-enlarging localizer aspect placement".into());
            }
            Some((resolution,fitted))
        }else{None};
        Ok(Self{width,height,cells,frame})
    }
    /// Inverse area-projection coordinates, before any canvas window clipping.
    /// Letterbox cells have no independent support outside the real canvas.
    fn geometry(&self,canvas:[usize;2])->[f64;4]{
        let [cw,ch]=canvas;
        if let Some(([u,v],[left,top,fw,fh]))=self.frame{
            let ax=cw as f64/fw as f64;let ay=ch as f64/fh as f64;
            [-(left as f64)*ax,-(top as f64)*ay,u as f64*ax/self.width as f64,v as f64*ay/self.height as f64]
        }else{
            [0.,0.,cw as f64/self.width as f64,ch as f64/self.height as f64]
        }
    }
    fn covers(&self,index:usize)->bool{self.cells.iter().any(|v|v.as_u64()==Some(index as u64))}
    /// target=None means unassigned residual, shared by unresolved pages but
    /// never evidence of a particular individual's presence. Exact intersection
    /// with authored rectangles is measured *before* latent-cell averaging.
    fn mask(&self,target:Option<usize>,protected:&[[f64;4]],window:[usize;4],canvas:[usize;2],grid:[usize;2],b:&mut Budget<'_>)->Result<Vec<f32>>{
        let [x,y,w,h]=window;let [cw,ch]=canvas;let [lw,lh]=grid;
        if [w,h,cw,ch,lw,lh].contains(&0){return Err("E_SHAPE: actual tentative local feature grid".into());}
        let (sw,sh)=(self.width,self.height);
        let [ox,oy,sx,sy]=self.geometry(canvas);let dx=w as f64/lw as f64;let dy=h as f64/lh as f64;
        let others=protected.iter().map(|v|pixel_bounds(*v,canvas)).collect::<Vec<_>>();
        let mut out=Vec::with_capacity(lw.checked_mul(lh).ok_or("E_LIMIT: tentative mask grid")?);
        for j in 0..lh{b.check()?;for i in 0..lw{
            let left=x as f64+i as f64*dx;let right=(left+dx).min(cw as f64);
            let top=y as f64+j as f64*dy;let bottom=(top+dy).min(ch as f64);
            let mut observed=0.;
            for yy in (((top-oy)/sy).floor()as usize).min(sh)..(((bottom-oy)/sy).ceil()as usize).min(sh){
                for xx in (((left-ox)/sx).floor()as usize).min(sw)..(((right-ox)/sx).ceil()as usize).min(sw){b.charge(12,0)?;
                    let cell=&self.cells[yy*sw+xx];
                    if !target.map_or(cell.is_null(),|index|cell.as_u64()==Some(index as u64)){continue;}
                    observed+=uncovered_area([left.max(ox+xx as f64*sx),top.max(oy+yy as f64*sy),right.min(ox+(xx+1)as f64*sx),bottom.min(oy+(yy+1)as f64*sy)],&others,b)?;
                }
            }
            out.push((observed/(dx*dy)).clamp(0.,1.)as f32);
        }}Ok(out)
    }
}
fn route_mode(pages:Vec<Value>,construction:&Value,window:[usize;4],canvas:[usize;2],grid:[usize;2],crop:Option<[usize;4]>,tentative:Option<&Value>,hybrid:bool,b:&mut Budget<'_>)->Result<(Vec<Value>,Value,Value)>{
    let actual=construction["characters"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    let (mut bounds,distinct)=authored_apertures(construction,b)?;
    if let Some(support)=tentative{
        if !distinct||bounds.iter().all(Option::is_some)||(!hybrid&&bounds.iter().any(Option::is_some))||
            support["identities"]!=json!(actual.iter().map(|r|&r["id"]).collect::<Vec<_>>())||
            (bounds.iter().any(Option::is_some)&&support["hybridAuthoredApertures"]!=json!(bounds))||
            (bounds.iter().all(Option::is_none)&&support.get("hybridAuthoredApertures").is_some()){
            return Err("E_SCOPE: tentative support cannot replace or alter authored apertures or selected roster".into());
        }
    }
    let predicted=tentative.map(|v|TentativeGrid::parse(v,canvas)).transpose()?;
    if let Some(p)=predicted.as_ref(){
        if p.cells.iter().any(|cell|cell.as_u64().is_some_and(|i|bounds[i as usize].is_some())){
            return Err("E_EVIDENCE: tentative support may not assert an authored identity".into());
        }
    }
    // Older pinned jobs retain their previous all-or-none authored route.
    if !hybrid&&tentative.is_none()&&bounds.iter().any(Option::is_none){bounds.fill(None);}
    if let Some(crop)=crop{for v in bounds.iter_mut().flatten(){*v=crop_bounds(*v,crop,canvas);}}
    let authored=bounds.iter().flatten().copied().collect::<Vec<_>>();
    let any_authored=!authored.is_empty();
    let any_prediction=predicted.as_ref().is_some_and(|p|p.cells.iter().any(|v|!v.is_null()));
    let residual_frame=crop.map_or([0.,0.,1.,1.],|fit|crop_bounds([0.,0.,1.,1.],fit,canvas));
    #[derive(Clone,Copy)]enum Scope{Global,Exclusive(usize),Unassigned(usize)}
    let mut residual=None;
    let mut masks=Vec::<Vec<f32>>::new();let mut found=BTreeMap::<usize,Scope>::new();
    // Global pages always precede local pages in the recurrent weighted
    // mean. The primary brief/root page is independently retained.
    let mut global=Vec::new();let mut scoped=Vec::<(Value,usize)>::new();let mut skipped=0usize;let mut unassigned=0usize;let mut digest=Sha256::new();
    let total=pages.len().checked_add(1).ok_or("E_LIMIT: actual artwork local page roster")?;
    for mut page in pages{
        b.check()?;
        let map=page.as_object_mut().ok_or("E_TYPE: actual acquired context page")?;
        let appearance=map.remove("appearanceSubjectIndex");let subject_scope=map.remove("subjectScopeIndex");
        let subject=if crop.is_some(){subject_scope}else{appearance};
        let Some(subject)=subject else{global.push(page);continue;};
        let index=usize::try_from(subject.as_u64().ok_or("E_TYPE: actual appearance source path index")?)?;
        actual.get(index).ok_or("E_EVIDENCE: actual appearance source path")?;
        let scope=if let Some(position)=found.get(&index){*position}else{
            let scope=if let Some(own)=bounds[index]{
                let others=bounds.iter().enumerate().filter_map(|(i,v)|if i!=index{*v}else{None}).collect::<Vec<_>>();
                let weights=mask(own,&others,window,canvas,grid,b)?;
                let position=masks.len();masks.push(weights);Scope::Exclusive(position)
            }else if let Some(p)=predicted.as_ref().filter(|p|p.covers(index)){
                let weights=p.mask(Some(index),&authored,window,canvas,grid,b)?;
                let position=masks.len();masks.push(weights);Scope::Exclusive(position)
            }else if hybrid&&(any_authored||any_prediction){
                // Unknown appearance can continue influencing the unassigned
                // area, but it no longer contaminates independently placed
                // identities. This is shared contextual support, not a mask
                // claiming the unresolved Character actually occupies it.
                let position=if let Some(pos)=residual{pos}else{
                    let weights=if let Some(p)=predicted.as_ref(){
                        p.mask(None,&authored,window,canvas,grid,b)?
                    }else{mask(residual_frame,&authored,window,canvas,grid,b)?};
                    let pos=masks.len();masks.push(weights);residual=Some(pos);pos
                };
                Scope::Unassigned(position)
            }else{Scope::Global};
            found.insert(index,scope);scope
        };
        let (position,is_residual)=match scope{
            Scope::Global=>{global.push(page);continue;},
            Scope::Exclusive(p)=>(p,false),Scope::Unassigned(p)=>(p,true)
        };
        if masks[position].iter().all(|v|*v==0.){skipped+=1;continue;}
        if is_residual{unassigned+=1;}
        scoped.push((page,position));
    }
    let global_count=global.len()+1;let scoped_count=scoped.len();
    let mut indices=vec![Value::Null;global.len()];
    // Only masks actually consumed by a scoped page cross the native
    // inference boundary, and each distinct subject aperture is serialized once.
    let mut used=BTreeMap::<usize,usize>::new();let mut active=Vec::<Vec<f32>>::new();
    for (page,position) in scoped{
        let p=if let Some(i)=used.get(&position){*i}else{let i=active.len();active.push(std::mem::take(&mut masks[position]));used.insert(position,i);i};
        indices.push(json!(p));global.push(page);
    }
    for values in &active{for v in values{digest.update(v.to_le_bytes());}}
    for v in &indices{digest.update(v.as_u64().unwrap_or(u64::MAX).to_le_bytes());}
    let mut proof=json!({"schema":SCHEMA,"sourcePages":total,"globalPages":global_count,"scopedPages":scoped_count,"noExclusiveSupportPages":skipped,
        "actualFlowPages":global_count+scoped_count,"activeApertures":active.len(),"weightsSha256":format!("{:x}",digest.finalize()),
        "grid":grid,"authoredScopeOnly":true,"exclusiveApertureSupport":unassigned==0,"globalRelationsRetained":true,
        "authoredBoundSubjects":authored.len(),"unplacedSubjects":bounds.len()-authored.len(),"unassignedAppearancePages":unassigned,
        "unassignedAppearanceClaimsOwnership":false});
    if unassigned>0||any_authored&&authored.len()<bounds.len(){proof["hybridSubjectContext"]=json!(HYBRID);}
    if let Some(support)=tentative{proof["authoredScopeOnly"]=json!(false);proof["tentativeSubjectSupportDigest"]=support["digest"].clone();}
    Ok((global,json!({"pages":indices,"masks":active}),proof))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn source_free_subject_scope_is_registered_to_exact_visible_crop_and_distinct_tiles()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let source=json!({"characters":[{"id":"A"},{"id":"B"}],"scene":{"subjects":[{"characterIdentity":"A","bounds":[0.,0.,0.5,1.]},{"characterIdentity":"B","bounds":[0.5,0.,1.,1.]}]}});
        // A 4x2 native frame is cropped to its centered 2x2 square. The
        // final left and right subjects occupy distinct frame columns.
        let frame=json!({"schema":FOUNDATION,"frame":[4,2],"target":[2,2],"crop":[1,0,2,2]});
        let pages=vec![json!({"native":"A","subjectScopeIndex":0}),json!({"native":"B","subjectScopeIndex":1}),json!({"native":"global relation"})];
        let (actual,weights,proof)=route_foundation(pages.clone(),&source,[0,0,2,2],[4,2],[2,2],&frame,false,&mut b)?;
        assert_eq!(actual,json!([{"native":"global relation"},{"native":"A"}]).as_array().unwrap().clone());
        assert_eq!(weights["masks"],json!([[0.,1.,0.,1.]]));assert_eq!(proof["noExclusiveSupportPages"],1);
        let (_,weights,right)=route_foundation(pages,&source,[2,0,2,2],[4,2],[2,2],&frame,false,&mut b)?;
        assert_eq!(weights["masks"],json!([[1.,0.,1.,0.]]));assert_eq!(right["schema"],FOUNDATION);
        let mut wrong=frame.clone();wrong["crop"]=json!([0,0,2,2]);assert!(foundation_crop(&wrong,[4,2]).is_err());Ok(())
    }
    #[test]fn exact_exclusive_appearance_scope_skips_unrelated_pages_and_preserves_global_relations()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let fractional=mask([0.125,0.,0.75,1.],&[[0.5,0.,1.,1.]],[0,0,4,1],[4,1],[2,1],&mut b)?;
        assert_eq!(fractional,[0.75,0.]);
        let construction=json!({"characters":[{"id":"A"},{"id":"B"}],"scene":{"subjects":[
            {"characterIdentity":"A","bounds":[0.0,0.0,0.5,1.0]},{"characterIdentity":"B","bounds":[0.5,0.0,1.0,1.0]}]}});
        let pages=vec![json!({"native":"A","appearanceSubjectIndex":0}),json!({"native":"global relation"}),
            json!({"native":"B","appearanceSubjectIndex":1}),json!({"native":"A fine","appearanceSubjectIndex":0})];
        let (actual,weights,proof)=route(pages,&construction,[0,0,2,1],[4,1],[2,1],false,&mut b)?;
        assert_eq!(actual,json!([{"native":"global relation"},{"native":"A"},{"native":"A fine"}]).as_array().unwrap().clone());
        assert_eq!(weights["pages"],json!([null,0,0]));assert_eq!(weights["masks"],json!([[1.,1.]]));
        assert_eq!(proof["sourcePages"],5);assert_eq!(proof["globalPages"],2);assert_eq!(proof["scopedPages"],2);assert_eq!(proof["noExclusiveSupportPages"],1);
        Ok(())
    }
    #[test]fn partial_authored_preserves_known_subject_and_reuses_unassigned_context_without_global_bleed()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let source=json!({"characters":[{"id":"A"},{"id":"B"},{"id":"C"}],"scene":{"subjects":[{"characterIdentity":"A","bounds":[0.,0.,0.375,1.]}]}});
        let pages=vec![json!({"native":"A","appearanceSubjectIndex":0}),json!({"native":"B","appearanceSubjectIndex":1}),
            json!({"native":"global relation"}),json!({"native":"C","appearanceSubjectIndex":2})];
        let (_,old,old_proof)=route(pages.clone(),&source,[0,0,8,2],[8,2],[4,1],false,&mut b)?;
        assert_eq!(old["masks"],json!([]));assert_eq!(old_proof["globalPages"],5);
        let (actual,weights,proof)=route(pages.clone(),&source,[0,0,8,2],[8,2],[4,1],true,&mut b)?;
        assert_eq!(actual,json!([{"native":"global relation"},{"native":"A"},{"native":"B"},{"native":"C"}]).as_array().unwrap().clone());
        assert_eq!(weights["pages"],json!([null,0,1,1]));
        assert_eq!(weights["masks"],json!([[1.,0.5,0.,0.],[0.,0.5,1.,1.]]));
        assert_eq!(proof["exclusiveApertureSupport"],false);assert_eq!(proof["unassignedAppearanceClaimsOwnership"],false);
        assert_eq!(proof["unassignedAppearancePages"],2);assert_eq!(proof["authoredBoundSubjects"],1);
        // No independently supported geometry means the prior global path
        // still exists, even for an explicitly enabled hybrid job.
        let mut unknown=source;unknown["scene"]=Value::Null;
        let (_,w,proof)=route(pages,&unknown,[0,0,8,2],[8,2],[4,1],true,&mut b)?;
        assert_eq!(w["masks"],json!([]));assert_eq!(proof["globalPages"],5);
        Ok(())
    }
    #[test]fn qualified_tentative_subject_never_uses_authored_cells_or_replaces_scene_authority()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let source=json!({"characters":[{"id":"A"},{"id":"B"},{"id":"C"}],"scene":{"subjects":[{"characterIdentity":"A","bounds":[0.,0.,0.375,1.]}]}});
        let pages=vec![json!({"native":"A","appearanceSubjectIndex":0}),json!({"native":"B","appearanceSubjectIndex":1}),
            json!({"native":"C","appearanceSubjectIndex":2}),json!({"native":"global relation"})];
        let (bounds,distinct)=authored_apertures(&source,&mut b)?;assert!(distinct);
        let mut support=json!({"schema":"asterion.artwork-tentative-subject-support/1","canvas":[8,2],"grid":[4,1],
            "cells":[0,1,1,null],"identities":["A","B","C"],"authoredBounds":false,"claimsCanonicalTruth":false,"backgroundAccuracyEstablished":false});
        protect_candidate_support(&mut support,&bounds,[8,2],[4,1],&mut b)?;
        assert_eq!(support["cells"],json!([null,1,1,null]));
        let digest=crate::operative::digest_metered("artwork-tentative-subject-support/1",&support,&mut |n|b.charge(n,0))?;
        support["digest"]=json!(digest);
        let (_,weights,proof)=route_tentative(pages.clone(),&source,[0,0,8,2],[8,2],[4,1],&support,true,&mut b)?;
        // The middle cell straddles the authored boundary. Only its exact
        // uncovered half enters the tentative B support. C gets unowned
        // residual, not B's newly inferred region and never A's aperture.
        assert_eq!(weights["pages"],json!([null,0,1,2]));
        assert_eq!(weights["masks"],json!([[1.,0.5,0.,0.],[0.,0.5,1.,0.],[0.,0.,0.,1.]]));
        assert_eq!(proof["unassignedAppearancePages"],1);assert_eq!(proof["authoredScopeOnly"],false);
        assert_eq!(proof["tentativeSubjectSupportDigest"],support["digest"]);
        assert!(route_tentative(pages.clone(),&source,[0,0,8,2],[8,2],[4,1],&support,false,&mut b).is_err());
        let mut edited=source;edited["scene"]["subjects"][0]["bounds"]=json!([0.,0.,0.5,1.]);
        assert!(route_tentative(pages,&edited,[0,0,8,2],[8,2],[4,1],&support,true,&mut b).is_err());
        Ok(())
    }
    #[test]fn partial_foundation_preserves_unplaced_context_only_in_actual_visible_crop()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let source=json!({"characters":[{"id":"A"},{"id":"B"}],"scene":{"subjects":[{"characterIdentity":"A","bounds":[0.,0.,0.5,1.]}]}});
        let frame=json!({"schema":FOUNDATION,"frame":[4,2],"target":[2,2],"crop":[1,0,2,2]});
        let pages=vec![json!({"native":"A","subjectScopeIndex":0}),json!({"native":"B","subjectScopeIndex":1})];
        let (_,w,proof)=route_foundation(pages,&source,[0,0,4,2],[4,2],[4,1],&frame,true,&mut b)?;
        assert_eq!(w["masks"],json!([[0.,1.,0.,0.],[0.,0.,1.,0.]]));
        assert_eq!(proof["unassignedAppearancePages"],1);
        assert_eq!(proof["schema"],FOUNDATION);
        Ok(())
    }

    #[test]fn wide_area_projection_maps_only_real_letterboxed_canvas_support_into_local_windows()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let source=json!({"characters":[{"id":"A"},{"id":"B"}],"scene":{"subjects":[{"characterIdentity":"A","bounds":[0.,0.,0.375,1.]}]}});
        let pages=vec![json!({"native":"A","appearanceSubjectIndex":0}),json!({"native":"B","appearanceSubjectIndex":1}),
            json!({"native":"global relation"})];
        let (bounds,_)=authored_apertures(&source,&mut b)?;
        // 8x4 actual scene is preserved in the center rows of an 8x8
        // area observation. A coarse 4x4 feature grid has two real rows.
        // Deliberately place spurious B values in the transparent margins.
        let mut support=json!({"schema":"asterion.artwork-tentative-subject-support/1","canvas":[8,4],"grid":[4,4],
            "cells":[1,1,1,1, 0,1,1,1, 0,1,1,1, 1,1,1,1],"identities":["A","B"],
            "projectionFrame":{"schema":AREA_PROJECTION,"resolution":[8,8],"fitted":[0,2,8,4]},
            "authoredBounds":false,"claimsCanonicalTruth":false,"backgroundAccuracyEstablished":false});
        protect_candidate_support(&mut support,&bounds,[8,4],[4,4],&mut b)?;
        assert_eq!(support["cells"],json!([null,null,null,null, null,1,1,1, null,1,1,1, null,null,null,null]));
        let digest=crate::operative::digest_metered("artwork-tentative-subject-support/1",&support,&mut |n|b.charge(n,0))?;
        support["digest"]=json!(digest);
        let (_,w,_)=route_tentative(pages.clone(),&source,[0,0,8,4],[8,4],[4,2],&support,true,&mut b)?;
        assert_eq!(w["masks"],json!([[1.,0.5,0.,0.,1.,0.5,0.,0.],[0.,0.5,1.,1.,0.,0.5,1.,1.]]));
        let (_,w,_)=route_tentative(pages.clone(),&source,[4,2,4,2],[8,4],[2,1],&support,true,&mut b)?;
        assert_eq!(w["masks"],json!([[1.,1.]]));
        support["projectionFrame"]["fitted"]=json!([0,0,8,4]);
        support.as_object_mut().unwrap().remove("digest");
        let digest=crate::operative::digest_metered("artwork-tentative-subject-support/1",&support,&mut |n|b.charge(n,0))?;
        support["digest"]=json!(digest);
        assert!(route_tentative(pages,&source,[0,0,8,4],[8,4],[4,2],&support,true,&mut b).is_err());
        Ok(())
    }

}
