"""Deferred structural and actual signed soft-target placement instruments."""
from copy import deepcopy
from fractions import Fraction
import json
import math
import os
from pathlib import Path

import unittest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from asterion.knowledge_providers import Call, I, Program, R
from test_artwork_motion_native import reachable_functions
import test_knowledge_portable
from test_wp04_planar_correction_qualification import _value
from test_wp04_planar_motion_placement import _field_value, _gate, _same, _time
from asterion.knowledge_motion_force_envelope import (
    SOFT_PORT, SOFT_SCHEMA, SOFT_METHOD, owned_soft_target_envelope,
)


def _projection_case():
    op = lambda name,*args: {"op":name,"args":list(args)}
    lit = lambda value: {"op":"constant","value":value}
    clock = lambda n,d: {"numerator":n,"denominator":d}
    phase = [{"value":{"op":"time"},"derivative":lit(1.)}]
    law = op("add",op("mul",lit(7.),op("sub",phase[0]["value"],{"op":"coordinate","index":3})),
             op("mul",lit(2.),op("sub",phase[0]["derivative"],{"op":"velocity","index":3})))
    field = {"units":"px","effect":"soft-trajectory","phaseExpressions":phase,
        "coordinateBinding":{"indices":[3],"scope":"receiver-native"},
        "nativeDriver":{"representation":"native-2d","composition":"additive","basis":"harmonic",
            "stiffness":7.,"damping":2.,"periodInterval":[[1,2],[4,1]],
            "responseRetarget":{"forceUnitScale":2.,"coordinateScale":3.}},
        "forceExpressions":[law],
        "samples":[{"time":clock(1,2),"value":[0.5],"derivative":[1.]},
                   {"time":clock(3,2),"value":[1.5],"derivative":[1.]}]}
    row = {"effectScope":"time-only-soft-target","firstFrame":0,"lastFrameExclusive":1,
        "fadeInFrames":0,"fadeOutFrames":0,"strength":1,"sourceTimeShift":clock(1,2)}
    return {"field":field,"placement":row,"times":[clock(0,1),clock(1,1)]}


def _windowed_projection_case():
    case = _projection_case()
    field, row = case["field"], case["placement"]
    clock = lambda n,d=1: {"numerator":n,"denominator":d}
    grant = {"schema":SOFT_SCHEMA,"method":SOFT_METHOD,"minimumFadeIn":clock(2),
        "minimumFadeOut":clock(2),"maximumGain":0.8,"evidence":["verified-native-motion-root"]}
    field["id"] = "soft-channel"
    field["nativeDriver"][SOFT_PORT] = grant
    row.update(windowedSoft=True,sourceSoftTargetEnvelopes={"soft-channel":grant},
        firstFrame=1,lastFrameExclusive=5,fadeInFrames=2,fadeOutFrames=2,strength=0.6,
        startSeconds=clock(1),stopSeconds=clock(5),fadeInSeconds=clock(2),fadeOutSeconds=clock(2))
    case["times"] = [clock(i) for i in range(7)]
    field["samples"] = [{"time":clock(2*i+1,2),"value":[i+0.5],"derivative":[1.]} for i in range(7)]
    return case


def _evaluate_law(tree,time,q,v):
    """Independent value-only view of the actual emitted authored force tree."""
    op = tree["op"]
    if op=="time":return time
    if op=="constant":return tree["value"]
    if op in ("coordinate","velocity"):
        assert tree["index"]==3
        return q if op=="coordinate" else v
    args = [_evaluate_law(a,time,q,v) for a in tree["args"]]
    if op=="add": return math.fsum(args)
    if op=="sub": return args[0]-args[1]
    if op=="mul": return math.prod(args)
    if op=="div": return args[0]/args[1]
    if op=="min": return min(args)
    if op=="max": return max(args)
    raise AssertionError(op)


