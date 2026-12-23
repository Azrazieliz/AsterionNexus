//! Future numerical/source regression fixtures. They are source only in this
//! phase: no tests, generated assets or demonstration files have been run.
use super::*;
pub(super) fn policy()->Value{json!({"maximumSources":16,"maximumDepthPixels":65536,"maximumSamples":4096,"maximumComponents":4,
    "maximumCells":8192,"maximumNodes":65536,"maximumTetrahedra":200000,"maximumNonzeros":4000000,"maximumStencil":256,
    "maximumVertices":65536,"maximumFaces":131072,"maximumPairChecks":10000000,"maximumSupportLeaves":512,"maximumFreeCells":8192,
    "maximumDepth":5,"minimumDepth":2,"maximumBalancePasses":16,"maximumIterations":1024,"maximumLevels":6,"smoothingSweeps":3,"coarseSweeps":48,
    "maximumLabelBytes":256,"holdoutStride":3,"minimumFittingSamples":16,"minimumHeldoutSamples":0,"isovalue":0.5,"screeningWeight":200.,
    "normalSupportScale":2.,"resolutionSigmaScale":2.,"normalFieldScale":1.,"relativeResidualTolerance":1e-9,"absoluteResidualTolerance":1e-10,
    "maximumFitPotentialRms":0.1,"maximumHeldoutPotentialRms":1.,"minimumConfidence":0.5,"minimumFacingCosine":0.05,"maximumRelativeDepthJump":0.5,
    "minimumPositiveDepth":1e-8,"minimumDoubleArea":1e-14,"cameraRankTolerance":1e-12,"barycentricTolerance":1e-10,"freeSpaceSigmaMargin":3.,
    "maximumNormalizedSigma":0.1,"minimumIsovalueSeparation":1e-12,"minimumComponentVolume":1e-8})}
fn budget()->Budget{Budget::new(8<<30,10_000_000_000)}
fn samples()->Vec<Sample>{(0..192).map(|i|{let z=1.-2.*(i as f64+0.5)/192.;let phi=i as f64*std::f64::consts::PI*(3.-5f64.sqrt());let r=(1.-z*z).sqrt();let normal=[r*phi.cos(),r*phi.sin(),z];
    Sample{depth_camera:None,point:add([0.5;3],scale(normal,0.27)),normal,area:4.*std::f64::consts::PI*0.27f64.powi(2)/192.,sigma:0.001,weight:1.,source:i%6,pixel:i,heldout:i%12==11}}).collect()}

#[test]
fn actual_adaptive_partition_has_shared_faces_and_preserves_the_full_cube()->Result<()>{
    let mut p=Policy::read(&policy())?;p.minimum_depth=1;let mut rows=samples();for row in &mut rows{row.sigma=if row.point[0]>0.5{0.005}else{0.2};}
    let cancel=AtomicBool::new(false);let mut b=budget();let tree=tree::Tree::build(&rows,0.04,&p,&mut b,&cancel)?;let grid=tree::Grid::build(&tree,&p,&mut b,&cancel)?;
    assert!(tree.leaves.iter().map(|i|tree.cells[*i].depth).collect::<BTreeSet<_>>().len()>1);
    let mut faces=BTreeMap::<[usize;3],usize>::new();let mut volume=0.;for tet in &grid.tetrahedra{volume+=tet.volume;for opposite in 0..4{let mut face=[0;3];let mut at=0;for i in 0..4{if i!=opposite{face[at]=tet.nodes[i];at+=1;}}face.sort_unstable();*faces.entry(face).or_default()+=1;}}
    assert!((volume-1.).abs()<1e-10);for(face,count)in faces{assert!(count==1||count==2);if count==1{assert!((0..3).any(|axis|face.iter().all(|i|grid.keys[*i][axis]==0)||face.iter().all(|i|grid.keys[*i][axis]==grid.extent)));}}
    for sample in &rows{let(element,phi)=grid.locate(&tree,sample.point,p.barycentric,&mut b,&cancel)?;let reconstructed=(0..4).fold([0.;3],|v,i|add(v,scale(grid.points[grid.tetrahedra[element].nodes[i]],phi[i])));
        assert!(norm(sub(reconstructed,sample.point))<1e-10);}
    Ok(())
}

