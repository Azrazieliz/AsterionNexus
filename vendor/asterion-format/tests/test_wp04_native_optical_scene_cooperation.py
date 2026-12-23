"""Future WP04 native-only optical admission beside unchanged interchange."""

import pytest


def _walk(value):
    if isinstance(value,dict):
        yield value
        for child in value.values():
            yield from _walk(child)
    elif isinstance(value,list):
        for child in value:
            yield from _walk(child)


def test_native_optical_receiver_keeps_legacy_route_and_rechecks_actual_observed_scope():
    from asterion.owned.spatial_retained_scene_native import environment_function, slot, source_functions

    old=source_functions()
    admitted=source_functions(allow_native_optical=True)
    assert "nativeOnlyMeasuredOptics" not in slot()
    assert slot(allow_native_optical=True)["nativeOnlyMeasuredOptics"] is True
    assert "retained-scene.optional-field" not in old
    assert "retained-scene.optional-field" in admitted
    for name in ("retained-scene.read","retained-scene.renew"):
        nodes=list(_walk(admitted[name]["body"]))
        assert any(n.get("value")=="verified-structure" for n in nodes)
        assert any(n.get("value")=="/payload/asset/extras/asterionMeasuredAbsorption" for n in nodes)
        assert any(n.get("domain")=="E03-to-E04-native-measured-optical-scope/v1" for n in nodes)
    assert any(n.get("path")=="/nativeMeasuredOpticalScope" for n in _walk(environment_function()["body"]))



def test_homogeneous_receiver_requires_replayed_originals_and_calibrated_boundary():
    from asterion.owned.spatial_retained_scene_native import source_functions

    offered=source_functions(allow_native_optical=True)
    for name in ("retained-scene.read","retained-scene.renew"):
        nodes=list(_walk(offered[name]["body"]))
        for literal in ("asterion.e03-native-saved-optical-closure/1",
                        "isolated-reopened-native-homogeneous-original-radiometry",
                        "reopened-native-structure-and-original-radiance"):
            assert any(n.get("value")==literal for n in nodes)
        for path in ("/fitOriginalsReopened","/heldoutOriginalsReopened",
                     "/originalRendererPathsReopened","/actualWorldBoundarySha256",
                     "/retainedOriginals","/fitOriginals","/heldoutOriginals"):
            assert any(n.get("path")==path for n in nodes)
        # A legacy structure-only Save cannot satisfy the new optical offer.
        assert not any(n.get("value")=="isolated-resource-free-native-mesh-readback" for n in nodes)


def test_only_opted_in_retained_scene_catalogue_discovers_native_measured_choices():
    from asterion.owned.spatial_retained_scene_native import source_functions

    ordinary=source_functions()
    opted=source_functions(allow_native_optical=True)
    discover=lambda f:list(_walk(f["retained-scene.find-catalogue"]["body"]))
    for functions in (ordinary,opted):
        assert any(n.get("literal")=="owned:E03-editable-scene-reference" for n in discover(functions))
        assert any(n.get("path")=="/payload/construction" for n in discover(functions))
        assert any(n.get("name")=="retained-scene.verify-offer" for n in _walk(functions["retained-scene.read"]["body"]))
    assert not any(n.get("literal")=="native-inspectable-dielectric-slab" for n in discover(ordinary))
    assert any(n.get("literal")=="native-inspectable-dielectric-slab" for n in discover(opted))
    assert not any(n.get("literal")=="native-inspectable-participating-medium" for n in discover(ordinary))
    assert any(n.get("literal")=="native-inspectable-participating-medium" for n in discover(opted))


def test_mirror_receiver_requires_independent_saved_native_radiance_but_never_glb():
    from asterion.owned.spatial_retained_scene_native import source_functions

    admitted=source_functions(allow_native_optical=True)
    for name in ("retained-scene.read","retained-scene.renew"):
        nodes=list(_walk(admitted[name]["body"]))
        for literal in ("asterion.e03-native-saved-ideal-mirror/1",
                        "/payload/asset/extras/asterionMeasuredIdealMirror","/payload/nativeSaveVerification",
                        "isolated-reopened-native-delta-reflection","not-claimed-for-native-delta-reflection"):
            assert any(n.get("value")==literal for n in nodes)
        assert any(n.get("path")=="/heldoutOriginalsReopened" for n in nodes)
        assert any(n.get("domain")=="E03-to-E04-native-measured-mirror-scope/v1" for n in nodes)


