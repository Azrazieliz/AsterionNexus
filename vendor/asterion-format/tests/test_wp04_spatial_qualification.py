"""Future real native independent G06 enrollment source contracts."""
import pytest

from asterion.owned.native_experiments import exact_pointer
from asterion.owned.checkpoint19_worked_fixtures import numerical_references
from asterion.owned.contracts import OwnedFault
from asterion.owned.wp04_spatial_qualification import compile_spatial_qualification


def _obs(name):
    return {"observedStep":name,"pointer":"/result"}


def _query():
    return [{"request":{"method":"nativeQuery","operation":"get"}}]


def _invoke(name,**args):
    return [{"request":{"method":"nativeInvoke","operation":name,"inputs":args}}]


def _d09_case():
    stages=dict(depth=_query(),construct=_invoke("geometry.construct"),
                adverse=[{**_invoke("geometry.construct")[0],"expectedError":"E_EVIDENCE"}],
                reconstruct=_invoke("geometry.reconstruct",original=_obs("depth")))
    exports={name:dict(pointer="/result/glb") for name in ("constructed-glb","reconstructed-glb")}
    default=dict(mediaTypes=["model/gltf-binary"],maximumBytes=8<<20,maximumNodes=32,maximumVertices=1024,
                 maximumTriangles=2048,maximumPoses=2,maximumTexturePixels=128,includeGeometry=True,
                 uvGeometrySets=["TEXCOORD_0"])
    readers={name:{**default,"poses":[{}]} for name in exports}
    readers["reconstructed-glb"]["poses"]=[{},{"overrides":{"1":{"rotation":[0.,0.,.7071068,.7071068]}}}]
    truth=dict(wp04Geometry={"hinge":{"maximumDecodedPoseErrorMetres":1e-5,"minimumRealPinMovementMetres":.001}},
               wp04DepthReconstruction={"captures":[{"role":"heldout","sha256":"a"*64},
                                                   {"role":"fit","sha256":"b"*64}]},
               wp04HiddenDepthAlternatives={},wp04FEMFieldCrossing={},wp04D09BracketAdverse={},
               wp04SurfaceTopology={"constructed-glb":[{"uvSet":"TEXCOORD_0","eulerCharacteristic":0,
                    "uvSeams":[{"edgeCount":4}],
                    "thinSheet":{"maximumThicknessMetres":.001,"minimumProjectedAreaMetresSquared":.01}}]})
    return dict(stages=stages,exports=exports,readers=readers,truth=truth,
                equation_tolerances={key:.000001 for key in numerical_references("D09")},
                owner_policy={},max_input_bytes=32<<20)


def _d15_case():
    stages={"evidence":_query(),"reconstruct-motion":_invoke("creator.reconstruct-motion",original=_obs("evidence")),
            "sample-motion":_invoke("motion.sample-fields",fitted=_obs("reconstruct-motion")),
            "receiver":_query(),"retarget-motion":_invoke("motion.sample-fields",
                                                         sample=_obs("sample-motion"),receiver=_obs("receiver"))}
    truth={"wp04MotionAcquisition":{
        "fitViews":[{"sha256":"a"*64},{"sha256":"b"*64}],"heldoutViews":[{"sha256":"c"*64},{"sha256":"d"*64}],
        "maximumAngleError":.004,"maximumVelocityError":.005}}
    return dict(stages=stages,exports={},readers={},truth=truth,
                equation_tolerances={key:.000001 for key in numerical_references("D15")},
                owner_policy={},max_input_bytes=32<<20)


