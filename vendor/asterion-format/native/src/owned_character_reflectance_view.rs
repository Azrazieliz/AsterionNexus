//! Exercises the exact fitted K01 lobe under controlled directional inputs.
//! The read model exposes local radiance, not a GGX roughness conversion.
use super::{count,positive,tuple,Point};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
const PI:f64=std::f64::consts::PI;
fn dot(a:Point,z:Point)->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn difference(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn unit(v:Point)->Option<Point>{let n=v[0].hypot(v[1]).hypot(v[2]);(n.is_finite()&&n>1e-12).then(||v.map(|x|x/n))}
fn normal([p,q,r]:[Point;3])->Option<Point>{
    let a=difference(q,p);let z=difference(r,p);
    unit([a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]])
}
fn direction(v:&Value)->Result<Point>{
    let p=tuple::<3>(v)?;
    if (dot(p,p)-1.).abs()>1e-10{return Err("E_TYPE: Character material requires a unit world-frame direction".into());}
    unit(p).ok_or_else(||"E_TYPE: finite actual material direction".into())
}
fn covers(values:&Value,data:[f64;4])->Result<bool>{
    let mut support=true;
    for (name,value) in ["halfCosine","lightCosine","viewCosine","incidentRadianceScale"].into_iter().zip(data){
        let [lo,hi]=tuple::<2>(&values[name])?;
        if lo<0.||hi>1.+1e-12||lo>hi{return Err("E_INTEGRITY: fitted material retained invalid operating-domain extrema".into());}
        // Permit equality within binary64 arithmetic, not an actual angular
        // width or perceptual interpolation tolerance.
        let guard=192.*f64::EPSILON;
        support&=lo-guard<=value&&value<=hi+guard;
    }
    Ok(support)
}

fn squared_tangents(normal:Point,half:Point,axis:usize)->Result<[f64;2]>{
    let height=normal[axis];
    let across=std::array::from_fn(|k| f64::from(u8::from(k==axis))-normal[k]*height);
    if dot(across,across)<0.0625{return Err("E_INTEGRITY: retained material tangent is singular on its fitted facet".into());}
    let tangent=unit(across).ok_or("E_INTEGRITY: retained material tangent is singular")?;
    let bitangent=super::cross(normal,tangent);
    Ok([dot(tangent,half).powi(2).min(1.),dot(bitangent,half).powi(2).min(1.)])
}
fn covers_tangents(envelope:&Value,angles:[f64;2])->Result<bool>{
    let bounds=envelope["tangentSquared"].as_array().filter(|v|v.len()==2).ok_or("E_INTEGRITY: actual fitted azimuth domain")?;
    for (bounds,value) in bounds.iter().zip(angles){
        let [lo,hi]=tuple::<2>(bounds)?;
        if lo<0.||hi>1.||lo>hi{return Err("E_INTEGRITY: actual fitted azimuth extrema".into());}
        let guard=192.*f64::EPSILON;
        if value<lo-guard||value>hi+guard{return Ok(false);}
    }
    Ok(true)
}

