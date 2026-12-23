"""Owned, evidence-bound acquisition and exercise of Character vocal identity.

Actual decoded samples supply prediction-error, tract-ratio, periodic-source
and noise measurements. Retained inferred phonetic alignments supply semantic
coordinates, never fabricated observations. Bounded nonlinear control splines
fit those measurements on work-disjoint evidence. The resulting independent
Character owns its fitted coefficients and physical realization law.

The initial acoustic tube is an *equivalent* identified model. Audio does not
identify absolute tract area or uniquely establish anatomy. These ambiguities,
alignment uncertainty and held-out residuals remain explicit. Mathematical
references: https://www.isca-archive.org/icslp_2000/krstulovic00_icslp.pdf and
https://arxiv.org/abs/2307.04702 . They are not acquired Character evidence.
"""
from __future__ import annotations

from copy import deepcopy
import math

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail, keyed, ordinary_contract, character_voice_contract,
)


INPUTS = ("canonicalIdentity", "recordings", "seed")
OUTPUTS = ("identityModel", "samples", "measurements", "coverage", "uncertainty", "state",
    "sourceRevision", "canonicalWrite", "acquisitionPerformed")


def acquisition_contract():
    return ordinary_contract("creator", "vocal-acquisition", INPUTS, OUTPUTS)


def acquisition_policy(value):
    if not isinstance(value, dict):
        fail("unavailable_vocal_acquisition_policy", "Actual vocal fitting requires its owned acoustic/control policy")
    p = deepcopy(value)
    for name in ("sampleRate", "frameSamples", "hopSamples", "predictionOrder", "harmonics", "maximumRecordings", "maximumFrames",
            "maximumSourceBytes", "minimumFitGroups", "minimumHeldoutGroups", "minimumFitFrames", "minimumHeldoutFrames", "fitIterations", "maximumPerformanceFrames", "resampleSupport"):
        if type(p.get(name)) is not int or p[name] <= 0:
            fail("invalid_vocal_acquisition_policy", "Vocal fitting requires actual positive work, sample and independent evidence bounds", field=name)
    for name in ("minimumPitchHz", "maximumPitchHz", "referencePitchHz", "minimumEnergy", "ridge", "lpcRidge", "pivotTolerance",
            "reflectionLimit", "referenceArea", "minimumArea", "maximumArea", "propagationSpeed", "huberSigma",
            "maximumHeldoutRms", "maximumFitRms", "maximumControlDistance", "maximumSourceGain", "maximumNoiseGain", "maximumHarmonicCoefficient"):
        if finite(p[name]) <= 0:
            fail("invalid_vocal_acquisition_policy", "Vocal fitting requires its actual positive physical/numerical bounds", field=name)
    for name in ("minimumAlignmentConfidence", "voicingThreshold", "preemphasis", "retention"):
        if not 0 <= finite(p[name]) <= 1:
            fail("invalid_vocal_acquisition_policy", "An acquired vocal probability or passivity bound is outside its domain", field=name)
    if not 0 < finite(p["voicingEpsilon"]) < .5:
        fail("invalid_vocal_acquisition_policy", "A bounded voicing logit needs its declared numerical epsilon")
    if not p["predictionOrder"]+2 < p["frameSamples"] or p["hopSamples"] > p["frameSamples"] or not 0 < p["pivotTolerance"] < 1 or not 0 < p["reflectionLimit"] < 1:
        fail("invalid_vocal_acquisition_policy", "Prediction order, sample support or numerical tolerances are incompatible")
    if not 0 < p["minimumPitchHz"] < p["maximumPitchHz"] < p["sampleRate"]/2 or p["sampleRate"]/p["minimumPitchHz"] >= p["frameSamples"]:
        fail("invalid_vocal_acquisition_policy", "Measured periodicity requires actual source samples spanning the declared lag domain")
    if not p["minimumArea"] <= p["referenceArea"] <= p["maximumArea"] or any(not -1 < finite(p[name]) < 1 for name in ("glottalReflection", "lipReflection")):
        fail("invalid_vocal_acquisition_policy", "Equivalent tract scale and passive boundaries require explicit ordered domains")
    if not 0 < finite(p["openQuotient"]) < 1 or not isinstance(p.get("registers"), list) or not p["registers"] or len(set(p["registers"])) != len(p["registers"]):
        fail("invalid_vocal_acquisition_policy", "Actual vocal registers and source pulse policy are missing")
    axes = keyed(p["axes"])
    allowed = {"feature-value", "feature-presence", "previous-feature-value", "previous-feature-presence", "next-feature-value", "next-feature-presence",
        "phase", "effort", "normalized-pitch", "voicing", "gesture-value", "duration-seconds", "previous-duration-seconds", "next-duration-seconds",
        "time-since-onset-seconds", "time-to-offset-seconds", "stress", "language-match"}
    for name, axis in axes.items():
        if axis.get("kind") not in allowed or not axis.get("semanticId") or not axis.get("unit"):
            fail("invalid_vocal_control", "Every voice control needs its actual native phonetic/acoustic meaning", axis=name)
        knots = axis["knots"]
        if not isinstance(knots, list) or len(knots) < 8 or any(finite(a) > finite(b) for a, b in zip(knots, knots[1:])) or knots[3] >= knots[-4]:
            fail("invalid_vocal_control", "Vocal identity needs actual ordered cubic spline knots", axis=name)
        if knots[:4] != [knots[0]]*4 or knots[-4:] != [knots[-1]]*4:
            fail("invalid_vocal_control", "The declared native spline domain must include its clamped endpoints", axis=name)
        if "feature" in axis["kind"] and not axis.get("feature"):
            fail("invalid_vocal_control", "A phonetic control cannot be inferred from an unbound name", axis=name)
        if axis["kind"]=="gesture-value" and not axis.get("gesture") or axis["kind"]=="language-match" and not axis.get("language"):
            fail("invalid_vocal_control", "Gesture and language coordinates need their actual source semantic identities", axis=name)
    p["axes"] = axes
    terms = p["terms"]
    if not isinstance(terms, list) or not terms or terms[0] != [] or terms.count([]) != 1:
        fail("invalid_vocal_basis", "The actual acquired spline basis needs exactly one constant term")
    for term in terms:
        if not isinstance(term, list) or len({factor["axis"] for factor in term}) != len(term):
            fail("invalid_vocal_basis", "A tensor spline term cannot repeat a control axis")
        for factor in term:
            if factor["axis"] not in axes or type(factor["index"]) is not int or not 0 <= factor["index"] < len(axes[factor["axis"]]["knots"])-4:
                fail("invalid_vocal_basis", "A voice coefficient has no actual acquired spline basis function")
    if not isinstance(p.get("calibration"), dict) or p["calibration"].get("independent") is not True or not p["calibration"].get("evidence") or not p["calibration"].get("revision"):
        fail("unavailable_vocal_calibration", "Vocal confidence/fit admission requires its actual independent calibration lineage")
    routes = p.get("noiseRoutes", [])
    if not isinstance(routes, list):
        fail("invalid_vocal_acquisition_policy", "Vocal excitation routes need their actual source-specific declarations")
    ids = set()
    for route in routes:
        if not isinstance(route, dict):
            fail("invalid_vocal_acquisition_policy", "Each routed acoustic source needs a typed record")
        identity, kind = route.get("id"), route.get("kind")
        pre, post = finite(route.get("startPhase")), finite(route.get("endPhase"))
        features, evidence = route.get("requiredFeatures"), route.get("evidence")
        location = route.get("location")
        if (not isinstance(identity, str) or not identity or identity in ids or kind not in ("aspiration", "frication", "release") or
                not 0 <= pre < post <= 1 or not 0 < finite(route.get("powerShare")) <= 1 or
                not isinstance(features,list) or not features or any(not isinstance(f,str) or not f for f in features) or
                not isinstance(evidence,list) or not evidence or not set(evidence) <= set(p["calibration"]["evidence"]) or
                type(location) is not int or not 0 <= location <= p["predictionOrder"] or (kind=="aspiration" and location!=0)):
            fail("unavailable_vocal_calibration", "Vocal source routing needs physical support, distinct semantics and pinned calibrated evidence")
        ids.add(identity)
    if "nasalBranchAcquisition" in p:
        from .knowledge_vocal_nasal import nasal_policy
        p["nasalBranchAcquisition"]=nasal_policy(p["nasalBranchAcquisition"],p["predictionOrder"]+1,p["calibration"]["evidence"])
    return p