#[test]
fn actual_weighted_screened_solve_and_heldout_noninterference_are_checked()->Result<()>{
    let p=Policy::read(&policy())?;let rows=samples();let cancel=AtomicBool::new(false);let mut b=budget();let tree=tree::Tree::build(&rows,0.125,&p,&mut b,&cancel)?;
    let grid=tree::Grid::build(&tree,&p,&mut b,&cancel)?;let actual=solve::solve(&tree,&grid,&rows,0.125,&p,&mut b,&cancel)?;
    assert!(actual.report["relativeResidual"].as_f64().unwrap()<=p.residual);assert!(actual.report["gradientEnergy"].as_f64().unwrap().is_finite());
    assert!(actual.report["screeningEnergy"].as_f64().unwrap().is_finite());assert_eq!(actual.report["heldoutUsedForFitOrSpatialRefinement"],false);
    assert!(actual.values.iter().any(|v|*v>p.iso));for(i,fixed)in grid.fixed.iter().enumerate(){if *fixed{assert_eq!(actual.values[i],0.);}}
    let mut changed=rows.clone();for row in changed.iter_mut().filter(|r|r.heldout){row.point=add([0.5;3],scale(sub(row.point,[0.5;3]),0.9));row.sigma*=7.;row.normal=scale(row.normal,-1.);row.weight*=0.8;}
    let other_tree=tree::Tree::build(&changed,0.125,&p,&mut b,&cancel)?;assert_eq!(tree.leaves,other_tree.leaves);
    let other=solve::solve(&other_tree,&grid,&changed,0.125,&p,&mut b,&cancel)?;assert_eq!(actual.values,other.values);
    assert_ne!(actual.report["heldout"],other.report["heldout"]);Ok(())
}

#[test]
fn real_linear_isosurface_is_closed_editable_and_near_its_independent_radial_truth()->Result<()>{
    let p=Policy::read(&policy())?;let samples=samples();let cancel=AtomicBool::new(false);let mut b=budget();let tree=tree::Tree::build(&samples,0.125,&p,&mut b,&cancel)?;
    let grid=tree::Grid::build(&tree,&p,&mut b,&cancel)?;let values=grid.points.iter().map(|v|0.5+(0.271-norm(sub(*v,[0.5;3])))*2.).collect();
    let solution=solve::Solution{values,report:json!({"scope":"analytic independent extraction fixture; not a fitted evidence receipt"})};
    let evidence=Evidence{samples,rays:vec![],reports:vec![]};let domain=Domain{origin:[-1.;3],size:2.};
    let original=json!({"id":"test-solid","material":0});let output=extract::surface(&tree,&grid,&solution,&evidence,domain,&original,"solid",&p,&mut b,&cancel)?;
    let vertices=array(&output["component"]["vertices"])?;let faces=array(&output["component"]["triangles"])?;assert!(!vertices.is_empty()&&!faces.is_empty());
    for vertex in vertices{let radius=norm(vector::<3>(vertex)?);assert!((radius-0.542).abs()<0.15);}
    assert_eq!(output["report"]["closedOrientedEdgeIncidence"],true);assert_eq!(output["report"]["independentAcceptance"],"pending");
    // A purported free-space segment passing through this actual solid must
    // fail even though no observed ray was used to construct the field.
    let ray=Ray{origin:[0.1,0.5,0.5],end:[0.9,0.5,0.5],source:0,pixel:0,heldout:true};
    let contradictory=Evidence{samples:vec![],rays:vec![ray],reports:vec![]};
    assert!(extract::surface(&tree,&grid,&solution,&contradictory,domain,&original,"solid",&p,&mut b,&cancel).is_err());Ok(())
}

#[test]
fn original_depth_pixels_are_backprojected_and_their_real_normal_uncertainty_retained()->Result<()>{
    let p=Policy::read(&policy())?;let mut depths=vec![0.8;49];depths[0]=0.7;let source=json!({"handle":{"object":"original-depth"},"sha256":"a".repeat(64),"value":{
        "schema":"asterion.depth-observations/1","depthConvention":"projective-denominator","imageOrigin":"top-left-pixel-centers","lengthUnit":"m","frame":"world",
        "sourceGroup":"independent-physical-acquisition","measurementState":"source-asserted-measured","width":7,"height":7,
        "projection":[[4.,0.,3.,0.],[0.,4.,3.,0.],[0.,0.,1.,0.]],"calibration":{"scope":"mathematical source fixture"},
        "depth":depths,"sigma":vec![0.001;49],"valid":vec![true;49],"confidence":vec![1.;49],"freeDepth":vec![Value::Null;49]}});
    let rows=evidence(&json!([0]),&json!([source]),Domain{origin:[-1.;3],size:2.},&p,None,&mut budget(),&AtomicBool::new(false))?;
    let measured=rows.samples.iter().find(|s|s.pixel==25).unwrap();assert!(norm(sub(measured.point,[0.6,0.5,0.9]))<1e-12);assert!(measured.normal[2]< -0.99);
    assert_eq!(rows.reports[0]["state"],"source-asserted-measured");assert!(rows.reports[0]["sourceAuthority"].as_str().unwrap().contains("not a canonical fact"));
    assert!(rows.samples.iter().all(|s|s.pixel!=48));
    let with_edge=evidence(&json!([0]),&json!([source]),Domain{origin:[-1.;3],size:2.},&p,Some(4.),
        &mut budget(),&AtomicBool::new(false))?;
    assert!(with_edge.samples.iter().any(|s|s.pixel==48&&s.normal[2]< -0.99));
    assert!(with_edge.reports[0]["oneSidedMeasuredNormals"].as_u64().unwrap()>0);
    Ok(())
}

