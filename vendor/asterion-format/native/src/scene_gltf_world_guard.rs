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
/// Qualify actual composed animated morph/skin surfaces against the same
/// original donor geometry, using the renderer's decoded topology and exact
/// animation evaluator. No inferred joint labels or hand-picked mesh regions.
/// Each primitive is addressed by original node+primitive and each face by
/// its original index; a newly collapsed face cannot hide behind an improved
/// unrelated face. This is sampled geometry, not an all-time collision proof.
pub(crate) fn sampled_morph_surface_continuation(donor:&[u8],composite:&[u8],scene:usize,
    targets:&BTreeSet<usize>,clock:&[f32],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut samples=0usize;let mut faces=0usize;let mut source_degenerate=0usize;let mut min_ratio:Option<f64>=None;
    if targets.is_empty(){return Ok(json!({"status":"not-applicable","sampledOnly":true}));}
    let result=b.with_live_scope(|b|->Result<()>{
        let load=|raw:&[u8],b:&mut Budget|->Result<NativeAsset>{
            let available=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes))?;
            let mut caps=RenderBudget::default();caps.resource_bytes=raw.len();caps.decoded_bytes=available;
            caps.vertices=available/12;caps.triangles=available/12;caps.nodes=available/128;
            caps.fragment_work=b.max_work.saturating_sub(b.work);
            let observed=Cell::new(0);let asset=NativeAsset::load_geometry_witness(raw,scene,&caps,c,&observed);
            b.charge(observed.get(),c)?;let asset=asset?;
            b.reserve(asset.resident_bytes()?)?;
            if asset.describe()["renderSupported"]!=true{return Err("E_CAPABILITY: actual composed morph surface renderer scope incomplete".into());}
            Ok(asset)
        };
        let source=load(donor,b)?;let candidate=load(composite,b)?;
        let source_bytes=source.resident_bytes()?;let candidate_bytes=candidate.resident_bytes()?;
        let pose=|source:&NativeAsset,resident:u64,time:f64,b:&mut Budget|->Result<Asset>{
            let clips=source.describe()["animation"]["clips"].as_array().ok_or("E_BINDING: actual composed morph animation roster")?;
            let clip=clips.len().checked_sub(1).ok_or("E_BINDING: actual composed morph animation missing")?;
            let view=NativeView::from_value(&json!({"time":time,"animation":clip,"loopAnimation":false}))?;
            let mut caps=RenderBudget::default();caps.decoded_bytes=usize::try_from(resident.checked_add(b.max_bytes.saturating_sub(b.live_bytes)).ok_or("E_LIMIT: actual morph posed witness budget")?)?;
            caps.fragment_work=b.max_work.saturating_sub(b.work);
            let observed=Cell::new(0);
            let posed=dynamic::evaluate_observed_optics(&source.asset,&view,&caps,c,&observed,None,&mut None,&mut [],None);
            b.charge(observed.get(),c)?;let posed=posed?;
            let mut retained=RetainedScene(0);retained.asset(&posed)?;b.reserve(retained.0)?;
            Ok(posed)
        };
        let check_sample=|time:f64,b:&mut Budget|->Result<(usize,usize,Option<f64>)>{
            b.with_live_scope(|b|{
                let a=pose(&source,source_bytes,time,b)?;let z=pose(&candidate,candidate_bytes,time,b)?;
                b.reserve((z.instances.len()as u64).checked_mul(96).ok_or("E_LIMIT: actual composed primitive roster")?)?;
                let by_ordinal=z.instances.iter().map(|p|((p.node,p.primitive),p)).collect::<std::collections::BTreeMap<_,_>>();
                let area=|instance:&super::Instance,face:[u32;3]|->f64{
                    let p=face.map(|v|position(instance.world,instance.geometry.positions[v as usize]).map(f64::from));
                    let u=std::array::from_fn::<_,3,_>(|i|p[1][i]-p[0][i]);let v=std::array::from_fn::<_,3,_>(|i|p[2][i]-p[0][i]);
                    let cross=[u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]];
                    cross[0].hypot(cross[1]).hypot(cross[2])
                };
                let mut seen=BTreeSet::new();let mut compared=0usize;let mut degenerate=0usize;let mut minimum=None::<f64>;
                for part in a.instances.iter().filter(|p|targets.contains(&p.node)){
                    b.charge(96,c)?;seen.insert(part.node);
                    let next=by_ordinal.get(&(part.node,part.primitive)).ok_or("E_BINDING: actual composed morph primitive omitted")?;
                    if part.geometry.triangles!=next.geometry.triangles||part.geometry.positions.len()!=next.geometry.positions.len(){return Err("E_INTEGRITY: composed morph surface topology changed".into());}
                    for &face in &part.geometry.triangles{
                        b.charge(128,c)?;let first=area(part,face);let last=area(next,face);
                        if !first.is_finite()||!last.is_finite(){return Err("E_NUMERIC: actual composed morph surface area".into());}
                        if first==0.{degenerate+=1;continue}
                        let ratio=last/first;
                        if ratio<=f64::EPSILON.sqrt(){return Err("E_EVIDENCE: composed animation newly collapses actual morph/skin surface face".into());}
                        minimum=Some(minimum.map_or(ratio,|v|v.min(ratio)));compared+=1;
                    }
                }
                if seen!=*targets{return Err("E_CAPABILITY: not every animated morph target has an actual active surface".into());}
                Ok((compared,degenerate,minimum))
            })
        };
        for (i,&tick) in clock.iter().enumerate(){
            let midpoint=clock.get(i+1).map(|&next|(f64::from(tick)+f64::from(next))*0.5);
            for time in std::iter::once(f64::from(tick)).chain(midpoint){
                let (checked,degenerate,minimum)=check_sample(time,b)?;
                faces=faces.checked_add(checked).ok_or("E_LIMIT: evaluated morph face samples")?;
                source_degenerate=source_degenerate.checked_add(degenerate).ok_or("E_LIMIT: baseline degenerate morph faces")?;
                if let Some(value)=minimum{min_ratio=Some(min_ratio.map_or(value,|v|v.min(value)));}
                samples=samples.checked_add(1).ok_or("E_LIMIT: evaluated morph surface samples")?;
            }
        }Ok(())
    });
    let (status,reason)=match result{
        Ok(()) if faces>0=>("sampled-no-new-collapse",None),
        Ok(())=>("unqualified",Some("no independently nondegenerate donor faces".to_string())),
        Err(e)=>{let text=e.to_string();if text.starts_with("E_LIMIT")||text.starts_with("E_RESOURCE_EXHAUSTED")||text.starts_with("E_CAPABILITY"){
            ("deferred-or-unsupported",Some(text))
        }else{return Err(e)}}
    };
    Ok(json!({"status":status,"reason":reason,"actualSampledPoses":samples,"comparedOriginalFaceSamples":faces,
        "baselineDegenerateFaceSamples":source_degenerate,"minimumCandidateToDonorFaceArea":min_ratio,
        "morphNodes":targets,"sampledOnly":true,"allTimeCollisionVerified":false,
        "authority":"independently reopened native donor and composed GLB geometry"}))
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

