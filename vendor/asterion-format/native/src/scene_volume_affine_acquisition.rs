//! A measured world-affine passive absorbing medium, fitted to independent
//! first metric moments of actual closed-shell ray chords. Native renderer
//! replay remains separate from the interval inverse and from basic GLB.
use super::{check,digest,json,label,parse_original,point,positive,prepare_material,rows,volume_absorption,Budget,Measurement,Point,Range,Result,Value};
use crate::owned_mechanics::interval::log_range;
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

type Row=[Range;7];
fn independent_fit(matrix:&mut [Row],maximum_width:f64,b:&mut Budget,c:&AtomicBool)->Result<[[Range;4];3]>{
    if matrix.len()<4{return Err("E_UNIDENTIFIED: four independently resolved chord moments for spatial absorption".into());}
    for column in 0..4{
        let separation=|p:Range|if !p.defined||p.low<=0.&&p.high>=0.{0.}else{p.low.abs().min(p.high.abs())};
        let mut best=column;let mut magnitude=0.0;
        for (row,v) in matrix.iter().enumerate().skip(column){
            b.charge(8,c)?;let distance=separation(v[column]);
            if distance>magnitude{best=row;magnitude=distance;}
        }
        if magnitude<=1e-10{return Err("E_UNIDENTIFIED: original metric chord and first moments lack full rank".into());}
        matrix.swap(column,best);
        let pivot=matrix[column];let factor=pivot[column];
        for (i,row) in matrix.iter_mut().enumerate(){
            if i==column{continue;}
            let m=row[column].div(factor);
            b.charge(192,c)?;
            for axis in column+1..7{row[axis]=row[axis].sub(m.mul(pivot[axis]));}
            row[column]=Range::exact(0.);
        }
        for axis in column+1..7{matrix[column][axis]=pivot[axis].div(factor);}
        matrix[column][column]=Range::exact(1.);
    }
    for row in matrix.iter().skip(4){
        b.charge(32,c)?;
        if row[4..].iter().any(|v|!v.defined||v.low>0.||v.high<0.){
            return Err("E_UNACCEPTED: measured fit rays do not share one actual affine absorption field".into());
        }
    }
    let out=std::array::from_fn(|k|std::array::from_fn(|i|matrix[i][k+4]));
    if out.iter().flatten().any(|v|!v.defined||v.high-v.low>maximum_width){
        return Err("E_UNIDENTIFIED: calibrated first-moment material coefficients are insufficiently determined".into());
    }
    if !out.iter().any(|v|v[1..].iter().any(|a|a.low>0.||a.high<0.)){
        return Err("E_UNIDENTIFIED: independent ray evidence does not establish spatially varying absorption".into());
    }
    Ok(out)
}
fn material(origin:Point,base:Point,gradient:[Point;3])->Value{
    json!({"id":"qualified-world-affine-absorption","base_color":[1,1,1,0],"alphaMode":"BLEND",
        "nativeVolumeAbsorption":{"schema":"asterion.native-world-affine-absorption-coefficient/1",
            "inverseMetresLinearRGB":base,"originWorldMetres":origin,"gradientInverseSquareMetresLinearRGB":gradient}})
}
fn band(row:Measurement,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
    let mut rhs=[Range::exact(0.);3];
    for (k,target) in rhs.iter_mut().enumerate(){*target=log_range(row.compatible[k],b,c)?.neg();}
    Ok(rhs)
}
pub(crate) fn acquire(asset:&Value,sources:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        let frame=label(&asset["frame"])?;
        let input=rows(sources)?;
        if input.len()<3||input.len()>128{return Err("E_LIMIT: bounded affine absorbing original calibration cohort".into());}
        let mut seen=BTreeSet::new();let mut calibrations=BTreeSet::new();
        let mut captures=Vec::new();
        for raw in input{
            check(c)?;
            if raw.pointer("/bytes/nativeBytes").is_none(){return Err("E_EVIDENCE: actual registered affine specimen original bytes".into());}
            let (value,computed)=parse_original(raw,b,c)?;
            let extent=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent.checked_add(512).ok_or("E_LIMIT: affine absorption original receipt memory")?)?;
            b.charge(extent.div_ceil(32)+1,c)?;
            let pin=&raw["resourcePin"];
            if raw["sha256"]!=computed.as_str()||pin["sha256"]!=computed.as_str()||
                ["namespace","revision","object"].iter().any(|key|pin.get(*key).and_then(Value::as_str).is_none_or(str::is_empty))||
                !seen.insert(computed)||!calibrations.insert(digest(&value["calibrationSha256"])?.to_owned())||
                value["schema"]!="asterion.calibrated-isolated-affine-transmission-original/1"||value["frame"]!=frame||
                value["scatteringRefractionAndSurfaceLossAbsent"]!=true{
                return Err("E_EVIDENCE: exact separate original pin and actual affine straight-through calibration in one frame".into());
            }
            captures.push((value,pin));
        }
        let first=&captures[0].0;
        let settings=&first["acquisitionPolicy"];
        if settings["schema"]!="asterion.e03-world-affine-shell-absorption-acquisition/1"||
            settings["nativeVolumePolicy"]["schema"]!="asterion.native-posed-affine-absorption/1"||
            settings["measurementLaw"]!="unscattered-nonrefracting-calibrated-transmission"{
            return Err("E_AUTHORITY: actual signed affine Beer-Lambert acquisition domain".into());
        }
        let volume=volume_absorption::Policy::read(&settings["nativeVolumePolicy"])?;
        let target=label(&first["component"])?;
        let origin=point(&settings["originWorldMetres"])?.map(|v|f64::from(v as f32));
        if origin.iter().any(|v|!v.is_finite()){return Err("E_RANGE: exact finite native affine origin".into());}
        let width=positive(&settings["maximumCompatibleCoefficientWidth"])?;
        let sigma=positive(&settings["maximumMeasuredResidualSigma"])?;
        let novelty=point(&settings["minimumIndependentWorldMomentDifferences"])?;
        let chord_novelty=positive(&settings["minimumIndependentPathLengthDifferenceMetres"])?;
        if novelty.iter().any(|m|*m<=0.){return Err("E_AUTHORITY: independent world moment difference resolution".into());}
        let difference=[chord_novelty,novelty[0],novelty[1],novelty[2]];
        let max=usize::try_from(settings["maximumMeasuredRays"].as_u64().filter(|n|(5..=100_000).contains(n)).ok_or("E_LIMIT: signed affine ray count")?)?;
        let min=usize::try_from(settings["minimumRaysPerOriginal"].as_u64().filter(|n|*n>0).ok_or("E_LIMIT: minimum affine-ray coverage per original")?)?;
        let render_rays=settings["maximumNativePreviewRays"].as_u64().filter(|n|(1..=8_000_000).contains(n)).ok_or("E_LIMIT: signed affine preview ray grant")?;
        if sigma>10.||min>max{return Err("E_AUTHORITY: exact bounded measured affine material admission".into());}
        let candidates=rows(&asset["components"])?;
        let mut matches=candidates.iter().enumerate().filter(|(_,v)|v["id"]==target);
        let (slot,component)=matches.next().ok_or("E_BINDING: actual source metric affine specimen")?;
        if matches.next().is_some()||asset["lengthUnit"]!="m"||!asset["timeline"].is_null()||
            ["parentComponent","transform","nodeTransform","localTransform","rotation","translation","scale","faceMaterials","colors","weights","joint_indices"]
                .iter().any(|k|component.get(*k).is_some_and(|v|!v.is_null()&&!v.as_array().is_some_and(Vec::is_empty))){
            return Err("E_SCOPE: uniquely registered static closed diagnostic absorbing specimen".into());
        }
        let original=usize::try_from(component["material"].as_u64().ok_or("E_BINDING: diagnostic native affine material index")?)?;
        if rows(&asset["materials"])?.get(original).is_none_or(|v|v["id"]!="unmeasured-diagnostic-surface"){
            return Err("E_AUTHORITY: measured affine attenuation cannot overwrite another native material authority".into());
        }
        let probe=prepare_material(component,super::material([1.;3]),volume,b,c)?;
        let mut mat=Vec::new();let mut source_moments=Vec::<[Range;4]>::new();let mut fit_rows=Vec::new();let mut fit_captures=0usize;let mut heldout=0usize;let mut total=0usize;
        for (v,pin) in &captures{
            check(c)?;
            if v["acquisitionPolicy"]!=*settings||v["component"]!=target{
                return Err("E_EVIDENCE: affine light and detector originals must agree on their registered shell and calibration bounds".into());
            }
            let rays=rows(&v["rays"])?;
            if rays.len()<min{return Err("E_EVIDENCE: actual affine camera original lacks independently measured spatial rays".into());}
            total=total.checked_add(rays.len()).filter(|n|*n<=max).ok_or("E_LIMIT: calibrated affine deployed ray inventory")?;
            match v["partition"].as_str(){
                Some("heldout")=>heldout+=1,
                Some("fit")=>{
                    fit_captures+=1;
                    fit_rows.push(json!({"resource":pin,"calibrationSha256":v["calibrationSha256"],"fitRays":rays.len()}));
                    for raw in rays{
                        b.reserve(512)?;
                        let measured=Measurement::read(raw,sigma)?;
                        let row=b.with_live_scope(|b|{
                            let path=probe.trace(measured.ray,b,c)?;
                            let moments=path.measured_moments(measured.detector,origin,b,c)?;
                            let observed=band(measured,b,c)?;
                            Ok(std::array::from_fn(|i|if i<4{moments[i]}else{observed[i-4]}))
                        })?;
                        source_moments.push([row[0],row[1],row[2],row[3]]);
                        mat.push(row);
                    }
                },
                _=>return Err("E_EVIDENCE: separate fit and heldout affine detector originals".into()),
            }
        }
        if fit_captures<2||heldout==0{return Err("E_EVIDENCE: different scientific fitting calibrations and separately measured heldout optics".into());}
        let enclosures=independent_fit(&mut mat,width,b,c)?;
        let midpoint=|v:Range|f64::from((v.low+(v.high-v.low)*0.5)as f32);
        let coefficient=enclosures.map(|p|p.map(midpoint));
        if coefficient.iter().flatten().any(|v|!v.is_finite()){
            return Err("E_UNIDENTIFIED: actual affine coefficients must survive native floating representation".into());
        }
        let base=coefficient.map(|p|p[0]);let gradient=coefficient.map(|p|[p[1],p[2],p[3]]);
        let law=material(origin,base,gradient);
        let mut held=Vec::new();
        let mut witnesses=Vec::new();
        b.reserve((heldout as u64).checked_mul(4096).ok_or("E_LIMIT: durable independent affine original witness set")?)?;
        b.with_live_scope(|b|{
            // Independently prepare actual decoded native material and
            // enforce passivity at all vertices of the actual posed volume.
            let actual=prepare_material(component,law.clone(),volume,b,c)?;
            for (v,pin) in &captures{
                let rays=rows(&v["rays"])?;let is_heldout=v["partition"]=="heldout";let mut max_residual=0f64;let mut independently_observed=false;
                for raw in rays{
                    let measured=Measurement::read(raw,sigma)?;
                    b.with_live_scope(|b|{
                        let path=actual.trace(measured.ray,b,c)?;
                        let moments=path.measured_moments(measured.detector,origin,b,c)?;
                        if is_heldout&&!independently_observed{
                            let mut distinct=true;
                            for previous in &source_moments{
                                b.charge(32,c)?;
                                if !moments.into_iter().zip(*previous).zip(difference).any(|((x,z),gap)|
                                    (x.low-z.high).max(z.low-x.high)>=gap){distinct=false;break;}
                            }
                            independently_observed=distinct;
                            if distinct{
                                let extent=crate::native_program::value_bytes(raw,16384,0)?;
                                b.charge(extent.div_ceil(8)+1,c)?;
                                witnesses.push(json!({"resource":pin,"calibrationSha256":v["calibrationSha256"],
                                    "originalRay":raw,"actualMomentEnclosures":moments.map(|v|[v.low,v.high])}));
                            }
                        }
                        let observed=path.at(Some([measured.detector;2]),b,c)?;
                        for k in 0..3{
                            let target=measured.accepted[k];let value=f64::from(observed[k]);
                            if value<target.low||value>target.high{
                                return Err("E_UNACCEPTED: actual affine Beer-Lambert renderer fails independently metered original path".into());
                            }
                            max_residual=max_residual.max((value-(target.low+target.high)*0.5).abs());
                        }Ok(())
                    })?;
                }
                if is_heldout&&!independently_observed{
                    return Err("E_EVIDENCE: held-out optical original needs an actually different measured world chord or moment".into());
                }
                if is_heldout{held.push(json!({"resource":pin,"calibrationSha256":v["calibrationSha256"],
                    "rendererComparedRays":rays.len(),"independentWorldMomentObservable":true,"maximumAbsoluteTransmissionResidual":max_residual}));}
            }Ok(())
        })?;
        let bytes=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_add(16384).ok_or("E_LIMIT: retained actual affine native editable volume")?)?;
        let mut result=asset.clone();
        let materials=result["materials"].as_array_mut().ok_or("E_TYPE: actual affine native material palette")?;
        let next=materials.len();materials.push(law.clone());
        result["components"][slot]["material"]=json!(next);
        let actual_boundary=component_boundary(component,b,c)?;
        let mut proof=json!({"schema":"asterion.observed-native-affine-absorption/1","component":target,
            "actualWorldBoundarySha256":actual_boundary,"retainedHeldoutRayWitnesses":witnesses,"maximumMeasuredResidualSigma":sigma,
            "worldAnchoredMeasuredField":true,
            "actualNativeVolumeAbsorption":law["nativeVolumeAbsorption"],"worldChordMomentRank":4,
            "fitCoefficientEnclosures":enclosures.map(|p|p.map(|v|[v.low,v.high])),
            "fitOriginals":fit_rows,"heldoutOriginals":held,"heldoutUsedForFitting":false,
            "exactGeometryPathUsedByRenderer":true,"nativeVolumePolicy":settings["nativeVolumePolicy"],
            "renderLighting":{"ambient":[0,0,0],"directional":[],"exposure":1,"toneMap":"linear",
                "directionalShadow":{"schema":"asterion.native-directional-hard-shadow/1","maximumRays":render_rays,
                    "maximumIntersectionsPerRay":1,"surfaceBiasMetres":0,
                    "volumeAbsorption":settings["nativeVolumePolicy"],"attenuateCameraBackground":true}},
            "conventionalReadback":"not-claimed-for-spatially-affine-world-chord-length"});
        proof["sealedReopenDigest"]=json!(replay_digest(&proof,b,c)?);
        result["extras"]["asterionMeasuredAffineAbsorption"]=proof.clone();
        Ok(json!({"asset":result,"independentObservation":proof}))
    })?;
    b.reserve(crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(out)
}