#[test]
fn cancellation_and_real_field_resolution_limits_are_not_successful_outputs(){
    let p=Policy::read(&policy()).unwrap();let source=samples();assert!(tree::Tree::build(&source,0.125,&p,&mut budget(),&AtomicBool::new(true)).is_err());
    let mut small=p;small.cells=1;assert!(tree::Tree::build(&source,0.125,&small,&mut budget(),&AtomicBool::new(false)).is_err());
}

#[test]
fn actual_depth_raster_features_exclude_heldout_values_before_owned_perception()->Result<()>{
    let source=json!({"sha256":"c".repeat(64),"value":{"schema":"asterion.depth-observations/1","depthConvention":"projective-denominator",
        "frame":"world","sourceGroup":"numeric-source-fixture","measurementState":"source-asserted-measured","width":6,"height":6,
        "projection":[[4.,0.,2.5,0.],[0.,4.,2.5,0.],[0.,0.,1.,0.]],"depth":vec![2.;36],"sigma":vec![0.02;36],
        "confidence":vec![0.75;36],"valid":vec![true;36],"freeDepth":vec![Value::Null;36]}});
    let mut second=source.clone();second["sha256"]=json!("d".repeat(64));
    let mut withheld=json!({"sha256":"e".repeat(64),"value":{"schema":"asterion.depth-observations/1",
        "sourceGroup":"separate-holdout-fixture","measurementState":"source-asserted-measured",
        "withheld":"numeric source not exposed to the proposal"}});
    let mut sources=json!([source,second,withheld]);let profile=json!({"extent":[3,3]});
    let a=conditioning(&sources,&profile,&policy(),&mut budget(),&AtomicBool::new(false))?;
    assert_eq!(a["views"][0]["pixels"]["shape"],json!([1,6,3,3]));assert_eq!(a["views"][2]["active"],false);
    assert_eq!(a["metadata"][2],json!({"index":2,"partition":"heldout"}));
    for value in array(&a["views"][0]["pixels"]["values"])?[..9].iter(){assert_eq!(*value,1.);}
    withheld["sha256"]=json!("f".repeat(64));withheld["value"]["depth"]=json!(vec![9000000.;256]);withheld["value"]["projection"]=json!("unavailable to the fit proposal");
    sources[2]=withheld;
    let z=conditioning(&sources,&profile,&policy(),&mut budget(),&AtomicBool::new(false))?;assert_eq!(a,z);
    sources[0]["value"]["depth"][0]=json!(1.);
    let changed=conditioning(&sources,&profile,&policy(),&mut budget(),&AtomicBool::new(false))?;assert_ne!(a["views"][0]["pixels"],changed["views"][0]["pixels"]);Ok(())
}

