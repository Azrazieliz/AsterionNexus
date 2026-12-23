"""D11/G07 owned Sound, actual score, physical nonmusic and decoded playback.

This qualification source executes only through the existing full-product
grant and signed independent evaluator. Nothing here invents a calibrated
acoustic capture, listening verdict, or model competence.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math
import re

from .contracts import OwnedFault, digest
from .g11_clean_sound import score_clock
from .g11_pcm import pcm24_digest
from .native_evaluation import observed_fingerprint

REQUEST = "d11SoundRoute"
TRUTH = "D11IndependentSound"
OUTPUT = "d11-independent-sound"
MODES = ("music", "acoustic")
MIME = {"wav": "audio/wav", "flac": "audio/flac"}
RATE = 48000
GATES = {name: "G07/D11/" + name for name in ("complete_form", "nonmusic_impulses", "stems", "true_peak")}
WORKED = {"general_composition": "complete_form", "nonmusic_impulse": "nonmusic_impulses",
          "independent_acoustics": "nonmusic_impulses", "aligned_stems": "stems",
          "decoded_audio": "stems", "measured_true_peak": "true_peak"}
DEVELOPMENT = "d11OriginalDevelopment"
DEVELOPMENT_GATES = {"complete_form": "G07/D11/motif_development"}
DEVELOPMENT_WORKED = {"motif_development": "complete_form"}
DEVELOPMENT_EQUATIONS = ("motif_onsets_seconds", "inverted_midi_notes")
PHYSICAL = "d11PhysicalScope"
PHYSICAL_EQUATIONS = ("pluck_period_samples","knock_first_sample","reflection_seconds")
DOMAIN = b"ASTERION/D11/independent-sound-pcm24/v1\0"
ROOT = "/conventional/" + OUTPUT


def fail(message):
    raise OwnedFault("invalid_d11_sound", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _num(value):
    if type(value) not in (int, float):
        return False
    try:
        return math.isfinite(value)
    except OverflowError:
        return False


def _label(mode, format_, stem=None):
    return "d11-" + mode + "-" + (format_ if stem is None else "stem-" + str(stem))


def _artifact_roster(mode, route, enrolled):
    names = [(format_, None) for format_ in MIME]
    names.extend(("wav", i) for i in range(len(enrolled["stems"][mode])))
    return [{"id": _label(mode, format_, stem), "pointer": "/result/artifacts/" + str(i),
             "kind": "inline-codec", "mediaTypes": [MIME[format_]], "maximumBytes": route["maximumAudioBytes"]}
            for i, (format_, stem) in enumerate(names)]


def _readers(route, enrolled):
    readers = {}
    for mode in MODES:
        for i, entry in enumerate(_artifact_roster(mode, route, enrolled)):
            codec = "flac" if i == 1 else "wav"
            row = {"mediaTypes": entry["mediaTypes"], "maximumFrames": route["maximumFrames"],
                   "maximumChannels": route["maximumChannels"], "maximumBytes": route["maximumAudioBytes"],
                   "pcm24Container": codec}
            if i == 0:
                row["truePeakPhases"] = enrolled["truePeak"]["phases"]
            readers[entry["id"]] = row
    return readers


def _validate(route, enrolled, evidence):
    if (not isinstance(route, dict) or set(route) != {"producer", "maximumFrames", "maximumChannels", "maximumAudioBytes"}
            or not _token(route["producer"]) or any(type(route[k]) is not int or route[k] <= 0
                for k in ("maximumFrames", "maximumChannels", "maximumAudioBytes"))
            or route["maximumChannels"] > 8):
        fail("D11 requires the actual E05 producer and bounded conventional Sound scope")
    if (not isinstance(enrolled, dict) or set(enrolled) !=
            {"evidence", "source", "stems", "impulseStem", "pluckStem", "truePeak", "arrivals"}
            or not _token(evidence) or enrolled["evidence"] != evidence):
        fail("D11 needs its independently frozen audible and score scope")
    source = enrolled["source"]
    if (not isinstance(source, dict) or set(source) != {"namespace", "revision", "mechanism"}
            or not _token(source["namespace"]) or not _pin(source["revision"]) or not _token(source["mechanism"])):
        fail("D11 must name its exact original owning revision and actual mechanism identity")
    stems = enrolled["stems"]
    if (not isinstance(stems, dict) or set(stems) != set(MODES)
            or any(not isinstance(rows, list) or not 1 <= len(rows) <= 64
                   or any(not _token(i) for i in rows) or len(set(rows)) != len(rows) for rows in stems.values())
            or len(stems["music"]) < 2 or enrolled["pluckStem"] not in stems["music"]
            or enrolled["impulseStem"] not in stems["acoustic"]):
        fail("D11 independently enrolls all musical stems and a distinct actual nonmusic impulse stem")
    peak = enrolled["truePeak"]
    if (not isinstance(peak, dict) or set(peak) != {"phases", "ceiling"}
            or not _num(peak["ceiling"]) or not 0 < peak["ceiling"] <= 1
            or not isinstance(peak["phases"], list) or not 2 <= len(peak["phases"]) <= 64
            or any(not isinstance(phase, list) or not 2 <= len(phase) <= 256
                   or any(not _num(x) for x in phase) for phase in peak["phases"])):
        fail("D11 must supply independent calibrated finite true-peak phases and a physical ceiling")
    arrivals = enrolled["arrivals"]
    if (not isinstance(arrivals, dict) or set(arrivals) != {"referenceSha256", "response", "windows"}
            or not _pin(arrivals["referenceSha256"]) or not isinstance(arrivals["response"], dict)
            or arrivals["response"].get("sampleRate") != RATE or arrivals["response"].get("originFrame") != 0
            or type(arrivals["response"].get("frames")) is not int
            or not 0 < arrivals["response"]["frames"] <= route["maximumFrames"]
            or type(arrivals["response"].get("channels")) is not int
            or not 0 < arrivals["response"]["channels"] <= route["maximumChannels"]
            or not isinstance(arrivals["windows"], list) or len(arrivals["windows"]) != 2):
        fail("D11 requires an independently frozen direct/reflected acoustic reference and sample clock")
    frontier = 0
    for row in arrivals["windows"]:
        if (not isinstance(row, dict) or set(row) != {"startFrame", "endFrame"}
                or any(type(value) is not int for value in row.values())
                or not frontier <= row["startFrame"] < row["endFrame"] <= arrivals["response"]["frames"]
                or row["endFrame"] - row["startFrame"] < 4):
            fail("D11 calibrated direct and reflected windows must be separately frozen and disjoint")
        frontier = row["endFrame"]


def _request(route, enrolled, takes):
    if not isinstance(takes, dict) or set(takes) != set(MODES):
        fail("D11 requires a separate ordinary music composition and nonmusic operation")
    steps = []
    for mode in MODES:
        call = takes[mode]
        inputs = call.get("inputs") if isinstance(call, dict) else None
        operation = call.get("operation") if isinstance(call, dict) else None
        if (not isinstance(call, dict) or set(call) != {"method", "operation", "revision", "seed", "inputs"}
                or call["method"] != "nativeInvoke" or not isinstance(operation, str)
                or re.fullmatch(r"produce/[A-Za-z0-9_.-]{1,160}", operation) is None
                or call["revision"] != enrolled["source"]["revision"] or not isinstance(inputs, dict)
                or inputs.get("revision") != call["revision"] or inputs.get("seed") != call["seed"]
                or not isinstance(inputs.get("instruction"), str) or not inputs["instruction"].strip()
                or inputs.get("soundMode") != mode or any(inputs.get(k) is not None
                     for k in ("nativeScore", "producer", "voiceProvider", "selection", "referenceRole", "referenceWindow"))
                or any(inputs.get(k) not in (None, {}, []) for k in ("nativeInputs", "voiceLyrics", "processing"))):
            fail("D11 ordinary standalone Sound must originate the actual score and nonmusic source, not ingest a supplied solution")
        steps.append({"id": mode, "file": route["producer"], "request": deepcopy(call),
                      "artifacts": _artifact_roster(mode, route, enrolled)})
    return {REQUEST: deepcopy(route), "experiments": {"candidate": {"schema": "asterion.native-experiment/1",
            "immutableReceivers": [route["producer"]], "steps": steps}}, "outputObservations": {"candidate": _readers(route, enrolled)}}


def compile_route(*, route, enrolled, takes, tolerances, arrival_policy, export_policy, max_input_bytes):
    from .independent_metrics import compile_instrument

    _validate(route, enrolled, enrolled.get("evidence") if isinstance(enrolled, dict) else None)
    request = _request(route, enrolled, takes)
    # The two melodic equations belong to distinct K05 phrases performed
    # through E05, not to a single triple in an unrelated stand-alone take.
    fields = {"maximumLag", "lagScaleFrames", "levelScaleDb", "correlationScale", "minimumMeanSquare", "missingArrivalLoss"}
    if (not isinstance(tolerances, dict) or set(tolerances) != {"arrivals"}
            or any(not _num(value) or value < 0 for value in tolerances.values())
            or not isinstance(arrival_policy, dict) or set(arrival_policy) != fields
            or not _num(arrival_policy["missingArrivalLoss"]) or arrival_policy["missingArrivalLoss"] <= tolerances["arrivals"]
            or type(arrival_policy["maximumLag"]) is not int or arrival_policy["maximumLag"] <= 0):
        fail("D11 rules require independent bounded quantitative errors, including a real missing-arrival failure")
    direct, reflected = enrolled["arrivals"]["windows"]
    lag = arrival_policy["maximumLag"]
    if (direct["startFrame"] < lag or direct["endFrame"] + lag > reflected["startFrame"] - lag
            or reflected["endFrame"] + lag > route["maximumFrames"]):
        fail("D11 calibrated arrival search has overlapping or unbounded independent windows")
    from .checkpoint19_worked_fixtures import compile_worked_fixture
    request[PHYSICAL] = {"policy":deepcopy(export_policy), "bytes":max_input_bytes,
                         "tolerances":deepcopy(tolerances), "arrivalPolicy":deepcopy(arrival_policy)}
    reference = compile_worked_fixture("D11", equations=PHYSICAL_EQUATIONS,
        selectors={key:ROOT+"/"+key for key in PHYSICAL_EQUATIONS},
        tolerances={"pluck_period_samples":1e-7,"knock_first_sample":1e-10,"reflection_seconds":1e-10},
        export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=1,maximum_checks=1)
    descriptors = list(reference["independent_measurements"])
    for observable, checks in (
            ("complete_form", [{"actual": "/actualNativeScoreAndForm", "relation": "equal", "literal": True}]),
            ("stems", [{"actual": "/allActualStemsAndMastersMatch", "relation": "equal", "literal": True}]),
            ("true_peak", [{"actual": "/measuredTruePeak/" + mode, "relation": "less-or-equal", "truth": "/truePeak/ceiling"}
                           for mode in MODES])):
        name = GATES[observable]
        descriptor = {"operation": "evaluation.measure/" + name, "export_policy": deepcopy(export_policy),
            "max_input_bytes": max_input_bytes,
            "specification": {"schema": "asterion.independent-measurement/1", "metric": name,
                "measure": "assertions", "kind": "exact", "actual": ROOT, "truth": "/" + TRUTH,
                "maximumElements": 4096, "maximumChecks": len(checks), "maximumLoss": 0, "checks": checks,
                "observationScope": "Actual independently reopened D11 score, exact PCM24 and frozen true-peak evidence"}}
        compile_instrument(descriptor)
        descriptors.append(descriptor)
    name = GATES["nonmusic_impulses"]
    acoustic = {"operation": "evaluation.measure/" + name, "export_policy": deepcopy(export_policy),
        "max_input_bytes": max_input_bytes, "specification": {"schema": "asterion.independent-measurement/1",
            "metric": name, "measure": "acoustic-arrivals", "kind": "exact",
            "actual": ROOT + "/acousticArrivalInput", "truth": "/" + TRUTH + "/arrivals", "channel": 0,
            "maximumElements": route["maximumFrames"] * route["maximumChannels"], "maximumChecks": 2,
            "maximumLoss": tolerances["arrivals"], "observationScope":
                "Actual independently decoded driven nonmusic response against calibrated held-out direct and reflected PCM",
            **arrival_policy}}
    compile_instrument(acoustic)
    descriptors.append(acoustic)
    return {"request": request, "truth": {TRUTH: deepcopy(enrolled), **reference["protectedTruth"]},
            "independent_measurements": descriptors}


def seal_task(compiled, *, identity, independent_group, stratum, annex_clauses, instruments, budget):
    from .wp04_instrument_enrollment import seal_trial_request

    if not all(_token(value) for value in (identity, independent_group, stratum)):
        fail("D11 seal needs its independently allocated task, cohort and stratum")
    descriptors = compiled["independent_measurements"]
    metrics = {row["specification"]["metric"] for row in descriptors}
    development = DEVELOPMENT in compiled["request"]
    gates, worked = (DEVELOPMENT_GATES, DEVELOPMENT_WORKED) if development else (GATES, WORKED)
    equations = sorted(metrics - set(gates.values()))
    assignments = {**gates, **{name:name for name in equations}}
    if not isinstance(instruments, dict) or set(instruments) != metrics or set(assignments.values()) != metrics:
        fail("D11 exact signed independent evaluator allocation is incomplete")
    bindings = {key: {"identity": name, "owner": instruments[name].owner,
                      "revision": instruments[name].revision, "kind": "exact"} for key, name in assignments.items()}
    request = seal_trial_request(compiled["request"], descriptors, instruments=instruments, bindings=bindings, budget=budget)
    truth = compiled["truth"]
    evidence = truth[TRUTH]["evidence"]
    frozen = {"identity": identity, "evidence": evidence, "independent_group": independent_group,
              "stratum": stratum, "profile": "K05" if development else "E05", "gate": "G07", "fixtures": ["D11"],
              "observables": list(gates), "workedObservations": {"D11": dict(worked)}, "workedEquations": equations,
              "annexClauses": list(annex_clauses), "instruments": bindings,
              "requestDigest": observed_fingerprint(request, budget), "truthDigest": observed_fingerprint(truth, budget)}
    freeze_route(request, frozen, truth, budget)
    return frozen, {**{key: frozen[key] for key in ("identity", "evidence", "independent_group", "stratum", "profile")},
                    "request": request, "truth": truth}


def freeze_route(request, frozen, truth, budget):
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    route, enrolled = request.get(REQUEST), truth.get(TRUTH)
    if "D11" not in frozen.get("fixtures", ()):
        if DEVELOPMENT in request or PHYSICAL in request or route is not None or enrolled is not None:
            fail("An unrelated trial cannot borrow a D11 independent Sound route")
        return None
    if (DEVELOPMENT in request or "motif_development" in frozen.get("workedObservations", {}).get("D11", {})
            or set(frozen.get("workedEquations", ())) & {"D11/" + k for k in DEVELOPMENT_EQUATIONS}):
        return _freeze_development(request, frozen, truth, budget)
    equations = {"D11/" + k for k in PHYSICAL_EQUATIONS}
    if route is None and enrolled is None and PHYSICAL not in request and not (
            set(frozen.get("workedObservations", {}).get("D11", ())) & set(WORKED)
            or set(frozen.get("workedEquations", ())) & equations):
        return None
    if (frozen.get("gate") != "G07" or frozen.get("profile") != "E05"
            or not isinstance(request.get(TRIAL_ENROLLMENT_KEY), dict)):
        fail("D11 requires actual E05/G07 allocation and independently reopened signed evaluators")
    _validate(route, enrolled, frozen.get("evidence"))
    if any(row.get("owner") == enrolled["source"]["namespace"] for row in frozen["instruments"].values()):
        fail("D11 measurement cannot be owned by its Sound candidate")
    experiments = request.get("experiments", {})
    steps = experiments.get("candidate", {}).get("steps")
    if (not isinstance(steps, list) or len(steps) != len(MODES) or set(experiments) != {"candidate"}
            or any(not isinstance(step, dict) or step.get("id") != mode for step, mode in zip(steps, MODES, strict=True))
            or request.get("processTrials")):
        fail("D11 requires its exact live producer, not an alternate process or comparison")
    budget.charge(work=64 + sum(len(rows) for rows in enrolled["stems"].values()))
    arrivals = enrolled["arrivals"]
    if observed_fingerprint(arrivals["response"], budget) != arrivals["referenceSha256"]:
        fail("D11 independently retained acoustic reference no longer matches its frozen PCM identity")
    scope = request.get(PHYSICAL)
    bindings = {**GATES, **{k:k for k in equations}}
    proofs = request[TRIAL_ENROLLMENT_KEY]
    if (not isinstance(scope,dict) or set(scope) != {"policy","bytes","tolerances","arrivalPolicy"}
            or frozen.get("fixtures") != ["D11"] or frozen.get("workedObservations") != {"D11":WORKED}
            or set(frozen.get("workedEquations",())) != equations or set(frozen["instruments"]) != set(bindings)
            or set(proofs) != set(bindings.values())):
        fail("D11 physical equations require the actual standalone signed producer and all independent measurements")
    expected = compile_route(route=route,enrolled=enrolled,takes={step["id"]:step.get("request") for step in steps},
        export_policy=scope["policy"],max_input_bytes=scope["bytes"],tolerances=scope["tolerances"],
        arrival_policy=scope["arrivalPolicy"])
    if (any(request.get(k) != value for k,value in expected["request"].items())
            or observed_fingerprint(truth,budget) != observed_fingerprint(expected["truth"],budget)
            or any(frozen["instruments"][k].get("identity") != v or frozen["instruments"][k].get("kind") != "exact"
                   for k,v in bindings.items())
            or any(proofs[d["specification"]["metric"]].get("descriptorSha256") != observed_fingerprint(d,budget)
                   for d in expected["independent_measurements"])):
        fail("D11 physical selectors, equations, arrival policy or actual producer sequence were substituted")
    return {"route": route, "enrolled": enrolled, "steps": steps}


def validate_session(session, binding):
    if DEVELOPMENT in binding:
        from .d04_artist_trials import validate_session as validate_audition
        return validate_audition(session, binding)
    role, source = binding["route"]["producer"], binding["enrolled"]["source"]
    actor = session.files.get(role)
    if (session.primary != role or actor is None
            or (actor.namespace, actor.revision, actor.profile) != (source["namespace"], source["revision"], "E05")):
        fail("D11 live native session substituted the frozen actual E05 producer")


def _logical_motif(score, motif, budget):
    budget.charge(work=len(score["events"]))
    events = {row.get("id"): row for row in score["events"]}
    clock, pitches = [], []
    for identity in motif["events"]:
        budget.charge(work=16)
        row = events.get(identity)
        if not isinstance(row, dict) or row.get("kind") != "note" or row.get("source") != motif["source"]:
            fail("Independently enrolled D11 motif does not name actual notes from the frozen stem")
        t, hz = row.get("start"), row.get("frequency_hz")
        if (not isinstance(t, dict) or type(t.get("numerator")) is not int
                or type(t.get("denominator")) is not int or t["denominator"] <= 0
                or max(t["numerator"].bit_length(), t["denominator"].bit_length()) > 127
                or not _num(hz) or not 0 < hz < RATE / 2):
            fail("D11 native notes escaped the bounded independent clock and pitch domain")
        clock.append(Fraction(t["numerator"], t["denominator"]))
        pitches.append(69 + 12 * math.log2(hz / 440))
    if any(a >= b for a,b in zip(clock, clock[1:])):
        fail("D11 motif precedence is not the actual ordered native onset path")
    return [float(t) for t in clock], pitches


def _signal_digest(signal, frames, channels, gain, budget):
    if (not isinstance(signal, dict) or signal.get("shape") != [1, channels, frames]
            or not isinstance(signal.get("values"), list) or len(signal["values"]) != frames * channels):
        fail("D11 does not retain the exact actual owned sound samples on the frozen clock")
    return pcm24_digest(frames, channels, lambda i, c: signal["values"][c * frames + i] * gain,
                        budget, native=True, domain=DOMAIN, fail=fail)


def _actual_pcm(outcome, records, native_artifact, mode, extension, index, source, route, budget, *, identity=None):
    name = identity or _label(mode, extension, index)
    artifact, row = outcome.outputs.get(name), records.get(name, {})
    decoded = row.get("decoded", {})
    if (not isinstance(native_artifact, dict) or native_artifact.get("mime") != MIME[extension]
            or artifact is None or artifact.identity != name or artifact.resource is not None
            or artifact.media_type != MIME[extension] or artifact.sha256 != native_artifact.get("sha256")
            or (artifact.namespace, artifact.revision) != (source["namespace"], source["revision"])
            or not 0 < artifact.size <= route["maximumAudioBytes"] or row.get("sha256") != artifact.sha256
            or decoded.get("decoder") != "independent-libsndfile/1" or decoded.get("originFrame") != 0
            or decoded.get("sampleRate") != RATE or type(decoded.get("frames")) is not int
            or not 0 < decoded["frames"] <= route["maximumFrames"]
            or type(decoded.get("channels")) is not int or not 0 < decoded["channels"] <= route["maximumChannels"]):
        fail("D11 conventional Sound does not belong to the exact actual producer and common origin")
    value = pcm24_digest(decoded["frames"], decoded["channels"], lambda i,c: float(decoded["audio"][i,c]),
                        budget, native=False, domain=DOMAIN, fail=fail)
    return decoded, value


def observe_trial(outcome, records, binding, budget):
    if DEVELOPMENT in binding:
        return _observe_development(outcome, records, binding, budget)
    route, enrolled, state = binding["route"], binding["enrolled"], outcome.native_state
    source, role = enrolled["source"], route["producer"]
    pin = {key:source[key] for key in ("namespace", "revision")}
    before = state.get("receiversBefore")
    closure = before.get(role) if isinstance(before, dict) else None
    if (outcome.profile != "E05" or state.get("files", {}).get(role) != {**pin, "profile":"E05"}
            or not isinstance(closure, dict) or before != state.get("receiversAfter") or set(before) != {role}
            or any(closure.get(key) != value for key,value in pin.items())
            or closure.get("materialized") is not True or closure.get("authority") != "authorized-for-observation"
            or not _pin(closure.get("closureDigest")) or not _pin(closure.get("signedManifestChunk"))):
        fail("D11 actual independently reopened Sound closure was changed or substituted")
    from .d11_physical_sound import measure_source
    actual, peaks, acoustic, physical = {}, {}, None, {}
    for step in binding["steps"]:
        mode, call = step["id"], step["request"]
        envelope = state.get("steps", {}).get(mode, {})
        value, proof = envelope.get("result"), envelope.get("observation", {})
        if (not isinstance(value, dict) or any(value.get(key) != factor for key,factor in source.items())
                or proof.get("actualNativeDispatch") is not True or proof.get("nativeRequestMethod") != "nativeInvoke"
                or proof.get("nativeOperation") != call["operation"] or proof.get("sourceNamespace") != pin["namespace"]
                or proof.get("sourceRevision") != pin["revision"] or proof.get("requestDigest") != digest(call)
                or proof.get("resultDigest") != observed_fingerprint(value, budget)):
            fail("D11 actual Sound result differs from the frozen ordinary native producer invocation")
        result = value.get("result")
        names = enrolled["stems"][mode]
        if (not isinstance(result, dict) or result.get("state") != "unaccepted-candidate"
                or not isinstance(result.get("artifacts"), list) or len(result["artifacts"]) != len(names) + 2
                or not isinstance(result.get("objects"), list) or len(result["objects"]) != len(names) + 2
                or not isinstance(result.get("outputs"), list) or len(result["outputs"]) != 1
                or any(not isinstance(row, dict) or not _token(row.get("id")) for row in (*result["artifacts"], *result["objects"]))
                or len({row["id"] for row in result["artifacts"]}) != len(result["artifacts"])):

            fail("D11 actual E05 result omitted or substituted the complete native production and stem set")
        by_id = {row.get("id"):row for row in result["objects"]}
        native, media = by_id.get(result.get("construction"), {}), by_id.get(result["outputs"][0], {})
        body, shown = native.get("payload"), media.get("payload")
        if (len(by_id) != len(result["objects"]) or native.get("type") != "owned:E05-construction"
                or media.get("type") != "media:audio" or not isinstance(body, dict) or not isinstance(shown, dict)
                or body.get("schema") != "asterion.retained-e05-stems/1" or body.get("soundMode") != mode
                or body.get("nativeScore") is not None or body.get("scoreTokens") is None
                or shown.get("score") != body.get("score") or shown.get("nativeScore") is not None
                or shown.get("construction") != result["construction"] or shown.get("sameTimeOrigin") is not True):
            fail("D11 must retain its originally produced score, common origin and ordinary whole output")
        score, stems, listed = body["score"], body.get("stems"), shown.get("stems")
        frames, channels = shown.get("samples"), shown.get("channels")
        if (shown.get("sampleRate") != RATE or type(frames) is not int or not 0 < frames <= route["maximumFrames"]
                or type(channels) is not int or not 0 < channels <= route["maximumChannels"]
                or not isinstance(stems, list) or not isinstance(listed, list) or len(stems) != len(names) or len(listed) != len(names)
                or any(not isinstance(row, dict) for row in (*stems, *listed))):
            fail("D11 actual master and all stems must remain in the independently admitted PCM scope")
        clock = score_clock(score, RATE, frames, mode, budget)
        if ([row.get("id") for row in score["sources"]] != names or [row.get("id") for row in stems] != names
                or [row.get("id") for row in listed] != names):
            fail("D11 no actual owned, editable or exported score stem may be omitted or exchanged")
        master = _signal_digest(body.get("audio"), frames, channels, 1, budget)
        for i, extension in enumerate(MIME):
            artifact = result["artifacts"][i]
            decoded, measured = _actual_pcm(outcome, records, artifact, mode, extension, None, source, route, budget)
            if (artifact.get("construction") != result["construction"]
                    or decoded["frames"] != frames or decoded["channels"] != channels or measured != master
                    or (decoded.get("samplePeak") or 0) <= 0):
                fail("D11 independently decoded master differs from the actual native output")
            if extension == "wav":
                peak = decoded.get("reconstructionPeak")
                if not _num(peak) or peak <= 0:
                    fail("D11 independently calibrated actual true-peak observation is missing")
                peaks[mode] = peak
        mastering = body.get("mastering")
        gain = mastering.get("masterGain") if isinstance(mastering, dict) else None
        if not _num(gain) or not 0 < gain <= 1:
            fail("D11 must retain its actual native master level policy for playable stem comparison")
        for i, name in enumerate(names):
            stem, row, artifact = stems[i], listed[i], result["artifacts"][2+i]
            owned = by_id.get(row.get("object"), {})
            payload = owned.get("payload", {})
            decoded, measured = _actual_pcm(outcome, records, artifact, mode, "wav", i, source, route, budget)
            if (owned.get("type") != "media:audio" or payload.get("sourceRole") != name
                    or payload.get("resource") != artifact.get("id") or artifact.get("construction") != result["construction"]
                    or payload.get("construction") != result["construction"] or payload.get("sampleRate") != RATE
                    or decoded["frames"] > frames
                    or _signal_digest(stem.get("signal"), decoded["frames"], decoded["channels"], gain, budget) != measured):
                fail("D11 independently reopened stem differs from the exact authored same-origin PCM and native gain")
            if name == enrolled["pluckStem" if mode == "music" else "impulseStem"]:
                if (decoded.get("samplePeak") or 0) <= 0:
                    fail("D11 physical source did not survive independently decoded stem playback")
                physical.update(measure_source(mode,score,score["sources"][i],stem,clock["formSamples"],
                                               route,enrolled["arrivals"]["windows"],budget))
            if mode == "acoustic" and name == enrolled["impulseStem"]:
                native_source = stem.get("nativeSource")
                if (not isinstance(native_source, dict) or not isinstance(native_source.get("physicalConstruction"), dict)
                        or not any(row["source"] == name and row["kind"] not in ("note", "rest") for row in score["events"])
                        or (decoded.get("samplePeak") or 0) <= 0):
                    fail("D11 actual reopened impulse must originate in the selected native nonmusic construction")
                acoustic = {"response": decoded}
        actual[mode] = {"masterPcm24Sha256": master, "actualSameOriginStemCount": len(names), **clock}
    if acoustic is None or set(physical) != set(PHYSICAL_EQUATIONS):
        fail("D11 requires independently reopened plucked and nonmusical source responses")
    return {"schema": "asterion.d11-independent-sound/1", "actualNativeScoreAndForm": True,
            "allActualStemsAndMastersMatch": True, "actualModes": actual, "measuredTruePeak": peaks,
            "acousticArrivalInput": acoustic, **physical,
            "perceptualNoveltyOrQualityEstablished": False}


def compile_development(*, route, enrolled, export_policy, max_input_bytes):
    """The original K05 development inside D11, separately from standalone E05.

    Reuse the signed original-audition transport and codec slots. No proposed
    score, recording, instrument waveform or worked values enter either file.
    """
    import re
    from .checkpoint19_worked_fixtures import compile_worked_fixture
    from .d04_artist_trials import _request as audition_request
    from .independent_metrics import compile_instrument

    bounds = {"maximumEvents", "maximumFrames", "maximumChannels", "maximumAudioBytes", "bars", "ticksPerBeat"}
    if (not isinstance(route, dict) or set(route) != {*bounds, "era", "seed"}
            or any(type(route[k]) is not int or route[k] <= 0 for k in bounds)
            or route["ticksPerBeat"] % 2 or route["maximumChannels"] > 8 or not _token(route["era"])
            or not _pin(route["seed"]) or not isinstance(enrolled, dict)
            or set(enrolled) != {"evidence", "sources", "instruments", "parts"}
            or not _token(enrolled["evidence"]) or not isinstance(enrolled["sources"], dict)
            or set(enrolled["sources"]) != {"artist", "sound"}):
        fail("D11 development requires an independently pinned original Artist, Sound, seed and exact grid")
    for role, fields in (("artist", {"profileObject","compose","audition","articulate"}),
                         ("sound", {"operation","mechanism"})):
        pin = enrolled["sources"][role]
        if (not isinstance(pin,dict) or set(pin) != {"namespace","revision","manifestChunk","closureDigest",*fields}
                or not all(_pin(pin[key]) for key in ("revision","manifestChunk","closureDigest"))
                or not all(_token(pin[key]) for key in ("namespace",*fields))):
            fail("D11 exact signed original and callback pins are required")
    artist, sound = (enrolled["sources"][key] for key in ("artist","sound"))
    roster, parts = enrolled["instruments"], enrolled["parts"]
    if (artist["namespace"] == sound["namespace"] or len({artist[k] for k in ("compose","audition","articulate")}) != 3
            or not re.fullmatch(r"produce/[A-Za-z0-9_.-]{1,160}", sound["operation"])
            or not isinstance(roster,dict) or not 3 <= len(roster) <= 64 or not all(map(_token,[*roster,*roster.values()]))
            or not isinstance(parts,dict) or set(parts) != {"plucked","low","suspension"}
            or not all(_token(k) and k in roster for k in parts.values()) or len(set(parts.values())) != 3):
        fail("D11 development needs distinct original melody, bass and suspended roles")
    request = audition_request({**route, "producerInputs": {}}, enrolled)
    request["experiments"]["candidate"]["steps"][-1]["request"]["inputs"].update(bars=route["bars"], tonic=60)
    request[DEVELOPMENT] = {"route":deepcopy(route),"policy":deepcopy(export_policy),"bytes":max_input_bytes}
    reference = compile_worked_fixture("D11", equations=DEVELOPMENT_EQUATIONS,
        selectors={key: ROOT + "/" + key for key in DEVELOPMENT_EQUATIONS},
        tolerances={"motif_onsets_seconds":0,"inverted_midi_notes":1e-9}, export_policy=export_policy,
        max_input_bytes=max_input_bytes, maximum_elements=3, maximum_checks=3)
    name = DEVELOPMENT_GATES["complete_form"]
    checks = [{"actual":"/"+key,"relation":"equal","literal":True} for key in
              ("originalDevelopment", "invertedIntervals", "doubledReturn", "performedSupport", "independentHarmony", "reopenedAudio")]
    descriptor = {"operation":"evaluation.measure/"+name,"export_policy":deepcopy(export_policy),
        "max_input_bytes":max_input_bytes,"specification":{"schema":"asterion.independent-measurement/1",
        "metric":name,"measure":"assertions","kind":"exact","actual":ROOT,"truth":"/"+TRUTH,
        "maximumChecks":len(checks),"maximumElements":128,"maximumLoss":0,"checks":checks,
        "observationScope":"D11 original K05 source-to-return relation performed in E05 and independently decoded"}}
    compile_instrument(descriptor)
    return {"request":request, "truth":{TRUTH:deepcopy(enrolled), **reference["protectedTruth"]},
            "independent_measurements":[*reference["independent_measurements"],descriptor]}


def _freeze_development(request, frozen, truth, budget):
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    case, proofs = request.get(DEVELOPMENT), request.get(TRIAL_ENROLLMENT_KEY)
    equations = {"D11/" + k for k in DEVELOPMENT_EQUATIONS}
    bindings = {**DEVELOPMENT_GATES, **{k:k for k in equations}}
    if (not isinstance(case, dict) or set(case) != {"route","policy","bytes"} or not isinstance(proofs,dict)
            or frozen["profile"] != "K05" or frozen["gate"] != "G07" or frozen["fixtures"] != ["D11"]
            or request.get("processTrials") or REQUEST in request or PHYSICAL in request
            or frozen.get("workedObservations") != {"D11":DEVELOPMENT_WORKED}
            or set(frozen.get("workedEquations",())) != equations or set(frozen["instruments"]) != set(bindings)
            or set(proofs) != set(bindings.values())):
        fail("D11 melodic equations require both independently performed phrases and their own signed instruments")
    held = truth.get(TRUTH)
    expected = compile_development(route=case["route"], enrolled=held, export_policy=case["policy"], max_input_bytes=case["bytes"])
    owners = {p["namespace"] for p in held["sources"].values()}
    if (frozen["evidence"] != held["evidence"] or truth != expected["truth"]
            or any(request.get(k) != value for k,value in expected["request"].items())
            or any(frozen["instruments"][k]["identity"] != v or frozen["instruments"][k]["owner"] in owners
                   or frozen["instruments"][k]["kind"] != "exact" for k,v in bindings.items())
            or any(proofs[d["specification"]["metric"]]["descriptorSha256"] != observed_fingerprint(d,budget)
                   for d in expected["independent_measurements"])):
        fail("D11 substituted the actual Artist audition, independent measurement, owner, truth or decoded outputs")
    return {DEVELOPMENT:True, "route":case["route"], "held":held, "experiment":request["experiments"]["candidate"]}


def _measure_return(realized, opening, closing, roles, budget):
    """Read six different performed incidences. Never pair one triple with itself."""
    ids = opening + closing
    if len(opening) != 3 or len(closing) != 3 or len(set(ids)) != 6:
        fail("D11 opening and return need six distinct performed events")
    lookup = {e["id"]: e for e in realized["events"]}
    phrases = [_logical_motif(realized, {"events":group,"source":roles["plucked"]}, budget)
               for group in (opening,closing)]
    (onsets, initial), (_, inverted) = phrases
    if (any(abs(actual-expected) > 1e-9 for actual,expected in zip(initial,[60,62,65],strict=True))
            or any(abs(after + before - 124) > 1e-9 for before,after in zip(initial,inverted,strict=True))):
        fail("D11 E4 return must invert the opening directed intervals, not merely contain three pitches")
    from .g11_clean_sound import _time
    start = _time(lookup[closing[0]]["start"])
    time = lambda e: _time(e["start"])
    length = lambda e: _time(e["duration"])
    for before, after in zip(opening,closing,strict=True):
        a,b = lookup[before], lookup[after]
        if (length(a) <= 0 or time(a)+length(a) > start or length(b) != 2*length(a)
                or time(b)-start != 2*time(a)):
            fail("D11 return must double each note duration and relative onset on its actual rational clock")
    bass = [e for e in lookup.values() if e["source"] == roles["low"] and time(e) == start]
    suspended = sorted((e for e in lookup.values() if e["source"] == roles["suspension"]),key=time)
    if (len(bass) != 1 or not math.isclose(bass[0]["frequency_hz"],440 * 2**(-17/12),rel_tol=1e-12)
            or not any(time(a) <= start < time(a)+length(a) == time(b)
                       and bass[0]["frequency_hz"] < min(a["frequency_hz"], b["frequency_hz"])
                       and any(math.isclose(abs(12*math.log2(b["frequency_hz"]/a["frequency_hz"])), step,
                                            abs_tol=1e-9) for step in (1,2))
                       for a,b in zip(suspended, suspended[1:]))):
        fail("D11 requires the performed E3 support below a separately voiced, stepwise resolving suspension")
    return onsets, inverted


def _verify_voice_solution(realized, return_id, roles, budget):
    """Independently solve backwards, not by trusting E05's path or total."""
    from .g11_clean_sound import _time
    from .conformance import reserved
    policy, solution = realized["voiceLeading"], realized["voiceSolution"]
    tuning = realized["nativeArtistAuthority"]["pitch"]
    frames, events, path = policy["frames"], realized["events"], solution["path"]
    initial = (policy["bassRange"]["initial"],policy["upperRange"]["initial"])
    leap, gap, step = policy["maximumLeap"],policy["minimumGap"],policy["resolutionStep"]
    if (solution["algorithm"] != "owned-joint-register-resolution-dp/1" or solution["protected"] is not True
            or (policy["lead"],policy["low"],policy["upper"]) != (roles["plucked"],roles["low"],roles["suspension"])
            or any(policy[k] != tuning[k] for k in ("semitonesPerOctave","referencePitch","referenceFrequencyHz"))
            or policy["semitonesPerOctave"] != 12 or not 2 <= len(frames) == len(path) <= len(events)
            or any(type(k) is not int or k < 1 for k in (gap,leap,step)) or step > 2):
        fail("D11 E05 omitted or substituted its actual bounded independent harmony choice")
    choices = sum(len(row["choices"]) + len(row["chordClasses"]) for row in frames)
    budget.charge(work=64*(choices+len(events)))
    with reserved(budget,4096+512*choices+1024*len(frames)):
        layers, selected, encountered = [], [], False
        previous_end = 0
        for frame,chosen in zip(frames,path,strict=True):
            indices = [frame[key+"Index"] for key in ("low","upper","lead")]
            if any(type(i) is not int or not 0 <= i < len(events) for i in indices):
                fail("D11 support points outside actual performed events")
            bass,high,lead = (events[i] for i in indices)
            start = _time(bass["start"])
            end = start+_time(bass["duration"])
            if ((bass["source"],high["source"],lead["source"]) != (policy["low"],policy["upper"],policy["lead"])
                    or _time(high["start"]) != start or _time(high["duration"]) != end-start
                    or not _time(lead["start"]) <= start < _time(lead["start"])+_time(lead["duration"])
                    or start < previous_end or (layers and layers[-1][1] and start != previous_end)
                    or type(frame["suspended"]) is not bool or chosen not in frame["choices"]):
                fail("D11 voice solution changed register identity, chronology or actual held chord timing")
            previous_end = end
            targets = set(frame["chordClasses"])
            feasible, displaced = {}, False
            pitch = lead["nativeArtistEvent"]["pitch"]
            for proposal in frame["choices"]:
                lo,hi,cost = proposal["low"],proposal["upper"],proposal["penalty"]
                if any(type(x) is not int for x in (lo,hi,cost)) or cost < 0:
                    fail("D11 invalid discrete voicing candidate")
                displaced |= abs(lo-pitch) < gap
                if (policy["bassRange"]["minimum"] <= lo <= policy["bassRange"]["maximum"]
                        and policy["upperRange"]["minimum"] <= hi <= policy["upperRange"]["maximum"]
                        and lo+gap <= hi <= pitch-gap and lo%12 in targets
                        and (hi%12 not in targets) == frame["suspended"]):
                    feasible[lo,hi] = min(cost,feasible.get((lo,hi),cost))
            pair = chosen["low"],chosen["upper"]
            if (pair not in feasible or pair != (bass["voicedPitch"],high["voicedPitch"])
                    or pair != (bass["nativeArtistEvent"]["pitch"],high["nativeArtistEvent"]["pitch"])):
                fail("D11 selected support was not the independently feasible performed pair")
            if lead["id"] == return_id and _time(lead["start"]) == start:
                if not displaced or not frame["suspended"] or not math.isclose(
                        bass["frequency_hz"],440*2**(-17/12),rel_tol=1e-12):
                    fail("D11 lacks a displaced register conflict and an actual suspended return above E3")
                encountered = True
            layers.append((feasible,frame["suspended"]))
            selected.append(pair)
        if not encountered or layers[-1][1]:
            fail("D11 E05 needs the actual return with a subsequent resolution")
        def movement(left,right,suspended):
            lower,upper = (abs(a-b) for a,b in zip(left,right,strict=True))
            if max(lower,upper)>leap or suspended and not 1 <= upper <= step:
                return None
            return lower+upper
        # Calculate each suffix minimum from the next layer. The producer
        # instead keeps its cheapest prefix ending at each current pair.
        suffix = layers[-1][0]
        for i in reversed(range(len(layers)-1)):
            this, suspended = layers[i]
            budget.charge(work=32*len(this)*len(suffix))
            updated = {}
            for pair,base in this.items():
                for target,cost in suffix.items():
                    change = movement(pair,target,suspended)
                    if change is not None and not (suspended and layers[i+1][1]):
                        total = base+change+cost
                        updated[pair] = min(total,updated.get(pair,total))
            suffix = updated
        optimum = min((cost+delta for pair,cost in suffix.items()
                       if (delta:=movement(initial,pair,False)) is not None),default=None)
        total = 0
        prior = initial
        for i,pair in enumerate(selected):
            resolving = i > 0 and layers[i-1][1]
            delta = movement(prior,pair,resolving)
            if delta is None or resolving and layers[i][1]:
                fail("D11 actual voicing broke the stepwise suspension or allowable movement")
            total += delta + path[i]["penalty"]
            prior = pair
        if total != optimum or total != solution["cost"]:
            fail("D11 performed support is not a minimum-cost legal E05 path")


