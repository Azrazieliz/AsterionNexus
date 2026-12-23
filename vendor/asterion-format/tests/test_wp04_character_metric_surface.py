"""Future source fixtures for K01's signed metric surface operation."""
from types import SimpleNamespace

import pytest

from asterion.knowledge_character_metric_surface import install_metric_surface
from asterion.owned.contracts import OwnedFault


class Enrollment:
    namespace = "character"
    item = SimpleNamespace(identity="CH000123")

    def __init__(self):
        self.programs = {}

    def program(self, name, program, contract, **fields):
        self.programs[name] = program

    def operation(self, name):
        assert name in self.programs
        return name


def setup_profile():
    counts = ("maximumSources maximumDepthPixels maximumSamples maximumComponents maximumCells maximumNodes "
              "maximumTetrahedra maximumNonzeros maximumStencil maximumVertices maximumFaces maximumPairChecks "
              "maximumSupportLeaves maximumFreeCells maximumDepth maximumBalancePasses maximumIterations maximumLevels "
              "smoothingSweeps coarseSweeps maximumLabelBytes holdoutStride minimumFittingSamples")
    reals = ("screeningWeight normalSupportScale resolutionSigmaScale normalFieldScale relativeResidualTolerance "
             "absoluteResidualTolerance maximumFitPotentialRms maximumHeldoutPotentialRms minimumConfidence "
             "minimumFacingCosine maximumRelativeDepthJump minimumPositiveDepth minimumDoubleArea cameraRankTolerance "
             "barycentricTolerance freeSpaceSigmaMargin maximumNormalizedSigma minimumIsovalueSeparation minimumComponentVolume")
    policy = {**dict.fromkeys(counts.split(), 8), **dict.fromkeys(reals.split(), .001),
              "isovalue": .5, "minimumDepth": 1, "maximumLabelBytes": 64, "minimumHeldoutSamples": 1,
              "requireExplicitDepthPartition": True, "maximumClosedHeldoutFirstHitSigma": 3.}
    def capture(role, digest):
        return dict(namespace="capture", revision="fixed", object="capture:"+role, role=role, sha256=digest*64, encodedBytes=2048)
    scope={"component":"bare","surfaceRole":"body","frame":"registered","registeredPose":"rest",
           "domain":{"origin":[0.,0.,0.],"size":2.},"targetCellSize": .01,"targetEdgeLength":.02,"connectedComponents":1,
           "originals":{"fit-root":capture("fit","a"),"check-root":capture("heldout","b")}}
    character={"identity":{"canonicalForm":"base"},"nativeMetricSurface":{"schema":"asterion.character-original-metric-surface/1",
        "poissonPolicy":policy,"scopes":{"body": scope},"maximumEncodedBytesPerOperation":4096}}
    return character, scope


def walk(node):
    yield node
    for child in node.values() if isinstance(node, dict) else node if isinstance(node, list) else []:
        yield from walk(child)


def test_character_solver_consumes_only_exact_enrolled_independent_originals():
    assembly = Enrollment()
    profile, scope = setup_profile()
    roots={"fit-root","check-root"}
    install_metric_surface(assembly, profile, roots)
    program=assembly.programs["character.surface.infer-metric-solid"]
    nodes=list(walk(program))
    assert len([x for x in nodes if isinstance(x,dict) and x.get("op")=="geometry.reconstruct-solid"])==1
    assert "/components/0/surface/independentOriginalFirstHitDepth/verifiedHits" in nodes
    assert "/characterScope" in nodes
    with pytest.raises(OwnedFault,match="authorized"):
        install_metric_surface(Enrollment(),profile,{"fit-root"})
    scope["originals"]["check-root"]["revision"]="self"
    with pytest.raises(OwnedFault,match="immutable"):
        install_metric_surface(Enrollment(),profile,roots)
    scope["originals"]["check-root"]["revision"]="fixed"
    scope["originals"]["check-root"]["encodedBytes"]=2049
    with pytest.raises(OwnedFault,match="resource admission"):
        install_metric_surface(Enrollment(),profile,roots)


def test_unknown_topology_is_discovered_and_candidate_reopens_without_a_fit():
    assembly = Enrollment()
    profile, scope = setup_profile()
    scope["connectedComponents"] = None
    scope["genusSum"] = None
    grant={"schema":"asterion.character-retained-metric-surface/1","evidenceRoot":"measured-result",
           "candidateDigest":"c"*64,
           "candidate":{"namespace":"character","revision":"approved","object":"character:solid"}}
    profile["nativeMetricSurface"]["retained"]={"body":grant}
    roots={"fit-root","check-root","measured-result"}
    install_metric_surface(assembly,profile,roots)
    program=assembly.programs["character.surface.read-metric-solid"]
    nodes=list(walk(program))
    assert any(isinstance(x,dict) and x.get("op")=="native.query" for x in nodes)
    assert any(isinstance(x,dict) and x.get("domain")=="K01-retained-measured-metric-surface/v1" for x in nodes)
    assert not any(isinstance(x,dict) and x.get("op") in {"native.invoke","geometry.reconstruct-solid"} for x in nodes)
    grant["candidate"]["revision"]="self"
    with pytest.raises(OwnedFault,match="immutable"):
        install_metric_surface(Enrollment(),profile,roots)


def test_direct_depth_choice_is_an_original_bound_typed_scope():
    from asterion.owned.geometry_poisson_native import direct_depth_presets
    profile, scope = setup_profile()
    policy=profile["nativeMetricSurface"]["poissonPolicy"]
    choice={"registered anatomy":{"scope":{"schema":"asterion.direct-original-depth-construction/1","frame":"registered"},
        "solidReconstruction":{"components":[{k:scope[k] for k in ("component","surfaceRole","domain","targetCellSize",
            "targetEdgeLength","connectedComponents")}]}}}
    row=choice["registered anatomy"]["solidReconstruction"]["components"][0]
    row["depthSources"]=[0,1]
    result=direct_depth_presets(choice,policy)
    assert result["registered anatomy"]["solidReconstruction"]["components"][0]["domain"]["size"]==2.
    row["depthSources"]=[0,0]
    with pytest.raises(OwnedFault,match="distinct enrolled original"):
        direct_depth_presets(choice,policy)