#[test]
fn registered_local_depth_compares_a_disjoint_original_landmark_and_excludes_all_calibration_pixels()->Result<()>{
    let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<29);
    let mut p=Policy::read(&policy())?;p.explicit_depth_partition=true;p.minimum_fit=1;
    let capture="d".repeat(64);let fit="a".repeat(64);let held="b".repeat(64);
    let world=|x:usize,y:usize|[2.-2.*y as f64,3.+2.*x as f64,4.];
    let landmark=|x:usize,y:usize,role:&str,name:&str,sha:&str|json!({
        "pixel":[x,y],"role":role,"evidence":name,"sourceWork":name,"captureLineage":[name],
        "sourceMediaSha256":sha,"witnessRevision":"pinned-native-calibration",
        "witnessObject":format!("calibration:{name}"),"landmark":format!("{x}:{y}"),
        "worldPointMetres":world(x,y)});
    let raster=json!({"schema":"asterion.depth-observations/1","depthConvention":"projective-denominator",
        "imageOrigin":"top-left-pixel-centers","lengthUnit":"m","width":7,"height":7,"frame":"depth-local",
        "sourceGroup":"original-raster","measurementState":"source-asserted-measured",
        "projection":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]],"depth":vec![2.;49],
        "sigma":vec![0.001;49],"confidence":vec![1.;49],"valid":vec![true;49],"freeDepth":vec![1.;49],
        "calibration":{"scope":"original-calibrated-local-depth-camera"},
        "independentPartition":{"schema":"asterion.depth-independent-partition/1","role":"fit","sourceWork":"actual-depth",
            "captureLineage":["original-raster"]}});
    let described=json!({"schema":"asterion.depth-rigid-original-frame-registration/1","depthOriginalSha256":capture,
        "localFrame":"depth-local","targetFrame":"world","maximumCalibrationLandmarks":8,
        "maximumLandmarkAxialSigmaMetres":0.01,"maximumHeldoutReprojectionPixels":1e-6,"maximumHeldoutDepthResidualMetres":1e-6,
        "alignmentPolicy":{"schema":"asterion.character-proper-rigid-differential-registration/1",
            "maximumRotationRadians":2.,"maximumTranslationMetres":10.,"maximumFitErrorMetres":1e-7,
            "maximumHeldoutErrorMetres":1e-7,"maximumJacobiRotations":96,"normalizedEigenTolerance":1e-12,
            "minimumNormalizedEigenGap":0.001,"minimumIndependentAlignmentChecks":1,"minimumIndependentAlignmentCaptures":1},
        "landmarks":[landmark(0,0,"fit","fit-world",&fit),landmark(1,0,"fit","fit-world",&fit),
            landmark(0,1,"fit","fit-world",&fit),landmark(5,5,"heldout","heldout-world",&held)]});
    let mut supplied=json!([{"sha256":capture,"value":raster,"resourcePin":{"revision":"pinned-original-depth","sha256":capture},
        "frameRegistration":described}]);
    let domain=Domain{origin:[-20.;3],size:64.};
    let result=evidence(&json!([0]),&supplied,domain,&p,None,&mut b,&c)?;
    assert_eq!(result.reports[0]["frame"],"world");
    assert_eq!(result.reports[0]["originalCamera"],supplied[0]["value"]["projection"]);
    let actual=&result.reports[0]["calibrationRegistration"];
    assert_eq!(actual["heldoutWorldLandmarksUsedForFitting"],false);
    assert!(actual["maximumHeldoutReprojectionErrorPixels"].as_f64().unwrap()<1e-7);
    assert!(result.samples.iter().all(|s|![0,1,7,40].contains(&s.pixel)));
    assert!(result.rays.iter().all(|s|![0,1,7,40].contains(&s.pixel)));
    let central=result.samples.iter().find(|s|s.pixel==16).unwrap();
    assert!(norm(sub(central.point,domain.local(world(2,2))))<1e-8);
    supplied[0]["frameRegistration"]["landmarks"][3]["sourceWork"]=json!("fit-world");
    assert!(evidence(&json!([0]),&supplied,domain,&p,None,&mut b,&c).is_err());
    supplied[0]["frameRegistration"]["landmarks"][3]["sourceWork"]=json!("heldout-world");
    supplied[0]["frameRegistration"]["landmarks"][3]["worldPointMetres"][0]=json!(1.);
    assert!(evidence(&json!([0]),&supplied,domain,&p,None,&mut b,&c).is_err());
    Ok(())
}

