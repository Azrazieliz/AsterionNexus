"""Novel D12 utterance against a distinct independently calibrated E06 observer.

Never feed the probe's transcription, target captures or annotated spans to the
producer. The observer receives the actual WAV via observedStep, not an owner-
asserted match, pre-existing recording, or candidate-computed identity score.
"""
from copy import deepcopy
from hashlib import sha256
import re

from .contracts import digest
from .d12_voice_trials import (FIELDS, FORMATS, OUTPUT, PINS, RATE, REQUEST, _artifact, _number,
                               _pin, _readers, _role_pin, _steps, _token, fail)
from .native_evaluation import observed_fingerprint

IDENTITY = "D12IndependentIdentity"
METRIC = "G08/D12/calibrated-speaker-similarity"
STEP = "d12-calibrated-speaker"
POLICY = "D12IndependentIdentityPolicy"
PARTITIONS = ("enrollment", "genuine", "impostor")


def voice_scope(binding):
    enrolled = binding["enrolled"]
    return digest([enrolled["voice"], enrolled["character"], binding["steps"][0]["request"]["operation"]])


def _scope(route, enrolled, production):
    fields = {"evidence", "voice", "character", "observer", "calibration", "calibrationRevision",
              "targetIdentity", "captures", "work", "session", "spans", "novelTextSha256",
              "minimumCalibrationGap", "minimumCapturesPerPartition"}
    if (not isinstance(route, dict) or set(route) != set(FIELDS) | {"observer"}
            or not all(_token(route[key]) for key in ("producer", "character", "observer"))
            or len({route["producer"], route["character"], route["observer"]}) != 3
            or any(type(route[k]) is not int or route[k] <= 0 for k in FIELDS[2:])
            or not isinstance(enrolled, dict) or set(enrolled) != fields
            or not _role_pin(enrolled["voice"], (*PINS, "mechanism"))
            or not _role_pin(enrolled["character"], (*PINS, "operation"))
            or not _role_pin(enrolled["observer"], (*PINS, "operation", "mechanism"))
            or not re.fullmatch(r"observe/independent-vocal-similarity/[A-Za-z0-9_.-]{1,160}", enrolled["observer"]["operation"])
            or len({enrolled[k]["namespace"] for k in ("voice", "character", "observer")}) != 3
            or len({enrolled[k]["revision"] for k in ("voice", "character", "observer")}) != 3
            or any(not _token(enrolled[k]) for k in ("evidence", "work", "session", "calibration", "calibrationRevision", "targetIdentity"))
            or not _number(enrolled["minimumCalibrationGap"]) or enrolled["minimumCalibrationGap"] <= 0
            or type(enrolled["minimumCapturesPerPartition"]) is not int or enrolled["minimumCapturesPerPartition"] < 2):
        fail("D12 needs a separated actual calibrated observer, K01 and E06 novel performance")
    voice = _steps(route, enrolled, {"speech": production}, modes=("speech",))[0]
    literal = production["inputs"]["transcript"]
    text_digest = sha256(literal.encode("utf-8")).hexdigest()
    if (literal.casefold().strip() == "see the light" or text_digest != enrolled["novelTextSha256"]
            or production["inputs"].get("nativeInputs", {}).get("source")):
        fail("D12 speaker comparison requires the independent novel utterance without a guide recording")
    spans = enrolled["spans"]
    if not isinstance(spans, list) or not 1 <= len(spans) <= route["maximumFrames"]:
        fail("D12 novel probe needs its independently annotated stable phonetic spans")
    frontier = 0
    for row in spans:
        if (not isinstance(row, dict) or set(row) != {"phone", "register", "startSample", "endSample"}
                or not _token(row["phone"]) or not _token(row["register"])
                or type(row["startSample"]) is not int or type(row["endSample"]) is not int
                or not frontier <= row["startSample"] < row["endSample"] <= route["maximumFrames"]):
            fail("D12 novel probe spans must be ordered and bounded on the produced sample clock")
        frontier = row["endSample"]
    captures = enrolled["captures"]
    if not isinstance(captures, list) or not captures:
        fail("D12 lacks independently frozen comparison recordings")
    counts = dict.fromkeys(PARTITIONS, 0)
    seen = {"work": {enrolled["work"]}, "session": {enrolled["session"]}, "sha256": set(), "root": set()}
    resources = {}
    for capture in captures:
        if (not isinstance(capture, dict) or set(capture) != {*seen, "source", "partition", "transcriptSha256"}
                or not isinstance(capture["source"], dict) or not capture["source"]
                or capture["partition"] not in PARTITIONS or not _pin(capture["sha256"])
                or not _pin(capture["transcriptSha256"]) or capture["transcriptSha256"] == text_digest
                or any(not _token(capture[k]) or capture[k] in values for k, values in seen.items())):
            fail("D12 calibration and novel probe must be independent by recording, work, session and utterance")
        counts[capture["partition"]] += 1
        for key, values in seen.items():
            values.add(capture[key])
        resources[capture["root"]] = deepcopy(capture["source"])
    if min(counts.values()) < enrolled["minimumCapturesPerPartition"]:
        fail("D12 requires actual enrollment, genuine and impostor captures, never one self-comparison")
    return voice, resources