def test_e03_direct_depth_frame_registration_requires_signed_distinct_world_witnesses():
    from asterion.owned.geometry_poisson_native import direct_depth_presets
    profile, source = setup_profile()
    policy=profile["nativeMetricSurface"]["poissonPolicy"]
    sha="a"*64
    def capture(root,digest):
        return {"namespace":"world-survey","revision":"fixed-survey","object":"world-survey:"+root,
            "sourceMediaSha256":digest*64,"registeredStateSha256":"e"*64}
    registration={"schema":"asterion.depth-rigid-original-frame-registration/1",
        "depthOriginalSha256":sha,"localFrame":"depth-camera","targetFrame":"registered",
        "component":source["component"],"registeredSubject":"observed-support","maximumCalibrationLandmarks":8,
        "worldCaptures":{"fit":capture("fit","b"),"independent":capture("independent","c")},
        "landmarks":[{"pixel":[i%2,i//2],"role":"fit" if i<3 else "heldout",
            "evidence":"fit" if i<3 else "independent","landmark":str(i)} for i in range(4)]}
    owned={"calibrated capture":{"scope":{"schema":"asterion.direct-original-depth-construction/1",
        "frame":"registered","frameRegistrations":{sha:registration}},
        "solidReconstruction":{"components":[{**{k:source[k] for k in ("component","surfaceRole","domain","targetCellSize",
            "targetEdgeLength","connectedComponents")},"depthSources":[0,1]}]}}}
    sealed=direct_depth_presets(owned,policy,{"fit","independent"})
    assert sealed["calibrated capture"]["scope"]["frameRegistrations"][sha]["localFrame"]=="depth-camera"
    with pytest.raises(OwnedFault,match="authorized immutable object"):
        direct_depth_presets(owned,policy,{"fit"})
    registration["landmarks"][0]["worldPointMetres"]=[0.,0.,1.]
    with pytest.raises(OwnedFault,match="not caller-supplied"):
        direct_depth_presets(owned,policy,{"fit","independent"})


def test_e03_prior_free_original_calibration_is_scoped_and_reads_only_auxiliary_depth():
    from asterion.owned.geometry_poisson_native import direct_depth_presets,poisson_functions
    from asterion.owned.production_native import resource_functions
    from asterion.knowledge_providers import C,Call,List,Program,_validate_program
    profile,source=setup_profile()
    policy=profile["nativeMetricSurface"]["poissonPolicy"]
    policy["maximumDepthPixels"]=4096
    pin="a"*64
    def capture(root,role,digest):
        return {"namespace":"world","revision":"exact","object":"world:"+root,
            "role":role,"sha256":digest*64,"encodedBytes":2048}
    registration={"schema":"asterion.depth-rigid-original-feature-registration/1","depthOriginalSha256":pin,
        "localFrame":"sensor","targetFrame":"registered","component":source["component"],"registeredSubject":"source-object",
        "worldDepthOriginals":{"world-fit":capture("fit","fit","b"),"world-check":capture("check","heldout","c")},
        "maximumLandmarkAxialSigmaMetres":.001,"maximumHeldoutReprojectionPixels":.01,
        "maximumHeldoutDepthResidualMetres":.01,"maximumCalibrationLandmarks":12,
        "matchingPolicy":{"maximumDepthPixels":1024,"maximumFeaturesPerOriginal":24,"featureTilePixels":4,
            "maximumFitMatches":6,"maximumHeldoutMatches":4,"maximumPairComparisons":16000,
            "maximumSeedDistanceMetres":.03,"maximumSignatureErrorPerMetre":.2,"minimumCurvaturePerMetre":.01,
            "minimumNormalCosine":.95,"maximumMutualMatchRatio":.8},
        "alignmentPolicy":{"schema":"asterion.character-proper-rigid-differential-registration/1",
            "minimumIndependentAlignmentChecks":3,"maximumFitErrorMetres":.004,"robustOriginalConsensus":{
                "schema":"asterion.measured-proper-rigid-registration-consensus/1",
                "minimumInliers":4,"maximumHypotheses":20,"maximumRejectedFitAnchors":2,"minimumConsensusMargin":1,
                "maximumConsensusResidualMetres":.002,"maximumEquivalentActionMetres":.001}},
        "invariantSearch":{"maximumInvariantComparisons":20_000,"maximumPoseHypotheses":500,
            "minimumBasisLengthMetres":.08,"maximumBasisLengthErrorMetres":.004,
            "maximumBasisNormalInvariantError":.1,"minimumBasisNormalSine":.5}}
    choice={"independently calibrated capture":{
        "scope":{"schema":"asterion.direct-original-depth-construction/1",
            "frame":"registered","frameRegistrations":{pin:registration}},
        "solidReconstruction":{"components":[{**{k:source[k] for k in ("component","surfaceRole","domain","targetCellSize",
            "targetEdgeLength","connectedComponents")},"depthSources":[0,1]}]}}}
    out=direct_depth_presets(choice,policy,{"world-fit","world-check"})
    registry=out["independently calibrated capture"]["scope"]["frameRegistrations"]
    assert registry[pin]["registeredSubject"]=="source-object"
    assert out["independently calibrated capture"]["solidReconstruction"]["components"][0]["depthSources"]==[0,1]
    functions=poisson_functions("scene",{"solid_reconstruction":policy,"depth_context_count":1,"context_width":2},
        {"depth_decode":"scene:depth-decode","depth_fields":"scene:depth-conditioning"})
    program=Program(Call("solid.register-direct-depth-frames",List(C({"sha256":pin})),C(registry)),
        {**resource_functions(),**functions})
    _validate_program(program,set())
    values=list(walk(program))
    assert "solid.world-registration-original" in values
    assert "asterion.registered-scene-depth-frame-scope/1" in values
    assert "actual-enrolled-world-calibration-resource-before-byte-read" in values
    registration["worldDepthOriginals"]["world-check"]["sha256"]=pin
    with pytest.raises(OwnedFault,match="distinct authorized immutable world depth originals"):
        direct_depth_presets(choice,policy,{"world-fit","world-check"})


def test_retained_metric_appearance_invokes_the_registered_observer_not_a_new_hull():
    from asterion.knowledge_character_hull import hull_program
    program=hull_program({"maximumViews":4,"appearance":{},"originalDepth":{}},
        {"measured-color-source":{"namespace":"capture","revision":"pinned","object":"capture:calibrated-view"}},
        namespace="character",metric_appearance_operation="character:read-metric-solid")
    nodes=list(walk(program))
    assert any(isinstance(x,dict) and x.get("op")=="geometry.measure-character-metric-appearance" for x in nodes)
    assert not any(isinstance(x,dict) and x.get("op") in {"geometry.reconstruct-solid","geometry.infer-character-hull"} for x in nodes)
    assert "aggregate-original-depth-byte-admission-before-reads" in nodes


def test_k01_metric_appearance_preview_and_rig_operations_enter_the_portable_validator():
    from asterion.knowledge_character_hull import hull_program
    from asterion.knowledge_providers import C, Program, _validate_program
    program=hull_program({"maximumViews":4,"appearance":{},"originalDepth":{}}, {},
        namespace="character",metric_appearance_operation="character:exact-metric",
        metric_preview_ops=("character:preview-encode","character:preview-decode"))
    _validate_program(program,set())
    for op in ("geometry.bind-character-metric-rig","geometry.combine-character-metric-body"):
        _validate_program(Program({"op":op,"candidate":C(None),"rig":C(None),"appearance":C(None),
            "policy":C(None),"request":C(None)}),set())
    with pytest.raises(OwnedFault,match="unknown generic instruction"):
        _validate_program(Program({"op":"geometry.nonexistent-metric-action"}),set())


def test_creator_metric_originals_use_the_same_real_solver_without_a_target_package():
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface
    from asterion.owned.character_reconstruction_native import (
        METRIC_FIT, METRIC_OPERATION, metric_fit_program, metric_reconstruction_operation)
    assembly=Enrollment()
    profile,_=setup_profile()
    source=profile["nativeMetricSurface"]
    source["canonicalForm"]="base"
    scopes=install_creator_metric_surface(assembly,"creator/K01/source/",{"CH000123":source},{"fit-root","check-root"})
    entry=scopes["CH000123"]["body"]
    actual=assembly.programs[entry["operation"]]
    observer=list(walk(actual))
    assert {row["sha256"] for row in entry["roster"]}=={"a"*64,"b"*64}
    assert {row["handle"]["object"] for row in entry["roster"]}=={"capture:fit","capture:heldout"}
    assert "exact-Creator-K01-target-and-original-capture-roster" in observer
    assert "actual-independent-original-face-support-and-measured-native-topology" in observer
    assert "/components/0/surface/eachTriangleIndependentlyObserved" in observer
    assert "/components/0/surface/closedVertexLinkTopology" in observer
    assert "/components/0/surface/verifiedObservedCharacterTopology" in observer
    assert len([node for node in observer if isinstance(node,dict) and node.get("op")=="geometry.reconstruct-solid"])==1
    assert "/components/0/surface/independentOriginalFirstHitDepth/verifiedHits" in observer
    reconstruction=list(walk(metric_reconstruction_operation("creator",{"character_metric":scopes},{})))
    assert METRIC_FIT in reconstruction
    assert entry["operation"] in reconstruction
    assert "actual-authorized-metric-scope-and-source-roster" in reconstruction
    assert "/nativeInputs/characterMetricScope" in reconstruction
    portable=list(walk(metric_fit_program()))
    assert METRIC_OPERATION=="character.surface.read-reconstruction"
    assert METRIC_FIT in portable and "K01-retained-measured-metric-surface/v1" in portable
    assert not any(isinstance(node,dict) and node.get("op") in ("native.invoke","native.query","geometry.reconstruct-solid") for node in portable)
    with pytest.raises(OwnedFault,match="authorized"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},{"fit-root"})


def measured_rig_profile():
    profile,scope=setup_profile()
    source=profile["nativeMetricSurface"]
    source["canonicalForm"]="base"
    scope.update(registeredPose="c"*64,registeredConfigurationSha256="d"*64)
    def pin(name,sha):
        return {"evidenceRoot":name,"sourceMediaSha256":sha*64,"witness":{
            "namespace":"capture","revision":"fixed","object":"capture:"+name}}
    poses=[{**pin("rig-pose-"+str(i),sha),"registeredPoseSha256":("ef1"[i])*64,
        "partition":"heldout" if i==2 else "fit"} for i,sha in enumerate("234")]
    limits=("maximumVertices maximumFaces maximumJoints maximumInfluences maximumComponents maximumPoses "
        "maximumIterations maximumPairChecks maximumPolarIterations")
    positive=("minimumEdgeLength minimumDoubleArea minimumScale maximumScale weightTolerance quaternionTolerance "
        "matrixTolerance inverseTolerance polarTolerance solverTolerance minimumEdgeRatio maximumEdgeRatio "
        "minimumAreaRatio maximumAreaRatio")
    skin={**dict.fromkeys(limits.split(),8),**dict.fromkeys(positive.split(),.01),"maximumScale":3.,
        "maximumEdgeRatio":2.,"maximumAreaRatio":2.,"maximumDualLinearDifference":.01}
    scope["rig"]={"schema":"asterion.character-measured-body-rig-policy/1","rig":pin("rig-source","5"),
        "poses":poses,"bindingGeometryDigest":"6"*64,"rigCatalogDigest":"7"*64,"skinPolicy":skin,
        "maximumBoundVertices":8,"maximumMeasuredSamples":30,"maximumPoseIntersectionPairs":30,
        "minimumJointExcitationMetres":.01,"maximumMeasurementErrorMetres":.00001,"maximumFitErrorMetres":.001,
        "maximumHeldoutErrorMetres":.001,"maximumWeightInferenceInterval":.01}
    authorized={"fit-root","check-root","rig-source",*(pose["evidenceRoot"] for pose in poses)}
    return profile, scope, authorized


def test_creator_measured_rig_selects_frozen_fit_and_heldout_pose_originals():
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface
    from asterion.owned.character_reconstruction_native import metric_fit_program
    profile,scope,authorized=measured_rig_profile()
    source=profile["nativeMetricSurface"]
    assembly=Enrollment()
    result=install_creator_metric_surface(assembly,"creator/K01/source/",{"CH000123":source},authorized)
    scope_port=result["CH000123"]["body"]
    nodes=list(walk(assembly.programs[scope_port["operation"]]))
    assert "actual-reconstructed-K01-geometry-before-independent-rig-inputs" in nodes
    assert "exact-same-form-body-rest-rig-and-measured-pose-scope" in nodes
    assert any(isinstance(n,dict) and n.get("op")=="geometry.bind-character-metric-rig" for n in nodes)
    assert len(scope_port["roster"])==6
    reopened=list(walk(metric_fit_program()))
    assert "/heldoutUsedForFitting" in reopened
    assert "K01-measured-body-rig-catalog/v1" in reopened
    scope["observedPatch"]={"schema":"asterion.character-observed-original-metric-patch/1",
        "fittingOriginalRoot":"fit-root","maximumPatchEdgeMetres":.1,"maximumHeldoutRayErrorSigma":3.}
    assembly=Enrollment()
    port=install_creator_metric_surface(assembly,"creator/K01/source/",{"CH000123":source},authorized)["CH000123"]["body"]
    partial=list(walk(assembly.programs[port["operation"]]))
    assert "retained-independently-observed-open-metric-surface" in partial
    assert "/diagnostics/openDepthEvidence" in partial and "geometry.combine-character-metric-body" in partial
    from asterion.owned.character_reconstruction_native import portable_metric_scene_program
    portable=list(walk(portable_metric_scene_program()))
    assert "native-measured-open-surface-rig-with-diagnostic-appearance" in portable
    assert "/retainedGeometryCoverage/wholeCharacterCoverageCertified" in portable
    scope["rig"]["poses"][2]["sourceMediaSha256"]="a"*64
    with pytest.raises(OwnedFault,match="reused original"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},authorized)