def _math(functions, prefix):
    define = lambda name, args, body: functions.update({prefix+"."+name:{"parameters":args, "body":body}})
    total = lambda values: G({"op":"numeric.sum", "values":values}, "/value")
    define("sum", ["values"], total(V("values")))
    define("dot", ["a", "b"], Require(Q("eq", Len(V("a")), Len(V("b"))),
        total(Map(Range(C(0), Len(V("a"))), A("mul", At(V("a"), V("dotIndex")), At(V("b"), V("dotIndex"))), "dotIndex")),
        "actual-vocal-vector-extent"))
    return define, lambda name, *args: Call(prefix+"."+name, *args), total


def control_functions(policy, prefix="vocal"):
    functions = {}
    define, call, total = _math(functions, prefix)
    left = A("sub", At(V("knots"), Z("add", V("index"), V("degree"))), At(V("knots"), V("index")))
    right = A("sub", At(V("knots"), Z("add", Z("add", V("index"), V("degree")), C(1))), At(V("knots"), Z("add", V("index"), C(1))))
    basis0 = T(Either(Both(Q("le", At(V("knots"), V("index")), V("x")), Q("lt", V("x"), At(V("knots"), Z("add", V("index"), C(1))))),
        Both(Q("eq", V("x"), At(V("knots"), Z("sub", Len(V("knots")), C(1)))), Q("eq", V("index"), Z("sub", Len(V("knots")), C(5))))), C(1.0), C(0.0))
    recursive = L([("left", left), ("right", right)], A("add",
        T(Q("gt", V("left"), C(0.0)), A("mul", A("div", A("sub", V("x"), At(V("knots"), V("index"))), V("left")),
            call("spline", V("knots"), V("index"), Z("sub", V("degree"), C(1)), V("x"))), C(0.0)),
        T(Q("gt", V("right"), C(0.0)), A("mul", A("div", A("sub", At(V("knots"), Z("add", Z("add", V("index"), V("degree")), C(1))), V("x")), V("right")),
            call("spline", V("knots"), Z("add", V("index"), C(1)), Z("sub", V("degree"), C(1)), V("x"))), C(0.0))))
    define("spline", ["knots", "index", "degree", "x"], T(Q("eq", V("degree"), C(0)), basis0, recursive))
    gesture_axes={axis["gesture"] for axis in policy["axes"].values() if axis["kind"]=="gesture-value"}
    gesture_values={}
    for key in sorted(gesture_axes):
        gesture_values[key]=L([("a",At(V("before"),Z("sub",Len(V("before")),C(1)))),
            ("b",T(Q("gt",Len(V("after")),C(0)),At(V("after"),C(0)),V("a"))),
            ("weight",T(Q("eq",G(V("a"),"/sample"),G(V("b"),"/sample")),C(0.0),
                A("div",A("sub",V("sample"),G(V("a"),"/sample")),A("sub",G(V("b"),"/sample"),G(V("a"),"/sample")))))],
            A("add",A("mul",At(G(V("a"),"/values"),C(key)),A("sub",C(1.),V("weight"))),A("mul",At(G(V("b"),"/values"),C(key)),V("weight"))))
    define("gesture-values",["trajectory","sample","rate"],L([
        ("frames",G(V("trajectory"),"/frames",C([]))),
        ("before",Filter(V("frames"),Q("le",G(V("item"),"/sample"),V("sample")))),
        ("after",Filter(V("frames"),Q("gt",G(V("item"),"/sample"),V("sample"))))],
        Require(Both(Q("eq",G(V("trajectory"),"/schema",C(None)),C("asterion.articulatory-trajectory/1")),
            Q("eq",G(V("trajectory"),"/sampleRate",C(None)),V("rate")),Q("gt",Len(V("before")),C(0)),
            Q("le",V("sample"),G(At(V("frames"),Z("sub",Len(V("frames")),C(1))),"/sample"))),R(**gesture_values),
            "observed-gesture-trajectory-clock-and-acquired-semantic-controls")) if gesture_axes else C({}))
    values = {}
    for name, axis in policy["axes"].items():
        kind = axis["kind"]
        if "feature" in kind:
            source = G(V("control"), "/previousFeatures" if kind.startswith("previous-") else "/nextFeatures" if kind.startswith("next-") else "/features")
            value = T(Q("in", C(axis["feature"]), source), C(1.0), C(0.0)) if kind.endswith("presence") else \
                Require(Q("in",C(axis["feature"]),source),At(source,C(axis["feature"])),"actual-phonetic-feature-not-supported")
            value = Require(Either(*[G({"op":"match","value":source,"pattern":{"$var":"features","$type":type_}},"/matched")
                for type_ in ("array","object")]),value,"phonetic-neighbour-context-not-observed")
        elif kind == "normalized-pitch":
            value = A("div", A("log", A("div", G(V("control"), "/frequencyHz"), C(policy["referencePitchHz"]))), C(math.log(2.0)))
        elif kind=="gesture-value":
            value=At(G(V("control"),"/gestures"),C(axis["gesture"]))
        elif kind=="language-match":
            value=T(Q("eq",G(V("control"),"/language"),C(axis["language"])),C(1.0),C(0.0))
        else:
            value = G(V("control"), "/"+{"phase":"phase", "effort":"effort", "voicing":"voiced","stress":"stress",
                "duration-seconds":"durationSeconds","previous-duration-seconds":"previousDurationSeconds","next-duration-seconds":"nextDurationSeconds",
                "time-since-onset-seconds":"timeSinceOnsetSeconds","time-to-offset-seconds":"timeToOffsetSeconds"}[kind])
        values[name] = L([("value", value)], Require(Both(Q("ge", V("value"), C(axis["knots"][3])), Q("le", V("value"), C(axis["knots"][-4]))),
            V("value"), "vocal-control-outside-acquired-spline-domain"))
    define("coordinates", ["control"], R(**values))
    terms = [A("mul", *[call("spline", C(policy["axes"][factor["axis"]]["knots"]), C(factor["index"]), C(3),
        At(V("coordinates"), C(factor["axis"]))) for factor in term]) if term else C(1.0) for term in policy["terms"]]
    define("basis", ["control"], L([("coordinates", call("coordinates", V("control")))], List(*terms)))
    return functions


