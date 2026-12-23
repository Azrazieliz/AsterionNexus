"""Frozen D12 speech/singing through ordinary E06 with an actual K01 provider.

Native construction and independently reopened exports are evidence, not an
identity/listening verdict. Only the unrelated sealed evaluator receives the
held-out phonetic and acoustic annotations.
"""
from __future__ import annotations

from copy import deepcopy
import math
import re

from .contracts import OwnedFault, digest
from .g11_pcm import pcm24_digest
from .native_evaluation import observed_fingerprint

REQUEST = "d12VoiceRoute"
TRUTH = "D12IndependentVoice"
OUTPUT = "d12-independent-voice"
MODES = ("speech", "singing")
FORMATS = {"wav": "audio/wav", "flac": "audio/flac"}
PCM_DOMAIN = b"ASTERION/D12/independent-voice-pcm24/v1\0"
PINS = ("namespace", "revision")
FIELDS = ("producer", "character", "maximumFrames", "maximumAudioBytes")
RATE = 48000
POLICY = "D12TechnicalPolicy"
GATES = {"phones": "G08/D12/phones", "notes": "G08/D12/notes", "character_identity_invoked": "G08/D12/character-invocation",
         "receiver_unchanged": "G08/D12/immutable-receiver"}
WORKED = {"actual_phones_alignment": "phones", "speech_singing": "notes", "native_character_call": "character_identity_invoked",
          "decoded_audio": "character_identity_invoked", "immutable_receiver": "receiver_unchanged"}


