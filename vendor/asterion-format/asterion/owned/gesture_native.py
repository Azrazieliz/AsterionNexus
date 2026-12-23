"""Owned acquisition and use of overlapping articulatory gestures.

Channel meanings and target/rule structure belong to the owning file. Native
computation fits its target values against source-bound inferred or measured
trajectories and constructs the complete continuous performance trajectory.
An acoustic inverse is explicitly not a measurement of unique vocal anatomy.
"""
from __future__ import annotations

from copy import deepcopy
from ..knowledge_providers import C,V,I,Q,R,L,T,At,List,Call,Map,Filter,Len,Merge,Concat,Both,Require,Program,finite,fail
from .knowledge_reconstruction_native import G,All,Unique,Flat
from .audio_window_native import audio_interval_functions


def gesture_policy(value):
    if not isinstance(value,dict):
        fail("unacquired_gesture_policy","Articulatory acquisition needs its actual source and numerical policy")
    p=deepcopy(value)
    for key in ("stepSamples","maximumFrames","maximumSources","maximumSourceBytes","maximumObservations","maximumRules",
                "maximumIterations","maximumObservedFrames","minimumFitWorks","minimumSelectionWorks"):
        if type(p.get(key)) is not int or p[key]<=0:
            fail("invalid_gesture_policy","Actual gesture resource and evidence bounds must be positive",field=key)
    for key in ("convergenceTolerance","maximumSelectionNormalizedRms","rankTolerance"):
        if finite(p[key])<=0:
            fail("invalid_gesture_policy","Actual gesture numerical/acceptance scale must be positive",field=key)
    if p["rankTolerance"]>=1:
        fail("invalid_gesture_policy","Gesture evidence rank tolerance must be relative to actual observed scale")
    calibration=p.get("calibration",{})
    if calibration.get("independent") is not True or not calibration.get("evidence") or not calibration.get("revision"):
        fail("unavailable_gesture_calibration","Gesture fitting needs independent calibrated comparison evidence")
    return p


def gesture_model(value,evidence,*,require_acquired=True):
    if not isinstance(value,dict) or value.get("schema")!="asterion.gesture-law/1" or not value.get("channels") or not value.get("rules"):
        fail("unacquired_gesture_law","Actual owned gesture channels, selectors and target mechanism are required")
    result=deepcopy(value)
    source=result.get("acquisition",{})
    if require_acquired and (not result.get("sourceRevision") or source.get("state")!="fitted" or not source.get("evidence") or not set(source["evidence"])<=set(evidence)):
        fail("unacquired_gesture_law","Gesture target coefficients need actual acquired source evidence")
    names=set()
    for channel in result["channels"]:
        if not channel.get("id") or channel["id"] in names or not channel.get("semanticId") or not channel.get("unit"):
            fail("invalid_gesture_law","Gesture channels require distinct actual semantics and units")
        names.add(channel["id"])
        if not finite(channel["minimum"])<finite(channel["maximum"]) or not channel["minimum"]<=finite(channel["baseline"])<=channel["maximum"] or finite(channel["baselineWeight"])<=0 or finite(channel["smoothingSeconds"])<0:
            fail("invalid_gesture_law","Gesture baseline, domain and smoothing law are incompatible")
    ids=set()
    def phone_selector(selector):
        if not isinstance(selector,dict) or not isinstance(selector.get("features"),dict):
            fail("invalid_gesture_law","Gesture selectors require explicit phonetic conditions")
        locale=selector.get("language")
        if locale is not None and (not isinstance(locale,str) or not locale):
            fail("invalid_gesture_law","A language-conditioned articulation needs an actual locale")
        if not 0 <= finite(selector.get("minimumStress",0)) <= finite(selector.get("maximumStress",1)) <= 1:
            fail("invalid_gesture_law","Gesture stress selectors require an ordered normalized domain")
    for rule in result["rules"]:
        if not rule.get("id") or rule["id"] in ids or not rule.get("targets") or not set(rule["targets"])<=names:
            fail("invalid_gesture_law","Each actual gesture rule must target declared channels with explicit phonetic conditions")
        selector=rule.get("selector")
        phone_selector(selector)
        for side in ("previous","next"):
            if side not in selector:
                continue
            context=selector[side]
            if isinstance(context,dict) and context.get("kind")=="adjacent-phone":
                phone_selector(context.get("phone"))
                if finite(context.get("maximumGapSeconds")) >= 0:
                    continue
            elif context=={"kind":"utterance-edge"}:
                continue
            fail("invalid_gesture_law","Adjacent gesture contexts need an explicit phone and gap or an utterance edge",side=side)
        ids.add(rule["id"])
        if finite(rule["priority"])<=0 or finite(rule["anticipationSeconds"])<0 or finite(rule["releaseSeconds"])<0:
            fail("invalid_gesture_law","Concurrent gesture priorities and overlap times must be admissible")
    return result


