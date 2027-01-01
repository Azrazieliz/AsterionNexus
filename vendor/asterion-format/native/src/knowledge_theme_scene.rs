//! Optional authored scene-effect projection for frozen Theme atoms.
//! Source atoms identify exact solved native region paths, and an authored
//! relation binds those roles; no word/title parsing or invented identity.
//! A free image-plane binding may be restaged within its authored frame;
//! fixed/native geometry is only observed and cannot silently be moved.
use super::{Budget,Result,Value,json,operative};
use std::collections::BTreeMap;

const SCHEMA:&str="asterion.theme-scene-realization/1";
fn pointer(v:&Value)->Result<&str>{
    v.as_str().filter(|v|v.starts_with('/')&&v.len()>1).ok_or_else(||"E_TYPE: exact solved Theme scene pointer".into())
}
fn extent(v:&Value)->Result<[f64;4]>{
    let values=v.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: normalized scene bounds")?;
    let mut a=[0.;4];for(i,v)in values.iter().enumerate(){a[i]=v.as_f64().filter(|n|n.is_finite()&&(0.0..=1.0).contains(n)).ok_or("E_RANGE: normalized scene bounds")?;}
    if a[0]>=a[2]||a[1]>=a[3]{return Err("E_SHAPE: nondegenerate scene region".into());}Ok(a)
}
fn wire_number(n:f64)->Value{
    // Exact integral magnitudes must survive the Android JSONObject
    // canonical round trip without changing a signed relationship digest.
    if n.fract()==0.&&n.abs()<=9_007_199_254_740_992.{json!(n as i64)}else{json!(n)}
}
fn binding(atom:&Value,id:&str)->Result<Option<Value>>{
    let x=&atom["native"]["sceneBinding"];
    if x.is_null(){return Ok(None);}
    if !x.is_object(){return Err("E_TYPE: authored scene binding".into());}
    let region=operative::field(x,"regionId")?;
    pointer(&x["boundsPath"])?;
    let scope=x["scope"].as_str().unwrap_or("visible-region");
    if !matches!(scope,"visible-region"|"image-plane"){return Err("E_TYPE: authored scene binding scope".into());}
    let layout=x["layout"].as_str().unwrap_or("fixed");
    if !matches!(layout,"fixed"|"free-image-plane")||
        layout=="free-image-plane"&&(x.get("characterIdentityPath").is_some()||scope=="visible-region"&&x.get("swatchPath").is_none()){
        return Err("E_SCOPE: explicit independently authored image-plane placement needs an observable anchor, never canonical Character geometry".into());
    }
    for key in ["swatchPath","characterIdentityPath"]{if let Some(v)=x.get(key){pointer(v)?;}}
    if scope=="image-plane"&&x.get("characterIdentityPath").is_some(){return Err("E_SCOPE: an image-plane region is not canonical Character geometry".into());}
    let mut exact=json!({"regionId":region,"boundsPath":x["boundsPath"],"scope":scope,"layout":layout});
    for key in ["swatchPath","characterIdentityPath"]{if let Some(v)=x.get(key){exact[key]=v.clone();}}
    if let Some(value)=x.get("scaleRange"){
        if layout!="free-image-plane"{return Err("E_SCOPE: only independently authored image-plane scale is adjustable".into());}
        let a=value.as_array().filter(|v|v.len()==2).ok_or("E_RANGE: authored uniform scale range")?;
        let lo=a[0].as_f64().filter(|n|n.is_finite()&&*n>0.).ok_or("E_RANGE: authored uniform minimum scale")?;
        let hi=a[1].as_f64().filter(|n|n.is_finite()&&*n>=lo).ok_or("E_RANGE: authored uniform maximum scale")?;
        exact["scaleRange"]=json!([wire_number(lo),wire_number(hi)]);
    }
    // Optional explicit semantic aperture binding to an acquired Style
    // reference vocabulary. Preserve exact role and label, never atom name.
    if let Some(role)=x.get("styleRegion").filter(|role|role.as_object().is_some_and(|v|v.len()==2)&&
        role["rolePath"].as_str().is_some_and(|v|v.starts_with('/'))&&role["regionLabel"].as_str().is_some_and(|v|!v.is_empty())){
        exact["styleRegion"]=role.clone();
    }
    if x["swatchInvariant"]==true{exact["swatchInvariant"]=json!(true);}
    for (key,max) in [("colorTolerance",3_f64.sqrt()),("geometryTolerance",1.)]{
        if let Some(value)=x.get(key){
            let n=value.as_f64().filter(|v|v.is_finite()&&(0.0..=max).contains(v)).ok_or("E_RANGE: authored scene observation tolerance")?;
            exact[key]=wire_number(n);
        }
    }
    Ok(Some(json!({"atom":id,"regionId":region,"binding":exact})))
}
/// A scene effect is optional; when authored, only bindings for its actual
/// declared endpoints are eligible. No lexical atom is required to own it.
pub(super) fn effect(rule:&Value,ports:&BTreeMap<String,String>,atoms:&BTreeMap<&str,&Value>)->Result<Option<Value>>{
    let e=&rule["sceneEffect"];if e.is_null(){return Ok(None);}
    if e["schema"]!="asterion.theme-scene-effect/1"{return Err("E_TYPE: authored Theme scene effect".into());}
    let kind=operative::field(e,"kind")?;
    if !matches!(kind,"left"|"above"|"separate-x"|"separate-y"|"inside-bounds"|"larger"|"touch"|"focus"|"light-ratio"|"align-x"|"align-y"|"mirror-x"|"mirror-y"|"interpolate-x"|"interpolate-y"){return Err("E_TYPE: supported authored raster relation kind".into());}
    let from=operative::field(e,"from")?;let to=operative::field(e,"to")?;
    if from==to{return Err("E_REFERENT: distinct authored scene roles".into());}
    let f=ports.get(from).ok_or("E_REFERENT: scene relation source role")?;
    let t=ports.get(to).ok_or("E_REFERENT: scene relation target role")?;
    let Some(a)=binding(atoms[f.as_str()],f)?else{return Ok(None);};
    let Some(z)=binding(atoms[t.as_str()],t)?else{return Ok(None);};
    if a["regionId"]==z["regionId"]{return Err("E_CONFLICT: independent scene atoms share a region identity".into());}
    let mut relation=json!({"kind":kind,"from":a,"to":z,"fromRole":from,"toRole":to,"nativeType":rule["type"]});
    if kind=="light-ratio"{
        let r=e["ratio"].as_array().filter(|v|v.len()==2).ok_or("E_RANGE: authored raster luminance ratio")?;
        let lo=r[0].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_RANGE: authored luminance ratio")?;
        let hi=r[1].as_f64().filter(|v|v.is_finite()&&*v>=lo).ok_or("E_RANGE: authored luminance ratio")?;
        relation["ratio"]=json!([wire_number(lo),wire_number(hi)]);
    }else if matches!(kind,"interpolate-x"|"interpolate-y"){
        let at_role=operative::field(e,"at")?;
        if at_role==from||at_role==to{return Err("E_REFERENT: distinct authored interpolated region role".into());}
        let id=ports.get(at_role).ok_or("E_REFERENT: third authored scene role")?;
        let Some(target)=binding(atoms[id.as_str()],id)?else{return Ok(None)};
        if target["regionId"]==relation["from"]["regionId"]||target["regionId"]==relation["to"]["regionId"]{
            return Err("E_CONFLICT: distinct authored compositional region identities".into());
        }
        let fraction=e["fraction"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v)).ok_or("E_RANGE: authored interpolation fraction")?;
        let tolerance=e["maximumOffset"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v)).ok_or("E_RANGE: authored interpolation tolerance")?;
        relation["at"]=target;relation["atRole"]=json!(at_role);relation["fraction"]=wire_number(fraction);relation["maximumOffset"]=wire_number(tolerance);
    }else if matches!(kind,"align-x"|"align-y"|"mirror-x"|"mirror-y"){
        let tolerance=e["maximumOffset"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v)).ok_or("E_RANGE: authored image-plane alignment tolerance")?;
        relation["maximumOffset"]=wire_number(tolerance);
        if matches!(kind,"mirror-x"|"mirror-y"){
            let axis=e["axisPosition"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v)).ok_or("E_RANGE: authored image-plane reflection axis")?;
            relation["axisPosition"]=wire_number(axis);
        }
    }else{
        let default=if matches!(kind,"larger"|"focus"){1.}else{0.};
        let n=if e["minimum"].is_null(){default}else{e["minimum"].as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_RANGE: authored scene relation minimum")?};
        relation["minimum"]=wire_number(n);
    }
    if kind=="touch"{
        if let Some(axis)=e.get("touchAxis"){
            if !matches!(axis.as_str(),Some("horizontal"|"vertical")){return Err("E_TYPE: authored contact direction axis".into());}
            relation["touchAxis"]=axis.clone();
        }
    }
    if let Some(strength)=e.get("strength"){
        if strength.as_f64().is_none_or(|v|!v.is_finite()||!(0.0..=1.).contains(&v)){return Err("E_RANGE: authored scene relation strength".into());}
        relation["strength"]=wire_number(strength.as_f64().unwrap());
    }
    Ok(Some(relation))
}
pub(super) fn manifest(relations:&[Value],b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut regions=BTreeMap::<String,Value>::new();let mut effects=BTreeMap::<String,Value>::new();
    for row in relations{
        let Some(e)=row.get("sceneEffect")else{continue;};
        if e.is_null(){continue;}
        for k in ["from","to","at"]{
            if k=="at"&&!matches!(e["kind"].as_str(),Some("interpolate-x"|"interpolate-y")){continue}
            let r=&e[k];let id=operative::field(r,"regionId")?;
            if regions.get(id).is_some_and(|v|v!=r){return Err("E_CONFLICT: competing authored scene binding".into());}
            regions.insert(id.to_owned(),r.clone());
        }
        let signature=operative::digest_metered("theme-native-scene-effect/1",e,&mut|n|b.charge(n,0))?;
        effects.insert(signature,e.clone());
    }
    Ok(if effects.is_empty(){None}else{Some(json!({"schema":SCHEMA,"regions":regions,"effects":effects,"artisticQualityVerified":false}))})
}
/// Materialize only additional *learned* typed scene effect declarations
/// attached to an actual acquired molecular relationship. Frozen source
/// atoms supply every actual endpoint and binding; the decoder cannot
/// invent region IDs, geometry, pointers, or authority. Existing authored
/// scene effects remain a separate exact invariant.
pub(super) fn learned_manifest(composition:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let atoms=super::map(&composition["atoms"],b)?;
    let hierarchy=super::heavy::expanded(composition,b)?;
    let members=if hierarchy.is_some(){atoms.keys().map(|id|((*id).to_owned(),std::collections::BTreeSet::from([(*id).to_owned()]))).collect()}
        else{super::interpretations::component_atoms(composition,b)?};
    let rows=if let Some(h)=&hierarchy{&h.rows}
        else{composition["molecule"]["relations"].as_array().ok_or("E_TYPE: actual learned molecular relationship roster")?};
    let mut resolved=Vec::new();let mut held=0u64;
    for row in rows{
        b.branch()?;
        let Some(declarations)=row.get("learnedSceneEffects")else{continue};
        let Some(declarations)=declarations.as_array()else{return Err("E_TYPE: learned molecular scene declarations".into())};
        let Some(relation_type)=row.get("type").or_else(||row.get("kind")).and_then(Value::as_str).filter(|s|!s.is_empty())else{return Err("E_TYPE: learned relation type".into())};
        let Some(ports)=row["ports"].as_object()else{return Err("E_TYPE: learned relation ports".into())};
        for declaration in declarations{
            b.branch()?;
            if declaration["schema"]!="asterion.theme-scene-effect/1"{return Err("E_TYPE: exact learned scene declaration".into())}
            let mut selected=BTreeMap::new();
            for field in if matches!(declaration["kind"].as_str(),Some("interpolate-x"|"interpolate-y")){&["from","to","at"][..]}else{&["from","to"][..]}{
                let role=operative::field(declaration,field)?;
                let id=ports.get(role).and_then(Value::as_str).ok_or("E_REFERENT: learned scene declaration lacks actual relation role")?;
                let member=members.get(id).filter(|v|v.len()==1).and_then(|v|v.first()).ok_or("E_UNOBSERVED: exact learned scene atom unavailable within a broad component")?;
                if !atoms.contains_key(member.as_str()){return Err("E_REFERENT: learned scene endpoint outside frozen selection".into())}
                selected.insert(role.to_owned(),member.clone());
            }
            let actual=json!({"type":relation_type,"sceneEffect":declaration});
            let Some(e)=effect(&actual,&selected,&atoms)?else{return Err("E_UNOBSERVED: learned molecular scene endpoint has no actual source binding".into())};
            // Repeating a prescribed authored effect is not learned
            // elaboration. Keep the existing source manifest untouched.
            let signature=operative::digest_metered("theme-native-scene-effect/1",&e,&mut|n|b.charge(n,0))?;
            if composition["sceneRealization"]["effects"].get(&signature)==Some(&e){continue}
            let derived=json!({"sceneEffect":e});
            held=held.checked_add(crate::native_program::value_bytes(&derived,b.limits.memory_bytes,0)?+512)
                .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: learned molecular scene elaborations")?;
            resolved.push(derived);
        }
    }
    let Some(mut manifest)=manifest(&resolved,b)?else{return Ok(None)};
    manifest["learnedFromExactMolecularRoles"]=json!(true);
    Ok(Some(manifest))
}
/// Source-authored and exact learned manifests remain independent in the
/// stored Knowledge, then execute together through the same actual layout
/// and raster relation engine. Neither can replace an earlier binding.
pub(super) fn effective_manifest<'a>(composition:&'a Value,b:&mut Budget<'_>)->Result<Option<std::borrow::Cow<'a,Value>>>{
    let base=&composition["sceneRealization"];
    let learned=&composition["learnedSceneRealization"];
    if learned.is_null(){return Ok((!base.is_null()).then(||std::borrow::Cow::Borrowed(base)))}
    if base.is_null(){return Ok(Some(std::borrow::Cow::Borrowed(learned)))}
    let n=crate::native_program::value_bytes(base,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(learned,b.limits.memory_bytes,0)?)
        .ok_or("E_LIMIT: combined authored and learned scene manifest")?;
    if n.checked_mul(2).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: combined authored and learned scene manifest".into())}
    b.charge(n.div_ceil(16)+1,0)?;
    let mut result=base.clone();
    for key in ["regions","effects"]{
        let sources=learned[key].as_object().ok_or("E_TYPE: exact learned scene manifest")?;
        let targets=result[key].as_object_mut().ok_or("E_TYPE: exact authored scene manifest")?;
        for(id,row)in sources{
            b.branch()?;
            if targets.get(id).is_some_and(|v|v!=row){return Err("E_CONFLICT: learned scene elaboration changed an authored binding".into())}
            targets.entry(id.clone()).or_insert_with(||row.clone());
        }
    }
    Ok(Some(std::borrow::Cow::Owned(result)))
}
/// Validate stored bindings against the actual independent frozen atoms.
pub(super) fn validate(composition:&Value,b:&mut Budget<'_>)->Result<()>{
    validate_single(composition,&composition["sceneRealization"],b)?;
    if !composition["learnedSceneRealization"].is_null(){
        let expected=learned_manifest(composition,b)?.ok_or("E_INTEGRITY: no learned scene elaboration from actual molecular relationships")?;
        if expected!=composition["learnedSceneRealization"]{return Err("E_INTEGRITY: retained learned scene elaboration differs from acquired relationship roles".into())}
        validate_single(composition,&expected,b)?;
        let _=effective_manifest(composition,b)?;
    }
    Ok(())
}
fn validate_single(composition:&Value,m:&Value,b:&mut Budget<'_>)->Result<()>{
    if m.is_null(){return Ok(());}
    if m["schema"]!=SCHEMA||m["artisticQualityVerified"]!=false{return Err("E_TYPE: exact authored scene realization".into());}
    if m.get("layoutPolicy").is_some()&&m["layoutPolicy"]!="least-source-displacement/1"{return Err("E_TYPE: authored scene layout policy".into());}
    let atoms=super::map(&composition["atoms"],b)?;
    let regions=m["regions"].as_object().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual scene realization bindings")?;
    for (id,row)in regions{
        b.branch()?;let atom=operative::field(row,"atom")?;
        let source=atoms.get(atom).ok_or("E_REFERENT: scene realization atom absent")?;
        let mut actual=binding(source,atom)?;
        // An older stored scene did not project optional Style roles. It
        // remains valid, but acquires no new role from that old binding.
        if row["binding"].get("styleRegion").is_none(){if let Some(actual)=&mut actual{if let Some(binding)=actual["binding"].as_object_mut(){binding.remove("styleRegion");}}}
        if actual.as_ref()!=Some(row)||row["regionId"]!=id.as_str(){return Err("E_INTEGRITY: scene realization changed the frozen atom binding".into());}
    }
    let effects=m["effects"].as_object().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual scene realization effects")?;
    let hierarchy=super::heavy::expanded(composition,b)?;
    let members=if hierarchy.is_some(){atoms.keys().map(|id|((*id).to_owned(),std::collections::BTreeSet::from([(*id).to_owned()]))).collect()}
        else{super::interpretations::component_atoms(composition,b)?};
    let molecule=if let Some(h)=&hierarchy{&h.rows}
        else{composition["molecule"]["relations"].as_array().ok_or("E_TYPE: actual molecular relation roster")?};
    for (id,row)in effects{
        b.branch()?;
        if operative::digest_metered("theme-native-scene-effect/1",row,&mut|n|b.charge(n,0))?!=*id{
            return Err("E_INTEGRITY: exact authored scene effect identity".into());}
        let mut endpoints=Vec::new();
        for (role,k) in [("fromRole","from"),("toRole","to"),("atRole","at")]{
            if k=="at"&&!matches!(row["kind"].as_str(),Some("interpolate-x"|"interpolate-y")){continue}
            let r=&row[k];let region=operative::field(r,"regionId")?;
            if regions.get(region)!=Some(r){return Err("E_REFERENT: scene effect binding outside realized atom roster".into());}
            endpoints.push((operative::field(row,role)?,operative::field(r,"atom")?));
        }
        if !molecule.iter().any(|r| (r["type"]==row["nativeType"]||r["kind"]==row["nativeType"])&&
            endpoints.iter().all(|(role,atom)|r["ports"][*role].as_str().and_then(|id|members.get(id)).is_some_and(|v|v.contains(*atom)))){
            return Err("E_INCOMPLETE: scene effect has no actual corresponding molecular relationship".into());}
        let kind=operative::field(row,"kind")?;
        if !matches!(kind,"left"|"above"|"separate-x"|"separate-y"|"inside-bounds"|"larger"|"touch"|"focus"|"light-ratio"|"align-x"|"align-y"|"mirror-x"|"mirror-y"|"interpolate-x"|"interpolate-y"){return Err("E_TYPE: authored scene effect kind".into());}
        if kind=="light-ratio"{
            let values=row["ratio"].as_array().filter(|v|v.len()==2).ok_or("E_RANGE: authored luminance ratio")?;
            if values[0].as_f64().zip(values[1].as_f64()).is_none_or(|(a,z)|!a.is_finite()||!z.is_finite()||a<0.||z<a){return Err("E_RANGE: authored luminance ratio".into());}
        }else if matches!(kind,"interpolate-x"|"interpolate-y"){
            if endpoints.len()!=3||endpoints.iter().map(|(_,a)|*a).collect::<std::collections::BTreeSet<_>>().len()!=3||
                endpoints.iter().map(|(r,_)|*r).collect::<std::collections::BTreeSet<_>>().len()!=3||
                ["fraction","maximumOffset"].iter().any(|k|row[*k].as_f64().is_none_or(|v|!v.is_finite()||!(0.0..=1.).contains(&v))){
                return Err("E_RANGE: exact authored ternary scene placement".into());
            }
        }else if matches!(kind,"align-x"|"align-y"|"mirror-x"|"mirror-y"){
            if row["maximumOffset"].as_f64().is_none_or(|v|!v.is_finite()||!(0.0..=1.).contains(&v)){
                return Err("E_RANGE: exact authored alignment offset".into());
            }
            if matches!(kind,"mirror-x"|"mirror-y")&&row["axisPosition"].as_f64().is_none_or(|v|!v.is_finite()||!(0.0..=1.).contains(&v)){
                return Err("E_RANGE: exact authored image-plane reflection axis".into());
            }
        }else if row["minimum"].as_f64().is_none_or(|v|!v.is_finite()||v<0.){return Err("E_RANGE: authored scene relation minimum".into());}
        if row.get("touchAxis").is_some_and(|axis|kind!="touch"||!matches!(axis.as_str(),Some("horizontal"|"vertical"))){return Err("E_TYPE: authored contact direction".into());}
        if row.get("strength").is_some_and(|v|v.as_f64().is_none_or(|n|!(0.0..=1.).contains(&n))){return Err("E_RANGE: authored scene effect strength".into());}
    }
    Ok(())
}
#[derive(Clone)]struct Region{source:Value,bounds:[f64;4],free:bool,scale:Option<[f64;2]>}
/// Feasible ordered placement for an independent authored image-plane
/// layout. Fixed native geometry never changes. Retain original size and
/// choose original centers where possible within all exact order intervals.
fn layout(regions:&mut BTreeMap<String,Region>,effects:&serde_json::Map<String,Value>,axis:usize,b:&mut Budget<'_>)->Result<bool>{
    let ids=regions.keys().cloned().collect::<Vec<_>>();
    let index=ids.iter().enumerate().map(|(i,id)|(id.as_str(),i)).collect::<BTreeMap<_,_>>();
    let span=ids.iter().map(|id|(regions[id].bounds[axis+2]-regions[id].bounds[axis])/2.).collect::<Vec<_>>();
    let center=ids.iter().map(|id|(regions[id].bounds[axis+2]+regions[id].bounds[axis])/2.).collect::<Vec<_>>();
    let mut low=ids.iter().enumerate().map(|(i,id)|if regions[id].free{span[i]}else{center[i]}).collect::<Vec<_>>();
    let mut high=ids.iter().enumerate().map(|(i,id)|if regions[id].free{1.-span[i]}else{center[i]}).collect::<Vec<_>>();
    let kind=if axis==0{"left"}else{"above"};
    let mut edges=Vec::<(usize,usize,f64)>::new();
    for row in effects.values(){
        let a=index[operative::field(&row["from"],"regionId")?];let z=index[operative::field(&row["to"],"regionId")?];
        if row["kind"]==kind{
            let margin=row["minimum"].as_f64().ok_or("E_RANGE: ordered scene margin")?;
            edges.push((a,z,margin));
        }else if row["kind"]==(if axis==0{"separate-x"}else{"separate-y"}){
            let gap=row["minimum"].as_f64().ok_or("E_RANGE: exact authored separation")?;
            // Unlike ordinary center ordering, a compositional clearance
            // means the actual extents are disjoint with this empty
            // projection interval between the designated roles.
            edges.push((a,z,span[a]+span[z]+gap));
        }else if row["kind"]=="inside-bounds"{
            let room=span[z]-span[a];if room< -1e-12{return Ok(false);}
            edges.push((a,z,-room.max(0.)));edges.push((z,a,-room.max(0.)));
        }else if row["kind"]=="touch"&&row["touchAxis"].is_string(){
            let contact_axis=if row["touchAxis"]=="horizontal"{0}else{1};
            let reach=span[a]+span[z];
            if contact_axis==axis{
                // Authored directional contact, exact projected boundary.
                edges.push((a,z,reach));edges.push((z,a,-reach));
            }else{
                // Orthogonal intervals must overlap; actual raster contact
                // remains an independently measured artistic requirement.
                edges.push((a,z,-reach));edges.push((z,a,-reach));
            }
        }
    }
    if edges.is_empty(){return Ok(true);}
    // Difference constraints may also be infeasible when fixed scene
    // geometry conflicts with the exact source's authored relation.
    for step in 0..=ids.len(){
        let mut changed=false;for &(a,z,m)in &edges{
            b.charge(1,0)?;
            let l=low[a]+m;let h=high[z]-m;
            if l>low[z]+1e-12{low[z]=l;changed=true;}
            if h<high[a]-1e-12{high[a]=h;changed=true;}
        }
        if low.iter().zip(&high).any(|(a,z)|a> &(z+1e-10)){return Ok(false);}
        if !changed{break;}if step==ids.len(){return Ok(false);}
    }
    // General difference constraints include containment and contact
    // equalities. Begin at each original center within propagated feasible
    // bounds, then monotonically repair violated lower differences. This
    // is a deterministic feasible placement, not an asserted global optimum.
    let mut selected=center.iter().enumerate().map(|(i,v)|v.max(low[i]).min(high[i])).collect::<Vec<_>>();
    for step in 0..=ids.len(){
        let mut changed=false;
        for &(a,z,m)in &edges{
            b.charge(1,0)?;let need=selected[a]+m;
            if need>selected[z]+1e-12{selected[z]=need;changed=true;}
            if selected[z]>high[z]+1e-10{return Ok(false);}
        }
        if !changed{break;}if step==ids.len(){return Ok(false);}
    }
    if selected.iter().zip(&high).any(|(a,z)|*a>*z+1e-9){return Ok(false);}
    for (i,id)in ids.iter().enumerate(){if regions[id].free{
        let row=regions.get_mut(id).unwrap();row.bounds[axis]=(selected[i]-span[i]).max(0.);row.bounds[axis+2]=(selected[i]+span[i]).min(1.);
    }}
    Ok(true)
}
/// Joint center/scale feasibility. Uniform scale preserves the original
/// aspect and makes relative area, containment, contact and image bounds
/// linear in the three variables per region. We project the original scene
/// onto the authored halfspaces, not a rescaled physical scene. Fixed
/// coordinates are substituted as constants, never numerically modified.
/// Dykstra projections retain an exact feasible incumbent while seeking
/// lower squared movement from the actual authored centers/scale. This is
/// source preservation, not aesthetic scoring. Fixed coordinates were
/// substituted before constructing the sparse planes.
fn nearer_layout(original:&[f64],incumbent:&[f64],planes:&[(Vec<(usize,f64)>,f64)],b:&mut Budget<'_>)->Result<(Vec<f64>,Value)>{
    let loss=|x:&[f64]|x.iter().zip(original).map(|(a,z)|(a-z).powi(2)).sum::<f64>();
    let baseline=loss(incumbent);let mut best=incumbent.to_vec();let mut best_loss=baseline;
    let mut current=original.to_vec();let mut dual=vec![0.;planes.len()];let mut sweeps=0u64;
    let operands=planes.iter().try_fold(0u64,|n,(terms,_)|n.checked_add(terms.len()as u64).ok_or("E_LIMIT: layout refinement operands"))?;
    let sweep=operands.checked_mul(5).and_then(|n|n.checked_add(current.len()as u64*4+planes.len()as u64+1)).ok_or("E_LIMIT: exact layout refinement work")?;
    // Leave real independent scene-witness work for the returned placement.
    let leave=operands.checked_mul(8).and_then(|n|n.checked_add(current.len()as u64*32+65536)).ok_or("E_LIMIT: layout delivery work")?;
    let mut converged=false;
    loop{
        b.check()?;
        if b.work.checked_add(sweep).and_then(|n|n.checked_add(leave)).is_none_or(|n|n>b.limits.work){break}
        b.charge(current.len()as u64*4+planes.len()as u64+1,0)?;
        let prior=current.clone();
        for (index,(terms,upper)) in planes.iter().enumerate(){
            b.charge(terms.len()as u64*4,0)?;
            // Normalized halfspace: project x+p, then retain p as the
            // normal correction rather than forgetting previous planes.
            let norm=terms.iter().map(|(_,w)|w*w).sum::<f64>();
            if !norm.is_finite()||norm<=0.{return Err("E_INTEGRITY: nonzero normalized layout plane".into())}
            let over=((terms.iter().map(|(i,w)|current[*i]*w).sum::<f64>()+dual[index]*norm-upper)/norm).max(0.);
            let delta=dual[index]-over;
            for (i,w)in terms{current[*i]+=delta*w;}
            dual[index]=over;
        }
        if current.iter().chain(&dual).any(|v|!v.is_finite()){break}
        let mut residual=0.0_f64;
        for(terms,upper)in planes{
            b.charge(terms.len()as u64,0)?;
            residual=residual.max(terms.iter().map(|(i,w)|current[*i]*w).sum::<f64>()-upper);
        }
        sweeps+=1;
        let objective=loss(&current);
        if residual<=1e-12&&objective<best_loss{best=current.clone();best_loss=objective;}
        if residual<=1e-12&&current.iter().zip(prior).all(|(a,z)|(a-z).abs()<=1e-12){converged=true;break}
    }
    Ok((best,json!({"policy":"least-source-displacement/1","baselineSquaredDisplacement":baseline,
        "selectedSquaredDisplacement":best_loss,"derivedFromAuthoredOriginalCoordinates":true,"refinementSweeps":sweeps,
        "convergenceObserved":converged,"globalAestheticQualityVerified":false})))
}
fn scalable_layout_policy(regions:&mut BTreeMap<String,Region>,effects:&serde_json::Map<String,Value>,least:bool,
    report:&mut Option<Value>,b:&mut Budget<'_>)->Result<bool>{
    let memory=(regions.len() as u64).checked_mul(1024).and_then(|n|
        (effects.len() as u64).checked_mul(1024).and_then(|m|n.checked_add(m))).ok_or("E_LIMIT: scalable layout storage")?;
    if memory>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: scalable layout memory".into());}

    let ids=regions.keys().cloned().collect::<Vec<_>>();
    let index=ids.iter().enumerate().map(|(i,id)|(id.as_str(),i)).collect::<BTreeMap<_,_>>();
    let mut variables=Vec::new();let mut movable=Vec::new();let mut half=Vec::new();
    for id in &ids{
        let r=&regions[id];let a=r.bounds;
        variables.extend([(a[0]+a[2])/2.,(a[1]+a[3])/2.,1.]);
        movable.extend([r.free,r.free,r.scale.is_some()]);
        half.push([(a[2]-a[0])/2.,(a[3]-a[1])/2.]);
    }
    // A plane is dot(weights, variables) <= bound. Substitution also
    // provides immediate exact rejection of contradictory fixed obligations.
    let mut planes:Vec<(Vec<(usize,f64)>,f64)>=Vec::new();
    let mut add=|terms:Vec<(usize,f64)>,mut bound:f64|->Result<bool>{
        b.charge(terms.len() as u64,0)?;
        let mut combined=BTreeMap::<usize,f64>::new();
        for (i,w) in terms{if movable[i]{*combined.entry(i).or_default()+=w;}else{bound-=w*variables[i];}}
        let norm=combined.values().fold(0.0_f64,|n,w|n.hypot(*w));
        if !norm.is_finite()||!bound.is_finite(){return Ok(false);}
        if norm==0.{return Ok(bound>=-1e-12);}
        planes.push((combined.into_iter().filter(|(_,w)|*w!=0.).map(|(i,w)|(i,w/norm)).collect(),bound/norm));Ok(true)
    };
    for (i,id) in ids.iter().enumerate(){
        let v=3*i;let r=&regions[id];
        if let Some([lo,hi])=r.scale{
            if !add(vec![(v+2,-1.)],-lo)?||!add(vec![(v+2,1.)],hi)?{return Ok(false);}
        }
        for axis in 0..2{
            if !add(vec![(v+axis,-1.),(v+2,half[i][axis])],0.)?||
                !add(vec![(v+axis,1.),(v+2,half[i][axis])],1.)?{return Ok(false);}
        }
    }
    for row in effects.values(){
        let a=index[operative::field(&row["from"],"regionId")?];
        let z=index[operative::field(&row["to"],"regionId")?];
        let v=3*a;let w=3*z;let n=row["minimum"].as_f64().unwrap_or(0.);
        match row["kind"].as_str(){
            Some("left"|"above")=>{
                let k=if row["kind"]=="left"{0}else{1};
                if !add(vec![(v+k,1.),(w+k,-1.)],-n)?{return Ok(false);}
            },
            Some("separate-x"|"separate-y")=>{
                let k=if row["kind"]=="separate-x"{0}else{1};
                // Center difference must cover both actual half extents
                // at their chosen uniform scales, plus authored clearance.
                if !add(vec![(v+k,1.),(w+k,-1.),(v+2,half[a][k]),(w+2,half[z][k])],-n)?{return Ok(false);}
            },
            Some("interpolate-x"|"interpolate-y")=>{
                let k=if row["kind"]=="interpolate-x"{0}else{1};
                let target=index[operative::field(&row["at"],"regionId")?];
                let fraction=row["fraction"].as_f64().ok_or("E_RANGE: exact authored interpolation fraction")?;
                let tolerance=row["maximumOffset"].as_f64().ok_or("E_RANGE: exact authored interpolation tolerance")?;
                // Target centre = (1-t) source + t destination. This is
                // a genuine three-atom law; no invented midpoint, physical
                // interpolation or change to any fixed source geometry.
                for sign in [-1.,1.]{
                    if !add(vec![(3*target+k,sign),(v+k,-sign*(1.-fraction)),(w+k,-sign*fraction)],tolerance)?{return Ok(false)}
                }
            },
            Some("align-x"|"align-y"|"mirror-x"|"mirror-y")=>{
                let k=if matches!(row["kind"].as_str(),Some("align-x"|"mirror-x")){0}else{1};
                let tolerance=row["maximumOffset"].as_f64().ok_or("E_RANGE: exact image-plane alignment")?;
                // For a symmetric arrangement, both centre coordinates sum
                // to twice the authored axis. For alignment, they differ by
                // no more than the specified tolerance. Neither is a 3D
                // mirror or a demand to duplicate the visible subjects.
                let mirror=matches!(row["kind"].as_str(),Some("mirror-x"|"mirror-y"));
                let axis=if mirror{2.*row["axisPosition"].as_f64().ok_or("E_RANGE: exact reflection axis")?}else{0.};
                for sign in [-1.,1.]{
                    if !add(vec![(v+k,sign),(w+k,if mirror{sign}else{-sign})],tolerance+sign*axis)?{return Ok(false);}
                }
            },
            Some("larger") if n>0.=>{
                // area(a)*s_a² >= n*area(z)*s_z².
                let a0=(half[a][0]*half[a][1]).sqrt();let z0=(half[z][0]*half[z][1]).sqrt();
                if !add(vec![(v+2,-a0),(w+2,z0*n.sqrt())],0.)?{return Ok(false);}
            },
            Some("inside-bounds")=>for k in 0..2{
                for sign in [-1.,1.]{
                    if !add(vec![(v+k,sign),(w+k,-sign),(v+2,half[a][k]),(w+2,-half[z][k])],0.)?{return Ok(false);}
                }
            },
            Some("touch") if row["touchAxis"].is_string()=>{
                let axis=if row["touchAxis"]=="horizontal"{0}else{1};let orth=1-axis;
                for sign in [-1.,1.]{
                    if !add(vec![(v+axis,sign),(w+axis,-sign),(v+2,sign*half[a][axis]),(w+2,sign*half[z][axis])],0.)?||
                        !add(vec![(v+orth,sign),(w+orth,-sign),(v+2,-half[a][orth]),(w+2,-half[z][orth])],0.)?{return Ok(false);}
                }
            },
            _=>{}
        }
    }
    drop(add);
    // Cyclic orthogonal projections over sparse planes. Each operation is
    // metered. No arbitrary iteration cap, no guessed feasibility from the
    // convergence process: independently check every plane on the result.
    let original=variables.clone();
    let mut prior=variables.clone();
    loop{
        let mut residual=0.0_f64;
        for (terms,upper) in &planes{
            b.charge(terms.len() as u64,0)?;
            residual=residual.max(terms.iter().map(|(i,w)|variables[*i]*w).sum::<f64>()-upper);
        }
        if residual<=1e-12{break;}
        prior.copy_from_slice(&variables);
        for (terms,upper) in &planes{
            b.charge((terms.len() as u64)*2,0)?;
            let over=terms.iter().map(|(i,w)|variables[*i]*w).sum::<f64>()-upper;
            if over>0.{for (i,w) in terms{variables[*i]-=over*w;}}
        }
        if variables.iter().zip(&prior).all(|(a,z)|(a-z).abs()<=1e-14){return Ok(false);}
        if variables.iter().any(|v|!v.is_finite()){return Ok(false);}
    }
    if least{
        let (selected,receipt)=nearer_layout(&original,&variables,&planes,b)?;
        variables=selected;*report=Some(receipt);
    }
    for (i,id) in ids.iter().enumerate(){
        let r=regions.get_mut(id).unwrap();if !r.free{continue;}
        let v=3*i;let scale=variables[v+2];
        if !scale.is_finite()||scale<=0.{return Ok(false);}
        for k in 0..2{
            r.bounds[k]=(variables[v+k]-scale*half[i][k]).max(0.);
            r.bounds[k+2]=(variables[v+k]+scale*half[i][k]).min(1.);
            if r.bounds[k]>=r.bounds[k+2]{return Ok(false);}
        }
    }
    Ok(true)
}
#[cfg(test)]fn scalable_layout(regions:&mut BTreeMap<String,Region>,effects:&serde_json::Map<String,Value>,b:&mut Budget<'_>)->Result<bool>{
    scalable_layout_policy(regions,effects,false,&mut None,b)
}
pub(super) fn project(composition:&Value,native:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    validate(composition,b)?;
    let Some(plan)=effective_manifest(composition,b)?else{return Ok(None)};
    let mut regions=BTreeMap::new();
    for (id,row)in plan["regions"].as_object().unwrap(){
        b.branch()?;let binding=&row["binding"];
        let bounds=extent(native.pointer(pointer(&binding["boundsPath"])?).ok_or("E_UNOBSERVED: actual solved scene region bounds")?)?;
        let scope=binding["scope"].as_str().unwrap_or("visible-region");
        let mut source=json!({"id":id,"bounds":bounds,"scope":scope,"sourceAtom":row["atom"]});
        if let Some(path)=binding.get("swatchPath"){
            let swatch=native.pointer(pointer(path)?).and_then(Value::as_str).ok_or("E_UNOBSERVED: actual solved scene swatch")?;
            let swatch=swatch.strip_prefix('#').unwrap_or(swatch);
            if swatch.len()!=6||!swatch.bytes().all(|v|v.is_ascii_hexdigit()){return Err("E_TYPE: actual solved scene RGB swatch".into());}
            source["swatch"]=json!(swatch);
        }
        if binding["swatchInvariant"]==true{source["swatchInvariant"]=json!(true);}
        if let Some(role)=binding.get("styleRegion"){source["styleRegion"]=role.clone();}
        for key in ["colorTolerance","geometryTolerance"]{if let Some(value)=binding.get(key){source[key]=value.clone();}}
        if let Some(path)=binding.get("characterIdentityPath"){
            let identity=native.pointer(pointer(path)?).and_then(Value::as_str).filter(|v|!v.is_empty()).ok_or("E_UNOBSERVED: actual scene Character binding")?;
            source["characterIdentity"]=json!(identity);
        }
        let scale=binding.get("scaleRange").map(|v|[v[0].as_f64().unwrap(),v[1].as_f64().unwrap()]);
        regions.insert(id.clone(),Region{source,bounds,free:binding["layout"]=="free-image-plane",scale});
    }
    let effects=plan["effects"].as_object().unwrap();
    let scalable=regions.values().any(|r|r.scale.is_some())||effects.values().any(|r|matches!(r["kind"].as_str(),Some("align-x"|"align-y"|"mirror-x"|"mirror-y"|"interpolate-x"|"interpolate-y")));
    let least=plan["layoutPolicy"]=="least-source-displacement/1";let mut preservation=None;
    let resolved=if scalable||least{scalable_layout_policy(&mut regions,effects,least,&mut preservation,b)?}else{layout(&mut regions,effects,0,b)?&&layout(&mut regions,effects,1,b)?};
    if !resolved{return Ok(Some(json!({"state":"unresolved-authored-layout","qualityAccepted":false,"canonicalWrite":false})));}
    let mut witnesses=Vec::new();let mut relations=Vec::new();
    for (id,row)in effects{
        b.branch()?;
        let from=operative::field(&row["from"],"regionId")?;let to=operative::field(&row["to"],"regionId")?;
        let a=regions[from].bounds;let z=regions[to].bounds;let n=row["minimum"].as_f64().unwrap_or(0.);
        let cx=|r:[f64;4],axis:usize|(r[axis]+r[axis+2])/2.;
        let area=|r:[f64;4]|(r[2]-r[0])*(r[3]-r[1]);
        let kind=operative::field(row,"kind")?;
        let observed=match kind{
            "left"=>Some(cx(z,0)-cx(a,0)+1e-9>=n),
            "above"=>Some(cx(z,1)-cx(a,1)+1e-9>=n),
            "separate-x"=>Some(z[0]-a[2]+1e-9>=n),
            "separate-y"=>Some(z[1]-a[3]+1e-9>=n),
            "larger"=>Some(area(a)+1e-9>=area(z)*n),
            "interpolate-x"|"interpolate-y"=>{
                let target=operative::field(&row["at"],"regionId")?;
                let k=if kind=="interpolate-x"{0}else{1};let f=row["fraction"].as_f64().unwrap();
                Some((cx(regions[target].bounds,k)-((1.-f)*cx(a,k)+f*cx(z,k))).abs()<=row["maximumOffset"].as_f64().unwrap()+1e-9)
            },
            "align-x"|"align-y"|"mirror-x"|"mirror-y"=>{
                let k=if matches!(kind,"align-x"|"mirror-x"){0}else{1};
                let offset=row["maximumOffset"].as_f64().unwrap();
                Some(if matches!(kind,"mirror-x"|"mirror-y"){
                    (cx(a,k)+cx(z,k)-2.*row["axisPosition"].as_f64().unwrap()).abs()<=offset+1e-9
                }else{(cx(a,k)-cx(z,k)).abs()<=offset+1e-9})
            },
            "inside-bounds"=>Some(a[0]>=z[0]-1e-9&&a[1]>=z[1]-1e-9&&a[2]<=z[2]+1e-9&&a[3]<=z[3]+1e-9),
            // These are actual authored artistic obligations for raster
            // construction/review, not physical proof of contact/light.
            "touch" if row["touchAxis"].is_string()=>{
                let axis=if row["touchAxis"]=="horizontal"{0}else{1};let orthogonal=1-axis;
                Some((z[axis]-a[axis+2]).abs()<=1e-8&&a[orthogonal]<=z[orthogonal+2]+1e-9&&z[orthogonal]<=a[orthogonal+2]+1e-9)
            },
            "touch"|"focus"|"light-ratio"=>None,_=>return Err("E_TYPE: actual scene effect".into())
        };
        if observed==Some(false){return Ok(Some(json!({"state":"unresolved-authored-realization","effect":id,"qualityAccepted":false,"canonicalWrite":false})));}
        let mut relation=json!({"id":format!("atom-effect-{id}"),"kind":kind,"from":from,"to":to});
        if matches!(kind,"interpolate-x"|"interpolate-y"){relation["at"]=row["at"]["regionId"].clone();}
        for key in ["minimum","ratio","strength","touchAxis","maximumOffset","axisPosition","fraction"]{if let Some(value)=row.get(key){relation[key]=value.clone();}}
        relations.push(relation);
        let mut witness=json!({"effect":id,"kind":kind,"from":from,"to":to,"state":if observed==Some(true){"layout-realized"}else{"raster-intent-unverified"}});
        if matches!(kind,"interpolate-x"|"interpolate-y"){witness["at"]=row["at"]["regionId"].clone();}
        witnesses.push(witness);
    }
    let mut projected=Vec::new();let mut moved=0;let mut scaled=0;
    for (_,mut row)in regions{
        let original=extent(&row.source["bounds"])?;
        if original!=row.bounds{moved+=1;}
        if row.scale.is_some()&&((original[2]-original[0])-(row.bounds[2]-row.bounds[0])).abs()>1e-9{scaled+=1;}
        row.source["bounds"]=json!(row.bounds);projected.push(row.source);
    }
    // Preserve independent existing regions/relations. A duplicate
    // source-authored identity may coexist only when it has identical
    // observation semantics, except explicit free image-plane restaging.
    let actual=&native["artworkObservation"];
    if actual.is_object(){
        if actual["schema"]!="asterion.theme-raster-observation/1"{return Err("E_TYPE: existing native Theme observation schema".into());}
        for row in actual["regions"].as_array().ok_or("E_TYPE: existing Theme regions")?{
            if let Some(existing)=projected.iter_mut().find(|r|r["id"]==row["id"]){
                for key in ["scope","swatch","characterIdentity"]{
                    if row.get(key).is_some()&&row[key]!=existing[key]{return Err("E_CONFLICT: existing Theme observation region semantics".into());}
                }
                if row.get("styleRegion").is_some()&&existing.get("styleRegion").is_some()&&row["styleRegion"]!=existing["styleRegion"]{return Err("E_CONFLICT: distinct authored Style region roles".into());}
                let id=operative::field(existing,"id")?;let source=plan["regions"].get(id).ok_or("E_REFERENT: actual region binding")?;
                let fixed=source["binding"]["layout"]!="free-image-plane";
                let original=native.pointer(pointer(&source["binding"]["boundsPath"])?).ok_or("E_UNOBSERVED: region source")?;
                if row["bounds"]!=*original&&row["bounds"]!=existing["bounds"]||fixed&&row["bounds"]!=existing["bounds"]{
                    return Err("E_CONFLICT: existing native observation bounds".into());}
                let bounds=existing["bounds"].clone();let atom=existing["sourceAtom"].clone();
                let mut merged=row.clone();for(k,v)in existing.as_object().unwrap(){merged[k]=v.clone();}
                merged["bounds"]=bounds;merged["sourceAtom"]=atom;*existing=merged;
            }else{projected.push(row.clone());}
        }
        for row in actual["relations"].as_array().ok_or("E_TYPE: existing Theme relations")?{
            if let Some(other)=relations.iter().find(|r|r["id"]==row["id"]){if *other!=*row{return Err("E_CONFLICT: existing Theme relation effect".into());}}
            else{relations.push(row.clone());}
        }
    }
    // A verified, locally owned light preference is supplemental to the
    // original signed effect. Never narrow/rewrite its authored hard ratio or
    // change original atoms/physical scene. Only the exact plane endpoints
    // with an independently measured calibration can carry this target.
    if let Some(calibration)=composition["lightCalibration"].as_object(){
        for row in &mut relations{
            if row["kind"]!="light-ratio"{continue;}
            let Some(id)=row["id"].as_str()else{continue};
            let Some(calibrated)=calibration.get(id)else{continue};let estimate=&calibrated["estimate"];
            if estimate["schema"]!="asterion.k03-independent-light-calibration/1"||estimate["comparisonPolicy"]!="independent-display-ratio-nonregression/1"||
                estimate["relationId"]!=id||estimate["from"]!=row["from"]||estimate["to"]!=row["to"]||estimate["observedIndependentNonRegression"]!=true||
                estimate["sourceWorks"].as_u64().is_none_or(|v|v<2)||estimate["qualityAccepted"]!=false{continue;}
            let Some(ratio)=estimate["preferredRatio"].as_f64().filter(|v|v.is_finite()&&*v>0.)else{continue};
            let Some(witness)=calibrated["measurements"].as_array().and_then(|rows|rows.last())else{continue};
            if witness["observedRatio"].as_f64()!=Some(ratio)||witness["policyDigest"]!=estimate["policyDigest"]||witness["qualityAccepted"]!=false||
                witness["controls"].as_array().map(Vec::len)!=estimate["sourceWorks"].as_u64().map(|v|v as usize)||
                ["outputSha256","receiptSha256","publicationProofSha256"].iter().any(|key|witness[*key].as_str().is_none_or(|v|v.parse::<crate::neutral::Digest>().is_err())){continue;}

            let Some(range)=row["ratio"].as_array().filter(|v|v.len()==2)else{continue};
            let (Some(lo),Some(hi))=(range[0].as_f64(),range[1].as_f64())else{continue};
            if ratio<lo||ratio>hi||estimate["authoredRange"][0].as_f64()!=Some(lo)||estimate["authoredRange"][1].as_f64()!=Some(hi)||
                !["from","to"].iter().all(|key|projected.iter().any(|region|region["id"]==row[*key]&&region["scope"]=="image-plane")){continue;}
            row["learnedPreferredRatio"]=wire_number(ratio);
        }
    }
    let mut result=json!({"state":"actual-source-bound-theme-realization","artworkObservation":{"schema":"asterion.theme-raster-observation/1","regions":projected,"relations":relations},
        "effects":witnesses,"independentImagePlaneRegionsRestaged":moved,"independentImagePlaneRegionsUniformlyScaled":scaled,"physicalSceneUnchanged":true,
        "artisticQualityVerified":false,"qualityAccepted":false,"canonicalWrite":false});
    if let Some(receipt)=preservation{result["layoutPreservation"]=receipt;}
    if !composition["learnedSceneRealization"].is_null(){
        result["learnedMolecularSceneEffects"]=json!(composition["learnedSceneRealization"]["effects"].as_object().map_or(0,|v|v.len()));
        result["authoredAndLearnedSceneEffectsSolvedJointly"]=json!(true);
    }
    Ok(Some(result))
}

