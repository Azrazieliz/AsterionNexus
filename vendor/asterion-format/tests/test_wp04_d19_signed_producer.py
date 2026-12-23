"""Future D19 source fixture: actual private signed matrix-to-Rodrigues revision.

Requires an existing real E04 package, two genuinely enrolled K06 clips and
an explicitly authorized disposable publication grant. No artifact is made
at import time. This fixture is not a replacement for the E04 producer.
"""
from copy import deepcopy
from hashlib import sha256
import json
import os
from pathlib import Path
import shutil
import tempfile
import time

from asterion.native_host import NativeLibrary, Fault
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_d19_producer import OPERATION, d19_publication_request
from asterion.owned.wp04_d19_signed_replacement import observe_signed_replacement
from asterion.owned.wp04_replacement_observation import observe_motion_replacement


def test_d19_source_authoring_builds_the_exact_enrolled_stable_export(tmp_path):
    import pytest

    namespace="e870fcb5-b0a2-4bfc-a5c4-afc9cbcec924"
    config={"namespace":namespace,
            "mechanismObject":namespace+":1f660bd3-a5d9-43a8-88ae-fd49ff3e470b",
            "programObject":namespace+":fb3bd184-048f-459c-a680-003992f746fd",
            "publication":{},"exportPolicy":{}}
    target=tmp_path/"host-selected.asterion"
    old=d19_publication_request(config,"a"*64,target,"matrix")
    new=d19_publication_request(config,"b"*64,target,"rodrigues")
    assert OPERATION=="animation.d19-hinge-transform/ordinary"
    assert old["exports"]==new["exports"] and set(old["exports"])=={OPERATION}
    assert old["exports"][OPERATION]["contract"]["fidelity"]=={
        name:{"lower":{"numerator":0,"denominator":1},"upper":{"numerator":1,"denominator":denominator}}
        for name,denominator in (("position_error_m",10**8),("velocity_error_m_per_s",10**7))}
    assert old["chunks"]==new["chunks"]
    assert old["records"]["objects"]!=new["records"]["objects"]
    assert old["expectedRevision"]!=new["expectedRevision"] and not target.exists()
    with pytest.raises(OwnedFault,match="distinct owned"):
        d19_publication_request({**config,"programObject":config["mechanismObject"]},"a"*64,target,"matrix")


def _pinned_digest(path, cap):
    fingerprint,extent=sha256(),0
    with path.open("rb") as source:
        for copy in iter(lambda:source.read(1<<20),b""):
            extent+=len(copy)
            if extent>cap:
                raise OwnedFault("resource_exhausted","D19 original fixture copy exceeds its source grant")
            fingerprint.update(copy)
    return fingerprint.hexdigest()


def _result(session, clip):
    source=deepcopy(clip["source"])
    # The caller supplies real owner-issued clip authorization. This check
    # never generates a lease ID or widens its namespace/selection.
    attached=session.request(deepcopy(clip["attach"]))
    assert attached["attached"] is True and all(attached[k]==source[k] for k in ("namespace","revision","lease"))
    return {**source,"generation":attached["generation"],"lease_epoch":attached["lease_epoch"]}


def _invoke(library, target, revision, opts, clip, inputs):
    # Mount only the actual selected original K06 revision on this receiving
    # fixture invocation, not every dependency on the user's computer.
    selected={"path":clip["path"],"revision":clip["source"]["revision"]}
    dependencies=[*opts.get("dependencies",[]),selected]
    with library.open(target, **{**opts,"revision":revision,"dependencies":dependencies}) as session:
        source=_result(session,clip)
        supplied=deepcopy(inputs)
        for key in ("phase","time"):
            value=supplied[key]
            if isinstance(value,list):
                supplied[key]={"numerator":value[0],"denominator":value[1]}
        query={"method":"nativeInvoke","operation":OPERATION,
               "inputs":{**supplied,"motion":source},"budget":opts["budget"]}
        return session.request(query)