def compile_identity(*, route, enrolled, production, export_policy, max_input_bytes):
    from .independent_metrics import compile_instrument
    voice, resources = _scope(route, enrolled, production)
    observer = enrolled["observer"]
    probe = {key: deepcopy(enrolled[key]) for key in ("work", "session", "spans", "targetIdentity")}
    probe.update(channel=0, export={"observedStep": "speech", "pointer": "/result/artifacts/0"})
    observe = {"id": STEP, "file": route["observer"], "request": {"method": "nativeInvoke",
        "revision": observer["revision"], "operation": observer["operation"], "inputs": {
            "calibration": enrolled["calibration"], "authorizedEvidence": resources, "probe": probe}}}
    readers = _readers(route)
    request = {REQUEST: deepcopy(route), "experiments": {"candidate": {"schema": "asterion.native-experiment/1",
        "immutableReceivers": [route["producer"], route["character"], route["observer"]], "steps": [voice, observe]}},
        "outputObservations": {"candidate": {_artifact("speech", ext): readers[_artifact("speech", ext)] for ext in FORMATS}}}
    checks = [
        {"actual": "/comparison/state", "relation": "equal", "literal": "within-enrolled-spectral-evidence"},
        {"actual": "/comparison/probeDistance", "relation": "less-or-equal", "otherActual": "/comparison/genuineUpper"},
        {"actual": "/calibrationGap", "relation": "greater-or-equal", "truth": "/minimumCalibrationGap"},
        {"actual": "/comparison/identityAsserted", "relation": "equal", "literal": False},
        {"actual": "/comparison/sourceBlindToTranscript", "relation": "equal", "literal": True},
        {"actual": "/comparison/blindedListeningStillRequired", "relation": "equal", "literal": True}]
    checks.extend({"actual": "/comparison/" + key + "Captures", "relation": "greater-or-equal",
                   "truth": "/minimumCapturesPerPartition"} for key in PARTITIONS)
    descriptor = {"operation": "evaluation.measure/" + METRIC, "export_policy": deepcopy(export_policy),
        "max_input_bytes": max_input_bytes, "specification": {"schema": "asterion.independent-measurement/1",
            "metric": METRIC, "measure": "assertions", "kind": "exact", "actual": "/conventional/" + OUTPUT,
            "truth": "/" + IDENTITY, "checks": checks, "maximumElements": len(checks), "maximumChecks": len(checks),
            "maximumLoss": 0, "observationScope": "D12 independently calibrated novel WAV similarity, not listening acceptance"}}
    compile_instrument(descriptor)
    truth = {IDENTITY: deepcopy(enrolled), POLICY: {"export_policy": deepcopy(export_policy), "max_input_bytes": max_input_bytes}}
    return {"request": request, "truth": truth, "independent_measurements": [descriptor]}