def test_direct_k01_admits_open_reconstruction_through_actual_native_rig_and_signed_clip():
    from copy import deepcopy
    from asterion.knowledge_providers import _validate_program
    from asterion.owned.geometry_character_native import character_geometry_slots
    from asterion.owned.motion_native import character_scene_function

    profile,scope,authorized=measured_rig_profile()
    source=profile["nativeMetricSurface"]
    # Independent scopes may coexist. Neither reader may return the other
    # state's geometry under the shared name of one enrolled component.
    source["scopes"]["closed"]=deepcopy(scope)
    del source["scopes"]["closed"]["rig"]
    scope["observedPatch"]={"schema":"asterion.character-observed-original-metric-patch/1",
        "fittingOriginalRoot":"fit-root","maximumPatchEdgeMetres":.1,"maximumHeldoutRayErrorSigma":3.}

    def retained(label,digest,kind):
        return {"schema":kind,"evidenceRoot":label,"candidateDigest":digest*64,
            "candidate":{"namespace":"kar","revision":"exact","object":"kar:"+label}}

    surface="asterion.character-retained-metric-surface/1"
    result="asterion.character-retained-metric-result/1"
    source["retained"]={"body":retained("open-depth","8",surface),"closed":retained("closed-depth","9",surface)}
    source["matched"]={"body":{"rig":retained("posed-rig","a",result),"scene":retained("rig-scene","b",result)}}
    authorized.update(("open-depth","closed-depth","posed-rig","rig-scene"))

    class SignedPorts(Enrollment):
        def __init__(self):
            super().__init__()
            self.contracts={}

        def program(self,name,program,contract,**fields):
            super().program(name,program,contract,**fields)
            self.contracts[name]=contract

    assembly=SignedPorts()
    install_metric_surface(assembly,profile,authorized)
    open_name="character.surface.read-metric-observed-surface"
    closed_name="character.surface.read-metric-solid"
    for operation in (open_name,closed_name,"character.surface.bind-metric-rig",
                      "character.surface.combine-metric-rig-appearance","character.surface.measured-rig-variant-1"):
        _validate_program(assembly.programs[operation],set())

    open_terms=list(walk(assembly.programs[open_name]))
    closed_terms=list(walk(assembly.programs[closed_name]))
    assert "retained-independently-observed-open-metric-surface" in open_terms
    assert "retained-independently-observed-open-metric-surface" not in closed_terms
    assert "/diagnostics/openDepthEvidence" in open_terms and "/diagnostics/openDepthEvidence" not in closed_terms
    assert open_name in list(walk(assembly.programs["character.surface.bind-metric-rig"]))
    assert any(isinstance(n,dict) and n.get("op")=="geometry.bind-character-metric-rig"
        for n in walk(assembly.programs["character.surface.bind-metric-rig"]))
    assert any(isinstance(n,dict) and n.get("op")=="geometry.combine-character-metric-body"
        for n in walk(assembly.programs["character.surface.combine-metric-rig-appearance"]))
    variant="character.surface.measured-rig-variant-1"
    assert assembly.contracts[variant]==character_geometry_slots()[0]["requiredContract"]
    assert "/retainedGeometryCoverage/wholeCharacterCoverageCertified" in list(walk(assembly.programs[variant]))
    direct=list(walk(character_scene_function()))
    assert "/observedOpenSurfaceRig" in direct
    assert "native-measured-open-surface-rig-with-diagnostic-appearance" in direct
    assert "/nativeRiggedAppearanceBody/originalOpenDepthEvidence/schema" in direct

    # A previous whole-surface enrollment cannot use the open patch's
    # diagnostic appearance exemption or obtain the other's originals.
    scope.pop("observedPatch")
    with pytest.raises(OwnedFault,match="only an observed open rig"):
        install_metric_surface(Enrollment(),profile,authorized)
    scope["observedPatch"]={"schema":"asterion.character-observed-original-metric-patch/1",
        "fittingOriginalRoot":"fit-root","maximumPatchEdgeMetres":.1,"maximumHeldoutRayErrorSigma":3.}
    scope["rig"]["rig"]["witness"]["object"]="capture:fit"
    with pytest.raises(OwnedFault,match="reuse a source capability"):
        install_metric_surface(Enrollment(),profile,authorized)


def test_creator_independent_elements_admit_real_source_isolation_and_exact_e04_clip_interface():
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface
    from asterion.owned.creator_character_elements import OPERATION, portable_element_program
    from asterion.owned.motion_native import retained_character_element_functions
    profile,scope=setup_profile()
    source=profile["nativeMetricSurface"]
    source["canonicalForm"]="base"
    scope["registeredPose"]="c"*64
    scope["independentElements"]={"observed-coat":{
        "role":"clothing","evidenceRoot":"independent-coat","candidateDigest":"d"*64,
        "source":{"namespace":"element-file","revision":"exact","object":"element-file:coat"},
        "pointer":"/payload/diagnostics/bodyEquipmentMembership/independentEquipment"}}
    authorized={"fit-root","check-root","independent-coat"}
    assembly=Enrollment()
    catalog=install_creator_metric_surface(assembly,"creator/K01/source/",{"CH000123":source},authorized)
    scope_port=catalog["CH000123"]["body"]
    actual=list(walk(assembly.programs[scope_port["operation"]]))
    assert len(scope_port["roster"])==3
    assert "K01-retained-independent-element/v1" in actual
    assert "exact-independent-element-result-identity-form-and-rest-pose" in actual
    assert "element-reopen-excludes-foreign-geometry-and-preserves-original-buffer" in actual
    assert any(isinstance(node,dict) and node.get("op")=="geometry.isolate-element" for node in actual)
    clipped=list(walk(retained_character_element_functions()["motion.resolve-character-supplement"]))
    assert OPERATION in clipped and "/spatiallySelectable" in clipped
    assert "exact-owner-K01-element-and-receiving-body-source" in clipped
    portable=list(walk(portable_element_program()))
    assert "/payload/data/character/measuredMetricAcquisition/independentElements" in portable
    assert "actual-independent-measured-K01-element-reopened-without-body" in portable
    assert not any(isinstance(node,dict) and node.get("op")=="native.invoke" for node in portable)
    with pytest.raises(OwnedFault,match="authorized element"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},{"fit-root","check-root"})
    scope["independentElements"]["observed-coat"]["source"]={"namespace":"capture","revision":"fixed","object":"capture:fit"}
    with pytest.raises(OwnedFault,match="another evidence lane"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},authorized)


def hidden_metric_profile():
    profile,scope=setup_profile()
    source=profile["nativeMetricSurface"]
    source.update(maximumEncodedBytesPerOperation=6144,canonicalForm="base")
    scope["originals"]["interior-root"]={**scope["originals"]["check-root"],
        "object":"capture:original-hidden-interior","sha256":"c"*64}
    scope["hiddenCompletions"]={"schema":"asterion.character-hidden-metric-completions/1",
        "centreMetres":[1.,1.,1.4],"wallDirection":[1.,1.,0.],
        "fullOffsetRadiusMetres":.2,"fixedRimRadiusMetres":.4,
        "offsetsMetres":[0.,.04,-.03],"selectionOriginalRoots":["interior-root"]}
    return profile,scope,{"fit-root","check-root","interior-root"}


def test_hidden_metric_path_submits_enrolled_original_roles_and_rejects_a_guess():
    from asterion.knowledge_character_metric_surface import (
        HIDDEN_UNRESOLVED, prepare_metric_surface)
    from asterion.knowledge_providers import _validate_program
    profile,scope,roots=hidden_metric_profile()
    prepared,_,_=prepare_metric_surface(profile["nativeMetricSurface"],"CH000123","base",roots)
    row=prepared["body"]["request"]["components"][0]
    assert row["depthSources"]==[0,1,2]
    assert row["hiddenCompletions"]["selectionDepthSources"]==[2]
    assert row["hiddenCompletions"]["schema"]=="asterion.hidden-solid-completions/1"

    assembly=Enrollment()
    install_metric_surface(assembly,profile,roots)
    program=assembly.programs["character.surface.infer-metric-solid"]
    _validate_program(program,set())
    nodes=list(walk(program))
    assert "bounded-original-selection-comparison" in nodes
    assert "incompatible-selection-originals" in nodes
    assert HIDDEN_UNRESOLVED in nodes
    for invalid in [["fit-root"],["interior-root","check-root"],["no-such-capture"],
                    ["interior-root","interior-root"]]:
        scope["hiddenCompletions"]["selectionOriginalRoots"]=invalid
        with pytest.raises(OwnedFault,match="held-out original"):
            install_metric_surface(Enrollment(),profile,roots)
    scope["hiddenCompletions"]["selectionOriginalRoots"]=[]
    install_metric_surface(Enrollment(),profile,roots)
    scope["hiddenCompletions"]["designAssumption"]={"offsetMetres":.04,"reason":"not an observation"}
    with pytest.raises(OwnedFault,match="design choice cannot recover"):
        install_metric_surface(Enrollment(),profile,roots)


def test_creator_preserves_hidden_uncertainty_without_an_operational_fit_or_followup_fitting():
    from asterion.knowledge_character_metric_surface import (
        HIDDEN_UNRESOLVED, METRIC_READY, install_creator_metric_surface)
    from asterion.owned.character_reconstruction_native import metric_reconstruction_operation
    from asterion.knowledge_providers import _validate_program
    profile,_,roots=hidden_metric_profile()
    assembly=Enrollment()
    catalog=install_creator_metric_surface(assembly,"creator/K01/source/",
        {"CH000123":profile["nativeMetricSurface"]},roots)
    port=catalog["CH000123"]["body"]
    assert {row["sha256"] for row in port["roster"]}=={ch*64 for ch in "abc"}
    program=assembly.programs[port["operation"]]
    _validate_program(program,set())
    result=program["body"]["value"]["body"]
    assert METRIC_READY in list(walk(result["condition"]))
    assert result["else"]["args"][1]["fields"]=={
        "independentElements":{"op":"const","value":[]},
        **{key:{"op":"const","value":None}
            for key in ("independentMaterial","independentRig","riggedAppearanceScene","frozenDiffuseScene","frozenDiffuseViewPolicy")}}
    native=metric_reconstruction_operation("creator",{"character_metric":catalog},{})
    partial=native["body"]["else"]
    assert HIDDEN_UNRESOLVED in list(walk(partial["condition"]))
    assert partial["then"]["fields"]["fits"]=={"op":"const","value":{}}
    assert "/diagnostics/hiddenCompletion" in list(walk(partial["then"]))


def test_unresolved_metric_study_exposes_only_exact_source_supported_fitted_faces():
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface
    from asterion.knowledge_providers import _validate_program
    profile,_,roots=hidden_metric_profile()
    assembly=Enrollment()
    install_metric_surface(assembly,profile,roots)
    port=assembly.programs["character.surface.infer-metric-solid"]
    _validate_program(port,set())
    nodes=list(walk(port["functions"]["character.metric-fit-face-study"]))
    assert "/hiddenCompletionStudies/0/unselectedBaseline" in nodes
    assert "measured-first-hit-fit" in nodes
    assert "/measuredFitFaceCorrespondence/hits" in nodes
    assert "actual-fit-study-face-range" in nodes
    assert "K01-original-metric-fit-face-study/v1" in nodes
    # File Creator closes over an exact full candidate, not an inspection
    # page. A page must never become portable hidden appearance or geometry.
    enrollment=install_creator_metric_surface(assembly,"creator/K01/source/",
        {"CH000123":profile["nativeMetricSurface"]},roots)
    creator=assembly.programs[enrollment["CH000123"]["body"]["operation"]]
    assert "character.metric-fit-face-study" not in creator["functions"]
    creator_metric=creator["body"]["value"]["bindings"][0]["value"]
    assert "originalFitFaceStudy" not in creator_metric["body"]["fields"]


