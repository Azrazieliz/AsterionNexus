"""Future independent authorization, signed Save and E03 edit for a real K01-derived scene."""
from hashlib import sha256
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_glb import IndependentGLB
from asterion.store import Fault


def test_future_direct_character_save_preserves_the_editable_object_without_retaining_a_live_clip():
    fixture_path=os.environ.get("ASTERION_WP04_AUTHORIZED_K01_E03_SAVE_CASE")
    if not fixture_path:
        raise OwnedFault("unacquired_acceptance_case","Enroll independently signed Character and exact ordinary editable E03 retention grants.")
    case=json.loads(Path(fixture_path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.character-derived-e03-save-authority/1"
    assert {"private_fixture_construction","product_execution","independent_evaluation"}<=set(case["phaseGrants"])
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    start=case["revision"];original=case["character"]

    def get(session,id_):
        read=session.request({"method":"nativeQuery","operation":"get","kind":"objects","id":id_})
        assert read["complete"]
        record,=read["records"]
        return record["payload"]

    def produce(session,scenario):
        for request in scenario["preparationRequests"]:
            session.request(request)
        return session.request({"method":"derivativeAction","operation":"invoke","action":"produce",
            "object":case["ordinaryDirectCharacterCard"],"inputs":scenario["inputs"]})

    def save_request(object_):
        return {"method":"nativeSaveE03Scene","namespace":case["namespace"],"expected":start,"object":object_}

    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="wp04-retained-k01-e03-") as directory:
        path=Path(directory)/"private.asterion"
        shutil.copyfile(case["source"],path)
        with library.open(path,revision=start,**case["ownerOptions"]) as session:
            read=produce(session,case["withoutShare"])
            assert read.get("nativeSceneSaveOffer") is None
            with pytest.raises(Fault):
                session.request({**save_request(read["outputs"][0]["object"]),"operation":"prepare"})
            assert session.request({"method":"capabilities"})["revision"]==start

        with library.open(path,revision=start,**case["ownerOptions"]) as session:
            preview=produce(session,case["diffusePreview"])
            assert get(session,preview["construction"])["exportVerification"]["state"]=="verified-independent-source-face-projection"
            assert preview.get("nativeSceneSaveOffer") is None
            with pytest.raises(Fault):
                session.request({**save_request(preview["outputs"][0]["object"]),"operation":"prepare"})

        with library.open(path,revision=start,**case["ownerOptions"]) as session:
            derived=produce(session,case["authorizedEditable"])
            offer=derived["nativeSceneSaveOffer"]
            request=save_request(offer["object"])
            staged=session.request({**request,"operation":"prepare"})
            session.request({"method":"clipDetach","namespace":original["namespace"],"revision":original["revision"]})
            with pytest.raises(Fault):
                session.request({**request,"operation":"commit","candidateRevision":staged["candidateRevision"],
                                  "publicationGrant":True})
            assert session.request({"method":"capabilities"})["revision"]==start

        with library.open(path,revision=start,**case["ownerOptions"]) as session:
            derived=produce(session,case["authorizedEditable"])
            offer=derived["nativeSceneSaveOffer"]
            raw=get(session,derived["construction"])
            pin=raw["nativeCharacterSource"]
            assert (pin["namespace"],pin["revision"])==(original["namespace"],original["revision"])
            assert pin["candidateDigest"]==original["candidateDigest"]
            assert raw["exportVerification"]["explicitGeometryReopened"] is True
            assert raw["asset"]["joints"]
            request=save_request(offer["object"])
            staged=session.request({**request,"operation":"prepare"})
            assert staged["status"]=="staged" and staged["published"] is False
            saved=session.request({**request,"operation":"commit","candidateRevision":staged["candidateRevision"],
                                  "publicationGrant":True})
            assert saved["published"] is True and saved["revision"]==staged["candidateRevision"]

        clean={k:v for k,v in case["ownerOptions"].items() if k not in ("signingKeyFile","dependencies")}
        clean.update(edit=False,compute=False)
        with library.open(path,revision=saved["revision"],**clean) as reopened:
            ids=saved["savedScene"]
            signed=get(reopened,ids["construction"])
            for field in ("components","joints","inverse_bind_matrices","materials"):
                assert signed["asset"][field]==raw["asset"][field]
            assert "consumption" not in signed and "outputRights" not in signed
            assert not signed["asset"]["nativeCharacterSource"].get("defaultConventionalDiffuseView")
            assert signed["sourceProduction"]["derivedSceneAuthority"]=="explicitly-shareable-direct-signed-k01-editable-scene"
            assert signed["sourceProduction"]["canonicalCharacterMutation"] is False
            assert signed["sourceProduction"]["characterProvider"]["candidateDigest"]==original["candidateDigest"]
            assert [original["namespace"],original["revision"]] in signed["sourceProduction"]["consumedRevisions"]
            conventional=reopened.request({"method":"nativeExport","object":ids["object"],"format":"glb"})
            size=conventional["size"]
            assert 28<=size<=case["maximumGlbBytes"]
            budget.charge(reserve=size*3)
            try:
                raw_glb=b"".join(reopened.stream(conventional["resource"],saved["revision"],0,size))
                budget.charge(work=len(raw_glb))
                assert len(raw_glb)==size and sha256(raw_glb).hexdigest()==signed["sourceProduction"]["glbSha256"]
                with IndependentGLB(raw_glb,budget,**case["glbReaderLimits"]) as observer:
                    mesh=observer.pose(include_geometry=False)
                    assert mesh["vertices"]>0 and mesh["triangles"]>0
            finally:
                budget.release(size*3)

        # The next ordinary E03 edit no longer needs a source clip or any
        # new K01 training/pose cohort. Its surface scope points at the exact
        # freshly published editable E03 construction.
        editor={k:v for k,v in case["ownerOptions"].items() if k!="dependencies"}
        with library.open(path,revision=saved["revision"],**editor) as session:
            edit=case["materialCorrection"]
            scope={"schema":"asterion.surface-correction/1","mode":"material",
                "source":{"namespace":case["namespace"],"revision":saved["revision"],"object":ids["construction"]},
                "regions":edit["regions"],"materialEdits":edit["materialEdits"]}
            corrected=session.request({"method":"derivativeAction","operation":"invoke","action":"produce",
                "object":edit["ordinaryE03SurfaceCard"],"inputs":{**edit["inputs"],"nativeSurfaceCorrection":scope}})
            changed=get(session,corrected["construction"])
            assert changed["exportVerification"]["state"]=="verified-structure"
            retained=changed["postRetopologyRigVerification"]
            assert retained["state"]=="material-only-exact-inherited-character-rig"
            assert retained["newPoseEvidenceClaimed"] is False
            assert retained["inheritedCharacterCandidateDigest"]==original["candidateDigest"]
            assert changed["surfaceCorrection"]["changedVertices"]==0 and changed["surfaceCorrection"]["materialChanges"]
            assert changed["asset"]["materials"]!=signed["asset"]["materials"]
            for field in ("joints","inverse_bind_matrices","nativeCharacterSource"):
                assert changed["asset"][field]==signed["asset"][field]
            ignore={"faceMaterials","material"}
            assert [{k:v for k,v in p.items() if k not in ignore} for p in changed["asset"]["components"]]==[
                {k:v for k,v in p.items() if k not in ignore} for p in signed["asset"]["components"]]
            assert corrected["nativeSceneSaveOffer"]["revision"]==saved["revision"]
