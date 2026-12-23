"""Future live source fixture for ordinary E03 stereo Save across authority boundaries."""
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


def test_future_stereo_save_requires_real_export_and_share_rights_and_reopens_exact_glb():
    raw=os.environ.get("ASTERION_WP04_AUTHORIZED_STEREO_SAVE_CASE")
    if not raw:
        raise OwnedFault("unacquired_acceptance_case","Enroll signed E03 and genuinely independent capture/held-out originals under separate sharing grants.")
    case=json.loads(Path(raw).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.stereo-save-authority/1"
    assert {"product_execution","independent_evaluation","private_fixture_construction"}<=set(case["phaseGrants"])
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    start=case["revision"]
    opened=case["openOptions"]

    def object_record(session, identity):
        query=session.request({"method":"nativeQuery","operation":"get","kind":"objects","id":identity})
        assert query["complete"]
        record,=query["records"]
        return record

    def run(session, requests):
        for request in requests: session.request(request)
        return session.request({"method":"derivativeAction","operation":"invoke","action":"produce",
            "object":case["ordinaryE03Card"],"inputs":case["nativeActionInputs"]})

    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="wp04-stereo-share-") as work:
        path=Path(work)/"private.asterion"
        shutil.copyfile(case["source"],path)
        with library.open(path,revision=start,**opened) as session:
            not_shared=run(session,case["exportButNotShareRequests"])
            assert not_shared.get("nativeSceneSaveOffer") is None
            base={"method":"nativeSaveE03Scene","namespace":case["namespace"],"expected":start}
            with pytest.raises(Fault):
                session.request({**base,"object":not_shared["outputs"][0]["object"],"operation":"prepare"})
            assert session.request({"method":"capabilities"})["revision"]==start

        with library.open(path,revision=start,**opened) as session:
            produced=run(session,case["authorizedRequests"])
            source=object_record(session,produced["construction"])["payload"]
            offer=produced["nativeSceneSaveOffer"]
            assert offer["object"]==produced["outputs"][0]["object"]
            assert source["independentlyMeasuredDepth"]["preparedNativeSurface"] is True
            assert source["independentReopenedDepth"]["usedActualActiveScene"] is True
            assert source["independentReopenedDepth"]["heldoutUsedForFitting"] is False
            assert source["stereoEvidence"]["heldout"]["sha256"]==case["independentDepthSha256"]
            request={**base,"object":offer["object"]}
            staged=session.request({**request,"operation":"prepare"})
            assert staged["published"] is False and staged["status"]=="staged"
            with pytest.raises(Fault,match="explicit owner grant"):
                session.request({**request,"operation":"commit","candidateRevision":staged["candidateRevision"]})
            saved=session.request({**request,"operation":"commit","candidateRevision":staged["candidateRevision"],
                                  "publicationGrant":True})
            revision=saved["revision"]
            assert revision==staged["candidateRevision"]

        clean={k:v for k,v in opened.items() if k not in ("signingKeyFile","dependencies")}
        clean.update(edit=False,compute=False)
        with library.open(path,revision=revision,**clean) as reopened:
            ids=saved["savedScene"]
            actual=object_record(reopened,ids["construction"])["payload"]
            assert actual["asset"]==source["asset"] and actual["stereoEvidence"]==source["stereoEvidence"]
            assert "consumption" not in actual and actual["sourceProduction"]["consumedRevisions"]
            conventional=reopened.request({"method":"nativeExport","object":ids["object"],"format":"glb"})
            size=conventional["size"]
            assert 28<=size<=case["maximumGlbBytes"]
            budget.charge(reserve=size*3)
            try:
                raw=b"".join(reopened.stream(conventional["resource"],revision,0,size))
                budget.charge(work=len(raw))
                assert len(raw)==size and sha256(raw).hexdigest()==source["independentReopenedDepth"]["reopenedGlbSha256"]
                with IndependentGLB(raw,budget,**case["glbReaderLimits"]) as observer:
                    mesh=observer.pose(include_geometry=False)
                    assert mesh["vertices"]>0 and mesh["triangles"]>0
            finally:
                budget.release(size*3)
