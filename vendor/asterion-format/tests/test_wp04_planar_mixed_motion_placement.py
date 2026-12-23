"""Deferred independent instruments for actual co-authored mixed planar loads."""
from copy import deepcopy
from fractions import Fraction
import json
import math
import os
from pathlib import Path
import unittest

from asterion.knowledge_motion_force_envelope import PORT, SCHEMA, METHOD, SOFT_PORT
from asterion.knowledge_providers import Call, I, Program, R
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_artwork_motion_native import reachable_functions
from test_wp04_planar_correction_qualification import _value
from test_wp04_planar_motion_placement import _field_value, _gate, _same, _time
from test_wp04_planar_soft_motion_placement import _windowed_projection_case
import test_knowledge_portable


def _clock(n,d=1):
    return {"numerator":n,"denominator":d}


def _same_clip():
    soft = _windowed_projection_case()["field"]
    force_grant = {**soft["nativeDriver"][SOFT_PORT],"schema":SCHEMA,"method":METHOD}
    force = {"id":"wind","effect":"force","nativeDriver":{"basis":"harmonic","composition":"additive",
        "periodInterval":[[1,2],[4,1]],PORT:force_grant}}
    handle = {"namespace":"pinned-mixed-owner","revision":"owner-revision-1","operation":"actual-motion-sample"}
    return {"placements":[{"schema":"asterion.planar-motion-placement/1","sourceIndex":0,"source":handle,
        "firstFrame":1,"lastFrameExclusive":5,"fadeInFrames":2,"fadeOutFrames":2,"phaseOffset":_clock(1,2),
        "speed":_clock(2),"strength":0.6}],
        "artwork":{"dynamics":{}},
        "sources":[{"source":handle,"pin":handle,"observation":{"result":{"fields":[soft,force]}},
            "profile":{"payload":{"data":{"motion":{"drivers":{soft["id"]:soft["nativeDriver"],force["id"]:force["nativeDriver"]}}}}}}],
        "duration":_clock(6),"count":6,"delay":_clock(1)}


class TestNativeMixedLoadAlgebra(unittest.TestCase):
    _seed = test_knowledge_portable.PortableKnowledgeTests._seed
    _public = test_knowledge_portable.PortableKnowledgeTests._public
    setUp = test_knowledge_portable.PortableKnowledgeTests.setUp
    invoke = test_knowledge_portable.PortableKnowledgeTests.invoke
    write_fixture = test_knowledge_portable.PortableKnowledgeTests.write_fixture

    def evaluate(self,name,inputs):
        body = R(result=Call(name,*(I("/"+key) for key in inputs)))
        return self.invoke(Program(body,reachable_functions(name)),inputs,["result"],
            nullable=("loads",) if name=="artwork.placeForce.verify-cycle" else ())["result"]

    def test_one_mixed_clip_separates_two_authorities_and_refuses_cross_grants(self):
        case = _same_clip()
        row, = self.evaluate("artwork.place.admit",case)
        assert row["effectScope"]=="mixed-additive-physical-motion"
        assert set(row["sourceForceEnvelopes"])=={"wind"}
        assert set(row["sourceSoftTargetEnvelopes"])=={"soft-channel"}
        missing = deepcopy(case)
        missing["sources"][0]["profile"]["payload"]["data"]["motion"]["drivers"]["soft-channel"].pop(SOFT_PORT)
        with self.assertRaisesRegex(Exception,"trimmed-soft-target"):
            self.evaluate("artwork.place.admit",missing)
        forbidden = deepcopy(case)
        forbidden["sources"][0]["observation"]["result"]["fields"].append({"id":"floor","effect":"hard-contact"})
        with self.assertRaisesRegex(Exception,"hard-contact-or-hidden-state-law"):
            self.evaluate("artwork.place.admit",forbidden)

    def test_observer_uses_one_actual_state_and_does_not_read_external_load_as_a_target(self):
        case = _same_clip()
        pin = case["sources"][0]["pin"]
        soft,force = case["sources"][0]["observation"]["result"]["fields"]
        soft["nativeDriver"].update(stiffness=3.,damping=2.)
        for field,value,rate in ((soft,12.,6.),(force,4.,0.)):
            field.update(source=pin,coordinateBinding={"indices":[0],"scope":"receiver-native"},
                samples=[{"time":_clock(0),"value":[value],"derivative":[rate]},
                         {"time":_clock(1),"value":[value],"derivative":[rate]}])
        frame = {"step":0,"state":{"coordinates":[10.],"velocity":[2.]},
            "integration":{"sourceClock":{"start":_clock(0),"end":_clock(1)}},
            "forceVerification":{"state":"converged","evaluatedForces":[18.]}}
        case = {"sampled":{"externalForcePlacement":True,"softTrajectoryPlacement":True,
            "times":[_clock(0),_clock(1)],"fields":[{**f,"sourceIndex":0} for f in (soft,force)],
            "calls":[{"pin":pin,"invocation":{"result":{"source":pin,"fields":[soft,force]}}}]},
            "cycle":{"frames":[frame]},"coordinates":1,"forceScales":[1.],"loads":None}
        result = self.evaluate("artwork.placeForce.verify-cycle",case)
        assert result["maximumScaledDifference"]==0 and result["sharedGeneralizedCoordinates"]==[0]
        frame["forceVerification"]["evaluatedForces"]=[14.]
        with self.assertRaisesRegex(Exception,"source-sampled-physical-laws"):
            self.evaluate("artwork.placeForce.verify-cycle",case)


