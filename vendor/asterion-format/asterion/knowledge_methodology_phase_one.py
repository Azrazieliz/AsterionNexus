"""Character Creation Broad Phase-1 predicates compiled into K02 itself.

Checkpoint 19 §5.2 retains the scoped population laws in Character Creation
§§5.11.3, .13/.13A, .16.6, .47/.48 and .GLOBAL. These are construction
checks, not a perceptual verdict. Ordinary Artwork and other Methodologies
do not inherit this selector, its role vocabulary, or numeric thresholds.
"""
from itertools import combinations

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Range, Entries, Call, fail, finite,
)


CENTRAL = ("shoulders", "torso", "chest", "waist", "hips", "limbs")
REGIME = ("stature", "headRatio", "skeleton", "mass")
# Chest and waist count separately for the six-core test but together for
# the ten-axis floor, as do skeleton/mass. Cosmetics never enter either.
MACRO = (("stature",), ("headRatio",), ("torso",), ("shoulders",),
         ("chest", "waist"), ("hips",), ("legProportions",), ("limbs",),
         ("skeleton", "mass"), ("coreSilhouette",))
FUSION = ("stature", "bodyRegime", "primaryLocus", "secondarySystems",
          "materialState", "concentration", "wholeInteraction", "topology",
          "substrate", "appendageRoots", "silhouetteMechanism", "asymmetry")
IDENTITY = ("head", "face", "eyes", "hair", "bodyRegime", "primaryLocus", "dominantStrategy")
MAJOR = tuple(dict.fromkeys((*CENTRAL, *REGIME, "legProportions", "coreSilhouette",
    *FUSION, "appendageForm", "cavity", "dominantStrategy", "fusionArchitecture")))
ROLES = tuple(dict.fromkeys((*MAJOR, *IDENTITY, "chassis", "pairInteractions",
    "materialArchitecture", "colourArchitecture", "skinArchitecture", "identityFinish", "silhouette")))


def _mapping(descriptors):
    """Use actual native descriptor paths and the file's material tolerances.

    A descriptor's phaseOneRole defaults to its own local ID. Noncategorical
    thresholds are in that descriptor's normalized distance units. The signed
    chassis vector is in a centred native frame. Its file-owned reflection
    permutes coordinates and negates the specified axes; no camera is assumed.
    """
    lookup, thresholds, paths = {}, {}, set()
    for name, descriptor in descriptors.items():
        role = descriptor.get("phaseOneRole", name)
        if role not in ROLES:
            continue
        path = descriptor.get("path")
        if (role in lookup or not path or path in paths or
                path.split("/")[1] in {"conceptConstruction", "seed", "bindings", "controls", "receipts", "index"}):
            fail("unbound_phase_one_role", "Each Broad axis needs a distinct native construction measurement", role=role)
        paths.add(path)
        lookup[role] = name
        threshold = 1.0 if descriptor["metric"] == "categorical" else finite(descriptor.get("minimumDifference"))
        if threshold <= 0 or descriptor["metric"] == "set-jaccard" and threshold > 1:
            fail("invalid_phase_one_threshold", "Broad differences require positive material tolerances", role=role)
        thresholds[role] = threshold
    if set(lookup) != set(ROLES):
        fail("unacquired_phase_one_matrix", "The Broad specialist lacks actual comparison axes",
             missing=sorted(set(ROLES) - lookup.keys()))
    if descriptors[lookup["pairInteractions"]]["metric"] != "categorical":
        fail("unbound_phase_one_pairs", "Use canonical native interaction structures in frozen slot-pair order")
    chassis = descriptors[lookup["chassis"]]
    order, signs = chassis.get("mirrorPermutation"), chassis.get("negatedCoordinates")
    if (chassis["metric"] != "normalized-l2" or not isinstance(order, list) or not order or
            not isinstance(signs, list) or not signs or
            any(type(i) is not int for i in [*order, *signs]) or sorted(order) != list(range(len(order))) or
            len(set(signs)) != len(signs) or not set(signs) <= set(order) or
            any(order[j] != i or (i in signs) != (j in signs) for i, j in enumerate(order))):
        fail("unbound_phase_one_reflection", "Chassis reflection must be an actual signed coordinate involution")
    return lookup, thresholds, chassis


def _count(conditions):
    return Len(Filter(List(*conditions), V("item")))