def measurement_functions(policy, prefix="vocal"):
    """Windowed, stable prediction and actual source-residual observations."""
    functions = control_functions(policy, prefix)
    define, call, total = _math(functions, prefix)
    n, order, harmonics, rate = (policy[name] for name in ("frameSamples", "predictionOrder", "harmonics", "sampleRate"))
    indices = C(list(range(n)))
    mean = A("div", total(V("samples")), C(n))
    centered = Map(indices, A("sub", At(V("samples"), V("sampleIndex")), V("mean")), "sampleIndex")
    emphasized = Map(indices, A("sub", At(V("centered"), V("sampleIndex")), A("mul", C(policy["preemphasis"]),
        At(V("centered"), T(Q("gt", V("sampleIndex"), C(0)), Z("sub", V("sampleIndex"), C(1)), C(0))))), "sampleIndex")
    window = Map(indices, A("mul", At(V("emphasized"), V("sampleIndex")), C(.5), A("sub", C(1.0),
        A("cos", A("div", A("mul", C(math.tau), V("sampleIndex")), C(n-1))))), "sampleIndex")
    autocorrelation = Map(C(list(range(order+1))), total(Map(Range(V("lag"), C(n)), A("mul", At(V("window"), V("sampleIndex")),
        At(V("window"), Z("sub", V("sampleIndex"), V("lag")))), "sampleIndex")), "lag")
    coefficient = A("div", A("neg", A("add", At(V("correlation"), V("degree")), total(Map(Range(C(1), V("degree")),
        A("mul", At(G(V("state"), "/coefficients"), V("coefficientIndex")), At(V("correlation"), Z("sub", V("degree"), V("coefficientIndex")))), "coefficientIndex")))), G(V("state"), "/error"))
    updated = Concat(List(C(1.0)), Map(Range(C(1), V("degree")), A("add", At(G(V("state"), "/coefficients"), V("coefficientIndex")),
        A("mul", V("reflection"), At(G(V("state"), "/coefficients"), Z("sub", V("degree"), V("coefficientIndex"))))), "coefficientIndex"), List(V("reflection")))
    prediction = Fold(C(list(range(1, order+1))), R(coefficients=C([1.0]), reflections=C([]), error=A("mul", At(V("correlation"), C(0)), C(1+policy["lpcRidge"]))),
        L([("reflection", coefficient)], Require(Q("lt", A("abs", V("reflection")), C(policy["reflectionLimit"])), R(coefficients=updated,
            reflections=Concat(G(V("state"), "/reflections"), List(V("reflection"))),
            error=A("mul", G(V("state"), "/error"), A("sub", C(1.0), A("mul", V("reflection"), V("reflection"))))),
            "acoustic-prediction-is-not-a-supported-passive-vocal-regime")), "degree", "state")
    residual = Map(Range(C(order), C(n)), total(Map(C(list(range(order+1))), A("mul", At(G(V("prediction"), "/coefficients"), V("coefficientIndex")),
        At(V("emphasized"), Z("sub", V("sampleIndex"), V("coefficientIndex")))), "coefficientIndex")), "sampleIndex")
    minimum_lag, maximum_lag = max(1, math.ceil(rate/policy["maximumPitchHz"])), math.floor(rate/policy["minimumPitchHz"])
    correlation = L([("a", Map(Range(V("lag"), C(n)), At(V("centered"), V("index")), "index")),
        ("b", Map(Range(V("lag"), C(n)), At(V("centered"), Z("sub", V("index"), V("lag"))), "index")),
        ("energy", A("sqrt", A("mul", call("dot", V("a"), V("a")), call("dot", V("b"), V("b")))))],
        R(lag=V("lag"), correlation=T(Q("gt", V("energy"), C(policy["minimumEnergy"])), A("div", call("dot", V("a"), V("b")), V("energy")), C(0.0))))
    pitch_rows = Map(C(list(range(minimum_lag, maximum_lag+1))), correlation, "lag")
    pitch = Fold(V("pitchRows"), At(V("pitchRows"), C(0)), T(Q("gt", G(V("item"), "/correlation"), G(V("acc"), "/correlation")), V("item"), V("acc")))
    coefficients = Map(C(list(range(1, harmonics+1))), R(
        sine=A("div", A("mul", C(2.0), total(Map(Range(C(0), Len(V("residual"))), A("mul", At(V("residual"), V("index")),
            A("sin", A("div", A("mul", C(math.tau), V("harmonic"), V("frequency"), V("index")), C(rate)))), "index"))), Len(V("residual"))),
        cosine=A("div", A("mul", C(2.0), total(Map(Range(C(0), Len(V("residual"))), A("mul", At(V("residual"), V("index")),
            A("cos", A("div", A("mul", C(math.tau), V("harmonic"), V("frequency"), V("index")), C(rate)))), "index"))), Len(V("residual")))), "harmonic")
    phase = T(Both(Q("eq", G(At(V("harmonics"), C(0)), "/sine"), C(0.0)), Q("eq", G(At(V("harmonics"), C(0)), "/cosine"), C(0.0))), C(0.0),
        A("atan2", G(At(V("harmonics"), C(0)), "/cosine"), G(At(V("harmonics"), C(0)), "/sine")))
    pulse = Map(C(list(range(harmonics))), T(Q("lt", A("mul", Z("add", V("harmonicIndex"), C(1)), V("frequency")), C(rate/2)),
        A("div", A("add", A("mul", G(At(V("harmonics"), V("harmonicIndex")), "/sine"), A("cos", A("mul", Z("add", V("harmonicIndex"), C(1)), V("phase")))),
            A("mul", G(At(V("harmonics"), V("harmonicIndex")), "/cosine"), A("sin", A("mul", Z("add", V("harmonicIndex"), C(1)), V("phase"))))), V("amplitude")), C(0.0)), "harmonicIndex")
    area_state = Fold(C(list(reversed(range(order)))), List(C(policy["referenceArea"])), L([
        ("reflection", At(G(V("prediction"), "/reflections"), V("index"))),
        ("area", A("mul", At(V("acc"), Z("sub", Len(V("acc")), C(1))), A("div", A("sub", C(1.0), V("reflection")), A("add", C(1.0), V("reflection")))))],
        Require(Both(Q("ge", V("area"), C(policy["minimumArea"])), Q("le", V("area"), C(policy["maximumArea"]))),
            Concat(V("acc"), List(V("area"))), "equivalent-acoustic-tube-outside-acquired-physical-scope")), "index")
    source_energy = A("div", call("dot", V("residual"), V("residual")), Len(V("residual")))
    harmonic_energy = A("mul", C(.5), A("mul", V("amplitude"), V("amplitude")), call("dot", V("pulse"), V("pulse")))
    noise = A("sqrt", A("max", C(policy["minimumEnergy"]), A("sub", V("sourceEnergy"), A("mul", V("voiced"), V("harmonicEnergy")))))
    voiced_target = T(Q("eq", V("voiced"), C(1.0)), C(math.log((1-policy["voicingEpsilon"])/policy["voicingEpsilon"])), C(math.log(policy["voicingEpsilon"]/(1-policy["voicingEpsilon"]))))
    target = Concat(Map(V("areas"), A("log", V("item"))), V("pulse"), List(A("log", V("amplitude")), A("log", V("noise")), voiced_target))
    body = L([("mean", mean), ("centered", centered), ("emphasized", emphasized), ("window", window), ("correlation", autocorrelation)],
        Require(Q("gt", At(V("correlation"), C(0)), C(policy["minimumEnergy"])), L([
            ("prediction", prediction), ("residual", residual), ("pitchRows", pitch_rows), ("pitch", pitch),
            ("voiced", T(Q("ge", G(V("pitch"), "/correlation"), C(policy["voicingThreshold"])), C(1.0), C(0.0))),
            ("frequency", T(Q("eq", V("voiced"), C(1.0)), A("div", C(rate), G(V("pitch"), "/lag")), C(policy["referencePitchHz"]))),
            ("sourceEnergy", source_energy), ("amplitude", A("sqrt", A("max", V("sourceEnergy"), C(policy["minimumEnergy"])))),
            ("harmonics", coefficients), ("phase", phase), ("pulse", pulse), ("harmonicEnergy", harmonic_energy), ("noise", noise), ("areas", area_state)],
            R(target=target,
                areas=V("areas"), pulse=V("pulse"), amplitude=V("amplitude"), noise=V("noise"), frequencyHz=V("frequency"), voiced=V("voiced"),
                prediction=V("prediction"), periodicity=V("pitch"), mean=V("mean"), sourceEnergy=V("sourceEnergy"),
                inputDigest={"op":"digest", "domain":"actual-vocal-frame/1", "value":V("samples")},
                phaseDiscardedAsNuisance=V("phase"), absoluteTractScaleIdentified=C(False))), "insufficient-actual-vocal-source-energy"))
    define("measure", ["samples"], Require(Q("eq", Len(V("samples")), C(n)), body, "complete-actual-vocal-analysis-window"))
    return functions