def test_frozen_mixed_additive_laws_share_actual_solved_coordinates_with_distinct_ramps():
    name = os.environ.get("ASTERION_WP04_MIXED_PHYSICAL_PLACEMENT_QUALIFICATION_CASE")
    if not name:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent signed mixed E04 physical outcome")
    case = json.loads(Path(name).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-mixed-physical-placement-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Native mixed-law qualification requires a separate execution phase")
    library = NativeLibrary(case["nativeLibrary"])
    source = case["produced"]
    with library.open(source["package"],**source["openOptions"]) as session:
        motion = _value(session,source,"/payload/motionConstruction")
        status = _value(session,source,"/payload/motionVerification")
    assert status["complete"] is True and status["coherent"] is True
    sampled,solved = motion["sampled"],motion["solved"]
    assert sampled["externalForcePlacement"] and sampled["softTrajectoryPlacement"] and solved["converged"]
    report = solved["mixedPhysicalPlacementObservation"]
    assert report["coupledPhysicalTerms"]=="additive-external-loads-and-own-soft-feedback"
    assert report["continuousDiscretizationErrorProved"] is False
    assert solved["externalForcePlacementObservation"] is None
    continuous = report["continuousExternalContributionWindow"]
    assert continuous["state"]=="proved" and continuous["unexaminedCoupledAddendCount"]>0
    assert "excludes-soft-feedback" in continuous["scope"]
    assert continuous["continuousPhysicalIntegrationProved"] is False
    combined_envelope = solved["continuousPhysicalSourceLawEnvelope"]
    assert combined_envelope["state"]=="proved" and combined_envelope["scope"]=="external-and-soft-source-law-resultant"
    assert combined_envelope["dynamicalBalanceProved"] is False and combined_envelope["discreteActuatorLoadsIncluded"] is False
    clocks = list(map(_time,sampled["times"]))
    overlap = set()
    ramp_checked = {"force":False,"soft-trajectory":False}
    local_loads = (solved.get("physicalCorrection") or {}).get("loads")
    for step,frame in enumerate(solved["nativeMechanicalCycle"]["frames"],1):
        assert frame["step"]==step-1 and frame["forceVerification"]["state"]=="converged"
        q,v = frame["state"]["coordinates"],frame["state"]["velocity"]
        subtotal = [[0.] for _ in q]
        if local_loads and local_loads["firstStep"]<=step<=local_loads["lastStep"]:
            subtotal = [[x] for x in local_loads["values"][step-local_loads["firstStep"]]]
        effects = [set() for _ in q]
        for call in sampled["calls"]:
            placement = call["placement"] or {}
            shift = _time(placement["sourceTimeShift"]) if placement else Fraction(0)
            pin = call["pin"]
            assert pin in report["sourcePins"]
            originals = {row["id"]:row for row in call["invocation"]["result"]["fields"]}
            for placed in call["fields"]:
                original = originals[placed["id"]]
                driver = original["nativeDriver"]
                kind = original["effect"]
                assert placed["effect"]==kind and placed["coordinateBinding"]==original["coordinateBinding"]
                windowed = placement.get("windowedSoft" if kind=="soft-trajectory" else "windowedForce")
                gain, dgain = _gate(step,placement,clocks[1]-clocks[0]) if windowed else (1.,0.)
                ramp_checked[kind] |= abs(dgain)>0.
                if windowed:
                    grant_key,row_key = (SOFT_PORT,"sourceSoftTargetEnvelopes") if kind=="soft-trajectory" else (PORT,"sourceForceEnvelopes")
                    assert placement[row_key][original["id"]]==driver[grant_key]
                value,rate = _field_value(driver,clocks[step]+shift)
                for k,x,dx in zip(original["coordinateBinding"]["indices"],value,rate,strict=True):
                    force = gain*x
                    if kind=="soft-trajectory":
                        force = gain*(driver["stiffness"]*(x-q[k])+driver["damping"]*(dx-v[k]))
                    if abs(force)>1e-8:effects[k].add(kind)
                    subtotal[k].append(force)
        _same(frame["forceVerification"]["evaluatedForces"],[math.fsum(row) for row in subtotal])
        overlap.update(k for k,terms in enumerate(effects) if len(terms)==2)
    assert overlap and overlap.issubset(report["sharedGeneralizedCoordinates"])
    assert all(ramp_checked.values())
    delay = clocks[1]-clocks[0]
    native = solved["nativeMechanicalCycle"]
    retained = [native["initial"]]+[row["state"] for row in native["frames"]]
    for i in range(len(clocks)-1):
        for fraction in (Fraction(3,8),Fraction(4,7)):
            ordinal = i+fraction
            actual = clocks[0]+ordinal*delay
            force = [[] for _ in continuous["channels"]]
            rate = [[] for _ in continuous["channels"]]
            feedback = [[] for _ in combined_envelope["channels"]]
            u,dt = float(fraction),float(clocks[i+1]-clocks[i])
            q,v = [],[]
            for a,a_dot,z,z_dot in zip(retained[i]["coordinates"],retained[i]["velocity"],
                                      retained[i+1]["coordinates"],retained[i+1]["velocity"],strict=True):
                # Independent Hermite power form; not the native Bernstein path machinery.
                m0,m1 = a_dot*dt,z_dot*dt
                c2,c3 = 3*(z-a)-2*m0-m1,2*(a-z)+m0+m1
                q.append(a+u*(m0+u*(c2+u*c3)))
                v.append((m0+u*(2*c2+3*u*c3))/dt)
            for call in sampled["calls"]:
                placement = call["placement"] or {}
                gain,dgain = _gate(ordinal,placement,delay) if placement.get("windowedForce") else (1.,0.)
                shift = _time(placement["sourceTimeShift"]) if placement else Fraction(0)
                for raw in call["invocation"]["result"]["fields"]:
                    driver = raw["nativeDriver"]
                    values,rates = _field_value(driver,actual+shift)
                    if raw["effect"]=="force":
                        for k,f,df in zip(raw["coordinateBinding"]["indices"],values,rates,strict=True):
                            force[k].append(gain*f)
                            rate[k].append(gain*df+dgain*f)
                    else:
                        weight = _gate(ordinal,placement,delay)[0] if placement.get("windowedSoft") else 1.
                        for k,target,velocity in zip(raw["coordinateBinding"]["indices"],values,rates,strict=True):
                            feedback[k].append(weight*(driver["stiffness"]*(target-q[k])+driver["damping"]*(velocity-v[k])))
            for k,row in enumerate(continuous["channels"]):
                for key,terms in (("force",force[k]),("timeDerivative",rate[k])):
                    a,z = row[key]; y = math.fsum(terms)
                    epsilon = 2e-12*max(1.,abs(a),abs(z),abs(y))
                    assert a-epsilon<=y<=z+epsilon
            for k,row in enumerate(combined_envelope["channels"]):
                for key,terms in (("softFeedback",feedback[k]),("sourceLawResultant",feedback[k]+force[k])):
                    a,z = row[key]; y = math.fsum(terms)
                    epsilon = 2e-10*max(1.,abs(a),abs(z),abs(y))
                    assert a-epsilon<=y<=z+epsilon
