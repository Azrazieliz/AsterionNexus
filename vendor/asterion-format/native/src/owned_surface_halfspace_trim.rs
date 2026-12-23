//! E03 explicit local-frame metric plane clipping. A candidate is admitted only
//! if its edge intersection is exact both before and after conventional
//! binary32 encoding. A declared ambiguity band never snaps a measurement.
use super::{boundary_weld,id,rows,topology_edit,vertex};
use crate::{native_geometry::{exact_barycentric_point,exact_metric_plane_crossing,metric_plane_side,orientation_2d},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Point=[f64;3];
type Edge=[u64;2];
#[path="owned_surface_plane_cap.rs"]mod plane_cap;
pub(crate) use plane_cap::triangulate as triangulate_simple_metric_cap;
#[path="owned_surface_cap_fit.rs"]mod cap_fit;
#[path="owned_surface_convex_trim.rs"]mod convex_trim;
pub(super) use convex_trim::{apply_convex,verify_reopened_convex};
fn uid(v:&Value)->Result<u64>{v.as_u64().ok_or_else(||"E_TYPE: actual immutable surface index".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(uid(v)?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()&&v.abs()<=f32::MAX as f64).ok_or_else(||"E_TYPE: representable finite trim attribute".into())}
fn vector<const N:usize>(v:&Value)->Result<[f64;N]>{
    let array=v.as_array().filter(|r|r.len()==N).ok_or("E_SHAPE: actual retained trim attribute extent")?;
    let mut result=[0.;N];for k in 0..N{result[k]=finite(&array[k])?;}Ok(result)
}
fn nonempty(v:&Value)->bool{!v.is_null()&&v.as_array().is_none_or(|v|!v.is_empty())}
fn edge(a:u64,z:u64)->Edge{[a.min(z),a.max(z)]}
fn f32d(p:Point)->Point{p.map(|x|f64::from(x as f32))}
#[derive(Clone,Copy)]
enum Plane{Axis{axis:usize,bound:f64},Oblique{normal:Point,offset:f64}}
impl Plane{
    fn parse(cut:&Value)->Result<Self>{
        if let Some(axis)=cut["axis"].as_str(){
            if !cut["normal"].is_null()||!cut["offsetMetres"].is_null(){return Err("E_TYPE: one exact native trim plane definition".into());}
            let axis=match axis{"x"=>0,"y"=>1,"z"=>2,_=>return Err("E_TYPE: exact metric trim axis".into())};
            let bound=finite(&cut["planeMetres"])?;
            if f64::from(bound as f32)!=bound{return Err("E_UNIDENTIFIED: axis trim needs a conventionally exact plane".into());}
            Ok(Self::Axis{axis,bound})
        }else{
            if !cut["axis"].is_null()||!cut["planeMetres"].is_null(){return Err("E_TYPE: unambiguous exact metric trim plane".into());}
            let normal=vector::<3>(&cut["normal"])?;
            if normal.iter().all(|v|*v==0.){return Err("E_TYPE: nonzero dimensionless oblique plane normal".into());}
            Ok(Self::Oblique{normal,offset:finite(&cut["offsetMetres"])?})
        }
    }
    fn side(self,p:Point,band:f64,b:&mut Budget,c:&AtomicBool)->Result<(Ordering,bool)>{
        match self{
            Self::Axis{axis,bound}=>{let d=p[axis]-bound;let uncertainty=(p[axis].abs()+bound.abs()+1.)*16.*f64::EPSILON;
                Ok((p[axis].partial_cmp(&bound).ok_or("E_NUMERIC: finite metric axis position")?,d.abs()<=band+uncertainty))},
            Self::Oblique{normal,offset}=>metric_plane_side(normal,offset,p,band,b,c),
        }
    }
    fn crossing(self,p:Point,q:Point,b:&mut Budget,c:&AtomicBool)->Result<(Point,[f64;3])>{
        let (t,forced)=match self{
            Self::Axis{axis,bound}=>((bound-p[axis])/(q[axis]-p[axis]),Some((axis,bound))),
            Self::Oblique{normal,offset}=>(exact_metric_plane_crossing(normal,offset,[p,q],b,c)?
                .ok_or("E_UNIDENTIFIED: exact oblique trim crossing fraction not representable")?,None),
        };
        if !t.is_finite()||t<=0.||t>=1.{return Err("E_UNIDENTIFIED: actual affine crossing fraction not representable".into());}
        let w=[1.-t,t,0.];let point=interpolation(p,q,w,forced,b,c)?;
        if self.side(point,0.,b,c)?.0!=Ordering::Equal||self.side(f32d(point),0.,b,c)?.0!=Ordering::Equal{
            return Err("E_UNIDENTIFIED: new point does not lie on both exact output plane cuts".into());
        }
        Ok((point,w))
    }
    fn frame(self)->Value{
        match self{
            Self::Axis{axis,bound}=>json!({"axis":(["x","y","z"][axis]),"planeMetres":bound}),
            Self::Oblique{normal,offset}=>json!({"normal":normal,"offsetMetres":offset,"equation":"dot(componentLocalPositionMetres,normal)=offsetMetres"}),
        }
    }
    fn operation(self)->&'static str{match self{Self::Axis{..}=>"exact-metric-axis-halfspace-trim",Self::Oblique{..}=>"exact-metric-oblique-halfspace-trim"}}
}
fn interpolation(a:Point,z:Point,w:[f64;3],forced:Option<(usize,f64)>,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let mut p=std::array::from_fn(|k|a[k]*w[0]+z[k]*w[1]);
    if let Some((axis,value))=forced{p[axis]=value;}
    if !exact_barycentric_point(p,[a,z,[0.;3]],w,b,c)?||!exact_barycentric_point(f32d(p),[f32d(a),f32d(z),[0.;3]],w,b,c)?{
        return Err("E_UNIDENTIFIED: exact native and conventional cut intersection not representable".into());
    }
    Ok(p)
}
fn ancestry(a:&Value,z:&Value,w:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut result=BTreeMap::<u64,[f64;2]>::new();
    for (i,row) in [a,z].into_iter().enumerate(){
        let mut seen=BTreeSet::new();let mut sum=0.;
        let array=row.as_array().filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: original trim vertex provenance")?;
        for term in array{
            b.charge(16,c)?;b.reserve(64)?;
            let t=term.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual source vertex ID and coefficient")?;
            let origin=uid(&t[0])?;let weight=finite(&t[1])?;
            if !seen.insert(origin)||!(0. ..=1.).contains(&weight){return Err("E_TYPE: exact nonnegative ancestral weight".into());}
            sum+=weight;result.entry(origin).or_default()[i]=weight;
        }
        if (sum-1.).abs()>1e-8{return Err("E_EVIDENCE: source vertex provenance is not normalized".into());}
    }
    let mut out=Vec::new();
    for (id,[first,last]) in result{
        let combined=w[0]*first+w[1]*last;
        if !exact_barycentric_point([combined,0.,0.],[[first,0.,0.],[last,0.,0.],[0.;3]],w,b,c)?{
            return Err("E_UNIDENTIFIED: cannot retain the exact affine source-origin weight".into());
        }
        if combined>0.{out.push((id,combined));}
    }
    Ok(json!(out))
}
#[path="owned_surface_trim_normal.rs"]mod normal_preservation;

fn normalized_skin(part:&Value,v:usize,joints:usize,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<u64,f64>>{
    let indices=part["joint_indices"][v].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: existing trim vertex joint palette")?;
    let weights=part["weights"][v].as_array().filter(|v|v.len()==indices.len()).ok_or("E_EVIDENCE: aligned existing trim vertex skin weights")?;
    let mut skin=BTreeMap::new();let mut sum=0.;
    for (i,w) in indices.iter().zip(weights){
        b.charge(16,c)?;b.reserve(64)?;let i=uid(i)?;let w=finite(w)?;
        if !(0. ..=1.).contains(&w)||usize::try_from(i)?>=joints||w>0.&&skin.insert(i,w).is_some(){
            return Err("E_INTEGRITY: actual existing skin field is incomplete".into());
        }
        sum+=w;
    }
    if (sum-1.).abs()>1e-8{return Err("E_EVIDENCE: actual skin is not a partition".into());}
    Ok(skin)
}
enum CapSkin<'a>{
    Single{index:usize,id:&'a str},
    Weighted{palette:BTreeMap<usize,&'a str>},
}
impl CapSkin<'_>{
    fn admit(&self,skin:&BTreeMap<u64,f64>)->bool{
        match self{
            Self::Single{index,..}=>skin.len()==1&&skin.get(&(*index as u64))==Some(&1.),
            Self::Weighted{palette}=>!skin.is_empty()&&skin.keys().all(|index|
                usize::try_from(*index).is_ok_and(|index|palette.contains_key(&index))),
        }
    }
    fn bind(&self,joints:&[Value])->Result<()>{
        let valid=|index:usize,id:&str|joints.get(index).is_some_and(|row|row["id"]==id);
        let covered=match self{
            Self::Single{index,id}=>valid(*index,id),
            Self::Weighted{palette}=>palette.iter().all(|(index,id)|valid(*index,id)),
        };
        if !covered{return Err("E_BINDING: exact cap attachment joint no longer matches the original pose palette".into());}
        Ok(())
    }
}
fn cap_skin<'a>(cap:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<CapSkin<'a>>>{
    let Some(binding)=cap.get("rigAttachment").filter(|v|!v.is_null())else{return Ok(None);};
    let schema=binding["schema"].as_str().ok_or("E_TYPE: actual material cap skin schema")?;
    let fields=binding.as_object().ok_or("E_TYPE: exact material cap skin authorization")?;
    if schema=="asterion.native-single-joint-trim-cap/1"&&fields.len()==3{
        let id=binding["joint"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual single cap joint identity")?;
        return Ok(Some(CapSkin::Single{index:count(&binding["jointIndex"])?,id}));
    }
    if schema!="asterion.native-measured-boundary-weighted-trim-cap/1"||fields.len()!=2{
        return Err("E_TYPE: exact signed modal or boundary-weighted material cap attachment".into());
    }
    let allowed=rows(binding,"palette")?;
    if allowed.len()<2||allowed.len()>128{return Err("E_LIMIT: actual weighted cap joint palette extent".into());}
    b.reserve(u64::try_from(allowed.len())?.checked_mul(192).ok_or("E_LIMIT: actual weighted boundary palette")?)?;
    let mut palette=BTreeMap::new();let mut names=BTreeSet::new();
    for row in allowed{
        b.charge(32,c)?;
        let name=row["joint"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual weighted cap joint identity")?;
        if row.as_object().is_none_or(|v|v.len()!=2)||!names.insert(name)||palette.insert(count(&row["jointIndex"])?,name).is_some(){
            return Err("E_BINDING: ambiguous joint identity in actual cap authorization".into());
        }
    }
    Ok(Some(CapSkin::Weighted{palette}))
}
fn admitted_cap_pose_bank(rig:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let records=rows(rig,"poses")?;
    if records.len()<2||records.len()>128{return Err("E_EVIDENCE: weighted cap requires actual independently retained alternate poses".into());}
    let mut ids=BTreeSet::new();let mut evidence=BTreeSet::new();let mut distinct=BTreeSet::new();
    for pose in records{
        b.charge(128,c)?;
        let id=pose["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: retained alternate pose identity for cap")?;
        let sources=rows(pose,"evidence")?;
        if !ids.insert(id)||pose["partition"]!="heldout"||pose["independent"]!=true||sources.is_empty(){
            return Err("E_EVIDENCE: actual distinct independently admitted pose bank for the weighted cap".into());
        }
        for item in sources{
            let size=crate::native_program::value_bytes(item,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.charge(size.checked_add(64).ok_or("E_LIMIT: actual cap pose linear evidence work")?,c)?;
            b.reserve(size.checked_mul(4).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: actual posed cavity evidence scope")?)?;
            let hash=crate::operative::digest("native-E03-cap-heldout-evidence/v1",item)?;
            if !evidence.insert(hash){return Err("E_EVIDENCE: weighted cap may not reuse a held-out pose source".into());}
        }
        let joints=&pose["joints"];
        let extent=crate::native_program::value_bytes(joints,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(extent,c)?;
        b.reserve(extent.checked_mul(4).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: actual cap pose expression fingerprint")?)?;
        distinct.insert(crate::operative::digest("native-E03-cap-heldout-pose/v1",joints)?);
    }
    if distinct.len()<2{return Err("E_EVIDENCE: independently observed cap poses must move differently".into());}
    Ok(())
}
fn remap_rig(rig:&mut Value,component:&str,part:&Value,replacement:&Value,new_index:&BTreeMap<usize,usize>,used:&BTreeSet<usize>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let original=rows(part,"vertices")?.len();
    let remap=|row:&mut Value|->Result<()>{
        let old=count(&row["vertex"])?;
        if old>=original{return Err("E_BINDING: retained original rig witness exceeds its actual vertex domain".into());}
        let new=new_index.get(&old).ok_or("E_SCOPE: trim would remove an independently pinned rig anchor or weight seed")?;
        row["vertex"]=json!(new);Ok(())
    };
    for anchor in rig["jointAnchors"].as_array_mut().ok_or("E_BINDING: actual joint anchor authority")?{
        b.charge(16,c)?;
        if anchor["component"]!=component{continue;}
        for sample in anchor["samples"].as_array_mut().ok_or("E_BINDING: actual editable semantic joint samples")?{b.charge(16,c)?;remap(sample)?;}
    }
    for entry in rig["components"].as_array_mut().ok_or("E_BINDING: actual retained rig component authority")?{
        b.charge(16,c)?;
        if entry["component"]!=component{continue;}
        if nonempty(&entry["support"]){
            let former=rows(entry,"support")?;
            if former.len()!=original{return Err("E_BINDING: actual retained source skin support extent".into());}
            let native=rows(replacement,"joint_indices")?;
            let mut mapped=Vec::new();mapped.try_reserve_exact(used.len())?;
            for &old in used{
                b.charge(24,c)?;
                let row=if old<original{former.get(old)}else{native.get(*new_index.get(&old).ok_or("E_BINDING: actual new cut support")?)};
                mapped.push(row.ok_or("E_BINDING: actual retained skin support")?.clone());
            }
            entry["support"]=Value::Array(mapped);
        }
        if nonempty(&entry["seeds"]){
            for seed in entry["seeds"].as_array_mut().ok_or("E_BINDING: actual retained skin seed authority")?{b.charge(16,c)?;remap(seed)?;}
        }
    }
    Ok(())
}
fn orient(parent:[Point;3],child:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for encoded in [false,true]{
        let cast=|p:Point|if encoded{f32d(p)}else{p};
        let parent=parent.map(cast);let child=child.map(cast);let mut accepted=false;
        for axis in 0..3{
            let project=|p:Point|[p[(axis+1)%3],p[(axis+2)%3]];
            let sign=orientation_2d(parent.map(project),b,c)?;
            if sign==Ordering::Equal{continue;}
            if orientation_2d(child.map(project),b,c)?!=sign{return Err("E_TOPOLOGY: trim replacement changes oriented parent surface".into());}
            accepted=true;break;
        }
        if !accepted{return Err("E_TOPOLOGY: actual trimmed parent facet is degenerate".into());}
    }
    Ok(())
}
fn ordered_paths(edges:&[[u64;2]],b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut next=BTreeMap::new();let mut previous=BTreeSet::new();
    for &e in edges{
        b.charge(48,c)?;
        if e[0]==e[1]||next.insert(e[0],e[1]).is_some()||!previous.insert(e[1]){
            return Err("E_TOPOLOGY: trim cut cannot produce repeated or branching native paths".into());
        }
    }
    let mut visited=BTreeSet::new();let mut out=Vec::new();
    for root in next.keys().copied().filter(|v|!previous.contains(v)).chain(next.keys().copied()){
        if visited.contains(&root){continue;}
        let mut current=root;let mut path=vec![root];let mut closed=false;
        while let Some(&v)=next.get(&current){
            b.charge(16,c)?;
            if !visited.insert(current){return Err("E_TOPOLOGY: computed cut paths merge".into());}
            path.push(v);current=v;
            if current==root{closed=true;break;}
        }
        if path.len()<2||closed&&path.len()<4{return Err("E_TOPOLOGY: malformed actual native cut contour".into());}
        out.push(json!({"closed":closed,"topologyVerticesInOrder":path,"capCreated":false}));
    }
    if visited.len()!=edges.len(){return Err("E_INVARIANT: incomplete independently ordered cut edges".into());}
    Ok(out)
}

pub(super) fn apply(source:&Value,scope:&Value,requirements:&Value,rig:&Value,rig_fit_policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    apply_internal(source,scope,requirements,rig,rig_fit_policy,true,b,c)
}
fn apply_internal(source:&Value,scope:&Value,requirements:&Value,rig:&Value,rig_fit_policy:&Value,require_final_topology:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    let cut=&scope["halfspace"];let name=id(cut,"component")?;
    let regions=rows(scope,"regions")?;
    if source["lengthUnit"]!="m"||cut["coordinateFrame"]!="component-local-metric"||regions.len()!=1||regions[0]["component"]!=name{
        return Err("E_SCOPE: exact trim needs one explicitly selected metric native component".into());
    }
    let plane=Plane::parse(cut)?;
    let normal_policy=normal_preservation::allowed(cut)?;
    if normal_policy.is_some()&&!require_final_topology{
        return Err("E_CAPABILITY: composite trim requires an independently enrolled per-stage smooth normal history".into());
    }
    let retained_side=match cut["keep"].as_str(){Some("below")=>Ordering::Less,Some("above")=>Ordering::Greater,
        _=>return Err("E_TYPE: exact chosen half-space side".into())};
    let band=finite(&cut["ambiguityBandMetres"])?;
    if band<0.{return Err("E_UNIDENTIFIED: trim needs a nonnegative metric ambiguity band".into());}
    let cap=cut.get("cap").filter(|v|!v.is_null()).map(|v|plane_cap::Scope::parse(v,source)).transpose()?;
    let max_new=count(&scope["maximumInsertedVertices"])?;
    let mut faces_authorized=BTreeSet::new();
    for index in rows(cut,"affectedFaces")?{
        b.charge(10,c)?;b.reserve(64)?;
        if !faces_authorized.insert(count(index)?){return Err("E_SCOPE: repeated authorized trim face index".into());}
    }
    let mut authorized_roles=BTreeSet::new();
    for label in rows(&regions[0],"faceLabels")?{
        b.charge(10,c)?;
        let label=label.as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact trim face role")?;
        if !authorized_roles.insert(label){return Err("E_SCOPE: repeated authorized trim role".into());}
    }
    if max_new==0||faces_authorized.is_empty()||authorized_roles.is_empty(){return Err("E_SCOPE: explicit trim vertices, faces, and face roles required".into());}
    let mut target=None;
    for (i,p) in rows(source,"components")?.iter().enumerate(){
        b.charge(4,c)?;
        if p["id"]==name&&target.replace((i,p)).is_some(){return Err("E_INTEGRITY: ambiguous trim component".into());}
    }
    let (pi,part)=target.ok_or("E_SCOPE: actual component for trim is absent")?;
    for (v,keys) in [(source,&["timeline","animations","motion","poseChannels","semanticBindings"][..]),
        (part,&["morphTargets","morph_targets","morphWeights","morph_weights","poses","poseChannels","poseSamples","vertexDeltas","semanticBindings",
            "finalWorldDeformation","mechanicalTrajectory","tangents","colors","texcoords","uvSets","vertexFaces"][..])]{
        for key in keys{
            if nonempty(&v[*key]){return Err("E_CAPABILITY: exact trim does not approximate a retained dynamic, indexed or extended attribute field".into());}
        }
    }
    let positions=rows(part,"vertices")?;let n=positions.len();let source_faces=rows(part,"triangles")?;
    let topology=rows(part,"topologyVertices")?;let actual_topology=rows(part,"topologyFaces")?;let uv_ids=rows(part,"uvVertices")?;
    let normals=rows(part,"normals")?;let uvs=rows(part,"uv")?;let origins=rows(part,"sourceVertexWeights")?;
    let labels=rows(part,"faceLabels")?;let face_sources=rows(part,"sourceFaces")?;
    if [topology,uv_ids,normals,uvs,origins].iter().any(|v|v.len()!=n)
        ||[actual_topology,labels,face_sources].iter().any(|v|v.len()!=source_faces.len()){
        return Err("E_INTEGRITY: exact native mesh, atlas and source provenance incidence required".into());
    }
    if part.get("faces").is_some_and(|v|v!=&part["triangles"]){return Err("E_INTEGRITY: competing original native triangle aliases".into());}
    let workspace=u64::try_from(n)?.checked_mul(384)
        .and_then(|v|v.checked_add(u64::try_from(source_faces.len()).ok()?.checked_mul(4096)?))
        .and_then(|v|v.checked_add(u64::try_from(max_new).ok()?.checked_mul(4096)?)).ok_or("E_LIMIT: actual admitted trim workspaces")?;
    b.reserve(workspace)?;
    let skinned=nonempty(&part["weights"])||nonempty(&part["joint_indices"]);
    let attachment=cap_skin(&cut["cap"],b,c)?;
    if cap.is_some()&&(skinned!=attachment.is_some()){
        return Err("E_CAPABILITY: an articulated trim cap needs an explicit attachment on the whole actual cut seam".into());
    }
    if skinned&&(rows(part,"weights")?.len()!=n||rows(part,"joint_indices")?.len()!=n){
        return Err("E_EVIDENCE: complete exact original skin rows".into());
    }
    let rig_bytes=crate::native_program::value_bytes(rig,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(rig_bytes.checked_mul(3).ok_or("E_LIMIT: retained editable rig lineage scratch")?)?;
    let mut revised_rig=rig.clone();
    if !rig.is_object(){return Err("E_SCOPE: exact prior rig scope must be retained".into());}
    let joints=rows(source,"joints")?;
    let joint_count=joints.len();
    if let Some(attachment)=&attachment{
        attachment.bind(joints)?;
        if matches!(attachment,CapSkin::Weighted{..}){
            let live=b.live_bytes;
            let posed=admitted_cap_pose_bank(rig,b,c);
            b.live_bytes=live;
            posed?;
        }
    }
    if joint_count>0{
        let mut found=false;
        for row in rows(rig,"components")?{
            if row["component"]!=name{continue;}
            if found{return Err("E_SCOPE: one actual rig applicability row per trim component".into());}
            if skinned&&row["mode"]!="articulated"||!skinned&&row["mode"]!="rigid-independent"{
                return Err("E_SCOPE: native rig applicability conflicts with actual local surface".into());
            }
            found=true;
        }
        if !found{return Err("E_SCOPE: selected component has no actual retained rig applicability".into());}
    }else if skinned{return Err("E_EVIDENCE: actual trim rig palette is absent".into());}
    // Prior rig catalog and independently acquired pose bank are shared as-is.
    // The existing ordinary E03 gates recheck the new actual skin and geometry.
    let mut points=Vec::new();let mut decoded_uv=Vec::new();let mut topology_ids=Vec::new();let mut native_uv=Vec::new();let mut keep=Vec::new();
    for i in 0..n{
        b.charge(64,c)?;
        let p=vector::<3>(&positions[i])?;
        let (native,ambiguous)=plane.side(p,band,b,c)?;
        let (encoded,encoded_ambiguous)=plane.side(f32d(p),band,b,c)?;
        if ambiguous||encoded_ambiguous||native!=encoded{
            return Err("E_UNIDENTIFIED: a native or encoded endpoint lies within or disagrees across the authorized trim ambiguity band".into());
        }
        points.push(p);decoded_uv.push(vector::<2>(&uvs[i])?);
        keep.push(native==retained_side);topology_ids.push(uid(&topology[i])?);native_uv.push(uid(&uv_ids[i])?);
    }
    let mut new_top=topology_ids.iter().copied().max().and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: fresh native cut topology identity")?;
    let mut new_uv=native_uv.iter().copied().max().and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: fresh native cut texture identity")?;
    let mut retained_source_requirement=None;
    for (i,row) in rows(requirements,"components")?.iter().enumerate(){
        if row["component"]==name&&retained_source_requirement.replace((i,row)).is_some(){
            return Err("E_INTEGRITY: ambiguous pinned original trim requirements".into());
        }
    }
    let (requirement_index,prior)=retained_source_requirement.ok_or("E_SCOPE: actual pinned original feature scope")?;
    let mut protected=BTreeSet::new();
    for vertex in rows(prior,"protectedVertices")?{protected.insert(uid(vertex)?);}
    if let Some(fields)=part.get("surfaceFeatures"){
        let mut removed=BTreeSet::new();
        for (i,&id) in topology_ids.iter().enumerate(){if !keep[i]{removed.insert(id);}}
        for edge in fields.as_array().ok_or("E_INTEGRITY: actual existing surface features")?{
            b.charge(8,c)?;
            if rows(edge,"vertices")?.iter().any(|v|v.as_u64().is_none_or(|id|removed.contains(&id))){
                return Err("E_SCOPE: trim cannot remove existing protected topological feature endpoints".into());
            }
        }
    }
    let optional_face=|key:&str|->Result<Option<&[Value]>>{
        part.get(key).filter(|v|!v.is_null()).map(|v|v.as_array().filter(|v|v.len()==source_faces.len())
            .map(Vec::as_slice).ok_or_else(||"E_INTEGRITY: complete retained material/owner incidence".into())).transpose()
    };
    let material=optional_face("faceMaterials")?;let ownership=optional_face("faceOwnership")?;
    let mut cut_vertices=BTreeMap::<[usize;2],usize>::new();
    let mut cut_topology=BTreeMap::<Edge,(u64,Point,Value,Option<BTreeMap<u64,f64>>)>::new();
    let mut cut_uv=BTreeMap::<Edge,(u64,[f64;2])>::new();
    let mut replacement=part.clone();
    let mut output_faces=Vec::<[usize;3]>::new();let mut output_labels=Vec::new();let mut output_lineage=Vec::new();let mut output_materials=Vec::new();let mut output_owners=Vec::new();
    let mut original=Vec::new();let mut output_charts=Vec::new();let mut observed_faces=BTreeSet::new();let mut observed_roles=BTreeSet::new();
    let mut directed_cut=Vec::<[u64;2]>::new();let mut retained_receipts=Vec::new();let mut removed=Vec::new();let mut child_receipts=Vec::new();
    let mut boundary_sources=BTreeMap::<u64,BTreeSet<u64>>::new();
    let mut expected_first=0usize;
    for chart in rows(part,"uvCharts")?{
        b.charge(8,c)?;
        let first=count(&chart["firstFace"])?;let extent=count(&chart["faceCount"])?;
        let last=first.checked_add(extent).filter(|v|*v<=source_faces.len()&&extent>0&&first==expected_first).ok_or("E_INTEGRITY: exact prior UV chart partition")?;
        expected_first=last;
        let old_chart=rows(chart,"sourceFaces")?;
        if old_chart.len()!=extent{return Err("E_INTEGRITY: complete chart source provenance".into());}
        let new_first=output_faces.len();let mut chart_sources=Vec::new();
        for fi in first..last{
            b.charge(64,c)?;
            let row=source_faces[fi].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual prior trim triangle")?;
            let tri=[vertex(&row[0],n)?,vertex(&row[1],n)?,vertex(&row[2],n)?];
            let topology_face=tri.map(|i|topology_ids[i]);
            if actual_topology[fi]!=json!(topology_face){return Err("E_INTEGRITY: actual prior trim topology mismatch".into());}
            original.push(topology_face);
            let kept=tri.iter().filter(|&&i|keep[i]).count();
            if kept!=3{
                let label=labels[fi].as_str().ok_or("E_TYPE: actual trimmed face role")?;
                if !faces_authorized.contains(&fi)||!authorized_roles.contains(label){
                    return Err("E_SCOPE: every actual face removed or crossed by the trim must be explicitly selected".into());
                }
                observed_faces.insert(fi);observed_roles.insert(label);
                for i in 0..3{
                    let a=tri[i];let z=tri[(i+1)%3];
                    if !keep[a]||!keep[z]{topology_edit::protect_feature_edge(part,name,a,z,requirements,b,c)?;}
                }
            }
            let start=output_faces.len();
            if kept==0{removed.push(fi);continue;}
            if kept==3{
                output_faces.push(tri);retained_receipts.push([fi,start]);
            }else{
                let mut clip=Vec::new();let mut intersections=0usize;
                for i in 0..3{
                    let a=tri[i];let z=tri[(i+1)%3];
                    if keep[a]{clip.push((a,false));}
                    if keep[a]==keep[z]{continue;}
                    intersections+=1;
                    let pair=if topology_ids[a]<topology_ids[z]{[a,z]}else{[z,a]};
                    let render=if let Some(&v)=cut_vertices.get(&pair){v}else{
                        if cut_vertices.len()>=max_new{return Err("E_LIMIT: exact trim exceeds admitted render seam vertices".into());}
                        let [a,z]=pair;
                        let p=points[a];let q=points[z];
                        let (x,w)=plane.crossing(p,q,b,c)?;
                        let source_ancestry=ancestry(&origins[a],&origins[z],w,b,c)?;
                        let e=edge(topology_ids[a],topology_ids[z]);
                        let skin=if skinned{
                            let u=normalized_skin(part,a,joint_count,b,c)?;
                            let v=normalized_skin(part,z,joint_count,b,c)?;
                            if u!=v{return Err("E_CAPABILITY: trim crossing edge has incompatible posed influence fields".into());}
                            if attachment.as_ref().is_some_and(|binding|!binding.admit(&u)){
                                return Err("E_SCOPE: actual trim seam uses joints outside the authorized cap binding".into());
                            }
                            Some(u)
                        }else{None};
                        let top=if let Some((id,old,origins,previous_skin))=cut_topology.get(&e){
                            if *old!=x||*origins!=source_ancestry||previous_skin!=&skin{
                                return Err("E_INTEGRITY: atlas aliases disagree on the actual native cut point, source ancestry or skin".into());
                            }
                            *id
                        }else{
                            let id=new_top;new_top=new_top.checked_add(1).ok_or("E_LIMIT: new actual trim topology")?;
                            cut_topology.insert(e,(id,x,source_ancestry.clone(),skin.clone()));id
                        };
                        let [u,v]=[decoded_uv[a],decoded_uv[z]];
                        let x_uv=interpolation([u[0],u[1],0.],[v[0],v[1],0.],w,None,b,c)?;
                        let x_uv=[x_uv[0],x_uv[1]];
                        let uv_pair=[native_uv[a],native_uv[z]];
                        let uv=if let Some((id,old))=cut_uv.get(&uv_pair){
                            if *old!=x_uv{return Err("E_INTEGRITY: one retained UV edge yields differing trim coordinates".into());}
                            *id
                        }else{
                            let id=new_uv;new_uv=new_uv.checked_add(1).ok_or("E_LIMIT: new actual trim UV identity")?;
                            cut_uv.insert(uv_pair,(id,x_uv));id
                        };
                        let a_normal=vector::<3>(&normals[a])?;let z_normal=vector::<3>(&normals[z])?;
                        let new_normal=if a_normal==z_normal{normals[a].clone()}
                            else if normal_policy.is_some(){json!(normal_preservation::interpolated([a_normal,z_normal],w)?)}
                            else{return Err("E_CAPABILITY: differing endpoint normal frames need an explicitly authorized bounded preservation law".into());};
                        if let Some(skin)=skin{
                            replacement["joint_indices"].as_array_mut().ok_or("E_EVIDENCE: editable exact joints")?.push(json!(skin.keys().collect::<Vec<_>>()));
                            replacement["weights"].as_array_mut().ok_or("E_EVIDENCE: editable exact skin")?.push(json!(skin.values().collect::<Vec<_>>()));
                        }
                        let v=points.len();
                        points.push(x);decoded_uv.push(x_uv);topology_ids.push(top);native_uv.push(uv);keep.push(true);
                        for (key,value) in [("vertices",json!(x)),("uv",json!(x_uv)),("normals",new_normal),
                            ("topologyVertices",json!(top)),("uvVertices",json!(uv)),("sourceVertexWeights",source_ancestry)]{
                            replacement[key].as_array_mut().ok_or("E_INTEGRITY: editable retained trim array")?.push(value);
                        }
                        cut_vertices.insert(pair,v);v
                    };
                    clip.push((render,true));
                }
                if intersections!=2||!(3..=4).contains(&clip.len()){return Err("E_INVARIANT: actual half-space triangle clip incidence".into());}
                let mut seam_count=0usize;
                for i in 0..clip.len(){
                    let a=clip[i];let z=clip[(i+1)%clip.len()];
                    if a.1&&z.1{
                        let ids=[topology_ids[a.0],topology_ids[z.0]];
                        directed_cut.push(ids);seam_count+=1;
                        if cap.is_some(){
                            let lineage=face_sources[fi].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact clipped-face ancestry for constructed solid closure")?;
                            for id in ids{
                                b.reserve(64)?;
                                let set=boundary_sources.entry(id).or_default();
                                for parent in lineage{b.charge(6,c)?;if set.insert(uid(parent)?){b.reserve(64)?;}}
                            }
                        }
                    }
                }
                if seam_count!=1{return Err("E_INVARIANT: each crossed face contributes exactly one actual cut edge".into());}
                for corner in 1..clip.len()-1{
                    let child=[clip[0].0,clip[corner].0,clip[corner+1].0];
                    orient(tri.map(|i|points[i]),child.map(|i|points[i]),b,c)?;
                    let uv_parent=tri.map(|i|decoded_uv[i]);let uv_child=child.map(|i|decoded_uv[i]);
                    let uv_sign=orientation_2d(uv_parent,b,c)?;
                    let uv_cast=|p:[f64;2]|p.map(|x|f64::from(x as f32));
                    if uv_sign==Ordering::Equal||orientation_2d(uv_child,b,c)?!=uv_sign
                        ||orientation_2d(uv_parent.map(uv_cast),b,c)?!=uv_sign||orientation_2d(uv_child.map(uv_cast),b,c)?!=uv_sign{
                        return Err("E_UV: trim must preserve actual source and encoded atlas orientation".into());
                    }
                    output_faces.push(child);
                }
                child_receipts.push(json!({"sourceFace":fi,"derivedFaces":(start..output_faces.len()).collect::<Vec<_>>()}));
            }
            for _ in start..output_faces.len(){
                output_labels.push(labels[fi].clone());output_lineage.push(face_sources[fi].clone());chart_sources.push(old_chart[fi-first].clone());
                if let Some(material)=material{output_materials.push(material[fi].clone());}
                else if cap.is_some(){output_materials.push(part["material"].clone());}
                if let Some(ownership)=ownership{output_owners.push(ownership[fi].clone());}
            }
        }
        let count=output_faces.len()-new_first;
        if count>0{
            let mut retained_chart=chart.clone();retained_chart["firstFace"]=json!(new_first);retained_chart["faceCount"]=json!(count);
            retained_chart["sourceFaces"]=Value::Array(chart_sources);output_charts.push(retained_chart);
        }
    }
    let shell_exclusion=directed_cut.is_empty()&&!require_final_topology&&cap.is_some()&&cut_vertices.is_empty()
        &&!removed.is_empty()&&!output_faces.is_empty()&&child_receipts.is_empty();
    if expected_first!=source_faces.len()||observed_faces!=faces_authorized||observed_roles!=authorized_roles
        ||(directed_cut.is_empty()&&!shell_exclusion){
        return Err("E_SCOPE: actual topology and complete closed scope do not establish an expressly selected half-space trim".into());
    }
    let mut final_topology=output_faces.iter().map(|tri|tri.map(|i|topology_ids[i])).collect::<Vec<_>>();
    let original_edges=boundary_weld::incidence(&original,b,c)?;
    let side_edges=boundary_weld::incidence(&final_topology,b,c)?;
    let (before,_)=boundary_weld::topology_numbers(&original_edges,original.len(),b,c)?;
    // Trace an exactly ordered path only from independently re-enumerated
    // exposed edges in the output, not merely from construction requests.
    let cut_ids=cut_topology.values().map(|(i,_,_,_)|*i).collect::<BTreeSet<_>>();
    let mut actual_cut=Vec::new();
    for (&e,rows) in &side_edges{
        b.charge(12,c)?;
        if cut_ids.contains(&e[0])&&cut_ids.contains(&e[1]){
            if rows.len()!=1{return Err("E_TOPOLOGY: new trim-plane edge was filled or capped".into());}
            actual_cut.push(if rows[0].1{e}else{[e[1],e[0]]});
        }
    }
    actual_cut.sort_unstable();directed_cut.sort_unstable();
    if actual_cut!=directed_cut{return Err("E_INVARIANT: independently enumerated oriented trim edges differ from the actual clip".into());}
    let mut paths=ordered_paths(&actual_cut,b,c)?;
    let mut cap_receipt=Value::Null;
    let mut cap_vertices=0;
    let mut corrective_fields=BTreeMap::<usize,Vec<Point>>::new();
    let after=if shell_exclusion{
        let (actual,_)=boundary_weld::topology_numbers(&side_edges,final_topology.len(),b,c)?;
        // Both independently enumerated oriented boundaries must be
        // closed; no crossing triangle, seam or unsupported cap is saved.
        if before[0]<=actual[0]||actual[0]==0||before[1]!=0||actual[1]!=0||
            original_edges.values().chain(side_edges.values()).any(|entry|entry.len()!=2){
            return Err("E_TOPOLOGY: strict half-space exclusion did not isolate whole closed shells".into());
        }
        actual
    }else if let Some(cap)=&cap{
        if before[0]==0||before[1]!=0{
            return Err("E_SCOPE: cap requires originally closed native solids; open source surfaces remain open".into());
        }
        let base=points.len();
        let mut cap=plane_cap::construct(cap,&cut["cap"],part,plane,retained_side,&paths,&points,&topology_ids,&boundary_sources,
            output_faces.len(),new_uv,max_new.saturating_sub(cut_vertices.len()),b,c)?;
        let fit_request=&cut["cap"]["interiorDeformationFit"];
        if !fit_request.is_null(){
            if !require_final_topology{return Err("E_CAPABILITY: fitted interior requires one independently observed final trim stage".into());}
            let binding=attachment.as_ref().ok_or("E_SCOPE: cap interior deformation fit requires retained articulated authority")?;
            let pins=cap_fit::fit(fit_request,&cut["cap"],name,source,rig,rig_fit_policy,binding,b,c)?;
            if cap.vertices.len().checked_add(pins.len()).is_none_or(|n|n>max_new.saturating_sub(cut_vertices.len())){
                return Err("E_LIMIT: fitted cap interior exceeds actual authorized insertion budget".into());
            }
            plane_cap::refine(&mut cap,pins,plane,retained_side,new_top,new_uv,b,c)?;
        }
        cap_vertices=cap.vertices.len();
        for row in &cap.vertices{
            b.charge(24,c)?;
            let p=vector::<3>(&row["point"])?;let uv=vector::<2>(&row["uv"])?;
            let topo=uid(&row["topology"])?;let uv_id=uid(&row["uvId"])?;
            let (provenance,skin)=if row["fitSkin"].is_null(){
                let reference=count(&row["renderSource"])?;
                let provenance=rows(&replacement,"sourceVertexWeights")?.get(reference)
                    .ok_or("E_BINDING: original cut-edge provenance for constructed cap vertex")?.clone();
                let skin=if let Some(binding)=&attachment{
                    let live=b.live_bytes;
                    let skin=normalized_skin(&replacement,reference,joint_count,b,c)?;
                    if !binding.admit(&skin){return Err("E_SCOPE: actual new cap vertex has out-of-scope skin influences".into());}
                    let pair=(json!(skin.keys().collect::<Vec<_>>()),json!(skin.values().collect::<Vec<_>>()));
                    drop(skin);b.live_bytes=live;Some(pair)
                }else{None};
                (provenance,skin)
            }else{
                let refs=row["ancestrySources"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: fitted cap ancestry sources")?;
                let weights=vector::<3>(&row["ancestryWeights"])?;
                let origins=rows(&replacement,"sourceVertexWeights")?;
                let mut coefficients=BTreeMap::<u64,[f64;3]>::new();
                for (i,index) in refs.iter().enumerate(){
                    let terms=origins.get(count(index)?).and_then(Value::as_array).ok_or("E_BINDING: original clipped boundary ancestry")?;
                    for pair in terms{
                        b.charge(16,c)?;b.reserve(96)?;
                        let original=uid(&pair[0])?;
                        coefficients.entry(original).or_default()[i]=finite(&pair[1])?;
                    }
                }
                let mut provenance=Vec::new();
                for (id,values) in coefficients{
                    let weight=(0..3).map(|i|weights[i]*values[i]).sum();
                    if !exact_barycentric_point([weight,0.,0.],values.map(|v|[v,0.,0.]),weights,b,c)?{
                        return Err("E_UNIDENTIFIED: actual fitted cap ancestry cannot be represented exactly".into());
                    }
                    if weight>0.{provenance.push(json!([id,weight]));}
                }
                (json!(provenance),Some((row["fitSkin"]["jointIndices"].clone(),row["fitSkin"]["weights"].clone())))
            };
            if let Some((indices,weights))=skin{
                replacement["joint_indices"].as_array_mut().ok_or("E_BINDING: editable cap joint vertices")?.push(indices);
                replacement["weights"].as_array_mut().ok_or("E_BINDING: editable cap skin vertices")?.push(weights);
            }
            for (key,value) in [("vertices",row["point"].clone()),("uv",row["uv"].clone()),("normals",row["normal"].clone()),
                ("topologyVertices",row["topology"].clone()),("uvVertices",row["uvId"].clone()),("sourceVertexWeights",provenance)]{
                replacement[key].as_array_mut().ok_or("E_INTEGRITY: editable retained cap array")?.push(value);
            }
            if let Some(deltas)=row["correctiveBindDeltasMetres"].as_array().filter(|v|!v.is_empty()){
                b.reserve(u64::try_from(deltas.len())?*64+96)?;
                let deltas=deltas.iter().map(vector::<3>).collect::<Result<Vec<_>>>()?;
                corrective_fields.insert(points.len(),deltas);
            }
            points.push(p);decoded_uv.push(uv);topology_ids.push(topo);native_uv.push(uv_id);keep.push(true);
        }
        for f in cap.faces{
            let face=f.map(|i|base+i);
            final_topology.push(face.map(|i|topology_ids[i]));output_faces.push(face);
            output_materials.push(cap.material.clone());
            if let Some(owner)=cap.ownership.as_ref(){output_owners.push(owner.clone());}
        }
        output_labels.extend(cap.labels);output_lineage.extend(cap.provenance);output_charts.push(cap.chart);
        let full_edges=boundary_weld::incidence(&final_topology,b,c)?;
        let (actual,_)=boundary_weld::topology_numbers(&full_edges,final_topology.len(),b,c)?;
        if actual[0]==0||actual[1]!=0||full_edges.values().any(|entry|entry.len()!=2){
            return Err("E_TOPOLOGY: independently enumerated oriented solid boundary did not close the declared cap".into());
        }
        for path in &mut paths{path["capCreated"]=json!(true);}
        cap_receipt=cap.receipt;
        match attachment.as_ref(){
            Some(CapSkin::Single{..})=>cap_receipt["actualRigidJointAttachment"]=cut["cap"]["rigAttachment"].clone(),
            Some(CapSkin::Weighted{..})=>cap_receipt["actualMeasuredBoundarySkinAttachment"]=json!({
                "authority":cut["cap"]["rigAttachment"],"poseBank":rig["poses"].as_array().map_or(0,Vec::len),
                "scope":"original seam weights assigned to cap material points; held-out pose geometry rechecked by the native rig gate",
                "universalDeformationClaimed":false}),
            None=>{}
        }
        actual
    }else{boundary_weld::topology_numbers(&side_edges,final_topology.len(),b,c)?.0};
    let mut updated_requirement=requirements.clone();
    for (i,key) in ["connectedComponents","boundaryLoops","genusSum"].into_iter().enumerate(){
        if (!prior[key].is_null()||i==0)&&prior[key].as_u64()!=Some(u64::try_from(before[i])?){
            return Err("E_INTEGRITY: actual prior topology differs from pinned accepted source".into());
        }
        if require_final_topology&&cut["expectedResultTopology"][key].as_u64()!=Some(u64::try_from(after[i])?){
            return Err("E_SCOPE: actual trim topology differs from explicitly authorized result".into());
        }
        updated_requirement["components"][requirement_index][key]=json!(after[i]);
    }
    let used=output_faces.iter().flat_map(|v|v.iter().copied()).collect::<BTreeSet<_>>();
    let mut prior_to_output=Vec::new();
    let mut new_index=BTreeMap::new();
    for (index,&v) in used.iter().enumerate(){
        b.charge(24,c)?;
        let native=plane.side(points[v],0.,b,c)?.0;
        let conventional=plane.side(f32d(points[v]),0.,b,c)?.0;
        if !keep[v]||[native,conventional].into_iter().any(|side|side!=retained_side&&side!=Ordering::Equal)
            ||v>=n&&(native!=Ordering::Equal||conventional!=Ordering::Equal){
            return Err("E_INVARIANT: a retained triangle crossed or did not close at its actual trim plane".into());
        }
        new_index.insert(v,index);if v<n{prior_to_output.push([v,index]);}
    }
    for (v,row) in origins.iter().enumerate(){
        if used.contains(&v){continue;}
        for term in row.as_array().ok_or("E_INTEGRITY: actual removed source-vertex ancestry")?{
            b.charge(8,c)?;
            if term[1].as_f64().is_some_and(|w|w>0.)&&protected.contains(&uid(&term[0])?){
                return Err("E_SCOPE: trim removes provenance supporting a protected original vertex".into());
            }
        }
    }
    for key in ["vertices","uv","normals","topologyVertices","uvVertices","sourceVertexWeights","weights","joint_indices"]{
        if !nonempty(&replacement[key]){continue;}
        let rows=rows(&replacement,key)?;
        replacement[key]=json!(used.iter().map(|&i|&rows[i]).collect::<Vec<_>>());
    }
    remap_rig(&mut revised_rig,name,part,&replacement,&new_index,&used,b,c)?;
    replacement["triangles"]=json!(output_faces.iter().map(|f|(*f).map(|i|new_index[&i])).collect::<Vec<_>>());
    if part.get("faces").is_some(){replacement["faces"]=replacement["triangles"].clone();}
    replacement["topologyFaces"]=json!(final_topology);
    replacement["faceLabels"]=Value::Array(output_labels);replacement["sourceFaces"]=Value::Array(output_lineage);replacement["uvCharts"]=Value::Array(output_charts);
    if material.is_some()||cap.is_some(){replacement["faceMaterials"]=Value::Array(output_materials);}
    if ownership.is_some(){replacement["faceOwnership"]=Value::Array(output_owners);}
    let corrective_fit=&cut["cap"]["interiorDeformationFit"];
    let mut corrective_timeline=Value::Null;
    if corrective_fit["schema"]==crate::owned_skin::cap_corrective::FIT_SCHEMA{
        let basis=crate::owned_skin::cap_corrective::drivers(corrective_fit,rows(source,"joints")?,b,c)?;
        let anchors=rows(corrective_fit,"anchors")?;
        if corrective_fields.len()!=anchors.len()||corrective_fields.values().any(|d|d.len()!=basis.len())
            ||corrective_fields.keys().any(|i|!used.contains(i)){
            return Err("E_BINDING: all actual fitted corrective material vertices must survive the final cap".into());
        }
        b.reserve(u64::try_from(used.len())?.checked_mul(u64::try_from(basis.len())?*256+64)
            .ok_or("E_LIMIT: retained conventional cap corrective morph fields")?)?;
        let mut morphs=Vec::new();
        for k in 0..basis.len(){
            let mut positions=Vec::new();positions.try_reserve_exact(used.len())?;
            for i in &used{b.charge(32,c)?;positions.push(corrective_fields.get(i).map_or([0.;3],|v|v[k]));}
            morphs.push(json!({"positions":positions}));
        }
        replacement["morphTargets"]=json!(morphs);replacement["morphWeights"]=json!(vec![0.;basis.len()]);
        replacement["capCorrective"]=crate::owned_skin::cap_corrective::envelope(corrective_fit,&cut["cap"]["faceLabel"]);
        b.with_live_scope(|b|->Result<()>{
            let field=crate::owned_skin::cap_corrective::Field::read(&replacement,rows(source,"joints")?,
                rows(&replacement,"faceLabels")?,b,c)?;
            if field.is_none(){return Err("E_INVARIANT: actual native corrective field omitted".into());}Ok(())
        })?;
        corrective_timeline=crate::owned_skin::cap_corrective::timeline(&replacement["capCorrective"],&replacement["id"],
            rows(source,"joints")?,rows(rig,"poses")?,b,c)?;
    }else if !corrective_fields.is_empty(){return Err("E_SCOPE: actual corrective fields require their signed acquisition profile".into());}
    let mut normal_witness=Value::Null;
    if normal_policy.is_some(){
        let flat=rows(&replacement,"triangles")?.iter().flat_map(|f|f.as_array().into_iter().flatten().cloned()).collect::<Vec<_>>();
        let observed=normal_preservation::observe(part,&replacement,cut,&child_receipts,rows(&replacement,"vertices")?,
            rows(&replacement,"normals")?,&flat,false,b,c)?;
        let bytes=crate::native_program::value_bytes(part,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(bytes,c)?;
        let digest=crate::operative::digest("E03-retained-before-normal-trim/v1",part)?;
        normal_witness=json!({"schema":"asterion.native-trim-normal-witness/1","originalComponentSha256":digest,
            "component":name,"actualClippedSideTriangles":child_receipts,"sourceBound":observed});
    }
    let mut result=source.clone();result["components"][pi]=replacement;
    if !corrective_timeline.is_null(){
        result["timeline"]=corrective_timeline;
        if !result["extras"].is_null()&&!result["extras"].is_object(){return Err("E_TYPE: actual native corrective extras".into());}
        result["extras"]["asterionCapCorrective"]=result["components"][pi]["capCorrective"].clone();
    }
    if !result["extras"].is_null()&&!result["extras"].is_object(){return Err("E_TYPE: retained audit extras object".into());}
    result["extras"]["asterionSurfaceCorrespondence"]=json!({"schema":"asterion.editable-surface-correspondence/1","components":
        rows(&result,"components")?.iter().map(|p|json!({"id":p["id"],"topologyVertices":p["topologyVertices"],"uvVertices":p["uvVertices"],
            "sourceVertexWeights":p["sourceVertexWeights"],"sourceFaces":p["sourceFaces"],"charts":p["uvCharts"]})).collect::<Vec<_>>()});
    if !normal_witness.is_null(){result["extras"]["asterionSmoothTrimNormal"]=normal_witness.clone();}
    Ok(json!({"asset":result,"surfaceRequirements":updated_requirement,"rigRequirements":revised_rig,"changedVertices":0,"insertedVertices":cut_vertices.len()+cap_vertices,
        "normalPreservationWitness":normal_witness,
        "topologyChanges":[{"component":name,"operation":plane.operation(),"axis":cut["axis"],"keep":cut["keep"],"planeMetres":cut["planeMetres"],"nativePlane":plane.frame(),
            "ambiguousVerticesAdmitted":0,"retainedFacesBeforeAfter":retained_receipts,"retiredSourceFaces":removed,"clippedFaces":child_receipts,
            "retainedRenderIndicesBeforeAfter":prior_to_output,"cutPaths":paths,"originalTopology":before,"revisedTopology":after,"capCreated":cap.is_some()&&!shell_exclusion,
            "wholeClosedShellExclusion":shell_exclusion,"constructedCap":cap_receipt}],
        "untargetedState":"extant render coordinates, topology/UV identities and covering source evidence preserved","authority":"pinned-prior-native-surface"}))
}

pub(super) fn observe_decoded_cap_skin(cut:&Value,part:&Value,positions:&[Value],ids:&[Vec<usize>],weights:&[Vec<f64>],
    joints:&[Value],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let Some(binding)=cap_skin(&cut["cap"],b,c)?else{return Ok(());};
    let label=&cut["cap"]["faceLabel"];
    let labels=rows(part,"faceLabels")?;
    if !labels.iter().any(|v|v==label){return Ok(());}
    binding.bind(joints)?;
    let topology=rows(part,"topologyVertices")?;
    if ids.len()!=positions.len()||weights.len()!=positions.len()||topology.len()!=positions.len(){
        return Err("E_EXPORT: actual decoded cap attachment palette or vertex extent changed".into());
    }
    let plane=Plane::parse(cut)?;
    let mut incidence=BTreeMap::new();
    for (i,p) in positions.iter().enumerate(){
        b.charge(16,c)?;
        if plane.side(vector::<3>(p)?,0.,b,c)?.0!=Ordering::Equal{continue;}
        if ids[i].is_empty()||ids[i].len()!=weights[i].len(){return Err("E_EXPORT: actual reopened cap has incomplete joint rows".into());}
        let mut skin=BTreeMap::new();let mut sum=0.;
        for (&joint,&weight) in ids[i].iter().zip(&weights[i]){
            b.charge(12,c)?;b.reserve(64)?;
            if joint>=joints.len()||!(0.0..=1.0).contains(&weight)||weight==0.||skin.insert(joint as u64,weight).is_some(){
                return Err("E_EXPORT: actual decoded cap influence is invalid or duplicated".into());
            }
            sum+=weight;
        }
        if !binding.admit(&skin)||(sum-1.).abs()>2e-6{
            return Err("E_EXPORT: actual decoded cap or seam no longer uses the authorized joint partition".into());
        }
        let id=uid(&topology[i])?;
        if let Some(previous)=incidence.get(&id){
            if previous!=&skin{return Err("E_EXPORT: actual conventional material seam and attached cap use different skin laws".into());}
        }else{b.reserve(96)?;incidence.insert(id,skin);}
    }
    if incidence.len()<3{return Err("E_EXPORT: actual decoded articulated cap has no retained planar seam".into());}
    Ok(())
}

pub(super) fn observe_decoded_normal_preservation(cut:&Value,part:&Value,positions:&[Value],normals:&[Value],indices:&[Value],
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if normal_preservation::allowed(cut)?.is_none(){return Ok(None);}
    let witness=&cut["normalWitness"];
    let old=&cut["originalSurface"];
    if witness["schema"]!="asterion.native-trim-normal-witness/1"||witness["component"]!=part["id"]||old["id"]!=part["id"]{
        return Err("E_BINDING: independent smooth trim needs the original signed native surface".into());
    }
    let bytes=crate::native_program::value_bytes(old,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(bytes,c)?;
    if witness["originalComponentSha256"]!=crate::operative::digest("E03-retained-before-normal-trim/v1",old)?{
        return Err("E_BINDING: independently reopened smooth source does not match the retained geometry digest".into());
    }
    Ok(Some(normal_preservation::observe(old,part,cut,rows(witness,"actualClippedSideTriangles")?,positions,normals,indices,true,b,c)?))
}
/// Re-enumerate the cut from independently decoded positions and indices.
/// Native topology IDs identify duplicated render vertices across UV seams,
/// but no proposed path or solver receipt serves as an observation.
pub(super) fn verify_reopened(cut:&Value,component:&Value,positions:&[Value],indices:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let plane=Plane::parse(cut)?;
    let inside=match cut["keep"].as_str(){Some("below")=>Ordering::Less,Some("above")=>Ordering::Greater,
        _=>return Err("E_TYPE: exact final retained half-space".into())};
    if cut["coordinateFrame"]!="component-local-metric"||component["id"]!=cut["component"]||indices.len()%3!=0{
        return Err("E_BINDING: exact final decoded cut component and triangles".into());
    }
    let topology=rows(component,"topologyVertices")?;let native=rows(component,"vertices")?;
    if topology.len()!=positions.len()||topology.len()!=native.len(){return Err("E_BINDING: final cut vertex correspondence".into());}
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        b.reserve(u64::try_from(positions.len())?.checked_mul(64).and_then(|v|v.checked_add(u64::try_from(indices.len()).ok()?.checked_mul(144)?))
            .and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: decoded trim boundary workspace")?)?;
        let mut seam=Vec::new();seam.try_reserve_exact(positions.len())?;
        let mut on_plane=0usize;
        for (i,p) in positions.iter().enumerate(){
            b.charge(6,c)?;
            let side=plane.side(vector::<3>(p)?,0.,b,c)?.0;
            let source_side=plane.side(vector::<3>(&native[i])?,0.,b,c)?.0;
            if side!=source_side||side!=inside&&side!=Ordering::Equal{
                return Err("E_EXPORT: independent decoded cut vertex left its exact retained half-space or boundary".into());
            }
            if side==Ordering::Equal{on_plane+=1;}
            seam.push(side==Ordering::Equal);
        }
        let cap=cut.get("cap").filter(|v|!v.is_null());
        let cap_frame=cap.map(|_|plane_cap::outward(plane,inside)).transpose()?;
        let labels=rows(component,"faceLabels")?;
        if labels.len()!=indices.len()/3{return Err("E_BINDING: exact final decoded cut role correspondence".into());}
        let mut edges=BTreeMap::<Edge,[u64;2]>::new();
        let mut cap_faces=Vec::<[u64;3]>::new();
        for (face_index,row) in indices.chunks_exact(3).enumerate(){
            b.charge(12,c)?;
            let face=[vertex(&row[0],seam.len())?,vertex(&row[1],seam.len())?,vertex(&row[2],seam.len())?];
            if face.iter().all(|&id|seam[id]){
                let (_,axis,sign)=cap_frame.ok_or("E_EXPORT: unexpected side or cap filling an independently decoded cut boundary")?;
                let cap=cap.ok_or("E_BINDING: explicit solid cap authority")?;
                if labels[face_index]!=cap["faceLabel"]||component["faceMaterials"][face_index]!=cap["material"]{
                    return Err("E_EXPORT: actual decoded cap face lost its authorized role or material".into());
                }
                let points=[vector(&positions[face[0]])?,vector(&positions[face[1]])?,vector(&positions[face[2]])?];
                if orientation_2d(points.map(|v|plane_cap::project(v,axis,sign)),b,c)?!=Ordering::Greater{
                    return Err("E_EXPORT: actual decoded cap is degenerate or not outward".into());
                }
                cap_faces.push([uid(&topology[face[0]])?,uid(&topology[face[1]])?,uid(&topology[face[2]])?]);
                continue;
            }
            for i in 0..3{
                let [a,z]=[face[i],face[(i+1)%3]];
                if seam[a]&&seam[z]{
                    let [a,z]=[uid(&topology[a])?,uid(&topology[z])?];
                    if a==z||edges.insert(edge(a,z),[a,z]).is_some(){
                        return Err("E_EXPORT: decoded cut has duplicate, interior or collapsed side seam edges".into());
                    }
                }
            }
        }
        if edges.is_empty(){return Err("E_EXPORT: actual decoded cut has no side boundary".into());}
        let ordered=edges.values().copied().collect::<Vec<_>>();
        let mut paths=ordered_paths(&ordered,b,c)?;
        let mut cap_observation=Value::Null;
        if cap.is_some(){
            if cap_faces.is_empty()||paths.is_empty()||paths.iter().any(|path|path["closed"]!=true){
                return Err("E_EXPORT: actual reopened solid needs an outward planar section with complete closed seams".into());
            }
            let cap_edges=boundary_weld::incidence(&cap_faces,b,c)?;
            let (topology,_)=boundary_weld::topology_numbers(&cap_edges,cap_faces.len(),b,c)?;
            if topology[0]==0||topology[1]!=paths.len()||topology[2]!=0{
                return Err("E_EXPORT: actual reopened cap is not an oriented planar section with the exact seam topology".into());
            }
            let mut seam_count=0usize;
            for (&ids,uses) in &cap_edges{
                b.charge(12,c)?;
                if uses.len()==1{
                    let side=if uses[0].1{[ids[1],ids[0]]}else{ids};
                    if edges.get(&ids)!=Some(&side){
                        return Err("E_EXPORT: actual cap and clipped side do not share the exact opposite seam".into());
                    }
                    seam_count+=1;
                }else if edges.contains_key(&ids){
                    return Err("E_EXPORT: a capped solid seam was moved to the cap interior".into());
                }
            }
            if seam_count!=edges.len(){return Err("E_EXPORT: actual decoded cap omits part of the closed side seam".into());}
            for path in &mut paths{path["capCreated"]=json!(true);}
            cap_observation=json!({"state":if topology==[1,1,0]{"observed-outward-disk-closing-exact-side-seam"}
                else{"observed-outward-planar-section-closing-exact-side-seams"},
                "faces":cap_faces.len(),"boundaryEdges":seam_count,"connectedPlanarSections":topology[0],"sectionBoundaryLoops":topology[1]});
        }
        Ok(json!({"state":"observed-exact-retained-plane-boundary","nativePlane":plane.frame(),"observedCutVertices":on_plane,
            "sideBoundaryEdges":edges.len(),"exposedEdges":if cap.is_some(){0}else{edges.len()},
            "cutPaths":paths,"capCreated":cap.is_some(),"capVerification":cap_observation,"actualDecodedIndicesCompared":true}))

    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{
        let extent=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(extent.div_ceil(16)+1,c)?;b.reserve(extent)?;
    }
    result
}

#[cfg(test)]
mod tests{
    use super::*;
    fn request()->Value{
        json!({"source":{"lengthUnit":"m","joints":[{"id":"seam-root"}],"materials":[{"id":"outside"},{"id":"lining"}],"components":[{
                "id":"surface","vertices":[[-1,-1,0],[1,-1,0],[1,1,0],[-1,1,0]],"normals":[[0,0,1],[0,0,1],[0,0,1],[0,0,1]],
                "triangles":[[0,1,2],[0,2,3]],"topologyFaces":[[10,11,12],[10,12,13]],"topologyVertices":[10,11,12,13],
                "uvVertices":[0,1,2,3],"uv":[[0,0],[1,0],[1,1],[0,1]],"weights":[[1],[1],[1],[1]],"joint_indices":[[0],[0],[0],[0]],
                "sourceVertexWeights":[[[20,1]],[[21,1]],[[22,1]],[[23,1]]],
                "sourceFaces":[[50],[51]],"faceLabels":["outside","lining"],"faceMaterials":[0,1],
                "uvCharts":[{"firstFace":0,"faceCount":2,"sourceFaces":[100,101]}]}]},
            "scope":{"schema":"asterion.surface-correction/1","mode":"trim-halfspace","maximumInsertedVertices":3,
                "regions":[{"component":"surface","faceLabels":["outside","lining"]}],
                "halfspace":{"component":"surface","coordinateFrame":"component-local-metric","axis":"x","keep":"below","planeMetres":0.0,
                    "ambiguityBandMetres":0.001,"affectedFaces":[0,1],"expectedResultTopology":{"connectedComponents":1,"boundaryLoops":1,"genusSum":0}}},
            "proposal":null,"surfaceRequirements":{"components":[{"component":"surface","protectedVertices":[],"featureEdges":[],
                "connectedComponents":1,"boundaryLoops":1,"genusSum":0}]},
            "rigRequirements":{"components":[{"component":"surface","mode":"articulated","support":[],"seeds":[]}],"jointAnchors":[],"poses":[]}})
    }
    #[test]
    fn exact_affine_metric_trim_creates_ordered_open_cut_and_keeps_source_material_skin(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);let request=request();
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        let mesh=&reply["asset"]["components"][0];
        let proof=&reply["topologyChanges"][0];
        assert_eq!(proof["capCreated"],false);
        assert_eq!(proof["cutPaths"].as_array().unwrap().len(),1);
        assert_eq!(proof["cutPaths"][0]["closed"],false);
        assert_eq!(proof["cutPaths"][0]["topologyVerticesInOrder"].as_array().unwrap().len(),3);
        assert_eq!(mesh["vertices"].as_array().unwrap().len(),5);
        assert!(mesh["vertices"].as_array().unwrap().iter().all(|v|v[0].as_f64().unwrap()<=0.));
        assert_eq!(mesh["triangles"].as_array().unwrap().len(),3);
        assert_eq!(mesh["faceMaterials"],json!([0,1,1]));
        assert_eq!(mesh["sourceFaces"],json!([[50],[51],[51]]));
        assert_eq!(mesh["sourceVertexWeights"][2],json!([[20,0.5],[21,0.5]]));
        assert_eq!(mesh["uv"][2],json!([0.5,0.0]));assert_eq!(mesh["joint_indices"][2],json!([0]));
    }
    fn rigid_closed_cube()->Value{
        let points=[[-1,-1,-1],[1,-1,-1],[1,1,-1],[-1,1,-1],[-1,-1,1],[1,-1,1],[1,1,1],[-1,1,1]];
        let quads=[([0,3,2,1],[0,0,-1]),([4,5,6,7],[0,0,1]),([0,1,5,4],[0,-1,0]),
            ([3,7,6,2],[0,1,0]),([0,4,7,3],[-1,0,0]),([1,2,6,5],[1,0,0])];
        let (mut pts,mut normals,mut uv,mut ids,mut origins,mut topology_faces,mut triangles,mut charts)=
            (Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new(),Vec::new());
        for (i,(quad,normal)) in quads.into_iter().enumerate(){
            let u=i as f64/8.;
            let coordinates=[[u,0.],[u+0.125,0.],[u+0.125,0.125],[u,0.125]];
            let first=pts.len();let source=triangles.len();
            for (p,coordinate) in quad.into_iter().zip(coordinates){
                pts.push(points[p]);normals.push(normal);uv.push(coordinate);ids.push(p);origins.push([[p+20,1]]);
            }
            triangles.extend([[first,first+1,first+2],[first,first+2,first+3]]);
            topology_faces.extend([[quad[0],quad[1],quad[2]],[quad[0],quad[2],quad[3]]]);
            charts.push(json!({"firstFace":source,"faceCount":2,"sourceFaces":[source,source+1]}));
        }
        let count=triangles.len();
        json!({"source":{"lengthUnit":"m","joints":[],"materials":[{"id":"shell"},{"id":"cut"}],"components":[{
            "id":"surface","vertices":pts,"normals":normals,"triangles":triangles,"topologyFaces":topology_faces,"topologyVertices":ids,
            "sourceVertexWeights":origins,"uvVertices":(0..24).collect::<Vec<_>>(),"uv":uv,"uvCharts":charts,"joint_indices":[],"weights":[],
            "sourceFaces":(0..count).map(|i|[i]).collect::<Vec<_>>(),"faceLabels":vec!["shell";count],"material":0}]},
          "scope":{"schema":"asterion.surface-correction/1","mode":"trim-halfspace","maximumInsertedVertices":32,
            "regions":[{"component":"surface","faceLabels":["shell"]}],"halfspace":{
                "component":"surface","coordinateFrame":"component-local-metric","axis":"x","keep":"below","planeMetres":0.0,
                "ambiguityBandMetres":0.001,"affectedFaces":[0,1,2,3,4,5,6,7,10,11],
                "expectedResultTopology":{"connectedComponents":1,"boundaryLoops":0,"genusSum":0},
                "cap":{"schema":"asterion.constructed-metric-plane-cap/1","material":1,"faceLabel":"planar-cut",
                    "maximumBoundaryVertices":12,"uvRectangle":[[0.,0.5],[0.25,0.75]]}}},
          "proposal":null,"surfaceRequirements":{"components":[{"component":"surface","protectedVertices":[],"featureEdges":[],
            "connectedComponents":1,"boundaryLoops":0,"genusSum":0}]},"rigRequirements":{"components":[],"jointAnchors":[],"poses":[]}})
    }
    #[test]
    fn exact_trim_preserves_supported_smooth_normal_fields_under_an_independent_signed_bound(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<27);let mut request=request();
        let original=&mut request["source"]["components"][0];
        original["normals"]=json!([[0.,0.,1.],[0.,0.6,0.8],[0.,0.6,0.8],[0.,0.,1.]]);
        assert!(super::super::apply(&request,&mut b,&c).is_err());
        request["scope"]["halfspace"]["normalPreservation"]=json!({
            "schema":"asterion.native-trim-normal-preservation/1","maximumUnitVectorError":0.2});
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        let mesh=&reply["asset"]["components"][0];
        let mut cut=request["scope"]["halfspace"].clone();
        cut["normalWitness"]=reply["normalPreservationWitness"].clone();
        cut["originalSurface"]=request["source"]["components"][0].clone();
        let pos=rows(mesh,"vertices").unwrap().iter().map(|p|json!(f32d(vector::<3>(p).unwrap()))).collect::<Vec<_>>();
        let mut normals=rows(mesh,"normals").unwrap().iter().map(|a|json!(f32d(vector::<3>(a).unwrap()))).collect::<Vec<_>>();
        let indices=rows(mesh,"triangles").unwrap().iter().flat_map(|f|f.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let proof=observe_decoded_normal_preservation(&cut,mesh,&pos,&normals,&indices,&mut b,&c).unwrap().unwrap();
        assert_eq!(proof["decodedPortableSourceDomain"],true);
        assert!(proof["maximumContinuousUnitVectorErrorBound"].as_f64().unwrap()<0.2);
        let fringe=pos.iter().position(|v|v[0].as_f64()==Some(0.)).unwrap();
        normals[fringe]=json!([1.,0.,0.]);
        assert!(observe_decoded_normal_preservation(&cut,mesh,&pos,&normals,&indices,&mut b,&c).is_err());
        request["scope"]["halfspace"]["normalPreservation"]["maximumUnitVectorError"]=json!(0.02);
        assert!(super::super::apply(&request,&mut b,&c).is_err());
    }

    #[test]
    fn exact_solid_intersection_adds_authorized_outward_disk_and_rechecks_actual_decoded_faces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);let request=rigid_closed_cube();
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        let mesh=&reply["asset"]["components"][0];
        let cut=&request["scope"]["halfspace"];
        let operation=&reply["topologyChanges"][0];
        assert_eq!(operation["revisedTopology"],json!([1,0,0]));
        assert_eq!(operation["constructedCap"]["faces"],6);
        assert_eq!(operation["constructedCap"]["boundarySourcesAreObservedCapEvidence"],false);
        let decoded=rows(mesh,"vertices").unwrap().iter().map(|p|json!(f32d(vector::<3>(p).unwrap()))).collect::<Vec<_>>();
        let mut indices=rows(mesh,"triangles").unwrap().iter().flat_map(|v|v.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let check=verify_reopened(cut,mesh,&decoded,&indices,&mut b,&c).unwrap();
        assert_eq!(check["capVerification"]["boundaryEdges"],8);
        assert_eq!(check["exposedEdges"],0);
        let last=indices.len();indices.swap(last-1,last-2);
        assert!(verify_reopened(cut,mesh,&decoded,&indices,&mut b,&c).is_err());
    }
    #[test]
    fn exact_articulated_cap_keeps_its_real_one_joint_seam_and_remaps_pinned_rig_evidence(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<27);let mut request=rigid_closed_cube();
        request["source"]["joints"]=json!([{"id":"seam-root","translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}]);
        request["source"]["inverse_bind_matrices"]=json!([[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]]);
        let body=&mut request["source"]["components"][0];
        let positions=rows(body,"vertices").unwrap();
        let size=positions.len();
        let kept=positions.iter().position(|v|v[0].as_f64().unwrap()<0.).unwrap();
        let lost=positions.iter().position(|v|v[0].as_f64().unwrap()>0.).unwrap();
        body["joint_indices"]=json!(vec![[0usize];size]);body["weights"]=json!(vec![[1.];size]);
        request["rigRequirements"]["components"]=json!([{"component":"surface","mode":"articulated",
            "support":vec![[0usize];size],"seeds":[{"vertex":kept,"joints":[0],"weights":[1.]}]}]);
        request["rigRequirements"]["jointAnchors"]=json!([{"component":"surface","joint":0,"samples":[{"vertex":kept,"weight":1.}]}]);
        request["scope"]["halfspace"]["cap"]["rigAttachment"]=json!({
            "schema":"asterion.native-single-joint-trim-cap/1","jointIndex":0,"joint":"seam-root"});
        let result=super::super::apply(&request,&mut b,&c).unwrap();
        let mesh=&result["asset"]["components"][0];
        let rig=&result["rigRequirements"];
        let anchor=rig["jointAnchors"][0]["samples"][0]["vertex"].as_u64().unwrap() as usize;
        assert_eq!(mesh["vertices"][anchor],request["source"]["components"][0]["vertices"][kept]);
        assert_eq!(rig["components"][0]["seeds"][0]["vertex"],anchor);
        assert_eq!(rows(&rig["components"][0],"support").unwrap().len(),rows(mesh,"vertices").unwrap().len());
        assert_eq!(result["topologyChanges"][0]["constructedCap"]["actualRigidJointAttachment"]["joint"],"seam-root");
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let export=crate::owned_codec::encode(&codec,&json!({"media":result["asset"]}),&mut b,&c).unwrap();
        let decode=crate::owned_codec::decode(&codec,&json!({"bytes":export["bytes"]}),&mut b,&c).unwrap();
        let decoded=&decode["parts"][0];
        let positions=rows(decoded,"vertices").unwrap();
        let mut ids=Vec::new();let mut weights=Vec::new();
        for (row,w) in rows(decoded,"joints").unwrap().iter().zip(rows(decoded,"weights").unwrap()){
            let mut active=Vec::new();let mut physical=Vec::new();
            for (i,k) in row.as_array().unwrap().iter().zip(w.as_array().unwrap()){
                if k.as_f64().unwrap()>0.{active.push(i.as_u64().unwrap() as usize);physical.push(k.as_f64().unwrap());}
            }
            ids.push(active);weights.push(physical);
        }
        let joints=rows(&request["source"],"joints").unwrap();
        observe_decoded_cap_skin(&request["scope"]["halfspace"],mesh,positions,&ids,&weights,joints,&mut b,&c).unwrap();
        let on_plane=positions.iter().position(|v|v[0].as_f64()==Some(0.)).unwrap();
        weights[on_plane][0]=0.999999;
        assert!(observe_decoded_cap_skin(&request["scope"]["halfspace"],mesh,positions,&ids,&weights,joints,&mut b,&c).is_err());
        request["rigRequirements"]["jointAnchors"][0]["samples"][0]["vertex"]=json!(lost);
        assert!(super::super::apply(&request,&mut b,&c).is_err());
    }

    #[test]
    fn actual_blended_cap_skin_requires_separate_pose_evidence_and_keeps_portable_aliases_equal(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<27);let mut request=rigid_closed_cube();
        let base=|id:&str|json!({"id":id,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let joints=json!([base("root"),base("outer")]);
        request["source"]["joints"]=joints.clone();
        let vertices=rows(&request["source"]["components"][0],"vertices").unwrap().len();
        request["source"]["components"][0]["joint_indices"]=json!(vec![[0,1];vertices]);
        request["source"]["components"][0]["weights"]=json!(vec![[0.75,0.25];vertices]);
        request["rigRequirements"]["components"]=json!([{"component":"surface","mode":"articulated"}]);
        request["scope"]["halfspace"]["cap"]["rigAttachment"]=json!({
            "schema":"asterion.native-measured-boundary-weighted-trim-cap/1",
            "palette":[{"joint":"root","jointIndex":0},{"joint":"outer","jointIndex":1}]});
        assert!(super::super::apply(&request,&mut b,&c).is_err());
        let mut next=joints.clone();next[1]["translation"]=json!([0.125,0.,0.]);
        request["rigRequirements"]["poses"]=json!([
            {"id":"previous","partition":"heldout","independent":true,"joints":joints,"evidence":["pose-original-1"]},
            {"id":"alternate","partition":"heldout","independent":true,"joints":next,"evidence":["pose-original-2"]}]);
        let result=super::super::apply(&request,&mut b,&c).unwrap();
        assert_eq!(result["topologyChanges"][0]["constructedCap"]["actualMeasuredBoundarySkinAttachment"]["poseBank"],2);
        let mesh=&result["asset"]["components"][0];
        let positions=rows(mesh,"vertices").unwrap();
        let ids=vec![vec![0usize,1];positions.len()];let mut weights=vec![vec![0.75,0.25];positions.len()];
        let joint_catalog=rows(&request["source"],"joints").unwrap();
        observe_decoded_cap_skin(&request["scope"]["halfspace"],mesh,positions,&ids,&weights,joint_catalog,&mut b,&c).unwrap();
        let duplicate=positions.len()-1;
        weights[duplicate]=vec![0.5,0.5];
        assert!(observe_decoded_cap_skin(&request["scope"]["halfspace"],mesh,positions,&ids,&weights,joint_catalog,&mut b,&c).is_err());
        request["rigRequirements"]["poses"][1]["evidence"][0]=json!("pose-original-1");
        assert!(super::super::apply(&request,&mut b,&c).is_err());
    }
    #[test]
    fn registered_fit_builds_one_real_independently_weighted_cap_vertex_without_reweighting_the_seam(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=rigid_closed_cube();
        let joint=|id:&str,dx:f64|json!({"id":id,"parent":null,"translation":[dx,0.,0.],
            "rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let identity=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        request["source"]["joints"]=json!([joint("root",0.),joint("interior",0.)]);
        request["source"]["inverse_bind_matrices"]=json!([identity,identity]);
        let vertices=rows(&request["source"]["components"][0],"vertices").unwrap().len();
        request["source"]["components"][0]["joint_indices"]=json!(vec![[0usize];vertices]);
        request["source"]["components"][0]["weights"]=json!(vec![[1.];vertices]);
        request["rigRequirements"]["components"]=json!([{"component":"surface","mode":"articulated"}]);
        request["rigRequirements"]["poses"]=json!([
            {"id":"held-1","partition":"heldout","independent":true,"joints":[joint("root",0.),joint("interior",0.125)],"evidence":["held-original-1"]},
            {"id":"held-2","partition":"heldout","independent":true,"joints":[joint("root",0.),joint("interior",0.25)],"evidence":["held-original-2"]}]);
        let cap=&mut request["scope"]["halfspace"]["cap"];
        cap["rigAttachment"]=json!({"schema":"asterion.native-measured-boundary-weighted-trim-cap/1",
            "palette":[{"joint":"root","jointIndex":0},{"joint":"interior","jointIndex":1}]});
        let ordinary=super::super::apply(&request,&mut b,&c).unwrap();
        let old=&ordinary["asset"]["components"][0];
        let first=ordinary["topologyChanges"][0]["constructedCap"]["firstFace"].as_u64().unwrap() as usize;
        let face=vector::<3>(&old["triangles"][first]).unwrap().map(|n|n as usize);
        let x=face.map(|i|vector::<3>(&old["vertices"][i]).unwrap());
        let anchor:Point=std::array::from_fn(|i|0.5*x[0][i]+0.25*x[1][i]+0.25*x[2][i]);
        request["ownedRigFitPolicy"]=json!({"maximumVertices":64,"maximumFaces":128,"maximumJoints":2,"maximumInfluences":2,
            "maximumComponents":1,"maximumPoses":4,"maximumIterations":1,"maximumPairChecks":2048,"maximumPolarIterations":16,
            "minimumEdgeLength":1e-8,"minimumDoubleArea":1e-8,"minimumScale":0.001,"maximumScale":100.,
            "weightTolerance":1e-7,"quaternionTolerance":1e-7,"matrixTolerance":1e-7,"inverseTolerance":1e-10,
            "polarTolerance":1e-8,"solverTolerance":1e-8,"minimumEdgeRatio":0.01,"maximumEdgeRatio":100.,
            "minimumAreaRatio":0.01,"maximumAreaRatio":100.,"maximumDualLinearDifference":0.1});
        let capture=|id:&str,digest:&str,dx:f64|json!({"id":id,"sourceSha256":digest.repeat(64),"partition":"fit","independent":true,
            "registration":"independent-metric-observation","coordinateFrame":"component-local-metric","component":"surface",
            "joints":[joint("root",0.),joint("interior",dx)],"observations":[{"id":"inside","bindPointMeters":anchor,
                "measuredPointMeters":[anchor[0]+dx*0.25,anchor[1],anchor[2]],"registrationRadiusMeters":0.0001}]});
        request["rigRequirements"]["capInteriorFitPoses"]=json!([capture("fit-1","a",0.25),capture("fit-2","b",0.5)]);
        let cap=&mut request["scope"]["halfspace"]["cap"];
        cap["requireHeldOutInteriorMeasurements"]=json!(true);
        cap["interiorDeformationFit"]=json!({"schema":"asterion.native-trim-cap-interior-deformation-fit/1","anchors":[{"id":"inside",
            "bindPointMeters":anchor,"jointIndices":[0,1],"maximumTotalFitErrorMeters":0.001}]});
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        let mesh=&reply["asset"]["components"][0];
        let old_count=rows(old,"vertices").unwrap().len();
        assert_eq!(rows(mesh,"vertices").unwrap().len(),old_count+1);
        assert_eq!(mesh["vertices"][old_count],json!(anchor));
        assert_eq!(mesh["joint_indices"][old_count],json!([0,1]));
        assert_eq!(mesh["weights"][old_count],json!([0.75,0.25]));
        assert!(rows(mesh,"weights").unwrap()[..old_count].iter().all(|w|*w==json!([1.])));
        let indices=rows(mesh,"triangles").unwrap().iter().flat_map(|v|v.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let output=verify_reopened(&request["scope"]["halfspace"],mesh,rows(mesh,"vertices").unwrap(),&indices,&mut b,&c).unwrap();
        assert_eq!(output["capVerification"]["boundaryEdges"],8);
        // Same immutable input, but learn a genuinely pose-dependent
        // interior residual instead of silently adjusting the seam weights.
        request["ownedRigFitPolicy"]["continuousCapPoseChecks"]=json!({"schema":"asterion.native-decoded-cap-directed-trs-path-proof/1",
            "maximumIntervalCells":4096,"maximumPairIntervalCells":4096,"maximumSubdivisionDepth":16,"maximumSweptPairs":4096});
        let cap=&mut request["scope"]["halfspace"]["cap"];
        cap["interiorDeformationFit"]=json!({"schema":crate::owned_skin::cap_corrective::FIT_SCHEMA,
            "quadraticDrivers":[{"joint":"interior","jointIndex":1,"axis":0,"scaleMetres":1.,"maximumAbsoluteNormalizedDisplacement":1.}],
            "playbackTimes":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":1}],
            "anchors":[{"id":"inside","bindPointMeters":anchor,"jointIndices":[0,1],"baselineWeights":[0.75,0.25],
                "maximumTotalFitErrorMeters":0.001,"maximumBindCorrectionMeters":0.25}]});
        for (i,dx) in [0.25,0.5].into_iter().enumerate(){
            request["rigRequirements"]["capInteriorFitPoses"][i]["observations"][0]["measuredPointMeters"]=json!([anchor[0]+dx*0.25,anchor[1],anchor[2]+dx*dx*0.125]);
        }
        let corrected=super::super::apply(&request,&mut b,&c).unwrap();
        let asset=&corrected["asset"];let mesh=&asset["components"][0];
        let field=rows(&mesh["morphTargets"][0],"positions").unwrap();
        assert_eq!(field.len(),old_count+1);
        assert!(field[..old_count].iter().all(|v|*v==json!([0.,0.,0.])));
        let delta=vector::<3>(&field[old_count]).unwrap();
        assert!(delta[0].abs()<1e-6&&delta[1].abs()<1e-6&&(delta[2]-0.125).abs()<1e-6);
        assert_eq!(mesh["weights"][old_count],json!([0.75,0.25]));
        assert_eq!(mesh["morphWeights"],json!([0.]));
        assert_eq!(asset["timeline"]["channels"][6]["samples"][0][1][0],json!(0.015625));
        assert_eq!(asset["timeline"]["channels"][6]["samples"][0][2][0],json!(0.03125));
        assert_eq!(asset["timeline"]["channels"][6]["samples"][1][0][0],json!(0.0625));
        assert_eq!(asset["timeline"]["channels"][6]["samples"][1][1][0],json!(0.0625));
        // A genuine mixed term uses two independently registered local
        // controls and produces a signed portable field with the same seam.
        let mut coupled=request.clone();
        let fit=&mut coupled["scope"]["halfspace"]["cap"]["interiorDeformationFit"];
        fit["quadraticDrivers"].as_array_mut().unwrap().push(json!({"joint":"interior","jointIndex":1,"axis":1,
            "scaleMetres":1.,"maximumAbsoluteNormalizedDisplacement":1.}));
        fit["basisTerms"]=json!([[0,1]]);
        for (i,(dx,dy)) in [(0.25,0.5),(0.5,-0.25)].into_iter().enumerate(){
            let pose=&mut coupled["rigRequirements"]["capInteriorFitPoses"][i];
            pose["joints"][1]["translation"]=json!([dx,dy,0.]);
            pose["observations"][0]["measuredPointMeters"]=json!([anchor[0]+dx*0.25,anchor[1]+dy*0.25,anchor[2]+dx*dy*0.125]);
        }
        coupled["rigRequirements"]["poses"][0]["joints"][1]["translation"]=json!([0.125,-0.25,0.]);
        coupled["rigRequirements"]["poses"][1]["joints"][1]["translation"]=json!([0.25,0.125,0.]);
        let result=super::super::apply(&coupled,&mut b,&c).unwrap();
        let actual=&result["asset"]["components"][0];
        let field=rows(&actual["morphTargets"][0],"positions").unwrap();
        assert!(field[..old_count].iter().all(|v|*v==json!([0.,0.,0.])));
        assert!((vector::<3>(&field[old_count]).unwrap()[2]-0.125).abs()<1e-6);
        assert_eq!(actual["capCorrective"]["basisTerms"],json!([[0,1]]));
        assert_eq!(result["asset"]["timeline"]["channels"][6]["samples"][0][1][0],json!(-0.03125));
        assert_eq!(result["asset"]["timeline"]["channels"][6]["samples"][1][1][0],json!(0.03125));
        let mut cubic=coupled.clone();
        let fit=&mut cubic["scope"]["halfspace"]["cap"]["interiorDeformationFit"];
        fit["quadraticDrivers"].as_array_mut().unwrap().push(json!({"joint":"interior","jointIndex":1,"axis":0,"property":"scale",
            "scaleRatio":1.,"maximumAbsoluteNormalizedDisplacement":1.}));
        fit["basisTerms"]=json!([[0,0,2]]);
        for (i,(dx,dy,s)) in [(0.25,0.5,0.25),(0.5,-0.25,-0.25)].into_iter().enumerate(){
            let pose=&mut cubic["rigRequirements"]["capInteriorFitPoses"][i];
            pose["joints"][1]["translation"]=json!([dx,dy,0.]);
            pose["joints"][1]["scale"]=json!([1.+s,1.,1.]);
            pose["observations"][0]["measuredPointMeters"]=json!([anchor[0]+(dx+s*anchor[0])*0.25,anchor[1]+dy*0.25,anchor[2]+dx*dx*s*0.125]);
        }
        cubic["rigRequirements"]["poses"][0]["joints"][1]["scale"]=json!([0.75,1.,1.]);
        cubic["rigRequirements"]["poses"][1]["joints"][1]["scale"]=json!([1.125,1.,1.]);
        let result=super::super::apply(&cubic,&mut b,&c).unwrap();
        let actual=&result["asset"]["components"][0];
        let field=rows(&actual["morphTargets"][0],"positions").unwrap();
        assert!(field[..old_count].iter().all(|v|*v==json!([0.,0.,0.])));
        assert!((vector::<3>(&field[old_count]).unwrap()[2]-0.125).abs()<1e-6);
        assert_eq!(actual["capCorrective"]["basisTerms"],json!([[0,0,2]]));
        assert_eq!(result["asset"]["timeline"]["channels"][6]["samples"][0][1][0],json!(-0.00390625));
        assert_eq!(result["asset"]["timeline"]["channels"][6]["samples"][1][1][0],json!(0.0078125));
        cubic["scope"]["halfspace"]["cap"]["interiorDeformationFit"]["basisTerms"]=json!([[0,0,2],[2,0,0]]);
        assert!(super::super::apply(&cubic,&mut b,&c).is_err());
        coupled["scope"]["halfspace"]["cap"]["interiorDeformationFit"]["basisTerms"]=json!([[0,1],[1,0]]);
        assert!(super::super::apply(&coupled,&mut b,&c).is_err());
        request["rigRequirements"]["capInteriorFitPoses"][1]["sourceSha256"]=json!("a".repeat(64));
        assert!(super::super::apply(&request,&mut b,&c).is_err());
    }
    #[test]
    fn hollow_commensurate_solid_intersection_closes_both_seams_without_filling_the_void(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=rigid_closed_cube();
        let original=request["source"]["components"][0].clone();
        let mesh=&mut request["source"]["components"][0];
        let count_faces=rows(&original,"triangles").unwrap().len();
        let count_vertices=rows(&original,"vertices").unwrap().len();
        let inner_slots=|key:&str,f:&dyn Fn(&Value)->Value|rows(&original,key).unwrap().iter().map(f).collect::<Vec<_>>();
        let add=|value:&Value,offset:usize|value.as_u64().unwrap() as usize+offset;
        let reversed=|value:&Value,offset:usize|json!([add(&value[0],offset),add(&value[2],offset),add(&value[1],offset)]);
        let mut append=|key:&str,mut values:Vec<Value>|mesh[key].as_array_mut().unwrap().append(&mut values);
        append("vertices",inner_slots("vertices",&|v|json!(vector::<3>(v).unwrap().map(|x|x*0.5))));
        append("normals",inner_slots("normals",&|v|json!(vector::<3>(v).unwrap().map(|x|-x))));
        append("uv",inner_slots("uv",&|v|json!([v[0],v[1].as_f64().unwrap()+0.25])));
        append("uvVertices",inner_slots("uvVertices",&|v|json!(add(v,count_vertices))));
        append("topologyVertices",inner_slots("topologyVertices",&|v|json!(add(v,8))));
        append("topologyFaces",inner_slots("topologyFaces",&|v|reversed(v,8)));
        append("triangles",inner_slots("triangles",&|v|reversed(v,count_vertices)));
        append("sourceVertexWeights",inner_slots("sourceVertexWeights",&|v|json!([[add(&v[0][0],8),v[0][1]]])));
        append("sourceFaces",inner_slots("sourceFaces",&|v|json!([add(&v[0],count_faces)])));
        append("faceLabels",inner_slots("faceLabels",&|v|v.clone()));
        append("uvCharts",inner_slots("uvCharts",&|v|json!({"firstFace":add(&v["firstFace"],count_faces),"faceCount":2,
            "sourceFaces":[add(&v["sourceFaces"][0],count_faces),add(&v["sourceFaces"][1],count_faces)]})));
        request["surfaceRequirements"]["components"][0]["connectedComponents"]=json!(2);
        request["scope"]["maximumInsertedVertices"]=json!(64);
        let cut=&mut request["scope"]["halfspace"];
        let fi=rows(cut,"affectedFaces").unwrap().iter().map(|v|json!(add(v,count_faces))).collect::<Vec<_>>();
        cut["affectedFaces"].as_array_mut().unwrap().extend(fi);
        cut["cap"]["maximumBoundaryVertices"]=json!(32);
        cut["cap"]["maximumArrangementChords"]=json!(256);
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        assert_eq!(reply["topologyChanges"][0]["cutPaths"].as_array().unwrap().len(),2);
        assert_eq!(reply["topologyChanges"][0]["revisedTopology"],json!([1,0,0]));
        let mesh=&reply["asset"]["components"][0];
        let positions=rows(mesh,"vertices").unwrap().iter().map(|p|json!(f32d(vector::<3>(p).unwrap()))).collect::<Vec<_>>();
        let indices=rows(mesh,"triangles").unwrap().iter().flat_map(|f|f.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let proof=verify_reopened(&request["scope"]["halfspace"],mesh,&positions,&indices,&mut b,&c).unwrap();
        assert_eq!(proof["capVerification"]["connectedPlanarSections"],1);
        assert_eq!(proof["capVerification"]["sectionBoundaryLoops"],2);
    }
    #[test]
    fn exact_convex_intersection_can_exclude_a_whole_disjoint_authorized_shell_without_a_cap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=rigid_closed_cube();
        let original=request["source"]["components"][0].clone();
        let mesh=&mut request["source"]["components"][0];
        let faces=rows(&original,"triangles").unwrap().len();
        let vertices=rows(&original,"vertices").unwrap().len();
        let add=|value:&Value,offset:usize|value.as_u64().unwrap() as usize+offset;
        let append=|key:&str,f:&dyn Fn(&Value)->Value|rows(&original,key).unwrap().iter().map(f).collect::<Vec<_>>();
        let mut extend=|key:&str,values:Vec<Value>|mesh[key].as_array_mut().unwrap().extend(values);
        extend("vertices",append("vertices",&|v|json!([v[0].as_f64().unwrap()+4.,v[1],v[2]])));
        extend("normals",append("normals",&|v|v.clone()));
        extend("uv",append("uv",&|v|json!([v[0],v[1].as_f64().unwrap()+0.25])));
        extend("uvVertices",append("uvVertices",&|v|json!(add(v,vertices))));
        extend("topologyVertices",append("topologyVertices",&|v|json!(add(v,8))));
        let face=|row:&Value,offset|json!([add(&row[0],offset),add(&row[1],offset),add(&row[2],offset)]);
        extend("topologyFaces",append("topologyFaces",&|v|face(v,8)));
        extend("triangles",append("triangles",&|v|face(v,vertices)));
        extend("sourceVertexWeights",append("sourceVertexWeights",&|v|json!([[add(&v[0][0],8),v[0][1]]])));
        extend("sourceFaces",append("sourceFaces",&|v|json!([add(&v[0],faces)])));
        extend("faceLabels",append("faceLabels",&|_|json!("disjoint")));
        extend("uvCharts",append("uvCharts",&|v|json!({"firstFace":add(&v["firstFace"],faces),"faceCount":2,
            "sourceFaces":[add(&v["sourceFaces"][0],faces),add(&v["sourceFaces"][1],faces)]})));
        request["surfaceRequirements"]["components"][0]["connectedComponents"]=json!(2);
        let mut shell=request["scope"]["halfspace"].clone();
        shell.as_object_mut().unwrap().remove("affectedFaces");
        shell["planeMetres"]=json!(2.);
        let mut cap=shell.clone();cap["axis"]=json!("z");cap["planeMetres"]=json!(0.5);
        cap["cap"]["faceLabel"]=json!("other-cut");
        request["scope"]=json!({"schema":"asterion.surface-correction/1","mode":"trim-convex-solid","maximumInsertedVertices":72,
            "regions":[{"component":"surface","faceLabels":["shell","disjoint"]}],"convex":{"schema":"asterion.native-convex-solid-trim/1",
                "component":"surface","maximumPlanes":2,"planes":[shell,cap],"expectedResultTopology":
                    {"connectedComponents":1,"boundaryLoops":0,"genusSum":0}}});
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        assert_eq!(reply["topologyChanges"][0]["planes"][0]["result"]["wholeClosedShellExclusion"],true);
        assert_eq!(reply["topologyChanges"][0]["planes"][0]["result"]["capCreated"],false);
        assert_eq!(reply["topologyChanges"][0]["planes"][1]["result"]["capCreated"],true);
        let mesh=&reply["asset"]["components"][0];
        let positions=rows(mesh,"vertices").unwrap().iter().map(|p|json!(f32d(vector::<3>(p).unwrap()))).collect::<Vec<_>>();
        let indices=rows(mesh,"triangles").unwrap().iter().flat_map(|f|f.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let proof=verify_reopened_convex(&request["scope"]["convex"],mesh,&positions,&indices,&mut b,&c).unwrap();
        assert_eq!(proof["planes"][0]["visibleCap"],false);
        assert_eq!(proof["planes"][1]["visibleCap"],true);
        request["scope"]["regions"][0]["faceLabels"]=json!(["shell"]);
        assert!(super::super::apply(&request,&mut b,&c).is_err());
    }
    #[test]
    fn convex_solid_intersection_reopens_every_authorized_plane_and_retains_constructed_lineage(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);let mut request=rigid_closed_cube();
        let mut x=request["scope"]["halfspace"].clone();
        x.as_object_mut().unwrap().remove("affectedFaces");
        let mut y=x.clone();y["axis"]=json!("y");y["planeMetres"]=json!(0.5);
        y["cap"]["faceLabel"]=json!("intersecting-cut");
        y["cap"]["uvRectangle"]=json!([[0.5,0.5],[0.75,0.75]]);
        let mut redundant=y.clone();redundant["axis"]=json!("z");redundant["planeMetres"]=json!(2.);
        redundant["cap"]["faceLabel"]=json!("redundant-plane");
        request["scope"]=json!({"schema":"asterion.surface-correction/1","mode":"trim-convex-solid","maximumInsertedVertices":72,
            "regions":[{"component":"surface","faceLabels":["shell"]}],"convex":{"schema":"asterion.native-convex-solid-trim/1",
                "component":"surface","maximumPlanes":3,"planes":[x,y,redundant],
                "expectedResultTopology":{"connectedComponents":1,"boundaryLoops":0,"genusSum":0}}});
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        assert_eq!(reply["topologyChanges"][0]["effectiveConstructiveCuts"],2);
        let mesh=&reply["asset"]["components"][0];
        let mut positions=rows(mesh,"vertices").unwrap().iter().map(|p|json!(f32d(vector::<3>(p).unwrap()))).collect::<Vec<_>>();
        let indices=rows(mesh,"triangles").unwrap().iter().flat_map(|f|f.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let convex=&request["scope"]["convex"];
        let proof=verify_reopened_convex(convex,mesh,&positions,&indices,&mut b,&c).unwrap();
        assert_eq!(proof["planes"][0]["visibleCap"],true);
        assert_eq!(proof["planes"][1]["visibleCap"],true);
        assert_eq!(proof["planes"][2]["visibleCap"],false);
        positions[0][1]=json!(1.);
        assert!(verify_reopened_convex(convex,mesh,&positions,&indices,&mut b,&c).is_err());
    }
    #[test]
    fn exact_oblique_cut_survives_binary32_reopening_and_rejects_moved_seam(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);let mut request=request();
        let cut=&mut request["scope"]["halfspace"];
        cut.as_object_mut().unwrap().remove("axis");cut.as_object_mut().unwrap().remove("planeMetres");
        cut["normal"]=json!([1.,0.5,0.]);cut["offsetMetres"]=json!(0.);
        let reply=super::super::apply(&request,&mut b,&c).unwrap();
        let mesh=&reply["asset"]["components"][0];
        let cut=&request["scope"]["halfspace"];
        assert_eq!(reply["topologyChanges"][0]["operation"],"exact-metric-oblique-halfspace-trim");
        let mut decoded=rows(mesh,"vertices").unwrap().iter().map(|p|json!(f32d(vector::<3>(p).unwrap()))).collect::<Vec<_>>();
        let indices=rows(mesh,"triangles").unwrap().iter().flat_map(|v|v.as_array().unwrap().iter().cloned()).collect::<Vec<_>>();
        let proof=verify_reopened(cut,mesh,&decoded,&indices,&mut b,&c).unwrap();
        assert_eq!(proof["exposedEdges"],2);
        assert_eq!(proof["cutPaths"],reply["topologyChanges"][0]["cutPaths"]);
        let shifted=decoded.iter_mut().find(|p|p[0].as_f64()==Some(0.)&&p[1].as_f64()==Some(0.)).unwrap();
        shifted[0]=json!(-0.00001);
        assert!(verify_reopened(cut,mesh,&decoded,&indices,&mut b,&c).is_err());
    }
    #[test]
    fn oblique_predicate_uses_normalized_metric_band_and_exact_fraction(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        for normal in [[1.,1.,0.],[8.,8.,0.]]{
            assert_eq!(metric_plane_side(normal,0.,[0.5,0.,0.],0.4,&mut b,&c).unwrap(),(Ordering::Greater,true));
            assert_eq!(metric_plane_side(normal,0.,[0.5,0.,0.],0.25,&mut b,&c).unwrap(),(Ordering::Greater,false));
        }
        assert_eq!(exact_metric_plane_crossing([1.,0.5,0.],0.,[[-1.,0.,0.],[2.,0.,0.]],&mut b,&c).unwrap(),None);
    }
    #[test]
    fn halfspace_never_guesses_exact_intersections_or_ignores_signed_scopes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut partial=request();partial["scope"]["halfspace"]["affectedFaces"]=json!([0]);
        assert!(super::super::apply(&partial,&mut b,&c).unwrap_err().to_string().contains("explicitly selected"));
        let mut near=request();near["scope"]["halfspace"]["ambiguityBandMetres"]=json!(1.0);
        assert!(super::super::apply(&near,&mut b,&c).unwrap_err().to_string().contains("ambiguity band"));
        let mut irrational_binary=request();irrational_binary["source"]["components"][0]["vertices"][1][0]=json!(2.0);
        assert!(super::super::apply(&irrational_binary,&mut b,&c).unwrap_err().to_string().contains("not representable"));
        let mut protected=request();protected["surfaceRequirements"]["components"][0]["protectedVertices"]=json!([21]);
        assert!(super::super::apply(&protected,&mut b,&c).unwrap_err().to_string().contains("protected original vertex"));
    }
}