def fitting_functions(policy, prefix="vocal"):
    functions = measurement_functions(policy, prefix)
    define, call, total = _math(functions, prefix)
    columns = policy["predictionOrder"]+1+policy["harmonics"]+3
    count = len(policy["terms"])
    prediction = Map(C(list(range(columns))), total(Map(C(list(range(count))),
        A("mul", At(V("basis"), V("coefficientIndex")), At(At(V("coefficients"), V("coefficientIndex")), V("targetIndex"))), "coefficientIndex")), "targetIndex")
    define("predict", ["coefficients", "basis"], prediction)
    difference = Map(C(list(range(columns))), A("sub", At(V("prediction"), V("targetIndex")), At(G(V("frame"), "/measurement/target"), V("targetIndex"))), "targetIndex")
    residual = L([("prediction", call("predict", V("coefficients"), G(V("frame"), "/basis"))), ("difference", difference)],
        A("sqrt", A("div", call("dot", V("difference"), V("difference")), C(columns))))
    define("residual", ["frame", "coefficients"], residual)
    weights = Map(V("frames"), A("mul", G(V("frame"), "/confidence"), T(Q("eq", V("coefficients"), C(None)), C(1.0),
        A("min", C(1.0), A("div", C(policy["huberSigma"]), A("max", C(policy["huberSigma"]), call("residual", V("frame"), V("coefficients"))))))), "frame")
    matrix = Map(C(list(range(count))), Map(C(list(range(count))), A("add", T(Q("eq", V("left"), V("right")), C(policy["ridge"]), C(0.0)),
        total(Map(Range(C(0), Len(V("frames"))), A("mul", At(V("weights"), V("frameIndex")),
            At(G(At(V("frames"), V("frameIndex")), "/basis"), V("left")), At(G(At(V("frames"), V("frameIndex")), "/basis"), V("right"))), "frameIndex"))), "right"), "left")
    right = Map(C(list(range(count))), Map(C(list(range(columns))), total(Map(Range(C(0), Len(V("frames"))),
        A("mul", At(V("weights"), V("frameIndex")), At(G(At(V("frames"), V("frameIndex")), "/basis"), V("column")),
            At(G(At(V("frames"), V("frameIndex")), "/measurement/target"), V("targetIndex"))), "frameIndex")), "targetIndex"), "column")
    define("regression-step", ["frames", "coefficients"], L([("weights", weights)],
        {"op":"linear.solve", "matrix":matrix, "right":right, "pivotTolerance":policy["pivotTolerance"]}))
    regress = Fold(C(list(range(policy["fitIterations"]))), C(None), call("regression-step", V("frames"), V("acc")))
    define("regress", ["frames"], regress)
    checks = Map(V("frames"), R(source=G(V("frame"), "/source"), phone=G(V("frame"), "/phone"),
        residual=call("residual", V("frame"), V("coefficients")), confidence=G(V("frame"), "/confidence")), "frame")
    define("checks", ["frames", "coefficients"], checks)
    rms = L([("errors", Map(V("checks"), G(V("item"), "/residual")))], A("sqrt", A("div", call("dot", V("errors"), V("errors")), Len(V("errors")))))
    define("rms", ["checks"], rms)
    fit = Filter(V("frames"), Q("eq", G(V("item"), "/partition"), C("fit")))
    heldout = Filter(V("frames"), Q("eq", G(V("item"), "/partition"), C("heldout")))
    groups = lambda rows: {"op":"unique", "value":Map(rows, G(V("item"), "/group"))}
    adequate = Both(Q("ge", Len(V("fit")), C(policy["minimumFitFrames"])), Q("ge", Len(V("heldout")), C(policy["minimumHeldoutFrames"])),
        Q("ge", Len(groups(V("fit"))), C(policy["minimumFitGroups"])), Q("ge", Len(groups(V("heldout"))), C(policy["minimumHeldoutGroups"])))
    calibrated = L([("coefficients", call("regress", V("fit"))), ("fitChecks", call("checks", V("fit"), V("coefficients"))),
        ("heldoutChecks", call("checks", V("heldout"), V("coefficients"))), ("fitRms", call("rms", V("fitChecks"))), ("heldoutRms", call("rms", V("heldoutChecks")))],
        R(state=T(Both(Q("le", V("fitRms"), C(policy["maximumFitRms"])), Q("le", V("heldoutRms"), C(policy["maximumHeldoutRms"]))),
                C("fitted-unaccepted-regime"), C("unsupported-acoustic-fit")),
            register=V("register"), coefficients=V("coefficients"), fitChecks=V("fitChecks"), heldoutChecks=V("heldoutChecks"), fitRms=V("fitRms"), heldoutRms=V("heldoutRms"),
            fitGroups=groups(V("fit")), heldoutGroups=groups(V("heldout")),
            support=Map(V("fit"), R(control=G(V("item"), "/control"), coordinates=G(V("item"), "/coordinates"), phone=G(V("item"), "/phone"),
                source=G(V("item"), "/source"))), independentlyAccepted=C(False)))
    define("fit-register", ["frames", "register"], L([("fit", fit), ("heldout", heldout)], T(adequate, calibrated,
        R(state=C("missing-independent-aligned-evidence"), register=V("register"), fitFrames=Len(V("fit")), heldoutFrames=Len(V("heldout")),
            fitGroups=groups(V("fit")), heldoutGroups=groups(V("heldout")), independentlyAccepted=C(False)))))
    return functions


