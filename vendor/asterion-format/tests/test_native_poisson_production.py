"""Future original depth -> acquired E03 -> explicit GLB independent fixture.

No prepared case or media is created now. Later execution needs an explicit
grant, an actual acquired owner file, authorized original depth resources and
separately protected geometric truth. Native solver receipts never substitute
for the conventional importer and independent geometric measurements here.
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

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault


def file_sha(path):
    value=sha256()
    with Path(path).open("rb") as source:
        for block in iter(lambda:source.read(65536),b""):
            value.update(block)
    return value.hexdigest()


@pytest.fixture
def solid_case():
    location=os.environ.get("ASTERION_SOLID_PRODUCTION_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case","Solid reconstruction needs actual original depth and protected independent geometry")
    case=json.loads(Path(location).read_text("utf-8"))
    if case.get("schema")!="asterion.solid-production-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","No later execution grant for actual solid reconstruction")
    assert file_sha(case["ownerFile"])==case["ownerSha256"]
    assert file_sha(case["independentTruth"])==case["independentTruthSha256"]
    truth=json.loads(Path(case["independentTruth"]).read_text("utf-8"))
    assert truth["sourcePartition"]=="protected-independent" and truth["evidenceRoots"]
    assert truth["components"] and truth["maximumPointChecks"]>0
    hashes=set()
    for source in case["depthOriginals"]:
        assert file_sha(source["path"])==source["sha256"] and source["sha256"] not in hashes
        hashes.add(source["sha256"])
        actual=json.loads(Path(source["path"]).read_text("utf-8"))
        assert actual["schema"]=="asterion.depth-observations/1"
        assert len(actual["depth"])==actual["width"]*actual["height"]
    assert hashes.isdisjoint(truth["evidenceRoots"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="solid-production-") as temporary:
        owner=Path(temporary)/"owner.asterion";shutil.copyfile(case["ownerFile"],owner)
        yield {**case,"owner":owner,"truth":truth,"sourceHashes":hashes,"library":NativeLibrary(case["nativeLibrary"])}


def test_actual_original_depth_produces_an_independently_measured_editable_solid(solid_case):
    import numpy as np
    import trimesh
    case=solid_case
    with case["library"].open(case["owner"],**case["ownerOptions"]) as session:
        before=session.request({"method":"capabilities"})
        reply=session.request({"method":"nativeInvoke","operation":case["operation"],"inputs":deepcopy(case["inputs"]),
            "seed":case["seed"],"budget":case["budget"]})
        result=reply["result"];assert result["state"]=="unaccepted-candidate"
        construction=next(row["payload"] for row in result["objects"] if row["id"]==result["construction"])
        solid=construction["solidReconstruction"]
        assert solid["state"]=="reconstructed" and solid["method"]=="weighted-screened-poisson-conforming-FEM"
        assert solid["empiricalAcceptance"]=="pending" and construction["empiricalAcceptance"]=="pending"
        assert not solid["unconsumedDepthSources"]
        assert {source["sha256"] for component in solid["components"] for source in component["sources"]}==case["sourceHashes"]
        for component in solid["components"]:
            assert component["solve"]["residualRecomputedFromActualMatrix"] is True
            assert component["solve"]["heldoutUsedForFitOrSpatialRefinement"] is False
            assert component["octree"]["balance"]=="two-to-one on faces, edges and corners"
            field=component["field"];assert len(field["nodes"])==len(field["values"])==len(field["fixedZero"])
            assert all(value==0 for value,fixed in zip(field["values"],field["fixedZero"]) if fixed)
            assert component["independentGeometryAcceptance"]=="pending"
        assert construction["surfacePreparation"]["state"]=="prepared"
        assert construction["exportVerification"]["state"]=="verified-structure"
        artifact=result["artifacts"][0];raw=bytes(artifact["bytes"]["nativeBytes"])
        assert artifact["mime"]=="model/gltf-binary" and sha256(raw).hexdigest()==artifact["sha256"]
        scene=trimesh.load(BytesIO(raw),file_type="glb",force="scene",process=False)
        checked=0
        for expected in case["truth"]["components"]:
            actual=scene.geometry[expected["id"]]
            native=next(row for row in construction["asset"]["components"] if row["id"]==expected["id"])
            identities=native["topologyVertices"];positions={}
            for identity,point in zip(identities,actual.vertices):
                if identity in positions:assert np.array_equal(point,positions[identity])
                else:positions[identity]=point
            keys=sorted(positions);mapping={key:i for i,key in enumerate(keys)}
            mesh=trimesh.Trimesh(vertices=[positions[key] for key in keys],
                faces=[[mapping[identities[int(i)]] for i in face] for face in actual.faces],process=False)
            assert mesh.is_winding_consistent and mesh.is_watertight
            assert int(mesh.euler_number)==expected["eulerCharacteristic"]
            assert expected["minimumVolume"]<=float(mesh.volume)<=expected["maximumVolume"]
            samples=np.asarray(expected["independentSurfacePoints"],dtype=float)
            assert samples.ndim==2 and samples.shape[1]==3 and np.isfinite(samples).all()
            checked+=len(samples);assert checked<=case["truth"]["maximumPointChecks"]
            _,distances,_=trimesh.proximity.closest_point_naive(mesh,samples)
            assert np.max(distances)<=expected["maximumSurfaceDistance"]
            # Inspect the actual conventional UVs, not native solver flags.
            assert actual.visual.uv is not None and np.isfinite(actual.visual.uv).all()
            assert actual.visual.uv.shape==(len(actual.vertices),2)
            assert np.ptp(actual.visual.uv,axis=0).min()>0
        assert checked>0
        assert session.request({"method":"capabilities"})["revision"]==before["revision"]
    # Source camera truth, novel topology breadth, thin/open reconstruction,
    # skin deformation, material recovery and device interaction retain their
    # own independent acceptance obligations.
