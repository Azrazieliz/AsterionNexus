"""Future actual K01 provisional anatomical edit, signed reopen and direct E03 use."""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import json
import os
import tempfile

import pytest

from asterion.knowledge_character_edit_publication import READ, SLOT_POINTER, SPATIAL_SCHEMA, STAGE
from asterion.native_host import NativeLibrary
from asterion.owned.conformance import reserved, strict_json
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_package import IndependentPackageReader, Limits
from asterion.owned.wp04_k01_inferred_edit_observation import observe_adjusted_k01
from asterion.store import Fault


def read(session,identity,pointer="/payload"):
    reply=session.request({"method":"nativeQuery","operation":"get","kind":"objects","id":identity,"pointer":pointer})
    assert reply["complete"] and len(reply["records"])==1
    row=reply["records"][0]
    assert row["id"]==identity and row["pointer"]==pointer and row["present"] is True
    return row["value"]


def invoke(session,operation,inputs):
    return session.request({"method":"nativeInvoke","operation":operation,"inputs":inputs})["result"]


def load_binary(session,handle,expected_sha,maximum,budget):
    ident,pin=handle["resource"],handle["revision"]
    info=session.resource_info(ident,pin,handle=handle)
    assert info["sha256"]==expected_sha and 0<info["size"]<=maximum
    maximum_size=info["size"]
    with reserved(budget,2*maximum_size+65536):
        result=bytearray()
        for octets in session.stream(ident,pin,0,maximum_size,handle=handle):
            assert len(result)+len(octets)<=maximum_size
            budget.charge(work=len(octets))
            result.extend(octets)
        assert len(result)==maximum_size and sha256(result).hexdigest()==expected_sha
        return bytes(result)


def package_pin(file,budget,maximum,*,revision=None):
    opening=file["options"]
    pin=file["revision"] if revision is None else revision
    with Path(file["path"]).open("rb") as source, IndependentPackageReader(source,budget,revision=pin,
            trusted_keys=opening["trustedKeys"],revoked_keys=opening.get("revokedKeys",()),
            minimum_epoch=opening.get("minimumEpochs",{}),limits=Limits(read_bytes=maximum,closure_bytes=maximum)) as reader:
        report=reader.report()
        assert report["authority"]=="authorized-for-observation"
        assert report["namespace"]==file["namespace"] and report["revision"]==pin
        closure=reader.closure()
        assert closure["complete"]
        return report["signedManifestChunk"],closure["closureDigest"]


