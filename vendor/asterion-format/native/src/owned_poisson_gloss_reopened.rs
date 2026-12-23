//! Independent held-out angular replay against an actual decoded conventional
//! mesh, active geometry and standard material. No construction fitting or
//! fitted shader samples are reused. The shared exact ray predicate and
//! original-camera enrollment preserve common geometric measurement rules.
use super::{array,atlas,count,dot,finite,positive,vector,Budget,Bvh,Capture,Point,Policy,Result,Sample,SceneFace,Value};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

struct Material{tint:Point,roughness:f64,ior:f64,specular:Option<(f64,Point)>}
enum Diffuse{Vertex(Vec<Point>),Atlas{data:atlas::Atlas,face_base:usize}}
impl Diffuse{
    fn color(&self,s:&Sample)->Option<Point>{match self{
        Self::Vertex(colors)=>Some(std::array::from_fn(|i|dot(s.weights,s.indices.map(|j|colors[j][i])))),
        Self::Atlas{data,face_base}=>data.color(s,s.hit.index.checked_sub(*face_base)?),
    }}
}
struct Attr{normals:Vec<Point>,diffuse:Diffuse,material:Option<Material>,roughness_bytes:Option<Vec<u8>>}
impl Attr{
    fn roughness_at(&self,s:&Sample)->Option<(u32,f64)>{
        let bytes=self.roughness_bytes.as_ref()?;
        let Diffuse::Atlas{data,face_base}= &self.diffuse else{return None;};
        let tap=data.domain.tap(s,s.hit.index.checked_sub(*face_base)?)?;
        Some((*data.domain.chart_ids.get(tap)?,f64::from(f32::from(*bytes.get(tap*4+1)?)/255.)))
    }
}
fn unit(v:Point)->Result<Point>{
    let d=v[0].hypot(v[1]).hypot(v[2]);
    if !d.is_finite()||d<1e-8{return Err("E_EXPORT: active optical readback requires a finite surface or observation direction".into());}
    Ok(v.map(|n|n/d))
}
fn scalar_default(value:&Value,default:f64)->Result<f64>{
    if value.is_null(){return Ok(default);}
    value.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_EXPORT: finite actual decoded standard optical parameter".into())
}
fn actual_optical(material:&Value,known_atlas:bool,spatial:bool)->Result<Material>{
    let p=&material["pbrMetallicRoughness"];
    let factor=vector::<4>(&p["baseColorFactor"])?;
    if factor[3]!=1.||factor[..3].iter().any(|v|!(0. ..=1.).contains(v))||scalar_default(&p["metallicFactor"],1.)?!=0.||
        p.get("baseColorTexture").is_some()!=known_atlas||p.get("metallicRoughnessTexture").is_some()!=spatial||
        !material["normalTexture"].is_null()||!material["emissiveTexture"].is_null()||
        material["emissiveFactor"].as_array().is_some_and(|colors|colors.iter().any(|v|v.as_f64()!=Some(0.)))||
        !material["extensions"]["KHR_materials_unlit"].is_null()||
        material["alphaMode"].as_str().is_some_and(|s|s!="OPAQUE"){
        return Err("E_EXPORT: reopened captured gloss needs the actual opaque nonemissive ordinary dielectric law".into());
    }
    let roughness=scalar_default(&p["roughnessFactor"],1.)?;
    let ior=scalar_default(&material["extensions"]["KHR_materials_ior"]["ior"],1.5)?;
    if !(0. ..=1.).contains(&roughness)||ior<1.{
        return Err("E_EXPORT: actual decoded angular material outside the controlled measurable profile".into());
    }
    let specular=material.pointer("/extensions/KHR_materials_specular").map(|value|->Result<_>{
        if value.as_object().is_none_or(|v|v.len()!=2){return Err("E_EXPORT: calibrated colored lobe has only its actual authored factor and tint".into());}
        let strength=scalar_default(&value["specularFactor"],-1.)?;
        let rgb:Point=vector(&value["specularColorFactor"])?;
        if !(0. ..=1.).contains(&strength)||rgb.iter().any(|v|*v<0.){return Err("E_EXPORT: passive actual portable colored Fresnel".into());}
        Ok((strength,rgb))
    }).transpose()?;
    Ok(Material{tint:[factor[0],factor[1],factor[2]],roughness:roughness.max(0.04),ior,specular})
}