#[test]
fn noisy_signed_camera_landmarks_recover_original_frame_without_reusing_outlier_pixels()->Result<()>{
    let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
    let mut p=Policy::read(&policy())?;p.explicit_depth_partition=true;p.minimum_fit=1;
    let capture="d".repeat(64);let fit="a".repeat(64);let held="b".repeat(64);
    let world=|x:usize,y:usize|[2.-2.*y as f64,3.+2.*x as f64,4.];
    let landmark=|x:usize,y:usize,role:&str,name:&str,sha:&str,z_noise:f64|{
        let mut observed=world(x,y);observed[2]+=z_noise;
        json!({"pixel":[x,y],"role":role,"evidence":name,"sourceWork":name,"captureLineage":[name],
            "sourceMediaSha256":sha,"witnessRevision":"pinned-native-calibration",
            "witnessObject":format!("calibration:{name}"),"landmark":format!("{x}:{y}"),"worldPointMetres":observed})
    };
    let raster=json!({"schema":"asterion.depth-observations/1","depthConvention":"projective-denominator",
        "imageOrigin":"top-left-pixel-centers","lengthUnit":"m","width":9,"height":9,"frame":"depth-local",
        "sourceGroup":"original-noisy-raster","measurementState":"source-asserted-measured",
        "projection":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]],"depth":vec![2.;81],
        "sigma":vec![0.001;81],"confidence":vec![1.;81],"valid":vec![true;81],"freeDepth":vec![1.;81],
        "calibration":{"scope":"original-calibrated-local-depth-camera"},
        "independentPartition":{"schema":"asterion.depth-independent-partition/1","role":"fit","sourceWork":"actual-depth",
            "captureLineage":["original-noisy-raster"]}});
    let calibration=json!({"schema":"asterion.depth-rigid-original-frame-registration/1","depthOriginalSha256":capture,
        "localFrame":"depth-local","targetFrame":"world","maximumCalibrationLandmarks":9,
        "maximumLandmarkAxialSigmaMetres":0.01,"maximumHeldoutReprojectionPixels":0.02,"maximumHeldoutDepthResidualMetres":0.005,
        "alignmentPolicy":{"schema":"asterion.character-proper-rigid-differential-registration/1",
            "maximumRotationRadians":2.,"maximumTranslationMetres":10.,"maximumFitErrorMetres":0.012,
            "maximumHeldoutErrorMetres":0.01,"maximumJacobiRotations":96,"normalizedEigenTolerance":1e-12,
            "minimumNormalizedEigenGap":0.001,"minimumIndependentAlignmentChecks":3,"minimumIndependentAlignmentCaptures":1,
            "robustOriginalConsensus":{"schema":"asterion.measured-proper-rigid-registration-consensus/1","minimumInliers":5,
                "maximumRejectedFitAnchors":1,"minimumConsensusMargin":1,"maximumHypotheses":20,
                "maximumConsensusResidualMetres":0.008,"maximumEquivalentActionMetres":0.002}},
        "landmarks":[landmark(0,0,"fit","fit-world",&fit,0.0003),landmark(1,0,"fit","fit-world",&fit,-0.0002),
            landmark(0,1,"fit","fit-world",&fit,0.0001),landmark(1,1,"fit","fit-world",&fit,-0.0002),
            landmark(2,1,"fit","fit-world",&fit,0.),landmark(3,0,"fit","fit-world",&fit,0.5),
            landmark(6,5,"heldout","reserved-world",&held,0.),landmark(5,7,"heldout","reserved-world",&held,0.),
            landmark(7,6,"heldout","reserved-world",&held,0.)]});
    let mut originals=json!([{"sha256":capture,"value":raster,"resourcePin":{"revision":"fixed-depth","sha256":capture},
        "frameRegistration":calibration}]);
    let domain=Domain{origin:[-20.;3],size:64.};
    let actual=evidence(&json!([0]),&originals,domain,&p,None,&mut b,&c)?;
    let proof=&actual.reports[0]["calibrationRegistration"];
    assert_eq!(proof["originalDepthAndIntrinsicsUnchanged"],true);
    assert_eq!(proof["alignment"]["robustOriginalConsensus"]["definiteOutlierFitAnchorIndices"],json!([5]));
    assert_eq!(proof["actualCalibrationWorldLandmarks"][5]["calibrationUse"],"inconsistent-with-certified-fit-consensus");
    assert_eq!(proof["actualCalibrationWorldLandmarks"][8]["calibrationUse"],"separate-camera-validation");
    assert!(actual.samples.iter().all(|sample|sample.pixel!=3));
    assert!(actual.rays.iter().all(|ray|ray.pixel!=3));
    let ordinary=actual.samples.iter().find(|row|row.pixel==40).ok_or("expected actual registered ordinary depth pixel")?;
    assert!(norm(sub(domain.world(ordinary.point)?,world(4,4)))<0.005);
    originals[0]["frameRegistration"]["landmarks"][7]["worldPointMetres"][2]=json!(4.3);
    assert!(evidence(&json!([0]),&originals,domain,&p,None,&mut b,&c).is_err());
    Ok(())
}