def fail(message):
    raise OwnedFault("invalid_d12_voice", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _role_pin(value, fields):
    return (isinstance(value, dict) and set(value) == set(fields)
            and all(_token(value[k]) for k in fields) and _pin(value["revision"]))


def _artifact(mode, format_):
    return "d12-" + mode + "-" + format_


def _artifacts(mode, maximum):
    return [{"id": _artifact(mode, extension), "pointer": "/result/artifacts/" + str(i),
             "kind": "inline-codec", "mediaTypes": [mime], "maximumBytes": maximum}
            for i, (extension, mime) in enumerate(FORMATS.items())]


def _readers(route):
    return {_artifact(mode, extension): {"mediaTypes": [mime],
                "maximumBytes": route["maximumAudioBytes"], "maximumFrames": route["maximumFrames"],
                "maximumChannels": 1, "pcm24Container": extension}
            for mode in MODES for extension, mime in FORMATS.items()}


def _scope(route, enrolled, evidence):
    if (not isinstance(route, dict) or set(route) != set(FIELDS)
            or not all(_token(route[k]) for k in FIELDS[:2]) or route["producer"] == route["character"]
            or any(type(route[k]) is not int or route[k] <= 0 for k in FIELDS[2:])):
        fail("D12 needs distinct native E06 and K01 roles and bounded playback")
    if (not isinstance(enrolled, dict)
            or set(enrolled) != {"evidence", "voice", "character", "phones", "tract", "pitch"}
            or not _token(evidence) or enrolled["evidence"] != evidence
            or not _role_pin(enrolled["voice"], (*PINS, "mechanism"))
            or not _role_pin(enrolled["character"], (*PINS, "operation"))
            or enrolled["voice"]["namespace"] == enrolled["character"]["namespace"]):
        fail("D12 needs distinct independently frozen native E06 and K01 source pins")
    phones, tract = enrolled["phones"], enrolled["tract"]
    if (not isinstance(phones, list) or len(phones) != 2 or any(
            not isinstance(row, dict) or set(row) != {"index", "symbol"}
            or type(row["index"]) is not int or row["index"] < 0 or not _token(row["symbol"]) for row in phones)
            or phones[0]["index"] >= phones[1]["index"]
            or not isinstance(tract, dict) or set(tract) != {"frame", "leftSection"}
            or any(type(value) is not int or value < 0 for value in tract.values())):
        fail("D12 must enroll ordered actual phones and a specific original articulatory junction")
    pitch = enrolled["pitch"]
    if not isinstance(pitch, dict) or set(pitch) != set(MODES):
        fail("D12 requires independently annotated speech and sung pitch windows")
    for mode, targets in (("speech", (155, 172)), ("singing", (440, 523.25))):
        branch = pitch[mode]
        if (not isinstance(branch, dict) or set(branch) != {"sampleRate", "windows"}
                or branch["sampleRate"] != RATE or not isinstance(branch["windows"], list)
                or len(branch["windows"]) != len(targets)):
            fail("D12 pitch must admit the worked targets on the exact 48 kHz reference clock")
        frontier = 0
        for row, expected in zip(branch["windows"], targets, strict=True):
            if (not isinstance(row, dict) or set(row) != {"startFrame", "endFrame", "voiced", "frequencyHz"}
                    or row["voiced"] is not True or type(row["frequencyHz"]) not in (int, float)
                    or row["frequencyHz"] != expected or type(row["startFrame"]) is not int
                    or type(row["endFrame"]) is not int
                    or not frontier <= row["startFrame"] < row["endFrame"] <= route["maximumFrames"]):
                fail("D12 independently annotated pitch windows cannot be changed or overlap")
            frontier = row["endFrame"]


def _steps(route, enrolled, takes, *, modes=MODES):
    if not isinstance(takes, dict) or set(takes) != set(modes):
        fail("D12 requires its exact allocated native voice calls")
    output = []
    for mode in modes:
        call = takes[mode]
        inputs = call.get("inputs") if isinstance(call, dict) else None
        operation = call.get("operation") if isinstance(call, dict) else None
        if (not isinstance(call, dict) or set(call) - {"method", "operation", "revision", "seed", "inputs"}
                or "seed" not in call or call.get("method") != "nativeInvoke"
                or not isinstance(operation, str) or re.fullmatch(r"produce/[A-Za-z0-9_.-]{1,160}", operation) is None
                or call.get("revision") != enrolled["voice"]["revision"] or not isinstance(inputs, dict)
                or inputs.get("revision") != call["revision"] or inputs.get("seed") != call["seed"]
                or not isinstance(inputs.get("transcript"), str) or not inputs["transcript"].strip()
                or inputs.get("deliveryMode") != mode
                or (mode == "singing" and not isinstance(inputs.get("score"), dict))
                or (mode == "speech" and inputs.get("score") is not None)):
            fail("D12 must execute the ordinary pinned E06 operation with actual speech and sung score inputs")
        identity = inputs.get("voiceIdentity")
        if (not isinstance(identity, dict)
                or any(identity.get(key) != value for key, value in enrolled["character"].items())):
            fail("D12 vocal performance must call the exact independently pinned K01 articulation")
        output.append({"id": mode, "file": route["producer"], "request": deepcopy(call),
            "artifacts": _artifacts(mode, route["maximumAudioBytes"])})
    return output


def _request(route, enrolled, takes):
    return {REQUEST: deepcopy(route), "experiments": {"candidate": {
        "schema": "asterion.native-experiment/1",
        "immutableReceivers": [route["producer"], route["character"]], "steps": _steps(route, enrolled, takes)}},
        "outputObservations": {"candidate": _readers(route)}}


def compile_route(*, route, enrolled, takes, tolerances, pitch_policy, export_policy, max_input_bytes):
    """Provide concrete exact-case descriptors, not enrolled instruments or passes."""
    from .checkpoint19_worked_fixtures import compile_worked_fixture
    from .independent_metrics import compile_instrument

    _scope(route, enrolled, enrolled.get("evidence") if isinstance(enrolled, dict) else None)
    request = _request(route, enrolled, takes)
    if (enrolled["phones"] != [{"index": 0, "symbol": "s"}, {"index": 1, "symbol": "iː"}]
            or any(take["inputs"]["transcript"] != "see the light" for take in takes.values())):
        fail("The worked branch requires the literal phrase and its initial s and iː, not two arbitrary phones")
    edit = takes["singing"]["inputs"]["score"].get("releaseEdit")
    if (not isinstance(edit, dict) or set(edit) != {"note", "proposedStartSample"}
            or not _token(edit["note"]) or type(edit["proposedStartSample"]) is not int
            or not 0 < edit["proposedStartSample"] < route["maximumFrames"]):
        fail("D12 must freeze the actual too-late release proposal on the last scored note")
    exact = {"selected_phone_duration_seconds", "tract_reflection_coefficient"}
    pitch = {"speech_frequency_endpoints_hz": "speech", "singing_frequency_hz": "singing",
             "singing_period_samples": "singing"}
    if (not isinstance(tolerances, dict) or set(tolerances) != exact | set(pitch)
            or not isinstance(pitch_policy, dict) or set(pitch_policy) !=
            {"minimumHz", "maximumHz", "minimumVariance", "differenceThreshold", "voicingMismatchLoss", "centsScale"}
            or any(type(value) not in (int, float) or not math.isfinite(value) or value < 0 for value in tolerances.values())
            or type(pitch_policy["voicingMismatchLoss"]) not in (int, float)
            or not all(pitch_policy["voicingMismatchLoss"] > tolerances[key] for key in pitch)):
        fail("D12 needs explicit independent numerical and voiced-waveform tolerances")
    reference = compile_worked_fixture("D12", equations=sorted(exact),
        selectors={key: "/conventional/" + OUTPUT + "/" + key for key in exact},
        tolerances={key: tolerances[key] for key in exact}, export_policy=export_policy,
        max_input_bytes=max_input_bytes, maximum_elements=2, maximum_checks=2)
    instruments = reference["independent_measurements"]
    for equation, mode in pitch.items():
        name = "D12/" + equation
        description = "Independent actual reopened " + mode + " PCM periodicity, not identity or intelligibility"
        if equation == "singing_period_samples":
            description += "; absolute sample-period error at the independently reopened 48000 samples/s clock"
        row = {"operation": "evaluation.measure/" + name, "export_policy": deepcopy(export_policy),
               "max_input_bytes": max_input_bytes,
               "specification": {"schema": "asterion.independent-measurement/1", "metric": name,
                   "measure": "voice-periodicity", "kind": "exact",
                   "actual": "/conventional/" + _artifact(mode, "wav") + "/decoded",
                   "truth": "/" + TRUTH + "/pitch/" + mode, "channel": 0,
                   "maximumElements": route["maximumFrames"], "maximumChecks": 2,
                   "maximumLoss": tolerances[equation], "observationScope": description, **pitch_policy}}
        compile_instrument(row)
        instruments.append(row)
        if equation == "singing_frequency_hz":
            gate = deepcopy(row)
            gate["operation"] = "evaluation.measure/" + GATES["notes"]
            gate["specification"]["metric"] = GATES["notes"]
            compile_instrument(gate)
            instruments.append(gate)
    for observable, checks in (
            ("phones", ("/actualVoiceModes/speech/phoneticAlignment", "/actualVoiceModes/singing/phoneticAlignment",
                        "/actualVoiceModes/singing/localReleaseRecomputed")),
            ("character_identity_invoked", ("/actualReadOnlyCharacterInvocation",
             "/actualVoiceModes/speech/exactConventionalPlayback", "/actualVoiceModes/singing/exactConventionalPlayback")),
            ("receiver_unchanged", ("/actualReadOnlySourceClosure",))):
        name = GATES[observable]
        descriptor = {"operation": "evaluation.measure/" + name, "export_policy": deepcopy(export_policy),
                      "max_input_bytes": max_input_bytes,
                      "specification": {"schema": "asterion.independent-measurement/1", "metric": name,
                          "measure": "assertions", "kind": "exact", "actual": "/conventional/" + OUTPUT,
                          "truth": "/" + TRUTH, "maximumElements": len(checks), "maximumChecks": len(checks),
                          "maximumLoss": 0, "observationScope": "D12 independently observed actual native production or source invariance",
                          "checks": [{"actual": path, "relation": "equal", "literal": True} for path in checks]}}
        compile_instrument(descriptor)
        instruments.append(descriptor)
    policy = {"tolerances": deepcopy(tolerances), "pitch_policy": deepcopy(pitch_policy),
              "export_policy": deepcopy(export_policy), "max_input_bytes": max_input_bytes}
    return {"request": request, "truth": {TRUTH: deepcopy(enrolled), POLICY: policy, **reference["protectedTruth"]},
            "independent_measurements": instruments}


def seal_task(compiled, *, identity, independent_group, stratum, annex_clauses, instruments, budget):
    """Seal the actual reopened signed D12 instrument definitions and route."""
    from .wp04_instrument_enrollment import seal_trial_request

    if not all(_token(value) for value in (identity, independent_group, stratum)):
        fail("D12 seal needs an independent allocated trial identity, cohort and stratum")
    descriptors = compiled["independent_measurements"]
    names = {row["specification"]["metric"] for row in descriptors}
    equations = sorted(names - set(GATES.values()))
    assignments = {**GATES, **{name: name for name in equations}}
    if not isinstance(instruments, dict) or set(instruments) != names or set(assignments.values()) != names:
        fail("D12 exact signed native evaluator allocation is incomplete")
    bindings = {key: {"identity": name, "owner": instruments[name].owner,
                      "revision": instruments[name].revision, "kind": "exact"} for key, name in assignments.items()}
    request = seal_trial_request(compiled["request"], descriptors, instruments=instruments, bindings=bindings, budget=budget)
    truth = compiled["truth"]
    evidence = truth[TRUTH]["evidence"]
    frozen = {"identity": identity, "evidence": evidence, "independent_group": independent_group,
              "stratum": stratum, "profile": "E06", "gate": "G08", "fixtures": ["D12"],
              "observables": list(GATES), "workedObservations": {"D12": dict(WORKED)}, "workedEquations": equations,
              "annexClauses": list(annex_clauses), "instruments": bindings,
              "requestDigest": observed_fingerprint(request, budget), "truthDigest": observed_fingerprint(truth, budget)}
    freeze_route(request, frozen, truth, budget)
    return frozen, {**{key: frozen[key] for key in ("identity", "evidence", "independent_group", "stratum", "profile")},
                    "request": request, "truth": truth}


def freeze_route(request, frozen, truth, budget):
    from .d12_identity_trials import IDENTITY, freeze_identity
    if (IDENTITY in truth or "independent_identity" in frozen.get("workedObservations", {}).get("D12", ())):
        return freeze_identity(request, frozen, truth, budget)
    route, enrolled = request.get(REQUEST), truth.get(TRUTH)
    if "D12" not in frozen.get("fixtures", ()):
        if route is not None or enrolled is not None:
            fail("An unrelated task cannot borrow a D12 independent voice route")
        return None
    if route is None and enrolled is None and not (
            set(frozen.get("workedObservations", {}).get("D12", ())) & set(WORKED)
            or any(name.startswith("D12/") for name in frozen.get("workedEquations", ()))):
        # Distinct later D12 listening/recognition cohorts must not be forced
        # through or allow themselves to substitute this actual technical case.
        return None
    if frozen.get("gate") != "G08" or frozen.get("profile") != "E06":
        fail("D12 actual voice evidence must use the independently allocated E06/G08 route")
    _scope(route, enrolled, frozen.get("evidence"))
    if any(row.get("owner") in {enrolled["voice"]["namespace"], enrolled["character"]["namespace"]}
           for row in frozen["instruments"].values()):
        fail("D12 measurement cannot be owned by its candidate or Character source")
    experiments = request.get("experiments", {})
    candidate = experiments.get("candidate", {})
    steps = candidate.get("steps")
    if (not isinstance(steps, list) or len(steps) != len(MODES)
            or any(not isinstance(s, dict) or s.get("id") != mode for s, mode in zip(steps, MODES, strict=True))
            or set(experiments) != {"candidate"} or request.get("processTrials")):
        fail("D12 requires its own live ordinary native route, not a comparison or alternate process")
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    if not isinstance(request.get(TRIAL_ENROLLMENT_KEY), dict):
        fail("D12 requires the separately reopened signed evaluator definitions")
    budget.charge(work=64)
    expected = _request(route, enrolled, {step["id"]: step.get("request") for step in steps})
    if any(request.get(key) != expected[key] for key in ("experiments", "outputObservations")):
        fail("D12 sealed native sequence or exact conventional readers were substituted")
    technical = (bool(set(frozen.get("workedObservations", {}).get("D12", ())) & set(WORKED))
                 or any(key.startswith("D12/") for key in frozen.get("workedEquations", ())))
    if technical:
        from .worked_technical_trials import require_enrollment
        policy = truth.get(POLICY)
        if not isinstance(policy, dict) or set(policy) != {"tolerances", "pitch_policy", "export_policy", "max_input_bytes"}:
            fail("D12 actual technical trace needs the independently frozen calibration policy")
        compiled = compile_route(route=route, enrolled=enrolled, takes={s["id"]: s["request"] for s in steps}, **policy)
        require_enrollment("D12", compiled, frozen, request, truth, budget)
    return {"route": route, "enrolled": enrolled, "steps": steps, "technical": technical}


def _roles(binding):
    roles = {"producer": ("voice", "E06"), "character": ("character", "K01")}
    if "identityStep" in binding:
        roles["observer"] = ("observer", "E06")
    return roles


def validate_session(session, binding):
    route, enrolled = binding["route"], binding["enrolled"]
    if session.primary != route["producer"]:
        fail("D12 must use the actual pinned E06 primary")
    for key, (role, profile) in _roles(binding).items():
        file = session.files.get(route[key])
        pin = enrolled[role]
        if file is None or (file.namespace, file.revision, file.profile) != (pin["namespace"], pin["revision"], profile):
            fail("D12 actual native session has a substituted E06 or K01 source")


def _number(value):
    return type(value) in (int, float) and math.isfinite(value)


def _phone_duration(performance, phones, budget):
    units, frames = performance.get("units"), performance.get("sampleCount")
    if not isinstance(units, list) or not units:
        fail("D12 actual owned performance did not retain timed phones")
    frontier = 0
    for row in units:
        budget.charge(work=1)
        if (not isinstance(row, dict) or type(row.get("startSample")) is not int
                or type(row.get("endSample")) is not int
                or not frontier <= row["startSample"] < row["endSample"] <= frames):
            fail("D12 actual phonetic intervals escape the retained sample clock")
        frontier = row["endSample"]
    observed = []
    for selector in phones:
        index = selector["index"]
        if index >= len(units) or units[index].get("symbol") != selector["symbol"]:
            fail("D12 independently enrolled phone is absent or mismatched in the actual timed performance")
        row = units[index]
        observed.append((row["endSample"] - row["startSample"]) / RATE)
    return observed


def _tract_reflection(realized, selector, budget, *, worked=False):
    state = realized.get("vocalState")
    frames = state.get("frames") if isinstance(state, dict) else None
    if (not isinstance(frames, list) or selector["frame"] >= len(frames)
            or state.get("mode") != "articulatory-source-filter" or state.get("areaUnit") not in {"m2", "cm2"}):
        fail("D12 actual Character source must retain its articulatory junction, not a waveform proxy")
    row = frames[selector["frame"]]
    areas = row.get("areas") if isinstance(row, dict) else None
    left = selector["leftSection"]
    if (not isinstance(areas, list) or left + 1 >= len(areas)
            or any(not _number(value) or value <= 0 for value in (areas[left], areas[left + 1]))):
        fail("D12 independently selected actual Character tract areas are not available")
    budget.charge(work=8)
    a, b = areas[left], areas[left + 1]
    scale = max(a, b)
    if worked:
        unit = 10000 if state["areaUnit"] == "m2" else 1
        if not (math.isclose(a * unit, 3.0) and math.isclose(b * unit, 1.5)):
            fail("D12 worked left-to-right junction is not the actual 3.0 to 1.5 cm² area pair")
    return ((a / scale) - (b / scale)) / ((a / scale) + (b / scale))


def _local_release(timeline, held, terminal, score, budget):
    # Independently solve the two-variable convex objective in closed form;
    # the production solver instead allocates samples by marginal costs.
    budget.charge(work=128)
    repair = timeline.get("mapping", {}).get("alignment", {}).get("releaseRepair")
    edit = score["releaseEdit"]
    left, right = held[1], timeline["segments"][-1]
    a, z = left["start_sample"], terminal["endSample"]
    proposal = edit["proposedStartSample"]
    if (not isinstance(repair, dict) or timeline.get("score") != score or not isinstance(right, dict)
            or repair.get("note") != edit["note"] or left["note"] != edit["note"]
            or right.get("note") != edit["note"] or right.get("phone_index") != 6
            or right.get("start_sample") != terminal["startSample"] or right.get("end_sample") != z
            or repair.get("startSample") != a or repair.get("endSample") != z
            or repair.get("priorBoundary") != proposal or not a < proposal < z):
        fail("D12 actual terminal sung release edit escaped the frozen second note")
    p, q = repair.get("nucleus"), repair.get("coda")
    for law in (p, q):
        if (not isinstance(law, dict) or set(law) != {"minimum", "maximum", "preferred", "weight"}
                or any(type(x) is not int or not 0 < x < 2**64 for x in law.values())
                or not law["minimum"] <= law["maximum"] <= z - a):
            fail("D12 actual local duration evidence is not bounded")
    span = z - a
    low = max(p["minimum"], span - q["maximum"])
    high = min(p["maximum"], span - q["minimum"])
    if low > high or z - proposal >= q["minimum"]:
        fail("D12 needs an actual insufficient coda and a feasible local repair")
    numerator = p["weight"] * p["preferred"] + q["weight"] * (span - q["preferred"])
    denominator = p["weight"] + q["weight"]
    # Ties in the exact discrete optimum allocate the extra sample to the first phone.
    solved = a + max(low, min(high, (2 * numerator + denominator) // (2 * denominator)))
    if (not solved < proposal or repair.get("correctedBoundary") != solved or solved != terminal["startSample"]
            or solved != left["end_sample"]):
        fail("D12 actual sung performance does not carry the independently computed local correction")
    return {"localReleaseRecomputed": True, "priorBoundary": proposal, "correctedBoundary": solved}


def _alignment(mode, con, perf, realized, enrolled, budget, score):
    """Bind literal spans, articulated gestures, acoustic windows and the actual score."""
    units = perf["units"]
    if mode == "singing":
        _phone_duration(perf, enrolled["phones"], budget)
    pronunciation, selected = con.get("pronunciation"), con.get("pronunciationChoice")
    trajectory = perf.get("articulatoryTrajectory")
    timeline = con.get("timeline")
    if (not isinstance(selected, dict) or selected.get("value") != pronunciation
            or not isinstance(pronunciation, dict) or perf.get("pronunciation") != pronunciation
            or not isinstance(pronunciation.get("units"), list) or len(pronunciation["units"]) != 7
            or not isinstance(timeline, dict) or perf.get("nativeTimeline") != timeline
            or not isinstance(trajectory, dict) or trajectory.get("schema") != "asterion.articulatory-trajectory/1"
            or trajectory.get("sampleRate") != RATE or trajectory.get("sampleCount") != perf["sampleCount"]
            or not trajectory.get("frames") or not perf.get("pitch") or not perf.get("effort")
            or not perf.get("register") or len(units) != 7):
        fail("D12 requires the actual selected pronunciation, articulated gestures and timed K01 controls")
    words = ((0, 3), (0, 3), (4, 7), (4, 7), (8, 13), (8, 13), (8, 13))
    for index, symbol in enumerate(("s", "iː", "ð", "ə", "l", "aɪ", "t")):
        budget.charge(work=1)
        row, selected_unit = units[index], pronunciation["units"][index]
        a, b = words[index]
        if (not isinstance(selected_unit, dict) or row.get("phonologicalUnit") != index
                or row.get("symbol") != symbol or row.get("phone") != selected_unit.get("phone")
                or type(selected_unit.get("start")) is not int or type(selected_unit.get("end")) is not int
                or row.get("literalSpan") != [selected_unit["start"], selected_unit["end"]]
                or not a <= selected_unit["start"] < selected_unit["end"] <= b):
            fail("D12 selected IPA sequence is absent or not aligned to its actual literal words")
    windows = enrolled["pitch"][mode]["windows"]
    if mode == "speech":
        if any(not units[1]["startSample"] <= w["startFrame"] < w["endFrame"] <= units[1]["endSample"] for w in windows):
            fail("D12 speech endpoints are not independently measured within the actual long vowel")
        turbulence = False
        for frame in realized["vocalState"]["frames"]:
            budget.charge(work=1)
            if (not isinstance(frame, dict) or type(frame.get("sample")) is not int
                    or not units[0]["startSample"] <= frame["sample"] < units[0]["endSample"]):
                continue
            sources = frame.get("noiseSources") or []
            budget.charge(work=len(sources))
            legacy = frame.get("noise", {}).get("amplitude")
            if ((_number(legacy) and legacy > 0) or any(isinstance(source, dict) and source.get("kind") == "frication"
                    and _number(source.get("amplitude")) and source["amplitude"] > 0 for source in sources)):
                turbulence = True
                break
        if not turbulence:
            fail("D12 speech s lacks actual articulatory constriction noise")
    else:
        segments = timeline.get("segments")
        if not isinstance(segments, list) or not 1 <= len(segments) <= perf["sampleCount"]:
            fail("D12 singing needs an actual bounded timeline")
        budget.charge(work=len(segments))
        held = [row for row in segments if isinstance(row, dict) and row.get("phone_index") == 5]
        if (len(held) != 2 or held[0].get("note") == held[1].get("note")
                or held[0].get("start_sample") != units[5]["startSample"]
                or held[0].get("end_sample") != held[1].get("start_sample")
                or held[1].get("end_sample") != units[5]["endSample"]
                or units[5]["endSample"] != units[6]["startSample"] or units[6]["endSample"] != perf["sampleCount"]):
            fail("D12 must preserve the sung nucleus across notes and release t after it")
        for note, window in zip(held, windows, strict=True):
            if (note.get("frequency_hz") != window["frequencyHz"] or not note.get("note")
                    or type(note.get("start_sample")) is not int or type(note.get("end_sample")) is not int
                    or not note["start_sample"] <= window["startFrame"] < window["endFrame"] <= note["end_sample"]):
                fail("D12 sung acoustic windows do not cover the actual A4 and C5 nucleus segments")
    repair = _local_release(timeline, held, units[6], score, budget) if mode == "singing" else {}
    return {**repair, "phoneticAlignment": True, "units": units, "selectedPronunciationEvidence":
            {key: value for key, value in selected.items() if key != "value"}}


def observe_trial(outcome, records, binding, budget):
    route, enrolled = binding["route"], binding["enrolled"]
    states = outcome.native_state
    if outcome.profile != "E06":
        fail("D12 native outcome is not the actual E06 product")
    before, after = states.get("receiversBefore"), states.get("receiversAfter")
    if not isinstance(before, dict) or before != after or set(before) != {route[key] for key in _roles(binding)}:
        fail("D12 independently reopened E06/K01 closures must remain identical")
    for key, (role, profile) in _roles(binding).items():
        name = route[key]
        pin = {k: enrolled[role][k] for k in PINS}
        closure = before[name]
        if (states.get("files", {}).get(name) != {**pin, "profile": profile}
                or not isinstance(closure, dict) or any(closure.get(k) != pin[k] for k in PINS)
                or closure.get("authority") != "authorized-for-observation" or closure.get("materialized") is not True
                or not _pin(closure.get("closureDigest")) or not _pin(closure.get("signedManifestChunk"))):
            fail("D12 independently reopened immutable source identity was substituted")
    reports = {}
    durations = reflection = None
    for step in binding["steps"]:
        mode, call = step["id"], step["request"]
        envelope = states.get("steps", {}).get(mode, {})
        value, proof = envelope.get("result"), envelope.get("observation", {})
        voice, identity = enrolled["voice"], enrolled["character"]
        if (not isinstance(value, dict) or any(value.get(k) != voice[k] for k in PINS)
                or value.get("mechanism") != voice["mechanism"] or proof.get("actualNativeDispatch") is not True
                or proof.get("nativeRequestMethod") != "nativeInvoke" or proof.get("nativeOperation") != call["operation"]
                or proof.get("sourceNamespace") != voice["namespace"] or proof.get("sourceRevision") != voice["revision"]
                or proof.get("requestDigest") != digest(call)
                or proof.get("resultDigest") != observed_fingerprint(value, budget)):
            fail("D12 actual retained take differs from the frozen native E06 dispatch")
        dependencies = value.get("dependencies")
        if not isinstance(dependencies, list) or not any(isinstance(row, dict) and
                row.get("consumerRevision") == voice["revision"] and all(row.get(k) == v for k, v in identity.items())
                for row in dependencies):
            fail("D12 requires the actual in-call K01 Character operation, not a nominal voice label")
        result = value.get("result")
        if (not isinstance(result, dict) or result.get("state") != "unaccepted-candidate"
                or not isinstance(result.get("objects"), list) or len(result["objects"]) != 2
                or not isinstance(result.get("outputs"), list) or len(result["outputs"]) != 1
                or not isinstance(result.get("artifacts"), list) or len(result["artifacts"]) != 2):
            fail("D12 real E06 output did not retain its construction and two conventional resources")
        con = next((o.get("payload") for o in result["objects"] if isinstance(o, dict)
                    and o.get("id") == result.get("construction") and o.get("type") == "owned:E06-construction"), None)
        out = next((o.get("payload") for o in result["objects"] if isinstance(o, dict)
                    and o.get("id") == result["outputs"][0] and o.get("type") == "media:audio"), None)
        perf = con.get("performance") if isinstance(con, dict) else None
        realized = con.get("realization") if isinstance(con, dict) else None
        identity_handle = call["inputs"]["voiceIdentity"]
        if (not isinstance(perf, dict) or not isinstance(realized, dict) or not isinstance(out, dict)
                or con.get("deliveryMode") != mode or perf.get("mode") != mode
                or con.get("transcript") != call["inputs"]["transcript"] or out.get("transcript") != con["transcript"]
                or out.get("performance") != perf or out.get("construction") != result["construction"]
                or out.get("identity") != identity_handle or realized.get("source") != identity_handle
                or realized.get("receiverAdaptation") is not False or realized.get("canonicalAuthorityChanged") is not False
                or not realized.get("receipt") or perf.get("sampleRate") != RATE or out.get("sampleRate") != RATE
                or type(perf.get("sampleCount")) is not int or not 0 < perf["sampleCount"] <= route["maximumFrames"]
                or out.get("samples") != perf["sampleCount"]):
            fail("D12 native take lost its bound actual Character performance, delivery mode or clock")
        if "identityStep" in binding:
            from .d12_identity_trials import verify_novel_spans
            verify_novel_spans(con, perf, realized, enrolled, budget)
        elif mode == "speech":
            durations = _phone_duration(perf, enrolled["phones"], budget)
            reflection = _tract_reflection(realized, enrolled["tract"], budget, worked=binding.get("technical"))
        frames = perf["sampleCount"]
        if "identityStep" not in binding and any(row["endFrame"] > frames for row in enrolled["pitch"][mode]["windows"]):
            fail("D12 actual take does not span the independently annotated pitch windows")
        signal = realized.get("signal")
        if (not isinstance(signal, dict) or signal.get("shape") != [1, 1, frames]
                or not isinstance(signal.get("values"), list) or len(signal["values"]) != frames):
            fail("D12 actual Character realization did not retain its native mono waveform")
        native_pcm = pcm24_digest(frames, 1, lambda i, _: signal["values"][i],
                                   budget, native=True, domain=PCM_DOMAIN, fail=fail)
        pcm = {}
        for (extension, mime), actual in zip(FORMATS.items(), result["artifacts"], strict=True):
            label = _artifact(mode, extension)
            observed, artifact = records.get(label, {}), outcome.outputs.get(label)
            decoded = observed.get("decoded", {})
            if (not isinstance(actual, dict) or actual.get("mime") != mime or artifact is None
                    or artifact.identity != label or artifact.media_type != mime or artifact.resource is not None
                    or (artifact.namespace, artifact.revision) != (voice["namespace"], voice["revision"])
                    or not 0 < artifact.size <= route["maximumAudioBytes"]
                    or actual.get("construction") != result["construction"]
                    or artifact.sha256 != actual.get("sha256") or observed.get("sha256") != artifact.sha256
                    or decoded.get("decoder") != "independent-libsndfile/1" or decoded.get("sampleRate") != RATE
                    or decoded.get("frames") != frames or decoded.get("channels") != 1
                    or (decoded.get("samplePeak") or 0) <= 0):
                fail("D12 must independently reopen the exact produced WAV and FLAC at the native clock")
            pcm[extension] = pcm24_digest(frames, 1, lambda i, c: float(decoded["audio"][i, c]),
                                          budget, native=False, domain=PCM_DOMAIN, fail=fail)
        if pcm["wav"] != native_pcm or pcm["flac"] != native_pcm:
            fail("D12 independently decoded WAV and FLAC differ from the actual native Character waveform")
        reports[mode] = {"sampleRate": RATE, "sampleCount": frames, "pcm24Sha256": pcm["wav"],
                         "characterOperation": identity, "exactConventionalPlayback": True}
        if binding.get("technical"):
            reports[mode].update(_alignment(mode, con, perf, realized, enrolled, budget, call["inputs"].get("score")))
    if "identityStep" in binding:
        from .d12_identity_trials import observe_identity
        return observe_identity(outcome, reports, binding, budget)
    return {"schema": "asterion.d12-independent-voice/1", "actualVoiceModes": reports,
            "selected_phone_duration_seconds": durations, "tract_reflection_coefficient": [reflection],
            "actualReadOnlyCharacterInvocation": True, "actualReadOnlySourceClosure": True,
            "identityOrListeningEstablished": False}
