//! Exact retention of enrolled target feature identities. A protected
//! edge keeps both adjacent oriented original triangles, their own
//! material/normal lineage, and the original topological endpoint IDs.
//! A cut touching that neighborhood is rejected rather than remapped
//! through guessed ownership.
use super::{count,metric_key,oriented,rows,vec,Budget,Result,Value,WorldKey};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

pub(super) fn granted(scope:&Value)->Result<bool>{
    if scope["preserveTargetFeatures"].is_null(){return Ok(false);}
    if scope["preserveTargetFeatures"]!="asterion.native-planar-boolean-protected-target/1"||scope["preserveBoundaryAppearance"].is_null(){
        return Err("E_SCOPE: protected planar Boolean needs the signed original-boundary appearance route".into());
    }
    Ok(true)
}
fn u64v(value:&Value)->Result<u64>{value.as_u64().ok_or_else(||"E_BINDING: original protected topology vertex ID".into())}
fn optional<'a>(value:&'a Value,name:&str)->Result<&'a[Value]>{
    if value[name].is_null(){Ok(&[])}else{rows(value,name)}
}
fn incidence(row:&Value)->Result<[u64;2]>{
    let edge=rows(row,"vertices")?;
    if edge.len()!=2{return Err("E_BINDING: actual two-ended prior protected feature".into());}
    let mut ids=[u64v(&edge[0])?,u64v(&edge[1])?];
    if ids[0]==ids[1]{return Err("E_BINDING: collapsed original protected feature".into());}
    ids.sort_unstable();Ok(ids)
}
#[derive(Clone,Copy)]
struct Point<'a>{id:u64,weight:&'a Value}
struct Original<'a>{at:BTreeMap<WorldKey,Point<'a>>,by_id:BTreeMap<u64,WorldKey>,maximum:u64}
fn original<'a>(part:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Original<'a>>{
    let positions=rows(part,"vertices")?;let ids=rows(part,"topologyVertices")?;let weights=rows(part,"sourceVertexWeights")?;
    if positions.len()!=ids.len()||positions.len()!=weights.len(){return Err("E_BINDING: complete prior topology and ancestry for protected Boolean".into());}
    let mut at=BTreeMap::<WorldKey,Point<'_>>::new();let mut by_id=BTreeMap::new();let mut maximum=0;
    for ((pos,id),weight) in positions.iter().zip(ids).zip(weights){
        b.charge(32,c)?;b.reserve(384)?;
        let key=metric_key(vec::<3>(pos)?);let id=u64v(id)?;
        if let Some(prior)=at.get(&key){
            let charged=crate::native_program::value_bytes(weight,b.max_bytes,0)?;
            b.charge(charged.div_ceil(8)+1,c)?;
            if prior.id!=id||prior.weight!=weight{return Err("E_BINDING: competing protected topology authority at one original position".into());}
        }else{at.insert(key,Point{id,weight});}
        if by_id.insert(id,key).is_some_and(|prior|prior!=key){return Err("E_BINDING: one prior topology identity has different actual positions".into());}
        maximum=maximum.max(id);
        let ancestry=weight.as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: complete prior vertex ancestry")?;
        for entry in ancestry{
            b.charge(8,c)?;
            let pair=entry.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual prior vertex ancestry entry")?;
            maximum=maximum.max(u64v(&pair[0])?);
        }
    }
    Ok(Original{at,by_id,maximum})
}
pub(super) fn assign(target:&Value,part:&mut Value,rounded:&BTreeSet<WorldKey>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let original=original(target,b,c)?;
    let positions=rows(part,"vertices")?;let mut identities=Vec::new();let mut weights=Vec::new();
    b.reserve(u64::try_from(positions.len())?.checked_mul(384).ok_or("E_LIMIT: rebuilt protected topology identities")?)?;
    identities.try_reserve_exact(positions.len())?;weights.try_reserve_exact(positions.len())?;
    let mut created=BTreeMap::new();let mut cursor=original.maximum;
    for p in positions{
        b.charge(48,c)?;
        let key=metric_key(vec::<3>(p)?);
        if let Some(old)=original.at.get(&key).filter(|_|!rounded.contains(&key)){
            let held=crate::native_program::value_bytes(old.weight,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(held)?;b.charge(held.div_ceil(8)+1,c)?;
            identities.push(old.id);weights.push(old.weight.clone());
        }else if let Some(id)=created.get(&key).copied(){
            identities.push(id);weights.push(json!([[id,1.]]));
        }else{
            cursor=cursor.checked_add(1).ok_or("E_LIMIT: fresh protected Boolean topology identity")?;
            created.insert(key,cursor);identities.push(cursor);weights.push(json!([[cursor,1.]]));
        }
    }
    let raw=rows(part,"triangles")?;
    b.reserve(u64::try_from(raw.len())?.checked_mul(192).ok_or("E_LIMIT: rebuilt protected topology triangles")?)?;
    let mut faces=Vec::new();faces.try_reserve_exact(raw.len())?;
    for f in raw{
        b.charge(16,c)?;
        let f=f.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: rebuilt protected topology face")?;
        let mut ids=[0;3];for i in 0..3{ids[i]=*identities.get(count(&f[i])?).ok_or("E_BINDING: actual rebuilt facet index")?;}
        faces.push(ids);
    }
    part["topologyVertices"]=json!(identities);part["topologyFaces"]=json!(faces);part["sourceVertexWeights"]=Value::Array(weights);
    Ok(())
}
pub(super) fn authority(requirement:&Value,target:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let values=[&requirement["protectedVertices"],&requirement["featureEdges"],&target["surfaceFeatures"],
        &requirement["protectedRegions"],&requirement["contactSurfaces"]];
    let size=values.into_iter().try_fold(1024u64,|sum,value|->Result<u64>{
        let extent=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        sum.checked_add(extent).ok_or_else(||"E_LIMIT: original protected target authority extent".into())
    })?;
    b.reserve(size)?;b.charge(size.div_ceil(8)+1,c)?;
    let mut authority=json!({"protectedVertices":optional(requirement,"protectedVertices")?,"featureEdges":optional(requirement,"featureEdges")?,
        "nativeSurfaceFeatures":optional(target,"surfaceFeatures")?});
    for field in ["protectedRegions","contactSurfaces"]{
        let rows=optional(requirement,field)?;
        if !rows.is_empty(){authority[field]=json!(rows);}
    }
    Ok(authority)
}
struct Surfaces<'a>{labels:BTreeMap<&'a str,bool>,ids:BTreeSet<&'a str>}
fn declared_surfaces<'a>(authority:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Surfaces<'a>>{
    let mut surfaces=Surfaces{labels:BTreeMap::new(),ids:BTreeSet::new()};
    for (field,contact) in [("protectedRegions",false),("contactSurfaces",true)]{
        for region in optional(authority,field)?{
            b.charge(32,c)?;
            if region["schema"]!="asterion.native-planar-boolean-protected-surface/1"||
                region.as_object().is_none_or(|v|v.len()!=4){
                return Err("E_TYPE: explicit authorized protected surface region or contact declaration".into());
            }
            let id=region["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: stable protected surface region identity")?;
            b.reserve(u64::try_from(id.len())?.checked_add(128).ok_or("E_LIMIT: actual protected surface ID")?)?;
            if !surfaces.ids.insert(id){return Err("E_SCOPE: duplicate protected surface ID".into());}
            let replace=region["allowSubdivision"].as_bool().ok_or("E_SCOPE: explicit protected region subdivision authority")?;
            if contact&&replace{return Err("E_SCOPE: protected contact surfaces must keep actual original facet incidence".into());}
            let zone=rows(region,"faceLabels")?;
            if zone.is_empty(){return Err("E_SCOPE: empty exact protected surface selection".into());}
            let mut labels=BTreeSet::new();
            for label in zone{
                let name=label.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual protected surface face label")?;
                let extent=u64::try_from(name.len())?;
                b.charge(extent.checked_add(16).ok_or("E_LIMIT: actual protected surface label extent")?,c)?;
                b.reserve(extent.checked_add(192).ok_or("E_LIMIT: actual protected surface label")?)?;
                if !labels.insert(name){return Err("E_SCOPE: duplicate protected surface face label".into());}
                surfaces.labels.entry(name).and_modify(|previous|*previous&=replace).or_insert(replace);
            }
        }
    }
    Ok(surfaces)
}
pub(super) fn verify(target:&Value,part:&Value,positions:&[Value],indices:&[Value],authority:&Value,rounded:&BTreeSet<WorldKey>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let original=original(target,b,c)?;
    let regions=declared_surfaces(authority,b,c)?;
    let labels=rows(target,"faceLabels")?;
    let mut present=BTreeSet::new();
    let mut partitions=BTreeMap::<usize,(bool,Vec<[[f64;3];3]>)>::new();
    let mut protected=BTreeSet::new();let mut edges=BTreeMap::new();
    for row in rows(authority,"protectedVertices")?{
        b.charge(8,c)?;b.reserve(64)?;
        if !protected.insert(u64v(row)?){return Err("E_BINDING: repeated protected vertex requirement".into());}
    }
    if rows(authority,"nativeSurfaceFeatures")?!=optional(target,"surfaceFeatures")?||
        optional(part,"surfaceFeatures")?!=optional(target,"surfaceFeatures")?{
        return Err("E_EXPORT: actual protected native feature records changed".into());
    }
    for row in rows(authority,"featureEdges")?.iter().chain(rows(authority,"nativeSurfaceFeatures")?){
        b.charge(16,c)?;b.reserve(128)?;
        let e=incidence(row)?;
        let allow=match row.get("allowIncidentSubdivision"){
            None=>false,Some(v)=>v.as_bool().ok_or("E_SCOPE: actual signed protected incident-facet subdivision")?,
        };
        protected.extend(e);
        edges.entry(e).and_modify(|prior:&mut bool|*prior&=allow).or_insert(allow);
    }
    let mut protected_faces=BTreeMap::new();
    let mut subdivisible_incidence=BTreeMap::<usize,Vec<[u64;2]>>::new();
    let mut seen_subdivided_edges=BTreeSet::<(usize,[u64;2])>::new();
    let mut support_counts=BTreeMap::<[u64;2],usize>::new();
    for (i,triangle) in rows(target,"topologyFaces")?.iter().enumerate(){
        b.charge(16,c)?;
        let t=triangle.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: prior native protected face topology")?;
        let triple=[u64v(&t[0])?,u64v(&t[1])?,u64v(&t[2])?];
        if let Some((label,allowed))=labels[i].as_str().and_then(|label|regions.labels.get(label).map(|p|(label,*p))){
            b.reserve(192)?;present.insert(label);partitions.insert(i,(allowed,Vec::new()));
            if !allowed{protected.extend(triple);}
        }
        let mut incident=Vec::new();
        for j in 0..3{
            let mut edge=[triple[j],triple[(j+1)%3]];edge.sort_unstable();
            if !edges.contains_key(&edge){continue;}
            b.reserve(256)?;
            *support_counts.entry(edge).or_default()+=1;
            incident.push(edge);
        }
        if incident.is_empty(){continue;}
        if incident.iter().all(|edge|edges[edge])&&partitions.get(&i).is_none_or(|(allow,_)|*allow){
            partitions.entry(i).or_insert_with(||(true,Vec::new()));
            subdivisible_incidence.insert(i,incident);
        }else{
            let point=|id:u64|original.by_id.get(&id).copied().ok_or("E_BINDING: actual original protected triangle vertex is absent");
            let source=[point(triple[0])?,point(triple[1])?,point(triple[2])?];
            protected_faces.insert(oriented(source),i);
        }
    }
    if present.len()!=regions.labels.len(){return Err("E_SCOPE: exact protected surface source labels are absent".into());}
    let top=rows(part,"topologyVertices")?;let old_weights=rows(part,"sourceVertexWeights")?;
    if top.len()!=positions.len()||old_weights.len()!=positions.len()||indices.len()%3!=0{
        return Err("E_EXPORT: incomplete independent protected output identity binding".into());
    }
    let mut actual=BTreeSet::new();
    for i in 0..positions.len(){
        b.charge(24,c)?;
        let id=u64v(&top[i])?;
        if !protected.contains(&id){continue;}
        let key=metric_key(vec::<3>(&positions[i])?);
        let expected=original.at.get(&key).ok_or("E_EXPORT: protected vertex moved away from its exact original world coordinate")?;
        if rounded.contains(&key)||expected.id!=id||expected.weight!=&old_weights[i]{
            return Err("E_EXPORT: protected world vertex or its original ancestry changed".into());
        }
        b.reserve(64)?;actual.insert(id);
    }
    if actual!=protected||protected.iter().any(|id|!original.by_id.contains_key(id)){
        return Err("E_EXPORT: actual protected original topology vertex disappeared".into());
    }
    if support_counts.len()!=edges.len()||support_counts.values().any(|v|*v!=2){
        return Err("E_BINDING: every protected native edge needs two actual original adjacent triangles".into());
    }
    for patch in rows(part,"constructedFaceDomains")?{
        b.charge(24,c)?;
        let first=count(&patch["firstFace"])?;let extent=count(&patch["faceCount"])?;
        let end=first.checked_add(extent).filter(|v|*v<=indices.len()/3).ok_or("E_EXPORT: protected boundary patch triangle incidence")?;
        for face in first..end{
            b.charge(24,c)?;
            let raw=&indices[3*face..3*face+3];
            let mut triangle=[[0;3];3];
            for i in 0..3{
                let p=positions.get(count(&raw[i])?).ok_or("E_EXPORT: actual protected world triangle")?;
                triangle[i]=metric_key(vec::<3>(p)?);
            }
            if !partitions.is_empty()||!regions.labels.is_empty(){
                let output_label=rows(part,"faceLabels")?.get(face).and_then(Value::as_str).ok_or("E_EXPORT: actual protected boundary face role")?;
                let original_id=patch["originalAppearance"]["sourceTriangle"].as_u64().map(usize::try_from).transpose()?;
                let assigned=if patch["originalAppearance"]["sourcePart"]==0{
                    original_id.and_then(|id|partitions.get_mut(&id))
                }else{None};
                if let Some((allow,group))=assigned{
                    if triangle.iter().any(|v|rounded.contains(v))||(!*allow&&!group.is_empty()){
                        return Err("E_EXPORT: protected surface gained a rounded or unauthorized subdivided facet".into());
                    }
                    b.reserve(192)?;
                    group.push(triangle.map(|p|p.map(f64::from_bits)));
                    if let Some(source)=original_id{
                        if let Some(edges)=subdivisible_incidence.get(&source){
                            let ids=[u64v(&top[count(&raw[0])?])?,u64v(&top[count(&raw[1])?])?,u64v(&top[count(&raw[2])?])?];
                            for &edge in edges{
                                b.charge(24,c)?;
                                if ids.contains(&edge[0])&&ids.contains(&edge[1])&&
                                    !seen_subdivided_edges.insert((source,edge)){
                                    return Err("E_EXPORT: subdivided original facet duplicated its actual protected boundary edge".into());
                                }
                            }
                        }
                    }
                }else if regions.labels.contains_key(output_label){
                    return Err("E_EXPORT: material from outside the original protected surface reused its role label".into());
                }
            }
            if let Some(source)=protected_faces.remove(&oriented(triangle)){
                if triangle.iter().any(|key|rounded.contains(key))||patch["originalAppearance"]["sourcePart"]!=0||
                    patch["originalAppearance"]["sourceTriangle"].as_u64()!=Some(u64::try_from(source)?){
                    return Err("E_EXPORT: protected adjacent original triangle changed its surface or appearance lineage".into());
                }
                for j in 0..3{
                    b.charge(16,c)?;
                    let index=count(&raw[j])?;
                    let expected=original.at.get(&triangle[j]).ok_or("E_EXPORT: original protected triangle vertex authority")?;
                    if u64v(&top[index])?!=expected.id||&old_weights[index]!=expected.weight{
                        return Err("E_EXPORT: protected adjacent original triangle changed its native identity or ancestry".into());
                    }
                }
            }
        }
    }
    if !protected_faces.is_empty(){return Err("E_SCOPE: selected Boolean retessellates a protected edge neighborhood".into());}
    if subdivisible_incidence.iter().any(|(source,edges)|edges.iter().any(|edge|!seen_subdivided_edges.contains(&(*source,*edge)))){
        return Err("E_EXPORT: the actual original protected edge was cut, split or omitted by its incident facets".into());
    }
    let mut subdivided=0usize;
    let original_faces=rows(target,"triangles")?;
    let original_positions=rows(target,"vertices")?;
    for (&source,(allow,group)) in &partitions{
        let tri=original_faces[source].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: original protected surface triangle")?;
        let p=|i:usize|->Result<[f64;3]>{
            vec::<3>(original_positions.get(count(&tri[i])?).ok_or("E_BINDING: original protected surface vertex")?)
        };
        let original=[p(0)?,p(1)?,p(2)?];
        if !*allow&&group.len()!=1||!crate::native_geometry::exact_planar_partition(original,group,b,c)?{
            return Err("E_EXPORT: Boolean could not retain the complete original oriented protected surface".into());
        }
        if group.len()>1{subdivided+=1;}
    }
    let mut receipt=json!({"protectedOriginalVertices":protected.len(),"protectedOriginalEdges":edges.len(),
        "untouchedOriginalIncidentTriangles":subdivisible_incidence.is_empty(),
        "enrolledExactIncidentSubdivisionDomains":subdivisible_incidence.len(),"originalProtectedEdgesRemainUnsplit":true});
    if !regions.ids.is_empty(){
        receipt["protectedSurfaceRegions"]=json!(regions.ids.len());
        receipt["exactProtectedSurfaceCoverage"]=json!(partitions.len());
        receipt["protectedOriginalFacetsSubdivided"]=json!(subdivided);
    }
    Ok(receipt)
}

#[cfg(test)]
mod future_feature_preservation_fixtures{
    use super::*;
    #[test]
    fn exact_incident_subdivision_never_splits_the_actual_signed_feature_edge(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);
        let target=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,-1.,0.]],
            "triangles":[[0,1,2],[1,0,3]],"topologyVertices":[0,1,2,3],"topologyFaces":[[0,1,2],[1,0,3]],
            "sourceVertexWeights":[[[0,1.]],[[1,1.]],[[2,1.]],[[3,1.]]],"faceLabels":["front","back"]});
        let part=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,-1.,0.],[0.25,0.25,0.]],
            "topologyVertices":[0,1,2,3,4],"sourceVertexWeights":[[[0,1.]],[[1,1.]],[[2,1.]],[[3,1.]],[[4,1.]]],
            "faceLabels":["front","front","front","back"],
            "constructedFaceDomains":[{"firstFace":0,"faceCount":3,"originalAppearance":{"sourcePart":0,"sourceTriangle":0}},
                {"firstFace":3,"faceCount":1,"originalAppearance":{"sourcePart":0,"sourceTriangle":1}}]});
        let mut grant=json!({"protectedVertices":[],"nativeSurfaceFeatures":[],
            "featureEdges":[{"vertices":[0,1],"allowIncidentSubdivision":true}]});
        let indices=json!([0,1,4,1,2,4,2,0,4,1,0,3]);
        let result=verify(&target,&part,rows(&part,"vertices").unwrap(),indices.as_array().unwrap(),&grant,&BTreeSet::new(),&mut b,&c).unwrap();
        assert_eq!(result["enrolledExactIncidentSubdivisionDomains"],2);
        assert_eq!(result["originalProtectedEdgesRemainUnsplit"],true);
        grant["featureEdges"][0]["allowIncidentSubdivision"]=json!(false);
        assert!(verify(&target,&part,rows(&part,"vertices").unwrap(),indices.as_array().unwrap(),&grant,&BTreeSet::new(),&mut b,&c).is_err());
    }
}