def seal_identity(compiled, *, identity, independent_group, stratum, annex_clauses, instruments, budget):
    from .wp04_instrument_enrollment import seal_trial_request
    if not all(_token(value) for value in (identity, independent_group, stratum)) or set(instruments) != {METRIC}:
        fail("D12 must enroll the separate held-out comparison and its actual verifier")
    instrument = instruments[METRIC]
    bindings = {"speaker_similarity": {"identity": METRIC, "owner": instrument.owner,
                "revision": instrument.revision, "kind": "exact"}}
    request = seal_trial_request(compiled["request"], compiled["independent_measurements"],
                                 instruments=instruments, bindings=bindings, budget=budget)
    truth = compiled["truth"]
    frozen = {"identity": identity, "evidence": truth[IDENTITY]["evidence"], "independent_group": independent_group,
              "stratum": stratum, "profile": "E06", "gate": "G08", "fixtures": ["D12"],
              "observables": ["speaker_similarity"], "workedObservations": {"D12": {"independent_identity": "speaker_similarity"}},
              "workedEquations": [], "annexClauses": list(annex_clauses), "instruments": bindings,
              "requestDigest": observed_fingerprint(request, budget), "truthDigest": observed_fingerprint(truth, budget)}
    freeze_identity(request, frozen, truth, budget)
    return frozen, {**{key: frozen[key] for key in ("identity", "evidence", "independent_group", "stratum", "profile")},
                    "request": request, "truth": truth}


def freeze_identity(request, frozen, truth, budget):
    from .worked_technical_trials import require_enrollment
    enrolled, policy = truth.get(IDENTITY), truth.get(POLICY)
    route = request.get(REQUEST)
    steps = request.get("experiments", {}).get("candidate", {}).get("steps")
    if (frozen.get("workedObservations") != {"D12": {"independent_identity": "speaker_similarity"}}
            or frozen.get("fixtures") != ["D12"] or not isinstance(enrolled, dict)
            or enrolled.get("evidence") != frozen.get("evidence") or not isinstance(policy, dict)
            or set(policy) != {"export_policy", "max_input_bytes"} or not isinstance(steps, list) or len(steps) != 2
            or not isinstance(steps[0], dict)):
        fail("D12 speaker evidence needs its own independently frozen novel voice and observer")
    compiled = compile_identity(route=route, enrolled=enrolled, production=steps[0].get("request"), **policy)
    require_enrollment("D12", compiled, frozen, request, truth, budget)
    if frozen["instruments"]["speaker_similarity"]["owner"] in {enrolled[k]["namespace"] for k in ("voice", "character", "observer")}:
        fail("D12 calibrated probe and its final exact evaluator cannot share a production role")
    return {"route": route, "enrolled": enrolled, "steps": [steps[0]], "identityStep": steps[1]}


def verify_novel_spans(con, perf, realized, enrolled, budget):
    from .d12_voice_trials import _phone_duration
    if (con.get("source") is not None or not isinstance(realized.get("vocalState"), dict)
            or realized["vocalState"].get("mode") != "articulatory-source-filter"
            or sha256(con["transcript"].encode("utf-8")).hexdigest() != enrolled["novelTextSha256"]):
        fail("D12 similarity must use actual novel K01 articulation, not playback or an input recording")
    _phone_duration(perf, (), budget)
    units, registers = perf["units"], perf.get("register")
    if not isinstance(registers, list) or len(registers) != len(units):
        fail("D12 probe lacks the actual per-phone register trajectory")
    index = 0
    for annotated in enrolled["spans"]:
        budget.charge(work=1)
        while index < len(units) and units[index]["endSample"] <= annotated["startSample"]:
            index += 1
            budget.charge(work=1)
        if (index >= len(units) or units[index]["startSample"] > annotated["startSample"]
                or units[index]["endSample"] < annotated["endSample"] or units[index].get("symbol") != annotated["phone"]
                or not isinstance(registers[index], dict) or registers[index].get("sample") != units[index]["startSample"]
                or registers[index].get("value") != annotated["register"]):
            fail("D12 held-out comparison window differs from the actual speech phone and register")


