"""Independent vocal similarity evidence, not canonical identity allocation."""
from __future__ import annotations

from copy import deepcopy
from math import isfinite

from .construction_native import and_
from .contracts import OwnedFault
from .identification_native import keys
from .production_native import integer, length, native_invocation, resource_functions
from .audio_window_native import audio_interval_functions
from .resolver_native import at, bind, branch, call, compare, const, function, get, map_, merge, record, require, var


def observer_policy(settings, evidence, max_audio_bytes):
    sizes = {"maximumAudioBytes", "maximumSamples", "maximumSpans", "maximumCaptures",
             "minimumContexts", "minimumCapturesPerPartition", "windowMicroseconds"}
    expected = sizes | {"bands", "minimumRms", "minimumCalibrationGap", "calibrations"}
    if (not isinstance(settings, dict) or set(settings) != expected
            or any(type(settings[key]) is not int or settings[key] <= 0 for key in sizes)
            or settings["maximumAudioBytes"] > max_audio_bytes
            or not 10000 <= settings["windowMicroseconds"] <= 100000
            or settings["minimumContexts"] > settings["maximumSpans"]
            or not 2 <= settings["minimumCapturesPerPartition"] <= settings["maximumCaptures"] // 3
            or any(type(settings[key]) not in (int, float) or not isfinite(settings[key]) or settings[key] <= 0
                   for key in ("minimumRms", "minimumCalibrationGap"))
            or settings["minimumRms"] >= 1):
        raise OwnedFault("invalid_profile", "Vocal similarity needs frozen bounded independent observation controls")
    bands = settings["bands"]
    if not isinstance(bands, list) or not 4 <= len(bands) <= 64:
        raise OwnedFault("invalid_profile", "Vocal similarity needs actual frequency band definitions")
    prior = 80
    for band in bands:
        if (not isinstance(band, dict) or set(band) != {"lowHz", "highHz"}
                or any(type(value) not in (int, float) or not isfinite(value) for value in band.values())
                or not prior <= band["lowHz"] < band["highHz"] < 192000):
            raise OwnedFault("invalid_profile", "Vocal comparison bands must be ordered and disjoint")
        prior = band["highHz"]
    population = settings["calibrations"]
    if not isinstance(population, dict) or not population:
        raise OwnedFault("unavailable_identity_evidence", "No authorized independent vocal calibration")
    for _, calibration in population.items():
        if (not isinstance(calibration, dict) or set(calibration) != {"revision", "targetIdentity", "captures", "contexts"}
                or not calibration["revision"] or not calibration["targetIdentity"]
                or not isinstance(calibration["contexts"], list)
                or not settings["minimumContexts"] <= len(calibration["contexts"]) <= settings["maximumSpans"]
                or not isinstance(calibration["captures"], list)
                or len(calibration["captures"]) > settings["maximumCaptures"]):
            raise OwnedFault("unavailable_identity_evidence", "Vocal calibration needs exact identity, contexts and admitted revision")
        counts = {"enrollment":0, "genuine":0, "impostor":0}
        roots, hashes, works, sessions = set(), set(), set(), set()
        for capture in calibration["captures"]:
            if (not isinstance(capture, dict) or set(capture) != {"root", "sha256", "work", "session", "identity", "partition", "spans", "channel"}
                    or any(not isinstance(capture[key], str) or not capture[key] for key in ("root", "sha256", "work", "session", "identity", "partition"))
                    or len(capture["sha256"]) != 64 or set(capture["sha256"])-set("0123456789abcdef")
                    or capture["partition"] not in counts or capture["root"] not in evidence
                    or (capture["partition"] == "impostor") == (capture["identity"] == calibration["targetIdentity"])
                    or type(capture["channel"]) is not int or not 0 <= capture["channel"] < 64
                    or not isinstance(capture["spans"], list) or not 1 <= len(capture["spans"]) <= settings["maximumSpans"]
                    or any(capture[key] in seen for key, seen in (("root", roots), ("sha256", hashes), ("work", works), ("session", sessions)))):
                raise OwnedFault("unavailable_identity_evidence", "Vocal evidence must be authorized and recording/work/session disjoint")
            source_digest = evidence[capture["root"]].get("sha256")
            if source_digest is not None and source_digest != capture["sha256"]:
                raise OwnedFault("unavailable_identity_evidence", "Frozen vocal evidence digest differs from its authorized record")
            for key, seen in (("root", roots), ("sha256", hashes), ("work", works), ("session", sessions)):
                seen.add(capture[key])
            counts[capture["partition"]] += 1
        if min(counts.values()) < settings["minimumCapturesPerPartition"]:
            raise OwnedFault("unavailable_identity_evidence", "Every independent calibration partition needs distinct recordings")
    return deepcopy(settings)


