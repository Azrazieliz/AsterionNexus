//! Materialize an actual open measured Character seam from compatible
//! original subfacets and their directly adjacent whole faces.
use super::{count,tuple,Point};
use crate::{native_geometry::{exact_affine_enclosure,Bvh},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn rows(value:&Value)->Result<&[Value]>{
    value.as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: actual measured Character attachment collection".into())
}
fn ids<const N:usize>(value:&Value)->Result<[usize;N]>{
    let row=rows(value)?;
    if row.len()!=N{return Err("E_BINDING: exact Character attachment incidence arity".into());}
    let mut result=[0;N];for (dst,src) in result.iter_mut().zip(row){*dst=count(src)?;}
    Ok(result)
}
type EdgeSamples=BTreeMap<usize,usize>;
struct Patch{
    vertices:Vec<Point>,faces:Vec<[usize;3]>,authority:Vec<Value>,
}
impl Patch{
    fn vertex(&mut self,q:Point,b:&mut Budget)->Result<usize>{
        b.reserve(128)?;
        let id=self.vertices.len();self.vertices.push(q);Ok(id)
    }
    fn face(&mut self,ids:[usize;3],authority:Value,b:&mut Budget)->Result<()>{
        b.reserve(768)?;
        self.faces.push(ids);self.authority.push(authority);Ok(())
    }
}
fn place_vertex(global:&mut BTreeMap<usize,usize>,patch:&mut Patch,source:usize,point:Point,b:&mut Budget)->Result<usize>{
    if let Some(&id)=global.get(&source){
        return if patch.vertices[id]==point{Ok(id)}else{Err("E_BINDING: one measured original Character vertex has two positions".into())};
    }
    let id=patch.vertex(point,b)?;b.reserve(128)?;global.insert(source,id);Ok(id)
}
type ChartPoint=(usize,[usize;3]);
fn turn(a:ChartPoint,z:ChartPoint,q:ChartPoint)->i128{
    let xy=|p:ChartPoint|[p.1[1] as i128,p.1[2] as i128];
    let [x,y]=xy(a);let [u,v]=xy(z);let [m,n]=xy(q);
    (u-x)*(n-y)-(v-y)*(m-x)
}
fn refine_boundary(mut ring:Vec<ChartPoint>,n:usize,original_face:usize,region:usize,patch:&mut Patch,b:&mut Budget,c:&AtomicBool)->Result<()>{
    // The already checked ring visits the three actual oriented boundary
    // edges in order. Work in the exact parent chart, not rounded world
    // coordinates. Excluding a zero-area remainder also keeps every
    // collinear measured edge segment on the final surface.
    let mut area=(n as i128)*(n as i128);
    let mut proofed=0i128;
    while ring.len()>3{
        let mut selected=None;
        for i in 0..ring.len(){
            b.charge(32,c)?;
            let triangle=[ring[(i+ring.len()-1)%ring.len()],ring[i],ring[(i+1)%ring.len()]];
            let a=turn(triangle[0],triangle[1],triangle[2]);
            if a>0&&a<area{selected=Some((i,triangle,a));break;}
        }
        let Some((i,triangle,a))=selected else{return Err("E_BINDING: no nondegenerate exact Character edge refinement".into());};
        let coordinates=triangle.map(|p|p.1);
        patch.face(triangle.map(|p|p.0),json!({"kind":"exact-whole-face-refinement","face":original_face,"region":region,
            "sourceBarycentricNumerators":coordinates,"sourceBarycentricDenominator":n}),b)?;
        b.charge(u64::try_from(ring.len())?.checked_mul(12).ok_or("E_LIMIT: actual Character ring compaction")?,c)?;
        ring.remove(i);area-=a;proofed+=a;
    }
    let final_triangle=[ring[0],ring[1],ring[2]];
    let last=turn(final_triangle[0],final_triangle[1],final_triangle[2]);
    if last<=0||last!=area||proofed+last!=(n as i128)*(n as i128){
        return Err("E_BINDING: exact Character edge refinement does not conserve original chart area".into());
    }
    patch.face(final_triangle.map(|p|p.0),json!({"kind":"exact-whole-face-refinement","face":original_face,"region":region,
        "sourceBarycentricNumerators":final_triangle.map(|p|p.1),"sourceBarycentricDenominator":n}),b)
}

fn splice(groups:&[Value],components:&[usize],whole:&[Value],n:usize,pair_limit:usize,complete_regions:bool,owner:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut patch=Patch{vertices:Vec::new(),faces:Vec::new(),authority:Vec::new()};
    let mut global=BTreeMap::new();let mut shared_source_points=BTreeMap::<Vec<(usize,usize)>,usize>::new();
    let mut source_faces=BTreeSet::new();
    let mut touched=BTreeMap::<(usize,usize),BTreeMap<[usize;2],EdgeSamples>>::new();
    let mut paired=Vec::new();
    let first=&groups[*components.first().ok_or("E_BINDING: nonempty measured Character attachment component")?];
    let role=first["role"].as_str().filter(|v|matches!(*v,"body"|"separable-equipment")).ok_or("E_BINDING: actual measured source region role")?;
    let frame=&first["nativeIndependentSurface"]["frame"];
    for &group_id in components{
        let group=&groups[group_id];
        let links=rows(&group["exactSameRoleWholeBoundaryLinks"])?;
        let native=&group["nativeIndependentSurface"];
        if native["frame"]!=*frame||native["units"]!="m"||group["role"]!=role{
            return Err("E_BINDING: only the same actual metric Character space can share measured original face seams".into());
        }
        let mixed_points=rows(&native["vertices"])?;let authored=rows(&native["weightedOriginalVertexKeys"])?;
        if authored.len()!=mixed_points.len(){return Err("E_BINDING: actual retained weighted mixed vertex identities".into());}
        b.reserve(u64::try_from(mixed_points.len())?.checked_mul(64).ok_or("E_LIMIT: measured Character vertex remap")?)?;
        let mut mixed=Vec::with_capacity(mixed_points.len());
        for (point,source) in mixed_points.iter().zip(authored){
            b.charge(64,c)?;
            let point=tuple(point)?;
            let sources=rows(source)?;
            let id=if sources.len()==1{
                let [id,w]=ids(&sources[0])?;
                if w!=n{return Err("E_BINDING: mixed Character original vertex coefficient".into());}
                place_vertex(&mut global,&mut patch,id,point,b)?
            }else{
                if !(2..=3).contains(&sources.len()){return Err("E_BINDING: exact original Character vertex ancestry".into());}
                b.reserve(384)?;
                let mut key=Vec::with_capacity(sources.len());let mut total=0;
                for source in sources{
                    let [original,weight]=ids(source)?;
                    if weight==0||weight>=n||key.last().is_some_and(|v:&(usize,usize)|v.0>=original){
                        return Err("E_BINDING: exact positive ordered Character vertex ancestry".into());
                    }
                    total+=weight;key.push((original,weight));
                }
                if total!=n{return Err("E_BINDING: exact authored Character vertex weights".into());}
                if let Some(&id)=shared_source_points.get(&key){
                    if patch.vertices[id]!=point{return Err("E_BINDING: repeated weighted original Character source has divergent points".into());}
                    id
                }else{
                    let id=patch.vertex(point,b)?;shared_source_points.insert(key,id);id
                }
            };
            mixed.push(id);
        }
        let native_faces=rows(&native["triangles"])?;
        let parents=rows(&native["sourceFaces"])?;
        let cells=rows(&native["sourceSubcells"])?;
        if parents.len()!=native_faces.len()||cells.len()!=native_faces.len(){return Err("E_BINDING: actual mixed Character face ancestry".into());}
        for ((tri,parent),cell) in native_faces.iter().zip(parents).zip(cells){
            b.charge(64,c)?;
            let [a,z,u]=ids(tri)?;
            if [a,z,u].iter().any(|p|*p>=mixed.len()){return Err("E_BINDING: actual measured Character face vertex".into());}
            patch.face([mixed[a],mixed[z],mixed[u]],json!({"kind":"measured-child","face":parent,"subcell":cell,"mixedRegionIndex":group_id}),b)?;
        }

        let boundary=rows(&group["boundary"])?;
        for link in links{
            b.charge(128,c)?;b.reserve(1024)?;
            let region_id=count(&link["wholeRegionIndex"])?;
            let region=whole.get(region_id).ok_or("E_BINDING: actual retained whole Character region")?;
            let edge=rows(&region["surfaceBoundary"])?.get(count(&link["wholeBoundaryIndex"])?)
                .ok_or("E_BINDING: actual retained whole Character oriented boundary")?;
            let whole_face=count(&edge["sourceFace"])?;
            let oriented=ids(&link["wholeDirectedOriginalVertices"])?;
            let loc=boundary.get(count(&link["mixedBoundaryIndex"])?).ok_or("E_BINDING: actual measured mixed Character boundary")?;
            let [a,z]=ids(&loc["edge"])?;
            if a>=mixed.len()||z>=mixed.len()||region["hypothesis"]!=group["role"]||count(&link["wholeParameterDenominator"])?!=n{
                return Err("E_BINDING: stable original role and vertex frame for Character splice".into());
            }
            let [start,end]=ids(&link["wholeParameterNumerators"])?;
            if end>=start||start>n{return Err("E_BINDING: oppositely oriented exact partial Character seam".into());}
            let target=touched.entry((region_id,whole_face)).or_default().entry(oriented).or_default();
            for (t,vertex) in [(start,mixed[a]),(end,mixed[z])]{
                if target.insert(t,vertex).is_some_and(|prior|prior!=vertex){
                    return Err("E_BINDING: contradictory original Character edge samples".into());
                }
            }
            paired.push([mixed[a],mixed[z]]);
        }
    }
    // Index each retained whole region once. Source order does not choose
    // between different geometric authorities: each source face is unique.
    let mut remaining=touched.len();
    b.reserve(u64::try_from(touched.len())?.checked_mul(96).ok_or("E_LIMIT: actual connected source-region index")?)?;
    let joined_regions=touched.keys().map(|(r,_)|*r).collect::<BTreeSet<_>>();
    for (region_id,region) in whole.iter().enumerate(){
        b.charge(16,c)?;
        if !joined_regions.contains(&region_id){continue;}
        if !complete_regions&&remaining==0{break;}
        let native=&region["native"];
        if region["hypothesis"]!=role||(complete_regions&&(native["frame"]!=*frame||native["units"]!="m")){
            return Err("E_BINDING: preserve exact source-region role and metric frame".into());
        }
        let vertices=rows(&native["vertices"])?;let original_vertices=rows(&region["sourceVertexIndices"])?;
        let triangles=rows(&native["triangles"])?;let original_faces=rows(&region["sourceFaceIndices"])?;
        if vertices.len()!=original_vertices.len()||triangles.len()!=original_faces.len(){
            return Err("E_BINDING: actual whole Character chart source correspondence".into());
        }
        for (triangle,index) in triangles.iter().zip(original_faces){
            b.charge(32,c)?;
            let original_face=count(index)?;
            let mut edges=if let Some(edges)=touched.remove(&(region_id,original_face)){
                remaining-=1;edges
            }else if complete_regions{BTreeMap::new()}else{continue;};
            if !source_faces.insert(original_face){return Err("E_BINDING: repeated actual whole face in measured splice".into());}
            b.reserve(1024)?;
            let which=ids::<3>(triangle)?;
            let mut points=[[0.;3];3];let mut source=[0;3];let mut corners=[0;3];
            for i in 0..3{
                let at=which[i];
                points[i]=tuple(vertices.get(at).ok_or("E_BINDING: retained whole Character face vertex")?)?;
                source[i]=count(original_vertices.get(at).ok_or("E_BINDING: original whole Character vertex incidence")?)?;
                corners[i]=place_vertex(&mut global,&mut patch,source[i],points[i],b)?;
            }
            b.reserve(u64::try_from(edges.values().map(BTreeMap::len).sum::<usize>())?.checked_mul(32)
                .ok_or("E_LIMIT: measured Character refined outer ring")?)?;
            let mut ring=Vec::new();
            for k in 0..3{
                let j=(k+1)%3;let mut corner=[0;3];corner[k]=n;ring.push((corners[k],corner));
                if let Some(samples)=edges.remove(&[source[k],source[j]]){
                    for (part,id) in samples{
                        b.charge(32,c)?;
                        if part==0||part==n{
                            if id!=corners[if part==0{k}else{j}]{return Err("E_BINDING: measured Character seam endpoint changed original vertex".into());}
                        }else{
                            let weights=[(n-part)as f64/n as f64,part as f64/n as f64];
                            for axis in 0..3{
                                let [lo,hi]=exact_affine_enclosure(&[points[k][axis],points[j][axis]],&weights,0.,b,c)?;
                                if lo!=hi||patch.vertices[id][axis]!=lo{
                                    return Err("E_BINDING: actual measured Character splice does not recover the original edge fraction".into());
                                }
                            }
                            let mut w=[0;3];w[k]=n-part;w[j]=part;ring.push((id,w));
                        }
                    }
                }
            }
            if !edges.is_empty(){return Err("E_BINDING: a measured Character link does not lie on an actual oriented whole face edge".into());}
            refine_boundary(ring,n,original_face,region_id,&mut patch,b,c)?;
        }
    }
    if remaining!=0{return Err("E_BINDING: the retained Character attachment references an absent whole face".into());}

    let Some(boundary)=super::independent_body::verify_attachment_topology(&patch.faces,&patch.vertices,b,c)? else{
        return Ok(json!({"state":"unresolved-measured-Character-splice-is-not-a-manifold-surface"}));
    };
    let remaining_edges=boundary.iter().flat_map(|[a,z]|[[*a,*z],[*z,*a]]).collect::<BTreeSet<_>>();
    b.reserve(u64::try_from(remaining_edges.len())?.checked_mul(96).ok_or("E_LIMIT: final Character seam edge verification")?)?;
    if paired.iter().any(|edge|remaining_edges.contains(edge)){
        return Ok(json!({"state":"unresolved-original-measured-edge-did-not-become-internal"}));
    }
    let tree=Bvh::build(patch.faces.len(),4,|i|Ok(patch.faces[i].map(|v|patch.vertices[v])),b,c)?;
    let (pairs,hits)=tree.surface_intersections(&patch.faces,pair_limit,1,b,c)?;
    if !hits.is_empty(){return Ok(json!({"state":"unresolved-actual-character-attachment-intersection",
        "first":hits[0],"independentIntersectionPairs":pairs}));}
    let resident=tree.resident_bytes();drop(tree);b.release(resident);
    let mut native=json!({"frame":frame,"units":"m","vertices":patch.vertices,"triangles":patch.faces});
    let mut vertex_authority=Vec::new();let mut isolated=false;
    if complete_regions{
        b.reserve(u64::try_from(patch.vertices.len())?.checked_mul(768).ok_or("E_LIMIT: original weighted assembled vertex identities")?)?;
        vertex_authority=vec![Value::Null;patch.vertices.len()];
        for (original,id) in global{b.charge(16,c)?;vertex_authority[id]=json!([[original,n]]);}
        for (key,id) in shared_source_points{b.charge(48,c)?;vertex_authority[id]=json!(key);}
        if vertex_authority.iter().any(Value::is_null){return Err("E_BINDING: every assembled vertex needs exact original source authority".into());}
        if role=="separable-equipment"&&owner.as_str().is_some_and(|s|!s.is_empty()){
            // Every admitted triangle already belongs to this independently
            // enrolled one-element configuration, never to the body role.
            for &group_id in components{
                let domain=&groups[group_id]["nativeIndependentSurface"];
                if rows(&domain["faceOwnership"])?.len()!=rows(&domain["triangles"])?.len()||
                    rows(&domain["faceOwnership"])?.iter().any(|r|r!=&json!([owner])){
                    return Err("E_BINDING: preserve original independently isolated element child ownership".into());
                }
            }
            for &region_id in &joined_regions{
                if whole[region_id]["existingEquipmentIdentity"]!=*owner{return Err("E_BINDING: whole original and measured child element identity differ".into());}
            }
            b.reserve(u64::try_from(patch.faces.len())?.checked_mul(u64::try_from(owner.as_str().unwrap().len())?.checked_add(512)
                .ok_or("E_LIMIT: actual assembled element ownership")?).ok_or("E_LIMIT: actual assembled element ownership")?)?;
            native["faceOwnership"]=json!(vec![vec![owner];patch.faces.len()]);
            native["sourceFaces"]=json!(patch.authority.iter().map(|v|&v["face"]).collect::<Vec<_>>());
            native["sourceVertexWeights"]=json!(vertex_authority);
            let reopened=crate::owned_element::isolate(&native,owner,b,c)?;
            for field in ["vertices","triangles","sourceFaces","sourceVertexWeights","faceOwnership"]{
                if reopened[field]!=native[field]{return Err("E_BINDING: actual assembled element isolation changed measured source incidence".into());}
            }
            native=reopened;isolated=true;
        }
    }
    let mut result=json!({"state":if complete_regions{"independently-verified-measured-source-region"}else{"independently-verified-local-attached-surface"},
        "role":role,"native":native,"sourceFaceAuthority":patch.authority,"wholeSourceFacesReplacedInLocalView":source_faces,
        "attachedDirectedEdges":paired,"remainingOpenBoundary":boundary,"independentIntersectionPairs":pairs,
        "wholeCharacterCoverageCertified":false,"unobservedCapsAdded":false});
    if complete_regions{
        result["wholeSourceRegionsReplaced"]=json!(joined_regions);
        result["sourceVertexAuthority"]=json!(vertex_authority);
        result["sourceVertexAuthorityDenominator"]=json!(n);
        result["exactNativeElementIsolationReopened"]=json!(isolated);
        result["existingEquipmentIdentity"]=if isolated{owner.clone()}else{Value::Null};
    }
    Ok(result)
}

fn as_body(surface:&Value,seed:usize,membership:&Value,b:&mut Budget)->Result<Value>{
    let native=&surface["native"];
    let bytes=crate::native_program::value_bytes(native,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes.checked_add(1536).ok_or("E_LIMIT: actual selected independent Character body patch")?)?;
    Ok(json!({"schema":"asterion.character-independent-observed-body-mesh/1","frame":native["frame"],"units":"m",
        "space":"world","deformation":"final","characterForm":membership["characterForm"],
        "registeredPoseSha256":membership["registeredPoseSha256"],"bareConfigurationSha256":membership["bareConfigurationSha256"],
        "materials":[],"components":[{"id":format!("body-measured-local-attachment-{seed}"),
            "vertices":native["vertices"],"triangles":native["triangles"],
            "sourceAuthority":{"kind":"actual-independently-verified-local-measured-attachment","mixedRegionIndex":seed}}]}))
}

pub(super) fn selected_body(composition:&Value,selector:&Value,membership:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let seed=count(&selector["measuredAttachmentRegion"])?;
    let digest=super::digest_pin(selector.get("measuredAttachmentGeometrySha256")
        .unwrap_or(&selector["bindingGeometryDigest"]))?;
    let Some(available)=composition["actualLocallyAttachedMeasuredSurfaces"]["patches"].as_array()else{return Ok(Value::Null);};
    for patch in available{
        b.charge(32,c)?;
        if count(&patch["mixedRegionIndex"])?!=seed{continue;}
        let surface=&patch["attachment"];
        if surface["state"]!="independently-verified-local-attached-surface"{return Ok(Value::Null);}
        let body=as_body(surface,seed,membership,b)?;
        if patch["geometryDigest"]!=digest||super::body_rig::body_geometry_digest(&body,b,c)?!=digest{
            return Err("E_BINDING: selected local Character body attachment changes its enrolled geometry".into());
        }
        return Ok(body);
    }
    Ok(Value::Null)
}

pub(super) fn materialize(mixed:&Value,whole:&Value,n:usize,pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    materialize_mode(mixed,whole,n,pairs,false,&Value::Null,None,b,c)
}

/// Construct entire original same-role regions, not merely the face touching
/// a measured child. Independent composition must never count both a replaced
/// whole region and its refined incarnation as different source observations.
pub(super) fn materialize_source_regions(mixed:&Value,whole:&Value,n:usize,pairs:usize,owner:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    materialize_mode(mixed,whole,n,pairs,true,owner,None,b,c)
}

pub(super) fn materialize_equipment_regions(mixed:&Value,whole:&Value,n:usize,pairs:usize,owner:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    materialize_mode(mixed,whole,n,pairs,true,owner,Some("separable-equipment"),b,c)
}
fn materialize_mode(mixed:&Value,whole:&Value,n:usize,mut pairs:usize,complete_regions:bool,owner:&Value,role:Option<&str>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let initial_pairs=pairs;
    if mixed.is_null(){return Ok(Value::Null);}
    if n<2||n>1<<20||!n.is_power_of_two(){return Err("E_BINDING: checked exact dyadic Character attachment share".into());}
    let originals=rows(whole)?;
    let groups=rows(&mixed["nativeConnectedSubregions"])?;
    b.reserve(u64::try_from(groups.len())?.checked_mul(256).ok_or("E_LIMIT: actual Character mixed chart connection graph")?)?;
    let mut by_face=BTreeMap::<usize,usize>::new();let mut adjacent=vec![Vec::new();groups.len()];let mut enabled=vec![false;groups.len()];
    for (i,group) in groups.iter().enumerate(){
        b.charge(48,c)?;
        if role.is_some_and(|wanted|group["role"]!=wanted){continue;}
        if group["role"]!="body"&&(!complete_regions||group["role"]!="separable-equipment"){continue;}
        let links=rows(&group["exactSameRoleWholeBoundaryLinks"])?;
        if links.is_empty()&&!complete_regions{continue;}
        enabled[i]=true;
        for link in links{
            b.charge(48,c)?;b.reserve(160)?;
            let region_index=count(&link["wholeRegionIndex"])?;
            let region=originals.get(region_index).ok_or("E_BINDING: actual whole chart for measured local body graph")?;
            if region["hypothesis"]!=group["role"]{return Err("E_BINDING: no cross-role measured Character region merge".into());}
            let source=rows(&region["surfaceBoundary"])?.get(count(&link["wholeBoundaryIndex"])?)
                .ok_or("E_BINDING: actual whole face for measured local body graph")?;
            let face=if complete_regions{region_index}else{count(&source["sourceFace"])?};
            if let Some(&prior)=by_face.get(&face){
                if prior!=i{adjacent[i].push(prior);adjacent[prior].push(i);}
            }else{by_face.insert(face,i);}
        }
    }
    let mut out=Vec::new();
    for seed in 0..groups.len(){
        if !enabled[seed]{continue;}
        let mut graph=vec![seed];let mut components=Vec::new();enabled[seed]=false;
        while let Some(index)=graph.pop(){
            b.charge(48,c)?;components.push(index);
            for &peer in &adjacent[index]{
                b.charge(8,c)?;
                if enabled[peer]{enabled[peer]=false;graph.push(peer);}
            }
        }
        components.sort_unstable();
        let value=if pairs==0{json!({"state":"unresolved-remaining-independent-geometry-pair-grant"})}
            else{b.with_live_scope(|b|splice(groups,&components,originals,n,pairs,complete_regions,owner,b,c))?};
        if value.is_null(){continue;}
        if let Some(tested)=value.get("independentIntersectionPairs"){
            pairs=pairs.checked_sub(count(tested)?).ok_or("E_LIMIT: actual cumulative Character attachment pair grant")?;
        }
        b.reserve(crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?.checked_add(384)
            .ok_or("E_LIMIT: actual retained assembled body attachment")?)?;
        let geometry_digest=if value["state"]=="independently-verified-local-attached-surface"{
            Some(b.with_live_scope(|b|super::body_rig::body_geometry_digest(&as_body(&value,seed,&Value::Null,b)?,b,c))?)
        }else{None};
        b.reserve(128)?;
        out.push(json!({"mixedRegionIndex":seed,"mixedRegionIndices":components,"geometryDigest":geometry_digest,"attachment":value}));
    }
    Ok(json!({"schema":if complete_regions{"asterion.character-measured-source-region-assemblies/1"}else{"asterion.character-locally-attached-measured-body-surfaces/1"},
        "patches":out,"actualIndependentIntersectionPairs":initial_pairs-pairs,"remainingIndependentIntersectionPairs":pairs}))
}

#[cfg(test)]
mod future_fixtures{
    use super::*;

    #[test]
    fn complete_source_region_assembly_keeps_untouched_whole_faces_and_reopens_named_equipment(){
        let c=AtomicBool::new(false);
        for role in ["body","separable-equipment"]{
            let owner=if role=="body"{Value::Null}else{json!("signed-existing-element")};
            // Parent face 1 has one independently measured child. The whole
            // same-role region includes both face 2 and its unmodified
            // neighbor 3. Do not retain a duplicate copy of face 2.
            let whole=json!([{"hypothesis":role,"existingEquipmentIdentity":owner,
                "sourceVertexIndices":[0,2,3,4],"sourceFaceIndices":[2,3],
                "surfaceBoundary":[{"localEdge":[0,1],"sourceFace":2,"adjacentSourceFace":1}],
                "native":{"frame":"part","units":"m","vertices":[[0.,0.,0.],[0.,2.,0.],[-1.,1.,0.],[-2.,0.,0.]],
                    "triangles":[[0,1,2],[0,2,3]]}}]);
            let mut mixed=json!({"nativeConnectedSubregions":[{"role":role,
                "nativeIndependentSurface":{"frame":"part","units":"m","vertices":[[0.,2.,0.],[0.,1.,0.],[1.,1.,0.]],
                    "triangles":[[0,1,2]],"sourceFaces":[1],"sourceSubcells":[0],
                    "weightedOriginalVertexKeys":[[[2,2]],[[0,1],[2,1]],[[1,1],[2,1]]]},
                "boundary":[{"edge":[0,1],"sourceFace":1,"sourceSubcell":0}],
                "exactSameRoleWholeBoundaryLinks":[{"mixedBoundaryIndex":0,"wholeRegionIndex":0,"wholeBoundaryIndex":0,
                    "wholeDirectedOriginalVertices":[0,2],"wholeParameterNumerators":[2,1],"wholeParameterDenominator":2}]}]});
            if !owner.is_null(){mixed["nativeConnectedSubregions"][0]["nativeIndependentSurface"]["faceOwnership"]=json!([[owner]]);}
            let mut budget=Budget::new(1<<28,1<<28);
            let result=materialize_source_regions(&mixed,&whole,2,128,&owner,&mut budget,&c).unwrap();
            let patch=&result["patches"][0]["attachment"];
            assert_eq!(patch["state"],"independently-verified-measured-source-region");
            assert_eq!(patch["wholeSourceRegionsReplaced"],json!([0]));
            assert_eq!(patch["wholeSourceFacesReplacedInLocalView"],json!([2,3]));
            assert_eq!(patch["native"]["triangles"].as_array().unwrap().len(),4);
            let authority=patch["sourceFaceAuthority"].as_array().unwrap();
            assert_eq!(authority.iter().filter(|v|v["face"]==2).count(),2);
            assert_eq!(authority.iter().filter(|v|v["face"]==3).count(),1);
            assert_eq!(patch["sourceVertexAuthorityDenominator"],2);
            assert_eq!(patch["exactNativeElementIsolationReopened"],!owner.is_null());
            assert_eq!(patch["unobservedCapsAdded"],false);
            if !owner.is_null(){
                assert_eq!(patch["native"]["sourceFaces"],json!([1,2,2,3]));
                assert_eq!(patch["native"]["faceOwnership"],json!([[owner],[owner],[owner],[owner]]));
                let mut substituted=mixed.clone();
                substituted["nativeConnectedSubregions"][0]["nativeIndependentSurface"]["faceOwnership"]=json!([["unrelated"]]);
                assert!(materialize_source_regions(&substituted,&whole,2,128,&owner,&mut budget,&c).is_err());
            }
        }
    }

    #[test]
    fn partial_common_boundary_builds_real_crack_free_local_mesh_without_inventing_unobserved_caps(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let whole=json!([{"hypothesis":"body","sourceVertexIndices":[0,2,3],"sourceFaceIndices":[2],
            "surfaceBoundary":[{"localEdge":[0,1],"sourceFace":2,"adjacentSourceFace":1}],
            "native":{"vertices":[[0.,0.,0.],[0.,2.,0.],[-1.,1.,0.]],"triangles":[[0,1,2]]}}]);
        let mixed=json!({"nativeConnectedSubregions":[{"role":"body",
            "nativeIndependentSurface":{"frame":"part","units":"m","vertices":[[0.,2.,0.],[0.,1.,0.],[1.,1.,0.]],
                "triangles":[[0,1,2]],"sourceFaces":[1],"sourceSubcells":[0],
                "weightedOriginalVertexKeys":[[[2,2]],[[0,1],[2,1]],[[1,1],[2,1]]]},
            "boundary":[{"edge":[0,1],"sourceFace":1,"sourceSubcell":0}],
            "exactSameRoleWholeBoundaryLinks":[{"mixedBoundaryIndex":0,"wholeRegionIndex":0,"wholeBoundaryIndex":0,
                "wholeDirectedOriginalVertices":[0,2],"wholeParameterNumerators":[2,1],"wholeParameterDenominator":2}]}]});
        let result=materialize(&mixed,&whole,2,128,&mut b,&c).unwrap();
        let product=&result["patches"][0]["attachment"];
        assert_eq!(product["state"],"independently-verified-local-attached-surface");
        assert_eq!(product["native"]["triangles"].as_array().unwrap().len(),3);
        assert_eq!(product["remainingOpenBoundary"].as_array().unwrap().len(),5);
        assert_eq!(product["wholeSourceFacesReplacedInLocalView"],json!([2]));
        assert_eq!(product["unobservedCapsAdded"],false);
        let body_candidate=json!({"actualLocallyAttachedMeasuredSurfaces":result});
        let selector=json!({"measuredAttachmentRegion":0,
            "measuredAttachmentGeometrySha256":body_candidate["actualLocallyAttachedMeasuredSurfaces"]["patches"][0]["geometryDigest"]});
        let body=selected_body(&body_candidate,&selector,&json!({"characterForm":"actual-form"}),&mut b,&c).unwrap();
        assert_eq!(body["components"][0]["id"],"body-measured-local-attachment-0");
        assert_eq!(body["characterForm"],"actual-form");
        let scope=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":128,"maximumSourceFaces":128,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":8,"localAttachmentGlb":selector,"glb":{"maximumCoordinateShiftMetres":0.00001,
                "maximumReopenedIntersectionPairs":128,"maximumEncodedBytes":1048576}});
        let exported=super::super::independent_body::export_local_attachment(&body_candidate,&Value::Null,&scope,&mut b,&c).unwrap();
        assert!(exported["glb"].is_object());
        assert_eq!(exported["glbVerification"]["state"],"geometry-only-body-glb-independently-reopened");
        assert_eq!(exported["glbVerification"]["sourceSurface"],"local-measured-attachment");
        assert_eq!(exported["glbVerification"]["wholeCharacterCoverageCertified"],false);
        let mut substituted=body_candidate;
        substituted["actualLocallyAttachedMeasuredSurfaces"]["patches"][0]["attachment"]["native"]["vertices"][0][0]=json!(0.1);
        assert!(selected_body(&substituted,&selector,&Value::Null,&mut b,&c).is_err());
        assert!(super::super::independent_body::export_local_attachment(&substituted,&Value::Null,&scope,&mut b,&c).is_err());
        let mut two=mixed.clone();
        two["nativeConnectedSubregions"].as_array_mut().unwrap().push(json!({"role":"body",
            "nativeIndependentSurface":{"frame":"part","units":"m","vertices":[[0.,1.,0.],[0.,0.,0.],[1.,0.,0.]],
                "triangles":[[0,1,2]],"sourceFaces":[1],"sourceSubcells":[4],
                "weightedOriginalVertexKeys":[[[0,1],[2,1]],[[0,2]],[[0,1],[1,1]]]},
            "boundary":[{"edge":[0,1],"sourceFace":1,"sourceSubcell":4}],
            "exactSameRoleWholeBoundaryLinks":[{"mixedBoundaryIndex":0,"wholeRegionIndex":0,"wholeBoundaryIndex":0,
                "wholeDirectedOriginalVertices":[0,2],"wholeParameterNumerators":[1,0],"wholeParameterDenominator":2}]}));
        let both=materialize(&two,&whole,2,128,&mut b,&c).unwrap();
        assert_eq!(both["patches"].as_array().unwrap().len(),1);
        assert_eq!(both["patches"][0]["mixedRegionIndices"],json!([0,1]));
        assert_eq!(both["patches"][0]["attachment"]["native"]["triangles"].as_array().unwrap().len(),4);
        assert_eq!(both["patches"][0]["attachment"]["attachedDirectedEdges"].as_array().unwrap().len(),2);
        let mut changed=mixed;
        changed["nativeConnectedSubregions"][0]["exactSameRoleWholeBoundaryLinks"][0]["wholeDirectedOriginalVertices"]=json!([2,0]);
        assert!(materialize(&changed,&whole,2,128,&mut b,&c).is_err());
    }
}
