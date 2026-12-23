"""Owned Motion scheduling, native retargeting and nonlinear response laws.

This module emits portable closures. Source frames, physical equations,
correspondences, variation envelopes and closure tolerances remain in the
independent files. No runtime motion repertoire is supplied by the host.
"""
from __future__ import annotations

from copy import deepcopy
import math

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail,
)


MECHANICAL_CYCLE_OUTPUTS = ["initial", "final", "converged", "maximumScaledClosureResidual", "scaledClosureResidual",
    "maximumScaledShootingResidual", "scaledShootingResidual", "trace", "frames", "method", "endpointBlending",
    "empiricalAcceptance", "forceVerification", "continuousVerification"]


def _rational(value, *, scale=None, offset=None, floating=False):
    return {"op": "rational", "value": value, **({"scale": scale} if scale is not None else {}),
        **({"offset": offset} if offset is not None else {}), **({"float": True} if floating else {})}


def _constructed_fraction(numerator, denominator):
    """Reduce an internally constructed integer ratio before strict admission.

    Input rational records still pass through the canonical decoder unchanged.
    Euclid's algorithm requires at most 94 divisions for two uint64 operands;
    the bounded native loop allows 128 and explicitly requires completion.
    """
    n, d = V("fractionNumerator"), V("fractionDenominator")
    state = V("fractionGcd")
    a, b = G(state, "/a"), G(state, "/b")
    gcd = {"op": "iterate", "initial": R(a=n, b=d),
           "condition": Q("ne", b, C(0)),
           "body": R(a=b, b=Z("rem", a, b)), "maximum": C(128),
           "stateName": "fractionGcd", "indexName": "fractionIteration"}
    return L([("fractionNumerator", numerator), ("fractionDenominator", denominator)],
        Require(Both(Q("gt", d, C(0)), Q("eq", Z("rem", d, C(1)), C(0)),
                     Q("eq", Z("rem", n, C(1)), C(0))),
            L([("fractionResult", gcd),
               ("fractionDivisor", Require(G(V("fractionResult"), "/complete"),
                   G(V("fractionResult"), "/state/a"), "native-fraction-Euclidean-completion"))],
                R(numerator=Z("div", n, V("fractionDivisor")),
                  denominator=Z("div", d, V("fractionDivisor")))),
            "internally-constructed-integer-fraction-with-positive-denominator"))


def period_functions(functions):
    """Search exact frame-aligned cycles inside every admitted period interval.

    The first feasible duration is the smallest positive common frame tick in
    the searched domain. Exhaustion retains its actual bounded search status;
    it never silently narrows an interval or changes a fixed native period.
    """
    define = lambda name, parameters, body: functions.update({"motion." + name: {"parameters": parameters, "body": body}})
    rational = _rational(R(numerator=At(V("pair"), C(0)), denominator=At(V("pair"), C(1))))
    define("rational-period", ["pair"], L([("pair", Call("motion.period", V("pair")))], rational))
    define("pair", ["rational"], List(G(V("rational"), "/numerator"), G(V("rational"), "/denominator")))
    define("ratio", ["left", "right"], Require(Q("gt", G(V("right"), "/numerator"), C(0)),
        _rational(V("left"), scale=R(numerator=G(V("right"), "/denominator"), denominator=G(V("right"), "/numerator"))),
        "actual-positive-motion-clock-ratio"))
    floor = Z("div", G(V("value"), "/numerator"), G(V("value"), "/denominator"))
    define("floor-ratio", ["value"], Require(Q("ge", G(V("value"), "/numerator"), C(0)), floor, "nonnegative-native-clock-ratio"))
    define("ceil-ratio", ["value"], Require(Q("ge", G(V("value"), "/numerator"), C(0)),
        Z("add", floor, T(Q("eq", Z("rem", G(V("value"), "/numerator"), G(V("value"), "/denominator")), C(0)), C(0), C(1))),
        "nonnegative-native-clock-ratio"))
    preferred = Call("motion.rational-period", G(V("driver"), "/period"))
    interval = G(V("driver"), "/periodInterval", C(None))
    fixed = L([("ratio", Call("motion.ratio", V("duration"), preferred))],
        R(valid=Both(Q("eq", G(V("ratio"), "/denominator"), C(1)), Q("ge", G(V("ratio"), "/numerator"), C(1))),
            cycles=G(V("ratio"), "/numerator"), period=G(V("driver"), "/period"), admittedInterval=C(None), originalPeriod=G(V("driver"), "/period")))
    variable = L([("interval", Require(Q("eq", Len(interval), C(2)), interval, "actual-two-bound-native-period-interval")), ("lower", Call("motion.rational-period", At(V("interval"), C(0)))),
        ("upper", Call("motion.rational-period", At(V("interval"), C(1)))), ("preferred", preferred)],
        Require(Both(Q("le", V("lower"), V("upper")), Q("ge", V("preferred"), V("lower")), Q("le", V("preferred"), V("upper"))), L([
            ("minimum", Call("motion.ceil-ratio", Call("motion.ratio", V("duration"), V("upper")))),
            ("maximum", Call("motion.floor-ratio", Call("motion.ratio", V("duration"), V("lower")))),
            ("minimum", T(Q("lt", V("minimum"), C(1)), C(1), V("minimum"))),
            ("maximum", T(Q("gt", V("maximum"), V("maximumCycles")), V("maximumCycles"), V("maximum"))),
            ("original", Call("motion.ratio", V("duration"), V("preferred"))),
            ("cycles", T(Both(Q("eq", G(V("original"), "/denominator"), C(1)),
                Q("ge", G(V("original"), "/numerator"), V("minimum")), Q("le", G(V("original"), "/numerator"), V("maximum"))),
                G(V("original"), "/numerator"), V("minimum")))],
            R(valid=Q("le", V("minimum"), V("maximum")), cycles=V("cycles"),
                period=Call("motion.pair", _rational(V("duration"), scale=R(numerator=C(1), denominator=V("cycles")))),
                admittedInterval=V("interval"), originalPeriod=G(V("driver"), "/period"))), "owned-period-variation-has-ordered-bounds-and-contains-source-period"))
    define("period-choice", ["driver", "duration", "maximumCycles"], T(Q("eq", interval, C(None)), fixed, variable))
    fixed_drivers = Filter(V("drivers"), Q("eq", G(V("item"), "/periodInterval", C(None)), C(None)))
    base = Fold(fixed_drivers, List(At(V("rate"), C(1)), At(V("rate"), C(0))), Call("motion.common", V("acc"), G(V("item"), "/period")))
    choices = Map(V("drivers"), L([("choice", Call("motion.period-choice", V("driver"), V("duration"), V("maximumCycles")))],
        Merge(V("driver"), R(period=G(V("choice"), "/period"), periodSelection=V("choice")))), "driver")
    candidate = L([("duration", _rational(V("base"), scale=G(V("state"), "/next"))), ("choices", choices)],
        R(next=Z("add", G(V("state"), "/next"), C(1)), found=Q("eq", Len(Filter(V("choices"), G(V("item"), "/periodSelection/valid"))), Len(V("choices"))),
            duration=V("duration"), choices=V("choices"), searched=Z("add", G(V("state"), "/searched"), C(1))))
    policy = Require(Q("ne", V("policy"), C(None)), V("policy"), "interval-motion-composition-needs-its-owned-finite-search-policy")
    search = L([("policy", policy), ("maximumCycles", G(V("policy"), "/maximumCycles")), ("maximumCandidates", G(V("policy"), "/maximumCandidates"))],
        Require(Both(Q("gt", V("maximumCycles"), C(0)), Q("eq", Z("rem", V("maximumCycles"), C(1)), C(0)),
            Q("gt", V("maximumCandidates"), C(0)), Q("eq", Z("rem", V("maximumCandidates"), C(1)), C(0))),
            {"op": "iterate", "initial": R(next=C(1), found=C(False), duration=C(None), choices=C([]), searched=C(0)),
             "condition": Both({"op": "not", "value": G(V("state"), "/found")}, Q("le", G(V("state"), "/next"), V("maximumTick"))),
             "body": candidate, "maximum": V("maximumCandidates"), "stateName": "state", "indexName": "candidateIndex"},
            "exact-positive-native-period-search-bounds"))
    fixed_candidate = L([("duration", V("base")), ("maximumCycles", C(1)), ("choices", choices)],
        R(state=R(next=C(2), found=Q("ge", V("maximumTick"), C(1)), duration=V("duration"), choices=V("choices"), searched=C(1)), complete=C(True)))
    result = L([("selected", G(V("search"), "/state")), ("found", G(V("selected"), "/found"))],
        R(found=V("found"), period=T(V("found"), Call("motion.pair", G(V("selected"), "/duration")), C(None)),
            drivers=T(V("found"), G(V("selected"), "/choices"), C([])),
            frames=T(V("found"), Call("motion.floor-ratio", _rational(G(V("selected"), "/duration"), scale=Call("motion.rational-period", V("rate")))), C(0)),
            searchedCandidates=G(V("selected"), "/searched"), searchComplete=G(V("search"), "/complete"),
            reason=T(V("found"), C("exact-common-native-cycle"), T(G(V("search"), "/complete"), C("no-cycle-in-declared-duration-and-cycle-count-domain"), C("period-search-work-limit"))),
            frameClock=V("rate"), baseTick=Call("motion.pair", V("base")), maximumTick=V("maximumTick"),
            sourcePolicy=V("policy"), originalDrivers=V("drivers"), sourceAuthorityUnchanged=C(True), empiricalSeamAccepted=C(False)))
    define("schedule", ["drivers", "framesPerSecond", "maximumDuration", "policy"], Require(Q("gt", Len(V("drivers")), C(0)), L([
        ("rate", Call("motion.period", V("framesPerSecond"))), ("base", Call("motion.rational-period", base)),
        ("maximumDuration", _rational(V("maximumDuration"))),
        ("maximumTick", Call("motion.floor-ratio", Call("motion.ratio", V("maximumDuration"), V("base")))),
        ("search", T(Q("eq", Len(fixed_drivers), Len(V("drivers"))), fixed_candidate, search))], result),
        "nonempty-native-motion-period-schedule"))