fn read_texture(decoded:&Value,info:&Value,width:usize,height:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if info["texCoord"].as_u64().unwrap_or(0)!=0||!info["extensions"].is_null(){
        return Err("E_EXPORT: actual fused UV receiver changed the calibrated coordinate mapping".into());
    }
    let tex=&decoded["document"]["textures"][count(&info["index"])?];
    let sampler=&decoded["document"]["samplers"][count(&tex["sampler"])?];
    if sampler["minFilter"]!=9728||sampler["magFilter"]!=9728||sampler["wrapS"]!=33071||sampler["wrapT"]!=33071{
        return Err("E_EXPORT: actual decoded fitted texture changed its observed texel addressing".into());
    }
    let bitmap=&decoded["images"][count(&tex["source"])?];
    if bitmap["state"]!="materialized"||bitmap["mime"]!="image/png"{
        return Err("E_EXPORT: actual decoded fused texture pixels are not embedded losslessly".into());
    }
    let n=width.checked_mul(height).ok_or("E_LIMIT: decoded actual measured texture extent")?;
    let pixels=b.with_live_scope(|b|->Result<Vec<u8>>{
        let raw=array(&bitmap["bytes"]["nativeBytes"])?;
        b.reserve(u64::try_from(raw.len())?)?;let mut encoded=Vec::new();encoded.try_reserve_exact(raw.len())?;
        for chunk in raw.chunks(65536){
            b.charge(u64::try_from(chunk.len())?,c)?;
            for octet in chunk{encoded.push(u8::try_from(octet.as_u64().ok_or("E_TYPE: actual decoded atlas PNG byte")?)?);}
        }
        let decoded=crate::owned_video::decode_image(&encoded,image::ImageFormat::Png,n,n,
            Some((u32::try_from(width)?,u32::try_from(height)?)),b,c)?;
        Ok(decoded.into_raw())
    })?;
    b.reserve(u64::try_from(pixels.capacity())?)?;
    Ok(pixels)
}

fn read_spatial_roughness(decoded:&Value,actual:&Value,diffuse:&Diffuse,proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let Diffuse::Atlas{data,..}=diffuse else{return Err("E_EXPORT: opened roughness chart has no actual decoded matching UV domain".into());};
    let map=proof["chartGreenBytes"].as_object().ok_or("E_EVIDENCE: exact calibrated chart-to-standard-green values")?;
    let mut values=BTreeMap::new();
    for (id,v) in map{
        b.charge(16,c)?;b.reserve(128)?;
        let key=id.parse::<u32>()?;
        if key.to_string()!=*id{return Err("E_EVIDENCE: canonical calibrated roughness chart ID".into());}
        values.insert(key,u8::try_from(count(v)?)?);
    }
    if values.len()!=array(&proof["chartFits"])?.len()||values.len()<2{
        return Err("E_EVIDENCE: matched portable roughness and independent chart fit incidence".into());
    }
    let mut corresponding=BTreeSet::new();
    for fit in array(&proof["chartFits"])?{
        b.charge(16,c)?;b.reserve(128)?;
        let chart=u32::try_from(count(&fit["chart"])?)?;let code=u8::try_from(count(&fit["greenLinearRoughnessByte"])?)?;
        if !corresponding.insert(chart)||values.get(&chart)!=Some(&code)||
            fit["roughness"].as_f64()!=Some(f64::from(f32::from(code)/255.)){
            return Err("E_EVIDENCE: actual standard green does not match chart's independently supported fit factor".into());
        }
    }
    let raw=read_texture(decoded,&actual["pbrMetallicRoughness"]["metallicRoughnessTexture"],data.domain.width,data.domain.height,b,c)?;
    for (index,pixel) in raw.chunks_exact(4).enumerate(){
        b.charge(16,c)?;
        if pixel!=[0,data.domain.chart_scalar(index,&values)?,0,255]{
            return Err("E_EXPORT: actual decoded standard linear-roughness green bytes, metallic blue or chart boundary changed".into());
        }
    }
    Ok(raw)
}


