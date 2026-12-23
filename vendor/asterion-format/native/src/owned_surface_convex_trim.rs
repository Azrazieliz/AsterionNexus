//! E03 authorized intersection with a convex polyhedral cutter, using
//! the existing exact half-space construction rather than a second mesh
//! engine. Repeated cuts are scoped to original editable roles or faces
//! constructed earlier in this same operation.
use super::{apply_internal,count,finite,rows,uid,vector,verify_reopened,vertex,Plane,Point};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};

fn component<'a>(asset:&'a Value,id:&Value,b:&mut Budget,c:&AtomicBool)->Result<&'a Value>{
    let mut selected=None;
    for part in rows(asset,"components")?{
        b.charge(8,c)?;
        if &part["id"]==id&&selected.replace(part).is_some(){return Err("E_BINDING: duplicated actual convex trim component".into());}
    }
    selected.ok_or_else(||"E_SCOPE: actual convex trim component not found".into())
}
fn side(cut:&Value)->Result<Ordering>{
    match cut["keep"].as_str(){Some("below")=>Ok(Ordering::Less),Some("above")=>Ok(Ordering::Greater),
        _=>Err("E_TYPE: actual convex cutter half-space side".into())}
}
fn scope_policy(scope:&Value)->Result<&[Value]>{
    if scope["schema"]!="asterion.native-convex-solid-trim/1"||scope["component"].as_str().is_none_or(str::is_empty){
        return Err("E_TYPE: explicit convex solid trim authority".into());
    }
    let extent=count(&scope["maximumPlanes"])?;
    let planes=rows(scope,"planes")?;
    if planes.len()<2||planes.len()>extent{return Err("E_SCOPE: exact bounded convex cutter requires its admitted half-space catalog".into());}
    Ok(planes)
}

fn propose(part:&Value,cut:&Value,authorized:&BTreeSet<String>,b:&mut Budget,c:&AtomicBool)->Result<(Vec<usize>,BTreeSet<String>)>{
    let plane=Plane::parse(cut)?;let side=side(cut)?;
    let band=finite(&cut["ambiguityBandMetres"])?;
    if band<0.{return Err("E_TYPE: actual convex trim plane ambiguity band".into());}
    let positions=rows(part,"vertices")?;
    let triangles=rows(part,"triangles")?;
    let labels=rows(part,"faceLabels")?;
    if labels.len()!=triangles.len(){return Err("E_INTEGRITY: actual convex trim face scope incidence".into());}
    let extent=u64::try_from(positions.len())?.checked_mul(8)
        .and_then(|v|v.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(96)?))
        .ok_or("E_LIMIT: actual convex affected-face enumeration")?;
    b.reserve(extent)?;
    let mut retained=Vec::new();retained.try_reserve_exact(positions.len())?;
    for p in positions{
        b.charge(12,c)?;
        let p=vector::<3>(p)?;
        let (actual,unclear)=plane.side(p,band,b,c)?;
        let (encoded,unclear_encoded)=plane.side(super::f32d(p),band,b,c)?;
        if unclear||unclear_encoded||actual!=encoded{return Err("E_UNIDENTIFIED: convex cutter encounters a coincident or unresolved native endpoint".into());}
        retained.push(actual==side);
    }
    let mut affected=Vec::new();affected.try_reserve_exact(triangles.len())?;
    let mut affected_roles=BTreeSet::new();
    for (i,row) in triangles.iter().enumerate(){
        b.charge(12,c)?;
        let row=row.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual convex solid triangle")?;
        let ids=[vertex(&row[0],positions.len())?,vertex(&row[1],positions.len())?,vertex(&row[2],positions.len())?];
        let count=ids.into_iter().filter(|&v|retained[v]).count();
        if count==3{continue;}
        let role=labels[i].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual convex cut face role")?;
        if !authorized.contains(role){return Err("E_SCOPE: exact convex cutter reaches a native face role outside the original/constructed authority".into());}
        let current=u64::try_from(role.len())?.checked_add(128).ok_or("E_LIMIT: actual retained convex cut role")?;
        if !affected_roles.contains(role){b.reserve(current)?;affected_roles.insert(role.to_owned());}
        affected.push(i);
    }
    Ok((affected,affected_roles))
}