def phase_one_pair(descriptors, ordinary):
    """Character v3 §5.11 + owner F02: local proof and all-history floors."""
    names, thresholds, chassis = _mapping(descriptors)
    read = lambda side, role: At(G(V(side), "/values"), C(names[role]))
    changed = lambda role: At(V("changed"), C(role))
    any_of = lambda roles: Either(*(changed(role) for role in roles))
    number = lambda roles: _count(changed(role) for role in roles)
    outcomes = R(**{role: Q("ge", At(V("distances"), C(identity)), C(thresholds[role]))
                    for role, identity in names.items()})
    order = chassis["mirrorPermutation"]
    coordinate = At(V("source"), At(C(order), V("axis")))
    reflected = T(Q("in", V("axis"), C(chassis["negatedCoordinates"])), A("neg", coordinate), coordinate)
    mirror = A("div", A("sqrt", Fold(Range(C(0), C(len(order))), C(0.0),
        A("add", V("acc"), A("pow", A("sub", reflected, At(V("target"), V("axis"))), C(2.0))), "axis")),
        C(chassis["scale"]))
    # n selected slots have n*(n-1)/2 pair-interaction columns. A triad thus
    # contributes AB, AC and BC independently, not one opaque changed label.
    arity = lambda side: G(V(side), "/slots")
    interaction_changes = Len(Filter(Range(C(0), V("slots")),
        Q("ne", At(V("leftPairs"), V("item")), At(V("rightPairs"), V("item")))))
    local = Q("eq", Z("div", V("i"), C(5)), Z("div", V("j"), C(5)))
    # Owner F02 extends the 4/10 and 3/6 visual floors across the full
    # related history, not the formal five-way sheet or its triple proofs.
    # Substrate/material state is ONE axis. Appendage roots and a change
    # of concentration cannot replace the central construction difference.
    causal = (changed("primaryLocus"), any_of(("substrate", "materialState")),
              changed("topology"), changed("appendageRoots"), changed("wholeInteraction"), changed("concentration"))
    severe = Both(changed("chassis"), Q("ge", V("mirrorDistance"), C(thresholds["chassis"])),
        any_of(CENTRAL), changed("fusionArchitecture"), Q("ge", V("macro"), C(4)),
        Q("ge", V("causal"), C(3)), Either(*causal[:3], causal[4]),
        changed("face"), changed("hair"), changed("skinArchitecture"),
        changed("materialArchitecture"), changed("colourArchitecture"))
    within = Both(Q("ge", V("core"), C(3)), any_of(REGIME),
        Q("ge", V("macro"), C(4)), any_of(CENTRAL),
        Q("ge", Z("mul", V("fusion"), C(2)), Z("add", C(len(FUSION)), V("slots"))),
        Q("ge", Z("mul", V("major"), C(2)), C(len(MAJOR))),
        any_of(("head", "face", "eyes")), changed("silhouette"),
        changed("materialArchitecture"), changed("colourArchitecture"))
    observed = L([
        ("changed", outcomes), ("mirrorDistance", mirror), ("local", local),
        ("core", number(CENTRAL)), ("macro", _count(any_of(axis) for axis in MACRO)),
        ("causal", _count(causal)), ("major", number(MAJOR)), ("fusion", Z("add", number(FUSION), interaction_changes)),
        ("severeClear", severe), ("localClear", T(V("local"), within, C(None)))],
        Merge(V("ordinary"), R(
            state=T(Both(V("severeClear"), Either({"op": "not", "value": V("local")}, V("localClear"))),
                G(V("ordinary"), "/state"),
                T(V("severeClear"), C("phase-one-sheet-divergence"), C("phase-one-severe-reuse"))),
            phaseOne=R(withinSheet=V("local"), macroDifferences=V("macro"), centralDifferences=V("core"),
                fusionCoreDifferences=V("causal"), fusionDifferences=V("fusion"), fusionColumns=Z("add", C(len(FUSION)), V("slots")),
                majorDifferences=V("major"), mirrorDistance=V("mirrorDistance"),
                changed=V("changed"), severeReuseClear=V("severeClear"), sheetFloorClear=V("localClear")))))
    # An unobserved native result never supplies implicit zeroes, nor does it
    # consume a generated integration flag as a measurement.
    is_array = lambda value: G({"op": "match", "value": value, "pattern": {"$var": "values", "$type": "array"}}, "/matched")
    valid_pairs = lambda field: Both(is_array(V(field)), Q("eq", Len(V(field)), V("slots")),
        Q("eq", Len(Filter(V(field), Q("eq", V("item"), C(None)))), C(0)))
    checked = L([("source", read("left", "chassis")), ("target", read("right", "chassis")),
        ("leftPairs", read("left", "pairInteractions")), ("rightPairs", read("right", "pairInteractions")),
        ("arity", arity("left")), ("slots", T(Q("gt", V("arity"), C(1)),
            Z("div", Z("mul", V("arity"), Z("sub", V("arity"), C(1))), C(2)), C(0)))],
        T(Both(Q("ge", V("arity"), C(2)), Q("eq", V("arity"), arity("right")),
            Q("eq", V("arity"), G(V("left"), "/effects")), Q("eq", V("arity"), G(V("right"), "/effects")),
            Q("eq", Len(V("source")), C(len(order))), Q("eq", Len(V("target")), C(len(order))),
            valid_pairs("leftPairs"), valid_pairs("rightPairs")), observed,
            Merge(V("ordinary"), R(state=C("unobserved-phase-one-matrix")))))
    return L([("ordinary", ordinary)], T(V("observed"), checked, V("ordinary")))


