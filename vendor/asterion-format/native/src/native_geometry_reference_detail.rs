//! Fit-only source-supported extra geometric degrees of freedom, on exact
//! existing topology edges. This is not a replacement learned mesh, an
//! inferred independent depth map or a generated detail texture.
use super::*;
use silhouette::{Evidence,EdgeObservation};
type EdgeId=(usize,[usize;2]);
struct Incidence{faces:Vec<usize>,forward:bool}
struct CopyPlan<'a>{component:usize,edge:[usize;2],requirement:usize,id:String,faces:&'a[usize]}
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
fn compatible_skin(a:&Value,edge_a:[usize;2],z:&Value,edge_z:[usize;2],joints:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let aw=rows(&a["weights"])?;let zw=rows(&z["weights"])?;
    if aw.is_empty()||zw.is_empty(){return Ok(aw.is_empty()&&zw.is_empty())}
    for i in edge_a{
        let position=position_key(vector::<3>(&a["vertices"][i])?);
        let mut matched=None;for k in edge_z{if position_key(vector::<3>(&z["vertices"][k])?)==position{matched=Some(k);break;}}
        let Some(k)=matched else{return Ok(false)};
        // Equal bind positions alone do not prove an articulated seam.
        // The source's complete endpoint influence distributions must agree
        // so the synchronized midpoint retains the same physical skin law.
        let n=rows(&a["weights"][i])?.len().checked_add(rows(&z["weights"][k])?.len()).ok_or("E_LIMIT: source seam influence roster")?;
        b.reserve((n as u64).checked_mul(128).ok_or("E_LIMIT: source seam influence comparison")?)?;b.charge((n as u64).checked_mul(64).ok_or("E_LIMIT: source seam influence work")?,c)?;
        let mut left=skin(a,i,joints)?;let mut right=skin(z,k,joints)?;
        left.retain(|_,w|*w>0.);right.retain(|_,w|*w>0.);
        if left!=right{return Ok(false)}
    }Ok(true)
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
    refine_edges(asset,evidence.iter().flat_map(|e|e.edges.iter()),b,c)
}
fn refine_edges<'a>(asset:&Value,edges:impl Iterator<Item=&'a EdgeObservation>,b:&mut Budget,c:&AtomicBool)->Result<Option<Detail>>{
    if !asset["solidReconstruction"].is_null()||asset["surfaceConstruction"]["radialInterfaces"].as_array().is_some_and(|v|!v.is_empty()){return Ok(None);}
    let mut groups=BTreeMap::<EdgeId,Vec<EdgeObservation>>::new();
    for row in edges{b.charge(16,c)?;b.reserve(128)?;
        groups.entry((row.component,row.edge)).or_default().push(EdgeObservation{component:row.component,edge:row.edge,view:row.view,image:row.image,normal:row.normal,curvature:row.curvature,observation:row.observation});
    }
    let mut candidates=groups.iter().filter_map(|(&key,views)|{
        (views.iter().map(|v|v.view).collect::<BTreeSet<_>>().len()>=2).then_some((key,views))
    }).collect::<Vec<_>>();
    if candidates.is_empty(){return Ok(None);}
    candidates.sort_by(|(ak,a),(zk,z)|z.iter().map(|v|v.curvature.abs()).fold(f64::INFINITY,f64::min).total_cmp(&a.iter().map(|v|v.curvature.abs()).fold(f64::INFINITY,f64::min)).then_with(||ak.cmp(zk)));
    let size=crate::native_program::value_bytes(asset,b.max_bytes,0)?;
    if size>b.max_bytes.saturating_sub(b.live_bytes)/3{return Ok(None);}
    b.reserve(size)?;
    let mut proposed=asset.clone();let mut inserted=Vec::new();let mut fit_rows=Vec::new();let mut receipt=Vec::new();let mut seam_pairs=0usize;
    let joints=asset["joints"].as_array().map_or(0,Vec::len);
    let mut topology=BTreeMap::<EdgeId,Incidence>::new();
    let mut global=BTreeMap::<[PositionKey;2],Vec<EdgeId>>::new();
    for(component,part)in rows(&asset["components"])?.iter().enumerate(){
        let vertices=rows(&part["vertices"])?;
        let coords=vertices.iter().map(|v|vector::<3>(v).map(position_key)).collect::<Result<Vec<_>>>()?;
        for(face,row)in rows(&part["triangles"])?.iter().enumerate(){b.charge(96,c)?;let f=vector_face(row,vertices.len())?;
            for k in 0..3{let directed=[f[k],f[(k+1)%3]];let mut edge=directed;edge.sort_unstable();let direction=directed.map(|i|coords[i]);let mut geometry=direction;geometry.sort_unstable();
                b.reserve(128)?;let entry=topology.entry((component,edge)).or_insert_with(||{
                    global.entry(geometry).or_default().push((component,edge));Incidence{faces:Vec::new(),forward:direction==geometry}
                });entry.faces.push(face);
            }
        }
    }
    let mut touched=BTreeSet::new();
    // Each original edge remains identically located. A shared physical
    // chart edge may be split only when both sides are uniquely reciprocal
    // boundary edges. Splitting just one chart would let its midpoint drift
    // away from the straight opposite edge during subsequent fitting.
    'candidate:for ((component,edge),_) in candidates{
        let positions=rows(&asset["components"][component]["vertices"])?;
        let mut key=[position_key(vector::<3>(&positions[edge[0]])?),position_key(vector::<3>(&positions[edge[1]])?)];key.sort_unstable();
        let Some(copies)=global.get(&key)else{continue;};
        if key[0]==key[1]||copies.len()>2||!copies.contains(&(component,edge)){continue;}
        if let [a,z]=copies.as_slice(){let left=&topology[a];let right=&topology[z];
            if left.faces.len()!=1||right.faces.len()!=1||left.forward==right.forward{continue;}
            let compatible=b.with_live_scope(|b|compatible_skin(&proposed["components"][a.0],a.1,&proposed["components"][z.0],z.1,joints,b,c));
            match compatible{Ok(true)=>{},Ok(false)=>continue,Err(e)if ["E_SHAPE","E_TYPE","E_BINDING","E_LIMIT","E_RESOURCE","E_BUDGET"].iter().any(|code|e.to_string().contains(code))=>continue,Err(e)=>return Err(e)}
        }
        let mut plans=Vec::new();let mut faces=BTreeSet::new();let mut work=0u64;let mut allocation=0u64;
        for &(component,edge) in copies{
            let id=proposed["components"][component]["id"].as_str().ok_or("E_TYPE: actual source detail component")?.to_owned();
            let Some(requirement)=rows(&proposed["surfaceConstruction"]["components"])?.iter().position(|r|r["component"]==id)else{continue 'candidate;};
            let incidence=&topology[&(component,edge)].faces;
            for &face in incidence{if touched.contains(&(component,face))||!faces.insert((component,face)){continue 'candidate;}}
            work=work.saturating_add((incidence.len()as u64).saturating_mul(4096).saturating_add(8192));let part=&proposed["components"][component];
            let attribute=edge.iter().try_fold(8192u64,|sum,&i|->Result<u64>{let mut bytes=sum;
                for field in ["uv","uvs","normals","tangents","joint_indices","weights"]{if let Some(row)=part[field].as_array().and_then(|v|v.get(i)){
                    bytes=bytes.checked_add(crate::native_program::value_bytes(row,b.max_bytes,0)?).ok_or("E_LIMIT: actual fine geometry interpolation fields")?;
                }}Ok(bytes)})?;
            let views=groups.get(&(component,edge)).map_or(0,Vec::len);
            allocation=allocation.checked_add(attribute).and_then(|n|n.checked_add((views as u64).checked_mul(1024)?)).ok_or("E_LIMIT: actual shared detail allocation")?;
            plans.push(CopyPlan{component,edge,requirement,id,faces:incidence});
        }
        if plans.is_empty(){continue}
        if work>b.max_work.saturating_sub(b.work)||allocation>b.max_bytes.saturating_sub(b.live_bytes){break;}
        b.reserve(allocation)?;
        let changes=if plans.len()==1{
            let plan=&plans[0];let mut part=proposed["components"][plan.component].take();let mut requirement=proposed["surfaceConstruction"]["components"][plan.requirement].take();
            let change=split(&mut part,&mut requirement,plan.edge,plan.faces,joints,b,c);
            proposed["components"][plan.component]=part;proposed["surfaceConstruction"]["components"][plan.requirement]=requirement;
            change?.map(|value|vec![value])
        }else{
            // Atomic two-chart transaction. Neither old component is
            // touched until both exact midpoint and field interpolants are
            // verified, including independently protected seam endpoints.
            let pending=b.with_live_scope(|b|->Result<Option<(BTreeMap<usize,(usize,Value,Value)>,Vec<(usize,usize)>)>>{
                let mut pending=BTreeMap::<usize,(usize,Value,Value)>::new();let mut changes=Vec::new();let mut shared=None::<Value>;
                for plan in &plans{
                    if !pending.contains_key(&plan.component){
                        let part=&proposed["components"][plan.component];let requirement=&proposed["surfaceConstruction"]["components"][plan.requirement];
                        let bytes=crate::native_program::value_bytes(part,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(requirement,b.max_bytes,0)?).ok_or("E_LIMIT: shared source detail copy")?;
                        b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: shared source detail transaction")?)?;b.charge(bytes.div_ceil(8),c)?;
                        pending.insert(plan.component,(plan.requirement,part.clone(),requirement.clone()));
                    }
                    let (_,part,requirement)=pending.get_mut(&plan.component).ok_or("E_INVARIANT: actual shared detail transaction")?;
                    let Some((vertex,children))=split(part,requirement,plan.edge,plan.faces,joints,b,c)?else{return Ok(None)};
                    let midpoint=&part["vertices"][vertex];if let Some(old)=&shared{if old!=midpoint{return Ok(None)}}else{shared=Some(midpoint.clone());}
                    changes.push((vertex,children));
                }
                Ok(Some((pending,changes)))
            });
            match pending{
                Ok(Some((pending,changes)))=>{for(component,(requirement,part,req))in pending{proposed["components"][component]=part;proposed["surfaceConstruction"]["components"][requirement]=req;}seam_pairs+=1;Some(changes)},
                Ok(None)=>None,
                Err(e) if ["E_LIMIT","E_RESOURCE","E_BUDGET","E_SHAPE","E_TYPE","E_BINDING","E_SCOPE","E_NUMERIC"].iter().any(|code|e.to_string().contains(code))=>None,
                Err(e)=>return Err(e),
            }
        };
        let Some(changes)=changes else{b.release(allocation);continue;};
        touched.extend(faces);
        for (plan,(vertex,children))in plans.iter().zip(changes){
            // The unobserved chart copy is coupled by exact reciprocal seam
            // endpoints in fit_policy; no image observation is fabricated.
            let views=groups.get(&(plan.component,plan.edge)).map(Vec::as_slice).unwrap_or(&[]);
            for view in views{fit_rows.push(json!({"component":plan.id,"vertex":vertex,"view":view.view,"partition":"fit",
                "image":view.image,"sigma":[1.,1.],"normal":view.normal,"sourceObservation":view.observation}));}
            inserted.push((plan.component,vertex));receipt.push(json!({"component":plan.id,"originalEdge":plan.edge,"insertedVertex":vertex,"additionalTriangles":children,
                "reciprocalChartCopies":plans.len(),"fitViews":views.iter().map(|v|v.view).collect::<Vec<_>>(),"curvaturePixels":views.iter().map(|v|v.curvature).collect::<Vec<_>>() }));
        }
    }
    Ok((!inserted.is_empty()).then_some(Detail{asset:proposed,rows:fit_rows,inserted,receipt:json!({"schema":"asterion.e03-source-supported-editable-detail/1",
        "subdivisions":receipt,"synchronizedReciprocalSeamPairs":seam_pairs,"originalVertexOrdinalsRetained":true,"bindSurfaceUnchangedBeforeFit":true,"actualSourceSkinUvAndFaceFieldsTransferred":true,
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

#[cfg(test)]mod tests{
    use super::*;
    fn observations(component:usize,edge:[usize;2],p:[f64;3])->Vec<EdgeObservation>{
        [(0,[p[0],p[1]]),(1,[p[2],p[1]])].into_iter().map(|(view,image)|EdgeObservation{component,edge,view,image,normal:[0.,1.],curvature:1.,observation:"test-observed-original-edge-projection"}).collect()
    }
    fn chart_fixture()->Value{
        json!({"components":[
            {"id":"a","vertices":[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]],"triangles":[[0,1,2]],"uv":[[0.,0.],[1.,0.],[0.,1.]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"weights":[[1.],[0.5,0.5],[1.]],"joint_indices":[[0],[0,1],[0]],"material":0,"faceMaterials":[0]},
            {"id":"b","vertices":[[2.,0.,0.],[0.,0.,0.],[2.,-2.,0.]],"triangles":[[0,1,2]],"uv":[[0.2,0.7],[0.8,0.7],[0.2,0.1]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"weights":[[0.5,0.5],[1.],[1.]],"joint_indices":[[0,1],[0],[1]],"material":1,"faceMaterials":[1]}],
            "joints":[{},{}],"surfaceConstruction":{"components":[{"component":"a","protectedVertices":[],"featureEdges":[],"faceLabels":["a"]},{"component":"b","protectedVertices":[],"featureEdges":[],"faceLabels":["b"]}]}})
    }
    #[test]fn paired_chart_midpoint_preserves_topology_skin_uv_and_actual_fit_coupling()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);let asset=chart_fixture();let evidence=observations(0,[0,1],[1.,0.,0.]);
        let detail=refine_edges(&asset,evidence.iter(),&mut b,&c)?.ok_or("E_TEST: exact reciprocal source chart edge")?;
        assert_eq!(detail.receipt["synchronizedReciprocalSeamPairs"],1);assert_eq!(detail.inserted,vec![(0,3),(1,3)]);assert_eq!(detail.rows.len(),2);
        assert!(detail.rows.iter().all(|r|r["component"]=="a"));
        for (i,p) in rows(&detail.asset["components"])?.iter().enumerate(){assert_eq!(p["vertices"][3],json!([1.,0.,0.]));assert_eq!(p["weights"][3],json!([0.75,0.25]));assert_eq!(p["joint_indices"][3],json!([0,1]));assert_eq!(p["triangles"].as_array().unwrap().len(),2);assert_eq!(&p["vertices"].as_array().unwrap()[..3],asset["components"][i]["vertices"].as_array().unwrap());}
        assert_eq!(detail.asset["components"][0]["uv"][3],json!([0.5,0.]));assert_eq!(detail.asset["components"][1]["uv"][3],json!([0.5,0.7]));
        let policy=super::super::fit_policy(&detail.asset,detail.rows.clone(),&mut b,&c)?;
        assert!(rows(&policy["seams"])?.iter().any(|group|group.as_array().is_some_and(|v|v.contains(&json!({"component":"a","vertex":3}))&&v.contains(&json!({"component":"b","vertex":3})))));
        let mut protected=asset.clone();protected["surfaceConstruction"]["components"][1]["protectedVertices"]=json!([0]);assert!(refine_edges(&protected,evidence.iter(),&mut b,&c)?.is_none());
        let mut incompatible=asset.clone();incompatible["components"][1]["weights"][0]=json!([1.,0.]);assert!(refine_edges(&incompatible,evidence.iter(),&mut b,&c)?.is_none());
        let mut ambiguous=asset.clone();let mut third=ambiguous["components"][1].clone();third["id"]=json!("c");ambiguous["components"].as_array_mut().unwrap().push(third);ambiguous["surfaceConstruction"]["components"].as_array_mut().unwrap().push(json!({"component":"c","protectedVertices":[],"featureEdges":[],"faceLabels":["c"]}));
        assert!(refine_edges(&ambiguous,evidence.iter(),&mut b,&c)?.is_none());Ok(())
    }
    #[test]fn uv_aliases_inside_one_component_subdivide_both_original_chart_sides()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);let source=chart_fixture();let a=&source["components"][0];let z=&source["components"][1];let mut component=a.clone();
        for field in ["vertices","uv","normals","weights","joint_indices"]{component[field].as_array_mut().unwrap().extend(z[field].as_array().unwrap().iter().cloned());}
        component["triangles"]=json!([[0,1,2],[3,4,5]]);component["faceMaterials"]=json!([0,1]);
        let asset=json!({"components":[component],"joints":source["joints"],"surfaceConstruction":{"components":[{"component":"a","protectedVertices":[],"featureEdges":[],"faceLabels":["a","b"]}]}});
        let evidence=observations(0,[0,1],[1.,0.,0.]);let detail=refine_edges(&asset,evidence.iter(),&mut b,&c)?.ok_or("E_TEST: exact original UV alias boundary")?;
        assert_eq!(detail.inserted,vec![(0,6),(0,7)]);let p=&detail.asset["components"][0];assert_eq!(p["vertices"][6],p["vertices"][7]);
        assert_eq!(p["uv"][6],json!([0.5,0.]));assert_eq!(p["uv"][7],json!([0.5,0.7]));assert_eq!(p["faceMaterials"],json!([0,1,0,1]));
        let policy=super::super::fit_policy(&detail.asset,detail.rows.clone(),&mut b,&c)?;assert!(rows(&policy["seams"])?.iter().any(|g|g.as_array().is_some_and(|r|r.contains(&json!({"component":"a","vertex":6}))&&r.contains(&json!({"component":"a","vertex":7})))));Ok(())
    }
    #[test]
    #[ignore="requires independently authored authorized nonmorph multichart GLB via ASTERION_TEST_COMPLEX_MORPH_GLB"]
    fn independently_authored_actual_material_charts_refine_reciprocal_seams()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<34);let raw=std::fs::read(std::env::var("ASTERION_TEST_COMPLEX_MORPH_GLB")?)?;let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();let doc=gltf::Gltf::from_slice(&raw)?.document;
        let mesh=doc.meshes().find(|m|m.primitives().len()>1&&m.primitives().all(|p|p.mode()==gltf::mesh::Mode::Triangles&&p.morph_targets().len()==0&&p.get(&gltf::Semantic::Joints(0)).is_none())).ok_or("E_TEST: actual independent nonmorph material charts")?;
        let mut components=Vec::new();let mut requirements=Vec::new();let mut global=BTreeMap::<[PositionKey;2],Vec<(usize,[usize;2],bool,[f64;3],[f64;3])>>::new();
        for (i,p) in mesh.primitives().enumerate(){let reader=p.reader(|_|Some(bin));let coords=reader.read_positions().unwrap().map(|p|p.map(f64::from)).collect::<Vec<_>>();let codes=reader.read_indices().unwrap().into_u32().map(|v|v as usize).collect::<Vec<_>>();let faces=codes.chunks_exact(3).map(|p|[p[0],p[1],p[2]]).collect::<Vec<_>>();let id=format!("chart-{i}");let material=p.material().index().unwrap_or(0);
            let mut incidence=BTreeMap::<[usize;2],Vec<[usize;2]>>::new();for face in &faces{for k in 0..3{let d=[face[k],face[(k+1)%3]];let mut key=d;key.sort_unstable();incidence.entry(key).or_default().push(d);}}
            for (edge,uses) in incidence{if let [d]=uses.as_slice(){let a=coords[d[0]];let z=coords[d[1]];let dir=[position_key(a),position_key(z)];let mut key=dir;key.sort_unstable();global.entry(key).or_default().push((i,edge,dir==key,a,z));}}
            let mut part=json!({"id":id,"vertices":coords,"triangles":faces,"weights":[],"joint_indices":[],"material":material,"faceMaterials":vec![material;faces.len()]});
            if let Some(v)=reader.read_normals(){part["normals"]=json!(v.map(|p|p.map(f64::from)).collect::<Vec<_>>());}
            if let Some(v)=reader.read_tex_coords(0){part["uv"]=json!(v.into_f32().map(|p|p.map(f64::from)).collect::<Vec<_>>());}
            components.push(part);requirements.push(json!({"component":id,"protectedVertices":[],"featureEdges":[],"faceLabels":(0..faces.len()).map(|n|format!("{id}:{n}")).collect::<Vec<_>>() }));
        }
        let asset=json!({"components":components,"joints":[],"surfaceConstruction":{"components":requirements}});let mut evidence=Vec::new();let mut reciprocal=0usize;let mut representable=0usize;
        for copies in global.values(){if let [a,z]=copies.as_slice(){if a.0==z.0||a.2==z.2{continue}reciprocal+=1;
            if let Some(p)=midpoint(a.3,a.4,&mut b,&c)?{representable+=1;evidence.extend(observations(a.0,a.1,p));}
        }}
        assert!(reciprocal>0&&representable>0);let detail=refine_edges(&asset,evidence.iter(),&mut b,&c)?.ok_or("E_TEST: actual independent reciprocal chart detail")?;
        let synchronized=detail.receipt["synchronizedReciprocalSeamPairs"].as_u64().unwrap_or(0);assert!(synchronized>0&&synchronized<=representable as u64);
        let policy=super::super::fit_policy(&detail.asset,detail.rows.clone(),&mut b,&c)?;
        for &(i,v) in &detail.inserted{let id=&detail.asset["components"][i]["id"];let member=json!({"component":id,"vertex":v});
            assert!(rows(&policy["seams"])?.iter().any(|group|group.as_array().is_some_and(|g|g.contains(&member)&&g.len()>=2)));
        }
        for (old,new) in rows(&asset["components"])?.iter().zip(rows(&detail.asset["components"])?) {
            for key in ["vertices","normals","uv"]{if let Some(source)=old[key].as_array(){assert_eq!(&new[key].as_array().unwrap()[..source.len()],source);}}
            assert!(rows(&new["triangles"])?.len()>rows(&old["triangles"])?.len());
        }
        eprintln!("independent authored material seam geometry: {reciprocal} reciprocal chart pairs, {representable} exactly portable midpoints, {synchronized} atomically subdivided pairs, {} actual new vertices, {} observed rows",detail.inserted.len(),detail.rows.len());
        Ok(())
    }
}