def validate_contact_isolation(continuous):
    """Keep the exact integer event clock distinct from binary64 geometry depth."""
    impact_work = continuous.get("maximumImpactWorkResidualJoules")
    if impact_work is not None and finite(impact_work) <= 0:
        fail("invalid_motion_dynamics", "An independent impact work gate needs a positive signed joule tolerance")
    permit = continuous.get("allowPolynomialContactDiscovery")
    keys = ("maximumContactPolynomialDegree", "maximumContactIsolationDepth", "maximumContactIsolationCells")
    if permit is not None and type(permit) is not bool:
        fail("invalid_motion_dynamics", "Polynomial contact discovery requires an explicit boolean authority")
    normalize = continuous.get("allowVariableContactNormalization")
    if normalize is not None and (type(normalize) is not bool or normalize and permit is not True):
        fail("invalid_motion_dynamics", "Moving contact normalization requires signed exact polynomial isolation")
    bounded = continuous.get("boundedInwardEventExecution")
    if bounded is not None:
        bounds = {"maximumClockErrorSeconds", "maximumPositionErrorMetres",
                  "maximumVelocityErrorMetresPerSecond", "maximumFlightAccelerationErrorMetresPerSecondSquared"}
        if (permit is not True or not isinstance(bounded, dict) or set(bounded) != bounds | {"schema"}
                or bounded["schema"] != "asterion.native-bounded-inward-event-execution/1"
                or any(finite(bounded[k]) <= 0 for k in bounds)):
            fail("invalid_motion_dynamics", "Bounded physical event execution requires exact isolation and independently calibrated positive error budgets")
    if permit is not True:
        if any(continuous.get(key) is not None for key in keys):
            fail("invalid_motion_dynamics", "Contact isolation limits do not authorize polynomial contact discovery")
        return
    degree, depth, cells = (continuous.get(key) for key in keys)
    degree = 4 if degree is None else degree
    depth = continuous.get("maximumDepth") if depth is None else depth
    cells = continuous.get("maximumIntervals") if cells is None else cells
    if (type(degree) is not int or not 3 <= degree <= 6 or type(depth) is not int or not 1 <= depth <= 63
            or type(cells) is not int or cells < 1):
        fail("invalid_motion_dynamics", "Exact polynomial contact needs its bounded degree, integer clock depth and work grant")


def validate_hybrid_pattern(shooting):
    bounded = shooting.get("allowBoundedInwardEventCycle")
    if bounded is not None and (type(bounded) is not bool or bounded and shooting.get("allowExactHybridCycle") is not True):
        fail("invalid_motion_dynamics", "Bounded inward-event cycles require separate explicit hybrid replay authority")
    value = shooting.get("hybridPattern")
    if value is None:
        return
    if (not isinstance(value, dict) or value.get("schema") != "asterion.native-hybrid-pattern-shooting/1"
            or shooting.get("allowExactHybridCycle") is not True or shooting.get("deriveElasticAffineOrbitSeed") is True
            or any(type(value.get(key)) is not int or value[key] < 1 for key in ("maximumRounds", "maximumProbes"))
            or value.get("maximumProbesPerStage") is not None
            and (type(value["maximumProbesPerStage"]) is not int or value["maximumProbesPerStage"] < 1)
            or not 0 < finite(value.get("initialScaledStep")) <= finite(value.get("maximumScaledDisplacement"))):
        fail("invalid_motion_dynamics", "Hybrid candidate discovery needs actual separately signed phase and work bounds")