def phase_one_groups():
    """Evaluate every three-way cluster and retain each actual five-row matrix.

    Input pairs are in the compiler's lexicographic i<j order. Group assignment
    comes from the current population position, never a caller's group label.
    """
    offsets = {pair: index for index, pair in enumerate(combinations(range(15), 2))}
    sheets = []
    for start in range(0, 15, 5):
        members = list(range(start, start + 5))
        sheets.append({"members": members, "pairs": [offsets[pair] for pair in combinations(members, 2)],
            "triples": [{"members": list(triple), "pairs": [offsets[pair] for pair in combinations(triple, 2)]}
                        for triple in combinations(members, 3)]})
    pair = At(V("pairs"), V("edge"))
    same_strategy = Q("eq", Len(Filter(G(V("triple"), "/pairs"),
        Q("eq", G(pair, "/phaseOne/changed/dominantStrategy", C(None)), C(False)), "edge")), C(3))
    repeated_fusion = Q("eq", Len(Filter(G(V("triple"), "/pairs"),
        Q("lt", Z("mul", G(pair, "/phaseOne/fusionDifferences"), C(2)),
            G(pair, "/phaseOne/fusionColumns")), "edge")), C(3))
    common_axes = Filter(C(list(MAJOR)), Q("eq", Len(Filter(G(V("triple"), "/pairs"),
        Q("eq", At(G(pair, "/phaseOne/changed"), V("axis")), C(False)), "edge")), C(3)), "axis")
    measured = Q("eq", Len(Filter(G(V("triple"), "/pairs"),
        Q("ne", G(pair, "/phaseOne", C(None)), C(None)), "edge")), C(3))
    clusters = Filter(G(V("sheet"), "/triples"), Both(measured, Either(same_strategy, repeated_fusion,
        Q("gt", Z("mul", Len(common_axes), C(2)), C(len(MAJOR))))), "triple")
    # The compact native measurements, not the screenshot or selected
    # winner, are the immutable input to the next related generation.
    matrix = Map(G(V("sheet"), "/members"), L([("point", At(V("measured"), V("slot")))],
        R(candidate=V("slot"), values=G(V("point"), "/values"), slots=G(V("point"), "/slots"),
          effects=G(V("point"), "/effects"), nativeStateDigest=G(V("point"), "/nativeStateDigest"))), "slot")
    groups = Map(C(sheets), L([("clusters", clusters), ("rows", matrix),
        ("distinct", Len(Filter(G(V("sheet"), "/pairs"),
            Q("eq", G(pair, "/state"), C("distinct-under-native-metric")), "edge")))],
        R(descriptor=C("phase-one-five-way-matrix"), members=G(V("sheet"), "/members"),
          rows=V("rows"), clusters=V("clusters"), count=V("distinct"), required=C(10), observations=C(10),
          state=T(Both(Q("eq", Len(V("clusters")), C(0)), Q("eq", V("distinct"), C(10))),
                  C("native-coverage-satisfied"), C("insufficient-native-coverage")))), "sheet")
    # Send all members of a converged triple back to independent construction.
    # Ordinary pair failures retain their existing targeted repair semantics.
    failures = Fold(V("groups"), C([]), Concat(V("acc"), Fold(G(V("group"), "/clusters"), C([]),
        Concat(V("prior"), Map(G(V("cluster"), "/members"), R(code=C("phase-one-strategy-cluster"),
            candidate=V("item"), witness=V("cluster")))), "cluster", "prior")), "group")
    return T(Both(Q("eq", I("/requested"), C(15)), Q("eq", Len(V("measured")), C(15)),
                  Q("eq", Len(V("pairs")), C(105))),
        L([("groups", groups)], R(dimensions=V("groups"), failures=failures)),
        R(dimensions=C([]), failures=List(R(code=C("phase-one-fifteen-required"), available=Len(V("measured"))))))


