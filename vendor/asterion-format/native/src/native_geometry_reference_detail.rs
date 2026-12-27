//! Fit-only source-supported extra geometric degrees of freedom, on exact
//! existing topology edges. This is not a replacement learned mesh, an
//! inferred independent depth map or a generated detail texture.
use super::*;
use silhouette::{Evidence,EdgeObservation};
struct Plan{component:usize,edge:[usize;2],views:Vec<EdgeObservation>}
pub(super) struct Detail{pub asset:Value,pub rows:Vec<Value>,pub inserted:Vec<(usize,usize)>,pub receipt:Value}
fn finite<const N:usize>(row:&Value)->Result<[f64;N]>{vector(row)}
fn midpoint(a:[f64;3],z:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;3]>>{
    let(p,error)=crate::native_geometry::midpoint_with_error(a,z,b,c)?;
    if error!=0.||p==a||p==z{return Ok(None);}
    let af=a.map(|x|f64::from(x as f32));let zf=z.map(|x|f64::from(x as f32));let pf=p.map(|x|f64::from(x as f32));
    let(q,error)=crate::native_geometry::midpoint_with_error(af,zf,b,c)?;
    Ok((error==0.&&q==pf&&pf!=af&&pf!=zf).then_some(p))
}
fn skin(part:&Value,i:usize,joints:usize)->Result<BTreeMap<usize,f64>>{
    let indices=rows(&part["joint_indices"][i])?;let weights=rows(&part["weights"][i])?;
    if indices.len()!=weights.len(){return Err("E_SHAPE: actual source detail skin row".into());}
    let mut map=BTreeMap::new();
    for (i,w) in indices.iter().zip(weights){let i=count(i)?;let w=scalar(w)?;
        if i>=joints||w<0.||map.insert(i,w).is_some(){return Err("E_TYPE: valid source detail skin support".into());}}
    if (map.values().sum::<f64>()-1.).abs()>1e-8{return Err("E_BINDING: actual source detail skin partition".into());}Ok(map)
}
fn allowed(part:&Value,req:&Value)->bool{
    // This route is the freshly decoded ordinary E03 component schema.
    // Never silently lose additional vertex-indexed original data.
    part.as_object().is_some_and(|m|m.keys().all(|k|matches!(k.as_str(),"id"|"vertices"|"triangles"|"uv"|"uvs"|"normals"|"tangents"|"joint_indices"|"weights"|"material"|"faceMaterials")))
        &&req["faceLabels"].as_array().is_some_and(|r|part["triangles"].as_array().is_some_and(|v|v.len()==r.len()))
}
fn split(part:&mut Value,req:&mut Value,e:[usize;2],incidence:&[usize],joints:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,usize)>>{
    if !allowed(part,req){return Ok(None);}
    let positions=rows(&part["vertices"])?;let n=positions.len();
    if e.iter().any(|&i|i>=n)||e[0]==e[1]{return Ok(None);}
    // Existing explicit protected articulations/attachment chains do
    // not authorize changing their incidence in this observational route.
    if rows(&req["protectedVertices"])?.iter().any(|v|v.as_u64().is_some_and(|i|e.contains(&(i as usize))))||
        rows(&req["featureEdges"])?.iter().any(|row|row["vertices"].as_array().is_some_and(|v|v.iter().any(|x|x.as_u64().is_some_and(|i|e.contains(&(i as usize)))))){
        return Ok(None);
    }
    let a=finite::<3>(&positions[e[0]])?;let z=finite::<3>(&positions[e[1]])?;
    let Some(p)=midpoint(a,z,b,c)?else{return Ok(None);};
    let mut replacements=Vec::new();
    let tris=rows(&part["triangles"])?;
    for &face in incidence{b.charge(32,c)?;let f=vector_face(&tris[face],n)?;
        for k in 0..3{let from=f[k];let to=f[(k+1)%3];let other=f[(k+2)%3];
            if e.contains(&from)&&e.contains(&to){let q=finite::<3>(&positions[other])?;
                // Independently prove winding of both native and portable
                // triangles after exact edge midpoint insertion.
                for portable in [false,true]{let cast=|v:[f64;3]|if portable{v.map(|v|f64::from(v as f32))}else{v};
                    let from=finite::<3>(&positions[from])?;let to=finite::<3>(&positions[to])?;
                    let (from,to,m,other)=(cast(from),cast(to),cast(p),cast(q));let mut checked=false;
                    for axis in 0..3{let project=|v:[f64;3]|[v[(axis+1)%3],v[(axis+2)%3]];
                        let old=crate::native_geometry::orientation_2d([from,to,other].map(project),b,c)?;
                        if old==std::cmp::Ordering::Equal{continue;}
                        if crate::native_geometry::orientation_2d([from,m,other].map(project),b,c)?!=old||
                            crate::native_geometry::orientation_2d([m,to,other].map(project),b,c)?!=old{return Ok(None);}
                        checked=true;break;
                    }if !checked{return Ok(None);}
                }
                replacements.push((face,[from,n,other],[n,to,other]));break;
            }
        }
    }
    if replacements.is_empty()||replacements.len()>2{return Ok(None);}
    let mut fields=Vec::<(&str,Value)>::new();
    for key in ["uv","uvs","normals"]{
        if let Some(v)=part.get(key).filter(|v|!v.is_null()){
            let rows=rows(v)?;if rows.is_empty(){continue;}if rows.len()!=n{return Ok(None);}
            if key=="normals"{
                let a=finite::<3>(&rows[e[0]])?;let z=finite::<3>(&rows[e[1]])?;
                let q=std::array::from_fn::<_,3,_>(|k|a[k]*0.5+z[k]*0.5);let len=q[0].hypot(q[1]).hypot(q[2]);
                if len<=0.||!len.is_finite(){return Ok(None);}
                fields.push((key,json!(q.map(|x|x/len))));
            }else{let a=finite::<2>(&rows[e[0]])?;let z=finite::<2>(&rows[e[1]])?;
                fields.push((key,json!([a[0]*0.5+z[0]*0.5,a[1]*0.5+z[1]*0.5])));}
        }
    }
    if let Some(tangents)=part.get("tangents").filter(|v|!v.is_null()){
        let tangents=rows(tangents)?;
        if !tangents.is_empty(){
            if tangents.len()!=n{return Ok(None);}
            let a=finite::<4>(&tangents[e[0]])?;let z=finite::<4>(&tangents[e[1]])?;
            // A mirrored UV boundary has two distinct tangent spaces.
            // Don't blend opposite authored handedness or invent a sign.
            if a[3]!=z[3]||a[3]!=1.&&a[3]!=-1.{return Ok(None);}
            let Some((_,normal))=fields.iter().find(|(key,_)|*key=="normals")else{return Ok(None);};
            let normal=finite::<3>(normal)?;
            let average=std::array::from_fn::<_,3,_>(|i|(a[i]+z[i])*0.5);
            let along=(0..3).map(|i|average[i]*normal[i]).sum::<f64>();
            let tangent=std::array::from_fn::<_,3,_>(|i|average[i]-along*normal[i]);
            let length=tangent[0].hypot(tangent[1]).hypot(tangent[2]);
            if !length.is_finite()||length<=0.{return Ok(None);}
            fields.push(("tangents",json!([tangent[0]/length,tangent[1]/length,tangent[2]/length,a[3]])));
        }
    }
    if rows(&part["weights"])?.len()>0{
        if rows(&part["weights"])?.len()!=n||rows(&part["joint_indices"])?.len()!=n{return Ok(None);}
        let mut map=BTreeMap::<usize,f64>::new();
        for (i,w) in skin(part,e[0],joints)?.into_iter().chain(skin(part,e[1],joints)?){if w>0.{*map.entry(i).or_default()+=w*0.5;}}
        fields.push(("joint_indices",json!(map.keys().copied().collect::<Vec<_>>())));
        fields.push(("weights",json!(map.values().copied().collect::<Vec<_>>())));
    }
    let materials=part.get("faceMaterials").filter(|v|!v.is_null()).map(rows).transpose()?;
    if materials.is_some_and(|r|r.len()!=tris.len()){return Ok(None);}
    let labels=rows(&req["faceLabels"])?;
    let extra=replacements.iter().map(|(face,a,z)|(*face,*a,*z,labels[*face].clone(),materials.map(|r|r[*face].clone()))).collect::<Vec<_>>();
    part["vertices"].as_array_mut().unwrap().push(json!(p));
    for(key,row)in fields{part[key].as_array_mut().unwrap().push(row);}
    for(face,a,z,label,material)in extra{
        let faces=part["triangles"].as_array_mut().unwrap();faces[face]=json!(a);faces.push(json!(z));
        req["faceLabels"].as_array_mut().unwrap().push(label);
        if let Some(material)=material{part["faceMaterials"].as_array_mut().unwrap().push(material);}
    }
    Ok(Some((n,replacements.len())))
}
pub(super) fn refine(asset:&Value,evidence:&[Evidence],b:&mut Budget,c:&AtomicBool)->Result<Option<Detail>>{
    if !asset["solidReconstruction"].is_null()||asset["surfaceConstruction"]["radialInterfaces"].as_array().is_some_and(|v|!v.is_empty()){return Ok(None);}
    let mut groups=BTreeMap::<(usize,[usize;2]),Vec<EdgeObservation>>::new();
    for e in evidence{for row in &e.edges{b.charge(16,c)?;b.reserve(128)?;
        groups.entry((row.component,row.edge)).or_default().push(EdgeObservation{component:row.component,edge:row.edge,view:row.view,image:row.image,normal:row.normal,curvature:row.curvature,observation:row.observation});
    }}
    let mut candidates=groups.into_iter().filter_map(|((component,edge),views)|{
        (views.iter().map(|v|v.view).collect::<BTreeSet<_>>().len()>=2).then_some(Plan{component,edge,views})
    }).collect::<Vec<_>>();
    if candidates.is_empty(){return Ok(None);}
    candidates.sort_by(|a,z|z.views.iter().map(|v|v.curvature.abs()).fold(f64::INFINITY,f64::min).total_cmp(&a.views.iter().map(|v|v.curvature.abs()).fold(f64::INFINITY,f64::min))
        .then_with(||(a.component,a.edge).cmp(&(z.component,z.edge))));
    let size=crate::native_program::value_bytes(asset,b.max_bytes,0)?;
    if size>b.max_bytes.saturating_sub(b.live_bytes)/3{return Ok(None);}
    b.reserve(size)?;
    let mut proposed=asset.clone();let mut inserted=Vec::new();let mut fit_rows=Vec::new();let mut receipt=Vec::new();
    let joints=asset["joints"].as_array().map_or(0,Vec::len);
    let mut topology=BTreeMap::<(usize,[usize;2]),Vec<usize>>::new();
    let mut global=BTreeMap::<[PositionKey;2],BTreeSet<usize>>::new();
    for(component,part)in rows(&asset["components"])?.iter().enumerate(){
        let vertices=rows(&part["vertices"])?;
        let coords=vertices.iter().map(|v|vector::<3>(v).map(position_key)).collect::<Result<Vec<_>>>()?;
        for(face,row)in rows(&part["triangles"])?.iter().enumerate(){b.charge(96,c)?;let f=vector_face(row,vertices.len())?;
            for k in 0..3{let mut edge=[f[k],f[(k+1)%3]];edge.sort_unstable();let mut geometry=edge.map(|i|coords[i]);geometry.sort_unstable();
                b.reserve(128)?;topology.entry((component,edge)).or_default().push(face);global.entry(geometry).or_default().insert(component);
            }
        }
    }
    let mut touched=BTreeSet::new();
    // Each original edge remains identically located; do not refine
    // newly created edges on this source pass or claim observed topology.
    for plan in candidates{
        let component=plan.component;let id=proposed["components"][component]["id"].as_str().ok_or("E_TYPE: actual source detail component")?.to_owned();
        let Some(req)=rows(&proposed["surfaceConstruction"]["components"])?.iter().position(|r|r["component"]==id)else{continue;};
        let n=rows(&proposed["components"][component]["vertices"])?.len();
        let Some(incidence)=topology.get(&(component,plan.edge))else{continue;};
        if incidence.iter().any(|&face|touched.contains(&(component,face))){continue;}
        let work=(incidence.len()as u64).saturating_mul(4096).saturating_add(8192);
        let part=&proposed["components"][component];
        let attribute=plan.edge.iter().try_fold(8192u64,|sum,&i|->Result<u64>{
            let mut bytes=sum;for field in ["uv","uvs","normals","tangents","joint_indices","weights"]{if let Some(row)=part[field].as_array().and_then(|v|v.get(i)){
                bytes=bytes.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or("E_LIMIT: actual fine geometry interpolation fields")?;
            }}
            Ok(bytes)
        })?;
        let allocation=attribute.checked_add((plan.views.len()as u64).checked_mul(1024).ok_or("E_LIMIT: actual source fine geometry rows")?).ok_or("E_LIMIT: actual detail allocation")?;
        if work>b.max_work.saturating_sub(b.work)||allocation>b.max_bytes.saturating_sub(b.live_bytes){break;}
        let positions=rows(&asset["components"][component]["vertices"])?;
        let mut key=[position_key(vector::<3>(&positions[plan.edge[0]])?),position_key(vector::<3>(&positions[plan.edge[1]])?)];key.sort_unstable();
        if global.get(&key).is_some_and(|parts|parts.len()>1){continue;}
        b.reserve(allocation)?;
        let mut part=proposed["components"][component].take();let mut requirement=proposed["surfaceConstruction"]["components"][req].take();
        let change=split(&mut part,&mut requirement,plan.edge,incidence,joints,b,c);
        proposed["components"][component]=part;proposed["surfaceConstruction"]["components"][req]=requirement;
        let Some((vertex,children))=change?else{b.release(allocation);continue;};
        debug_assert_eq!(vertex,n);for &face in incidence{touched.insert((component,face));}
        for view in &plan.views{fit_rows.push(json!({"component":id,"vertex":vertex,"view":view.view,"partition":"fit",
            "image":view.image,"sigma":[1.,1.],"normal":view.normal,"sourceObservation":view.observation}));}
        inserted.push((component,vertex));receipt.push(json!({"component":id,"originalEdge":plan.edge,"insertedVertex":vertex,"additionalTriangles":children,
            "fitViews":plan.views.iter().map(|v|v.view).collect::<Vec<_>>(),"curvaturePixels":plan.views.iter().map(|v|v.curvature).collect::<Vec<_>>() }));
    }
    Ok((!inserted.is_empty()).then_some(Detail{asset:proposed,rows:fit_rows,inserted,receipt:json!({"schema":"asterion.e03-source-supported-editable-detail/1",
        "subdivisions":receipt,"originalVertexOrdinalsRetained":true,"bindSurfaceUnchangedBeforeFit":true,"actualSourceSkinUvAndFaceFieldsTransferred":true,
        "heldoutExcludedFromTopologySelection":true,"independentDepthEstablished":false})}))
}
pub(super) fn protect(asset:&mut Value,detail:&Detail)->Result<usize>{
    let mut moved=0usize;
    for &(component,vertex)in &detail.inserted{
        if asset["components"][component]["vertices"][vertex]==detail.asset["components"][component]["vertices"][vertex]{continue;}
        moved+=1;
        let id=asset["components"][component]["id"].clone();
        let req=asset["surfaceConstruction"]["components"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["component"]==id)).ok_or("E_SCOPE: actual accepted detail protection")?;
        let row=req["protectedVertices"].as_array_mut().ok_or("E_TYPE: actual accepted detail vertex roster")?;
        if !row.iter().any(|v|v==&json!(vertex)){row.push(json!(vertex));}
    }Ok(moved)
}