def test_k01_natively_enrolls_nonuniform_vectors_without_admitting_equivalent_labels():
    from asterion.knowledge_character_metric_surface import prepare_metric_surface
    from asterion.knowledge_providers import _validate_program
    profile,scope,roots=hidden_metric_profile()
    hidden={"schema":"asterion.character-hidden-metric-displacement-families/1",
        "supports":[{"centreMetres":[.5,1.,1.4],"fullOffsetRadiusMetres":.2,"fixedRimRadiusMetres":.4},
                    {"centreMetres":[1.5,1.,1.4],"fullOffsetRadiusMetres":.2,"fixedRimRadiusMetres":.4}],
        "alternatives":[{"id":"flat","vectorsMetres":[[0.,0.,0.],[0.,0.,0.]]},
                        {"id":"angled","vectorsMetres":[[.05,0.,.04],[0.,0.,-.03]]}],
        "maximumDisplacementMetres":.08,"selectionOriginalRoots":["interior-root"]}
    scope["hiddenCompletions"]=hidden
    prepared,_,_=prepare_metric_surface(profile["nativeMetricSurface"],"CH000123","base",roots)
    wire=prepared["body"]["request"]["components"][0]["hiddenCompletions"]
    assert wire["selectionDepthSources"]==[2]
    assert wire["schema"]=="asterion.hidden-solid-displacement-families/1"
    assert wire["alternatives"]==hidden["alternatives"]
    assembly=Enrollment()
    install_metric_surface(assembly,profile,roots)
    port=assembly.programs["character.surface.infer-metric-solid"]
    _validate_program(port,set())
    assert "/candidateAlternatives" in list(walk(port))
    hidden["alternatives"][1]["vectorsMetres"]=hidden["alternatives"][0]["vectorsMetres"]
    with pytest.raises(OwnedFault,match="aliases are not alternatives"):
        install_metric_surface(Enrollment(),profile,roots)


def test_creator_independent_element_plate_requires_a_separate_pinned_source():
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface
    from asterion.owned.creator_character_elements import portable_element_program

    profile, scope = setup_profile()
    source = profile["nativeMetricSurface"]
    source["canonicalForm"] = "base"
    scope["registeredPose"] = "c" * 64
    pin={"role":"weapons","evidenceRoot":"mesh-root","candidateDigest":"d"*64,
        "source":{"namespace":"element-file","revision":"exact","object":"element-file:mesh"},
        "pointer":"/payload/observedMesh"}
    plate={"evidenceRoot":"plate-root","candidateDigest":"e"*64,
        "source":{"namespace":"plates","revision":"exact","object":"plates:actual"},
        "pointer":"/payload/observedPlate"}
    scope["independentElements"]={"observed-weapon":{**pin,"illustration":plate}}
    authorized={"fit-root","check-root","mesh-root","plate-root"}
    assembly=Enrollment()
    catalog=install_creator_metric_surface(assembly,"creator/K01/source/",{"CH000123":source},authorized)
    scope_port=catalog["CH000123"]["body"]
    actual=list(walk(assembly.programs[scope_port["operation"]]))
    assert len(scope_port["roster"])==4
    assert "K01-retained-independent-element-illustration/v1" in actual
    assert "media.verify-independent-element-plate" in actual
    portable=list(walk(portable_element_program()))
    assert "/illustration/object" in portable
    assert "actual-verified-element-illustration-content-identity" in portable
    assert "media.verify-independent-element-plate" not in portable
    # The acquired candidate must accept the observed native primitive and
    # its portable successor must retain the exact signed content check.
    from asterion.knowledge_providers import _validate_program
    _validate_program(portable_element_program(), set())
    _validate_program(assembly.programs[scope_port["operation"]], set())

    plate["source"]=pin["source"]
    with pytest.raises(OwnedFault,match="another evidence lane"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},authorized)


def test_creator_plate_bitmap_reopens_an_independent_original_without_new_outside_read():
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface
    from asterion.owned.creator_character_elements import portable_element_program
    from asterion.knowledge_providers import _validate_program
    from copy import deepcopy

    profile,scope=setup_profile()
    source=profile["nativeMetricSurface"]
    source["canonicalForm"]="base"
    scope["registeredPose"]="c"*64
    handle={"namespace":"private-png","revision":"immutable-original","object":"private-png:bitmap"}
    bitmap={"layer":"registered-paper","evidenceRoot":"independent-bitmap","sha256":"f"*64,
        "encodedBytes":800,"width":32,"height":20,"source":handle}
    mesh={"role":"equipment","evidenceRoot":"independent-mesh","candidateDigest":"d"*64,
        "source":{"namespace":"observed","revision":"rest-v1","object":"observed:isolation"},"pointer":"/payload/native"}
    plate={"evidenceRoot":"independent-plate","candidateDigest":"e"*64,"pointer":"/payload/plate",
           "source":{"namespace":"author","revision":"plate-v1","object":"author:retained"},
           "originalBitmapLayers":[bitmap]}
    scope["independentElements"]={"verified-target":{**mesh,"illustration":plate}}
    scope["maximumIndependentPlateBitmapBytes"]=1024
    authorized={"fit-root","check-root","independent-mesh","independent-plate","independent-bitmap"}
    assembly=Enrollment()
    port=install_creator_metric_surface(assembly,"creator/K01/source/",{"CH000123":source},authorized)["CH000123"]["body"]
    assert {"handle":handle,"sha256":bitmap["sha256"],"evidenceRoot":"independent-bitmap"} in port["roster"]
    fitted=assembly.programs[port["operation"]]
    _validate_program(fitted,set())
    actual=list(walk(fitted))
    assert "exact-authored-original-bitmap-slot-not-a-replacement-for-native-art" in actual
    assert "enrolled-original-bitmap-mime-size-and-digest-before-read" in actual
    assert "read_bounded_animation_original" in actual
    assert any(isinstance(x,dict) and x.get("op")=="bytes.sha256" and "bytes" in x for x in actual)
    portable=list(walk(portable_element_program()))
    assert "read_bounded_animation_original" not in portable and "readResource" not in portable
    assert "/illustration/originalBitmapProvenance" in portable
    assert "actual-verified-element-illustration-content-identity" in portable
    with pytest.raises(OwnedFault,match="distinct admitted original"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},authorized-{"independent-bitmap"})
    scope["maximumIndependentPlateBitmapBytes"]=799
    with pytest.raises(OwnedFault,match="aggregate byte grant"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},authorized)
    scope["maximumIndependentPlateBitmapBytes"]=1024
    bitmap["source"]=deepcopy(plate["source"])
    with pytest.raises(OwnedFault,match="another acquisition evidence lane"):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":source},authorized)


def test_k01_source_bound_topology_family_does_not_preselect_genus():
    from asterion.knowledge_character_metric_surface import prepare_metric_surface
    from asterion.knowledge_providers import _validate_program
    profile,scope,roots=hidden_metric_profile()
    scope.update(connectedComponents=None,genusSum=None,hiddenCompletions={
        "schema":"asterion.character-hidden-metric-topology-families/1",
        "baseBindingGeometryDigest":"d"*64,"replaceFaces":[14,17],"selectionOriginalRoots":["interior-root"],
        "alternatives":[
            {"id":"closed","newVerticesMetres":[],"triangles":[[5,9,10],[9,11,10]]},
            {"id":"aperture","newVerticesMetres":[[1.,1.,1.4]],"triangles":[[5,42,10],[42,9,11]]}]})
    prepared,_,_=prepare_metric_surface(profile["nativeMetricSurface"],"CH000123","base",roots)
    wire=prepared["body"]["request"]["components"][0]["hiddenCompletions"]
    assert wire["schema"]=="asterion.hidden-solid-topology-families/1"
    assert wire["replaceFaces"]==[14,17] and wire["selectionDepthSources"]==[2]
    assert wire["baseBindingGeometryDigest"]=="d"*64
    assembly=Enrollment()
    install_metric_surface(assembly,profile,roots)
    _validate_program(assembly.programs["character.surface.infer-metric-solid"],set())
    scope["genusSum"]=0
    with pytest.raises(OwnedFault,match="Do not assert a topology"):
        install_metric_surface(Enrollment(),profile,roots)


def test_metric_shell_readback_binds_actual_retained_geometry_and_does_not_refit():
    from asterion.knowledge_providers import _validate_program
    profile,_=setup_profile()
    profile["nativeMetricSurface"]["retained"]={"body":{
        "schema":"asterion.character-retained-metric-surface/1","evidenceRoot":"measured-result",
        "candidateDigest":"c"*64,"candidate":{"namespace":"character","revision":"pinned","object":"character:body"}}}
    assembly=Enrollment()
    install_metric_surface(assembly,profile,{"fit-root","check-root","measured-result"})
    program=assembly.programs["character.surface.read-metric-shell"]
    _validate_program(program,set())
    nodes=list(walk(program))
    assert "character.surface.read-metric-solid" in nodes
    assert "/request/shellBindingDigest" in nodes
    assert "/reconstructionEvidence/separateMeasuredShells" in nodes
    assert "/localTriangles" in nodes and "/vertexIndices" in nodes
    assert not any(isinstance(n,dict) and n.get("op")=="geometry.reconstruct-solid" for n in nodes)


def test_nested_metric_candidates_require_two_selecting_originals_and_a_separate_base_partition():
    from asterion.knowledge_character_metric_surface import prepare_metric_hidden_completions

    originals=[{"evidenceRoot":"fit","role":"fit"},{"evidenceRoot":"check","role":"heldout"},
        {"evidenceRoot":"inside-a","role":"heldout"},{"evidenceRoot":"inside-b","role":"heldout"}]
    enrolled={"schema":"asterion.character-hidden-metric-cavity-families/1","baseBindingGeometryDigest":"d"*64,
        "replaceFaces":[14],"selectionOriginalRoots":["inside-a","inside-b"],"alternatives":[
            {"id":"solid","newVerticesMetres":[],"triangles":[[5,9,10]]},
            {"id":"cavity","newVerticesMetres":[[0.4,0.4,0.4]],"triangles":[[5,9,10],[5,11,10]]}]}
    wire=prepare_metric_hidden_completions(enrolled,originals,[0.,0.,0.],1.,128)
    assert wire["schema"]=="asterion.hidden-solid-cavity-families/1"
    assert wire["selectionDepthSources"]==[2,3]
    preview=prepare_metric_hidden_completions({**enrolled,"selectionOriginalRoots":[]},originals[:2],[0.,0.,0.],1.,128)
    assert preview["alternatives"]==wire["alternatives"] and preview["selectionDepthSources"]==[]
    laminar={**enrolled,"schema":"asterion.character-hidden-metric-laminar-families/1"}
    assert prepare_metric_hidden_completions(laminar,originals,[0.,0.,0.],1.,128)["schema"]=="asterion.hidden-solid-laminar-families/1"
    with pytest.raises(OwnedFault,match="at least two separately enrolled"):
        prepare_metric_hidden_completions({**enrolled,"selectionOriginalRoots":["inside-a"]},originals,[0.,0.,0.],1.,128)
    with pytest.raises(OwnedFault,match="leave an independent base held-out"):
        prepare_metric_hidden_completions({**enrolled,"selectionOriginalRoots":["check","inside-a","inside-b"]},
            originals,[0.,0.,0.],1.,128)