def test_d09_native_gate_binds_real_pose_uv_and_heldout_originals():
    enrollment=compile_spatial_qualification("D09",**_d09_case())
    specs={row["specification"]["metric"]:row["specification"] for row in enrollment["independent_measurements"]}
    assert len(specs)==8
    for row in enrollment["independent_measurements"]:
        spec=row["specification"]
        branch=exact_pointer(enrollment["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(branch,check["truth"]) is not None
    assert enrollment["truth"]["wp04SpatialAdmission"]["heldoutOriginals"]==["a"*64]
    assert specs["G06/D09/held_out_views"]["checks"][1]["actual"].endswith("/independentlyVerifiedHeldoutOriginals")
    assert any("actualThicknessMetres" in p["actual"] for p in specs["G06/D09/thin_surfaces"]["checks"])
    case=_d09_case()
    case["readers"]["constructed-glb"]["uvGeometrySets"]=[]
    with pytest.raises(OwnedFault,match="actual comparison UV coords"):
        compile_spatial_qualification("D09",**case)


def test_d15_native_gate_has_no_source_reuse_or_unearned_complete_k06_scope():
    enrollment=compile_spatial_qualification("D15",**_d15_case())
    assert len(enrollment["independent_measurements"])==5
    for row in enrollment["independent_measurements"]:
        spec=row["specification"]
        branch=exact_pointer(enrollment["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(branch,check["truth"]) is not None
    gates=[row["specification"] for row in enrollment["independent_measurements"]
           if row["specification"]["metric"]=="G06/D15/new_rig_motion"]
    assert gates[0]["checks"][1]["truth"]=="/heldout"
    case=_d15_case()
    case["truth"]["wp04MotionAcquisition"]["heldoutViews"][0]["sha256"]="a"*64
    with pytest.raises(OwnedFault,match="independently withheld"):
        compile_spatial_qualification("D15",**case)


def test_normal_d15_rejects_generic_and_partial_trials_but_keeps_partial_authoring():
    from asterion.owned.checkpoint19_wp04_scenarios import validate_worked_request

    frozen={"fixtures":["D15"],"profile":"K06","gate":"G06","observables":["new_rig_motion","playback"]}
    with pytest.raises(OwnedFault,match="generic or partial trial"):
        validate_worked_request({"experiments":{"candidate":{}}},frozen,truth={})
    partial=compile_spatial_qualification("D15",**_d15_case())
    with pytest.raises(OwnedFault,match="prepared enrollment"):
        validate_worked_request(partial["request"],frozen,truth=partial["truth"])


def test_d15_sketch_cannot_seal_a_preexisting_file_as_a_prepared_actual_candidate():
    from asterion.owned.contracts import Budget
    from asterion.owned.wp04_spatial_qualification import seal_spatial_task
    sketch=compile_spatial_qualification("D15",**_d15_case())
    with pytest.raises(OwnedFault,match="preexisting substitute K06"):
        seal_spatial_task(sketch,identity="d15",evidence="original",independent_group="held-out",
            stratum="stereo-hinge",annex_clauses=(),instruments={},budget=Budget(1<<20,1000,0))


def test_d15_exact_e09_fit_replay_cannot_substitute_a_signed_k06():
    from asterion.owned.contracts import Budget
    from asterion.owned.native_evaluation import observed_fingerprint
    from asterion.owned.wp04_d15_candidate import observe_prepared_d15
    fit={"nativeScalarCurve":[0,.1]}
    budget=Budget(1<<20,10000,0)
    pin=dict(namespace="private-K06",revision="a"*64,object="profile-object",manifestChunk="b"*64,
             closureDigest="c"*64,creatorNamespace="actual-E09",creatorRevision="d"*64,
             fitOperation="reconstruct/native/K06/fixture",fitMechanism="exact-owned-fit",
             fitEnvelopeDigest=observed_fingerprint(fit,budget),
             fitRoots=["1"*64,"2"*64],selectionRoots=["3"*64,"4"*64],heldoutRoots=["5"*64,"6"*64])
    stage={"namespace":pin["namespace"],"revision":pin["revision"],"signedManifestChunk":pin["manifestChunk"],
           "closureDigest":pin["closureDigest"],"materialized":True}
    native={"executionScope":{"schema":"asterion.wp04.d15-clean-portable-motion/1"},
            "receiversBefore":{"motion":{"requiredManifestProfiles":[{"profile":"K06"}]},
                               "receiver":{"requiredManifestProfiles":[{"profile":"E04"}]}},
            "steps":{"d15-retire-creator":{"observation":{"operation":"closed_creator_before_ordinary_reuse"},
                                             "result":{"revision":pin["creatorRevision"]}},
                     "d15-prepared-motion":{"observation":{"operation":"independent_closure_read"},"result":stage},
                     "reconstruct-motion":{"observation":{"operation":"nativeInvoke"},"result":{
                         "namespace":pin["creatorNamespace"],"revision":pin["creatorRevision"],"mechanism":pin["fitMechanism"]}}}}
    sampled={key:pin[key] for key in ("namespace","revision","object")}
    assert observe_prepared_d15(native,fit,sampled,pin,budget)["actualCandidateManifest"]=="b"*64
    with pytest.raises(OwnedFault,match="Creator retirement"):
        observe_prepared_d15({**native,"executionScope":{}},fit,sampled,pin,budget)
    with pytest.raises(OwnedFault,match="requires Creator"):
        observe_prepared_d15({**native,"receiversBefore":{**native["receiversBefore"],"motion":{"requiredManifestProfiles":[{"profile":"E09"}]}}},fit,sampled,pin,budget)
    with pytest.raises(OwnedFault,match="differs from the enrolled"):
        observe_prepared_d15(native,fit,{**sampled,"revision":"e"*64},pin,budget)
    with pytest.raises(OwnedFault,match="exact native E09 fit"):
        observe_prepared_d15(native,{"nativeScalarCurve":[0,.05]},sampled,pin,budget)
