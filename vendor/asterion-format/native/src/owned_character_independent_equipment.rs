//! Independently reusable observed element geometry, separate from the body.
//! Preserve every qualified original whole face and measured child, weld
//! only exact original weighted vertex identities, and never synthesize caps.
use super::{count,size,attachment};
use super::super::{tuple,Point};
use crate::{native_geometry::{exact_affine_enclosure,Bvh},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Key=Vec<(usize,usize)>;
fn rows(value:&Value)->Result<&[Value]>{value.as_array().map(Vec::as_slice).ok_or_else(||"E_BINDING: original equipment geometry collection".into())}
fn key(value:&Value,n:usize)->Result<Key>{
    let source=rows(value)?;
    if !(1..=3).contains(&source.len()){return Err("E_BINDING: exact weighted element vertex ancestry".into());}
    let mut result=Vec::new();let mut sum=0usize;
    for row in source{
        let pair=rows(row)?;if pair.len()!=2{return Err("E_BINDING: actual element vertex numerator".into());}
        let (id,w)=(count(&pair[0])?,count(&pair[1])?);
        if w==0||w>n||result.last().is_some_and(|v:&(usize,usize)|v.0>=id){return Err("E_BINDING: positive distinct ordered source coefficients".into());}
        sum=sum.checked_add(w).ok_or("E_LIMIT: exact element weight sum")?;result.push((id,w));
    }
    if sum!=n{return Err("E_BINDING: exact element source coefficient partition".into());}
    Ok(result)
}
fn face(value:&Value,len:usize)->Result<[usize;3]>{
    let row=rows(value)?;if row.len()!=3{return Err("E_BINDING: actual element triangle arity".into());}
    let f=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
    if f.iter().any(|&v|v>=len)||f[0]==f[1]||f[1]==f[2]||f[2]==f[0]{return Err("E_BINDING: actual element oriented vertex incidence".into());}
    Ok(f)
}
fn point(k:&Key,n:usize,source:&[Point],b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let mut coords=[[0.;3];3];let mut weights=[0.;3];
    for (i,&(id,w)) in k.iter().enumerate(){b.charge(32,c)?;coords[i]=*source.get(id).ok_or("E_BINDING: exact original equipped-shell vertex")?;weights[i]=w as f64/n as f64;}
    let mut p=[0.;3];
    for axis in 0..3{
        let [lo,hi]=exact_affine_enclosure(&coords.map(|v|v[axis]),&weights,0.,b,c)?;
        if lo!=hi{return Err("E_EVIDENCE: exact measured source element vertex cannot be materialized without displacement".into());}
        p[axis]=lo;
    }
    Ok(p)
}
fn chart_coordinates(keys:[&Key;3],source:[usize;3])->Result<[[usize;3];3]>{
    let mut barycentric=[[0;3];3];
    for (k,key) in keys.into_iter().enumerate(){
        for &(id,w) in key{
            let i=source.iter().position(|&v|v==id).ok_or("E_BINDING: actual element vertex ancestry leaves original oriented face")?;
            barycentric[k][i]=w;
        }
    }
    Ok(barycentric)
}
fn chart_area(barycentric:[[usize;3];3])->Result<i128>{
    // `Mesh::append` obtains the numerators from its bounded exact keys.
    let [[ax,ay],[bx,by],[cx,cy]]=barycentric.map(|v|[v[1] as i128,v[2] as i128]);
    let area=(bx-ax)*(cy-ay)-(by-ay)*(cx-ax);
    if area<=0{return Err("E_EVIDENCE: source element face orientation or degeneracy changed".into());}
    Ok(area)
}
struct Mesh{
    vertices:Vec<Point>,keys:Vec<Key>,faces:Vec<[usize;3]>,authority:Vec<Value>,
    lookup:BTreeMap<Key,usize>,whole_area:BTreeMap<usize,i128>,
    child_keys:BTreeMap<(usize,usize),[Key;3]>,parts:usize,source_vertices:usize,source_faces:usize,
}
impl Mesh{
    fn new()->Self{Self{vertices:Vec::new(),keys:Vec::new(),faces:Vec::new(),authority:Vec::new(),lookup:BTreeMap::new(),
        whole_area:BTreeMap::new(),child_keys:BTreeMap::new(),parts:0,source_vertices:0,source_faces:0}}
    fn append(&mut self,native:&Value,keys:&[Value],authority:&[Value],source:&[Point],source_faces:&[[usize;3]],n:usize,
        frame:&Value,owner:&Value,limits:[usize;3],b:&mut Budget,c:&AtomicBool)->Result<()>{
        if native["frame"]!=*frame||native["units"]!="m"{return Err("E_BINDING: actual element source frame and metre units".into());}
        let positions=rows(&native["vertices"])?;let triangles=rows(&native["triangles"])?;let ownership=rows(&native["faceOwnership"])?;
        if positions.is_empty()||triangles.is_empty()||positions.len()!=keys.len()||triangles.len()!=authority.len()||triangles.len()!=ownership.len(){
            return Err("E_BINDING: complete actual independent element source incidence".into());
        }
        self.parts=self.parts.checked_add(1).ok_or("E_LIMIT: element source parts")?;
        self.source_vertices=self.source_vertices.checked_add(positions.len()).ok_or("E_LIMIT: element source vertices")?;
        self.source_faces=self.source_faces.checked_add(triangles.len()).ok_or("E_LIMIT: element source faces")?;
        if self.parts>limits[0]||self.source_vertices>limits[1]||self.source_faces>limits[2]{return Err("E_LIMIT: actual independent equipment source grant".into());}
        b.reserve(u64::try_from(positions.len())?.checked_mul(384)
            .and_then(|v|v.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(1024)?))
            .ok_or("E_LIMIT: actual assembled element storage and provenance")?)?;
        let mut remap=Vec::new();remap.try_reserve_exact(positions.len())?;
        let mut local=BTreeSet::new();
        for (p,record) in positions.iter().zip(keys){
            let k=key(record,n)?;let q=tuple::<3>(p)?;
            if q!=point(&k,n,source,b,c)?{return Err("E_EVIDENCE: measured element geometry changed its exact source vertex".into());}
            let id=if let Some(&v)=self.lookup.get(&k){if self.vertices[v]!=q{return Err("E_BINDING: conflicting element source point".into());}v}
                else{let v=self.vertices.len();self.vertices.push(q);self.keys.push(k.clone());self.lookup.insert(k,v);v};
            if !local.insert(id){return Err("E_BINDING: duplicate original vertex inside one element chart".into());}
            remap.push(id);
        }
        for ((tri,receipt),class) in triangles.iter().zip(authority).zip(ownership){
            b.charge(128,c)?;
            if class!=&json!([owner]){return Err("E_SCOPE: no body or other element may enter independent equipment".into());}
            let f=face(tri,remap.len())?.map(|v|remap[v]);let original=count(&receipt["face"])?;
            let original_triangle=*source_faces.get(original).ok_or("E_BINDING: actual original equipped-shell face")?;
            let k=f.map(|v|&self.keys[v]);let chart=chart_coordinates(k,original_triangle)?;let area=chart_area(chart)?;
            if receipt["kind"]=="exact-whole-face-refinement"&&
                (receipt["sourceBarycentricDenominator"]!=json!(n)||receipt["sourceBarycentricNumerators"]!=json!(chart)){
                return Err("E_EVIDENCE: refined equipment facet does not match the actual oriented original chart".into());
            }
            match receipt["kind"].as_str(){
                Some("measured-child")=>{
                    let id=(original,count(&receipt["subcell"])?);let mut actual=k.map(|v|(*v).clone());actual.sort();
                    if area!=1||self.child_keys.insert(id,actual).is_some(){return Err("E_EVIDENCE: duplicate or changed exact source child incidence".into());}
                },
                Some("exact-whole-face-refinement"|"whole-face")=>{
                    let value=self.whole_area.entry(original).or_default();
                    *value=value.checked_add(area).ok_or("E_LIMIT: exact original element coverage")?;
                    if *value>(n as i128)*(n as i128){return Err("E_EVIDENCE: original whole element face overcovered".into());}
                },
                _=>return Err("E_BINDING: actual element facet source authority".into()),
            }
            self.faces.push(f);self.authority.push(receipt.clone());
        }
        Ok(())
    }
}
fn unresolved(state:&str,assemblies:Value)->Value{
    json!({"schema":"asterion.character-independent-equipment-representation/1","state":state,
        "nativeEquipment":null,"glb":null,"measuredRegionAssemblies":assemblies,
        "rawIndependentInputsRetained":true,"wholeElementCoverageCertified":false,"canonicalMutation":false})
}
#[allow(clippy::too_many_arguments)]
pub(super) fn compose(regions:&Value,partial:&Value,vertices:&[Point],triangles:&[[usize;3]],n:usize,
    request:&Value,membership:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        if policy["schema"]!="asterion.character-independent-equipment-composition-policy/1"{return Err("E_SCOPE: enrolled independent equipment geometry and resource authority".into());}
        let owner=&membership["existingEquipment"]["elementIdentity"];
        if owner.as_str().is_none_or(|v|v.is_empty()||v.len()>256)||n==0||n>1<<20{return Err("E_SCOPE: existing named equipment and exact source chart".into());}
        let frame=&request["frame"];let limits=[size(&policy["maximumSourceParts"])?,size(&policy["maximumSourceVertices"])?,size(&policy["maximumSourceFaces"])?];
        let pairs=size(&policy["maximumCrossIntersectionPairs"])?;
        let conflicts=size(&policy["maximumConflictPairs"])?;
        if limits[0]>16384||limits[1]>524288||limits[2]>1048576||pairs>16_777_216||conflicts>65536||size(&policy["maximumOutputParts"])? >16384{
            return Err("E_LIMIT: actual independent equipment geometry grant".into());
        }
        let mut expected_whole=BTreeSet::new();let mut expected_children=BTreeMap::new();
        for region in rows(regions)?{
            if region["hypothesis"]!="separable-equipment"{continue;}
            if region["existingEquipmentIdentity"]!=*owner{return Err("E_BINDING: original whole equipment identity changed".into());}
            for v in rows(&region["sourceFaceIndices"])?{b.charge(16,c)?;b.reserve(96)?;if !expected_whole.insert(count(v)?){return Err("E_BINDING: duplicated whole equipment original".into());}}
        }
        if !partial.is_null(){
            for group in rows(&partial["nativeConnectedSubregions"])?{
                if group["role"]!="separable-equipment"{continue;}
                let native=&group["nativeIndependentSurface"];let keys=rows(&native["weightedOriginalVertexKeys"])?;
                let parents=rows(&native["sourceFaces"])?;let subcells=rows(&native["sourceSubcells"])?;let tris=rows(&native["triangles"])?;
                if parents.len()!=tris.len()||subcells.len()!=tris.len(){return Err("E_BINDING: actual measured child evidence incidence".into());}
                for ((tri,parent),cell) in tris.iter().zip(parents).zip(subcells){
                    b.charge(96,c)?;b.reserve(768)?;
                    let ids=face(tri,keys.len())?;let mut original=[key(&keys[ids[0]],n)?,key(&keys[ids[1]],n)?,key(&keys[ids[2]],n)?];original.sort();
                    let id=(count(parent)?,count(cell)?);
                    if expected_whole.contains(&id.0)||expected_children.insert(id,original).is_some(){return Err("E_BINDING: incompatible original equipment evidence population".into());}
                }
            }
        }
        if expected_whole.is_empty()&&expected_children.is_empty(){return Ok(unresolved("unresolved-no-independently-measured-equipment",Value::Null));}
        let assemblies=attachment::materialize_equipment_regions(partial,regions,n,pairs,owner,b,c)?;
        let used=assemblies.get("actualIndependentIntersectionPairs").map(count).transpose()?.unwrap_or(0);
        let remaining=pairs.checked_sub(used).ok_or("E_LIMIT: cumulative equipment geometry proof grant")?;
        let mut mesh=Mesh::new();let mut replaced=BTreeSet::new();
        if assemblies["patches"].as_array().is_some_and(|patches|patches.iter().any(|patch|patch["attachment"]["state"]!="independently-verified-measured-source-region")){
            return Ok(unresolved("unresolved-measured-equipment-source-region-assembly",assemblies));
        }
        if let Some(patches)=assemblies["patches"].as_array(){
            for patch in patches{
                let surface=&patch["attachment"];
                if surface["role"]!="separable-equipment"||surface["existingEquipmentIdentity"]!=*owner||count(&surface["sourceVertexAuthorityDenominator"])?!=n{
                    return Err("E_BINDING: actual independent named element source region".into());
                }
                for v in rows(&surface["wholeSourceRegionsReplaced"])?{
                    let i=count(v)?;let region=rows(regions)?.get(i).ok_or("E_BINDING: actual replaced equipment region")?;
                    if region["hypothesis"]!="separable-equipment"||!replaced.insert(i){return Err("E_BINDING: original equipment chart replaced twice or by body".into());}
                }
                mesh.append(&surface["native"],rows(&surface["sourceVertexAuthority"])?,rows(&surface["sourceFaceAuthority"])?,
                    vertices,triangles,n,frame,owner,limits,b,c)?;
            }
        }
        for (i,region) in rows(regions)?.iter().enumerate(){
            if region["hypothesis"]!="separable-equipment"||replaced.contains(&i){continue;}
            let ids=rows(&region["sourceVertexIndices"])?;let fs=rows(&region["sourceFaceIndices"])?;
            let retained=u64::try_from(ids.len())?.checked_mul(192)
                .and_then(|v|v.checked_add(u64::try_from(fs.len()).ok()?.checked_mul(256)?))
                .ok_or("E_LIMIT: retained whole element incidence")?;
            b.reserve(retained)?;
            let keys=ids.iter().map(|id|json!([[id,n]])).collect::<Vec<_>>();
            let authority=fs.iter().map(|id|json!({"kind":"whole-face","face":id,"region":i})).collect::<Vec<_>>();
            mesh.append(&region["native"],&keys,&authority,vertices,triangles,n,frame,owner,limits,b,c)?;
            drop(keys);drop(authority);b.release(retained);
        }
        let total=(n as i128)*(n as i128);
        if mesh.whole_area.len()!=expected_whole.len()||expected_whole.iter().any(|id|mesh.whole_area.get(id)!=Some(&total))||mesh.child_keys!=expected_children{
            return Err("E_EVIDENCE: independently reread equipment must preserve every original qualified whole face and child exactly once".into());
        }
        let Some(boundary)=super::independent_body::verify_attachment_topology(&mesh.faces,&mesh.vertices,b,c)?else{
            return Ok(unresolved("unresolved-nonmanifold-independent-equipment",assemblies));
        };
        let tree=Bvh::build(mesh.faces.len(),4,|i|Ok(mesh.faces[i].map(|v|mesh.vertices[v])),b,c)?;
        let (tested,hits)=tree.surface_intersections(&mesh.faces,remaining,conflicts,b,c)?;
        if !hits.is_empty(){
            let mut result=unresolved("unresolved-intersecting-independent-equipment",assemblies);
            result["conflicts"]=json!(hits);result["actualIndependentIntersectionPairs"]=json!(used+tested);return Ok(result);
        }
        let resident=tree.resident_bytes();drop(tree);b.release(resident);
        let native_staging=u64::try_from(mesh.vertices.len())?.checked_mul(768)
            .and_then(|v|v.checked_add(u64::try_from(mesh.faces.len()).ok()?.checked_mul(1024)?))
            .ok_or("E_LIMIT: actual independent element serialization")?;
        b.reserve(native_staging)?;
        let source_faces=mesh.authority.iter().map(|v|&v["face"]).collect::<Vec<_>>();
        let mut native=json!({"name":"observed-equipment","frame":frame,"units":"m","space":"world","deformation":"final",
            "vertices":mesh.vertices,"triangles":mesh.faces,"sourceFaces":source_faces,"sourceVertexWeights":mesh.keys,
            "sourceVertexAuthorityDenominator":n,"sourceFaceAuthority":mesh.authority,
            "faceOwnership":vec![vec![owner];mesh.faces.len()]});
        let reopened=crate::owned_element::isolate(&native,owner,b,c)?;
        for field in ["vertices","triangles","sourceFaces","sourceVertexWeights","sourceVertexAuthorityDenominator","sourceFaceAuthority","faceOwnership"]{
            if reopened[field]!=native[field]{return Err("E_EVIDENCE: native element consumer changed actual original geometry or authority".into());}
        }
        native=reopened;b.release(native_staging);
        let (glb,proof)=if request["includeIndependentEquipmentGlb"]==true{
            if policy["glb"].is_null(){return Err("E_SCOPE: independently enrolled conventional element conversion".into());}
            let staging=crate::native_program::value_bytes(&native,b.max_bytes.saturating_sub(b.live_bytes),0)?
                .checked_add(4096).ok_or("E_LIMIT: actual portable equipment adapter")?;
            b.reserve(staging)?;
            let scene=json!({"schema":"asterion.character-independent-observed-equipment-mesh/1","frame":frame,"units":"m","space":"world","deformation":"final",
                "materials":[],"components":[{"id":"observed-equipment","vertices":native["vertices"],"triangles":native["triangles"]}]});
            let result=super::independent_body::export_equipment_geometry(&scene,policy,b,c)?;
            drop(scene);b.release(staging);result
        }else{(Value::Null,Value::Null)};
        let mut result=json!({"schema":"asterion.character-independent-equipment-representation/1",
            "state":"independently-verified-observed-element-geometry","existingEquipmentIdentity":owner,
            "characterForm":membership["characterForm"],"registeredPoseSha256":membership["registeredPoseSha256"],
            "equippedConfigurationSha256":membership["equippedConfigurationSha256"],"sourceVertexAuthorityDenominator":n,
            "remainingOpenBoundary":boundary,"allBoundaryEdgesClosed":boundary.is_empty(),
            "actualIndependentIntersectionPairs":used+tested,"qualifiedOriginalWholeFaces":expected_whole.len(),
            "qualifiedOriginalChildren":expected_children.len(),"exactNativeElementIsolationReopened":true,
            "unobservedCapsAdded":false,"wholeElementCoverageCertified":false,"actualRigOrMaterialsAcquired":false,"canonicalMutation":false});
        result["nativeEquipment"]=native;result["sourceFaceAuthority"]=Value::Array(mesh.authority);
        result["measuredRegionAssemblies"]=assemblies;result["glb"]=glb;result["glbVerification"]=proof;Ok(result)
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;Ok(result)
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn measured_element_child_and_refined_whole_face_share_original_seam_without_duplicate_or_body(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let points=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.],[-1.,1.,0.],[-2.,0.,0.],[0.,0.,1.]];
        let faces=[[0,1,5],[0,1,2],[0,2,3],[0,3,4]];
        let owner=json!("existing-equipment");
        let regions=json!([{"hypothesis":"separable-equipment","existingEquipmentIdentity":owner,
            "sourceVertexIndices":[0,2,3,4],"sourceFaceIndices":[2,3],
            "surfaceBoundary":[{"localEdge":[0,1],"sourceFace":2,"adjacentSourceFace":1}],
            "native":{"frame":"world","units":"m","vertices":[points[0],points[2],points[3],points[4]],
                "triangles":[[0,1,2],[0,2,3]],"faceOwnership":[[owner],[owner]]}},
            {"hypothesis":"body","sourceVertexIndices":[0,1,5],"sourceFaceIndices":[0],
                "native":{"frame":"world","units":"m","vertices":[points[0],points[1],points[5]],"triangles":[[0,1,2]]}}]);
        let partial=json!({"nativeConnectedSubregions":[{"role":"separable-equipment",
            "nativeIndependentSurface":{"frame":"world","units":"m","vertices":[[0.,2.,0.],[0.,1.,0.],[1.,1.,0.]],
                "triangles":[[0,1,2]],"sourceFaces":[1],"sourceSubcells":[0],"faceOwnership":[[owner]],
                "weightedOriginalVertexKeys":[[[2,2]],[[0,1],[2,1]],[[1,1],[2,1]]]},
            "boundary":[{"edge":[0,1],"sourceFace":1,"sourceSubcell":0}],
            "exactSameRoleWholeBoundaryLinks":[{"mixedBoundaryIndex":0,"wholeRegionIndex":0,"wholeBoundaryIndex":0,
                "wholeDirectedOriginalVertices":[0,2],"wholeParameterNumerators":[2,1],"wholeParameterDenominator":2}]}]});
        let request=json!({"frame":"world","composeIndependentEquipment":true,"includeIndependentEquipmentGlb":true});
        let membership=json!({"existingEquipment":{"elementIdentity":owner},"characterForm":"fixture"});
        let policy=json!({"schema":"asterion.character-independent-equipment-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":64,"maximumSourceFaces":64,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":8,"glb":{"maximumCoordinateShiftMetres":0.0001,"maximumReopenedIntersectionPairs":128,"maximumEncodedBytes":1048576}});
        let out=compose(&regions,&partial,&points,&faces,2,&request,&membership,&policy,&mut b,&c).unwrap();
        assert_eq!(out["state"],"independently-verified-observed-element-geometry");
        assert_eq!(out["qualifiedOriginalWholeFaces"],2);
        assert_eq!(out["qualifiedOriginalChildren"],1);
        let element=&out["nativeEquipment"];
        assert_eq!(element["sourceFaces"],json!([1,2,2,3]));
        assert_eq!(element["sourceVertexAuthorityDenominator"],2);
        assert_eq!(element["sourceFaceAuthority"],out["sourceFaceAuthority"]);
        assert_eq!(element["sourceFaceAuthority"][0]["kind"],"measured-child");
        assert_eq!(element["sourceFaceAuthority"][0]["subcell"],0);
        let reopened=crate::owned_element::isolate(element,&owner,&mut b,&c).unwrap();
        for field in ["sourceFaces","sourceVertexWeights","sourceVertexAuthorityDenominator","sourceFaceAuthority"]{
            assert_eq!(reopened[field],element[field]);
        }
        let mut wrong_denominator=element.clone();wrong_denominator["sourceVertexAuthorityDenominator"]=json!(4);
        assert!(crate::owned_element::isolate(&wrong_denominator,&owner,&mut b,&c).is_err());
        let mut wrong_face=element.clone();wrong_face["sourceFaceAuthority"][0]["face"]=json!(0);
        assert!(crate::owned_element::isolate(&wrong_face,&owner,&mut b,&c).is_err());
        let refined=element["sourceFaceAuthority"].as_array().unwrap().iter()
            .position(|row|row["kind"]=="exact-whole-face-refinement").unwrap();
        let mut wrong_chart=element.clone();
        wrong_chart["sourceFaceAuthority"][refined]["sourceBarycentricNumerators"]=json!([[2,0,0],[2,0,0],[2,0,0]]);
        assert!(crate::owned_element::isolate(&wrong_chart,&owner,&mut b,&c).is_err());
        let mut wrong_chart=element.clone();
        wrong_chart["sourceFaceAuthority"][refined]["sourceBarycentricNumerators"]=json!([[2,0,0],[0,2,0],[0,0,2]]);
        assert!(crate::owned_element::isolate(&wrong_chart,&owner,&mut b,&c).is_err());
        let mut missing=element.clone();missing.as_object_mut().unwrap().remove("sourceFaceAuthority");
        assert!(crate::owned_element::isolate(&missing,&owner,&mut b,&c).is_err());
        assert_eq!(out["glbVerification"]["state"],"geometry-only-equipment-glb-independently-reopened");
        assert_eq!(out["unobservedCapsAdded"],false);
        assert_eq!(out["wholeElementCoverageCertified"],false);
        let mut changed=partial.clone();
        changed["nativeConnectedSubregions"][0]["nativeIndependentSurface"]["vertices"][2]=json!([1.,1.,0.25]);
        let rejected=compose(&regions,&changed,&points,&faces,2,&request,&membership,&policy,&mut b,&c);
        assert!(rejected.is_err()||rejected.unwrap()["nativeEquipment"].is_null());
    }

    #[test]
    fn actual_element_composes_whole_originals_without_body_and_independently_reopens(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let points=[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.],[0.,0.,1.]];
        let faces=[[0,1,2],[0,2,3],[0,1,4]];
        let owner=json!("existing-equipment");
        let regions=json!([
            {"hypothesis":"separable-equipment","existingEquipmentIdentity":owner,"sourceVertexIndices":[0,1,2,3],
                "sourceFaceIndices":[0,1],"native":{"frame":"world","units":"m","vertices":[points[0],points[1],points[2],points[3]],
                    "triangles":[[0,1,2],[0,2,3]],"faceOwnership":[[owner],[owner]]}},
            {"hypothesis":"body","sourceVertexIndices":[0,1,4],"sourceFaceIndices":[2],
                "native":{"frame":"world","units":"m","vertices":[points[0],points[1],points[4]],"triangles":[[0,1,2]]}}]);
        let request=json!({"frame":"world","composeIndependentEquipment":true,"includeIndependentEquipmentGlb":true});
        let membership=json!({"existingEquipment":{"elementIdentity":owner},"characterForm":"fixture"});
        let policy=json!({"schema":"asterion.character-independent-equipment-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":64,"maximumSourceFaces":64,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":8,"glb":{"maximumCoordinateShiftMetres":0.0001,"maximumReopenedIntersectionPairs":128,"maximumEncodedBytes":1048576}});
        let out=compose(&regions,&Value::Null,&points,&faces,2,&request,&membership,&policy,&mut b,&c).unwrap();
        assert_eq!(out["state"],"independently-verified-observed-element-geometry");
        assert_eq!(out["nativeEquipment"]["triangles"],json!([[0,1,2],[0,2,3]]));
        assert_eq!(out["nativeEquipment"]["sourceFaces"],json!([0,1]));
        assert_eq!(out["nativeEquipment"]["isolation"]["bodyGeometryIncluded"],false);
        assert_eq!(out["allBoundaryEdgesClosed"],false);
        assert_eq!(out["wholeElementCoverageCertified"],false);
        assert!(!out["glb"].is_null());
        let mut forged=regions.clone();forged[0]["native"]["vertices"][0]=json!([0.,0.,0.25]);
        assert!(compose(&forged,&Value::Null,&points,&faces,2,&request,&membership,&policy,&mut b,&c).is_err());
        let mut forged=regions.clone();forged[0]["native"]["faceOwnership"][0]=json!(["different-element"]);
        assert!(compose(&forged,&Value::Null,&points,&faces,2,&request,&membership,&policy,&mut b,&c).is_err());
    }
}
