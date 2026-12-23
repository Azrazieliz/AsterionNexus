//! Bounded native rig acquisition and independent pose-bank inspection.
//!
//! The file supplies actual topology, semantic seed/support incidence, joint
//! anchors, limits and untouched poses. Positive edge conductance supplies a
//! convex harmonic energy; block simplex projection preserves all allowed
//! influences and the partition of unity. No character or rig template lives
//! in this generic numerical kernel.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::{collections::{BTreeMap, BTreeSet}, sync::atomic::AtomicBool};
#[path = "owned_skin_math.rs"] mod math;
#[path = "owned_skin_hinge.rs"] mod hinge;
#[path = "owned_skin_rest_constraints.rs"] mod rest_constraints;

pub(crate) fn bind_radial_hinges(asset:&Value,requirements:&Value,surface:&Value,surface_policy:&Value,
    skin_policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let proof=crate::owned_surface::verify_radial_interfaces(asset,surface,surface_policy,b,c)?;
        let mut result=hinge::bind(asset,requirements,&proof,skin_policy,b,c)?;
        b.reserve(256)?;
        result["radialInterfaceVerification"]=proof;
        Ok(result)
    }).and_then(|result|{
        let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes)?;Ok(result)
    })
}

#[path = "owned_skin_cap_measurements.rs"] mod cap_measurements;
#[path = "owned_skin_cap_path.rs"] mod cap_path;
#[path = "owned_skin_cap_arc.rs"] mod cap_arc;
#[path = "owned_skin_cap_nested.rs"] mod cap_nested;
#[path = "owned_skin_cap_direct.rs"] mod cap_direct;
pub(crate) use cap_direct::{RetainedJointPath,RotationArc};
#[path = "owned_cap_corrective.rs"] pub(crate) mod cap_corrective;
use math::*;