#[test]
fn automatic_metric_depth_features_recover_camera_only_from_real_original_rasters()->Result<()>{
    automatic_metric_depth_fixture(false,false)
}
#[test]
fn original_character_depth_recovers_a_proper_metric_camera_without_any_enrolled_pose_seed()->Result<()>{
    automatic_metric_depth_fixture(true,false)
}
#[test]
fn ordinary_e03_depth_frames_use_the_same_prior_free_fit_and_subject_binding()->Result<()>{
    automatic_metric_depth_fixture(true,true)
}
fn automatic_metric_depth_fixture(prior_free:bool,scene_scope:bool)->Result<()>{
    let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<35);
    let mut p=Policy::read(&policy())?;p.explicit_depth_partition=true;p.minimum_fit=1;
    let size=25usize;let extent=size*size;
    let truth=if prior_free{[0.29,-0.21,0.12]}else{[0.08,-0.05,0.02]};
    let coarse=[0.084,-0.048,0.019];
    let (sn,cs)=if prior_free{(libm::sin(0.62),libm::cos(0.62))}else{(0.,1.)};
    let world_projection=|shift:Point|->[[f64;4];3]{
        let sideways=[18.*cs,18.*sn,0.];let up=[-18.*sn,18.*cs,0.];
        [[sideways[0],sideways[1],0.,-dot(sideways,shift)],[up[0],up[1],0.,-dot(up,shift)],[0.,0.,1.,-shift[2]]]
    };
    let depth=|x:usize,y:usize|{
        let x=(x as f64-12.)/12.;let y=(y as f64-12.)/12.;
        1.05+0.12*x*x+0.20*y*y+0.025*x*x*y+0.015*x*y*y+0.02*x*y
    };
    let scope=json!({"canonicalIdentity":"CH000123","canonicalForm":"base","registeredPose":"measured-rest",
        "component":"bare","frame":"world"});
    let capture=|root:&str,hash:&str,frame:&str,role:&str,shift:[f64;3],wobble:f64|{
        let h=hash.repeat(64);let object=format!("depth:{root}");
        json!({"handle":{"namespace":"depth","revision":"exact","object":object,"evidenceRoot":root},
            "resourcePin":{"namespace":"depth","revision":"exact","object":object,"sha256":h},"sha256":h,
            "value":{"schema":"asterion.depth-observations/1","depthConvention":"projective-denominator","imageOrigin":"top-left-pixel-centers",
                "lengthUnit":"m","characterScope":scope,"width":size,"height":size,"frame":frame,"sourceGroup":root,
                "measurementState":"source-asserted-measured","projection":if frame=="world"{world_projection(shift)}
                    else{[[18.,0.,0.,0.],[0.,18.,0.,0.],[0.,0.,1.,0.]]},
                "depth":(0..extent).map(|p|depth(p%size,p/size)+wobble*((p%7)as f64-3.)).collect::<Vec<_>>(),
                "sigma":vec![0.000001;extent],"confidence":vec![1.;extent],
                "valid":(0..extent).map(|p|!prior_free||frame!="world"||if role=="fit"{p%size<22}else{p%size>2}).collect::<Vec<_>>(),
                "freeDepth":vec![0.5;extent],
                "calibration":{"originalMeasuredCamera":true},"independentPartition":{"schema":"asterion.depth-independent-partition/1",
                    "role":role,"sourceWork":format!("work-{root}"),"captureLineage":[format!("capture-{root}")]}}})
    };
    let mut local=capture("local","a","depth-local","fit",[0.;3],0.);
    let fitting=capture("world-fit","b","world","fit",truth,0.00000002);
    let checking=capture("world-check","c","world","heldout",truth,-0.00000001);
    let pin=|v:&Value|json!({"namespace":"depth","revision":"exact","object":v["handle"]["object"],"sha256":v["sha256"],
        "encodedBytes":4096,"role":v["value"]["independentPartition"]["role"]});
    local["frameRegistration"]=json!({"schema":"asterion.depth-rigid-original-feature-registration/1",
        "depthOriginalSha256":local["sha256"],"localFrame":"depth-local","targetFrame":"world",
        "worldDepthOriginals":{"world-fit":pin(&fitting),"world-check":pin(&checking)},
        "automaticWorldOriginals":[fitting,checking],
        "seedMotion":{"rotation":[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],"translationMetres":coarse},
        "matchingPolicy":{"maximumDepthPixels":2048,"maximumFeaturesPerOriginal":64,"featureTilePixels":4,
            "maximumPairComparisons":8192,"maximumFitMatches":8,"maximumHeldoutMatches":6,
            "maximumSeedDistanceMetres":0.024,"maximumSignatureErrorPerMetre":0.2,"minimumCurvaturePerMetre":0.001,
            "minimumNormalCosine":0.99,"maximumMutualMatchRatio":0.8},
        "maximumLandmarkAxialSigmaMetres":0.001,"maximumHeldoutReprojectionPixels":0.003,
        "maximumHeldoutDepthResidualMetres":0.001,"maximumCalibrationLandmarks":14,
        "alignmentPolicy":{"schema":"asterion.character-proper-rigid-differential-registration/1",
            "maximumJacobiRotations":96,"normalizedEigenTolerance":1e-12,"minimumNormalizedEigenGap":1e-5,
            "maximumRotationRadians":0.3,"maximumTranslationMetres":0.2,"maximumFitErrorMetres":0.002,
            "maximumHeldoutErrorMetres":0.001,"minimumIndependentAlignmentChecks":3,"minimumIndependentAlignmentCaptures":1,
            "robustOriginalConsensus":{"schema":"asterion.measured-proper-rigid-registration-consensus/1","minimumInliers":6,
                "maximumRejectedFitAnchors":2,"minimumConsensusMargin":1,"maximumHypotheses":56,
                "maximumConsensusResidualMetres":0.001,"maximumEquivalentActionMetres":0.0002}}});
    let domain=Domain{origin:[-1.;3],size:5.};
    if prior_free{
        let registration=local["frameRegistration"].as_object_mut().ok_or("actual original registration fixture")?;
        registration.remove("seedMotion");
        registration.insert("invariantSearch".into(),json!({"maximumInvariantComparisons":16_777_216,
            "maximumPoseHypotheses":65_536,"minimumBasisLengthMetres":0.12,"maximumBasisLengthErrorMetres":0.0025,
            "maximumBasisNormalInvariantError":0.011,"minimumBasisNormalSine":0.5}));
        registration.get_mut("matchingPolicy").ok_or("native matching grant")?["maximumPairComparisons"]=json!(8_388_608);
        registration.get_mut("alignmentPolicy").ok_or("native rotation admission")?["maximumRotationRadians"]=json!(1.1);
        registration.get_mut("alignmentPolicy").ok_or("native translation admission")?["maximumTranslationMetres"]=json!(0.7);
    }
    if scene_scope{
        let scene=json!({"schema":"asterion.registered-scene-depth-frame-scope/1","registeredSubject":"selected-subject",
            "component":"bare","targetFrame":"world"});
        local["value"]["registrationScope"]=scene.clone();
        local["value"].as_object_mut().ok_or("actual original depth")?.remove("characterScope");
        let registration=&mut local["frameRegistration"];
        registration["registeredSubject"]=json!("selected-subject");
        registration["component"]=json!("bare");
        for row in registration["automaticWorldOriginals"].as_array_mut().ok_or("actual scene camera captures")?{
            row["value"]["registrationScope"]=scene.clone();
            row["value"].as_object_mut().ok_or("actual world origin")?.remove("characterScope");
        }
    }
    let actual=evidence(&json!([0]),&json!([local.clone()]),domain,&p,None,&mut b,&cancel)?;
    assert_eq!(actual.reports.len(),1); // The world checks never become reconstruction evidence.
    let proof=&actual.reports[0]["calibrationRegistration"];
    let derived=vector::<3>(&proof["alignment"]["translationMetres"])?;
    assert!(norm(sub(derived,truth))<0.0005);
    assert!(norm(sub(derived,coarse))>0.001);
    if prior_free{
        let verified_rotation=array(&proof["alignment"]["rotation"])?;
        assert!(norm(sub(vector::<3>(&verified_rotation[0])?,[cs,-sn,0.]))<0.0005);
        assert!(norm(sub(vector::<3>(&verified_rotation[1])?,[sn,cs,0.]))<0.0005);
        let search=&proof["automaticMatching"]["invariantSearch"];
        assert_eq!(search["signedCoarsePoseUsed"],false);
        assert_eq!(search["worldCheckUsedForSearchScoringOrRefit"],false);
        assert!(count(&search["winningOriginalFitPairs"])? >=6);
    }
    assert_eq!(proof["automaticMatching"]["cameraCheckWorldOriginalUsedInFitting"],false);
    assert_eq!(proof["automaticMatching"]["localFeatureStencilExcludedFromGeometryAndFreeSpace"],true);
    for marker in array(&proof["actualCalibrationWorldLandmarks"])?{
        assert_eq!(array(&marker["matchingObservation"]["worldPixel"])?.len(),2);
        for pix in array(&marker["localCalibrationStencilPixels"])?{
            let pixel=count(pix)?;
            assert!(!actual.samples.iter().any(|row|row.pixel==pixel));assert!(!actual.rays.iter().any(|row|row.pixel==pixel));
        }
    }
    let mut false_check=local.clone();
    let false_world=if prior_free{world_projection(add(truth,[0.012,0.,0.]))}
        else{[[18.,0.,0.,-18.*(truth[0]+0.01)],[0.,18.,0.,-18.*truth[1]],[0.,0.,1.,-truth[2]]]};
    false_check["frameRegistration"]["automaticWorldOriginals"][1]["value"]["projection"]=json!(false_world);
    assert!(evidence(&json!([0]),&json!([false_check]),domain,&p,None,&mut b,&cancel).is_err());
    let mut same_capture=local.clone();
    same_capture["frameRegistration"]["automaticWorldOriginals"][1]["value"]["sourceGroup"]=json!("world-fit");
    let err=evidence(&json!([0]),&json!([same_capture]),domain,&p,None,&mut b,&cancel)
        .err().ok_or("independent camera check cannot alias its construction capture group")?;
    assert!(err.to_string().contains("cannot fit and challenge its own camera"));
    if scene_scope{
        let mut wrong=local.clone();
        wrong["frameRegistration"]["automaticWorldOriginals"][1]["value"]["registrationScope"]["component"]=json!("different-part");
        let err=evidence(&json!([0]),&json!([wrong]),domain,&p,None,&mut b,&cancel)
            .err().ok_or("shape similarity does not authorize an unrelated scene capture")?;
        assert!(err.to_string().contains("measured subject scope"));
    }
    if prior_free{
        local["frameRegistration"]["invariantSearch"]["maximumInvariantComparisons"]=json!(6);
        let err=evidence(&json!([0]),&json!([local]),domain,&p,None,&mut b,&cancel)
            .err().ok_or("a partial unqualified pose search cannot succeed")?;
        assert!(err.to_string().contains("excludes possible original bases"));
    }
    Ok(())
}

