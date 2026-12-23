"""Future acquired E02 original -> inverse mechanism -> independent PNG case.

No case is generated or executed during the code-only phase. The later owner
grant must supply a real acquired E02 file, original calibrated observations,
and independent measured parameter bounds. Failure to supply those is missing
evidence; this fixture does not substitute a constant model or sample image.
"""
from copy import deepcopy
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import json
import os
import shutil
import tempfile

import pytest
from PIL import Image

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from asterion.store import Fault


def digest_file(path):
    state=sha256()
    with Path(path).open("rb") as source:
        for block in iter(lambda:source.read(65536),b""):
            state.update(block)
    return state.hexdigest()


@pytest.fixture
def inverse_case():
    location=os.environ.get("ASTERION_INVERSE_PRODUCTION_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case","Future inverse production requires its actual frozen E02 and independent observation case")
    case=json.loads(Path(location).read_text("utf-8"))
    if case.get("schema")!="asterion.inverse-production-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","No execution phase grant for this inverse production case")
    assert digest_file(case["ownerFile"])==case["ownerSha256"]
    assert case["inputs"].get("initialHypotheses") is None,"The acquired proposal must actually originate the physical hypotheses"
    assert case["independentBounds"] and case["independentEvidenceRoots"]
    original_hashes={}
    for source in case["originals"]:
        assert digest_file(source["path"])==source["sha256"]
        assert source["sha256"] not in original_hashes
        original_hashes[source["sha256"]]=source["partition"]
    assert set(original_hashes.values())=={"fit","held-out"}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="inverse-production-") as temporary:
        owner=Path(temporary)/"owner.asterion";shutil.copyfile(case["ownerFile"],owner)
        yield {**case,"owner":owner,"originalHashes":original_hashes,"library":NativeLibrary(case["nativeLibrary"])}


def pointer(value,path):
    for token in path.split("/")[1:]:
        token=token.replace("~1","/").replace("~0","~")
        value=value[int(token)] if isinstance(value,list) else value[token]
    return value


def test_actual_acquired_inverse_fit_reaches_standalone_png_and_measured_native_state(inverse_case):
    case=inverse_case
    with case["library"].open(case["owner"],**case["ownerOptions"]) as session:
        before=session.request({"method":"capabilities"})
        reply=session.request({"method":"nativeInvoke","operation":case["operation"],"inputs":deepcopy(case["inputs"]),
            "seed":case["seed"],"budget":case["budget"]})
        result=reply["result"]
        assert result["state"]=="unaccepted-candidate"
        assert len(result["artifacts"])==1
        artifact=result["artifacts"][0];raw=bytes(artifact["bytes"]["nativeBytes"])
        assert sha256(raw).hexdigest()==artifact["sha256"] and artifact["mime"]=="image/png"
        with Image.open(BytesIO(raw)) as decoded:
            decoded.load()
            assert decoded.format=="PNG" and decoded.size==tuple(case["expectedExtent"])
            assert decoded.info.get("srgb")==0
            pixels=decoded.convert("RGBA")
            assert pixels.getextrema()[3]==(255,255)
        construction=next(row["payload"] for row in result["objects"] if row["id"]==result["construction"])
        inverse=construction["inverse"];selected=inverse["alternatives"][inverse["selected"]]
        assert selected["conditionalResidualChecksPassed"] is True
        assert inverse["estimatedStateIsCanonicalFact"] is False
        assert construction["independentOutputVerification"]=="pending"
        actual={row["sha256"]:row["partition"] for row in construction["observations"]}
        assert actual==case["originalHashes"]
        for bound in case["independentBounds"]:
            measured=pointer(selected["native"],bound["pointer"])
            assert bound["minimum"]<=measured<=bound["maximum"]
        for partition,field in (("fit","fit"),("held-out","heldOut")):
            views=selected[field]["perView"]
            assert {row["sourceSha256"] for row in views}=={key for key,value in actual.items() if value==partition}
            assert all(row["measurements"]>0 for row in views)
        assert session.request({"method":"capabilities"})["revision"]==before["revision"]
    # These are actual measured inverse and conventional-file checks. Blinded
    # realism/identity quality and source-domain calibration remain independent
    # acceptance instruments and are not inferred from passing this fixture.


def test_a_calibration_claim_cannot_replace_the_actual_original_bytes(inverse_case):
    case=inverse_case;changed=deepcopy(case["inputs"])
    changed["calibration"]=deepcopy(case["calibrationDocument"])
    changed["calibration"]["views"][0]["sourceSha256"]="f"*64
    assert "f"*64 not in case["originalHashes"]
    with case["library"].open(case["owner"],**case["ownerOptions"]) as session:
        with pytest.raises(Fault):
            session.request({"method":"nativeInvoke","operation":case["operation"],"inputs":changed,"seed":case["seed"],"budget":case["budget"]})