def validate_harmonic_phase_seed(shooting):
    value=shooting.get("linearHarmonicSeed")
    if value is None:
        return
    if isinstance(value,dict) and value.get("schema")=="asterion.native-coupled-harmonic-phase-seed/1":
        matrices=("massKilograms","stiffnessNewtonsPerMetre","viscousDampingNewtonSecondsPerMetre")
        expected={"schema",*matrices,"coordinates","meanPositionsMetres","harmonics","maximumCoordinates",
            "maximumTerms","minimumRelativePivot","maximumScaledSeedDisplacement"}
        if (set(value)!=expected or shooting.get("deriveElasticAffineOrbitSeed") is True or shooting.get("hybridPattern") is not None
                or any(type(value[key]) is not int or value[key]<1 for key in ("maximumCoordinates","maximumTerms"))
                or not 0<finite(value["minimumRelativePivot"])<1 or finite(value["maximumScaledSeedDisplacement"])<=0):
            fail("invalid_motion_dynamics","Resolve an exact bounded coupled harmonic preconditioning grant")
        coordinates=value["coordinates"]
        if (not isinstance(coordinates,list) or not 2<=len(coordinates)<=value["maximumCoordinates"]
                or any(type(i) is not int or i<0 for i in coordinates) or len(set(coordinates))!=len(coordinates)):
            fail("invalid_motion_dynamics","A coupled response must preserve its actual original coordinate order")
        n=len(coordinates)
        def vector(row):
            if not isinstance(row,list) or len(row)!=n:
                fail("invalid_motion_dynamics","Actual complete coupled harmonic coefficient vector required")
            return [finite(item) for item in row]
        vector(value["meanPositionsMetres"])
        for key in matrices:
            matrix=value[key]
            if not isinstance(matrix,list) or len(matrix)!=n:
                fail("invalid_motion_dynamics","Actual signed complete coupled response matrix required",field=key)
            numbers=[vector(row) for row in matrix]
            if any(numbers[i][j]!=numbers[j][i] for i in range(n) for j in range(i)):
                fail("invalid_motion_dynamics","Actual symmetric coupled matrix required",field=key)
            if any(numbers[i][i]<0 if key=="viscousDampingNewtonSecondsPerMetre" else numbers[i][i]<=0 for i in range(n)):
                fail("invalid_motion_dynamics","Actual physical coupled coefficient diagonal required",field=key)
        terms=value["harmonics"]
        if not isinstance(terms,list) or not 1<=len(terms)<=value["maximumTerms"]:
            fail("invalid_motion_dynamics","Actual bounded coupled force harmonics are required")
        seen=set()
        for row in terms:
            if (not isinstance(row,dict) or set(row)!={"cyclesPerSourcePeriod","cosineForceNewtons","sineForceNewtons"}
                    or type(row["cyclesPerSourcePeriod"]) is not int or not 1<=row["cyclesPerSourcePeriod"]<=2**53
                    or row["cyclesPerSourcePeriod"] in seen):
                fail("invalid_motion_dynamics","Coupled force harmonics require unique exact clock cycles")
            seen.add(row["cyclesPerSourcePeriod"])
            vector(row["cosineForceNewtons"]);vector(row["sineForceNewtons"])
        return
    fields={"schema","coordinateProfiles","maximumTerms","minimumResponseMagnitudeNewtonsPerMetre","maximumScaledSeedDisplacement"}
    if (not isinstance(value,dict) or set(value)!=fields or value["schema"]!="asterion.native-linear-harmonic-phase-seed/1"
            or shooting.get("deriveElasticAffineOrbitSeed") is True or shooting.get("hybridPattern") is not None
            or type(value["maximumTerms"]) is not int or value["maximumTerms"]<1
            or any(finite(value[key])<=0 for key in ("minimumResponseMagnitudeNewtonsPerMetre","maximumScaledSeedDisplacement"))
            or not isinstance(value["coordinateProfiles"],list) or not value["coordinateProfiles"]):
        fail("invalid_motion_dynamics","Harmonic phase preconditioning needs a separately pinned mechanical seed profile")
    coordinates=set()
    terms=0
    for row in value["coordinateProfiles"]:
        expected={"coordinate","massKilograms","stiffnessNewtonsPerMetre","viscousDampingNewtonSecondsPerMetre","meanPositionMetres","harmonics"}
        if (not isinstance(row,dict) or set(row)!=expected or type(row["coordinate"]) is not int or row["coordinate"]<0
                or row["coordinate"] in coordinates or not isinstance(row["harmonics"],list) or not row["harmonics"]
                or finite(row["massKilograms"])<=0 or finite(row["stiffnessNewtonsPerMetre"])<=0
                or finite(row["viscousDampingNewtonSecondsPerMetre"])<0):
            fail("invalid_motion_dynamics","Resolve an actual positive-mass harmonic coordinate and unique force harmonics")
        coordinates.add(row["coordinate"])
        finite(row["meanPositionMetres"])
        terms+=len(row["harmonics"])
        cycles=set()
        for term in row["harmonics"]:
            if (not isinstance(term,dict) or set(term)!={"cyclesPerSourcePeriod","cosineForceNewtons","sineForceNewtons"}
                    or type(term["cyclesPerSourcePeriod"]) is not int or not 1<=term["cyclesPerSourcePeriod"]<=2**53
                    or term["cyclesPerSourcePeriod"] in cycles):
                fail("invalid_motion_dynamics","Each harmonic needs an exact cycle count and signed force amplitudes")
            cycles.add(term["cyclesPerSourcePeriod"])
            finite(term["cosineForceNewtons"]);finite(term["sineForceNewtons"])
    if terms>value["maximumTerms"]:
        fail("invalid_motion_dynamics","Actual harmonic phase profile exceeds its declared term grant")


def mechanics_program(policy):
    """Retain the Motion file's actual integration and shooting policy."""
    if not isinstance(policy, dict):
        fail("unacquired_motion_dynamics", "Nonlinear native Motion needs its actual numerical policy")
    result = deepcopy(policy)
    for field in ("maximumIterations", "maximumExpressionNodes", "maximumExpressionDepth"):
        if type(result[field]) is not int or result[field] <= 0:
            fail("invalid_motion_dynamics", "Native mechanics has no positive bounded numerical scope", field=field)
    if finite(result["residualTolerance"]) <= 0:
        fail("invalid_motion_dynamics", "Native constraint residual tolerance must be explicitly positive")
    for section, counts, positive in (
            ("shooting", ("maximumIterations", "maximumLineSearch"), ("residualTolerance", "differenceStep", "pivotTolerance")),
            ("forceSolve", ("maximumIterations",), ("residualTolerance", "relaxation"))):
        values = result[section]
        for field in counts:
            if type(values[field]) is not int or values[field] <= 0:
                fail("invalid_motion_dynamics", "Coupled mechanics needs its explicit iteration budget", field=section + "." + field)
        for field in positive:
            if finite(values[field]) <= 0:
                fail("invalid_motion_dynamics", "Coupled mechanics needs its explicit numerical scale", field=section + "." + field)
    validate_hybrid_pattern(result["shooting"])
    validate_harmonic_phase_seed(result["shooting"])
    trial_step_grant = result["shooting"].get("maximumTrialStepsPerStage")
    if trial_step_grant is not None and (type(trial_step_grant) is not int or trial_step_grant <= 0):
        fail("invalid_motion_dynamics", "A journaled trial stage needs a positive solver-step grant",
             field="shooting.maximumTrialStepsPerStage")
    boundary = result["shooting"].get("multipleShooting")
    if boundary is not None:
        if (not isinstance(boundary, dict) or set(boundary) != {
                "schema", "maximumBlocks", "maximumVariables", "maximumIterations", "maximumLineSearch", "regularization"}
                or boundary["schema"] != "asterion.native-multiple-shooting-policy/1"
                or any(type(boundary[key]) is not int or boundary[key] < threshold
                       for key, threshold in (("maximumBlocks", 2), ("maximumVariables", 2),
                                              ("maximumIterations", 1), ("maximumLineSearch", 1)))
                or finite(boundary["regularization"]) <= 0):
            fail("invalid_motion_dynamics", "A native periodic boundary fallback requires its own signed block, variable and iteration profile")
    if result["shooting"]["pivotTolerance"] >= 1 or result["forceSolve"]["relaxation"] > 1:
        fail("invalid_motion_dynamics", "Owned mechanical pivot/relaxation policy is outside its domain")
    if result.get("continuous") is not None:
        continuous = result["continuous"]
        if not isinstance(continuous, dict):
            fail("invalid_motion_dynamics", "Continuous native constraints require their typed numerical policy")
        validate_contact_isolation(continuous)
        if (type(continuous.get("maximumIntervals")) is not int or continuous["maximumIntervals"] <= 0 or
                type(continuous.get("maximumDepth")) is not int or not 1 <= continuous["maximumDepth"] <= 53 or
                not 0 < finite(continuous["minimumParameterWidth"]) <= 1 or finite(continuous["scaledTolerance"]) < 0):
            fail("invalid_motion_dynamics", "Continuous native constraints need the actual bounded interval proof policy")
        balance = continuous.get("forceBalance")
        if isinstance(balance, dict) and balance.get("schema") == "asterion.native-affine-manifold-force-balance-policy/1":
            for key in ("maximumCoordinates", "maximumConstraints"):
                if type(balance.get(key)) is not int or balance[key] <= 0:
                    fail("invalid_motion_dynamics", "Continuous manifold force proof needs an explicit positive signed budget", field=key)
            if finite(balance["absoluteToleranceNewtons"]) < 0:
                fail("invalid_motion_dynamics", "Continuous manifold force proof needs a nonnegative Newton residual tolerance")
    result.update(schema="asterion.mechanics/1", numericPolicy="strict-reference-v1", operation="periodic-cycle", warmStart=False)
    return result


