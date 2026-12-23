"""Sound's independent post-render comparison against authorized samples."""
from .resolver_native import const, var, record, get, bind, call, compare, branch, map_, merge, require, function
from .identification_native import filter_, all_
from .production_native import length, native_invocation
from .contracts import OwnedFault


def admitted_sound_fingerprints(selected,evidence,limit):
    """Resolve enrolled source observations, not producer-authored feature rows."""
    if not isinstance(selected,list) or len(selected)>limit:
        raise OwnedFault("invalid_profile","Sound originality needs an explicitly bounded source bank")
    bank={}
    for selector in selected:
        if (not isinstance(selector,dict) or set(selector)!={"root","observation","extractorRevision"} or
                any(not isinstance(value,str) or not value for value in selector.values())):
            raise OwnedFault("unavailable_sound_fingerprint","An originality observation needs an exact source and observer selection")
        source=evidence.get(selector["root"],{})
        observation=source.get("nativeMeasurements",{}).get(selector["observation"],{})
        fingerprint=observation.get("reference")
        if (observation.get("schema")!="asterion.sound-protected-sample-observation/1" or not source.get("sha256") or
                observation.get("sourceSha256")!=source["sha256"] or observation.get("extractorRevision")!=selector["extractorRevision"] or
                observation.get("independent") is not True or not isinstance(fingerprint,dict) or
                fingerprint.get("kind")!="sample-fingerprint" or not fingerprint.get("id") or not fingerprint.get("calibration") or
                fingerprint["id"] in bank):
            raise OwnedFault("unavailable_sound_fingerprint","Protected Sound originals require unique actual pinned calibrated waveform observations")
        bank[fingerprint["id"]]=fingerprint
    return list(bank.values())


def report_functions(namespace, comparison_operation, sample_rate):
    fingerprint = get(var("row"), "/kind")
    recognized = compare("eq", fingerprint, const("sample-fingerprint"))
    supported = filter_(var("fingerprints"), "row", recognized)
    unsupported = filter_(var("fingerprints"), "row", compare("ne", fingerprint, const("sample-fingerprint")))
    tail = get(var("component"), "/signal")
    checked = get(native_invocation(namespace, comparison_operation, record(
        signal=tail, sampleRate=const(sample_rate), references=var("supported"))), "/result/measurement")
    reviews = map_(var("components"), "component", merge(checked, record(role=get(var("component"), "/id"))))
    comparable = filter_(var("reports"), "report", compare("gt", get(var("report"), "/compared"), const(0)))
    harmonic_review = filter_(var("reports"), "report", compare("eq",get(var("report"),"/requiresHarmonicReview",False),const(True)))
    unresolved = filter_(var("reports"), "report", {"op":"or","items":[
        compare("gt", get(var("report"), "/differentSampleClock"), const(0)),
        compare("gt", get(var("report"), "/noObservableSpan"), const(0))]})
    base_state = branch(compare("eq", length(var("fingerprints")), const(0)), const("no-enrolled-fingerprint-evidence"),
        branch(compare("eq", length(var("supported")), const(0)), const("only-unhandled-fingerprint-evidence"),
            branch(compare("eq", length(var("comparable")), const(0)), const("no-comparable-calibrated-original-clock-span"),
                branch({"op":"or","items":[compare("gt", length(var("unhandled")), const(0)),
                    compare("gt", length(var("unresolved")), const(0))]}, const("partial-known-sample-comparison"),
                    const("known-sample-comparisons-clear-for-observed-spans")))))
    state=branch(compare("gt",length(var("harmonicReview")),const(0)),const("calibrated-harmonic-source-review-required"),base_state)
    return {"sound.sample-originality":function(["fingerprints", "components"], bind([
        ("supported", supported),
        ("reports", branch(compare("gt", length(var("supported")), const(0)), reviews, const([])))],
        call("sound.originality-report",var("fingerprints"),var("reports")))),
        "sound.originality-report":function(["fingerprints","reports"],bind([
        ("supported", supported), ("unhandled", unsupported),
        ("comparable", comparable), ("unresolved", unresolved), ("harmonicReview",harmonic_review)],
        require(all_(var("reports"), "report", compare("eq", get(var("report"), "/veto"), const(False))),
            record(state=state, observations=var("reports"),
                unhandledFingerprintKinds=map_(var("unhandled"), "row", get(var("row"), "/kind")),
                perceptualOriginality=const("unverified"), tempoAndPitchInvariance=const(False),
                transformedScope=const("uniform-replay-sample-veto-and-calibrated-pitch-class-contour-review")),
            "actual-Sound-component-matches-a-calibrated-source-sample")))}
