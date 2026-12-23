"""Future independent D19 compatibility source regressions."""
from copy import deepcopy
import math

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_replacement_observation import observe_motion_replacement


def case():
    angle=math.sqrt(.005)
    omega=.1*math.pi/math.sqrt(2)
    point=[.4*math.cos(angle),.4*math.sin(angle),0.]
    derivative=[-.4*math.sin(angle)*omega,.4*math.cos(angle)*omega,0.]
    original={"source":{"namespace":"hinge","revision":"exact-motion-pin","object":"source","lease":"retained-lease"},
              "position":point,"velocity":derivative,"phase":[1,8],"role":"hinge"}
    unfamiliar={"source":{"namespace":"unseen","revision":"exact-second-pin","object":"alternate","lease":"second-lease"},
                "position":[.2,.3,.4],"velocity":[-.1,.1,.2],"phase":[1,4],"role":"hinge"}
    names=("before","after","unfamiliar","history")
    steps={name:{"result":{"actual":deepcopy(unfamiliar if name=="unfamiliar" else original)}} for name in names}
    steps["adverse"]={"result":{"actualError":"E_BINDING","message":"actual incompatible role binding"},
                      "observation":{"expectedFailureObserved":True,"actualCode":"E_BINDING"}}
    files={"animation":{"namespace":"animation", "profile":"E04","revision":"new-receiver"},
           "predecessor":{"namespace":"animation","profile":"E04","revision":"old-receiver"},
           "motion":{"namespace":"hinge","profile":"K06","revision":"exact-motion-pin"},
           "unfamiliar":{"namespace":"unseen","profile":"K06","revision":"exact-second-pin"}}
    closures={key:row["revision"] for key,row in files.items()}
    state={"steps":steps,"files":files,"receiverUnchanged":True,"receiversBefore":closures,"receiversAfter":deepcopy(closures)}
    truth={"pointers":{name:"/actual" for name in names},"phase":[1,8],"maximumPositionError":.00001,
           "maximumVelocityError":.00001,"role":"hinge","unfamiliar":{"phase":[1,4],
               "role":"hinge","position":[.2,.3,.4],"velocity":[-.1,.1,.2]}}
    return state,truth


@pytest.mark.parametrize("defect",(None,"velocity","retargeted-lease","different-role","changed-history","false-failure","forgotten-closure"))
def test_d19_independent_replacement_must_preserve_source_phase_velocity_and_predecessor(defect):
    state,truth=case()
    steps=state["steps"]
    budget=Budget(1<<20,10_000,0)
    if defect is None:
        result=observe_motion_replacement(state,truth,budget)
        assert result["actualPredecessorReplayUnchanged"] is True
        assert result["actualUnfamiliarMotionExercised"] is True
        return
    if defect=="velocity":
        steps["after"]["result"]["actual"]["velocity"]=[0.,0.,0.]
    elif defect=="retargeted-lease":
        steps["after"]["result"]["actual"]["source"]["lease"]="different"
    elif defect=="different-role":
        steps["unfamiliar"]["result"]["actual"]["role"]="unrelated"
    elif defect=="changed-history":
        steps["history"]["result"]["actual"]["position"][0]+=.000001
    elif defect=="false-failure":
        steps["adverse"]["result"]["message"]="unrelated resource exhaustion"
    else:
        state["receiversAfter"]["motion"]="changed-clip"
    with pytest.raises(OwnedFault):
        observe_motion_replacement(state,truth,budget)