def continuous_driver_functions(functions):
    """Retain the complete continuous harmonic/cyclic-cubic driver equation.

    Cyclic Catmull--Rom fields use the same four-point basis as motion.field.
    A finite support sum includes every control whose basis overlaps the actual
    step interval, including wraparound. It is not a held end-sample constraint.
    """
    number = lambda value: R(op=C("constant"), value=value)
    op = lambda name, *values: R(op=C(name), args=List(*values), **({"tieDerivative": C("left")} if name in ("min", "max") else {}))
    power2 = lambda value: op("mul", value, value)
    power3 = lambda value: op("mul", value, value, value)
    theta = op("mul", number(A("mul", C(math.tau), G(V("term"), "/order"))), V("cycle"))
    harmonic = L([("cycle", op("add", op("div", R(op=C("time")), number(V("duration"))), number(G(V("driver"), "/phase", C(0.0)))))],
        R(value=op("add", number(At(G(V("driver"), "/offset"), V("dimension"))),
                R(op=C("add"), args=Concat(List(number(C(0.0))), Map(G(V("driver"), "/harmonics"),
                    op("add", op("mul", number(At(G(V("term"), "/sin"), V("dimension"))), op("sin", theta)),
                        op("mul", number(At(G(V("term"), "/cos"), V("dimension"))), op("cos", theta))), "term")))),
            derivative=R(op=C("add"), args=Concat(List(number(C(0.0))), Map(G(V("driver"), "/harmonics"),
                op("mul", number(A("div", A("mul", C(math.tau), G(V("term"), "/order")), V("duration"))),
                    op("sub", op("mul", number(At(G(V("term"), "/sin"), V("dimension"))), op("cos", theta)),
                        op("mul", number(At(G(V("term"), "/cos"), V("dimension"))), op("sin", theta)))), "term")))))
    r = V("radius")
    positive = V("positive")
    weight = op("sub", op("add", number(C(1.0)), op("mul", number(C(-2.5)), power2(r)), op("mul", number(C(1.5)), power3(r))),
        op("add", power2(positive), op("mul", number(C(2.0)), power3(positive))))
    gradient = op("mul", V("distance"), op("sub", op("add", number(C(-5.0)), op("mul", number(C(4.5)), r)),
        op("div", op("add", op("mul", number(C(2.0)), positive), op("mul", number(C(6.0)), power2(positive))), op("max", r, number(C(1.0))))))
    basis = L([("distance", op("sub", V("coordinate"), number(V("control")))),
        ("radius", op("min", op("max", V("distance"), op("neg", V("distance"))), number(C(2.0)))),
        ("positive", op("max", op("sub", r, number(C(1.0))), number(C(0.0))))],
        R(value=op("mul", number(At(At(G(V("driver"), "/controls"), Z("rem", V("control"), V("count"))), V("dimension"))), weight),
            derivative=op("mul", number(At(At(G(V("driver"), "/controls"), Z("rem", V("control"), V("count"))), V("dimension"))),
                number(V("rate")), gradient)))
    integer_floor = lambda value: G(_rational(A("floor", value)), "/numerator")
    integer_ceil = lambda value: G(_rational(A("ceil", value)), "/numerator")
    cubic = L([("count", Len(G(V("driver"), "/controls"))), ("rate", A("div", V("count"), V("duration"))),
        ("phase", A("mul", V("count"), G(V("driver"), "/phase", C(0.0)))),
        ("coordinate", op("add", op("mul", number(V("rate")), R(op=C("time"))), number(V("phase")))),
        ("first", Z("sub", integer_floor(A("add", A("mul", V("start"), V("rate")), V("phase"))), C(1))),
        ("last", Z("add", integer_ceil(A("add", A("mul", V("end"), V("rate")), V("phase"))), C(2))),
        ("basis", Map(Range(V("first"), V("last")), basis, "control"))],
        Require(Q("ge", V("count"), C(4)), R(value=R(op=C("add"), args=Map(V("basis"), G(V("item"), "/value"))),
            derivative=R(op=C("add"), args=Map(V("basis"), G(V("item"), "/derivative")))), "actual-cyclic-native-cubic-control-extent"))
    functions["motion.continuous-driver"] = {"parameters": ["driver", "dimension", "start", "end"], "body": L([
        ("period", Call("motion.period", G(V("driver"), "/period"))),
        ("duration", A("div", At(V("period"), C(0)), At(V("period"), C(1))))],
        Require(Q("gt", V("end"), V("start")), Merge(T(Q("eq", G(V("driver"), "/basis"), C("harmonic")), harmonic,
            Require(Q("eq", G(V("driver"), "/basis"), C("periodic-cubic")), cubic, "actual-continuous-native-driver-basis")),
            R(domain=R(start=V("start"), end=V("end")), source=R(driver=G(V("driver"), "/id"), pin=G(V("driver"), "/source")),
                continuous=C(True), numericPolicy=C("strict-reference-v1"))), "positive-native-driver-substep-domain"))}


