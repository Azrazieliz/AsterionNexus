//! Independent cross-component geometry witness on reopened original GLB
//! editions. The source edit never supplies its own transformed triangles.
use super::{dynamic,position,Asset,NativeAsset,NativeView,RenderBudget,RetainedScene};
use crate::{component::check,native_geometry::Bvh,owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cell::Cell,collections::BTreeSet,sync::{atomic::AtomicBool,Arc}};

type Face=[usize;3];
type Pair=[Face;2];
use crate::{operative::contracts::Rational,owned_mechanics::interval::{rational_clock_key,Range}};

pub(crate) fn scoped_world_sweep(raw:&[u8],scene:usize,clip:usize,start:Rational,end:Rational,target:usize,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if start.numerator<0||!start.compare(&end)?.is_lt(){
        return Err("E_CLOCK: exact nonempty authored world sweep window".into());
    }
    let first=rational_clock_key(start);let last=rational_clock_key(end);
    world_sweep(raw,scene,clip,target,Some((Range::interval(first.low,last.high),start,end)),None,maximum,b,c)
}

pub(crate) fn scoped_world_key_sweep(raw:&[u8],scene:usize,clip:usize,node:usize,path:&str,key:usize,maximum:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    world_sweep(raw,scene,clip,node,None,Some((path,key)),maximum,b,c)
}