fn read_atlas(decoded:&Value,material:&Value,part:&Value,component:&Value,proof:&Value,
    settings:&atlas::Settings,b:&mut Budget,c:&AtomicBool)->Result<atlas::Atlas>{
    if proof["schema"]!="asterion.e03-original-fused-uv-texture/1"||count(&proof["width"])?!=settings.width||
        count(&proof["height"])?!=settings.height{
        return Err("E_EVIDENCE: actual enrolled UV texel domain disagrees with the immutable sampled authority".into());
    }
    let info=&material["pbrMetallicRoughness"]["baseColorTexture"];
    let n=settings.width.checked_mul(settings.height).ok_or("E_LIMIT: decoded actual measured texture extent")?;
    let pixels=read_texture(decoded,info,settings.width,settings.height,b,c)?;
    b.reserve(u64::try_from(n)?)?;
    let domain=b.with_live_scope(|b|->Result<_>{
        let indices=array(&part["indices"])?;
        b.reserve(u64::try_from(indices.len())?.checked_mul(96).ok_or("E_LIMIT: observation of decoded optical UV incidence")?)?;
        let faces=json!(indices.chunks_exact(3).collect::<Vec<_>>());
        atlas::Domain::build(&part["uv"],&faces,&component["uvCharts"],settings,b,c)
    })?;
    let domain_bytes=u64::try_from(n)?.checked_mul(4).and_then(|v|v.checked_add(u64::try_from(array(&part["uv"]).ok()?.len()).ok()?.checked_mul(32)?))
        .and_then(|v|v.checked_add(u64::try_from(array(&part["indices"]).ok()?.len()).ok()?.checked_mul(4)?))
        .ok_or("E_LIMIT: actual reopened UV atlas index memory")?;
    b.reserve(domain_bytes)?;
    let mut support=vec![false;n];let mut last=0usize;let mut known=0usize;
    for range in array(&proof["measuredSupportRanges"])?{
        b.charge(32,c)?;
        let pair=array(range)?;
        if pair.len()!=2{return Err("E_EVIDENCE: exact measured texel support range".into());}
        let a=count(&pair[0])?;let z=count(&pair[1])?;
        if a<last||a>=z||z>n{return Err("E_EVIDENCE: actual calibrated support ranges escape the decoded atlas".into());}
        for index in a..z{
            b.charge(8,c)?;
            if !domain.has_single_chart(index)||pixels[index*4+3]!=255{
                return Err("E_EXPORT: claimed original support is not in an unambiguous actual decoded opaque atlas chart".into());
            }
            support[index]=true;known+=1;
        }
        last=z;
    }
    if known!=count(&proof["qualifiedTexels"])?{return Err("E_EVIDENCE: actual measured support incidence changed".into());}
    Ok(atlas::Atlas{domain,pixels,support})
}
/// Independent evaluation of the same exposed dielectric model, written
/// directly as a single reflected radiance equation instead of using the
/// fitting solver's interval specular-transfer and Fresnel-strips code.
fn prediction(normal:Point,outgoing:Point,to_light:Point,incident:Point,material:&Material,roughness:f64,base:Point)->Result<Point>{
    let n=unit(normal)?;let v=unit(outgoing)?;let l=unit(to_light)?;
    let ni=dot(n,l).clamp(0.,1.);let no=dot(n,v).clamp(0.0001,1.);
    let h=unit(std::array::from_fn(|i|v[i]+l[i]))?;
    let nh=dot(n,h).clamp(0.,1.);let vh=dot(v,h).clamp(0.,1.);
    let optical=((material.ior-1.)/(material.ior+1.)).powi(2);
    let grazing=(1.-vh).powi(5);
    let fresnel=if let Some((strength,color))=material.specular{
        color.map(|tint|strength*((1.-grazing)*(optical*tint).min(1.)+grazing))
    }else{[optical+(1.-optical)*grazing;3]};
    let reflected_flux=fresnel.into_iter().fold(0.,f64::max);
    let r4=roughness.powi(4);
    let d=r4/(std::f64::consts::PI*((1.-nh*nh)+r4*nh*nh).powi(2)).max(1e-8);
    let k=(1.+roughness).powi(2)/8.;
    let visible=(ni/(ni*(1.-k)+k))*(no/(no*(1.-k)+k));
    let mut result=[0.;3];
    for i in 0..3{
        let reflected=fresnel[i]*d*visible/(4.*ni*no).max(1e-8);
        result[i]=finite(incident[i]*ni*((1.-reflected_flux)*material.tint[i]*base[i]/std::f64::consts::PI+reflected))?;
    }
    Ok(result)
}
fn measure(s:&Sample,obs:&super::gloss::Observation<'_>,attr:&Attr,faces:&[SceneFace],tree:&Bvh,margin:f64,used:&mut BTreeSet<usize>,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.charge(220,c)?;
    if !obs.clipped[s.pixel].as_bool().ok_or("E_EVIDENCE: original independently registered clipping mask")?||
        s.hit.barycentric_bounds.iter().any(|w|w[0]<margin){return Ok(None);}
    let [a,z,q]=faces[s.hit.index].points;
    let u:Point=std::array::from_fn(|i|z[i]-a[i]);let v:Point=std::array::from_fn(|i|q[i]-a[i]);
    let plane=unit([u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]])?;
    let n=unit(std::array::from_fn(|k|dot(s.weights,s.indices.map(|j|attr.normals[j][k]))))?;
    let out=unit(s.ray.direction.map(|v|-v))?;
    if dot(n,out)<=0.{return Ok(None);}
    let Some(color)=attr.diffuse.color(s)else{return Ok(None);};
    let material=attr.material.as_ref().ok_or("E_EXPORT: active opened directional material lobe")?;
    let roughness=if attr.roughness_bytes.is_some(){let Some((_,r))=attr.roughness_at(s)else{return Ok(None);};r}else{material.roughness};
    let mut expected=[0.;3];let mut illuminated=false;
    for i in 0..obs.emitter_count(){
        b.charge(320,c)?;
        let Some(incident)=obs.incidence(i,s.hit.position)?else{continue;};
        if dot(plane,incident.direction)<=0.||dot(n,incident.direction)<=0.||
            tree.closest(incident.visibility_ray,incident.visibility_interval,&[s.hit.index],b,c)?.is_some(){continue;}
        let contribution=prediction(n,out,incident.direction,incident.radiance,material,roughness,color)?;
        for k in 0..3{expected[k]=finite(expected[k]+contribution[k])?;}
        used.insert(i);illuminated=true;
    }
    if !illuminated{return Ok(None);}
    let sigma:Point=vector(&obs.sigma[s.pixel])?;
    if sigma.iter().any(|n|*n<=0.){return Err("E_EVIDENCE: angular replay needs original nonzero channel uncertainty".into());}
    let mut maximum=0f64;
    for i in 0..3{maximum=maximum.max(finite((expected[i]-s.color[i]).abs()/sigma[i])?);}
    Ok(Some(maximum))
}