#[test]
fn original_depth_partition_does_not_leak_heldout_bytes_into_learned_conditioning(){
    let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<28);
    let mut signed_policy=policy();signed_policy["requireExplicitDepthPartition"]=json!(true);
    let capture=|role:&str,identity:&str,hash:&str|json!({"sha256":hash.repeat(64),"value":{
        "schema":"asterion.depth-observations/1","sourceGroup":identity,"measurementState":"source-asserted-measured",
        "depthConvention":"projective-denominator","frame":"registered-metric","width":3,"height":3,
        "projection":[[1.,0.,1.,0.],[0.,1.,1.,0.],[0.,0.,1.,0.]],"depth":([1.;9]),"sigma":([0.001;9]),
        "confidence":([1.;9]),"valid":([true;9]),"freeDepth":null,
        "independentPartition":{"schema":"asterion.depth-independent-partition/1","role":role,"sourceWork":identity,
            "captureLineage":[identity]}}});
    let mut fit=capture("fit","actual-fit-work","a");
    fit["value"]["freeDepth"]=Value::Array(vec![Value::Null;9]);
    let mut withheld=capture("heldout","actual-heldout-work","b");
    // A held-out source deliberately has no numeric payload for the
    // model path. Explicit first-place held-out lineage cannot be fed by
    // the previous automatic position-based selection.
    withheld["value"]["depth"]=Value::Null;
    let mut sources=json!([withheld,fit]);
    let profile=json!({"extent":[2,2]});
    let actual=conditioning(&sources,&profile,&signed_policy,&mut b,&c).unwrap();
    assert_eq!(actual["metadata"][0]["partition"],"heldout");
    assert_eq!(actual["views"][0]["active"],false);
    assert_eq!(actual["views"][1]["active"],true);
    assert_eq!(actual["explicitOriginalDepthPartitions"],true);
    sources[1]["value"]["independentPartition"]["captureLineage"]=json!(["actual-heldout-work"]);
    assert!(conditioning(&sources,&profile,&signed_policy,&mut b,&c).unwrap_err().to_string().contains("crosses"));
    sources[1]["value"]["independentPartition"]=Value::Null;
    assert!(conditioning(&sources,&profile,&signed_policy,&mut b,&c).unwrap_err().to_string().contains("positional split"));
}

#[test]
fn actual_shallow_measured_work_does_not_reserve_the_entire_phone_profile()->Result<()>{
    let base=Policy::read(&policy())?;
    let request=json!([{"domain":{"size":1.,"origin":[0.,0.,0.]},"targetCellSize":0.5,"depthSources":[0]}]);
    let sources=json!([{"value":{"width":11,"height":11}}]);
    let c=AtomicBool::new(false);let mut b=budget();
    let effective=actual_closed_workspace(array(&request)?,array(&sources)?,&base,&mut b,&c)?;
    assert_eq!(effective.cells,73);
    assert_eq!(effective.nodes,9usize.pow(3));
    assert_eq!(effective.samples,121);
    assert!(effective.workspace(4096)?<base.workspace(4096)?);
    let mut retained=request.clone();retained[0]["hiddenCompletions"]=json!({"retained":true});
    assert_eq!(actual_closed_workspace(array(&retained)?,array(&sources)?,&base,&mut b,&c)?.vertices,base.vertices);
    Ok(())
}