def test_k01_harmonic_hypotheses_admit_only_actual_independent_selection_roots():
    from asterion.knowledge_character_metric_surface import prepare_metric_hidden_completions

    originals=[{"evidenceRoot":"fit","role":"fit"},{"evidenceRoot":"base","role":"heldout"},
        {"evidenceRoot":"select","role":"heldout"}]
    enrolled={"schema":"asterion.character-hidden-metric-harmonic-families/1","centreMetres":[0.5,0.5,0.75],
        "fullOffsetRadiusMetres":0.375,"fixedRimRadiusMetres":0.5,"maximumDisplacementMetres":0.3,
        "maximumIterations":1,"selectionOriginalRoots":["select"]}
    wire=prepare_metric_hidden_completions(enrolled,originals,[0.,0.,0.],1.,128)
    assert wire["schema"]=="asterion.hidden-solid-harmonic-families/1"
    assert wire["selectionDepthSources"]==[2]
    assert not ({"alternatives","designAssumption","vectorsMetres"}&set(wire))
    preview=prepare_metric_hidden_completions({**enrolled,"selectionOriginalRoots":[]},originals,[0.,0.,0.],1.,128)
    assert preview=={**wire,"selectionDepthSources":[]}
    for invalid in [{"selectionOriginalRoots":["fit"]},
        {"selectionOriginalRoots":["base","select"]},{"maximumIterations":True},{"maximumDisplacementMetres":0.},
        {"alternatives":[{"id":"forced"}]}]:
        with pytest.raises(Exception,match="(?i)(enroll|selection|hidden continuation)"):
            prepare_metric_hidden_completions({**enrolled,**invalid},originals,[0.,0.,0.],1.,128)


def test_k01_channel_proposals_bind_the_real_baseline_and_independent_originals():
    from asterion.knowledge_character_metric_surface import prepare_metric_hidden_completions

    originals=[{"evidenceRoot":"a","role":"fit"},{"evidenceRoot":"b","role":"heldout"},
        {"evidenceRoot":"c","role":"heldout"}]
    enrolled={"schema":"asterion.character-hidden-metric-channel-families/1","baseBindingGeometryDigest":"d"*64,
        "replaceFaces":[4,5,8,9],"insetFraction":0.5,"maximumConnectorChordMetres":0.8,"selectionOriginalRoots":["c"]}
    wire=prepare_metric_hidden_completions(enrolled,originals,[0.,0.,0.],1.,128)
    assert wire["schema"]=="asterion.hidden-solid-channel-families/1"
    assert wire["selectionDepthSources"]==[2]
    assert "alternatives" not in wire
    preview=prepare_metric_hidden_completions({**enrolled,"selectionOriginalRoots":[]},originals,[0.,0.,0.],1.,128)
    assert preview=={**wire,"selectionDepthSources":[]}
    for invalid in [{"selectionOriginalRoots":["a"]},{"replaceFaces":[4,4]},{"insetFraction":1.},
        {"maximumConnectorChordMetres":0.},{"alternatives":[{"id":"forced"}]}]:
        with pytest.raises(Exception,match="(?i)(enroll|hidden channel|signed baseline)"):
            prepare_metric_hidden_completions({**enrolled,**invalid},originals,[0.,0.,0.],1.,128)


def controlled_metric_clothing_profile():
    from copy import deepcopy

    profile, bare = setup_profile()
    entry = profile["nativeMetricSurface"]
    entry["canonicalForm"]=profile["identity"]["canonicalForm"]
    pose, bare_config, equipped_config = '1' * 64, '2' * 64, '3' * 64
    bare.update(registeredPose=pose, registeredConfigurationSha256=bare_config)
    equipped = deepcopy(bare)
    equipped["registeredConfigurationSha256"] = equipped_config
    equipped["originals"] = {"equipped-" + k: {**v, "object": v["object"] + "-equipped", "sha256": replacement * 64}
        for (k,v),replacement in zip(bare["originals"].items(), "de")}
    entry["scopes"]["worn-cloak"] = equipped
    roots = set(bare["originals"]) | set(equipped["originals"])
    def handle(key):
        return {"namespace":"paircap", "revision":"exact", "object":"paircap:"+key}
    pairs=[]
    for i,role in enumerate(("fit","heldout")):
        witness="cloak-pair-"+str(i)
        roots.add(witness)
        row={"partition":role,"witness":handle(witness),"evidenceRoot":witness}
        for j,state in enumerate(("bare","equipped")):
            name=witness+"-"+state
            roots.update((name+"-source",name+"-capture"))
            row[state]={"sourceRoot":name+"-source","captureRoot":name+"-capture",
                "encodedBytes":2,"sha256":f"{100+2*i+j:064x}","handle":handle(name)}
        pairs.append(row)
    controlled={"schema":"asterion.character-controlled-body-equipment-policy/1","component":"bare",
        "registeredPoseSha256":pose,"bareConfigurationSha256":bare_config,"equippedConfigurationSha256":equipped_config,
        "element":{"kind":"clothing","name":"cloak"},"pairs":pairs,
        "maximumPixelsPerPair":16,"maximumAggregatePairPixels":32,"maximumAggregateEncodedBytes":24,"maximumRegions":16,
        "maximumRowsPerTraceBand":4,"coverageSubdivisions":2,"minimumSamplesPerCell":1,"minimumFitPairs":1,"minimumHeldoutPairs":1,
        "maximumPixelLocalizationError":.01,"maximumShellDepthMismatchMetres":.01,"maximumFirstHitDepthIntervalMetres":.01,
        "maximumSameSurfaceSeparationMetres":.01,"minimumEquipmentDepthDifferenceMetres":.02,
        "independentEquipment":{"schema":"asterion.character-independent-equipment-composition-policy/1",
          **{key:32 for key in ("maximumSourceParts","maximumSourceVertices","maximumSourceFaces","maximumOutputParts",
                               "maximumCrossIntersectionPairs","maximumConflictPairs")}}}
    bare["measuredIndependentElements"]={"cloak":{"role":"clothing","equippedMetricScope":"worn-cloak",
        "minimumDepth":.001,"controlledMembership":controlled}}
    return profile,bare,equipped,roots,pairs


def test_creator_measured_equipment_reuses_original_pair_operator_and_emits_one_ordinary_body_path():
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface
    from asterion.knowledge_providers import _validate_program
    from asterion.owned.creator_character_elements import portable_element_program

    profile,_,_,roots,pairs=controlled_metric_clothing_profile()
    entry=profile["nativeMetricSurface"]
    signer=Enrollment()
    catalog=install_creator_metric_surface(signer,"creator/",{"CH000123":entry},roots)
    assert list(catalog["CH000123"]) == ["body"]
    scoped=catalog["CH000123"]["body"]
    assert len(scoped["roster"]) == 10   # four native metric files and six distinct pair witnesses/original byte streams
    program=signer.programs[scoped["operation"]]
    assert "geometry.extract-character-metric-equipment" in list(walk(program))
    assert "creator.equipment.0.hull.membership.all" in program["functions"]
    assert "exact-portable-native-equipment-from-controlled-originals" in list(walk(portable_element_program()))
    _validate_program(program,set())
    _validate_program(portable_element_program(),set())
    pairs[1]["equipped"]["handle"]=pairs[0]["bare"]["handle"]
    with pytest.raises(OwnedFault):
        install_creator_metric_surface(Enrollment(),"creator/",{"CH000123":entry},roots)


def test_ordinary_k01_reconstructs_a_named_element_from_independent_open_bare_and_worn_originals():
    from asterion.knowledge_providers import _validate_program
    from asterion.owned.creator_character_elements import element_acquisition_function

    profile,bare,worn,roots,_=controlled_metric_clothing_profile()
    profile["clothing"]={"owner-display-name":{"elementIdentity":"cloak"}}
    for scope,fit in ((bare,"fit-root"),(worn,"equipped-fit-root")):
        scope["observedPatch"]={"schema":"asterion.character-observed-original-metric-patch/1",
            "fittingOriginalRoot":fit,"maximumPatchEdgeMetres":.1,"maximumHeldoutRayErrorSigma":3.}
    assembly=Enrollment()
    install_metric_surface(assembly,profile,roots)
    compiled=assembly.programs["character.element.acquire-controlled-metric"]
    _validate_program(compiled,set())
    values=list(walk(compiled))
    assert "character.surface.infer-metric-observed-surface" in values
    assert "geometry.extract-character-metric-equipment" in values
    assert "/request/element" in values and "cloak" in values
    assert "K01-retained-independent-element/v1" in values
    readback=list(walk(element_acquisition_function()))
    assert "/wholeElementCoverageCertified" in readback
    assert "asterion.character-controlled-metric-element-acquisition/1" in readback
    bare["independentElements"]={"cloak":{"role":"clothing","evidenceRoot":"signed-retained-cloak",
        "candidateDigest":"9"*64,"source":{"namespace":"signed","revision":"exact","object":"signed:cloak"},
        "pointer":"/payload"}}
    roots.add("signed-retained-cloak")
    assembly=Enrollment()
    install_metric_surface(assembly,profile,roots)
    retained=assembly.programs["character.element.measured"]
    _validate_program(retained,set())
    retained_terms=list(walk(retained))
    assert "geometry.isolate-element" in retained_terms
    assert "actual-independent-element-plate-not-projected-from-mesh" in retained_terms
    assert "geometry.reconstruct-solid" not in retained_terms
    profile["clothing"]={}
    with pytest.raises(OwnedFault,match="cannot allocate or relabel equipment identity"):
        install_metric_surface(Enrollment(),profile,roots)


