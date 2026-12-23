"""Owned Motion seam, discrete-event and conserved-flux obligations.

Every selector, unit, frame, applicability decision and tolerance belongs to
the independent Motion. Observations are supplied actual native construction
state with its source pins. These local mathematical checks do not certify
artistic naturalness, identify hidden geometry, or replace independent output
observation and full-product acceptance.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail,
)
from .knowledge_motion import period_functions, intensity_functions, _rational
from .knowledge_methodology import matching_functions


CATEGORIES = frozenset(("phase", "pose", "velocity", "contact", "topology", "opacity", "material", "events", "conservation"))


def produced_observation(policy):
    """Lower owned observation selectors over the actual receiver construction.

    Bindings are acquired meanings, not measurements. Each value is fetched
    from the receiver's immutable computed snapshot/ledger. Missing bindings
    yield missing observations and therefore an unresolved closure obligation;
    a file cannot fill them with a learned or literal measurement here.
    """
    bindings=policy.get("observationBindings",[])
    if not isinstance(bindings,list) or len({row.get("requirement") for row in bindings})!=len(bindings):
        fail("invalid_motion_observer","Actual native observation bindings require unique owned requirement identities")
    requirements={row["id"]:row for row in policy["requirements"]}
    trees={"start":{},"end":{},"ledger":{}}
    def insert(tree,pointer,value):
        if not isinstance(pointer,str) or not pointer.startswith("/") or pointer=="/":
            fail("invalid_motion_observer","An actual native observation requires a nonempty JSON pointer")
        path=pointer[1:].split("/")
        for token in path:
            if "~" in token.replace("~0","").replace("~1",""):
                fail("invalid_motion_observer","Invalid observation pointer escaping")
        path=[part.replace("~1","/").replace("~0","~") for part in path]
        for token in path[:-1]:
            if token in tree and not isinstance(tree[token],dict):
                fail("invalid_motion_observer","Native observation selectors overlap")
            tree=tree.setdefault(token,{})
        if path[-1] in tree:
            fail("invalid_motion_observer","Native observation selectors overlap")
        tree[path[-1]]=value
    for row in bindings:
        rule=requirements.get(row.get("requirement"))
        if rule is None:
            fail("invalid_motion_observer","Native observation names a nonexistent source obligation")
        if rule["operator"]=="conservation":
            source=row.get("ledgerPath")
            if not isinstance(source,str) or not source.startswith("/ledgers/"):
                fail("invalid_motion_observer","Conservation must read its actual integrated complete-interval ledger")
            insert(trees["ledger"],rule["ledgerSelector"],("expression",G(V("production"),source,C(None))))
        else:
            for side in ("start","end"):
                source=row.get(side+"Path")
                if not isinstance(source,str) or not source.startswith("/"+side+"/"):
                    fail("invalid_motion_observer","Seam observations must read their corresponding actual receiver boundary")
                insert(trees[side],rule["selector"],("expression",G(V("production"),source,C(None))))
    def expression(tree):
        if isinstance(tree,tuple):return tree[1]
        return R(**{name:expression(child) for name,child in tree.items()})
    body=Merge(expression(trees["ledger"]),R(schema=C("asterion.motion-cycle-observation/1"),
        clock=G(V("production"),"/clock"),motions=G(V("production"),"/motions"),receiver=G(V("production"),"/receiver"),
        provenance=G(V("production"),"/provenance"),drivers=G(V("production"),"/drivers"),periods=G(V("production"),"/periods",C(None)),
        intensities=G(V("production"),"/intensities",C(None)), intensityFields=G(V("production"),"/intensityFields",C(None)),
        retargetRequest=G(V("production"),"/retargetRequest",C(None)),start=expression(trees["start"]),end=expression(trees["end"])))
    return {"parameters":["production"],"body":Require(Both(Q("eq",G(V("production"),"/schema"),C("asterion.motion-produced-cycle/1")),
        Q("ne",G(V("production"),"/constructionDigest",C(None)),C(None))),body,"actual-produced-cycle-construction-boundary")}


def closure_functions(functions):
    """Copied mathematical comparison code, never a shared Motion model."""
    matching_functions(functions, "motion.closure.events")
    define = lambda name, parameters, body: functions.update({"motion.closure." + name: {"parameters": parameters, "body": body}})
    call = lambda name, *args: Call("motion.closure." + name, *args)
    kind = lambda value, name: G({"op": "match", "value": value, "pattern": {"$var": "typed", "$type": name}}, "/matched")
    comparable = Both(kind(V("left"), "number"), kind(V("right"), "number"))
    # A purely absolute tolerance never needs a lossy magnitude conversion.
    # Keep arbitrary native integers in the exact sum comparator, including
    # values outside the exact binary64 integer range.
    tolerance = T(Both(Q("ge", V("relative"), C(0.0)), Q("le", V("relative"), C(0.0))), V("absolute"),
        A("add", V("absolute"), A("mul", V("relative"), A("max", A("abs", V("left")), A("abs", V("right"))))))
    # Acceptance uses exact dyadic sums of the actual represented numbers;
    # subtracting a wide integer through binary64 could erase a real seam.
    scalar = L([("tolerance", tolerance)], R(complete=C(True), passed=Both(
        Q("le", {"op": "numeric.compare-sums", "left": List(V("left")), "right": List(V("right"), V("tolerance"))}, C(0)),
        Q("le", {"op": "numeric.compare-sums", "left": List(V("right")), "right": List(V("left"), V("tolerance"))}, C(0))),
        compared=C(1), differences=List(R(path=V("path"), left=V("left"), right=V("right"), admittedAbsoluteDifference=V("tolerance")))))
    children = Map(Range(C(0), Len(V("left"))), call("numeric", At(V("left"), V("index")), At(V("right"), V("index")),
        V("absolute"), V("relative"), Concat(V("path"), List(V("index")))), "index")
    array = Require(Both(kind(V("left"), "array"), kind(V("right"), "array"), Q("eq", Len(V("left")), Len(V("right")))),
        L([("children", children)], Fold(V("children"), R(complete=C(True), passed=C(True), compared=C(0), differences=C([])),
            R(complete=Both(G(V("acc"), "/complete"), G(V("item"), "/complete")), passed=Both(G(V("acc"), "/passed"), G(V("item"), "/passed")),
                compared=Z("add", G(V("acc"), "/compared"), G(V("item"), "/compared")), differences=Concat(G(V("acc"), "/differences"), G(V("item"), "/differences"))))),
        "actual-native-seam-numeric-shape")
    define("numeric", ["left", "right", "absolute", "relative", "path"], T(comparable, scalar, array))
    difference = A("sub", V("left"), V("right"))
    reduced = A("sub", difference, A("mul", V("modulus"), A("floor", A("add", A("div", difference, V("modulus")), C(0.5)))))
    define("phase-distance", ["left", "right", "modulus"], Require(Both(Q("gt", V("modulus"), C(0.0)),
        Q("ge", V("left"), C(0.0)), Q("lt", V("left"), V("modulus")), Q("ge", V("right"), C(0.0)), Q("lt", V("right"), V("modulus"))),
        A("abs", reduced), "actual-native-phase-domain"))

    # Inverse receiver projection is performed on values before a source-frame
    # numerical tolerance is applied. Rotating only a frame label would change
    # the meaning of an anisotropic/component-wise native seam obligation.
    factor = T(Q("in", V("quantity"), C(["position", "velocity"])), G(V("transform"), "/positionFactor"), G(V("transform"), "/factor"))
    centred = T(Q("eq", V("quantity"), C("position")), A("sub", At(V("value"), V("receiverAxis")), At(G(V("transform"), "/receiverOrigin"), V("receiverAxis"))),
        At(V("value"), V("receiverAxis")))
    projection = Map(Range(C(0), Len(G(V("transform"), "/rotation"))), A("add",
        T(Q("eq", V("quantity"), C("position")), At(G(V("transform"), "/sourceOrigin"), V("sourceAxis")), C(0.0)),
        A("div", G({"op": "numeric.sum", "values": Map(Range(C(0), Len(V("value"))),
            A("mul", At(At(G(V("transform"), "/rotation"), V("receiverAxis")), V("sourceAxis")), centred), "receiverAxis")}, "/value"), factor)), "sourceAxis")
    vector = Require(Q("eq", Len(V("value")), Len(G(V("transform"), "/rotation"))), projection, "actual-inverse-native-Motion-vector-extent")
    nested = Require(kind(V("value"), "array"), T(Q("eq", Len(Filter(V("value"), kind(V("item"), "number"))), Len(V("value"))), vector,
        Map(V("value"), call("inverse-field", V("item"), V("transform"), V("quantity")))), "actual-native-Motion-numerical-observation-tree")
    define("inverse-field", ["value", "transform", "quantity"], T(Q("eq", V("quantity"), C("scalar")),
        T(kind(V("value"), "number"), A("div", V("value"), G(V("transform"), "/factor")),
            Require(kind(V("value"), "array"), Map(V("value"), call("inverse-field", V("item"), V("transform"), V("quantity"))), "actual-native-scalar-observation-tree")), nested))
    define("common-unit", ["units"], T(kind(V("units"), "array"), L([("distinct", {"op": "unique", "value": V("units")})],
        T(Q("eq", Len(V("distinct")), C(1)), At(V("distinct"), C(0)), V("units"))), V("units")))

    # A complete one-to-one event matching preserves multiplicity. Unlike a
    # set comparison, it cannot erase one of two repeated visibility/contact
    # events with the same semantic label at the loop boundary.
    key = lambda event: Map(G(V("rule"), "/keyPaths"), G(event, V("item")))
    phase = lambda event: G(event, G(V("rule"), "/phasePath"))
    edge = L([("same", Q("eq", key(V("before")), key(V("after"))))],
        T(V("same"), L([("distance", call("phase-distance", phase(V("before")), phase(V("after")), G(V("rule"), "/modulus")))],
            T(Q("le", V("distance"), G(V("rule"), "/absoluteTolerance")), V("distance"), C(None))), C(None)))
    matrix = Map(V("left"), Map(V("right"), edge, "after"), "before")
    define("events", ["left", "right", "rule"], Require(Both(kind(V("left"), "array"), kind(V("right"), "array")),
        L([("matrix", matrix), ("matching", Call("motion.closure.events.feasibility", V("matrix"), Len(V("right"))))],
            R(complete=C(True), passed=Both(Q("eq", Len(V("left")), Len(V("right"))), G(V("matching"), "/feasible")),
                beforeCount=Len(V("left")), afterCount=Len(V("right")), matching=V("matching"), admissiblePhaseEdges=V("matrix"),
                multiplicityPreserved=C(True))), "actual-native-event-boundary-lists"))

    # Integrated flows must explicitly cover the entire actual clock for every
    # declared boundary/source channel. A sparse sampled rate is not treated as
    # a measured integral or a proof of conservation between samples.
    interval = V("interval")
    check_interval = L([("start", _rational(G(interval, "/start"))), ("end", _rational(G(interval, "/end"))),
        ("errors",G(interval,"/absoluteError",Map(Range(C(0),V("extent")),C(0.0))))],
        Require(Both(Q("eq", V("start"), G(V("acc"), "/end")), Q("gt", V("end"), V("start")),
            Q("eq", G(interval, "/quantity"), C("integrated")), Q("eq", G(interval, "/units"), G(V("rule"), "/units")),
            Q("eq", G(interval, "/frame"), G(V("rule"), "/frame")), Q("in", G(interval, "/status"), C(["observed", "known"])),
            Q("eq", Len(G(interval, "/amount")), V("extent")),Q("eq",Len(V("errors")),V("extent")),
            Q("eq",Len(Filter(V("errors"),Q("ge",V("item"),C(0.0)))),V("extent"))),
            R(end=V("end"), amounts=Concat(G(V("acc"), "/amounts"), List(G(interval, "/amount"))),
                errors=Concat(G(V("acc"),"/errors"),List(V("errors"))),
                sourceIntervals=Concat(G(V("acc"), "/sourceIntervals"), List(interval))), "actual-complete-integrated-native-flow-clock"))
    define("flow-channel", ["channel", "rule", "start", "end", "extent"], L([("ledger", Fold(G(V("channel"), "/intervals"),
        R(end=V("start"), amounts=C([]),errors=C([]), sourceIntervals=C([])), check_interval, "interval"))],
        Require(Q("eq", G(V("ledger"), "/end"), V("end")), Merge(V("ledger"), R(id=G(V("channel"), "/id"), kind=G(V("channel"), "/kind"))),
            "native-flow-ledger-covers-the-full-required-loop")))
    channel_rows = Map(G(V("value"), "/channels"), L([("declared", Filter(G(V("rule"), "/channels"), Q("eq", G(V("declaration"), "/id"), G(V("channel"), "/id")), "declaration"))],
        Require(Both(Q("eq", Len(V("declared")), C(1)), Q("eq", G(At(V("declared"), C(0)), "/kind"), G(V("channel"), "/kind"))),
            call("flow-channel", V("channel"), V("rule"), V("start"), V("end"), V("extent")), "actual-owned-flow-boundary-role-and-direction")), "channel")
    terms = lambda side: Concat(List(At(G(V("value"), "/storedStart" if side == "left" else "/storedEnd"), V("coordinate"))),
        Fold(Filter(V("channels"), Q("in", G(V("item"), "/kind"), C(["inflow", "source"] if side == "left" else ["outflow", "sink"]))), C([]),
            Concat(V("acc"), Map(G(V("channel"), "/amounts"), At(V("item"), V("coordinate")))), "channel"))
    uncertainty=Concat(List(At(V("startError"),V("coordinate")),At(V("endError"),V("coordinate"))),
        Fold(V("channels"),C([]),Concat(V("acc"),Map(G(V("channel"),"/errors"),At(V("item"),V("coordinate")))),"channel"))
    conservation = Map(Range(C(0), V("extent")), L([("left", terms("left")), ("right", terms("right")),("errors",uncertainty)],
        R(coordinate=V("coordinate"), left={"op": "numeric.sum", "values": V("left")}, right={"op": "numeric.sum", "values": V("right")},
            numericalUncertainty={"op":"numeric.sum","values":V("errors")},
            passed=Both(Q("le", {"op": "numeric.compare-sums", "left": Concat(V("left"),V("errors")), "right": Concat(V("right"), List(G(V("rule"), "/absoluteTolerance")))}, C(0)),
                Q("le", {"op": "numeric.compare-sums", "left": Concat(V("right"),V("errors")), "right": Concat(V("left"), List(G(V("rule"), "/absoluteTolerance")))}, C(0))))), "coordinate")
    define("conservation", ["value", "rule", "start", "end"], L([("extent", Len(G(V("value"), "/storedStart")))], Require(Both(
        Q("gt", V("extent"), C(0)), Q("eq", Len(G(V("value"), "/storedEnd")), V("extent")),
        Q("eq", G(V("value"), "/units"), G(V("rule"), "/units")), Q("eq", G(V("value"), "/frame"), G(V("rule"), "/frame")),
        Q("eq", Len({"op": "unique", "value": Map(G(V("value"), "/channels"), G(V("item"), "/id"))}), Len(G(V("value"), "/channels"))),
        Q("eq", {"op": "sort", "value": Map(G(V("value"), "/channels"), G(V("item"), "/id"))}, {"op": "sort", "value": Map(G(V("rule"), "/channels"), G(V("item"), "/id"))})),
        L([("startError",G(V("value"),"/storedStartAbsoluteError",Map(Range(C(0),V("extent")),C(0.0)))),
            ("endError",G(V("value"),"/storedEndAbsoluteError",Map(Range(C(0),V("extent")),C(0.0)))),
            ("boundedError",Require(Both(Q("eq",Len(V("startError")),V("extent")),Q("eq",Len(V("endError")),V("extent")),
                Q("eq",Len(Filter(Concat(V("startError"),V("endError")),Q("ge",V("item"),C(0.0)))),Z("mul",V("extent"),C(2)))),C(True),"actual-conserved-storage-enclosure-errors")),
            ("channels", channel_rows), ("coordinates", conservation)], R(complete=C(True), passed=Q("eq", Len(Filter(V("coordinates"), G(V("item"), "/passed"))), V("extent")),
            coordinates=V("coordinates"), channels=V("channels"), units=G(V("rule"), "/units"), frame=G(V("rule"), "/frame"),
            materialParticleIdentityRequired=C(False), scope=C("complete-observable-storage-and-integrated-boundary-flux"))), "actual-owned-conserved-native-observation-scope")))


def compile_motion_cycle_verification(motion, profile_id, retarget_operation=None):
    """Compile every actual owned seam category into a callable local check."""
    from .knowledge_providers import motion_program_functions
    policy = motion["closure"]
    if policy.get("schema") != "asterion.motion-closure/1" or not policy.get("evidence"):
        fail("unacquired_motion_closure", "Motion requires its actual source-declared closure obligations and evidence")
    requirements = policy["requirements"]
    if not isinstance(requirements, list) or not requirements or len({rule["id"] for rule in requirements}) != len(requirements) or \
            {rule["category"] for rule in requirements} != CATEGORIES:
        fail("incomplete_motion_closure", "Every native phase, pose, velocity, contact, topology, opacity, material, event and conservation scope needs an owned obligation")
    for rule in requirements:
        if not isinstance(rule.get("applicability"), dict) or not rule["applicability"].get("op"):
            fail("unacquired_motion_closure_scope", "Inapplicability must be decided by the actual owned native predicate", requirement=rule["id"])
        if rule["operator"] not in ("numeric", "phase", "exact", "events", "conservation", "owned"):
            fail("invalid_motion_closure", "The declared source closure operator has no implementation", requirement=rule["id"])
        for field in ("units", "frame"):
            if field not in rule:
                fail("unscoped_motion_closure", "A closure obligation must explicitly retain its native units and frame", field=field)
        if rule["operator"] in ("numeric", "phase", "events", "conservation") and finite(rule["absoluteTolerance"]) < 0:
            fail("invalid_motion_closure", "An owned seam tolerance must be nonnegative", requirement=rule["id"])
        if rule["operator"] == "numeric" and finite(rule["relativeTolerance"]) < 0:
            fail("invalid_motion_closure", "An owned relative seam tolerance must be nonnegative", requirement=rule["id"])
        if rule["operator"] in ("phase", "events") and finite(rule["modulus"]) <= 0:
            fail("invalid_motion_closure", "A periodic observed quantity needs its actual positive phase modulus")
        if rule["operator"] == "events" and (not rule.get("keyPaths") or not isinstance(rule.get("phasePath"), str)):
            fail("invalid_motion_event_closure", "Event multiplicity and phase need actual native key and phase selectors")
        if rule["operator"] == "conservation":
            channels = rule["channels"]
            if len({channel["id"] for channel in channels}) != len(channels) or any(channel["kind"] not in ("inflow", "outflow", "source", "sink") for channel in channels):
                fail("invalid_motion_conservation", "Every conserved-flow boundary has one actual direction and identity")
        if rule["operator"] == "owned" and (not isinstance(rule.get("predicate"), dict) or not rule["predicate"].get("op")):
            fail("unacquired_motion_closure", "A specialist native seam needs its actual complete owned predicate")
        if rule.get("retarget") is not None:
            transfer = rule["retarget"]
            if retarget_operation is None or transfer.get("driver") not in motion["drivers"] or transfer.get("quantity") not in ("position", "vector", "velocity", "scalar", "structural"):
                fail("unacquired_motion_closure_transfer", "A retargeted seam requires its actual source driver and owned retarget operation")
            if transfer["quantity"] == "structural" and (rule["operator"] not in ("exact", "events", "owned") or transfer.get("unitsInvariant") is not True):
                fail("unacquired_motion_closure_transfer", "A structural receiver comparison must explicitly preserve its actual non-coordinate units")
            if transfer["quantity"] != "structural" and rule["operator"] not in ("numeric", "phase", "owned"):
                fail("invalid_motion_closure_transfer", "A numerical source projection cannot substitute for a topology/event/flux observation")
    functions = motion_program_functions()
    period_functions(functions)
    intensity_functions(functions)
    closure_functions(functions)
    functions["motion.closure.observe-produced"] = produced_observation(policy)
    call = lambda name, *args: Call("motion.closure." + name, *args)
    source_query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}
    pin = R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"), object=C(profile_id))
    periods = G(V("observation"), "/periods", C(None))
    intensities = G(V("observation"), "/intensities", C(None))
    selected = G(V("observation"), "/drivers")
    period = T(Q("eq", periods, C(None)), G(V("driver"), "/period"),
        T(Q("in", V("identity"), {"op": "keys", "value": periods}), At(periods, V("identity")), G(V("driver"), "/period")))
    # Check applied coefficients against the actual source and its owned
    # correspondence at both retained solve boundaries. A submitted factor
    # alone is never evidence that the receiving solve used that variation.
    factor = Call("motion.request-intensity", intensities, V("identity"))
    matched = Filter(G(V("retargeting"), "/mapped", C([])), Q("eq", G(V("item"), "/id"), V("identity")))
    expected_driver = T(Q("eq", V("retargeting"), C(None)), V("driver"),
        G(At(Require(Q("eq", Len(matched), C(1)), matched, "one-retargeted-intensity-driver"), C(0)), "/driver"))
    def boundary_check(side):
        observed = Filter(G(V("observation"), "/intensityFields/" + side, C([])), Q("eq", G(V("item"), "/id"), V("identity")))
        return L([("matches", observed)], T(Q("eq", Len(V("matches")), C(1)),
            L([("applied", G(At(V("matches"), C(0)), "/nativeDriver"))], Both(*[
                Q("eq", G(V("applied"), "/" + key, C(None)), G(V("expected"), "/" + key, C(None)))
                for key in ("harmonics", "offset", "target", "effect", "frame", "units", "stateLaw", "stiffness", "damping", "intensityApplication")])),
            C(False)))
    intensity_verified = T(Q("eq", factor, C(1.0)), C(True),
        T(Call("motion.intensity-admitted", V("driver"), factor),
            L([("expected", Call("motion.intensity", expected_driver, factor))],
                Both(boundary_check("start"), boundary_check("end"))), C(False)))
    phase_clock = L([("driver", At(G(V("own"), "/drivers"), V("identity"))), ("period", Call("motion.period", period)),
        ("original", Call("motion.period", G(V("driver"), "/period"))), ("interval", G(V("driver"), "/periodInterval", C(None))),
        ("rationalPeriod", Call("motion.rational-period", V("period"))),
        ("ratio", Call("motion.ratio", V("duration"), V("rationalPeriod"))),
        ("admitted", T(Q("eq", V("interval"), C(None)), Q("eq", V("period"), V("original")), Both(
            Q("eq", Len(V("interval")), C(2)), Q("ge", V("rationalPeriod"), Call("motion.rational-period", At(V("interval"), C(0)))),
            Q("le", V("rationalPeriod"), Call("motion.rational-period", At(V("interval"), C(1)))))))],
        R(driver=V("identity"), source=V("source"), period=V("period"), originalPeriod=V("original"), admittedInterval=V("interval"),
            exactCycleRatio=V("ratio"), intensity=factor, intensityVerified=intensity_verified, complete=C(True), passed=Both(V("admitted"), intensity_verified, Q("eq", G(V("ratio"), "/denominator"), C(1)), Q("gt", G(V("ratio"), "/numerator"), C(0))),
            scope=C("actual-owned-period-intensity-variation-and-exact-positive-cycle-closure")))
    rows = []
    for rule in requirements:
        left = C(None) if rule["operator"] == "conservation" else G(G(V("observation"), "/start"), C(rule.get("selector", "")), C(None))
        right = C(None) if rule["operator"] == "conservation" else G(G(V("observation"), "/end"), C(rule.get("selector", "")), C(None))
        common = dict(id=C(rule["id"]), category=C(rule["category"]), operator=C(rule["operator"]), source=V("source"))
        unresolved = R(**common, state=C("unresolved"), complete=C(False), passed=C(False),
            reason=C("actual-native-observation-or-applicability-is-unresolved"), before=V("left"), after=V("right"))
        observed = Both(Q("ne", V("left"), C(None)), Q("ne", V("right"), C(None)),
            Q("in", G(V("left"), "/status", C(None)), C(["observed", "known"])), Q("in", G(V("right"), "/status", C(None)), C(["observed", "known"])))
        native_scope = Both(Q("eq", G(V("left"), "/units"), C(rule["units"])), Q("eq", G(V("right"), "/units"), C(rule["units"])),
            Q("eq", G(V("left"), "/frame"), C(rule["frame"])), Q("eq", G(V("right"), "/frame"), C(rule["frame"])))
        if rule["operator"] == "numeric":
            checking = L([("result", call("numeric", G(V("left"), "/value"), G(V("right"), "/value"), C(rule["absoluteTolerance"]), C(rule["relativeTolerance"]), C([])))],
                Require(Q("gt", G(V("result"), "/compared"), C(0)), V("result"), "nonempty-actual-native-numeric-seam-scope"))
        elif rule["operator"] == "phase":
            checking = L([("distance", call("phase-distance", G(V("left"), "/value"), G(V("right"), "/value"), C(rule["modulus"])))],
                R(complete=C(True), passed=Q("le", V("distance"), C(rule["absoluteTolerance"])), periodicDistance=V("distance"), modulus=C(rule["modulus"])))
        elif rule["operator"] == "exact":
            checking = R(complete=C(True), passed=Q("eq", G(V("left"), "/value"), G(V("right"), "/value")), before=V("left"), after=V("right"),
                equality=C("actual-canonical-native-structure"))
        elif rule["operator"] == "events":
            checking = call("events", G(V("left"), "/value"), G(V("right"), "/value"), C(rule))
        elif rule["operator"] == "conservation":
            # The ledger is a full-interval observation, independent of the two
            # snapshot boundaries used by ordinary geometry/material seams.
            ledger = G(V("observation"), C(rule["ledgerSelector"]), C(None))
            checking = call("conservation", G(V("ledger"), "/value"), C(rule), V("start"), V("end"))
            observed = Both(Q("ne", V("ledger"), C(None)), Q("in", G(V("ledger"), "/status", C(None)), C(["observed", "known"])))
            native_scope = Both(Q("eq", G(V("ledger"), "/units"), C(rule["units"])), Q("eq", G(V("ledger"), "/frame"), C(rule["frame"])))
        else:
            checking = L([("accepted", deepcopy(rule["predicate"]))], Require(Q("in", V("accepted"), C([True, False])),
                R(complete=C(True), passed=V("accepted"), scope=C("actual-owned-specialist-native-predicate")), "owned-Motion-seam-predicate-is-boolean"))
        if rule.get("retarget") is not None:
            transfer = rule["retarget"]
            quantity = transfer["quantity"]
            observed = Both(observed, Q("ne", V("sourceMap"), C(None)), Q("eq", G(V("sourceMap"), "/state"), C("native-correspondence-transferred")))
            receiver_frame = G(V("sourceMap"), "/receiverGeometryScope/frame")
            source_frame = G(V("sourceMap"), "/sourceGeometryScope/frame")
            if quantity == "structural":
                # Topology/event identities are compared within the actual
                # receiving construction. No coordinates or frame metadata are
                # changed and no source-native geometry equality is asserted.
                native_scope = Both(Q("eq", G(V("left"), "/units"), C(rule["units"])), Q("eq", G(V("right"), "/units"), C(rule["units"])),
                    Q("eq", G(V("left"), "/frame"), receiver_frame), Q("eq", G(V("right"), "/frame"), receiver_frame))
                checking = Merge(checking, R(comparisonScope=C("verified-receiver-native-structure"), retargeting=V("sourceMap")))
            else:
                if quantity == "position":
                    source_units = G(V("sourceMap"), "/sourceGeometryScope/units")
                    receiver_units = G(V("sourceMap"), "/receiverGeometryScope/units")
                elif quantity == "velocity":
                    source_units = G(V("sourceMap"), "/sourceGeometryScope/velocityUnits")
                    receiver_units = T(Q("eq", G(V("sourceMap"), "/receiverGeometryScope/velocityUnits", C(None)), C(None)),
                        call("common-unit", G(V("sourceMap"), "/driver/receiverBinding/velocityUnits", C(None))), G(V("sourceMap"), "/receiverGeometryScope/velocityUnits"))
                else:
                    source_units = G(V("sourceMap"), "/originalDriver/units")
                    receiver_units = G(V("sourceMap"), "/driver/units")
                actual_scope = Both(Q("ne", source_units, C(None)), Q("ne", receiver_units, C(None)),
                    Q("eq", source_units, C(rule["units"])), Q("eq", source_frame, C(rule["frame"])),
                    Q("eq", G(V("left"), "/units"), receiver_units), Q("eq", G(V("right"), "/units"), receiver_units),
                    Q("eq", G(V("left"), "/frame"), receiver_frame), Q("eq", G(V("right"), "/frame"), receiver_frame),
                    Q("eq", Q("eq", G(V("sourceMap"), "/originalDriver/retarget/valueKind"), C("scalar")), C(quantity == "scalar")))
                projected = lambda value: Merge(value, R(value=call("inverse-field", G(value, "/value"), G(V("sourceMap"), "/transform"), C(quantity)),
                    units=source_units, frame=source_frame, sourceProjection=C("actual-inverse-native-Motion-map")))
                checking = Require(actual_scope, L([("receiverBefore", V("left")), ("receiverAfter", V("right")),
                    ("left", projected(V("receiverBefore"))), ("right", projected(V("receiverAfter")))],
                    Merge(checking, R(comparisonScope=C("actual-inverse-projected-source-native-values"), retargeting=V("sourceMap"),
                        receiverBefore=V("receiverBefore"), receiverAfter=V("receiverAfter"), transformedBefore=V("left"), transformedAfter=V("right")))),
                    "actual-owned-Motion-seam-retarget-scope-and-inverse-projection")
                native_scope = C(True)
        attempted = L([("attempt", {"op": "attempt", "value": Require(native_scope, checking, "owned-Motion-native-observation-unit-and-frame")})],
            T(G(V("attempt"), "/accepted"), Merge(C({key: value for key, value in rule.items() if key in ("id", "category", "operator", "units", "frame")}),
                G(V("attempt"), "/value"), R(source=V("source"), state=T(G(G(V("attempt"), "/value"), "/passed"), C("satisfied"), C("violated")))),
                R(**common, complete=C(True), passed=C(False), state=C("violated"), counterexample=G(V("attempt"), "/error"))))
        bindings = [("rule", C(rule)), ("left", left), ("right", right)]
        if rule.get("retarget") is not None:
            bindings.append(("sourceMap", L([("matches", Filter(G(V("retargeting"), "/mapped", C([])), Q("eq", G(V("item"), "/id"), C(rule["retarget"]["driver"]))))],
                T(Q("eq", Len(V("matches")), C(1)), At(V("matches"), C(0)), C(None)))))
        if rule["operator"] == "conservation":
            bindings.append(("ledger", ledger))
        bindings.append(("applicable", deepcopy(rule["applicability"])))
        rows.append(L(bindings, T(Q("eq", V("applicable"), C(False)), R(**common, state=C("inapplicable"), complete=C(True), passed=C(True),
            applicabilitySource=C("owned-native-predicate")), T(Both(Q("eq", V("applicable"), C(True)), observed), attempted, unresolved))))
    retarget_request = G(V("observation"), "/retargetRequest", C(None))
    retarget = G({"op": "native.invoke", "request": R(operation=C(retarget_operation), revision=C("self"), inputs=R(
        receiver=G(retarget_request, "/receiver", C(None)), correspondence=G(retarget_request, "/correspondence", C(None)),
        receiverState=G(retarget_request, "/receiverState", C(None)), correspondenceState=G(retarget_request, "/correspondenceState", C(None)),
        drivers=selected))}, "/result") if retarget_operation is not None else C(None)
    return Program(L([("page", source_query), ("source", pin), ("observation",T(Q("eq",G(I("/observation"),"/schema",C(None)),C("asterion.motion-produced-cycle/1")),
        call("observe-produced",I("/observation")),I("/observation"))),
        ("own", Require(Q("eq", Len(G(V("page"), "/records")), C(1)), G(At(G(V("page"), "/records"), C(0)), "/payload/data/motion"), "one-actual-owned-Motion-profile")),
        ("start", _rational(G(V("observation"), "/clock/start"))), ("end", _rational(G(V("observation"), "/clock/end"))),
        ("duration", _rational(V("end"), offset=_rational(V("start"), scale=C(-1))))],
        Require(Both(Q("eq", G(V("own"), "/closure"), C(policy)), Q("eq", G(V("observation"), "/schema"), C("asterion.motion-cycle-observation/1")),
            Q("in", V("source"), G(V("observation"), "/motions")), Q("eq", G(V("observation"), "/clock/units"), C("s")),
            Q("gt", V("end"), V("start")), Q("ne", G(V("observation"), "/receiver", C(None)), C(None)), Q("gt", Len(G(V("observation"), "/provenance")), C(0)),
            Q("gt", Len(selected), C(0)), Q("eq", Len({"op": "unique", "value": selected}), Len(selected)),
            Q("eq", Len(Filter(selected, Q("in", V("item"), {"op": "keys", "value": G(V("own"), "/drivers")}))), Len(selected)),
            T(Q("eq", periods, C(None)), C(True), Q("eq", Len(Filter({"op": "keys", "value": periods}, Q("in", V("item"), selected))), Len({"op": "keys", "value": periods}))),
            T(Q("eq", intensities, C(None)), C(True), Q("eq", Len(Filter({"op": "keys", "value": intensities}, Q("in", V("item"), selected))), Len({"op": "keys", "value": intensities})))),
            L([("retargeting", T(Q("eq", retarget_request, C(None)), C(None), retarget)),
                ("receiverBinding", Require(T(Q("eq", V("retargeting"), C(None)), C(True), Q("eq", G(V("retargeting"), "/receiver"), G(V("observation"), "/receiver"))),
                    C(True), "actual-cycle-observation-and-retarget-receiver-identity")),
                ("obligations", List(*rows)), ("phaseClocks", Map(selected, phase_clock, "identity")),
                ("complete", Q("eq", Len(Filter(V("obligations"), G(V("item"), "/complete"))), Len(V("obligations")))),
                ("coherent", Both(V("complete"), Q("eq", Len(Filter(V("obligations"), G(V("item"), "/passed"))), Len(V("obligations"))),
                    Q("eq", Len(Filter(V("phaseClocks"), G(V("item"), "/passed"))), Len(V("phaseClocks")))))],
                R(state=T(V("coherent"), C("native-cycle-obligations-satisfied"), T(V("complete"), C("native-cycle-obligations-violated"), C("unresolved-native-cycle-obligations"))),
                    complete=V("complete"), localCoherent=V("coherent"), obligations=V("obligations"), phaseClocks=V("phaseClocks"), source=V("source"), receiver=G(V("observation"), "/receiver"),
                    observationDigest={"op": "digest", "domain": "motion-cycle-observation/v1", "value": V("observation")},
                    clock=G(V("observation"), "/clock"), inputAuthority=C("supplied-native-observation-with-pinned-Motion-source"), canonicalAdmission=C(False),
                    empiricalAcceptance=C("independent-observation-naturalness-morphology-and-full-product-gates-required"))),
            "actual-Motion-closure-policy-source-pins-and-positive-observation-clock")), functions)