#[cfg(test)]mod tests{
    use super::*;
    fn atom(id:&str,path:&str,layout:&str)->Value{
        json!({"id":id,"name":id,"native":{"fragment":{"role":"prop"},"sceneBinding":{"regionId":id,
            "boundsPath":format!("/props/{path}/bounds"),"swatchPath":format!("/props/{path}/swatch"),
            "scope":"visible-region","layout":layout,"swatchInvariant":true}}})
    }
    #[test]fn authored_three_atom_fraction_places_target_without_moving_either_anchor()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let mut selection=json!({"atoms":{"a":atom("a","first","fixed"),"z":atom("z","last","fixed"),"t":atom("t","target","free-image-plane")}});
        for(id,role)in [("a","first"),("z","last"),("t","target")]{selection["atoms"][id]["native"]["fragment"]["role"]=json!(role);}
        let style_region=json!({"rolePath":"/surfaces/*/regionLabel","regionLabel":"silk"});selection["atoms"]["t"]["native"]["sceneBinding"]["styleRegion"]=style_region.clone();
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{"interpolated":{
            "semantic":"spatial","type":"fractional-centre","ports":{"source":{"requires":{"/fragment/role":"first"}},
            "destination":{"requires":{"/fragment/role":"last"}},"subject":{"requires":{"/fragment/role":"target"}}},
            "sceneEffect":{"schema":"asterion.theme-scene-effect/1","kind":"interpolate-x","from":"source","to":"destination",
                "at":"subject","fraction":0.25,"maximumOffset":0.0}}}}});
        let rows=super::super::interpretations::interpretations(&method,&selection,1,&mut b)?.unwrap();
        let row=&rows[0];let composition=json!({"atoms":selection["atoms"],"heavyAtoms":{},"molecule":{"components":["a","t","z"],"relations":row["relations"]},"sceneRealization":row["sceneRealization"]});
        let native=json!({"props":{"first":{"bounds":[0.1,0.2,0.3,0.4],"swatch":"ff0000"},"last":{"bounds":[0.7,0.2,0.9,0.4],"swatch":"0000ff"},
            "target":{"bounds":[0.5,0.4,0.7,0.6],"swatch":"00ff00"}}});
        let actual=project(&composition,&native,&mut b)?.unwrap();assert_eq!(actual["state"],"actual-source-bound-theme-realization");
        let regions=actual["artworkObservation"]["regions"].as_array().unwrap();
        let target_row=regions.iter().find(|r|r["id"]=="t").unwrap();assert_eq!(target_row["styleRegion"],style_region);assert!(regions.iter().find(|r|r["id"]=="a").unwrap()["styleRegion"].is_null());
        let target=extent(&target_row["bounds"])?;
        assert!((target[0]-0.25).abs()<1e-8);assert!((target[2]-0.45).abs()<1e-8);
        assert_eq!(extent(&regions.iter().find(|r|r["id"]=="a").unwrap()["bounds"])? ,[0.1,0.2,0.3,0.4]);
        assert_eq!(extent(&regions.iter().find(|r|r["id"]=="z").unwrap()["bounds"])? ,[0.7,0.2,0.9,0.4]);
        assert_eq!(actual["artworkObservation"]["relations"][0]["at"],"t");Ok(())
    }
    #[test]fn authored_clearance_retains_roles_and_fixed_scale_while_rejecting_overlap()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let selection=json!({"atoms":{"a":atom("a","first","free-image-plane"),"z":atom("z","last","fixed")}});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{"clearance":{
            "semantic":"spatial","type":"separation","ports":{"first":{"requires":{"/fragment/role":"prop"}},"last":{"requires":{"/fragment/role":"prop"}}},
            "sceneEffect":{"schema":"asterion.theme-scene-effect/1","kind":"separate-x","from":"first","to":"last","minimum":0.15}}}}});
        let rows=super::super::interpretations::interpretations(&method,&selection,2,&mut b)?.unwrap();
        assert_eq!(rows.len(),2);
        // Keep both exact directional alternatives, never their impossible
        // simultaneous reciprocal clearance. Only one fits the fixed image
        // bounds of the subsequent actual observation.
        for row in &rows{assert_eq!(row["sceneRealization"]["effects"].as_object().unwrap().len(),1);}
        let native=json!({"props":{"first":{"bounds":[0.4,0.2,0.6,0.4],"swatch":"ff0000"},
            "last":{"bounds":[0.5,0.2,0.7,0.4],"swatch":"00ff00"}}});
        let mut outcomes=Vec::new();
        for row in rows{
            let composition=json!({"atoms":selection["atoms"],"heavyAtoms":{},"molecule":{"components":["a","z"],"relations":row["relations"]},"sceneRealization":row["sceneRealization"]});
            let actual=project(&composition,&native,&mut b)?.unwrap();
            if actual["state"]!="actual-source-bound-theme-realization"{continue;}
            let regions=actual["artworkObservation"]["regions"].as_array().unwrap();
            let a=extent(&regions.iter().find(|r|r["id"]=="a").unwrap()["bounds"])?;
            let z=extent(&regions.iter().find(|r|r["id"]=="z").unwrap()["bounds"])?;
            assert_eq!(z,[0.5,0.2,0.7,0.4]);assert!((a[2]-a[0]-0.2).abs()<1e-8);
            let relation=&actual["artworkObservation"]["relations"][0];
            let gap=if relation["from"]=="a"{z[0]-a[2]}else{a[0]-z[2]};
            assert!(gap>=0.15-1e-8);outcomes.push(gap);
        }
        assert!(!outcomes.is_empty());Ok(())
    }
    #[test]fn fresh_layout_balances_required_separation_and_preserves_fixed_geometry(){
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let make=|bounds,free|Region{source:Value::Null,bounds,free,scale:None};
        let original=BTreeMap::from([("a".into(),make([0.35,0.2,0.55,0.6],true)),
            ("z".into(),make([0.45,0.2,0.65,0.6],true)),("fixed".into(),make([0.7,0.1,0.9,0.3],false))]);
        let effects=json!({"separation":{"kind":"left","minimum":0.4,"from":{"regionId":"a"},"to":{"regionId":"z"}}});
        let effects=effects.as_object().unwrap();
        let mut old=original.clone();assert!(layout(&mut old,effects,0,&mut b).unwrap());
        let mut fresh=original.clone();let mut proof=None;
        assert!(scalable_layout_policy(&mut fresh,effects,true,&mut proof,&mut b).unwrap());
        let displacement=|rows:&BTreeMap<String,Region>|rows.iter().map(|(id,r)|{
            let prior=original[id].bounds;((r.bounds[0]+r.bounds[2]-prior[0]-prior[2])*0.5).powi(2)
        }).sum::<f64>();
        assert!(displacement(&fresh)<displacement(&old));
        assert!((fresh["a"].bounds[0]-0.2).abs()<1e-9);assert!((fresh["z"].bounds[0]-0.6).abs()<1e-9);
        assert_eq!(fresh["fixed"].bounds,original["fixed"].bounds);
        assert_eq!(proof.unwrap()["derivedFromAuthoredOriginalCoordinates"],true);
    }
    #[test]fn authored_reflection_and_alignment_restore_relative_composition_without_moving_fixed_subject()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let selection=json!({"atoms":{"a":atom("a","fixed","fixed"),"z":atom("z","free","free-image-plane")}});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{"symmetric":{
            "semantic":"spatial","type":"opposed-center","ports":{"first":{"requires":{"/fragment/role":"prop"}},"second":{"requires":{"/fragment/role":"prop"}}},
            "sceneEffect":{"schema":"asterion.theme-scene-effect/1","kind":"mirror-x","from":"first","to":"second","maximumOffset":0.0,"axisPosition":0.5}}}}});
        let alternatives=super::super::interpretations::interpretations(&method,&selection,1,&mut b)?.unwrap();
        let row=&alternatives[0];let composition=json!({"atoms":selection["atoms"],"heavyAtoms":{},"molecule":{"components":["a","z"],"relations":row["relations"]},"sceneRealization":row["sceneRealization"]});
        let native=json!({"props":{"fixed":{"bounds":[0.15,0.2,0.35,0.4],"swatch":"ff0000"},"free":{"bounds":[0.4,0.2,0.6,0.4],"swatch":"0000ff"}}});
        let projected=project(&composition,&native,&mut b)?.unwrap();
        assert_eq!(projected["state"],"actual-source-bound-theme-realization");
        let regions=projected["artworkObservation"]["regions"].as_array().unwrap();
        let a=extent(&regions[0]["bounds"])?;let z=extent(&regions[1]["bounds"])?;
        assert_eq!(a,[0.15,0.2,0.35,0.4]);assert!((z[0]-0.65).abs()<1e-9);assert!((z[2]-0.85).abs()<1e-9);
        let relation=&projected["artworkObservation"]["relations"][0];
        assert_eq!(relation["axisPosition"],0.5);assert_eq!(relation["kind"],"mirror-x");
        assert_eq!(projected["physicalSceneUnchanged"],true);Ok(())
    }
    #[test]fn same_atoms_have_distinct_actual_image_plane_placement_and_fixed_world_geometry(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let selection=json!({"atoms":{"a":atom("a","lantern","free-image-plane"),"b":atom("b","water","free-image-plane")}});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{"staging":{
            "semantic":"spatial","type":"staged-before","ports":{"left":{"requires":{"/fragment/role":"prop"}},"right":{"requires":{"/fragment/role":"prop"}}},
            "orders":[{"axis":"horizontal","before":"left","after":"right"}],
            "sceneEffect":{"schema":"asterion.theme-scene-effect/1","kind":"left","from":"left","to":"right","minimum":0.4}}}}});
        let alternatives=super::super::interpretations::interpretations(&method,&selection,2,&mut b).unwrap().unwrap();
        assert_eq!(alternatives.len(),2);
        let native=json!({"props":{"lantern":{"bounds":[0.35,0.2,0.55,0.6],"swatch":"ff0000"},
            "water":{"bounds":[0.45,0.2,0.65,0.6],"swatch":"0000ff"}},"world":{"geometry":"unchanged"}});
        let mut outputs=Vec::new();
        for row in &alternatives{
            let composition=json!({"atoms":selection["atoms"],"heavyAtoms":{},"scores":{"D":7.},
                "molecule":{"components":["a","b"],"relations":row["relations"]},"sceneRealization":row["sceneRealization"]});
            let witness=super::super::interpretations::witness(&composition,row,&mut b).unwrap();
            assert_eq!(witness["authoredSceneEffectsPreserved"],true);
            let projected=project(&composition,&native,&mut b).unwrap().unwrap();
            assert_eq!(projected["state"],"actual-source-bound-theme-realization","{composition}");
            assert_eq!(projected["physicalSceneUnchanged"],true);
            assert!(projected["independentImagePlaneRegionsRestaged"].as_u64().unwrap()>0);
            let actual=&projected["artworkObservation"];
            let relation=&actual["relations"][0];
            let regions=actual["regions"].as_array().unwrap();
            let a=regions.iter().find(|r|r["id"]==relation["from"]).unwrap();
            let z=regions.iter().find(|r|r["id"]==relation["to"]).unwrap();
            let a=extent(&a["bounds"]).unwrap();let z=extent(&z["bounds"]).unwrap();
            assert!((z[0]+z[2]-a[0]-a[2])*0.5>=0.4-1e-9);
            assert!((a[2]-a[0]-0.2).abs()<1e-9);assert!((z[2]-z[0]-0.2).abs()<1e-9);
            assert_eq!(projected["qualityAccepted"],false);
            outputs.push(actual.clone());
            let mut lost=composition.clone();lost.as_object_mut().unwrap().remove("sceneRealization");
            assert!(super::super::interpretations::witness(&lost,row,&mut b).is_err());
            let mut tampered=composition.clone();tampered["sceneRealization"]["regions"]["a"]["binding"]["boundsPath"]=json!("/props/water/bounds");
            assert!(project(&tampered,&native,&mut b).is_err());
        }
        assert_ne!(outputs[0]["regions"],outputs[1]["regions"]);
        assert_ne!(outputs[0]["relations"][0]["from"],outputs[1]["relations"][0]["from"]);
        let fixed=json!({"atoms":{"a":atom("a","lantern","fixed"),"b":atom("b","water","fixed")}});
        let variants=super::super::interpretations::interpretations(&method,&fixed,1,&mut b).unwrap().unwrap();
        let row=&variants[0];
        let composition=json!({"atoms":fixed["atoms"],"heavyAtoms":{},"molecule":{"components":["a","b"],"relations":row["relations"]},"sceneRealization":row["sceneRealization"]});
        assert_eq!(project(&composition,&native,&mut b).unwrap().unwrap()["state"],"unresolved-authored-layout");
    }
    #[test]fn authored_relative_scale_changes_composition_without_distorting_fixed_geometry(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut a=atom("a","lantern","free-image-plane");
        let mut z=atom("b","water","free-image-plane");
        a["native"]["sceneBinding"]["scaleRange"]=json!([0.3,2]);z["native"]["sceneBinding"]["scaleRange"]=json!([0.3,2]);
        let selection=json!({"atoms":{"a":a,"b":z}});
        let method=json!({"themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{"scale":{
            "semantic":"visual-hierarchy","type":"dominant","ports":{"large":{"requires":{"/fragment/role":"prop"}},"small":{"requires":{"/fragment/role":"prop"}}},
            "sceneEffect":{"schema":"asterion.theme-scene-effect/1","kind":"larger","from":"large","to":"small","minimum":4}}}}});
        let alternatives=super::super::interpretations::interpretations(&method,&selection,2,&mut b).unwrap().unwrap();
        assert_eq!(alternatives.len(),2);
        let native=json!({"props":{"lantern":{"bounds":[0.35,0.2,0.55,0.6],"swatch":"ff0000"},
            "water":{"bounds":[0.45,0.2,0.65,0.6],"swatch":"0000ff"}},"world":{"geometry":"unchanged"}});
        let mut outputs=Vec::new();
        for row in &alternatives{
            let composition=json!({"atoms":selection["atoms"],"heavyAtoms":{},"scores":{"D":7},
                "molecule":{"components":["a","b"],"relations":row["relations"]},"sceneRealization":row["sceneRealization"]});
            let projected=project(&composition,&native,&mut b).unwrap().unwrap();
            assert_eq!(projected["state"],"actual-source-bound-theme-realization","{composition}");
            assert_eq!(projected["physicalSceneUnchanged"],true);
            assert_eq!(projected["independentImagePlaneRegionsUniformlyScaled"],2);
            let actual=&projected["artworkObservation"];let r=&actual["relations"][0];
            let regions=actual["regions"].as_array().unwrap();
            let from=extent(&regions.iter().find(|row|row["id"]==r["from"]).unwrap()["bounds"]).unwrap();
            let to=extent(&regions.iter().find(|row|row["id"]==r["to"]).unwrap()["bounds"]).unwrap();
            for a in [from,to]{assert!(((a[2]-a[0])/(a[3]-a[1])-0.5).abs()<1e-8);}
            assert!((from[2]-from[0])*(from[3]-from[1])+1e-9>=4.*(to[2]-to[0])*(to[3]-to[1]));
            outputs.push(actual.clone());
        }
        assert_ne!(outputs[0]["regions"],outputs[1]["regions"]);
        // Actual joint containment + directional touch + area ratios must
        // all constrain the same scale/center variables, not be post hoc labels.
        let mut rows=BTreeMap::new();
        for (id,bounds,scale,free) in [("outer",[0.1,0.1,0.9,0.9],None,false),
            ("left",[0.35,0.30,0.65,0.60],Some([0.3,2.]),true),
            ("right",[0.35,0.30,0.65,0.60],Some([0.3,2.]),true)]{
            rows.insert(id.to_owned(),Region{source:Value::Null,bounds,free,scale});
        }
        let edge=|kind:&str,a:&str,z:&str,n:f64|json!({"kind":kind,"from":{"regionId":a},"to":{"regionId":z},"minimum":n});
        let mut touch=edge("touch","left","right",0.);touch["touchAxis"]=json!("horizontal");
        let effects=json!({"contain-left":edge("inside-bounds","left","outer",0.),"contain-right":edge("inside-bounds","right","outer",0.),
            "dominance":edge("larger","left","right",4.),"touch":touch});
        assert!(scalable_layout(&mut rows,effects.as_object().unwrap(),&mut b).unwrap());
        assert_eq!(rows["outer"].bounds,[0.1,0.1,0.9,0.9]);
        let a=rows["left"].bounds;let z=rows["right"].bounds;
        assert!((a[2]-z[0]).abs()<1e-9);
        assert!(a[0]>=0.1-1e-9&&z[2]<=0.9+1e-9);
        assert!((a[2]-a[0])+1e-9>=2.*(z[2]-z[0]));
    }

}
