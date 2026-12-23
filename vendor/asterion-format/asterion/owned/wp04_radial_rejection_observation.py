"""Independent D09 one-variable adverse operation, bound to actual native dispatch."""
from copy import deepcopy
from fractions import Fraction

from .contracts import OwnedFault, canonical, digest
from .conformance import reserved
from .native_evaluation import observed_fingerprint
from .native_experiments import exact_pointer
from .wp04_depth_observation import number


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture", "D09 adverse radial intervention: "+detail)


def _replace_pointer(value,pointer,replacement):
    parent,_,tail=pointer.rpartition("/")
    container=exact_pointer(value,parent) if parent else value
    key=tail.replace("~1","/").replace("~0","~")
    if isinstance(container,list):
        if not key.isascii() or not key.isdecimal() or str(int(key))!=key or int(key)>=len(container):
            _fail("rejected probe must replace an existing exact radius slot")
        container[int(key)]=replacement
    elif isinstance(container,dict) and key in container:
        container[key]=replacement
    else:
        _fail("rejected probe must replace an existing exact radius slot")


def observe_d09_radial_rejection(execution,truth,budget):
    keys={"acceptedRequest","probedRadiusPointer","fixedShaftRadiusPointer","fixedClearancePointer","maximumRequestBytes"}
    if not isinstance(truth,dict) or set(truth)!=keys:
        _fail("freeze the actual accepted request and the three metric slots before execution")
    maximum=truth["maximumRequestBytes"]
    request=truth["acceptedRequest"]
    if (type(maximum) is not int or not 1<=maximum<=8<<20 or not isinstance(request,dict)
            or request.get("method") not in {"nativeInvoke","derivativeInvoke","derivativeAction","nativeTask","derivativeTask"}):
        _fail("a bounded source request to the actual constructor is required")
    pointers=[truth[name] for name in ("probedRadiusPointer","fixedShaftRadiusPointer","fixedClearancePointer")]
    if (any(not isinstance(p,str) or not p.startswith("/") or len(p)>1024 for p in pointers)
            or len(set(pointers))!=3):
        _fail("radial edit, preserved shaft and fixed clearance must be distinct exact input paths")
    expected=(Fraction(14,1000),Fraction(10,1000),Fraction(3,1000))
    with reserved(budget,maximum*8+65536):
        actual=canonical(request)
        if len(actual)>maximum:
            _fail("frozen request exceeds the granted independent byte scope")
        budget.charge(work=len(actual)*12+256)
        radii=tuple(number(exact_pointer(request,p)) for p in pointers)
        if any(abs(a-b)>Fraction(1,10**12) for a,b in zip(radii,expected,strict=True)):
            _fail("accepted request does not match the independently frozen worked radii and clearance")
        adverse=deepcopy(request)
        _replace_pointer(adverse,pointers[0],.012)
        if number(exact_pointer(adverse,pointers[0]))-radii[1]>=radii[2]:
            _fail("the prospective single-field edit does not independently violate clearance")
        steps=execution.get("steps",{})
        accepted=steps.get("construct",{})
        rejected=steps.get("adverse",{})
        pos,neg=accepted.get("observation",{}),rejected.get("observation",{})
        pos_result,result=accepted.get("result"),rejected.get("result",{})
        source=execution.get("files",{}).get("surface",{})
        if (source.get("profile")!="E03" or not source.get("namespace") or not source.get("revision")
                or any(row.get("actualNativeDispatch") is not True
                       or row.get("nativeRequestMethod")!=request["method"]
                       or row.get("sourceNamespace")!=source["namespace"]
                       or row.get("sourceRevision")!=source["revision"] for row in (pos,neg))):
            _fail("both cases require actual native dispatch from the same exact E03 source revision")
        if (pos.get("requestDigest")!=digest(request) or pos.get("operation")!=request["method"]
                or pos.get("nativeOperation")!=request.get("operation") or pos.get("expectedFailureObserved") is True
                or not isinstance(pos_result,dict) or pos_result.get("actualError") is not None):
            _fail("the accepted comparison needs the exact successful native construction")
        accepted_digest=observed_fingerprint(pos_result,budget)
        if pos.get("resultDigest")!=accepted_digest:
            _fail("the retained accepted result differs from the actual native dispatch")
        if (neg.get("requestDigest")!=digest(adverse) or neg.get("expectedFailureObserved") is not True
                or neg.get("actualCode")!="E_EVIDENCE" or result.get("actualError")!="E_EVIDENCE"
                or "radial clearance" not in str(result.get("message","")).casefold()):
            _fail("actual native rejection did not execute the exact single-field under-clearance intervention")
    return {"actualAcceptedRadiusMetres":float(radii[0]),"actualAdverseRadiusMetres":.012,
            "actualAcceptedResultSha256":accepted_digest,
            "actualPreservedShaftRadiusMetres":float(radii[1]),"actualFixedMinimumClearanceMetres":float(radii[2]),
            "actualRejectedBeforeExport":True}