def test_world_tangent_conductor_is_a_distinct_native_only_cooperation_scope():
    from asterion.owned.spatial_retained_scene_native import source_functions

    offered=source_functions(allow_native_optical=True)
    for name in ("retained-scene.read","retained-scene.renew"):
        nodes=list(_walk(offered[name]["body"]))
        for literal in ("asterion.e03-native-saved-uv-conductor/1","/payload/asset/extras/asterionMeasuredDirectionalConductor",
                        "isolated-resource-free-native-conductor-view-replay","not-claimed-for-native-uv-conductor-law"):
            assert any(n.get("value")==literal for n in nodes)
        assert any(n.get("path")=="/actualUvTangentWorld" for n in nodes)
        assert any(n.get("domain")=="E03-to-E04-native-measured-conductor-scope/v1" for n in nodes)


@pytest.mark.parametrize("optic", ["mirror","dielectric","scattering"])
def test_future_signed_e04_renders_actual_optical_rays_from_saved_e03(optic):
    """Requires separately signed saved E03, receiver, original pixels and optical clip grant."""
    from hashlib import sha256
    from io import BytesIO
    import json
    import os
    from pathlib import Path
    import shutil
    import tempfile

    from PIL import Image

    from asterion.native_host import NativeLibrary
    from asterion.owned.contracts import OwnedFault
    from asterion.store import Fault

    path=os.environ.get("ASTERION_WP04_"+optic.upper()+"_E04_REUSE_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll exact signed E03 native optics, signed E04 receiver and separately metered pixels.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.e04-saved-native-"+optic+"/1"
    field,saved_kind,reason,raster_witness,meter_witness,observed_role={
        "mirror":("IdealMirror","ideal-mirror","delta-reflection","authoredNativeGeometricMirror",
                  "tracedRays","reflectedEnvironment"),
        "dielectric":("DielectricSlab","parallel-dielectric-slab","angular-dielectric-transmission",
                      "authoredNativeParallelDielectricSlabTransmission","actualParallelDielectricSlabCrossings","throughDielectric"),
        "scattering":("Scattering","participating-medium","participating-medium-source-radiance",
                      "authoredNativeParticipatingMedia","evaluatedNativeSingleScatterSites","inScatteredVolume"),
    }[optic]
    proof_field="measuredNative"+field
    extra_field="asterionMeasured"+field
    saved_schema="asterion.e03-native-saved-"+saved_kind+"/1"
    reason="not-claimed-for-native-"+reason
    assert {"product_execution","private_fixture_construction","independent_evaluation"}<=set(case["phaseGrants"])
    source,receiver,evaluator=(case[k] for k in ("source","receiver","evaluator"))
    assert len({source["namespace"],receiver["namespace"],evaluator["namespace"]})==3 and receiver["opening"].get("edit") is True
    assert not (source.get("opening",{}).get("dependencies") or receiver["opening"].get("dependencies"))
    source_id=source["construction"]
    assert source_id.startswith(source["namespace"]+":") and source["revision"]==case["attachment"]["revision"]
    assert case["attachment"]["method"]=="clipAttach" and case["attachment"]["namespace"]==source["namespace"]
    source_fields={"/type","/payload/asset","/payload/exportVerification/state","/payload/surfaceProducer",
                   "/payload/nativeSaveVerification","/payload/"+proof_field,
                   "/payload/asset/extras/"+extra_field,"/payload/conventionalExport/state","/payload/conventionalExport/reason"}
    policy=case["attachment"]["policy"]
    active,=(row["lease"] for row in policy["leases"] if row["lease"]["id"]==policy["activeLease"])
    assert set(active["operations"])=={"invoke","query"} and not active["effects"] and not active["delegate"]
    assert active["caller"]==receiver["namespace"]
    assert {row["path"] for row in active["selectors"] if row["object"]==source_id}==source_fields
    assert all(row["object"] in (source_id,source["catalogue"]) for row in active["selectors"])
    assert {row["path"] for row in active["selectors"] if row["object"]==source["catalogue"]}=={""}
    library=NativeLibrary(case["nativeLibrary"])
    with library.open(source["path"],**{**source["opening"],"edit":False,"compute":False,"revision":source["revision"]}) as original:
        read=original.request({"method":"nativeQuery","kind":"objects","operation":"get","id":source_id})
        retained,=(r["payload"] for r in read["records"])
        assert retained["nativeSaveVerification"]["schema"]==saved_schema
        assert retained["conventionalExport"]=={"state":"unavailable","reason":reason}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="native-E04-optical-") as directory:
        private=Path(directory)/"animation.asterion"
        shutil.copyfile(receiver["path"],private)
        deps=[{"path":entry["path"],"revision":entry["revision"]} for entry in (source,evaluator)]
        journal=Path(directory)/"independent-mirror-conformance";journal.mkdir(mode=0o700)
        with library.open(private,**{**receiver["opening"],"revision":receiver["revision"],"dependencies":deps}) as session:
            attached=session.request(case["attachment"])
            assert attached["namespace"]==source["namespace"] and attached["revision"]==source["revision"]
            form={"method":"derivativeAction","operation":"prepare","object":case["ordinaryE04Card"],"action":"produce",
                  "namespace":receiver["namespace"],"revision":receiver["revision"]}
            bind=case["conformance"]
            assert bind["method"]=="nativeConformance" and bind["operation"]=="evaluate"
            assert all(bind["evaluator"][k]==evaluator[k] for k in ("namespace","revision"))
            conformance=session.request({**bind,"journal":str(journal),"object":form["object"],"slot":"retainedSceneSource","attach":True,
                "source":{**{k:attached[k] for k in ("namespace","revision","lease","lease_epoch","generation")},
                          "operation":"inspect/native-retained-scene"}})
            assert conformance["complete"] is True and conformance["receiverParametersModified"] is False
            prompt=session.request(form)["actionPrompt"]
            slot,=(s for s in prompt["cooperationSlots"] if s["id"]=="retainedSceneSource")
            offer,=(v for v in slot["offers"] if v["namespace"]==source["namespace"] and v["revision"]==source["revision"])
            assert offer["binding"]==conformance["usableBinding"]
            assert {row["object"] for row in offer["retainedSceneOptions"]}=={source_id}
            handle={k:offer[k] for k in ("namespace","revision","lease","lease_epoch","generation","operation","binding")}
            inputs=case["inputs"]
            assert not set(inputs)&{"nativeScene","nativeCharacterScene","nativeEditableCharacterScene",
                                   "retainedSceneSource","retainedSceneObject","nativeInputs"}
            request={**form,"operation":"invoke","inputs":{**inputs,"outputFormat":"apng",
                "retainedSceneSource":handle,"retainedSceneObject":source_id}}
            result=session.request(request)
            read=session.request({"method":"nativeQuery","kind":"objects","operation":"get","id":result["construction"]})
            product,=(r["payload"] for r in read["records"])
            scope=product["retainedE03Scene"]
            assert scope["object"]==source_id and scope["revision"]==source["revision"] and len(scope["nativeMeasuredOpticalScope"])==64
            assert product["scene"]["extras"][extra_field]==retained[proof_field]
            assert product["alternateExportStatus"]["glb"]["state"]=="unavailable"
            frames=product["renderMetadata"]
            assert len(frames)>=2 and all(r[raster_witness] is True for r in frames)
            assert sum(r["nativeLightTransportReceipt"][meter_witness] for r in frames)>0
            exported=session.request({"method":"nativeExport","object":result["outputs"][0]["object"],"format":"apng"})
            size=exported["size"]
            assert 0<size<=case["maximumPlaybackBytes"] and exported["mime"]=="image/apng"
            raw=b"".join(session.stream(exported["resource"],receiver["revision"],0,size))
            assert len(raw)==size and sha256(raw).hexdigest()==exported["sha256"]
            with Image.open(BytesIO(raw)) as decoded:
                assert decoded.n_frames==len(frames) and decoded.width*decoded.height<=case["maximumFramePixels"]
                observations=case["independentPlaybackPixels"]
                assert len({row["frame"] for row in observations})>=2
                assert {row["role"] for row in observations}>={observed_role,"unobstructed"}
                for row in observations:
                    decoded.seek(row["frame"])
                    rgba=decoded.convert("RGBA").getpixel(tuple(row["pixel"]))
                    assert len(row["rgbaIntervals"])==4
                    assert all(lo<=value<=hi for value,(lo,hi) in zip(rgba,row["rgbaIntervals"],strict=True))
            automatic=session.request({**request,"inputs":{**request["inputs"],"retainedSceneObject":""}})
            reread=session.request({"method":"nativeQuery","kind":"objects","operation":"get","id":automatic["construction"]})
            autodiscovered,=(r["payload"] for r in reread["records"])
            assert autodiscovered["retainedE03Scene"]==scope
            assert autodiscovered["scene"]==product["scene"]
            auto_export=session.request({"method":"nativeExport","object":automatic["outputs"][0]["object"],"format":"apng"})
            assert auto_export["sha256"]==exported["sha256"]
            session.request({"method":"clipDetach","namespace":source["namespace"],"revision":source["revision"]})
            with pytest.raises(Fault):
                session.request(request)