def compile_vocal_acquisition(namespace, profile_id, policy, *, decode_operation, resample_operation, encode_operation, nasal_decode_operation=None):
    """The constructing E09 reads actual recordings and fits a new owned model."""
    from .owned.production_native import resource_functions
    policy = acquisition_policy(policy)
    functions = {**resource_functions(), **fitting_functions(policy)}
    define, call, total = _math(functions, "vocal")
    invoke = lambda operation, inputs: G({"op":"native.invoke", "request":R(operation=C(operation), revision=C("self"), inputs=inputs)}, "/result")
    nasal_fit=R(state=C("unavailable-no-authorized-independent-nasal-probe-profile"),branch=C(None))
    if "nasalBranchAcquisition" in policy:
        if nasal_decode_operation is None:
            fail("unavailable_nasal_calibration","An exact original probe decoder must be promoted with the owned calibration profile")
        from .knowledge_vocal_nasal import nasal_intake
        functions["vocal.nasal-probe"],nasal_fit=nasal_intake(policy["nasalBranchAcquisition"],nasal_decode_operation,invoke,G)
        speakers={"op":"unique","value":Map(I("/recordings"),G(V("item"),"/attribution/speaker"))}
        nasal_fit=T(Q("eq",Len(speakers),C(1)),nasal_fit,
            R(state=C("unavailable-independent-nasal-fit-for-mixed-performer-oral-identity"),branch=C(None)))
    floor = lambda value: G({"op":"rational", "value":A("floor", value)}, "/numerator")
    n, hop, rate = policy["frameSamples"], policy["hopSamples"], policy["sampleRate"]
    integer_value = lambda value: G({"op":"match", "value":value, "pattern":{"$var":"integer", "$type":"integer"}}, "/matched")
    raw_clip = Map(Range(G(V("recording"), "/sampleInterval/0"), G(V("recording"), "/sampleInterval/1")),
        At(G(V("decoded"), "/audio/values"), Z("add", Z("mul", G(V("recording"), "/channel"), G(V("decoded"), "/audio/shape/2")), V("sampleIndex"))), "sampleIndex")
    clip = R(shape=List(C(1), C(1), Z("sub", G(V("recording"), "/sampleInterval/1"), G(V("recording"), "/sampleInterval/0"))), values=raw_clip)
    resampled = T(Q("eq", G(V("decoded"), "/sampleRate"), C(rate)), V("clip"), G(invoke(resample_operation,
        R(signal=V("clip"), sourceRate=G(V("decoded"), "/sampleRate"), sampleRate=C(rate))), "/signal"))
    time = lambda sample: floor(A("div", A("mul", A("sub", sample, G(V("recording"), "/sampleInterval/0")), C(rate)), G(V("decoded"), "/sampleRate")))
    unit_source = G(V("recording"), "/alignment/units")
    unit = At(V("units"), V("unitIndex"))
    count = Z("div", Z("add", Z("sub", V("end"), V("start")), C(hop-1)), C(hop))
    sample = Z("add", V("start"), Z("mul", V("frameIndex"), C(hop)))
    start = floor(A("max", C(0), A("min", A("sub", V("sample"), C(n//2)), A("sub", G(V("signal"), "/shape/2"), C(n)))))
    samples = Map(Range(V("windowStart"), Z("add", V("windowStart"), C(n))), At(G(V("signal"), "/values"), V("sampleIndex")), "sampleIndex")
    source_duration=lambda unit:A("div",A("sub",G(unit,"/endSample"),G(unit,"/startSample")),G(V("decoded"),"/sampleRate"))
    original_sample=Z("add",G(V("recording"),"/sampleInterval/0"),floor(A("div",A("mul",V("sample"),G(V("decoded"),"/sampleRate")),C(rate))))
    control = R(features=G(V("unit"), "/features"),
        previousFeatures=T(Q("gt",V("unitIndex"),C(0)),G(At(V("units"),Z("sub",V("unitIndex"),C(1))),"/features"),
            G(V("recording"),"/alignment/previousFeatures",T(Q("eq",G(V("unit"),"/startSample"),C(0)),C([]),C(None)))),
        nextFeatures=T(Q("lt",Z("add",V("unitIndex"),C(1)),Len(V("units"))),G(At(V("units"),Z("add",V("unitIndex"),C(1))),"/features"),
            G(V("recording"),"/alignment/nextFeatures",T(Q("eq",G(V("unit"),"/endSample"),G(V("decoded"),"/audio/shape/2")),C([]),C(None)))),
        phase=A("div", A("sub", V("sample"), V("start")), A("sub", V("end"), V("start"))),
        frequencyHz=G(V("measurement"), "/frequencyHz"), voiced=G(V("measurement"), "/voiced"), effort=G(V("unit"), "/effort"),
        language=G(V("unit"),"/language"),stress=G(V("unit"),"/stress",C(None)),durationSeconds=source_duration(V("unit")),
        previousDurationSeconds=T(Q("gt",V("unitIndex"),C(0)),source_duration(At(V("units"),Z("sub",V("unitIndex"),C(1)))),
            G(V("recording"),"/alignment/previousDurationSeconds",T(Q("eq",G(V("unit"),"/startSample"),C(0)),C(0.),C(None)))),
        nextDurationSeconds=T(Q("lt",Z("add",V("unitIndex"),C(1)),Len(V("units"))),source_duration(At(V("units"),Z("add",V("unitIndex"),C(1)))),
            G(V("recording"),"/alignment/nextDurationSeconds",T(Q("eq",G(V("unit"),"/endSample"),G(V("decoded"),"/audio/shape/2")),C(0.),C(None)))),
        timeSinceOnsetSeconds=A("div",A("sub",V("sample"),V("start")),C(rate)),
        timeToOffsetSeconds=A("div",A("sub",V("end"),V("sample")),C(rate)),
        gestures=call("gesture-values",G(V("recording"),"/alignment/articulatoryTrajectory",C(None)),original_sample,G(V("decoded"),"/sampleRate")))
    source = R(root=G(V("recording"), "/sourceRoot"), sha256=G(V("recording"), "/sha256"), interval=G(V("recording"), "/sampleInterval"),
        sourceSampleRate=G(V("decoded"), "/sampleRate"), analysisSampleRate=C(rate), analysisSample=V("sample"), windowStart=V("windowStart"), windowSamples=C(n),
        alignmentUnit=V("unitIndex"), evidence=G(V("recording"), "/evidence"), provenance=G(V("recording"), "/provenance"))
    measured = L([("measurement", call("measure", V("samples"))), ("control", control), ("basis", call("basis", V("control"))),
        ("coordinates", call("coordinates", V("control")))], R(measurement=V("measurement"), control=V("control"), basis=V("basis"), coordinates=V("coordinates"),
        confidence=G(V("unit"), "/confidence"), phone=R(symbol=G(V("unit"), "/symbol"), language=G(V("unit"), "/language")),
        register=G(V("unit"), "/register"), source=source, group=G(V("recording"), "/provenance/work_group"), partition=G(V("recording"), "/partition")))
    measured = Require(Both(Q("ge", G(V("unit"), "/confidence"), C(policy["minimumAlignmentConfidence"])),
        Q("in",G(V("unit"),"/register"),C(policy["registers"])),Q("ge",G(V("unit"),"/effort"),C(0.0)),Q("le",G(V("unit"),"/effort"),C(1.0))),
        measured, "vocal-phone-alignment-or-register-remains-unsupported")
    frames = Map(Range(C(0), V("frameCount")), L([("sample", sample), ("windowStart", start), ("samples", samples)],
        R(source=source, result={"op":"attempt", "value":measured})), "frameIndex")
    units = Map(Range(C(0), Len(V("units"))), L([("unit", unit), ("start", time(G(V("unit"), "/startSample"))), ("end", time(G(V("unit"), "/endSample"))),
        ("frameCount", count)], Require(Both(Q("ge", V("start"), C(0)), Q("gt", V("end"), V("start")), Q("le", V("end"), G(V("signal"), "/shape/2")),
            Q("le", V("frameCount"), C(policy["maximumFrames"])),
            Q("ge", G(V("unit"), "/confidence"), C(0.0)), Q("le", G(V("unit"), "/confidence"), C(1.0))), frames,
            "actual-vocal-unit-clock-register-and-bounded-frame-domain")), "unitIndex")
    peak = Fold(G(V("signal"), "/values"), C(1.0), A("max", V("acc"), A("abs", V("item"))))
    normalized = Merge(V("signal"), R(values=Map(G(V("signal"), "/values"), A("div", V("item"), V("peak")))))
    sample_output = L([("peak", peak), ("encoded", invoke(encode_operation, R(media=normalized)))], R(name=G(V("recording"), "/name"),
        bytes=G(V("encoded"), "/bytes"), mime=G(V("encoded"), "/mime"), sha256=G(V("encoded"), "/sha256"),
        evidence=G(V("recording"), "/evidence"), attribution=G(V("recording"), "/attribution"), source=R(root=G(V("recording"), "/sourceRoot"),
            sha256=G(V("recording"), "/sha256"), interval=G(V("recording"), "/sampleInterval"), sampleRate=G(V("decoded"), "/sampleRate")),
        derivation=R(kind=C("authorized-attributed-recording-window"), playbackGain=A("div", C(1.0), V("peak")), outputSampleRate=C(rate),
            alignment=G(V("recording"), "/alignment"), provenance=G(V("recording"), "/provenance"), originalBytesChanged=C(False))))
    recording_body = L([("read", Call("read_resource", G(V("recording"), "/resource")))], Require(Both(
        Q("eq", G(V("read"), "/metadata/sha256"), G(V("recording"), "/sha256")),
        Q("le", G(V("read"), "/metadata/size"), C(policy["maximumSourceBytes"])),
        Q("eq", G(V("recording"), "/alignment/schema"), C("asterion.aligned-vocal-evidence/1")),
        Q("eq", G(V("recording"), "/alignment/sourceSha256"), G(V("recording"), "/sha256")),
        Q("eq", G(V("recording"), "/attribution/canonicalIdentity"), I("/canonicalIdentity")),
        Q("in", G(V("recording"), "/attribution/status"), C(["supported", "inferred"])),
        Q("ne", G(V("recording"), "/attribution/speaker", C(None)), C(None)), Q("ne", G(V("recording"), "/attribution/releaseScope", C(None)), C(None)),
        Q("ne", G(V("recording"), "/provenance/source_group", C(None)), C(None)), Q("ne", G(V("recording"), "/provenance/work_group", C(None)), C(None)),
        Q("in", G(V("recording"), "/partition"), C(["fit","heldout"]))), L([
            ("decoded", invoke(decode_operation, R(bytes=G(V("read"), "/bytes"), track=G(V("recording"), "/alignment/track", C(None)))))],
        Require(Both(Q("eq", G(V("decoded"), "/sampleRate"), G(V("recording"), "/alignment/sampleRate")),
            integer_value(G(V("recording"), "/channel")), integer_value(G(V("recording"), "/sampleInterval/0")), integer_value(G(V("recording"), "/sampleInterval/1")),
            Q("eq", G(V("decoded"), "/audio/shape/0"), C(1)), Q("ge", G(V("recording"), "/channel"), C(0)), Q("lt", G(V("recording"), "/channel"), G(V("decoded"), "/audio/shape/1")),
            Q("ge", G(V("recording"), "/sampleInterval/0"), C(0)), Q("gt", G(V("recording"), "/sampleInterval/1"), G(V("recording"), "/sampleInterval/0")),
            Q("le", G(V("recording"), "/sampleInterval/1"), G(V("decoded"), "/audio/shape/2"))), L([
                ("clip", clip), ("signal", resampled), ("units", unit_source)],
                Require(Q("eq", Len(Filter(Range(C(0), Len(V("units"))), Both(
                    integer_value(G(At(V("units"), V("index")), "/startSample")), integer_value(G(At(V("units"), V("index")), "/endSample")),
                    Q("ge", G(At(V("units"), V("index")), "/startSample"), T(Q("eq", V("index"), C(0)), G(V("recording"), "/sampleInterval/0"),
                        G(At(V("units"), Z("sub", V("index"), C(1))), "/endSample"))),
                    Q("gt", G(At(V("units"), V("index")), "/endSample"), G(At(V("units"), V("index")), "/startSample")),
                    Q("le", G(At(V("units"), V("index")), "/endSample"), G(V("recording"), "/sampleInterval/1"))), "index")), Len(V("units"))), L([
                    ("frames", T(Q("ge", G(V("signal"), "/shape/2"), C(n)), Fold(units, C([]), Concat(V("acc"), V("item"))), C([])))],
                    Require(Q("le", Len(V("frames")), C(policy["maximumFrames"])), R(frames=V("frames"), sample=sample_output),
                        "complete-vocal-recording-needs-larger-frame-grant")), "actual-complete-aligned-vocal-recording")),
            "source-recording-clock-and-channel-selection")), "actual-attributed-source-recording-and-alignment"))
    define("recording", ["recording"], recording_body)
    group_conflicts = Filter(I("/recordings"), Q("gt", Len(Filter(I("/recordings"), Both(
        Either(Q("eq", G(V("left"), "/sha256"), G(V("right"), "/sha256")), Q("eq", G(V("left"), "/provenance/work_group"), G(V("right"), "/provenance/work_group")),
            Q("eq", G(V("left"), "/provenance/source_group"), G(V("right"), "/provenance/source_group"))),
        Q("ne", G(V("left"), "/partition"), G(V("right"), "/partition"))), "right")), C(0)), "left")
    current = {"op":"native.query", "request":R(operation=C("get"), kind=C("objects"), id=C(profile_id), revision=C("self"), limit=C(1))}
    processed = Map(I("/recordings"), call("recording", V("item")))
    measured_rows = Fold(V("processed"), C([]), Concat(V("acc"), G(V("item"), "/frames")))
    supported = Map(Filter(V("measured"), G(V("item"), "/result/accepted")), G(V("item"), "/result/value"))
    regimes = Map(C(policy["registers"]), call("fit-register", Filter(V("supported"), Q("eq", G(V("item"), "/register"), V("register"))), V("register")), "register")
    model = R(schema=C("asterion.vocal-native-identity/1"), canonicalIdentity=I("/canonicalIdentity"), policy=C(policy), nasalFit=V("nasalFit"),
        regimes=Filter(V("regimes"), Q("eq", G(V("item"), "/state"), C("fitted-unaccepted-regime"))),
        acquisition=R(sourceRevision=G(V("current"), "/revision"), evidence={"op":"unique", "value":Fold(I("/recordings"), C([]), Concat(V("acc"), G(V("item"), "/evidence")))},
            method=C("actual-acoustic-prediction-and-constrained-native-control-spline-fit"), independentIdentityAccepted=C(False)),
        physicalScope=R(absoluteAreaScale=C("unidentified-from-acoustic-area-ratios"), anatomy=C("equivalent-acoustic-tube-not-canonical-anatomy"),
            sectionLengths=C([policy["propagationSpeed"]/(2*rate)]*(policy["predictionOrder"]+1)), sectionLengthUnit=C("m"), areaUnit=C("cm2"),
            boundaryAndLossState=C("declared-realization-priors-require-independent-acoustic-verification")))
    coverage = R(state=C("measured-scoped-regimes"), regimes=V("regimes"), frames=Len(V("measured")), supportedFrames=Len(V("supported")),
        nasalBranch=R(state=G(V("nasalFit"),"/state"),analysis=G(V("nasalFit"),"/analysis",C(None)),canonicalAnatomy=C(False)),
        unsupported=Filter(V("measured"), {"op":"not", "value":G(V("item"), "/result/accepted")}),
        phoneAttribution=C("retained-inferred-alignment-not-independent-canonical-truth"), independentVocalAcceptance=C("required"))
    body = L([("current", current)], Require(Both(Q("eq", Len(G(V("current"), "/records")), C(1)),
        Q("le", Len(I("/recordings")), C(policy["maximumRecordings"])), Q("eq", Len(group_conflicts), C(0))), L([
            ("processed", processed), ("measured", measured_rows), ("supported", supported), ("regimes", regimes), ("nasalFit",nasal_fit),
            ("model", model), ("coverage", coverage)], R(identityModel=T(Q("gt", Len(G(V("model"), "/regimes")), C(0)), V("model"), C(None)),
                samples=Map(V("processed"), G(V("item"), "/sample")), measurements=V("measured"), coverage=V("coverage"),
                uncertainty=List(R(scope=C("vocal-identity-acquisition"), missingRegimes=Map(Filter(V("regimes"), Q("ne", G(V("item"), "/state"), C("fitted-unaccepted-regime"))), G(V("item"), "/register")),
                    alignment=C("inferred-requires-independent-verification"), physicalScale=C("not-identifiable-from-recordings-alone"),
                    nasalBranch=G(V("nasalFit"),"/state"),
                    independentIdentityAndIntelligibilityAcceptance=C("required"))),
                state=T(Q("gt", Len(G(V("model"), "/regimes")), C(0)), C("fitted-unaccepted-native-identity"), C("missing-suitable-independent-vocal-evidence")),
                sourceRevision=G(V("current"), "/revision"), canonicalWrite=C(False), acquisitionPerformed=Q("gt", Len(V("supported")), C(0)))),
        "actual-vocal-acquisition-source-pin-work-partitions-and-resource-domain"))
    return Program(body, functions)


def compile_vocal_identity(model, *, fallback_operation=None, fitted_reference=None):
    """Exercise the acquired Character's own articulatory control laws.

    All trajectories live in task state. They preserve the caller's exact
    performance clock, use each actual phone's features and its neighbours,
    and interpolate native tract/source states through E06's existing physical
    realization. A clipped receiver does not acquire or adapt this model.
    """
    if fitted_reference is None and (model.get("schema") != "asterion.vocal-native-identity/1" or not model.get("canonicalIdentity") or not model.get("regimes")):
        fail("unacquired_vocal_identity", "Character realization needs actual acquired native coefficients")
    if fitted_reference is not None and (not isinstance(fitted_reference,str) or not fitted_reference or fallback_operation is not None):
        fail("unbound_vocal_identity","A portable identity law must bind one exact actual fitted model")
    policy = acquisition_policy(model["policy"])
    functions = fitting_functions(policy)
    define, call, total = _math(functions, "vocal")
    sections, harmonics = policy["predictionOrder"]+1, policy["harmonics"]
    columns = sections+harmonics+3
    for regime in model.get("regimes", ()):
        if regime.get("state") != "fitted-unaccepted-regime" or regime.get("register") not in policy["registers"] or not regime.get("support"):
            fail("unacquired_vocal_identity", "A voice regime lacks actual fitted control support")
        coefficients = regime["coefficients"]
        if len(coefficients) != len(policy["terms"]) or any(len(row) != columns for row in coefficients) or any(not math.isfinite(float(value)) for row in coefficients for value in row):
            fail("invalid_vocal_identity", "Native voice coefficients do not match their actual spline and physical target dimensions")
    if fitted_reference is None and len({item["register"] for item in model["regimes"]}) != len(model["regimes"]):
        fail("conflicting_vocal_identity", "A fitted voice cannot silently override another acquired register")
    lengths = model.get("physicalScope", {}).get("sectionLengths")
    if fitted_reference is None and (not isinstance(lengths,list) or len(lengths) != sections or any(finite(value)<=0 for value in lengths)):
        fail("invalid_vocal_identity", "Native vocal realization needs actual positive owned section lengths")
    # This is the same actual source/filter law, bound by the neutral compiler
    # to the authenticated fitter's coefficients. No dummy voice or generated
    # parameter template is used to stand in for observed identity knowledge.
    model_value=G(C({"nativeFit":fitted_reference}),"/identityModel") if fitted_reference else C(model)
    regimes_value=G(model_value,"/regimes")
    registers_value=Map(regimes_value,G(V("item"),"/register"))
    series = V("series")
    before = Filter(series, Q("le", G(V("item"), "/sample"), V("sample")))
    after = Filter(series, Q("gt", G(V("item"), "/sample"), V("sample")))
    linear = L([("a", T(Q("gt", Len(V("before")), C(0)), At(V("before"), Z("sub", Len(V("before")), C(1))), At(V("series"),C(0)))), ("b", T(Q("gt", Len(V("after")), C(0)), At(V("after"), C(0)), V("a"))),
        ("weight", T(Q("eq", G(V("a"), "/sample"), G(V("b"), "/sample")), C(0.0),
            A("max",C(0.0),A("div", A("sub", V("sample"), G(V("a"), "/sample")), A("sub", G(V("b"), "/sample"), G(V("a"), "/sample"))))))],
        T(V("interpolate"), A("add", A("mul", At(V("a"), V("key")), A("sub", C(1.0), V("weight"))), A("mul", At(V("b"), V("key")), V("weight"))), At(V("a"), V("key"))))
    define("series", ["series", "sample", "key", "interpolate"], L([("before", before), ("after", after)],
        Require(Q("gt", Len(V("series")), C(0)), linear, "actual-vocal-performance-control-clock")))
    distance = A("sqrt", total(List(*[A("pow", A("div", A("sub", At(V("coordinates"), C(name)), At(G(V("support"), "/coordinates"), C(name))),
        C(axis["knots"][-4]-axis["knots"][3])), C(2)) for name, axis in policy["axes"].items()])))
    closest = Fold(G(V("regime"), "/support"), C(None), L([("distance", distance)], T(Either(Q("eq", V("acc"), C(None)),
        Q("lt", V("distance"), G(V("acc"), "/distance", C(float("1e300"))))), R(distance=V("distance"), source=G(V("support"), "/source")), V("acc"))), "support")
    prediction = call("predict", G(V("regime"), "/coefficients"), call("basis", V("control")))
    areas = Map(C(list(range(sections))), A("exp", At(V("prediction"), V("index"))), "index")
    pulse = Map(C(list(range(harmonics))), At(V("prediction"), Z("add", C(sections), V("index"))), "index")
    amplitude = A("exp", At(V("prediction"), C(sections+harmonics)))
    noise = A("exp", At(V("prediction"), C(sections+harmonics+1)))
    voiced = A("div", C(1.0), A("add", C(1.0), A("exp", A("neg", A("min", C(700.0), A("max", C(-700.0), At(V("prediction"), C(sections+harmonics+2))))))))
    # Pinned role windows route the acquired broadband power rather than
    # manufacturing separately identified energy from unmeasured anatomy.
    # Where multiple routes apply, normalize their combined power to the
    # actual fitted source envelope. Preserve any unallocated broad residual.
    routing = policy.get("noiseRoutes", [])
    control_features=G(V("control"),"/features")
    phase=G(V("control"),"/phase")
    def route_weight(route):
        a,b = route["startPhase"],route["endPhase"]
        z=A("div",A("sub",phase,C(a)),C(b-a))
        window=A("pow",A("sub",C(1.0),z),C(2.0)) if route["kind"]=="release" else A("mul",C(4.0),z,A("sub",C(1.0),z))
        applicable=Both(V("active"),Q("ge",phase,C(a)),Q("lt",phase,C(b)),*[Q("in",C(feature),control_features) for feature in route["requiredFeatures"]])
        return T(applicable,A("mul",C(route["powerShare"]),window),C(0.0))
    excitation_total = total(V("noiseWeights"))
    noise_sources = List(*[R(id=C(route["id"]),kind=C(route["kind"]),location=C(route["location"]),
        amplitude=A("mul",V("noise"),A("sqrt",A("div",At(V("noiseWeights"),C(i)),A("max",C(1.0),V("noiseTotal"))))))
        for i,route in enumerate(routing)])
    legacy_noise = T(V("active"),A("mul",V("noise"),A("sqrt",A("max",C(0.0),A("sub",C(1.0),V("noiseTotal"))))),C(0.0))
    physical = R(sample=V("sample"), areas=V("areas"), frequencyHz=G(V("control"), "/frequencyHz"), voiced=T(V("active"), V("voiced"), C(0.0)),
        glottal=R(amplitude=T(V("active"), V("amplitude"), C(0.0)), openQuotient=C(policy["openQuotient"]), pulseShape=V("pulse"), spectralTilt=C(0.0)),
        noise=R(amplitude=legacy_noise, location=C(sections-1)), noiseSources=noise_sources, loss=C([policy["retention"]]*sections),
        lipReflection=C(policy["lipReflection"]), glottalReflection=C(policy["glottalReflection"]),
        nativeScope=R(register=V("register"), nearestAcquiredControl=V("closest"), inferredPhoneticGeneralization=C(True), canonicalMutation=C(False)))
    measured_state = L([("coordinates", call("coordinates", V("control"))), ("closest", closest), ("prediction", prediction),
        ("areas", areas), ("pulse", pulse), ("amplitude", amplitude), ("noise", noise), ("voiced", voiced),
        ("noiseWeights", List(*[route_weight(r) for r in routing])), ("noiseTotal", excitation_total if routing else C(0.0))],
        Require(Both(Q("le", G(V("closest"), "/distance"), C(policy["maximumControlDistance"])),
            Q("eq", Len(Filter(V("areas"), Both(Q("ge", V("item"), C(policy["minimumArea"])), Q("le", V("item"), C(policy["maximumArea"]))))), C(sections)),
            Q("eq", Len(Filter(V("pulse"), Q("le", A("abs", V("item")), C(policy["maximumHarmonicCoefficient"])))), C(harmonics)),
            Q("le", V("amplitude"), C(policy["maximumSourceGain"])), Q("le", V("noise"), C(policy["maximumNoiseGain"]))), physical,
            "requested-vocal-regime-is-outside-actual-acquired-identity-support"))
    unit_indices = Range(C(0), Len(G(V("performance"), "/units")))
    active = Filter(unit_indices, Both(Q("le", G(At(G(V("performance"), "/units"), V("index")), "/startSample"), V("sample")),
        Q("gt", G(At(G(V("performance"), "/units"), V("index")), "/endSample"), V("sample"))), "index")
    previous = Filter(unit_indices, Q("le", G(At(G(V("performance"), "/units"), V("index")), "/startSample"), V("sample")), "index")
    selected = T(Q("eq", Len(V("activeUnits")), C(1)), At(V("activeUnits"), C(0)),
        T(Q("gt", Len(V("previousUnits")), C(0)), At(V("previousUnits"), Z("sub", Len(V("previousUnits")), C(1))), C(0)))
    performance_duration=lambda unit:A("div",A("sub",G(unit,"/endSample"),G(unit,"/startSample")),G(V("performance"),"/sampleRate"))
    control = R(features=G(V("unit"), "/features"),
        previousFeatures=T(Q("gt",V("unitIndex"),C(0)),G(At(G(V("performance"),"/units"),Z("sub",V("unitIndex"),C(1))),"/features"),C([])),
        nextFeatures=T(Q("lt",Z("add",V("unitIndex"),C(1)),Len(G(V("performance"),"/units"))),G(At(G(V("performance"),"/units"),Z("add",V("unitIndex"),C(1))),"/features"),C([])),
        phase=A("min", C(1.0), A("max", C(0.0), A("div", A("sub", V("sample"), G(V("unit"), "/startSample")), A("sub", G(V("unit"), "/endSample"), G(V("unit"), "/startSample"))))),
        frequencyHz=call("series", G(V("performance"), "/pitch"), V("sample"), C("valueHz"), C(True)),
        effort=call("series", G(V("performance"), "/effort"), V("sample"), C("value"), C(True)),
        voiced=call("series", G(V("performance"), "/voicing"), V("sample"), C("value"), C(True)),
        language=G(V("unit"),"/language"),stress=G(V("unit"),"/stress",C(None)),durationSeconds=performance_duration(V("unit")),
        previousDurationSeconds=T(Q("gt",V("unitIndex"),C(0)),performance_duration(At(G(V("performance"),"/units"),Z("sub",V("unitIndex"),C(1)))),C(0.)),
        nextDurationSeconds=T(Q("lt",Z("add",V("unitIndex"),C(1)),Len(G(V("performance"),"/units"))),performance_duration(At(G(V("performance"),"/units"),Z("add",V("unitIndex"),C(1)))),C(0.)),
        timeSinceOnsetSeconds=A("div",A("max",C(0.),A("sub",V("sample"),G(V("unit"),"/startSample"))),G(V("performance"),"/sampleRate")),
        timeToOffsetSeconds=A("div",A("max",C(0.),A("sub",G(V("unit"),"/endSample"),V("sample"))),G(V("performance"),"/sampleRate")),
        gestures=call("gesture-values",G(V("performance"),"/articulatoryTrajectory",C(None)),V("sample"),G(V("performance"),"/sampleRate")))
    frame = L([("activeUnits", active), ("previousUnits", previous), ("unitIndex", selected), ("unit", At(G(V("performance"), "/units"), V("unitIndex"))),
        ("active", Q("eq", Len(V("activeUnits")), C(1))), ("control", control),
        ("register", call("series", G(V("performance"), "/register"), V("sample"), C("value"), C(False))),
        ("regimes", Filter(regimes_value, Q("eq", G(V("item"), "/register"), V("register"))))],
        Require(Q("eq", Len(V("regimes")), C(1)), L([("regime", At(V("regimes"), C(0)))], measured_state), "requested-vocal-register-has-no-owned-acquired-model"))
    define("identity-frame", ["performance", "sample"], frame)
    rate = G(I("/performance"), "/sampleRate")
    samples = G(I("/performance"), "/sampleCount")
    floor = lambda value: G({"op":"rational", "value":A("floor", value)}, "/numerator")
    step = Z("add", C(0), floor(A("max", C(1), A("div", A("mul", C(policy["hopSamples"]), rate), C(policy["sampleRate"])))))
    regular = Map(Range(C(0), Z("div", Z("add", samples, Z("sub", V("step"), C(1))), V("step"))), Z("mul", V("index"), V("step")), "index")
    boundaries = Fold(G(I("/performance"), "/units"), List(C(0), Z("sub", samples, C(1))), Concat(V("acc"), List(G(V("item"), "/startSample"), Z("sub", G(V("item"), "/endSample"), C(1)))))
    controls = Fold(C(["pitch", "voicing", "effort", "register"]), C([]), Concat(V("acc"), Map(G(I("/performance"), Concat(C("/"), V("name"))), G(V("item"), "/sample"))), "name")
    gesture_times=Map(G(I("/performance"),"/articulatoryTrajectory/frames",C([])),G(V("item"),"/sample"))
    frame_times = {"op":"sort", "order":"numeric", "value":{"op":"unique", "value":Concat(V("regular"), boundaries, controls,gesture_times)}}
    unit_valid = Both(Q("ge", G(V("unit"), "/startSample"), C(0)), Q("gt", G(V("unit"), "/endSample"), G(V("unit"), "/startSample")), Q("le", G(V("unit"), "/endSample"), samples))
    integer_value = lambda value: G({"op":"match", "value":value, "pattern":{"$var":"integer", "$type":"integer"}}, "/matched")
    unit_valid = Both(unit_valid, integer_value(G(V("unit"), "/startSample")), integer_value(G(V("unit"), "/endSample")))
    series_clocks = []
    for name in ("pitch","voicing","effort","register"):
        source = G(I("/performance"), "/"+name)
        point = At(source, V("index"))
        value = G(point, "/valueHz" if name=="pitch" else "/value")
        domain = Both(Q("gt", value, C(0.0)), Q("lt", value, A("div", rate, C(2)))) if name=="pitch" else \
            Both(Q("ge", value, C(0.0)), Q("le", value, C(1.0))) if name in ("effort","voicing") else \
            G({"op":"match", "value":value, "pattern":{"$var":"register", "$type":"string"}}, "/matched")
        ordered = Both(integer_value(G(point,"/sample")), Q("ge", G(point,"/sample"),C(0)), Q("lt", G(point,"/sample"),samples), domain,
            T(Q("eq",V("index"),C(0)), C(True),
                Q("lt",G(At(source,Z("sub",V("index"),C(1))),"/sample"),G(point,"/sample"))))
        series_clocks.append(Both(Q("gt",Len(source),C(0)), Q("eq",Len(Filter(Range(C(0),Len(source)),ordered,"index")),Len(source))))
    clock_valid = Both(Q("ge", samples, C(2)), Q("gt", rate, C(0)), Q("gt", Len(G(I("/performance"), "/units")), C(0)),
        integer_value(samples),integer_value(rate),*series_clocks,
        Q("eq", Len(Filter(G(I("/performance"), "/units"), unit_valid, "unit")), Len(G(I("/performance"), "/units"))),
        Q("eq", Len(Filter(Range(C(1), Len(G(I("/performance"), "/units"))), Q("le",
            G(At(G(I("/performance"), "/units"), Z("sub", V("index"), C(1))), "/endSample"), G(At(G(I("/performance"), "/units"), V("index")), "/startSample")), "index")), Z("sub", Len(G(I("/performance"), "/units")), C(1))))
    result = L([("step", step), ("regular", regular), ("times", frame_times)], Require(Q("le", Len(V("times")), C(policy["maximumPerformanceFrames"])),
        R(vocalState=R(mode=C("articulatory-source-filter"), sampleRate=rate, sampleCount=samples,
            clock=R(sampleRate=rate, sampleCount=samples, timeUnit=C("s")), sectionCount=C(sections),
            sectionLengths=G(model_value,"/physicalScope/sectionLengths"), sectionLengthUnit=C("m"), areaUnit=C("cm2"), propagationSpeed=C(policy["propagationSpeed"]),
            frames=Map(V("times"), call("identity-frame", I("/performance"), V("sample")), "sample"),
            identity=R(canonicalIdentity=G(model_value,"/canonicalIdentity"), acquisition=G(model_value,"/acquisition")),
            coverage=R(state=C("scoped-native-control-interpolation"), knownRegisters=registers_value,
                independentVocalAcceptance=C("required"), physicalScope=G(model_value,"/physicalScope")),
            uncertainty=C([{"scope":"native-vocal-identity","acousticRealization":"equivalent-identified-model","independentVocalAcceptance":"required"}]),
            canonicalMutation=C(False), receiverAdaptation=C(False))),
        "actual-vocal-performance-needs-a-larger-explicit-frame-grant"))
    if "nasalBranchAcquisition" in policy:
        from .knowledge_vocal_nasal import nasal_identity_realization
        nasal_functions,nasal_result=nasal_identity_realization(sections,G,G(V("oral"),"/vocalState"),policy["nasalBranchAcquisition"])
        functions.update(nasal_functions)
        result=L([("oral",result),("nasalFit",G(model_value,"/nasalFit",C(None)))],R(vocalState=nasal_result))
    if fallback_operation is not None:
        # A newly acquired register does not erase previously usable native
        # identity. A task wholly outside the new register set is delegated to
        # the actual retained owned mechanism, with its exact original clock.
        matching = Filter(G(I("/performance"), "/register"), Q("in", G(V("item"), "/value"), C([item["register"] for item in model["regimes"]])))
        selected = Q("eq", Len(matching), Len(G(I("/performance"), "/register")))
        fallback = G({"op":"native.invoke", "request":R(operation=C(fallback_operation), revision=C("self"), inputs=R(performance=I("/performance")))}, "/result")
        result = T(selected, result, fallback)
    return Program(Require(clock_valid, result, "actual-complete-Character-vocal-performance-clock"), functions)
