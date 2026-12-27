//! Spatial incidence of exact acquired local appearance pages. Typed labels
//! and global/cross-subject pages remain unchanged. Only known authored
//! subject aperture support influences the local acquired flow.
use super::{Budget,Result,Value,scene_review};
use serde_json::json;
use std::collections::BTreeMap;
use sha2::{Digest,Sha256};
pub(super) const SCHEMA:&str="asterion.artwork-local-appearance-pages/1";
fn mask(bounds:[f64;4],competing:&[[f64;4]],window:[usize;4],canvas:[usize;2],grid:[usize;2],b:&mut Budget<'_>)->Result<Vec<f32>>{
    let [x,y,w,h]=window;let [cw,ch]=canvas;let [lw,lh]=grid;
    if [w,h,cw,ch,lw,lh].contains(&0)||x>=cw||y>=ch||bounds.iter().any(|v|!v.is_finite()||!(0.0..=1.).contains(v))||bounds[0]>=bounds[2]||bounds[1]>=bounds[3]{
        return Err("E_SHAPE: actual authored appearance aperture".into());
    }
    let area=lw.checked_mul(lh).ok_or("E_LIMIT: actual appearance aperture plane")?;
    let dx=w as f64/lw as f64;let dy=h as f64/lh as f64;
    let r=[bounds[0]*cw as f64,bounds[1]*ch as f64,bounds[2]*cw as f64,bounds[3]*ch as f64];
    let others=competing.iter().map(|a|[a[0]*cw as f64,a[1]*ch as f64,a[2]*cw as f64,a[3]*ch as f64]).collect::<Vec<_>>();
    let mut out=Vec::with_capacity(area);
    for j in 0..lh{
        b.charge((lw as u64).checked_mul(20).ok_or("E_LIMIT: actual appearance aperture work")?+1,0)?;
        let top=y as f64+j as f64*dy;let bottom=top+dy;
        for i in 0..lw{
            let left=x as f64+i as f64*dx;let right=left+dx;
            let cell=[left.max(r[0]),top.max(r[1]),right.min(r[2]).min(cw as f64),bottom.min(r[3]).min(ch as f64)];
            if cell[0]>=cell[2]||cell[1]>=cell[3]{out.push(0.);continue;}
            // The exact union of other authored subject apertures, not a
            // guessed occlusion order. Mixed support remains in the earlier
            // global course and existing independent K01 reference path.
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
            let exclusive=((cell[2]-cell[0])*(cell[3]-cell[1])-removed).max(0.);
            out.push((exclusive/(dx*dy)).clamp(0.,1.)as f32);
        }
    }
    Ok(out)
}
pub(super) fn route(pages:Vec<Value>,construction:&Value,window:[usize;4],canvas:[usize;2],grid:[usize;2],b:&mut Budget<'_>)->Result<(Vec<Value>,Value,Value)>{
    let actual=construction["characters"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    let mut bounds=Vec::<Option<[f64;4]>>::new();
    let mut unique=std::collections::BTreeSet::<&str>::new();let mut complete=true;
    for row in actual{
        let id=row["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual appearance subject identity")?;
        if !unique.insert(id){complete=false;}
        let observed=scene_review::subject_bounds(&construction["scene"],id,b)?;
        if observed.is_none(){complete=false;}bounds.push(observed);
    }
    let mut masks=Vec::<Vec<f32>>::new();let mut found=BTreeMap::<usize,Option<usize>>::new();
    // Global pages always precede local pages in the recurrent weighted
    // mean. The primary brief/root page is independently retained.
    let mut global=Vec::new();let mut scoped=Vec::<(Value,usize)>::new();let mut skipped=0usize;let mut digest=Sha256::new();
    let total=pages.len().checked_add(1).ok_or("E_LIMIT: actual artwork local page roster")?;
    for mut page in pages{
        b.check()?;
        let subject=page.as_object_mut().ok_or("E_TYPE: actual acquired context page")?.remove("appearanceSubjectIndex");
        let Some(subject)=subject else{global.push(page);continue;};
        let index=usize::try_from(subject.as_u64().ok_or("E_TYPE: actual appearance source path index")?)?;
        actual.get(index).ok_or("E_EVIDENCE: actual appearance source path")?;
        let position=if let Some(position)=found.get(&index){*position}else{
            let position=if complete{
                let own=bounds[index].ok_or("E_EVIDENCE: actual appearance aperture")?;
                let others=bounds.iter().enumerate().filter_map(|(i,v)|if i!=index{*v}else{None}).collect::<Vec<_>>();
                let weights=mask(own,&others,window,canvas,grid,b)?;
                let pos=masks.len();masks.push(weights);Some(pos)
            }else{None};
            found.insert(index,position);position
        };
        let Some(position)=position else{global.push(page);continue;};
        if masks[position].iter().all(|v|*v==0.){skipped+=1;continue;}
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
    let proof=json!({"schema":SCHEMA,"sourcePages":total,"globalPages":global_count,"scopedPages":scoped_count,"noExclusiveSupportPages":skipped,
        "actualFlowPages":global_count+scoped_count,"activeApertures":active.len(),"weightsSha256":format!("{:x}",digest.finalize()),
        "grid":grid,"authoredScopeOnly":true,"exclusiveApertureSupport":true,"globalRelationsRetained":true});
    Ok((global,json!({"pages":indices,"masks":active}),proof))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_exclusive_appearance_scope_skips_unrelated_pages_and_preserves_global_relations()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let fractional=mask([0.125,0.,0.75,1.],&[[0.5,0.,1.,1.]],[0,0,4,1],[4,1],[2,1],&mut b)?;
        assert_eq!(fractional,[0.75,0.]);
        let construction=json!({"characters":[{"id":"A"},{"id":"B"}],"scene":{"subjects":[
            {"characterIdentity":"A","bounds":[0.0,0.0,0.5,1.0]},{"characterIdentity":"B","bounds":[0.5,0.0,1.0,1.0]}]}});
        let pages=vec![json!({"native":"A","appearanceSubjectIndex":0}),json!({"native":"global relation"}),
            json!({"native":"B","appearanceSubjectIndex":1}),json!({"native":"A fine","appearanceSubjectIndex":0})];
        let (actual,weights,proof)=route(pages,&construction,[0,0,2,1],[4,1],[2,1],&mut b)?;
        assert_eq!(actual,json!([{"native":"global relation"},{"native":"A"},{"native":"A fine"}]).as_array().unwrap().clone());
        assert_eq!(weights["pages"],json!([null,0,0]));assert_eq!(weights["masks"],json!([[1.,1.]]));
        assert_eq!(proof["sourcePages"],5);assert_eq!(proof["globalPages"],2);assert_eq!(proof["scopedPages"],2);assert_eq!(proof["noExclusiveSupportPages"],1);
        Ok(())
    }
}