def native_law_functions(functions):
    """Bind owned local state/field equations to explicit native channels."""
    define = lambda name, parameters, body: functions.update({"motion." + name: {"parameters": parameters, "body": body}})
    is_array = lambda value: G({"op": "match", "value": value, "pattern": {"$var": "array", "$type": "array"}}, "/matched")
    is_text = lambda value: G({"op": "match", "value": value, "pattern": {"$var": "text", "$type": "string"}}, "/matched")
    define("units", ["units", "count"], T(is_array(V("units")),
        Require(Q("eq", Len(V("units")), V("count")), V("units"), "native-physical-unit-vector-extent"),
        Require(Both(is_text(V("units")), Q("gt", Len(V("units")), C(0))), Map(Range(C(0), V("count")), V("units")),
            "actual-nonempty-native-physical-unit")))
    # A source law addresses its own local channels. Rebinding only indices
    # preserves the actual equation, coordinate units and independent source.
    local_index = G(V("expression"), "/index")
    mapped_coordinate = Require(Both(Q("ge", local_index, C(0)), Q("lt", local_index, Len(G(V("driver"), "/channels")))),
        Merge(V("expression"), R(index=At(G(V("driver"), "/channels"), local_index))), "owned-force-law-local-channel-reference")
    sampled_field = G(At(G(V("driver"), "/phaseExpressions"), local_index), "/value")
    sampled_derivative = G(At(G(V("driver"), "/phaseExpressions"), local_index), "/derivative")
    operators = ["add", "sub", "mul", "div", "neg", "sqrt", "sin", "cos", "exp", "log", "atan2", "min", "max", "sinc-sqrt", "cos-sqrt"]
    lowered = T(Q("in", G(V("expression"), "/op"), C(["coordinate", "velocity"])), mapped_coordinate,
        T(Q("eq", G(V("expression"), "/op"), C("field")), sampled_field,
        T(Q("eq", G(V("expression"), "/op"), C("field-derivative")), sampled_derivative,
        T(Q("in", G(V("expression"), "/op"), C(["constant", "time"])), V("expression"),
            Require(Q("in", G(V("expression"), "/op"), C(operators)), Merge(V("expression"),
                R(args=Map(G(V("expression"), "/args"), Call("motion.rebind-law", V("item"), V("driver"), V("field"))))),
                "actual-owned-native-force-expression")))))
    define("rebind-law", ["expression", "driver", "field"], lowered)