pub(super) fn evaluate(field:&Value,vertices:&[Point],triangles:&[[usize;3]],request:&Value,policy:&Value,
    component:&str,frame:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    if request["schema"]!="asterion.character-controlled-reflectance-view/1"||request["frame"]!=frame||request["component"]!=component{
        return Err("E_SCOPE: exact fitted Character surface and controlled view frame".into());
    }
    let feature=request["feature"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact independently fitted feature selection")?;
    let seed=count(&request["regionSeedFace"])?;
    if request["directionConvention"]!="world-unit-to-view-and-neutral-light"{
        return Err("E_SCOPE: explicit calibrated directional query convention".into());
    }
    let light=direction(&request["directionToLight"])?;let view=direction(&request["directionToView"])?;
    let scale=positive(&request["incidentRadianceScale"])?;
    if scale>1.{return Err("E_RANGE: normalized incident radiant scale".into());}
    let half=unit(std::array::from_fn(|i|light[i]+view[i]));
    let unresolved=|state:&str|json!({"state":state,"feature":feature,"regionSeedFace":seed,"samples":[],"nativeMesh":null,"canonicalMutation":false});
    if field.is_null(){return Ok(unresolved("unavailable-no-independently-tested-material"));}
    if field["schema"]!="asterion.character-regional-reflectance/1"||field["canonicalMutation"]!=false{
        return Err("E_SCOPE: use the actual independently verified Character candidate field".into());
    }
    if request["calibrationSha256"]!=field["calibrationSha256"]{
        return Err("E_SCOPE: controlled view radiometry is not the fitted calibration".into());
    }
    let regions=field["regions"].as_array().ok_or("E_INTEGRITY: actual independently tested material regions")?;
    let mut matched=None;
    for region in regions{
        b.charge(8,c)?;
        if region["feature"]==feature&&region["regionSeedFace"].as_u64()==Some(u64::try_from(seed)?){
            if matched.replace(region).is_some(){return Err("E_INTEGRITY: repeated fitted material region".into());}
        }
    }
    let Some(region)=matched.filter(|r|r["state"]=="independently-tested-material-candidate")else{
        return Ok(unresolved("unavailable-no-independently-tested-material"));
    };
    let material=&region["material"];let exponent=count(&material["directionalLobeExponent"])?;
    let specular=match material["specularModel"].as_str(){
        Some("spectrally-varying-controlled-lobe") if material["neutralSpecularStrength"].is_null()=>
            tuple::<3>(&material["spectralSpecularStrength"])?,
        Some("neutral-controlled-lobe") if material["spectralSpecularStrength"].is_null()=>
            [positive(&material["neutralSpecularStrength"])?;3],
        None if material["specularModel"].is_null()&&material["spectralSpecularStrength"].is_null()=>
            [positive(&material["neutralSpecularStrength"])?;3],
        _=>return Err("E_BINDING: retained original controlled material lobe model and channels disagree".into()),
    };
    if !(1..=128).contains(&exponent)||specular.iter().any(|s|!s.is_finite()||!(0. ..1.).contains(s))
        ||specular.iter().all(|s|*s==0.){return Err("E_INTEGRITY: fitted candidate material domain".into());}
    let oriented=match material.get("orientationModel"){
        None=>None,
        Some(model)=>{
            let axis=count(&model["worldAxis"])?;
            let v=model["attenuation"].as_array().filter(|v|v.len()==2).ok_or("E_INTEGRITY: fitted tangent attenuation")?;
            let decay=[count(&v[0])?,count(&v[1])?];
            let enrolled=policy["orientedLobeAlternatives"].as_array().is_some_and(|bank|bank.iter().any(|p|
                p["worldAxis"]==model["worldAxis"]&&p["attenuation"]==model["attenuation"]));
            if model["schema"]!="asterion.character-oriented-controlled-lobe/1"||axis>=3||decay.iter().any(|v|*v>128)
                ||decay[0]==decay[1]||!enrolled{
                return Err("E_INTEGRITY: unregistered actual oriented material model".into());
            }
            Some((axis,decay))
        },
    };
    let rows=material["diffuseFaces"].as_array().ok_or("E_INTEGRITY: fitted material facet fields")?;
    if rows.len()>count(&policy["maximumViewFaces"])?{
        return Err("E_LIMIT: actual connected fitted regions exceed approved view extent".into());
    }
    let extent=u64::try_from(rows.len())?.checked_mul(3072).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: native material response extent")?;
    let baseline=b.live_bytes;
    b.reserve(extent)?;
    let result=(||->Result<Value>{
        let mut positions=Vec::new();let mut colors=Vec::new();let mut faces=Vec::new();let mut samples=Vec::new();let mut source_faces=Vec::new();
        let mut seen=BTreeSet::<usize>::new();
        let authority=region["faces"].as_array().filter(|v|v.len()==rows.len()).ok_or("E_INTEGRITY: exact supported region incidence")?;
        let actual=authority.iter().map(count).collect::<Result<BTreeSet<_>>>()?;
        if actual.len()!=rows.len()||!actual.contains(&seed){return Err("E_INTEGRITY: exact fitted feature region shell".into());}
        for row in rows{
            b.charge(128,c)?;
            let id=count(&row["face"])?;
            if !actual.contains(&id)||!seen.insert(id){return Err("E_INTEGRITY: unbound or repeated fitted material facet".into());}
            let indices=*triangles.get(id).ok_or("E_INTEGRITY: actual fitted material shell triangle")?;
            let points=[*vertices.get(indices[0]).ok_or("E_INTEGRITY: fitted facet vertex")?,
                *vertices.get(indices[1]).ok_or("E_INTEGRITY: fitted facet vertex")?,*vertices.get(indices[2]).ok_or("E_INTEGRITY: fitted facet vertex")?];
            let normal=normal(points).ok_or("E_INTEGRITY: actual nondegenerate material facet")?;
            let light_cosine=dot(normal,light);
            let view_cosine=dot(normal,view);
            let Some(half)=half.filter(|_|light_cosine>0.&&view_cosine>0.)else{
                samples.push(json!({"face":id,"state":"unavailable-unlit-or-backfacing","linearRadianceRgb":null}));continue;
            };
            let half_cosine=dot(normal,half).clamp(0.,1.);
            let settings=[half_cosine,light_cosine,view_cosine,scale];
            if !covers(&row["fitAngularEnvelope"],settings)?{
                samples.push(json!({"face":id,"state":"unavailable-outside-fit-angle-domain","linearRadianceRgb":null}));continue;
            }
            let mut checked_envelope=covers(&row["independentCheckAngularEnvelope"],settings)?;
            let attenuation=if let Some((axis,decay))=oriented{
                b.charge(192,c)?;
                let squared=squared_tangents(normal,half,axis)?;
                if !covers_tangents(&row["fitAngularEnvelope"],squared)?{
                    samples.push(json!({"face":id,"state":"unavailable-outside-fit-azimuth-domain","linearRadianceRgb":null}));continue;
                }
                checked_envelope&=covers_tangents(&row["independentCheckAngularEnvelope"],squared)?;
                1./libm::exp(decay[0]as f64*squared[0]+decay[1]as f64*squared[1])
            }else{1.};
            let pigment=tuple::<3>(&row["linearDiffuseAlbedo"])?;
            if pigment.iter().zip(specular).any(|(&v,s)|v<0.||v+s>1.){return Err("E_INTEGRITY: finite actual pigment and specular candidate".into());}
            let directional=(exponent as f64+2.)*half_cosine.powi(exponent as i32)/(2.*PI)*attenuation;
            let radiance=std::array::from_fn::<_,3,_>(|k|scale*light_cosine*(pigment[k]/PI+specular[k]*directional));
            if radiance.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v)){
                samples.push(json!({"face":id,"state":"unavailable-outside-calibrated-radiance-domain","linearRadianceRgb":null}));continue;
            }
            // Orthographic directions and a flat facet normal imply the
            // same local response at every point. Ordinary native rendering
            // only displays it; it does not run unrelated material lighting.
            let display_points=points.map(|p|p.map(|v|v as f32));
            let exact_preview=display_points.iter().flatten().all(|v|v.is_finite())&&
                super::dot(normal,super::cross(
                    difference(display_points[1].map(f64::from),display_points[0].map(f64::from)),
                    difference(display_points[2].map(f64::from),display_points[0].map(f64::from))))>0.;
            if exact_preview{
                let base=positions.len();positions.extend(display_points);
                faces.push([base,base+1,base+2]);colors.extend([[radiance[0]as f32,radiance[1]as f32,radiance[2]as f32,1.];3]);source_faces.push(id);
            }
            samples.push(json!({"face":id,"state":"model-evaluated-within-fitted-angular-envelope",
                "linearRadianceRgb":radiance,"nativeFacetNormal":normal,"withinIndependentCheckEnvelope":checked_envelope,
                "measuredAtThisNewDirection":false,"representedByNativeMesh":exact_preview}));
        }
        let mesh=if faces.is_empty(){Value::Null}else{json!({"frame":frame,"units":"m","components":[{"id":component,"vertices":positions,"triangles":faces,
            "colors":colors,"material":0}],"materials":[{"id":"controlled-character-material-radiance","unlit":true,
                "baseColor":[1.,1.,1.,1.]}],"displayedOriginalFaces":source_faces})};
        Ok(json!({"state":if samples.iter().any(|s|!s["linearRadianceRgb"].is_null()){"controlled-material-response-available"}else{"unavailable-no-facet-in-scope"},
            "feature":feature,"regionSeedFace":seed,"samples":samples,"nativeMesh":mesh,
            "calibrationSha256":field["calibrationSha256"],
            "scope":"local unshadowed response of actual fitted pigment and directional lobe; orthographic diagnostic, no full-scene lighting or missing facet substitution",
            "canonicalMutation":false}))
    })();
    b.live_bytes=baseline;
    let result=result?;
    let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn retained_material_is_exercised_as_its_own_lobe_and_only_supported_facets_are_native(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let calibration="acquired-controlled-calibration";
        let support=json!({"halfCosine":[0.8,1.],"lightCosine":[0.8,1.],"viewCosine":[0.8,1.],"incidentRadianceScale":[0.8,1.]});
        let field=json!({"schema":"asterion.character-regional-reflectance/1","canonicalMutation":false,"calibrationSha256":calibration,
            "regions":[{"state":"independently-tested-material-candidate","feature":"ribbon","regionSeedFace":0,"faces":[0,1],
                "material":{"directionalLobeExponent":6,"neutralSpecularStrength":0.1,"diffuseFaces":[
                    {"face":0,"linearDiffuseAlbedo":[0.2,0.3,0.4],"fitAngularEnvelope":support,"independentCheckAngularEnvelope":support},
                    {"face":1,"linearDiffuseAlbedo":[0.4,0.3,0.2],"fitAngularEnvelope":support,"independentCheckAngularEnvelope":support}]}}]});
        let request=json!({"schema":"asterion.character-controlled-reflectance-view/1","frame":"rest","component":"coat",
            "feature":"ribbon","regionSeedFace":0,"directionConvention":"world-unit-to-view-and-neutral-light",
            "directionToView":[0,0,1],"directionToLight":[0,0,1],"incidentRadianceScale":1,"calibrationSha256":calibration});
        let positions=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[2.,0.,0.],[3.,0.,0.],[2.,1.,0.]];
        let faces=[[0,1,2],[3,4,5]];
        let result=evaluate(&field,&positions,&faces,&request,&json!({"maximumViewFaces":2}),"coat","rest",&mut b,&c).unwrap();
        assert_eq!(result["state"],"controlled-material-response-available");
        let actual=result["samples"][0]["linearRadianceRgb"][0].as_f64().unwrap();
        assert!((actual-0.6/PI).abs()<1e-13);
        assert_eq!(result["nativeMesh"]["displayedOriginalFaces"],json!([0,1]));
        assert_eq!(result["samples"][1]["measuredAtThisNewDirection"],false);
        assert_eq!(result["nativeMesh"]["materials"][0]["unlit"],true);
        let retained=json!({"editableMeshCandidate":true,"units":"m","frame":"rest","component":"coat",
            "shellVerification":{"state":"closed-oriented-manifold-grid-shell"},"vertices":positions,"triangles":faces,"regionalReflectance":field});
        let reopened=super::super::evaluate_retained_reflectance(&retained,&request,&json!({"maximumShellFaces":2,"maximumViewFaces":2}),&mut b,&c).unwrap();
        assert_eq!(reopened,result);
        let mut spectral=field.clone();
        spectral["regions"][0]["material"]["specularModel"]=json!("spectrally-varying-controlled-lobe");
        spectral["regions"][0]["material"]["neutralSpecularStrength"]=Value::Null;
        spectral["regions"][0]["material"]["spectralSpecularStrength"]=json!([0.03,0.06,0.15]);
        let colored=evaluate(&spectral,&positions,&faces,&request,&json!({"maximumViewFaces":2}),"coat","rest",&mut b,&c).unwrap();
        let chroma=colored["samples"][0]["linearRadianceRgb"].as_array().unwrap();
        for (observed,expected) in chroma.iter().zip([0.32/PI,0.54/PI,1.0/PI]){
            assert!((observed.as_f64().unwrap()-expected).abs()<1e-13);
        }
        let mut wrong_shell=retained;wrong_shell["triangles"][0][2]=json!(200);
        assert!(super::super::evaluate_retained_reflectance(&wrong_shell,&request,&json!({"maximumShellFaces":2,"maximumViewFaces":2}),&mut b,&c).is_err());
        let mut off=request.clone();off["directionToView"]=json!([0.75f64.sqrt(),0.,0.5]);
        let outside=evaluate(&field,&positions,&faces,&off,&json!({"maximumViewFaces":2}),"coat","rest",&mut b,&c).unwrap();
        assert_eq!(outside["state"],"unavailable-no-facet-in-scope");
        assert!(outside["nativeMesh"].is_null());
        off["calibrationSha256"]=json!("another-calibration");
        assert!(evaluate(&field,&positions,&faces,&off,&json!({"maximumViewFaces":2}),"coat","rest",&mut b,&c).is_err());
    }
    #[test]
    fn reopened_oriented_view_evaluates_azimuth_and_requires_enrolled_model(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let cal="observed-angle-calibration";
        let support=json!({"halfCosine":[0.7,1.],"lightCosine":[0.7,1.],"viewCosine":[0.7,1.],
            "incidentRadianceScale":[0.8,1.],"tangentSquared":[[0.,0.4],[0.,0.4]]});
        let model=json!({"schema":"asterion.character-oriented-controlled-lobe/1","worldAxis":0,"attenuation":[0,4]});
        let mut field=json!({"schema":"asterion.character-regional-reflectance/1","canonicalMutation":false,"calibrationSha256":cal,
            "regions":[{"state":"independently-tested-material-candidate","feature":"silk","regionSeedFace":0,"faces":[0],
                "material":{"directionalLobeExponent":6,"specularModel":"neutral-controlled-lobe","neutralSpecularStrength":0.1,
                    "orientationModel":model,"diffuseFaces":[{"face":0,"linearDiffuseAlbedo":[0.25,0.25,0.25],
                        "fitAngularEnvelope":support,"independentCheckAngularEnvelope":support}]}}]});
        let mut request=json!({"schema":"asterion.character-controlled-reflectance-view/1","frame":"rest","component":"coat",
            "feature":"silk","regionSeedFace":0,"directionConvention":"world-unit-to-view-and-neutral-light",
            "directionToView":[0.6,0,0.8],"directionToLight":[0.6,0,0.8],"incidentRadianceScale":1,"calibrationSha256":cal});
        let v=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];let t=[[0,1,2]];
        let policy=json!({"maximumViewFaces":1,"orientedLobeAlternatives":[{"worldAxis":0,"attenuation":[0,4]}]});
        let evaluate_at=|f:&Value,q:&Value,b:&mut Budget|evaluate(f,&v,&t,q,&policy,"coat","rest",b,&c);
        let along=evaluate_at(&field,&request,&mut b).unwrap();
        request["directionToView"]=json!([0,0.6,0.8]);request["directionToLight"]=request["directionToView"].clone();
        let across=evaluate_at(&field,&request,&mut b).unwrap();
        let a=along["samples"][0]["linearRadianceRgb"][0].as_f64().unwrap();
        let z=across["samples"][0]["linearRadianceRgb"][0].as_f64().unwrap();
        let diffuse=0.8*0.25/PI;
        assert!(((z-diffuse)/(a-diffuse)-(-1.44f64).exp()).abs()<1e-12);
        field["regions"][0]["material"]["diffuseFaces"][0]["fitAngularEnvelope"]["tangentSquared"][1][1]=json!(0.2);
        assert_eq!(evaluate_at(&field,&request,&mut b).unwrap()["samples"][0]["state"],"unavailable-outside-fit-azimuth-domain");
        field["regions"][0]["material"]["orientationModel"]["attenuation"]=json!([4,0]);
        assert!(evaluate_at(&field,&request,&mut b).is_err());
    }

}