def _observe_development(outcome, records, binding, budget):
    from .d04_artist_trials import _open, _records, _decode
    from .g11_clean_sound import _time
    from .conformance import reserved
    route, held = binding["route"], binding["held"]
    try:
        profile, native, result = _open(outcome, binding, budget)
        score, ticks = native["score"], route["ticksPerBeat"]
        era = profile["eras"][route["era"]]
        output, = result["outputs"]
        objects = _records(result["objects"],"id")
        construction, media = objects[result["construction"]], objects[output]
        body, shown = construction["payload"], media["payload"]
        realized = body["score"]
        if (result["state"] != "unaccepted-candidate" or construction["type"] != "owned:E05-construction"
                or media["type"] != "media:audio" or shown["sameTimeOrigin"] is not True
                or body["schema"] != "asterion.retained-e05-stems/1" or body["soundMode"] != "music"
                or shown["construction"] != result["construction"] or shown["score"] != realized
                or not body["nativeScore"] == shown["nativeScore"] == realized["nativeArtistAuthority"] == native
                or realized["receiverAdaptation"] is not False or body["mixEdit"] is not None or body["voiceProvider"] is not None
                or score["era"] != route["era"] or not score["seed"] == route["seed"] == body["seed"]
                or not score["ticksPerBeat"] == native["clock"]["ticksPerBeat"] == ticks
                or native["clock"]["tempoBeatsPerMinute"] != 96 or native["pitch"] != era["pitch"]["tuning"]
                or score["arrangement"]["source"] != era["arrangement"] or score["metre"] != era["metre"]
                or score["signalChains"] != era["signalChains"] or not score["arrangement"]["wholeFormRepair"]["found"]
                or sum(s["bars"] for s in score["sections"]) != route["bars"]
                or not 9 <= len(score["events"]) == len(realized["events"]) <= route["maximumEvents"]):
            fail("D11 missing original K05 composition or E05 realization authority")
        budget.charge(work=64*len(score["events"]))
        with reserved(budget, 65536 + 4096 * len(score["events"])):
            bank = _records(score["arrangement"]["motifs"],"identity")
            sections = score["sections"]
            first, last = sections[0]["phrases"][0], sections[-1]["phrases"][-1]
            head, back = bank[first["motif"]], bank[last["motif"]]
            relation = back["relation"]
            steps = relation["transformation"]["steps"]
            if (head["relation"] is not None or first["startTick"] != 0 or last["startTick"] <= 0
                    or relation["sourceKind"] != "constructed-motif" or relation["source"] != head["identity"]
                    or relation["sourceEvents"] != head["events"] or not len(head["events"]) == len(back["events"]) == 3
                    or relation["transformation"] not in last["native"]["material"]["transformations"]
                    or not any(s["kind"] == "invert" for s in steps)
                    or not any(s["kind"] == "augment" and s["numerator"] == 2*s["denominator"] > 0 for s in steps)
                    or back["eventCorrespondence"] != [{"source":a["identity"],"target":b["identity"]}
                        for a,b in zip(head["events"],back["events"],strict=True)]):
                fail("D11 requires actual original introduction and native inversion/augmentation lineage")
            events = {}
            for original, played in zip(score["events"], realized["events"], strict=True):
                if (original["identity"] in events or played["nativeArtistEvent"] != original or played["kind"] != "note"
                        or original["role"] != played["source"] or original["articulation"] != played["articulation"]
                        or _time(played["start"]) != Fraction(original["startTick"]*60,ticks*96)
                        or _time(played["duration"]) != Fraction(original["durationTicks"]*60,ticks*96)
                        or not math.isclose(played["frequency_hz"],440 * 2**((original["pitch"]-69)/12), rel_tol=1e-12)):
                    fail("D11 source-to-performance note, articulation, clock or pitch changed")
                events[original["identity"]] = played
            def played_ids(phrase, motif):
                answer = []
                for note in motif["events"]:
                    played = events[note["identity"]]
                    actual = played["nativeArtistEvent"]
                    if (actual["phrase"] != phrase["identity"] or actual["startTick"] != note["startTick"] + phrase["startTick"]
                            or any(actual[k] != note[k] for k in ("pitch","degree","durationTicks","derivedFrom"))):
                        fail("D11 score motif does not identify the performed event")
                    answer.append(played["id"])
                return answer
            if any(a["derivedFrom"] is not None or b["derivedFrom"] != a["identity"]
                   for a,b in zip(head["events"],back["events"],strict=True)):
                fail("D11 severed the actual introduction-to-return note lineage")
            if not body.get("scoreTokens"):
                fail("D11 E05 support must come from the real decoded Sound proposal")
            closing = played_ids(last,back)
            onsets, notes = _measure_return(realized, played_ids(first,head), closing, held["parts"], budget)
            _verify_voice_solution(realized,closing[0],held["parts"],budget)
            frames, _ = _decode(outcome, records, result, body, shown, profile, binding, budget)
            # _decode has already checked each callback against its signed
            # original, active instrument model and the reopened PCM24.
            for stem in body["stems"]:
                if stem["id"] not in (held["parts"]["low"],held["parts"]["suspension"]):
                    continue
                issued = _records(stem["nativeSource"]["ownedWaveform"]["construction"],"event")
                for played in realized["events"]:
                    if played["source"] == stem["id"] and "voicedPitch" in played:
                        note = issued[played["id"]]
                        if (note["voicedPitch"] != played["voicedPitch"]
                                or note["performedFrequencyHz"] != played["frequency_hz"]
                                or note["sourceModel"]["frequencyPolicy"] != "note-ratio"):
                            fail("D11 original articulation bypassed the actual E05 support frequency")
            clock = score_clock(realized, RATE, frames, "music", budget)
        return {"motif_onsets_seconds":onsets, "inverted_midi_notes":notes, "observedClock":clock,
                "originalDevelopment":True, "invertedIntervals":True, "doubledReturn":True,
                "performedSupport":True, "independentHarmony":True, "reopenedAudio":True, "perceptualNoveltyOrQualityEstablished":False}
    except (LookupError, ValueError, ArithmeticError, AttributeError, TypeError) as error:
        fail("Incomplete D11 actual K05/E05 development: " + type(error).__name__)