def nonlinear_functions(functions, mechanism):
    """Compile actual same-state force and nonlinear contact composition.

    The receiving native system supplies its independently owned physical
    model. Every source Motion contributes its own local law and continuous
    phase field. The mathematical kernel evaluates their sum at the same q/v
    state. A failed shooting or residual remains an unclosed candidate.
    """
    define = lambda name, parameters, body: functions.update({"motion." + name: {"parameters": parameters, "body": body}})
    continuous_driver_functions(functions)
    native_law_functions(functions)
    from .knowledge_motion_observation import observation_plan_functions
    observation_plan_functions(functions)
    number = lambda value: R(op=C("constant"), value=value)
    operation = lambda name, *values: R(op=C(name), args=List(*values))
    channel_units = G(V("dynamics"), "/forceUnits")
    driver_units = Call("motion.units", G(V("driver"), "/units"), Len(G(V("driver"), "/channels")))
    compatible_units = Q("eq", driver_units, Map(G(V("driver"), "/channels"), At(T(Q("eq", G(V("driver"), "/effect"), C("force")),
        channel_units, G(V("dynamics"), "/coordinateUnits")), V("item"))))
    state_law_units = Both(Q("eq", Call("motion.units", G(V("driver"), "/stateLawUnits/coordinates"), Len(G(V("driver"), "/channels"))),
            Map(G(V("driver"), "/channels"), At(G(V("dynamics"), "/coordinateUnits"), V("item")))),
        Q("eq", Call("motion.units", G(V("driver"), "/stateLawUnits/velocity"), Len(G(V("driver"), "/channels"))),
            Map(G(V("driver"), "/channels"), At(G(V("dynamics"), "/velocityUnits"), V("item")))),
        Q("eq", Call("motion.units", G(V("driver"), "/stateLawUnits/output"), Len(G(V("driver"), "/channels"))),
            Map(G(V("driver"), "/channels"), At(G(V("dynamics"), "/forceUnits"), V("item")))))
    bound = Map(V("drivers"), L([("channels", G(V("driver"), "/channels", Range(C(0), V("extent")))),
        ("driver", Merge(V("driver"), R(channels=V("channels"))))],
        Require(Both(Q("eq", G(V("driver"), "/frame"), G(V("system"), "/frame")),
            Q("eq", Len({"op": "unique", "value": V("channels")}), Len(V("channels"))),
            Q("eq", Len(Filter(V("channels"), Both(Q("ge", V("item"), C(0)), Q("lt", V("item"), V("extent")),
                Q("eq", Z("rem", V("item"), C(1)), C(0))))), Len(V("channels"))), compatible_units,
            T(Q("eq", G(V("driver"), "/stateLaw", C(None)), C(None)), C(True), Both(state_law_units,
                Q("eq", Len(G(V("driver"), "/stateLaw")), Len(V("channels")))))),
            V("driver"), "actual-coupled-motion-frame-channel-and-physical-unit-compatibility")), "driver")
    field = Call("motion.field", V("driver"), V("sampleTime"))
    fields = Map(V("bound"), L([("field", field)], Require(Both(
        Q("eq", Len(G(V("field"), "/value")), Len(G(V("driver"), "/channels"))),
        Q("eq", Len(G(V("field"), "/derivative")), Len(G(V("driver"), "/channels")))),
        Merge(V("driver"), R(field=V("field"), phaseExpressions=Map(Range(C(0), Len(G(V("driver"), "/channels"))),
            Call("motion.continuous-driver", V("driver"), V("dimension"), V("startTime"), V("sampleTime")), "dimension"))),
        "actual-nonlinear-motion-field-extent")), "driver")
    local_channel = Call("motion.channel", V("driver"), V("channel"))
    target = G(At(G(V("driver"), "/phaseExpressions"), V("local")), "/value")
    speed = G(At(G(V("driver"), "/phaseExpressions"), V("local")), "/derivative")
    soft_units = Both(Q("eq", At(Call("motion.units", G(V("driver"), "/stiffnessUnits"), Len(G(V("driver"), "/channels"))), V("local")),
            At(G(V("dynamics"), "/stiffnessUnits"), V("channel"))),
        Q("eq", At(Call("motion.units", G(V("driver"), "/dampingUnits"), Len(G(V("driver"), "/channels"))), V("local")),
            At(G(V("dynamics"), "/dampingUnits"), V("channel"))),
        Q("ge", G(V("driver"), "/stiffness"), C(0.0)), Q("ge", G(V("driver"), "/damping"), C(0.0)))
    soft = Require(soft_units, operation("add",
        operation("mul", number(G(V("driver"), "/stiffness")), operation("sub", target, R(op=C("coordinate"), index=V("channel")))),
        operation("mul", number(G(V("driver"), "/damping")), operation("sub", speed, R(op=C("velocity"), index=V("channel"))))),
        "actual-native-soft-trajectory-response-coefficients-and-units")
    force = T(Q("eq", G(V("driver"), "/stateLaw", C(None)), C(None)), target,
        Call("motion.rebind-law", At(G(V("driver"), "/stateLaw"), V("local")), V("driver"), G(V("driver"), "/field")))
    contribution = L([("local", local_channel)], T(Q("lt", V("local"), C(0)), C([]),
        T(Q("eq", G(V("driver"), "/effect"), C("force")), List(force),
            T(Q("eq", G(V("driver"), "/effect"), C("soft-trajectory")), List(soft), C([])))))
    native_force = G(V("dynamics"), "/forceExpressions", C(None))
    native_constant = G(V("dynamics"), "/forces", C(None))
    forces = Map(Range(C(0), V("extent")), L([("terms", Concat(
        T(Q("eq", native_force, C(None)), C([]), List(At(native_force, V("channel")))),
        T(Q("eq", native_constant, C(None)), C([]), List(number(At(native_constant, V("channel"))))),
        Fold(V("fields"), C([]), Concat(V("acc"), contribution), "driver")))],
        T(Q("eq", Len(V("terms")), C(0)), number(C(0.0)), R(op=C("add"), args=V("terms")))), "channel")
    contacts = Fold(V("fields"), C([]), T(Q("eq", G(V("driver"), "/effect"), C("hard-contact")),
        Concat(V("acc"), Map(Range(C(0), Len(G(V("driver"), "/channels"))), L([("channel", At(G(V("driver"), "/channels"), V("local")))],
            R(id=Concat(C("motion-contact:"), {"op": "digest", "domain": "owned-motion-contact/v1", "value": R(source=G(V("driver"), "/source"),
                id=G(V("driver"), "/id"), channel=V("channel"))}), kind=C("equal"), compliance=C(0.0),
                residualScale=At(G(V("dynamics"), "/stateScale"), V("channel")),
                expression=operation("sub", R(op=C("coordinate"), index=V("channel")), target),
                source=R(driver=G(V("driver"), "/id"), pin=G(V("driver"), "/source"), target=G(V("driver"), "/target")))), "local")), V("acc")), "driver")
    # The exact rational source clock is retained beside the derived floating
    # integration time. End constraints use the actual sampled end phase;
    # same-state force laws remain expressions throughout the step solve.
    definition = L([("startTime", _rational(V("period"), scale=_constructed_fraction(V("sample"), V("frames")), floating=True)),
        ("sampleTime", A("add", V("startTime"), V("dt"))), ("fields", fields)],
        Merge(Obj(Filter(Entries(V("dynamics")), Q("in", At(V("item"), C(0)),
            C(["inverseMass", "massMatrix", "potentialExpression", "stateScale", "forceScale", "coordinateUnits", "velocityUnits", "forceUnits", "trajectory"])) )),
            R(time=V("startTime"), dt=V("dt"), damping=G(V("dynamics"), "/stepDamping"), forceExpressions=forces,
                constraints=Concat(G(V("dynamics"), "/constraints"), contacts), controlReceipts=V("fields"),
                clock=R(start=_rational(V("period"), scale=_constructed_fraction(V("sample"), V("frames"))),
                    end=_rational(V("period"), scale=_constructed_fraction(Z("add", V("sample"), C(1)), V("frames"))), units=C("s")))))
    invoked = {"op": "native.invoke", "request": R(operation=C(mechanism), revision=C("self"), inputs=R(
        initial=G(V("dynamics"), "/initial"), stateScale=G(V("dynamics"), "/stateScale"), fixed=G(V("dynamics"), "/fixed"), steps=V("definitions")))}
    trajectory = Map(Range(C(0), V("frames")), L([("state", T(Q("eq", V("sample"), C(0)), G(V("response"), "/initial"),
        G(At(G(V("response"), "/frames"), Z("sub", V("sample"), C(1))), "/state")))],
        R(value=G(V("state"), "/coordinates"), derivative=G(V("state"), "/velocity"),
            mechanicalState=V("state"), time=_rational(V("period"), scale=_constructed_fraction(V("sample"), V("frames"))))), "sample")
    dynamics_fields = ["schema", "initial", "inverseMass", "massMatrix", "potentialExpression", "stateScale", "forceScale", "coordinateUnits", "velocityUnits", "forceUnits",
        "stiffnessUnits", "dampingUnits", "forces", "forceExpressions", "constraints", "fixed", "stepDamping", "trajectory", "unresolved", "source", "evidence", "metadata"]
    shape = Both(Q("gt", V("extent"), C(0)), Q("gt", V("frames"), C(0)),
        Q("eq", G(V("dynamics"), "/schema"), C("asterion.motion-dynamics/1")),
        Q("eq", Len(Filter({"op": "keys", "value": V("dynamics")}, Q("in", V("item"), C(dynamics_fields)))), Len({"op": "keys", "value": V("dynamics")})),
        Q("eq", Len(G(V("dynamics"), "/initial/velocity")), V("extent")),
        Q("eq", Len(G(V("dynamics"), "/stateScale")), Z("mul", C(2), V("extent"))),
        Q("in", G(V("dynamics"), "/trajectory/interpolation"), C(["linear", "cubic-hermite"])),
        *[Q("eq", Len(G(V("dynamics"), "/" + name)), V("extent")) for name in ("coordinateUnits", "velocityUnits", "forceUnits", "forceScale")],
        T(Q("eq", native_force, C(None)), C(True), Q("eq", Len(native_force), V("extent"))),
        T(Q("eq", native_constant, C(None)), C(True), Q("eq", Len(native_constant), V("extent"))),
        Q("ge", G(V("dynamics"), "/stepDamping"), C(0.0)), Q("ne", G(V("system"), "/authority", C(None)), C(None)),
        Q("eq", Len(G(V("dynamics"), "/unresolved")), C(0)))
    continuous_required = Q("gt", Len(Filter(G(At(V("definitions"), C(0)), "/constraints"), Q("le", G(V("item"), "/compliance"), C(0.0)))), C(0))
    continuous_ready = Either({"op": "not", "value": continuous_required}, Q("eq", G(V("response"), "/continuousVerification/state"), C("proved")))
    result = R(trajectory=trajectory, initial=G(V("response"), "/initial"), final=G(V("response"), "/final"),
        basis=C("native-nonlinear-constrained-periodic-state"), samples=V("frames"), period=V("period"),
        state=T(Both(G(V("response"), "/converged"), continuous_ready), C("periodic-boundary-solved"), C("residual-outside-tolerance")),
        continuousHardConstraintScopeRequired=continuous_required,
        mechanicalResponse=V("response"), definitions=V("definitions"), invocationReceipt=G(V("invoked"), "/receipt"),
        systemAuthority=G(V("system"), "/authority"), sourceSystem=V("system"), frame=G(V("system"), "/frame"),
        originalDrivers=V("drivers"), continuousAppearanceVerification=C("required"),
        empiricalPhysicalModelAccepted=C(False), empiricalSeamAccepted=C(False), endpointBlending=C(False))
    define("nonlinear-response", ["system", "drivers", "frames", "period"], L([
        ("dynamics", G(V("system"), "/nativeDynamics")), ("extent", Len(G(V("dynamics"), "/initial/coordinates"))),
        ("period", Call("motion.rational-period", V("period"))), ("dt", _rational(V("period"), scale=R(numerator=C(1), denominator=V("frames")), floating=True))],
        Require(shape, L([("bound", bound), ("definitions", Map(Range(C(0), V("frames")), definition, "sample")),
            ("invoked", invoked), ("response", G(V("invoked"), "/result"))], result),
            "actual-native-nonlinear-state-model-and-physical-scope")))


def mechanical_fields_contract():
    from .knowledge_providers import ordinary_contract
    roles = ["receiver", "correspondence", "receiverState", "correspondenceState", "drivers", "periods", "intensities"]
    result = ordinary_contract("motion", "mechanical-fields", ["start", "end", *roles],
        ["state", "clock", "fields", "retargeting", "source", "receiverModified", "sourceAuthorityUnchanged", "empiricalAcceptance"],
        nullable=roles)
    result.update(id="asterion.motion.mechanical-fields/2", version=2)
    return result