def test_reconstructed_character_semantics_consumes_real_editable_geometry_and_original_views():
    from asterion.knowledge_character_hull import hull_program
    from asterion.knowledge_providers import _validate_program

    witness = [{"evidence": root, "partition": partition} for root,partition in
               (("fit-a", "fit"), ("fit-b", "fit"), ("untouched", "heldout"))]
    actual = hull_program({"maximumViews": 3, "appearance": {}, "originalDepth": {},
        "editableSemanticSurface": {"witnesses": witness,"captureComponent":"rest",
            "measuredNeighborhoodRecovery":{"schema":"asterion.character-measured-semantic-neighborhood/1",
                "maximumMeasuredPathMetres":.05,"minimumSharedFaceNormalCosine":.95,"minimumWithheldRaySeparationSine":.15,
                "maximumFacesPerNeighborhood":64,"maximumRecoveredFaces":32,"minimumMeasuredDepthPixelsPerView":3,
                "minimumWithheldTypedPixelsPerView":1}}},
        {row["evidence"]:{"namespace":"camera","revision":"original","object":"camera:"+row["evidence"]} for row in witness},
        namespace="character", editable_semantic_operation="character:read-editable-reconstruction")
    _validate_program(actual,set())
    nodes=list(walk(actual))
    assert "character:read-editable-reconstruction" in nodes
    assert "aggregate-original-depth-byte-admission-before-reads" in nodes
    assert "asterion.character-reconstructed-semantic-correspondence/1" in nodes
    assert "geometry.measure-character-metric-appearance" in nodes
    assert "asterion.character-measured-semantic-neighborhood/1" in nodes
    assert "geometry.infer-character-hull" not in nodes
    assert "geometry.reconstruct-solid" not in nodes


def test_portable_owned_character_reopens_one_exact_observed_pose_without_receiver_fit():
    from asterion.knowledge_providers import _validate_program
    from asterion.owned.character_reconstruction_native import metric_fit_program, metric_reconstruction_contract
    program=metric_fit_program()
    _validate_program(program,set())
    nodes=list(walk(program))
    assert "/observedPose" in nodes
    assert "/measuredPoseLibrary" in nodes
    assert "K01-measured-body-alternate-local-pose/v1" in nodes
    assert "direct-local-controls-and-original-evidence-bind-the-retained-rig" in nodes
    assert "reusablePose" in metric_reconstruction_contract()["outputs"]
    assert all(not isinstance(node,dict) or node.get("op")!="native.invoke" for node in nodes)


def test_owned_garment_skin_acquisition_feeds_existing_portable_element_reader():
    from asterion.knowledge_providers import _validate_program
    from asterion.owned.creator_character_elements import measured_element_skin_function, portable_element_program
    program = {"schema":"asterion.program/1","body":{"op":"const","value":{}},
               "functions":{"creator.metric.articulated-element":measured_element_skin_function([])}}
    _validate_program(program,set())
    assert "geometry.bind-character-element-rig" in list(walk(program))
    assert "actual-signed-original-garment-pose-record" in list(walk(program))
    res = portable_element_program()
    _validate_program(res,set())
    assert "exact-portable-garment-skin-and-original-materials" in list(walk(res))
    assert "/rigAcquisition" in list(walk(res))


def test_ordinary_signed_depth_bearing_owns_original_radius_and_moved_pose_sources():
    from copy import deepcopy
    from asterion.owned.geometry_poisson_native import direct_depth_presets

    profile,base=setup_profile()
    p=profile["nativeMetricSurface"]["poissonPolicy"]
    rows=[dict(component=name,surfaceRole=role,depthSources=slots,domain=base["domain"],targetCellSize=.01,
        targetEdgeLength=.02,connectedComponents=1,genusSum=1 if name=="outer" else 0)
        for name,role,slots in (("outer","sleeve",[0,1,2]),("inner","shaft",[3,4]))]
    sha=lambda n:f"{n:064x}"
    def original(i):
        return {"namespace":"camera","revision":"original","object":f"camera:pose-{i}",
                "sha256":sha(i+40),"evidenceRoot":f"authorized-pose-{i}"}
    def ring(source,component,role):
        return {"source":source,"sha256":sha(source+1),"component":component,"role":role,"pixels":[[0,0],[1,0],[0,1],[1,1]]}
    policy={"schema":"asterion.depth-measured-bearing/1","outerComponent":"outer","innerComponent":"inner","joint":"observed-hinge",
        "registeredSubject":"actual-sleeve-and-pin","registeredRestPoseSha256":sha(90),"orientationGauge":[0,0,1],
        "maximumMarkerSamples":32,"maximumWorldDepthSigmaMetres":.0001,"maximumRingResidualMetres":.002,
        "maximumAxisNormalSine":.01,"maximumAxisLineResidualMetres":.002,"minimumFitRingSeparationMetres":.05,
        "minimumClearanceMetres":.003,"maximumPosePointResidualMetres":.002,"minimumObservedAngleRadians":.05,
        "maximumReopenedPivotDistanceMetres":.001,"maximumReopenedAxisSine":.004,
        "rings":[ring(0,"outer","fit"),ring(1,"outer","fit"),ring(2,"outer","heldout"),ring(4,"inner","heldout")],
        "alternatePose":{"registeredPoseSha256":sha(91),"originals":[original(0),original(1)],"markers":[
            {"role":role,"reference":{"source":3+i,"sha256":sha(4+i),"pixel":[1,2]},
             "observed":{"source":i,"sha256":sha(i+40),"pixel":[2,1]}} for i,role in enumerate(("fit","heldout"))]}}
    authored={"sleeve and shaft":{"scope":{"schema":"asterion.direct-original-depth-construction/1",
        "frame":"registered","measuredBearing":policy},"solidReconstruction":{"components":rows}}}
    authorized=["authorized-pose-0","authorized-pose-1"]
    assert direct_depth_presets(authored,p,authorized)==authored
    wrong=deepcopy(authored)
    wrong["sleeve and shaft"]["scope"]["measuredBearing"]["alternatePose"]["markers"][1]["observed"]["sha256"]=sha(2)
    with pytest.raises(OwnedFault):
        direct_depth_presets(wrong,p,authorized)
    with pytest.raises(OwnedFault):
        direct_depth_presets(authored,p,authorized[:1])


def test_observed_element_articulation_is_an_explicit_independent_native_region():
    from asterion.owned.creator_character_elements import portable_element_program
    from asterion.owned.motion_native import retained_character_element_functions
    from asterion.knowledge_providers import _validate_program

    native=portable_element_program()
    _validate_program(native,set())
    terms=list(walk(native))
    assert "3d-articulated-observed" in terms
    assert "/observedArticulation/object" in terms
    assert "K01-independent-observed-element-articulation/v1" in terms
    assert "exact-signed-independently-observed-partial-element-skin" in terms
    assert "geometry.bind-character-element-rig" not in terms
    assert "/originalArticulationCorrespondence" in terms
    assert "/rigAcquisition/observedSurfaceScope/originalCorrespondenceDigest" in terms
    active=list(walk(retained_character_element_functions()["motion.resolve-character-supplement"]))
    assert "/rigAcquisition/observedSurfaceScope/qualifiedArticulationRegionOnly" in active
    assert "/rigAcquisition/bodyGeometryDigest" in active and "/rigAcquisition/bodyRigCatalogDigest" in active
    assert "/originalArticulationCorrespondence/originalFaces" in active
    assert "/originalArticulationCorrespondence/originalVertices" in active
    assert "asterion.character.measured-element/1" in active


def test_distinct_reconstructed_camera_plates_join_the_ordinary_editable_character_operation():
    from copy import deepcopy
    from asterion.knowledge_character_hull import hull_program
    from asterion.knowledge_character_study_binding import prepare_reconstructed_study_views
    from asterion.knowledge_providers import _validate_program, compile_correspondence

    model=lambda role,evidence:{"units":"px","frame":role,"representation":"character:"+role,
        "geometry":{"paths":{"/layers/0/paths/0":{"id":role+"-path"}}},
        "boundAnchors":[{"id":"landmark","feature":"existing","scope":"primary","evidence":[evidence],
            "locator":{"path":"/layers/0/paths/0","id":role+"-path"}}]}
    character={"nativeStudies":{"models":{"front":model("front","front-authoring"),
        "oblique":model("oblique","oblique-authoring")}}}
    capture=lambda root,rev:{"namespace":"metrology","revision":rev*64,"object":"metrology:"+root,"evidenceRoot":root}
    bind=lambda role,original,reg:{"model":role,"anchor":"landmark","requireLocalizedAnchor":True,
        "registrationWitnesses":{original:reg}}
    side=lambda role,source,rev:{"binding":role,"capture":source,
        "studySource":{"namespace":"character","revision":rev*64,"object":"character:"+role}}
    witness=[{"evidence":root,"partition":side} for root,side in
        (("fit-a","fit"),("fit-b","fit"),("heldout-side","heldout"))]
    raw={"schema":"asterion.character-reconstructed-study-views/1","minimumViewSeparationSine":.25,
        "studyBinding":{"schema":"asterion.character-depth-study-binding-policy/1",
            "maximumBindings":4,"maximumMappedRaysPerBinding":8,"maximumPatchRadiusPixels":6,
            "minimumAbsoluteDeterminant":1e-6,"maximumRegisteredErrorPixels":.5,
            "bindings":{"front":bind("front","fit-a",capture("front-registration","a")),
                "oblique":bind("oblique","heldout-side",capture("oblique-registration","b"))}},
        "pairs":{"same-existing-landmark":{"fit":side("front","fit-a","c"),
            "heldout":side("oblique","heldout-side","d")}}}
    roots={"front-registration","oblique-registration","front-authoring","oblique-authoring"}
    prepared=prepare_reconstructed_study_views(raw,character,witness,roots,"character")
    program=hull_program({"maximumViews":3,"appearance":{},"originalDepth":{},
        "editableSemanticSurface":{"witnesses":witness,"captureComponent":"rest","independentStudyViews":prepared}},
        {row["evidence"]:capture(row["evidence"],"e") for row in witness},namespace="character",
        editable_semantic_operation="character:native-body")
    _validate_program(program,set())
    terms=list(walk(program))
    assert "geometry.measure-character-metric-appearance" in terms
    assert "/qualifiedDifferentCameraPairs" in terms
    landmark_checks=[node for node in terms if isinstance(node,dict) and "editableStudyLandmark" in node.get("fields",{})]
    assert landmark_checks and any("hull.study.verify-target"==node.get("name") for node in terms if isinstance(node,dict))
    assert "active-editable-study-differs-from-the-qualified-original-revision" in terms
    consumer=compile_correspondence({},"character:profile",
        retained_study_reader=("character","character:registered-semantics",["character:front","character:oblique"]))
    _validate_program(consumer,set())
    assert "study-view" in list(walk(consumer))
    wrong=deepcopy(raw)
    wrong["pairs"]["same-existing-landmark"]["heldout"]["capture"]="fit-a"
    with pytest.raises(OwnedFault):
        prepare_reconstructed_study_views(wrong,character,witness,roots,"character")
    reused=deepcopy(character)
    reused["nativeStudies"]["models"]["oblique"]["boundAnchors"][0]["evidence"]=["front-authoring"]
    with pytest.raises(OwnedFault):
        prepare_reconstructed_study_views(raw,reused,witness,roots,"character")