type Point = [f64; 3];
fn array(v: &Value) -> Result<&Vec<Value>> { v.as_array().ok_or_else(|| "E_TYPE: actual native rig array".into()) }
fn number(v: &Value) -> Result<f64> {
    let n = v.as_f64().filter(|n| n.is_finite()).ok_or("E_TYPE: finite native rig scalar")?;
    if v.as_i64().is_some_and(|i| n as i128 != i as i128) || v.as_u64().is_some_and(|i| n as i128 != i as i128) {
        return Err("E_NUMERIC: native rig integer does not fit its exact numerical domain".into());
    } Ok(n)
}
fn positive(v: &Value) -> Result<f64> { let n = number(v)?; if n <= 0. { Err("E_TYPE: positive rig tolerance".into()) } else { Ok(n) } }
fn count(v: &Value) -> Result<usize> { Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact native rig extent")?)?) }
fn vector<const N: usize>(v: &Value) -> Result<[f64; N]> {
    let row = array(v)?; if row.len() != N { return Err("E_TYPE: actual rig vector extent".into()); }
    let mut out = [0.; N]; for (i, n) in row.iter().enumerate() { out[i] = number(n)?; } Ok(out)
}
fn finite(v: f64) -> Result<f64> { if v.is_finite() { Ok(v) } else { Err("E_NUMERIC: nonfinite rig arithmetic".into()) } }
fn add(a: Point, z: Point) -> Point { std::array::from_fn(|i| a[i] + z[i]) }
fn sub(a: Point, z: Point) -> Point { std::array::from_fn(|i| a[i] - z[i]) }
fn scale(a: Point, s: f64) -> Point { a.map(|v| v * s) }
fn dot(a: Point, z: Point) -> f64 { (0..3).map(|i| a[i] * z[i]).sum() }
fn cross(a: Point, z: Point) -> Point { [a[1]*z[2]-a[2]*z[1], a[2]*z[0]-a[0]*z[2], a[0]*z[1]-a[1]*z[0]] }
fn norm(a: Point) -> f64 { a[0].hypot(a[1]).hypot(a[2]) }

struct Policy {
    vertices: usize, faces: usize, joints: usize, influences: usize, components: usize, poses: usize,
    iterations: usize, pairs: usize, polar_iterations: usize,
    minimum_edge: f64, minimum_area: f64, minimum_scale: f64, maximum_scale: f64,
    weight_tolerance: f64, quaternion_tolerance: f64, matrix_tolerance: f64,
    inverse_tolerance: f64, polar_tolerance: f64, solver_tolerance: f64,
    minimum_edge_ratio: f64, maximum_edge_ratio: f64, minimum_area_ratio: f64,
    maximum_area_ratio: f64, maximum_skin_difference: f64,
}
impl Policy {
    fn read(v: &Value) -> Result<Self> {
        let p = Self {
            vertices: count(&v["maximumVertices"])?, faces: count(&v["maximumFaces"])?, joints: count(&v["maximumJoints"])?,
            influences: count(&v["maximumInfluences"])?, components: count(&v["maximumComponents"])?, poses: count(&v["maximumPoses"])?,
            iterations: count(&v["maximumIterations"])?, pairs: count(&v["maximumPairChecks"])?, polar_iterations: count(&v["maximumPolarIterations"])?,
            minimum_edge: positive(&v["minimumEdgeLength"])?, minimum_area: positive(&v["minimumDoubleArea"])?,
            minimum_scale: positive(&v["minimumScale"])?, maximum_scale: positive(&v["maximumScale"])?,
            weight_tolerance: positive(&v["weightTolerance"])?, quaternion_tolerance: positive(&v["quaternionTolerance"])?,
            matrix_tolerance: positive(&v["matrixTolerance"])?, inverse_tolerance: positive(&v["inverseTolerance"])?,
            polar_tolerance: positive(&v["polarTolerance"])?, solver_tolerance: positive(&v["solverTolerance"])?,
            minimum_edge_ratio: positive(&v["minimumEdgeRatio"])?, maximum_edge_ratio: positive(&v["maximumEdgeRatio"])?,
            minimum_area_ratio: positive(&v["minimumAreaRatio"])?, maximum_area_ratio: positive(&v["maximumAreaRatio"])?,
            maximum_skin_difference: number(&v["maximumDualLinearDifference"])?,
        };
        if [p.vertices,p.faces,p.joints,p.influences,p.components,p.poses,p.iterations,p.pairs,p.polar_iterations].contains(&0)
            || p.minimum_scale >= p.maximum_scale || p.minimum_edge_ratio > 1. || p.maximum_edge_ratio < 1.
            || p.minimum_area_ratio > 1. || p.maximum_area_ratio < 1. || p.maximum_skin_difference < 0.
            || p.weight_tolerance >= 1. || p.quaternion_tolerance >= 1. || p.inverse_tolerance >= 1. {
            return Err("E_TYPE: complete coherent native rig policy".into());
        } Ok(p)
    }
    fn workspace(&self, source: u64) -> Result<u64> {
        let cells = self.vertices.checked_mul(self.joints).ok_or("E_LIMIT: harmonic skin matrix extent")?;
        let rows = self.vertices.checked_mul(768).and_then(|n| n.checked_add(self.faces.checked_mul(1024)?))
            .and_then(|n| n.checked_add(cells.checked_mul(40)?)).and_then(|n| n.checked_add(self.joints.checked_mul(4096)?))
            .ok_or("E_LIMIT: simultaneous rig workspace")?;
        source.checked_mul(4).and_then(|n| n.checked_add(rows as u64)).and_then(|n| n.checked_add(65536))
            .ok_or_else(|| "E_LIMIT: complete rig workspace".into())
    }
}
struct Mesh { positions: Vec<Point>, faces: Vec<[usize;3]>, edges: Vec<(usize,usize,f64)>, neighbors: Vec<Vec<(usize,f64)>> }
fn mesh(v: &Value, p: &Policy, b: &mut Budget, c: &AtomicBool) -> Result<Mesh> {
    let vertices = array(&v["vertices"])?; let triangles = array(&v["triangles"])?;
    if vertices.len()<3 || vertices.len()>p.vertices || triangles.is_empty() || triangles.len()>p.faces { return Err("E_LIMIT: actual rig surface extent".into()); }
    let positions=vertices.iter().map(vector::<3>).collect::<Result<Vec<_>>>()?;
    let mut faces=Vec::new(); let mut unique=BTreeSet::new(); let mut edges=BTreeSet::new();
    for triangle in triangles { b.charge(32,c)?; let row=array(triangle)?; if row.len()!=3 { return Err("E_TYPE: actual rig triangle".into()); }
        let face=[count(&row[0])?,count(&row[1])?,count(&row[2])?]; let mut sorted=face; sorted.sort_unstable();
        if sorted[0]==sorted[1] || sorted[1]==sorted[2] || sorted[2]>=positions.len() || !unique.insert(sorted) { return Err("E_TOPOLOGY: actual unique rig triangle incidence".into()); }
        if finite(norm(cross(sub(positions[face[1]],positions[face[0]]),sub(positions[face[2]],positions[face[0]]))))?<=p.minimum_area { return Err("E_TOPOLOGY: degenerate actual rig triangle".into()); }
        for i in 0..3 { let a=face[i]; let z=face[(i+1)%3]; edges.insert(if a<z{(a,z)}else{(z,a)}); } faces.push(face);
    }
    let mut neighbors=vec![Vec::new();positions.len()]; let mut weighted=Vec::new();
    for (a,z) in edges { b.charge(8,c)?; let length=finite(norm(sub(positions[a],positions[z])))?;
        if length<=p.minimum_edge { return Err("E_TOPOLOGY: unresolved native rig edge length".into()); }
        let weight=finite(1./length)?; neighbors[a].push((z,weight)); neighbors[z].push((a,weight)); weighted.push((a,z,weight));
    }
    if neighbors.iter().any(Vec::is_empty) { return Err("E_TOPOLOGY: disconnected unbound rig vertex".into()); }
    Ok(Mesh{positions,faces,edges:weighted,neighbors})
}

fn inverse_affine(matrix:M4,p:&Policy)->Result<M4> {
    let linear=std::array::from_fn(|i|std::array::from_fn(|j|matrix[i][j]));let inverse=inverse(linear,p.inverse_tolerance)?;
    let translation=scale(transform(inverse,[matrix[0][3],matrix[1][3],matrix[2][3]]),-1.);let mut result=identity4();
    for i in 0..3{for j in 0..3{result[i][j]=inverse[i][j];}result[i][3]=translation[i];}Ok(result)
}
fn anchor_joints(asset:&mut Value,request:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut joints=array(&asset["joints"])?.clone();let anchors=array(&request["jointAnchors"])?;
    if joints.is_empty()||joints.len()>p.joints||anchors.len()>joints.len(){return Err("E_LIMIT: actual joint/anchor domain".into());}
    let rest=request.get("restConstraints");
    if rest.is_some_and(|constraints|asset["lengthUnit"]!="m"||constraints["frame"]!=asset["frame"]||
        asset["frame"].as_str().is_none_or(str::is_empty)){
        return Err("E_SCOPE: rest fitting requires the exact metric source frame".into())
    }
    let original=if rest.is_some(){Some(worlds(&joints,&joints,p,b,c)?.iter().map(|world|
        [world[0][3],world[1][3],world[2][3]]).collect::<Vec<_>>())}else{None};
    let mut targets=BTreeMap::new();let components=array(&asset["components"])?;
    for anchor in anchors {b.charge(1,c)?;let joint=count(&anchor["joint"])?;if joint>=joints.len()||targets.contains_key(&joint){return Err("E_SCOPE: unique actual joint anchor".into());}
        let selected=components.iter().filter(|v|v["id"]==anchor["component"]).collect::<Vec<_>>();if selected.len()!=1{return Err("E_SCOPE: joint anchor source component".into());}
        let vertices=array(&selected[0]["vertices"])?;let samples=array(&anchor["samples"])?;if samples.is_empty()||samples.len()>p.vertices{return Err("E_LIMIT: actual semantic joint anchor samples".into());}
        let mut point=[0.;3];let mut sum=0.;let mut seen=BTreeSet::new();
        for sample in samples{b.charge(16,c)?;let vertex=count(&sample["vertex"])?;let weight=positive(&sample["weight"])?;
            if !seen.insert(vertex){return Err("E_SCOPE: duplicate semantic anchor sample".into());}
            point=add(point,scale(vector(vertices.get(vertex).ok_or("E_SCOPE: actual anchor vertex")?)?,weight));sum=finite(sum+weight)?;}
        point=scale(point,1./sum);for value in point{finite(value)?;}let low=vector::<3>(&anchor["minimum"])?;let high=vector::<3>(&anchor["maximum"])?;
        if (0..3).any(|axis|low[axis]>high[axis]||point[axis]<low[axis]||point[axis]>high[axis]){return Err("E_RIG: observed joint anchor violates its actual semantic envelope".into());}targets.insert(joint,point);
    }
    let coupled=rest.zip(original.as_ref()).map(|(constraints,original)|
        rest_constraints::fit(original,&targets,constraints,p,b,c)).transpose()?;
    let mut world=Vec::<M4>::new();
    for i in 0..joints.len(){b.charge(192,c)?;let parent=if joints[i]["parent"].is_null(){None}else{Some(count(&joints[i]["parent"])?)};
        if parent.is_some_and(|v|v>=i){return Err("E_RIG: actual topological joint hierarchy".into());}
        if let Some(point)=coupled.as_ref().map(|(positions,_)|&positions[i]).or_else(||targets.get(&i)){
            let local=if let Some(parent)=parent{affine(inverse_affine(world[parent],p)?,*point)}else{*point};joints[i]["translation"]=json!(local);
        }
        let local=trs(&joints[i],p)?;world.push(if let Some(parent)=parent{m4(world[parent],local)}else{local});
    }
    let mut hierarchy_residual=0f64;
    if let Some((positions,_))=&coupled{
        let tolerance=positive(&request["restConstraints"]["maximumReconstructionResidualMetres"])?;
        for(point,matrix)in positions.iter().zip(&world){b.charge(32,c)?;
            let actual=[matrix[0][3],matrix[1][3],matrix[2][3]];
            let residual=finite(norm(sub(*point,actual)))?;hierarchy_residual=hierarchy_residual.max(residual);
            if residual>tolerance{return Err("E_UNACCEPTED: reconstructed hierarchy moved a fitted or protected rest point".into())}
        }
        let initial=original.as_ref().ok_or("E_INVARIANT: rest fitting source positions")?;
        for row in array(&request["restConstraints"]["movableJoints"])?{
            b.charge(32,c)?;let i=count(&row["joint"])?;let matrix=&world[i];
            let displacement=finite(norm(sub([matrix[0][3],matrix[1][3],matrix[2][3]],initial[i])))?;
            if displacement>positive(&row["maximumDisplacementMetres"])?+tolerance{
                return Err("E_UNACCEPTED: actual rebuilt joint exceeded its permitted rest movement".into())
            }
        }
    }
    let inverse=world.iter().map(|world|inverse_affine(*world,p)).collect::<Result<Vec<_>>>()?;
    asset["joints"]=json!(joints);asset["inverse_bind_matrices"]=json!(inverse);
    Ok(json!({"kind":"actual-semantic-support-joint-fitting","anchors":anchors,"fittedJoints":targets.keys().copied().collect::<Vec<_>>(),
        "coupledRestFitting":coupled.map(|(_,witness)|witness),"maximumHierarchyReconstructionResidualMetres":hierarchy_residual,
        "unobservedOrientationsInvented":false}))
}

pub(crate) fn simplex(value:&[f64],allowed:&[usize],out:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<()> {
    if allowed.is_empty(){return Err("E_RIG: empty actual skin support".into());}
    let mut ranked=allowed.iter().map(|j|(*j,value[*j])).collect::<Vec<_>>();b.charge((ranked.len()as u64).saturating_mul(16),c)?;
    ranked.sort_by(|a,z|z.1.total_cmp(&a.1).then(a.0.cmp(&z.0)));
    let mut sum=0.;let mut theta=0.;let mut rank=0;
    for(i,(_,value))in ranked.iter().enumerate(){sum=finite(sum+value)?;let threshold=(sum-1.)/(i+1)as f64;if *value>threshold{rank=i+1;theta=threshold;}}
    if rank==0{return Err("E_NUMERIC: actual simplex active set".into());}out.fill(0.);for &j in allowed{out[j]=finite((value[j]-theta).max(0.))?;}Ok(())
}
fn weights(mesh:&Mesh,requirements:&Value,joints:usize,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Vec<f64>>,Value)>{
    let supports=array(&requirements["support"])?;let seeds=array(&requirements["seeds"])?;let n=mesh.positions.len();
    if supports.len()!=n||seeds.is_empty()||seeds.len()>n{return Err("E_RIG: complete source support and independent Dirichlet seeds required".into());}
    let mut allowed=Vec::new();let mut x=vec![vec![0.;joints];n];let mut fixed=BTreeMap::new();
    for(i,support)in supports.iter().enumerate(){let row=array(support)?.iter().map(count).collect::<Result<Vec<_>>>()?;let unique=row.iter().copied().collect::<BTreeSet<_>>();
        if row.is_empty()||row.len()!=unique.len()||row.len()>p.influences||row.iter().any(|j|*j>=joints){return Err("E_RIG: exact bounded allowed joint support".into());}
        for &j in &row{x[i][j]=1./row.len()as f64;}allowed.push(row);
    }
    for seed in seeds{b.charge(joints as u64,c)?;let vertex=count(&seed["vertex"])?;if vertex>=n||fixed.contains_key(&vertex){return Err("E_RIG: unique actual skin seed vertex".into());}
        let ids=array(&seed["joints"])?;let values=array(&seed["weights"])?;if ids.len()!=values.len()||ids.is_empty(){return Err("E_RIG: complete actual seed weights".into());}
        let mut row=vec![0.;joints];let mut seen=BTreeSet::new();for(id,weight)in ids.iter().zip(values){let j=count(id)?;let weight=number(weight)?;
            if !seen.insert(j)||!allowed[vertex].contains(&j)||weight<0.{return Err("E_RIG: actual seed support or sign".into());}row[j]=weight;}
        if (row.iter().sum::<f64>()-1.).abs()>p.weight_tolerance{return Err("E_RIG: actual seed partition of unity".into());}x[vertex]=row.clone();fixed.insert(vertex,row);
    }
    let mut seen=BTreeSet::new();let mut components=0;
    for root in 0..n{if seen.contains(&root){continue;}components+=1;let mut stack=vec![root];let mut anchored=false;
        while let Some(i)=stack.pop(){b.charge(1,c)?;if seen.insert(i){anchored|=fixed.contains_key(&i);stack.extend(mesh.neighbors[i].iter().map(|(j,_)|*j));}}
        if !anchored{return Err("E_UNIDENTIFIED: a disconnected native surface has no actual skin seed".into());}
    }
    let mut average=vec![0.;joints];let mut next=vec![0.;joints];let mut residual=f64::INFINITY;let mut completed=0;
    for iteration in 0..p.iterations{completed=iteration+1;
        for i in 0..n{if fixed.contains_key(&i){continue;}average.fill(0.);let mut diagonal=0.;
            for &(j,w)in &mesh.neighbors[i]{b.charge(joints as u64,c)?;diagonal=finite(diagonal+w)?;for k in 0..joints{average[k]=finite(average[k]+w*x[j][k])?;}}
            for value in &mut average{*value/=diagonal;}simplex(&average,&allowed[i],&mut next,b,c)?;x[i].copy_from_slice(&next);
        }
        // Check the projected gradient against the actual final neighbors.
        // The size of an update earlier in a sweep is not a KKT witness.
        residual=0.;for i in 0..n{if fixed.contains_key(&i){continue;}average.fill(0.);let mut diagonal=0.;
            for &(j,w)in &mesh.neighbors[i]{b.charge(joints as u64,c)?;diagonal+=w;for k in 0..joints{average[k]+=w*x[j][k];}}
            for value in &mut average{*value/=diagonal;}simplex(&average,&allowed[i],&mut next,b,c)?;
            residual=residual.max((0..joints).map(|k|(next[k]-x[i][k]).abs()).fold(0.,f64::max));
        }if residual<=p.solver_tolerance{break;}
    }
    if !residual.is_finite()||residual>p.solver_tolerance{return Err("E_INCOMPLETE: harmonic skin acquisition reached its work bound without KKT convergence".into());}
    let mut energy=0.;for &(a,z,w)in &mesh.edges{b.charge(joints as u64,c)?;energy=finite(energy+w*(0..joints).map(|j|(x[a][j]-x[z][j]).powi(2)).sum::<f64>())?;}
    for row in &x{if (row.iter().sum::<f64>()-1.).abs()>p.weight_tolerance||row.iter().any(|v|!v.is_finite()||*v<0.){return Err("E_NUMERIC: actual acquired skin lost its convex constraints".into());}}
    Ok((x,json!({"kind":"positive-edge-harmonic-simplex-fit","iterations":completed,"projectedKktResidual":residual,
        "energy":energy,"anchoredComponents":components,"seedCount":fixed.len(),"allAllowedInfluencesRetained":true,"heldoutPosesUsedForFitting":false})))
}

fn retained_weights(component:&Value,n:usize,joints:usize,p:&Policy)->Result<Vec<Vec<f64>>>{
    let ids=array(&component["joint_indices"])?;let weights=array(&component["weights"])?;if ids.len()!=n||weights.len()!=n{return Err("E_RIG: complete actual skin incidence".into());}
    let mut out=vec![vec![0.;joints];n];for(i,(ids,weights))in ids.iter().zip(weights).enumerate(){let ids=array(ids)?;let weights=array(weights)?;
        if ids.is_empty()||ids.len()!=weights.len()||ids.len()>p.influences{return Err("E_RIG: complete native influence row".into());}let mut seen=BTreeSet::new();
        for(id,weight)in ids.iter().zip(weights){let j=count(id)?;let weight=number(weight)?;if j>=joints||weight<0.||!seen.insert(j){return Err("E_RIG: exact actual skin joint support".into());}out[i][j]=weight;}
        if (out[i].iter().sum::<f64>()-1.).abs()>p.weight_tolerance{return Err("E_RIG: actual retained partition of unity".into());}
    }Ok(out)
}
fn pose_component(mesh:&Mesh,weights:&[Vec<f64>],matrices:&[M4],duals:&[Dual],corrected:Option<&[Point]>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if corrected.is_some_and(|v|v.len()!=mesh.positions.len()){return Err("E_BINDING: actual corrective skin source extent".into());}
    let mut linear=Vec::new();let mut nonlinear=Vec::new();let mut maximum_difference=0f64;
    let mut maximum_displacement=0f64;
    for(i,point)in mesh.positions.iter().enumerate(){let indices=weights[i].iter().enumerate().filter(|(_,w)|**w>0.).map(|(j,_)|j).collect::<Vec<_>>();let values=indices.iter().map(|j|weights[i][*j]).collect::<Vec<_>>();
        let point=corrected.map_or(*point,|v|v[i]);
        let(dq,lbs)=blend(&indices,&values,matrices,duals,p,b,c)?;let a=affine(dq,point);let z=affine(lbs,point);
        if a.iter().chain(z.iter()).any(|v|!v.is_finite()){return Err("E_NUMERIC: actual skin deformation".into());}maximum_difference=maximum_difference.max(norm(sub(a,z)));nonlinear.push(a);linear.push(z);
        maximum_displacement=maximum_displacement.max(finite(norm(sub(a,mesh.positions[i])))?);
    }
    if maximum_difference>p.maximum_skin_difference{return Err("E_UNACCEPTED: conventional exported skin differs from the native dual-quaternion pose beyond its contract".into());}
    let mut reports=Vec::new();for(name,positions)in [("dual-quaternion",&nonlinear),("conventional-linear",&linear)]{
        let mut min_edge=f64::INFINITY;let mut max_edge=0f64;let mut min_area=f64::INFINITY;let mut max_area=0f64;
        for &(a,z,_)in &mesh.edges{b.charge(16,c)?;let ratio=norm(sub(positions[a],positions[z]))/norm(sub(mesh.positions[a],mesh.positions[z]));
            min_edge=min_edge.min(ratio);max_edge=max_edge.max(ratio);if !ratio.is_finite()||ratio<p.minimum_edge_ratio||ratio>p.maximum_edge_ratio{return Err("E_UNACCEPTED: actual posed skin edge distortion".into());}}
        for face in &mesh.faces{b.charge(32,c)?;let area=norm(cross(sub(positions[face[1]],positions[face[0]]),sub(positions[face[2]],positions[face[0]])));
            let source=norm(cross(sub(mesh.positions[face[1]],mesh.positions[face[0]]),sub(mesh.positions[face[2]],mesh.positions[face[0]])));let ratio=area/source;
            min_area=min_area.min(ratio);max_area=max_area.max(ratio);if !ratio.is_finite()||area<=p.minimum_area||ratio<p.minimum_area_ratio||ratio>p.maximum_area_ratio{return Err("E_UNACCEPTED: actual posed skin face distortion".into());}}
        let tree=crate::native_geometry::Bvh::build(mesh.faces.len(),8,|i|Ok(mesh.faces[i].map(|j|positions[j])),b,c)?;
        let result=tree.surface_intersections(&mesh.faces,p.pairs,1,b,c);b.release(tree.resident_bytes());let(tested,findings)=result?;
        if !findings.is_empty(){return Err("E_UNACCEPTED: actual posed skin self-intersection".into());}
        reports.push(json!({"mode":name,"minimumEdgeRatio":min_edge,"maximumEdgeRatio":max_edge,"minimumAreaRatio":min_area,"maximumAreaRatio":max_area,"intersectionPairs":tested,"selfIntersection":false}));
    }
    Ok(json!({"maximumDualLinearDifference":maximum_difference,"maximumDualDisplacement":maximum_displacement,
        "deformations":reports,"vertices":mesh.positions.len(),"faces":mesh.faces.len()}))
}

pub(crate) fn native_proper_rotation_quaternion(rotation:[[f64;3];3],tolerance:f64)->Result<[f64;4]>{
    quaternion_from_rotation(rotation,tolerance)
}
pub(crate) fn native_reopen_joint_worlds(rig:&Value,local:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<[[f64;4];4]>>{
    let p=Policy::read(policy)?;
    worlds(array(&rig["joints"])?,array(local)?,&p,b,c)
}

/// Reuse the ordinary native hierarchy, measured local joint state and
/// inverse-bind checks without granting authority to fit/change the rig.
pub(crate) fn retained_skin_transform_bank(rig:&Value,poses:&[Value],policy:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Vec<Vec<[[f64;4];4]>>>{
    let p=Policy::read(policy)?;
    let joints=array(&rig["joints"])?;
    if rig["matrixConvention"]!="row-major"||joints.is_empty()||joints.len()>p.joints||poses.is_empty()||poses.len()>p.poses{
        return Err("E_LIMIT: exact retained rig bind and pose matrix domain".into());
    }
    let bytes=u64::try_from(joints.len().checked_mul(poses.len()).ok_or("E_LIMIT: actual retained rig pose bank")?)?
        .checked_mul(160).ok_or("E_LIMIT: actual retained rig pose matrix workspace")?;
    let result=b.with_live_scope(|b|->Result<Vec<Vec<M4>>>{
        b.reserve(bytes.checked_add(u64::try_from(joints.len())?.checked_mul(640).ok_or("E_LIMIT: exact retained rig transforms")?)
            .ok_or("E_LIMIT: exact retained rig transform workspace")?)?;
        let mut ids=BTreeSet::new();
        for joint in joints{
            b.charge(32,c)?;
            if !ids.insert(joint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_RIG: stable actual joint identity")?){
                return Err("E_RIG: repeated actual rig joint identity".into());
            }
        }
        let bind=worlds(joints,joints,&p,b,c)?;
        let inverses=array(&rig["inverse_bind_matrices"])?;
        if inverses.len()!=joints.len(){return Err("E_RIG: complete exact retained rig inverse bind incidence".into());}
        let mut inverse=Vec::new();
        for (original,value) in bind.iter().zip(inverses){
            b.charge(128,c)?;
            let transform=read_matrix(value,&p)?;let check=m4(*original,transform);let identity=identity4();
            if (0..4).any(|i|(0..4).any(|j|!check[i][j].is_finite()||(check[i][j]-identity[i][j]).abs()>p.matrix_tolerance)){
                return Err("E_RIG: actual rest hierarchy and inverse bind misalign".into());
            }
            inverse.push(transform);
        }
        let mut result=Vec::new();
        for pose in poses{
            let local=array(&pose["joints"])?;
            if local.len()!=joints.len()||local.iter().zip(joints).any(|(q,j)|q["id"]!=j["id"]){
                return Err("E_RIG: measured alternate pose must bind complete actual joint identities in exact order".into());
            }
            let world=worlds(joints,local,&p,b,c)?;
            let transformed=world.iter().zip(&inverse).map(|(a,z)|m4(*a,*z)).collect::<Vec<_>>();
            if transformed.iter().flatten().flatten().any(|v|!v.is_finite()){
                return Err("E_NUMERIC: effective actual registered pose matrices must be finite".into());
            }
            result.push(transformed);
        }
        Ok(result)
    })?;
    b.reserve(bytes)?;Ok(result)
}

/// Independently prove the retained K01 surface against directed body
/// intervals using the same owned TRS evaluator as reopened E03 caps.
/// No materials, anatomical claims or continuous capture are inferred.
pub(crate) fn observe_retained_body_trs(rig:&Value,first:&Value,last:&Value,rest:&[Point],a:&[Point],z:&[Point],
    indices:&[Value],weights:&[Value],faces:&[[usize;3]],limits:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let p=Policy::read(policy)?;
    cap_direct::observe_surface(rig,array(&first["joints"])?,array(&last["joints"])?,rest,a,z,indices,weights,faces,limits,&p,b,c)
}

/// Independently pose the actual reopened GLB seam-collapsed geometry
/// with its decoded linear skin and inverse bind, never the producer's
/// vertex or weight arrays. This observes the finite enrolled poses, not
/// the unsampled intervals between them.
pub(crate) fn observe_decoded_cap_poses(component:&Value,rig:&Value,poses:&[Value],policy:&Value,
    cap_labels:&[Value],face_labels:&[Value],required_measured_caps:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_decoded_cap_poses_with_playback(component,rig,poses,policy,cap_labels,face_labels,required_measured_caps,None,b,c)
}
pub(crate) fn observe_decoded_cap_poses_with_playback(component:&Value,rig:&Value,poses:&[Value],policy:&Value,
    cap_labels:&[Value],face_labels:&[Value],required_measured_caps:&[Value],playback:Option<&cap_corrective::Playback>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let p=Policy::read(policy)?;
        let extent=u64::try_from(array(&component["vertices"])?.len())?.checked_mul(384)
            .and_then(|v|v.checked_add(u64::try_from(array(&component["triangles"]).ok()?.len()).ok()?.checked_mul(512)?))
            .ok_or("E_LIMIT: decoded cap original topology workspace")?;
        b.reserve(extent)?;
        let mesh=mesh(component,&p,b,c)?;
        let joints=array(&rig["joints"])?.len();
        let indices=array(&component["joint_indices"])?;let weights=array(&component["weights"])?;
        if indices.len()!=mesh.positions.len()||weights.len()!=mesh.positions.len()||face_labels.len()!=mesh.faces.len()||
            !face_labels.iter().any(|label|cap_labels.contains(label)){
            return Err("E_BINDING: exact decoded cap and seam represented by its actual oriented faces and original skin domains".into());
        }
        let bank=retained_skin_transform_bank(rig,poses,policy,b,c)?;
        let corrective=cap_corrective::Field::read(component,array(&rig["joints"])?,face_labels,b,c)?;
        if corrective.is_some()&&policy["continuousCapPoseChecks"]["schema"]!="asterion.native-decoded-cap-directed-trs-path-proof/1"{
            return Err("E_EVIDENCE: actual corrective cap requires directed continuous reopened path".into());
        }
        if playback.is_some_and(|p|p.key_weights.len()!=poses.len()||p.spans.len()!=poses.len().saturating_sub(1)||!p.maximum_posed_difference.is_finite()||p.maximum_posed_difference<=0.)
            ||playback.is_some()&&!corrective.as_ref().is_some_and(|f|f.rotational()){
            return Err("E_BINDING: complete decoded rotation corrective key bank and signed error domain".into());
        }
        let mut sources=BTreeSet::new();let mut original_owners=BTreeMap::new();let mut unique=BTreeSet::new();let mut reports=Vec::new();
        let mut cap_faces=Vec::new();
        for (i,label) in face_labels.iter().enumerate(){
            b.charge(8,c)?;
            if cap_labels.contains(label){b.reserve(16)?;cap_faces.push(i);}
        }
        b.reserve(u64::try_from(mesh.faces.len())?.checked_mul(96).ok_or("E_LIMIT: source decoded capped shell retained triangles")?)?;
        let source_faces=mesh.faces.iter().map(|f|f.map(|i|mesh.positions[i])).collect::<Vec<_>>();
        let source_orientation=crate::native_geometry::shell_orientation(&source_faces,b,c)?;
        if source_orientation==std::cmp::Ordering::Equal{return Err("E_EXPORT: zero oriented original decoded capped solid".into());}
        let trajectory=policy.get("continuousCapPoseChecks").filter(|v|!v.is_null());
        if let Some(trajectory)=trajectory{
            if !matches!(trajectory["schema"].as_str(),Some("asterion.native-decoded-cap-affine-path-proof/1"|
                "asterion.native-decoded-cap-affine-or-common-rigid-path-proof/1"|"asterion.native-decoded-cap-local-arc-path-proof/1"|
                "asterion.native-decoded-cap-relative-rig-path-proof/1"|"asterion.native-decoded-cap-relative-trs-path-proof/1"|
                "asterion.native-decoded-cap-directed-trs-path-proof/1"))||trajectory.as_object().is_none_or(|v|v.len()!=5)||poses.len()<2{
                return Err("E_SCOPE: signed decoded cap path with adjacent independently measured poses".into());
            }
        }
        let mut previous=None::<Vec<Point>>;
        let mut previous_bytes=0u64;
        let mut tested_pairs=0usize;
        for (ordinal,(pose,matrices)) in poses.iter().zip(&bank).enumerate(){
            b.charge(64,c)?;
            let id=pose["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact decoded capped pose identity")?;
            if !unique.insert(id)||pose["partition"]!="heldout"||pose["independent"]!=true||array(&pose["evidence"])?.is_empty(){
                return Err("E_EVIDENCE: independent source-pinned alternate poses required for decoded cap".into());
            }
            for item in array(&pose["evidence"])?{
                let extent=crate::native_program::value_bytes(item,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.charge(extent.checked_add(64).ok_or("E_LIMIT: decoded cap pose evidence digest")?,c)?;
                b.reserve(extent.checked_mul(3).and_then(|v|v.checked_add(320)).ok_or("E_LIMIT: actual decoded pose evidence")?)?;
                let hash=crate::operative::digest("E03-reopened-cap-independent-pose-source/1",item)?;
                if !sources.insert(hash){return Err("E_EVIDENCE: decoded cap may not reuse an enrolled pose original".into());}
                if item["schema"]==cap_measurements::SCHEMA&&item["component"]==component["id"]{
                    let original=item["sourceSha256"].as_str().ok_or("E_EVIDENCE: original cap capture digest")?;
                    if original_owners.insert(original,id).is_some_and(|previous|previous!=id){
                        return Err("E_EVIDENCE: different held-out cap poses cannot reuse the same original capture".into());
                    }
                }
            }
            let (check,positions)=b.with_live_scope(|b|->Result<(Value,Option<Vec<Point>>)> {
                b.reserve(u64::try_from(mesh.positions.len())?.checked_mul(192)
                    .and_then(|v|v.checked_add(u64::try_from(mesh.faces.len()).ok()?.checked_mul(128)?))
                    .ok_or("E_LIMIT: actual decoded posed cap geometry")?)?;
                let corrected=corrective.as_ref().map(|field|{
                    if let Some(playback)=playback{field.corrected_with_weights(&mesh.positions,&playback.key_weights[ordinal],b,c)}
                    else{field.corrected(&mesh.positions,array(&pose["joints"])?,b,c)}
                }).transpose()?;
                let mut positions=Vec::new();positions.try_reserve_exact(mesh.positions.len())?;
                for (i,point) in corrected.as_deref().unwrap_or(&mesh.positions).iter().enumerate(){
                    let actual=array(&indices[i])?;let blend=array(&weights[i])?;
                    if actual.is_empty()||actual.len()!=blend.len()||actual.len()>p.influences{
                        return Err("E_EXPORT: actual decoded cap vertex has incomplete skin influence incidence".into());
                    }
                    let mut posed=[0.;3];let mut sum=0.;
                    for (joint,weight) in actual.iter().zip(blend){
                        b.charge(96,c)?;
                        let index=count(joint)?;let w=number(weight)?;
                        if index>=joints||w<0.{return Err("E_EXPORT: actual decoded cap joint weight".into());}
                        let matrix=matrices.get(index).ok_or("E_EXPORT: actual decoded pose joint transform")?;
                        posed=add(posed,scale(affine(*matrix,*point),w));sum+=w;
                    }
                    if (sum-1.).abs()>p.weight_tolerance||posed.iter().any(|v|!v.is_finite()){
                        return Err("E_EXPORT: actual decoded cap pose is not a finite normalized influence field".into());
                    }
                    positions.push(posed);
                }
                let posed=mesh.faces.iter().map(|f|f.map(|i|positions[i])).collect::<Vec<_>>();
                let mut minimum_ratio=f64::INFINITY;let mut maximum_ratio=0f64;
                let mut minimum_edge=f64::INFINITY;let mut maximum_edge=0f64;
                for &face in &cap_faces{
                    b.charge(48,c)?;
                    let area=|[a,z,q]:[Point;3]|norm(cross(sub(z,a),sub(q,a)));
                    let observed=area(posed[face]);let baseline=area(source_faces[face]);let ratio=observed/baseline;
                    if !ratio.is_finite()||observed<=p.minimum_area||ratio<p.minimum_area_ratio||ratio>p.maximum_area_ratio{
                        return Err("E_EXPORT: decoded posed cap has a folded or excessively distorted face".into());
                    }
                    minimum_ratio=minimum_ratio.min(ratio);maximum_ratio=maximum_ratio.max(ratio);
                    for i in 0..3{
                        b.charge(16,c)?;
                        let j=(i+1)%3;
                        let edge=norm(sub(posed[face][i],posed[face][j]))/norm(sub(source_faces[face][i],source_faces[face][j]));
                        if !edge.is_finite()||edge<p.minimum_edge_ratio||edge>p.maximum_edge_ratio{
                            return Err("E_EXPORT: actual decoded posed cap edge left its admitted geometric envelope".into());
                        }
                        minimum_edge=minimum_edge.min(edge);maximum_edge=maximum_edge.max(edge);
                    }
                }
                let tree=crate::native_geometry::Bvh::build(posed.len(),8,|i|Ok(posed[i]),b,c)?;
                let remaining=p.pairs.checked_sub(tested_pairs).ok_or("E_BUDGET: aggregate independently reopened cap pose surface pairs")?;
                let (tested,hits)=tree.surface_intersections(&mesh.faces,remaining.max(1),1,b,c)?;
                if tested>remaining||!hits.is_empty()||crate::native_geometry::shell_orientation(&posed,b,c)?!=source_orientation{
                    return Err("E_EXPORT: decoded posed cap intersects the actual shell or changes its signed volume orientation".into());
                }
                tested_pairs=tested_pairs.checked_add(tested).ok_or("E_LIMIT: total decoded posed-cap pair work")?;
                let interior=cap_measurements::observe(component,pose,&source_faces,&posed,&mesh.faces,&cap_faces,face_labels,required_measured_caps,b,c)?;
                let mut path=Value::Null;
                if let (Some(config),Some(first))=(trajectory,&previous){
                    let local_a=array(&poses[ordinal-1]["joints"])?;let local_z=array(&pose["joints"])?;
                    let affine=local_a.len()==local_z.len()&&local_a.iter().zip(local_z).all(|(a,z)|a["rotation"]==z["rotation"]&&a["scale"]==z["scale"])&&
                        cap_path::same_linear_transform(&bank[ordinal-1],matrices,b,c)?;
                    let common=if config["schema"]!="asterion.native-decoded-cap-affine-path-proof/1"
                        &&config["schema"]!="asterion.native-decoded-cap-directed-trs-path-proof/1"{
                        cap_path::common_rigid_action(rig,local_a,local_z,weights,b,c)?
                    }else{None};
                    path=if config["schema"]=="asterion.native-decoded-cap-directed-trs-path-proof/1"{
                        if let Some(field)=&corrective{
                            if let Some(playback)=playback{
                                cap_direct::observe_portable_corrected(rig,local_a,local_z,&mesh.positions,first,&positions,indices,weights,&mesh.faces,
                                    &source_faces,&cap_faces,field,(&playback.spans[ordinal-1],playback.maximum_posed_difference),config,&p,b,c)?
                            }else{
                                cap_direct::observe_corrected(rig,local_a,local_z,&mesh.positions,first,&positions,indices,weights,&mesh.faces,
                                    &source_faces,&cap_faces,field,config,&p,b,c)?
                            }
                        }else{
                            cap_direct::observe(rig,local_a,local_z,&mesh.positions,first,&positions,indices,weights,&mesh.faces,
                                &source_faces,&cap_faces,config,&p,b,c)?
                        }
                    }else if let Some(proved)=common{proved}
                        else if affine{cap_path::observe(first,&positions,&source_faces,&mesh.faces,&cap_faces,config,&p,b,c)?}
                        else if config["schema"]=="asterion.native-decoded-cap-local-arc-path-proof/1"{
                            cap_arc::observe(rig,local_a,local_z,&mesh.positions,first,&positions,indices,weights,&mesh.faces,
                                &source_faces,&cap_faces,config,&p,b,c)?
                                .ok_or("E_SCOPE: actual changing relative joint pose is not an admitted independent-leaf arc bank")?
                        }else if matches!(config["schema"].as_str(),Some("asterion.native-decoded-cap-relative-rig-path-proof/1"|
                            "asterion.native-decoded-cap-relative-trs-path-proof/1")){
                            cap_nested::observe(rig,local_a,local_z,&mesh.positions,first,&positions,indices,weights,&mesh.faces,
                                &source_faces,&cap_faces,config,&p,b,c)?
                                .ok_or("E_SCOPE: actual nested cap path does not meet the admitted motion profile")?
                        }else{return Err("E_SCOPE: varying relative joint rotation/scale has no admitted cap trajectory proof".into());};
                    path["fromPose"]=poses[ordinal-1]["id"].clone();path["toPose"]=json!(id);
                }
                Ok((json!({"pose":id,"capFaces":cap_faces.len(),"wholeShellFacePairs":tested,"minimumCapAreaRatio":minimum_ratio,
                    "maximumCapAreaRatio":maximum_ratio,"minimumCapEdgeRatio":minimum_edge,"maximumCapEdgeRatio":maximum_edge,
                    "signedVolumeOrientationRetained":true,"registeredInteriorObservation":interior,"affinePoseInterval":path}),
                    trajectory.map(|_|positions)))
            })?;
            let held=crate::native_program::value_bytes(&check,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            let retained=positions.as_ref().map_or(0,Vec::capacity);
            let retained=u64::try_from(retained)?.checked_mul(24).ok_or("E_LIMIT: retained continuous cap endpoints")?;
            b.reserve(held.checked_add(retained).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: retained decoded cap pose observation")?)?;
            drop(previous.take());b.release(previous_bytes);
            previous=positions;previous_bytes=retained;reports.push(check);
        }
        Ok(json!({"state":"independently-reopened-conventional-cap-poses","poses":reports,
            "actualDecodedInverseBindAndWeightsUsed":true,"actualDecodedCorrectiveMorphsUsed":corrective.is_some(),"betweenPoseGuarantee":trajectory.is_some(),
            "actualDecodedLinearCorrectiveWeightAccessorsUsed":playback.is_some(),
            "poseGeometryAcceptance":if trajectory.is_some(){"adjacent-heldout-pairs-on-individually-proved-signed-joint-paths"}else{"recorded-source-poses-only"}}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;}
    result
}

/// A sampled displacement in the explicitly matching local hinge chart.
/// This is a geometric stress check, not a held-out observation or a solve.
fn local_hinge_pose(joints:&[Value],supported:&[bool],rotations:&Value,p:&Policy,
        b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let rows=array(rotations)?;
    if rows.is_empty()||rows.len()>joints.len()||supported.len()!=joints.len(){
        return Err("E_SCOPE: exact articulated hinge selection".into());
    }
    let mut pose=joints.iter().map(|j|json!({"translation":j["translation"],"rotation":j["rotation"],
        "scale":j["scale"],"id":j["id"]})).collect::<Vec<_>>();
    let mut seen=BTreeSet::new();
    for row in rows{
        b.charge(u64::try_from(joints.len())?.checked_add(128).ok_or("E_LIMIT: local hinge work")?,c)?;
        let name=row["joint"].as_str().filter(|x|!x.is_empty()).ok_or("E_BINDING: exact hinge joint identity")?;
        let i=joints.iter().position(|j|j["id"]==name).ok_or("E_BINDING: hinge joint absent from actual rig")?;
        if !seen.insert(i)||!supported[i]{return Err("E_BINDING: hinge must move an actual skinned region exactly once".into());}
        let axis=vector::<3>(&joints[i]["axis"])?;
        let size=finite(norm(axis))?;
        let [lo,hi]=vector::<2>(&joints[i]["limits"])?;
        let angle=number(&row["radians"])?;
        if size<=p.inverse_tolerance||lo>hi||angle<lo||angle>hi{
            return Err("E_RIG: selected local hinge axis or measured sample violates joint limits".into());
        }
        let base=quaternion(&joints[i]["rotation"],p.quaternion_tolerance)?;
        let (sine,cosine)=(0.5*angle).sin_cos();
        let [x,y,z]=scale(axis,sine/size);
        pose[i]["rotation"]=json!(qmul(base,[x,y,z,cosine]));
    }
    Ok(pose)
}

pub fn execute(asset:&Value,requirements:&Value,policy:&Value,fit:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let p=Policy::read(policy)?;let source=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let baseline=b.live_bytes;b.reserve(p.workspace(source)?)?;let result=(||->Result<Value>{
        b.charge(source.checked_add(1).ok_or("E_LIMIT: native rig source work")?,c)?;let mut output=asset.clone();
        let components=array(&output["components"])?;if components.len()>p.components{return Err("E_LIMIT: complete rig components".into());}
        let probes=match requirements.get("motionProbes"){None=>&[][..],Some(rows)=>array(rows)?.as_slice()};
        if !probes.is_empty()&&(fit||probes.len()<2||probes.len()>p.poses){
            return Err("E_SCOPE: bounded post-retopology compatibility checks only".into());
        }
        if array(&output["joints"])?.is_empty(){if !array(&requirements["components"])?.is_empty()||!array(&requirements["jointAnchors"])?.is_empty()||!array(&requirements["poses"])?.is_empty()||!probes.is_empty()||requirements.get("restConstraints").is_some(){return Err("E_RIG: rig obligations require actual joints".into());}
            return Ok(json!({"asset":output,"state":"not-applicable","reason":"independent-unrigged-asset","canonicalWrite":false}));}
        let anchor=if fit&&(!array(&requirements["jointAnchors"])?.is_empty()||requirements.get("restConstraints").is_some()){
            anchor_joints(&mut output,requirements,&p,b,c)?}else{Value::Null};
        let joints=array(&output["joints"])?.clone();if joints.len()>p.joints{return Err("E_LIMIT: actual native joint palette".into());}
        let mut joint_ids=BTreeSet::new();for joint in &joints{if !joint_ids.insert(joint["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_RIG: stable native joint identity")?){return Err("E_RIG: duplicate joint identity".into());}}
        let bind=worlds(&joints,&joints,&p,b,c)?;let inverses=array(&output["inverse_bind_matrices"])?;if inverses.len()!=joints.len(){return Err("E_RIG: complete actual inverse-bind matrices".into());}
        let rest_observation=if let Some(constraints)=requirements.get("restConstraints"){
            if output["lengthUnit"]!="m"||constraints["frame"]!=output["frame"]||output["frame"].as_str().is_none_or(str::is_empty){
                return Err("E_SCOPE: retained rest constraints changed the actual metric frame".into())
            }
            let points=bind.iter().map(|world|[world[0][3],world[1][3],world[2][3]]).collect::<Vec<_>>();
            rest_constraints::verify(&points,constraints,&p,b,c)?
        }else{Value::Null};
        let inverses=inverses.iter().map(|v|read_matrix(v,&p)).collect::<Result<Vec<_>>>()?;
        for(world,inverse)in bind.iter().zip(&inverses){let composed=m4(*world,*inverse);let identity=identity4();if (0..4).any(|i|(0..4).any(|j|(composed[i][j]-identity[i][j]).abs()>p.matrix_tolerance)){return Err("E_RIG: rest hierarchy and inverse bind disagree".into());}}
        let rows=array(&requirements["components"])?;let mut reports=Vec::new();let mut meshes=Vec::new();let mut skin=Vec::new();let mut correctives=Vec::new();
        let components=output["components"].as_array_mut().ok_or("E_TYPE: actual editable rig components")?;
        if rows.len()!=components.len(){return Err("E_RIG: every component requires an explicit rig applicability declaration".into());}
        for component in components.iter_mut(){let selected=rows.iter().filter(|row|row["component"]==component["id"]).collect::<Vec<_>>();if selected.len()!=1{return Err("E_SCOPE: unique actual rig component requirement".into());}let requirement=selected[0];
            if requirement["mode"]=="rigid-independent"{if !array(&component["weights"])?.is_empty()||!array(&component["joint_indices"])?.is_empty(){return Err("E_RIG: independent rigid component contains unexpected body skin".into());}reports.push(json!({"component":component["id"],"state":"rigid-independent"}));meshes.push(None);skin.push(None);
                if !component["capCorrective"].is_null(){return Err("E_SCOPE: pose corrective needs actual articulated source".into());}
                correctives.push(None);continue;}
            if requirement["mode"]!="articulated"{return Err("E_TYPE: explicit articulated or rigid-independent component mode".into());}
            let m=mesh(component,&p,b,c)?;let(w,witness)=if fit{weights(&m,requirement,joints.len(),&p,b,c)?}else{(retained_weights(component,m.positions.len(),joints.len(),&p)?,Value::Null)};
            if fit{let ids=w.iter().map(|row|row.iter().enumerate().filter(|(_,v)|**v>0.).map(|(j,_)|j).collect::<Vec<_>>()).collect::<Vec<_>>();let values=w.iter().map(|row|row.iter().filter(|v|**v>0.).copied().collect::<Vec<_>>()).collect::<Vec<_>>();component["joint_indices"]=json!(ids);component["weights"]=json!(values);}
            let field=if component["capCorrective"].is_null(){None}else{
                if fit{return Err("E_SCOPE: retained corrective field cannot silently acquire new baseline skin".into());}
                cap_corrective::Field::read(component,&joints,array(&component["faceLabels"])?,b,c)?
            };
            correctives.push(field);
            reports.push(json!({"component":component["id"],"acquisition":witness}));meshes.push(Some(m));skin.push(Some(w));
        }
        let poses=array(&requirements["poses"])?;
        if poses.is_empty()||poses.len()>p.poses{return Err("E_EVIDENCE: articulated acquisition requires a bounded pose bank".into());}
        let check=|local:&[Value],b:&mut Budget|->Result<Vec<Value>>{
            let world=worlds(&joints,local,&p,b,c)?;let matrices=world.iter().zip(&inverses).map(|(w,i)|m4(*w,*i)).collect::<Vec<_>>();
            let duals=matrices.iter().map(|m|polar_dual(*m,&p,b,c)).collect::<Result<Vec<_>>>()?;let mut checked=Vec::new();
            for(i,(m,w))in meshes.iter().zip(&skin).enumerate(){if let(Some(m),Some(w))=(m,w){
                let observed=b.with_live_scope(|b|->Result<Value>{
                    let corrected=correctives[i].as_ref().map(|field|field.corrected(&m.positions,local,b,c)).transpose()?;
                    pose_component(m,w,&matrices,&duals,corrected.as_deref(),&p,b,c)
                })?;
                let extent=crate::native_program::value_bytes(&observed,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(extent.checked_add(256).ok_or("E_LIMIT: retained corrected rig pose")?)?;
                checked.push(json!({"component":components[i]["id"],"observation":observed}));
            }}
            Ok(checked)
        };
        let mut pose_ids=BTreeSet::new();
        let(mut pose_reports,mut stress_reports,mut probe_reports)=(Vec::new(),Vec::new(),Vec::new());
        for pose in poses{
            let id=pose["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact pose identity")?;
            if !pose_ids.insert(id){return Err("E_EVIDENCE: duplicate native pose identity".into());}
            let evidence=array(&pose["evidence"])?;
            let heldout=pose["partition"]=="heldout"&&pose["independent"]==true&&!evidence.is_empty();
            let generated=pose["partition"]=="generated-stress"&&pose["independent"]==false&&evidence.is_empty();
            if !heldout&&!generated{return Err("E_EVIDENCE: actual pose source and partition must agree".into());}
            let checked=check(array(&pose["joints"])?,b)?;
            if heldout{
                pose_reports.push(json!({"pose":id,"evidence":evidence,"components":checked,"usedForFitting":false}));
            }else{
                stress_reports.push(json!({"pose":id,"independent":false,"components":checked,"usedForFitting":false}));
            }
        }
        if !probes.is_empty(){
            let mut supported=vec![false;joints.len()];
            for weights in skin.iter().flatten(){
                for row in weights{
                    b.charge(u64::try_from(joints.len())?,c)?;
                    for(i,w)in row.iter().enumerate(){supported[i]|=*w>0.;}
                }
            }
            // worlds() has already verified the strict parent-before-child hierarchy.
            for i in (0..joints.len()).rev(){
                if supported[i]&&!joints[i]["parent"].is_null(){supported[count(&joints[i]["parent"])?]=true;}
            }
            let mut moved=false;
            for probe in probes{
                let local=local_hinge_pose(&joints,&supported,&probe["rotations"],&p,b,c)?;
                let checked=check(&local,b)?;
                moved|=checked.iter().any(|r|r["observation"]["maximumDualDisplacement"].as_f64()
                    .is_some_and(|travel|travel>p.minimum_edge));
                let report=json!({"clock":probe["clock"],"localPose":local,"components":checked,
                    "independent":false,"usedForFitting":false,"continuousPathVerified":false});
                let bytes=crate::native_program::value_bytes(&report,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes)?;probe_reports.push(report);
            }
            if !moved{return Err("E_UNIDENTIFIED: sampled angles did not resolve actual skin travel".into());}
        }
        let witness=json!({"anchors":anchor,"restConstraints":rest_observation,"components":reports,"poses":pose_reports,"generatedPoseChecks":stress_reports,
            "motionProbeChecks":probe_reports,"independentEmpiricalAcceptance":"pending","acquisitionPerformed":fit});
        let status=if pose_reports.is_empty(){"generated-rig-stress-only"}else{"native-rig-predicates-satisfied"};
        output["rigAcquisition"]=witness.clone();Ok(json!({"asset":output,"state":status,"witness":witness,"canonicalWrite":false}))
    })();b.live_bytes=baseline;if let Ok(value)=&result{let size=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(size)?;b.charge(size.div_ceil(16)+1,c)?;}result
}

#[cfg(test)]
mod future_native_skin_regressions{
    use super::*;
    fn policy()->Policy{Policy{vertices:32,faces:32,joints:4,influences:4,components:4,poses:4,iterations:100,pairs:1000,polar_iterations:64,
        minimum_edge:1e-12,minimum_area:1e-12,minimum_scale:1e-9,maximum_scale:100.,weight_tolerance:1e-9,quaternion_tolerance:1e-9,
        matrix_tolerance:1e-9,inverse_tolerance:1e-12,polar_tolerance:1e-12,solver_tolerance:1e-10,minimum_edge_ratio:0.01,maximum_edge_ratio:100.,
        minimum_area_ratio:0.0001,maximum_area_ratio:10000.,maximum_skin_difference:100.}}
    #[test]
    fn sampled_local_hinge_uses_the_actual_axis_limits_and_skin_incidence()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(8<<20,1_000_000);let p=policy();
        let base=vec![json!({"id":"fold","axis":[0.,0.,2.],"limits":[-1.,2.],
            "translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]})];
        let selected=json!([{"joint":"fold","radians":std::f64::consts::FRAC_PI_2}]);
        let actual=local_hinge_pose(&base,&[true],&selected,&p,&mut b,&c)?;
        let point=affine(trs(&actual[0],&p)?,[1.,0.,0.]);
        assert!(norm(sub(point,[0.,1.,0.]))<1e-12);
        assert_eq!(base[0]["rotation"],json!([0.,0.,0.,1.]));
        assert!(local_hinge_pose(&base,&[false],&selected,&p,&mut b,&c).is_err());
        assert!(local_hinge_pose(&base,&[true],&json!([{"joint":"fold","radians":2.1}]),&p,&mut b,&c).is_err());
        assert!(local_hinge_pose(&base,&[true],&json!([selected[0],selected[0]]),&p,&mut b,&c).is_err());
        Ok(())
    }
    #[test]
    fn actual_harmonic_solution_matches_the_independent_symmetric_boundary_problem()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(8<<20,1_000_000);let p=policy();
        let m=mesh(&json!({"vertices":[[-1.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]]}),&p,&mut b,&c)?;
        let request=json!({"support":[[0],[1],[0,1]],"seeds":[{"vertex":0,"joints":[0],"weights":[1.]},{"vertex":1,"joints":[1],"weights":[1.]}]});
        let(actual,witness)=weights(&m,&request,2,&p,&mut b,&c)?;
        assert_eq!(actual[0],vec![1.,0.]);assert_eq!(actual[1],vec![0.,1.]);assert!((actual[2][0]-0.5).abs()<1e-12);assert!((actual[2][1]-0.5).abs()<1e-12);
        assert!(witness["projectedKktResidual"].as_f64().unwrap()<=p.solver_tolerance);assert_eq!(witness["heldoutPosesUsedForFitting"],false);Ok(())
    }
    #[test]
    fn an_unseeded_disconnected_surface_does_not_acquire_an_invented_skin()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(8<<20,1_000_000);let p=policy();
        let m=mesh(&json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[3.,0.,0.],[4.,0.,0.],[3.,1.,0.]],"triangles":[[0,1,2],[3,4,5]]}),&p,&mut b,&c)?;
        let request=json!({"support":[[0],[0],[0],[0],[0],[0]],"seeds":[{"vertex":0,"joints":[0],"weights":[1.]}]});
        assert!(weights(&m,&request,1,&p,&mut b,&c).is_err());Ok(())
    }
    #[test]
    fn polar_skinning_preserves_actual_stretch_and_translation()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(8<<20,1_000_000);let p=policy();
        let matrix=[[2.,0.25,0.,4.],[0.,1.,0.,-2.],[0.,0.,0.5,3.],[0.,0.,0.,1.]];
        let dual=polar_dual(matrix,&p,&mut b,&c)?;let(actual,linear)=blend(&[0],&[1.],&[matrix],&[dual],&p,&mut b,&c)?;
        for point in [[0.,0.,0.],[1.,2.,3.],[-3.,1.,2.]]{let expected=affine(matrix,point);for result in [affine(actual,point),affine(linear,point)]{
            for axis in 0..3{assert!((result[axis]-expected[axis]).abs()<1e-9);}}}Ok(())
    }
}

#[cfg(test)]
mod decoded_cap_fixtures{
    use super::*;
    #[test]
    fn actual_reopened_cap_skin_and_inverse_bind_control_alternate_observation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let joint=|name:&str,t:[f64;3]|json!({"id":name,"parent":null,"translation":t,
            "rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let rig=json!({"matrixConvention":"row-major","joints":[joint("a",[0.;3]),joint("b",[0.;3])],
            "inverse_bind_matrices":[identity4(),identity4()]});
        let pose=|i:usize,z:f64|json!({"id":format!("heldout-{i}"),"partition":"heldout","independent":true,
            "evidence":[format!("original-capture-{i}")],"joints":[joint("a",[0.;3]),joint("b",[0.,0.,z])]});
        let poses=[pose(1,0.1),pose(2,-1.)];
        let policy=json!({"maximumVertices":16,"maximumFaces":24,"maximumJoints":2,"maximumInfluences":2,
            "maximumComponents":1,"maximumPoses":2,"maximumIterations":1,"maximumPairChecks":128,"maximumPolarIterations":16,
            "minimumEdgeLength":1e-8,"minimumDoubleArea":1e-8,"minimumScale":0.001,"maximumScale":100.,
            "weightTolerance":1e-7,"quaternionTolerance":1e-7,"matrixTolerance":1e-7,"inverseTolerance":1e-10,
            "polarTolerance":1e-8,"solverTolerance":1e-8,"minimumEdgeRatio":0.25,"maximumEdgeRatio":4.,
            "minimumAreaRatio":0.25,"maximumAreaRatio":4.,"maximumDualLinearDifference":0.1});
        let mut mesh=json!({"vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],
            "triangles":[[0,2,1],[0,1,3],[0,3,2],[1,2,3]],"joint_indices":[[1],[1],[1],[1]],"weights":[[1.],[1.],[1.],[1.]]});
        let cap=[json!("cap")];let roles=[json!("old"),json!("cap"),json!("old"),json!("old")];
        let supported=observe_decoded_cap_poses(&mesh,&rig,&poses,&policy,&cap,&roles,&[],&mut b,&c).unwrap();
        assert_eq!(supported["state"],"independently-reopened-conventional-cap-poses");
        assert_eq!(supported["poses"].as_array().unwrap().len(),2);
        mesh["id"]=json!("capped-body");
        let mut measured=poses.clone();
        let first=json!({"schema":"asterion.registered-trim-cap-interior-pose/1","component":"capped-body",
            "sourceSha256":"a".repeat(64),"pose":"heldout-1","coordinateFrame":"component-local-metric",
            "registration":"independent-metric-observation","samples":[{"id":"interior-return","faceLabel":"cap",
                "bindPointMeters":[0.25,0.,0.25],"measuredPointMeters":[0.25,0.,0.35],
                "registrationRadiusMeters":0.001,"maximumTotalErrorMeters":0.005}]});
        measured[0]["evidence"][0]=first;
        let support=observe_decoded_cap_poses(&mesh,&rig,&measured,&policy,&cap,&roles,&[],&mut b,&c).unwrap();
        assert_eq!(support["poses"][0]["registeredInteriorObservation"]["sampleCount"],1);
        assert!(observe_decoded_cap_poses(&mesh,&rig,&measured,&policy,&cap,&roles,&cap,&mut b,&c).is_err());
        let mut second=measured[0]["evidence"][0].clone();
        second["sourceSha256"]=json!("b".repeat(64));second["pose"]=json!("heldout-2");
        second["samples"][0]["measuredPointMeters"]=json!([0.25,0.,-0.75]);
        measured[1]["evidence"][0]=second;
        assert!(observe_decoded_cap_poses(&mesh,&rig,&measured,&policy,&cap,&roles,&cap,&mut b,&c).is_ok());
        measured[0]["evidence"][0]["samples"][0]["measuredPointMeters"]=json!([0.25,0.,0.37]);
        assert!(observe_decoded_cap_poses(&mesh,&rig,&measured,&policy,&cap,&roles,&[],&mut b,&c).is_err());
        mesh["joint_indices"]=json!([[0],[0],[0],[1]]);
        assert!(observe_decoded_cap_poses(&mesh,&rig,&poses,&policy,&cap,&roles,&[],&mut b,&c).is_err());
    }
}
