"""Deferred independent readback of a real two-Motion native planar composition."""
from fractions import Fraction
import json
import math
import os
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_wp04_planar_correction_qualification import _value


def _time(row):
    return Fraction(row["numerator"],row["denominator"])


def _same(actual, expected):
    assert len(actual)==len(expected)
    assert all(math.isclose(a,b,abs_tol=1e-8,rel_tol=1e-8) for a,b in zip(actual,expected,strict=True))


def _harmonic(driver,time):
    rate = Fraction(*driver["period"])
    phi = (float(time/rate)+driver.get("phase",0.0))%1
    value = list(driver["offset"])
    slope = [0.0]*len(value)
    for row in driver["harmonics"]:
        frequency = math.tau*row["order"]/float(rate)
        theta = math.tau*row["order"]*phi
        for i,(s,c) in enumerate(zip(row["sin"],row["cos"],strict=True)):
            value[i] += s*math.sin(theta)+c*math.cos(theta)
            slope[i] += frequency*(s*math.cos(theta)-c*math.sin(theta))
    return value,slope


def _catmull_rom(driver,time):
    """Independent adjacent-control segment form, not the native radial tree."""
    controls = driver["controls"]
    phase = (float(time/Fraction(*driver["period"]))+driver.get("phase",0.0))*len(controls)
    segment = math.floor(phase)
    u = phase-segment
    du = len(controls)/float(Fraction(*driver["period"]))
    values, rates = [], []
    for a,b,c,d in zip(*(controls[(segment+i)%len(controls)] for i in (-1,0,1,2)),strict=True):
        first, second, third = (c-a)/2, a-2.5*b+2*c-d/2, (-a+3*b-3*c+d)/2
        values.append(b+u*(first+u*(second+u*third)))
        rates.append(du*(first+u*(2*second+3*u*third)))
    return values, rates


def _field_value(driver,time):
    if driver["basis"] == "periodic-cubic":
        return _catmull_rom(driver,time)
    assert driver["basis"] == "harmonic"
    return _harmonic(driver,time)


def _gate(index, row, delay):
    start,stop = row["firstFrame"],row["lastFrameExclusive"]
    a,z = row["fadeInFrames"],row["fadeOutFrames"]
    strength = row["strength"]
    if not start < index < stop:
        return 0.,0.
    if start+a <= index <= stop-z:
        return strength,0.
    if index < start+a:
        u,dt = Fraction(index-start,a),a*delay
    else:
        u,dt = Fraction(stop-index,z),-z*delay
    return strength*float(3*u**2-2*u**3), strength*float((6*u-6*u**2)/dt)


