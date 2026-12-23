//! Future source fixtures only. No product or fixture execution is authorized
//! during the current Checkpoint 19 source implementation phase.
#![recursion_limit="512"]
use asterion_store::{owned_codec,owned_inference::Budget,owned_surface,native_geometry};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn policy()->Value{json!({"maximumVertices":512,"maximumFaces":1024,"maximumComponents":8,"maximumOperations":128,"maximumSweeps":256,
    "maximumCharts":256,"maximumChartFaces":128,"maximumPairChecks":100000,"maximumConstraintEdges":2048,"maximumVertexSources":16,
    "maximumFaceSources":32,"maximumSkinInfluences":16,"maximumSolverIterations":512,"maximumOutputVertices":4096,"maximumLabelBytes":128,
    "maximumEditTrials":16,"minimumDoubleArea":1e-14,"splitRatio":1.5,"collapseRatio":0.4,"maximumSurfaceDeviation":0.,
    "minimumFaceNormalCosine":0.1,"creaseCosine":0.95,"maximumSkinWeightChange":0.1,"minimumFlipImprovement":0.0001,
    "uvTolerance":1e-12,"uvSolverTolerance":1e-10,"maximumConformalStretch":8.,"maximumAreaRatio":8.,"maximumSeamLength":1000.,
    "maximumSeamEdges":4096,"atlasPadding":0.02,"requireTargetBand":false,"requireUniqueUV":true,"requirePositiveUV":true,
    "maximumExportCoordinateError":1e-6,"maximumExportNormalError":1e-6,"maximumExportUVError":1e-6,"maximumExportWeightError":1e-6,"exportEditRatio":0.001})}
fn asset(vertices:Value,triangles:Value)->Value{
    let n=vertices.as_array().unwrap().len();json!({"lengthUnit":"m","frame":"world","matrixConvention":"row-major",
        "componentCoordinates":"bind-world","skinConvention":"world-joint-times-inverse-bind",
        "components":[{"id":"actual-surface","vertices":vertices,"triangles":triangles,"normals":vec![[0.,0.,1.];n],
            "uv":vec![[0.,0.];n],"material":0,"weights":[],"joint_indices":[]}],
        "materials":[{"id":"actual-material","base_color":[0.3,0.4,0.5,1.],"metallic":0.,"roughness":0.6,"native_controls":vec![0.;6]}],
        "joints":[],"inverse_bind_matrices":[]})
}
fn sheet()->Value{asset(json!([[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]]),json!([[0,1,2],[0,2,3]]))}
fn wanted(asset:&Value,boundaries:usize,target:f64)->Value{json!({"components":[{"component":"actual-surface",
    "faceLabels":vec!["sheet";asset["components"][0]["triangles"].as_array().unwrap().len()],"protectedVertices":[0],"featureEdges":[],
    "targetEdgeLength":target,"connectedComponents":1,"boundaryLoops":boundaries,"genusSum":0,"uvMode":"recover"}]})}
fn budget()->Budget{Budget::new(1<<30,10_000_000_000)}

#[test]
fn actual_missing_uvs_are_constructed_without_changing_open_surface_authority()->asterion_store::Result<()>{
    let source=sheet();let original=source.clone();let result=owned_surface::prepare(&source,&wanted(&source,1,1.),&policy(),&mut budget(),&AtomicBool::new(false))?;
    assert_eq!(source,original);assert_eq!(result["state"],"prepared");assert_eq!(result["independentAcceptance"],"pending");
    assert_eq!(result["components"][0]["after"]["genusSum"],0);assert_eq!(result["components"][0]["after"]["boundaryLoops"].as_array().unwrap().len(),1);
    let part=&result["asset"]["components"][0];assert_ne!(part["uv"],source["components"][0]["uv"]);
    assert_eq!(part["triangles"].as_array().unwrap().len(),2);
    assert_eq!(result["components"][0]["atlas"]["complete"],true);
    assert_eq!(result["components"][0]["selfIntersection"]["complete"],true);Ok(())
}

