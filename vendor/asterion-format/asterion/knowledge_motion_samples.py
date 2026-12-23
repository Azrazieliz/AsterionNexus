"""Owned sampled observations of a Motion's actual retargeted time fields.

The continuous source law remains available through ``mechanical-fields``.
This operation is the direct artwork boundary: the Motion, rather than a
receiver-specific prompt or embedding, evaluates its own phase law on the
receiver's exact native clock. The endpoint is retained for seam observation
and is never described as an extra playback frame.
"""
from __future__ import annotations

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Both, Require, Range, Merge, Program, motion_program_functions,
)
from .knowledge_motion import _rational


SAMPLE_INPUTS = ["times", "start", "end", "receiver", "correspondence", "receiverState",
    "correspondenceState", "drivers", "periods", "intensities"]
SAMPLE_OUTPUTS = ["state", "clock", "fields", "retargeting", "source", "receiverModified",
    "sourceAuthorityUnchanged", "empiricalAcceptance"]


def sample_contract():
    """One exact contract shared by the owning source and actual receiver slot."""
    from .knowledge_providers import ordinary_contract
    result = ordinary_contract("motion", "sample-fields", SAMPLE_INPUTS, SAMPLE_OUTPUTS,
        nullable=["receiver", "correspondence", "receiverState", "correspondenceState", "drivers", "periods", "intensities"])
    result.update(id="asterion.motion.sample-fields/2", version=2)
    result["inputs"]["times"].update(semantic_id="asterion:motion/sample-times", native_type="asterion:motion-sample-times")
    return result


def compile_motion_samples(mechanical_operation):
    functions = motion_program_functions()
    inputs = {name: G(I(), "/" + name, C(None)) if name == "intensities" else I("/" + name) for name in SAMPLE_INPUTS if name != "times"}
    called = {"op": "native.invoke", "request": R(operation=C(mechanical_operation), revision=C("self"), inputs=R(**inputs))}
    clock = Map(I("/times"), _rational(V("item")))
    ordered = Fold(V("times"), R(previous=V("start"), first=C(True), valid=C(True)),
        R(previous=V("item"), first=C(False), valid=Both(G(V("acc"), "/valid"),
            T(G(V("acc"), "/first"), Q("ge", V("item"), G(V("acc"), "/previous")),
                Q("gt", V("item"), G(V("acc"), "/previous"))), Q("le", V("item"), V("end")))))
    sample = L([("value", Call("motion.field-rational", G(V("field"), "/nativeDriver"), V("time")))],
        R(time=V("time"), value=G(V("value"), "/value"), derivative=G(V("value"), "/derivative")))
    mapped = Filter(G(V("evaluated"), "/retargeting/mapped", C([])), Q("eq", G(V("item"), "/id"), G(V("field"), "/id")))
    field = L([("mapped", mapped)], Merge(V("field"), R(samples=Map(V("times"), sample, "time"),
        transfer=T(Q("eq", Len(V("mapped")), C(0)), C(None),
            Require(Q("eq", Len(V("mapped")), C(1)), At(V("mapped"), C(0)), "unique-actual-sampled-Motion-transfer")))))
    body = L([("start", _rational(I("/start"))), ("end", _rational(I("/end"))), ("times", clock)],
        Require(Both(Q("gt", V("end"), V("start")), Q("gt", Len(V("times")), C(0))),
            L([("ordered", ordered)], Require(G(V("ordered"), "/valid"),
                L([("invoked", called), ("evaluated", G(V("invoked"), "/result"))],
                    R(state=T(Q("eq", G(V("evaluated"), "/state"), C("native-continuous-fields")),
                        C("native-sampled-fields"), G(V("evaluated"), "/state")),
                        clock=Merge(G(V("evaluated"), "/clock"), R(times=V("times"),
                            endpointIsObservation=C(True), duplicatePlaybackEndpoint=C(False))),
                        fields=Map(G(V("evaluated"), "/fields"), field, "field"),
                        retargeting=G(V("evaluated"), "/retargeting"), source=G(V("evaluated"), "/source"),
                        receiverModified=C(False), sourceAuthorityUnchanged=C(True), empiricalAcceptance=C("required"))),
                "ordered-actual-Motion-observation-clock")), "positive-actual-Motion-observation-domain"))
    return Program(body, functions)
