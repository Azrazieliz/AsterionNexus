"""Future acquired E03 construction -> actual editable GLB acceptance fixture.

This source creates no populated case now. A later execution grant supplies an
acquired E03 file, authorized originals, protected independent topology truth,
and the separate conventional importer/editor used for the output inspection.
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


def test_owned_surface_texture_profile_requires_bounded_exact_dimensions_and_schedule():
    from types import SimpleNamespace
    from asterion.owned.geometry_native import texture_policy
    spec=SimpleNamespace(codec_widths=(8,16),latent_channels=4)
    profile={"height":7,"width":11,"steps":2,"maximum_steps":3}
    assert texture_policy(profile,spec,4096)["latent_shape"]==[1,4,2,3]
    for patch in ({"steps":4},{"maximum_steps":True},{"height":0},{"width":1.5},
            {"latent_shape":[1,4,2,3]},{"width":100000}):
        with pytest.raises(OwnedFault):
            texture_policy({**profile,**patch},spec,4096)


@pytest.mark.parametrize("profile,mime", [("E03","model/gltf-binary"), ("E04","image/apng")])
def test_evolution_binding_rejects_relabelled_sides_and_cannot_issue_a_grade(profile,mime):
    # Binding policy only, not a decoder test or an empirical case.
    from types import SimpleNamespace
    from asterion.owned.executable_providers import _matched_evolution_pair
    objects={}
    admitted={"request":{"sha256":"a"*64,"bytes":42}}
    assembly=SimpleNamespace(namespace="subject",records={"objects":objects})
    pair={"alignment":{"matchedRequestEvidence":"request","offsetSeconds":0},
          "before":{"object":"left"},"after":{"object":"right"},"improvements":["untrusted grade"]}
    for side,revision in [("left","1"*64),("right","2"*64)]:
        objects[side]={"payload":{"resource":side+"-resource","mime":mime,"sha256":"b"*64,"bytes":9,
            "provenance":{"namespace":"subject","revision":revision,"requestDigest":"a"*64,
                "sealed":False,"partition":"development","seed":12}}}
        objects[side+"-resource"]={"type":"native:resource","payload":{"mime":mime,"sha256":"b"*64,"size":9,"chunks":["policy-only"]}}
    def bind():
        return _matched_evolution_pair(profile,pair,assembly,admitted,"study")
    assert bind()["matchedStudy"]["candidate"]=="2"*64 and "improvements" not in bind()
    origin=objects["right"]["payload"]["provenance"]
    for field,value in [("seed",13),("partition","sealed"),("sealed",True),("requestDigest","f"*64),
            ("revision","1"*64),("namespace","other")]:
        old=origin[field]
        origin[field]=value
        with pytest.raises(OwnedFault):
            bind()
        origin[field]=old
    if profile=="E04":
        pair["alignment"]["offsetSeconds"]=0.01
        with pytest.raises(OwnedFault):
            bind()
        pair["alignment"]["offsetSeconds"]=0
    objects["left-resource"]["payload"]["sha256"]="c"*64
    with pytest.raises(OwnedFault):
        bind()


def digest_file(path):
    digest=sha256()
    with Path(path).open("rb") as source:
        for block in iter(lambda:source.read(65536),b""):
            digest.update(block)
    return digest.hexdigest()


@pytest.fixture
def surface_case():
    location=os.environ.get("ASTERION_SURFACE_PRODUCTION_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case","E03 acceptance requires its actual acquired executable and frozen independent source case")
    case=json.loads(Path(location).read_text("utf-8"))
    if case.get("schema")!="asterion.surface-production-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","No execution phase grant for the actual E03 case")
    assert digest_file(case["ownerFile"])==case["ownerSha256"]
    assert digest_file(case["independentTruth"])==case["independentTruthSha256"]
    truth=json.loads(Path(case["independentTruth"]).read_text("utf-8"))
    assert truth["sourcePartition"]=="protected-independent" and truth["evidenceRoots"]
    assert truth["components"] and truth["actualLocalEdit"]
    for source in case["originals"]:
        assert digest_file(source["path"])==source["sha256"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="surface-production-") as temporary:
        owner=Path(temporary)/"owner.asterion";shutil.copyfile(case["ownerFile"],owner)
        yield {**case,"owner":owner,"truth":truth,"library":NativeLibrary(case["nativeLibrary"])}


def test_actual_owned_surface_production_reopens_and_edits_in_an_independent_tool(surface_case):
    # This importer is a future independent test dependency, never an E03
    # production dependency or a way to substitute procedural assets for the
    # owned acquired construction mechanism.
    import numpy as np
    import trimesh
    case=surface_case
    with case["library"].open(case["owner"],**case["ownerOptions"]) as session:
        before=session.request({"method":"capabilities"})
        reply=session.request({"method":"nativeInvoke","operation":case["operation"],"inputs":deepcopy(case["inputs"]),
            "seed":case["seed"],"budget":case["budget"]})
        result=reply["result"]
        assert result["state"]=="unaccepted-candidate" and len(result["artifacts"])==1
        artifact=result["artifacts"][0];raw=bytes(artifact["bytes"]["nativeBytes"])
        assert artifact["mime"]=="model/gltf-binary" and sha256(raw).hexdigest()==artifact["sha256"]
        construction=next(row["payload"] for row in result["objects"] if row["id"]==result["construction"])
        assert construction["surfacePreparation"]["state"]=="prepared"
        assert construction["exportVerification"]["sourceSha256"]==artifact["sha256"]
        assert construction["exportVerification"]["state"]=="verified-structure"
        assert construction["empiricalAcceptance"]=="pending"
        if case["inputs"].get("articulationMotion") is not None:
            # The frozen external bank describes the expected local rotations,
            # not a copy of the owner's generated poses or its own assertions.
            frozen=case["truth"]["articulationCompatibility"]
            check=construction["articulationCompatibility"]
            assert check["source"]==frozen["source"]
            assert check["independentEvidence"] is False and check["usedForFitting"] is False
            assert check["continuousCycleVerified"] is False and check["canonicalWrite"] is False
            assert len(check["observations"])==len(frozen["samples"])>=2
            for observation,expected in zip(check["observations"],frozen["samples"]):
                assert observation["clock"]==expected["clock"]
                assert observation["independent"] is False
                actual={row["id"]:np.asarray(row["rotation"],dtype=float) for row in observation["localPose"]}
                for joint,rotation in expected["localRotations"].items():
                    error=min(np.linalg.norm(actual[joint]-rotation),np.linalg.norm(actual[joint]+rotation))
                    assert error<=frozen["maximumQuaternionChord"]
                assert {r["component"] for r in observation["components"]}==set(frozen["articulatedComponents"])
            witness=construction["postRetopologyRigVerification"]["witness"]
            assert witness["motionProbeChecks"]==check["observations"]
            assert {p["pose"] for p in witness["poses"]}==set(frozen["heldoutPoseIDs"])
        scene=trimesh.load(BytesIO(raw),file_type="glb",force="scene",process=False)
        assert set(scene.geometry)=={component["id"] for component in case["truth"]["components"]}
        generated=construction["learnedSurfaceTextures"]
        if case["inputs"].get("surfaceTexture")=="learned":
            assert generated and len(generated)==len(construction["asset"]["materials"])
        if (case["inputs"].get("surfaceTexture")=="off" or case["inputs"].get("nativeSurfaceCorrection") is not None
                or case["inputs"].get("surfaceFit") is not None or any(case["inputs"].get("nativeInputs",{}).get(k)
                    for k in ("geometry","depth","source"))):
            assert not generated
        for binding in generated:
            profile=binding["profile"]
            assert binding["independentEvidence"] is False
            material=construction["asset"]["materials"][binding["index"]]
            assert binding["id"]==material["id"] and binding["seed"]["material"]==material["id"]
            latent=binding["latent"]
            assert latent["shape"]==profile["latent_shape"] and len(latent["values"])==np.prod(latent["shape"])
            assert np.isfinite(np.asarray(latent["values"])).all()
            incidence=[part for part in construction["asset"]["components"] if part["material"]==binding["index"]]
            assert incidence
            native_rgba=material["texture_rgba"]
            assert native_rgba["shape"]==[profile["height"],profile["width"],4]
            for part in incidence:
                reopened=scene.geometry[part["id"]].visual.material.baseColorTexture.convert("RGBA")
                rgba=np.asarray(reopened)
                assert list(rgba.shape)==native_rgba["shape"]
                assert rgba.tobytes()==bytes(native_rgba["values"])
                assert sha256(rgba.tobytes()).hexdigest()==binding["reopenedRgbaSha256"]
        for expected in case["truth"]["components"]:
            mesh=scene.geometry[expected["id"]]
            assert expected["minimumVertices"]<=len(mesh.vertices)<=expected["maximumVertices"]
            assert len(mesh.faces)>0 and np.isfinite(mesh.vertices).all() and np.isfinite(mesh.face_normals).all()
            assert mesh.visual.uv is not None and mesh.visual.uv.shape==(len(mesh.vertices),2)
            assert np.isfinite(mesh.visual.uv).all()
            # Weld only copies that the actual artifact explicitly identifies
            # as one topological vertex, not arbitrary coordinate neighbours.
            native=next(part for part in construction["asset"]["components"] if part["id"]==expected["id"])
            keys=native["topologyVertices"];mapping={key:i for i,key in enumerate(sorted(set(keys)))}
            position={}
            for key,value in zip(keys,mesh.vertices):
                if key in position:assert np.array_equal(position[key],value)
                else:position[key]=value
            topology=trimesh.Trimesh(vertices=[position[key] for key in sorted(position)],
                faces=[[mapping[keys[int(vertex)]] for vertex in face] for face in mesh.faces],process=False)
            assert topology.is_winding_consistent
            assert int(topology.euler_number)==expected["eulerCharacteristic"]
            if expected["closed"]:assert topology.is_watertight
            if "independentNestedShells" in expected:
                assert expected["closed"]
                _independently_verify_nested_material(topology,expected["independentNestedShells"])
        if case["truth"].get("staticRadialInterfaces"):
            assert construction["radialInterfaceVerification"]["interfaces"]
            assert construction["exportVerification"]["independentDecodedRadialInterfaceObservation"]["interfaces"]
            for requirement in case["truth"]["staticRadialInterfaces"]:
                from wp04_d09_hinge_readback import verify_world_radial_clearance
                verify_world_radial_clearance(raw,requirement)
        edit=case["truth"]["actualLocalEdit"]
        geometry=scene.geometry[edit["component"]]
        previous=geometry.vertices.copy();index=edit["vertex"]
        assert 0<=index<len(previous)
        geometry.vertices[index]+=np.asarray(edit["delta"],dtype=float)
        assert not np.array_equal(previous[index],geometry.vertices[index])
        conventional=scene.export(file_type="glb")
        reopened=trimesh.load(BytesIO(conventional),file_type="glb",force="scene",process=False)
        assert np.allclose(reopened.geometry[edit["component"]].vertices[index],geometry.vertices[index],
            rtol=0,atol=edit["maximumConversionError"])
        if case["truth"].get("actualHingeEdit"):
            from wp04_d09_hinge_readback import verify_roundtripped_hinge
            assert construction["measuredHingeBinding"]
            assert construction["exportVerification"]["independentDecodedHingeObservation"]["hinges"]
            verify_roundtripped_hinge(raw,case["truth"]["actualHingeEdit"])
        assert session.request({"method":"capabilities"})["revision"]==before["revision"]
    # Full image fidelity, withheld pose banks, optical material recovery,
    # rig quality and owner-facing viewport acceptance are separate actual
    # instruments. Passing this structure/edit case cannot stand in for them.



def test_future_d09_clearance_checks_actual_active_mesh_placement_not_safe_local_vertices():
    import struct
    from wp04_d09_hinge_readback import GLB_BIN, _rewrite, verify_world_radial_clearance

    wall = (.014,-.002,0., .014,.002,0., .014,0.,.03)
    pin = (-.010,0.,0., .010,0.,0., 0.,.010,.02)
    payload = struct.pack("<18f",*wall,*pin)
    doc = {"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0,1]}],
           "nodes":[{"name":"eyelet","mesh":0},{"name":"pin","mesh":1},{"name":"eyelet","mesh":0}],
           "meshes":[{"primitives":[{"attributes":{"POSITION":0}}]},{"primitives":[{"attributes":{"POSITION":1}}]}],
           "buffers":[{"byteLength":len(payload)}],
           "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":36}],
           "accessors":[{"bufferView":i,"componentType":5126,"count":3,"type":"VEC3"} for i in range(2)]}
    truth = {"innerComponent":"pin","outerComponent":"eyelet","axisDirection":[0,0,1],
             "axisOriginMetres":[0,0,0],"minimumRadialClearanceMetres":.003}
    chunks = [(0,b""),(GLB_BIN,payload)]
    assert verify_world_radial_clearance(_rewrite(chunks,doc), truth) > .003
    # The geometry arrays still show the same nominal safe .004 m
    # clearance, but the active eyelet placement actually reduces it.
    doc["nodes"][0]["translation"] = [-.002,0,0]
    with pytest.raises(AssertionError):
        verify_world_radial_clearance(_rewrite(chunks,doc), truth)
    doc["nodes"][0].pop("translation")
    doc["scenes"][0]["nodes"].append(2)
    with pytest.raises(AssertionError):
        verify_world_radial_clearance(_rewrite(chunks,doc), truth)


def _independently_verify_nested_material(topology,truth):
    """Separate conventional reader, connectivity and ray/volume instrument."""
    import numpy as np
    shells=topology.split(only_watertight=False)
    assert len(shells)==len(truth)
    remaining=list(shells)
    matched=[]
    for expected in truth:
        matches=[i for i,shell in enumerate(remaining) if np.max(np.abs(
            np.asarray(shell.bounds)-np.asarray(expected["worldAabbMetres"])))<=expected["maximumAabbErrorMetres"]]
        assert len(matches)==1
        shell=remaining.pop(matches[0])
        assert shell.is_watertight and shell.is_winding_consistent
        matched.append(shell)

    def is_inside(origin,target):
        candidate_vectors=((1.,.319,.647),(.379,1.,-.451),(.27,-.11,1.),(.53,.71,-1.))
        for vector in candidate_vectors:
            ray=np.asarray(vector)
            count=0
            ambiguous=False
            for a,b,c in target.triangles:
                matrix=np.column_stack((b-a,c-a,-ray))
                scale=np.linalg.norm(b-a)*np.linalg.norm(c-a)*np.linalg.norm(ray)
                det=float(np.linalg.det(matrix))
                if not scale or abs(det)<=scale*1e-12:
                    normal=np.cross(b-a,c-a)
                    if abs(np.dot(origin-a,normal))<=1e-12*(1+np.linalg.norm(normal)):
                        ambiguous=True
                    continue
                u,v,t=np.linalg.solve(matrix,origin-a)
                if t<0 or min(u,v,1-u-v)<-1e-10:
                    continue
                if t<=1e-10 or min(u,v,1-u-v)<=1e-10:
                    ambiguous=True
                    continue
                count+=1
            if not ambiguous:
                return bool(count%2)
        raise AssertionError("Independent conventional nesting rays remained ambiguous")

    # Exact expected roles are bound to physical shell domains by the
    # fixture's independent metric bounds, not decoded producer indices.
    for i,(expected,shell) in enumerate(zip(truth,matched,strict=True)):
        nesting=[j for j,other in enumerate(matched) if i!=j and is_inside(shell.vertices[0],other)]
        assert nesting==expected["containingShellOrdinals"]
        assert bool(shell.volume>0)==(len(nesting)%2==0)

def _observe_calibrated_axis_depth(scene, ray):
    """Separate planar barycentric readback over the actual GLB world scene."""
    import numpy as np
    # Analytic independent fixture uses a z-direction camera. Do not copy
    # Asterion's arbitrary-ray BVH implementation or its expected hit result.
    x,y,z=ray["originMetres"]
    direction=ray["zDirection"]
    assert direction in (-1,1)
    hits=[]
    for node in scene.graph.nodes_geometry:
        transform, key=scene.graph[node]
        if key!=ray["component"]:
            continue
        mesh=scene.geometry[key]
        vertices=np.column_stack((mesh.vertices,np.ones(len(mesh.vertices))))@transform.T
        assert np.allclose(vertices[:,3],1.)
        for ids in mesh.faces:
            a,b,c=vertices[ids,:3]
            edges=np.column_stack((b[:2]-a[:2],c[:2]-a[:2]))
            if abs(np.linalg.det(edges))<1e-14:
                continue
            u,v=np.linalg.solve(edges,np.asarray([x,y])-a[:2])
            if min(u,v,1-u-v)<-1e-10:
                continue
            first=a[2]+u*(b[2]-a[2])+v*(c[2]-a[2])
            signed=(first-z)*direction
            if signed>0.:
                hits.append(signed)
    assert hits,"Actual decoded GLB misses the independently frozen original depth ray"
    return min(hits)


def test_d09_reconstructs_then_keeps_independent_closed_original_depth_through_scoped_edit(surface_case):
    """No synthetic work substitution: authorized, frozen acquisitions remain required."""
    import trimesh
    case=surface_case
    scenario=case.get("d09HiddenOriginalCorrection")
    if scenario is None:
        raise OwnedFault("unacquired_acceptance_case",
            "D09 hidden-wall/closed edit requires the actual phased capture and correction case")
    truth=case["truth"]["d09HiddenOriginalCorrection"]
    assert truth["heldoutAxisRays"] and truth["protectedConventionalComponents"]
    assert len(truth["initiallyCompatibleOffsetsMetres"])>=2

    def execute(session,inputs):
        return session.request({"method":"nativeInvoke","operation":case["operation"],"inputs":deepcopy(inputs),
            "seed":case["seed"],"budget":case["budget"]})["result"]

    def payload(result):
        return next(o["payload"] for o in result["objects"] if o["id"]==result["construction"])

    def decode(result):
        assert len(result["artifacts"])==1
        artifact=result["artifacts"][0]
        raw=bytes(artifact["bytes"]["nativeBytes"])
        assert sha256(raw).hexdigest()==artifact["sha256"]
        return trimesh.load(BytesIO(raw),file_type="glb",force="scene",process=False)

    with case["library"].open(case["owner"],**case["ownerOptions"]) as session:
        revision=session.request({"method":"capabilities"})["revision"]
        unresolved=execute(session,scenario["withoutSelectionInputs"])
        assert unresolved["artifacts"]==[]
        provisional=payload(unresolved)["solidReconstruction"]
        assert provisional["state"]=="provisional-hidden-completion" and provisional["asset"] is None
        study=next(o["study"] for o in provisional["hiddenCompletionStudies"] if o["component"]==truth["component"])
        assert {r["offsetMetres"] for r in study["candidateOffsets"] if r["state"]=="compatible"}==set(truth["initiallyCompatibleOffsetsMetres"])
        resolved=execute(session,scenario["withSelectionInputs"])
        accepted=payload(resolved)
        study=next(o["study"] for o in accepted["solidReconstruction"]["hiddenCompletionStudies"] if o["component"]==truth["component"])
        assert study["selectionAuthority"]=="bounded-original-selection-comparison"
        assert abs(study["selectedOffsetMetres"]-truth["resolvedOffsetMetres"])<=truth["maximumFinishedOffsetErrorMetres"]
        resolved_scene=decode(resolved)
        # Separate signed source handle is a fixture prerequisite. The
        # exact historical constructed native state must agree with this run.
        edited=execute(session,scenario["pinnedScopedCorrectionInputs"])
        corrected=payload(edited)
        assert corrected["surfaceCorrection"]["retainedClosedDepthEvidenceRecheckedForCurrentExport"] is True
        assert corrected["closedDepthEvidence"]==accepted["closedDepthEvidence"]
        assert corrected["surfaceCorrection"]["priorEvidenceUsedAsNewIndependentObservation"] is False
        edited_scene=decode(edited)
        for ray in truth["heldoutAxisRays"]:
            for actual in (resolved_scene,edited_scene):
                assert abs(_observe_calibrated_axis_depth(actual,ray)-ray["expectedDepthMetres"])<=ray["maximumDepthErrorMetres"]
        import numpy as np
        for key in truth["protectedConventionalComponents"]:
            assert np.array_equal(resolved_scene.geometry[key].vertices,edited_scene.geometry[key].vertices)
            assert np.array_equal(resolved_scene.geometry[key].faces,edited_scene.geometry[key].faces)
        with pytest.raises(Exception,match=truth["contradictoryOrStaleCorrectionError"]):
            execute(session,scenario["contradictoryOrStaleCorrectionInputs"])
        assert session.request({"method":"capabilities"})["revision"]==revision


def test_selected_rgbd_scene_reopens_colored_components_without_a_prompt_or_scene_preset(surface_case):
    """Future ordinary workflow qualification with owner-enrolled RGB-D originals."""
    import numpy as np
    from asterion.owned.contracts import Budget
    from asterion.owned.independent_glb import IndependentGLB

    case=surface_case
    inputs=case.get("selectedRgbdWorkflowInputs")
    expected=case["truth"].get("selectedRgbdWorkflow")
    if not isinstance(inputs,dict) or not isinstance(expected,dict):
        raise OwnedFault("unacquired_acceptance_case",
            "Selected RGB-D workflow needs actual signed fit/check captures and independent world-ray/color observations")
    assert inputs["directDepthPreset"]=="selected-depth" and inputs.get("instruction","")==""
    assert inputs.get("solidReconstruction") is None and inputs.get("directDepthConstruction") is None
    with case["library"].open(case["owner"],**case["ownerOptions"]) as session:
        before=session.request({"method":"capabilities"})["revision"]
        result=session.request({"method":"nativeInvoke","operation":case["operation"],"inputs":deepcopy(inputs),
            "seed":case["seed"],"budget":case["budget"]})["result"]
        assert before==session.request({"method":"capabilities"})["revision"]
    assert result["state"]=="unaccepted-candidate" and len(result["artifacts"])==1
    construction=next(row["payload"] for row in result["objects"] if row["id"]==result["construction"])
    assert construction["learnedProposalUsed"] is False
    source_rows=construction["automaticDepthSourcePlan"]["components"]
    assert {row["component"] for row in source_rows}==set(expected["sourceComponents"])
    for row in source_rows:
        ground=expected["sourceComponents"][row["component"]]
        assert set(row["fittingCaptureSha256"])==set(ground["fitSha256"])
        assert set(row["heldoutCaptureSha256"])==set(ground["heldoutSha256"])
        assert not set(row["fittingCaptureSha256"]) & set(row["heldoutCaptureSha256"])
    artifact=result["artifacts"][0]
    raw=bytes(artifact["bytes"]["nativeBytes"])
    assert sha256(raw).hexdigest()==artifact["sha256"]
    budget=Budget(expected["readerMemoryBytes"],expected["readerWork"],0)
    with IndependentGLB(raw,budget,maximum_nodes=expected["maximumNodes"],
            maximum_vertices=expected["maximumVertices"],maximum_triangles=expected["maximumTriangles"]) as reader:
        pose=reader.pose(include_geometry=True)
        for ray in expected["independentRays"]:
            nearest=None
            origin,direction=map(np.asarray,(ray["originMetres"],ray["direction"]))
            for primitive in pose["primitives"]:
                node=reader.document["nodes"][primitive["node"]]
                gltf=reader.document["meshes"][node["mesh"]]["primitives"][primitive["primitive"]]
                colors=reader.accessor(gltf["attributes"]["COLOR_0"]) if "COLOR_0" in gltf["attributes"] else None
                positions=primitive["actualPositions"]
                index=primitive["actualIndices"]
                budget.charge(work=len(index)*64)
                for i in range(0,len(index),3):
                    a,z,q=(np.asarray(positions[v]) for v in index[i:i+3])
                    matrix=np.column_stack((z-a,q-a,-direction))
                    if abs(np.linalg.det(matrix))<1e-12:
                        continue
                    u,v,t=np.linalg.solve(matrix,origin-a)
                    if min(1-u-v,u,v)<-1e-9 or t<=0. or nearest is not None and t>=nearest[0]:
                        continue
                    rgb=None if colors is None else sum((weight*np.asarray(colors[index[i+j]][:3])
                              for j,weight in enumerate((1-u-v,u,v))),start=np.zeros(3))
                    nearest=(t,node["name"],rgb)
            assert nearest is not None and nearest[1]==ray["component"] and nearest[2] is not None
            assert ray["tRange"][0]<=nearest[0]<=ray["tRange"][1]
            assert all(lo<=channel<=hi for channel,(lo,hi) in zip(nearest[2],ray["linearRgbBands"],strict=True))
    assert {ray["component"] for ray in expected["independentRays"]}==set(expected["sourceComponents"])


@pytest.mark.parametrize("fixture_key",["recoverableMeasuredScene","recoverableCalibratedMeasuredScene"])
def test_measured_scene_task_reopens_each_completed_region_before_ordinary_glb(surface_case,fixture_key):
    """Run only under later authorization with actual E03 and signed originals."""
    case=surface_case
    enrollment=case.get(fixture_key)
    if not isinstance(enrollment,dict):
        raise OwnedFault("unacquired_acceptance_case",
            "Measured-scene task needs its actual signed native operation, retained input and owner scheduler grant")
    library,owner=case["library"],case["owner"]
    spec=deepcopy(enrollment["task"])
    identity=spec["id"]
    expected=enrollment["independentComponents"]
    assert spec["continuation_protocol"]=="asterion.continuation/1" and len(expected)>=2
    assert spec["request"].get("instruction","")==""
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="wp04-measured-scene-") as directory:
        host={**enrollment["schedulerHost"],"journal":str(Path(directory)/"journal")}
        library.task({**host,"operation":"submit","spec":spec})
        for i in range(len(expected)+2):
            # A native session is deliberately reopened for each scene region.
            with library.open(owner,**case["ownerOptions"]) as session:
                session.request({**host,"method":"nativeTask","operation":"run","task":identity})
            observed=library.task({**host,"operation":"state","task":identity})
            checkpoint=observed["checkpoint"]
            state=checkpoint["native_state"]
            if observed["task"]["status"]=="completed":
                break
            assert state["completedRegions"]==i and state["totalRegions"]==len(expected)
            assert not state["outputs"]
            if i==1:
                library.task({**host,"operation":"pause","task":identity,"reason":{"fixture":"after-first-depth-region"}})
                assert library.task({**host,"operation":"state","task":identity})["checkpoint"]==checkpoint
                library.task({**host,"operation":"resume","task":identity})
        assert observed["task"]["status"]=="completed" and state["state"]=="unaccepted-candidate"
        actual=next(row["payload"] for row in state["objects"] if row["id"]==state["construction"])
        assert actual["recoverabilityEvidence"]["resumableRegionCount"]==len(expected)
        assert [row["component"] for row in actual["solidReconstruction"]["components"]]==expected
        assert actual["exportVerification"]["state"]=="verified-structure"
        if fixture_key=="recoverableCalibratedMeasuredScene":
            assert actual["recoverabilityEvidence"]["wholeSceneCalibrationProtection"] is True
            assert actual["recoverabilityEvidence"]["perStageLiveOriginalPinsRechecked"] is True
            assert actual["automaticDepthSourcePlan"]["separateCalibrationOriginalCount"]>=2
            observed_calibrations={source["sha256"]:source["calibrationRegistration"]
                for region in actual["solidReconstruction"]["components"] for source in region["sources"]
                if source["calibrationRegistration"] is not None}
            assert observed_calibrations.keys()==enrollment["independentCameraObservations"].keys()
            for digest,expected_camera in enrollment["independentCameraObservations"].items():
                receipt=observed_calibrations[digest]
                assert receipt["heldoutWorldLandmarksUsedForFitting"] is False
                assert receipt["calibrationPixelsExcludedFromSurfaceAndFreeSpaceEvidence"] is True
                assert receipt["automaticMatching"]["initialization"]=="original-depth-invariant-fit-only"
                assert all(lo<=actual<=hi for row,limits in zip(receipt["registeredProjection"],
                    expected_camera["projectionBands"],strict=True) for actual,(lo,hi) in zip(row,limits,strict=True))
        assert len(state["artifacts"])==1 and state["artifacts"][0]["retainedBytes"] is True