def phase_one_history():
    """Compare every new point to every authenticated prior point exactly once.

    No all-vs-all retrieval cut-off, nearest-neighbour approximation or
    cross-project exclusion. Older pairs have already been checked and
    retained with the owning checkpoints. Only current slots are repairable.
    """
    prior = G(I(""), "/comparisonHistory", C([]))
    event = L([("edge", Call("methodology.phase-one-distance", V("i"), Z("add", V("h"), C(15)),
                         At(V("measured"), V("i")), V("priorPoint")))],
        R(candidate=V("i"), previous=G(V("priorPoint"), "/origin"),
          state=G(V("edge"), "/state"), distance=G(V("edge"), "/distance"),
          witness=T(Q("eq", G(V("edge"), "/state"), C("distinct-under-native-metric")), C(None), V("edge"))))
    # Keep one compact digest per current slot over its entire ordered cross
    # row. Preserve actual measurements on failure for bounded repair.
    row = L([("edges", Map(V("history"), L([("h", V("index"))], event), "priorPoint")),
             ("failed", Filter(V("edges"), Q("ne", G(V("item"), "/witness"), C(None))))],
        R(candidate=V("i"), observations=Len(V("edges")),
          digest={"op": "digest", "domain": "Methodology-related-population-row/1", "value": V("edges")},
          failures=Map(V("failed"), R(code=G(V("item"), "/state"), candidate=V("i"),
              historical=G(V("item"), "/previous"), witness=G(V("item"), "/witness")))))
    triangle = lambda n: T(Q("lt", n, C(2)), C(0), Z("div", Z("mul", n, Z("sub", n, C(1))), C(2)))
    return L([("history", prior), ("priorCount", Len(V("history"))),
              ("rows", Map(Range(C(0), Len(V("measured"))), row, "i")),
              ("observations", Fold(V("rows"), C(0), Z("add", V("acc"), G(V("item"), "/observations")))),
              ("failed", Fold(V("rows"), C([]), Concat(V("acc"), G(V("item"), "/failures")))),
              ("count", Z("add", V("priorCount"), Len(V("measured"))))],
        R(dimensions=List(R(descriptor=C("phase-one-related-history"),
            priorCandidates=V("priorCount"), candidates=V("count"), observations=V("observations"),
            required=Z("mul", V("priorCount"), Len(V("measured"))),
            count=Z("sub", V("observations"), Len(V("failed"))), retainedPairs=triangle(V("priorCount")),
            currentPairs=Len(V("pairs")), totalRequiredPairs=triangle(V("count")), rows=V("rows"),
            state=T(Q("eq", Len(V("failed")), C(0)), C("native-coverage-satisfied"), C("insufficient-native-coverage")))),
          failures=V("failed")))