def test_frozen_metric_diffuse_port_keeps_actual_material_without_rig_and_offers_exact_independent_export():
    from asterion.knowledge_providers import _validate_program
    from asterion.owned.character_reconstruction_native import (
        METRIC_FROZEN_DIFFUSE_EXPORT, METRIC_FROZEN_DIFFUSE_SCHEMA, portable_metric_diffuse_export_program,
        portable_metric_frozen_program)
    from asterion.owned.character_scene_cooperation import invoke_character_cooperation

    reopen=portable_metric_frozen_program()
    export=portable_metric_diffuse_export_program()
    _validate_program(reopen,set())
    _validate_program(export,set())
    assert METRIC_FROZEN_DIFFUSE_SCHEMA in list(walk(reopen))
    assert "/faceEvidence" in list(walk(reopen))
    assert "geometry.combine-character-metric-body" not in list(walk(reopen))
    assert "asterion.character-export-frozen-metric-diffuse/1" in list(walk(export))
    assert "/appearanceCandidateDigest" in list(walk(export))
    cooperation=list(walk(invoke_character_cooperation(frozen=True)))
    assert METRIC_FROZEN_DIFFUSE_EXPORT in cooperation
    assert "/appearanceCoverage/independentlySupportedFaces" in cooperation


def test_e09_open_observed_character_is_portable_without_promoting_hidden_geometry_or_a_rig():
    from asterion.knowledge_character_metric_surface import METRIC_OBSERVED_PATCH, install_creator_metric_surface, prepare_metric_surface
    from asterion.owned.character_reconstruction_native import (metric_fit_program, metric_reconstruction_operation,
        portable_metric_frozen_program)
    from asterion.knowledge_providers import _validate_program

    profile, scope = setup_profile()
    enrollment = dict(profile["nativeMetricSurface"], canonicalForm="base")
    enrollment["poissonPolicy"].pop("maximumClosedHeldoutFirstHitSigma")
    scope.pop("targetCellSize")
    scope["observedPatch"] = dict(schema="asterion.character-observed-original-metric-patch/1",
        fittingOriginalRoot="fit-root", boundaryLoops=1, maximumPatchEdgeMetres=.1, maximumHeldoutRayErrorSigma=3.)
    roots = {"fit-root", "check-root"}
    prepared, _, _ = prepare_metric_surface(enrollment, "CH000123", "base", roots)
    request = prepared["body"]["request"]["components"][0]
    assert request["mode"] == "open-depth-patch" and request["retainObservedCharacterPatch"]
    assert request["topologySource"] == 0 and request["allowTriangularObservedCells"]
    assert request["keepIndependentlyObservedSubset"]
    assert "targetCellSize" not in request and "hiddenCompletions" not in request
    old_loops = scope["observedPatch"].pop("boundaryLoops")
    old_components = scope.pop("connectedComponents")
    auto, _, _ = prepare_metric_surface(enrollment, "CH000123", "base", roots)
    selected = auto["body"]["request"]["components"][0]
    assert selected["connectedComponents"] == 1 and selected["boundaryLoops"] is None
    scope["observedPatch"]["boundaryLoops"] = old_loops
    scope["connectedComponents"] = old_components

    direct = Enrollment()
    install_metric_surface(direct, profile, roots)
    assert "character.surface.infer-metric-solid" not in direct.programs
    direct_program = direct.programs["character.surface.infer-metric-observed-surface"]
    _validate_program(direct_program, set())
    creator = Enrollment()
    catalog = install_creator_metric_surface(creator, "creator/K01/source/", {"CH000123": enrollment}, roots)
    acquisition = creator.programs[catalog["CH000123"]["body"]["operation"]]
    values = list(walk(acquisition))
    assert "geometry.reconstruct-solid" in values and "/openDepthEvidence" in values
    assert "/components/0/surface/eachTriangleIndependentlyObserved" in values
    assert "not-constructed" in values
    for program in (metric_fit_program(), portable_metric_frozen_program(),
                    metric_reconstruction_operation("creator", {"character_metric": catalog}, {})):
        assert any(isinstance(v, list) and METRIC_OBSERVED_PATCH in v for v in walk(program)) or METRIC_OBSERVED_PATCH in list(walk(program))
    assert "/diagnostics/openDepthEvidence" in list(walk(portable_metric_frozen_program()))
    for key, value in (("fittingOriginalRoot", "check-root"), ("boundaryLoops", 0)):
        old = scope["observedPatch"][key]
        scope["observedPatch"][key] = value
        with pytest.raises(OwnedFault):
            prepare_metric_surface(enrollment, "CH000123", "base", roots)
        scope["observedPatch"][key] = old
    scope["rig"] = {"schema": "unproved-whole-body"}
    with pytest.raises(OwnedFault):
        install_creator_metric_surface(Enrollment(),"creator/K01/source/",{"CH000123":enrollment},roots)


def test_e09_observed_character_enrolls_complementary_fit_charts_without_a_forced_seam():
    from copy import deepcopy
    from asterion.knowledge_character_metric_surface import install_creator_metric_surface, prepare_metric_surface

    profile, scope = setup_profile()
    source = dict(profile["nativeMetricSurface"], canonicalForm="base", maximumEncodedBytesPerOperation=8192)
    scope.pop("connectedComponents")
    original = deepcopy(scope["originals"]["fit-root"])
    original.update(object="capture:second-direction", sha256="c"*64)
    scope["originals"]["fit-other"] = original
    scope["observedPatch"] = dict(schema="asterion.character-observed-original-metric-patch/1",
        fittingOriginalRoot="fit-root", complementaryFittingOriginalRoots=["fit-other"],
        maximumPatchEdgeMetres=.1, maximumHeldoutRayErrorSigma=3.)
    roots = set(scope["originals"])
    prepared, _, _ = prepare_metric_surface(source, "CH000123", "base", roots)
    request = prepared["body"]["request"]["components"][0]
    assert request["characterObservedChartSources"] == [0, 2]
    assert request["connectedComponents"] is None
    assembly = Enrollment()
    grants = install_creator_metric_surface(assembly, "creator/K01/source/", {"CH000123": source}, roots)
    assert len(grants["CH000123"]["body"]["roster"]) == 3
    assert "geometry.reconstruct-solid" in list(walk(assembly.programs[grants["CH000123"]["body"]["operation"]]))
    for invalid in (["check-root"], ["fit-root"], ["fit-other", "fit-other"]):
        scope["observedPatch"]["complementaryFittingOriginalRoots"] = invalid
        with pytest.raises(OwnedFault):
            prepare_metric_surface(source, "CH000123", "base", roots)


def test_measured_garment_does_not_depend_on_successful_body_rig_and_retains_separate_rest():
    from asterion.owned.creator_character_elements import measured_element_skin_function, portable_element_program
    from asterion.owned.motion_native import retained_character_element_functions

    producer = measured_element_skin_function([])
    reader = portable_element_program()
    receiver = retained_character_element_functions()["motion.resolve-character-supplement"]
    assert "unresolved-receiving-Character-rig-not-independently-supported" in list(walk(producer))
    assert "geometry.bind-character-element-rig" in list(walk(producer))
    terms=list(walk(reader))
    assert "/originalUnriggedRest/nativeDigest" in terms
    assert "/rigAcquisition/observedSurfaceScope/fullOriginalAvailable" in terms
    assert "K01-independent-isolated-element-rig-rest/v1" in terms
    assert "unresolved-insufficient-independent-element-surface-skin" in terms
    assert "3d-rest-original" in terms
    assert "3d-rest-original" in list(walk(receiver))
    assert "/originalElementPoseEvidence" in list(walk(receiver))
    assert "/receivingRigObservedSurfaceOnly" in list(walk(receiver))


def test_direct_character_nonmatching_reconstruction_preserves_the_signed_cohort():
    from asterion.knowledge_character_metric_surface import prepare_metric_surface
    profile,scope=setup_profile()
    source=profile["nativeMetricSurface"]
    source["maximumEncodedBytesPerOperation"]=6144
    scope["originals"]["fit-other"]={**scope["originals"]["fit-root"],"sha256":"9"*64,"object":"capture:fit-other"}
    overlap={"schema":"asterion.character-registered-open-overlap/1","gridSpacingMetres":.025,
        "maximumOverlapThicknessMetres":.004,"maximumGridNodes":64}
    patch={"schema":"asterion.character-observed-original-metric-patch/1","fittingOriginalRoot":"fit-root",
        "maximumPatchEdgeMetres":.2,"maximumHeldoutRayErrorSigma":3.,"complementaryFittingOriginalRoots":["fit-other"],
        "registeredOverlapRefinement":overlap}
    scope["observedPatch"]=patch
    roots={"fit-root","fit-other","check-root"}
    choices,_,_=prepare_metric_surface(source,"CH000123","base",roots)
    wire=choices["body"]["request"]["components"][0]
    assert wire["registeredCharacterOverlap"]==overlap
    assert {choices["body"]["originals"][n]["evidenceRoot"] for n in wire["characterObservedChartSources"]}=={"fit-root","fit-other"}
    folded={"schema":"asterion.character-registered-folded-overlap/1","maximumProofSteps":128,
        "maximumSourceFaces":64,"maximumCoordinatePresentationErrorMetres":1e-6}
    patch["registeredFoldedRefinement"]=folded
    with pytest.raises(OwnedFault,match="single exact refinement policy"):
        prepare_metric_surface(source,"CH000123","base",roots)
    del patch["registeredOverlapRefinement"]
    choices,_,_=prepare_metric_surface(source,"CH000123","base",roots)
    wire=choices["body"]["request"]["components"][0]
    assert wire["registeredCharacterFold"]==folded
    del patch["registeredFoldedRefinement"]
    patch["registeredOverlapRefinement"]=overlap
    patch["fittingViewFusion"]={"maximumReprojectionPixels":1.,"maximumDisagreementSigma":2.,"minimumAdditionalFittingViews":1}
    with pytest.raises(OwnedFault,match="bounded registered overlap"):
        prepare_metric_surface(source,"CH000123","base",roots)
    del patch["fittingViewFusion"]
    patch["complementaryFittingOriginalRoots"]=["check-root"]
    with pytest.raises(OwnedFault,match="another distinct enrolled fitting original"):
        prepare_metric_surface(source,"CH000123","base",roots)

