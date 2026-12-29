//! E09 source-relative layout competence. Actual typed text hypotheses and
//! separately grouped original image apertures establish conditional measured
//! separation, containment and area-order laws, not a shared character identity, depth, or scene truth.
//! Enact only against the learned version's exact existing role relation and
//! solved visible artwork anchors. Never rewrite frozen molecular guidance.
use super::*;
pub(super) type Key=(String,String,String);

fn roles(row:&Value)->Option<Key>{
    let p=row.get("predicate").or_else(||row.get("relationship")).or_else(||row.get("relation"))?.as_str()?;
    let (a,z)=if let Some(roles)=row["roles"].as_array().filter(|a|a.len()==2){(roles[0].as_str()?,roles[1].as_str()?)}else{
        (row.get("subject").or_else(||row.get("from"))?.as_str()?,row.get("object").or_else(||row.get("to"))?.as_str()?)};
    if a==z||a.is_empty()||z.is_empty(){return None}
    let(a,z,axis)=match p{"left-of"=>(a,z,"left"),"right-of"=>(z,a,"left"),"above"=>(a,z,"above"),"below"=>(z,a,"above"),
        "inside"=>(a,z,"inside-bounds"),"contains"=>(z,a,"inside-bounds"),
        "larger-than"|"larger-in-frame-than"=>(a,z,"larger"),"smaller-than"|"smaller-in-frame-than"=>(z,a,"larger"),_=>return None};
    Some((a.into(),z.into(),axis.into()))
}
fn measured(root:&str,image:&Value,rows:&BTreeMap<&str,&Value>,inverse:bool,kind:&str)->Option<Value>{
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
    if extent!=other||left["region"]==right["region"]{return None}
    let mut witness=json!({"sourceRoot":root,"first":left,"second":right,"sourceExtent":extent});
    let value=match kind{
        "left"|"above"=>{
            let axis=usize::from(kind=="above");
            if a[axis+2]>z[axis]{return None}
            let gap=((z[axis]as f64+z[axis+2]as f64)-(a[axis]as f64+a[axis+2]as f64))*0.5/extent[axis]as f64;
            if !gap.is_finite()||gap<=0.||gap>1.{return None}
            witness["normalizedCenterSeparation"]=json!(gap);gap
        },
        "inside-bounds"=>{
            if !super::contains(z,a){return None}
            witness["strictProjectedContainment"]=json!(true);0.
        },
        "larger"=>{
            let area=|r:[u64;4]|(r[2]-r[0])as u128*(r[3]-r[1])as u128;
            if area(a)<=area(z){return None}
            let ratio=area(a)as f64/area(z)as f64;
            if !ratio.is_finite()||ratio<=1.{return None}
            witness["projectedApertureAreaRatio"]=json!(ratio);ratio
        },
        _=>return None,
    };
    witness["measuredValue"]=json!(value);
    Some(witness)
}
/// Group declared source/work lineage and identical retained image
/// projections transitively. Neither two URI names nor two hashes of a
/// reencoded but numerically identical projection form a held reference.
/// Work identity is not inferred when provenance does not establish it.
fn groups(root:&str,row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<BTreeSet<String>>>{
    let Some(values)=row["groups"].as_array().filter(|v|!v.is_empty())else{return Ok(None)};
    let mut result=BTreeSet::new();
    for v in values{
        b.charge(1,c)?;let Some(group)=v.as_str().filter(|s|!s.is_empty())else{return Ok(None)};
        b.reserve(group.len()as u64+64)?;result.insert(group.to_owned());
    }
    if !result.contains(root){return Ok(None)}
    for name in ["source_group","work_group","sourceWork"]{
        if let Some(group)=row["provenance"][name].as_str().filter(|s|!s.is_empty()){
            b.reserve(group.len()as u64+64)?;result.insert(group.to_owned());
        }
    }
    for observation in row["native"]["observations"].as_array().into_iter().flatten(){
        if observation.get("sha256").is_some_and(|sha|sha!=root){continue}
        for name in ["rgba","detailRgba"]{
            let Some(projection)=observation[name].as_str().filter(|s|!s.is_empty())else{continue};
            b.charge(projection.len()as u64/8+1,c)?;
            let mut hash=Sha256::new();hash.update(b"creator-theme-observed-projection/1");hash.update(name.as_bytes());hash.update(projection.as_bytes());
            let digest=format!("{:x}",hash.finalize());
            b.reserve(digest.len()as u64+96)?;result.insert(format!("acquired-image-projection:{digest}"));
        }
    }
    Ok(Some(result))
}
/// Select one representative from every declared connected acquisition
/// group before looking at geometric measurements or compatibility.
fn partition<'a>(rows:&BTreeMap<&'a str,&BTreeSet<String>>,b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<&'a str>,&'a str)>>{
    let roots=rows.keys().copied().collect::<Vec<_>>();
    let mut parent=(0..roots.len()).collect::<Vec<_>>();
    b.reserve((roots.len()as u64).checked_mul(64).ok_or("E_LIMIT: Theme grouped references")?)?;
    fn find(parents:&mut[usize],mut i:usize)->usize{
        while parents[i]!=i{parents[i]=parents[parents[i]];i=parents[i];}i
    }
    let mut seen=BTreeMap::<&str,usize>::new();
    for (i,&root) in roots.iter().enumerate(){for group in rows[root]{
        b.charge(1,c)?;
        if let Some(&j)=seen.get(group.as_str()){
            let a=find(&mut parent,i);let z=find(&mut parent,j);parent[a]=z;
        }else{seen.insert(group,i);}
    }}
    let mut partitions=BTreeMap::<usize,Vec<&str>>::new();
    for(i,&root)in roots.iter().enumerate(){b.charge(1,c)?;partitions.entry(find(&mut parent,i)).or_default().push(root);}
    let Some(&held)=roots.last()else{return Ok(None)};
    let held_group=find(&mut parent,roots.len()-1);
    let fit=partitions.into_iter().filter(|(i,_)|*i!=held_group).filter_map(|(_,members)|members.first().copied()).collect::<Vec<_>>();
    Ok((!fit.is_empty()).then_some((fit,held)))
}
pub(super) fn source_laws(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<Key,Value>>{
    let Some(evidence)=context["task"]["evidence"].as_array()else{return Ok(BTreeMap::new())};
    let mut rows=BTreeMap::new();let mut duplicates=BTreeSet::new();
    for row in evidence{b.charge(1,c)?;if let Some(root)=row["root"].as_str(){if rows.insert(root,row).is_some(){duplicates.insert(root);}}}
    rows.retain(|root,_|!duplicates.contains(root));
    let graph=multimodal_graph(evidence,true,None,b,c)?;
    let mut source_groups=BTreeMap::new();
    for (&root,row) in &rows{
        b.charge(1,c)?;
        if let Some(cohorts)=groups(root,row,b,c)?{source_groups.insert(root,cohorts);}
    }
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
        let inverse=matches!(predicate,"right-of"|"below"|"contains"|"smaller-than"|"smaller-in-frame-than");
        let mut by_root=BTreeMap::new();let mut comparisons=BTreeMap::new();let mut opposition=false;
        for image in relation["imageComparisons"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            if image["comparison"]=="opposite-projection"{opposition=true;continue}
            let Some(image_root)=image["imageSourceRoot"].as_str().filter(|s|*s!=root)else{continue};
            let Some(cohorts)=source_groups.get(image_root)else{continue};
            by_root.insert(image_root,cohorts);comparisons.insert(image_root,image);
        }
        if opposition{conflicts.insert(key);continue}
        let Some((fit_roots,held_root))=partition(&by_root,b,c)?else{continue};
        let Some(held)=measured(held_root,comparisons[held_root],&rows,inverse,&key.2)else{continue};
        let mut fit=Vec::new();
        for r in fit_roots{
            if let Some(mut witness)=measured(r,comparisons[r],&rows,inverse,&key.2){
                witness["sourceGroups"]=json!(by_root[r]);fit.push(witness);
            }
        }
        if fit.is_empty(){continue}
        let minimum=fit.iter().filter_map(|r|r["measuredValue"].as_f64()).fold(f64::INFINITY,f64::min);
        if !minimum.is_finite()||held["measuredValue"].as_f64().is_none_or(|v|v<minimum){continue}
        let mut held=held;held["sourceGroups"]=json!(by_root[held_root]);
        let mut law=json!({"from":key.0,"to":key.1,"kind":key.2,"minimum":minimum,
            "textSourceRoot":root,"exactTextRoleSpans":{"subject":aspan,"predicate":pspan,"object":zspan},
            "fitOriginalWitnesses":fit,"heldOriginalWitness":held,"heldExcludedFromFit":true,
            "sourceGroupingPolicy":"declared-lineage-and-identical-projection-components-v1",
            "conditionalAcquiredRoles":true,"sameIdentityEstablished":false,"physicalDepthEstablished":false,
            "physicalAreaEstablished":false});
        if key.2=="larger"{law["areaMetric"]=json!("projected-aperture-area");}
        // A one-sided bound remains valid with one fit original. The
        // stronger finite interval requires two independently acquired fit
        // groups, measured variation and held evidence inside both bounds.
        if context["task"]["objective"]["goals"]["themeSpatialIntervalPolicy"]=="asterion.theme-source-spatial-interval/1"&&
            matches!(key.2.as_str(),"left"|"above"|"larger")&&law["fitOriginalWitnesses"].as_array().is_some_and(|r|r.len()>=2){
            let maximum=law["fitOriginalWitnesses"].as_array().unwrap().iter().filter_map(|row|row["measuredValue"].as_f64()).fold(f64::NEG_INFINITY,f64::max);
            if maximum.is_finite()&&maximum>minimum&&law["heldOriginalWitness"]["measuredValue"].as_f64().is_some_and(|v|v<=maximum){
                law["supportedInterval"]=json!([minimum,maximum]);
            }
        }
        if let Some(prior)=results.get(&key){
            // Same semantic directional relation from another text may
            // support different source scope; don't union numerical laws.
            if prior["minimum"]!=law["minimum"]||prior["supportedInterval"]!=law["supportedInterval"]{conflicts.insert(key);}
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
        if a==z||!minimum.is_finite()||law["heldExcludedFromFit"]!=true{continue}
        let (Some(first),Some(second))=(anchors.get(a),anchors.get(z))else{continue};
        let compatible=match kind{
            "left"|"above" if (0. ..=1.).contains(&minimum)=>{
                let axis=usize::from(kind=="above");
                let center=|r:&[f64;4]|(r[axis]+r[axis+2])*0.5;
                center(second)-center(first)>=minimum
            },
            "inside-bounds" if minimum==0.=>{
                first!=second&&first[0]>=second[0]&&first[1]>=second[1]&&first[2]<=second[2]&&first[3]<=second[3]
            },
            "larger" if minimum>1.=>{
                let area=|r:&[f64;4]|(r[2]-r[0])*(r[3]-r[1]);
                area(first)>=minimum*area(second)
            },
            _=>false,
        };
        if !compatible{continue}
        // Recompute the finite source range from its signed witnesses.
        // Transfer only relative aperture geometry; never an absolute
        // source pose, coordinates, or a specific fit composition.
        let interval=law["supportedInterval"].as_array().filter(|v|v.len()==2).and_then(|r|{
            let lo=r[0].as_f64()?;let hi=r[1].as_f64()?;
            if !matches!(kind,"left"|"above"|"larger")||lo!=minimum||!hi.is_finite()||hi<=lo{return None}
            let fit=law["fitOriginalWitnesses"].as_array().filter(|v|v.len()>=2)?;
            let held=&law["heldOriginalWitness"];let hv=held["measuredValue"].as_f64()?;
            let held_root=held["sourceRoot"].as_str()?;let mut groups=BTreeSet::new();let mut roots=BTreeSet::new();
            for w in fit.iter().chain(std::iter::once(held)){let root=w["sourceRoot"].as_str()?;
                if !roots.insert(root){return None}let gs=w["sourceGroups"].as_array()?;if !gs.iter().any(|g|g==root){return None}
                for g in gs{if !groups.insert(g.as_str()?){return None}}
                if !(lo..=hi).contains(&w["measuredValue"].as_f64()?){return None}
            }
            if !roots.contains(held_root)||!(lo..=hi).contains(&hv)||
                fit.iter().filter_map(|r|r["measuredValue"].as_f64()).fold(f64::INFINITY,f64::min)!=lo||
                fit.iter().filter_map(|r|r["measuredValue"].as_f64()).fold(f64::NEG_INFINITY,f64::max)!=hi{return None}
            let measured=if kind=="larger"{let area=|r:&[f64;4]|(r[2]-r[0])*(r[3]-r[1]);area(first)/area(second)}
                else{let k=usize::from(kind=="above");(second[k]+second[k+2]-first[k]-first[k+2])*0.5};
            (lo..=hi).contains(&measured).then_some([lo,hi])
        });
        // An independently acquired size law is measured from exact
        // projected region rectangles, not from occupied pixel counts.
        // Preserve the owner's authored "larger" operation and use a
        // separate live Scene projection for source-derived extent.
        let projected_kind=if kind=="larger"{"larger-aperture"}else{kind};
        if existing.iter().chain(added.iter()).any(|e:&Value|
            (e["kind"]==kind||e["kind"]==projected_kind)&&((e["from"]==z&&e["to"]==a)||
                (e["from"]==a&&e["to"]==z&&(interval.is_none()||e["sourceSpatialInterval"].is_array())))){continue}
        let id=crate::operative::digest_metered("theme-acquired-source-spatial-relation/1",law,&mut|n|b.charge(n,c))?;
        let mut projected=json!({"id":id,"kind":projected_kind,"from":a,"to":z,"minimum":minimum,
            "sourceEvidence":"conditionally-supported-independent-original-layout","strength":1});
        if projected_kind=="larger-aperture"{projected["areaMetric"]=json!("projected-aperture-area");}
        if let Some(range)=interval{projected["sourceSpatialInterval"]=json!(range);projected["sourceSpatialMetric"]=json!(if kind=="larger"{"projected-aperture-area-ratio"}else{"projected-aperture-center-separation"}); }
        b.reserve(crate::native_program::value_bytes(&projected,b.max_bytes,0)?+256)?;
        added.push(projected);
    }
    if !added.is_empty(){native["artworkObservation"]["relations"].as_array_mut().unwrap().extend(added);}
    Ok(native)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn exact_text(subject:&str,predicate:&str,object:&str)->Value{
        let text=format!("{subject} {predicate} {object}");
        let root=format!("{:x}",Sha256::digest(text.as_bytes()));
        let span=|path:&str,literal:&str|{let a=text.find(literal).unwrap();json!({"path":path,"startByte":a,"endByte":a+literal.len()})};
        json!({"root":root,"sha256":root,"bytes":text.len(),"groups":[root],"native":{"observations":[{"selection":{"text":text}}],
            "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text","independentlyAccepted":false,
                "windows":[{"complete":true,"scope":{"startByte":0,"endByte":text.len()},"alternatives":[
                    {"value":{"subject":subject,"predicate":predicate,"object":object},
                     "literalSupport":[span("/subject",subject),span("/predicate",predicate),span("/object",object)],
                     "searchComplete":true,"independentlyAccepted":false}]}]}}})
    }
    fn exact_image(root:&str,cohort:&str,projection:&str,inner:[u64;4],outer:[u64;4])->Value{
        let region=|id:&str,rect:[u64;4],label:&str|json!({"complete":true,"scope":{"regionId":id,"encodedRasterRect":rect,"sourceWidth":100,"sourceHeight":100},
            "alternatives":[{"value":{"entity":label},"searchComplete":true,"independentlyAccepted":false}]});
        json!({"root":root,"sha256":root,"bytes":100,"groups":[root,cohort],
            "provenance":{"receipt":{"revision":"exact-producer"},"sourceWork":cohort},
            "native":{"observations":[{"sha256":root,"width":100,"height":100,"rgba":projection}],
                "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"image",
                    "producerRevision":"exact-producer","independentlyAccepted":false,
                    "windows":[region("inner",inner,"vessel"),region("outer",outer,"arch")]}}})
    }
    #[test]fn source_layout_retains_exact_containment_and_area_order_only_across_disjoint_groups()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let text=exact_text("vessel","inside","arch");
        let dominance=exact_text("arch","larger-in-frame-than","vessel");
        let fit=exact_image("a","first-work","first",[20,20,40,40],[5,5,85,85]);
        let held=exact_image("z","second-work","second",[30,30,45,45],[8,8,90,90]);
        let context=json!({"task":{"evidence":[text,dominance,fit,held]}});
        let laws=source_laws(&context,&mut b,&cancel)?;
        let containment=("vessel".into(),"arch".into(),"inside-bounds".into());
        let larger=("arch".into(),"vessel".into(),"larger".into());
        assert_eq!(laws[&containment]["minimum"],0.);
        assert_eq!(laws[&larger]["minimum"],16.);
        assert_eq!(laws[&larger]["fitOriginalWitnesses"][0]["sourceRoot"],"a");
        assert_eq!(laws[&larger]["heldOriginalWitness"]["sourceRoot"],"z");
        assert_eq!(laws[&larger]["physicalAreaEstablished"],false);
        let mut duplicate=context.clone();
        duplicate["task"]["evidence"][3]["groups"][1]=json!("first-work");
        duplicate["task"]["evidence"][3]["provenance"]["sourceWork"]=json!("first-work");
        assert!(source_laws(&duplicate,&mut Budget::new(64<<20,10_000_000),&cancel)?.is_empty());
        let mut projection_alias=context.clone();projection_alias["task"]["evidence"][3]["native"]["observations"][0]["rgba"]=json!("first");
        assert!(source_laws(&projection_alias,&mut Budget::new(64<<20,10_000_000),&cancel)?.is_empty());
        let mut weaker=context.clone();weaker["task"]["evidence"][3]=exact_image("z","second-work","second",[15,15,70,70],[8,8,90,90]);
        let measured=source_laws(&weaker,&mut Budget::new(64<<20,10_000_000),&cancel)?;
        assert!(measured.contains_key(&containment));assert!(!measured.contains_key(&larger));
        Ok(())
    }
    #[test]fn containment_and_scale_enter_live_scene_without_replacing_authored_regions()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let native=json!({"artworkObservation":{"schema":"asterion.theme-raster-observation/1","regions":[
            {"id":"vessel","scope":"visible-region","bounds":[0.3,0.3,0.5,0.5],"swatch":"#200040"},
            {"id":"arch","scope":"visible-region","bounds":[0.1,0.1,0.9,0.9],"swatch":"#9999aa"}],"relations":[]}});
        let law=json!({"schema":"asterion.theme-acquired-reference-spatial-layout/1","canonicalTruth":false,"relations":[
            {"from":"vessel","to":"arch","kind":"inside-bounds","minimum":0.,"heldExcludedFromFit":true},
            {"from":"arch","to":"vessel","kind":"larger","minimum":12.,"heldExcludedFromFit":true}]});
        let actual=apply(native.clone(),&law,&mut b,&cancel)?;
        assert_eq!(actual["artworkObservation"]["regions"],native["artworkObservation"]["regions"]);
        assert_eq!(actual["artworkObservation"]["relations"].as_array().unwrap().len(),2);
        let size=actual["artworkObservation"]["relations"].as_array().unwrap().iter().find(|r|r["kind"]=="larger-aperture").unwrap();
        assert_eq!(size["areaMetric"],"projected-aperture-area");
        let mut conflicting=native.clone();
        conflicting["artworkObservation"]["relations"]=json!([{"id":"owner","kind":"larger","from":"arch","to":"vessel","minimum":1.}]);
        let result=apply(conflicting,&law,&mut b,&cancel)?;
        assert_eq!(result["artworkObservation"]["relations"][0]["id"],"owner");
        assert_eq!(result["artworkObservation"]["relations"].as_array().unwrap().len(),2);
        Ok(())
    }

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