def compile_phase_one_preparation(methodology, proposal, profile_id):
    """Run the actual owned designer, not three changes to rendered colour.

    Character v3 §2.3.2 and owner's final §0. This is internal preparation,
    never Artwork's rendering stages or an extra owner approval. Full design
    chooses a direction; proper subsets replay the same branch and random
    streams without carrying any inactive concept's native construction.
    """
    from copy import deepcopy
    from .knowledge_methodology_archive import archive_measurement
    from .knowledge_providers import Program, Require, keyed, methodology_measurements, owned_profile_domain, random_functions

    policy = methodology["archiveSearch"]
    descriptors = keyed(methodology["differentiation"]["descriptors"])
    names, thresholds, _ = _mapping(descriptors)
    macro = (*CENTRAL, *REGIME, "chassis", "coreSilhouette", "topology", "fusionArchitecture", "appendageRoots")
    identity = ("head", "face", "eyes", "hair")
    materials = ("materialArchitecture", "colourArchitecture", "skinArchitecture", "asymmetry")
    polish = ("identityFinish", "silhouette", "cavity", "appendageForm", *identity, *materials)
    passes = [{"stage": stage, "roles": list(roles)} for stage, roles in (
        ("macro", macro), ("individual-identity", identity), ("material-composition", materials), ("polish", polish))]
    required = tuple(dict.fromkeys((*macro, *identity, *materials, *polish)))
    axes = {names[role]: descriptors[names[role]] for role in required}
    values, distances, _ = methodology_measurements(axes)
    functions = random_functions()
    for name, function in policy.get("functions", {}).items():
        if name in functions or name.startswith("methodology.prepare."):
            fail("native_function_collision", "Cannot shadow the Broad preparation operations", function=name)
        functions[name] = deepcopy(function)
    prefix = "methodology.prepare."
    call = lambda name, *args: Call(prefix + name, *args)
    define = lambda name, args, body: functions.update({prefix + name: {"parameters": args, "body": body}})
    state = I("/state")
    frozen = G(state, "/frozenSlots")
    bindings = G(state, "/selectedBindings")
    slots = Map(bindings, G(V("item"), "/slot"))
    full = Q("eq", slots, frozen)
    stream = {"op": "digest", "domain": "Methodology-Character-direction-stage/1", "bytes": True,
        "value": R(seed=G(state, "/seed"), direction=V("direction"), stage=G(V("step"), "/stage"))}
    design = Merge(state, R(previousNative=V("previous"), phaseOne=Merge(V("step"), R(
        direction=V("direction"), stream=V("stream")))))
    invoke = {"op": "native.invoke", "request": R(operation=C(proposal), revision=C("self"),
        inputs=R(state=design), seed=V("stream"))}
    candidate = R(native=V("native"), bindings=bindings, controls=G(state, "/controls"),
        index=G(state, "/seed/candidate", C(None)), seed=G(state, "/seed"))
    # Reuse the specialist's filed, evidence-bound native ranking. Missing
    # or unmeasurable proposals cannot win by default. Counterfactuals need
    # not themselves satisfy the removed full-conjunction roles.
    trial = L([("stream", stream), ("actual", invoke), ("native", G(V("actual"), "/result/native", C(None))),
        ("candidate", candidate), ("context", state),
        ("values", T(Both(V("assess"), Q("ne", V("native"), C(None))), R(**values), C({}))),
        ("observed", Both(Q("ne", V("native"), C(None)), Q("eq", G(V("actual"), "/result/receiverModified"), C(False)))),
        ("measurement", T(Both(V("assess"), V("observed")), {"op": "attempt", "value": archive_measurement(policy)}, C(None))),
        ("valid", Both(V("observed"), T(V("assess"), Both(
            Q("eq", G(V("measurement"), "/accepted", C(False)), C(True)),
            Q("eq", Len(Filter(Entries(V("values")), Q("ne", At(V("item"), C(1)), C(None)))), C(len(axes)))), C(True))))],
        R(native=V("native"), values=V("values"), valid=V("valid"), direction=V("direction"),
          stage=G(V("step"), "/stage"), stream=V("stream"), receipt=G(V("actual"), "/receipt"),
          predictionCost=G(V("measurement"), "/value/qualityCost", C(None)),
          measurementFailure=G(V("measurement"), "/error", C(None)),
          nativeDigest={"op": "digest", "domain": "Methodology-phase-one-design/1", "value": V("native")}))
    define("design", ["direction", "step", "previous", "assess"], trial)
    change = R(**{role: Q("ge", distances[names[role]], C(thresholds[role])) for role in required})
    either = lambda roles: Either(*(At(V("changes"), C(role)) for role in roles))
    # A new random stream or palette never earns a direction. The native
    # chassis, macro organization and individual identity must all move.
    contrast = L([("changes", change)], R(first=G(V("left"), "/direction"), second=G(V("right"), "/direction"),
        changed=V("changes"), distinct=Both(At(V("changes"), C("chassis")),
            either((*CENTRAL, *REGIME, "topology", "coreSilhouette", "fusionArchitecture")), either(identity))))
    define("contrast", ["left", "right"], contrast)
    direction = lambda index, assess: call("design", index, C({"stage": "direction", "roles": [*macro, *identity]}),
        G(state, "/previousNative", C(None)), assess)
    observed = lambda row: R(stage=G(row, "/stage"), direction=G(row, "/direction"),
        stream=G(row, "/stream"), receipt=G(row, "/receipt"), valid=G(row, "/valid"),
        predictionCost=G(row, "/predictionCost"), measurementFailure=G(row, "/measurementFailure"),
        nativeDigest=G(row, "/nativeDigest"))
    options = Map(C([0, 1, 2]), direction(V("item"), C(True)))
    contrasts = List(*[call("contrast", At(V("options"), C(i)), At(V("options"), C(j)))
                       for i, j in combinations(range(3), 2)])
    strongest = Fold(V("options"), At(V("options"), C(0)),
        T(Q("lt", G(V("option"), "/predictionCost"), G(V("best"), "/predictionCost")), V("option"), V("best")),
        "option", "best")
    search = L([("options", options), ("complete", Q("eq", Len(Filter(V("options"), G(V("item"), "/valid"))), C(3))),
        ("pairs", T(V("complete"), contrasts, C([]))),
        ("distinct", Q("eq", Len(Filter(V("pairs"), G(V("item"), "/distinct"))), C(3)))],
        R(first=T(V("distinct"), strongest, C(None)), directions=Map(V("options"), observed(V("item"))), pairs=V("pairs")))
    replay_index = G(state, "/replayDirection", C(None))
    replay = R(first=T(Q("in", replay_index, C([0, 1, 2])), direction(replay_index, C(False)), C(None)),
               directions=C([]), pairs=C([]))
    previous = G(V("process"), "/last")
    advance = L([("next", call("design", G(V("first"), "/direction"), V("step"), G(previous, "/native"), V("full"))),
        ("targets", Map(G(V("step"), "/roles"), At(C(names), V("item")))),
        ("changed", T(Both(V("full"), G(V("next"), "/valid")), Filter(V("targets"),
            Q("ne", At(G(previous, "/values"), V("item")), At(G(V("next"), "/values"), V("item")))), C([])))],
        R(last=V("next"), steps=Concat(G(V("process"), "/steps"),
            List(Merge(observed(V("next")), R(revisedAxes=V("changed")))))))
    chain = Fold(C(passes), R(last=V("first"), steps=C([])),
        T(G(previous, "/valid", C(False)), advance, V("process")), "step", "process")
    # Every pass must process the prior native result. Do not prescribe
    # arbitrary movement of an already resolved feature. The final choice
    # must improve the actual construction, not just its seed or receipts.
    finished = G(V("chain"), "/last")
    ready = Both(Q("eq", Len(G(V("chain"), "/steps")), C(4)), G(finished, "/valid", C(False)),
        T(V("full"), Both(Q("ne", G(V("first"), "/values"), G(finished, "/values")),
            Q("le", G(finished, "/predictionCost"), G(V("first"), "/predictionCost"))), C(True)))
    body = L([("full", full), ("search", T(V("full"), search, replay)), ("first", G(V("search"), "/first")),
        ("chain", chain), ("ready", ready)],
        R(native=T(V("ready"), G(finished, "/native"), C(None)), receiverModified=C(False),
          preparation=R(state=T(V("ready"), C("native-direction-prepared"), C("unresolved-native-direction")),
            direction=G(V("first"), "/direction", C(None)), replay={"op": "not", "value": V("full")},
            directions=G(V("search"), "/directions"), comparisons=G(V("search"), "/pairs"),
            passes=G(V("chain"), "/steps"), ranking=C("internal-native-prediction-only"),
            ownerAssessment=C(None), independentAcceptance=C(False))))
    scope = Both(Q("ge", Len(frozen), C(2)), Q("eq", frozen, Range(C(0), Len(frozen))),
        Q("eq", slots, Filter(frozen, Q("in", V("item"), slots))),
        Q("eq", G(V("method"), "/archiveSearch"), C(policy)),
        Q("eq", G(V("method"), "/differentiation"), C(methodology["differentiation"])),
        Q("eq", G(V("method"), "/selectionPolicy/phaseOnePopulation"), C(15)))
    return Program(L([("method", owned_profile_domain(profile_id, "methodology"))],
        Require(scope, body, "pinned-Character-direction-and-active-roles")), functions)
