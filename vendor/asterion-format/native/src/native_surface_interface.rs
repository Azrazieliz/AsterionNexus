//! E03 contextual fit correction. The actual enrolled surface fitter, not
//! this view, derives boundary protection, UV alias constraints and geometry.
use super::*;

fn region_options(asset:&Value,b:&mut Budget<'_>)->Result<Value>{
    let parts=asset["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: actual native surface components")?;
    let mut identities=BTreeSet::new();
    let mut result=Vec::new();
    let mut projected=0u64;
    for part in parts{
        b.charge(1,0)?;b.check()?;
        let id=operative::field(part,"id")?;
        if id.is_empty()||!identities.insert(id){return Err("E_INTEGRITY: native component identity".into());}
        let vertices=part["vertices"].as_array().ok_or("E_TYPE: actual surface vertices")?;
        let triangles=part["triangles"].as_array().ok_or("E_TYPE: actual surface triangles")?;
        let labels=part["faceLabels"].as_array().filter(|rows|rows.len()==triangles.len()).ok_or("E_INTEGRITY: actual face label incidence")?;
        if part["topologyVertices"].as_array().is_none_or(|rows|rows.len()!=vertices.len()){return Err("E_INTEGRITY: actual native topology correspondence".into());}
        projected=projected.checked_add((id.len() as u64).checked_add(8192).ok_or("E_LIMIT: component metadata")?).ok_or("E_LIMIT: native surface region projection")?;
        if projected>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete native component/face selection metadata".into());}
        let mut counts=BTreeMap::<&str,u64>::new();
        for row in labels{
            let label=row.as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: actual face label")?;
            b.charge(label.len()as u64+1,0)?;
            if !counts.contains_key(label){
                projected=projected.checked_add((label.len() as u64).checked_add(512).ok_or("E_LIMIT: face label metadata")?).ok_or("E_LIMIT: native surface region projection")?;
                if projected>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: complete native component/face selection metadata".into());}
            }
            let count=counts.entry(label).or_insert(0);*count=count.checked_add(1).ok_or("E_LIMIT: face label count")?;
        }
        result.push(json!({"component":id,"label":part["name"].as_str().unwrap_or(id),"triangleCount":triangles.len(),"vertexCount":vertices.len(),
            "faceLabels":counts.into_iter().map(|(label,count)|json!({"label":label,"triangleCount":count})).collect::<Vec<_>>()}));
    }
    Ok(Value::Array(result))
}
// Join only named incidences from this retained native construction. Never
// project a grant, lease, latent, image, unrestricted source record or a
// guessed one-to-one feature link from the whole-result consumption list.
fn component_study(body:&Value,component:&str,b:&mut Budget<'_>)->Result<Value>{
    let mut found=None;
    for part in body["asset"]["components"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        if part["id"]==component&&found.replace(part).is_some(){
            return Err("E_INTEGRITY: ambiguous retained component".into());
        }
    }
    let part=found.ok_or("E_SCOPE: unknown native component")?;
    let count=|v:&Value|v.as_array().map_or(0,Vec::len);
    let scalar=|v:&Value|match v{
        Value::Number(n)=>n.to_string(),
        Value::String(s) if s.len()<=128&&!s.chars().any(char::is_control)=>s.clone(),
        _=>"not specified".to_owned()
    };
    let mut notes=vec![format!("{} vertices · {} triangles · {} UV pairs",
        count(&part["vertices"]),count(&part["triangles"]),count(&part["uv"]))];
    let requirements=&body["surfaceRequirements"];
    let mut matched=false;
    for row in requirements["components"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        if row["component"]!=component{continue;}
        if matched{return Err("E_INTEGRITY: ambiguous component requirements".into());}matched=true;
        notes.push(format!("Targets · connected {} · open loops {} · genus {} · UV {}",
            scalar(&row["connectedComponents"]),scalar(&row["boundaryLoops"]),scalar(&row["genusSum"]),scalar(&row["uvMode"])));
        notes.push(format!("{} protected vertices · {} constrained edges · target length {} m",
            count(&row["protectedVertices"]),count(&row["featureEdges"]),scalar(&row["targetEdgeLength"])));
    }
    let mut interfaces=0usize;let mut clearance=None;
    for row in requirements["radialInterfaces"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        if row["innerComponent"]==component||row["outerComponent"]==component{
            interfaces+=1;clearance=Some(&row["minimumRadialClearanceMetres"]);
        }
    }
    if let Some(value)=clearance{
        notes.push(if interfaces==1{format!("Radial interface · required clearance {} m",scalar(value))}
            else{format!("{} radial clearance constraints",interfaces)});
    }
    let (mut fit,mut held)=(0usize,0usize);
    for row in body["referenceAcquisition"]["observations"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        if row["component"]==component{match row["partition"].as_str(){
            Some("fit")=>fit+=1,Some("heldout")=>held+=1,_=>{}
        }}
    }
    if fit+held>0{notes.push(format!("Reference correspondences · {} fitting · {} held out (not acceptance)",fit,held));}
    if let Some(slot)=part["material"].as_u64(){
        let material=&body["asset"]["materials"][usize::try_from(slot)?];
        notes.push(format!("Material {} · {} · metallic {} · roughness {}",slot,scalar(&material["id"]),
            scalar(&material["metallic"]),scalar(&material["roughness"])));
        for row in body["learnedSurfaceTextures"].as_array().into_iter().flatten(){
            b.charge(1,0)?;
            if row["index"]==slot&&row["id"]==material["id"]{
                notes.push(format!("Generated UV appearance · reopened RGBA SHA-256 {}",scalar(&row["reopenedRgbaSha256"])));break;
            }
        }
    }
    let mut link=|role:&str,pin:&Value|{
        if let (Some(ns),Some(rev))=(pin["namespace"].as_str(),pin["revision"].as_str()){
            if !ns.is_empty()&&!rev.is_empty()&&ns.len()<=128&&rev.len()<=128&&
                !ns.chars().chain(rev.chars()).any(char::is_control){
                notes.push(format!("{} · {} @ {}",role,ns,rev));
            }
        }
    };
    let previous=&body["surfaceCorrection"]["priorEvidence"];
    let origin=if body["nativeCharacterSource"].is_object(){&body["nativeCharacterSource"]}else{&previous["inheritedCharacter"]};
    let supplements=if body["nativeCharacterSupplements"].is_array(){&body["nativeCharacterSupplements"]}else{&previous["inheritedCharacterElements"]};
    let mut element=None;
    for row in supplements.as_array().into_iter().flatten(){
        b.charge(1,0)?;
        for id in row["independentAdditionalComponentIds"].as_array().into_iter().flatten(){
            b.charge(1,0)?;
            if id==component&&element.replace(row).is_some(){return Err("E_INTEGRITY: ambiguous retained element".into());}
        }
    }
    if let Some(row)=element{link("Additional element origin",&row["independentCharacterElementSource"]);}
    else if body["nativeCharacterSource"].is_object(){link("Character geometry origin",origin);}
    else if origin.is_object(){link("Predecessor Character (not a new measurement)",origin);}
    link("Whole-design Theme",&body["themeBinding"]["theme"]["source"]);
    link("Whole-design style variant",&body["styleConstruction"]["source"]);
    let mut probes=0usize;
    for sample in body["articulationCompatibility"]["observations"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        for row in sample["components"].as_array().into_iter().flatten(){
            b.charge(1,0)?;if row["component"]==component{probes+=1;break;}
        }
    }
    if probes>0{link("Sampled Motion compatibility",&body["articulationCompatibility"]["source"]);}
    if probes>0{notes.push(format!("{} poses checked on this component · not independent evidence",probes));}
    Ok(json!({"component":component,"facts":notes}))
}