class TestNativeSoftTargetAlgebra(unittest.TestCase):
    _seed = test_knowledge_portable.PortableKnowledgeTests._seed
    _public = test_knowledge_portable.PortableKnowledgeTests._public
    setUp = test_knowledge_portable.PortableKnowledgeTests.setUp
    invoke = test_knowledge_portable.PortableKnowledgeTests.invoke
    write_fixture = test_knowledge_portable.PortableKnowledgeTests.write_fixture

    def evaluate(self, name, inputs):
        body = R(result=Call(name, *(I("/" + key) for key in inputs)))
        return self.invoke(Program(body, reachable_functions(name)), inputs, ["result"])["result"]

    def test_only_the_target_clock_changes(self):
        sample = _projection_case()
        native = self.evaluate("artwork.placeSoft.project",sample)
        law = native["forceExpressions"][0]
        spring, damper = law["args"]
        assert spring["args"][0]["value"] == 7.
        assert damper["args"][0]["value"] == 2.
        assert spring["args"][1]["args"][1] == {"op":"coordinate","index":3}
        assert damper["args"][1]["args"][1] == {"op":"velocity","index":3}
        assert spring["args"][1]["args"][0] == {"op":"add","args":[{"op":"time"},{"op":"constant","value":0.5}]}
        assert native["samples"][1]["sourceTime"] == sample["field"]["samples"][1]["time"]
        assert native["samples"][1]["time"] == sample["times"][1]

    def test_no_taper_or_forged_feedback_for_an_absolute_target(self):
        sample = _projection_case()
        changed = deepcopy(sample)
        changed["placement"]["strength"] = 0.4
        with self.assertRaisesRegex(Exception,"unchanged-receiver-feedback-law"):
            self.evaluate("artwork.placeSoft.project",changed)
        changed = deepcopy(sample)
        changed["field"]["forceExpressions"][0]["args"][1]["args"][1]["args"][1]["index"] = 0
        with self.assertRaisesRegex(Exception,"unchanged-receiver-feedback-law"):
            self.evaluate("artwork.placeSoft.project",changed)


    def test_signed_window_attenuates_only_feedback_and_not_the_target_jet(self):
        case = _windowed_projection_case()
        result = self.evaluate("artwork.placeSoft.project",case)
        for t in (0.,0.999,1.,1.001,2.25,2.999,3.,3.001,4.,4.999,5.,5.001,6.):
            gain,_ = _gate(Fraction(t),case["placement"],Fraction(1))
            for q,v in ((-3.,-4.),(20.,6.),(0.,0.)):
                force = _evaluate_law(result["forceExpressions"][0],t,q,v)
                assert math.isclose(force,gain*(7*(t+0.5-q)+2*(1-v)),abs_tol=1e-12)
                if t<=1. or t>=5.:assert force==0.
        for i,sample in enumerate(result["samples"]):
            gain,rate = _gate(i,case["placement"],Fraction(1))
            _same([sample["gain"],sample["gainDerivative"]],[gain,rate])
            assert sample["value"]==case["field"]["samples"][i]["value"]
            assert sample["derivative"]==case["field"]["samples"][i]["derivative"]

    def test_window_does_not_inherit_the_external_force_grant_or_different_sampled_grant(self):
        for mutation in ("wrong-law","different-grant"):
            case = _windowed_projection_case()
            if mutation=="wrong-law":
                case["field"]["nativeDriver"]["forcePlacementEnvelope"] = case["field"]["nativeDriver"].pop(SOFT_PORT)
            else:
                case["placement"]["sourceSoftTargetEnvelopes"] = {"soft-channel":{
                    **case["field"]["nativeDriver"][SOFT_PORT],"maximumGain":0.95}}
            with self.assertRaisesRegex(Exception,"unchanged-receiver-feedback-law"):
                self.evaluate("artwork.placeSoft.project",case)

    def test_soft_authority_enrollment_rejects_missing_actual_evidence_or_a_hidden_state_law(self):
        case = _windowed_projection_case()
        driver = {"effect":"soft-trajectory",**case["field"]["nativeDriver"]}
        evidence = [{"root":"verified-native-motion-root"}]
        assert owned_soft_target_envelope(driver,evidence)["maximumGain"]==0.8
        for rejected,opened in ((driver,[]),({**driver,"stateLaw":[{"op":"coordinate","index":3}]},evidence),
                                ({**driver,"effect":"force"},evidence)):
            with self.assertRaises(OwnedFault):
                owned_soft_target_envelope(rejected,opened)