def test_frozen_two_clipped_motions_use_native_shifted_phase_and_actual_product_rule_velocity():
    filename = os.environ.get("ASTERION_WP04_PLANAR_MOTION_PLACEMENT_QUALIFICATION_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze the actual signed two-Motion E04 placement output")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-planar-motion-placement-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Native placement readback requires the separately authorized execution phase")
    library = NativeLibrary(case["nativeLibrary"])
    source = case["produced"]
    with library.open(source["package"],**source["openOptions"]) as session:
        motion = _value(session,source,"/payload/motionConstruction")
        proof = _value(session,source,"/payload/motionVerification")
    assert proof["complete"] is True and proof["coherent"] is True
    assert len(proof["sources"]) >= 2
    sampled = motion["sampled"]
    times = list(map(_time,sampled["times"]))
    duration = _time(sampled["duration"])
    delay = times[1]-times[0]
    placements = [call for call in sampled["calls"] if call["placement"] is not None]
    assert len(placements) == 2 and placements[0]["pin"] != placements[1]["pin"]
    assert len({(call["placement"]["firstFrame"],call["placement"]["lastFrameExclusive"]) for call in placements}) == 2
    assert any(_time(call["placement"]["speed"])!=1 for call in placements)
    expected_by_source = {}
    for call in placements:
        place = call["placement"]
        assert place["sourcePin"] == call["pin"]
        raw = call["invocation"]["result"]
        assert raw["source"] == call["pin"]
        assert raw["receiverModified"] is False and raw["sourceAuthorityUnchanged"] is True
        transfer = raw["retargeting"]
        assert transfer["receiver"] == call["correspondence"]["receiver"]
        assert transfer["source"] == call["pin"] and transfer["receiverModified"] is False
        for field in raw["fields"]:
            assert field["receiver"] == transfer["receiver"]
            assert field["transfer"]["correspondence"] == transfer["correspondence"]
            assert field["transfer"]["originalReceiverUnchanged"] is True
            assert field["coordinateBinding"]["sourceBinding"]["canonicalAuthority"] is False
        fields = {point["id"]:point for point in raw["fields"]}
        assert len(fields)==1  # artifact chosen to independently isolate the two additive contributions
        shifted = duration-place["firstFrame"]*delay+_time(place["phaseOffset"])
        assert list(map(_time,raw["clock"]["times"])) == [time+shifted for time in times]
        for played in call["fields"]:
            original = fields[played["id"]]
            assert played["physicalTimeLawAvailable"] is False
            assert played["phaseExpressions"] == played["nativeDriver"]["phaseExpressions"] == []
            driver = original["nativeDriver"]
            assert driver["basis"] == "harmonic" and driver.get("weightKnots") is None
            assert driver["composition"] == "additive"
            selected = Fraction(*driver["period"])
            requested = call["choices"][0]["choice"]
            assert selected == Fraction(*requested["originalPeriod"])/_time(place["speed"])
            assert (duration/selected).denominator == 1
            observed, = [row["observation"] for row in proof["sources"]
                if row["source"] == call["pin"] and row["sampleCallIndex"] == call["sampleCallIndex"]]
            for boundary, source_time in (("start", times[0]+shifted), ("end", times[-1]+shifted)):
                actual = observed[boundary]["byDriver"][played["id"]]["phase"]
                period_phase = float((source_time / selected) % 1)
                expected = (period_phase + driver.get("phase", 0.0) % 1) % 1
                assert actual["status"] == "known" and actual["units"] == "cycle"
                _same([actual["value"]], [expected])
            active = []
            for i,(base,sample,time) in enumerate(zip(original["samples"],played["samples"],times,strict=True)):
                raw_value,raw_velocity = _harmonic(driver,time+shifted)
                _same(base["value"],raw_value)
                _same(base["derivative"],raw_velocity)
                a,velocity = _gate(i,place,delay)
                assert _time(sample["sourceTime"]) == time+shifted and _time(sample["time"]) == time
                _same([sample["gain"],sample["gainDerivative"]],[a,velocity])
                value = [a*v for v in raw_value]
                rate = [a*w+velocity*v for v,w in zip(raw_value,raw_velocity,strict=True)]
                _same(sample["value"],value);_same(sample["derivative"],rate)
                active.append((value,rate))
            expected_by_source[call["pin"]["namespace"]] = active
    solved = motion["solved"]
    assert solved["converged"] is True and solved["physicalModelInferred"] is False
    selected_point = case["commonUnanchoredPoint"]
    candidates = []
    for i,frame in enumerate(solved["frames"]):
        matching = [goal for goal in frame["goals"] if goal["point"]==selected_point and
                    goal["source"].get("pin",{}).get("namespace") in expected_by_source]
        assert len(matching) == 2
        for goal in matching:
            v,w = expected_by_source[goal["source"]["pin"]["namespace"]][i]
            _same(goal["value"],v);_same(goal["velocity"],w)
        candidates.append(sum(any(abs(v)>1e-6 for v in goal["value"]) for goal in matching))
    assert 2 in candidates  # real simultaneous contribution at the same actual native point