def test_d19_future_producer_replaces_the_actual_signed_receiver_program():
    from types import SimpleNamespace
    source=os.environ.get("ASTERION_WP04_D19_PRODUCER_CASE")
    if not source:
        raise OwnedFault("unacquired_acceptance_case","D19 real private E04 and K06 case is not enrolled")
    case=json.loads(Path(source).read_text(encoding="utf-8"))
    if (case.get("schema")!="asterion.wp04.d19-producer/1" or case.get("executionAuthorized") is not True
            or case.get("testPublicationGrant") is not True):
        raise OwnedFault("execution_not_authorized","D19 requires authorized private fixture publication and execution")
    library=NativeLibrary(case["nativeLibrary"])
    original=Path(case["existingE04"])
    clips={role:case["clips"][role] for role in ("motion","unfamiliar")}
    original_paths={role:Path(clip["path"]) for role,clip in clips.items()}
    for role,clip in clips.items():
        assert _pinned_digest(original_paths[role],case["maximumSourceBytes"])==clip["sha256"]
    assert _pinned_digest(original,case["maximumSourceBytes"])==case["existingE04Sha256"]
    assert (clips["motion"]["source"]["namespace"],clips["motion"]["source"]["revision"]) != (
        clips["unfamiliar"]["source"]["namespace"],clips["unfamiliar"]["source"]["revision"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d19-") as directory:
        root=Path(directory)
        active=root/"e04.asterion"
        shutil.copyfile(original,active)
        old=library.construct(d19_publication_request(case,case["existingE04Revision"],active,"matrix",
            retained_role_frame=case.get("retainedRoleFrame")))
        predecessor=root/"retained-e04.asterion"
        shutil.copyfile(active,predecessor)
        new=library.construct(d19_publication_request(case,old["revision"],active,"rodrigues",
            retained_role_frame=case.get("retainedRoleFrame")))
        budget=Budget(**case["observationBudget"])
        paths={"animation":active,"predecessor":predecessor}
        revisions={"animation":new["revision"],"predecessor":old["revision"]}
        profiles={role:SimpleNamespace(namespace=case["namespace"],options=case["publication"]) for role in paths}
        signed=observe_signed_replacement(paths,revisions,profiles,OPERATION,budget,
                 case["readGrant"],time.monotonic()+case["wallSeconds"])
        assert signed["active"]["body"]==signed["predecessor"]["body"]
        assert signed["active"]["programPayloadSha256"]!=signed["predecessor"]["programPayloadSha256"]
        actual_paths={**paths,**original_paths}
        actual_closures={role:_pinned_digest(path,case["maximumSourceBytes"]) for role,path in actual_paths.items()}
        for role,clip in clips.items():
            assert actual_closures[role]==clip["sha256"]
        steps={}
        for stage,target,revision,clip,args in (
            ("before",predecessor,old["revision"],clips["motion"],case["known"]),
            ("after",active,new["revision"],clips["motion"],case["known"]),
            ("unfamiliar",active,new["revision"],clips["unfamiliar"],case["novel"]),
            ("history",active,old["revision"],clips["motion"],case["known"])):
            result=_invoke(library,target,revision,case["opening"],clip,args)
            steps[stage]={"result":result,"observation":{"operation":"nativeInvoke","nativeReceipt":result["receipt"]}}
        steps["d19-signed-replacement"]={"result":signed,"observation":{"operation":"independent_signed_export_replacement"}}
        bad={**case["known"],"role":"incompatible-grant"}
        try:
            _invoke(library,active,new["revision"],case["opening"],clips["motion"],bad)
        except Fault as fault:
            assert fault.code==case["expectedRejectedCode"]
            steps["adverse"]={"result":{"actualError":fault.code,"message":str(fault)},
                             "observation":{"expectedFailureObserved":True,"actualCode":fault.code}}
        else:
            raise AssertionError("D19 actual incompatible role unexpectedly dispatched")
        # Use actual byte fingerprints for all immutable representations,
        # including both foreign sources, rather than a candidate success bit.
        files={role:{"namespace":case["namespace"],"profile":"E04","revision":revisions[role]} for role in paths}
        files.update({role:{**clip["source"],"profile":"K06"} for role,clip in clips.items()})
        truth={"pointers":{stage:"/result" for stage in ("before","after","unfamiliar","history")},
               "phase":[1,8],"role":"hinge","maximumPositionError":case["positionError"],
               "maximumVelocityError":case["velocityError"],"unfamiliar":case["independentNovelWitness"]}
        native={"files":files,"steps":steps,"receiverUnchanged":True,"receiversBefore":actual_closures,
                "receiversAfter":{role:_pinned_digest(path,case["maximumSourceBytes"]) for role,path in actual_paths.items()}}
        measured=observe_motion_replacement(native,truth,budget)
        assert measured["actualSignedMechanismReplacement"]["actualNativeDispatchComparisons"]==4
        assert _pinned_digest(original,case["maximumSourceBytes"])==case["existingE04Sha256"]