fn component_boundary(component:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let v=rows(&component["vertices"])?;
    let t=rows(&component["triangles"])?;
    if component.get("faces").is_some_and(|f|f!=&component["triangles"]){
        return Err("E_BINDING: unambiguous actual measured affine shell triangle incidence".into());
    }
    b.charge((v.len() as u64+t.len() as u64).checked_mul(80).ok_or("E_LIMIT: exact native world boundary hash")?,c)?;
    volume_absorption::boundary_digest(v.len(),t.len(),|i|Ok(point(&v[i])?.map(|v|v as f32)),
        |i|Ok(serde_json::from_value::<[u32;3]>(t[i].clone())?),c)
}
fn replay_digest(proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let extent=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(extent.checked_mul(4).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: exact sealed affine original evidence")?)?;
        b.charge(extent.div_ceil(8)+1,c)?;
        crate::operative::digest("e03-measured-affine-volume-replay/v1",&json!({"proof":proof["schema"],"component":proof["component"],
            "boundary":proof["actualWorldBoundarySha256"],"law":proof["actualNativeVolumeAbsorption"],
            "nativePolicy":proof["nativeVolumePolicy"],"fit":proof["fitOriginals"],"heldout":proof["heldoutOriginals"],
            "witnesses":proof["retainedHeldoutRayWitnesses"],"sigma":proof["maximumMeasuredResidualSigma"]}))
    })
}
pub(crate) fn verify_saved(asset:&Value,loaded:&super::NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let proof=&asset["extras"]["asterionMeasuredAffineAbsorption"];
        let name=label(&proof["component"])?;
        let shell=rows(&asset["components"])?.iter().find(|v|v["id"]==name).ok_or("E_BINDING: exact saved measured affine volume")?;
        let boundary=component_boundary(shell,b,c)?;
        let seal=replay_digest(proof,b,c)?;
        if proof["schema"]!="asterion.observed-native-affine-absorption/1"||proof["worldChordMomentRank"]!=4||
            proof["worldAnchoredMeasuredField"]!=true||proof["exactGeometryPathUsedByRenderer"]!=true||
            proof["heldoutUsedForFitting"]!=false||proof["sealedReopenDigest"]!=seal.as_str()||
            proof["actualWorldBoundarySha256"]!=boundary.as_str()||
            loaded.describe()["measuredNativeAffineShell"]["boundarySha256"]!=boundary.as_str(){
            return Err("E_EVIDENCE: exact world-bounded affine material and independent measurement link".into());
        }
        let origin=point(&proof["actualNativeVolumeAbsorption"]["originWorldMetres"])?;
        let policy=volume_absorption::Policy::read(&proof["nativeVolumePolicy"])?;
        let sigma=positive(&proof["maximumMeasuredResidualSigma"])?;
        let witnessed=rows(&proof["retainedHeldoutRayWitnesses"])?;
        let heldout=rows(&proof["heldoutOriginals"])?;
        if witnessed.is_empty()||witnessed.len()!=heldout.len(){return Err("E_EVIDENCE: bounded independent affine witness from each distinct held-out original".into());}
        let actual=volume_absorption::Volumes::prepare(&loaded.asset,&super::NativeView::default(),Some(policy),b,c)?
            .ok_or("E_BINDING: actual reopened native affine shell")?;
        let mut sources=BTreeSet::new();
        for witness in witnessed{
            b.charge(128,c)?;
            let pin=&witness["resource"];let sha=digest(&pin["sha256"])?;
            if !sources.insert(sha)||!heldout.iter().any(|h|h["resource"]==*pin&&
                h["calibrationSha256"]==witness["calibrationSha256"]&&h["independentWorldMomentObservable"]==true){
                return Err("E_EVIDENCE: actual independent held-out affine original correspondence changed".into());
            }
            let measurement=Measurement::read(&witness["originalRay"],sigma)?;
            b.with_live_scope(|b|{
                let path=actual.trace(measurement.ray,b,c)?;
                let moments=path.measured_moments(measurement.detector,origin,b,c)?;
                if witness["actualMomentEnclosures"]!=json!(moments.map(|v|[v.low,v.high])){
                    return Err("E_BINDING: reopened native affine world chord moments do not match the metered source".into());
                }
                let native=path.at(Some([measurement.detector;2]),b,c)?;
                if native.iter().zip(measurement.accepted).any(|(v,r)|f64::from(*v)<r.low||f64::from(*v)>r.high){
                    return Err("E_UNACCEPTED: saved native affine material fails independent original optical replay".into());
                }Ok(())
            })?;
        }
        Ok(json!({"schema":"asterion.e03-native-saved-affine-optical-closure/1",
            "state":"reopened-native-affine-structure-and-original-paths","mechanism":"isolated-reopened-native-world-moment-and-radiometry",
            "sealedReopenDigest":seal,"actualWorldBoundarySha256":boundary,"heldoutOriginalsReopened":sources.len(),
            "heldoutUsedForFitting":false,"worldAnchoredMeasuredField":true,"conventionalExportAvailable":false}))
    })
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn differently_registered_metric_chords_recover_affine_attenuation_and_reopen_native_preview()->Result<()>{
        let base=[0.55,0.80,1.05];
        let gradient=[[0.32,0.1,0.14],[-0.29,0.14,0.05],[0.10,-0.25,0.11]];
        let setting=json!({"schema":"asterion.e03-world-affine-shell-absorption-acquisition/1",
            "measurementLaw":"unscattered-nonrefracting-calibrated-transmission","originWorldMetres":[0.5,0.5,0.5],
            "maximumCompatibleCoefficientWidth":0.005,"maximumMeasuredResidualSigma":3,"maximumMeasuredRays":32,
            "minimumRaysPerOriginal":1,"minimumIndependentWorldMomentDifferences":[0.025,0.025,0.025],
            "minimumIndependentPathLengthDifferenceMetres":0.03,"maximumNativePreviewRays":100000,
            "nativeVolumePolicy":{"schema":"asterion.native-posed-affine-absorption/1","maximumIndependentShellPairs":1000,
                "maximumCrossingsPerRay":32,"maximumPathLengthUncertaintyMetres":1e-6,"maximumOpticalDepthUncertainty":1e-5}});
        let ray=|origin:Point,direction:Point,midpoint:Point,length:f64|{
            let actual=std::array::from_fn::<_,3,_>(|k|{
                let depth=(0..3).fold(base[k],|v,j|v+gradient[k][j]*(midpoint[j]-0.5))*length;
                (-depth).exp()
            });
            json!({"originMetres":origin,"direction":direction,"detectorDistanceMetres":5,"unclipped":true,
                "withoutSpecimenLinearRgb":[1,1,1],"throughSpecimenLinearRgb":actual,
                "withoutSpecimenSigma":[1e-6,1e-6,1e-6],"throughSpecimenSigma":[1e-6,1e-6,1e-6]})
        };
        let first=ray([0.2,0.3,-1.],[0.,0.,1.],[0.2,0.3,0.5],1.);
        let second=ray([0.8,0.3,-1.],[0.,0.,1.],[0.8,0.3,0.5],1.);
        let third=ray([0.2,0.65,-1.],[0.,0.,1.],[0.2,0.65,0.5],1.);
        let fourth=ray([-1.,0.25,0.75],[1.,0.,0.],[0.5,0.25,0.75],1.);
        let unseen=ray([-0.625,0.46,-1.],[0.6,0.,0.8],[0.5,0.46,0.5],1.25);
        let original=|index:u8,partition:&str,rays:Value|->Result<Value>{
            let bytes=serde_json::to_vec(&json!({"schema":"asterion.calibrated-isolated-affine-transmission-original/1",
                "frame":"world","component":"glass","partition":partition,"calibrationSha256":format!("{index:064x}"),
                "scatteringRefractionAndSurfaceLossAbsent":true,"acquisitionPolicy":setting,"rays":rays}))?;
            let sha=super::super::hash(&bytes);
            Ok(json!({"bytes":{"nativeBytes":bytes},"sha256":sha,"resourcePin":{
                "namespace":"meter","revision":"fixed","object":format!("source-{index}"),"sha256":sha}}))
        };
        let a=original(1,"fit",json!([first,second]))?;
        let z=original(2,"fit",json!([third,fourth]))?;
        let held=original(3,"heldout",json!([unseen]))?;
        let mesh=json!({"frame":"world","lengthUnit":"m","joints":[],"materials":[{"id":"unmeasured-diagnostic-surface"}],
            "components":[{"id":"glass","material":0,
                "vertices":[[0,0,0],[1,0,0],[1,1,0],[0,1,0],[0,0,1],[1,0,1],[1,1,1],[0,1,1]],
                "triangles":[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,4,7],[0,7,3],[1,2,6],[1,6,5],[0,1,5],[0,5,4],[3,7,6],[3,6,2]]}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(128<<20,200_000_000);
        let result=acquire(&mesh,&json!([a,z,held]),&mut b,&c)?;
        let proof=&result["independentObservation"];
        assert_eq!(proof["worldChordMomentRank"],4);
        assert_eq!(proof["heldoutOriginals"][0]["rendererComparedRays"],1);
        let fitted=&proof["actualNativeVolumeAbsorption"]["gradientInverseSquareMetresLinearRGB"];
        for (expected,actual) in gradient.into_iter().zip(rows(fitted)?){
            assert!(expected.into_iter().zip(point(actual)?).all(|(x,y)|(x-y).abs()<0.001));
        }
        let renderer=super::super::RenderBudget::default();
        let scene=super::super::NativeAsset::from_mesh(&result["asset"],Value::Null,&renderer,&c)?;
        assert!(scene.describe()["measuredNativeVolumePreview"].is_object());
        let mut replay=Budget::new(128<<20,200_000_000);
        let receipt=verify_saved(&result["asset"],&scene,&mut replay,&c)?;
        assert_eq!(receipt["schema"],"asterion.e03-native-saved-affine-optical-closure/1");
        assert_eq!(receipt["heldoutOriginalsReopened"],1);
        let mut altered=result["asset"].clone();
        altered["extras"]["asterionMeasuredAffineAbsorption"]["retainedHeldoutRayWitnesses"][0]["originalRay"]["detectorDistanceMetres"]=json!(4);
        assert!(verify_saved(&altered,&scene,&mut replay,&c).is_err());
        let mut posed=(*scene.asset).clone();
        posed.instances[0].world[3][0]+=0.01;
        let policy=volume_absorption::Policy::read(&proof["nativeVolumePolicy"])?;
        assert!(volume_absorption::Volumes::prepare(&posed,&super::super::NativeView::default(),Some(policy),&mut replay,&c).is_err());
        let mut b=Budget::new(128<<20,200_000_000);
        assert!(acquire(&mesh,&json!([a,z,original(3,"heldout",json!([first]))?]),&mut b,&c).is_err());
        Ok(())
    }
}
