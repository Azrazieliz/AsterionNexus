"""D20 exact signed acquired E08 parameter proof, independent of the runtime."""
import re

from .contracts import OwnedFault
from .d14_identification_trials import _identity as semantic_id
from .independent_package import chunk_ref, expect, uint
from .wp03_visual_trials import eq,result_path

KEY="D20OwnedParameter"
STAGE="omitted-weight"
DIGEST=re.compile(r"[a-f0-9]{64}").fullmatch


def fail(message):
    raise OwnedFault("incomplete_d20_owned_parameter",message)


def canonical(spec,owner,omitted):
    if (not isinstance(spec,dict) or set(spec)!={"mechanism","parameter","model","span"}
            or not semantic_id(spec["mechanism"],owner) or not isinstance(spec["parameter"],str)
            or not 1<=len(spec["parameter"])<=256 or not isinstance(spec["model"],str) or not DIGEST(spec["model"])
            or type(spec["span"]) is not int or spec["span"]<0 or not isinstance(omitted,str) or not DIGEST(omitted)):
        fail("Exact signed E08 mechanism, acquired model, parameter and one typed byte span must be independently pinned")
    return dict(spec)


def proof(reader,spec,omitted,kind,size):
    report=reader.report()
    scope=canonical(spec,report["namespace"],omitted)
    if report["profile"]!="E08" or report["authority"]!="authorized-for-observation" or kind!=6:
        fail("Ordinary closure failure alone does not establish a missing acquired E08 parameter")
    with reader.semantic_record("mechanisms",scope["mechanism"]) as mechanism:
        if mechanism is None or expect(mechanism.field("type"),"text")!="owned:learned-closure":
            fail("D20 omitted bytes must belong to an actual signed learned closure")
        payload=mechanism.field("payload")
        if (expect(payload.field("origin"),"text")!="asterion-developed"
                or expect(payload.field("acquisitionState"),"text") not in {"trained_candidate","accepted"}
                or expect(payload.field("nativeModelRevision"),"text")!=scope["model"]):
            fail("D20 cannot use untrained, foreign or mismatched parameter provenance")
        learned=payload.field("parameterAcquisition").field(scope["parameter"])
        if (uint(learned.field("updates"))<=0 or not expect(learned.field("evidence"),"array")
                or not expect(learned.field("objectives"),"array")):
            fail("Mechanism must exercise this actual parameter and retain nonempty acquisition evidence and objectives")
        descriptor=payload.field("parameters").field(scope["parameter"])
        if expect(descriptor.field("dtype"),"text")!="<f4":
            fail("D20 independent parameter instrument needs the enrolled exact f32le byte layout")
        shape=expect(descriptor.field("shape"),"array")
        if not 1<=len(shape)<=32:
            fail("D20 acquired weight shape is empty or outside its bound")
        total=uint(descriptor.field("bytes"))
        expected=4
        for axis in shape:
            expected*=uint(axis)
            if not 0<expected<=total:
                fail("D20 acquired parameter shape disagrees with its signed bytes")
        spans=expect(descriptor.field("chunks"),"array")
        if expected!=total or not 0<=scope["span"]<len(spans):
            fail("D20 omitted span is outside the actual acquired parameter layout")
        if len(spans)>reader.limits.closure_chunks:
            fail("D20 acquired parameter span roster exceeds the independent grant")
        extent=0
        count=0
        for index,span in enumerate(spans):
            reader.budget.charge(work=1)
            address,type_,length=chunk_ref(span)
            extent+=length
            if type_!=6 or not length or extent>total:
                fail("D20 signed weight spans do not retain exact typed physical bytes")
            if index==scope["span"]:
                if address.hex()!=omitted or length!=size:
                    fail("D20 omission is not the independent selection for this exact learned parameter")
                count+=1
        if extent!=total or count<1:
            fail("D20 omitted bytes were not part of the actual acquired mechanism parameter")
    return {**scope,"ownedParameter":True,"profile":"E08","removedDigest":omitted,"typedRawBytes":size}


def verify_route(request,frozen,truth):
    worked=frozen.get("workedObservations",{}).get("D20",{})
    declares=KEY in truth or "owned_weight_deletion_rejected" in worked or "empty_store_closure" in worked
    if not declares:
        return None
    if (frozen.get("profile")!="E08" or frozen.get("gate")!="G10" or frozen.get("fixtures")!=["D20"]
            or worked.get("owned_weight_deletion_rejected")!="indexed_exhaustive_equivalence"
            or worked.get("empty_store_closure")!="indexed_exhaustive_equivalence"):
        fail("Exact D20 omission authority must stay bound to the independent E08 fixture")
    experiment=request.get("experiments",{}).get("candidate",{})
    rows=[row for row in experiment.get("steps",[]) if row.get("id")==STAGE]
    omitted=truth.get("missingOwnedWeight")
    scope=truth.get(KEY)
    if (not isinstance(scope,dict) or len(rows)!=1 or rows[0].get("kind")!="closureVariant"
            or rows[0].get("file")!="recognition" or rows[0].get("omittedDigest")!=omitted
            or rows[0].get("ownedParameter")!=scope):
        fail("Omitting an arbitrary closure chunk cannot stand in for loss of the specified learned weight")
    return scope


def checks(scope):
    root="/ownedParameter"
    return [eq(result_path(STAGE,root+"/ownedParameter"),True),eq(result_path(STAGE,root+"/profile"),"E08"),
            *[eq(result_path(STAGE,root+"/"+key),value) for key,value in scope.items()]]