#[test]
fn actual_retessellation_preserves_feature_chains_and_literal_protected_vertices()->asterion_store::Result<()>{
    let source=sheet();let mut requirements=wanted(&source,1,0.4);requirements["components"][0]["featureEdges"]=json!([{"vertices":[0,1],"kind":"joint-loop"}]);
    let result=owned_surface::prepare(&source,&requirements,&policy(),&mut budget(),&AtomicBool::new(false))?;
    let operations=result["components"][0]["operations"].as_array().unwrap();assert!(operations.iter().any(|op|op["operation"]=="split"));
    assert_eq!(result["components"][0]["surfaceDeviationBound"],0.);
    let part=&result["asset"]["components"][0];for(index,id)in part["topologyVertices"].as_array().unwrap().iter().enumerate(){if *id==0{assert_eq!(part["vertices"][index],source["components"][0]["vertices"][0]);}}
    let preserved=part["surfaceFeatures"].as_array().unwrap().iter().filter(|row|row["kinds"].as_array().unwrap().contains(&json!("joint-loop"))).count();assert!(preserved>=2);
    assert!(part["vertices"].as_array().unwrap().len()>4);Ok(())
}

#[test]
fn closed_surface_is_cut_into_real_charts_and_original_genus_remains_explicit()->asterion_store::Result<()>{
    let source=asset(json!([[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]),json!([[0,2,1],[0,1,3],[0,3,2],[1,2,3]]));
    let requirements=wanted(&source,0,2.);let result=owned_surface::prepare(&source,&requirements,&policy(),&mut budget(),&AtomicBool::new(false))?;
    let part=&result["asset"]["components"][0];assert_eq!(result["components"][0]["after"]["boundaryLoops"],json!([]));
    assert!(part["uvCharts"].as_array().unwrap().len()>=4);assert!(part["vertices"].as_array().unwrap().len()>4);
    let mut impossible=policy();impossible["maximumSeamEdges"]=json!(0);
    let error=owned_surface::prepare(&source,&requirements,&impossible,&mut budget(),&AtomicBool::new(false)).unwrap_err();assert!(error.to_string().contains("E_INCOMPLETE"));Ok(())
}

#[test]
fn exact_surface_predicates_distinguish_legal_incidence_from_real_overlap()->asterion_store::Result<()>{
    let c=AtomicBool::new(false);let mut b=budget();
    let positions=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,-1.,0.]];let ids=[[0,1,2],[1,0,3]];
    let tree=native_geometry::Bvh::build(2,1,|i|Ok(ids[i].map(|v|positions[v])),&mut b,&c)?;
    assert!(tree.surface_intersections(&ids,100,1,&mut b,&c)?.1.is_empty());
    let folded=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.2,0.4,0.]];
    let tree=native_geometry::Bvh::build(2,1,|i|Ok(ids[i].map(|v|folded[v])),&mut b,&c)?;
    assert!(!tree.surface_intersections(&ids,100,1,&mut b,&c)?.1.is_empty());
    let transverse=[[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],[[0.2,0.2,-1.],[0.2,0.2,1.],[0.8,0.2,0.]]];
    let tree=native_geometry::Bvh::build(2,1,|i|Ok(transverse[i]),&mut b,&c)?;
    assert!(!tree.surface_intersections(&[[0,1,2],[3,4,5]],100,1,&mut b,&c)?.1.is_empty());Ok(())
}

