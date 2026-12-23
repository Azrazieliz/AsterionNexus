"""Future fresh-session acceptance for owner-confirmed native optical closure."""
from hashlib import sha256
import json
from io import BytesIO
import os
from pathlib import Path
import shutil
import tempfile

import pytest
from PIL import Image

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_package import IndependentPackageReader, Limits
from asterion.store import Fault


@pytest.mark.parametrize("optic",["absorption","conductor","mirror","dielectric"])
def test_future_measured_native_optic_owner_save_reopens_without_glb_or_source_session(optic):
    conductor,mirror,dielectric=optic=="conductor",optic=="mirror",optic=="dielectric"
    variable = "ASTERION_WP04_MEASURED_NATIVE_E03"+("_"+optic.upper() if optic!="absorption" else "")+"_SAVE_CASE"
    location = os.environ.get(variable)
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Enroll signed E03 and separate original fit/held-out optical calibrations.")
    case = json.loads(Path(location).read_text(encoding="utf-8"))
    schema = "asterion.wp04.measured-native-e03"+("-"+optic if optic!="absorption" else "")+"-save-case/1"
    assert case["schema"] == schema
    assert {"product_execution", "independent_evaluation", "private_fixture_construction"} <= set(case["phaseGrants"])
    assert 0 < case["viewport"][0] * case["viewport"][1] <= 512 * 512
    library = NativeLibrary(case["nativeLibrary"])
    budget = Budget(**case["observationBudget"])
    opened = case["openOptions"]
    source = Path(case["source"])
    assert 0 < source.stat().st_size <= case["maximumClosureBytes"]

    def get(session, identity):
        result = session.request({"method": "nativeQuery", "operation": "get", "kind": "objects", "id": identity})
        assert result["complete"]
        return result["records"]

    def observe(session, object_id, revision):
        scene = session.request({"method": "sceneDescribe", "object": object_id})
        preview = ("measuredNativeConductorPreview" if conductor else "measuredNativeMirrorPreview" if mirror
                   else "measuredNativeDielectricSlabPreview" if dielectric else "measuredNativeVolumePreview")
        if dielectric:
            assert scene[preview]["directionalShadow"]["allowDielectricSlabTransmission"] is True
        elif mirror:
            assert scene[preview]["directionalShadow"]["allowIdealMirrorTransport"] is True
        elif conductor:
            assert scene[preview]["directionalShadow"]["roughReflectionSamples"] > 0
        else:
            assert scene[preview]["directionalShadow"]["attenuateCameraBackground"] is True
        # This production API actually renders the selected owned object. The
        # same authorized capture-facing view is compared after the old cache,
        # original-source grants and writable package session have all gone.
        view = {**case["captureFacingView"], "object": object_id, "revision": revision}
        image = session.frame(*case["viewport"], view)
        # Independently prescribed image positions stop an unchanged blank or
        # opaque frame from satisfying fresh-session parity by itself.
        witnesses = case["independentRgbaIntervals"]
        assert len(witnesses) >= 2
        material_witness = ("reflectedEnvironment" if mirror else "reflectingCoupon" if conductor else
                            "throughDielectric" if dielectric else "throughShell")
        assert {w["role"] for w in witnesses} >= {material_witness, "unobstructed"}
        with Image.open(BytesIO(image)) as opened_image:
            for witness in witnesses:
                observed = opened_image.getpixel(tuple(witness["pixel"]))
                assert len(observed) == len(witness["closedRanges"]) == 4
                assert all(low <= sample <= high for sample, (low, high) in zip(observed, witness["closedRanges"]))
        return scene[preview], sha256(image).hexdigest()

    with tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="private-native-optical-save-") as stage:
        private = Path(stage) / "measured.asterion"
        shutil.copyfile(source, private)
        current = case["revision"]
        with library.open(private, **{**opened, "revision": current}) as session:
            for request in case["approvedClipRequests"]:
                session.request(request)
            produced = session.request({"method": "derivativeAction", "operation": "invoke", "action": "produce",
                                        "object": case["ordinaryMeasuredE03Card"], "inputs": case["nativeActionInputs"]})
            offer = produced["nativeSceneSaveOffer"]
            assert offer == {"object": produced["outputs"][0]["object"], "namespace": case["namespace"],
                             "revision": current, "nativeOnly": True}
            assert produced["artifacts"] == []
            retained, = get(session, produced["construction"])
            expected = observe(session, offer["object"], current)
            req = {"method": "nativeSaveE03Scene", "object": offer["object"], "namespace": offer["namespace"],
                   "expected": current}
            prepared = session.request({**req, "operation": "prepare"})
            ids, candidate = prepared["savedScene"], prepared["candidateRevision"]
            assert prepared["nativeOnly"] is True and prepared["published"] is False and prepared["status"] == "staged"
            assert set(ids) == {"object", "construction", "catalogue"} and len(set(ids.values())) == 3
            assert candidate != current and not get(session, ids["construction"])
            with pytest.raises(Fault, match="explicit owner grant"):
                session.request({**req, "operation": "commit", "candidateRevision": candidate})
            with pytest.raises(Fault, match="exact privately staged scene revision"):
                session.request({**req, "operation": "commit", "candidateRevision": current, "publicationGrant": True})
            assert session.request({"method": "capabilities"})["revision"] == current
            done = session.request({**req, "operation": "commit", "candidateRevision": candidate, "publicationGrant": True})
            assert done["published"] is True and done["revision"] == candidate and done["savedScene"] == ids

        without_originals = {key: value for key, value in opened.items()
                             if key not in {"signingKeyFile", "dependencies"}}
        without_originals.update(edit=False, compute=False, revision=candidate)
        with private.open("rb") as stream, IndependentPackageReader(
                stream, budget, revision=candidate, trusted_keys=without_originals["trustedKeys"],
                revoked_keys=without_originals.get("revokedKeys", ()),
                minimum_epoch=without_originals.get("minimumEpochs", {}),
                limits=Limits(read_bytes=case["maximumClosureBytes"], closure_bytes=case["maximumClosureBytes"])) as signed:
            assert signed.report()["authority"] == "authorized-for-observation" and signed.closure()["complete"]
            for object_id in ids.values():
                with signed.semantic_record("objects", object_id) as actual:
                    assert actual is not None
        with library.open(private, **without_originals) as reopened:
            laboratory = reopened.request({"method": "derivativeDescribe", "section": "laboratory"})
            lab, = (section for section in laboratory["sections"] if section["id"] == "laboratory")
            result_card, = (card for card in lab["cards"] if card["handle"]["object"] == ids["object"])
            assert result_card["role"] == "executable.results"
            construction, = get(reopened, ids["construction"])
            assert construction["payload"]["asset"] == retained["payload"]["asset"]
            optical = ("measuredNativeIdealMirror" if mirror else "measuredNativeDirectionalConductor" if conductor
                       else "measuredNativeDielectricSlab" if dielectric else "measuredNativeAbsorption")
            assert construction["payload"][optical] == retained["payload"][optical]
            actual_reopen = construction["payload"]["nativeSaveVerification"]
            if dielectric:
                proof=retained["payload"][optical]
                assert actual_reopen["schema"]=="asterion.e03-native-saved-parallel-dielectric-slab/1"
                assert actual_reopen["state"]=="reopened-native-structure-and-original-radiance"
                assert actual_reopen["fitOriginalsReopened"]>=2 and actual_reopen["heldoutOriginalsReopened"]>=1
                for field in ("sceneOpticalGeometrySha256","worldSurfaceSha256","sealedReplayDigest"):
                    assert actual_reopen[field]==proof[field]
                assert actual_reopen["heldoutUsedForFitting"] is False
                seen={w["resource"]["sha256"] for w in proof["originalWitnesses"]}
                assert len(seen)==actual_reopen["fitOriginalsReopened"]+actual_reopen["heldoutOriginalsReopened"]
                assert seen==set(case["independentMeterOriginalDigests"])
                fit_ids={w["resource"]["sha256"] for w in proof["originalWitnesses"] if w["meter"]["partition"]=="fit"}
                assert set(case["independentlyHeldOutMeterDigests"]).isdisjoint(fit_ids)
                assert seen-fit_ids==set(case["independentlyHeldOutMeterDigests"])
            elif mirror:
                proof=retained["payload"][optical]
                assert actual_reopen["schema"]=="asterion.e03-native-saved-ideal-mirror/1"
                assert actual_reopen["state"]=="reopened-native-structure-and-original-radiance"
                assert actual_reopen["fitOriginalsReopened"]>=2 and actual_reopen["heldoutOriginalsReopened"]>=1
                assert actual_reopen["worldSurfaceSha256"]==proof["worldSurfaceSha256"]
                assert actual_reopen["sealedReplayDigest"]==proof["sealedReplayDigest"]
                assert actual_reopen["heldoutUsedForFitting"] is False
                seen={w["resource"]["sha256"] for w in proof["retainedMeteringWitnesses"]}
                assert len(seen)==actual_reopen["fitOriginalsReopened"]+actual_reopen["heldoutOriginalsReopened"]
                assert seen==set(case["independentMeterOriginalDigests"])
            elif conductor:
                assert actual_reopen["schema"] == "asterion.e03-native-saved-uv-conductor/1"
                assert actual_reopen["state"] == "reopened-native-structure-and-original-radiance"
                assert actual_reopen["heldoutOriginalsReopened"] >= 1 and actual_reopen["fitOriginalsReopened"] >= 3
                assert actual_reopen["sealedReplayDigest"] == retained["payload"][optical]["sealedReplayDigest"]
                assert actual_reopen["heldoutUsedForFitting"] is False
            else:
                proof = retained["payload"][optical]
                assert actual_reopen["schema"] == "asterion.e03-native-saved-optical-closure/1"
                assert actual_reopen["state"] == "reopened-native-structure-and-original-radiance"
                assert actual_reopen["mechanism"] == "isolated-reopened-native-homogeneous-original-radiometry"
                assert actual_reopen["actualWorldBoundarySha256"] == proof["actualWorldBoundarySha256"]
                assert actual_reopen["heldoutUsedForFitting"] is False
                assert actual_reopen["conventionalExportAvailable"] is False
                fits, withheld, paths = set(), set(), 0
                for envelope in proof["retainedOriginals"]:
                    raw = bytes(envelope["bytes"]["nativeBytes"])
                    digest = sha256(raw).hexdigest()
                    assert digest == envelope["sha256"] == envelope["resourcePin"]["sha256"]
                    observed = json.loads(raw)
                    assert observed["partition"] in ("fit", "heldout")
                    (fits if observed["partition"] == "fit" else withheld).add(digest)
                    paths += len(observed["rays"])
                assert len(fits) >= 2 and withheld and fits.isdisjoint(withheld)
                assert actual_reopen["fitOriginalsReopened"] == len(fits)
                assert actual_reopen["heldoutOriginalsReopened"] == len(withheld)
                assert actual_reopen["originalRendererPathsReopened"] == paths
                assert fits == {row["originalSha256"] for row in proof["fitOriginals"]}
                assert withheld == {row["originalSha256"] for row in proof["heldoutOriginals"]}
            result, = get(reopened, ids["object"])
            assert result["type"] == "media:mesh" and result["payload"]["conventionalExportAvailable"] is False
            assert "exports" not in result["payload"] and "resource" not in result["payload"]
            assert observe(reopened, ids["object"], candidate) == expected
            with pytest.raises(Fault, match="no declared export format"):
                reopened.request({"method": "nativeExport", "object": ids["object"], "format": "glb"})