def observe_identity(outcome, reports, binding, budget):
    from .conformance import reserved
    from .native_experiments import resolve_observed
    from .ownership import inventory
    enrolled = binding["enrolled"]
    observer = enrolled["observer"]
    steps = outcome.native_state["steps"]
    row = steps.get(STEP, {})
    value, proof = row.get("result"), row.get("observation", {})
    if (not isinstance(value, dict) or not isinstance(proof, dict)
            or any(value.get(k) != observer[k] for k in (*PINS, "mechanism"))
            or proof.get("actualNativeDispatch") is not True or proof.get("nativeRequestMethod") != "nativeInvoke"
            or proof.get("nativeOperation") != observer["operation"] or proof.get("sourceNamespace") != observer["namespace"]
            or proof.get("sourceRevision") != observer["revision"] or not proof.get("nativeReceipt")
            or proof["nativeReceipt"] != value.get("receipt") or proof.get("resultDigest") != observed_fingerprint(value, budget)):
        fail("D12 calibrated speaker comparison needs its actual independent dispatch and retained result")
    call = binding["identityStep"]["request"]
    export = steps["speech"]["result"]["result"]["artifacts"][0]
    size = sum(inventory((call, export)).values())
    with reserved(budget, size * 5 + 4096):
        budget.charge(work=size)
        request = resolve_observed(call, steps, budget)
        if (request["inputs"]["probe"]["export"] != export or proof.get("requestDigest") != digest(request)):
            fail("D12 independent voice comparison did not receive the actual newly produced WAV")
    result = value.get("result")
    actual = outcome.outputs[_artifact("speech", "wav")]
    expected = {"source": {"kind": "reopened-generated-waveform", "sampleRate": RATE,
                           "frames": reports["speech"]["sampleCount"]}, "sha256": actual.sha256}
    if (not isinstance(result, dict) or result.get("authorityChanged") is not False
            or result.get("listeningAcceptance") != "pending-independent-blinded-listening"
            or result.get("calibrationRevision") != enrolled["calibrationRevision"] or result.get("probe") != expected
            or not isinstance(result.get("evidence"), list) or len(result["evidence"]) != len(enrolled["captures"])):
        fail("D12 calibrated probe is not the independently reopened WAV, source authority or exact enrollment")
    for observed, capture in zip(result["evidence"], enrolled["captures"], strict=True):
        budget.charge(work=1)
        if (observed != {k: capture[k] for k in ("source", "sha256", "work", "session", "partition")}
                or observed["sha256"] == actual.sha256):
            fail("D12 actual independently measured captures differ from the authorized separated recordings")
    comparison = result.get("comparison")
    if not isinstance(comparison, dict) or comparison.get("identityAsserted") is not False:
        fail("D12 vocal similarity cannot promote a canonical identity")
    observed = {"schema": "asterion.d12-calibrated-identity/1", "actualVoiceModes": reports,
                "comparison": comparison, "observer": observer, "probe": expected,
                "calibrationRevision": result["calibrationRevision"], "identityOrListeningEstablished": False}
    # An indeterminate/insufficient observation remains unknown or rejected.
    # No default threshold or candidate label can stand in for the bound.
    if all(_number(comparison.get(key)) for key in ("genuineUpper", "impostorLower", "probeDistance")):
        observed["calibrationGap"] = comparison["impostorLower"] - comparison["genuineUpper"]
    return observed
