//! Measured alternate-pose correspondence on a retained Character body.
//! An inferred chart follows only its actual measured seam, never a guessed
//! interior rig. Independent observations are not used to fit either source.
use super::{count,positive,tuple,weighted_source,exact_seam,Piece,Point,Range};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Box3=[Range;3];
type Face=[Box3;3];
fn array(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or("E_BINDING: attached body pose array incidence".into())}
fn indices(v:&Value)->Result<[usize;3]>{
    let r=array(v)?;
    if r.len()!=3{return Err("E_BINDING: exact oriented measured body triangle".into());}
    Ok([count(&r[0])?,count(&r[1])?,count(&r[2])?])
}
fn edge(a:usize,z:usize)->[usize;2]{if a<z{[a,z]}else{[z,a]}}
fn complete<T>(row:[Option<T>;3])->Option<[T;3]>{let [a,z,q]=row;Some([a?,z?,q?])}
fn nondegenerate(points:Face)->bool{
    let a:[Range;3]=std::array::from_fn(|k|points[1][k].sub(points[0][k]));
    let z:[Range;3]=std::array::from_fn(|k|points[2][k].sub(points[0][k]));
    (0..3).any(|k|{let i=(k+1)%3;let j=(k+2)%3;let area=a[i].mul(z[j]).sub(a[j].mul(z[i]));
        area.defined&&(area.low>0.||area.high<0.)})
}
fn union_intersection(a:Box3,z:Box3)->Option<Box3>{
    let overlap:[Range;3]=std::array::from_fn(|k|Range::interval(a[k].low.max(z[k].low),a[k].high.min(z[k].high)));
    overlap.iter().all(|v|v.defined).then_some(overlap)
}
#[derive(Clone,Copy)]
struct Cell{bounds:Option<Box3>,sources:u16,disputed:bool}
impl Cell{
    const EMPTY:Self=Self{bounds:None,sources:0,disputed:false};
    fn observed(bounds:Box3,sources:u16)->Self{Self{bounds:Some(bounds),sources,disputed:false}}
    fn merge(self,z:Self)->Self{
        let sources=self.sources|z.sources;
        if self.disputed||z.disputed{return Self{bounds:None,sources,disputed:true};}
        let bounds=match(self.bounds,z.bounds){
            (Some(a),Some(z))=>union_intersection(a,z), (a,z)=>a.or(z),
        };
        Self{bounds,sources,disputed:bounds.is_none()&&self.bounds.is_some()&&z.bounds.is_some()}
    }
}
pub(super) fn originals(value:&Value)->impl Iterator<Item=&Value>{
    value.as_array().into_iter().flatten().chain((!value.is_null()&&!value.is_array()).then_some(value))
}
fn read_capture(record:&Value,permit:&Value,grant:&Value,request:&Value,rest:&Value,pieces:&[Piece],
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<Option<Box3>>>>{
        let _=super::super::digest_pin(&record["sourceMediaSha256"])?;
        let _=super::super::digest_pin(&record["registeredPoseSha256"])?;
        let key=|v:&Value|v.as_str().is_some_and(|s|!s.is_empty()&&s.len()<=256);
        let ancestry=&record["captureLineage"];
        let valid_ancestry=key(ancestry)||ancestry.as_array().is_some_and(|rows|(1..=64).contains(&rows.len())&&rows.iter().all(key));
        if permit["schema"]!="asterion.character-attached-body-pose-policy/1"||
            record["schema"]!="asterion.character-attached-body-measured-pose/1"||
            record["partition"]!="heldout"||record["epistemic"]!="measured-metric-native-correspondence"||
            !key(&record["evidenceRoot"])||record["evidenceRoot"]==grant["evidenceRoot"]||
            record["evidenceRoot"]!=permit["evidenceRoot"]||record["sourceMediaSha256"]!=permit["sourceMediaSha256"]||
            record["registeredPoseSha256"]!=permit["registeredPoseSha256"]||record["registeredPoseSha256"]==grant["registeredPoseSha256"]||
            record["registeredRestPoseSha256"]!=grant["registeredPoseSha256"]||record["restCandidateDigest"]!=grant["candidateDigest"]||
            record["bareConfigurationSha256"]!=grant["bareConfigurationSha256"]||record["characterForm"]!=grant["characterForm"]||
            record["component"]!=grant["component"]||record["frame"]!=request["frame"]||record["units"]!="m"||
            !key(&record["sourceWork"])||!valid_ancestry||
            super::super::body_rig::digest("K01-attached-body-heldout-pose/v1",record,b,c)?
                !=permit["observationDigest"].as_str().ok_or("E_SCOPE: exact attached alternate-pose digest")?{
            return Err("E_SCOPE: independent exact same-form alternate-pose evidence for this retained rest body".into());
        }
        // Do not admit a re-labeled source already used to complete or
        // validate this patch, even when it has a new evidence root.
        let original_inputs=request["vertices"].as_array().into_iter().flatten()
            .chain(["occlusionCapture","shapeReference"].into_iter().filter_map(|key|request.get(key)))
            .chain(request["textureCaptures"].as_array().into_iter().flatten())
            .chain(super::prior_completion_captures(request)).filter(|v|!v.is_null());
        for acquisition in original_inputs{
            b.charge(32,c)?;
            if super::attached_rig::overlaps_capture(record,acquisition,b,c)?{
                return Err("E_EVIDENCE: alternate pose reuses a hidden patch capture ancestor or reconstruction observation".into());
            }
        }
        // A changed label cannot reuse any raw original that produced the
        // immutable rest geometry. Legacy sources without a retained pin
        // roster are still checked by the explicit capture evidence above.
        let owns=|pin:&Value|->bool{
            [&record["evidenceRoot"],&record["sourceMediaSha256"],&record["sourceWork"],ancestry].contains(&pin)
                ||ancestry.as_array().is_some_and(|items|items.contains(pin))
        };
        for pin in request["retainedBodyAttachment"]["candidate"]["originalCapturePins"].as_array().into_iter().flatten(){
            b.charge(96,c)?;
            if owns(pin){return Err("E_EVIDENCE: alternate pose reuses a retained measured rest source".into());}
        }
        let max_error=positive(&permit["maximumPositionErrorMetres"])?;
        let original=array(&rest["components"])?;let charts=array(&record["components"])?;
        let extras=pieces.len().checked_sub(original.len()).ok_or("E_LIMIT: retained measured charts plus inferred patch")?;
        if charts.len()!=original.len()||extras==0||pieces.iter().skip(original.len()).any(|p|
            !matches!(p.family,"inferred-hidden-patch"|"independently-measured-registration-collar")){
            return Err("E_BINDING: alternate pose must keep original measured component incidence".into());
        }
        b.reserve(u64::try_from(charts.len())?.checked_mul(64).ok_or("E_LIMIT: alternate measured source chart storage")?)?;
        let mut positions=Vec::new();
        positions.try_reserve_exact(charts.len())?;
        for (part,observed) in original.iter().zip(charts){
            let rows=array(&observed["vertices"])?;
            if observed["component"]!=part["id"]||observed["triangles"]!=part["triangles"]||rows.len()!=array(&part["vertices"])?.len(){
                return Err("E_BINDING: alternate pose changed stable original component, vertex or oriented face addresses".into());
            }
            b.reserve(u64::try_from(rows.len())?.checked_mul(112).and_then(|v|v.checked_add(128))
                .ok_or("E_LIMIT: measured alternate-pose vertex enclosures")?)?;
            let mut observed_positions=Vec::new();
            observed_positions.try_reserve_exact(rows.len())?;
            for vertex in rows{
                b.charge(48,c)?;
                if vertex.is_null(){observed_positions.push(None);continue;}
                let error=positive(&vertex["maximumPositionErrorMetres"])?;
                if vertex["state"]!="observed-registered-metric"||error>max_error{
                    return Err("E_EVIDENCE: bounded independently observed alternate-pose vertex".into());
                }
                let point=tuple::<3>(&vertex["position"])?;
                let bounds=point.map(|v|Range::exact(v).add(Range::interval(-error,error)));
                if bounds.iter().any(|v|!v.defined){return Err("E_NUMERIC: alternate-pose evidence bound is not finite".into());}
                observed_positions.push(Some(bounds));
            }
            positions.push(observed_positions);
        }
    Ok(positions)
}
pub(super) struct Observation<'a>{
    pose:&'a Value,source_rows:Vec<&'a Value>,is_bank:bool,minimum:usize,
    faces:BTreeSet<(usize,usize)>,disputed_faces:BTreeSet<(usize,usize)>,
    boundary_vertices:BTreeMap<(usize,usize),Cell>,measured_edges:BTreeSet<(usize,[usize;2])>,
}
impl<'a> Observation<'a>{
    pub(super) fn read(record:&'a Value,grant:&'a Value,request:&Value,rest:&Value,pieces:&[Piece],assembled:&Value,
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let bank=&grant["poseObservationBank"];
        let is_bank=!bank.is_null();
        let one=&grant["poseObservation"];
        let (records,permits,minimum)=if is_bank{
            let records=array(record)?;let permits=array(&bank["originals"])?;
            let min=count(&bank["minimumIndependentSourcesPerVertex"])?;
            if bank["schema"]!="asterion.character-attached-body-pose-bank-policy/1"||!one.is_null()
                ||!(2..=8).contains(&records.len())||permits.len()!=records.len()||!(1..=records.len()).contains(&min){
                return Err("E_SCOPE: bounded original alternate-pose measurement bank".into());
            }
            (records,permits,min)
        }else{(std::slice::from_ref(record),std::slice::from_ref(one),1)};
        let pose=&permits[0]["registeredPoseSha256"];
        let mut positions=Vec::<Vec<Cell>>::new();let mut enrolled:Vec<&Value>=Vec::new();
        b.reserve(u64::try_from(records.len())?.checked_mul(144).ok_or("E_LIMIT: retained original pose source bank")?)?;
        for (i,(row,permit)) in records.iter().zip(permits).enumerate(){
            b.charge(96,c)?;
            if &permit["registeredPoseSha256"]!=pose||row["registeredPoseSha256"]!=*pose{
                return Err("E_SCOPE: complementary pose captures must describe the same registered alternate pose".into());
            }
            for other in &enrolled{
                if super::attached_rig::overlaps_capture(row,other,b,c)?{
                    return Err("E_EVIDENCE: alternate pose bank repeats an original work, media digest or capture lineage".into());
                }
            }
            b.with_live_scope(|b|->Result<()>{
                let decoded=read_capture(row,permit,grant,request,rest,pieces,b,c)?;
                if i==0{
                    let total=decoded.iter().try_fold(0u64,|n,component|->Result<u64>{
                        n.checked_add(u64::try_from(component.len())?.checked_mul(128)
                            .and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: aggregate registered alternate positions")?)
                            .ok_or_else(||"E_LIMIT: aggregate registered alternate positions".into())
                    })?;
                    // The aggregate state is retained after this scope; reserve
                    // its concurrent workspace alongside the decoded capture.
                    b.reserve(total)?;
                    positions=decoded.iter().map(|rows|vec![Cell::EMPTY;rows.len()]).collect();
                }
                for (part,source) in positions.iter_mut().zip(decoded){
                    b.charge(u64::try_from(part.len())?.checked_mul(64).ok_or("E_LIMIT: actual original alternate position correspondence")?,c)?;
                    for (slot,sample) in part.iter_mut().zip(source){
                        if let Some(bounds)=sample{*slot=slot.merge(Cell::observed(bounds,1u16<<i));}
                    }
                }
                Ok(())
            })?;
            if i==0{
                let retained=positions.iter().try_fold(0u64,|n,component|->Result<u64>{
                    Ok(n.checked_add(u64::try_from(component.capacity())?.checked_mul(128)
                        .and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: live aggregate recorded pose ranges")?)
                        .ok_or("E_LIMIT: live aggregate recorded pose ranges")?)
                })?;
                b.reserve(retained)?;
            }
            enrolled.push(row);
        }
        for slots in &mut positions{for slot in slots{
            b.charge(24,c)?;
            if slot.sources.count_ones()<u32::try_from(minimum)?&&!slot.disputed{slot.bounds=None;}
        }}
        let mut result=Self{pose,source_rows:enrolled,is_bank,minimum,
            faces:BTreeSet::new(),disputed_faces:BTreeSet::new(),boundary_vertices:BTreeMap::new(),measured_edges:BTreeSet::new()};
        let components=array(&assembled["nativeBody"]["components"])?;
        let maps=array(&assembled["sourceMaps"])?;
        if components.len()!=maps.len(){return Err("E_INTEGRITY: alternate pose needs actual parallel stitched incidence".into());}
        for (part,(component,map)) in components.iter().zip(maps).enumerate(){
            let faces=array(&component["triangles"])?;let refs=array(&map["faceSources"])?;
            let corners=array(&component["vertices"])?;
            if faces.len()!=refs.len()||map["component"]!=component["id"]{
                return Err("E_INTEGRITY: actual oriented stitched face maps".into());
            }
            for (face,(triangle,source)) in faces.iter().zip(refs).enumerate(){
                b.charge(48,c)?;
                if source["sourceKind"]=="inferred-hidden-patch"||source["sourceKind"]==super::registration_collar::FAMILY{continue;}
                if source["sourceKind"]!="retained-measured-body"{return Err("E_INTEGRITY: actual measured alternate face scope".into());}
                let src=count(&source["sourcePatchIndex"])?;
                let original_face=count(&source["sourceFace"])?;
                let piece=pieces.get(src).filter(|p|p.family=="retained-measured-body")
                    .ok_or("E_INTEGRITY: original measured source to attached alternate face")?;
                let src_indices=*piece.faces.get(original_face).ok_or("E_INTEGRITY: original oriented measured face")?;
                let rows=positions.get(src).ok_or("E_INTEGRITY: alternate measured source positions")?;
                let source_cells=src_indices.map(|k|rows[k]);
                let posed=complete(source_cells.map(|sample|sample.bounds));
                if !is_bank&&posed.is_none_or(|coordinates|!nondegenerate(coordinates)){continue;}
                let ids=indices(triangle)?;
                let src_points=src_indices.map(|v|piece.vertices[v]);
                let mut transported=[Cell::EMPTY;3];
                for (i,&id) in ids.iter().enumerate(){
                    let actual:Point=tuple(corners.get(id).ok_or("E_INTEGRITY: actual attached pose output corner")?)?;
                    let weights=exact_seam::source_corner_weights(actual,src_points,b,c)?
                        .ok_or("E_INTEGRITY: measured posed chart would leave its original affine incidence")?;
                    let active=[0,1,2].map(|k|weights[k]!=[0.,0.]);
                    let mask=(0..3).filter(|&k|active[k]).fold(0u16,|bank,k|bank|source_cells[k].sources);
                    let disputed=(0..3).any(|k|active[k]&&source_cells[k].disputed);
                    let missing=(0..3).any(|k|active[k]&&source_cells[k].bounds.is_none());
                    transported[i]=if disputed||missing{Cell{bounds:None,sources:mask,disputed}}
                        else{
                            let points=source_cells.map(|sample|sample.bounds.unwrap_or([Range::exact(0.);3]));
                            let bounds=weighted_source(weights.map(|[low,high]|Range::interval(low,high)),points)?;
                            Cell::observed(bounds.map(|[low,high]|Range::interval(low,high)),mask)
                        };
                }
                let complete_face=posed.is_some_and(nondegenerate)&&complete(transported.map(|v|v.bounds)).is_some_and(nondegenerate);
                if !is_bank&&!complete_face{continue;}
                b.reserve(1024)?;
                for i in 0..3{
                    let corner=transported[i];
                    result.boundary_vertices.entry((part,ids[i])).and_modify(|prior|*prior=prior.merge(corner)).or_insert(corner);
                    if complete_face||is_bank&&corner.bounds.is_some()&&transported[(i+1)%3].bounds.is_some(){
                        result.measured_edges.insert((part,edge(ids[i],ids[(i+1)%3])));
                    }
                }
                if complete_face{result.faces.insert((part,face));}
                if transported.iter().any(|v|v.disputed){result.disputed_faces.insert((part,face));}
            }
        }
        Ok(result)
    }
    fn evidence(&self,mask:u16)->Value{
        json!(self.source_rows.iter().enumerate().filter(|(i,_)|mask&(1u16<<*i)!=0)
            .map(|(_,row)|json!({"root":row["evidenceRoot"],"sourceMediaSha256":row["sourceMediaSha256"],
                "sourceWork":row["sourceWork"],"captureLineage":row["captureLineage"]})).collect::<Vec<_>>())
    }
    pub(super) fn coverage(&self,assembled:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if !self.is_bank{return Ok(Value::Null);}
        let components=array(&assembled["nativeBody"]["components"])?;
        let maps=array(&assembled["sourceMaps"])?;
        let mut rows=Vec::new();
        for (id,(part,map)) in components.iter().zip(maps).enumerate(){
            let faces=array(&part["triangles"])?;
            let refs=array(&map["faceSources"])?;
            let mut observed=Vec::new();let mut contested=Vec::new();let mut partial=Vec::new();let mut unknown=Vec::new();
            for (face,tri) in faces.iter().enumerate(){
                b.charge(96,c)?;b.reserve(64)?;
                let ids=indices(tri)?;
                let corners=ids.map(|v|self.boundary_vertices.get(&(id,v)).copied().unwrap_or(Cell::EMPTY));
                if corners.iter().any(|row|row.disputed)||self.disputed_faces.contains(&(id,face)){contested.push(face);}
                else if self.faces.contains(&(id,face)){observed.push(face);}
                else if corners.iter().any(|row|row.bounds.is_some()){partial.push(face);}
                else{unknown.push(face);}
            }
            if refs.len()!=faces.len(){return Err("E_INTEGRITY: pose coverage must preserve actual native body incidence".into());}
            b.reserve(1024)?;
            rows.push(json!({"component":part["id"],"observedOriginalPoseFaces":observed,"conflictedPoseFaces":contested,
                "partiallyObservedPoseFaces":partial,"unobservedPoseFaces":unknown}));
        }
        b.reserve(u64::try_from(self.source_rows.len())?.checked_mul(32768).ok_or("E_LIMIT: original alternate pose coverage sources")?)?;
        Ok(json!({"schema":"asterion.character-attached-body-observed-pose-coverage/1","registeredPoseSha256":self.pose,
            "minimumIndependentSourcesPerVertex":self.minimum,"poseOriginals":self.evidence((1u16<<self.source_rows.len())-1),
            "components":rows,"inferredInteriorQualified":false,
            "unseenOrConflictingGeometryNotInvented":true,"wholeBodyPoseClaimed":false,"canonicalMutation":false}))
    }
    pub(super) fn sample(&self,component:usize,face:usize,ids:[usize;3],coordinate:Point,child:[Range;3],inferred:bool,
        b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.charge(96,c)?;
        let mut used=[0;3];let mut len=0usize;
        for i in 0..3{if coordinate[i]>0.{used[len]=i;len+=1;}}
        let complete_face=self.faces.contains(&(component,face));
        let on_measured_edge=len==2&&self.measured_edges.contains(&(component,edge(ids[used[0]],ids[used[1]])));
        let region=len==1||on_measured_edge;
        let supported=if inferred{region}else{complete_face||self.is_bank&&region};
        let source=self.source_rows[0];
        let mut mask=0u16;let mut disputed=false;let mut missing=false;
        let mut corners=[[Range::exact(0.);3];3];
        for &i in &used[..len]{
            let v=self.boundary_vertices.get(&(component,ids[i])).copied().unwrap_or(Cell::EMPTY);
            mask|=v.sources;disputed|=v.disputed;
            if let Some(observed)=v.bounds{corners[i]=observed;}else{missing=true;}
        }
        if self.is_bank{
            b.reserve(u64::try_from(mask.count_ones())?.checked_mul(32768).ok_or("E_LIMIT: sampled original alternate pose evidence")?)?;
        }
        let decorate=|mut value:Value|{
            if self.is_bank{value["independentOriginalsUsedOrDisputed"]=self.evidence(mask);}
            value
        };
        let unresolved=|state|decorate(json!({"state":state,"posedWorldPositionBoundsMetres":null,
            "registeredPoseSha256":self.pose,"sourceEvidenceRoot":if self.is_bank{Value::Null}else{source["evidenceRoot"].clone()},
            "canonicalMutation":false}));
        if self.is_bank&&disputed{return Ok(unresolved("unresolved-conflicting-independent-posed-originals"));}
        if !supported{return Ok(unresolved(if inferred{"unresolved-inferred-interior-or-unmeasured-seam-pose"}
            else{"unresolved-no-independently-measured-original-posed-face"}));}
        if missing{return Ok(unresolved(if self.is_bank{"unresolved-missing-independent-posed-original-support"}
            else{"unresolved-conflicting-or-unobserved-posed-seam-support"}));}
        Ok(decorate(json!({"state":if inferred{"inferred-locator-on-independently-measured-posed-seam"}
                else if complete_face{"correspondence-on-independently-measured-posed-original-face"}
                else{"correspondence-on-independently-measured-posed-original-edge-or-vertex"},
            "posedWorldPositionBoundsMetres":weighted_source(child,corners)?,"registeredPoseSha256":self.pose,
            "sourceEvidenceRoot":if self.is_bank{Value::Null}else{source["evidenceRoot"].clone()},
            "sourceMediaSha256":if self.is_bank{Value::Null}else{source["sourceMediaSha256"].clone()},
            "underlyingInferredAnatomyBecomesMeasured":false,"heldoutUsedForFitting":false,
            "unifiedRigBound":false,"canonicalMutation":false})))
    }
}