def _frozen_planar_soft_retiming(variable,windowed):
    filename = os.environ.get(variable)
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent signed E04 soft-trajectory result")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-soft-target-placement-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Native soft-target qualification requires separate execution authorization")
    library = NativeLibrary(case["nativeLibrary"])
    source = case["produced"]
    with library.open(source["package"],**source["openOptions"]) as session:
        motion = _value(session,source,"/payload/motionConstruction")
        verification = _value(session,source,"/payload/motionVerification")
    assert verification["complete"] is True and verification["coherent"] is True
    sampled = motion["sampled"]
    assert sampled["softTrajectoryPlacement"] is True and sampled["externalForcePlacement"] is False
    times = list(map(_time,sampled["times"]))
    placed_sources = [c["placement"] for c in sampled["calls"] if c["placement"]]
    assert len(placed_sources) >= 2 and any(_time(row["speed"]) != 1 for row in placed_sources)
    assert all(row["effectScope"]=="time-only-soft-target" for row in placed_sources)
    if windowed:
        assert any(row.get("windowedSoft") and row["firstFrame"]>0 and row["lastFrameExclusive"]<len(times)-1
                   and row["fadeInFrames"]>=2 and row["fadeOutFrames"]>=2 and row["strength"]<1 for row in placed_sources)
        grants = {}
        for owner in case["targetSources"]:
            with library.open(owner["package"],**owner["openOptions"]) as session:
                drivers = _value(session,owner,"/payload/data/motion/drivers")
            grants[owner["namespace"],owner["revision"]] = {key:d.get(SOFT_PORT) for key,d in drivers.items()}
    else:
        assert all(row["strength"]==1 and not row.get("windowedSoft") for row in placed_sources)
    solved = motion["solved"]
    assert solved["converged"] is True
    assert solved["externalForcePlacementObservation"] is None
    receipt = solved["softTrajectoryPlacementObservation"]
    assert receipt["retimedTargetOnly"] is True and receipt["receiverFeedbackPreserved"] is True
    assert receipt["betweenStepForceBalanceProved"] is False
    retained = solved["continuousPhysicalSourceLawEnvelope"]
    assert retained["state"] == "proved" and retained["scope"] == "soft-source-feedback"
    assert retained["dynamicalBalanceProved"] is False and retained["constraintReactionsIncluded"] is False
    if windowed:
        assert receipt["feedbackEnvelopeVerification"] == "independent-ordinal-Bernstein-gain-and-gain-rate"
        assert receipt["targetJetAttenuated"] is False and receipt["attenuationAppliesToBothFeedbackTerms"] is True
    saw_exterior = saw_attacking = saw_releasing = False
    local_loads = (solved.get("physicalCorrection") or {}).get("loads")
    spring_was_used = damping_was_used = overlapping = False
    for i,frame in enumerate(solved["nativeMechanicalCycle"]["frames"],1):
        assert frame["step"] == i-1 and frame["forceVerification"]["state"] == "converged"
        assert _time(frame["integration"]["sourceClock"]["end"]) == times[i]
        q,v = frame["state"]["coordinates"], frame["state"]["velocity"]
        baseline = [0.] * len(q)
        if local_loads and local_loads["firstStep"] <= i <= local_loads["lastStep"]:
            baseline = local_loads["values"][i-local_loads["firstStep"]]
        summed = [[load] for load in baseline]
        pins = [set() for _ in q]
        for call in sampled["calls"]:
            pin = call["pin"]
            assert pin in receipt["sourcePins"]
            placement = call["placement"] or {}
            shift = _time(placement["sourceTimeShift"]) if placement else Fraction(0)
            raw = {f["id"]:f for f in call["invocation"]["result"]["fields"]}
            for placed in call["fields"]:
                field = raw[placed["id"]]
                driver = field["nativeDriver"]
                assert field["coordinateBinding"] == placed["coordinateBinding"]
                actual_ratio = driver["responseRetarget"]["forceUnitScale"]/driver["responseRetarget"]["coordinateScale"]
                k,d = (driver["responseRetarget"][x]*actual_ratio for x in ("stiffness","damping"))
                assert k==placed["nativeDriver"]["stiffness"] and d==placed["nativeDriver"]["damping"]
                gain, gain_rate = 1.,0.
                if placement.get("windowedSoft"):
                    grant = grants[pin["namespace"],pin["revision"]][field["id"]]
                    assert grant == driver[SOFT_PORT] == placement["sourceSoftTargetEnvelopes"][field["id"]]
                    gain, gain_rate = _gate(i,placement,times[1]-times[0])
                    saw_exterior |= gain==0. and gain_rate==0.
                    saw_attacking |= gain_rate>0.
                    saw_releasing |= gain_rate<0.
                    _same([placed["samples"][i]["gain"],placed["samples"][i]["gainDerivative"]],[gain,gain_rate])
                target,target_rate = _field_value(driver,times[i]+shift)
                _same(target,placed["samples"][i]["value"])
                _same(target_rate,placed["samples"][i]["derivative"])
                for j,desired,velocity in zip(field["coordinateBinding"]["indices"],target,target_rate,strict=True):
                    spring, damper = gain*k*(desired-q[j]),gain*d*(velocity-v[j])
                    if abs(spring)>1e-8:spring_was_used=True
                    if abs(damper)>1e-8:damping_was_used=True
                    if abs(spring+damper)>1e-8:pins[j].add((pin["namespace"],pin["revision"]))
                    summed[j].append(spring+damper)
        overlapping |= any(len(group)>=2 for group in pins)
        _same(frame["forceVerification"]["evaluatedForces"],[math.fsum(row) for row in summed])
    assert spring_was_used and damping_was_used and overlapping

    if windowed:
        assert saw_exterior and saw_attacking and saw_releasing


def test_frozen_planar_soft_retiming_preserves_same_state_feedback_on_two_actual_sources():
    _frozen_planar_soft_retiming("ASTERION_WP04_SOFT_TARGET_PLACEMENT_QUALIFICATION_CASE",False)


def test_frozen_planar_soft_window_uses_only_enrolled_feedback_gains():
    _frozen_planar_soft_retiming("ASTERION_WP04_SOFT_TARGET_WINDOW_QUALIFICATION_CASE",True)