def test_measured_curvature_hypotheses_need_a_disjoint_selection_original_and_no_authored_offsets():
    from asterion.knowledge_character_metric_surface import prepare_metric_hidden_completions

    originals=[{"evidenceRoot":"left-fit","role":"fit"},{"evidenceRoot":"right-fit","role":"fit"},
        {"evidenceRoot":"withheld-base","role":"heldout"},{"evidenceRoot":"selector","role":"heldout"}]
    profile={"schema":"asterion.character-hidden-metric-measured-curvature-families/1","centreMetres":[0.5,0.5,0.65],
        "fullOffsetRadiusMetres":0.1,"fixedRimRadiusMetres":0.3,"maximumDisplacementMetres":0.05,
        "minimumFitSamples":8,"maximumFitSamples":128,"maximumFitResidualMetres":0.002,
        "minimumNormalCosine":0.8,"minimumPivotRatio":1e-9,"selectionOriginalRoots":["selector"]}
    wire=prepare_metric_hidden_completions(profile,originals,[0.,0.,0.],1.,64)
    assert wire["schema"]=="asterion.hidden-solid-measured-curvature-families/1"
    assert wire["selectionDepthSources"]==[3] and "alternatives" not in wire
    with pytest.raises(OwnedFault,match="disjoint independent selecting originals"):
        prepare_metric_hidden_completions({**profile,"selectionOriginalRoots":[]},originals,[0.,0.,0.],1.,64)
    with pytest.raises(OwnedFault,match="held-out originals"):
        prepare_metric_hidden_completions({**profile,"selectionOriginalRoots":["left-fit"]},originals,[0.,0.,0.],1.,64)

def test_noisy_original_frame_enrollment_needs_complete_fit_search_and_disjoint_heldout_world():
    from asterion.owned.geometry_depth_frame_native import validate_frame_registration

    digest="b"*64
    def capture(root,pin):
        return {"namespace":"world","revision":"exact","object":"world:"+root,
            "sourceMediaSha256":pin*64,"registeredStateSha256":"a"*64}
    robust={"schema":"asterion.measured-proper-rigid-registration-consensus/1",
        "minimumInliers":4,"maximumRejectedFitAnchors":1,"minimumConsensusMargin":1,"maximumHypotheses":10,
        "maximumConsensusResidualMetres":.004,"maximumEquivalentActionMetres":.001}
    registration={"schema":"asterion.depth-rigid-original-frame-registration/1","depthOriginalSha256":digest,
        "localFrame":"depth-local","targetFrame":"world","maximumCalibrationLandmarks":8,
        "worldCaptures":{"fit-original":capture("fit-original","c"),"heldout-original":capture("heldout-original","d")},
        "landmarks":[dict(pixel=[i,0],role="fit" if i<5 else "heldout",
            evidence="fit-original" if i<5 else "heldout-original",landmark=str(i)) for i in range(8)],
        "alignmentPolicy":{"schema":"asterion.character-proper-rigid-differential-registration/1",
            "maximumFitErrorMetres":.008,"robustOriginalConsensus":robust}}
    roots=set(registration["worldCaptures"])
    validate_frame_registration(registration,digest,"world",roots,lambda v:isinstance(v,str) and bool(v))
    robust["maximumHypotheses"]=9
    with pytest.raises(OwnedFault,match="complete bounded fit consensus"):
        validate_frame_registration(registration,digest,"world",roots,lambda v:isinstance(v,str) and bool(v))

@pytest.mark.parametrize("prior_free",[False,True])
def test_native_automatic_metric_frame_keeps_calibration_only_originals_out_of_surface_sources(prior_free):
    from asterion.knowledge_character_metric_surface import creator_metric_roster,metric_enrollment_occupied,prepare_metric_surface
    from asterion.knowledge_providers import _validate_program

    profile,scope=setup_profile()
    source=profile["nativeMetricSurface"]
    source["maximumEncodedBytesPerOperation"]=8192
    source["poissonPolicy"]["maximumDepthPixels"]=4096
    def original(name,role,pin):
        return {"namespace":"world","revision":"exact","object":"world:"+name,"role":role,"sha256":pin*64,"encodedBytes":2048}
    scope["originals"]["fit-root"]["frameRegistration"]={
        "schema":"asterion.depth-rigid-original-feature-registration/1","depthOriginalSha256":"a"*64,
        "localFrame":"sensor-local","targetFrame":"registered","worldDepthOriginals":{
            "world-fit":original("fit","fit","c"),"world-check":original("check","heldout","d")},
        "seedMotion":{"rotation":[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],"translationMetres":[0.,0.,0.]},
        "maximumLandmarkAxialSigmaMetres":.001,"maximumHeldoutReprojectionPixels":.01,
        "maximumHeldoutDepthResidualMetres":.01,"maximumCalibrationLandmarks":12,
        "matchingPolicy":{"maximumDepthPixels":1024,"maximumFeaturesPerOriginal":24,"featureTilePixels":4,
            "maximumFitMatches":6,"maximumHeldoutMatches":4,"maximumPairComparisons":1024,
            "maximumSeedDistanceMetres":.03,"maximumSignatureErrorPerMetre":.2,"minimumCurvaturePerMetre":.01,
            "minimumNormalCosine":.95,"maximumMutualMatchRatio":.8},
        "alignmentPolicy":{"schema":"asterion.character-proper-rigid-differential-registration/1",
            "minimumIndependentAlignmentChecks":3,"maximumFitErrorMetres":.004,"robustOriginalConsensus":{
                "schema":"asterion.measured-proper-rigid-registration-consensus/1",
                "minimumInliers":4,"maximumHypotheses":20,"maximumRejectedFitAnchors":2,"minimumConsensusMargin":1,
                "maximumConsensusResidualMetres":.002,"maximumEquivalentActionMetres":.001}}}
    roots={"fit-root","check-root","world-fit","world-check"}
    registration=scope["originals"]["fit-root"]["frameRegistration"]
    if prior_free:
        seed=registration.pop("seedMotion")
        registration["invariantSearch"]={"maximumInvariantComparisons":20_000,"maximumPoseHypotheses":500,
            "minimumBasisLengthMetres":.08,"maximumBasisLengthErrorMetres":.004,
            "maximumBasisNormalInvariantError":.1,"minimumBasisNormalSine":.5}
        registration["seedMotion"]=seed
        with pytest.raises(OwnedFault,match="exactly one signed search mode"):
            prepare_metric_surface(source,"CH000123","base",roots)
        del registration["seedMotion"]
    prepared,_,_=prepare_metric_surface(source,"CH000123","base",roots)
    row=prepared["body"]
    assert row["request"]["components"][0]["depthSources"]==[0,1]
    assert set(row["calibrationOriginals"])=={"world-fit","world-check"}
    roster,_=creator_metric_roster(row)
    assert len(roster)==4
    assert {"fit-root","check-root","world-fit","world-check","c"*64,"d"*64}<=metric_enrollment_occupied(row,roster)
    assembly=Enrollment()
    install_metric_surface(assembly,profile,roots)
    program=assembly.programs["character.surface.infer-metric-solid"]
    _validate_program(program,set())
    values=list(walk(program))
    assert any(isinstance(v,dict) and v.get("op")=="record" and "automaticWorldOriginals" in v.get("fields",{}) for v in values)
    assert "character.metric-raw-original" in values
    assert "/calibrationOriginals" in values
    source["maximumEncodedBytesPerOperation"]=8191
    with pytest.raises(OwnedFault,match="complete original resource admission"):
        prepare_metric_surface(source,"CH000123","base",roots)

def test_ordinary_open_character_fits_independent_diffuse_using_existing_native_kernel():
    from asterion.knowledge_providers import _validate_program

    profile,scope,authorized=measured_rig_profile()
    source=profile["nativeMetricSurface"]
    scope["observedPatch"]={"schema":"asterion.character-observed-original-metric-patch/1",
        "fittingOriginalRoot":"fit-root","maximumPatchEdgeMetres":.1,"maximumHeldoutRayErrorSigma":3.}
    source["retained"]={"body":{"schema":"asterion.character-retained-metric-surface/1",
        "evidenceRoot":"source-geometry","candidateDigest":"8"*64,
        "candidate":{"namespace":"retained","revision":"exact","object":"retained:source"}}}
    authorized.update(("source-geometry","field"))
    def resource(name):
        return {"namespace":"color-camera","revision":"exact","object":"color-camera:"+name}
    images=[]
    for i,role in enumerate(("fit","fit","heldout")):
        name=f"original-color-depth-{i}"
        capture={"evidenceRoot":name,"partition":role,"witness":resource(name)}
        authorized.add(name)
        for channel,label in enumerate(("depth","color")):
            root=f"{name}-{label}";authorized.add(root)
            capture[label]={"sourceRoot":root,"encodedBytes":8,"sha256":format(20+i*2+channel,"064x"),
                "handle":resource(root)}
        images.append(capture)
    scope["appearance"]={"schema":"asterion.character-direct-measured-bare-body-appearance-policy/1",
        "minimumDepth":.001,"fitFieldEvidenceRoot":"field","calibrationSha256":"f"*64,
        "maximumPixelsPerView":32,"maximumAggregatePixels":96,"maximumAggregateEncodedBytes":48,
        "coverageSubdivisions":2,"minimumSamplesPerCell":1,
        "maximumSharedEdgeChannelDifference":.02,"maximumRegistrationErrorMetres":.002,"maximumDepthIntervalMetres":.005,
        "maximumPixelLocalizationError":.1,"maximumCalibratedChannelUncertainty":.003,
        "texture":{"degree":2,"maximumControlPoints":6,"maximumSamples":24,"minimumFitViews":2,"minimumHeldoutViews":1,
            "minimumPixelsPerFacePerView":6,"minimumRelativePivot":1e-8,"maximumFitChannelError":.02,"maximumHeldoutChannelError":.02},
        "captures":images}
    assembly=Enrollment()
    install_metric_surface(assembly,profile,authorized)
    compiled=assembly.programs["character.surface.measure-retained-metric-diffuse"]
    _validate_program(compiled,set())
    values=list(walk(compiled))
    assert "character.surface.read-metric-observed-surface" in values
    assert "read_animation_original" in compiled["functions"]
    assert any(node.get("op")=="record" and "disjointFromRigCaptures" in node.get("fields",{}) for node in values if isinstance(node,dict))
    assert any(node.get("op")=="geometry.measure-character-metric-appearance" for node in values if isinstance(node,dict))
    assert "admit-all-original-hidden-patch-raster-pixels-before-reads" in values
    images[0]["color"]["handle"]=scope["rig"]["rig"]["witness"]
    with pytest.raises(OwnedFault,match="distinct original handles"):
        install_metric_surface(Enrollment(),profile,authorized)