def intensity_functions(functions):
    """Apply only an authored task-local harmonic amplitude interval.

    Affine source-to-receiver retargeting already transforms the offset and
    each harmonic vector separately. Scale the transformed vectors, not the
    baseline, coordinate frame, force law, constraint or response coefficients.
    A Motion with no authored envelope retains exactly its original amplitude.
    """
    driver, factor = V("driver"), V("factor")
    policy = G(driver, "/intensityVariation", C(None))
    functions["motion.intensity-admitted"] = {"parameters": ["driver", "factor"], "body":
        T(Q("eq", factor, C(1.0)), C(True),
            T(Q("eq", policy, C(None)), C(False), Both(
                Q("eq", G(policy, "/mode"), C("harmonic-amplitude")),
                Q("eq", G(driver, "/basis"), C("harmonic")),
                Q("in", G(driver, "/effect"), C(["displacement", "soft-trajectory", "opacity", "flow", "pigment"])),
                Q("eq", G(driver, "/stateLaw", C(None)), C(None)),
                Q("eq", Len(G(policy, "/interval")), C(2)),
                Q("ge", At(G(policy, "/interval"), C(0)), C(0.0)),
                Q("le", At(G(policy, "/interval"), C(0)), C(1.0)),
                Q("ge", At(G(policy, "/interval"), C(1)), C(1.0)),
                Q("ge", factor, At(G(policy, "/interval"), C(0))),
                Q("le", factor, At(G(policy, "/interval"), C(1))))))}
    scaled = Map(G(driver, "/harmonics"), Merge(V("term"), R(
        sin=Map(G(V("term"), "/sin"), A("mul", V("item"), factor)),
        cos=Map(G(V("term"), "/cos"), A("mul", V("item"), factor)))), "term")
    functions["motion.intensity"] = {"parameters": ["driver", "factor"], "body":
        Require(Call("motion.intensity-admitted", driver, factor),
            T(Q("eq", factor, C(1.0)), driver, Merge(driver, R(harmonics=scaled,
                intensityApplication=R(factor=factor, mode=C("harmonic-amplitude"),
                    admittedInterval=G(policy, "/interval"), baselineUnchanged=C(True),
                    scope=C("derived-native-task"), sourceAuthorityUnchanged=C(True))))),
            "actual-owned-Motion-intensity-envelope")}
    functions["motion.request-intensity"] = {"parameters": ["requested", "id"], "body":
        T(Q("eq", V("requested"), C(None)), C(1.0),
            T(Q("in", V("id"), {"op": "keys", "value": V("requested")}),
                At(V("requested"), V("id")), C(1.0)))}