def signed_dispatch_case(defect=None):
    state,truth=case()
    steps=state["steps"]
    cached={"namespace":"animation","revision":"old-receiver","mechanism":"signed-operation-old",
            "contract":"shared-contract","body":"old-wrapper","programPayloadSha256":"old-typed-body",
            "signedManifestChunk":"old-manifest"}
    active={**cached,"revision":"new-receiver","mechanism":"signed-operation-new",
            "body":"new-wrapper","programPayloadSha256":"new-typed-body"}
    steps["d19-signed-replacement"]={"observation":{"operation":"independent_signed_export_replacement"},
        "result":{"operation":"animation.hinge-transform","active":active,"predecessor":cached,"history":cached}}
    for stage,file in (("before",cached),("after",active),("unfamiliar",active),("history",cached)):
        envelope=steps[stage]["result"]
        pin=envelope["actual"]["source"]
        receipt={"fuel":42,"hostWork":80}
        envelope.update({key:file[key] for key in ("namespace","revision","mechanism")})
        envelope.update(receipt=receipt,dependencies=[{**pin,"leaseOperation":"invoke",
                        "caller":file["namespace"],"consumerRevision":file["revision"]}])
        steps[stage]["observation"]={"operation":"nativeInvoke","nativeReceipt":deepcopy(receipt)}
    if defect=="wrong-dispatch":
        steps["after"]["result"]["mechanism"]="signed-operation-old"
    elif defect=="merely-echoed-motion-pin":
        steps["unfamiliar"]["result"]["dependencies"]=[]
    elif defect=="wrong-consumer":
        steps["history"]["result"]["dependencies"][0]["consumerRevision"]="new-receiver"
    elif defect=="summary-only":
        steps["after"]["observation"]["nativeReceipt"]={"complete":True}
    return state,truth


@pytest.mark.parametrize("defect",(None,"wrong-dispatch","merely-echoed-motion-pin","wrong-consumer","summary-only"))
def test_d19_signed_operator_binding_rejects_misdispatch_and_echoed_motion_authority(defect):
    native,truth=signed_dispatch_case(defect)
    budget=Budget(1<<20,100_000,0)
    if defect is None:
        result=observe_motion_replacement(native,truth,budget)["actualSignedMechanismReplacement"]
        assert result["actualNativeDispatchComparisons"]==4
        assert result["actualPredecessorProgram"]!=result["actualReplacementProgram"]
    else:
        with pytest.raises(OwnedFault):
            observe_motion_replacement(native,truth,budget)


def test_d19_typed_program_reads_the_real_dispatch_data_not_a_label():
    from asterion.owned.independent_package import Limits
    from asterion.owned.package import native_dispatch_body
    from asterion.owned.wp04_d19_signed_replacement import _dispatch_program
    original="a0000000-0000-4000-8000-000000000000:10000000-0000-4000-8000-000000000000"
    impostor="a0000000-0000-4000-8000-000000000000:20000000-0000-4000-8000-000000000000"
    native=native_dispatch_body(original,max_input_bytes=65536,kernel="native.program")
    budget=Budget(1<<20,100_000,0)
    _dispatch_program(native,original,budget,Limits())
    with pytest.raises(OwnedFault,match="different typed owned program"):
        _dispatch_program(native,impostor,budget,Limits())
    assert budget.reservations==0


def test_actual_signed_d19_operator_and_history_reopen_from_enrolled_packages():
    import json
    import os
    from pathlib import Path
    from types import SimpleNamespace
    import time
    from asterion.owned.wp04_d19_signed_replacement import observe_signed_replacement

    source=os.environ.get("ASTERION_WP04_D19_SIGNED_CASE")
    if not source:
        raise OwnedFault("unacquired_acceptance_case","D19 requires independently enrolled actual signed E04 artifacts")
    case=json.loads(Path(source).read_text(encoding="utf-8"))
    if case.get("schema")!="asterion.wp04.d19-signed-reopen/1" or case.get("phaseGrant")!="independent_evaluation":
        raise OwnedFault("execution_not_authorized","D19 signed artifact reopening requires the separately enrolled phase")
    paths,files,revisions={},{},{}
    for role in ("animation","predecessor"):
        pin=case["files"][role]
        paths[role]=Path(pin["path"])
        files[role]=SimpleNamespace(namespace=pin["namespace"],options=pin["trustOptions"])
        revisions[role]=pin["revision"]
    budget=Budget(**case["observationBudget"])
    actual=observe_signed_replacement(paths,revisions,files,case["operation"],budget,
                                     case["readGrant"],time.monotonic()+case["wallSeconds"])
    assert actual["predecessor"]==actual["history"]
    assert actual["active"]["contract"]==actual["predecessor"]["contract"]
    assert (actual["active"]["body"],actual["active"]["programPayloadSha256"]) != (
        actual["predecessor"]["body"],actual["predecessor"]["programPayloadSha256"])
    assert budget.reservations==0