def compile_gesture_acquisition(_namespace,plan,_operations):
    policy=gesture_policy(plan["gesture_policy"])
    model=gesture_model(plan["gesture_model"],(),require_acquired=False)
    functions=audio_interval_functions(plan["source_audio_limits"],
        min(plan["maximum_source_bytes"],policy["maximumSourceBytes"]))
    def define(name,args,body):functions[name]={"parameters":args,"body":body}
    observations=Filter(G(G(V("source"),"/native",{}),"/observations",[]),Q("ne",G(G(V("item"),"/native",{}),"/gestureEvidence",None),C(None)))
    row=V("row")
    define("gesture.row",["row","source","decoded","observer"],L([
        ("selection",G(row,"/sourceSelection")),
        ("roots",Unique(Concat(List(G(V("source"),"/root")),G(row,"/sourceRoots",[]))))],Require(Both(
        Q("eq",G(V("selection"),"/sha256"),G(V("source"),"/sha256")),
        Q("ge",G(V("selection"),"/startSample"),C(0)),Q("lt",G(V("selection"),"/startSample"),G(V("selection"),"/endSample")),
        Q("le",G(V("selection"),"/endSample"),G(V("decoded"),"/audio/shape/2")),
        Q("eq",G(row,"/performance/sampleRate"),G(V("decoded"),"/sampleRate")),
        Q("eq",G(row,"/performance/sampleCount"),{"op":"integer","operator":"sub","args":[G(V("selection"),"/endSample"),G(V("selection"),"/startSample")]}),
        Q("in",G(row,"/sourceWork"),G(V("source"),"/groups",G(G(V("source"),"/provenance",{}),"/groups",[]))),
        All(V("roots"),Q("in",V("item"),Map(I("/evidence"),G(V("item"),"/root"))))),
        Merge(row,R(sourceRoots=V("roots"),measurementProvenance=R(sourceSha256=G(V("source"),"/sha256"),
            extractorRevision=V("observer"),kind=C("source-bound-owned-gesture-inference"),sourceSelection=V("selection"),
            anatomicalTruth=C(False)))) ,"actual-original-bound-articulatory-observation")))
    source_rows=Flat(Map(V("observations"),L([("alignment",G(V("observation"),"/native/gestureEvidence"))],Require(Both(
        Q("eq",G(V("observation"),"/claimsCanonicalTruth"),C(False)),
        Q("eq",G(V("observation"),"/epistemic"),C("owned-inferred-from-observed-source")),
        Q("eq",G(V("alignment"),"/schema"),C("asterion.aligned-gesture-evidence/1")),
        Q("eq",G(V("alignment"),"/sourceSha256"),G(V("source"),"/sha256")),Q("gt",Len(G(V("observation"),"/sourceRevision")),C(0))),
        Map(G(V("alignment"),"/observations"),Call("gesture.row",row,V("source"),V("decoded"),G(V("observation"),"/sourceRevision")),"row"),
        "pinned-owned-articulatory-inference-lineage")),"observation"))
    define("gesture.source",["source"],L([("observations",observations)],T(Q("eq",Len(V("observations")),C(0)),C([]),L([
        ("descriptor",G(V("source"),"/native/nativeResource/descriptor")),
        ("bounded",Require(Both(Q("eq",G(V("descriptor"),"/sha256"),G(V("source"),"/sha256")),
            Q("le",G(V("descriptor"),"/size"),C(policy["maximumSourceBytes"]))),C(True),"bounded-actual-gesture-source")),
        # Gestural observations use only the authenticated recording clock
        # and extent. The original PCM is never retained in this path.
        ("decoded",Call("audio.resource.describe",G(V("source"),"/native/nativeResource/source"),G(V("source"),"/native/track",None))),
        ("digest",Require(Both(Q("eq",G(V("decoded"),"/metadata/size"),G(V("descriptor"),"/size")),
            Q("eq",G(V("decoded"),"/sourceSha256"),G(V("source"),"/sha256"))),C(True),"unchanged-gesture-original-bytes"))],source_rows))))
    envelope=R(schema=C("asterion.native-fitted-knowledge/1"),derivative=C("E06"),kind=C("articulatory-gesture-law"),
        value=Merge(G(V("fit"),"/model"),R(sourceRevision=I("/revision"),acquisition=R(state=C("fitted"),
            evidence=Map(I("/evidence"),G(V("item"),"/root")),comparison=G(V("fit"),"/selection"),independentlyAccepted=C(False)))),
        sourceScope=R(sourceRoots=Unique(Flat(Map(V("rows"),G(V("item"),"/sourceRoots")))),sourceWorks=Unique(Map(V("rows"),G(V("item"),"/sourceWork")))),
        uncertainty=C([{"scope":"gesture semantics and vocal anatomy","status":"inferred-equivalent-controls-require-independent-verification"}]),independentlyAccepted=C(False))
    body=L([("bounded",Require(Q("le",Len(I("/evidence")),C(policy["maximumSources"])),C(True),"complete-bounded-gesture-source-frontier")),
        ("rows",Flat(Map(I("/evidence"),Call("gesture.source",V("item"))))),
        ("fit",T(Q("gt",Len(V("rows")),C(0)),{"op":"signal.fit-gesture-targets","model":C(model),"observations":V("rows"),"policy":C(policy)},
            R(state=C("unresolved"),reason=C("no-source-bound-articulatory-evidence"))))],
        R(fittedKnowledge=T(Q("eq",G(V("fit"),"/state"),C("fitted")),R(**{"vocal.gestures":envelope}),C({})),derivative=C("E06"),
            uncertainty=List(R(scope=C("articulatory acquisition"),status=C("independent-acoustic-and-perceptual-acceptance-required"),measurement=V("fit"))),
            state=T(Q("eq",G(V("fit"),"/state"),C("fitted")),C("fitted-unaccepted-native-knowledge"),C("missing-independent-native-evidence")),
            evidence=Map(I("/evidence"),G(V("item"),"/root")),sourceRevision=I("/revision"),canonicalWrite=C(False),acquisitionPerformed=C(False)))
    return Program(body,functions)