pub(in crate::owned_surface_edit) fn apply_convex(source:&Value,scope:&Value,requirements:&Value,rig:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let convex=&scope["convex"];let planes=scope_policy(convex)?;
    let regions=rows(scope,"regions")?;
    if source["lengthUnit"]!="m"||regions.len()!=1||regions[0]["component"]!=convex["component"]{
        return Err("E_SCOPE: actual selected one-component convex cutter region".into());
    }
    let expected=&convex["expectedResultTopology"];
    for field in ["connectedComponents","boundaryLoops","genusSum"]{uid(&expected[field])?;}
    if expected["boundaryLoops"].as_u64()!=Some(0){return Err("E_SCOPE: convex solid intersection requires an actually closed output".into());}
    let maximum_total=count(&scope["maximumInsertedVertices"])?;
    let name=&convex["component"];
    let original=component(source,name,b,c)?;
    let original_labels=rows(original,"faceLabels")?;
    let mut authorized=BTreeSet::new();
    for role in rows(&regions[0],"faceLabels")?{
        b.charge(8,c)?;
        let role=role.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual originally editable face role")?;
        b.charge(u64::try_from(original_labels.len())?,c)?;
        if !original_labels.iter().any(|v|v.as_str()==Some(role))||authorized.contains(role){
            return Err("E_SCOPE: convex trim roles must be distinct and already present in native source".into());
        }
        b.reserve(u64::try_from(role.len())?.checked_add(128).ok_or("E_LIMIT: exact convex edit role grant")?)?;
        authorized.insert(role.to_owned());
    }
    if authorized.is_empty()||maximum_total==0{return Err("E_SCOPE: positive exact convex scope and total insertion grant".into());}
    let mut cap_tags=BTreeSet::<&str>::new();
    for cut in planes{
        b.charge(32,c)?;
        if &cut["component"]!=name||cut["coordinateFrame"]!="component-local-metric"||cut["cap"]["schema"]!="asterion.constructed-metric-plane-cap/1"
            ||!cut["affectedFaces"].is_null(){
            return Err("E_SCOPE: convex planes need explicit cap semantics and use actual derived affected faces".into());
        }
        if !cut["cap"]["interiorDeformationFit"].is_null(){
            return Err("E_CAPABILITY: composite trim requires independent enrollment of each capped stage before fitting interiors".into());
        }
        let label=cut["cap"]["faceLabel"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: retained convex cutter's new-face label")?;
        b.charge(u64::try_from(original_labels.len())?,c)?;
        if original_labels.iter().any(|v|v.as_str()==Some(label))||!cap_tags.insert(label){
            return Err("E_SCOPE: each convex cutter plane needs its own fresh native cap face role".into());
        }
        b.reserve(128)?;
    }
    let mut state:Option<Value>=None;let mut resident=0u64;let mut inserted=0usize;
    let mut receipts=Vec::new();receipts.try_reserve_exact(planes.len())?;
    let mut actual_results=0usize;
    for (i,cut) in planes.iter().enumerate(){
        let baseline=b.live_bytes;
        let existing=state.as_ref().map_or(source,|v|&v["asset"]);
        let current_requirements=state.as_ref().map_or(requirements,|v|&v["surfaceRequirements"]);
        let current_rig=state.as_ref().map_or(rig,|v|&v["rigRequirements"]);
        let actual=component(existing,name,b,c)?;
        let label=cut["cap"]["faceLabel"].as_str().ok_or("E_BINDING: actual newly constructed convex face role")?;
        let (affected,roles)=propose(actual,cut,&authorized,b,c)?;
        if affected.is_empty(){
            drop((affected,roles));
            b.live_bytes=baseline;
            b.reserve(2048)?;
            receipts.push(json!({"planeIndex":i,"operation":"redundant-convex-halfspace","capCreated":false}));
            continue;
        }
        let extent=crate::native_program::value_bytes(existing,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let request=crate::native_program::value_bytes(cut,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(extent.div_ceil(16)+request.div_ceil(16)+1,c)?;
        b.reserve(extent.checked_mul(4).and_then(|v|v.checked_add(request.checked_mul(3)?))
            .and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: actual convex intermediate model and independent scope workspace")?)?;
        let mut cut=cut.clone();
        cut["affectedFaces"]=json!(&affected);
        let scope=json!({"schema":"asterion.surface-correction/1","mode":"trim-halfspace","maximumInsertedVertices":maximum_total-inserted,
            "regions":[{"component":name,"faceLabels":&roles}],"halfspace":&cut});
        let mut outcome=apply_internal(existing,&scope,current_requirements,current_rig,&Value::Null,false,b,c)?;
        let proposed_count=count(&outcome["insertedVertices"])?;
        inserted=inserted.checked_add(proposed_count).filter(|v|*v<=maximum_total).ok_or("E_LIMIT: retained convex trim total insertion count")?;
        let cap_row=outcome["topologyChanges"].as_array_mut().and_then(|v|v.pop()).ok_or("E_INVARIANT: actual convex plane edit receipt")?;
        let operation=if cap_row["wholeClosedShellExclusion"]==true{"verified-closed-shell-exclusion"}
            else{"verified-source-halfspace-construction"};
        let report=json!({"planeIndex":i,"result":cap_row,"operation":operation});
        outcome["topologyChanges"]=Value::Null;
        let admitted=u64::try_from(label.len())?.checked_add(128).ok_or("E_LIMIT: new allowed convex face role")?;
        // Drop the prior full state and this plane's scratch before
        // retaining the next intermediate; never reset cumulative work.
        drop((cut,scope,affected,roles));
        drop(state.take());b.live_bytes=baseline;b.release(resident);
        resident=crate::native_program::value_bytes(&outcome,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let receipt_extent=crate::native_program::value_bytes(&report,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(resident.checked_add(receipt_extent).and_then(|v|v.checked_add(admitted)).ok_or("E_LIMIT: retained convex state and history")?)?;
        authorized.insert(label.to_owned());
        receipts.push(report);state=Some(outcome);actual_results+=1;
    }
    if actual_results==0{return Err("E_SCOPE: authorized convex cutter does not modify the actual native solid".into());}
    let mut final_state=state.ok_or("E_INVARIANT: actual convex intersection has no constructed result")?;
    let final_requirements=rows(&final_state["surfaceRequirements"],"components")?;
    let final_requirements=final_requirements.iter().find(|row|&row["component"]==name).ok_or("E_INVARIANT: final actual convex topology")?;
    for key in ["connectedComponents","boundaryLoops","genusSum"]{
        if final_requirements[key]!=expected[key]{return Err("E_SCOPE: actual result topology differs from authorized convex solid".into());}
    }
    final_state["insertedVertices"]=json!(inserted);
    final_state["topologyChanges"]=json!([{"component":name,"operation":"editable-exact-convex-solid-intersection",
        "planes":receipts,"requestedCutters":planes.len(),"effectiveConstructiveCuts":actual_results,
        "retainedOriginalSourceEvidence":true,"authoredCapsAreNewConstruction":true}]);
    Ok(final_state)
}

pub(in crate::owned_surface_edit) fn verify_reopened_convex(convex:&Value,part:&Value,positions:&[Value],indices:&[Value],
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let planes=scope_policy(convex)?;
    let native=rows(part,"vertices")?;
    if positions.len()!=native.len()||part["id"]!=convex["component"]{
        return Err("E_BINDING: actual reopened convex component".into());
    }
    b.reserve(u64::try_from(planes.len())?.checked_mul(8192).ok_or("E_LIMIT: convex proof history")?)?;
    let mut seen=Vec::new();
    for (index,cut) in planes.iter().enumerate(){
        let plane=Plane::parse(cut)?;
        let retained=side(cut)?;
        let mut coplanar=0usize;
        for (original,actual) in native.iter().zip(positions){
            b.charge(12,c)?;
            let p:Point=vector(actual)?;let q:Point=vector(original)?;
            let source=plane.side(q,0.,b,c)?.0;let decoded=plane.side(p,0.,b,c)?.0;
            if source!=decoded||decoded!=retained&&decoded!=Ordering::Equal{
                return Err("E_EXPORT: actual decoded vertex escapes an authorized convex half-space".into());
            }
            if decoded==Ordering::Equal{coplanar+=1;}
        }
        if coplanar==0{
            seen.push(json!({"planeIndex":index,"state":"strictly-interior-to-this-plane","visibleCap":false}));
        }else{
            seen.push(json!({"planeIndex":index,"state":"independently-reopened-cap","visibleCap":true,
                "boundary":verify_reopened(cut,part,positions,indices,b,c)?}));
        }
    }
    Ok(json!({"state":"observed-editable-convex-solid-intersection","allDecodedVerticesCheckedAgainstAllPlanes":true,
        "requestedCapPlanes":planes.len(),"planes":seen}))
}