def _read_frozen_external_forces(variable, windowed, cubic_expected=False):
    filename = os.environ.get(variable)
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze the actual signed independently retimed native external-force composition")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-external-force-placement-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Native force-phase qualification requires the separately authorized execution phase")
    library = NativeLibrary(case["nativeLibrary"])
    source = case["produced"]
    with library.open(source["package"],**source["openOptions"]) as session:
        motion = _value(session,source,"/payload/motionConstruction")
        proof = _value(session,source,"/payload/motionVerification")
    assert proof["complete"] is True and proof["coherent"] is True
    inputs = motion["sampled"]
    assert inputs["externalForcePlacement"] is True
    times = list(map(_time,inputs["times"]))
    periods = [call["placement"] for call in inputs["calls"] if call["placement"] is not None]
    assert len(periods) >= 2 and any(_time(p["speed"]) != 1 for p in periods)
    assert all(p["effectScope"]=="time-only-external-force" for p in periods)
    source_policies = {}
    if windowed:
        assert any(p.get("windowedForce") and p["firstFrame"]>0 and p["lastFrameExclusive"]<len(times)-1
                   and p["fadeInFrames"]>=2 and p["fadeOutFrames"]>=2 and p["strength"]<1 for p in periods)
        for owner in case["forceSources"]:
            with library.open(owner["package"],**owner["openOptions"]) as session:
                drivers = _value(session,owner,"/payload/data/motion/drivers")
            source_policies[owner["namespace"],owner["revision"]] = {
                name:record.get("forcePlacementEnvelope") for name,record in drivers.items()}
    else:
        assert all(p["strength"]==1 and p["firstFrame"]==p["fadeInFrames"]==p["fadeOutFrames"]==0
                   and p["lastFrameExclusive"]==len(times)-1 and not p.get("windowedForce") for p in periods)
    solved = motion["solved"]
    assert solved["converged"] is True
    cycle = solved["nativeMechanicalCycle"]
    assert cycle["forceVerification"]["state"] == "converged"
    assert cycle["forceVerification"]["integrationTruncationErrorBounded"] is False
    witness = solved["externalForcePlacementObservation"]
    assert witness["state"] == "checked-native-force-at-every-solved-step"
    assert witness["forceEnvelopeVerification"] == "raw-pinned-owner-samples-and-independent-ordinal-Bernstein-taper"
    assert witness["continuousDiscretizationErrorProved"] is False
    n = 2*motion["artwork"]["pointCount"]
    actual_scales = motion["artwork"]["dynamics"]["forceScale"]
    assert len(actual_scales)==n
    local_loads = (solved.get("physicalCorrection") or {}).get("loads")
    assert witness["actuatorLoadsRetained"] == (local_loads is not None)
    delivered = []
    gate_seen = {"interior":False,"exterior":False,"ramp":False}
    for step,(frame,time) in enumerate(zip(cycle["frames"],times[1:],strict=True),start=1):
        baseline = [0.0]*n
        if local_loads is not None and local_loads["firstStep"] <= step <= local_loads["lastStep"]:
            baseline = local_loads["values"][step-local_loads["firstStep"]]
        terms = [[x] for x in baseline]
        for call in inputs["calls"]:
            assert call["pin"] in witness["sourcePins"]
            original = {f["id"]:f for f in call["invocation"]["result"]["fields"]}
            for placed in call["fields"]:
                raw = original[placed["id"]]
                source_time = time+(_time(call["placement"]["sourceTimeShift"]) if call["placement"] is not None else 0)
                expected_force,expected_derivative = _field_value(raw["nativeDriver"],source_time)
                _same(raw["samples"][step]["value"],expected_force)
                if call["placement"] is not None:
                    placement = call["placement"]
                    assert placed["physicalTimeLawAvailable"] is True and placed["phaseExpressions"] != raw["phaseExpressions"]
                    assert _time(placed["samples"][step]["sourceTime"]) == source_time
                    if placement.get("windowedForce"):
                        pin = call["pin"]
                        policy = source_policies[pin["namespace"],pin["revision"]][placed["id"]]
                        assert policy == raw["nativeDriver"]["forcePlacementEnvelope"] == placement["sourceForceEnvelopes"][placed["id"]]
                        a,da = _gate(step,placement,times[1]-times[0])
                        gate_seen["interior"] |= a==placement["strength"]
                        gate_seen["exterior"] |= a==0
                        gate_seen["ramp"] |= 0<a<placement["strength"] and da!=0
                    else:
                        a,da = 1.,0.
                    _same([placed["samples"][step]["gain"],placed["samples"][step]["gainDerivative"]],[a,da])
                    rate = [a*v+da*f for v,f in zip(expected_derivative,expected_force,strict=True)]
                    expected_force = [a*f for f in expected_force]
                    _same(placed["samples"][step]["value"],expected_force)
                    _same(placed["samples"][step]["derivative"],rate)
                for k,force in zip(placed["coordinateBinding"]["indices"],expected_force,strict=True):
                    terms[k].append(force)
        assert frame["step"] == step-1 and frame["forceVerification"]["state"] == "converged"
        actual = frame["forceVerification"]["evaluatedForces"]
        expected = [math.fsum(term) for term in terms]
        _same(actual,expected)
        delivered.append(max(abs(value) for value in expected))
        assert witness["perStepMaximumScaledDifference"][step-1] <= 2e-10
    assert len(delivered) == len(times)-1 and max(delivered)-min(delivered) > 1e-6
    continuous = witness["continuousSourceWindow"]
    assert continuous["state"] == "proved" and continuous["actualSolverExpressionBound"] is True
    assert continuous["continuousPhysicalIntegrationProved"] is False
    assert continuous["checkedStepCount"] == len(times)-1
    assert [row["coordinate"] for row in continuous["channels"]] == list(range(n))
    cubic_rows = [row for row in continuous["sources"] if row["cyclicControlJets"] is not None]
    if cubic_expected:
        assert cubic_rows and any(row["taperJetsAgreeByIndependentBernsteinIdentity"] for row in cubic_rows)
        assert all(row["cyclicControlJets"]["sameValueAndOneSidedTimeDerivative"]
                   and row["cyclicControlJets"]["completeControlSupportOverActualClock"] for row in cubic_rows)
    if windowed:
        assert any(row["taperJetsAgreeByIndependentBernsteinIdentity"] for row in continuous["sources"])
    # Independent rational probes between actual solved frames. The native
    # witness must bound the actual summed load and its analytic time rate,
    # not just agree with delivery values on the integer lattice.
    delay = times[1]-times[0]
    for step in range(len(times)-1):
        for fraction in (Fraction(1,7),Fraction(3,8),Fraction(5,6)):
            phase = step+fraction
            time = times[0]+delay*phase
            force = [[] for _ in range(n)]
            rate = [[] for _ in range(n)]
            for call in inputs["calls"]:
                placement = call["placement"] or {}
                gain, gain_rate = _gate(phase,placement,delay) if placement.get("windowedForce") else (1.,0.)
                shift = _time(placement["sourceTimeShift"]) if placement else 0
                for field in call["invocation"]["result"]["fields"]:
                    values, rates = _field_value(field["nativeDriver"],time+shift)
                    for k,f,df in zip(field["coordinateBinding"]["indices"],values,rates,strict=True):
                        force[k].append(gain*f)
                        rate[k].append(gain*df+gain_rate*f)
            for k,row in enumerate(continuous["channels"]):
                for key,terms in (("force",force[k]),("timeDerivative",rate[k])):
                    a,z = row[key]
                    actual = math.fsum(terms)
                    arithmetic = 2e-12*max(1.,abs(actual),abs(a),abs(z))
                    assert a-arithmetic <= actual <= z+arithmetic
    if windowed:
        assert all(gate_seen.values())