def compile_motion_mechanical_fields(motion, profile_id, retarget_operation):
    """Export continuous owned laws for one actual coupled receiving solve.

    No force, contact or phase law becomes a held sample. The consumer receives
    native scalar ASTs with actual coordinate bindings and complete source
    clocks. Source-local bindings must be mapped by the receiving native scene;
    receiver-native bindings retain the exact queried correspondence authority.
    """
    from .knowledge_providers import motion_program_functions
    functions = motion_program_functions()
    continuous_driver_functions(functions)
    native_law_functions(functions)
    from .knowledge_motion_observation import observation_plan_functions
    observation_plan_functions(functions)
    period_functions(functions)
    intensity_functions(functions)
    request = lambda name: G(I(), "/" + name, C(None))
    number = lambda value: R(op=C("constant"), value=value)
    operation = lambda name, *values: R(op=C(name), args=List(*values))
    profile_query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}
    pin = R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"), object=C(profile_id))
    selected = T(Q("eq", I("/drivers"), C(None)), {"op": "keys", "value": G(V("own"), "/drivers")}, I("/drivers"))
    original = Map(V("selected"), Merge(At(G(V("own"), "/drivers"), V("identity")), R(id=V("identity"), source=V("pin"), receiver=C(None))), "identity")
    dependency_conflicts = Fold(V("selected"), C([]), Concat(V("acc"), Map(Filter(G(At(G(V("own"), "/drivers"), V("identity")), "/dependencies", C([])),
        {"op": "not", "value": Q("in", V("item"), V("selected"))}), R(driver=V("identity"), requiredDriver=V("item")))), "identity")
    retarget = G({"op": "native.invoke", "request": R(operation=C(retarget_operation), revision=C("self"), inputs=R(
        receiver=request("receiver"), correspondence=request("correspondence"), receiverState=request("receiverState"),
        correspondenceState=request("correspondenceState"), drivers=V("selected")))}, "/result")
    mapped_drivers = Map(Filter(G(V("retargeting"), "/mapped"), Q("eq", G(V("item"), "/state"), C("native-correspondence-transferred"))), G(V("item"), "/driver"))
    # Driver IDs may contain JSON-pointer punctuation; keyed access preserves
    # them exactly rather than interpreting an ID as a path.
    requested_period = T(Q("eq", request("periods"), C(None)), G(V("driver"), "/period"),
        T(Q("in", G(V("driver"), "/id"), {"op": "keys", "value": request("periods")}), At(request("periods"), G(V("driver"), "/id")), G(V("driver"), "/period")))
    retimed = L([("originalPeriod", Call("motion.period", G(V("driver"), "/period"))),
        ("selectedPeriod", Call("motion.period", requested_period)), ("interval", G(V("driver"), "/periodInterval", C(None)))],
        Require(T(Q("eq", V("interval"), C(None)), Q("eq", V("originalPeriod"), V("selectedPeriod")), Both(
            Q("eq", Len(V("interval")), C(2)),
            Q("ge", Call("motion.rational-period", V("selectedPeriod")), Call("motion.rational-period", At(V("interval"), C(0)))),
            Q("le", Call("motion.rational-period", V("selectedPeriod")), Call("motion.rational-period", At(V("interval"), C(1)))))),
            Merge(V("driver"), R(period=V("selectedPeriod"), periodRetiming=R(originalPeriod=V("originalPeriod"), selectedPeriod=V("selectedPeriod"),
                admittedInterval=V("interval"), scope=C("derived-native-task-clock"), sourceAuthorityUnchanged=C(True)))), "actual-owned-Motion-period-variation-envelope"))
    extent = Len(T(Q("eq", G(V("driver"), "/basis"), C("harmonic")), G(V("driver"), "/offset"), At(G(V("driver"), "/controls"), C(0))))
    expressions = Map(Range(C(0), V("extent")), Call("motion.continuous-driver", V("driver"), V("dimension"), V("startTime"), V("endTime")), "dimension")
    value = G(At(G(V("driver"), "/phaseExpressions"), V("dimension")), "/value")
    derivative = G(At(G(V("driver"), "/phaseExpressions"), V("dimension")), "/derivative")
    coordinate = R(op=C("coordinate"), index=At(V("channels"), V("dimension")))
    velocity = R(op=C("velocity"), index=At(V("channels"), V("dimension")))
    force = T(Q("eq", G(V("driver"), "/stateLaw", C(None)), C(None)), value,
        Call("motion.rebind-law", At(G(V("driver"), "/stateLaw"), V("dimension")), V("driver"), C(None)))
    soft = Require(Both(Q("ge", G(V("driver"), "/stiffness"), C(0.0)), Q("ge", G(V("driver"), "/damping"), C(0.0))),
        operation("add", operation("mul", number(G(V("driver"), "/stiffness")), operation("sub", value, coordinate)),
            operation("mul", number(G(V("driver"), "/damping")), operation("sub", derivative, velocity))),
        "actual-native-trajectory-response-coefficients")
    forces = T(Q("eq", G(V("driver"), "/effect"), C("force")), Map(Range(C(0), V("extent")), force, "dimension"),
        T(Q("eq", G(V("driver"), "/effect"), C("soft-trajectory")), Map(Range(C(0), V("extent")), soft, "dimension"), C([])))
    tolerance = G(V("driver"), "/continuousTolerance", C(None))
    contacts = T(Q("eq", G(V("driver"), "/effect"), C("hard-contact")), Require(Q("gt", G(V("driver"), "/contactResidualScale"), C(0.0)),
        Map(Range(C(0), V("extent")), Merge(R(
            id=Concat(C("motion-contact:"), {"op": "digest", "domain": "owned-motion-contact/v1", "value": R(source=G(V("driver"), "/source"),
                id=G(V("driver"), "/id"), channel=At(V("channels"), V("dimension")))}),
            kind=C("equal"), compliance=C(0.0), residualScale=G(V("driver"), "/contactResidualScale"), expression=operation("sub", coordinate, value),
            source=R(driver=G(V("driver"), "/id"), pin=G(V("driver"), "/source"), target=G(V("driver"), "/target"))),
            T(Q("eq", tolerance, C(None)), C({}), Require(Q("ge", tolerance, C(0.0)), R(continuousTolerance=tolerance),
                "actual-native-continuous-contact-tolerance"))), "dimension"), "actual-native-contact-residual-unit-scale"), C([]))
    row = L([("extent", extent), ("channels", G(V("driver"), "/channels", Range(C(0), V("extent")))),
        ("coordinateScope", T(Q("eq", G(V("driver"), "/receiver", C(None)), C(None)), C("source-role-local"), C("receiver-native"))),
        ("driver", Merge(V("driver"), R(channels=V("channels"), phaseExpressions=expressions)))],
        Require(Both(Q("gt", V("extent"), C(0)), Q("eq", Len(V("channels")), V("extent")),
            Q("eq", Len({"op": "unique", "value": V("channels")}), V("extent")),
            Q("eq", Len(Filter(V("channels"), Both(Q("ge", V("item"), C(0)), Q("eq", Z("rem", V("item"), C(1)), C(0))))), V("extent")),
            T(Q("eq", G(V("driver"), "/stateLaw", C(None)), C(None)), C(True), Q("eq", Len(G(V("driver"), "/stateLaw")), V("extent")))),
            R(id=G(V("driver"), "/id"), source=G(V("driver"), "/source"), target=G(V("driver"), "/target"),
                receiver=G(V("driver"), "/receiver", C(None)), frame=G(V("driver"), "/frame"), units=G(V("driver"), "/units"), effect=G(V("driver"), "/effect"),
                coordinateBinding=R(scope=V("coordinateScope"), indices=V("channels"), receiver=G(V("driver"), "/receiver", C(None)),
                    sourceBinding=G(V("driver"), "/receiverBinding", C(None))),
                phaseExpressions=G(V("driver"), "/phaseExpressions"), forceExpressions=forces, constraints=contacts, nativeDriver=V("driver"),
                observationPlan=Call("motion.observation.bind",G(V("driver"),"/observationPlan",C(None)),V("driver"))),
            "actual-owned-continuous-Motion-channel-incidence"))
    clock = R(start=V("start"), end=V("end"), interval=V("interval"), units=C("s"),
        numerical=R(start=V("startTime"), end=V("endTime"), dt=V("dt"), policy=C("strict-reference-v1")))
    direct = Both(*[Q("eq", request(name), C(None)) for name in ("receiver", "correspondence", "receiverState", "correspondenceState")])
    pinned = Both(Q("ne", request("receiver"), C(None)), Q("ne", request("correspondence"), C(None)),
        Q("eq", request("receiverState"), C(None)), Q("eq", request("correspondenceState"), C(None)))
    supplied = Both(Q("eq", request("receiver"), C(None)), Q("eq", request("correspondence"), C(None)),
        Q("ne", request("receiverState"), C(None)), Q("ne", request("correspondenceState"), C(None)))
    return Program(L([("page", profile_query), ("pin", pin),
        ("own", Require(Q("eq", Len(G(V("page"), "/records")), C(1)), G(At(G(V("page"), "/records"), C(0)), "/payload/data/motion"), "one-owned-native-Motion-profile")),
        ("selected", selected), ("start", _rational(I("/start"))), ("end", _rational(I("/end"))),
        ("interval", _rational(V("end"), offset=_rational(V("start"), scale=C(-1)))), ("startTime", _rational(V("start"), floating=True)),
        ("dt", _rational(V("interval"), floating=True)), ("endTime", A("add", V("startTime"), V("dt")))],
        Require(Both(Q("gt", V("end"), V("start")), Q("gt", Len(V("selected")), C(0)),
            Q("eq", Len({"op": "unique", "value": V("selected")}), Len(V("selected"))),
            Q("eq", Len(Filter(V("selected"), Q("in", V("item"), {"op": "keys", "value": G(V("own"), "/drivers")}))), Len(V("selected"))),
            Either(direct, pinned, supplied)), L([
                ("dependencyConflicts", dependency_conflicts),
                ("retargeting", T(direct, T(Q("eq", Len(V("dependencyConflicts")), C(0)), C(None),
                    R(state=C("out-of-domain"), missingDependencies=V("dependencyConflicts"), scope=C("actual-owned-source-role-selection"))), retarget)),
                ("admitted", Either(Q("eq", V("retargeting"), C(None)), Q("eq", G(V("retargeting"), "/state"), C("native-retarget-candidate")))),
                ("originalDrivers", T(V("admitted"), T(Q("eq", V("retargeting"), C(None)), original, mapped_drivers), C([]))),
                ("periodScope", Require(T(Q("eq", request("periods"), C(None)), C(True), Q("eq",
                    Len(Filter({"op": "keys", "value": request("periods")}, Q("in", V("item"), V("selected")))), Len({"op": "keys", "value": request("periods")}))),
                    C(True), "actual-selected-Motion-period-map")),
                ("intensityScope", Require(T(Q("eq", request("intensities"), C(None)), C(True), Q("eq",
                    Len(Filter({"op": "keys", "value": request("intensities")}, Q("in", V("item"), V("selected")))),
                    Len({"op": "keys", "value": request("intensities")}))), C(True), "actual-selected-Motion-intensity-map")),
                ("drivers", Map(V("originalDrivers"), Call("motion.intensity", retimed,
                    Call("motion.request-intensity", request("intensities"), G(V("driver"), "/id"))), "driver"))],
                R(state=T(V("admitted"), C("native-continuous-fields"), C("out-of-domain")), clock=clock,
                    fields=Map(V("drivers"), row, "driver"), retargeting=V("retargeting"), source=V("pin"),
                    receiverModified=C(False), sourceAuthorityUnchanged=C(True), empiricalAcceptance=C("required"))),
            "actual-owned-Motion-selection-and-positive-exact-substep-clock")), functions)

