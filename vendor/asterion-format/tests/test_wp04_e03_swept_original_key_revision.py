"""Future ordinary signed E03 original rig key repair, with independent GLB edit/reopen."""
from copy import deepcopy
from fractions import Fraction
from hashlib import sha256
import json
import math
import os
from pathlib import Path

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import rational, reserved
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_glb import IndependentGLB
from asterion.store import Fault


def _bytes(session,resource,revision,digest,cap,budget,attached=None):
    bound={"resource":resource,"revision":revision,**(attached or {})}
    info=session.resource_info(resource,revision,handle=bound)
    size=info["size"]
    assert 0<size<=cap and info["sha256"]==digest
    with reserved(budget,2*size+65536):
        output=bytearray()
        for block in session.stream(resource,revision,0,size,handle=bound):
            assert len(output)+len(block)<=size
            output.extend(block)
            budget.charge(work=len(block))
        assert len(output)==size and sha256(output).hexdigest()==digest
        return bytes(output)


def _compare(original,edited,truth,budget):
    with IndependentGLB(original,budget,**truth["glbReaderLimits"]) as before, IndependentGLB(
            edited,budget,**truth["glbReaderLimits"]) as after:
        a,z=before.document,after.document
        assert all(a.get(key)==z.get(key) for key in ("scenes","scene","skins","materials","nodes","textures","images","meshes","extensions"))
        assert after.blob[:len(before.blob)]==before.blob
        change=truth["accepted"]
        clip,lane,key=(change[k] for k in ("clip","channel","key"))
        ac,zc=(reader.document["animations"][clip] for reader in (before,after))
        track=ac["channels"][lane]
        assert ac["channels"][:lane]+ac["channels"][lane+1:]==zc["channels"][:lane]+zc["channels"][lane+1:]
        assert all(x==y for x,y in zip(ac["samplers"],zc["samplers"][:len(ac["samplers"])],strict=True))
        assert track["target"]==zc["channels"][lane]["target"]
        joint=track["target"]["node"]
        assert "mesh" not in a["nodes"][joint] and any(joint in skin["joints"] for skin in a["skins"])
        old_clock,old_output=(before.accessor(ac["samplers"][track["sampler"]][field]) for field in ("input","output"))
        revised=zc["samplers"][zc["channels"][lane]["sampler"]]
        assert after.accessor(revised["input"])==old_clock and revised["interpolation"]==ac["samplers"][track["sampler"]]["interpolation"]
        assert revised["interpolation"]=="CUBICSPLINE", "This normal case exercises actual untouched Hermite tangents and a changed weighted joint"
        new_output=after.accessor(revised["output"])
        row=key*3+1
        assert len(new_output)==len(old_output)
        assert old_output[:row]+old_output[row+1:]==new_output[:row]+new_output[row+1:] and old_output[row]!=new_output[row]
        assert tuple(change["expected"])==old_output[row] and tuple(change["value"])==new_output[row]
        positions=truth["withheldMaterialPoints"]
        assert 3<=len(positions)<=16
        seen=set()
        active=False
        for witness in positions:
            time=rational(witness["time"])
            assert time not in seen
            seen.add(time)
            moved=[]
            for which,reader in (("original",before),("edited",after)):
                pose=reader.pose(animation=clip,time=float(time),include_geometry=True)
                found,=(item for item in pose["primitives"] if item["node"]==witness["bodyNode"] and
                    item["primitive"]==witness["primitive"] and item["skinJoints"]>0)
                v=witness["vertex"]
                assert 0<=v<found["vertices"] and math.dist(found["actualPositions"][v],witness[which])<=truth["coordinateToleranceMetres"]
                protected,=(item for item in pose["primitives"] if item["node"]==witness["protectedNode"] and item["primitive"]==0)
                assert math.dist(protected["actualPositions"][0],witness["protectedVertexMetres"])<=truth["coordinateToleranceMetres"]
                moved.append(found["actualPositions"][v])
            active|=math.dist(*moved)>=truth["minimumChangedTravelMetres"]>0
        assert active and any(t not in {Fraction(x[0]) for x in old_clock} for t in seen)
        return len(seen)