def test_future_actual_inferred_k01_owner_adjustment_preserves_calibrated_originals_and_exports_editable_3d():
    selected=os.environ.get("ASTERION_WP04_K01_INFERRED_ADJUSTMENT_CASE")
    if not selected:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual backed editable K01, a signed independent original case and compatible E03 producer")
    case=json.loads(Path(selected).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.k01-inferred-edit-original-observation/1"
    assert {"product_execution","independent_evaluation","private_fixture_construction"}<=set(case["phaseGrants"])
    k01,e03,independent=(case["files"][role] for role in ("character","geometry","independent"))
    assert len({f["namespace"] for f in (k01,e03,independent)})==3
    assert not e03["options"].get("dependencies") and k01["options"]["edit"] is True
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    maximum=case["maximumClosureBytes"]
    starts={k["namespace"]:package_pin(k,budget,maximum) for k in (k01,e03,independent)}
    with library.open(independent["path"],**{**independent["options"],"revision":independent["revision"],"edit":False}) as authority:
        truth=read(authority,case["independentObservation"])
        assert truth["schema"]=="asterion.wp04.k01-heldout-inferred-shape-measurement/1"
        assert truth["canonicalCharacter"]==k01["namespace"] and truth["sourceHead"]==k01["revision"]
        assert truth["geometryReceiver"]==e03["revision"] and truth["sourcePartition"]=="protected-independent"
        assert 2<=len(truth["depthCaptures"])<=8
        counted=set()
        roots=set()
        captures=[]
        with reserved(budget, sum(row["maximumBytes"] for row in truth["depthCaptures"])*64):
            for entry in truth["depthCaptures"]:
                assert 0<entry["maximumBytes"]<=case["maximumOriginalDepthBytes"]
                actual=read(authority,entry["object"])
                evidence=actual["captureAuthority"]
                assert actual["resource"]==entry["resource"] and evidence["mediaSha256"]==entry["sha256"]
                assert evidence["partition"]=="heldout" and evidence["measurementState"]=="source-asserted-measured"
                assert evidence["evidenceRoot"]==entry["evidenceRoot"] and evidence["calibration"]
                assert evidence["sourceWork"] and entry["sha256"] not in counted and entry["evidenceRoot"] not in roots
                counted.add(entry["sha256"]);roots.add(entry["evidenceRoot"])
                raw=load_binary(authority,{"resource":entry["resource"],"revision":independent["revision"]},
                    entry["sha256"],entry["maximumBytes"],budget)
                captures.append((entry,strict_json(raw,budget)))
            assert not counted.intersection(truth["constructionSourceMediaSha256"])
            assert not roots.intersection(truth["constructionEvidenceRoots"])
            with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-k01-adjustment-") as tmp:
                _run_saved_adjustment(library,case,k01,e03,truth,captures,budget,Path(tmp),starts)
    assert {k["namespace"]:package_pin(k,budget,maximum) for k in (k01,e03,independent)}==starts


def _run_saved_adjustment(library,case,k01,e03,truth,captures,budget,root,starts):
    private=root/"character.asterion"
    total=0
    with Path(k01["path"]).open("rb") as source, private.open("xb") as dest:
        while block:=source.read(1<<20):
            total+=len(block)
            assert total<=case["maximumClosureBytes"]
            budget.charge(work=len(block),output=len(block))
            dest.write(block)
    old=k01["revision"]
    edit=truth["edit"]
    controls={name:edit[name] for name in ("component","region","displacementMetres","fadeDistanceMetres")}
    protected=truth["originalObjects"]
    with library.open(private,**{**k01["options"],"revision":old}) as owner:
        original=invoke(owner,"character.surface.read-editable-reconstruction",{"request":{}})
        assert original["source"]["evidenceRoot"] in truth["constructionEvidenceRoots"]
        assert original["source"]["candidateDigest"]==truth["retainedOriginalCandidateDigest"]
        immutable={r["object"]:read(owner,r["object"],r["pointer"]) for r in protected}
        body=next(row for row in original["asset"]["components"] if row["id"]==controls["component"])
        strict=truth["protectedRegion"]
        assert strict in body["faceLabels"] and strict not in {label for row in original["inferredEditRegions"]
            if row["component"]==controls["component"] for label in row["faceLabels"]}
        def patch(values):
            staged=invoke(owner,STAGE,{"request":values,"revision":old})
            assert staged["published"] is False and staged["canonicalMutation"] is False
            proposal=staged["patch"]
            assert proposal["expected_revision"]==old and len(proposal["targets"])==1
            assert proposal["targets"][0]["pointer"]==SLOT_POINTER
            return proposal
        denied=patch({**controls,"region":strict})
        with pytest.raises(Fault,match="only an actual editable inferred region"):
            owner.request({"method":"nativeStagePatch","expected":old,"patch":denied})
        assert owner.request({"method":"capabilities"})["revision"]==old
        good=patch(controls)
        slot=good["targets"][0]["id"]
        previous=read(owner,slot,SLOT_POINTER)
        staged=owner.request({"method":"nativeStagePatch","expected":old,"patch":good})
        assert staged["status"]=="staged" and staged["published"] is False
        assert read(owner,slot,SLOT_POINTER)==previous
        with pytest.raises(Fault,match="canonical publication grant"):
            owner.request({"method":"nativeCommitPatch","expected":old,"patchId":staged["patchId"]})
        commit=owner.request({"method":"nativeCommitPatch","expected":old,"patchId":staged["patchId"],"publicationGrant":True})
        assert commit["status"]=="committed" and commit["published"] is True and commit["revision"]!=old
    new=commit["revision"]
    owner_options={**k01["options"],"revision":new}
    held={"path":str(private),"namespace":k01["namespace"],"revision":new,"options":owner_options}
    new_manifest,new_content=package_pin(held,budget,case["maximumClosureBytes"])
    assert (new_manifest,new_content)!=starts[k01["namespace"]]
    purpose="independent ordinary E03 use of actual signed owner-adjusted frozen K01"
    authority=truth["clipAuthority"]
    with library.open(private,**owner_options) as owner:
        assert all(read(owner,r["object"],r["pointer"])==immutable[r["object"]] for r in protected)
        retained=read(owner,slot,SLOT_POINTER)
        adjusted=invoke(owner,READ,{"request":{"candidateDigest":retained["digest"]}})
        assert adjusted["asset"]==retained["body"]["adjustment"]["asset"] and adjusted["asset"]!=original["asset"]
        assert retained["body"]["original"]["candidateDigest"]==original["source"]["candidateDigest"]
        assert adjusted["bindingGeometryDigest"]!=original["bindingGeometryDigest"]
        assert adjusted["attachmentCorrespondenceDigest"]!=original["attachmentCorrespondenceDigest"]
        assert adjusted["reconstructionIdentity"]==original["reconstructionIdentity"]
        assert adjusted["inferenceAndEvidence"]["originalObservationsReverified"] is False
        assert adjusted["inferenceAndEvidence"]["canonicalClaim"] is False
        assert adjusted["canonicalMutation"] is False and adjusted["receiverTrainingRequired"] is False
        portable=deepcopy(adjusted["spatialSceneSource"])
        assert portable["schema"]==SPATIAL_SCHEMA and portable["handle"]=={"namespace":k01["namespace"],"revision":new,"object":slot}
        now=owner_options["observedTime"]
        assert now==e03["options"]["observedTime"] and now<authority["expires"]<=now+3600
        lease={"id":authority["id"],"namespace":k01["namespace"],"revision":new,"caller":e03["namespace"],"issuer":k01["namespace"],
            "purpose":purpose,"operations":["query"]}
        lease.update(selectors=[{"object":slot,"path":SLOT_POINTER}],effects=[],not_before=now,expires=authority["expires"],
                     cost=authority["cost"],retention=["local","export"],delegate=False,epoch=0,parent=None)
        grant=owner.request({"method":"clipIssue","caller":lease["caller"],"lease":lease})
        assert grant["receiverUnchanged"] and grant["manifestChunk"]==new_manifest and grant["lease"]==lease
    # A new clean receiver has only the published K01 dependency. No original
    # fitter, evaluator, model update or alternate replacement input is loaded.
    open_e03={**e03["options"],"revision":e03["revision"],"compute":True,"edit":False,
        "dependencies":[{"path":str(private),"revision":new}]}
    with library.open(e03["path"],**open_e03) as receiver:
        attached=receiver.request({"method":"clipAttach","namespace":k01["namespace"],"revision":new,"manifestChunk":new_manifest,
            "policy":{"title":"Owner-adjusted Character","purpose":purpose,"activeLease":lease["id"],
                "leases":[{"lease":grant["lease"],"proof":grant["proof"]}],"bindings":{}}})
        portable["handle"].update({k:attached[k] for k in ("lease","lease_epoch","generation")})
        inputs={**truth["ordinaryE03Inputs"],"nativeEditableCharacterScene":portable,"revision":e03["revision"]}
        assert set(inputs)=={"instruction","seed","deterministic","nativeEditableCharacterScene","revision"}
        call=truth["ordinaryE03Operation"]
        assert call.startswith("produce/from-character/")
        result=invoke(receiver,call,inputs)
        assert result["state"]=="unaccepted-candidate"
        artifacts=result["artifacts"]
        assert len(artifacts)==1 and artifacts[0]["mime"]=="model/gltf-binary"
        artifact=artifacts[0]
        octets=artifact["bytes"]["nativeBytes"]
        assert 0<len(octets)<=truth["maximumGlbBytes"]
        construction=next(row["payload"] for row in result["objects"] if row["id"]==result["construction"])
        assert construction["exportVerification"]["sourceSha256"]==artifact["sha256"]
        assert construction["nativeCharacterSource"]["revision"]==new
        assert construction["nativeCharacterSource"]["ownerAdjustedFrozenGeometry"] is True
        assert construction["nativeCharacterSource"]["measuredWholeBodyClaim"] is False
        assert construction["receiverTrainingRequired"] is False
        with reserved(budget,len(octets)*2):
            raw=bytes(octets)
            assert sha256(raw).hexdigest()==artifact["sha256"]
            actual=observe_adjusted_k01(original["asset"],adjusted["asset"],raw,captures,truth,budget)
        assert actual["actualMovedNativeVertices"]>0
        assert actual["actualHiddenIntersections"]>=2 and actual["actualConventionalTriangles"]>1
        assert actual["reconstructedShapeValidatedAsNewOriginal"] is False
        assert receiver.request({"method":"capabilities"})["revision"]==e03["revision"]
        with pytest.raises(Fault,match="signed-original-bound-adjustment"):
            counterfeit={**portable,"candidateDigest":original["source"]["candidateDigest"]}
            invoke(receiver,call,{**inputs,"nativeEditableCharacterScene":counterfeit})


def test_future_ordinary_e03_exports_bounded_higher_order_actual_signed_adjusted_character():
    from asterion.knowledge_character_edit_publication import PORTABLE_EXPORT
    from asterion.owned.wp04_k01_portable_projection_observation import observe_portable_character
    selected=os.environ.get("ASTERION_WP04_K01_E03_PORTABLE_DIFFUSE_CASE")
    if not selected:
        raise OwnedFault("unacquired_acceptance_case","Enroll signed original-bound adjusted K01 and direct E03/standalone diffuse conformance case")
    case=json.loads(Path(selected).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.signed-e03-character-diffuse-view/1"
    assert {"product_execution","independent_evaluation","private_fixture_construction"}<=set(case["phaseGrants"])
    k01,e03,evaluator=(case["files"][r] for r in ("character","geometry","evaluator"))
    assert len({f["namespace"] for f in (k01,e03,evaluator)})==3
    budget=Budget(**case["observationBudget"])
    max_package=case["maximumClosureBytes"]
    pins=[package_pin(f,budget,max_package) for f in (k01,e03,evaluator)]
    library=NativeLibrary(case["nativeLibrary"])
    grant=case["clipAuthority"]
    approved=case["conformance"]
    with library.open(evaluator["path"],**{**evaluator["options"],"revision":evaluator["revision"],"edit":False}) as authority:
        truth=read(authority,case["independentObservation"])
        assert truth["schema"]=="asterion.wp04.heldout-signed-e03-diffuse-projection-truth/1"
        assert truth["protectedIndependent"] and truth["characterRevision"]==k01["revision"] and truth["receiverRevision"]==e03["revision"]
    paths={r:truth[r] for r in ("nativeEditableCharacterScene","nativeCharacterPortableView")}
    assert paths["nativeEditableCharacterScene"]["operation"]==READ and paths["nativeCharacterPortableView"]["operation"]==PORTABLE_EXPORT
    with library.open(k01["path"],**{**k01["options"],"revision":k01["revision"]}) as owner:
        body=invoke(owner,READ,{"request":{"candidateDigest":truth["candidateDigest"]}})
        core=body["asset"]
        assert body["source"]["candidateDigest"]==truth["candidateDigest"]
        assert body["bindingGeometryDigest"]==truth["geometryDigest"]
        assert body["attachmentCorrespondenceDigest"]==truth["attachmentDigest"]
        assert core["geometryProvenance"]["originalObservationsReverified"] is False
        now=k01["options"]["observedTime"]
        assert now==e03["options"]["observedTime"] and now<grant["expires"]<=now+3600
        issued=owner.request({"method":"clipIssue","caller":e03["namespace"],"lease":{
            "id":grant["id"],"namespace":k01["namespace"],"revision":k01["revision"],"caller":e03["namespace"],"issuer":k01["namespace"],
            "purpose":truth["purpose"],"operations":["query","invoke"],"selectors":[{"object":v["mechanism"],"path":""} for v in paths.values()],
            "effects":[],"not_before":now,"expires":grant["expires"],"cost":grant["cost"],"retention":["local","export"],
            "delegate":False,"epoch":0,"parent":None}})
    options={**e03["options"],"revision":e03["revision"],"compute":True,"edit":False,
        "dependencies":[{"path":f["path"],"revision":f["revision"]} for f in (k01,evaluator)]}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-e03-character-export-") as tmp, library.open(
            e03["path"],**options) as receiver:
        joined=receiver.request({"method":"clipAttach","namespace":k01["namespace"],"revision":k01["revision"],
            "manifestChunk":pins[0][0],"policy":{"title":"Exact frozen Character","purpose":truth["purpose"],"activeLease":grant["id"],
                "leases":[{"lease":issued["lease"],"proof":issued["proof"]}],"bindings":{}}})
        route={k:joined[k] for k in ("namespace","revision","lease","lease_epoch","generation")}
        assert route["namespace"]==k01["namespace"] and route["revision"]==k01["revision"]
        production={"method":"derivativeAction","operation":"prepare","object":truth["productionCard"],"action":"produce"}
        def offers():
            response=receiver.request(production)
            return {row["id"]:row["offers"] for row in response["actionPrompt"]["cooperationSlots"]}
        assert not any(offers()[key] for key in paths), "Unsigned cooperation must not substitute for independent conformance"
        for i,(key,path) in enumerate(paths.items()):
            journal=Path(tmp)/str(i);journal.mkdir(mode=0o700)
            result=receiver.request({"method":"nativeConformance","operation":"evaluate","executionAuthorized":True,
                "evaluationGrant":True,"object":truth["productionCard"],"slot":key,"source":{**route,"operation":path["operation"]},
                "suite":path["suite"],"attach":True,"journal":str(journal),"evaluator":{"namespace":evaluator["namespace"],
                    "revision":evaluator["revision"],"signingKeyFile":approved["signingKeyFile"]},**approved["limits"]})
            assert result["complete"] and result["receiverParametersModified"] is False and result["canonicalPublication"] is False
        controls=deepcopy(truth["ordinaryInputs"])
        assert not set(paths)&set(controls)
        bound={}
        available=offers()
        for key,path in paths.items():
            entry,=(o for o in available[key] if o["operation"]==path["operation"] and o["mechanism"]==path["mechanism"])
            assert entry["profile"]=="K01" and entry["binding"]["sourceRevision"]==k01["revision"]
            bound[key]={field:entry[field] for field in (*route,"operation","binding")}
        result=receiver.request({**production,"operation":"invoke","inputs":{**controls,**bound}})
        native=read(receiver,result["construction"])
        proof=native["exportVerification"]
        assert proof["state"]=="verified-independent-source-face-projection"
        assert proof["nativeEditableStateRetained"] and proof["conventionalMeshEqualsNativeEditableTopology"] is False
        assert proof["source"]["candidateDigest"]==truth["candidateDigest"]
        assert native["receiverTrainingRequired"] is False and native["surfaceSourceAsset"]["components"]==core["components"]
        assert native["asset"]["materials"]==native["surfaceSourceAsset"]["materials"]==core["materials"]
        artifact,=result["artifacts"]
        produced=receiver.request({"method":"nativeExport","object":result["outputs"][0]["object"],"format":"glb"})
        resource=produced["resource"]
        assert resource==artifact["resource"] and produced["mime"]=="model/gltf-binary"
        data=load_binary(receiver,{"resource":resource,"revision":e03["revision"]},proof["sourceSha256"],case["maximumGlbBytes"],budget)
        witness=observe_portable_character(data,core,proof["scope"],truth["displayLimits"],budget)
        assert witness["higherOrderFaces"]>=truth["minimumHigherOrderFaces"]>0
        assert witness["observedActualColors"]>0 and native["empiricalAcceptance"]=="pending"
        assert receiver.request({"method":"capabilities"})["revision"]==e03["revision"]
    assert [package_pin(f,budget,max_package) for f in (k01,e03,evaluator)]==pins