pub(super) fn observe(asset:&Value,decoded:&Value,inputs:&Value,target:Option<&str>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|{
        let policy=Policy::read(&inputs["policy"])?;
        let signed=&inputs["policy"]["directionalGloss"];
        let angle_limits=if signed.is_null(){None}else{Some((positive(&signed["maximumRadianceResidualSigma"])?,
            positive(&signed["minimumInteriorBarycentricWeight"])?,count(&signed["minimumDepthMatchedPixelsPerView"])?,
            count(&signed["maximumRetainedAngularSamples"])?))};
        let atlas_settings=inputs["policy"].get("originalUvTexture").filter(|v|!v.is_null()).map(atlas::Settings::read).transpose()?;
        let allowed_diffuse=inputs["policy"].get("maximumHeldoutReflectanceResidualSigma").map(positive).transpose()?;
        let sources=array(&inputs["sources"])?;
        let bindings=array(&inputs["receipts"])?;
        let reports=array(&asset["extras"]["asterionCapturedAppearance"])?;
        let components=array(&asset["components"])?;
        let mut angular=BTreeMap::new();
        for row in reports{
            b.charge(32,c)?;
            if row["directionalGloss"].is_null()&&row["uvTexture"].is_null()&&row["environmentViews"].as_array().is_none_or(Vec::is_empty){continue;}
            let key=row["component"].as_str().ok_or("E_EVIDENCE: actual optically observed component identity")?;
            if target.is_some_and(|expected|key!=expected){continue;}
            b.reserve(128)?;
            if angular.insert(key,row).is_some(){return Err("E_EVIDENCE: repeated actual angular material receipt".into());}
        }
        let mut faces=Vec::new();let mut per_mesh=BTreeMap::new();
        let nodes=array(&decoded["nodes"])?;
        let roots=array(&decoded["document"]["scenes"][count(&decoded["document"]["scene"])?]["nodes"])?;
        let mut active=BTreeSet::new();
        for node in roots{b.charge(8,c)?;b.reserve(64)?;active.insert(count(node)?);}
        for part in array(&decoded["parts"])?{
            b.charge(96,c)?;
            let owner=count(&part["mesh"])?;
            let node=nodes.get(owner).ok_or("E_EXPORT: actual opened angular mesh instance")?;
            let component=components.get(owner).ok_or("E_EXPORT: unsupported active opened mesh index")?;
            if !active.contains(&owner)||node["name"]!=component["id"]||node["mesh"].as_u64()!=Some(owner as u64)||
                !node["skin"].is_null()||!array(&node["children"])?.is_empty()||
                node["matrix"]!=json!([[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]])||part["mode"]!="Triangles"{
                return Err("E_EXPORT: angular replay assumes the same exact static open metric frame as independent captures".into());
            }
            if let Some(material)=part["material"].as_u64(){
                let entry=&decoded["document"]["materials"][usize::try_from(material)?];
                if entry["alphaMode"].as_str().is_some_and(|s|s!="OPAQUE"){
                    return Err("E_EXPORT: independently assembled angular visibility cannot treat a transparent transfer surface as opaque".into());
                }
            }
            let face_base=faces.len();
            let positions=array(&part["vertices"])?;let indices=array(&part["indices"])?;
            let opened_normals=part["normals"].as_array().filter(|v|!v.is_empty());
            if opened_normals.is_some_and(|v|v.len()!=positions.len()){
                return Err("E_EXPORT: actual decoded scene normal incidence".into());
            }
            if indices.len()%3!=0{return Err("E_EXPORT: actual reopened optical triangle incidence".into());}
            let extent=u64::try_from(indices.len()/3)?.checked_mul(240).ok_or("E_LIMIT: decoded exact angular ray scene triangles")?;
            b.reserve(extent)?;faces.try_reserve(indices.len()/3)?;
            for triangle in indices.chunks_exact(3){
                b.charge(96,c)?;
                let local=[count(&triangle[0])?,count(&triangle[1])?,count(&triangle[2])?];
                if local.iter().any(|i|*i>=positions.len()){return Err("E_EXPORT: actual received optical triangle vertex incidence".into());}
                let normals=opened_normals.map(|v|->Result<_>{Ok([vector(&v[local[0]])?,vector(&v[local[1]])?,vector(&v[local[2]])?])}).transpose()?;
                faces.push(SceneFace{owner,local,points:[vector(&positions[local[0]])?,vector(&positions[local[1]])?,vector(&positions[local[2]])?],normals});
            }
            let name=component["id"].as_str().ok_or("E_EXPORT: native optical component identity")?;
            let Some(proof)=angular.get(name)else{continue;};
            if !part["morphTargets"].as_array().is_some_and(Vec::is_empty){
                return Err("E_EXPORT: independently reopened optical original must retain the actual static captured pose".into());
            }
            let actual=&decoded["document"]["materials"][count(&part["material"])?];
            let has_gloss=!proof["directionalGloss"].is_null();
            let known_atlas=!proof["uvTexture"].is_null();
            let has_environment=proof["environmentViews"].as_array().is_some_and(|v|!v.is_empty());
            if has_environment&&(opened_normals.is_none()||actual["pbrMetallicRoughness"]["baseColorFactor"]!=json!([1.,1.,1.,1.])&&
                actual["pbrMetallicRoughness"]["baseColorFactor"]!=json!([1,1,1,1])||
                actual["pbrMetallicRoughness"]["metallicFactor"].as_f64()!=Some(0.)||
                !actual["extensions"]["KHR_materials_unlit"].is_null()||
                proof["nativeMatteEnvironment"]==true&&actual["extensions"]["KHR_materials_specular"]!=super::matte_environment_material()){
                return Err("E_EXPORT: actual reopened environment receiver must preserve its observed normals and matte/diffuse material authority".into());
            }
            if has_gloss&&actual["extensions"]["KHR_materials_specular"]!=proof["directionalGloss"]["standardSpecular"]{
                return Err("E_EXPORT: reopened colored dielectric shader no longer matches the admitted original fit".into());
            }
            let spatial=proof["directionalGloss"]["schema"]=="asterion.e03-observed-spatial-chart-ggx/1";
            let material=if has_gloss{Some(actual_optical(actual,known_atlas,spatial)?)}else{None};
            b.reserve(u64::try_from(positions.len())?.checked_mul(96).ok_or("E_LIMIT: actual decoded optical arrays")?)?;
            let normals=if has_gloss{
                let normals=array(&part["normals"])?;
                if normals.len()!=positions.len(){return Err("E_EXPORT: missing complete observed angular normals".into());}
                normals.iter().map(|n|{b.charge(32,c)?;unit(vector(n)?)}).collect::<Result<Vec<_>>>()?
            }else{Vec::new()};
            let diffuse=if known_atlas{
                Diffuse::Atlas{data:read_atlas(decoded,actual,part,component,&proof["uvTexture"],
                    atlas_settings.as_ref().ok_or("E_AUTHORITY: exact original fitted UV replay profile")?,b,c)?,face_base}
            }else{
                let colors=array(&part["colors"]["0"])?;
                if colors.len()!=positions.len(){return Err("E_EXPORT: missing complete independently decoded diffuse vertex attribute".into());}
                Diffuse::Vertex(colors.iter().map(|v|->Result<Point>{
                    b.charge(32,c)?;let v=vector::<4>(v)?;
                    if v[3]!=1.||v[..3].iter().any(|v|!(0. ..=1.).contains(v)){
                        return Err("E_EXPORT: decoded ordinary angular data exceeds its actual opaque calibrated domain".into());
                    }
                    Ok([v[0],v[1],v[2]])
                }).collect::<Result<Vec<_>>>()?)
            };
            let roughness_bytes=if spatial{Some(read_spatial_roughness(decoded,actual,&diffuse,&proof["directionalGloss"],b,c)?)}else{None};
            if per_mesh.insert(owner,Attr{normals,diffuse,material,roughness_bytes}).is_some(){
                return Err("E_EXPORT: source science cannot silently change the original unique material partition".into());
            }
        }
        let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].points),b,c)?;
        let mut angular_checks=Vec::new();let mut texture_checks=Vec::new();let mut environment_checks=Vec::new();let mut checked_components=BTreeSet::new();
        for binding in bindings{
            b.charge(32,c)?;
            let key=binding["component"].as_str().ok_or("E_EVIDENCE: original calibration evidence name")?;
            let Some(declared)=angular.get(key)else{continue;};
            if !checked_components.insert(key){return Err("E_EVIDENCE: duplicate observed optical cohort binding".into());}
            let owner=components.iter().position(|v|v["id"]==key).ok_or("E_EXPORT: actual appearance component absent")?;
            let attr=per_mesh.get(&owner).ok_or("E_EXPORT: actual re-opened optical sampling fields absent")?;
            let mut observed_angles=BTreeSet::new();let mut observed_texture=BTreeSet::new();let mut observed_environment=BTreeSet::new();let mut total=0usize;
            let mut chart_sample_counts=BTreeMap::<u32,usize>::new();
            for receipt in array(&binding["sources"])?{
                b.charge(32,c)?;
                if receipt["partition"]!="heldout"{continue;}
                let raw=sources.get(count(&receipt["source"])?).ok_or("E_EVIDENCE: pinned original angular ordinal missing")?;
                let Some(capture)=Capture::read(raw,receipt,&asset["frame"],&policy,b,c)?else{continue;};
                let digest=super::super::digest(capture.digest)?;
                if let Some(obs)=&capture.gloss{
                    let (accepted,margin,min,max)=angle_limits.ok_or("E_AUTHORITY: actual directional replay limits")?;
                    if attr.roughness_bytes.is_some(){
                        let mut claims=BTreeMap::new();
                        for fit in array(&declared["directionalGloss"]["chartFits"])?{
                            b.charge(16,c)?;
                            let chart=u32::try_from(count(&fit["chart"])?)?;
                            if let Some(claim)=array(&fit["heldoutViews"])?.iter().find(|row|row["originalSha256"]==digest){
                                b.reserve(256)?;claims.insert(chart,(claim,0usize,0.0f64,BTreeSet::new()));
                            }
                        }
                        if claims.is_empty(){continue;}
                        if !observed_angles.insert(digest){return Err("E_EVIDENCE: repeated held-out spatial roughness original".into());}
                        let visible=capture.observe(&faces,owner,&tree,&policy,b,c,|s,b|{
                            let Some((chart,_))=attr.roughness_at(&s)else{return Ok(());};
                            let Some((_,samples,error,used))=claims.get_mut(&chart)else{return Ok(());};
                            if let Some(residual)=measure(&s,obs,attr,&faces,&tree,margin,used,b,c)?{
                                *samples=samples.checked_add(1).filter(|n|*n<=max).ok_or("E_LIMIT: independently observed chart angular samples")?;
                                *error=error.max(residual);
                            }Ok(())
                        })?;
                        for (chart,(claim,n,error,used)) in claims{
                            b.charge(128,c)?;
                            if !chart_sample_counts.contains_key(&chart){b.reserve(128)?;}
                            let aggregate=chart_sample_counts.entry(chart).or_default();
                            *aggregate=aggregate.checked_add(n).filter(|count|*count<=max)
                                .ok_or("E_LIMIT: actual aggregate held-out samples of one measured chart")?;
                            if n<min||error>accepted||claim["illuminationIdentity"]!=obs.illuminant||
                                claim["calibrationSha256"]!=obs.calibration||claim["illuminationKind"]!=obs.kind()||
                                claim["registeredEmitters"]!=obs.pins()||claim["actuallyVisibleEmitterIndices"]!=json!(used){
                                return Err("E_UNACCEPTED: independently decoded roughness chart fails the exact held-out original radiometric cohort".into());
                            }
                            b.reserve(1536)?;
                            angular_checks.push(json!({"component":key,"chart":chart,"originalSha256":digest,
                                "actualDepthMatchedSamples":visible,"actualComparedAngularSamples":n,"maximumRadianceResidualSigma":error,
                                "actualStandardLinearGreenRoughnessVerified":true}));
                        }
                        continue;
                    }
                    let claimed=array(&declared["directionalGloss"]["heldoutViews"])?.iter().find(|row|row["originalSha256"]==digest)
                        .ok_or("E_EVIDENCE: supplied angular original was not the actual independent enrolled view")?;
                    let exact_kind=claimed["illuminationKind"].as_str().unwrap_or("directional");
                    if !observed_angles.insert(digest)||claimed["illuminationIdentity"]!=obs.illuminant||claimed["calibrationSha256"]!=obs.calibration||exact_kind!=obs.kind(){
                        return Err("E_EVIDENCE: changed original independent optical cohort or calibration".into());
                    }
                    b.reserve(u64::try_from(obs.emitter_count())?.checked_mul(u64::try_from(policy.label_bytes)?.checked_add(512)
                        .ok_or("E_LIMIT: exact reopened emitter calibration pin")?).ok_or("E_LIMIT: reopened emitter bank pins")?)?;
                    b.charge(u64::try_from(obs.emitter_count())?.checked_mul(320).ok_or("E_LIMIT: reopened source emitter catalog work")?,c)?;
                    if (obs.emitter_count()>1||!claimed["registeredEmitters"].is_null())&&claimed["registeredEmitters"]!=obs.pins(){
                        return Err("E_EVIDENCE: independent replay must reopen the exact calibrated constituent emitters".into());
                    }
                    let mut n=0usize;let mut error=0f64;let mut used=BTreeSet::new();
                    let visible=capture.observe(&faces,owner,&tree,&policy,b,c,|s,b|{
                        let Some(residual)=measure(&s,obs,attr,&faces,&tree,margin,&mut used,b,c)?else{return Ok(());};
                        total=total.checked_add(1).filter(|v|*v<=max).ok_or("E_LIMIT: bounded independent decoded optical sample domain")?;
                        n=n.checked_add(1).ok_or("E_LIMIT: optical sample count")?;
                        error=error.max(residual);Ok(())
                    })?;
                    if n<min||error>accepted||
                        (obs.emitter_count()>1||!claimed["actuallyVisibleEmitterIndices"].is_null())&&claimed["actuallyVisibleEmitterIndices"]!=json!(used){
                        return Err("E_UNACCEPTED: actual decoded editable surface fails separate original angular radiance or emitter coverage".into());
                    }
                    let material=attr.material.as_ref().ok_or("E_EXPORT: actually decoded independently tested ordinary dielectric")?;
                    b.reserve(1280)?;
                    angular_checks.push(json!({"component":key,"originalSha256":digest,"illuminationIdentity":obs.illuminant,"illuminationKind":obs.kind(),"calibrationSha256":obs.calibration,
                        "actuallyVisibleEmitterIndices":used,"actualDepthMatchedSamples":visible,"actualComparedAngularSamples":n,"maximumRadianceResidualSigma":error,
                        "emittedRoughness":material.roughness,"emittedIor":material.ior}));
                }else{
                    let atlas=if declared["uvTexture"].is_null(){None}else{
                        Some(atlas_settings.as_ref().ok_or("E_AUTHORITY: independent actual calibrated texture readback policy")?)
                    };
                    let environment=capture.environment.as_ref();
                    if environment.is_none()&&atlas.is_none(){continue;}
                    let relightable=declared["uvTexture"]["relightable"]==true||environment.is_some();
                    if atlas.is_some()&&(capture.diffuse_authority().is_some()!=relightable||!observed_texture.insert(digest)||
                        !array(&declared["uvTexture"]["heldoutViews"])?.iter().any(|row|row["originalSha256"]==digest)){
                        return Err("E_EVIDENCE: exact diffuse texture held-out original, lamp regime or cohort changed".into());
                    }
                    if let Some(env)=environment{
                        let claimed=array(&declared["environmentViews"])?.iter().find(|row|row["heldout"]==true&&row["originalSha256"]==digest)
                            .ok_or("E_EVIDENCE: supplied original environmental view was not an enrolled independent surface measurement")?;
                        if !observed_environment.insert(digest)||claimed["environment"]!=env.report(){
                            return Err("E_EVIDENCE: actual independent reference calibration or selectable environment changed".into());
                        }
                    }
                    let mut n=0usize;let mut maximum=0f64;let mut sigma=0f64;
                    capture.observe(&faces,owner,&tree,&policy,b,c,|s,b|{
                        b.charge(128,c)?;
                        if let Some(color)=attr.diffuse.color(&s){
                            let (error,normalized)=atlas::original_error(&s,color,relightable)?;
                            maximum=maximum.max(error);sigma=sigma.max(normalized);n+=1;
                        }
                        Ok(())
                    })?;
                    let qualification=if let Some(settings)=atlas{n>=settings.min_heldout&&maximum<=settings.maximum_error}
                        else{n>=policy.minimum_heldout};
                    if !qualification||relightable&&allowed_diffuse.is_none_or(|limit|sigma>limit){
                        return Err("E_UNACCEPTED: actual decoded matte/diffuse surface fails the independent original observation".into());
                    }
                    b.reserve(768)?;
                    let measured=json!({"component":key,"originalSha256":digest,"actualComparedSurfaceSamples":n,
                        "maximumAbsoluteLinearRgbError":maximum,"maximumRadianceResidualSigma":relightable.then_some(sigma)});
                    if atlas.is_some(){
                        let mut result=measured.clone();result["actualComparedAtlasSamples"]=json!(n);texture_checks.push(result);
                    }
                    if let Some(environment)=environment{
                        let mut result=measured;result["illuminationIdentity"]=json!(environment.exposure);
                        result["actualReceivedGainMeasuredAgainstReopenedGeometry"]=json!(true);
                        environment_checks.push(result);
                    }
                }
            }
            let n=|role:&str|declared[role]["heldoutViews"].as_array().map_or(0,Vec::len);
            let environments=declared["environmentViews"].as_array().map_or(0,|rows|rows.iter().filter(|v|v["heldout"]==true).count());
            let angle_count=if attr.roughness_bytes.is_some(){
                let mut distinct=BTreeSet::new();
                for chart in array(&declared["directionalGloss"]["chartFits"])?{
                    for original in array(&chart["heldoutViews"])?{
                        b.charge(32,c)?;let sha=super::super::digest(&original["originalSha256"])?;
                        if !distinct.contains(sha){b.reserve(128)?;distinct.insert(sha);}
                    }
                }
                distinct.len()
            }else{n("directionalGloss")};
            if observed_angles.len()!=angle_count||observed_texture.len()!=n("uvTexture")||observed_environment.len()!=environments{
                return Err("E_EVIDENCE: missing complete immutable held-out scene optical cohort".into());
            }
        }
        if checked_components.len()!=angular.len()||angular_checks.is_empty()&&texture_checks.is_empty()&&environment_checks.is_empty(){
            return Err("E_EVIDENCE: original optical replay must cover every explicitly fitted active material".into());
        }
        Ok(json!({"schema":"asterion.e03-reopened-original-directional-material-observation/1",
            "decodedSourceSha256":decoded["sourceSha256"],"observedComponents":checked_components.len(),"heldoutObservations":angular_checks,"heldoutAtlasObservations":texture_checks,"heldoutEnvironmentObservations":environment_checks,
            "actualConventionalGeometryAndOpticalFactorsReplayed":true,"heldoutUsedForFitting":false,
            "scope":"held-out registered UV appearance and applicable opaque dielectric directional response on actual reopened surfaces; not an unrelated-viewer raster equivalence claim"}))
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(result)
}