#[test]
fn actual_interior_collapse_and_coplanar_flip_are_exercised_as_geometry_operations()->asterion_store::Result<()>{
    let mut positions=Vec::new();for y in 0..5{for x in 0..5{positions.push([x as f64,y as f64,0.]);}}
    let mut faces=Vec::new();for y in 0..4{for x in 0..4{let a=y*5+x;faces.push([a,a+1,a+6]);faces.push([a,a+6,a+5]);}}
    let source=asset(json!(positions),json!(faces));let mut p=policy();p["maximumSurfaceDeviation"]=json!(5.);
    let result=owned_surface::prepare(&source,&wanted(&source,1,3.),&p,&mut budget(),&AtomicBool::new(false))?;
    assert!(result["components"][0]["operations"].as_array().unwrap().iter().any(|row|row["operation"]=="collapse"));
    assert!(result["components"][0]["surfaceDeviationBound"].as_f64().unwrap()<=5.);
    let source=asset(json!([[0.,0.,0.],[3.,0.,0.],[3.,1.,0.],[0.,0.2,0.]]),json!([[0,1,2],[0,2,3]]));
    let result=owned_surface::prepare(&source,&wanted(&source,1,10.),&policy(),&mut budget(),&AtomicBool::new(false))?;
    let operations=result["components"][0]["operations"].as_array().unwrap();let flip=operations.iter().find(|row|row["operation"]=="flip").unwrap();
    assert_eq!(flip["exactlyCoplanar"],true);assert!(flip["newMinimumQuality"].as_f64().unwrap()>flip["oldMinimumQuality"].as_f64().unwrap());Ok(())
}

#[test]
fn actual_encoded_glb_is_reopened_then_locally_edited_before_structure_acceptance()->asterion_store::Result<()>{
    let source=sheet();let requirements=wanted(&source,1,1.);let p=policy();let cancel=AtomicBool::new(false);
    let prepared=owned_surface::prepare(&source,&requirements,&p,&mut budget(),&cancel)?;
    let encoded=owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"media"}),&json!({"media":prepared["asset"]}),&mut budget(),&cancel)?;
    let decoded=owned_codec::decode(&json!({"schema":"asterion.codec/1","format":"glb"}),&json!({"bytes":encoded["bytes"]}),&mut budget(),&cancel)?;
    let report=owned_surface::verify_export(&prepared["asset"],&decoded,&requirements,&p,&mut budget(),&cancel)?;
    assert_eq!(report["state"],"verified-structure");assert_eq!(report["sourceSha256"],encoded["sha256"]);
    let edit=&report["components"][0]["localEdit"];assert_ne!(edit["before"],edit["after"]);assert_eq!(edit["selfIntersection"]["complete"],true);
    let mut changed=prepared["asset"].clone();changed["components"][0]["vertices"][0][2]=json!(0.1);
    let encoded=owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"media"}),&json!({"media":changed}),&mut budget(),&cancel)?;
    let decoded=owned_codec::decode(&json!({"schema":"asterion.codec/1","format":"glb"}),&json!({"bytes":encoded["bytes"]}),&mut budget(),&cancel)?;
    assert!(owned_surface::verify_export(&prepared["asset"],&decoded,&requirements,&p,&mut budget(),&cancel).is_err());Ok(())
}

#[test]
fn false_topology_unbound_skin_missing_charts_and_exhausted_resources_do_not_pass(){
    let source=sheet();let mut requirement=wanted(&source,0,1.);
    assert!(owned_surface::prepare(&source,&requirement,&policy(),&mut budget(),&AtomicBool::new(false)).is_err());
    requirement=wanted(&source,1,1.);requirement["components"][0]["uvMode"]=json!("preserve");
    assert!(owned_surface::prepare(&source,&requirement,&policy(),&mut budget(),&AtomicBool::new(false)).is_err());
    assert!(owned_surface::prepare(&source,&wanted(&source,1,1.),&policy(),&mut budget(),&AtomicBool::new(true)).is_err());
    assert!(owned_surface::prepare(&source,&wanted(&source,1,1.),&policy(),&mut Budget::new(1024,100),&AtomicBool::new(false)).is_err());
    let mut bad=source.clone();bad["components"][0]["weights"]=json!([[1.],[1.],[1.],[1.]]);bad["components"][0]["joint_indices"]=json!([[0],[0],[0],[0]]);
    assert!(owned_surface::prepare(&bad,&wanted(&bad,1,1.),&policy(),&mut budget(),&AtomicBool::new(false)).is_err());
}