def test_frozen_independent_external_forces_reach_the_actual_coupled_native_solver():
    _read_frozen_external_forces("ASTERION_WP04_EXTERNAL_FORCE_PLACEMENT_QUALIFICATION_CASE",False)


def test_frozen_owner_enrolled_trimmed_forces_keep_zero_exterior_and_actual_C1_fades():
    _read_frozen_external_forces("ASTERION_WP04_TRIMMED_FORCE_PLACEMENT_QUALIFICATION_CASE",True)


def test_frozen_cubic_force_uses_real_periodic_control_joins_and_taper():
    _read_frozen_external_forces("ASTERION_WP04_TRIMMED_CUBIC_FORCE_QUALIFICATION_CASE",True,cubic_expected=True)


def test_force_fade_enrollment_requires_opened_evidence_and_never_grants_hidden_state():
    import pytest
    from asterion.knowledge_motion_force_envelope import owned_force_envelope
    driver = {"representation":"native-2d","effect":"force","composition":"additive","basis":"harmonic","periodInterval":[[1,2],[2,1]],
        "forcePlacementEnvelope":{"schema":"asterion.motion-force-placement-envelope/1","method":"C1-smoothstep-fade",
            "minimumFadeIn":{"numerator":2,"denominator":6},"minimumFadeOut":{"numerator":1,"denominator":4},
            "maximumGain":0.8,"evidence":["owner-pinned-root"]}}
    evidence = [{"root":"owner-pinned-root"}]
    assert owned_force_envelope(driver,evidence)["minimumFadeIn"] == {"numerator":1,"denominator":3}
    with pytest.raises(OwnedFault):
        owned_force_envelope(driver,[{"root":"unrelated"}])
    with pytest.raises(OwnedFault):
        owned_force_envelope({**driver,"stateLaw":[{"op":"coordinate","index":0}]},evidence)
    with pytest.raises(OwnedFault):
        owned_force_envelope({**driver,"forcePlacementEnvelope":{**driver["forcePlacementEnvelope"],"maximumGain":1.1}},evidence)