fn select_regions(choices:&Value,request:&Value,b:&mut Budget<'_>)->Result<Value>{
    let rows=request.as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: select actual surface regions")?;
    let options=choices.as_array().ok_or("E_INTEGRITY: native surface region choices")?;
    let mut selected=BTreeSet::new();let mut result=Vec::new();
    for row in rows{
        b.charge(1,0)?;
        let id=operative::field(row,"component")?;
        if !selected.insert(id){return Err("E_SCOPE: repeated component selection".into());}
        let part=options.iter().find(|p|p["component"]==id).ok_or("E_REFERENT: selected component absent from actual native surface")?;
        let face_labels=if row["faceLabels"].is_null(){Value::Null}else{
            let labels=row["faceLabels"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: select an actual native face label")?;
            let admitted=part["faceLabels"].as_array().ok_or("E_INTEGRITY: native face label metadata")?;
            let mut seen=BTreeSet::new();let mut valid=Vec::new();
            for label in labels{
                let label=label.as_str().ok_or("E_TYPE: selected actual face label")?;
                b.charge(admitted.len()as u64+1,0)?;
                if !seen.insert(label)||!admitted.iter().any(|r|r["label"]==label){return Err("E_SCOPE: selected label is not an actual unique surface label".into());}
                valid.push(json!(label));
            }Value::Array(valid)
        };
        result.push(json!({"component":id,"faceLabels":face_labels}));
    }
    Ok(Value::Array(result))
}
// Enumerate actual native interior-edge incidence; the owned producer alone
// decides exact coplanarity, convexity, UV/feature ancestry and pose authority.
fn edge_page(asset:&Value,component:&str,labels:&Value,after:usize,limit:usize,b:&mut Budget<'_>)->Result<Value>{
    let part=asset["components"].as_array().and_then(|v|v.iter().find(|row|row["id"]==component)).ok_or("E_REFERENT: actual surface component")?;
    let triangles=part["triangles"].as_array().ok_or("E_INTEGRITY: actual oriented triangles")?;
    let vertices=part["vertices"].as_array().ok_or("E_INTEGRITY: actual native vertices")?;
    let faces=part["faceLabels"].as_array().filter(|v|v.len()==triangles.len()).ok_or("E_INTEGRITY: actual face labels")?;
    let allowed=labels.as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: explicit native face labels for diagonal selection")?;
    if allowed.iter().any(|label|!label.is_string()||!faces.contains(label)){return Err("E_SCOPE: actual selected face label".into());}
    if !(1..=128).contains(&limit){return Err("E_RANGE: bounded native edge page".into());}
    let bytes=(triangles.len()as u64).checked_mul(384).ok_or("E_LIMIT: actual edge incidence")?;
    if bytes>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact component edge incidence".into());}
    let mut edges=BTreeMap::<(usize,usize),Vec<(usize,bool)>>::new();
    for(i,face)in triangles.iter().enumerate(){
        b.charge(4,0)?;b.check()?;
        let row=face.as_array().filter(|v|v.len()==3).ok_or("E_INTEGRITY: actual triangle corners")?;
        let mut v=[0;3];for(j,id)in row.iter().enumerate(){v[j]=usize::try_from(id.as_u64().ok_or("E_TYPE: actual vertex index")?)?;}
        if v.iter().any(|i|*i>=vertices.len()){return Err("E_INTEGRITY: actual native vertex incidence".into());}
        for j in 0..3{let(a,z)=(v[j],v[(j+1)%3]);if a==z{return Err("E_INTEGRITY: degenerate actual native edge".into());}
            let key=(a.min(z),a.max(z));let row=edges.entry(key).or_default();
            if row.len()<3{row.push((i,a<z));}
        }
    }
    let mut index=0usize;let mut rows=Vec::new();let mut next=None;
    for((a,z),hits)in edges{
        b.charge(1,0)?;
        if hits.len()!=2||hits[0].1==hits[1].1||faces[hits[0].0]!=faces[hits[1].0]||!allowed.contains(&faces[hits[0].0]){continue;}
        if index>=after{
            if rows.len()==limit{next=Some(index);break;}
            let row=json!({"component":component,"edge":[a,z],"faceLabel":faces[hits[0].0],
                "faceSlots":[hits[0].0,hits[1].0],"positions":[vertices[a],vertices[z]],
                "admission":"requires-owned-exact-topology-verification"});
            b.output(&row)?;rows.push(row);
        }
        index=index.checked_add(1).ok_or("E_LIMIT: actual edge index")?;
    }
    if after>index{return Err("E_RANGE: actual interior edge page offset".into());}
    Ok(json!({"component":component,"faceLabels":labels,"rows":rows,"next":next}))
}
fn material_index(part:&Value,face:usize,count:usize)->Result<usize>{
    let raw=if part["faceMaterials"].is_null(){&part["material"]}else{
        part["faceMaterials"].as_array().filter(|v|v.len()==count).and_then(|v|v.get(face)).ok_or("E_INTEGRITY: actual native face material incidence")?
    };
    Ok(usize::try_from(raw.as_u64().ok_or("E_TYPE: actual material index")?)?)
}
fn verify_material_scope(old:&Value,new:&Value,selected:&Value,edits:&Value,proof:&Value,b:&mut Budget<'_>)->Result<()>{
    let old_parts=old["components"].as_array().ok_or("E_INTEGRITY: original native components")?;
    let new_parts=new["components"].as_array().filter(|v|v.len()==old_parts.len()).ok_or("E_INTEGRITY: corrected native components")?;
    let catalog=old["materials"].as_array().ok_or("E_INTEGRITY: original native material catalog")?;
    let revised=new["materials"].as_array().filter(|v|v.len()>catalog.len()&&v.starts_with(catalog)).ok_or("E_SCOPE: original shared material catalog changed")?;
    let receipts=proof["materialChanges"].as_array().filter(|v|v.len()==selected.as_array().map_or(0,Vec::len)).ok_or("E_INTEGRITY: actual material witnesses")?;
    let mut derived=BTreeSet::new();
    for(a,z)in old_parts.iter().zip(new_parts){
        b.charge(1,0)?;
        let Some(region)=selected.as_array().and_then(|v|v.iter().find(|r|r["component"]==a["id"]))else{
            if a!=z{return Err("E_SCOPE: unselected native component changed".into());}continue;
        };
        let edit=edits.as_array().and_then(|v|v.iter().find(|r|r["component"]==a["id"])).ok_or("E_INTEGRITY: selected material request")?;
        let receipt=receipts.iter().find(|r|r["component"]==a["id"]).ok_or("E_INTEGRITY: actual material receipt")?;
        let old_keys=a.as_object().ok_or("E_INTEGRITY: actual component fields")?;
        let new_keys=z.as_object().ok_or("E_INTEGRITY: actual revised component fields")?;
        if old_keys.iter().any(|(key,value)|!matches!(key.as_str(),"material"|"faceMaterials")&&new_keys.get(key)!=Some(value))||
            new_keys.keys().any(|key|!old_keys.contains_key(key)&&key!="faceMaterials"){
            return Err("E_SCOPE: scoped material change modified geometry or unrelated fields".into());
        }
        let count=a["triangles"].as_array().ok_or("E_INTEGRITY: actual original triangles")?.len();
        let labels=a["faceLabels"].as_array().filter(|v|v.len()==count).ok_or("E_INTEGRITY: actual original face incidence")?;
        let allowed=region["faceLabels"].as_array();let mut changed=Vec::new();let mut remap=BTreeMap::new();
        for(face,label)in labels.iter().enumerate(){
            b.charge(1,0)?;
            let previous=material_index(a,face,count)?;let next=material_index(z,face,count)?;
            let from=catalog.get(previous).ok_or("E_INTEGRITY: original face material")?;
            let to=revised.get(next).ok_or("E_INTEGRITY: actual revised face material")?;
            if allowed.is_some_and(|v|!v.contains(label)){
                if previous!=next{return Err("E_SCOPE: unselected face material changed".into());}continue;
            }
            if previous==next{
                if [("baseColor","base_color"),("metallic","metallic"),("roughness","roughness")].iter().any(|(key,field)|edit.get(*key).is_some_and(|v|from.get(*field)!=Some(v))){
                    return Err("E_SCOPE: selected requested material value was not applied".into());
                }
                continue;
            }
            if next<catalog.len()||from==to{return Err("E_SCOPE: selected face did not obtain its actual private material revision".into());}
            let before=from.as_object().ok_or("E_INTEGRITY: original material record")?;
            let after=to.as_object().ok_or("E_INTEGRITY: corrected material record")?;
            for(key,value)in before{
                let requested=match key.as_str(){"base_color"=>edit.get("baseColor"),"metallic"=>edit.get("metallic"),"roughness"=>edit.get("roughness"),_=>None};
                if after.get(key)!=Some(requested.unwrap_or(value)){return Err("E_SCOPE: material revision changed an unrequested property".into());}
            }
            for(key,value)in after{
                if !before.contains_key(key){
                    let requested=match key.as_str(){"base_color"=>edit.get("baseColor"),"metallic"=>edit.get("metallic"),"roughness"=>edit.get("roughness"),_=>None};
                    if requested!=Some(value){return Err("E_SCOPE: unrequested additional material property".into());}
                }
            }
            if remap.insert(previous,next).is_some_and(|v|v!=next){return Err("E_INTEGRITY: inconsistent private material remap".into());}
            derived.insert(next);changed.push(face);
        }
        if changed.is_empty(){return Err("E_SCOPE: no actual selected material change".into());}
        if receipt["scope"]=="exact-face-labels"||!a["faceMaterials"].is_null(){
            if receipt["changedFaceIndices"]!=json!(changed)||receipt["materialRemap"]!=json!(remap.into_iter().collect::<Vec<_>>()){
                return Err("E_INTEGRITY: actual scoped face material witness differs from retained assignments".into());
            }
        }else if receipt["priorMaterial"]!=a["material"]||receipt["material"]!=z["material"]{
            return Err("E_INTEGRITY: actual component material witness differs".into());
        }
    }
    if derived.len()!=revised.len()-catalog.len(){return Err("E_INTEGRITY: unbound private material revisions".into());}
    Ok(())
}
fn verify_diagonals(old:&Value,new:&Value,selected:&Value,edits:&Value,proof:&Value,b:&mut Budget<'_>)->Result<()>{
    let original=old["components"].as_array().ok_or("E_INTEGRITY: actual original components")?;
    let corrected=new["components"].as_array().filter(|v|v.len()==original.len()).ok_or("E_INTEGRITY: actual revised components")?;
    let edits=edits.as_array().ok_or("E_TYPE: actual selected diagonals")?;
    let witnesses=proof["topologyChanges"].as_array().filter(|v|v.len()==edits.len()).ok_or("E_INTEGRITY: actual diagonal replacement witnesses")?;
    if proof["changedVertices"]!=0||proof["insertedVertices"]!=0||proof["untargetedState"]!="exactly-retained"||old["materials"]!=new["materials"]{
        return Err("E_SCOPE: diagonal replacement altered vertices or material authority".into());
    }
    for(a,z)in original.iter().zip(corrected){
        b.charge(1,0)?;
        let Some(region)=selected.as_array().and_then(|v|v.iter().find(|r|r["component"]==a["id"]))else{
            if a!=z{return Err("E_SCOPE: unselected component changed".into());}continue;
        };
        let labels=region["faceLabels"].as_array().ok_or("E_SCOPE: explicit protected face-label cut")?;
        for key in ["id","vertices","normals","uv","topologyVertices","uvVertices","sourceVertexWeights","faceLabels","faceMaterials","material","skin","morphTargets","surfaceFeatures"]{
            if a[key]!=z[key]{return Err("E_SCOPE: diagonal change altered protected vertex, semantic, material or feature fields".into());}
        }
        let before=a["triangles"].as_array().ok_or("E_INTEGRITY: actual prior faces")?;
        let after=z["triangles"].as_array().filter(|v|v.len()==before.len()).ok_or("E_INTEGRITY: corrected actual face slots")?;
        let mut slots=BTreeSet::new();
        for (request,witness)in edits.iter().zip(witnesses).filter(|(request,_)|request["component"]==a["id"]){
            b.charge(1,0)?;
            if witness["component"]!=a["id"]||witness["previous"]!=request["edge"]||witness["operation"]!="replace-exact-interior-diagonal"||
                witness["geometryAndInterpolatedAttributes"]!="exact-unchanged-on-the-open-quadrilateral"{
                return Err("E_INTEGRITY: exact owned diagonal witness".into());
            }
            let pair=witness["orientedFaceSlots"].as_array().filter(|v|v.len()==2).ok_or("E_INTEGRITY: actual affected face slots")?;
            for value in pair{let f=usize::try_from(value.as_u64().ok_or("E_TYPE: actual affected face index")?)?;
                if f>=before.len()||!labels.contains(&a["faceLabels"][f]){return Err("E_SCOPE: changed face outside exact selected labels".into());}
                slots.insert(f);
            }
        }
        if slots.is_empty(){return Err("E_SCOPE: selected component had no actual diagonal replacement".into());}
        let mut changes=0usize;
        for i in 0..before.len(){b.charge(1,0)?;if before[i]!=after[i]{
            if !slots.contains(&i){return Err("E_SCOPE: unselected oriented face changed".into());}changes+=1;
        }}
        if changes==0{return Err("E_SCOPE: selected diagonal did not change actual topology".into());}
    }
    Ok(())
}
impl NativeSession{
    pub(super) fn retained_surface_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        if self.output_only||self.foreign_request(q)||q["hostView"]==true||q["outputView"]==true||
            q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){return Err("E_PERMISSION: open the exact local 3D producer".into());}
        if self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(3))||!self.compute{
            return Ok(json!({"available":false,"reason":"no-local-3d-compute-grant"}));
        }
        let id=operative::field(q,"object")?;
        let Some(record)=self.generated.get(id)else{return Ok(json!({"available":false,"reason":"not-a-retained-surface-result"}));};
        let native=&record["payload"];
        if record["type"]!="media:mesh"||native["role"]!="executable.results"||native["nativeStateRetained"]!=true{return Ok(json!({"available":false}));}
        let construction=operative::field(native,"construction")?;
        let resource=operative::field(native,"resource")?;
        let retained=self.generated.get(construction).ok_or("E_INCOMPLETE: actual retained surface construction")?;
        let body=&retained["payload"];
        if retained["type"]!="owned:E03-construction"||body["exportVerification"]["state"]!="verified-structure"||!body["surfaceProducer"].is_string(){
            return Ok(json!({"available":false,"reason":"no-structurally-observed-retained-surface"}));
        }
        let info=self.resource_info_bounded(resource,b)?;
        if !self.artifacts.contains_key(resource)||info["construction"]!=construction||info["mime"]!="model/gltf-binary"{return Err("E_INTEGRITY: actual retained surface artifact pin".into());}
        for(identity,payload)in [(id,native),(construction,body),(resource,&info)]{
            self.retained_output_right(identity,payload,"local")?;self.check_output_retention(&payload["consumption"],"local",&cancel)?;
        }
        let operation=operative::field(body,"surfaceProducer")?;
        let _projection=self.reserve_external(b.limits.memory_bytes/8)?;
        if q["operation"]=="inspect-component"{
            let _context=self.reserve_external(65536)?;
            if operative::field(q,"component")?.len()>4096{return Err("E_LIMIT: component study identity".into());}
            if q["construction"]!=construction||info["sha256"]!=body["exportVerification"]["sourceSha256"]||
                !info["sha256"].is_string(){return Err("E_INTEGRITY: retained surface study authority".into());}
            let mut page=component_study(body,operative::field(q,"component")?,b)?;
            page["namespace"]=json!(self.source.namespace());page["revision"]=json!(self.source.revision());
            page["object"]=json!(id);page["construction"]=json!(construction);
            b.output(&page)?;return Ok(page);
        }
        let regions=region_options(&body["asset"],b)?;
        let root=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: native producer profile")?;
        let root=self.source.record("objects",&root.object.to_string(),b)?.ok_or("E_INCOMPLETE: native profile record")?;
        let mut choices=Vec::new();
        for object in root["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            b.charge(1,0)?;
            let object=object.as_str().ok_or("E_TYPE: actual production object")?;
            let declaration=self.source.record("objects",object,b)?.ok_or("E_REFERENT: actual surface action")?;
            for(action,signed)in declaration["payload"]["actions"].as_object().into_iter().flatten(){
                if signed["operation"]!=operation||signed["taskOperation"].is_string(){continue;}
                let binding=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":object,"action":action});
                let(_,_,signed,mechanism,actual)=self.ordinary_action_binding(&binding,b,&cancel)?;
                let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
                if actual!=operation||!contract.effects.is_empty()||!["nativeSurfaceCorrection","nativeInputs","instruction","referenceCameras","surfaceFit"].iter().all(|role|contract.inputs.contains_key(*role)){continue;}
                if signed["inputs"].as_object().is_some_and(|fields|["nativeSurfaceCorrection","nativeInputs","instruction","referenceCameras","surfaceFit","surfaceConstruction","solidReconstruction","rigAcquisition","nativeConstruction"].iter().any(|role|fields.contains_key(*role))){continue;}
                let Some(slot)=declaration["payload"]["inputSlots"].as_array().into_iter().flatten().find(|row|row["id"]=="source"&&row["multiple"]==true)else{continue;};
                let mut slot=slot.clone();slot["required"]=json!(true);slot["label"]=json!("Independent reference views for the selected surface");
                choices.push(json!({"object":object,"action":action,"title":declaration["payload"]["title"],"sourceSlot":slot}));
            }
        }
        if q["operation"]=="edges"{
            if choices.is_empty(){return Err("E_CAPABILITY: actual signed surface action is unavailable".into());}
            let component=operative::field(q,"component")?;
            let after=usize::try_from(q["after"].as_u64().unwrap_or(0))?;let limit=usize::try_from(q["limit"].as_u64().unwrap_or(32))?;
            let mut page=edge_page(&body["asset"],component,&q["faceLabels"],after,limit,b)?;
            page["namespace"]=json!(self.source.namespace());page["revision"]=json!(self.source.revision());page["object"]=json!(id);
            b.output(&page)?;return Ok(page);
        }
        if q["operation"]=="prepare"{
            let result=json!({"available":!choices.is_empty(),"namespace":self.source.namespace(),"revision":self.source.revision(),
                "object":id,"construction":construction,"regions":regions,"choices":choices,"scope":"actual-native-component-and-face-label-fit","requiresReferenceViews":true,"requestModes":["geometry","material","refine","retriangulate"],"modeAdmission":"actual-signed-producer-and-returned-scope-verification"});
            b.output(&result)?;return Ok(result);
        }
        if q["operation"]!="invoke"{return Err("E_OPERATION: retained surface correction".into());}
        let choice=choices.iter().find(|row|row["object"]==q["productionObject"]&&row["action"]==q["action"]).ok_or("E_PERMISSION: actual compatible surface producer")?;
        let selected=select_regions(&regions,&q["regions"],b)?;
        let mode=q["mode"].as_str().unwrap_or("geometry");
        let instruction=operative::field(q,"instruction")?.trim();if instruction.is_empty(){return Err("E_TYPE: describe the selected surface correction".into());}
        let mut scope=json!({"schema":"asterion.surface-correction/1","source":{"namespace":self.source.namespace(),"revision":self.source.revision(),"object":construction},"regions":selected});
        let native_inputs=match mode{
            "geometry"=>{
                let originals=q["sources"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: independent original reference views are required for an evidence-based surface fit")?;
                if !q["materialEdits"].is_null()||!q["maximumInsertedVertices"].is_null()||!q["edgeFlips"].is_null(){return Err("E_SCOPE: geometry fitting cannot silently apply another correction mode".into());}
                json!({"source":originals})
            },
            "material"=>{
                if q["sources"].as_array().is_some_and(|v|!v.is_empty())||!q["maximumInsertedVertices"].is_null()||!q["edgeFlips"].is_null(){return Err("E_SCOPE: material correction must not substitute reference geometry".into());}
                let rows=selected.as_array().ok_or("E_TYPE: actual selected components")?;
                let edits=q["materialEdits"].as_array().filter(|v|v.len()==rows.len()).ok_or("E_SCOPE: one explicit material correction per selected complete component")?;
                let mut expected=BTreeSet::new();
                for row in rows{if !expected.insert(operative::field(row,"component")?){return Err("E_SCOPE: exact selected material components".into());}}
                for edit in edits{
                    b.charge(1,0)?;let component=operative::field(edit,"component")?;
                    if !expected.remove(component)||edit.as_object().is_none_or(|m|m.len()<2||m.keys().any(|key|!matches!(key.as_str(),"component"|"baseColor"|"metallic"|"roughness"))){return Err("E_SCOPE: exact selected material fields and component".into());}
                    let unit=|v:&Value|v.as_f64().is_some_and(|n|n.is_finite()&&(0. ..=1.).contains(&n));
                    if edit.get("baseColor").is_some_and(|v|v.as_array().is_none_or(|v|v.len()!=4||!v.iter().all(unit)))||
                        ["metallic","roughness"].iter().any(|key|edit.get(*key).is_some_and(|v|!unit(v))){return Err("E_RANGE: finite native material values in the admitted unit interval".into());}
                }
                scope["mode"]=json!("material");scope["materialEdits"]=q["materialEdits"].clone();json!({})
            },
            "refine"=>{
                if q["sources"].as_array().is_some_and(|v|!v.is_empty())||!q["materialEdits"].is_null()||!q["edgeFlips"].is_null(){return Err("E_SCOPE: native face refinement must not substitute reference geometry or material".into());}
                let bound=q["maximumInsertedVertices"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: bounded selected refinement extent")?;
                let mut count=0u64;
                for row in selected.as_array().ok_or("E_TYPE: selected regions")?{
                    let part=regions.as_array().and_then(|v|v.iter().find(|p|p["component"]==row["component"])).ok_or("E_SCOPE: actual selected component")?;
                    if row["faceLabels"].is_null(){count=count.checked_add(part["triangleCount"].as_u64().ok_or("E_INTEGRITY: selected face count")?).ok_or("E_LIMIT: refinement extent")?;}
                    else{for label in row["faceLabels"].as_array().ok_or("E_TYPE: selected face labels")?{
                        let n=part["faceLabels"].as_array().and_then(|v|v.iter().find(|p|p["label"]==*label)).and_then(|p|p["triangleCount"].as_u64()).ok_or("E_INTEGRITY: selected face incidence")?;
                        count=count.checked_add(n).ok_or("E_LIMIT: refinement extent")?;
                    }}
                }
                if count==0||count>bound{return Err("E_RESOURCE_EXHAUSTED: selected native faces exceed the explicit refinement limit".into());}
                scope["mode"]=json!("refine");scope["maximumInsertedVertices"]=json!(bound);json!({})
            },
            "retriangulate"=>{
                if q["sources"].as_array().is_some_and(|v|!v.is_empty())||!q["materialEdits"].is_null()||!q["maximumInsertedVertices"].is_null(){
                    return Err("E_SCOPE: actual diagonal replacement cannot import replacement geometry or material".into());
                }
                let edits=q["edgeFlips"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact selected native interior edges")?;
                let mut unique=BTreeSet::new();
                for edit in edits{
                    b.charge(1,0)?;
                    let component=operative::field(edit,"component")?;
                    let region=selected.as_array().and_then(|v|v.iter().find(|row|row["component"]==component)).ok_or("E_SCOPE: exact selected diagonal component")?;
                    if region["faceLabels"].as_array().is_none_or(|v|v.is_empty())||edit.as_object().is_none_or(|m|m.len()!=2||!m.contains_key("edge")){
                        return Err("E_SCOPE: explicit selected native face labels and exact vertex indices".into());
                    }
                    let edge=edit["edge"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual edge pair")?;
                    let a=edge[0].as_u64().ok_or("E_TYPE: actual vertex index")?;let z=edge[1].as_u64().ok_or("E_TYPE: actual vertex index")?;
                    if a>=z||!unique.insert((component,a,z)){return Err("E_SCOPE: unique ordered native edge endpoints".into());}
                }
                scope["mode"]=json!("retriangulate");scope["edgeFlips"]=q["edgeFlips"].clone();json!({})
            },
            _=>return Err("E_TYPE: exact native surface correction mode".into()),
        };
        // The signed owned producer alone applies the edit and reimports the
        // actual GLB. The interface verifies its returned scope and actual
        // retained state; it never implements its own fitting/subdivision.
        let request=json!({"operation":"invoke","namespace":self.source.namespace(),"revision":self.source.revision(),"object":choice["object"],"action":choice["action"],
            "selection":{"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,"surfaceRegions":selected},
            "inputs":{"instruction":instruction,"nativeInputs":native_inputs,"nativeSurfaceCorrection":scope,"referenceCameras":[],"surfaceFit":null,
                "surfaceConstruction":null,"solidReconstruction":null,"nativeConstruction":null}});
        let provenance=json!({"source":id,"construction":construction,"regions":selected,"scope":"owned-native-surface-correction",
            "mode":mode,"canonicalPublication":false});
        let construction=construction.to_owned();
        let mut result=self.action_form(&request,b,cancel)?;
        let prior=&self.generated.get(&construction).ok_or("E_INTEGRITY: retained original surface")?["payload"];
        let current=&self.generated.get(operative::field(&result,"construction")?).ok_or("E_INTEGRITY: actual corrected surface")?["payload"];
        let proof=&current["surfaceCorrection"];
        if current["exportVerification"]["state"]!="verified-structure"||proof["source"]!=scope["source"]||proof["regions"]!=selected{
            return Err("E_INTEGRITY: actual owned surface correction and decoded structure verification required".into());
        }
        let old=&prior["asset"];let new=&current["asset"];
        let extent=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(new,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: actual surface comparison")?;
        b.charge(extent.div_ceil(16)+1,0)?;
        if mode=="material"{
            if proof["untargetedState"]!="exactly-retained"||proof["changedVertices"]!=0{
                return Err("E_INTEGRITY: actual scoped material change witness".into());
            }
            verify_material_scope(old,new,&selected,&q["materialEdits"],proof,b)?;
        }else if mode=="retriangulate"{
            verify_diagonals(old,new,&selected,&q["edgeFlips"],proof,b)?;
        }else if mode=="refine"{
            let count=proof["insertedVertices"].as_u64().filter(|v|*v>0&&*v<=scope["maximumInsertedVertices"].as_u64().unwrap_or(0)).ok_or("E_INTEGRITY: actual inserted native vertex extent")?;
            let old_parts=old["components"].as_array().ok_or("E_INTEGRITY: prior native components")?;
            let new_parts=new["components"].as_array().filter(|v|v.len()==old_parts.len()).ok_or("E_INTEGRITY: refined native components")?;
            let edits=proof["topologyChanges"].as_array().filter(|v|v.len()==selected.as_array().map_or(0,Vec::len)).ok_or("E_INTEGRITY: actual refined component mappings")?;
            let mut inserted=0u64;
            for(a,z)in old_parts.iter().zip(new_parts){
                if selected.as_array().is_some_and(|v|v.iter().any(|r|r["component"]==a["id"])){
                    let before=a["vertices"].as_array().ok_or("E_INTEGRITY: original vertex extent")?;
                    let after=z["vertices"].as_array().filter(|v|v.starts_with(before)).ok_or("E_SCOPE: refinement changed existing native vertices")?;
                    inserted=inserted.checked_add((after.len()-before.len())as u64).ok_or("E_LIMIT: actual refinement extent")?;
                    if !edits.iter().any(|row|row["component"]==a["id"]&&row["operation"]=="interior-face-star-subdivision"){return Err("E_INTEGRITY: actual native face subdivision evidence".into());}
                }else if a!=z{return Err("E_SCOPE: refinement changed an unselected native component".into());}
            }
            if inserted!=count{return Err("E_INTEGRITY: actual refinement extent differs from its owned witness".into());}
        }
        result["surfaceCorrectionEvidence"]=proof.clone();
        result["correction"]=provenance;b.output(&result)?;Ok(result)
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn component_context_is_scoped_to_retained_source_and_never_exposes_leases(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut body=json!({"asset":{"components":[{"id":"cloth"},{"id":"body"}]},
            "surfaceRequirements":{"components":[{"component":"cloth","boundaryLoops":2,"uvMode":"recover"}]},
            "nativeCharacterSource":{"namespace":"body-file","revision":"r1"},
            "nativeCharacterSupplements":[{"independentAdditionalComponentIds":["cloth"],
                "independentCharacterElementSource":{"namespace":"cloth-file","revision":"r3","lease":"hidden"}}],
            "themeBinding":{"theme":{"source":{"namespace":"theme-file","revision":"r2"}}}});
        let cloth=component_study(&body,"cloth",&mut b).unwrap().to_string();
        assert!(cloth.contains("open loops 2")&&cloth.contains("cloth-file")&&cloth.contains("theme-file"));
        assert!(!cloth.contains("body-file")&&!cloth.contains("hidden"));
        assert!(component_study(&body,"unknown",&mut b).is_err());
        body["asset"]["components"][1]["id"]=json!("cloth");
        assert!(component_study(&body,"cloth",&mut b).is_err());
    }
    #[test]fn selection_is_resolved_against_actual_component_and_label_incidence(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let regions=json!([{"component":"cloth","faceLabels":[{"label":"hem"},{"label":"body"}]}]);
        assert_eq!(select_regions(&regions,&json!([{"component":"cloth","faceLabels":["hem"]}]),&mut b).unwrap(),json!([{"component":"cloth","faceLabels":["hem"]}]));
        assert!(select_regions(&regions,&json!([{"component":"cloth","faceLabels":["invented"]}]),&mut b).is_err());
        assert!(select_regions(&regions,&json!([{"component":"other","faceLabels":null}]),&mut b).is_err());
    }
}
