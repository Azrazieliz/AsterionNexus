//! Typed metric parts and actual revolved profiles for editable E03 assemblies.
//! Their production closure can be invoked without a learned proposal; the
//! independent surface/radial/GLB observations consume the real triangles.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

type V3=[f64;3];
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite metric part input".into())}
fn positive(v:&Value)->Result<f64>{number(v).and_then(|n|if n>0.{Ok(n)}else{Err("E_RANGE: positive part extent".into())})}
fn vector(v:&Value)->Result<V3>{let row=v.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: exact metric part frame vector")?;
    Ok([number(&row[0])?,number(&row[1])?,number(&row[2])?])}
fn cap(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().filter(|n|*n>0).ok_or("E_LIMIT: explicit metric assembly grant")?)?)}
fn add(a:V3,b:V3)->V3{std::array::from_fn(|i|a[i]+b[i])}
fn sub(a:V3,b:V3)->V3{std::array::from_fn(|i|a[i]-b[i])}
fn scale(a:V3,s:f64)->V3{a.map(|u|s*u)}
fn dot(a:V3,b:V3)->f64{(0..3).map(|i|a[i]*b[i]).sum()}
fn cross(a:V3,b:V3)->V3{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn length(a:V3)->f64{a[0].hypot(a[1]).hypot(a[2])}
fn unit(v:V3)->Result<V3>{let n=length(v);if n<=0.||!n.is_finite(){return Err("E_GEOMETRY: nonsingular metric part frame normal".into());}Ok(scale(v,1./n))}
#[derive(Clone,Copy)]
struct Frame{origin:V3,u:V3,v:V3,axis:V3}
impl Frame{
    fn apply(&self,p:V3)->V3{add(self.origin,add(scale(self.u,p[0]),add(scale(self.v,p[1]),scale(self.axis,p[2]))))}
}
#[path="owned_rational_profile_loft.rs"]mod rational_loft;
#[path="owned_rational_surface_patch.rs"]mod rational_patch;
#[path="owned_axis_assembly_ports.rs"]mod ports;
struct PathChart{parameters:Vec<f64>,heights:Vec<f64>,closed:bool,coincident_last_column:bool,bounds:[[f64;2];2],ring_size:usize,cross_section_uv:Vec<[f64;2]>,smooth_normals:Option<Vec<V3>>,accuracy:Value}
struct MetricPart{vertices:Vec<V3>,faces:Vec<([usize;3],&'static str)>,axial:Option<(usize,f64)>,profile:Option<PathChart>}
fn quad(part:&mut MetricPart,a:usize,z:usize,q:usize,w:usize,label:&'static str){
    part.faces.push(([a,z,q],label));
    part.faces.push(([a,q,w],label));
}
fn cuboid(dimensions:V3,center:V3)->Result<MetricPart>{
    if dimensions.into_iter().any(|d|d<=0.){return Err("E_RANGE: positive authored rectangular section".into());}
    let mut part=MetricPart{vertices:Vec::with_capacity(8),faces:Vec::with_capacity(12),axial:None,profile:None};
    for p in [[-1.,-1.,-1.],[1.,-1.,-1.],[1.,1.,-1.],[-1.,1.,-1.],
              [-1.,-1.,1.],[1.,-1.,1.],[1.,1.,1.],[-1.,1.,1.]]{
        part.vertices.push(std::array::from_fn(|i|center[i]+p[i]*dimensions[i]*0.5));
    }
    for f in [[0,3,2,1],[4,5,6,7],[0,1,5,4],[1,2,6,5],[2,3,7,6],[3,0,4,7]]{
        quad(&mut part,f[0],f[1],f[2],f[3],"rectangular-section");
    }
    Ok(part)
}
fn sleeve(outer:f64,inner:Option<f64>,z0:f64,z1:f64,n:usize,b:&mut Budget,c:&AtomicBool)->Result<MetricPart>{
    if z0>=z1||n<8{return Err("E_RANGE: actual positive axial section and editable facet count".into());}
    // The bore field specifies the minimum aperture, rather than a sampled
    // vertex radius. Its polygon therefore circumscribes the requested circle.
    let bore=inner.map(|r|r/libm::cos(std::f64::consts::PI/n as f64));
    if bore.is_some_and(|r|!r.is_finite()||r>=outer){return Err("E_RANGE: actual finite bearing wall thickness".into());}
    let mut part=MetricPart{vertices:Vec::with_capacity(4*n+2),faces:Vec::with_capacity(8*n),axial:Some((n,outer)),profile:None};
    for (r,z) in [(outer,z0),(outer,z1),(bore.unwrap_or(0.),z0),(bore.unwrap_or(0.),z1)]{
        if r==0.{continue;}
        for k in 0..n{
            b.charge(96,c)?;
            let angle=std::f64::consts::TAU*k as f64/n as f64;
            part.vertices.push([r*libm::cos(angle),r*libm::sin(angle),z]);
        }
    }
    let bottom=2*n;let top=bottom+1;
    if bore.is_none(){part.vertices.push([0.,0.,z0]);part.vertices.push([0.,0.,z1]);}
    for i in 0..n{
        b.charge(1,c)?;let j=(i+1)%n;
        quad(&mut part,i,j,n+j,n+i,"outer-wall");
        if bore.is_some(){
            quad(&mut part,2*n+i,3*n+i,3*n+j,2*n+j,"bore-wall");
            quad(&mut part,i,2*n+i,2*n+j,j,"base-annular-ring");
            quad(&mut part,n+i,n+j,3*n+j,3*n+i,"top-annular-ring");
        }else{
            part.faces.push(([bottom,j,i],"shaft-base"));
            part.faces.push(([top,n+i,n+j],"shaft-end"));
        }
    }
    Ok(part)
}

// The metric chart is a real continuous local parameterization. Every
// seam shares the same welded positional IDs, while only the two sides of the
// unwrapped axial cut intentionally have different UV IDs.
fn authored_uv(index:usize,face:[usize;3],role:&str,points:&[V3],axial:Option<(usize,f64)>,
               profile:Option<&PathChart>,vertex:usize,k:usize)->Result<(usize,bool,[f64;2])>{
    if let Some(chart)=profile{
        let last=chart.heights[chart.heights.len()-1];
        let first=chart.heights[0];let ring=chart.ring_size;
        if matches!(role,"rational-profile-side"|"rational-patch-surface"){
            let wrap=chart.closed&&vertex%ring==0&&face.iter().any(|id|id%ring==ring-1);
            let u=if wrap{1.}else{chart.parameters[vertex%ring]};
            let v=(chart.heights[vertex/ring]-first)/(last-first);
            return Ok((0,wrap,[u,v]));
        }
        let [x,y]=chart.cross_section_uv[vertex];let [lo,hi]=chart.bounds;
        let (u,v)=((x-lo[0])/(hi[0]-lo[0]),(y-lo[1])/(hi[1]-lo[1]));
        if !u.is_finite()||!v.is_finite(){return Err("E_UV: actual metric loft cap has no finite two-dimensional chart".into());}
        return match role{
            "rational-profile-start-cap"=>Ok((1,false,[u,1.-v])),
            "rational-profile-end-cap"=>Ok((2,false,[u,v])),
            _=>Err("E_BINDING: known native rational profile chart role".into())
        };
    }
    if let Some((n,radius))=axial{
        let match_chart=match role{
            "outer-wall"=>0,"bore-wall"=>1,"base-annular-ring"|"shaft-base"=>2,
            "top-annular-ring"|"shaft-end"=>3,
            _=>return Err("E_BINDING: known actual axially charted part face".into()),
        };
        if match_chart>=2{
            let [x,y,_]=points[vertex];
            // Base faces look down -Z; preserving positive edit UV orientation
            // requires mirroring across X in that local section.
            let flip=if match_chart==2{-1.}else{1.};
            return Ok((match_chart,false,[0.5+0.48*x/radius,0.5+flip*0.48*y/radius]));
        }
        let circumferential=vertex%n;
        let wrap=circumferential==0&&face.iter().any(|id|id%n==n-1);
        let u=if wrap{1.}else{circumferential as f64/n as f64};
        let upper=(vertex/n)%2==1;
        return Ok((match_chart,wrap,[if match_chart==1{1.-u}else{u},if upper{1.}else{0.}]));
    }
    let chart=index/2;
    let coords=if index%2==0{[[0.,0.],[1.,0.],[1.,1.]]}else{[[0.,0.],[1.,1.],[0.,1.]]};
    Ok((chart,false,coords[k]))
}
fn output_part(part:MetricPart,id:&str,frame:&Frame,material:usize,attached:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let f=part.faces.len();let size=part.faces.len().checked_mul(3072).ok_or("E_LIMIT: editable assembly output")?;
    b.reserve(u64::try_from(size)?)?;
    let positions=part.vertices.iter().map(|p|frame.apply(*p)).collect::<Vec<_>>();
    if positions.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite metric assembly vertices".into());}
    let mut vertices=Vec::with_capacity(3*f);let mut normals=Vec::with_capacity(3*f);
    let mut uv=Vec::with_capacity(3*f);let mut faces=Vec::with_capacity(f);
    let mut topology=Vec::with_capacity(3*f);let mut labels=Vec::with_capacity(f);
    let mut chart_ids=Vec::with_capacity(3*f);let mut atlas_ids=BTreeMap::new();
    for (i,(indices,label)) in part.faces.into_iter().enumerate(){
        b.charge(128,c)?;
        let local=indices.map(|v|positions[v]);
        let normal=unit(cross(sub(local[1],local[0]),sub(local[2],local[0])))?;
        let first=vertices.len();
        for (k,&index) in indices.iter().enumerate(){
            let (chart,wrap,coordinate)=authored_uv(i,indices,label,&part.vertices,part.axial,part.profile.as_ref(),index,k)?;
            let id=atlas_ids.len();
            chart_ids.push(*atlas_ids.entry((chart,index,wrap)).or_insert(id));
            let shading=if let Some(source)=part.profile.as_ref().and_then(|chart|chart.smooth_normals.as_ref()){
                let n=*source.get(index).ok_or("E_INTEGRITY: complete rational patch normal chart")?;
                unit(add(scale(frame.u,n[0]),add(scale(frame.v,n[1]),scale(frame.axis,n[2]))))?
            }else{normal};
            let canonical=part.profile.as_ref().filter(|chart|chart.coincident_last_column&&index%chart.ring_size+1==chart.ring_size)
                .map_or(index,|chart|index-(chart.ring_size-1));
            vertices.push(local[k]);normals.push(shading);topology.push(canonical);
            let base=[(chart%3)as f64,(chart/3)as f64];
            uv.push(std::array::from_fn::<_,2,_>(|j|(base[j]+0.03+0.94*coordinate[j])/3.0));
        }
        faces.push([first,first+1,first+2]);labels.push(label);
    }
    let (ji,w)=if attached{
        (json!(vec![[0,0,0,0];vertices.len()]),json!(vec![[1.,0.,0.,0.];vertices.len()]))
    }else{(json!([]),json!([]))};
    let profile=part.profile.map(|p|{
        let mut value=p.accuracy;
        if value["controlRows"].is_u64() && value["controlColumns"].is_u64(){
            value["localToAuthoredFrame"]=json!({"origin":frame.origin,"u":frame.u,"v":frame.v,"axis":frame.axis});
        }
        value
    });
    Ok(json!({"id":id,"material":material,"vertices":vertices,"normals":normals,"triangles":faces,
        "uv":uv,"uvVertices":chart_ids,"topologyVertices":topology,"faceLabels":labels,"weights":w,"joint_indices":ji,
        "attachedToHinge":attached,"profileTessellation":profile,"editableChartMethod":"continuous-section-atlas-with-metric-seam-aliases"}))
}

pub(crate) fn construct(request:&Value,limits:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        if request["schema"]!="asterion.native-axis-assembly/1"{return Err("E_TYPE: typed metric axis assembly request".into());}
        let axis=unit(vector(&request["axisDirection"])?)?;
        let u=vector(&request["radialReference"])?;
        let u=unit(sub(u,scale(axis,dot(axis,u))))?;
        let frame=Frame{origin:vector(&request["axisOriginMetres"])?,u,v:unit(cross(axis,u))?,axis};
        let scene_frame=request["frame"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: exact source assembly frame")?;
        let materials=request["materials"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: authored assembly material roster")?;
        let parts=request["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: authored typed assembly parts")?;
        if parts.len()>cap(limits,"maximumComponents")?||materials.len()>cap(limits,"maximumMaterials")?{
            return Err("E_LIMIT: actual assembly parts and material roster".into());
        }
        let max_faces=cap(limits,"maximumFaces")?.min(cap(limits,"maximumVertices")?/3);
        let max_segments=cap(limits,"maximumRingSegments")?;
        let mut counters=0usize;let mut assets=Vec::with_capacity(parts.len());let mut ids=BTreeSet::new();
        let mut definitions=Vec::with_capacity(parts.len());
        let mut attached_count=0usize;
        for row in parts{
            b.charge(1,c)?;
            let id=row["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_BINDING: actual editable axis assembly part ID")?;
            if !ids.insert(id){return Err("E_IDENTITY: duplicate editable assembly part".into());}
            let material=usize::try_from(row["material"].as_u64().ok_or("E_TYPE: authored part material binding")?)?;
            let attached=row["attachedToHinge"].as_bool().ok_or("E_TYPE: explicit fixed or hinge-attached part authority")?;
            if attached{attached_count+=1;}
            if material>=materials.len(){return Err("E_BINDING: authored assembly material index outside asset".into());}
            let shape=row["shape"].as_str().ok_or("E_TYPE: actual metric part constructor")?;
            let reservation=if shape=="box"{12usize}else if matches!(shape,"rational-loft"|"rational-patch"){0}else{
                let n=cap(row,"segments")?;
                if n>max_segments||n>max_faces/8{return Err("E_LIMIT: actual requested sectional facet count".into());}
                n.checked_mul(8).ok_or("E_LIMIT: actual sectional face extent")?
            };
            b.reserve(u64::try_from(reservation)?.checked_mul(192).ok_or("E_LIMIT: temporary source assembly buffers")?)?;
            let part=match shape{
                "box"=>cuboid(vector(&row["dimensionsMetres"])?,vector(&row["centerMetres"])?)?,
                "rational-loft"=>rational_loft::construct(row,max_faces.saturating_sub(counters),b,c)?,
                "rational-patch"=>rational_patch::construct(row,max_faces.saturating_sub(counters),b,c)?,
                "sleeve"=>sleeve(positive(&row["outerRadiusMetres"])?,Some(positive(&row["innerRadiusMetres"])?),
                    number(&row["startMetres"])?,number(&row["endMetres"])?,cap(row,"segments")?,b,c)?,
                "shaft"=>sleeve(positive(&row["radiusMetres"])?,None,number(&row["startMetres"])?,number(&row["endMetres"])?,
                    cap(row,"segments")?,b,c)?,
                _=>return Err("E_TYPE: unsupported typed native axis assembly shape".into()),
            };
            counters=counters.checked_add(part.faces.len()).filter(|n|*n<=max_faces).ok_or("E_LIMIT: complete editable assembly face budget")?;
            definitions.push((id,row,part,material,attached));
        }
        let assembly=definitions.iter().map(|(id,row,part,_,_)|(*id,*row,part)).collect::<Vec<_>>();
        let (poses,attachment_proof)=ports::resolve(&assembly,&frame,b,c)?;
        drop(assembly);
        for ((id,_,part,material,attached),pose) in definitions.into_iter().zip(&poses){
            assets.push(output_part(part,id,pose,material,attached,b,c)?);
        }
        let hinge=request["hinge"].as_str().filter(|s|!s.is_empty());
        if (attached_count>0)!=hinge.is_some(){return Err("E_BINDING: declared articulation and actual attached part disagree".into());}
        let mut joint_rows=json!([]);let mut inverse=json!([]);
        if let Some(name)=hinge{
            if name.len()>256||ids.contains(name){return Err("E_IDENTITY: distinct exact articulated assembly role".into());}
            let [x,y,z]=frame.origin;
            joint_rows=json!([{"id":name,"name":name,"parent":null,"translation":frame.origin,
                "rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],
                "nativeLocalHingeAxis":axis,"role":"actual-radial-articulation"}]);
            inverse=json!([[[1.,0.,0.,-x],[0.,1.,0.,-y],[0.,0.,1.,-z],[0.,0.,0.,1.]]]);
        }
        let interfaces=request["radialInterfaces"].as_array().ok_or("E_TYPE: explicitly authored radial assembly interfaces")?;
        if interfaces.len()>parts.len().saturating_mul(2){return Err("E_LIMIT: actual radial assembly interface extent".into());}
        let interfaces=interfaces.iter().map(|row|{
            let bore=row["outerComponent"].as_str().filter(|n|ids.contains(n)).ok_or("E_BINDING: authored outer bore component")?;
            let shaft=row["innerComponent"].as_str().filter(|n|ids.contains(n)&&*n!=bore).ok_or("E_BINDING: authored inner shaft component")?;
            Ok(json!({"outerComponent":bore,"innerComponent":shaft,"axisOriginMetres":frame.origin,"axisDirection":frame.axis,
                "minimumRadialClearanceMetres":positive(&row["minimumRadialClearanceMetres"])?}))
        }).collect::<Result<Vec<_>>>()?;
        let clearance=match request.get("boundaryClearances"){
            Some(rows)=>rows.as_array().map(Vec::as_slice).ok_or("E_TYPE: explicit actual design boundary constraints")?,
            None=>&[],
        };
        if clearance.len()>parts.len().checked_mul(parts.len()).ok_or("E_LIMIT: actual design clearance pair population")?{
            return Err("E_LIMIT: authored entire boundary constraint extent".into());
        }
        let mut seated=BTreeSet::new();
        for row in clearance{
            b.charge(64,c)?;
            let a=row["firstComponent"].as_str().filter(|v|ids.contains(v)).ok_or("E_SCOPE: actual first independent clearance component")?;
            let z=row["secondComponent"].as_str().filter(|v|ids.contains(v)).ok_or("E_SCOPE: actual second independent clearance component")?;
            let pair=[a.min(z),a.max(z)];
            if a==z||!seated.insert(pair)||row.as_object().is_none_or(|fields|fields.len()!=3){
                return Err("E_SCOPE: distinct and complete actual authored component clearance relations".into());
            }
            positive(&row["minimumDistanceMetres"])?;
        }
        Ok(json!({"asset":{"frame":scene_frame,"lengthUnit":"m","matrixConvention":"row-major","materials":materials,"components":assets,
            "joints":joint_rows,"inverse_bind_matrices":inverse,"extras":{"asterionAxisAssembly":{"frame":scene_frame,"axis":frame.axis,
                "origin":frame.origin,"radialReference":frame.u,"inputSchema":request["schema"],"nativeInputs":request,"portPlacement":attachment_proof,"boundaryClearances":clearance,
                "manifestScope":"authored explicit primitive construction, not inferred original anatomy"}}},
            "radialInterfaces":interfaces,"portPlacement":attachment_proof,"boundaryClearances":clearance,"canonicalWrite":false,"actualFaces":counters}))
    })?;
    let bytes=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;Ok(out)
}

#[cfg(test)]
mod authored_fixture {
    use super::*;
    #[test]
    fn actual_named_triangular_ports_place_parts_even_when_child_is_authored_first(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let limits=json!({"maximumFaces":8192,"maximumVertices":32768,"maximumComponents":5,
            "maximumMaterials":4,"maximumRingSegments":256});
        let mut scene=json!({"schema":"asterion.native-axis-assembly/1","frame":"bench-metric","axisDirection":[0,0,1],
            "radialReference":[1,0,0],"axisOriginMetres":[0.,0.,0.],
            "materials":[{"id":"steel","base_color":[0.3,0.3,0.34,1],"roughness":0.4,"metallic":0.9}],
            "components":[
                {"id":"child","shape":"box","dimensionsMetres":[0.1,0.1,0.02],"centerMetres":[0.,0.,0.],"material":0,"attachedToHinge":false,
                    "surfacePorts":[{"id":"base","face":0,"tangentEdge":0,"barycentric":[0.25,0.5,0.25]}],
                    "attach":{"component":"parent","parentPort":"top","ownPort":"base","separationMetres":0.03,
                        "twistRadians":0.3,"maximumResidualMetres":1e-5}},
                {"id":"parent","shape":"box","dimensionsMetres":[0.2,0.2,0.02],"centerMetres":[0.,0.,0.],"material":0,"attachedToHinge":false,
                    "surfacePorts":[{"id":"top","face":2,"tangentEdge":0,"barycentric":[0.25,0.5,0.25]}]}],
            "radialInterfaces":[]});
        let output=construct(&scene,&limits,&mut b,&c).unwrap();
        let proof=&output["portPlacement"][0];
        let before=vector(&proof["parentPort"]["worldPositionMetres"]).unwrap();
        let after=vector(&proof["ownPort"]["worldPositionMetres"]).unwrap();
        assert!(length(sub(sub(after,before),[0.,0.,0.03]))<1e-12);
        assert!(after[2]>before[2]);
        assert_eq!(output["asset"]["extras"]["asterionAxisAssembly"]["portPlacement"],output["portPlacement"]);
        scene["components"][1]["attach"]=json!({"component":"child","parentPort":"base","ownPort":"top",
            "separationMetres":0.03,"twistRadians":0.0,"maximumResidualMetres":1e-5});
        assert!(construct(&scene,&limits,&mut b,&c).unwrap_err().to_string().contains("attachment graph contains a cycle"));
    }
    #[test]
    fn original_tensor_controls_are_checked_against_the_actual_conventional_patch()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let limits=json!({"maximumFaces":1024,"maximumVertices":3072,"maximumComponents":4,
            "maximumMaterials":4,"maximumRingSegments":32});
        let recipe=json!({"schema":"asterion.native-axis-assembly/1","frame":"bench-metric","axisDirection":[0,0,1],
            "radialReference":[1,0,0],"axisOriginMetres":[0.,0.,0.],
            "materials":[{"id":"shell","base_color":[0.25,0.5,0.75,1.]}],
            "components":[{"id":"panel","shape":"rational-patch","material":0,"attachedToHinge":false,
                "maximumRefinementDepth":5,"maximumChordDeviationMetres":0.04,"controlNetScale":[1.,1.,1.4],
                "controlNetMetres":[[[0.,0.,0.,1.],[1.,0.,0.,1.]],[[0.,1.,0.,1.],[1.,1.,0.2,1.]]]}],
            "radialInterfaces":[]});
        let policy=json!({"maximumVertices":3072,"maximumFaces":1024,"maximumComponents":4,"maximumOperations":16,
            "maximumSweeps":8,"maximumCharts":128,"maximumChartFaces":1024,"maximumPairChecks":500000,
            "maximumConstraintEdges":3072,"maximumVertexSources":4,"maximumFaceSources":4,"maximumSkinInfluences":4,
            "maximumSolverIterations":20,"maximumOutputVertices":3072,"maximumLabelBytes":64,"minimumDoubleArea":1.0e-12,
            "splitRatio":1.5,"collapseRatio":0.4,"maximumSurfaceDeviation":0.01,"minimumFaceNormalCosine":0.5,
            "creaseCosine":0.5,"maximumSkinWeightChange":0.2,"minimumFlipImprovement":0.0,"uvTolerance":1.0e-10,
            "uvSolverTolerance":1.0e-9,"maximumConformalStretch":10.0,"maximumAreaRatio":10.0,
            "maximumSeamLength":100.0,"maximumSeamEdges":4096,"atlasPadding":0.04,"requireTargetBand":false,
            "requireUniqueUV":true,"requirePositiveUV":true,"maximumExportCoordinateError":1.0e-6,
            "maximumExportNormalError":1.0e-6,"maximumExportUVError":1.0e-6,"maximumExportWeightError":1.0e-6,
            "exportEditRatio":0.01,"maximumEditTrials":32});
        let designed=construct(&recipe,&limits,&mut b,&cancel)?;
        // The constraint grant counts welded open boundaries of this
        // smooth, single-label/material patch, not all triangle incidences.
        // Count original uses independently from the authored face roster;
        // a fixed budget of 32 is no longer an adverse grant after refinement.
        let panel=&designed["asset"]["components"][0];
        let topology=panel["topologyVertices"].as_array().unwrap();
        let mut edge_uses=BTreeMap::new();
        for face in panel["triangles"].as_array().unwrap(){
            let ids:[u64;3]=std::array::from_fn(|i|
                topology[face[i].as_u64().unwrap() as usize].as_u64().unwrap());
            for (a,z) in [(ids[0],ids[1]),(ids[1],ids[2]),(ids[2],ids[0])]{
                *edge_uses.entry([a.min(z),a.max(z)]).or_insert(0usize)+=1;
            }
        }
        let measured_boundary=edge_uses.values().filter(|&&uses|uses==1).count();
        assert!(measured_boundary>1);
        let mut restricted=policy.clone();
        restricted["maximumConstraintEdges"]=json!(measured_boundary-1);
        let denied=crate::owned_surface::prepare_retained(&designed["asset"],&restricted,&mut b,&cancel).err()
            .ok_or("restricted rational edge budget accepted")?;
        assert!(denied.to_string().contains("edge constraints"));
        restricted["maximumConstraintEdges"]=json!(measured_boundary);
        let prepared=crate::owned_surface::prepare_retained(&designed["asset"],&restricted,&mut b,&cancel)?;
        let asset=&prepared["asset"];
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let mut req=prepared["requirements"].clone();req["verifyAuthoredRationalAssembly"]=recipe.clone();
        let proof=crate::owned_surface::verify_export(asset,&decoded,&req,&policy,&mut b,&cancel)?;
        let result=&proof["components"][0]["authoredRationalSurfaceReplay"];
        assert_eq!(result["state"],"independently-reopened-rational-control-surface");
        assert!(result["actualGridTriangles"].as_u64().unwrap()>2);
        let scope=json!({"schema":"asterion.surface-correction/1","mode":"material",
            "regions":[{"component":"panel","faceLabels":null}],"materialEdits":[{"component":"panel","roughness":0.4}]});
        let painted=crate::owned_surface_edit::apply(&json!({"source":asset,"scope":scope}),&mut b,&cancel)?;
        assert_eq!(painted["asset"]["components"][0]["profileTessellation"],asset["components"][0]["profileTessellation"]);
        let mut moved=asset.clone();
        let aliases=asset["components"][0]["topologyVertices"].as_array().unwrap();
        for (i,key) in aliases.iter().enumerate(){
            if key.as_u64()==Some(0){moved["components"][0]["vertices"][i][2]=json!(0.01);}
        }
        let exclusive=json!({"schema":"asterion.surface-correction/1","mode":"geometry",
            "regions":[{"component":"panel","faceLabels":null}]});
        let edited=crate::owned_surface_edit::apply(&json!({"source":asset,"scope":exclusive,"proposal":moved}),&mut b,&cancel)?;
        assert_eq!(edited["retiredAnalyticSurfaceCount"],1);
        assert!(edited["asset"]["components"][0]["profileTessellation"].is_null());
        assert_eq!(edited["asset"]["extras"]["asterionAxisAssembly"]["nativeInputs"],recipe);
        // Change only the purported retained continuous source. The encoded
        // accessors stay untouched. Check that rewriting conventional extras
        // to the same claim cannot defeat the independent mathematical check.
        let mut impostor=asset.clone();
        let mut false_decode=decoded.clone();
        req["verifyAuthoredRationalAssembly"]["components"][0]["controlNetMetres"][1][1][2]=json!(0.7);
        let false_recipe=req["verifyAuthoredRationalAssembly"].clone();
        impostor["extras"]["asterionAxisAssembly"]["nativeInputs"]=false_recipe.clone();
        false_decode["document"]["extras"]["asterionAxisAssembly"]["nativeInputs"]=false_recipe;
        let failure=crate::owned_surface::verify_export(&impostor,&false_decode,&req,&policy,&mut b,&cancel).unwrap_err();
        assert!(failure.to_string().contains("independent rational"));

        // Moving both the conventional geometry and its native receipt must
        // not trick the independent observer into authorizing a new placement.
        let mut shifted=asset.clone();
        let panel=&mut shifted["components"][0];
        panel["profileTessellation"]["localToAuthoredFrame"]["origin"][0]=json!(2.);
        for point in panel["vertices"].as_array_mut().unwrap(){
            point[0]=json!(point[0].as_f64().unwrap()+2.);
        }
        let shifted_bytes=crate::owned_codec::encode(&codec,&json!({"actual":shifted}),&mut b,&cancel)?;
        let shifted_decoded=crate::owned_codec::decode(&codec,&json!({"bytes":shifted_bytes["bytes"]}),&mut b,&cancel)?;
        let mut original_scope=prepared["requirements"].clone();original_scope["verifyAuthoredRationalAssembly"]=recipe.clone();
        let error=crate::owned_surface::verify_export(&shifted,&shifted_decoded,&original_scope,&policy,&mut b,&cancel).unwrap_err();
        assert!(error.to_string().contains("original signed metric frame"));

        // A non-circular authored tube is one true manifold with two end
        // boundaries. Its algebraic material seam remains a separate UV.
        let mut tube=recipe.clone();
        let lower=[[1.,0.,0.,1.],[1.,1.,0.,1.],[-1.,1.,0.,1.],[-1.,0.,0.,1.],
            [-1.,-1.,0.,1.],[1.,-1.,0.,1.],[1.,0.,0.,1.]];
        let upper=lower.map(|mut p|{p[2]=1.;p});
        tube["components"][0]["weldU"]=json!(true);
        tube["components"][0]["controlNetMetres"]=json!([lower,upper]);
        let surface=construct(&tube,&limits,&mut b,&cancel)?;
        let prepared=crate::owned_surface::prepare_retained(&surface["asset"],&policy,&mut b,&cancel)?;
        let asset=&prepared["asset"];
        let written=crate::owned_codec::encode(&codec,&json!({"actual":asset}),&mut b,&cancel)?;
        let decoded=crate::owned_codec::decode(&codec,&json!({"bytes":written["bytes"]}),&mut b,&cancel)?;
        let mut req=prepared["requirements"].clone();req["verifyAuthoredRationalAssembly"]=tube.clone();
        let proof=crate::owned_surface::verify_export(asset,&decoded,&req,&policy,&mut b,&cancel)?;
        assert_eq!(proof["components"][0]["authoredRationalSurfaceReplay"]["actualWeldedUSeam"],true);
        assert_eq!(prepared["requirements"]["components"][0]["boundaryLoops"],2);
        tube["components"][0]["controlNetMetres"][1][6][3]=json!(0.9);
        assert!(construct(&tube,&limits,&mut b,&cancel).err().unwrap().to_string().contains("identical weighted control curve"));
        Ok(())
    }
    #[test]
    fn actual_bearing_triangles_establish_clearance_and_preserve_distinct_editable_parts() {
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<28,1<<29);
        let limits=json!({"maximumFaces":8192,"maximumVertices":32768,"maximumComponents":5,
            "maximumMaterials":4,"maximumRingSegments":256});
        let mut recipe=json!({"schema":"asterion.native-axis-assembly/1","frame":"bench-metric","axisDirection":[0,0,1],
            "radialReference":[1,0,0],"axisOriginMetres":[0.05,0.07,0.03],"hinge":"rotation",
            "materials":[{"id":"steel","base_color":[0.3,0.3,0.34,1],"roughness":0.4,"metallic":0.9}],
            "components":[
                {"id":"plate","shape":"box","dimensionsMetres":[0.24,0.12,0.02],"centerMetres":[0.15,0,-0.01],"material":0,"attachedToHinge":false},
                {"id":"bore","shape":"sleeve","outerRadiusMetres":0.022,"innerRadiusMetres":0.014,"startMetres":0.,"endMetres":0.08,"segments":32,"material":0,"attachedToHinge":false},
                {"id":"pin","shape":"shaft","radiusMetres":0.010,"startMetres":0.001,"endMetres":0.079,"segments":32,"material":0,"attachedToHinge":true}],
            "radialInterfaces":[{"outerComponent":"bore","innerComponent":"pin","minimumRadialClearanceMetres":0.003}]});
        let policy=json!({"maximumVertices":32768,"maximumFaces":8192,"maximumComponents":5,"maximumOperations":16,
            "maximumSweeps":8,"maximumCharts":1024,"maximumChartFaces":1024,"maximumPairChecks":100000,
            "maximumConstraintEdges":32,"maximumVertexSources":4,"maximumFaceSources":4,"maximumSkinInfluences":4,
            "maximumSolverIterations":20,"maximumOutputVertices":32768,"maximumLabelBytes":64,"minimumDoubleArea":1.0e-12,
            "splitRatio":1.5,"collapseRatio":0.4,"maximumSurfaceDeviation":0.01,"minimumFaceNormalCosine":0.5,
            "creaseCosine":0.5,"maximumSkinWeightChange":0.2,"minimumFlipImprovement":0.0,"uvTolerance":1.0e-10,
            "uvSolverTolerance":1.0e-9,"maximumConformalStretch":10.0,"maximumAreaRatio":10.0,
            "maximumSeamLength":100.0,"maximumSeamEdges":4096,"atlasPadding":0.04,"requireTargetBand":false,
            "requireUniqueUV":true,"requirePositiveUV":true});
        let positive=construct(&recipe,&limits,&mut b,&c).unwrap();
        assert_eq!(positive["asset"]["components"][2]["weights"][0],json!([1.,0.,0.,0.]));
        assert_eq!(positive["asset"]["inverse_bind_matrices"][0][0][3],json!(-0.05));
        let req=json!({"radialInterfaces":positive["radialInterfaces"]});
        let observation=crate::owned_surface::verify_radial_interfaces(&positive["asset"],&req,&policy,&mut b,&c).unwrap();
        let lower=observation["interfaces"][0]["radialClearanceLowerMetres"].as_f64().unwrap();
        assert!((0.0039..=0.004001).contains(&lower));
        recipe["components"][1]["innerRadiusMetres"]=json!(0.012);
        let adverse=construct(&recipe,&limits,&mut b,&c).unwrap();
        assert_eq!(adverse["asset"]["components"][2],positive["asset"]["components"][2]);
        let error=crate::owned_surface::verify_radial_interfaces(&adverse["asset"],&req,&policy,&mut b,&c).unwrap_err();
        assert!(error.to_string().contains("radial clearance"));
    }
}