def test_future_signed_ordinary_e03_swept_skin_key_reopens_without_changing_original_authority():
    selected=os.environ.get("ASTERION_WP04_E03_SWEPT_ORIGINAL_KEY_CASE")
    if not selected:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual original backed E03, separately signed rig geometry truth and cubic key edits.")
    case=json.loads(Path(selected).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.e03-swept-owned-original-key-case/1"
    assert {"product_execution","independent_evaluation"}<=set(case["phaseGrants"])
    source,receiver,evaluator=(case["files"][name] for name in ("original","geometry","evaluator"))
    assert len({f["namespace"] for f in (source,receiver,evaluator)})==3
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    with library.open(evaluator["path"],**{**evaluator["options"],"revision":evaluator["revision"],"edit":False}) as examiner:
        witnessed=examiner.request({"method":"nativeQuery","operation":"get","kind":"objects","id":case["truthObject"],"pointer":"/payload"})
        assert witnessed["complete"] and witnessed["revision"]==evaluator["revision"]
        record,=witnessed["records"];truth=record["value"]
        assert truth["schema"]=="asterion.wp04.independent-original-swept-key-truth/1" and truth["partition"]=="protected-independent"
        assert truth["sourceRevision"]==source["revision"] and truth["receiverRevision"]==receiver["revision"]
    original=truth["original"]
    approved=case["lease"]
    maximum=case["maximumMediaBytes"]
    with library.open(source["path"],**{**source["options"],"revision":source["revision"]}) as owner:
        now=source["options"]["observedTime"]
        assert now==receiver["options"]["observedTime"] and now<approved["expires"]<=now+3600
        issued=owner.request({"method":"clipIssue","caller":receiver["namespace"],"lease":{"id":approved["id"],
            "namespace":source["namespace"],"revision":source["revision"],"caller":receiver["namespace"],"issuer":source["namespace"],
            "purpose":truth["purpose"],"operations":["query"],"selectors":[{"object":original["resource"],"path":""}],
            "effects":[],"not_before":now,"expires":approved["expires"],"cost":approved["cost"],"retention":["local","export"],
            "epoch":0,"delegate":False,"parent":None}})
        original_bytes=_bytes(owner,original["resource"],source["revision"],original["sha256"],maximum,budget)
    with library.open(receiver["path"],**{**receiver["options"],"revision":receiver["revision"],"compute":True,"edit":False,
            "dependencies":[{"path":source["path"],"revision":source["revision"]}]}) as producer:
        scoped=producer.request({"method":"clipAttach","namespace":source["namespace"],"revision":source["revision"],
            "manifestChunk":issued["manifestChunk"],"policy":{"title":"Pinned original rig", "purpose":truth["purpose"],
                "activeLease":approved["id"],"leases":[{"lease":issued["lease"],"proof":issued["proof"]}],"bindings":{}}})
        handle={"namespace":source["namespace"],"revision":source["revision"],"object":original["resource"],
            **{key:scoped[key] for key in ("lease","lease_epoch","generation")}}
        action={"method":"derivativeAction","object":truth["productionCard"],"action":"produce"}
        form=producer.request({**action,"operation":"prepare"})["actionPrompt"]
        assert form["object"]==truth["productionCard"] and form["revision"]==receiver["revision"]
        assert form["contract"]["id"]=="asterion.e03."+truth["ordinaryOperation"]+"/1"
        inputs={**truth["ordinaryInputs"],"nativeInputs":{"geometry":[handle]},"scene":truth["activeScene"]}
        clean=truth["accepted"]
        denied=deepcopy(clean)
        denied["value"]=truth["constructiveAdverseKey"]
        assert clean["action"]=="set-world-swept-key-value" and clean["value"]!=denied["value"]
        output=producer.request({**action,"operation":"invoke","inputs":{**inputs,"edits":[clean]}})
        rec=producer.request({"method":"nativeQuery","operation":"get","kind":"objects","id":output["construction"],"pointer":"/payload"})
        frozen,=rec["records"];frozen=frozen["value"]
        assert frozen["originalResourcePin"]["sha256"]==original["sha256"]
        assert frozen["canonicalMutation"] is False and frozen["empiricalAcceptance"]=="pending"
        whole,=frozen["independentReopening"]["independentContinuousOriginalWorldGuard"]
        assert whole["reopenedEdited"]["authoredBinary32PoseEnclosure"]==truth["fullAffectedWindow"]
        assert whole["reopenedEdited"]["affectedActualSurfacePrimitives"]>0
        exported=producer.request({"method":"nativeExport","object":output["outputs"][0]["object"],"format":"glb"})
        artifact,=output["artifacts"]
        assert exported["resource"]==artifact["resource"]
        info=producer.resource_info(exported["resource"],receiver["revision"])
        actual=_bytes(producer,exported["resource"],receiver["revision"],info["sha256"],maximum,budget)
        assert _compare(original_bytes,actual,truth,budget)>=3
        with pytest.raises(Fault,match="world sweep|time cell|whole window|narrow-phase cell grant"):
            producer.request({**action,"operation":"invoke","inputs":{**inputs,"edits":[denied]}})
        assert producer.request({"method":"capabilities"})["revision"]==receiver["revision"]
    with library.open(source["path"],**{**source["options"],"revision":source["revision"],"edit":False}) as owner:
        assert _bytes(owner,original["resource"],source["revision"],original["sha256"],maximum,budget)==original_bytes