def test_two_clips_use_the_same_immutable_motion_on_different_actual_phase_clocks():
    """Deferred qualification: one original Motion, two simultaneous clip instances."""
    filename=os.environ.get("ASTERION_WP04_REPEATED_SINGLE_MOTION_QUALIFICATION_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze E04 artwork with two actual independent placements of one selected Motion")
    case=json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-repeated-motion-placement-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Repeated Motion qualification needs separate execution authorization")
    library=NativeLibrary(case["nativeLibrary"])
    produced=case["produced"]
    with library.open(produced["package"],**produced["openOptions"]) as session:
        motion=_value(session,produced,"/payload/motionConstruction")
        verification=_value(session,produced,"/payload/motionVerification")
    assert verification["complete"] is True and verification["coherent"] is True
    sampled=motion["sampled"]
    calls=sampled["calls"]
    assert len(motion["sources"])==1 and len(calls)==2 and calls[0]["pin"]==calls[1]["pin"]
    assert [c["sampleCallIndex"] for c in calls]==[0,1]
    assert all(c["sourceIndex"]==0 and c["placement"]["sourcePin"]==c["pin"] for c in calls)
    assert calls[0]["placement"]["clipId"]!=calls[1]["placement"]["clipId"]
    assert calls[0]["invocation"]["result"]["clock"]["times"]!=calls[1]["invocation"]["result"]["clock"]["times"]
    times=list(map(_time,sampled["times"]))
    duration=_time(sampled["duration"])
    delay=times[1]-times[0]
    expected={}
    for call in calls:
        p=call["placement"]
        raw=call["invocation"]["result"]
        assert raw["source"]==call["pin"] and len(raw["fields"])==len(call["fields"])==1
        driver=raw["fields"][0]["nativeDriver"]
        assert driver["composition"]=="additive" and driver.get("weightKnots") is None
        shift=duration-p["firstFrame"]*delay+_time(p["phaseOffset"])
        spectra=[]
        for k,(time,actual) in enumerate(zip(times,call["fields"][0]["samples"],strict=True)):
            value,rate=_field_value(driver,time+shift)
            gain,gain_rate=_gate(k,p,delay)
            projected=[gain*x for x in value]
            velocity=[gain*y+gain_rate*x for x,y in zip(value,rate,strict=True)]
            _same(actual["value"],projected);_same(actual["derivative"],velocity)
            spectra.append((projected,velocity))
        expected[p["clipId"]]=spectra
    point=case["commonUnanchoredPoint"]
    overlap=False
    for i,frame in enumerate(motion["solved"]["frames"]):
        active=[]
        for goal in frame["goals"]:
            clip=goal["source"].get("placementId")
            if goal["point"]==point and clip in expected:
                value,rate=expected[clip][i]
                _same(goal["value"],value);_same(goal["velocity"],rate)
                if any(abs(x)>1e-7 for x in value):
                    active.append(clip)
        overlap|=len(set(active))==2
    assert overlap


def test_repeated_external_force_clips_are_independently_summed_at_the_actual_receiver():
    filename=os.environ.get("ASTERION_WP04_REPEATED_EXTERNAL_FORCE_QUALIFICATION_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze two overlapping force placements using one exact source")
    case=json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-repeated-external-force-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Repeated native force verification needs authorized execution")
    library=NativeLibrary(case["nativeLibrary"])
    produced=case["produced"]
    with library.open(produced["package"],**produced["openOptions"]) as session:
        motion=_value(session,produced,"/payload/motionConstruction")
    sampled=motion["sampled"];solved=motion["solved"]
    assert sampled["externalForcePlacement"] and solved["converged"]
    assert len(sampled["calls"])==2 and sampled["calls"][0]["pin"]==sampled["calls"][1]["pin"]
    assert all(len(c["fields"])==len(c["invocation"]["result"]["fields"])==1 for c in sampled["calls"])
    times=list(map(_time,sampled["times"]))
    delay=times[1]-times[0];duration=_time(sampled["duration"])
    assert not solved.get("physicalCorrection")
    shared=set(sampled["calls"][0]["fields"][0]["coordinateBinding"]["indices"])
    shared.intersection_update(sampled["calls"][1]["fields"][0]["coordinateBinding"]["indices"])
    assert shared
    overlap=False
    for i,(t,step) in enumerate(zip(times[1:],solved["frames"],strict=True),1):
        actual=step["forceVerification"]["evaluatedForces"]
        expected=[0.]*len(actual);contributions=[]
        for c in sampled["calls"]:
            p=c["placement"]
            f=c["invocation"]["result"]["fields"][0]
            coordinates=f["coordinateBinding"]["indices"]
            shift=duration-p["firstFrame"]*delay+_time(p["phaseOffset"])
            value,_=_field_value(f["nativeDriver"],t+shift)
            scale,_=_gate(i,p,delay)
            assert len(coordinates)==len(value)
            contributions.append({index:scale*x for index,x in zip(coordinates,value,strict=True)})
            for coordinate,x in zip(coordinates,value,strict=True):
                expected[coordinate]+=scale*x
        _same(actual,expected)
        overlap|=any(all(abs(row[k])>1e-8 for row in contributions) for k in shared)
    assert overlap