fn world_sweep(raw:&[u8],scene:usize,clip:usize,target:usize,explicit:Option<(Range,Rational,Rational)>,
    edited_key:Option<(&str,usize)>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|{
        if maximum<2{return Err("E_LIMIT: signed actual world sweep cell and pair grant".into());}

        let mut caps=RenderBudget::default();
        caps.resource_bytes=raw.len();
        caps.decoded_bytes=caps.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?);
        caps.fragment_work=caps.fragment_work.min(b.max_work.saturating_sub(b.work));
        let observed=Cell::new(0);
        let source=NativeAsset::load_geometry_witness(raw,scene,&caps,c,&observed);
        b.charge(observed.get(),c)?;let source=source?;
        if source.describe()["renderSupported"]!=true{
            return Err("E_BINDING: swept proof requires all actual active original surface primitives".into());
        }
        b.reserve(source.resident_bytes()?)?;
        let rig=source.asset.rig.as_ref().ok_or("E_SCOPE: real original conventional animation required by the swept guard")?;
        let (time,selection)=if let Some((path,key))=edited_key{
            let (window,affected)=dynamic::world_sweep::affected_key_domain(rig,&source.asset,clip,target,path,key,b,c)?;
            (window,json!({"property":path,"key":key,"affectedActualSurfacePrimitives":affected,
                "independentlyDerivedCompleteAffectedWindow":true}))
        }else{
            let (time,start,end)=explicit.ok_or("E_INVARIANT: exact original world sweep selected domain")?;
            if !source.asset.instances.iter().any(|entry|entry.node==target){
                return Err("E_BINDING: selected edited vertex target is not an actual active surface primitive".into());
            }
            (time,json!({"start":start,"end":end}))
        };
        let active=dynamic::world_sweep::ancestry(rig,&source.asset,b,c)?;
        let (vertices,triangles)=source.asset.instances.iter().try_fold((0usize,0usize),|(vertices,triangles),entry|
            ->Result<(usize,usize)>{
            b.charge(96,c)?;
            Ok((vertices.checked_add(entry.geometry.positions.len()).ok_or("E_LIMIT: original swept world vertices")?,
                triangles.checked_add(entry.geometry.triangles.len()).ok_or("E_LIMIT: original swept world triangles")?))
        })?;
        if vertices==0||triangles==0||!time.defined{return Err("E_SHAPE: complete original swept world proof extent".into());}
        b.reserve(u64::try_from(vertices)?.checked_mul(80).and_then(|n|n.checked_add(u64::try_from(triangles).ok()?.checked_mul(32)?))
            .ok_or("E_LIMIT: actual original swept topology/indexed directions")?)?;
        let mut faces=Vec::new();faces.try_reserve_exact(triangles)?;
        let mut base=0usize;
        for entry in &source.asset.instances{
            for triangle in &entry.geometry.triangles{
                b.charge(48,c)?;faces.push(triangle.map(|v|base+v as usize));
            }
            base+=entry.geometry.positions.len();
        }
        let mut points=Vec::new();points.try_reserve_exact(vertices)?;
        b.reserve(128)?;let mut pending=vec![time];let mut visited=0usize;let mut proven=0usize;let mut remaining=maximum;
        while let Some(window)=pending.pop(){
            b.charge(128,c)?;
            visited=visited.checked_add(1).filter(|n|*n<=maximum)
                .ok_or("E_SCOPE: original swept source could not certify its whole window within the signed cell budget")?;
            points.clear();
            let cleared=b.with_live_scope(|b|{
                let Some(world)=dynamic::world_sweep::bounds(rig,clip,window,&active,b,c)?else{return Ok(false);};
                for entry in &source.asset.instances{
                    dynamic::world_sweep::positions(&world,rig,entry,&mut points,b,c)?;
                }
                crate::owned_mechanics::verify_directed_shell_cell(&points,&faces,maximum,&mut remaining,b,c)
            })?;
            if cleared{proven+=1;continue;}
            let middle=window.low*0.5+window.high*0.5;
            if middle<=window.low||middle>=window.high{
                return Err("E_SCOPE: exact world sweep cannot prove separation for an unresolved actual time cell".into());
            }
            // Charge any early-failure prefix before extending the bounded
            // frontier. A midpoint shared by both closed cells is covered.
            b.reserve(2*std::mem::size_of::<Range>() as u64)?;
            pending.try_reserve(2)?;
            pending.extend([Range::interval(middle,window.high),Range::interval(window.low,middle)]);
        }
        let mut receipt=json!({"scene":scene,"clip":clip,"editedOriginalNode":target,
            "authoredBinary32PoseEnclosure":[time.low,time.high],"closedTimeCellsCertified":proven,"visitedCells":visited,
            "wholeActiveWorldBoundaryIntersectionFreeApartFromExplicitIncidence":true,"actualTriangles":triangles,"testedNarrowCells":maximum-remaining,
            "authority":"independently reopened native original placements, standard geometry curves, compatible quaternion handling and actual weighted skin/morph evaluation; no sampled-frame equivalence",
            "solidContainmentCertified":false});
        let envelope=receipt.as_object_mut().ok_or("E_INVARIANT: actual swept original readback object")?;
        for (key,value) in selection.as_object().ok_or("E_INVARIANT: actual exact original swept selection")?{
            envelope.insert(key.to_owned(),value.clone());
        }
        Ok(receipt)
    })?;
    let size=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(size)?;Ok(result)
}
pub(crate) struct WorldBoundaryWitness{pub tested:usize,pub pairs:BTreeSet<Pair>,pub triangles:usize,pub edited_components:usize}
pub(crate) fn scoped_world_witness(raw:&[u8],scene:usize,clip:Option<usize>,seconds:f64,targets:&BTreeSet<usize>,pairs:usize,
    b:&mut Budget,c:&AtomicBool)->Result<WorldBoundaryWitness>{
    let result=b.with_live_scope(|b|{
        let mut caps=RenderBudget::default();
        caps.resource_bytes=raw.len();
        caps.decoded_bytes=caps.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?);
        caps.fragment_work=caps.fragment_work.min(b.max_work.saturating_sub(b.work));
        let observed=Cell::new(0);
        let source=NativeAsset::load_geometry_witness(raw,scene,&caps,c,&observed);
        b.charge(observed.get(),c)?;let source=source?;
        if source.describe()["renderSupported"]!=true{
            return Err("E_CAPABILITY: independent original scene guard requires all active actual surface primitives".into());
        }
        let original=source.resident_bytes()?;b.reserve(original)?;
        let mut bounds=caps;
        bounds.fragment_work=bounds.fragment_work.min(b.max_work.saturating_sub(b.work));
        if let Some(clip)=clip{
            let clock=&source.describe()["animation"]["clips"][clip];
            let start=clock["start"].as_f64().ok_or("E_CLOCK: actual guarded clip start is absent")?;
            let end=clock["end"].as_f64().ok_or("E_CLOCK: actual guarded clip end is absent")?;
            if !seconds.is_finite()||seconds<start||seconds>end{
                return Err("E_CLOCK: guarded source time is outside independently reopened actual clip".into());
            }
        }
        let input=json!({"time":seconds,"animation":clip,"loopAnimation":false});
        let view=NativeView::from_value(&input)?;
        let work=Cell::new(0);
        let asset=if source.asset.rig.is_some(){
            let posed=dynamic::evaluate_observed_optics(&source.asset,&view,&bounds,c,&work,None,&mut None,&mut [],None);
            b.charge(work.get(),c)?;Arc::new(posed?)
        }else{
            if clip.is_some(){return Err("E_SCOPE: exact guarded pose requests an animation absent from this reopened scene".into());}
            Arc::clone(&source.asset)
        };
        if source.asset.rig.is_some(){let mut retained=RetainedScene(0);retained.asset(&asset)?;b.reserve(retained.0)?;}
        observe(&asset,targets,pairs,b,c)
    })?;
    b.reserve(u64::try_from(result.pairs.len())?.checked_mul(160).and_then(|n|n.checked_add(128))
        .ok_or("E_LIMIT: retained observer world geometry witnesses")?)?;
    Ok(result)
}
fn observe(asset:&Asset,targets:&BTreeSet<usize>,pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<WorldBoundaryWitness>{
    let mut count=0usize;let mut visited=BTreeSet::new();
    for instance in &asset.instances{
        b.charge(64,c)?;
        if targets.contains(&instance.node){b.reserve(64)?;visited.insert(instance.node);}
        count=count.checked_add(instance.geometry.triangles.len()).ok_or("E_LIMIT: actual posed original edit triangle extent")?;
    }
    if visited!=*targets||count==0||pairs==0{return Err("E_BINDING: exact edited object not instantiated in the independently reopened original scene".into());}
    // Each face retains its stable original node/primitive/face address.
    // Different node instances have disjoint topology even if they share
    // the same original local mesh accessor. No cross-object welding.
    b.reserve(u64::try_from(count)?.checked_mul(208).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: bounded independently reopened complete world triangle universe")?)?;
    let mut geometry=Vec::new();let mut labels=Vec::new();let mut domains=Vec::new();let mut indices=Vec::new();
    geometry.try_reserve_exact(count)?;labels.try_reserve_exact(count)?;
    domains.try_reserve_exact(count)?;indices.try_reserve_exact(count)?;
    for instance in &asset.instances{
        for (face,indexed) in instance.geometry.triangles.iter().enumerate(){
            b.charge(128,c)?;
            let label=[instance.node,instance.primitive,face];
            let points=indexed.map(|index|position(instance.world,instance.geometry.positions[index as usize]).map(f64::from));
            let vertex=geometry.len().checked_mul(3).ok_or("E_LIMIT: exact original scene corner identities")?;
            if vertex.checked_add(2).is_none(){return Err("E_LIMIT: actual independent triangle corner address".into());}
            geometry.push(points);labels.push(label);indices.push([vertex,vertex+1,vertex+2]);
            let domain=if targets.contains(&instance.node){instance.node.checked_add(1).ok_or("E_LIMIT: original edited node id")?}else{0};
            domains.push(domain);
        }
    }
    check(c)?;
    let tree=Bvh::build(count,8,|i|Ok(geometry[i]),b,c)?;
    let outcome=tree.cross_surface_intersections(&indices,&domains,pairs,pairs,b,c);
    b.release(tree.resident_bytes());drop(tree);
    let (tested,witnesses)=outcome?;
    if witnesses.len()>=pairs{return Err("E_LIMIT: complete active cross-component world guard found too many exact intersections".into());}
    b.reserve(u64::try_from(witnesses.len())?.checked_mul(160).ok_or("E_LIMIT: exact world guard witnesses")?)?;
    let mut actual=BTreeSet::new();
    for [a,z] in witnesses{b.charge(96,c)?;let mut pair=[labels[a],labels[z]];pair.sort();actual.insert(pair);}
    Ok(WorldBoundaryWitness{tested,pairs:actual,triangles:count,edited_components:visited.len()})
}
