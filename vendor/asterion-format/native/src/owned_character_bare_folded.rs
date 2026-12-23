//! Compare displaced, independently triangulated original 3D folded charts
//! without a height-field projection, deformation, meshing, or vertex weld.
//! A certified result selects one unchanged source as an equivalent bounded
//! working representation, with all original alternatives retained.
use super::{count,observe,near_support,partial_support,Backprojected,BareRays,ExactPatch,Face,FitCheck,Interval,Mesh,Pair,Point,RegionMap,Settings};
use super::super::chart_links::ChartLinks;
use crate::{native_geometry::{Bvh,RationalVertex},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Triangle=[Point;3];
const TARGET_GRID:u32=1<<24;

fn project_weights(p:Point,t:Triangle)->Vec<[f64;3]>{
    let sub=|a:Point,b:Point|std::array::from_fn(|i|a[i]-b[i]);
    let dot=|a:Point,b:Point|a.into_iter().zip(b).map(|(s,t)|s*t).sum::<f64>();
    let quantize=|weights:[f64;3]|{
        let scale=f64::from(TARGET_GRID);
        let a=(weights[0].clamp(0.,1.)*scale).floor() as u32;
        let z=((weights[1].clamp(0.,1.)*scale).floor() as u32).min(TARGET_GRID-a);
        [a,z,TARGET_GRID-a-z].map(|v|f64::from(v)/scale)
    };
    let mut proposals=Vec::with_capacity(4);
    let u=sub(t[1],t[0]);let v=sub(t[2],t[0]);let r=sub(p,t[0]);
    let (a,z,w)=(dot(u,u),dot(u,v),dot(v,v));let denominator=a*w-z*z;
    if denominator.is_finite()&&denominator>0.{
        let (x,y)=(dot(r,u),dot(r,v));let j=(w*x-z*y)/denominator;let k=(a*y-z*x)/denominator;
        if j.is_finite()&&k.is_finite()&&j>=0.&&k>=0.&&j+k<=1.{proposals.push(quantize([1.-j-k,j,k]));}
    }
    for i in 0..3{
        let j=(i+1)%3;let edge=sub(t[j],t[i]);let length=dot(edge,edge);
        if length>0.&&length.is_finite(){
            let q=(dot(sub(p,t[i]),edge)/length).clamp(0.,1.);
            if q.is_finite(){let mut w=[0.;3];w[i]=1.-q;w[j]=q;proposals.push(quantize(w));}
        }
    }
    proposals
}

fn normal(t:Triangle)->[Interval;3]{
    let vertices=t.map(|p|p.map(Interval::exact));
    let a:[Interval;3]=std::array::from_fn(|i|vertices[1][i].sub(vertices[0][i]));
    let z:[Interval;3]=std::array::from_fn(|i|vertices[2][i].sub(vertices[0][i]));
    std::array::from_fn(|i|a[(i+1)%3].mul(z[(i+2)%3]).sub(a[(i+2)%3].mul(z[(i+1)%3])))
}
fn similarly_oriented(a:[Interval;3],z:[Interval;3])->bool{
    let dot=(0..3).fold(Interval::exact(0.),|sum,k|sum.add(a[k].mul(z[k])));
    let l1=|n:[Interval;3]|n.into_iter().fold(Interval::exact(0.),
        |sum,v|sum.add(Interval::exact(v.lo.abs().max(v.hi.abs()))));
    // An acute, definitely nonorthogonal orientation is required;
    // an anti-parallel return across a narrow fold cannot substitute.
    dot.finite()&&dot.lo>l1(a).mul(l1(z)).mul(Interval::exact(0.125)).hi
}
fn bbox(t:Triangle)->[[f64;2];3]{
    std::array::from_fn(|i|[t.iter().map(|p|p[i]).fold(f64::INFINITY,f64::min),
        t.iter().map(|p|p[i]).fold(f64::NEG_INFINITY,f64::max)])
}
fn topology(mesh:&Mesh,triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Option<(i64,usize)>>{
    if partial_support::shell(triangles,mesh.vertices.len(),b,c)?.is_none(){return Ok(None);}
    b.reserve(u64::try_from(triangles.len())?.checked_mul(448).ok_or("E_LIMIT: exact folded original topology census")?)?;
    let mut edges=BTreeMap::new();let mut boundary=BTreeMap::new();let mut visited=BTreeSet::new();
    for row in triangles{for i in 0..3{
        b.charge(48,c)?;
        let from=row[i];let to=row[(i+1)%3];
        edges.entry([from.min(to),from.max(to)]).and_modify(|(_,_,n)|*n+=1).or_insert((from,to,1usize));
    }}
    for &(a,z,n) in edges.values(){if n==1{boundary.insert(a,z);}}
    let mut loops=0;
    for &a in boundary.keys(){
        if visited.contains(&a){continue;}
        loops+=1;let mut p=a;
        loop{
            b.charge(48,c)?;
            if !visited.insert(p){if p!=a{return Ok(None);}break;}
            let Some(&next)=boundary.get(&p)else{return Ok(None);};p=next;
        }
    }
    Ok(Some((i64::try_from(mesh.vertices.len())?-i64::try_from(edges.len())?+i64::try_from(triangles.len())?,loops)))
}

fn cover(
    original:Triangle,opposite:&[(Triangle,[[f64;2];3],[Interval;3])],radius:f64,
    grid:u32,maximum_depth:usize,remaining:&mut usize,b:&mut Budget,c:&AtomicBool,
)->Result<Option<Vec<Value>>>{
    b.with_live_scope(|b|->Result<Option<Vec<Value>>>{
        let outward=normal(original);
        let mut active=vec![([[grid,0,0],[0,grid,0],[0,0,grid]],0usize,1u32)];
        let mut certified=Vec::new();
        while let Some((cell,depth,path))=active.pop(){
            if *remaining==0{return Ok(None);}
            *remaining-=1;b.charge(64,c)?;
            let true_points=cell.map(|p|RationalVertex::from_binary64_barycentric(original,
                p.map(|q|f64::from(q)/f64::from(grid)),b,c)).into_iter().collect::<Result<Vec<_>>>()?;
            let approximations=true_points.iter().map(|p|p.presentation(b,c).map(|v|v.0)).collect::<Result<Vec<_>>>()?;
            let approx=[approximations[0],approximations[1],approximations[2]];
            let envelope=bbox(approx);
            let mut hit=None;
            for (face,(target,bounds,direction)) in opposite.iter().enumerate(){
                b.charge(48,c)?;
                if (0..3).any(|i|Interval::exact(envelope[i][0]).sub(Interval::exact(radius*2.)).lo>bounds[i][1]||
                    Interval::exact(envelope[i][1]).add(Interval::exact(radius*2.)).hi<bounds[i][0])||
                    !similarly_oriented(outward,*direction){continue;}
                let mut witnesses=Vec::new();
                for (corner,p) in approx.into_iter().enumerate(){
                    let mut found=None;
                    for candidate in project_weights(p,*target){
                        let material=RationalVertex::from_binary64_barycentric(*target,candidate,b,c)?;
                        if material.within_coordinate_error(&true_points[corner],radius,b,c)?{found=Some(candidate);break;}
                    }
                    let Some(found)=found else{break;};witnesses.push(found);
                }
                if witnesses.len()==3{hit=Some((face,witnesses));break;}
            }
            if let Some((face,witnesses))=hit{
                b.reserve(1152)?;
                certified.push(json!({"sourceCellBarycentricNumerators":cell,"partitionPath":path,"targetFace":face,"targetCornerWeights":witnesses}));
            }else{
                if depth>=maximum_depth{return Ok(None);}
                let [a,z,q]=cell;
                let mid=|a:[u32;3],z:[u32;3]|std::array::from_fn(|i|(a[i]+z[i])/2);
                let [az,zq,qa]=[mid(a,z),mid(z,q),mid(q,a)];
                b.reserve(4*96)?;
                active.extend([([a,az,qa],depth+1,path*4),([az,z,zq],depth+1,path*4+1),
                    ([qa,zq,q],depth+1,path*4+2),([az,zq,qa],depth+1,path*4+3)]);
            }
        }
        Ok(Some(certified))
    }).and_then(|value|{
        if let Some(ref value)=value{
            for row in value{
                b.reserve(crate::native_program::value_bytes(row,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
            }
        }
        Ok(value)
    })
}

pub(super) fn retain(
    proofs:&[ExactPatch<'_>],originals:&[&Value],fit:&[usize],pairs:&[Pair<'_>],clouds:&[BareRays],mapping:&RegionMap,s:&Settings,
    half_tolerance:f64,maximum_depth:usize,maximum_cells:usize,near:f64,band:usize,b:&mut Budget,c:&AtomicBool,
)->Result<Option<Value>>{
    let answer=b.with_live_scope(|b|->Result<Option<Value>>{
        if proofs.len()<2||proofs.len()!=originals.len()||proofs.len()!=fit.len(){return Ok(None);}
        let original=&proofs[0];
        let mut meshes=Vec::new();let mut surfaces=Vec::new();let mut incidences=Vec::new();
        let mut expected_topology=None;
        for ((proof,raw),&ordinal) in proofs.iter().zip(originals).zip(fit){
            if proof.region!=original.region||proof.region_seed!=original.region_seed||proof.frame!=original.frame||
                pairs[ordinal].heldout||pairs[ordinal].root!=proof.root{ return Ok(None);}
            let Some(mesh)=near_support::mesh(proof,raw,&pairs[ordinal],&clouds[ordinal],mapping,s,b,c)?else{return Ok(None);};
            b.reserve(u64::try_from(mesh.faces.len())?.checked_mul(384).ok_or("E_LIMIT: multiview native orientable folded surfaces")?)?;
            let incidence=mesh.faces.iter().map(|face|face.vertices).collect::<Vec<_>>();
            let Some(signature)=topology(&mesh,&incidence,b,c)?else{return Ok(None);};
            if expected_topology.is_some_and(|previous|previous!=signature){return Ok(None);}
            expected_topology=Some(signature);
            surfaces.push(incidence.iter().map(|face|{
                let points=face.map(|v|mesh.vertices[v].xyz);
                (points,bbox(points),normal(points))
            }).collect::<Vec<_>>());
            incidences.push(incidence);meshes.push(mesh);
        }
        let mut evidence=Vec::new();let mut remaining=maximum_cells;
        let carrier=1u32<<maximum_depth;
        // Every source pair must agree in both directions. No transitive
        // chain may hide a thin opposing fold when combining >2 originals.
        let uncertainty=meshes.iter().map(|mesh|mesh.vertices.iter().map(|p|p.uncertainty).fold(0f64,f64::max)).collect::<Vec<_>>();
        for a in 0..meshes.len(){for z in a+1..meshes.len(){
            let effective=Interval::exact(half_tolerance).sub(Interval::exact(uncertainty[a])).sub(Interval::exact(uncertainty[z]));
            if !effective.finite()||effective.lo<=0.{return Ok(None);}
            for (from,to) in [(a,z),(z,a)]{
                let mut continuous=Vec::new();
                for (face,(triangle,_,_)) in surfaces[from].iter().enumerate(){
                    b.charge(32,c)?;
                    let Some(support)=cover(*triangle,&surfaces[to],effective.lo,carrier,maximum_depth,&mut remaining,b,c)?
                        else{return Ok(None);};
                    b.reserve(192)?;continuous.push(json!({"sourceFace":face,"partition":support}));
                }
                b.reserve(u64::try_from(meshes[from].faces.len())?.checked_mul(128).ok_or("E_LIMIT: original folded first-hit coverage")?)?;
                let mut counts=(0..meshes[from].faces.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
                let receipt=observe(&meshes[from],&incidences[from],&pairs[fit[to]],&clouds[fit[to]],mapping,
                    &mut counts,s,near,band,true,b,c)?;
                if count(&receipt["supportedFaces"])?!=meshes[from].faces.len()||receipt["contradictedFaces"]!=0{return Ok(None);}
                for (i,pair) in pairs.iter().enumerate().filter(|(_,pair)|pair.heldout){
                    let _=observe(&meshes[from],&incidences[from],pair,&clouds[i],mapping,&mut counts,s,near,band,false,b,c)?;
                }
                if counts.iter().any(|v|v.contradicted||v.heldout_pairs<s.min_check_pairs){return Ok(None);}
                b.reserve(1024)?;
                evidence.push(json!({"sourceFitOrdinal":from,"targetFitOrdinal":to,"continuousOrientedSurfaceCells":continuous,
                    "reciprocalOriginalFitDepth":receipt,"independentHeldoutReobservedEveryFace":true,
                    "maximumSourceMeasurementUncertaintyMetres":uncertainty[from],
                    "maximumTargetMeasurementUncertaintyMetres":uncertainty[to],
                    "remainingDirectedCoordinateAllowanceMetres":effective.lo}));
            }
        }}
        let size=crate::native_program::value_bytes(originals[0],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(size.checked_add(8192).ok_or("E_LIMIT: unchanged native folded representative and original proof")?)?;
        let mut out=originals[0].clone();
        out["checkedSurfaceFusion"]=json!({"schema":"asterion.character-checked-nonprojective-surface-agreement/1",
            "originalFits":proofs.iter().map(|p|json!({"pair":p.root,"originalSha256":p.media})).collect::<Vec<_>>(),
            "originalRepresentativeGeometryUnchanged":true,"completeOrientedBothDirections":true,
            "coobservedFitBankConnected":true,"dyadicSourceCellDenominator":carrier,"coordinateToleranceMetres":half_tolerance,
            "actualCellWork":maximum_cells-remaining,"compatibleOpenSurfaceTopology":expected_topology,
            "actualReciprocalContinuousAndOriginalDepthWitnesses":evidence,
            "unobservedFilled":false,"heldoutUsedForProposals":false,"canonicalMutation":false});
        Ok(Some(out))
    })?;
    if let Some(ref proof)=answer{b.reserve(crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    Ok(answer)
}

/// Preserve independently observed extensions around a real shared fold.
/// Only a wholly supported donor face may be omitted. Every retained face
/// is byte-identical to one enrolled original, and the local boundary uses
/// an exact reversed source edge, never a near weld.
pub(super) fn extend(
    proofs:&[ExactPatch<'_>],originals:&[&Value],fit:&[usize],pairs:&[Pair<'_>],clouds:&[BareRays],mapping:&RegionMap,s:&Settings,
    half_tolerance:f64,maximum_depth:usize,maximum_cells:usize,near:f64,band:usize,b:&mut Budget,c:&AtomicBool,
)->Result<Option<Value>>{
    let answer=b.with_live_scope(|b|->Result<Option<Value>>{
        if proofs.len()<2||proofs.len()!=originals.len()||proofs.len()!=fit.len(){return Ok(None);}
        let first=&proofs[0];
        let mut original_meshes=Vec::new();let mut original_faces=Vec::new();let mut banks=Vec::new();
        let mut uncertainty=Vec::new();
        for ((proof,raw),&anchor) in proofs.iter().zip(originals).zip(fit){
            if proof.frame!=first.frame||proof.region_seed!=first.region_seed||proof.region!=first.region||
                pairs[anchor].heldout||pairs[anchor].root!=proof.root{return Ok(None);}
            let Some(real)=near_support::mesh(proof,raw,&pairs[anchor],&clouds[anchor],mapping,s,b,c)?else{return Ok(None);};
            b.reserve(u64::try_from(real.faces.len())?.checked_mul(384).ok_or("E_LIMIT: exact registered folded sources")?)?;
            let faces=real.faces.iter().map(|r|r.vertices).collect::<Vec<_>>();
            if topology(&real,&faces,b,c)?.is_none(){return Ok(None);}
            let bank=faces.iter().map(|face|{
                let t=face.map(|v|real.vertices[v].xyz);(t,bbox(t),normal(t))
            }).collect::<Vec<_>>();
            uncertainty.push(real.vertices.iter().map(|p|p.uncertainty).fold(0f64,f64::max));
            banks.push(bank);original_faces.push(faces);original_meshes.push(real);
        }
        let mut retained=Vec::new();let mut omitted=Vec::new();let mut remaining=maximum_cells;
        let grid=1u32<<maximum_depth;
        for (source,bank) in banks.iter().enumerate(){
            if source==0{retained.extend((0..bank.len()).map(|face|(source,face)));continue;}
            let mut registered=Vec::new();
            b.reserve(u64::try_from(bank.len())?.checked_mul(192).ok_or("E_LIMIT: independent folded extension reciprocal evidence")?)?;
            let mut counts=(0..bank.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
            let reciprocal=observe(&original_meshes[source],&original_faces[source],&pairs[fit[0]],&clouds[fit[0]],mapping,
                &mut counts,s,near,band,true,b,c)?;
            for (anchor,pair) in pairs.iter().enumerate().filter(|(_,p)|p.heldout){
                let receipt=observe(&original_meshes[source],&original_faces[source],pair,&clouds[anchor],mapping,
                    &mut counts,s,near,band,false,b,c)?;
                registered.push(receipt);
            }
            let measured_allowance=Interval::exact(half_tolerance).sub(Interval::exact(uncertainty[source]))
                .sub(Interval::exact(uncertainty[0]));
            let mut source_count=0usize;let mut actual_omissions=Vec::new();
            for (face,(triangle,_,_)) in bank.iter().enumerate(){
                b.charge(64,c)?;
                let observed=&counts[face];
                let possibly_duplicate=measured_allowance.finite()&&measured_allowance.lo>0.&&!observed.contradicted&&
                    observed.fit_count>=s.min_fit_pixels&&observed.heldout_pairs>=s.min_check_pairs;
                if possibly_duplicate&&remaining!=0{
                    if let Some(witness)=cover(*triangle,&banks[0],measured_allowance.lo,grid,maximum_depth,&mut remaining,b,c)?{
                        b.reserve(1024)?;
                        actual_omissions.push(json!({"sourceFace":face,"coveredByPrimaryCells":witness,"directReciprocalFitPixels":observed.fit_count,
                            "independentHeldoutPairs":observed.heldout_pairs}));
                        continue;
                    }
                }
                b.reserve(32)?;retained.push((source,face));source_count+=1;
            }
            if source_count==0{return Ok(None);}
            b.reserve(2048)?;
            omitted.push(json!({"sourceFitOrdinal":source,"sourceOmittedFaces":actual_omissions,"reciprocalOriginalFitDepth":reciprocal,
                "independentHeldoutDepth":registered,"remainingDirectedCoordinateAllowanceMetres":measured_allowance.lo,
                "maximumPrimaryMeasurementUncertaintyMetres":uncertainty[0],"maximumSourceMeasurementUncertaintyMetres":uncertainty[source]}));
        }
        // When no duplicate face was involved, leave the exact original
        // seam implementation to the separate existing normal path.
        if omitted.iter().all(|q|q["sourceOmittedFaces"].as_array().is_some_and(Vec::is_empty))||retained.len()>s.max_faces{return Ok(None);}
        let mut mesh=Mesh{vertices:Vec::new(),faces:Vec::new()};let mut vertex_ids=BTreeMap::new();
        let mut incidence=Vec::new();let mut owners=Vec::new();
        for &(source,face) in &retained{
            let corners=original_faces[source][face];let mut indices=[0;3];
            for (i,v) in corners.into_iter().enumerate(){
                b.charge(64,c)?;b.reserve(256)?;
                let original=original_meshes[source].vertices[v];
                let key=original.xyz.map(|p|if p==0.{0}else{p.to_bits()});
                indices[i]=*vertex_ids.entry(key).or_insert_with(||{
                    let index=mesh.vertices.len();
                    mesh.vertices.push(Backprojected{xyz:original.xyz,uncertainty:original.uncertainty,pixel:original.pixel,depth:original.depth});
                    index
                });
            }
            b.reserve(192)?;incidence.push(indices);owners.push(vec![source]);
            mesh.faces.push(Face{vertices:indices,region:first.region,complete_fit_cell_depth_bound:0.,complete_fit_rays:0});
        }
        if mesh.vertices.len()>s.max_vertices||topology(&mesh,&incidence,b,c)?.is_none(){return Ok(None);}
        let mut links=ChartLinks::new(proofs.len(),b,c)?;
        let Some(seams)=links.link_exact_boundaries(&incidence,&owners,b,c)?else{return Ok(None);};
        if !links.connected()||seams==0{return Ok(None);}
        let tree=Bvh::build(incidence.len(),8,|face|Ok(incidence[face].map(|i|mesh.vertices[i].xyz)),b,c)?;
        let (tested,hits)=tree.surface_intersections(&incidence,s.max_pairs,1,b,c)?;
        if !hits.is_empty(){return Ok(None);}
        let mut all=(0..retained.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();let mut views=Vec::new();
        b.reserve(u64::try_from(retained.len())?.checked_mul(128).ok_or("E_LIMIT: independently reobserved exact folded output")?)?;
        for (owner,&anchor) in fit.iter().enumerate(){
            let mut counts=(0..retained.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
            views.push(observe(&mesh,&incidence,&pairs[anchor],&clouds[anchor],mapping,&mut counts,s,near,band,false,b,c)?);
            for (i,measured) in counts.iter().enumerate(){
                b.charge(24,c)?;
                all[i].contradicted|=measured.contradicted||(retained[i].0==owner&&measured.fit_count<s.min_fit_pixels);
                if retained[i].0==owner{all[i].fit_count=measured.fit_count;}
            }
        }
        let mut withheld=Vec::new();
        for (anchor,pair) in pairs.iter().enumerate().filter(|(_,p)|p.heldout){
            withheld.push(observe(&mesh,&incidence,pair,&clouds[anchor],mapping,&mut all,s,near,band,false,b,c)?);
        }
        if all.iter().any(|face|face.contradicted||face.fit_count<s.min_fit_pixels||face.heldout_pairs<s.min_check_pairs){return Ok(None);}
        let size=crate::native_program::value_bytes(originals[0],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(size.checked_add(u64::try_from(mesh.faces.len())?.checked_mul(2048)
            .ok_or("E_LIMIT: retained exact original source-face lineage")?).ok_or("E_LIMIT: retained folded union")?)?;
        let mut out=originals[0].clone();
        let refaces=retained.iter().zip(all).enumerate().map(|(i,(&(source,face),seen))|json!({
            "sourceCandidateFace":i,"actualSourceFitOrdinal":source,"actualOriginalSourceFace":face,
            "originalFaceEvidence":originals[source]["actualFaceEvidence"][face],
            "fitRayComparisons":seen.fit_count,"independentHeldoutPairs":seen.heldout_pairs,
        })).collect::<Vec<_>>();
        out["geometry"]["vertices"]=json!(mesh.vertices.iter().map(|p|p.xyz).collect::<Vec<_>>());
        out["geometry"]["triangles"]=json!(incidence);
        out["actualFaceEvidence"]=json!(refaces);
        if let Some(row)=out.as_object_mut(){row.remove("actualSourceVertexRays");row.remove("orientedBoundaryLoops");}
        out["checkedSurfaceFusion"]=json!({"schema":"asterion.character-checked-partial-folded-composition/1",
            "originalFits":proofs.iter().map(|p|json!({"pair":p.root,"originalSha256":p.media})).collect::<Vec<_>>(),
            "sourceFacePartition":retained,"exactObservedCrossOriginalEdges":seams,"actualReopenedSurfacePairs":tested,
            "fitCaptureReobservation":views,"independentHeldoutReobservation":withheld,"dyadicSourceCellDenominator":grid,
            "signedCoordinateToleranceMetres":half_tolerance,
            "completeOverlappingOriginalFaceCoverage":omitted,"actualCellWork":maximum_cells-remaining,
            "coobservedFitBankConnected":true,"vertexDisplacement":false,"inventedGeometry":false,"canonicalMutation":false,
            "unobservedFilled":false,"heldoutUsedForProposals":false});
        Ok(Some(out))
    })?;
    if let Some(ref out)=answer{b.reserve(crate::native_program::value_bytes(out,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    Ok(answer)
}

fn read_surface(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Point>,Vec<[usize;3]>)>{
    let vertices=v["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: original folded vertex bank")?;
    let faces=v["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: original folded face bank")?;
    b.reserve(u64::try_from(vertices.len()+faces.len())?.checked_mul(96).ok_or("E_LIMIT: reopened folded native source arrays")?)?;
    let points=vertices.iter().map(|v|{b.charge(24,c)?;super::super::super::tuple::<3>(v)}).collect::<Result<Vec<_>>>()?;
    let incidence=faces.iter().map(|r|{
        b.charge(32,c)?;
        if r.as_array().is_none_or(|v|v.len()!=3){return Err("E_BINDING: original oriented folded face".into());}
        let face=[count(&r[0])?,count(&r[1])?,count(&r[2])?];
        if face.iter().any(|&i|i>=points.len()){return Err("E_BINDING: actual folded source incidence".into());}
        Ok(face)
    }).collect::<Result<Vec<_>>>()?;
    Ok((points,incidence))
}
fn child_cell([a,z,q]:[[u32;3];3],child:u32)->[[u32;3];3]{
    let mid=|a:[u32;3],z:[u32;3]|std::array::from_fn(|i|(a[i]+z[i])/2);
    let [az,zq,qa]=[mid(a,z),mid(z,q),mid(q,a)];
    [[a,az,qa],[az,z,zq],[qa,zq,q],[az,zq,qa]][child as usize]
}
fn exact_cell(mut code:u32,grid:u32)->Option<[[u32;3];3]>{
    let mut n=0;let mut indices=[0;8];
    while code>1{
        if n>=grid.trailing_zeros() as usize{return None;}
        indices[n]=code%4;code/=4;n+=1;
    }
    if code!=1{return None;}
    Some(indices[..n].iter().rev().fold([[grid,0,0],[0,grid,0],[0,0,grid]],|cell,&child|child_cell(cell,child)))
}
fn complete_partition(code:u32,levels:u32,leaves:&mut BTreeSet<u32>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(24,c)?;
    if leaves.remove(&code){return Ok(true);}
    if levels==0{return Ok(false);}
    for i in 0..4{if !complete_partition(code*4+i,levels-1,leaves,b,c)?{return Ok(false);}}
    Ok(true)
}

pub(super) fn reopen_partial(patch:&Value,originals:&[&Value],pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        let proof=&patch["checkedSurfaceFusion"];
        let grid=u32::try_from(count(&proof["dyadicSourceCellDenominator"])?)?;
        if !(1..=256).contains(&grid)||!grid.is_power_of_two()||proof["vertexDisplacement"]!=false||
            proof["inventedGeometry"]!=false||proof["unobservedFilled"]!=false{return Err("E_BINDING: actual original-only folded composition".into());}
        let radius=super::positive(&proof["signedCoordinateToleranceMetres"])?;
        if radius>0.025{return Err("E_BINDING: bounded folded original depth agreement".into());}
        let (points,faces)=read_surface(&patch["geometry"],b,c)?;
        let sources=originals.iter().map(|v|read_surface(&v["geometry"],b,c)).collect::<Result<Vec<_>>>()?;
        let fit=proof["fitCaptureReobservation"].as_array().filter(|v|v.len()==originals.len())
            .ok_or("E_BINDING: final folded geometry independently reobserved in every exact original fit capture")?;
        let hold=proof["independentHeldoutReobservation"].as_array().filter(|v|!v.is_empty())
            .ok_or("E_BINDING: independently withheld original depth capture for assembled fold")?;
        let mut seen_depth=BTreeSet::new();
        for (row,original) in fit.iter().zip(originals){
            b.charge(64,c)?;b.reserve(128)?;
            if row["partition"]!="fit"||row["root"]!=original["sourceFitPair"]||row["sourceBareSha256"]!=original["sourceFitBareSha256"]{
                return Err("E_BINDING: independent folded fit readback is not the enrolled original".into());
            }
            if !seen_depth.insert(super::super::super::digest_pin(&row["sourceBareSha256"])?){
                return Err("E_BINDING: repeated folded original fit bytes".into());
            }
        }
        for row in hold{
            b.charge(64,c)?;b.reserve(128)?;
            if row["partition"]!="heldout"||!seen_depth.insert(super::super::super::digest_pin(&row["sourceBareSha256"])?){
                return Err("E_BINDING: actual folded holdout may not reuse original fit bytes".into());
            }
        }
        let partition=proof["sourceFacePartition"].as_array().filter(|r|r.len()==faces.len())
            .ok_or("E_BINDING: one exact enrolled original for every retained folded face")?;
        let receipts=patch["actualFaceEvidence"].as_array().filter(|r|r.len()==faces.len())
            .ok_or("E_BINDING: original fitted and withheld folded face observations")?;
        let mut used=BTreeSet::new();let mut owners=Vec::new();
        for (i,(entry,face)) in partition.iter().zip(&faces).enumerate(){
            b.charge(96,c)?;b.reserve(192)?;
            let a=count(&entry[0])?;let f=count(&entry[1])?;
            let Some((pos,source))=sources.get(a)else{return Err("E_BINDING: actual folded source chart ordinal".into());};
            let original=source.get(f).ok_or("E_BINDING: actual original folded source face")?.map(|j|pos[j]);
            if !used.insert((a,f))||face.map(|j|points[j])!=original||receipts[i]["originalFaceEvidence"]!=originals[a]["actualFaceEvidence"][f]
                ||count(&receipts[i]["fitRayComparisons"])?==0||count(&receipts[i]["independentHeldoutPairs"])?==0{
                return Err("E_BINDING: retained folded output altered or lost its original oriented face and independent captures".into());
            }
            owners.push(vec![a]);
        }
        let mut distinct_omissions=BTreeSet::new();
        let omitted=proof["completeOverlappingOriginalFaceCoverage"].as_array().filter(|r|r.len()+1==sources.len())
            .ok_or("E_BINDING: complete omitted-face accounts for actual folded alternate views")?;
        let uncertainty=|source:&Value|->Result<f64>{
            let mut maximum=0f64;
            for row in source["actualSourceVertexRays"].as_array().ok_or("E_BINDING: original exact metric uncertainty")?{
                maximum=maximum.max(super::positive(&row["worldCoordinateL1UncertaintyMetres"])?);
            }
            Ok(maximum)
        };
        for source in omitted{
            let which=count(&source["sourceFitOrdinal"])?;
            if which==0||which>=sources.len()||!distinct_omissions.insert(which){
                return Err("E_BINDING: exact source scope of each overlapping face omitted during folded assembly".into());
            }
            let donor_uncertainty=uncertainty(originals[which])?;let primary_uncertainty=uncertainty(originals[0])?;
            let allowance=Interval::exact(radius).sub(Interval::exact(donor_uncertainty)).sub(Interval::exact(primary_uncertainty));
            for row in source["sourceOmittedFaces"].as_array().ok_or("E_BINDING: explicitly unresolved or accounted original overlap")?{
                let f=count(&row["sourceFace"])?;
                let original=sources[which].1.get(f).ok_or("E_BINDING: actual omitted original face")?.map(|i|sources[which].0[i]);
                if !used.insert((which,f))||count(&row["directReciprocalFitPixels"])?==0||count(&row["independentHeldoutPairs"])?==0||
                    !allowance.finite()||allowance.lo<=0.{return Err("E_BINDING: actual removed duplicate original must agree with independent depths".into());}
                let mut leaves=BTreeSet::new();
                for cell in row["coveredByPrimaryCells"].as_array().ok_or("E_BINDING: original face's exact dyadic coverage")?{
                    b.charge(96,c)?;b.reserve(128)?;
                    let code=u32::try_from(count(&cell["partitionPath"])?)?;
                    let weights=exact_cell(code,grid).ok_or("E_BINDING: exact original dyadic coverage path")?;
                    if !leaves.insert(code)||cell["sourceCellBarycentricNumerators"]!=json!(weights){
                        return Err("E_BINDING: actual exact complete folded coverage cell changed".into());
                    }
                    let target=cover_triangle(&sources[0],count(&cell["targetFace"])?)?;
                    if !similarly_oriented(normal(original),normal(target)){
                        return Err("E_BINDING: exact folded source side changed across omitted overlap".into());
                    }
                    for (i,weights) in weights.into_iter().enumerate(){
                        let old=RationalVertex::from_binary64_barycentric(original,weights.map(|u|f64::from(u)/f64::from(grid)),b,c)?;
                        let q=super::super::super::tuple::<3>(&cell["targetCornerWeights"][i])?;
                        let found=RationalVertex::from_binary64_barycentric(target,q,b,c)?;
                        if !old.within_coordinate_error(&found,allowance.lo,b,c)?{
                            return Err("E_BINDING: reopened duplicate folded surface exceeds the signed original allowance".into());
                        }
                    }
                }
                if !complete_partition(1,grid.trailing_zeros(),&mut leaves,b,c)?||!leaves.is_empty(){
                    return Err("E_BINDING: an omitted folded face lacks complete non-overlapping original material coverage".into());
                }
            }
        }
        if used.len()!=sources.iter().map(|(_,rows)|rows.len()).sum::<usize>()||partial_support::shell(&faces,points.len(),b,c)?.is_none(){
            return Err("E_BINDING: every real source face must be retained or independently certified and the joined surface must remain a manifold".into());
        }
        let mut links=ChartLinks::new(sources.len(),b,c)?;
        let seams=links.link_exact_boundaries(&faces,&owners,b,c)?;
        if !links.connected()||seams!=Some(count(&proof["exactObservedCrossOriginalEdges"])?)||seams==Some(0){
            return Err("E_BINDING: native readback requires exact opposite witnessed fold edges across original regions".into());
        }
        let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|j|points[j])),b,c)?;
        if !tree.surface_intersections(&faces,pairs,1,b,c)?.1.is_empty(){
            return Err("E_BINDING: independently reopened folded native sections intersect".into());
        }
        Ok(())
    })
}
fn cover_triangle(source:&(Vec<Point>,Vec<[usize;3]>),face:usize)->Result<Triangle>{
    Ok(source.1.get(face).ok_or("E_BINDING: actual independent material witness face")?.map(|i|source.0[i]))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_observed_fold_extends_a_smaller_overlapping_original_and_reopens_without_weld(){
        let [a,z,p,d,q]=[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.],[0.,0.5,1.],[0.,0.,2.]];
        let evidence=json!({"independentHeldoutPairs":1,"fitRayComparisons":8});
        let chart=|vertices:Vec<Point>,triangles:Vec<[usize;3]>,source:&str,letter:&str|json!({
            "sourceFitPair":source,"sourceFitBareSha256":letter.repeat(64),
            "geometry":{"vertices":vertices,"triangles":triangles},
            "actualSourceVertexRays":vec![json!({"worldCoordinateL1UncertaintyMetres":0.000001});vertices.len()],
            "actualFaceEvidence":vec![evidence.clone();triangles.len()]
        });
        let primary=chart(vec![a,z,p],vec![[0,1,2]],"first","a");
        let donor=chart(vec![a,z,d,q],vec![[0,1,2],[1,0,3]],"second","b");
        let mut b=Budget::new(1<<32,1<<30);let c=AtomicBool::new(false);let mut cap=64;
        let native=[a,z,p];
        let cert=cover([a,z,d],&[(native,bbox(native),normal(native))],0.0005,8,3,&mut cap,&mut b,&c).unwrap().unwrap();
        let check=|root:&str,sha:&str,partition:&str|json!({"root":root,"sourceBareSha256":sha.repeat(64),"partition":partition});
        let adjusted=json!({"geometry":{"vertices":[a,z,p,q],"triangles":[[0,1,2],[1,0,3]]},
            "actualFaceEvidence":vec![json!({"originalFaceEvidence":evidence,"fitRayComparisons":5,"independentHeldoutPairs":1});2],
            "checkedSurfaceFusion":{"sourceFacePartition":[[0,0],[1,1]],"exactObservedCrossOriginalEdges":1,
                "dyadicSourceCellDenominator":8,"signedCoordinateToleranceMetres":0.001,
                "vertexDisplacement":false,"inventedGeometry":false,"unobservedFilled":false,
                "fitCaptureReobservation":[check("first","a","fit"),check("second","b","fit")],
                "independentHeldoutReobservation":[check("check","c","heldout")],
                "completeOverlappingOriginalFaceCoverage":[{"sourceFitOrdinal":1,"sourceOmittedFaces":[{"sourceFace":0,
                    "directReciprocalFitPixels":6,"independentHeldoutPairs":1,"coveredByPrimaryCells":cert}]}]}});
        reopen_partial(&adjusted,&[&primary,&donor],128,&mut b,&c).unwrap();
        let mut slipped=adjusted.clone();
        slipped["geometry"]["vertices"][0][2]=json!(1.00001);
        assert!(reopen_partial(&slipped,&[&primary,&donor],128,&mut b,&c).is_err());
        let mut uncovered=adjusted;
        uncovered["checkedSurfaceFusion"]["completeOverlappingOriginalFaceCoverage"][0]["sourceOmittedFaces"][0]
            ["coveredByPrimaryCells"][0]["partitionPath"]=json!(4);
        assert!(reopen_partial(&uncovered,&[&primary,&donor],128,&mut b,&c).is_err());
    }

    #[test]
    fn orthogonal_fold_is_certifiable_without_selecting_a_world_projection_or_welding(){
        let a=[0.,0.,1.];let z=[1.,0.,1.];
        let left=[0.,1.,1.];let right=[0.,0.,2.];
        // Two mutually orthogonal faces have no positive-area shared
        // Cartesian chart. The independently retessellated half cannot be
        // recovered by a same-count near-vertex path either.
        let source=[[a,z,left],[z,a,right]];
        let midpoint=|a:Point,z:Point|std::array::from_fn(|i|(a[i]+z[i])*0.5);
        let target=source.into_iter().flat_map(|[a,z,q]|{
            let [az,zq,qa]=[midpoint(a,z),midpoint(z,q),midpoint(q,a)];
            [[a,az,qa],[az,z,zq],[qa,zq,q],[az,zq,qa]]
        }).collect::<Vec<_>>();
        let bank=|rows:&[Triangle]|rows.iter().map(|&tri|(tri,bbox(tri),normal(tri))).collect::<Vec<_>>();
        let (native,other)=(bank(&source),bank(&target));
        let mut b=Budget::new(1<<32,1<<30);let c=AtomicBool::new(false);let mut cells=128;
        for tri in source{let receipt=cover(tri,&other,0.0001,16,4,&mut cells,&mut b,&c).unwrap().unwrap();
            assert!(receipt.len()>1);}
        for tri in target{let receipt=cover(tri,&native,0.0001,16,4,&mut cells,&mut b,&c).unwrap().unwrap();
            assert_eq!(receipt.len(),1);}
        let flipped=bank(&[[z,a,left],[a,z,right]]);
        assert!(cover(source[0],&flipped,0.0001,4,2,&mut cells,&mut b,&c).unwrap().is_none());
    }
}
