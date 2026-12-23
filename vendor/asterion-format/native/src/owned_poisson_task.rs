//! Reassemble the actual authenticated per-component outputs of an E03
//! measured-scene task. Each producer owns a separate finite solve; this
//! operator never accepts a provisional mesh or copies unmeasured geometry.
use super::{array,count,Policy};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn extend(target:&mut Vec<Value>,witness:&Value,component:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if witness.is_null(){return Ok(());}
    let rows=array(&witness["components"])?;
    if rows.len()!=1||rows[0]["component"]!=*component{return Err("E_BINDING: stage depth witness belongs to another component".into());}
    let bytes=crate::native_program::value_bytes(&rows[0],b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
    target.push(rows[0].clone());
    Ok(())
}

pub(crate) fn assemble(plan:&Value,parts:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        let p=Policy::read(policy)?;
        let rows=array(&plan["solidReconstruction"]["components"])?;
        let parts=array(parts)?;
        if rows.len()!=parts.len()||rows.is_empty()||rows.len()>p.components{return Err("E_SCOPE: require every authenticated measured region in the exact captured scene plan".into());}
        let frame=&plan["scope"]["frame"];
        let protection=&plan["calibrationProtection"];
        let roster=if protection.is_null(){None}else{
            if protection["schema"]!="asterion.e03-depth-task-global-calibration-protection/1"||
                protection["requiredRegisteredFrames"].as_object().is_none(){
                return Err("E_EVIDENCE: compact protected original whole-scene reopening roster".into());
            }
            Some(array(&protection["sources"])?)
        };
        let mut ids=BTreeSet::new();let mut ordinals=BTreeSet::new();
        let(mut components,mut requirements,mut reports,mut open,mut closed)=(Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new());
        let mut spent=[0usize;6];
        let limits=[p.samples,p.cells,p.nodes,p.tetrahedra,p.vertices,p.faces];
        let mut material=None;
        for (row,part) in rows.iter().zip(parts){
            b.charge(96,c)?;
            if part["state"]!="reconstructed"||part["asset"]["frame"]!=*frame||
                part["asset"]["lengthUnit"]!="m"||!array(&part["asset"]["joints"])?.is_empty(){
                return Err("E_EVIDENCE: exact completed metric unrigged measured region required".into());
            }
            let instances=array(&part["asset"]["components"])?;
            let traits=array(&part["asset"]["surfaceConstruction"]["components"])?;
            let diagnostic=array(&part["components"])?;
            let source_indices=array(&row["depthSources"])?;
            let Some(name)=row["component"].as_str() else{return Err("E_BINDING: captured measured component identity".into());};
            if !ids.insert(name)||instances.len()!=1||traits.len()!=1||diagnostic.len()!=1||
                instances[0]["id"]!=row["component"]||traits[0]["component"]!=row["component"]||diagnostic[0]["component"]!=row["component"]||
                !array(&part["unconsumedDepthSources"])?.is_empty()||!array(&part["hiddenCompletionStudies"])?.is_empty(){
                return Err("E_BINDING: exact singular completed measured region cannot substitute a different scene member".into());
            }
            let actual=&diagnostic[0];
            let local=array(&actual["sourceRequest"]["depthSources"])?;
            let actual_sources=array(&actual["sources"])?;
            if local.len()!=source_indices.len()||actual_sources.len()!=local.len(){
                return Err("E_BINDING: exact original coverage per retained measured region".into());
            }
            let bytes=crate::native_program::value_bytes(actual,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
            let mut ownership=actual.clone();
            // Local evidence retains its own ordinal inside the native ray
            // witness. Only the scene audit catalogue is remapped globally.
            for (index,global) in source_indices.iter().enumerate(){
                b.charge(32,c)?;b.reserve(128)?;
                let global_ordinal=count(global)?;
                if global_ordinal>=p.sources||!ordinals.insert(global_ordinal)||count(&local[index])?!=index||
                    count(&actual_sources[index]["source"])?!=index{
                    return Err("E_BINDING: measured stages substituted or reused an original source ordinal".into());
                }
                if let Some(roster)=roster{
                    let member=roster.get(global_ordinal).ok_or("E_BINDING: exact staged original absent from whole-scene roster")?;
                    let observed=&actual_sources[index];
                    if observed["resourcePin"]!=member["resourcePin"]||observed["sourceGroup"]!=member["sourceGroup"]||
                        observed["sha256"]!=member["sha256"]||observed["independentCaptureScope"]!=member["independentPartition"]||
                        observed["partition"]!=member["independentPartition"]["role"]||observed["frame"]!=*frame{
                        return Err("E_BINDING: saved region no longer has its exact protected original depth or independent partition".into());
                    }
                    let source=super::digest(&member["sha256"])?;
                    let required=&protection["requiredRegisteredFrames"][source];
                    let registration=&observed["calibrationRegistration"];
                    if !required.is_null()&&(
                        registration["schema"]!="asterion.verified-depth-frame-registration/1"||
                        registration["exactOriginalSha256"]!=source||registration["sourceFrame"]!=required["localFrame"]||
                        registration["targetFrame"]!=required["targetFrame"]||required["targetFrame"]!=*frame||
                        required["component"]!=row["component"]||registration["registeredProjection"]!=observed["camera"]||
                        registration["heldoutWorldLandmarksUsedForFitting"]!=false||
                        registration["calibrationPixelsExcludedFromSurfaceAndFreeSpaceEvidence"]!=true||
                        required["automaticFeatureFit"]!=json!(!registration["automaticMatching"].is_null())
                        )||required.is_null()&&!registration.is_null(){
                        return Err("E_BINDING: saved region did not reopen its exact admitted camera registration".into());
                    }
                }
                ownership["sources"][index]["componentLocalSource"]=json!(index);
                ownership["sources"][index]["source"]=global.clone();
            }
            let mut source_request=actual["sourceRequest"].clone();
            source_request["depthSources"]=row["depthSources"].clone();
            if !row["topologySource"].is_null(){
                let source=count(&source_request["topologySource"])?;
                source_request["topologySource"]=source_indices.get(source).ok_or("E_BINDING: measured topology source ordinal")?.clone();
            }
            if &source_request!=row{return Err("E_BINDING: retained region did not solve the exact original reconstruction request".into());}
            ownership["sourceRequest"]=source_request;
            let resource=&actual["resourceExtents"];
            let sizes=[count(&resource["samplesAndRays"])?,count(&resource["octreeCells"])?,count(&resource["latticeNodes"])?,
                count(&resource["tetrahedra"])?,array(&instances[0]["vertices"])?.len(),array(&instances[0]["triangles"])?.len()];
            for k in 0..spent.len(){
                spent[k]=spent[k].checked_add(sizes[k]).filter(|v|*v<=limits[k])
                    .ok_or("E_LIMIT: cumulative adaptive measured scene across authenticated task stages")?;
            }
            let palette=array(&part["asset"]["materials"])?;
            if palette.len()!=1||instances[0]["material"]!=0||material.as_ref().is_some_and(|p|p!=&palette[0]){
                return Err("E_BINDING: exact measured diagnostic material must survive every geometry stage".into());
            }
            if material.is_none(){
                let bytes=crate::native_program::value_bytes(&palette[0],b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
                material=Some(palette[0].clone());
            }
            for object in [&instances[0],&traits[0]]{
                let bytes=crate::native_program::value_bytes(object,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
            }
            extend(&mut open,&part["openDepthEvidence"],&row["component"],b,c)?;
            extend(&mut closed,&part["closedDepthEvidence"],&row["component"],b,c)?;
            components.push(instances[0].clone());requirements.push(traits[0].clone());reports.push(ownership);
        }
        if ordinals.iter().copied().ne(0..ordinals.len())||roster.is_some_and(|rows|rows.len()!=ordinals.len()){
            return Err("E_BINDING: retained measured scene original ordinal roster is incomplete".into());
        }
        let open=if open.is_empty(){Value::Null}else{json!({"schema":"asterion.open-depth-export-evidence/1","components":open})};
        let closed=if closed.is_empty(){Value::Null}else{json!({"schema":"asterion.closed-depth-export-evidence/1","components":closed})};
        Ok(json!({"state":"reconstructed","asset":{"frame":frame,"lengthUnit":"m","joints":[],
            "materials":[material.ok_or("E_INVARIANT: measured scene material")?],"components":components,
            "surfaceConstruction":{"components":requirements},"extras":{"appearanceProvenance":"neutral diagnostic unless supported by calibrated original measurements"}},
            "components":reports,"hiddenCompletionStudies":[],"unconsumedDepthSources":[],
            "method":if open.is_null(){"weighted-screened-poisson-conforming-FEM"}else if closed.is_null(){"registered-open-depth-patches"}
                else{"per-component-closed-solid-or-open-depth-patch"},"openDepthEvidence":open,"closedDepthEvidence":closed,
            "aggregateMeasuredWorkspace":{"samplesAndRays":spent[0],"octreeCells":spent[1],"latticeNodes":spent[2],
                "tetrahedra":spent[3],"vertices":spent[4],"faces":spent[5]},"empiricalAcceptance":"pending"}))
    })?;
    let bytes=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;
    Ok(out)
}

#[cfg(test)] mod tests{
    use super::*;
    fn piece(component:&str,samples:usize,local:Value)->Value{
        json!({"state":"reconstructed","asset":{"frame":"world","lengthUnit":"m","joints":[],
            "materials":[{"id":"unmeasured-diagnostic-surface"}],
            "components":[{"id":component,"material":0,"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]]}],
            "surfaceConstruction":{"components":[{"component":component}]}},
            "components":[{"component":component,"sourceRequest":local,"sources":[{"source":0},{"source":1}],
                "resourceExtents":{"samplesAndRays":samples,"octreeCells":0,"latticeNodes":0,"tetrahedra":0}}],
            "openDepthEvidence":{"schema":"asterion.open-depth-export-evidence/1","components":[{"component":component,"localSources":[0,1]}]},
            "closedDepthEvidence":null,"hiddenCompletionStudies":[],"unconsumedDepthSources":[]})
    }
    #[test]
    fn actual_regions_cannot_replace_the_original_scene_roster_or_reset_total_resources()->Result<()>{
        let first=json!({"component":"first","mode":"open-depth-patch","depthSources":[0,2],"topologySource":2});
        let second=json!({"component":"second","mode":"open-depth-patch","depthSources":[1,3],"topologySource":1});
        let p=json!({"scope":{"frame":"world"},"solidReconstruction":{"components":[first,second]}});
        let a=json!({"component":"first","mode":"open-depth-patch","depthSources":[0,1],"topologySource":1});
        let z=json!({"component":"second","mode":"open-depth-patch","depthSources":[0,1],"topologySource":0});
        let mut parts=json!([piece("first",32,a),piece("second",32,z)]);
        let mut policy=crate::owned_poisson::tests::policy();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let actual=assemble(&p,&parts,&policy,&mut b,&c)?;
        assert_eq!(actual["components"][0]["sources"][1]["source"],2);
        assert_eq!(actual["components"][1]["sources"][0]["source"],1);
        assert_eq!(actual["openDepthEvidence"]["components"][0]["localSources"],json!([0,1]));
        policy["maximumSamples"]=json!(48);
        assert!(assemble(&p,&parts,&policy,&mut b,&c).is_err());
        policy["maximumSamples"]=json!(64);
        parts[0]["components"][0]["sourceRequest"]["topologySource"]=json!(0);
        assert!(assemble(&p,&parts,&policy,&mut b,&c).is_err());
        Ok(())
    }
}