#[cfg(test)]mod sampled_morph_external_tests{
    use super::*;
    // External source-only evaluation; no asset is shipped or mandatory for
    // ordinary tests. RobotExpressive (CC0, Tomás Laulhé / Don McCurdy) is
    // one independently authored model, but no model name, node or topology
    // participates in the selection below.
    #[test]
    #[ignore="requires authorized independent animated morph GLB supplied as ASTERION_TEST_MORPH_GLB"]
    fn independently_authored_model_morph_continuation()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<30,1<<34);
        let path=std::env::var("ASTERION_TEST_MORPH_GLB")?;let raw=std::fs::read(path)?;
        let original=gltf::binary::Glb::from_slice(&raw)?;let mut data=original.bin.as_deref().ok_or("E_BINDING: independent GLB embedded resources")?.to_vec();
        let mut j:Value=serde_json::from_slice(&original.json)?;let doc=gltf::Gltf::from_slice(&raw)?.document;
        let scene=doc.default_scene().ok_or("E_BINDING: independent active model scene")?.index();
        let (node,width)=doc.nodes().find_map(|node|node.mesh().and_then(|mesh|mesh.primitives().next())
            .map(|p|(node.index(),p.morph_targets().len())).filter(|(_,count)|*count>1)).ok_or("E_BINDING: independent model morph targets")?;
        let clip=doc.animations().find(|clip|!clip.channels().any(|ch|ch.target().node().index()==node&&ch.target().property()==gltf::animation::Property::MorphTargetWeights))
            .ok_or("E_BINDING: independent body animation")?.index();
        let mut animation=j["animations"][clip].clone();
        let append=|data:&mut Vec<u8>,j:&mut Value,values:&[f32],bounds:Option<[f32;2]>|->usize{
            let start=data.len();for value in values{data.extend(value.to_le_bytes());}
            let views=j["bufferViews"].as_array_mut().unwrap();let ordinal=views.len();views.push(json!({"buffer":0,"byteOffset":start,"byteLength":values.len()*4}));
            let accessors=j["accessors"].as_array_mut().unwrap();let index=accessors.len();
            let mut item=json!({"bufferView":ordinal,"componentType":5126,"count":values.len(),"type":"SCALAR"});
            if let Some([a,z])=bounds{item["min"]=json!([a]);item["max"]=json!([z]);}accessors.push(item);index
        };
        let input=append(&mut data,&mut j,&[0.,0.5,1.],Some([0.,1.]));
        let mut values=vec![0.;width*3];let output=append(&mut data,&mut j,&values,None);
        let sampler=animation["samplers"].as_array().unwrap().len();animation["samplers"].as_array_mut().unwrap().push(json!({"input":input,"output":output,"interpolation":"LINEAR"}));
        animation["channels"].as_array_mut().unwrap().push(json!({"sampler":sampler,"target":{"node":node,"path":"weights"}}));
        j["animations"].as_array_mut().unwrap().push(animation);
        j["buffers"][0]["byteLength"]=json!(data.len());
        let donor=crate::owned_codec::pack_glb(&j,&data,&mut b,&c)?;
        values[width]=0.2;values[width+1]=0.1;values[2*width+1]=0.2;
        let offset=data.len()-values.len()*4;
        for (index,value) in values.into_iter().enumerate(){data[offset+index*4..offset+index*4+4].copy_from_slice(&value.to_le_bytes());}
        let candidate=crate::owned_codec::pack_glb(&j,&data,&mut b,&c)?;
        let witness=sampled_morph_surface_continuation(&donor,&candidate,scene,&BTreeSet::from([node]),&[0.,0.19,0.5,0.71,1.],&mut b,&c)?;
        eprintln!("independent source model: actual reopened morphology witness {witness}");
        assert_eq!(witness["status"],"sampled-no-new-collapse");assert_eq!(witness["actualSampledPoses"],9);
        assert!(witness["comparedOriginalFaceSamples"].as_u64().unwrap_or(0)>0);
        Ok(())
    }
}
