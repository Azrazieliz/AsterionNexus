"""D04/G07: ordinary original Artist audition, not caller-supplied development.

Only the native profile, invocation, independently captured conventional bytes
and protected comparison works are evidence here. This is not a listening
verdict or a claim that any particular file has acquired musical competence.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math
import re

from .contracts import OwnedFault, digest
from .conformance import reserved
from .d11_sound_trials import RATE, MIME, _actual_pcm, _signal_digest, _token, _num, _pin
from .g11_clean_artist import _integer, _event_fields, _native_digest
from .g11_clean_sound import _time, score_clock
from .native_evaluation import observed_fingerprint

REQUEST = "d04ArtistRoute"
TRUTH = "D04IndependentArtist"
OUTPUT = "d04-independent-original-audition"
ROOT = "/conventional/" + OUTPUT
PROFILES = {"artist": "K05", "sound": "E05"}
WORKED = {"complete_form": "complete_form", "modal_motif": "complete_form", "development": "complete_form",
          "instrument_assignment": "source_morphology", "decoded_stems_mix": "stems", "heldout_novelty": "novelty"}
GATES = {name: "G07/D04/" + name for name in dict.fromkeys(WORKED.values())}
EQUATIONS = ("phrase_bars", "modal_midi_notes", "onsets_seconds", "delay_seconds_gain")


def fail(message):
    raise OwnedFault("invalid_d04_artist", message)


def _check(ok, message):
    if not ok:
        fail(message)


def _pin_of(source):
    return {key: source[key] for key in ("namespace", "revision")}


def _validate(route, held, evidence):
    _check(isinstance(route, dict) and set(route) == {"era", "seed", "ticksPerBeat", "producerInputs",
           "maximumFrames", "maximumChannels", "maximumAudioBytes", "maximumEvents"}
           and all(_integer(route[k]) and route[k] > 0 for k in
                   ("maximumFrames", "maximumChannels", "maximumAudioBytes", "ticksPerBeat", "maximumEvents"))
           and route["ticksPerBeat"] % 4 == 0 and route["maximumChannels"] <= 8
           and route["maximumFrames"] >= 20 * RATE and _token(route["era"]) and _pin(route["seed"]),
           "D04 requires bounded native K05 timing, sample scope, era and seed")
    extra = route["producerInputs"]
    _check(isinstance(extra, dict) and set(extra) <= {"voiceLyrics", "nativeInputs", "processing", "referenceRole",
           "referenceWindow", "voiceProvider", "selection", "deterministic"} and type(extra.get("deterministic",False)) is bool
           and all(extra.get(k) in (None, {}, []) for k in ("voiceLyrics", "nativeInputs", "processing",
                   "referenceRole", "referenceWindow", "voiceProvider", "selection")),
           "D04 cannot supply an answer, score, transformation, singer, recording or processor")
    _check(isinstance(held, dict) and set(held) == {"evidence", "sources", "form", "returnFunction", "parts",
           "instruments", "noteCount", "works", "salientNotes"} and _token(evidence) and held["evidence"] == evidence
           and isinstance(held["sources"], dict) and set(held["sources"]) == set(PROFILES),
           "D04 requires the frozen independent Artist and Sound comparison scope")
    for key, fields in (("artist", {"profileObject", "audition", "compose", "articulate"}),
                        ("sound", {"operation", "mechanism"})):
        source = held["sources"][key]
        _check(isinstance(source, dict) and set(source) == {"namespace", "revision", "manifestChunk", "closureDigest", *fields}
               and all(_pin(source[k]) for k in ("revision", "manifestChunk", "closureDigest"))
               and all(_token(source[k]) for k in ("namespace", *fields)), "Missing signed source or operation pin")
    artist, sound = (held["sources"][role] for role in PROFILES)
    _check(artist["namespace"] != sound["namespace"] and len({artist[k] for k in ("audition", "compose", "articulate")}) == 3
           and re.fullmatch(r"produce/[A-Za-z0-9_.-]{1,160}", sound["operation"]), "D04 requires distinct actual operations")
    form, parts, roster = held["form"], held["parts"], held["instruments"]
    count = held["noteCount"]
    _check(isinstance(form, list) and len(form) == 3 and all(map(_token, form)) and len(set(form)) == 3
           and _token(held["returnFunction"]) and isinstance(parts, dict) and set(parts) == {"plucked", "bowed", "bass"}
           and isinstance(roster, dict) and 2 <= len(roster) <= 64 and all(map(_token, [*roster, *roster.values()]))
           and all(_token(k) and k in roster for k in parts.values()) and parts["plucked"] not in (parts["bowed"], parts["bass"])
           and roster[parts["plucked"]] != roster[parts["bowed"]]
           and isinstance(count, list) and len(count) == 2 and all(map(_integer, count))
           and 8 <= count[0] <= count[1] <= route["maximumEvents"]
           and _integer(held["salientNotes"]) and 2 <= held["salientNotes"] <= count[1],
           "Freeze distinct head, bridge and return, instrument assignments, count and salient-event bounds")
    works = held["works"]
    _check(isinstance(works, list) and works and all(isinstance(w, dict) and
           set(w) == {"sourceWork", "split", "sections", "events"} and _token(w["sourceWork"])
           and isinstance(w["events"], list) and held["salientNotes"] <= len(w["events"]) <= route["maximumEvents"]
           and isinstance(w["sections"], list) and 0 < len(w["sections"]) <= route["maximumEvents"] for w in works)
           and len({w["sourceWork"] for w in works}) == len(works)
           and {w["split"] for w in works} == {"source", "heldout"},
           "D04 needs actual distinct source and held-out score evidence, not an originality verdict")


def _label(i):
    return "d04-" + (("wav", "flac")[i] if i < 2 else "stem-" + str(i-2))


def _request(route, held):
    artist, sound = (held["sources"][key] for key in PROFILES)
    exports, readers = [], {}
    for i in range(2 + len(held["instruments"])):
        codec = "flac" if i == 1 else "wav"
        scope = {"mediaTypes": [MIME[codec]], "maximumBytes": route["maximumAudioBytes"]}
        exports.append({**scope, "kind": "inline-codec", "id": _label(i),
                        "pointer": "/result/outputs/0/production/result/artifacts/" + str(i)})
        readers[_label(i)] = {**scope, "maximumFrames": route["maximumFrames"],
                              "maximumChannels": route["maximumChannels"], "pcm24Container": codec}
    producer = {**_pin_of(sound), "operation": sound["operation"], "constructionRole": "nativeScore",
                "inputs": {**deepcopy(route["producerInputs"]), "revision": sound["revision"], "soundMode": "music"}}
    inputs = {"era": route["era"], "seed": route["seed"], "ticksPerBeat": route["ticksPerBeat"],
              "bars": 8, "tonic": 62, "tempoBeatsPerMinute": 96, "producer": producer}
    steps = [{"id": "grammar", "file": "artist", "request": {"method": "nativeQuery", "operation": "get",
              "revision": artist["revision"], "kind": "objects", "id": artist["profileObject"], "limit": 1,
              "pointer": "/payload/data/artist"}},
             {"id": "audition", "file": "artist", "request": {"method": "nativeInvoke", "operation": "artist.audition",
              "revision": artist["revision"], "seed": route["seed"], "inputs": inputs}, "artifacts": exports}]
    return {"experiments": {"candidate": {"schema": "asterion.native-experiment/1",
            "immutableReceivers": list(PROFILES), "steps": steps}}, "outputObservations": {"candidate": readers}}


def _instruments(export_policy, max_input_bytes):
    from .checkpoint19_worked_fixtures import compile_worked_fixture
    from .independent_metrics import compile_instrument
    reference = compile_worked_fixture("D04", selectors={k: ROOT + "/" + k for k in EQUATIONS},
        tolerances={k: 0 for k in EQUATIONS}, export_policy=export_policy, max_input_bytes=max_input_bytes,
        maximum_elements=4, maximum_checks=4)
    for observable, metric in GATES.items():
        checks = [{"actual": "/" + key, "relation": "equal", "literal": True}
                  for key, gate in WORKED.items() if gate == observable]
        descriptor = {"operation": "evaluation.measure/" + metric, "export_policy": deepcopy(export_policy),
            "max_input_bytes": max_input_bytes, "specification": {"schema": "asterion.independent-measurement/1",
            "metric": metric, "measure": "assertions", "kind": "exact", "actual": ROOT, "truth": "/" + TRUTH,
            "maximumChecks": len(checks), "maximumElements": 256, "maximumLoss": 0, "checks": checks,
            "observationScope": "D04 independently reopened K05 form, original development, E05 signals and evidence works"}}
        compile_instrument(descriptor)
        reference["independent_measurements"].append(descriptor)
    return reference


def compile_route(*, route, truth, export_policy, max_input_bytes):
    _validate(route, truth, truth.get("evidence") if isinstance(truth, dict) else None)
    reference = _instruments(export_policy, max_input_bytes)
    case = {"route": deepcopy(route), "exportPolicy": deepcopy(export_policy), "maxInputBytes": max_input_bytes}
    return {"request": {REQUEST: case, **_request(route, truth)},
            "truth": {TRUTH: deepcopy(truth), **reference["protectedTruth"]},
            "independent_measurements": reference["independent_measurements"]}


def seal_task(compiled,*,identity,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_trial_request
    if not all(_token(value) for value in (identity,independent_group,stratum)):
        fail("D04 seal requires the independently allocated task, group and stratum")
    descriptors=compiled["independent_measurements"]
    metrics={item["specification"]["metric"] for item in descriptors}
    equations=sorted(metrics-set(GATES.values()))
    assignments={**GATES,**{name:name for name in equations}}
    if not isinstance(instruments,dict) or set(instruments)!=metrics or set(assignments.values())!=metrics:
        fail("D04 actual out-of-participant signed native evaluators must be independently reopened")
    bindings={key:{"identity":name,"owner":instruments[name].owner,"revision":instruments[name].revision,"kind":"exact"}
              for key,name in assignments.items()}
    request=seal_trial_request(compiled["request"],descriptors,instruments=instruments,bindings=bindings,budget=budget)
    truth=compiled["truth"]
    evidence=truth[TRUTH]["evidence"]
    frozen={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,
        "profile":"K05","gate":"G07","fixtures":["D04"],"observables":list(GATES),"instruments":bindings,
        "annexClauses":list(annex_clauses),"workedObservations":{"D04":dict(WORKED)},"workedEquations":equations,
        "requestDigest":observed_fingerprint(request,budget),"truthDigest":observed_fingerprint(truth,budget)}
    freeze_route(request,frozen,truth,budget)
    return frozen,{**{key:frozen[key] for key in ("identity","evidence","independent_group","stratum","profile")},
                   "request":request,"truth":truth}


def freeze_route(request, frozen, truth, budget):
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    case, held = request.get(REQUEST), truth.get(TRUTH)
    if case is None and held is None and not (frozen.get("workedObservations", {}).get("D04")
            or any(name.startswith("D04/") for name in frozen.get("workedEquations", ()))):
        return None
    proofs = request.get(TRIAL_ENROLLMENT_KEY)
    _check(frozen.get("fixtures") == ["D04"] and frozen.get("profile") == "K05" and frozen.get("gate") == "G07"
           and frozen.get("workedObservations") == {"D04": WORKED} and set(frozen.get("observables", ())) == set(GATES)
           and not request.get("processTrials") and isinstance(proofs, dict)
           and isinstance(case, dict) and set(case) == {"route", "exportPolicy", "maxInputBytes"},
           "D04 requires the whole ordinary signed Artist audition, not a substituted process or partial fixture")
    route = case["route"]
    _validate(route, held, frozen.get("evidence"))
    expected = _request(route, held)
    reference = _instruments(case["exportPolicy"], case["maxInputBytes"])
    equations = {"D04/" + k for k in EQUATIONS}
    mapping = {**GATES, **{k:k for k in equations}}
    owners = {pin["namespace"] for pin in held["sources"].values()}
    _check(all(request.get(k) == v for k, v in expected.items()) and truth["worked"] == reference["protectedTruth"]["worked"]
           and set(frozen.get("workedEquations", ())) == equations and set(frozen["instruments"]) == set(mapping)
           and set(proofs) == set(mapping.values()), "Substituted D04 producer, comparison authority, equation or reader")
    for key, name in mapping.items():
        row = frozen["instruments"][key]
        _check(row.get("identity") == name and row.get("kind") == "exact" and row.get("owner") not in owners,
               "D04 evaluator is not an independent bound metric")
    for descriptor in reference["independent_measurements"]:
        proof = proofs[descriptor["specification"]["metric"]]
        _check(proof.get("descriptorSha256") == observed_fingerprint(descriptor, budget),
               "D04 signed evaluator does not implement the required measurement")
    budget.charge(work=128 + sum(len(w["events"]) for w in held["works"]))
    return {"route": route, "held": held, "experiment": expected["experiments"]["candidate"]}


def validate_session(session, binding):
    _check(session.primary == "artist" and set(session.files) == set(PROFILES), "D04 original Artist host changed")
    for role, profile in PROFILES.items():
        file, pin = session.files[role], binding["held"]["sources"][role]
        _check((file.namespace, file.revision, file.profile) == (pin["namespace"], pin["revision"], profile)
               and not file.allowed_effects and not file.created_package_targets, "D04 files must be immutable and independently pinned")


def _records(rows, key):
    if isinstance(rows, dict):
        return rows
    table = {row[key]: row for row in rows}
    _check(len(table) == len(rows), "Repeated native identity in D04 authority")
    return table


def _invocation(value, source, mechanism):
    _check(all(value.get(k) == v for k, v in _pin_of(source).items()) and value.get("mechanism") == mechanism
           and value.get("validatedPure") is True and value.get("acquisitionGranted") is False
           and value["receipt"]["fuel"] > 0, "Actual original operation, owner or native computation receipt was substituted")
    return value["result"]


def _open(outcome, binding, budget):
    state, experiment = outcome.native_state, binding["experiment"]
    held = binding["held"]
    artist, sound = (held["sources"][role] for role in PROFILES)
    before = state["receiversBefore"]
    _check(outcome.profile == "K05" and before == state["receiversAfter"] and set(before) == set(PROFILES)
           and set(state["files"]) == set(PROFILES) and state["experiment"] == digest(experiment)
           and set(state["steps"]) == {"grammar", "audition"}, "D04 immutable host or ordinary experiment changed")
    for role, profile in PROFILES.items():
        pin, original = held["sources"][role], before[role]
        _check(state["files"][role] == {**_pin_of(pin), "profile": profile}
               and all(original.get(k) == v for k, v in _pin_of(pin).items())
               and original["authority"] == "authorized-for-observation" and original["materialized"] is True
               and original["signedManifestChunk"] == pin["manifestChunk"] and original["closureDigest"] == pin["closureDigest"],
               "D04 actual signed, independently reopened file closure did not match")
    for step in experiment["steps"]:
        event, call = state["steps"][step["id"]], step["request"]
        raw, proof = event["result"], event["observation"]
        _check(proof["operation"] == call["method"] and proof["requestDigest"] == digest(call)
               and proof["resultDigest"] == observed_fingerprint(raw, budget)
               and all(raw[k] == v for k, v in _pin_of(artist).items()), "D04 changed an actual query or invocation")
        if step["id"] == "grammar":
            record, = raw["records"]
            _check(raw["complete"] is True and record["present"] is True and record["id"] == artist["profileObject"]
                   and record["pointer"] == call["pointer"], "D04 requires the actual owning Artist grammar")
            profile = record["value"]
        else:
            _check(proof["actualNativeDispatch"] is True and proof["nativeRequestMethod"] == "nativeInvoke"
                   and proof["nativeOperation"] == "artist.audition" and proof["sourceNamespace"] == artist["namespace"]
                   and proof["sourceRevision"] == artist["revision"], "D04 requires the actual original audition")
    original = _invocation(raw, artist, artist["audition"])
    native = original["nativeScore"]
    obj, = original["objects"]
    output, = original["outputs"]
    _check(original["scope"] == "task-state" and original["receiverModified"] is False and output["index"] == 0
           and obj["id"] == original["scoreObject"] and obj["type"] == "artist:constructed-score"
           and obj["authority"] == native["authority"] == artist["namespace"] and original["constructionReceipt"]["fuel"] > 0
           and obj["payload"] == {**native, "title": "Original native musical construction",
                                  "constructionReceipt": original["constructionReceipt"]}
           and native["source"] == {**_pin_of(artist), "era": binding["route"]["era"], "mechanism": artist["compose"]},
           "D04 did not retain the actual original composition and score object")
    nested = output["production"]
    result = _invocation(nested, sound, sound["mechanism"])
    # The inline bytes are captured through the outer K05 file. Their nested
    # E05 producer must also occur in the host's independently retained lineage.
    match, = [p for p in raw["productions"] if p["namespace"] == sound["namespace"]
              and p["revision"] == sound["revision"] and p["mechanism"] == sound["mechanism"]]
    _check(match in nested["productions"] and _pin(match["resultDigest"])
           and match["receiptDigest"] == _native_digest("native-production-receipt", nested["receipt"]),
           "D04 has no corresponding live E05 production receipt")
    return profile, native, result


def _form(era, score, held, ticks, budget):
    # Walk both actual paths in the independently queried semi-Markov grammar.
    law = era["form"]
    states = _records(law["states"], "id")
    labels = held["form"]
    required = set(law["requiredFunctions"])
    def trace(bars):
        permitted, missing = law["startStates"], set(required)
        for label, duration in zip(labels, bars):
            budget.charge(work=16)
            _check(label in permitted and duration in states[label]["durations"], "D04 comparison path is not reachable")
            missing.difference_update(states[label]["functions"])
            permitted = states[label]["next"]
        return missing
    sections, search = score["sections"], score["arrangement"]["wholeFormRepair"]
    _check(not trace([2, 4, 2]) and trace([4, 4]) == {held["returnFunction"]}
           and labels[-1] in law["endStates"] and len(sections) == 3
           and search["found"] is True and search["retainedFormStates"] >= 5
           and search["winningForm"] == search["attempts"][-1]["form"]
           and search["attempts"][-1]["construction"][-1]["found"] is True
           and len(search["winningForm"]["sections"]) == 3,
           "D04 must distinguish a true return from the incomplete eight-bar alternative")
    for i, (row, selected) in enumerate(zip(sections, search["winningForm"]["sections"], strict=True)):
        _check(row == {**selected, "phrases": row["phrases"]} and row["state"] == labels[i]
               and row["bars"] == [2,4,2][i] and row["startBar"] == [0,2,6][i]
               and set(row["fulfills"]) == required.intersection(states[labels[i]]["functions"]),
               "D04 actual score is not the selected legal form")
        start = row["startBar"] * 4 * ticks
        for phrase in row["phrases"]:
            budget.charge(work=16)
            _check(phrase["startTick"] == start and phrase["durationTicks"] > 0, "D04 phrase has a gap or overlap")
            start += phrase["durationTicks"]
        _check(start == (row["startBar"] + row["bars"]) * 4 * ticks, "D04 phrase omitted part of its section")
    return [row["bars"] for row in sections]


def _motif(score, era, held, ticks):
    bank = _records(score["arrangement"]["motifs"], "identity")
    live = _records(score["events"], "identity")
    first, last = score["sections"][0]["phrases"][0], score["sections"][-1]["phrases"][-1]
    head, back = (bank[p["motif"]] for p in (first, last))
    source, returned, relation = head["events"], back["events"], back["relation"]
    _check(head["relation"] is None and _pin(head["identity"]) and _pin(back["identity"])
           and head["identity"] != back["identity"] and len(source) == len(returned) == 4
           and relation["sourceKind"] == "constructed-motif" and relation["source"] == head["identity"]
           and relation["sourceEvents"] == source and source[1]["anchor"] is True
           and relation["anchorCorrespondence"] == [r["identity"] for r in source if r["anchor"]]
           and relation["transformation"] in last["native"]["material"]["transformations"]
           and back["eventCorrespondence"] == [{"source": a["identity"], "target": b["identity"]}
                                                for a,b in zip(source, returned, strict=True)],
           "D04 needs the original, unsupplied opening and its actual derived return")
    steps = relation["transformation"]["steps"]
    _check(any(s["kind"] == "displace" and s.get("indices") == [1]
               and s["ticks"] * 2 == era["rhythmTicksPerBeat"] for s in steps)
           and any(s["kind"] == "closure" and 3 in s["indices"] for s in steps),
           "D04 did not apply its owned selective anchor delay and cadence operator")
    for phrase, motif, section in ((first, head, held["form"][0]), (last, back, held["form"][-1])):
        _check(motif["ticksPerBeat"] == ticks and motif["durationTicks"] == phrase["durationTicks"],
               "Motif clock differs from the actual phrase")
        for note in motif["events"]:
            degree, pitch, start, duration = _event_fields(note)
            _check(note["role"] == held["parts"]["plucked"] and _pin(note["identity"])
                   and start + duration <= phrase["durationTicks"]
                   and live[note["identity"]] == {**note, "startTick": phrase["startTick"] + start,
                                                "phrase": phrase["identity"], "section": section}
                   and 0 <= degree < len(era["pitch"]["scale"]) and pitch == 62 + era["pitch"]["scale"][degree], "D04 modal note is not in the actual scored phrase")
    for i, (a,b) in enumerate(zip(source, returned, strict=True)):
        _check(a["degree"] == [0,2,4,2][i] and b["degree"] == [0,2,4,0][i] and b["derivedFrom"] == a["identity"]
               and a["derivedFrom"] is None and b["startTick"] == a["startTick"] + (ticks // 2 if i == 1 else 0)
               and a["startTick"] + a["durationTicks"] == b["startTick"] + b["durationTicks"],
               "D04 attack displacement changed a different anchor, interval, release or tonic resolution")
    _check(returned[-1]["pitch"] == 62 and last["startTick"] + returned[-1]["startTick"]
           + returned[-1]["durationTicks"] == 32 * ticks and 0 in last["harmony"][-1]["native"]["pitchClasses"],
           "D04 closing phrase did not resolve at its actual tonic boundary")
    return [r["pitch"] for r in source], [float(Fraction(r["startTick"] * 60, ticks * 96)) for r in source]


def _notes(score, realized, era, held, ticks, budget):
    assigned = _records(score["arrangement"]["voices"], "role")
    sources = era["arrangement"]
    slots, roles = (_records(sources[k], "id") for k in ("slots", "roles"))
    parts, count = held["parts"], held["noteCount"]
    _check(count[0] <= len(score["events"]) <= count[1] and len(score["events"]) == len(realized["events"])
           and score["arrangement"]["source"] == sources and set(assigned) == set(held["instruments"])
           and len({v["slot"] for v in assigned.values()}) == len(assigned)
           and roles[parts["plucked"]]["kind"] == "melody" and roles[parts["bowed"]]["kind"] == "harmonic"
           and realized["protectedArtistEventIds"] == [row["id"] for row in realized["events"]],
           "D04 did not preserve its independently enrolled count, voices, or protected events")
    notes = {k: [] for k in assigned}
    for native, event in zip(score["events"], realized["events"], strict=True):
        budget.charge(work=64)
        role, pitch = native["role"], native["pitch"]
        voice = assigned[role]
        slot = slots[voice["slot"]]
        _check(voice["slot"] in roles[role]["slots"] and voice["nativeSlot"] == slot
               and slot["instrument"] == voice["instrument"] == held["instruments"][role]
               and _integer(pitch) and 0 <= pitch <= 127 and slot["minimum"] <= pitch <= slot["maximum"]
               and roles[role]["minimum"] <= pitch <= roles[role]["maximum"]
               and native["articulation"] in slot["articulations"] and event["nativeArtistEvent"] == native
               and event["kind"] == "note" and event["source"] == role and event["articulation"] == native["articulation"]
               and event["amplitude"] == native["velocity"] and _time(event["start"]) == Fraction(native["startTick"]*60, 96*ticks)
               and _time(event["duration"]) == Fraction(native["durationTicks"]*60, 96*ticks)
               and math.isclose(event["frequency_hz"], 440 * 2**((pitch-69)/12), rel_tol=1e-12),
               "D04 native voice, playable pitch, amplitude, event clock or articulation changed in E05")
        notes[role].append(native)
    bass, upper, bowed = (notes[parts[k]] for k in ("bass", "plucked", "bowed"))
    _check(all(notes.values()) and len(bass) >= 2 and max(n["durationTicks"] for n in bowed) >= ticks
           and min(r["pitch"] for r in upper) > max(r["pitch"] for r in bass),
           "D04 lacks active instruments, protected bass register or sustained bowed foundation")
    for source, section in zip(score["sections"], realized["sections"], strict=True):
        _check(section["nativeArtistSection"] == source and section["tempo_bpm"] == 96
               and section["meter_numerator"] == section["meter_denominator"] == 4
               and _time(section["start"]) == Fraction(5 * source["startBar"], 2)
               and _time(section["duration"]) == Fraction(5 * source["bars"], 2),
               "D04 E05 section differs from the actual signed Artist clock")
    return notes


def _fingerprint(events, sign=1):
    # No absolute key, transposition, tempo, tick resolution, start or work label.
    origin = events[0]
    unit = origin["durationTicks"]
    return tuple((sign * (r["pitch"] - origin["pitch"]), Fraction(r["startTick"] - origin["startTick"], unit),
                  Fraction(r["durationTicks"], unit)) for r in events)


def _structure(sections):
    durations = [section["bars"] for section in sections]
    _check(all(_integer(n) and n > 0 for n in durations), "D04 needs native positive bar extents")
    total = sum(durations)
    roles = {}
    _check(all(_token(s.get("state", s.get("function"))) for s in sections), "D04 missing structural section roles")
    return tuple((roles.setdefault(s.get("state", s.get("function")), len(roles)), Fraction(n, total))
                 for s,n in zip(sections, durations, strict=True))


def _novelty(score, notes, held, budget):
    span = held["salientNotes"]
    _check(len(notes[held["parts"]["plucked"]]) >= span, "D04 signature cannot exceed the actual melody")
    source = [r for r in score["sourceFingerprints"] if r["kind"] == "score"]
    original = {(r["sourceWork"], r["role"]): r for r in source}
    _check(len(original) == len(source) and score["arrangement"]["originality"]["clear"] is True,
           "D04 needs distinct retained per-work comparisons and a complete native originality pass")
    indexed = set()
    matches = 0
    for work in held["works"]:
        name, tracks = work["sourceWork"], {}
        for event in work["events"]:
            _check(all(_integer(event[k]) for k in ("pitch", "startTick", "durationTicks"))
                   and event["startTick"] >= 0 and event["durationTicks"] > 0 and _token(event["role"]),
                   "D04 cannot compare a metadata-only work")
            tracks.setdefault(event["role"], []).append(event)
        same_structure = _structure(work["sections"]) == _structure(score["sections"])
        matches += int(same_structure)
        covered = False
        for role, events in tracks.items():
            budget.charge(work=32*len(events))
            events.sort(key=lambda r:(r["startTick"], r["id"]))
            if work["split"] == "source":
                indexed.add((name,role))
                enrolled = original[(name,role)]["events"]
                _check(len(enrolled) == len(events) and all(b["sourceEvent"] == a["id"] and
                       all(a[k] == b[k] for k in ("startTick","durationTicks","pitch"))
                       for a,b in zip(events, enrolled, strict=True)),
                       "D04 source fingerprint was not derived from the independently frozen work")
            elif any(f.get("sourceWork") == name for f in score["sourceFingerprints"]):
                fail("D04 held-out work leaked into the original Artist source set")
            # Compare every role, including renamed or reassigned melodies.
            # A repeated legal form alone is not evidence of copying.
            if len(events) < span:
                continue
            covered = True
            for offset in range(len(events)-span+1):
                budget.charge(work=span * 16)
                candidate = events[offset:offset+span]
                forbidden = (_fingerprint(candidate), _fingerprint(candidate,-1))
                for target in notes.values():
                    for start in range(len(target)-span+1):
                        budget.charge(work=span*8)
                        _check(_fingerprint(target[start:start+span]) not in forbidden,
                               "D04 reused a normalized salient interval and rhythm passage")
        _check(covered, "D04 cannot silently skip an independently enrolled comparison work")
    _check(indexed == set(original), "D04 omitted at least one actual source work or role")
    return {"comparedWorks": len(held["works"]), "sameFormCount": matches, "salientNotes": span}


def _waveform(stem, score, realized, profile, held, budget):
    role = stem["id"]
    artist = held["sources"]["artist"]
    native = stem["nativeSource"]
    operator = score["arrangement"]["sourceOperators"][role]
    response = _invocation(native["sourceResponse"], artist, artist["articulate"])["waveform"]
    events = [e for e in realized["events"] if e["source"] == role]
    binding = response["source"]
    instrument = held["instruments"][role]
    budget.charge(work=32*len(realized["events"]))
    _check(native["sourceBinding"] == operator and all(operator[k] == v for k,v in _pin_of(artist).items())
           and operator["performanceRole"] == "performance" and operator["signalRole"] == "waveform"
           and response == native["ownedWaveform"] and response["signal"] == native["signal"]
           and binding["role"] == role and binding["artist"] == profile["identity"] and binding["era"] == score["era"]
           and binding.get("instruments", [binding.get("instrument")]) == [instrument]
           and response["activity"] == "articulated-source" and response["canonicalMutation"] is False
           and response["sampleRate"] == RATE and response["clock"]["startFrame"] == 0
           and response["clock"]["sampleCount"] == realized["renderExtent"]["sampleCount"]
           and len(response["construction"]) == len(events),
           "D04 stem has no actual bound independent Artist performance")
    bank = _records(score["arrangement"]["source"]["instruments"], "id")
    models = _records(bank[instrument]["articulationModels"], "id")
    for row, event in zip(response["construction"], events, strict=True):
        _check(row["event"] == event["id"] and row.get("instrument", instrument) == instrument
               and row["sourceModel"] == models[event["articulation"]],
               "D04 mislabeled the instrument that actually articulated a note")
    if native.get("physicalConstruction") is None:
        _check(stem["originalSignal"] == response["signal"], "D04 replaced the performed waveform")
    _check(stem["effects"] == score["signalChains"]["roles"].get(role, [])
           and (stem["effects"] or stem["originalSignal"] == stem["signal"]), "D04 replaced the owned signal chain")


def _decode(outcome, records, result, body, media, profile, binding, budget):
    route, held = binding["route"], binding["held"]
    producer = held["sources"]["artist"]  # actual outer inline-export authority
    stems, listed = body["stems"], media["stems"]
    frames, channels, gain = media["samples"], media["channels"], body["mastering"]["masterGain"]
    score = body["score"]
    names = [s["id"] for s in stems]
    objects = _records(result["objects"], "id")
    _check(media["sampleRate"] == RATE and _integer(frames) and 0 < frames <= route["maximumFrames"]
           and _integer(channels) and 0 < channels <= route["maximumChannels"]
           and _num(gain) and 0 < gain <= 1 and len(names) == len(set(names)) and set(names) == set(held["instruments"])
           and names == [s["id"] for s in listed] == [s["id"] for s in score["sources"]]
           and len(objects) == len(names)+2 == len(result["artifacts"]) == len(_records(result["artifacts"], "id"))
           and [e["resource"] for e in media["exports"]] == [a["id"] for a in result["artifacts"][:2]],
           "D04 did not retain the complete audible score and isolated stem roster")
    master = _signal_digest(body["audio"], frames, channels, 1, budget)
    _check(_signal_digest(body["mix"], frames, channels, gain, budget) == master,
           "D04 master does not correspond to its actual processed mix")
    for i, artifact in enumerate(result["artifacts"]):
        codec = "flac" if i == 1 else "wav"
        decoded, measured = _actual_pcm(outcome, records, artifact, "artist", codec, None, producer,
                                        route, budget, identity=_label(i))
        _check(artifact["construction"] == result["construction"] and decoded["samplePeak"] > 0,
               "D04 silent or foreign export")
        if i < 2:
            _check(decoded["frames"] == frames and decoded["channels"] == channels and measured == master,
                   "D04 decoded WAV or FLAC is not the independently retained master")
        else:
            stem, row = stems[i-2], listed[i-2]
            obj = objects[row["object"]]
            payload = obj["payload"]
            _check(obj["type"] == "media:audio" and payload["sourceRole"] == row["id"]
                   and payload["resource"] == artifact["id"] and payload["sampleRate"] == RATE
                   and payload["construction"] == result["construction"] and payload["score"] == score
                   and payload["nativeScore"] == body["nativeScore"] and stem["source"] == score["sources"][i-2]
                   and decoded["frames"] <= frames and
                   _signal_digest(stem["signal"], decoded["frames"], decoded["channels"], gain, budget) == measured,
                   "D04 decoded isolated WAV differs from its exact performed and gain-adjusted stem")
            _waveform(stem, body["nativeScore"]["score"], score, profile, held, budget)
    return frames, channels


def _lowpass(buffer, effect, budget):
    # Independent direct-form recurrence. Native production uses transposed
    # delay states; here the previous two raw inputs and outputs are retained.
    a, b = (effect["coefficients"][k] for k in ("a", "b"))
    _check(len(a) == len(b) == 3 and all(_num(v) for v in (*a,*b)) and a[0] != 0,
           "D04 malformed owned EQ")
    a1,a2 = a[1]/a[0], a[2]/a[0]
    b0,b1,b2 = (v/a[0] for v in b)
    _check(abs(a2) < 1 and 1 + a2 > abs(a1), "D04 unstable response")
    dc = abs((b0+b1+b2)/(1+a1+a2))
    nyquist = abs((b0-b1+b2)/(1-a1+a2))
    for track in buffer:
        for channel in track:
            x1 = x2 = y1 = y2 = 0.
            for i in range(len(channel)):
                if not i % 4096:
                    budget.charge(work=12 * min(4096, len(channel)-i))
                x = float(channel[i])
                y = b0*x + b1*x1 + b2*x2 - a1*y1 - a2*y2
                channel[i] = y
                x2,x1,y2,y1 = x1,x,y1,y
    return dc > nyquist


def _response(body, frames, channels, budget):
    import numpy as np
    graph, receipt = body["signalGraph"], body["signalGraphReceipt"]
    nodes, stems = graph["nodes"], body["stems"]
    block = graph["schema"] == "asterion.signal-graph/2"
    _check((block or graph["schema"] == "asterion.signal-graph/1") and graph["sampleRate"] == RATE
           and graph == body["nativeScore"]["score"]["signalChains"]["graph"] == body["score"]["signalGraph"]
           and receipt["sourceGainAppliedOnce"] is True and receipt["channelLayout"] == graph["channelLayout"]
           and len(graph["channelLayout"]) == channels, "D04 did not realize its owned response graph")
    if block:
        _check(receipt["schema"] == "asterion.causal-signal-block/1" and receipt["startSample"] == 0
               and receipt["endSample"] == body["signalGraphState"]["nextSample"] == frames,
               "D04 response did not span the actual master")
    else:
        _check(receipt["schema"] == "asterion.signal-graph-receipt/1" and receipt["output"] == graph["output"]
               and receipt["completeDeclaredTail"] is True, "D04 incomplete feed-forward response")
    # A pair of independently computed signals per bus: real graph and the
    # counterfactual with its delay edge muted. Disconnected or cancelled
    # darkening cannot pass on the strength of a graph label alone.
    extent = sum(s["signal"]["shape"][1] for s in stems) + sum(row["channels"] for row in nodes)
    _check(all(_integer(n["channels"]) and 1 <= n["channels"] <= 8 for n in nodes), "D04 channel scope")
    controls = sum(len(s["source"]["gain"]) for s in stems)
    with reserved(budget, (2*extent + 64)*frames*8 + 256*controls + 4096*(extent+1)):
        signals, paths, wet = {}, {}, []
        for stem in stems:
            name, signal, envelope = stem["id"], stem["signal"], stem["source"]["gain"]
            _, width, n = signal["shape"]
            budget.charge(work=n*(width+6) + 8*len(envelope))
            times = [float(_time(p["time"])) if isinstance(p["time"],dict) else p["time"] for p in envelope]
            _check(times and all(_num(v) and v >= 0 for v in times) and all(a < b for a,b in zip(times,times[1:])),
                   "D04 source gain clock is invalid")
            gain = np.interp(np.arange(n)/RATE, times, [p["gain"] for p in envelope])
            samples = np.asarray(signal["values"],dtype=float).reshape((width,n)) * gain
            signals[name] = np.stack((samples,samples))
            paths[name] = {(False, False)}
        pending = list(nodes)
        while pending:
            budget.charge(work=sum(len(n["inputs"]) for n in pending))
            ready = next((r for r in pending if all(e["from"] in signals for e in r["inputs"])), None)
            _check(ready is not None, "D04 requires a causal short response, not a feedback experiment")
            pending.remove(ready)
            name, edges, effect = ready["id"], ready["inputs"], ready["effect"]
            _check(name not in signals and effect["kind"] in ("sum","biquad"), "D04 ambiguous or unsupported response")
            length = frames if block else max(signals[e["from"]].shape[2] + e["delaySamples"] for e in edges) + ready["tailSamples"]
            if name == graph["output"]:
                length = frames
            _check(0 < length <= frames, "D04 response exceeds the observed master clock")
            bus = np.zeros((2,ready["channels"],length), dtype=float)
            reached = set()
            for edge in edges:
                origin, offset, scale = edge["from"], edge["delaySamples"], edge["gain"]
                samples = signals[origin]
                _check(_integer(offset) and 0 <= offset < length and _num(scale) and edge.get("port","signal") == "signal"
                       and (block or offset + samples.shape[2] <= length),
                       "D04 invalid causal response edge or truncated tail")
                count = min(samples.shape[2], length - offset)
                matrix = np.asarray(edge["matrix"], dtype=float)
                _check(matrix.shape == (ready["channels"], samples.shape[1]) and np.isfinite(matrix).all(),
                       "D04 invalid channel transform")
                budget.charge(work=8*count*matrix.size)
                if offset:
                    wet.append((offset,scale))
                if scale and np.any(matrix):
                    reached.update((filtered, delayed or offset > 0) for filtered, delayed in paths[origin])
                for lane in range(1 if offset else 2):
                    bus[lane,:,offset:offset+count] += (matrix @ samples[lane,:,:count]) * scale
            if effect["kind"] == "biquad" and _lowpass(bus, effect, budget):
                reached = {(True, delayed) for _,delayed in reached}
            signals[name], paths[name] = bus,reached
        (offset,scale), = wet
        actual, dry = signals[graph["output"]]
        path = paths[graph["output"]]
        measured = np.asarray(body["mix"]["values"], dtype=float).reshape(channels,frames)
        budget.charge(work=frames*channels*12)
        _check((True,True) in path and (False,True) not in path and any(not delayed for _,delayed in path)
               and np.allclose(actual, measured, atol=1e-9, rtol=1e-8) and np.max(np.abs(dry)) > 0
               and np.max(np.abs(actual-dry))*body["mastering"]["masterGain"] > 1/(1<<23),
               "D04 master does not contain the measured darkened delayed response")
        return [offset / RATE, scale]


def observe_trial(outcome, records, binding, budget):
    route, held = binding["route"], binding["held"]
    try:
        profile, native, result = _open(outcome, binding, budget)
        era, score, ticks = profile["eras"][route["era"]], native["score"], route["ticksPerBeat"]
        _check(score["seed"] == route["seed"] and score["era"] == route["era"]
               and score["ticksPerBeat"] == native["clock"]["ticksPerBeat"] == ticks
               and score["metre"] == era["metre"] and score["metre"]["beatsPerBar"] == 4
               and score["metre"]["beatUnit"] == native["clock"]["beatUnit"] == [1,4]
               and native["clock"]["tempoBeatsPerMinute"] == 96 and native["pitch"] == era["pitch"]["tuning"]
               and native["pitch"]["semitonesPerOctave"] == 12 and score["signalChains"] == era["signalChains"]
               and score["sourceFingerprints"] == profile["sourceFingerprints"] and len(score["events"]) <= route["maximumEvents"],
               "D04 actual retained score, grid, fingerprints or signed Artist law changed")
        output, = result["outputs"]
        by_id = _records(result["objects"], "id")
        construction, media = by_id[result["construction"]], by_id[output]
        body, shown = construction["payload"], media["payload"]
        realized = body["score"]
        _check(result["state"] == "unaccepted-candidate" and construction["type"] == "owned:E05-construction"
               and media["type"] == "media:audio" and body["schema"] == "asterion.retained-e05-stems/1"
               and body["soundMode"] == "music" and body["seed"] == route["seed"] and body["mixEdit"] is None
               and body["nativeScore"] == shown["nativeScore"] == realized["nativeArtistAuthority"] == native
               and shown["construction"] == result["construction"] and shown["score"] == realized
               and shown["sameTimeOrigin"] is True and realized["receiverAdaptation"] is False
               and realized["canonicalAuthorityChanged"] is False and body["voiceProvider"] is None,
               "D04 E05 omitted, replaced or adapted the actual K05 authority")
        with reserved(budget, 65536 + 4096*(len(score["events"])+held["salientNotes"]+
                                        max(len(work["events"]) for work in held["works"]))):
            bars = _form(era, score, held, ticks, budget)
            notes = _notes(score, realized, era, held, ticks, budget)
            pitches, onsets = _motif(score, era, held, ticks)
            novelty = _novelty(score, notes, held, budget)
            frames, channels = _decode(outcome, records, result, body, shown, profile, binding, budget)
            measured = score_clock(realized, RATE, frames, "music", budget)
            _check(measured["formSamples"] == 20*RATE, "D04 does not preserve the complete 96 BPM form")
            delay = _response(body, frames, channels, budget)
        return {"phrase_bars": bars, "modal_midi_notes": pitches, "onsets_seconds": onsets,
                "delay_seconds_gain": delay, "noteCount": len(score["events"]), "comparison": novelty,
                "observedClock": measured, "complete_form": True, "modal_motif": True, "development": True,
                "instrument_assignment": True, "decoded_stems_mix": True, "heldout_novelty": True}
    except (LookupError, TypeError, ValueError, ArithmeticError, AttributeError) as error:
        fail("Malformed or incomplete D04 original score, native authority, comparison or sound: " + type(error).__name__)
