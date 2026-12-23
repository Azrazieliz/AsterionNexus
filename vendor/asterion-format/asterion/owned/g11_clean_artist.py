"""G11 stand-alone Artist development from independently frozen musical material."""
from __future__ import annotations

from fractions import Fraction
from hashlib import sha256
import re
import unicodedata

from .contracts import OwnedFault, canonical, digest
from .conformance import reserved


KIND = "g11CleanArtist"
OUTPUT = "g11-independent-clean-artist"
OPERATION = "artist.develop"
TRUTH = "g11ArtistDevelopment"


def _fail(detail):
    raise OwnedFault("invalid_g11_clean_artist", detail)


def _tok(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _integer(value):
    return type(value) is int and value.bit_length() <= 53


def _notes(rows):
    if (not isinstance(rows, list) or not 1 <= len(rows) <= 256
            or any(not isinstance(row, dict) or set(row) != {"degree", "startTick", "durationTicks", "anchor"}
                   or any(not _integer(row[k]) for k in ("degree", "startTick", "durationTicks"))
                   or row["startTick"] < 0 or row["durationTicks"] <= 0 or type(row["anchor"]) is not bool
                   for row in rows)):
        _fail("Expected independently supplied bounded relative motif notes")
    if any(a["startTick"] + a["durationTicks"] > b["startTick"] for a, b in zip(rows, rows[1:])):
        _fail("Held-out motif notes must be nonoverlapping in source order")
    return rows


def _motif_fingerprint(motif):
    """No era/metadata, resolution, absolute onset or transposition aliases."""
    notes, clock = motif["events"], motif["ticksPerBeat"]
    zero, tonic = notes[0]["startTick"], notes[0]["degree"]

    def rational(ticks):
        value = Fraction(ticks, clock)
        return [value.numerator, value.denominator]

    return digest([[note["degree"] - tonic, rational(note["startTick"] - zero),
                    rational(note["durationTicks"])] for note in notes])


def _native_digest(domain, value):
    zone, data = domain.encode("ascii"), canonical(value)
    return sha256(b"ASTERION/request/v1\0" + len(zone).to_bytes(8, "little") + zone
                  + len(data).to_bytes(8, "little") + data).hexdigest()


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "artist"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Artist must use the exact independently captured Creator output")
    scope = step["artist"]
    if (not isinstance(scope, dict) or set(scope) != {"operation", "inputs", "maximumEvents"}
            or scope["operation"] != OPERATION or type(scope["maximumEvents"]) is not int
            or not 1 <= scope["maximumEvents"] <= 65536):
        _fail("Artist needs its ordinary development operation and explicit event grant")
    inputs = scope["inputs"]
    if (not isinstance(inputs, dict) or set(inputs) != {"era", "bars", "tonic", "ticksPerBeat", "seed", "motif"}
            or not _tok(inputs["era"]) or not _integer(inputs["tonic"])
            or any(not _integer(inputs[k]) or inputs[k] <= 0 for k in ("bars", "ticksPerBeat"))
            or not (_tok(inputs["seed"]) or _integer(inputs["seed"])
                    or isinstance(inputs["seed"], list) and len(inputs["seed"]) == 32
                    and all(type(n) is int and 0 <= n <= 255 for n in inputs["seed"]))):
        _fail("Clean Artist requires typed local inputs, not foreign authority or attached works")
    motif = inputs["motif"]
    if (not isinstance(motif, dict) or set(motif) != {"key", "family", "ticksPerBeat", "events"}
            or not _tok(motif["key"]) or not _tok(motif["family"])
            or not _integer(motif["ticksPerBeat"]) or motif["ticksPerBeat"] <= 0):
        _fail("Clean Artist requires one expressly selected independent relative motif")
    for row in _notes(motif["events"]):
        if any(row[k] * inputs["ticksPerBeat"] % motif["ticksPerBeat"] for k in ("startTick", "durationTicks")):
            _fail("Frozen Artist input cannot be losslessly represented on the actual native score clock")
    return scope


def _validate_projection(projection, scope):
    if (not isinstance(projection, dict) or set(projection) != {"beatsPerBar", "form", "developments"}
            or not _integer(projection["beatsPerBar"]) or projection["beatsPerBar"] <= 0
            or not isinstance(projection["form"], list) or not 1 <= len(projection["form"]) <= scope["maximumEvents"]
            or not isinstance(projection["developments"], list)
            or not 1 <= len(projection["developments"]) <= scope["maximumEvents"]):
        _fail("Independent Artist truth must specify exact native metre, form and developments")
    form = projection["form"]
    if (any(not isinstance(row, list) or len(row) != 2 or not _tok(row[0])
            or not _integer(row[1]) or row[1] <= 0 for row in form)
            or sum(row[1] for row in form) != scope["inputs"]["bars"]):
        _fail("Independent Artist form does not cover the frozen bar extent exactly")
    total = 0
    anchors = set()
    for row in projection["developments"]:
        if (not isinstance(row, dict) or set(row) != {"section", "phrase", "startTick", "events"}
                or any(not _integer(row[k]) or row[k] < 0 for k in ("section", "phrase", "startTick"))
                or row["section"] >= len(form) or not isinstance(row["events"], list) or not row["events"]):
            _fail("Expected exact developed phrase and relative native notes")
        key = row["section"], row["phrase"]
        if key in anchors:
            _fail("Independent Artist development repeats its phrase address")
        anchors.add(key)
        total += len(row["events"])
        if total > scope["maximumEvents"]:
            _fail("Developed note roster exceeds its event grant")
        for note in row["events"]:
            if (not isinstance(note, list) or len(note) != 5 or not all(_integer(v) for v in note)
                    or not 0 <= note[0] < len(scope["inputs"]["motif"]["events"]) or note[3] < 0 or note[4] <= 0):
                _fail("Each held-out developed note needs source index, degree, pitch, start and duration")
    return projection


def validate_truth(truth, frozen, scope):
    owned = truth.get(TRUTH) if isinstance(truth, dict) else None
    if (not isinstance(owned, dict) or set(owned) != {"evidence", "constructionMotifFingerprints", "projection"}
            or not frozen.get("evidence") or owned["evidence"] != frozen["evidence"]):
        _fail("Clean Artist requires separately frozen evidence and a musical observation")
    construction = owned["constructionMotifFingerprints"]
    fingerprint = _motif_fingerprint(scope["inputs"]["motif"])
    if (not isinstance(construction, list) or len(construction) > 65536 or not all(_pin(value) for value in construction)
            or len(set(construction)) != len(construction) or fingerprint in construction):
        _fail("Held-out Artist motif repeats, or cannot be separated from, construction material")
    _validate_projection(owned["projection"], scope)
    return owned


def request(scope, revision):
    return {"method": "nativeInvoke", "operation": OPERATION, "revision": revision, "inputs": scope["inputs"]}


def _event_fields(row):
    fields = ("degree", "pitch", "startTick", "durationTicks")
    if not isinstance(row, dict) or any(not _integer(row.get(field)) for field in fields):
        _fail("Actual K05 note lacks exact degree, pitch, start or duration")
    values = [row[field] for field in fields]
    if values[2] < 0 or values[3] <= 0:
        _fail("Actual K05 note time is outside its native domain")
    return values


def capture_artist(dispatched, scope, budget):
    value = dispatched.get("result") if isinstance(dispatched, dict) else None
    inputs, maximum = scope["inputs"], scope["maximumEvents"]
    if (not isinstance(value, dict) or value.get("era") != inputs["era"] or value.get("seed") != inputs["seed"]
            or value.get("ticksPerBeat") != inputs["ticksPerBeat"]):
        _fail("Actual K05 invocation changed the exact frozen Artist use context")
    sections, notes, arrangement, metre = (value.get(k) for k in ("sections", "events", "arrangement", "metre"))
    if (not isinstance(sections, list) or not 1 <= len(sections) <= maximum
            or not isinstance(notes, list) or not 1 <= len(notes) <= maximum
            or not isinstance(arrangement, dict) or not isinstance(arrangement.get("motifs"), list)
            or not 1 <= len(arrangement["motifs"]) <= maximum
            or not isinstance(metre, dict) or not _integer(metre.get("beatsPerBar")) or metre["beatsPerBar"] <= 0):
        _fail("K05 did not return a bounded actual native score, motif bank and form")
    with reserved(budget, (len(notes) + len(sections) + len(arrangement["motifs"]) + maximum) * 640 + 65536):
        return _observe_score(scope, budget, sections, notes, arrangement, metre)


def _observe_score(scope, budget, sections, notes, arrangement, metre):
    inputs, maximum = scope["inputs"], scope["maximumEvents"]
    budget.charge(work=64 * (len(notes) + len(sections) + len(arrangement["motifs"])))
    live, motifs, form, developments = {}, {}, [], []
    for row in notes:
        if not isinstance(row, dict) or not _pin(row.get("identity")) or row["identity"] in live:
            _fail("Actual K05 score has absent or repeated native event identities")
        if (not _integer(row.get("startTick")) or row["startTick"] < 0
                or not _integer(row.get("durationTicks")) or row["durationTicks"] <= 0
                or not _integer(row.get("pitch"))):
            _fail("Actual native score does not contain playable integer-domain events")
        live[row["identity"]] = row
    for motif in arrangement["motifs"]:
        if not isinstance(motif, dict) or not _pin(motif.get("identity")) or motif["identity"] in motifs:
            _fail("Actual K05 arrangement has absent or repeated motif identities")
        motifs[motif["identity"]] = motif
    bars, phrase_count, developed_count = 0, 0, 0
    used = set()
    source_notes = inputs["motif"]["events"]
    source_clock, output_clock = inputs["motif"]["ticksPerBeat"], inputs["ticksPerBeat"]
    supplied = {**inputs["motif"], **{key: unicodedata.normalize("NFC", inputs["motif"][key])
                                     for key in ("key", "family")}}
    original_id = _native_digest("artist-user-motif/v1", supplied)
    original_event_ids = [_native_digest("artist-user-motif-event/v1", {"motif": original_id, "index": index})
                          for index in range(len(source_notes))]
    nontrivial = False
    for si, section in enumerate(sections):
        if (not isinstance(section, dict) or not _tok(section.get("state")) or not _integer(section.get("startBar")) or section["startBar"] != bars
                or not _integer(section.get("bars")) or section["bars"] <= 0
                or not isinstance(section.get("phrases"), list) or not section["phrases"]):
            _fail("Actual K05 form lacks real ordered section and phrase membership")
        form.append([section["state"], section["bars"]])
        first_tick = bars * metre["beatsPerBar"] * output_clock
        bars += section["bars"]
        end_tick = bars * metre["beatsPerBar"] * output_clock
        phrase_count += len(section["phrases"])
        if phrase_count > maximum:
            _fail("Actual Artist form exceeds its independent phrase grant")
        for pi, phrase in enumerate(section["phrases"]):
            budget.charge(work=32)
            if (not isinstance(phrase, dict) or not _pin(phrase.get("identity")) or not _pin(phrase.get("motif"))
                    or not _integer(phrase.get("startTick")) or not first_tick <= phrase["startTick"] < end_tick
                    or phrase["motif"] not in motifs or phrase["motif"] in used):
                _fail("Actual K05 phrase does not bind a distinct native motif in its section")
            used.add(phrase["motif"])
            motif = motifs[phrase["motif"]]
            relation = motif.get("relation")
            if not isinstance(relation, dict) or relation.get("sourceKind") != "caller-supplied-motif":
                continue
            original, linked = relation.get("sourceEvents"), motif.get("events")
            if (motif.get("family") != inputs["motif"]["family"] or motif.get("ticksPerBeat") != output_clock
                    or not isinstance(original, list) or len(original) != len(source_notes)
                    or not isinstance(linked, list) or not linked or relation.get("source") != original_id):
                _fail("Actual phrase omitted the caller motif, authoritative clock or derived events")
            developed_count += len(linked)
            if developed_count > maximum:
                _fail("Actual development exceeds its independent event grant")
            budget.charge(work=64 * (len(original) + len(linked)))
            by_source, retained = {}, []
            for index, (seen, note) in enumerate(zip(original, source_notes, strict=True)):
                degree, _, start, duration = _event_fields(seen)
                identity = seen.get("identity")
                if (identity != original_event_ids[index] or identity in by_source or degree != note["degree"]
                        or seen.get("anchor") is not note["anchor"]
                        or start * source_clock != note["startTick"] * output_clock
                        or duration * source_clock != note["durationTicks"] * output_clock):
                    _fail("Actual transformed K05 motif is not bound to the exact held-out notes")
                by_source[identity] = index
            for event in linked:
                fields = _event_fields(event)
                identity, parent = event.get("identity"), event.get("derivedFrom")
                if not _pin(identity) or not _pin(parent) or identity not in live or parent not in by_source:
                    _fail("A developed note has no actual source-to-performed-event correspondence")
                performed = live[identity]
                actual = _event_fields(performed)
                if (performed.get("phrase") != phrase["identity"] or performed.get("section") != section["state"]
                        or performed.get("derivedFrom") != parent
                        or actual != [fields[0], fields[1], fields[2] + phrase["startTick"], fields[3]]
                        or actual[2] + actual[3] > end_tick):
                    _fail("Developed motif is not realized in the actual native score at the correct absolute time")
                source = by_source[parent]
                source_event = original[source]
                nontrivial |= fields != _event_fields(source_event)
                retained.append([source, *fields])
            nontrivial |= [row[0] for row in retained] != list(range(len(source_notes)))
            if motif.get("eventCorrespondence") != [{"source": event["derivedFrom"], "target": event["identity"]}
                                                     for event in linked]:
                _fail("Actual motif correspondence differs from its performed development")
            developments.append({"section": si, "phrase": pi, "startTick": phrase["startTick"], "events": retained})
    if bars != inputs["bars"] or used != set(motifs) or not developments or not nontrivial:
        _fail("Actual K05 did not construct new native form containing a substantively developed held-out motif")
    return _validate_projection({"beatsPerBar": metre["beatsPerBar"], "form": form,
                                 "developments": developments}, scope)


def observe_retained(outcome, route, budget):
    steps = outcome.native_state.get("steps", {})
    row = steps.get(route["clean"], {})
    created = steps.get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    revision = result.get("revision")
    actual = result.get("artistObservation")
    truth = route["artistTruth"]["projection"]
    budget.charge(work=64 + sum(len(d["events"]) for d in truth["developments"]))
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "K05" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest") != digest(request(route["artist"], revision))
            or _validate_projection(actual, route["artist"]) != truth):
        _fail("Retained Artist development differs from the independently frozen musical evidence")
    return {**result, "dispatch": proof, "independentDevelopmentMatches": True,
            "acousticOrArtisticAcceptanceEstablished": False}
