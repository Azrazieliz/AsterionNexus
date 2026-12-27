//! E09 source-relative layout competence. Actual typed text hypotheses and
//! disjoint original image apertures establish a conditional measured
//! separation law, not a shared character identity, depth, or scene truth.
//! Enact only against the learned version's exact existing role relation and
//! solved visible artwork anchors. Never rewrite frozen molecular guidance.
use super::*;
pub(super) type Key=(String,String,String);

fn roles(row:&Value)->Option<Key>{
    let p=row.get("predicate").or_else(||row.get("relationship")).or_else(||row.get("relation"))?.as_str()?;
    let (a,z)=if let Some(roles)=row["roles"].as_array().filter(|a|a.len()==2){(roles[0].as_str()?,roles[1].as_str()?)}else{
        (row.get("subject").or_else(||row.get("from"))?.as_str()?,row.get("object").or_else(||row.get("to"))?.as_str()?)};
    if a==z||a.is_empty()||z.is_empty(){return None}
    let(a,z,axis)=match p{"left-of"=>(a,z,"left"),"right-of"=>(z,a,"left"),"above"=>(a,z,"above"),"below"=>(z,a,"above"),_=>return None};
    Some((a.into(),z.into(),axis.into()))
}
fn measured(root:&str,image:&Value,rows:&BTreeMap<&str,&Value>,inverse:bool,axis:usize)->Option<Value>{
    if image["comparison"]!="compatible-projection"||image["imageSourceRoot"]!=root{return None}
    let row=rows.get(root)?;let report=&row["native"]["learnedInterpretation"];
    if row["sha256"]!=root||report["sourceSha256"]!=root||report["producerRevision"]!=row["provenance"]["receipt"]["revision"]||report["producerRevision"].as_str().is_none_or(str::is_empty){return None}
    let actual=|label:&Value|->Option<([u64;4],[u64;2])>{
        let pointer=label["scopePointer"].as_str()?;
        let path=pointer.strip_suffix("/encodedRasterRect")?;
        let scope=row["native"].pointer(path)?;
        let rect=rect(&scope["encodedRasterRect"])?;
        if rect!=super::rect(&label["encodedRasterRect"])?||scope["regionId"]!=label["region"]{return None}
        let w=scope["sourceWidth"].as_u64()?;let h=scope["sourceHeight"].as_u64()?;
        if w==0||h==0||rect[0]>=rect[2]||rect[1]>=rect[3]||rect[2]>w||rect[3]>h{return None}
        if row["native"]["observations"].as_array().is_none_or(|r|!r.iter().any(|o|o["width"]==w&&o["height"]==h)){return None}
        Some((rect,[w,h]))
    };
    let (left,right)=if inverse{(&image["rightRegion"],&image["leftRegion"])}else{(&image["leftRegion"],&image["rightRegion"])};
    let (a,extent)=actual(left)?;let (z,other)=actual(right)?;
    if extent!=other||a[axis+2]>z[axis]{return None}
    let gap=((z[axis]as f64+z[axis+2]as f64)-(a[axis]as f64+a[axis+2]as f64))*0.5/extent[axis]as f64;
    if !gap.is_finite()||gap<=0.||gap>1.{return None}
    Some(json!({"sourceRoot":root,"first":left,"second":right,"sourceExtent":extent,"normalizedCenterSeparation":gap}))
}
pub(super) fn source_laws(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<Key,Value>>{
    let Some(evidence)=context["task"]["evidence"].as_array()else{return Ok(BTreeMap::new())};
    let mut rows=BTreeMap::new();let mut duplicates=BTreeSet::new();
    for row in evidence{b.charge(1,c)?;if let Some(root)=row["root"].as_str(){if rows.insert(root,row).is_some(){duplicates.insert(root);}}}
    rows.retain(|root,_|!duplicates.contains(root));
    let graph=multimodal_graph(evidence,true,None,b,c)?;
    let mut text_graphs=BTreeMap::<&str,Value>::new();let mut results=BTreeMap::<Key,Value>::new();let mut conflicts=BTreeSet::new();
    for relation in graph["relations"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let Some(root)=relation["textSourceRoot"].as_str()else{continue};
        let Some(row)=rows.get(root)else{continue};
        let Some(raw)=row["native"]["observations"].as_array().and_then(|r|{let mut t=r.iter().filter_map(|o|o["selection"]["text"].as_str());let x=t.next()?;t.next().is_none().then_some(x)})else{continue};
        if row["sha256"]!=root||format!("{:x}",Sha256::digest(raw.as_bytes()))!=root||row["bytes"]!=raw.len(){continue}
        if !text_graphs.contains_key(root){if let Some(g)=text_policy(&row["native"],row,root,true,b,c)?{text_graphs.insert(root,g);}}
        let Some(source_graph)=text_graphs.get(root)else{continue};
        let record=&relation["textualJointRecord"];
        if ["condition","exception"].iter().any(|k|record["jointFields"].get(*k).is_some()){continue}
        let Some(l)=relation["subjectField"].as_str()else{continue};let Some(r)=relation["objectField"].as_str()else{continue};
        let Some(p)=["predicate","relationship","relation"].into_iter().find(|k|record["jointFields"].get(*k).is_some())else{continue};
        let (Some((a,aspan)),Some((z,zspan)),Some((predicate,pspan)))=(motion_clock::exact_agreed(record,l,raw,source_graph,b,c)?,
            motion_clock::exact_agreed(record,r,raw,source_graph,b,c)?,motion_clock::exact_agreed(record,p,raw,source_graph,b,c)?)else{continue};
        let mut spans=[aspan,zspan,pspan];spans.sort_unstable();if spans.windows(2).any(|p|p[0].1>p[1].0){continue}
        let Some(key)=roles(&json!({"predicate":predicate,"subject":a,"object":z}))else{continue};
        let inverse=matches!(predicate,"right-of"|"below");let axis=usize::from(key.2=="above");
        let mut by_root=BTreeMap::new();let mut opposition=false;
        for image in relation["imageComparisons"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            if image["comparison"]=="opposite-projection"{opposition=true;continue}
            let Some(image_root)=image["imageSourceRoot"].as_str().filter(|s|*s!=root)else{continue};
            if let Some(witness)=measured(image_root,image,&rows,inverse,axis){by_root.insert(image_root,witness);}
        }
        if opposition{conflicts.insert(key);continue}
        if by_root.len()<2{continue}
        // Stable holdout chosen by original digest, never best residual.
        let (_,held)=by_root.pop_last().unwrap();let fit=by_root.into_values().collect::<Vec<_>>();
        let minimum=fit.iter().filter_map(|r|r["normalizedCenterSeparation"].as_f64()).fold(f64::INFINITY,f64::min);
        if held["normalizedCenterSeparation"].as_f64().is_none_or(|v|v<minimum){continue}
        let law=json!({"from":key.0,"to":key.1,"kind":key.2,"minimum":minimum,
            "textSourceRoot":root,"exactTextRoleSpans":{"subject":aspan,"predicate":pspan,"object":zspan},
            "fitOriginalWitnesses":fit,"heldOriginalWitness":held,"heldExcludedFromFit":true,
            "conditionalAcquiredRoles":true,"sameIdentityEstablished":false,"physicalDepthEstablished":false});
        if let Some(prior)=results.get(&key){
            // Same semantic directional relation from another text may
            // support different source scope; don't union numerical laws.
            if prior["minimum"]!=law["minimum"]{conflicts.insert(key);}
        }else{let n=crate::native_program::value_bytes(&law,b.max_bytes,0)?;b.reserve(n+256)?;results.insert(key,law);}
    }
    let opposites=results.keys().filter(|k|results.contains_key(&(k.1.clone(),k.0.clone(),k.2.clone()))).cloned().collect::<BTreeSet<_>>();
    results.retain(|k,_|!conflicts.contains(k)&&!opposites.contains(k));Ok(results)
}

fn declared(version:&Value,key:&Key)->bool{
    // The learned version must itself propose this exact typed relation.
    // Do not create a scene semantic role from a word in a source label.
    let rows=&version["relations"];
    rows.as_array().into_iter().flatten().chain(rows.as_object().into_iter().flat_map(|v|v.values()))
        .any(|r|roles(r).as_ref()==Some(key))
}

pub(super) fn enact(candidate:&mut Value,laws:&BTreeMap<Key,Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K03"||laws.is_empty(){return Ok(Value::Null)}
    let Some(versions)=candidate["data"]["theme"]["versions"].as_object()else{return Ok(Value::Null)};
    let mut prepared=BTreeMap::<String,Value>::new();
    for(id,version)in versions{
        b.charge(1,c)?;
        if !version["composition"]["sceneRealization"].is_null()||version.get("sourceSpatialLayout").is_some(){continue}
        let relations=laws.iter().filter(|(key,_)|declared(version,key)).map(|(_,law)|law.clone()).collect::<Vec<_>>();
        if relations.is_empty(){continue}
        let layout=json!({"schema":"asterion.theme-acquired-reference-spatial-layout/1","relations":relations,
            "canonicalTruth":false,"independentlyAccepted":false});
        b.reserve(crate::native_program::value_bytes(&layout,b.max_bytes,0)?+256)?;
        prepared.insert(id.clone(),layout);
    }
    if prepared.is_empty(){return Ok(Value::Null)}
    let operation="theme.construct";
    let Some(key)=candidate["operations"][operation]["nativeRef"].as_str()else{return Ok(Value::Null)};
    let Some(export)=candidate["exports"].get(operation).filter(|v|v["object"]==candidate["operations"][operation])else{return Ok(Value::Null)};
    let Some(rows)=candidate["mechanisms"].as_array()else{return Ok(Value::Null)};
    let mut matches=rows.iter().enumerate().filter(|(_,r)|r["key"]==key);
    let Some((index,row))=matches.next()else{return Ok(Value::Null)};
    if matches.next().is_some()||row["kernel"]!="native.program"||row["program"]["schema"]!="asterion.program/1"||
        row["contract"]["inputs"].get("version").is_none()||row["contract"]["outputs"].get("solutions").is_none()||
        !row["program"]["body"].is_object(){return Ok(Value::Null)}
    let Some(roots)=export["closureRoots"].as_array()else{return Ok(Value::Null)};
    let root=json!({"table":"objects","id":{"nativeRef":"$profile"}});let add_root=!roots.contains(&root);
    let mut program=row["program"].clone();let original=program["body"].take();
    let constant=|v:Value|json!({"op":"const","value":v});
    let var=|n:&str|json!({"op":"var","name":n});
    let get=|v:Value,p:&str|json!({"op":"get","value":v,"path":p});
    let rec=|fields:Value|json!({"op":"record","fields":fields});
    let merge=|a:Value,z:Value|json!({"op":"merge","replace":true,"args":[a,z]});
    let version=json!({"op":"input","path":"/version"});
    let base=var("__creator_reference_base");
    let page=var("__creator_reference_page");
    let layout=get(json!({"op":"at","value":get(json!({"op":"at","value":get(page.clone(),"/records"),"key":constant(json!(0))}),"/payload/data/theme/versions"),"key":version.clone()}),"/sourceSpatialLayout");
    let query=json!({"op":"native.query","request":rec(json!({"operation":constant(json!("get")),"kind":constant(json!("objects")),
        "revision":constant(json!("self")),"id":constant(json!({"nativeRef":"$profile"})),"limit":constant(json!(1))}))});
    let solution=var("__creator_reference_solution");
    let live=json!({"op":"let","bindings":[{"name":"__creator_reference_page","value":query},{"name":"__creator_reference_layout","value":layout}],
        "body":merge(base.clone(),rec(json!({"solutions":{"op":"map","value":get(base.clone(),"/solutions"),
        "itemName":"__creator_reference_solution","body":merge(solution.clone(),rec(json!({"native":{"op":"theme.apply-source-spatial-layout",
            "native":get(solution,"/native"),"layout":var("__creator_reference_layout")}})))}})))});
    program["body"]=json!({"op":"let","bindings":[{"name":"__creator_reference_base","value":original}],
        "body":{"op":"if","condition":{"op":"compare","operator":"in","args":[version,constant(json!(prepared.keys().collect::<Vec<_>>()))]},
        "then":live,"else":base}});
    b.reserve(crate::native_program::value_bytes(&program,b.max_bytes,0)?+256)?;
    let ids=prepared.keys().cloned().collect::<Vec<_>>();
    for(id,layout)in prepared{candidate["data"]["theme"]["versions"][id]["sourceSpatialLayout"]=layout;}
    candidate["mechanisms"][index]["program"]=program;
    if add_root{candidate["exports"][operation]["closureRoots"].as_array_mut().unwrap().push(root);}
    Ok(json!({"schema":"asterion.creator-theme-source-layout-enactment/1","state":"source-derived-live-version-operation",
        "versions":ids,"operation":operation,"canonicalTruth":false,"artisticQualityVerified":false}))
}

fn bounds(v:&Value)->Option<[f64;4]>{
    let a=v.as_array().filter(|v|v.len()==4)?;
    let r=[a[0].as_f64()?,a[1].as_f64()?,a[2].as_f64()?,a[3].as_f64()?];
    (r.iter().all(|v|v.is_finite()&&(0. ..=1.).contains(v))&&r[0]<r[2]&&r[1]<r[3]).then_some(r)
}
/// Actual native scene result is refined only when the learned version
/// emitted the exact independently anchored roles and its own intended
/// placement already supports the measured reference separation.
pub(super) fn apply(mut native:Value,layout:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if layout["schema"]!="asterion.theme-acquired-reference-spatial-layout/1"||layout["canonicalTruth"]!=false{return Ok(native)}
    let obs=&native["artworkObservation"];
    if obs["schema"]!="asterion.theme-raster-observation/1"{return Ok(native)}
    let mut anchors=BTreeMap::<String,[f64;4]>::new();let mut duplicate=BTreeSet::new();
    for row in obs["regions"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        if row["scope"]=="image-plane"||row["swatch"].as_str().is_none_or(str::is_empty){continue}
        if let (Some(id),Some(bounds))=(row["id"].as_str(),bounds(&row["bounds"])){if anchors.insert(id.into(),bounds).is_some(){duplicate.insert(id.to_owned());}}
    }
    anchors.retain(|id,_|!duplicate.contains(id));
    let Some(existing)=obs["relations"].as_array()else{return Ok(native)};
    let mut added=Vec::new();
    for law in layout["relations"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let (Some(a),Some(z),Some(kind),Some(minimum))=(law["from"].as_str(),law["to"].as_str(),law["kind"].as_str(),law["minimum"].as_f64())else{continue};
        if a==z||!minimum.is_finite()||!(0. ..=1.).contains(&minimum)||law["heldExcludedFromFit"]!=true{continue}
        let axis=match kind{"left"=>0,"above"=>1,_=>continue};
        let (Some(first),Some(second))=(anchors.get(a),anchors.get(z))else{continue};
        let center=|r:&[f64;4]|(r[axis]+r[axis+2])*0.5;
        if center(second)-center(first)<minimum{continue}
        if existing.iter().chain(added.iter()).any(|e:&Value|e["kind"]==kind&&((e["from"]==a&&e["to"]==z)||(e["from"]==z&&e["to"]==a))){continue}
        let id=crate::operative::digest_metered("theme-acquired-source-spatial-relation/1",law,&mut|n|b.charge(n,c))?;
        let projected=json!({"id":id,"kind":kind,"from":a,"to":z,"minimum":minimum,
            "sourceEvidence":"conditionally-supported-independent-original-layout","strength":1});
        b.reserve(crate::native_program::value_bytes(&projected,b.max_bytes,0)?+256)?;
        added.push(projected);
    }
    if !added.is_empty(){native["artworkObservation"]["relations"].as_array_mut().unwrap().extend(added);}
    Ok(native)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn actual_scene_only_enacts_measured_layout_on_existing_disjoint_visible_roles()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        let native=json!({"artworkObservation":{"schema":"asterion.theme-raster-observation/1","regions":[
            {"id":"arch","scope":"visible-region","bounds":[0.1,0.1,0.3,0.4],"swatch":"#9b5f34"},
            {"id":"gate","scope":"visible-region","bounds":[0.6,0.2,0.8,0.5],"swatch":"#315f9b"}],"relations":[]},
            "physicalScene":{"unchanged":true}});
        let law=json!({"schema":"asterion.theme-acquired-reference-spatial-layout/1","canonicalTruth":false,
            "relations":[{"from":"arch","to":"gate","kind":"left","minimum":0.4,"heldExcludedFromFit":true}]});
        let actual=apply(native.clone(),&law,&mut budget,&cancel)?;
        assert_eq!(actual["artworkObservation"]["relations"][0]["minimum"],0.4);
        assert_eq!(actual["artworkObservation"]["regions"],native["artworkObservation"]["regions"]);
        assert_eq!(actual["physicalScene"],native["physicalScene"]);
        let mut unsupported=law.clone();unsupported["relations"][0]["minimum"]=json!(0.8);
        assert_eq!(apply(native.clone(),&unsupported,&mut budget,&cancel)?,native);
        assert_eq!(apply(actual.clone(),&law,&mut budget,&cancel)?,actual);
        Ok(())
    }
}