def identity_observer_program(namespace, plan, operations):
    policy = plan["vocal_identity_observer"]
    feature_policy = const({key:value for key, value in policy.items() if key != "calibrations"})
    inputs = {"op":"input", "path":""}
    capture = var("capture")
    authority = var("handle")
    spans = get(capture,"/spans")
    span = var("span")
    feature = var("feature")
    limits = dict(plan["source_audio_limits"])
    limits["maximumFrames"] = min(limits["maximumFrames"], policy["maximumSamples"])
    interval = audio_interval_functions(limits, policy["maximumAudioBytes"])
    get_capture = function(["capture", "handle"], bind([
        ("spans",require(and_(compare("gt",length(spans),const(0)),
            compare("le",length(spans),const(policy["maximumSpans"]))),spans,"bounded-independent-vocal-spans")),
        ("start",get(at(var("spans"),const(0)),"/startSample")),
        ("end",get(at(var("spans"),integer("sub",length(var("spans")),const(1))),"/endSample")),
        ("decoded",call("audio.resource.exact_interval",authority,get(authority,"/track",None),get(capture,"/channel"),const(1),var("start"),var("end"))),
        ("content_bound",require(compare("eq",get(var("decoded"),"/sourceSha256"),get(capture,"/sha256")),
            const(True),"verified-independent-vocal-comparison-waveform")),
        ("relativeSpans",map_(var("spans"),"span",merge(span,record(
            startSample=integer("sub",get(span,"/startSample"),var("start")),
            endSample=integer("sub",get(span,"/endSample"),var("start")))))),
        ("features",{"op":"signal.observe-vocal-envelope","request":record(policy=feature_policy,
            signal=get(var("decoded"),"/audio"),sampleRate=get(var("decoded"),"/sampleRate"),
            spans=var("relativeSpans"),channel=const(0))}),
    ], record(features=merge(var("features"),record(observations=map_(get(var("features"),"/observations"),"feature",
        merge(feature,record(startSample=integer("add",get(feature,"/startSample"),var("start")),
            endSample=integer("add",get(feature,"/endSample"),var("start"))))))),source=authority,
        sha256=get(capture,"/sha256"),work=get(capture,"/work"),session=get(capture,"/session"),
        identity=get(capture,"/identity",None),partition=get(capture,"/partition"))))
    calibration_choice = get(inputs, "/calibration")
    calibration_table = const(policy["calibrations"])
    probe = get(inputs, "/probe")
    handles = get(inputs, "/authorizedEvidence")
    # Only the held-out probe may come from an actual generated export.
    # Calibration captures still traverse their original authorized resources.
    artifact = get(probe, "/export")
    decoded = var("reopened")
    waveform = bind([
        ("carrier", require(and_(compare("eq", get(artifact, "/mime"), const("audio/wav")),
            compare("le", {"op":"bytes.length", "bytes":get(artifact, "/bytes")}, const(policy["maximumAudioBytes"])),
            compare("eq", get(probe, "/targetIdentity"), get(var("calibration"), "/targetIdentity")),
            compare("eq", get(probe, "/channel"), const(0))), artifact, "actual-independent-generated-vocal-probe")),
        ("reopened", get(native_invocation(namespace, operations[plan["entries"]["source_decode"]],
            record(bytes=get(var("carrier"), "/bytes"), track=const(None))), "/result")),
        ("bound", require(and_(compare("eq", get(decoded, "/sourceSha256"), get(artifact, "/sha256")),
            compare("eq", get(decoded, "/audio/shape/1"), const(1)),
            compare("le", get(decoded, "/audio/shape/2"), const(policy["maximumSamples"]))),
            const(True), "exact-complete-generated-vocal-probe")),
        ("observed", {"op":"signal.observe-vocal-envelope", "request":record(policy=feature_policy,
            signal=get(decoded, "/audio"), sampleRate=get(decoded, "/sampleRate"), spans=get(probe, "/spans"), channel=const(0))}),
    ], record(features=var("observed"), source=record(kind=const("reopened-generated-waveform"),
              sampleRate=get(decoded, "/sampleRate"), frames=get(decoded, "/audio/shape/2")),
              sha256=get(decoded, "/sourceSha256"), work=get(probe, "/work"), session=get(probe, "/session"),
              identity=const(None), partition=const("probe")))
    return {"schema":"asterion.program/1", "numericPolicy":"strict-reference-v1",
        "functions":{**resource_functions(), **interval, "vocal.evidence-capture":get_capture},
        "body":bind([
            ("calibration", at(calibration_table, require(compare("in", calibration_choice, keys(calibration_table)),
                calibration_choice, "exact-frozen-independent-vocal-calibration"))),
            ("capture_rows", get(var("calibration"), "/captures")),
            ("resources", require(compare("eq", length(keys(handles)), length(var("capture_rows"))), handles,
                "one-authorized-resource-for-each-independent-capture")),
            ("evidence", map_(var("capture_rows"), "capture", call("vocal.evidence-capture", capture, at(var("resources"), get(capture, "/root"))))),
            ("probe", branch(compare("eq", get(probe, "/export", None), const(None)),
                call("vocal.evidence-capture", record(sha256=get(probe, "/sha256"), work=get(probe, "/work"),
                    session=get(probe, "/session"), spans=get(probe, "/spans"), channel=get(probe, "/channel"),
                    partition=const("probe")), get(probe, "/source")), waveform)),
            ("comparison", {"op":"signal.compare-vocal-evidence", "request":record(policy=feature_policy, evidence=var("evidence"),
                probe=var("probe"), targetIdentity=get(var("calibration"), "/targetIdentity"), requiredContexts=get(var("calibration"), "/contexts"))}),
        ], record(comparison=var("comparison"), calibrationRevision=get(var("calibration"), "/revision"),
            evidence=map_(var("evidence"), "capture", record(source=get(capture, "/source"), sha256=get(capture, "/sha256"),
                partition=get(capture, "/partition"), work=get(capture, "/work"), session=get(capture, "/session"))),
            probe=record(source=get(var("probe"), "/source"), sha256=get(var("probe"), "/sha256")),
            authorityChanged=const(False), listeningAcceptance=const("pending-independent-blinded-listening")))}
